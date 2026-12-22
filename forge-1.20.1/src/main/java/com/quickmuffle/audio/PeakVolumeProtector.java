package com.quickmuffle.audio;

import com.quickmuffle.config.MuffleConfigManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;

import java.util.Locale;

/**
 * Peak Volume Protection engine:
 * Estimates perceived ear-level dB calibrated around Totem of Undying activation and Ghast screams (~85-88 dB),
 * tracks 150ms multi-sound transient stacking (e.g. Totem + big_fall + hurt or chain explosions),
 * and applies dynamic logarithmic dB compression (at least -12 dB / <= 0.25F, floored at 0.05F).
 */
public class PeakVolumeProtector {
    public static final float MIN_TRIGGER_ATTENUATION_DB = 12.0F;
    public static final float MAX_TRIGGER_MULTIPLIER = 0.25F;
    public static final float MIN_PROTECTION_MULTIPLIER = 0.05F;
    public static final long TRIGGER_FLASH_DURATION_MS = 1500L;

    private static final float BASE_FULL_SCALE_DB = 68.0F;
    private static final float REFERENCE_LOUD_BOOST_DB = 18.0F;
    private static final float GLOBAL_NON_ATTENUATED_BOOST_DB = 11.0F;
    private static final float HIGH_IMPACT_KEYWORD_BOOST_DB = 8.5F;
    private static final float MAX_INTRINSIC_BOOST_DB = 20.0F;

    // 150ms zero-GC ring buffer for simultaneous transient sound energy stacking
    private static final int ENERGY_WINDOW_SLOTS = 16;
    private static final long ENERGY_WINDOW_MS = 150L;
    private static final float STACK_MIN_AMPLITUDE = 0.35F;
    private static final float MAX_STACK_BOOST_DB = 10.0F;

    private final MuffleConfigManager configManager;

    private final Object energyWindowLock = new Object();
    private final long[] energyWindowTimestamps = new long[ENERGY_WINDOW_SLOTS];
    private final float[] energyWindowSq = new float[ENERGY_WINDOW_SLOTS];
    private int energyWindowCursor = 0;

    private volatile long lastTriggeredTimeMs = 0L;
    private volatile Component lastTriggeredSourceName = Component.empty();
    private volatile int lastTriggeredDb = 0;

    public PeakVolumeProtector(MuffleConfigManager configManager) {
        this.configManager = configManager;
    }

    public boolean isEnabled() {
        return configManager.isPeakProtectionEnabled();
    }

    public int getThresholdDb() {
        return configManager.getProtectionThresholdDb();
    }

    public long getLastTriggeredTimeMs() {
        return lastTriggeredTimeMs;
    }

    public Component getLastTriggeredSourceName() {
        return lastTriggeredSourceName;
    }

    public int getLastTriggeredDb() {
        return lastTriggeredDb;
    }

    public boolean isRecentlyTriggered(long nowMs) {
        long ts = this.lastTriggeredTimeMs;
        return ts > 0L && (nowMs - ts) >= 0L && (nowMs - ts) <= TRIGGER_FLASH_DURATION_MS;
    }

    /**
     * Returns 1.0F immediately on trigger and decays smoothly to 0.0F over 1.5s for HUD flash feedback.
     */
    public float getTriggerPulseIntensity(long nowMs) {
        long ts = this.lastTriggeredTimeMs;
        if (ts <= 0L) {
            return 0.0F;
        }
        long elapsed = nowMs - ts;
        if (elapsed < 0L || elapsed >= TRIGGER_FLASH_DURATION_MS) {
            return 0.0F;
        }
        return 1.0F - ((float) elapsed / (float) TRIGGER_FLASH_DURATION_MS);
    }

    /**
     * Evaluates a resolved one-shot SoundInstance after applying its SoundGroup scale.
     */
    public EvaluationResult evaluate(SoundInstance sound, SoundGroup group, float rawVolume, float groupScale) {
        return evaluate(sound, group, rawVolume, groupScale, true, true);
    }

    /**
     * Evaluates a resolved SoundInstance after applying its SoundGroup scale.
     */
    public EvaluationResult evaluate(
            SoundInstance sound,
            SoundGroup group,
            float rawVolume,
            float groupScale,
            boolean emitHudPulse
    ) {
        return evaluate(sound, group, rawVolume, groupScale, emitHudPulse, emitHudPulse);
    }

