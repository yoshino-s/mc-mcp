package dev.mcmcp.core.profiler;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.integrations.ModIntegration;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Server-thread lifecycle shared by the native tick profilers. */
abstract class TickProfilerIntegration implements ModIntegration {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");
    private static final List<String> ACTIONS = List.of("start", "status", "stop", "cancel", "analyze");
    private record Session(long started, int duration, String mode, Object token) {
        long elapsedMs() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }
    }
    private record Reply(JsonObject status, TickReport report) {}
    private Session session;
    private TickReport last;

    abstract String description();
    abstract List<String> modes();
    /** Identity unique to the native recording, including those started outside MCP. Null means idle. */
    abstract Object currentToken() throws Exception;
    abstract Object start(GameBridge bridge, String mode) throws Exception;
    abstract TickReport snapshot(GameBridge bridge, String mode, long elapsedMs) throws Exception;
    abstract void release() throws Exception;

    @Override public List<String> requiredModIds() { return List.of(id()); }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        String tool = id() + "_profile";
        var schema = JsonHelper.objectSchema()
                .enumProp("action", "Start a local timed sample, check status, stop and read, cancel, or analyze a live or completed sample.", ACTIONS, true)
                .intProp("duration", "Recording seconds (1-300, default 30)")
                .stringProp("query", "Case-insensitive filter on hotspot name, kind or dimension")
                .intProp("limit", "Maximum hotspots (1-50, default 10)");
        if (modes().size() > 1) schema.enumProp("mode", "Start mode (default " + modes().get(0) + ")", modes(), false);
        registry.register(new McpTool(tool, description(), id(), schema.build(), args -> run(bridge, config, args)));
        bridge.onServerStopping(this::shutdown);
        return List.of(tool);
    }

    private McpToolResult run(GameBridge bridge, McpBridgeConfig config, JsonObject args) throws Exception {
        String action = JsonHelper.getString(args, "action", "");
        if (!ACTIONS.contains(action)) return McpToolResult.error("Expected action " + ACTIONS);
        if (!action.equals("status") && !action.equals("analyze") && (!config.allowActions || !config.allowCommands)) {
            return McpToolResult.error("Profiler control requires allowActions and allowCommands.");
        }
        if (!bridge.hasIntegratedOrDedicatedServer()) return McpToolResult.error("This profiler needs a local Minecraft server.");
        String mode = JsonHelper.getString(args, "mode", modes().get(0));
        if (!modes().contains(mode)) return McpToolResult.error("Expected mode " + modes());
        int duration = boundedInt(args, "duration", 30, 300);
        int limit = boundedInt(args, "limit", 10, 50);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.requestTimeoutMs);
        Reply reply = bridge.runOnServerThread(() -> {
            if (System.nanoTime() - deadline >= 0) throw new IllegalStateException("Request expired before execution.");
            return handle(bridge, action, mode, duration);
        });
        if (reply.report != null) reply.report.analyze(reply.status, JsonHelper.getString(args, "query", ""), limit);
        return McpToolResult.json(reply.status);
    }

    private static int boundedInt(JsonObject args, String key, int fallback, int max) {
        if (!args.has(key)) return fallback;
        if (args.get(key).isJsonPrimitive() && args.getAsJsonPrimitive(key).isNumber()) {
            double value = args.get(key).getAsDouble();
            if (value >= 1 && value <= max && value == (int) value) return (int) value;
        }
        throw new IllegalArgumentException(key + " must be an integer in 1.." + max);
    }

    private Reply handle(GameBridge bridge, String action, String mode, int duration) throws Exception {
        Object token = currentToken();
        if (session != null && session.token != token) session = null;
        TickReport report = null;
        switch (action) {
            case "start" -> {
                if (token != null) throw new IllegalStateException(displayName() + " is already profiling.");
                token = start(bridge, mode);
                long started = System.nanoTime();
                session = new Session(started, duration, mode, token);
                last = null;
                CompletableFuture.delayedExecutor(duration, TimeUnit.SECONDS).execute(() -> expire(bridge, started));
            }
            case "stop", "cancel" -> {
                if (session == null) throw new IllegalStateException("No bridge-owned " + displayName() + " recording.");
                report = finish(bridge, action.equals("stop"));
                token = null;
            }
            case "analyze" -> {
                report = session == null ? last : snapshot(bridge, session.mode, session.elapsedMs());
                if (report == null) throw new IllegalStateException("No sample. Start a recording first.");
            }
        }
        JsonObject status = new JsonObject();
        status.addProperty("provider", id());
        status.addProperty("running", token != null);
        status.addProperty("owned", session != null);
        status.addProperty("has_report", last != null);
        if (session != null) {
            status.addProperty("mode", session.mode);
            status.addProperty("duration", session.duration);
            status.addProperty("elapsed_ms", session.elapsedMs());
        }
        return new Reply(status, report);
    }

    private TickReport finish(GameBridge bridge, boolean save) throws Exception {
        try {
            if (save) last = snapshot(bridge, session.mode, session.elapsedMs());
            return last;
        } finally {
            release();
            session = null;
        }
    }

    private void expire(GameBridge bridge, long started) {
        if (!bridge.hasIntegratedOrDedicatedServer()) return;
        try {
            bridge.runOnServerThread(() -> {
                if (session != null && session.started == started) {
                    if (session.token == currentToken()) finish(bridge, true);
                    else session = null;
                }
                return null;
            });
        } catch (Exception | LinkageError e) {
            LOGGER.warn("Could not finalize {} recording", displayName(), e);
        }
    }

    private void shutdown() {
        try {
            if (session != null && session.token == currentToken()) release();
        } catch (Exception | LinkageError e) {
            LOGGER.warn("Could not release {} recording", displayName(), e);
        } finally {
            session = null;
            last = null;
        }
    }
}
