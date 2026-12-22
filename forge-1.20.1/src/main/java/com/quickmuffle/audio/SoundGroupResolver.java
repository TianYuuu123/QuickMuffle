package com.quickmuffle.audio;

import com.quickmuffle.QuickMuffle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.sound.PlaySoundEvent;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Multi-stage sound source resolver (vanilla & modded mobs, bosses, blocks, machines, semantic fallback)
 * and real-time sound attenuation/mute interceptor.
 */
public class SoundGroupResolver {
    private static final double ENTITY_SCAN_RADIUS = 5.0D;
    private static final double LARGE_BOSS_SCAN_RADIUS = 10.0D;
    private static final double NEAREST_LIVING_MAX_DIST = 2.0D;

    private final SoundGroupManager groupManager;
    private final PeakVolumeProtector peakProtector;
    private final Map<ResourceLocation, SemanticFallbackTarget> semanticCache = new ConcurrentHashMap<>();
    private final Set<String> loggedIncompatibleSoundClasses = ConcurrentHashMap.newKeySet();

    public SoundGroupResolver(SoundGroupManager groupManager, PeakVolumeProtector peakProtector) {
        this.groupManager = groupManager;
        this.peakProtector = peakProtector;
    }

    public void onPlaySound(PlaySoundEvent event) {
        SoundInstance sound = event.getSound();
        if (sound == null || sound instanceof MuffledSoundInstance) {
            return;
        }
        try {
            handlePlaySound(event, sound);
        } catch (Throwable t) {
            String className = sound.getClass().getName();
            if (loggedIncompatibleSoundClasses.add(className)) {
                QuickMuffle.LOGGER.warn(
                        "QuickMuffle encountered an unexpected error handling SoundInstance {}, passing through unmodified.",
                        className,
                        t
                );
            }
        }
    }

    private void handlePlaySound(PlaySoundEvent event, SoundInstance sound) {
        ResourceLocation soundId = sound.getLocation();
        if (soundId == null || shouldIgnoreSound(sound, soundId)) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        SoundGroup group = resolveSoundGroup(mc, sound, soundId);
        if (group == null) {
            return;
        }

        long nowMs = System.currentTimeMillis();
        float impulse = estimateSoundEnergy(mc, sound);
        group.recordSound(impulse, nowMs);

        // Hybrid architecture: NEVER cancel or wrap TickableSoundInstances so mods' isActive(orig) stays true;
        // real-time muffling, mute, and peak protection are applied cleanly inside SoundEngineMixin.
        if (sound instanceof TickableSoundInstance) {
            TickableSoundTracker.track(sound, group, peakProtector);
            return;
        }

        // Standard one-shot sounds: keep direct cancel on mute and MuffledSoundInstance wrapping
        float scale = group.getEffectiveVolume();
        if (group.isMuted() || scale <= 0.001F) {
            event.setSound(null);
            return;
        }

        if (scale < 0.999F || peakProtector.isEnabled()) {
            event.setSound(new MuffledSoundInstance(sound, group, peakProtector));
        }
    }

    private boolean shouldIgnoreSound(SoundInstance sound, ResourceLocation soundId) {
        SoundSource source = sound.getSource();
        if (source == SoundSource.MASTER
                || source == SoundSource.MUSIC
                || source == SoundSource.RECORDS
                || source == SoundSource.VOICE) {
            return true;
        }
        String path = soundId.getPath();
        if (path.startsWith("ui.") || path.startsWith("music.")) {
            return true;
        }
        // Ignore coordinate-less UI/menu clicks when not in a world
        if (Minecraft.getInstance().level == null) {
            return true;
        }
        return false;
    }

    @Nullable
    private SoundGroup resolveSoundGroup(Minecraft mc, SoundInstance sound, ResourceLocation soundId) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;

        boolean hasWorldPos = !sound.isRelative()
                && Double.isFinite(sound.getX())
                && Double.isFinite(sound.getY())
                && Double.isFinite(sound.getZ())
                && !(sound.getX() == 0.0D && sound.getY() == 0.0D && sound.getZ() == 0.0D);

        String path = soundId.getPath();
        boolean isLikelyBlockOrAmbient = path.startsWith("block.") || path.startsWith("ambient.");

