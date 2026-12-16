package dev.mcmcp.mc;

import dev.mcmcp.core.McpBridgeRuntime;
import dev.mcmcp.core.config.McpBridgeConfig;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared singleton lifecycle coordinator used by Fabric, Forge, and NeoForge entrypoints.
 */
public final class McMcpLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private static McCommonGameBridge gameBridge;
    private static McpBridgeRuntime runtime;

    private McMcpLifecycle() {}

    public static synchronized void init(PlatformBridge platform, McVersionShim shim) {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        McpBridgeConfig config = McpBridgeConfig.load(platform.getConfigDir());
        gameBridge = new McCommonGameBridge(platform, shim, config);
        runtime = new McpBridgeRuntime(gameBridge, config);
        runtime.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                shutdown();
            } catch (Throwable ignored) {
            }
        }, "mcmcp-shutdown"));

        LOGGER.info("[mcmcp] Initialized on {} (MC {}, client={})",
                platform.getLoaderName(), shim.getMinecraftVersion(), platform.isClientEnvironment());
    }

    public static void onClientTick() {
        McCommonGameBridge bridge = gameBridge;
        if (bridge != null) {
            bridge.onClientTick();
        }
    }

    public static void onServerStarting(MinecraftServer server) {
        McCommonGameBridge bridge = gameBridge;
        if (bridge != null) {
            bridge.setActiveServer(server);
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        McCommonGameBridge bridge = gameBridge;
        if (bridge != null) {
            bridge.clearActiveServer(server);
        }
    }

    public static synchronized void shutdown() {
        if (runtime != null) {
            runtime.stop();
        }
    }

    public static McCommonGameBridge getGameBridge() {
        return gameBridge;
    }

    public static McpBridgeRuntime getRuntime() {
        return runtime;
    }
}
