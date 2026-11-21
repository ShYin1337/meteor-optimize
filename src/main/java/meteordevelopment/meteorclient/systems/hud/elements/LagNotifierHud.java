/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.hud.elements;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class LagNotifierHud extends HudElement {
    public static final HudElementInfo<LagNotifierHud> INFO = new HudElementInfo<>(
        Hud.GROUP,
        "lag-notifier",
        "Displays server lag by monitoring inbound network activity.",
        LagNotifierHud::new
    );

    private static final long HIDE_DELAY_MS = 500L; // 恢复后延迟 0.5 秒隐藏

    // 静态变量，保证全局记录最后收到包的时间
    private static long lastPacketTime = 0;

    private final SettingGroup sgGeneral    = settings.getDefaultGroup();
    private final SettingGroup sgScale      = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    // ==================== General ====================

    private final Setting<Integer> minTicks = sgGeneral.add(new IntSetting.Builder()
        .name("min-ticks")
        .description("Minimum ticks (50ms per tick) without packets to trigger the lag warning.")
        .defaultValue(10) // 20 ticks = 1000ms
        .min(1)
        .sliderRange(1, 100)
        .build()
    );

    private final Setting<Boolean> shadow = sgGeneral.add(new BoolSetting.Builder()
        .name("shadow")
        .description("Text shadow.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> textColor = sgGeneral.add(new ColorSetting.Builder()
        .name("text-color")
        .description("Color of the label text.")
        .defaultValue(new SettingColor(180, 80, 230, 130)) // 亮紫色，半透明 (Alpha = 150)
        .build()
    );

    private final Setting<SettingColor> numberColor = sgGeneral.add(new ColorSetting.Builder()
        .name("number-color")
        .description("Color of the lag time number.")
        .defaultValue(new SettingColor(230, 0, 0)) // 红色
        .build()
    );

    // ==================== Scale & Background ====================

    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
        .name("custom-scale")
        .description("Applies a custom scale to this hud element.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
        .name("scale")
        .description("Custom scale.")
        .visible(customScale::get)
        .defaultValue(1)
        .min(0.5)
        .sliderRange(0.5, 3)
        .build()
    );

    private final Setting<Boolean> background = sgBackground.add(new BoolSetting.Builder()
        .name("background")
        .description("Displays background.")
        .defaultValue(false)
        .build()
    );

    private final Setting<SettingColor> backgroundColor = sgBackground.add(new ColorSetting.Builder()
        .name("background-color")
        .description("Color used for the background.")
        .visible(background::get)
        .defaultValue(new SettingColor(25, 25, 25, 50))
        .build()
    );

    // ==================== Runtime state ====================

    private boolean isLagging = false;
    private float lagSeconds = 0;
    private long endTimeMillis = 0; // 记录结束时间，用于延迟消失

    public LagNotifierHud() {
        super(INFO);
        MeteorClient.EVENT_BUS.subscribe(this);
    }

    // 监听所有收到的 S2C 包
    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        // 只要收到包，立刻刷新最后一次通信时间
        lastPacketTime = System.currentTimeMillis();
    }

    @Override
    public void tick(HudRenderer renderer) {
        if (mc.world == null || mc.player == null) {
            lastPacketTime = 0;
            isLagging = false;
            return;
        }

        long now = System.currentTimeMillis();

        // 初始化
        if (lastPacketTime == 0) {
            lastPacketTime = now;
            return;
        }

        long idleMillis = now - lastPacketTime;

        // 将 Tick 数转换为毫秒 (1 tick = 50ms)
        long thresholdMs = minTicks.get() * 50L;

        // 判定逻辑
        if (idleMillis >= thresholdMs) {
            // 超过设定的阈值没收到包，判定为卡顿
            if (!isLagging) {
                isLagging = true;
            }
            lagSeconds = idleMillis / 1000.0F;
        } else {
            // 服务器恢复发包
            if (isLagging) {
                isLagging = false;
                // 恢复后延迟 500ms 再隐藏，防止闪烁
                endTimeMillis = now + HIDE_DELAY_MS;
            }
        }
    }

    @Override
    public void render(HudRenderer renderer) {
        long now = System.currentTimeMillis();

        // 如果当前不卡顿，且已超过延迟隐藏时间（或不在编辑器），则隐藏
        if (!isInEditor() && !isLagging && now >= endTimeMillis) {
            setSize(0, 0);
            return;
        }

        String textPart = "The server is not responding for ";
        String numberPart = String.format("%.1fs", isInEditor() ? 3.0f : lagSeconds);

        render(renderer, textPart, numberPart);

        if (background.get()) {
            renderer.quad(this.x, this.y, getWidth(), getHeight(), backgroundColor.get());
        }
    }

    private void render(HudRenderer renderer, String text, String number) {
        // 绘制半透明亮紫色文字
        double x2 = renderer.text(text, x, y, textColor.get(), shadow.get(), getScale());

        // 绘制红色数字
        x2 = renderer.text(number, x2, y, numberColor.get(), shadow.get(), getScale());

        setSize(x2 - x, renderer.textHeight(shadow.get(), getScale()));
    }

    private double getScale() {
        double s = customScale.get() ? scale.get() : Hud.get().getTextScale();
        return s <= 0 ? 1.0 : s;
    }
}
