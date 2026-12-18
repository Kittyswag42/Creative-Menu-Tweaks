package com.kittyswag.creativetaborganizer;

import com.kittyswag.creativetaborganizer.OrganizerConfig.Entry;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;
import net.neoforged.neoforge.common.CreativeModeTabRegistry;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All the screen-side behaviour: rebuilding the tab pages, drag and drop, popups and renaming. */
public final class ScreenHooks {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int TAB_W = 26;
    private static final int TAB_H = 32;
    private static final int ACCENT = 0xFF55A5FF;

    private static Field pagesField;
    private static Field selectedField;
    private static boolean enabled = true;

    private static final Map<String, FolderTab> FOLDERS = new HashMap<>();
    private static Map<String, CreativeModeTab> allTabs = new LinkedHashMap<>();
    private static final Map<String, List<ItemStack>> FOLDER_ICONS = new HashMap<>();
    private static String openFolder;
    private static int lastPage;

    private static CreativeModeTab pressTab;
    private static double pressX;
    private static double pressY;
    private static boolean dragging;
    private static boolean swallowRelease;
    private static long lastFlip;

    private static Popup popup;
    private static FolderTab renaming;
    private static EditBox renameBox;
    private static Button prevBtn;
    private static Button nextBtn;

    private record Option(String label, Runnable action) {
    }

    private static final class Popup {
        final int x;
        final int y;
        final List<Option> options;
        static final int W = 92;
        static final int ROW = 14;

        Popup(int x, int y, List<Option> options) {
            this.x = x;
            this.y = y;
            this.options = options;
        }

        int height() {
            return options.size() * ROW;
        }

        Option optionAt(double mx, double my) {
            if (mx < x || mx >= x + W || my < y || my >= y + height()) return null;
            return options.get((int) ((my - y) / ROW));
        }
    }

    static {
        try {
            pagesField = CreativeModeInventoryScreen.class.getDeclaredField("pages");
            pagesField.setAccessible(true);
            selectedField = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
            selectedField.setAccessible(true);
        } catch (Throwable t) {
            enabled = false;
            LOG.error("Creative Tab Organizer could not reach the creative screen and is turned off", t);
        }
    }

    private ScreenHooks() {
    }

