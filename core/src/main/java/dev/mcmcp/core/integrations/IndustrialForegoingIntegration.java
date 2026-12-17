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
 * Conditional integration for Industrial Foregoing / Titanium (工业先锋, MC 1.20.x & 1.21.x).
 * Pure reflection — zero hard dependency.
 *
 * Covers:
 * - All Industrial Foregoing machines: FE energy, Titanium MultiTank fluid tanks,
 *   progress/work bars, installed speed/efficiency/processing/range addons, redstone mode & shouldWork,
 *   working area range/pointer/particles, Laser Drill Base mining depth & lenses,
 *   Dissolution Chamber / Hydroponic Bed / Mob Crusher / Mycelial Generator & Reactor specifics,
 *   and item inventories.
 * - Server-wide Mycelial Generator network status (MycelialDataManager).
 */
public final class IndustrialForegoingIntegration implements ModIntegration {

    private static final String MYCELIAL_DATA_CLASS = "com.buuz135.industrial.worlddata.MycelialDataManager";

    @Override public String id() { return "industrialforegoing"; }
    @Override public String displayName() { return "Industrial Foregoing (工业先锋)"; }
    @Override public List<String> requiredModIds() { return List.of("industrialforegoing"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("industrialforegoing")
                || ReflectUtil.hasClass("com.buuz135.industrial.block.tile.IndustrialMachineTile");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "if_get_machine_info",
                "[Industrial Foregoing] Deep-inspect an Industrial Foregoing machine (Dissolution Chamber, Ore/Fluid Laser Base, Laser Drill, Hydroponic Bed, Mob Crusher/Duplicator/Slaughter, Mycelial Generator/Reactor, Latex Processing, etc.): FE energy, Titanium fluid tanks, work/progress bars, installed speed/efficiency/processing/range addons, redstone mode & shouldWork, working area, mining depth/lenses, and item buffers. Omit coords to inspect open UI or crosshair block.",
                "industrialforegoing",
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

        registry.register(new McpTool(
                "if_get_mycelial_network",
                "[Industrial Foregoing] Inspect the Mycelial Generator network (MycelialDataManager) on the server: lists every Mycelial generator type, active/idle status, coordinates/dimensions, and whether all 16 types are running to power a Mycelial Reactor.",
                "industrialforegoing",
                JsonHelper.objectSchema()
                        .stringProp("owner_uuid", "Optional owner UUID (defaults to current player UUID)")
                        .build(),
                args -> McpToolResult.json(getMycelialNetwork(
                        bridge,
                        JsonHelper.getString(args, "owner_uuid", null)))
        ));

        return List.of("if_get_machine_info", "if_get_mycelial_network");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("industrial") && !cls.contains("titanium")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_industrial_foregoing", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_industrial_foregoing", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. FE Energy
            Object energy = ReflectUtil.invoke(be, "getEnergyStorage");
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energy, "FE");
            if (energyJson != null) out.add("energy", energyJson);

            // 2. Redstone mode & shouldWork
            Object redstone = ReflectUtil.invoke(be, "getRedstoneManager");
            if (redstone != null) {
                Object action = ReflectUtil.invoke(redstone, "getAction");
                if (action != null) out.addProperty("redstone_mode", action.toString());
            }
            Object shouldWork = ReflectUtil.invoke(be, "shouldWork");
            if (shouldWork instanceof Boolean b) out.addProperty("should_work", b);
            Object maxProg = ReflectUtil.invoke(be, "getMaxProgress");
            if (maxProg instanceof Number n) out.addProperty("max_progress", n.intValue());

            // 3. Titanium MultiTankComponent
            Object multiTank = ReflectUtil.invoke(be, "getMultiTankHandler");
            if (multiTank != null) {
                JsonArray fluids = IntegrationHelper.readFluidHandler(multiTank);
                if (fluids.size() > 0) out.add("fluids", fluids);
            }

            // 4. Progress Bars (MultiProgressBarHandler)
            Object progHandler = ReflectUtil.invoke(be, "getMultiProgressBarHandler");
            if (progHandler != null) {
                Object bars = ReflectUtil.getField(progHandler, "progressBarList");
                if (bars instanceof Collection<?> col && !col.isEmpty()) {
                    JsonArray arr = new JsonArray();
                    int idx = 0;
                    for (Object bar : col) {
                        if (bar == null) continue;
                        JsonObject bj = new JsonObject();
                        bj.addProperty("index", idx++);
                        int p = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getProgress"), 0);
                        int max = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getMaxProgress"), 0);
                        bj.addProperty("progress", p);
                        bj.addProperty("max_progress", max);
                        if (max > 0) bj.addProperty("percent", Math.round(p * 10000.0 / max) / 100.0);
                        arr.add(bj);
                    }
                    out.add("progress_bars", arr);
                }
            }

            // 5. Installed Addons / Augments
            Object augmentInv = ReflectUtil.getField(be, "augmentInventory");
            if (augmentInv != null) {
                JsonArray addons = readItemHandler(augmentInv, 16);
                if (addons.size() > 0) out.add("addons", addons);
            }

            // 6. MultiInventoryHandler (item inputs / outputs / lenses)
            Object multiInv = ReflectUtil.invoke(be, "getMultiInventoryComponent");
            if (multiInv != null) {
                Object handlers = ReflectUtil.getField(multiInv, "inventoryHandlers");
                if (handlers instanceof Collection<?> col && !col.isEmpty()) {
                    JsonArray invGroups = new JsonArray();
                    for (Object ih : col) {
                        if (ih == null) continue;
                        JsonObject g = new JsonObject();
                        Object name = ReflectUtil.invoke(ih, "getName");
                        if (name != null) g.addProperty("name", name.toString());
                        int slots = ReflectUtil.asInt(ReflectUtil.invoke(ih, "getSlots"), 0);
                        g.addProperty("slots", slots);
                        JsonArray items = readItemHandler(ih, 36);
                        if (items.size() > 0) g.add("items", items);
                        invGroups.add(g);
                    }
                    out.add("inventories", invGroups);
                }
            }

            // 7. Range / Working Area (IndustrialAreaWorkingTile)
            Object range = ReflectUtil.invoke(be, "getCurrentRange");
            if (range instanceof Number n) out.addProperty("working_range", n.intValue());
            Object showArea = ReflectUtil.invoke(be, "isShowingArea");
            if (showArea instanceof Boolean b) out.addProperty("showing_area", b);
            Object pointedPos = ReflectUtil.invoke(be, "getPointedBlockPos");
            if (pointedPos != null) out.addProperty("pointed_block_pos", pointedPos.toString());

            // 8. Laser Base specifics (OreLaserBaseTile / FluidLaserBaseTile)
            Object miningDepth = ReflectUtil.getField(be, "miningDepth");
            if (miningDepth instanceof Number n) out.addProperty("mining_depth", n.intValue());
            Object lensInv = ReflectUtil.getField(be, "lens");
            if (lensInv != null) {
                JsonArray lenses = readItemHandler(lensInv, 12);
                if (lenses.size() > 0) out.add("lenses", lenses);
            }

            // 9. Mycelial Generator / Reactor specifics
            Object mycType = ReflectUtil.invoke(be, "getType");
            if (mycType != null && cls.contains("Mycelial")) {
                Object tName = ReflectUtil.invoke(mycType, "getName");
                out.addProperty("mycelial_type", tName != null ? tName.toString() : mycType.toString());
            }
            Object ownerId = ReflectUtil.getField(be, "owner");
            if (ownerId != null) out.addProperty("owner", ownerId.toString());

            return out;
        });
    }

    private JsonObject getMycelialNetwork(GameBridge bridge, String requestedUuid) throws Exception {
        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("Mycelial network inspection requires integrated or dedicated server access.");
        }
        return bridge.runOnServerThread(() -> {
            Object serverLevel = bridge.getServerLevelObject();
            if (serverLevel == null) throw new IllegalStateException("No server level available.");

            Class<?> mdmCls = ReflectUtil.findClass(MYCELIAL_DATA_CLASS);
            if (mdmCls == null) throw new IllegalStateException("MycelialDataManager class not found.");

            Class<?> levelAccessorCls = ReflectUtil.findClass("net.minecraft.world.level.LevelAccessor");
            Object manager = ReflectUtil.invokeStatic(mdmCls, "getData", new Class<?>[]{levelAccessorCls}, serverLevel);
            if (manager == null) {
                Class<?> levelCls = ReflectUtil.findClass("net.minecraft.world.level.Level");
                manager = ReflectUtil.invokeStatic(mdmCls, "getData", new Class<?>[]{levelCls}, serverLevel);
            }
            if (manager == null) throw new IllegalStateException("Unable to load MycelialDataManager SavedData.");

            String uuid = requestedUuid;
            if (uuid == null || uuid.isBlank()) {
                Object sp = bridge.getServerPlayerObject();
                Object playerUuid = sp != null ? ReflectUtil.invoke(sp, "getUUID") : null;
                if (playerUuid != null) uuid = playerUuid.toString();
            }

            JsonObject out = new JsonObject();
            long gameTime = ReflectUtil.asLong(ReflectUtil.invoke(serverLevel, "getGameTime"), 0);
            out.addProperty("game_time", gameTime);
            if (uuid != null) out.addProperty("owner_uuid", uuid);

            Object infosObj = ReflectUtil.getField(manager, "infos");
            if (!(infosObj instanceof Map<?, ?> allOwners)) {
                out.addProperty("owner_count", 0);
                return out;
            }
            out.addProperty("total_owners", allOwners.size());

            Object ownerMapObj = (uuid != null) ? allOwners.get(uuid) : null;
            if (ownerMapObj == null && !allOwners.isEmpty()) {
                Map.Entry<?, ?> first = allOwners.entrySet().iterator().next();
                out.addProperty("owner_uuid", String.valueOf(first.getKey()));
                ownerMapObj = first.getValue();
            }

            JsonObject generatorsJson = new JsonObject();
            int activeTypes = 0;
            if (ownerMapObj instanceof Map<?, ?> byType) {
                for (Map.Entry<?, ?> e : byType.entrySet()) {
                    String typeName = String.valueOf(e.getKey());
                    JsonArray listJson = new JsonArray();
                    boolean anyRecent = false;
                    if (e.getValue() instanceof Collection<?> entries) {
                        for (Object gi : entries) {
                            JsonObject jo = new JsonObject();
                            long lastRun = ReflectUtil.asLong(ReflectUtil.getField(gi, "lastRun"), -1);
                            boolean active = lastRun >= 0 && (gameTime - lastRun) <= 100;
                            if (active) anyRecent = true;
                            jo.addProperty("active", active);
                            jo.addProperty("last_run_tick", lastRun);
                            Object pos = ReflectUtil.getField(gi, "pos");
                            if (pos != null) jo.addProperty("pos", pos.toString());
                            Object world = ReflectUtil.getField(gi, "world");
                            if (world != null) jo.addProperty("dimension", world.toString());
                            listJson.add(jo);
                        }
                    }
                    if (anyRecent) activeTypes++;
                    generatorsJson.add(typeName, listJson);
                }
            }
            out.addProperty("active_generator_types", activeTypes);
            out.addProperty("reactor_ready", activeTypes >= 16);
            out.add("generators", generatorsJson);
            return out;
        });
    }

    private static JsonArray readItemHandler(Object handler, int maxSlots) {
        JsonArray arr = new JsonArray();
        int slots = ReflectUtil.asInt(ReflectUtil.invoke(handler, "getSlots"), 0);
        for (int i = 0; i < Math.min(slots, maxSlots); i++) {
            Object st = ReflectUtil.invoke(handler, "getStackInSlot", new Class<?>[]{int.class}, i);
            JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
            if (sj != null) {
                sj.addProperty("slot", i);
                arr.add(sj);
            }
        }
        return arr;
    }
}
