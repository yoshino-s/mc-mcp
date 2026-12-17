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

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * Conditional integration for Pipez (MC 1.20.x & 1.21.x).
 * Inspects Item/Fluid/Energy/Gas/Universal pipes: extracting & disconnected faces,
 * adjacent target blocks, installed upgrade tiers & transfer rates, redstone/distribution/filter
 * modes, rich filter entries (tags, metadata, destination routing), cached network endpoints,
 * and contiguous pipe network scanning.
 */
public final class PipezIntegration implements ModIntegration {

    @Override
    public String id() {
        return "pipez";
    }

    @Override
    public String displayName() {
        return "Pipez";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("pipez");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("pipez");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "pipez_get_pipe_info",
                "[Pipez] Inspect a Pipez pipe (Item/Fluid/Energy/Gas/Universal): pipe types, extracting & disconnected faces, adjacent neighbor blocks, installed upgrade tiers & rates, redstone/distribution/filter modes, detailed filters (incl. destination routing & metadata), and connected endpoints. Omit coords to inspect open Pipez UI or crosshair block.",
                "pipez",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getPipeInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));

        registry.register(new McpTool(
                "pipez_scan_network",
                "[Pipez] Trace a contiguous Pipez pipe network starting from a pipe block (coords, open UI, or crosshair): counts all connected pipes, summarizes every extracting face (upgrades, modes, filters), and lists all unique connected machine/storage endpoints.",
                "pipez",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional starting pipe X coordinate")
                        .intProp("y", "Optional starting pipe Y coordinate")
                        .intProp("z", "Optional starting pipe Z coordinate")
                        .intProp("limit", "Maximum pipe blocks to traverse (default 64, max 256)")
                        .build(),
                args -> McpToolResult.json(scanPipeNetwork(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 64), 256))))
        ));

        return List.of("pipez_get_pipe_info", "pipez_scan_network");
    }

    private JsonObject getPipeInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("pipez")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_pipez", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }
            return inspectPipeTile(bridge, be, true);
        });
    }

    private JsonObject inspectPipeTile(GameBridge bridge, Object be, boolean includeConnections) {
        JsonObject out = new JsonObject();
        out.addProperty("is_pipez", true);
        IntegrationHelper.addCommonHeader(be, out);

        Object level = ReflectUtil.invoke(be, "getLevel");
        Object bePos = ReflectUtil.invoke(be, "getBlockPos");

        Object redstonePowered = ReflectUtil.invoke(be, "isRedstonePowered");
        if (redstonePowered instanceof Boolean b) out.addProperty("redstone_powered", b);

        Object pipeTypesObj = ReflectUtil.invoke(be, "getPipeTypes");
        Object[] pipeTypes = pipeTypesObj instanceof Object[] arr ? arr : new Object[0];
        JsonArray typesArr = new JsonArray();
        for (Object pt : pipeTypes) {
            if (pt != null) typesArr.add(pt.getClass().getSimpleName());
        }
        out.add("pipe_types", typesArr);

        Class<?> dirCls = ReflectUtil.findClass("net.minecraft.core.Direction");
        Class<?> pipeTypeCls = ReflectUtil.findClass("de.maxhenkel.pipez.blocks.tileentity.types.PipeType");
        Class<?> upgradeCls = ReflectUtil.findClass("de.maxhenkel.pipez.Upgrade");

        JsonObject sidesJson = new JsonObject();
        for (Object dir : IntegrationHelper.allDirections()) {
            boolean extracting = ReflectUtil.asBoolean(
                    ReflectUtil.invoke(be, "isExtracting", new Class<?>[]{dirCls}, dir), false);
            boolean disconnected = ReflectUtil.asBoolean(
                    ReflectUtil.invoke(be, "isDisconnected", new Class<?>[]{dirCls}, dir), false);
            Object upgrade = ReflectUtil.invoke(be, "getUpgrade", new Class<?>[]{dirCls}, dir);
            Object upgradeStack = ReflectUtil.invoke(be, "getUpgradeItem", new Class<?>[]{dirCls}, dir);
            boolean hasUpgradeItem = upgradeStack != null
                    && !ReflectUtil.asBoolean(ReflectUtil.invoke(upgradeStack, "isEmpty"), true);

            if (!extracting && !disconnected && !hasUpgradeItem) continue;

            JsonObject sideObj = new JsonObject();
            sideObj.addProperty("extracting", extracting);
            sideObj.addProperty("disconnected", disconnected);

            if (upgrade != null) sideObj.addProperty("upgrade", upgrade.toString());
            if (hasUpgradeItem) {
                JsonObject stackJson = bridge.serializeItemStackObject(upgradeStack);
                if (stackJson != null && !stackJson.has("empty")) sideObj.add("upgrade_item", stackJson);
            }

            // Identify adjacent block on this side
            if (level != null && bePos != null && dirCls != null) {
                Object adjPos = ReflectUtil.invoke(bePos, "relative", new Class<?>[]{dirCls}, dir);
                if (adjPos != null) {
                    String neighborBlock = describeBlockAt(level, adjPos);
                    if (neighborBlock != null) sideObj.addProperty("adjacent_block", neighborBlock);
                }
            }

            if (extracting && pipeTypeCls != null && pipeTypes.length > 0) {
                JsonArray perType = new JsonArray();
                for (Object pt : pipeTypes) {
                    if (pt == null) continue;
                    JsonObject cfg = new JsonObject();
                    cfg.addProperty("pipe_type", pt.getClass().getSimpleName());

                    if (upgrade != null && upgradeCls != null) {
                        Object rate = ReflectUtil.invoke(pt, "getRate", new Class<?>[]{upgradeCls}, upgrade);
                        if (rate instanceof Number n) cfg.addProperty("transfer_rate", n.intValue());
                    }

                    Object rm = ReflectUtil.invoke(be, "getRedstoneMode", new Class<?>[]{dirCls, pipeTypeCls}, dir, pt);
                    if (rm != null) cfg.addProperty("redstone_mode", rm.toString());
                    Object dist = ReflectUtil.invoke(be, "getDistribution", new Class<?>[]{dirCls, pipeTypeCls}, dir, pt);
                    if (dist != null) cfg.addProperty("distribution", dist.toString());
                    Object fm = ReflectUtil.invoke(be, "getFilterMode", new Class<?>[]{dirCls, pipeTypeCls}, dir, pt);
                    if (fm != null) cfg.addProperty("filter_mode", fm.toString());
                    Object enabled = ReflectUtil.invoke(be, "isEnabled", new Class<?>[]{dirCls, pipeTypeCls}, dir, pt);
                    if (enabled instanceof Boolean b) cfg.addProperty("enabled", b);

                    Object filtersObj = ReflectUtil.invoke(be, "getFilters", new Class<?>[]{dirCls, pipeTypeCls}, dir, pt);
                    if (filtersObj instanceof Collection<?> fCol && !fCol.isEmpty()) {
                        JsonArray fArr = new JsonArray();
                        for (Object f : fCol) {
                            if (f == null) continue;
                            JsonObject fj = new JsonObject();
                            Object tag = ReflectUtil.invoke(f, "getTag");
                            if (tag != null) {
                                Object tagName = ReflectUtil.invoke(tag, "getName");
                                fj.addProperty("target", tagName != null ? tagName.toString() : tag.toString());
                                fj.addProperty("target_class", tag.getClass().getSimpleName());
                            }
                            Object invert = ReflectUtil.invoke(f, "isInvert");
                            if (invert instanceof Boolean b) fj.addProperty("invert", b);
                            Object exact = ReflectUtil.invoke(f, "isExactMetadata");
                            if (exact instanceof Boolean b) fj.addProperty("exact_metadata", b);
                            Object meta = ReflectUtil.invoke(f, "getMetadata");
                            if (meta != null) {
                                String ms = meta.toString();
                                if (ms.length() > 300) ms = ms.substring(0, 300) + "...";
                                fj.addProperty("metadata", ms);
                            }
                            Object dest = ReflectUtil.invoke(f, "getDestination");
                            if (dest != null) {
                                JsonObject dj = new JsonObject();
                                Object dpos = ReflectUtil.invoke(dest, "getPos");
                                if (dpos != null) {
                                    dj.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(dpos, "getX"), 0));
                                    dj.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(dpos, "getY"), 0));
                                    dj.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(dpos, "getZ"), 0));
                                }
                                Object ddir = ReflectUtil.invoke(dest, "getDirection");
                                if (ddir != null) dj.addProperty("side", ddir.toString().toLowerCase());
                                fj.add("destination", dj);
                            }
                            fArr.add(fj);
                        }
                        cfg.addProperty("filter_count", fCol.size());
                        cfg.add("filters", fArr);
                    }
                    perType.add(cfg);
                }
                sideObj.add("configurations", perType);
            }
            sidesJson.add(dir.toString().toLowerCase(), sideObj);
        }
        out.add("sides", sidesJson);

        if (includeConnections) {
            Object conns = ReflectUtil.invoke(be, "getConnections");
            if (conns instanceof Collection<?> col) {
                JsonArray connArr = new JsonArray();
                int count = 0;
                for (Object c : col) {
                    if (c == null || count >= 64) break;
                    JsonObject cj = new JsonObject();
                    Object pos = ReflectUtil.invoke(c, "getPos");
                    if (pos != null) {
                        cj.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                        cj.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                        cj.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
                        if (level != null) {
                            String blk = describeBlockAt(level, pos);
                            if (blk != null) cj.addProperty("block", blk);
                        }
                    }
                    Object dir = ReflectUtil.invoke(c, "getDirection");
                    if (dir != null) cj.addProperty("direction", dir.toString().toLowerCase());
                    Object dist = ReflectUtil.invoke(c, "getDistance");
                    if (dist instanceof Number n) cj.addProperty("distance", n.intValue());
                    connArr.add(cj);
                    count++;
                }
                out.addProperty("connection_count", col.size());
                out.add("connections", connArr);
            }
        }

        return out;
    }

    private JsonObject scanPipeNetwork(GameBridge bridge, Integer x, Integer y, Integer z, int limit) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object startBe = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (startBe == null || !startBe.getClass().getName().contains("pipez")) {
                throw new IllegalArgumentException("Target block is not a Pipez pipe.");
            }
            Object level = ReflectUtil.invoke(startBe, "getLevel");
            Object startPos = ReflectUtil.invoke(startBe, "getBlockPos");
            if (level == null || startPos == null) {
                throw new IllegalStateException("Pipe BlockEntity has no level or position.");
            }

            Class<?> dirCls = ReflectUtil.findClass("net.minecraft.core.Direction");
            Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
            Object[] dirs = IntegrationHelper.allDirections();

            Queue<Object> queue = new ArrayDeque<>();
            Set<String> visited = new HashSet<>();
            queue.add(startBe);
            visited.add(posKey(startPos));

            int pipeCount = 0;
            boolean truncated = false;
            JsonArray extractors = new JsonArray();
            JsonArray endpoints = new JsonArray();
            Set<String> seenEndpoints = new HashSet<>();

            while (!queue.isEmpty()) {
                Object pipeBe = queue.poll();
                if (pipeCount >= limit) {
                    truncated = true;
                    break;
                }
                pipeCount++;

                JsonObject info = inspectPipeTile(bridge, pipeBe, false);
                JsonObject sides = info.getAsJsonObject("sides");
                if (sides != null && sides.size() > 0) {
                    JsonObject ext = new JsonObject();
                    ext.addProperty("x", info.get("x").getAsInt());
                    ext.addProperty("y", info.get("y").getAsInt());
                    ext.addProperty("z", info.get("z").getAsInt());
                    ext.add("pipe_types", info.get("pipe_types"));
                    ext.add("sides", sides);
                    extractors.add(ext);
                }

                // Collect unique cached endpoints from first/all pipes
                Object conns = ReflectUtil.invoke(pipeBe, "getConnections");
                if (conns instanceof Collection<?> col) {
                    for (Object c : col) {
                        if (c == null || endpoints.size() >= 100) break;
                        Object cpos = ReflectUtil.invoke(c, "getPos");
                        Object cdir = ReflectUtil.invoke(c, "getDirection");
                        if (cpos == null) continue;
                        String eKey = posKey(cpos) + ":" + (cdir != null ? cdir : "");
                        if (seenEndpoints.add(eKey)) {
                            JsonObject ej = new JsonObject();
                            ej.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(cpos, "getX"), 0));
                            ej.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(cpos, "getY"), 0));
                            ej.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(cpos, "getZ"), 0));
                            if (cdir != null) ej.addProperty("direction", cdir.toString().toLowerCase());
                            String blk = describeBlockAt(level, cpos);
                            if (blk != null) ej.addProperty("block", blk);
                            endpoints.add(ej);
                        }
                    }
                }

                // BFS to connected neighboring Pipez pipes of the same class
                Object pos = ReflectUtil.invoke(pipeBe, "getBlockPos");
                if (pos == null || dirCls == null || bpCls == null) continue;
                for (Object dir : dirs) {
                    boolean disc = ReflectUtil.asBoolean(
                            ReflectUtil.invoke(pipeBe, "isDisconnected", new Class<?>[]{dirCls}, dir), false);
                    if (disc) continue;
                    Object nextPos = ReflectUtil.invoke(pos, "relative", new Class<?>[]{dirCls}, dir);
                    if (nextPos == null) continue;
                    String key = posKey(nextPos);
                    if (visited.contains(key)) continue;
                    Object nextBe = ReflectUtil.invoke(level, "getBlockEntity", new Class<?>[]{bpCls}, nextPos);
                    if (nextBe != null && nextBe.getClass().equals(pipeBe.getClass())) {
                        visited.add(key);
                        queue.add(nextBe);
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("pipe_class", startBe.getClass().getSimpleName());
            out.addProperty("origin_x", ReflectUtil.asInt(ReflectUtil.invoke(startPos, "getX"), 0));
            out.addProperty("origin_y", ReflectUtil.asInt(ReflectUtil.invoke(startPos, "getY"), 0));
            out.addProperty("origin_z", ReflectUtil.asInt(ReflectUtil.invoke(startPos, "getZ"), 0));
            out.addProperty("pipes_scanned", pipeCount);
            out.addProperty("truncated", truncated);
            out.addProperty("extractor_pipe_count", extractors.size());
            out.add("extractors", extractors);
            out.addProperty("endpoint_count", endpoints.size());
            out.add("endpoints", endpoints);
            return out;
        });
    }

    private static String posKey(Object pos) {
        int x = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
        int z = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
        return x + "," + y + "," + z;
    }

    private static String describeBlockAt(Object level, Object pos) {
        Class<?> bpCls = ReflectUtil.findClass("net.minecraft.core.BlockPos");
        if (bpCls == null) return null;
        Object state = ReflectUtil.invoke(level, "getBlockState", new Class<?>[]{bpCls}, pos);
        if (state == null) return null;
        Object block = ReflectUtil.invoke(state, "getBlock");
        if (block == null) return null;
        Class<?> regCls = ReflectUtil.findClass("net.minecraft.core.registries.BuiltInRegistries");
        if (regCls != null) {
            Object blockReg = ReflectUtil.getStaticField(regCls, "BLOCK");
            if (blockReg != null) {
                Object key = ReflectUtil.invoke(blockReg, "getKey", new Class<?>[]{Object.class}, block);
                if (key != null) return key.toString();
            }
        }
        return block.toString();
    }
}
