package com.quickmuffle.audio;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;

import javax.annotation.Nullable;
import java.util.concurrent.CompletableFuture;

/**
 * Lightweight SoundInstance delegate that applies both SoundGroup volume scaling
 * and Peak Volume Protection (dynamic logarithmic dB compression), including OpenAL gain-clamp
 * compensation for sounds whose raw volume exceeds 1.0F (e.g. Ghast screams, explosions, Dragon roars, thunder).
 */
public class MuffledSoundInstance implements SoundInstance {
    protected final SoundInstance delegate;
    protected final SoundGroup group;
    @Nullable
    protected final PeakVolumeProtector peakProtector;

    private boolean evaluatedOnce = false;
    private float cachedPeakMultiplier = 1.0F;
    private boolean useVirtualPosition = false;
    private double virtualX;
    private double virtualY;
    private double virtualZ;

    public MuffledSoundInstance(SoundInstance delegate, SoundGroup group, @Nullable PeakVolumeProtector peakProtector) {
        this.delegate = delegate;
        this.group = group;
        this.peakProtector = peakProtector;
    }

    @Override
    public ResourceLocation getLocation() {
        return delegate.getLocation();
    }

    @Nullable
    @Override
    public WeighedSoundEvents resolve(SoundManager soundManager) {
        return delegate.resolve(soundManager);
    }

    @Override
    public Sound getSound() {
        return delegate.getSound();
    }

    @Override
    public SoundSource getSource() {
        return delegate.getSource();
    }

    @Override
    public boolean isLooping() {
        return delegate.isLooping();
    }

    @Override
    public boolean isRelative() {
        return delegate.isRelative();
    }

    @Override
    public int getDelay() {
        return delegate.getDelay();
    }

    @Override
    public float getVolume() {
        float rawVolume = delegate.getVolume();
        float groupScale = group.getEffectiveVolume();
        if (groupScale <= 0.001F || rawVolume <= 0.001F) {
            return 0.0F;
        }

        float peakMultiplier = resolvePeakMultiplier(rawVolume, groupScale);
        float combinedScale = groupScale * peakMultiplier;

        // If rawVolume > 1.0F (e.g. Ghast 10.0F, Explosion 4.0F) and we are attenuating,
        // Minecraft's SoundEngine clamps channel gain to [0, 1] AFTER getVolume().
        // Compensate so the actual heard OpenAL loudness scales accurately while keeping 3D direction.
        if (rawVolume > 1.0F && combinedScale < 0.999F) {
            return computeCompensatedHighVolumeGain(rawVolume, combinedScale);
        }

        this.useVirtualPosition = false;
        return rawVolume * combinedScale;
    }

    protected float resolvePeakMultiplier(float rawVolume, float groupScale) {
        if (peakProtector == null) {
            return 1.0F;
        }
        if (!evaluatedOnce) {
            evaluatedOnce = true;
            PeakVolumeProtector.EvaluationResult result = peakProtector.evaluate(delegate, group, rawVolume, groupScale);
            cachedPeakMultiplier = result.multiplier();
        }
        return cachedPeakMultiplier;
    }

    protected float computeCompensatedHighVolumeGain(float rawVolume, float combinedScale) {
        if (delegate.isRelative() || delegate.getAttenuation() == Attenuation.NONE) {
            this.useVirtualPosition = false;
            return Math.min(1.0F, rawVolume) * combinedScale;
        }

        float vanillaDistFactor = PeakVolumeProtector.computeDistanceAttenuation(delegate, rawVolume);
        float targetHeardGain = vanillaDistFactor * combinedScale;
        if (targetHeardGain <= 0.001F) {
            this.useVirtualPosition = false;
            return 0.0F;
        }

        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            this.useVirtualPosition = false;
            return Math.min(1.0F, targetHeardGain);
        }

        double dx = delegate.getX() - player.getX();
        double dy = delegate.getY() - player.getEyeY();
        double dz = delegate.getZ() - player.getZ();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

        if (dist > 1.0D) {
            // Keep exact 3D stereo direction at 1.0 block from ear so OpenAL does not prematurely drop distant sounds
            double invDist = 1.0D / dist;
            this.virtualX = player.getX() + dx * invDist;
            this.virtualY = player.getEyeY() + dy * invDist;
            this.virtualZ = player.getZ() + dz * invDist;
            this.useVirtualPosition = true;

            int attDist = delegate.getSound() != null && delegate.getSound().getAttenuationDistance() > 0
                    ? delegate.getSound().getAttenuationDistance()
                    : 16;
            float unitDistAtten = Math.max(0.5F, 1.0F - (1.0F / (float) attDist));
            return Math.min(1.0F, targetHeardGain / unitDistAtten);
        }

        this.useVirtualPosition = false;
        return Math.min(1.0F, targetHeardGain);
    }

    @Override
    public float getPitch() {
        return delegate.getPitch();
    }

    @Override
    public double getX() {
        return useVirtualPosition ? virtualX : delegate.getX();
    }

    @Override
    public double getY() {
        return useVirtualPosition ? virtualY : delegate.getY();
    }

    @Override
    public double getZ() {
        return useVirtualPosition ? virtualZ : delegate.getZ();
    }

    @Override
    public Attenuation getAttenuation() {
        return delegate.getAttenuation();
    }

    @Override
    public boolean canStartSilent() {
        return delegate.canStartSilent();
    }

    @Override
    public boolean canPlaySound() {
        return delegate.canPlaySound();
    }

    @Override
    public CompletableFuture<AudioStream> getStream(SoundBufferLibrary soundBuffers, Sound sound, boolean looping) {
        return delegate.getStream(soundBuffers, sound, looping);
    }
}
