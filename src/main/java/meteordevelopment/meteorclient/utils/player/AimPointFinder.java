/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import net.minecraft.entity.Entity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 瞄准点查找工具：实体 / 方块面 / 放置目标。
 * 支持遮挡感知（ignoreWalls = false 时仅返回可达瞄准点，完全遮挡返回 null）。
 * 结果按 tick 缓存，key 包含 ignoreWalls 状态，切换设置会自动失效。
 */
@SuppressWarnings({"unused", "DataFlowIssue"})
public final class AimPointFinder {
    private AimPointFinder() {}

    private record CacheKey(Entity entity, boolean ignoreWalls) {}
    private static final Map<CacheKey, Vec3d> entityCache = new HashMap<>();
    private static int entityCacheTick = -1;

    // ==================== 实体瞄准点 ====================
    public static Vec3d forEntity(Entity entity, boolean ignoreWalls) {
        if (entity == null || mc.player == null) return null;
        ensureEntityCacheFresh();
        CacheKey key = new CacheKey(entity, ignoreWalls);
        if (entityCache.containsKey(key)) return entityCache.get(key);

        Vec3d result = computeForEntity(entity, ignoreWalls);
        entityCache.put(key, result);
        return result;
    }

    private static void ensureEntityCacheFresh() {
        if (mc.player == null) return;
        int tick = mc.player.age;
        if (tick != entityCacheTick) {
            entityCache.clear();
            entityCacheTick = tick;
        }
    }

    private static Vec3d computeForEntity(Entity entity, boolean ignoreWalls) {
        return computeNearestPointOnBox(entity.getBoundingBox(), mc.player.getEyePos(), entity.getEntityPos(), ignoreWalls);
    }

