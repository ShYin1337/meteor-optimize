/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.hud.elements;

import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.PacketRateTracker;

public class PacketRateHud extends HudElement {
    public static final HudElementInfo<PacketRateHud> INFO = new HudElementInfo<>(
        Hud.GROUP,
        "packet-rate",
        "Shows packet rates as a floating bar with a history graph.",
        PacketRateHud::new
    );

    // ==================== Settings ====================

    private final SettingGroup sgGeneral    = settings.getDefaultGroup();
    private final SettingGroup sgStyle      = settings.createGroup("Style");
    private final SettingGroup sgScale      = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    // In
    private final Setting<String> inLabel = sgGeneral.add(new StringSetting.Builder()
        .name("in-label").defaultValue("In").build());

    private final Setting<SettingColor> inColor = sgGeneral.add(new ColorSetting.Builder()
        .name("in-color")
        .defaultValue(new SettingColor(80, 200, 120))
        .build());

    private final Setting<Integer> inMax = sgGeneral.add(new IntSetting.Builder()
        .name("in-max")
        .description("Incoming packet count that fills the bar completely.")
        .defaultValue(100).min(1).sliderRange(10, 1000)
        .build());

    // Out
    private final Setting<String> outLabel = sgGeneral.add(new StringSetting.Builder()
        .name("out-label").defaultValue("Out").build());

    private final Setting<SettingColor> outColor = sgGeneral.add(new ColorSetting.Builder()
        .name("out-color")
        .defaultValue(new SettingColor(220, 130, 60))
        .build());

    private final Setting<Integer> outMax = sgGeneral.add(new IntSetting.Builder()
        .name("out-max")
        .description("Outgoing packet count that fills the bar completely.")
        .defaultValue(50).min(1).sliderRange(10, 1000)
        .build());

    // Style
    private final Setting<Integer> historySize = sgStyle.add(new IntSetting.Builder()
        .name("history-size")
        .description("Number of ticks of history to keep.")
        .defaultValue(60).min(10).sliderRange(10, 600)
        .build());

    private final Setting<Integer> graphWidth = sgStyle.add(new IntSetting.Builder()
        .name("graph-width")
        .description("Width of the bar/graph in pixels.")
        .defaultValue(128).min(16).sliderRange(16, 512)
        .build());

    private final Setting<Integer> barHeight = sgStyle.add(new IntSetting.Builder()
        .name("bar-height")
        .description("Height of the progress bar in pixels.")
        .defaultValue(3).min(1).sliderRange(1, 20)
        .build());

    private final Setting<Integer> graphHeight = sgStyle.add(new IntSetting.Builder()
        .name("graph-height")
        .description("Height of the history graph in pixels.")
        .defaultValue(64).min(8).sliderRange(8  , 256)
        .build());

