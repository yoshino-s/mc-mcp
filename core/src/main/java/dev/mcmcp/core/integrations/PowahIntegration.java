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
 * Conditional integration for Powah! (MC 1.20.x & 1.21.x).
 * Supports Reactors, Generators (Furnator, Magmator, Thermo, Solar), Energy Cells,
 * Ender Cells/Gates, and Energizing Orbs.
 */
public final class PowahIntegration implements ModIntegration {

    @Override
    public String id() {
        return "powah";
    }

    @Override
    public String displayName() {
        return "Powah!";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("powah");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("powah");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "powah_get_block_info",
                "[Powah!] Inspect a Powah generator, reactor, energy cell, ender cell/gate, or energizing orb (FE stored/capacity/max transfer, generation FE/t, reactor fuel/carbon/redstone/coolant/temp, ender channel, energizing recipe). Omit coords to inspect open UI or crosshair block.",
                "powah",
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
        return List.of("powah_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        java.util.concurrent.Callable<JsonObject> task = () -> {
            Object be = resolveTargetTile(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No Powah BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("powah")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_powah", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_powah", true);
            out.addProperty("class", cls);
            out.addProperty("simple_name", be.getClass().getSimpleName());

            Object pos = ReflectUtil.invoke(be, "getBlockPos");
            if (pos != null) {
                out.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                out.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                out.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
            }

            Object variant = ReflectUtil.invoke(be, "getVariant");
            if (variant != null) out.addProperty("tier", variant.toString());

            Object rsMode = ReflectUtil.invoke(be, "getRedstoneMode");
            if (rsMode != null) out.addProperty("redstone_mode", rsMode.toString());

            Object running = ReflectUtil.invoke(be, "isRunning");
            if (running instanceof Boolean b) out.addProperty("running", b);

            // Powah Energy wrapper
            Object energy = ReflectUtil.invoke(be, "getEnergy");
            if (energy != null) {
                JsonObject eo = new JsonObject();
                long stored = ReflectUtil.asLong(ReflectUtil.invoke(energy, "getEnergyStored"), 0L);
                long cap = ReflectUtil.asLong(ReflectUtil.invoke(energy, "getCapacity"), -1L);
                if (cap < 0) cap = ReflectUtil.asLong(ReflectUtil.invoke(energy, "getMaxEnergyStored"), 0L);
                eo.addProperty("stored_fe", stored);
                eo.addProperty("capacity_fe", cap);
                eo.addProperty("max_extract", ReflectUtil.asLong(ReflectUtil.invoke(energy, "getMaxExtract"), 0L));
                eo.addProperty("max_receive", ReflectUtil.asLong(ReflectUtil.invoke(energy, "getMaxReceive"), 0L));
                if (cap > 0) eo.addProperty("fill_percent", Math.round((stored * 10000.0) / cap) / 100.0);
                out.add("energy", eo);
            }

            Object gen = ReflectUtil.invoke(be, "getGeneration");
            if (gen instanceof Number n) out.addProperty("generation_fe_per_tick", n.longValue());

            // Reactor-specific telemetry
            if (cls.contains("Reactor")) {
                JsonObject reactor = new JsonObject();
                Object core = ReflectUtil.invoke(be, "core");
                Object src = core != null ? core : be;
                Object built = ReflectUtil.invoke(src, "isBuilt");
                if (built instanceof Boolean b) reactor.addProperty("multiblock_built", b);
                Object auto = ReflectUtil.invoke(src, "isGenModeOn");
                if (auto instanceof Boolean b) reactor.addProperty("auto_mode", b);
                Object prod = ReflectUtil.invoke(src, "calcProduction");
                if (prod instanceof Number n) reactor.addProperty("production_fe_per_tick", n.doubleValue());
                addTickerField(reactor, "fuel", ReflectUtil.getField(src, "fuel"));
                addTickerField(reactor, "carbon", ReflectUtil.getField(src, "carbon"));
                addTickerField(reactor, "redstone", ReflectUtil.getField(src, "redstone"));
                addTickerField(reactor, "solid_coolant", ReflectUtil.getField(src, "solidCoolant"));
                addTickerField(reactor, "temperature", ReflectUtil.getField(src, "temp"));
                out.add("reactor", reactor);
            }

            // Ender Cell / Gate channel
            Object channel = ReflectUtil.invoke(be, "getChannel");
            if (channel != null) {
                Object chVal = ReflectUtil.invoke(channel, "get");
                out.addProperty("ender_channel", chVal != null ? String.valueOf(chVal) : channel.toString());
            }

            // Fluid tank (Magmator / Thermo / Reactor coolant)
            Object tank = ReflectUtil.invoke(be, "getTank");
            if (tank != null) {
                JsonObject to = new JsonObject();
                long cap = ReflectUtil.asLong(ReflectUtil.invoke(tank, "getCapacity"), 0L);
                long amount = ReflectUtil.asLong(ReflectUtil.invoke(tank, "getFluidAmount"), 0L);
                to.addProperty("amount_mb", amount);
                to.addProperty("capacity_mb", cap);
                Object fluid = ReflectUtil.invoke(tank, "getFluid");
                if (fluid != null && amount > 0) {
                    Object name = ReflectUtil.invoke(fluid, "getHoverName");
                    if (name == null) name = ReflectUtil.invoke(fluid, "getDisplayName");
                    if (name != null) to.addProperty("display_name", bridge.extractTextFromComponent(name));
                }
                if (cap > 0) to.addProperty("fill_percent", Math.round((amount * 10000.0) / cap) / 100.0);
                out.add("fluid_tank", to);
            }

            // Energizing Orb
            if (cls.contains("EnergizingOrb")) {
                JsonObject orb = new JsonObject();
                Object fill = ReflectUtil.invoke(be, "getFillProgress");
                if (fill instanceof Number n) orb.addProperty("fill_progress", n.doubleValue());
                Object buf = ReflectUtil.invoke(be, "getBuffer");
                if (buf != null) {
                    orb.addProperty("buffered_fe", ReflectUtil.asLong(ReflectUtil.invoke(buf, "getEnergyStored"), 0L));
                    orb.addProperty("required_fe", ReflectUtil.asLong(ReflectUtil.invoke(buf, "getCapacity"), 0L));
                }
                out.add("energizing_orb", orb);
            }

            return out;
        };

        return bridge.hasIntegratedOrDedicatedServer()
                ? bridge.runOnServerThread(task)
                : bridge.runOnMainThread(task);
    }

