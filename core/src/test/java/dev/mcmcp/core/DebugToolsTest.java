package dev.mcmcp.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.integrations.KubeJsIntegration;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.tools.CoreToolRegistrar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class DebugToolsTest {
    private static final String OPT_IN = "mcmcp.allowKubeJsEval";

    private static McpBridgeConfig config(boolean allow) {
        String previous = System.getProperty(OPT_IN);
        try {
            System.setProperty(OPT_IN, String.valueOf(allow));
            return new McpBridgeConfig();
        } finally {
            if (previous == null) System.clearProperty(OPT_IN);
            else System.setProperty(OPT_IN, previous);
        }
    }

    @Test
    void jsonCannotOptIntoScripts(@TempDir Path dir) throws Exception {
        String previous = System.getProperty(OPT_IN);
        try {
            System.clearProperty(OPT_IN);
            Files.writeString(dir.resolve("mcmcp.json"), """
                    {"allowKubeJsEval":true, "authToken":"test"}
                    """);
            var cfg = McpBridgeConfig.load(dir);
            assertTrue(cfg.kubeJsEvalDisabledReason().contains("-Dmcmcp.allowKubeJsEval"));
        } finally {
            if (previous != null) System.setProperty(OPT_IN, previous);
        }
    }

    @Test
    void requiresAuthenticationLocalBindingAndGamePermissions() {
        var cfg = config(true);
        assertNotNull(cfg.kubeJsEvalDisabledReason());
        cfg.authToken = "test";
        assertNull(cfg.kubeJsEvalDisabledReason());
        cfg.allowCommands = false;
        assertNotNull(cfg.kubeJsEvalDisabledReason());
        cfg.allowCommands = true;
        cfg.allowActions = false;
        assertNotNull(cfg.kubeJsEvalDisabledReason());
        cfg.allowActions = true;
        cfg.host = "0.0.0.0";
        assertNotNull(cfg.kubeJsEvalDisabledReason());
    }

    @Test
    void rejectsInvalidRequestsBeforeDispatchAndDoesNotRepeatOnTimeout() {
        var stub = new McpBridgeCoreTest.StubGameBridge(Set.of()) {
            int main, server;
            @Override public <T> T runOnMainThread(Callable<T> task) throws TimeoutException {
                main++;
                throw new TimeoutException();
            }
            @Override public <T> T runOnServerThread(Callable<T> task) throws TimeoutException {
                server++;
                throw new TimeoutException();
            }
        };
        var integration = new KubeJsIntegration();
        assertFalse(integration.isAvailable(stub));
        var registry = new McpToolRegistry();
        var cfg = config(true);
        integration.registerTools(registry, stub, cfg);
        McpTool eval = registry.get("kubejs_eval");
        var args = new JsonObject();
        args.addProperty("script", "1 + 2");
        assertTrue(eval.call(args).isError());
        cfg.authToken = "test";
        args.addProperty("side", "startup");
        assertTrue(eval.call(args).isError());
        args.remove("side");
        args.addProperty("script", " ".repeat(5));
        assertTrue(eval.call(args).isError());
        args.addProperty("script", "x".repeat(32769));
        assertTrue(eval.call(args).isError());
        assertEquals(0, stub.main + stub.server);
        args.addProperty("script", "1 + 2");
        assertTrue(eval.call(args).toMcpJson().toString().contains("may still be running"));
        assertEquals(1, stub.server);
        args.addProperty("side", "client");
        assertTrue(eval.call(args).isError());
        assertEquals(1, stub.main);
        assertEquals(1, stub.server);
    }

    @Test
    void resolvesLiveClassesAndValidatesTargetArguments() {
        var stub = new McpBridgeCoreTest.StubGameBridge(Set.of()) {
            @Override public Object getServerObject() { return new StringBuilder(); }
            @Override public String getItemClass(String id) { return id.equals("test:item") ? "java.lang.Long" : null; }
            @Override public String getLoadedBlockEntityClass(int x, int y, int z, boolean server) {
                return server && x == 2 && y == 3 && z == -4 ? "java.lang.Integer" : null;
            }
        };
        var registry = new McpToolRegistry();
        CoreToolRegistrar.registerAll(registry, stub, config(false));
        McpTool info = registry.get("mc_java_class_info");
        assertNotNull(registry.get("mc_java_threads"));
        assertNotNull(registry.get("mc_java_search_classes"));
        assertTrue(registry.get("mc_java_runtime").call(null).toMcpJson().toString().contains("java.lang.StringBuilder"));
        assertTrue(info.call(null).isError());
        var args = JsonParser.parseString("""
                {"target":"item","item_id":"test:item","limit":1}
                """).getAsJsonObject();
        assertTrue(info.call(args).toMcpJson().toString().contains("java.lang.Long"));
        args.addProperty("class_name", "java.lang.String");
        assertTrue(info.call(args).isError());
        args = JsonParser.parseString("""
                {"target":"block_entity","x":2,"y":3,"z":-4,"limit":1}
                """).getAsJsonObject();
        assertTrue(info.call(args).toMcpJson().toString().contains("java.lang.Integer"));
        args.remove("x");
        assertTrue(info.call(args).isError());
    }
}
