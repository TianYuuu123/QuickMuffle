package com.quickmuffle.audio;

import com.google.common.collect.MapMaker;
import net.minecraft.client.resources.sounds.SoundInstance;

import java.util.concurrent.ConcurrentMap;

/**
 * Weak-key, identity-compared, thread-safe tracker for active TickableSoundInstances.
 *
 * By keeping original TickableSoundInstance objects untouched in SoundEngine (never canceling or wrapping them),
 * modded machines/entities calling soundManager.isActive(orig) remain 100% compatible without replay loops
 * or OpenAL channel leaks, while SoundEngineMixin applies real-time muffling and peak protection.
 */
public final class TickableSoundTracker {
    private static final long ACTIVITY_PULSE_INTERVAL_MS = 150L;
    private static final long PEAK_EVAL_INTERVAL_MS = 200L;

    // weakKeys() guarantees == identity comparison (immune to custom equals/hashCode), automatic GC cleanup, and thread safety
    private static final ConcurrentMap<SoundInstance, TrackedTickable> ACTIVE_TICKABLES =
            new MapMaker().weakKeys().makeMap();

    private TickableSoundTracker() {
    }

    public static void track(SoundInstance sound, SoundGroup group, PeakVolumeProtector peakProtector) {
        if (sound == null || group == null) {
            return;
        }
        ACTIVE_TICKABLES.put(sound, new TrackedTickable(group, peakProtector));
    }

    public static boolean isTracked(SoundInstance sound) {
        return sound != null && ACTIVE_TICKABLES.containsKey(sound);
    }

    public static void clear() {
        ACTIVE_TICKABLES.clear();
    }

    /**
     * Computes the real-time volume multiplier [0.0F ~ 1.0F] for a tracked TickableSoundInstance.
     */
    public static float computeTickableMultiplier(SoundInstance sound) {
        if (sound == null) {
            return 1.0F;
        }
        TrackedTickable tracked = ACTIVE_TICKABLES.get(sound);
        if (tracked == null) {
            return 1.0F;
        }
        float rawVolume = readSafeRawVolume(sound);
        return computeMultiplierInternal(sound, tracked, rawVolume);
    }

    /**
     * Overload used from SoundEngine#play where rawVolume has already been sampled once.
     */
    public static float computeTickableMultiplier(SoundInstance sound, float rawVolume) {
        if (sound == null) {
            return 1.0F;
        }
        TrackedTickable tracked = ACTIVE_TICKABLES.get(sound);
        if (tracked == null) {
            return 1.0F;
        }
        return computeMultiplierInternal(sound, tracked, rawVolume);
    }

    private static float computeMultiplierInternal(SoundInstance sound, TrackedTickable tracked, float rawVolume) {
        long nowMs = System.currentTimeMillis();
        tracked.pulseActivityIfDue(sound, rawVolume, nowMs);

        SoundGroup group = tracked.group;
        float groupScale = group.getEffectiveVolume();
        if (group.isMuted() || groupScale <= 0.001F) {
            return 0.0F;
        }

        float peakMultiplier = tracked.resolvePeakMultiplier(sound, rawVolume, groupScale, nowMs);
        float combined = groupScale * peakMultiplier;
        return Math.max(0.0F, Math.min(1.0F, combined));
    }

    private static float readSafeRawVolume(SoundInstance sound) {
        try {
            float v = sound.getVolume();
            if (Float.isFinite(v)) {
                return Math.max(0.0F, v);
            }
        } catch (Throwable ignored) {
        }
        return 1.0F;
    }

    private static final class TrackedTickable {
        final SoundGroup group;
        final PeakVolumeProtector peakProtector;

        volatile long lastActivityPulseMs = 0L;
        volatile long lastPeakEvalMs = 0L;
        volatile boolean lastEnabledState = false;
        volatile int lastThresholdDb = -1;
        volatile float lastEvaluatedGroupScale = -1.0F;
        volatile boolean lastWasTriggered = false;
        volatile float cachedPeakMultiplier = 1.0F;

        TrackedTickable(SoundGroup group, PeakVolumeProtector peakProtector) {
            this.group = group;
            this.peakProtector = peakProtector;
        }

        void pulseActivityIfDue(SoundInstance sound, float rawVolume, long nowMs) {
            if (nowMs - lastActivityPulseMs < ACTIVITY_PULSE_INTERVAL_MS) {
                return;
            }
            lastActivityPulseMs = nowMs;
            if (rawVolume <= 0.001F) {
                return;
            }
            float distFactor = PeakVolumeProtector.computeDistanceAttenuation(sound, rawVolume);
            if (distFactor <= 0.01F) {
                return;
            }
            float impulse = Math.max(0.12F, Math.min(1.0F, Math.min(1.0F, rawVolume) * distFactor));
            group.recordSound(impulse, nowMs);
        }

        float resolvePeakMultiplier(SoundInstance sound, float rawVolume, float groupScale, long nowMs) {
            if (peakProtector == null) {
                return 1.0F;
            }
            boolean enabled = peakProtector.isEnabled();
            if (!enabled) {
                this.lastEnabledState = false;
                this.lastWasTriggered = false;
                this.cachedPeakMultiplier = 1.0F;
                return 1.0F;
            }

            int thresholdDb = peakProtector.getThresholdDb();
            boolean configOrScaleChanged = !this.lastEnabledState
                    || this.lastThresholdDb != thresholdDb
                    || Math.abs(this.lastEvaluatedGroupScale - groupScale) > 0.005F;

            if (configOrScaleChanged || this.lastPeakEvalMs == 0L || (nowMs - this.lastPeakEvalMs) >= PEAK_EVAL_INTERVAL_MS) {
                boolean isFirstEval = this.lastPeakEvalMs == 0L;
                this.lastPeakEvalMs = nowMs;
                this.lastEnabledState = true;
                this.lastThresholdDb = thresholdDb;
                this.lastEvaluatedGroupScale = groupScale;

                // Emit HUD flash pulse on fresh trigger or threshold/toggle transition, avoiding per-tick alert spam;
                // only record into the 150ms transient stacking window on initial playback so running machines never self-stack.
                boolean shouldEmitPulse = !this.lastWasTriggered || configOrScaleChanged;
                PeakVolumeProtector.EvaluationResult result = peakProtector.evaluate(
                        sound,
                        group,
                        rawVolume,
                        groupScale,
                        shouldEmitPulse,
                        isFirstEval
                );
                this.lastWasTriggered = result.triggered();
                this.cachedPeakMultiplier = result.multiplier();
            }
            return this.cachedPeakMultiplier;
        }
    }
}
