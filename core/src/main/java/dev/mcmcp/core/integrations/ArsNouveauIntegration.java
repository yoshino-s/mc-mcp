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
import java.util.Optional;

/**
 * Conditional integration for Ars Nouveau / 新生魔艺 (MC 1.20.x & 1.21.x).
 * Inspects:
 * - Blocks: Source Jars, Sourcelinks, Source Relays & Splitters (single + multi links),
 *   Enchanting Apparatus + surrounding Pedestals, Imbuement Chambers, Containment/Mob Jars,
 *   Storage Lecterns, Spell Turrets, Ritual Braziers, and Drygmy/Whirlisprig/Starbuncle tiles.
 * - Player Magic: Current/Max Mana, Mana Regen, Glyph Bonus, Book Tier, equipped/held Spellbook
 *   configured spell slots & glyphs, and unlocked known glyphs.
 */
public final class ArsNouveauIntegration implements ModIntegration {

    @Override
    public String id() {
        return "ars_nouveau";
    }

    @Override
    public String displayName() {
        return "Ars Nouveau";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("ars_nouveau");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("ars_nouveau");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "ars_get_block_info",
                "[Ars Nouveau / 新生魔艺] Inspect an Ars Nouveau block (Source Jar, Sourcelink, Relay/Splitter links, Enchanting Apparatus + pedestals, Imbuement Chamber, Mob/Containment Jar, Storage Lectern, Spell Turret, Ritual Brazier). Omit coords to inspect open UI or crosshair block.",
                "ars_nouveau",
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
                "ars_get_player_magic",
                "[Ars Nouveau / 新生魔艺] Inspect the player's Ars Nouveau magic state: current/max mana, mana regen, glyph bonus, book tier, equipped/held Spellbook slots & spell glyphs, and known unlocked glyphs.",
                "ars_nouveau",
                JsonHelper.objectSchema()
                        .boolProp("include_known_glyphs", "Include list of all unlocked glyph IDs (default false, count is always included)")
                        .build(),
                args -> McpToolResult.json(getPlayerMagic(
                        bridge,
                        JsonHelper.getBoolean(args, "include_known_glyphs", false)))
        ));

        return List.of("ars_get_block_info", "ars_get_player_magic");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("arsnouveau") && !cls.contains("ars_")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_ars_nouveau", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_ars_nouveau", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Source storage (ISourceTile / AbstractSourceMachine)
            Object source = ReflectUtil.invoke(be, "getSource");
            Object maxSource = ReflectUtil.invoke(be, "getMaxSource");
            if (source instanceof Number || maxSource instanceof Number) {
                JsonObject s = new JsonObject();
                long cur = ReflectUtil.asLong(source, 0);
                long max = ReflectUtil.asLong(maxSource, 0);
                s.addProperty("stored", cur);
                s.addProperty("capacity", max);
                if (max > 0) s.addProperty("percent", Math.round(cur * 10000.0 / max) / 100.0);
                Object rate = ReflectUtil.invoke(be, "getTransferRate");
                if (rate instanceof Number n) s.addProperty("transfer_rate", n.intValue());
                out.add("source", s);
            }

            // 2. Relay links (single toPos/fromPos AND Splitter toList/fromList)
            Object toPos = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getToPos"), ReflectUtil.getField(be, "toPos"));
            Object fromPos = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getFromPos"), ReflectUtil.getField(be, "fromPos"));
            if (toPos != null) out.addProperty("linked_to", formatBlockPos(toPos));
            if (fromPos != null) out.addProperty("linked_from", formatBlockPos(fromPos));

            Object toList = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getToList"), ReflectUtil.getField(be, "toList"));
            if (toList instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray arr = new JsonArray();
                for (Object p : col) if (p != null) arr.add(formatBlockPos(p));
                out.add("linked_to_list", arr);
            }
            Object fromList = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getFromList"), ReflectUtil.getField(be, "fromList"));
            if (fromList instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray arr = new JsonArray();
                for (Object p : col) if (p != null) arr.add(formatBlockPos(p));
                out.add("linked_from_list", arr);
            }

            Object disabled = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "isDisabled"), ReflectUtil.getField(be, "disabled"));
            if (disabled instanceof Boolean b) out.addProperty("disabled", b);

            // 3. Enchanting Apparatus / Imbuement Chamber / Pedestal state
            Object crafting = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "isCrafting"),
                    ReflectUtil.getField(be, "draining"));
            if (crafting instanceof Boolean b) out.addProperty("crafting", b);
            Object counter = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "counter"),
                    ReflectUtil.getField(be, "progress"));
            if (counter instanceof Number n) out.addProperty("progress_ticks", n.intValue());

            Object stack = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getStack"),
                    ReflectUtil.getField(be, "stack"));
            if (stack != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), true)) {
                out.add("held_item", bridge.serializeItemStackObject(stack));
            }

            // Surrounding pedestals for Enchanting Apparatus / Imbuement Chamber
            Object pedestalItems = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getPedestalItems"),
                    ReflectUtil.invoke(be, "pedestalList"));
            if (pedestalItems instanceof Collection<?> pCol && !pCol.isEmpty()) {
                JsonArray pArr = new JsonArray();
                for (Object elem : pCol) {
                    if (elem == null) continue;
                    if (elem.getClass().getName().contains("ItemStack")) {
                        if (!ReflectUtil.asBoolean(ReflectUtil.invoke(elem, "isEmpty"), true)) {
                            pArr.add(bridge.serializeItemStackObject(elem));
                        }
                    } else if (elem.getClass().getName().contains("BlockPos")) {
                        pArr.add(formatBlockPos(elem));
                    } else {
                        Object pStack = ReflectUtil.invoke(elem, "getStack");
                        if (pStack != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(pStack, "isEmpty"), true)) {
                            pArr.add(bridge.serializeItemStackObject(pStack));
                        }
                    }
                }
                if (!pArr.isEmpty()) out.add("pedestals", pArr);
            }

            // 4. Mob Jar / Containment Jar entity
            Object jarEntity = ReflectUtil.invoke(be, "getEntity");
            if (jarEntity != null) {
                JsonObject ej = new JsonObject();
                Object etype = ReflectUtil.invoke(jarEntity, "getType");
                if (etype != null) ej.addProperty("type", etype.toString());
                Object ename = ReflectUtil.invoke(jarEntity, "getDisplayName");
                if (ename != null) ej.addProperty("name", bridge.extractTextFromComponent(ename));
                Object hp = ReflectUtil.invoke(jarEntity, "getHealth");
                if (hp instanceof Number n) ej.addProperty("health", n.floatValue());
                out.add("contained_entity", ej);
            }

            // 5. Ritual Brazier
            Object ritual = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getRitual"), ReflectUtil.getField(be, "ritual"));
            if (ritual != null) {
                JsonObject rj = new JsonObject();
                Object rid = ReflectUtil.invoke(ritual, "getRegistryName");
                if (rid == null) rid = ReflectUtil.invoke(ritual, "getID");
                if (rid != null) rj.addProperty("id", rid.toString());
                Object rName = ReflectUtil.invoke(ritual, "getName");
                if (rName != null) rj.addProperty("name", rName.toString());
                Object running = ReflectUtil.invoke(ritual, "isRunning");
                if (running instanceof Boolean b) rj.addProperty("running", b);
                Object needsSource = ReflectUtil.invoke(ritual, "needsSourceNow");
                if (needsSource instanceof Boolean b) rj.addProperty("needs_source", b);
                out.add("ritual", rj);
            }

            // 6. Spell Turret spellCaster
            Object turretCaster = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getSpellCaster"),
                    ReflectUtil.getField(be, "spellCaster"));
            if (turretCaster != null) {
                JsonObject spellJson = serializeSpellCaster(turretCaster);
                if (spellJson != null) out.add("spell_caster", spellJson);
            }

            // 7. Storage Lectern linked inventories & bookwyrms
            Object linkedTabs = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "connectedInventories"),
                    ReflectUtil.invoke(be, "getConnectedInventories"));
            if (linkedTabs instanceof Collection<?> invCol) {
                out.addProperty("connected_inventory_count", invCol.size());
            }
            Object bookwyrms = ReflectUtil.getField(be, "bookwyrmEntities");
            if (bookwyrms instanceof Collection<?> bwCol) {
                out.addProperty("bookwyrm_count", bwCol.size());
            }

            // 8. Drygmy / Whirlisprig / Starbuncle / Sourcelink extra fields
            Object mood = ReflectUtil.getField(be, "moodScore");
            if (mood instanceof Number n) out.addProperty("mood_score", n.intValue());
            Object progress = ReflectUtil.getField(be, "progress");
            if (progress instanceof Number n && !out.has("progress_ticks")) out.addProperty("progress", n.intValue());
            Object fuel = ReflectUtil.getField(be, "fuelTime");
            if (fuel instanceof Number n) out.addProperty("fuel_time", n.intValue());

            return out;
        });
    }

    private JsonObject getPlayerMagic(GameBridge bridge, boolean includeKnownGlyphs) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object player = bridge.getServerPlayerObject();
            if (player == null) player = bridge.getClientPlayerObject();
            if (player == null) throw new IllegalStateException("No active player available.");

            JsonObject out = new JsonObject();
            out.addProperty("mod", "ars_nouveau");

            // 1. Mana capability (CapabilityRegistry.getMana(LivingEntity))
            Class<?> capRegCls = ReflectUtil.findClass("com.hollingsworth.arsnouveau.setup.registry.CapabilityRegistry");
            if (capRegCls == null) {
                capRegCls = ReflectUtil.findClass("com.hollingsworth.arsnouveau.common.capability.CapabilityRegistry");
            }
            Class<?> livingCls = ReflectUtil.findClass("net.minecraft.world.entity.LivingEntity");
            Class<?> playerCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");

            Object manaCap = null;
            if (capRegCls != null && livingCls != null) {
                Object raw = ReflectUtil.invokeStatic(capRegCls, "getMana", new Class<?>[]{livingCls}, player);
                manaCap = unwrapOptionalOrLazy(raw);
            }
            if (manaCap != null) {
                JsonObject mana = new JsonObject();
                Object cur = ReflectUtil.invoke(manaCap, "getCurrentMana");
                Object max = ReflectUtil.invoke(manaCap, "getMaxMana");
                Object regen = ReflectUtil.invoke(manaCap, "getManaRegen");
                Object glyphBonus = ReflectUtil.invoke(manaCap, "getGlyphBonus");
                Object bookTier = ReflectUtil.invoke(manaCap, "getBookTier");
                if (cur instanceof Number n) mana.addProperty("current", Math.round(n.doubleValue() * 100.0) / 100.0);
                if (max instanceof Number n) mana.addProperty("max", n.intValue());
                if (cur instanceof Number c && max instanceof Number m && m.intValue() > 0) {
                    mana.addProperty("percent", Math.round(c.doubleValue() * 10000.0 / m.intValue()) / 100.0);
                }
                if (regen instanceof Number n) mana.addProperty("regen_per_sec", Math.round(n.doubleValue() * 100.0) / 100.0);
                if (glyphBonus instanceof Number n) mana.addProperty("glyph_bonus", n.intValue());
                if (bookTier instanceof Number n) mana.addProperty("book_tier", n.intValue());
                out.add("mana", mana);
            }

            // 2. Player known glyphs (CapabilityRegistry.getPlayerDataCap)
            if (capRegCls != null && playerCls != null) {
                Object rawP = ReflectUtil.invokeStatic(capRegCls, "getPlayerDataCap", new Class<?>[]{playerCls}, player);
                Object pCap = unwrapOptionalOrLazy(rawP);
                if (pCap != null) {
                    Object glyphs = ReflectUtil.invoke(pCap, "getKnownGlyphs");
                    if (glyphs instanceof Collection<?> col) {
                        out.addProperty("known_glyph_count", col.size());
                        if (includeKnownGlyphs) {
                            JsonArray gArr = new JsonArray();
                            for (Object g : col) {
                                if (g == null) continue;
                                Object id = ReflectUtil.invoke(g, "getRegistryName");
                                gArr.add(id != null ? id.toString() : g.toString());
                            }
                            out.add("known_glyphs", gArr);
                        }
                    }
                }
            }

            // 3. Scan mainhand, offhand, and hotbar/inventory for Spellbooks or Caster items
            JsonArray spellbooks = new JsonArray();
            Class<?> casterUtilCls = ReflectUtil.findClass("com.hollingsworth.arsnouveau.api.util.CasterUtil");
            Class<?> stackCls = ReflectUtil.findClass("net.minecraft.world.item.ItemStack");

            Object mainHand = ReflectUtil.invoke(player, "getMainHandItem");
            Object offHand = ReflectUtil.invoke(player, "getOffhandItem");
            inspectCasterStack(bridge, casterUtilCls, stackCls, mainHand, "mainhand", spellbooks);
            inspectCasterStack(bridge, casterUtilCls, stackCls, offHand, "offhand", spellbooks);

            Object inv = ReflectUtil.invoke(player, "getInventory");
            if (inv != null) {
                int size = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getContainerSize"), 0);
                for (int i = 0; i < Math.min(size, 36); i++) {
                    Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                    if (st == null || st == mainHand || st == offHand) continue;
                    if (ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
                    Object item = ReflectUtil.invoke(st, "getItem");
                    if (item != null && item.getClass().getName().contains("arsnouveau")) {
                        inspectCasterStack(bridge, casterUtilCls, stackCls, st, "slot:" + i, spellbooks);
                    }
                }
            }
            out.add("spell_casters", spellbooks);
            return out;
        });
    }

    private void inspectCasterStack(GameBridge bridge, Class<?> casterUtilCls, Class<?> stackCls,
                                    Object stack, String location, JsonArray outArr) {
        if (stack == null || ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), true)) return;
        Object caster = null;
        if (casterUtilCls != null && stackCls != null) {
            caster = ReflectUtil.invokeStatic(casterUtilCls, "getCaster", new Class<?>[]{stackCls}, stack);
        }
        if (caster == null) return;
        // Skip empty non-caster wrappers
        Object maxSlots = ReflectUtil.invoke(caster, "getMaxSlots");
        Object currentSlot = ReflectUtil.invoke(caster, "getCurrentSlot");
        if (maxSlots == null && currentSlot == null) return;

        JsonObject itemJson = bridge.serializeItemStackObject(stack);
        itemJson.addProperty("location", location);
        JsonObject casterJson = serializeSpellCaster(caster);
        if (casterJson != null) itemJson.add("caster", casterJson);
        outArr.add(itemJson);
    }

    private static JsonObject serializeSpellCaster(Object caster) {
        if (caster == null) return null;
        JsonObject cj = new JsonObject();
        Object curSlot = ReflectUtil.invoke(caster, "getCurrentSlot");
        if (curSlot instanceof Number n) cj.addProperty("current_slot", n.intValue());
        Object maxSlots = ReflectUtil.invoke(caster, "getMaxSlots");
        if (maxSlots instanceof Number n) cj.addProperty("max_slots", n.intValue());
        Object curName = ReflectUtil.invoke(caster, "getSpellName");
        if (curName != null && !curName.toString().isBlank()) cj.addProperty("active_spell_name", curName.toString());

        Object activeSpell = ReflectUtil.invoke(caster, "getSpell");
        if (activeSpell != null) {
            JsonObject sj = serializeSpell(activeSpell);
            if (sj != null) cj.add("active_spell", sj);
        }

        int slots = ReflectUtil.asInt(maxSlots, 0);
        if (slots > 0) {
            JsonArray slotsArr = new JsonArray();
            for (int i = 0; i < Math.min(slots, 10); i++) {
                Object sp = ReflectUtil.invoke(caster, "getSpell", new Class<?>[]{int.class}, i);
                if (sp == null) continue;
                JsonObject sj = serializeSpell(sp);
                if (sj == null) continue;
                sj.addProperty("slot", i);
                Object spName = ReflectUtil.invoke(caster, "getSpellName", new Class<?>[]{int.class}, i);
                if (spName != null && !spName.toString().isBlank()) sj.addProperty("name", spName.toString());
                slotsArr.add(sj);
            }
            if (!slotsArr.isEmpty()) cj.add("slots", slotsArr);
        }
        return cj;
    }

    private static JsonObject serializeSpell(Object spell) {
        if (spell == null) return null;
        Object isEmpty = ReflectUtil.invoke(spell, "isEmpty");
        if (isEmpty instanceof Boolean b && b) return null;
        JsonObject sj = new JsonObject();
        Object name = ReflectUtil.invoke(spell, "name");
        if (name == null) name = ReflectUtil.getField(spell, "name");
        if (name != null && !name.toString().isBlank()) sj.addProperty("name", name.toString());
        Object cost = ReflectUtil.invoke(spell, "getCost");
        if (cost instanceof Number n) sj.addProperty("mana_cost", n.intValue());

        Object recipe = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(spell, "unsafeList"),
                ReflectUtil.getField(spell, "recipe"));
        if (recipe instanceof Collection<?> col && !col.isEmpty()) {
            JsonArray glyphs = new JsonArray();
            for (Object part : col) {
                if (part == null) continue;
                Object id = ReflectUtil.invoke(part, "getRegistryName");
                Object pname = ReflectUtil.invoke(part, "getName");
                glyphs.add(id != null ? id.toString() : (pname != null ? pname.toString() : part.toString()));
            }
            sj.add("glyphs", glyphs);
        }
        return sj;
    }

    private static Object unwrapOptionalOrLazy(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Optional<?> opt) return opt.orElse(null);
        // Forge LazyOptional
        Object resolved = ReflectUtil.invoke(raw, "orElse", new Class<?>[]{Object.class}, (Object) null);
        if (resolved != null) return resolved;
        if (ReflectUtil.hasMethod(raw, "isPresent")) {
            Object opt = ReflectUtil.invoke(raw, "resolve");
            if (opt instanceof Optional<?> o) return o.orElse(null);
        }
        return raw;
    }

    private static String formatBlockPos(Object pos) {
        int x = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
        int z = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
        return x + ", " + y + ", " + z;
    }
}
