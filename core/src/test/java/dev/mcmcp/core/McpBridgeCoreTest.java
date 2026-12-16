package dev.mcmcp.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.integrations.IntegrationManager;
import dev.mcmcp.core.integrations.ModIntegration;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class McpBridgeCoreTest {

    static class StubGameBridge implements GameBridge {
        private final Set<String> loadedMods;

        StubGameBridge(Set<String> loadedMods) {
            this.loadedMods = loadedMods;
        }

        @Override public String getLoaderName() { return "test-loader"; }
        @Override public String getMinecraftVersion() { return "1.21.1"; }
        @Override public String getModVersion() { return "1.0.0"; }
        @Override public boolean isClient() { return true; }
        @Override public boolean isInWorld() { return true; }
        @Override public boolean isModLoaded(String modId) { return loadedMods.contains(modId); }
        @Override public List<ModInfo> getLoadedMods() {
            return loadedMods.stream().map(id -> new ModInfo(id, id, "1.0")).toList();
        }
        @Override public <T> T runOnMainThread(Callable<T> task) throws Exception { return task.call(); }
        @Override public <T> T runOnServerThread(Callable<T> task) throws Exception { return task.call(); }
        @Override public boolean hasIntegratedOrDedicatedServer() { return true; }
        @Override public Object getClientPlayerObject() { return null; }
        @Override public Object getServerPlayerObject() { return null; }
        @Override public Object getClientLevelObject() { return null; }
        @Override public Object getServerLevelObject() { return null; }
        @Override public Object getCurrentScreenObject() { return null; }
        @Override public Object getCurrentMenuObject() { return null; }
        @Override public Object getBlockEntityObject(int x, int y, int z, boolean preferServer) { return null; }
        @Override public Object getBlockPosObject(int x, int y, int z) { return null; }
        @Override public int[] getPlayerBlockCoords() { return new int[]{0, 64, 0}; }
        @Override public int[] getTargetedBlockCoords(double maxDistance) { return new int[]{1, 64, 0}; }
        @Override public JsonObject serializeItemStackObject(Object itemStack) { return new JsonObject(); }
        @Override public String extractTextFromComponent(Object component) { return String.valueOf(component); }
        @Override public Object resolveItemStackById(String itemId, int count) { return null; }

        @Override public ScreenshotData takeScreenshot(int maxWidth, int maxHeight, String savePath) {
            return new ScreenshotData(new byte[]{(byte) 0x89, 'P', 'N', 'G'}, 640, 360, 1280, 720, savePath);
        }
        @Override public JsonObject getWorldInfo() {
            JsonObject o = new JsonObject();
            o.addProperty("dimension", "minecraft:overworld");
            return o;
        }
        @Override public JsonObject getBlockInfo(Integer x, Integer y, Integer z, boolean useTargeted, boolean includeNbt) {
            JsonObject o = new JsonObject();
            o.addProperty("id", "minecraft:stone");
            return o;
        }
        @Override public JsonObject scanBlocks(Integer cx, Integer cy, Integer cz, int r, String f, int max) { return new JsonObject(); }
        @Override public JsonObject getInventory(boolean tt, boolean cont) { return new JsonObject(); }
        @Override public JsonObject getItemInfo(String slot, String itemId, boolean tt, boolean nbt) { return new JsonObject(); }
        @Override public JsonObject searchItems(String q, String mod, String tag, int lim, int off) { return new JsonObject(); }
        @Override public JsonObject getPlayerInfo(double dist) {
            JsonObject o = new JsonObject();
            o.addProperty("name", "Steve");
            return o;
        }
        @Override public JsonObject getNearbyEntities(double r, String f, int lim) { return new JsonObject(); }
        @Override public JsonObject executeCommand(String command) { return new JsonObject(); }
        @Override public JsonObject sendChat(String message) { return new JsonObject(); }
        @Override public JsonObject playerLook(Double yaw, Double pitch, Double tx, Double ty, Double tz) { return new JsonObject(); }
        @Override public JsonObject playerMove(boolean f, boolean b, boolean l, boolean r, boolean j, boolean sn, boolean sp, int t) { return new JsonObject(); }
        @Override public JsonObject selectHotbar(int slot) { return new JsonObject(); }
        @Override public JsonObject interactBlock(int x, int y, int z, String face, String hand, boolean lookAt) { return new JsonObject(); }
        @Override public JsonObject interactEntity(int entityId, String hand) { return new JsonObject(); }
        @Override public JsonObject useItem(String hand) { return new JsonObject(); }
        @Override public JsonObject attack(Integer entityId) { return new JsonObject(); }
        @Override public JsonObject dropItem(boolean all) { return new JsonObject(); }
        @Override public JsonObject getUiInfo(boolean inc) { return new JsonObject(); }
        @Override public JsonObject uiClick(Double x, Double y, Integer wi, String wt, int b, boolean dc) { return new JsonObject(); }
        @Override public JsonObject uiClickSlot(int si, String ct, int b) { return new JsonObject(); }
        @Override public JsonObject uiTypeText(String t, Integer wi, boolean cf, boolean sub) { return new JsonObject(); }
        @Override public JsonObject uiKeyPress(String k, Integer kc, boolean s, boolean c, boolean a) { return new JsonObject(); }
        @Override public JsonObject uiScroll(Double x, Double y, double dx, double dy) { return new JsonObject(); }
        @Override public JsonObject uiClose() { return new JsonObject(); }
    }

    @Test
    void testStreamableHttpAndConditionalIntegrations() throws Exception {
        McpBridgeConfig cfg = new McpBridgeConfig();
        cfg.host = "127.0.0.1";
        cfg.port = 0; // ephemeral port

        StubGameBridge bridge = new StubGameBridge(Set.of("minecraft"));
        McpBridgeRuntime runtime = new McpBridgeRuntime(bridge, cfg);
        runtime.start();

        try {
            int port = runtime.getHttpServer().getBoundPort();
            assertTrue(port > 0);
            HttpClient client = HttpClient.newHttpClient();

            // 1. Health check
            HttpResponse<String> health = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            JsonObject healthJson = JsonParser.parseString(health.body()).getAsJsonObject();
            assertTrue(healthJson.get("ok").getAsBoolean());

            // All optional integrations should be disabled since only 'minecraft' is loaded
            JsonArray integrations = healthJson.getAsJsonArray("integrations");
            assertEquals(29, integrations.size());
            for (var el : integrations) {
                assertFalse(el.getAsJsonObject().get("enabled").getAsBoolean());
            }

            // 2. MCP initialize over Streamable HTTP POST /mcp
            String initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}";
            HttpResponse<String> initResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(initBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, initResp.statusCode());
            String sessionId = initResp.headers().firstValue("Mcp-Session-Id").orElse(null);
            assertNotNull(sessionId);

            // 3. MCP tools/list
            String listBody = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
            HttpResponse<String> listResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                            .header("Content-Type", "application/json")
                            .header("Mcp-Session-Id", sessionId)
                            .POST(HttpRequest.BodyPublishers.ofString(listBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, listResp.statusCode());
            JsonArray tools = JsonParser.parseString(listResp.body())
                    .getAsJsonObject().getAsJsonObject("result").getAsJsonArray("tools");
            assertTrue(tools.size() >= 25, "Expected core tools to be registered");

            // Ensure conditional tools are NOT exposed when mods are absent
            boolean hasInspectMachine = false, hasUiHover = false, hasUiDrag = false;
            for (var t : tools) {
                String name = t.getAsJsonObject().get("name").getAsString();
                assertFalse(name.startsWith("ftbquests_"), "FTB Quests tool must not exist when mod is absent");
                assertFalse(name.startsWith("ae2_"), "AE2 tool must not exist when mod is absent");
                assertFalse(name.startsWith("rs_"), "RS tool must not exist when mod is absent");
                assertFalse(name.startsWith("mek_"), "Mekanism tool must not exist when mod is absent");
                assertFalse(name.startsWith("thermal_"), "Thermal tool must not exist when mod is absent");
                assertFalse(name.startsWith("powah_"), "Powah tool must not exist when mod is absent");
                assertFalse(name.startsWith("enderio_"), "Ender IO tool must not exist when mod is absent");
                assertFalse(name.startsWith("pipez_"), "Pipez tool must not exist when mod is absent");
                assertFalse(name.startsWith("create_"), "Create tool must not exist when mod is absent");
                assertFalse(name.startsWith("oritech_"), "Oritech tool must not exist when mod is absent");
                assertFalse(name.startsWith("botania_"), "Botania tool must not exist when mod is absent");
                assertFalse(name.startsWith("mm_"), "Modular Machinery tool must not exist when mod is absent");
                assertFalse(name.startsWith("de_"), "Draconic Evolution tool must not exist when mod is absent");
                assertFalse(name.startsWith("mi_"), "Modern Industrialization tool must not exist when mod is absent");
                assertFalse(name.startsWith("if_"), "Industrial Foregoing tool must not exist when mod is absent");
                assertFalse(name.startsWith("ars_"), "Ars Nouveau tool must not exist when mod is absent");
                assertFalse(name.startsWith("pnc_"), "PneumaticCraft tool must not exist when mod is absent");
                assertFalse(name.startsWith("reactor_"), "Extreme Reactors tool must not exist when mod is absent");
                assertFalse(name.startsWith("flux_"), "Flux Networks tool must not exist when mod is absent");
                assertFalse(name.startsWith("bees_"), "Productive Bees tool must not exist when mod is absent");
                assertFalse(name.startsWith("jdt_"), "JDT tool must not exist when mod is absent");
                assertFalse(name.startsWith("eae_"), "ExtendedAE tool must not exist when mod is absent");
                assertFalse(name.startsWith("ae2cs_"), "AE2CS tool must not exist when mod is absent");
                assertFalse(name.startsWith("ae2lt_"), "AE2LT tool must not exist when mod is absent");
                assertFalse(name.startsWith("omni_"), "OmniSequence tool must not exist when mod is absent");
                assertFalse(name.startsWith("neoeco_"), "NeoECO tool must not exist when mod is absent");
                if ("mc_inspect_machine".equals(name)) hasInspectMachine = true;
                if ("mc_ui_hover".equals(name)) hasUiHover = true;
                if ("mc_ui_drag".equals(name)) hasUiDrag = true;
            }
            assertTrue(hasInspectMachine, "mc_inspect_machine core tool should be registered");
            assertTrue(hasUiHover, "mc_ui_hover core tool should be registered");
            assertTrue(hasUiDrag, "mc_ui_drag core tool should be registered");

            // 4. MCP tools/call -> mc_take_screenshot returns both text & image blocks
            String shotBody = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"mc_take_screenshot\",\"arguments\":{}}}";
            HttpResponse<String> shotResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(shotBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, shotResp.statusCode());
            JsonArray content = JsonParser.parseString(shotResp.body())
                    .getAsJsonObject().getAsJsonObject("result").getAsJsonArray("content");
            assertEquals(2, content.size());
            assertEquals("text", content.get(0).getAsJsonObject().get("type").getAsString());
            assertEquals("image", content.get(1).getAsJsonObject().get("type").getAsString());
            assertEquals("image/png", content.get(1).getAsJsonObject().get("mimeType").getAsString());

            // 5. MCP resources/read -> minecraft://world
            String resBody = "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/read\",\"params\":{\"uri\":\"minecraft://world\"}}";
            HttpResponse<String> resResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(resBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resResp.statusCode());
            assertTrue(resResp.body().contains("minecraft:overworld"));
        } finally {
            runtime.stop();
        }
    }

    @Test
    void testConditionalIntegrationEnablesOnlyWhenAvailable() {
        McpBridgeConfig cfg = new McpBridgeConfig();
        ModIntegration fakeModIntegration = new ModIntegration() {
            @Override public String id() { return "fake_dep"; }
            @Override public String displayName() { return "Fake Dep"; }
            @Override public List<String> requiredModIds() { return List.of("fakedep"); }
            @Override public boolean isAvailable(GameBridge b) { return b.isModLoaded("fakedep"); }
            @Override public List<String> registerTools(McpToolRegistry r, GameBridge b, McpBridgeConfig c) {
                r.register(new McpTool("fakedep_ping", "Fake ping", "fake", JsonHelper.objectSchema().build(),
                        args -> McpToolResult.text("pong")));
                return List.of("fakedep_ping");
            }
        };

        // Absent
        McpToolRegistry regAbsent = new McpToolRegistry();
        IntegrationManager.registerConditionalIntegrations(regAbsent, new StubGameBridge(Set.of("minecraft")), cfg, List.of(fakeModIntegration));
        assertNull(regAbsent.get("fakedep_ping"));
        assertFalse(regAbsent.getIntegrationStatuses().get(0).enabled());

        // Present
        McpToolRegistry regPresent = new McpToolRegistry();
        IntegrationManager.registerConditionalIntegrations(regPresent, new StubGameBridge(Set.of("minecraft", "fakedep")), cfg, List.of(fakeModIntegration));
        assertNotNull(regPresent.get("fakedep_ping"));
        assertTrue(regPresent.getIntegrationStatuses().get(0).enabled());
    }

    @Test
    void testNewAe2EcosystemAndJdtIntegrationsActivateByModId() {
        McpBridgeConfig cfg = new McpBridgeConfig();
        McpToolRegistry reg = new McpToolRegistry();
        GameBridge bridge = new StubGameBridge(Set.of(
                "minecraft", "justdirethings", "extendedae_plus", "ae2cs",
                "ae2lt", "molecularmanipulator", "neoecoae"
        ));
        IntegrationManager.registerConditionalIntegrations(reg, bridge, cfg, IntegrationManager.defaultIntegrations());

        assertNotNull(reg.get("jdt_inspect"));
        assertNotNull(reg.get("eae_inspect_machine"));
        assertNotNull(reg.get("eae_scan_network"));
        assertNotNull(reg.get("ae2cs_inspect"));
        assertNotNull(reg.get("ae2lt_inspect"));
        assertNotNull(reg.get("ae2lt_network_overview"));
        assertNotNull(reg.get("omni_inspect"));
        assertNotNull(reg.get("omni_network_overview"));
        assertNotNull(reg.get("neoeco_inspect"));
        assertNotNull(reg.get("neoeco_network_overview"));
    }
}
