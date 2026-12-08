package com.quickmuffle.audio;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;

import java.util.Arrays;

/**
 * Logical sound group representing a mob type, block/machine, or semantic sound cluster.
 */
public class SoundGroup {
    public enum GroupKind {
        ENTITY,
        BLOCK,
        GENERIC
    }

    public static final int SPECTRUM_RING_SIZE = 16;
    private static final float ENERGY_HALF_LIFE_MS = 1400.0F;

    private final String groupId;
    private final GroupKind kind;
    private final ResourceLocation targetId;
    private volatile Component fallbackDisplayName;

    private volatile float volumeScale = 1.0F;
    private volatile boolean muted = false;
    private volatile float lastNonZeroVolume = 1.0F;

    private volatile long lastActiveTimeMs = 0L;
    private volatile float recentEnergy = 0.0F;

    // Circular sample buffer for animated real-time HUD spectrum bars
    private final float[] spectrumRing = new float[SPECTRUM_RING_SIZE];
    private final long[] spectrumTimestamps = new long[SPECTRUM_RING_SIZE];
    private int ringCursor = 0;

    public SoundGroup(String groupId, GroupKind kind, ResourceLocation targetId, Component fallbackDisplayName) {
        this.groupId = groupId;
        this.kind = kind;
        this.targetId = targetId;
        this.fallbackDisplayName = fallbackDisplayName;
    }

    public String getGroupId() {
        return groupId;
    }

    public GroupKind getKind() {
        return kind;
    }

    public ResourceLocation getTargetId() {
        return targetId;
    }

    /**
     * Resolves a fresh localized display name so language switches update immediately.
     */
    public Component getDisplayName() {
        if (kind == GroupKind.ENTITY && targetId != null && BuiltInRegistries.ENTITY_TYPE.containsKey(targetId)) {
            EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.get(targetId);
            return entityType.getDescription();
        }
        if (kind == GroupKind.BLOCK && targetId != null && BuiltInRegistries.BLOCK.containsKey(targetId)) {
            Block block = BuiltInRegistries.BLOCK.get(targetId);
            return block.getName();
        }
        return fallbackDisplayName != null ? fallbackDisplayName : Component.literal(groupId);
    }

    public void updateFallbackDisplayName(Component name) {
        if (name != null) {
            this.fallbackDisplayName = name;
        }
    }

    public float getVolumeScale() {
        return volumeScale;
    }

    public boolean isMuted() {
        return muted;
    }

    public float getLastNonZeroVolume() {
        return lastNonZeroVolume;
    }

    public float getEffectiveVolume() {
        return muted ? 0.0F : volumeScale;
    }

    public long getLastActiveTimeMs() {
        return lastActiveTimeMs;
    }

    public float getRecentEnergy() {
        return recentEnergy;
    }

    public void applyConfig(float volumeScale, boolean muted, float lastNonZeroVolume) {
        float clampedVol = clampVolume(volumeScale);
        float clampedLast = clampVolume(lastNonZeroVolume);
        this.lastNonZeroVolume = clampedLast > 0.001F ? clampedLast : (clampedVol > 0.001F ? clampedVol : 1.0F);
        this.muted = muted || clampedVol <= 0.001F;
        this.volumeScale = this.muted ? 0.0F : clampedVol;
    }

    /**
     * Adjusts volume by delta (e.g., +0.05F or -0.05F).
     * Unmutes automatically when increasing volume from muted state.
     */
    public synchronized boolean adjustVolume(float delta) {
        if (Math.abs(delta) < 0.0001F) {
            return false;
        }
        float oldVol = this.volumeScale;
        boolean oldMuted = this.muted;

        if (this.muted) {
            if (delta > 0.0F) {
                float next = roundStep(clampVolume(delta));
                this.muted = false;
                this.volumeScale = next;
                if (next > 0.001F) {
                    this.lastNonZeroVolume = next;
                }
            }
        } else {
            float next = roundStep(clampVolume(this.volumeScale + delta));
            if (next <= 0.001F) {
                if (this.volumeScale > 0.001F) {
                    this.lastNonZeroVolume = this.volumeScale;
                }
                this.volumeScale = 0.0F;
                this.muted = true;
            } else {
                this.volumeScale = next;
                this.lastNonZeroVolume = next;
            }
        }
        return oldMuted != this.muted || Math.abs(oldVol - this.volumeScale) > 0.0001F;
    }

