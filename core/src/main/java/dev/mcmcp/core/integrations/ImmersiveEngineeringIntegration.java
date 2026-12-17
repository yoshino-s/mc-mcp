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
import java.util.Map;

/**
 * Conditional integration for Immersive Engineering (沉浸工艺, MC 1.20.x & 1.21.x).
 * Pure reflection — zero hard dependency.
 *
 * Covers:
 * - Multiblocks (both master and dummy blocks via IMultiblockBE.getHelper().getState()):
 *   Arc Furnace, Crusher, Metal Press, Diesel Generator, Refinery, Mixer, Squeezer, Fermenter,
 *   Assembler, Auto Workbench, Excavator, Coke Oven, Blast Furnace, Sheetmetal Tank, Silo, etc.
 * - Singleblock machines & capacitors (FE energy, 6-face IOSideConfig).
 * - Core samples (mineral vein & depletion) and wire connectors / GlobalWireNetwork inspection.
 */
public final class ImmersiveEngineeringIntegration implements ModIntegration {

    private static final String IMULTIBLOCK_BE = "blusunrize.immersiveengineering.api.multiblocks.blocks.logic.IMultiblockBE";
    private static final String GLOBAL_WIRE_NET = "blusunrize.immersiveengineering.api.wires.GlobalWireNetwork";

