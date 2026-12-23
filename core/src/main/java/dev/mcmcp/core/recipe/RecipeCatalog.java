package dev.mcmcp.core.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;

/** Common filtering and page format for the game and viewer recipe catalogs. */
public final class RecipeCatalog {
    private record Entry(String id, String type, String serializer,
                         Supplier<RecipeContents> contents, Function<JsonObject, RecipeContents> details) {}

    private final RecipeQuery query;
    private final String source;
    private final Function<String, String> displayName;
    private final Map<String, Integer> counts = new TreeMap<>();
    private final ArrayDeque<Entry> pending = new ArrayDeque<>();
    private final List<Entry> matches = new ArrayList<>();

    public RecipeCatalog(RecipeQuery query, String source, Function<String, String> displayName) {
        this.query = query;
        this.source = source;
        this.displayName = displayName;
    }

    public void add(String id, String type, String serializer, Supplier<RecipeContents> contents,
                    Function<JsonObject, RecipeContents> details) {
        if (!query.acceptsId(id) || !query.acceptsType(type)) return;
        if (query.typesOnly()) {
            counts.merge(type, 1, Integer::sum);
        } else {
            Entry entry = new Entry(id, type, serializer, contents, details);
            if (query.query().isEmpty() && query.input().isEmpty() && query.output().isEmpty()) matches.add(entry);
            else pending.add(entry);
        }
    }

    @FunctionalInterface
    public interface Dispatcher {
        JsonObject run(Callable<JsonObject> batch) throws Exception;
    }

    // Let the game process ticks between batches of expensive mod codecs. All native
    // recipe and ingredient access still runs on the original game thread.
    public JsonObject finish(Dispatcher dispatcher) throws Exception {
        JsonObject result;
        do {
            result = dispatcher.run(this::nextBatch);
        } while (result == null);
        return result;
    }

    private JsonObject nextBatch() {
        long start = System.nanoTime();
        while (!pending.isEmpty()) {
            Entry e = pending.remove();
            if (query.matches(e.id(), e.type(), e.serializer(), e.contents(), displayName)) matches.add(e);
            if (pending.size() % 32 == 0 && System.nanoTime() - start >= 20_000_000L) return null;
        }
        JsonObject out = new JsonObject();
        out.addProperty("source", source);
        if (query.typesOnly()) {
            JsonArray types = new JsonArray();
            counts.forEach((type, count) -> {
                JsonObject row = new JsonObject();
                row.addProperty("type", type);
                row.addProperty("count", count);
                types.add(row);
            });
            out.add("types", types);
            out.addProperty("total_types", types.size());
            out.addProperty("total_recipes", counts.values().stream().mapToInt(Integer::intValue).sum());
        } else if (!query.id().isEmpty()) {
            if (matches.isEmpty()) throw new IllegalArgumentException("Unknown recipe ID: " + query.id());
            describe(matches.get(0), out, true);
        } else {
            matches.sort(Comparator.comparing(Entry::id));
            JsonArray rows = new JsonArray();
            for (int i = query.offset(); i < matches.size() && rows.size() < query.limit(); i++) {
                JsonObject row = new JsonObject();
                describe(matches.get(i), row, query.details());
                rows.add(row);
            }
            out.addProperty("total_matched", matches.size());
            out.addProperty("offset", query.offset());
            out.addProperty("returned", rows.size());
            out.addProperty("has_more", query.offset() + rows.size() < matches.size());
            out.add("recipes", rows);
        }
        return out;
    }

    private void describe(Entry entry, JsonObject out, boolean details) {
        out.addProperty("id", entry.id());
        out.addProperty("type", entry.type());
        out.addProperty("serializer", entry.serializer());
        out.addProperty("mod_id", entry.id().split(":", 2)[0]);
        RecipeContents io = details ? entry.details().apply(out) : entry.contents().get();
        refs(out, "inputs", io.inputs(), details);
        refs(out, "outputs", io.outputs(), details);
    }

    private static void refs(JsonObject out, String key, List<String> ids, boolean details) {
        JsonArray values = new JsonArray();
        int limit = details ? 256 : 16;
        for (int i = 0; i < Math.min(limit, ids.size()); i++) values.add(ids.get(i));
        out.add(key, values);
        if (ids.size() > limit) out.addProperty(key + "_total", ids.size());
    }
}
