package com.quickmuffle.audio;

import com.quickmuffle.config.MuffleConfigManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Central client-side registry and lifecycle manager for all SoundGroups.
 */
public class SoundGroupManager {
    private final MuffleConfigManager configManager;
    private final Map<String, SoundGroup> groups = new ConcurrentHashMap<>();

    public SoundGroupManager(MuffleConfigManager configManager) {
        this.configManager = configManager;
    }

    public MuffleConfigManager getConfigManager() {
        return configManager;
    }

    public void initialize() {
        configManager.load();
    }

    public SoundGroup getExisting(String groupId) {
        return groups.get(groupId);
    }

    public boolean hasGroupOrConfig(String groupId) {
        return groups.containsKey(groupId) || configManager.getSavedGroup(groupId) != null;
    }

    public SoundGroup getOrCreate(
            String groupId,
            SoundGroup.GroupKind kind,
            ResourceLocation targetId,
            Supplier<Component> fallbackNameSupplier
    ) {
        SoundGroup existing = groups.get(groupId);
        if (existing != null) {
            return existing;
        }
        return groups.computeIfAbsent(groupId, id -> {
            Component fallback = fallbackNameSupplier != null ? fallbackNameSupplier.get() : Component.literal(id);
            SoundGroup created = new SoundGroup(id, kind, targetId, fallback);
            MuffleConfigManager.GroupConfigData saved = configManager.getSavedGroup(id);
            if (saved != null) {
                created.applyConfig(saved.volumeScale, saved.muted, saved.lastNonZeroVolume);
            }
            return created;
        });
    }

    public void adjustVolume(SoundGroup group, float delta) {
        if (group != null && group.adjustVolume(delta)) {
            configManager.updateGroupAndMarkDirty(group);
        }
    }

    public void toggleMute(SoundGroup group) {
        if (group != null) {
            group.toggleMute();
            configManager.updateGroupAndMarkDirty(group);
        }
    }

    /**
     * Returns up to {@code maxCount} recently active sound groups sorted by live loudness and recency.
     */
    public List<SoundGroup> getTopActiveGroups(int maxCount, long nowMs) {
        long windowMs = configManager.getActiveWindowMs();
        List<ScoredGroup> candidates = new ArrayList<>();
        for (SoundGroup group : groups.values()) {
            float score = group.getActivityScore(nowMs, windowMs);
            if (score > 0.0F) {
                candidates.add(new ScoredGroup(group, score));
            }
        }
        candidates.sort(Comparator.comparingDouble((ScoredGroup sg) -> sg.score).reversed()
                .thenComparingLong(sg -> -sg.group.getLastActiveTimeMs()));

        int limit = Math.min(maxCount, candidates.size());
        List<SoundGroup> result = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            result.add(candidates.get(i).group);
        }
        return result;
    }

    public void tick() {
        configManager.tickDebouncedSave(groups.values());
    }

    public void flushConfig() {
        configManager.saveNow(groups.values());
    }

    private record ScoredGroup(SoundGroup group, float score) {
    }
}
