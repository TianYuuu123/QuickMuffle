package com.quickmuffle.hud;

import com.quickmuffle.audio.SoundGroup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.DeferredSpawnEggItem;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches safe 16x16 ItemStack icons for any vanilla or modded entity, block, or generic sound group.
 */
public final class SoundIconCache {
    private static final Map<String, ItemStack> ICON_CACHE = new ConcurrentHashMap<>();

    private SoundIconCache() {
    }

    public static ItemStack getIcon(SoundGroup group) {
        return ICON_CACHE.computeIfAbsent(group.getGroupId(), id -> resolveIcon(group));
    }

    private static ItemStack resolveIcon(SoundGroup group) {
        ResourceLocation targetId = group.getTargetId();
        return switch (group.getKind()) {
            case ENTITY -> resolveEntityIcon(targetId);
            case BLOCK -> resolveBlockIcon(targetId);
            case GENERIC -> resolveGenericIcon(targetId);
        };
    }

    private static ItemStack resolveEntityIcon(ResourceLocation entityId) {
        if (entityId != null && BuiltInRegistries.ENTITY_TYPE.containsKey(entityId)) {
            EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.get(entityId);

            // Iconic heads for signature mobs and bosses
            if (type == EntityType.ENDER_DRAGON) {
                return new ItemStack(Items.DRAGON_HEAD);
            }
            if (type == EntityType.WITHER || type == EntityType.WITHER_SKELETON) {
                return new ItemStack(Items.WITHER_SKELETON_SKULL);
            }
            if (type == EntityType.CREEPER) {
                return new ItemStack(Items.CREEPER_HEAD);
            }
            if (type == EntityType.ZOMBIE) {
                return new ItemStack(Items.ZOMBIE_HEAD);
            }
            if (type == EntityType.SKELETON) {
                return new ItemStack(Items.SKELETON_SKULL);
            }
            if (type == EntityType.PIGLIN) {
                return new ItemStack(Items.PIGLIN_HEAD);
            }
            if (type == EntityType.PLAYER) {
                return new ItemStack(Items.PLAYER_HEAD);
            }

            // Vanilla & NeoForge modded spawn eggs
            SpawnEggItem spawnEgg = SpawnEggItem.byId(type);
            if (spawnEgg == null) {
                spawnEgg = DeferredSpawnEggItem.deferredOnlyById(type);
            }
            if (spawnEgg != null) {
                return new ItemStack(spawnEgg);
            }

            // Non-mob noisy entities
            if (type == EntityType.MINECART || type == EntityType.CHEST_MINECART
                    || type == EntityType.FURNACE_MINECART || type == EntityType.HOPPER_MINECART
                    || type == EntityType.TNT_MINECART || type == EntityType.COMMAND_BLOCK_MINECART) {
                return new ItemStack(Items.MINECART);
            }
            if (type == EntityType.BOAT || type == EntityType.CHEST_BOAT) {
                return new ItemStack(Items.OAK_BOAT);
            }
            if (type == EntityType.IRON_GOLEM) {
                return new ItemStack(Items.IRON_BLOCK);
            }
            if (type == EntityType.SNOW_GOLEM) {
                return new ItemStack(Items.CARVED_PUMPKIN);
            }
            if (type == EntityType.TNT) {
                return new ItemStack(Items.TNT);
            }
            if (type == EntityType.FIREWORK_ROCKET) {
                return new ItemStack(Items.FIREWORK_ROCKET);
            }
            if (type == EntityType.LIGHTNING_BOLT) {
                return new ItemStack(Items.LIGHTNING_ROD);
            }
        }
        return new ItemStack(Items.BELL);
    }

    private static ItemStack resolveBlockIcon(ResourceLocation blockId) {
        if (blockId != null && BuiltInRegistries.BLOCK.containsKey(blockId)) {
            Block block = BuiltInRegistries.BLOCK.get(blockId);
            if (block == Blocks.LAVA) {
                return new ItemStack(Items.LAVA_BUCKET);
            }
            if (block == Blocks.WATER) {
                return new ItemStack(Items.WATER_BUCKET);
            }
            if (block == Blocks.NETHER_PORTAL) {
                return new ItemStack(Items.CRYING_OBSIDIAN);
            }
            if (block == Blocks.END_PORTAL) {
                return new ItemStack(Items.ENDER_EYE);
            }
            if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) {
                return new ItemStack(Items.FLINT_AND_STEEL);
            }
            if (block == Blocks.PISTON_HEAD || block == Blocks.MOVING_PISTON) {
                return new ItemStack(Items.PISTON);
            }
            Item item = block.asItem();
            if (item != Items.AIR) {
                return new ItemStack(item);
            }
        }
        return new ItemStack(Items.NOTE_BLOCK);
    }

    private static ItemStack resolveGenericIcon(ResourceLocation soundId) {
        if (soundId != null) {
            String path = soundId.getPath().toLowerCase(Locale.ROOT);
            if (path.contains("weather") || path.contains("rain") || path.contains("water")) {
                return new ItemStack(Items.WATER_BUCKET);
            }
            if (path.contains("lava")) {
                return new ItemStack(Items.LAVA_BUCKET);
            }
            if (path.contains("portal")) {
                return new ItemStack(Items.OBSIDIAN);
            }
            if (path.contains("totem")) {
                return new ItemStack(Items.TOTEM_OF_UNDYING);
            }
            if (path.contains("elytra")) {
                return new ItemStack(Items.ELYTRA);
            }
            if (path.contains("anvil")) {
                return new ItemStack(Items.ANVIL);
            }
            if (path.contains("door") || path.contains("gate")) {
                return new ItemStack(Items.OAK_DOOR);
            }
            if (path.contains("explode") || path.contains("tnt")) {
                return new ItemStack(Items.TNT);
            }
            if (path.contains("fire") || path.contains("campfire")) {
                return new ItemStack(Items.CAMPFIRE);
            }
        }
        return new ItemStack(Items.NOTE_BLOCK);
    }
}
