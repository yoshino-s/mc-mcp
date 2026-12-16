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
 * Conditional integration for Modular Machinery (模块化机械):
 * Supports Modular Machinery Reborn (MMR 1.21.x), Modular Machinery / MMCE (1.20.x),
 * and Custom Machinery (1.20.x & 1.21.x).
 */
public final class ModularMachineryIntegration implements ModIntegration {

    @Override
    public String id() {
        return "modularmachinery";
    }

    @Override
    public String displayName() {
        return "Modular Machinery / Custom Machinery";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("modular_machinery_reborn");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return (bridge.isModLoaded("modular_machinery_reborn")
                || bridge.isModLoaded("modularmachinery_reborn")
                || bridge.isModLoaded("modularmachinery")
                || bridge.isModLoaded("mmr")
                || bridge.isModLoaded("mmce")
                || bridge.isModLoaded("custommachinery"))
                && (ReflectUtil.hasClass("es.degrassi.mmreborn.common.entity.MachineControllerEntity")
                || ReflectUtil.hasClass("hellfirepvp.modularmachinery.common.tiles.base.TileMultiblockMachineController")
                || ReflectUtil.hasClass("fr.frinn.custommachinery.common.init.CustomMachineTile"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mm_get_machine_info",
                "[Modular Machinery / 模块化机械 & Custom Machinery] Inspect a Modular Machinery Reborn / MMCE / Custom Machinery controller or hatch: machine blueprint ID, multiblock formed state, crafting status & error message, active recipe & tick progress, and attached components/hatches (energy, fluid, item, chemical). Omit coords to inspect open UI or crosshair block.",
                "modularmachinery",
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
        return List.of("mm_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("mmreborn") && !cls.contains("modularmachinery") && !cls.contains("custommachinery")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_modular_machinery", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_modular_machinery", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Machine blueprint / definition ID
            Object foundMachine = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getFoundMachine"),
                    ReflectUtil.invoke(be, "getBlueprintMachine"),
                    ReflectUtil.invoke(be, "getMachine"));
            if (foundMachine != null) {
                Object regName = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(foundMachine, "getRegistryName"),
                        ReflectUtil.invoke(foundMachine, "getId"));
                out.addProperty("machine_id", regName != null ? regName.toString() : foundMachine.toString());
                Object name = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(foundMachine, "getLocalizedName"),
                        ReflectUtil.invoke(foundMachine, "getName"));
                if (name != null) out.addProperty("machine_name", name.toString());
            }

            // 2. Formed / Structure / Status
            Object formed = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "isStructureFormed"),
                    ReflectUtil.invoke(be, "isFormed"));
            if (formed instanceof Boolean b) out.addProperty("structure_formed", b);

            Object status = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getCraftingStatus"),
                    ReflectUtil.invoke(be, "getStatus"));
            if (status != null) {
                JsonObject st = new JsonObject();
                st.addProperty("status", status.toString());
                Object msg = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(status, "getUnlocMessage"),
                        ReflectUtil.invoke(status, "getStatusMessage"),
                        ReflectUtil.invoke(be, "getMessage"));
                if (msg != null) {
                    Object s = ReflectUtil.invoke(msg, "getString");
                    st.addProperty("message", s != null ? s.toString() : msg.toString());
                }
                Object isCrafting = ReflectUtil.invoke(status, "isCrafting");
                if (isCrafting instanceof Boolean b) st.addProperty("is_crafting", b);
                out.add("crafting_status", st);
            }

            // 3. Active Recipe & Progress (MMR / MMCE / CustomMachinery Processor)
            Object processor = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getProcessor"),
                    ReflectUtil.invoke(be, "getActiveRecipe"),
                    ReflectUtil.getField(be, "activeRecipe"));
            if (processor != null) {
                JsonObject rec = new JsonObject();
                rec.addProperty("class", processor.getClass().getSimpleName());
                Object tick = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(processor, "getTick"),
                        ReflectUtil.invoke(processor, "getRecipeProgressTime"),
                        ReflectUtil.invoke(processor, "getProgress"));
                Object total = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(processor, "getTotalTick"),
                        ReflectUtil.invoke(processor, "getRecipeTotalTime"),
                        ReflectUtil.invoke(processor, "getMaxProgress"));
                if (tick instanceof Number n) rec.addProperty("progress_ticks", n.doubleValue());
                if (total instanceof Number n && n.doubleValue() > 0) {
                    rec.addProperty("total_ticks", n.doubleValue());
                    if (tick instanceof Number t) {
                        rec.addProperty("percent", Math.round(t.doubleValue() * 10000.0 / n.doubleValue()) / 100.0);
                    }
                }
                Object recipeId = ReflectUtil.invoke(processor, "getCurrentRecipe");
                if (recipeId != null) rec.addProperty("recipe", recipeId.toString());
                out.add("active_recipe", rec);
            }

            // 4. Component Manager / Attached Hatches & Buses
            Object compMgr = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getComponentManager"),
                    ReflectUtil.invoke(be, "getFoundComponents"));
            if (compMgr != null) {
                Object comps = compMgr instanceof Collection<?> ? compMgr
                        : IntegrationHelper.firstNonNull(
                                ReflectUtil.invoke(compMgr, "getFoundComponentsList"),
                                ReflectUtil.invoke(compMgr, "getComponents"));
                if (comps instanceof Collection<?> col) {
                    JsonArray arr = new JsonArray();
                    int count = 0;
                    for (Object c : col) {
                        if (c == null || count >= 32) break;
                        JsonObject cj = new JsonObject();
                        cj.addProperty("class", c.getClass().getSimpleName());
                        Object ioType = IntegrationHelper.firstNonNull(
                                ReflectUtil.invoke(c, "getIOType"),
                                ReflectUtil.invoke(c, "getMode"));
                        if (ioType != null) cj.addProperty("io_type", ioType.toString());
                        Object compType = ReflectUtil.invoke(c, "getComponentType");
                        if (compType != null) cj.addProperty("component_type", compType.toString());
                        arr.add(cj);
                        count++;
                    }
                    out.addProperty("component_count", col.size());
                    out.add("components", arr);
                }
            }

            return out;
        });
    }
}
