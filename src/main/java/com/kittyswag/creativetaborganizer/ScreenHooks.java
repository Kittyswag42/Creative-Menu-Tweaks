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
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ContainerScreenEvent;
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

/** All the screen-side behaviour: rebuilding the tab pages, drag and drop, popups, renaming and the slide animation. */
public final class ScreenHooks {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int TAB_W = 26;
    private static final int TAB_H = 32;
    private static final long ANIM_MS = 170;
    private static final int HIGHLIGHT = 0x50FFFFFF;
    private static final int DROP_FILL = 0x70FFFFFF;
    private static final float Z_UI = 500.0F;

    private static final ResourceLocation BTN = ResourceLocation.withDefaultNamespace("widget/button");
    private static final ResourceLocation BTN_HI = ResourceLocation.withDefaultNamespace("widget/button_highlighted");
    private static final String[] SPRITE_KIND = {"top_unselected", "top_selected", "bottom_unselected", "bottom_selected"};

    private static Field pagesField;
    private static Field selectedField;
    private static boolean enabled = true;

    private static final Map<String, FolderTab> FOLDERS = new HashMap<>();
    private static Map<String, CreativeModeTab> allTabs = new LinkedHashMap<>();
    private static final Map<String, List<ItemStack>> FOLDER_ICONS = new HashMap<>();
    private static final List<List<CreativeModeTab>> PAGE_TABS = new ArrayList<>();
    private static final List<SpacerTab> SPACERS = new ArrayList<>();
    private static final Map<ResourceLocation, int[]> SPRITE_BOUNDS = new HashMap<>();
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
    private static Anim anim;

    private record Option(String label, Runnable action) {
    }

    private record Moving(CreativeModeTab tab, int fromX, int toX, boolean top, int col, boolean clip) {
    }

    private static final class Anim {
        long start = System.currentTimeMillis();
        int pageIdx;
        CreativeTabsScreenPage real;
        CreativeTabsScreenPage fake;
        List<Moving> items = new ArrayList<>();
        int clipX = Integer.MIN_VALUE;
        String group;
    }

    private static final class Popup {
        static final int W = 96;
        static final int PAD = 4;
        static final int BH = 16;
        static final int GAP = 2;
        final int x;
        final int y;
        final List<Option> options;

        Popup(int x, int y, List<Option> options) {
            this.x = x;
            this.y = y;
            this.options = options;
        }

        static int heightFor(int n) {
            return PAD * 2 + n * BH + (n - 1) * GAP;
        }

        int height() {
            return heightFor(options.size());
        }

        int buttonY(int i) {
            return y + PAD + i * (BH + GAP);
        }

        Option optionAt(double mx, double my) {
            for (int i = 0; i < options.size(); i++) {
                int by = buttonY(i);
                if (mx >= x + PAD && mx < x + W - PAD && my >= by && my < by + BH) return options.get(i);
            }
            return null;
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

    private static void click() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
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
        if (tab instanceof FolderTab || tab instanceof SpacerTab) return null;
        ResourceLocation id = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
        return id == null ? null : id.toString();
    }

    private static String keyOf(CreativeModeTab tab) {
        if (tab instanceof FolderTab f) return "f:" + f.folderId;
        return "t:" + idOf(tab);
    }

    private static boolean isManaged(CreativeModeTab tab) {
        if (tab instanceof FolderTab) return true;
        if (tab instanceof SpacerTab) return false;
        if (CreativeModeTabRegistry.getDefaultTabs().contains(tab)) return false;
        return idOf(tab) != null;
    }

    private static String containingFolder(CreativeModeTab tab) {
        String id = idOf(tab);
        return id == null ? null : OrganizerConfig.folderOf(id);
    }

    private static Entry folderEntry(String id) {
        if (id == null) return null;
        for (Entry e : OrganizerConfig.layout()) if (id.equals(e.id)) return e;
        return null;
    }

