/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.config.Config;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 转头的门面类：旋转队列 / 一次性动画 / 持续跟踪状态 / 静默转头。
 *
 * 重型计算已拆分：
 *  - 瞄准点查找 / 遮挡可达性  → {@link AimPointFinder}
 *  - 拟人化噪声              → {@link AimNoise}
 */
@SuppressWarnings({"unused", "DataFlowIssue"})
public class Aim {
    private static final Pool<Rotation> rotationPool = new Pool<>(Rotation::new);
    private static final List<Rotation> rotations = new ArrayList<>();

    // ==================== 遮挡控制 ====================
    /** true：随时转向（忽略遮挡）；false：目标完全被遮挡时不转向 */
    public static boolean ignoreWalls = true;

    // ==================== 拟人化（仅对实体跟踪生效） ====================
    public static boolean imitateEnabled = false;
    public static float imitateSpeedJitter = 0.3f;
    public static float imitatePitchLazy = 0.3f;
    public static float imitateYawOvershoot = 3.0f;

    private static final float IMITATE_YAW_AIM_THRESHOLD = 2.0f;
    private static boolean imitateOvershootDone = false;

    // 旋转状态标志
    public static boolean rotating = false;
    public static boolean clientSideRotating = false;
    public static float serverYaw;
    public static float serverPitch;
    public static int rotationTimer;

    private static boolean subscribed = false;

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

    // ==================== 静默转头状态 ====================
    private static boolean silentActive = false;
    private static float silentYaw, silentPitch;
    private static float cameraYaw, cameraPitch;
    private static float lastAppliedYaw, lastAppliedPitch;
    private static boolean returning = false;

    // 是否强制静默（忽略 Config.silentAim），由 lookAtSilent / lookAtBlock(forceSilent) 设置
    private static boolean forceSilent = false;

    private Aim() {}

    @PreInit
    public static void init() {
        ensureSubscribed();
    }

