package com.example.slenderflashlight.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.TextComponent;

/**
 * The hint at the bottom of the screen. It is shown with the text of the Slenderman mod (the same place, font and flicker as "N of 8 Pages Collected"),
 * found by reflection (PageHud.showText); without that mod the plain Minecraft message above the hotbar is used.
 */
public final class FlashlightHint {
    public static final String TEXT = "Left click, and the focus blinds the enemy.";

    private FlashlightHint() {}

    public static void show() {
        try {
            Class<?> hud = Class.forName("com.example.slenderman.client.PageHud");
            hud.getMethod("showText", String.class).invoke(null, TEXT);
            return;
        } catch (Throwable ignored) {
            // the Slenderman mod is not there: the plain message
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui != null) mc.gui.setOverlayMessage(new TextComponent(TEXT), false);
    }
}
