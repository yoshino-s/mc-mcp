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
 * Conditional integration for Astral Sorcery (星辉魔法).
 * Pure reflection — zero hard dependency; supports both modern 1.21 Data-backed TileEntities
 * and legacy Astral Sorcery TileEntity method layouts.
 *
 * Covers:
 * - Altars (Discovery/Attunement/Constellation/Trait/Radiance): tier, starlight/lumen, active recipe,
 *   focused constellation, focus item, multiblock status.
 * - Lightwell (liquid starlight tank, catalyst item), Chalice, Attunement Altar, Infuser,
 *   Collector/Focus Crystals, Lenses, Prisms, Celestial Gateway, Tree Beacon, Cave Illuminator.
 * - Player research progress & attunement (ResearchManager -> PlayerProgress).
 */
public final class AstralSorceryIntegration implements ModIntegration {

    private static final String RESEARCH_MANAGER = "hellfirepvp.astralsorcery.common.research.ResearchManager";

    @Override public String id() { return "astralsorcery"; }
    @Override public String displayName() { return "Astral Sorcery (星辉魔法)"; }
    @Override public List<String> requiredModIds() { return List.of("astralsorcery"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("astralsorcery")
                || ReflectUtil.hasClass(RESEARCH_MANAGER);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "astral_get_block_info",
                "[Astral Sorcery] Inspect an Astral Sorcery block entity (Altar, Lightwell, Attunement Altar, Infuser, Chalice, Collector/Focus Crystal, Lens, Prism, Celestial Gateway, Tree Beacon, Cave Illuminator): tier, starlight/lumen level, active recipe, focused constellation, liquid starlight tank, crystal attributes, and starlight network node. Omit coords to inspect open UI or crosshair block.",
                "astralsorcery",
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
                "astral_get_player_progress",
                "[Astral Sorcery] Inspect the player's Astral Sorcery research progress: tier reached, attuned constellation, known & seen constellations, discovered lumens/research flags, perk level/experience, and tome knowledge.",
                "astralsorcery",
                JsonHelper.objectSchema().build(),
                args -> McpToolResult.json(getPlayerProgress(bridge))
        ));

