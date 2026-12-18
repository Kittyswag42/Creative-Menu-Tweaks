package com.kittyswag.creativetaborganizer;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/**
 * A stand-in creative tab that represents a folder. It sits in the tab list like any other tab so the
 * vanilla screen positions and draws it, but it is never selected: clicking it opens or closes the folder.
 */
public final class FolderTab extends CreativeModeTab {
    public String folderId = "";
    public String folderName = "Folder";

    private FolderTab(CreativeModeTab.Builder builder) {
        super(builder);
    }

    public static FolderTab create(String id, String name) {
        FolderTab tab = (FolderTab) CreativeModeTab.builder()
                .title(Component.literal(name))
                .icon(() -> ItemStack.EMPTY)
                .withTabFactory(FolderTab::new)
                .build();
        tab.folderId = id;
        tab.folderName = name;
        return tab;
    }

    @Override
    public Component getDisplayName() {
        return Component.literal(this.folderName);
    }

    @Override
    public boolean hasAnyItems() {
        return true;
    }

    @Override
    public boolean shouldDisplay() {
        return true;
    }
}
