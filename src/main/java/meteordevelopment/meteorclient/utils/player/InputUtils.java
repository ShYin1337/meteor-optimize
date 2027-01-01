/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 输入工具：物理按键读取 + 输入锁 + 移动键抑制/恢复。
 *
 * 职责划分：
 *  - isPhysicallyPressed()：绕过 KeyBinding.setPressed() 污染，直接查 GLFW。
 *  - lockInput()/unlockInput()：通知 MoveFix 本 tick 跳过改写。
 *  - suppressMovement()/restoreMovement()：临时清空 WASD（可顺带停疾跑），
 *    内部自动调用 lockInput()/unlockInput()，保证与 MoveFix 协同。
 */
public final class InputUtils {
    // ==================== 输入锁 ====================
    private static boolean inputLocked = false;

    // ==================== 移动键抑制状态 ====================
    private static boolean suppressActive = false;
    private static final boolean[] savedMovementKeys = new boolean[4]; // W/A/S/D

    private InputUtils() {}

    // ==================== 物理按键 ====================
    /**
     * 读取键绑定的真实物理按键状态（GLFW 直接查询）。
     * 不受 KeyBinding.setPressed() 影响，适用于区分「玩家真实按住」与「代码模拟按下」。
     */
    public static boolean isPhysicallyPressed(KeyBinding keyBinding) {
        if (mc.getWindow() == null || keyBinding == null) return false;

        InputUtil.Key key = InputUtil.fromTranslationKey(keyBinding.getBoundKeyTranslationKey());
        if (key == InputUtil.UNKNOWN_KEY) return false;

        long handle = mc.getWindow().getHandle();
        int code = key.getCode();

        return switch (key.getCategory()) {
            case KEYSYM, SCANCODE -> GLFW.glfwGetKey(handle, code) == GLFW.GLFW_PRESS;
            case MOUSE -> GLFW.glfwGetMouseButton(handle, code) == GLFW.GLFW_PRESS;
        };
    }

    // ==================== 输入锁 ====================
    public static void lockInput() { inputLocked = true; }
    public static void unlockInput() { inputLocked = false; }
    public static boolean isInputLocked() { return inputLocked; }

    // ==================== 移动键抑制 ====================
    /** 是否处于移动键抑制状态（与 isInputLocked() 同步）。 */
    public static boolean isSuppressing() { return suppressActive; }

    /**
     * 抑制移动键一个 tick，并可选停止疾跑。
     * 会自动 lockInput()，通知 MoveFix 本 tick 跳过改写。
     */
    public static void suppressMovement(boolean stopSprint) {
        if (mc.options == null || mc.player == null) return;
        if (suppressActive) return;

        KeyBinding[] keys = getMovementKeys();
        if (keys.length != savedMovementKeys.length) return;

        for (int i = 0; i < keys.length; i++) {
            savedMovementKeys[i] = isPhysicallyPressed(keys[i]);
            keys[i].setPressed(false);
        }
        if (stopSprint) mc.player.setSprinting(false);
        suppressActive = true;
        lockInput();
    }

    /** 恢复被抑制的移动键，并解锁输入。 */
    public static void restoreMovement() {
        if (!suppressActive) return;

        if (mc.options != null) {
            KeyBinding[] keys = getMovementKeys();
            if (keys.length == savedMovementKeys.length) {
                for (int i = 0; i < keys.length; i++) {
                    keys[i].setPressed(savedMovementKeys[i]);
                    savedMovementKeys[i] = false;
                }
            }
        }
        suppressActive = false;
        unlockInput();
    }

    private static KeyBinding[] getMovementKeys() {
        if (mc.options == null) return new KeyBinding[0];
        return new KeyBinding[] {
            mc.options.forwardKey,
            mc.options.backKey,
            mc.options.leftKey,
            mc.options.rightKey,
        };
    }
}
