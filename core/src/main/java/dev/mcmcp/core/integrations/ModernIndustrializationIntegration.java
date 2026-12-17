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

import java.util.Collection;
import java.util.List;

/**
 * Conditional integration for Modern Industrialization (MC 1.20.x & 1.21.x, Fabric & NeoForge).
 * Pure reflection — zero hard dependency.
 *
 * Covers:
 * - Singleblock & multiblock machines (EU tier/energy, crafter progress/EU/t/overclock efficiency,
 *   upgrades, orientation & auto-extract, redstone control, shape validity & active shape, steam boiler temp).
 * - Nuclear Reactor & Fusion Reactor multiblocks (efficiency history, EU production, grid status).
 * - Barrels, Tanks, and MI Pipes (network types, connections, camouflage).
 * - Area scan of nearby MI machines.
 */
public final class ModernIndustrializationIntegration implements ModIntegration {

    @Override public String id() { return "modern_industrialization"; }
    @Override public String displayName() { return "Modern Industrialization"; }
    @Override public List<String> requiredModIds() { return List.of("modern_industrialization"); }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("modern_industrialization")
                || ReflectUtil.hasClass("aztech.modern_industrialization.machines.MachineBlockEntity");
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "mi_get_machine_info",
                "[Modern Industrialization] Deep-inspect an MI singleblock, multiblock (EBF, Distillation Tower, Nuclear/Fusion Reactor, Steam Boiler, Large Tank), Barrel/Tank, or Pipe: EU energy & voltage tier, crafter recipe progress/EU/t/overclock efficiency, installed upgrades, orientation & auto-extract, multiblock shape validity, redstone control, nuclear stats, and item/fluid buffers. Omit coords to inspect open UI or crosshair block.",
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

        registry.register(new McpTool(
                "mi_scan_machines",
                "[Modern Industrialization] Scan nearby Modern Industrialization machines and multiblocks around the player or (x, y, z) and report their active state, EU fill %, multiblock shape validity, and recipe progress.",
                "modern_industrialization",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional center X (defaults to player)")
                        .intProp("y", "Optional center Y")
                        .intProp("z", "Optional center Z")
                        .intProp("radius", "Scan radius in blocks (default 16, max 32)")
                        .intProp("max_results", "Maximum machines to return (default 50, max 200)")
                        .build(),
                args -> McpToolResult.json(scanMachines(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z"),
                        JsonHelper.getInt(args, "radius", 16),
                        JsonHelper.getInt(args, "max_results", 50)))
        ));