    /**
     * Evaluates a resolved SoundInstance with dynamic logarithmic dB compression and optional
     * 150ms transient stacking contribution.
     *
     * @param sound                 the underlying SoundInstance (resolved so getVolume() and getSound() are valid)
     * @param group                 the SoundGroup owning this sound
     * @param rawVolume             delegate.getVolume() before group scaling
     * @param groupScale            current effective group multiplier [0.0F ~ 1.0F]
     * @param emitHudPulse          whether triggering should refresh the 1.5s HUD alert pulse
     * @param recordTransientEnergy whether to push this sound's energy into the 150ms transient stacking window
     *                              (false for periodic tickable re-evaluations to prevent self-stacking)
     */
    public EvaluationResult evaluate(
            SoundInstance sound,
            SoundGroup group,
            float rawVolume,
            float groupScale,
            boolean emitHudPulse,
            boolean recordTransientEnergy
    ) {
        if (!configManager.isPeakProtectionEnabled() || rawVolume <= 0.001F || groupScale <= 0.001F) {
            return EvaluationResult.PASS;
        }

        float distFactor = computeDistanceAttenuation(sound, rawVolume);
        float earAmplitude = Math.min(1.0F, rawVolume) * distFactor * groupScale;
        if (earAmplitude <= 0.001F) {
            return EvaluationResult.PASS;
        }

        long nowMs = System.currentTimeMillis();
        float singleDb = estimatePerceivedDbFromAmplitude(sound, rawVolume, earAmplitude);
        float stackBoostDb = computeAndRecordTransientStackBoostDb(earAmplitude, nowMs, recordTransientEnergy);
        float effectiveDb = Math.max(0.0F, Math.min(115.0F, singleDb + stackBoostDb));

        int thresholdDb = configManager.getProtectionThresholdDb();
        if (effectiveDb > (float) thresholdDb) {
            float excessDb = effectiveDb - (float) thresholdDb;
            // At least -12 dB (0.25F) upon triggering so ear-blasting spikes become noticeably soft immediately;
            // deeper attenuation as sound exceeds threshold further (or user lowers dB threshold), floored at 0.05F.
            float attenuationDb = Math.max(MIN_TRIGGER_ATTENUATION_DB, excessDb * 1.35F + 2.0F);
            float multiplier = (float) Math.pow(10.0D, -attenuationDb / 20.0D);
            multiplier = Math.max(MIN_PROTECTION_MULTIPLIER, Math.min(MAX_TRIGGER_MULTIPLIER, multiplier));

            if (emitHudPulse) {
                this.lastTriggeredTimeMs = nowMs;
                this.lastTriggeredSourceName = group != null
                        ? group.getDisplayName()
                        : Component.literal(String.valueOf(sound.getLocation()));
                this.lastTriggeredDb = Math.round(effectiveDb);
            }
            return new EvaluationResult(true, multiplier, effectiveDb);
        }
        return new EvaluationResult(false, 1.0F, effectiveDb);
    }

    /**
     * Estimates ear-level perceived decibels (dB) for a single sound calibrated so:
     * - Totem of Undying (item.totem.use) & close Ghast scream/warn map to ~85-88 dB.
     * - Close explosions, thunder, Dragon/Wither/Warden/Modded Boss blasts map to ~80-88 dB.
     * - Ordinary footsteps, block placement, idle mobs & ambient noise stay below 70 dB.
     */
    public float estimatePerceivedDb(SoundInstance sound, float rawVolume, float groupScale) {
        float distFactor = computeDistanceAttenuation(sound, rawVolume);
        float earAmplitude = Math.min(1.0F, rawVolume) * distFactor * groupScale;
        if (earAmplitude <= 0.001F) {
            return 0.0F;
        }
        return estimatePerceivedDbFromAmplitude(sound, rawVolume, earAmplitude);
    }

    private float estimatePerceivedDbFromAmplitude(SoundInstance sound, float rawVolume, float earAmplitude) {
        float baseDb = BASE_FULL_SCALE_DB + 20.0F * (float) Math.log10(earAmplitude);
        float intrinsicBoostDb = computeIntrinsicBoostDb(sound, rawVolume);
        return Math.max(0.0F, Math.min(110.0F, baseDb + intrinsicBoostDb));
    }

