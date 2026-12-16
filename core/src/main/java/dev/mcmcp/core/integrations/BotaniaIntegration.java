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

import java.util.List;

/**
 * Conditional integration for Botania (植物魔法, MC 1.20.x & 1.21.x).
 * Inspects Mana Pools, Mana Spreaders, Generating/Functional Flowers, Runic Altar,
 * Terrestrial Agglomeration Plate, Petal Apothecary, Sparks & Augments, and Corporea blocks.
 */
public final class BotaniaIntegration implements ModIntegration {

    @Override
    public String id() {
        return "botania";
    }

    @Override
    public String displayName() {
        return "Botania";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("botania");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("botania")
                && (ReflectUtil.hasClass("vazkii.botania.api.mana.ManaReceiver")
                || ReflectUtil.hasClass("vazkii.botania.api.mana.ManaPool")
                || ReflectUtil.hasClass("vazkii.botania.common.block.block_entity.mana.ManaPoolBlockEntity"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "botania_get_block_info",
                "[Botania / 植物魔法] Inspect a Botania mana/flower/altar/corporea block: current & max mana, spark & augment, spreader burst/velocity/binding, generating/functional flower mana & bound pool, runic altar / terrestrial plate progress, petal apothecary state. Omit coords to inspect crosshair block.",
                "botania",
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
        return List.of("botania_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("botania")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_botania", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_botania", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Mana Pool / Mana Receiver / Mana Collector / Flowers
            Object curMana = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getCurrentMana"),
                    ReflectUtil.invoke(be, "getMana"));
            Object maxMana = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getMaxMana"),
                    ReflectUtil.getField(be, "manaCap"));
            if (curMana instanceof Number || maxMana instanceof Number) {
                JsonObject mana = new JsonObject();
                long cur = ReflectUtil.asLong(curMana, 0);
                long max = ReflectUtil.asLong(maxMana, 0);
                mana.addProperty("current", cur);
                if (max > 0) {
                    mana.addProperty("max", max);
                    mana.addProperty("percent", Math.round(cur * 10000.0 / max) / 100.0);
                }
                Object full = ReflectUtil.invoke(be, "isFull");
                if (full instanceof Boolean b) mana.addProperty("is_full", b);
                Object outputting = ReflectUtil.invoke(be, "isOutputtingPower");
                if (outputting instanceof Boolean b) mana.addProperty("outputting_power", b);
                out.add("mana", mana);
            }

            // 2. Spark & Augment
            Object spark = ReflectUtil.invoke(be, "getAttachedSpark");
            if (spark != null) {
                JsonObject sp = new JsonObject();
                sp.addProperty("attached", true);
                Object upgrade = ReflectUtil.invoke(spark, "getUpgrade");
                if (upgrade != null) sp.addProperty("augment", upgrade.toString());
                Object network = ReflectUtil.invoke(spark, "getNetwork");
                if (network != null) sp.addProperty("color", network.toString());
                out.add("spark", sp);
            }

            // 3. Binding (Spreader / Flower bound pool or collector)
            Object binding = ReflectUtil.invoke(be, "getBinding");
            if (binding != null) {
                JsonObject b = new JsonObject();
                b.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(binding, "getX"), 0));
                b.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(binding, "getY"), 0));
                b.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(binding, "getZ"), 0));
                out.add("bound_to", b);
            }

            // 4. Flower specific fields (burnTime, cooldown, redstoneSignal)
            Object burnTime = ReflectUtil.getField(be, "burnTime");
            Object redstone = ReflectUtil.getField(be, "redstoneSignal");
            if (burnTime instanceof Number n) out.addProperty("burn_time", n.intValue());
            if (redstone instanceof Number n) out.addProperty("redstone_signal", n.intValue());

            // 5. Runic Altar / Terrestrial Plate / Spreader fields
            Object manaToGet = ReflectUtil.getField(be, "manaToGet");
            if (manaToGet instanceof Number n && n.intValue() > 0) {
                out.addProperty("recipe_mana_required", n.intValue());
            }
            Object fluid = ReflectUtil.invoke(be, "getFluid");
            if (fluid != null) out.addProperty("apothecary_fluid", fluid.toString());

            // 6. Simple inventory items (Runic Altar / Petal Apothecary / Spreader lens)
            Object inv = ReflectUtil.invoke(be, "getItemHandler");
            if (inv != null) {
                Object sizeObj = ReflectUtil.invoke(inv, "getContainerSize");
                if (sizeObj instanceof Number n) {
                    JsonArray items = new JsonArray();
                    int size = Math.min(n.intValue(), 32);
                    for (int i = 0; i < size; i++) {
                        Object st = ReflectUtil.invoke(inv, "getItem", new Class<?>[]{int.class}, i);
                        JsonObject sj = IntegrationHelper.serializeItemStackSimple(st);
                        if (sj != null) {
                            sj.addProperty("slot", i);
                            items.add(sj);
                        }
                    }
                    if (!items.isEmpty()) out.add("items", items);
                }
            }

            return out;
        });
    }
}
