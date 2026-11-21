/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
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
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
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

    // 长矛加成（Wiki 固定值）
    private static final double SPEAR_RANGE_BONUS = 1.5;
    private static final double SPEAR_STAB_HITBOX_EXPANSION = 0.125;

    // 下落猛击高度阈值
    private static final float FALL_SMASH_THRESHOLD = 1.5f;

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
        .description("Rotation speed for Vanilla mode (higher = faster).")
        .defaultValue(3)
        .min(1)
        .sliderMax(10)
        .visible(() -> rotation.get() != RotationMode.None)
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

    // ★ 调试开关
    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show KillAura status on the notification HUD (one persistent line below all notifications).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Double> fov = sgTargeting.add(new DoubleSetting.Builder()
        .name("fov")
        .description("Rotation FOV. Only rotate when target is within yaw/pitch FOV.")
        .defaultValue(90)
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

    private int risingTicks = 0;

    // 下落攻击状态追踪
    private boolean fallAttackExecuted = false;
    private boolean fallAttackShieldDouble = false;

    // 长矛状态追踪：只有主手连续持有长矛 1 tick 以上，长矛加成才会生效
    private boolean heldSpearLastTick = false;
    private boolean spearBonusActive = false;

    // 追踪每个数字键上一 tick 是否处于按下状态
    private final boolean[] hotbarKeyLastState = new boolean[9];

    // ---- Debug HUD ----
    private static final String DEBUG_KEY = "kill-aura";
    private boolean wasDebugOn = false;

    public KillAura() {
        super(Categories.Combat, "kill-aura", "Attacks specified entities around you.");
    }

    @Override
    public void onActivate() {
        previousSlot = -1;
        swapped = false;
        risingTicks = 0;
        fallAttackExecuted = false;
        fallAttackShieldDouble = false;
        heldSpearLastTick = false;
        spearBonusActive = false;
        for (int i = 0; i < 9; i++) hotbarKeyLastState[i] = false;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        stopAttacking();
        targets.clear();

        if (mc.options != null) {
            for (int i = 0; i < 9; i++) {
                mc.options.hotbarKeys[i].setPressed(false);
            }
        }
        for (int i = 0; i < 9; i++) hotbarKeyLastState[i] = false;
        fallAttackExecuted = false;
        fallAttackShieldDouble = false;
        heldSpearLastTick = false;
        spearBonusActive = false;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    // ---- 统一的实体过滤方法 ----
    private boolean isValidTarget(Entity entity) {
        if (mc.player == null || mc.getCameraEntity() == null) return false;

        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;

        if ((entity instanceof LivingEntity living && living.isDead()) || !entity.isAlive()) return false;

        if (entity instanceof PlayerEntity player && !Friends.get().shouldAttack(player)) return false;

        if (!entities.get().contains(entity.getType())) return false;

        if (ignoreInvisible.get() && entity.isInvisible()) return false;

        // 距离检查（含长矛加成 + 碰撞箱膨胀）
        Box hitbox = getAttackBox(entity);
        double effectiveRange = range.get() + getSpearRangeBonus();
        return PlayerUtils.isWithin(
            MathHelper.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
            MathHelper.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
            MathHelper.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
            effectiveRange
        );
    }

    private double getSpearRangeBonus() {
        if (!spearBonusActive) return 0;
        return SPEAR_RANGE_BONUS;
    }

    private double getHitboxExpansion() {
        if (!spearBonusActive) return 0;
        return SPEAR_STAB_HITBOX_EXPANSION;
    }

    private Box getAttackBox(Entity entity) {
        Box box = entity.getBoundingBox();
        double expansion = getHitboxExpansion();
        return expansion > 0 ? box.expand(expansion) : box;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        try {
            tickInternal();
        } finally {
            updateDebugHud();
        }
    }

    private void tickInternal() {
        if (mc.player == null || mc.world == null || mc.interactionManager == null || mc.options == null) {
            return;
        }

        // 在 tick 开始时计算长矛加成是否生效
        spearBonusActive = heldSpearLastTick && isHoldingSpear();

        // ---- 追踪上升持续时间与下落状态 ----
        if (mc.player.fallDistance > 0) {
            risingTicks = 0;
        } else if (!mc.player.isOnGround()) {
            risingTicks++;
        } else {
            risingTicks = 0;
        }

        // ---- 重置下落攻击状态 ----
        if (mc.player.fallDistance <= 0.0F || mc.player.isOnGround()) {
            fallAttackExecuted = false;
            fallAttackShieldDouble = false;
        }

        // ---- 数字键：只在“按下瞬间”切换一次；长按不重复 ----
        for (int i = 0; i < 9; i++) {
            KeyBinding key = mc.options.hotbarKeys[i];
            boolean pressedNow = key.isPressed();

            if (pressedNow && !hotbarKeyLastState[i]) {
                mc.player.getInventory().setSelectedSlot(i);
            }

            hotbarKeyLastState[i] = pressedNow;

            key.setPressed(false);
        }

        // ---- 下落超过 1.5 格时自动切换到长矛 ----
        if (mc.player.fallDistance > FALL_SMASH_THRESHOLD && !isHoldingSpear()) {
            int spearSlot = findSpearInHotbar();
            if (spearSlot != -1) {
                mc.player.getInventory().setSelectedSlot(spearSlot);
            }
        }

        // ---- 原有 KillAura 逻辑 ----
        if (!isValidGameState()) {
            stopAttacking();
        } else {
            targets.clear();
            TargetUtils.getList(targets, this::isValidTarget, SortPriority.ClosestAngle, MAX_TARGETS);
            if (targets.isEmpty()) {
                stopAttacking();
            } else {
                Entity primary = targets.getFirst();
                performAutoSwitch();

                if (!acceptableWeapon(mc.player.getMainHandStack())) {
                    stopAttacking();
                } else {
                    attacking = true;
                    handleAim(primary);

                    if (delayCheck()) {
                        performAttacks();
                    }
                }
            }
        }

        // 在 tick 末尾更新持有状态，供下一 tick 使用
        heldSpearLastTick = isHoldingSpear();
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

    private void handleAim(Entity target) {
        if (mc.player == null) return;
        switch (rotation.get()) {
            case Vanilla -> {
                if (onlyOnFall.get() && !(mc.player.fallDistance > 1.5f)) {
                    Aim.stopLooking();
                    return;
                }
                if (!isWithinFov(target)) {
                    Aim.stopLooking();
                    return;
                }
                float smooth = MathHelper.clamp(rotationSpeed.get() / 10f, 0.1f, 1.0f);
                Aim.lookAt(target, smooth);
            }
            case None -> Aim.stopLooking();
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

    private Entity getBestLookTarget() {
        if (mc.player == null) return null;
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(3.0 + getSpearRangeBonus()));
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (Entity target : targets) {
            Box box = getAttackBox(target);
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

        boolean isFalling = mc.player.fallDistance > 1.5f;

        if (isFalling) {
            if (!fallAttackExecuted) {
                boolean targetBlocking = target instanceof LivingEntity living && living.isBlocking();
                if (targetBlocking) {
                    fallAttackShieldDouble = true;
                }
                fallAttackExecuted = true;
            } else {
                if (fallAttackShieldDouble) {
                    fallAttackShieldDouble = false;
                } else {
                    return;
                }
            }
        }

        if (preferCriticals.get()
            && !mc.player.isClimbing()
            && !mc.player.isInFluid()
            && !mc.player.isRiding()
            && mc.player.fallDistance <= 0.0F) {
            boolean forceAttack = mc.player.isOnGround() || risingTicks > 10;
            if (!forceAttack) return;
        }

        mc.interactionManager.attackEntity(mc.player, target);
        mc.player.swingHand(Hand.MAIN_HAND);
        hitTimer = 0;
    }

    private boolean isHoldingSpear() {
        if (mc.player == null) return false;
        return mc.player.getMainHandStack().isIn(ItemTags.SPEARS);
    }

    private int findSpearInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isIn(ItemTags.SPEARS)) {
                return i;
            }
        }
        return -1;
    }

    private boolean isWithinFov(Entity entity) {
        if (mc.player == null) return false;
        double fovValue = fov.get();
        if (fovValue >= 180) return true;

        Vec3d eye = mc.player.getEyePos();

        Box box = entity.getBoundingBox();
        Vec3d targetCenter = new Vec3d(
            (box.minX + box.maxX) * 0.5,
            (box.minY + box.maxY) * 0.5,
            (box.minZ + box.maxZ) * 0.5
        );

        Vec3d toTarget = targetCenter.subtract(eye);

        if (toTarget.lengthSquared() < 1e-6) return true;

        double dx = toTarget.x;
        double dy = toTarget.y;
        double dz = toTarget.z;

        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double targetPitch = -Math.toDegrees(Math.atan2(dy, horizontal));

        double playerYaw = mc.player.getYaw();
        double playerPitch = mc.player.getPitch();

        double yawDiff = Math.abs(MathHelper.wrapDegrees((float)(targetYaw - playerYaw)));
        double pitchDiff = Math.abs(targetPitch - playerPitch);

        return yawDiff <= fovValue && pitchDiff <= fovValue;
    }

    private void stopAttacking() {
        if (!attacking) return;
        attacking = false;
        Aim.stopLooking();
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

    // ================================================================
    //  Debug HUD
    // ================================================================

    private void updateDebugHud() {
        if (!debug.get()) {
            if (wasDebugOn) {
                StealthNotificationHud.clearDebugText(DEBUG_KEY);
                wasDebugOn = false;
            }
            return;
        }
        wasDebugOn = true;

        if (mc.player == null) return;
        StealthNotificationHud.setDebugText(DEBUG_KEY, buildDebugText());
    }

    private Text buildDebugText() {
        if (mc.player == null) return Text.literal("KillAura");

        MutableText t = Text.literal("§7[§bKA§7] ");

        // 状态
        t.append(Text.literal(attacking ? "§aAtk" : "§8Idle"));

        // 目标
        Entity primary = targets.isEmpty() ? null : targets.getFirst();
        if (primary != null) {
            double dist = mc.player.distanceTo(primary);
            String hpStr = primary instanceof LivingEntity le
                ? String.format(" §f%.0fHP", le.getHealth())
                : "";
            boolean inFov = isWithinFov(primary);
            String fovTag = inFov ? "§aFOV" : "§cFOV";
            t.append(Text.literal(String.format(" §7| Tgt §e%s §7%.1fm%s §7| %s",
                abbreviate(primary.getName().getString(), 12), dist, hpStr, fovTag)));
        } else {
            t.append(Text.literal(" §7| §8No target"));
        }

        // 手持
        ItemStack held = mc.player.getMainHandStack();
        int heldSlot = mc.player.getInventory().getSelectedSlot() + 1;
        String heldName = held.isEmpty() ? "§8Empty" : "§e" + abbreviate(held.getName().getString(), 12);
        t.append(Text.literal(" §7| Hold " + heldName + "§7@" + heldSlot));

        // 长矛加成
        if (spearBonusActive) {
            t.append(Text.literal(" §7| §dSP+"));
        }

        // 下落
        // 下落
        double fall = mc.player.fallDistance;
        if (fall > 0.01) {
            String fallTag = fallAttackExecuted ? "§cFALL" : "§eFALL";
            t.append(Text.literal(String.format(" §7| %s%.1f", fallTag, fall)));
        }

        // 冷却
        if (customDelay.get()) {
            int max = Math.max(1, hitDelay.get());
            String cdColor = hitTimer >= max ? "§a" : "§e";
            t.append(Text.literal(" §7| CD " + cdColor + hitTimer + "§7/§f" + max));
        } else {
            float delay = 0.5f;
            if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);
            float cd = mc.player.getAttackCooldownProgress(delay);
            String cdColor = cd >= 1.0f ? "§a" : "§e";
            t.append(Text.literal(String.format(" §7| CD %s%.2f", cdColor, cd)));
        }

        return t;
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    public enum AttackItems {
        Weapons,
        All
    }

    public enum RotationMode {
        Vanilla,
        None
    }
}
