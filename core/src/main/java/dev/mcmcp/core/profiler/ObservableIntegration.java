package dev.mcmcp.core.profiler;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static dev.mcmcp.core.util.ReflectUtil.invokeStrict;

/** Observable's native per-entity and per-block timers. The mod's normal stop path uploads the profile. */
public final class ObservableIntegration extends TickProfilerIntegration {
    private static final String MOD = "observable.Observable";
    private static final String PROFILER = "observable.server.Profiler";
    private static final String TIMING = PROFILER + "$TimingData";

    @Override public String id() { return "observable"; }
    @Override public String displayName() { return "Observable"; }
    @Override String description() {
        return "Profile server entities, ticking blocks and fluids with Observable. Rank locations by total time locally, without uploading.";
    }
    @Override List<String> modes() { return List.of("entities"); }

    @Override public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded(id()) && ReflectUtil.hasClass(MOD)
                && ReflectUtil.hasClass(PROFILER) && ReflectUtil.hasClass(TIMING);
    }

    private Object profiler() throws Exception {
        // Enumerating Observable's methods resolves client-only GUI types on a dedicated server.
        Object delegate = ReflectUtil.getStaticField(MOD, "PROFILER$delegate");
        if (delegate == null) throw new IllegalStateException("Unsupported Observable profiler API.");
        return invokeStrict(delegate, "getValue");
    }

    @Override Object currentToken() throws Exception {
        Object profiler = profiler();
        return (boolean) invokeStrict(profiler, "getNotProcessing") ? null : invokeStrict(profiler, "getServerTraceMap");
    }

    @Override Object start(GameBridge bridge, String mode) throws Exception {
        Object profiler = profiler();
        // Verify the local stop path before starting a recording.
        profiler.getClass().getMethod("setNotProcessing", boolean.class);
        try {
            if (ReflectUtil.findCompatibleMethod(profiler.getClass(), "startRunning", false) != null) {
                invokeStrict(profiler, "startRunning", false);
            } else {
                // Observable 2 requires a network packet context in startRunning. Enable its native mixin
                // timers directly and supply the same per-recording marker without simulating a player.
                Object marker = ReflectUtil.findClass("observable.server.TraceMap").getConstructor().newInstance();
                clearMaps(profiler);
                invokeStrict(profiler, "setServerTraceMap", marker);
                invokeStrict(profiler, "setStartingTicks", bridge.getServerTickCount());
                invokeStrict(profiler, "setNotProcessing", false);
            }
            return invokeStrict(profiler, "getServerTraceMap");
        } catch (Exception | LinkageError e) {
            invokeStrict(profiler, "setNotProcessing", true);
            throw e;
        }
    }

    @Override TickReport snapshot(GameBridge bridge, String mode, long elapsedMs) throws Exception {
        Object profiler = profiler();
        int ticks = bridge.getServerTickCount() - (int) invokeStrict(profiler, "getStartingTicks");
        TickReport report = new TickReport(mode, elapsedMs, ticks);
        Timings timings = new Timings(ReflectUtil.findClass(TIMING));
        timings.collect(report, bridge, null, (Map<?, ?>) invokeStrict(profiler, "getTimingsMap"));
        Map<?, ?> blocks = (Map<?, ?>) invokeStrict(profiler, "getBlockTimingsMap");
        for (var dimension : blocks.entrySet()) {
            timings.collect(report, bridge, dimension.getKey(), (Map<?, ?>) dimension.getValue());
        }
        return report;
    }

    record Timings(Method getTime, Method getTicks, Method getName) {
        Timings(Class<?> type) throws NoSuchMethodException {
            this(type.getMethod("getTime"), type.getMethod("getTicks"), type.getMethod("getName"));
        }

        void collect(TickReport report, GameBridge bridge, Object dimension, Map<?, ?> timings) throws Exception {
            for (var entry : timings.entrySet()) {
                Object data = entry.getValue();
                String name = (String) getName.invoke(data);
                var target = bridge.describeProfileTarget(entry.getKey(), dimension, name);
                report.add(target, (long) getTime.invoke(data), (int) getTicks.invoke(data));
            }
        }
    }

    @Override void release() throws Exception {
        Object profiler = profiler();
        // No tagged sampler thread was started. Stop the native timing hooks and release world references.
        invokeStrict(profiler, "setNotProcessing", true);
        clearMaps(profiler);
    }

    private static void clearMaps(Object profiler) throws Exception {
        ((Map<?, ?>) invokeStrict(profiler, "getTimingsMap")).clear();
        ((Map<?, ?>) invokeStrict(profiler, "getBlockTimingsMap")).clear();
    }
}
