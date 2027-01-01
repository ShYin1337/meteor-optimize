/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 战斗模块通用判断工具。
 */
@SuppressWarnings("unused")
public final class FOVUtils {
    private FOVUtils() {}

    /**
     * 判断实体是否在给定 FOV 内（按实体碰撞箱中心计算）。
     * fovDegrees >= 180 视为始终在内。
     */
    public static boolean isWithinFov(Entity entity, double fovDegrees) {
        if (entity == null || mc.player == null) return false;
        if (fovDegrees >= 180) return true;

        Vec3d eye = mc.player.getEyePos();
        Box box = entity.getBoundingBox();
        Vec3d center = new Vec3d(
            (box.minX + box.maxX) * 0.5,
            (box.minY + box.maxY) * 0.5,
            (box.minZ + box.maxZ) * 0.5
        );
        Vec3d toTarget = center.subtract(eye);
        if (toTarget.lengthSquared() < 1e-6) return true;

        double dx = toTarget.x, dy = toTarget.y, dz = toTarget.z;
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double targetPitch = -Math.toDegrees(Math.atan2(dy, horizontal));

        double yawDiff = Math.abs(MathHelper.wrapDegrees((float) (targetYaw - mc.player.getYaw())));
        double pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff <= fovDegrees && pitchDiff <= fovDegrees;
    }

    /** 判断实体是否在给定 FOV 内（考虑当前视角方向；供调试/预览用）。 */
    public static boolean isWithinFov(Entity entity, double fovDegrees, float yaw, float pitch) {
        if (entity == null || mc.player == null) return false;
        if (fovDegrees >= 180) return true;

        Vec3d eye = mc.player.getEyePos();
        Box box = entity.getBoundingBox();
        Vec3d center = new Vec3d(
            (box.minX + box.maxX) * 0.5,
            (box.minY + box.maxY) * 0.5,
            (box.minZ + box.maxZ) * 0.5
        );
        Vec3d toTarget = center.subtract(eye);
        if (toTarget.lengthSquared() < 1e-6) return true;

        double dx = toTarget.x, dy = toTarget.y, dz = toTarget.z;
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double targetPitch = -Math.toDegrees(Math.atan2(dy, horizontal));

        double yawDiff = Math.abs(MathHelper.wrapDegrees((float) (targetYaw - yaw)));
        double pitchDiff = Math.abs(targetPitch - pitch);
        return yawDiff <= fovDegrees && pitchDiff <= fovDegrees;
    }
}
