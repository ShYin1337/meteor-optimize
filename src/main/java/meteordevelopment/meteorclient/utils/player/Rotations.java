/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class Rotations {
    private static final Pool<Rotation> rotationPool = new Pool<>(Rotation::new);
    private static final List<Rotation> rotations = new ArrayList<>();

    public static boolean rotating = false;
    public static boolean clientSideRotating = false;
    public static float serverYaw;
    public static float serverPitch;
    public static int rotationTimer;

    // 动画状态
    private static boolean animating = false;
    private static long animStartTime;
    private static long animDuration;
    private static float animStartYaw, animStartPitch;
    private static float animTargetYaw, animTargetPitch;
    private static boolean animClientSide;
    private static Runnable animCallback;

    // 持续跟踪状态
    private static Entity trackingEntity;
    private static float trackingSmoothFactor;
    private static Vec3d trackingPos;
    private static float trackingSmoothFactorPos;
    private static float trackingCurrentYaw, trackingCurrentPitch;

    private Rotations() {}

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(Rotations.class);
    }

    // ==================== 一次性旋转接口 ====================
    public static void rotate(double yaw, double pitch, int priority, Runnable callback) {
        rotate(yaw, pitch, priority, false, 200, 0, callback);
    }

    public static void rotate(double yaw, double pitch, Runnable callback) {
        rotate(yaw, pitch, 0, false, 200, 0, callback);
    }

    public static void rotate(double yaw, double pitch, int priority) {
        rotate(yaw, pitch, priority, false, 200, 0, null);
    }

    public static void rotate(double yaw, double pitch) {
        rotate(yaw, pitch, 0, false, 200, 0, null);
    }

    public static void rotate(double yaw, double pitch, int priority, boolean clientSide, long durationMs, Runnable callback) {
        rotate(yaw, pitch, priority, clientSide, durationMs, 0, callback);
    }

    public static void rotate(double yaw, double pitch, int priority, boolean clientSide, long durationMs,
                              double yawOvershoot, Runnable callback) {
        if (mc.player == null) return;
        Rotation rotation = rotationPool.get();
        rotation.set(yaw, pitch, priority, clientSide, durationMs, yawOvershoot, callback);

        int i = 0;
        for (; i < rotations.size(); i++) {
            if (priority > rotations.get(i).priority) break;
        }
        rotations.add(i, rotation);

        if (!animating) startNextAnimation();
    }

    // ==================== 持续跟踪：实体（瞄准碰撞箱最近表面点） ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null || mc.player == null) return;
        Vec3d eye = mc.player.getEyePos();
        Box box = entity.getBoundingBox();
        Vec3d targetPoint;

        // 如果眼睛在碰撞箱内部，找到最近的表面点
        if (box.contains(eye)) {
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
            targetPoint = best != null ? best : entity.getEntityPos();
        } else {
            // 正常情况：clamp 得到最近点
            double x = MathHelper.clamp(eye.x, box.minX, box.maxX);
            double y = MathHelper.clamp(eye.y, box.minY, box.maxY);
            double z = MathHelper.clamp(eye.z, box.minZ, box.maxZ);
            targetPoint = new Vec3d(x, y, z);
        }

        lookAt(targetPoint, smoothFactor);
    }

    public static boolean lookAtRaytrace(BlockPos pos, Direction face, float smoothFactor, double maxDist) {
        if (pos == null || face == null || mc.player == null) return false;

        Vec3d eye = mc.player.getEyePos();
        int points = 16; // 16x16 采样
        double step = 1.0 / (points + 1);

        Vec3d bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (int i = 1; i <= points; i++) {
            for (int j = 1; j <= points; j++) {
                Vec3d sample = switch (face) {
                    case UP -> new Vec3d(pos.getX() + i * step, pos.getY() + 1, pos.getZ() + j * step);
                    case DOWN -> new Vec3d(pos.getX() + i * step, pos.getY(), pos.getZ() + j * step);
                    case NORTH -> new Vec3d(pos.getX() + i * step, pos.getY() + j * step, pos.getZ());
                    case SOUTH -> new Vec3d(pos.getX() + i * step, pos.getY() + j * step, pos.getZ() + 1);
                    case WEST -> new Vec3d(pos.getX(), pos.getY() + j * step, pos.getZ() + i * step);
                    case EAST -> new Vec3d(pos.getX() + 1, pos.getY() + j * step, pos.getZ() + i * step);
                };

                double dist = eye.distanceTo(sample);
                if (dist > maxDist) continue;

                RaycastContext ctx = new RaycastContext(eye, sample,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player);
                var hit = mc.world.raycast(ctx);
                if (hit != null && hit.getType() == HitResult.Type.BLOCK &&
                    hit.getBlockPos().equals(pos) && hit.getSide() == face) {

                    double hitDist = eye.distanceTo(hit.getPos());
                    if (hitDist < bestDist) {
                        bestDist = hitDist;
                        bestHit = hit.getPos();
                    }
                }
            }
        }

        if (bestHit != null) {
            lookAt(bestHit, smoothFactor);
            return true;
        }
        return false;
    }

    // ==================== 持续跟踪：指定坐标 ====================
    public static void lookAt(Vec3d pos, float smoothFactor) {
        if (pos == null || mc.player == null) {
            stopLooking();
            return;
        }
        trackingEntity = null;
        trackingPos = pos;
        trackingSmoothFactorPos = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);
        trackingCurrentYaw = mc.player.getYaw();
        trackingCurrentPitch = mc.player.getPitch();
    }

    // ==================== 持续跟踪：方块 ====================
    public static void lookAt(BlockPos pos, float smoothFactor) {
        if (pos == null) return;
        lookAt(pos.toCenterPos(), smoothFactor);
    }

    public static void lookAt(BlockPos pos, Direction face, float smoothFactor) {
        if (pos == null || face == null) return;
        lookAt(getFaceCenter(pos, face), smoothFactor);
    }

    public static void stopLooking() {
        trackingEntity = null;
        trackingPos = null;
        // 不主动重置视角
    }

    // ==================== 工具方法 ====================
    public static Vec3d getFaceCenter(BlockPos pos, Direction face) {
        double x = pos.getX() + 0.5;
        double y = pos.getY() + 0.5;
        double z = pos.getZ() + 0.5;
        return switch (face) {
            case UP -> new Vec3d(x, pos.getY() + 1, z);
            case DOWN -> new Vec3d(x, pos.getY(), z);
            case NORTH -> new Vec3d(x, y, pos.getZ());
            case SOUTH -> new Vec3d(x, y, pos.getZ() + 1);
            case WEST -> new Vec3d(pos.getX(), y, z);
            case EAST -> new Vec3d(pos.getX() + 1, y, z);
        };
    }

    // ==================== 内部更新 ====================
    @EventHandler
    private static void onRender3D(Render3DEvent event) {
        if (mc.player == null) return;
        if (animating) {
            processAnimation();
        } else if (trackingEntity != null || trackingPos != null) {
            processTracking();
            rotating = true;
            rotationTimer = 0;
        } else {
            rotating = false;
            clientSideRotating = false;
        }
    }

    private static void processAnimation() {
        long now = System.currentTimeMillis();
        float t = Math.min(1f, (float)(now - animStartTime) / animDuration);
        float eased = easeInOutCubic(t);

        float currentYaw = lerpAngle(animStartYaw, animTargetYaw, eased);
        float currentPitch = animStartPitch + (animTargetPitch - animStartPitch) * eased;

        mc.player.setYaw(currentYaw);
        mc.player.setPitch(currentPitch);

        if (animClientSide) {
            rotating = false;
            clientSideRotating = true;
        } else {
            serverYaw = currentYaw;
            serverPitch = currentPitch;
            rotating = true;
            clientSideRotating = false;
            rotationTimer = 0;
        }

        if (t >= 1f) {
            mc.player.setYaw(animTargetYaw);
            mc.player.setPitch(animTargetPitch);

            if (!animClientSide) {
                serverYaw = animTargetYaw;
                serverPitch = animTargetPitch;
            } else {
                rotating = false;
                clientSideRotating = false;
            }

            animating = false;
            if (animCallback != null) animCallback.run();
            startNextAnimation();
        }
    }

    private static void processTracking() {
        float targetYaw, targetPitch;

        if (trackingEntity != null) {
            targetYaw = (float) getYaw(trackingEntity);
            targetPitch = (float) getPitch(trackingEntity, Target.Body);
            trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * trackingSmoothFactor;
            trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * trackingSmoothFactor;
        } else if (trackingPos != null) {
            targetYaw = (float) getYaw(trackingPos);
            targetPitch = (float) getPitch(trackingPos);
            trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * trackingSmoothFactorPos;
            trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * trackingSmoothFactorPos;
        } else {
            return;
        }

        applyRotation(trackingCurrentYaw, trackingCurrentPitch);
    }

    private static void applyRotation(float yaw, float pitch) {
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
    }

    private static void startNextAnimation() {
        if (rotations.isEmpty()) return;

        Rotation next = rotations.removeFirst();
        animStartYaw = mc.player.getYaw();
        animStartPitch = mc.player.getPitch();

        float rawTargetYaw = (float) next.yaw;
        float rawTargetPitch = (float) next.pitch;
        if (next.yawOvershoot != 0) {
            float diff = MathHelper.wrapDegrees(rawTargetYaw - animStartYaw);
            rawTargetYaw = animStartYaw + diff + (float) Math.copySign(next.yawOvershoot, diff);
        }

        animTargetYaw = rawTargetYaw;
        animTargetPitch = rawTargetPitch;
        animDuration = next.duration;
        animClientSide = next.clientSide;
        animCallback = next.callback;
        animStartTime = System.currentTimeMillis();
        animating = true;
        rotationPool.free(next);
    }

    @EventHandler
    private static void onTick(TickEvent.Pre event) {
        rotationTimer++;
    }

    // ==================== 数学工具 ====================
    private static float easeInOutCubic(float t) {
        return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3f) / 2f;
    }

    private static float lerpAngle(float from, float to, float t) {
        float diff = MathHelper.wrapDegrees(to - from);
        return from + diff * t;
    }

    // ==================== 角度计算 ====================
    public static double getYaw(Entity entity) {
        if (mc.player == null) return 0;
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(entity.getZ() - mc.player.getZ(), entity.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getYaw(Vec3d pos) {
        if (mc.player == null) return 0;
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() - mc.player.getZ(), pos.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(Vec3d pos) {
        if (mc.player == null) return 0;
        double diffX = pos.getX() - mc.player.getX();
        double diffY = pos.getY() - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = pos.getZ() - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    public static double getPitch(Entity entity, Target target) {
        if (mc.player == null) return 0;
        double y;
        if (target == Target.Head) y = entity.getEyeY();
        else if (target == Target.Body) y = entity.getY() + entity.getHeight() / 2;
        else y = entity.getY();

        double diffX = entity.getX() - mc.player.getX();
        double diffY = y - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = entity.getZ() - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    public static double getPitch(Entity entity) {
        return getPitch(entity, Target.Body);
    }

    public static double getYaw(BlockPos pos) {
        if (mc.player == null) return 0;
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() + 0.5 - mc.player.getZ(), pos.getX() + 0.5 - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(BlockPos pos) {
        if (mc.player == null) return 0;
        double diffX = pos.getX() + 0.5 - mc.player.getX();
        double diffY = pos.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = pos.getZ() + 0.5 - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    // ==================== 内部类 ====================
    private static class Rotation {
        public double yaw, pitch;
        public int priority;
        public boolean clientSide;
        public long duration;
        public double yawOvershoot;
        public Runnable callback;

        public void set(double yaw, double pitch, int priority, boolean clientSide, long duration,
                        double yawOvershoot, Runnable callback) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.priority = priority;
            this.clientSide = clientSide;
            this.duration = duration;
            this.yawOvershoot = yawOvershoot;
            this.callback = callback;
        }
    }
}