        return List.of("astral_get_block_info", "astral_get_player_progress");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("astralsorcery")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_astral_sorcery", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_astral_sorcery", true);
            IntegrationHelper.addCommonHeader(be, out);

            // Modern 1.21 Astral Sorcery stores state on `getData()` (TileEntitySynchronized.Data)
            Object data = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getData"),
                    ReflectUtil.getField(be, "data"),
                    be);

            // 1. Altar specifics
            Object altarType = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getAltarType"),
                    ReflectUtil.invoke(be, "getAltarLevel"));
            if (altarType != null) out.addProperty("altar_type", altarType.toString());

            Object focusItem = ReflectUtil.invoke(data, "getFocusItem");
            JsonObject focusJson = IntegrationHelper.serializeItemStackSimple(focusItem);
            if (focusJson != null) out.add("focus_item", focusJson);

            Object focusedConst = unwrapOptional(IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getFocusedConstellation"),
                    ReflectUtil.invoke(be, "getFocusedConstellation")));
            if (focusedConst != null) out.addProperty("focused_constellation", focusedConst.toString());

            Object activeRecipe = unwrapOptional(IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getActiveRecipe"),
                    ReflectUtil.invoke(be, "getActiveCraftingTask")));
            if (activeRecipe != null) {
                JsonObject ro = new JsonObject();
                ro.addProperty("active", true);
                Object tick = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(activeRecipe, "getCraftingTick"),
                        ReflectUtil.invoke(activeRecipe, "getTicksCrafting"),
                        ReflectUtil.getField(activeRecipe, "ticksCrafting"));
                Object total = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(activeRecipe, "getTotalCraftingTime"),
                        ReflectUtil.getField(activeRecipe, "totalCraftingTime"));
                if (tick instanceof Number n) ro.addProperty("crafting_tick", n.intValue());
                if (total instanceof Number n) ro.addProperty("total_crafting_time", n.intValue());
                out.add("active_recipe", ro);
            }

            // 2. Starlight / Lumen stored
            Object starlight = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getStarlightStored"),
                    ReflectUtil.invoke(data, "getStarlightStored"),
                    ReflectUtil.invoke(data, "getLumenStored"));
            Object maxStarlight = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getMaxStarlightStorage"),
                    ReflectUtil.invoke(data, "getMaxStarlightStorage"),
                    ReflectUtil.invoke(data, "getMaxLumenStorage"));
            if (starlight instanceof Number s) {
                JsonObject sl = new JsonObject();
                sl.addProperty("stored", s);
                if (maxStarlight instanceof Number m && m.doubleValue() > 0) {
                    sl.addProperty("capacity", m);
                    sl.addProperty("percent", Math.round(s.doubleValue() * 10000.0 / m.doubleValue()) / 100.0);
                }
                out.add("starlight", sl);
            }

            // 3. Lumen display tooltip (modern AS)
            Object tooltip = unwrapOptional(ReflectUtil.invoke(be, "getDisplayTooltip"));
            if (tooltip != null) {
                out.addProperty("lumen_display", tooltip.toString());
            }

            // 4. Multiblock structure match
            Object mbValid = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getMultiblockState"),
                    ReflectUtil.invoke(be, "hasMultiblock"));
            if (mbValid instanceof Boolean b) out.addProperty("multiblock_valid", b);

            // 5. Lightwell / Chalice fluid tank
            Object fluidTank = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getFluidTank"),
                    ReflectUtil.invoke(be, "getTank"));
            if (fluidTank != null) {
                JsonArray fluids = IntegrationHelper.readFluidHandler(fluidTank);
                if (fluids.size() > 0) out.add("fluids", fluids);
            } else {
                Object fluidStack = ReflectUtil.invoke(data, "getContainedFluid");
                JsonObject fj = IntegrationHelper.serializeFluidStack(fluidStack);
                if (fj != null) out.add("contained_fluid", fj);
            }

            // 6. Starlight transmission network node
            Object netNode = unwrapOptional(ReflectUtil.invoke(be, "getNetworkNode"));
            if (netNode != null) {
                JsonObject nn = new JsonObject();
                nn.addProperty("node_class", netNode.getClass().getSimpleName());
                Object sources = ReflectUtil.invoke(netNode, "getSources");
                if (sources instanceof Collection<?> c) nn.addProperty("source_count", c.size());
                Object targets = ReflectUtil.invoke(netNode, "getTargets");
                if (targets instanceof Collection<?> c) nn.addProperty("target_count", c.size());
                out.add("starlight_network_node", nn);
            }

            // 7. Crystal attributes & owner
            Object crystalAttrs = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getAttributes"),
                    ReflectUtil.invoke(be, "getCrystalAttributes"));
            if (crystalAttrs != null) out.addProperty("crystal_attributes", crystalAttrs.toString());

            Object owner = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(data, "getOwnerUuid"),
                    ReflectUtil.invoke(be, "getOwnerUUID"));
            if (owner != null) out.addProperty("owner_uuid", owner.toString());

            return out;
        });
    }

    private JsonObject getPlayerProgress(GameBridge bridge) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Class<?> rmCls = ReflectUtil.findClass(RESEARCH_MANAGER);
            if (rmCls == null) throw new IllegalStateException("Astral Sorcery ResearchManager class not found.");

            Object progress = null;
            Object sp = bridge.getServerPlayerObject();
            if (sp != null) {
                Class<?> playerCls = ReflectUtil.findClass("net.minecraft.world.entity.player.Player");
                Class<?> sideCls = ReflectUtil.findClass("net.neoforged.fml.LogicalSide");
                if (sideCls == null) sideCls = ReflectUtil.findClass("net.minecraftforge.fml.LogicalSide");
                Object serverSide = null;
                if (sideCls != null && sideCls.isEnum()) {
                    for (Object c : sideCls.getEnumConstants()) {
                        if ("SERVER".equals(c.toString())) serverSide = c;
                    }
                }
                if (playerCls != null && sideCls != null && serverSide != null) {
                    progress = ReflectUtil.invokeStatic(rmCls, "getProgress",
                            new Class<?>[]{playerCls, sideCls}, sp, serverSide);
                }
            }
            if (progress == null) {
                progress = ReflectUtil.invokeStatic(rmCls, "getClientProgress");
            }
            if (progress == null) {
                throw new IllegalStateException("Unable to read Astral Sorcery PlayerProgress for current player.");
            }

            JsonObject out = new JsonObject();
            Object valid = ReflectUtil.invoke(progress, "isValid");
            if (valid instanceof Boolean b) out.addProperty("valid", b);

            Object tier = ReflectUtil.invoke(progress, "getTierReached");
            if (tier != null) out.addProperty("tier_reached", tier.toString());

            Object isAttuned = ReflectUtil.invoke(progress, "isAttuned");
            if (isAttuned instanceof Boolean b) out.addProperty("is_attuned", b);

            Object attuned = unwrapOptional(ReflectUtil.invoke(progress, "getAttunedConstellation"));
            if (attuned != null) out.addProperty("attuned_constellation", attuned.toString());

            Object hasTome = ReflectUtil.invoke(progress, "hasReceivedTome");
            if (hasTome instanceof Boolean b) out.addProperty("has_received_tome", b);

            addStringCollection(ReflectUtil.invoke(progress, "getKnownConstellations"), out, "known_constellations");
            addStringCollection(ReflectUtil.invoke(progress, "getSeenConstellations"), out, "seen_constellations");
            addStringCollection(ReflectUtil.invoke(progress, "getDiscoveredLumen"), out, "discovered_lumens");
            addStringCollection(ReflectUtil.invoke(progress, "getKnownFlags"), out, "research_flags");

            Object perkData = ReflectUtil.invoke(progress, "getPerkData");
            if (perkData != null) {
                JsonObject pd = new JsonObject();
                Object exp = ReflectUtil.invoke(perkData, "getPerkExp");
                if (exp instanceof Number n) pd.addProperty("perk_exp", n.doubleValue());
                Object unlocked = ReflectUtil.invoke(perkData, "getAllSealedPerks");
                if (unlocked instanceof Collection<?> c) pd.addProperty("sealed_perks", c.size());
                out.add("perks", pd);
            }

            return out;
        });
    }

    private static Object unwrapOptional(Object obj) {
        if (obj instanceof Optional<?> opt) {
            return opt.orElse(null);
        }
        return obj;
    }

    private static void addStringCollection(Object colObj, JsonObject out, String key) {
        if (colObj instanceof Collection<?> col) {
            JsonArray arr = new JsonArray();
            for (Object item : col) {
                if (item != null) arr.add(item.toString());
            }
            out.add(key, arr);
        }
    }
}
