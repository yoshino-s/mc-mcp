package dev.mcmcp.core.profiler;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class TickProfilerIntegrationTest {
    private final McpBridgeConfig config = new McpBridgeConfig();
    private final FakeProfiler profiler = new FakeProfiler();
    private Runnable shutdown;
    private final GameBridge bridge = (GameBridge) Proxy.newProxyInstance(
            GameBridge.class.getClassLoader(), new Class<?>[]{GameBridge.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "hasIntegratedOrDedicatedServer" -> true;
                case "runOnServerThread" -> ((Callable<?>) args[0]).call();
                case "onServerStopping" -> { shutdown = (Runnable) args[0]; yield null; }
                case "describeProfileTarget" -> new GameBridge.ProfileTarget("block", (String) args[2],
                        (String) args[1], null, new GameBridge.ProfilePosition((int) args[0], 77, 4));
                default -> throw new AssertionError(method);
            });
    private final McpTool tool;

    TickProfilerIntegrationTest() {
        McpToolRegistry registry = new McpToolRegistry();
        profiler.registerTools(registry, bridge, config);
        tool = registry.get("test_profile");
    }

    record Timing(long getTime, int getTicks, String getName) {}

    static class FakeProfiler extends TickProfilerIntegration {
        Object active;
        boolean fail;
        @Override public boolean isAvailable(GameBridge bridge) { return true; }
        @Override public String id() { return "test"; }
        @Override public String displayName() { return "Test"; }
        @Override List<String> modes() { return List.of("ticks", "entities"); }
        @Override String description() { return "Test"; }
        @Override Object currentToken() { return active; }
        @Override Object start(GameBridge bridge, String mode) { return active = new Object(); }
        @Override void release() { active = null; }
        @Override TickReport snapshot(GameBridge bridge, String mode, long elapsedMs) throws Exception {
            if (fail) throw new IllegalStateException("Read failure");
            TickReport report = new TickReport(mode, elapsedMs, 20);
            report.setTickNanos(40_000_000);
            new ObservableIntegration.Timings(Timing.class).collect(report, bridge, "minecraft:overworld", Map.of(
                    41, new Timing(2_000_000, 10, "minecraft:hopper"),
                    42, new Timing(6_000_000, 20, "example:machine")));
            return report;
        }
    }

    private JsonObject call(String text) {
        var result = tool.call(JsonParser.parseString(text).getAsJsonObject());
        String value = result.toMcpJson().getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        return JsonParser.parseString(value).getAsJsonObject();
    }

    @Test void liveAndFinishedReportsUseServerTicksAndIndividualCallCounts() {
        assertTrue(call("{action:start,mode:entities}").get("owned").getAsBoolean());
        var live = call("{action:analyze,limit:1}");
        assertTrue(live.get("running").getAsBoolean());
        assertEquals(2, live.get("total_matched").getAsInt());
        assertEquals(1, live.getAsJsonArray("hotspots").size());
        var first = live.getAsJsonArray("hotspots").get(0).getAsJsonObject();
        assertEquals(42, first.get("x").getAsInt());
        assertEquals(75.0, first.get("measured_percent").getAsDouble());
        assertTrue(call("{action:stop}").get("has_report").getAsBoolean());
        var result = call("{action:analyze,query:HOPPER}");
        assertFalse(result.get("running").getAsBoolean());
        assertEquals(2.0, result.get("mspt").getAsDouble());
        assertEquals(1, result.get("total_matched").getAsInt());
        var row = result.getAsJsonArray("hotspots").get(0).getAsJsonObject();
        assertEquals(0.1, row.get("ms_per_tick").getAsDouble());
        assertEquals(200.0, row.get("us_per_call").getAsDouble());
        shutdown.run();
        assertTrue(call("{action:analyze}").has("error"));
    }

    @Test void checksControlsAndBoundsBeforeCallingNativeProfiler() {
        config.allowCommands = false;
        assertTrue(call("{action:start}").has("error"));
        config.allowCommands = true;
        config.allowActions = false;
        assertTrue(call("{action:start}").has("error"));
        assertFalse(call("{action:status}").get("running").getAsBoolean());
        config.allowActions = true;
        assertTrue(call("{action:start,mode:bogus}").has("error"));
        assertTrue(call("{action:start,duration:301}").has("error"));
        assertTrue(call("{action:start,duration:0.5}").has("error"));
        assertTrue(call("{action:start,limit:51}").has("error"));
        assertNull(profiler.active);
    }

    @Test void aReplacedSessionCannotBeCancelledEvenAtShutdown() {
        call("{action:start}");
        Object external = new Object();
        profiler.active = external;
        assertFalse(call("{action:status}").get("owned").getAsBoolean());
        assertTrue(call("{action:cancel}").has("error"));
        assertTrue(call("{action:stop}").has("error"));
        assertTrue(call("{action:start}").has("error"));
        shutdown.run();
        assertSame(external, profiler.active);
    }

    @Test void releasesOnCancelReadFailureAndWorldChange() {
        call("{action:start}");
        call("{action:cancel}");
        assertNull(profiler.active);
        assertTrue(call("{action:analyze}").has("error"));
        call("{action:start}");
        profiler.fail = true;
        assertTrue(call("{action:stop}").has("error"));
        assertNull(profiler.active);
        call("{action:start}");
        shutdown.run();
        assertNull(profiler.active);
    }
}
