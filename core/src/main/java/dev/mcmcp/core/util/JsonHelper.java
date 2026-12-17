package dev.mcmcp.core.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;

/**
 * Helper utilities for building JSON Schema objects and safely reading JsonObject arguments.
 */
public final class JsonHelper {
    private JsonHelper() {}

    public static SchemaBuilder objectSchema() {
        return new SchemaBuilder();
    }

    public static String getString(JsonObject obj, String key, String defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultVal;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return defaultVal;
        }
    }

    public static int getInt(JsonObject obj, String key, int defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultVal;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return defaultVal;
        }
    }

    public static Integer getNullableInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return null;
        }
    }

    public static long getLong(JsonObject obj, String key, long defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultVal;
        try {
            return obj.get(key).getAsLong();
        } catch (Exception e) {
            return defaultVal;
        }
    }

    public static double getDouble(JsonObject obj, String key, double defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultVal;
        try {
            return obj.get(key).getAsDouble();
        } catch (Exception e) {
            return defaultVal;
        }
    }

    public static Double getNullableDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean getBoolean(JsonObject obj, String key, boolean defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultVal;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return defaultVal;
        }
    }

    public static JsonObject requireNonNullObj(JsonElement elem) {
        return (elem != null && elem.isJsonObject()) ? elem.getAsJsonObject() : new JsonObject();
    }

    public static final class SchemaBuilder {
        private final JsonObject properties = new JsonObject();
        private final JsonArray required = new JsonArray();

        public SchemaBuilder stringProp(String name, String description) {
            return addProp(name, "string", description, false, null);
        }

        public SchemaBuilder stringPropRequired(String name, String description) {
            return addProp(name, "string", description, true, null);
        }

        public SchemaBuilder enumProp(String name, String description, List<String> values, boolean req) {
            return addProp(name, "string", description, req, values);
        }

        public SchemaBuilder intProp(String name, String description) {
            return addProp(name, "integer", description, false, null);
        }

        public SchemaBuilder intPropRequired(String name, String description) {
            return addProp(name, "integer", description, true, null);
        }

        public SchemaBuilder numberProp(String name, String description) {
            return addProp(name, "number", description, false, null);
        }

        public SchemaBuilder boolProp(String name, String description) {
            return addProp(name, "boolean", description, false, null);
        }

        public SchemaBuilder objectProp(String name, String description) {
            return addProp(name, "object", description, false, null);
        }

        public SchemaBuilder anyProp(String name, String description) {
            JsonObject prop = new JsonObject();
            if (description != null) prop.addProperty("description", description);
            properties.add(name, prop);
            return this;
        }

        private SchemaBuilder addProp(String name, String type, String description, boolean req, List<String> enumVals) {
            JsonObject prop = new JsonObject();
            prop.addProperty("type", type);
            if (description != null) prop.addProperty("description", description);
            if (enumVals != null && !enumVals.isEmpty()) {
                JsonArray arr = new JsonArray();
                for (String v : enumVals) arr.add(v);
                prop.add("enum", arr);
            }
            properties.add(name, prop);
            if (req) required.add(name);
            return this;
        }

        public JsonObject build() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            schema.add("properties", properties);
            if (!required.isEmpty()) {
                schema.add("required", required);
            }
            return schema;
        }
    }
}