    private static void fail(Throwable t) {
        enabled = false;
        LOG.error("Creative Tab Organizer hit an error and turned itself off for this session", t);
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static List<CreativeTabsScreenPage> pages(CreativeModeInventoryScreen s) throws IllegalAccessException {
        return (List<CreativeTabsScreenPage>) pagesField.get(s);
    }

    private static CreativeModeTab selected() {
        try {
            return (CreativeModeTab) selectedField.get(null);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String idOf(CreativeModeTab tab) {
        if (tab instanceof FolderTab) return null;
        ResourceLocation id = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
        return id == null ? null : id.toString();
    }

    private static String keyOf(CreativeModeTab tab) {
        if (tab instanceof FolderTab f) return "f:" + f.folderId;
        return "t:" + idOf(tab);
    }

    private static boolean isManaged(CreativeModeTab tab) {
        if (tab instanceof FolderTab) return true;
        if (CreativeModeTabRegistry.getDefaultTabs().contains(tab)) return false;
        return idOf(tab) != null;
    }

    private static String containingFolder(CreativeModeTab tab) {
        String id = idOf(tab);
        return id == null ? null : OrganizerConfig.folderOf(id);
    }

    private static Map<String, CreativeModeTab> collectTabs() {
        Map<String, CreativeModeTab> m = new LinkedHashMap<>();
        for (CreativeModeTab t : CreativeModeTabRegistry.getSortedCreativeModeTabs()) {
            if (!t.hasAnyItems()) continue;
            String id = idOf(t);
            if (id != null) m.put(id, t);
        }
        return m;
    }

    // ------------------------------------------------------------------ tab geometry (mirrors the vanilla screen)

    private static int tabX(CreativeModeInventoryScreen s, CreativeModeTab t) {
        int col = s.getCurrentPage().getColumn(t);
        int k = 27 * col;
        if (t.isAlignedRight()) k = s.getXSize() - 27 * (7 - col) + 1;
        return s.getGuiLeft() + k;
    }

    private static int tabY(CreativeModeInventoryScreen s, CreativeModeTab t) {
        return s.getGuiTop() + (s.getCurrentPage().isTop(t) ? -32 : s.getYSize());
    }

    private static int iconY(CreativeModeInventoryScreen s, CreativeModeTab t) {
        boolean top = s.getCurrentPage().isTop(t);
        int k = s.getGuiTop() - (top ? 28 : -(s.getYSize() - 4));
        return k + 8 + (top ? 1 : -1);
    }

    private static CreativeModeTab tabAt(CreativeModeInventoryScreen s, double mx, double my) {
        for (CreativeModeTab t : s.getCurrentPage().getVisibleTabs()) {
            int x = tabX(s, t);
            int y = tabY(s, t);
            if (mx >= x && mx <= x + TAB_W && my >= y && my <= y + TAB_H) return t;
        }
        return null;
    }

    // ------------------------------------------------------------------ rebuilding the pages

    private static void rebuild(CreativeModeInventoryScreen s, CreativeModeTab anchor, boolean autoOpen) {
        if (!enabled) return;
        try {
            allTabs = collectTabs();
            OrganizerConfig.normalize(allTabs);
            List<Entry> layout = OrganizerConfig.layout();

            if (autoOpen && openFolder == null) {
                CreativeModeTab sel = selected();
                String sid = sel == null ? null : idOf(sel);
                String f = sid == null ? null : OrganizerConfig.folderOf(sid);
                if (f != null) openFolder = f;
            }

            List<CreativeModeTab> flat = new ArrayList<>();
            Set<String> live = new HashSet<>();
            FOLDER_ICONS.clear();
            for (Entry e : layout) {
                if (e.id != null) {
                    final String fid = e.id;
                    final String fname = e.name;
                    FolderTab ft = FOLDERS.computeIfAbsent(fid, k -> FolderTab.create(k, fname));
                    ft.folderName = e.name;
                    live.add(fid);
                    flat.add(ft);
                    List<ItemStack> icons = new ArrayList<>();
                    for (String t : e.tabs) {
                        CreativeModeTab c = allTabs.get(t);
                        if (c == null) continue;
                        icons.add(c.getIconItem());
                        if (fid.equals(openFolder)) flat.add(c);
                    }
                    FOLDER_ICONS.put(fid, icons);
                } else {
                    CreativeModeTab t = allTabs.get(e.tab);
                    if (t != null) flat.add(t);
                }
            }
            FOLDERS.keySet().retainAll(live);
            if (openFolder != null && !live.contains(openFolder)) openFolder = null;

            List<CreativeTabsScreenPage> pages = pages(s);
            int oldIdx = pages.indexOf(s.getCurrentPage());
            if (oldIdx < 0) oldIdx = lastPage;
            pages.clear();
            for (int i = 0; i < flat.size(); i += 10) {
                pages.add(new CreativeTabsScreenPage(new ArrayList<>(flat.subList(i, Math.min(i + 10, flat.size())))));
            }
            if (pages.isEmpty()) pages.add(new CreativeTabsScreenPage(new ArrayList<>()));
            int idx = Math.max(0, Math.min(oldIdx, pages.size() - 1));
            CreativeModeTab focus = anchor != null ? anchor : selected();
            int at = focus == null ? -1 : flat.indexOf(focus);
            if (at >= 0) idx = at / 10;
            s.setCurrentPage(pages.get(idx));
            lastPage = idx;
            updateButtons(pages.size());
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void updateButtons(int pageCount) {
        boolean show = pageCount > 1;
        if (prevBtn != null) prevBtn.visible = show;
        if (nextBtn != null) nextBtn.visible = show;
    }

    private static void changePage(CreativeModeInventoryScreen s, int delta) {
        try {
            List<CreativeTabsScreenPage> p = pages(s);
            int i = Math.max(0, Math.min(p.size() - 1, p.indexOf(s.getCurrentPage()) + delta));
            s.setCurrentPage(p.get(i));
            lastPage = i;
        } catch (Throwable t) {
            fail(t);
        }
    }

    // ------------------------------------------------------------------ events

    public static void onInit(ScreenEvent.Init.Post e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            resetInteraction();
            for (GuiEventListener l : new ArrayList<>(e.getListenersList())) {
                if (l instanceof Button b && b.getY() == s.getGuiTop() - 50) {
                    String m = b.getMessage().getString();
                    if (m.equals("<") || m.equals(">")) e.removeListener(b);
                }
            }
            prevBtn = Button.builder(Component.literal("<"), b -> changePage(s, -1))
                    .pos(s.getGuiLeft(), s.getGuiTop() - 50).size(20, 20).build();
            nextBtn = Button.builder(Component.literal(">"), b -> changePage(s, 1))
                    .pos(s.getGuiLeft() + s.getXSize() - 20, s.getGuiTop() - 50).size(20, 20).build();
            e.addListener(prevBtn);
            e.addListener(nextBtn);
            rebuild(s, null, true);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void resetInteraction() {
        pressTab = null;
        dragging = false;
        swallowRelease = false;
        popup = null;
        renaming = null;
        renameBox = null;
    }

    public static void onPress(ScreenEvent.MouseButtonPressed.Pre e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            double mx = e.getMouseX();
            double my = e.getMouseY();
            int button = e.getButton();

            if (renaming != null) {
                if (inRenamePanel(s, mx, my)) {
                    renameBox.mouseClicked(mx, my, button);
                } else {
                    finishRename(s, true);
                    swallowRelease = true;
                }
                e.setCanceled(true);
                return;
            }
            if (popup != null) {
                Popup p = popup;
                popup = null;
                swallowRelease = true;
                e.setCanceled(true);
                Option o = button == 0 ? p.optionAt(mx, my) : null;
                if (o != null) o.action().run();
                return;
            }

            CreativeModeTab t = tabAt(s, mx, my);
            if (t == null || !isManaged(t)) {
                pressTab = null;
                return;
            }
            if (button == 1) {
                if (openContextMenu(s, t)) {
                    swallowRelease = true;
                    e.setCanceled(true);
                }
                return;
            }
            if (button == 0) {
                pressTab = t;
                pressX = mx;
                pressY = my;
                dragging = false;
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static void onDrag(ScreenEvent.MouseDragged.Pre e) {
        if (!enabled || pressTab == null || !(e.getScreen() instanceof CreativeModeInventoryScreen)) return;
        if (!dragging && Math.hypot(e.getMouseX() - pressX, e.getMouseY() - pressY) > 5) dragging = true;
        if (dragging) e.setCanceled(true);
    }

    public static void onRelease(ScreenEvent.MouseButtonReleased.Pre e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            if (swallowRelease) {
                swallowRelease = false;
                e.setCanceled(true);
                return;
            }
            if (e.getButton() != 0 || pressTab == null) return;
            CreativeModeTab pt = pressTab;
            boolean wasDrag = dragging;
            pressTab = null;
            dragging = false;
            if (wasDrag) {
                e.setCanceled(true);
                drop(s, pt, e.getMouseX(), e.getMouseY());
            } else if (pt instanceof FolderTab f && tabAt(s, e.getMouseX(), e.getMouseY()) == pt) {
                e.setCanceled(true);
                openFolder = f.folderId.equals(openFolder) ? null : f.folderId;
                rebuild(s, f, false);
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static void onKey(ScreenEvent.KeyPressed.Pre e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            if (renaming != null) {
                int k = e.getKeyCode();
                if (k == 257 || k == 335) {
                    finishRename(s, true);
                } else if (k == 256) {
                    finishRename(s, false);
                } else {
                    renameBox.keyPressed(k, e.getScanCode(), e.getModifiers());
                }
                e.setCanceled(true);
            } else if (popup != null && e.getKeyCode() == 256) {
                popup = null;
                e.setCanceled(true);
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static void onChar(ScreenEvent.CharacterTyped.Pre e) {
        if (!enabled || renaming == null || !(e.getScreen() instanceof CreativeModeInventoryScreen)) return;
        renameBox.charTyped(e.getCodePoint(), e.getModifiers());
        e.setCanceled(true);
    }

    // ------------------------------------------------------------------ actions

    private static void drop(CreativeModeInventoryScreen s, CreativeModeTab dragged, double mx, double my) {
        CreativeModeTab target = tabAt(s, mx, my);
        if (target == null || target == dragged || !isManaged(target)) return;

        String dk = keyOf(dragged);
        String tk = keyOf(target);
        double rel = (mx - tabX(s, target)) / TAB_W;
        boolean draggedIsFolder = dragged instanceof FolderTab;
        String targetFolder = containingFolder(target);
        String draggedFolder = containingFolder(dragged);

        if (draggedIsFolder && targetFolder != null && targetFolder.equals(((FolderTab) dragged).folderId)) return;

        boolean middle = rel >= 0.3 && rel <= 0.7;
        boolean canGroup = !draggedIsFolder && targetFolder == null;
        if (target instanceof FolderTab tf && draggedFolder != null && draggedFolder.equals(tf.folderId)) canGroup = false;

        if (!middle || !canGroup) {
            OrganizerConfig.moveRelative(dk, tk, rel >= 0.5);
            rebuild(s, dragged, false);
            return;
        }

        List<Option> options = new ArrayList<>();
        if (target instanceof FolderTab tf) {
            options.add(new Option("Add to folder", () -> {
                OrganizerConfig.addToFolder(tf.folderId, dk);
                openFolder = tf.folderId;
                rebuild(s, tf, false);
            }));
        } else {
            options.add(new Option("Create folder", () -> {
                String id = OrganizerConfig.createFolder(tk, dk);
                if (id == null) return;
                openFolder = id;
                rebuild(s, null, false);
                FolderTab f = FOLDERS.get(id);
                if (f != null) {
                    rebuild(s, f, false);
                    startRename(s, f);
                }
            }));
        }
        int px = Math.max(0, Math.min(tabX(s, target), s.width - Popup.W));
        boolean top = s.getCurrentPage().isTop(target);
        int h = options.size() * Popup.ROW;
        int py = top ? tabY(s, target) + TAB_H + 2 : tabY(s, target) - h - 2;
        popup = new Popup(px, py, options);
    }

    private static boolean openContextMenu(CreativeModeInventoryScreen s, CreativeModeTab t) {
        List<Option> options = new ArrayList<>();
        if (t instanceof FolderTab f) {
            options.add(new Option("Rename", () -> startRename(s, f)));
            options.add(new Option("Delete folder", () -> {
                OrganizerConfig.deleteFolder(f.folderId);
                if (f.folderId.equals(openFolder)) openFolder = null;
                rebuild(s, null, false);
            }));
        } else if (containingFolder(t) != null) {
            String id = idOf(t);
            options.add(new Option("Remove from folder", () -> {
                OrganizerConfig.removeFromFolder(id);
                rebuild(s, t, false);
            }));
        } else {
            return false;
        }
        int px = Math.max(0, Math.min(tabX(s, t), s.width - Popup.W));
        boolean top = s.getCurrentPage().isTop(t);
        int h = options.size() * Popup.ROW;
        int py = top ? tabY(s, t) + TAB_H + 2 : tabY(s, t) - h - 2;
        popup = new Popup(px, py, options);
        return true;
    }

    private static int panelX(CreativeModeInventoryScreen s) {
        return s.getGuiLeft() + (s.getXSize() - 140) / 2;
    }

    private static int panelY(CreativeModeInventoryScreen s) {
        return s.getGuiTop() + 40;
    }

    private static boolean inRenamePanel(CreativeModeInventoryScreen s, double mx, double my) {
        int x = panelX(s);
        int y = panelY(s);
        return mx >= x && mx < x + 140 && my >= y && my < y + 48;
    }

    private static void startRename(CreativeModeInventoryScreen s, FolderTab f) {
        renaming = f;
        Font font = Minecraft.getInstance().font;
        renameBox = new EditBox(font, panelX(s) + 6, panelY(s) + 22, 128, 14, Component.literal("Folder name"));
        renameBox.setMaxLength(24);
        renameBox.setValue(f.folderName);
        renameBox.setCanLoseFocus(false);
        renameBox.setFocused(true);
        renameBox.moveCursorToEnd(false);
        renameBox.setHighlightPos(0);
    }

    private static void finishRename(CreativeModeInventoryScreen s, boolean save) {
        FolderTab f = renaming;
        String value = renameBox == null ? "" : renameBox.getValue().trim();
        renaming = null;
        renameBox = null;
        if (save && f != null && !value.isEmpty()) {
            OrganizerConfig.rename(f.folderId, value);
            rebuild(s, f, false);
        }
    }

    // ------------------------------------------------------------------ drawing

    public static void onRender(ScreenEvent.Render.Post e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            GuiGraphics g = e.getGuiGraphics();
            int mx = e.getMouseX();
            int my = e.getMouseY();
            Font font = Minecraft.getInstance().font;
            List<CreativeModeTab> visible = s.getCurrentPage().getVisibleTabs();

            g.pose().pushPose();
            g.pose().translate(0, 0, 300);

            for (CreativeModeTab t : visible) {
                if (t instanceof FolderTab f) {
                    drawMini(g, FOLDER_ICONS.get(f.folderId), tabX(s, t) + 5, iconY(s, t));
                }
            }

            if (openFolder != null) {
                Entry open = null;
                for (Entry en : OrganizerConfig.layout()) if (openFolder.equals(en.id)) open = en;
                if (open != null) {
                    for (CreativeModeTab t : visible) {
                        boolean inGroup = t instanceof FolderTab f && f.folderId.equals(openFolder);
                        String id = idOf(t);
                        if (id != null && open.tabs.contains(id)) inGroup = true;
                        if (inGroup) g.renderOutline(tabX(s, t), tabY(s, t), TAB_W, TAB_H, ACCENT);
                    }
                }
            }

            if (dragging && pressTab != null) {
                CreativeModeTab target = tabAt(s, mx, my);
                if (target != null && target != pressTab && isManaged(target)) {
                    int x = tabX(s, target);
                    int y = tabY(s, target);
                    double rel = (mx - x) / (double) TAB_W;
                    if (rel < 0.3) {
                        g.fill(x - 1, y, x + 1, y + TAB_H, ACCENT);
                    } else if (rel > 0.7) {
                        g.fill(x + TAB_W - 1, y, x + TAB_W + 1, y + TAB_H, ACCENT);
                    } else {
                        g.renderOutline(x, y, TAB_W, TAB_H, ACCENT);
                    }
                }
                if (pressTab instanceof FolderTab pf) {
                    drawMini(g, FOLDER_ICONS.get(pf.folderId), mx - 8, my - 8);
                } else {
                    g.renderItem(pressTab.getIconItem(), mx - 8, my - 8);
                }
                long now = System.currentTimeMillis();
                if (now - lastFlip > 650) {
                    if (prevBtn != null && prevBtn.visible && prevBtn.isMouseOver(mx, my)) {
                        changePage(s, -1);
                        lastFlip = now;
                    } else if (nextBtn != null && nextBtn.visible && nextBtn.isMouseOver(mx, my)) {
                        changePage(s, 1);
                        lastFlip = now;
                    }
                }
            }

            if (popup != null) {
                Popup p = popup;
                g.fill(p.x - 1, p.y - 1, p.x + Popup.W + 1, p.y + p.height() + 1, 0xFF000000);
                g.fill(p.x, p.y, p.x + Popup.W, p.y + p.height(), 0xFF2B2B2B);
                for (int i = 0; i < p.options.size(); i++) {
                    int ry = p.y + i * Popup.ROW;
                    if (mx >= p.x && mx < p.x + Popup.W && my >= ry && my < ry + Popup.ROW) {
                        g.fill(p.x, ry, p.x + Popup.W, ry + Popup.ROW, 0xFF4A4A4A);
                    }
                    g.drawString(font, p.options.get(i).label(), p.x + 5, ry + 3, 0xFFFFFF);
                }
            }

            if (renaming != null && renameBox != null) {
                int x = panelX(s);
                int y = panelY(s);
                g.fill(x - 1, y - 1, x + 141, y + 49, 0xFF000000);
                g.fill(x, y, x + 140, y + 48, 0xFF2B2B2B);
                g.drawString(font, "Folder name", x + 6, y + 7, 0xFFFFFF);
                renameBox.render(g, mx, my, e.getPartialTick());
                g.drawString(font, "Enter to save, Esc to cancel", x + 6, y + 39, 0xFF9A9A9A);
            }

            g.pose().popPose();
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void drawMini(GuiGraphics g, List<ItemStack> icons, int x, int y) {
        if (icons == null) return;
        for (int i = 0; i < Math.min(4, icons.size()); i++) {
            g.pose().pushPose();
            g.pose().translate(x + (i % 2) * 8, y + (i / 2) * 8, 0);
            g.pose().scale(0.5F, 0.5F, 1.0F);
            g.renderItem(icons.get(i), 0, 0);
            g.pose().popPose();
        }
    }
}
