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
 * Conditional integration for Industrial Foregoing / Titanium (ATM10 flagship mod, MC 1.20.x & 1.21.x).
 * Inspects Industrial Foregoing machines, Mycelial Generators, Laser Drills, Dissolution Chambers,
 * Hydroponic Beds, Mob Crushers: FE energy, Titanium fluid tanks, progress/work bars,
 * installed addons/augments (speed/efficiency/processing/range), and redstone mode.
 */
public final class IndustrialForegoingIntegration implements ModIntegration {

    @Override
    public String id() {
        return "industrialforegoing";
    }

    @Override
    public String displayName() {
        return "Industrial Foregoing";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("industrialforegoing");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("industrialforegoing")
                && (ReflectUtil.hasClass("com.buuz135.industrial.block.tile.IndustrialMachineTile")
                || ReflectUtil.hasClass("com.hrznstudio.titanium.block.tile.ActiveTile"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "if_get_machine_info",
                "[Industrial Foregoing] Inspect an Industrial Foregoing machine: FE energy, Titanium fluid tanks, work/progress bars, installed speed/efficiency/processing/range addons, redstone mode, and working area. Omit coords to inspect open UI or crosshair block.",
                "industrialforegoing",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getMachineInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("if_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("industrial") && !cls.contains("titanium")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_industrial_foregoing", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_industrial_foregoing", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. FE Energy
            Object energy = ReflectUtil.invoke(be, "getEnergyStorage");
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energy, "FE");
            if (energyJson != null) out.add("energy", energyJson);

            // 2. Redstone mode
            Object redstone = ReflectUtil.invoke(be, "getRedstoneManager");
            if (redstone != null) {
                Object action = ReflectUtil.invoke(redstone, "getAction");
                if (action != null) out.addProperty("redstone_mode", action.toString());
            }

            // 3. Titanium MultiTankComponent
            Object multiTank = ReflectUtil.invoke(be, "getMultiTankHandler");
            if (multiTank != null) {
                JsonArray fluids = IntegrationHelper.readFluidHandler(multiTank);
                if (!fluids.isEmpty()) out.add("fluids", fluids);
            }

            // 4. Progress Bars (MultiProgressBarHandler)
            Object progHandler = ReflectUtil.invoke(be, "getMultiProgressBarHandler");
            if (progHandler != null) {
                Object bars = ReflectUtil.getField(progHandler, "progressBarList");
                if (bars instanceof Collection<?> col && !col.isEmpty()) {
                    JsonArray arr = new JsonArray();
                    int idx = 0;
                    for (Object bar : col) {
                        if (bar == null) continue;
                        JsonObject bj = new JsonObject();
                        bj.addProperty("index", idx++);
                        int p = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getProgress"), 0);
                        int max = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getMaxProgress"), 0);
                        bj.addProperty("progress", p);
                        bj.addProperty("max_progress", max);
                        if (max > 0) bj.addProperty("percent", Math.round(p * 10000.0 / max) / 100.0);
                        arr.add(bj);
                    }
                    out.add("progress_bars", arr);
                }
            }

            // 5. Installed Addons / Augments
            Object augmentInv = ReflectUtil.getField(be, "augmentInventory");
            if (augmentInv != null) {
                int slots = ReflectUtil.asInt(ReflectUtil.invoke(augmentInv, "getSlots"), 0);
                JsonArray addons = new JsonArray();
                for (int i = 0; i < Math.min(slots, 16); i++) {
                    Object st = ReflectUtil.invoke(augmentInv, "getStackInSlot", new Class<?>[]{int.class}, i);
                    JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
                    if (sj != null) {
                        sj.addProperty("slot", i);
                        addons.add(sj);
                    }
                }
                if (!addons.isEmpty()) out.add("addons", addons);
            }

            // 6. Range / Working Area
            Object range = ReflectUtil.invoke(be, "getCurrentRange");
            if (range instanceof Number n) out.addProperty("working_range", n.intValue());
            Object showArea = ReflectUtil.invoke(be, "isShowingArea");
            if (showArea instanceof Boolean b) out.addProperty("showing_area", b);

            return out;
        });
    }
}
