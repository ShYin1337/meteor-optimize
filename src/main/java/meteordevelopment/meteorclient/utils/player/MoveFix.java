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
 * ★ 真实输入 + 输入锁：
 *   - origW/A/S/D 用 InputUtils.isPhysicallyPressed() 读 GLFW 物理按键，
 *     避免被其他模块（如 KillAura 的 setPressed(false)）污染。
 *   - KillAura 抑制输入期间（InputUtils.isInputLocked()）跳过改写，避免覆盖
 *     KillAura 的抑制状态。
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

        // ★ KillAura 正在抑制输入（空中疾跑攻击的两阶段流程）→ 让 KillAura 接管按键
        //   否则 MoveFix 的改写会覆盖 KillAura 的 setPressed(false)，导致抑制失效/卡键
        if (InputUtils.isInputLocked()) return;

        // ★ 读真实物理按键（GLFW 直接查询），不受 setPressed 影响
        origW = InputUtils.isPhysicallyPressed(mc.options.forwardKey);
        origA = InputUtils.isPhysicallyPressed(mc.options.leftKey);
        origS = InputUtils.isPhysicallyPressed(mc.options.backKey);
        origD = InputUtils.isPhysicallyPressed(mc.options.rightKey);

        if (!Aim.isSilentActive()) return;

        float delta = MathHelper.wrapDegrees(Aim.getCameraYaw() - mc.player.getYaw());
        if (Math.abs(delta) < MIN_DELTA_DEG) return;

        active = true;

        // 屏蔽所有原版按键
        mc.options.forwardKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.rightKey.setPressed(false);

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

        switch (quantized) {
            case 0 -> mc.options.forwardKey.setPressed(true);
            case 1 -> { mc.options.forwardKey.setPressed(true); mc.options.rightKey.setPressed(true); }
            case 2 -> mc.options.rightKey.setPressed(true);
            case 3 -> { mc.options.backKey.setPressed(true); mc.options.rightKey.setPressed(true); }
            case 4 -> mc.options.backKey.setPressed(true);
            case 5 -> { mc.options.backKey.setPressed(true); mc.options.leftKey.setPressed(true); }
            case 6 -> mc.options.leftKey.setPressed(true);
            case 7 -> { mc.options.forwardKey.setPressed(true); mc.options.leftKey.setPressed(true); }
        }
    }

    @EventHandler
    private static void onTickPost(TickEvent.Post event) {
        if (!active || mc.options == null) return;

        // ★ KillAura 在本 tick 中途接管了（锁定了）→ 不要恢复按键，避免覆盖抑制
        if (InputUtils.isInputLocked()) {
            active = false;
            return;
        }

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