    public static void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        MeteorClient.EVENT_BUS.subscribe(Aim.class);
    }

    // ==================== 静默转头 API ====================
    private static boolean isSilentEnabled() {
        Config config = Config.get();
        return config != null && config.silentAim.get();
    }

    private static float getDefaultTurnSpeed() {
        Config config = Config.get();
        if (config == null) return 0.3f;
        float speed = config.turnSpeed.get().floatValue();
        return MathHelper.clamp(speed, 0.01f, 1.0f);
    }

    private static void beginSilent() {
        if (mc.player == null) return;
        if (silentActive && !returning) return;

        float currentDisplayYaw = returning ? cameraYaw : mc.player.getYaw();
        float currentDisplayPitch = returning ? cameraPitch : mc.player.getPitch();

        returning = false;
        silentYaw = mc.player.getYaw();
        silentPitch = mc.player.getPitch();
        cameraYaw = currentDisplayYaw;
        cameraPitch = currentDisplayPitch;
        lastAppliedYaw = silentYaw;
        lastAppliedPitch = silentPitch;
        silentActive = true;
    }

    public static void endSilent() {
        if (!silentActive) return;
        if (mc.player == null) {
            silentActive = false;
            returning = false;
            return;
        }

        float yawDiff = Math.abs(MathHelper.wrapDegrees(mc.player.getYaw() - cameraYaw));
        float pitchDiff = Math.abs(mc.player.getPitch() - cameraPitch);

        if (yawDiff < 0.5f && pitchDiff < 0.5f) {
            cameraYaw = mc.player.getYaw();
            cameraPitch = mc.player.getPitch();
            silentActive = false;
            returning = false;
            return;
        }
        returning = true;
    }

    public static boolean isSilentActive() { return silentActive; }
    public static boolean isReturning() { return returning; }
    public static boolean isCameraOverrideActive() { return silentActive || returning; }
    public static float getSilentYaw() { return silentYaw; }
    public static float getSilentPitch() { return silentPitch; }
    public static float getCameraYaw() { return cameraYaw; }
    public static float getCameraPitch() { return cameraPitch; }

    // ==================== 一次性旋转 ====================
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

    // ==================== 遮挡前置检查 ====================
    /**
     * 检查实体是否有可用的瞄准点（使用当前 {@link #ignoreWalls} 设置）。
     * 调用方（如 KillAura）应在 {@link #lookAt(Entity, float)} 之前调用本方法：
     * 若返回 false，直接 {@link #stopLooking()} 而不要进入 tracking，
     * 否则会激活 silent 模式并导致后续视角被锁定。
     */
    public static boolean canAimAt(Entity entity) {
        if (entity == null || mc.player == null) return false;
        return AimPointFinder.forEntity(entity, ignoreWalls) != null;
    }

    // ==================== 持续跟踪 ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null || mc.player == null) return;

        forceSilent = false;

        boolean hadTarget = (trackingEntity != null || trackingPos != null);
        boolean sameEntity = (trackingEntity == entity);

        trackingEntity = entity;
        trackingPos = null;
        trackingSmoothFactor = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);

        if (!hadTarget) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
            if (isSilentEnabled()) beginSilent();
        }
        if (!sameEntity) imitateOvershootDone = false;
    }

    public static void lookAt(Vec3d pos, float smoothFactor) {
        lookAt(pos, smoothFactor, false);
    }

    /** 强制静默转头（忽略 Config.silentAim）。 */
    public static void lookAtSilent(Vec3d pos, float smoothFactor) {
        lookAt(pos, smoothFactor, true);
    }

    private static void lookAt(Vec3d pos, float smoothFactor, boolean forceSilent) {
        if (pos == null || mc.player == null) {
            stopLooking();
            return;
        }

        Aim.forceSilent = forceSilent;

        boolean hadTarget = (trackingEntity != null || trackingPos != null);
        trackingEntity = null;
        trackingPos = pos;
        trackingSmoothFactorPos = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);

        if (!hadTarget) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
            if (forceSilent || isSilentEnabled()) beginSilent();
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

    /**
     * 看向距离自己最近的方块表面点（静默转头由 Config.silentAim 控制）。
     * 找不到可达点时返回 null。
     */
    public static Vec3d lookAtBlock(BlockPos pos, float smoothFactor) {
        return lookAtBlock(pos, smoothFactor, false);
    }

    /**
     * 看向距离自己最近的方块表面点，forceSilent 为 true 时强制静默转头。
     * 找不到可达点时返回 null。
     */
    public static Vec3d lookAtBlock(BlockPos pos, float smoothFactor, boolean forceSilent) {
        if (pos == null || mc.player == null) return null;

        Vec3d point = AimPointFinder.forBlock(pos, ignoreWalls);
        if (point == null) return null;

        lookAt(point, smoothFactor, forceSilent);
        return point;
    }

    /**
     * 当前服务器朝向是否已对准目标点（toleranceDeg 度内）。
     */
    public static boolean isAimedAt(Vec3d target, float toleranceDeg) {
        if (target == null || mc.player == null) return false;

        float targetYaw = (float) Rotations.getYaw(target);
        float targetPitch = (float) Rotations.getPitch(target);

        return Math.abs(MathHelper.wrapDegrees(serverYaw - targetYaw)) <= toleranceDeg
            && Math.abs(serverPitch - targetPitch) <= toleranceDeg;
    }

    public static void stopLooking() {
        trackingEntity = null;
        trackingPos = null;
        imitateOvershootDone = false;
        forceSilent = false;
        endSilent();
    }

    // ==================== 射线瞄准（兼容入口，委托 AimPointFinder） ====================
    public static boolean lookAtRaytrace(BlockPos pos, Direction face, float smoothFactor, double maxDist) {
        return lookAtRaytrace(pos, face, smoothFactor, maxDist, false);
    }

    public static boolean lookAtRaytrace(BlockPos pos, Direction face, float smoothFactor,
                                         double maxDist, boolean ignoreWalls) {
        Vec3d hit = findAimPoint(pos, face, maxDist, ignoreWalls);
        if (hit != null) {
            lookAt(hit, smoothFactor);
            return true;
        }
        return false;
    }

    public static Vec3d findAimPoint(BlockPos pos, Direction face, double maxDist, boolean ignoreWalls) {
        return AimPointFinder.forBlockFace(pos, face, maxDist, ignoreWalls);
    }

    public static Vec3d findAimPointForPlacement(BlockPos targetPos, double maxDist, boolean ignoreWalls) {
        BlockHitResult hit = findPlacementHit(targetPos, maxDist, ignoreWalls);
        return hit != null ? hit.getPos() : null;
    }

    public static BlockHitResult findPlacementHit(BlockPos targetPos, double maxDist, boolean ignoreWalls) {
        return AimPointFinder.forPlacement(targetPos, maxDist, ignoreWalls);
    }

    // ==================== 转头过程提前判定 ====================
    public static boolean isLookingAtSupport(BlockPos supportPos, Direction face,
                                             double maxDist, boolean ignoreWalls) {
        if (supportPos == null || face == null || mc.player == null || mc.world == null) return false;

        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = viewDirection(serverPitch, serverYaw);
        if (dir.lengthSquared() < 1e-6) return false;

        double targetDist = eye.distanceTo(supportPos.toCenterPos());
        double endDist = Math.min(maxDist + 1.0, targetDist + 1.0);
        Vec3d end = eye.add(dir.multiply(endDist));

        if (ignoreWalls) {
            BlockHitResult hit = net.minecraft.util.math.Box.raycast(
                List.of(new net.minecraft.util.math.Box(0, 0, 0, 1, 1, 1)),
                eye, end, supportPos
            );
            return hit != null && hit.getSide() == face;
        } else {
            net.minecraft.world.RaycastContext ctx = new net.minecraft.world.RaycastContext(eye, end,
                net.minecraft.world.RaycastContext.ShapeType.COLLIDER,
                net.minecraft.world.RaycastContext.FluidHandling.NONE,
                mc.player);
            BlockHitResult hit = mc.world.raycast(ctx);
            return hit != null && hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK
                && hit.getBlockPos().equals(supportPos)
                && hit.getSide() == face;
        }
    }

    private static Vec3d viewDirection(float pitch, float yaw) {
        float yRad = (float) Math.toRadians(yaw);
        float pRad = (float) Math.toRadians(pitch);
        double cosP = Math.cos(pRad);
        return new Vec3d(-Math.sin(yRad) * cosP, -Math.sin(pRad), Math.cos(yRad) * cosP);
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
            if (processTracking()) {
                rotating = true;
                rotationTimer = 0;
            } else {
                rotating = false;
                clientSideRotating = false;
            }
        } else {
            rotating = false;
            clientSideRotating = false;
        }

        if (returning) processReturn();
    }

    private static void processReturn() {
        if (mc.player == null) {
            returning = false;
            silentActive = false;
            return;
        }

        float speed = getDefaultTurnSpeed();

        float mouseDeltaYaw = MathHelper.wrapDegrees(mc.player.getYaw() - lastAppliedYaw);
        float mouseDeltaPitch = mc.player.getPitch() - lastAppliedPitch;
        cameraYaw += mouseDeltaYaw;
        cameraPitch = MathHelper.clamp(cameraPitch + mouseDeltaPitch, -90f, 90f);

        float yawDiff = MathHelper.wrapDegrees(cameraYaw - mc.player.getYaw());
        float pitchDiff = cameraPitch - mc.player.getPitch();

        if (Math.abs(yawDiff) < 0.5f && Math.abs(pitchDiff) < 0.5f) {
            float finalYaw = mc.player.getYaw() + yawDiff;
            float finalPitch = mc.player.getPitch() + pitchDiff;
            mc.player.setYaw(finalYaw);
            mc.player.setPitch(finalPitch);
            serverYaw = finalYaw;
            serverPitch = finalPitch;
            lastAppliedYaw = finalYaw;
            lastAppliedPitch = finalPitch;
            rotating = false;
            returning = false;
            silentActive = false;
            return;
        }

        float newYaw = mc.player.getYaw() + yawDiff * speed;
        float newPitch = MathHelper.clamp(mc.player.getPitch() + pitchDiff * speed, -90f, 90f);

        mc.player.setYaw(newYaw);
        mc.player.setPitch(newPitch);
        serverYaw = newYaw;
        serverPitch = newPitch;
        rotating = true;
        rotationTimer = 0;
        lastAppliedYaw = newYaw;
        lastAppliedPitch = newPitch;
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

    /** 返回 true 表示本帧确实应用了旋转。 */
    private static boolean processTracking() {
        if (mc.player == null) return false;

        float targetYaw, targetPitch;
        float smooth;

        if (trackingEntity != null) {
            if (trackingEntity.isRemoved()) {
                stopLooking();
                return false;
            }
            Vec3d aimPoint = AimPointFinder.forEntity(trackingEntity, ignoreWalls);
            if (aimPoint == null) {
                // 完全遮挡：直接退出跟踪，不锁死视角。
                // stopLooking() 会走 endSilent()，进入 returning，视角会平滑回到
                // 玩家真实视角（cameraYaw），而不是被锁死在旧值。
                stopLooking();
                return false;
            }
            targetYaw = (float) Rotations.getYaw(aimPoint);
            targetPitch = (float) Rotations.getPitch(aimPoint);
            smooth = trackingSmoothFactor;

            if (imitateEnabled) {
                float noise = AimNoise.forAge(mc.player.age);
                float jitter = 1f + noise * imitateSpeedJitter;
                float yawSmooth = MathHelper.clamp(smooth * jitter, 0.01f, 1.0f);

                float yawDiff = MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw);
                float absYawDiff = Math.abs(yawDiff);
                float yawStep = yawDiff * yawSmooth;

                if (absYawDiff < 1.5f) {
                    imitateOvershootDone = false;
                } else if (!imitateOvershootDone && absYawDiff < 8f && imitateYawOvershoot > 0) {
                    yawStep += Math.signum(yawDiff) * imitateYawOvershoot;
                    imitateOvershootDone = true;
                }
                trackingCurrentYaw += yawStep;

                if (absYawDiff < IMITATE_YAW_AIM_THRESHOLD) {
                    boolean pitchAimed = false;
                    net.minecraft.util.math.Box box = trackingEntity.getBoundingBox();
                    Vec3d eye = mc.player.getEyePos();
                    double dx = aimPoint.x - eye.x;
                    double dz = aimPoint.z - eye.z;
                    double horizontalDist = Math.sqrt(dx * dx + dz * dz);

                    if (horizontalDist > 1e-3) {
                        double yAtTarget = eye.y - horizontalDist * Math.tan(Math.toRadians(trackingCurrentPitch));
                        pitchAimed = yAtTarget >= box.minY && yAtTarget <= box.maxY;
                    } else {
                        pitchAimed = true;
                    }

                    if (!pitchAimed) {
                        float pitchSmooth = MathHelper.clamp(smooth * imitatePitchLazy, 0.01f, 1.0f);
                        trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * pitchSmooth;
                    }
                }
            } else {
                trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * smooth;
                trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * smooth;
            }
        } else if (trackingPos != null) {
            targetYaw = (float) Rotations.getYaw(trackingPos);
            targetPitch = (float) Rotations.getPitch(trackingPos);
            smooth = trackingSmoothFactorPos;
            trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * smooth;
            trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * smooth;
        } else {
            return false;
        }

        applyRotation(trackingCurrentYaw, trackingCurrentPitch);
        return true;
    }

    private static void applyRotation(float yaw, float pitch) {
        if (mc.player == null) return;
        if (silentActive && !isSilentEnabled() && !forceSilent) endSilent();

        if (silentActive && !returning) {
            float mouseDeltaYaw = MathHelper.wrapDegrees(mc.player.getYaw() - lastAppliedYaw);
            float mouseDeltaPitch = mc.player.getPitch() - lastAppliedPitch;
            cameraYaw += mouseDeltaYaw;
            cameraPitch = MathHelper.clamp(cameraPitch + mouseDeltaPitch, -90f, 90f);
        }

        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
        rotating = true;
        rotationTimer = 0;
        lastAppliedYaw = yaw;
        lastAppliedPitch = pitch;
    }

    private static void startNextAnimation() {
        if (mc.player == null || rotations.isEmpty()) return;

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
