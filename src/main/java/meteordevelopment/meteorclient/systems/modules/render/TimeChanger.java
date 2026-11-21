/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.s2c.play.WorldTimeUpdateS2CPacket;

import java.time.LocalTime;

public class TimeChanger extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ---- 新增：与现实时间同步 ----
    private final Setting<Boolean> sync = sgGeneral.add(new BoolSetting.Builder()
        .name("sync")
        .description("Sync the in-game time with the real-world time.")
        .defaultValue(false)
        .build()
    );
    // -----------------------------

    private final Setting<Double> time = sgGeneral.add(new DoubleSetting.Builder()
        .name("time")
        .description("The specified time to be set.")
        .defaultValue(0)
        .sliderRange(-20000, 20000)
        .visible(() -> !sync.get())   // 开启 sync 时隐藏自定义时间
        .build()
    );

    long oldTime;

    public TimeChanger() {
        super(Categories.Render, "time-changer", "Makes you able to set a custom time.");
    }

    @Override
    public void onActivate() {
        // ---- 修复：mc.world 可能为 null ----
        if (mc.world == null) return;
        // ------------------------------------
        oldTime = mc.world.getTime();
    }

    @Override
    public void onDeactivate() {
        // ---- 修复：mc.world 可能为 null ----
        if (mc.world == null) return;
        // ------------------------------------
        mc.world.getLevelProperties().setTimeOfDay(oldTime);
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (event.packet instanceof WorldTimeUpdateS2CPacket) {
            oldTime = ((WorldTimeUpdateS2CPacket) event.packet).timeOfDay();
            event.cancel();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null) return;

        long timeOfDay;
        if (sync.get()) {
            // 现实时间同步：将 00:00~24:00 映射到 MC 0~24000 ticks
            // MC 0 tick 对应 6:00 AM（日出），故偏移 +18000
            LocalTime now = LocalTime.now();
            double dayProgress = now.toSecondOfDay() / 86400.0;          // 0.0 ~ 1.0
            timeOfDay = ((long) (dayProgress * 24000) + 18000) % 24000;
        } else {
            timeOfDay = time.get().longValue();
        }

        mc.world.getLevelProperties().setTimeOfDay(timeOfDay);
    }
}
