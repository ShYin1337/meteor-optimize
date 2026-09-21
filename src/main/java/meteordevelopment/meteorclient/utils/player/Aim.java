/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 高级转头工具：
 * - {@link #rotate} 支持 durationMs 动画 + yawOvershoot 过冲，逐帧平滑过渡
 * - {@link #lookAt} 支持持续跟踪实体/坐标/方块
 * 与 {@link Rotations} 的"发包时静默设置"机制完全独立，互不干扰。
 *
 * <p>注意：本类所有 public static 方法均通过 Orbit 事件总线被反射调用，
 * IDE 的"未使用"警告为误报。所有 {@code mc.player} / {@code mc.world}
 * 访问均在调用前由 {@link #onRender3D} 保证非空，编译器的 NPE 警告同样为误报。</p>
 */
@SuppressWarnings({"unused", "DataFlowIssue"})
public class Aim {
    private static final Pool<Rotation> rotationPool = new Pool<>(Rotation::new);
    private static final List<Rotation> rotations = new ArrayList<>();

    public static boolean rotating = false;
    public static boolean clientSideRotating = false;
    public static float serverYaw;
    public static float serverPitch;
    public static int rotationTimer;

    // ==================== 动画状态 ====================
    private static boolean animating = false;
    private static long animStartTime;
    private static long animDuration;
    private static float animStartYaw, animStartPitch;
    private static float animTargetYaw, animTargetPitch;
    private static boolean animClientSide;
    private static Runnable animCallback;

    // ==================== 持续跟踪状态 ====================
    private static Entity trackingEntity;
    private static float trackingSmoothFactor;
    private static Vec3d trackingPos;
    private static float trackingSmoothFactorPos;
    private static float trackingCurrentYaw, trackingCurrentPitch;

    private Aim() {}

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(Aim.class);
    }

    // ==================== 一次性旋转（带动画） ====================
    public static void rotate(double yaw, double pitch, int priority, boolean clientSide,
                              long durationMs, Runnable callback) {
        rotate(yaw, pitch, priority, clientSide, durationMs, 0, callback);
    }

    public static void rotate(double yaw, double pitch, int priority, boolean clientSide,
                              long durationMs, double yawOvershoot, Runnable callback) {
        if (mc.player == null) return;
        Rotation rotation = rotationPool.get();
        rotation.set(yaw, pitch, priority, clientSide, Math.max(1, durationMs), yawOvershoot, callback);

        int insertAt = 0;
        for (; insertAt < rotations.size(); insertAt++) {
            if (priority > rotations.get(insertAt).priority) break;
        }
        rotations.add(insertAt, rotation);

        if (!animating) startNextAnimation();
    }

    // ==================== 持续跟踪：实体 ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null || mc.player == null) return;

        boolean hadTarget = (trackingEntity != null || trackingPos != null);

        trackingEntity = entity;
        trackingPos = null;
        trackingSmoothFactor = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);

        if (!hadTarget) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
        }
    }

    public static void lookAt(Vec3d pos, float smoothFactor) {
        if (pos == null || mc.player == null) {
            stopLooking();
            return;
        }

        boolean hadTarget = (trackingEntity != null || trackingPos != null);

        trackingEntity = null;
        trackingPos = pos;
        trackingSmoothFactorPos = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);

        if (!hadTarget) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
        }
    }

    public static void lookAt(BlockPos pos, float smoothFactor) {
        if (pos == null) return;
        lookAt(pos.toCenterPos(), smoothFactor);
    }

    public static void lookAt(BlockPos pos, Direction face, float smoothFactor) {
        if (pos == null || face == null) return;
        lookAt(getFaceCenter(pos, face), smoothFactor);
    }

    public static boolean lookAtRaytrace(BlockPos pos, Direction face, float smoothFactor, double maxDist) {
        if (pos == null || face == null || mc.player == null || mc.world == null) return false;

        Vec3d eye = mc.player.getEyePos();
        int points = 16;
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

    public static void stopLooking() {
        trackingEntity = null;
        trackingPos = null;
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

    private static Vec3d getEntityAimPoint(Entity entity) {
        Vec3d eye = mc.player.getEyePos();
        Box box = entity.getBoundingBox();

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
            return best != null ? best : entity.getEntityPos();
        } else {
            double x = MathHelper.clamp(eye.x, box.minX, box.maxX);
            double y = MathHelper.clamp(eye.y, box.minY, box.maxY);
            double z = MathHelper.clamp(eye.z, box.minZ, box.maxZ);
            return new Vec3d(x, y, z);
        }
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
        if (mc.player == null) return;

        long now = System.currentTimeMillis();
        float t = Math.min(1f, (float) (now - animStartTime) / animDuration);
        float eased = easeInOutCubic(t);

        float currentYaw = interpolateAngle(animStartYaw, animTargetYaw, eased);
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
        if (mc.player == null) return;

        float targetYaw, targetPitch;
        float smooth;

        if (trackingEntity != null) {
            if (trackingEntity.isRemoved()) {
                stopLooking();
                return;
            }
            Vec3d aimPoint = getEntityAimPoint(trackingEntity);
            targetYaw = (float) Rotations.getYaw(aimPoint);
            targetPitch = (float) Rotations.getPitch(aimPoint);
            smooth = trackingSmoothFactor;
        } else if (trackingPos != null) {
            targetYaw = (float) Rotations.getYaw(trackingPos);
            targetPitch = (float) Rotations.getPitch(trackingPos);
            smooth = trackingSmoothFactorPos;
        } else {
            return;
        }

        trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * smooth;
        trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * smooth;

        applyRotation(trackingCurrentYaw, trackingCurrentPitch);
    }

    private static void applyRotation(float yaw, float pitch) {
        if (mc.player == null) return;
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
    }

    private static void startNextAnimation() {
        if (mc.player == null) return;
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

    private static float interpolateAngle(float from, float to, float t) {
        float diff = MathHelper.wrapDegrees(to - from);
        return from + diff * t;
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
