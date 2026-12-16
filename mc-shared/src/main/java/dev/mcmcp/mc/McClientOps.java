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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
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
        o.addProperty("sent", true);
        o.addProperty("command", cmd);
        return o;
    }

    JsonObject sendChat(String message) {
        LocalPlayer lp = requireClientPlayer();
        lp.connection.sendChat(message);
        JsonObject o = new JsonObject();
        o.addProperty("sent", true);
        o.addProperty("message", message);
        return o;
    }

    JsonObject playerLook(Double yaw, Double pitch, Double targetX, Double targetY, Double targetZ) {
        LocalPlayer lp = requireClientPlayer();
        float finalYaw = lp.getYRot();
        float finalPitch = lp.getXRot();

        if (targetX != null && targetY != null && targetZ != null) {
            Vec3 eye = lp.getEyePosition();
            double dx = targetX - eye.x;
            double dy = targetY - eye.y;
            double dz = targetZ - eye.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            finalYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            finalPitch = (float) Math.max(-90.0, Math.min(90.0, -Math.toDegrees(Math.atan2(dy, horiz))));
        } else {
            if (yaw != null) finalYaw = yaw.floatValue();
            if (pitch != null) finalPitch = (float) Math.max(-90.0, Math.min(90.0, pitch));
        }

        lp.setYRot(finalYaw);
        lp.setXRot(finalPitch);
        lp.setYHeadRot(finalYaw);

        JsonObject o = new JsonObject();
        o.addProperty("yaw", McCommonGameBridge.round2(finalYaw));
        o.addProperty("pitch", McCommonGameBridge.round2(finalPitch));
        return o;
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

    JsonObject interactBlock(int x, int y, int z, Direction dir, boolean offHand, boolean lookAt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        MultiPlayerGameMode gm = mc.gameMode;
        if (gm == null) throw new IllegalStateException("GameMode unavailable.");

        BlockPos pos = new BlockPos(x, y, z);
        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;

        if (lookAt) {
            Vec3 eye = lp.getEyePosition();
            double dx = (x + 0.5) - eye.x;
            double dy = (y + 0.5) - eye.y;
            double dz = (z + 0.5) - eye.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            lp.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
            lp.setXRot((float) Math.max(-90.0, Math.min(90.0, -Math.toDegrees(Math.atan2(dy, horiz)))));
        }

        Vec3 hitVec = new Vec3(
                x + 0.5 + dir.getStepX() * 0.5,
                y + 0.5 + dir.getStepY() * 0.5,
                z + 0.5 + dir.getStepZ() * 0.5);
        BlockHitResult bhr = new BlockHitResult(hitVec, dir, pos, false);
        InteractionResult res = gm.useItemOn(lp, iHand, bhr);
        if (res.shouldSwing()) lp.swing(iHand);

        JsonObject o = new JsonObject();
        o.addProperty("result", res.name());
        o.addProperty("consumes_action", res.consumesAction());
        if (mc.screen != null) {
            o.addProperty("opened_screen", mc.screen.getClass().getSimpleName());
        }
        return o;
    }

    JsonObject interactEntity(int entityId, boolean offHand) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.level == null || mc.gameMode == null) throw new IllegalStateException("Client world unavailable.");
        Entity entity = mc.level.getEntity(entityId);
        if (entity == null) throw new IllegalArgumentException("Entity not found: " + entityId);

        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        InteractionResult res = mc.gameMode.interact(lp, entity, iHand);
        if (res.shouldSwing()) lp.swing(iHand);

        JsonObject o = new JsonObject();
        o.addProperty("entity_id", entityId);
        o.addProperty("result", res.name());
        return o;
    }

    JsonObject useItem(boolean offHand) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.gameMode == null) throw new IllegalStateException("GameMode unavailable.");
        InteractionHand iHand = offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        InteractionResult res = mc.gameMode.useItem(lp, iHand);
        if (res.shouldSwing()) lp.swing(iHand);

        JsonObject o = new JsonObject();
        o.addProperty("hand", iHand.name());
        o.addProperty("result", res.name());
        return o;
    }

    JsonObject attack(Integer entityId) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer lp = requireClientPlayer();
        if (mc.level == null || mc.gameMode == null) throw new IllegalStateException("Client world unavailable.");

        JsonObject o = new JsonObject();
        if (entityId != null) {
            Entity e = mc.level.getEntity(entityId);
            if (e == null) throw new IllegalArgumentException("Entity not found: " + entityId);
            mc.gameMode.attack(lp, e);
            lp.swing(InteractionHand.MAIN_HAND);
            o.addProperty("attacked_entity_id", entityId);
            return o;
        }

        if (mc.hitResult instanceof EntityHitResult ehr) {
            mc.gameMode.attack(lp, ehr.getEntity());
            lp.swing(InteractionHand.MAIN_HAND);
            o.addProperty("attacked_entity_id", ehr.getEntity().getId());
        } else if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            mc.gameMode.startDestroyBlock(bhr.getBlockPos(), bhr.getDirection());
            lp.swing(InteractionHand.MAIN_HAND);
            o.addProperty("hit_block", bhr.getBlockPos().toShortString());
        } else {
            lp.swing(InteractionHand.MAIN_HAND);
            o.addProperty("swung_air", true);
        }
        return o;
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

    private record IndexedWidget(int index, GuiEventListener listener, Object customWidget, String framework,
                                 String type, String id, String text,
                                 int x, int y, int width, int height,
                                 boolean active, boolean visible, boolean focused,
                                 List<String> tooltips) {}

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

        List<IndexedWidget> widgets = collectScreenWidgets(screen, uiFluidTanks, uiProgressBars);
        JsonArray wArr = new JsonArray();
        for (IndexedWidget w : widgets) {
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

        if (!uiFluidTanks.isEmpty()) out.add("ui_fluid_tanks", uiFluidTanks);
        if (!uiProgressBars.isEmpty()) out.add("ui_progress_bars", uiProgressBars);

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
                String group = classifySlot(s);
                int[] counts = groupStats.computeIfAbsent(group, k -> new int[2]);
                counts[0]++;
                if (s.hasItem()) counts[1]++;

                if (!includeEmptySlots && !s.hasItem()) continue;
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

    private List<IndexedWidget> collectScreenWidgets(Screen screen, JsonArray uiFluidTanks, JsonArray uiProgressBars) {
        List<IndexedWidget> list = new ArrayList<>();
        collectWidgetsRecursive(screen, screen.getFocused(), list, 0);
        collectLdLibWidgets(screen, list, uiFluidTanks, uiProgressBars);
        collectFtbLibraryWidgets(screen, list);
        collectThermalElements(screen, list);
        return list;
    }

    private void collectWidgetsRecursive(ContainerEventHandler container, GuiEventListener focused, List<IndexedWidget> out, int depth) {
        if (depth > 6) return;
        for (GuiEventListener child : container.children()) {
            if (child instanceof AbstractWidget aw) {
                String clsName = aw.getClass().getName();
                String cls = aw.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                String framework = clsName.contains("mekanism") ? "mekanism"
                        : clsName.contains("appeng") ? "ae2"
                        : "vanilla";
                String type = (aw instanceof EditBox) ? "edit_box"
                        : cls.contains("gauge") || cls.contains("fluid") || cls.contains("chemical") || cls.contains("gas") ? "gauge"
                        : cls.contains("energy") || cls.contains("power") ? "energy_bar"
                        : cls.contains("progress") ? "progress"
                        : cls.contains("tab") ? "tab"
                        : cls.contains("button") ? "button"
                        : cls.contains("checkbox") ? "checkbox"
                        : cls.contains("slider") ? "slider"
                        : "widget";
                String text = aw.getMessage() != null ? aw.getMessage().getString() : "";
                if (aw instanceof EditBox eb && text.isEmpty()) text = eb.getValue();
                out.add(new IndexedWidget(
                        out.size(), aw, null, framework, type, "", text,
                        aw.getX(), aw.getY(), aw.getWidth(), aw.getHeight(),
                        aw.active, aw.visible, aw == focused || aw.isFocused(),
                        List.of()));
            }
            if (child instanceof ContainerEventHandler sub && !(child instanceof AbstractWidget)) {
                collectWidgetsRecursive(sub, focused, out, depth + 1);
            }
        }
    }

    /**
     * Collects LDLib / ModularUI widgets (used by GTCEu Modern and many modern tech mods),
     * including TankWidget fluid bars (with screen coordinates!) and ProgressWidget bars.
     */
    private void collectLdLibWidgets(Screen screen, List<IndexedWidget> out, JsonArray uiFluidTanks, JsonArray uiProgressBars) {
        if (!screen.getClass().getName().contains("lowdraglib")) return;
        Object mui = ReflectUtil.getField(screen, "modularUI");
        if (mui == null) return;
        Object flat = ReflectUtil.invoke(mui, "getFlatVisibleWidgetCollection");
        if (!(flat instanceof Iterable<?> widgets)) return;

        for (Object w : widgets) {
            if (w == null || out.size() > 300) break;
            int x = ReflectUtil.asInt(ReflectUtil.invoke(w, "getPositionX"), 0);
            int y = ReflectUtil.asInt(ReflectUtil.invoke(w, "getPositionY"), 0);
            int width = ReflectUtil.asInt(ReflectUtil.invoke(w, "getSizeWidth"), 0);
            int height = ReflectUtil.asInt(ReflectUtil.invoke(w, "getSizeHeight"), 0);
            if (width <= 0 || height <= 0) continue;

            boolean visible = ReflectUtil.asBoolean(ReflectUtil.invoke(w, "isVisible"), true);
            boolean active = ReflectUtil.asBoolean(ReflectUtil.invoke(w, "isActive"), true);
            String id = ReflectUtil.asString(ReflectUtil.invoke(w, "getId"));
            String simple = w.getClass().getSimpleName();
            String simpleLc = simple.toLowerCase(Locale.ROOT);

            List<String> tips = extractComponentList(ReflectUtil.invoke(w, "getFullTooltipTexts"));
            if (tips.isEmpty()) tips = extractComponentList(ReflectUtil.invoke(w, "getTooltipTexts"));

            String text = "";
            if (simpleLc.contains("textfield")) {
                Object cur = ReflectUtil.invoke(w, "getCurrentString");
                if (cur != null) text = cur.toString();
            } else if (simpleLc.contains("label")) {
                Object val = ReflectUtil.getField(w, "lastTextValue");
                if (val != null) text = val.toString();
            } else if (!tips.isEmpty()) {
                text = tips.get(0);
            }

            // TankWidget -> extract into ui_fluid_tanks WITH screen coordinates
            if (simpleLc.contains("tank") && uiFluidTanks != null) {
                Object fs = ReflectUtil.invoke(w, "getLastFluidInTank");
                if (fs == null) fs = ReflectUtil.invoke(w, "getFluid");
                int cap = ReflectUtil.asInt(ReflectUtil.invoke(w, "getLastTankCapacity"), 0);
                JsonObject to = TechCapabilityProbe.serializeFluidStack(uiFluidTanks.size(), fs, cap);
                to.addProperty("framework", "ldlib");
                if (id != null && !id.isEmpty()) to.addProperty("widget_id", id);
                to.addProperty("x", x);
                to.addProperty("y", y);
                to.addProperty("width", width);
                to.addProperty("height", height);
                to.addProperty("center_x", x + width / 2.0);
                to.addProperty("center_y", y + height / 2.0);
                if (!tips.isEmpty()) {
                    JsonArray tt = new JsonArray();
                    tips.forEach(tt::add);
                    to.add("tooltips", tt);
                }
                uiFluidTanks.add(to);
            }

            // ProgressWidget -> extract live progress value
            if (simpleLc.contains("progress") && uiProgressBars != null) {
                double prog = -1.0;
                Object supplier = ReflectUtil.getField(w, "progressSupplier");
                if (supplier instanceof java.util.function.DoubleSupplier ds) {
                    try {
                        prog = ds.getAsDouble();
                    } catch (Throwable ignored) {
                    }
                }
                if (prog < 0) {
                    Object last = ReflectUtil.getField(w, "lastProgressValue");
                    if (last instanceof Number n) prog = n.doubleValue();
                }
                JsonObject po = new JsonObject();
                if (id != null && !id.isEmpty()) po.addProperty("widget_id", id);
                po.addProperty("progress", McCommonGameBridge.round3(Math.max(0.0, prog)));
                po.addProperty("x", x);
                po.addProperty("y", y);
                po.addProperty("width", width);
                po.addProperty("height", height);
                uiProgressBars.add(po);
            }

            // Skip plain SlotWidget duplicates unless interactive/named, keep buttons/tanks/textfields/tabs/switches
            if (!simpleLc.equals("widgetgroup") && !simpleLc.equals("imagewidget")) {
                String type = simpleLc.contains("tank") ? "fluid_tank"
                        : simpleLc.contains("button") || simpleLc.contains("switch") ? "button"
                        : simpleLc.contains("textfield") ? "edit_box"
                        : simpleLc.contains("progress") ? "progress"
                        : simpleLc.contains("label") ? "label"
                        : simpleLc.contains("slot") ? "slot_widget"
                        : simple;
                out.add(new IndexedWidget(
                        out.size(), null, w, "ldlib", type, id != null ? id : "", text,
                        x, y, width, height, active, visible, false, tips));
            }
        }
    }

    /**
     * Collects CoFH / Thermal Series ElementBase widgets on ContainerScreenCoFH.
     */
    private void collectThermalElements(Screen screen, List<IndexedWidget> out) {
        if (!screen.getClass().getName().contains("cofh")) return;
        int leftPos = 0, topPos = 0;
        if (screen instanceof AbstractContainerScreen<?>) {
            int[] bounds = shim.getContainerScreenBounds(screen);
            leftPos = bounds[0];
            topPos = bounds[1];
        }
        Object elements = ReflectUtil.getField(screen, "elements");
        if (!(elements instanceof Iterable<?> iter)) return;
        for (Object el : iter) {
            if (el == null || out.size() > 300) break;
            int ex = leftPos + ReflectUtil.asInt(ReflectUtil.invoke(el, "posX"), 0);
            int ey = topPos + ReflectUtil.asInt(ReflectUtil.invoke(el, "posY"), 0);
            int ew = ReflectUtil.asInt(ReflectUtil.invoke(el, "width"), 0);
            int eh = ReflectUtil.asInt(ReflectUtil.invoke(el, "height"), 0);
            boolean vis = ReflectUtil.asBoolean(ReflectUtil.invoke(el, "visible"), true);
            boolean en = ReflectUtil.asBoolean(ReflectUtil.invoke(el, "enabled"), true);
            String name = ReflectUtil.asString(ReflectUtil.invoke(el, "name"));
            if (ew > 0 && eh > 0) {
                out.add(new IndexedWidget(
                        out.size(), null, el, "thermal", el.getClass().getSimpleName(),
                        name != null ? name : "", name != null ? name : "",
                        ex, ey, ew, eh, en, vis, false, List.of()));
            }
        }
    }

    private void collectFtbLibraryWidgets(Screen screen, List<IndexedWidget> out) {
        if (!screen.getClass().getName().startsWith("dev.ftb.mods.ftblibrary")) return;
        Object baseScreen = ReflectUtil.invoke(screen, "getGui");
        if (baseScreen != null) collectFtbPanelRecursive(baseScreen, out, 0);
    }

    private void collectFtbPanelRecursive(Object panel, List<IndexedWidget> out, int depth) {
        if (panel == null || depth > 5 || out.size() > 250) return;
        Object widgetsObj = ReflectUtil.invoke(panel, "getWidgets");
        if (!(widgetsObj instanceof Iterable<?> widgets)) return;
        for (Object w : widgets) {
            if (w == null) continue;
            int x = ReflectUtil.asInt(ReflectUtil.invoke(w, "getX"), 0);
            int y = ReflectUtil.asInt(ReflectUtil.invoke(w, "getY"), 0);
            int width = ReflectUtil.asInt(ReflectUtil.invoke(w, "getWidth"), 0);
            int height = ReflectUtil.asInt(ReflectUtil.invoke(w, "getHeight"), 0);
            boolean enabled = ReflectUtil.asBoolean(ReflectUtil.invoke(w, "isEnabled"), true);
            Object titleComp = ReflectUtil.invoke(w, "getTitle");
            String text = titleComp != null ? bridge.extractTextFromComponent(titleComp) : "";
            if (width > 0 && height > 0) {
                out.add(new IndexedWidget(
                        out.size(), null, w, "ftblibrary", "ftb_" + w.getClass().getSimpleName(),
                        "", text != null ? text : "", x, y, width, height, enabled, enabled, false, List.of()));
            }
            collectFtbPanelRecursive(w, out, depth + 1);
        }
    }

    private List<String> extractComponentList(Object listObj) {
        List<String> lines = new ArrayList<>();
        if (listObj instanceof Iterable<?> iter) {
            for (Object item : iter) {
                if (item instanceof Component c) lines.add(c.getString());
                else if (item != null) lines.add(item.toString());
            }
        }
        return lines;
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

    private record ResolvedTarget(double x, double y, String desc, IndexedWidget widget, Slot slot) {}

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
            List<IndexedWidget> widgets = collectScreenWidgets(screen, null, null);
            IndexedWidget chosen = null;
            if (widgetIndex != null) {
                if (widgetIndex < 0 || widgetIndex >= widgets.size()) {
                    throw new IllegalArgumentException("widget_index out of range: " + widgetIndex + " (count=" + widgets.size() + ")");
                }
                chosen = widgets.get(widgetIndex);
            } else {
                String needle = widgetText.toLowerCase(Locale.ROOT);
                for (IndexedWidget w : widgets) {
                    if (w.visible() && (w.text().toLowerCase(Locale.ROOT).contains(needle)
                            || w.id().toLowerCase(Locale.ROOT).contains(needle))) {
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
        if (target.slot() != null && target.slot().hasItem()) {
            JsonObject itemObj = bridge.serializeItemStack(target.slot().getItem(), mc.player, mc.level, true, false);
            if (itemObj.has("tooltips")) {
                itemObj.getAsJsonArray("tooltips").forEach(tooltips::add);
            }
        }
        if (target.widget() != null && target.widget().tooltips() != null) {
            for (String line : target.widget().tooltips()) tooltips.add(line);
        }
        // Check LDLib hover tooltip or widget hit at (x, y)
        if (tooltips.isEmpty()) {
            List<IndexedWidget> all = collectScreenWidgets(screen, null, null);
            for (IndexedWidget w : all) {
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

    JsonObject uiClick(Double x, Double y, Integer widgetIndex, Integer slotIndex, String widgetText, int button, boolean doubleClick) {
        Screen screen = requireOpenScreen();
        ResolvedTarget target = resolveUiTarget(screen, x, y, widgetIndex, slotIndex, widgetText);
        double clickX = target.x();
        double clickY = target.y();

        syncMousePosition(clickX, clickY);
        screen.mouseMoved(clickX, clickY);
        boolean handled = screen.mouseClicked(clickX, clickY, button);
        screen.mouseReleased(clickX, clickY, button);
        if (doubleClick) {
            handled = screen.mouseClicked(clickX, clickY, button) || handled;
            screen.mouseReleased(clickX, clickY, button);
        }

        JsonObject o = new JsonObject();
        o.addProperty("clicked", true);
        o.addProperty("handled", handled);
        o.addProperty("target", target.desc());
        o.addProperty("x", McCommonGameBridge.round2(clickX));
        o.addProperty("y", McCommonGameBridge.round2(clickY));
        o.addProperty("button", button);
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
        List<IndexedWidget> widgets = collectScreenWidgets(screen, null, null);

        if (widgetIndex != null) {
            if (widgetIndex < 0 || widgetIndex >= widgets.size()) {
                throw new IllegalArgumentException("widget_index out of range: " + widgetIndex);
            }
            IndexedWidget w = widgets.get(widgetIndex);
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
                for (IndexedWidget w : widgets) {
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
                screen.keyPressed(65, 0, 2);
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
        boolean pressed = screen.keyPressed(code, 0, mods);
        screen.keyReleased(code, 0, mods);
        JsonObject o = new JsonObject();
        o.addProperty("key_code", code);
        o.addProperty("modifiers", mods);
        o.addProperty("handled", pressed);
        Screen after = Minecraft.getInstance().screen;
        o.addProperty("screen_after", after != null ? after.getClass().getSimpleName() : "none");
        return o;
    }

    JsonObject uiScroll(Double x, Double y, double deltaX, double deltaY) {
        Screen screen = requireOpenScreen();
        double sx = x != null ? x : screen.width / 2.0;
        double sy = y != null ? y : screen.height / 2.0;
        syncMousePosition(sx, sy);
        screen.mouseMoved(sx, sy);
        boolean handled = shim.dispatchMouseScrolled(screen, sx, sy, deltaX, deltaY);
        JsonObject o = new JsonObject();
        o.addProperty("scrolled", true);
        o.addProperty("handled", handled);
        o.addProperty("x", McCommonGameBridge.round2(sx));
        o.addProperty("y", McCommonGameBridge.round2(sy));
        o.addProperty("delta_x", deltaX);
        o.addProperty("delta_y", deltaY);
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
