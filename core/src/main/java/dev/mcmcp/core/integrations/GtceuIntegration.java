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
 * Conditional GregTech CEu Modern (GTCEu) integration.
 * Automatically enabled only when 'gtceu' is loaded.
 */
public class GtceuIntegration implements ModIntegration {
    private static final String META_MACHINE = "com.gregtechceu.gtceu.api.machine.MetaMachine";

    @Override
    public String id() {
        return "gtceu";
    }

    @Override
    public String displayName() {
        return "GregTech CEu Modern";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("gtceu");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("gtceu") && ReflectUtil.hasClass(META_MACHINE);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "gtceu_get_machine_info",
                "[GTCEu] Inspect a GregTech CEu MetaMachine at (x, y, z) or the targeted block: machine ID, tier, multiblock formed state, recipe logic status/progress/workingEnabled.",
                "gtceu",
                JsonHelper.objectSchema()
                        .intProp("x", "Block X (optional: defaults to targeted block)")
                        .intProp("y", "Block Y")
                        .intProp("z", "Block Z")
                        .build(),
                args -> McpToolResult.json(runBestThread(bridge, () -> inspectMachine(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"))))
        ));
        return List.of("gtceu_get_machine_info");
    }

    private <T> T runBestThread(GameBridge bridge, java.util.concurrent.Callable<T> task) throws Exception {
        return bridge.hasIntegratedOrDedicatedServer() ? bridge.runOnServerThread(task) : bridge.runOnMainThread(task);
    }

    private JsonObject inspectMachine(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object level = bridge.getServerLevelObject();
        if (level == null) level = bridge.getClientLevelObject();

        Object machine = null;
        int tx = 0, ty = 0, tz = 0;

        if (x != null && y != null && z != null) {
            tx = x; ty = y; tz = z;
            Object pos = bridge.getBlockPosObject(tx, ty, tz);
            machine = ReflectUtil.invokeStatic(META_MACHINE, "getMachine", level, pos);
        } else {
            // 1. Check if an LDLib ModularUI screen is open for a MetaMachine
            Object screen = bridge.getCurrentScreenObject();
            if (screen != null) {
                Object mui = ReflectUtil.getField(screen, "modularUI");
                Object holder = mui != null ? ReflectUtil.getField(mui, "holder") : null;
                if (holder != null && holder.getClass().getName().contains("gtceu")) {
                    Object pos = ReflectUtil.invoke(holder, "getPos");
                    if (pos != null) {
                        tx = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
                        ty = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
                        tz = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
                        machine = ReflectUtil.invokeStatic(META_MACHINE, "getMachine", level, pos);
                    }
                    if (machine == null) machine = holder;
                }
            }
            // 2. Fallback to crosshair block
            if (machine == null) {
                int[] targeted = bridge.getTargetedBlockCoords(8.0);
                if (targeted == null) throw new IllegalArgumentException("No coordinates provided, no open GTCEu UI, and player is not looking at a block.");
                tx = targeted[0]; ty = targeted[1]; tz = targeted[2];
                Object pos = bridge.getBlockPosObject(tx, ty, tz);
                machine = ReflectUtil.invokeStatic(META_MACHINE, "getMachine", level, pos);
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("x", tx);
        out.addProperty("y", ty);
        out.addProperty("z", tz);
        if (machine == null) {
            out.addProperty("is_gtceu_machine", false);
            return out;
        }

        out.addProperty("is_gtceu_machine", true);
        out.addProperty("machine_class", machine.getClass().getName());
        Object def = ReflectUtil.invoke(machine, "getDefinition");
        if (def != null) {
            Object id = ReflectUtil.invoke(def, "getId");
            if (id != null) out.addProperty("machine_id", id.toString());
            Object tier = ReflectUtil.invoke(def, "getTier");
            if (tier instanceof Number n) out.addProperty("tier", n.intValue());
        }

        Object formed = ReflectUtil.invoke(machine, "isFormed");
        if (formed instanceof Boolean b) out.addProperty("multiblock_formed", b);
        Object overclockTier = ReflectUtil.invoke(machine, "getOverclockTier");
        if (overclockTier instanceof Number n) out.addProperty("overclock_tier", n.intValue());

        // Energy container (EU)
        Object energyContainer = ReflectUtil.getField(machine, "energyContainer");
        if (energyContainer == null) energyContainer = ReflectUtil.invoke(machine, "getEnergyContainer");
        if (energyContainer != null) {
            JsonObject eo = new JsonObject();
            long stored = ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getEnergyStored"), 0L);
            long cap = ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getEnergyCapacity"), 0L);
            eo.addProperty("stored_eu", stored);
            eo.addProperty("capacity_eu", cap);
            eo.addProperty("input_voltage", ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getInputVoltage"), 0L));
            eo.addProperty("input_amperage", ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getInputAmperage"), 0L));
            eo.addProperty("output_voltage", ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getOutputVoltage"), 0L));
            eo.addProperty("output_amperage", ReflectUtil.asLong(ReflectUtil.invoke(energyContainer, "getOutputAmperage"), 0L));
            if (cap > 0) eo.addProperty("fill_percent", Math.round((stored * 10000.0) / cap) / 100.0);
            out.add("energy_eu", eo);
        }

        // Fluid tanks (importFluids / exportFluids / tank)
        com.google.gson.JsonArray tanks = new com.google.gson.JsonArray();
        collectGtFluidTanks(bridge, ReflectUtil.getField(machine, "importFluids"), "input", tanks);
        collectGtFluidTanks(bridge, ReflectUtil.getField(machine, "exportFluids"), "output", tanks);
        collectGtFluidTanks(bridge, ReflectUtil.getField(machine, "tank"), "tank", tanks);
        if (!tanks.isEmpty()) out.add("fluid_tanks", tanks);

        Object recipeLogic = ReflectUtil.invoke(machine, "getRecipeLogic");
        if (recipeLogic != null) {
            JsonObject rl = new JsonObject();
            rl.addProperty("status", ReflectUtil.asString(ReflectUtil.invoke(recipeLogic, "getStatus")));
            rl.addProperty("active", ReflectUtil.asBoolean(ReflectUtil.invoke(recipeLogic, "isActive"), false));
            rl.addProperty("working", ReflectUtil.asBoolean(ReflectUtil.invoke(recipeLogic, "isWorking"), false));
            rl.addProperty("working_enabled", ReflectUtil.asBoolean(ReflectUtil.invoke(recipeLogic, "isWorkingEnabled"), false));
            rl.addProperty("progress", ReflectUtil.asInt(ReflectUtil.invoke(recipeLogic, "getProgress"), 0));
            rl.addProperty("max_progress", ReflectUtil.asInt(ReflectUtil.invoke(recipeLogic, "getMaxProgress"), 0));
            rl.addProperty("progress_percent", ReflectUtil.asDouble(ReflectUtil.invoke(recipeLogic, "getProgressPercent"), 0.0));
            rl.addProperty("consecutive_recipes", ReflectUtil.asInt(ReflectUtil.invoke(recipeLogic, "getConsecutiveRecipes"), 0));
            out.add("recipe_logic", rl);
        }

        return out;
    }

    private static void collectGtFluidTanks(GameBridge bridge, Object handler, String role, com.google.gson.JsonArray out) {
        if (handler == null) return;
        int count = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getTanks"), 0);
        for (int i = 0; i < count; i++) {
            Object fs = ReflectUtil.invoke(handler, "getFluidInTank", i);
            int cap = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getTankCapacity", i), 0);
            int amount = ReflectUtil.asInt(ReflectUtil.invoke(fs, "getAmount"), 0);
            JsonObject to = new JsonObject();
            to.addProperty("role", role);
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
            out.add(to);
        }
    }
}
