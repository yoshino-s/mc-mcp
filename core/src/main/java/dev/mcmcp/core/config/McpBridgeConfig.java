package dev.mcmcp.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runtime configuration for MC MCP Bridge.
 * Loaded from config/mcmcp.json and overridable via JVM system properties (-Dmcmcp.*).
 */
public class McpBridgeConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public boolean enabled = true;
    public String host = "127.0.0.1";
    public int port = 25580;
    public String authToken = "";
    public boolean allowActions = true;
    public boolean allowCommands = true;
    // Opt in at launch only. Editing mcmcp.json through the bridge must never enable evaluation.
    private final transient boolean allowKubeJsEval = Boolean.getBoolean("mcmcp.allowKubeJsEval");
    public int maxScanRadius = 32;
    public int requestTimeoutMs = 10000;
    public int defaultScreenshotMaxWidth = 1280;
    public int defaultScreenshotMaxHeight = 720;

    public String kubeJsEvalDisabledReason() {
        if (!allowKubeJsEval) return "KubeJS evaluation is disabled. Start Minecraft with -Dmcmcp.allowKubeJsEval=true.";
        if (!allowActions || !allowCommands) return "KubeJS evaluation requires both allowActions and allowCommands.";
        if (authToken == null || authToken.isBlank()) return "KubeJS evaluation requires a non-empty bridge authToken.";
        if (!("127.0.0.1".equals(host) || "::1".equals(host) || "localhost".equalsIgnoreCase(host))) {
            return "KubeJS evaluation requires a loopback bridge host (127.0.0.1, ::1 or localhost).";
        }
        return null;
    }

    public static McpBridgeConfig load(Path configDir) {
        McpBridgeConfig config = new McpBridgeConfig();
        Path file = configDir != null ? configDir.resolve("mcmcp.json") : null;
        if (file != null) {
            try {
                if (Files.exists(file)) {
                    String raw = Files.readString(file, StandardCharsets.UTF_8);
                    McpBridgeConfig parsed = GSON.fromJson(raw, McpBridgeConfig.class);
                    if (parsed != null) {
                        config = parsed;
                    }
                } else {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, GSON.toJson(config), StandardCharsets.UTF_8);
                }
            } catch (Exception e) {
                LOGGER.warn("Failed to load/write mcmcp.json, using defaults: {}", e.getMessage());
            }
        }
        config.applySystemPropertyOverrides();
        return config;
    }

    public void applySystemPropertyOverrides() {
        String propEnabled = System.getProperty("mcmcp.enabled");
        if (propEnabled != null) this.enabled = Boolean.parseBoolean(propEnabled);

        String propHost = System.getProperty("mcmcp.host");
        if (propHost != null && !propHost.isBlank()) this.host = propHost.trim();

        String propPort = System.getProperty("mcmcp.port");
        if (propPort != null && !propPort.isBlank()) {
            try {
                this.port = Integer.parseInt(propPort.trim());
            } catch (NumberFormatException ignored) {
            }
        }

        String propToken = System.getProperty("mcmcp.token");
        if (propToken != null) this.authToken = propToken;

        String propActions = System.getProperty("mcmcp.allowActions");
        if (propActions != null) this.allowActions = Boolean.parseBoolean(propActions);

        String propCommands = System.getProperty("mcmcp.allowCommands");
        if (propCommands != null) this.allowCommands = Boolean.parseBoolean(propCommands);

        String propTimeout = System.getProperty("mcmcp.requestTimeoutMs");
        if (propTimeout != null) {
            try {
                this.requestTimeoutMs = Integer.parseInt(propTimeout.trim());
            } catch (NumberFormatException ignored) {
            }
        }
    }

    public void save(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
    }
}