    /**
     * Toggles mute state, preserving and restoring lastNonZeroVolume.
     */
    public synchronized void toggleMute() {
        if (this.muted) {
            float restore = this.lastNonZeroVolume > 0.001F ? this.lastNonZeroVolume : 1.0F;
            this.muted = false;
            this.volumeScale = roundStep(clampVolume(restore));
        } else {
            if (this.volumeScale > 0.001F) {
                this.lastNonZeroVolume = this.volumeScale;
            } else if (this.lastNonZeroVolume <= 0.001F) {
                this.lastNonZeroVolume = 1.0F;
            }
            this.muted = true;
            this.volumeScale = 0.0F;
        }
    }

    /**
     * Records a sound emission impulse for real-time ranking and spectrum animation.
     */
    public synchronized void recordSound(float rawEnergy, long nowMs) {
        float clampedImpulse = Math.max(0.08F, Math.min(1.0F, rawEnergy));
        float decayedPrev = computeDecayed(this.recentEnergy, this.lastActiveTimeMs, nowMs);

        // Combine decayed energy with new impulse so rapid noisy mobs climb quickly toward 1.0
        float combined = Math.min(1.0F, Math.max(clampedImpulse, decayedPrev * 0.72F + clampedImpulse * 0.55F));
        this.recentEnergy = combined;
        this.lastActiveTimeMs = nowMs;

        // Push into circular spectrum buffer
        this.spectrumRing[this.ringCursor] = clampedImpulse;
        this.spectrumTimestamps[this.ringCursor] = nowMs;
        this.ringCursor = (this.ringCursor + 1) % SPECTRUM_RING_SIZE;
    }

    /**
     * Smoothly decayed real-time raw energy (independent of player's muffling multiplier).
     */
    public float getDecayedEnergy(long nowMs) {
        return computeDecayed(this.recentEnergy, this.lastActiveTimeMs, nowMs);
    }

    /**
     * Ranking score used when freezing the top-3 snapshot upon pressing Alt.
     */
    public float getActivityScore(long nowMs, long activeWindowMs) {
        long elapsed = nowMs - this.lastActiveTimeMs;
        if (this.lastActiveTimeMs <= 0L || elapsed > activeWindowMs) {
            return 0.0F;
        }
        float recency = 1.0F - (float) elapsed / (float) Math.max(1L, activeWindowMs);
        float energy = getDecayedEnergy(nowMs);
        return energy * 0.65F + recency * 0.35F;
    }

    /**
     * Computes normalized bar heights [0.0F ~ 1.0F] for HUD spectrum visualization.
     */
    public synchronized float[] sampleSpectrumBars(int barCount, long nowMs) {
        float[] bars = new float[barCount];
        float overallEnergy = getDecayedEnergy(nowMs);
        if (overallEnergy < 0.015F) {
            Arrays.fill(bars, 0.0F);
            return bars;
        }

        double phase = (nowMs % 10000L) * 0.0085D;
        int groupSalt = Math.abs(groupId.hashCode() % 97);

        for (int i = 0; i < barCount; i++) {
            int ringIdx = (this.ringCursor - 1 - (i % SPECTRUM_RING_SIZE) + SPECTRUM_RING_SIZE) % SPECTRUM_RING_SIZE;
            float sample = computeDecayed(this.spectrumRing[ringIdx], this.spectrumTimestamps[ringIdx], nowMs);

            // Subtle equalizer envelope (center slightly taller) + organic live wave bounce
            float normPos = barCount <= 1 ? 0.5F : (float) i / (float) (barCount - 1);
            float centerEnvelope = 0.72F + 0.28F * (float) Math.sin(normPos * Math.PI);
            float wave = 0.72F + 0.28F * (float) Math.sin(phase + i * 0.78D + groupSalt * 0.31D);

            float blended = Math.max(sample * 0.65F + overallEnergy * 0.35F, overallEnergy * 0.55F);
            bars[i] = Math.max(0.0F, Math.min(1.0F, blended * centerEnvelope * wave));
        }
        return bars;
    }

    public boolean isDefaultConfig() {
        return !muted && volumeScale >= 0.999F;
    }

    private static float computeDecayed(float value, long timestampMs, long nowMs) {
        if (value <= 0.001F || timestampMs <= 0L) {
            return 0.0F;
        }
        long dt = Math.max(0L, nowMs - timestampMs);
        if (dt > 12000L) {
            return 0.0F;
        }
        double factor = Math.pow(0.5D, dt / (double) ENERGY_HALF_LIFE_MS);
        float decayed = (float) (value * factor);
        return decayed < 0.005F ? 0.0F : decayed;
    }

    private static float clampVolume(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return 1.0F;
        }
        return Math.max(0.0F, Math.min(1.0F, v));
    }

    private static float roundStep(float v) {
        return Math.round(v * 100.0F) / 100.0F;
    }
}
