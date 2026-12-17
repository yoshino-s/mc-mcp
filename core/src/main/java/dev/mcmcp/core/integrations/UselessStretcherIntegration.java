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
import java.util.UUID;

/**
 * Optional Useless Stretcher (无用担架 / 21i0/UselessStretcher) integration (pure reflection).
 *
 * Covers:
 * - Extended staff (WondrousStaffItem) inspection, full parameter configuration, and direct actions:
 *   block/entity/dimension-time acceleration, permanent & no-throttle modes, entity timer acceleration,
 *   range acceleration fields (list/toggle/rename), fluid collector, summon, loot refresh, phase/radiation,
 *   and Apotheosis enchanting table boost & world tier control.
 * - Machine inspection: OmniversalMyriadBlockEntity (molds, patterns, AE node & fetch progress) & TwoIDollDisplayBlockEntity.
 */
public final class UselessStretcherIntegration implements ModIntegration {
    static final String WONDROUS_STAFF_CLASS = "com.sorrowmist.useless.stretcher.content.item.WondrousStaffItem";
    static final String STRETCHER_COMPONENTS_CLASS = "com.sorrowmist.useless.stretcher.init.StretcherComponents";
    static final String STAFF_ACCEL_CLASS = "com.sorrowmist.useless.stretcher.content.entity.WondrousStaffAcceleration";
    static final String STAFF_ACCEL_ENTITY_CLASS = "com.sorrowmist.useless.stretcher.content.entity.WondrousStaffAccelerationEntity";
    static final String RANGE_SETTINGS_CLASS = "com.sorrowmist.useless.stretcher.content.range.RangeAccelerationSettings";
    static final String RANGE_DATA_CLASS = "com.sorrowmist.useless.stretcher.content.range.RangeAccelerationSavedData";
    static final String FLUID_COLLECTOR_CLASS = "com.sorrowmist.useless.stretcher.content.item.StaffFluidCollector";
    static final String APOTHEOSIS_SETTINGS_CLASS = "com.sorrowmist.useless.stretcher.content.apotheosis.ApotheosisStaffSettings";

    @Override public String id() { return "useless_stretcher"; }
    @Override public String displayName() { return "Useless Stretcher (无用担架)"; }
    @Override public List<String> requiredModIds() { return List.of("useless_stretcher"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("useless_stretcher")
                || ReflectUtil.hasClass(WONDROUS_STAFF_CLASS);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "stretcher_inspect_machine",
                "[Useless Stretcher] Inspect a Useless Stretcher (无用担架) block entity at (x, y, z), open UI, or crosshair: Omniversal Myriad (enabled molds, pattern count, AE node, fetch progress) or TwoI Doll Display.",
                "useless_stretcher",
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
                "stretcher_staff_inspect",
                "[Useless Stretcher] Inspect the Useless Stretcher extended staff (WondrousStaffItem / 无用担架扩展手杖) carried by the player: time-acceleration gear/mode/permanent/no-throttle, entity-timer mode, summon, loot refresh, phase & radiation protection, fluid collector (enabled/radius/rate), range acceleration settings & active world range fields, Apotheosis table boost/tier, and capsule settings.",
                "useless_stretcher",
                JsonHelper.objectSchema()
                        .stringProp("slot", "Staff slot: 'auto' (default, searches mainhand->offhand->inventory), 'mainhand', 'offhand', or slot index '0'..'35'")
                        .boolProp("include_range_fields", "Also list active RangeAccelerationSavedData fields owned by the player (default true)")
                        .build(),
                args -> McpToolResult.json(inspectStaff(
                        bridge,
                        JsonHelper.getString(args, "slot", "auto"),
                        JsonHelper.getBoolean(args, "include_range_fields", true)))
        ));

