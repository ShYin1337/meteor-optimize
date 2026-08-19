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

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Determines when to hold a totem.")
        .defaultValue(Mode.Smart)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("The ticks between slot movements.")
        .defaultValue(0)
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

    // ---- Vanilla 模式专用设置 ----
    private final Setting<Integer> swapDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-delay")
        .description("Delay in ticks after opening inventory/container before swapping (Vanilla mode).")
        .defaultValue(1)
        .min(0)
        .max(10)
        .sliderMax(10)
        .visible(() -> mode.get() == Mode.Vanilla)
        .build()
    );

    public boolean locked;
    private int totems, ticks;
    private boolean screenOpenLastTick;
    private boolean processedScreen; // 当前屏幕是否已处理过
    private int openScreenDelay;

    public AutoTotem() {
        super(Categories.Combat, "auto-totem", "Automatically equips a totem in your offhand.");
    }

    @Override
    public void onActivate() {
        screenOpenLastTick = false;
        processedScreen = false;
        openScreenDelay = 0;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onTick(TickEvent.Pre event) {
        // ---- 查找背包中的图腾（不包括快捷栏） ----
        FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
        // 用于统计总数（包括快捷栏和副手）的图腾数量
        FindItemResult allResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
        totems = allResult.count();

        if (totems <= 0) {
            locked = false;
        }

        // ---- Vanilla 模式 ----
        if (mode.get() == Mode.Vanilla) {
            boolean screenOpen = mc.currentScreen != null;

            // 检测刚打开屏幕
            if (screenOpen && !screenOpenLastTick) {
                openScreenDelay = swapDelay.get();
                processedScreen = false; // 新屏幕，重置处理状态
            }

            if (openScreenDelay > 0) {
                openScreenDelay--;
            }

            // 条件：屏幕打开、延迟结束、未处理过、且副手没有图腾
            if (screenOpen && openScreenDelay == 0 && !processedScreen && ticks >= delay.get() && mc.player.getOffHandStack().getItem() != Items.TOTEM_OF_UNDYING) {
                boolean swapped = false;

                // 判断屏幕类型
                boolean isContainer = mc.currentScreen instanceof HandledScreen && !(mc.currentScreen instanceof InventoryScreen);
                boolean isInventory = mc.currentScreen instanceof InventoryScreen;

                if (isContainer) {
                    // ---- 容器优先：先扫描容器 ----
                    HandledScreen<?> screen = (HandledScreen<?>) mc.currentScreen;
                    ScreenHandler handler = screen.getScreenHandler();
                    int totalSlots = handler.slots.size();
                    int containerSlotCount = totalSlots - 37; // 玩家物品栏+副手+装备共37个槽

                    for (int i = 0; i < containerSlotCount; i++) {
                        ItemStack stack = handler.getSlot(i).getStack();
                        if (stack.getItem() == Items.TOTEM_OF_UNDYING) {
                            // 容器中找到图腾，执行交换
                            mc.interactionManager.clickSlot(
                                handler.syncId,
                                i,               // 容器槽位ID
                                40,              // button=40 表示副手
                                SlotActionType.SWAP,
                                mc.player
                            );
                            swapped = true;
                            break;
                        }
                    }

                    // 如果容器中没有图腾，再检查背包（仅主背包，排除快捷栏）
                    if (!swapped && result.found() && result.slot() != SlotUtils.OFFHAND) {
                        // 背包中有图腾且不在副手，使用 quickSwap
                        InvUtils.quickSwap().from(result.slot()).toOffhand();
                        swapped = true;
                    }
                } else if (isInventory) {
                    // ---- 玩家背包：直接使用 quickSwap（仅主背包，排除快捷栏） ----
                    if (result.found() && result.slot() != SlotUtils.OFFHAND) {
                        InvUtils.quickSwap().from(result.slot()).toOffhand();
                        swapped = true;
                    }
                }

                if (swapped) {
                    processedScreen = true;
                    ticks = 0;
                }
            }

            // 关闭屏幕时重置处理状态
            if (!screenOpen) {
                processedScreen = false;
                openScreenDelay = 0;
            }

            screenOpenLastTick = screenOpen;
            ticks++;
            return;
        }

        // ---- Smart / Strict 模式 ----
        if (ticks >= delay.get()) {
            boolean low = mc.player.getHealth() + mc.player.getAbsorptionAmount() - PlayerUtils.possibleHealthReductions(explosion.get(), fall.get()) <= health.get();
            boolean ely = elytra.get() && mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA && mc.player.isGliding();

            locked = mode.get() == Mode.Strict || (mode.get() == Mode.Smart && (low || ely));

            if (locked && mc.player.getOffHandStack().getItem() != Items.TOTEM_OF_UNDYING) {
                // Smart/Strict 模式继续使用 move，从所有背包（包括快捷栏）拿图腾
                // 这里保持原有行为不变
                FindItemResult smartResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
                if (smartResult.found()) {
                    InvUtils.move().from(smartResult.slot()).toOffhand();
                }
            }

            ticks = 0;
            return;
        }

        ticks++;
    }

    @EventHandler(priority = EventPriority.HIGH)
    private void onReceivePacket(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityStatusS2CPacket p)) return;
        if (p.getStatus() != EntityStatuses.USE_TOTEM_OF_UNDYING) return;

        Entity entity = p.getEntity(mc.world);
        if (entity == null || !entity.equals(mc.player)) return;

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
}
