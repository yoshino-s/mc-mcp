package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Conditional Curios (Forge/NeoForge) / Trinkets (Fabric) accessory slot integration.
 */
public class CuriosIntegration implements ModIntegration {
    private static final String CURIOS_API = "top.theillusivec4.curios.api.CuriosApi";
    private static final String TRINKETS_API = "dev.emi.trinkets.api.TrinketsApi";

    @Override
    public String id() {
        return "curios_trinkets";
    }

    @Override
    public String displayName() {
        return "Curios / Trinkets Accessories";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("curios", "trinkets");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return (bridge.isModLoaded("curios") && ReflectUtil.hasClass(CURIOS_API))
                || (bridge.isModLoaded("trinkets") && ReflectUtil.hasClass(TRINKETS_API));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "curios_get_equipped",
                "[Curios/Trinkets] Inspect all equipped accessory slots (Curios on Forge/NeoForge or Trinkets on Fabric) on the current player.",
                "curios",
                JsonHelper.objectSchema()
                        .boolProp("include_empty", "Include empty accessory slots (default false)")
                        .build(),
                args -> McpToolResult.json(bridge.runOnMainThread(() ->
                        getEquipped(bridge, JsonHelper.getBoolean(args, "include_empty", false))))
        ));
        return List.of("curios_get_equipped");
    }

    private JsonObject getEquipped(GameBridge bridge, boolean includeEmpty) {
        Object player = bridge.getClientPlayerObject();
        if (player == null) player = bridge.getServerPlayerObject();
        if (player == null) throw new IllegalStateException("No player available.");

        if (bridge.isModLoaded("curios") && ReflectUtil.hasClass(CURIOS_API)) {
            return readCurios(bridge, player, includeEmpty);
        }
        return readTrinkets(bridge, player, includeEmpty);
    }

    private JsonObject readCurios(GameBridge bridge, Object player, boolean includeEmpty) {
        JsonObject out = new JsonObject();
        out.addProperty("backend", "curios");
        JsonArray slots = new JsonArray();

        Object opt = ReflectUtil.invokeStatic(CURIOS_API, "getCuriosInventory", player);
        Object handler = opt instanceof Optional<?> o ? o.orElse(null) : opt;
        if (handler != null) {
            Object mapObj = ReflectUtil.invoke(handler, "getCurios");
            if (mapObj instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String slotType = String.valueOf(entry.getKey());
                    Object stacksHandler = entry.getValue();
                    Object dynStackHandler = ReflectUtil.invoke(stacksHandler, "getStacks");
                    if (dynStackHandler == null) continue;
                    int count = ReflectUtil.asInt(ReflectUtil.invoke(dynStackHandler, "getSlots"), 0);
                    for (int i = 0; i < count; i++) {
                        Object stack = ReflectUtil.invoke(dynStackHandler, "getStackInSlot", i);
                        JsonObject itemJson = bridge.serializeItemStackObject(stack);
                        boolean empty = itemJson == null || JsonHelper.getBoolean(itemJson, "empty", true);
                        if (empty && !includeEmpty) continue;
                        JsonObject sObj = new JsonObject();
                        sObj.addProperty("slot_type", slotType);
                        sObj.addProperty("index", i);
                        sObj.add("item", itemJson);
                        slots.add(sObj);
                    }
                }
            }
        }
        out.addProperty("count", slots.size());
        out.add("slots", slots);
        return out;
    }

    private JsonObject readTrinkets(GameBridge bridge, Object player, boolean includeEmpty) {
        JsonObject out = new JsonObject();
        out.addProperty("backend", "trinkets");
        JsonArray slots = new JsonArray();

        Object opt = ReflectUtil.invokeStatic(TRINKETS_API, "getTrinketComponent", player);
        Object comp = opt instanceof Optional<?> o ? o.orElse(null) : opt;
        if (comp != null) {
            Object invObj = ReflectUtil.invoke(comp, "getInventory");
            if (invObj instanceof Map<?, ?> groups) {
                for (Map.Entry<?, ?> g : groups.entrySet()) {
                    String groupName = String.valueOf(g.getKey());
                    if (!(g.getValue() instanceof Map<?, ?> slotMap)) continue;
                    for (Map.Entry<?, ?> s : slotMap.entrySet()) {
                        String slotName = String.valueOf(s.getKey());
                        Object trinketInv = s.getValue();
                        int size = ReflectUtil.asInt(ReflectUtil.invoke(trinketInv, "getContainerSize"), 0);
                        for (int i = 0; i < size; i++) {
                            Object stack = ReflectUtil.invoke(trinketInv, "getItem", i);
                            JsonObject itemJson = bridge.serializeItemStackObject(stack);
                            boolean empty = itemJson == null || JsonHelper.getBoolean(itemJson, "empty", true);
                            if (empty && !includeEmpty) continue;
                            JsonObject sObj = new JsonObject();
                            sObj.addProperty("slot_type", groupName + "/" + slotName);
                            sObj.addProperty("index", i);
                            sObj.add("item", itemJson);
                            slots.add(sObj);
                        }
                    }
                }
            }
        }
        out.addProperty("count", slots.size());
        out.add("slots", slots);
        return out;
    }
}
