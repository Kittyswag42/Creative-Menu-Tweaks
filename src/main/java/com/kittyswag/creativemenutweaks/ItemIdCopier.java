package com.kittyswag.creativemenutweaks;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

/** Copies the ID of the hovered or held item to the clipboard with a keybind. */
public final class ItemIdCopier {
    public static final KeyMapping COPY_ID = new KeyMapping(
            "key.creativemenutweaks.copy_id",
            KeyConflictContext.UNIVERSAL,
            KeyModifier.CONTROL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_C,
            "key.categories.creativemenutweaks");

    private ItemIdCopier() {
    }

    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(COPY_ID);
    }

    /** Inventory, chest, creative and similar screens: copy the item ID of the slot under the mouse. */
    public static void onScreenKey(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) return;
        if (!COPY_ID.isActiveAndMatches(InputConstants.getKey(event.getKeyCode(), event.getScanCode()))) return;
        // Don't steal the letter while typing in a search or rename box.
        if (screen.getFocused() instanceof EditBox box && box.canConsumeInput()) return;
        Slot slot = screen.getSlotUnderMouse();
        if (slot == null || !slot.hasItem()) return;
        copyId(slot.getItem());
        event.setCanceled(true);
    }

    /** No screen open: copy the item ID of the item in the main hand. */
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            while (COPY_ID.consumeClick()) { /* discard */ }
            return;
        }
        while (COPY_ID.consumeClick()) {
            ItemStack held = mc.player.getMainHandItem();
            if (!held.isEmpty()) copyId(held);
        }
    }

    private static void copyId(ItemStack stack) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (!mc.options.advancedItemTooltips) {
            mc.player.displayClientMessage(Component.translatable("message.creativemenutweaks.need_advanced"), true);
            return;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        mc.keyboardHandler.setClipboard(id);
        mc.player.displayClientMessage(Component.translatable("message.creativemenutweaks.copied", id), true);
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }
}
