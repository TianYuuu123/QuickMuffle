package com.quickmuffle.input;

import com.quickmuffle.audio.SoundGroup;
import com.quickmuffle.audio.SoundGroupManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Set;

/**
 * Resolves the entity or sound-producing block/machine directly under the player's crosshair
 * (including a lightweight 32-block entity raycast for ranged combat targeting like Ghasts and Bosses).
 */
public final class CrosshairTargetFinder {
    private static final double EXTENDED_ENTITY_RANGE = 32.0D;
    private static final double FLUID_BLOCK_RANGE = 8.0D;

    private static final Set<Block> KNOWN_NOISY_BLOCKS = Set.of(
            Blocks.LAVA,
            Blocks.WATER,
            Blocks.NETHER_PORTAL,
            Blocks.END_PORTAL,
            Blocks.PISTON,
            Blocks.STICKY_PISTON,
            Blocks.PISTON_HEAD,
            Blocks.MOVING_PISTON,
            Blocks.NOTE_BLOCK,
            Blocks.JUKEBOX,
            Blocks.CAMPFIRE,
            Blocks.SOUL_CAMPFIRE,
            Blocks.DISPENSER,
            Blocks.DROPPER,
            Blocks.BELL,
            Blocks.BEEHIVE,
            Blocks.BEE_NEST,
            Blocks.CONDUIT,
            Blocks.SCULK_SENSOR,
            Blocks.CALIBRATED_SCULK_SENSOR,
            Blocks.SCULK_SHRIEKER,
            Blocks.RESPAWN_ANCHOR,
            Blocks.STONECUTTER,
            Blocks.FURNACE,
            Blocks.BLAST_FURNACE,
            Blocks.SMOKER,
            Blocks.AMETHYST_CLUSTER,
            Blocks.SMALL_AMETHYST_BUD,
            Blocks.MEDIUM_AMETHYST_BUD,
            Blocks.LARGE_AMETHYST_BUD,
            Blocks.FIRE,
            Blocks.SOUL_FIRE
    );

    private CrosshairTargetFinder() {
    }

    @Nullable
    public static SoundGroup findCrosshairTarget(Minecraft mc, SoundGroupManager groupManager) {
        ClientLevel level = mc.level;
        Entity camera = mc.getCameraEntity();
        if (level == null || camera == null) {
            return null;
        }

        // 1. Extended 32-block entity raycast (clipped against solid blocks so we never target through walls)
        Entity aimedEntity = raycastEntity(level, camera, EXTENDED_ENTITY_RANGE);
        if (aimedEntity != null) {
            return toEntityGroup(aimedEntity, groupManager);
        }

        // 2. Fallback to vanilla short-range crosshair hitResult
        HitResult hitResult = mc.hitResult;
        if (hitResult instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            if (entity != mc.player && isTargetableEntity(entity)) {
                return toEntityGroup(entity, groupManager);
            }
        }

        // 3. Check fluid-inclusive block raycast first (so aiming directly at Lava or Water pins it)
        Vec3 eyePos = camera.getEyePosition(1.0F);
        Vec3 lookVec = camera.getViewVector(1.0F);
        Vec3 fluidEnd = eyePos.add(lookVec.scale(FLUID_BLOCK_RANGE));
        BlockHitResult fluidHit = level.clip(new ClipContext(eyePos, fluidEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, camera));
        if (fluidHit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = fluidHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) {
                Block block = state.getBlock();
                return toBlockGroup(block, groupManager);
            }
        }

        // 4. Check solid block / machine under vanilla hitResult
        if (hitResult instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            if (!state.isAir()) {
                Block block = state.getBlock();
                ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(block);
                String groupId = "block:" + blockId;
                boolean isSoundBlock = level.getBlockEntity(pos) != null
                        || KNOWN_NOISY_BLOCKS.contains(block)
                        || groupManager.hasGroupOrConfig(groupId);
                if (isSoundBlock) {
                    return toBlockGroup(block, groupManager);
                }
            }
        }

        return null;
    }

    @Nullable
    private static Entity raycastEntity(ClientLevel level, Entity camera, double maxRange) {
        Vec3 eyePos = camera.getEyePosition(1.0F);
        Vec3 viewVec = camera.getViewVector(1.0F);
        Vec3 maxEnd = eyePos.add(viewVec.scale(maxRange));

        // Clip against solid blocks to find line-of-sight limit
        BlockHitResult blockHit = level.clip(new ClipContext(eyePos, maxEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, camera));
        double maxDistSq = maxRange * maxRange;
        Vec3 effectiveEnd = maxEnd;
        if (blockHit.getType() != HitResult.Type.MISS) {
            effectiveEnd = blockHit.getLocation();
            maxDistSq = eyePos.distanceToSqr(effectiveEnd);
        }

        AABB searchBox = camera.getBoundingBox().expandTowards(viewVec.scale(maxRange)).inflate(1.25D);
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                camera,
                eyePos,
                effectiveEnd,
                searchBox,
                e -> !e.isSpectator() && e.isAlive() && isTargetableEntity(e),
                maxDistSq
        );
        return entityHit != null ? entityHit.getEntity() : null;
    }

    private static boolean isTargetableEntity(Entity entity) {
        return entity instanceof LivingEntity
                || entity instanceof AbstractMinecart
                || entity instanceof Boat;
    }

    private static SoundGroup toEntityGroup(Entity entity, SoundGroupManager groupManager) {
        EntityType<?> type = entity.getType();
        ResourceLocation entityId = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        return groupManager.getOrCreate(
                "entity:" + entityId,
                SoundGroup.GroupKind.ENTITY,
                entityId,
                type::getDescription
        );
    }

    private static SoundGroup toBlockGroup(Block block, SoundGroupManager groupManager) {
        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(block);
        return groupManager.getOrCreate(
                "block:" + blockId,
                SoundGroup.GroupKind.BLOCK,
                blockId,
                block::getName
        );
    }
}
