/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.entity;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongBidirectionalIterator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.*;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.block.AbstractBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.entity.EntityLookup;
import net.minecraft.world.entity.EntityTrackingSection;
import net.minecraft.world.entity.SectionedEntityCache;
import net.minecraft.world.entity.SimpleEntityLookup;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class EntityUtils {
    private static final BlockPos.Mutable testPos = new BlockPos.Mutable();

    private EntityUtils() {
    }

    public static boolean isAttackable(EntityType<?> type) {
        return type != EntityType.AREA_EFFECT_CLOUD && type != EntityType.ARROW && type != EntityType.FALLING_BLOCK && type != EntityType.FIREWORK_ROCKET && type != EntityType.ITEM && type != EntityType.LLAMA_SPIT && type != EntityType.SPECTRAL_ARROW && type != EntityType.ENDER_PEARL && type != EntityType.EXPERIENCE_BOTTLE && type != EntityType.SPLASH_POTION && type != EntityType.LINGERING_POTION && type != EntityType.TRIDENT && type != EntityType.LIGHTNING_BOLT && type != EntityType.FISHING_BOBBER && type != EntityType.EXPERIENCE_ORB && type != EntityType.EGG;
    }

    public static boolean isRideable(EntityType<?> type) {
        return type == EntityType.PIG ||
            type == EntityType.STRIDER ||
            type == EntityType.HORSE ||
            type == EntityType.DONKEY ||
            type == EntityType.MULE ||
            type == EntityType.SKELETON_HORSE ||
            type == EntityType.ZOMBIE_HORSE ||
            type == EntityType.LLAMA ||
            type == EntityType.TRADER_LLAMA ||
            type == EntityType.CAMEL ||
            type == EntityType.CAMEL_HUSK ||
            type == EntityType.MINECART ||
            type == EntityType.OAK_BOAT ||
            type == EntityType.SPRUCE_BOAT ||
            type == EntityType.BIRCH_BOAT ||
            type == EntityType.JUNGLE_BOAT ||
            type == EntityType.ACACIA_BOAT ||
            type == EntityType.CHERRY_BOAT ||
            type == EntityType.DARK_OAK_BOAT ||
            type == EntityType.PALE_OAK_BOAT ||
            type == EntityType.MANGROVE_BOAT ||
            type == EntityType.BAMBOO_RAFT ||
            type == EntityType.ACACIA_CHEST_BOAT ||
            type == EntityType.BIRCH_CHEST_BOAT ||
            type == EntityType.CHERRY_CHEST_BOAT ||
            type == EntityType.DARK_OAK_CHEST_BOAT ||
            type == EntityType.JUNGLE_CHEST_BOAT ||
            type == EntityType.MANGROVE_CHEST_BOAT ||
            type == EntityType.OAK_CHEST_BOAT ||
            type == EntityType.PALE_OAK_CHEST_BOAT ||
            type == EntityType.SPRUCE_CHEST_BOAT ||
            type == EntityType.BAMBOO_CHEST_RAFT ||
            type == EntityType.NAUTILUS ||
            type == EntityType.ZOMBIE_NAUTILUS ||
            type == EntityType.HAPPY_GHAST;
    }

    public static float getTotalHealth(LivingEntity target) {
        return target.getHealth() + target.getAbsorptionAmount();
    }

    // ================================================================
    //  举盾判定：原版 isBlocking + 主手盾牌补偿
    // ================================================================

    private static final int SHIELD_MAIN_HAND_WINDOW = 60; // 3 秒（20 ticks/s）
    private static final double BLOCK_VIEW_YAW = 60.0;
    private static final double BLOCK_VIEW_PITCH = 60.0;

    // 实体 UUID -> 主手首次出现盾牌的 tick
    private static final Map<UUID, Integer> shieldMainHandStart = new HashMap<>();

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(EntityUtils.class);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private static void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        int tick = mc.player.age;
        Set<UUID> present = new HashSet<>();

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player) continue;

            present.add(player.getUuid());

            if (player.getMainHandStack().isOf(Items.SHIELD)) {
                shieldMainHandStart.putIfAbsent(player.getUuid(), tick);
            } else {
                shieldMainHandStart.remove(player.getUuid());
            }
        }

        // 清理已离开世界的玩家，避免重进后沿用旧时间
        shieldMainHandStart.keySet().removeIf(uuid -> !present.contains(uuid));
    }

    /**
     * 对方是否处于“举盾”状态：
     * 1. 原版 isBlocking()（含副手），不做额外判定；
     * 2. 主手盾牌 + 主手刚拿出盾牌 3 秒内 + 对方视线看向我（yaw/pitch 各 ±60° 的视野内包含我碰撞箱的 8 个角点）。
     * 主手拿盾超过 3 秒则不算举盾。
     */
    public static boolean isEffectivelyBlocking(LivingEntity target) {
        if (target == null) return false;

        // 原版判定（副手盾牌等），不追加
        if (target.isBlocking()) return true;

        // 主手必须是盾牌
        if (!target.getMainHandStack().isOf(Items.SHIELD)) return false;

        int tick = mc.player != null ? mc.player.age : 0;
        Integer start = shieldMainHandStart.get(target.getUuid());

        if (start == null) {
            start = tick;
            shieldMainHandStart.put(target.getUuid(), tick);
        }

        // 主手拿盾超过 3 秒 → 不算举盾
        if (tick - start > SHIELD_MAIN_HAND_WINDOW) return false;

        // 对方视线看向我
        return isLookingAtMe(target);
    }

    // 对方视线（yaw/pitch 各 ±60°）是否包含我碰撞箱的任一角点
    private static boolean isLookingAtMe(LivingEntity viewer) {
        if (mc.player == null) return false;

        Box box = mc.player.getBoundingBox();
        Vec3d eye = viewer.getEyePos();

        double viewerYaw = viewer.getYaw();
        double viewerPitch = viewer.getPitch();

        double[] xs = { box.minX, box.maxX };
        double[] ys = { box.minY, box.maxY };
        double[] zs = { box.minZ, box.maxZ };

        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    Vec3d dir = new Vec3d(x, y, z).subtract(eye);
                    if (dir.lengthSquared() < 1.0E-6) return true;

                    double targetYaw = Math.toDegrees(Math.atan2(-dir.x, dir.z));
                    double horizontal = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
                    double targetPitch = -Math.toDegrees(Math.atan2(dir.y, horizontal));

                    double yawDiff = Math.abs(MathHelper.wrapDegrees((float) (targetYaw - viewerYaw)));
                    double pitchDiff = Math.abs(targetPitch - viewerPitch);

                    if (yawDiff <= BLOCK_VIEW_YAW && pitchDiff <= BLOCK_VIEW_PITCH) return true;
                }
            }
        }

        return false;
    }

    public static int getPing(PlayerEntity player) {
        if (mc.getNetworkHandler() == null) return 0;

        PlayerListEntry playerListEntry = mc.getNetworkHandler().getPlayerListEntry(player.getUuid());
        if (playerListEntry == null) return 0;
        return playerListEntry.getLatency();
    }

    public static GameMode getGameMode(PlayerEntity player) {
        if (player == null) return null;
        PlayerListEntry playerListEntry = mc.getNetworkHandler().getPlayerListEntry(player.getUuid());
        if (playerListEntry == null) return null;
        return playerListEntry.getGameMode();
    }

    @SuppressWarnings("deprecation") // Use of AbstractBlock.AbstractBlockState#blocksMovement
    public static boolean isAboveWater(Entity entity) {
        BlockPos.Mutable blockPos = entity.getBlockPos().mutableCopy();
        int bottom = mc.world.getBottomY();

        while (blockPos.getY() > bottom) {
            BlockState state = mc.world.getBlockState(blockPos);

            if (state.blocksMovement()) break;

            Fluid fluid = state.getFluidState().getFluid();
            if (fluid == Fluids.WATER || fluid == Fluids.FLOWING_WATER) {
                return true;
            }

            blockPos.move(0, -1, 0);
        }

        return false;
    }

    public static boolean isInCobweb(Entity entity) {
        return mc.world.getStatesInBoxIfLoaded(entity.getBoundingBox()).anyMatch(state -> state.isOf(Blocks.COBWEB));
    }

    public static boolean isInRenderDistance(Entity entity) {
        if (entity == null) return false;
        return isInRenderDistance(entity.getX(), entity.getZ());
    }

    public static boolean isInRenderDistance(BlockEntity entity) {
        if (entity == null) return false;
        return isInRenderDistance(entity.getPos().getX(), entity.getPos().getZ());
    }

    public static boolean isInRenderDistance(BlockPos pos) {
        if (pos == null) return false;
        return isInRenderDistance(pos.getX(), pos.getZ());
    }

    public static boolean isInRenderDistance(double posX, double posZ) {
        double x = Math.abs(mc.gameRenderer.getCamera().getCameraPos().x - posX);
        double z = Math.abs(mc.gameRenderer.getCamera().getCameraPos().z - posZ);
        double d = (mc.options.getViewDistance().getValue() + 1) * 16;

        return x < d && z < d;
    }

    public static BlockPos getCityBlock(PlayerEntity player) {
        if (player == null) return null;

        double bestDistanceSquared = 6 * 6;
        Direction bestDirection = null;

        for (Direction direction : DirectionAccessor.meteor$getHorizontal()) {
            testPos.set(player.getBlockPos().offset(direction));

            Block block = mc.world.getBlockState(testPos).getBlock();
            if (block != Blocks.OBSIDIAN && block != Blocks.NETHERITE_BLOCK && block != Blocks.CRYING_OBSIDIAN
                && block != Blocks.RESPAWN_ANCHOR && block != Blocks.ANCIENT_DEBRIS) continue;

            double testDistanceSquared = PlayerUtils.squaredDistanceTo(testPos);
            if (testDistanceSquared < bestDistanceSquared) {
                bestDistanceSquared = testDistanceSquared;
                bestDirection = direction;
            }
        }

        if (bestDirection == null) return null;
        return player.getBlockPos().offset(bestDirection);
    }

    public static String getName(Entity entity) {
        if (entity == null) return null;
        if (entity instanceof PlayerEntity) return entity.getName().getString();
        return entity.getType().getName().getString();
    }

    public static Color getColorFromDistance(Entity entity) {
        // Credit to Icy from Stackoverflow
        Color distanceColor = new Color(255, 255, 255);
        double distance = PlayerUtils.distanceToCamera(entity);
        double percent = distance / 60;

        if (percent < 0 || percent > 1) {
            distanceColor.set(0, 255, 0, 255);
            return distanceColor;
        }

        int r, g;

        if (percent < 0.5) {
            r = 255;
            g = (int) (255 * percent / 0.5);  // Closer to 0.5, closer to yellow (255,255,0)
        } else {
            g = 255;
            r = 255 - (int) (255 * (percent - 0.5) / 0.5); // Closer to 1.0, closer to green (0,255,0)
        }

        distanceColor.set(r, g, 0, 255);
        return distanceColor;
    }

    public static Color getColorFromHealth(Entity entity, Color nonLivingEntityColor) {
        // For entities without health (items, pearls, etc.)
        if (!(entity instanceof LivingEntity living)) {
            return new Color(nonLivingEntityColor);
        }

        float health = living.getHealth();
        float maxHealth = living.getMaxHealth();

        if (maxHealth <= 0) {
            return new Color(nonLivingEntityColor);
        }

        double percent = health / maxHealth;

        percent = Math.max(0.0, Math.min(1.0, percent));

        int r, g;

        if (percent < 0.5) {
            // Red to Yellow
            r = 255;
            g = (int) (255 * (percent / 0.5));
        } else {
            // Yellow to Green
            g = 255;
            r = 255 - (int) (255 * ((percent - 0.5) / 0.5));
        }

        return new Color(r, g, 0, 255);
    }

    public static boolean intersectsWithEntity(Box box, Predicate<Entity> predicate) {
        EntityLookup<Entity> entityLookup = ((WorldAccessor) mc.world).meteor$getEntityLookup();

        // Fast implementation using SimpleEntityLookup that returns on the first intersecting entity
        if (entityLookup instanceof SimpleEntityLookup<Entity> simpleEntityLookup) {
            SectionedEntityCache<Entity> cache = ((SimpleEntityLookupAccessor) simpleEntityLookup).meteor$getCache();
            LongSortedSet trackedPositions = ((SectionedEntityCacheAccessor) cache).meteor$getTrackedPositions();
            Long2ObjectMap<EntityTrackingSection<Entity>> trackingSections = ((SectionedEntityCacheAccessor) cache).meteor$getTrackingSections();

            int i = ChunkSectionPos.getSectionCoord(box.minX - 2);
            int j = ChunkSectionPos.getSectionCoord(box.minY - 2);
            int k = ChunkSectionPos.getSectionCoord(box.minZ - 2);
            int l = ChunkSectionPos.getSectionCoord(box.maxX + 2);
            int m = ChunkSectionPos.getSectionCoord(box.maxY + 2);
            int n = ChunkSectionPos.getSectionCoord(box.maxZ + 2);

            for (int o = i; o <= l; o++) {
                long p = ChunkSectionPos.asLong(o, 0, 0);
                long q = ChunkSectionPos.asLong(o, -1, -1);
                LongBidirectionalIterator longIterator = trackedPositions.subSet(p, q + 1).iterator();

                while (longIterator.hasNext()) {
                    long r = longIterator.nextLong();
                    int s = ChunkSectionPos.unpackY(r);
                    int t = ChunkSectionPos.unpackZ(r);

                    if (s >= j && s <= m && t >= k && t <= n) {
                        EntityTrackingSection<Entity> entityTrackingSection = trackingSections.get(r);

                        if (entityTrackingSection != null && entityTrackingSection.getStatus().shouldTrack()) {
                            for (Entity entity : ((EntityTrackingSectionAccessor) entityTrackingSection).<Entity>meteor$getCollection()) {
                                if (entity.getBoundingBox().intersects(box) && predicate.test(entity)) return true;
                            }
                        }
                    }
                }
            }

            return false;
        }

        // Slow implementation that loops every entity if for some reason the EntityLookup implementation is changed
        AtomicBoolean found = new AtomicBoolean(false);

        entityLookup.forEachIntersects(box, entity -> {
            if (!found.get() && predicate.test(entity)) found.set(true);
        });

        return found.get();
    }

    public static EntityType<?> getGroup(Entity entity) {
        return entity.getType();
    }

    // Copied from ServerPlayNetworkHandler#isEntityOnAir
    public static boolean isOnAir(Entity entity) {
        return entity.getEntityWorld().getStatesInBox(entity.getBoundingBox().expand(0.0625).stretch(0.0, -0.55, 0.0)).allMatch(AbstractBlock.AbstractBlockState::isAir);
    }
}
