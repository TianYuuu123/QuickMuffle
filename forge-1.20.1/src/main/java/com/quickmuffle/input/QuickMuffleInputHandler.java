package com.quickmuffle.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.quickmuffle.audio.SoundGroup;
import com.quickmuffle.audio.SoundGroupManager;
import com.quickmuffle.config.MuffleConfigManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Combat blind-control input controller:
 * - Hold Left Alt (customizable) to open HUD without opening any Screen or grabbing the cursor.
 * - Freezes top-3 active sound groups at press edge, pinning crosshair target to slot 0.
 * - Intercepts scroll wheel for 5% volume adjustments (cards 1-3) or 2 dB threshold tuning (slot 4)
 *   plus 120ms anti-inertia guard after release.
 * - Intercepts middle-click for instant mute toggle (or protection toggle when slot 4 is focused).
 * - Intercepts number keys 1-3 for quick card switching and key 4 for Peak Volume Protection toggle
 *   without switching hotbar slots 1-4.
 */
public class QuickMuffleInputHandler {
    public static final int MAX_VISIBLE_CARDS = 3;
    public static final int PROTECTION_FOCUS_INDEX = 3;

    public static final KeyMapping HOLD_HUD_KEY = new KeyMapping(
            "key.quickmuffle.hold_hud",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_LEFT_ALT,
            "key.categories.quickmuffle"
    );

    private final SoundGroupManager groupManager;

    private boolean active = false;
    private long lastReleaseTimeMs = 0L;
    private List<SoundGroup> frozenSnapshot = Collections.emptyList();
    private int selectedIndex = 0;
    private boolean crosshairPinned = false;

    public QuickMuffleInputHandler(SoundGroupManager groupManager) {
        this.groupManager = groupManager;
    }

    public boolean isHudActive() {
        return active;
    }

    public List<SoundGroup> getFrozenSnapshot() {
        return frozenSnapshot;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public boolean isProtectionFocused() {
        return selectedIndex == PROTECTION_FOCUS_INDEX;
    }

    public boolean isCrosshairPinned() {
        return crosshairPinned;
    }

    @Nullable
    public SoundGroup getSelectedGroup() {
        if (selectedIndex >= 0 && selectedIndex < frozenSnapshot.size()) {
            return frozenSnapshot.get(selectedIndex);
        }
        return null;
    }

    /**
     * Synchronizes hold-state immediately (called on tick, input events, and HUD render to eliminate 1-tick lag).
     */
    public void updateActiveState(Minecraft mc) {
        boolean shouldBeActive = mc.player != null
                && mc.level != null
                && mc.screen == null
                && !mc.options.hideGui
                && isHoldKeyPhysicallyDown(mc);

        if (shouldBeActive && !active) {
            onActivate(mc);
        } else if (!shouldBeActive && active) {
            onDeactivate();
        }
    }

    private boolean isHoldKeyPhysicallyDown(Minecraft mc) {
        InputConstants.Key key = HOLD_HUD_KEY.getKey();
        if (key == InputConstants.UNKNOWN) {
            return false;
        }
        long window = mc.getWindow().getWindow();
        if (key.getType() == InputConstants.Type.KEYSYM) {
            return InputConstants.isKeyDown(window, key.getValue());
        }
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
        }
        return HOLD_HUD_KEY.isDown();
    }

    private void onActivate(Minecraft mc) {
        long nowMs = System.currentTimeMillis();
        List<SoundGroup> topActive = groupManager.getTopActiveGroups(MAX_VISIBLE_CARDS, nowMs);
        SoundGroup crosshairTarget = CrosshairTargetFinder.findCrosshairTarget(mc, groupManager);

        List<SoundGroup> snapshot = new ArrayList<>(MAX_VISIBLE_CARDS);
        if (crosshairTarget != null) {
            snapshot.add(crosshairTarget);
            this.crosshairPinned = true;
            for (SoundGroup candidate : topActive) {
                if (snapshot.size() >= MAX_VISIBLE_CARDS) {
                    break;
                }
                if (!candidate.getGroupId().equals(crosshairTarget.getGroupId())) {
                    snapshot.add(candidate);
                }
            }
        } else {
            this.crosshairPinned = false;
            snapshot.addAll(topActive);
        }

        this.frozenSnapshot = Collections.unmodifiableList(snapshot);
        if (snapshot.isEmpty() && groupManager.getConfigManager().isPeakProtectionEnabled()) {
            this.selectedIndex = PROTECTION_FOCUS_INDEX;
        } else {
            this.selectedIndex = 0;
        }
        this.active = true;
    }

