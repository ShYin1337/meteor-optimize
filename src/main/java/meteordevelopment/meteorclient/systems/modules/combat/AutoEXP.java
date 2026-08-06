/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.player.SlotUtils;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.component.type.AttributeModifierSlot;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashSet;
import java.util.Set;

public class AutoEXP extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Which items to repair.")
        .defaultValue(Mode.Both)
        .build()
    );

    private final Setting<Boolean> replenish = sgGeneral.add(new BoolSetting.Builder()
        .name("replenish")
        .description("Automatically replenishes exp into a selected hotbar slot.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> onlyGround = sgGeneral.add(new BoolSetting.Builder()
        .name("only-on-ground")
        .description("Only throw when the player is on the ground.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> slot = sgGeneral.add(new IntSetting.Builder()
        .name("exp-slot")
        .description("The slot to replenish exp into.")
        .visible(replenish::get)
        .defaultValue(6)
        .range(1, 9)
        .sliderRange(1, 9)
        .build()
    );

    private final Setting<Integer> minThreshold = sgGeneral.add(new IntSetting.Builder()
        .name("min-threshold")
        .description("The minimum durability percentage that an item needs to fall to, to be repaired.")
        .defaultValue(30)
        .range(1, 100)
        .sliderRange(1, 100)
        .build()
    );

    private final Setting<Integer> maxThreshold = sgGeneral.add(new IntSetting.Builder()
        .name("max-threshold")
        .description("The maximum durability percentage to repair items to.")
        .defaultValue(80)
        .range(1, 100)
        .sliderRange(1, 100)
        .build()
    );

    // ---- 投掷目标设置 ----
    private final Setting<Integer> searchRadius = sgGeneral.add(new IntSetting.Builder()
        .name("search-radius")
        .description("Radius to search for a nearby block surface to throw at.")
        .defaultValue(4)
        .min(1)
        .max(8)
        .sliderMax(8)
        .build()
    );

    private final Setting<Boolean> preferCrosshair = sgGeneral.add(new BoolSetting.Builder()
        .name("prefer-crosshair")
        .description("If you are already looking at a close block, throw without rotating.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> crosshairDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("crosshair-distance")
        .description("Maximum distance to consider 'close' for the crosshair target.")
        .defaultValue(1.0)
        .min(0.5)
        .max(3.0)
        .sliderMax(3.0)
        .visible(preferCrosshair::get)
        .build()
    );

    private int repairingI;
    private boolean rotating; // 标记是否正在旋转等待
    private FindItemResult currentExp; // 当前使用的经验瓶

    public AutoEXP() {
        super(Categories.Combat, "auto-exp", "Automatically repairs your armor and tools in pvp.");
    }

    @Override
    public void onActivate() {
        repairingI = -1;
        rotating = false;
        currentExp = null;
        Rotations.stopLooking();
    }

    @Override
    public void onDeactivate() {
        Rotations.stopLooking();
        rotating = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (onlyGround.get() && !mc.player.isOnGround()) {
            return;
        }

        if (rotating) return; // 等待旋转完成

        // ---- 查找需要修复的物品 ----
        if (repairingI == -1) {
            if (mode.get() != Mode.Hands) {
                for (EquipmentSlot slot : AttributeModifierSlot.ARMOR) {
                    ItemStack stack = mc.player.getEquippedStack(slot);
                    if (needsRepair(stack, minThreshold.get())) {
                        repairingI = SlotUtils.ARMOR_START + slot.getEntitySlotId();
                        break;
                    }
                }
            }

            if (mode.get() != Mode.Armor && repairingI == -1) {
                for (Hand hand : Hand.values()) {
                    if (needsRepair(mc.player.getStackInHand(hand), minThreshold.get())) {
                        repairingI = hand == Hand.MAIN_HAND ? mc.player.getInventory().getSelectedSlot() : SlotUtils.OFFHAND;
                        break;
                    }
                }
            }

            // 没有需要修复的物品 → 停止转头并退出
            if (repairingI == -1) {
                Rotations.stopLooking();
                return;
            }
        }

        // ---- 检查物品是否已修好 ----
        ItemStack repairingStack = mc.player.getInventory().getStack(repairingI);
        if (!needsRepair(repairingStack, maxThreshold.get())) {
            // 修好了！停止转头并清除状态
            Rotations.stopLooking();
            repairingI = -1;
            currentExp = null;
            return;
        }

        // ---- 查找经验瓶 ----
        FindItemResult exp = InvUtils.find(Items.EXPERIENCE_BOTTLE);
        if (!exp.found()) {
            Rotations.stopLooking();
            return;
        }

        // ---- 将经验瓶移到快捷栏（如果需要） ----
        if (!exp.isHotbar() && !exp.isOffhand()) {
            if (!replenish.get()) return;
            InvUtils.move().from(exp.slot()).toHotbar(slot.get() - 1);
            // 重新获取经验瓶（槽位已变）
            exp = InvUtils.find(Items.EXPERIENCE_BOTTLE);
            if (!exp.found()) return;
        }

        currentExp = exp;

        // ---- 投掷经验瓶 ----
        throwExperience();
    }

    // ==================== 核心投掷逻辑 ====================

    private void throwExperience() {
        // 1. 检查当前准心是否指向很近的方块
        if (preferCrosshair.get() && mc.crosshairTarget != null && mc.crosshairTarget.getType() == HitResult.Type.BLOCK) {
            BlockHitResult hit = (BlockHitResult) mc.crosshairTarget;
            double dist = mc.player.getEyePos().distanceTo(hit.getPos());
            if (dist <= crosshairDistance.get()) {
                // 直接投掷，不旋转
                performThrow(currentExp);
                return;
            }
        }

        // 2. 动态查找最近的可见方块表面
        Vec3d target = findDynamicTarget();

        if (target != null) {
            // 标记正在旋转，防止重复触发
            rotating = true;
            Rotations.rotate(
                Rotations.getYaw(target),
                Rotations.getPitch(target),
                80,
                false,
                150,
                0,
                () -> {
                    rotating = false;
                    performThrow(currentExp);
                }
            );
        } else {
            // 3. 找不到合适目标，回退到朝下投掷
            rotating = true;
            Rotations.rotate(
                mc.player.getYaw(),
                90,
                50,
                false,
                150,
                0,
                () -> {
                    rotating = false;
                    performThrow(currentExp);
                }
            );
        }
    }

    /**
     * 动态搜索最近的可见方块表面（每 tick 重新计算）
     */
    private Vec3d findDynamicTarget() {
        if (mc.player == null || mc.world == null) return null;

        int radius = searchRadius.get();
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();

        Vec3d bestTarget = null;
        double bestDist = Double.MAX_VALUE;

        Set<BlockPos> checked = new HashSet<>();
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    pos.set(playerPos.getX() + dx, playerPos.getY() + dy, playerPos.getZ() + dz);
                    if (checked.contains(pos)) continue;
                    checked.add(pos.toImmutable());

                    if (!mc.world.getBlockState(pos).isSolid()) continue;

                    for (Direction face : Direction.values()) {
                        BlockPos neighbor = pos.offset(face);
                        if (mc.world.getBlockState(neighbor).isSolid()) continue;

                        // 使用 Rotations.canSee 进行精确的可见性检测
                        Vec3d faceCenter = Rotations.getFaceCenter(pos.toImmutable(), face);
                        Vec3d toTarget = faceCenter.subtract(eyePos);
                        Vec3d lookVec = mc.player.getRotationVec(1.0f);

                        // 必须在玩家前方
                        if (toTarget.dotProduct(lookVec) < 0) continue;

                        // 射线检测（使用 Rotations.canSee）
                        if (!Rotations.canSee(eyePos, faceCenter, pos.toImmutable(), face)) continue;

                        double dist = eyePos.distanceTo(faceCenter);
                        if (dist < bestDist) {
                            bestDist = dist;
                            bestTarget = faceCenter;
                        }
                    }
                }
            }
        }

        return bestTarget;
    }

    /**
     * 执行投掷经验瓶操作（安全槽位切换）
     */
    private void performThrow(FindItemResult exp) {
        if (exp == null || !exp.found()) return;

        int originalSlot = mc.player.getInventory().getSelectedSlot();

        // 如果经验瓶不在主手，切换到主手
        if (!exp.isMainHand()) {
            if (exp.isHotbar()) {
                // 在快捷栏：直接切换到主手
                mc.player.getInventory().setSelectedSlot(exp.slot());
                mc.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket(exp.slot()));
            } else if (exp.isOffhand()) {
                // 在副手：使用副手交互
                mc.interactionManager.interactItem(mc.player, Hand.OFF_HAND);
                // 恢复原槽位
                mc.player.getInventory().setSelectedSlot(originalSlot);
                mc.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket(originalSlot));
                return;
            } else {
                // 在背包中：先移动到快捷栏（理论上不会发生，因为前面已处理）
                return;
            }
        }

        // 主手投掷
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);

        // 恢复原槽位
        if (originalSlot != mc.player.getInventory().getSelectedSlot()) {
            mc.player.getInventory().setSelectedSlot(originalSlot);
            mc.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket(originalSlot));
        }
    }

    // ==================== 原有方法 ====================

    private boolean needsRepair(ItemStack itemStack, double threshold) {
        if (itemStack.isEmpty() || !Utils.hasEnchantments(itemStack, Enchantments.MENDING)) return false;
        return (itemStack.getMaxDamage() - itemStack.getDamage()) / (double) itemStack.getMaxDamage() * 100 <= threshold;
    }

    @Override
    public String getInfoString() {
        if (repairingI == -1) return "Idle";
        ItemStack stack = mc.player.getInventory().getStack(repairingI);
        if (stack.isEmpty()) return "None";
        int dur = (int) ((stack.getMaxDamage() - stack.getDamage()) / (double) stack.getMaxDamage() * 100);
        return dur + "%";
    }

    public enum Mode {
        Armor,
        Hands,
        Both
    }
}
