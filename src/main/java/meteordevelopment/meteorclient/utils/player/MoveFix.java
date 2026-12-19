/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.util.math.MathHelper;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 移动方向修正（MoveFix）
 *
 * 静默转头期间，视觉相机方向（cameraYaw）与实体朝向（mc.player.yaw）不一致。
 * 原版按键（W/A/S/D）会被服务器按实体朝向解释，导致玩家按 W 时实际走向
 * 实体前方，而非视觉前方。
 *
 * 坐标约定（关键）：
 *   - Minecraft 中 yaw 增大 = 顺时针（俯视图）
 *   - yaw +0°   → 相对当前朝向的"正前"（W）
 *   - yaw +90°  → "正右"（D）
 *   - yaw -90°  → "正左"（A）
 *   - yaw 180°  → "正后"（S）
 *
 * 因此：
 *   - side 定义必须为 D - A（右正左负），与 yaw 增大方向一致
 *   - 量化映射角度 α 对应：
 *       0° → W, +45° → WD, +90° → D, +135° → DS,
 *       180° → S, -135° → AS, -90° → A, -45° → WA
 */
public class MoveFix {
    private static boolean subscribed = false;

    private static boolean active = false;

    private static boolean origW, origA, origS, origD;

    private static final float MIN_DELTA_DEG = 1f;

    @PreInit
    public static void init() {
        ensureSubscribed();
    }

    public static void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        MeteorClient.EVENT_BUS.subscribe(MoveFix.class);
    }

    @EventHandler
    private static void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.options == null) return;

        // 防御：上一次 Pre 未恢复时先恢复
        if (active) {
            restoreOriginal();
            active = false;
        }

        // 保存原始按键状态
        origW = mc.options.forwardKey.isPressed();
        origA = mc.options.leftKey.isPressed();
        origS = mc.options.backKey.isPressed();
        origD = mc.options.rightKey.isPressed();

        if (!Aim.isSilentActive()) return;

        float delta = MathHelper.wrapDegrees(Aim.getCameraYaw() - mc.player.getYaw());
        if (Math.abs(delta) < MIN_DELTA_DEG) return;

        active = true;

        // 屏蔽所有原版按键
        mc.options.forwardKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.rightKey.setPressed(false);

        // ★ 修正点 1：side 符号 —— 右为正，与 yaw 增大方向一致
        float fwd  = (origW ? 1 : 0) - (origS ? 1 : 0);
        float side = (origD ? 1 : 0) - (origA ? 1 : 0);

        if (fwd == 0 && side == 0) return;

        // visualAngle：相对 cameraYaw 的 yaw 偏移（+90° = 右，-90° = 左）
        float visualAngle = (float) Math.toDegrees(Math.atan2(side, fwd));

        // 换算成相对实体 yaw 的偏移
        float fixAngle = visualAngle + delta;

        // 量化到 8 个方向之一
        int quantized = Math.round(fixAngle / 45f);
        quantized = ((quantized % 8) + 8) % 8;

        // ★ 修正点 2：量化映射表 —— 奇数项左右颠倒过来
        switch (quantized) {
            case 0 -> mc.options.forwardKey.setPressed(true);                                              // W
            case 1 -> { mc.options.forwardKey.setPressed(true); mc.options.rightKey.setPressed(true); }    // WD
            case 2 -> mc.options.rightKey.setPressed(true);                                                // D
            case 3 -> { mc.options.backKey.setPressed(true); mc.options.rightKey.setPressed(true); }       // DS
            case 4 -> mc.options.backKey.setPressed(true);                                                 // S
            case 5 -> { mc.options.backKey.setPressed(true); mc.options.leftKey.setPressed(true); }        // AS
            case 6 -> mc.options.leftKey.setPressed(true);                                                 // A
            case 7 -> { mc.options.forwardKey.setPressed(true); mc.options.leftKey.setPressed(true); }     // WA
        }
    }

    @EventHandler
    private static void onTickPost(TickEvent.Post event) {
        if (!active || mc.options == null) return;

        restoreOriginal();
        active = false;
    }

    private static void restoreOriginal() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(origW);
        mc.options.leftKey.setPressed(origA);
        mc.options.backKey.setPressed(origS);
        mc.options.rightKey.setPressed(origD);
    }
}
