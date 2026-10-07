/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.DamageUtils;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;
import java.util.concurrent.TimeUnit;

public class AnchorAura extends Module {
    private final SettingGroup sgTarget = settings.createGroup("Target");
    private final SettingGroup sgDamage = settings.createGroup("Damage");
    private final SettingGroup sgAction = settings.createGroup("Action");
    private final SettingGroup sgTiming = settings.createGroup("Timing");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // 目标
    private final Setting<Double> targetRange = sgTarget.add(new DoubleSetting.Builder()
        .name("target-range").description("Range to search for targets.").defaultValue(10).min(0).sliderMax(16).build()
    );
    private final Setting<SortPriority> targetPriority = sgTarget.add(new EnumSetting.Builder<SortPriority>()
        .name("target-priority").description("How to select the player to target.").defaultValue(SortPriority.ClosestAngle).build()
    );

    // 伤害
    private final Setting<Double> minDamage = sgDamage.add(new DoubleSetting.Builder()
        .name("min-damage").description("Minimum damage to inflict on the target.").defaultValue(8).min(0).sliderMax(36).build()
    );
    private final Setting<Double> maxSelfDamage = sgDamage.add(new DoubleSetting.Builder()
        .name("max-self-damage").description("Maximum damage to take yourself.").defaultValue(8).min(0).sliderMax(36).build()
    );

    // 行动
    private final Setting<Double> placeRange = sgAction.add(new DoubleSetting.Builder()
        .name("place-range").description("Maximum distance to place/break anchors.").defaultValue(4.5).min(1).sliderMax(6).build()
    );
    private final Setting<Integer> rotationSpeed = sgAction.add(new IntSetting.Builder()
        .name("rotation-speed").description("Rotation smoothness (higher = faster).").defaultValue(3).min(1).sliderMax(10).build()
    );
    private final Setting<Boolean> swapback = sgAction.add(new BoolSetting.Builder()
        .name("swapback").description("Swap back to original slot after each item use.").defaultValue(true).build()
    );

    // 时机
    private final Setting<Integer> placeDelay = sgTiming.add(new IntSetting.Builder()
        .name("place-delay").description("Delay between placing anchors (ticks).").defaultValue(2).range(0, 10).build()
    );
    private final Setting<Integer> chargeDelay = sgTiming.add(new IntSetting.Builder()
        .name("charge-delay").description("Delay between charging anchors (ticks).").defaultValue(1).range(0, 10).build()
    );
    private final Setting<Integer> breakDelay = sgTiming.add(new IntSetting.Builder()
        .name("break-delay").description("Delay between breaking anchors (ticks).").defaultValue(1).range(0, 10).build()
    );
    private final Setting<Integer> resetDelay = sgTiming.add(new IntSetting.Builder()
        .name("reset-delay").description("Delay before searching for a new position after a cycle (ticks).").defaultValue(5).range(0, 20).build()
    );

