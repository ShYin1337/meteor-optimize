package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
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

    // 持续跟踪 - 实体
    private static Entity trackingEntity;
    private static float trackingSmoothFactor;
    private static boolean trackingInitialized = false;
    private static float trackingCurrentYaw, trackingCurrentPitch;

    // 持续跟踪 - 方块点
    private static Vec3d trackingPos;
    private static float trackingSmoothFactorPos;

    private Rotations() {}

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(Rotations.class);
    }

    // ==================== 原有一次性旋转接口 ====================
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
        Rotation rotation = rotationPool.get();
        rotation.set(yaw, pitch, priority, clientSide, durationMs, yawOvershoot, callback);

        int i = 0;
        for (; i < rotations.size(); i++) {
            if (priority > rotations.get(i).priority) break;
        }
        rotations.add(i, rotation);

        if (!animating) startNextAnimation();
    }

    // ==================== 持续跟踪：实体 ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null) return;
        trackingPos = null;
        trackingEntity = entity;
        trackingSmoothFactor = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);
        if (!trackingInitialized) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
            trackingInitialized = true;
        }
    }

    // ==================== 持续跟踪：指定坐标 ====================
    public static void lookAt(Vec3d pos, float smoothFactor) {
        if (pos == null) {
            stopLooking();
            return;
        }
        trackingEntity = null;
        trackingPos = pos;
        trackingSmoothFactorPos = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);
        trackingCurrentYaw = mc.player.getYaw();
        trackingCurrentPitch = mc.player.getPitch();
        trackingInitialized = true;
    }

    // ==================== 新增：持续跟踪方块 ====================

    /** 看向方块中心 */
    public static void lookAt(BlockPos pos, float smoothFactor) {
        if (pos == null) return;
        lookAt(pos.toCenterPos(), smoothFactor);
    }

    /** 看向方块某一面的中心 */
    public static void lookAt(BlockPos pos, Direction face, float smoothFactor) {
        if (pos == null || face == null) return;
        lookAt(getFaceCenter(pos, face), smoothFactor);
    }

    /**
     * 看向方块某一面的中心或最近角落
     * @param corner true 表示取最近角落，false 表示面中心
     */
    public static void lookAt(BlockPos pos, Direction face, boolean corner, float smoothFactor) {
        if (pos == null || face == null) return;
        if (corner) {
            Vec3d eye = mc.player.getEyePos();
            Vec3d nearest = getNearestCorner(pos, face, eye);
            if (nearest != null) lookAt(nearest, smoothFactor);
        } else {
            lookAt(pos, face, smoothFactor);
        }
    }

    /**
     * 在方块指定面上进行射线采样，自动找到一个可见且距离在 maxDist 内的点，并开始持续跟踪。
     * @param pos 目标方块
     * @param face 目标面
     * @param smoothFactor 旋转平滑度
     * @param maxDist 最大允许距离（方块内点与眼睛的距离）
     * @return 是否成功找到可见点并开始跟踪
     */
    public static boolean lookAtRaytrace(BlockPos pos, Direction face, float smoothFactor, double maxDist) {
        if (pos == null || face == null) return false;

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

                // 射线检测：必须击中该面
                RaycastContext ctx = new RaycastContext(eye, sample,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player);
                var hit = mc.world.raycast(ctx);
                if (hit != null && hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK &&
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

    /** 停止所有持续跟踪 */
    public static void stopLooking() {
        trackingEntity = null;
        trackingPos = null;
        trackingInitialized = false;
    }

    public static boolean isTracking() {
        return trackingEntity != null || trackingPos != null;
    }

    // ==================== 工具方法（面中心/角落/可见性） ====================

    /** 获取方块指定面的中心点 */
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

    /** 获取面上距离 from 最近的角落 */
    public static Vec3d getNearestCorner(BlockPos pos, Direction face, Vec3d from) {
        Vec3d[] corners = switch (face) {
            case UP -> new Vec3d[]{
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ()),
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ() + 1),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)
            };
            case DOWN -> new Vec3d[]{
                new Vec3d(pos.getX(), pos.getY(), pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ()),
                new Vec3d(pos.getX(), pos.getY(), pos.getZ() + 1),
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ() + 1)
            };
            case NORTH -> new Vec3d[]{
                new Vec3d(pos.getX(), pos.getY(), pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ()),
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ())
            };
            case SOUTH -> new Vec3d[]{
                new Vec3d(pos.getX(), pos.getY(), pos.getZ() + 1),
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ() + 1),
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ() + 1),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)
            };
            case WEST -> new Vec3d[]{
                new Vec3d(pos.getX(), pos.getY(), pos.getZ()),
                new Vec3d(pos.getX(), pos.getY(), pos.getZ() + 1),
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ()),
                new Vec3d(pos.getX(), pos.getY() + 1, pos.getZ() + 1)
            };
            case EAST -> new Vec3d[]{
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY(), pos.getZ() + 1),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ()),
                new Vec3d(pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)
            };
        };

        Vec3d best = null;
        double bestDist = Double.MAX_VALUE;
        for (Vec3d corner : corners) {
            double d = from.distanceTo(corner);
            if (d < bestDist) {
                bestDist = d;
                best = corner;
            }
        }
        return best;
    }

    /** 射线检测：从 from 到 to，是否能看到 targetBlock 的 targetFace */
    public static boolean canSee(Vec3d from, Vec3d to, BlockPos targetBlock, Direction targetFace) {
        RaycastContext ctx = new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player);
        var hit = mc.world.raycast(ctx);
        return hit != null && hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK &&
            hit.getBlockPos().equals(targetBlock) && hit.getSide() == targetFace;
    }

    // ==================== 内部：每帧更新 ====================
    @EventHandler
    private static void onRender3D(Render3DEvent event) {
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

        Rotation next = rotations.remove(0);
        animStartYaw = mc.player.getYaw();
        animStartPitch = mc.player.getPitch();

        float rawTargetYaw = (float) next.yaw;
        float rawTargetPitch = (float) next.pitch;
        if (next.yawOvershoot != 0) {
            float diff = MathHelper.wrapDegrees(rawTargetYaw - animStartYaw);
            rawTargetYaw = animStartYaw + diff + (float)Math.copySign(next.yawOvershoot, diff);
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

    // ==================== 角度计算（不变） ====================
    public static double getYaw(Entity entity) {
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(entity.getZ() - mc.player.getZ(), entity.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getYaw(Vec3d pos) {
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() - mc.player.getZ(), pos.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(Vec3d pos) {
        double diffX = pos.getX() - mc.player.getX();
        double diffY = pos.getY() - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = pos.getZ() - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    public static double getPitch(Entity entity, Target target) {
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
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() + 0.5 - mc.player.getZ(), pos.getX() + 0.5 - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(BlockPos pos) {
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
