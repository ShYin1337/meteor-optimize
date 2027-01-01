/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixininterface.IClientPlayerInteractionManager;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.InvSwap;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;

/**
 * Automatically throws potions to keep effects up.
 * Flow:
 *   1. Each tick, check if a tracked effect is below the threshold (on ground only);
 *   2. Silent-rotate toward the block raytrace point nearest to the camera;
 *   3. Once aimed, move the potion to the requisition slot via InvSwap, then use it;
 *   4. Return to idle, then scan again after the delay (same-effect cooldown included).
 * Effects:
 *   - Speed, Fire Resistance, Strength: automatic.
 *   - Turtle Master: only when holding the keybind.
 */
public class AutoPot extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ==================== Requisition slot ====================
    private final Setting<Integer> slot = sgGeneral.add(new IntSetting.Builder()
        .name("slot")
        .description("The hotbar slot to temporarily hold the potion (1-9).")
        .defaultValue(1)
        .min(1)
        .max(9)
        .sliderRange(1, 9)
        .build()
    );

    // ==================== Effects to replenish ====================
    private final Setting<Boolean> speed = sgGeneral.add(new BoolSetting.Builder()
        .name("speed")
        .description("Automatically replenish Speed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> fireResistance = sgGeneral.add(new BoolSetting.Builder()
        .name("fire-resistance")
        .description("Automatically replenish Fire Resistance.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> strength = sgGeneral.add(new BoolSetting.Builder()
        .name("strength")
        .description("Automatically replenish Strength.")
        .defaultValue(true)
        .build()
    );

    // ==================== Turtle Master (keybind) ====================
    private final Setting<Keybind> turtleKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("turtle-key")
        .description("Hold this key to attempt replenishing Turtle Master.")
        .defaultValue(Keybind.none())
        .build()
    );

    // ==================== Threshold ====================
    private final Setting<Integer> threshold = sgGeneral.add(new IntSetting.Builder()
        .name("threshold")
        .description("Replenish when the effect has less than this many seconds remaining.")
        .defaultValue(3)
        .min(1)
        .max(60)
        .sliderRange(1, 60)
        .build()
    );

    // ==================== Delay ====================
    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Minimum ticks between two potion uses.")
        .defaultValue(3)
        .min(0)
        .max(100)
        .build()
    );

    // ==================== Turn speed ====================
    private final Setting<Double> turnSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("turn-speed")
        .description("Aim turn speed. 1.0 = instant.")
        .defaultValue(0.3)
        .min(0.1)
        .max(1.0)
        .sliderRange(0.1, 1.0)
        .build()
    );

    // ==================== State ====================
    private boolean processing = false;
    private int processingTicks = 0;
    private int pendingPotionSlot = -1;
    private int delayTimer = 0;
    private boolean turtleKeyHeld = false;

    // Swap is queued (InvSwap callback will throw the potion)
    private boolean swapping = false;

    // Silent rotation target (for isAimedAt)
    private Vec3d aimTargetPos = null;

    // Effect currently being replenished (set when selected, used for per-effect cooldown)
    private RegistryEntry<StatusEffect> pendingEffect = null;

    // Cooldown for the effect that was just thrown (prevents double-throwing the SAME potion)
    private RegistryEntry<StatusEffect> coolingEffect = null;
    private int coolingTicks = 0;

    // Minimum ticks to wait for a thrown potion to land and apply, for the same effect only
    private static final int MIN_REPLENISH_DELAY = 20;

    public AutoPot() {
        super(Categories.Player, "auto-pot", "Automatically drinks potions to keep effects up.");
    }

    @Override
    public void onDeactivate() {
        processing = false;
        processingTicks = 0;
        pendingPotionSlot = -1;
        delayTimer = 0;
        turtleKeyHeld = false;
        swapping = false;
        aimTargetPos = null;
        pendingEffect = null;
        coolingEffect = null;
        coolingTicks = 0;
        Aim.stopLooking();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (mc.currentScreen != null) return;

        // Tick down the per-effect cooldown
        if (coolingTicks > 0) coolingTicks--;

        // 1) Wait for silent rotation to finish
        if (processing) {
            processingTicks++;
            if (processingTicks >= 1 && Aim.isAimedAt(aimTargetPos, 5f)) {
                beginSwap(); // silent rotation stays until usePotion throws
                processing = false;
                processingTicks = 0;
            } else if (processingTicks > 40) {
                Aim.stopLooking();
                processing = false;
                processingTicks = 0;
                pendingPotionSlot = -1;
                pendingEffect = null;
            }
            return;
        }

        // 2) Swap is queued, wait for InvSwap to finish
        if (swapping) return;

        // 3) Only throw while on the ground
        if (!mc.player.isOnGround()) return;

        // 4) Delay
        if (delayTimer > 0) {
            delayTimer--;
            return;
        }

        // 5) Turtle Master keybind (edge-triggered)
        boolean turtleRequested = false;
        if (turtleKey.get().isPressed()) {
            if (!turtleKeyHeld) {
                turtleKeyHeld = true;
                turtleRequested = true;
            }
        } else {
            turtleKeyHeld = false;
        }

        // 6) Pick an effect to replenish (skip the one still cooling down)
        RegistryEntry<StatusEffect> targetEffect = selectEffectToRefill(turtleRequested);
        if (targetEffect == null) return;

        // 7) Find the potion
        int potionSlot = findPotionSlot(targetEffect);
        if (potionSlot == -1) return;

        pendingEffect = targetEffect;
        pendingPotionSlot = potionSlot;

        // 8) Silent rotate toward the block raytrace point nearest to the camera
        aimTargetPos = findThrowTarget();
        if (aimTargetPos == null) {
            pendingEffect = null;
            pendingPotionSlot = -1;
            return;
        }
        Aim.lookAtSilent(aimTargetPos, turnSpeed.get().floatValue());
        processing = true;
        processingTicks = 0;
    }

    // ==================== 效果选择 ====================

    private RegistryEntry<StatusEffect> selectEffectToRefill(boolean turtleRequested) {
        if (turtleRequested && needsTurtleRefill()) return StatusEffects.SLOWNESS; // SLOWNESS is the turtle marker

        if (speed.get() && needsRefill(StatusEffects.SPEED) && isCooling(StatusEffects.SPEED)) return StatusEffects.SPEED;
        if (fireResistance.get() && needsRefill(StatusEffects.FIRE_RESISTANCE) && isCooling(StatusEffects.FIRE_RESISTANCE)) return StatusEffects.FIRE_RESISTANCE;
        if (strength.get() && needsRefill(StatusEffects.STRENGTH) && isCooling(StatusEffects.STRENGTH)) return StatusEffects.STRENGTH;

        return null;
    }

    private boolean isCooling(RegistryEntry<StatusEffect> effect) {
        return effect != coolingEffect || coolingTicks <= 0;
    }

    // needsRefill 接收 RegistryEntry
    private boolean needsRefill(RegistryEntry<StatusEffect> effect) {
        if (mc.player == null) return false;
        StatusEffectInstance inst = mc.player.getStatusEffect(effect);
        if (inst == null) return true;
        return inst.getDuration() < threshold.get() * 20;
    }
    /**
     * 神龟由 SLOWNESS + RESISTANCE 复合组成，只有在两者都不足时才补。
     */
    private boolean needsTurtleRefill() {
        StatusEffectInstance slow;
        if (mc.player == null) return false;
        slow = mc.player.getStatusEffect(StatusEffects.SLOWNESS);
        StatusEffectInstance res = mc.player.getStatusEffect(StatusEffects.RESISTANCE);
        int limit = threshold.get() * 20;

        boolean slowShort = slow == null || slow.getDuration() < limit;
        boolean resShort = res == null || res.getDuration() < limit;

        // 只有当两者都缺时才认为是神龟需要补（避免其他来源的 SLOWNESS 或 RESISTANCE 混淆）
        return slowShort && resShort;
    }

    // ==================== 药水查找 ====================

    private int findPotionSlot(RegistryEntry<StatusEffect> effect) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack;
            if (mc.player == null) return -1;
            stack = mc.player.getInventory().getStack(i);

            if (stack.isEmpty()) continue;

            if (!stack.isOf(Items.POTION)
                && !stack.isOf(Items.SPLASH_POTION)
                && !stack.isOf(Items.LINGERING_POTION)) continue;

            if (stackHasPotionFor(stack, effect)) return i;
        }
        return -1;
    }

    private boolean stackHasPotionFor(ItemStack stack, RegistryEntry<StatusEffect> target) {
        PotionContentsComponent contents = stack.get(DataComponentTypes.POTION_CONTENTS);
        if (contents == null) return false;

        // 神龟药水：仅检测抗性提升（RESISTANCE）
        if (target == StatusEffects.SLOWNESS) {
            for (StatusEffectInstance inst : contents.getEffects()) {
                RegistryEntry<StatusEffect> e = inst.getEffectType();
                if (e == StatusEffects.RESISTANCE) return true;
            }
            return false;
        }

        for (StatusEffectInstance inst : contents.getEffects()) {
            if (inst.getEffectType() == target) return true;
        }
        return false;
    }


    // ==================== Aim target ====================

    private Vec3d findThrowTarget() {
        if (mc.player == null) return null;
        // The block raytrace point nearest to the camera (crosshair)
        if (mc.crosshairTarget instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK) {
            return blockHit.getPos();
        }
        // Fallback: the block below the player's feet
        if (mc.player == null) return null;
        return mc.player.getBlockPos().down().toCenterPos();

    }


    // ==================== 执行使用 ====================

    private void beginSwap() {
        if (mc.player == null) return;
        if (pendingPotionSlot == -1) return;
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) {
            pendingPotionSlot = -1;
            return;
        }

        int desiredHotbar = slot.get() - 1; // 0~8
        int potionSlot = pendingPotionSlot;
        pendingPotionSlot = -1;

        // 药水已经在「征用槽位」→ 直接使用
        if (potionSlot == desiredHotbar) {
            usePotion(desiredHotbar);
            return;
        }

        // 通过 InvSwap 把药水挪到「征用槽位」；交换延迟到下一 tick 完成，之后使用
        Runnable onDone = () -> {
            swapping = false;
            usePotion(desiredHotbar);
        };
        boolean enqueued;
        if (potionSlot < 9) {
            enqueued = InvSwap.swapHotbar(potionSlot, desiredHotbar, onDone);
        } else {
            enqueued = InvSwap.swapHotbarMain(desiredHotbar, potionSlot - 9, onDone);
        }

        if (enqueued) swapping = true;
        // enqueued == false：无法操作，放弃本次；效果仍低，下 tick 会重新扫描重试
    }

    private void usePotion(int hotbar) {
        try {
            if (!isActive()) return;
            if (mc.player == null || mc.interactionManager == null) return;
            if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) return;
            if (!mc.player.isOnGround()) return; // never throw in the air

            // Switch to the requisition slot
            mc.player.getInventory().setSelectedSlot(hotbar);
            ((IClientPlayerInteractionManager) mc.interactionManager).meteor$syncSelected();

            // Swing and throw (silent rotation is still facing the target)
            mc.player.swingHand(Hand.MAIN_HAND);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);

            // Cooldown: only the SAME effect waits the long landing delay
            delayTimer = delay.get();
            if (pendingEffect != null) {
                coolingEffect = pendingEffect;
                coolingTicks = MIN_REPLENISH_DELAY;
            }
            pendingEffect = null;
        } finally {
            Aim.stopLooking();
        }
    }
}
