/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class FireworkMace extends Module {

    public enum ClimbAngle { StraightUp, Diagonal }

    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgAim       = settings.createGroup("Aim");
    private final SettingGroup sgTiming    = settings.createGroup("Timing");

    // -------- General --------
    private final Setting<Double> maxRaiseDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-raise-distance")
        .description("Horizontal distance threshold. Targets closer than this use close-climb-angle; farther targets use far-climb-angle.")
        .defaultValue(8.0).min(0).sliderMax(20).build());

    private final Setting<ClimbAngle> closeClimbAngle = sgGeneral.add(new EnumSetting.Builder<ClimbAngle>()
        .name("close-climb-angle")
        .description("Climb angle used when the target is within max-raise-distance.")
        .defaultValue(ClimbAngle.StraightUp).build());

    private final Setting<ClimbAngle> farClimbAngle = sgGeneral.add(new EnumSetting.Builder<ClimbAngle>()
        .name("far-climb-angle")
        .description("Climb angle used when the target is farther than max-raise-distance.")
        .defaultValue(ClimbAngle.Diagonal).build());

    private final Setting<Double> heightThreshold = sgGeneral.add(new DoubleSetting.Builder()
        .name("height-threshold")
        .description("Vertical height above the target before stopping the climb and switching to chestplate.")
        .defaultValue(12.0).min(1).sliderMax(50).build());

    private final Setting<Double> diveThreshold = sgGeneral.add(new DoubleSetting.Builder()
        .name("dive-threshold")
        .description("Max distance from crosshair ray to the target hitbox to be considered 'aimed at target'.")
        .defaultValue(6.0).min(0.1).sliderMax(10).build());

    private final Setting<Double> attackRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("attack-range")
        .description("3D distance to the target below which the module switches to chestplate and enables KillAura.")
        .defaultValue(4.5).min(1).sliderMax(20).build());

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to the previous hotbar slot after equipping armor or using fireworks.")
        .defaultValue(false).build());

    private final Setting<Boolean> disableOnAttack = sgGeneral.add(new BoolSetting.Builder()
        .name("disable-on-attack")
        .description("Automatically disable this module once the attack stage is reached.")
        .defaultValue(false).build());

    private final Setting<Integer> minAttackTicks = sgGeneral.add(new IntSetting.Builder()
        .name("min-attack-ticks")
        .description("Minimum ticks to stay in the attack stage before wind-burst lift detection is allowed.")
        .defaultValue(30).min(1).sliderMax(60).build());

    private final Setting<Integer> maxAttackTicksWithoutWind = sgGeneral.add(new IntSetting.Builder()
        .name("max-attack-ticks-without-wind")
        .description("Additional ticks after min-attack-ticks before giving up if no wind-burst lift is detected.")
        .defaultValue(30).min(1).sliderMax(60).build());

    private final Setting<Integer> windRisingTimeout = sgGeneral.add(new IntSetting.Builder()
        .name("wind-rising-timeout")
        .description("Max ticks to wait for wind-burst lift to end before forcing the next dive.")
        .defaultValue(60).min(10).sliderMax(60).build());

    private final Setting<Double> windRiseMinMomentum = sgGeneral.add(new DoubleSetting.Builder()
        .name("wind-rise-min-momentum")
        .description("When |vy| drops below this during wind-burst lift, consider the apex reached and switch to elytra.")
        .defaultValue(2.0).min(1.0).sliderMax(3.0).build());

    // -------- Targeting --------
    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Entity types to target.")
        .onlyAttackable().defaultValue(EntityType.PLAYER).build());

    private final Setting<Boolean> ignoreInvisible = sgTargeting.add(new BoolSetting.Builder()
        .name("ignore-invisible")
        .description("Ignore invisible entities (e.g. players under invisibility potion).")
        .defaultValue(true).build());

    private final Setting<Double> targetRange = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-range")
        .description("Max distance to search for targets.")
        .defaultValue(64).min(16).sliderMax(128).build());

    // -------- Aim --------
    private final Setting<Double> climbAimSmooth = sgAim.add(new DoubleSetting.Builder()
        .name("climb-aim-smooth")
        .description("Aim smoothing during the climb phase (0.1 = very smooth, 1.0 = instant).")
        .defaultValue(0.3).min(0.1).max(1.0).sliderRange(0.1, 1.0).build());

    private final Setting<Double> diveAimSmooth = sgAim.add(new DoubleSetting.Builder()
        .name("dive-aim-smooth")
        .description("Aim smoothing during the dive phase (0.1 = very smooth, 1.0 = instant).")
        .defaultValue(0.6).min(0.1).max(1.0).sliderRange(0.1, 1.0).build());

    private final Setting<Double> transitionAimSmooth = sgAim.add(new DoubleSetting.Builder()
        .name("transition-aim-smooth")
        .description("Aim smoothing during transition phases (chest-swap stall / wind-burst lift).")
        .defaultValue(0.3).min(0.1).max(1.0).sliderRange(0.1, 1.0).build());

    // -------- Timing --------
    private final Setting<Integer> actionHoldTicks = sgTiming.add(new IntSetting.Builder()
        .name("action-hold-ticks")
        .description("Ticks to hold right-click for equipping armor / launching fireworks. Keep at 1.")
        .defaultValue(1).min(1).sliderMax(2).build());

    private final Setting<Integer> minFireworkInterval = sgTiming.add(new IntSetting.Builder()
        .name("min-firework-interval")
        .description("Minimum ticks between firework launches (debounce).")
        .defaultValue(10).min(1).sliderMax(20).build());

    private final Setting<Integer> diveAimDelayTicks = sgTiming.add(new IntSetting.Builder()
        .name("dive-aim-delay-ticks")
        .description("Ticks to wait after entering dive before starting to aim at the target.")
        .defaultValue(1).min(1).sliderMax(20).build());

    private final Setting<Integer> chestStopTicks = sgTiming.add(new IntSetting.Builder()
        .name("chest-stop-ticks")
        .description("Ticks to hold the chestplate after reaching climb height (to cancel gliding) before switching back to elytra.")
        .defaultValue(1).min(1).sliderMax(20).build());

    // ------------------------------------------------------------------

    private enum Stage {
        Idle, GroundTakeoff, Climbing, ClimbToChest, DiveToElytra,
        Diving, Attacking, WindRising
    }

    private Stage stage = Stage.Idle;
    private Entity target = null;

    private boolean switching = false;
    private int actionTicks = 0;
    private int pendingPrevSlot = -1;
    private Runnable pendingOnDone = null;

    private int fireworkCooldown = 0;

    private boolean weEnabledKillAura = false;
    private int attackingTicks = 0;
    private int diveTicks = 0;

    private boolean gtJumped = false;
    private boolean gtJumpReleased = false;
    private int gtTick = 0;

    private int chestTick = 0;
    private int dteTick = 0;

    private int windRisingTick = 0;
    private boolean windRisingSwitched = false;
    private int windRisingElytraTick = 0;

    public FireworkMace() {
        super(Categories.Combat, "firework-mace",
            "全自动烟花重锤：地面起飞、抬升、切甲刹停、重新滑翔、俯冲、攻击、风爆循环。");
    }

    // ------------------------------------------------------------------

    @Override
    public void onActivate() {
        resetState();
        if (mc.player == null) return;

        target = findTarget();
        if (target == null) {
            stage = Stage.Idle;
            return;
        }

        if (mc.player.isGliding()) {
            stage = Stage.Climbing;
        } else {
            startGroundTakeoff();
        }
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        releaseKeys();
        disableKillAura();
        resetState();
    }

    private void releaseKeys() {
        if (mc.options == null) return;
        mc.options.useKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
    }

    private void resetState() {
        stage = Stage.Idle;
        target = null;
        switching = false;
        actionTicks = 0;
        pendingPrevSlot = -1;
        pendingOnDone = null;
        fireworkCooldown = 0;
        attackingTicks = 0;
        diveTicks = 0;
        gtJumped = false;
        gtJumpReleased = false;
        gtTick = 0;
        chestTick = 0;
        dteTick = 0;
        windRisingTick = 0;
        windRisingSwitched = false;
        windRisingElytraTick = 0;
    }

    private void startGroundTakeoff() {
        gtJumped = false;
        gtJumpReleased = false;
        gtTick = 0;
        stage = Stage.GroundTakeoff;
    }

    // ------------------------------------------------------------------

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null || mc.options == null) return;
        if (!mc.player.isAlive()) { resetState(); return; }

        if (fireworkCooldown > 0) fireworkCooldown--;

        if (switching) {
            if (actionTicks > 0) {
                actionTicks--;
                if (actionTicks == 0) {
                    mc.options.useKey.setPressed(false);
                    if (swapBack.get() && pendingPrevSlot != -1) {
                        mc.player.getInventory().setSelectedSlot(pendingPrevSlot);
                    }
                    switching = false;
                    pendingPrevSlot = -1;
                    Runnable cb = pendingOnDone;
                    pendingOnDone = null;
                    if (cb != null) {
                        try { cb.run(); } catch (Exception ignored) { }
                    }
                }
            }
            return;
        }

        boolean needsTarget = switch (stage) {
            case GroundTakeoff, ClimbToChest, DiveToElytra -> false;
            default -> true;
        };
        if (needsTarget) {
            if (target == null || !isValidTarget(target)) {
                target = findTarget();
                if (target == null) {
                    if (stage == Stage.Climbing || stage == Stage.Diving) Aim.stopLooking();
                    if (stage != Stage.Attacking) stage = Stage.Idle;
                    return;
                }
            }
        }

        switch (stage) {
            case Idle          -> tickIdle();
            case GroundTakeoff -> tickGroundTakeoff();
            case Climbing      -> tickClimbing();
            case ClimbToChest  -> tickClimbToChest();
            case DiveToElytra  -> tickDiveToElytra();
            case Diving        -> tickDiving();
            case Attacking     -> tickAttacking();
            case WindRising    -> tickWindRising();
        }
    }

    private void tickIdle() {
        if (target == null) target = findTarget();
        if (target == null) return;

        if (mc.player.isGliding()) {
            stage = Stage.Climbing;
        } else {
            startGroundTakeoff();
        }
    }

    // ------------------------------------------------------------------

    private void tickGroundTakeoff() {
        if (mc.player.isGliding()) {
            gtJumped = false;
            gtJumpReleased = false;
            gtTick = 0;
            stage = Stage.Climbing;
            return;
        }

        if (!gtJumped) {
            if (isElytraEquipped()) {
                mc.options.jumpKey.setPressed(true);
                gtJumped = true;
                gtTick = 0;
                return;
            }
            int slot = findElytraInHotbar();
            if (slot < 0) {
                stage = Stage.Idle;
                gtJumped = false;
                return;
            }
            mc.options.jumpKey.setPressed(true);
            switchAndUse(slot, null);
            gtJumped = true;
            gtTick = 0;
            return;
        }

        gtTick++;

        if (!gtJumpReleased) {
            mc.options.jumpKey.setPressed(false);
            gtJumpReleased = true;
            return;
        }

        if (!isElytraEquipped()) {
            if (gtTick > 40) {
                gtJumped = false;
                gtJumpReleased = false;
                gtTick = 0;
            }
            return;
        }

        if (mc.player.isOnGround()) {
            if (gtTick > 15) {
                gtJumped = false;
                gtJumpReleased = false;
                gtTick = 0;
            }
            return;
        }

        if (gtTick % 2 == 1) {
            mc.options.jumpKey.setPressed(true);
        } else {
            mc.options.jumpKey.setPressed(false);
        }

        if (gtTick > 100) {
            stage = Stage.Idle;
            gtJumped = false;
            gtJumpReleased = false;
            gtTick = 0;
        }
    }

    // ------------------------------------------------------------------

    private void tickClimbing() {
        if (target == null) return;

        if (!mc.player.isGliding()) {
            startGroundTakeoff();
            return;
        }

        double dx = target.getX() - mc.player.getX();
        double dz = target.getZ() - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        ClimbAngle angle = horizontalDist < maxRaiseDistance.get()
            ? closeClimbAngle.get() : farClimbAngle.get();

        float targetYaw   = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float targetPitch = angle == ClimbAngle.StraightUp ? -90f : -45f;

        aimAtDirection(targetYaw, targetPitch, climbAimSmooth.get().floatValue());

        double heightGain = mc.player.getY() - target.getY();
        if (heightGain > heightThreshold.get()) {
            chestTick = 0;
            stage = Stage.ClimbToChest;
            return;
        }

        if (fireworkCooldown <= 0 && !isBeingBoostedByFirework()) {
            int slot = findFireworkInHotbar();
            if (slot >= 0) {
                switchAndUse(slot, null);
                fireworkCooldown = minFireworkInterval.get();
            }
        }
    }

    private void aimAtDirection(float yaw, float pitch, float smooth) {
        if (mc.player == null) return;

        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);

        double vx = -Math.sin(yawRad) * Math.cos(pitchRad);
        double vy = -Math.sin(pitchRad);
        double vz =  Math.cos(yawRad) * Math.cos(pitchRad);

        Vec3d eye = mc.player.getEyePos();
        Vec3d aimPoint = eye.add(vx * 128.0, vy * 128.0, vz * 128.0);

        Aim.lookAt(aimPoint, smooth);
    }

    // ------------------------------------------------------------------

    private void tickClimbToChest() {
        if (target == null) return;

        Aim.lookAt(target, transitionAimSmooth.get().floatValue());

        if (!isChestplateEquipped()) {
            int slot = findChestplateInHotbar();
            if (slot < 0) {
                dteTick = 0;
                stage = Stage.DiveToElytra;
                return;
            }
            switchAndUse(slot, null);
            return;
        }

        chestTick++;
        if (chestTick >= chestStopTicks.get()) {
            dteTick = 0;
            stage = Stage.DiveToElytra;
        }
    }

    // ------------------------------------------------------------------

    private void tickDiveToElytra() {
        if (mc.player.isGliding()) {
            dteTick = 0;
            diveTicks = 0;
            stage = Stage.Diving;
            return;
        }

        if (isElytraEquipped()) {
            dteTick++;

            if (!mc.player.isOnGround()) {
                if (dteTick % 2 == 1) {
                    mc.options.jumpKey.setPressed(true);
                } else {
                    mc.options.jumpKey.setPressed(false);
                }
            } else {
                if (dteTick > 10) {
                    mc.options.jumpKey.setPressed(true);
                }
            }

            if (dteTick > 60) {
                stage = Stage.Idle;
                dteTick = 0;
            }
            return;
        }

        int slot = findElytraInHotbar();
        if (slot < 0) {
            stage = Stage.Idle;
            dteTick = 0;
            return;
        }
        switchAndUse(slot, null);
    }

    // ------------------------------------------------------------------

    private void tickDiving() {
        if (target == null) return;

        if (!mc.player.isGliding()) {
            dteTick = 0;
            stage = Stage.DiveToElytra;
            return;
        }

        if (!hasLineOfSight(target)) {
            Entity better = findTarget();
            if (better == null || better == target) {
                Aim.stopLooking();
                target = null;
                stage = Stage.Idle;
                return;
            }
            target = better;
            return;
        }

        diveTicks++;
        if (diveTicks > diveAimDelayTicks.get()) {
            Aim.lookAt(target, diveAimSmooth.get().floatValue());
        }

        double crosshairDist = crosshairToBoxDistance(target);
        double realDist = mc.player.distanceTo(target);

        if (crosshairDist < diveThreshold.get() && realDist < attackRange.get()) {
            enableKillAura();
            attackingTicks = 0;

            if (isChestplateEquipped()) {
                stage = Stage.Attacking;
                return;
            }
            int slot = findChestplateInHotbar();
            if (slot < 0) {
                stage = Stage.Attacking;
                return;
            }
            switchAndUse(slot, () -> {
                stage = Stage.Attacking;
            });
            return;
        }

        if (fireworkCooldown <= 0 && !isBeingBoostedByFirework()) {
            int slot = findFireworkInHotbar();
            if (slot >= 0) {
                switchAndUse(slot, null);
                fireworkCooldown = minFireworkInterval.get();
            }
        }
    }

    // ------------------------------------------------------------------

    private void tickAttacking() {
        if (target == null || !isValidTarget(target)) {
            Aim.stopLooking();
            target = null;
            disableKillAura();
            stage = Stage.Idle;
            return;
        }

        attackingTicks++;
        double vy = mc.player.getVelocity().y;

        if (vy > 0.05 && attackingTicks > 2) {
            disableKillAura();
            windRisingTick = 0;
            windRisingSwitched = false;
            windRisingElytraTick = 0;
            stage = Stage.WindRising;
            return;
        }

        if (mc.player.isOnGround()) {
            disableKillAura();
            target = null;
            Aim.stopLooking();
            stage = Stage.Idle;
            return;
        }

        if (attackingTicks > minAttackTicks.get() + maxAttackTicksWithoutWind.get()) {
            disableKillAura();
            target = null;
            Aim.stopLooking();
            stage = Stage.Idle;
            return;
        }

        if (disableOnAttack.get()) toggle();
    }

    // ------------------------------------------------------------------

    private void tickWindRising() {
        windRisingTick++;

        if (mc.player.isOnGround() && windRisingTick > 5) {
            stage = Stage.Idle;
            return;
        }

        if (mc.player.isGliding()) {
            diveTicks = 0;
            stage = Stage.Diving;
            return;
        }

        if (target != null) {
            Aim.lookAt(target, transitionAimSmooth.get().floatValue());
        }

        double vy = mc.player.getVelocity().y;

        if (!windRisingSwitched) {
            boolean lowMomentum = Math.abs(vy) < windRiseMinMomentum.get();
            boolean timeout = windRisingTick > windRisingTimeout.get();

            if (!lowMomentum && !timeout) {
                return;
            }

            if (isElytraEquipped()) {
                windRisingSwitched = true;
                windRisingElytraTick = 0;
                return;
            }

            int slot = findElytraInHotbar();
            if (slot < 0) {
                stage = Stage.Idle;
                return;
            }
            switchAndUse(slot, null);
            windRisingSwitched = true;
            windRisingElytraTick = 0;
            return;
        }

        windRisingElytraTick++;

        if (!isElytraEquipped()) {
            if (windRisingElytraTick > 30) {
                stage = Stage.Idle;
            }
            return;
        }

        if (windRisingElytraTick < 2) return;

        if (!mc.player.isOnGround()) {
            if (windRisingElytraTick % 2 == 0) {
                mc.options.jumpKey.setPressed(true);
            } else {
                mc.options.jumpKey.setPressed(false);
            }
        } else {
            if (windRisingElytraTick > 10) {
                mc.options.jumpKey.setPressed(true);
            }
        }

        if (windRisingElytraTick > 60) {
            stage = Stage.Idle;
        }
    }

    // ------------------------------------------------------------------

    private void switchAndUse(int slot, Runnable onDone) {
        if (switching) return;
        if (mc.player == null || mc.options == null) return;

        mc.options.useKey.setPressed(false);

        switching = true;
        pendingPrevSlot = mc.player.getInventory().getSelectedSlot();
        pendingOnDone = onDone;

        mc.player.getInventory().setSelectedSlot(slot);
        mc.options.useKey.setPressed(true);
        actionTicks = Math.max(1, actionHoldTicks.get());
    }

    private boolean isBeingBoostedByFirework() {
        if (mc.player == null || mc.world == null) return false;

        double maxDistSq = 1.5 * 1.5;
        Box search = mc.player.getBoundingBox().expand(2.0);

        for (Entity e : mc.world.getOtherEntities(mc.player, search)) {
            if (!(e instanceof FireworkRocketEntity firework)) continue;
            if (firework.wasShotAtAngle()) continue;
            if (mc.player.squaredDistanceTo(firework) <= maxDistSq) return true;
        }
        return false;
    }

    private boolean isElytraEquipped() {
        if (mc.player == null) return false;
        return mc.player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA);
    }

    private boolean isChestplateEquipped() {
        if (mc.player == null) return false;
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        return !chest.isEmpty()
            && !chest.isOf(Items.ELYTRA)
            && chest.isIn(ItemTags.CHEST_ARMOR);
    }

    private int findChestplateInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isIn(ItemTags.CHEST_ARMOR) && !s.isOf(Items.ELYTRA)) return i;
        }
        return -1;
    }

    private int findElytraInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.ELYTRA)) return i;
        }
        return -1;
    }

    private int findFireworkInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.FIREWORK_ROCKET)) return i;
        }
        return -1;
    }

    private Entity findTarget() {
        List<Entity> list = new ArrayList<>();
        TargetUtils.getList(list, this::isValidTarget, SortPriority.ClosestAngle, 1);
        return list.isEmpty() ? null : list.getFirst();
    }

    private boolean isValidTarget(Entity entity) {
        if (mc.player == null) return false;
        if (entity == mc.player) return false;
        if (!entity.isAlive()) return false;
        if (entity instanceof LivingEntity le && le.isDead()) return false;
        if (entity instanceof PlayerEntity p && !Friends.get().shouldAttack(p)) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if (ignoreInvisible.get() && entity.isInvisible()) return false;
        if (mc.player.distanceTo(entity) > targetRange.get()) return false;
        return true;
    }

    private boolean hasLineOfSight(Entity entity) {
        if (mc.player == null || mc.world == null) return false;
        Vec3d eye = mc.player.getEyePos();
        Box box = entity.getBoundingBox();
        Vec3d center = new Vec3d(
            (box.minX + box.maxX) * 0.5,
            (box.minY + box.maxY) * 0.5,
            (box.minZ + box.maxZ) * 0.5
        );
        Vec3d end = eye.add(center.subtract(eye));

        BlockHitResult hit = mc.world.raycast(new RaycastContext(
            eye, end,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        if (hit.getType() == HitResult.Type.MISS) return true;
        double blockDist = eye.squaredDistanceTo(hit.getPos());
        double targetDist = eye.squaredDistanceTo(center);
        return blockDist >= targetDist - 1e-3;
    }

    private double crosshairToBoxDistance(Entity entity) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = eye.add(look.multiply(64));

        Box box = entity.getBoundingBox();
        if (box.raycast(eye, end).isPresent()) return 0;

        Vec3d center = new Vec3d(
            (box.minX + box.maxX) * 0.5,
            (box.minY + box.maxY) * 0.5,
            (box.minZ + box.maxZ) * 0.5
        );
        Vec3d toCenter = center.subtract(eye);
        double t = toCenter.dotProduct(look);
        if (t < 0) t = 0;

        Vec3d closest = eye.add(look.multiply(t));
        double dx = Math.max(Math.max(box.minX - closest.x, 0), closest.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - closest.y, 0), closest.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - closest.z, 0), closest.z - box.maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void enableKillAura() {
        KillAura ka = Modules.get().get(KillAura.class);
        if (ka != null && !ka.isActive()) {
            ka.toggle();
            weEnabledKillAura = true;
        }
    }

    private void disableKillAura() {
        if (!weEnabledKillAura) return;
        KillAura ka = Modules.get().get(KillAura.class);
        if (ka != null && ka.isActive()) {
            ka.toggle();
        }
        weEnabledKillAura = false;
    }
}
