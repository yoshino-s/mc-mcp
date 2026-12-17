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

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Conditional integration for Iron's Spells 'n Spellbooks / 铁魔法 (irons_spellbooks, MC 1.20.x & 1.21.x).
 * Inspects:
 * - Player Magic: current/max mana, magic attributes (max_mana, mana_regen, spell_power,
 *   cooldown_reduction, cast_time_reduction, spell_resist, school powers), active cast state,
 *   active spell cooldowns & recasts, equipped Spellbook spells (Curios/hands), and held scrolls/staves.
 * - Blocks: Alchemist Cauldron (fluid/potion, heat, brew progress), Scroll Forge, Inscription Table,
 *   Arcane Anvil, and Pedestals.
 */
public final class IronsSpellbooksIntegration implements ModIntegration {

    private static final String[] MAGIC_ATTRIBUTES = {
            "MAX_MANA", "MANA_REGEN", "SPELL_POWER", "COOLDOWN_REDUCTION",
            "CAST_TIME_REDUCTION", "SPELL_RESIST", "SUMMON_DAMAGE",
            "FIRE_SPELL_POWER", "ICE_SPELL_POWER", "LIGHTNING_SPELL_POWER",
            "HOLY_SPELL_POWER", "ENDER_SPELL_POWER", "BLOOD_SPELL_POWER",
            "EVOCATION_SPELL_POWER", "NATURE_SPELL_POWER", "ELDRITCH_SPELL_POWER"
    };

    @Override
    public String id() {
        return "irons_spellbooks";
    }

