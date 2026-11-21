package meteordevelopment.meteorclient.systems.hud.elements;

import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import net.minecraft.text.PlainTextContent;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class StealthNotificationHud extends HudElement {
    public static final HudElementInfo<StealthNotificationHud> INFO = new HudElementInfo<>(
        Hud.GROUP,
        "stealth-notification",
        "Stealth Notifications",
        "Displays stealth mode toggle notifications.",
        StealthNotificationHud::create
    );

    private static StealthNotificationHud create() {
        return new StealthNotificationHud(INFO);
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<Double> duration = sgGeneral.add(new DoubleSetting.Builder()
        .name("duration")
        .description("How long to keep notifications visible (in seconds).")
        .defaultValue(3.0)
        .min(0.5)
        .sliderRange(0.5, 10.0)
        .build()
    );

    public final Setting<SettingColor> backgroundColor = sgGeneral.add(new ColorSetting.Builder()
        .name("background-color")
        .description("The background color of the notifications.")
        .defaultValue(new SettingColor(0, 0, 0, 150))
        .build()
    );

    public final Setting<SettingColor> textColor = sgGeneral.add(new ColorSetting.Builder()
        .name("text-color")
        .description("The fallback text color for parts without formatting.")
        .defaultValue(new SettingColor(255, 255, 255))
        .build()
    );

    private static class Notification {
        final Text text;
        final long startTime;
        final long expireTime;
        double renderY;

        Notification(Text text, long startTime, long expireTime, double initialY) {
            this.text = text;
            this.startTime = startTime;
            this.expireTime = expireTime;
            this.renderY = initialY;
        }
    }

    private final List<Notification> notifications = new CopyOnWriteArrayList<>();

    // ===== 持久 debug 文本（每个 key 占一行，永远显示在通知区下方） =====
    private static final Map<String, Text> debugTexts = new ConcurrentHashMap<>();

    /** 设置/更新某个 key 的持久 debug 行；传 null 等价于清除 */
    public static void setDebugText(String key, Text text) {
        if (text == null) debugTexts.remove(key);
        else debugTexts.put(key, text);
    }

    /** 清除某个 key 的持久 debug 行 */
    public static void clearDebugText(String key) {
        debugTexts.remove(key);
    }

    public StealthNotificationHud(HudElementInfo<StealthNotificationHud> info) {
        super(info);
    }

    public void addNotification(Text text) {
        long now = System.currentTimeMillis();
        long expireTime = now + (long) (duration.get() * 1000);
        double initialY = y - 25;
        notifications.addFirst(new Notification(text, now, expireTime, initialY));
    }

    public static void push(Text text) {
        Hud hud = Hud.get();
        if (hud == null) return;
        for (HudElement element : hud) {
            if (element instanceof StealthNotificationHud notif) {
                notif.addNotification(text);
            }
        }
    }

    @Override
    public void tick(HudRenderer renderer) {
        long now = System.currentTimeMillis();
        notifications.removeIf(n -> now >= n.expireTime);

        double textHeight = renderer.textHeight(true, 1.0);
        boolean hasDebug = !debugTexts.isEmpty();

        if (!notifications.isEmpty() || hasDebug) {
            double maxWidth = 0;
            for (Notification n : notifications) {
                maxWidth = Math.max(maxWidth, getTextWidth(renderer, n.text));
            }
            for (Text t : debugTexts.values()) {
                if (t == null) continue;
                maxWidth = Math.max(maxWidth, getTextWidth(renderer, t));
            }
            double totalHeight = (notifications.size() + debugTexts.size()) * (textHeight + 2);
            setSize(maxWidth + 8, totalHeight + 8);
        } else {
            // ★ 编辑器内占位尺寸，否则无法拖动
            if (isInEditor()) {
                setSize(120, textHeight + 8);
            } else {
                setSize(0, 0);
            }
        }
    }

    @Override
    public void render(HudRenderer renderer) {
        if (notifications.isEmpty() && debugTexts.isEmpty()) {
            // ★ 编辑器内占位框
            if (isInEditor()) {
                renderer.quad(x - 4, y - 4, getWidth(), getHeight(), new Color(0, 0, 0, 100));
                renderer.text("Stealth Notifications", x, y, Color.GRAY, true, 1.0);
            }
            return;
        }

        long now = System.currentTimeMillis();
        double textHeight = renderer.textHeight(true, 1.0);
        double targetY = y + 4;

        // ---- 1. 通知区（新消息在上，旧消息往下排，带入场/退场动画） ----
        for (Notification n : notifications) {
            long age = now - n.startTime;
            float inProgress = Math.min(1.0f, age / 300.0f);
            float easeIn = 1.0f - (float) Math.pow(1.0f - inProgress, 3);
            double offsetXIn = (1.0 - easeIn) * 40;

            long remaining = n.expireTime - now;
            float outProgress = Math.min(1.0f, remaining / 400.0f);
            double offsetXOut = (1.0f - outProgress) * 40;

            float alpha = Math.min(inProgress, outProgress);

            n.renderY += (targetY - n.renderY) * 0.25;

            if (alpha <= 0.01f) {
                targetY += textHeight + 2;
                continue;
            }

            double drawX = x + offsetXIn + offsetXOut;
            double drawY = n.renderY;

            double textWidth = getTextWidth(renderer, n.text);

            SettingColor bg = backgroundColor.get();
            Color bgColor = new Color(bg.r, bg.g, bg.b, (int) (bg.a * alpha));

            renderer.quad(drawX - 4, drawY - 4, textWidth + 8, textHeight + 8, bgColor);

            renderText(renderer, n.text, drawX, drawY, alpha, textColor.get(), null);

            targetY += textHeight + 2;
        }

        // ---- 2. debug 区（永远在通知区下方，不参与动画，每个 key 一行） ----
        SettingColor dbgBg = backgroundColor.get();
        for (Text debugText : debugTexts.values()) {
            if (debugText == null) {
                targetY += textHeight + 2;
                continue;
            }
            double debugWidth = getTextWidth(renderer, debugText);
            Color bgColor = new Color(dbgBg.r, dbgBg.g, dbgBg.b, dbgBg.a);
            renderer.quad(x - 4, targetY - 4, debugWidth + 8, textHeight + 8, bgColor);
            renderText(renderer, debugText, x, targetY, 1.0f, textColor.get(), null);
            targetY += textHeight + 2;
        }
    }

    // ================= 辅助方法：解析原版 Text 及 § 样式 =================

    private double getTextWidth(HudRenderer renderer, Text text) {
        double width = 0;
        String str = extractString(text);
        // 在计算宽度时，必须把 § 代码剔除，否则宽度会算多
        String cleanStr = str.replaceAll("§.", "");
        if (!cleanStr.isEmpty()) {
            width += renderer.textWidth(cleanStr, true, 1.0);
        }
        for (Text sibling : text.getSiblings()) {
            width += getTextWidth(renderer, sibling);
        }
        return width;
    }

    private double renderText(HudRenderer renderer, Text text, double x, double y, float alpha, SettingColor defaultColor, TextColor parentColor) {
        double currentX = x;

        String str = extractString(text);
        TextColor tc = text.getStyle().getColor();
        if (tc == null) tc = parentColor;

        if (!str.isEmpty()) {
            currentX = renderStringWithFormatting(renderer, str, currentX, y, alpha, defaultColor, tc);
        }

        for (Text sibling : text.getSiblings()) {
            currentX = renderText(renderer, sibling, currentX, y, alpha, defaultColor, tc);
        }
        return currentX;
    }

    private double renderStringWithFormatting(HudRenderer renderer, String text, double x, double y, float alpha, SettingColor defaultColor, TextColor styleColor) {
        double currentX = x;
        StringBuilder segment = new StringBuilder();

        // 初始颜色：优先使用 Style 自带的颜色，否则使用默认配置
        Color currentColor = (styleColor != null)
            ? new Color((styleColor.getRgb() >> 16) & 0xFF, (styleColor.getRgb() >> 8) & 0xFF, styleColor.getRgb() & 0xFF, (int) (255 * alpha))
            : new Color(defaultColor.r, defaultColor.g, defaultColor.b, (int) (defaultColor.a * alpha));

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                // 遇到颜色代码，先渲染之前的文本
                if (!segment.isEmpty()) {
                    currentX = renderer.text(segment.toString(), currentX, y, currentColor, true, 1.0);
                    segment.setLength(0);
                }
                char code = text.charAt(i + 1);
                Formatting fmt = Formatting.byCode(code);
                if (fmt != null) {
                    if (fmt.getColorValue() != null) {
                        // 是颜色代码（0-9, a-f），改变当前颜色
                        int rgb = fmt.getColorValue();
                        currentColor = new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, (int) (255 * alpha));
                    } else if (fmt == Formatting.RESET) {
                        // 遇到重置代码（r），恢复原样
                        currentColor = (styleColor != null)
                            ? new Color((styleColor.getRgb() >> 16) & 0xFF, (styleColor.getRgb() >> 8) & 0xFF, styleColor.getRgb() & 0xFF, (int) (255 * alpha))
                            : new Color(defaultColor.r, defaultColor.g, defaultColor.b, (int) (defaultColor.a * alpha));
                    }
                    // 粗体、斜体等代码跳过，因为 HUD 默认渲染器不支持
                }
                i++; // 跳过下一个字符
            } else {
                segment.append(c);
            }
        }
        // 渲染最后一段文本
        if (!segment.isEmpty()) {
            currentX = renderer.text(segment.toString(), currentX, y, currentColor, true, 1.0);
        }
        return currentX;
    }

    private static String extractString(Text text) {
        if (text.getContent() instanceof PlainTextContent plain) {
            return plain.string();
        }
        String full = text.getString();
        StringBuilder siblings = new StringBuilder();
        for (Text s : text.getSiblings()) {
            siblings.append(s.getString());
        }
        String sibStr = siblings.toString();
        if (!sibStr.isEmpty() && full.endsWith(sibStr)) {
            return full.substring(0, full.length() - sibStr.length());
        }
        return full;
    }
}
