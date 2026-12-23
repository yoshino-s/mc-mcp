package dev.mcmcp.core.profiler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static dev.mcmcp.core.util.ReflectUtil.invoke;
import static dev.mcmcp.core.util.ReflectUtil.invokeStrict;

/** Optional spark 1.10 API. Resolve the live provider for each session (integrated servers can change). */
final class SparkAccess {
    static final String PROVIDER = "me.lucko.spark.api.SparkProvider";
    static final String COMMON = "me.lucko.spark.common.";
    private final Object platform;
    private final Object plugin;
    private final Object container;

    static SparkAccess current() throws Exception {
        Object api = ReflectUtil.invokeStatic(PROVIDER, "get");
        Object platform = ReflectUtil.getField(api, "platform");
        if (platform == null || Boolean.FALSE.equals(invoke(platform, "hasEnabled"))) {
            throw new IllegalStateException("No live spark platform. Wait for spark to start or join a world.");
        }
        return new SparkAccess(platform);
    }

    SparkAccess(Object platform) throws Exception {
        this.platform = platform;
        this.plugin = invokeStrict(platform, "getPlugin");
        this.container = invokeStrict(platform, "getSamplerContainer");
    }

    Path directory() throws Exception { return (Path) invokeStrict(plugin, "getPluginDirectory"); }

    Object active() throws Exception { return invokeStrict(container, "getActiveSampler"); }

    Object tickReporter() throws Exception { return invokeStrict(platform, "getTickReporter"); }

    boolean isClient() { return "CLIENT".equals(String.valueOf(invoke(invoke(plugin, "getPlatformInfo"), "getType"))); }

    JsonObject info() throws Exception {
        JsonObject out = new JsonObject();
        out.addProperty("version", String.valueOf(invokeStrict(plugin, "getVersion")));
        out.addProperty("platform", String.valueOf(invoke(invoke(plugin, "getPlatformInfo"), "getType")));
        out.addProperty("tick_reporter", tickReporter() != null);
        Object sampler = active();
        if (sampler != null) {
            JsonObject detail = new JsonObject();
            detail.addProperty("background", Boolean.TRUE.equals(invoke(sampler, "isRunningInBackground")));
            Object engine = invoke(sampler, "getType");
            detail.addProperty("engine", engine == null ? sampler.getClass().getSimpleName() : engine.toString());
            detail.addProperty("mode", String.valueOf(invoke(sampler, "getMode")));
            detail.addProperty("started_at_ms", ReflectUtil.asLong(invoke(sampler, "getStartTime"), 0));
            out.add("active_sampler", detail);
        }
        return out;
    }

