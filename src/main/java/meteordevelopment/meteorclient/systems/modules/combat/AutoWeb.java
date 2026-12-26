/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.render.BreakIndicators;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.SurroundUtils;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AutoWeb - 在目标玩家碰撞箱位置自动放置蜘蛛网（粘住减速）。
 * 两个独立的模式开关（互不干扰）：
 *   - double-layer（Y 轴）：true = 脚+头两层，false = 脚部单层
 *   - surround（XZ 轴）：true = 覆盖整个碰撞箱 XZ 范围，false = 只放碰撞箱中心方块位置
 * 其他功能：
 *   - max-web：候选位置被蜘蛛网覆盖的格数达到 maxWeb 后停止对该目标放置
 *   - ignore-walls：开关
 *   - 转头放置：与 SelfSurround 同款（Aim.lookAt + interactBlock）
 * 行为冲突保护：
 *   - isBreakingBlock / attackKey / isUsingItem / useKey 挡住，下一 tick 立即恢复
 */
@SuppressWarnings({"unused", "BooleanMethodIsAlwaysInverted"})
public class AutoWeb extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTarget = settings.createGroup("Target");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // ==================== General ====================
    private final Setting<Double> interactRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("interact-range").description("Maximum distance to place webs.")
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
    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Swap back to original hotbar slot after placing.")
        .defaultValue(true).build()
    );

    // ==================== Target ====================
    private final Setting<Double> targetRange = sgTarget.add(new DoubleSetting.Builder()
        .name("target-range").description("Search range for target players.")
        .defaultValue(8.0).min(1).sliderMax(15).build()
    );
    private final Setting<Boolean> doubleLayer = sgTarget.add(new BoolSetting.Builder()
        .name("double-layer")
        .description("Y axis: true = feet + head (2 layers), false = feet only (1 layer).")
        .defaultValue(true)
        .build()
    );
    private final Setting<Boolean> surround = sgTarget.add(new BoolSetting.Builder()
        .name("surround")
        .description("XZ axis: true = full collision box XZ area, false = collision box center only.")
        .defaultValue(false)
        .build()
    );
    private final Setting<Integer> maxWeb = sgTarget.add(new IntSetting.Builder()
        .name("max-web")
        .description("Skip target once its candidate positions are covered by N cobwebs.")
        .defaultValue(3).min(1).sliderMax(10).build()
    );

    // ==================== Render ====================
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render").description("Render placed position.")
        .defaultValue(true).build()
    );
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode").description("Shape mode.")
        .defaultValue(ShapeMode.Both).visible(render::get).build()
    );
    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color").description("Side color.")
        .defaultValue(new SettingColor(255, 255, 255, 30)).visible(render::get).build()
    );
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color").description("Line color.")
        .defaultValue(new SettingColor(255, 255, 255, 180)).visible(render::get).build()
    );

    // ==================== 状态 ====================
    private enum Stage { IDLE, SCANNING, ROTATING, PLACING, HOLDING }
    private Stage stage = Stage.IDLE;

    private Entity currentTarget;
    private BlockPos targetPos;
    private BlockHitResult targetHit;
    private int prevSlot = -1;
    private boolean needSwapBack = false;
    private int delayTimer = 0;

    // ==================== per-tick 缓存 ====================
    private final Map<BlockPos, BlockHitResult> hitCache = new HashMap<>();
    private int cacheTick = -1;

    public AutoWeb() {
        super(Categories.Combat, "auto-web", "Automatically places cobwebs at target players.");
    }

    // ==================== 生命周期 ====================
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
        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        currentTarget = null;
        targetPos = null;
        targetHit = null;
        prevSlot = -1;
        needSwapBack = false;
        delayTimer = 0;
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

    // ==================== per-tick 缓存 ====================
    private void ensureCacheFresh() {
        if (mc.player == null) return;
        int tick = mc.player.age;
        if (tick != cacheTick) {
            hitCache.clear();
            cacheTick = tick;
        }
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

        // 行为冲突保护（与 SelfSurround 同款）
        if (mc.interactionManager != null && mc.interactionManager.isBreakingBlock()) return;
        if (mc.options.attackKey.isPressed()) return;
        if (mc.player.isUsingItem()) return;
        if (mc.options.useKey.isPressed()) return;

        if (delayTimer > 0) { delayTimer--; return; }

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
            currentTarget = null;
            targetPos = null;
            targetHit = null;
            stage = Stage.SCANNING;
            delayTimer = placeDelay.get();
        }
    }

    // ==================== 阶段处理 ====================
    private void handleScanning() {
        if (mc.player == null) return;

        FindItemResult web = findWeb();
        if (!web.found()) {
            Aim.stopLooking();
            return;
        }

        Entity target = findTarget();
        if (target == null) {
            Aim.stopLooking();
            return;
        }

        List<BlockPos> candidates = getCandidates(target);

        // maxWeb 检查：候选位置已被 N 格蜘蛛网覆盖 → 跳过
        if (countWebsInCandidates(candidates) >= maxWeb.get()) {
            Aim.stopLooking();
            return;
        }

        BlockPos bestPos = null;
        BlockHitResult bestHit = null;
        double bestAimDist = Double.MAX_VALUE;

        for (BlockPos pos : candidates) {
            if (!isPlaceable(pos, target)) continue;
            BlockHitResult hit = findPlacementHitCached(pos);
            if (hit == null) continue;

            double aimDist = mc.player.getEyePos().distanceTo(hit.getPos());
            if (aimDist < bestAimDist) {
                bestAimDist = aimDist;
                bestPos = pos;
                bestHit = hit;
            }
        }

        if (bestPos == null) {
            Aim.stopLooking();
            return;
        }

        currentTarget = target;
        targetPos = bestPos;
        targetHit = bestHit;
        Aim.lookAt(bestHit.getPos(), turnSpeed.get().floatValue());
        stage = Stage.ROTATING;
    }

    private void handleRotating() {
        if (targetPos == null || targetHit == null || currentTarget == null) {
            stage = Stage.SCANNING;
            return;
        }
        if (!currentTarget.isAlive()) { stage = Stage.SCANNING; return; }
        if (!isPlaceable(targetPos, currentTarget)) { stage = Stage.SCANNING; return; }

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
        if (targetPos == null || targetHit == null || currentTarget == null) {
            stage = Stage.SCANNING;
            return;
        }
        if (!isPlaceable(targetPos, currentTarget)) { stage = Stage.SCANNING; return; }

        FindItemResult web = findWeb();
        if (!web.found()) { stage = Stage.SCANNING; return; }

        switchTo(web.slot());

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

    // ==================== 目标查找 ====================
    private Entity findTarget() {
        if (mc.world == null || mc.player == null) return null;

        double rangeSq = targetRange.get() * targetRange.get();
        Entity best = null;
        double bestDistSq = rangeSq;

        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player) continue;
            if (!(e instanceof PlayerEntity player)) continue;
            if (!player.isAlive()) continue;
            if (Friends.get().isFriend(player)) continue;

            double distSq = mc.player.squaredDistanceTo(e);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = e;
            }
        }
        return best;
    }

    // ==================== 候选位置 ====================
    /**
     * 基于目标当前碰撞箱得到候选放置方块。两个开关独立控制：
     *   double-layer（Y 轴）：
     *     true  → minY..maxY（脚+头两层）
     *     false → 只有 minY（脚部单层）
     *   surround（XZ 轴）：
     *     true  → minX..maxX × minZ..maxZ（覆盖整个碰撞箱 XZ）
     *     false → 只有碰撞箱中心方块位置（单点 XZ）
     */
    private List<BlockPos> getCandidates(Entity target) {
        List<BlockPos> list = new ArrayList<>();
        if (target == null || mc.world == null) return list;

        Box box = target.getBoundingBox();

        int minY = MathHelper.floor(box.minY + 1e-4);
        int maxY = MathHelper.floor(box.maxY - 1e-4);
        int topY = doubleLayer.get() ? maxY : minY;

        if (surround.get()) {
            // XZ 覆盖整个碰撞箱
            int minX = MathHelper.floor(box.minX + 1e-4);
            int maxX = MathHelper.floor(box.maxX - 1e-4);
            int minZ = MathHelper.floor(box.minZ + 1e-4);
            int maxZ = MathHelper.floor(box.maxZ - 1e-4);

            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= topY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        list.add(new BlockPos(x, y, z));
                    }
                }
            }
        } else {
            // XZ 中心单点（碰撞箱中心）
            double cx = (box.minX + box.maxX) * 0.5;
            double cz = (box.minZ + box.maxZ) * 0.5;
            int centerX = MathHelper.floor(cx);
            int centerZ = MathHelper.floor(cz);

            for (int y = minY; y <= topY; y++) {
                list.add(new BlockPos(centerX, y, centerZ));
            }
        }

        return list;
    }

    // ==================== maxWeb 检查 ====================
    private int countWebsInCandidates(List<BlockPos> positions) {
        if (mc.world == null) return 0;
        int count = 0;
        for (BlockPos pos : positions) {
            if (mc.world.getBlockState(pos).isOf(Blocks.COBWEB)) count++;
        }
        return count;
    }

    // ==================== 放置判定 ====================
    private boolean isPlaceable(BlockPos pos, Entity target) {
        if (mc.world == null || mc.player == null) return false;

        BreakIndicators bi = Modules.get().get(BreakIndicators.class);
        if (bi != null && bi.isInstant(pos)) return false;

        // AABB 最近点距离（原版语义）
        if (SurroundUtils.isWithinReach(mc.player.getEyePos(), pos, interactRange.get())) return false;

        BlockState state = mc.world.getBlockState(pos);
        if (!state.isReplaceable()) return false;

        Box box = new Box(pos);
        List<Entity> blockers = mc.world.getOtherEntities(mc.player, box, entity ->
            entity != target && SurroundUtils.isHardEntity(entity));
        return blockers.isEmpty();
    }

    // ==================== 辅助 ====================
    private FindItemResult findWeb() {
        return InvUtils.findInHotbar(this::isWebItem);
    }

    private boolean isWebItem(ItemStack stack) {
        return stack.getItem() == Items.COBWEB;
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
}
