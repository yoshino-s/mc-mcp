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
 * Conditional integration for AE2 Lightning Tech Reborn (闪电科技, 'ae2lt')
 * and Thunderbolt Core Reborn ('thunderbolt').
 * Inspects Overloaded Pattern Providers, Matrix Controllers, Tianshu Supercomputers,
 * Lightning Assembly/Simulation Chambers, Tesla Coils, Overloaded Controllers & Wireless Links,
 * and Thunderbolt crafting planner policies.
 */
public final class Ae2LightningTechIntegration implements ModIntegration {

    private static final String TB_ENGINES = "com.moakiee.thunderbolt.api.crafting.CraftingPlanningEngines";
    private static final String TB_PLANNING_SERVICE = "com.moakiee.thunderbolt.api.crafting.ICraftingPlanningService";

    @Override
    public String id() {
        return "ae2lt";
    }

    @Override
    public String displayName() {
        return "AE2 Lightning Tech / Thunderbolt (闪电科技)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("ae2lt", "thunderbolt");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("ae2lt") || bridge.isModLoaded("thunderbolt");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        registry.register(new McpTool(
                "ae2lt_inspect",
                "Inspect an AE2 Lightning Tech (闪电科技 / ae2lt) or Thunderbolt block entity: Overloaded Pattern Provider, Tianshu Supercomputer Controller/Port, Matrix Controller, Lightning Assembly/Simulation Chamber, Overload Processing/Mining Factory, Tesla Coil, or Wireless Overloaded Controller.",
                "ae2lt",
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
        names.add("ae2lt_inspect");

        registry.register(new McpTool(
                "ae2lt_network_overview",
                "Overview of AE2 Lightning Tech (闪电科技) & Thunderbolt infrastructure on an ME Grid: registered Thunderbolt planning engines, grid-resolved planner chain, online Tianshu Supercomputers, Matrix Controllers, Overloaded Pattern Providers, and Lightning machines.",
                "ae2lt",
                JsonHelper.objectSchema()
                        .intProp("limit", "Max AE2LT nodes to list (default 100, max 300)")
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
        names.add("ae2lt_network_overview");

        return names;
    }

    private JsonObject inspect(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No AE2 Lightning Tech / Thunderbolt BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        if (!cls.contains("ae2lt") && !cls.contains("thunderbolt")) {
            throw new IllegalArgumentException("Target BlockEntity is not an AE2LT / Thunderbolt block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);

        // 1. AE2 Node
        JsonObject nodeInfo = IntegrationHelper.extractAe2NodeInfo(be);
        if (nodeInfo != null) out.add("ae2_node", nodeInfo);

        // 2. Pattern Provider logic (OverloadedPatternProviderBlockEntity / ExtendedOverloadedPatternProviderBlockEntity)
        Object logic = ReflectUtil.invoke(be, "getLogic");
        if (logic != null && logic.getClass().getName().contains("PatternProviderLogic")) {
            out.add("pattern_provider", IntegrationHelper.inspectPatternProviderLogic(logic));
        }

        // 3. Multiblock / Tianshu Supercomputer / Matrix Controller
        JsonObject multi = new JsonObject();
        Object formed = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isFormed"),
                ReflectUtil.invoke(be, "isStructureFormed"),
                ReflectUtil.getField(be, "formed"),
                ReflectUtil.getField(be, "structureFormed"));
        if (formed instanceof Boolean b) multi.addProperty("formed", b);
        Object selectedAlgo = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getSelectedAlgorithm"),
                ReflectUtil.invoke(be, "getPlanningAlgorithm"),
                ReflectUtil.getField(be, "selectedAlgorithm"));
        if (selectedAlgo != null) multi.addProperty("selected_algorithm", selectedAlgo.toString());
        Object activeTasks = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getActiveTaskCount"),
                ReflectUtil.invoke(be, "getRunningTasks"));
        if (activeTasks instanceof Number n) multi.addProperty("active_tasks", n.intValue());
        Object parallelism = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getParallelism"),
                ReflectUtil.invoke(be, "getMaxParallel"),
                ReflectUtil.invoke(be, "getCoProcessors"));
        if (parallelism instanceof Number n) multi.addProperty("parallelism", n.longValue());
        Object storageBytes = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getAvailableStorage"),
                ReflectUtil.invoke(be, "getTotalStorageBytes"));
        if (storageBytes instanceof Number n) multi.addProperty("storage_bytes", n.longValue());
        if (multi.size() > 0) out.add("supercomputer_or_matrix", multi);

