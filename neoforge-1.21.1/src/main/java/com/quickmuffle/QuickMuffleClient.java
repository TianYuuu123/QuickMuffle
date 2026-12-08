package com.quickmuffle;

import com.quickmuffle.audio.PeakVolumeProtector;
import com.quickmuffle.audio.SoundGroupManager;
import com.quickmuffle.audio.SoundGroupResolver;
import com.quickmuffle.audio.TickableSoundTracker;
import com.quickmuffle.config.MuffleConfigManager;
import com.quickmuffle.hud.QuickMuffleHudOverlay;
import com.quickmuffle.input.QuickMuffleInputHandler;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;

import javax.annotation.Nullable;

/**
 * Client-only bootstrap and event wiring for QuickMuffle (NeoForge 1.21.1).
 */
public final class QuickMuffleClient {
    private static final ResourceLocation HUD_LAYER_ID = ResourceLocation.fromNamespaceAndPath(QuickMuffle.MOD_ID, "hud");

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

        // Mod bus registrations (keybindings & HUD layer above crosshair)
        modEventBus.addListener(QuickMuffleClient::onRegisterKeyMappings);
        modEventBus.addListener(QuickMuffleClient::onRegisterGuiLayers);

        // NeoForge game bus registrations:
        // - PlaySoundEvent at LOWEST so QuickMuffle has final control after other sound/muffler mods
        // - Key & ClientTick.Pre at HIGHEST (receiveCanceled=true on key) to guard number keys 1-4
        // - Mouse scroll & middle-click are exclusively handled at HEAD in MouseHandlerMixin (no double-firing)
        IEventBus gameBus = NeoForge.EVENT_BUS;
        gameBus.addListener(EventPriority.LOWEST, false, soundResolver::onPlaySound);
        gameBus.addListener(EventPriority.HIGHEST, true, inputHandler::onKeyInput);
        gameBus.addListener(EventPriority.HIGHEST, false, inputHandler::onClientTickPre);
        gameBus.addListener(QuickMuffleClient::onClientLoggingOut);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (groupManager != null) {
                groupManager.flushConfig();
            }
        }, "QuickMuffle-ConfigFlush"));

        QuickMuffle.LOGGER.info("QuickMuffle (NeoForge 1.21.1) initialized on client.");
    }

    private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(QuickMuffleInputHandler.HOLD_HUD_KEY);
    }

    private static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.CROSSHAIR, HUD_LAYER_ID, hudOverlay);
    }

    private static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        TickableSoundTracker.clear();
        if (groupManager != null) {
            groupManager.flushConfig();
        }
    }
}
