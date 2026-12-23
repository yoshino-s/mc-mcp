package dev.mcmcp.core.recipe;

import com.google.gson.JsonElement;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiFunction;

/** Searchable references only. Slot multiplicities and machine parameters stay in the recipe detail. */
public record RecipeContents(List<String> inputs, List<String> outputs,
                             List<String> inputNames, List<String> outputNames) {
    public static final class Builder {
        private final Set<String> inputs = new LinkedHashSet<>();
        private final Set<String> outputs = new LinkedHashSet<>();

        private final Set<String> inputNames = new LinkedHashSet<>();
        private final Set<String> outputNames = new LinkedHashSet<>();
        private final BiFunction<String, Boolean, List<String>> tags;

        public Builder() { this((id, fluid) -> List.of()); }

        public Builder(BiFunction<String, Boolean, List<String>> tags) {
            this.tags = tags;
        }

        public void input(String id) { inputs.add(id); }
        public void output(String id) { outputs.add(id); }

        // A potion and its brewed result can have the same item ID but different names.
        public void displayName(boolean output, String name) {
            (output ? outputNames : inputNames).add(name.toLowerCase(Locale.ROOT));
        }

        public RecipeContents build() {
            return new RecipeContents(List.copyOf(inputs), List.copyOf(outputs),
                    List.copyOf(inputNames), List.copyOf(outputNames));
        }

        // Mod codecs often nest both sides inside a wrapper, or represent outputs as
        // "ingredient" (e.g. GTCEu outputs.fluid[].content.ingredient.fluid).
        public void read(JsonElement data) {
            collect(data, null, "", false, 0);
        }

        private void collect(JsonElement node, Set<String> side, String field, boolean fluid, int depth) {
            if (node == null || node.isJsonNull() || depth > 32) return;
            if (node.isJsonArray()) {
                for (JsonElement element : node.getAsJsonArray()) collect(element, side, field, fluid, depth + 1);
            } else if (node.isJsonObject()) {
                for (var entry : node.getAsJsonObject().entrySet()) {
                    String key = entry.getKey().toLowerCase(Locale.ROOT);
                    // IDs in metadata (e.g. enchantments) are not separate ingredients.
                    if (key.equals("type") || key.equals("components") || key.equals("nbt")
                            || key.equals("conditions") || key.equals("category") || key.equals("group")) continue;
                    Set<String> target = side;
                    if (side == null) {
                        if (key.contains("output") || key.contains("result") || key.equals("products")
                                || key.equals("byproducts") || key.equals("secondary")) {
                            target = outputs;
                        } else if (key.contains("input") || key.contains("ingredient") || key.contains("catalyst")
                                || switch (key) {
                                    case "key", "template", "base", "addition", "seed", "material",
                                            "tool", "reagent", "patternitem", "fluid", "top", "middle", "bottom" -> true;
                                    default -> false;
                                }) {
                            target = inputs;
                        }
                    }
                    collect(entry.getValue(), target, key, fluid || key.contains("fluid"), depth + 1);
                }
            } else if (side != null && node.getAsJsonPrimitive().isString()) {
                String ref = node.getAsString();
                if (field.equals("tag") && !ref.startsWith("#")) ref = "#" + ref;
                if (ref.indexOf(':') > 0 && ref.indexOf(' ') < 0 && !ref.equals("minecraft:air")) {
                    if (side.add(ref) && ref.startsWith("#")) side.addAll(tags.apply(ref.substring(1), fluid));
                }
            }
        }
    }
}
