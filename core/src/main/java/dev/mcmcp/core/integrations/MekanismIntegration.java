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
 * Conditional integration for Mekanism (MC 1.20.x & 1.21.x).
 * Supports energy containers (Joule + FE), fluid tanks, chemical/gas/infusion/pigment/slurry tanks,
 * upgrades, side config, redstone mode, recipe progress, and multiblock telemetry.
 */
public final class MekanismIntegration implements ModIntegration {

    @Override
    public String id() {
        return "mekanism";
    }

    @Override
    public String displayName() {
        return "Mekanism";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("mekanism");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("mekanism")
                && (ReflectUtil.hasClass("mekanism.common.tile.base.TileEntityMekanism")
                || ReflectUtil.hasClass("mekanism.api.energy.IMekanismStrictEnergyHandler"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mek_get_machine_info",
                "[Mekanism] Inspect a Mekanism machine, generator, storage, or multiblock (energy J/FE, fluid tanks, chemical/gas/infusion/slurry tanks, upgrades, side config, redstone control, recipe progress, multiblock stats). Omit coords to inspect the currently open Mekanism UI or crosshair block.",
                "mekanism",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getMachineInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("mek_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        java.util.concurrent.Callable<JsonObject> task = () -> {
            Object be = resolveTargetTile(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No Mekanism BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("mekanism")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_mekanism", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_mekanism", true);
            out.addProperty("class", cls);
            out.addProperty("simple_name", be.getClass().getSimpleName());

            Object pos = ReflectUtil.invoke(be, "getBlockPos");
            if (pos != null) {
                out.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                out.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                out.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
            }

            Object nameComp = ReflectUtil.invoke(be, "getName");
            if (nameComp != null) out.addProperty("display_name", bridge.extractTextFromComponent(nameComp));

            Object active = ReflectUtil.invoke(be, "getActive");
            if (active instanceof Boolean b) out.addProperty("active", b);

            Object redstone = ReflectUtil.invoke(be, "getControlType");
            if (redstone != null) out.addProperty("redstone_mode", redstone.toString());

            Object security = ReflectUtil.invoke(be, "getSecurityMode");
            if (security != null) out.addProperty("security_mode", security.toString());

            Object direction = ReflectUtil.invoke(be, "getDirection");
            if (direction != null) out.addProperty("facing", direction.toString());

            // Recipe / progress
            Object scaledProg = ReflectUtil.invoke(be, "getScaledProgress");
            if (scaledProg instanceof Number n) out.addProperty("progress_ratio", Math.round(n.doubleValue() * 10000.0) / 10000.0);
            Object ticksReq = ReflectUtil.invoke(be, "getTicksRequired");
            if (ticksReq instanceof Number n) out.addProperty("ticks_required", n.intValue());
            Object progressArr = ReflectUtil.getField(be, "progress");
            if (progressArr instanceof int[] pa && pa.length > 0) {
                JsonArray paJson = new JsonArray();
                for (int p : pa) paJson.add(p);
                out.add("factory_progress", paJson);
            }

            // Energy containers (Mekanism uses Joules; 1 FE = 2.5 Joules)
            JsonArray energyArr = extractEnergyContainers(be);
            if (!energyArr.isEmpty()) out.add("energy_containers", energyArr);

            // Fluid tanks
            JsonArray fluidArr = extractFluidTanks(be);
            if (!fluidArr.isEmpty()) out.add("fluid_tanks", fluidArr);

            // Chemical / Gas / Infusion / Pigment / Slurry tanks (1.21 unified + 1.20 split)
            JsonArray chemArr = new JsonArray();
            appendChemicalTanks(be, "getChemicalTanks", "chemical", chemArr);
            appendChemicalTanks(be, "getGasTanks", "gas", chemArr);
            appendChemicalTanks(be, "getInfusionTanks", "infusion", chemArr);
            appendChemicalTanks(be, "getPigmentTanks", "pigment", chemArr);
            appendChemicalTanks(be, "getSlurryTanks", "slurry", chemArr);
            if (!chemArr.isEmpty()) out.add("chemical_tanks", chemArr);

            // Upgrades
            Object upgComp = ReflectUtil.invoke(be, "getComponent");
            if (upgComp != null) {
                JsonObject upgrades = new JsonObject();
                Object installed = ReflectUtil.invoke(upgComp, "getInstalledTypes");
                if (installed instanceof Iterable<?> types) {
                    for (Object upg : types) {
                        Object count = ReflectUtil.invoke(upgComp, "getUpgrades", upg);
                        upgrades.addProperty(String.valueOf(upg), ReflectUtil.asInt(count, 0));
                    }
                }
                if (upgrades.size() > 0) out.add("upgrades", upgrades);
            }

            // Side configuration
            Object sideCfg = ReflectUtil.invoke(be, "getConfig");
            if (sideCfg != null) {
                Object configMap = ReflectUtil.getField(sideCfg, "configInfo");
                if (configMap instanceof Map<?, ?> map && !map.isEmpty()) {
                    JsonObject cfgJson = new JsonObject();
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        Object info = entry.getValue();
                        Object sideMap = ReflectUtil.getField(info, "config");
                        if (sideMap instanceof Map<?, ?> sm) {
                            JsonObject sideObj = new JsonObject();
                            for (Map.Entry<?, ?> se : sm.entrySet()) {
                                sideObj.addProperty(String.valueOf(se.getKey()), String.valueOf(se.getValue()));
                            }
                            cfgJson.add(String.valueOf(entry.getKey()), sideObj);
                        }
                    }
                    if (cfgJson.size() > 0) out.add("side_config", cfgJson);
                }
            }

            // Multiblock telemetry (Reactor, Turbine, Boiler, SPS, Induction Matrix, Dynamic Tank)
            Object mb = ReflectUtil.invoke(be, "getMultiblock");
            if (mb != null) {
                JsonObject mbObj = new JsonObject();
                mbObj.addProperty("class", mb.getClass().getSimpleName());
                boolean formed = ReflectUtil.asBoolean(ReflectUtil.invoke(mb, "isFormed"), false);
                mbObj.addProperty("formed", formed);
                if (formed) {
                    putIfNumber(mbObj, "width", ReflectUtil.invoke(mb, "width"));
                    putIfNumber(mbObj, "height", ReflectUtil.invoke(mb, "height"));
                    putIfNumber(mbObj, "length", ReflectUtil.invoke(mb, "length"));
                    putIfNumber(mbObj, "temperature", ReflectUtil.invoke(mb, "getTotalTemperature"));
                    putIfNumber(mbObj, "burn_rate", ReflectUtil.invoke(mb, "getLastBurnRate"));
                    putIfNumber(mbObj, "rate_limit", ReflectUtil.invoke(mb, "rateLimit"));
                    putIfNumber(mbObj, "production_rate", ReflectUtil.invoke(mb, "getProductionRate"));
                    putIfNumber(mbObj, "energy_stored", ReflectUtil.invoke(mb, "getEnergy"));
                    putIfNumber(mbObj, "max_energy", ReflectUtil.invoke(mb, "getMaxEnergy"));
                    putIfNumber(mbObj, "transfer_cap", ReflectUtil.invoke(mb, "getTransferCap"));
                    putIfNumber(mbObj, "damage_percent", ReflectUtil.invoke(mb, "getDamagePercent"));
                    Object mbFluids = extractFluidTanks(mb);
                    if (mbFluids instanceof JsonArray fa && !fa.isEmpty()) mbObj.add("fluid_tanks", fa);
                    JsonArray mbChems = new JsonArray();
                    appendChemicalTanks(mb, "getChemicalTanks", "chemical", mbChems);
                    appendChemicalTanks(mb, "getGasTanks", "gas", mbChems);
                    if (!mbChems.isEmpty()) mbObj.add("chemical_tanks", mbChems);
                }
                out.add("multiblock", mbObj);
            }

            return out;
        };

        return bridge.hasIntegratedOrDedicatedServer()
                ? bridge.runOnServerThread(task)
                : bridge.runOnMainThread(task);
    }

    private Object resolveTargetTile(GameBridge bridge, Integer x, Integer y, Integer z) {
        if (x != null && y != null && z != null) {
            return bridge.getBlockEntityObject(x, y, z, true);
        }
        // Try open menu's backing tile entity first
        Object menu = bridge.getCurrentMenuObject();
        if (menu != null) {
            Object tile = ReflectUtil.invoke(menu, "getTileEntity");
            if (tile == null) tile = ReflectUtil.getField(menu, "tile");
            if (tile != null) {
                // Re-fetch from server level when available for live state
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

    private static JsonArray extractEnergyContainers(Object target) {
        JsonArray arr = new JsonArray();
        Object containers = invokeWithNullSide(target, "getEnergyContainers");
        if (!(containers instanceof Collection<?> list)) return arr;
        int idx = 0;
        for (Object c : list) {
            if (c == null) continue;
            JsonObject o = new JsonObject();
            o.addProperty("index", idx++);
            double energyJ = parseNumeric(ReflectUtil.invoke(c, "getEnergy"));
            double maxJ = parseNumeric(ReflectUtil.invoke(c, "getMaxEnergy"));
            o.addProperty("energy_joules", Math.round(energyJ));
            o.addProperty("max_energy_joules", Math.round(maxJ));
            o.addProperty("energy_fe", Math.round(energyJ / 2.5));
            o.addProperty("max_energy_fe", Math.round(maxJ / 2.5));
            if (maxJ > 0) o.addProperty("fill_percent", Math.round((energyJ / maxJ) * 10000.0) / 100.0);
            arr.add(o);
        }
        return arr;
    }

    private static JsonArray extractFluidTanks(Object target) {
        JsonArray arr = new JsonArray();
        Object tanks = invokeWithNullSide(target, "getFluidTanks");
        if (!(tanks instanceof Collection<?> list)) return arr;
        int idx = 0;
        for (Object t : list) {
            if (t == null) continue;
            JsonObject o = new JsonObject();
            o.addProperty("index", idx++);
            int cap = ReflectUtil.asInt(ReflectUtil.invoke(t, "getCapacity"), 0);
            Object stack = ReflectUtil.invoke(t, "getFluid");
            int amount = ReflectUtil.asInt(ReflectUtil.invoke(stack, "getAmount"), 0);
            boolean empty = amount <= 0 || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), false);
            o.addProperty("empty", empty);
            o.addProperty("amount_mb", amount);
            o.addProperty("capacity_mb", cap);
            if (!empty && stack != null) {
                Object fluid = ReflectUtil.invoke(stack, "getFluid");
                o.addProperty("fluid", describeRegistryObject(fluid));
                Object hover = ReflectUtil.invoke(stack, "getHoverName");
                if (hover == null) hover = ReflectUtil.invoke(stack, "getDisplayName");
                if (hover != null) o.addProperty("display_name", String.valueOf(ReflectUtil.invoke(hover, "getString")));
            }
            if (cap > 0) o.addProperty("fill_percent", Math.round((amount * 10000.0) / cap) / 100.0);
            arr.add(o);
        }
        return arr;
    }

    private static void appendChemicalTanks(Object target, String getter, String category, JsonArray out) {
        Object tanks = invokeWithNullSide(target, getter);
        if (!(tanks instanceof Collection<?> list)) return;
        int idx = 0;
        for (Object t : list) {
            if (t == null) continue;
            JsonObject o = new JsonObject();
            o.addProperty("category", category);
            o.addProperty("index", idx++);
            long cap = ReflectUtil.asLong(ReflectUtil.invoke(t, "getCapacity"), 0L);
            Object stack = ReflectUtil.invoke(t, "getStack");
            long amount = ReflectUtil.asLong(ReflectUtil.invoke(stack, "getAmount"), 0L);
            boolean empty = amount <= 0 || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), false);
            o.addProperty("empty", empty);
            o.addProperty("amount_mb", amount);
            o.addProperty("capacity_mb", cap);
            if (!empty && stack != null) {
                Object regName = ReflectUtil.invoke(stack, "getTypeRegistryName");
                if (regName == null) {
                    Object chem = ReflectUtil.invoke(stack, "getChemical");
                    if (chem == null) chem = ReflectUtil.invoke(stack, "getType");
                    regName = ReflectUtil.invoke(chem, "getRegistryName");
                    if (regName == null && chem != null) regName = chem.toString();
                }
                o.addProperty("chemical", String.valueOf(regName));
                Object comp = ReflectUtil.invoke(stack, "getTextComponent");
                if (comp != null) {
                    Object str = ReflectUtil.invoke(comp, "getString");
                    if (str != null) o.addProperty("display_name", str.toString());
                }
            }
            if (cap > 0) o.addProperty("fill_percent", Math.round((amount * 10000.0) / cap) / 100.0);
            out.add(o);
        }
    }

