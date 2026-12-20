/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.movement;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Scaffold 使用 Aim 转头工具：
 *   - Bridge 模式：玩家脚下 + 移动方向前方（沿路放置）
 *   - Flat 模式：y-1 层全范围搜索，尽可能多放置
 *
 * 潜行保护机制：
 *   - 不再使用 Mixin，而是在功能内通过 mc.options.sneakKey.setPressed() 模拟按键
 *   - 引入 sneakingByModule 标志位，确保回到方块上时正确释放按键，绝不卡键。
 */
public class Scaffold extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    // ==================== 方块 ====================
    private final Setting<List<Block>> blocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("blocks").description("Selected blocks.").build()
    );
    private final Setting<ListMode> blocksFilter = sgGeneral.add(new EnumSetting.Builder<ListMode>()
        .name("blocks-filter").description("How to use the block list setting")
        .defaultValue(ListMode.Blacklist).build()
    );

    // ==================== 模式 ====================
    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Bridge: player feet + forward. Flat: all reachable y-1 layer.")
        .defaultValue(Mode.Flat)
        .build()
    );

    // ==================== 放置 ====================
    private final Setting<Double> interactRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("interact-range").description("Maximum distance to interact with blocks.")
        .defaultValue(4.5).min(1).sliderMax(6).build()
    );
    private final Setting<Double> turnSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("turn-speed").description("Aim turn speed.")
        .defaultValue(0.5).min(0.01).max(1.0).sliderRange(0.01, 1.0).build()
    );
    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay").description("Delay between placements (ticks).")
        .defaultValue(1).min(0).sliderMax(10).build()
    );
    private final Setting<Boolean> ignoreWalls = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-walls")
        .description("Bypass wall obstruction (real through-wall placement).")
        .defaultValue(false).build()
    );

    // ==================== 杂项 ====================
    private final Setting<Boolean> onlyOnClick = sgGeneral.add(new BoolSetting.Builder()
        .name("only-on-click").description("Only place while holding right click.")
        .defaultValue(false).build()
    );
    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back").description("Swap back to original slot after placing.")
        .defaultValue(true).build()
    );

    // ==================== 渲染 ====================
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render").description("Whether to render placed blocks.")
        .defaultValue(true).build()
    );
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode").description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both).visible(render::get).build()
    );
    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color").description("The side color.")
        .defaultValue(new SettingColor(197, 137, 232, 10)).visible(render::get).build()
    );
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color").description("The line color.")
        .defaultValue(new SettingColor(197, 137, 232)).visible(render::get).build()
    );

    // ==================== 状态 ====================
    private enum Stage { IDLE, SCANNING, ROTATING, PLACING, HOLDING }
    private Stage stage = Stage.IDLE;

    private BlockPos targetPos;
    private BlockHitResult targetHit;
    private int targetSlot = -1;
    private int prevSlot = -1;
    private boolean needSwapBack = false;
    private int delayTimer = 0;

    // 用于追踪是否是模块按下了潜行键
    private boolean sneakingByModule = false;

    public Scaffold() {
        super(Categories.Movement, "scaffold", "Places blocks under you using Aim.");
    }

    @Override
    public void onActivate() {
        Aim.ensureSubscribed();
        reset();
        if (mc.player == null || mc.world == null) return;
        stage = Stage.SCANNING;
    }

    @Override
    public void onDeactivate() {
        swapBackNow();
        Aim.stopLooking();
        // 关闭模块时，如果按键是模块按下的，强制释放
        if (sneakingByModule && mc.options != null) {
            mc.options.sneakKey.setPressed(false);
            sneakingByModule = false;
        }
        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        targetPos = null;
        targetHit = null;
        targetSlot = -1;
        prevSlot = -1;
        needSwapBack = false;
        delayTimer = 0;
    }

    private void swapBackNow() {
        if (swapBack.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        needSwapBack = false;
        prevSlot = -1;
    }

    private void switchTo(int slot) {
        if (mc.player == null) return;
        int cur = mc.player.getInventory().getSelectedSlot();
        if (prevSlot == -1) prevSlot = cur;
        needSwapBack = prevSlot != slot;
        if (cur != slot) mc.player.getInventory().setSelectedSlot(slot);
    }

    // ==================== Tick.Pre ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        // ★ 在处理其他逻辑前，先应用潜行边缘保护
        applySneakProtection();

        if (delayTimer > 0) { delayTimer--; return; }

        // onlyOnClick：非放置阶段松开右键则中断当前任务
        if (onlyOnClick.get() && !mc.options.useKey.isPressed()) {
            if (stage == Stage.ROTATING) {
                Aim.stopLooking();
                targetPos = null;
                targetHit = null;
                stage = Stage.SCANNING;
            }
            if (stage == Stage.SCANNING) return;
        }

        switch (stage) {
            case SCANNING -> handleScanning();
            case ROTATING -> handleRotating();
            case PLACING -> handlePlacing();
            default -> {}
        }
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (stage == Stage.HOLDING) {
            swapBackNow();
            targetPos = null;
            targetHit = null;
            targetSlot = -1;
            stage = Stage.SCANNING;
            delayTimer = placeDelay.get();
        }
    }

    // ==================== 潜行保护逻辑 ====================

    /**
     * 动态管理潜行按键。
     * 如果玩家自身按下了潜行键，则完全交由玩家控制；
     * 如果玩家未按潜行键，且处于 Bridge 模式并位于方块边缘，则由模块自动按下潜行键。
     */
    private void applySneakProtection() {
        if (mc.options == null || mc.player == null) return;

        boolean isFlatMode = isActive() && mode.get() == Mode.Flat;
        boolean onEdge = isOnEdge();

        if (isFlatMode && onEdge) {
            // 模块需要按下潜行键，且玩家没有自己按
            if (!sneakingByModule) {
                mc.options.sneakKey.setPressed(true);
                sneakingByModule = true;
            }
        } else {
            // 不需要潜行，或者玩家自己在按潜行键
            if (sneakingByModule) {
                // 只有当按键确实是模块按下的时，才由模块释放
                // 这样可以避免释放玩家自己按下的按键
                mc.options.sneakKey.setPressed(false);
                sneakingByModule = false;
            }
        }
    }

    /**
     * Bridge 模式下，碰撞箱底部 4 角有任何角下方是空气 → 返回 true
     * → 触发 setPressed(true) → MC 的"潜行阻止走出边缘"逻辑生效 → 玩家停在边缘等 Scaffold 放前方方块。
     */
    private boolean isOnEdge() {
        if (mc.player == null || mc.world == null) return false;

        Box box = mc.player.getBoundingBox();
        double eps = 0.01;
        double[] xs = { box.minX + eps, box.maxX - eps };
        double[] zs = { box.minZ + eps, box.maxZ - eps };
        double y = box.minY - eps;

        for (double x : xs) {
            for (double z : zs) {
                BlockPos pos = BlockPos.ofFloored(x, y, z);
                if (mc.world.getBlockState(pos).isReplaceable()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ==================== 阶段处理 ====================

    private void handleScanning() {
        FindItemResult block = findBlock();
        if (!block.found()) {
            Aim.stopLooking();
            return;
        }

        List<BlockPos> candidates = getCandidates();

        BlockPos bestPos = null;
        BlockHitResult bestHit = null;
        float bestAngle = Float.MAX_VALUE;

        // ★ 遍历所有候选，对每个候选的最近支撑面命中点计算转头角度，选最小
        for (BlockPos pos : candidates) {
            if (!isPlaceable(pos)) continue;
            BlockHitResult hit = Aim.findPlacementHit(pos, interactRange.get(), ignoreWalls.get());
            if (hit == null) continue;

            float angle = aimAngleFromCurrent(hit);
            if (angle < bestAngle) {
                bestAngle = angle;
                bestPos = pos;
                bestHit = hit;
            }
        }

        if (bestPos == null) {
            Aim.stopLooking();
            return;
        }

        targetPos = bestPos;
        targetHit = bestHit;
        targetSlot = block.slot();

        Aim.lookAt(bestHit.getPos(), turnSpeed.get().floatValue());
        stage = Stage.ROTATING;
    }

    /** 从当前视角到指定 hit 点的角度差（欧氏，度数） */
    private float aimAngleFromCurrent(BlockHitResult hit) {
        if (mc.player == null) return Float.MAX_VALUE;
        Vec3d eye = mc.player.getEyePos();
        Vec3d target = hit.getPos();
        Vec3d dir = target.subtract(eye);
        if (dir.lengthSquared() < 1e-6) return Float.MAX_VALUE;
        dir = dir.normalize();

        double horiz = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dir.y, horiz));

        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());

        return (float) Math.sqrt(yawDiff * yawDiff + pitchDiff * pitchDiff);
    }

    private void handleRotating() {
        if (targetPos == null || targetHit == null) { stage = Stage.SCANNING; return; }

        // 只检查目标方块是否仍然可放置；不重算 findPlacementHit（避免转头方向漂移）
        if (!isPlaceable(targetPos)) { stage = Stage.SCANNING; return; }

        // 转头完成判定
        boolean aimed = Aim.isLookingAtSupport(targetHit.getBlockPos(), targetHit.getSide(),
            interactRange.get(), ignoreWalls.get())
            || isAimedAt(targetHit.getPos(), 3f);
        if (aimed) {
            stage = Stage.PLACING;
            return;
        }

        // 每 tick 重算追踪点（防玩家移动偏移，但目标方块不变 → 转头方向稳定）
        Aim.lookAt(targetHit.getPos(), turnSpeed.get().floatValue());
    }

    private void handlePlacing() {
        if (targetPos == null || targetHit == null) { stage = Stage.SCANNING; return; }

        FindItemResult block = findBlock();
        if (!block.found()) { stage = Stage.SCANNING; return; }
        targetSlot = block.slot();

        switchTo(targetSlot);

        if (mc.interactionManager != null) {
            // ★ 传 targetHit 给 interactBlock，不用 meteor$rightClick
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, targetHit);
            mc.player.swingHand(Hand.MAIN_HAND);
        }

        if (render.get()) {
            RenderUtils.renderTickingBlock(targetPos, sideColor.get(), lineColor.get(),
                shapeMode.get(), 0, 8, true, false);
        }

        stage = Stage.HOLDING;
    }

    // ==================== 候选位置生成 ====================

    private List<BlockPos> getCandidates() {
        return mode.get() == Mode.Bridge ? getBridgeCandidates() : getFlatCandidates();
    }

    /**
     * Bridge 候选：优先移动方向前方 1 格，其次当前脚下。
     * 去掉前方 2 格（玩家可能走不到，转头方向也可能不自然）。
     */
    private List<BlockPos> getBridgeCandidates() {
        List<BlockPos> list = new ArrayList<>();
        BlockPos pp = mc.player.getBlockPos();
        int y = pp.getY() - 1;

        // 移动方向前方 1 格（移动时优先）
        Vec3d vel = mc.player.getVelocity();
        double vx = vel.x, vz = vel.z;
        double len = Math.sqrt(vx * vx + vz * vz);
        if (len > 0.01) {
            vx /= len;
            vz /= len;
            int dx = (int) Math.round(vx);
            int dz = (int) Math.round(vz);
            if (dx != 0 || dz != 0) {
                list.add(new BlockPos(pp.getX() + dx, y, pp.getZ() + dz));
            }
        }

        // 当前脚下
        list.add(new BlockPos(pp.getX(), y, pp.getZ()));

        return list;
    }

    /**
     * Flat 模式：y-1 层所有可触及位置，按玩家到目标距离排序。
     */
    private List<BlockPos> getFlatCandidates() {
        List<BlockPos> list = new ArrayList<>();
        BlockPos pp = mc.player.getBlockPos();
        int y = pp.getY() - 1;
        int range = (int) Math.ceil(interactRange.get());

        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                BlockPos pos = new BlockPos(pp.getX() + dx, y, pp.getZ() + dz);
                if (mc.player.getEyePos().distanceTo(pos.toCenterPos()) <= interactRange.get()) {
                    list.add(pos);
                }
            }
        }

        Vec3d eye = mc.player.getEyePos();
        list.sort(Comparator.comparingDouble(p -> p.toCenterPos().squaredDistanceTo(eye)));
        return list;
    }

    // ==================== 辅助 ====================

    private boolean isPlaceable(BlockPos pos) {
        if (mc.world == null || mc.player == null) return false;
        if (!mc.world.getBlockState(pos).isReplaceable()) return false;
        Box box = new Box(pos);
        if (!mc.world.getOtherEntities(mc.player, box).isEmpty()) return false;
        // 距离检查交给 Aim.findPlacementHit 内部（eye 到支撑面采样点）
        return true;
    }

    private FindItemResult findBlock() {
        return InvUtils.findInHotbar(this::validItem);
    }

    private boolean validItem(ItemStack itemStack) {
        if (!(itemStack.getItem() instanceof BlockItem)) return false;
        Block block = ((BlockItem) itemStack.getItem()).getBlock();
        if (blocksFilter.get() == ListMode.Blacklist && blocks.get().contains(block)) return false;
        if (blocksFilter.get() == ListMode.Whitelist && !blocks.get().contains(block)) return false;
        return true;
    }

    private boolean isAimedAt(Vec3d point, float tolerance) {
        if (mc.player == null) return false;
        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = point.subtract(eye);
        if (dir.lengthSquared() < 1e-6) return false;
        dir = dir.normalize();

        double horiz = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dir.y, horiz));

        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff < tolerance && pitchDiff < tolerance;
    }

    public enum ListMode { Whitelist, Blacklist }
    public enum Mode { Bridge, Flat }
}
