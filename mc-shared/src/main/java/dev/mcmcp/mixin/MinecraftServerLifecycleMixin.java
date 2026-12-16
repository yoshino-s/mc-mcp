package dev.mcmcp.mixin;

import dev.mcmcp.mc.McMcpLifecycle;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerLifecycleMixin {
    @Inject(method = "tickServer", at = @At("HEAD"))
    private void mcmcp$onServerTick(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        McMcpLifecycle.onServerStarting((MinecraftServer) (Object) this);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void mcmcp$onServerStopping(CallbackInfo ci) {
        McMcpLifecycle.onServerStopping((MinecraftServer) (Object) this);
    }
}
