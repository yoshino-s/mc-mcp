package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
 * Optional Useless Mod (无用之物 / SorrowMist/UselessMod) integration (pure reflection).
 *
 * Covers:
 * - Machine inspection: Advanced Alloy Furnace (single & multiblock), Ore Generator, Thermostat, Creator Doll.
 * - Carried EndlessBeafItem (造化杖 / Endless Beef Staff) full state inspection, mode toggling/configuration,
 *   and direct wand action execution (teleport, summon lightning, kill aura pulse, enchant refresh, use on block/entity).
 */
public final class UselessModIntegration implements ModIntegration {
    static final String UCOMPONENTS_CLASS = "com.sorrowmist.useless.core.component.UComponents";
    static final String ENDLESS_BEAF_CLASS = "com.sorrowmist.useless.content.items.EndlessBeafItem";
    static final String ENCHANT_MODE_CLASS = "com.sorrowmist.useless.api.enums.tool.EnchantMode";
    static final String TOOL_TYPE_MODE_CLASS = "com.sorrowmist.useless.api.enums.tool.ToolTypeMode";
    static final String WAND_CORE_MODE_CLASS = "com.sorrowmist.useless.api.enums.tool.ConstructionWandCoreMode";

    /** Maps friendly snake_case mode names to UComponents DeferredHolder field names. */
    static final Map<String, String> BOOL_COMPONENT_FIELDS = new LinkedHashMap<>();
    static {
        BOOL_COMPONENT_FIELDS.put("enhanced_chain_mining", "EnhancedChainMiningComponent");
        BOOL_COMPONENT_FIELDS.put("force_mining", "ForceMiningComponent");
        BOOL_COMPONENT_FIELDS.put("auto_smelt", "AutoSmeltComponent");
        BOOL_COMPONENT_FIELDS.put("ae_storage_priority", "AEStoragePriorityComponent");
        BOOL_COMPONENT_FIELDS.put("ae_network_connect", "AeNetworkConnectComponent");
        BOOL_COMPONENT_FIELDS.put("wrench_tag", "WrenchTagEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("construction_wand", "ConstructionWandEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("force_kill", "ForceKillEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("time_acceleration", "BeefTimeAccelerationEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("entity_time_acceleration", "BeefEntityTimeAccelerationComponent");
        BOOL_COMPONENT_FIELDS.put("invulnerability", "BeefInvulnerabilityEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("advanced_stealth", "BeefAdvancedStealthEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("capture", "BeefCaptureEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("malum_spirit", "BeefMalumSpiritEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("mystical_agriculture", "BeefMysticalAgricultureEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("beheading", "BeefBeheadingEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("teleport", "BeefTeleportEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("aoe_damage", "BeefAoeDamageEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("magnet", "BeefMagnetEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("kill_aura", "BeefKillAuraComponent");
        BOOL_COMPONENT_FIELDS.put("protect_mode", "BeefProtectModeComponent");
        BOOL_COMPONENT_FIELDS.put("farmland_mode", "BeefFarmlandModeComponent");
        BOOL_COMPONENT_FIELDS.put("crop_harvest", "BeefCropHarvestComponent");
        BOOL_COMPONENT_FIELDS.put("shears", "BeefShearsComponent");
        BOOL_COMPONENT_FIELDS.put("flint_and_steel", "BeefFlintAndSteelComponent");
        BOOL_COMPONENT_FIELDS.put("ritual_satchel", "BeefRitualSatchelComponent");
        BOOL_COMPONENT_FIELDS.put("ripen", "BeefRipenComponent");
        BOOL_COMPONENT_FIELDS.put("auto_click", "BeefAutoClickComponent");
        BOOL_COMPONENT_FIELDS.put("force_grow", "BeefForceGrowComponent");
        BOOL_COMPONENT_FIELDS.put("wireless_logistics", "StaffLinkEnabledComponent");
        BOOL_COMPONENT_FIELDS.put("exdeorum_crook", "ExDeorumCrookComponent");
        BOOL_COMPONENT_FIELDS.put("exdeorum_hammer", "ExDeorumHammerComponent");
        BOOL_COMPONENT_FIELDS.put("exdeorum_compressed_hammer", "ExDeorumCompressedHammerComponent");
    }

    @Override public String id() { return "useless_mod"; }
    @Override public String displayName() { return "Useless Mod (无用之物)"; }
    @Override public List<String> requiredModIds() { return List.of("useless_mod"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("useless_mod")
                || bridge.isModLoaded("useless")
                || ReflectUtil.hasClass(ENDLESS_BEAF_CLASS);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "useless_inspect_machine",
                "[Useless Mod] Inspect a Useless Mod (无用之物) machine at (x, y, z), open UI, or crosshair: Advanced Alloy Furnace (tier, energy, progress, parallel, mold, face IO, fluid/chemical tanks, AE2 tasks), Ore Generator, Thermostat, or Creator Doll.",
                "useless_mod",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(inspectMachine(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));

        registry.register(new McpTool(
                "useless_wand_inspect",
                "[Useless Mod] Inspect the Useless Mod staff/wand (造化杖 / EndlessBeafItem, including Useless Stretcher WondrousStaffItem) carried by the player: checks mainhand/offhand/inventory and lists all 33 mode toggles, enchant mode, tool type mode, construction wand core, wireless AE/logistics links, and stretcher extensions if present.",
                "useless_mod",
                JsonHelper.objectSchema()
                        .stringProp("slot", "Optional inventory location: 'auto' (default, searches mainhand->offhand->inventory), 'mainhand', 'offhand', or slot index '0'..'35'")
                        .build(),
                args -> McpToolResult.json(inspectWand(bridge, JsonHelper.getString(args, "slot", "auto")))
        ));

        registry.register(new McpTool(
                "useless_wand_configure",
                "[Useless Mod] Configure modes on a Useless Mod wand/staff (造化杖 / EndlessBeafItem) carried by the player: toggle any of the 33 boolean modes (chain mining, force mining, auto smelt, time acceleration, entity time acceleration, construction wand, magnet, kill aura, teleport, capture, invulnerability, crop harvest, ripen, force grow, shears, flint_and_steel, ae_network_connect, wireless_logistics, etc.), set enchant_mode (silk_touch/fortune), tool_type_mode (none/wrench/screwdriver/mallet/crowbar/hammer/omnitool), or construction_wand_core (default/angel/destruction).",
                "useless_mod",
                JsonHelper.objectSchema()
                        .stringProp("slot", "Staff slot: 'auto' (default), 'mainhand', 'offhand', or slot index '0'..'35'")
                        .stringProp("mode", "Single boolean mode name to set (e.g. 'time_acceleration', 'magnet', 'kill_aura', 'teleport', 'construction_wand', 'crop_harvest', 'ripen', 'force_grow', 'wireless_logistics', 'ae_network_connect', 'auto_smelt', 'enhanced_chain_mining', 'force_mining', 'invulnerability', 'capture', 'shears', 'flint_and_steel', 'protect_mode', 'entity_time_acceleration')")
                        .boolProp("enabled", "Target boolean value for single 'mode'")
                        .objectProp("modes", "Batch map of boolean mode names to true/false values, e.g. {\"magnet\": true, \"time_acceleration\": true}")
                        .enumProp("enchant_mode", "Set enchant mode: 'silk_touch' or 'fortune'", List.of("silk_touch", "fortune"), false)
                        .enumProp("tool_type_mode", "Set tool type mode",
                                List.of("none_mode", "wrench_mode", "screwdriver_mode", "mallet_mode", "crowbar_mode", "hammer_mode", "omnitool_mode"), false)
                        .enumProp("construction_wand_core", "Set construction wand core mode",
                                List.of("default", "angel", "destruction"), false)
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    JsonObject modesBatch = (args.has("modes") && args.get("modes").isJsonObject())
                            ? args.getAsJsonObject("modes") : null;
                    Boolean singleEnabled = args.has("enabled") && !args.get("enabled").isJsonNull()
                            ? args.get("enabled").getAsBoolean() : null;
                    return McpToolResult.json(configureWand(
                            bridge,
                            JsonHelper.getString(args, "slot", "auto"),
                            JsonHelper.getString(args, "mode", null),
                            singleEnabled,
                            modesBatch,
                            JsonHelper.getString(args, "enchant_mode", null),
                            JsonHelper.getString(args, "tool_type_mode", null),
                            JsonHelper.getString(args, "construction_wand_core", null)));
                }
        ));

        registry.register(new McpTool(
                "useless_wand_action",
                "[Useless Mod] Execute a Useless Mod wand/staff (造化杖) action when carried by the player: 'teleport' (short blink), 'summon_lightning' (at block x,y,z), 'kill_aura_pulse' (trigger AOE attack sweep), 'refresh_enchantments', 'use_on_block' (right-click block with staff, optionally sneaking for time-accel/logistics/undo), or 'use_on_entity' (interact entity with staff, optionally sneaking for entity time-accel/capture).",
                "useless_mod",
                JsonHelper.objectSchema()
                        .enumProp("action", "Wand action to execute",
                                List.of("teleport", "summon_lightning", "kill_aura_pulse", "refresh_enchantments", "use_on_block", "use_on_entity"), true)
                        .stringProp("slot", "Staff slot: 'auto' (default), 'mainhand', 'offhand', or slot index '0'..'35'")
                        .intProp("x", "Target block X (for summon_lightning or use_on_block)")
                        .intProp("y", "Target block Y")
                        .intProp("z", "Target block Z")
                        .enumProp("face", "Block face for use_on_block (default 'up')", List.of("up", "down", "north", "south", "east", "west"), false)
                        .intProp("entity_id", "Target entity ID (for use_on_entity)")
                        .boolProp("sneak", "Hold Shift/sneak during use_on_block / use_on_entity (default false)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(executeWandAction(
                            bridge,
                            JsonHelper.getString(args, "action", ""),
                            JsonHelper.getString(args, "slot", "auto"),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"),
                            JsonHelper.getString(args, "face", "up"),
                            JsonHelper.getNullableInt(args, "entity_id"),
                            JsonHelper.getBoolean(args, "sneak", false)));
                }
        ));

        return List.of("useless_inspect_machine", "useless_wand_inspect", "useless_wand_configure", "useless_wand_action");
    }

    // --- Machine Inspection ---

    private static JsonObject inspectMachine(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            JsonObject out = new JsonObject();
            IntegrationHelper.addCommonHeader(be, out);

            Object tier = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getFurnaceTier"),
                    ReflectUtil.invoke(be, "getMachineTier"));
            if (tier instanceof Number n) out.addProperty("tier", n.intValue());

            Object energy = ReflectUtil.invoke(be, "getEnergy");
            Object maxEnergy = ReflectUtil.invoke(be, "getMaxEnergy");
            if (energy instanceof Number en) out.addProperty("energy", en.longValue());
            if (maxEnergy instanceof Number mn) {
                out.addProperty("max_energy", mn.longValue());
                if (energy instanceof Number en && mn.longValue() > 0) {
                    out.addProperty("energy_pct", Math.round((en.longValue() * 10000.0) / mn.longValue()) / 100.0);
                }
            }
            Object maxReceive = ReflectUtil.invoke(be, "getEnergyMaxReceive");
            if (maxReceive instanceof Number n) out.addProperty("energy_max_receive", n.longValue());

            Object progress = ReflectUtil.invoke(be, "getProgress");
            Object maxProgress = ReflectUtil.invoke(be, "getMaxProgress");
            if (progress instanceof Number p) out.addProperty("progress", p.intValue());
            if (maxProgress instanceof Number mp) {
                out.addProperty("max_progress", mp.intValue());
                if (progress instanceof Number p && mp.intValue() > 0) {
                    out.addProperty("progress_pct", Math.round((p.intValue() * 10000.0) / mp.intValue()) / 100.0);
                }
            }

            Object active = ReflectUtil.invoke(be, "isActive");
            if (active instanceof Boolean b) out.addProperty("active", b);
            Object autoIn = ReflectUtil.invoke(be, "isAutoInputEnabled");
            if (autoIn instanceof Boolean b) out.addProperty("auto_input", b);
            Object autoOut = ReflectUtil.invoke(be, "isAutoOutputEnabled");
            if (autoOut instanceof Boolean b) out.addProperty("auto_output", b);
            Object rsMode = ReflectUtil.invoke(be, "getRedstoneControlMode");
            if (rsMode != null) out.addProperty("redstone_mode", rsMode.toString());
            Object rsBlocked = ReflectUtil.invoke(be, "isRedstoneBlocked");
            if (rsBlocked instanceof Boolean b) out.addProperty("redstone_blocked", b);
            Object hasMold = ReflectUtil.invoke(be, "hasMold");
            if (hasMold instanceof Boolean b) out.addProperty("has_mold", b);
            Object parallel = ReflectUtil.invoke(be, "getCatalystMaxParallel");
            if (parallel instanceof Number n) out.addProperty("catalyst_max_parallel", n.intValue());
            Object returnToAe = ReflectUtil.invoke(be, "isReturnOutputToAe");
            if (returnToAe instanceof Boolean b) out.addProperty("return_output_to_ae", b);

            Object aeTasks = ReflectUtil.invoke(be, "getActiveAETaskCount");
            Object aeMaxTasks = ReflectUtil.invoke(be, "getMaxAETaskCount");
            if (aeTasks instanceof Number || aeMaxTasks instanceof Number) {
                JsonObject ae = new JsonObject();
                if (aeTasks instanceof Number n) ae.addProperty("active_tasks", n.intValue());
                if (aeMaxTasks instanceof Number n) ae.addProperty("max_tasks", n.intValue());
                Object aeProg = ReflectUtil.invoke(be, "getTotalAEProgress");
                Object aeMaxProg = ReflectUtil.invoke(be, "getTotalAEMaxProgress");
                if (aeProg instanceof Number n) ae.addProperty("total_progress", n.intValue());
                if (aeMaxProg instanceof Number n) ae.addProperty("total_max_progress", n.intValue());
                out.add("ae_tasks", ae);
            }

            Object faceModes = ReflectUtil.invoke(be, "getFaceModes");
            if (faceModes != null && faceModes.getClass().isArray()) {
                JsonArray fmArr = new JsonArray();
                int len = java.lang.reflect.Array.getLength(faceModes);
                for (int i = 0; i < len; i++) {
                    Object fm = java.lang.reflect.Array.get(faceModes, i);
                    fmArr.add(fm != null ? fm.toString() : "NONE");
                }
                out.add("face_modes", fmArr);
            }

            Object combinedFluid = ReflectUtil.invoke(be, "getCombinedFluidHandler");
            if (combinedFluid != null) {
                JsonArray tanks = IntegrationHelper.readFluidHandler(combinedFluid);
                if (tanks.size() > 0) out.add("fluid_tanks", tanks);
            }

            Object itemHandler = ReflectUtil.invoke(be, "getItemHandler");
            if (itemHandler != null) {
                JsonArray items = readItemHandler(bridge, itemHandler, 64);
                if (items.size() > 0) out.add("items", items);
            }

            for (String m : List.of("getTargetTemperature", "getTemperature", "getHeat", "getCurrentHeat", "getTargetHeat")) {
                Object val = ReflectUtil.invoke(be, m);
                if (val instanceof Number n) {
                    out.addProperty(m.substring(3).toLowerCase(Locale.ROOT), n);
                }
            }

            return out;
        });
    }

    // --- Wand Discovery, Inspection, Configuration, Actions ---

    record LocatedWand(Object stack, String location, int slotIndex, boolean isWondrousStaff) {}

    static LocatedWand findPlayerWand(Object player, String requestedSlot, boolean requireWondrousStaff) {
        if (player == null) return null;
        Class<?> endlessClass = ReflectUtil.findClass(ENDLESS_BEAF_CLASS);
        Class<?> wondrousClass = ReflectUtil.findClass(UselessStretcherIntegration.WONDROUS_STAFF_CLASS);
        if (endlessClass == null && wondrousClass == null) return null;

        String slotMode = requestedSlot != null ? requestedSlot.trim().toLowerCase(Locale.ROOT) : "auto";
        if ("mainhand".equals(slotMode) || "main".equals(slotMode)) {
            Object st = ReflectUtil.invoke(player, "getMainHandItem");
            return matchWand(st, "mainhand", -1, endlessClass, wondrousClass, requireWondrousStaff);
        }
        if ("offhand".equals(slotMode) || "off".equals(slotMode)) {
            Object st = ReflectUtil.invoke(player, "getOffhandItem");
            return matchWand(st, "offhand", -1, endlessClass, wondrousClass, requireWondrousStaff);
        }

        Object inv = ReflectUtil.invoke(player, "getInventory");
        if (!"auto".equals(slotMode) && !slotMode.isEmpty()) {
            try {
                int idx = Integer.parseInt(slotMode);
                if (inv != null) {
                    Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, idx);
                    return matchWand(st, "inventory:" + idx, idx, endlessClass, wondrousClass, requireWondrousStaff);
                }
            } catch (NumberFormatException ignored) {}
        }

        Object main = ReflectUtil.invoke(player, "getMainHandItem");
        LocatedWand w = matchWand(main, "mainhand", -1, endlessClass, wondrousClass, requireWondrousStaff);
        if (w != null) return w;

        Object off = ReflectUtil.invoke(player, "getOffhandItem");
        w = matchWand(off, "offhand", -1, endlessClass, wondrousClass, requireWondrousStaff);
        if (w != null) return w;

        if (inv != null) {
            int size = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getContainerSize"), 36);
            int limit = Math.min(size, 45);
            for (int i = 0; i < limit; i++) {
                Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                w = matchWand(st, i < 9 ? ("hotbar:" + i) : ("inventory:" + i), i, endlessClass, wondrousClass, requireWondrousStaff);
                if (w != null) return w;
            }
        }
        return null;
    }

    private static LocatedWand matchWand(Object stack, String location, int slotIndex,
                                         Class<?> endlessClass, Class<?> wondrousClass, boolean requireWondrous) {
        if (stack == null) return null;
        if (ReflectUtil.asBoolean(ReflectUtil.invoke(stack, "isEmpty"), false)) return null;
        Object item = ReflectUtil.invoke(stack, "getItem");
        if (item == null) return null;
        boolean isWondrous = wondrousClass != null && wondrousClass.isInstance(item);
        boolean isEndless = endlessClass != null && endlessClass.isInstance(item);
        if (requireWondrous) {
            return isWondrous ? new LocatedWand(stack, location, slotIndex, true) : null;
        }
        if (isWondrous || isEndless) {
            return new LocatedWand(stack, location, slotIndex, isWondrous);
        }
        return null;
    }

    static Object readDataComponent(Object stack, Class<?> componentsClass, String holderFieldName) {
        if (stack == null || componentsClass == null) return null;
        Object holder = ReflectUtil.getStaticField(componentsClass, holderFieldName);
        if (holder == null) return null;
        Object compType = ReflectUtil.invoke(holder, "get");
        if (compType == null) return null;
        Class<?> dcTypeCls = ReflectUtil.findClass("net.minecraft.core.component.DataComponentType");
        if (dcTypeCls == null) return null;
        return ReflectUtil.invoke(stack, "get", new Class<?>[]{dcTypeCls}, compType);
    }

    static boolean writeDataComponent(Object stack, Class<?> componentsClass, String holderFieldName, Object value) {
        if (stack == null || componentsClass == null) return false;
        Object holder = ReflectUtil.getStaticField(componentsClass, holderFieldName);
        if (holder == null) return false;
        Object compType = ReflectUtil.invoke(holder, "get");
        if (compType == null) return false;
        Class<?> dcTypeCls = ReflectUtil.findClass("net.minecraft.core.component.DataComponentType");
        if (dcTypeCls == null) return false;
        ReflectUtil.invoke(stack, "set", new Class<?>[]{dcTypeCls, Object.class}, compType, value);
        return true;
    }

    private static JsonObject inspectWand(GameBridge bridge, String requestedSlot) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object player = bridge.getServerPlayerObject();
            if (player == null) player = bridge.getClientPlayerObject();
            if (player == null) throw new IllegalStateException("No player in world.");

            LocatedWand located = findPlayerWand(player, requestedSlot, false);
            JsonObject out = new JsonObject();
            if (located == null) {
                out.addProperty("carrying_wand", false);
                out.addProperty("note", "Player is not carrying an EndlessBeafItem (造化杖) or WondrousStaffItem.");
                return out;
            }

            out.addProperty("carrying_wand", true);
            out.addProperty("location", located.location());
            if (located.slotIndex() >= 0) out.addProperty("slot_index", located.slotIndex());
            out.addProperty("is_wondrous_staff", located.isWondrousStaff());
            out.add("item", bridge.serializeItemStackObject(located.stack()));

            Class<?> uComp = ReflectUtil.findClass(UCOMPONENTS_CLASS);
            Object enchantMode = readDataComponent(located.stack(), uComp, "EnchantModeComponent");
            Object toolTypeMode = readDataComponent(located.stack(), uComp, "CurrentToolTypeComponent");
            Object wandCore = readDataComponent(located.stack(), uComp, "ConstructionWandCoreComponent");
            out.addProperty("enchant_mode", enchantMode != null ? enchantMode.toString() : "FORTUNE");
            out.addProperty("tool_type_mode", toolTypeMode != null ? toolTypeMode.toString() : "NONE_MODE");
            out.addProperty("construction_wand_core", wandCore != null ? wandCore.toString() : "DEFAULT");

            JsonObject modes = new JsonObject();
            JsonArray activeModes = new JsonArray();
            for (Map.Entry<String, String> entry : BOOL_COMPONENT_FIELDS.entrySet()) {
                Object val = readDataComponent(located.stack(), uComp, entry.getValue());
                boolean enabled = Boolean.TRUE.equals(val);
                modes.addProperty(entry.getKey(), enabled);
                if (enabled) activeModes.add(entry.getKey());
            }
            out.add("modes", modes);
            out.add("active_modes", activeModes);

            Object wirelessTarget = readDataComponent(located.stack(), uComp, "WIRELESS_LINK_TARGET");
            if (wirelessTarget != null) out.addProperty("wireless_link_target", wirelessTarget.toString());
            Object patternTarget = readDataComponent(located.stack(), uComp, "PATTERN_CONVERTER_LINK_TARGET");
            if (patternTarget != null) out.addProperty("pattern_converter_link_target", patternTarget.toString());

            Object linkNets = readDataComponent(located.stack(), uComp, "STAFF_LINK_NETWORKS");
            if (linkNets instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray nets = new JsonArray();
                for (Object id : col) nets.add(String.valueOf(id));
                out.add("staff_link_networks", nets);
                Object activeIdx = readDataComponent(located.stack(), uComp, "STAFF_LINK_ACTIVE");
                if (activeIdx instanceof Number n) out.addProperty("staff_link_active_index", n.intValue());
            }

            if (located.isWondrousStaff()) {
                out.add("stretcher_extensions", UselessStretcherIntegration.serializeStretcherComponents(located.stack()));
            }
            return out;
        });
    }

    private static JsonObject configureWand(GameBridge bridge, String requestedSlot,
                                            String singleMode, Boolean singleEnabled, JsonObject modesBatch,
                                            String enchantModeStr, String toolTypeModeStr, String wandCoreStr) throws Exception {
        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Modifying wand data components requires integrated or dedicated server access.");
        }
        return bridge.runOnServerThread(() -> {
            Object sp = bridge.getServerPlayerObject();
            if (sp == null) throw new IllegalStateException("No server player available.");

            LocatedWand located = findPlayerWand(sp, requestedSlot, false);
            if (located == null) {
                throw new IllegalStateException("Player is not carrying an EndlessBeafItem / WondrousStaffItem.");
            }
            Object stack = located.stack();
            Class<?> uComp = ReflectUtil.findClass(UCOMPONENTS_CLASS);
            if (uComp == null) throw new IllegalStateException("UComponents class not found.");

            JsonObject changed = new JsonObject();

            Map<String, Boolean> toApply = new LinkedHashMap<>();
            if (singleMode != null && !singleMode.isBlank()) {
                if (singleEnabled == null) throw new IllegalArgumentException("'enabled' boolean is required when 'mode' is specified.");
                toApply.put(singleMode.trim().toLowerCase(Locale.ROOT), singleEnabled);
            }
            if (modesBatch != null && modesBatch.size() > 0) {
                for (Map.Entry<String, JsonElement> e : modesBatch.entrySet()) {
                    if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
                        toApply.put(e.getKey().trim().toLowerCase(Locale.ROOT), e.getValue().getAsBoolean());
                    }
                }
            }

            for (Map.Entry<String, Boolean> e : toApply.entrySet()) {
                String modeName = e.getKey();
                boolean val = e.getValue();
                String fieldName = BOOL_COMPONENT_FIELDS.get(modeName);
                if (fieldName == null) {
                    throw new IllegalArgumentException("Unknown wand mode: '" + modeName + "'. Valid modes: " + BOOL_COMPONENT_FIELDS.keySet());
                }
                writeDataComponent(stack, uComp, fieldName, val);
                changed.addProperty(modeName, val);

                if (val) {
                    if ("ae_network_connect".equals(modeName)) {
                        writeDataComponent(stack, uComp, "BeefCropHarvestComponent", false);
                        writeDataComponent(stack, uComp, "BeefTimeAccelerationEnabledComponent", false);
                        writeDataComponent(stack, uComp, "ConstructionWandEnabledComponent", false);
                        writeDataComponent(stack, uComp, "StaffLinkEnabledComponent", false);
                    } else if ("wireless_logistics".equals(modeName)) {
                        writeDataComponent(stack, uComp, "BeefTimeAccelerationEnabledComponent", false);
                        writeDataComponent(stack, uComp, "ConstructionWandEnabledComponent", false);
                        writeDataComponent(stack, uComp, "AeNetworkConnectComponent", false);
                    } else if ("crop_harvest".equals(modeName)) {
                        writeDataComponent(stack, uComp, "AeNetworkConnectComponent", false);
                        writeDataComponent(stack, uComp, "BeefRitualSatchelComponent", false);
                    } else if ("ritual_satchel".equals(modeName)) {
                        writeDataComponent(stack, uComp, "BeefCropHarvestComponent", false);
                        writeDataComponent(stack, uComp, "ConstructionWandEnabledComponent", false);
                        writeDataComponent(stack, uComp, "AeNetworkConnectComponent", false);
                    } else if ("time_acceleration".equals(modeName) || "construction_wand".equals(modeName)) {
                        writeDataComponent(stack, uComp, "AeNetworkConnectComponent", false);
                        writeDataComponent(stack, uComp, "StaffLinkEnabledComponent", false);
                    }
                }
            }

            if (enchantModeStr != null && !enchantModeStr.isBlank()) {
                Object enumVal = findEnumConstant(ENCHANT_MODE_CLASS, enchantModeStr);
                if (enumVal == null) throw new IllegalArgumentException("Unknown enchant_mode: " + enchantModeStr);
                writeDataComponent(stack, uComp, "EnchantModeComponent", enumVal);
                Class<?> endlessCls = ReflectUtil.findClass(ENDLESS_BEAF_CLASS);
                Object lvl = ReflectUtil.invoke(sp, "level");
                if (endlessCls != null && lvl != null) {
                    ReflectUtil.invokeStatic(endlessCls, "refreshEnchantments",
                            new Class<?>[]{stack.getClass(), ReflectUtil.findClass("net.minecraft.world.level.Level")},
                            stack, lvl);
                }
                changed.addProperty("enchant_mode", enumVal.toString());
            }

            if (toolTypeModeStr != null && !toolTypeModeStr.isBlank()) {
                Object enumVal = findEnumConstant(TOOL_TYPE_MODE_CLASS, toolTypeModeStr);
                if (enumVal == null) throw new IllegalArgumentException("Unknown tool_type_mode: " + toolTypeModeStr);
                writeDataComponent(stack, uComp, "CurrentToolTypeComponent", enumVal);
                changed.addProperty("tool_type_mode", enumVal.toString());
            }

            if (wandCoreStr != null && !wandCoreStr.isBlank()) {
                Object enumVal = findEnumConstant(WAND_CORE_MODE_CLASS, wandCoreStr);
                if (enumVal == null) throw new IllegalArgumentException("Unknown construction_wand_core: " + wandCoreStr);
                writeDataComponent(stack, uComp, "ConstructionWandCoreComponent", enumVal);
                changed.addProperty("construction_wand_core", enumVal.toString());
            }

            Object menu = ReflectUtil.getField(sp, "containerMenu");
            if (menu != null) ReflectUtil.invoke(menu, "broadcastChanges");

            JsonObject out = new JsonObject();
            out.addProperty("updated", true);
            out.addProperty("location", located.location());
            out.add("changed", changed);
            return out;
        });
    }

    private static JsonObject executeWandAction(GameBridge bridge, String action, String requestedSlot,
                                                Integer x, Integer y, Integer z, String face,
                                                Integer entityId, boolean sneak) throws Exception {
        String act = action != null ? action.trim().toLowerCase(Locale.ROOT) : "";

        if ("use_on_block".equals(act)) {
            ensureWandInMainHandIfHotbar(bridge, requestedSlot);
            return bridge.clickBlock(x, y, z, "right", face, "main", sneak, true, 1);
        }
        if ("use_on_entity".equals(act)) {
            if (entityId == null) throw new IllegalArgumentException("entity_id is required for action='use_on_entity'.");
            ensureWandInMainHandIfHotbar(bridge, requestedSlot);
            return bridge.interactEntity(entityId, "main", sneak, true);
        }

        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Action '" + act + "' requires integrated or dedicated server access.");
        }

        return bridge.runOnServerThread(() -> {
            Object sp = bridge.getServerPlayerObject();
            if (sp == null) throw new IllegalStateException("No server player available.");
            LocatedWand located = findPlayerWand(sp, requestedSlot, false);
            if (located == null) {
                throw new IllegalStateException("Player is not carrying an EndlessBeafItem / WondrousStaffItem.");
            }
            Class<?> endlessCls = ReflectUtil.findClass(ENDLESS_BEAF_CLASS);
            if (endlessCls == null) throw new IllegalStateException("EndlessBeafItem class not found.");

            JsonObject out = new JsonObject();
            out.addProperty("action", act);
            out.addProperty("wand_location", located.location());

            switch (act) {
                case "teleport" -> {
                    Class<?> spCls = ReflectUtil.findClass("net.minecraft.server.level.ServerPlayer");
                    Class<?> lvlCls = ReflectUtil.findClass("net.minecraft.world.level.Level");
                    Class<?> plCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                    Object lvl = ReflectUtil.invoke(sp, "level");
                    Object res = null;
                    if (lvlCls != null && plCls != null) {
                        res = ReflectUtil.invokeStatic(endlessCls, "tryShortTeleport",
                                new Class<?>[]{lvlCls, plCls, located.stack().getClass()},
                                lvl, sp, located.stack());
                    }
                    if (res == null && spCls != null) {
                        ReflectUtil.invokeStatic(endlessCls, "performShortTeleport", new Class<?>[]{spCls}, sp);
                        res = "EXECUTED";
                    }
                    out.addProperty("result", String.valueOf(res));
                }
                case "summon_lightning" -> {
                    int[] coords = resolveCoordsOrCrosshair(bridge, x, y, z);
                    Object pos = bridge.getBlockPosObject(coords[0], coords[1], coords[2]);
                    Object lvl = ReflectUtil.invoke(sp, "level");
                    Class<?> lvlCls = ReflectUtil.findClass("net.minecraft.world.level.Level");
                    Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
                    Class<?> plCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                    Object res = ReflectUtil.invokeStatic(endlessCls, "trySummonLightningForCollector",
                            new Class<?>[]{lvlCls, bpCls, plCls}, lvl, pos, sp);
                    out.addProperty("x", coords[0]);
                    out.addProperty("y", coords[1]);
                    out.addProperty("z", coords[2]);
                    out.addProperty("result", String.valueOf(res));
                }
                case "kill_aura_pulse" -> {
                    Class<?> plCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                    ReflectUtil.invokeStatic(endlessCls, "tickKillAura",
                            new Class<?>[]{plCls, located.stack().getClass()}, sp, located.stack());
                    out.addProperty("executed", true);
                }
                case "refresh_enchantments" -> {
                    Object lvl = ReflectUtil.invoke(sp, "level");
                    Class<?> lvlCls = ReflectUtil.findClass("net.minecraft.world.level.Level");
                    ReflectUtil.invokeStatic(endlessCls, "refreshEnchantments",
                            new Class<?>[]{located.stack().getClass(), lvlCls}, located.stack(), lvl);
                    Object menu = ReflectUtil.getField(sp, "containerMenu");
                    if (menu != null) ReflectUtil.invoke(menu, "broadcastChanges");
                    out.addProperty("executed", true);
                }
                default -> throw new IllegalArgumentException("Unsupported wand action: " + act);
            }
            return out;
        });
    }

    static int[] resolveCoordsOrCrosshair(GameBridge bridge, Integer x, Integer y, Integer z) {
        if (x != null && y != null && z != null) {
            return new int[]{x, y, z};
        }
        int[] target = bridge.getTargetedBlockCoords(12.0);
        if (target != null) return target;
        throw new IllegalArgumentException("No (x, y, z) coordinates provided and no block targeted by crosshair.");
    }

    private static void ensureWandInMainHandIfHotbar(GameBridge bridge, String requestedSlot) throws Exception {
        bridge.runOnMainThread(() -> {
            Object lp = bridge.getClientPlayerObject();
            if (lp == null) return null;
            LocatedWand w = findPlayerWand(lp, requestedSlot, false);
            if (w == null) {
                throw new IllegalStateException("Player is not carrying an EndlessBeafItem / WondrousStaffItem.");
            }
            if (w.slotIndex() >= 0 && w.slotIndex() <= 8) {
                bridge.selectHotbar(w.slotIndex());
            }
            return null;
        });
    }

    static Object findEnumConstant(String className, String name) {
        Class<?> cls = ReflectUtil.findClass(className);
        if (cls == null || !cls.isEnum() || name == null) return null;
        String target = name.trim().toUpperCase(Locale.ROOT);
        for (Object c : cls.getEnumConstants()) {
            String cn = c.toString().toUpperCase(Locale.ROOT);
            if (cn.equals(target) || cn.equals(target + "_MODE")) return c;
        }
        return null;
    }

    private static JsonArray readItemHandler(GameBridge bridge, Object ih, int maxSlots) {
        JsonArray arr = new JsonArray();
        int slots = ReflectUtil.asInt(ReflectUtil.invoke(ih, "getSlots"), 0);
        for (int i = 0; i < Math.min(slots, maxSlots); i++) {
            Object st = ReflectUtil.invoke(ih, "getStackInSlot", new Class<?>[]{int.class}, i);
            if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), false)) continue;
            JsonObject item = bridge.serializeItemStackObject(st);
            if (item != null) {
                item.addProperty("slot", i);
                arr.add(item);
            }
        }
        return arr;
    }
}
