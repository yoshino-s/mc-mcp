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

/**
 * Conditional integration for Pipez (MC 1.20.x & 1.21.x).
 * Inspects Item/Fluid/Energy/Gas/Universal pipes: extracting & disconnected sides,
 * installed upgrade tier, redstone mode, distribution mode, whitelist/blacklist filter mode,
 * filter entries, and cached network connections.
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
        return bridge.isModLoaded("pipez")
                && ReflectUtil.hasClass("de.maxhenkel.pipez.blocks.tileentity.PipeTileEntity");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "pipez_get_pipe_info",
                "[Pipez] Inspect a Pipez pipe (Item/Fluid/Energy/Gas/Universal): pipe types, extracting & disconnected faces, installed upgrade tiers, redstone/distribution/filter modes, filters, and connected endpoints. Omit coords to inspect open Pipez UI or crosshair block.",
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
        return List.of("pipez_get_pipe_info");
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

            JsonObject out = new JsonObject();
            out.addProperty("is_pipez", true);
            IntegrationHelper.addCommonHeader(be, out);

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

            JsonObject sidesJson = new JsonObject();
            for (Object dir : IntegrationHelper.allDirections()) {
                boolean extracting = ReflectUtil.asBoolean(
                        ReflectUtil.invoke(be, "isExtracting", new Class<?>[]{dirCls}, dir), false);
                boolean disconnected = ReflectUtil.asBoolean(
                        ReflectUtil.invoke(be, "isDisconnected", new Class<?>[]{dirCls}, dir), false);
                if (!extracting && !disconnected) continue;

                JsonObject sideObj = new JsonObject();
                sideObj.addProperty("extracting", extracting);
                sideObj.addProperty("disconnected", disconnected);

                Object upgrade = ReflectUtil.invoke(be, "getUpgrade", new Class<?>[]{dirCls}, dir);
                if (upgrade != null) sideObj.addProperty("upgrade", upgrade.toString());

                Object upgradeStack = ReflectUtil.invoke(be, "getUpgradeItem", new Class<?>[]{dirCls}, dir);
                JsonObject stackJson = IntegrationHelper.serializeItemStackSimple(upgradeStack);
                if (stackJson != null) sideObj.add("upgrade_item", stackJson);

                if (extracting && pipeTypeCls != null && pipeTypes.length > 0) {
                    JsonArray perType = new JsonArray();
                    for (Object pt : pipeTypes) {
                        if (pt == null) continue;
                        JsonObject cfg = new JsonObject();
                        cfg.addProperty("pipe_type", pt.getClass().getSimpleName());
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
                                if (tag != null) fj.addProperty("target", tag.toString());
                                Object invert = ReflectUtil.invoke(f, "isInvert");
                                if (invert instanceof Boolean b) fj.addProperty("invert", b);
                                Object exact = ReflectUtil.invoke(f, "isExactMetadata");
                                if (exact instanceof Boolean b) fj.addProperty("exact_metadata", b);
                                fArr.add(fj);
                            }
                            cfg.add("filters", fArr);
                        }
                        perType.add(cfg);
                    }
                    sideObj.add("configurations", perType);
                }
                sidesJson.add(dir.toString().toLowerCase(), sideObj);
            }
            out.add("sides", sidesJson);

            // Cached connections
            Object conns = ReflectUtil.invoke(be, "getConnections");
            if (conns instanceof Collection<?> col) {
                JsonArray connArr = new JsonArray();
                int count = 0;
                for (Object c : col) {
                    if (c == null || count >= 32) break;
                    JsonObject cj = new JsonObject();
                    Object pos = ReflectUtil.invoke(c, "getPos");
                    if (pos != null) {
                        cj.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                        cj.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                        cj.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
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

            return out;
        });
    }
}
