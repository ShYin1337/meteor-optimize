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

@SuppressWarnings({"unused", "DataFlowIssue"})
/**
 * Aim 类 - 用于处理游戏中的瞄准和旋转功能
 * 包括静默瞄准、平滑跟踪、射线检测等多种瞄准机制
 */
public class Aim {
    // 旋转对象池，用于重用 Rotation 对象，减少内存分配
    private static final Pool<Rotation> rotationPool = new Pool<>(Rotation::new);
    // 存储待处理的旋转任务列表
    private static final List<Rotation> rotations = new ArrayList<>();



    // 旋转状态标志
    public static boolean rotating = false;          // 是否正在旋转
    public static boolean clientSideRotating = false; // 是否为客户端旋转
    public static float serverYaw;                   // 服务端偏航角
    public static float serverPitch;                 // 服务端俯仰角
    public static int rotationTimer;                 // 旋转计时器

    // ==================== 事件订阅标志 ====================
    private static boolean subscribed = false;       // 是否已订阅事件

    // ==================== 动画状态 ====================
    private static boolean animating = false;        // 是否正在执行动画
    private static long animStartTime;               // 动画开始时间
    private static long animDuration;                // 动画持续时间
    private static float animStartYaw, animStartPitch; // 动画起始角度
    private static float animTargetYaw, animTargetPitch; // 动画目标角度
    private static boolean animClientSide;           // 是否为客户端动画
    private static Runnable animCallback;            // 动画完成回调

    // ==================== 持续跟踪状态 ====================
    private static Entity trackingEntity;            // 正在跟踪的实体
    private static float trackingSmoothFactor;       // 跟踪平滑因子
    private static Vec3d trackingPos;                // 跟踪的目标位置
    private static float trackingSmoothFactorPos;    // 位置跟踪平滑因子
    private static float trackingCurrentYaw, trackingCurrentPitch; // 当前跟踪角度

    // ==================== 静默转头状态 ====================
    private static boolean silentActive = false;     // 静默瞄准是否激活
    private static float silentYaw, silentPitch;     // 静默瞄准的目标角度

    // freelook 相机视角（静默期间跟随鼠标）
    private static float cameraYaw, cameraPitch;     // 相机当前角度
    // 上次写入 mc.player 的 yaw/pitch，用于反推鼠标 delta
    private static float lastAppliedYaw, lastAppliedPitch;

    // 返回过渡：静默结束后 mc.player.yaw 逐帧收敛到 cameraYaw（视觉不变）
    // 收敛完成后 silentActive 才真正变 false
    private static boolean returning = false;

    /**
     * 私有构造函数，防止实例化
     */
    private Aim() {}

    /**
     * 初始化方法，确保已订阅必要的事件
     */
    @PreInit
    public static void init() {
        ensureSubscribed();
    }

