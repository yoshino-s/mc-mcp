package dev.mcmcp.core.integrations;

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
 * Conditional integration for Extreme Reactors 2 (`bigreactors`) & Bigger Reactors (`biggerreactors`).
 * Inspects multiblock Reactors (assembled, active, fuel/waste, reactivity, core/casing temp,
 * energy/steam generation) and Turbines (rotor RPM, coils engaged, blade efficiency, energy output).
 */
public final class ExtremeReactorsIntegration implements ModIntegration {

    @Override
    public String id() {
        return "extremereactors";
    }

    @Override
    public String displayName() {
        return "Extreme Reactors / Bigger Reactors";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("bigreactors");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return (bridge.isModLoaded("bigreactors") || bridge.isModLoaded("biggerreactors"))
                && (ReflectUtil.hasClass("it.zerono.mods.extremereactors.gamecontent.multiblock.reactor.MultiblockReactor")
                || ReflectUtil.hasClass("it.zerono.mods.extremereactors.gamecontent.multiblock.turbine.MultiblockTurbine")
                || ReflectUtil.hasClass("net.roguelogix.biggerreactors.multiblocks.reactor.ReactorMultiblockController"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "reactor_get_info",
                "[Extreme Reactors / Bigger Reactors] Inspect a Reactor or Turbine multiblock part/controller: assembled & active state, fuel & waste mB, core/casing temperature, reactivity, FE/steam production, or Turbine rotor RPM & coils. Omit coords to inspect open UI or crosshair block.",
                "extremereactors",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getReactorInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("reactor_get_info");
    }

    private JsonObject getReactorInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("extremereactors") && !cls.contains("biggerreactors") && !cls.contains("zerono")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_reactor_mod", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_reactor_mod", true);
            IntegrationHelper.addCommonHeader(be, out);

            // Resolve multiblock controller from part BlockEntity
            Object controller = IntegrationHelper.firstNonNull(
                    unwrapOptional(ReflectUtil.invoke(be, "getMultiblockController")),
                    ReflectUtil.invoke(be, "controller"));
            Object target = controller != null ? controller : be;
            out.addProperty("controller_class", target.getClass().getSimpleName());

            Object assembled = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "isAssembled"),
                    ReflectUtil.invoke(be, "isMachineAssembled"));
            if (assembled instanceof Boolean b) out.addProperty("assembled", b);

            Object active = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "isMachineActive"),
                    ReflectUtil.invoke(target, "active"));
            if (active instanceof Boolean b) out.addProperty("active", b);

            // Fuel & Temperatures (Extreme Reactors 2 + Bigger Reactors)
            putDouble(out, "fuel_temp_c", IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "getFuelHeatValue"),
                    ReflectUtil.invoke(target, "fuelTemperature")));
            putDouble(out, "casing_temp_c", IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "getCasingHeatValue"),
                    ReflectUtil.invoke(target, "casingTemperature")));
            putDouble(out, "fuel_consumed_mb_per_t", ReflectUtil.invoke(target, "getFuelConsumedLastTick"));
            putDouble(out, "energy_generated_per_t", IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "getEnergyGeneratedLastTick"),
                    ReflectUtil.invoke(target, "energyGeneratedLastTick")));

            // Fuel container
            Object fuelCont = ReflectUtil.invoke(target, "getFuelContainer");
            if (fuelCont != null) {
                JsonObject fc = new JsonObject();
                putLong(fc, "fuel_mb", ReflectUtil.invoke(fuelCont, "getFuelAmount"));
                putLong(fc, "waste_mb", ReflectUtil.invoke(fuelCont, "getWasteAmount"));
                putLong(fc, "capacity_mb", ReflectUtil.invoke(fuelCont, "getCapacity"));
                out.add("fuel", fc);
            }

            // Turbine metrics
            Object rpm = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(target, "getRotorSpeed"),
                    ReflectUtil.invoke(target, "rotorRPM"));
            if (rpm instanceof Number n) {
                JsonObject turb = new JsonObject();
                turb.addProperty("rotor_rpm", Math.round(n.doubleValue() * 100.0) / 100.0);
                Object coils = ReflectUtil.invoke(target, "isInductorEngaged");
                if (coils instanceof Boolean b) turb.addProperty("coils_engaged", b);
                putDouble(turb, "blade_efficiency", ReflectUtil.invoke(target, "getRotorEfficiencyLastTick"));
                putLong(turb, "max_intake_mb_t", ReflectUtil.invoke(target, "getMaxIntakeRate"));
                out.add("turbine", turb);
            }

            return out;
        });
    }

    private static Object unwrapOptional(Object obj) {
        if (obj instanceof java.util.Optional<?> opt) return opt.orElse(null);
        return obj;
    }

    private static void putDouble(JsonObject o, String key, Object val) {
        if (val instanceof Number n) o.addProperty(key, Math.round(n.doubleValue() * 100.0) / 100.0);
    }

    private static void putLong(JsonObject o, String key, Object val) {
        if (val instanceof Number n) o.addProperty(key, n.longValue());
    }
}
