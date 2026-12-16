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
import java.util.UUID;

/**
 * Conditional integration for Refined Storage (RS1 on MC 1.20.x & RS2 on MC 1.21.x).
 * Supports network auto-location (explicit coords -> open RS Grid/Menu -> crosshair -> nearby scan),
 * network summary (energy, nodes, storage), item/fluid storage search, craftables listing,
 * active crafting tasks, and crafting task submission/cancellation.
 */
public final class RefinedStorageIntegration implements ModIntegration {

    @Override
    public String id() {
        return "refinedstorage";
    }

    @Override
    public String displayName() {
        return "Refined Storage";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("refinedstorage");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("refinedstorage")
                && (ReflectUtil.hasClass("com.refinedmods.refinedstorage.api.network.INetwork")
                || ReflectUtil.hasClass("com.refinedmods.refinedstorage.api.network.Network")
                || ReflectUtil.hasClass("com.refinedmods.refinedstorage.common.api.RefinedStorageApi"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "rs_get_network_summary",
                "[Refined Storage] Inspect an RS network (supports RS1 1.20 & RS2 1.21): energy stored/capacity/usage, node count, storage usage, and active crafting tasks. Auto-locates network from coords, open RS grid, crosshair, or nearby scan.",
                "refinedstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional RS block X coordinate")
                        .intProp("y", "Optional RS block Y coordinate")
                        .intProp("z", "Optional RS block Z coordinate")
                        .intProp("scan_radius", "Radius to search for nearby RS network if coords omitted (default 16)")
                        .build(),
                args -> McpToolResult.json(getNetworkSummary(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getInt(args, "scan_radius", 16)))
        ));

