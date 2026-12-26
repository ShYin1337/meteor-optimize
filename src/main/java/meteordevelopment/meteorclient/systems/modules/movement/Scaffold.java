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
import meteordevelopment.meteorclient.utils.player.SurroundUtils;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Scaffold 使用 Aim 转头工具：
 *   - Bridge 模式：严格只放「移动方向前方 1 格 + 脚下」。都放不了就不放 —— 不造平台。
 *   - Flat 模式：y-1 层全范围搜索，距离优先（按 eye 距离升序）。
 * 行为冲突保护（与 SelfSurround 同款）：
 *   - isBreakingBlock / attackKey / isUsingItem / useKey（onlyOnClick 除外）
 *   - 物理按键实时检测，动作停止的下一 tick 立即可放
 * 性能：per-tick 缓存 isPlaceable / findPlacementHit，同 tick 内不重算
 */
@SuppressWarnings({"unused", "BooleanMethodIsAlwaysInverted"})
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
        .defaultValue(0.3).min(0.01).max(1.0).sliderRange(0.01, 1.0).build()
    );
    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay").description("Delay between placements (ticks).")
        .defaultValue(0).min(0).sliderMax(10).build()
    );
    private final Setting<Boolean> ignoreWalls = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-walls")
        .description("Bypass wall obstruction (real through-wall placement).")
        .defaultValue(true).build()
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

    /** 用于追踪是否是模块按下了潜行键 */
    private boolean sneakingByModule = false;

    // ==================== per-tick 缓存 ====================
    private final Map<BlockPos, Boolean> isPlaceableCache = new HashMap<>();
    private final Map<BlockPos, BlockHitResult> hitCache = new HashMap<>();
    private int cacheTick = -1;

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

        isPlaceableCache.clear();
        hitCache.clear();
        cacheTick = -1;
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

    // ==================== 缓存管理 ====================
    private void ensureCacheFresh() {
        if (mc.player == null) return;
        int tick = mc.player.age;
        if (tick != cacheTick) {
            isPlaceableCache.clear();
            hitCache.clear();
            cacheTick = tick;
        }
    }

    /**
     * 返回 true 表示 pos 可以放置（isPlaceable 语义）。
     * 缓存里存的是 isPlaceable 的原始结果，第一次和后续返回保持一致。
     */
    private boolean isPlaceableCached(BlockPos pos) {
        ensureCacheFresh();
        Boolean cached = isPlaceableCache.get(pos);
        if (cached != null) return cached;
        boolean result = isPlaceable(pos);
        isPlaceableCache.put(pos, result);
        return result;
    }

    private BlockHitResult findPlacementHitCached(BlockPos pos) {
        ensureCacheFresh();
        if (hitCache.containsKey(pos)) return hitCache.get(pos);
        BlockHitResult hit = Aim.findPlacementHit(pos, interactRange.get(), ignoreWalls.get());
        hitCache.put(pos, hit);
        return hit;
    }

    // ==================== Tick.Pre ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        // 行为冲突保护
        if (mc.interactionManager != null && mc.interactionManager.isBreakingBlock()) return;
        if (mc.options.attackKey.isPressed()) return;
        if (mc.player.isUsingItem()) return;
        if (mc.options.useKey.isPressed() && !onlyOnClick.get()) return;

        applySneakProtection();

        if (delayTimer > 0) { delayTimer--; return; }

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
    private void applySneakProtection() {
        if (mc.options == null || mc.player == null) return;

        boolean isFlatMode = isActive() && mode.get() == Mode.Flat;
        boolean onEdge = isOnEdge();

        if (isFlatMode && onEdge) {
            if (!sneakingByModule) {
                mc.options.sneakKey.setPressed(true);
                sneakingByModule = true;
            }
        } else {
            if (sneakingByModule) {
                mc.options.sneakKey.setPressed(false);
                sneakingByModule = false;
            }
        }
    }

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

        // 候选来源：
        //   Bridge = 严格只有「前方 1 格 + 脚下」（不再 fallback 到 flat，避免造平台）
        //   Flat   = getFlatCandidates 按距离升序
        List<BlockPos> candidates = mode.get() == Mode.Bridge
            ? getBridgeCandidates()
            : getFlatCandidates();

        for (BlockPos pos : candidates) {
            if (!isPlaceableCached(pos)) continue;
            BlockHitResult hit = findPlacementHitCached(pos);
            if (hit == null) continue;

            targetPos = pos;
            targetHit = hit;
            targetSlot = block.slot();
            Aim.lookAt(hit.getPos(), turnSpeed.get().floatValue());
            stage = Stage.ROTATING;
            return;
        }

        // 没有任何可放的位置 → 停下（Bridge 就是不放，不造平台）
        Aim.stopLooking();
    }

    private void handleRotating() {
        if (targetPos == null || targetHit == null) { stage = Stage.SCANNING; return; }
        if (!isPlaceableCached(targetPos)) { stage = Stage.SCANNING; return; }

        boolean aimed = isAimedAt(targetHit.getPos())
            || Aim.isLookingAtSupport(targetHit.getBlockPos(), targetHit.getSide(),
            interactRange.get(), ignoreWalls.get());
        if (aimed) {
            handlePlacing();
            return;
        }

        Aim.lookAt(targetHit.getPos(), turnSpeed.get().floatValue());
    }

    private void handlePlacing() {
        if (mc.player == null) return;
        if (targetPos == null || targetHit == null) { stage = Stage.SCANNING; return; }
        if (!isPlaceableCached(targetPos)) { stage = Stage.SCANNING; return; }

        FindItemResult block = findBlock();
        if (!block.found()) { stage = Stage.SCANNING; return; }
        targetSlot = block.slot();

        switchTo(targetSlot);

        if (mc.interactionManager != null) {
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

    /**
     * Bridge 候选：移动方向前方 1 格（有速度时）+ 当前脚下。
     * 严格只有这两个，不 fallback —— 放不了就不放。
     */
    private List<BlockPos> getBridgeCandidates() {
        if (mc.player == null) return new ArrayList<>();
        List<BlockPos> list = new ArrayList<>();
        BlockPos pp = mc.player.getBlockPos();
        int y = pp.getY() - 1;

        // 移动方向前方 1 格（沿路放置）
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

        // 当前脚下（作为 fallback）
        list.add(new BlockPos(pp.getX(), y, pp.getZ()));

        return list;
    }

    /**
     * Flat 模式：y-1 层所有可触及位置，按 eye 到目标中心的距离升序排序。
     */
    private List<BlockPos> getFlatCandidates() {
        if (mc.player == null) return new ArrayList<>();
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

        // ★ 新增：AABB 最近点距离检查（避免超距方块进入昂贵的 findPlacementHit）
        if (SurroundUtils.isWithinReach(mc.player.getEyePos(), pos, interactRange.get())) return false;

        if (!mc.world.getBlockState(pos).isReplaceable()) return false;
        Box box = new Box(pos);
        return mc.world.getOtherEntities(mc.player, box).isEmpty();
    }

    private FindItemResult findBlock() {
        return InvUtils.findInHotbar(this::validItem);
    }

    private boolean validItem(ItemStack itemStack) {
        if (!(itemStack.getItem() instanceof BlockItem)) return false;
        Block block = ((BlockItem) itemStack.getItem()).getBlock();
        if (blocksFilter.get() == ListMode.Blacklist && blocks.get().contains(block)) return false;
        return blocksFilter.get() != ListMode.Whitelist || blocks.get().contains(block);
    }

    private boolean isAimedAt(Vec3d point) {
        if (mc.player == null) return false;
        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = point.subtract(eye);
        if (dir.lengthSquared() < 1e-6) return false;
        dir = dir.normalize();

        double horizontal = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dir.y, horizontal));

        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff < (float) 3.0 && pitchDiff < (float) 3.0;
    }

    public enum ListMode { Whitelist, Blacklist }
    public enum Mode { Bridge, Flat }
}
