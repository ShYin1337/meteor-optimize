/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import net.minecraft.entity.AreaEffectCloudEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.decoration.painting.PaintingEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.util.math.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 玩家碰撞箱占用方块 / 可围位置 计算工具类。
 */
public final class SurroundUtils {
    private SurroundUtils() {}

    /**
     * 硬性实体（不能被方块覆盖，会阻挡放置）。
     * 掉落物、经验球、投射物、展示框等可以直接被方块覆盖，不算硬实体。
     */
    /**
     * 硬性实体（不能被方块覆盖，会阻挡放置）。
     * 掉落物、经验球、投射物（箭矢等）、展示框等可以直接被方块覆盖，不算硬实体，
     * 即这些实体的碰撞箱不参与遮挡判断。
     */
    public static boolean isHardEntity(Entity entity) {
        return switch (entity) {
            case null -> false;
            case ItemEntity ignored -> false;          // 掉落物
            case ExperienceOrbEntity ignored -> false; // 经验球
            case ProjectileEntity ignored -> false;    // 箭矢 / 投掷物
            case ItemFrameEntity ignored -> false;     // 展示框
            case AreaEffectCloudEntity ignored -> false; // 区域效果云（无碰撞箱）
            case PaintingEntity ignored -> false;      // 画（可与碰撞箱不冲突的方块共享空间）
            default -> true;
        };
    }

    /** 方块位置是否被硬性实体碰撞箱重合 */
    public static boolean isBlockedByEntity(BlockPos pos) {
        if (mc.world == null || mc.player == null) return true;
        Box box = new Box(pos);
        List<Entity> blocking = mc.world.getOtherEntities(mc.player, box,
            SurroundUtils::isHardEntity);
        return !blocking.isEmpty();
    }

    /**
     * 玩家碰撞箱占据的所有方块。
     * floor 范围遍历，等价于 8 角点 floor 去重，对 ≤2 格跨度完全等价，
     * 对更大跨度更稳健（不遗漏中间格）。
     */
    public static Set<BlockPos> getPlayerOccupiedPositions() {
        Set<BlockPos> occupied = new HashSet<>();
        if (mc.player == null) return occupied;

        Box box = mc.player.getBoundingBox();
        int minX = MathHelper.floor(box.minX + 1e-4);
        int maxX = MathHelper.floor(box.maxX - 1e-4);
        int minY = MathHelper.floor(box.minY + 1e-4);
        int maxY = MathHelper.floor(box.maxY - 1e-4);
        int minZ = MathHelper.floor(box.minZ + 1e-4);
        int maxZ = MathHelper.floor(box.maxZ - 1e-4);

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    occupied.add(new BlockPos(x, y, z));
                }
            }
        }
        return occupied;
    }

    /**
     * 可围位置：
     *   1) 玩家占据方块的 6 邻域（不含占据方块自身）
     *   2) 剔除与硬性实体碰撞的方块
     * 1×1 / 1×2 / 2×2 等任意水平碰撞箱都自动覆盖。
     */
    public static Set<BlockPos> getCanSurroundPositions() {
        Set<BlockPos> occupied = getPlayerOccupiedPositions();
        Set<BlockPos> candidates = new HashSet<>();

        for (BlockPos pos : occupied) {
            for (Direction dir : Direction.values()) {
                BlockPos neighbor = pos.offset(dir);
                if (occupied.contains(neighbor)) continue;
                candidates.add(neighbor);
            }
        }

        candidates.removeIf(SurroundUtils::isBlockedByEntity);
        return candidates;
    }

    /**
     * eye 到方块 AABB 的最近点距离 <= range 时返回 true。
     * 这是 MC 客户端交互检测的正确距离语义（原版用 squaredDistanceTo(Box)）。
     * 举例：玩家 eye 在 (0.5, 101.62, 0.5)，方块 (0, 99, 0)：
     *   - 到中心距离 = sqrt(0.5^2 + 1.62^2 + 0.5^2) ≈ 1.78
     *   - 到 AABB 最近点距离 = 101.62 - 100 = 1.62
     *   - 边缘情况（eye 刚好在 4.5 外沿）：中心距离可能 > 4.5 但最近点距离 <= 4.5
     */
    public static boolean isWithinReach(Vec3d eye, BlockPos pos, double range) {
        double minX = pos.getX();
        double minY = pos.getY();
        double minZ = pos.getZ();
        double maxX = minX + 1;
        double maxY = minY + 1;
        double maxZ = minZ + 1;

        double dx = Math.max(0, Math.max(minX - eye.x, eye.x - maxX));
        double dy = Math.max(0, Math.max(minY - eye.y, eye.y - maxY));
        double dz = Math.max(0, Math.max(minZ - eye.z, eye.z - maxZ));

        return !(dx * dx + dy * dy + dz * dz <= range * range);
    }
}