        registry.register(new McpTool(
                "rs_list_storage",
                "[Refined Storage] List or search stored items & fluids in the RS network.",
                "refinedstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional RS block X")
                        .intProp("y", "Optional RS block Y")
                        .intProp("z", "Optional RS block Z")
                        .stringProp("search", "Optional case-insensitive filter matching item/fluid ID or display name")
                        .intProp("limit", "Maximum entries to return (default 100)")
                        .build(),
                args -> McpToolResult.json(listStorage(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "search", null),
                        JsonHelper.getInt(args, "limit", 100)))
        ));

        registry.register(new McpTool(
                "rs_list_craftables",
                "[Refined Storage] List auto-craftable patterns/outputs registered in the RS network.",
                "refinedstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional RS block X")
                        .intProp("y", "Optional RS block Y")
                        .intProp("z", "Optional RS block Z")
                        .stringProp("search", "Optional case-insensitive filter matching output ID or display name")
                        .intProp("limit", "Maximum entries to return (default 50)")
                        .build(),
                args -> McpToolResult.json(listCraftables(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getString(args, "search", null),
                        JsonHelper.getInt(args, "limit", 50)))
        ));

        registry.register(new McpTool(
                "rs_get_crafting_tasks",
                "[Refined Storage] List active RS auto-crafting tasks, quantities, and status.",
                "refinedstorage",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional RS block X")
                        .intProp("y", "Optional RS block Y")
                        .intProp("z", "Optional RS block Z")
                        .build(),
                args -> McpToolResult.json(getCraftingTasks(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));

        registry.register(new McpTool(
                "rs_submit_crafting",
                "[Refined Storage] Start a crafting task for (target, amount) or cancel an active crafting task by task_id.",
                "refinedstorage",
                JsonHelper.objectSchema()
                        .enumProp("action", "Action: 'submit' (default) or 'cancel'", List.of("submit", "cancel"), false)
                        .stringProp("target", "Target item/fluid ID or display name (for action='submit')")
                        .intProp("amount", "Amount to craft (default 1)")
                        .stringProp("task_id", "UUID of task to cancel (for action='cancel')")
                        .intProp("x", "Optional RS block X")
                        .intProp("y", "Optional RS block Y")
                        .intProp("z", "Optional RS block Z")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(submitOrCancelCrafting(
                            bridge,
                            JsonHelper.getString(args, "action", "submit"),
                            JsonHelper.getString(args, "target", null),
                            JsonHelper.getInt(args, "amount", 1),
                            JsonHelper.getString(args, "task_id", null),
                            JsonHelper.getNullableInt(args, "x"),
                            JsonHelper.getNullableInt(args, "y"),
                            JsonHelper.getNullableInt(args, "z")));
                }
        ));

        return List.of(
                "rs_get_network_summary",
                "rs_list_storage",
                "rs_list_craftables",
                "rs_get_crafting_tasks",
                "rs_submit_crafting"
        );
    }

    // --- Network Resolution (RS1 & RS2) ---

    private record LocatedNetwork(Object network, boolean isRs2, String source) {}

    private LocatedNetwork locateNetwork(GameBridge bridge, Integer x, Integer y, Integer z, int scanRadius) {
        Object level = bridge.getServerLevelObject();
        if (level == null) level = bridge.getClientLevelObject();
        if (level == null) throw new IllegalStateException("Not currently in a world.");

        if (x != null && y != null && z != null) {
            LocatedNetwork found = extractNetworkFromPos(level, x, y, z, "coordinates");
            if (found != null) return found;
            throw new IllegalArgumentException("No Refined Storage network found at (" + x + "," + y + "," + z + ").");
        }

        // 1. Open RS Grid / Screen / Menu
        Object menu = bridge.getCurrentMenuObject();
        LocatedNetwork fromMenu = extractNetworkFromObject(menu, "open_menu");
        if (fromMenu != null) return fromMenu;

        // 2. Crosshair block
        int[] target = bridge.getTargetedBlockCoords(8.0);
        if (target != null) {
            LocatedNetwork fromCrosshair = extractNetworkFromPos(level, target[0], target[1], target[2], "crosshair");
            if (fromCrosshair != null) return fromCrosshair;
        }

        // 3. Nearby scan around player
        Object player = bridge.getServerPlayerObject();
        if (player == null) player = bridge.getClientPlayerObject();
        if (player != null) {
            int px = (int) Math.floor(ReflectUtil.asDouble(ReflectUtil.invoke(player, "getX"), 0));
            int py = (int) Math.floor(ReflectUtil.asDouble(ReflectUtil.invoke(player, "getY"), 64));
            int pz = (int) Math.floor(ReflectUtil.asDouble(ReflectUtil.invoke(player, "getZ"), 0));
            int r = Math.max(1, Math.min(scanRadius, 24));
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dx = -r; dx <= r; dx += 2) {
                    for (int dz = -r; dz <= r; dz += 2) {
                        LocatedNetwork found = extractNetworkFromPos(level, px + dx, py + dy, pz + dz, "nearby_scan");
                        if (found != null) return found;
                    }
                }
            }
        }
        throw new IllegalArgumentException("No Refined Storage network found from open UI, crosshair, or nearby scan.");
    }

    private LocatedNetwork extractNetworkFromPos(Object level, int x, int y, int z, String source) {
        Object be = IntegrationHelper.getBlockEntityAt(level, x, y, z);
        if (be == null || !be.getClass().getName().contains("refinedstorage")) return null;
        return extractNetworkFromObject(be, source + "(" + x + "," + y + "," + z + ")");
    }

    private LocatedNetwork extractNetworkFromObject(Object obj, String source) {
        if (obj == null) return null;
        // RS2: NetworkNodeContainerProvider -> getContainers() -> container.getNode().getNetwork()
        Object containers = ReflectUtil.invoke(obj, "getContainers");
        if (containers instanceof Collection<?> col) {
            for (Object container : col) {
                Object node = ReflectUtil.invoke(container, "getNode");
                Object net = node != null ? ReflectUtil.invoke(node, "getNetwork") : null;
                if (net != null) return new LocatedNetwork(net, isRs2Network(net), source);
            }
        }
        // RS2 / RS1 direct node or network getter
        Object node = ReflectUtil.invoke(obj, "getNode");
        if (node != null) {
            Object net = ReflectUtil.invoke(node, "getNetwork");
            if (net != null) return new LocatedNetwork(net, isRs2Network(net), source);
        }
        Object net = ReflectUtil.invoke(obj, "getNetwork");
        if (net != null) return new LocatedNetwork(net, isRs2Network(net), source);

        // Open GridMenu -> getGrid() -> getNetwork()
        Object grid = ReflectUtil.invoke(obj, "getGrid");
        if (grid != null) {
            LocatedNetwork nested = extractNetworkFromObject(grid, source);
            if (nested != null) return nested;
        }
        return null;
    }

    private boolean isRs2Network(Object net) {
        return net != null && ReflectUtil.hasClass("com.refinedmods.refinedstorage.api.network.Network")
                && ReflectUtil.findClass("com.refinedmods.refinedstorage.api.network.Network").isInstance(net);
    }

    private Object getRs2Component(Object net, String componentClassName) {
        Class<?> compCls = ReflectUtil.findClass(componentClassName);
        if (compCls == null) return null;
        return ReflectUtil.invoke(net, "getComponent", new Class<?>[]{Class.class}, compCls);
    }

    // --- Tool Implementations ---

    private JsonObject getNetworkSummary(GameBridge bridge, Integer x, Integer y, Integer z, int scanRadius) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            LocatedNetwork loc = locateNetwork(bridge, x, y, z, scanRadius);
            Object net = loc.network();
            JsonObject out = new JsonObject();
            out.addProperty("rs_generation", loc.isRs2() ? "RS2 (1.21+)" : "RS1 (1.20)");
            out.addProperty("located_via", loc.source());

            if (loc.isRs2()) {
                Object energyComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.energy.EnergyNetworkComponent");
                if (energyComp != null) {
                    JsonObject e = new JsonObject();
                    long stored = ReflectUtil.asLong(ReflectUtil.invoke(energyComp, "getStored"), 0);
                    long cap = ReflectUtil.asLong(ReflectUtil.invoke(energyComp, "getCapacity"), 0);
                    e.addProperty("stored", stored);
                    e.addProperty("capacity", cap);
                    e.addProperty("unit", "FE");
                    if (cap > 0) e.addProperty("percent", Math.round(stored * 10000.0 / cap) / 100.0);
                    out.add("energy", e);
                }
                Object graphComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.node.GraphNetworkComponent");
                if (graphComp != null) {
                    Object nodes = ReflectUtil.invoke(graphComp, "getContainers");
                    if (nodes instanceof Collection<?> col) out.addProperty("node_count", col.size());
                }
                Object storageComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.storage.StorageNetworkComponent");
                if (storageComp != null) {
                    JsonObject st = new JsonObject();
                    st.addProperty("stored", ReflectUtil.asLong(ReflectUtil.invoke(storageComp, "getStored"), 0));
                    st.addProperty("capacity", ReflectUtil.asLong(ReflectUtil.invoke(storageComp, "getCapacity"), 0));
                    out.add("storage", st);
                }
                Object autoComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent");
                if (autoComp != null) {
                    Object statuses = ReflectUtil.invoke(autoComp, "getStatuses");
                    if (statuses instanceof Collection<?> col) out.addProperty("active_crafting_tasks", col.size());
                    Object outputs = ReflectUtil.invoke(autoComp, "getOutputs");
                    if (outputs instanceof Collection<?> col) out.addProperty("craftable_count", col.size());
                }
            } else {
                // RS1
                Object energyStorage = ReflectUtil.invoke(net, "getEnergyStorage");
                JsonObject e = IntegrationHelper.serializeEnergyStorage(energyStorage, "FE");
                if (e != null) {
                    Object usage = ReflectUtil.invoke(net, "getEnergyUsage");
                    if (usage instanceof Number n) e.addProperty("usage_per_tick", n.intValue());
                    out.add("energy", e);
                }
                Object graph = ReflectUtil.invoke(net, "getNodeGraph");
                if (graph != null) {
                    Object all = ReflectUtil.invoke(graph, "all");
                    if (all instanceof Collection<?> col) out.addProperty("node_count", col.size());
                }
                Object cm = ReflectUtil.invoke(net, "getCraftingManager");
                if (cm != null) {
                    Object tasks = ReflectUtil.invoke(cm, "getTasks");
                    if (tasks instanceof Collection<?> col) out.addProperty("active_crafting_tasks", col.size());
                    Object patterns = ReflectUtil.invoke(cm, "getPatterns");
                    if (patterns instanceof Collection<?> col) out.addProperty("pattern_count", col.size());
                }
            }
            return out;
        });
    }

    private JsonObject listStorage(GameBridge bridge, Integer x, Integer y, Integer z, String search, int limit) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            LocatedNetwork loc = locateNetwork(bridge, x, y, z, 16);
            Object net = loc.network();
            String needle = search != null ? search.toLowerCase(Locale.ROOT).trim() : null;
            int cap = Math.max(1, Math.min(limit, 500));
            JsonArray entries = new JsonArray();

            if (loc.isRs2()) {
                Object storageComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.storage.StorageNetworkComponent");
                Object all = storageComp != null ? ReflectUtil.invoke(storageComp, "getAll") : null;
                if (all instanceof Collection<?> col) {
                    for (Object ra : col) {
                        if (entries.size() >= cap) break;
                        Object resource = ReflectUtil.invoke(ra, "resource");
                        long amount = ReflectUtil.asLong(ReflectUtil.invoke(ra, "amount"), 0);
                        String text = resource != null ? resource.toString() : "";
                        if (needle != null && !needle.isEmpty() && !text.toLowerCase(Locale.ROOT).contains(needle)) continue;
                        JsonObject row = new JsonObject();
                        row.addProperty("resource", text);
                        row.addProperty("amount", amount);
                        entries.add(row);
                    }
                }
            } else {
                // RS1 items + fluids
                collectRs1Cache(ReflectUtil.invoke(net, "getItemStorageCache"), "item", needle, cap, entries);
                collectRs1Cache(ReflectUtil.invoke(net, "getFluidStorageCache"), "fluid", needle, cap, entries);
            }

            JsonObject out = new JsonObject();
            out.addProperty("rs_generation", loc.isRs2() ? "RS2 (1.21+)" : "RS1 (1.20)");
            out.addProperty("count", entries.size());
            out.add("entries", entries);
            return out;
        });
    }

    private void collectRs1Cache(Object cache, String kind, String needle, int cap, JsonArray out) {
        if (cache == null) return;
        Object listObj = ReflectUtil.invoke(cache, "getList");
        Object stacks = listObj != null ? ReflectUtil.invoke(listObj, "getStacks") : null;
        if (!(stacks instanceof Collection<?> col)) return;
        for (Object entry : col) {
            if (out.size() >= cap) break;
            Object stack = ReflectUtil.invoke(entry, "getStack");
            if (stack == null) continue;
            JsonObject row = "item".equals(kind)
                    ? IntegrationHelper.serializeItemStackSimple(stack)
                    : IntegrationHelper.serializeFluidStack(stack);
            if (row == null) continue;
            row.addProperty("kind", kind);
            if (needle != null && !needle.isEmpty() && !row.toString().toLowerCase(Locale.ROOT).contains(needle)) continue;
            out.add(row);
        }
    }

    private JsonObject listCraftables(GameBridge bridge, Integer x, Integer y, Integer z, String search, int limit) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            LocatedNetwork loc = locateNetwork(bridge, x, y, z, 16);
            Object net = loc.network();
            String needle = search != null ? search.toLowerCase(Locale.ROOT).trim() : null;
            int cap = Math.max(1, Math.min(limit, 200));
            JsonArray arr = new JsonArray();

            if (loc.isRs2()) {
                Object autoComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent");
                Object outputs = autoComp != null ? ReflectUtil.invoke(autoComp, "getOutputs") : null;
                if (outputs instanceof Collection<?> col) {
                    for (Object res : col) {
                        if (arr.size() >= cap) break;
                        String text = res != null ? res.toString() : "";
                        if (needle != null && !needle.isEmpty() && !text.toLowerCase(Locale.ROOT).contains(needle)) continue;
                        JsonObject row = new JsonObject();
                        row.addProperty("output", text);
                        arr.add(row);
                    }
                }
            } else {
                Object cm = ReflectUtil.invoke(net, "getCraftingManager");
                Object patterns = cm != null ? ReflectUtil.invoke(cm, "getPatterns") : null;
                if (patterns instanceof Collection<?> col) {
                    for (Object p : col) {
                        if (arr.size() >= cap) break;
                        Object outs = ReflectUtil.invoke(p, "getOutputs");
                        String text = outs != null ? outs.toString() : p.toString();
                        if (needle != null && !needle.isEmpty() && !text.toLowerCase(Locale.ROOT).contains(needle)) continue;
                        JsonObject row = new JsonObject();
                        row.addProperty("outputs", text);
                        Object proc = ReflectUtil.invoke(p, "isProcessing");
                        if (proc instanceof Boolean b) row.addProperty("processing", b);
                        arr.add(row);
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("count", arr.size());
            out.add("craftables", arr);
            return out;
        });
    }

    private JsonObject getCraftingTasks(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            LocatedNetwork loc = locateNetwork(bridge, x, y, z, 16);
            Object net = loc.network();
            JsonArray arr = new JsonArray();

            if (loc.isRs2()) {
                Object autoComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent");
                Object statuses = autoComp != null ? ReflectUtil.invoke(autoComp, "getStatuses") : null;
                if (statuses instanceof Collection<?> col) {
                    for (Object st : col) {
                        JsonObject row = new JsonObject();
                        Object info = ReflectUtil.invoke(st, "info");
                        if (info != null) {
                            Object id = ReflectUtil.invoke(info, "id");
                            if (id != null) row.addProperty("task_id", id.toString());
                            Object res = ReflectUtil.invoke(info, "resource");
                            if (res != null) row.addProperty("resource", res.toString());
                            Object amt = ReflectUtil.invoke(info, "amount");
                            if (amt instanceof Number n) row.addProperty("amount", n.longValue());
                        }
                        Object pct = ReflectUtil.invoke(st, "percentageCompleted");
                        if (pct instanceof Number n) row.addProperty("percent_completed", Math.round(n.doubleValue() * 10000.0) / 100.0);
                        arr.add(row);
                    }
                }
            } else {
                Object cm = ReflectUtil.invoke(net, "getCraftingManager");
                Object tasks = cm != null ? ReflectUtil.invoke(cm, "getTasks") : null;
                if (tasks instanceof Collection<?> col) {
                    for (Object t : col) {
                        JsonObject row = new JsonObject();
                        Object id = ReflectUtil.invoke(t, "getId");
                        if (id != null) row.addProperty("task_id", id.toString());
                        Object qty = ReflectUtil.invoke(t, "getQuantity");
                        if (qty instanceof Number n) row.addProperty("amount", n.intValue());
                        Object pct = ReflectUtil.invoke(t, "getCompletionPercentage");
                        if (pct instanceof Number n) row.addProperty("percent_completed", n.intValue());
                        Object req = ReflectUtil.invoke(t, "getRequested");
                        if (req != null) row.addProperty("requested", req.toString());
                        arr.add(row);
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("count", arr.size());
            out.add("tasks", arr);
            return out;
        });
    }

    private JsonObject submitOrCancelCrafting(
            GameBridge bridge, String action, String target, int amount, String taskId,
            Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            LocatedNetwork loc = locateNetwork(bridge, x, y, z, 16);
            Object net = loc.network();
            JsonObject out = new JsonObject();
            out.addProperty("action", action);

            if ("cancel".equalsIgnoreCase(action)) {
                if (taskId == null || taskId.isBlank()) {
                    throw new IllegalArgumentException("task_id is required for action='cancel'.");
                }
                UUID uuid = UUID.fromString(taskId.trim());
                if (loc.isRs2()) {
                    Object autoComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent");
                    Class<?> taskIdCls = ReflectUtil.findClass("com.refinedmods.refinedstorage.api.autocrafting.task.TaskId");
                    Object tidObj = uuid;
                    if (taskIdCls != null) {
                        try {
                            tidObj = taskIdCls.getConstructor(UUID.class).newInstance(uuid);
                        } catch (Throwable ignored) {
                        }
                    }
                    ReflectUtil.invoke(autoComp, "cancel", new Class<?>[]{tidObj.getClass()}, tidObj);
                } else {
                    Object cm = ReflectUtil.invoke(net, "getCraftingManager");
                    ReflectUtil.invoke(cm, "cancel", new Class<?>[]{UUID.class}, uuid);
                }
                out.addProperty("cancelled", true);
                out.addProperty("task_id", taskId);
                return out;
            }

            if (target == null || target.isBlank()) {
                throw new IllegalArgumentException("target is required for action='submit'.");
            }
            String needle = target.toLowerCase(Locale.ROOT).trim();

            if (loc.isRs2()) {
                Object autoComp = getRs2Component(net, "com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent");
                Object outputs = autoComp != null ? ReflectUtil.invoke(autoComp, "getOutputs") : null;
                Object matched = null;
                if (outputs instanceof Collection<?> col) {
                    for (Object res : col) {
                        if (res != null && res.toString().toLowerCase(Locale.ROOT).contains(needle)) {
                            matched = res;
                            break;
                        }
                    }
                }
                if (matched == null) {
                    throw new IllegalArgumentException("No craftable output matching '" + target + "' in RS2 network.");
                }
                // Try startTask(ResourceKey, long, Actor, CancellationToken)
                Object emptyActor = ReflectUtil.getStaticField("com.refinedmods.refinedstorage.api.storage.Actor", "EMPTY");
                Object noneToken = ReflectUtil.getStaticField("com.refinedmods.refinedstorage.api.autocrafting.calculation.CancellationToken", "NONE");
                Object result = null;
                for (var m : autoComp.getClass().getMethods()) {
                    if (m.getName().equals("startTask") && m.getParameterCount() == 4) {
                        result = m.invoke(autoComp, matched, (long) Math.max(1, amount), emptyActor, noneToken);
                        break;
                    }
                }
                out.addProperty("submitted", result != null);
                out.addProperty("target", matched.toString());
                out.addProperty("amount", amount);
                if (result != null) out.addProperty("result", result.toString());
                return out;
            } else {
                Object cm = ReflectUtil.invoke(net, "getCraftingManager");
                Object patterns = cm != null ? ReflectUtil.invoke(cm, "getPatterns") : null;
                Object matchedStack = null;
                if (patterns instanceof Collection<?> col) {
                    for (Object p : col) {
                        Object outs = ReflectUtil.invoke(p, "getOutputs");
                        if (outs instanceof Collection<?> outStacks) {
                            for (Object s : outStacks) {
                                if (s != null && s.toString().toLowerCase(Locale.ROOT).contains(needle)) {
                                    matchedStack = s;
                                    break;
                                }
                            }
                        }
                        if (matchedStack != null) break;
                    }
                }
                if (matchedStack == null) {
                    throw new IllegalArgumentException("No craftable output matching '" + target + "' in RS1 network.");
                }
                Object calc = null;
                for (var m : cm.getClass().getMethods()) {
                    if (m.getName().equals("create") && m.getParameterCount() == 2) {
                        calc = m.invoke(cm, matchedStack, Math.max(1, amount));
                        break;
                    }
                }
                Object err = calc != null ? ReflectUtil.invoke(calc, "getError") : null;
                if (err != null) {
                    out.addProperty("submitted", false);
                    out.addProperty("error", err.toString());
                    return out;
                }
                Object task = calc != null ? ReflectUtil.invoke(calc, "getTask") : null;
                if (task != null) {
                    for (var m : cm.getClass().getMethods()) {
                        if (m.getName().equals("start") && m.getParameterCount() == 1) {
                            m.invoke(cm, task);
                            break;
                        }
                    }
                    out.addProperty("submitted", true);
                    Object tid = ReflectUtil.invoke(task, "getId");
                    if (tid != null) out.addProperty("task_id", tid.toString());
                } else {
                    out.addProperty("submitted", false);
                }
                out.addProperty("target", matchedStack.toString());
                out.addProperty("amount", amount);
                return out;
            }
        });
    }
}
