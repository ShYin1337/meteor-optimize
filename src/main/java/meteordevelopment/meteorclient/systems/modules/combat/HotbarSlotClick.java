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

        performArmorSwitch();
        hasExecuted = true;

        // Disable module after executing
        this.toggle();
    }

    private void performArmorSwitch() {

        if (mc.player == null) return;

        int startSlot = mc.player.getInventory().getSelectedSlot();
        int targetSlot = armorSlot.get() - 1; // Convert to 0-based index

        // Switch to target slot
        mc.player.getInventory().setSelectedSlot(targetSlot);

        // Right click to equip/use item
        mc.options.useKey.setPressed(true);

        // Schedule returning to original slot and releasing key after a short delay
        new Thread(() -> {
            Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
            mc.execute(() -> {
                mc.options.useKey.setPressed(false);
                // If swapBack is enabled, return to original slot
                if (swapBack.get()) {
                    mc.player.getInventory().setSelectedSlot(startSlot);
                }
            });
        }).start();
    }
}
