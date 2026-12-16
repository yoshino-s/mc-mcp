package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.concurrent.Callable;

/**
 * Shared reflection utilities for conditional tech/magic mod integrations.
 * Keeps target resolution (coords -> open UI -> crosshair) and common serialization consistent.
 */
final class IntegrationHelper {
    private IntegrationHelper() {}

    static JsonObject runOnBestThread(GameBridge bridge, Callable<JsonObject> task) throws Exception {
        return bridge.hasIntegratedOrDedicatedServer()
                ? bridge.runOnServerThread(task)
                : bridge.runOnMainThread(task);
    }

    /**
     * Resolve a target BlockEntity from explicit (x, y, z), open GUI container/menu, or crosshair target.
     */
    static Object resolveTargetBlockEntity(GameBridge bridge, Integer x, Integer y, Integer z) {
        Object level = bridge.getServerLevelObject();
        if (level == null) level = bridge.getClientLevelObject();
        if (level == null) return null;

        if (x != null && y != null && z != null) {
            return getBlockEntityAt(level, x, y, z);
        }

        // Try open UI menu / screen backing block entity first
        Object menu = bridge.getCurrentMenuObject();
        Object be = extractBlockEntityFromHolder(menu);
        if (be != null) {
            Object serverBe = resolveOnLevel(level, be);
            return serverBe != null ? serverBe : be;
        }
        Object screen = bridge.getCurrentScreenObject();
        be = extractBlockEntityFromHolder(screen);
        if (be != null) {
            Object serverBe = resolveOnLevel(level, be);
            return serverBe != null ? serverBe : be;
        }

        // Fallback to crosshair targeted block
        int[] target = bridge.getTargetedBlockCoords(8.0);
        if (target != null) {
            return getBlockEntityAt(level, target[0], target[1], target[2]);
        }
        return null;
    }

    static Object getBlockEntityAt(Object level, int x, int y, int z) {
        Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
        if (bpCls == null) return null;
        try {
            Object pos = bpCls.getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
            return ReflectUtil.invoke(level, "getBlockEntity", new Class<?>[]{bpCls}, pos);
        } catch (Throwable t) {
            return null;
        }
    }

    static Object resolveOnLevel(Object level, Object maybeBe) {
        if (level == null || maybeBe == null) return null;
        Object pos = ReflectUtil.invoke(maybeBe, "getBlockPos");
        if (pos == null) return null;
        Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
        if (bpCls == null) return null;
        return ReflectUtil.invoke(level, "getBlockEntity", new Class<?>[]{bpCls}, pos);
    }

    static Object extractBlockEntityFromHolder(Object holder) {
        if (holder == null) return null;
        for (String method : new String[]{"getBlockEntity", "getTileEntity", "getMachine", "getTile", "getController", "getTarget"}) {
            Object res = ReflectUtil.invoke(holder, method);
            if (isBlockEntity(res)) return res;
        }
        for (String field : new String[]{"blockEntity", "tileEntity", "tile", "entity", "machine", "controller", "be", "te"}) {
            Object res = ReflectUtil.getField(holder, field);
            if (isBlockEntity(res)) return res;
        }
        return null;
    }

    static boolean isBlockEntity(Object obj) {
        if (obj == null) return false;
        Class<?> beCls = ReflectUtil.findClass("net.minecraft.world.level.block.entity.BlockEntity");
        return beCls != null && beCls.isInstance(obj);
    }

    static Object[] allDirections() {
        Class<?> dirCls = ReflectUtil.findClass("net.minecraft.core.Direction");
        if (dirCls == null) return new Object[0];
        Object values = ReflectUtil.invokeStatic(dirCls, "values");
        return values instanceof Object[] arr ? arr : new Object[0];
    }

    static void addCommonHeader(Object be, JsonObject out) {
        out.addProperty("class", be.getClass().getName());
        out.addProperty("simple_name", be.getClass().getSimpleName());
        Object pos = ReflectUtil.invoke(be, "getBlockPos");
        if (pos != null) {
            out.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
            out.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
            out.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
        }
    }

    static JsonObject serializeEnergyStorage(Object storage, String unit) {
        if (storage == null) return null;
        Object stored = firstNonNull(
                ReflectUtil.invoke(storage, "getEnergyStored"),
                ReflectUtil.invoke(storage, "getAmount"),
                ReflectUtil.invoke(storage, "getStored"),
                ReflectUtil.invoke(storage, "getOPStored"));
        Object capacity = firstNonNull(
                ReflectUtil.invoke(storage, "getMaxEnergyStored"),
                ReflectUtil.invoke(storage, "getCapacity"),
                ReflectUtil.invoke(storage, "getMaxStored"),
                ReflectUtil.invoke(storage, "getMaxOPStored"));
        if (stored == null && capacity == null) return null;
        long s = ReflectUtil.asLong(stored, 0);
        long c = ReflectUtil.asLong(capacity, 0);
        JsonObject e = new JsonObject();
        e.addProperty("stored", s);
        e.addProperty("capacity", c);
        e.addProperty("unit", unit);
        if (c > 0) e.addProperty("percent", Math.round(s * 10000.0 / c) / 100.0);
        return e;
    }

