package dev.mcmcp.core.profiler;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Fabric Carpet's native section and entity profiling modes. */
public final class CarpetIntegration extends TickProfilerIntegration {
    private static final String PROFILER = "carpet.utils.CarpetProfiler";

    @Override public String id() { return "carpet"; }
    @Override public String displayName() { return "Carpet"; }
    @Override String description() {
        return "Profile Carpet tick sections or entity and block entity types by dimension. Returns local timing hotspots.";
    }
    @Override List<String> modes() { return List.of("ticks", "entities"); }
    @Override public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded(id()) && ReflectUtil.hasClass(PROFILER);
    }

    private static Object field(String name) {
        return Objects.requireNonNull(ReflectUtil.getStaticField(PROFILER, name), "Missing CarpetProfiler." + name);
    }

    @Override Object currentToken() {
        if ((int) field("tick_health_requested") == 0) return null;
        // Treat a recording with no requester as externally owned.
        return Objects.requireNonNullElse(ReflectUtil.getStaticField(PROFILER, "currentRequester"), Boolean.TRUE);
    }

    @Override Object start(GameBridge bridge, String mode) throws Exception {
        Object source = Objects.requireNonNull(bridge.getProfilerCommandSource(), "Missing Carpet command source");
        Class<?> type = ReflectUtil.findClass(PROFILER);
        type.getMethod("cleanup_tick_report");
        type.getDeclaredField("currentRequester");
        String name = mode.equals("ticks") ? "prepare_tick_report" : "prepare_entity_report";
        // Carpet clears its maps at the tick limit. Reserve enough ticks for a full wall-clock sample
        // including accelerated servers, then stop explicitly via cleanup_tick_report.
        int ceiling = 1_000_000;
        Method prepare = ReflectUtil.findCompatibleMethod(type, name, source, ceiling);
        if (prepare == null) throw new NoSuchMethodException("Missing CarpetProfiler." + name);
        prepare.invoke(null, source, ceiling);
        return source;
    }

    @Override TickReport snapshot(GameBridge bridge, String mode, long elapsedMs) {
        int ticks = (int) field("tick_health_requested") - (int) field("tick_health_elapsed");
        TickReport report = new TickReport(mode, elapsedMs, ticks);
        Map<?, ?> sections = (Map<?, ?>) field("SECTION_STATS");
        if (sections.get("tick") instanceof Number tick) report.setTickNanos(tick.longValue());
        if (mode.equals("ticks")) {
            for (var entry : sections.entrySet()) {
                String name = entry.getKey().toString();
                if (!name.equals("tick")) {
                    report.add(new GameBridge.ProfileTarget("section", name, null, null, null),
                            ((Number) entry.getValue()).longValue(), 0);
                }
            }
        } else {
            Map<?, ?> times = (Map<?, ?>) field("ENTITY_TIMES");
            Map<?, ?> counts = (Map<?, ?>) field("ENTITY_COUNT");
            for (var entry : times.entrySet()) {
                // The key is Apache Commons Pair<Level, EntityType | BlockEntityType>.
                if (entry.getKey() instanceof Map.Entry<?, ?> pair) {
                    var target = bridge.describeProfileTarget(pair.getValue(), pair.getKey(), null);
                    report.add(target, ((Number) entry.getValue()).longValue(), ReflectUtil.asLong(counts.get(pair), 0));
                }
            }
        }
        return report;
    }

    @Override void release() throws Exception {
        ReflectUtil.findClass(PROFILER).getMethod("cleanup_tick_report").invoke(null);
    }
}
