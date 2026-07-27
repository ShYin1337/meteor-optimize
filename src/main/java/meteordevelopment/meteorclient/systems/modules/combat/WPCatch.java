/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.Items;

import java.util.concurrent.TimeUnit;

public class WPCatch extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to original hotbar slot after using Wind Charge and Ender Pearl.")
        .defaultValue(true)
        .build()
    );

    private boolean hasExecuted = false;

    public WPCatch() {
        super(Categories.Combat, "WPCatch", "Quickly use Wind Charge then Ender Pearl with right-click.");
    }

    @Override
    public void onActivate() {
        hasExecuted = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.currentScreen != null || hasExecuted) return;

        hasExecuted = true;
        slotSwitch();

        // 执行完自动关闭
        this.toggle();
    }

    private void slotSwitch() {
        FindItemResult windCharge = InvUtils.findInHotbar(Items.WIND_CHARGE);
        FindItemResult pearl = InvUtils.findInHotbar(Items.ENDER_PEARL);

        if (!windCharge.found() || !pearl.found()) {
            // 如果缺少物品，直接关闭并返回
            this.toggle();
            return;
        }

        int startSlot = mc.player.getInventory().getSelectedSlot();

        new Thread(() -> {
            // 1. 切换到末影珍珠并右键
            mc.execute(() -> {
                mc.player.getInventory().setSelectedSlot(pearl.slot());
                Utils.rightClick();
            });
            Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);

            // 2. 切换到风弹并右键
            mc.execute(() -> {
                mc.player.getInventory().setSelectedSlot(windCharge.slot());
                Utils.rightClick();
            });
            Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);

            // 3. 根据 swapBack 设置决定是否返回原槽位
            mc.execute(() -> {
                if (swapBack.get()) {
                    mc.player.getInventory().setSelectedSlot(startSlot);
                }
            });
        }).start();
    }
}
