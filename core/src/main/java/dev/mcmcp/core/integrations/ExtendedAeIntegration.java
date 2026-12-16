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
 * Conditional integration for ExtendedAE (EAE, 'extendedae') and ExtendedAE Plus (EAEP, 'extendedae_plus').
 * Inspects ExPatternProviders, Assembler Matrices (including EAEP Upload/SpeedPlus/CrafterPlus/PatternPlus cores),
 * Crystal Assemblers, Circuit Cutters, ExInscribers, ExChargers, ExInterfaces, Oversize Interfaces,
 * Wireless Connectors/Hubs/Transceivers, Entity Tickers, and Network Pattern Controllers.
 */
public final class ExtendedAeIntegration implements ModIntegration {

    @Override
    public String id() {
        return "extendedae";
    }

    @Override
    public String displayName() {
        return "ExtendedAE / ExtendedAE Plus";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("extendedae", "extendedae_plus");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("extendedae") || bridge.isModLoaded("extendedae_plus");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        registry.register(new McpTool(
                "eae_inspect_machine",
                "Inspect an ExtendedAE (EAE) or ExtendedAE Plus (EAEP) machine, Assembler Matrix core, ExPatternProvider, Wireless Connector/Hub/Transceiver, Crystal Assembler, Circuit Cutter, Entity Ticker, or Network Pattern Controller.",
                "extendedae",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional X coordinate (omit to use open GUI or crosshair target)")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> McpToolResult.json(IntegrationHelper.runOnBestThread(bridge, () -> inspectMachine(bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"))))
        ));
        names.add("eae_inspect_machine");

        registry.register(new McpTool(
                "eae_scan_network",
                "Scan an AE2 ME Grid for all ExtendedAE (EAE) and ExtendedAE Plus (EAEP) nodes: ExPatternProviders, Assembler Matrix clusters, Wireless Connectors/Hubs/Transceivers, Entity Tickers, Network Pattern Controllers, and processing machines.",
                "extendedae",
                JsonHelper.objectSchema()
                        .intProp("limit", "Max nodes to list (default 100, max 300)")
                        .intProp("x", "Optional X coordinate of an AE2 node")
                        .intProp("y", "Optional Y coordinate")
                        .intProp("z", "Optional Z coordinate")
                        .build(),
                args -> {
                    int limit = Math.min(300, Math.max(1, JsonHelper.getInt(args, "limit", 100)));
                    return McpToolResult.json(IntegrationHelper.runOnBestThread(bridge, () -> scanNetwork(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            limit)));
                }
        ));
        names.add("eae_scan_network");

        return names;
    }

    private JsonObject inspectMachine(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No ExtendedAE / ExtendedAE Plus BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        if (!cls.contains("extendedae")) {
            throw new IllegalArgumentException("Target BlockEntity is not an ExtendedAE / ExtendedAE Plus block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);
        out.addProperty("addon", cls.contains("extendedae_plus") ? "extendedae_plus" : "extendedae");

        // 1. AE2 Grid Node status
        JsonObject nodeInfo = IntegrationHelper.extractAe2NodeInfo(be);
        if (nodeInfo != null) out.add("ae2_node", nodeInfo);

        // 2. Pattern Provider logic (TileExPatternProvider, etc.)
        Object logic = ReflectUtil.invoke(be, "getLogic");
        if (logic != null && logic.getClass().getName().contains("PatternProviderLogic")) {
            out.add("pattern_provider", IntegrationHelper.inspectPatternProviderLogic(logic));
        }

        // 3. Assembler Matrix cluster (EAE & EAEP Matrix blocks)
        Object cluster = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getCluster"),
                ReflectUtil.getField(be, "cluster"));
        if (cluster != null) {
            JsonObject mc = new JsonObject();
            mc.addProperty("formed", ReflectUtil.asBoolean(ReflectUtil.invoke(be, "isFormed"), true));
            mc.addProperty("cluster_class", cluster.getClass().getSimpleName());
            Object speed = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(cluster, "getSpeedCoreCount"),
                    ReflectUtil.invoke(cluster, "getSpeedCores"),
                    ReflectUtil.getField(cluster, "speed"));
            if (speed instanceof Number n) mc.addProperty("speed_cores", n.intValue());
            Object crafters = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(cluster, "getCrafters"),
                    ReflectUtil.getField(cluster, "crafters"));
            if (crafters instanceof Collection<?> col) mc.addProperty("crafter_cores", col.size());
            Object patterns = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(cluster, "getPatterns"),
                    ReflectUtil.getField(cluster, "patterns"));
            if (patterns instanceof Collection<?> col) mc.addProperty("pattern_cores", col.size());
            Object busy = ReflectUtil.invoke(cluster, "isBusy");
            if (busy instanceof Boolean b) mc.addProperty("busy", b);
            Object available = ReflectUtil.invoke(cluster, "getAvailablePatterns");
            if (available instanceof Collection<?> col) mc.addProperty("total_encoded_patterns", col.size());
            out.add("assembler_matrix", mc);
        }

        // 4. Wireless Connector / Hub / EAEP Wireless Transceiver
        JsonObject wireless = new JsonObject();
        Object freq = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFrequency"),
                ReflectUtil.invoke(be, "getChannel"),
                ReflectUtil.getField(be, "frequency"),
                ReflectUtil.getField(be, "channel"));
        if (freq != null) wireless.addProperty("frequency", freq.toString());
        Object otherPos = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getOtherSide"),
                ReflectUtil.getField(be, "otherSide"));
        if (otherPos != null) wireless.addProperty("linked_pos", otherPos.toString());
        Object isMaster = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isMasterMode"),
                ReflectUtil.invoke(be, "isMaster"),
                ReflectUtil.getField(be, "masterMode"));
        if (isMaster instanceof Boolean b) wireless.addProperty("master_mode", b);
        Object locked = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isLocked"),
                ReflectUtil.getField(be, "locked"));
        if (locked instanceof Boolean b) wireless.addProperty("locked", b);
        Object color = ReflectUtil.invoke(be, "getColor");
        if (color != null) wireless.addProperty("color", color.toString());
        if (wireless.size() > 0) out.add("wireless", wireless);

        // 5. Processing machine progress & energy (Crystal Assembler, Circuit Cutter, ExInscriber, ExCharger, EntityTicker)
        JsonObject proc = new JsonObject();
        Object progress = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getProgress"),
                ReflectUtil.getField(be, "progress"));
        Object maxProgress = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMaxProgress"),
                ReflectUtil.getField(be, "maxProgress"));
        if (progress instanceof Number n) proc.addProperty("progress", n.intValue());
        if (maxProgress instanceof Number n) proc.addProperty("max_progress", n.intValue());
        Object working = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isWorking"),
                ReflectUtil.invoke(be, "isActive"));
        if (working instanceof Boolean b) proc.addProperty("working", b);
        Object aePower = ReflectUtil.invoke(be, "getAECurrentPower");
        Object aeMax = ReflectUtil.invoke(be, "getAEMaxPower");
        if (aePower instanceof Number p && aeMax instanceof Number m) {
            proc.addProperty("stored_ae", p.doubleValue());
            proc.addProperty("max_ae", m.doubleValue());
        }
        // EAEP Entity Ticker extras
        Object multiplier = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMultiplier"),
                ReflectUtil.invoke(be, "getSpeedMultiplier"),
                ReflectUtil.getField(be, "multiplier"));
        if (multiplier instanceof Number n) proc.addProperty("tick_multiplier", n.intValue());
        Object energyCost = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getEnergyCost"),
                ReflectUtil.invoke(be, "getPowerUsage"));
        if (energyCost instanceof Number n) proc.addProperty("energy_cost", n.doubleValue());
        if (proc.size() > 0) out.add("machine", proc);

        // 6. Fluid tanks if present (Crystal Assembler / Caner / Ingredient Buffer)
        Object tank = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getTank"),
                ReflectUtil.invoke(be, "getFluidHandler"),
                ReflectUtil.getField(be, "tank"));
        if (tank != null) {
            JsonArray tanks = IntegrationHelper.readFluidHandler(tank);
            if (tanks.size() > 0) out.add("fluid_tanks", tanks);
        }

        // 7. Upgrades
        Object upgrades = ReflectUtil.invoke(be, "getUpgrades");
        if (upgrades instanceof Iterable<?> it) {
            JsonArray upArr = new JsonArray();
            for (Object st : it) {
                JsonObject s = IntegrationHelper.serializeItemStackSimple(st);
                if (s != null) upArr.add(s);
            }
            if (upArr.size() > 0) out.add("upgrades", upArr);
        }

        return out;
    }

    private JsonObject scanNetwork(GameBridge bridge, Integer x, Integer y, Integer z, int limit) {
        Object grid = IntegrationHelper.locateAe2Grid(bridge, x, y, z, 16);
        if (grid == null) {
            throw new IllegalStateException("No AE2 ME Grid found near player or at specified coordinates.");
        }
        Object nodes = ReflectUtil.invoke(grid, "getNodes");
        JsonArray found = new JsonArray();
        int totalMatched = 0;
        int eaeCount = 0;
        int eaepCount = 0;

        if (nodes instanceof Iterable<?> it) {
            for (Object node : it) {
                Object owner = ReflectUtil.invoke(node, "getOwner");
                if (owner == null) continue;
                String cls = owner.getClass().getName();
                if (!cls.contains("extendedae")) continue;
                totalMatched++;
                boolean isEaep = cls.contains("extendedae_plus");
                if (isEaep) eaepCount++;
                else eaeCount++;

                if (found.size() < limit) {
                    JsonObject o = new JsonObject();
                    o.addProperty("addon", isEaep ? "extendedae_plus" : "extendedae");
                    o.addProperty("type", owner.getClass().getSimpleName());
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
                    found.add(o);
                }
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("total_matched", totalMatched);
        out.addProperty("extendedae_nodes", eaeCount);
        out.addProperty("extendedae_plus_nodes", eaepCount);
        out.addProperty("returned", found.size());
        out.add("nodes", found);
        return out;
    }
}