    private float computeAndRecordTransientStackBoostDb(float earAmplitude, long nowMs, boolean recordTransientEnergy) {
        if (earAmplitude < STACK_MIN_AMPLITUDE) {
            return 0.0F;
        }

        float stackBoostDb = 0.0F;
        float selfEnergySq = earAmplitude * earAmplitude;

        synchronized (energyWindowLock) {
            float windowEnergySq = 0.0F;
            for (int i = 0; i < ENERGY_WINDOW_SLOTS; i++) {
                long ts = energyWindowTimestamps[i];
                if (ts <= 0L) {
                    continue;
                }
                long elapsed = nowMs - ts;
                if (elapsed >= 0L && elapsed < ENERGY_WINDOW_MS) {
                    float decay = 1.0F - ((float) elapsed / (float) ENERGY_WINDOW_MS);
                    windowEnergySq += energyWindowSq[i] * decay;
                }
            }

            if (windowEnergySq > 0.0001F) {
                float combinedAmplitude = (float) Math.sqrt(windowEnergySq + selfEnergySq);
                float ratio = combinedAmplitude / earAmplitude;
                if (ratio > 1.0F) {
                    stackBoostDb = Math.min(MAX_STACK_BOOST_DB, 20.0F * (float) Math.log10(ratio));
                }
            }

            if (recordTransientEnergy) {
                energyWindowTimestamps[energyWindowCursor] = nowMs;
                energyWindowSq[energyWindowCursor] = selfEnergySq;
                energyWindowCursor = (energyWindowCursor + 1) % ENERGY_WINDOW_SLOTS;
            }
        }

        return stackBoostDb;
    }

    public static int safeGetAttenuationDistance(SoundInstance sound) {
        if (sound == null) {
            return 16;
        }
        try {
            Sound resolved = sound.getSound();
            if (resolved != null && resolved.getAttenuationDistance() > 0) {
                return resolved.getAttenuationDistance();
            }
        } catch (Throwable ignored) {
        }
        return 16;
    }

    public static float computeDistanceAttenuation(SoundInstance sound, float rawVolume) {
        if (sound.isRelative() || sound.getAttenuation() == SoundInstance.Attenuation.NONE) {
            return 1.0F;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            return 1.0F;
        }

        int attDist = safeGetAttenuationDistance(sound);

        double effectiveRadius = Math.max(1.0D, rawVolume) * (double) attDist;
        double dx = sound.getX() - player.getX();
        double dy = sound.getY() - player.getEyeY();
        double dz = sound.getZ() - player.getZ();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return (float) Math.max(0.0D, Math.min(1.0D, 1.0D - (dist / effectiveRadius)));
    }

    private float computeIntrinsicBoostDb(SoundInstance sound, float rawVolume) {
        ResourceLocation soundId = sound.getLocation();
        float excessVolDb = rawVolume > 1.0F
                ? (float) Math.min(MAX_INTRINSIC_BOOST_DB, 14.0D * Math.log10(rawVolume))
                : 0.0F;

        // Explicit reference loud sounds (Totem, Ghast scream/warn, plus user-added mod sounds)
        if (configManager.isReferenceLoudSound(soundId)) {
            return Math.max(REFERENCE_LOUD_BOOST_DB, excessVolDb);
        }

        String path = soundId != null ? soundId.getPath().toLowerCase(Locale.ROOT) : "";
        float globalBonus = 0.0F;
        if (sound.getAttenuation() == SoundInstance.Attenuation.NONE && !isSoftGlobalSound(sound, path)) {
            globalBonus = GLOBAL_NON_ATTENUATED_BOOST_DB;
        }

        float keywordBonus = (rawVolume >= 0.80F && isHighImpactSoundPath(path))
                ? HIGH_IMPACT_KEYWORD_BOOST_DB
                : 0.0F;

        return Math.min(MAX_INTRINSIC_BOOST_DB, excessVolDb + globalBonus + keywordBonus);
    }

    private static boolean isSoftGlobalSound(SoundInstance sound, String path) {
        if (path.startsWith("ambient.") || path.startsWith("weather.rain") || path.startsWith("ui.") || path.startsWith("music.")) {
            return true;
        }
        return sound.getSource() == SoundSource.AMBIENT;
    }

    private static boolean isHighImpactSoundPath(String path) {
        return path.contains("explode")
                || path.contains("explosion")
                || path.contains("scream")
                || path.contains("roar")
                || path.contains("shriek")
                || path.contains("sonic_boom")
                || path.contains("warden.sonic_boom")
                || path.contains("thunder")
                || path.contains("trident.thunder")
                || path.contains("totem")
                || path.contains("big_fall")
                || path.contains("anvil.land")
                || path.contains("anvil.destroy")
                || path.contains("mace.smash")
                || path.contains("firework_rocket.large_blast")
                || path.contains("ghast.warn")
                || path.contains("wither.spawn")
                || path.contains("wither.death")
                || path.contains("ender_dragon.death")
                || path.contains("ender_dragon.growl")
                || path.contains("end_portal.spawn");
    }

    public record EvaluationResult(boolean triggered, float multiplier, float estimatedDb) {
        public static final EvaluationResult PASS = new EvaluationResult(false, 1.0F, 0.0F);
    }
}
