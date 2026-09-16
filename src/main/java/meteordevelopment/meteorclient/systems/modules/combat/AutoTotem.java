/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.SlotUtils;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;

public class AutoTotem extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgMainHand = settings.createGroup("Main Hand");

    // ---- 副手相关设置（原有） ----
    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Determines when to hold a totem.")
        .defaultValue(Mode.Smart)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("The ticks between slot movements.")
        .defaultValue(3)
        .min(0)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> health = sgGeneral.add(new IntSetting.Builder()
        .name("health")
        .description("The health to hold a totem at.")
        .defaultValue(10)
        .range(0, 36)
        .sliderMax(36)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> elytra = sgGeneral.add(new BoolSetting.Builder()
        .name("elytra")
        .description("Will always hold a totem when flying with elytra.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> fall = sgGeneral.add(new BoolSetting.Builder()
        .name("fall")
        .description("Will hold a totem when fall damage could kill you.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> explosion = sgGeneral.add(new BoolSetting.Builder()
        .name("explosion")
        .description("Will hold a totem when explosion damage could kill you.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Integer> swapDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-delay")
        .description("Delay in ticks after opening inventory/container before swapping (Vanilla mode).")
        .defaultValue(3)
        .min(0)
        .max(10)
        .sliderMax(10)
        .visible(() -> mode.get() == Mode.Vanilla)
        .build()
    );

    // ---- 主手图腾相关设置 ----
    private final Setting<Boolean> mainHandEnable = sgMainHand.add(new BoolSetting.Builder()
        .name("enable")
        .description("Enable main-hand totem features (refill + lock).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> mainHandSlot = sgMainHand.add(new IntSetting.Builder()
        .name("slot")
        .description("Hotbar slot (1-9) to place the main-hand totem.")
        .defaultValue(1)
        .range(1, 9)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<Integer> mainHandMinHealth = sgMainHand.add(new IntSetting.Builder()
        .name("min-health")
        .description("Health threshold to switch to main-hand totem slot.")
        .defaultValue(8)
        .min(0)
        .max(36)
        .sliderMax(36)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<MainHandLockMode> mainHandLockMode = sgMainHand.add(new EnumSetting.Builder<MainHandLockMode>()
        .name("lock-mode")
        .description("How to lock the main hand to the totem slot when health is low.")
        .defaultValue(MainHandLockMode.Once)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<Boolean> mainHandPauseOnUse = sgMainHand.add(new BoolSetting.Builder()
        .name("pause-on-use")
        .description("Pause main-hand locking while using an item (eating, blocking, etc.).")
        .defaultValue(true)
        .visible(mainHandEnable::get)
        .build()
    );

    // ---- 内部状态 ----
    public boolean locked; // 副手锁定状态
    private int totems, ticks;
    private boolean screenOpenLastTick;
    private boolean processedScreen;
    private int openScreenDelay;

    // 主手状态
    private boolean mainHandNeedsRefill = false; // 是否需要补充主手图腾
    private boolean mainHandLockActive = false;  // 主手锁定是否激活
    private boolean mainHandLockOnce = false;    // 单次锁定标记

    public AutoTotem() {
        super(Categories.Combat, "auto-totem", "Automatically equips a totem in your offhand and optionally main hand.");
    }

    @Override
    public void onActivate() {
        screenOpenLastTick = false;
        processedScreen = false;
        openScreenDelay = 0;
        mainHandNeedsRefill = false;
        mainHandLockActive = false;
        mainHandLockOnce = false;
    }

    @Override
    public void onDeactivate() {
        mainHandNeedsRefill = false;
        mainHandLockActive = false;
        mainHandLockOnce = false;
        // 恢复数字键
        resetHotbarKeys();
    }

    private void resetHotbarKeys() {
        if (mc.options != null) {
            for (int i = 0; i < 9; i++) {
                mc.options.hotbarKeys[i].setPressed(false);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onTick(TickEvent.Pre event) {
        // ---- 统计图腾总数 ----
        FindItemResult allResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
        totems = allResult.count();

        if (totems <= 0) {
            locked = false;
        }

        // ======================================================================
        //  1. 副手图腾逻辑（原有，保持不变）
        // ======================================================================
        if (mode.get() != Mode.Vanilla) {
            // Smart / Strict 模式
            if (ticks >= delay.get()) {
                boolean low = mc.player.getHealth() + mc.player.getAbsorptionAmount() - PlayerUtils.possibleHealthReductions(explosion.get(), fall.get()) <= health.get();
                boolean ely = elytra.get() && mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA && mc.player.isGliding();

                locked = mode.get() == Mode.Strict || (mode.get() == Mode.Smart && (low || ely));

                if (locked && mc.player.getOffHandStack().getItem() != Items.TOTEM_OF_UNDYING) {
                    FindItemResult smartResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
                    if (smartResult.found()) {
                        InvUtils.move().from(smartResult.slot()).toOffhand();
                    }
                }

                ticks = 0;
            } else {
                ticks++;
            }
        } else {
            // ---- Vanilla 模式（包含副手逻辑） ----
            boolean screenOpen = mc.currentScreen != null;

            if (screenOpen && !screenOpenLastTick) {
                openScreenDelay = swapDelay.get();
                processedScreen = false;
            }

            if (openScreenDelay > 0) {
                openScreenDelay--;
            }

            if (screenOpen && openScreenDelay == 0 && !processedScreen && ticks >= delay.get()) {
                boolean swapped = false;
                boolean isContainer = mc.currentScreen instanceof HandledScreen && !(mc.currentScreen instanceof InventoryScreen);
                boolean isInventory = mc.currentScreen instanceof InventoryScreen;

                // ---- 副手交换（原有） ----
                if (mc.player.getOffHandStack().getItem() != Items.TOTEM_OF_UNDYING) {
                    if (isContainer) {
                        HandledScreen<?> screen = (HandledScreen<?>) mc.currentScreen;
                        ScreenHandler handler = screen.getScreenHandler();
                        int totalSlots = handler.slots.size();
                        int containerSlotCount = totalSlots - 37;

                        for (int i = 0; i < containerSlotCount; i++) {
                            ItemStack stack = handler.getSlot(i).getStack();
                            if (stack.getItem() == Items.TOTEM_OF_UNDYING) {
                                mc.interactionManager.clickSlot(
                                    handler.syncId,
                                    i,
                                    40,
                                    SlotActionType.SWAP,
                                    mc.player
                                );
                                swapped = true;
                                break;
                            }
                        }

                        if (!swapped) {
                            FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                            if (result.found() && result.slot() != SlotUtils.OFFHAND) {
                                InvUtils.quickSwap().from(result.slot()).toOffhand();
                                swapped = true;
                            }
                        }
                    } else if (isInventory) {
                        FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                        if (result.found() && result.slot() != SlotUtils.OFFHAND) {
                            InvUtils.quickSwap().from(result.slot()).toOffhand();
                            swapped = true;
                        }
                    }
                }

                if (swapped) {
                    processedScreen = true;
                    ticks = 0;
                }
            }

            if (!screenOpen) {
                processedScreen = false;
                openScreenDelay = 0;
            }
            screenOpenLastTick = screenOpen;
            ticks++;
        }

        // ======================================================================
        //  2. 主手图腾补充（仅当打开容器界面且需要补充时执行）
        // ======================================================================
        if (mainHandEnable.get() && mainHandNeedsRefill && mc.currentScreen instanceof HandledScreen) {
            int targetSlot = mainHandSlot.get() - 1;
            ItemStack mainStack = mc.player.getInventory().getStack(targetSlot);
            if (mainStack.getItem() != Items.TOTEM_OF_UNDYING) {
                // 搜索背包（9~35，不含快捷栏）
                FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                if (result.found() && result.slot() != targetSlot) {
                    InvUtils.quickSwap().from(result.slot()).to(targetSlot);
                    mainHandNeedsRefill = false;
                }
            } else {
                mainHandNeedsRefill = false;
            }
        }

        // ======================================================================
        //  3. 主手锁定逻辑（当血量低于阈值时）
        // ======================================================================
        if (mainHandEnable.get()) {
            int targetSlot = mainHandSlot.get() - 1;
            float currentHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount();
            int threshold = mainHandMinHealth.get();
            boolean healthLow = currentHealth <= threshold;

            // 检查是否在使用物品（如果启用了 pause-on-use）
            boolean isUsingItem = mainHandPauseOnUse.get() && mc.player.isUsingItem();

            // 检查主手槽位是否真的是图腾
            boolean hasTotem = mc.player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;

            if (healthLow && !isUsingItem && hasTotem) {
                // ---- 血量低且主手有图腾 ----
                switch (mainHandLockMode.get()) {
                    case Continuous -> {
                        // 持续锁定：强制保持到图腾槽位，屏蔽数字键
                        mainHandLockActive = true;
                        // 如果当前主手不是图腾槽位，切换过去
                        if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                            mc.player.getInventory().setSelectedSlot(targetSlot);
                        }
                        // 屏蔽数字键
                        for (int i = 0; i < 9; i++) {
                            mc.options.hotbarKeys[i].setPressed(false);
                        }
                    }
                    case Once -> {
                        // 单次切换：只切换一次，之后允许用户切换走
                        if (!mainHandLockOnce) {
                            if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                                mc.player.getInventory().setSelectedSlot(targetSlot);
                            }
                            mainHandLockOnce = true;
                            // 不屏蔽数字键，允许用户切换走
                        }
                        mainHandLockActive = false;
                    }
                    case Disabled -> {
                        // 禁用锁定
                        mainHandLockActive = false;
                        mainHandLockOnce = false;
                    }
                }
            } else {
                // ---- 血量恢复或主手没有图腾 ----
                mainHandLockOnce = false;
                if (mainHandLockActive) {
                    mainHandLockActive = false;
                }
                // 如果没有图腾（被消耗），不要锁定
            }

            // 额外情况：如果主手没有图腾但锁定激活，应解除锁定（防止锁定空手）
            if (!hasTotem) {
                mainHandLockActive = false;
                mainHandLockOnce = false;
            }
        }
    }

    // ---- 监听图腾消耗事件 ----
    @EventHandler(priority = EventPriority.HIGH)
    private void onReceivePacket(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityStatusS2CPacket p)) return;
        if (p.getStatus() != EntityStatuses.USE_TOTEM_OF_UNDYING) return;

        Entity entity = p.getEntity(mc.world);
        if (entity == null || !entity.equals(mc.player)) return;

        // 副手图腾消耗（原有）
        ticks = 0;

        // 主手图腾消耗检测：如果主手槽位是图腾，说明消耗的是主手
        if (mainHandEnable.get()) {
            int slotIndex = mainHandSlot.get() - 1;
            ItemStack mainStack = mc.player.getInventory().getStack(slotIndex);
            if (mainStack.getItem() == Items.TOTEM_OF_UNDYING) {
                // 标记需要补充
                mainHandNeedsRefill = true;
                // 如果锁定激活，暂时解除（因为主手图腾已消耗，无法锁定）
                mainHandLockActive = false;
                mainHandLockOnce = false;
            }
        }
    }

    // ---- 辅助方法 ----
    public boolean isLocked() {
        return isActive() && locked;
    }

    @Override
    public String getInfoString() {
        return String.valueOf(totems);
    }

    public enum Mode {
        Smart,
        Strict,
        Vanilla
    }

    public enum MainHandLockMode {
        /** 持续锁定：血量低时强制锁定到图腾槽位，屏蔽数字键 */
        Continuous,
        /** 单次切换：血量低时只切换一次，之后允许手动切换 */
        Once,
        /** 禁用锁定：不进行主手锁定 */
        Disabled
    }
}
