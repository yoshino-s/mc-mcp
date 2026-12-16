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
 * Conditional integration for Oritech (奥瑞科技, MC 1.21.x Fabric & NeoForge).
 * Inspects Oritech machines, generators, multiblocks, addons/extenders, energy/fluid buffers,
 * speed/efficiency multipliers, progress, and particle accelerator telemetry.
 */
public final class OritechIntegration implements ModIntegration {

    @Override
    public String id() {
        return "oritech";
    }

    @Override
    public String displayName() {
        return "Oritech";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("oritech");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("oritech")
                && (ReflectUtil.hasClass("rearth.oritech.block.base.entity.MachineBlockEntity")
                || ReflectUtil.hasClass("rearth.oritech.Oritech"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "oritech_get_machine_info",
                "[Oritech / 奥瑞科技] Inspect an Oritech machine, generator, energy storage, multiblock, or particle accelerator: RF energy, fluid tanks, connected addons & speed/efficiency multipliers, recipe progress, active/disabled state, and multiblock assembly status. Omit coords to inspect open UI or crosshair block.",
                "oritech",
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
        return List.of("oritech_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("oritech")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_oritech", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_oritech", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Energy Storage (TeamReborn / Oritech DynamicEnergyStorage)
            Object energyStorage = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "energyStorage"),
                    ReflectUtil.invoke(be, "getEnergyStorageForMultiblock", new Class<?>[]{Object.class}, (Object) null));
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energyStorage, "RF");
            if (energyJson != null) {
                Object maxInsert = ReflectUtil.getField(energyStorage, "maxInsert");
                Object maxExtract = ReflectUtil.getField(energyStorage, "maxExtract");
                if (maxInsert instanceof Number n) energyJson.addProperty("max_insert", n.longValue());
                if (maxExtract instanceof Number n) energyJson.addProperty("max_extract", n.longValue());
                out.add("energy", energyJson);
            }

            // 2. Machine Progress & State
            Object progress = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getProgress"),
                    ReflectUtil.getField(be, "progress"));
            Object currentRecipe = ReflectUtil.getField(be, "currentRecipe");
            Object disabled = ReflectUtil.getField(be, "disabledViaRedstone");
            Object energyPerTick = ReflectUtil.invoke(be, "getEnergyPerTick");
            if (progress instanceof Number n) out.addProperty("progress", n.intValue());
            if (disabled instanceof Boolean b) out.addProperty("disabled_by_redstone", b);
            if (energyPerTick instanceof Number n) out.addProperty("energy_per_tick", n.longValue());
            if (currentRecipe != null) {
                Object time = ReflectUtil.invoke(currentRecipe, "getTime");
                if (time instanceof Number n) out.addProperty("recipe_time", n.intValue());
                out.addProperty("active_recipe", currentRecipe.toString());
            }

            // 3. Addons & Multipliers (MachineAddonController)
            Object speedMult = ReflectUtil.invoke(be, "getSpeedMultiplier");
            Object effMult = ReflectUtil.invoke(be, "getEfficiencyMultiplier");
            Object addonData = ReflectUtil.invoke(be, "getBaseAddonData");
            if (speedMult instanceof Number || effMult instanceof Number || addonData != null) {
                JsonObject addons = new JsonObject();
                if (speedMult instanceof Number n) addons.addProperty("speed_multiplier", n.doubleValue());
                if (effMult instanceof Number n) addons.addProperty("efficiency_multiplier", n.doubleValue());
                Object connected = ReflectUtil.invoke(be, "getConnectedAddons");
                if (connected instanceof Collection<?> col) {
                    addons.addProperty("connected_addon_count", col.size());
                }
                if (addonData != null) {
                    Object extraChambers = ReflectUtil.invoke(addonData, "extraChambers");
                    if (extraChambers instanceof Number n) addons.addProperty("extra_chambers", n.intValue());
                    Object extraBurst = ReflectUtil.invoke(addonData, "extraBurstTicks");
                    if (extraBurst instanceof Number n) addons.addProperty("extra_burst_ticks", n.intValue());
                }
                out.add("addons", addons);
            }

            // 4. Multiblock assembly state
            Object corePositions = ReflectUtil.invoke(be, "getConnectedCores");
            Object isAssembled = ReflectUtil.invoke(be, "isActive");
            if (corePositions instanceof Collection<?> col) {
                JsonObject mb = new JsonObject();
                mb.addProperty("connected_cores", col.size());
                if (isAssembled instanceof Boolean b) mb.addProperty("active", b);
                out.add("multiblock", mb);
            }

            // 5. Fluid storages (single or input/output)
            JsonArray fluids = new JsonArray();
            for (String field : new String[]{"fluidStorage", "inputStorage", "outputStorage", "boilerStorage"}) {
                Object fs = ReflectUtil.getField(be, field);
                if (fs == null) continue;
                Object amt = ReflectUtil.invoke(fs, "getAmount");
                Object cap = ReflectUtil.invoke(fs, "getCapacity");
                Object stack = ReflectUtil.invoke(fs, "getStack");
                if (amt != null || cap != null || stack != null) {
                    JsonObject tj = new JsonObject();
                    tj.addProperty("name", field);
                    if (amt instanceof Number n) tj.addProperty("amount_mb", n.longValue());
                    if (cap instanceof Number n) tj.addProperty("capacity_mb", n.longValue());
                    if (stack != null) tj.addProperty("fluid", stack.toString());
                    fluids.add(tj);
                }
            }
            if (!fluids.isEmpty()) out.add("fluids", fluids);

            // 6. Particle Accelerator specific fields
            Object activeParticle = ReflectUtil.getField(be, "activeParticle");
            if (activeParticle != null) {
                JsonObject pa = new JsonObject();
                Object velocity = ReflectUtil.getField(activeParticle, "velocity");
                if (velocity instanceof Number n) pa.addProperty("velocity", n.doubleValue());
                pa.addProperty("summary", activeParticle.toString());
                out.add("particle_accelerator", pa);
            }

            return out;
        });
    }
}
