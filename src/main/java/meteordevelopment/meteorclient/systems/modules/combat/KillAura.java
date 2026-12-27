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
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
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
import java.util.Arrays;
import java.util.List;
import java.util.Set;

public class KillAura extends Module {
    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgTiming    = settings.createGroup("Timing");

    private static final int MAX_TARGETS = 1;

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
        .description("Attack range. (Click mode uses vanilla 3.0)")
        .defaultValue(2.97)
        .min(0)
        .sliderMax(3)
        .visible(this::isRangeVisible)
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

    private final Setting<Boolean> imitate = sgGeneral.add(new BoolSetting.Builder()
        .name("imitate")
        .description("Imitate human-like aim: smooth speed noise, lazy pitch, yaw overshoot.")
        .defaultValue(false)
        .visible(() -> rotation.get() == RotationMode.Vanilla)
        .build()
    );

    private final Setting<Double> speedJitter = sgGeneral.add(new DoubleSetting.Builder()
        .name("speed-jitter")
        .description("Smooth speed jitter ratio (±).")
        .defaultValue(0.3)
        .min(0).max(0.5).sliderRange(0, 0.5)
        .visible(() -> rotation.get() == RotationMode.Vanilla && imitate.get())
        .build()
    );

    private final Setting<Double> pitchLazy = sgGeneral.add(new DoubleSetting.Builder()
        .name("pitch-lazy")
        .description("Pitch smooth factor (lower = lazier pitch, only applies once yaw is aligned).")
        .defaultValue(0.1)
        .min(0.01).max(1.0).sliderRange(0.01, 1.0)
        .visible(() -> rotation.get() == RotationMode.Vanilla && imitate.get())
        .build()
    );

    private final Setting<Double> yawOvershoot = sgGeneral.add(new DoubleSetting.Builder()
        .name("yaw-overshoot")
        .description("Yaw overshoot degree when approaching target.")
        .defaultValue(3.0)
        .min(0).max(10).sliderRange(0, 10)
        .visible(() -> rotation.get() == RotationMode.Vanilla && imitate.get())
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
        .defaultValue(true)
        .visible(onlyOnLook::get)
        .build()
    );

    private final Setting<Boolean> onlyOnFall = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate while falling")
        .description("Do we only rotate when the fall height exceeds 1.5?")
        .defaultValue(true)
        .visible(() -> rotation.get() == RotationMode.Vanilla)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show KillAura status on the notification HUD.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Double> fov = sgTargeting.add(new DoubleSetting.Builder()
        .name("fov")
        .description("Rotation FOV.")
        .defaultValue(90)
        .min(0)
        .max(180)
        .sliderRange(0, 180)
        .build()
    );

