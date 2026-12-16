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

/**
 * Conditional integration for Flux Networks (ATM10 wireless power backbone, MC 1.20.x & 1.21.x).
 * Inspects Flux Plugs, Points, Controllers, and Storages: network ID/name, buffer, transfer limit,
 * priority, surge/bypass limit, chunk loaded, and live network-wide energy & transfer stats.
 */
public final class FluxNetworksIntegration implements ModIntegration {

    @Override
    public String id() {
        return "fluxnetworks";
    }

    @Override
    public String displayName() {
        return "Flux Networks";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("fluxnetworks");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("fluxnetworks")
                && (ReflectUtil.hasClass("sonar.fluxnetworks.common.device.TileFluxDevice")
                || ReflectUtil.hasClass("sonar.fluxnetworks.FluxNetworks"));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        registry.register(new McpTool(
                "flux_get_info",
                "[Flux Networks] Inspect a Flux Plug, Point, Controller, or Storage: connected network ID/name, transfer limit, priority, surge/bypass limit, buffer, and network-wide energy & IO stats. Omit coords to inspect open UI or crosshair block.",
                "fluxnetworks",
                JsonHelper.objectSchema()
                        .intProp("x", "Optional block X coordinate")
                        .intProp("y", "Optional block Y coordinate")
                        .intProp("z", "Optional block Z coordinate")
                        .build(),
                args -> McpToolResult.json(getFluxInfo(
                        bridge,
                        JsonHelper.getNullableInt(args, "x"),
                        JsonHelper.getNullableInt(args, "y"),
                        JsonHelper.getNullableInt(args, "z")))
        ));
        return List.of("flux_get_info");
    }

    private JsonObject getFluxInfo(GameBridge bridge, Integer x, Integer y, Integer z) throws Exception {
        return IntegrationHelper.runOnBestThread(bridge, () -> {
            Object be = IntegrationHelper.resolveTargetBlockEntity(bridge, x, y, z);
            if (be == null) {
                throw new IllegalArgumentException("No BlockEntity found at coordinates, open UI, or crosshair.");
            }
            String cls = be.getClass().getName();
            if (!cls.contains("fluxnetworks")) {
                JsonObject out = new JsonObject();
                out.addProperty("is_flux_networks", false);
                out.addProperty("block_entity_class", cls);
                return out;
            }

            JsonObject out = new JsonObject();
            out.addProperty("is_flux_networks", true);
            IntegrationHelper.addCommonHeader(be, out);

            Object connType = ReflectUtil.invoke(be, "getDeviceType");
            if (connType != null) out.addProperty("device_type", connType.toString());
            Object customName = ReflectUtil.invoke(be, "getCustomName");
            if (customName != null) out.addProperty("custom_name", customName.toString());
            Object netId = ReflectUtil.invoke(be, "getNetworkID");
            if (netId instanceof Number n) out.addProperty("network_id", n.intValue());
            Object priority = ReflectUtil.invoke(be, "getRawPriority");
            if (priority instanceof Number n) out.addProperty("priority", n.intValue());
            Object limit = ReflectUtil.invoke(be, "getRawLimit");
            if (limit instanceof Number n) out.addProperty("transfer_limit", n.longValue());
            Object surge = ReflectUtil.invoke(be, "getSurgeMode");
            if (surge instanceof Boolean b) out.addProperty("surge_mode", b);
            Object disableLimit = ReflectUtil.invoke(be, "getDisableLimit");
            if (disableLimit instanceof Boolean b) out.addProperty("bypass_limit", b);
            Object chunkLoaded = ReflectUtil.invoke(be, "isForcedLoading");
            if (chunkLoaded instanceof Boolean b) out.addProperty("chunk_loaded", b);
            Object buffer = ReflectUtil.invoke(be, "getTransferBuffer");
            if (buffer instanceof Number n) out.addProperty("buffer_fe", n.longValue());
            Object change = ReflectUtil.invoke(be, "getTransferChange");
            if (change instanceof Number n) out.addProperty("transfer_rate_fe_t", n.longValue());

            // Connected FluxNetwork live statistics
            Object network = ReflectUtil.invoke(be, "getNetwork");
            if (network != null) {
                JsonObject net = new JsonObject();
                Object name = ReflectUtil.invoke(network, "getNetworkName");
                if (name != null) net.addProperty("name", name.toString());
                Object valid = ReflectUtil.invoke(network, "isValid");
                if (valid instanceof Boolean b) net.addProperty("valid", b);
                Object stats = ReflectUtil.invoke(network, "getStatistics");
                if (stats != null) {
                    putLong(net, "total_energy_fe", ReflectUtil.getField(stats, "totalEnergy"));
                    putLong(net, "total_buffer_fe", ReflectUtil.getField(stats, "totalBuffer"));
                    putLong(net, "energy_input_fe_t", ReflectUtil.getField(stats, "energyInput"));
                    putLong(net, "energy_output_fe_t", ReflectUtil.getField(stats, "energyOutput"));
                    putLong(net, "energy_change_fe_t", ReflectUtil.getField(stats, "energyChange"));
                    putInt(net, "plug_count", ReflectUtil.getField(stats, "fluxPlugCount"));
                    putInt(net, "point_count", ReflectUtil.getField(stats, "fluxPointCount"));
                    putInt(net, "storage_count", ReflectUtil.getField(stats, "fluxStorageCount"));
                    putInt(net, "controller_count", ReflectUtil.getField(stats, "fluxControllerCount"));
                }
                out.add("network", net);
            }

            return out;
        });
    }

    private static void putLong(JsonObject o, String key, Object val) {
        if (val instanceof Number n) o.addProperty(key, n.longValue());
    }

    private static void putInt(JsonObject o, String key, Object val) {
        if (val instanceof Number n) o.addProperty(key, n.intValue());
    }
}
