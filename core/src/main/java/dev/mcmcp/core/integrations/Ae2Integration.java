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

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Conditional Applied Energistics 2 (AE2) integration.
 * Automatically enabled only when 'ae2' is loaded.
 * Supports ME network summary, storage inspection, craftables, Crafting CPUs,
 * multi-planner crafting simulation & execution (AE2 Vanilla / Thunderbolt-AE2LT / OmniSequence / NeoECO),
 * deep crafting stall root-cause analysis, and pattern/provider health & dependency analysis.
 */
public final class Ae2Integration implements ModIntegration {

    private static final String I_IN_WORLD_GRID_NODE_HOST = "appeng.api.networking.IInWorldGridNodeHost";
    private static final String I_GRID_HOST = "appeng.api.networking.IGridHost";
    private static final String I_GRID_NODE = "appeng.api.networking.IGridNode";
    private static final String I_ACTION_HOST = "appeng.api.networking.security.IActionHost";
    private static final String I_ACTION_SOURCE = "appeng.api.networking.security.IActionSource";
    private static final String CALC_STRATEGY = "appeng.api.networking.crafting.CalculationStrategy";
    private static final String SIM_REQUESTER = "appeng.api.networking.crafting.ICraftingSimulationRequester";
    private static final String AE_KEY_FILTER = "appeng.api.storage.AEKeyFilter";
    private static final String AE_ITEM_KEY = "appeng.api.stacks.AEItemKey";
    private static final String GENERIC_STACK = "appeng.api.stacks.GenericStack";
    private static final String CRAFTING_CALCULATION = "appeng.crafting.CraftingCalculation";
    private static final String CRAFT_CONFIRM_MENU = "appeng.menu.me.crafting.CraftConfirmMenu";
    private static final String ME_STORAGE_MENU = "appeng.menu.me.common.MEStorageMenu";

    // Optional multi-planner addon classes (100% reflection, zero hard deps)
    private static final String TB_ENGINES = "com.moakiee.thunderbolt.api.crafting.CraftingPlanningEngines";
    private static final String TB_PLANNING_SERVICE = "com.moakiee.thunderbolt.api.crafting.ICraftingPlanningService";
    private static final String TB_PLANNING_CHOICE = "com.moakiee.thunderbolt.api.crafting.PlanningChoice";
    private static final String TB_PLANNING_CONTROL = "com.moakiee.thunderbolt.ae2.crafting.CraftingPlanningControl";
    private static final String NEOECO_PLANNING_SERVICE = "cn.dancingsnow.neoecoae.grid.crafting.planner.ECOPlanningService";
    private static final String NEOECO_PLANNER_OPTIONS = "cn.dancingsnow.neoecoae.api.me.planning.ECOPlannerOptions";
    private static final String NEOECO_RESULT_REGISTRY = "cn.dancingsnow.neoecoae.api.me.planning.ECOPlanningResultRegistry";
    private static final String NEOECO_NET_SETTINGS = "cn.dancingsnow.neoecoae.api.me.network.ECOCraftingNetworkSettings";
    private static final String OMNI_CORE_BE = "com.atir.molecularmanipulator.blockentity.OmniComputationCoreBlockEntity";

    private static final int MAX_CACHED_PLANS = 32;
    private static final long PLAN_TTL_MS = 10L * 60L * 1000L;