    /** True for an open folder and the tabs inside it. */
    private static boolean inOpenGroup(CreativeModeTab t, String group) {
        if (group == null) return false;
        if (t instanceof FolderTab f) return f.folderId.equals(group);
        Entry e = folderEntry(group);
        String id = idOf(t);
        return e != null && id != null && e.tabs.contains(id);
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

    private static int xFor(CreativeModeInventoryScreen s, CreativeModeTab t, int col) {
        int k = 27 * col;
        if (t.isAlignedRight()) k = s.getXSize() - 27 * (7 - col) + 1;
        return s.getGuiLeft() + k;
    }

    private static int tabX(CreativeModeInventoryScreen s, CreativeModeTab t) {
        return xFor(s, t, s.getCurrentPage().getColumn(t));
    }

    private static int tabY(CreativeModeInventoryScreen s, CreativeModeTab t) {
        return s.getGuiTop() + (s.getCurrentPage().isTop(t) ? -32 : s.getYSize());
    }

    private static int spriteY(CreativeModeInventoryScreen s, boolean top) {
        return top ? s.getGuiTop() - 28 : s.getGuiTop() + s.getYSize() - 4;
    }

    private static int iconYFor(CreativeModeInventoryScreen s, boolean top) {
        return spriteY(s, top) + 8 + (top ? 1 : -1);
    }

    private static ResourceLocation sprite(boolean top, boolean sel, int col) {
        int n = Math.max(0, Math.min(6, col)) + 1;
        return ResourceLocation.withDefaultNamespace("container/creative_inventory/tab_" + SPRITE_KIND[(top ? 0 : 2) + (sel ? 1 : 0)] + "_" + n);
    }

    /** The opaque part of a tab sprite, in GUI pixels relative to where the 26x32 sprite is drawn. */
    private static int[] spriteBounds(ResourceLocation rl, boolean top) {
        return SPRITE_BOUNDS.computeIfAbsent(rl, key -> {
            try {
                TextureAtlasSprite sp = Minecraft.getInstance().getGuiSprites().getSprite(key);
                SpriteContents c = sp.contents();
                int w = c.width();
                int h = c.height();
                int x0 = w, y0 = h, x1 = -1, y1 = -1;
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        if (!c.isTransparent(0, x, y)) {
                            x0 = Math.min(x0, x);
                            y0 = Math.min(y0, y);
                            x1 = Math.max(x1, x);
                            y1 = Math.max(y1, y);
                        }
                    }
                }
                if (x1 >= 0) {
                    return new int[]{x0 * TAB_W / w, y0 * TAB_H / h, (x1 + 1) * TAB_W / w, (y1 + 1) * TAB_H / h};
                }
            } catch (Throwable t) {
                LOG.debug("Could not measure tab sprite {}", key, t);
            }
            return top ? new int[]{0, 2, TAB_W, TAB_H} : new int[]{0, 0, TAB_W, TAB_H - 2};
        });
    }

    /** The visible face of a tab (the part not covered by the inventory panel). */
    private static int[] faceBox(CreativeModeInventoryScreen s, int x, boolean top, int col, boolean sel) {
        int[] b = spriteBounds(sprite(top, sel, col), top);
        int sy = spriteY(s, top);
        int x0 = x + b[0];
        int x1 = x + b[2];
        int y0 = sy + b[1];
        int y1 = sy + b[3];
        if (top) {
            y1 = Math.min(y1, s.getGuiTop());
        } else {
            y0 = Math.max(y0, s.getGuiTop() + s.getYSize());
        }
        return new int[]{x0, y0, x1, y1};
    }

