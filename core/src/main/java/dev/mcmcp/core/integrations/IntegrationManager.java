package dev.mcmcp.core.integrations;

import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.profiler.CarpetIntegration;
import dev.mcmcp.core.profiler.ObservableIntegration;
import dev.mcmcp.core.profiler.SparkIntegration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Evaluates all built-in optional mod integrations and enables only those whose
 * prerequisite mods are present in the current Minecraft instance.
 */
public final class IntegrationManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("mcmcp");

    private IntegrationManager() {}

    public static List<ModIntegration> defaultIntegrations() {
        return List.of(
                new FtbQuestsIntegration(),
                new Ae2Integration(),
                new ExtendedAeIntegration(),
                new Ae2CrystalScienceIntegration(),
                new Ae2LightningTechIntegration(),
                new OmniSequenceIntegration(),
                new NeoEcoAeIntegration(),
                new JustDireThingsIntegration(),
                new RefinedStorageIntegration(),
                new MekanismIntegration(),
                new ThermalIntegration(),
                new PowahIntegration(),
                new GtceuIntegration(),
                new ModernIndustrializationIntegration(),
                new ImmersiveEngineeringIntegration(),
                new FunctionalStorageIntegration(),
                new AstralSorceryIntegration(),
                new IndustrialForegoingIntegration(),
                new UselessModIntegration(),
                new UselessStretcherIntegration(),
                new EnderIoIntegration(),
                new PipezIntegration(),
                new ExtendedCraftingIntegration(),
                new CreateIntegration(),
                new OritechIntegration(),
                new PneumaticCraftIntegration(),
                new ExtremeReactorsIntegration(),
                new FluxNetworksIntegration(),
                new ArsNouveauIntegration(),
                new IronsSpellbooksIntegration(),
                new BotaniaIntegration(),
                new ProductiveBeesIntegration(),
                new ModularMachineryIntegration(),
                new DraconicEvolutionIntegration(),
                new SophisticatedStorageIntegration(),
                new SophisticatedBackpacksIntegration(),
                new CuriosIntegration(),
                new KubeJsIntegration(),
                new SparkIntegration(),
                new ObservableIntegration(),
                new CarpetIntegration(),
                new JeiIntegration()
        );
    }

    public static void registerConditionalIntegrations(
            McpToolRegistry registry,
            GameBridge bridge,
            McpBridgeConfig config,
            List<ModIntegration> integrations
    ) {
        for (ModIntegration integration : integrations) {
            try {
                if (integration.isAvailable(bridge)) {
                    List<String> registered = integration.registerTools(registry, bridge, config);
                    registry.recordIntegrationStatus(new McpToolRegistry.IntegrationStatus(
                            integration.id(),
                            integration.displayName(),
                            integration.requiredModIds(),
                            true,
                            "Enabled (" + registered.size() + " tools)",
                            registered
                    ));
                    LOGGER.info("[mcmcp] Enabled optional integration '{}' ({}): {} tools",
                            integration.id(), integration.displayName(), registered.size());
                } else {
                    registry.recordIntegrationStatus(new McpToolRegistry.IntegrationStatus(
                            integration.id(),
                            integration.displayName(),
                            integration.requiredModIds(),
                            false,
                            "Required mod(s) not loaded: " + String.join("/", integration.requiredModIds()),
                            List.of()
                    ));
                    LOGGER.debug("[mcmcp] Skipped optional integration '{}': mod not present", integration.id());
                }
            } catch (Throwable t) {
                registry.recordIntegrationStatus(new McpToolRegistry.IntegrationStatus(
                        integration.id(),
                        integration.displayName(),
                        integration.requiredModIds(),
                        false,
                        "Failed to initialize: " + t.getClass().getSimpleName() + ": " + t.getMessage(),
                        List.of()
                ));
                LOGGER.warn("[mcmcp] Optional integration '{}' failed to initialize cleanly: {}",
                        integration.id(), t.getMessage());
            }
        }
    }
}
