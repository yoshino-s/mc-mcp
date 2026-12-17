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
 * Conditional integration for Extended Crafting (com.blakebr0.extendedcrafting, MC 1.20.x & 1.21.x).
 * Inspects:
 * - Basic (3x3), Advanced (5x5), Elite (7x7), Ultimate (9x9) Crafting Tables & Auto Tables
 *   (grid items, FE energy, progress, auto-insert/extract, saved recipe slots)
 * - Combination Crafting Core & surrounding Pedestals (FE energy, progress, pedestal items)
 * - Quantum Compressor (singularity material count/required, catalyst, FE energy, input limit, ejecting)
 * - Ender Crafter / Auto Ender Crafter / Flux Crafter / Auto Flux Crafter (alternator count, progress, energy)
 */
public final class ExtendedCraftingIntegration implements ModIntegration {

    @Override
    public String id() {
        return "extendedcrafting";
    }

    @Override
    public String displayName() {
        return "Extended Crafting";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("extendedcrafting");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("extendedcrafting");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "extcraft_get_block_info",
                "[Extended Crafting] Inspect an Extended Crafting block (3x3/5x5/7x7/9x9 Crafting Table, Auto Table + saved recipes, Combination Crafting Core + surrounding Pedestals, Quantum Compressor singularity progress, Ender/Flux Crafter + alternators, Pedestal). Omit coords to inspect open UI or crosshair block.",
                "extendedcrafting",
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
        return List.of("extcraft_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("extendedcrafting")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_extended_crafting", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_extended_crafting", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Energy storage (Auto Tables, Crafting Core, Quantum Compressor, Flux Crafter)
            Object energyObj = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getEnergy"),
                    ReflectUtil.getField(be, "energy"));
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energyObj, "FE");
            if (energyJson != null) out.add("energy", energyJson);

