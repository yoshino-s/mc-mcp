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
 * Conditional integration for OmniSequence: Transfinite (万象构序, 'molecularmanipulator').
 * Inspects OmniComputationCoreBlockEntity (structure formation, virtual CPUs, material calculation
 * throughput, dispatch budget, quantum wireless links), AssemblerMatrixMolecularCoreBlockEntity,
 * FoldingAssemblerBlockEntity, CosmicSingularityBlockEntity, StarComputation nodes, and network overview.
 */
public final class OmniSequenceIntegration implements ModIntegration {

    private static final String OMNI_CORE_BE = "com.atir.molecularmanipulator.blockentity.OmniComputationCoreBlockEntity";

    @Override
    public String id() {
        return "omnisequence";
    }

    @Override
    public String displayName() {
        return "OmniSequence: Transfinite (万象构序)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("molecularmanipulator");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("molecularmanipulator") || ReflectUtil.findClass(OMNI_CORE_BE) != null;
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        registry.register(new McpTool(
                "omni_inspect",
                "Inspect an OmniSequence: Transfinite (万象构序 / molecularmanipulator) block entity: OmniComputationCore (multiblock formation, virtual CPUs, material calculations, dispatch latency, quantum frequency), Folding Assembler, Molecular Core, Cosmic Singularity, or Star Computation node.",
                "omnisequence",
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
        names.add("omni_inspect");

        registry.register(new McpTool(
                "omni_network_overview",
                "Overview of OmniSequence (万象构序) infrastructure on an ME Grid: active OmniComputationCore planning controller, virtual CPU counts, calculation throughput, and all OmniSequence grid nodes.",
                "omnisequence",
                JsonHelper.objectSchema()
                        .intProp("limit", "Max OmniSequence nodes to list (default 100, max 300)")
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
        names.add("omni_network_overview");

        return names;
    }

    private JsonObject inspect(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No OmniSequence (molecularmanipulator) BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        if (!cls.contains("molecularmanipulator")) {
            throw new IllegalArgumentException("Target BlockEntity is not an OmniSequence block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);

        // 1. AE2 Node
        JsonObject nodeInfo = IntegrationHelper.extractAe2NodeInfo(be);
        if (nodeInfo != null) out.add("ae2_node", nodeInfo);

        // 2. OmniComputationCoreBlockEntity deep telemetry
        Class<?> coreCls = ReflectUtil.findClass(OMNI_CORE_BE);
        if (coreCls != null && coreCls.isInstance(be)) {
            out.add("omni_computation_core", serializeOmniCore(be));
        }

        // 3. Generic OmniSequence block telemetry (FoldingAssembler, MolecularCore, Singularity, etc.)
        JsonObject stats = new JsonObject();
        Object formed = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isFormed"),
                ReflectUtil.invoke(be, "isStructureFormed"),
                ReflectUtil.getField(be, "structureFormed"));
        if (formed instanceof Boolean b) stats.addProperty("structure_formed", b);
        Object freq = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFrequency"),
                ReflectUtil.getField(be, "quantumConnectionFrequency"),
                ReflectUtil.getField(be, "frequency"));
        if (freq != null) stats.addProperty("frequency", freq.toString());
        Object active = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "isActive"), ReflectUtil.invoke(be, "isWorking"));
        if (active instanceof Boolean b) stats.addProperty("active", b);
        Object prog = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getProgress"), ReflectUtil.getField(be, "progress"));
        Object maxProg = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getMaxProgress"), ReflectUtil.getField(be, "maxProgress"));
        if (prog instanceof Number n) stats.addProperty("progress", n.intValue());
        if (maxProg instanceof Number n) stats.addProperty("max_progress", n.intValue());
        if (stats.size() > 0) out.add("stats", stats);

        return out;
    }

    private JsonObject serializeOmniCore(Object core) {
        JsonObject o = new JsonObject();
        Object formed = ReflectUtil.getField(core, "structureFormed");
        if (formed instanceof Boolean b) o.addProperty("structure_formed", b);
        Object singleBlock = ReflectUtil.getField(core, "singleBlock");
        if (singleBlock instanceof Boolean b) o.addProperty("single_block", b);
        Object knownLayout = ReflectUtil.getField(core, "knownLayout");
        if (knownLayout != null) o.addProperty("known_layout", knownLayout.toString());

        Object building = ReflectUtil.getField(core, "building");
        if (building instanceof Boolean b) {
            o.addProperty("building", b);
            if (b) {
                o.addProperty("build_cursor", ReflectUtil.asInt(ReflectUtil.getField(core, "buildCursor"), 0));
                o.addProperty("build_total", ReflectUtil.asInt(ReflectUtil.getField(core, "buildTotal"), 0));
            }
        }
        Object dismantling = ReflectUtil.getField(core, "dismantling");
        if (dismantling instanceof Boolean b) o.addProperty("dismantling", b);

        // Material calculation stats
        Object activeCalcs = ReflectUtil.getField(core, "activeMaterialCalculations");
        Object completedCalcs = ReflectUtil.getField(core, "completedMaterialCalculations");
        Object lastNanos = ReflectUtil.getField(core, "lastMaterialCalculationNanos");
        if (activeCalcs != null) o.addProperty("active_calculations", ReflectUtil.asInt(ReflectUtil.invoke(activeCalcs, "get"), 0));
        if (completedCalcs != null) o.addProperty("completed_calculations", ReflectUtil.asLong(ReflectUtil.invoke(completedCalcs, "get"), 0));
        if (lastNanos != null) {
            long ns = ReflectUtil.asLong(ReflectUtil.invoke(lastNanos, "get"), 0L);
            o.addProperty("last_calculation_ms", Math.round(ns / 10000.0) / 100.0);
        }

        // Virtual CPUs
        Object vCpus = ReflectUtil.getField(core, "virtualCpus");
        if (vCpus instanceof Collection<?> col) {
            o.addProperty("virtual_cpu_count", col.size());
            int busy = 0;
            for (Object cpu : col) {
                if (ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false)) busy++;
            }
            o.addProperty("busy_virtual_cpus", busy);
        }
        Object suspended = ReflectUtil.getField(core, "suspendedCpuStates");
        if (suspended instanceof Collection<?> col) o.addProperty("suspended_cpu_states", col.size());

        // Quantum link
        Object qFreq = ReflectUtil.getField(core, "quantumConnectionFrequency");
        if (qFreq instanceof Number n && n.longValue() != 0) o.addProperty("quantum_frequency", n.longValue());
        o.addProperty("quantum_linked", ReflectUtil.getField(core, "quantumConnection") != null);

        Object bp = ReflectUtil.invoke(core, "getBlockPos");
        if (bp != null) {
            JsonObject p = new JsonObject();
            p.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getX"), 0));
            p.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getY"), 0));
            p.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getZ"), 0));
            o.add("pos", p);
        }
        return o;
    }

    private JsonObject networkOverview(GameBridge bridge, Integer x, Integer y, Integer z, int limit) {
        Object grid = IntegrationHelper.locateAe2Grid(bridge, x, y, z, 16);
        if (grid == null) {
            throw new IllegalStateException("No AE2 ME Grid found near player or at specified coordinates.");
        }

        JsonObject out = new JsonObject();
        Object activeController = ReflectUtil.invokeStatic(OMNI_CORE_BE, "findPlanningController", grid);
        out.addProperty("planning_controller_online", activeController != null);
        if (activeController != null) {
            out.add("active_planning_controller", serializeOmniCore(activeController));
        }

        JsonArray nodeList = new JsonArray();
        int totalMatched = 0;
        Object nodes = ReflectUtil.invoke(grid, "getNodes");
        if (nodes instanceof Iterable<?> it) {
            for (Object node : it) {
                Object owner = ReflectUtil.invoke(node, "getOwner");
                if (owner == null) continue;
                if (!owner.getClass().getName().contains("molecularmanipulator")) continue;
                totalMatched++;
                if (nodeList.size() < limit) {
                    JsonObject o = new JsonObject();
                    o.addProperty("type", owner.getClass().getSimpleName());
                    o.addProperty("active", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isActive"), false));
                    o.addProperty("online", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isOnline"), false));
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
        out.addProperty("total_omni_nodes", totalMatched);
        out.add("nodes", nodeList);
        return out;
    }
}
