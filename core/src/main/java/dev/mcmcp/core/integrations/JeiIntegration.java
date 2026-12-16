package dev.mcmcp.core.integrations;

import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.List;
import java.util.Optional;

/**
 * Conditional JEI (Just Enough Items) integration.
 * Automatically enabled only when 'jei' is loaded.
 */
public class JeiIntegration implements ModIntegration {
    private static final String JEI_INTERNAL = "mezz.jei.common.Internal";

    @Override
    public String id() {
        return "jei";
    }

    @Override
    public String displayName() {
        return "Just Enough Items (JEI)";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("jei");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("jei") && ReflectUtil.hasClass(JEI_INTERNAL);
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "jei_get_state",
                "[JEI] Inspect current JEI overlay state (filter search text, overlay visibility, hovered ingredient) and optionally set the JEI search filter.",
                "jei",
                JsonHelper.objectSchema()
                        .stringProp("set_filter_text", "Optional: set JEI search box text to this value")
                        .build(),
                args -> McpToolResult.json(bridge.runOnMainThread(() ->
                        inspectOrSetJei(bridge, JsonHelper.getString(args, "set_filter_text", null), config.allowActions)))
        ));
        return List.of("jei_get_state");
    }

    private JsonObject inspectOrSetJei(GameBridge bridge, String setFilterText, boolean allowActions) {
        JsonObject out = new JsonObject();
        Object runtimeOpt = ReflectUtil.invokeStatic(JEI_INTERNAL, "getJeiRuntime");
        Object runtime = runtimeOpt instanceof Optional<?> opt ? opt.orElse(null) : runtimeOpt;
        if (runtime == null) {
            out.addProperty("runtime_available", false);
            return out;
        }
        out.addProperty("runtime_available", true);

        Object filter = ReflectUtil.invoke(runtime, "getIngredientFilter");
        if (filter != null) {
            if (setFilterText != null && allowActions) {
                ReflectUtil.invoke(filter, "setFilterText", setFilterText);
            }
            Object txt = ReflectUtil.invoke(filter, "getFilterText");
            out.addProperty("filter_text", txt != null ? txt.toString() : "");
        }

        Object overlay = ReflectUtil.invoke(runtime, "getIngredientListOverlay");
        if (overlay != null) {
            out.addProperty("overlay_displayed", ReflectUtil.asBoolean(ReflectUtil.invoke(overlay, "isListDisplayed"), false));
            Object hovered = ReflectUtil.invoke(overlay, "getIngredientUnderMouse");
            if (hovered != null) {
                out.addProperty("hovered_ingredient", hovered.toString());
            }
        }
        return out;
    }
}
