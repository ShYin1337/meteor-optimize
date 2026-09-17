/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.*;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.*;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class KillAura extends Module {
    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgTiming    = settings.createGroup("Timing");

    private static final int MAX_TARGETS = 1;

    // 设置项
    private final Setting<AttackItems> attackWhenHolding = sgGeneral.add(new EnumSetting.Builder<AttackItems>()
        .name("attack-when-holding")
        .description("Only attacks when a specified item is in your hand.")
        .defaultValue(AttackItems.All)
        .build()
    );

    private final Setting<List<Item>> weapons = sgGeneral.add(new ItemListSetting.Builder()
        .name("selected-weapon-types")
        .description("Which weapon types to use.")
        .defaultValue(Items.DIAMOND_SWORD, Items.DIAMOND_AXE)
        .filter(FILTER::contains)
        .visible(() -> attackWhenHolding.get() == AttackItems.Weapons)
        .build()
    );

    private final Setting<RotationMode> rotation = sgGeneral.add(new EnumSetting.Builder<RotationMode>()
        .name("rotate")
        .description("How to rotate towards the target.")
        .defaultValue(RotationMode.Vanilla)
        .build()
    );

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("attack-range")
        .description("Attack range (we think you shouldn't set this to 3.000, as it can cause GrimAC to report reach when turning too fast)")
        .defaultValue(2.97)
        .min(0)
        .sliderMax(3)
        .build()
    );

    private final Setting<Integer> rotationSpeed = sgGeneral.add(new IntSetting.Builder()
        .name("rotation-speed")
        .description("Rotation speed for OnHit mode (higher = faster).")
        .defaultValue(3)
        .min(1)
        .sliderMax(10)
        .visible(() -> rotation.get() != RotationMode.None)
        .build()
    );

    private final Setting<Integer> overShoot = sgGeneral.add(new IntSetting.Builder()
        .name("rotation-over-shoot")
        .description("More rotation fov.")
        .defaultValue(0)
        .min(0)
        .sliderMax(30)
        .visible(() -> rotation.get() == RotationMode.OnHit)
        .build()
    );

    private final Setting<Boolean> autoSwitch = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-switch")
        .description("Switches to a suitable weapon when attacking.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Switches back to previous slot after attacking.")
        .defaultValue(false)
        .visible(autoSwitch::get)
        .build()
    );

    private final Setting<Boolean> onlyOnLook = sgGeneral.add(new BoolSetting.Builder()
        .name("only-looking")
        .description("Only attacks when looking directly at the entity.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> ignoreWallsOnLook = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-walls")
        .description("Should we check the blocks obstruction between the entities you're looking at?")
        .defaultValue(false)
        .visible(onlyOnLook::get)
        .build()
    );

    private final Setting<Boolean> onlyOnFall = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate while falling")
        .description("Do we only rotate when the fall height exceeds 1.5?")
        .defaultValue(false)
        .visible(() -> rotation.get() == RotationMode.Vanilla)
        .build()
    );

    private final Setting<Double> fov = sgTargeting.add(new DoubleSetting.Builder()
        .name("fov")
        .description("Attack FOV (0-180). Actual search angle is 2x this value.")
        .defaultValue(180)
        .min(0)
        .max(180)
        .sliderRange(0, 180)
        .build()
    );

    private final Setting<Boolean> ignoreInvisible = sgTargeting.add(new BoolSetting.Builder()
        .name("ignore-invisible")
        .description("Does not attack invisible entities (e.g., players under invisibility potion effect).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Entities to attack.")
        .onlyAttackable()
        .defaultValue(EntityType.PLAYER)
        .build()
    );

    private final Setting<Boolean> pauseOnUse = sgTiming.add(new BoolSetting.Builder()
        .name("pause-on-use")
        .description("Does not attack while using an item or breaking a block.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> tpsSync = sgTiming.add(new BoolSetting.Builder()
        .name("TPS-sync")
        .description("Syncs attack delay with server TPS.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> customDelay = sgTiming.add(new BoolSetting.Builder()
        .name("custom-delay")
        .description("Use a custom attack delay instead of the vanilla cooldown.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> hitDelay = sgTiming.add(new IntSetting.Builder()
        .name("hit-delay")
        .description("Custom delay in ticks.")
        .defaultValue(1)
        .min(0)
        .sliderMax(10)
        .visible(customDelay::get)
        .build()
    );

    private final Setting<Boolean> preferCriticals = sgTiming.add(new BoolSetting.Builder()
        .name("prefer-criticals")
        .description("Should we delay this attack when the Y coordinate rises?")
        .defaultValue(true)
        .build()
    );

    private static final ArrayList<Item> FILTER = new ArrayList<>(List.of(
        Items.DIAMOND_SWORD, Items.DIAMOND_AXE, Items.DIAMOND_PICKAXE,
        Items.DIAMOND_SHOVEL, Items.DIAMOND_HOE, Items.MACE,
        Items.DIAMOND_SPEAR, Items.TRIDENT
    ));

    private final List<Entity> targets = new ArrayList<>();
    private int switchTimer, hitTimer;
    private boolean wasPathing = false;
    public boolean attacking, swapped;
    public static int previousSlot;

    private boolean onHitBusy = false;
    private int risingTicks = 0;

    // 追踪每个数字键上一 tick 是否处于按下状态，用于区分“按下瞬间”与“长按”
    private final boolean[] hotbarKeyLastState = new boolean[9];

    public KillAura() {
        super(Categories.Combat, "kill-aura", "Attacks specified entities around you.");
    }

    @Override
    public void onActivate() {
        previousSlot = -1;
        swapped = false;
        onHitBusy = false;
        risingTicks = 0;
        // 重置按键状态追踪
        for (int i = 0; i < 9; i++) hotbarKeyLastState[i] = false;
    }

    @Override
    public void onDeactivate() {
        Rotations.stopLooking();
        stopAttacking();
        targets.clear();

        // 重置所有快捷栏按键状态
        if (mc.options != null) {
            for (int i = 0; i < 9; i++) {
                mc.options.hotbarKeys[i].setPressed(false);
            }
        }
        for (int i = 0; i < 9; i++) hotbarKeyLastState[i] = false;
    }

    // ---- 统一的实体过滤方法 ----
    private boolean isValidTarget(Entity entity) {
        // 空引用保护
        if (mc.player == null || mc.getCameraEntity() == null) return false;

        // 排除自己
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;

        // 存活检查
        if ((entity instanceof LivingEntity living && living.isDead()) || !entity.isAlive()) return false;

        // 友好检查
        if (entity instanceof PlayerEntity player && !Friends.get().shouldAttack(player)) return false;

        // 实体类型检查
        if (!entities.get().contains(entity.getType())) return false;

        // 隐身检查
        if (ignoreInvisible.get() && entity.isInvisible()) return false;

        // 视野角度检查
        if (!isWithinFov(entity)) return false;

        // 距离检查
        Box hitbox = entity.getBoundingBox();
        return PlayerUtils.isWithin(
            MathHelper.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
            MathHelper.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
            MathHelper.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
            range.get()
        );
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        // ---- 基础空引用检查 ----
        if (mc.player == null || mc.world == null || mc.interactionManager == null || mc.options == null) {
            return;
        }

        // ---- 追踪上升持续时间 ----
        if (mc.player.fallDistance > 0) {
            risingTicks = 0;
        } else if (!mc.player.isOnGround()) {
            risingTicks++;
        } else {
            risingTicks = 0;
        }

        // ---- 数字键：只在“按下瞬间”切换一次；长按不重复 ----
        for (int i = 0; i < 9; i++) {
            KeyBinding key = mc.options.hotbarKeys[i];
            boolean pressedNow = key.isPressed();

            // 从“未按下”变为“按下”的那一 tick 才切换
            if (pressedNow && !hotbarKeyLastState[i]) {
                mc.player.getInventory().setSelectedSlot(i);
            }

            // 记录当前物理按键状态，供下一 tick 比较
            hotbarKeyLastState[i] = pressedNow;

            // 持续屏蔽原版对本 tick 的响应
            key.setPressed(false);
        }

        // ---- 原有 KillAura 逻辑 ----
        if (!isValidGameState()) {
            stopAttacking();
            return;
        }

        targets.clear();
        TargetUtils.getList(targets, this::isValidTarget, SortPriority.ClosestAngle, MAX_TARGETS);
        if (targets.isEmpty()) {
            stopAttacking();
            return;
        }

        Entity primary = targets.getFirst();
        performAutoSwitch();

        if (!acceptableWeapon(mc.player.getMainHandStack())) {
            stopAttacking();
            return;
        }

        attacking = true;
        handleRotations(primary);

        if (delayCheck()) {
            performAttacks();
        }
    }

    private boolean isValidGameState() {
        if (mc.player == null || mc.interactionManager == null) return false;
        return mc.player.isAlive()
            && PlayerUtils.getGameMode() != GameMode.SPECTATOR
            && !(pauseOnUse.get() && (mc.interactionManager.isBreakingBlock() || mc.player.isUsingItem()));
    }

    private void performAutoSwitch() {
        if (mc.player == null) return;
        if (!autoSwitch.get()) return;

        FindItemResult weaponResult = new FindItemResult(mc.player.getInventory().getSelectedSlot(), -1);
        if (attackWhenHolding.get() == AttackItems.Weapons) {
            weaponResult = InvUtils.find(this::acceptableWeapon, 0, 8);
        }
        if (!swapped) {
            previousSlot = mc.player.getInventory().getSelectedSlot();
            swapped = true;
        }
        InvUtils.swap(weaponResult.slot(), false);
    }

    private boolean acceptableWeapon(ItemStack stack) {
        if (attackWhenHolding.get() == AttackItems.All) return true;
        if (weapons.get().contains(Items.DIAMOND_SWORD) && stack.isIn(ItemTags.SWORDS)) return true;
        if (weapons.get().contains(Items.DIAMOND_AXE) && stack.isIn(ItemTags.AXES)) return true;
        if (weapons.get().contains(Items.DIAMOND_PICKAXE) && stack.isIn(ItemTags.PICKAXES)) return true;
        if (weapons.get().contains(Items.DIAMOND_SHOVEL) && stack.isIn(ItemTags.SHOVELS)) return true;
        if (weapons.get().contains(Items.DIAMOND_HOE) && stack.isIn(ItemTags.HOES)) return true;
        if (weapons.get().contains(Items.MACE) && stack.getItem() instanceof MaceItem) return true;
        if (weapons.get().contains(Items.DIAMOND_SPEAR) && stack.isIn(ItemTags.SPEARS)) return true;
        return weapons.get().contains(Items.TRIDENT) && stack.getItem() instanceof TridentItem;
    }

    private void handleRotations(Entity target) {
        if (mc.player == null) return;
        switch (rotation.get()) {
            case Vanilla -> {
                if (onlyOnFall.get() && !(mc.player.fallDistance > 1.5f)) {
                    Rotations.stopLooking();
                    return;
                }
                float smooth = MathHelper.clamp(rotationSpeed.get() / 10f, 0.1f, 1.0f);
                Rotations.lookAt(target, smooth);
            }
            case OnHit, None -> Rotations.stopLooking();
        }
    }

    private boolean delayCheck() {
        if (mc.player == null) return false;
        if (mc.player.fallDistance > 1.5f) return true;

        if (switchTimer > 0) {
            switchTimer--;
            return false;
        }

        float delay = customDelay.get() ? hitDelay.get() : 0.5f;
        if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);

        if (customDelay.get()) {
            if (hitTimer < delay) {
                hitTimer++;
                return false;
            }
            return true;
        }
        return mc.player.getAttackCooldownProgress(delay) >= 1;
    }

    private void performAttacks() {
        if (mc.player == null) return;
        if (rotation.get() == RotationMode.OnHit) {
            if (!targets.isEmpty() && !onHitBusy) {
                attack(targets.getFirst());
            }
        } else {
            if (onlyOnLook.get()) {
                if (ignoreWallsOnLook.get()) {
                    Entity best = getBestLookTarget();
                    if (best != null) attack(best);
                } else {
                    Entity looked = mc.targetedEntity;
                    if (looked != null && isValidTarget(looked)) {
                        attack(looked);
                    }
                }
            } else {
                for (Entity target : targets) {
                    attack(target);
                }
            }
        }
    }

    private Entity getBestLookTarget() {
        if (mc.player == null) return null;
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(3.0));
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (Entity target : targets) {
            Box box = target.getBoundingBox();
            if (box.raycast(start, end).isPresent()) {
                double distSq = start.squaredDistanceTo(target.getX(), target.getY(), target.getZ());
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = target;
                }
            }
        }
        return best;
    }

    private void attack(Entity target) {
        if (mc.player == null || mc.interactionManager == null) return;

        if (preferCriticals.get()
            && !mc.player.isClimbing()
            && !mc.player.isInFluid()
            && !mc.player.isRiding()
            && mc.player.fallDistance <= 0.0F) {
            boolean forceAttack = mc.player.isOnGround() || risingTicks > 10;
            if (!forceAttack) return;
        }

        if (rotation.get() == RotationMode.OnHit) {
            if (onHitBusy) return;
            onHitBusy = true;

            float prevYaw   = mc.player.getYaw();
            float prevPitch = mc.player.getPitch();

            double targetYaw   = Rotations.getYaw(target);
            double targetPitch = Rotations.getPitch(target);

            long duration = Math.max(1, (11 - rotationSpeed.get()) * 20L);

            Rotations.rotate(targetYaw, targetPitch, 100, true, duration, overShoot.get(), () -> {
                if (mc.player == null || mc.interactionManager == null) return;
                mc.interactionManager.attackEntity(mc.player, target);
                mc.player.swingHand(Hand.MAIN_HAND);
                hitTimer = 0;

                Rotations.rotate(prevYaw, prevPitch, 100, true, duration, () -> onHitBusy = false);
            });
        } else {
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
            hitTimer = 0;
        }
    }

    private boolean isWithinFov(Entity entity) {
        if (mc.player == null) return false;
        double fovValue = fov.get();
        if (fovValue >= 180) return true;

        Vec3d lookVec = mc.player.getRotationVec(1.0f);
        Vec3d toTarget = entity.getEntityPos().subtract(mc.player.getEyePos()).normalize();
        double angleRad = Math.acos(MathHelper.clamp(lookVec.dotProduct(toTarget), -1, 1));
        double angleDeg = Math.toDegrees(angleRad);

        return angleDeg <= fovValue * 2;
    }

    private void stopAttacking() {
        if (!attacking) return;
        attacking = false;
        Rotations.stopLooking();
        onHitBusy = false;
        if (wasPathing) {
            PathManagers.get().resume();
            wasPathing = false;
        }
        if (mc.player != null && swapBack.get() && swapped) {
            InvUtils.swap(previousSlot, false);
            swapped = false;
        }
    }

    public Entity getTarget() {
        return targets.isEmpty() ? null : targets.getFirst();
    }

    public enum AttackItems {
        Weapons,
        All
    }

    public enum RotationMode {
        Vanilla,
        OnHit,
        None
    }
}
