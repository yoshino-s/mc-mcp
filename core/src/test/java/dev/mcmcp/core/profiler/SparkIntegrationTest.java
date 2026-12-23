package dev.mcmcp.core.profiler;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SparkIntegrationTest {
    private static JsonObject json(String json) { return JsonParser.parseString(json).getAsJsonObject(); }

    @Test void validatesSamplerOptionsBeforeTouchingSpark() {
        var defaults = SparkIntegration.Options.parse(json("{}"));
        assertEquals("execution", defaults.mode());
        assertEquals(30, defaults.duration());
        assertEquals(4, defaults.interval());
        assertEquals(0, defaults.threshold());
        assertEquals(524287, SparkIntegration.Options.parse(json("{mode:'allocation'}")).interval());
        assertEquals(50, SparkIntegration.Options.parse(json("{mode:'ticks'}")).threshold());
        for (String input : new String[]{"{mode:'bad'}", "{duration:0}", "{duration:1.5}", "{duration:601}",
                "{duration:'30'}", "{mode:'allocation',force_java:true}", "{mode:'allocation',only_ticks_over:2}",
                "{mode:'allocation',interval:16}", "{alloc_live_only:true}", "{mode:'ticks',grouping:'name'}",
                "{mode:'ticks',only_ticks_over:0}", "{grouping:'bad'}", "{thread:' '}", "{interval:1001}"}) {
            assertThrows(IllegalArgumentException.class, () -> SparkIntegration.Options.parse(json(input)), input);
        }
    }

    @Test void writesRequireBothPermissionsEvenWhenCalledDirectly() {
        var config = new McpBridgeConfig();
        var tools = new McpToolRegistry();
        GameBridge bridge = (GameBridge) java.lang.reflect.Proxy.newProxyInstance(GameBridge.class.getClassLoader(),
                new Class<?>[]{GameBridge.class}, (p, method, args) -> null);
        new SparkIntegration().registerTools(tools, bridge, config);
        assertEquals(5, tools.size());
        for (boolean actions : new boolean[]{true, false}) {
            config.allowActions = actions;
            config.allowCommands = !actions;
            for (String command : new String[]{"start", "cancel", "stop", "heap"}) {
                var tool = tools.get(command.equals("heap") ? "spark_heap_summary" : "spark_profiler");
                var result = tool.call(json("{action:'" + command + "'}"));
                assertTrue(result.isError());
                assertTrue(result.toMcpJson().toString().contains("allowCommands"));
            }
        }
        var result = tools.get("spark_analyze").call(new JsonObject());
        assertTrue(result.toMcpJson().toString().contains("No completed"));
    }

    @Test void tickSummaryRanksActualSpikesAndBoundsHistory() {
        var samples = new SparkTicks(50);
        assertFalse(samples.analyze(5).has("mean_ms"));
        for (double tick : new double[]{1, 50, 90, 51, 80, Double.NaN, -1}) samples.accept(tick);
        samples.acceptGc("before", "late notification", -5, 99);
        samples.acceptGc("young", "minor", 50, 8);
        samples.acceptGc("old", "major", 180, 12);
        var summary = samples.analyze(2);
        assertEquals(2, summary.get("gc_event_count").getAsInt());
        assertEquals("old", summary.getAsJsonArray("gc_events").get(0).getAsJsonObject().get("collector").getAsString());
        assertEquals(5, summary.get("ticks").getAsInt());
        assertEquals(3, summary.get("slow_ticks").getAsInt());
        assertEquals(51, summary.get("p50_ms").getAsInt());
        assertEquals(90, summary.get("p95_ms").getAsInt());
        var peaks = summary.getAsJsonArray("spikes");
        assertEquals(2, peaks.size());
        assertEquals(80, peaks.get(1).getAsJsonObject().get("ms").getAsInt());
        for (int i = 0; i < 33000; ++i) samples.accept(2);
        summary = samples.analyze(5);
        assertTrue(summary.get("truncated").getAsBoolean());
        assertEquals(0, summary.get("slow_ticks").getAsInt());
    }

    @Test void reportsAcceptOnlyRegularLocalFiles(@TempDir Path temp) throws Exception {
        Path root = Files.createDirectory(temp.resolve("spark"));
        SparkFiles files = new SparkFiles(root);
        Path outside = Files.writeString(temp.resolve("test.sparkprofile"), "outside");
        Files.createSymbolicLink(root.resolve("link.sparkprofile"), outside);
        Files.createDirectory(root.resolve("dir.sparkheap"));
        Files.writeString(root.resolve("secret.json"), "ignored");
        Files.writeString(root.resolve("a.sparkprofile"), "a");
        Files.writeString(root.resolve("b.sparkheap"), "b");
        assertEquals(2, files.list(1).get("total").getAsInt());
        assertEquals(1, files.list(1).getAsJsonArray("reports").size());
        assertArrayEquals(new byte[]{'b'}, files.read("b.sparkheap"));
        for (String file : new String[]{"../test.sparkprofile", "link.sparkprofile", "dir.sparkheap",
                outside.toString(), "secret.json", "https://example.org/a.sparkprofile", "..\\test.sparkprofile"}) {
            assertThrows(IOException.class, () -> files.read(file));
        }
        assertThrows(IOException.class, () -> new SparkFiles(Files.createSymbolicLink(temp.resolve("other"), root)));
    }

    static class FakeSampler {
        boolean stopped;
        public void stop(boolean cancel) { stopped = true; }
    }

    static class FakePlatform {
        final AtomicReference<Object> activeSampler = new AtomicReference<>();
        public Object getPlugin() { return this; }
        public Object getSamplerContainer() { return this; }
    }

    @Test void neverStopsAnExternalReplacement() throws Exception {
        FakePlatform platform = new FakePlatform();
        SparkAccess access = new SparkAccess(platform);
        FakeSampler old = new FakeSampler();
        FakeSampler live = new FakeSampler();
        platform.activeSampler.set(live);
        assertThrows(IllegalStateException.class, () -> access.stop(old, true));
        assertSame(live, platform.activeSampler.get());
        assertFalse(old.stopped || live.stopped);
        access.stop(live, false);
        assertNull(platform.activeSampler.get());
        assertTrue(live.stopped);
    }
}
