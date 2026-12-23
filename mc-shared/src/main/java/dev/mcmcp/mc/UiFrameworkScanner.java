package dev.mcmcp.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.util.ReflectUtil;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Zero-hard-dependency reflective scanner for Vanilla and third-party Minecraft GUI frameworks:
 * <ul>
 *   <li>Vanilla {@link AbstractWidget} / {@link EditBox} (with full {@link Tooltip} &amp; Mekanism/AE2/Create tooltip/gauge extraction)</li>
 *   <li>LDLib / ModularUI (1.x &amp; 2.x — GTCEu Modern, etc.)</li>
 *   <li>FTB Library (FTB Quests / Chunks / Teams)</li>
 *   <li>CoFH Core (Thermal Series)</li>
 *   <li>Titanium ({@code BasicAddonScreen} / {@code IScreenAddon} — Industrial Foregoing, Functional Storage, HRZN mods)</li>
 *   <li>SophisticatedCore ({@code WidgetBase} / {@code CompositeWidgetBase} — Sophisticated Storage &amp; Backpacks)</li>
 *   <li>oωo-lib ({@code OwoUIAdapter} / {@code Component} — Oritech and modern Fabric/NeoForge mods)</li>
 *   <li>LibGui / Cotton ({@code GuiDescription} / {@code WPanel})</li>
 *   <li>Modern Industrialization ({@code MachineScreen} fluid slots &amp; component renderers)</li>
 *   <li>Immersive Engineering ({@code IEContainerScreen} {@code InfoArea} fluid/energy overlays)</li>
 *   <li>Generic non-{@link AbstractWidget} {@link GuiEventListener} fallback via {@link ScreenRectangle} (YACL, Cloth Config, etc.)</li>
 * </ul>
 */
final class UiFrameworkScanner {
    private static final int MAX_WIDGETS = 350;

    record IndexedWidget(
            int index,
            GuiEventListener listener,
            Object customWidget,
            String framework,
            String type,
            String id,
            String text,
            int x,
            int y,
            int width,
            int height,
            boolean active,
            boolean visible,
            boolean focused,
            List<String> tooltips
    ) {}

    private UiFrameworkScanner() {}

    static List<IndexedWidget> collectAll(
            Screen screen,
            McCommonGameBridge bridge,
            McVersionShim shim,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        List<IndexedWidget> out = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        int leftPos = 0;
        int topPos = 0;
        if (screen instanceof AbstractContainerScreen<?>) {
            int[] bounds = shim.getContainerScreenBounds(screen);
            leftPos = bounds[0];
            topPos = bounds[1];
        }

        // 1. Vanilla AbstractWidget tree (+ Mekanism / AE2 / Create tooltips & gauges)
        collectAbstractWidgetsRecursive(screen, screen.getFocused(), bridge, shim, out, seen, uiFluidTanks, uiProgressBars, 0);

        // 2. Third-party GUI frameworks
        collectLdLibWidgets(screen, shim, out, seen, uiFluidTanks, uiProgressBars);
        collectFtbLibraryWidgets(screen, bridge, out, seen);
        collectThermalElements(screen, leftPos, topPos, shim, out, seen, uiFluidTanks, uiProgressBars);
        collectTitaniumAddons(screen, leftPos, topPos, bridge, shim, out, seen, uiFluidTanks, uiProgressBars);
        collectSophisticatedWidgets(screen, bridge, out, seen);
        collectOwoWidgets(screen, bridge, out, seen, uiFluidTanks, uiProgressBars);
        collectLibGuiWidgets(screen, leftPos, topPos, bridge, out, seen);
        collectBrandonsCoreWidgets(screen, bridge, out, seen);
        collectZeroCoreWidgets(screen, leftPos, topPos, bridge, out, seen);
        collectMcJtyLibWidgets(screen, leftPos, topPos, bridge, out, seen);
        collectFluxAndModernUiWidgets(screen, leftPos, topPos, bridge, out, seen);

        // 3. Mod-specific non-widget screen overlays (MI fluid slots & components, IE InfoAreas)
        collectModernIndustrializationUi(screen, leftPos, topPos, shim, out, seen, uiFluidTanks, uiProgressBars);
        collectImmersiveEngineeringInfoAreas(screen, shim, out, seen, uiFluidTanks);

        // 4. Generic fallback for any remaining GuiEventListener with valid ScreenRectangle
        collectGenericListenersRecursive(screen, screen.getFocused(), bridge, shim, out, seen, 0);

        return out;
    }

