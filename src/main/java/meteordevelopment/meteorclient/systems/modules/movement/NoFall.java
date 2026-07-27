/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.movement;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.PlayerMoveC2SPacketAccessor;
import meteordevelopment.meteorclient.mixininterface.IPlayerMoveC2SPacket;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

public class NoFall extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("The way you are saved from fall damage.")
        .defaultValue(Mode.Vanilla)
        .build()
    );

    private final Setting<Integer> rotationSpeed = sgGeneral.add(new IntSetting.Builder()
        .name("Rotation-speed")
        .description("What should we set the rotation speed to?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(3)
        .min(1)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> minFallDistance = sgGeneral.add(new IntSetting.Builder()
        .name("Min-fall-distance")
        .description("How should we set the min execution distance?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(3)
        .min(3)
        .sliderMax(8)
        .build()
    );

    private final Setting<Boolean> onlyLooking = sgGeneral.add(new BoolSetting.Builder()
        .name("Waiting-rotate")
        .description("Should we wait for the rotate to finish turning before performing the operation?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> disabled = sgGeneral.add(new BoolSetting.Builder()
        .name("Disabled")
        .description("Should we close this after finishing the operation?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to the original hotbar slot after the operation.")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> pauseOnMace = sgGeneral.add(new BoolSetting.Builder()
        .name("pause-on-mace")
        .visible(() -> mode.get() == Mode.Packet)
        .description("Pauses NoFall when using a mace.")
        .defaultValue(true)
        .build()
    );

    // Place 模式用
    private boolean prePathManagerNoFall;

    // Vanilla 落地水状态机
    private enum VanillaState {
        IDLE,
        AIMING,
        EXECUTING,
        DONE
    }

    private VanillaState vanillaState = VanillaState.IDLE;
    private float vanillaOriginalYaw;
    private float vanillaOriginalPitch;
    private int vanillaPrevSlot;
    private BlockPos vanillaTargetPos;    // 放水目标位置（仅用于放水）
    private boolean aimingReady;

    private static final double AIM_DISTANCE = 8.0;
    private static final double CLICK_DISTANCE = 4.5;
    private static final int WATER_SEARCH_RADIUS = 5; // 搜索最近水源的半径

    public NoFall() {
        super(Categories.Movement, "no-fall", "Attempts to prevent you from taking fall damage.");
    }

    @Override
    public void onActivate() {

        if (mode.get() == Mode.Packet) PathManagers.get().getSettings().getNoFall().set(true);
        vanillaState = VanillaState.IDLE;
        vanillaTargetPos = null;
        aimingReady = false;
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (mc.player == null) return;
        if (pauseOnMace.get() && mc.player.getMainHandStack().getItem() instanceof MaceItem) return;
        if (mc.player.getAbilities().creativeMode
            || !(event.packet instanceof PlayerMoveC2SPacket)
            || mode.get() != Mode.Packet
            || ((IPlayerMoveC2SPacket) event.packet).meteor$getTag() == 1337) return;

        if (!Modules.get().isActive(Flight.class)) {
            if (mc.player.isGliding()) return;
            if (mc.player.getVelocity().y > -0.5) return;
            ((PlayerMoveC2SPacketAccessor) event.packet).meteor$setOnGround(true);
        } else {
            ((PlayerMoveC2SPacketAccessor) event.packet).meteor$setOnGround(true);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (!Utils.canUpdate()) return;

        if (mc.player.getAbilities().creativeMode) return;
        if (pauseOnMace.get() && mc.player.getMainHandStack().getItem() instanceof MaceItem) return;

        // 落地重置
        if (mc.player.isOnGround() || mc.player.fallDistance <= 0.5f) {
            if (vanillaState == VanillaState.AIMING || vanillaState == VanillaState.DONE ||
                (vanillaState == VanillaState.EXECUTING && mc.player.isOnGround())) {

                if (vanillaState == VanillaState.AIMING && vanillaPrevSlot >= 0 && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                    if (swapBack.get()) {
                        mc.player.getInventory().setSelectedSlot(vanillaPrevSlot);
                    }
                }
                vanillaState = VanillaState.IDLE;
                vanillaTargetPos = null;
                aimingReady = false;
            }
        }

        // ===================== Vanilla 模式 =====================
        else if (mode.get() == Mode.Vanilla) {
            if (mc.player.isOnGround() || mc.player.fallDistance <= 0.5f) return;
            if (mc.player.getAbilities().flying || mc.player.isGliding() || EntityUtils.isAboveWater(mc.player) || mc.currentScreen != null) return;
            if (mc.player.getVelocity().y >= 0) return;

            long duration = Math.max(1, (11 - rotationSpeed.get()) * 20L);

            // IDLE
            if (vanillaState == VanillaState.IDLE) {
                if (mc.player.fallDistance <= minFallDistance.get()) return;

                Vec3d start = mc.player.getEntityPos();
                Vec3d end = start.subtract(0, 16, 0);
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    start, end,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    mc.player
                ));

                if (hit.getType() != HitResult.Type.BLOCK) return;
                double distToGround = start.y - hit.getPos().y;
                if (distToGround <= 0 || distToGround >= AIM_DISTANCE) return;

                FindItemResult waterBucket = InvUtils.findInHotbar(Items.WATER_BUCKET);
                if (!waterBucket.found()) return;

                vanillaOriginalYaw = mc.player.getYaw();
                vanillaOriginalPitch = mc.player.getPitch();
                vanillaPrevSlot = mc.player.getInventory().getSelectedSlot();
                vanillaTargetPos = hit.getBlockPos().up();  // 记录放水位置

                mc.player.getInventory().setSelectedSlot(waterBucket.slot());

                aimingReady = false;
                Rotations.rotate(
                    Rotations.getYaw(vanillaTargetPos),
                    Rotations.getPitch(vanillaTargetPos),
                    80, true, duration,
                    () -> aimingReady = true
                );

                vanillaState = VanillaState.AIMING;
            }

            // AIMING
            else if (vanillaState == VanillaState.AIMING) {
                if (mc.player.isOnGround() || mc.player.fallDistance <= 1.5f) {
                    if (swapBack.get() && vanillaPrevSlot >= 0 && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                        mc.player.getInventory().setSelectedSlot(vanillaPrevSlot);
                    }
                    vanillaState = VanillaState.IDLE;
                    vanillaTargetPos = null;
                    aimingReady = false;
                    return;
                }

                if (onlyLooking.get() && !aimingReady) return;

                if (mc.crosshairTarget instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK) {
                    Vec3d eyes = mc.player.getCameraPosVec(1.0F);
                    double dist = eyes.distanceTo(blockHit.getPos());
                    if (dist <= CLICK_DISTANCE) {
                        vanillaState = VanillaState.EXECUTING;

                        // 放水
                        mc.options.useKey.setPressed(true);
                        new Thread(() -> {
                            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                            mc.options.useKey.setPressed(false);
                            // 放水完成，开始收水流程
                            mc.execute(() -> attemptRetrieve(duration));
                        }).start();
                    }
                }
            }
        }
    }

    /**
     * 寻找离玩家最近的水源方块，用于动态收水
     */
    private BlockPos findNearestWater() {
        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos nearest = null;
        double nearestDist = Double.MAX_VALUE;
        Vec3d playerVec = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());

        for (int dx = -WATER_SEARCH_RADIUS; dx <= WATER_SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {  // 垂直范围小，水源一般在脚底或稍低
                for (int dz = -WATER_SEARCH_RADIUS; dz <= WATER_SEARCH_RADIUS; dz++) {
                    BlockPos pos = playerPos.add(dx, dy, dz);
                    if (mc.world.getBlockState(pos).getBlock() == Blocks.WATER) {
                        double dist = playerVec.squaredDistanceTo(Vec3d.ofCenter(pos));
                        if (dist < nearestDist) {
                            nearestDist = dist;
                            nearest = pos;
                        }
                    }
                }
            }
        }
        return nearest;
    }

    /**
     * 尝试收水：动态定位最近水源 → 瞄准 → 右键收水 → 检查是否成功 → 失败重试
     */
    private void attemptRetrieve(long duration) {
        // 动态查找最近水源
        BlockPos currentWater = findNearestWater();

        // 找不到水源，放弃收水，直接转回视角，并根据swapBack决定是否恢复槽位
        if (currentWater == null) {
            if (swapBack.get() && vanillaPrevSlot >= 0 && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                mc.player.getInventory().setSelectedSlot(vanillaPrevSlot);
            }
            Rotations.rotate(vanillaOriginalYaw, vanillaOriginalPitch, (int) rotationSpeed.get().longValue(), false, duration, null);
            vanillaState = VanillaState.DONE;
            vanillaTargetPos = null;
            aimingReady = false;
            return;
        }

        // 瞄准找到的水源
        Rotations.rotate(
            Rotations.getYaw(currentWater),
            Rotations.getPitch(currentWater),
            80, false, duration,
            () -> {
                // 执行收水动作
                mc.options.useKey.setPressed(true);
                new Thread(() -> {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    mc.options.useKey.setPressed(false);

                    // 恢复原始槽位（受swapBack控制）
                    if (swapBack.get() && vanillaPrevSlot >= 0 && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                        mc.player.getInventory().setSelectedSlot(vanillaPrevSlot);
                    }
                    Rotations.rotate(vanillaOriginalYaw, vanillaOriginalPitch, (int) rotationSpeed.get().longValue(), false, duration, null);
                    vanillaState = VanillaState.DONE;
                    vanillaTargetPos = null;
                    aimingReady = false;
                }).start();

                // Disable module after executing
                if (disabled.get()) {
                    this.toggle();
                }
            }
        );
    }

    public enum Mode {
        Packet,
        Vanilla
    }
}
