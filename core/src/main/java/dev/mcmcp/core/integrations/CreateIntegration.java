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
 * Conditional integration for Create (机械动力, MC 1.20.x & 1.21.x, including Create 6.0).
 * Inspects kinetic blocks (RPM, stress capacity/impact, overstressed, network ID),
 * fluid tanks & steam boilers (boiler level, water/heat/size, active),
 * mechanical belts/basins/depots/crafters/blaze burners, and Stock Logistics summaries.
 */
public final class CreateIntegration implements ModIntegration {

    @Override
    public String id() {
        return "create";
    }

    @Override
    public String displayName() {
        return "Create";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("create");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("create")
                && (ReflectUtil.hasClass("com.simibubi.create.content.kinetics.base.KineticBlockEntity")
                || ReflectUtil.hasClass("com.simibubi.create.Create"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "create_get_block_info",
                "[Create / 机械动力] Inspect a Create kinetic/fluid/steam/processing block: RPM speed, stress capacity & impact (SU), overstressed state, kinetic network, fluid tank & steam boiler level/heat/water, blaze burner heat, depot/basin items. Omit coords to inspect open UI or crosshair block.",
                "create",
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
        return List.of("create_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("simibubi.create") && !cls.contains("create")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_create", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_create", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. KineticBlockEntity telemetry
            Class<?> kineticCls = ReflectUtil.findClass("com.simibubi.create.content.kinetics.base.KineticBlockEntity");
            if (kineticCls != null && kineticCls.isInstance(be)) {
                JsonObject kin = new JsonObject();
                kin.addProperty("speed_rpm", ReflectUtil.asDouble(ReflectUtil.invoke(be, "getSpeed"), 0));
                kin.addProperty("theoretical_speed_rpm", ReflectUtil.asDouble(ReflectUtil.invoke(be, "getTheoreticalSpeed"), 0));
                kin.addProperty("overstressed", ReflectUtil.asBoolean(ReflectUtil.invoke(be, "isOverStressed"), false));
                kin.addProperty("is_source", ReflectUtil.asBoolean(ReflectUtil.invoke(be, "isSource"), false));

                Object cap = ReflectUtil.getField(be, "capacity");
                Object stress = ReflectUtil.getField(be, "stress");
                Object netSize = ReflectUtil.getField(be, "networkSize");
                Object netId = ReflectUtil.getField(be, "network");
                if (cap instanceof Number n) kin.addProperty("network_capacity_su", n.doubleValue());
                if (stress instanceof Number n) kin.addProperty("network_stress_su", n.doubleValue());
                if (netSize instanceof Number n) kin.addProperty("network_size", n.intValue());
                if (netId != null) kin.addProperty("network_id", netId.toString());

                Object stressApplied = ReflectUtil.invoke(be, "calculateStressApplied");
                Object addedCap = ReflectUtil.invoke(be, "calculateAddedStressCapacity");
                if (stressApplied instanceof Number n) kin.addProperty("block_stress_per_rpm", n.doubleValue());
                if (addedCap instanceof Number n) kin.addProperty("block_capacity_per_rpm", n.doubleValue());

                out.add("kinetics", kin);
            }

            // 2. Fluid Tank & Steam Boiler
            Object controller = ReflectUtil.invoke(be, "getControllerBE");
            Object tankBe = controller != null ? controller : be;
            Object tankInv = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(tankBe, "getTankInventory"),
                    ReflectUtil.getField(tankBe, "tankInventory"));
            JsonArray fluids = IntegrationHelper.readFluidHandler(tankInv);
            if (!fluids.isEmpty()) {
                out.add("fluids", fluids);
                Object width = ReflectUtil.invoke(tankBe, "getWidth");
                Object height = ReflectUtil.invoke(tankBe, "getHeight");
                if (width instanceof Number w && height instanceof Number h) {
                    JsonObject dim = new JsonObject();
                    dim.addProperty("width", w.intValue());
                    dim.addProperty("height", h.intValue());
                    out.add("tank_dimensions", dim);
                }
            }

            Object boiler = ReflectUtil.getField(tankBe, "boiler");
            if (boiler != null) {
                boolean active = ReflectUtil.asBoolean(ReflectUtil.invoke(boiler, "isActive"), false);
                boolean passive = ReflectUtil.asBoolean(ReflectUtil.invoke(boiler, "isPassive"), false);
                if (active || passive) {
                    JsonObject b = new JsonObject();
                    b.addProperty("active", active);
                    b.addProperty("passive", passive);
                    Object level = ReflectUtil.getField(boiler, "boilerLevel");
                    Object heat = ReflectUtil.getField(boiler, "activeHeat");
                    Object water = ReflectUtil.getField(boiler, "waterSupply");
                    Object engines = ReflectUtil.getField(boiler, "attachedEngines");
                    Object whistles = ReflectUtil.getField(boiler, "attachedWhistles");
                    if (level instanceof Number n) b.addProperty("boiler_level", n.intValue());
                    if (heat instanceof Number n) b.addProperty("active_heat", n.intValue());
                    if (water instanceof Number n) b.addProperty("water_supply_mb_per_t", n.doubleValue());
                    if (engines instanceof Number n) b.addProperty("attached_engines", n.intValue());
                    if (whistles instanceof Number n) b.addProperty("attached_whistles", n.intValue());
                    out.add("boiler", b);
                }
            }

            // 3. Blaze Burner Heat Level
            Object heatLevel = ReflectUtil.invoke(be, "getHeatLevelFromBlock");
            if (heatLevel != null) {
                JsonObject burner = new JsonObject();
                burner.addProperty("heat_level", heatLevel.toString());
                Object rem = ReflectUtil.getField(be, "remainingBurnTime");
                if (rem instanceof Number n) burner.addProperty("remaining_burn_time", n.intValue());
                out.add("blaze_burner", burner);
            }

            // 4. Depot / Held Item
            Object heldItem = ReflectUtil.invoke(be, "getHeldItem");
            JsonObject heldJson = IntegrationHelper.serializeItemStackSimple(heldItem);
            if (heldJson != null) out.add("held_item", heldJson);

            // 5. Create 6.0 Logistics / Stock Network ID if present
            Object behaviour = ReflectUtil.getField(be, "behaviour");
            if (behaviour != null) {
                Object freqId = ReflectUtil.getField(behaviour, "freqId");
                if (freqId != null) out.addProperty("logistics_network_id", freqId.toString());
            }

            return out;
        });
    }
}
