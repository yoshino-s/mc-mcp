package dev.mcmcp.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.integrations.IntegrationManager;
import dev.mcmcp.core.mcp.McpHttpServer;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.tools.CoreToolRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Top-level runtime lifecycle coordinator for MC MCP Bridge.
 */
public class McpBridgeRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final GameBridge bridge;
    private final McpBridgeConfig config;
    private final McpToolRegistry registry;
    private final McpHttpServer httpServer;
    private volatile Path beaconFile;

    public McpBridgeRuntime(GameBridge bridge, Path configDir) {
        this(bridge, McpBridgeConfig.load(configDir));
    }

    public McpBridgeRuntime(GameBridge bridge, McpBridgeConfig config) {
        this.bridge = bridge;
        this.config = config;
        this.registry = new McpToolRegistry();
        CoreToolRegistrar.registerAll(this.registry, this.bridge, this.config);
        IntegrationManager.registerConditionalIntegrations(
                this.registry, this.bridge, this.config, IntegrationManager.defaultIntegrations());
        this.httpServer = new McpHttpServer(this.config, this.bridge, this.registry);
    }

    public void start() {
        if (!config.enabled) {
            LOGGER.info("[mcmcp] Disabled by configuration (mcmcp.json).");
            return;
        }
        try {
            httpServer.start();
            writeDiscoveryBeacon();
        } catch (Exception e) {
            LOGGER.error("[mcmcp] Failed to start MCP HTTP server on {}:{}", config.host, config.port, e);
        }
    }

    public void stop() {
        deleteDiscoveryBeacon();
        httpServer.stop();
    }

    private void writeDiscoveryBeacon() {
        if (Boolean.getBoolean("mcmcp.noBeacon")) return;
        try {
            String home = System.getProperty("user.home");
            if (home == null || home.isBlank()) return;
            Path dir = Path.of(home, ".mcmcp", "instances");
            Files.createDirectories(dir);
            long pid = ProcessHandle.current().pid();
            int port = httpServer.getBoundPort();
            Path file = dir.resolve(pid + "-" + port + ".json");

            JsonObject obj = new JsonObject();
            obj.addProperty("pid", pid);
            obj.addProperty("host", config.host);
            obj.addProperty("port", port);
            obj.addProperty("url", "http://" + config.host + ":" + port);
            obj.addProperty("auth_required", config.authToken != null && !config.authToken.isBlank());
            obj.addProperty("loader", bridge.getLoaderName());
            obj.addProperty("minecraft_version", bridge.getMinecraftVersion());
            obj.addProperty("mod_version", bridge.getModVersion());
            obj.addProperty("side", bridge.isClient() ? "client" : "dedicated_server");
            obj.addProperty("cwd", System.getProperty("user.dir", ""));
            obj.addProperty("started_at", Instant.now().toString());

            Files.writeString(file, GSON.toJson(obj));
            file.toFile().deleteOnExit();
            this.beaconFile = file;
        } catch (Exception e) {
            LOGGER.debug("[mcmcp] Could not write discovery beacon: {}", e.getMessage());
        }
    }

    private void deleteDiscoveryBeacon() {
        Path file = this.beaconFile;
        this.beaconFile = null;
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (Exception ignored) {
            }
        }
    }

    public McpToolRegistry getRegistry() {
        return registry;
    }

    public McpHttpServer getHttpServer() {
        return httpServer;
    }

    public McpBridgeConfig getConfig() {
        return config;
    }
}
