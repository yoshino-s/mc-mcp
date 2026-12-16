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
 * Conditional integration for Ender IO (MC 1.20.x & 1.21.x).
 * Inspects Ender IO machines (energy, capacitor level, side IO config, redstone mode, fluid tanks, recipe task/progress)
 * and Conduit Bundles (installed conduit types, per-side connection modes, channels/colors).
 */
public final class EnderIoIntegration implements ModIntegration {

    @Override
    public String id() {
        return "enderio";
    }

    @Override
    public String displayName() {
        return "Ender IO";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("enderio");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return (bridge.isModLoaded("enderio")
                || bridge.isModLoaded("enderio_base")
                || bridge.isModLoaded("enderio_machines")
                || bridge.isModLoaded("enderio_conduits"))
                && (ReflectUtil.hasClass("com.enderio.machines.common.blockentity.base.MachineBlockEntity")
                || ReflectUtil.hasClass("com.enderio.enderio.foundation.block.entity.MachineBlockEntity")
                || ReflectUtil.hasClass("com.enderio.conduits.common.conduit.block.ConduitBundleBlockEntity")
                || ReflectUtil.hasClass("com.enderio.enderio.content.conduits.bundle.ConduitBundleBlockEntity")
                || ReflectUtil.hasClass("com.enderio.base.EIONBTKeys"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "enderio_get_block_info",
                "[Ender IO] Inspect an Ender IO machine (FE energy, capacitor tier/data, per-side IO config, redstone control, fluid tanks, active recipe task/progress) or Conduit Bundle (conduit types & per-face connections/channels). Omit coords to inspect open UI or crosshair block.",
                "enderio",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getBlockInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("enderio_get_block_info");
    }

    private JsonObject getBlockInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("enderio")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_enderio", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_enderio", true);
            IntegrationHelper.addCommonHeader(be, out);

            // 1. Machine Energy & Capacitor
            Object energy = ReflectUtil.invoke(be, "getEnergyStorage");
            JsonObject energyJson = IntegrationHelper.serializeEnergyStorage(energy, "FE");
            if (energyJson != null) {
                Object maxUse = ReflectUtil.invoke(energy, "getMaxEnergyUse");
                if (maxUse instanceof Number n) energyJson.addProperty("max_energy_use", n.longValue());
                out.add("energy", energyJson);
            }

            Object capData = ReflectUtil.invoke(be, "getCapacitorData");
            if (capData != null) {
                JsonObject cap = new JsonObject();
                Object base = ReflectUtil.invoke(capData, "base");
                if (base instanceof Number n) cap.addProperty("base_level", n.doubleValue());
                cap.addProperty("summary", capData.toString());
                out.add("capacitor", cap);
            }
            Object isCapInstalled = ReflectUtil.invoke(be, "isCapacitorInstalled");
            if (isCapInstalled instanceof Boolean b) out.addProperty("capacitor_installed", b);

            // 2. Redstone Control
            Object redstone = ReflectUtil.invoke(be, "getRedstoneControl");
            if (redstone != null) out.addProperty("redstone_control", redstone.toString());
            Object canAct = ReflectUtil.invoke(be, "canAct");
            if (canAct instanceof Boolean b) out.addProperty("can_act", b);

            // 3. Per-Side IO Config
            Object ioConfig = ReflectUtil.invoke(be, "getIOConfig");
            if (ioConfig != null) {
                JsonObject sides = new JsonObject();
                for (Object dir : IntegrationHelper.allDirections()) {
                    Object mode = ReflectUtil.invoke(ioConfig, "getMode", new Class<?>[]{dir.getClass()}, dir);
                    if (mode != null) {
                        sides.addProperty(dir.toString().toLowerCase(), mode.toString());
                    }
                }
                if (sides.size() > 0) out.add("io_config", sides);
            }

            // 4. Fluid Tanks
            Object fluidTank = IntegrationHelper.firstNonNull(
                    ReflectUtil.invoke(be, "getFluidTank"),
                    ReflectUtil.invoke(be, "getFluidHandler"));
            JsonArray fluids = IntegrationHelper.readFluidHandler(fluidTank);
            if (!fluids.isEmpty()) out.add("fluids", fluids);

            // 5. Crafting Task / Progress
            Object taskHost = ReflectUtil.invoke(be, "getCraftingTaskHost");
            Object task = taskHost != null ? ReflectUtil.invoke(taskHost, "getCurrentTask") : ReflectUtil.invoke(be, "getCurrentTask");
            if (task != null) {
                JsonObject t = new JsonObject();
                t.addProperty("class", task.getClass().getSimpleName());
                Object prog = ReflectUtil.invoke(task, "getProgress");
                if (prog instanceof Number n) t.addProperty("progress", Math.round(n.doubleValue() * 10000.0) / 100.0);
                Object done = ReflectUtil.invoke(task, "isCompleted");
                if (done instanceof Boolean b) t.addProperty("completed", b);
                out.add("crafting_task", t);
            } else {
                Object prog = ReflectUtil.invoke(be, "getCraftingProgress");
                if (prog instanceof Number n) out.addProperty("crafting_progress_percent", Math.round(n.doubleValue() * 10000.0) / 100.0);
            }

            // 6. Conduit Bundle Inspection
            Object bundle = ReflectUtil.invoke(be, "getBundle");
            if (bundle != null) {
                out.addProperty("kind", "conduit_bundle");
                JsonArray conduitsArr = new JsonArray();
                Object types = IntegrationHelper.firstNonNull(
                        ReflectUtil.invoke(bundle, "getConduits"),
                        ReflectUtil.invoke(bundle, "getTypes"));
                if (types instanceof Collection<?> col) {
                    for (Object c : col) {
                        if (c == null) continue;
                        JsonObject cj = new JsonObject();
                        cj.addProperty("conduit", c.toString());
                        JsonObject connSides = new JsonObject();
                        for (Object dir : IntegrationHelper.allDirections()) {
                            Object conn = ReflectUtil.invoke(bundle, "getConnection",
                                    new Class<?>[]{dir.getClass(), c.getClass()}, dir, c);
                            if (conn == null) {
                                // Try superclass parameter match via generic lookup
                                conn = findConnectionForBundle(bundle, dir, c);
                            }
                            if (conn != null) {
                                Object status = ReflectUtil.invoke(conn, "getConnectionState", new Class<?>[]{int.class}, 0);
                                connSides.addProperty(dir.toString().toLowerCase(),
                                        status != null ? status.toString() : conn.toString());
                            }
                        }
                        if (connSides.size() > 0) cj.add("connections", connSides);
                        conduitsArr.add(cj);
                    }
                }
                out.add("conduits", conduitsArr);
            }

            return out;
        });
    }

    private static Object findConnectionForBundle(Object bundle, Object dir, Object conduit) {
        try {
            for (var m : bundle.getClass().getMethods()) {
                if ((m.getName().equals("getConnectionStatus") || m.getName().equals("getConnectionState"))
                        && m.getParameterCount() == 2) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts[0].isInstance(dir) && pts[1].isInstance(conduit)) {
                        return m.invoke(bundle, dir, conduit);
                    }
                    if (pts[0].isInstance(conduit) && pts[1].isInstance(dir)) {
                        return m.invoke(bundle, conduit, dir);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