    private final Setting<Boolean> showValues = sgStyle.add(new BoolSetting.Builder()
        .name("show-values")
        .description("Show numeric values next to labels.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> shadow = sgStyle.add(new BoolSetting.Builder()
        .name("shadow").defaultValue(true).build());

    // Scale
    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
        .name("custom-scale").defaultValue(false).build());

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
        .name("scale")
        .visible(customScale::get)
        .defaultValue(1).min(0.5).sliderRange(0.5, 3).build());

    // Background
    private final Setting<Boolean> background = sgBackground.add(new BoolSetting.Builder()
        .name("background").defaultValue(false).build());

    private final Setting<SettingColor> backgroundColor = sgBackground.add(new ColorSetting.Builder()
        .name("background-color")
        .visible(background::get)
        .defaultValue(new SettingColor(25, 25, 25, 50)).build());

    // ==================== Runtime ====================

    private static final double ROW_GAP = 4.0;
    private static final double LABEL_GAP = 4.0;

    private int[] inHistory;
    private int[] outHistory;
    private int historyIndex = 0;
    private int historyCount = 0;

    private int currentIn  = 0;
    private int currentOut = 0;

    public PacketRateHud() {
        super(INFO);
        allocateHistory();
    }

    private void allocateHistory() {
        int size = Math.max(10, historySize.get());
        inHistory = new int[size];
        outHistory = new int[size];
        historyIndex = 0;
        historyCount = 0;
    }

    // ==================== Per-tick data ====================

    @Override
    public void tick(HudRenderer renderer) {
        if (inHistory.length != Math.max(10, historySize.get())) {
            allocateHistory();
        }

        int in, out;
        if (isInEditor()) {
            // 编辑器预览：时间驱动的正弦波，In/Out 相位错开
            double phase = (System.currentTimeMillis() % 100000L) / 1000.0 * 2.0;
            in  = (int) ((Math.sin(phase) * 0.5 + 0.5) * inMax.get()  * 0.85);
            out = (int) ((Math.sin(phase + 1.3) * 0.5 + 0.5) * outMax.get() * 0.65);
        } else {
            in  = PacketRateTracker.INSTANCE.getReceivedThisTick();
            out = PacketRateTracker.INSTANCE.getSentThisTick();
        }

        inHistory[historyIndex] = in;
        outHistory[historyIndex] = out;
        currentIn  = in;
        currentOut = out;

        historyIndex = (historyIndex + 1) % inHistory.length;
        if (historyCount < inHistory.length) historyCount++;
    }

    // ==================== Render ====================

    @Override
    public void render(HudRenderer renderer) {
        double s = getScale();
        boolean sh = shadow.get();
        double textH = renderer.textHeight(sh, s);

        // ★ 固定标签区宽度：用 inMax / outMax 对应的最大数字宽度
        String inMaxText  = inLabel.get()  + " " + inMax.get();
        String outMaxText = outLabel.get() + " " + outMax.get();
        double labelW = Math.max(
            renderer.textWidth(inMaxText,  sh, s),
            renderer.textWidth(outMaxText, sh, s)
        );

        double gw = graphWidth.get();
        double totalW = labelW + LABEL_GAP + gw;
        double rowH = textH + 1 + barHeight.get() + graphHeight.get() + ROW_GAP;
        double totalH = rowH * 2 - ROW_GAP;

        setSize(totalW, totalH);

        if (background.get()) {
            renderer.quad(x, y, totalW, totalH, backgroundColor.get());
        }

        // ★ 传入固定 labelW，两行标签区严格对齐
        renderRow(renderer, x, y, s, sh, textH, labelW, LABEL_GAP,
            inLabel.get(), currentIn, inMax.get(),
            inHistory, inColor.get(), gw);

        renderRow(renderer, x, y + rowH, s, sh, textH, labelW, LABEL_GAP,
            outLabel.get(), currentOut, outMax.get(),
            outHistory, outColor.get(), gw);
    }

    /**
     * 单行渲染：
     *   [固定宽度的标签区]  [gap]  [进度条+折线图]
     *
     * 标签区内：标签靠左、数值靠右，保证数字变化时整行结构不动。
     */
    private void renderRow(HudRenderer renderer, double rowX, double rowY,
                           double s, boolean sh, double textH,
                           double labelW, double labelGap,
                           String label, int current, int max,
                           int[] history, Color color,
                           double gw) {
        // 1) 标签靠左
        renderer.text(label, rowX, rowY, color, sh, s);

        // 2) 数值靠右，右对齐到 labelW 结尾（这样 5 / 42 / 100 末端都对齐）
        if (showValues.get()) {
            String numStr = String.valueOf(current);
            double numW = renderer.textWidth(numStr, sh, s);
            renderer.text(numStr, rowX + labelW - numW, rowY, color, sh, s);
        }

        // 3) 内容区（进度条 + 折线图）起始位置固定
        double contentX = rowX + labelW + labelGap;
        double barY = rowY + textH + 1;
        double bh = barHeight.get();
        double graphY = barY + bh;
        double gh = graphHeight.get();

        // 4) 进度条背景
        Color barBg = new Color(color.r / 5, color.g / 5, color.b / 5, 160);
        renderer.quad(contentX, barY, gw, bh, barBg);

        // 5) 进度条填充
        double ratio = Math.min(1.0, (double) current / Math.max(1, max));
        double fillW = gw * ratio;
        if (fillW > 0.5) {
            renderer.quad(contentX, barY, fillW, bh, color);
        }

        // 6) 折线图
        if (historyCount < 2 || gh < 1) return;

        Color graphBg = new Color(color.r / 6, color.g / 6, color.b / 6, 100);
        renderer.quad(contentX, graphY, gw, gh, graphBg);

        int n = historyCount;
        int len = history.length;
        int start = (historyIndex - n + len) % len;
        double stepX = gw / Math.max(1, n - 1);
        Color lineColor = new Color(color.r, color.g, color.b, 255);

        double prevX = -1, prevY = -1;
        for (int i = 0; i < n; i++) {
            int idx = (start + i) % len;
            int val = history[idx];

            double px = contentX + i * stepX;
            double py = graphY + gh - (Math.min(val, max) / (double) max) * gh;

            if (prevX >= 0) {
                renderer.line(prevX, prevY, px, py, lineColor);
            }
            prevX = px;
            prevY = py;
        }
    }

    private double getScale() {
        return customScale.get() ? scale.get() : Hud.get().getTextScale();
    }
}
