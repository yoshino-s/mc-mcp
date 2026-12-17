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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Conditional integration for Functional Storage (MC 1.20.x & 1.21.x).
 * Pure reflection — zero hard dependency.
 *
 * Covers:
 * - Standard, Framed, Compacting, Simple Compacting, Fluid, Ender, and Armory Drawers:
 *   stored items/fluids with exact counts & slot capacities, lock/void/creative state,
 *   storage multiplier, priority, controller link, ender frequency, storage & utility upgrades.
 * - Storage Controller & Controller Extensions: connected drawer count/positions,
 *   extension count, and full searchable network inventory & fluid summary.
 */
public final class FunctionalStorageIntegration implements ModIntegration {

    @Override public String id() { return "functionalstorage"; }
    @Override public String displayName() { return "Functional Storage"; }
    @Override public List<String> requiredModIds() { return List.of("functionalstorage"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("functionalstorage")
                || ReflectUtil.hasClass("com.buuz135.functionalstorage.block.tile.ControllableDrawerTile");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "fs_inspect_drawer",
                "[Functional Storage] Inspect any Functional Storage Drawer (1x1/1x2/2x2, Compacting, Fluid, Ender, Armory, Framed) or Storage Controller / Extension: stored items/fluids with exact amounts & capacities, lock/void/creative flags, storage multiplier, priority, controller pos, ender frequency, and installed storage/utility upgrades. Omit coords to inspect open UI or crosshair block.",
                "functionalstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(inspectDrawer(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));

        registry.register(new McpTool(
                "fs_controller_inventory",
                "[Functional Storage] Search and aggregate all items and fluids stored across a Functional Storage Controller network (pointing at either the Storage Controller, a Controller Extension, or any linked Drawer).",
                "functionalstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate (Controller, Extension, or any linked Drawer)")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .stringProp("query", "Optional case-insensitive substring filter on item/fluid name or ID")
                        .intProp("limit", "Maximum distinct entries to return (default 100, max 500)")
                        .build(),
                args -> McpToolResult.json(controllerInventory(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "query", null),
                        JsonHelper.getInt(args, "limit", 100)))
        ));

