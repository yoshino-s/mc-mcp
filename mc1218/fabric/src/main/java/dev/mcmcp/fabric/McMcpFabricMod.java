package dev.mcmcp.fabric;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.mc.McMcpLifecycle;
import dev.mcmcp.mc.PlatformBridge;
import dev.mcmcp.mc1218.Mc1218Shim;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Fabric / Quilt entrypoint for Minecraft 1.21.6-1.21.8. Zero fabric-api dependency.
 */
public final class McMcpFabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        PlatformBridge platform = new PlatformBridge() {
            @Override
            public String getLoaderName() {
                return FabricLoader.getInstance().isModLoaded("quilt_loader") ? "Quilt" : "Fabric";
            }

            @Override
            public String getModVersion() {
                return FabricLoader.getInstance()
                        .getModContainer("mcmcp")
                        .map(c -> c.getMetadata().getVersion().getFriendlyString())
                        .orElse("1.2.0");
            }

            @Override
            public boolean isClientEnvironment() {
                return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
            }

            @Override
            public boolean isModLoaded(String modId) {
                return FabricLoader.getInstance().isModLoaded(modId);
            }

            @Override
            public List<GameBridge.ModInfo> getLoadedMods() {
                List<GameBridge.ModInfo> out = new ArrayList<>();
                for (ModContainer mc : FabricLoader.getInstance().getAllMods()) {
                    out.add(new GameBridge.ModInfo(
                            mc.getMetadata().getId(),
                            mc.getMetadata().getName(),
                            mc.getMetadata().getVersion().getFriendlyString()));
                }
                return out;
            }

            @Override
            public Path getConfigDir() {
                return FabricLoader.getInstance().getConfigDir();
            }
        };

        McMcpLifecycle.init(platform, new Mc1218Shim());
    }
}
