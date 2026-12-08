package com.quickmuffle.mixin.client;

import com.quickmuffle.QuickMuffleClient;
import com.quickmuffle.input.QuickMuffleInputHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * High-priority client-only MouseHandler Mixin (priority = 500) ensuring that while QuickMuffle's HUD
 * is active (or within the 120ms anti-inertia window), scroll wheel and middle-click inputs are never
 * hijacked or swallowed by other mods in large modpacks (e.g. Relics, Iron's Spellbooks, JustZoom, Create).
 */
@Mixin(value = MouseHandler.class, priority = 500)
public abstract class MouseHandlerMixin {

    @Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true)
    private void quickmuffle$onMouseScroll(long windowPointer, double xOffset, double yOffset, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null || windowPointer != mc.getWindow().getWindow() || mc.screen != null) {
            return;
        }
        QuickMuffleInputHandler handler = QuickMuffleClient.getInputHandler();
        if (handler != null && handler.handleRawMouseScroll(mc, xOffset, yOffset)) {
            ci.cancel();
        }
    }

    @Inject(method = "onPress(JIII)V", at = @At("HEAD"), cancellable = true)
    private void quickmuffle$onMousePress(long windowPointer, int button, int action, int modifiers, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null || windowPointer != mc.getWindow().getWindow() || mc.screen != null) {
            return;
        }
        QuickMuffleInputHandler handler = QuickMuffleClient.getInputHandler();
        if (handler != null && handler.handleRawMouseButton(mc, button, action)) {
            ci.cancel();
        }
    }
}
