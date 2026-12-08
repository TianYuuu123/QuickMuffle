package com.quickmuffle.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.quickmuffle.QuickMuffle;
import com.quickmuffle.audio.SoundGroup;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side JSON configuration manager persisted at config/quickmuffle.json with debounced disk writes.
 */
public class MuffleConfigManager {
    public static final int MIN_PROTECTION_DB = 40;
    public static final int MAX_PROTECTION_DB = 100;
    public static final int DEFAULT_PROTECTION_DB = 75;
    public static final int PROTECTION_DB_STEP = 2;

    public static final List<String> DEFAULT_REFERENCE_LOUD_SOUNDS = List.of(
            "minecraft:item.totem.use",
            "minecraft:entity.ghast.scream",
            "minecraft:entity.ghast.warn"
    );

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long SAVE_DEBOUNCE_MS = 500L;

    private final Path configPath;
    private final Map<String, GroupConfigData> savedGroups = new ConcurrentHashMap<>();

    private volatile float volumeStep = 0.05F;
    private volatile long antiInertiaMs = 120L;
    private volatile long activeWindowMs = 15000L;

    // Peak volume protection settings
    private volatile boolean peakProtectionEnabled = true;
    private volatile int protectionThresholdDb = DEFAULT_PROTECTION_DB;
    private volatile Set<String> referenceLoudSounds = new LinkedHashSet<>(DEFAULT_REFERENCE_LOUD_SOUNDS);

    private volatile boolean dirty = false;
    private volatile long lastModifiedTimeMs = 0L;

    public MuffleConfigManager() {
        this.configPath = FMLPaths.CONFIGDIR.get().resolve("quickmuffle.json");
    }

    public float getVolumeStep() {
        return volumeStep;
    }

    public long getAntiInertiaMs() {
        return antiInertiaMs;
    }

    public long getActiveWindowMs() {
        return activeWindowMs;
    }

    public boolean isPeakProtectionEnabled() {
        return peakProtectionEnabled;
    }

    public int getProtectionThresholdDb() {
        return protectionThresholdDb;
    }

    public int getProtectionDbStep() {
        return PROTECTION_DB_STEP;
    }

    public boolean isReferenceLoudSound(ResourceLocation soundId) {
        if (soundId == null) {
            return false;
        }
        return referenceLoudSounds.contains(soundId.toString().toLowerCase(Locale.ROOT));
    }

    public List<String> getReferenceLoudSounds() {
        return List.copyOf(referenceLoudSounds);
    }

    public synchronized boolean togglePeakProtection() {
        this.peakProtectionEnabled = !this.peakProtectionEnabled;
        markDirty();
        return this.peakProtectionEnabled;
    }

    public synchronized void setPeakProtectionEnabled(boolean enabled) {
        if (this.peakProtectionEnabled != enabled) {
            this.peakProtectionEnabled = enabled;
            markDirty();
        }
    }

    public synchronized boolean adjustProtectionThresholdDb(int deltaDb) {
        if (deltaDb == 0) {
            return false;
        }
        int next = clampDb(this.protectionThresholdDb + deltaDb);
        if (next != this.protectionThresholdDb) {
            this.protectionThresholdDb = next;
            markDirty();
            return true;
        }
        return false;
    }

    public GroupConfigData getSavedGroup(String groupId) {
        return savedGroups.get(groupId);
    }

    public Map<String, GroupConfigData> getAllSavedGroups() {
        return Collections.unmodifiableMap(savedGroups);
    }

