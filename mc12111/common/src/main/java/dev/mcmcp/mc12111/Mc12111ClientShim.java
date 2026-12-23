package dev.mcmcp.mc12111;

import com.mojang.blaze3d.platform.NativeImage;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.mc.UiInputModifiers;
import dev.mcmcp.mixin.AbstractContainerScreenAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.phys.BlockHitResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * Client-only 1.21.11 shim helpers. Only class-loaded on client environments.
 */
final class Mc12111ClientShim {
    private Mc12111ClientShim() {}

    static CompletableFuture<GameBridge.ScreenshotData> captureScreenshotAsync(int maxWidth, int maxHeight, String savePath, boolean cropToGui) {
        CompletableFuture<GameBridge.ScreenshotData> fut = new CompletableFuture<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            fut.completeExceptionally(new IllegalStateException("Minecraft client instance unavailable."));
            return fut;
        }
        mc.execute(() -> {
            try {
                if (mc.getMainRenderTarget() == null) {
                    throw new IllegalStateException("Minecraft RenderTarget is not ready.");
                }
                Screenshot.takeScreenshot(mc.getMainRenderTarget(), raw -> {
                    try (raw) {
                        fut.complete(processNativeImage(mc, raw, maxWidth, maxHeight, savePath, cropToGui));
                    } catch (Throwable t) {
                        fut.completeExceptionally(t);
                    }
                });
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            }
        });
        return fut;
    }

    private static GameBridge.ScreenshotData processNativeImage(
            Minecraft mc, NativeImage raw, int maxWidth, int maxHeight, String savePath, boolean cropToGui) throws Exception {
        int origW = raw.getWidth();
        int origH = raw.getHeight();
        NativeImage working = raw;
        boolean ownsWorking = false;

        if (cropToGui && mc.screen instanceof AbstractContainerScreen<?> cs) {
            int[] bounds = getContainerScreenBounds(cs);
            double scaleX = (double) origW / Math.max(1, mc.getWindow().getGuiScaledWidth());
            double scaleY = (double) origH / Math.max(1, mc.getWindow().getGuiScaledHeight());
            int pad = 8;
            int cx = Math.max(0, (int) Math.floor((bounds[0] - pad) * scaleX));
            int cy = Math.max(0, (int) Math.floor((bounds[1] - pad) * scaleY));
            int cw = Math.min(origW - cx, (int) Math.ceil((bounds[2] + pad * 2) * scaleX));
            int ch = Math.min(origH - cy, (int) Math.ceil((bounds[3] + pad * 2) * scaleY));
            if (cw > 16 && ch > 16) {
                working = cropNativeImage(raw, cx, cy, cw, ch);
                ownsWorking = true;
            }
        }

        NativeImage outImg = working;
        boolean ownsScaled = false;
        try {
            int curW = working.getWidth();
            int curH = working.getHeight();
            if (maxWidth > 0 && maxHeight > 0 && (curW > maxWidth || curH > maxHeight)) {
                double scale = Math.min((double) maxWidth / curW, (double) maxHeight / curH);
                int targetW = Math.max(1, (int) Math.round(curW * scale));
                int targetH = Math.max(1, (int) Math.round(curH * scale));
                outImg = downscaleNativeImage(working, targetW, targetH);
                ownsScaled = true;
            }

            byte[] pngBytes;
            String saved = null;
            if (savePath != null && !savePath.isBlank()) {
                Path p = Path.of(savePath);
                if (p.getParent() != null) Files.createDirectories(p.getParent());
                outImg.writeToFile(p);
                pngBytes = Files.readAllBytes(p);
                saved = p.toAbsolutePath().toString();
            } else {
                Path tmp = Files.createTempFile("mcmcp-shot-", ".png");
                try {
                    outImg.writeToFile(tmp);
                    pngBytes = Files.readAllBytes(tmp);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            return new GameBridge.ScreenshotData(pngBytes, outImg.getWidth(), outImg.getHeight(), origW, origH, saved);
        } finally {
            if (ownsScaled) outImg.close();
            if (ownsWorking) working.close();
        }
    }

    private static NativeImage cropNativeImage(NativeImage src, int x0, int y0, int w, int h) {
        NativeImage dst = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                dst.setPixel(x, y, src.getPixel(x0 + x, y0 + y));
            }
        }
        return dst;
    }

    private static NativeImage downscaleNativeImage(NativeImage src, int dstW, int dstH) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        NativeImage dst = new NativeImage(dstW, dstH, false);
        double scaleX = (double) srcW / dstW;
        double scaleY = (double) srcH / dstH;
        for (int y = 0; y < dstH; y++) {
            int sy = Math.min(srcH - 1, (int) ((y + 0.5) * scaleY));
            for (int x = 0; x < dstW; x++) {
                int sx = Math.min(srcW - 1, (int) ((x + 0.5) * scaleX));
                dst.setPixel(x, y, src.getPixel(sx, sy));
            }
        }
        return dst;
    }

    private static int currentGlfwModifiers() {
        int m = 0;
        if (UiInputModifiers.isShift()) m |= 1;
        if (UiInputModifiers.isCtrl()) m |= 2;
        if (UiInputModifiers.isAlt()) m |= 4;
        return m;
    }

    static void sendClientCommand(Object localPlayerObj, String cmd) {
        if (localPlayerObj instanceof LocalPlayer lp && lp.connection != null) {
            lp.connection.sendCommand(cmd);
        }
    }

    static void sendClientChat(Object localPlayerObj, String message) {
        if (localPlayerObj instanceof LocalPlayer lp && lp.connection != null) {
            lp.connection.sendChat(message);
        }
    }

    static InteractionResult useItemOn(Object gameModeObj, Object localPlayerObj, InteractionHand hand, BlockHitResult hit) {
        return ((MultiPlayerGameMode) gameModeObj).useItemOn((LocalPlayer) localPlayerObj, hand, hit);
    }

    static InteractionResult useItem(Object gameModeObj, Object localPlayerObj, InteractionHand hand) {
        return ((MultiPlayerGameMode) gameModeObj).useItem((LocalPlayer) localPlayerObj, hand);
    }

    static int[] getContainerScreenBounds(Object containerScreenObj) {
        if (containerScreenObj instanceof AbstractContainerScreenAccessor acc) {
            return new int[]{
                    acc.mcmcp$getLeftPos(),
                    acc.mcmcp$getTopPos(),
                    acc.mcmcp$getImageWidth(),
                    acc.mcmcp$getImageHeight()
            };
        }
        return new int[]{0, 0, 176, 166};
    }

    static Slot getHoveredSlot(Object containerScreenObj) {
        if (containerScreenObj instanceof AbstractContainerScreenAccessor acc) {
            return acc.mcmcp$getHoveredSlot();
        }
        return null;
    }

    static int getWidgetX(Object abstractWidgetObj) {
        return abstractWidgetObj instanceof AbstractWidget aw ? aw.getX() : 0;
    }

    static int getWidgetY(Object abstractWidgetObj) {
        return abstractWidgetObj instanceof AbstractWidget aw ? aw.getY() : 0;
    }

    static void setWidgetFocused(Object widgetObj, boolean focused) {
        if (widgetObj instanceof GuiEventListener l) {
            l.setFocused(focused);
        }
    }

    static int[] getListenerBounds(Object listenerObj) {
        if (listenerObj instanceof GuiEventListener l) {
            ScreenRectangle rect = l.getRectangle();
            if (rect != null) {
                return new int[]{rect.left(), rect.top(), rect.width(), rect.height()};
            }
        }
        return null;
    }

    static boolean dispatchMouseClicked(Object guiListenerObj, double mouseX, double mouseY, int button) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.mouseClicked(new MouseButtonEvent(mouseX, mouseY, new MouseButtonInfo(button, currentGlfwModifiers())), false);
    }

    static boolean dispatchMouseReleased(Object guiListenerObj, double mouseX, double mouseY, int button) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.mouseReleased(new MouseButtonEvent(mouseX, mouseY, new MouseButtonInfo(button, currentGlfwModifiers())));
    }

    static boolean dispatchMouseDragged(Object guiListenerObj, double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.mouseDragged(new MouseButtonEvent(mouseX, mouseY, new MouseButtonInfo(button, currentGlfwModifiers())), dragX, dragY);
    }

    static boolean dispatchMouseScrolled(Object screenObj, double mouseX, double mouseY, double deltaX, double deltaY) {
        return screenObj instanceof Screen screen && screen.mouseScrolled(mouseX, mouseY, deltaX, deltaY);
    }

    static boolean dispatchKeyPressed(Object guiListenerObj, int keyCode, int scanCode, int modifiers) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.keyPressed(new KeyEvent(keyCode, scanCode, modifiers));
    }

    static boolean dispatchKeyReleased(Object guiListenerObj, int keyCode, int scanCode, int modifiers) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.keyReleased(new KeyEvent(keyCode, scanCode, modifiers));
    }

    static boolean dispatchCharTyped(Object guiListenerObj, char ch, int modifiers) {
        if (!(guiListenerObj instanceof GuiEventListener l)) return false;
        return l.charTyped(new CharacterEvent(ch, modifiers));
    }
}
