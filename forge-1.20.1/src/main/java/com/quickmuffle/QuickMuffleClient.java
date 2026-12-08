package com.quickmuffle;

import com.quickmuffle.audio.PeakVolumeProtector;
import com.quickmuffle.audio.SoundGroupManager;
import com.quickmuffle.audio.SoundGroupResolver;
import com.quickmuffle.audio.TickableSoundTracker;
import com.quickmuffle.config.MuffleConfigManager;
import com.quickmuffle.hud.QuickMuffleHudOverlay;
import com.quickmuffle.input.QuickMuffleInputHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import javax.annotation.Nullable;

/**
 * Client-only bootstrap and event wiring for QuickMuffle (Forge 1.20.1).
 */
public final class QuickMuffleClient {
    private static SoundGroupManager groupManager;
    private static PeakVolumeProtector peakProtector;
    private static SoundGroupResolver soundResolver;
    private static volatile QuickMuffleInputHandler inputHandler;
    private static QuickMuffleHudOverlay hudOverlay;

    private QuickMuffleClient() {
    }

    @Nullable
    public static QuickMuffleInputHandler getInputHandler() {
        return inputHandler;
    }

    public static void init(IEventBus modEventBus) {
        MuffleConfigManager configManager = new MuffleConfigManager();
        groupManager = new SoundGroupManager(configManager);
        groupManager.initialize();

        peakProtector = new PeakVolumeProtector(configManager);
        soundResolver = new SoundGroupResolver(groupManager, peakProtector);
        inputHandler = new QuickMuffleInputHandler(groupManager);
        hudOverlay = new QuickMuffleHudOverlay(inputHandler, peakProtector);

        // Mod bus registrations (keybindings & HUD overlay above crosshair)
        modEventBus.addListener(QuickMuffleClient::onRegisterKeyMappings);
        modEventBus.addListener(QuickMuffleClient::onRegisterGuiOverlays);

        // Forge bus registrations:
        // - PlaySoundEvent at LOWEST so QuickMuffle has final control after other sound/muffler mods
        // - Key & ClientTick at HIGHEST (receiveCanceled=true on key) to guard number keys 1-4
        // - Mouse scroll & middle-click are exclusively handled at HEAD in MouseHandlerMixin (no double-firing)
        IEventBus forgeBus = MinecraftForge.EVENT_BUS;
        forgeBus.addListener(EventPriority.LOWEST, false, soundResolver::onPlaySound);
        forgeBus.addListener(EventPriority.HIGHEST, true, inputHandler::onKeyInput);
        forgeBus.addListener(EventPriority.HIGHEST, false, inputHandler::onClientTick);
        forgeBus.addListener(QuickMuffleClient::onClientLoggingOut);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (groupManager != null) {
                groupManager.flushConfig();
            }
        }, "QuickMuffle-ConfigFlush"));

        QuickMuffle.LOGGER.info("QuickMuffle (Forge 1.20.1) initialized on client.");
    }

    private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(QuickMuffleInputHandler.HOLD_HUD_KEY);
    }

    private static void onRegisterGuiOverlays(RegisterGuiOverlaysEvent event) {
        event.registerAbove(VanillaGuiOverlay.CROSSHAIR.id(), "quickmuffle_hud", hudOverlay);
    }

    private static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        TickableSoundTracker.clear();
        if (groupManager != null) {
            groupManager.flushConfig();
        }
    }
}
