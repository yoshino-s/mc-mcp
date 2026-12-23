package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.lang.ref.Reference;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Opt-in, single evaluation using KubeJS's own bindings, context and class filter. */
public final class KubeJsIntegration implements ModIntegration {
    private static final String SCRIPT_TYPE = "dev.latvian.mods.kubejs.script.ScriptType";
    private static final String RHINO = "dev.latvian.mods.rhino.";

    @Override public String id() { return "kubejs"; }
    @Override public String displayName() { return "KubeJS"; }
    @Override public List<String> requiredModIds() { return List.of("kubejs"); }
    @Override public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("kubejs") && ReflectUtil.hasClass(SCRIPT_TYPE);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool("kubejs_eval",
                "Run one trusted KubeJS snippet in an active script context. May change the game. "
                        + "Returns the final expression. No script files or reload. A timeout cannot stop running code.",
                id(), JsonHelper.objectSchema()
                        .stringPropRequired("script", "KubeJS source (up to 32768 characters)")
                        .enumProp("side", "Execution side (default server)", List.of("server", "client"), false)
                        .build(),
                args -> run(bridge, config, args)));
        return List.of("kubejs_eval");
    }

    private McpToolResult run(GameBridge bridge, McpBridgeConfig config, JsonObject args) throws Exception {
        String disabled = config.kubeJsEvalDisabledReason();
        if (disabled != null) return McpToolResult.error(disabled);
        JsonElement source = args.get("script");
        if (source == null || !source.isJsonPrimitive() || !source.getAsJsonPrimitive().isString()
                || source.getAsString().isBlank() || source.getAsString().length() > 32768) {
            return McpToolResult.error("Expected a nonempty script string of at most 32768 characters.");
        }
        String side = args.has("side") ? JsonHelper.getString(args, "side", "") : "server";
        boolean server = side.equals("server");
        if (!server && !side.equals("client")) return McpToolResult.error("Expected side 'server' or 'client'.");
        if (server && !bridge.hasIntegratedOrDedicatedServer()) {
            return McpToolResult.error("Server scripts require a running integrated or dedicated server.");
        }
        if (!server && !bridge.isClient()) return McpToolResult.error("Client scripts require a Minecraft client.");

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.requestTimeoutMs);
        Callable<JsonObject> task = () -> {
            if (System.nanoTime() >= deadline) throw new IllegalStateException("Request expired before evaluation.");
            return evaluate(bridge, side, source.getAsString());
        };
        try {
            return McpToolResult.json(server ? bridge.runOnServerThread(task) : bridge.runOnMainThread(task));
        } catch (TimeoutException ex) {
            return McpToolResult.error("Timed out waiting for KubeJS. The script may still be running. Check game state before retrying.");
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            String message = cause.getClass().getSimpleName() + ": " + cause.getMessage();
            return McpToolResult.error("KubeJS " + side + " error: " + message.substring(0, Math.min(2048, message.length())));
        }
    }

    // Re-resolve on every call. /reload replaces the script manager and its bindings.
    private JsonObject evaluate(GameBridge bridge, String side, String script) throws Exception {
        Object type = ReflectUtil.getStaticField(SCRIPT_TYPE, side.toUpperCase(Locale.ROOT));
        Object manager;
        Object context;
        Object top;
        Object legacy = ReflectUtil.getField(type, "manager");
        if (legacy instanceof Supplier<?> supplier) {
            // KubeJS 6 stores the context directly on its sided manager.
            manager = supplier.get();
            context = ReflectUtil.getField(manager, "context");
            top = ReflectUtil.getField(manager, "topLevelScope");
        } else {
            // KubeJS 7's factory owns a thread-local KubeJSContext.
            Object console = ReflectUtil.getField(type, "console");
            Object reference = ReflectUtil.getField(console, "contextFactory");
            Object factory = reference instanceof Reference<?> ref ? ref.get() : null;
            manager = ReflectUtil.getField(factory, "manager");
            context = manager == null ? null : ReflectUtil.invokeStrict(factory, "enter");
            top = ReflectUtil.getField(context, "topLevelScope");
        }
        if (context == null || top == null || !Boolean.FALSE.equals(ReflectUtil.getField(manager, "canListenEvents"))) {
            throw new IllegalStateException("No ready KubeJS " + side + " context. Check the KubeJS version and wait for scripts to load.");
        }

        // Inherit the existing bindings while keeping snippet declarations out of the pack scope.
        Object scope = ReflectUtil.invokeStrict(context, "newObject", top);
        ReflectUtil.invokeStrict(scope, "setPrototype", top);
        ReflectUtil.invokeStrict(scope, "setParentScope", (Object) null);
        boolean server = side.equals("server");
        if (server) bind(context, scope, "server", bridge.getServerObject());
        bind(context, scope, "level", server ? bridge.getServerLevelObject() : bridge.getClientLevelObject());
        bind(context, scope, "player", server ? bridge.getServerPlayerObject() : bridge.getClientPlayerObject());
        long start = System.nanoTime();
        Object value = ReflectUtil.invokeStrict(context, "evaluateString", scope, script, "mcmcp-" + side + ".js", 1, null);
        JsonObject out = new JsonObject();
        out.addProperty("side", side);
        out.addProperty("elapsed_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        out.addProperty("result_type", value == null ? "null" : value.getClass().getName());
        // Rhino wraps e.g. Item.of(...).id at the top level. Use its JS string conversion.
        if (value != null && value.getClass().getName().equals(RHINO + "NativeJavaObject")) {
            value = ReflectUtil.invokeStrict(context, "toString", value);
        }
        Result result = new Result();
        out.add("result", result.convert(value, 0));
        if (result.truncated) out.addProperty("truncated", true);
        return out;
    }

    private static void bind(Object context, Object scope, String name, Object value) throws Exception {
        if (value != null) ReflectUtil.invokeStrict(context, "addToScope", scope, name, value);
    }

    /** Never traverse game objects or serialize Java fields. Bound cyclic or large JS containers. */
    private static final class Result {
        private int remaining = 512;
        private int chars = 32768;
        private boolean truncated;

        private String text(String s) {
            int n = Math.min(chars, s.length());
            chars -= n;
            if (n < s.length()) truncated = true;
            return s.substring(0, n);
        }

        JsonElement convert(Object value, int depth) {
            if (remaining-- <= 0 || chars <= 0 || depth > 8) {
                truncated = true;
                return JsonNull.INSTANCE;
            }
            if (value == null || value.getClass().getName().equals(RHINO + "Undefined")) return JsonNull.INSTANCE;
            if (value instanceof Boolean b) return new JsonPrimitive(b);
            if (value instanceof Number n && Double.isFinite(n.doubleValue())) return new JsonPrimitive(n);
            String name = value.getClass().getName();
            if (value instanceof CharSequence || value instanceof Number) return new JsonPrimitive(text(value.toString()));
            if (name.equals(RHINO + "NativeArray") && value instanceof List<?> list) {
                JsonArray array = new JsonArray();
                for (int i = 0; i < list.size(); i++) {
                    if (remaining <= 0 || chars <= 0) { truncated = true; break; }
                    array.add(convert(list.get(i), depth + 1));
                }
                return array;
            }
            if (name.equals(RHINO + "NativeObject") && value instanceof Map<?, ?> map) {
                JsonObject object = new JsonObject();
                for (var entry : map.entrySet()) {
                    if (remaining <= 0 || chars <= 0) { truncated = true; break; }
                    object.add(text(String.valueOf(entry.getKey())), convert(entry.getValue(), depth + 1));
                }
                return object;
            }
            return new JsonPrimitive("<" + name + ">");
        }
    }
}
