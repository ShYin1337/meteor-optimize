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
import net.minecraft.item.Items;

import java.util.concurrent.TimeUnit;

public class RocketsLauncher extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to original hotbar slot after using the rocket.")
        .defaultValue(true)
        .build()
    );

    private boolean hasExecuted = false;

    public RocketsLauncher() {
        super(Categories.Combat, "Rockets-Launcher", "Quickly use fireworks while gliding.");
    }

    @Override
    public void onActivate() {
        hasExecuted = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.currentScreen != null || hasExecuted) return;
        if (!mc.player.isGliding()) {
            // If not gliding, disable immediately
            this.toggle();
            return;
        }

        slotSwitch();
        hasExecuted = true;
        this.toggle();
    }

    private void slotSwitch() {

        if (mc.player ==null) return;

        FindItemResult rockets = InvUtils.findInHotbar(Items.FIREWORK_ROCKET);
        if (!rockets.found()) {
            // No rockets found, disable
            this.toggle();
            return;
        }

        int startSlot = mc.player.getInventory().getSelectedSlot();
        int targetSlot = rockets.slot();

        // Switch to the rocket slot
        mc.player.getInventory().setSelectedSlot(targetSlot);

        // Right click to launch
        mc.options.useKey.setPressed(true);

        // Schedule returning to original slot and releasing key
        new Thread(() -> {
            Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
            mc.execute(() -> {
                mc.options.useKey.setPressed(false);
                if (swapBack.get()) {
                    mc.player.getInventory().setSelectedSlot(startSlot);
                }
            });
        }).start();
    }
}