    private void onDeactivate() {
        this.active = false;
        this.lastReleaseTimeMs = System.currentTimeMillis();
        this.frozenSnapshot = Collections.emptyList();
        this.selectedIndex = 0;
        this.crosshairPinned = false;
    }

    private void togglePeakProtectionAndFocus() {
        MuffleConfigManager config = groupManager.getConfigManager();
        boolean nowEnabled = config.togglePeakProtection();
        if (nowEnabled) {
            this.selectedIndex = PROTECTION_FOCUS_INDEX;
        } else {
            this.selectedIndex = 0;
        }
    }

    /**
     * Handles raw GLFW scroll input directly from MouseHandlerMixin at HEAD (priority 500)
     * so other modpack mods cannot hijack or swallow scroll adjustments while HUD is active.
     *
     * @return true if the scroll event should be canceled
     */
    public boolean handleRawMouseScroll(Minecraft mc, double xOffset, double yOffset) {
        updateActiveState(mc);

        if (active) {
            double delta = yOffset != 0.0D ? yOffset : xOffset;
            if (delta != 0.0D) {
                MuffleConfigManager config = groupManager.getConfigManager();
                if (isProtectionFocused()) {
                    if (config.isPeakProtectionEnabled()) {
                        int stepDb = config.getProtectionDbStep();
                        config.adjustProtectionThresholdDb(delta > 0.0D ? stepDb : -stepDb);
                    }
                } else {
                    SoundGroup selected = getSelectedGroup();
                    if (selected != null) {
                        float step = config.getVolumeStep();
                        float signedDelta = delta > 0.0D ? step : -step;
                        groupManager.adjustVolume(selected, signedDelta);
                    }
                }
            }
            return true;
        }

        // Anti-inertia guard: swallow residual scroll ticks within 120ms of releasing Alt
        if (mc.screen == null && lastReleaseTimeMs > 0L) {
            long elapsed = System.currentTimeMillis() - lastReleaseTimeMs;
            if (elapsed >= 0L && elapsed <= groupManager.getConfigManager().getAntiInertiaMs()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Handles raw GLFW mouse button input directly from MouseHandlerMixin at HEAD (priority 500)
     * so middle-click mute/protection toggle works reliably in all modpacks.
     *
     * @return true if the mouse button event should be canceled
     */
    public boolean handleRawMouseButton(Minecraft mc, int button, int action) {
        updateActiveState(mc);

        if (!active || button != GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            return false;
        }
        if (action == GLFW.GLFW_PRESS) {
            if (isProtectionFocused()) {
                togglePeakProtectionAndFocus();
            } else {
                SoundGroup selected = getSelectedGroup();
                if (selected != null) {
                    groupManager.toggleMute(selected);
                }
            }
        }
        return true;
    }

    public void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        updateActiveState(mc);

        if (!active) {
            return;
        }

        int slotIndex = mapNumberKeyToIndex(event.getKey());
        if (slotIndex >= 0) {
            if (event.getAction() == GLFW.GLFW_PRESS) {
                if (slotIndex == PROTECTION_FOCUS_INDEX) {
                    togglePeakProtectionAndFocus();
                } else if (slotIndex < frozenSnapshot.size()) {
                    this.selectedIndex = slotIndex;
                }
            }
            // Drain vanilla hotbar keybinding clicks (1-4) immediately so weapon slot does not change
            drainHotbarSlotKey(mc, slotIndex);
        }
    }

    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        updateActiveState(mc);

        if (active) {
            // Drain hotbar keys 1-4 before Minecraft.handleKeybinds() executes
            for (int i = 0; i <= PROTECTION_FOCUS_INDEX; i++) {
                if (drainHotbarSlotKey(mc, i)) {
                    if (i == PROTECTION_FOCUS_INDEX) {
                        togglePeakProtectionAndFocus();
                    } else if (i < frozenSnapshot.size()) {
                        this.selectedIndex = i;
                    }
                }
            }
        }

        groupManager.tick();
    }

    private static int mapNumberKeyToIndex(int keyCode) {
        return switch (keyCode) {
            case GLFW.GLFW_KEY_1 -> 0;
            case GLFW.GLFW_KEY_2 -> 1;
            case GLFW.GLFW_KEY_3 -> 2;
            case GLFW.GLFW_KEY_4 -> PROTECTION_FOCUS_INDEX;
            default -> -1;
        };
    }

    private static boolean drainHotbarSlotKey(Minecraft mc, int index) {
        if (mc.options == null || index < 0 || index >= mc.options.keyHotbarSlots.length) {
            return false;
        }
        KeyMapping slotKey = mc.options.keyHotbarSlots[index];
        boolean consumed = false;
        while (slotKey.consumeClick()) {
            consumed = true;
        }
        slotKey.setDown(false);
        return consumed;
    }
}
