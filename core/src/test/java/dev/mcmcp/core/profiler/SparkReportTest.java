package dev.mcmcp.core.profiler;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SparkReportTest {
    // Public getters mirror spark's generated protobuf messages without loading a mod in core tests.
    record Meta(String getSamplerMode, int getInterval) {
        public String getSamplerEngine() { return "JAVA"; }
        public long getStartTime() { return 10; }
        public long getEndTime() { return 1010; }
        public int getNumberOfTicks() { return 20; }
        public Meta getDataAggregator() { return this; }
        public String getType() { return "TICKED"; }
        public long getTickLengthThreshold() { return 50_000; }
        public int getNumberOfIncludedTicks() { return 3; }
        public String getComment() { throw new AssertionError("Private metadata"); }
        public Object getServerConfigurationsMap() { throw new AssertionError("Private metadata"); }
    }

    record Profile(Meta getMetadata, List<ThreadNode> getThreadsList) {
        public boolean hasMetadata() { return true; }
        public Map<String, String> getClassSourcesMap() { return Map.of("test.A", "base"); }
        public Map<String, String> getMethodSourcesMap() { return Map.of("test.A;tick;()V", "mixin"); }
        public Map<String, String> getLineSourcesMap() { return Map.of("test.A;15", "modded"); }
        public Map<Integer, Window> getTimeWindowStatisticsMap() {
            return Map.of(0, new Window(10, 420, 10, 3, 20),
                    1, new Window(420, 1010, 100, 8, 19.8),
                    2, new Window(0, 0, 0, 0, 0));
        }
    }

    record Window(long getStartTime, long getEndTime, double getMsptMax, double getMsptMedian, double getTps) {}

    record ThreadNode(String getName, List<Double> getTimesList, List<Node> getChildrenList,
                      List<Integer> getChildrenRefsList) {}

    record Node(String getMethodName, List<Double> getTimesList, List<Integer> getChildrenRefsList) {
        public String getClassName() { return "test.A"; }
        public String getMethodDesc() { return getMethodName.equals("tick") ? "()V" : ""; }
        public int getLineNumber() { return getMethodName.equals("run") ? 15 : 10; }
    }

    record Heap(List<Entry> getEntriesList) {
        public boolean hasMetadata() { return true; }
        public Heap getMetadata() { return this; }
        public long getGeneratedTime() { return 500; }
    }

    record Entry(String getType, long getSize, int getInstances) {}

    private static final Meta EXECUTION = new Meta("EXECUTION", 4000);

    private static Profile profile() {
        ThreadNode server = new ThreadNode("Server thread", List.of(40d, 60d), List.of(
                new Node("run", List.of(20d, 40d), List.of()),
                new Node("tick", List.of(30d, 50d), List.of(0)),
                new Node("tick", List.of(40d, 60d), List.of(1))), List.of(2));
        ThreadNode worker = new ThreadNode("Worker", List.of(50d), List.of(
                new Node("other", List.of(50d), List.of())), List.of(0));
        return new Profile(EXECUTION, List.of(server, worker));
    }

    private static JsonObject first(JsonObject result, String key) {
        return result.getAsJsonArray(key).get(0).getAsJsonObject();
    }

    @Test
    void aggregatesWindowsAndRecursiveStacksOnceAndRanksSources() {
        JsonObject result = SparkReport.analyze(profile(), null);
        assertEquals("ms", result.get("unit").getAsString());
        assertEquals(4, result.get("interval_ms").getAsInt());
        assertEquals(1000, result.get("duration_ms").getAsLong());
        assertEquals(50, result.get("only_ticks_over_ms").getAsInt());
        assertEquals(3, result.get("included_ticks").getAsInt());
        assertEquals(3, result.get("window_count").getAsInt());
        assertEquals(2, result.getAsJsonArray("slowest_windows").size());
        assertEquals(100, first(result, "slowest_windows").get("mspt_max_1m").getAsInt());
        assertEquals(19.8, first(result, "slowest_windows").get("tps_1m").getAsDouble());
        assertEquals(150, result.get("total").getAsInt());
        assertEquals(2, result.get("matched_threads").getAsInt());
        assertEquals("Server thread", first(result, "threads").get("name").getAsString());
        JsonObject self = first(result, "hot_self");
        assertEquals("test.A.run", self.get("method").getAsString());
        assertEquals(40, self.get("self_percent").getAsInt());
        JsonObject inclusive = first(result, "hot_inclusive");
        assertEquals("test.A.tick", inclusive.get("method").getAsString());
        assertEquals("mixin", inclusive.get("source").getAsString());
        assertEquals(40, inclusive.get("self").getAsInt());
        assertEquals(100, inclusive.get("inclusive").getAsInt());
        assertEquals(66.67, inclusive.get("inclusive_percent").getAsDouble());
        assertEquals("modded", first(result, "sources").get("source").getAsString());
        assertEquals(3, result.getAsJsonArray("sources").size());
        var path = first(result, "hot_paths").getAsJsonArray("frames");
        assertEquals(3, path.size());
        assertEquals("test.A.run", path.get(2).getAsString());
    }

    @Test
    void accountsForFinalSamplesExportedAfterTheThreadCounter() {
        var thread = new ThreadNode("Server thread", List.of(5000d), List.of(
                new Node("run", List.of(5004d), List.of(1)),
                new Node("park", List.of(4708d), List.of())), List.of(0));
        JsonObject options = new JsonObject();
        options.addProperty("query", "run");
        JsonObject result = SparkReport.analyze(new Profile(EXECUTION, List.of(thread)), options);
        assertEquals(5000, result.get("reported_total").getAsInt());
        assertEquals(5004, result.get("total").getAsInt());
        assertEquals(5004, first(result, "threads").get("total").getAsInt());
        assertEquals(100, first(result, "hot_inclusive").get("inclusive_percent").getAsDouble());
        assertEquals(296, first(result, "hot_self").get("self").getAsInt());
    }

    @Test
    void reconcilesStaleParentCountersFromLeavesWithoutCreatingPhantomSelfCosts() {
        var thread = new ThreadNode("Server thread", List.of(1200d), List.of(
                new Node("run", List.of(1200d), List.of(1)),
                new Node("wait", List.of(2000d), List.of(2)),
                new Node("park", List.of(4480d), List.of())), List.of(0));
        JsonObject result = SparkReport.analyze(new Profile(EXECUTION, List.of(thread)), null);
        assertTrue(result.has("weight_warning"));
        assertEquals(2, result.get("adjusted_frames").getAsInt());
        assertEquals(4480, result.get("total").getAsInt());
        assertEquals(1, result.getAsJsonArray("hot_self").size());
        result.getAsJsonArray("hot_inclusive").forEach(row ->
                assertEquals(100, row.getAsJsonObject().get("inclusive_percent").getAsDouble()));
    }

    @Test
    void filtersByThreadAndSourceWithoutRebasingQueryPercentages() {
        JsonObject options = new JsonObject();
        options.addProperty("thread", "SERVER");
        options.addProperty("query", "MiXiN");
        options.addProperty("limit", 1);
        JsonObject result = SparkReport.analyze(new Profile(new Meta("ALLOCATION", 512),
                profile().getThreadsList), options);
        assertEquals("bytes", result.get("unit").getAsString());
        assertEquals(512, result.get("interval_bytes").getAsInt());
        assertEquals(100, result.get("total").getAsInt());
        assertEquals(1, result.get("matched_threads").getAsInt());
        assertEquals(1, result.get("matched_methods").getAsInt());
        assertEquals(40, first(result, "hot_self").get("self_percent").getAsInt());
        assertEquals(1, result.getAsJsonArray("hot_paths").size());
        options.addProperty("thread", "unknown");
        assertTrue(SparkReport.analyze(profile(), options).getAsJsonArray("hot_self").isEmpty());
    }

    @Test
    void limitsVeryDeepCallPathsWithoutRecursing() {
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i < 5000; i++) nodes.add(new Node("tick", List.of(1d), i > 0 ? List.of(i - 1) : List.of()));
        var deep = new ThreadNode("thread", List.of(1d), nodes, List.of(nodes.size() - 1));
        JsonObject result = SparkReport.analyze(new Profile(EXECUTION, List.of(deep)), null);
        assertEquals(1, first(result, "hot_self").get("inclusive").getAsInt());
        assertEquals(4992, first(result, "hot_paths").get("omitted_callers").getAsInt());
    }

    @Test
    void rejectsMalformedTreesAndInvalidInput() {
        for (Node node : List.of(new Node("cycle", List.of(1d), List.of(0)),
                new Node("outOfRange", List.of(1d), List.of(5)),
                new Node("invalid", List.of(Double.NaN), List.of()))) {
            var thread = new ThreadNode("test", List.of(1d), List.of(node), List.of(0));
            assertThrows(IllegalArgumentException.class,
                    () -> SparkReport.analyze(new Profile(EXECUTION, List.of(thread)), null));
        }
        assertThrows(IllegalArgumentException.class, () -> SparkReport.analyze(new byte[0], "heap", null));
        assertThrows(IllegalArgumentException.class, () -> SparkReport.analyze(new byte[]{31, -117}, "profile", null));
    }

    @Test
    void filtersHeapTypesAndPreservesLongTotals() {
        Heap heap = new Heap(List.of(new Entry("java.lang.String", 2_500_000_000L, 100),
                new Entry("test.A", 7_500_000_000L, 50)));
        JsonObject options = new JsonObject();
        options.addProperty("query", "STRING");
        JsonObject result = SparkReport.analyze(heap, options);
        assertEquals(10_000_000_000L, result.get("total_bytes").getAsLong());
        assertEquals(150, result.get("total_instances").getAsLong());
        assertEquals(1, result.get("matched_classes").getAsInt());
        assertEquals(25, first(result, "classes").get("percent").getAsInt());
    }
}
