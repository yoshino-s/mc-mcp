package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Mapped recipe APIs shared by the server and client bridges. */
public interface RecipeShim {
    void forEachRecipe(Level level, BiConsumer<String, Recipe<?>> consumer);

    Registry<RecipeType<?>> recipeTypes();

    Registry<RecipeSerializer<?>> recipeSerializers();

    /** Expand only the named tag in the requested registry. */
    List<String> recipeTagMembers(String id, boolean fluid);

    static <T> List<String> tagMembers(Optional<HolderSet.Named<T>> tag, Function<T, String> id) {
        return tag.map(set -> set.stream().map(Holder::value).map(id).toList()).orElseGet(List::of);
    }

    default String getRecipeTypeId(Recipe<?> recipe) {
        var type = recipe.getType();
        var id = recipeTypes().getKey(type);
        return id != null ? id.toString() : Objects.toString(type, "unknown");
    }

    default String getRecipeSerializerId(Recipe<?> recipe) {
        return Objects.toString(recipeSerializers().getKey(recipe.getSerializer()), "unknown");
    }

    /** One array of alternative stacks per slot, including empty slots in a shaped recipe. */
    void readRecipeItems(Level level, Recipe<?> recipe, Consumer<ItemStack[]> inputSlot, Consumer<ItemStack> output);

    /** Create once per query so all recipes share the level's serialization context. */
    Function<Recipe<?>, JsonElement> recipeEncoder(Level level);

    static Function<Recipe<?>, JsonElement> codecEncoder(Level level, Codec<Recipe<?>> codec) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        return recipe -> codec.encodeStart(ops, recipe).result().orElse(null);
    }

    /** Legacy smithing recipes expose only slot predicates. Field types survive loader remapping. */
    static Iterable<Ingredient> legacyIngredients(Recipe<?> recipe, List<Ingredient> ingredients) {
        if (!ingredients.isEmpty() || recipe.getType() != RecipeType.SMITHING) return ingredients;
        List<Ingredient> slots = new ArrayList<>();
        try {
            for (Class<?> type = recipe.getClass(); type != Object.class; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || !Ingredient.class.isAssignableFrom(field.getType())) continue;
                    if (field.trySetAccessible() && field.get(recipe) instanceof Ingredient ingredient) {
                        slots.add(ingredient);
                    }
                }
            }
        } catch (IllegalAccessException | SecurityException ignored) {
            return ingredients;
        }
        return slots;
    }

    /** Before 1.20.3 only ingredients, not whole recipes, had a standard JSON encoder. */
    static JsonObject legacyRecipe(Recipe<?> recipe, String group, Iterable<Ingredient> ingredients,
                                   Function<Ingredient, JsonElement> encode) {
        JsonObject data = new JsonObject();
        if (!group.isEmpty()) data.addProperty("group", group);
        JsonArray slots = new JsonArray();
        for (Ingredient ingredient : ingredients) slots.add(encode.apply(ingredient));
        data.add("ingredients", slots);
        if (recipe instanceof ShapedRecipe shaped) {
            data.addProperty("width", shaped.getWidth());
            data.addProperty("height", shaped.getHeight());
        }
        return data;
    }
}
