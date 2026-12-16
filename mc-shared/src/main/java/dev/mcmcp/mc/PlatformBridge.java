package dev.mcmcp.mc;

import dev.mcmcp.core.bridge.GameBridge;

import java.nio.file.Path;
import java.util.List;

/**
 * Tiny loader abstraction implemented by Fabric, Forge, and NeoForge entrypoints.
 */
public interface PlatformBridge {
    String getLoaderName();
    String getModVersion();
    boolean isClientEnvironment();
    boolean isModLoaded(String modId);
    List<GameBridge.ModInfo> getLoadedMods();
    Path getConfigDir();
}