    private static void fillFace(GuiGraphics g, CreativeModeInventoryScreen s, int x, boolean top, int col, boolean sel, int color) {
        int[] f = faceBox(s, x, top, col, sel);
        // stay inside the tab's dark outline, but run right up to the panel edge
        if (top) {
            g.fill(f[0] + 1, f[1] + 1, f[2] - 1, f[3], color);
        } else {
            g.fill(f[0] + 1, f[1], f[2] - 1, f[3] - 1, color);
        }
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
            finishAnim(s);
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
            PAGE_TABS.clear();
            for (int i = 0; i < flat.size(); i += 10) {
                List<CreativeModeTab> chunk = new ArrayList<>(flat.subList(i, Math.min(i + 10, flat.size())));
                PAGE_TABS.add(chunk);
                pages.add(new CreativeTabsScreenPage(chunk));
            }
            if (pages.isEmpty()) {
                PAGE_TABS.add(new ArrayList<>());
                pages.add(new CreativeTabsScreenPage(new ArrayList<>()));
            }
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

    /** Where each tab on the current page sits: x, top (1/0), column. */
    private static Map<CreativeModeTab, int[]> snapshot(CreativeModeInventoryScreen s) {
        Map<CreativeModeTab, int[]> m = new HashMap<>();
        if (lastPage < 0 || lastPage >= PAGE_TABS.size()) return m;
        List<CreativeModeTab> tabs = PAGE_TABS.get(lastPage);
        for (int i = 0; i < tabs.size(); i++) {
            CreativeModeTab t = tabs.get(i);
            int col = i < 5 ? i : i - 5;
            m.put(t, new int[]{xFor(s, t, col), i < 5 ? 1 : 0, col});
        }
        return m;
    }

    /**
     * Rebuilds the pages, then slides tabs from where they were to where they now are.
     * When a folder opens its tabs come out from under it; when it closes they slide back in.
     */
    private static void animatedRebuild(CreativeModeInventoryScreen s, CreativeModeTab anchor, String toggled, boolean opening) {
        Map<CreativeModeTab, int[]> before = snapshot(s);
        int pageBefore = lastPage;
        Entry toggledEntry = folderEntry(toggled);
        Set<String> toggledTabs = toggledEntry == null ? Set.of() : new HashSet<>(toggledEntry.tabs);
        rebuild(s, anchor, false);
        if (!enabled || lastPage != pageBefore) return;
        try {
            List<CreativeModeTab> now = PAGE_TABS.get(lastPage);
            Anim a = new Anim();
            a.pageIdx = lastPage;
            a.group = openFolder;

            int folderX = Integer.MIN_VALUE;
            boolean folderTop = true;
            int folderIdx = -1;
            for (int i = 0; i < now.size(); i++) {
                if (now.get(i) instanceof FolderTab f && f.folderId.equals(toggled)) {
                    folderIdx = i;
                    folderTop = i < 5;
                    folderX = xFor(s, f, folderTop ? i : i - 5);
                }
            }
            if (folderIdx >= 0) a.clipX = folderX + TAB_W;

            boolean moves = false;
            for (int i = 0; i < now.size(); i++) {
                CreativeModeTab t = now.get(i);
                boolean top = i < 5;
                int col = top ? i : i - 5;
                int toX = xFor(s, t, col);
                int fromX = toX;
                boolean clip = false;
                int[] old = before.get(t);
                String id = idOf(t);
                if (old != null) {
                    if ((old[1] == 1) == top) fromX = old[0];
                } else if (opening && id != null && toggledTabs.contains(id) && folderIdx >= 0 && folderTop == top) {
                    fromX = folderX;
                    clip = true;
                }
                if (fromX != toX) moves = true;
                a.items.add(new Moving(t, fromX, toX, top, col, clip));
            }
            if (!opening && folderIdx >= 0) {
                for (Map.Entry<CreativeModeTab, int[]> e : before.entrySet()) {
                    CreativeModeTab t = e.getKey();
                    String id = idOf(t);
                    int[] old = e.getValue();
                    if (now.contains(t) || id == null || !toggledTabs.contains(id)) continue;
                    if ((old[1] == 1) != folderTop) continue;
                    a.items.add(0, new Moving(t, old[0], folderX, folderTop, old[2], true));
                    moves = true;
                }
            }
            if (!moves) return;

            List<CreativeModeTab> fakeTabs = new ArrayList<>();
            while (SPACERS.size() < now.size()) SPACERS.add(SpacerTab.create());
            for (int i = 0; i < now.size(); i++) fakeTabs.add(SPACERS.get(i));
            List<CreativeTabsScreenPage> pages = pages(s);
            a.real = pages.get(lastPage);
            a.fake = new CreativeTabsScreenPage(fakeTabs);
            pages.set(lastPage, a.fake);
            s.setCurrentPage(a.fake);
            anim = a;
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void finishAnim(CreativeModeInventoryScreen s) {
        Anim a = anim;
        if (a == null) return;
        anim = null;
        try {
            List<CreativeTabsScreenPage> pages = pages(s);
            if (a.pageIdx < pages.size() && pages.get(a.pageIdx) == a.fake) pages.set(a.pageIdx, a.real);
            if (s.getCurrentPage() == a.fake) s.setCurrentPage(a.real);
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
            finishAnim(s);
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
            anim = null;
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
                e.setCanceled(true);
                swallowRelease = true;
                if (inRenamePanel(s, mx, my)) {
                    if (button == 0 && overDone(s, mx, my)) {
                        click();
                        finishRename(s, true);
                    } else if (button == 0 && overCancel(s, mx, my)) {
                        click();
                        finishRename(s, false);
                    } else {
                        renameBox.mouseClicked(mx, my, button);
                    }
                } else {
                    finishRename(s, true);
                }
                return;
            }
            if (popup != null) {
                Popup p = popup;
                popup = null;
                swallowRelease = true;
                e.setCanceled(true);
                Option o = button == 0 ? p.optionAt(mx, my) : null;
                if (o != null) {
                    click();
                    o.action().run();
                }
                return;
            }

            CreativeModeTab t = tabAt(s, mx, my);
            if (anim != null) {
                // tabs are moving; ignore clicks on them until they settle
                if (t != null && !(CreativeModeTabRegistry.getDefaultTabs().contains(t))) {
                    swallowRelease = true;
                    e.setCanceled(true);
                }
                return;
            }
            if (t == null || !isManaged(t)) {
                pressTab = null;
                return;
            }
            if (button == 1) {
                if (openContextMenu(s, t)) {
                    click();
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
                return;
            }
            if (tabAt(s, e.getMouseX(), e.getMouseY()) != pt) return;
            if (pt instanceof FolderTab f) {
                e.setCanceled(true);
                click();
                boolean opening = !f.folderId.equals(openFolder);
                String closing = openFolder;
                if (opening && closing != null) {
                    // switching folders: close the other one without a slide, then open this one
                    openFolder = null;
                    rebuild(s, f, false);
                }
                openFolder = opening ? f.folderId : null;
                animatedRebuild(s, f, f.folderId, opening);
            } else if (containingFolder(pt) != null) {
                click();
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
            animatedRebuild(s, dragged, null, false);
            return;
        }

        List<Option> options = new ArrayList<>();
        if (target instanceof FolderTab tf) {
            options.add(new Option("Add to folder", () -> {
                OrganizerConfig.addToFolder(tf.folderId, dk);
                boolean wasOpen = tf.folderId.equals(openFolder);
                openFolder = tf.folderId;
                animatedRebuild(s, tf, tf.folderId, !wasOpen);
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
        popup = placePopup(s, target, options);
    }

    private static Popup placePopup(CreativeModeInventoryScreen s, CreativeModeTab t, List<Option> options) {
        int px = Math.max(0, Math.min(tabX(s, t), s.width - Popup.W));
        boolean top = s.getCurrentPage().isTop(t);
        int h = Popup.heightFor(options.size());
        int py = top ? tabY(s, t) + TAB_H + 2 : tabY(s, t) - h - 2;
        return new Popup(px, py, options);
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
                animatedRebuild(s, t, null, false);
            }));
        } else {
            return false;
        }
        popup = placePopup(s, t, options);
        return true;
    }

    private static final int RW = 150;
    private static final int RH = 60;

    private static int panelX(CreativeModeInventoryScreen s) {
        return s.getGuiLeft() + (s.getXSize() - RW) / 2;
    }

    private static int panelY(CreativeModeInventoryScreen s) {
        return s.getGuiTop() + 36;
    }

    private static boolean inRenamePanel(CreativeModeInventoryScreen s, double mx, double my) {
        int x = panelX(s);
        int y = panelY(s);
        return mx >= x && mx < x + RW && my >= y && my < y + RH;
    }

    private static boolean overDone(CreativeModeInventoryScreen s, double mx, double my) {
        int x = panelX(s) + 7;
        int y = panelY(s) + 38;
        return mx >= x && mx < x + 66 && my >= y && my < y + 16;
    }

    private static boolean overCancel(CreativeModeInventoryScreen s, double mx, double my) {
        int x = panelX(s) + 77;
        int y = panelY(s) + 38;
        return mx >= x && mx < x + 66 && my >= y && my < y + 16;
    }

    private static void startRename(CreativeModeInventoryScreen s, FolderTab f) {
        renaming = f;
        Font font = Minecraft.getInstance().font;
        renameBox = new EditBox(font, panelX(s) + 7, panelY(s) + 17, RW - 14, 16, Component.literal("Folder name"));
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

    private static float ease(float t) {
        float u = 1.0F - t;
        return 1.0F - u * u * u;
    }

    /**
     * Runs right after the vanilla tabs and panel are drawn, before tooltips, so tooltips stay on top.
     * Draws folder icons, the open-folder highlight, drop hints, and the moving tabs while animating.
     */
    public static void onBackground(ContainerScreenEvent.Render.Background e) {
        if (!enabled || !(e.getContainerScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            GuiGraphics g = e.getGuiGraphics();
            CreativeModeTab sel = selected();
            Anim a = anim;
            if (a != null) {
                float t = Math.min(1.0F, (System.currentTimeMillis() - a.start) / (float) ANIM_MS);
                float k = ease(t);
                for (Moving m : a.items) {
                    int x = Math.round(m.fromX() + (m.toX() - m.fromX()) * k);
                    drawTab(g, s, m.tab(), x, m.top(), m.col(), m.tab() == sel, m.clip() ? a.clipX : Integer.MIN_VALUE, inOpenGroup(m.tab(), a.group));
                }
                if (t >= 1.0F) finishAnim(s);
                return;
            }

            for (CreativeModeTab t : s.getCurrentPage().getVisibleTabs()) {
                if (!isManaged(t)) continue;
                boolean top = s.getCurrentPage().isTop(t);
                int col = s.getCurrentPage().getColumn(t);
                int x = tabX(s, t);
                boolean isSel = t == sel;
                if (inOpenGroup(t, openFolder)) {
                    fillFace(g, s, x, top, col, isSel, HIGHLIGHT);
                    if (!(t instanceof FolderTab)) drawIcon(g, s, t, x, top);
                }
                if (t instanceof FolderTab f) drawMini(g, FOLDER_ICONS.get(f.folderId), x + 5, iconYFor(s, top), 100);
            }

            if (dragging && pressTab != null) {
                int mx = e.getMouseX();
                int my = e.getMouseY();
                CreativeModeTab target = tabAt(s, mx, my);
                if (target != null && target != pressTab && isManaged(target)) {
                    boolean top = s.getCurrentPage().isTop(target);
                    int col = s.getCurrentPage().getColumn(target);
                    int x = tabX(s, target);
                    int[] f = faceBox(s, x, top, col, target == sel);
                    double rel = (mx - x) / (double) TAB_W;
                    if (rel < 0.3) {
                        g.fill(f[0] - 2, f[1], f[0], f[3], 0xFFFFFFFF);
                    } else if (rel > 0.7) {
                        g.fill(f[2], f[1], f[2] + 2, f[3], 0xFFFFFFFF);
                    } else {
                        fillFace(g, s, x, top, col, target == sel, DROP_FILL);
                        if (target instanceof FolderTab tf) {
                            drawMini(g, FOLDER_ICONS.get(tf.folderId), x + 5, iconYFor(s, top), 100);
                        } else {
                            drawIcon(g, s, target, x, top);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void drawIcon(GuiGraphics g, CreativeModeInventoryScreen s, CreativeModeTab t, int x, boolean top) {
        g.pose().pushPose();
        g.pose().translate(0.0F, 0.0F, 100.0F);
        g.renderItem(t.getIconItem(), x + 5, iconYFor(s, top));
        g.pose().popPose();
    }

    /** Draws one tab the way vanilla does, at any x, for the slide animation. */
    private static void drawTab(GuiGraphics g, CreativeModeInventoryScreen s, CreativeModeTab t, int x, boolean top, int col,
                                boolean sel, int clipX, boolean highlight) {
        int x0 = clipX == Integer.MIN_VALUE ? 0 : clipX;
        int y0 = 0;
        int y1 = s.height;
        if (!sel) {
            // unselected tabs tuck under the panel; keep them off it
            if (top) {
                y1 = s.getGuiTop();
            } else {
                y0 = s.getGuiTop() + s.getYSize();
            }
        }
        if (x0 >= s.width) return;
        g.enableScissor(x0, y0, s.width, y1);
        try {
            g.blitSprite(sprite(top, sel, col), x, spriteY(s, top), TAB_W, TAB_H);
            if (highlight) fillFace(g, s, x, top, col, sel, HIGHLIGHT);
            if (t instanceof FolderTab f) {
                drawMini(g, FOLDER_ICONS.get(f.folderId), x + 5, iconYFor(s, top), 100);
            } else {
                drawIcon(g, s, t, x, top);
            }
        } finally {
            g.disableScissor();
        }
    }

    /** Popups, the rename box and the dragged icon: drawn last, above everything including tooltips. */
    public static void onRender(ScreenEvent.Render.Post e) {
        if (!enabled || !(e.getScreen() instanceof CreativeModeInventoryScreen s)) return;
        try {
            GuiGraphics g = e.getGuiGraphics();
            int mx = e.getMouseX();
            int my = e.getMouseY();
            Font font = Minecraft.getInstance().font;

            g.pose().pushPose();
            g.pose().translate(0, 0, Z_UI);

            if (dragging && pressTab != null) {
                if (pressTab instanceof FolderTab pf) {
                    drawMini(g, FOLDER_ICONS.get(pf.folderId), mx - 8, my - 8, 0);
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
                drawPanel(g, p.x, p.y, Popup.W, p.height());
                for (int i = 0; i < p.options.size(); i++) {
                    int bx = p.x + Popup.PAD;
                    int by = p.buttonY(i);
                    int bw = Popup.W - Popup.PAD * 2;
                    boolean hover = mx >= bx && mx < bx + bw && my >= by && my < by + Popup.BH;
                    drawButton(g, font, p.options.get(i).label(), bx, by, bw, Popup.BH, hover);
                }
            }

            if (renaming != null && renameBox != null) {
                int x = panelX(s);
                int y = panelY(s);
                drawPanel(g, x, y, RW, RH);
                g.drawString(font, "Folder name", x + 7, y + 6, 0xFF404040, false);
                renameBox.render(g, mx, my, e.getPartialTick());
                drawButton(g, font, "Done", x + 7, y + 38, 66, 16, overDone(s, mx, my));
                drawButton(g, font, "Cancel", x + 77, y + 38, 66, 16, overCancel(s, mx, my));
            }

            g.pose().popPose();
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** A small panel in the style of the vanilla inventory: light grey with a bevelled edge. */
    private static void drawPanel(GuiGraphics g, int x, int y, int w, int h) {
        int black = 0xFF000000;
        g.fill(x + 1, y, x + w - 1, y + 1, black);
        g.fill(x + 1, y + h - 1, x + w - 1, y + h, black);
        g.fill(x, y + 1, x + 1, y + h - 1, black);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, black);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFFC6C6C6);
        g.fill(x + 1, y + 1, x + w - 2, y + 2, 0xFFFFFFFF);
        g.fill(x + 1, y + 1, x + 2, y + h - 2, 0xFFFFFFFF);
        g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, 0xFF555555);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 1, 0xFF555555);
    }

    private static void drawButton(GuiGraphics g, Font font, String label, int x, int y, int w, int h, boolean hover) {
        g.blitSprite(hover ? BTN_HI : BTN, x, y, w, h);
        g.drawCenteredString(font, label, x + w / 2, y + (h - 8) / 2, 0xFFFFFFFF);
    }

    private static void drawMini(GuiGraphics g, List<ItemStack> icons, int x, int y, float z) {
        if (icons == null) return;
        for (int i = 0; i < Math.min(4, icons.size()); i++) {
            g.pose().pushPose();
            g.pose().translate(x + (i % 2) * 8, y + (i / 2) * 8, z);
            g.pose().scale(0.5F, 0.5F, 1.0F);
            g.renderItem(icons.get(i), 0, 0);
            g.pose().popPose();
        }
    }
}
