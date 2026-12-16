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

import java.util.Collection;
import java.util.List;

/**
 * Conditional integration for Productive Bees (ATM10 primary resource generation mod, MC 1.20.x & 1.21.x).
 * Inspects Advanced Beehives (bees inside, max occupants, upgrades, honey/comb output)
 * and Heated/Powered Centrifuges (FE energy, progress, fluid tank, upgrades).
 */
public final class ProductiveBeesIntegration implements ModIntegration {

    @Override
    public String id() {
        return "productivebees";
    }

    @Override
    public String displayName() {
        return "Productive Bees";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("productivebees");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("productivebees")
                && (ReflectUtil.hasClass("cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity")
                || ReflectUtil.hasClass("cy.jdkdigital.productivebees.common.block.entity.CentrifugeBlockEntity")
                || ReflectUtil.hasClass("cy.jdkdigital.productivebees.ProductiveBees"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "bees_get_hive_info",
                "[Productive Bees] Inspect an Advanced Beehive, Expansion Box, or Centrifuge: bees inside, max bees, installed upgrades (Productivity/Speed/Simulator/Block), comb inventory, centrifuge progress, FE energy, and fluid tank. Omit coords to inspect open UI or crosshair block.",
                "productivebees",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getHiveInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("bees_get_hive_info");
    }

    private JsonObject getHiveInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("productivebees")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_productive_bees", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_productive_bees", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Beehive occupants
            Object storedCount = ReflectUtil.invoke(be, "getOccupantCount");
            Object maxBees = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "MAX_BEES"),
                    ReflectUtil.invoke(be, "getMaxBees"));
            if (storedCount instanceof Number n) out.addProperty("occupant_count", n.intValue());
            if (maxBees instanceof Number n) out.addProperty("max_occupants", n.intValue());
            Object isSim = ReflectUtil.invoke(be, "isSim");
            if (isSim instanceof Boolean b) out.addProperty("simulator_upgrade_active", b);

            Object bees = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getBeeListAsNBTList"),
                    ReflectUtil.getField(be, "stored"));
            if (bees instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray arr = new JsonArray();
                for (Object b : col) {
                    if (b != null) arr.add(b.toString());
                }
                out.add("bees", arr);
            }

            // 2. Installed upgrades (upgradeHandler)
            Object upgradeHandler = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getUpgradeHandler"),
                    ReflectUtil.getField(be, "upgradeHandler"));
            if (upgradeHandler != null) {
                int slots = ReflectUtil.asInt(ReflectUtil.invoke(upgradeHandler, "getSlots"), 0);
                JsonArray upgrades = new JsonArray();
                for (int i = 0; i < Math.min(slots, 16); i++) {
                    Object st = ReflectUtil.invoke(upgradeHandler, "getStackInSlot", new Class<?>[]{int.class}, i);
                    JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
                    if (sj != null) {
                        sj.addProperty("slot", i);
                        upgrades.add(sj);
                    }
                }
                if (!upgrades.isEmpty()) out.add("upgrades", upgrades);
            }

            // 3. Centrifuge / Powered machine telemetry
            Object energy = ReflectUtil.getField(be, "energyHandler");
            JsonObject ej = IntegrationHelper.serializeEnergyStorage(energy, "FE");
            if (ej != null) out.add("energy", ej);

            Object fluid = ReflectUtil.getField(be, "fluidInventory");
            JsonArray fluids = IntegrationHelper.readFluidHandler(fluid);
            if (!fluids.isEmpty()) out.add("fluids", fluids);

            Object prog = ReflectUtil.getField(be, "recipeProgress");
            Object totalTime = ReflectUtil.invoke(be, "getProcessingTime", new Class<?>[]{Object.class}, (Object) null);
            if (prog instanceof Number n) out.addProperty("recipe_progress", n.intValue());
            if (totalTime instanceof Number n) out.addProperty("processing_time", n.intValue());

            return out;
        });
    }
}
