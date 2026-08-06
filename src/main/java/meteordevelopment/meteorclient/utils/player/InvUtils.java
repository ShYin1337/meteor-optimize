/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.mixininterface.IClientPlayerInteractionManager;
import net.minecraft.block.BlockState;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import org.jetbrains.annotations.Range;

import java.util.function.Predicate;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class InvUtils {
    private static final Action ACTION = new Action();
    public static int previousSlot = -1;

    private static final int HOTBAR_START = 0;
    private static final int HOTBAR_END = 8;
    private static final int OFFHAND = 45; // 仅玩家背包窗口有效

    private InvUtils() {}

    private static int getOffhandSlotId() {
        if (mc.player == null || mc.player.currentScreenHandler == null) return 45;
        ScreenHandler handler = mc.player.currentScreenHandler;
        int totalSlots = handler.slots.size();
        if (mc.currentScreen instanceof InventoryScreen || !(mc.currentScreen instanceof HandledScreen)) {
            return 45;
        }
        int containerSlotCount = totalSlots - 37;
        return containerSlotCount + 36;
    }

    // ---- Predicates ----
    public static boolean testInMainHand(Predicate<ItemStack> predicate) {
        return predicate.test(mc.player.getMainHandStack());
    }

    public static boolean testInMainHand(Item... items) {
        return testInMainHand(itemStack -> {
            for (var item : items) if (itemStack.isOf(item)) return true;
            return false;
        });
    }

    public static boolean testInOffHand(Predicate<ItemStack> predicate) {
        return predicate.test(mc.player.getOffHandStack());
    }

    public static boolean testInOffHand(Item... items) {
        return testInOffHand(itemStack -> {
            for (var item : items) if (itemStack.isOf(item)) return true;
            return false;
        });
    }

    public static boolean testInHands(Predicate<ItemStack> predicate) {
        return testInMainHand(predicate) || testInOffHand(predicate);
    }

    public static boolean testInHands(Item... items) {
        return testInMainHand(items) || testInOffHand(items);
    }

    public static boolean testInHotbar(Predicate<ItemStack> predicate) {
        if (testInHands(predicate)) return true;
        for (int i = 0; i <= 8; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (predicate.test(stack)) return true;
        }
        return false;
    }

    public static boolean testInHotbar(Item... items) {
        return testInHotbar(itemStack -> {
            for (var item : items) if (itemStack.isOf(item)) return true;
            return false;
        });
    }

    // ---- Finding ----
    public static FindItemResult findEmpty() {
        return find(ItemStack::isEmpty);
    }

    public static FindItemResult findInHotbar(Item... items) {
        return findInHotbar(itemStack -> {
            for (Item item : items) {
                if (itemStack.getItem() == item) return true;
            }
            return false;
        });
    }

    public static FindItemResult findInHotbar(Predicate<ItemStack> isGood) {
        if (testInOffHand(isGood)) {
            return new FindItemResult(SlotUtils.OFFHAND, mc.player.getOffHandStack().getCount());
        }

        if (testInMainHand(isGood)) {
            return new FindItemResult(mc.player.getInventory().getSelectedSlot(), mc.player.getMainHandStack().getCount());
        }

        return find(isGood, 0, 8);
    }

    public static FindItemResult find(Item... items) {
        return find(itemStack -> {
            for (Item item : items) {
                if (itemStack.getItem() == item) return true;
            }
            return false;
        });
    }

    public static FindItemResult find(Predicate<ItemStack> isGood) {
        if (mc.player == null) return new FindItemResult(0, 0);
        return find(isGood, 0, mc.player.getInventory().size() - 1);
    }

    public static FindItemResult find(Predicate<ItemStack> isGood, int start, int end) {
        if (mc.player == null) return new FindItemResult(0, 0);
        int slot = -1, count = 0;
        for (int i = start; i <= end; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (isGood.test(stack)) {
                if (slot == -1) slot = i;
                count += stack.getCount();
            }
        }
        return new FindItemResult(slot, count);
    }

    public static FindItemResult findFastestTool(BlockState state) {
        float bestScore = 1;
        int slot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isSuitableFor(state)) continue;
            float score = stack.getMiningSpeedMultiplier(state);
            if (score > bestScore) {
                bestScore = score;
                slot = i;
            }
        }
        return new FindItemResult(slot, 1);
    }

    // ---- Interactions ----
    public static boolean swap(int slot, boolean swapBack) {
        if (slot == OFFHAND) return true;
        if (slot < 0 || slot > 8) return false;
        if (swapBack && previousSlot == -1) previousSlot = mc.player.getInventory().getSelectedSlot();
        else if (!swapBack) previousSlot = -1;
        mc.player.getInventory().setSelectedSlot(slot);
        ((IClientPlayerInteractionManager) mc.interactionManager).meteor$syncSelected();
        return true;
    }

    public static boolean swapBack() {
        if (previousSlot == -1) return false;
        boolean return_ = swap(previousSlot, false);
        previousSlot = -1;
        return return_;
    }

    public static Action move() {
        ACTION.type = SlotActionType.PICKUP;
        ACTION.two = true;
        return ACTION;
    }

    public static Action click() {
        ACTION.type = SlotActionType.PICKUP;
        ACTION.two = false;
        return ACTION;
    }

    public static Action quickSwap() {
        ACTION.type = SlotActionType.SWAP;
        ACTION.two = false;
        return ACTION;
    }

    public static Action shiftClick() {
        ACTION.type = SlotActionType.QUICK_MOVE;
        ACTION.two = false;
        return ACTION;
    }

    public static Action drop() {
        ACTION.type = SlotActionType.THROW;
        ACTION.data = 1;
        ACTION.two = false;
        return ACTION;
    }

    public static Action dropOne() {
        ACTION.type = SlotActionType.THROW;
        ACTION.data = 0;
        ACTION.two = false;
        return ACTION;
    }

    public static void dropHand() {
        if (!mc.player.currentScreenHandler.getCursorStack().isEmpty())
            mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, ScreenHandler.EMPTY_SPACE_SLOT_INDEX, 0, SlotActionType.PICKUP, mc.player);
    }

    // ---- Action ----
    public static class Action {
        private SlotActionType type = null;
        private boolean two = false;
        private int from = -1;
        private int to = -1;
        private int data = 0;
        private boolean isRecursive = false;

        private Action() {}

        // From
        public Action fromId(int id) { from = id; return this; }
        public Action from(int index) { return fromId(index); }
        public Action fromHotbar(@Range(from = 0, to = 8) int i) { return fromId(i); }
        public Action fromOffhand() { return fromId(OFFHAND); }
        public Action fromMain(@Range(from = 0, to = 26) int i) { return fromId(9 + i); }
        public Action fromArmor(int i) { return fromId(36 + (3 - i)); }

        // To
        public void toId(int id) { to = id; run(); }
        public void to(int index) { toId(index); }
        public void toHotbar(@Range(from = 0, to = 8) int i) { toId(i); }
        public void toOffhand() { toId(OFFHAND); }
        public void toMain(@Range(from = 0, to = 26) int i) { toId(9 + i); }
        public void toArmor(int i) { toId(36 + (3 - i)); }

        // Slot
        public void slotId(int id) { from = to = id; run(); }
        public void slot(int index) { slotId(index); }
        public void slotHotbar(@Range(from = 0, to = 8) int i) { slotId(i); }
        public void slotOffhand() { slotId(OFFHAND); }
        public void slotMain(@Range(from = 0, to = 26) int i) { slotId(9 + i); }
        public void slotArmor(int i) { slotId(36 + (3 - i)); }

        private void run() {
            boolean hadEmptyCursor = mc.player.currentScreenHandler.getCursorStack().isEmpty();

            if (type == SlotActionType.SWAP && from != -1 && to != -1) {
                int offhandSlotId = getOffhandSlotId();
                int actualTo = (to == 45) ? offhandSlotId : to;

                boolean fromIsHotbar = from >= 0 && from <= 8;
                boolean fromIsOffhand = from == 45 || from == offhandSlotId;
                boolean toIsHotbar = actualTo >= 0 && actualTo <= 8;
                boolean toIsOffhand = actualTo == offhandSlotId;

                boolean fromIsQuick = fromIsHotbar || fromIsOffhand;
                boolean toIsQuick = toIsHotbar || toIsOffhand;

                if (fromIsQuick || toIsQuick) {
                    int swapData;
                    int clickSlot;

                    // ---- 特殊处理：from 在快捷栏，to 是副手 ----
                    if (toIsOffhand && fromIsHotbar) {
                        clickSlot = offhandSlotId;      // 点击副手槽位
                        swapData = from;                // 数据为快捷栏索引 (0~8)
                    } else if (toIsOffhand) {
                        clickSlot = from;
                        swapData = 40;
                    } else if (toIsHotbar) {
                        clickSlot = from;
                        swapData = actualTo;
                    } else if (fromIsOffhand) {
                        clickSlot = actualTo;
                        swapData = 40;
                    } else if (fromIsHotbar) {
                        clickSlot = actualTo;
                        swapData = from;
                    } else {
                        clickSlot = from;
                        swapData = 0;
                    }

                    mc.interactionManager.clickSlot(
                        mc.player.currentScreenHandler.syncId,
                        clickSlot,
                        swapData,
                        SlotActionType.SWAP,
                        mc.player
                    );

                    type = null;
                    two = false;
                    from = -1;
                    to = -1;
                    data = 0;
                    return;
                }

                // 情况2：双方都在普通背包槽（9~35）
                mc.interactionManager.clickSlot(
                    mc.player.currentScreenHandler.syncId,
                    from,
                    0,
                    SlotActionType.SWAP,
                    mc.player
                );
                mc.interactionManager.clickSlot(
                    mc.player.currentScreenHandler.syncId,
                    actualTo,
                    0,
                    SlotActionType.SWAP,
                    mc.player
                );

                type = null;
                two = false;
                from = -1;
                to = -1;
                data = 0;
                return;
            }

            // ---- 非 SWAP 操作 ----
            if (type == SlotActionType.PICKUP && two && from != -1 && to != -1) {
                click(from);
                click(to);
            } else if (type == SlotActionType.PICKUP && !two && from != -1) {
                click(from);
            } else if (type == SlotActionType.QUICK_MOVE && from != -1) {
                click(from);
            } else if (type == SlotActionType.THROW && from != -1) {
                click(from);
            } else if (type != null && from != -1 && to != -1) {
                click(from);
                if (two) click(to);
            }

            SlotActionType preType = type;
            boolean preTwo = two;
            int preFrom = from;
            int preTo = to;

            type = null;
            two = false;
            from = -1;
            to = -1;
            data = 0;

            if (!isRecursive && hadEmptyCursor && preType == SlotActionType.PICKUP && preTwo && (preFrom != -1 && preTo != -1) && !mc.player.currentScreenHandler.getCursorStack().isEmpty()) {
                isRecursive = true;
                InvUtils.click().slotId(preFrom);
                isRecursive = false;
            }
        }

        private void click(int id) {
            mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, id, data, type, mc.player);
        }
    }
}
