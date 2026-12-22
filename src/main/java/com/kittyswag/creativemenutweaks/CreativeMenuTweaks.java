package com.kittyswag.creativemenutweaks;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = CreativeMenuTweaks.MODID, dist = Dist.CLIENT)
public class CreativeMenuTweaks {
    public static final String MODID = "creativemenutweaks";

    public CreativeMenuTweaks(IEventBus modBus) {
        // Tab folders
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onInit);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onPress);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onDrag);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onRelease);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onKey);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onChar);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onRender);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onBackground);

        // Item ID copying. Registered after ScreenHooks::onKey, which cancels key presses while a folder
        // is being renamed, so Ctrl+C in the rename box copies text instead of an item ID.
        modBus.addListener(ItemIdCopier::registerKeys);
        NeoForge.EVENT_BUS.addListener(ItemIdCopier::onScreenKey);
        NeoForge.EVENT_BUS.addListener(ItemIdCopier::onTick);
    }
}
