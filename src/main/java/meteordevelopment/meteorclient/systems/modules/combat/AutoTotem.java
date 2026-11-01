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
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

import java.util.List;

public class AutoTotem extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgMainHand = settings.createGroup("Main Hand");

    // ---- 副手相关设置 ----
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

    private final Setting<List<Item>> offhandExempt = sgGeneral.add(new ItemListSetting.Builder()
        .name("offhand-exempt")
        .description("Vanilla mode will not move a totem to the offhand while the offhand holds one of these items.")
        .defaultValue(Items.SHIELD, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE)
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
    public boolean locked;
    private int totems, ticks;
    private boolean screenOpenLastTick;
    private boolean processedScreen;
    private int openScreenDelay;

    // 主手状态
    private boolean mainHandNeedsRefill = false;
    private boolean mainHandLockOnce = false;

    // 图腾状态追踪
    private boolean prevMainHandHadTotem = false;
    private boolean prevOffHandHadTotem = false;

    // totem pop 追踪
    private int tickCounter = 0;
    private int lastTotemPopTick = -1;
    private static final int TOTEM_POP_WINDOW = 3;

    public AutoTotem() {
        super(Categories.Combat, "auto-totem", "Automatically equips a totem in your offhand and optionally main hand.");
    }

    @Override
    public void onActivate() {
        screenOpenLastTick = false;
        processedScreen = false;
        openScreenDelay = 0;
        mainHandNeedsRefill = false;
        mainHandLockOnce = false;
        tickCounter = 0;
        lastTotemPopTick = -1;

        if (mc.player != null) {
            if (mainHandEnable.get()) {
                int targetSlot = mainHandSlot.get() - 1;
                prevMainHandHadTotem = mc.player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;
            } else {
                prevMainHandHadTotem = false;
            }
            prevOffHandHadTotem = mc.player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING;
        } else {
            prevMainHandHadTotem = false;
            prevOffHandHadTotem = false;
        }
    }

    @Override
    public void onDeactivate() {
        mainHandNeedsRefill = false;
        mainHandLockOnce = false;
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
        if (mc.player == null || mc.world == null) return;

        tickCounter++;

        // 0. 图腾消耗检测
        detectTotemConsumption();

        FindItemResult allResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
        totems = allResult.count();

        if (totems <= 0) {
            locked = false;
        }

        // 1. 副手图腾逻辑
        if (mode.get() != Mode.Vanilla) {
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

                ItemStack offhandStack = mc.player.getOffHandStack();
                boolean offhandExempted = offhandExempt.get().contains(offhandStack.getItem());

                if (!offhandExempted && offhandStack.getItem() != Items.TOTEM_OF_UNDYING) {
                    var interactionManager = mc.interactionManager;

                    if (interactionManager != null && isContainer) {
                        HandledScreen<?> screen = (HandledScreen<?>) mc.currentScreen;
                        ScreenHandler handler = screen.getScreenHandler();
                        int totalSlots = handler.slots.size();
                        int containerSlotCount = totalSlots - 37;

                        for (int i = 0; i < containerSlotCount; i++) {
                            ItemStack stack = handler.getSlot(i).getStack();
                            if (stack.getItem() == Items.TOTEM_OF_UNDYING) {
                                interactionManager.clickSlot(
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

        // 2. 主手图腾补充
        if (mainHandEnable.get() && mainHandNeedsRefill && mc.currentScreen instanceof HandledScreen) {
            int targetSlot = mainHandSlot.get() - 1;
            ItemStack mainStack = mc.player.getInventory().getStack(targetSlot);

            if (mainStack.getItem() != Items.TOTEM_OF_UNDYING) {
                FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                if (result.found() && result.slot() != targetSlot) {
                    InvUtils.quickSwap().from(result.slot()).to(targetSlot);
                }
            }

            mainHandNeedsRefill = false;
        }

        // 3. 主手锁定逻辑
        if (mainHandEnable.get()) {
            int targetSlot = mainHandSlot.get() - 1;
            float currentHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount();
            int threshold = mainHandMinHealth.get();
            boolean healthLow = currentHealth <= threshold;

            boolean isUsingItem = mainHandPauseOnUse.get() && mc.player.isUsingItem();
            boolean hasTotem = mc.player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;

            boolean canLock = healthLow && !isUsingItem && hasTotem;

            if (!canLock) {
                mainHandLockOnce = false;
            } else {
                switch (mainHandLockMode.get()) {
                    case Continuous -> {
                        if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                            mc.player.getInventory().setSelectedSlot(targetSlot);
                        }
                        for (int i = 0; i < 9; i++) {
                            mc.options.hotbarKeys[i].setPressed(false);
                        }
                    }
                    case Once -> {
                        if (!mainHandLockOnce) {
                            if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                                mc.player.getInventory().setSelectedSlot(targetSlot);
                            }
                            mainHandLockOnce = true;
                        }
                    }
                    case Disabled -> mainHandLockOnce = false;
                }
            }
        }
    }

    private void detectTotemConsumption() {
        if (mc.player == null) return;

        PlayerEntity player = mc.player;
        int targetSlot = mainHandSlot.get() - 1;

        boolean currentMainHadTotem = mainHandEnable.get()
            && player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;

        boolean currentOffHadTotem = player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING;

        boolean recentTotemPop = lastTotemPopTick >= 0
            && (tickCounter - lastTotemPopTick) <= TOTEM_POP_WINDOW;

        if (mainHandEnable.get() && prevMainHandHadTotem && !currentMainHadTotem && recentTotemPop) {
            mainHandNeedsRefill = true;
            mainHandLockOnce = false;
        }

        if (prevOffHandHadTotem
            && !currentOffHadTotem
            && mode.get() == Mode.Vanilla
            && mainHandEnable.get()
            && player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING) {
            player.getInventory().setSelectedSlot(targetSlot);
        }

        prevMainHandHadTotem = currentMainHadTotem;
        prevOffHandHadTotem = currentOffHadTotem;
    }

    @EventHandler(priority = EventPriority.HIGH)
    private void onReceivePacket(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityStatusS2CPacket p)) return;
        if (p.getStatus() != EntityStatuses.USE_TOTEM_OF_UNDYING) return;

        Entity entity = p.getEntity(mc.world);
        if (entity == null || !entity.equals(mc.player)) return;

        lastTotemPopTick = tickCounter;
        ticks = 0;
    }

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
        Continuous,
        Once,
        Disabled
    }
}
