package dev.mcmcp.core.recipe;

import com.google.gson.JsonObject;
import dev.mcmcp.core.util.JsonHelper;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;

/** A single recipe lookup, a paged search, or a count grouped by type. */
public record RecipeQuery(String id, String query, String input, String output, String type,
                          String modId, int limit, int offset, boolean details, boolean typesOnly) {
    public static RecipeQuery search(JsonObject args) {
        return new RecipeQuery("", text(args, "query"), text(args, "input"), text(args, "output"),
                text(args, "type"), text(args, "mod_id"),
                Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 20), 100)),
                Math.max(0, JsonHelper.getInt(args, "offset", 0)),
                JsonHelper.getBoolean(args, "include_details", false), false);
    }

    public static RecipeQuery types(JsonObject args) {
        return new RecipeQuery("", text(args, "query"), "", "", "", text(args, "mod_id"), 0, 0, false, true);
    }

    public static RecipeQuery get(JsonObject args) {
        String id = text(args, "recipe_id");
        if (id.isEmpty()) throw new IllegalArgumentException("Parameter 'recipe_id' is required.");
        return new RecipeQuery(id, "", "", "", "", "", 1, 0, true, false);
    }

    private static String text(JsonObject args, String name) {
        return JsonHelper.getString(args, name, "").trim().toLowerCase(Locale.ROOT);
    }

    public boolean acceptsId(String recipeId) {
        return (id.isEmpty() || recipeId.equals(id)) && (modId.isEmpty() || recipeId.startsWith(modId + ":"));
    }

    public boolean acceptsType(String recipeType) {
        return typesOnly ? recipeType.contains(query) : type.isEmpty() || type.equals(recipeType);
    }

    // Avoid invoking mod codecs for type counts, browsing and metadata-only matches.
    public boolean matches(String recipeId, String recipeType, String serializer,
                           Supplier<RecipeContents> contents, Function<String, String> displayName) {
        boolean metadata = recipeId.contains(query) || recipeType.contains(query) || serializer.contains(query);
        if (metadata && input.isEmpty() && output.isEmpty()) return true;
        RecipeContents io = contents.get();
        return (input.isEmpty() || matches(io.inputs(), io.inputNames(), input, true, displayName))
                && (output.isEmpty() || matches(io.outputs(), io.outputNames(), output, true, displayName))
                && (metadata || matches(io.inputs(), io.inputNames(), query, false, displayName)
                             || matches(io.outputs(), io.outputNames(), query, false, displayName));
    }

    private static boolean matches(List<String> refs, List<String> names, String filter, boolean directional,
                                   Function<String, String> displayName) {
        if (directional && (filter.contains(":") || filter.startsWith("#"))) return refs.contains(filter);
        for (String name : names) if (name.contains(filter)) return true;
        for (String ref : refs) {
            if (ref.contains(filter) || (!ref.startsWith("#") && displayName.apply(ref).contains(filter))) return true;
        }
        return false;
    }
}
