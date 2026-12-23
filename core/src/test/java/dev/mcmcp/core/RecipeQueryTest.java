package dev.mcmcp.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.recipe.RecipeCatalog;
import dev.mcmcp.core.recipe.RecipeContents;
import dev.mcmcp.core.recipe.RecipeQuery;
import dev.mcmcp.core.tools.CoreToolRegistrar;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class RecipeQueryTest {
    private static JsonObject json(String data) {
        return JsonParser.parseString(data).getAsJsonObject();
    }

    private static RecipeContents read(String data) {
        var builder = new RecipeContents.Builder();
        builder.read(json(data));
        return builder.build();
    }

    @Test
    void coreToolsDispatchWithoutOptionalModsAndRejectMissingIds() {
        List<RecipeQuery> calls = new ArrayList<>();
        var bridge = new McpBridgeCoreTest.StubGameBridge(Set.of("minecraft")) {
            @Override public JsonObject queryRecipes(RecipeQuery query) {
                calls.add(query);
                return new JsonObject();
            }
        };
        var registry = new McpToolRegistry();
        CoreToolRegistrar.registerAll(registry, bridge, new McpBridgeConfig());

        var get = registry.get("mc_get_recipe");
        assertEquals("recipe_id", get.inputSchema().getAsJsonArray("required").get(0).getAsString());
        assertTrue(get.call(new JsonObject()).isError());
        assertTrue(get.call(json("{\"recipe_id\":\"   \"}")).isError());
        assertTrue(get.call(json("{\"recipe_id\":\"x:y\",\"source\":\"invalid\"}")).isError());
        assertTrue(get.call(json("{\"recipe_id\":\"x:y\",\"source\":\"jei\"}")).isError());
        assertTrue(calls.isEmpty());
        assertFalse(get.call(json("{\"recipe_id\":\" Minecraft:Stick \"}")).isError());
        RecipeQuery lookup = calls.get(0);
        assertTrue(lookup.details());
        assertTrue(lookup.acceptsId("minecraft:stick"));
        assertFalse(lookup.acceptsId("minecraft:sticky_piston"));

        assertFalse(registry.get("mc_list_recipe_types").call(json("""
                {"mod_id":"KubeJS","query":"Macer"}
                """)).isError());
        RecipeQuery types = calls.get(1);
        assertTrue(types.typesOnly());
        assertTrue(types.acceptsId("kubejs:ore"));
        assertFalse(types.acceptsId("kubejs_extra:ore"));
        assertTrue(types.acceptsType("gtceu:macerator"));
        assertFalse(types.acceptsType("gtceu:assembler"));

        assertFalse(registry.get("mc_search_recipes").call(json("""
                {"mod_id":"KubeJS","type":"gtceu:Assembler","limit":200,"offset":-10,"include_details":true}
                """)).isError());
        RecipeQuery search = calls.get(2);
        assertFalse(search.typesOnly());
        assertTrue(search.details());
        assertTrue(search.acceptsId("kubejs:part"));
        assertFalse(search.acceptsId("gtceu:part"));
        assertTrue(search.acceptsType("gtceu:assembler"));
        assertFalse(search.acceptsType("gtceu:assembler_large"));
        assertEquals(100, search.limit());
        assertEquals(0, search.offset());
        assertEquals(1, RecipeQuery.search(json("{\"limit\":0}")).limit());
        assertEquals(20, RecipeQuery.search(new JsonObject()).limit());
    }

    @Test
    void browsingAndMetadataMatchesSkipIngredientDecoding() {
        for (String keyword : List.of("", "Oak", "crafting", "SHAPED")) {
            JsonObject args = new JsonObject();
            args.addProperty("query", keyword);
            assertTrue(RecipeQuery.search(args).matches(
                    "minecraft:oak_door", "minecraft:crafting", "minecraft:shaped",
                    () -> fail("Unexpected recipe decode"), id -> fail("Unexpected item lookup")));
        }
    }

    @Test
    void filtersCombineAndRespectDirectionExactIdsAndLocalizedNames() {
        RecipeContents io = read("""
                {"ingredient":{"item":"minecraft:raw_iron"},"result":{"id":"minecraft:iron_ingot","count":1}}
                """);
        assertTrue(matches(io, """
                {"input":" raw_IRON ","output":"minecraft:iron_ingot","query":"铁锭"}
                """));
        assertTrue(matches(io, "{\"output\":\"铁锭\"}"));
        assertTrue(matches(io, "{\"query\":\"minecraft:iron\"}"));
        assertFalse(matches(io, "{\"input\":\"minecraft:raw_iron\",\"output\":\"minecraft:iron\"}"));
        assertFalse(matches(io, "{\"query\":\"smelting\",\"input\":\"minecraft:iron_ingot\"}"));
        assertFalse(matches(io, "{\"input\":\"raw\",\"output\":\"ingot\",\"query\":\"copper\"}"));
    }

    private static boolean matches(RecipeContents io, String args) {
        return RecipeQuery.search(json(args)).matches(
                "pack:ore", "minecraft:smelting", "minecraft:smelting", () -> io,
                id -> id.equals("minecraft:iron_ingot") ? "铁锭" : "");
    }

    @Test
    void nestedMachineOutputsKeepTheirDirectionIncludingFluids() {
        RecipeContents io = read("""
                {"recipe":{"type":"gtceu:mixer",
                  "inputs":{"item":[{"content":{"ingredient":{"tag":"c:dusts/tin"},"count":1}}],
                            "fluid":[{"content":{"ingredient":{"fluid":"minecraft:water"}}}]},
                  "outputs":{"item":[{"content":{"ingredient":{"item":"gtceu:tin_dust"}}}],
                             "fluid":[{"content":{"ingredient":{"fluid":"gtceu:steam"},"amount":1000}}]}}}
                """);
        assertEquals(List.of("#c:dusts/tin", "minecraft:water"), io.inputs());
        assertEquals(List.of("gtceu:tin_dust", "gtceu:steam"), io.outputs());
        assertTrue(matches(io, "{\"input\":\"#c:dusts/tin\",\"output\":\"gtceu:steam\"}"));
        assertFalse(matches(io, "{\"input\":\"#c:dusts\"}"));
    }

    @Test
    void sortsBeforePagingAndDecodesOnlyRequestedRows() throws Exception {
        var query = RecipeQuery.search(json("{\"limit\":1,\"offset\":1}"));
        var rows = new RecipeCatalog(query, "manager", id -> "");
        List<String> decoded = new ArrayList<>();
        for (String id : List.of("pack:z", "pack:a", "pack:b")) {
            rows.add(id, "pack:machine", "pack:serializer", () -> {
                decoded.add(id);
                return new RecipeContents.Builder().build();
            }, detail -> fail("Unexpected details"));
        }
        JsonObject page = rows.finish(Callable::call);
        assertEquals(3, page.get("total_matched").getAsInt());
        assertTrue(page.get("has_more").getAsBoolean());
        assertEquals("pack:b", page.getAsJsonArray("recipes").get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(List.of("pack:b"), decoded);
        var missing = new RecipeCatalog(RecipeQuery.get(json("{\"recipe_id\":\"x:y\"}")), "manager", id -> "");
        assertThrows(IllegalArgumentException.class, () -> missing.finish(Callable::call));
    }

    @Test
    void expandsMachineTagsInTheirOwnRegistryAndKeepsTagSearchable() {
        var refs = new RecipeContents.Builder((tag, fluid) -> List.of(fluid ? "minecraft:water" : "test:dust"));
        refs.read(json("""
                {"inputs":{"fluid":[{"content":{"ingredient":{"tag":"c:water"}}}],
                           "item":[{"content":{"ingredient":{"tag":"c:dusts"}}}]}}
                """));
        assertEquals(List.of("#c:water", "minecraft:water", "#c:dusts", "test:dust"), refs.build().inputs());
    }

    @Test
    void variantNamesMatchOnlyTheirOwnSide() {
        var refs = new RecipeContents.Builder();
        refs.input("minecraft:potion");
        refs.output("minecraft:potion");
        refs.displayName(false, "Water Bottle");
        refs.displayName(true, "Awkward Potion");
        assertTrue(matches(refs.build(), "{\"input\":\"water bottle\",\"output\":\"awkward potion\"}"));
        assertFalse(matches(refs.build(), "{\"input\":\"awkward potion\"}"));
    }

    @Test
    void vanillaIngredientsAcceptLegacyObjectsStringsAndAlternativesWithoutMetadata() {
        RecipeContents shaped = read("""
                {"type":"minecraft:crafting_shaped","pattern":["AA"," B"],
                 "key":{"A":[{"item":"minecraft:oak_planks"},"#minecraft:planks"],"B":"minecraft:stick"},
                 "result":{"id":"minecraft:wooden_hoe","components":{"custom":"example:metadata"}}}
                """);
        assertEquals(List.of("minecraft:oak_planks", "#minecraft:planks", "minecraft:stick"), shaped.inputs());
        assertEquals(List.of("minecraft:wooden_hoe"), shaped.outputs());

        RecipeContents shapeless = read("""
                {"ingredients":["minecraft:clay_ball", "minecraft:clay_ball", {"tag":"c:dyes/blue"}],
                 "result":{"item":"example:blue_clay","nbt":{"key":"example:metadata"}}}
                """);
        assertEquals(List.of("minecraft:clay_ball", "#c:dyes/blue"), shapeless.inputs());
        assertEquals(List.of("example:blue_clay"), shapeless.outputs());

        RecipeContents smithing = read("""
                {"template":"example:template","base":"example:base","addition":"example:addition",
                 "result":"example:upgraded"}
                """);
        assertEquals(List.of("example:template", "example:base", "example:addition"), smithing.inputs());
        assertEquals(List.of("example:upgraded"), smithing.outputs());
    }
}
