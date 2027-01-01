/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;

import java.util.ArrayDeque;
import java.util.Deque;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 背包交换工具。
 * 反作弊 MultiActionsC（Grim）判定的是：收到 CLICK_WINDOW（ClickSlot）时，
 * 读取服务器端「上一次移动包」留下的 isSprinting / isSneaking / knownInput.moving()，
 * 任一为 true 就 flag。而客户端是 Pre 发 ClickSlot、tick 末尾发移动包，因此直接把
 * 输入抑制在本 tick 的移动包里没用——该移动包比 ClickSlot 晚到。
 * 解决办法（保持原版发包时序，宁可延迟 1 tick）：
 *  - Tick T（请求）：只清空按键（WASD + 跳跃 + 潜行 + 疾跑），不发 ClickSlot，
 *    让本 tick 末尾的移动包带上 input=false 先发给服务器；
 *  - Tick T+1（执行）：在 Pre 阶段发送 ClickSlot（原版时序），此时服务器已经
 *    处理过上一 tick 的 input=false 移动包。
 *  - 一次交换的多下 ClickSlot 仍在同一个 tick 内发完，不减少切换次数。
 */
public final class InvSwap {
    private static final int HOTBAR_START = 0;
    private static final int HOTBAR_END = 8;
    private static final int MAIN_START = 9;
    private static final int MAIN_END = 35;

    private static final int MAIN_SCREEN_SLOT_OFFSET = 9;

    // PlayerScreenHandler 中副手槽的 screen slot id。
    public static final int OFFHAND_SCREEN_SLOT = 45;

    // 快捷栏 -> 快捷栏时使用的中转背包槽：默认背包主栏第一个槽。
    private static final int DEFAULT_TEMP_MAIN_SCREEN_SLOT = MAIN_SCREEN_SLOT_OFFSET;

    // 待执行的交换（延迟到下一 tick 的 Pre 执行）。
    private static final Deque<PendingSwap> pending = new ArrayDeque<>();

    // 首批交换入队时的 mc.player.age，用于保证「延迟到下一 tick」。
    private static int enqueueAge = -1;

    // 剩余的移动输入抑制 tick 数（>0 表示仍处于抑制中）。
    private static int suppressTicksLeft = 0;

    private static boolean subscribed = false;

    private InvSwap() {}

    @PreInit
    public static void init() {
        ensureSubscribed();
    }

