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

import java.util.List;
import java.util.Map;

/**
 * Conditional integration for Just Dire Things (JDT) and Just Dyna Things / JDTE extensions.
 * Automatically enabled when 'justdirethings', 'justdynathings', or 'jdte' is loaded.
 * Inspects BaseMachineBE subclasses (breakers, placers, clickers, sensors, collectors,
 * fluid/item/energy transmitters, paradox machines, player accessors, generators),
 * GooBlockBE_Base & Energy Goo blocks, Solar Panels, Functional Anvils, Black Holes,
 * and Fluid Mixers.
 */
public final class JustDireThingsIntegration implements ModIntegration {

    @Override
    public String id() {
        return "justdirethings";
    }

    @Override
    public String displayName() {
        return "Just Dire Things / JDTE";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("justdirethings", "justdynathings", "jdte");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("justdirethings")
                || bridge.isModLoaded("justdynathings")
                || bridge.isModLoaded("jdte");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "jdt_inspect",
                "Inspect a Just Dire Things (JDT) or Just Dyna Things / JDTE machine, generator, goo block, solar panel, anvil, black hole, paradox machine, or transmitter: energy (FE), fluids, tick speed, area bounds, redstone mode, filter settings, goo tier & side conversion timers, and machine inventory.",
                "justdirethings",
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
        return List.of("jdt_inspect");
    }

    private JsonObject inspect(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
        if (be == null) {
            throw new IllegalStateException("No Just Dire Things / JDTE BlockEntity found at coordinates, open GUI, or crosshair.");
        }
        String cls = be.getClass().getName();
        boolean isJdt = cls.contains("justdirethings") || cls.contains("justdynathings") || cls.contains("jdte");
        if (!isJdt) {
            // Check superclass hierarchy in case a third-party JDTE addon extends BaseMachineBE or GooBlockBE_Base
            Class<?> c = be.getClass().getSuperclass();
            while (c != null && c != Object.class) {
                String n = c.getName();
                if (n.contains("justdirethings") || n.contains("justdynathings")) {
                    isJdt = true;
                    break;
                }
                c = c.getSuperclass();
            }
        }
        if (!isJdt) {
            throw new IllegalArgumentException("Target BlockEntity is not a Just Dire Things / JDTE block: " + cls);
        }

        JsonObject out = new JsonObject();
        IntegrationHelper.addCommonHeader(be, out);
        out.addProperty("mod_family", cls.contains("justdynathings") ? "justdynathings"
                : (cls.contains("jdte") ? "jdte" : "justdirethings"));

        // 1. BaseMachineBE common telemetry
        Object tickSpeed = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getTickSpeed"),
                ReflectUtil.getField(be, "tickSpeed"));
        if (tickSpeed instanceof Number n) out.addProperty("tick_speed", n.intValue());

        Object opTicks = ReflectUtil.getField(be, "operationTicks");
        if (opTicks instanceof Number n) out.addProperty("operation_ticks", n.intValue());

