package com.kittyswag.creativetaborganizer;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = CreativeTabOrganizer.MODID, dist = Dist.CLIENT)
public class CreativeTabOrganizer {
    public static final String MODID = "creativetaborganizer";

    public CreativeTabOrganizer() {
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onInit);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onPress);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onDrag);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onRelease);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onKey);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onChar);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onRender);
        NeoForge.EVENT_BUS.addListener(ScreenHooks::onBackground);
    }
}