            // 2. Progress & rates
            Object progress = ReflectUtil.invoke(be, "getProgress");
            Object progressReq = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getProgressRequired"),
                    ReflectUtil.invoke(be, "getEnergyRequired"));
            if (progress instanceof Number p) {
                out.addProperty("progress", p.longValue());
                if (progressReq instanceof Number req && req.longValue() > 0) {
                    out.addProperty("progress_required", req.longValue());
                    out.addProperty("progress_percent", Math.round(p.doubleValue() * 10000.0 / req.doubleValue()) / 100.0);
                }
            }
            Object energyRate = ReflectUtil.invoke(be, "getEnergyRate");
            if (energyRate instanceof Number n) out.addProperty("energy_rate", n.intValue());
            Object running = ReflectUtil.invoke(be, "isRunning");
            if (running instanceof Boolean b) out.addProperty("running", b);

            // 3. Auto Table / Auto Ender / Auto Flux settings & RecipeStorage
            Object autoInsert = ReflectUtil.invoke(be, "isAutoInsert");
            if (autoInsert instanceof Boolean b) out.addProperty("auto_insert", b);
            Object autoExtract = ReflectUtil.invoke(be, "isAutoExtract");
            if (autoExtract instanceof Boolean b) out.addProperty("auto_extract", b);

            Object recipeStorage = ReflectUtil.invoke(be, "getRecipeStorage");
            if (recipeStorage != null) {
                JsonObject rs = new JsonObject();
                Object selected = ReflectUtil.invoke(recipeStorage, "getSelected");
                if (selected instanceof Number n) rs.addProperty("selected_slot", n.intValue());
                Object count = ReflectUtil.invoke(recipeStorage, "getRecipeCount");
                if (count instanceof Number n) rs.addProperty("saved_recipe_count", n.intValue());
                Object recipes = ReflectUtil.invoke(recipeStorage, "getRecipes");
                if (recipes instanceof Object[] arr) {
                    JsonArray savedArr = new JsonArray();
                    for (int i = 0; i < arr.length; i++) {
                        Object rec = arr[i];
                        if (rec == null) continue;
                        JsonObject rj = new JsonObject();
                        rj.addProperty("slot", i);
                        Object slots = ReflectUtil.invoke(rec, "getSlots");
                        int sCount = ReflectUtil.asInt(slots, 0);
                        int nonEmpty = 0;
                        Object outputStack = null;
                        for (int s = 0; s < sCount; s++) {
                            Object st = ReflectUtil.invoke(rec, "getStackInSlot", new Class<?>[]{int.class}, s);
                            if (st != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) {
                                if (s == sCount - 1) outputStack = st;
                                else nonEmpty++;
                            }
                        }
                        rj.addProperty("ingredient_slots_filled", nonEmpty);
                        if (outputStack != null) rj.add("output", bridge.serializeItemStackObject(outputStack));
                        savedArr.add(rj);
                    }
                    if (!savedArr.isEmpty()) rs.add("saved_recipes", savedArr);
                }
                out.add("recipe_storage", rs);
            }

            // 4. Quantum Compressor specific fields
            Object matStack = ReflectUtil.invoke(be, "getMaterialStack");
            Object matCount = ReflectUtil.invoke(be, "getMaterialCount");
            Object matReq = ReflectUtil.invoke(be, "getMaterialsRequired");
            if (matStack != null || matCount != null || matReq != null) {
                JsonObject comp = new JsonObject();
                if (matStack != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(matStack, "isEmpty"), true)) {
                    comp.add("material", bridge.serializeItemStackObject(matStack));
                }
                if (matCount instanceof Number c) comp.addProperty("material_count", c.intValue());
                if (matReq instanceof Number r) {
                    comp.addProperty("materials_required", r.intValue());
                    if (matCount instanceof Number c && r.intValue() > 0) {
                        comp.addProperty("fill_percent", Math.round(c.doubleValue() * 10000.0 / r.doubleValue()) / 100.0);
                    }
                }
                Object limiting = ReflectUtil.invoke(be, "isLimitingInput");
                if (limiting instanceof Boolean b) comp.addProperty("limiting_input", b);
                Object ejecting = ReflectUtil.invoke(be, "isEjecting");
                if (ejecting instanceof Boolean b) comp.addProperty("ejecting", b);
                out.add("compressor", comp);
            }

            // 5. Combination Crafting Core pedestals
            Object pedestalsMap = ReflectUtil.invoke(be, "getPedestalsWithItems");
            if (pedestalsMap instanceof Map<?, ?> map) {
                JsonArray pArr = new JsonArray();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    JsonObject pj = new JsonObject();
                    Object pos = e.getKey();
                    if (pos != null) {
                        pj.addProperty("x", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getX"), 0));
                        pj.addProperty("y", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getY"), 0));
                        pj.addProperty("z", ReflectUtil.asInt(ReflectUtil.invoke(pos, "getZ"), 0));
                    }
                    Object st = e.getValue();
                    if (st != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) {
                        pj.add("item", bridge.serializeItemStackObject(st));
                    }
                    pArr.add(pj);
                }
                out.addProperty("pedestal_count", map.size());
                out.add("pedestals", pArr);
            }

            // 6. Ender / Flux Crafter alternators
            Object altPositions = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getAlternatorPositions"),
                    ReflectUtil.invoke(be, "getEnderAlternatorPositions"),
                    ReflectUtil.invoke(be, "getFluxAlternatorPositions"));
            if (altPositions instanceof Collection<?> col) {
                out.addProperty("alternator_count", col.size());
            }

            // 7. Active recipe output if present
            Object activeRecipe = ReflectUtil.invoke(be, "getActiveRecipe");
            if (activeRecipe != null) {
                JsonObject ar = new JsonObject();
                ar.addProperty("class", activeRecipe.getClass().getSimpleName());
                Object result = ReflectUtil.invoke(activeRecipe, "getResultItem", new Class<?>[]{
                        ReflectUtil.findClass("net.minecraft.core.RegistryAccess")
                }, (Object) null);
                if (result == null) result = ReflectUtil.invoke(activeRecipe, "getOutput");
                if (result != null && !ReflectUtil.asBoolean(ReflectUtil.invoke(result, "isEmpty"), true)) {
                    ar.add("output", bridge.serializeItemStackObject(result));
                }
                out.add("active_recipe", ar);
            }

            // 8. Inventory slots (tables up to 81+ slots, compressor, core, pedestal)
            Object inv = ReflectUtil.invoke(be, "getInventory");
            if (inv != null) {
                int slots = ReflectUtil.asInt(ReflectUtil.invoke(inv, "getSlots"), 0);
                out.addProperty("inventory_slots", slots);
                JsonArray items = new JsonArray();
                for (int i = 0; i < Math.min(slots, 100); i++) {
                    Object st = ReflectUtil.invoke(inv, "getStackInSlot", new Class<?>[]{int.class}, i);
                    if (st == null || ReflectUtil.asBoolean(ReflectUtil.invoke(st, "isEmpty"), true)) continue;
                    JsonObject itemObj = bridge.serializeItemStackObject(st);
                    itemObj.addProperty("slot", i);
                    items.add(itemObj);
                }
                out.addProperty("occupied_slots", items.size());
                out.add("items", items);
            }

            return out;
        });
    }
}