        return List.of("mi_get_machine_info", "mi_scan_machines");
    }

    private JsonObject getMachineInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            return inspectBlockEntity(be);
        });
    }

    private JsonObject inspectBlockEntity(Object be) {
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

        // PipeBlockEntity
        if (cls.contains("PipeBlockEntity")) {
            inspectPipe(be, out);
            return out;
        }

        // Barrel / Tank storage blocks
        if (cls.contains("BarrelBlockEntity") || cls.contains("TankBlockEntity") || cls.contains("AbstractStorageBlockEntity")) {
            inspectStorageBlock(be, out);
            return out;
        }

        // 1. Machine registration / tier / active / shape
        Object displayName = ReflectUtil.invoke(be, "getDisplayName");
        if (displayName != null) {
            Object s = ReflectUtil.invoke(displayName, "getString");
            out.addProperty("display_name", s != null ? s.toString() : displayName.toString());
        }

        Object active = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isActive"),
                ReflectUtil.getField(ReflectUtil.getField(be, "isActive"), "isActive"));
        if (active instanceof Boolean b) out.addProperty("active", b);

        Object shapeValid = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "isShapeValid"),
                ReflectUtil.getField(be, "shapeValid"));
        if (shapeValid != null) {
            Object val = shapeValid instanceof Boolean ? shapeValid : ReflectUtil.getField(shapeValid, "shapeValid");
            if (val instanceof Boolean b) out.addProperty("multiblock_formed", b);
        }
        Object activeShapeId = ReflectUtil.invoke(be, "getActiveShapeId");
        if (activeShapeId != null) out.addProperty("active_shape_id", activeShapeId.toString());

        Object tier = IntegrationHelper.firstNonNull(
                ReflectUtil.getField(be, "tier"),
                ReflectUtil.invoke(be, "getTier"));
        if (tier != null) out.addProperty("tier", tier.toString());

        // Orientation & auto-extract
        Object orientation = IntegrationHelper.firstNonNull(
                ReflectUtil.invoke(be, "getOrientation"),
                ReflectUtil.getField(be, "orientation"));
        if (orientation != null) {
            JsonObject orient = new JsonObject();
            Object facing = ReflectUtil.getField(orientation, "facingDirection");
            Object outDir = ReflectUtil.getField(orientation, "outputDirection");
            Object extractItems = ReflectUtil.getField(orientation, "extractItems");
            Object extractFluids = ReflectUtil.getField(orientation, "extractFluids");
            if (facing != null) orient.addProperty("facing", facing.toString());
            if (outDir != null) orient.addProperty("output_direction", outDir.toString());
            if (extractItems instanceof Boolean b) orient.addProperty("auto_extract_items", b);
            if (extractFluids instanceof Boolean b) orient.addProperty("auto_extract_fluids", b);
            if (orient.size() > 0) out.add("orientation", orient);
        }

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

        // 3. CrafterComponent (recipe progress, EU/t, efficiency, overclock)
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
            Object maxEu = ReflectUtil.invoke(crafter, "getMaxRecipeEu");
            if (maxEu instanceof Number n) c.addProperty("max_recipe_eu_per_tick", n.longValue());
            out.add("crafter", c);
        }

        // 4. Upgrades & Overdrive
        Object upgrades = ReflectUtil.getField(be, "upgrades");
        if (upgrades != null) {
            JsonObject u = new JsonObject();
            Object extraEu = ReflectUtil.invoke(upgrades, "getAddMaxEUt");
            if (extraEu instanceof Number n) u.addProperty("added_max_eu_t", n.longValue());
            Object drop = ReflectUtil.invoke(upgrades, "getDrop");
            JsonObject dropJson = IntegrationHelper.serializeItemStackSimple(drop);
            if (dropJson != null) u.add("upgrade_stack", dropJson);
            if (u.size() > 0) out.add("upgrades", u);
        }
        Object overdrive = ReflectUtil.getField(be, "overdrive");
        if (overdrive != null) {
            Object ov = ReflectUtil.invoke(overdrive, "shouldOverdrive");
            if (ov instanceof Boolean b) out.addProperty("overdrive", b);
        }

        // 5. Steam Boiler component
        Object boiler = ReflectUtil.getField(be, "steamBoiler");
        if (boiler != null) {
            JsonObject bObj = new JsonObject();
            Object temp = ReflectUtil.invoke(boiler, "getTemperature");
            Object maxTemp = ReflectUtil.invoke(boiler, "getMaxTemperature");
            Object euProd = ReflectUtil.invoke(boiler, "getCurrentEuProduction");
            Object maxEuProd = ReflectUtil.getField(boiler, "maxEuProduction");
            if (temp instanceof Number n) bObj.addProperty("temperature", Math.round(n.doubleValue() * 100.0) / 100.0);
            if (maxTemp instanceof Number n) bObj.addProperty("max_temperature", n.doubleValue());
            if (euProd instanceof Number n) bObj.addProperty("current_eu_production", n.longValue());
            if (maxEuProd instanceof Number n) bObj.addProperty("max_eu_production", n.longValue());
            if (bObj.size() > 0) out.add("steam_boiler", bObj);
        }

        // 6. Nuclear Reactor component
        Object effHistory = ReflectUtil.getField(be, "efficiencyHistory");
        if (effHistory != null) {
            JsonObject nuc = new JsonObject();
            Class<?> typeCls = ReflectUtil.findClass(
                    "aztech.modern_industrialization.machines.components.NuclearEfficiencyHistoryComponent$Type");
            if (typeCls != null && typeCls.isEnum()) {
                for (Object t : typeCls.getEnumConstants()) {
                    Object avg = ReflectUtil.invoke(effHistory, "getAverage", new Class<?>[]{typeCls}, t);
                    if (avg instanceof Number n) {
                        nuc.addProperty(t.toString().toLowerCase() + "_avg", Math.round(n.doubleValue() * 100.0) / 100.0);
                    }
                }
            }
            Object grid = ReflectUtil.getField(be, "nuclearGrid");
            if (grid != null) {
                Object sx = ReflectUtil.invoke(grid, "getSizeX");
                Object sy = ReflectUtil.invoke(grid, "getSizeY");
                if (sx instanceof Number nx && sy instanceof Number ny) {
                    nuc.addProperty("grid_size", nx.intValue() + "x" + ny.intValue());
                }
            }
            if (nuc.size() > 0) out.add("nuclear", nuc);
        }

        // 7. Redstone control
        Object redstone = ReflectUtil.getField(be, "redstoneControl");
        if (redstone != null) {
            Object req = ReflectUtil.invoke(redstone, "requiresLowSignal");
            if (req instanceof Boolean b) out.addProperty("redstone_requires_low", b);
            Object high = ReflectUtil.invoke(be, "hasRedstoneHighSignal");
            if (high instanceof Boolean b) out.addProperty("redstone_high_signal", b);
        }

        // 8. Inventory fluids & items summary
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
                    Object locked = ReflectUtil.invoke(slot, "isPlayerLocked");
                    if (Boolean.TRUE.equals(locked)) fj.addProperty("locked", true);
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

            Object itemStacks = ReflectUtil.invoke(inv, "getItemStacks");
            if (itemStacks instanceof List<?> il && !il.isEmpty()) {
                JsonArray items = new JsonArray();
                int idx = 0;
                for (Object slot : il) {
                    long amt = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getAmount"), 0);
                    long cap = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getCapacity"), 0);
                    boolean locked = ReflectUtil.asBoolean(ReflectUtil.invoke(slot, "isPlayerLocked"), false);
                    if (amt > 0 || locked) {
                        JsonObject ij = new JsonObject();
                        ij.addProperty("slot", idx);
                        ij.addProperty("amount", amt);
                        ij.addProperty("capacity", cap);
                        if (locked) ij.addProperty("locked", true);
                        Object res = ReflectUtil.invoke(slot, "getResource");
                        if (res != null) ij.addProperty("item", res.toString());
                        items.add(ij);
                    }
                    idx++;
                }
                if (items.size() > 0) out.add("items", items);
            }
        }

        return out;
    }

    private void inspectPipe(Object be, JsonObject out) {
        out.addProperty("category", "pipe");
        Object hasCamo = ReflectUtil.invoke(be, "hasCamouflage");
        if (hasCamo instanceof Boolean b) out.addProperty("has_camouflage", b);
        Object nodes = ReflectUtil.invoke(be, "getNodes");
        if (nodes instanceof Collection<?> col) {
            JsonArray arr = new JsonArray();
            for (Object node : col) {
                if (node == null) continue;
                JsonObject nj = new JsonObject();
                Object type = ReflectUtil.invoke(node, "getType");
                if (type != null) nj.addProperty("type", type.toString());
                nj.addProperty("node_class", node.getClass().getSimpleName());
                arr.add(nj);
            }
            out.add("pipe_nodes", arr);
        }
    }

    private void inspectStorageBlock(Object be, JsonObject out) {
        out.addProperty("category", "storage");
        Object resource = ReflectUtil.invoke(be, "getResource");
        Object amount = ReflectUtil.invoke(be, "getAmount");
        Object cap = ReflectUtil.invoke(be, "getCapacity");
        Object locked = ReflectUtil.invoke(be, "isLocked");
        if (resource != null) out.addProperty("resource", resource.toString());
        if (amount instanceof Number n) out.addProperty("amount", n.longValue());
        if (cap instanceof Number n) out.addProperty("capacity", n.longValue());
        if (locked instanceof Boolean b) out.addProperty("locked", b);
    }

    private JsonObject scanMachines(GameBridge bridge, Integer cx, Integer cy, Integer cz, int radius, int maxResults) throws Exception {
        int r = Math.max(1, Math.min(radius, 32));
        int limit = Math.max(1, Math.min(maxResults, 200));
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object level = bridge.getServerLevelObject();
            if (level == null) level = bridge.getClientLevelObject();
            if (level == null) throw new IllegalStateException("No level loaded.");

            int[] center;
            if (cx != null && cy != null && cz != null) {
                center = new int[]{cx, cy, cz};
            } else {
                center = bridge.getPlayerBlockCoords();
                if (center == null) throw new IllegalStateException("No player position available.");
            }

            JsonArray found = new JsonArray();
            int yMin = Math.max(-64, center[1] - Math.min(r, 12));
            int yMax = Math.min(320, center[1] + Math.min(r, 12));
            outer:
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int y = yMin; y <= yMax; y++) {
                        Object be = IntegrationHelper.getBlockEntityAt(level, center[0] + dx, y, center[2] + dz);
                        if (be == null) continue;
                        String cn = be.getClass().getName();
                        if (!cn.contains("modern_industrialization") || cn.contains("PipeBlockEntity")) continue;
                        JsonObject entry = new JsonObject();
                        entry.addProperty("x", center[0] + dx);
                        entry.addProperty("y", y);
                        entry.addProperty("z", center[2] + dz);
                        entry.addProperty("type", be.getClass().getSimpleName());
                        Object disp = ReflectUtil.invoke(be, "getDisplayName");
                        if (disp != null) {
                            Object s = ReflectUtil.invoke(disp, "getString");
                            if (s != null) entry.addProperty("name", s.toString());
                        }
                        Object active = IntegrationHelper.firstNonNull(
                                ReflectUtil.invoke(be, "isActive"),
                                ReflectUtil.getField(ReflectUtil.getField(be, "isActive"), "isActive"));
                        if (active instanceof Boolean b) entry.addProperty("active", b);
                        Object shape = ReflectUtil.invoke(be, "isShapeValid");
                        if (shape instanceof Boolean b) entry.addProperty("multiblock_formed", b);
                        Object energy = IntegrationHelper.firstNonNull(
                                ReflectUtil.getField(be, "energy"),
                                ReflectUtil.invoke(be, "getEnergyComponent"));
                        if (energy != null) {
                            long eu = ReflectUtil.asLong(ReflectUtil.invoke(energy, "getEu"), 0);
                            long cap = ReflectUtil.asLong(ReflectUtil.invoke(energy, "getCapacity"), 0);
                            if (cap > 0) entry.addProperty("energy_pct", Math.round(eu * 10000.0 / cap) / 100.0);
                        }
                        Object crafter = ReflectUtil.getField(be, "crafter");
                        if (crafter != null) {
                            Object p = ReflectUtil.invoke(crafter, "getProgress");
                            if (p instanceof Number n) entry.addProperty("progress_pct", Math.round(n.doubleValue() * 10000.0) / 100.0);
                        }
                        found.add(entry);
                        if (found.size() >= limit) break outer;
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("center_x", center[0]);
            out.addProperty("center_y", center[1]);
            out.addProperty("center_z", center[2]);
            out.addProperty("radius", r);
            out.addProperty("count", found.size());
            out.add("machines", found);
            return out;
        });
    }
}