        return List.of("fs_inspect_drawer", "fs_controller_inventory");
    }

    private JsonObject inspectDrawer(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("functionalstorage")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_functional_storage", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_functional_storage", true);
            IntegrationHelper.addCommonHeader(be, out);

            Object drawerType = ReflectUtil.invoke(be, "getDrawerType");
            if (drawerType != null) out.addProperty("drawer_type", drawerType.toString());
            Object facing = ReflectUtil.invoke(be, "getFacingDirection");
            if (facing != null) out.addProperty("facing", facing.toString());
            Object controllerPos = ReflectUtil.invoke(be, "getControllerPos");
            if (controllerPos != null) out.addProperty("controller_pos", controllerPos.toString());

            Object mult = ReflectUtil.invoke(be, "getStorageMultiplier");
            if (mult instanceof Number n) out.addProperty("storage_multiplier", n.floatValue());
            Object prio = ReflectUtil.invoke(be, "getPriority");
            if (prio instanceof Number n) out.addProperty("priority", n.intValue());
            Object locked = ReflectUtil.invoke(be, "isLocked");
            if (locked instanceof Boolean b) out.addProperty("locked", b);
            Object isVoid = ReflectUtil.invoke(be, "isVoid");
            if (isVoid instanceof Boolean b) out.addProperty("void_excess", b);
            Object creative = ReflectUtil.invoke(be, "isCreative");
            if (creative instanceof Boolean b) out.addProperty("creative", b);
            Object empty = ReflectUtil.invoke(be, "isEverythingEmpty");
            if (empty instanceof Boolean b) out.addProperty("empty", b);
            Object freq = ReflectUtil.invoke(be, "getFrequency");
            if (freq != null) out.addProperty("ender_frequency", freq.toString());

            // Storage & Utility upgrades
            readUpgrades(ReflectUtil.invoke(be, "getStorageUpgrades"), out, "storage_upgrades");
            readUpgrades(ReflectUtil.invoke(be, "getUtilityUpgrades"), out, "utility_upgrades");

            // Controller connected drawers
            Object connected = ReflectUtil.invoke(be, "getConnectedDrawers");
            if (connected != null) {
                JsonObject net = new JsonObject();
                Object list = ReflectUtil.invoke(connected, "getConnectedDrawers");
                if (list instanceof Collection<?> col) {
                    net.addProperty("connected_drawer_count", col.size());
                }
                Object ext = ReflectUtil.invoke(connected, "getExtensions");
                if (ext instanceof Number n) net.addProperty("extension_count", n.intValue());
                Object itemHandlers = ReflectUtil.invoke(connected, "getItemHandlers");
                if (itemHandlers instanceof Collection<?> col) net.addProperty("item_handler_count", col.size());
                Object fluidHandlers = ReflectUtil.invoke(connected, "getFluidHandlers");
                if (fluidHandlers instanceof Collection<?> col) net.addProperty("fluid_handler_count", col.size());
                out.add("controller_network", net);
            }

            // Fluid drawer contents
            Object fluidHandler = ReflectUtil.invoke(be, "getFluidHandler");
            if (fluidHandler != null) {
                JsonArray tanks = IntegrationHelper.readFluidHandler(fluidHandler);
                if (tanks.size() > 0) out.add("fluids", tanks);
            }

            // Item drawer contents (supports big stack counts beyond 64!)
            Object storage = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getStorage"),
                    ReflectUtil.invoke(be, "getHandler"));
            if (storage != null) {
                JsonArray slots = readDrawerItemHandler(storage, 64);
                if (slots.size() > 0) out.add("slots", slots);
            }

            return out;
        });
    }

    private JsonObject controllerInventory(GameBridge bridge, Integer x, Integer y, Integer z,
                                           String query, int limit) throws Exception {
        int maxEntries = Math.max(1, Math.min(limit, 500));
        String q = query != null && !query.isBlank() ? query.trim().toLowerCase(Locale.ROOT) : null;

        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object level = bridge.getServerLevelObject();
            if (level == null) level = bridge.getClientLevelObject();
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }

            // If user targeted a linked drawer or extension, follow controllerPos to the StorageControllerTile
            Object connected = ReflectUtil.invoke(be, "getConnectedDrawers");
            if (connected == null && level != null) {
                Object cPos = ReflectUtil.invoke(be, "getControllerPos");
                if (cPos != null) {
                    Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
                    Object ctrlBe = ReflectUtil.invoke(level, "getBlockEntity", new Class<?>[]{bpCls}, cPos);
                    if (ctrlBe != null) {
                        be = ctrlBe;
                        connected = ReflectUtil.invoke(be, "getConnectedDrawers");
                    }
                }
            }
            if (connected == null) {
                throw new IllegalArgumentException("Target block is neither a Functional Storage Controller nor linked to one.");
            }

            JsonObject out = new JsonObject();
            IntegrationHelper.addCommonHeader(be, out);
            Object list = ReflectUtil.invoke(connected, "getConnectedDrawers");
            out.addProperty("connected_drawers", list instanceof Collection<?> c ? c.size() : 0);

            // Aggregate items across all connected item handlers
            Map<String, long[]> itemTotals = new LinkedHashMap<>();
            Map<String, String> itemNames = new LinkedHashMap<>();
            Object itemHandlers = ReflectUtil.invoke(connected, "getItemHandlers");
            if (itemHandlers instanceof Collection<?> handlers) {
                for (Object h : handlers) {
                    if (h == null) continue;
                    int slotCount = ReflectUtil.asInt(ReflectUtil.invoke(h, "getSlots"), 0);
                    for (int i = 0; i < slotCount; i++) {
                        Object st = ReflectUtil.invoke(h, "getStackInSlot", new Class<?>[]{int.class}, i);
                        JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
                        if (sj == null) continue;
                        String itemKey = sj.has("item") ? sj.get("item").getAsString() : "unknown";
                        String displayName = sj.has("display_name") ? sj.get("display_name").getAsString() : itemKey;
                        if (q != null && !itemKey.toLowerCase(Locale.ROOT).contains(q)
                                && !displayName.toLowerCase(Locale.ROOT).contains(q)) {
                            continue;
                        }
                        long count = sj.get("count").getAsLong();
                        long cap = ReflectUtil.asLong(ReflectUtil.invoke(h, "getSlotLimit", new Class<?>[]{int.class}, i), 0);
                        long[] acc = itemTotals.computeIfAbsent(itemKey, k -> new long[2]);
                        acc[0] += count;
                        acc[1] += cap;
                        itemNames.putIfAbsent(itemKey, displayName);
                    }
                }
            }

            JsonArray itemsArr = new JsonArray();
            for (Map.Entry<String, long[]> e : itemTotals.entrySet()) {
                if (itemsArr.size() >= maxEntries) break;
                JsonObject io = new JsonObject();
                io.addProperty("item", e.getKey());
                io.addProperty("display_name", itemNames.getOrDefault(e.getKey(), e.getKey()));
                io.addProperty("count", e.getValue()[0]);
                io.addProperty("capacity", e.getValue()[1]);
                itemsArr.add(io);
            }
            out.addProperty("distinct_items", itemTotals.size());
            out.add("items", itemsArr);

            // Aggregate fluids across all connected fluid handlers
            JsonArray fluidsArr = new JsonArray();
            Object fluidHandlers = ReflectUtil.invoke(connected, "getFluidHandlers");
            if (fluidHandlers instanceof Collection<?> fHandlers) {
                for (Object fh : fHandlers) {
                    JsonArray sub = IntegrationHelper.readFluidHandler(fh);
                    for (int i = 0; i < sub.size(); i++) {
                        if (!sub.get(i).isJsonObject()) continue;
                        JsonObject fo = sub.get(i).getAsJsonObject();
                        if (fo.has("empty") && fo.get("empty").getAsBoolean()) continue;
                        if (q != null) {
                            String fid = fo.has("fluid") ? fo.get("fluid").getAsString().toLowerCase(Locale.ROOT) : "";
                            String dname = fo.has("display_name") ? fo.get("display_name").getAsString().toLowerCase(Locale.ROOT) : "";
                            if (!fid.contains(q) && !dname.contains(q)) continue;
                        }
                        if (fluidsArr.size() < maxEntries) fluidsArr.add(fo);
                    }
                }
            }
            if (fluidsArr.size() > 0) out.add("fluids", fluidsArr);

            return out;
        });
    }

    private void readUpgrades(Object inv, JsonObject out, String key) {
        if (inv == null) return;
        int slots = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getSlots"), 0);
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(slots, 16); i++) {
            Object st = ReflectUtil.invoke(inv, "getStackInSlot", new Class<?>[]{int.class}, i);
            JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
            if (sj != null) {
                sj.addProperty("slot", i);
                arr.add(sj);
            }
        }
        if (arr.size() > 0) out.add(key, arr);
    }

    private JsonArray readDrawerItemHandler(Object handler, int maxSlots) {
        JsonArray arr = new JsonArray();
        int slots = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getSlots"), 0);
        for (int i = 0; i < Math.min(slots, maxSlots); i++) {
            Object st = ReflectUtil.invoke(handler, "getStackInSlot", new Class<?>[]{int.class}, i);
            int limit = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getSlotLimit", new Class<?>[]{int.class}, i), 0);
            JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
            JsonObject slotObj = new JsonObject();
            slotObj.addProperty("slot", i);
            slotObj.addProperty("capacity", limit);
            if (sj != null) {
                for (String k : sj.keySet()) slotObj.add(k, sj.get(k));
                if (limit > 0) {
                    slotObj.addProperty("fill_pct", Math.round(sj.get("count").getAsLong() * 10000.0 / limit) / 100.0);
                }
            } else {
                slotObj.addProperty("empty", true);
                slotObj.addProperty("count", 0);
            }
            arr.add(slotObj);
        }
        return arr;
    }
}
