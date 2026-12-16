package dev.mcmcp.core.integrations;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.List;

/**
 * Conditional integration for Ars Nouveau (ATM10 flagship magic/automation mod, MC 1.20.x & 1.21.x).
 * Inspects Source Jars, Sourcelinks, Source Relays (linked to/from positions),
 * Enchanting Apparatus, Imbuement Chambers, Pedestals, and Mob Jars.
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
        return bridge.isModLoaded("ars_nouveau")
                && (ReflectUtil.hasClass("com.hollingsworth.arsnouveau.api.source.ISourceTile")
                || ReflectUtil.hasClass("com.hollingsworth.arsnouveau.ArsNouveau"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "ars_get_block_info",
                "[Ars Nouveau] Inspect an Ars Nouveau block (Source Jar, Sourcelink, Relay, Enchanting Apparatus, Imbuement Chamber, Pedestal): source stored/max/transfer rate, relay links, crafting progress, and held item. Omit coords to inspect crosshair block.",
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
        return List.of("ars_get_block_info");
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

            // 2. Relay links (toPos / fromPos)
            Object toPos = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getToPos"), ReflectUtil.getField(be, "toPos"));
            Object fromPos = IntegrationHelper.firstNonNull(ReflectUtil.invoke(be, "getFromPos"), ReflectUtil.getField(be, "fromPos"));
            if (toPos != null) out.addProperty("linked_to", formatBlockPos(toPos));
            if (fromPos != null) out.addProperty("linked_from", formatBlockPos(fromPos));

            // 3. Enchanting Apparatus / Imbuement Chamber / Pedestal state
            Object crafting = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "isCrafting"),
                    ReflectUtil.getField(be, "draining"));
            if (crafting instanceof Boolean b) out.addProperty("crafting", b);
            Object counter = ReflectUtil.getField(be, "counter");
            if (counter instanceof Number n) out.addProperty("progress_ticks", n.intValue());

            Object stack = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getStack"),
                    ReflectUtil.getField(be, "stack"));
            JsonObject sj = IntegrationHelper.serializeItemStackSimple(stack);
            if (sj != null) out.add("held_item", sj);

            return out;
        });
    }

    private static String formatBlockPos(Object pos) {
        int x = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0);
        int z = ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0);
        return x + ", " + y + ", " + z;
    }
}
