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

    // ==================== Surround ====================
    private void handleSurroundRotating() {
        if (mc.player == null) return;
        if (onlyOnGround.get() && !mc.player.isOnGround()) {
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