        // Stage 1: Spatial Entity matching (highest priority for mobs & modded bosses)
        if (level != null && hasWorldPos) {
            Entity matchedEntity = matchNearbyEntity(level, player, sound.getX(), sound.getY(), sound.getZ(), soundId, isLikelyBlockOrAmbient);
            if (matchedEntity != null) {
                EntityType<?> type = matchedEntity.getType();
                ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                return groupManager.getOrCreate(
                        "entity:" + entityId,
                        SoundGroup.GroupKind.ENTITY,
                        entityId,
                        type::getDescription
                );
            }

            // Stage 2: Spatial Block & Modded Machine matching
            Block matchedBlock = matchNearbyBlock(level, sound.getX(), sound.getY(), sound.getZ(), soundId);
            if (matchedBlock != null) {
                ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(matchedBlock);
                return groupManager.getOrCreate(
                        "block:" + blockId,
                        SoundGroup.GroupKind.BLOCK,
                        blockId,
                        matchedBlock::getName
                );
            }
        }

        // Stage 3: Semantic path fallback clustering (cached per SoundEvent ResourceLocation)
        SemanticFallbackTarget fallback = semanticCache.computeIfAbsent(soundId, this::resolveSemanticFallback);
        return groupManager.getOrCreate(
                fallback.groupId,
                fallback.kind,
                fallback.targetId,
                () -> resolveFallbackDisplayName(fallback, soundId)
        );
    }

    @Nullable
    private Entity matchNearbyEntity(
            ClientLevel level,
            @Nullable LocalPlayer localPlayer,
            double x,
            double y,
            double z,
            ResourceLocation soundId,
            boolean isLikelyBlockOrAmbient
    ) {
        AABB searchBox = new AABB(
                x - LARGE_BOSS_SCAN_RADIUS, y - LARGE_BOSS_SCAN_RADIUS, z - LARGE_BOSS_SCAN_RADIUS,
                x + LARGE_BOSS_SCAN_RADIUS, y + LARGE_BOSS_SCAN_RADIUS, z + LARGE_BOSS_SCAN_RADIUS
        );
        List<Entity> candidates = level.getEntities((Entity) null, searchBox, e -> e != localPlayer && e.isAlive());
        if (candidates.isEmpty()) {
            return null;
        }

        Vec3 soundPos = new Vec3(x, y, z);
        Entity bestKeywordMatch = null;
        double bestKeywordDistSq = Double.MAX_VALUE;

        Entity bestLivingFallback = null;
        double bestLivingDistSq = NEAREST_LIVING_MAX_DIST * NEAREST_LIVING_MAX_DIST;

        String soundNs = soundId.getNamespace();
        String soundPath = soundId.getPath().toLowerCase(Locale.ROOT);

        for (Entity entity : candidates) {
            double distSq = distanceSqToBoundingBox(entity.getBoundingBox(), soundPos);
            boolean isLarge = entity.getBbWidth() >= 2.0F || entity.getBbHeight() >= 2.5F;
            double allowedRadius = isLarge ? LARGE_BOSS_SCAN_RADIUS : ENTITY_SCAN_RADIUS;
            if (distSq > allowedRadius * allowedRadius) {
                continue;
            }

            ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            if (matchesEntityKeyword(soundNs, soundPath, entityId)) {
                if (distSq < bestKeywordDistSq) {
                    bestKeywordDistSq = distSq;
                    bestKeywordMatch = entity;
                }
            } else if (!isLikelyBlockOrAmbient && entity instanceof LivingEntity && distSq <= bestLivingDistSq) {
                bestLivingDistSq = distSq;
                bestLivingFallback = entity;
            }
        }

        if (bestKeywordMatch != null) {
            return bestKeywordMatch;
        }
        return bestLivingFallback;
    }

    private boolean matchesEntityKeyword(String soundNs, String soundPath, ResourceLocation entityId) {
        String entityNs = entityId.getNamespace();
        String entityPath = entityId.getPath().toLowerCase(Locale.ROOT);

        // Exact token or path containment (e.g. entity.ghast.scream -> ghast; modid:boss_name_roar -> boss_name)
        if (containsWord(soundPath, entityPath)) {
            return entityNs.equals(soundNs) || "minecraft".equals(soundNs) || "minecraft".equals(entityNs);
        }
        // For modded mobs with compound names (e.g. "ender_golem" vs "golem_slam"), check significant tokens within same namespace
        if (entityNs.equals(soundNs) && !"minecraft".equals(entityNs)) {
            String[] tokens = entityPath.split("_");
            for (String token : tokens) {
                if (token.length() >= 4 && containsWord(soundPath, token)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private Block matchNearbyBlock(ClientLevel level, double x, double y, double z, ResourceLocation soundId) {
        BlockPos center = BlockPos.containing(x, y, z);
        String soundNs = soundId.getNamespace();
        String soundPath = soundId.getPath().toLowerCase(Locale.ROOT);

        Block bestBlock = null;
        int bestScore = 0;

        for (int i = -1; i < Direction.values().length; i++) {
            BlockPos pos = i < 0 ? center : center.relative(Direction.values()[i]);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            Block block = state.getBlock();
            ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(block);
            String blockNs = blockId.getNamespace();
            String blockPath = blockId.getPath().toLowerCase(Locale.ROOT);
            boolean sameNamespace = blockNs.equals(soundNs);
            boolean relatedNamespace = !sameNamespace
                    && !"minecraft".equals(soundNs)
                    && !"minecraft".equals(blockNs)
                    && (blockNs.startsWith(soundNs) || soundNs.startsWith(blockNs));
            boolean hasBlockEntity = level.getBlockEntity(pos) != null;

            int score = 0;
            if (containsWord(soundPath, blockPath)) {
                score += sameNamespace ? 100 : (relatedNamespace ? 85 : 60);
            } else if ((sameNamespace || relatedNamespace) && matchesBlockToken(soundPath, blockPath)) {
                score += sameNamespace ? 75 : 65;
            } else if (sameNamespace && hasBlockEntity && !"minecraft".equals(soundNs)) {
                // Modded machine BlockEntity at sound origin with same mod namespace
                score += 65;
            } else if (relatedNamespace && hasBlockEntity) {
                // Cross-addon machine BlockEntity playing base-mod sound (e.g. mekanismgenerators -> mekanism)
                score += 55;
            } else if (sameNamespace && hasBlockEntity && soundPath.startsWith("block.")) {
                score += 45;
            } else if (i < 0 && hasBlockEntity && !"minecraft".equals(blockNs) && !soundPath.startsWith("entity.")) {
                // Exact center position contains a modded BlockEntity emitting a non-entity sound across namespaces
                score += 35;
            }

            if (score > 0 && i < 0) {
                score += 10; // Prefer exact center position
            }
            if (score > bestScore) {
                bestScore = score;
                bestBlock = block;
            }
        }
        return bestBlock;
    }

    private boolean matchesBlockToken(String soundPath, String blockPath) {
        String[] tokens = blockPath.split("_");
        for (String token : tokens) {
            if (token.length() >= 4 && !isGenericMaterialWord(token) && containsWord(soundPath, token)) {
                return true;
            }
        }
        return false;
    }

    private boolean isGenericMaterialWord(String token) {
        return token.equals("block") || token.equals("stone") || token.equals("wood")
                || token.equals("iron") || token.equals("gold") || token.equals("black")
                || token.equals("white") || token.equals("dark") || token.equals("light")
                || token.equals("small") || token.equals("large") || token.equals("wall");
    }

    private SemanticFallbackTarget resolveSemanticFallback(ResourceLocation soundId) {
        String ns = soundId.getNamespace();
        String path = soundId.getPath();
        String[] segments = path.split("\\.");

        if (segments.length >= 2 && "entity".equals(segments[0])) {
            ResourceLocation candidate = ResourceLocation.tryBuild(ns, segments[1]);
            if (candidate != null && BuiltInRegistries.ENTITY_TYPE.containsKey(candidate)) {
                return new SemanticFallbackTarget("entity:" + candidate, SoundGroup.GroupKind.ENTITY, candidate, segments[1]);
            }
        }

        if (segments.length >= 2 && "block".equals(segments[0])) {
            ResourceLocation candidate = ResourceLocation.tryBuild(ns, segments[1]);
            if (candidate != null && BuiltInRegistries.BLOCK.containsKey(candidate)) {
                return new SemanticFallbackTarget("block:" + candidate, SoundGroup.GroupKind.BLOCK, candidate, segments[1]);
            }
            // Handle common block families (e.g. block.wooden_door.* -> oak_door, block.metal_pressure_plate.*)
            if (segments[1].contains("portal")) {
                ResourceLocation portal = ResourceLocation.tryBuild("minecraft", "nether_portal");
                if (portal != null) {
                    return new SemanticFallbackTarget("block:" + portal, SoundGroup.GroupKind.BLOCK, portal, "nether_portal");
                }
            }
        }

        // Cluster by <namespace>:<first two semantic segments> so sub-sounds never scatter
        String prefix = segments.length >= 2 ? (segments[0] + "." + segments[1]) : path;
        String groupId = "sound:" + ns + ":" + prefix;
        return new SemanticFallbackTarget(groupId, SoundGroup.GroupKind.GENERIC, soundId, prefix);
    }

    private Component resolveFallbackDisplayName(SemanticFallbackTarget target, ResourceLocation soundId) {
        if (target.kind == SoundGroup.GroupKind.ENTITY && BuiltInRegistries.ENTITY_TYPE.containsKey(target.targetId)) {
            return BuiltInRegistries.ENTITY_TYPE.get(target.targetId).getDescription();
        }
        if (target.kind == SoundGroup.GroupKind.BLOCK && BuiltInRegistries.BLOCK.containsKey(target.targetId)) {
            return BuiltInRegistries.BLOCK.get(target.targetId).getName();
        }

        // Try QuickMuffle curated translation keys first
        String customKey = "quickmuffle.sound." + soundId.getNamespace() + "." + target.semanticKey;
        if (I18n.exists(customKey)) {
            return Component.translatable(customKey);
        }
        // Try Minecraft vanilla / mod subtitle keys
        String fullSubtitle = "subtitles." + soundId.getPath();
        if (I18n.exists(fullSubtitle)) {
            return Component.translatable(fullSubtitle);
        }
        String prefixSubtitle = "subtitles." + target.semanticKey;
        if (I18n.exists(prefixSubtitle)) {
            return Component.translatable(prefixSubtitle);
        }

        return Component.literal(formatReadableLabel(target.semanticKey));
    }

    private String formatReadableLabel(String raw) {
        String cleaned = raw;
        if (cleaned.startsWith("entity.")) {
            cleaned = cleaned.substring("entity.".length());
        } else if (cleaned.startsWith("block.")) {
            cleaned = cleaned.substring("block.".length());
        } else if (cleaned.startsWith("ambient.")) {
            cleaned = cleaned.substring("ambient.".length());
        } else if (cleaned.startsWith("item.")) {
            cleaned = cleaned.substring("item.".length());
        }
        String[] parts = cleaned.replace('.', '_').split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.length() > 0 ? sb.toString() : raw;
    }

    private float estimateSoundEnergy(Minecraft mc, SoundInstance sound) {
        float baseVol = 0.85F;
        // Never call sound.getSound() during PlaySoundEvent (pre-resolve): mods like AmbientSounds throw NPE or re-roll random sounds.
        try {
            float raw = sound.getVolume();
            if (Float.isFinite(raw) && raw > 0.0F) {
                baseVol = Math.max(0.1F, Math.min(1.5F, raw));
            }
        } catch (Throwable ignored) {
            baseVol = 0.85F;
        }
        if (sound.isRelative() || sound.getAttenuation() == SoundInstance.Attenuation.NONE) {
            return Math.min(1.0F, baseVol * 0.85F);
        }

        LocalPlayer player = mc.player;
        if (player == null) {
            return Math.min(1.0F, baseVol * 0.7F);
        }

        double dx = sound.getX() - player.getX();
        double dy = sound.getY() - player.getEyeY();
        double dz = sound.getZ() - player.getZ();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double maxDist = Math.max(16.0D, 16.0D * baseVol);
        float attenuation = (float) Math.max(0.12D, 1.0D - (dist / maxDist));
        return Math.max(0.12F, Math.min(1.0F, baseVol * attenuation));
    }

    private static double distanceSqToBoundingBox(AABB box, Vec3 point) {
        double dx = Math.max(Math.max(box.minX - point.x, 0.0D), point.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - point.y, 0.0D), point.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - point.z, 0.0D), point.z - box.maxZ);
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean containsWord(String text, String word) {
        if (word.isEmpty() || text.length() < word.length()) {
            return false;
        }
        int idx = text.indexOf(word);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !Character.isLetterOrDigit(text.charAt(idx - 1));
            int end = idx + word.length();
            boolean rightOk = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            idx = text.indexOf(word, idx + 1);
        }
        return false;
    }

    private record SemanticFallbackTarget(
            String groupId,
            SoundGroup.GroupKind kind,
            ResourceLocation targetId,
            String semanticKey
    ) {
    }
}