    private static void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        MeteorClient.EVENT_BUS.subscribe(InvSwap.class);
    }

    // ==================== 公开接口 ====================

    /**
     * 通用切换，使用 PlayerInventory 索引：
     * 0 ~ 8 快捷栏，9 ~ 35 背包主栏。
     */
    public static boolean swap(int fromInventoryIndex, int toInventoryIndex) {
        return swap(fromInventoryIndex, toInventoryIndex, null);
    }

    public static boolean swap(int fromInventoryIndex, int toInventoryIndex, Runnable onComplete) {
        if (isValidInventoryIndex(fromInventoryIndex) || isValidInventoryIndex(toInventoryIndex)) return false;
        if (fromInventoryIndex == toInventoryIndex) {
            runCallback(onComplete);
            return true;
        }

        return runLocked(() -> swapInventoryInternal(fromInventoryIndex, toInventoryIndex), onComplete);
    }

    public static boolean swapHotbar(int fromHotbar, int toHotbar) {
        return swapHotbar(fromHotbar, toHotbar, null);
    }

    public static boolean swapHotbar(int fromHotbar, int toHotbar, Runnable onComplete) {
        if (isValidHotbarIndex(fromHotbar) || isValidHotbarIndex(toHotbar)) return false;
        if (fromHotbar == toHotbar) {
            runCallback(onComplete);
            return true;
        }

        return runLocked(() -> swapHotbarInternal(fromHotbar, toHotbar), onComplete);
    }

    public static boolean swapMain(int fromMain, int toMain) {
        return swapMain(fromMain, toMain, null);
    }

    public static boolean swapMain(int fromMain, int toMain, Runnable onComplete) {
        if (isValidMainIndex(fromMain) || isValidMainIndex(toMain)) return false;
        if (fromMain == toMain) {
            runCallback(onComplete);
            return true;
        }

        return runLocked(() -> swapMainInternal(fromMain, toMain), onComplete);
    }

    public static boolean swapHotbarMain(int hotbar, int main) {
        return swapHotbarMain(hotbar, main, null);
    }

    public static boolean swapHotbarMain(int hotbar, int main, Runnable onComplete) {
        if (isValidHotbarIndex(hotbar) || isValidMainIndex(main)) return false;

        return runLocked(() -> swapHotbarMainInternal(hotbar, main), onComplete);
    }

    public static boolean swapMainHotbar(int main, int hotbar) {
        return swapHotbarMain(hotbar, main);
    }

    /**
     * 快捷栏 ↔ 副手，1 次 SWAP。
     */
    public static boolean swapHotbarOffhand(int hotbar) {
        return swapHotbarOffhand(hotbar, null);
    }

    public static boolean swapHotbarOffhand(int hotbar, Runnable onComplete) {
        if (isValidHotbarIndex(hotbar)) return false;

        return runLocked(() -> swapHotbarOffhandRaw(hotbar), onComplete);
    }

    /**
     * 背包主栏 ↔ 副手，3 次 SWAP（借用一个临时快捷栏）。
     */
    public static boolean swapMainOffhand(int main) {
        return swapMainOffhand(main, null);
    }

    public static boolean swapMainOffhand(int main, Runnable onComplete) {
        if (isValidMainIndex(main)) return false;

        return runLocked(() -> {
            int mainScreenSlot = MAIN_SCREEN_SLOT_OFFSET + main;
            int tempHotbar = getTempHotbarSlot();

            swapSlotWithHotbar(mainScreenSlot, tempHotbar);
            swapHotbarOffhandRaw(tempHotbar);
            swapSlotWithHotbar(mainScreenSlot, tempHotbar);
        }, onComplete);
    }

    // ==================== 内部切换实现 ====================

    private static void swapInventoryInternal(int fromInventoryIndex, int toInventoryIndex) {
        boolean fromHotbar = fromInventoryIndex <= HOTBAR_END;
        boolean toHotbar = toInventoryIndex <= HOTBAR_END;

        if (fromHotbar && toHotbar) {
            swapHotbarInternal(fromInventoryIndex, toInventoryIndex);
            return;
        }

        if (!fromHotbar && !toHotbar) {
            swapMainInternal(fromInventoryIndex - MAIN_START, toInventoryIndex - MAIN_START);
            return;
        }

        int hotbar = fromHotbar ? fromInventoryIndex : toInventoryIndex;
        int mainInventoryIndex = fromHotbar ? toInventoryIndex : fromInventoryIndex;
        swapHotbarMainInternal(hotbar, mainInventoryIndex - MAIN_START);
    }

    private static void swapHotbarInternal(int hotbarA, int hotbarB) {
        if (hotbarA == hotbarB) return;

        int tempMainScreenSlot = DEFAULT_TEMP_MAIN_SCREEN_SLOT;

        swapSlotWithHotbar(tempMainScreenSlot, hotbarA);
        swapSlotWithHotbar(tempMainScreenSlot, hotbarB);
        // 第三次不可省略：即使中转槽原本是空气，也要把目标槽物品换回源槽。
        swapSlotWithHotbar(tempMainScreenSlot, hotbarA);
    }

    private static void swapMainInternal(int mainA, int mainB) {
        if (mainA == mainB) return;

        int tempHotbar = getTempHotbarSlot();
        int mainAScreenSlot = MAIN_SCREEN_SLOT_OFFSET + mainA;
        int mainBScreenSlot = MAIN_SCREEN_SLOT_OFFSET + mainB;

        swapSlotWithHotbar(mainAScreenSlot, tempHotbar);
        swapSlotWithHotbar(mainBScreenSlot, tempHotbar);
        swapSlotWithHotbar(mainAScreenSlot, tempHotbar);
    }

    private static void swapHotbarMainInternal(int hotbar, int main) {
        int mainScreenSlot = MAIN_SCREEN_SLOT_OFFSET + main;
        swapSlotWithHotbar(mainScreenSlot, hotbar);
    }

    private static void swapSlotWithHotbar(int screenSlotId, int hotbarIndex) {
        if (mc.player == null || mc.interactionManager == null) return;
        mc.interactionManager.clickSlot(
            mc.player.currentScreenHandler.syncId,
            screenSlotId,
            hotbarIndex,
            SlotActionType.SWAP,
            mc.player
        );
    }

    private static void swapHotbarOffhandRaw(int hotbarIndex) {
        if (mc.player == null || mc.interactionManager == null) return;
        mc.interactionManager.clickSlot(
            mc.player.currentScreenHandler.syncId,
            OFFHAND_SCREEN_SLOT,
            hotbarIndex,
            SlotActionType.SWAP,
            mc.player
        );
    }

    private static int getTempHotbarSlot() {
        if (mc.player == null) return -1;
        int selected = mc.player.getInventory().getSelectedSlot();
        return selected == 0 ? 8 : 0;
    }

    // ==================== 延迟执行 + 输入抑制 ====================

    private static boolean runLocked(Runnable swapAction, Runnable onComplete) {
        if (mc.player == null) return false;
        if (!canOperate()) return false;

        if (pending.isEmpty()) enqueueAge = mc.player.age;
        pending.addLast(new PendingSwap(swapAction, onComplete));

        beginInputSuppress();
        return true;
    }

    private static void beginInputSuppress() {
        if (suppressTicksLeft <= 0) {
            InputUtils.lockInput();
        }
        suppressTicksLeft = 2;
        applySuppression();
    }

    private static void applySuppression() {
        if (mc.options != null) {
            for (KeyBinding key : getMovementKeys()) key.setPressed(false);
        }
        if (mc.player != null) mc.player.setSprinting(false);
    }

    /**
     * 在下一 tick 的 Pre 阶段执行交换（原版发包时序：Pre 发 ClickSlot）。
     * 入队发生在上一 tick，因此本 tick 之前已发出 input=false 的移动包。
     */
    @EventHandler
    private static void onTickPre(TickEvent.Pre event) {
        if (mc.player == null) {
            clearAll();
            return;
        }

        // 入队发生在上一 tick → 现在执行
        if (!pending.isEmpty() && mc.player.age > enqueueAge) {
            while (!pending.isEmpty()) {
                PendingSwap swap = pending.pollFirst();
                if (canOperate()) swap.action.run();
                if (swap.onComplete != null) swap.onComplete.run();
            }
        }

        // 抑制期间每个 tick 重施加（防止被其它模块恢复，并锁住输入让 MoveFix 让路）
        if (suppressTicksLeft > 0) {
            InputUtils.lockInput();
            applySuppression();
        }
    }

    @EventHandler
    private static void onTickPost(TickEvent.Post event) {
        if (suppressTicksLeft <= 0) return;

        suppressTicksLeft--;
        if (suppressTicksLeft > 0) return;

        // 恢复移动前，先发送 CloseHandledScreen，模拟原版关闭背包
        sendCloseScreen();

        // 恢复为当前真实物理按键状态（用户可能已松开/改按）
        if (mc.options != null) {
            for (KeyBinding key : getMovementKeys()) {
                key.setPressed(InputUtils.isPhysicallyPressed(key));
            }
        }

        InputUtils.unlockInput();
    }

    private static void sendCloseScreen() {
        if (mc.player == null) return;
        if (!canOperate()) return; // 有真实容器打开时不关
        if (mc.player.networkHandler == null) return;

        mc.player.networkHandler.sendPacket(new CloseHandledScreenC2SPacket(mc.player.currentScreenHandler.syncId));
    }

    private static void clearAll() {
        pending.clear();
        enqueueAge = -1;

        if (suppressTicksLeft > 0) {
            suppressTicksLeft = 0;
            if (mc.options != null) {
                for (KeyBinding key : getMovementKeys()) {
                    key.setPressed(InputUtils.isPhysicallyPressed(key));
                }
            }
            InputUtils.unlockInput();
        }
    }

    private static KeyBinding[] getMovementKeys() {
        if (mc.options == null) return new KeyBinding[0];
        return new KeyBinding[] {
            mc.options.forwardKey,
            mc.options.backKey,
            mc.options.leftKey,
            mc.options.rightKey,
            mc.options.jumpKey,
            mc.options.sneakKey,
            mc.options.sprintKey,
        };
    }

    private static void runCallback(Runnable callback) {
        if (callback != null) callback.run();
    }

    private static boolean canOperate() {
        if (mc.player == null || mc.interactionManager == null) return false;
        if (mc.player.currentScreenHandler == null) return false;
        return mc.player.currentScreenHandler == mc.player.playerScreenHandler;
    }

    // ==================== 槽位校验 ====================

    private static boolean isValidHotbarIndex(int index) {
        return index < HOTBAR_START || index > HOTBAR_END;
    }

    private static boolean isValidMainIndex(int index) {
        return index < 0 || index > 26;
    }

    private static boolean isValidInventoryIndex(int index) {
        return index < 0 || index > MAIN_END;
    }

    // ==================== 内部 ====================

    private static final class PendingSwap {
        final Runnable action;
        final Runnable onComplete;

        PendingSwap(Runnable action, Runnable onComplete) {
            this.action = action;
            this.onComplete = onComplete;
        }
    }
}
