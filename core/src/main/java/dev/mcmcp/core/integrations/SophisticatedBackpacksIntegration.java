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
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Conditional integration for Sophisticated Backpacks / [SBP] 精妙背包 (sophisticatedbackpacks, MC 1.20.x & 1.21.x).
 * Inspects:
 * - Placed Backpack blocks in the world (BackpackBlockEntity) or currently open Backpack GUI
 * - All backpacks equipped or carried by the player (Curios/Trinkets back slot, armor chest slot,
 *   mainhand, offhand, hotbar, and main inventory)
 * Reports tier, slot usage, stack multiplier, installed upgrades (with enabled/disabled state),
 * Tank upgrade fluids, Battery upgrade FE energy, memorized slots, and searchable contents.
 */
public final class SophisticatedBackpacksIntegration implements ModIntegration {

    @Override
    public String id() {
        return "sophisticatedbackpacks";
    }

    @Override
    public String displayName() {
        return "Sophisticated Backpacks (SBP)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("sophisticatedbackpacks");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("sophisticatedbackpacks");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "sbp_inspect_backpacks",
                "[Sophisticated Backpacks / 精妙背包] Inspect Sophisticated Backpacks equipped/carried by the player (Curios/Trinkets, armor, inventory) OR a placed Backpack block at (x, y, z) / open Backpack GUI: slot usage, stack multiplier, installed upgrades (enabled/disabled), tank fluids, battery energy, and searchable contents.",
                "sophisticatedbackpacks",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional placed backpack block X coordinate")
                        .intProp("y", "Optional placed backpack block Y coordinate")
                        .intProp("z", "Optional placed backpack block Z coordinate")
                        .stringProp("search", "Optional case-insensitive substring matching item ID or display name inside backpacks")
                        .intProp("limit", "Maximum item entries per backpack (default 100, max 500)")
                        .boolProp("include_carried", "Inspect all backpacks equipped/carried by the player when coords are omitted (default true)")
                        .build(),
                args -> McpToolResult.json(inspectBackpacks(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "search", null),
                        Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 100), 500)),
                        JsonHelper.getBoolean(args, "include_carried", true)))
        ));
        return List.of("sbp_inspect_backpacks");
    }

    private JsonObject inspectBackpacks(GameBridge bridge, Integer x, Integer y, Integer z,
                                        String search, int limit, boolean includeCarried) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            // 1. Explicit coordinates -> inspect placed BackpackBlockEntity
            if (x != null && y != null && z != null) {
                Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
                if (be == null) {
                    throw new IllegalArgumentException("No BlockEntity found at (" + x + ", " + y + ", " + z + ").");
                }
                if (!be.getClass().getName().contains("sophisticatedbackpacks")) {
                    JsonObject out = new JsonObject();
                    out.addProperty("is_sophisticated_backpack", false);
                    out.addProperty("block_entity_class", be.getClass().getName());
                    return out;
                }
                return serializePlacedBackpack(bridge, be, search, limit);
            }

            // 2. Open Backpack GUI -> inspect its live wrapper
            Object menu = bridge.getCurrentMenuObject();
            if (menu != null && menu.getClass().getName().contains("sophisticatedbackpacks")) {
                Object wrapper = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(menu, "getStorageWrapper"),
                        ReflectUtil.invoke(menu, "getBackpackWrapper"));
                if (wrapper != null) {
                    JsonObject out = new JsonObject();
                    out.addProperty("is_sophisticated_backpack", true);
                    out.addProperty("source", "open_ui");
                    out.addProperty("menu_class", menu.getClass().getSimpleName());
                    SophisticatedStorageIntegration.fillStorageWrapperJson(bridge, wrapper, search, limit, out);
                    return out;
                }
            }

            // 3. Crosshair check if player is looking directly at a placed backpack block and !includeCarried
            if (!includeCarried) {
                Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, null, null, null);
                if (be != null && be.getClass().getName().contains("sophisticatedbackpacks")) {
                    return serializePlacedBackpack(bridge, be, search, limit);
                }
            }

            // 4. Inspect all backpacks equipped / carried by the player (plus crosshair placed backpack if any)
            Object player = bridge.getServerPlayerObject();
            if (player == null) player = bridge.getClientPlayerObject();
            if (player == null) throw new IllegalStateException("No active player available.");

            JsonObject out = new JsonObject();
            out.addProperty("mod", "sophisticatedbackpacks");
            JsonArray backpacks = new JsonArray();

            Class<?> wrapperCls = ReflectUtil.findClass("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper");
            Class<?> stackCls = ReflectUtil.findClass("net.minecraft.world.item.ItemStack");

            List<LocatedStack> found = collectPlayerBackpacks(player);
            for (LocatedStack ls : found) {
                JsonObject bpJson = bridge.serializeItemStackObject(ls.stack);
                bpJson.addProperty("location", ls.location);
                if (wrapperCls != null && stackCls != null) {
                    Object wrapper = ReflectUtil.invokeStatic(wrapperCls, "fromStack", new Class<?>[]{stackCls}, ls.stack);
                    if (wrapper != null) {
                        SophisticatedStorageIntegration.fillStorageWrapperJson(bridge, wrapper, search, limit, bpJson);
                    }
                }
                backpacks.add(bpJson);
            }

            // Also include placed backpack at crosshair if player is looking right at one
            Object targetedBe = IntegrationHelper.resolveTargetBlockEntity(bridge, null, null, null);
            if (targetedBe != null && targetedBe.getClass().getName().contains("sophisticatedbackpacks")) {
                out.add("targeted_placed_backpack", serializePlacedBackpack(bridge, targetedBe, search, limit));
            }

            out.addProperty("backpack_count", backpacks.size());
            out.add("backpacks", backpacks);
            return out;
        });
    }

    private JsonObject serializePlacedBackpack(GameBridge bridge, Object be, String search, int limit) {
        JsonObject out = new JsonObject();
        out.addProperty("is_sophisticated_backpack", true);
        out.addProperty("source", "placed_block");
        IntegrationHelper.addCommonHeader(be, out);
        Object wrapper = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getBackpackWrapper"),
                ReflectUtil.invoke(be, "getStorageWrapper"));
        if (wrapper != null) {
            SophisticatedStorageIntegration.fillStorageWrapperJson(bridge, wrapper, search, limit, out);
        }
        return out;
    }

    private record LocatedStack(String location, Object stack) {}

    private static List<LocatedStack> collectPlayerBackpacks(Object player) {
        List<LocatedStack> list = new ArrayList<>();

        // A. Curios slots (Forge/NeoForge)
        collectFromCurios(player, list);

        // B. Trinkets slots (Fabric)
        collectFromTrinkets(player, list);

        // C. Armor slots (e.g., chestplate slot)
        Object armorObj = ReflectUtil.invoke(player, "getArmorSlots");
        if (armorObj instanceof Iterable<?> armor) {
            int idx = 0;
            for (Object st : armor) {
                if (isBackpackStack(st)) {
                    list.add(new LocatedStack("armor:" + idx, st));
                }
                idx++;
            }
        }

        // D. Offhand
        Object offHand = ReflectUtil.invoke(player, "getOffhandItem");
        if (isBackpackStack(offHand)) {
            list.add(new LocatedStack("offhand", offHand));
        }

        // E. Player main inventory & hotbar (0..35)
        Object inv = ReflectUtil.invoke(player, "getInventory");
        if (inv != null) {
            int size = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getContainerSize"), 0);
            for (int i = 0; i < Math.min(size, 36); i++) {
                Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                if (isBackpackStack(st)) {
                    list.add(new LocatedStack(i < 9 ? "hotbar:" + i : "inventory:" + i, st));
                }
            }
        }
        return list;
    }

    private static void collectFromCurios(Object player, List<LocatedStack> out) {
        Class<?> curiosApi = ReflectUtil.findClass("top.theillusivec4.curios.api.CuriosApi");
        Class<?> livingCls = ReflectUtil.findClass("net.minecraft.world.entity.LivingEntity");
        if (curiosApi == null || livingCls == null) return;

        Object invOpt = ReflectUtil.invokeStatic(curiosApi, "getCuriosInventory", new Class<?>[]{livingCls}, player);
        Object curioInv = (invOpt instanceof Optional<?> opt) ? opt.orElse(null) : null;
        if (curioInv == null && invOpt != null) {
            curioInv = ReflectUtil.invoke(invOpt, "orElse", new Class<?>[]{Object.class}, (Object) null);
        }
        if (curioInv == null) return;

        Object curiosMap = ReflectUtil.invoke(curioInv, "getCurios");
        if (curiosMap instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object handler = e.getValue();
                if (handler == null) continue;
                Object stacks = ReflectUtil.invoke(handler, "getStacks");
                if (stacks == null) continue;
                int slots = ReflectUtil.asInt(ReflectUtil.invoke(stacks, "getSlots"), 0);
                for (int i = 0; i < slots; i++) {
                    Object st = ReflectUtil.invoke(stacks, "getStackInSlot", new Class<?>[]{int.class}, i);
                    if (isBackpackStack(st)) {
                        out.add(new LocatedStack("curios:" + e.getKey() + ":" + i, st));
                    }
                }
            }
        }
    }

    private static void collectFromTrinkets(Object player, List<LocatedStack> out) {
        Class<?> trinketsApi = ReflectUtil.findClass("dev.emi.trinkets.api.TrinketsApi");
        Class<?> livingCls = ReflectUtil.findClass("net.minecraft.world.entity.LivingEntity");
        if (trinketsApi == null || livingCls == null) return;

        Object compOpt = ReflectUtil.invokeStatic(trinketsApi, "getTrinketComponent", new Class<?>[]{livingCls}, player);
        Object comp = (compOpt instanceof Optional<?> opt) ? opt.orElse(null) : null;
        if (comp == null) return;

        Object invMap = ReflectUtil.invoke(comp, "getInventory");
        if (invMap instanceof Map<?, ?> groups) {
            for (Map.Entry<?, ?> g : groups.entrySet()) {
                if (!(g.getValue() instanceof Map<?, ?> slotMap)) continue;
                for (Map.Entry<?, ?> s : slotMap.entrySet()) {
                    Object inv = s.getValue();
                    if (inv == null) continue;
                    int size = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getContainerSize"), 0);
                    for (int i = 0; i < size; i++) {
                        Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                        if (isBackpackStack(st)) {
                            out.add(new LocatedStack("trinkets:" + g.getKey() + "/" + s.getKey() + ":" + i, st));
                        }
                    }
                }
            }
        }
    }

    private static boolean isBackpackStack(Object stack) {
        if (stack == null || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), true)) return false;
        Object item = ReflectUtil.invoke(stack, "getItem");
        if (item == null) return false;
        String name = item.getClass().getName();
        return name.contains("sophisticatedbackpacks") && name.contains("BackpackItem");
    }
}
