package dev.mcmcp.mixin;

import dev.mcmcp.mc.UiInputModifiers;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Screen.class)
public abstract class ScreenModifierMixin {
    @Inject(method = "hasShiftDown", at = @At("HEAD"), cancellable = true)
    private static void mcmcp$hasShiftDown(CallbackInfoReturnable<Boolean> cir) {
        if (UiInputModifiers.isShift()) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true)
    private static void mcmcp$hasControlDown(CallbackInfoReturnable<Boolean> cir) {
        if (UiInputModifiers.isCtrl()) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "hasAltDown", at = @At("HEAD"), cancellable = true)
    private static void mcmcp$hasAltDown(CallbackInfoReturnable<Boolean> cir) {
        if (UiInputModifiers.isAlt()) {
            cir.setReturnValue(true);
        }
    }
}