    /**
     * Extracts fluid info from modded custom fluid slots (e.g. Modern Industrialization ConfigurableFluidSlot)
     * so {@code mc_get_ui_info} exposes real fluid contents instead of looking like an empty item slot.
     */
    static JsonObject extractCustomFluidSlot(McVersionShim shim, Slot slot) {
        if (slot == null) return null;
        String cls = slot.getClass().getName();
        if (!cls.contains("modern_industrialization") && !cls.toLowerCase(Locale.ROOT).contains("fluid")) {
            return null;
        }
        try {
            Object fluidObj = ReflectUtil.invoke(slot, "getFluid");
            Object stackObj = fluidObj == null ? ReflectUtil.invoke(slot, "getFluidStack") : null;
            if (fluidObj == null && stackObj == null) {
                Object inner = ReflectUtil.getField(slot, "fluidStack");
                if (inner == null) inner = ReflectUtil.getField(slot, "stack");
                if (inner != null) {
                    fluidObj = ReflectUtil.invoke(inner, "getResource");
                    if (fluidObj == null) fluidObj = ReflectUtil.invoke(inner, "getFluid");
                    stackObj = inner;
                }
            }
            if (fluidObj == null && stackObj == null) return null;

            long amount = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getAmount"), -1);
            if (amount < 0 && stackObj != null) amount = ReflectUtil.asLong(ReflectUtil.invoke(stackObj, "getAmount"), 0);
            long capacity = ReflectUtil.asLong(ReflectUtil.invoke(slot, "getCapacity"), -1);
            if (capacity < 0 && stackObj != null) capacity = ReflectUtil.asLong(ReflectUtil.invoke(stackObj, "getCapacity"), 0);

            String fluidId = resolveFluidVariantId(shim, fluidObj != null ? fluidObj : stackObj);
            if (fluidId == null && capacity <= 0) return null;

            JsonObject fo = new JsonObject();
            fo.addProperty("fluid_id", fluidId != null ? fluidId : "minecraft:empty");
            fo.addProperty("amount_mb", Math.max(0L, amount));
            if (capacity > 0) fo.addProperty("capacity_mb", capacity);
            Object playerLocked = ReflectUtil.invoke(slot, "isPlayerLocked");
            if (playerLocked instanceof Boolean b) fo.addProperty("player_locked", b);
            Object machineLocked = ReflectUtil.invoke(slot, "isMachineLocked");
            if (machineLocked instanceof Boolean b) fo.addProperty("machine_locked", b);
            return fo;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =========================================================================
    // 1. Vanilla AbstractWidget + Mekanism / AE2 / Create tooltips & gauges
    // =========================================================================

    private static void collectAbstractWidgetsRecursive(
            ContainerEventHandler container,
            GuiEventListener focused,
            McCommonGameBridge bridge,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars,
            int depth
    ) {
        if (depth > 6 || out.size() >= MAX_WIDGETS) return;
        for (GuiEventListener child : container.children()) {
            if (child == null || out.size() >= MAX_WIDGETS) break;
            if (child instanceof AbstractWidget aw && seen.add(aw)) {
                String clsName = aw.getClass().getName();
                String cls = aw.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                String framework = detectFrameworkFromPackage(clsName, "vanilla");
                String type = classifyWidgetType(aw instanceof EditBox, cls);

                List<String> tooltips = extractWidgetTooltips(aw, bridge);
                String text = aw.getMessage() != null ? aw.getMessage().getString() : "";
                if (aw instanceof EditBox eb && text.isEmpty()) text = eb.getValue();
                if (text.isEmpty() && !tooltips.isEmpty()) text = tooltips.get(0);

                int awX = shim.getWidgetX(aw);
                int awY = shim.getWidgetY(aw);
                out.add(new IndexedWidget(
                        out.size(), aw, null, framework, type, "", text,
                        awX, awY, aw.getWidth(), aw.getHeight(),
                        aw.active, aw.visible, aw == focused || aw.isFocused(),
                        tooltips));

                // Mekanism GuiGauge (fluid/chemical) & GuiProgress telemetry extraction
                if ("mekanism".equals(framework)) {
                    extractMekanismWidgetOverlay(aw, shim, cls, tooltips, uiFluidTanks, uiProgressBars);
                }
            }
            if (child instanceof ContainerEventHandler sub && !(child instanceof AbstractWidget)) {
                collectAbstractWidgetsRecursive(sub, focused, bridge, shim, out, seen, uiFluidTanks, uiProgressBars, depth + 1);
            }
        }
    }

    private static void extractMekanismWidgetOverlay(
            AbstractWidget aw,
            McVersionShim shim,
            String clsLc,
            List<String> tooltips,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        int awX = shim.getWidgetX(aw);
        int awY = shim.getWidgetY(aw);
        if (clsLc.contains("gauge") && uiFluidTanks != null) {
            Object tank = ReflectUtil.invoke(aw, "getTank");
            if (tank != null) {
                Object stack = ReflectUtil.invoke(tank, "getFluid");
                if (stack == null) stack = ReflectUtil.invoke(tank, "getStack");
                int cap = ReflectUtil.asInt(ReflectUtil.invoke(tank, "getCapacity"), 0);
                JsonObject to = stack != null
                        ? TechCapabilityProbe.serializeFluidStack(shim, uiFluidTanks.size(), stack, cap)
                        : new JsonObject();
                if (!to.has("fluid_id")) {
                    String fid = resolveFluidVariantId(shim, stack);
                    to.addProperty("tank", uiFluidTanks.size());
                    to.addProperty("fluid_id", fid != null ? fid : "minecraft:empty");
                    to.addProperty("amount_mb", ReflectUtil.asLong(ReflectUtil.invoke(tank, "getStored"), 0));
                    to.addProperty("capacity_mb", cap);
                }
                to.addProperty("framework", "mekanism");
                to.addProperty("x", awX);
                to.addProperty("y", awY);
                to.addProperty("width", aw.getWidth());
                to.addProperty("height", aw.getHeight());
                to.addProperty("center_x", awX + aw.getWidth() / 2.0);
                to.addProperty("center_y", awY + aw.getHeight() / 2.0);
                addTooltipsJson(to, tooltips);
                uiFluidTanks.add(to);
            }
        } else if (clsLc.contains("progress") && uiProgressBars != null) {
            Object handler = ReflectUtil.getField(aw, "handler");
            if (handler != null) {
                double prog = ReflectUtil.asDouble(ReflectUtil.invoke(handler, "getProgress"), -1.0);
                if (prog >= 0.0) {
                    JsonObject po = new JsonObject();
                    po.addProperty("framework", "mekanism");
                    po.addProperty("progress", McCommonGameBridge.round3(prog));
                    po.addProperty("x", awX);
                    po.addProperty("y", awY);
                    po.addProperty("width", aw.getWidth());
                    po.addProperty("height", aw.getHeight());
                    uiProgressBars.add(po);
                }
            }
        }
    }

    // =========================================================================
    // 2. LDLib / ModularUI (1.x & 2.x)
    // =========================================================================

    private static void collectLdLibWidgets(
            Screen screen,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        if (!screen.getClass().getName().contains("lowdraglib")) return;

        // LDLib 1.x: screen.modularUI.getFlatVisibleWidgetCollection()
        Object mui = ReflectUtil.getField(screen, "modularUI");
        if (mui != null) {
            Object flat = ReflectUtil.invoke(mui, "getFlatVisibleWidgetCollection");
            if (flat instanceof Iterable<?> widgets) {
                for (Object w : widgets) {
                    if (w == null || out.size() >= MAX_WIDGETS) break;
                    if (!seen.add(w)) continue;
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

                    if (simpleLc.contains("tank") && uiFluidTanks != null) {
                        Object fs = ReflectUtil.invoke(w, "getLastFluidInTank");
                        if (fs == null) fs = ReflectUtil.invoke(w, "getFluid");
                        int cap = ReflectUtil.asInt(ReflectUtil.invoke(w, "getLastTankCapacity"), 0);
                        JsonObject to = TechCapabilityProbe.serializeFluidStack(shim, uiFluidTanks.size(), fs, cap);
                        to.addProperty("framework", "ldlib");
                        if (id != null && !id.isEmpty()) to.addProperty("widget_id", id);
                        to.addProperty("x", x);
                        to.addProperty("y", y);
                        to.addProperty("width", width);
                        to.addProperty("height", height);
                        to.addProperty("center_x", x + width / 2.0);
                        to.addProperty("center_y", y + height / 2.0);
                        addTooltipsJson(to, tips);
                        uiFluidTanks.add(to);
                    }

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
                        po.addProperty("framework", "ldlib");
                        if (id != null && !id.isEmpty()) po.addProperty("widget_id", id);
                        po.addProperty("progress", McCommonGameBridge.round3(Math.max(0.0, prog)));
                        po.addProperty("x", x);
                        po.addProperty("y", y);
                        po.addProperty("width", width);
                        po.addProperty("height", height);
                        uiProgressBars.add(po);
                    }

                    if (!simpleLc.equals("widgetgroup") && !simpleLc.equals("imagewidget")) {
                        String type = classifyWidgetType(simpleLc.contains("textfield"), simpleLc);
                        out.add(new IndexedWidget(
                                out.size(), null, w, "ldlib", type, id != null ? id : "", text,
                                x, y, width, height, active, visible, false, tips));
                    }
                }
                return;
            }
        }

        // LDLib 2.x: screen.modularUI.ui.rootElement
        Object ui = mui != null ? ReflectUtil.getField(mui, "ui") : ReflectUtil.getField(screen, "ui");
        if (ui != null) {
            Object root = ReflectUtil.invoke(ui, "getRootElement");
            if (root == null) root = ReflectUtil.getField(ui, "rootElement");
            if (root != null) collectLdLib2Recursive(root, out, seen, 0);
        }
    }

    private static void collectLdLib2Recursive(Object elem, List<IndexedWidget> out, Set<Object> seen, int depth) {
        if (elem == null || depth > 12 || out.size() >= MAX_WIDGETS || !seen.add(elem)) return;
        int x = ReflectUtil.asInt(ReflectUtil.invoke(elem, "getPositionX"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(elem, "getPositionY"), 0);
        int w = ReflectUtil.asInt(ReflectUtil.invoke(elem, "getSizeWidth"), 0);
        int h = ReflectUtil.asInt(ReflectUtil.invoke(elem, "getSizeHeight"), 0);
        boolean vis = ReflectUtil.asBoolean(ReflectUtil.invoke(elem, "isVisible"), true);
        boolean act = ReflectUtil.asBoolean(ReflectUtil.invoke(elem, "isActive"), true);
        String id = ReflectUtil.asString(ReflectUtil.invoke(elem, "getId"));
        String simpleLc = elem.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (w > 0 && h > 0 && !simpleLc.equals("uielement")) {
            Object txtObj = ReflectUtil.invoke(elem, "getText");
            String text = txtObj instanceof Component c ? c.getString() : (txtObj != null ? txtObj.toString() : "");
            out.add(new IndexedWidget(
                    out.size(), null, elem, "ldlib2", classifyWidgetType(simpleLc.contains("textfield"), simpleLc),
                    id != null ? id : "", text, x, y, w, h, act, vis, false, List.of()));
        }
        Object children = ReflectUtil.invoke(elem, "getChildren");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) collectLdLib2Recursive(ch, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 3. FTB Library
    // =========================================================================

    private static void collectFtbLibraryWidgets(
            Screen screen,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        if (!screen.getClass().getName().startsWith("dev.ftb.mods.ftblibrary")) return;
        Object baseScreen = ReflectUtil.invoke(screen, "getGui");
        if (baseScreen != null) collectFtbPanelRecursive(baseScreen, bridge, out, seen, 0);
    }

    private static void collectFtbPanelRecursive(
            Object panel,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (panel == null || depth > 6 || out.size() >= MAX_WIDGETS) return;
        Object widgetsObj = ReflectUtil.invoke(panel, "getWidgets");
        if (!(widgetsObj instanceof Iterable<?> widgets)) return;
        for (Object w : widgets) {
            if (w == null || out.size() >= MAX_WIDGETS) break;
            if (!seen.add(w)) continue;
            int x = ReflectUtil.asInt(ReflectUtil.invoke(w, "getX"), 0);
            int y = ReflectUtil.asInt(ReflectUtil.invoke(w, "getY"), 0);
            int width = ReflectUtil.asInt(ReflectUtil.invoke(w, "getWidth"), 0);
            int height = ReflectUtil.asInt(ReflectUtil.invoke(w, "getHeight"), 0);
            boolean enabled = ReflectUtil.asBoolean(ReflectUtil.invoke(w, "isEnabled"), true);
            Object titleComp = ReflectUtil.invoke(w, "getTitle");
            String text = titleComp != null ? bridge.extractTextFromComponent(titleComp) : "";
            String simpleLc = w.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            if ((text == null || text.isEmpty()) && simpleLc.contains("textbox")) {
                Object val = ReflectUtil.invoke(w, "getText");
                if (val != null) text = val.toString();
            }
            if (width > 0 && height > 0) {
                String type = simpleLc.contains("textbox") ? "edit_box" : "ftb_" + w.getClass().getSimpleName();
                out.add(new IndexedWidget(
                        out.size(), null, w, "ftblibrary", type,
                        "", text != null ? text : "", x, y, width, height, enabled, enabled, false, List.of()));
            }
            collectFtbPanelRecursive(w, bridge, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 4. CoFH Core / Thermal Series
    // =========================================================================

    private static void collectThermalElements(
            Screen screen,
            int leftPos,
            int topPos,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        if (!screen.getClass().getName().contains("cofh")) return;
        Object elements = ReflectUtil.getField(screen, "elements");
        if (!(elements instanceof Iterable<?> iter)) return;
        for (Object el : iter) {
            if (el == null || out.size() >= MAX_WIDGETS) break;
            if (!seen.add(el)) continue;
            int ex = leftPos + ReflectUtil.asInt(ReflectUtil.invoke(el, "posX"), 0);
            int ey = topPos + ReflectUtil.asInt(ReflectUtil.invoke(el, "posY"), 0);
            int ew = ReflectUtil.asInt(ReflectUtil.invoke(el, "width"), 0);
            int eh = ReflectUtil.asInt(ReflectUtil.invoke(el, "height"), 0);
            boolean vis = ReflectUtil.asBoolean(ReflectUtil.invoke(el, "visible"), true);
            boolean en = ReflectUtil.asBoolean(ReflectUtil.invoke(el, "enabled"), true);
            String name = ReflectUtil.asString(ReflectUtil.invoke(el, "name"));
            String simpleLc = el.getClass().getSimpleName().toLowerCase(Locale.ROOT);

            if (ew <= 0 || eh <= 0) continue;

            if (simpleLc.contains("fluid") && uiFluidTanks != null) {
                Object storage = ReflectUtil.getField(el, "storage");
                if (storage == null) storage = ReflectUtil.getField(el, "fluid");
                Object fs = storage != null ? ReflectUtil.invoke(storage, "getFluidStack") : null;
                int cap = storage != null ? ReflectUtil.asInt(ReflectUtil.invoke(storage, "getCapacity"), 0) : 0;
                if (fs != null || cap > 0) {
                    JsonObject to = TechCapabilityProbe.serializeFluidStack(shim, uiFluidTanks.size(), fs, cap);
                    to.addProperty("framework", "cofh");
                    to.addProperty("x", ex);
                    to.addProperty("y", ey);
                    to.addProperty("width", ew);
                    to.addProperty("height", eh);
                    to.addProperty("center_x", ex + ew / 2.0);
                    to.addProperty("center_y", ey + eh / 2.0);
                    uiFluidTanks.add(to);
                }
            } else if (simpleLc.contains("scaled") && uiProgressBars != null) {
                int qty = ReflectUtil.asInt(ReflectUtil.invoke(el, "getScaled"), -1);
                if (qty >= 0) {
                    JsonObject po = new JsonObject();
                    po.addProperty("framework", "cofh");
                    po.addProperty("scaled", qty);
                    po.addProperty("x", ex);
                    po.addProperty("y", ey);
                    po.addProperty("width", ew);
                    po.addProperty("height", eh);
                    uiProgressBars.add(po);
                }
            }

            out.add(new IndexedWidget(
                    out.size(), null, el, "thermal", classifyWidgetType(false, simpleLc),
                    name != null ? name : "", name != null ? name : "",
                    ex, ey, ew, eh, en, vis, false, List.of()));
        }
    }

    // =========================================================================
    // 5. Titanium (Industrial Foregoing, Functional Storage, HRZN mods)
    // =========================================================================

    private static void collectTitaniumAddons(
            Screen screen,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        Object addonsObj = ReflectUtil.invoke(screen, "getAddons");
        if (addonsObj == null) addonsObj = ReflectUtil.getField(screen, "addons");
        if (!(addonsObj instanceof Iterable<?> addons)) return;

        for (Object addon : addons) {
            if (addon == null || out.size() >= MAX_WIDGETS) break;
            String clsName = addon.getClass().getName();
            if (!clsName.contains("titanium") && !clsName.contains("industrial") && !clsName.contains("functionalstorage")
                    && !screen.getClass().getName().contains("titanium")) {
                continue;
            }
            if (!seen.add(addon)) continue;

            int relX = ReflectUtil.asInt(ReflectUtil.invoke(addon, "getPosX"), Integer.MIN_VALUE);
            int relY = ReflectUtil.asInt(ReflectUtil.invoke(addon, "getPosY"), Integer.MIN_VALUE);
            int w = ReflectUtil.asInt(ReflectUtil.invoke(addon, "getXSize"), 0);
            int h = ReflectUtil.asInt(ReflectUtil.invoke(addon, "getYSize"), 0);
            if (relX == Integer.MIN_VALUE || relY == Integer.MIN_VALUE || w <= 0 || h <= 0) continue;

            int sx = leftPos + relX;
            int sy = topPos + relY;
            String simple = addon.getClass().getSimpleName();
            String simpleLc = simple.toLowerCase(Locale.ROOT);
            List<String> tips = extractComponentList(ReflectUtil.invoke(addon, "getTooltipLines"));
            String text = !tips.isEmpty() ? tips.get(0) : "";

            // TankScreenAddon -> ui_fluid_tanks
            if (simpleLc.contains("tank") && uiFluidTanks != null) {
                Object tank = ReflectUtil.getField(addon, "tank");
                if (tank == null) tank = ReflectUtil.getField(addon, "fluidTank");
                Object fs = tank != null ? ReflectUtil.invoke(tank, "getFluid") : null;
                int cap = tank != null ? ReflectUtil.asInt(ReflectUtil.invoke(tank, "getCapacity"), 0) : 0;
                JsonObject to = TechCapabilityProbe.serializeFluidStack(shim, uiFluidTanks.size(), fs, cap);
                to.addProperty("framework", "titanium");
                to.addProperty("x", sx);
                to.addProperty("y", sy);
                to.addProperty("width", w);
                to.addProperty("height", h);
                to.addProperty("center_x", sx + w / 2.0);
                to.addProperty("center_y", sy + h / 2.0);
                addTooltipsJson(to, tips);
                uiFluidTanks.add(to);
            }

            // ProgressBarScreenAddon -> ui_progress_bars
            if (simpleLc.contains("progress") && uiProgressBars != null) {
                Object bar = ReflectUtil.getField(addon, "progressBar");
                if (bar != null) {
                    int prog = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getProgress"), 0);
                    int max = ReflectUtil.asInt(ReflectUtil.invoke(bar, "getMaxProgress"), 0);
                    JsonObject po = new JsonObject();
                    po.addProperty("framework", "titanium");
                    po.addProperty("progress", max > 0 ? McCommonGameBridge.round3((double) prog / max) : 0.0);
                    po.addProperty("value", prog);
                    po.addProperty("max", max);
                    po.addProperty("x", sx);
                    po.addProperty("y", sy);
                    po.addProperty("width", w);
                    po.addProperty("height", h);
                    uiProgressBars.add(po);
                }
            }

            // Skip purely decorative AssetScreenAddon without tooltip unless interactive
            if (simpleLc.equals("assetscreenaddon") && tips.isEmpty()) continue;

            String type = simpleLc.contains("tank") ? "fluid_tank"
                    : simpleLc.contains("energy") ? "energy_bar"
                    : simpleLc.contains("progress") ? "progress"
                    : simpleLc.contains("button") || simpleLc.contains("toggle") || simpleLc.contains("state") || simpleLc.contains("redstone") ? "button"
                    : simpleLc.contains("filter") || simpleLc.contains("slot") ? "slot_widget"
                    : classifyWidgetType(false, simpleLc);
            out.add(new IndexedWidget(
                    out.size(), null, addon, "titanium", type,
                    simple, text, sx, sy, w, h, true, true, false, tips));
        }
    }

    // =========================================================================
    // 6. SophisticatedCore (Sophisticated Storage & Sophisticated Backpacks)
    // =========================================================================

    private static void collectSophisticatedWidgets(
            Screen screen,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        String scrCls = screen.getClass().getName();
        if (!scrCls.contains("sophisticated")) return;

        // Scan known SophisticatedCore top-level widget controllers & fields
        for (String field : new String[]{
                "upgradeControl", "settingsTabControl", "storageSettingsTabControl",
                "sortButtons", "sortButton", "sortByButton", "searchBox", "transferToInventoryButton",
                "transferToStorageButton", "settingsButton"
        }) {
            Object w = ReflectUtil.getField(screen, field);
            if (w != null) collectSophisticatedWidgetRecursive(w, bridge, out, seen, 0);
        }

        // Also scan screen.children() for any WidgetBase instances
        for (GuiEventListener child : screen.children()) {
            if (child != null && child.getClass().getName().contains("sophisticated")) {
                collectSophisticatedWidgetRecursive(child, bridge, out, seen, 0);
            }
        }
    }

    private static void collectSophisticatedWidgetRecursive(
            Object widget,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (widget == null || depth > 8 || out.size() >= MAX_WIDGETS || !seen.add(widget)) return;

        if (widget instanceof Iterable<?> iter) {
            for (Object item : iter) collectSophisticatedWidgetRecursive(item, bridge, out, seen, depth + 1);
            return;
        }

        int x = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getX"), Integer.MIN_VALUE);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getY"), Integer.MIN_VALUE);
        int w = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getWidth"), 0);
        int h = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getHeight"), 0);
        if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE) {
            Object pos = ReflectUtil.getField(widget, "position");
            if (pos != null) {
                x = ReflectUtil.asInt(ReflectUtil.invoke(pos, "x"), x);
                y = ReflectUtil.asInt(ReflectUtil.invoke(pos, "y"), y);
            }
        }
        boolean visible = ReflectUtil.asBoolean(ReflectUtil.invoke(widget, "isVisible"), true);
        String simple = widget.getClass().getSimpleName();
        String simpleLc = simple.toLowerCase(Locale.ROOT);

        List<String> tips = extractWidgetTooltips(widget, bridge);
        Object title = ReflectUtil.getField(widget, "title");
        String text = title instanceof Component c ? c.getString() : "";
        if (text.isEmpty() && simpleLc.contains("textbox")) {
            Object v = ReflectUtil.invoke(widget, "getValue");
            if (v != null) text = v.toString();
        }
        if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);

        if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE && w > 0 && h > 0 && visible) {
            GuiEventListener listener = widget instanceof GuiEventListener gel ? gel : null;
            String type = simpleLc.contains("tab") && !simpleLc.contains("control") ? "tab"
                    : simpleLc.contains("toggle") || simpleLc.contains("button") ? "button"
                    : simpleLc.contains("textbox") || simpleLc.contains("search") ? "edit_box"
                    : simpleLc.contains("slider") || simpleLc.contains("scroll") ? "slider"
                    : classifyWidgetType(false, simpleLc);
            // Skip outer wrapper controls that just wrap child tabs/buttons unless they have text
            if (!simpleLc.endsWith("control") || !text.isEmpty()) {
                out.add(new IndexedWidget(
                        out.size(), listener, widget, "sophisticatedcore", type,
                        simple, text, x, y, w, h, true, true, false, tips));
            }
        }

        // Recurse into CompositeWidgetBase.children / openTab / tabs / buttons
        for (String childField : new String[]{"children", "tabs", "openTab", "buttons", "subWidgets"}) {
            Object sub = ReflectUtil.getField(widget, childField);
            if (sub != null) {
                collectSophisticatedWidgetRecursive(sub, bridge, out, seen, depth + 1);
            }
        }
    }

    // =========================================================================
    // 7. oωo-lib (Oritech & modern Fabric/NeoForge UIs)
    // =========================================================================

    private static void collectOwoWidgets(
            Screen screen,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        Object adapter = ReflectUtil.getField(screen, "uiAdapter");
        if (adapter == null) return;
        Object root = ReflectUtil.getField(adapter, "rootComponent");
        if (root == null) root = ReflectUtil.invoke(adapter, "rootComponent");
        if (root != null) {
            collectOwoComponentRecursive(root, bridge, out, seen, uiFluidTanks, uiProgressBars, 0);
        }
    }

    private static void collectOwoComponentRecursive(
            Object comp,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars,
            int depth
    ) {
        if (comp == null || depth > 14 || out.size() >= MAX_WIDGETS || !seen.add(comp)) return;

        int x = ReflectUtil.asInt(ReflectUtil.invoke(comp, "x"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(comp, "y"), 0);
        int w = ReflectUtil.asInt(ReflectUtil.invoke(comp, "width"), 0);
        int h = ReflectUtil.asInt(ReflectUtil.invoke(comp, "height"), 0);
        String id = ReflectUtil.asString(ReflectUtil.invoke(comp, "id"));
        String simple = comp.getClass().getSimpleName();
        String simpleLc = simple.toLowerCase(Locale.ROOT);

        List<String> tips = extractOwoTooltip(comp, bridge);
        String text = "";
        Object txtObj = ReflectUtil.invoke(comp, "text");
        if (txtObj instanceof Component c) text = c.getString();
        else if (comp instanceof AbstractWidget aw && aw.getMessage() != null) text = aw.getMessage().getString();
        if (text.isEmpty() && comp instanceof EditBox eb) text = eb.getValue();
        if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);

        boolean isPureLayout = simpleLc.contains("flowlayout") || simpleLc.contains("gridlayout")
                || simpleLc.contains("stacklayout") || simpleLc.contains("scrollcontainer")
                || simpleLc.equals("boxcomponent") || simpleLc.equals("spacercomponent");

        if (w > 0 && h > 0 && (!isPureLayout || !tips.isEmpty() || (id != null && !id.isEmpty() && !text.isEmpty()))) {
            boolean active = !(comp instanceof AbstractWidget aw) || aw.active;
            boolean visible = !(comp instanceof AbstractWidget aw) || aw.visible;
            GuiEventListener listener = comp instanceof GuiEventListener gel ? gel : null;
            String type = classifyWidgetType(comp instanceof EditBox || simpleLc.contains("textbox"), simpleLc);
            out.add(new IndexedWidget(
                    out.size(), listener, comp, "owo", type,
                    id != null ? id : "", text, x, y, w, h, active, visible, false, tips));

            if ((simpleLc.contains("fluid") || simpleLc.contains("tank")) && uiFluidTanks != null) {
                JsonObject to = new JsonObject();
                to.addProperty("framework", "owo");
                if (id != null && !id.isEmpty()) to.addProperty("widget_id", id);
                to.addProperty("x", x);
                to.addProperty("y", y);
                to.addProperty("width", w);
                to.addProperty("height", h);
                to.addProperty("center_x", x + w / 2.0);
                to.addProperty("center_y", y + h / 2.0);
                addTooltipsJson(to, tips);
                uiFluidTanks.add(to);
            } else if (simpleLc.contains("progress") && uiProgressBars != null) {
                JsonObject po = new JsonObject();
                po.addProperty("framework", "owo");
                if (id != null && !id.isEmpty()) po.addProperty("widget_id", id);
                po.addProperty("x", x);
                po.addProperty("y", y);
                po.addProperty("width", w);
                po.addProperty("height", h);
                uiProgressBars.add(po);
            }
        }

        Object children = ReflectUtil.invoke(comp, "children");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) {
                collectOwoComponentRecursive(ch, bridge, out, seen, uiFluidTanks, uiProgressBars, depth + 1);
            }
        }
    }

    private static List<String> extractOwoTooltip(Object comp, McCommonGameBridge bridge) {
        Object tt = ReflectUtil.invoke(comp, "tooltip");
        if (!(tt instanceof Iterable<?> iter)) return List.of();
        List<String> lines = new ArrayList<>();
        for (Object item : iter) {
            if (item == null) continue;
            if (item instanceof Component c) {
                String s = c.getString();
                if (!s.isEmpty()) lines.add(s);
            } else {
                // ClientTextTooltip holds FormattedCharSequence text; try common fields/methods
                Object textField = ReflectUtil.getField(item, "text");
                if (textField != null) {
                    String s = formattedCharSeqToString(textField);
                    if (!s.isEmpty()) lines.add(s);
                }
            }
        }
        return lines;
    }

    // =========================================================================
    // 8. LibGui / Cotton
    // =========================================================================

    private static void collectLibGuiWidgets(
            Screen screen,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        if (!screen.getClass().getName().contains("cotton")) return;
        Object desc = ReflectUtil.getField(screen, "description");
        if (desc == null) return;
        Object root = ReflectUtil.invoke(desc, "getRootPanel");
        if (root != null) collectLibGuiRecursive(root, leftPos, topPos, bridge, out, seen, 0);
    }

    private static void collectLibGuiRecursive(
            Object widget,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (widget == null || depth > 10 || out.size() >= MAX_WIDGETS || !seen.add(widget)) return;
        int x = leftPos + ReflectUtil.asInt(ReflectUtil.invoke(widget, "getAbsoluteX"), 0);
        int y = topPos + ReflectUtil.asInt(ReflectUtil.invoke(widget, "getAbsoluteY"), 0);
        int w = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getWidth"), 0);
        int h = ReflectUtil.asInt(ReflectUtil.invoke(widget, "getHeight"), 0);
        String simpleLc = widget.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (w > 0 && h > 0 && !simpleLc.contains("panel")) {
            Object lbl = ReflectUtil.invoke(widget, "getLabel");
            if (lbl == null) lbl = ReflectUtil.invoke(widget, "getText");
            String text = lbl instanceof Component c ? c.getString() : (lbl != null ? lbl.toString() : "");
            boolean enabled = ReflectUtil.asBoolean(ReflectUtil.invoke(widget, "isEnabled"), true);
            out.add(new IndexedWidget(
                    out.size(), null, widget, "libgui", classifyWidgetType(simpleLc.contains("textfield"), simpleLc),
                    "", text, x, y, w, h, enabled, true, false, List.of()));
        }
        Object children = ReflectUtil.getField(widget, "children");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) collectLibGuiRecursive(ch, leftPos, topPos, bridge, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 8b. Brandon's Core ModularGui (Draconic Evolution)
    // =========================================================================

    private static void collectBrandonsCoreWidgets(
            Screen screen,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        String scrCls = screen.getClass().getName();
        if (!scrCls.contains("brandonscore") && !scrCls.contains("draconicevolution")) return;
        Object mgr = ReflectUtil.invoke(screen, "getManager");
        if (mgr == null) mgr = ReflectUtil.getField(screen, "manager");
        if (mgr == null) return;
        Object elems = ReflectUtil.invoke(mgr, "getElements");
        if (elems instanceof Iterable<?> iter) {
            for (Object el : iter) collectBrandonsCoreRecursive(el, bridge, out, seen, 0);
        }
    }

    private static void collectBrandonsCoreRecursive(
            Object el,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (el == null || depth > 10 || out.size() >= MAX_WIDGETS || !seen.add(el)) return;
        boolean enabled = ReflectUtil.asBoolean(ReflectUtil.invoke(el, "isEnabled"), true);
        int x = ReflectUtil.asInt(ReflectUtil.invoke(el, "xPos"), 0);
        int y = ReflectUtil.asInt(ReflectUtil.invoke(el, "yPos"), 0);
        int w = ReflectUtil.asInt(ReflectUtil.invoke(el, "xSize"), 0);
        int h = ReflectUtil.asInt(ReflectUtil.invoke(el, "ySize"), 0);
        String simpleLc = el.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (w > 0 && h > 0 && enabled && !simpleLc.equals("guielement") && !simpleLc.contains("background")) {
            List<String> tips = extractComponentList(ReflectUtil.invoke(el, "getHoverText"));
            Object disp = ReflectUtil.invoke(el, "getDisplayString");
            if (disp == null) disp = ReflectUtil.invoke(el, "getText");
            String text = disp instanceof Component c ? c.getString() : (disp != null ? disp.toString() : "");
            if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);
            out.add(new IndexedWidget(
                    out.size(), null, el, "brandonscore",
                    classifyWidgetType(simpleLc.contains("textfield"), simpleLc),
                    el.getClass().getSimpleName(), text, x, y, w, h, true, true, false, tips));
        }
        Object children = ReflectUtil.getField(el, "childElements");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) collectBrandonsCoreRecursive(ch, bridge, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 8c. ZeroCore2 (Extreme Reactors)
    // =========================================================================

    private static void collectZeroCoreWidgets(
            Screen screen,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        if (!screen.getClass().getName().contains("zerono")) return;
        Object root = ReflectUtil.getField(screen, "_windowsManager");
        if (root == null) root = ReflectUtil.invoke(screen, "getWindowsManager");
        if (root != null) {
            Object windows = ReflectUtil.getField(root, "_windows");
            if (windows instanceof Iterable<?> iter) {
                for (Object win : iter) collectZeroCoreRecursive(win, leftPos, topPos, bridge, out, seen, 0);
            }
        }
    }

    private static void collectZeroCoreRecursive(
            Object ctrl,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (ctrl == null || depth > 10 || out.size() >= MAX_WIDGETS || !seen.add(ctrl)) return;
        Object bounds = ReflectUtil.invoke(ctrl, "getBounds");
        if (bounds != null) {
            Object origin = ReflectUtil.getField(bounds, "Origin");
            int ox = origin != null ? ReflectUtil.asInt(ReflectUtil.getField(origin, "X"), 0) : 0;
            int oy = origin != null ? ReflectUtil.asInt(ReflectUtil.getField(origin, "Y"), 0) : 0;
            int w = ReflectUtil.asInt(ReflectUtil.getField(bounds, "Width"), 0);
            int h = ReflectUtil.asInt(ReflectUtil.getField(bounds, "Height"), 0);
            boolean vis = ReflectUtil.asBoolean(ReflectUtil.invoke(ctrl, "getVisible"), true);
            boolean en = ReflectUtil.asBoolean(ReflectUtil.invoke(ctrl, "getEnabled"), true);
            String name = ReflectUtil.asString(ReflectUtil.invoke(ctrl, "getName"));
            String simpleLc = ctrl.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            if (w > 0 && h > 0 && vis && !simpleLc.contains("panel") && !simpleLc.contains("window")) {
                List<String> tips = extractComponentList(ReflectUtil.invoke(ctrl, "getTooltips"));
                Object txt = ReflectUtil.invoke(ctrl, "getText");
                String text = txt instanceof Component c ? c.getString() : (txt != null ? txt.toString() : "");
                if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);
                out.add(new IndexedWidget(
                        out.size(), null, ctrl, "zerocore2",
                        classifyWidgetType(simpleLc.contains("textbox"), simpleLc),
                        name != null ? name : "", text, leftPos + ox, topPos + oy, w, h, en, vis, false, tips));
            }
        }
        Object children = ReflectUtil.getField(ctrl, "_controls");
        if (children == null) children = ReflectUtil.invoke(ctrl, "getControls");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) collectZeroCoreRecursive(ch, leftPos, topPos, bridge, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 8d. McJtyLib (RFTools & McJty mods)
    // =========================================================================

    private static void collectMcJtyLibWidgets(
            Screen screen,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        if (!screen.getClass().getName().contains("mcjty")) return;
        Object window = ReflectUtil.getField(screen, "window");
        if (window == null) return;
        Object toplevel = ReflectUtil.invoke(window, "getToplevel");
        if (toplevel != null) collectMcJtyRecursive(toplevel, leftPos, topPos, bridge, out, seen, 0);
    }

    private static void collectMcJtyRecursive(
            Object widget,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (widget == null || depth > 10 || out.size() >= MAX_WIDGETS || !seen.add(widget)) return;
        Object bounds = ReflectUtil.invoke(widget, "getBounds");
        if (bounds instanceof java.awt.Rectangle r && r.width > 0 && r.height > 0) {
            boolean vis = ReflectUtil.asBoolean(ReflectUtil.invoke(widget, "isVisible"), true);
            boolean en = ReflectUtil.asBoolean(ReflectUtil.invoke(widget, "isEnabled"), true);
            String name = ReflectUtil.asString(ReflectUtil.invoke(widget, "getName"));
            String simpleLc = widget.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            if (vis && !simpleLc.equals("panel")) {
                List<String> tips = extractComponentList(ReflectUtil.invoke(widget, "getTooltips"));
                Object txt = ReflectUtil.invoke(widget, "getText");
                String text = txt instanceof Component c ? c.getString() : (txt != null ? txt.toString() : "");
                if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);
                out.add(new IndexedWidget(
                        out.size(), null, widget, "mcjtylib",
                        classifyWidgetType(simpleLc.contains("textfield"), simpleLc),
                        name != null ? name : "", text, leftPos + r.x, topPos + r.y, r.width, r.height,
                        en, vis, false, tips));
            }
        }
        Object children = ReflectUtil.invoke(widget, "getChildren");
        if (children instanceof Iterable<?> iter) {
            for (Object ch : iter) collectMcJtyRecursive(ch, leftPos, topPos, bridge, out, seen, depth + 1);
        }
    }

    // =========================================================================
    // 8e. Flux Networks / ModernUI
    // =========================================================================

    private static void collectFluxAndModernUiWidgets(
            Screen screen,
            int leftPos,
            int topPos,
            McCommonGameBridge bridge,
            List<IndexedWidget> out,
            Set<Object> seen
    ) {
        String scrCls = screen.getClass().getName();
        if (!scrCls.contains("fluxnetworks") && !scrCls.contains("modernui")) return;
        for (String field : new String[]{"mButtons", "buttons", "mTabs", "tabs", "mTextBoxes"}) {
            Object col = ReflectUtil.getField(screen, field);
            if (!(col instanceof Iterable<?> iter)) continue;
            for (Object item : iter) {
                if (item == null || out.size() >= MAX_WIDGETS || !seen.add(item)) continue;
                int x = ReflectUtil.asInt(ReflectUtil.getField(item, "x"), Integer.MIN_VALUE);
                int y = ReflectUtil.asInt(ReflectUtil.getField(item, "y"), Integer.MIN_VALUE);
                int w = ReflectUtil.asInt(ReflectUtil.getField(item, "width"), 0);
                int h = ReflectUtil.asInt(ReflectUtil.getField(item, "height"), 0);
                if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE || w <= 0 || h <= 0) continue;
                String simpleLc = item.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                Object txt = ReflectUtil.getField(item, "text");
                if (txt == null) txt = ReflectUtil.invoke(item, "getText");
                String text = txt instanceof Component c ? c.getString() : (txt != null ? txt.toString() : "");
                out.add(new IndexedWidget(
                        out.size(), item instanceof GuiEventListener gel ? gel : null, item, "fluxnetworks",
                        classifyWidgetType(simpleLc.contains("text"), simpleLc),
                        item.getClass().getSimpleName(), text, x, y, w, h, true, true, false, List.of()));
            }
        }
    }

    // =========================================================================
    // 9. Modern Industrialization (Fluid Slots & Client Components)
    // =========================================================================

    private static void collectModernIndustrializationUi(
            Screen screen,
            int leftPos,
            int topPos,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks,
            JsonArray uiProgressBars
    ) {
        if (!(screen instanceof AbstractContainerScreen<?> cs)) return;
        String scrCls = screen.getClass().getName();
        AbstractContainerMenu menu = cs.getMenu();
        if (!scrCls.contains("modern_industrialization")
                && (menu == null || !menu.getClass().getName().contains("modern_industrialization"))) {
            return;
        }

        // Extract MI ConfigurableFluidSlots into uiFluidTanks with exact GUI coordinates
        if (menu != null && uiFluidTanks != null) {
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                JsonObject fo = extractCustomFluidSlot(shim, slot);
                if (fo != null) {
                    int sx = leftPos + slot.x;
                    int sy = topPos + slot.y;
                    fo.addProperty("framework", "modern_industrialization");
                    fo.addProperty("slot_index", i);
                    fo.addProperty("x", sx);
                    fo.addProperty("y", sy);
                    fo.addProperty("width", 16);
                    fo.addProperty("height", 16);
                    fo.addProperty("center_x", sx + 8.0);
                    fo.addProperty("center_y", sy + 8.0);
                    uiFluidTanks.add(fo);
                }
            }
        }

        // Extract MI MachineMenuClient guiComponents (ProgressBar, EnergyBar, etc.)
        if (menu != null && uiProgressBars != null) {
            Object components = ReflectUtil.getField(menu, "components");
            if (components instanceof Iterable<?> iter) {
                for (Object comp : iter) {
                    if (comp == null) continue;
                    String cName = comp.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                    if (cName.contains("progress")) {
                        Object data = ReflectUtil.invoke(comp, "getCurrentData");
                        if (data instanceof Number n) {
                            JsonObject po = new JsonObject();
                            po.addProperty("framework", "modern_industrialization");
                            po.addProperty("progress", McCommonGameBridge.round3(n.doubleValue()));
                            Object params = ReflectUtil.invoke(comp, "getParams");
                            if (params != null) {
                                int rx = ReflectUtil.asInt(ReflectUtil.getField(params, "renderX"), -1);
                                int ry = ReflectUtil.asInt(ReflectUtil.getField(params, "renderY"), -1);
                                if (rx >= 0 && ry >= 0) {
                                    po.addProperty("x", leftPos + rx);
                                    po.addProperty("y", topPos + ry);
                                }
                            }
                            uiProgressBars.add(po);
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    // 10. Immersive Engineering (IEContainerScreen InfoArea)
    // =========================================================================

    private static void collectImmersiveEngineeringInfoAreas(
            Screen screen,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            JsonArray uiFluidTanks
    ) {
        if (!screen.getClass().getName().contains("immersiveengineering")) return;
        Object areas = ReflectUtil.getField(screen, "infoAreas");
        if (!(areas instanceof Iterable<?> iter)) return;
        for (Object ia : iter) {
            if (ia == null || out.size() >= MAX_WIDGETS || !seen.add(ia)) continue;
            Object rect = ReflectUtil.getField(ia, "area");
            if (rect == null) continue;
            int x = ReflectUtil.asInt(ReflectUtil.invoke(rect, "getX"), 0);
            int y = ReflectUtil.asInt(ReflectUtil.invoke(rect, "getY"), 0);
            int w = ReflectUtil.asInt(ReflectUtil.invoke(rect, "getWidth"), 0);
            int h = ReflectUtil.asInt(ReflectUtil.invoke(rect, "getHeight"), 0);
            if (w <= 0 || h <= 0) continue;

            String simple = ia.getClass().getSimpleName();
            String simpleLc = simple.toLowerCase(Locale.ROOT);
            List<String> tips = new ArrayList<>();
            String text = "";

            if (simpleLc.contains("fluid")) {
                Object tank = ReflectUtil.getField(ia, "fluid");
                Object fs = tank != null ? ReflectUtil.invoke(tank, "getFluid") : null;
                int cap = tank != null ? ReflectUtil.asInt(ReflectUtil.invoke(tank, "getCapacity"), 0) : 0;
                JsonObject to = TechCapabilityProbe.serializeFluidStack(shim, uiFluidTanks != null ? uiFluidTanks.size() : 0, fs, cap);
                to.addProperty("framework", "immersiveengineering");
                to.addProperty("x", x);
                to.addProperty("y", y);
                to.addProperty("width", w);
                to.addProperty("height", h);
                to.addProperty("center_x", x + w / 2.0);
                to.addProperty("center_y", y + h / 2.0);
                if (uiFluidTanks != null) uiFluidTanks.add(to);
                text = (to.has("fluid_id") ? to.get("fluid_id").getAsString() : "empty")
                        + " " + (to.has("amount_mb") ? to.get("amount_mb").getAsLong() : 0) + "/" + cap + " mB";
                tips.add(text);
            } else if (simpleLc.contains("energy")) {
                Object energy = ReflectUtil.getField(ia, "energy");
                if (energy != null) {
                    int stored = ReflectUtil.asInt(ReflectUtil.invoke(energy, "getEnergyStored"), 0);
                    int max = ReflectUtil.asInt(ReflectUtil.invoke(energy, "getMaxEnergyStored"), 0);
                    text = stored + " / " + max + " IF";
                    tips.add(text);
                }
            }

            String type = simpleLc.contains("fluid") ? "fluid_tank"
                    : simpleLc.contains("energy") ? "energy_bar"
                    : "info_area";
            out.add(new IndexedWidget(
                    out.size(), null, ia, "immersiveengineering", type,
                    simple, text, x, y, w, h, true, true, false, tips));
        }
    }

    // =========================================================================
    // 11. Generic GuiEventListener Fallback (YACL, Cloth Config, Custom Mod UIs)
    // =========================================================================

    private static void collectGenericListenersRecursive(
            ContainerEventHandler container,
            GuiEventListener focused,
            McCommonGameBridge bridge,
            McVersionShim shim,
            List<IndexedWidget> out,
            Set<Object> seen,
            int depth
    ) {
        if (depth > 5 || out.size() >= MAX_WIDGETS) return;
        for (GuiEventListener child : container.children()) {
            if (child == null || out.size() >= MAX_WIDGETS) break;
            if (!seen.contains(child) && !(child instanceof AbstractWidget)) {
                int[] rect = null;
                try {
                    rect = shim.getListenerBounds(child);
                } catch (Throwable ignored) {
                }
                int x = rect != null ? rect[0] : ReflectUtil.asInt(ReflectUtil.invoke(child, "getX"), Integer.MIN_VALUE);
                int y = rect != null ? rect[1] : ReflectUtil.asInt(ReflectUtil.invoke(child, "getY"), Integer.MIN_VALUE);
                int w = rect != null ? rect[2] : ReflectUtil.asInt(ReflectUtil.invoke(child, "getWidth"), 0);
                int h = rect != null ? rect[3] : ReflectUtil.asInt(ReflectUtil.invoke(child, "getHeight"), 0);
                if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE && w > 0 && h > 0 && seen.add(child)) {
                    String clsName = child.getClass().getName();
                    String simpleLc = child.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                    List<String> tips = extractWidgetTooltips(child, bridge);
                    String text = "";
                    Object msg = ReflectUtil.invoke(child, "getMessage");
                    if (msg instanceof Component c) text = c.getString();
                    if (text.isEmpty() && !tips.isEmpty()) text = tips.get(0);
                    boolean isFoc = child == focused || ReflectUtil.asBoolean(ReflectUtil.invoke(child, "isFocused"), false);
                    out.add(new IndexedWidget(
                            out.size(), child, null, detectFrameworkFromPackage(clsName, "custom"),
                            classifyWidgetType(simpleLc.contains("edit") || simpleLc.contains("text"), simpleLc),
                            "", text, x, y, w, h, true, true, isFoc, tips));
                }
            }
            if (child instanceof ContainerEventHandler sub) {
                collectGenericListenersRecursive(sub, focused, bridge, shim, out, seen, depth + 1);
            }
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    static List<String> extractWidgetTooltips(Object widget, McCommonGameBridge bridge) {
        List<String> lines = new ArrayList<>();
        if (widget == null) return lines;

        // 1. Standard MC 1.19.3+ AbstractWidget.getTooltip() (accessed reflectively for 1.18.2/1.19.2 safety)
        if (widget instanceof AbstractWidget aw) {
            try {
                Object tt = ReflectUtil.invoke(aw, "getTooltip");
                if (tt != null) {
                    Object msg = ReflectUtil.getField(tt, "message");
                    if (msg instanceof Component c) {
                        addSplitLines(lines, c.getString());
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Common mod tooltip methods (Create, AE2, Mekanism, SophisticatedCore, IE, etc.)
        if (lines.isEmpty()) {
            for (String method : new String[]{
                    "getTooltipMessage", "getToolTip", "getTooltipLines", "getTooltipText",
                    "getComponentTooltip", "getTooltip"
            }) {
                Object res = ReflectUtil.invoke(widget, method);
                if (res == null) continue;
                if (res instanceof Component c) {
                    addSplitLines(lines, c.getString());
                } else if (res instanceof Iterable<?> iter) {
                    for (Object item : iter) {
                        if (item instanceof Component c) addSplitLines(lines, c.getString());
                        else if (item instanceof String s) addSplitLines(lines, s);
                    }
                } else {
                    Object msg = ReflectUtil.getField(res, "message");
                    if (msg instanceof Component c) addSplitLines(lines, c.getString());
                }
                if (!lines.isEmpty()) break;
            }
        }

        // 3. Direct tooltip field fallback (SophisticatedCore Button, etc.)
        if (lines.isEmpty()) {
            Object field = ReflectUtil.getField(widget, "tooltip");
            if (field instanceof Component c) {
                addSplitLines(lines, c.getString());
            } else if (field instanceof Iterable<?> iter) {
                for (Object item : iter) {
                    if (item instanceof Component c) addSplitLines(lines, c.getString());
                }
            }
        }

        return lines;
    }

    private static void addSplitLines(List<String> out, String raw) {
        if (raw == null || raw.isBlank()) return;
        for (String part : raw.split("\\r?\\n")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
    }

    private static List<String> extractComponentList(Object listObj) {
        List<String> lines = new ArrayList<>();
        if (listObj instanceof Iterable<?> iter) {
            for (Object item : iter) {
                if (item instanceof Component c) addSplitLines(lines, c.getString());
                else if (item != null) addSplitLines(lines, item.toString());
            }
        }
        return lines;
    }

    private static String formattedCharSeqToString(Object fcs) {
        if (fcs == null) return "";
        if (fcs instanceof Component c) return c.getString();
        StringBuilder sb = new StringBuilder();
        try {
            if (fcs instanceof net.minecraft.util.FormattedCharSequence seq) {
                seq.accept((idx, style, codePoint) -> {
                    sb.appendCodePoint(codePoint);
                    return true;
                });
                return sb.toString().trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void addTooltipsJson(JsonObject target, List<String> tips) {
        if (tips == null || tips.isEmpty()) return;
        JsonArray arr = new JsonArray();
        for (String line : tips) arr.add(line);
        target.add("tooltips", arr);
    }

    private static String resolveFluidVariantId(McVersionShim shim, Object fluidOrVariant) {
        if (fluidOrVariant == null) return null;
        try {
            Object fluid = ReflectUtil.invoke(fluidOrVariant, "getFluid");
            if (fluid == null) fluid = fluidOrVariant;
            if (fluid instanceof net.minecraft.world.level.material.Fluid fl) {
                return shim.getFluidId(fl);
            }
            Object key = ReflectUtil.invoke(fluidOrVariant, "getRegistryName");
            if (key != null) return key.toString();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String detectFrameworkFromPackage(String clsName, String fallback) {
        if (clsName.contains("mekanism")) return "mekanism";
        if (clsName.contains("appeng")) return "ae2";
        if (clsName.contains("create")) return "create";
        if (clsName.contains("titanium")) return "titanium";
        if (clsName.contains("sophisticated")) return "sophisticatedcore";
        if (clsName.contains("wispforest.owo")) return "owo";
        if (clsName.contains("immersiveengineering")) return "immersiveengineering";
        if (clsName.contains("modern_industrialization")) return "modern_industrialization";
        if (clsName.contains("yacl")) return "yacl";
        if (clsName.contains("clothconfig")) return "cloth_config";
        return fallback;
    }

    private static String classifyWidgetType(boolean isEditBox, String clsLc) {
        if (isEditBox) return "edit_box";
        if (clsLc.contains("gauge") || clsLc.contains("fluid") || clsLc.contains("chemical") || clsLc.contains("gas") || clsLc.contains("tank")) {
            return "fluid_tank";
        }
        if (clsLc.contains("energy") || clsLc.contains("power")) return "energy_bar";
        if (clsLc.contains("progress")) return "progress";
        if (clsLc.contains("tab")) return "tab";
        if (clsLc.contains("button") || clsLc.contains("switch") || clsLc.contains("toggle")) return "button";
        if (clsLc.contains("checkbox")) return "checkbox";
        if (clsLc.contains("slider") || clsLc.contains("scroll")) return "slider";
        if (clsLc.contains("label")) return "label";
        if (clsLc.contains("slot")) return "slot_widget";
        return "widget";
    }
}
