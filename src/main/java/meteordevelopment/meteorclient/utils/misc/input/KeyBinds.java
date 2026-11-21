/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.misc.input;

import meteordevelopment.meteorclient.utils.misc.Keybind;
import org.lwjgl.glfw.GLFW;

public class KeyBinds {
    // ★ 保留变量名，但更换为 Meteor 的 Keybind 类型，防止其他文件大面积报错。
    // 实际上这些变量不再用于原版注册，仅作占位。
    public static final Keybind OPEN_GUI = Keybind.fromKey(GLFW.GLFW_KEY_H);
    public static final Keybind OPEN_COMMANDS = Keybind.fromKey(GLFW.GLFW_KEY_PERIOD);

    private KeyBinds() {
    }

    // ★ 原版注册方法彻底废弃
    public static void Register() {
        // 什么都不做，原版控制菜单绝对不会出现 Meteor
    }
}
