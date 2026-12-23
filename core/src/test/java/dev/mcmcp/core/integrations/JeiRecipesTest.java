package dev.mcmcp.core.integrations;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.recipe.RecipeQuery;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class JeiRecipesTest {
    private enum Role { INPUT, OUTPUT, CATALYST }

    private record Ingredient(String id, String name, long amount) {
        public Ingredient getIngredient() { return this; }
        public Class<?> getType() { return getClass(); }
    }

    private record Entry(String id) {
        public List<Ingredient> getIngredients(Role role) {
            return List.of(switch (role) {
                case INPUT -> new Ingredient("test:ore", "Ore", 2);
                case OUTPUT -> new Ingredient("test:steam", "蒸汽", 1000);
                case CATALYST -> new Ingredient("test:mold", "Mold", 1);
            });
        }
    }

    private record Category(String uid) {
        public Category getRecipeType() { return this; }
        public String getUid() { return uid; }
        public String getRegistryName(Entry entry) { return entry.id(); }
    }

    private record Lookup(List<?> entries) {
        public Stream<?> get() { return entries.stream(); }
    }

    // Exercise the reflective boundary with the same public method shapes as JEI 19.
    private static final class Runtime {
        final List<String> visited = new ArrayList<>();
        int reads;
        public Runtime getRecipeManager() { return this; }
        public Runtime getIngredientManager() { return this; }
        public Lookup createRecipeCategoryLookup() {
            return new Lookup(List.of(new Category("test:first"), new Category("test:second")));
        }
        public Lookup createRecipeLookup(Category type) {
            visited.add(type.uid());
            return new Lookup(List.of(new Entry("pack:example"), new Entry("pack:example"), new Entry(null)));
        }
        public Entry getRecipeIngredients(Category category, Entry recipe) { reads++; return recipe; }
        public Runtime getIngredientHelper(Ingredient value) { return this; }
        public String getResourceLocation(Ingredient value) { return value.id(); }
        public String getDisplayName(Ingredient value) { return value.name(); }
        public long getAmount(Ingredient value) { return value.amount(); }
    }

    private final Runtime runtime = new Runtime();
    private final JeiRecipes reader = new JeiRecipes(runtime, Role.INPUT, Role.OUTPUT, Role.CATALYST);

    @Test
    void categoryCountsSkipIngredientsAndUnrelatedCategories() throws Exception {
        var args = new JsonObject();
        args.addProperty("query", "second");
        JsonObject result = reader.scan(null, RecipeQuery.types(args)).finish(Callable::call);
        assertEquals(List.of("test:second"), runtime.visited);
        assertEquals(3, result.get("total_recipes").getAsInt());
        assertEquals(0, runtime.reads);
    }

    @Test
    void filteredResultsWithDuplicateAndMissingNamesRoundTripAndPreserveRoles() throws Exception {
        var args = JsonParser.parseString("""
                {"type":"test:second","input":"test:mold","output":"蒸汽"}
                """).getAsJsonObject();
        var rows = reader.scan(null, RecipeQuery.search(args)).finish(Callable::call).getAsJsonArray("recipes");
        assertEquals(3, rows.size());
        var ids = new ArrayList<String>();
        for (var row : rows) {
            String id = row.getAsJsonObject().get("id").getAsString();
            ids.add(id);
            var get = new JsonObject();
            get.addProperty("recipe_id", id);
            JsonObject detail = reader.scan(null, RecipeQuery.get(get)).finish(Callable::call);
            assertEquals("test:second", detail.get("type").getAsString());
            var ingredients = detail.getAsJsonArray("jei_ingredients");
            assertEquals("catalyst", ingredients.get(2).getAsJsonObject().get("role").getAsString());
            assertEquals(1000, ingredients.get(1).getAsJsonObject().get("amount").getAsLong());
        }
        assertEquals(3, ids.stream().distinct().count());
        args.addProperty("input", "test:steam");
        assertEquals(0, reader.scan(null, RecipeQuery.search(args)).finish(Callable::call).get("returned").getAsInt());
    }
}