    static JsonObject serializeFluidStack(Object fluidStack) {
        if (fluidStack == null) return null;
        boolean empty = ReflectUtil.asBoolean(ReflectUtil.invoke(fluidStack, "isEmpty"), false);
        long amt = ReflectUtil.asLong(firstNonNull(
                ReflectUtil.invoke(fluidStack, "getAmount"),
                ReflectUtil.invoke(fluidStack, "getFluidAmount")), 0);
        if (empty || amt <= 0) return null;
        JsonObject f = new JsonObject();
        Object fluid = ReflectUtil.invoke(fluidStack, "getFluid");
        if (fluid != null) {
            f.addProperty("fluid", fluid.toString());
        }
        Object name = ReflectUtil.invoke(fluidStack, "getDisplayName");
        if (name == null) name = ReflectUtil.invoke(fluidStack, "getHoverName");
        if (name != null) {
            Object str = ReflectUtil.invoke(name, "getString");
            f.addProperty("display_name", str != null ? str.toString() : name.toString());
        }
        f.addProperty("amount_mb", amt);
        return f;
    }

    static JsonArray readFluidHandler(Object handler) {
        JsonArray arr = new JsonArray();
        if (handler == null) return arr;
        Object tanksObj = ReflectUtil.invoke(handler, "getTanks");
        if (tanksObj instanceof Number n) {
            int tanks = Math.min(n.intValue(), 16);
            for (int i = 0; i < tanks; i++) {
                Object fs = ReflectUtil.invoke(handler, "getFluidInTank", new Class<?>[]{int.class}, i);
                long cap = ReflectUtil.asLong(ReflectUtil.invoke(handler, "getTankCapacity", new Class<?>[]{int.class}, i), 0);
                JsonObject t = new JsonObject();
                t.addProperty("tank", i);
                t.addProperty("capacity_mb", cap);
                JsonObject f = serializeFluidStack(fs);
                if (f != null) {
                    for (String k : f.keySet()) t.add(k, f.get(k));
                } else {
                    t.addProperty("empty", true);
                }
                arr.add(t);
            }
            return arr;
        }
        // Single IFluidTank style
        Object fs = ReflectUtil.invoke(handler, "getFluid");
        Object cap = firstNonNull(ReflectUtil.invoke(handler, "getCapacity"), ReflectUtil.invoke(handler, "getTankCapacity"));
        if (fs != null || cap != null) {
            JsonObject t = new JsonObject();
            t.addProperty("tank", 0);
            if (cap != null) t.addProperty("capacity_mb", ReflectUtil.asLong(cap, 0));
            JsonObject f = serializeFluidStack(fs);
            if (f != null) {
                for (String k : f.keySet()) t.add(k, f.get(k));
            } else {
                t.addProperty("empty", true);
            }
            arr.add(t);
        }
        return arr;
    }

