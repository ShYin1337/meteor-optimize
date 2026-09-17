/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.orbit.EventHandler;

import java.util.concurrent.TimeUnit;

public class HotbarSlotClick extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> armorSlot = sgGeneral.add(new IntSetting.Builder()
        .name("item-slot")
        .description("Hotbar slot (1-9).")
        .defaultValue(8)
        .min(1)
        .sliderMax(9)
        .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to original slot after use.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> swapBackDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-back-delay")
        .description("Delay (ms) before swapping back.")
        .defaultValue(50)
        .min(0)
        .sliderMax(500)
        .visible(swapBack::get)
        .build()
    );

    private boolean hasExecuted = false;

    public HotbarSlotClick() {
        super(Categories.Combat, "Hotbar-Slot-Click", "Quick hotbar switching with right-click.");
    }

    @Override
    public void onActivate() {
        hasExecuted = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.currentScreen != null || hasExecuted) return;

        performSwitch();
        hasExecuted = true;

        // Disable module after executing
        this.toggle();
    }

    private void performSwitch() {
        int startSlot = mc.player.getInventory().getSelectedSlot();
        int targetSlot = armorSlot.get() - 1; // Convert to 0-based index

        // Switch to target slot
        mc.player.getInventory().setSelectedSlot(targetSlot);

        // Right click using Utils
        Utils.rightClick();

        // If swapBack is enabled, return to original slot after a short delay
        if (swapBack.get()) {
            new Thread(() -> {
                Uninterruptibles.sleepUninterruptibly(swapBackDelay.get(), TimeUnit.MILLISECONDS);
                mc.execute(() -> mc.player.getInventory().setSelectedSlot(startSlot));
            }).start();
        }
    }
}
