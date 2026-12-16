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
 * Conditional integration for Draconic Evolution (龙之研究 / 龙研, MC 1.20.x & 1.21.x).
 * Inspects Energy Core (tier 1..8, OP/FE stored/capacity/IO rate), Draconic Reactor
 * (state, temperature, containment shield, saturation, fuel, chaos/converted fuel, generation, fail-safe),
 * Fusion Crafting Core (status, progress, recipe, injectors), and Energy Pylons/Crystals.
 */
public final class DraconicEvolutionIntegration implements ModIntegration {

    @Override
    public String id() {
        return "draconicevolution";
    }

    @Override
    public String displayName() {
        return "Draconic Evolution";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("draconicevolution");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("draconicevolution")
                && (ReflectUtil.hasClass("com.brandon3055.draconicevolution.blocks.tileentity.TileEnergyCore")
                || ReflectUtil.hasClass("com.brandon3055.draconicevolution.blocks.reactor.tileentity.TileReactorCore")
                || ReflectUtil.hasClass("com.brandon3055.draconicevolution.DraconicEvolution"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "de_get_block_info",
                "[Draconic Evolution / 龙研] Inspect a Draconic Evolution block: Energy Core (tier, OP/FE stored, max capacity, IO rate), Draconic Reactor (state, temperature, shield, saturation, fuel, converted chaos, fail-safe, generation rate), Fusion Crafting Core (crafting state, stage, progress, injectors), or Energy Pylon/Crystal. Omit coords to inspect open UI or crosshair block.",
                "draconicevolution",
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
        return List.of("de_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("draconicevolution") && !cls.contains("brandon3055")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_draconic_evolution", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_draconic_evolution", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Energy Core / General OP Energy (handles ManagedLong/ManagedInt/BigInteger via get())
            Object opStored = unwrapManaged(IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getExtendedStorage"),
                    ReflectUtil.getField(be, "energy"),
                    ReflectUtil.getField(be, "opStorage")));
            Object opCap = unwrapManaged(IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getExtendedCapacity"),
                    ReflectUtil.invoke(be, "getMaxEnergyStored")));
            if (opStored != null || opCap != null) {
                JsonObject e = new JsonObject();
                if (opStored != null) e.addProperty("stored", opStored.toString());
                if (opCap != null) e.addProperty("capacity", opCap.toString());
                e.addProperty("unit", "OP/FE");
                Object transfer = unwrapManaged(ReflectUtil.getField(be, "transferRate"));
                if (transfer instanceof Number n) e.addProperty("transfer_rate_per_tick", n.longValue());
                out.add("energy", e);
            } else {
                JsonObject e = IntegrationHelper.serializeEnergyStorage(ReflectUtil.getField(be, "opStorage"), "OP/FE");
                if (e != null) out.add("energy", e);
            }

            // Tier & active/valid flags (Energy Core)
            Object tier = unwrapManaged(ReflectUtil.getField(be, "tier"));
            Object active = unwrapManaged(ReflectUtil.getField(be, "active"));
            Object coreValid = unwrapManaged(ReflectUtil.getField(be, "coreValid"));
            if (tier instanceof Number n) out.addProperty("tier", n.intValue());
            if (active instanceof Boolean b) out.addProperty("active", b);
            if (coreValid instanceof Boolean b) out.addProperty("structure_valid", b);

            // 2. Draconic Reactor Core telemetry (critical safety metrics!)
            Object reactorState = unwrapManaged(ReflectUtil.getField(be, "reactorState"));
            Object temperature = unwrapManaged(ReflectUtil.getField(be, "temperature"));
            if (reactorState != null || temperature != null) {
                JsonObject r = new JsonObject();
                if (reactorState != null) r.addProperty("state", reactorState.toString());
                if (temperature instanceof Number n) r.addProperty("temperature_c", Math.round(n.doubleValue() * 100.0) / 100.0);
                addManagedDouble(be, "shieldCharge", r, "shield_charge");
                addManagedDouble(be, "maxShieldCharge", r, "max_shield_charge");
                addManagedDouble(be, "saturation", r, "energy_saturation");
                addManagedDouble(be, "maxSaturation", r, "max_energy_saturation");
                addManagedDouble(be, "reactableFuel", r, "reactable_fuel");
                addManagedDouble(be, "convertedFuel", r, "converted_chaos");
                addManagedDouble(be, "generationRate", r, "generation_rate_op_t");
                addManagedDouble(be, "fieldInputRate", r, "field_input_rate_op_t");
                addManagedDouble(be, "fuelUseRate", r, "fuel_use_rate");
                Object failSafe = unwrapManaged(ReflectUtil.getField(be, "failSafeMode"));
                if (failSafe instanceof Boolean b) r.addProperty("fail_safe_mode", b);
                out.add("reactor", r);
            }

            // 3. Fusion Crafting Core telemetry
            Object craftingState = unwrapManaged(IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "craftingState"),
                    ReflectUtil.invoke(be, "getCraftingStage")));
            Object activeRecipe = ReflectUtil.getField(be, "activeRecipe");
            if (craftingState != null || activeRecipe != null) {
                JsonObject fusion = new JsonObject();
                if (craftingState != null) fusion.addProperty("state", craftingState.toString());
                Object stage = unwrapManaged(ReflectUtil.getField(be, "craftingStage"));
                if (stage instanceof Number n) fusion.addProperty("stage_ticks", n.intValue());
                if (activeRecipe != null) fusion.addProperty("active_recipe", activeRecipe.toString());
                Object injectors = ReflectUtil.invoke(be, "getInjectors");
                if (injectors instanceof Collection<?> col) fusion.addProperty("injector_count", col.size());
                out.add("fusion_crafting", fusion);
            }

            // 4. Energy Pylon / Crystal mode
            Object isOutput = unwrapManaged(ReflectUtil.getField(be, "isOutputMode"));
            if (isOutput instanceof Boolean b) out.addProperty("pylon_output_mode", b);

            Object coreOffset = unwrapManaged(ReflectUtil.getField(be, "coreOffset"));
            if (coreOffset != null) out.addProperty("linked_core_offset", coreOffset.toString());

            // 5. Connected Energy Crystals
            Object linked = ReflectUtil.invoke(be, "getLinks");
            if (linked instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray links = new JsonArray();
                for (Object l : col) {
                    if (l != null) links.add(l.toString());
                }
                out.add("crystal_links", links);
            }

            return out;
        });
    }

    private static Object unwrapManaged(Object obj) {
        if (obj == null) return null;
        if (obj instanceof Number || obj instanceof Boolean || obj instanceof String || obj.getClass().isEnum()) {
            return obj;
        }
        // BrandonsCore ManagedData / ManagedDouble / ManagedLong / ManagedBool / ManagedEnum
        if (obj.getClass().getName().contains("brandon3055")) {
            Object val = ReflectUtil.invoke(obj, "get");
            if (val != null) return val;
        }
        return obj;
    }

    private static void addManagedDouble(Object be, String field, JsonObject target, String key) {
        Object v = unwrapManaged(ReflectUtil.getField(be, field));
        if (v instanceof Number n) {
            target.addProperty(key, Math.round(n.doubleValue() * 100.0) / 100.0);
        }
    }
}
