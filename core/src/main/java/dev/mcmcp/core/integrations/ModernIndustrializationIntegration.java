package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.List;

/**
 * Conditional integration for Modern Industrialization (ATM10 flagship Greg-like mod, MC 1.20.x & 1.21.x).
 * Inspects MI singleblock & multiblock machines: EU tier/energy, recipe progress & efficiency/overclock,
 * active state, multiblock shape validity, redstone control, and fluid/item slot summaries.
 */
public final class ModernIndustrializationIntegration implements ModIntegration {

    @Override
    public String id() {
        return "modern_industrialization";
    }

    @Override
    public String displayName() {
        return "Modern Industrialization";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("modern_industrialization");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("modern_industrialization")
                && (ReflectUtil.hasClass("aztech.modern_industrialization.machines.MachineBlockEntity")
                || ReflectUtil.hasClass("aztech.modern_industrialization.ModernIndustrialization"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mi_get_machine_info",
                "[Modern Industrialization] Inspect an MI singleblock or multiblock machine: EU energy, voltage tier, recipe progress & overclock efficiency, active state, multiblock shape validity, and fluid/item buffers. Omit coords to inspect open UI or crosshair block.",
                "modern_industrialization",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getMachineInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("mi_get_machine_info");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("modern_industrialization")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_modern_industrialization", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_modern_industrialization", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Machine registration / tier / facing
            Object active = ReflectUtil.invoke(be, "isActive");
            if (active instanceof Boolean b) out.addProperty("active", b);

            Object shapeValid = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "isShapeValid"),
                    ReflectUtil.getField(be, "shapeValid"));
            if (shapeValid != null) {
                Object val = shapeValid instanceof Boolean ? shapeValid : ReflectUtil.getField(shapeValid, "shapeValid");
                if (val instanceof Boolean b) out.addProperty("multiblock_formed", b);
            }

            Object tier = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "tier"),
                    ReflectUtil.invoke(be, "getTier"));
            if (tier != null) out.addProperty("tier", tier.toString());

            // 2. EU Energy component
            Object energy = IntegrationHelper.firstNonNull(
                    ReflectUtil.getField(be, "energy"),
                    ReflectUtil.invoke(be, "getEnergyComponent"));
            if (energy != null) {
                JsonObject e = new JsonObject();
                long stored = ReflectUtil.asLong(IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(energy, "getEu"),
                        ReflectUtil.invoke(energy, "getStoredEu")), 0);
                long cap = ReflectUtil.asLong(IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(energy, "getCapacity"),
                        ReflectUtil.invoke(energy, "getMaxEu")), 0);
                e.addProperty("stored_eu", stored);
                e.addProperty("capacity_eu", cap);
                e.addProperty("unit", "EU");
                if (cap > 0) e.addProperty("percent", Math.round(stored * 10000.0 / cap) / 100.0);
                out.add("energy", e);
            }

            // 3. CrafterComponent (recipe progress, EU/t, efficiency)
            Object crafter = ReflectUtil.getField(be, "crafter");
            if (crafter != null) {
                JsonObject c = new JsonObject();
                Object prog = ReflectUtil.invoke(crafter, "getProgress");
                if (prog instanceof Number n) c.addProperty("progress_percent", Math.round(n.doubleValue() * 10000.0) / 100.0);
                Object hasActive = ReflectUtil.invoke(crafter, "hasActiveRecipe");
                if (hasActive instanceof Boolean b) c.addProperty("has_active_recipe", b);
                Object usedEu = ReflectUtil.invoke(crafter, "getCurrentRecipeEu");
                if (usedEu instanceof Number n) c.addProperty("current_eu_per_tick", n.longValue());
                Object baseEu = ReflectUtil.invoke(crafter, "getBaseRecipeEu");
                if (baseEu instanceof Number n) c.addProperty("base_eu_per_tick", n.longValue());
                Object effTicks = ReflectUtil.invoke(crafter, "getEfficiencyTicks");
                Object maxEff = ReflectUtil.invoke(crafter, "getMaxEfficiencyTicks");
                if (effTicks instanceof Number n) c.addProperty("efficiency_ticks", n.intValue());
                if (maxEff instanceof Number n) c.addProperty("max_efficiency_ticks", n.intValue());
                out.add("crafter", c);
            }

            // 4. Redstone control
            Object redstone = ReflectUtil.getField(be, "redstoneControl");
            if (redstone != null) {
                Object req = ReflectUtil.invoke(redstone, "requiresLowSignal");
                if (req instanceof Boolean b) out.addProperty("redstone_requires_low", b);
            }

            // 5. Inventory fluids & items summary
            Object inv = ReflectUtil.invoke(be, "getInventory");
            if (inv != null) {
                Object fluidStacks = ReflectUtil.invoke(inv, "getFluidStacks");
                if (fluidStacks instanceof List<?> fl && !fl.isEmpty()) {
                    JsonArray fluids = new JsonArray();
                    int idx = 0;
                    for (Object slot : fl) {
                        long amt = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getAmount"), 0);
                        long cap = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getCapacity"), 0);
                        JsonObject fj = new JsonObject();
                        fj.addProperty("slot", idx++);
                        fj.addProperty("amount_mb", amt);
                        fj.addProperty("capacity_mb", cap);
                        if (amt > 0) {
                            Object res = ReflectUtil.invoke(slot, "getResource");
                            if (res != null) fj.addProperty("fluid", res.toString());
                        } else {
                            fj.addProperty("empty", true);
                        }
                        fluids.add(fj);
                    }
                    out.add("fluids", fluids);
                }
            }

            return out;
        });
    }
}
