/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

/**
 * 拟人化噪声：基于 tick age 的平滑值噪声，输出范围约 [-1, 1]。
 * 用于给转向速度叠加平滑抖动，与帧率无关（以 age 为自变量）。
 */
@SuppressWarnings("unused")
public final class AimNoise {
    private AimNoise() {}

    public static float sample(float x) {
        return valueNoise1D(x);
    }

    /** 便捷入口：以玩家 age 为基准（内部乘 0.1 缩放）。 */
    public static float forAge(int age) {
        return valueNoise1D(age * 0.1f);
    }

    private static float valueNoise1D(float x) {
        int xi = (int) Math.floor(x);
        float xf = x - xi;
        float u = xf * xf * (3f - 2f * xf);
        float a = hashToUnit(xi);
        float b = hashToUnit(xi + 1);
        return a + (b - a) * u;
    }

    private static float hashToUnit(int n) {
        int h = n * 374761393 + 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h = h ^ (h >>> 16);
        return (h & 0xFFFFFF) / (float) 0x7FFFFF - 1f;
    }
}
