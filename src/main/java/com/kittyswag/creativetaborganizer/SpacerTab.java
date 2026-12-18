package com.kittyswag.creativetaborganizer;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/** An invisible tab that holds a tab's place on the page while the slide animation draws the real tabs. */
public final class SpacerTab extends CreativeModeTab {
    private SpacerTab(CreativeModeTab.Builder builder) {
        super(builder);
    }

    public static SpacerTab create() {
        return (SpacerTab) CreativeModeTab.builder()
                .title(Component.empty())
                .icon(() -> ItemStack.EMPTY)
                .withTabFactory(SpacerTab::new)
                .build();
    }

    @Override
    public boolean shouldDisplay() {
        return false;
    }
}
