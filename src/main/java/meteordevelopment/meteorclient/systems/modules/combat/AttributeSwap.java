/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.component.type.AttributeModifierSlot;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.AxeItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.tag.EntityTypeTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;

import java.util.concurrent.TimeUnit;

public class AttributeSwap extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgSwappingOptions = settings.createGroup("Swapping Options");
    private final SettingGroup sgSwordEnchants = settings.createGroup("Sword Enchants");
    private final SettingGroup sgMaceEnchants = settings.createGroup("Mace Enchants");
    private final SettingGroup sgSpearEnchants = settings.createGroup("Spear Enchants");
    private final SettingGroup sgOtherEnchants = settings.createGroup("Other Enchants");
    private final SettingGroup sgWeapon = settings.createGroup("Weapon Options");

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode").description("The mode to use.").defaultValue(Mode.Simple).build()
    );

    private final Setting<Integer> targetSlot = sgGeneral.add(new IntSetting.Builder()
        .name("target-slot").description("Hotbar slot to swap to (1-9).")
        .defaultValue(1).range(1, 9).visible(() -> mode.get() == Mode.Simple).build()
    );

    private final Setting<Boolean> swapOnMiss = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-on-miss").description("Whether to swap on a missed attack. Useful for quickly lunging with spears.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Simple).build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back").description("Swap back to the original slot after a delay.")
        .defaultValue(true).build()
    );

    private final Setting<Integer> swapBackDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-back-delay").description("Swap back delay (tick).")
        .defaultValue(1).range(1, 20).visible(swapBack::get).build()
    );

    private final Setting<Boolean> debugHud = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show swap decisions and target info on the notification HUD (one persistent line below all notifications).")
        .defaultValue(false).build()
    );

    private final Setting<Boolean> smartShieldBreak = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("shield-breaker").description("Automatically swaps to an axe if the target is blocking.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> smartDurability = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("durability-saver").description("Swaps to a non-damageable item to save durability on the main weapon.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> swordSwapping = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("sword-swapping").description("Enables smart swapping for sword enchantments.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> maceSwapping = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("mace-swapping").description("Enables smart swapping for mace enchantments.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> spearSwapping = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("spear-swapping").description("Enables smart swapping for spear enchantments.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> otherSwapping = sgSwappingOptions.add(new BoolSetting.Builder()
        .name("other-swapping").description("Enables smart swapping for other enchantments like Impaling.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart).build()
    );

    private final Setting<Boolean> enchantFireAspect = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("fire-aspect").description("Swaps to an item with Fire Aspect to set the target on fire, if target isn't already on fire")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> enchantLooting = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("looting").description("Swaps to an item with Looting for better drops or more experience. Only prefers for mobs (but fire aspect is priority)")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> enchantSharpness = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("sharpness").description("Swaps to an item with Sharpness for increased damage against all entities.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> enchantSmite = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("smite").description("Swaps to an item with Smite for increased damage against undead mobs.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> enchantBaneOfArthropods = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("bane-of-arthropods").description("Swaps to an item with Bane of Arthropods for increased damage against arthropods.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> enchantSweepingEdge = sgSwordEnchants.add(new BoolSetting.Builder()
        .name("sweeping-edge").description("Swaps to an item with Sweeping Edge for increased sweeping attack damage.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && swordSwapping.get()).build()
    );

    private final Setting<Boolean> regularMace = sgMaceEnchants.add(new BoolSetting.Builder()
        .name("regular-mace").description("Swaps to a regular Mace when falling if no better option is available.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && maceSwapping.get()).build()
    );

    private final Setting<Boolean> enchantDensity = sgMaceEnchants.add(new BoolSetting.Builder()
        .name("density").description("Swaps to a Mace with Density to deal increased damage when falling.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && maceSwapping.get()).build()
    );

    private final Setting<Boolean> enchantBreach = sgMaceEnchants.add(new BoolSetting.Builder()
        .name("breach").description("Swaps to a Mace with Breach to reduce the target's armor effectiveness.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && maceSwapping.get()).build()
    );

    private final Setting<Boolean> enchantWindBurst = sgMaceEnchants.add(new BoolSetting.Builder()
        .name("wind-burst").description("Swaps to a Mace with Wind Burst to launch up when hitting while falling.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && maceSwapping.get()).build()
    );

    private final Setting<Boolean> enchantImpaling = sgOtherEnchants.add(new BoolSetting.Builder()
        .name("impaling").description("Swaps to an item with Impaling for increased damage against aquatic mobs.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && otherSwapping.get()).build()
    );

    private final Setting<Boolean> enchantLunge = sgSpearEnchants.add(new BoolSetting.Builder()
        .name("lunge").description("Swaps to a spear with Lunge for traveling.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && spearSwapping.get()).build()
    );

    private final Setting<Boolean> spearHitbox = sgSpearEnchants.add(new BoolSetting.Builder()
        .name("hitbox").description("Swaps to a spear for extended reach when target is far.")
        .defaultValue(true).visible(() -> mode.get() == Mode.Smart && spearSwapping.get()).build()
    );

    private final Setting<Boolean> excludeLungeFromHitbox = sgSpearEnchants.add(new BoolSetting.Builder()
        .name("exclude-lunge-from-hitbox").description("Don't use lunge-enchanted spears for hitbox extension.")
        .defaultValue(false).visible(() -> mode.get() == Mode.Smart && spearSwapping.get() && spearHitbox.get()).build()
    );

    private final Setting<Boolean> onlyOnWeapon = sgWeapon.add(new BoolSetting.Builder()
        .name("only-on-weapon").description("Only swaps when holding a selected weapon in hand.")
        .defaultValue(true).build()
    );

    private final Setting<Boolean> sword = sgWeapon.add(new BoolSetting.Builder()
        .name("sword").description("Works while holding a sword.")
        .defaultValue(true).visible(onlyOnWeapon::get).build()
    );

    private final Setting<Boolean> axe = sgWeapon.add(new BoolSetting.Builder()
        .name("axe").description("Works while holding an axe.")
        .defaultValue(true).visible(onlyOnWeapon::get).build()
    );

    private final Setting<Boolean> spear = sgWeapon.add(new BoolSetting.Builder()
        .name("spear").description("Works while holding a spear.")
        .defaultValue(true).visible(onlyOnWeapon::get).build()
    );

    private boolean awaitingBack;
    private boolean shieldBreakerUsed = false;

    // ---- Debug HUD ----
    private static final String DEBUG_KEY = "attribute-swap";
    private boolean wasDebugOn = false;
    private String pendingReason = null;
    private String lastDecision = null;
    private long lastDecisionTime = 0;
    private String lastTargetSnap = null;

    public AttributeSwap() {
        super(Categories.Combat, "attribute-swap", "Swaps to a target slot when you attack.");
    }

    @Override
    public void onActivate() {
        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
        pendingReason = null;
        lastDecision = null;
        lastDecisionTime = 0;
        lastTargetSnap = null;
    }

    @Override
    public void onDeactivate() {
        awaitingBack = false;
        shieldBreakerUsed = false;
        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    // ================================================================
    //  Events
    // ================================================================

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player != null && mc.player.fallDistance <= 1.5) {
            shieldBreakerUsed = false;
        }
        updateDebugHud();
    }

    @EventHandler
    private void onAttack(DoAttackEvent event) {
        if (mc.player == null || mc.crosshairTarget == null) return;
        if (mc.crosshairTarget.getType() == HitResult.Type.BLOCK) return;

        int slot = findBestSwapSlot(mc.targetedEntity, false);
        if (slot >= 0) doSwap(slot);
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (mc.player == null) return;

        int slot = findBestSwapSlot(event.entity, true);
        if (slot >= 0) doSwap(slot);
    }

    // ================================================================
    //  Unified swap decision chain
    // ================================================================

    private int findBestSwapSlot(Entity target, boolean killAuraContext) {
        if (mc.player == null) return -1;

        // 记录目标快照（即使最终不 swap，debug 也有数据可看）
        if (target != null) lastTargetSnap = buildTargetSnap(target);

        int slot;

        // 1. Shield break (axe, then mace if falling)
        slot = findShieldBreakSlot(target);
        if (slot >= 0) { pendingReason = "SHIELD"; return slot; }

        // 2. Mace smash (falling + mace)
        slot = findMaceSmashSlot(target);
        if (slot >= 0) { pendingReason = "MACE"; return slot; }

        // 3. Spear hitbox extension (far target)
        slot = findSpearHitboxSlot(target);
        if (slot >= 0) { pendingReason = "SPEAR"; return slot; }

        // 4. Lunge (manual swing at nothing, used for movement)
        if (!killAuraContext && target == null) {
            slot = findLungeSlot();
            if (slot >= 0) { pendingReason = "LUNGE"; return slot; }
        }

        // 5. Normal weapon gating + swap
        if (cannotSwapByWeapon()) return -1;

        if (mode.get() == Mode.Simple) {
            if (killAuraContext) return -1;      // KillAura attack = already a hit, no need for swap-on-miss
            if (swapOnMiss.get()) { pendingReason = "SIMPLE"; return targetSlot.get() - 1; }
            return -1;
        }

        if (target != null) {
            int smartSlot = getSmartSlot(target);
            if (smartSlot >= 0) pendingReason = "SMART";
            return smartSlot;
        }
        return -1;
    }

    // ================================================================
    //  Strategy: shield break
    // ================================================================

    private int findShieldBreakSlot(Entity target) {
        if (target == null || mode.get() != Mode.Smart) return -1;
        if (!(target instanceof LivingEntity living) || !living.isBlocking()) return -1;
        if (mc.player == null) return -1;

        // Special: falling smash against a blocking target
        if (maceSwapping.get() && mc.player.fallDistance > 1.5) {
            if (!shieldBreakerUsed) {
                int axeSlot = InvUtils.findInHotbar(item -> item.getItem() instanceof AxeItem).slot();
                if (axeSlot != -1) {
                    shieldBreakerUsed = true;
                    return axeSlot;
                }
            } else {
                int maceSlot = getBestMaceSlot(target);
                if (maceSlot != -1) return maceSlot;
            }
            // Fall through to normal shield break
        }

        // Normal: swap to an axe if not already holding one
        if (smartShieldBreak.get() && !(mc.player.getMainHandStack().getItem() instanceof AxeItem)) {
            return InvUtils.findInHotbar(item -> item.getItem() instanceof AxeItem).slot();
        }

        return -1;
    }

    // ================================================================
    //  Strategy: mace smash
    // ================================================================

    private int findMaceSmashSlot(Entity target) {
        if (target == null || mc.player == null) return -1;
        if (mode.get() != Mode.Smart || !maceSwapping.get()) return -1;
        if (mc.player.fallDistance <= 1.5) return -1;
        return getBestMaceSlot(target);
    }

    // ================================================================
    //  Strategy: spear hitbox extension
    // ================================================================

    private int findSpearHitboxSlot(Entity target) {
        if (target == null || mc.player == null) return -1;
        if (mode.get() != Mode.Smart || !spearSwapping.get() || !spearHitbox.get()) return -1;

        double dist = mc.player.distanceTo(target);
        if (dist <= 3.0 || dist > 4.5) return -1;

        return getSmartSpearSlot(false);
    }

    // ================================================================
    //  Strategy: lunge
    // ================================================================

    private int findLungeSlot() {
        if (mc.player == null) return -1;
        if (mode.get() != Mode.Smart || !spearSwapping.get() || !enchantLunge.get()) return -1;
        if (mc.player.isGliding()) return -1;
        return getSmartSpearSlot(true);
    }

    // ================================================================
    //  Swap execution
    // ================================================================

    private void doSwap(int slotIndex) {
        if (awaitingBack || slotIndex < 0 || slotIndex > 8 || mc.player == null) return;

        int startSlot = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slotIndex, swapBack.get())) return;

        // 记录决策（swap 成功后）
        lastDecision = (pendingReason != null ? pendingReason : "?") + "->" + (slotIndex + 1);
        lastDecisionTime = System.currentTimeMillis();
        pendingReason = null;

        if (swapBack.get()) {
            new Thread(() -> {
                Uninterruptibles.sleepUninterruptibly(swapBackDelay.get() * 50L, TimeUnit.MILLISECONDS);
                if (mc.player != null) {
                    mc.player.getInventory().setSelectedSlot(startSlot);
                }
            }).start();
        }
    }

    private boolean cannotSwapByWeapon() {
        if (!onlyOnWeapon.get()) return false;
        return !InvUtils.testInMainHand(item ->
            (sword.get() && item.isIn(ItemTags.SWORDS)) ||
                (axe.get() && item.isIn(ItemTags.AXES)) ||
                (spear.get() && item.isIn(ItemTags.SPEARS))
        );
    }

    // ================================================================
    //  Slot scoring
    // ================================================================

    private boolean preferBreachOverDensity() {
        if (mc.player == null) return false;

        KillAura killAura = Modules.get().get(KillAura.class);
        if (killAura == null) return false;

        float charge = mc.player.getAttackCooldownProgress(0.5f);
        return charge > killAura.getAttackCharge();
    }

    private int getBestMaceSlot(Entity target) {
        if (mc.player == null) return -1;

        boolean isLiving = target instanceof LivingEntity;
        double armor = isLiving ? ((LivingEntity) target).getAttributeValue(EntityAttributes.ARMOR) : 0;
        boolean preferBreach = preferBreachOverDensity();

        int bestSlot = -1;
        double bestScore = -Double.MAX_VALUE;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!(stack.getItem() instanceof MaceItem)) continue;

            double score = 0;
            if (regularMace.get()) score += 40;
            // 蓄力进度 > KillAura attack-charge 时，下落猛击弃用致密、改用破甲
            if (!preferBreach && enchantDensity.get()) {
                int density = Utils.getEnchantmentLevel(stack, Enchantments.DENSITY);
                if (density > 0) score += 50 + density * mc.player.fallDistance * 2;
            }
            if (enchantBreach.get() && isLiving && armor > 0) {
                int breach = Utils.getEnchantmentLevel(stack, Enchantments.BREACH);
                if (breach > 0) score += breach * armor * 0.3;
            }
            if (enchantWindBurst.get()) {
                int wb = Utils.getEnchantmentLevel(stack, Enchantments.WIND_BURST);
                if (wb > 0) score += wb * 20;
            }

            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }

        return bestSlot;
    }

    private int getSmartSlot(Entity target) {
        if (mc.player == null) return -1;

        ItemStack currentStack = mc.player.getMainHandStack();

        // Immediate shield-break override
        if (target != null && smartShieldBreak.get() && target instanceof LivingEntity living && living.isBlocking()) {
            if (currentStack.getItem() instanceof AxeItem) return -1;
            int axeSlot = InvUtils.findInHotbar(item -> item.getItem() instanceof AxeItem).slot();
            if (axeSlot != -1) return axeSlot;
        }

        boolean isFalling = mc.player.fallDistance > 1.5;
        boolean durability = smartDurability.get();

        boolean isLiving = target instanceof LivingEntity;
        boolean isPlayer = target instanceof PlayerEntity;
        boolean isOnFire = target != null && target.isOnFire();
        boolean isUndead = target != null && target.getType().isIn(EntityTypeTags.SENSITIVE_TO_SMITE);
        boolean isArthropod = target != null && target.getType().isIn(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS);
        boolean isAquatic = target != null && target.getType().isIn(EntityTypeTags.SENSITIVE_TO_IMPALING);
        boolean hasFireResistance = isLiving && (((LivingEntity) target).hasStatusEffect(StatusEffects.FIRE_RESISTANCE) || hasFireProtectionArmor((LivingEntity) target));
        double armor = isLiving ? ((LivingEntity) target).getAttributeValue(EntityAttributes.ARMOR) : 0;
        float health = isLiving ? ((LivingEntity) target).getHealth() : 0;

        int bestSlot = -1;
        double bestScore = getItemScore(currentStack, isFalling, durability, isLiving, isPlayer, isOnFire, hasFireResistance, isUndead, isArthropod, isAquatic, armor, health);

        for (int i = 0; i < 9; i++) {
            if (i == mc.player.getInventory().getSelectedSlot()) continue;

            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() && !durability) continue;

            double score = getItemScore(stack, isFalling, durability, isLiving, isPlayer, isOnFire, hasFireResistance, isUndead, isArthropod, isAquatic, armor, health);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }

        return bestSlot;
    }

    private int getSmartSpearSlot(boolean requireLunge) {
        if (mc.player == null) return -1;

        for (int i = 0; i < 9; i++) {
            if (i == mc.player.getInventory().getSelectedSlot()) continue;
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isIn(ItemTags.SPEARS)) continue;

            boolean hasLunge = Utils.getEnchantmentLevel(stack, Enchantments.LUNGE) > 0;
            if (requireLunge && !hasLunge) continue;
            if (!requireLunge && excludeLungeFromHitbox.get() && hasLunge) continue;

            return i;
        }

        return -1;
    }

    // ================================================================
    //  Scoring
    // ================================================================

    private double getItemScore(ItemStack stack, boolean isFalling, boolean durability, boolean isLiving, boolean isPlayer, boolean isOnFire, boolean hasFireResistance, boolean isUndead, boolean isArthropod, boolean isAquatic, double armor, float health) {
        double score = 0;

        if (durability) score += getDurabilityScore(stack);
        if (stack.isEmpty()) return score;

        score += getCombatScore(stack, isFalling, isLiving, isPlayer, isOnFire, hasFireResistance, isUndead, isArthropod, isAquatic, armor, health);
        return score;
    }

    private double getDurabilityScore(ItemStack stack) {
        if (!stack.isDamageable()) return 4;
        int unbreaking = Utils.getEnchantmentLevel(stack, Enchantments.UNBREAKING);
        return unbreaking > 0 ? unbreaking * 0.05 : 0;
    }

    private double getCombatScore(ItemStack stack, boolean isFalling, boolean isLiving, boolean isPlayer, boolean isOnFire, boolean hasFireResistance, boolean isUndead, boolean isArthropod, boolean isAquatic, double armor, float health) {
        double score = 0;

        if (swordSwapping.get()) {
            score += getFireAspectScore(stack, isOnFire, hasFireResistance);
            score += getLootingScore(stack, isPlayer, isLiving, isOnFire, health);
            score += getSharpnessScore(stack, isOnFire);
            score += getSmiteScore(stack, isUndead, isOnFire);
            score += getBaneOfArthropodsScore(stack, isArthropod, isOnFire);
            score += linearEnchant(stack, Enchantments.SWEEPING_EDGE, enchantSweepingEdge.get(), true, 3);
        }
        if (maceSwapping.get()) {
            score += getBreachScore(stack, isLiving, armor);
            score += getDensityScore(stack, isFalling);
            score += linearEnchant(stack, Enchantments.WIND_BURST, enchantWindBurst.get(), isFalling, 20);
            score += getMaceScore(stack, isFalling);
        }
        if (otherSwapping.get()) {
            score += linearEnchant(stack, Enchantments.IMPALING, enchantImpaling.get(), isAquatic, 5);
        }

        return score;
    }

    private double linearEnchant(ItemStack stack, RegistryKey<Enchantment> enchant, boolean enabled, boolean condition, double perLevel) {
        if (!enabled || !condition) return 0;
        int level = Utils.getEnchantmentLevel(stack, enchant);
        return level > 0 ? level * perLevel : 0;
    }

    private double getFireAspectScore(ItemStack stack, boolean isOnFire, boolean hasFireResistance) {
        if (!enchantFireAspect.get() || isOnFire || hasFireResistance) return 0;
        return Utils.getEnchantmentLevel(stack, Enchantments.FIRE_ASPECT) > 0 ? 30 : 0;
    }

    private double getLootingScore(ItemStack stack, boolean isPlayer, boolean isLiving, boolean isOnFire, float health) {
        if (!enchantLooting.get() || isPlayer) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.LOOTING);
        if (level <= 0) return 0;
        boolean execute = (isLiving && health < 20) || isOnFire;
        return level * (execute ? 10 : 5);
    }

    private double getSharpnessScore(ItemStack stack, boolean isOnFire) {
        if (!enchantSharpness.get()) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.SHARPNESS);
        if (level <= 0) return 0;
        double base = (1 + 0.5 * (level - 1)) * 3;
        return isOnFire ? base * 1.5 : base;
    }

    private double getSmiteScore(ItemStack stack, boolean isUndead, boolean isOnFire) {
        if (!enchantSmite.get() || !isUndead) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.SMITE);
        if (level <= 0) return 0;
        return isOnFire ? level * 5 * 1.5 : level * 5;
    }

    private double getBaneOfArthropodsScore(ItemStack stack, boolean isArthropod, boolean isOnFire) {
        if (!enchantBaneOfArthropods.get() || !isArthropod) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.BANE_OF_ARTHROPODS);
        if (level <= 0) return 0;
        return isOnFire ? level * 5 * 1.5 : level * 5;
    }

    private double getBreachScore(ItemStack stack, boolean isLiving, double armor) {
        if (!enchantBreach.get() || !isLiving || armor <= 0) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.BREACH);
        return level > 0 ? level * armor * 0.3 : 0;
    }

    private double getDensityScore(ItemStack stack, boolean isFalling) {
        if (!enchantDensity.get() || !isFalling || mc.player == null) return 0;
        int level = Utils.getEnchantmentLevel(stack, Enchantments.DENSITY);
        return level > 0 ? 50 + (level * mc.player.fallDistance * 2) : 0;
    }

    private double getMaceScore(ItemStack stack, boolean isFalling) {
        if (!regularMace.get() || !isFalling) return 0;
        return stack.getItem() instanceof MaceItem ? 40 : 0;
    }

    private boolean hasFireProtectionArmor(LivingEntity entity) {
        for (EquipmentSlot slot : AttributeModifierSlot.ARMOR) {
            ItemStack stack = entity.getEquippedStack(slot);
            if (stack.isEmpty()) continue;
            if (Utils.getEnchantmentLevel(stack, Enchantments.FIRE_PROTECTION) > 0) return true;
        }
        return false;
    }

    // ================================================================
    //  Debug HUD
    // ================================================================

    private void updateDebugHud() {
        if (!debugHud.get()) {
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
        if (mc.player == null) return Text.literal("AttributeSwap");

        MutableText t = Text.literal("§7[§bASwap§7] ");

        // 模式
        t.append(Text.literal(mode.get() == Mode.Simple ? "§fSimple" : "§fSmart"));

        // 手持物品 + 槽位
        ItemStack held = mc.player.getMainHandStack();
        int heldSlot = mc.player.getInventory().getSelectedSlot() + 1;
        String heldName = held.isEmpty() ? "§8Empty" : "§e" + abbreviate(held.getName().getString(), 12);
        t.append(Text.literal(" §7| Hold " + heldName + "§7@" + heldSlot));

        // 最近一次决策（1.5s 内绿色，之后暗灰）
        if (lastDecision != null) {
            long age = System.currentTimeMillis() - lastDecisionTime;
            String color = age < 1500 ? "§a" : "§8";
            t.append(Text.literal(" §7| Last " + color + lastDecision));
        }

        // 目标快照
        if (lastTargetSnap != null) {
            t.append(Text.literal(" §7| Tgt " + lastTargetSnap));
        }

        return t;
    }

    private String buildTargetSnap(Entity target) {
        String name = target.getName().getString();
        double dist = mc.player != null ? mc.player.distanceTo(target) : 0;

        if (!(target instanceof LivingEntity living)) {
            return String.format("§e%s §7%.1fm", name, dist);
        }

        double armor = living.getAttributeValue(EntityAttributes.ARMOR);
        float health = living.getHealth();
        String block = living.isBlocking() ? " §cBLK" : "";

        return String.format("§e%s §7%.1fm §f%.0fHP §f%.0fAR%s",
            name, dist, health, armor, block);
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    public enum Mode {
        Simple,
        Smart
    }
}
