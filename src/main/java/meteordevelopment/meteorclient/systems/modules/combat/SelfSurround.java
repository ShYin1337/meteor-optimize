/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.events.meteor.MouseScrollEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.movement.GrimLagBack;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ButtonBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerInputC2SPacket;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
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
    private final Setting<Boolean> sneakOnInteractable = sgGeneral.add(new BoolSetting.Builder()
        .name("sneak-on-interactable")
        .description("Briefly sneak before placing on interactable blocks (chests, ender chests, etc.) to avoid opening GUI.")
        .defaultValue(true)
        .build()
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

    private boolean guiInteractedThisTick = false;

    /** 我们自己调用 swingHand 后的宽限 tick 数，用于区分自己的 swing 与外部攻击 swing */
    private int selfSwingTicks = 0;

    /** ★ 新增：用于追踪玩家主动跳跃，以及脚底紧急修复状态 */
    private int jumpCooldownTicks = 0;
    private boolean emergencyFixingFeet = false;
    private int emergencyFixTimer = 0;
    private static final int MAX_EMERGENCY_TICKS = 16;

    public SelfSurround() {
        super(Categories.Combat, "self-surround",
            "Surround yourself with blocks (including foot/head if supported).");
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
        // 确保关闭时解除 GrimLagBack
        GrimLagBack grimLagBack = Modules.get().get(GrimLagBack.class);
        if (grimLagBack != null && grimLagBack.isActive()) {
            grimLagBack.toggle();
        }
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
        guiInteractedThisTick = false;
        selfSwingTicks = 0;
        jumpCooldownTicks = 0;
        emergencyFixingFeet = false;
        emergencyFixTimer = 0;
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

    // ==================== 鼠标事件订阅 ====================
    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (mc.currentScreen != null) {
            guiInteractedThisTick = true;
        }
    }

    @EventHandler
    private void onMouseScroll(MouseScrollEvent event) {
        if (mc.currentScreen != null) {
            guiInteractedThisTick = true;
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

    // ==================== 潜行放置可交互方块 ====================
    private boolean isInteractable(BlockPos pos) {
        if (mc.world == null) return false;
        BlockState state = mc.world.getBlockState(pos);

        if (state.hasBlockEntity()) return true;

        return state.isIn(BlockTags.ANVIL)
            || state.isIn(BlockTags.BEDS)
            || state.isIn(BlockTags.SHULKER_BOXES)
            || state.isOf(Blocks.CRAFTING_TABLE)
            || state.isOf(Blocks.CARTOGRAPHY_TABLE)
            || state.isOf(Blocks.LOOM)
            || state.isOf(Blocks.STONECUTTER)
            || state.isOf(Blocks.SMITHING_TABLE)
            || state.isOf(Blocks.GRINDSTONE)
            || state.isOf(Blocks.LECTERN)
            || state.isOf(Blocks.BELL)
            || state.isOf(Blocks.JUKEBOX)
            || state.isOf(Blocks.NOTE_BLOCK)
            || state.isOf(Blocks.DAYLIGHT_DETECTOR)
            || state.isOf(Blocks.REPEATER)
            || state.isOf(Blocks.COMPARATOR)
            || state.isOf(Blocks.LEVER)
            || state.getBlock() instanceof ButtonBlock;
    }

    /**
     * 1.21.11：mc.player.input 是 Input 类型，真正的 PlayerInput 是它的字段。
     * PlayerInputC2SPacket 直接接收 PlayerInput 对象。
     */
    private void sendSneakingPacket(boolean sneaking) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        PlayerInput current = mc.player.input.playerInput;
        PlayerInput newInput = new PlayerInput(
            current.forward(),
            current.backward(),
            current.left(),
            current.right(),
            current.jump(),
            sneaking,
            current.sprint()
        );

        mc.getNetworkHandler().sendPacket(new PlayerInputC2SPacket(newInput));
    }

    // ==================== 统一放置 ====================
    private void doPlace(BlockHitResult hit) {
        if (mc.player == null || mc.interactionManager == null || hit == null) return;

        boolean needSneak = sneakOnInteractable.get()
            && isInteractable(hit.getBlockPos())
            && !mc.player.isSneaking();

        if (needSneak) {
            sendSneakingPacket(true);
        }

        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);

        // ★ 标记：这是我们自己触发的 swing，接下来 4 tick 内忽略 handSwinging 攻击检测
        selfSwingTicks = 4;

        if (needSneak) {
            sendSneakingPacket(false);
        }
    }

    // ==================== Tick.Pre ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (stage == Stage.IDLE || stage == Stage.FINISHING) return;

        // ★ 新增：检测主动跳跃与脚底被破坏的情况，并管理 GrimLagBack
        checkFeetStatus();

        // 挖掘中不放置
        if (mc.interactionManager != null && mc.interactionManager.isBreakingBlock()) return;
        // 原版攻击中不放置
        if (mc.options.attackKey.isPressed()) return;
        // 外部攻击检测：消耗自己的 swing 宽限期后再看 handSwinging
        if (selfSwingTicks > 0) {
            selfSwingTicks--;
        } else if (mc.player.handSwinging) {
            return;
        }
        // 使用物品中不放置
        if (mc.player.isUsingItem()) return;
        // GUI 点击的 tick 不放置
        if (guiInteractedThisTick) {
            guiInteractedThisTick = false;
            return;
        }

        if (timer > 0) {
            timer--;
            return;
        }

        if (stage == Stage.SURROUND_ROTATING) {
            handleSurroundRotating();
        }
    }

    // ==================== 脚底状态检测与 GrimLagBack 管理 ====================
    private void checkFeetStatus() {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        // 1. 处理主动跳跃冷却 (16 ticks)
        if (mc.options.jumpKey.isPressed()) {
            jumpCooldownTicks = 16;
        } else if (jumpCooldownTicks > 0) {
            jumpCooldownTicks--;
        }

        // 2. 检测脚下是否变成了空气方块
        BlockPos footPos = mc.player.getBlockPos().down();
        BlockState footState = mc.world.getBlockState(footPos);
        boolean isFootAir = footState.isReplaceable() || footState.isAir();

        GrimLagBack grimLagBack = Modules.get().get(GrimLagBack.class);

        if (isFootAir) {
            // 如果是主动跳跃冷却期内，不触发紧急修复
            if (jumpCooldownTicks > 0) {
                emergencyFixingFeet = false;
                return;
            }

            // ★ 检查是否有任何移动输入 (前后左右跳跃潜行)
            PlayerInput input = mc.player.input.playerInput;
            boolean hasMovementInput = input.forward() || input.backward() || input.left() || input.right() || input.jump() || input.sneak();

            // ★ 没有移动输入，开启 GrimLagBack
            if (!hasMovementInput) {
                if (grimLagBack != null && !grimLagBack.isActive()) {
                    grimLagBack.toggle();
                }
                emergencyFixingFeet = true;
                emergencyFixTimer++;
            }

            // ★ 如果超过 16 tick 还没补好，强制恢复移动包（关闭 GrimLagBack）
            if (emergencyFixTimer > MAX_EMERGENCY_TICKS) {
                if (grimLagBack != null && grimLagBack.isActive()) {
                    grimLagBack.toggle();
                }
                emergencyFixingFeet = false; // 放弃紧急修复状态，恢复正常逻辑
            }
        } else {
            // ★ 脚下方块补充回来了，关闭 GrimLagBack，恢复发送移动包
            if (grimLagBack != null && grimLagBack.isActive()) {
                grimLagBack.toggle();
            }
            emergencyFixingFeet = false;
            emergencyFixTimer = 0;
        }
    }

    // ==================== Surround ====================
    private void handleSurroundRotating() {
        if (mc.player == null) return;
        if (onlyOnGround.get() && !mc.player.isOnGround() && !emergencyFixingFeet) {
            Aim.stopLooking();
            return;
        }

        Set<BlockPos> required = getRequiredPositions();
        if (required.isEmpty()) {
            Aim.stopLooking();
            return;
        }

        if (surroundTarget != null) {
            surroundRotateTimer++;

            boolean stillValid = required.contains(surroundTarget) && isPlaceable(surroundTarget);

            // 如果原本的目标失效了，检查它是否变成了支撑方块（即它周围是否还有需要放置且没有支撑的目标）
            if (!stillValid && !required.contains(surroundTarget)) {
                for (Direction dir : Direction.values()) {
                    BlockPos neighbor = surroundTarget.offset(dir);
                    if (required.contains(neighbor) && !hasSupport(neighbor) && isPlaceable(neighbor)) {
                        stillValid = true;
                        break;
                    }
                }
            }

            // ★ 紧急修复打断：如果正在紧急修复脚下，且当前目标不是脚下，立刻放弃当前目标
            if (emergencyFixingFeet && !surroundTarget.equals(mc.player.getBlockPos().down())) {
                stillValid = false;
            }

            if (stillValid) {
                BlockHitResult hit = Aim.findPlacementHit(
                    surroundTarget, interactRange.get(), ignoreWalls.get()
                );

                if (hit != null) {
                    surroundHit = hit;

                    boolean canPlace = Aim.isLookingAtSupport(
                        hit.getBlockPos(), hit.getSide(),
                        interactRange.get(), ignoreWalls.get())
                        || isAimedAt(hit.getPos())
                        || surroundRotateTimer > getTurnTimeout();

                    // ★ 紧急修复时无视转头超时，只要瞄准就立刻放
                    if (emergencyFixingFeet) {
                        canPlace = isAimedAt(hit.getPos()) || Aim.isLookingAtSupport(
                            hit.getBlockPos(), hit.getSide(),
                            interactRange.get(), ignoreWalls.get());
                    }

                    if (canPlace) {
                        placeSurroundBlock();
                        return;
                    }
                    aimAt(hit.getPos());
                    return;
                }
            }

            surroundTarget = null;
            surroundHit = null;
            surroundRotateTimer = 0;
        }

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
            // ★ 紧急修复时强制无延迟放置
            timer = emergencyFixingFeet ? 0 : placeDelay.get();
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

        for (BlockPos pos : occupied) {
            for (Direction dir : HORIZONTAL) {
                BlockPos neighbor = pos.offset(dir);
                if (!occupied.contains(neighbor)) {
                    required.add(neighbor);
                }
            }
        }

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos foot = new BlockPos(x, footY - 1, z);
                if (mc.world.getBlockState(foot).isReplaceable() && hasSupport(foot)) {
                    required.add(foot);
                }
            }
        }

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

    private boolean hasSupport(BlockPos pos) {
        if (mc.world == null) return false;
        for (Direction dir : Direction.values()) {
            if (!mc.world.getBlockState(pos.offset(dir)).isReplaceable()) {
                return true;
            }
        }
        return false;
    }

    /**
     * ★ 核心修改：寻找最佳放置目标，包含寻找支撑方块的逻辑。
     * 如果目标位置没有支撑面，会尝试在它周围的6个方向寻找可以放置的支撑方块。
     * 只要找到一个支撑方块，就会立即返回它，取消其他搜索。
     */
    private BlockPos findBestSurroundTarget(Set<BlockPos> required) {
        if (mc.player == null || required.isEmpty()) return null;

        // 获取玩家自身占据的所有方块位置，防止把支撑方块放在玩家体内
        Set<BlockPos> playerOccupied = new HashSet<>();
        Box pBox = mc.player.getBoundingBox();
        int pMinX = MathHelper.floor(pBox.minX + 1e-4);
        int pMaxX = MathHelper.floor(pBox.maxX - 1e-4);
        int pMinZ = MathHelper.floor(pBox.minZ + 1e-4);
        int pMaxZ = MathHelper.floor(pBox.maxZ - 1e-4);
        int pFootY = MathHelper.floor(pBox.minY + 1e-4);
        for (int x = pMinX; x <= pMaxX; x++) {
            for (int z = pMinZ; z <= pMaxZ; z++) {
                playerOccupied.add(new BlockPos(x, pFootY, z));
                playerOccupied.add(new BlockPos(x, pFootY + 1, z));
            }
        }

        Vec3d playerPos = mc.player.getEntityPos();
        List<BlockPos> candidates = new ArrayList<>(required);
        candidates.sort(Comparator.comparingDouble(p -> p.toCenterPos().squaredDistanceTo(playerPos)));

        // ★ 紧急修复最高优先级：如果脚下需要修复，直接返回脚下方块
        if (emergencyFixingFeet) {
            BlockPos footPos = mc.player.getBlockPos().down();
            if (candidates.contains(footPos)) {
                // 尝试找到脚下方块的放置点
                BlockHitResult hit = Aim.findPlacementHit(footPos, interactRange.get(), ignoreWalls.get());
                if (hit != null) {
                    surroundHit = hit;
                    return footPos;
                }
            }
        }

        for (BlockPos pos : candidates) {
            if (!isPlaceable(pos)) continue;

            // 1. 优先尝试直接放置（如果它本身有支撑面）
            if (hasSupport(pos)) {
                BlockHitResult hit = Aim.findPlacementHit(pos, interactRange.get(), ignoreWalls.get());
                if (hit != null) {
                    surroundHit = hit;
                    return pos;
                }
            }

            // 2. 如果没有支撑面，尝试在周围6个方向放置支撑方块
            for (Direction dir : Direction.values()) {
                BlockPos supportPos = pos.offset(dir);

                // 支撑方块不能是玩家自身占据的位置（防止把方块塞进玩家身体里）
                if (playerOccupied.contains(supportPos)) continue;

                // 支撑方块不能是已经需要放置的位置（避免互相依赖）
                if (required.contains(supportPos)) continue;

                // 支撑方块必须是可放置的，并且它自己要有支撑面（不能也是悬空的）
                if (isPlaceable(supportPos) && hasSupport(supportPos)) {
                    BlockHitResult supportHit = Aim.findPlacementHit(supportPos, interactRange.get(), ignoreWalls.get());
                    if (supportHit != null) {
                        // 找到了一个可放置的支撑方块！立即返回它，取消其他尝试
                        surroundHit = supportHit;
                        return supportPos;
                    }
                }
            }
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
        List<Entity> blockingEntities = mc.world.getOtherEntities(mc.player, box, entity ->
            !(entity instanceof ItemEntity) && !(entity instanceof ExperienceOrbEntity)
        );
        if (!blockingEntities.isEmpty()) return false;

        // 这里只检查是否可替换和距离，不强制要求有支撑面，因为支撑面的问题在 findBestSurroundTarget 中处理了
        return true;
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
