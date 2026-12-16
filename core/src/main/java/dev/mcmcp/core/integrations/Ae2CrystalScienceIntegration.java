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
 * Conditional integration for AE2 Crystal Science (水晶科技, 'ae2cs').
 * Inspects Crystal Growth Chambers, Crystal Aggregators, Crystal Infusers, Crystal Pulverizers,
 * Circuit Etchers, Resonating Factories, Charged Resonating Generators, Pulse Centrifuges,
 * Entropy Variation Reaction Chambers, Ender Interfaces/Broadcasters, and AE2CS Pattern Providers.
 */
public final class Ae2CrystalScienceIntegration implements ModIntegration {

    @Override
    public String id() {
        return "ae2cs";
    }

    @Override
    public String displayName() {
        return "AE2 Crystal Science (水晶科技)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("ae2cs");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("ae2cs");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "ae2cs_inspect",
                "Inspect an AE2 Crystal Science (水晶科技 / ae2cs) machine, Resonating Factory, Generator, Ender Interface/Broadcaster, or Pattern Provider: AE2 node health, power buffer, machine components (progress, energy, fluids, upgrades, auto-export), and pattern provider state.",
                "ae2cs",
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
        return List.of("ae2cs_inspect");
    }

    private JsonObject inspect(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No AE2 Crystal Science (ae2cs) BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        if (!cls.contains("ae2cs")) {
            throw new IllegalArgumentException("Target BlockEntity is not an AE2 Crystal Science block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);

        // 1. AE2 Grid Node status
        JsonObject nodeInfo = IntegrationHelper.extractAe2NodeInfo(be);
        if (nodeInfo != null) out.add("ae2_node", nodeInfo);

        // 2. AE2 power buffer (AENetworkedSelfPoweredBlockEntity / powered machines)
        Object curAe = ReflectUtil.invoke(be, "getAECurrentPower");
        Object maxAe = ReflectUtil.invoke(be, "getAEMaxPower");
        if (curAe instanceof Number c && maxAe instanceof Number m) {
            JsonObject eo = new JsonObject();
            eo.addProperty("stored_ae", c.doubleValue());
            eo.addProperty("max_ae", m.doubleValue());
            if (m.doubleValue() > 0) eo.addProperty("percent", Math.round(c.doubleValue() * 10000.0 / m.doubleValue()) / 100.0);
            out.add("ae_power", eo);
        }

        // 3. Pattern Provider logic (Simple/Resonating/Mirror/Meteorite Pattern Providers)
        Object logic = ReflectUtil.invoke(be, "getLogic");
        if (logic != null && logic.getClass().getName().contains("PatternProviderLogic")) {
            out.add("pattern_provider", IntegrationHelper.inspectPatternProviderLogic(logic));
        }

        // 4. AE2CS MachineComponentContainer inspection (all modular machines/factories use this!)
        Object compContainer = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMachineComponents"),
                ReflectUtil.getField(be, "machineComponents"));
        if (compContainer != null) {
            JsonArray compArr = new JsonArray();
            Object components = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(compContainer, "getComponents"),
                    ReflectUtil.invoke(compContainer, "getAll"),
                    ReflectUtil.getField(compContainer, "components"));
            Collection<?> col = null;
            if (components instanceof Collection<?> c) col = c;
            else if (components instanceof Map<?, ?> map) col = map.values();

            if (col != null) {
                for (Object comp : col) {
                    if (comp == null) continue;
                    JsonObject co = new JsonObject();
                    co.addProperty("type", comp.getClass().getSimpleName());
                    Object prog = IntegrationHelper.firstNonNull(ReflectUtil.invoke(comp, "getProgress"), ReflectUtil.getField(comp, "progress"));
                    Object maxProg = IntegrationHelper.firstNonNull(ReflectUtil.invoke(comp, "getMaxProgress"), ReflectUtil.getField(comp, "maxProgress"));
                    if (prog instanceof Number n) co.addProperty("progress", n.intValue());
                    if (maxProg instanceof Number n) co.addProperty("max_progress", n.intValue());
                    Object active = IntegrationHelper.firstNonNull(ReflectUtil.invoke(comp, "isWorking"), ReflectUtil.invoke(comp, "isActive"));
                    if (active instanceof Boolean b) co.addProperty("active", b);
                    JsonObject energy = IntegrationHelper.serializeEnergyStorage(comp, "AE");
                    if (energy != null) co.add("energy", energy);
                    Object tank = IntegrationHelper.firstNonNull(ReflectUtil.invoke(comp, "getTank"), ReflectUtil.invoke(comp, "getFluidHandler"));
                    if (tank != null) {
                        JsonArray tanks = IntegrationHelper.readFluidHandler(tank);
                        if (tanks.size() > 0) co.add("fluid_tanks", tanks);
                    }
                    compArr.add(co);
                }
            }
            if (compArr.size() > 0) out.add("machine_components", compArr);
        }

        // 5. Direct progress / generation / frequency fields
        JsonObject stats = new JsonObject();
        Object prog = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getProgress"), ReflectUtil.getField(be, "progress"));
        Object maxProg = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getMaxProgress"), ReflectUtil.getField(be, "maxProgress"));
        if (prog instanceof Number n) stats.addProperty("progress", n.intValue());
        if (maxProg instanceof Number n) stats.addProperty("max_progress", n.intValue());
        Object working = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "isWorking"), ReflectUtil.invoke(be, "isActive"));
        if (working instanceof Boolean b) stats.addProperty("working", b);
        Object genRate = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getPowerGeneration"),
                ReflectUtil.invoke(be, "getGenerationRate"),
                ReflectUtil.invoke(be, "getAePerTick"));
        if (genRate instanceof Number n) stats.addProperty("generation_ae_t", n.doubleValue());
        Object freq = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFrequency"),
                ReflectUtil.getField(be, "frequency"));
        if (freq != null) stats.addProperty("frequency", freq.toString());
        if (stats.size() > 0) out.add("stats", stats);

        // 6. Upgrades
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
}
