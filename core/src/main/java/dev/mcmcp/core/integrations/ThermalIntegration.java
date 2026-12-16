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

/**
 * Conditional integration for Thermal Series / CoFH Core (MC 1.20.x & 1.21.x).
 * Inspects machines, dynamos, cells, and devices: RF storage, RF/t power, fluid tanks,
 * installed Augments, side IO configuration, redstone control, and recipe progress.
 */
public final class ThermalIntegration implements ModIntegration {

    @Override
    public String id() {
        return "thermal";
    }

    @Override
    public String displayName() {
        return "Thermal Series / CoFH";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("thermal", "cofh_core");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("thermal")
                || bridge.isModLoaded("thermal_expansion")
                || bridge.isModLoaded("cofh_core");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "thermal_get_machine_info",
                "[Thermal / CoFH] Inspect a Thermal machine, dynamo, energy/fluid cell, or device (RF storage, RF/t speed & base power, fluid tanks, installed augments, side IO config, redstone mode, recipe progress). Omit coords to inspect open UI or crosshair block.",
                "thermal",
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
        return List.of("thermal_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        java.util.concurrent.Callable<JsonObject> task = () -> {
            Object be = resolveTargetTile(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No Thermal/CoFH BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("cofh")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_thermal", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_thermal", true);
            out.addProperty("class", cls);
            out.addProperty("simple_name", be.getClass().getSimpleName());

            Object pos = ReflectUtil.invoke(be, "getBlockPos");
            if (pos != null) {
                out.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                out.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                out.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
            }

            Object displayName = ReflectUtil.invoke(be, "getDisplayName");
            if (displayName != null) out.addProperty("display_name", bridge.extractTextFromComponent(displayName));

            Object active = ReflectUtil.invoke(be, "isActive");
            if (active instanceof Boolean b) out.addProperty("active", b);

            Object curSpeed = ReflectUtil.invoke(be, "getCurSpeed");
            if (curSpeed instanceof Number n) out.addProperty("current_rf_per_tick", n.intValue());
            Object basePower = ReflectUtil.invoke(be, "getBasePower");
            if (basePower instanceof Number n) out.addProperty("base_rf_per_tick", n.intValue());
            Object scaledProg = ReflectUtil.invoke(be, "getScaledProgress", 100);
            if (scaledProg instanceof Number n) out.addProperty("progress_percent", n.intValue());
            Object scaledDur = ReflectUtil.invoke(be, "getScaledDuration", 100);
            if (scaledDur instanceof Number n) out.addProperty("fuel_duration_percent", n.intValue());

            // Energy storage
            Object energy = ReflectUtil.invoke(be, "getEnergyStorage");
            if (energy != null) {
                JsonObject eo = new JsonObject();
                int stored = ReflectUtil.asInt(ReflectUtil.invoke(energy, "getEnergyStored"), 0);
                int max = ReflectUtil.asInt(ReflectUtil.invoke(energy, "getMaxEnergyStored"), 0);
                eo.addProperty("stored_rf", stored);
                eo.addProperty("capacity_rf", max);
                eo.addProperty("max_receive", ReflectUtil.asInt(ReflectUtil.invoke(energy, "getMaxReceive"), 0));
                eo.addProperty("max_extract", ReflectUtil.asInt(ReflectUtil.invoke(energy, "getMaxExtract"), 0));
                if (max > 0) eo.addProperty("fill_percent", Math.round((stored * 10000.0) / max) / 100.0);
                out.add("energy", eo);
            }

            // Fluid tanks
            Object tankInv = ReflectUtil.invoke(be, "getTankInv");
            if (tankInv != null) {
                int count = ReflectUtil.asInt(ReflectUtil.invoke(tankInv, "getTanks"), 0);
                if (count > 0) {
                    JsonArray tanks = new JsonArray();
                    for (int i = 0; i < count; i++) {
                        Object fs = ReflectUtil.invoke(tankInv, "getFluidInTank", i);
                        int cap = ReflectUtil.asInt(ReflectUtil.invoke(tankInv, "getTankCapacity", i), 0);
                        int amount = ReflectUtil.asInt(ReflectUtil.invoke(fs, "getAmount"), 0);
                        JsonObject to = new JsonObject();
                        to.addProperty("index", i);
                        to.addProperty("empty", amount <= 0);
                        to.addProperty("amount_mb", amount);
                        to.addProperty("capacity_mb", cap);
                        if (amount > 0 && fs != null) {
                            Object hover = ReflectUtil.invoke(fs, "getHoverName");
                            if (hover == null) hover = ReflectUtil.invoke(fs, "getDisplayName");
                            if (hover != null) to.addProperty("display_name", bridge.extractTextFromComponent(hover));
                        }
                        if (cap > 0) to.addProperty("fill_percent", Math.round((amount * 10000.0) / cap) / 100.0);
                        tanks.add(to);
                    }
                    out.add("fluid_tanks", tanks);
                }
            }

            // Augments
            Object augList = ReflectUtil.invoke(be, "getAugmentsAsList");
            if (augList == null) augList = ReflectUtil.invoke(be, "getAugments");
            if (augList instanceof Iterable<?> augs) {
                JsonArray augArr = new JsonArray();
                for (Object itemStack : augs) {
                    JsonObject serialized = bridge.serializeItemStackObject(itemStack);
                    if (!serialized.has("empty") || !serialized.get("empty").getAsBoolean()) {
                        augArr.add(serialized);
                    }
                }
                out.add("augments", augArr);
            }

            // Redstone control
            Object rsCtrl = ReflectUtil.invoke(be, "redstoneControl");
            if (rsCtrl != null) {
                JsonObject rso = new JsonObject();
                Object mode = ReflectUtil.invoke(rsCtrl, "getMode");
                if (mode != null) rso.addProperty("mode", mode.toString());
                rso.addProperty("state", ReflectUtil.asBoolean(ReflectUtil.invoke(rsCtrl, "getState"), false));
                out.add("redstone", rso);
            }

            // Side reconfiguration
            Object reconfig = ReflectUtil.invoke(be, "reconfigControl");
            if (reconfig != null) {
                Object sides = ReflectUtil.invoke(reconfig, "getSideConfig");
                if (sides != null && sides.getClass().isArray()) {
                    String[] names = {"down", "up", "north", "south", "west", "east"};
                    JsonObject sideObj = new JsonObject();
                    int len = java.lang.reflect.Array.getLength(sides);
                    for (int i = 0; i < Math.min(len, names.length); i++) {
                        Object s = java.lang.reflect.Array.get(sides, i);
                        sideObj.addProperty(names[i], String.valueOf(s));
                    }
                    out.add("side_config", sideObj);
                }
            }

            return out;
        };

        return bridge.hasIntegratedOrDedicatedServer()
                ? bridge.runOnServerThread(task)
                : bridge.runOnMainThread(task);
    }

    private Object resolveTargetTile(GameBridge bridge, Integer x, Integer y, Integer z) {
        if (x != null && y != null && z != null) {
            return bridge.getBlockEntityObject(x, y, z, true);
        }
        Object menu = bridge.getCurrentMenuObject();
        if (menu != null) {
            Object tile = ReflectUtil.getField(menu, "tile");
            if (tile == null) tile = ReflectUtil.getField(menu, "blockEntity");
            if (tile == null) tile = ReflectUtil.invoke(menu, "getTile");
            if (tile != null) {
                Object pos = ReflectUtil.invoke(tile, "getBlockPos");
                if (pos != null) {
                    int tx = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
                    int ty = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
                    int tz = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
                    Object serverTile = bridge.getBlockEntityObject(tx, ty, tz, true);
                    if (serverTile != null) return serverTile;
                }
                return tile;
            }
        }
        int[] target = bridge.getTargetedBlockCoords(8.0);
        if (target != null) {
            return bridge.getBlockEntityObject(target[0], target[1], target[2], true);
        }
        return null;
    }
}
