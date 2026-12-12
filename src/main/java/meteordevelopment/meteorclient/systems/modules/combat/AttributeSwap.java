/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixininterface.IClientPlayerInteractionManager;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.AxeItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;
import net.minecraft.item.TridentItem;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

public class AttributeSwap extends Module {
    // ---- 判定阈值 ----
    private static final double SMASH_FALL = 1.5;        // 猛击判定：下落 > 1.5
    private static final double DENSITY_FALL = 16.0;     // 下落 > 16 直接判致密
    private static final double BREACH_CHARGE = 0.8;     // 蓄力 > 0.8 判破甲
    private static final double BREACH_ARMOR = 8.0;      // 护甲 > 8（护甲栏 40%）每击切破甲
    private static final double SPEAR_RAY_DIST = 4.5;    // 长矛射线距离
    private static final double SPEAR_HITBOX_MIN = 3.0;  // 射中实体距离下限

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgShield = settings.createGroup("Shield Break");
    private final SettingGroup sgMace = settings.createGroup("Mace");
    private final SettingGroup sgSpear = settings.createGroup("Spear");

    // ---- General ----
    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to the original hotbar slot after a delay.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> swapBackDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-back-delay")
        .description("Swap back delay (tick).")
        .defaultValue(1)
        .range(1, 20)
        .visible(swapBack::get)
        .build()
    );

    private final Setting<Boolean> debugHud = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show swap decisions and target info on the notification HUD.")
        .defaultValue(false)
        .build()
    );

    // ---- Shield Break ----
    private final Setting<Boolean> smartShieldBreak = sgShield.add(new BoolSetting.Builder()
        .name("shield-breaker")
        .description("Swaps to an axe when the target is blocking. When falling, breaks the shield with an axe first, then smashes with the best mace.")
        .defaultValue(true)
        .build()
    );

    // ---- Mace ----
    private final Setting<Boolean> maceSwapping = sgMace.add(new BoolSetting.Builder()
        .name("mace-swapping")
        .description("Enables mace swapping for smash attacks (falling more than 1.5 blocks).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> regularMace = sgMace.add(new BoolSetting.Builder()
        .name("regular-mace")
        .description("Swaps to a regular Mace when falling if no better option is available.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enchantDensity = sgMace.add(new BoolSetting.Builder()
        .name("density")
        .description("Swaps to a Mace with Density to deal increased damage when falling.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enchantBreach = sgMace.add(new BoolSetting.Builder()
        .name("breach")
        .description("Swaps to a Mace with Breach to reduce the target's armor effectiveness.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enchantWindBurst = sgMace.add(new BoolSetting.Builder()
        .name("wind-burst")
        .description("Swaps to a Mace with Wind Burst to launch up when hitting while falling.")
        .defaultValue(false)
        .build()
    );

    // ---- Spear ----
    private final Setting<Boolean> spearSwapping = sgSpear.add(new BoolSetting.Builder()
        .name("spear-swapping")
        .description("Enables spear swapping for lunge and hitbox extension.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enchantLunge = sgSpear.add(new BoolSetting.Builder()
        .name("lunge")
        .description("Swaps to a spear with Lunge to dash forward when the crosshair ray hits nothing within 4.5 blocks.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> spearHitbox = sgSpear.add(new BoolSetting.Builder()
        .name("hitbox")
        .description("Swaps to a spear for extended reach when the ray hits an entity 3-4.5 blocks away.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> excludeLungeFromHitbox = sgSpear.add(new BoolSetting.Builder()
        .name("exclude-lunge-from-hitbox")
        .description("Don't use lunge-enchanted spears for hitbox extension.")
        .defaultValue(false)
        .visible(spearHitbox::get)
        .build()
    );

    // ---- 状态 ----
    private int lastSwapTick = -1;
    private boolean shieldBreakerUsed = false;   // 当前坠落阶段内是否已切斧破盾
    private boolean shieldAxeSwap = false;       // 本次 swap 是破盾序列的斧头步（不切回）
    private int shieldOriginalSlot = -1;         // 破盾序列开始前的原始槽位
    private double shieldBreakCharge = -1;       // 切斧前捕获的蓄力百分比

    // ---- Debug HUD ----
    private static final String DEBUG_KEY = "attribute-swap";
    private boolean wasDebugOn = false;
    private String pendingReason = null;
    private String lastDecision = null;
    private long lastDecisionTime = 0;
    private String lastTargetSnap = null;

    public AttributeSwap() {
        super(Categories.Combat, "attribute-swap", "Swaps to the best item for the current situation when you attack.");
    }

    @Override
    public void onActivate() {
        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
        pendingReason = null;
        lastDecision = null;
        lastDecisionTime = 0;
        lastTargetSnap = null;
        lastSwapTick = -1;
        shieldBreakerUsed = false;
        shieldAxeSwap = false;
        shieldOriginalSlot = -1;
        shieldBreakCharge = -1;
    }

    @Override
    public void onDeactivate() {
        lastSwapTick = -1;
        shieldBreakerUsed = false;
        shieldAxeSwap = false;
        shieldOriginalSlot = -1;
        shieldBreakCharge = -1;
        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    // ================================================================
    //  Events
    // ================================================================

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        // 落地（非猛击状态）时重置坠落阶段状态
        if (mc.player != null && mc.player.fallDistance <= SMASH_FALL) {
            shieldBreakerUsed = false;
            shieldOriginalSlot = -1;
            shieldBreakCharge = -1;
        }
        updateDebugHud();
    }

    @EventHandler
    private void onAttack(DoAttackEvent event) {
        if (mc.player == null) return;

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

        if (target != null) lastTargetSnap = buildTargetSnap(target);

        int slot;

        // 1. 破盾秒切（对方举盾）
        slot = findShieldBreakSlot(target);
        if (slot >= 0) { pendingReason = "SHIELD"; return slot; }

        // 2. 猛击判定（下落 > 1.5）
        slot = findMaceSmashSlot(target);
        if (slot >= 0) { pendingReason = "MACE"; return slot; }

        // 3. 非猛击判定（高护甲每击切破甲）
        slot = findBreachSlot(target);
        if (slot >= 0) { pendingReason = "BREACH"; return slot; }

        // 4. 长矛秒切（突进 / 距离扩展）
        if (!killAuraContext && target == null) {
            slot = findLungeSlot();
            if (slot >= 0) { pendingReason = "LUNGE"; return slot; }
        }
        slot = findSpearHitboxSlot();
        if (slot >= 0) { pendingReason = "SPEAR"; return slot; }

        return -1;
    }

    // ================================================================
    //  破盾秒切
    // ================================================================

    private int findShieldBreakSlot(Entity target) {
        if (target == null || !smartShieldBreak.get()) return -1;
        if (!(target instanceof LivingEntity living) || !EntityUtils.isEffectivelyBlocking(living)) return -1;
        if (mc.player == null) return -1;

        // 下落 > 1.5：破盾锤特殊处理——每个坠落阶段第一下切斧，之后直到落地都切最佳重锤
        if (maceSwapping.get() && mc.player.fallDistance > SMASH_FALL) {
            if (!shieldBreakerUsed) {
                int axeSlot = findInHotbar(item -> item.getItem() instanceof AxeItem);
                if (axeSlot != -1) {
                    shieldBreakerUsed = true;
                    shieldOriginalSlot = mc.player.getInventory().getSelectedSlot();
                    // 捕获切斧前的蓄力百分比，锤步的致密/破甲判定沿用该值
                    shieldBreakCharge = mc.player.getAttackCooldownProgress(0.5f);
                    shieldAxeSwap = true;
                    return axeSlot;
                }
            } else {
                int maceSlot = getBestMaceSlot(living, shouldPreferBreach());
                if (maceSlot != -1) return maceSlot;
            }
            // 无斧/无锤则落到普通破盾
        }

        // 非下落（或下落但无斧无锤）：切斧破盾
        if (!(mc.player.getMainHandStack().getItem() instanceof AxeItem)) {
            return findInHotbar(item -> item.getItem() instanceof AxeItem);
        }

        return -1;
    }

    // ================================================================
    //  猛击判定（下落 > 1.5，无需手持武器）
    // ================================================================

    private int findMaceSmashSlot(Entity target) {
        if (target == null || mc.player == null) return -1;
        if (!maceSwapping.get()) return -1;
        if (mc.player.fallDistance <= SMASH_FALL) return -1;

        return getBestMaceSlot(target, shouldPreferBreach());
    }

    private boolean shouldPreferBreach() {
        if (mc.player == null) return false;

        // 下落 > 16 直接判致密
        if (mc.player.fallDistance > DENSITY_FALL) return false;

        // 蓄力 > 0.8 判破甲（破盾序列沿用切斧前捕获的蓄力）
        return getSmashCharge() > BREACH_CHARGE;
    }

    private double getSmashCharge() {
        if (shieldBreakCharge >= 0) return shieldBreakCharge;
        return mc.player.getAttackCooldownProgress(0.5f);
    }

    private int getBestMaceSlot(Entity target, boolean preferBreach) {
        if (mc.player == null) return -1;

        boolean isLiving = target instanceof LivingEntity;
        double armor = isLiving ? ((LivingEntity) target).getAttributeValue(EntityAttributes.ARMOR) : 0;

        int bestSlot = -1;
        double bestScore = -Double.MAX_VALUE;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!(stack.getItem() instanceof MaceItem)) continue;

            double score = 0;
            if (regularMace.get()) score += 40;

            if (preferBreach) {
                // 破甲模式
                if (enchantBreach.get() && isLiving && armor > 0) {
                    int lvl = Utils.getEnchantmentLevel(stack, Enchantments.BREACH);
                    if (lvl > 0) score += lvl * armor * 0.3;
                }
            } else {
                // 致密模式
                if (enchantDensity.get()) {
                    int lvl = Utils.getEnchantmentLevel(stack, Enchantments.DENSITY);
                    if (lvl > 0) score += 50 + lvl * mc.player.fallDistance * 2;
                }
            }

            if (enchantWindBurst.get()) {
                int lvl = Utils.getEnchantmentLevel(stack, Enchantments.WIND_BURST);
                if (lvl > 0) score += lvl * 20;
            }

            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }

        return bestSlot;
    }

    // ================================================================
    //  非猛击判定（下落 < 1.5）：高护甲每击切破甲
    // ================================================================

    private int findBreachSlot(Entity target) {
        if (target == null || mc.player == null) return -1;
        if (!(target instanceof LivingEntity living)) return -1;
        if (!enchantBreach.get()) return -1;
        if (mc.player.fallDistance >= SMASH_FALL) return -1;
        if (!isHoldingSwordAxeTrident()) return -1;

        double armor = living.getAttributeValue(EntityAttributes.ARMOR);
        if (armor <= BREACH_ARMOR) return -1;

        return getBestBreachMaceSlot();
    }

    private boolean isHoldingSwordAxeTrident() {
        if (mc.player == null) return false;
        ItemStack stack = mc.player.getMainHandStack();
        return stack.isIn(ItemTags.SWORDS) || stack.isIn(ItemTags.AXES) || stack.getItem() instanceof TridentItem;
    }

    private int getBestBreachMaceSlot() {
        if (mc.player == null) return -1;

        int bestSlot = -1;
        int bestBreach = 0;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!(stack.getItem() instanceof MaceItem)) continue;

            int lvl = Utils.getEnchantmentLevel(stack, Enchantments.BREACH);
            if (lvl > bestBreach) {
                bestBreach = lvl;
                bestSlot = i;
            }
        }

        return bestSlot;
    }

    // ================================================================
    //  长矛秒切
    // ================================================================

    // 1. 准心射线在前方 4.5 格内没射中任何实体或方块 → 长矛突进（必须有突进附魔）
    private int findLungeSlot() {
        if (mc.player == null || mc.world == null) return -1;
        if (!spearSwapping.get() || !enchantLunge.get()) return -1;
        if (mc.player.isGliding()) return -1;

        if (rayHitsAnythingWithin(SPEAR_RAY_DIST)) return -1;

        return getSmartSpearSlot(true);
    }

    // 2. 射中实体的距离大于 3 且小于 4.5 → 切长矛（优先无突进附魔）
    private int findSpearHitboxSlot() {
        if (mc.player == null || mc.world == null) return -1;
        if (!spearSwapping.get() || !spearHitbox.get()) return -1;

        double dist = rayEntityDistance();
        if (dist <= SPEAR_HITBOX_MIN || dist >= SPEAR_RAY_DIST) return -1;

        return getSmartSpearSlot(false);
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

    // ---- 准心射线 ----

    private boolean rayHitsAnythingWithin(double maxDist) {
        if (mc.player == null || mc.world == null) return false;

        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(maxDist));

        for (Entity entity : mc.world.getEntities()) {
            if (entity == mc.player) continue;
            if (entity.getBoundingBox().raycast(start, end).isPresent()) return true;
        }

        BlockHitResult hit = mc.world.raycast(new RaycastContext(
            start, end,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));
        return hit.getType() == HitResult.Type.BLOCK;
    }

    private double rayEntityDistance() {
        if (mc.player == null || mc.world == null) return -1;

        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(SPEAR_RAY_DIST));

        double best = -1;
        for (Entity entity : mc.world.getEntities()) {
            if (entity == mc.player) continue;

            var hit = entity.getBoundingBox().raycast(start, end);
            if (hit.isPresent()) {
                double d = start.distanceTo(hit.get());
                if (best < 0 || d < best) best = d;
            }
        }

        return best;
    }

    // ================================================================
    //  Swap execution
    // ================================================================

    private int findInHotbar(Predicate<ItemStack> isGood) {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            if (isGood.test(mc.player.getInventory().getStack(i))) return i;
        }
        return -1;
    }

    private void doSwap(int slotIndex) {
        if (slotIndex < 0 || slotIndex > 8 || mc.player == null) return;
        if (slotIndex == mc.player.getInventory().getSelectedSlot()) return;
        // 每个 tick 只允许一次 swap（避免 DoAttackEvent + AttackEntityEvent 双重触发相互覆盖）
        if (lastSwapTick == mc.player.age) return;
        lastSwapTick = mc.player.age;

        boolean axeStep = shieldAxeSwap;
        shieldAxeSwap = false;

        int startSlot = mc.player.getInventory().getSelectedSlot();

        // HotbarSlotClick 风格设置槽位：切换后立即同步给服务端，保证本次攻击使用切换后的物品
        mc.player.getInventory().setSelectedSlot(slotIndex);
        if (mc.interactionManager != null) {
            ((IClientPlayerInteractionManager) mc.interactionManager).meteor$syncSelected();
        }

        // 记录决策（swap 成功后）
        lastDecision = (pendingReason != null ? pendingReason : "?") + "->" + (slotIndex + 1);
        lastDecisionTime = System.currentTimeMillis();
        pendingReason = null;

        // 破盾序列的斧头步不切回（下一 tick 还要切锤），只在锤步切回原始槽位
        if (!axeStep) {
            int backSlot = shieldOriginalSlot >= 0 ? shieldOriginalSlot : startSlot;
            shieldOriginalSlot = -1;

            if (swapBack.get()) {
                new Thread(() -> {
                    Uninterruptibles.sleepUninterruptibly(swapBackDelay.get() * 50L, TimeUnit.MILLISECONDS);
                    mc.execute(() -> {
                        // 仅当仍停留在被切到的槽位时才切回，避免覆盖后续操作
                        if (mc.player != null && mc.player.getInventory().getSelectedSlot() == slotIndex) {
                            // 只改客户端槽位、不立即发包同步，交给原版 handleInputEvents 在下一 tick 自然同步，
                            // 避免切回瞬间发包触发 GrimAC 的 post 检测
                            mc.player.getInventory().setSelectedSlot(backSlot);
                        }
                    });
                }).start();
            }
        }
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

        // 状态
        double fd = mc.player.fallDistance;
        if (fd > SMASH_FALL) t.append(Text.literal(String.format(" §7| §6SMASH%.1f", fd)));
        if (shieldBreakerUsed) t.append(Text.literal(" §7| §cSHBK"));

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
        String block = EntityUtils.isEffectivelyBlocking(living) ? " §cBLK" : "";

        return String.format("§e%s §7%.1fm §f%.0fHP §f%.0fAR%s",
            name, dist, health, armor, block);
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
