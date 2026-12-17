package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.util.ReflectUtil;
import dev.mcmcp.mixin.AbstractContainerMenuAccessor;
import dev.mcmcp.mixin.MouseHandlerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * Isolated client-only operations. Only loaded when running in a Minecraft client environment,
 * keeping dedicated servers 100% free of net.minecraft.client.* class loading.
 */
final class McClientOps {
    private final McCommonGameBridge bridge;
    private final McVersionShim shim;
    private final InputHoldController inputHold = new InputHoldController();

    McClientOps(McCommonGameBridge bridge, McVersionShim shim) {
        this.bridge = bridge;
        this.shim = shim;
    }

    void onClientTick() {
        inputHold.onClientTick();
    }

    boolean isInWorld() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && mc.level != null;
    }

    MinecraftServer getSingleplayerServer() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null ? mc.getSingleplayerServer() : null;
    }

    <T> CompletableFuture<T> submitMainThread(Callable<T> task) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            CompletableFuture<T> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("Minecraft client instance is not initialized."));
            return failed;
        }
        if (mc.isSameThread()) {
            CompletableFuture<T> done = new CompletableFuture<>();
            try {
                done.complete(task.call());
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
            return done;
        }
        CompletableFuture<T> fut = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                fut.complete(task.call());
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            }
        });
        return fut;
    }

    Player getClientPlayer() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null ? mc.player : null;
    }

    Level getClientLevel() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null ? mc.level : null;
    }

    Object getCurrentScreen() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null ? mc.screen : null;
    }

    Object getCurrentMenu() {
        Minecraft mc = Minecraft.getInstance();
        return (mc != null && mc.player != null) ? mc.player.containerMenu : null;
    }

    int countClientEntities() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            ClientLevel cl = mc.level;
            int c = 0;
            for (Entity ignored : cl.entitiesForRendering()) c++;
            return c;
        }
        return -1;
    }

    String getClientGamemode(Player player) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getConnection() != null) {
            PlayerInfo pi = mc.getConnection().getPlayerInfo(player.getUUID());
            if (pi != null && pi.getGameMode() != null) return pi.getGameMode().getName();
        }
        return null;
    }

    void fillCrosshairTarget(JsonObject out, Player player, Level level) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.hitResult == null) return;
        HitResult hr = mc.hitResult;
        if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos tbp = bhr.getBlockPos();
            BlockState bs = level.getBlockState(tbp);
            JsonObject tb = new JsonObject();
            tb.addProperty("x", tbp.getX());
            tb.addProperty("y", tbp.getY());
            tb.addProperty("z", tbp.getZ());
            tb.addProperty("face", bhr.getDirection().getName());
            tb.addProperty("id", BuiltInRegistries.BLOCK.getKey(bs.getBlock()).toString());
            tb.addProperty("display_name", bs.getBlock().getName().getString());
            out.add("targeted_block", tb);
        } else if (hr instanceof EntityHitResult ehr) {
            out.add("targeted_entity", bridge.serializeEntity(ehr.getEntity(), player));
        }
        if (mc.screen != null) {
            out.addProperty("open_screen", mc.screen.getClass().getSimpleName());
        }
    }

    GameBridge.ScreenshotData captureScreenshot(int maxWidth, int maxHeight, String savePath, boolean cropToGui) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getMainRenderTarget() == null) {
            throw new IllegalStateException("Minecraft RenderTarget is not ready.");
        }
        try (NativeImage raw = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            int origW = raw.getWidth();
            int origH = raw.getHeight();
            NativeImage working = raw;
            boolean ownsWorking = false;

            if (cropToGui && mc.screen instanceof AbstractContainerScreen<?> cs) {
                int[] bounds = shim.getContainerScreenBounds(cs);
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

                byte[] pngBytes = outImg.asByteArray();
                String saved = null;
                if (savePath != null && !savePath.isBlank()) {
                    Path p = Path.of(savePath);
                    if (p.getParent() != null) Files.createDirectories(p.getParent());
                    Files.write(p, pngBytes);
                    saved = p.toAbsolutePath().toString();
                }
                return new GameBridge.ScreenshotData(pngBytes, outImg.getWidth(), outImg.getHeight(), origW, origH, saved);
            } finally {
                if (ownsScaled) outImg.close();
                if (ownsWorking) working.close();
            }
        }
    }

    private static NativeImage cropNativeImage(NativeImage src, int x0, int y0, int w, int h) {
        NativeImage dst = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                dst.setPixelRGBA(x, y, src.getPixelRGBA(x0 + x, y0 + y));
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
                dst.setPixelRGBA(x, y, src.getPixelRGBA(sx, sy));
            }
        }
        return dst;
    }

    // --- Client Actions ---

    JsonObject sendClientCommand(String cmd) {
        LocalPlayer lp = requireClientPlayer();
        lp.connection.sendCommand(cmd);
        JsonObject o = new JsonObject();
        o.addProperty("executed", true);
        o.addProperty("sent", true);
        o.addProperty("mode", "client_packet");
        o.addProperty("command", cmd);
        o.addProperty("note", "Sent via client command packet (remote server output is displayed in client chat).");
        return o;
    }

    List<String> getKnownClientDimensionIds() {
        List<String> dims = new ArrayList<>();
        LocalPlayer lp = Minecraft.getInstance().player;
        if (lp != null && lp.connection != null && lp.connection.levels() != null) {
            for (var key : lp.connection.levels()) {
                dims.add(key.location().toString());
            }
        }
        dims.sort(String::compareTo);
        return dims;
    }

    JsonObject sendChat(String message) {
        LocalPlayer lp = requireClientPlayer();
        lp.connection.sendChat(message);
        JsonObject o = new JsonObject();
        o.addProperty("sent", true);
        o.addProperty("message", message);
        return o;
    }

    JsonObject playerLook(Double yaw, Double pitch, Double deltaYaw, Double deltaPitch,
                          Double targetX, Double targetY, Double targetZ, Integer entityId) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        float finalYaw = lp.getYRot();
        float finalPitch = lp.getXRot();

        if (entityId != null && mc.level != null) {
            Entity target = mc.level.getEntity(entityId);
            if (target == null) throw new IllegalArgumentException("Entity not found: " + entityId);
            Vec3 aim = target.getBoundingBox().getCenter();
            float[] yp = computeLookAngles(lp, aim.x, aim.y, aim.z);
            finalYaw = yp[0];
            finalPitch = yp[1];
        } else if (targetX != null && targetY != null && targetZ != null) {
            float[] yp = computeLookAngles(lp, targetX, targetY, targetZ);
            finalYaw = yp[0];
            finalPitch = yp[1];
        } else {
            if (yaw != null) finalYaw = yaw.floatValue();
            if (pitch != null) finalPitch = pitch.floatValue();
            if (deltaYaw != null) finalYaw += deltaYaw.floatValue();
            if (deltaPitch != null) finalPitch += deltaPitch.floatValue();
            finalPitch = (float) Math.max(-90.0, Math.min(90.0, finalPitch));
        }

        lp.setYRot(finalYaw);
        lp.setXRot(finalPitch);
        lp.setYHeadRot(finalYaw);

        JsonObject o = new JsonObject();
        o.addProperty("yaw", McCommonGameBridge.round2(finalYaw));
        o.addProperty("pitch", McCommonGameBridge.round2(finalPitch));
        o.addProperty("facing", lp.getDirection().getName());
        return o;
    }

    private static float[] computeLookAngles(LocalPlayer lp, double tx, double ty, double tz) {
        Vec3 eye = lp.getEyePosition();
        double dx = tx - eye.x;
        double dy = ty - eye.y;
        double dz = tz - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yRot = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float xRot = (float) Math.max(-90.0, Math.min(90.0, -Math.toDegrees(Math.atan2(dy, horiz))));
        return new float[]{yRot, xRot};
    }

    private static void aimAt(LocalPlayer lp, double tx, double ty, double tz) {
        float[] yp = computeLookAngles(lp, tx, ty, tz);
        lp.setYRot(yp[0]);
        lp.setXRot(yp[1]);
        lp.setYHeadRot(yp[0]);
    }

    private <T> T withSneakState(LocalPlayer lp, boolean sneak, java.util.function.Supplier<T> action) {
        Minecraft mc = Minecraft.getInstance();
        boolean prevShift = lp.isShiftKeyDown();
        boolean prevKey = mc.options != null && mc.options.keyShift.isDown();
        boolean changed = sneak != prevShift;
        if (changed) {
            lp.setShiftKeyDown(sneak);
            if (mc.options != null) mc.options.keyShift.setDown(sneak);
            sendSneakPacket(lp, sneak);
        }
        try {
            return action.get();
        } finally {
            if (changed) {
                lp.setShiftKeyDown(prevShift);
                if (mc.options != null) mc.options.keyShift.setDown(prevKey);
                sendSneakPacket(lp, prevShift);
            }
        }
    }

    private static void sendSneakPacket(LocalPlayer lp, boolean sneaking) {
        try {
            if (lp.connection != null) {
                lp.connection.send(new ServerboundPlayerCommandPacket(
                        lp,
                        sneaking ? ServerboundPlayerCommandPacket.Action.PRESS_SHIFT_KEY
                                : ServerboundPlayerCommandPacket.Action.RELEASE_SHIFT_KEY));
            }
        } catch (Throwable ignored) {
        }
    }

    private BlockHitResult resolveBlockTarget(Integer x, Integer y, Integer z, Direction dir) {
        Minecraft mc = Minecraft.getInstance();
        if (x != null && y != null && z != null) {
            BlockPos pos = new BlockPos(x, y, z);
            Vec3 hitVec = new Vec3(
                    x + 0.5 + dir.getStepX() * 0.5,
                    y + 0.5 + dir.getStepY() * 0.5,
                    z + 0.5 + dir.getStepZ() * 0.5);
            return new BlockHitResult(hitVec, dir, pos, false);
        }
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            return bhr;
        }
        throw new IllegalArgumentException("No block coordinates provided and player is not looking at a block.");
    }

    JsonObject playerMove(boolean forward, boolean backward, boolean left, boolean right,
                          boolean jump, boolean sneak, boolean sprint, int durationTicks) {
        requireClientPlayer();
        inputHold.setMove(forward, backward, left, right, jump, sneak, sprint, durationTicks);
        JsonObject o = new JsonObject();
        o.addProperty("scheduled", true);
        o.addProperty("duration_ticks", durationTicks);
        return o;
    }

    JsonObject selectHotbar(int slot) {
        LocalPlayer lp = requireClientPlayer();
        lp.getInventory().selected = slot;
        JsonObject o = new JsonObject();
        o.addProperty("selected_slot", slot);
        o.add("item", bridge.serializeItemStack(lp.getMainHandItem(), lp, lp.level(), false, false));
        return o;
    }

    JsonObject interactBlock(Integer x, Integer y, Integer z, Direction dir, boolean offHand, boolean lookAt, boolean sneak) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        MultiPlayerGameMode gm = mc.gameMode;
        if (gm == null) throw new IllegalStateException("GameMode unavailable.");

        BlockHitResult bhr = resolveBlockTarget(x, y, z, dir);
        BlockPos pos = bhr.getBlockPos();
        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;

        if (lookAt) {
            aimAt(lp, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        }

        InteractionResult res = withSneakState(lp, sneak, () -> {
            InteractionResult r = gm.useItemOn(lp, iHand, bhr);
            if (r.shouldSwing()) lp.swing(iHand);
            return r;
        });

        JsonObject o = new JsonObject();
        o.addProperty("button", "right");
        o.addProperty("hand", iHand.name());
        o.addProperty("sneak", sneak);
        o.addProperty("x", pos.getX());
        o.addProperty("y", pos.getY());
        o.addProperty("z", pos.getZ());
        o.addProperty("face", bhr.getDirection().getName());
        o.addProperty("result", res.name());
        o.addProperty("consumes_action", res.consumesAction());
        if (mc.screen != null) {
            o.addProperty("opened_screen", mc.screen.getClass().getSimpleName());
            o.addProperty("opened_title", mc.screen.getTitle() != null ? mc.screen.getTitle().getString() : "");
        }
        return o;
    }

    JsonObject clickBlock(Integer x, Integer y, Integer z, String button, Direction dir, boolean offHand,
                          boolean sneak, boolean lookAt, int holdTicks) {
        boolean leftClick = "left".equalsIgnoreCase(button);
        if (!leftClick) {
            JsonObject res = interactBlock(x, y, z, dir, offHand, lookAt, sneak);
            if (holdTicks > 1) {
                inputHold.setInputs(false, false, false, false, false, sneak, false, false, true, Math.min(holdTicks, 200));
                res.addProperty("hold_ticks", Math.min(holdTicks, 200));
            }
            return res;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        MultiPlayerGameMode gm = mc.gameMode;
        if (gm == null) throw new IllegalStateException("GameMode unavailable.");

        BlockHitResult bhr = resolveBlockTarget(x, y, z, dir);
        BlockPos pos = bhr.getBlockPos();
        if (lookAt) {
            aimAt(lp, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        }

        boolean started = withSneakState(lp, sneak, () -> {
            boolean ok = gm.startDestroyBlock(pos, bhr.getDirection());
            lp.swing(InteractionHand.MAIN_HAND);
            return ok;
        });

        if (holdTicks > 1) {
            inputHold.setInputs(false, false, false, false, false, sneak, false, true, false, Math.min(holdTicks, 200));
        }

        JsonObject o = new JsonObject();
        o.addProperty("button", "left");
        o.addProperty("sneak", sneak);
        o.addProperty("x", pos.getX());
        o.addProperty("y", pos.getY());
        o.addProperty("z", pos.getZ());
        o.addProperty("face", bhr.getDirection().getName());
        o.addProperty("started_destroy", started);
        if (holdTicks > 1) o.addProperty("hold_ticks", Math.min(holdTicks, 200));
        return o;
    }

    JsonObject interactEntity(int entityId, boolean offHand, boolean sneak, boolean lookAt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.level == null || mc.gameMode == null) throw new IllegalStateException("Client world unavailable.");
        Entity entity = mc.level.getEntity(entityId);
        if (entity == null) throw new IllegalArgumentException("Entity not found: " + entityId);

        if (lookAt) {
            Vec3 c = entity.getBoundingBox().getCenter();
            aimAt(lp, c.x, c.y, c.z);
        }

        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        InteractionResult res = withSneakState(lp, sneak, () -> {
            EntityHitResult ehr = new EntityHitResult(entity, entity.getBoundingBox().getCenter());
            InteractionResult r = mc.gameMode.interactAt(lp, entity, ehr, iHand);
            if (!r.consumesAction()) {
                r = mc.gameMode.interact(lp, entity, iHand);
            }
            if (r.shouldSwing()) lp.swing(iHand);
            return r;
        });

        JsonObject o = new JsonObject();
        o.addProperty("button", "right");
        o.addProperty("hand", iHand.name());
        o.addProperty("sneak", sneak);
        o.addProperty("entity_id", entityId);
        o.addProperty("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
        o.addProperty("result", res.name());
        o.addProperty("consumes_action", res.consumesAction());
        if (mc.screen != null) {
            o.addProperty("opened_screen", mc.screen.getClass().getSimpleName());
            o.addProperty("opened_title", mc.screen.getTitle() != null ? mc.screen.getTitle().getString() : "");
        }
        return o;
    }

    JsonObject useItem(boolean offHand, String button, boolean sneak, String targetType,
                       Integer x, Integer y, Integer z, Direction dir, Integer entityId,
                       boolean lookAt, int holdTicks) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.gameMode == null) throw new IllegalStateException("GameMode unavailable.");

        String effectiveTarget = targetType;
        if (effectiveTarget == null || effectiveTarget.isBlank()) {
            if (entityId != null) effectiveTarget = "entity";
            else if (x != null && y != null && z != null) effectiveTarget = "block";
            else effectiveTarget = "air";
        }
        boolean leftClick = "left".equalsIgnoreCase(button);

        if ("block".equalsIgnoreCase(effectiveTarget)) {
            return clickBlock(x, y, z, leftClick ? "left" : "right", dir, offHand, sneak, lookAt, holdTicks);
        }

        if ("entity".equalsIgnoreCase(effectiveTarget)) {
            Integer resolvedEntityId = entityId;
            if (resolvedEntityId == null && mc.hitResult instanceof EntityHitResult ehr) {
                resolvedEntityId = ehr.getEntity().getId();
            }
            if (resolvedEntityId == null) {
                throw new IllegalArgumentException("target_type='entity' requires entity_id or looking at an entity.");
            }
            if (leftClick) {
                return attack(resolvedEntityId, null, null, null, dir, sneak, lookAt);
            }
            return interactEntity(resolvedEntityId, offHand, sneak, lookAt);
        }

        // Air use / left-click swing
        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        JsonObject o = new JsonObject();
        o.addProperty("target_type", "air");
        o.addProperty("button", leftClick ? "left" : "right");
        o.addProperty("hand", iHand.name());
        o.addProperty("sneak", sneak);

        if (leftClick) {
            withSneakState(lp, sneak, () -> {
                lp.swing(iHand);
                return null;
            });
            o.addProperty("swung_air", true);
            if (holdTicks > 1) {
                inputHold.setInputs(false, false, false, false, false, sneak, false, true, false, Math.min(holdTicks, 200));
                o.addProperty("hold_ticks", Math.min(holdTicks, 200));
            }
            return o;
        }

        InteractionResult res = withSneakState(lp, sneak, () -> {
            InteractionResult r = mc.gameMode.useItem(lp, iHand);
            if (r.shouldSwing()) lp.swing(iHand);
            return r;
        });
        o.addProperty("result", res.name());
        o.addProperty("consumes_action", res.consumesAction());
        if (holdTicks > 1) {
            inputHold.setInputs(false, false, false, false, false, sneak, false, false, true, Math.min(holdTicks, 200));
            o.addProperty("hold_ticks", Math.min(holdTicks, 200));
        }
        if (mc.screen != null) {
            o.addProperty("opened_screen", mc.screen.getClass().getSimpleName());
            o.addProperty("opened_title", mc.screen.getTitle() != null ? mc.screen.getTitle().getString() : "");
        }
        return o;
    }

    JsonObject attack(Integer entityId, Integer x, Integer y, Integer z, Direction dir, boolean sneak, boolean lookAt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.level == null || mc.gameMode == null) throw new IllegalStateException("Client world unavailable.");

        JsonObject o = new JsonObject();
        o.addProperty("button", "left");
        o.addProperty("sneak", sneak);

        if (entityId != null) {
            Entity e = mc.level.getEntity(entityId);
            if (e == null) throw new IllegalArgumentException("Entity not found: " + entityId);
            if (lookAt) {
                Vec3 c = e.getBoundingBox().getCenter();
                aimAt(lp, c.x, c.y, c.z);
            }
            withSneakState(lp, sneak, () -> {
                mc.gameMode.attack(lp, e);
                lp.swing(InteractionHand.MAIN_HAND);
                return null;
            });
            o.addProperty("attacked_entity_id", entityId);
            o.addProperty("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
            return o;
        }

        if (x != null && y != null && z != null) {
            return clickBlock(x, y, z, "left", dir, false, sneak, lookAt, 1);
        }

        if (mc.hitResult instanceof EntityHitResult ehr) {
            withSneakState(lp, sneak, () -> {
                mc.gameMode.attack(lp, ehr.getEntity());
                lp.swing(InteractionHand.MAIN_HAND);
                return null;
            });
            o.addProperty("attacked_entity_id", ehr.getEntity().getId());
        } else if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            withSneakState(lp, sneak, () -> {
                mc.gameMode.startDestroyBlock(bhr.getBlockPos(), bhr.getDirection());
                lp.swing(InteractionHand.MAIN_HAND);
                return null;
            });
            o.addProperty("hit_block", bhr.getBlockPos().toShortString());
        } else {
            withSneakState(lp, sneak, () -> {
                lp.swing(InteractionHand.MAIN_HAND);
                return null;
            });
            o.addProperty("swung_air", true);
        }
        return o;
    }

    JsonObject openUi(String type, Integer x, Integer y, Integer z, Integer entityId, Direction dir, boolean offHand, boolean sneak) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        String mode = type != null ? type.toLowerCase(Locale.ROOT) : "";
        if (mode.isEmpty()) {
            if (x != null && y != null && z != null) mode = "block";
            else if (entityId != null) mode = "entity";
            else mode = "inventory";
        }

        JsonObject o = new JsonObject();
        o.addProperty("requested_type", mode);
        switch (mode) {
            case "inventory" -> {
                mc.setScreen(new InventoryScreen(lp));
                o.addProperty("opened", mc.screen != null);
                if (mc.screen != null) {
                    o.addProperty("screen_class", mc.screen.getClass().getSimpleName());
                    o.addProperty("title", mc.screen.getTitle() != null ? mc.screen.getTitle().getString() : "");
                }
                return o;
            }
            case "pause" -> {
                mc.setScreen(new PauseScreen(true));
                o.addProperty("opened", mc.screen != null);
                if (mc.screen != null) {
                    o.addProperty("screen_class", mc.screen.getClass().getSimpleName());
                }
                return o;
            }
            case "block" -> {
                return interactBlock(x, y, z, dir, offHand, true, sneak);
            }
            case "entity" -> {
                Integer eid = entityId;
                if (eid == null && mc.hitResult instanceof EntityHitResult ehr) {
                    eid = ehr.getEntity().getId();
                }
                if (eid == null) throw new IllegalArgumentException("entity_id required to open entity UI.");
                return interactEntity(eid, offHand, sneak, true);
            }
            case "item" -> {
                return useItem(offHand, "right", sneak, "air", null, null, null, dir, null, false, 0);
            }
            default -> throw new IllegalArgumentException("Unsupported UI type: " + mode + " (use inventory, pause, block, entity, or item)");
        }
    }

    JsonObject dropItem(boolean all) {
        LocalPlayer lp = requireClientPlayer();
        boolean dropped = lp.drop(all);
        JsonObject o = new JsonObject();
        o.addProperty("dropped", dropped);
        o.addProperty("all", all);
        return o;
    }

    // --- UI Inspection & Control ---

    JsonObject getUiInfo(boolean includeEmptySlots) {
        Minecraft mc = Minecraft.getInstance();
        Screen screen = mc.screen;

        JsonObject out = new JsonObject();
        out.addProperty("has_screen", screen != null);
        out.addProperty("gui_scale", mc.getWindow().getGuiScale());
        out.addProperty("gui_width", mc.getWindow().getGuiScaledWidth());
        out.addProperty("gui_height", mc.getWindow().getGuiScaledHeight());

        double mouseX = mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / Math.max(1, mc.getWindow().getScreenWidth());
        double mouseY = mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / Math.max(1, mc.getWindow().getScreenHeight());
        out.addProperty("mouse_x", McCommonGameBridge.round2(mouseX));
        out.addProperty("mouse_y", McCommonGameBridge.round2(mouseY));

        if (screen == null) return out;

        out.addProperty("screen_class", screen.getClass().getName());
        out.addProperty("screen_simple_name", screen.getClass().getSimpleName());
        out.addProperty("title", screen.getTitle() != null ? screen.getTitle().getString() : "");
        out.addProperty("width", screen.width);
        out.addProperty("height", screen.height);

        JsonArray uiFluidTanks = new JsonArray();
        JsonArray uiProgressBars = new JsonArray();

        List<UiFrameworkScanner.IndexedWidget> widgets = UiFrameworkScanner.collectAll(screen, bridge, shim, uiFluidTanks, uiProgressBars);
        JsonArray wArr = new JsonArray();
        for (UiFrameworkScanner.IndexedWidget w : widgets) {
            JsonObject wo = new JsonObject();
            wo.addProperty("index", w.index());
            wo.addProperty("framework", w.framework());
            wo.addProperty("type", w.type());
            if (w.id() != null && !w.id().isEmpty()) wo.addProperty("id", w.id());
            Object backing = w.listener() != null ? w.listener() : w.customWidget();
            wo.addProperty("class", backing != null ? backing.getClass().getSimpleName() : w.framework());
            wo.addProperty("text", w.text());
            wo.addProperty("x", w.x());
            wo.addProperty("y", w.y());
            wo.addProperty("width", w.width());
            wo.addProperty("height", w.height());
            wo.addProperty("center_x", w.x() + w.width() / 2.0);
            wo.addProperty("center_y", w.y() + w.height() / 2.0);
            wo.addProperty("active", w.active());
            wo.addProperty("visible", w.visible());
            wo.addProperty("focused", w.focused());
            if (w.listener() instanceof EditBox eb) {
                wo.addProperty("value", eb.getValue());
            }
            if (w.tooltips() != null && !w.tooltips().isEmpty()) {
                JsonArray tt = new JsonArray();
                for (String line : w.tooltips()) tt.add(line);
                wo.add("tooltips", tt);
            }
            wArr.add(wo);
        }
        out.addProperty("widget_count", wArr.size());
        out.add("widgets", wArr);

        if (uiFluidTanks.size() > 0) out.add("ui_fluid_tanks", uiFluidTanks);
        if (uiProgressBars.size() > 0) out.add("ui_progress_bars", uiProgressBars);

        if (screen instanceof AbstractContainerScreen<?> cs) {
            AbstractContainerMenu menu = cs.getMenu();
            int[] bounds = shim.getContainerScreenBounds(cs);
            int leftPos = bounds[0], topPos = bounds[1], imgW = bounds[2], imgH = bounds[3];

            JsonObject cont = new JsonObject();
            cont.addProperty("menu_class", menu.getClass().getName());
            cont.addProperty("container_id", menu.containerId);
            cont.addProperty("left_pos", leftPos);
            cont.addProperty("top_pos", topPos);
            cont.addProperty("image_width", imgW);
            cont.addProperty("image_height", imgH);
            cont.add("carried", bridge.serializeItemStack(menu.getCarried(), mc.player, mc.level, false, false));

            Slot hovered = shim.getHoveredSlot(cs);
            if (hovered != null) cont.addProperty("hovered_slot_index", hovered.index);

            // Synced ContainerData / DataSlots (burn time, furnace progress, energy/temp integers, etc.)
            if (menu instanceof AbstractContainerMenuAccessor menuAcc) {
                List<DataSlot> dataSlots = menuAcc.mcmcp$getDataSlots();
                if (dataSlots != null && !dataSlots.isEmpty()) {
                    JsonArray dsArr = new JsonArray();
                    for (DataSlot ds : dataSlots) {
                        dsArr.add(ds.get());
                    }
                    cont.add("data_slots", dsArr);
                }
            }

            // Slot classification & distribution summary
            Map<String, int[]> groupStats = new LinkedHashMap<>(); // [total, occupied]
            JsonArray slotsArr = new JsonArray();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot s = menu.slots.get(i);
                JsonObject customFluid = UiFrameworkScanner.extractCustomFluidSlot(s);
                boolean hasFluid = customFluid != null && customFluid.has("amount_mb") && customFluid.get("amount_mb").getAsLong() > 0;
                String group = customFluid != null ? "fluid_slot" : classifySlot(s);
                int[] counts = groupStats.computeIfAbsent(group, k -> new int[2]);
                counts[0]++;
                if (s.hasItem() || hasFluid) counts[1]++;

                if (!includeEmptySlots && !s.hasItem() && customFluid == null) continue;
                JsonObject so = new JsonObject();
                so.addProperty("slot_index", i);
                so.addProperty("group", group);
                so.addProperty("slot_class", s.getClass().getSimpleName());
                so.addProperty("container_slot", s.getContainerSlot());
                so.addProperty("x", s.x);
                so.addProperty("y", s.y);
                so.addProperty("screen_x", leftPos + s.x + 8);
                so.addProperty("screen_y", topPos + s.y + 8);
                so.addProperty("active", s.isActive());
                so.addProperty("has_item", s.hasItem());
                if (s.hasItem()) {
                    so.add("item", bridge.serializeItemStack(s.getItem(), mc.player, mc.level, false, false));
                }
                if (customFluid != null) {
                    so.add("fluid", customFluid);
                }
                slotsArr.add(so);
            }

            JsonObject groupsObj = new JsonObject();
            for (Map.Entry<String, int[]> entry : groupStats.entrySet()) {
                JsonObject go = new JsonObject();
                go.addProperty("total", entry.getValue()[0]);
                go.addProperty("occupied", entry.getValue()[1]);
                groupsObj.add(entry.getKey(), go);
            }
            cont.add("slot_groups", groupsObj);
            cont.addProperty("total_slots", menu.slots.size());
            cont.add("slots", slotsArr);

            // Auto-probe backing BlockEntity for Energy, Fluid Tanks, Chemical/Gas Tanks, and Telemetry
            Level probeLevel = bridge.getServerLevelObject() instanceof Level sl ? sl : mc.level;
            BlockEntity backingBe = TechCapabilityProbe.findBlockEntityFromUi(screen, menu, probeLevel);
            if (backingBe != null && probeLevel != null) {
                JsonObject machineData = TechCapabilityProbe.probeBlockEntity(
                        bridge, probeLevel, backingBe.getBlockPos(), backingBe, null, mc.player);
                if (machineData.size() > 0) {
                    machineData.addProperty("block_entity_class", backingBe.getClass().getSimpleName());
                    machineData.addProperty("x", backingBe.getBlockPos().getX());
                    machineData.addProperty("y", backingBe.getBlockPos().getY());
                    machineData.addProperty("z", backingBe.getBlockPos().getZ());
                    cont.add("machine", machineData);
                }
            }

            out.add("container", cont);
        }
        return out;
    }

    private static String classifySlot(Slot s) {
        if (s.container instanceof Inventory) {
            int cs = s.getContainerSlot();
            if (cs >= 0 && cs < 9) return "player_hotbar";
            if (cs >= 9 && cs < 36) return "player_inventory";
            if (cs >= 36 && cs < 40) return "player_armor";
            if (cs == 40) return "player_offhand";
            return "player_other";
        }
        String cls = s.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("result") || cls.contains("output")) return "machine_output";
        if (cls.contains("fuel")) return "machine_fuel";
        if (cls.contains("upgrade") || cls.contains("augment")) return "machine_upgrade";
        if (cls.contains("phantom") || cls.contains("filter") || cls.contains("ghost")) return "filter_or_ghost";
        if (cls.contains("input") || cls.contains("craft")) return "machine_input";
        return "container";
    }

    private List<UiFrameworkScanner.IndexedWidget> collectScreenWidgets(Screen screen, JsonArray uiFluidTanks, JsonArray uiProgressBars) {
        return UiFrameworkScanner.collectAll(screen, bridge, shim, uiFluidTanks, uiProgressBars);
    }

    private void syncMousePosition(double guiX, double guiY) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.mouseHandler == null || mc.getWindow() == null) return;
        if (mc.mouseHandler instanceof MouseHandlerAccessor acc) {
            double rawX = guiX * mc.getWindow().getScreenWidth() / Math.max(1.0, mc.getWindow().getGuiScaledWidth());
            double rawY = guiY * mc.getWindow().getScreenHeight() / Math.max(1.0, mc.getWindow().getGuiScaledHeight());
            acc.mcmcp$setXpos(rawX);
            acc.mcmcp$setYpos(rawY);
        }
    }

    private record ResolvedTarget(double x, double y, String desc, UiFrameworkScanner.IndexedWidget widget, Slot slot) {}

    private ResolvedTarget resolveUiTarget(Screen screen, Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText) {
        if (slotIndex != null) {
            if (!(screen instanceof AbstractContainerScreen<?> cs)) {
                throw new IllegalArgumentException("slot_index requires an open AbstractContainerScreen.");
            }
            AbstractContainerMenu menu = cs.getMenu();
            if (slotIndex < 0 || slotIndex >= menu.slots.size()) {
                throw new IllegalArgumentException("slot_index out of range: " + slotIndex + " (count=" + menu.slots.size() + ")");
            }
            Slot slot = menu.slots.get(slotIndex);
            int[] bounds = shim.getContainerScreenBounds(cs);
            double sx = bounds[0] + slot.x + 8.0;
            double sy = bounds[1] + slot.y + 8.0;
            return new ResolvedTarget(sx, sy, "slot[" + slotIndex + "]", null, slot);
        }

        if (widgetIndex != null || (widgetText != null && !widgetText.isBlank())) {
            List<UiFrameworkScanner.IndexedWidget> widgets = collectScreenWidgets(screen, null, null);
            UiFrameworkScanner.IndexedWidget chosen = null;
            if (widgetIndex != null) {
                if (widgetIndex < 0 || widgetIndex >= widgets.size()) {
                    throw new IllegalArgumentException("widget_index out of range: " + widgetIndex + " (count=" + widgets.size() + ")");
                }
                chosen = widgets.get(widgetIndex);
            } else {
                String needle = widgetText.toLowerCase(Locale.ROOT);
                for (UiFrameworkScanner.IndexedWidget w : widgets) {
                    if (!w.visible()) continue;
                    boolean matched = w.text().toLowerCase(Locale.ROOT).contains(needle)
                            || w.id().toLowerCase(Locale.ROOT).contains(needle);
                    if (!matched && w.tooltips() != null) {
                        for (String line : w.tooltips()) {
                            if (line.toLowerCase(Locale.ROOT).contains(needle)) {
                                matched = true;
                                break;
                            }
                        }
                    }
                    if (matched) {
                        chosen = w;
                        break;
                    }
                }
                if (chosen == null) throw new IllegalArgumentException("No visible widget matching text: " + widgetText);
            }
            double cx = chosen.x() + chosen.width() / 2.0;
            double cy = chosen.y() + chosen.height() / 2.0;
            return new ResolvedTarget(cx, cy, chosen.type() + "[" + chosen.index() + "] '" + chosen.text() + "'", chosen, null);
        }

        if (x != null && y != null) {
            Slot hitSlot = null;
            if (screen instanceof AbstractContainerScreen<?> cs) {
                int[] bounds = shim.getContainerScreenBounds(cs);
                for (Slot s : cs.getMenu().slots) {
                    double sx = bounds[0] + s.x;
                    double sy = bounds[1] + s.y;
                    if (x >= sx - 1 && x <= sx + 17 && y >= sy - 1 && y <= sy + 17) {
                        hitSlot = s;
                        break;
                    }
                }
            }
            return new ResolvedTarget(x, y, "coords(" + McCommonGameBridge.round2(x) + "," + McCommonGameBridge.round2(y) + ")", null, hitSlot);
        }

        throw new IllegalArgumentException("Provide (x, y), slot_index, widget_index, or widget_text.");
    }

    JsonObject uiHover(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText) {
        Minecraft mc = Minecraft.getInstance();
        Screen screen = requireOpenScreen();
        ResolvedTarget target = resolveUiTarget(screen, x, y, widgetIndex, slotIndex, widgetText);

        syncMousePosition(target.x(), target.y());
        screen.mouseMoved(target.x(), target.y());

        JsonArray tooltips = new JsonArray();
        if (target.slot() != null) {
            if (target.slot().hasItem()) {
                JsonObject itemObj = bridge.serializeItemStack(target.slot().getItem(), mc.player, mc.level, true, false);
                if (itemObj.has("tooltips")) {
                    itemObj.getAsJsonArray("tooltips").forEach(tooltips::add);
                }
            } else {
                JsonObject cf = UiFrameworkScanner.extractCustomFluidSlot(target.slot());
                if (cf != null) {
                    tooltips.add(cf.get("fluid_id").getAsString() + ": " + cf.get("amount_mb").getAsLong()
                            + (cf.has("capacity_mb") ? "/" + cf.get("capacity_mb").getAsLong() : "") + " mB");
                }
            }
        }
        if (target.widget() != null && target.widget().tooltips() != null) {
            for (String line : target.widget().tooltips()) tooltips.add(line);
        }
        if (tooltips.size() == 0) {
            List<UiFrameworkScanner.IndexedWidget> all = collectScreenWidgets(screen, null, null);
            for (UiFrameworkScanner.IndexedWidget w : all) {
                if (w.visible() && target.x() >= w.x() && target.x() <= w.x() + w.width()
                        && target.y() >= w.y() && target.y() <= w.y() + w.height()) {
                    if (w.tooltips() != null && !w.tooltips().isEmpty()) {
                        for (String line : w.tooltips()) tooltips.add(line);
                        break;
                    } else if (!w.text().isEmpty()) {
                        tooltips.add(w.text());
                    }
                }
            }
        }

        JsonObject o = new JsonObject();
        o.addProperty("hovered", true);
        o.addProperty("target", target.desc());
        o.addProperty("x", McCommonGameBridge.round2(target.x()));
        o.addProperty("y", McCommonGameBridge.round2(target.y()));
        if (target.slot() != null) {
            o.addProperty("slot_index", target.slot().index);
            if (target.slot().hasItem()) {
                o.add("item", bridge.serializeItemStack(target.slot().getItem(), mc.player, mc.level, false, false));
            } else {
                JsonObject cf = UiFrameworkScanner.extractCustomFluidSlot(target.slot());
                if (cf != null) o.add("fluid", cf);
            }
        }
        o.add("tooltips", tooltips);
        return o;
    }

    JsonObject uiDrag(Double fromX, Double fromY, Double toX, Double toY,
                      Integer fromSlot, Integer toSlot, int button, int steps) {
        Screen screen = requireOpenScreen();
        ResolvedTarget start = resolveUiTarget(screen, fromX, fromY, null, fromSlot, null);
        ResolvedTarget end = resolveUiTarget(screen, toX, toY, null, toSlot, null);
        int clampedSteps = Math.max(1, Math.min(steps, 40));

        syncMousePosition(start.x(), start.y());
        screen.mouseMoved(start.x(), start.y());
        boolean clicked = screen.mouseClicked(start.x(), start.y(), button);

        double prevX = start.x();
        double prevY = start.y();
        boolean dragged = false;
        for (int i = 1; i <= clampedSteps; i++) {
            double t = (double) i / clampedSteps;
            double curX = start.x() + (end.x() - start.x()) * t;
            double curY = start.y() + (end.y() - start.y()) * t;
            syncMousePosition(curX, curY);
            dragged = screen.mouseDragged(curX, curY, button, curX - prevX, curY - prevY) || dragged;
            prevX = curX;
            prevY = curY;
        }
        boolean released = screen.mouseReleased(end.x(), end.y(), button);

        JsonObject o = new JsonObject();
        o.addProperty("dragged", true);
        o.addProperty("from", start.desc());
        o.addProperty("to", end.desc());
        o.addProperty("from_x", McCommonGameBridge.round2(start.x()));
        o.addProperty("from_y", McCommonGameBridge.round2(start.y()));
        o.addProperty("to_x", McCommonGameBridge.round2(end.x()));
        o.addProperty("to_y", McCommonGameBridge.round2(end.y()));
        o.addProperty("button", button);
        o.addProperty("steps", clampedSteps);
        o.addProperty("clicked_handled", clicked);
        o.addProperty("drag_handled", dragged);
        o.addProperty("released_handled", released);
        return o;
    }

    JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText,
                       int button, boolean doubleClick, boolean shift, boolean ctrl, boolean alt) {
        Screen screen = requireOpenScreen();
        ResolvedTarget target = resolveUiTarget(screen, x, y, widgetIndex, slotIndex, widgetText);
        double clickX = target.x();
        double clickY = target.y();

        boolean handled = UiInputModifiers.withModifiers(shift, ctrl, alt, () -> {
            syncMousePosition(clickX, clickY);
            screen.mouseMoved(clickX, clickY);
            boolean h = screen.mouseClicked(clickX, clickY, button);
            screen.mouseReleased(clickX, clickY, button);
            if (doubleClick) {
                h = screen.mouseClicked(clickX, clickY, button) || h;
                screen.mouseReleased(clickX, clickY, button);
            }
            return h;
        });

        JsonObject o = new JsonObject();
        o.addProperty("clicked", true);
        o.addProperty("handled", handled);
        o.addProperty("target", target.desc());
        o.addProperty("x", McCommonGameBridge.round2(clickX));
        o.addProperty("y", McCommonGameBridge.round2(clickY));
        o.addProperty("button", button);
        if (shift) o.addProperty("shift", true);
        if (ctrl) o.addProperty("ctrl", true);
        if (alt) o.addProperty("alt", true);
        Screen after = Minecraft.getInstance().screen;
        o.addProperty("screen_after", after != null ? after.getClass().getSimpleName() : "none");
        return o;
    }

    JsonObject uiClickSlot(int slotIndex, String clickType, int button) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.gameMode == null) throw new IllegalStateException("GameMode unavailable.");
        AbstractContainerMenu menu = lp.containerMenu;
        if (menu == null) throw new IllegalStateException("No open container menu.");

        ClickType ct;
        try {
            ct = ClickType.valueOf(clickType.toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid click_type: " + clickType);
        }

        mc.gameMode.handleInventoryMouseClick(menu.containerId, slotIndex, button, ct, lp);
        JsonObject o = new JsonObject();
        o.addProperty("clicked_slot", slotIndex);
        o.addProperty("click_type", ct.name());
        o.addProperty("button", button);
        o.add("carried_after", bridge.serializeItemStack(menu.getCarried(), lp, mc.level, false, false));
        return o;
    }

    JsonObject uiTypeText(String text, Integer widgetIndex, boolean clearFirst, boolean submit) {
        Screen screen = requireOpenScreen();
        EditBox targetBox = null;
        List<UiFrameworkScanner.IndexedWidget> widgets = collectScreenWidgets(screen, null, null);

        if (widgetIndex != null) {
            if (widgetIndex < 0 || widgetIndex >= widgets.size()) {
                throw new IllegalArgumentException("widget_index out of range: " + widgetIndex);
            }
            UiFrameworkScanner.IndexedWidget w = widgets.get(widgetIndex);
            if (w.listener() instanceof EditBox eb) targetBox = eb;
            double cx = w.x() + w.width() / 2.0;
            double cy = w.y() + w.height() / 2.0;
            syncMousePosition(cx, cy);
            screen.mouseMoved(cx, cy);
            screen.mouseClicked(cx, cy, 0);
            screen.mouseReleased(cx, cy, 0);
            if (w.listener() != null) screen.setFocused(w.listener());
        } else {
            GuiEventListener focused = screen.getFocused();
            if (focused instanceof EditBox eb) {
                targetBox = eb;
            } else {
                for (UiFrameworkScanner.IndexedWidget w : widgets) {
                    if (w.listener() instanceof EditBox eb && eb.visible && eb.isFocused()) {
                        targetBox = eb;
                        break;
                    }
                }
            }
        }

        if (targetBox != null) {
            targetBox.setFocused(true);
            screen.setFocused(targetBox);
            if (clearFirst) targetBox.setValue("");
            for (char ch : text.toCharArray()) {
                if (!targetBox.charTyped(ch, 0)) screen.charTyped(ch, 0);
            }
        } else {
            if (clearFirst) {
                UiInputModifiers.withModifiers(false, true, false, () -> {
                    screen.keyPressed(65, 0, 2);
                    return null;
                });
                screen.keyPressed(259, 0, 0);
            }
            for (char ch : text.toCharArray()) {
                screen.charTyped(ch, 0);
            }
        }

        if (submit) {
            screen.keyPressed(257, 0, 0);
            screen.keyReleased(257, 0, 0);
        }

        JsonObject o = new JsonObject();
        o.addProperty("typed", text);
        if (targetBox != null) o.addProperty("value_after", targetBox.getValue());
        return o;
    }

    JsonObject uiKeyPress(int code, int mods) {
        Screen screen = requireOpenScreen();
        boolean shift = (mods & 1) != 0;
        boolean ctrl = (mods & 2) != 0;
        boolean alt = (mods & 4) != 0;
        boolean pressed = UiInputModifiers.withModifiers(shift, ctrl, alt, () -> {
            boolean p = screen.keyPressed(code, 0, mods);
            screen.keyReleased(code, 0, mods);
            return p;
        });
        JsonObject o = new JsonObject();
        o.addProperty("key_code", code);
        o.addProperty("modifiers", mods);
        o.addProperty("handled", pressed);
        Screen after = Minecraft.getInstance().screen;
        o.addProperty("screen_after", after != null ? after.getClass().getSimpleName() : "none");
        return o;
    }

    JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY, boolean shift, boolean ctrl, boolean alt) {
        Screen screen = requireOpenScreen();
        double sx = x != null ? x : screen.width / 2.0;
        double sy = y != null ? y : screen.height / 2.0;
        boolean handled = UiInputModifiers.withModifiers(shift, ctrl, alt, () -> {
            syncMousePosition(sx, sy);
            screen.mouseMoved(sx, sy);
            return shim.dispatchMouseScrolled(screen, sx, sy, deltaX, deltaY);
        });
        JsonObject o = new JsonObject();
        o.addProperty("scrolled", true);
        o.addProperty("handled", handled);
        o.addProperty("x", McCommonGameBridge.round2(sx));
        o.addProperty("y", McCommonGameBridge.round2(sy));
        o.addProperty("delta_x", deltaX);
        o.addProperty("delta_y", deltaY);
        if (shift) o.addProperty("shift", true);
        if (ctrl) o.addProperty("ctrl", true);
        if (alt) o.addProperty("alt", true);
        return o;
    }

    JsonObject uiClose() {
        Minecraft mc = Minecraft.getInstance();
        String prev = mc.screen != null ? mc.screen.getClass().getSimpleName() : "none";
        if (mc.player != null && mc.screen instanceof AbstractContainerScreen<?>) {
            mc.player.closeContainer();
        } else {
            mc.setScreen(null);
        }
        JsonObject o = new JsonObject();
        o.addProperty("closed_screen", prev);
        o.addProperty("screen_after", mc.screen != null ? mc.screen.getClass().getSimpleName() : "none");
        return o;
    }

    private LocalPlayer requireClientPlayer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) throw new IllegalStateException("No local player in world.");
        return mc.player;
    }

    private Screen requireOpenScreen() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.screen == null) throw new IllegalStateException("No UI screen is currently open.");
        return mc.screen;
    }
}