        // 4. Lightning / Energy / Progress telemetry
        JsonObject machine = new JsonObject();
        Object prog = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getProgress"), ReflectUtil.getField(be, "progress"));
        Object maxProg = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getMaxProgress"), ReflectUtil.getField(be, "maxProgress"));
        if (prog instanceof Number n) machine.addProperty("progress", n.intValue());
        if (maxProg instanceof Number n) machine.addProperty("max_progress", n.intValue());
        Object working = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "isWorking"), ReflectUtil.invoke(be, "isActive"));
        if (working instanceof Boolean b) machine.addProperty("working", b);
        Object charge = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getLightningCharge"),
                ReflectUtil.invoke(be, "getCharge"),
                ReflectUtil.invoke(be, "getAECurrentPower"),
                ReflectUtil.getField(be, "charge"));
        if (charge instanceof Number n) machine.addProperty("charge_or_ae", n.doubleValue());
        Object maxCharge = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMaxLightningCharge"),
                ReflectUtil.invoke(be, "getMaxCharge"),
                ReflectUtil.invoke(be, "getAEMaxPower"));
        if (maxCharge instanceof Number n) machine.addProperty("max_charge_or_ae", n.doubleValue());
        Object energyStorage = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getEnergyStorage"),
                ReflectUtil.getField(be, "energyStorage"));
        JsonObject energy = IntegrationHelper.serializeEnergyStorage(energyStorage, "FE");
        if (energy != null) machine.add("energy", energy);
        if (machine.size() > 0) out.add("machine", machine);

        // 5. Wireless frequency if WirelessOverloadedController / WirelessReceiver
        Object freq = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFrequency"),
                ReflectUtil.getField(be, "frequency"));
        if (freq != null) out.addProperty("wireless_frequency", freq.toString());

        return out;
    }

    private JsonObject networkOverview(GameBridge bridge, Integer x, Integer y, Integer z, int limit) {
        Object grid = IntegrationHelper.locateAe2Grid(bridge, x, y, z, 16);
        JsonObject out = new JsonObject();
        out.addProperty("grid_found", grid != null);

        // 1. Thunderbolt planning engines & grid policy
        JsonObject planners = new JsonObject();
        if (ReflectUtil.findClass(TB_ENGINES) != null) {
            JsonArray engines = new JsonArray();
            Object ordered = ReflectUtil.invokeStatic(TB_ENGINES, "ordered");
            if (ordered instanceof Iterable<?> it) {
                for (Object desc : it) {
                    JsonObject e = new JsonObject();
                    Object id = ReflectUtil.invoke(desc, "id");
                    e.addProperty("id", id != null ? id.toString() : "unknown");
                    e.addProperty("priority", ReflectUtil.asInt(ReflectUtil.invoke(desc, "algorithmPriority"), 0));
                    e.addProperty("public", ReflectUtil.asBoolean(ReflectUtil.invoke(desc, "publicAlgorithm"), false));
                    engines.add(e);
                }
            }
            planners.add("registered_engines", engines);

            if (grid != null) {
                Class<?> svcCls = ReflectUtil.findClass(TB_PLANNING_SERVICE);
                Object svc = svcCls != null ? ReflectUtil.invoke(grid, "getService", svcCls) : null;
                if (svc != null) {
                    Object choices = ReflectUtil.invoke(svc, "resolve");
                    JsonArray chain = new JsonArray();
                    if (choices instanceof Iterable<?> it) {
                        for (Object ch : it) {
                            Object ser = ReflectUtil.invoke(ch, "serializedName");
                            chain.add(ser != null ? ser.toString() : ch.toString());
                        }
                    }
                    planners.add("grid_resolved_chain", chain);
                }
            }
        }
        out.add("thunderbolt_planners", planners);

        // 2. Scan ME grid nodes belonging to ae2lt / thunderbolt
        JsonArray nodeList = new JsonArray();
        int totalMatched = 0;
        int tianshuCount = 0;
        int matrixCount = 0;
        int providerCount = 0;
        if (grid != null) {
            Object nodes = ReflectUtil.invoke(grid, "getNodes");
            if (nodes instanceof Iterable<?> it) {
                for (Object node : it) {
                    Object owner = ReflectUtil.invoke(node, "getOwner");
                    if (owner == null) continue;
                    String cls = owner.getClass().getName();
                    if (!cls.contains("ae2lt") && !cls.contains("thunderbolt")) continue;
                    totalMatched++;
                    String simple = owner.getClass().getSimpleName();
                    if (simple.contains("Tianshu")) tianshuCount++;
                    if (simple.contains("Matrix")) matrixCount++;
                    if (simple.contains("PatternProvider")) providerCount++;

                    if (nodeList.size() < limit) {
                        JsonObject o = new JsonObject();
                        o.addProperty("type", simple);
                        o.addProperty("active", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isActive"), false));
                        o.addProperty("online", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isOnline"), false));
                        Object bp = ReflectUtil.invoke(owner, "getBlockPos");
                        if (bp != null) {
                            o.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getX"), 0));
                            o.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getY"), 0));
                            o.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getZ"), 0));
                        }
                        Object logic = ReflectUtil.invoke(owner, "getLogic");
                        if (logic != null && logic.getClass().getName().contains("PatternProviderLogic")) {
                            o.add("pattern_provider", IntegrationHelper.inspectPatternProviderLogic(logic));
                        }
                        nodeList.add(o);
                    }
                }
            }
        }

        out.addProperty("total_ae2lt_nodes", totalMatched);
        out.addProperty("tianshu_nodes", tianshuCount);
        out.addProperty("matrix_nodes", matrixCount);
        out.addProperty("overloaded_pattern_providers", providerCount);
        out.add("nodes", nodeList);
        return out;
    }
}