    @Override public String id() { return "immersiveengineering"; }
    @Override public String displayName() { return "Immersive Engineering (沉浸工艺)"; }
    @Override public List<String> requiredModIds() { return List.of("immersiveengineering"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("immersiveengineering")
                || ReflectUtil.hasClass(IMULTIBLOCK_BE);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "ie_get_block_info",
                "[Immersive Engineering] Inspect any IE multiblock (works on master or any dummy block: Crusher, Arc Furnace, Metal Press, Diesel Generator, Refinery, Squeezer, Fermenter, Mixer, Assembler, Coke Oven, Blast Furnace, Tank, Silo, Excavator), Capacitor (energy & side IO config), Wire Connector/Relay, or Core Sample. Omit coords to inspect open UI or crosshair block.",
                "immersiveengineering",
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

        registry.register(new McpTool(
                "ie_get_wire_network",
                "[Immersive Engineering] Inspect the IE GlobalWireNetwork for a wire connector/relay at (x, y, z) or crosshair, or summarize all local wire networks in the current dimension.",
                "immersiveengineering",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional connector block X coordinate")
                        .intProp("y", "Optional connector block Y coordinate")
                        .intProp("z", "Optional connector block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getWireNetwork(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));

        return List.of("ie_get_block_info", "ie_get_wire_network");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("immersiveengineering")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_immersive_engineering", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_immersive_engineering", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Modern IE Multiblock architecture (IMultiblockBE -> helper -> state)
            Object helper = ReflectUtil.invoke(be, "getHelper");
            if (helper != null) {
                inspectMultiblock(helper, out);
                return out;
            }

            // 2. Capacitor / Singleblock FE storage + sideConfig
            Object energyStorage = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "energyStorage"),
                    ReflectUtil.invoke(be, "getEnergyStorage"));
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energyStorage, "IF/FE");
            if (energyJson != null) out.add("energy", energyJson);

            Object sideConfig = ReflectUtil.getField(be, "sideConfig");
            if (sideConfig instanceof Map<?, ?> map && !map.isEmpty()) {
                JsonObject sc = new JsonObject();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    sc.addProperty(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
                out.add("side_config", sc);
            }

            // 3. Fluid tanks on singleblocks (Cloche, Fluid Pipe/Pump, Bottling, etc.)
            for (String fName : List.of("tank", "fluidTank", "tanks")) {
                Object tObj = ReflectUtil.getField(be, fName);
                if (tObj != null) {
                    JsonArray tanks = extractTanks(tObj);
                    if (tanks.size() > 0) {
                        out.add("fluids", tanks);
                        break;
                    }
                }
            }

            // 4. Wire Connector (ImmersiveConnectableBlockEntity)
            Object connPts = ReflectUtil.invoke(be, "getConnectionPoints");
            if (connPts instanceof Collection<?> pts && !pts.isEmpty()) {
                out.addProperty("is_wire_connector", true);
                out.addProperty("connection_point_count", pts.size());
                Object canConn = ReflectUtil.invoke(be, "canConnect");
                if (canConn instanceof Boolean b) out.addProperty("can_connect", b);
            }

            // 5. Core sample
            if (cls.contains("Coresample")) {
                Object vein = ReflectUtil.getField(be, "vein");
                Object yield = ReflectUtil.getField(be, "yield");
                if (vein != null) out.addProperty("mineral_vein", vein.toString());
                if (yield instanceof Number n) out.addProperty("yield", n.intValue());
            }

            // 6. Common burn/progress/active fields
            Object active = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "isActive"), ReflectUtil.getField(be, "active"));
            if (active instanceof Boolean b) out.addProperty("active", b);
            Object comp = ReflectUtil.invoke(be, "getComparatorInputOverride");
            if (comp instanceof Number n) out.addProperty("comparator_output", n.intValue());

            return out;
        });
    }

    private void inspectMultiblock(Object helper, JsonObject out) {
        out.addProperty("is_multiblock", true);
        Object posInMb = ReflectUtil.invoke(helper, "getPositionInMB");
        if (posInMb != null) out.addProperty("position_in_multiblock", posInMb.toString());
        Object comp = ReflectUtil.invoke(helper, "getComparatorValue");
        if (comp instanceof Number n) out.addProperty("comparator_value", n.intValue());

        Object state = ReflectUtil.invoke(helper, "getState");
        if (state == null) return;
        out.addProperty("multiblock_state_class", state.getClass().getName());

        // Energy
        Object energy = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(state, "getEnergy"),
                ReflectUtil.getField(state, "energy"));
        JsonObject eJson = IntegrationHelper.serializeEnergyStorage(energy, "IF/FE");
        if (eJson != null) out.add("energy", eJson);

        // Active / RS control / burn time / heat
        Object active = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(state, "shouldRenderAsActive"),
                ReflectUtil.invoke(state, "isActive"),
                ReflectUtil.getField(state, "active"));
        if (active instanceof Boolean b) out.addProperty("active", b);

        Object rsState = ReflectUtil.getField(state, "rsState");
        if (rsState != null) {
            JsonObject rs = new JsonObject();
            Object inverted = ReflectUtil.invoke(rsState, "isInverted");
            if (inverted instanceof Boolean b) rs.addProperty("inverted", b);
            out.add("redstone_control", rs);
        }

        for (String numField : List.of("burnTime", "process", "processMax", "lastBurnTime", "temperature", "heat")) {
            Object v = ReflectUtil.getField(state, numField);
            if (v instanceof Number n) out.addProperty(numField, n);
        }

        // Tanks (single tank, tanks wrapper, or tank array)
        Object tanksObj = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(state, "getTanks"),
                ReflectUtil.getField(state, "tanks"),
                ReflectUtil.invoke(state, "getTank"),
                ReflectUtil.getField(state, "tank"));
        if (tanksObj != null) {
            JsonArray tanks = extractTanks(tanksObj);
            if (tanks.size() > 0) out.add("fluids", tanks);
        }

        // MultiblockProcessor / queue
        Object processor = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(state, "getProcessor"),
                ReflectUtil.getField(state, "processor"));
        if (processor != null) {
            out.add("processor", serializeProcessor(processor));
        }

        // Inventory
        Object inv = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(state, "getInventory"),
                ReflectUtil.getField(state, "inventory"));
        if (inv != null) {
            JsonArray items = readInventoryLike(inv);
            if (items.size() > 0) out.add("items", items);
        }
    }

    private JsonObject serializeProcessor(Object proc) {
        JsonObject p = new JsonObject();
        Object qSize = ReflectUtil.invoke(proc, "getQueueSize");
        Object maxQ = ReflectUtil.invoke(proc, "getMaxQueueSize");
        if (qSize instanceof Number n) p.addProperty("queue_size", n.intValue());
        if (maxQ instanceof Number n) p.addProperty("max_queue_size", n.intValue());
        Object queue = ReflectUtil.invoke(proc, "getQueue");
        if (queue instanceof Collection<?> col && !col.isEmpty()) {
            JsonArray processes = new JsonArray();
            for (Object item : col) {
                if (item == null) continue;
                JsonObject po = new JsonObject();
                Object tick = ReflectUtil.getField(item, "processTick");
                Object maxTick = ReflectUtil.getField(item, "maxTicks");
                if (tick instanceof Number t) po.addProperty("tick", t.intValue());
                if (maxTick instanceof Number m) {
                    po.addProperty("max_ticks", m.intValue());
                    if (tick instanceof Number t && m.intValue() > 0) {
                        po.addProperty("percent", Math.round(t.intValue() * 10000.0 / m.intValue()) / 100.0);
                    }
                }
                Object recipeId = ReflectUtil.getField(item, "recipeId");
                if (recipeId != null) po.addProperty("recipe_id", recipeId.toString());
                processes.add(po);
            }
            p.add("active_processes", processes);
        }
        return p;
    }

    private JsonArray extractTanks(Object obj) {
        JsonArray direct = IntegrationHelper.readFluidHandler(obj);
        if (direct.size() > 0) return direct;
        JsonArray arr = new JsonArray();
        if (obj.getClass().isArray()) {
            int len = java.lang.reflect.Array.getLength(obj);
            for (int i = 0; i < Math.min(len, 16); i++) {
                Object el = java.lang.reflect.Array.get(obj, i);
                JsonArray sub = IntegrationHelper.readFluidHandler(el);
                for (int j = 0; j < sub.size(); j++) arr.add(sub.get(j));
            }
            return arr;
        }
        // Wrapper record/class with named tank fields (input1, input2, output, tank, etc.)
        for (String f : List.of("input", "input1", "input2", "output", "tank", "fuel", "biodiesel", "water")) {
            Object sub = ReflectUtil.getField(obj, f);
            if (sub != null) {
                JsonArray subArr = IntegrationHelper.readFluidHandler(sub);
                for (int j = 0; j < subArr.size(); j++) {
                    if (subArr.get(j).isJsonObject()) {
                        subArr.get(j).getAsJsonObject().addProperty("name", f);
                    }
                    arr.add(subArr.get(j));
                }
            }
        }
        return arr;
    }

    private JsonArray readInventoryLike(Object inv) {
        JsonArray arr = new JsonArray();
        int slots = ReflectUtil.asInt(IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(inv, "getSlots"),
                ReflectUtil.invoke(inv, "getContainerSize")), 0);
        for (int i = 0; i < Math.min(slots, 48); i++) {
            Object st = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(inv, "getStackInSlot", new Class<?>[]{int.class}, i),
                    ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i));
            JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
            if (sj != null) {
                sj.addProperty("slot", i);
                arr.add(sj);
            }
        }
        return arr;
    }

    private JsonObject getWireNetwork(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object level = bridge.getServerLevelObject();
            if (level == null) level = bridge.getClientLevelObject();
            if (level == null) throw new IllegalStateException("No level loaded.");

            Class<?> gwnCls = ReflectUtil.findClass(GLOBAL_WIRE_NET);
            if (gwnCls == null) throw new IllegalStateException("GlobalWireNetwork class not found.");
            Class<?> lvlCls = ReflectUtil.findClass("net.minecraft.world.level.Level");
            Object globalNet = ReflectUtil.invokeStatic(gwnCls, "getNetwork", new Class<?>[]{lvlCls}, level);
            if (globalNet == null) throw new IllegalStateException("Unable to access IE GlobalWireNetwork for this level.");

            JsonObject out = new JsonObject();
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be != null && ReflectUtil.hasMethod(be, "getConnectionPoints")) {
                IntegrationHelper.addCommonHeader(be, out);
                Object pts = ReflectUtil.invoke(be, "getConnectionPoints");
                JsonArray netsArr = new JsonArray();
                if (pts instanceof Collection<?> col) {
                    for (Object pt : col) {
                        Object localNet = ReflectUtil.invoke(globalNet, "getNullableLocalNet", pt);
                        if (localNet == null) continue;
                        JsonObject no = new JsonObject();
                        no.addProperty("connection_point", pt.toString());
                        Object conns = ReflectUtil.invoke(localNet, "getConnections", pt);
                        if (conns instanceof Collection<?> cc) {
                            no.addProperty("connections_at_point", cc.size());
                            JsonArray connList = new JsonArray();
                            for (Object c : cc) {
                                JsonObject co = new JsonObject();
                                Object type = ReflectUtil.invoke(c, "getType");
                                if (type != null) co.addProperty("wire_type", type.toString());
                                Object endA = ReflectUtil.getField(c, "endA");
                                Object endB = ReflectUtil.getField(c, "endB");
                                if (endA != null) co.addProperty("end_a", endA.toString());
                                if (endB != null) co.addProperty("end_b", endB.toString());
                                connList.add(co);
                            }
                            no.add("connections", connList);
                        }
                        Object allPts = ReflectUtil.invoke(localNet, "getConnectionPoints");
                        if (allPts instanceof Collection<?> ap) no.addProperty("total_nodes_in_local_net", ap.size());
                        netsArr.add(no);
                    }
                }
                out.add("connector_networks", netsArr);
                return out;
            }

            // Dimension summary
            Object localNets = ReflectUtil.getField(globalNet, "localNets");
            if (localNets instanceof Collection<?> col) {
                out.addProperty("local_network_count", col.size());
                int totalNodes = 0;
                for (Object ln : col) {
                    Object pts = ReflectUtil.invoke(ln, "getConnectionPoints");
                    if (pts instanceof Collection<?> p) totalNodes += p.size();
                }
                out.addProperty("total_connector_nodes", totalNodes);
            }
            return out;
        });
    }
}
