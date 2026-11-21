/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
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
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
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
    public enum AimTarget { TopCenter, Center, BottomCenter }

    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgAim       = settings.createGroup("Aim");
    private final SettingGroup sgTiming    = settings.createGroup("Timing");

    // -------- General --------
    private final Setting<Double> maxRaiseDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-raise-distance")
        .description("Horizontal distance threshold. Targets closer than this use close-climb-angle; farther targets use far-climb-angle.")
        .defaultValue(8.0).min(0).sliderMax(16).build());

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
        .description("Vertical height above the climb-start Y (locked when entering climb) before stopping the climb.")
        .defaultValue(8.0).min(1).sliderMax(24).build());

    private final Setting<Double> attackRangeHorizontal = sgGeneral.add(new DoubleSetting.Builder()
        .name("attack-range-horizontal")
        .description("Horizontal (XZ) distance to the target below which the module switches to chestplate.")
        .defaultValue(4.5).min(1.0).sliderMax(16).build());

    private final Setting<Double> attackRangeVertical = sgGeneral.add(new DoubleSetting.Builder()
        .name("attack-range-vertical")
        .description("Vertical (Y) distance above the target's top surface below which the module switches to chestplate.")
        .defaultValue(9.0).min(1.0).sliderMax(16).build());

    private final Setting<Boolean> requireNotRising = sgGeneral.add(new BoolSetting.Builder()
        .name("require-not-rising")
        .description("Only switch to chestplate when not rising (vy <= 0). Needed for mace smash damage.")
        .defaultValue(true).build());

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
        .description("Minimum ticks to stay in the attack stage before switching to elytra.")
        .defaultValue(10).min(1).sliderMax(20).build());

    private final Setting<Integer> windRisingTimeout = sgGeneral.add(new IntSetting.Builder()
        .name("wind-rising-timeout")
        .description("Max ticks to wait for wind-burst lift to end before forcing the next dive.")
        .defaultValue(30).min(10).sliderMax(60).build());

    private final Setting<Double> windRiseMinMomentum = sgGeneral.add(new DoubleSetting.Builder()
        .name("wind-rise-min-momentum")
        .description("When |vy| drops below this during wind-burst lift, consider the apex reached and switch to elytra.")
        .defaultValue(2.0).min(0.0).sliderMax(2.0).build());

    private final Setting<Double> ceilingCheckHeight = sgGeneral.add(new DoubleSetting.Builder()
        .name("ceiling-check-height")
        .description("Check this many blocks above head. If blocked, use ceiling avoidance.")
        .defaultValue(8.0).min(1).sliderMax(24).build());

    private final Setting<Double> wallProbeDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("wall-probe-distance")
        .description("Distance to probe for nearby walls around the target. Used to pick the open direction.")
        .defaultValue(3.0).min(1).sliderMax(3).build());

    private final Setting<AimTarget> aimTarget = sgGeneral.add(new EnumSetting.Builder<AimTarget>()
        .name("aim-target")
        .description("Which point of the target hitbox to aim at during dive: top face center, hitbox center, or bottom face center.")
        .defaultValue(AimTarget.BottomCenter)
        .build());

    private final Setting<Boolean> debugHud = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show current stage and state on the notification HUD (one line, below all notifications).")
        .defaultValue(false).build());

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

    private final Setting<Integer> targetScanCount = sgTargeting.add(new IntSetting.Builder()
        .name("target-scan-count")
        .description("How many nearest entities to check for a clear line of sight before giving up.")
        .defaultValue(10).min(1).sliderMax(20).build());

    // -------- Aim --------
    private final Setting<Double> aimSmooth = sgAim.add(new DoubleSetting.Builder()
        .name("aim-smooth")
        .description("Aim smoothing for all phases (0.1 = very smooth, 1.0 = instant).")
        .defaultValue(0.3).min(0.1).max(1.0).sliderRange(0.1, 1.0).build());

    // -------- Timing --------
    private final Setting<Integer> actionHoldTicks = sgTiming.add(new IntSetting.Builder()
        .name("action-hold-ticks")
        .description("Ticks to hold right-click for equipping armor / launching fireworks. Keep at 1.")
        .defaultValue(1).min(1).sliderMax(2).build());

    private final Setting<Integer> minFireworkInterval = sgTiming.add(new IntSetting.Builder()
        .name("min-firework-interval")
        .description("Minimum ticks between firework launches (debounce).")
        .defaultValue(10).min(1).sliderMax(60).build());

    private final Setting<Integer> diveAimDelayTicks = sgTiming.add(new IntSetting.Builder()
        .name("dive-aim-delay-ticks")
        .description("Ticks to wait after entering dive before starting to aim at the target.")
        .defaultValue(1).min(1).sliderMax(10).build());

    private final Setting<Integer> chestStopTicks = sgTiming.add(new IntSetting.Builder()
        .name("chest-stop-ticks")
        .description("Ticks to hold the chestplate after reaching climb height (to cancel gliding) before switching back to elytra.")
        .defaultValue(1).min(1).sliderMax(10).build());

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

    private int fireworkCooldown = 0;

    private boolean weEnabledKillAura = false;
    private boolean weEnabledAttributeSwap = false;
    private int attackingTicks = 0;
    private int diveTicks = 0;

    private boolean gtJumped = false;
    private int gtTick = 0;

    private int chestTick = 0;
    private int dteTick = 0;

    private int windRisingTick = 0;
    private boolean windRisingSwitched = false;
    private int windRisingElytraTick = 0;
    private double windRisingPeakVy = 0;

    private boolean wasLaunchedDuringAttack = false;

    private double climbTargetY = Double.NaN;

    // ---- Debug HUD ----
    private boolean wasDebugOn = false;

    public FireworkMace() {
        super(Categories.Combat, "firework-mace",
            "全自动烟花重锤：地面起飞、抬升、切甲刹停、重新滑翔、俯冲、攻击、风爆循环。");
    }

    // ------------------------------------------------------------------

    @Override
    public void onActivate() {
        StealthNotificationHud.clearDebugText("firework-mace");
        wasDebugOn = false;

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
        StealthNotificationHud.clearDebugText("firework-mace");
        wasDebugOn = false;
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
        fireworkCooldown = 0;
        attackingTicks = 0;
        diveTicks = 0;
        gtJumped = false;
        gtTick = 0;
        chestTick = 0;
        dteTick = 0;
        windRisingTick = 0;
        windRisingSwitched = false;
        windRisingElytraTick = 0;
        windRisingPeakVy = 0;
        wasLaunchedDuringAttack = false;
        climbTargetY = Double.NaN;
    }

    private void startGroundTakeoff() {
        gtJumped = false;
        gtTick = 0;
        climbTargetY = Double.NaN;
        stage = Stage.GroundTakeoff;
    }

    private void enterWindRising() {
        windRisingTick = 0;
        windRisingSwitched = false;
        windRisingElytraTick = 0;
        windRisingPeakVy = 0;
        wasLaunchedDuringAttack = false;
        stage = Stage.WindRising;
    }

    private void decideNextAfterKillAura() {
        Aim.stopLooking();

        if (target == null || !isValidTarget(target)) {
            target = null;
            stage = Stage.Idle;
            return;
        }

        if (wasLaunchedDuringAttack) {
            enterWindRising();
        } else {
            if (mc.options != null) mc.options.jumpKey.setPressed(false);
            startGroundTakeoff();
        }
    }

    // ------------------------------------------------------------------

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        try {
            tickInternal();
        } finally {
            updateDebugHud();
        }
    }

    private void tickInternal() {
        if (mc.player == null || mc.world == null || mc.interactionManager == null || mc.options == null) return;
        if (!mc.player.isAlive()) { resetState(); return; }

        if (fireworkCooldown > 0) fireworkCooldown--;

        if (stage != Stage.GroundTakeoff && stage != Stage.Idle && mc.player.isOnGround()) {
            disableKillAura();
            Aim.stopLooking();
            releaseKeys();

            switching = false;
            actionTicks = 0;
            pendingPrevSlot = -1;

            resetState();
            target = findTarget();
            if (target == null) return;
            startGroundTakeoff();
            return;
        }

        if (switching && stage != Stage.GroundTakeoff) {
            if (actionTicks > 0 && --actionTicks == 0) {
                mc.options.useKey.setPressed(false);
                if (swapBack.get() && pendingPrevSlot != -1) {
                    mc.player.getInventory().setSelectedSlot(pendingPrevSlot);
                }
                switching = false;
                pendingPrevSlot = -1;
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
        if (mc.player == null) return;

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
        if (mc.player == null || mc.options == null) return;

        if (mc.player.isGliding()) {
            mc.options.jumpKey.setPressed(false);
            gtJumped = false;
            gtTick = 0;
            stage = Stage.Climbing;
            return;
        }

        if (!gtJumped && !mc.player.isOnGround()) {
            tickAirborneRestart();
            return;
        }

        if (!gtJumped) {
            if (isElytraEquipped()) {
                mc.options.jumpKey.setPressed(true);
            } else {
                int slot = findElytraInHotbar();
                if (slot < 0) {
                    stage = Stage.Idle;
                    return;
                }
                mc.player.getInventory().setSelectedSlot(slot);
                mc.options.useKey.setPressed(true);
                mc.options.jumpKey.setPressed(true);
            }
            gtJumped = true;
            gtTick = 0;
            return;
        }

        gtTick++;

        if (gtTick == 1) {
            mc.options.useKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return;
        }

        if (!isElytraEquipped()) {
            if (gtTick % 8 == 1) {
                int slot = findElytraInHotbar();
                if (slot >= 0) {
                    mc.player.getInventory().setSelectedSlot(slot);
                    mc.options.useKey.setPressed(true);
                }
            } else if (gtTick % 8 == 2) {
                mc.options.useKey.setPressed(false);
            }

            if (gtTick > 40) {
                mc.options.useKey.setPressed(false);
                gtJumped = false;
                gtTick = 0;
            }
            return;
        }

        if (!mc.player.isOnGround()) {
            mc.options.jumpKey.setPressed(true);
        } else {
            // 按 1 tick、松 2 tick，每秒约 6.7 次起跳
            mc.options.jumpKey.setPressed(gtTick % 3 == 2);
        }

        if (gtTick > 80) {
            mc.options.jumpKey.setPressed(false);
            gtJumped = false;
            gtTick = 0;
            stage = Stage.Idle;
        }
    }

    private void tickAirborneRestart() {
        if (mc.player == null || mc.options == null) return;

        gtTick++;

        if (!isElytraEquipped()) {
            int phase = gtTick % 8;
            if (phase == 1) {
                int slot = findElytraInHotbar();
                if (slot < 0) {
                    mc.options.useKey.setPressed(false);
                    stage = Stage.Idle;
                    gtTick = 0;
                    return;
                }
                if (mc.player.getInventory().getSelectedSlot() != slot) {
                    mc.player.getInventory().setSelectedSlot(slot);
                }
                mc.options.useKey.setPressed(true);
            } else if (phase == 2) {
                mc.options.useKey.setPressed(false);
            } else if (gtTick > 80) {
                mc.options.useKey.setPressed(false);
                stage = Stage.Idle;
                gtTick = 0;
            }
            return;
        }

        mc.options.useKey.setPressed(false);

        if (!mc.player.isOnGround()) {
            mc.options.jumpKey.setPressed(true);
        } else {
            if (gtTick > 10) {
                mc.options.jumpKey.setPressed(true);
            }
        }

        if (gtTick > 120) {
            mc.options.jumpKey.setPressed(false);
            stage = Stage.Idle;
            gtTick = 0;
        }
    }

    // ------------------------------------------------------------------

    private void tickClimbing() {
        if (mc.player == null || target == null) return;

        if (!mc.player.isGliding()) {
            startGroundTakeoff();
            return;
        }

        if (Double.isNaN(climbTargetY)) {
            climbTargetY = target.getY();
        }

        double dx = target.getX() - mc.player.getX();
        double dz = target.getZ() - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        boolean playerCeiling = isCeilingBlocked(mc.player, ceilingCheckHeight.get());
        boolean targetCeiling = isCeilingBlocked(target, ceilingCheckHeight.get());

        Vec3d openDir = findOpenDirectionFromTarget(target);
        boolean targetWalled = openDir != null;

        float targetYaw;
        float targetPitch;

        if (targetCeiling || targetWalled) {
            targetYaw = openDir != null ? yawTo(openDir.x, openDir.z) : yawTo(dx, dz);
            targetPitch = -45f;
        } else if (playerCeiling) {
            targetYaw = yawTo(dx, dz);
            targetPitch = -45f;
        } else {
            ClimbAngle angle = horizontalDist < maxRaiseDistance.get()
                ? closeClimbAngle.get() : farClimbAngle.get();
            targetYaw = yawTo(dx, dz);
            targetPitch = angle == ClimbAngle.StraightUp ? -90f : -45f;
        }

        aimAtDirection(targetYaw, targetPitch, aimSmooth.get().floatValue());

        double heightGain = mc.player.getY() - climbTargetY;
        if (heightGain > heightThreshold.get()) {
            chestTick = 0;
            climbTargetY = Double.NaN;
            stage = Stage.ClimbToChest;
            return;
        }

        if (fireworkCooldown <= 0 && isNotBeingBoostedByFirework()) {
            int slot = findFireworkInHotbar();
            if (slot >= 0) {
                switchAndUse(slot);
                fireworkCooldown = minFireworkInterval.get();
            }
        }
    }

    private Vec3d findOpenDirectionFromTarget(Entity target) {
        if (mc.world == null || target == null) return null;

        double tx = target.getX();
        double ty = target.getY() + target.getHeight() * 0.5;
        double tz = target.getZ();
        Vec3d origin = new Vec3d(tx, ty, tz);

        double probe = wallProbeDistance.get();
        double[] angles = {0, 45, 90, 135, 180, 225, 270, 315};

        double wallX = 0;
        double wallZ = 0;
        int wallCount = 0;

        for (double a : angles) {
            double rad = Math.toRadians(a);
            double dx = Math.cos(rad);
            double dz = Math.sin(rad);
            Vec3d end = origin.add(dx * probe, 0, dz * probe);

            BlockHitResult hit = mc.world.raycast(new RaycastContext(
                origin, end,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                target
            ));

            if (hit.getType() != HitResult.Type.MISS) {
                wallX += dx;
                wallZ += dz;
                wallCount++;
            }
        }

        if (wallCount == 0) return null;

        double openX = -wallX;
        double openZ = -wallZ;
        double len = Math.sqrt(openX * openX + openZ * openZ);

        if (len < 1e-3) return new Vec3d(0, 0, 1);

        return new Vec3d(openX / len, 0, openZ / len);
    }

    private boolean isCeilingBlocked(Entity entity, double height) {
        if (mc.world == null || entity == null) return false;

        Box box = entity.getBoundingBox();
        double y = box.maxY + 0.05;

        double[] xs = { box.minX, box.maxX };
        double[] zs = { box.minZ, box.maxZ };

        for (double x : xs) {
            for (double z : zs) {
                Vec3d start = new Vec3d(x, y, z);
                Vec3d end = start.add(0, height, 0);
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    start, end,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    entity
                ));
                if (hit.getType() != HitResult.Type.MISS) return true;
            }
        }
        return false;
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

    /** Extracted from repeated Math.toDegrees(Math.atan2(-dx, dz)) calls. */
    private float yawTo(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private Vec3d getDiveAimPoint(Entity entity) {
        Box box = entity.getBoundingBox();
        double cx = (box.minX + box.maxX) * 0.5;
        double cz = (box.minZ + box.maxZ) * 0.5;

        return switch (aimTarget.get()) {
            case TopCenter    -> new Vec3d(cx, box.maxY, cz);
            case Center       -> new Vec3d(cx, (box.minY + box.maxY) * 0.5, cz);
            case BottomCenter -> new Vec3d(cx, box.minY, cz);
        };
    }

    // ------------------------------------------------------------------

    private void tickClimbToChest() {
        if (mc.player == null || target == null) return;

        Aim.lookAt(target, aimSmooth.get().floatValue());

        if (!isChestplateEquipped()) {
            int slot = findChestplateInHotbar();
            if (slot < 0) {
                dteTick = 0;
                stage = Stage.DiveToElytra;
                return;
            }
            switchAndUse(slot);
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
        if (mc.player == null || mc.options == null) return;

        if (mc.player.isGliding()) {
            mc.options.jumpKey.setPressed(false);
            dteTick = 0;
            diveTicks = 0;
            stage = Stage.Diving;
            return;
        }

        if (isElytraEquipped()) {
            dteTick++;

            if (!mc.player.isOnGround()) {
                mc.options.jumpKey.setPressed(true);
            } else if (dteTick > 10) {
                mc.options.jumpKey.setPressed(true);
            }

            if (dteTick > 80) {
                mc.options.jumpKey.setPressed(false);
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
        switchAndUse(slot);
    }

    // ------------------------------------------------------------------

    private void tickDiving() {
        if (mc.player == null || target == null) return;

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
            Aim.lookAt(getDiveAimPoint(target), aimSmooth.get().floatValue());
        }

        double dx = mc.player.getX() - target.getX();
        double dz = mc.player.getZ() - target.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);
        double verticalDist = mc.player.getY() - target.getBoundingBox().maxY;

        boolean horizontalOk = horizontalDist < attackRangeHorizontal.get();
        boolean verticalOk   = verticalDist < attackRangeVertical.get() && verticalDist > -1.0;

        boolean rising       = mc.player.getVelocity().y > 0.05;
        boolean risingBlock  = requireNotRising.get() && rising;

        if (horizontalOk && verticalOk && !risingBlock) {
            attackingTicks = 0;
            wasLaunchedDuringAttack = false;

            if (isChestplateEquipped()) {
                enableKillAura();
                Aim.stopLooking();
                stage = Stage.Attacking;
                return;
            }

            if (!switching) {
                int slot = findChestplateInHotbar();
                if (slot >= 0) {
                    enableKillAura();
                    Aim.stopLooking();
                    switchAndUse(slot);
                }
            }
            return;
        }

        if (fireworkCooldown <= 0 && isNotBeingBoostedByFirework()) {
            boolean targetAbovePlayer = target.getY() > mc.player.getY();
            if (!targetAbovePlayer) {
                int slot = findFireworkInHotbar();
                if (slot >= 0) {
                    switchAndUse(slot);
                    fireworkCooldown = minFireworkInterval.get();
                }
            }
        }
    }

    // ------------------------------------------------------------------

    private void tickAttacking() {
        if (mc.player == null) return;

        if (target == null || !isValidTarget(target)) {
            Aim.stopLooking();
            target = null;
            disableKillAura();
            stage = Stage.Idle;
            return;
        }

        attackingTicks++;

        if (mc.player.getVelocity().y > 0.05) {
            wasLaunchedDuringAttack = true;
        }

        if (mc.player.isOnGround()) {
            disableKillAura();
            target = null;
            Aim.stopLooking();
            stage = Stage.Idle;
            return;
        }

        if (attackingTicks < minAttackTicks.get()) {
            if (disableOnAttack.get()) toggle();
            return;
        }

        disableKillAura();
        decideNextAfterKillAura();
    }

    // ------------------------------------------------------------------

    private void tickWindRising() {
        if (mc.player == null || mc.options == null) return;

        windRisingTick++;

        if (mc.player.isOnGround() && windRisingTick > 5) {
            stage = Stage.Idle;
            return;
        }

        if (mc.player.isGliding() && windRisingSwitched) {
            mc.options.jumpKey.setPressed(false);
            diveTicks = 0;
            stage = Stage.Diving;
            return;
        }

        if (target != null) {
            Aim.lookAt(target, aimSmooth.get().floatValue());
        }

        double vy = mc.player.getVelocity().y;

        if (!windRisingSwitched) {
            if (isElytraEquipped() && windRisingTick < 5) {
                int chestSlot = findChestplateInHotbar();
                if (chestSlot >= 0 && !switching) {
                    switchAndUse(chestSlot);
                }
                return;
            }

            if (Math.abs(vy) > windRisingPeakVy) {
                windRisingPeakVy = Math.abs(vy);
            }

            boolean everRising = windRisingPeakVy > 0.2;
            boolean lowMomentum = everRising && Math.abs(vy) < windRiseMinMomentum.get();
            boolean timeout = windRisingTick > windRisingTimeout.get();

            if (!lowMomentum && !timeout) return;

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
            switchAndUse(slot);
            windRisingSwitched = true;
            windRisingElytraTick = 0;
            return;
        }

        windRisingElytraTick++;

        if (!isElytraEquipped()) {
            if (windRisingElytraTick > 30) {
                mc.options.jumpKey.setPressed(false);
                stage = Stage.Idle;
            }
            return;
        }

        if (windRisingElytraTick < 2) return;

        if (!mc.player.isOnGround()) {
            mc.options.jumpKey.setPressed(true);
        } else if (windRisingElytraTick > 10) {
            mc.options.jumpKey.setPressed(true);
        }

        if (windRisingElytraTick > 80) {
            mc.options.jumpKey.setPressed(false);
            stage = Stage.Idle;
        }
    }

    // ------------------------------------------------------------------

    private void switchAndUse(int slot) {
        if (switching) return;
        if (mc.player == null || mc.options == null) return;

        mc.options.useKey.setPressed(false);

        switching = true;
        pendingPrevSlot = mc.player.getInventory().getSelectedSlot();

        mc.player.getInventory().setSelectedSlot(slot);
        mc.options.useKey.setPressed(true);
        actionTicks = Math.max(1, actionHoldTicks.get());
    }

    private boolean isNotBeingBoostedByFirework() {
        if (mc.player == null || mc.world == null) return true;

        double maxDistSq = 1.5 * 1.5;
        Box search = mc.player.getBoundingBox().expand(2.0);

        for (Entity e : mc.world.getOtherEntities(mc.player, search)) {
            if (!(e instanceof FireworkRocketEntity firework)) continue;
            if (firework.wasShotAtAngle()) continue;
            if (mc.player.squaredDistanceTo(firework) <= maxDistSq) return false;
        }
        return true;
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

    // ------------------------------------------------------------------

    private Entity findTarget() {
        List<Entity> list = new ArrayList<>();
        TargetUtils.getList(list, this::isValidTarget, SortPriority.LowestDistance, targetScanCount.get());
        if (list.isEmpty()) return null;

        for (Entity e : list) {
            if (hasLineOfSight(e)) return e;
        }
        return list.getFirst();
    }

    private boolean isValidTarget(Entity entity) {
        if (mc.player == null) return false;
        if (entity == mc.player) return false;
        if (!entity.isAlive()) return false;
        if (entity instanceof LivingEntity le && le.isDead()) return false;
        if (entity instanceof PlayerEntity p && !Friends.get().shouldAttack(p)) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if (ignoreInvisible.get() && entity.isInvisible()) return false;
        return !(mc.player.distanceTo(entity) > targetRange.get());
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
        BlockHitResult hit = mc.world.raycast(new RaycastContext(
            eye, center,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        if (hit.getType() == HitResult.Type.MISS) return true;
        double blockDist = eye.squaredDistanceTo(hit.getPos());
        double targetDist = eye.squaredDistanceTo(center);
        return blockDist >= targetDist - 1e-3;
    }

    // ------------------------------------------------------------------

    private void enableKillAura() {
        KillAura ka = Modules.get().get(KillAura.class);
        if (ka != null && !ka.isActive()) {
            ka.toggle();
            weEnabledKillAura = true;
        }
        enableAttributeSwap();
    }

    private void disableKillAura() {
        if (!weEnabledKillAura) {
            disableAttributeSwap();
            return;
        }

        KillAura ka = Modules.get().get(KillAura.class);
        if (ka != null && ka.isActive()) {
            ka.toggle();
        }
        weEnabledKillAura = false;
        disableAttributeSwap();
    }

    private void enableAttributeSwap() {
        AttributeSwap as = Modules.get().get(AttributeSwap.class);
        if (as != null && !as.isActive()) {
            as.toggle();
            weEnabledAttributeSwap = true;
        }
    }

    private void disableAttributeSwap() {
        if (!weEnabledAttributeSwap) return;
        AttributeSwap as = Modules.get().get(AttributeSwap.class);
        if (as != null && as.isActive()) {
            as.toggle();
        }
        weEnabledAttributeSwap = false;
    }

    // ------------------------------------------------------------------
    // Debug HUD

    private void updateDebugHud() {
        if (!debugHud.get()) {
            if (wasDebugOn) {
                StealthNotificationHud.clearDebugText("firework-mace");
                wasDebugOn = false;
            }
            return;
        }
        wasDebugOn = true;

        if (mc.player == null) return;
        StealthNotificationHud.setDebugText("firework-mace", buildDebugText());
    }

    private Text buildDebugText() {
        if (mc.player == null) return Text.literal("FireworkMace");

        MutableText t = Text.literal("§7[§bFM§7] ").append(stageText());

        if (target != null && isValidTarget(target)) {
            t.append(Text.literal(" §7| §e").append(target.getName()));
            t.append(Text.literal(String.format(" §7| §f%.1fm",
                mc.player.distanceTo(target))));
        } else {
            t.append(Text.literal(" §7| §8No target"));
        }

        if (fireworkCooldown > 0) {
            t.append(Text.literal(" §7| §fFW§8:§e" + fireworkCooldown));
        }
        if (switching) {
            t.append(Text.literal(" §7| §dSW"));
        }
        if (mc.player.isGliding()) {
            t.append(Text.literal(" §7| §bGLD"));
        }
        if (mc.player.isOnGround()) {
            t.append(Text.literal(" §7| §aGND"));
        }

        return t;
    }

    private Text stageText() {
        Formatting color = switch (stage) {
            case Idle          -> Formatting.GRAY;
            case GroundTakeoff -> Formatting.YELLOW;
            case Climbing      -> Formatting.AQUA;
            case ClimbToChest  -> Formatting.GOLD;
            case DiveToElytra  -> Formatting.LIGHT_PURPLE;
            case Diving        -> Formatting.BLUE;
            case Attacking     -> Formatting.RED;
            case WindRising    -> Formatting.GREEN;
        };
        return Text.literal(stage.name()).formatted(color);
    }
}
