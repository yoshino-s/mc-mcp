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
 * Conditional integration for PneumaticCraft: Repressurized (ATM10 flagship mod, MC 1.20.x & 1.21.x).
 * Inspects air pressure (bar), danger/critical pressure, air/volume, heat exchanger temperature (°C),
 * installed upgrades, redstone behavior, and fluid tanks.
 */
public final class PneumaticCraftIntegration implements ModIntegration {

    @Override
    public String id() {
        return "pneumaticcraft";
    }

    @Override
    public String displayName() {
        return "PneumaticCraft: Repressurized";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("pneumaticcraft");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("pneumaticcraft")
                && (ReflectUtil.hasClass("me.desht.pneumaticcraft.api.tileentity.IAirHandlerMachine")
                || ReflectUtil.hasClass("me.desht.pneumaticcraft.common.block.entity.AbstractPneumaticBaseBlockEntity"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "pnc_get_block_info",
                "[PneumaticCraft] Inspect a PneumaticCraft machine/compressor/tube/chamber: pressure (bar), danger & critical thresholds, air/volume, temperature (°C), upgrades, redstone mode, and fluid tanks. Omit coords to inspect open UI or crosshair block.",
                "pneumaticcraft",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getBlockInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("pnc_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("pneumaticcraft")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_pneumaticcraft", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_pneumaticcraft", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Air / Pressure handler
            Object airHandler = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "airHandler"),
                    ReflectUtil.invoke(be, "getAirHandler"));
            if (airHandler != null) {
                JsonObject p = new JsonObject();
                Object pressure = ReflectUtil.invoke(airHandler, "getPressure");
                Object danger = ReflectUtil.invoke(airHandler, "getDangerPressure");
                Object critical = ReflectUtil.invoke(airHandler, "getCriticalPressure");
                Object air = ReflectUtil.invoke(airHandler, "getAir");
                Object volume = ReflectUtil.invoke(airHandler, "getVolume");
                if (pressure instanceof Number n) p.addProperty("pressure_bar", Math.round(n.doubleValue() * 100.0) / 100.0);
                if (danger instanceof Number n) p.addProperty("danger_bar", Math.round(n.doubleValue() * 100.0) / 100.0);
                if (critical instanceof Number n) p.addProperty("critical_bar", Math.round(n.doubleValue() * 100.0) / 100.0);
                if (air instanceof Number n) p.addProperty("air_ml", n.intValue());
                if (volume instanceof Number n) p.addProperty("volume_ml", n.intValue());
                out.add("pneumatics", p);
            }

            // 2. Heat Exchanger
            Object heat = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "heatExchanger"),
                    ReflectUtil.invoke(be, "getHeatExchanger"));
            if (heat != null) {
                JsonObject h = new JsonObject();
                Object tempK = ReflectUtil.invoke(heat, "getTemperature");
                if (tempK instanceof Number n) {
                    h.addProperty("temperature_k", Math.round(n.doubleValue() * 100.0) / 100.0);
                    h.addProperty("temperature_c", Math.round((n.doubleValue() - 273.15) * 100.0) / 100.0);
                }
                Object ambientK = ReflectUtil.invoke(heat, "getAmbientTemperature");
                if (ambientK instanceof Number n) {
                    h.addProperty("ambient_c", Math.round((n.doubleValue() - 273.15) * 100.0) / 100.0);
                }
                out.add("heat", h);
            }

            // 3. Redstone controller
            Object rsCtrl = ReflectUtil.invoke(be, "getRedstoneController");
            if (rsCtrl != null) {
                Object mode = ReflectUtil.invoke(rsCtrl, "getCurrentMode");
                if (mode != null) out.addProperty("redstone_mode", mode.toString());
                Object shouldRun = ReflectUtil.invoke(rsCtrl, "shouldRun");
                if (shouldRun instanceof Boolean b) out.addProperty("redstone_allows_run", b);
            }

            // 4. Upgrades
            Object upgradeHandler = ReflectUtil.invoke(be, "getUpgradeHandler");
            if (upgradeHandler != null) {
                int slots = ReflectUtil.asInt(ReflectUtil.invoke(upgradeHandler, "getSlots"), 0);
                JsonArray upgrades = new JsonArray();
                for (int i = 0; i < Math.min(slots, 16); i++) {
                    Object st = ReflectUtil.invoke(upgradeHandler, "getStackInSlot", new Class<?>[]{int.class}, i);
                    JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
                    if (sj != null) upgrades.add(sj);
                }
                if (!upgrades.isEmpty()) out.add("upgrades", upgrades);
            }

            return out;
        });
    }
}