    public synchronized void load() {
        if (!Files.exists(configPath)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            ConfigFileModel model = GSON.fromJson(reader, ConfigFileModel.class);
            if (model == null) {
                return;
            }
            if (model.volumeStep > 0.001F && model.volumeStep <= 0.5F) {
                this.volumeStep = model.volumeStep;
            }
            if (model.antiInertiaMs >= 0L && model.antiInertiaMs <= 1000L) {
                this.antiInertiaMs = model.antiInertiaMs;
            }
            if (model.activeWindowMs >= 2000L && model.activeWindowMs <= 120000L) {
                this.activeWindowMs = model.activeWindowMs;
            }

            // Backward-compatible peak protection fields (default when absent in older config files)
            if (model.peakProtectionEnabled != null) {
                this.peakProtectionEnabled = model.peakProtectionEnabled;
            } else {
                this.peakProtectionEnabled = true;
            }
            if (model.protectionThresholdDb != null) {
                this.protectionThresholdDb = clampDb(model.protectionThresholdDb);
            } else {
                this.protectionThresholdDb = DEFAULT_PROTECTION_DB;
            }
            if (model.referenceLoudSounds != null && !model.referenceLoudSounds.isEmpty()) {
                Set<String> sanitized = new LinkedHashSet<>();
                for (String id : model.referenceLoudSounds) {
                    if (id != null && !id.isBlank()) {
                        sanitized.add(id.trim().toLowerCase(Locale.ROOT));
                    }
                }
                if (!sanitized.isEmpty()) {
                    this.referenceLoudSounds = sanitized;
                }
            }

            this.savedGroups.clear();
            if (model.groups != null) {
                for (Map.Entry<String, GroupConfigData> entry : model.groups.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        this.savedGroups.put(entry.getKey(), entry.getValue().sanitized());
                    }
                }
            }
            QuickMuffle.LOGGER.info(
                    "Loaded QuickMuffle config ({} customized groups, peakProtection={} at {}dB).",
                    this.savedGroups.size(),
                    this.peakProtectionEnabled,
                    this.protectionThresholdDb
            );
        } catch (Exception e) {
            QuickMuffle.LOGGER.error("Failed to read QuickMuffle config at {}", configPath, e);
        }
    }

    public void updateGroupAndMarkDirty(SoundGroup group) {
        if (group == null) {
            return;
        }
        if (group.isDefaultConfig()) {
            savedGroups.remove(group.getGroupId());
        } else {
            savedGroups.put(group.getGroupId(), new GroupConfigData(
                    group.getVolumeScale(),
                    group.isMuted(),
                    group.getLastNonZeroVolume()
            ));
        }
        markDirty();
    }

    private void markDirty() {
        this.dirty = true;
        this.lastModifiedTimeMs = System.currentTimeMillis();
    }

    public void tickDebouncedSave(Collection<SoundGroup> liveGroups) {
        if (!dirty) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastModifiedTimeMs >= SAVE_DEBOUNCE_MS) {
            saveNow(liveGroups);
        }
    }

    public synchronized void saveNow(Collection<SoundGroup> liveGroups) {
        if (liveGroups != null) {
            for (SoundGroup group : liveGroups) {
                if (group.isDefaultConfig()) {
                    savedGroups.remove(group.getGroupId());
                } else {
                    savedGroups.put(group.getGroupId(), new GroupConfigData(
                            group.getVolumeScale(),
                            group.isMuted(),
                            group.getLastNonZeroVolume()
                    ));
                }
            }
        }
        if (!dirty && Files.exists(configPath)) {
            return;
        }

        ConfigFileModel model = new ConfigFileModel();
        model.volumeStep = this.volumeStep;
        model.antiInertiaMs = this.antiInertiaMs;
        model.activeWindowMs = this.activeWindowMs;
        model.peakProtectionEnabled = this.peakProtectionEnabled;
        model.protectionThresholdDb = this.protectionThresholdDb;
        model.referenceLoudSounds = new ArrayList<>(this.referenceLoudSounds);
        model.groups = new TreeMap<>(this.savedGroups);

        try {
            Path parent = configPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempPath = configPath.resolveSibling("quickmuffle.json.tmp");
            try (Writer writer = Files.newBufferedWriter(tempPath, StandardCharsets.UTF_8)) {
                GSON.toJson(model, writer);
            }
            Files.move(tempPath, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            this.dirty = false;
        } catch (IOException atomicFail) {
            try (Writer writer = Files.newBufferedWriter(configPath, StandardCharsets.UTF_8)) {
                GSON.toJson(model, writer);
                this.dirty = false;
            } catch (IOException e) {
                QuickMuffle.LOGGER.error("Failed to save QuickMuffle config to {}", configPath, e);
            }
        }
    }

    private static int clampDb(int db) {
        return Math.max(MIN_PROTECTION_DB, Math.min(MAX_PROTECTION_DB, db));
    }

    public static class ConfigFileModel {
        public float volumeStep = 0.05F;
        public long antiInertiaMs = 120L;
        public long activeWindowMs = 15000L;
        public Boolean peakProtectionEnabled = Boolean.TRUE;
        public Integer protectionThresholdDb = DEFAULT_PROTECTION_DB;
        public List<String> referenceLoudSounds = new ArrayList<>(DEFAULT_REFERENCE_LOUD_SOUNDS);
        public Map<String, GroupConfigData> groups = new TreeMap<>();
    }

    public static class GroupConfigData {
        public float volumeScale = 1.0F;
        public boolean muted = false;
        public float lastNonZeroVolume = 1.0F;

        public GroupConfigData() {
        }

        public GroupConfigData(float volumeScale, boolean muted, float lastNonZeroVolume) {
            this.volumeScale = volumeScale;
            this.muted = muted;
            this.lastNonZeroVolume = lastNonZeroVolume;
        }

        public GroupConfigData sanitized() {
            float v = clamp(volumeScale);
            float last = clamp(lastNonZeroVolume);
            boolean m = muted || v <= 0.001F;
            return new GroupConfigData(m ? 0.0F : v, m, last > 0.001F ? last : (v > 0.001F ? v : 1.0F));
        }

        private static float clamp(float val) {
            if (Float.isNaN(val) || Float.isInfinite(val)) {
                return 1.0F;
            }
            return Math.max(0.0F, Math.min(1.0F, val));
        }
    }
}
