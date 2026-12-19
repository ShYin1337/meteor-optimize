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
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.item.Items;

import java.util.concurrent.TimeUnit;

public class Cobweb extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to the original hotbar slot after placing.")
        .defaultValue(true)
        .build()
    );

    private boolean hasExecuted = false;

    public Cobweb() {
        super(Categories.Combat, "cobweb", "Quickly places a cobweb and ignores entity hitboxes while holding one.");
    }

    @Override
    public void onActivate() {
        hasExecuted = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.currentScreen != null || hasExecuted) return;

        FindItemResult cobweb = InvUtils.findInHotbar(Items.COBWEB);
        if (!cobweb.found()) {
            error("No cobweb in hotbar.");
            toggle();
            return;
        }

        int startSlot = mc.player.getInventory().getSelectedSlot();
        mc.player.getInventory().setSelectedSlot(cobweb.slot());
        mc.options.useKey.setPressed(true);

        hasExecuted = true;

        // 延迟释放 + 换回 + 关闭：放置期间模块保持激活，忽略实体碰撞箱才能生效
        new Thread(() -> {
            Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
            mc.execute(() -> {
                mc.options.useKey.setPressed(false);
                if (swapBack.get() && mc.player != null) {
                    mc.player.getInventory().setSelectedSlot(startSlot);
                }
                toggle();
            });
        }).start();
    }

    // NoMiningTrace 风格：开启且手持蜘蛛网时忽略指向实体的碰撞箱
    public boolean canWork(Entity entity) {
        if (!isActive()) return false;
        if (mc.player == null) return false;

        return mc.player.getMainHandStack().isOf(Items.COBWEB)
            || mc.player.getOffHandStack().isOf(Items.COBWEB);
    }
}
