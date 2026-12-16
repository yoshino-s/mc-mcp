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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Conditional integration for NeoECO AE Extension ("neo eco", 'neoecoae' / 'neoecoprototype').
 * Inspects ECO Computation/Storage/Crafting multiblock systems, Integrated & Large Integrated
 * Working Stations (thermal, coolant, overclock, pattern provider), ECO pattern buses,
 * ECOCraftingNetworkSettings (cycle planning & lite crafting), and ECOPatternPushDiagnostics.
 */
public final class NeoEcoAeIntegration implements ModIntegration {

    private static final String NEOECO_PLANNING_SERVICE = "cn.dancingsnow.neoecoae.grid.crafting.planner.ECOPlanningService";
    private static final String NEOECO_NET_SETTINGS = "cn.dancingsnow.neoecoae.api.me.network.ECOCraftingNetworkSettings";

    @Override
    public String id() {
        return "neoecoae";
    }

    @Override
    public String displayName() {
        return "NeoECO AE Extension";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("neoecoae", "neoecoprototype");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("neoecoae")
                || bridge.isModLoaded("neoecoprototype")
                || ReflectUtil.findClass(NEOECO_PLANNING_SERVICE) != null;
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        registry.register(new McpTool(
                "neoeco_inspect",
                "Inspect a NeoECO ('neo eco' / neoecoae) block entity: Computation/Storage/Crafting multiblock system, Integrated or Large Integrated Working Station (thermal, coolant, overclock, progress, energy), ECO Pattern Bus, or Drive/Hatch.",
                "neoecoae",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional X coordinate (omit to use open GUI or crosshair target)")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> McpToolResult.json(IntegrationHelper.runOnBestThread(bridge, () -> inspect(bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"))))
        ));
        names.add("neoeco_inspect");

        registry.register(new McpTool(
                "neoeco_network_overview",
                "Overview of NeoECO ('neo eco' / neoecoae) systems on an ME Grid: ECO planner availability, network planning settings (cycle planning, lite crafting / ignore substitutions, fuzzy IDs), Computation/Storage/Crafting multiblocks, and pattern push diagnostics.",
                "neoecoae",
                JsonHelper.objectSchema()
                        .intProp("limit", "Max NeoECO nodes to list (default 100, max 300)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    int limit = Math.min(300, Math.max(1, JsonHelper.getInt(args, "limit", 100)));
                    return McpToolResult.json(IntegrationHelper.runOnBestThread(bridge, () -> networkOverview(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            limit)));
                }
        ));
        names.add("neoeco_network_overview");

        return names;
    }

    private JsonObject inspect(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No NeoECO (neoecoae) BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        if (!cls.contains("neoecoae") && !cls.contains("neoeco")) {
            throw new IllegalArgumentException("Target BlockEntity is not a NeoECO block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);

        // 1. AE2 Node
        JsonObject nodeInfo = IntegrationHelper.extractAe2NodeInfo(be);
        if (nodeInfo != null) out.add("ae2_node", nodeInfo);

        // 2. Multiblock / ECO System status (Computation, Storage, Crafting, Large Integrated Working Station)
        JsonObject multi = new JsonObject();
        Object formed = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isFormed"),
                ReflectUtil.invoke(be, "isStructureFormed"),
                ReflectUtil.getField(be, "formed"));
        if (formed instanceof Boolean b) multi.addProperty("formed", b);
        Object tier = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getTier"),
                ReflectUtil.getField(be, "tier"));
        if (tier != null) multi.addProperty("tier", tier.toString());
        Object active = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isActive"),
                ReflectUtil.invoke(be, "isWorking"),
                ReflectUtil.invoke(be, "isRunning"));
        if (active instanceof Boolean b) multi.addProperty("active", b);
        Object overclock = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isOverclocked"),
                ReflectUtil.invoke(be, "getOverclockLevel"),
                ReflectUtil.getField(be, "overclocked"));
        if (overclock != null) multi.addProperty("overclock", overclock.toString());
        Object activeCooling = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isActiveCooling"),
                ReflectUtil.invoke(be, "hasActiveCooling"),
                ReflectUtil.getField(be, "activeCooling"));
        if (activeCooling instanceof Boolean b) multi.addProperty("active_cooling", b);
        Object heat = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getHeat"),
                ReflectUtil.invoke(be, "getTemperature"),
                ReflectUtil.getField(be, "heat"));
        if (heat instanceof Number n) multi.addProperty("heat", n.doubleValue());
        Object maxHeat = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMaxHeat"),
                ReflectUtil.invoke(be, "getMaxTemperature"),
                ReflectUtil.getField(be, "maxHeat"));
        if (maxHeat instanceof Number n) multi.addProperty("max_heat", n.doubleValue());
        Object parallel = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getParallelCount"),
                ReflectUtil.invoke(be, "getParallelism"),
                ReflectUtil.invoke(be, "getThreadCount"));
        if (parallel instanceof Number n) multi.addProperty("parallel_or_threads", n.longValue());
        Object storageBytes = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getTotalBytes"),
                ReflectUtil.invoke(be, "getAvailableStorage"));
        if (storageBytes instanceof Number n) multi.addProperty("storage_bytes", n.longValue());
        if (multi.size() > 0) out.add("eco_system", multi);

        // 3. Working Station progress, energy & coolant fluid tanks
        JsonObject machine = new JsonObject();
        Object prog = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getProgress"), ReflectUtil.getField(be, "progress"));
        Object maxProg = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getMaxProgress"), ReflectUtil.getField(be, "maxProgress"));
        if (prog instanceof Number n) machine.addProperty("progress", n.intValue());
        if (maxProg instanceof Number n) machine.addProperty("max_progress", n.intValue());
        Object energyStorage = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getEnergyStorage"),
                ReflectUtil.getField(be, "energyStorage"));
        JsonObject energy = IntegrationHelper.serializeEnergyStorage(energyStorage, "FE");
        if (energy != null) machine.add("energy", energy);
        Object fluidTank = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFluidTank"),
                ReflectUtil.invoke(be, "getCoolantTank"),
                ReflectUtil.invoke(be, "getFluidHandler"));
        if (fluidTank != null) {
            JsonArray tanks = IntegrationHelper.readFluidHandler(fluidTank);
            if (tanks.size() > 0) machine.add("fluid_tanks", tanks);
        }
        if (machine.size() > 0) out.add("machine", machine);

        // 4. Pattern Provider / Push Diagnostics if applicable
        Object logic = ReflectUtil.invoke(be, "getLogic");
        if (logic != null && logic.getClass().getName().contains("PatternProviderLogic")) {
            out.add("pattern_provider", IntegrationHelper.inspectPatternProviderLogic(logic));
        }
        Object pushDiag = ReflectUtil.invoke(be, "neoecoae$getPushDiagnostics");
        if (pushDiag == null && logic != null) pushDiag = ReflectUtil.invoke(logic, "neoecoae$getPushDiagnostics");
        if (pushDiag != null) {
            JsonObject pd = new JsonObject();
            Object loc = ReflectUtil.invoke(pushDiag, "location");
            if (loc != null) pd.addProperty("location", loc.toString());
            Object buf = ReflectUtil.invoke(pushDiag, "bufferedStacks");
            if (buf instanceof Number n) pd.addProperty("buffered_stacks", n.intValue());
            Object reasons = ReflectUtil.invoke(pushDiag, "reasons");
            if (reasons instanceof Iterable<?> rIt) {
                JsonArray arr = new JsonArray();
                for (Object r : rIt) arr.add(r.toString());
                pd.add("reasons", arr);
            }
            out.add("push_diagnostics", pd);
        }

        return out;
    }

    private JsonObject networkOverview(GameBridge bridge, Integer x, Integer y, Integer z, int limit) {
        Object grid = IntegrationHelper.locateAe2Grid(bridge, x, y, z, 16);
        JsonObject out = new JsonObject();
        out.addProperty("grid_found", grid != null);
        out.addProperty("eco_planner_service_available", ReflectUtil.findClass(NEOECO_PLANNING_SERVICE) != null);

        if (grid != null) {
            // Network-level NeoECO crafting settings
            Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
            Class<?> settingsCls = ReflectUtil.findClass(NEOECO_NET_SETTINGS);
            if (crafting != null && settingsCls != null && settingsCls.isInstance(crafting)) {
                JsonObject settings = new JsonObject();
                settings.addProperty("cycle_planning_enabled",
                        ReflectUtil.asBoolean(ReflectUtil.invoke(crafting, "neoecoae$isCyclePlanningEnabled"), false));
                settings.addProperty("ignore_pattern_substitutions_lite_mode",
                        ReflectUtil.asBoolean(ReflectUtil.invoke(crafting, "neoecoae$isIgnoringPatternSubstitutions"), true));
                Object fuzzyIds = ReflectUtil.invoke(crafting, "neoecoae$getFuzzyPlanningItemIds");
                if (fuzzyIds instanceof Collection<?> col) {
                    settings.addProperty("fuzzy_planning_item_count", col.size());
                }
                out.add("network_planning_settings", settings);
            }

            // Scan NeoECO nodes
            JsonArray nodeList = new JsonArray();
            int totalMatched = 0;
            int computationCount = 0;
            int craftingCount = 0;
            int storageCount = 0;
            int workstationCount = 0;

            Object nodes = ReflectUtil.invoke(grid, "getNodes");
            if (nodes instanceof Iterable<?> it) {
                for (Object node : it) {
                    Object owner = ReflectUtil.invoke(node, "getOwner");
                    if (owner == null) continue;
                    String cls = owner.getClass().getName();
                    if (!cls.contains("neoecoae") && !cls.contains("neoeco")) continue;
                    totalMatched++;
                    String lower = cls.toLowerCase();
                    if (lower.contains(".computation.")) computationCount++;
                    else if (lower.contains(".crafting.")) craftingCount++;
                    else if (lower.contains(".storage.")) storageCount++;
                    else if (lower.contains("workingstation")) workstationCount++;

                    if (nodeList.size() < limit) {
                        JsonObject o = new JsonObject();
                        o.addProperty("type", owner.getClass().getSimpleName());
                        o.addProperty("active", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isActive"), false));
                        o.addProperty("online", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isOnline"), false));
                        Object formed = ReflectUtil.invoke(owner, "isFormed");
                        if (formed instanceof Boolean b) o.addProperty("formed", b);
                        Object bp = ReflectUtil.invoke(owner, "getBlockPos");
                        if (bp != null) {
                            o.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getX"), 0));
                            o.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getY"), 0));
                            o.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getZ"), 0));
                        }
                        nodeList.add(o);
                    }
                }
            }
            out.addProperty("total_neoeco_nodes", totalMatched);
            out.addProperty("computation_nodes", computationCount);
            out.addProperty("crafting_nodes", craftingCount);
            out.addProperty("storage_nodes", storageCount);
            out.addProperty("workstation_nodes", workstationCount);
            out.add("nodes", nodeList);
        }

        return out;
    }
}
