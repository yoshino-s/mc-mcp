package dev.mcmcp.core.profiler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.management.GarbageCollectionNotificationInfo;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;

import static dev.mcmcp.core.util.ReflectUtil.invokeStrict;

/** A bounded listener on spark's real tick durations. Only the copy/append runs on the game thread. */
final class SparkTicks {
    private final double[] samples = new double[32768];
    private final long[] offsets = new long[samples.length];
    private final int threshold;
    private final long start = System.nanoTime();
    private final long startUptime = ManagementFactory.getRuntimeMXBean().getUptime();
    private final long gcStart = gcTime();
    private int count;
    private Object callback;
    private Object reporter;
    private long duration;
    private long gc;
    private record GcEvent(String name, String cause, long offset, long duration) {}
    private final PriorityQueue<GcEvent> gcEvents = new PriorityQueue<>(Comparator.comparingLong(GcEvent::duration));
    private Object gcMonitor;
    private int gcCount;
    private boolean gcSupported;
    private boolean stopped;

    SparkTicks(int threshold) { this.threshold = threshold; }

    void attach(Object reporter) throws Exception {
        if (reporter == null) throw new IllegalStateException("No spark tick reporter on this platform.");
        Class<?> type = ReflectUtil.findClass(SparkAccess.COMMON + "tick.TickReporter$Callback");
        if (type == null) throw new IllegalStateException("Unsupported spark tick reporter.");
        this.reporter = reporter;
        callback = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "onTick" -> { accept(((Number) args[0]).doubleValue()); yield null; }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "MC MCP spark tick listener";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        invokeStrict(reporter, "addCallback", callback);
        // Correlate tick offsets and GC times on the same JVM clock. Some spark builds lack the listener API.
        String monitor = SparkAccess.COMMON + "monitor.memory.GarbageCollectionMonitor";
        Class<?> listener = ReflectUtil.findClass(monitor + "$Listener");
        if (listener == null) return;
        try {
            Object hook = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener}, (p, method, args) -> {
                if (method.getName().equals("onGc") && args[0] instanceof GarbageCollectionNotificationInfo event) {
                    var info = event.getGcInfo();
                    acceptGc(event.getGcName(), event.getGcCause(), info.getStartTime() - startUptime, info.getDuration());
                }
                return null;
            });
            gcMonitor = ReflectUtil.newInstance(monitor);
            invokeStrict(gcMonitor, "addListener", hook);
            gcSupported = true;
        } catch (Exception | LinkageError unavailable) {
            ReflectUtil.invoke(gcMonitor, "close");
            gcMonitor = null;
        }
    }

    synchronized void acceptGc(String name, String cause, long offset, long duration) {
        if (stopped || offset < 0) return;
        ++gcCount;
        gcEvents.add(new GcEvent(name, cause, offset, duration));
        if (gcEvents.size() > 50) gcEvents.remove();
    }

    synchronized void accept(double ms) {
        if (stopped || ms < 0 || !Double.isFinite(ms)) return;
        int index = count++ % samples.length;
        samples[index] = ms;
        offsets[index] = elapsed();
    }

    void detach() throws Exception {
        synchronized (this) {
            stopped = true;
            duration = elapsed();
            gc = gcTime() - gcStart;
        }
        try {
            invokeStrict(reporter, "removeCallback", callback);
        } finally {
            reporter = null;
            callback = null;
            if (gcMonitor != null) invokeStrict(gcMonitor, "close");
            gcMonitor = null;
        }
    }

    private long elapsed() { return (System.nanoTime() - start) / 1_000_000; }

    private static long gcTime() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(b -> Math.max(0, b.getCollectionTime())).sum();
    }

    synchronized JsonObject analyze(int limit) {
        JsonObject out = new JsonObject();
        out.addProperty("kind", "ticks");
        out.addProperty("duration_ms", stopped ? duration : elapsed());
        out.addProperty("gc_ms", stopped ? gc : gcTime() - gcStart);
        out.addProperty("gc_monitor", gcSupported);
        out.addProperty("gc_event_count", gcCount);
        JsonArray collections = new JsonArray();
        gcEvents.stream().sorted(gcEvents.comparator().reversed()).limit(limit).forEach(gc -> {
            JsonObject item = new JsonObject();
            item.addProperty("collector", gc.name);
            item.addProperty("cause", gc.cause);
            item.addProperty("offset_ms", gc.offset);
            item.addProperty("duration_ms", gc.duration);
            collections.add(item);
        });
        out.add("gc_events", collections);
        out.addProperty("threshold_ms", threshold);
        int size = Math.min(samples.length, count);
        out.addProperty("ticks", count);
        out.addProperty("sampled_ticks", size);
        out.addProperty("truncated", size < count);
        int slow = 0;
        var peaks = new PriorityQueue<Integer>(Comparator.comparingDouble(i -> samples[i]));
        for (int i = 0; i < size; ++i) {
            if (samples[i] > threshold) {
                ++slow;
                peaks.add(i);
                if (peaks.size() > limit) peaks.remove();
            }
        }
        out.addProperty("slow_ticks", slow);
        if (size > 0) {
            double[] sorted = Arrays.copyOf(samples, size);
            Arrays.sort(sorted);
            out.addProperty("mean_ms", Arrays.stream(sorted).average().orElseThrow());
            for (int p : new int[]{50, 95, 99}) {
                out.addProperty("p" + p + "_ms", sorted[(int) Math.ceil(size * p / 100d) - 1]);
            }
            out.addProperty("max_ms", sorted[size - 1]);
        }
        JsonArray events = new JsonArray();
        peaks.stream().sorted(peaks.comparator().reversed()).forEach(i -> {
            JsonObject event = new JsonObject();
            event.addProperty("offset_ms", offsets[i]);
            event.addProperty("ms", samples[i]);
            events.add(event);
        });
        out.add("spikes", events);
        return out;
    }
}
