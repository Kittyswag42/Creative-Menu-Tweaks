package com.kittyswag.creativemenutweaks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Holds the saved tab layout (one file, shared by every world) and the edit operations on it.
 * A layout is an ordered list of top-level entries; each is either a plain tab or a folder of tabs.
 * Tab references are creative tab registry ids such as "minecraft:building_blocks".
 */
public final class OrganizerConfig {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class Entry {
        /** Set for a plain tab. */
        public String tab;
        /** Set for a folder. */
        public String id;
        public String name;
        public List<String> tabs;
    }

    private static final class Data {
        List<Entry> layout = new ArrayList<>();
    }

    private static Data data = new Data();
    private static boolean loaded;

    private OrganizerConfig() {
    }

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve("creativemenutweaks.json");
    }

    /** Layout file of the old standalone Creative Tab Organizer mod, read when there is no new file yet. */
    private static Path legacyFile() {
        return FMLPaths.CONFIGDIR.get().resolve("creativetaborganizer.json");
    }

    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            Path p = file();
            if (!Files.exists(p)) p = legacyFile();
            if (Files.exists(p)) {
                Data d = GSON.fromJson(Files.readString(p), Data.class);
                if (d != null && d.layout != null) data = d;
            }
        } catch (Exception ex) {
            LOG.warn("Could not read the saved tab layout, starting with an empty layout", ex);
        }
    }

    public static void save() {
        try {
            Files.writeString(file(), GSON.toJson(data));
        } catch (Exception ex) {
            LOG.warn("Could not write creativemenutweaks.json", ex);
        }
    }

    public static List<Entry> layout() {
        ensureLoaded();
        return data.layout;
    }

    /** Drops entries whose tabs no longer exist and appends tabs that are not in the layout yet. */
    public static void normalize(Map<String, CreativeModeTab> all) {
        ensureLoaded();
        Set<String> seen = new HashSet<>();
        List<Entry> out = new ArrayList<>();
        for (Entry e : data.layout) {
            if (e.id != null) {
                List<String> kids = new ArrayList<>();
                if (e.tabs != null) {
                    for (String t : e.tabs) {
                        if (all.containsKey(t) && seen.add(t)) kids.add(t);
                    }
                }
                if (!kids.isEmpty()) {
                    e.tabs = kids;
                    if (e.name == null || e.name.isBlank()) e.name = "Folder";
                    out.add(e);
                }
            } else if (e.tab != null && all.containsKey(e.tab) && seen.add(e.tab)) {
                out.add(e);
            }
        }
        for (String key : new LinkedHashMap<>(all).keySet()) {
            if (seen.add(key)) {
                Entry n = new Entry();
                n.tab = key;
                out.add(n);
            }
        }
        data.layout = out;
    }

    private static Entry tabEntry(String id) {
        Entry n = new Entry();
        n.tab = id;
        return n;
    }

    private static int indexOfTop(String key) {
        List<Entry> l = data.layout;
        for (int i = 0; i < l.size(); i++) {
            Entry e = l.get(i);
            if (key.startsWith("f:") && key.substring(2).equals(e.id)) return i;
            if (key.startsWith("t:") && key.substring(2).equals(e.tab)) return i;
        }
        return -1;
    }

    /** The id of the folder holding this tab, or null when it is a top-level tab. */
    public static String folderOf(String tabId) {
        for (Entry e : data.layout) {
            if (e.id != null && e.tabs != null && e.tabs.contains(tabId)) return e.id;
        }
        return null;
    }

    /** Removes a tab or folder from wherever it is. Empty folders are deleted. */
    private static Entry takeOut(String key) {
        List<Entry> l = data.layout;
        if (key.startsWith("f:")) {
            int i = indexOfTop(key);
            return i < 0 ? null : l.remove(i);
        }
        String tab = key.substring(2);
        for (int i = 0; i < l.size(); i++) {
            Entry e = l.get(i);
            if (tab.equals(e.tab)) {
                l.remove(i);
                return e;
            }
            if (e.id != null && e.tabs != null && e.tabs.remove(tab)) {
                if (e.tabs.isEmpty()) l.remove(i);
                return tabEntry(tab);
            }
        }
        return null;
    }

    private static void insertRelative(Entry moving, String targetKey, boolean after) {
        List<Entry> l = data.layout;
        if (targetKey.startsWith("t:")) {
            String t = targetKey.substring(2);
            for (Entry f : l) {
                if (f.id != null && f.tabs != null && f.tabs.contains(t)) {
                    if (moving.tab != null) {
                        f.tabs.add(f.tabs.indexOf(t) + (after ? 1 : 0), moving.tab);
                    } else {
                        l.add(l.indexOf(f) + (after ? 1 : 0), moving);
                    }
                    return;
                }
            }
        }
        int idx = indexOfTop(targetKey);
        if (idx < 0) {
            l.add(moving);
        } else {
            l.add(idx + (after ? 1 : 0), moving);
        }
    }

    public static void moveRelative(String dragKey, String targetKey, boolean after) {
        if (dragKey.equals(targetKey)) return;
        Entry moving = takeOut(dragKey);
        if (moving == null) return;
        insertRelative(moving, targetKey, after);
        save();
    }

    /** Makes a new folder in the place of the target tab, holding the target and the dragged tab. Returns the folder id. */
    public static String createFolder(String targetKey, String dragKey) {
        if (!targetKey.startsWith("t:") || !dragKey.startsWith("t:")) return null;
        Entry moving = takeOut(dragKey);
        if (moving == null || moving.tab == null) return null;
        int idx = indexOfTop(targetKey);
        if (idx < 0) {
            data.layout.add(moving);
            return null;
        }
        Entry folder = new Entry();
        folder.id = UUID.randomUUID().toString().substring(0, 8);
        folder.name = uniqueName();
        folder.tabs = new ArrayList<>();
        folder.tabs.add(targetKey.substring(2));
        folder.tabs.add(moving.tab);
        data.layout.set(idx, folder);
        save();
        return folder.id;
    }

    public static void addToFolder(String folderId, String dragKey) {
        if (!dragKey.startsWith("t:")) return;
        Entry moving = takeOut(dragKey);
        if (moving == null || moving.tab == null) return;
        for (Entry e : data.layout) {
            if (folderId.equals(e.id)) {
                e.tabs.add(moving.tab);
                save();
                return;
            }
        }
        data.layout.add(moving);
        save();
    }

    public static void deleteFolder(String folderId) {
        List<Entry> l = data.layout;
        int idx = indexOfTop("f:" + folderId);
        if (idx < 0) return;
        Entry f = l.remove(idx);
        int at = idx;
        for (String t : f.tabs) l.add(at++, tabEntry(t));
        save();
    }

    public static void removeFromFolder(String tabId) {
        List<Entry> l = data.layout;
        for (int i = 0; i < l.size(); i++) {
            Entry e = l.get(i);
            if (e.id != null && e.tabs != null && e.tabs.remove(tabId)) {
                int at = i + 1;
                if (e.tabs.isEmpty()) {
                    l.remove(i);
                    at = i;
                }
                l.add(at, tabEntry(tabId));
                save();
                return;
            }
        }
    }

    public static void rename(String folderId, String name) {
        for (Entry e : data.layout) {
            if (folderId.equals(e.id)) {
                e.name = name;
                save();
                return;
            }
        }
    }

    private static String uniqueName() {
        Set<String> used = new HashSet<>();
        for (Entry e : data.layout) if (e.id != null && e.name != null) used.add(e.name);
        if (!used.contains("Folder")) return "Folder";
        for (int i = 2; ; i++) {
            if (!used.contains("Folder " + i)) return "Folder " + i;
        }
    }
}