    // 渲染
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder().name("render").defaultValue(true).build());
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>().name("shape-mode").defaultValue(ShapeMode.Both).visible(render::get).build());
    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder().name("side-color").defaultValue(new SettingColor(15, 255, 211, 41)).visible(() -> render.get() && shapeMode.get().sides()).build());
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder().name("line-color").defaultValue(new SettingColor(15, 255, 211)).visible(() -> render.get() && shapeMode.get().lines()).build());

    // 状态机
    private enum State {
        IDLE, PLACE_ANCHOR, CHARGE_ANCHOR, BREAK_ANCHOR, RESET
    }

    private State state = State.IDLE;
    private PlayerEntity target;
    private int placeTimer, chargeTimer, breakTimer, resetTimer;
    private int retryTimer;
    private BlockPos currentPos;
    private BlockPos supportPos;
    private Direction placeFace;
    private Vec3d aimPoint;
    private boolean placingNew;

    public AnchorAura() {
        super(Categories.Combat, "anchor-aura", "Automatically places and explodes Respawn Anchors.");
    }

    @Override
    public void onActivate() {
        reset();
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        reset();
    }

    private void reset() {
        target = null;
        state = State.IDLE;
        placeTimer = chargeTimer = breakTimer = resetTimer = 0;
        retryTimer = 5;
        currentPos = null;
        supportPos = null;
        placeFace = null;
        aimPoint = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.world.getRegistryKey() == World.NETHER) {
            error("Cannot use anchors in the Nether, disabling.");
            toggle();
            return;
        }

        if (mc.player.isUsingItem() || mc.interactionManager.isBreakingBlock()) {
            Aim.stopLooking();
            return;
        }

        switch (state) {
            case IDLE -> {
                target = TargetUtils.getPlayerTarget(targetRange.get(), targetPriority.get());
                if (target == null) {
                    Aim.stopLooking();
                    return;
                }
                if (findAndPrepareAction()) {
                    float smooth = rotationSpeed.get() / 10f;
                    // ★ 放置新锚时使用 lookAtRaytrace 精确瞄准支撑面 ★
                    if (placingNew && supportPos != null && placeFace != null) {
                        if (!Aim.lookAtRaytrace(supportPos, placeFace, smooth, placeRange.get())) {
                            // 如果 ray trace 失败，回退到普通 lookAt
                            Aim.lookAt(aimPoint, smooth);
                        }
                    } else {
                        Aim.lookAt(aimPoint, smooth);
                    }
                    retryTimer = 5;
                    if (placingNew) {
                        state = State.PLACE_ANCHOR;
                        placeTimer = placeDelay.get();
                    } else {
                        BlockState blockState = mc.world.getBlockState(currentPos);
                        if (blockState.getBlock() == Blocks.RESPAWN_ANCHOR) {
                            int charges = blockState.get(Properties.CHARGES);
                            state = charges == 0 ? State.CHARGE_ANCHOR : State.BREAK_ANCHOR;
                            chargeTimer = chargeDelay.get();
                            breakTimer = breakDelay.get();
                        } else {
                            enterReset();
                        }
                    }
                } else {
                    Aim.stopLooking();
                    state = State.RESET;
                    resetTimer = resetDelay.get();
                }
            }
            case PLACE_ANCHOR -> {
                if (placeTimer > 0) { placeTimer--; return; }

                BlockState currentState = mc.world.getBlockState(currentPos);
                if (!currentState.isReplaceable() || !mc.world.getOtherEntities(null, new Box(currentPos)).isEmpty()) {
                    enterReset();
                    return;
                }

                if (!isCrosshairOnSupportFace()) {
                    if (retryTimer > 0) { retryTimer--; return; }
                    else { enterReset(); return; }
                }
                FindItemResult anchor = InvUtils.findInHotbar(Items.RESPAWN_ANCHOR);
                if (!anchor.found()) { enterReset(); return; }
                int slot = anchor.slot();
                if (slot < 0 || slot > 8) { enterReset(); return; }

                Aim.stopLooking();
                int prevSlot = mc.player.getInventory().getSelectedSlot();
                mc.player.getInventory().setSelectedSlot(slot);
                BlockUtils.place(currentPos, anchor, false, 50, true, false, false);
                if (swapback.get()) {
                    new Thread(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        mc.execute(() -> mc.player.getInventory().setSelectedSlot(prevSlot));
                    }).start();
                }
                if (mc.world.getBlockState(currentPos).getBlock() == Blocks.RESPAWN_ANCHOR) {
                    state = State.CHARGE_ANCHOR;
                    chargeTimer = chargeDelay.get();
                    // 充电后继续使用 aimPoint 瞄准锚本身
                    Aim.lookAt(aimPoint, rotationSpeed.get() / 10f);
                    retryTimer = 3;
                } else {
                    enterReset();
                }
            }
            case CHARGE_ANCHOR -> {
                if (chargeTimer > 0) { chargeTimer--; return; }
                BlockState currentState = mc.world.getBlockState(currentPos);
                if (currentState.getBlock() != Blocks.RESPAWN_ANCHOR || currentState.get(Properties.CHARGES) > 0 ||
                    !mc.world.getOtherEntities(null, new Box(currentPos)).isEmpty()) {
                    enterReset();
                    return;
                }
                if (!isCrosshairOnAnchor()) {
                    if (retryTimer > 0) { retryTimer--; return; }
                    else { enterReset(); return; }
                }
                FindItemResult glow = InvUtils.findInHotbar(Items.GLOWSTONE);
                if (!glow.found()) { enterReset(); return; }
                int slot = glow.slot();
                if (slot < 0 || slot > 8) { enterReset(); return; }

                Aim.stopLooking();
                int prevSlot = mc.player.getInventory().getSelectedSlot();
                mc.player.getInventory().setSelectedSlot(slot);
                BlockUtils.interact(new BlockHitResult(currentPos.toCenterPos(), BlockUtils.getDirection(currentPos), currentPos, true), Hand.MAIN_HAND, true);
                if (swapback.get()) {
                    new Thread(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        mc.execute(() -> mc.player.getInventory().setSelectedSlot(prevSlot));
                    }).start();
                }
                currentState = mc.world.getBlockState(currentPos);
                if (currentState.getBlock() == Blocks.RESPAWN_ANCHOR && currentState.get(Properties.CHARGES) > 0) {
                    state = State.BREAK_ANCHOR;
                    breakTimer = breakDelay.get();
                    Aim.lookAt(aimPoint, rotationSpeed.get() / 10f);
                    retryTimer = 3;
                } else {
                    enterReset();
                }
            }
            case BREAK_ANCHOR -> {
                if (breakTimer > 0) { breakTimer--; return; }
                BlockState currentState = mc.world.getBlockState(currentPos);
                if (currentState.getBlock() != Blocks.RESPAWN_ANCHOR ||
                    !mc.world.getOtherEntities(null, new Box(currentPos)).isEmpty()) {
                    enterReset();
                    return;
                }
                if (!isCrosshairOnAnchor()) {
                    if (retryTimer > 0) { retryTimer--; return; }
                    else { enterReset(); return; }
                }
                FindItemResult detonator = InvUtils.findInHotbar(item -> item.getItem() == Items.RESPAWN_ANCHOR);
                if (!detonator.found()) detonator = InvUtils.findInHotbar(item -> !item.getItem().equals(Items.GLOWSTONE));
                int useSlot;
                if (detonator.found()) {
                    useSlot = detonator.slot();
                } else {
                    if (mc.player.getMainHandStack().getItem() == Items.GLOWSTONE) {
                        enterReset();
                        return;
                    }
                    useSlot = mc.player.getInventory().getSelectedSlot();
                }
                if (useSlot < 0 || useSlot > 8) { enterReset(); return; }

                Aim.stopLooking();
                int prevSlot = mc.player.getInventory().getSelectedSlot();
                if (detonator.found()) mc.player.getInventory().setSelectedSlot(useSlot);
                BlockUtils.interact(new BlockHitResult(currentPos.toCenterPos(), BlockUtils.getDirection(currentPos), currentPos, true), Hand.MAIN_HAND, true);
                if (swapback.get() && detonator.found()) {
                    new Thread(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        mc.execute(() -> mc.player.getInventory().setSelectedSlot(prevSlot));
                    }).start();
                }
                enterReset();
            }
            case RESET -> {
                if (resetTimer > 0) { resetTimer--; return; }
                state = State.IDLE;
            }
        }
    }

    private boolean isCrosshairOnSupportFace() {
        if (supportPos == null || placeFace == null) return false;
        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            return hit.getBlockPos().equals(supportPos) && hit.getSide() == placeFace;
        }
        return false;
    }

    private boolean isCrosshairOnAnchor() {
        if (currentPos == null) return false;
        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            return hit.getBlockPos().equals(currentPos);
        }
        return false;
    }

    private void enterReset() {
        state = State.RESET;
        resetTimer = resetDelay.get();
        Aim.stopLooking();
    }

    private boolean findAndPrepareAction() {
        FindItemResult anchor = InvUtils.findInHotbar(Items.RESPAWN_ANCHOR);
        FindItemResult glowStone = InvUtils.findInHotbar(Items.GLOWSTONE);
        if (!anchor.found() || !glowStone.found()) return false;

        double playerHealth = PlayerUtils.getTotalHealth();

        PlaceInfo bestPlaceInfo = null;
        double bestPlaceDmg = 0;
        BlockPos bestBreak = null;
        double bestBreakDmg = 0;
        Vec3d breakAim = null;

        int range = (int) Math.ceil(placeRange.get());
        BlockPos playerPos = mc.player.getBlockPos();

        for (int dx = -range; dx <= range; dx++) {
            for (int dy = -range; dy <= range; dy++) {
                for (int dz = -range; dz <= range; dz++) {
                    BlockPos pos = playerPos.add(dx, dy, dz);
                    double dist = Math.sqrt(mc.player.squaredDistanceTo(pos.toCenterPos()));
                    if (dist > placeRange.get()) continue;

                    BlockState state = mc.world.getBlockState(pos);
                    boolean placing = state.getBlock() != Blocks.RESPAWN_ANCHOR;

                    if (placing) {
                        if (!state.isReplaceable()) continue;
                        if (!mc.world.getOtherEntities(null, new Box(pos)).isEmpty()) continue;
                        PlaceInfo info = getPlaceInfo(pos);
                        if (info == null) continue;
                        float selfDmg = DamageUtils.anchorDamage(mc.player, pos.toCenterPos());
                        float targetDmg = DamageUtils.anchorDamage(target, pos.toCenterPos());
                        if (targetDmg < minDamage.get() || selfDmg > maxSelfDamage.get() || selfDmg >= playerHealth) continue;
                        if (targetDmg > bestPlaceDmg) {
                            bestPlaceDmg = targetDmg;
                            bestPlaceInfo = info;
                        }
                    } else {
                        Vec3d aim = getBlockAimPoint(pos);
                        if (aim == null) continue;
                        float selfDmg = DamageUtils.anchorDamage(mc.player, pos.toCenterPos());
                        float targetDmg = DamageUtils.anchorDamage(target, pos.toCenterPos());
                        if (targetDmg < minDamage.get() || selfDmg > maxSelfDamage.get() || selfDmg >= playerHealth) continue;
                        if (targetDmg > bestBreakDmg) {
                            bestBreakDmg = targetDmg;
                            bestBreak = pos;
                            breakAim = aim;
                        }
                    }
                }
            }
        }

        if (bestBreak != null) {
            currentPos = bestBreak;
            aimPoint = breakAim;
            placingNew = false;
            supportPos = null;
            placeFace = null;
            return true;
        } else if (bestPlaceInfo != null) {
            currentPos = bestPlaceInfo.anchorPos;
            aimPoint = bestPlaceInfo.aim;
            supportPos = bestPlaceInfo.support;
            placeFace = bestPlaceInfo.face;
            placingNew = true;
            return true;
        }
        return false;
    }

    private PlaceInfo getPlaceInfo(BlockPos anchorPos) {
        Vec3d eye = mc.player.getEyePos();
        double range = placeRange.get();

        PlaceInfo best = null;
        double bestDist = Double.MAX_VALUE;

        for (Direction dir : Direction.values()) {
            BlockPos support = anchorPos.offset(dir.getOpposite());
            BlockState supportState = mc.world.getBlockState(support);
            if (!supportState.isSolidBlock(mc.world, support)) continue;

            Vec3d faceCenter = Aim.getFaceCenter(support, dir);
            Vec3d toPlayer = eye.subtract(Vec3d.ofCenter(support)).normalize();
            Vec3d normal = Vec3d.of(dir.getVector());
            if (normal.dotProduct(toPlayer) <= 0) continue;

            double d = eye.distanceTo(faceCenter);
            if (d <= range && d < bestDist) {
                bestDist = d;
                best = new PlaceInfo(anchorPos, support, dir, faceCenter);
            }
        }
        return best;
    }

    private Vec3d getBlockAimPoint(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        double range = placeRange.get();

        List<Direction> validFaces = new ArrayList<>();
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.offset(dir);
            BlockState neighborState = mc.world.getBlockState(neighbor);
            if (neighborState.isSolidBlock(mc.world, neighbor) || !neighborState.isReplaceable()) continue;
            Vec3d normal = Vec3d.of(dir.getVector());
            Vec3d toPlayer = eye.subtract(Vec3d.ofCenter(pos)).normalize();
            if (normal.dotProduct(toPlayer) <= 0) continue;
            validFaces.add(dir);
        }
        validFaces.sort(Comparator.comparingDouble(face -> eye.distanceTo(Aim.getFaceCenter(pos, face))));

        for (Direction face : validFaces) {
            Vec3d center = Aim.getFaceCenter(pos, face);
            if (eye.distanceTo(center) <= range) return center;
        }
        return null;
    }

    private static class PlaceInfo {
        final BlockPos anchorPos, support;
        final Direction face;
        final Vec3d aim;
        PlaceInfo(BlockPos anchorPos, BlockPos support, Direction face, Vec3d aim) {
            this.anchorPos = anchorPos;
            this.support = support;
            this.face = face;
            this.aim = aim;
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get() || currentPos == null) return;
        event.renderer.box(currentPos, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
    }

    @Override
    public String getInfoString() {
        return target != null ? EntityUtils.getName(target) : null;
    }

    public PlayerEntity getTarget() {
        return target;
    }
}