    /**
     * 确保已订阅事件总线
     */
    public static void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        MeteorClient.EVENT_BUS.subscribe(Aim.class);
    }

    // ==================== 静默转头 API ====================

    /**
     * 检查静默瞄准是否启用
     * @return 如果启用静默瞄准返回 true，否则返回 false
     */
    private static boolean isSilentEnabled() {
        Config config = Config.get();
        return config != null && config.silentAim.get();
    }

    /** 读取全局默认转头速度（用于返回过渡） */
    private static float getDefaultTurnSpeed() {
        Config config = Config.get();
        if (config == null) return 0.3f;
        float speed = config.turnSpeed.get().floatValue();
        return MathHelper.clamp(speed, 0.01f, 1.0f);
    }

    /**
     * 开始静默转头。
     *  - 完全空闲（silentActive=false）：常规初始化，cameraYaw 从当前鼠标方向开始。
     *  - returning 期间（silentActive=true && returning=true）：新任务打断返回过渡，
     *    视觉 cameraYaw 保持不变（视觉连续），从当前实体视角继续新任务。
     */
    private static void beginSilent() {
        if (mc.player == null) return;

        // ★ returning 期间 silentActive 仍为 true，必须允许新任务接管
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

    /**
     * 结束静默转头。
     * - diff 小 → 直接对齐，silentActive = false
     * - diff 大 → 启动返回过渡（returning = true），silentActive 保持 true
     *             直到 processReturn 收敛完成才真正 silentActive = false
     */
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

        // 启动返回过渡，silentActive 保持 true 到收敛完成
        returning = true;
    }

    /** 是否正在静默转头（含 freelook 和 returning 两个阶段） */
    public static boolean isSilentActive() {
        return silentActive;
    }

    /** 是否处于返回过渡（静默转头收尾阶段） */
    public static boolean isReturning() {
        return returning;
    }

    /** CameraMixin 判断是否需要相机覆盖 */
    public static boolean isCameraOverrideActive() {
        return silentActive || returning;
    }

    public static float getSilentYaw() { return silentYaw; }
    public static float getSilentPitch() { return silentPitch; }

    /** CameraMixin 用：视觉视角（returning 时是当前插值中的 cameraYaw，视觉连续） */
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

    // ==================== 持续跟踪 ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null || mc.player == null) return;

        boolean hadTarget = (trackingEntity != null || trackingPos != null);

        trackingEntity = entity;
        trackingPos = null;
        trackingSmoothFactor = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);

        if (!hadTarget) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
            if (isSilentEnabled()) beginSilent();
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
            if (isSilentEnabled()) beginSilent();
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

    public static void stopLooking() {
        trackingEntity = null;
        trackingPos = null;
        endSilent();
    }

    // ==================== 射线瞄准 ====================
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
                    BlockHitResult hit = Box.raycast(
                        List.of(unitBox),
                        eye, sampleExt, pos
                    );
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

    private static Vec3d getFaceSample(BlockPos pos, Direction face, double u, double v) {
        return switch (face) {
            case UP    -> new Vec3d(pos.getX() + u, pos.getY() + 1, pos.getZ() + v);
            case DOWN  -> new Vec3d(pos.getX() + u, pos.getY(),     pos.getZ() + v);
            case NORTH -> new Vec3d(pos.getX() + u, pos.getY() + v, pos.getZ());
            case SOUTH -> new Vec3d(pos.getX() + u, pos.getY() + v, pos.getZ() + 1);
            case WEST  -> new Vec3d(pos.getX(),     pos.getY() + v, pos.getZ() + u);
            case EAST  -> new Vec3d(pos.getX() + 1, pos.getY() + v, pos.getZ() + u);
        };
    }

    // ==================== 放置瞄准 ====================
    public static Vec3d findAimPointForPlacement(BlockPos targetPos, double maxDist, boolean ignoreWalls) {
        BlockHitResult hit = findPlacementHit(targetPos, maxDist, ignoreWalls);
        return hit != null ? hit.getPos() : null;
    }

    public static BlockHitResult findPlacementHit(BlockPos targetPos, double maxDist, boolean ignoreWalls) {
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
                    BlockHitResult raw = Box.raycast(
                        List.of(new Box(0, 0, 0, 1, 1, 1)),
                        eye, sampleExt, supportPos
                    );
                    if (raw != null && raw.getSide() == face) {
                        hit = raw;
                    }
                } else {
                    RaycastContext ctx = new RaycastContext(eye, sampleExt,
                        RaycastContext.ShapeType.COLLIDER,
                        RaycastContext.FluidHandling.NONE,
                        mc.player);
                    BlockHitResult raw = mc.world.raycast(ctx);
                    if (raw != null && raw.getType() == HitResult.Type.BLOCK
                        && raw.getBlockPos().equals(supportPos)
                        && raw.getSide() == face) {
                        hit = raw;
                    }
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
            BlockHitResult hit = Box.raycast(
                List.of(new Box(0, 0, 0, 1, 1, 1)),
                eye, end, supportPos
            );
            return hit != null && hit.getSide() == face;
        } else {
            RaycastContext ctx = new RaycastContext(eye, end,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                mc.player);
            BlockHitResult hit = mc.world.raycast(ctx);
            return hit != null && hit.getType() == HitResult.Type.BLOCK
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

        // ★ 返回过渡：放在最后，确保不被上面的 else 分支的 rotating=false 干扰
        if (returning) {
            processReturn();
        }
    }

    /**
     * 返回过渡：让【实体视角】逐帧收敛到【视觉视角】。
     * 关键点：
     *   - 视觉 cameraYaw/cameraPitch 仍然跟随鼠标（玩家视角连续，无跳变）
     *   - 实体 mc.player.yaw/pitch 逐帧向 cameraYaw 收敛
     *   - 收敛完成后两者相等，silentActive = false
     *     → CameraMixin 不再覆盖相机，相机显示 mc.player.yaw（== cameraYaw），视觉零跳变
     * 修正点（对比旧版本）：
     *   旧版是「cameraYaw 向 mc.player.yaw 收敛」——方向反了，导致收敛完成后
     *   相机瞬间跳到 Aim 目标方向，玩家看到视角突变。
     */
    private static void processReturn() {
        if (mc.player == null) {
            returning = false;
            silentActive = false;
            return;
        }

        float speed = getDefaultTurnSpeed();

        // 1. cameraYaw 保持连续（不做 wrap），鼠标增量仍用 wrapDegrees 计算
        float mouseDeltaYaw = MathHelper.wrapDegrees(mc.player.getYaw() - lastAppliedYaw);
        float mouseDeltaPitch = mc.player.getPitch() - lastAppliedPitch;
        cameraYaw += mouseDeltaYaw;
        cameraPitch = MathHelper.clamp(cameraPitch + mouseDeltaPitch, -90f, 90f);

        // 2. 差值用 wrapDegrees（最短路径），这一步是对的
        float yawDiff = MathHelper.wrapDegrees(cameraYaw - mc.player.getYaw());
        float pitchDiff = cameraPitch - mc.player.getPitch();

        // 3. 收敛判定
        if (Math.abs(yawDiff) < 0.5f && Math.abs(pitchDiff) < 0.5f) {
            // ★ 连续对齐：getYaw() + yawDiff，而不是直接 cameraYaw
            //   cameraYaw 和 mc.player.yaw 在数值上可能差 360° 的整数倍，
            //   直接赋值会造成数值跳变，必须保持连续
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

        // 4. ★ 不 wrap！让 mc.player.yaw 连续推进，跨过 ±180 时保持数值连续
        //   （比如 -179 → -180.5 → -182 → -184，而不是 -179 → 179.5）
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

        if (silentActive && !isSilentEnabled()) {
            endSilent();
        }

        // ★ 只在纯 freelook 时捕获鼠标 delta
        if (silentActive && !returning) {
            float mouseDeltaYaw = MathHelper.wrapDegrees(mc.player.getYaw() - lastAppliedYaw);
            float mouseDeltaPitch = mc.player.getPitch() - lastAppliedPitch;
            cameraYaw += mouseDeltaYaw;                                  // ← 去掉 wrapDegrees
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