    static JsonObject serializeItemStackSimple(Object stack) {
        if (stack == null) return null;
        if (ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), false)) return null;
        JsonObject o = new JsonObject();
        Object count = ReflectUtil.invoke(stack, "getCount");
        o.addProperty("count", ReflectUtil.asInt(count, 1));
        Object hover = ReflectUtil.invoke(stack, "getHoverName");
        if (hover != null) {
            Object str = ReflectUtil.invoke(hover, "getString");
            o.addProperty("display_name", str != null ? str.toString() : hover.toString());
        }
        Object item = ReflectUtil.invoke(stack, "getItem");
        if (item != null) {
            o.addProperty("item", item.toString());
        }
        return o;
    }

    static Object firstNonNull(Object... values) {
        for (Object v : values) {
            if (v != null) return v;
        }
        return null;
    }

    /**
     * Extract AE2 IGridNode from an AE2 / AE2-addon BlockEntity if it implements IGridHost or exposes getMainNode().
     */
    static Object extractAe2GridNode(Object be) {
        if (be == null) return null;
        Object node = ReflectUtil.invoke(be, "getGridNode", (Object) null);
        if (node == null) node = ReflectUtil.invoke(be, "getActionableNode");
        if (node == null) {
            Object mainNode = firstNonNull(ReflectUtil.invoke(be, "getMainNode"), ReflectUtil.getField(be, "mainNode"));
            if (mainNode != null) node = ReflectUtil.invoke(mainNode, "getNode");
        }
        if (node == null) {
            for (Object dir : allDirections()) {
                node = ReflectUtil.invoke(be, "getGridNode", dir);
                if (node != null) break;
            }
        }
        return node;
    }

    /**
     * Serialize AE2 grid node health (active, powered, channels, online) for AE2 addon block entities.
     */
    static JsonObject extractAe2NodeInfo(Object be) {
        Object node = extractAe2GridNode(be);
        if (node == null) return null;
        JsonObject n = new JsonObject();
        n.addProperty("active", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isActive"), false));
        n.addProperty("powered", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isPowered"), false));
        n.addProperty("online", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "isOnline"), false));
        n.addProperty("meets_channel_requirements", ReflectUtil.asBoolean(ReflectUtil.invoke(node, "meetsChannelRequirements"), true));
        Object idlePower = ReflectUtil.invoke(node, "getIdlePowerUsage");
        if (idlePower instanceof Number num) n.addProperty("idle_power_ae_t", num.doubleValue());
        n.addProperty("has_grid", ReflectUtil.invoke(node, "getGrid") != null);
        return n;
    }

    /**
     * Locate an AE2 IGrid near player, from coordinates, open menu, or crosshair target.
     */
    static Object locateAe2Grid(GameBridge bridge, Integer x, Integer y, Integer z, int scanRadius) {
        Object serverLevel = bridge.getServerLevelObject();
        if (x != null && y != null && z != null && serverLevel != null) {
            Object be = getBlockEntityAt(serverLevel, x, y, z);
            Object node = extractAe2GridNode(be);
            if (node != null) {
                Object g = ReflectUtil.invoke(node, "getGrid");
                if (g != null) return g;
            }
        }
        // Open menu on server player or client
        Object serverPlayer = bridge.getServerPlayerObject();
        if (serverPlayer != null) {
            Object g = extractAe2GridFromMenu(ReflectUtil.getField(serverPlayer, "containerMenu"));
            if (g != null) return g;
        }
        Object cg = extractAe2GridFromMenu(bridge.getCurrentMenuObject());
        if (cg != null) return cg;

        if (serverLevel != null) {
            int[] targetPos = bridge.getTargetedBlockCoords(8.0);
            if (targetPos != null) {
                Object node = extractAe2GridNode(getBlockEntityAt(serverLevel, targetPos[0], targetPos[1], targetPos[2]));
                if (node != null) {
                    Object g = ReflectUtil.invoke(node, "getGrid");
                    if (g != null) return g;
                }
            }
            int[] pPos = bridge.getPlayerBlockCoords();
            if (pPos != null) {
                int r = Math.min(scanRadius, 24);
                for (int dx = -r; dx <= r; dx++) {
                    for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                        for (int dz = -r; dz <= r; dz++) {
                            Object be = getBlockEntityAt(serverLevel, pPos[0] + dx, pPos[1] + dy, pPos[2] + dz);
                            if (be == null) continue;
                            Object node = extractAe2GridNode(be);
                            if (node != null) {
                                Object g = ReflectUtil.invoke(node, "getGrid");
                                if (g != null) return g;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Object extractAe2GridFromMenu(Object menu) {
        if (menu == null) return null;
        Object host = firstNonNull(ReflectUtil.invoke(menu, "getHost"), ReflectUtil.getField(menu, "host"));
        if (host == null) return null;
        Object node = firstNonNull(
                ReflectUtil.invoke(host, "getActionableNode"),
                ReflectUtil.invoke(host, "getGridNode"),
                ReflectUtil.invoke(host, "getGridNode", (Object) null));
        return node != null ? ReflectUtil.invoke(node, "getGrid") : null;
    }

    /**
     * Inspect an AE2 PatternProviderLogic (standard, ExtendedAE, AE2LT Overloaded, AE2CS, etc.).
     */
    static JsonObject inspectPatternProviderLogic(Object logic) {
        if (logic == null) return null;
        JsonObject po = new JsonObject();
        po.addProperty("busy", ReflectUtil.asBoolean(ReflectUtil.invoke(logic, "isBusy"), false));
        po.addProperty("blocking_mode", ReflectUtil.asBoolean(ReflectUtil.invoke(logic, "isBlocking"), false));
        Object priority = firstNonNull(ReflectUtil.invoke(logic, "getPatternPriority"), ReflectUtil.getField(logic, "priority"));
        if (priority instanceof Number num) po.addProperty("priority", num.intValue());
        Object locked = ReflectUtil.invoke(logic, "getCraftingLockedReason");
        if (locked != null) po.addProperty("locked_reason", locked.toString());
        Object patterns = ReflectUtil.invoke(logic, "getAvailablePatterns");
        if (patterns instanceof java.util.Collection<?> col) po.addProperty("encoded_patterns", col.size());
        Object patInv = ReflectUtil.invoke(logic, "getPatternInv");
        if (patInv != null) {
            Object size = ReflectUtil.invoke(patInv, "size");
            if (size instanceof Number num) po.addProperty("pattern_slots", num.intValue());
        }
        Object sendList = ReflectUtil.getField(logic, "sendList");
        if (sendList instanceof java.util.Collection<?> sl) po.addProperty("send_list_size", sl.size());
        Object returnInv = ReflectUtil.getField(logic, "returnInv");
        if (returnInv != null) po.addProperty("return_inv_empty", ReflectUtil.asBoolean(ReflectUtil.invoke(returnInv, "isEmpty"), true));
        return po;
    }
}
