package dev.mcmcp.forge;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.mc.McMcpLifecycle;
import dev.mcmcp.mc.PlatformBridge;
import dev.mcmcp.mc1204.Mc1204Shim;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.forgespi.language.IModInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Forge entrypoint for Minecraft 1.20.4.
 */
@Mod("mcmcp")
public final class McMcpForgeMod {
    public McMcpForgeMod() {
        PlatformBridge platform = new PlatformBridge() {
            @Override
            public String getLoaderName() {
                return "Forge";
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
                return FMLEnvironment.dist == Dist.CLIENT;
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

        McMcpLifecycle.init(platform, new Mc1204Shim());
    }
}