    private static final ExecutorService DIRECT_PLAN_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "mcmcp-ae2-planner");
        t.setDaemon(true);
        return t;
    });

    private final AtomicLong planSeq = new AtomicLong(1);
    private final Map<String, CachedPlan> planCache = new ConcurrentHashMap<>();

    private record GridRef(Object grid, Object gridNode, String source, int[] anchor) {}
    private record CachedPlan(String id, Object plan, Object grid, String plannerUsed, String target, long amount, long createdAtMs) {}
    private record PlanLaunch(Future<?> future, Object grid, Object gridNode, Object targetKey, String plannerUsed, String plannerNote) {}

    @Override
    public String id() {
        return "ae2";
    }

    @Override
    public String displayName() {
        return "Applied Energistics 2 (AE2)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("ae2");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("ae2")
                && (ReflectUtil.findClass(I_IN_WORLD_GRID_NODE_HOST) != null
                || ReflectUtil.findClass(I_GRID_HOST) != null
                || ReflectUtil.findClass(I_GRID_NODE) != null);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        // 1. ae2_get_network_summary
        registry.register(new McpTool(
                "ae2_get_network_summary",
                "Inspect an Applied Energistics 2 (AE2) ME Network near the player, at coordinates, or from an open AE2 menu: energy stored/usage, channel count, node count, Crafting CPUs, storage summary, craftable count, and detected AE2 planner addons.",
                "ae2",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional X coordinate of an AE2 block/cable/terminal")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .intProp("scan_radius", "Radius around player to auto-find an ME network node (default 16, max 32)")
                        .build(),
                args -> {
                    int radius = Math.min(32, Math.max(4, JsonHelper.getInt(args, "scan_radius", 16)));
                    return McpToolResult.json(runBestThread(bridge, () -> networkSummary(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            radius)));
                }
        ));
        names.add("ae2_get_network_summary");

        // 2. ae2_list_storage
        registry.register(new McpTool(
                "ae2_list_storage",
                "Search and list items/fluids/chemicals stored in an AE2 ME Network (works on local server via IGrid and on remote clients when an AE2 ME Terminal is open).",
                "ae2",
                JsonHelper.objectSchema()
                        .stringProp("search", "Optional substring filter on item/fluid ID or display name")
                        .boolProp("craftable_only", "Only show entries that have auto-crafting patterns (default false)")
                        .intProp("limit", "Max entries to return (default 100, max 500)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String search = JsonHelper.getString(args, "search", null);
                    boolean craftableOnly = JsonHelper.getBoolean(args, "craftable_only", false);
                    int limit = Math.min(500, Math.max(1, JsonHelper.getInt(args, "limit", 100)));
                    return McpToolResult.json(runBestThread(bridge, () -> listStorage(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            search, craftableOnly, limit)));
                }
        ));
        names.add("ae2_list_storage");

        // 3. ae2_list_craftables
        registry.register(new McpTool(
                "ae2_list_craftables",
                "List auto-craftable outputs and optionally their encoded pattern inputs/outputs in an AE2 ME Network.",
                "ae2",
                JsonHelper.objectSchema()
                        .stringProp("search", "Optional substring filter on output ID or display name")
                        .boolProp("include_patterns", "Include detailed inputs/outputs for each crafting pattern (default false)")
                        .intProp("limit", "Max craftables to return (default 100, max 300)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String search = JsonHelper.getString(args, "search", null);
                    boolean includePatterns = JsonHelper.getBoolean(args, "include_patterns", false);
                    int limit = Math.min(300, Math.max(1, JsonHelper.getInt(args, "limit", 100)));
                    return McpToolResult.json(runBestThread(bridge, () -> listCraftables(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            search, includePatterns, limit)));
                }
        ));
        names.add("ae2_list_craftables");

        // 4. ae2_get_crafting_cpus
        registry.register(new McpTool(
                "ae2_get_crafting_cpus",
                "Inspect all AE2 Crafting CPUs in the ME network: name, storage bytes, co-processors, busy state, current job output, remaining amount, suspended flag, elapsed time, waiting items count, and selection mode.",
                "ae2",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> McpToolResult.json(runBestThread(bridge, () -> getCraftingCpus(bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"))))
        ));
        names.add("ae2_get_crafting_cpus");

        // 5. ae2_list_planners
        registry.register(new McpTool(
                "ae2_list_planners",
                "List all available AE2 crafting planners on this instance and ME grid: Vanilla AE2, Thunderbolt / AE2 Lightning Tech (闪电科技), OmniSequence (万象构序), and NeoECO (neoecoae), including the active grid policy chain and planner capabilities.",
                "ae2",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> McpToolResult.json(runBestThread(bridge, () -> listPlanners(bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"))))
        ));
        names.add("ae2_list_planners");

        // 6. ae2_plan_crafting
        registry.register(new McpTool(
                "ae2_plan_crafting",
                "Simulate an AE2 crafting plan with selectable planner backend (auto, ae2/vanilla, ae2lt/thunderbolt/thunderbolt:v2/thunderbolt:cp_sat, omnisequence, neoeco) and cache the plan_id for direct execution via ae2_submit_crafting. Also reads an open CraftConfirmMenu when from_open_screen=true.",
                "ae2",
                JsonHelper.objectSchema()
                        .stringProp("target", "Target item/fluid ID or display name substring (e.g. 'ae2:cell_component_64k')")
                        .intProp("amount", "Quantity to craft (default 1)")
                        .stringProp("planner", "Planner backend: 'auto' (grid default), 'ae2'/'vanilla', 'ae2lt'/'thunderbolt'/'thunderbolt:v2'/'thunderbolt:cp_sat' (or any engine ResourceLocation), 'omnisequence', or 'neoeco'/'eco'")
                        .stringProp("strategy", "CalculationStrategy: 'REPORT_MISSING_ITEMS' (default) or 'CRAFT_LESS'")
                        .boolProp("cycle_planning", "NeoECO option: enable cyclic recipe planning (default follows grid setting or false)")
                        .boolProp("ignore_substitutions", "NeoECO option: enable GTNH-style lite crafting / ignore substitutions (default follows grid setting or true)")
                        .boolProp("from_open_screen", "If true, read the CraftingPlanSummary from the currently open AE2 CraftConfirmMenu instead of calculating on server")
                        .intProp("timeout_ms", "Max wait time in ms for crafting calculation (default 15000, max 60000)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String target = JsonHelper.getString(args, "target", null);
                    long amount = Math.max(1L, JsonHelper.getLong(args, "amount", 1L));
                    String planner = JsonHelper.getString(args, "planner", "auto");
                    String strategy = JsonHelper.getString(args, "strategy", "REPORT_MISSING_ITEMS");
                    Boolean cyclePlanning = args.has("cycle_planning") && !args.get("cycle_planning").isJsonNull()
                            ? args.get("cycle_planning").getAsBoolean() : null;
                    Boolean ignoreSubstitutions = args.has("ignore_substitutions") && !args.get("ignore_substitutions").isJsonNull()
                            ? args.get("ignore_substitutions").getAsBoolean() : null;
                    boolean fromOpenScreen = JsonHelper.getBoolean(args, "from_open_screen", false);
                    int timeoutMs = Math.min(60000, Math.max(500, JsonHelper.getInt(args, "timeout_ms", 15000)));
                    return McpToolResult.json(planCrafting(bridge, target, amount, planner, strategy,
                            cyclePlanning, ignoreSubstitutions, fromOpenScreen,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            timeoutMs));
                }
        ));
        names.add("ae2_plan_crafting");

        // 7. ae2_submit_crafting
        registry.register(new McpTool(
                "ae2_submit_crafting",
                "Execute, submit, or cancel an AE2 crafting job: submit a new job (with selectable planner backend), execute a previously simulated cached plan_id directly ('execute_plan'), start an open CraftConfirmMenu ('start_open_plan'), or cancel busy CPUs ('cancel_cpu' / 'cancel_all').",
                "ae2",
                JsonHelper.objectSchema()
                        .enumProp("action", "Operation to perform (default 'submit')",
                                List.of("submit", "execute_plan", "start_open_plan", "cancel_cpu", "cancel_all"), false)
                        .stringProp("plan_id", "Cached plan_id returned by ae2_plan_crafting (for action='execute_plan')")
                        .stringProp("target", "Target item/fluid ID (required for action='submit')")
                        .intProp("amount", "Quantity to craft (default 1)")
                        .stringProp("planner", "Planner backend for action='submit': 'auto', 'ae2'/'vanilla', 'ae2lt'/'thunderbolt'/'thunderbolt:v2'/'thunderbolt:cp_sat', 'omnisequence', 'neoeco'")
                        .stringProp("strategy", "CalculationStrategy for action='submit': 'REPORT_MISSING_ITEMS' (default) or 'CRAFT_LESS'")
                        .boolProp("cycle_planning", "NeoECO option for action='submit': enable cycle planning")
                        .boolProp("ignore_substitutions", "NeoECO option for action='submit': enable lite crafting / ignore substitutions")
                        .stringProp("cpu_name", "Optional Crafting CPU name to target or cancel")
                        .intProp("cpu_index", "Optional 0-based Crafting CPU index from ae2_get_crafting_cpus")
                        .boolProp("allow_missing", "Whether to allow submitting if plan is marked simulation/missing (default false)")
                        .intProp("timeout_ms", "Calculation timeout in ms for action='submit' (default 15000, max 60000)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String action = JsonHelper.getString(args, "action", "submit");
                    String planId = JsonHelper.getString(args, "plan_id", null);
                    String target = JsonHelper.getString(args, "target", null);
                    long amount = Math.max(1L, JsonHelper.getLong(args, "amount", 1L));
                    String planner = JsonHelper.getString(args, "planner", "auto");
                    String strategy = JsonHelper.getString(args, "strategy", "REPORT_MISSING_ITEMS");
                    Boolean cyclePlanning = args.has("cycle_planning") && !args.get("cycle_planning").isJsonNull()
                            ? args.get("cycle_planning").getAsBoolean() : null;
                    Boolean ignoreSubstitutions = args.has("ignore_substitutions") && !args.get("ignore_substitutions").isJsonNull()
                            ? args.get("ignore_substitutions").getAsBoolean() : null;
                    String cpuName = JsonHelper.getString(args, "cpu_name", null);
                    Integer cpuIndex = JsonHelper.getNullableInt(args, "cpu_index");
                    boolean allowMissing = JsonHelper.getBoolean(args, "allow_missing", false);
                    int timeoutMs = Math.min(60000, Math.max(500, JsonHelper.getInt(args, "timeout_ms", 15000)));
                    return McpToolResult.json(submitOrCancelCrafting(bridge, action, planId, target, amount,
                            planner, strategy, cyclePlanning, ignoreSubstitutions,
                            cpuName, cpuIndex, allowMissing, timeoutMs,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z")));
                }
        ));
        names.add("ae2_submit_crafting");

        // 8. ae2_analyze_stall (卡壳分析)
        registry.register(new McpTool(
                "ae2_analyze_stall",
                "Deep root-cause stall analyzer (卡壳分析) for stuck or slow AE2 crafting jobs: inspects busy Crafting CPUs, waiting items, pending pattern tasks, Pattern Provider sendList/returnInv/blocking/locks/channels, NeoECO push diagnostics, and adjacent target machines, returning prioritized root causes and actionable fix recommendations.",
                "ae2",
                JsonHelper.objectSchema()
                        .stringProp("cpu_name", "Optional Crafting CPU name to analyze (omit to analyze all busy CPUs)")
                        .intProp("cpu_index", "Optional 0-based Crafting CPU index from ae2_get_crafting_cpus")
                        .boolProp("inspect_machines", "Inspect adjacent target machines beside stuck pattern providers (default true)")
                        .intProp("max_tasks_per_cpu", "Max pending tasks to inspect per CPU (default 20, max 100)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String cpuName = JsonHelper.getString(args, "cpu_name", null);
                    Integer cpuIndex = JsonHelper.getNullableInt(args, "cpu_index");
                    boolean inspectMachines = JsonHelper.getBoolean(args, "inspect_machines", true);
                    int maxTasks = Math.min(100, Math.max(1, JsonHelper.getInt(args, "max_tasks_per_cpu", 20)));
                    return McpToolResult.json(runBestThread(bridge, () -> analyzeStall(bridge,
                            cpuName, cpuIndex, inspectMachines, maxTasks,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"))));
                }
        ));
        names.add("ae2_analyze_stall");

        // 9. ae2_analyze_patterns (样板分析)
        registry.register(new McpTool(
                "ae2_analyze_patterns",
                "Analyze AE2 ME network patterns & providers (样板分析): detects duplicate/conflicting output patterns, cyclic recipe loops, offline/locked/busy providers, invalid patterns, and when 'target' is provided, traces the full recipe dependency DAG with stock levels and missing sub-patterns.",
                "ae2",
                JsonHelper.objectSchema()
                        .stringProp("target", "Optional target item/fluid ID or display name to trace full recipe dependency tree & missing sub-patterns")
                        .stringProp("search", "Optional substring filter for scanning patterns/conflicts")
                        .intProp("max_depth", "Max recursion depth for target dependency tree & cycle scan (default 12, max 32)")
                        .intProp("limit", "Max entries per diagnostic list (default 50, max 200)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    String target = JsonHelper.getString(args, "target", null);
                    String search = JsonHelper.getString(args, "search", null);
                    int maxDepth = Math.min(32, Math.max(1, JsonHelper.getInt(args, "max_depth", 12)));
                    int limit = Math.min(200, Math.max(5, JsonHelper.getInt(args, "limit", 50)));
                    return McpToolResult.json(runBestThread(bridge, () -> analyzePatterns(bridge,
                            target, search, maxDepth, limit,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"))));
                }
        ));
        names.add("ae2_analyze_patterns");

        return names;
    }

    private <T> T runBestThread(GameBridge bridge, java.util.concurrent.Callable<T> task) throws Exception {
        if (bridge.hasIntegratedOrDedicatedServer()) {
            return bridge.runOnServerThread(task);
        }
        return bridge.runOnMainThread(task);
    }

    /**
     * Locate an AE2 IGrid via:
     *  1) Explicit (x,y,z) block position
     *  2) Open AE2 Menu (server player's containerMenu or client containerMenu)
     *  3) Targeted block
     *  4) Cubic scan around player
     */
    private GridRef locateGrid(GameBridge bridge, Integer x, Integer y, Integer z, int scanRadius) {
        Object serverLevel = bridge.getServerLevelObject();

        // 1. Explicit block coordinates
        if (x != null && y != null && z != null && serverLevel != null) {
            GridRef ref = extractGridFromPos(bridge, serverLevel, x, y, z, "coordinates");
            if (ref != null) return ref;
        }

        // 2. Open menu on server player (integrated/dedicated)
        Object serverPlayer = bridge.getServerPlayerObject();
        if (serverPlayer != null) {
            Object menu = ReflectUtil.getField(serverPlayer, "containerMenu");
            GridRef ref = extractGridFromMenu(menu, "server_open_menu");
            if (ref != null) return ref;
        }

        // 3. Open client menu
        Object clientMenu = bridge.getCurrentMenuObject();
        GridRef menuRef = extractGridFromMenu(clientMenu, "client_open_menu");
        if (menuRef != null) return menuRef;

        // 4. Crosshair target block
        if (serverLevel != null) {
            int[] targetPos = bridge.getTargetedBlockCoords(8.0);
            if (targetPos != null) {
                GridRef ref = extractGridFromPos(bridge, serverLevel, targetPos[0], targetPos[1], targetPos[2], "crosshair");
                if (ref != null) return ref;
            }
        }

        // 5. Cubic scan around player on server level
        if (serverLevel != null) {
            int[] pPos = bridge.getPlayerBlockCoords();
            if (pPos != null) {
                int r = Math.min(scanRadius, 32);
                GridRef best = null;
                double bestDistSq = Double.MAX_VALUE;
                for (int dx = -r; dx <= r; dx++) {
                    for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                        for (int dz = -r; dz <= r; dz++) {
                            double d2 = dx * dx + dy * dy + dz * dz;
                            if (d2 >= bestDistSq) continue;
                            GridRef candidate = extractGridFromPos(bridge, serverLevel, pPos[0] + dx, pPos[1] + dy, pPos[2] + dz, "nearby_scan");
                            if (candidate != null) {
                                best = candidate;
                                bestDistSq = d2;
                                if (d2 <= 9) return best;
                            }
                        }
                    }
                }
                if (best != null) return best;
            }
        }
        return null;
    }

    private GridRef extractGridFromPos(GameBridge bridge, Object level, int x, int y, int z, String source) {
        Object be = IntegrationHelper.getBlockEntityAt(level, x, y, z);
        if (be == null) return null;
        Object node = extractGridNodeFromTarget(be);
        if (node == null) {
            Object metaMachine = ReflectUtil.invoke(be, "getMetaMachine");
            if (metaMachine != null) {
                node = extractGridNodeFromTarget(metaMachine);
            }
        }
        if (node == null) return null;
        Object grid = ReflectUtil.invoke(node, "getGrid");
        if (grid == null) return null;
        return new GridRef(grid, node, source, new int[]{x, y, z});
    }

    private Object extractGridNodeFromTarget(Object target) {
        if (target == null) return null;
        Class<?> inWorldHostCls = ReflectUtil.findClass(I_IN_WORLD_GRID_NODE_HOST);
        Class<?> gridHostCls = ReflectUtil.findClass(I_GRID_HOST);
        Class<?> actionHostCls = ReflectUtil.findClass(I_ACTION_HOST);
        boolean isGridCapable = (inWorldHostCls != null && inWorldHostCls.isInstance(target))
                || (gridHostCls != null && gridHostCls.isInstance(target))
                || (actionHostCls != null && actionHostCls.isInstance(target))
                || ReflectUtil.hasMethod(target, "getMainNode")
                || ReflectUtil.hasMethod(target, "getGridNode");
        if (!isGridCapable) return null;

        Object node = ReflectUtil.invoke(target, "getActionableNode");
        if (node == null) node = ReflectUtil.invoke(target, "getGridNode", (Object) null);
        if (node == null) node = ReflectUtil.invoke(target, "getGridNode");
        if (node == null) {
            Class<?> dirCls = ReflectUtil.findClass("net.minecraft.core.Direction");
            if (dirCls != null && dirCls.isEnum()) {
                for (Object dir : dirCls.getEnumConstants()) {
                    node = ReflectUtil.invoke(target, "getGridNode", dir);
                    if (node != null) break;
                }
            }
        }
        if (node == null) {
            Object mainNode = ReflectUtil.invoke(target, "getMainNode");
            if (mainNode != null) {
                node = ReflectUtil.invoke(mainNode, "getNode");
            }
        }
        return node;
    }

    private GridRef extractGridFromMenu(Object menu, String source) {
        if (menu == null) return null;
        Object host = ReflectUtil.invoke(menu, "getHost");
        if (host == null) host = ReflectUtil.getField(menu, "host");
        if (host == null) return null;

        Object node = ReflectUtil.invoke(host, "getActionableNode");
        if (node == null) node = ReflectUtil.invoke(host, "getGridNode");
        if (node == null) node = ReflectUtil.invoke(host, "getGridNode", (Object) null);
        if (node == null) return null;
        Object grid = ReflectUtil.invoke(node, "getGrid");
        if (grid == null) return null;
        return new GridRef(grid, node, source, null);
    }

    // ==================== 1. Network Summary ====================

    private JsonObject networkSummary(GameBridge bridge, Integer x, Integer y, Integer z, int scanRadius) {
        GridRef ref = locateGrid(bridge, x, y, z, scanRadius);
        if (ref == null) {
            throw new IllegalStateException("No AE2 ME Network found near player, in open menu, or at specified coordinates.");
        }
        Object grid = ref.grid();
        JsonObject out = new JsonObject();
        out.addProperty("source", ref.source());
        if (ref.anchor() != null) {
            JsonObject pos = new JsonObject();
            pos.addProperty("x", ref.anchor()[0]);
            pos.addProperty("y", ref.anchor()[1]);
            pos.addProperty("z", ref.anchor()[2]);
            out.add("anchor_pos", pos);
        }

        // Energy service
        Object energy = ReflectUtil.invoke(grid, "getEnergyService");
        if (energy != null) {
            JsonObject eo = new JsonObject();
            eo.addProperty("is_powered", ReflectUtil.asBoolean(ReflectUtil.invoke(energy, "isNetworkPowered"), false));
            eo.addProperty("stored_ae", ReflectUtil.asDouble(ReflectUtil.invoke(energy, "getStoredPower"), 0));
            eo.addProperty("max_stored_ae", ReflectUtil.asDouble(ReflectUtil.invoke(energy, "getMaxStoredPower"), 0));
            eo.addProperty("avg_power_injection", ReflectUtil.asDouble(ReflectUtil.invoke(energy, "getAvgPowerInjection"), 0));
            eo.addProperty("avg_power_usage", ReflectUtil.asDouble(ReflectUtil.invoke(energy, "getAvgPowerUsage"), 0));
            eo.addProperty("idle_power_usage", ReflectUtil.asDouble(ReflectUtil.invoke(energy, "getIdlePowerUsage"), 0));
            out.add("energy", eo);
        }

        // Pathing / channels
        Object pathing = ReflectUtil.invoke(grid, "getPathingService");
        if (pathing != null) {
            JsonObject po = new JsonObject();
            Object ctrlState = ReflectUtil.invoke(pathing, "getControllerState");
            if (ctrlState != null) po.addProperty("controller_state", ctrlState.toString());
            po.addProperty("booting", ReflectUtil.asBoolean(ReflectUtil.invoke(pathing, "isNetworkBooting"), false));
            Object chMode = ReflectUtil.invoke(pathing, "getChannelMode");
            if (chMode != null) po.addProperty("channel_mode", chMode.toString());
            out.add("pathing", po);
        }

        // Node count
        Object nodes = ReflectUtil.invoke(grid, "getNodes");
        if (nodes instanceof Collection<?> col) {
            out.addProperty("node_count", col.size());
        } else if (nodes instanceof Iterable<?> it) {
            int count = 0;
            for (Object ignored : it) count++;
            out.addProperty("node_count", count);
        }

        // Storage summary
        Object storage = ReflectUtil.invoke(grid, "getStorageService");
        if (storage != null) {
            Object counter = ReflectUtil.invoke(storage, "getCachedInventory");
            int distinctTypes = 0;
            long totalAmount = 0;
            if (counter instanceof Iterable<?> it) {
                for (Object entry : it) {
                    distinctTypes++;
                    totalAmount += ReflectUtil.asLong(ReflectUtil.invoke(entry, "getLongValue"), 0L);
                }
            }
            JsonObject so = new JsonObject();
            so.addProperty("distinct_types", distinctTypes);
            so.addProperty("total_stored_units", totalAmount);
            out.add("storage", so);
        }

        // Crafting summary
        Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
        if (crafting != null) {
            JsonObject co = new JsonObject();
            Object cpus = ReflectUtil.invoke(crafting, "getCpus");
            int totalCpus = 0, busyCpus = 0;
            long totalBytes = 0;
            if (cpus instanceof Iterable<?> it) {
                for (Object cpu : it) {
                    totalCpus++;
                    if (ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false)) busyCpus++;
                    totalBytes += ReflectUtil.asLong(ReflectUtil.invoke(cpu, "getAvailableStorage"), 0L);
                }
            }
            co.addProperty("cpu_count", totalCpus);
            co.addProperty("busy_cpus", busyCpus);
            co.addProperty("free_cpus", totalCpus - busyCpus);
            co.addProperty("total_storage_bytes", totalBytes);

            Object filterNone = ReflectUtil.getStaticField(AE_KEY_FILTER, "NONE");
            Object craftables = filterNone != null ? ReflectUtil.invoke(crafting, "getCraftables", filterNone) : null;
            if (craftables instanceof Collection<?> col) {
                co.addProperty("craftable_count", col.size());
            }
            out.add("crafting", co);
        }

        // Detected AE2 addons & planner ecosystem
        out.add("planners", buildPlannerSummary(bridge, grid));
        return out;
    }

    // ==================== 2. List Storage ====================

    private JsonObject listStorage(GameBridge bridge, Integer x, Integer y, Integer z, String search, boolean craftableOnly, int limit) {
        String searchLc = search != null && !search.isBlank() ? search.toLowerCase(Locale.ROOT) : null;
        GridRef ref = locateGrid(bridge, x, y, z, 16);

        if (ref != null) {
            Object storage = ReflectUtil.invoke(ref.grid(), "getStorageService");
            Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
            Object counter = storage != null ? ReflectUtil.invoke(storage, "getCachedInventory") : null;

            JsonArray items = new JsonArray();
            int totalMatched = 0;
            if (counter instanceof Iterable<?> entries) {
                for (Object entry : entries) {
                    Object key = ReflectUtil.invoke(entry, "getKey");
                    long amount = ReflectUtil.asLong(ReflectUtil.invoke(entry, "getLongValue"), 0L);
                    if (key == null) continue;
                    boolean craftable = crafting != null && ReflectUtil.asBoolean(ReflectUtil.invoke(crafting, "isCraftable", key), false);
                    if (craftableOnly && !craftable) continue;
                    String id = ReflectUtil.asString(ReflectUtil.invoke(key, "getId"));
                    String name = getAeKeyDisplayName(bridge, key);
                    if (searchLc != null && !matches(id, name, searchLc)) continue;
                    totalMatched++;
                    if (items.size() < limit) {
                        JsonObject o = serializeAeKey(bridge, key);
                        o.addProperty("amount", amount);
                        o.addProperty("craftable", craftable);
                        items.add(o);
                    }
                }
            }
            JsonObject out = new JsonObject();
            out.addProperty("source", "server_grid");
            out.addProperty("total_matched", totalMatched);
            out.addProperty("returned", items.size());
            out.add("entries", items);
            return out;
        }

        // Client fallback: inspect currently open MEStorageMenu
        Object menu = bridge.getCurrentMenuObject();
        Class<?> meMenuCls = ReflectUtil.findClass(ME_STORAGE_MENU);
        if (menu != null && meMenuCls != null && meMenuCls.isInstance(menu)) {
            Object repo = ReflectUtil.invoke(menu, "getClientRepo");
            Object allEntries = repo != null ? ReflectUtil.invoke(repo, "getAllEntries") : null;
            JsonArray items = new JsonArray();
            int totalMatched = 0;
            if (allEntries instanceof Iterable<?> entries) {
                for (Object e : entries) {
                    Object what = ReflectUtil.invoke(e, "getWhat");
                    long amount = ReflectUtil.asLong(ReflectUtil.invoke(e, "getStoredAmount"), 0L);
                    boolean craftable = ReflectUtil.asBoolean(ReflectUtil.invoke(e, "isCraftable"), false);
                    if (what == null) continue;
                    if (craftableOnly && !craftable) continue;
                    String id = ReflectUtil.asString(ReflectUtil.invoke(what, "getId"));
                    String name = getAeKeyDisplayName(bridge, what);
                    if (searchLc != null && !matches(id, name, searchLc)) continue;
                    totalMatched++;
                    if (items.size() < limit) {
                        JsonObject o = serializeAeKey(bridge, what);
                        o.addProperty("amount", amount);
                        o.addProperty("craftable", craftable);
                        o.addProperty("requestable", ReflectUtil.asLong(ReflectUtil.invoke(e, "getRequestableAmount"), 0L));
                        items.add(o);
                    }
                }
            }
            JsonObject out = new JsonObject();
            out.addProperty("source", "client_me_terminal");
            out.addProperty("total_matched", totalMatched);
            out.addProperty("returned", items.size());
            out.add("entries", items);
            return out;
        }

        throw new IllegalStateException("No AE2 ME Grid or open ME Terminal found. Stand near your ME network, provide (x,y,z), or open an ME Terminal.");
    }

    // ==================== 3. List Craftables ====================

    private JsonObject listCraftables(GameBridge bridge, Integer x, Integer y, Integer z, String search, boolean includePatterns, int limit) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        if (ref == null) {
            throw new IllegalStateException("No server-side AE2 ME Grid found. Craftable pattern inspection requires local/integrated server or nearby ME node.");
        }
        String searchLc = search != null && !search.isBlank() ? search.toLowerCase(Locale.ROOT) : null;
        Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
        Object storage = ReflectUtil.invoke(ref.grid(), "getStorageService");
        Object cachedInv = storage != null ? ReflectUtil.invoke(storage, "getCachedInventory") : null;
        Object filterNone = ReflectUtil.getStaticField(AE_KEY_FILTER, "NONE");
        Object craftables = (crafting != null && filterNone != null) ? ReflectUtil.invoke(crafting, "getCraftables", filterNone) : null;

        JsonArray arr = new JsonArray();
        int totalMatched = 0;
        if (craftables instanceof Iterable<?> keys) {
            for (Object key : keys) {
                String id = ReflectUtil.asString(ReflectUtil.invoke(key, "getId"));
                String name = getAeKeyDisplayName(bridge, key);
                if (searchLc != null && !matches(id, name, searchLc)) continue;
                totalMatched++;
                if (arr.size() < limit) {
                    JsonObject kObj = serializeAeKey(bridge, key);
                    if (cachedInv != null) {
                        kObj.addProperty("stored", ReflectUtil.asLong(ReflectUtil.invoke(cachedInv, "get", key), 0L));
                    }
                    if (includePatterns) {
                        Object patterns = ReflectUtil.invoke(crafting, "getCraftingFor", key);
                        JsonArray patternsArr = new JsonArray();
                        if (patterns instanceof Iterable<?> patIt) {
                            for (Object pat : patIt) {
                                patternsArr.add(serializePattern(bridge, pat));
                            }
                        }
                        kObj.add("patterns", patternsArr);
                    }
                    arr.add(kObj);
                }
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("total_matched", totalMatched);
        out.addProperty("returned", arr.size());
        out.add("craftables", arr);
        return out;
    }

    // ==================== 4. Crafting CPUs ====================

    private JsonObject getCraftingCpus(GameBridge bridge, Integer x, Integer y, Integer z) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        if (ref == null) {
            throw new IllegalStateException("No server-side AE2 ME Grid found.");
        }
        Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
        Object cpus = crafting != null ? ReflectUtil.invoke(crafting, "getCpus") : null;

        JsonArray cpuArr = new JsonArray();
        int idx = 0;
        if (cpus instanceof Iterable<?> it) {
            for (Object cpu : it) {
                cpuArr.add(serializeCpu(bridge, cpu, idx++));
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("cpu_count", cpuArr.size());
        out.add("cpus", cpuArr);
        return out;
    }

    // ==================== 5. Multi-Planner Discovery ====================

    private JsonObject listPlanners(GameBridge bridge, Integer x, Integer y, Integer z) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        JsonObject out = buildPlannerSummary(bridge, ref != null ? ref.grid() : null);
        out.addProperty("grid_found", ref != null);
        if (ref != null) out.addProperty("grid_source", ref.source());
        return out;
    }

    private JsonObject buildPlannerSummary(GameBridge bridge, Object grid) {
        JsonObject out = new JsonObject();
        JsonArray available = new JsonArray();

        // 1. Always Vanilla AE2
        JsonObject vanilla = new JsonObject();
        vanilla.addProperty("id", "ae2:vanilla");
        vanilla.addProperty("alias", "ae2");
        vanilla.addProperty("display_name", "Applied Energistics 2 (Vanilla)");
        vanilla.addProperty("available", true);
        available.add(vanilla);

        // 2. Thunderbolt / AE2 Lightning Tech (闪电科技)
        boolean tbPresent = ReflectUtil.findClass(TB_ENGINES) != null;
        JsonObject tbInfo = new JsonObject();
        tbInfo.addProperty("installed", tbPresent || bridge.isModLoaded("ae2lt") || bridge.isModLoaded("thunderbolt"));
        if (tbPresent) {
            JsonArray enginesArr = new JsonArray();
            Object ordered = ReflectUtil.invokeStatic(TB_ENGINES, "ordered");
            if (ordered instanceof Iterable<?> it) {
                for (Object desc : it) {
                    JsonObject eObj = new JsonObject();
                    Object id = ReflectUtil.invoke(desc, "id");
                    String idStr = id != null ? id.toString() : "unknown";
                    eObj.addProperty("id", idStr);
                    eObj.addProperty("priority", ReflectUtil.asInt(ReflectUtil.invoke(desc, "algorithmPriority"), 0));
                    eObj.addProperty("public_algorithm", ReflectUtil.asBoolean(ReflectUtil.invoke(desc, "publicAlgorithm"), false));
                    enginesArr.add(eObj);

                    JsonObject av = new JsonObject();
                    av.addProperty("id", idStr);
                    av.addProperty("alias", idStr.contains("cp_sat") ? "thunderbolt:cp_sat" : (idStr.contains("v2") ? "thunderbolt:v2" : idStr));
                    av.addProperty("provider", "thunderbolt / ae2lt");
                    av.addProperty("available", true);
                    av.addProperty("public_algorithm", ReflectUtil.asBoolean(ReflectUtil.invoke(desc, "publicAlgorithm"), false));
                    available.add(av);
                }
            }
            tbInfo.add("registered_engines", enginesArr);

            if (grid != null) {
                Class<?> svcCls = ReflectUtil.findClass(TB_PLANNING_SERVICE);
                Object tbSvc = svcCls != null ? ReflectUtil.invoke(grid, "getService", svcCls) : null;
                if (tbSvc != null) {
                    Object choices = ReflectUtil.invoke(tbSvc, "resolve");
                    JsonArray chain = new JsonArray();
                    if (choices instanceof Iterable<?> it) {
                        for (Object choice : it) {
                            Object ser = ReflectUtil.invoke(choice, "serializedName");
                            chain.add(ser != null ? ser.toString() : choice.toString());
                        }
                    }
                    tbInfo.add("grid_resolved_chain", chain);
                }
            }
        }
        out.add("thunderbolt_ae2lt", tbInfo);

        // 3. OmniSequence / 万象构序
        boolean omniPresent = ReflectUtil.findClass(OMNI_CORE_BE) != null;
        JsonObject omniInfo = new JsonObject();
        omniInfo.addProperty("installed", omniPresent || bridge.isModLoaded("molecularmanipulator"));
        if (omniPresent) {
            Object controller = grid != null ? ReflectUtil.invokeStatic(OMNI_CORE_BE, "findPlanningController", grid) : null;
            omniInfo.addProperty("planning_controller_online", controller != null);
            if (controller != null) {
                Object pos = ReflectUtil.invoke(controller, "getBlockPos");
                if (pos != null) omniInfo.addProperty("controller_pos", pos.toString());
                Object activeCalcs = ReflectUtil.getField(controller, "activeMaterialCalculations");
                Object completedCalcs = ReflectUtil.getField(controller, "completedMaterialCalculations");
                Object lastNanos = ReflectUtil.getField(controller, "lastMaterialCalculationNanos");
                if (activeCalcs != null) omniInfo.addProperty("active_calculations", ReflectUtil.asInt(ReflectUtil.invoke(activeCalcs, "get"), 0));
                if (completedCalcs != null) omniInfo.addProperty("completed_calculations", ReflectUtil.asLong(ReflectUtil.invoke(completedCalcs, "get"), 0));
                if (lastNanos != null) omniInfo.addProperty("last_calculation_ms", Math.round(ReflectUtil.asLong(ReflectUtil.invoke(lastNanos, "get"), 0) / 10000.0) / 100.0);
                Object vCpus = ReflectUtil.getField(controller, "virtualCpus");
                if (vCpus instanceof Collection<?> col) omniInfo.addProperty("virtual_cpu_count", col.size());
                Object formed = ReflectUtil.getField(controller, "structureFormed");
                if (formed instanceof Boolean b) omniInfo.addProperty("structure_formed", b);
            }
            JsonObject av = new JsonObject();
            av.addProperty("id", "omnisequence:core");
            av.addProperty("alias", "omnisequence");
            av.addProperty("display_name", "OmniSequence (万象构序)");
            av.addProperty("available", controller != null);
            available.add(av);
        }
        out.add("omnisequence", omniInfo);

        // 4. NeoECO (neoecoae)
        boolean ecoPresent = ReflectUtil.findClass(NEOECO_PLANNING_SERVICE) != null;
        JsonObject ecoInfo = new JsonObject();
        ecoInfo.addProperty("installed", ecoPresent || bridge.isModLoaded("neoecoae") || bridge.isModLoaded("neoecoprototype"));
        if (ecoPresent) {
            ecoInfo.addProperty("direct_service_available", true);
            if (grid != null) {
                Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
                Class<?> netSettingsCls = ReflectUtil.findClass(NEOECO_NET_SETTINGS);
                if (crafting != null && netSettingsCls != null && netSettingsCls.isInstance(crafting)) {
                    ecoInfo.addProperty("cycle_planning_enabled",
                            ReflectUtil.asBoolean(ReflectUtil.invoke(crafting, "neoecoae$isCyclePlanningEnabled"), false));
                    ecoInfo.addProperty("ignore_pattern_substitutions",
                            ReflectUtil.asBoolean(ReflectUtil.invoke(crafting, "neoecoae$isIgnoringPatternSubstitutions"), true));
                }
            }
            JsonObject av = new JsonObject();
            av.addProperty("id", "neoecoae:planner");
            av.addProperty("alias", "neoeco");
            av.addProperty("display_name", "NeoECO Crafting Planner");
            av.addProperty("available", true);
            available.add(av);
        }
        out.add("neoeco", ecoInfo);

        // Determine effective default planner
        String defaultPlanner = "ae2:vanilla";
        if (tbInfo.has("grid_resolved_chain") && tbInfo.getAsJsonArray("grid_resolved_chain").size() > 0) {
            defaultPlanner = tbInfo.getAsJsonArray("grid_resolved_chain").get(0).getAsString();
        } else if (ecoPresent && bridge.isModLoaded("neoecoae")) {
            defaultPlanner = "grid_default (neoecoae installed)";
        } else if (omniInfo.has("planning_controller_online") && omniInfo.get("planning_controller_online").getAsBoolean()) {
            defaultPlanner = "omnisequence:core";
        }
        out.addProperty("effective_default", defaultPlanner);
        out.add("available_planners", available);
        return out;
    }

    // ==================== 6. Multi-Planner Crafting Plan ====================

    private JsonObject planCrafting(
            GameBridge bridge,
            String target,
            long amount,
            String planner,
            String strategyName,
            Boolean cyclePlanning,
            Boolean ignoreSubstitutions,
            boolean fromOpenScreen,
            Integer x, Integer y, Integer z,
            int timeoutMs
    ) throws Exception {
        if (fromOpenScreen) {
            return bridge.runOnMainThread(() -> readOpenCraftConfirmPlan(bridge));
        }
        if (target == null || target.isBlank()) {
            JsonObject openPlan = bridge.runOnMainThread(() -> tryReadOpenCraftConfirmPlan(bridge));
            if (openPlan != null) return openPlan;
            throw new IllegalArgumentException("Missing 'target' item/fluid ID (or set from_open_screen=true when CraftConfirmMenu is open).");
        }

        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Live AE2 crafting calculation requires integrated/local server. On remote multiplayer, open the AE2 Craft Confirm screen and call with from_open_screen=true.");
        }

        long startedAt = System.nanoTime();
        PlanLaunch launch = bridge.runOnServerThread(() -> startPlanningOnServer(
                bridge, target, amount, planner, strategyName, cyclePlanning, ignoreSubstitutions, x, y, z));

        Object plan = launch.future().get(timeoutMs, TimeUnit.MILLISECONDS);
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);

        return bridge.runOnServerThread(() -> {
            String planId = cachePlan(plan, launch.grid(), launch.plannerUsed(), target, amount);
            JsonObject out = serializeCraftingPlan(bridge, plan, launch.grid());
            out.addProperty("plan_id", planId);
            out.addProperty("planner_requested", planner != null ? planner : "auto");
            out.addProperty("planner_used", launch.plannerUsed());
            if (launch.plannerNote() != null) out.addProperty("planner_note", launch.plannerNote());
            out.addProperty("calculation_ms", elapsedMs);
            return out;
        });
    }

    private PlanLaunch startPlanningOnServer(
            GameBridge bridge,
            String target,
            long amount,
            String plannerRaw,
            String strategyName,
            Boolean cyclePlanning,
            Boolean ignoreSubstitutions,
            Integer x, Integer y, Integer z
    ) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        if (ref == null) throw new IllegalStateException("No AE2 ME Grid found near player or at coordinates.");
        Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
        if (crafting == null) throw new IllegalStateException("AE2 ICraftingService unavailable.");

        Object key = resolveAeKey(bridge, ref.grid(), target);
        if (key == null) throw new IllegalArgumentException("Could not resolve AE2 craftable/item key for: " + target);

        Object strategy = resolveStrategy(strategyName);
        Object actionSource = createActionSource(bridge);
        Object requester = createSimRequester(actionSource, ref.gridNode());
        Object serverLevel = bridge.getServerLevelObject();

        String p = plannerRaw == null ? "auto" : plannerRaw.trim().toLowerCase(Locale.ROOT);
        if (p.isEmpty() || "auto".equals(p) || "default".equals(p)) {
            Object futureObj = ReflectUtil.invoke(crafting, "beginCraftingCalculation",
                    serverLevel, requester, key, amount, strategy);
            if (!(futureObj instanceof Future<?> fut)) {
                throw new IllegalStateException("AE2 beginCraftingCalculation did not return a Future.");
            }
            return new PlanLaunch(fut, ref.grid(), ref.gridNode(), key, "auto", "Grid default ICraftingService.beginCraftingCalculation");
        }

        // Route 1: NeoECO direct planner (bypasses other planner wrappers cleanly)
        if ("neoeco".equals(p) || "neoecoae".equals(p) || "eco".equals(p) || "neoecoae:planner".equals(p)) {
            if (ReflectUtil.findClass(NEOECO_PLANNING_SERVICE) == null) {
                throw new IllegalStateException("NeoECO planner requested ('" + plannerRaw + "'), but NeoECO (neoecoae) is not loaded.");
            }
            Object options = buildNeoEcoOptions(crafting, cyclePlanning, ignoreSubstitutions);
            Object futObj = ReflectUtil.invokeStatic(NEOECO_PLANNING_SERVICE, "begin",
                    serverLevel, ref.grid(), actionSource, key, amount, strategy, options);
            if (!(futObj instanceof Future<?> fut)) {
                throw new IllegalStateException("NeoECO ECOPlanningService.begin did not return a Future.");
            }
            return new PlanLaunch(fut, ref.grid(), ref.gridNode(), key, "neoecoae:planner",
                    "Direct ECOPlanningService.begin() (bypasses vanilla/Thunderbolt wrappers)");
        }

        // Route 2: Vanilla AE2 forced (direct CraftingCalculation + configurePlanning(VANILLA) if Thunderbolt loaded)
        if ("ae2".equals(p) || "vanilla".equals(p) || "ae2:vanilla".equals(p)) {
            Future<?> fut = launchDirectCraftingCalculation(serverLevel, ref.grid(), requester, key, amount, strategy, null);
            return new PlanLaunch(fut, ref.grid(), ref.gridNode(), key, "ae2:vanilla",
                    "Direct AE2 CraftingCalculation (Thunderbolt/NeoECO bypassed)");
        }

        // Route 3: OmniSequence / 万象构序
        if ("omnisequence".equals(p) || "omni".equals(p) || "molecularmanipulator".equals(p) || "omnisequence:core".equals(p)) {
            if (ReflectUtil.findClass(OMNI_CORE_BE) == null) {
                throw new IllegalStateException("OmniSequence planner requested, but OmniSequence (molecularmanipulator) is not loaded.");
            }
            Object controller = ReflectUtil.invokeStatic(OMNI_CORE_BE, "findPlanningController", ref.grid());
            if (controller == null) {
                throw new IllegalStateException("OmniSequence is loaded, but no active OmniComputationCoreBlockEntity was found on this ME Grid.");
            }
            // OmniCraftingCalculationMixin intercepts CraftingCalculation.<init> & run() when controller is online
            Future<?> fut = launchDirectCraftingCalculation(serverLevel, ref.grid(), requester, key, amount, strategy, null);
            return new PlanLaunch(fut, ref.grid(), ref.gridNode(), key, "omnisequence:core",
                    "OmniSequence OmniComputationCore tracked CraftingCalculation");
        }

        // Route 4: Thunderbolt / AE2 Lightning Tech (闪电科技)
        if (p.startsWith("thunderbolt") || "ae2lt".equals(p) || "lightning".equals(p) || "cp_sat".equals(p) || "v2".equals(p) || p.contains(":")) {
            if (ReflectUtil.findClass(TB_ENGINES) == null || ReflectUtil.findClass(TB_PLANNING_CONTROL) == null) {
                throw new IllegalStateException("Thunderbolt/AE2LT planner requested ('" + plannerRaw + "'), but Thunderbolt Core is not loaded.");
            }
            Object engineRl = resolveThunderboltEngineId(p, ref.grid());
            if (engineRl == null) {
                throw new IllegalArgumentException("Unknown Thunderbolt planning engine '" + plannerRaw + "'. Call ae2_list_planners to see registered engine IDs.");
            }
            Future<?> fut = launchDirectCraftingCalculation(serverLevel, ref.grid(), requester, key, amount, strategy, engineRl);
            return new PlanLaunch(fut, ref.grid(), ref.gridNode(), key, engineRl.toString(),
                    "Thunderbolt engine forced via CraftingPlanningControl (fallback to vanilla if engine declines)");
        }

        throw new IllegalArgumentException("Unknown planner '" + plannerRaw + "'. Valid values: auto, ae2/vanilla, ae2lt/thunderbolt/thunderbolt:v2/thunderbolt:cp_sat, omnisequence, neoeco, or a registered engine ID.");
    }

    private Object buildNeoEcoOptions(Object craftingService, Boolean cyclePlanning, Boolean ignoreSubstitutions) {
        Class<?> optsCls = ReflectUtil.findClass(NEOECO_PLANNER_OPTIONS);
        if (optsCls == null) return null;
        Object base = null;
        Class<?> netSettingsCls = ReflectUtil.findClass(NEOECO_NET_SETTINGS);
        if (craftingService != null && netSettingsCls != null && netSettingsCls.isInstance(craftingService)) {
            base = ReflectUtil.invokeStatic(NEOECO_PLANNER_OPTIONS, "from", craftingService);
        }
        if (base == null) {
            base = ReflectUtil.invokeStatic(NEOECO_PLANNER_OPTIONS, "from", (Object) null);
        }
        if (cyclePlanning == null && ignoreSubstitutions == null && base != null) {
            return base;
        }
        boolean cycle = cyclePlanning != null ? cyclePlanning
                : (base != null && ReflectUtil.asBoolean(ReflectUtil.invoke(base, "cyclePlanningEnabled"), false));
        boolean ignoreSub = ignoreSubstitutions != null ? ignoreSubstitutions
                : (base == null || ReflectUtil.asBoolean(ReflectUtil.invoke(base, "ignorePatternSubstitutions"), true));
        Object fuzzy = base != null ? ReflectUtil.invoke(base, "fuzzyPlanningItemIds") : Set.of();
        if (fuzzy == null) fuzzy = Set.of();
        Object custom = ReflectUtil.newInstance(optsCls, cycle, ignoreSub, fuzzy);
        return custom != null ? custom : base;
    }

    private Object resolveThunderboltEngineId(String p, Object grid) {
        // Resolve ResourceLocation from alias or explicit namespace:path
        String candidateId;
        if ("ae2lt".equals(p) || "thunderbolt".equals(p) || "lightning".equals(p)) {
            // Pick highest-priority registered engine (or grid's first non-vanilla choice)
            Object ordered = ReflectUtil.invokeStatic(TB_ENGINES, "ordered");
            if (ordered instanceof Iterable<?> it) {
                for (Object desc : it) {
                    Object id = ReflectUtil.invoke(desc, "id");
                    if (id != null) return id;
                }
            }
            candidateId = "thunderbolt:v2";
        } else if ("v2".equals(p)) {
            candidateId = "thunderbolt:v2";
        } else if ("cp_sat".equals(p) || "cpsat".equals(p)) {
            candidateId = "thunderbolt:cp_sat";
        } else {
            candidateId = p;
        }

        Object rl = parseResourceLocation(candidateId);
        if (rl != null) {
            Object engine = ReflectUtil.invokeStatic(TB_ENGINES, "get", rl);
            if (engine != null) return rl;
        }

        // Substring fallback against registered engines
        Object ordered = ReflectUtil.invokeStatic(TB_ENGINES, "ordered");
        if (ordered instanceof Iterable<?> it) {
            for (Object desc : it) {
                Object id = ReflectUtil.invoke(desc, "id");
                if (id != null && id.toString().toLowerCase(Locale.ROOT).contains(p)) {
                    return id;
                }
            }
        }
        return null;
    }

    private Object parseResourceLocation(String id) {
        // MC 1.21+: ResourceLocation.tryParse / parse; MC 1.20.1: ResourceLocation.tryParse
        Object rl = ReflectUtil.invokeStatic("net.minecraft.resources.ResourceLocation", "tryParse", id);
        if (rl == null) {
            rl = ReflectUtil.invokeStatic("net.minecraft.resources.ResourceLocation", "parse", id);
        }
        return rl;
    }

    private Future<?> launchDirectCraftingCalculation(
            Object serverLevel,
            Object grid,
            Object requester,
            Object key,
            long amount,
            Object strategy,
            Object thunderboltEngineId // null => force vanilla (if Thunderbolt is present)
    ) {
        Object genericStack = ReflectUtil.newInstance(GENERIC_STACK, key, amount);
        if (genericStack == null) {
            throw new IllegalStateException("Could not construct AE2 GenericStack for crafting calculation.");
        }
        Object calc = ReflectUtil.newInstance(CRAFTING_CALCULATION, serverLevel, grid, requester, genericStack, strategy);
        if (calc == null) {
            throw new IllegalStateException("Could not instantiate AE2 CraftingCalculation.");
        }

        // Configure Thunderbolt mixin control if present
        Class<?> controlCls = ReflectUtil.findClass(TB_PLANNING_CONTROL);
        if (controlCls != null && controlCls.isInstance(calc)) {
            Object vanillaChoice = ReflectUtil.getStaticField(TB_PLANNING_CHOICE, "VANILLA");
            List<Object> choices = new ArrayList<>();
            if (thunderboltEngineId != null) {
                Object engineChoice = ReflectUtil.invokeStatic(TB_PLANNING_CHOICE, "engine", thunderboltEngineId);
                if (engineChoice != null) choices.add(engineChoice);
            }
            if (vanillaChoice != null) choices.add(vanillaChoice);
            if (!choices.isEmpty()) {
                ReflectUtil.invoke(calc, "thunderbolt$configurePlanning", choices, grid);
            }
        }

        return CompletableFuture.supplyAsync(() -> {
            Object plan = ReflectUtil.invoke(calc, "run");
            if (plan == null) {
                throw new IllegalStateException("AE2 CraftingCalculation.run() returned null.");
            }
            return plan;
        }, DIRECT_PLAN_EXECUTOR);
    }

    private String cachePlan(Object plan, Object grid, String plannerUsed, String target, long amount) {
        long now = System.currentTimeMillis();
        // Evict expired plans
        planCache.entrySet().removeIf(e -> now - e.getValue().createdAtMs() > PLAN_TTL_MS);
        while (planCache.size() >= MAX_CACHED_PLANS) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (var e : planCache.entrySet()) {
                if (e.getValue().createdAtMs() < oldestTs) {
                    oldestTs = e.getValue().createdAtMs();
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) planCache.remove(oldestKey);
            else break;
        }
        String id = "plan-" + planSeq.getAndIncrement();
        planCache.put(id, new CachedPlan(id, plan, grid, plannerUsed, target, amount, now));
        return id;
    }

    // ==================== 7. Plan Execution / Submit / Cancel ====================

    private JsonObject submitOrCancelCrafting(
            GameBridge bridge,
            String action,
            String planId,
            String target,
            long amount,
            String planner,
            String strategyName,
            Boolean cyclePlanning,
            Boolean ignoreSubstitutions,
            String cpuName,
            Integer cpuIndex,
            boolean allowMissing,
            int timeoutMs,
            Integer x, Integer y, Integer z
    ) throws Exception {
        if ("start_open_plan".equalsIgnoreCase(action)) {
            return bridge.runOnMainThread(() -> {
                Object menu = bridge.getCurrentMenuObject();
                Class<?> ccm = ReflectUtil.findClass(CRAFT_CONFIRM_MENU);
                if (menu == null || ccm == null || !ccm.isInstance(menu)) {
                    throw new IllegalStateException("No AE2 CraftConfirmMenu is currently open.");
                }
                ReflectUtil.invoke(menu, "startJob");
                JsonObject res = new JsonObject();
                res.addProperty("started", true);
                res.addProperty("source", "open_craft_confirm_menu");
                return res;
            });
        }

        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Direct AE2 job submit/cancel requires integrated/local server.");
        }

        if ("cancel_cpu".equalsIgnoreCase(action)) {
            return bridge.runOnServerThread(() -> {
                GridRef ref = locateGrid(bridge, x, y, z, 16);
                if (ref == null) throw new IllegalStateException("No AE2 ME Grid found.");
                Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
                Object cpu = selectCpu(bridge, crafting, cpuName, cpuIndex, true);
                if (cpu == null) throw new IllegalArgumentException("No matching busy Crafting CPU found.");
                ReflectUtil.invoke(cpu, "cancelJob");
                JsonObject res = new JsonObject();
                res.addProperty("cancelled", true);
                res.add("cpu", serializeCpu(bridge, cpu, cpuIndex != null ? cpuIndex : -1));
                return res;
            });
        }

        if ("cancel_all".equalsIgnoreCase(action)) {
            return bridge.runOnServerThread(() -> {
                GridRef ref = locateGrid(bridge, x, y, z, 16);
                if (ref == null) throw new IllegalStateException("No AE2 ME Grid found.");
                Object crafting = ReflectUtil.invoke(ref.grid(), "getCraftingService");
                Object cpus = crafting != null ? ReflectUtil.invoke(crafting, "getCpus") : null;
                int cancelled = 0;
                if (cpus instanceof Iterable<?> it) {
                    for (Object cpu : it) {
                        if (ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false)) {
                            ReflectUtil.invoke(cpu, "cancelJob");
                            cancelled++;
                        }
                    }
                }
                JsonObject res = new JsonObject();
                res.addProperty("cancelled_count", cancelled);
                return res;
            });
        }

        if ("execute_plan".equalsIgnoreCase(action)) {
            if (planId == null || planId.isBlank()) {
                throw new IllegalArgumentException("Missing 'plan_id' for action='execute_plan'. Run ae2_plan_crafting first to obtain a plan_id.");
            }
            CachedPlan cached = planCache.get(planId.trim());
            if (cached == null) {
                throw new IllegalArgumentException("Cached plan '" + planId + "' not found or expired. Re-run ae2_plan_crafting.");
            }
            return bridge.runOnServerThread(() -> submitPlanOnServer(
                    bridge, cached.plan(), cached.grid(), cached.id(), cached.plannerUsed(),
                    cpuName, cpuIndex, allowMissing));
        }

        // Default action == "submit": plan with selected planner, then submitJob
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("Missing 'target' item/fluid ID for crafting submission.");
        }

        long startedAt = System.nanoTime();
        PlanLaunch launch = bridge.runOnServerThread(() -> startPlanningOnServer(
                bridge, target, amount, planner, strategyName, cyclePlanning, ignoreSubstitutions, x, y, z));

        Object plan = launch.future().get(timeoutMs, TimeUnit.MILLISECONDS);
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);

        return bridge.runOnServerThread(() -> {
            String newPlanId = cachePlan(plan, launch.grid(), launch.plannerUsed(), target, amount);
            JsonObject out = submitPlanOnServer(bridge, plan, launch.grid(), newPlanId, launch.plannerUsed(),
                    cpuName, cpuIndex, allowMissing);
            out.addProperty("calculation_ms", elapsedMs);
            return out;
        });
    }

    private JsonObject submitPlanOnServer(
            GameBridge bridge,
            Object plan,
            Object grid,
            String planId,
            String plannerUsed,
            String cpuName,
            Integer cpuIndex,
            boolean allowMissing
    ) {
        boolean simulation = ReflectUtil.asBoolean(ReflectUtil.invoke(plan, "simulation"), false);
        if (simulation && !allowMissing) {
            JsonObject out = serializeCraftingPlan(bridge, plan, grid);
            out.addProperty("submitted", false);
            out.addProperty("plan_id", planId);
            out.addProperty("planner_used", plannerUsed);
            out.addProperty("reason", "Plan has missing items (simulation=true). Pass allow_missing=true to force or resolve missing items first.");
            return out;
        }
        Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
        Object targetCpu = (cpuName != null || cpuIndex != null) ? selectCpu(bridge, crafting, cpuName, cpuIndex, false) : null;
        Object actionSource = createActionSource(bridge);

        Object submitResult = ReflectUtil.invoke(crafting, "submitJob", plan, null, targetCpu, true, actionSource);
        JsonObject out = new JsonObject();
        boolean success = submitResult != null && ReflectUtil.asBoolean(ReflectUtil.invoke(submitResult, "successful"), false);
        out.addProperty("submitted", success);
        out.addProperty("plan_id", planId);
        out.addProperty("planner_used", plannerUsed);
        if (submitResult != null) {
            Object errCode = ReflectUtil.invoke(submitResult, "errorCode");
            if (errCode != null) out.addProperty("error_code", errCode.toString());
            Object errDetail = ReflectUtil.invoke(submitResult, "errorDetail");
            if (errDetail != null) out.addProperty("error_detail", errDetail.toString());
        }
        // Optional NeoECO CPU selection diagnostic
        if (!success && crafting != null) {
            Object cpuDesc = ReflectUtil.invoke(crafting, "neoecoae$describeCpuSelection", plan, actionSource);
            if (cpuDesc != null) out.addProperty("cpu_selection_diagnostics", cpuDesc.toString());
        }
        if (targetCpu != null) {
            out.add("target_cpu", serializeCpu(bridge, targetCpu, cpuIndex != null ? cpuIndex : -1));
        }
        out.add("plan", serializeCraftingPlan(bridge, plan, grid));
        return out;
    }

    // ==================== 8. Stall Root-Cause Analysis (卡壳分析) ====================

    private JsonObject analyzeStall(
            GameBridge bridge,
            String cpuName,
            Integer cpuIndex,
            boolean inspectMachines,
            int maxTasksPerCpu,
            Integer x, Integer y, Integer z
    ) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        if (ref == null) {
            throw new IllegalStateException("No server-side AE2 ME Grid found.");
        }
        Object grid = ref.grid();
        Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
        Object energy = ReflectUtil.invoke(grid, "getEnergyService");
        Object cpus = crafting != null ? ReflectUtil.invoke(crafting, "getCpus") : null;

        JsonObject out = new JsonObject();
        boolean netPowered = energy == null || ReflectUtil.asBoolean(ReflectUtil.invoke(energy, "isNetworkPowered"), true);
        out.addProperty("network_powered", netPowered);

        JsonArray cpuReports = new JsonArray();
        JsonArray globalCauses = new JsonArray();

        if (!netPowered) {
            globalCauses.add(makeCause("CRITICAL", "NETWORK_UNPOWERED",
                    "The ME network is currently unpowered; no Crafting CPUs or Pattern Providers can push or pull items.",
                    null, "Restore AE power generation or add Energy Cells to the ME network."));
        }

        int idx = 0;
        int busyCount = 0;
        if (cpus instanceof Iterable<?> it) {
            for (Object cpu : it) {
                int currentIdx = idx++;
                boolean busy = ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false);
                if (!busy) continue;
                busyCount++;

                if (cpuIndex != null && currentIdx != cpuIndex) continue;
                if (cpuName != null && !cpuName.isBlank()) {
                    Object nameComp = ReflectUtil.invoke(cpu, "getName");
                    String n = nameComp != null ? bridge.extractTextFromComponent(nameComp) : "";
                    if (!n.equalsIgnoreCase(cpuName.trim()) && !n.toLowerCase(Locale.ROOT).contains(cpuName.trim().toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                }

                cpuReports.add(analyzeSingleCpuStall(bridge, grid, crafting, cpu, currentIdx, inspectMachines, maxTasksPerCpu, globalCauses));
            }
        }

        out.addProperty("busy_cpu_count", busyCount);
        out.addProperty("analyzed_cpu_count", cpuReports.size());
        out.add("root_causes", globalCauses);
        out.add("cpus", cpuReports);
        if (busyCount == 0) {
            out.addProperty("summary", "No busy AE2 Crafting CPUs found on this ME network.");
        } else if (globalCauses.size() == 0) {
            out.addProperty("summary", "All analyzed busy CPUs appear to be actively progressing with no obvious provider/CPU blocks detected.");
        } else {
            out.addProperty("summary", "Detected " + globalCauses.size() + " potential stall root cause(s) across " + cpuReports.size() + " busy CPU(s).");
        }
        return out;
    }

    private JsonObject analyzeSingleCpuStall(
            GameBridge bridge,
            Object grid,
            Object crafting,
            Object cpu,
            int cpuIdx,
            boolean inspectMachines,
            int maxTasks,
            JsonArray globalCauses
    ) {
        JsonObject report = serializeCpu(bridge, cpu, cpuIdx);
        JsonArray causes = new JsonArray();

        // Check CPU cluster active state
        Object activeObj = ReflectUtil.invoke(cpu, "isActive");
        if (activeObj instanceof Boolean active && !active) {
            JsonObject c = makeCause("CRITICAL", "CPU_OFFLINE",
                    "Crafting CPU #" + cpuIdx + " is offline (missing channel or power).",
                    null, "Check ME cable/channel connection and power to this Crafting CPU multiblock.");
            causes.add(c);
            globalCauses.add(c);
        }

        Object logic = ReflectUtil.getField(cpu, "craftingLogic");
        if (logic == null) logic = ReflectUtil.invoke(cpu, "getCraftingLogic");
        if (logic == null) {
            report.addProperty("inspection_note", "Custom/non-vanilla Crafting CPU implementation (no craftingLogic field); limited deep telemetry.");
            report.add("causes", causes);
            return report;
        }

        boolean cantStore = ReflectUtil.asBoolean(ReflectUtil.getField(logic, "cantStoreItems"), false);
        report.addProperty("cant_store_items", cantStore);
        if (cantStore) {
            JsonObject c = makeCause("CRITICAL", "ME_STORAGE_FULL",
                    "CPU #" + cpuIdx + " cannot store items back into ME storage (cantStoreItems=true).",
                    null, "Free up ME Storage Cells / Drives or check Storage Bus filters/partitions.");
            causes.add(c);
            globalCauses.add(c);
        }

        // Check recent usedOps
        Object usedOpsObj = ReflectUtil.getField(logic, "usedOps");
        int totalRecentOps = -1;
        if (usedOpsObj instanceof int[] arr) {
            totalRecentOps = 0;
            for (int v : arr) totalRecentOps += v;
            report.addProperty("recent_ops_last_3_ticks", totalRecentOps);
        }

        Object job = ReflectUtil.getField(logic, "job");
        if (job == null) {
            report.add("causes", causes);
            return report;
        }

        boolean suspended = ReflectUtil.asBoolean(ReflectUtil.getField(job, "suspended"), false);
        report.addProperty("suspended", suspended);
        if (suspended) {
            JsonObject c = makeCause("HIGH", "JOB_SUSPENDED",
                    "Crafting job on CPU #" + cpuIdx + " is suspended/paused.",
                    null, "Resume the job in the Crafting Status UI or cancel it.");
            causes.add(c);
            globalCauses.add(c);
        }

        long remaining = ReflectUtil.asLong(ReflectUtil.getField(job, "remainingAmount"), -1L);
        if (remaining >= 0) report.addProperty("remaining_amount", remaining);

        Object timeTracker = ReflectUtil.getField(job, "timeTracker");
        if (timeTracker != null) {
            long elapsedNs = ReflectUtil.asLong(ReflectUtil.invoke(timeTracker, "getElapsedTime"), -1L);
            if (elapsedNs >= 0) report.addProperty("elapsed_ms", elapsedNs / 1_000_000L);
        }

        // CPU internal inventory (ready ingredients held by CPU)
        Object cpuInv = ReflectUtil.getField(logic, "inventory");
        Object cpuInvList = cpuInv != null ? ReflectUtil.getField(cpuInv, "list") : null;
        if (cpuInvList != null) {
            report.add("cpu_inventory", serializeKeyCounter(bridge, cpuInvList));
        }

        // Waiting-for items (outputs currently expected to return from machines/crafting)
        Object waitingInv = ReflectUtil.getField(job, "waitingFor");
        Object waitingList = waitingInv != null ? ReflectUtil.getField(waitingInv, "list") : null;
        JsonArray waitingArr = serializeKeyCounter(bridge, waitingList);
        report.add("waiting_for", waitingArr);

        // Collect all outputs that still have pending tasks
        Object tasksObj = ReflectUtil.getField(job, "tasks");
        Set<String> pendingTaskOutputIds = new HashSet<>();
        JsonArray tasksArr = new JsonArray();

        if (tasksObj instanceof Map<?, ?> tasksMap) {
            report.addProperty("pending_task_types", tasksMap.size());
            int inspected = 0;
            for (Map.Entry<?, ?> entry : tasksMap.entrySet()) {
                Object pattern = entry.getKey();
                Object progressObj = entry.getValue();
                long remainingCrafts = progressObj != null ? ReflectUtil.asLong(ReflectUtil.getField(progressObj, "value"), 0L) : 0L;
                if (remainingCrafts <= 0) continue;

                Object outputs = ReflectUtil.invoke(pattern, "getOutputs");
                if (outputs instanceof Iterable<?> outIt) {
                    for (Object gs : outIt) {
                        Object w = ReflectUtil.invoke(gs, "what");
                        String id = w != null ? ReflectUtil.asString(ReflectUtil.invoke(w, "getId")) : null;
                        if (id != null) pendingTaskOutputIds.add(id);
                    }
                }

                if (inspected >= maxTasks) continue;
                inspected++;

                JsonObject taskObj = new JsonObject();
                Object primary = ReflectUtil.invoke(pattern, "getPrimaryOutput");
                if (primary != null) taskObj.add("primary_output", serializeGenericStack(bridge, primary));
                taskObj.addProperty("remaining_crafts", remainingCrafts);
                taskObj.addProperty("pattern_class", pattern.getClass().getSimpleName());

                // Check whether CPU currently has inputs to push this task
                boolean hasInputsInCpu = true;
                JsonArray missingFromCpu = new JsonArray();
                Object inputs = ReflectUtil.invoke(pattern, "getInputs");
                if (inputs instanceof Object[] inArr && cpuInvList != null) {
                    for (Object inp : inArr) {
                        long mult = ReflectUtil.asLong(ReflectUtil.invoke(inp, "getMultiplier"), 1L);
                        Object possible = ReflectUtil.invoke(inp, "getPossibleInputs");
                        boolean satisfied = false;
                        String firstKeyId = null;
                        long bestHave = 0;
                        if (possible instanceof Object[] possArr) {
                            for (Object gs : possArr) {
                                Object w = ReflectUtil.invoke(gs, "what");
                                long need = ReflectUtil.asLong(ReflectUtil.invoke(gs, "amount"), 1L) * mult;
                                if (firstKeyId == null && w != null) firstKeyId = ReflectUtil.asString(ReflectUtil.invoke(w, "getId"));
                                long have = w != null ? ReflectUtil.asLong(ReflectUtil.invoke(cpuInvList, "get", w), 0L) : 0L;
                                if (have > bestHave) bestHave = have;
                                if (have >= need) {
                                    satisfied = true;
                                    break;
                                }
                            }
                        }
                        if (!satisfied) {
                            hasInputsInCpu = false;
                            JsonObject m = new JsonObject();
                            m.addProperty("key", firstKeyId != null ? firstKeyId : "unknown");
                            m.addProperty("have_in_cpu", bestHave);
                            missingFromCpu.add(m);
                        }
                    }
                }
                taskObj.addProperty("inputs_ready_in_cpu", hasInputsInCpu);
                if (missingFromCpu.size() > 0) taskObj.add("missing_inputs_in_cpu", missingFromCpu);

                // Inspect all providers hosting this pattern
                Object providers = ReflectUtil.invoke(crafting, "getProviders", pattern);
                JsonArray provArr = new JsonArray();
                int provCount = 0;
                int healthyProviders = 0;
                if (providers instanceof Iterable<?> provIt) {
                    for (Object prov : provIt) {
                        provCount++;
                        JsonObject pDiag = inspectProvider(bridge, prov, inspectMachines, hasInputsInCpu, causes, globalCauses,
                                primary != null ? serializeGenericStack(bridge, primary) : null);
                        provArr.add(pDiag);
                        if (!ReflectUtil.asBoolean(pDiag.has("stalled") ? pDiag.get("stalled").getAsBoolean() : false, false)) {
                            healthyProviders++;
                        }
                    }
                }
                taskObj.addProperty("provider_count", provCount);
                taskObj.addProperty("healthy_providers", healthyProviders);
                taskObj.add("providers", provArr);

                if (provCount == 0) {
                    JsonObject c = makeCause("CRITICAL", "NO_PROVIDER_FOR_PATTERN",
                            "Pending task has 0 registered Pattern Providers (pattern removed or provider disconnected).",
                            null, "Re-insert the pattern or reconnect the Pattern Provider to the ME network.");
                    causes.add(c);
                    globalCauses.add(c);
                }

                tasksArr.add(taskObj);
            }
        }
        report.add("pending_tasks", tasksArr);

        // Identify items in waiting_for that have NO remaining tasks (already pushed to machines, waiting for output return!)
        JsonArray externalWait = new JsonArray();
        if (waitingList instanceof Iterable<?> wIt) {
            for (Object entry : wIt) {
                Object key = ReflectUtil.invoke(entry, "getKey");
                long amt = ReflectUtil.asLong(ReflectUtil.invoke(entry, "getLongValue"), 0L);
                if (key == null || amt <= 0) continue;
                String id = ReflectUtil.asString(ReflectUtil.invoke(key, "getId"));
                if (id != null && !pendingTaskOutputIds.contains(id)) {
                    JsonObject ew = serializeAeKey(bridge, key);
                    ew.addProperty("waiting_amount", amt);

                    // Find providers that produce this item so we tell the user which machine to check!
                    Object pats = ReflectUtil.invoke(crafting, "getCraftingFor", key);
                    JsonArray prodProvs = new JsonArray();
                    if (pats instanceof Iterable<?> patIt) {
                        for (Object pat : patIt) {
                            Object provs = ReflectUtil.invoke(crafting, "getProviders", pat);
                            if (provs instanceof Iterable<?> pIt) {
                                for (Object prov : pIt) {
                                    JsonObject pd = inspectProvider(bridge, prov, inspectMachines, false, causes, globalCauses, ew);
                                    prodProvs.add(pd);
                                }
                            }
                        }
                    }
                    ew.add("producing_providers", prodProvs);
                    externalWait.add(ew);

                    String machineHint = prodProvs.size() > 0 && prodProvs.get(0).getAsJsonObject().has("pos")
                            ? " near provider at " + prodProvs.get(0).getAsJsonObject().get("pos").toString()
                            : "";
                    JsonObject c = makeCause("HIGH", "WAITING_FOR_MACHINE_OUTPUT",
                            "CPU #" + cpuIdx + " is waiting for " + amt + "x " + id + " to return from an external machine" + machineHint + " (all crafting tasks for it are already dispatched).",
                            prodProvs.size() > 0 && prodProvs.get(0).getAsJsonObject().has("pos")
                                    ? prodProvs.get(0).getAsJsonObject().getAsJsonObject("pos") : null,
                            "Inspect the target machine's power, recipe inputs/fluid/circuit, output auto-export, or check if the output went to a chest/subnetwork instead of back into ME storage.");
                    causes.add(c);
                    globalCauses.add(c);
                }
            }
        }
        if (externalWait.size() > 0) {
            report.add("waiting_for_external_return", externalWait);
        }

        if (totalRecentOps == 0 && causes.size() == 0 && tasksArr.size() > 0) {
            JsonObject c = makeCause("MEDIUM", "ZERO_OPS_PROGRESS",
                    "CPU #" + cpuIdx + " executed 0 operations over the last 3 ticks despite having pending tasks.",
                    null, "Check if intermediate ingredients are stuck in a sub-machine or if target machines are full/busy.");
            causes.add(c);
            globalCauses.add(c);
        }

        report.add("causes", causes);
        return report;
    }

    private JsonObject inspectProvider(
            GameBridge bridge,
            Object provider,
            boolean inspectMachines,
            boolean taskInputsReady,
            JsonArray cpuCauses,
            JsonArray globalCauses,
            JsonObject contextOutput
    ) {
        JsonObject out = new JsonObject();
        out.addProperty("provider_class", provider.getClass().getName());
        boolean busy = ReflectUtil.asBoolean(ReflectUtil.invoke(provider, "isBusy"), false);
        out.addProperty("busy", busy);

        // Unwrap PatternProviderLogic if provider is a host or is PatternProviderLogic itself
        Object logic = provider;
        Object maybeLogic = ReflectUtil.invoke(provider, "getLogic");
        if (maybeLogic != null) logic = maybeLogic;

        // Locate host BlockEntity & coordinates
        Object hostBe = null;
        Object host = ReflectUtil.getField(logic, "host");
        if (host != null) hostBe = ReflectUtil.invoke(host, "getBlockEntity");
        if (hostBe == null && ReflectUtil.invoke(provider, "getBlockPos") != null) hostBe = provider;

        JsonObject posObj = null;
        Object levelObj = null;
        int px = 0, py = 0, pz = 0;
        if (hostBe != null) {
            Object bp = ReflectUtil.invoke(hostBe, "getBlockPos");
            levelObj = ReflectUtil.invoke(hostBe, "getLevel");
            if (bp != null) {
                px = ReflectUtil.asInt(ReflectUtil.invoke(bp, "getX"), 0);
                py = ReflectUtil.asInt(ReflectUtil.invoke(bp, "getY"), 0);
                pz = ReflectUtil.asInt(ReflectUtil.invoke(bp, "getZ"), 0);
                posObj = new JsonObject();
                posObj.addProperty("x", px);
                posObj.addProperty("y", py);
                posObj.addProperty("z", pz);
                out.add("pos", posObj);
            }
            out.addProperty("host_class", hostBe.getClass().getSimpleName());
        }

        boolean stalled = false;

        // 1. Grid node active/powered
        Object mainNode = ReflectUtil.getField(logic, "mainNode");
        if (mainNode != null) {
            boolean active = ReflectUtil.asBoolean(ReflectUtil.invoke(mainNode, "isActive"), true);
            boolean powered = ReflectUtil.asBoolean(ReflectUtil.invoke(mainNode, "isPowered"), true);
            out.addProperty("node_active", active);
            out.addProperty("node_powered", powered);
            if (!active) {
                stalled = true;
                JsonObject c = makeCause("CRITICAL", "PROVIDER_OFFLINE",
                        "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " is offline (missing channel or unpowered).",
                        posObj, "Check ME channels and cable connectivity to this Pattern Provider.");
                if (cpuCauses != null) cpuCauses.add(c);
                if (globalCauses != null) globalCauses.add(c);
            }
        }

        // 2. sendList backlog (items stuck trying to push into target machine!)
        Object sendList = ReflectUtil.getField(logic, "sendList");
        Object sendDir = ReflectUtil.getField(logic, "sendDirection");
        if (sendDir != null) out.addProperty("send_direction", sendDir.toString());
        if (sendList instanceof Collection<?> sl && !sl.isEmpty()) {
            stalled = true;
            JsonArray slArr = new JsonArray();
            for (Object gs : sl) slArr.add(serializeGenericStack(bridge, gs));
            out.add("send_list_stuck", slArr);
            JsonObject c = makeCause("CRITICAL", "PROVIDER_SEND_LIST_STUCK",
                    "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " has " + sl.size()
                            + " stack(s) stuck in sendList (direction=" + sendDir + "). Adjacent machine is full or refusing input!",
                    posObj, "Check the adjacent machine's input slots/fluid hatch/side IO configuration or clear clogged items.");
            if (cpuCauses != null) cpuCauses.add(c);
            if (globalCauses != null) globalCauses.add(c);
        }

        // 3. returnInv backlog
        Object returnInv = ReflectUtil.getField(logic, "returnInv");
        if (returnInv != null) {
            boolean retEmpty = ReflectUtil.asBoolean(ReflectUtil.invoke(returnInv, "isEmpty"), true);
            out.addProperty("return_inv_non_empty", !retEmpty);
            if (!retEmpty) {
                stalled = true;
                JsonObject c = makeCause("HIGH", "PROVIDER_RETURN_INV_BACKLOG",
                        "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " has items stuck in returnInv unable to enter ME storage.",
                        posObj, "Ensure ME storage has free space/types for the returning output.");
                if (cpuCauses != null) cpuCauses.add(c);
                if (globalCauses != null) globalCauses.add(c);
            }
        }

        // 4. Crafting lock (LockCraftingMode / unlockEvent / unlockStack)
        Object lockedReason = ReflectUtil.invoke(logic, "getCraftingLockedReason");
        Object unlockEvent = ReflectUtil.getField(logic, "unlockEvent");
        Object unlockStack = ReflectUtil.getField(logic, "unlockStack");
        boolean isLocked = (lockedReason != null && !"NONE".equalsIgnoreCase(lockedReason.toString())) || unlockEvent != null;
        if (lockedReason != null) out.addProperty("crafting_locked_reason", lockedReason.toString());
        if (unlockEvent != null) out.addProperty("unlock_event", unlockEvent.toString());
        if (unlockStack != null) out.add("unlock_stack", serializeGenericStack(bridge, unlockStack));
        if (isLocked) {
            stalled = true;
            JsonObject c = makeCause("HIGH", "PROVIDER_CRAFTING_LOCKED",
                    "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " is locked ("
                            + (lockedReason != null ? lockedReason : unlockEvent) + ").",
                    posObj, "Check redstone lock condition or whether the expected unlock result returned through this provider.");
            if (cpuCauses != null) cpuCauses.add(c);
            if (globalCauses != null) globalCauses.add(c);
        }

        // 5. Blocking mode
        boolean blocking = ReflectUtil.asBoolean(ReflectUtil.invoke(logic, "isBlocking"), false);
        out.addProperty("blocking_mode", blocking);
        if (blocking && taskInputsReady && !stalled) {
            JsonObject c = makeCause("MEDIUM", "BLOCKING_MODE_ACTIVE",
                    "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " has Blocking Mode enabled; it will not push while the target inventory still holds any pattern input.",
                    posObj, "Verify the adjacent machine finished consuming previous ingredients, or disable Blocking Mode if unneeded.");
            if (cpuCauses != null) cpuCauses.add(c);
            if (globalCauses != null) globalCauses.add(c);
        }

        // 6. NeoECO ECOPatternPushDiagnostics (if installed)
        Object ecoSnap = ReflectUtil.invoke(logic, "neoecoae$getPushDiagnostics");
        if (ecoSnap == null) ecoSnap = ReflectUtil.invoke(provider, "neoecoae$getPushDiagnostics");
        if (ecoSnap != null) {
            JsonObject ecoDiag = new JsonObject();
            Object loc = ReflectUtil.invoke(ecoSnap, "location");
            if (loc != null) ecoDiag.addProperty("location", loc.toString());
            Object buf = ReflectUtil.invoke(ecoSnap, "bufferedStacks");
            if (buf != null) ecoDiag.addProperty("buffered_stacks", ReflectUtil.asInt(buf, 0));
            Object sd = ReflectUtil.invoke(ecoSnap, "sendDirection");
            if (sd != null) ecoDiag.addProperty("send_direction", sd.toString());
            Object reasons = ReflectUtil.invoke(ecoSnap, "reasons");
            if (reasons instanceof Iterable<?> rIt) {
                JsonArray rArr = new JsonArray();
                for (Object r : rIt) rArr.add(r.toString());
                ecoDiag.add("reasons", rArr);
                if (rArr.size() > 0) stalled = true;
            }
            out.add("neoeco_push_diagnostics", ecoDiag);
        }

        // 7. Adjacent target machines inspection
        if (inspectMachines && hostBe != null && levelObj != null) {
            Object activeSides = ReflectUtil.invoke(logic, "getActiveSides");
            JsonArray adjArr = new JsonArray();
            if (activeSides instanceof Iterable<?> sides) {
                for (Object dir : sides) {
                    int dx = ReflectUtil.asInt(ReflectUtil.invoke(dir, "getStepX"), 0);
                    int dy = ReflectUtil.asInt(ReflectUtil.invoke(dir, "getStepY"), 0);
                    int dz = ReflectUtil.asInt(ReflectUtil.invoke(dir, "getStepZ"), 0);
                    int tx = px + dx, ty = py + dy, tz = pz + dz;
                    Object adjBe = IntegrationHelper.getBlockEntityAt(levelObj, tx, ty, tz);
                    if (adjBe == null) continue;
                    JsonObject adj = new JsonObject();
                    adj.addProperty("side", dir.toString());
                    adj.addProperty("x", tx);
                    adj.addProperty("y", ty);
                    adj.addProperty("z", tz);
                    adj.addProperty("block_entity", adjBe.getClass().getSimpleName());
                    try {
                        JsonObject detail = bridge.inspectMachine(tx, ty, tz, null, false);
                        if (detail != null) {
                            if (detail.has("block_id")) adj.add("block_id", detail.get("block_id"));
                            if (detail.has("energy")) adj.add("energy", detail.get("energy"));
                            if (detail.has("progress")) adj.add("progress", detail.get("progress"));
                            if (detail.has("fluid_tanks")) adj.add("fluid_tanks", detail.get("fluid_tanks"));
                        }
                    } catch (Throwable ignored) {}
                    adjArr.add(adj);
                }
            }
            out.add("adjacent_targets", adjArr);
            if (adjArr.size() == 0 && taskInputsReady) {
                stalled = true;
                JsonObject c = makeCause("HIGH", "NO_ADJACENT_TARGET",
                        "Pattern Provider at " + (posObj != null ? posObj : "unknown") + " has no adjacent target machine/inventory on its active sides.",
                        posObj, "Place a target machine/interface next to the Pattern Provider or check its directional wrench orientation.");
                if (cpuCauses != null) cpuCauses.add(c);
                if (globalCauses != null) globalCauses.add(c);
            }
        }

        out.addProperty("stalled", stalled);
        return out;
    }

    private JsonObject makeCause(String severity, String category, String message, JsonObject pos, String recommendation) {
        JsonObject c = new JsonObject();
        c.addProperty("severity", severity);
        c.addProperty("category", category);
        c.addProperty("message", message);
        if (pos != null) c.add("pos", pos);
        c.addProperty("recommendation", recommendation);
        return c;
    }

    // ==================== 9. Pattern & Provider Analysis (样板分析) ====================

    private JsonObject analyzePatterns(
            GameBridge bridge,
            String target,
            String search,
            int maxDepth,
            int limit,
            Integer x, Integer y, Integer z
    ) {
        GridRef ref = locateGrid(bridge, x, y, z, 16);
        if (ref == null) {
            throw new IllegalStateException("No server-side AE2 ME Grid found.");
        }
        Object grid = ref.grid();
        Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
        Object storage = ReflectUtil.invoke(grid, "getStorageService");
        Object cachedInv = storage != null ? ReflectUtil.invoke(storage, "getCachedInventory") : null;
        Object filterNone = ReflectUtil.getStaticField(AE_KEY_FILTER, "NONE");
        Object craftables = (crafting != null && filterNone != null) ? ReflectUtil.invoke(crafting, "getCraftables", filterNone) : null;

        String searchLc = search != null && !search.isBlank() ? search.toLowerCase(Locale.ROOT) : null;

        // Gather all patterns, output->inputs graph, conflicts, and unique providers
        Map<Object, List<Object>> outputToPatterns = new LinkedHashMap<>();
        Map<String, Object> idToKey = new LinkedHashMap<>();
        Map<String, Set<String>> dependencyGraph = new LinkedHashMap<>();
        Set<Object> uniquePatterns = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> uniqueProviders = Collections.newSetFromMap(new IdentityHashMap<>());

        int craftingPatternCount = 0;
        int processingPatternCount = 0;
        int otherPatternCount = 0;
        JsonArray conflicts = new JsonArray();
        JsonArray invalidPatterns = new JsonArray();

        if (craftables instanceof Iterable<?> keys) {
            for (Object key : keys) {
                String outId = ReflectUtil.asString(ReflectUtil.invoke(key, "getId"));
                String outName = getAeKeyDisplayName(bridge, key);
                if (outId != null) idToKey.put(outId, key);

                Object pats = ReflectUtil.invoke(crafting, "getCraftingFor", key);
                List<Object> patList = new ArrayList<>();
                if (pats instanceof Iterable<?> pIt) {
                    for (Object pat : pIt) {
                        patList.add(pat);
                        if (uniquePatterns.add(pat)) {
                            String cls = pat.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                            if (cls.contains("processing")) processingPatternCount++;
                            else if (cls.contains("crafting")) craftingPatternCount++;
                            else otherPatternCount++;

                            // Check invalid empty outputs/inputs
                            Object ins = ReflectUtil.invoke(pat, "getInputs");
                            Object outs = ReflectUtil.invoke(pat, "getOutputs");
                            int inLen = (ins instanceof Object[] arr) ? arr.length : 0;
                            int outLen = (outs instanceof Collection<?> col) ? col.size() : (outs instanceof Object[] arr ? arr.length : 0);
                            if (inLen == 0 || outLen == 0) {
                                if (invalidPatterns.size() < limit) {
                                    JsonObject inv = serializePattern(bridge, pat);
                                    inv.addProperty("issue", inLen == 0 ? "NO_INPUTS" : "NO_OUTPUTS");
                                    invalidPatterns.add(inv);
                                }
                            }
                        }
                        // Collect providers
                        Object provs = ReflectUtil.invoke(crafting, "getProviders", pat);
                        if (provs instanceof Iterable<?> provIt) {
                            for (Object prov : provIt) uniqueProviders.add(prov);
                        }
                        // Add graph edges output -> inputs
                        if (outId != null) {
                            Set<String> deps = dependencyGraph.computeIfAbsent(outId, k -> new LinkedHashSet<>());
                            Object ins = ReflectUtil.invoke(pat, "getInputs");
                            if (ins instanceof Object[] inArr) {
                                for (Object inp : inArr) {
                                    Object poss = ReflectUtil.invoke(inp, "getPossibleInputs");
                                    if (poss instanceof Object[] pArr && pArr.length > 0) {
                                        Object w = ReflectUtil.invoke(pArr[0], "what");
                                        String inId = w != null ? ReflectUtil.asString(ReflectUtil.invoke(w, "getId")) : null;
                                        if (inId != null) deps.add(inId);
                                    }
                                }
                            }
                        }
                    }
                }
                outputToPatterns.put(key, patList);

                // Duplicate/conflicting pattern detection
                if (patList.size() > 1 && conflicts.size() < limit) {
                    if (searchLc == null || matches(outId, outName, searchLc)) {
                        JsonObject conf = serializeAeKey(bridge, key);
                        conf.addProperty("pattern_count", patList.size());
                        JsonArray pArr = new JsonArray();
                        for (Object pat : patList) {
                            JsonObject po = serializePattern(bridge, pat);
                            Object provs = ReflectUtil.invoke(crafting, "getProviders", pat);
                            JsonArray locs = new JsonArray();
                            if (provs instanceof Iterable<?> provIt) {
                                for (Object prov : provIt) {
                                    locs.add(shortProviderLoc(prov));
                                }
                            }
                            po.add("providers", locs);
                            pArr.add(po);
                        }
                        conf.add("patterns", pArr);
                        conflicts.add(conf);
                    }
                }
            }
        }

        // Provider health audit
        JsonArray providerIssues = new JsonArray();
        int offlineProviders = 0, busyProviders = 0, lockedProviders = 0;
        for (Object prov : uniqueProviders) {
            JsonObject pd = inspectProvider(bridge, prov, false, false, null, null, null);
            boolean active = !pd.has("node_active") || pd.get("node_active").getAsBoolean();
            boolean busy = pd.has("busy") && pd.get("busy").getAsBoolean();
            boolean locked = pd.has("crafting_locked_reason")
                    && !"NONE".equalsIgnoreCase(pd.get("crafting_locked_reason").getAsString());
            boolean retNonEmpty = pd.has("return_inv_non_empty") && pd.get("return_inv_non_empty").getAsBoolean();
            if (!active) offlineProviders++;
            if (busy) busyProviders++;
            if (locked) lockedProviders++;
            if ((!active || busy || locked || retNonEmpty) && providerIssues.size() < limit) {
                providerIssues.add(pd);
            }
        }

        // Bounded DFS cycle detection across craftables
        JsonArray cycles = detectPatternCycles(dependencyGraph, maxDepth, limit);

        JsonObject summary = new JsonObject();
        summary.addProperty("craftable_outputs", outputToPatterns.size());
        summary.addProperty("total_unique_patterns", uniquePatterns.size());
        summary.addProperty("crafting_patterns", craftingPatternCount);
        summary.addProperty("processing_patterns", processingPatternCount);
        summary.addProperty("other_patterns", otherPatternCount);
        summary.addProperty("unique_providers", uniqueProviders.size());
        summary.addProperty("offline_providers", offlineProviders);
        summary.addProperty("busy_providers", busyProviders);
        summary.addProperty("locked_providers", lockedProviders);
        summary.addProperty("duplicate_output_conflicts", conflicts.size());
        summary.addProperty("detected_cycles", cycles.size());
        summary.addProperty("invalid_patterns", invalidPatterns.size());

        JsonObject out = new JsonObject();
        out.add("summary", summary);
        out.add("duplicate_output_conflicts", conflicts);
        out.add("cycles", cycles);
        out.add("provider_issues", providerIssues);
        if (invalidPatterns.size() > 0) out.add("invalid_patterns", invalidPatterns);

        // Optional target recipe dependency DAG & missing sub-pattern trace
        if (target != null && !target.isBlank()) {
            Object targetKey = resolveAeKey(bridge, grid, target);
            if (targetKey == null) {
                JsonObject ta = new JsonObject();
                ta.addProperty("found", false);
                ta.addProperty("error", "Could not resolve AE2 key for target: " + target);
                out.add("target_analysis", ta);
            } else {
                out.add("target_analysis", traceTargetDependencies(bridge, crafting, cachedInv, targetKey, maxDepth, limit));
            }
        }

        return out;
    }

    private JsonArray detectPatternCycles(Map<String, Set<String>> graph, int maxDepth, int limit) {
        JsonArray cycles = new JsonArray();
        Set<String> visitedGlobal = new HashSet<>();
        Set<String> recordedSignatures = new HashSet<>();

        for (String start : graph.keySet()) {
            if (cycles.size() >= limit) break;
            if (visitedGlobal.contains(start)) continue;

            // Iterative/recursive bounded DFS
            List<String> path = new ArrayList<>();
            Set<String> inStack = new HashSet<>();
            dfsCycles(start, graph, visitedGlobal, inStack, path, maxDepth, limit, recordedSignatures, cycles);
        }
        return cycles;
    }

    private void dfsCycles(
            String node,
            Map<String, Set<String>> graph,
            Set<String> visitedGlobal,
            Set<String> inStack,
            List<String> path,
            int maxDepth,
            int limit,
            Set<String> recordedSignatures,
            JsonArray cycles
    ) {
        if (cycles.size() >= limit || path.size() > maxDepth) return;
        visitedGlobal.add(node);
        inStack.add(node);
        path.add(node);

        Set<String> deps = graph.get(node);
        if (deps != null) {
            for (String next : deps) {
                if (cycles.size() >= limit) break;
                if (!graph.containsKey(next)) continue; // raw material, not craftable
                if (inStack.contains(next)) {
                    int idx = path.indexOf(next);
                    if (idx >= 0) {
                        List<String> cyc = new ArrayList<>(path.subList(idx, path.size()));
                        List<String> sorted = new ArrayList<>(cyc);
                        Collections.sort(sorted);
                        String sig = String.join("->", sorted);
                        if (recordedSignatures.add(sig)) {
                            JsonArray arr = new JsonArray();
                            for (String s : cyc) arr.add(s);
                            arr.add(next);
                            JsonObject co = new JsonObject();
                            co.add("loop", arr);
                            co.addProperty("length", cyc.size());
                            cycles.add(co);
                        }
                    }
                } else if (!visitedGlobal.contains(next)) {
                    dfsCycles(next, graph, visitedGlobal, inStack, path, maxDepth, limit, recordedSignatures, cycles);
                }
            }
        }

        path.remove(path.size() - 1);
        inStack.remove(node);
    }

    private JsonObject traceTargetDependencies(
            GameBridge bridge,
            Object crafting,
            Object cachedInv,
            Object targetKey,
            int maxDepth,
            int limit
    ) {
        JsonObject out = new JsonObject();
        out.add("target", serializeAeKey(bridge, targetKey));

        JsonArray missingSubPatterns = new JsonArray();
        JsonArray ambiguousNodes = new JsonArray();
        Set<String> seenMissing = new HashSet<>();
        Set<String> seenAmbiguous = new HashSet<>();
        Set<String> ancestors = new HashSet<>();
        int[] visitedCount = new int[]{0};

        JsonObject tree = buildDependencyNode(bridge, crafting, cachedInv, targetKey, 0, maxDepth,
                ancestors, missingSubPatterns, seenMissing, ambiguousNodes, seenAmbiguous, visitedCount, limit * 4);
        out.add("dependency_tree", tree);
        out.addProperty("nodes_expanded", visitedCount[0]);
        out.add("missing_or_unstocked_leaves", missingSubPatterns);
        out.add("multi_pattern_ambiguities", ambiguousNodes);
        return out;
    }

    private JsonObject buildDependencyNode(
            GameBridge bridge,
            Object crafting,
            Object cachedInv,
            Object key,
            int depth,
            int maxDepth,
            Set<String> ancestors,
            JsonArray missingLeaves,
            Set<String> seenMissing,
            JsonArray ambiguousNodes,
            Set<String> seenAmbiguous,
            int[] visitedCount,
            int maxNodes
    ) {
        JsonObject node = serializeAeKey(bridge, key);
        String id = ReflectUtil.asString(ReflectUtil.invoke(key, "getId"));
        long stored = cachedInv != null ? ReflectUtil.asLong(ReflectUtil.invoke(cachedInv, "get", key), 0L) : 0L;
        node.addProperty("stored", stored);
        visitedCount[0]++;

        if (id != null && ancestors.contains(id)) {
            node.addProperty("cycle_detected", true);
            return node;
        }
        if (depth >= maxDepth || visitedCount[0] > maxNodes) {
            node.addProperty("truncated", true);
            return node;
        }

        Object pats = ReflectUtil.invoke(crafting, "getCraftingFor", key);
        List<Object> patList = new ArrayList<>();
        if (pats instanceof Iterable<?> it) {
            for (Object p : it) patList.add(p);
        }
        node.addProperty("craftable", !patList.isEmpty());
        node.addProperty("pattern_count", patList.size());

        if (patList.isEmpty()) {
            if (stored <= 0 && id != null && seenMissing.add(id)) {
                JsonObject m = serializeAeKey(bridge, key);
                m.addProperty("stored", stored);
                m.addProperty("reason", "Not craftable and 0 in ME storage");
                missingLeaves.add(m);
            }
            return node;
        }

        if (patList.size() > 1 && id != null && seenAmbiguous.add(id)) {
            JsonObject amb = serializeAeKey(bridge, key);
            amb.addProperty("pattern_count", patList.size());
            ambiguousNodes.add(amb);
        }

        // Expand primary pattern
        Object pat = patList.get(0);
        node.addProperty("pattern_type", pat.getClass().getSimpleName());
        Object provs = ReflectUtil.invoke(crafting, "getProviders", pat);
        JsonArray provLocs = new JsonArray();
        if (provs instanceof Iterable<?> pIt) {
            for (Object prov : pIt) provLocs.add(shortProviderLoc(prov));
        }
        node.add("providers", provLocs);

        if (id != null) ancestors.add(id);
        JsonArray children = new JsonArray();
        Object inputs = ReflectUtil.invoke(pat, "getInputs");
        if (inputs instanceof Object[] inArr) {
            for (Object inp : inArr) {
                long mult = ReflectUtil.asLong(ReflectUtil.invoke(inp, "getMultiplier"), 1L);
                Object possible = ReflectUtil.invoke(inp, "getPossibleInputs");
                if (possible instanceof Object[] possArr && possArr.length > 0) {
                    Object w = ReflectUtil.invoke(possArr[0], "what");
                    long perCraft = ReflectUtil.asLong(ReflectUtil.invoke(possArr[0], "amount"), 1L) * mult;
                    if (w != null) {
                        JsonObject child = buildDependencyNode(bridge, crafting, cachedInv, w, depth + 1, maxDepth,
                                ancestors, missingLeaves, seenMissing, ambiguousNodes, seenAmbiguous, visitedCount, maxNodes);
                        child.addProperty("required_per_craft", perCraft);
                        children.add(child);
                    }
                }
            }
        }
        if (id != null) ancestors.remove(id);
        node.add("inputs", children);
        return node;
    }

    private JsonObject shortProviderLoc(Object provider) {
        JsonObject o = new JsonObject();
        o.addProperty("class", provider.getClass().getSimpleName());
        Object logic = ReflectUtil.invoke(provider, "getLogic");
        if (logic == null) logic = provider;
        Object host = ReflectUtil.getField(logic, "host");
        Object be = host != null ? ReflectUtil.invoke(host, "getBlockEntity") : null;
        if (be == null && ReflectUtil.invoke(provider, "getBlockPos") != null) be = provider;
        if (be != null) {
            Object bp = ReflectUtil.invoke(be, "getBlockPos");
            if (bp != null) {
                o.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getX"), 0));
                o.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getY"), 0));
                o.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(bp, "getZ"), 0));
            }
        }
        return o;
    }

    // ==================== Craft Confirm & Serialization Helpers ====================

    private JsonObject readOpenCraftConfirmPlan(GameBridge bridge) {
        JsonObject res = tryReadOpenCraftConfirmPlan(bridge);
        if (res == null) {
            throw new IllegalStateException("No AE2 CraftConfirmMenu with a calculated CraftingPlanSummary is currently open.");
        }
        return res;
    }

    private JsonObject tryReadOpenCraftConfirmPlan(GameBridge bridge) {
        Object menu = bridge.getCurrentMenuObject();
        Class<?> ccm = ReflectUtil.findClass(CRAFT_CONFIRM_MENU);
        if (menu == null || ccm == null || !ccm.isInstance(menu)) return null;
        Object summary = ReflectUtil.invoke(menu, "getPlan");
        if (summary == null) return null;

        JsonObject out = new JsonObject();
        out.addProperty("source", "open_craft_confirm_menu");
        out.addProperty("bytes", ReflectUtil.asLong(ReflectUtil.invoke(summary, "getUsedBytes"), 0));
        out.addProperty("simulation", ReflectUtil.asBoolean(ReflectUtil.invoke(summary, "isSimulation"), false));
        out.addProperty("no_cpu", ReflectUtil.asBoolean(ReflectUtil.invoke(menu, "hasNoCPU"), false));
        out.addProperty("selected_cpu_bytes", ReflectUtil.asLong(ReflectUtil.invoke(menu, "getCpuAvailableBytes"), 0));
        out.addProperty("selected_cpu_coprocessors", ReflectUtil.asInt(ReflectUtil.invoke(menu, "getCpuCoProcessors"), 0));
        Object cpuNameComp = ReflectUtil.invoke(menu, "getName");
        if (cpuNameComp != null) out.addProperty("selected_cpu_name", bridge.extractTextFromComponent(cpuNameComp));

        JsonArray entries = new JsonArray();
        Object entryList = ReflectUtil.invoke(summary, "getEntries");
        if (entryList instanceof Iterable<?> it) {
            for (Object e : it) {
                Object key = ReflectUtil.invoke(e, "getWhat");
                JsonObject eObj = serializeAeKey(bridge, key);
                eObj.addProperty("stored_amount", ReflectUtil.asLong(ReflectUtil.invoke(e, "getStoredAmount"), 0));
                eObj.addProperty("craft_amount", ReflectUtil.asLong(ReflectUtil.invoke(e, "getCraftAmount"), 0));
                eObj.addProperty("missing_amount", ReflectUtil.asLong(ReflectUtil.invoke(e, "getMissingAmount"), 0));
                entries.add(eObj);
            }
        }
        out.add("entries", entries);
        return out;
    }

    private JsonObject serializeCraftingPlan(GameBridge bridge, Object plan, Object grid) {
        JsonObject out = new JsonObject();
        out.addProperty("source", "live_simulation");
        long bytes = ReflectUtil.asLong(ReflectUtil.invoke(plan, "bytes"), 0L);
        out.addProperty("bytes", bytes);
        out.addProperty("simulation", ReflectUtil.asBoolean(ReflectUtil.invoke(plan, "simulation"), false));
        out.addProperty("multiple_paths", ReflectUtil.asBoolean(ReflectUtil.invoke(plan, "multiplePaths"), false));

        Object finalOut = ReflectUtil.invoke(plan, "finalOutput");
        if (finalOut != null) {
            out.add("final_output", serializeGenericStack(bridge, finalOut));
        }

        out.add("used_items", serializeKeyCounter(bridge, ReflectUtil.invoke(plan, "usedItems")));
        out.add("emitted_items", serializeKeyCounter(bridge, ReflectUtil.invoke(plan, "emittedItems")));
        out.add("missing_items", serializeKeyCounter(bridge, ReflectUtil.invoke(plan, "missingItems")));

        JsonArray patArr = new JsonArray();
        Object patTimes = ReflectUtil.invoke(plan, "patternTimes");
        if (patTimes instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                JsonObject pObj = new JsonObject();
                Object primary = ReflectUtil.invoke(entry.getKey(), "getPrimaryOutput");
                if (primary != null) pObj.add("primary_output", serializeGenericStack(bridge, primary));
                pObj.addProperty("crafts", ReflectUtil.asLong(entry.getValue(), 0L));
                patArr.add(pObj);
            }
        }
        out.add("patterns_used", patArr);

        // NeoECO structured planner diagnostics (if plan came from NeoECO)
        Object ecoResult = ReflectUtil.invoke(plan, "neoecoae$getPlanningResult");
        if (ecoResult == null && ReflectUtil.findClass(NEOECO_RESULT_REGISTRY) != null) {
            ecoResult = ReflectUtil.invokeStatic(NEOECO_RESULT_REGISTRY, "findExact", plan);
        }
        if (ecoResult != null) {
            JsonObject ecoDiag = new JsonObject();
            Object status = ReflectUtil.getField(ecoResult, "status");
            if (status != null) ecoDiag.addProperty("status", status.toString());
            ecoDiag.addProperty("lite_crafting_mode", ReflectUtil.asBoolean(ReflectUtil.getField(ecoResult, "liteCraftingMode"), false));
            long calcNs = ReflectUtil.asLong(ReflectUtil.getField(ecoResult, "calculationNanos"), -1L);
            if (calcNs >= 0) ecoDiag.addProperty("eco_calculation_ms", Math.round(calcNs / 10000.0) / 100.0);
            Object theoBytes = ReflectUtil.getField(ecoResult, "theoreticalBytes");
            if (theoBytes != null) ecoDiag.addProperty("theoretical_bytes", theoBytes.toString());
            Object execReq = ReflectUtil.getField(ecoResult, "executionRequirement");
            if (execReq != null) ecoDiag.addProperty("execution_requirement", execReq.toString());
            Object execErr = ReflectUtil.getField(ecoResult, "executionPlanError");
            if (execErr != null) ecoDiag.addProperty("execution_plan_error", execErr.toString());
            Object cycles = ReflectUtil.getField(ecoResult, "cycles");
            if (cycles instanceof Collection<?> col) ecoDiag.addProperty("cycle_count", col.size());
            out.add("neoeco_diagnostics", ecoDiag);
        }

        // Compatible free CPUs
        if (grid != null) {
            Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
            Object cpus = crafting != null ? ReflectUtil.invoke(crafting, "getCpus") : null;
            JsonArray compatCpus = new JsonArray();
            int idx = 0;
            if (cpus instanceof Iterable<?> it) {
                for (Object cpu : it) {
                    boolean busy = ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false);
                    long avail = ReflectUtil.asLong(ReflectUtil.invoke(cpu, "getAvailableStorage"), 0L);
                    if (!busy && avail >= bytes) {
                        compatCpus.add(serializeCpu(bridge, cpu, idx));
                    }
                    idx++;
                }
            }
            out.addProperty("has_compatible_free_cpu", compatCpus.size() > 0);
            out.add("compatible_free_cpus", compatCpus);
        }
        return out;
    }

    private Object resolveAeKey(GameBridge bridge, Object grid, String target) {
        String needle = target.trim().toLowerCase(Locale.ROOT);
        Object crafting = ReflectUtil.invoke(grid, "getCraftingService");
        Object filterNone = ReflectUtil.getStaticField(AE_KEY_FILTER, "NONE");

        // 1. Exact ID match in craftables
        Object craftables = (crafting != null && filterNone != null) ? ReflectUtil.invoke(crafting, "getCraftables", filterNone) : null;
        Object partialMatch = null;
        if (craftables instanceof Iterable<?> keys) {
            for (Object k : keys) {
                String id = ReflectUtil.asString(ReflectUtil.invoke(k, "getId"));
                String name = getAeKeyDisplayName(bridge, k);
                if (id != null && id.equalsIgnoreCase(needle)) return k;
                if (partialMatch == null && ((id != null && id.toLowerCase(Locale.ROOT).contains(needle))
                        || (name != null && name.toLowerCase(Locale.ROOT).contains(needle)))) {
                    partialMatch = k;
                }
            }
        }
        if (partialMatch != null) return partialMatch;

        // 2. Fallback: construct AEItemKey from item registry ID
        Object itemStack = bridge.resolveItemStackById(target, 1);
        if (itemStack != null) {
            Object aeItemKey = ReflectUtil.invokeStatic(AE_ITEM_KEY, "of", itemStack);
            if (aeItemKey != null) return aeItemKey;
        }
        return null;
    }

    private Object selectCpu(GameBridge bridge, Object crafting, String cpuName, Integer cpuIndex, boolean requireBusy) {
        Object cpus = ReflectUtil.invoke(crafting, "getCpus");
        if (!(cpus instanceof Iterable<?> it)) return null;
        int idx = 0;
        for (Object cpu : it) {
            boolean busy = ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false);
            if (requireBusy && !busy) {
                idx++;
                continue;
            }
            if (cpuIndex != null && idx == cpuIndex) return cpu;
            if (cpuName != null && !cpuName.isBlank()) {
                Object nameComp = ReflectUtil.invoke(cpu, "getName");
                String name = nameComp != null ? bridge.extractTextFromComponent(nameComp) : "";
                if (name.equalsIgnoreCase(cpuName.trim()) || name.toLowerCase(Locale.ROOT).contains(cpuName.trim().toLowerCase(Locale.ROOT))) {
                    return cpu;
                }
            }
            idx++;
        }
        return null;
    }

    private JsonObject serializeCpu(GameBridge bridge, Object cpu, int index) {
        JsonObject o = new JsonObject();
        if (index >= 0) o.addProperty("index", index);
        Object nameComp = ReflectUtil.invoke(cpu, "getName");
        o.addProperty("name", nameComp != null ? bridge.extractTextFromComponent(nameComp) : "CPU #" + index);
        boolean busy = ReflectUtil.asBoolean(ReflectUtil.invoke(cpu, "isBusy"), false);
        o.addProperty("busy", busy);
        o.addProperty("available_storage_bytes", ReflectUtil.asLong(ReflectUtil.invoke(cpu, "getAvailableStorage"), 0L));
        o.addProperty("co_processors", ReflectUtil.asInt(ReflectUtil.invoke(cpu, "getCoProcessors"), 0));
        Object selMode = ReflectUtil.invoke(cpu, "getSelectionMode");
        if (selMode != null) o.addProperty("selection_mode", selMode.toString());
        Object jobStatus = ReflectUtil.invoke(cpu, "getJobStatus");
        if (jobStatus != null) {
            JsonObject j = new JsonObject();
            Object craftingStack = ReflectUtil.invoke(jobStatus, "crafting");
            if (craftingStack != null) j.add("crafting", serializeGenericStack(bridge, craftingStack));
            j.addProperty("total_items", ReflectUtil.asLong(ReflectUtil.invoke(jobStatus, "totalItems"), 0L));
            j.addProperty("progress", ReflectUtil.asLong(ReflectUtil.invoke(jobStatus, "progress"), 0L));
            j.addProperty("elapsed_nanos", ReflectUtil.asLong(ReflectUtil.invoke(jobStatus, "elapsedTimeNanos"), 0L));
            o.add("job", j);
        }
        if (busy) {
            Object logic = ReflectUtil.getField(cpu, "craftingLogic");
            if (logic != null) {
                o.addProperty("cant_store_items", ReflectUtil.asBoolean(ReflectUtil.getField(logic, "cantStoreItems"), false));
                Object job = ReflectUtil.getField(logic, "job");
                if (job != null) {
                    o.addProperty("suspended", ReflectUtil.asBoolean(ReflectUtil.getField(job, "suspended"), false));
                    o.addProperty("remaining_amount", ReflectUtil.asLong(ReflectUtil.getField(job, "remainingAmount"), -1L));
                    Object tasks = ReflectUtil.getField(job, "tasks");
                    if (tasks instanceof Map<?, ?> tm) o.addProperty("pending_tasks_count", tm.size());
                }
            }
        }
        return o;
    }

    private JsonObject serializePattern(GameBridge bridge, Object pattern) {
        JsonObject p = new JsonObject();
        p.addProperty("type", pattern.getClass().getSimpleName());
        Object primary = ReflectUtil.invoke(pattern, "getPrimaryOutput");
        if (primary != null) p.add("primary_output", serializeGenericStack(bridge, primary));

        JsonArray outputs = new JsonArray();
        Object outList = ReflectUtil.invoke(pattern, "getOutputs");
        if (outList instanceof Iterable<?> it) {
            for (Object gs : it) outputs.add(serializeGenericStack(bridge, gs));
        } else if (outList instanceof Object[] arr) {
            for (Object gs : arr) outputs.add(serializeGenericStack(bridge, gs));
        }
        p.add("outputs", outputs);

        JsonArray inputs = new JsonArray();
        Object inArr = ReflectUtil.invoke(pattern, "getInputs");
        if (inArr instanceof Object[] arr) {
            for (Object inp : arr) {
                JsonObject io = new JsonObject();
                io.addProperty("multiplier", ReflectUtil.asLong(ReflectUtil.invoke(inp, "getMultiplier"), 1L));
                Object possible = ReflectUtil.invoke(inp, "getPossibleInputs");
                JsonArray possArr = new JsonArray();
                if (possible instanceof Object[] pArr) {
                    for (Object gs : pArr) possArr.add(serializeGenericStack(bridge, gs));
                }
                io.add("possible", possArr);
                inputs.add(io);
            }
        }
        p.add("inputs", inputs);
        return p;
    }

    private JsonArray serializeKeyCounter(GameBridge bridge, Object keyCounter) {
        JsonArray arr = new JsonArray();
        if (keyCounter instanceof Iterable<?> it) {
            for (Object entry : it) {
                Object key = ReflectUtil.invoke(entry, "getKey");
                long amt = ReflectUtil.asLong(ReflectUtil.invoke(entry, "getLongValue"), 0L);
                if (key == null) continue;
                JsonObject o = serializeAeKey(bridge, key);
                o.addProperty("amount", amt);
                arr.add(o);
            }
        }
        return arr;
    }

    private JsonObject serializeGenericStack(GameBridge bridge, Object genericStack) {
        Object what = ReflectUtil.invoke(genericStack, "what");
        long amount = ReflectUtil.asLong(ReflectUtil.invoke(genericStack, "amount"), 0L);
        JsonObject o = serializeAeKey(bridge, what);
        o.addProperty("amount", amount);
        return o;
    }

    private JsonObject serializeAeKey(GameBridge bridge, Object key) {
        JsonObject o = new JsonObject();
        if (key == null) return o;
        Object id = ReflectUtil.invoke(key, "getId");
        o.addProperty("id", id != null ? id.toString() : "unknown");
        Object type = ReflectUtil.invoke(key, "getType");
        if (type != null) {
            Object typeId = ReflectUtil.invoke(type, "getId");
            o.addProperty("key_type", typeId != null ? typeId.toString() : type.getClass().getSimpleName());
        }
        String name = getAeKeyDisplayName(bridge, key);
        if (name != null) o.addProperty("display_name", name);
        return o;
    }

    private String getAeKeyDisplayName(GameBridge bridge, Object key) {
        Object comp = ReflectUtil.invoke(key, "getDisplayName");
        return comp != null ? bridge.extractTextFromComponent(comp) : null;
    }

    private Object resolveStrategy(String name) {
        Class<?> cls = ReflectUtil.findClass(CALC_STRATEGY);
        if (cls != null && cls.isEnum()) {
            for (Object c : cls.getEnumConstants()) {
                if (c.toString().equalsIgnoreCase(name)) return c;
            }
            return cls.getEnumConstants()[0];
        }
        return null;
    }

    private Object createActionSource(GameBridge bridge) {
        Object player = bridge.getServerPlayerObject();
        if (player != null) {
            Object src = ReflectUtil.invokeStatic(I_ACTION_SOURCE, "ofPlayer", player);
            if (src != null) return src;
        }
        return ReflectUtil.invokeStatic(I_ACTION_SOURCE, "empty");
    }

    private Object createSimRequester(Object actionSource, Object gridNode) {
        Class<?> iface = ReflectUtil.findClass(SIM_REQUESTER);
        if (iface == null) return null;
        return Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[]{iface},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("getActionSource".equals(m)) return actionSource;
                    if ("getGridNode".equals(m)) return gridNode;
                    if ("toString".equals(m)) return "McpAe2SimRequester";
                    if ("hashCode".equals(m)) return System.identityHashCode(proxy);
                    if ("equals".equals(m)) return proxy == (args != null && args.length > 0 ? args[0] : null);
                    return null;
                }
        );
    }

    private boolean matches(String id, String name, String needleLc) {
        if (id != null && id.toLowerCase(Locale.ROOT).contains(needleLc)) return true;
        return name != null && name.toLowerCase(Locale.ROOT).contains(needleLc);
    }
}
