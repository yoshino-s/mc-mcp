package dev.mcmcp.core.profiler;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.integrations.ModIntegration;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static dev.mcmcp.core.util.JsonHelper.getBoolean;
import static dev.mcmcp.core.util.JsonHelper.getString;

/** Local-only spark captures. Never dispatch the upload-capable spark commands. */
public final class SparkIntegration implements ModIntegration {
    private static final List<String> MODES = List.of("execution", "allocation", "ticks");
    private static final List<String> GROUPING = List.of("pool", "name", "all");
    private static final List<String> TOOLS = List.of("spark_profiler", "spark_health", "spark_reports",
            "spark_analyze", "spark_heap_summary");

    private record Session(SparkAccess spark, Options options, Object sampler, SparkTicks ticks,
                           boolean resumeBackground, long started) {}

    private volatile Session session;
    private String state = "idle";
    private String error;
    private String latest;
    private SparkTicks lastTicks;

    @Override public String id() { return "spark"; }
    @Override public String displayName() { return "spark"; }
    @Override public List<String> requiredModIds() { return List.of("spark"); }

    @Override public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("spark") && ReflectUtil.hasClass(SparkAccess.PROVIDER);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool("spark_profiler",
                "Profile execution, allocations or tick spikes locally. Start resets automatic background sampling "
                        + "for execution/allocation and resumes it afterwards. Stop/cancel only affects bridge captures.",
                id(), JsonHelper.objectSchema()
                .enumProp("action", "Start a timed sample, inspect status, stop and save, or discard",
                        List.of("start", "status", "stop", "cancel"), true)
                .enumProp("mode", "Default execution. Native allocation depends on async-profiler.", MODES, false)
                .intProp("duration", "Seconds (1-600, default 30)")
                .intProp("interval", "Execution 1-1000 ms (4), allocation 1024-1073741824 bytes (524287)")
                .stringProp("thread", "Exact thread name or * for all (default game thread)")
                .enumProp("grouping", "Group threads by pool (default), name, or combine all", GROUPING, false)
                .intProp("only_ticks_over", "Threshold 1-60000 ms for execution or ticks (ticks defaults to 50)")
                .boolProp("ignore_sleeping", "Exclude sleeping threads in execution mode")
                .boolProp("force_java", "Force Java execution sampler")
                .boolProp("alloc_live_only", "Allocation mode, retain live objects only")
                .build(), args -> control(args, config)));
        registry.register(new McpTool("spark_health", "Read rolling TPS, MSPT, CPU, ping, heap and GC counters.",
                id(), null, args -> McpToolResult.json(SparkAccess.current().health())));
        registry.register(new McpTool("spark_reports", "List local .sparkprofile and .sparkheap files, newest first.",
                id(), JsonHelper.objectSchema().intProp("limit", "1-50, default 10").build(),
                args -> McpToolResult.json(files().list(limit(args)))));
        registry.register(new McpTool("spark_analyze",
                "Rank hot methods, paths and sources, heap classes or tick spikes. No uploads.",
                id(), filters().stringProp("report", "Report basename, active for live sampler, ticks for last tick recording, or omit for latest bridge result")
                        .stringProp("thread", "Thread group substring (profiles only)").build(),
                args -> McpToolResult.json(analyze(args))));
        registry.register(new McpTool("spark_heap_summary",
                "Collect, save and analyze a local class histogram. May pause the JVM for garbage collection.",
                id(), filters().build(), args -> {
                    requireControl(config);
                    return McpToolResult.json(heap(args));
                }));
        bridge.onServerStopping(this::releaseSession);
        return TOOLS;
    }

    private void releaseSession() {
        Session closing = session;
        if (closing == null || closing.spark.isClient()) return;
        // spark owns sampler shutdown. Detach our additional listeners without blocking the server thread
        // behind a snapshot that can itself wait for a synchronous game callback.
        CompletableFuture.runAsync(() -> {
            synchronized (this) {
                if (session != closing) return;
                session = null;
                state = "interrupted";
                if (closing.ticks != null) {
                    try {
                        closing.ticks.detach();
                    } catch (Exception ex) {
                        error = failure(ex);
                    }
                }
            }
        });
    }

    private static JsonHelper.SchemaBuilder filters() {
        return JsonHelper.objectSchema().stringProp("query", "Case-insensitive method, source or heap class substring")
                .intProp("limit", "Ranked entries per section, 1-50, default 10");
    }

    private static int limit(JsonObject args) { return bounded(args, "limit", 10, 1, 50); }

    private static int bounded(JsonObject args, String key, int fallback, int min, int max) {
        if (!args.has(key)) return fallback;
        var v = args.get(key);
        if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
            double n = v.getAsDouble();
            if (n >= min && n <= max && n == (int) n) return (int) n;
        }
        throw new IllegalArgumentException(key + " must be an integer in " + min + ".." + max);
    }

    record Options(String mode, int duration, int interval, int threshold, String thread, String grouping,
                   boolean forceJava, boolean ignoreSleeping, boolean liveOnly) {
        static Options parse(JsonObject args) {
            String mode = getString(args, "mode", "execution");
            String grouping = getString(args, "grouping", "pool");
            String thread = getString(args, "thread", "");
            if (!MODES.contains(mode) || !GROUPING.contains(grouping)) throw new IllegalArgumentException("Invalid mode or grouping.");
            if (args.has("thread") && (thread.isBlank() || thread.length() > 256)) {
                throw new IllegalArgumentException("Expected an exact thread name or *.");
            }
            boolean allocation = mode.equals("allocation");
            boolean ticks = mode.equals("ticks");
            boolean forceJava = getBoolean(args, "force_java", false);
            boolean ignoreSleeping = getBoolean(args, "ignore_sleeping", false);
            boolean liveOnly = getBoolean(args, "alloc_live_only", false);
            if (ticks && (args.has("interval") || args.has("thread") || args.has("grouping") || forceJava || ignoreSleeping || liveOnly)) {
                throw new IllegalArgumentException("Ticks mode accepts duration and only_ticks_over.");
            }
            if (allocation && (forceJava || ignoreSleeping || args.has("only_ticks_over"))) {
                throw new IllegalArgumentException("Allocation requires native sampling without slow tick or sleeping filters.");
            }
            if (!allocation && liveOnly) throw new IllegalArgumentException("alloc_live_only requires allocation mode.");
            return new Options(mode, bounded(args, "duration", 30, 1, 600),
                    allocation ? bounded(args, "interval", 524287, 1024, 1073741824) : bounded(args, "interval", 4, 1, 1000),
                    bounded(args, "only_ticks_over", ticks ? 50 : 0, 1, 60000), thread, grouping, forceJava, ignoreSleeping, liveOnly);
        }
    }

    private static void requireControl(McpBridgeConfig config) {
        if (!config.allowActions || !config.allowCommands) throw new IllegalStateException("Profiler control requires allowActions and allowCommands.");
    }

    private static String failure(Throwable ex) {
        while (ex instanceof InvocationTargetException && ex.getCause() != null) ex = ex.getCause();
        return ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
    }

    private synchronized McpToolResult control(JsonObject args, McpBridgeConfig config) throws Exception {
        String action = getString(args, "action", "");
        if (!action.equals("status")) requireControl(config);
        if (session != null && session.sampler != null && session.spark.active() != session.sampler) {
            session = null;
            state = "interrupted";
            error = "The sampler was stopped or replaced outside the bridge.";
        }
        try {
            switch (action) {
                case "start" -> start(Options.parse(args));
                case "stop", "cancel" -> finish(action.equals("cancel"));
                case "status" -> { }
                default -> throw new IllegalArgumentException("Expected start, stop, cancel or status.");
            }
            return McpToolResult.json(status());
        } catch (InvocationTargetException ex) {
            return McpToolResult.error(failure(ex));
        }
    }

    private JsonObject status() throws Exception {
        JsonObject out = (session == null ? SparkAccess.current() : session.spark).info();
        out.addProperty("state", state);
        out.addProperty("bridge_running", session != null);
        if (error != null) out.addProperty("error_message", error);
        if (latest != null) out.addProperty("latest_report", latest);
        if (session != null) {
            Options opts = session.options;
            out.addProperty("mode", opts.mode);
            out.addProperty("duration", opts.duration);
            out.addProperty("elapsed_ms", (System.nanoTime() - session.started) / 1_000_000);
            out.addProperty("background_paused", session.resumeBackground);
            if (opts.threshold > 0) out.addProperty("only_ticks_over", opts.threshold);
            if (session.sampler != null) {
                out.addProperty(opts.mode.equals("allocation") ? "interval_bytes" : "interval_ms", opts.interval);
                out.addProperty("thread", opts.thread.isEmpty() ? "game" : opts.thread);
                out.addProperty("grouping", opts.grouping);
            }
        }
        return out;
    }

    private void start(Options opts) throws Exception {
        if (session != null) throw new IllegalStateException("Already profiling. Check spark_profiler status.");
        SparkAccess spark = SparkAccess.current();
        SparkTicks ticks = null;
        Object sampler = null;
        boolean resume = false;
        if (opts.mode.equals("ticks")) {
            ticks = new SparkTicks(opts.threshold);
            ticks.attach(spark.tickReporter());
        } else {
            Object active = spark.active();
            if (active != null && !Boolean.TRUE.equals(ReflectUtil.invoke(active, "isRunningInBackground"))) {
                throw new IllegalStateException("spark is already recording outside the bridge. Analyze report 'active' or finish it in game.");
            }
            Object builder = spark.builder(opts);
            if (active != null) {
                spark.stop(active, true);
                resume = true;
            }
            try {
                sampler = spark.start(builder);
            } catch (Exception | LinkageError ex) {
                if (resume) spark.restartBackground();
                throw ex;
            }
        }
        long started = System.nanoTime();
        session = new Session(spark, opts, sampler, ticks, resume, started);
        state = "running";
        error = null;
        // Capture the identity only, not the potentially large sampler or its world.
        CompletableFuture.delayedExecutor(opts.duration, TimeUnit.SECONDS).execute(() -> expire(started));
    }

    private synchronized void expire(long started) {
        if (session == null || session.started != started) return;
        try {
            finish(false);
        } catch (Exception | LinkageError ex) {
            error = failure(ex);
        }
    }

    private void finish(boolean cancel) throws Exception {
        Session s = session;
        if (s == null) throw new IllegalStateException("No bridge-owned recording. Check spark_profiler status.");
        session = null;
        state = "failed";
        try {
            if (s.ticks != null) {
                s.ticks.detach();
                if (!cancel) {
                    lastTicks = s.ticks;
                    latest = "ticks";
                }
            } else {
                s.spark.stop(s.sampler, cancel);
                if (!cancel) latest = new SparkFiles(s.spark.directory()).save(s.spark.exportStopped(s.sampler), false);
            }
            state = cancel ? "cancelled" : "completed";
        } catch (Exception | LinkageError ex) {
            error = failure(ex);
            throw ex;
        } finally {
            if (s.resumeBackground) s.spark.restartBackground();
        }
    }

    private static SparkFiles files() throws Exception {
        return new SparkFiles(SparkAccess.current().directory());
    }

    private synchronized JsonObject heap(JsonObject args) throws Exception {
        limit(args);
        SparkAccess spark = SparkAccess.current();
        Object data = spark.heap();
        latest = new SparkFiles(spark.directory()).save(data, true);
        JsonObject out = SparkReport.analyze(data, args);
        out.addProperty("report", latest);
        return out;
    }

    private synchronized JsonObject analyze(JsonObject args) throws Exception {
        int limit = limit(args);
        String report = getString(args, "report", latest);
        if (report == null || report.isBlank()) throw new IllegalArgumentException("No completed bridge sample. See spark_reports or use report 'active'.");
        JsonObject result;
        boolean liveTicks = report.equals("active") && session != null && session.ticks != null;
        if (liveTicks || report.equals("ticks")) {
            SparkTicks ticks = liveTicks ? session.ticks : lastTicks;
            if (ticks == null) throw new IllegalStateException("No completed tick recording.");
            if (args.has("thread") || args.has("query")) throw new IllegalArgumentException("Tick recordings only support limit.");
            result = ticks.analyze(limit);
            result.addProperty("partial", liveTicks);
        } else if (report.equals("active")) {
            SparkAccess spark = session == null ? SparkAccess.current() : session.spark;
            Object active = spark.active();
            if (active == null) throw new IllegalStateException("No active spark sampler.");
            result = SparkReport.analyze(spark.snapshot(active), args);
            result.addProperty("partial", true);
            if (result.get("thread_count").getAsInt() == 0) {
                result.addProperty("note", "No published samples yet. Async sampling can take a full window. Wait or finish a bridge capture.");
            }
        } else {
            result = SparkReport.analyze(files().read(report), report.endsWith(".sparkheap") ? "heap" : "profile", args);
        }
        result.addProperty("report", report);
        return result;
    }
}
