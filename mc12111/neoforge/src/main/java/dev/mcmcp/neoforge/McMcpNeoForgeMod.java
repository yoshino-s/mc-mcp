package dev.mcmcp.neoforge;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.mc.McMcpLifecycle;
import dev.mcmcp.mc.PlatformBridge;
import dev.mcmcp.mc12111.Mc12111Shim;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * NeoForge entrypoint for Minecraft 1.21.11.
 */
@Mod("mcmcp")
public final class McMcpNeoForgeMod {
    public McMcpNeoForgeMod() {
        PlatformBridge platform = new PlatformBridge() {
            @Override
            public String getLoaderName() {
                return "NeoForge";
            }

            @Override
            public String getModVersion() {
                return ModList.get()
                        .getModContainerById("mcmcp")
                        .map(c -> c.getModInfo().getVersion().toString())
                        .orElse("1.2.0");
            }

            @Override
            public boolean isClientEnvironment() {
                return FMLEnvironment.getDist() == Dist.CLIENT;
            }

            @Override
            public boolean isModLoaded(String modId) {
                return ModList.get().isLoaded(modId);
            }

            @Override
            public List<GameBridge.ModInfo> getLoadedMods() {
                List<GameBridge.ModInfo> out = new ArrayList<>();
                for (IModInfo info : ModList.get().getMods()) {
                    out.add(new GameBridge.ModInfo(
                            info.getModId(),
                            info.getDisplayName(),
                            info.getVersion().toString()));
                }
                return out;
            }

            @Override
            public Path getConfigDir() {
                return FMLPaths.CONFIGDIR.get();
            }
        };

        McMcpLifecycle.init(platform, new Mc12111Shim());
    }
}
