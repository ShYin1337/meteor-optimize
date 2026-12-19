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
import net.minecraft.entity.Entity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 自围 + 头顶封顶：
 *   - 自动识别碰撞箱占据的方块列，围住脚部层和头部层的水平 4 邻
 *   - 玩家水平占据的列在 footY+2（头顶正上方），如果该位置有支撑面
 *     （6 邻居中存在实心方块），也会作为放置目标 → 头顶被方块封顶
 *   - 玩家移动后新出现的空位自动填补
 */
public class SelfSurround extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ==================== 自围设置 ====================
    private final Setting<List<Item>> surroundBlocks = sgGeneral.add(new ItemListSetting.Builder()
        .name("surround-blocks").description("Blocks used for surrounding.")
        .defaultValue(Items.OBSIDIAN, Items.CRYING_OBSIDIAN)
        .build()
    );
    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay").description("Delay between surround placements (ticks).")
        .defaultValue(1).min(0).sliderMax(10).build()
    );
    private final Setting<Boolean> onlyOnGround = sgGeneral.add(new BoolSetting.Builder()
        .name("only-on-ground").description("Only surround when on ground.")
        .defaultValue(false).build()
    );

    // ==================== 通用 ====================
    private final Setting<Double> interactRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("interact-range").description("Maximum distance to interact with blocks.")
        .defaultValue(4.5).min(1).sliderMax(6).build()
    );
    private final Setting<Boolean> ignoreWalls = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-walls")
        .description("If enabled, use interactBlock directly to bypass client crosshairTarget check (real through-wall placement).")
        .defaultValue(false).build()
    );
    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back").description("Return to original hotbar slot after placements.")
        .defaultValue(true).build()
    );

    // ==================== 转头速度 ====================
    private final Setting<Double> turnSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("turn-speed")
        .description("Aim interpolation factor. 1.0 = instant, lower = slower/smoother.")
        .defaultValue(0.3)
        .min(0.01)
        .sliderRange(0.01, 1.0)
        .build()
    );

    // ==================== 状态 ====================
    private enum Stage {
        IDLE,
        SURROUND_ROTATING,
        SURROUND_HOLDING,
        FINISHING
    }

    private Stage stage = Stage.IDLE;
    private int timer = 0;
    private int prevSlot = -1;
    private boolean needSwapBack = false;

    private BlockPos surroundTarget;
    private BlockHitResult surroundHit;
    private int surroundTargetSlot = -1;
    private int surroundRotateTimer = 0;

    public SelfSurround() {
        super(Categories.Combat, "self-surround",
            "Surround yourself with blocks (including head-above if supported).");
    }

    // ==================== 生命周期 ====================
    @Override
    public void onActivate() {
        Aim.ensureSubscribed();
        reset();
        if (mc.player == null) return;

        if (findSurroundBlock() == null) {
            error("No surround blocks found.");
            toggle();
            return;
        }

        stage = Stage.SURROUND_ROTATING;
    }

    @Override
    public void onDeactivate() {
        swapBack();
        Aim.stopLooking();
        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        timer = 0;
        prevSlot = -1;
        needSwapBack = false;
        surroundTarget = null;
        surroundHit = null;
        surroundTargetSlot = -1;
        surroundRotateTimer = 0;
    }

    private void swapBack() {
        if (swapBack.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        needSwapBack = false;
        prevSlot = -1;
    }

    private void switchTo(int targetSlot) {
        if (mc.player == null) return;
        int cur = mc.player.getInventory().getSelectedSlot();
        if (prevSlot == -1) prevSlot = cur;
        needSwapBack = prevSlot != targetSlot;
        if (cur != targetSlot) {
            mc.player.getInventory().setSelectedSlot(targetSlot);
        }
    }

    // ==================== 转头速度 ====================
    private void aimAt(Vec3d point) {
        if (point == null) return;
        Aim.lookAt(point, turnSpeed.get().floatValue());
    }

    private int getTurnTimeout() {
        float speed = MathHelper.clamp(turnSpeed.get().floatValue(), 0.01f, 1.0f);
        return (int) Math.max(20, Math.min(300, 30 / speed));
    }

    // ==================== 统一放置 ====================
    /**
     * 无论 ignoreWalls 开关，都走 interactBlock + 手动 swing。
     * - ignoreWalls=false：hit 来自 world.raycast，已被遮挡过滤
     * - ignoreWalls=true ：hit 来自 Box.raycast，穿墙
     */
    private void doPlace(BlockHitResult hit) {
        if (mc.player == null || mc.interactionManager == null || hit == null) return;

        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    // ==================== Tick.Pre ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (stage == Stage.IDLE || stage == Stage.FINISHING) return;

        if (timer > 0) {
            timer--;
            return;
        }

        if (stage == Stage.SURROUND_ROTATING) {
            handleSurroundRotating();
        }
    }

    // ==================== Surround ====================
    private void handleSurroundRotating() {
        if(mc.player == null) return;
        if (onlyOnGround.get() && !mc.player.isOnGround()) {
            Aim.stopLooking();
            return;
        }

        Set<BlockPos> required = getRequiredPositions();
        if (required.isEmpty()) {
            Aim.stopLooking();
            return;
        }

        // 已有目标：校验 + 重算瞄准点
        if (surroundTarget != null) {
            surroundRotateTimer++;

            boolean stillValid = required.contains(surroundTarget) && isPlaceable(surroundTarget);

            if (stillValid) {
                BlockHitResult hit = Aim.findPlacementHit(
                    surroundTarget, interactRange.get(), ignoreWalls.get()
                );

                if (hit != null) {
                    surroundHit = hit;

                    // 提前放置判定：视线已指向支撑面 或 角度到位 或 超时
                    boolean canPlace = Aim.isLookingAtSupport(
                        hit.getBlockPos(), hit.getSide(),
                        interactRange.get(), ignoreWalls.get())
                        || isAimedAt(hit.getPos())
                        || surroundRotateTimer > getTurnTimeout();

                    if (canPlace) {
                        placeSurroundBlock();
                        return;
                    }
                    aimAt(hit.getPos());
                    return;
                }
            }

            // 目标失效，重选
            surroundTarget = null;
            surroundHit = null;
            surroundRotateTimer = 0;
        }

        // 选择新目标
        BlockPos next = findBestSurroundTarget(required);
        if (next == null) {
            Aim.stopLooking();
            return;
        }

        FindItemResult block = findSurroundBlock();
        if (block == null) {
            error("No surround blocks found, disabling.");
            toggle();
            return;
        }

        surroundTarget = next;
        surroundTargetSlot = block.slot();
        surroundRotateTimer = 0;

        if (surroundHit != null) {
            aimAt(surroundHit.getPos());
        }
    }

    private void placeSurroundBlock() {
        if (mc.player == null || surroundTarget == null
            || surroundTargetSlot < 0 || surroundHit == null) {
            stage = Stage.SURROUND_ROTATING;
            return;
        }

        switchTo(surroundTargetSlot);
        doPlace(surroundHit);
        stage = Stage.SURROUND_HOLDING;
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (stage == Stage.SURROUND_HOLDING) {
            swapBack();
            surroundTarget = null;
            surroundHit = null;
            surroundTargetSlot = -1;
            surroundRotateTimer = 0;
            stage = Stage.SURROUND_ROTATING;
            timer = placeDelay.get();
            return;
        }

        if (stage == Stage.FINISHING) {
            swapBack();
            toggle();
        }
    }

    // ==================== 自围位置计算 ====================
    private static final Direction[] HORIZONTAL = {
        Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    /**
     * 计算当前需要放置的所有位置：
     *   1. 玩家碰撞箱占据的方块列（水平 1-2 列），垂直 footY 和 footY+1 两层
     *   2. 对每个占据方块取水平 4 邻 → 得到"围边"集合（不含对角）
     *   3. 玩家水平占据的列在 footY+2（头顶正上方），如果该位置可放置且有支撑面 → 加入
     */
    private Set<BlockPos> getRequiredPositions() {
        Set<BlockPos> required = new HashSet<>();
        if (mc.player == null || mc.world == null) return required;

        Box box = mc.player.getBoundingBox();
        int minX = MathHelper.floor(box.minX + 1e-4);
        int maxX = MathHelper.floor(box.maxX - 1e-4);
        int minZ = MathHelper.floor(box.minZ + 1e-4);
        int maxZ = MathHelper.floor(box.maxZ - 1e-4);
        int footY = MathHelper.floor(box.minY + 1e-4);

        Set<BlockPos> occupied = new HashSet<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                occupied.add(new BlockPos(x, footY, z));
                occupied.add(new BlockPos(x, footY + 1, z));
            }
        }

        // 水平 4 邻（围边，不含对角）
        for (BlockPos pos : occupied) {
            for (Direction dir : HORIZONTAL) {
                BlockPos neighbor = pos.offset(dir);
                if (!occupied.contains(neighbor)) {
                    required.add(neighbor);
                }
            }
        }

        // 头顶封顶：玩家水平列在 footY+2 位置
        // 只在该位置可替换且有支撑面时才加入
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos headAbove = new BlockPos(x, footY + 2, z);
                if (mc.world.getBlockState(headAbove).isReplaceable() && hasSupport(headAbove)) {
                    required.add(headAbove);
                }
            }
        }

        return required;
    }

    /** 6 邻居中至少有一个实心（不可替换）方块 */
    private boolean hasSupport(BlockPos pos) {
        if (mc.world == null) return false;
        for (Direction dir : Direction.values()) {
            if (!mc.world.getBlockState(pos.offset(dir)).isReplaceable()) {
                return true;
            }
        }
        return false;
    }

    private BlockPos findBestSurroundTarget(Set<BlockPos> required) {
        if (mc.player == null || required.isEmpty()) return null;

        Vec3d playerPos = mc.player.getEntityPos();
        List<BlockPos> candidates = new ArrayList<>(required);
        candidates.sort(Comparator.comparingDouble(p -> p.toCenterPos().squaredDistanceTo(playerPos)));

        for (BlockPos pos : candidates) {
            if (!isPlaceable(pos)) continue;

            BlockHitResult hit = Aim.findPlacementHit(
                pos, interactRange.get(), ignoreWalls.get()
            );
            if (hit == null) continue;

            surroundHit = hit;
            return pos;
        }
        return null;
    }

    private boolean isPlaceable(BlockPos pos) {
        if (mc.player == null) return false;
        return isPlaceable(pos, mc.player.getEyePos());
    }

    private boolean isPlaceable(BlockPos pos, Vec3d eye) {
        if (mc.world == null || mc.player == null) return false;

        if (eye.distanceTo(pos.toCenterPos()) > interactRange.get()) return false;

        BlockState state = mc.world.getBlockState(pos);
        if (!state.isReplaceable()) return false;

        Box box = new Box(pos);
        // ★ 忽略可被挤开的实体（掉落物、经验球），它们不阻止方块放置
        List<Entity> blockingEntities = mc.world.getOtherEntities(mc.player, box, entity ->
            !(entity instanceof ItemEntity) && !(entity instanceof ExperienceOrbEntity)
        );
        if (!blockingEntities.isEmpty()) return false;

        for (Direction dir : Direction.values()) {
            if (!mc.world.getBlockState(pos.offset(dir)).isReplaceable()) {
                return true;
            }
        }
        return false;
    }

    // ==================== 朝向判定 ====================
    private boolean isAimedAt(Vec3d point) {
        if (mc.player == null || point == null) return false;

        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = point.subtract(eye);
        if (dir.lengthSquared() < 1e-6) return false;
        dir = dir.normalize();

        double horiz = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dir.y, horiz));

        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff < (float) 3.0 && pitchDiff < (float) 3.0;
    }

    // ==================== 物品查找 ====================
    private FindItemResult findSurroundBlock() {
        for (Item item : surroundBlocks.get()) {
            FindItemResult result = InvUtils.findInHotbar(item);
            if (result.found()) return result;
        }
        return null;
    }
}
