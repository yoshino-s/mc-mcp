package dev.mcmcp.core.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class JavaInspectorTest {
    private static boolean initialized;

    private interface Marker extends Runnable {
        static void staticUtility() {}
        default void defaultAction() {}
    }

    private static class Parent {
        protected String inheritedField;
        private String privateField;
    }

    private static final class Sample extends Parent implements Marker {
        static { initialized = true; }
        private static final String TOKEN = "not-a-real-token";
        private List<String> labels;
        private Sample() {}
        public static class Inner {}
        @Override public void run() { throw new AssertionError("must not run"); }
        private int calculate(int n) { return n; }
        public void calculate(String... labels) {}
    }

    private static final String SAMPLE = Sample.class.getName();

    private static JsonArray members(String query, boolean inherited) {
        return JavaInspector.inspect(SAMPLE, query, inherited, 100, 0).getAsJsonArray("members");
    }

    @Test
    void readsTypeAndPrivateDeclarationsWithoutInitializationOrFieldValues() {
        JsonObject shape = JavaInspector.inspect(SAMPLE, null, false, 100, 0);
        assertEquals(SAMPLE, shape.get("class_name").getAsString());
        assertEquals("class", shape.get("kind").getAsString());
        assertEquals(Parent.class.getName(), shape.getAsJsonArray("superclasses").get(0).getAsString());
        assertEquals("java.lang.Runnable", shape.getAsJsonArray("interfaces").get(1).getAsString());
        assertTrue(shape.has("class_loader"));
        assertTrue(shape.has("module"));
        assertFalse(shape.toString().contains("not-a-real-token"));
        assertEquals("constructor", members("<init>", false).get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals("nested_class", members("$Inner", false).get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals("field", members("List<java.lang.String>", false).get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals(0, members("inheritedField", false).size());
        assertFalse(initialized);
    }

    @Test
    void exposesInheritedMembersWithDeclaringClasses() {
        JsonObject inherited = members("inheritedField", true).get(0).getAsJsonObject();
        assertEquals(Parent.class.getName(), inherited.get("declaring_class").getAsString());
        assertEquals("java.lang.String", inherited.get("type").getAsString());
        assertTrue(members("defaultAction", true).get(0).getAsJsonObject().get("default").getAsBoolean());
        assertEquals(0, members("privateField", true).size());
        assertEquals(0, members("staticUtility", true).size());
        assertEquals(1, members("<init>", true).size());
    }

    @Test
    void filtersOverloadsAndReturnsStablePages() {
        JsonObject first = JavaInspector.inspect(SAMPLE, " CALCULATE ", false, 1, -1);
        JsonObject last = JavaInspector.inspect(SAMPLE, "calculate", false, 1, 1);
        assertEquals(2, first.get("total_matched").getAsInt());
        assertTrue(first.get("has_more").getAsBoolean());
        assertFalse(last.get("has_more").getAsBoolean());
        JsonArray both = members("calculate", false);
        assertEquals(both.get(0), first.getAsJsonArray("members").get(0));
        assertEquals(both.get(1), last.getAsJsonArray("members").get(0));
        assertNotEquals(both.get(0), both.get(1));
        JsonObject varargs = members("calculate(java.lang.String...)", false).get(0).getAsJsonObject();
        assertTrue(varargs.get("varargs").getAsBoolean());
        assertEquals("public", varargs.get("modifiers").getAsString());
        assertEquals("void", varargs.get("return_type").getAsString());
        assertEquals("java.lang.String[]", varargs.getAsJsonArray("parameter_types").get(0).getAsString());
        assertEquals(0, JavaInspector.inspect(SAMPLE, null, false, 1, Integer.MAX_VALUE).get("returned").getAsInt());
        assertEquals(100, JavaInspector.inspect("java.lang.String", null, true, 500, 0).get("returned").getAsInt());
    }

    @Test
    void validatesNamesAndSupportsJdkAndNestedTypes() {
        for (String invalid : List.of("", "   ", "a..b", "[I", "../dir", "file:abc", "test.NonExistent")) {
            assertThrows(IllegalArgumentException.class, () -> JavaInspector.inspect(invalid, null, false, 1, 0));
        }
        JsonObject shape = JavaInspector.inspect("java.util.Map$Entry", "getKey", false, 10, 0);
        assertEquals("bootstrap", shape.get("class_loader").getAsString());
        assertEquals("java.base", shape.get("module").getAsString());
        assertEquals("interface", shape.get("kind").getAsString());
        assertEquals(1, shape.get("returned").getAsInt());
    }

    @Test
    void onlyCollectsStackFramesOnRequestAndRespectsBounds() throws Exception {
        Thread current = Thread.currentThread();
        String original = current.getName();
        current.setName("JavaInspector Test Server Thread");
        try {
            JsonObject summary = JavaInspector.threads("TEST Server Thread", false, 64, 100, 0);
            JsonObject row = summary.getAsJsonArray("threads").get(0).getAsJsonObject();
            assertEquals(current.getId(), row.get("id").getAsLong());
            assertEquals("RUNNABLE", row.get("state").getAsString());
            assertFalse(row.has("frames"));
            assertFalse(row.has("lock"));
            JsonObject trace = JavaInspector.threads(current.getName(), true, 1, 1, 0)
                    .getAsJsonArray("threads").get(0).getAsJsonObject();
            assertEquals(1, trace.getAsJsonArray("frames").size());
            assertTrue(trace.get("truncated").getAsBoolean());
            assertTrue(trace.getAsJsonArray("frames").get(0).getAsJsonObject().has("class_name"));
            assertEquals(0, JavaInspector.threads(current.getName(), true, 1, 1, Integer.MAX_VALUE)
                    .get("returned").getAsInt());
            Callable<JsonObject> deep = () -> JavaInspector.threads(current.getName(), true, 500, 1, 0);
            for (int i = 0; i < 80; i++) {
                Callable<JsonObject> prev = deep;
                deep = prev::call;
            }
            assertEquals(64, deep.call().getAsJsonArray("threads").get(0).getAsJsonObject().getAsJsonArray("frames").size());
        } finally {
            current.setName(original);
        }
    }
}
