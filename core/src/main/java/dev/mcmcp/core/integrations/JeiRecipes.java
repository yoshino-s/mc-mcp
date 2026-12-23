package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.recipe.RecipeCatalog;
import dev.mcmcp.core.recipe.RecipeContents;
import dev.mcmcp.core.recipe.RecipeQuery;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** Read JEI's visible recipes, including categories with no Minecraft RecipeManager entries. */
public final class JeiRecipes {
    private final Object recipes, ingredients;
    private final Object[] roles;
    private final Map<Object, Object> helpers = new HashMap<>();
    private final Map<Class<?>, Map<String, Method>> methods = new HashMap<>();

    public static JsonObject query(GameBridge bridge, RecipeQuery query) throws Exception {
        if (!bridge.isClient() || !bridge.isModLoaded("jei")) {
            throw new IllegalStateException("Recipe source 'jei' requires a Minecraft client with JEI installed.");
        }
        RecipeCatalog catalog = bridge.runOnMainThread(() -> {
            Object runtime = ReflectUtil.invokeStatic("mezz.jei.common.Internal", "getJeiRuntime");
            if (runtime instanceof Optional<?> opt) runtime = opt.orElse(null);
            if (runtime == null) throw new IllegalStateException("JEI runtime unavailable. Join a world and wait for JEI to load.");
            Class<?> role = ReflectUtil.findClass("mezz.jei.api.recipe.RecipeIngredientRole");
            var reader = new JeiRecipes(runtime, ReflectUtil.getStaticField(role, "INPUT"),
                    ReflectUtil.getStaticField(role, "OUTPUT"), ReflectUtil.getStaticField(role, "CATALYST"));
            return reader.scan(bridge, query);
        });
        return catalog.finish(bridge::runOnMainThread);
    }

    JeiRecipes(Object runtime, Object... roles) {
        this.roles = roles;
        this.recipes = ReflectUtil.invoke(runtime, "getRecipeManager");
        this.ingredients = ReflectUtil.invoke(runtime, "getIngredientManager");
        if (ingredients == null || !ReflectUtil.hasMethod(recipes, "getRecipeIngredients")
                || roles[0] == null || roles[1] == null) {
            throw new IllegalStateException("This JEI version does not expose the required recipe and ingredient APIs.");
        }
    }

    RecipeCatalog scan(GameBridge bridge, RecipeQuery query) {
        RecipeCatalog catalog = new RecipeCatalog(query, "jei", id -> "");
        try (Stream<?> categories = lookup(ReflectUtil.invoke(recipes, "createRecipeCategoryLookup"))) {
            categories.forEachOrdered(category -> {
                Object type = ReflectUtil.invoke(category, "getRecipeType");
                Object uid = ReflectUtil.invoke(type, "getUid");
                if (uid == null || !query.acceptsType(uid.toString())) return;
                String categoryId = uid.toString();
                Map<String, Integer> occurrences = new HashMap<>();
                try (Stream<?> entries = lookup(ReflectUtil.invoke(recipes, "createRecipeLookup", type))) {
                    entries.forEachOrdered(recipe -> {
                        Object registryName = call(category, "getRegistryName", recipe);
                        // One underlying recipe can appear in several categories. IDs must
                        // round-trip even when the original search was limited to one category.
                        String base = registryName == null ? categoryId + "/jei" : registryName + "@" + categoryId;
                        int n = occurrences.merge(base, 1, Integer::sum);
                        String id = registryName == null || n > 1 ? base + "/" + n : base;
                        catalog.add(id, categoryId, "jei", () -> read(category, recipe, null), out -> {
                            if (registryName != null) out.addProperty("registry_name", registryName.toString());
                            Object title = ReflectUtil.invoke(category, "getTitle");
                            if (title != null) out.addProperty("category_title", bridge.extractTextFromComponent(title));
                            return read(category, recipe, out);
                        });
                    });
                }
            });
        }
        return catalog;
    }

    private static Stream<?> lookup(Object lookup) {
        Object rows = ReflectUtil.invoke(lookup, "get");
        if (rows instanceof Stream<?> stream) return stream.sequential();
        throw new IllegalStateException("JEI recipe lookup unavailable. Wait for JEI to finish loading.");
    }

    private RecipeContents read(Object category, Object recipe, JsonObject details) {
        RecipeContents.Builder refs = new RecipeContents.Builder();
        Object supplier = call(recipes, "getRecipeIngredients", category, recipe);
        JsonArray rows = details == null ? null : new JsonArray();
        int count = 0;
        for (Object role : roles) {
            if (role == null || !(call(supplier, "getIngredients", role) instanceof Iterable<?> list)) continue;
            for (Object typed : list) {
                Object value = call(typed, "getIngredient");
                if (value == null) continue;
                Object helper = helpers.computeIfAbsent(call(typed, "getType"),
                        type -> ReflectUtil.invoke(ingredients, "getIngredientHelper", value));
                Object location = call(helper, "getResourceLocation", value);
                if (location == null) continue;
                String id = location.toString();
                if (role == roles[1]) refs.output(id);
                else refs.input(id);
                Object display = call(helper, "getDisplayName", value);
                if (display != null) refs.displayName(role == roles[1], display.toString());
                if (rows != null && ++count <= 256) {
                    JsonObject row = new JsonObject();
                    row.addProperty("role", role.toString().toLowerCase(Locale.ROOT));
                    row.addProperty("id", id);
                    if (display != null) row.addProperty("display_name", display.toString());
                    if (call(helper, "getAmount", value) instanceof Number amount) row.addProperty("amount", amount);
                    rows.add(row);
                }
            }
        }
        if (details != null) {
            details.add("jei_ingredients", rows);
            if (count > rows.size()) details.addProperty("jei_ingredients_total", count);
            if (supplier == null) details.addProperty("ingredients_unavailable", true);
        }
        return refs.build();
    }

    // Each hot-path JEI method below uses one signature. Avoid scanning every method
    // on the implementation class for each of the thousands of ingredient variants.
    private Object call(Object target, String name, Object... args) {
        if (target == null) return null;
        try {
            Class<?> cls = target.getClass();
            Method method = methods.computeIfAbsent(cls, k -> new HashMap<>()).computeIfAbsent(name, k -> {
                Method m = ReflectUtil.findCompatibleMethod(cls, k, args);
                if (m != null) m.trySetAccessible();
                return m;
            });
            return method == null ? null : method.invoke(target, args);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // A broken third-party ingredient or missing optional field affects only this row.
            return null;
        }
    }
}
