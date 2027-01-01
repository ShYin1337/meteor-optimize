/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.player;

import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.ItemTags;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 长矛相关检测与常量。供战斗模块共享。
 */
@SuppressWarnings("unused")
public final class SpearUtils {
    private SpearUtils() {}

    public static final double RANGE_BONUS = 1.5;
    public static final double HITBOX_EXPANSION = 0.125;

    public static boolean isHoldingSpear() {
        if (mc.player == null) return false;
        return mc.player.getMainHandStack().isIn(ItemTags.SPEARS);
    }

    public static int findSpearInHotbar() {
        if (mc.player == null) return -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isIn(ItemTags.SPEARS)) return i;
        }
        return -1;
    }
}
