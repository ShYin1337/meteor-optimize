/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class PearlPhase extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> pitchAngle = sgGeneral.add(new DoubleSetting.Builder()
        .name("pitch").description("Pitch angle to look down when throwing.")
        .defaultValue(80.0).min(0).max(90).sliderMax(90).build()
    );

    private final Setting<Double> turnSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("turn-speed").description("Aim turn speed passed to Aim.lookAt.")
        .defaultValue(0.5).min(0.01).max(1.0).sliderRange(0.01, 1.0).build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back").description("Swap back to original hotbar slot after throwing.")
        .defaultValue(true).build()
    );

    /** 固定的紧贴判定阈值（AABB 缝隙，单位：方块） */
    private static final double TOUCH_THRESHOLD = 0.2;

    private enum Stage { IDLE, TURNING, THROWING, DONE }
    private Stage stage = Stage.IDLE;

    private float targetYaw, targetPitch;
    private int prevSlot = -1;
    private boolean needSwapBack = false;

    public PearlPhase() {
        super(Categories.Combat, "pearl-phase",
            "Throws an ender pearl through the wall/corner you're leaning against.");
    }

    @Override
    public void onActivate() {
        Aim.ensureSubscribed();
        reset();
        if (mc.player == null || mc.world == null) return;

        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found()) {
            error("No ender pearl found in hotbar.");
            toggle();
            return;
        }

        int mask = detectTouchMask();
        if (mask == 0) {
            error("Not leaning against any wall.");
            toggle();
            return;
        }

        float[] yp = computeYawPitch(mask);
        if (yp == null) {
            error("Unsupported touch pattern (mask=" + mask + ").");
            toggle();
            return;
        }

        targetYaw = yp[0];
        targetPitch = yp[1];

        // 不在这里调 Aim.lookAt —— handleTurning 每 tick 更新追踪点
        stage = Stage.TURNING;
    }

    @Override
    public void onDeactivate() {
        swapBack();
        Aim.stopLooking();
        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        targetYaw = targetPitch = 0;
        prevSlot = -1;
        needSwapBack = false;
    }

    private void swapBack() {
        if (swapBack.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        needSwapBack = false;
        prevSlot = -1;
    }

    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (mc.currentScreen != null) return;
        if (stage == Stage.IDLE || stage == Stage.DONE) return;

        if (stage == Stage.TURNING) {
            handleTurning();
            return;
        }

        if (stage == Stage.THROWING) {
            handleThrowing();
        }
    }

    private void handleTurning() {
        // ★ 每 tick 重新计算追踪点（相对当前眼睛位置）
        //   玩家移动时 point 跟着移动 → 从 eye 看向 point 的角度始终等于 targetYaw/targetPitch
        Aim.lookAt(pointAtYawPitch(targetYaw, targetPitch), turnSpeed.get().floatValue());

        if (isAimedAt(targetYaw, targetPitch)) {
            stage = Stage.THROWING;
        }
    }

    private void handleThrowing() {
        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);
        if (!pearl.found()) {
            error("No ender pearl found.");
            toggle();
            return;
        }

        if (mc.player == null) return;

        int cur = 0;
        cur = mc.player.getInventory().getSelectedSlot();
        if (prevSlot == -1) prevSlot = cur;
        needSwapBack = prevSlot != pearl.slot();
        if (cur != pearl.slot()) {
            mc.player.getInventory().setSelectedSlot(pearl.slot());
        }

        if (mc.interactionManager != null) {
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            mc.player.swingHand(Hand.MAIN_HAND);
        }

        stage = Stage.DONE;
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (stage == Stage.DONE) {
            swapBack();
            toggle();
        }
    }

    // ==================== 检测逻辑 ====================

    private int detectTouchMask() {
        if (mc.player == null || mc.world == null) return 0;

        Box playerBox = mc.player.getBoundingBox();
        int cyInt = MathHelper.floor(playerBox.minY + 0.1);

        int minX = MathHelper.floor(playerBox.minX + 0.01);
        int maxX = MathHelper.floor(playerBox.maxX - 0.01);
        int minZ = MathHelper.floor(playerBox.minZ + 0.01);
        int maxZ = MathHelper.floor(playerBox.maxZ - 0.01);

        int mask = 0;

        for (int x = minX; x <= maxX; x++) {
            BlockPos wallPos = new BlockPos(x, cyInt, minZ - 1);
            if (isSolid(wallPos) && horizontalGap(playerBox, wallPos, Direction.NORTH) <= TOUCH_THRESHOLD) {
                mask |= 1;
                break;
            }
        }

        for (int x = minX; x <= maxX; x++) {
            BlockPos wallPos = new BlockPos(x, cyInt, maxZ + 1);
            if (isSolid(wallPos) && horizontalGap(playerBox, wallPos, Direction.SOUTH) <= TOUCH_THRESHOLD) {
                mask |= 2;
                break;
            }
        }

        for (int z = minZ; z <= maxZ; z++) {
            BlockPos wallPos = new BlockPos(maxX + 1, cyInt, z);
            if (isSolid(wallPos) && horizontalGap(playerBox, wallPos, Direction.EAST) <= TOUCH_THRESHOLD) {
                mask |= 4;
                break;
            }
        }

        for (int z = minZ; z <= maxZ; z++) {
            BlockPos wallPos = new BlockPos(minX - 1, cyInt, z);
            if (isSolid(wallPos) && horizontalGap(playerBox, wallPos, Direction.WEST) <= TOUCH_THRESHOLD) {
                mask |= 8;
                break;
            }
        }

        return mask;
    }

    private boolean isSolid(BlockPos pos) {
        if (mc.world == null) return false;
        BlockState state = mc.world.getBlockState(pos);
        return !state.isReplaceable();
    }

    private double horizontalGap(Box playerBox, BlockPos wallPos, Direction dir) {
        Box wallBox = new Box(wallPos);

        return switch (dir) {
            case NORTH -> playerBox.minZ - wallBox.maxZ;
            case SOUTH -> wallBox.minZ - playerBox.maxZ;
            case WEST -> playerBox.minX - wallBox.maxX;
            case EAST -> wallBox.minX - playerBox.maxX;
            default -> Double.MAX_VALUE;
        };
    }

    private float[] computeYawPitch(int mask) {
        float pitch = pitchAngle.get().floatValue();

        if (mask == 1) return new float[] { 180f, pitch };
        if (mask == 2) return new float[] { 0f, pitch };
        if (mask == 4) return new float[] { -90f, pitch };
        if (mask == 8) return new float[] { 90f, pitch };

        if (mask == 5) return new float[] { -135f, pitch };
        if (mask == 9) return new float[] { 135f, pitch };
        if (mask == 6) return new float[] { -45f, pitch };
        if (mask == 10) return new float[] { 45f, pitch };

        if (mask == 7) return new float[] { 90f, pitch };
        if (mask == 11) return new float[] { -90f, pitch };
        if (mask == 13) return new float[] { 0f, pitch };
        if (mask == 14) return new float[] { 180f, pitch };

        if (mask == 15) return new float[] { getNearestCornerYaw(), pitch };

        return null;
    }

    private float getNearestCornerYaw() {
        if (mc.player == null) return 0;
        Vec3d pos = mc.player.getEntityPos();
        double fracX = pos.x - Math.floor(pos.x);
        double fracZ = pos.z - Math.floor(pos.z);

        boolean nearWest = fracX < 0.5;
        boolean nearNorth = fracZ < 0.5;

        if (nearNorth && nearWest) return 135f;
        if (nearNorth) return -135f;
        if (nearWest) return 45f;
        return -45f;
    }

    private boolean isAimedAt(float targetYaw, float targetPitch) {
        if (mc.player == null) return false;
        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff < (float) 3.0 && pitchDiff < (float) 3.0;
    }

    private Vec3d pointAtYawPitch(float yaw, float pitch) {
        if (mc.player == null) return Vec3d.ZERO;
        Vec3d eye = mc.player.getEyePos();
        float yRad = (float) Math.toRadians(yaw);
        float pRad = (float) Math.toRadians(pitch);
        double cosP = Math.cos(pRad);
        Vec3d dir = new Vec3d(
            -Math.sin(yRad) * cosP,
            -Math.sin(pRad),
            Math.cos(yRad) * cosP
        );
        return eye.add(dir.multiply(5.0));
    }
}
