package dev.mcmcp.core.tools;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;

import java.lang.management.ManagementFactory;
import java.util.List;

/** Read-only JVM diagnostics. Game objects only leave the game thread as class names. */
final class JavaDebugTools {
    private static final List<String> TARGETS = List.of("server", "server_level", "server_player",
            "client_level", "client_player", "screen", "menu", "item", "block_entity");

    private JavaDebugTools() {}

    static void register(McpToolRegistry registry, GameBridge bridge) {
        ModClassIndex index = new ModClassIndex(bridge);
        registry.register(new McpTool("mc_java_runtime",
                "Inspect JVM version, uptime, heap, thread and class counts, and class names of available game targets.",
                "java", JsonHelper.objectSchema().build(),
                args -> McpToolResult.json(runtime(bridge))));
        registry.register(new McpTool("mc_java_search_classes",
                "Find binary class names in Minecraft and installed mod artifacts without loading each class. "
                        + "Includes classes that may be unavailable on this side.",
                "java", page()
                        .stringProp("query", "Case-insensitive substring of the class or package name")
                        .stringProp("mod_id", "Exact mod ID, e.g. minecraft or kubejs")
                        .build(),
                args -> McpToolResult.json(index.search(JsonHelper.getString(args, "query", ""),
                        JsonHelper.getString(args, "mod_id", ""), limit(args), offset(args)))));
        registry.register(new McpTool("mc_java_class_info",
                "Inspect type hierarchy and member signatures without initializing the class or reading field values. "
                        + "Provide either class_name or a live target.",
                "java", page()
                        .stringProp("class_name", "Fully qualified runtime class name, including $ for nested classes")
                        .enumProp("target", "Resolve a current game object's class", TARGETS, false)
                        .stringProp("item_id", "Registry ID for target=item")
                        .intProp("x", "For block_entity, provide x/y/z together or omit all for the targeted block")
                        .intProp("y", "Block Y coordinate")
                        .intProp("z", "Block Z coordinate")
                        .stringProp("query", "Filter members by name or signature")
                        .boolProp("inherited", "Include inherited superclass and interface members (default false)")
                        .build(),
                args -> {
                    String name = JsonHelper.getString(args, "class_name", "").trim();
                    String target = JsonHelper.getString(args, "target", "").trim();
                    if (name.isEmpty() == target.isEmpty()) {
                        return McpToolResult.error("Provide exactly one of class_name or target.");
                    }
                    if (args.has("item_id") && !target.equals("item")) return McpToolResult.error("item_id needs target=item.");
                    if (!target.equals("block_entity") && (args.has("x") || args.has("y") || args.has("z"))) {
                        return McpToolResult.error("Coordinates need target=block_entity.");
                    }
                    if (!target.isEmpty()) {
                        name = resolve(bridge, target, args);
                        if (name == null) return McpToolResult.error("Game target unavailable: " + target);
                    }
                    JsonObject info = JavaInspector.inspect(name, JsonHelper.getString(args, "query", ""),
                            JsonHelper.getBoolean(args, "inherited", false), limit(args), offset(args));
                    if (!target.isEmpty()) info.addProperty("target", target);
                    return McpToolResult.json(info);
                }));
        registry.register(new McpTool("mc_java_threads",
                "List JVM platform threads, states and optional stack frames. Can run while the game thread is busy.",
                "java", page()
                        .stringProp("query", "Thread name substring such as Server thread or Render thread")
                        .boolProp("stacks", "Include stack frames without local values (default false)")
                        .intProp("max_frames", "Frames per thread (default 20, max 64)")
                        .build(),
                args -> McpToolResult.json(JavaInspector.threads(JsonHelper.getString(args, "query", ""),
                        JsonHelper.getBoolean(args, "stacks", false), JsonHelper.getInt(args, "max_frames", 20),
                        limit(args), offset(args)))));
    }

    private static JsonHelper.SchemaBuilder page() {
        return JsonHelper.objectSchema().intProp("limit", "Results per page (default 50, max 100)")
                .intProp("offset", "Matching rows to skip (default 0)");
    }

    private static int limit(JsonObject args) { return JsonHelper.getInt(args, "limit", 50); }
    private static int offset(JsonObject args) { return JsonHelper.getInt(args, "offset", 0); }

    private static String resolve(GameBridge bridge, String target, JsonObject args) throws Exception {
        if (!TARGETS.contains(target)) throw new IllegalArgumentException("Unknown Java target: " + target);
        if (target.equals("item")) {
            String id = JsonHelper.getString(args, "item_id", "").trim();
            if (id.isEmpty()) throw new IllegalArgumentException("An item_id is required for target=item.");
            return bridge.getItemClass(id);
        }
        if (target.equals("block_entity")) {
            int[] pos;
            if (args.has("x") || args.has("y") || args.has("z")) {
                Integer x = JsonHelper.getNullableInt(args, "x");
                Integer y = JsonHelper.getNullableInt(args, "y");
                Integer z = JsonHelper.getNullableInt(args, "z");
                if (x == null || y == null || z == null) throw new IllegalArgumentException("Provide x, y and z together.");
                pos = new int[]{x, y, z};
            } else {
                pos = bridge.runOnMainThread(() -> bridge.getTargetedBlockCoords(8));
                if (pos == null) throw new IllegalArgumentException("Look at a block or provide x, y and z.");
            }
            return bridge.hasIntegratedOrDedicatedServer()
                    ? bridge.runOnServerThread(() -> bridge.getLoadedBlockEntityClass(pos[0], pos[1], pos[2], true))
                    : bridge.runOnMainThread(() -> bridge.getLoadedBlockEntityClass(pos[0], pos[1], pos[2], false));
        }
        return JsonHelper.getString(targets(bridge, target), target, null);
    }

    private static JsonObject runtime(GameBridge bridge) throws Exception {
        var vm = ManagementFactory.getRuntimeMXBean();
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        JsonObject out = new JsonObject();
        out.addProperty("java_version", Runtime.version().toString());
        out.addProperty("vm", vm.getVmName());
        out.addProperty("uptime_ms", vm.getUptime());
        out.addProperty("heap_used_bytes", heap.getUsed());
        out.addProperty("heap_committed_bytes", heap.getCommitted());
        out.addProperty("heap_max_bytes", heap.getMax());
        out.addProperty("loaded_classes", ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
        out.addProperty("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        out.add("targets", targets(bridge, ""));
        return out;
    }

    private static JsonObject targets(GameBridge bridge, String filter) throws Exception {
        JsonObject out = new JsonObject();
        if (bridge.hasIntegratedOrDedicatedServer() && (filter.isEmpty() || filter.startsWith("server"))) {
            bridge.runOnServerThread(() -> {
                add(out, "server", bridge.getServerObject());
                add(out, "server_level", bridge.getServerLevelObject());
                add(out, "server_player", bridge.getServerPlayerObject());
                return null;
            });
        }
        if (bridge.isClient() && !filter.startsWith("server")) {
            bridge.runOnMainThread(() -> {
                add(out, "client_level", bridge.getClientLevelObject());
                add(out, "client_player", bridge.getClientPlayerObject());
                add(out, "screen", bridge.getCurrentScreenObject());
                add(out, "menu", bridge.getCurrentMenuObject());
                return null;
            });
        }
        return out;
    }

    private static void add(JsonObject out, String key, Object target) {
        if (target != null) out.addProperty(key, target.getClass().getName());
    }
}
