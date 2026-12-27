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
 * 真实输入 / 输入锁工具。
 *
 * 背景：
 *   KeyBinding.isPressed() 返回内部 pressed 字段，会被其他模块的 setPressed() 改写。
 *   MoveFix 和 KillAura 都修改 W/A/S/D 的 pressed → 互相污染。
 *   本工具直接用 GLFW 查询物理键盘状态，拿到不受污染的"真实输入"。
 *
 * 输入锁：
 *   KillAura 空中疾跑攻击的"抑制输入"两阶段流程中会 lockInput()，
 *   MoveFix 检测到锁定后跳过本 tick 改写，避免覆盖 KillAura 的 setPressed(false)。
 */
public final class InputUtils {
    private static boolean inputLocked = false;

    private InputUtils() {}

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

    public static void lockInput() { inputLocked = true; }
    public static void unlockInput() { inputLocked = false; }
    public static boolean isInputLocked() { return inputLocked; }
}
