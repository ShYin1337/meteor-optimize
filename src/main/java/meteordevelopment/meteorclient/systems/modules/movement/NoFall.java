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
import meteordevelopment.meteorclient.utils.player.Aim;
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
    private int vanillaPrevSlot = -1;
    private BlockPos vanillaTargetPos;
    private boolean aimingReady;

    private static final double AIM_DISTANCE = 8.0;
    private static final double CLICK_DISTANCE = 4.5;
    private static final int WATER_SEARCH_RADIUS = 5;

    public NoFall() {
        super(Categories.Movement, "no-fall", "Attempts to prevent you from taking fall damage.");
    }

    @Override
    public void onActivate() {
        if (mode.get() == Mode.Packet && PathManagers.get() != null && PathManagers.get().getSettings() != null) {
            PathManagers.get().getSettings().getNoFall().set(true);
        }
        vanillaState = VanillaState.IDLE;
        vanillaTargetPos = null;
        aimingReady = false;
        vanillaPrevSlot = -1;
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        if (mc.options != null) mc.options.useKey.setPressed(false);
    }

    /**
     * Safely switches the hotbar slot.
     * PlayerInventory#setSelectedSlot only accepts 0..8; any other value
     * throws IllegalArgumentException and crashes the game.
     */
    private void safeSetSelectedSlot(int slot) {
        if (mc.player == null) return;
        if (slot < 0 || slot > 8) return;
        mc.player.getInventory().setSelectedSlot(slot);
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (mc.player == null || mc.world == null) return;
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
        if (mc.player == null || mc.world == null || mc.options == null) return;
        if (!Utils.canUpdate()) return;

        if (mc.player.getAbilities().creativeMode) return;
        if (pauseOnMace.get() && mc.player.getMainHandStack().getItem() instanceof MaceItem) return;

        // 落地重置
        if (mc.player.isOnGround() || mc.player.fallDistance <= 0.5f) {
            if (vanillaState == VanillaState.AIMING || vanillaState == VanillaState.DONE ||
                (vanillaState == VanillaState.EXECUTING && mc.player.isOnGround())) {

                if (vanillaState == VanillaState.AIMING
                    && vanillaPrevSlot >= 0
                    && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()
                    && swapBack.get()) {
                    safeSetSelectedSlot(vanillaPrevSlot);
                }
                vanillaState = VanillaState.IDLE;
                vanillaTargetPos = null;
                aimingReady = false;
                vanillaPrevSlot = -1;
            }
            return;
        }

        // ===================== Vanilla 模式 =====================
        if (mode.get() != Mode.Vanilla) return;
        if (mc.player.getAbilities().flying
            || mc.player.isGliding()
            || EntityUtils.isAboveWater(mc.player)
            || mc.currentScreen != null) return;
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
            // Guard: slot must be 0..8 before we ever touch it
            if (waterBucket.slot() < 0 || waterBucket.slot() > 8) return;

            vanillaOriginalYaw = mc.player.getYaw();
            vanillaOriginalPitch = mc.player.getPitch();
            vanillaPrevSlot = mc.player.getInventory().getSelectedSlot();
            vanillaTargetPos = hit.getBlockPos().up();

            safeSetSelectedSlot(waterBucket.slot());

            aimingReady = false;
            Aim.rotate(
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
                if (swapBack.get() && vanillaPrevSlot >= 0
                    && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                    safeSetSelectedSlot(vanillaPrevSlot);
                }
                vanillaState = VanillaState.IDLE;
                vanillaTargetPos = null;
                aimingReady = false;
                vanillaPrevSlot = -1;
                return;
            }

            if (onlyLooking.get() && !aimingReady) return;

            if (mc.crosshairTarget instanceof BlockHitResult blockHit
                && blockHit.getType() == HitResult.Type.BLOCK) {
                Vec3d eyes = mc.player.getCameraPosVec(1.0F);
                double dist = eyes.distanceTo(blockHit.getPos());
                if (dist <= CLICK_DISTANCE) {
                    vanillaState = VanillaState.EXECUTING;

                    mc.options.useKey.setPressed(true);
                    new Thread(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        mc.execute(() -> {
                            mc.options.useKey.setPressed(false);
                            attemptRetrieve(duration);
                        });
                    }).start();
                }
            }
        }
    }

    private BlockPos findNearestWater() {
        if (mc.player == null || mc.world == null) return null;

        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos nearest = null;
        double nearestDist = Double.MAX_VALUE;
        Vec3d playerVec = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());

        for (int dx = -WATER_SEARCH_RADIUS; dx <= WATER_SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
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

    private void attemptRetrieve(long duration) {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        BlockPos currentWater = findNearestWater();

        if (currentWater == null) {
            if (swapBack.get() && vanillaPrevSlot >= 0
                && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                safeSetSelectedSlot(vanillaPrevSlot);
            }
            Aim.rotate(vanillaOriginalYaw, vanillaOriginalPitch, rotationSpeed.get(), false, duration, null);
            vanillaState = VanillaState.DONE;
            vanillaTargetPos = null;
            aimingReady = false;
            vanillaPrevSlot = -1;
            return;
        }

        Aim.rotate(
            Rotations.getYaw(currentWater),
            Rotations.getPitch(currentWater),
            80, false, duration,
            () -> {
                if (mc.player == null) return;

                mc.options.useKey.setPressed(true);
                new Thread(() -> {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    mc.execute(() -> {
                        if (mc.player == null) return;

                        mc.options.useKey.setPressed(false);

                        if (swapBack.get() && vanillaPrevSlot >= 0
                            && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                            safeSetSelectedSlot(vanillaPrevSlot);
                        }
                        Aim.rotate(vanillaOriginalYaw, vanillaOriginalPitch,
                            rotationSpeed.get(), false, duration, null);
                        vanillaState = VanillaState.DONE;
                        vanillaTargetPos = null;
                        aimingReady = false;
                        vanillaPrevSlot = -1;
                    });
                }).start();

                if (disabled.get() && isActive()) {
                    toggle();
                }
            }
        );
    }

    public enum Mode {
        Packet,
        Vanilla
    }
}
