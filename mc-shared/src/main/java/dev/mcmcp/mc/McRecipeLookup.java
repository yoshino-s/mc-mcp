package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcmcp.core.recipe.RecipeCatalog;
import dev.mcmcp.core.recipe.RecipeContents;
import dev.mcmcp.core.recipe.RecipeQuery;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** One read on the owning game thread. Always enumerate the live manager, including after /reload. */
final class McRecipeLookup {
    private final McVersionShim shim;
    private final Level level;
    private final Function<Recipe<?>, JsonElement> encode;
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, List<String>> tags = new HashMap<>();

    McRecipeLookup(McVersionShim shim, Level level) {
        this.shim = shim;
        this.level = level;
        this.encode = shim.recipeEncoder(level);
    }

    RecipeCatalog scan(RecipeQuery query, Map<Recipe<?>, RecipeContents> cache) {
        RecipeCatalog catalog = new RecipeCatalog(query, "manager", this::displayName);
        shim.forEachRecipe(level, (id, recipe) -> {
            if (!query.acceptsId(id)) return;
            String type = safe(() -> shim.getRecipeTypeId(recipe), "unknown");
            if (!query.acceptsType(type)) return;
            String serializer = query.typesOnly() ? "" : safe(() -> shim.getRecipeSerializerId(recipe), "unknown");
            catalog.add(id, type, serializer, () -> cache.computeIfAbsent(recipe, key -> read(key, null)),
                    out -> read(recipe, out));
        });
        return catalog;
    }

    private RecipeContents read(Recipe<?> recipe, JsonObject detail) {
        RecipeContents.Builder refs = new RecipeContents.Builder((id, fluid) ->
                tags.computeIfAbsent((fluid ? "fluid/" : "item/") + id,
                        key -> safe(() -> shim.recipeTagMembers(id, fluid), List.of())));
        JsonElement data = safe(() -> encode.apply(recipe), null);
        refs.read(data);
        JsonArray slots = detail == null ? null : new JsonArray();
        JsonArray results = detail == null ? null : new JsonArray();
        try {
            shim.readRecipeItems(level, recipe, alternatives -> {
                JsonArray items = detail == null ? null : new JsonArray();
                for (ItemStack stack : alternatives) {
                    if (stack == null || stack.isEmpty()) continue;
                    String id = shim.getItemId(stack.getItem());
                    refs.input(id);
                    if (items != null && items.size() < 32) items.add(stackInfo(stack, id));
                }
                if (slots != null) {
                    JsonObject slot = new JsonObject();
                    slot.add("items", items);
                    if (alternatives.length > items.size()) slot.addProperty("total", alternatives.length);
                    slots.add(slot);
                }
            }, stack -> {
                if (stack == null || stack.isEmpty()) return;
                String id = shim.getItemId(stack.getItem());
                refs.output(id);
                if (results != null) results.add(stackInfo(stack, id));
            });
        } catch (RuntimeException | LinkageError ex) {
            // Some mod recipes only implement their codec, or require a real crafting context.
            if (detail != null) detail.addProperty("items_unavailable", true);
        }
        if (detail != null) {
            if (data != null) detail.add("data", data);
            else detail.addProperty("data_unavailable", true);
            detail.add("input_slots", slots);
            detail.add("result_items", results);
            detail.addProperty("special", safe(recipe::isSpecial, false));
        }
        return refs.build();
    }

    private JsonObject stackInfo(ItemStack stack, String id) {
        JsonObject item = new JsonObject();
        item.addProperty("id", id);
        item.addProperty("count", stack.getCount());
        item.addProperty("display_name", safe(() -> stack.getHoverName().getString(), id));
        return item;
    }

    private String displayName(String id) {
        return names.computeIfAbsent(id, key -> safe(() -> shim.findItem(key)
                .map(item -> new ItemStack(item).getHoverName().getString().toLowerCase(Locale.ROOT))
                .orElse(""), ""));
    }

    private static <T> T safe(Supplier<T> read, T fallback) {
        try {
            return read.get();
        } catch (RuntimeException | LinkageError ex) {
            return fallback;
        }
    }
}