    JsonObject health() throws Exception {
        JsonObject out = info();
        Object stats = invoke(platform, "getTickStatistics");
        JsonObject tps = new JsonObject();
        JsonObject mspt = new JsonObject();
        for (String window : new String[]{"5Sec", "10Sec", "1Min", "5Min", "15Min"}) {
            String key = window.replace("Sec", "s").replace("Min", "m");
            number(tps, key, invoke(stats, "tps" + window));
            if (Boolean.TRUE.equals(invoke(stats, "isDurationSupported"))) {
                Object average = invoke(stats, "duration" + window);
                if (average != null) mspt.add(key, averages(average));
            }
        }
        out.add("tps", tps);
        out.add("mspt", mspt);
        Object ping = invoke(invoke(platform, "getPingStatistics"), "getPingAverage");
        if (ping != null) out.add("ping_ms", averages(ping));
        JsonObject cpu = new JsonObject();
        for (String kind : new String[]{"process", "system"}) {
            for (String window : new String[]{"10Sec", "1Min", "15Min"}) {
                number(cpu, kind + "_" + window.replace("Sec", "s").replace("Min", "m"),
                        ReflectUtil.invokeStatic(COMMON + "monitor.cpu.CpuMonitor", kind + "Load" + window + "Avg"));
            }
        }
        out.add("cpu_fraction", cpu);
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        out.addProperty("heap_used_bytes", heap.getUsed());
        out.addProperty("heap_max_bytes", heap.getMax());
        JsonArray gc = new JsonArray();
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            JsonObject item = new JsonObject();
            item.addProperty("name", bean.getName());
            item.addProperty("collections", bean.getCollectionCount());
            item.addProperty("total_ms", bean.getCollectionTime());
            gc.add(item);
        }
        out.add("gc_since_jvm_start", gc);
        return out;
    }

    private static JsonObject averages(Object average) {
        JsonObject out = new JsonObject();
        for (String name : new String[]{"mean", "min", "max", "median", "percentile95th"}) {
            number(out, name.equals("percentile95th") ? "p95" : name, invoke(average, name));
        }
        return out;
    }

    private static void number(JsonObject out, String key, Object value) {
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) out.addProperty(key, n);
    }

    /** Configure everything before interrupting spark's own background mode. */
    Object builder(SparkIntegration.Options opts) throws Exception {
        samplerSlot(); // Check the stop path before taking ownership.
        Object builder = type("sampler.SamplerBuilder").getConstructor().newInstance();
        invokeStrict(builder, "mode", type("sampler.SamplerMode").getField(opts.mode().toUpperCase(Locale.ROOT)).get(null));
        invokeStrict(builder, "samplingInterval", (double) opts.interval());
        invokeStrict(builder, "ignoreSleeping", opts.ignoreSleeping());
        invokeStrict(builder, "forceJavaSampler", opts.forceJava());
        invokeStrict(builder, "allocLiveOnly", opts.liveOnly());
        Object dumper;
        if (opts.thread().isEmpty()) {
            dumper = invokeStrict(plugin, "getDefaultThreadDumper");
        } else if (opts.thread().equals("*")) {
            dumper = type("sampler.ThreadDumper").getField("ALL").get(null);
        } else {
            dumper = type("sampler.ThreadDumper$Specific").getConstructor(Set.class).newInstance(Set.of(opts.thread()));
            if (invokeStrict(dumper, "getThreads") instanceof Set<?> threads && threads.isEmpty()) {
                throw new IllegalArgumentException("No such live thread. Check mc_java_threads for its exact name.");
            }
        }
        invokeStrict(builder, "threadDumper", dumper);
        String grouper = switch (opts.grouping()) {
            case "pool" -> "BY_POOL";
            case "name" -> "BY_NAME";
            case "all" -> "AS_ONE";
            default -> throw new IllegalArgumentException("Expected grouping pool, name or all");
        };
        invokeStrict(builder, "threadGrouper", type("sampler.ThreadGrouper").getField(grouper).get(null));
        if (opts.threshold() > 0) {
            Object tickHook = invokeStrict(platform, "getTickHook");
            if (tickHook == null) throw new IllegalStateException("spark does not expose a tick hook here.");
            invokeStrict(builder, "ticksOver", opts.threshold(), tickHook);
        }
        return builder;
    }

    Object start(Object builder) throws Exception {
        Object sampler = invokeStrict(builder, "start", platform);
        try {
            invokeStrict(container, "setActiveSampler", sampler);
            return sampler;
        } catch (Exception failure) {
            invokeStrict(sampler, "stop", true);
            throw failure;
        }
    }

    // Use the same atomic slot as spark. Never stop a replacement installed via an in-game command.
    void stop(Object sampler, boolean cancel) throws Exception {
        if (!samplerSlot().compareAndSet(sampler, null)) throw new IllegalStateException("Sampler changed outside the bridge.");
        invokeStrict(sampler, "stop", cancel);
    }

    @SuppressWarnings("unchecked")
    private AtomicReference<Object> samplerSlot() {
        Object slot = ReflectUtil.getField(container, "activeSampler");
        if (!(slot instanceof AtomicReference<?>)) throw new IllegalStateException("Unsupported spark sampler container");
        return (AtomicReference<Object>) slot;
    }

    boolean restartBackground() throws Exception {
        if (active() != null || Boolean.FALSE.equals(invoke(platform, "hasEnabled"))) return false;
        return Boolean.TRUE.equals(invokeStrict(invokeStrict(platform, "getBackgroundSamplerManager"), "restartBackgroundSampler"));
    }

    private static Object legacyMergeMode() throws Exception {
        Object disambiguator = type("util.MethodDisambiguator").getConstructor().newInstance();
        return type("sampler.node.MergeMode").getMethod("sameMethod", disambiguator.getClass())
                .invoke(null, disambiguator);
    }

    // JavaDataAggregator.exportData shuts down the worker pool. JavaNodeExporter also merges
    // children in place. The normal toProto path is therefore only safe after stop().
    Object exportStopped(Object sampler) throws Exception {
        Object props = type("sampler.Sampler$ExportProps").getConstructor().newInstance();
        invokeStrict(props, "creator", creator());
        Object lookup = invokeStrict(platform, "createClassSourceLookup");
        invokeStrict(props, "classSourceLookup", (Supplier<Object>) () -> lookup);
        if (ReflectUtil.hasMethod(props, "mergeStrategy")) {
            invokeStrict(props, "mergeStrategy", type("sampler.java.MergeStrategy").getField("SAME_METHOD").get(null));
        } else {
            // 1.10.39 / 1.10.53 use a MergeMode supplier.
            Object merge = legacyMergeMode();
            invokeStrict(props, "mergeMode", (Supplier<Object>) () -> merge);
        }
        return invokeStrict(sampler, "toProto", platform, props);
    }

    Object snapshot(Object sampler) throws Exception {
        Object aggregator = ReflectUtil.getField(sampler, "dataAggregator");
        Object grouper = ReflectUtil.getField(aggregator, "threadGrouper");
        if (!(ReflectUtil.getField(aggregator, "threadData") instanceof Map<?, ?> nodes) || grouper == null) {
            throw new IllegalStateException("Live snapshots unavailable on this spark build. Analyze a saved report.");
        }
        var copies = new ArrayList<>();
        var constructor = type("sampler.node.ThreadNode").getConstructor(String.class);
        for (Object node : nodes.values()) {
            String group = (String) invokeStrict(node, "getThreadGroup");
            Object copy = constructor.newInstance(group);
            invokeStrict(copy, "merge", node);
            invokeStrict(copy, "setThreadLabel", invokeStrict(grouper, "getLabel", group));
            copies.add(copy);
        }
        Class<?> api = type("sampler.aggregator.DataAggregator");
        Object detached = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "exportData" -> copies;
                    case "getMetadata" -> invokeStrict(aggregator, "getMetadata");
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        Object proto = ReflectUtil.invokeStatic("me.lucko.spark.proto.SparkSamplerProtos$SamplerData", "newBuilder");
        invokeStrict(sampler, "writeMetadataToProto", proto, platform, creator(), null, detached);
        Object lookup = invokeStrict(platform, "createClassSourceLookup");
        if (ReflectUtil.hasClass(COMMON + "sampler.java.JavaNodeExporter")) {
            Object finder = invokeStrict(platform, "createClassFinder");
            Function<Object, Object> exporter;
            if ("JAVA".equals(String.valueOf(invokeStrict(sampler, "getType")))) {
                Object strategy = type("sampler.java.MergeStrategy").getField("SAME_METHOD").get(null);
                Object disambiguator = ReflectUtil.newInstance(COMMON + "util.MethodDisambiguator", finder);
                exporter = encoder -> ReflectUtil.newInstance(COMMON + "sampler.java.JavaNodeExporter", encoder, strategy, disambiguator);
            } else {
                exporter = encoder -> ReflectUtil.newInstance(COMMON + "sampler.async.AsyncNodeExporter", encoder);
            }
            invokeStrict(sampler, "writeDataToProto", proto, detached, exporter, lookup, (Supplier<Object>) () -> finder);
        } else {
            invokeStrict(sampler, "writeDataToProto", proto, detached, legacyMergeMode(), lookup);
        }
        return invokeStrict(proto, "build");
    }

    Object heap() throws Exception {
        Object data = creator();
        Object summary = type("heapdump.HeapDumpSummary").getMethod("createNew").invoke(null);
        if (ReflectUtil.findCompatibleMethod(summary.getClass(), "toProto", platform, data) != null) {
            return invokeStrict(summary, "toProto", platform, data);
        }
        // Earlier builds expect a CommandSender and only call toData() on it.
        Class<?> sender = type("command.sender.CommandSender");
        Object proxy = Proxy.newProxyInstance(sender.getClassLoader(), new Class<?>[]{sender}, (p, method, args) -> {
            if (method.getName().equals("toData")) return data;
            throw new UnsupportedOperationException(method.getName());
        });
        return invokeStrict(summary, "toProto", platform, proxy);
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        Class<?> cls = ReflectUtil.findClass(COMMON + name);
        if (cls == null) throw new ClassNotFoundException("Unsupported spark version, missing " + name);
        return cls;
    }

    private static Object creator() throws Exception {
        return type("command.sender.CommandSender$Data").getConstructor(String.class, UUID.class).newInstance("mcmcp", null);
    }
}
