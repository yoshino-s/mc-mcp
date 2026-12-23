package dev.mcmcp.core.profiler;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.zip.GZIPInputStream;

/** Offline analysis using the protobuf codec bundled by the installed spark mod. */
public final class SparkReport {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_NODES = 300_000;
    private static final int PATH_DEPTH = 8;

    private final String query;
    private final String threadFilter;
    private final int limit;

    private SparkReport(JsonObject options) {
        query = JsonHelper.getString(options, "query", "").trim().toLowerCase(Locale.ROOT);
        threadFilter = JsonHelper.getString(options, "thread", "").trim().toLowerCase(Locale.ROOT);
        limit = Math.max(1, Math.min(50, JsonHelper.getInt(options, "limit", 10)));
    }

    /** Both raw protobuf and gzip-wrapped files are supported. No viewer URL or server config is read out. */
    public static JsonObject analyze(byte[] bytes, String kind, JsonObject options) {
        String message = switch (kind) {
            case "profile" -> "SparkSamplerProtos$SamplerData";
            case "heap" -> "SparkHeapProtos$HeapData";
            default -> throw new IllegalArgumentException("Expected profile or heap");
        };
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("Empty spark report");
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("spark report exceeds 32 MiB");
        try {
            if (bytes.length > 1 && bytes[0] == 0x1f && bytes[1] == (byte) 0x8b) {
                try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                    bytes = gzip.readNBytes(MAX_BYTES + 1);
                }
                if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Expanded spark report exceeds 32 MiB");
            }
            Class<?> proto = ReflectUtil.findClass("me.lucko.spark.proto." + message);
            if (proto == null) throw new IllegalStateException("Install a compatible spark mod to decode this report");
            Object data = proto.getMethod("parseFrom", byte[].class).invoke(null, (Object) bytes);
            return analyze(data, options);
        } catch (IOException | ReflectiveOperationException e) {
            throw new IllegalArgumentException("Invalid or incompatible spark " + kind + " report", e);
        }
    }

    public static JsonObject analyze(Object data, JsonObject options) {
        if (data == null || !Boolean.TRUE.equals(get(data, "hasMetadata"))) {
            throw new IllegalArgumentException("Missing spark report metadata");
        }
        SparkReport analysis = new SparkReport(options);
        if (ReflectUtil.hasMethod(data, "getThreadsList")) return analysis.profile(data);
        if (ReflectUtil.hasMethod(data, "getEntriesList")) return analysis.heap(data);
        throw new IllegalArgumentException("Expected a spark SamplerData or HeapData message");
    }

    private JsonObject heap(Object data) {
        if (!threadFilter.isEmpty()) throw new IllegalArgumentException("Heap summaries have no thread labels");
        record Entry(String type, long bytes, long instances) {}
        List<?> entries = list(data, "getEntriesList");
        if (entries.size() > MAX_NODES) throw new IllegalArgumentException("Too many spark heap entries");
        List<Entry> matches = new ArrayList<>();
        long bytes = 0, instances = 0;
        for (Object entry : entries) {
            String type = (String) get(entry, "getType");
            long size = number(entry, "getSize");
            long count = number(entry, "getInstances");
            if (type.isEmpty() || size < 0 || count < 0) throw new IllegalArgumentException("Invalid spark heap entry");
            bytes = Math.addExact(bytes, size);
            instances = Math.addExact(instances, count);
            if (matches(type, query)) matches.add(new Entry(type, size, count));
        }
        matches.sort(Comparator.comparingLong(Entry::bytes).reversed().thenComparing(Entry::type));
        JsonArray classes = new JsonArray();
        for (Entry entry : matches.subList(0, Math.min(limit, matches.size()))) {
            JsonObject row = new JsonObject();
            row.addProperty("type", clip(entry.type));
            row.addProperty("instances", entry.instances);
            row.addProperty("bytes", entry.bytes);
            row.addProperty("percent", percent(entry.bytes, bytes));
            classes.add(row);
        }
        JsonObject out = new JsonObject();
        out.addProperty("kind", "heap");
        Object time = optional(get(data, "getMetadata"), "getGeneratedTime", null);
        if (time instanceof Number ms && ms.longValue() > 0) out.addProperty("generated_time_ms", ms);
        out.addProperty("total_bytes", bytes);
        out.addProperty("total_instances", instances);
        out.addProperty("class_count", entries.size());
        out.addProperty("matched_classes", matches.size());
        out.add("classes", classes);
        return out;
    }

    private record MethodKey(String name, String descriptor, String source) {}
    private static final class Cost {
        double self, inclusive;
        int active;
    }
    private static final class Frame {
        final MethodKey key;
        final Iterator<?> children;
        final Cost cost;
        final double reported;
        double childrenTotal;

        Frame(MethodKey key, Object node, Cost cost) {
            this.key = key;
            this.children = list(node, "getChildrenRefsList").iterator();
            this.cost = cost;
            this.reported = weight(node);
        }
    }
    private record Path(String thread, double self, List<String> frames, int depth) {}

    private final Map<MethodKey, Cost> methods = new HashMap<>();
    private final Map<String, Double> sources = new HashMap<>();
    private final PriorityQueue<Path> paths = new PriorityQueue<>(Comparator.comparingDouble(Path::self));
    private double total;
    private int nodeCount;
    private int adjustedFrames;

    private JsonObject profile(Object data) {
        JsonObject out = metadata(get(data, "getMetadata"));
        List<?> threads = list(data, "getThreadsList");
        if (threads.size() > 8192) throw new IllegalArgumentException("Too many spark thread groups");
        SourceLookup lookup = new SourceLookup(data);
        Map<String, Double> selected = new HashMap<>();
        double reportedTotal = 0;
        for (Object thread : threads) {
            String name = (String) get(thread, "getName");
            if (!threadFilter.equals("*") && !matches(name, threadFilter)) continue;
            Frame root = new Frame(null, thread, null);
            reportedTotal += root.reported;
            trace(name, list(thread, "getChildrenList"), root, lookup);
            double weight = Math.max(root.reported, root.childrenTotal);
            total += weight;
            selected.merge(name, weight, Double::sum);
        }
        out.addProperty("thread_count", threads.size());
        out.addProperty("matched_threads", selected.size());
        out.addProperty("total", total);
        if (total - reportedTotal > 1e-8 || adjustedFrames > 0) {
            out.addProperty("reported_total", reportedTotal);
            out.addProperty("adjusted_frames", adjustedFrames);
            out.addProperty("weight_warning", "Some spark counters were lower than their children. "
                    + "Totals and percentages use the larger weight at each level and may be approximate.");
        }
        out.add("threads", ranked(selected, "name", "total"));
        out.addProperty("matched_methods", methods.size());
        out.add("hot_self", hot(false));
        out.add("hot_inclusive", hot(true));
        out.add("hot_paths", hotPaths());
        out.add("sources", ranked(sources, "source", "self"));
        Map<?, ?> windows = (Map<?, ?>) optional(data, "getTimeWindowStatisticsMap", Map.of());
        out.addProperty("window_count", windows.size());
        out.add("slowest_windows", slowest(windows));
        return out;
    }

    // spark snapshots its rolling one-minute statistics at the end of each recording window.
    // A short recording can therefore contain metrics from before the profiler started.
    private JsonArray slowest(Map<?, ?> windows) {
        record Window(long start, long end, double max, double median, double tps) {}
        if (windows.size() > 8192) throw new IllegalArgumentException("Too many spark time windows");
        List<Window> measured = new ArrayList<>();
        for (Object stats : windows.values()) {
            double max = (double) get(stats, "getMsptMax");
            if (Double.isFinite(max) && max > 0) {
                measured.add(new Window(number(stats, "getStartTime"), number(stats, "getEndTime"),
                        max, (double) get(stats, "getMsptMedian"), (double) get(stats, "getTps")));
            }
        }
        measured.sort(Comparator.comparingDouble(Window::max).reversed().thenComparingLong(Window::start));
        JsonArray rows = new JsonArray();
        for (Window window : measured.subList(0, Math.min(measured.size(), limit))) {
            JsonObject row = new JsonObject();
            row.addProperty("start_time_ms", window.start);
            row.addProperty("end_time_ms", window.end);
            row.addProperty("mspt_max_1m", window.max);
            if (Double.isFinite(window.median)) row.addProperty("mspt_median_1m", window.median);
            if (Double.isFinite(window.tps)) row.addProperty("tps_1m", window.tps);
            rows.add(row);
        }
        return rows;
    }

    private static JsonObject metadata(Object meta) {
        String mode = get(meta, "getSamplerMode").toString().toLowerCase(Locale.ROOT);
        long interval = number(meta, "getInterval");
        JsonObject out = new JsonObject();
        out.addProperty("kind", "profile");
        out.addProperty("mode", mode);
        out.addProperty("engine", String.valueOf(optional(meta, "getSamplerEngine", "unknown")).toLowerCase(Locale.ROOT));
        if ("allocation".equals(mode)) {
            out.addProperty("unit", "bytes");
            out.addProperty("interval_bytes", interval);
        } else if ("execution".equals(mode) || "lock".equals(mode)) {
            out.addProperty("unit", "ms");
            out.addProperty("interval_ms", interval / 1000d);
        } else {
            throw new IllegalArgumentException("Unsupported spark sampler mode");
        }
        long start = number(meta, "getStartTime"), end = number(meta, "getEndTime");
        out.addProperty("start_time_ms", start);
        if (end >= start) out.addProperty("duration_ms", end - start);
        out.addProperty("ticks", number(meta, "getNumberOfTicks"));
        Object aggregator = get(meta, "getDataAggregator");
        if ("TICKED".equals(get(aggregator, "getType").toString())) {
            out.addProperty("only_ticks_over_ms", number(aggregator, "getTickLengthThreshold") / 1000d);
            out.addProperty("included_ticks", number(aggregator, "getNumberOfIncludedTicks"));
        }
        return out;
    }

    /** spark stores a flat table per thread. A DFS lets us count a recursive method's inclusive cost only once. */
    private void trace(String name, List<?> nodes, Frame root, SourceLookup lookup) {
        if (nodes.size() > MAX_NODES - nodeCount) throw new IllegalArgumentException("Too many spark stack frames");
        nodeCount += nodes.size();

        BitSet visited = new BitSet(nodes.size());
        Deque<Frame> stack = new ArrayDeque<>();
        stack.push(root);
        while (true) {
            Frame frame = stack.peek();
            if (frame.children.hasNext()) {
                int id = (Integer) frame.children.next();
                if (id < 0 || id >= nodes.size() || visited.get(id)) {
                    throw new IllegalArgumentException("Invalid or repeated spark stack frame reference");
                }
                visited.set(id);
                Object node = nodes.get(id);
                MethodKey key = lookup.key(node);
                Cost cost = null;
                if (matches(key.name, query) || matches(key.source, query)) {
                    cost = methods.computeIfAbsent(key, k -> new Cost());
                    cost.active++;
                }
                stack.push(new Frame(key, node, cost));
                continue;
            }
            if (frame == root) break;

            // A live export can have a stale counter anywhere in the tree. Reconcile from
            // leaves up before subtracting children, including those hidden by a query.
            double inclusive = Math.max(frame.reported, frame.childrenTotal);
            if (inclusive - frame.reported > 1e-8) adjustedFrames++;
            if (frame.cost != null) {
                if (--frame.cost.active == 0) frame.cost.inclusive += inclusive;
                double self = inclusive - frame.childrenTotal;
                if (self > 1e-8) {
                    frame.cost.self += self;
                    if (!frame.key.source.isEmpty()) sources.merge(frame.key.source, self, Double::sum);
                    rememberPath(name, self, stack);
                }
            }
            stack.pop();
            stack.peek().childrenTotal += inclusive;
        }
        if (visited.cardinality() != nodes.size()) throw new IllegalArgumentException("Unreachable spark stack frames");
    }

    private static double weight(Object node) {
        double sum = 0;
        for (Object value : list(node, "getTimesList")) {
            double weight = (Double) value;
            if (!(weight >= 0) || weight > Long.MAX_VALUE) throw new IllegalArgumentException("Invalid spark sample weight");
            sum += weight;
        }
        return sum;
    }

    private void rememberPath(String thread, double self, Deque<Frame> stack) {
        if (paths.size() >= limit) {
            if (paths.peek().self >= self) return;
            paths.remove();
        }
        List<String> frames = new ArrayList<>(PATH_DEPTH);
        for (Frame frame : stack) {
            if (frame.key == null || frames.size() == PATH_DEPTH) break;
            frames.add(0, clip(frame.key.name));
        }
        paths.add(new Path(clip(thread), self, frames, stack.size() - 1));
    }

    private JsonArray hotPaths() {
        JsonArray rows = new JsonArray();
        paths.stream().sorted(Comparator.comparingDouble(Path::self).reversed()).forEach(path -> {
            JsonObject row = new JsonObject();
            row.addProperty("thread", path.thread);
            row.addProperty("self", path.self);
            row.addProperty("self_percent", percent(path.self, total));
            row.addProperty("omitted_callers", path.depth - path.frames.size());
            JsonArray frames = new JsonArray();
            path.frames.forEach(frames::add);
            row.add("frames", frames);
            rows.add(row);
        });
        return rows;
    }

    private JsonArray hot(boolean inclusive) {
        JsonArray rows = new JsonArray();
        Comparator<Map.Entry<MethodKey, Cost>> rank = Comparator.comparingDouble(
                entry -> inclusive ? entry.getValue().inclusive : entry.getValue().self);
        methods.entrySet().stream().filter(e -> inclusive ? e.getValue().inclusive > 0 : e.getValue().self > 0)
                .sorted(rank.reversed().thenComparing(e -> e.getKey().name)
                        .thenComparing(e -> e.getKey().descriptor).thenComparing(e -> e.getKey().source))
                .limit(limit).forEach(e -> {
                    MethodKey key = e.getKey();
                    Cost cost = e.getValue();
                    JsonObject row = new JsonObject();
                    row.addProperty("method", clip(key.name));
                    if (!key.descriptor.isEmpty()) row.addProperty("descriptor", clip(key.descriptor));
                    if (!key.source.isEmpty()) row.addProperty("source", clip(key.source));
                    row.addProperty("self", cost.self);
                    row.addProperty("self_percent", percent(cost.self, total));
                    row.addProperty("inclusive", cost.inclusive);
                    row.addProperty("inclusive_percent", percent(cost.inclusive, total));
                    rows.add(row);
                });
        return rows;
    }

    private JsonArray ranked(Map<String, Double> entries, String label, String metric) {
        JsonArray rows = new JsonArray();
        entries.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                .thenComparing(Map.Entry::getKey)).limit(limit).forEach(e -> {
                    JsonObject row = new JsonObject();
                    row.addProperty(label, clip(e.getKey()));
                    row.addProperty(metric, e.getValue());
                    row.addProperty("percent", percent(e.getValue(), total));
                    rows.add(row);
                });
        return rows;
    }

    private record SourceLookup(Map<?, ?> classes, Map<?, ?> methods, Map<?, ?> lines) {
        SourceLookup(Object data) {
            this((Map<?, ?>) get(data, "getClassSourcesMap"), (Map<?, ?>) get(data, "getMethodSourcesMap"),
                    (Map<?, ?>) get(data, "getLineSourcesMap"));
        }
        MethodKey key(Object node) {
            String cls = (String) get(node, "getClassName");
            String name = (String) get(node, "getMethodName");
            String desc = (String) get(node, "getMethodDesc");
            String source = null;
            if (!desc.isEmpty() && !methods.isEmpty()) source = (String) methods.get(cls + ";" + name + ";" + desc);
            if (source == null && !lines.isEmpty()) source = (String) lines.get(cls + ";" + number(node, "getLineNumber"));
            if (source == null) source = (String) classes.get(cls);
            return new MethodKey(cls.isEmpty() ? name : cls + "." + name, desc, source == null ? "" : source);
        }
    }

    private static boolean matches(String value, String filter) {
        return filter.isEmpty() || value.toLowerCase(Locale.ROOT).contains(filter);
    }

    private static double percent(double value, double total) {
        return total > 0 ? Math.round(value / total * 10000d) / 100d : 0;
    }

    private static String clip(String value) {
        return value.length() <= 240 ? value : value.substring(0, 239) + "…";
    }

    // A profile can contain hundreds of thousands of nodes. Resolve generated getters once per class.
    private static final ClassValue<Map<String, Method>> GETTERS = new ClassValue<>() {
        @Override protected Map<String, Method> computeValue(Class<?> type) {
            Map<String, Method> result = new HashMap<>();
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() == 0) result.put(method.getName(), method);
            }
            return result;
        }
    };

    private static Object get(Object target, String name) {
        Object value = optional(target, name, null);
        if (value == null) throw new IllegalArgumentException("Incompatible spark report, missing " + name);
        return value;
    }

    private static Object optional(Object target, String name, Object fallback) {
        Method method = GETTERS.get(target.getClass()).get(name);
        if (method == null) return fallback;
        try {
            return method.invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Cannot read spark report field " + name, e);
        }
    }

    private static long number(Object target, String name) {
        return ((Number) get(target, name)).longValue();
    }

    private static List<?> list(Object target, String name) {
        return (List<?>) get(target, name);
    }
}