    private static Vec3d computeNearestPointOnBox(Box box, Vec3d eye, Vec3d fallback, boolean ignoreWalls) {
        if (box.contains(eye)) {
            return closestFacePoint(box, eye, fallback);
        }

        double x = MathHelper.clamp(eye.x, box.minX, box.maxX);
        double y = MathHelper.clamp(eye.y, box.minY, box.maxY);
        double z = MathHelper.clamp(eye.z, box.minZ, box.maxZ);
        Vec3d nearest = new Vec3d(x, y, z);

        if (ignoreWalls) return nearest;
        if (isSampleReachable(eye, nearest, box)) return nearest;

        final int points = 16;
        final double step = 1.0 / (points + 1);
        Vec3d bestReachable = null;
        double bestDistSq = Double.MAX_VALUE;

        for (Direction face : Direction.values()) {
            for (int i = 1; i <= points; i++) {
                for (int j = 1; j <= points; j++) {
                    Vec3d sample = getBoxFaceSample(box, face, i * step, j * step);
                    if (!isSampleReachable(eye, sample, box)) continue;
                    double distSq = eye.squaredDistanceTo(sample);
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestReachable = sample;
                    }
                }
            }
        }
        return bestReachable; // 完全遮挡时为 null
    }

    // ==================== 方块瞄准点 ====================
    /**
     * 返回距离玩家眼睛最近的方块表面点（给定方块）。
     * 与 {@link #forEntity} 对称，但目标是单个方块。
     */
    public static Vec3d forBlock(BlockPos pos, boolean ignoreWalls) {
        if (pos == null || mc.player == null || mc.world == null) return null;
        return computeNearestPointOnBox(new Box(pos), mc.player.getEyePos(), pos.toCenterPos(), ignoreWalls);
    }

    private static Vec3d closestFacePoint(Box box, Vec3d eye, Vec3d fallback) {
        double minDist = Double.MAX_VALUE;
        Vec3d best = null;
        for (Direction dir : Direction.values()) {
            Vec3d point;
            double dist;
            switch (dir) {
                case WEST -> {
                    dist = eye.x - box.minX;
                    point = new Vec3d(box.minX, MathHelper.clamp(eye.y, box.minY, box.maxY), MathHelper.clamp(eye.z, box.minZ, box.maxZ));
                }
                case EAST -> {
                    dist = box.maxX - eye.x;
                    point = new Vec3d(box.maxX, MathHelper.clamp(eye.y, box.minY, box.maxY), MathHelper.clamp(eye.z, box.minZ, box.maxZ));
                }
                case DOWN -> {
                    dist = eye.y - box.minY;
                    point = new Vec3d(MathHelper.clamp(eye.x, box.minX, box.maxX), box.minY, MathHelper.clamp(eye.z, box.minZ, box.maxZ));
                }
                case UP -> {
                    dist = box.maxY - eye.y;
                    point = new Vec3d(MathHelper.clamp(eye.x, box.minX, box.maxX), box.maxY, MathHelper.clamp(eye.z, box.minZ, box.maxZ));
                }
                case NORTH -> {
                    dist = eye.z - box.minZ;
                    point = new Vec3d(MathHelper.clamp(eye.x, box.minX, box.maxX), MathHelper.clamp(eye.y, box.minY, box.maxY), box.minZ);
                }
                case SOUTH -> {
                    dist = box.maxZ - eye.z;
                    point = new Vec3d(MathHelper.clamp(eye.x, box.minX, box.maxX), MathHelper.clamp(eye.y, box.minY, box.maxY), box.maxZ);
                }
                default -> { point = null; dist = Double.MAX_VALUE; }
            }
            if (dist < minDist) {
                minDist = dist;
                best = point;
            }
        }
        return best != null ? best : fallback;
    }

    // ==================== 方块面瞄准点 ====================
    public static Vec3d forBlockFace(BlockPos pos, Direction face, double maxDist, boolean ignoreWalls) {
        if (pos == null || face == null || mc.player == null || mc.world == null) return null;

        Vec3d eye = mc.player.getEyePos();
        Box box = new Box(pos);
        if (box.contains(eye)) return null;

        Box unitBox = new Box(0, 0, 0, 1, 1, 1);

        int points = 16;
        double step = 1.0 / (points + 1);
        Vec3d bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (int i = 1; i <= points; i++) {
            for (int j = 1; j <= points; j++) {
                Vec3d sample = getFaceSample(pos, face, i * step, j * step);
                double dist = eye.distanceTo(sample);
                if (dist > maxDist) continue;

                Vec3d dir = sample.subtract(eye);
                double len = dir.length();
                if (len < 1e-6) continue;
                Vec3d sampleExt = sample.add(dir.multiply(0.05 / len));

                Vec3d hitPos = null;

                if (ignoreWalls) {
                    BlockHitResult hit = Box.raycast(List.of(unitBox), eye, sampleExt, pos);
                    if (hit != null && hit.getSide() == face) {
                        hitPos = hit.getPos();
                    }
                } else {
                    RaycastContext ctx = new RaycastContext(eye, sampleExt,
                        RaycastContext.ShapeType.COLLIDER,
                        RaycastContext.FluidHandling.NONE,
                        mc.player);
                    BlockHitResult hit = mc.world.raycast(ctx);
                    if (hit != null && hit.getType() == HitResult.Type.BLOCK
                        && hit.getBlockPos().equals(pos) && hit.getSide() == face) {
                        hitPos = hit.getPos();
                    }
                }

                if (hitPos != null) {
                    double hitDist = eye.distanceTo(hitPos);
                    if (hitDist < bestDist) {
                        bestDist = hitDist;
                        bestHit = hitPos;
                    }
                }
            }
        }
        return bestHit;
    }

    // ==================== 放置瞄准点 ====================
    public static BlockHitResult forPlacement(BlockPos targetPos, double maxDist, boolean ignoreWalls) {
        if (targetPos == null || mc.player == null || mc.world == null) return null;

        Vec3d eye = mc.player.getEyePos();
        BlockHitResult bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (Direction dir : Direction.values()) {
            BlockPos supportPos = targetPos.offset(dir);
            if (mc.world.getBlockState(supportPos).isReplaceable()) continue;

            Direction supportFace = dir.getOpposite();
            BlockHitResult hit = findHitOnSupport(supportPos, supportFace, maxDist, ignoreWalls);
            if (hit != null) {
                double dist = eye.distanceTo(hit.getPos());
                if (dist < bestDist) {
                    bestDist = dist;
                    bestHit = hit;
                }
            }
        }
        return bestHit;
    }

    private static BlockHitResult findHitOnSupport(BlockPos supportPos, Direction face,
                                                   double maxDist, boolean ignoreWalls) {
        if (supportPos == null || face == null || mc.player == null || mc.world == null) return null;

        Vec3d eye = mc.player.getEyePos();
        Box supportBox = new Box(supportPos);
        if (supportBox.contains(eye)) return null;

        int points = 16;
        double step = 1.0 / (points + 1);
        BlockHitResult bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (int i = 1; i <= points; i++) {
            for (int j = 1; j <= points; j++) {
                Vec3d sample = getFaceSample(supportPos, face, i * step, j * step);
                double dist = eye.distanceTo(sample);
                if (dist > maxDist) continue;

                Vec3d dir = sample.subtract(eye);
                double len = dir.length();
                if (len < 1e-6) continue;
                Vec3d sampleExt = sample.add(dir.multiply(0.05 / len));

                BlockHitResult hit = null;

                if (ignoreWalls) {
                    BlockHitResult raw = Box.raycast(List.of(new Box(0, 0, 0, 1, 1, 1)), eye, sampleExt, supportPos);
                    if (raw != null && raw.getSide() == face) hit = raw;
                } else {
                    RaycastContext ctx = new RaycastContext(eye, sampleExt,
                        RaycastContext.ShapeType.COLLIDER,
                        RaycastContext.FluidHandling.NONE,
                        mc.player);
                    BlockHitResult raw = mc.world.raycast(ctx);
                    if (raw != null && raw.getType() == HitResult.Type.BLOCK
                        && raw.getBlockPos().equals(supportPos)
                        && raw.getSide() == face) hit = raw;
                }

                if (hit != null) {
                    double hitDist = eye.distanceTo(hit.getPos());
                    if (hitDist < bestDist) {
                        bestDist = hitDist;
                        bestHit = hit;
                    }
                }
            }
        }
        return bestHit;
    }

    // ==================== 采样 / 可达性 ====================
    public static Vec3d getFaceSample(BlockPos pos, Direction face, double u, double v) {
        return switch (face) {
            case UP    -> new Vec3d(pos.getX() + u, pos.getY() + 1, pos.getZ() + v);
            case DOWN  -> new Vec3d(pos.getX() + u, pos.getY(),     pos.getZ() + v);
            case NORTH -> new Vec3d(pos.getX() + u, pos.getY() + v, pos.getZ());
            case SOUTH -> new Vec3d(pos.getX() + u, pos.getY() + v, pos.getZ() + 1);
            case WEST  -> new Vec3d(pos.getX(),     pos.getY() + v, pos.getZ() + u);
            case EAST  -> new Vec3d(pos.getX() + 1, pos.getY() + v, pos.getZ() + u);
        };
    }

    private static Vec3d getBoxFaceSample(Box box, Direction face, double u, double v) {
        double dx = box.maxX - box.minX;
        double dy = box.maxY - box.minY;
        double dz = box.maxZ - box.minZ;
        return switch (face) {
            case UP    -> new Vec3d(box.minX + u * dx, box.maxY,            box.minZ + v * dz);
            case DOWN  -> new Vec3d(box.minX + u * dx, box.minY,            box.minZ + v * dz);
            case NORTH -> new Vec3d(box.minX + u * dx, box.minY + v * dy,   box.minZ);
            case SOUTH -> new Vec3d(box.minX + u * dx, box.minY + v * dy,   box.maxZ);
            case WEST  -> new Vec3d(box.minX,          box.minY + v * dy,   box.minZ + u * dz);
            case EAST  -> new Vec3d(box.maxX,          box.minY + v * dy,   box.minZ + u * dz);
        };
    }

    public static boolean isSampleReachable(Vec3d eye, Vec3d sample, Box targetBox) {
        if (mc.world == null || mc.player == null) return false;

        Vec3d dir = sample.subtract(eye);
        double len = dir.length();
        if (len < 1e-6) return true;
        Vec3d sampleExt = sample.add(dir.multiply(0.05 / len));

        RaycastContext ctx = new RaycastContext(eye, sampleExt,
            RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,
            mc.player);
        BlockHitResult hit = mc.world.raycast(ctx);

        if (hit == null || hit.getType() == HitResult.Type.MISS) return true;

        double hitDistSq = hit.getPos().squaredDistanceTo(eye);
        double sampleDistSq = sample.squaredDistanceTo(eye);
        if (hitDistSq >= sampleDistSq) return true;
        if (targetBox.contains(hit.getPos())) return true;
        return false;
    }
}
