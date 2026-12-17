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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Conditional integration for Sophisticated Storage / 精妙存储 (sophisticatedstorage, MC 1.20.x & 1.21.x).
 * Inspects Sophisticated Chests, Barrels, Limited Barrels, Shulker Boxes, Storage Controllers,
 * and Storage Links via Sophisticated Core's IStorageWrapper:
 * - Inventory capacity, stack size multiplier (2x..millions), slot count & item search
 * - Installed upgrades with enabled/disabled status (Compacting, Magnet, Void, Pickup, Tank, Battery, etc.)
 * - Tank upgrade fluids & Battery upgrade FE energy
 * - Memorized/locked slot settings & Storage Controller network links
 */
public final class SophisticatedStorageIntegration implements ModIntegration {

    @Override
    public String id() {
        return "sophisticatedstorage";
    }

    @Override
    public String displayName() {
        return "Sophisticated Storage";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("sophisticatedstorage");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("sophisticatedstorage");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "sophstorage_inspect",
                "[Sophisticated Storage / 精妙存储] Inspect a Sophisticated Chest, Barrel, Limited Barrel, Shulker Box, Storage Controller, or Storage Link: slot count, stack multiplier, installed upgrades (enabled/disabled), tank fluids, battery energy, memorized slots, linked controller/storages, and stored items with search.",
                "sophisticatedstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .stringProp("search", "Optional case-insensitive substring matching item ID or display name")
                        .intProp("limit", "Maximum item entries to return (default 100, max 500)")
                        .build(),
                args -> McpToolResult.json(inspectStorage(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "search", null),
                        Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 100), 500))))
        ));
        return List.of("sophstorage_inspect");
    }

    private JsonObject inspectStorage(GameBridge bridge, Integer x, Integer y, Integer z,
                                      String search, int limit) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            // Check open StorageContainerMenuBase first if coords omitted
            if (x == null || y == null || z == null) {
                Object menu = bridge.getCurrentMenuObject();
                if (menu != null && menu.getClass().getName().contains("sophisticatedstorage")) {
                    Object wrapper = ReflectUtil.invoke(menu, "getStorageWrapper");
                    if (wrapper != null) {
                        JsonObject out = new JsonObject();
                        out.addProperty("is_sophisticated_storage", true);
                        out.addProperty("source", "open_ui");
                        out.addProperty("menu_class", menu.getClass().getSimpleName());
                        fillStorageWrapperJson(bridge, wrapper, search, limit, out);
                        return out;
                    }
                }
            }

            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("sophisticatedstorage")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_sophisticated_storage", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_sophisticated_storage", true);
            IntegrationHelper.addCommonHeader(be, out);

            // Controller link (on chests/barrels/links)
            Object controllerPosOpt = ReflectUtil.invoke(be, "getControllerPos");
            if (controllerPosOpt instanceof Optional<?> opt && opt.isPresent()) {
                out.add("controller_pos", posToJson(opt.get()));
            } else if (controllerPosOpt != null && controllerPosOpt.getClass().getName().contains("BlockPos")) {
                out.add("controller_pos", posToJson(controllerPosOpt));
            }

            Object packed = ReflectUtil.invoke(be, "isPacked");
            if (packed instanceof Boolean b) out.addProperty("packed", b);

            // Storage Controller: linked storage positions + unified inventory handler
            Object linkedPositions = ReflectUtil.invoke(be, "getStoragePositions");
            if (linkedPositions instanceof Collection<?> col) {
                out.addProperty("is_controller", true);
                out.addProperty("linked_storage_count", col.size());
                JsonArray posArr = new JsonArray();
                int pCount = 0;
                for (Object p : col) {
                    if (p == null || pCount >= 64) break;
                    posArr.add(posToJson(p));
                    pCount++;
                }
                out.add("linked_storages", posArr);

                Object ctrlInv = ReflectUtil.invoke(be, "getInventoryHandler");
                if (ctrlInv != null) {
                    fillInventoryHandlerJson(bridge, ctrlInv, search, limit, out);
                }
                return out;
            }

            // Standard StorageBlockEntity (Chest, Barrel, Limited Barrel, Shulker Box)
            Object wrapper = ReflectUtil.invoke(be, "getStorageWrapper");
            if (wrapper != null) {
                fillStorageWrapperJson(bridge, wrapper, search, limit, out);
            }
            return out;
        });
    }

    /**
     * Shared reflection inspector for Sophisticated Core's IStorageWrapper
     * (reused by both SophisticatedStorageIntegration and SophisticatedBackpacksIntegration).
     */
    static void fillStorageWrapperJson(GameBridge bridge, Object wrapper, String search, int limit, JsonObject out) {
        if (wrapper == null) return;

        Object invSlots = ReflectUtil.invoke(wrapper, "getNumberOfInventorySlots");
        if (invSlots instanceof Number n) out.addProperty("inventory_slot_count", n.intValue());
        Object upgSlots = ReflectUtil.invoke(wrapper, "getNumberOfUpgradeSlots");
        if (upgSlots instanceof Number n) out.addProperty("upgrade_slot_count", n.intValue());

        Object uuidOpt = ReflectUtil.invoke(wrapper, "getContentsUuid");
        if (uuidOpt instanceof Optional<?> opt && opt.isPresent()) {
            out.addProperty("contents_uuid", opt.get().toString());
        }

        // 1. Inventory handler (items, stack multiplier, capacity)
        Object invHandler = ReflectUtil.invoke(wrapper, "getInventoryHandler");
        if (invHandler != null) {
            fillInventoryHandlerJson(bridge, invHandler, search, limit, out);
        }

        // 2. Installed upgrades + enabled/disabled state
        Object upgHandler = ReflectUtil.invoke(wrapper, "getUpgradeHandler");
        if (upgHandler != null) {
            JsonArray upgrades = new JsonArray();
            Object wrappersMapObj = ReflectUtil.invoke(upgHandler, "getSlotWrappers");
            if (wrappersMapObj instanceof Map<?, ?> map && !map.isEmpty()) {
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    Object upgWrapper = e.getValue();
                    if (upgWrapper == null) continue;
                    Object st = ReflectUtil.invoke(upgWrapper, "getUpgradeStack");
                    if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
                    JsonObject uj = bridge.serializeItemStackObject(st);
                    if (e.getKey() instanceof Number slotNum) uj.addProperty("slot", slotNum.intValue());
                    Object enabled = ReflectUtil.invoke(upgWrapper, "isEnabled");
                    if (enabled instanceof Boolean b) uj.addProperty("enabled", b);
                    uj.addProperty("wrapper_type", upgWrapper.getClass().getSimpleName());
                    upgrades.add(uj);
                }
            } else {
                int uSlots = ReflectUtil.asInt(ReflectUtil.invoke(upgHandler, "getSlots"), 0);
                for (int i = 0; i < Math.min(uSlots, 32); i++) {
                    Object st = ReflectUtil.invoke(upgHandler, "getStackInSlot", new Class<?>[]{int.class}, i);
                    if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
                    JsonObject uj = bridge.serializeItemStackObject(st);
                    uj.addProperty("slot", i);
                    upgrades.add(uj);
                }
            }
            out.addProperty("upgrade_count", upgrades.size());
            out.add("upgrades", upgrades);
        }

        // 3. Tank upgrade fluids
        Object fluidOpt = ReflectUtil.invoke(wrapper, "getFluidHandler");
        Object fluidHandler = (fluidOpt instanceof Optional<?> opt) ? opt.orElse(null) : fluidOpt;
        if (fluidHandler != null) {
            JsonArray tanks = IntegrationHelper.readFluidHandler(fluidHandler);
            if (!tanks.isEmpty()) out.add("fluids", tanks);
        }

        // 4. Battery upgrade FE energy
        Object energyOpt = ReflectUtil.invoke(wrapper, "getEnergyStorage");
        Object energyStorage = (energyOpt instanceof Optional<?> opt) ? opt.orElse(null) : energyOpt;
        if (energyStorage != null) {
            JsonObject ej = IntegrationHelper.serializeEnergyStorage(energyStorage, "FE");
            if (ej != null) out.add("energy", ej);
        }

        // 5. Memorized / locked slot settings
        Object settingsHandler = ReflectUtil.invoke(wrapper, "getSettingsHandler");
        Class<?> memCatCls = ReflectUtil.findClass("net.p3pp3rf1y.sophisticatedcore.settings.memory.MemorySettingsCategory");
        if (settingsHandler != null && memCatCls != null) {
            Object memCat = ReflectUtil.invoke(settingsHandler, "getTypeCategory", new Class<?>[]{Class.class}, memCatCls);
            if (memCat != null) {
                Object filterStacks = ReflectUtil.invoke(memCat, "getSlotFilterStacks");
                if (filterStacks instanceof Map<?, ?> fMap && !fMap.isEmpty()) {
                    JsonArray memArr = new JsonArray();
                    int mCount = 0;
                    for (Map.Entry<?, ?> e : fMap.entrySet()) {
                        if (mCount >= 64) break;
                        Object st = e.getValue();
                        if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
                        JsonObject mj = bridge.serializeItemStackObject(st);
                        if (e.getKey() instanceof Number n) mj.addProperty("slot", n.intValue());
                        memArr.add(mj);
                        mCount++;
                    }
                    out.addProperty("memorized_slot_count", fMap.size());
                    if (!memArr.isEmpty()) out.add("memorized_slots", memArr);
                }
            }
        }
    }

    static void fillInventoryHandlerJson(GameBridge bridge, Object invHandler, String search, int limit, JsonObject out) {
        int slots = ReflectUtil.asInt(ReflectUtil.invoke(invHandler, "getSlots"), 0);
        out.addProperty("total_slots", slots);

        Object mult = ReflectUtil.invoke(invHandler, "getStackSizeMultiplier");
        if (mult instanceof Number n) out.addProperty("stack_size_multiplier", n.doubleValue());
        Object baseLimit = ReflectUtil.invoke(invHandler, "getBaseStackLimit");
        if (baseLimit instanceof Number n) out.addProperty("base_stack_limit", n.intValue());

        String lcSearch = (search != null && !search.isBlank()) ? search.toLowerCase(Locale.ROOT) : null;
        int occupiedSlots = 0;
        long totalItemCount = 0;
        int matchedCount = 0;
        JsonArray items = new JsonArray();

        for (int i = 0; i < slots; i++) {
            Object st = ReflectUtil.invoke(invHandler, "getStackInSlot", new Class<?>[]{int.class}, i);
            if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
            occupiedSlots++;
            int count = ReflectUtil.asInt(ReflectUtil.invoke(st, "getCount"), 0);
            totalItemCount += count;

            JsonObject itemJson = bridge.serializeItemStackObject(st);
            if (lcSearch != null) {
                String id = itemJson.has("id") ? itemJson.get("id").getAsString().toLowerCase(Locale.ROOT) : "";
                String name = itemJson.has("display_name") ? itemJson.get("display_name").getAsString().toLowerCase(Locale.ROOT) : "";
                if (!id.contains(lcSearch) && !name.contains(lcSearch)) continue;
            }
            matchedCount++;
            if (items.size() < limit) {
                itemJson.addProperty("slot", i);
                Object slotLim = ReflectUtil.invoke(invHandler, "getSlotLimit", new Class<?>[]{int.class}, i);
                if (slotLim instanceof Number n) itemJson.addProperty("slot_limit", n.intValue());
                items.add(itemJson);
            }
        }

        out.addProperty("occupied_slots", occupiedSlots);
        out.addProperty("free_slots", Math.max(0, slots - occupiedSlots));
        out.addProperty("total_item_count", totalItemCount);
        out.addProperty("matched_items", matchedCount);
        out.addProperty("truncated", matchedCount > items.size());
        out.add("items", items);
    }

    private static JsonObject posToJson(Object pos) {
        JsonObject o = new JsonObject();
        o.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
        o.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
        o.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
        return o;
    }
}