    @Override
    public String displayName() {
        return "Iron's Spells 'n Spellbooks";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("irons_spellbooks");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("irons_spellbooks");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "irons_get_player_magic",
                "[Iron's Spells 'n Spellbooks / 铁魔法] Inspect the player's magic state: current/max mana, spell power & magic attributes, active cast, spell cooldowns, recasts, equipped Spellbook spells (Curios or hands), and scrolls/staves in inventory.",
                "irons_spellbooks",
                JsonHelper.objectSchema()
                        .boolProp("include_inventory_scrolls", "Also list spell scrolls/staves carried in player inventory (default true)")
                        .build(),
                args -> McpToolResult.json(getPlayerMagic(
                        bridge,
                        JsonHelper.getBoolean(args, "include_inventory_scrolls", true)))
        ));

        registry.register(new McpTool(
                "irons_get_block_info",
                "[Iron's Spells 'n Spellbooks / 铁魔法] Inspect an Iron's Spells block (Alchemist Cauldron, Scroll Forge, Inscription Table, Arcane Anvil, Pedestal). Omit coords to inspect open UI or crosshair block.",
                "irons_spellbooks",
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

        return List.of("irons_get_player_magic", "irons_get_block_info");
    }

    private JsonObject getPlayerMagic(GameBridge bridge, boolean includeInventoryScrolls) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object serverPlayer = bridge.getServerPlayerObject();
            Object player = serverPlayer != null ? serverPlayer : bridge.getClientPlayerObject();
            if (player == null) throw new IllegalStateException("No active player available.");

            JsonObject out = new JsonObject();
            out.addProperty("mod", "irons_spellbooks");

            // 1. Magic attributes (MAX_MANA, SPELL_POWER, COOLDOWN_REDUCTION, etc.)
            Map<String, Double> attrs = readMagicAttributes(player);
            if (!attrs.isEmpty()) {
                JsonObject attrObj = new JsonObject();
                for (Map.Entry<String, Double> e : attrs.entrySet()) {
                    attrObj.addProperty(e.getKey(), Math.round(e.getValue() * 1000.0) / 1000.0);
                }
                out.add("attributes", attrObj);
            }
            Double maxMana = attrs.get("max_mana");

            // 2. MagicData (server) or ClientMagicData (client fallback)
            Object magicData = null;
            Class<?> magicDataCls = ReflectUtil.findClass("io.redspace.ironsspellbooks.api.magic.MagicData");
            Class<?> livingCls = ReflectUtil.findClass("net.minecraft.world.entity.LivingEntity");
            if (magicDataCls != null && livingCls != null && serverPlayer != null) {
                magicData = ReflectUtil.invokeStatic(magicDataCls, "getPlayerMagicData", new Class<?>[]{livingCls}, serverPlayer);
            }

            JsonObject manaObj = new JsonObject();
            if (magicData != null) {
                Object curMana = ReflectUtil.invoke(magicData, "getMana");
                if (curMana instanceof Number n) {
                    manaObj.addProperty("current", Math.round(n.doubleValue() * 100.0) / 100.0);
                    if (maxMana != null && maxMana > 0) {
                        manaObj.addProperty("max", Math.round(maxMana * 100.0) / 100.0);
                        manaObj.addProperty("percent", Math.round(n.doubleValue() * 10000.0 / maxMana) / 100.0);
                    }
                }
                Object isCasting = ReflectUtil.invoke(magicData, "isCasting");
                if (isCasting instanceof Boolean b) {
                    out.addProperty("is_casting", b);
                    if (b) {
                        JsonObject cast = new JsonObject();
                        Object castId = ReflectUtil.invoke(magicData, "getCastingSpellId");
                        if (castId != null) cast.addProperty("spell_id", castId.toString());
                        Object castLvl = ReflectUtil.invoke(magicData, "getCastingSpellLevel");
                        if (castLvl instanceof Number n) cast.addProperty("level", n.intValue());
                        Object rem = ReflectUtil.invoke(magicData, "getCastDurationRemaining");
                        if (rem instanceof Number n) cast.addProperty("remaining_ticks", n.intValue());
                        Object dur = ReflectUtil.invoke(magicData, "getCastDuration");
                        if (dur instanceof Number n) cast.addProperty("duration_ticks", n.intValue());
                        Object src = ReflectUtil.invoke(magicData, "getCastSource");
                        if (src != null) cast.addProperty("cast_source", src.toString());
                        out.add("active_cast", cast);
                    }
                }

                // Cooldowns
                Object cdObj = ReflectUtil.invoke(magicData, "getPlayerCooldowns");
                if (cdObj != null) {
                    JsonArray cdArr = extractCooldowns(cdObj);
                    out.addProperty("active_cooldown_count", cdArr.size());
                    if (!cdArr.isEmpty()) out.add("cooldowns", cdArr);
                }

                // Recasts
                Object recastObj = ReflectUtil.invoke(magicData, "getPlayerRecasts");
                if (recastObj != null) {
                    Object activeRecasts = IntegrationHelper.firstNonNull(
                            ReflectUtil.invoke(recastObj, "getAllRecasts"),
                            ReflectUtil.invoke(recastObj, "getActiveRecasts"));
                    if (activeRecasts instanceof Collection<?> col && !col.isEmpty()) {
                        JsonArray recArr = new JsonArray();
                        for (Object r : col) {
                            if (r == null) continue;
                            JsonObject rj = new JsonObject();
                            Object sid = ReflectUtil.invoke(r, "getSpellId");
                            if (sid != null) rj.addProperty("spell_id", sid.toString());
                            Object rem = ReflectUtil.invoke(r, "getRemainingRecasts");
                            if (rem instanceof Number n) rj.addProperty("remaining_recasts", n.intValue());
                            Object ticks = ReflectUtil.invoke(r, "getTicksRemaining");
                            if (ticks instanceof Number n) rj.addProperty("ticks_remaining", n.intValue());
                            recArr.add(rj);
                        }
                        out.add("recasts", recArr);
                    }
                }
            } else {
                // Client fallback via ClientMagicData
                Class<?> clientMagicCls = ReflectUtil.findClass("io.redspace.ironsspellbooks.player.ClientMagicData");
                if (clientMagicCls != null) {
                    Object curMana = IntegrationHelper.firstNonNull(
                            ReflectUtil.invokeStatic(clientMagicCls, "getPlayerMana"),
                            ReflectUtil.invokeStatic(clientMagicCls, "getMana"));
                    if (curMana instanceof Number n) {
                        manaObj.addProperty("current", Math.round(n.doubleValue() * 100.0) / 100.0);
                        if (maxMana != null && maxMana > 0) {
                            manaObj.addProperty("max", Math.round(maxMana * 100.0) / 100.0);
                            manaObj.addProperty("percent", Math.round(n.doubleValue() * 10000.0 / maxMana) / 100.0);
                        }
                    }
                    Object cdObj = ReflectUtil.invokeStatic(clientMagicCls, "getCooldowns");
                    if (cdObj != null) {
                        JsonArray cdArr = extractCooldowns(cdObj);
                        out.addProperty("active_cooldown_count", cdArr.size());
                        if (!cdArr.isEmpty()) out.add("cooldowns", cdArr);
                    }
                }
            }
            if (manaObj.size() > 0) out.add("mana", manaObj);

            // 3. Equipped Spellbook (Utils.getPlayerSpellbookStack)
            Class<?> utilsCls = ReflectUtil.findClass("io.redspace.ironsspellbooks.api.util.Utils");
            Object spellbookStack = null;
            if (utilsCls != null && livingCls != null) {
                spellbookStack = ReflectUtil.invokeStatic(utilsCls, "getPlayerSpellbookStack", new Class<?>[]{livingCls}, player);
            }
            if (spellbookStack != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(spellbookStack, "isEmpty"), true)) {
                JsonObject sbJson = bridge.serializeItemStackObject(spellbookStack);
                JsonObject containerJson = inspectSpellContainer(spellbookStack);
                if (containerJson != null) sbJson.add("spell_container", containerJson);
                out.add("equipped_spellbook", sbJson);
            }

            // 4. Held & inventory spell containers (staves, scrolls, spellbooks)
            if (includeInventoryScrolls) {
                JsonArray containers = new JsonArray();
                Object mainHand = ReflectUtil.invoke(player, "getMainHandItem");
                Object offHand = ReflectUtil.invoke(player, "getOffhandItem");
                addSpellContainerIfPresent(bridge, mainHand, "mainhand", containers);
                addSpellContainerIfPresent(bridge, offHand, "offhand", containers);

                Object inv = ReflectUtil.invoke(player, "getInventory");
                if (inv != null) {
                    int size = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getContainerSize"), 0);
                    for (int i = 0; i < Math.min(size, 36); i++) {
                        Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                        if (st == null || st == mainHand || st == offHand) continue;
                        addSpellContainerIfPresent(bridge, st, "slot:" + i, containers);
                    }
                }
                if (!containers.isEmpty()) out.add("spell_items", containers);
            }

            return out;
        });
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("ironsspellbooks")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_irons_spellbooks", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_irons_spellbooks", true);
            IntegrationHelper.addCommonHeader(be, out);

            // Alchemist Cauldron fluid / potion / boil state
            Object fluidInv = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "fluidInventory"),
                    ReflectUtil.invoke(be, "getFluidInventory"),
                    ReflectUtil.getField(be, "fluidTank"));
            if (fluidInv != null) {
                JsonArray tanks = IntegrationHelper.readFluidHandler(fluidInv);
                if (!tanks.isEmpty()) out.add("fluids", tanks);
            }

            Object isBoiling = ReflectUtil.invoke(be, "isBoiling");
            if (isBoiling instanceof Boolean b) out.addProperty("boiling", b);
            Object cookTimes = ReflectUtil.getField(be, "cookTimes");
            if (cookTimes instanceof int[] arr) {
                JsonArray ca = new JsonArray();
                for (int v : arr) ca.add(v);
                out.add("cook_times", ca);
            }

            // Pedestal / single held item
            Object heldItem = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getHeldItem"),
                    ReflectUtil.getField(be, "heldItem"));
            if (heldItem != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(heldItem, "isEmpty"), true)) {
                JsonObject hj = bridge.serializeItemStackObject(heldItem);
                JsonObject sc = inspectSpellContainer(heldItem);
                if (sc != null) hj.add("spell_container", sc);
                out.add("held_item", hj);
            }

            // Generic inventory (inputItems / resultItems / Container)
            for (String field : new String[]{"inputItems", "resultItems", "inventory", "items"}) {
                Object inv = ReflectUtil.getField(be, field);
                if (inv == null) continue;
                JsonArray items = readItemCollectionOrHandler(bridge, inv);
                if (!items.isEmpty()) out.add(field, items);
            }

            return out;
        });
    }

    private static Map<String, Double> readMagicAttributes(Object player) {
        Map<String, Double> map = new LinkedHashMap<>();
        Class<?> attrRegCls = ReflectUtil.findClass("io.redspace.ironsspellbooks.api.registry.AttributeRegistry");
        if (attrRegCls == null) return map;

        for (String fieldName : MAGIC_ATTRIBUTES) {
            Object holderOrSupplier = ReflectUtil.getStaticField(attrRegCls, fieldName);
            if (holderOrSupplier == null) continue;
            Double val = readPlayerAttributeValue(player, holderOrSupplier);
            if (val != null) {
                map.put(fieldName.toLowerCase(), val);
            }
        }
        return map;
    }

    private static Double readPlayerAttributeValue(Object player, Object attrHolderOrSupplier) {
        // Try 1.21.1 Holder<Attribute> directly, then 1.20.1 RegistryObject.get() -> Attribute
        Object candidate1 = attrHolderOrSupplier;
        Object candidate2 = ReflectUtil.invoke(attrHolderOrSupplier, "get");
        for (Method m : player.getClass().getMethods()) {
            if (!m.getName().equals("getAttributeValue") || m.getParameterCount() != 1) continue;
            Class<?> param = m.getParameterTypes()[0];
            try {
                if (candidate1 != null && param.isInstance(candidate1)) {
                    Object res = m.invoke(player, candidate1);
                    if (res instanceof Number n) return n.doubleValue();
                }
                if (candidate2 != null && param.isInstance(candidate2)) {
                    Object res = m.invoke(player, candidate2);
                    if (res instanceof Number n) return n.doubleValue();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static JsonArray extractCooldowns(Object cdObj) {
        JsonArray arr = new JsonArray();
        Object mapObj = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(cdObj, "getSpellCooldowns"),
                ReflectUtil.getField(cdObj, "spellCooldowns"));
        if (mapObj instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object cdInst = e.getValue();
                if (cdInst == null) continue;
                int rem = ReflectUtil.asInt(ReflectUtil.invoke(cdInst, "getCooldownRemaining"), 0);
                if (rem <= 0) continue;
                JsonObject o = new JsonObject();
                o.addProperty("spell_id", String.valueOf(e.getKey()));
                o.addProperty("remaining_ticks", rem);
                int total = ReflectUtil.asInt(ReflectUtil.invoke(cdInst, "getSpellCooldown"), 0);
                if (total > 0) o.addProperty("total_ticks", total);
                arr.add(o);
            }
        }
        return arr;
    }

    private void addSpellContainerIfPresent(GameBridge bridge, Object stack, String location, JsonArray out) {
        if (stack == null || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), true)) return;
        JsonObject container = inspectSpellContainer(stack);
        if (container == null) return;
        JsonObject itemJson = bridge.serializeItemStackObject(stack);
        itemJson.addProperty("location", location);
        itemJson.add("spell_container", container);
        out.add(itemJson);
    }

    private static JsonObject inspectSpellContainer(Object stack) {
        Class<?> scCls = ReflectUtil.findClass("io.redspace.ironsspellbooks.api.spells.ISpellContainer");
        Class<?> stackCls = ReflectUtil.findClass("net.minecraft.world.item.ItemStack");
        if (scCls == null || stackCls == null) return null;

        Object isSc = ReflectUtil.invokeStatic(scCls, "isSpellContainer", new Class<?>[]{stackCls}, stack);
        if (isSc instanceof Boolean b && !b) return null;

        Object sc = ReflectUtil.invokeStatic(scCls, "get", new Class<?>[]{stackCls}, stack);
        if (sc == null) return null;

        Object isEmpty = ReflectUtil.invoke(sc, "isEmpty");
        int maxSpells = ReflectUtil.asInt(ReflectUtil.invoke(sc, "getMaxSpellCount"), 0);
        int activeCount = ReflectUtil.asInt(ReflectUtil.invoke(sc, "getActiveSpellCount"), 0);
        if ((isEmpty instanceof Boolean b && b) && maxSpells <= 0 && activeCount <= 0) return null;

        JsonObject cj = new JsonObject();
        cj.addProperty("max_spells", maxSpells);
        cj.addProperty("active_spells", activeCount);
        Object spellWheel = ReflectUtil.invoke(sc, "isSpellWheel");
        if (spellWheel instanceof Boolean b) cj.addProperty("spell_wheel", b);

        JsonArray spellsArr = new JsonArray();
        Object allSpells = ReflectUtil.invoke(sc, "getAllSpells");
        if (allSpells instanceof Object[] arr) {
            for (int i = 0; i < arr.length; i++) {
                JsonObject sj = serializeSpellData(arr[i], i);
                if (sj != null) spellsArr.add(sj);
            }
        } else if (allSpells instanceof Collection<?> col) {
            int idx = 0;
            for (Object sd : col) {
                JsonObject sj = serializeSpellData(sd, idx++);
                if (sj != null) spellsArr.add(sj);
            }
        }
        cj.add("spells", spellsArr);
        return cj;
    }

    private static JsonObject serializeSpellData(Object spellData, int slotIndex) {
        if (spellData == null) return null;
        Object spell = ReflectUtil.invoke(spellData, "getSpell");
        if (spell == null) return null;
        Object spellId = ReflectUtil.invoke(spell, "getSpellId");
        String sid = spellId != null ? spellId.toString() : spell.toString();
        if (sid.endsWith(":none") || sid.equals("none")) return null;

        int level = ReflectUtil.asInt(ReflectUtil.invoke(spellData, "getLevel"), 1);
        JsonObject sj = new JsonObject();
        sj.addProperty("slot", slotIndex);
        sj.addProperty("spell_id", sid);
        Object name = ReflectUtil.invoke(spell, "getSpellName");
        if (name != null) sj.addProperty("name", name.toString());
        sj.addProperty("level", level);
        Object locked = ReflectUtil.invoke(spellData, "isLocked");
        if (locked instanceof Boolean b) sj.addProperty("locked", b);
        Object manaCost = ReflectUtil.invoke(spell, "getManaCost", new Class<?>[]{int.class}, level);
        if (manaCost instanceof Number n) sj.addProperty("mana_cost", n.intValue());
        Object castType = ReflectUtil.invoke(spell, "getCastType");
        if (castType != null) sj.addProperty("cast_type", castType.toString());
        Object school = ReflectUtil.invoke(spell, "getSchoolType");
        if (school != null) {
            Object schoolId = ReflectUtil.invoke(school, "getId");
            sj.addProperty("school", schoolId != null ? schoolId.toString() : school.toString());
        }
        Object rarity = ReflectUtil.invoke(spell, "getRarity", new Class<?>[]{int.class}, level);
        if (rarity != null) sj.addProperty("rarity", rarity.toString());
        return sj;
    }

    private static JsonArray readItemCollectionOrHandler(GameBridge bridge, Object obj) {
        JsonArray arr = new JsonArray();
        if (obj instanceof Collection<?> col) {
            int idx = 0;
            for (Object st : col) {
                if (st != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) {
                    JsonObject item = bridge.serializeItemStackObject(st);
                    item.addProperty("slot", idx);
                    arr.add(item);
                }
                idx++;
            }
            return arr;
        }
        Object slotsObj = ReflectUtil.invoke(obj, "getSlots");
        if (slotsObj instanceof Number n) {
            int slots = Math.min(n.intValue(), 64);
            for (int i = 0; i < slots; i++) {
                Object st = ReflectUtil.invoke(obj, "getStackInSlot", new Class<?>[]{int.class}, i);
                if (st != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) {
                    JsonObject item = bridge.serializeItemStackObject(st);
                    item.addProperty("slot", i);
                    arr.add(item);
                }
            }
        }
        return arr;
    }
}