    private static Object invokeWithNullSide(Object target, String method) {
        // Try 1-arg(Direction null) first, then 0-arg
        for (var m : target.getClass().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == 1) {
                try {
                    return m.invoke(target, new Object[]{null});
                } catch (Throwable ignored) {
                }
            }
        }
        return ReflectUtil.invoke(target, method);
    }

    private static double parseNumeric(Object val) {
        if (val == null) return 0.0;
        if (val instanceof Number n) return n.doubleValue();
        // Mekanism FloatingLong has doubleValue() / longValue()
        Object d = ReflectUtil.invoke(val, "doubleValue");
        if (d instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(val.toString());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private static void putIfNumber(JsonObject o, String key, Object val) {
        if (val == null) return;
        if (val instanceof Number n) {
            o.addProperty(key, n);
        } else {
            Object d = ReflectUtil.invoke(val, "doubleValue");
            if (d instanceof Number n) o.addProperty(key, n.doubleValue());
        }
    }

    private static String describeRegistryObject(Object obj) {
        if (obj == null) return "unknown";
        Object key = ReflectUtil.invoke(obj, "getFluidType");
        String raw = obj.toString();
        if (raw.contains(":")) return raw;
        return key != null ? key.toString() : obj.getClass().getSimpleName();
    }
}