        Object dir = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getDirection"),
                ReflectUtil.getField(be, "direction"));
        if (dir != null) out.addProperty("direction", dir.toString());

        Object isRunning = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isRunning"),
                ReflectUtil.invoke(be, "canRun"),
                ReflectUtil.invoke(be, "getCanRun"));
        if (isRunning instanceof Boolean b) out.addProperty("running", b);

        // 2. PoweredMachineBE / Energy Storage (FE)
        Object energyStorage = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getEnergyStorage"),
                ReflectUtil.getField(be, "energyStorage"));
        JsonObject energy = IntegrationHelper.serializeEnergyStorage(energyStorage, "FE");
        if (energy == null) {
            Object stored = ReflectUtil.invoke(be, "getEnergyStored");
            Object maxE = ReflectUtil.invoke(be, "getMaxEnergy");
            if (stored instanceof Number s && maxE instanceof Number m) {
                energy = new JsonObject();
                energy.addProperty("stored", s.longValue());
                energy.addProperty("capacity", m.longValue());
                energy.addProperty("unit", "FE");
                if (m.longValue() > 0) energy.addProperty("percent", Math.round(s.longValue() * 10000.0 / m.longValue()) / 100.0);
            }
        }
        if (energy != null) {
            Object stdCost = ReflectUtil.invoke(be, "getStandardEnergyCost");
            if (stdCost instanceof Number n) energy.addProperty("standard_energy_cost_fe", n.intValue());
            Object feRate = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getFeRate"),
                    ReflectUtil.invoke(be, "fePerTick"),
                    ReflectUtil.invoke(be, "getFEPerTick"));
            if (feRate instanceof Number n) energy.addProperty("fe_per_tick", n.intValue());
            out.add("energy", energy);
        }

        // 3. FluidMachineBE / Fluid Tanks
        Object fluidTank = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getFluidTank"),
                ReflectUtil.invoke(be, "getFluidHandler"),
                ReflectUtil.getField(be, "fluidTank"));
        if (fluidTank != null) {
            JsonArray tanks = IntegrationHelper.readFluidHandler(fluidTank);
            if (tanks.size() > 0) out.add("fluid_tanks", tanks);
        }

        // 4. AreaAffectingBE
        Object areaData = ReflectUtil.invoke(be, "getAreaAffectingData");
        if (areaData != null) {
            JsonObject ao = new JsonObject();
            addNumberField(areaData, "xRadius", ao, "x_radius");
            addNumberField(areaData, "yRadius", ao, "y_radius");
            addNumberField(areaData, "zRadius", ao, "z_radius");
            addNumberField(areaData, "xOffset", ao, "x_offset");
            addNumberField(areaData, "yOffset", ao, "y_offset");
            addNumberField(areaData, "zOffset", ao, "z_offset");
            Object renderArea = ReflectUtil.getField(areaData, "renderArea");
            if (renderArea instanceof Boolean b) ao.addProperty("render_area", b);
            if (ao.size() > 0) out.add("area_affecting", ao);
        }

        // 5. RedstoneControlledBE
        Object rsData = ReflectUtil.invoke(be, "getRedstoneControlData");
        if (rsData != null) {
            JsonObject ro = new JsonObject();
            Object mode = ReflectUtil.getField(rsData, "redstoneMode");
            if (mode != null) ro.addProperty("mode", mode.toString());
            Object receiving = ReflectUtil.getField(rsData, "receivingRedstone");
            if (receiving instanceof Boolean b) ro.addProperty("receiving_redstone", b);
            Object pulsed = ReflectUtil.getField(rsData, "pulsed");
            if (pulsed instanceof Boolean b) ro.addProperty("pulsed", b);
            if (ro.size() > 0) out.add("redstone", ro);
        }

        // 6. FilterableBE
        Object filterData = ReflectUtil.invoke(be, "getFilterData");
        if (filterData != null) {
            JsonObject fo = new JsonObject();
            Object allowList = ReflectUtil.getField(filterData, "allowlist");
            if (allowList instanceof Boolean b) fo.addProperty("allowlist", b);
            Object compareNbt = ReflectUtil.getField(filterData, "compareNBT");
            if (compareNbt instanceof Boolean b) fo.addProperty("compare_nbt", b);
            Object blockItemFilter = ReflectUtil.getField(filterData, "blockItemFilter");
            if (blockItemFilter != null) fo.addProperty("block_item_filter", blockItemFilter.toString());
            if (fo.size() > 0) out.add("filter", fo);
        }

        // 7. GooBlockBE_Base & JustDynaThings BaseFEGooBE
        Object tier = ReflectUtil.invoke(be, "getTier");
        Object sidedCounters = ReflectUtil.getField(be, "sidedCounters");
        if (tier instanceof Number n || sidedCounters instanceof Map<?, ?>) {
            JsonObject goo = new JsonObject();
            if (tier instanceof Number tn) goo.addProperty("tier", tn.intValue());
            Object reducer = ReflectUtil.invoke(be, "counterReducer");
            if (reducer instanceof Number rn) goo.addProperty("counter_reducer", rn.intValue());
            Object blockState = ReflectUtil.invoke(be, "getBlockState");
            if (blockState != null) {
                String bsStr = blockState.toString();
                if (bsStr.contains("alive=true")) goo.addProperty("alive", true);
                else if (bsStr.contains("alive=false")) goo.addProperty("alive", false);
            }
            if (sidedCounters instanceof Map<?, ?> scMap) {
                JsonObject sides = new JsonObject();
                Object sidedDurations = ReflectUtil.getField(be, "sidedDurations");
                Map<?, ?> durMap = sidedDurations instanceof Map<?, ?> m ? m : null;
                for (Map.Entry<?, ?> entry : scMap.entrySet()) {
                    int rem = ReflectUtil.asInt(entry.getValue(), -1);
                    if (rem >= 0) {
                        JsonObject s = new JsonObject();
                        s.addProperty("remaining_ticks", rem);
                        if (durMap != null && durMap.containsKey(entry.getKey())) {
                            s.addProperty("duration_ticks", ReflectUtil.asInt(durMap.get(entry.getKey()), -1));
                        }
                        sides.add(entry.getKey().toString(), s);
                    }
                }
                goo.add("active_conversions", sides);
            }
            out.add("goo", goo);
        }

        // 8. JustDynaThings Solar / Anvil / Black Hole / Paradox / Generator extras
        JsonObject extras = new JsonObject();
        Object canSeeSky = ReflectUtil.invoke(be, "canSeeSky");
        if (canSeeSky instanceof Boolean b) extras.addProperty("can_see_sky", b);
        Object isDay = ReflectUtil.invoke(be, "isDay");
        if (isDay instanceof Boolean b) extras.addProperty("is_day", b);
        Object paradoxEnergy = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getParadoxEnergy"),
                ReflectUtil.getField(be, "paradoxEnergy"));
        if (paradoxEnergy instanceof Number n) extras.addProperty("paradox_energy", n.longValue());
        Object burnTime = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getBurnTime"),
                ReflectUtil.getField(be, "burnTime"));
        if (burnTime instanceof Number n) extras.addProperty("burn_time", n.intValue());
        Object maxBurnTime = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMaxBurnTime"),
                ReflectUtil.getField(be, "maxBurnTime"));
        if (maxBurnTime instanceof Number n) extras.addProperty("max_burn_time", n.intValue());
        if (extras.size() > 0) out.add("extras", extras);

        // 9. Machine Inventory (JDT MachineHandler)
        Object handler = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getMachineHandler"),
                ReflectUtil.getField(be, "machineHandler"));
        if (handler != null) {
            Object slotsObj = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(handler, "getSlots"),
                    ReflectUtil.invoke(handler, "size"));
            int slots = ReflectUtil.asInt(slotsObj, 0);
            JsonArray items = new JsonArray();
            for (int i = 0; i < Math.min(slots, 36); i++) {
                Object stack = ReflectUtil.invoke(handler, "getStackInSlot", new Class<?>[]{int.class}, i);
                JsonObject s = IntegrationHelper.serializeItemStackSimple(stack);
                if (s != null) {
                    s.addProperty("slot", i);
                    items.add(s);
                }
            }
            out.addProperty("inventory_slots", slots);
            if (items.size() > 0) out.add("inventory", items);
        }

        return out;
    }

    private static void addNumberField(Object target, String field, JsonObject out, String key) {
        Object val = ReflectUtil.getField(target, field);
        if (val instanceof Number n) {
            if (val instanceof Double || val instanceof Float) out.addProperty(key, n.doubleValue());
            else out.addProperty(key, n.longValue());
        }
    }
}