    private final Setting<Boolean> ignoreInvisible = sgTargeting.add(new BoolSetting.Builder()
        .name("ignore-invisible")
        .description("Does not attack invisible entities.")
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

    private final Setting<Double> attackCharge = sgTiming.add(new DoubleSetting.Builder()
        .name("attack-charge")
        .description("Weapon charge percentage required before attacking (1.0 = 100%).")
        .defaultValue(0.8)
        .min(0.1)
        .max(1.0)
        .sliderRange(0.1, 1.0)
        .build()
    );

    private final Setting<Boolean> preferCriticals = sgTiming.add(new BoolSetting.Builder()
        .name("prefer-criticals")
        .description("Should we delay this attack when the Y coordinate rises?")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> minSprintCancelDistance = sgTiming.add(new DoubleSetting.Builder()
        .name("min-sprint-cancel-distance")
        .description("【已废弃】疾跑攻击时无论下落多少都必须停疾跑，此设置不再起作用，仅为兼容保留。")
        .defaultValue(0.0)
        .min(0.0)
        .max(1.5)
        .sliderRange(0.0, 1.5)
        .build()
    );

    private final Setting<AttackMode> attackMode = sgGeneral.add(new EnumSetting.Builder<AttackMode>()
        .name("attack-mode")
        .description("How attacks are delivered. Packet sends the attack packet directly; Click simulates a real left click on the crosshair (more legit).")
        .defaultValue(AttackMode.Packet)
        .build()
    );

    private static final ArrayList<Item> FILTER = new ArrayList<>(List.of(
        Items.DIAMOND_SWORD, Items.DIAMOND_AXE, Items.DIAMOND_PICKAXE,
        Items.DIAMOND_SHOVEL, Items.DIAMOND_HOE, Items.MACE,
        Items.DIAMOND_SPEAR, Items.TRIDENT
    ));

    private final List<Entity> targets = new ArrayList<>();
    private int switchTimer;
    private boolean wasPathing = false;
    public boolean attacking, swapped;
    public static int previousSlot;

    private int risingTicks = 0;

    private boolean fallAttackExecuted = false;
    private boolean fallAttackShieldDouble = false;

    private boolean heldSpearLastTick = false;
    private boolean spearBonusActive = false;

    private final boolean[] hotbarKeyLastState = new boolean[9];

    private boolean suppressingInput = false;
    private final boolean[] suppressedKeyStates = new boolean[4]; // forward/back/left/right

    private Entity pendingAttackTarget = null;

    private static final String DEBUG_KEY = "kill-aura";
    private boolean wasDebugOn = false;

    public KillAura() {
        super(Categories.Combat, "kill-aura", "Attacks specified entities around you.");
    }

    /**
     * 供 range 的 visible() 使用。用方法引用而非 lambda，
     * 规避 JLS 8.3.3 的"前向引用"编译错误。
     */
    private boolean isRangeVisible() {
        return attackMode != null && attackMode.get() != AttackMode.Click;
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

        suppressingInput = false;
        Arrays.fill(suppressedKeyStates, false);
        pendingAttackTarget = null;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        Aim.imitateEnabled = false;

        // 确保先恢复被抑制的输入
        if (suppressingInput) {
            restoreSuppressedInput();
        }

        // 然后解除输入锁定
        InputUtils.unlockInput();

        stopAttacking();
        targets.clear();
        pendingAttackTarget = null;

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


    private boolean isValidTarget(Entity entity) {
        if (mc.player == null || mc.getCameraEntity() == null) return false;
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;
        if ((entity instanceof LivingEntity living && living.isDead()) || !entity.isAlive()) return false;
        if (entity instanceof PlayerEntity player && !Friends.get().shouldAttack(player)) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if (ignoreInvisible.get() && entity.isInvisible()) return false;

        Box hitbox = getAttackBox(entity);
        double effectiveRange = getEffectiveRange();
        return PlayerUtils.isWithin(
            MathHelper.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
            MathHelper.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
            MathHelper.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
            effectiveRange
        );
    }

    private double getSpearRangeBonus() { return spearBonusActive ? 1.5 : 0; }
    private double getHitboxExpansion() { return spearBonusActive ? 0.125 : 0; }

    private double getEffectiveRange() {
        double base = attackMode.get() == AttackMode.Click ? 3.0 : range.get();
        return base + getSpearRangeBonus();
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
            if (pendingAttackTarget != null) {
                pendingAttackTarget = null;
                restoreSuppressedInput();
            }
            return;
        }

        // ---- 1. 更新 risingTicks 与下落状态 ----
        if (mc.player.fallDistance > 0) {
            risingTicks = 0;
        } else if (!mc.player.isOnGround()) {
            risingTicks++;
        } else {
            risingTicks = 0;
        }

        if (mc.player.fallDistance <= 0.0F || mc.player.isOnGround()) {
            fallAttackExecuted = false;
            fallAttackShieldDouble = false;
        }

        // ---- 2. 长矛加成 ----
        spearBonusActive = heldSpearLastTick && isHoldingSpear();

        // ---- 3. 处理挂起攻击（由"疾跑取消"两阶段流程产生） ----
        if (pendingAttackTarget != null) {
            Entity target = pendingAttackTarget;
            pendingAttackTarget = null;

            if (target.isAlive() && !target.isRemoved() && canAttackNow()) {
                // 上一 tick 已经发出 STOP_SPRINTING 包，服务端此时应已把 isSprinting 设为 false
                // 服务端处理攻击包时 isSprinting = false → 不会触发"疾跑攻击减速"
                // 客户端也不应用削减 → 完全同步
                mc.player.setSprinting(false);
                performAttack(target);
            } else {
                fallAttackExecuted = false;
                fallAttackShieldDouble = false;
            }
            // 无论攻击是否执行，都要恢复被抑制的输入
            restoreSuppressedInput();
        }

        // ---- 4. 恢复输入（兜底） ----
        if (suppressingInput) {
            restoreSuppressedInput();
        }

        // ---- 5. 数字键 ----
        for (int i = 0; i < 9; i++) {
            KeyBinding key = mc.options.hotbarKeys[i];
            boolean pressedNow = key.isPressed();
            if (pressedNow && !hotbarKeyLastState[i]) {
                mc.player.getInventory().setSelectedSlot(i);
            }
            hotbarKeyLastState[i] = pressedNow;
            key.setPressed(false);
        }

        // ---- 6. 下落 > 3 格自动切长矛 ----
        if (mc.player.fallDistance > 3 && !isHoldingSpear()) {
            int spearSlot = findSpearInHotbar();
            if (spearSlot != -1) {
                mc.player.getInventory().setSelectedSlot(spearSlot);
            }
        }

        // ---- 7. 主逻辑 ----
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

        Aim.imitateEnabled = imitate.get();
        Aim.imitateSpeedJitter = speedJitter.get().floatValue();
        Aim.imitatePitchLazy = pitchLazy.get().floatValue();
        Aim.imitateYawOvershoot = yawOvershoot.get().floatValue();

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

        float delay = 0.5f;
        if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);

        return mc.player.getAttackCooldownProgress(delay) >= attackCharge.get();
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
        Vec3d end = start.add(look.multiply(getEffectiveRange()));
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

    private boolean canAttackNow() {
        if (mc.player == null) return false;
        if (!preferCriticals.get()) return true;
        if (mc.player.isClimbing() || mc.player.isInFluid() || mc.player.isRiding()) return true;
        if (mc.player.fallDistance > 0.0F) return true;
        return mc.player.isOnGround() || risingTicks > 10;
    }

    // ================================================================
    // ★ 核心修复：疾跑攻击必须走两阶段
    // ================================================================
    //
    // 原因：Minecraft 原版 PlayerEntity.attack() 中，当攻击瞬间 isSprinting()
    // 为 true 且攻击冷却 > 90% 时，服务端会对攻击者应用"疾跑攻击减速"
    // （水平速度 × 0.6 + 停止疾跑）。但客户端 ClientPlayerInteractionManager
    // 的 attackEntity() 只发送攻击包 + 重置冷却，不会执行这段物理惩罚。
    // 于是下一 tick：客户端按"正常速度"发位置包，服务端用"0.6 倍速"做
    // Simulation 预测 → 位置不一致 → 反作弊 Simulation Flag。
    //
    // 只要攻击前先发出 STOP_SPRINTING 包并等一个 tick，让服务端在收到攻击
    // 包时 isSprinting() 已经是 false，就不会触发速度削减，两边就同步了。
    //
    // 所以：只要玩家在疾跑，无论 fallDistance 多少（包括大下落），都必须
    // 走两阶段流程。原代码的 fallDistance 窗口判断在这里是错误的。
    // ================================================================
    // ★ 疾跑攻击两阶段流程（仅开启「更喜欢暴击」且空中疾跑时触发）
    // ================================================================
    //
    // 开启 preferCriticals 时：
    //   - 疾跑会禁用暴击（原版机制），所以空中疾跑攻击前需要先停疾跑
    //   - 同时避免服务端对疾跑攻击应用速度 ×0.6 导致的 Simulation 不同步
    // 关闭 preferCriticals 时：
    //   - 不需要为了暴击取消疾跑，直接攻击即可
    // 地面时：
    //   - 地面本来就没有暴击，且减速会被地面摩擦吸收，不取消疾跑
    private boolean needSprintCancel() {
        if (mc.player == null) return false;
        if (!preferCriticals.get()) return false;      // ★ 未开启暴击偏好 → 不取消疾跑
        if (mc.player.isOnGround()) return false;      // ★ 地面 → 不取消疾跑
        return mc.player.isSprinting();
    }

    private void attack(Entity target) {
        if (mc.player == null || mc.interactionManager == null) return;

        // ---- 下落攻击状态处理（仅 fallDistance > 1.5 时） ----
        boolean isFalling = mc.player.fallDistance > 1.5f;
        if (isFalling) {
            if (!fallAttackExecuted) {
                boolean targetBlocking = target instanceof LivingEntity living && EntityUtils.isEffectivelyBlocking(living);
                if (targetBlocking) fallAttackShieldDouble = true;
                fallAttackExecuted = true;
            } else {
                if (fallAttackShieldDouble) fallAttackShieldDouble = false;
                else return;
            }
        }

        // ---- 暴击窗口检查 ----
        if (!canAttackNow()) return;

        // ★ 核心修复：只要在疾跑，就走两阶段（停疾跑 → 下一 tick 攻击）
        if (needSprintCancel()) {
            if (!suppressingInput) {
                // 第一阶段：抑制输入 + 停止疾跑，本 tick 不发攻击包
                suppressInputForOneTick();
                pendingAttackTarget = target;
                return;
            }
            // 兜底（理论上不会走到这里，因为第一阶段之后 suppressingInput=true，
            // 下一 tick 会由 pendingAttackTarget 处理块直接 performAttack）
            mc.player.setSprinting(false);
        }

        // 非疾跑状态（或 click 模式）：直接攻击
        performAttack(target);
    }

    private void performAttack(Entity target) {
        if (mc.player == null) return;

        if (attackMode.get() == AttackMode.Click) {
            // 模拟真实左键点击：Utils.leftClick() 会处理原版攻击冷却
            Utils.leftClick();
            return;
        }

        // 发包攻击：直接发送攻击包
        // 注意：ClientPlayerInteractionManager.attackEntity() 内部会通过
        // sendSequencedPacket 发送攻击包，并重置本地攻击冷却。
        // 但它不会执行 Player.attack() 的物理效果（速度削减等），
        // 所以我们必须确保服务端在收到攻击包时 isSprinting = false，
        // 从而让服务端也不执行速度削减。这个前提由 needSprintCancel()
        // 的两阶段流程保证。
        if (mc.interactionManager != null) {
            mc.interactionManager.attackEntity(mc.player, target);
        }
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    // ================================================================
    //  攻击前输入屏蔽 / 停疾跑
    // ================================================================

    private KeyBinding[] getMovementKeys() {
        if (mc.options == null) return new KeyBinding[0];
        return new KeyBinding[] {
            mc.options.forwardKey,
            mc.options.backKey,
            mc.options.leftKey,
            mc.options.rightKey,
        };
    }

    private void suppressInputForOneTick() {
        if (mc.options == null || mc.player == null) return;
        KeyBinding[] keys = getMovementKeys();
        if (keys.length != suppressedKeyStates.length) return;

        for (int i = 0; i < keys.length; i++) {
            // ★ 保存真实物理输入（GLFW），避免被 MoveFix 改过的值污染
            suppressedKeyStates[i] = InputUtils.isPhysicallyPressed(keys[i]);
            keys[i].setPressed(false);
        }
        mc.player.setSprinting(false);
        suppressingInput = true;
        InputUtils.lockInput();   // ★ 通知 MoveFix 不要改按键
    }

    private void restoreSuppressedInput() {
        if (mc.options == null) {
            suppressingInput = false;
            InputUtils.unlockInput();
            return;
        }
        KeyBinding[] keys = getMovementKeys();
        if (keys.length == suppressedKeyStates.length) {
            for (int i = 0; i < keys.length; i++) {
                keys[i].setPressed(suppressedKeyStates[i]);
                suppressedKeyStates[i] = false;
            }
        }
        suppressingInput = false;
        InputUtils.unlockInput();   // ★ 解除锁定
    }

    private boolean isHoldingSpear() {
        if (mc.player == null) return false;
        return mc.player.getMainHandStack().isIn(ItemTags.SPEARS);
    }

    private int findSpearInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isIn(ItemTags.SPEARS)) return i;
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

        double dx = toTarget.x, dy = toTarget.y, dz = toTarget.z;
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double targetPitch = -Math.toDegrees(Math.atan2(dy, horizontal));

        double yawDiff = Math.abs(MathHelper.wrapDegrees((float)(targetYaw - mc.player.getYaw())));
        double pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff <= fovValue && pitchDiff <= fovValue;
    }

    private void stopAttacking() {
        if (!attacking) {
            pendingAttackTarget = null;
            return;
        }
        attacking = false;
        pendingAttackTarget = null;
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

    public double getAttackCharge() {
        return attackCharge.get();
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
        t.append(Text.literal(attacking ? "§aAtk" : "§8Idle"));

        Entity primary = targets.isEmpty() ? null : targets.getFirst();
        if (primary != null) {
            double dist = mc.player.distanceTo(primary);
            String hpStr = primary instanceof LivingEntity le
                ? String.format(" §f%.0fHP", le.getHealth()) : "";
            boolean inFov = isWithinFov(primary);
            String fovTag = inFov ? "§aFOV" : "§cFOV";
            t.append(Text.literal(String.format(" §7| Tgt §e%s §7%.1fm%s §7| %s",
                abbreviate(primary.getName().getString()), dist, hpStr, fovTag)));
        } else {
            t.append(Text.literal(" §7| §8No target"));
        }

        ItemStack held = mc.player.getMainHandStack();
        int heldSlot = mc.player.getInventory().getSelectedSlot() + 1;
        String heldName = held.isEmpty() ? "§8Empty" : "§e" + abbreviate(held.getName().getString());
        t.append(Text.literal(" §7| Hold " + heldName + "§7@" + heldSlot));

        if (spearBonusActive) t.append(Text.literal(" §7| §dSP+"));

        if (pendingAttackTarget != null) t.append(Text.literal(" §7| §cPEND"));
        else if (suppressingInput) t.append(Text.literal(" §7| §cSUP"));

        // 下落窗口分类
        double fall = mc.player.fallDistance;
        if (fall > 0.01) {
            if (fall < 0.3) {
                t.append(Text.literal(String.format(" §7| §dMICRO%.2f", fall)));
            } else if (fall < 1.5f) {
                t.append(Text.literal(String.format(" §7| §6WINC%.2f", fall)));
            } else {
                String fallTag = fallAttackExecuted ? "§cFALL" : "§eFALL";
                t.append(Text.literal(String.format(" §7| %s%.1f", fallTag, fall)));
            }
        } else if (!mc.player.isOnGround() && risingTicks > 0) {
            t.append(Text.literal(String.format(" §7| §6UP%d", risingTicks)));
        }

        if (mc.player.isSprinting()) t.append(Text.literal(" §7| §dSPR"));

        float delay = 0.5f;
        if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);
        float cd = mc.player.getAttackCooldownProgress(delay);
        boolean ready = cd >= attackCharge.get();
        String cdColor = ready ? "§a" : "§e";
        t.append(Text.literal(String.format(" §7| CD %s%.0f%%", cdColor, cd * 100f)));

        return t;
    }

    private static String abbreviate(String s) {
        return s.length() <= 12 ? s : s.substring(0, 12 - 1) + "…";
    }

    public enum AttackItems { Weapons, All }
    public enum AttackMode { Packet, Click }
    public enum RotationMode { Vanilla, None }
}
