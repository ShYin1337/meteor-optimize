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
import meteordevelopment.meteorclient.utils.network.PacketUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.Packet;

import java.util.*;

public class PacketRateHud extends HudElement {
    public static final HudElementInfo<PacketRateHud> INFO = new HudElementInfo<>(
        Hud.GROUP,
        "packet-rate",
        "Shows per-type packet counts ranked over a rolling window, split by direction (S2C / C2S).",
        PacketRateHud::new
    );

    // ==================== Settings ====================

    private final SettingGroup sgGeneral    = settings.getDefaultGroup();
    private final SettingGroup sgStyle      = settings.createGroup("Style");
    private final SettingGroup sgScale      = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    private final Setting<Integer> windowSize = sgGeneral.add(new IntSetting.Builder()
        .name("window-size")
        .description("Rolling window size in ticks.")
        .defaultValue(60).min(1).sliderRange(20, 400)
        .build());

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
        .name("max-rows")
        .description("Max packet types shown per direction (0 = unlimited, show all).")
        .defaultValue(0).min(0).sliderRange(0, 50)
        .build());

    private final Setting<Boolean> showIncoming = sgGeneral.add(new BoolSetting.Builder()
        .name("show-incoming")
        .description("Show S2C (received) packet section.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> showOutgoing = sgGeneral.add(new BoolSetting.Builder()
        .name("show-outgoing")
        .description("Show C2S (sent) packet section.")
        .defaultValue(true)
        .build());

    // Style
    private final Setting<Boolean> showBars = sgStyle.add(new BoolSetting.Builder()
        .name("show-bars")
        .description("Draw a proportional bar behind each row.")
        .defaultValue(true).build());

    private final Setting<SettingColor> inColor = sgStyle.add(new ColorSetting.Builder()
        .name("in-color")
        .defaultValue(new SettingColor(80, 200, 120)).build());

    private final Setting<SettingColor> outColor = sgStyle.add(new ColorSetting.Builder()
        .name("out-color")
        .defaultValue(new SettingColor(220, 130, 60)).build());

    private final Setting<SettingColor> inBarColor = sgStyle.add(new ColorSetting.Builder()
        .name("in-bar-color")
        .description("Color for incoming packet bars.")
        .defaultValue(new SettingColor(80, 200, 120, 55))
        .build());

    private final Setting<SettingColor> outBarColor = sgStyle.add(new ColorSetting.Builder()
        .name("out-bar-color")
        .description("Color for outgoing packet bars.")
        .defaultValue(new SettingColor(220, 130, 60, 55))
        .build());

    private final Setting<Boolean> shadow = sgStyle.add(new BoolSetting.Builder()
        .name("shadow").defaultValue(true).build());

    // Scale
    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
        .name("custom-scale").defaultValue(false).build());

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
        .name("scale").visible(customScale::get)
        .defaultValue(1).min(0.5).sliderRange(0.5, 3).build());

    // Background
    private final Setting<Boolean> background = sgBackground.add(new BoolSetting.Builder()
        .name("background").defaultValue(false).build());

    private final Setting<SettingColor> backgroundColor = sgBackground.add(new ColorSetting.Builder()
        .name("background-color")
        .visible(background::get)
        .defaultValue(new SettingColor(25, 25, 25, 100)).build());

    // ==================== Runtime ====================

    private static final double PAD_X       = 2.0;
    private static final double COL_GAP     = 8.0;
    private static final double SECTION_GAP = 4.0;
    private static final double ROW_PAD_Y   = 1.0;

    private final Deque<Map<String, Integer>> receiveBuckets = new ArrayDeque<>();
    private final Deque<Map<String, Integer>> sendBuckets    = new ArrayDeque<>();
    private final Map<String, Integer> curReceive = new HashMap<>();
    private final Map<String, Integer> curSend    = new HashMap<>();

    /** 当前窗口聚合结果，已按数量降序排序 */
    private final List<Entry> sorted = new ArrayList<>();

    private record Entry(String name, int count, boolean incoming) {}

    public PacketRateHud() {
        super(INFO);
        // 构造时订阅事件，常驻监听；处理器内部用 isActive() 过滤
        MeteorClient.EVENT_BUS.subscribe(this);
    }

    private void clearState() {
        receiveBuckets.clear();
        sendBuckets.clear();
        curReceive.clear();
        curSend.clear();
        sorted.clear();
    }

    // ==================== Packet Tracking ====================

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (!isActive() || !showIncoming.get() || event.packet == null) return;
        String name = packetName(event.packet);
        synchronized (curReceive) {
            curReceive.merge(name, 1, Integer::sum);
        }
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!isActive() || !showOutgoing.get() || event.packet == null) return;
        String name = packetName(event.packet);
        synchronized (curSend) {
            curSend.merge(name, 1, Integer::sum);
        }
    }


    /**
     * 归一化包名：内部类（如 PlayerMoveC2SPacket.Full / PlayerMoveC2SPacket.PositionAndOnGround）
     * 折叠到外层类（PlayerMoveC2SPacket），避免同一逻辑包被拆成多条。
     */
    private static String packetName(Packet<?> packet) {
        return PacketUtils.getName(asPacketClass(packet.getClass()));
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Packet<?>> asPacketClass(Class<?> clazz) {
        return (Class<? extends Packet<?>>) clazz;
    }

    // ==================== Tick ====================

    @Override
    public void tick(HudRenderer renderer) {
        // 未激活时清空状态，不统计
        if (!isActive()) {
            clearState(); //[span_0](start_span)[span_0](end_span)
            return;
        }

        // 编辑器预览不统计真实数据
        if (isInEditor()) return; //[span_1](start_span)[span_1](end_span)

        int ws = Math.max(1, windowSize.get()); //[span_2](start_span)[span_2](end_span)

        // 原子交换当前 tick 累积 Map，避免与网络线程并发读写冲突
        Map<String, Integer> snapIn;
        Map<String, Integer> snapOut;
        synchronized (curReceive) { //[span_3](start_span)[span_3](end_span)
            snapIn = new HashMap<>(curReceive); //[span_4](start_span)[span_4](end_span)
            curReceive.clear(); //[span_5](start_span)[span_5](end_span)
        }
        synchronized (curSend) { //[span_6](start_span)[span_6](end_span)
            snapOut = new HashMap<>(curSend); //[span_7](start_span)[span_7](end_span)
            curSend.clear(); //[span_8](start_span)[span_8](end_span)
        }

        // 推入当前 tick 桶
        receiveBuckets.addLast(snapIn); //[span_9](start_span)[span_9](end_span)
        sendBuckets.addLast(snapOut); //[span_10](start_span)[span_10](end_span)

        // 过期旧桶
        while (receiveBuckets.size() > ws) receiveBuckets.pollFirst(); //[span_11](start_span)[span_11](end_span)
        while (sendBuckets.size() > ws) sendBuckets.pollFirst(); //[span_12](start_span)[span_12](end_span)

        // 聚合整个窗口
        Map<String, Integer> totalIn  = new HashMap<>(); //[span_13](start_span)[span_13](end_span)
        Map<String, Integer> totalOut = new HashMap<>(); //[span_14](start_span)[span_14](end_span)
        aggregate(receiveBuckets, totalIn); //[span_15](start_span)[span_15](end_span)
        aggregate(sendBuckets, totalOut); //[span_16](start_span)[span_16](end_span)

        // 合并 + 全局按数量降序（render 时再按方向分区）
        sorted.clear(); //[span_17](start_span)[span_17](end_span)
        for (var e : totalIn.entrySet()) { //[span_18](start_span)[span_18](end_span)
            if (e.getValue() > 0) sorted.add(new Entry(e.getKey(), e.getValue(), true)); //[span_19](start_span)[span_19](end_span)
        }
        for (var e : totalOut.entrySet()) { //[span_20](start_span)[span_20](end_span)
            if (e.getValue() > 0) sorted.add(new Entry(e.getKey(), e.getValue(), false)); //[span_21](start_span)[span_21](end_span)
        }
        sorted.sort((a, b) -> Integer.compare(b.count(), a.count())); //[span_22](start_span)[span_22](end_span)
    }

    private static void aggregate(Deque<Map<String, Integer>> buckets, Map<String, Integer> out) {
        for (Map<String, Integer> b : buckets) {
            for (var e : b.entrySet()) {
                out.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
    }



    // ==================== Render ====================

    @Override
    public void render(HudRenderer renderer) {
        List<Entry> list = isInEditor() ? buildPreview() : sorted;

        // 分区（保持各自顺序：已经按数量降序）
        List<Entry> incoming = new ArrayList<>();
        List<Entry> outgoing = new ArrayList<>();
        for (Entry e : list) {
            if (e.incoming()) incoming.add(e);
            else outgoing.add(e);
        }
        incoming.sort((a, b) -> Integer.compare(b.count(), a.count()));
        outgoing.sort((a, b) -> Integer.compare(b.count(), a.count()));

        int limit = maxRows.get();
        if (limit <= 0) limit = Integer.MAX_VALUE;
        int inRows  = showIncoming.get() ? Math.min(limit, incoming.size()) : 0;
        int outRows = showOutgoing.get() ? Math.min(limit, outgoing.size()) : 0;

        boolean showIn  = inRows  > 0;
        boolean showOut = outRows > 0;

        double s     = getScale();
        boolean sh   = shadow.get();
        double textH = renderer.textHeight(sh, s);
        double rowH  = textH + ROW_PAD_Y * 2;

        // 分别计算两列的宽度和高度
        double inColW = 0, outColW = 0;
        double inColH = 0, outColH = 0;

        if (showIn) {
            double nameW = 0, countW = 0;
            for (int i = 0; i < inRows; i++) {
                Entry e = incoming.get(i);
                nameW  = Math.max(nameW,  renderer.textWidth(e.name(), sh, s));
                countW = Math.max(countW, renderer.textWidth(String.valueOf(e.count()), sh, s));
            }
            inColW = PAD_X * 2 + nameW + COL_GAP + countW;
            inColH = rowH + inRows * rowH; // 包含标题
        }

        if (showOut) {
            double nameW = 0, countW = 0;
            for (int i = 0; i < outRows; i++) {
                Entry e = outgoing.get(i);
                nameW  = Math.max(nameW,  renderer.textWidth(e.name(), sh, s));
                countW = Math.max(countW, renderer.textWidth(String.valueOf(e.count()), sh, s));
            }
            outColW = PAD_X * 2 + nameW + COL_GAP + countW;
            outColH = rowH + outRows * rowH; // 包含标题
        }

        // 计算总宽度和高度（并排）
        double totalW;
        if (showIn && showOut) {
            totalW = inColW + SECTION_GAP + outColW;
        } else if (showIn) {
            totalW = inColW;
        } else if (showOut) {
            totalW = outColW;
        } else {
            totalW = renderer.textWidth("(no packets)", sh, s) + PAD_X * 2;
        }
        if (totalW < 120) totalW = 120;

        double totalH = Math.max(inColH, outColH);
        if (totalH == 0) totalH = rowH;

        setSize(totalW, totalH);
        if (background.get()) renderer.quad(x, y, totalW, totalH, backgroundColor.get());

        double curY = y;

        // 渲染 In 列
        if (showIn) {
            Color c = inColor.get();
            renderer.text("In (S2C)", x + PAD_X, curY + ROW_PAD_Y, c, sh, s);
            double contentY = curY + rowH;
            int maxCount = incoming.getFirst().count();
            for (int i = 0; i < inRows; i++) {
                renderEntryRow(renderer, incoming.get(i), x, contentY, inColW, rowH, s, sh, c, maxCount);
                contentY += rowH;
            }
        }

        // 渲染 Out 列（偏移 In 列宽度和间距）
        if (showOut) {
            double outX = x + (showIn ? (inColW + SECTION_GAP) : 0);
            Color c = outColor.get();
            renderer.text("Out (C2S)", outX + PAD_X, curY + ROW_PAD_Y, c, sh, s);
            double contentY = curY + rowH;
            int maxCount = outgoing.getFirst().count();
            for (int i = 0; i < outRows; i++) {
                renderEntryRow(renderer, outgoing.get(i), outX, contentY, outColW, rowH, s, sh, c, maxCount);
                contentY += rowH;
            }
        }

        if (!showIn && !showOut) {
            renderer.text("(no packets)", x + PAD_X, y + ROW_PAD_Y,
                new Color(180, 180, 180), sh, s);
        }
    }


    private void renderEntryRow(HudRenderer renderer, Entry e,
                                double x, double rowY, double totalW, double rowH,
                                double s, boolean sh, Color c, int maxCount) {
        // 比例条（整行背景）
        if (showBars.get() && maxCount > 0) {
            double frac = e.count() / (double) maxCount;
            double barW = Math.max(1, totalW * frac);
            // 使用独立设置的颜色
            SettingColor barColor = e.incoming() ? inBarColor.get() : outBarColor.get();
            renderer.quad(x, rowY, barW, rowH, barColor);
        }

        // 名称（左对齐）
        renderer.text(e.name(), x + PAD_X, rowY + ROW_PAD_Y, c, sh, s);

        // 计数（右对齐）
        String cnt = String.valueOf(e.count());
        double cntW = renderer.textWidth(cnt, sh, s);
        renderer.text(cnt, x + totalW - PAD_X - cntW, rowY + ROW_PAD_Y, c, sh, s);
    }


    private List<Entry> buildPreview() {
        List<Entry> list = new ArrayList<>();
        // S2C 示例
        list.add(new Entry("PlayerMoveS2CPacket", 88, true));
        list.add(new Entry("KeepAliveS2CPacket", 20, true));
        list.add(new Entry("EntityVelocityUpdateS2CPacket", 12, true));
        list.add(new Entry("ChunkDataS2CPacket", 3, true));
        // C2S 示例
        list.add(new Entry("PlayerMoveC2SPacket", 96, false));
        list.add(new Entry("KeepAliveC2SPacket", 24, false));
        list.add(new Entry("PlayerActionC2SPacket", 6, false));
        return list;
    }

    private double getScale() {
        return customScale.get() ? scale.get() : Hud.get().getTextScale();
    }
}