        registry.register(new McpTool(
                "stretcher_staff_configure",
                "[Useless Stretcher] Configure Useless Stretcher extended staff (WondrousStaffItem) settings on a staff carried by the player: acceleration speed/gear, mode (normal/permanent/permanent_no_throttle), time_acceleration toggle, entity timer mode/speed, summon, loot refresh, phase/phase_interaction, radiation protection, fluid collector (enabled/radius/rate), range acceleration dimensions/offsets/modes, and Apotheosis eterna/quanta/arcana/clues/table_selection.",
                "useless_stretcher",
                JsonHelper.objectSchema()
                        .stringProp("slot", "Staff slot: 'auto' (default), 'mainhand', 'offhand', or slot index")
                        .boolProp("time_acceleration", "Master time-acceleration switch (inherits UComponents.BeefTimeAccelerationEnabledComponent)")
                        .intProp("speed", "Acceleration multiplier gear (e.g. 0 to cancel, 2, 4, 8, 16, 32, 64, 128, 256...)")
                        .enumProp("mode", "Acceleration mode: 'normal' (30s), 'permanent' (with idle throttle), or 'permanent_no_throttle'",
                                List.of("normal", "permanent", "permanent_no_throttle"), false)
                        .boolProp("entity_timer_mode", "Accelerate entity timers (growth/breeding/eggs/trades) instead of full entity ticks")
                        .intProp("entity_timer_speed", "Entity timer acceleration multiplier")
                        .boolProp("summon_enabled", "Enable staff summon mode")
                        .boolProp("loot_refresh", "Enable staff loot chest refresh mode")
                        .boolProp("phase_enabled", "Enable phase (no-clip) mode")
                        .boolProp("phase_interaction", "Enable phase block interaction")
                        .boolProp("radiation_protection", "Enable radiation protection")
                        .boolProp("fluid_collect_enabled", "Enable StaffFluidCollector auto-drain")
                        .intProp("fluid_radius", "Fluid collector radius (1..16)")
                        .intProp("fluid_rate", "Fluid collector rate (1..64)")
                        .boolProp("range_placement_mode", "Enable range acceleration field placement mode")
                        .boolProp("range_filter_marking", "Enable range filter marking mode")
                        .boolProp("range_mark_sleep_list", "Mark targets into sleep list instead of accel list")
                        .intProp("range_size_x", "Range field X size (1..15)")
                        .intProp("range_size_y", "Range field Y size (1..15)")
                        .intProp("range_size_z", "Range field Z size (1..15)")
                        .intProp("range_offset_x", "Range field X offset (-15..15)")
                        .intProp("range_offset_y", "Range field Y offset (-15..15)")
                        .intProp("range_offset_z", "Range field Z offset (-15..15)")
                        .boolProp("range_whitelist_mode", "Range filter whitelist mode (true=whitelist, false=blacklist)")
                        .boolProp("range_idle_throttle_disabled", "Disable idle throttling on range fields")
                        .intProp("apotheosis_eterna", "Apotheosis enchanting table Eterna boost")
                        .intProp("apotheosis_quanta", "Apotheosis enchanting table Quanta boost")
                        .intProp("apotheosis_arcana", "Apotheosis enchanting table Arcana boost")
                        .intProp("apotheosis_clues", "Apotheosis enchanting table Clues boost")
                        .boolProp("apotheosis_table_selection", "Enable Apotheosis table marking mode")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(configureStaff(bridge, args));
                }
        ));

        registry.register(new McpTool(
                "stretcher_staff_action",
                "[Useless Stretcher] Execute a Useless Stretcher extended staff (WondrousStaffItem) action when carried by the player: 'accelerate_block' (accelerate/stop block or AE2 machine at x,y,z), 'accelerate_entity' (accelerate/stop entity_id), 'accelerate_time' (dimension day/night & weather speed), 'fluid_collect_tick' (drain nearby fluid sources now), 'mark_apotheosis_table' (apply boost to enchanting table at x,y,z), 'set_apotheosis_tier', or manage range fields ('list_range_fields', 'toggle_range_field', 'rename_range_field').",
                "useless_stretcher",
                JsonHelper.objectSchema()
                        .enumProp("action", "Extended staff action to execute",
                                List.of("accelerate_block", "accelerate_entity", "accelerate_time",
                                        "fluid_collect_tick", "mark_apotheosis_table", "set_apotheosis_tier",
                                        "list_range_fields", "toggle_range_field", "rename_range_field"), true)
                        .stringProp("slot", "Staff slot: 'auto' (default), 'mainhand', 'offhand', or slot index")
                        .intProp("x", "Target block X (for accelerate_block / mark_apotheosis_table)")
                        .intProp("y", "Target block Y")
                        .intProp("z", "Target block Z")
                        .intProp("entity_id", "Target entity ID (for accelerate_entity)")
                        .intProp("speed", "Optional speed override for accelerate_block (0 removes acceleration)")
                        .stringProp("field_id", "Range acceleration field UUID (for toggle_range_field / rename_range_field)")
                        .boolProp("enabled", "Target enabled state (for toggle_range_field)")
                        .stringProp("name", "New field name (for rename_range_field) or Apotheosis tier name (for set_apotheosis_tier)")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(executeStaffAction(bridge, args));
                }
        ));

        return List.of("stretcher_inspect_machine", "stretcher_staff_inspect", "stretcher_staff_configure", "stretcher_staff_action");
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

            Object patCount = ReflectUtil.invoke(be, "getPatternCount");
            if (patCount instanceof Number n) out.addProperty("pattern_count", n.intValue());
            Object fetchProgress = ReflectUtil.invoke(be, "getFetchProgress");
            if (fetchProgress != null) out.addProperty("fetch_progress", fetchProgress.toString());
            Object patRef = ReflectUtil.invoke(be, "getPatternRef");
            if (patRef != null) out.addProperty("pattern_ref", patRef.toString());
            Object aeRef = ReflectUtil.invoke(be, "getAeRef");
            if (aeRef != null) out.addProperty("ae_ref", aeRef.toString());
            Object aeNodePos = ReflectUtil.invoke(be, "getAeNodePos");
            if (aeNodePos != null) out.addProperty("ae_node_pos", aeNodePos.toString());

            Object enabledMolds = ReflectUtil.invoke(be, "getEnabledMolds");
            if (enabledMolds instanceof Collection<?> col) {
                JsonArray arr = new JsonArray();
                for (Object m : col) arr.add(String.valueOf(m));
                out.add("enabled_molds", arr);
            }
            Object patternMolds = ReflectUtil.invoke(be, "getPatternMolds");
            if (patternMolds instanceof Collection<?> col) {
                JsonArray arr = new JsonArray();
                for (Object m : col) arr.add(String.valueOf(m));
                out.add("pattern_molds", arr);
            }
            Object reqMolds = ReflectUtil.invoke(be, "getRequestedPatternMolds");
            if (reqMolds instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray arr = new JsonArray();
                for (Object m : col) arr.add(String.valueOf(m));
                out.add("requested_pattern_molds", arr);
            }

            return out;
        });
    }

    // --- Extended Staff Inspection ---

    static JsonObject serializeStretcherComponents(Object stack) {
        JsonObject ext = new JsonObject();
        Class<?> sc = ReflectUtil.findClass(STRETCHER_COMPONENTS_CLASS);
        Class<?> accelCls = ReflectUtil.findClass(STAFF_ACCEL_CLASS);
        Class<?> rangeCls = ReflectUtil.findClass(RANGE_SETTINGS_CLASS);
        Class<?> fluidCls = ReflectUtil.findClass(FLUID_COLLECTOR_CLASS);
        Class<?> apothCls = ReflectUtil.findClass(APOTHEOSIS_SETTINGS_CLASS);

        JsonObject accel = new JsonObject();
        Object enabled = accelCls != null ? invokeStaticStack(accelCls, "isEnabled", stack) : null;
        if (enabled instanceof Boolean b) accel.addProperty("enabled", b);
        Object speed = accelCls != null ? invokeStaticStack(accelCls, "getSpeed", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_SPEED");
        if (speed instanceof Number n) accel.addProperty("speed", n.intValue());
        Object mode = accelCls != null ? invokeStaticStack(accelCls, "getMode", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_MODE");
        if (mode instanceof Number n) {
            int m = n.intValue();
            accel.addProperty("mode_id", m);
            accel.addProperty("mode", switch (m) {
                case 1 -> "permanent";
                case 2 -> "permanent_no_throttle";
                default -> "normal";
            });
        }
        Object entTimers = UselessModIntegration.readDataComponent(stack, sc, "ENTITY_TIMER_MODE");
        accel.addProperty("entity_timer_mode", Boolean.TRUE.equals(entTimers));
        Object entSpeed = accelCls != null ? invokeStaticStack(accelCls, "getEntityTimerSpeed", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "ENTITY_TIMER_SPEED");
        if (entSpeed instanceof Number n) accel.addProperty("entity_timer_speed", n.intValue());
        ext.add("acceleration", accel);

        JsonObject abilities = new JsonObject();
        abilities.addProperty("summon_enabled", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_SUMMON_ENABLED")));
        abilities.addProperty("loot_refresh", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_LOOT_REFRESH")));
        abilities.addProperty("phase_enabled", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_PHASE_ENABLED")));
        abilities.addProperty("phase_interaction", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_PHASE_INTERACTION")));
        abilities.addProperty("radiation_protection", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "WONDROUS_STAFF_RADIATION_PROTECTION")));
        ext.add("abilities", abilities);

        JsonObject fluid = new JsonObject();
        Object fEnabled = fluidCls != null ? invokeStaticStack(fluidCls, "enabled", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_COLLECT");
        Object fRad = fluidCls != null ? invokeStaticStack(fluidCls, "radius", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_RADIUS");
        Object fRate = fluidCls != null ? invokeStaticStack(fluidCls, "rate", stack)
                : UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_RATE");
        fluid.addProperty("enabled", Boolean.TRUE.equals(fEnabled));
        if (fRad instanceof Number n) fluid.addProperty("radius", n.intValue());
        if (fRate instanceof Number n) fluid.addProperty("rate", n.intValue());
        Object pending = UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_PENDING");
        if (pending != null) fluid.addProperty("pending", pending.toString());
        ext.add("fluid_collector", fluid);

        JsonObject range = new JsonObject();
        range.addProperty("placement_mode", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "RANGE_PLACEMENT_MODE")));
        range.addProperty("filter_marking_mode", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "RANGE_FILTER_MARKING_MODE")));
        range.addProperty("mark_sleep_list", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "RANGE_MARK_SLEEP_LIST")));
        range.addProperty("whitelist_mode", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "RANGE_WHITELIST_MODE")));
        range.addProperty("idle_throttle_disabled", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "RANGE_IDLE_THROTTLE_DISABLED")));
        if (rangeCls != null) {
            Object sx = invokeStaticStack(rangeCls, "sizeX", stack);
            Object sy = invokeStaticStack(rangeCls, "sizeY", stack);
            Object sz = invokeStaticStack(rangeCls, "sizeZ", stack);
            Object ox = invokeStaticStack(rangeCls, "offsetX", stack);
            Object oy = invokeStaticStack(rangeCls, "offsetY", stack);
            Object oz = invokeStaticStack(rangeCls, "offsetZ", stack);
            if (sx instanceof Number n) range.addProperty("size_x", n.intValue());
            if (sy instanceof Number n) range.addProperty("size_y", n.intValue());
            if (sz instanceof Number n) range.addProperty("size_z", n.intValue());
            if (ox instanceof Number n) range.addProperty("offset_x", n.intValue());
            if (oy instanceof Number n) range.addProperty("offset_y", n.intValue());
            if (oz instanceof Number n) range.addProperty("offset_z", n.intValue());
            Object filters = invokeStaticStack(rangeCls, "filters", stack);
            if (filters instanceof Collection<?> col && !col.isEmpty()) {
                JsonArray fArr = new JsonArray();
                for (Object f : col) fArr.add(String.valueOf(f));
                range.add("filters", fArr);
            }
        }
        ext.add("range_acceleration", range);

        JsonObject apoth = new JsonObject();
        Object apothAvail = apothCls != null ? ReflectUtil.invokeStatic(apothCls, "isAvailable") : null;
        if (apothAvail instanceof Boolean b) apoth.addProperty("available", b);
        Object et = UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_ETERNA");
        Object qu = UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_QUANTA");
        Object ar = UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_ARCANA");
        Object cl = UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_CLUES");
        if (et instanceof Number n) apoth.addProperty("eterna", n.intValue());
        if (qu instanceof Number n) apoth.addProperty("quanta", n.intValue());
        if (ar instanceof Number n) apoth.addProperty("arcana", n.intValue());
        if (cl instanceof Number n) apoth.addProperty("clues", n.intValue());
        apoth.addProperty("table_selection", Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_TABLE_SELECTION")));
        Object tier = UselessModIntegration.readDataComponent(stack, sc, "APOTHEOSIS_WORLD_TIER");
        if (tier != null) apoth.addProperty("world_tier", tier.toString());
        ext.add("apotheosis", apoth);

        Object capStruct = UselessModIntegration.readDataComponent(stack, sc, "CAPSULE_STRUCTURE");
        if (capStruct != null) {
            JsonObject cap = new JsonObject();
            cap.addProperty("structure", capStruct.toString());
            Object capRot = UselessModIntegration.readDataComponent(stack, sc, "CAPSULE_ROTATION");
            if (capRot instanceof Number n) cap.addProperty("rotation", n.intValue());
            ext.add("capsule", cap);
        }

        return ext;
    }

    private static JsonObject inspectStaff(GameBridge bridge, String requestedSlot, boolean includeRangeFields) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object player = bridge.getServerPlayerObject();
            if (player == null) player = bridge.getClientPlayerObject();
            if (player == null) throw new IllegalStateException("No player in world.");

            UselessModIntegration.LocatedWand located = UselessModIntegration.findPlayerWand(player, requestedSlot, true);
            JsonObject out = new JsonObject();
            if (located == null) {
                out.addProperty("carrying_wondrous_staff", false);
                out.addProperty("note", "Player is not carrying a Useless Stretcher WondrousStaffItem (无用担架扩展手杖).");
                return out;
            }

            out.addProperty("carrying_wondrous_staff", true);
            out.addProperty("location", located.location());
            if (located.slotIndex() >= 0) out.addProperty("slot_index", located.slotIndex());
            out.add("item", bridge.serializeItemStackObject(located.stack()));
            out.add("stretcher", serializeStretcherComponents(located.stack()));

            if (includeRangeFields && bridge.hasIntegratedOrDedicatedServer()) {
                JsonArray fields = listPlayerRangeFields(bridge, player);
                if (fields != null) out.add("active_range_fields", fields);
            }
            return out;
        });
    }

    private static JsonObject configureStaff(GameBridge bridge, JsonObject args) throws Exception {
        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Configuring WondrousStaffItem requires integrated or dedicated server access.");
        }
        return bridge.runOnServerThread(() -> {
            Object sp = bridge.getServerPlayerObject();
            if (sp == null) throw new IllegalStateException("No server player available.");
            String slot = JsonHelper.getString(args, "slot", "auto");
            UselessModIntegration.LocatedWand located = UselessModIntegration.findPlayerWand(sp, slot, true);
            if (located == null) {
                throw new IllegalStateException("Player is not carrying a Useless Stretcher WondrousStaffItem.");
            }
            Object stack = located.stack();
            Class<?> sc = ReflectUtil.findClass(STRETCHER_COMPONENTS_CLASS);
            Class<?> uc = ReflectUtil.findClass(UselessModIntegration.UCOMPONENTS_CLASS);
            if (sc == null) throw new IllegalStateException("StretcherComponents class not found.");

            JsonObject changed = new JsonObject();

            if (args.has("time_acceleration") && !args.get("time_acceleration").isJsonNull()) {
                boolean v = args.get("time_acceleration").getAsBoolean();
                UselessModIntegration.writeDataComponent(stack, uc, "BeefTimeAccelerationEnabledComponent", v);
                changed.addProperty("time_acceleration", v);
            }
            if (args.has("speed") && !args.get("speed").isJsonNull()) {
                int speed = Math.max(0, args.get("speed").getAsInt());
                UselessModIntegration.writeDataComponent(stack, sc, "WONDROUS_STAFF_SPEED", speed);
                changed.addProperty("speed", speed);
            }
            if (args.has("mode") && !args.get("mode").isJsonNull()) {
                String modeStr = args.get("mode").getAsString().trim().toLowerCase(Locale.ROOT);
                int modeId = switch (modeStr) {
                    case "permanent", "1" -> 1;
                    case "permanent_no_throttle", "2" -> 2;
                    default -> 0;
                };
                Class<?> accelCls = ReflectUtil.findClass(STAFF_ACCEL_CLASS);
                if (accelCls != null) {
                    ReflectUtil.invokeStatic(accelCls, "setMode", new Class<?>[]{stack.getClass(), int.class}, stack, modeId);
                } else {
                    UselessModIntegration.writeDataComponent(stack, sc, "WONDROUS_STAFF_MODE", modeId);
                    UselessModIntegration.writeDataComponent(stack, sc, "WONDROUS_STAFF_PERMANENT", modeId != 0);
                }
                changed.addProperty("mode", modeStr);
                changed.addProperty("mode_id", modeId);
            }

            applyBoolArg(args, "entity_timer_mode", stack, sc, "ENTITY_TIMER_MODE", changed);
            applyIntArg(args, "entity_timer_speed", stack, sc, "ENTITY_TIMER_SPEED", changed);
            applyBoolArg(args, "summon_enabled", stack, sc, "WONDROUS_STAFF_SUMMON_ENABLED", changed);
            applyBoolArg(args, "loot_refresh", stack, sc, "WONDROUS_STAFF_LOOT_REFRESH", changed);
            applyBoolArg(args, "phase_enabled", stack, sc, "WONDROUS_STAFF_PHASE_ENABLED", changed);
            applyBoolArg(args, "phase_interaction", stack, sc, "WONDROUS_STAFF_PHASE_INTERACTION", changed);
            applyBoolArg(args, "radiation_protection", stack, sc, "WONDROUS_STAFF_RADIATION_PROTECTION", changed);

            boolean hasFluidArg = args.has("fluid_collect_enabled") || args.has("fluid_radius") || args.has("fluid_rate");
            if (hasFluidArg) {
                Class<?> fcCls = ReflectUtil.findClass(FLUID_COLLECTOR_CLASS);
                boolean curEn = Boolean.TRUE.equals(UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_COLLECT"));
                Object curRadObj = UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_RADIUS");
                Object curRateObj = UselessModIntegration.readDataComponent(stack, sc, "STAFF_FLUID_RATE");
                int curRad = curRadObj instanceof Number n ? n.intValue() : 4;
                int curRate = curRateObj instanceof Number n ? n.intValue() : 8;
                boolean newEn = JsonHelper.getBoolean(args, "fluid_collect_enabled", curEn);
                int newRad = Math.max(1, Math.min(16, JsonHelper.getInt(args, "fluid_radius", curRad)));
                int newRate = Math.max(1, Math.min(64, JsonHelper.getInt(args, "fluid_rate", curRate)));
                if (fcCls != null) {
                    ReflectUtil.invokeStatic(fcCls, "configure",
                            new Class<?>[]{stack.getClass(), boolean.class, int.class, int.class},
                            stack, newEn, newRad, newRate);
                } else {
                    UselessModIntegration.writeDataComponent(stack, sc, "STAFF_FLUID_COLLECT", newEn);
                    UselessModIntegration.writeDataComponent(stack, sc, "STAFF_FLUID_RADIUS", newRad);
                    UselessModIntegration.writeDataComponent(stack, sc, "STAFF_FLUID_RATE", newRate);
                }
                changed.addProperty("fluid_collect_enabled", newEn);
                changed.addProperty("fluid_radius", newRad);
                changed.addProperty("fluid_rate", newRate);
            }

            applyBoolArg(args, "range_placement_mode", stack, sc, "RANGE_PLACEMENT_MODE", changed);
            applyBoolArg(args, "range_filter_marking", stack, sc, "RANGE_FILTER_MARKING_MODE", changed);
            applyBoolArg(args, "range_mark_sleep_list", stack, sc, "RANGE_MARK_SLEEP_LIST", changed);
            applyIntArgClamped(args, "range_size_x", stack, sc, "RANGE_SIZE_X", 1, 15, changed);
            applyIntArgClamped(args, "range_size_y", stack, sc, "RANGE_SIZE_Y", 1, 15, changed);
            applyIntArgClamped(args, "range_size_z", stack, sc, "RANGE_SIZE_Z", 1, 15, changed);
            applyIntArgClamped(args, "range_offset_x", stack, sc, "RANGE_OFFSET_X", -15, 15, changed);
            applyIntArgClamped(args, "range_offset_y", stack, sc, "RANGE_OFFSET_Y", -15, 15, changed);
            applyIntArgClamped(args, "range_offset_z", stack, sc, "RANGE_OFFSET_Z", -15, 15, changed);
            applyBoolArg(args, "range_whitelist_mode", stack, sc, "RANGE_WHITELIST_MODE", changed);
            applyBoolArg(args, "range_idle_throttle_disabled", stack, sc, "RANGE_IDLE_THROTTLE_DISABLED", changed);

            applyIntArg(args, "apotheosis_eterna", stack, sc, "APOTHEOSIS_ETERNA", changed);
            applyIntArg(args, "apotheosis_quanta", stack, sc, "APOTHEOSIS_QUANTA", changed);
            applyIntArg(args, "apotheosis_arcana", stack, sc, "APOTHEOSIS_ARCANA", changed);
            applyIntArg(args, "apotheosis_clues", stack, sc, "APOTHEOSIS_CLUES", changed);
            applyBoolArg(args, "apotheosis_table_selection", stack, sc, "APOTHEOSIS_TABLE_SELECTION", changed);

            Object menu = ReflectUtil.getField(sp, "containerMenu");
            if (menu != null) ReflectUtil.invoke(menu, "broadcastChanges");

            JsonObject out = new JsonObject();
            out.addProperty("updated", true);
            out.addProperty("location", located.location());
            out.add("changed", changed);
            return out;
        });
    }

    private static JsonObject executeStaffAction(GameBridge bridge, JsonObject args) throws Exception {
        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Extended staff actions require integrated or dedicated server access.");
        }
        String action = JsonHelper.getString(args, "action", "").trim().toLowerCase(Locale.ROOT);
        String slot = JsonHelper.getString(args, "slot", "auto");

        return bridge.runOnServerThread(() -> {
            Object sp = bridge.getServerPlayerObject();
            if (sp == null) throw new IllegalStateException("No server player available.");
            UselessModIntegration.LocatedWand located = UselessModIntegration.findPlayerWand(sp, slot, true);
            if (located == null) {
                throw new IllegalStateException("Player is not carrying a Useless Stretcher WondrousStaffItem.");
            }
            Object stack = located.stack();
            Object serverLevel = bridge.getServerLevelObject();
            Object server = serverLevel != null ? ReflectUtil.invoke(serverLevel, "getServer") : null;

            JsonObject out = new JsonObject();
            out.addProperty("action", action);
            out.addProperty("wand_location", located.location());

            switch (action) {
                case "accelerate_block" -> {
                    int[] coords = UselessModIntegration.resolveCoordsOrCrosshair(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"));
                    Object pos = bridge.getBlockPosObject(coords[0], coords[1], coords[2]);
                    Class<?> accelCls = ReflectUtil.findClass(STAFF_ACCEL_CLASS);
                    Class<?> entityCls = ReflectUtil.findClass(STAFF_ACCEL_ENTITY_CLASS);
                    if (accelCls == null || entityCls == null) {
                        throw new IllegalStateException("WondrousStaffAcceleration classes not found.");
                    }

                    Integer overrideSpeed = JsonHelper.getNullableInt(args, "speed");
                    int speed = overrideSpeed != null ? overrideSpeed
                            : ReflectUtil.asInt(invokeStaticStack(accelCls, "getSpeed", stack), 2);
                    int mode = ReflectUtil.asInt(invokeStaticStack(accelCls, "getMode", stack), 0);
                    boolean permanent = mode != 0;
                    boolean noIdleThrottle = mode != 1;

                    Class<?> aabbCls = ReflectUtil.findClass("net.minecraft.world.phys.AABB");
                    Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
                    Object aabb = aabbCls.getConstructor(bpCls).newInstance(pos);
                    Object existingList = ReflectUtil.invoke(serverLevel, "getEntitiesOfClass",
                            new Class<?>[]{Class.class, aabbCls}, entityCls, aabb);
                    Object effect = null;
                    if (existingList instanceof Collection<?> col) {
                        for (Object cand : col) {
                            Object tPos = ReflectUtil.invoke(cand, "getTargetPos");
                            if (pos.equals(tPos)) {
                                effect = cand;
                                break;
                            }
                        }
                    }

                    if (speed <= 0) {
                        if (effect != null) ReflectUtil.invoke(effect, "discard");
                        out.addProperty("status", effect != null ? "removed" : "not_accelerated");
                    } else if (effect == null) {
                        Class<?> slCls = ReflectUtil.findClass("net.minecraft.server.level.ServerLevel");
                        Object created = entityCls.getConstructor(slCls, bpCls, int.class)
                                .newInstance(serverLevel, pos, speed);
                        Object uuid = ReflectUtil.invoke(sp, "getUUID");
                        if (uuid != null) ReflectUtil.invoke(created, "setOwnerUuid", new Class<?>[]{UUID.class}, uuid);
                        if (permanent) ReflectUtil.invoke(created, "setPermanent");
                        ReflectUtil.invoke(created, "setIdleThrottleDisabled", new Class<?>[]{boolean.class}, noIdleThrottle);
                        Class<?> entBaseCls = ReflectUtil.findClass("net.minecraft.world.entity.Entity");
                        ReflectUtil.invoke(serverLevel, "addFreshEntity", new Class<?>[]{entBaseCls}, created);
                        out.addProperty("status", "created");
                    } else {
                        ReflectUtil.invoke(effect, "setSpeed", new Class<?>[]{int.class}, speed);
                        ReflectUtil.invoke(effect, "setIdleThrottleDisabled", new Class<?>[]{boolean.class}, noIdleThrottle);
                        if (permanent) ReflectUtil.invoke(effect, "setPermanent");
                        else ReflectUtil.invoke(effect, "setRemainingTime", new Class<?>[]{int.class}, 600);
                        out.addProperty("status", "updated");
                    }
                    out.addProperty("x", coords[0]);
                    out.addProperty("y", coords[1]);
                    out.addProperty("z", coords[2]);
                    out.addProperty("speed", speed);
                    out.addProperty("permanent", permanent);
                }
                case "accelerate_entity" -> {
                    Integer eid = JsonHelper.getNullableInt(args, "entity_id");
                    if (eid == null) throw new IllegalArgumentException("entity_id is required for accelerate_entity.");
                    Object target = ReflectUtil.invoke(serverLevel, "getEntity", new Class<?>[]{int.class}, eid);
                    if (target == null) throw new IllegalArgumentException("Entity not found: " + eid);
                    Class<?> accelCls = ReflectUtil.findClass(STAFF_ACCEL_CLASS);
                    Class<?> plCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                    Class<?> entCls = ReflectUtil.findClass("net.minecraft.world.entity.Entity");
                    Object res = ReflectUtil.invokeStatic(accelCls, "tryUseEntity",
                            new Class<?>[]{plCls, entCls, stack.getClass()}, sp, target, stack);
                    out.addProperty("entity_id", eid);
                    out.addProperty("result", String.valueOf(res));
                }
                case "accelerate_time" -> {
                    Class<?> accelCls = ReflectUtil.findClass(STAFF_ACCEL_CLASS);
                    Class<?> plCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                    Object res = ReflectUtil.invokeStatic(accelCls, "tryUseTime",
                            new Class<?>[]{plCls, stack.getClass()}, sp, stack);
                    out.addProperty("result", String.valueOf(res));
                }
                case "fluid_collect_tick" -> {
                    Class<?> fcCls = ReflectUtil.findClass(FLUID_COLLECTOR_CLASS);
                    Class<?> spCls = ReflectUtil.findClass("net.minecraft.server.level.ServerPlayer");
                    Object drained = ReflectUtil.invokeStatic(fcCls, "tickPlayer",
                            new Class<?>[]{spCls, int.class, long.class},
                            sp, 1024, System.nanoTime() + 10_000_000L);
                    out.addProperty("drained_count", drained instanceof Number n ? n.intValue() : 0);
                }
                case "mark_apotheosis_table" -> {
                    int[] coords = UselessModIntegration.resolveCoordsOrCrosshair(bridge,
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z"));
                    Object pos = bridge.getBlockPosObject(coords[0], coords[1], coords[2]);
                    Class<?> apothCls = ReflectUtil.findClass(APOTHEOSIS_SETTINGS_CLASS);
                    Class<?> spCls = ReflectUtil.findClass("net.minecraft.server.level.ServerPlayer");
                    Class<?> handCls = ReflectUtil.findClass("net.minecraft.world.InteractionHand");
                    Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
                    Object hand = resolveEnum(handCls, "offhand".equals(located.location()) ? "OFF_HAND" : "MAIN_HAND");
                    Object ok = ReflectUtil.invokeStatic(apothCls, "markTable",
                            new Class<?>[]{spCls, handCls, bpCls}, sp, hand, pos);
                    out.addProperty("x", coords[0]);
                    out.addProperty("y", coords[1]);
                    out.addProperty("z", coords[2]);
                    out.addProperty("marked", Boolean.TRUE.equals(ok));
                }
                case "set_apotheosis_tier" -> {
                    String tierName = JsonHelper.getString(args, "name", null);
                    if (tierName == null || tierName.isBlank()) throw new IllegalArgumentException("'name' (tier name) is required.");
                    Class<?> apothCls = ReflectUtil.findClass(APOTHEOSIS_SETTINGS_CLASS);
                    Class<?> spCls = ReflectUtil.findClass("net.minecraft.server.level.ServerPlayer");
                    Object ok = ReflectUtil.invokeStatic(apothCls, "setTier",
                            new Class<?>[]{spCls, String.class}, sp, tierName);
                    out.addProperty("tier", tierName);
                    out.addProperty("applied", Boolean.TRUE.equals(ok));
                }
                case "list_range_fields" -> {
                    JsonArray fields = listPlayerRangeFields(bridge, sp);
                    out.add("fields", fields != null ? fields : new JsonArray());
                }
                case "toggle_range_field" -> {
                    String fidStr = JsonHelper.getString(args, "field_id", null);
                    if (fidStr == null || fidStr.isBlank()) throw new IllegalArgumentException("field_id UUID required.");
                    UUID fid = UUID.fromString(fidStr.trim());
                    boolean enabled = JsonHelper.getBoolean(args, "enabled", true);
                    Object data = getRangeSavedData(server);
                    UUID owner = (UUID) ReflectUtil.invoke(sp, "getUUID");
                    Class<?> srvCls = ReflectUtil.findClass("net.minecraft.server.MinecraftServer");
                    Object ok = ReflectUtil.invoke(data, "setEnabled",
                            new Class<?>[]{srvCls, UUID.class, UUID.class, boolean.class}, server, owner, fid, enabled);
                    out.addProperty("field_id", fid.toString());
                    out.addProperty("enabled", enabled);
                    out.addProperty("updated", Boolean.TRUE.equals(ok));
                }
                case "rename_range_field" -> {
                    String fidStr = JsonHelper.getString(args, "field_id", null);
                    String newName = JsonHelper.getString(args, "name", null);
                    if (fidStr == null || newName == null) throw new IllegalArgumentException("field_id and name required.");
                    UUID fid = UUID.fromString(fidStr.trim());
                    Object data = getRangeSavedData(server);
                    UUID owner = (UUID) ReflectUtil.invoke(sp, "getUUID");
                    Class<?> srvCls = ReflectUtil.findClass("net.minecraft.server.MinecraftServer");
                    Object ok = ReflectUtil.invoke(data, "rename",
                            new Class<?>[]{srvCls, UUID.class, UUID.class, String.class}, server, owner, fid, newName);
                    out.addProperty("field_id", fid.toString());
                    out.addProperty("name", newName);
                    out.addProperty("updated", Boolean.TRUE.equals(ok));
                }
                default -> throw new IllegalArgumentException("Unsupported stretcher staff action: " + action);
            }
            return out;
        });
    }

    private static Object resolveEnum(Class<?> enumCls, String constantName) {
        if (enumCls == null || !enumCls.isEnum()) return null;
        for (Object c : enumCls.getEnumConstants()) {
            if (c.toString().equals(constantName)) return c;
        }
        return null;
    }

    private static Object getRangeSavedData(Object server) {
        if (server == null) return null;
        Class<?> dataCls = ReflectUtil.findClass(RANGE_DATA_CLASS);
        Class<?> srvCls = ReflectUtil.findClass("net.minecraft.server.MinecraftServer");
        if (dataCls == null || srvCls == null) return null;
        return ReflectUtil.invokeStatic(dataCls, "get", new Class<?>[]{srvCls}, server);
    }

    private static JsonArray listPlayerRangeFields(GameBridge bridge, Object player) {
        try {
            Object sl = bridge.getServerLevelObject();
            Object server = sl != null ? ReflectUtil.invoke(sl, "getServer") : null;
            Object data = getRangeSavedData(server);
            if (data == null) return null;
            Object fieldsMap = ReflectUtil.getField(data, "fields");
            if (!(fieldsMap instanceof Map<?, ?> map)) return null;
            Object ownerUuid = ReflectUtil.invoke(player, "getUUID");

            JsonArray arr = new JsonArray();
            for (Object f : map.values()) {
                if (f == null) continue;
                Object fOwner = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "owner"), ReflectUtil.getField(f, "owner"));
                if (ownerUuid != null && fOwner != null && !ownerUuid.equals(fOwner)) continue;
                JsonObject fo = new JsonObject();
                Object id = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "id"), ReflectUtil.getField(f, "id"));
                if (id != null) fo.addProperty("id", id.toString());
                Object name = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "name"), ReflectUtil.getField(f, "name"));
                if (name != null) fo.addProperty("name", name.toString());
                Object en = ReflectUtil.invoke(f, "enabled");
                if (en instanceof Boolean b) fo.addProperty("enabled", b);
                Object dim = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "dimension"), ReflectUtil.getField(f, "dimension"));
                if (dim != null) fo.addProperty("dimension", dim.toString());
                Object center = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "center"), ReflectUtil.getField(f, "center"));
                if (center != null) fo.addProperty("center", center.toString());
                Object spd = IntegrationHelper.firstNonNull(ReflectUtil.invoke(f, "speed"), ReflectUtil.getField(f, "speed"));
                if (spd instanceof Number n) fo.addProperty("speed", n.intValue());
                arr.add(fo);
            }
            return arr;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeStaticStack(Class<?> cls, String method, Object stack) {
        if (cls == null || stack == null) return null;
        return ReflectUtil.invokeStatic(cls, method, new Class<?>[]{stack.getClass()}, stack);
    }

    private static void applyBoolArg(JsonObject args, String key, Object stack, Class<?> compCls, String holderField, JsonObject changed) {
        if (args.has(key) && !args.get(key).isJsonNull()) {
            boolean v = args.get(key).getAsBoolean();
            UselessModIntegration.writeDataComponent(stack, compCls, holderField, v);
            changed.addProperty(key, v);
        }
    }

    private static void applyIntArg(JsonObject args, String key, Object stack, Class<?> compCls, String holderField, JsonObject changed) {
        if (args.has(key) && !args.get(key).isJsonNull()) {
            int v = args.get(key).getAsInt();
            UselessModIntegration.writeDataComponent(stack, compCls, holderField, v);
            changed.addProperty(key, v);
        }
    }

    private static void applyIntArgClamped(JsonObject args, String key, Object stack, Class<?> compCls, String holderField,
                                           int min, int max, JsonObject changed) {
        if (args.has(key) && !args.get(key).isJsonNull()) {
            int v = Math.max(min, Math.min(max, args.get(key).getAsInt()));
            UselessModIntegration.writeDataComponent(stack, compCls, holderField, v);
            changed.addProperty(key, v);
        }
    }
}