    private static void addTickerField(JsonObject out, String key, Object ticker) {
        if (ticker == null) return;
        JsonObject o = new JsonObject();
        Object ticks = ReflectUtil.invoke(ticker, "getTicks");
        Object max = ReflectUtil.invoke(ticker, "getMax");
        if (ticks instanceof Number n) o.addProperty("value", n.doubleValue());
        if (max instanceof Number n) o.addProperty("max", n.doubleValue());
        Object per = ReflectUtil.invoke(ticker, "perCent");
        if (per instanceof Number n) o.addProperty("percent", Math.round(n.doubleValue() * 100.0) / 100.0);
        if (o.size() > 0) out.add(key, o);
    }

    private Object resolveTargetTile(GameBridge bridge, Integer x, Integer y, Integer z) {
        if (x != null && y != null && z != null) {
            return bridge.getBlockEntityObject(x, y, z, true);
        }
        Object menu = bridge.getCurrentMenuObject();
        if (menu != null) {
            Object tile = ReflectUtil.getField(menu, "te");
            if (tile == null) tile = ReflectUtil.getField(menu, "tile");
            if (tile == null) tile = ReflectUtil.invoke(menu, "getTile");
            if (tile != null) {
                Object pos = ReflectUtil.invoke(tile, "getBlockPos");
                if (pos != null) {
                    int tx = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
                    int ty = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
                    int tz = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
                    Object serverTile = bridge.getBlockEntityObject(tx, ty, tz, true);
                    if (serverTile != null) return serverTile;
                }
                return tile;
            }
        }
        int[] target = bridge.getTargetedBlockCoords(8.0);
        if (target != null) {
            return bridge.getBlockEntityObject(target[0], target[1], target[2], true);
        }
        return null;
    }
}
