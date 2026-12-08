package com.quickmuffle.mixin.client;

import com.quickmuffle.audio.TickableSoundTracker;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Conflict-free client-only SoundEngine Mixin (zero @Redirect annotations) for full compatibility
 * with audio/sound mods such as Sound Physics Remastered, Extreme Sound Muffler, and AmbientSounds:
 * 1. @ModifyVariable on initial volume in play() scales frame-1 volume and keeps muted loops above 0.0F
 *    (-80dB = 0.0001F) when !canStartSilent() so SoundEngine registers them into active channels.
 * 2. @Inject RETURN on calculateVolume(SoundInstance) scales every tick and slider update (exact 0.0F on mute).
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {

    @ModifyVariable(
            method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
            at = @At(
                    value = "INVOKE_ASSIGN",
                    target = "Lnet/minecraft/client/sounds/SoundEngine;calculateVolume(FLnet/minecraft/sounds/SoundSource;)F"
            ),
            ordinal = 2
    )
    private float quickmuffle$scaleInitialTickableVolume(float initialVolume, SoundInstance sound) {
        if (!TickableSoundTracker.isTracked(sound)) {
            return initialVolume;
        }
        float scaled = initialVolume * TickableSoundTracker.computeTickableMultiplier(sound);
        // Keep tracked muted TickableSoundInstances above 0.0F on frame 1 if !canStartSilent()
        // so SoundEngine registers them into active channels (preventing 20Hz mod replay loops);
        // -80dB (0.0001F) is inaudible and becomes exact 0.0F on the very next tick in calculateVolume(SoundInstance).
        if (scaled <= 0.0F && !sound.canStartSilent()) {
            return 0.0001F;
        }
        return scaled;
    }

    @Inject(
            method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F",
            at = @At("RETURN"),
            cancellable = true
    )
    private void quickmuffle$scaleLiveTickableVolume(SoundInstance sound, CallbackInfoReturnable<Float> cir) {
        if (TickableSoundTracker.isTracked(sound)) {
            float vanillaVol = cir.getReturnValueF();
            float multiplier = TickableSoundTracker.computeTickableMultiplier(sound);
            cir.setReturnValue(vanillaVol * multiplier);
        }
    }
}
