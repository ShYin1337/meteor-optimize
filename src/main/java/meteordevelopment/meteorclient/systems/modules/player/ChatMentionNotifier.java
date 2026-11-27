package meteordevelopment.meteorclient.systems.modules.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.*;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ChatMentionNotifier extends Module {

    private final SettingGroup sgMention = settings.getDefaultGroup();
    private final SettingGroup sgWhisper = settings.createGroup("Whisper Detection");
    private final SettingGroup sgFilter  = settings.createGroup("System Message Filter");

    /** %player% 展开为：3-16 位字母数字下划线 */
    private static final String PLAYER_REGEX = "[A-Za-z0-9_]{3,16}";
    private static final String PLAYER_TOKEN = "%player%";

    /** 提取发送者时用的名字正则：支持英文 + 中文 */
    private static final String TEXT_NAME = "[A-Za-z0-9_\\p{IsHan}]{1,16}";

    // ==================== Mention ====================

    private final Setting<Boolean> mentionEnabled = sgMention.add(new BoolSetting.Builder()
        .name("mention-enabled")
        .description("Play a sound when your username appears in chat.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> nameLength = sgMention.add(new IntSetting.Builder()
        .name("name-length")
        .description("Leading characters of your username required to trigger a mention.")
        .defaultValue(3).min(1).sliderRange(1, 16)
        .visible(mentionEnabled::get)
        .build()
    );

    private final Setting<Boolean> caseSensitive = sgMention.add(new BoolSetting.Builder()
        .name("case-sensitive")
        .description("Whether mention matching should be case-sensitive.")
        .defaultValue(false)
        .visible(mentionEnabled::get)
        .build()
    );

    private final Setting<Boolean> ignoreSelf = sgMention.add(new BoolSetting.Builder()
        .name("ignore-self")
        .description("Ignore messages sent by yourself when checking for mentions.")
        .defaultValue(true)
        .visible(mentionEnabled::get)
        .build()
    );

    private final Setting<SoundEvent> mentionSound = sgMention.add(new SoundEventSetting.Builder()
        .name("mention-sound")
        .description("Sound played when your name is mentioned.")
        .defaultValue(MeteorClient.SOUND_COD)
        .visible(mentionEnabled::get)
        .build()
    );

    private final Setting<Double> mentionVolume = sgMention.add(new DoubleSetting.Builder()
        .name("mention-volume")
        .description("Volume of the mention sound.")
        .defaultValue(1.0).min(0.0).sliderRange(0.0, 1.0)
        .visible(mentionEnabled::get)
        .build()
    );

    // ==================== Whisper Detection ====================

    private final Setting<Boolean> pmEnabled = sgWhisper.add(new BoolSetting.Builder()
        .name("pm-enabled")
        .description("Play a sound on incoming private messages.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SoundEvent> pmSound = sgWhisper.add(new SoundEventSetting.Builder()
        .name("pm-sound")
        .description("Sound played on incoming private messages.")
        .defaultValue(MeteorClient.SOUND_TOOLBOX)
        .visible(pmEnabled::get)
        .build()
    );

    private final Setting<Double> pmVolume = sgWhisper.add(new DoubleSetting.Builder()
        .name("pm-volume")
        .description("Volume of the private message sound.")
        .defaultValue(1.0).min(0.0).sliderRange(0.0, 1.0)
        .visible(pmEnabled::get)
        .build()
    );

    private final Setting<Boolean> useTranslationKey = sgWhisper.add(new BoolSetting.Builder()
        .name("detect-translation-key")
        .description("Detect vanilla translated private messages.")
        .defaultValue(true)
        .visible(pmEnabled::get)
        .build()
    );

    private final Setting<Boolean> useClickEvent = sgWhisper.add(new BoolSetting.Builder()
        .name("detect-click-event")
        .description("Detect click-to-reply events.")
        .defaultValue(false)
        .visible(pmEnabled::get)
        .build()
    );

    private final Setting<Boolean> useTextMatching = sgWhisper.add(new BoolSetting.Builder()
        .name("detect-text-matching")
        .description("Detect private messages using the entry list below.")
        .defaultValue(true)
        .visible(pmEnabled::get)
        .build()
    );

    private final Setting<List<String>> whisperEntries = sgWhisper.add(new StringListSetting.Builder()
        .name("whisper-entries")
        .description("""
            Any message containing one of these entries is treated as a private message.
            Only %player% is special; every other character is matched literally.
            Example:  %player% -> %player%
            """.trim())
        .defaultValue(List.of(
            "%player% -> %player%",
            "%player% whispers to you:",
            "%player% whispers:",
            "From %player%:",
            "%player% -> me",
            "%player% -> 我",
            "悄悄地对你说",
            "悄悄的对你说",
            "悄悄对你说",
            "私聊了你"
        ))
        .visible(() -> pmEnabled.get() && useTextMatching.get())
        .build()
    );

    private final Setting<Boolean> whisperCaseInsensitive = sgWhisper.add(new BoolSetting.Builder()
        .name("whisper-case-insensitive")
        .description("Match whisper entries case-insensitively (applies to %player% too).")
        .defaultValue(true)
        .visible(() -> pmEnabled.get() && useTextMatching.get())
        .build()
    );

    // ==================== Filter ====================

    private final Setting<Boolean> filterEnabled = sgFilter.add(new BoolSetting.Builder()
        .name("filter-enabled")
        .description("Skip messages matching any entry below (no PM or mention sound).")
        .defaultValue(true)
        .build()
    );

    private final Setting<List<String>> filterEntries = sgFilter.add(new StringListSetting.Builder()
        .name("filter-entries")
        .description("""
            Messages containing any of these entries are ignored.
            Same format as whisper-entries: only %player% is special.
            """.trim())
        .defaultValue(List.of(
            "joined the game",
            "left the game",
            "has joined the server",
            "has left the server",
            "was slain by",
            "was shot by",
            "was blown up by",
            "died",
            "has made the advancement",
            "has reached the goal",
            "has completed the challenge",
            "加入了游戏",
            "离开了游戏",
            "杀死了",
            "达成进度",
            "获得了成就"
        ))
        .visible(filterEnabled::get)
        .build()
    );

    // ==================== Debug ====================

    private final Setting<Boolean> debug = sgFilter.add(new BoolSetting.Builder()
        .name("debug")
        .description("Print detection result to chat.")
        .defaultValue(false)
        .build()
    );

    // ==================== Cache ====================

    private List<String>        cachedWhisperSource;
    private boolean             cachedWhisperCI;
    private List<CompiledEntry> cachedWhisperCache;

    private List<String>        cachedFilterSource;
    private List<CompiledEntry> cachedFilterCache;

    public ChatMentionNotifier() {
        super(Categories.Player, "chat-mention-notifier",
            "Plays a notification when mentioned or PM'd.");
    }

    // ==================== Event ====================

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        if (mc.player == null) return;

        Text msg = event.getMessage();
        String raw = msg.getString();
        if (raw.isEmpty()) return;

        // 移除这里的全局过滤代码
        // if (filterEnabled.get() && matchesAny(raw, compiledFilter())) {
        //     if (debug.get()) ChatUtils.info("[DBG] filtered: " + raw);
        //     return;
        // }

        String selfName = mc.getSession().getUsername();
        if (selfName == null || selfName.isEmpty()) return;

        // 1) Private message
        if (pmEnabled.get() && isPrivateMessage(msg, raw)) {
            // 在这里添加私信过滤
            if (filterEnabled.get() && matchesAny(raw, compiledFilter())) {
                if (debug.get()) ChatUtils.info("[DBG] pm filtered: " + raw);
                return;
            }

            SoundEvent s = pmSound.get();
            if (s != null) MeteorClient.playSound(s, pmVolume.get().floatValue());

            String sender = extractSender(msg, raw);
            ChatUtils.sendNotification(Text.literal("[!] PM from ").formatted(Formatting.GRAY)
                .append(Text.literal(sender).formatted(Formatting.YELLOW)));
            return;
        }

        // 2) Mention
        if (!mentionEnabled.get()) return;

        if (ignoreSelf.get() && raw.startsWith("<" + selfName + ">")) return;

        int length = Math.min(nameLength.get(), selfName.length());
        if (length <= 0) return;

        String prefix = selfName.substring(0, length);
        String haystack = caseSensitive.get() ? raw : raw.toLowerCase(Locale.ROOT);
        String needle   = caseSensitive.get() ? prefix : prefix.toLowerCase(Locale.ROOT);

        if (haystack.contains(needle)) {
            SoundEvent s = mentionSound.get();
            if (s != null) MeteorClient.playSound(s, mentionVolume.get().floatValue());

            String sender = extractMentionSender(msg, raw);
            ChatUtils.sendNotification(Text.literal("[!] Mentioned by ").formatted(Formatting.GRAY)
                .append(Text.literal(sender).formatted(Formatting.YELLOW)));
        }
    }


    // ==================== Detection ====================

    private boolean isPrivateMessage(Text msg, String raw) {
        if (useTranslationKey.get()
            && containsTranslationKey(msg, "commands.message.display.incoming")) {
            if (debug.get()) ChatUtils.info("[DBG] pm/translation-key: " + raw);
            return true;
        }
        if (useClickEvent.get() && extractFromClickEvent(msg) != null) {
            if (debug.get()) ChatUtils.info("[DBG] pm/click-event: " + raw);
            return true;
        }
        if (useTextMatching.get() && matchesAny(raw, compiledWhisper())) {
            if (debug.get()) ChatUtils.info("[DBG] pm/text-matching: " + raw);
            return true;
        }
        return false;
    }

    // ==================== Compilation ====================

    private List<CompiledEntry> compiledWhisper() {
        List<String> entries = whisperEntries.get();
        boolean ci = whisperCaseInsensitive.get();
        if (cachedWhisperSource != null
            && cachedWhisperSource.equals(entries)
            && cachedWhisperCI == ci) {
            return cachedWhisperCache;
        }
        cachedWhisperSource = new ArrayList<>(entries);
        cachedWhisperCI = ci;
        cachedWhisperCache = compile(entries, ci);
        return cachedWhisperCache;
    }

    private List<CompiledEntry> compiledFilter() {
        List<String> entries = filterEntries.get();
        if (cachedFilterSource != null && cachedFilterSource.equals(entries)) {
            return cachedFilterCache;
        }
        cachedFilterSource = new ArrayList<>(entries);
        cachedFilterCache = compile(entries, true);
        return cachedFilterCache;
    }

    private List<CompiledEntry> compile(List<String> entries, boolean caseInsensitive) {
        List<CompiledEntry> out = new ArrayList<>(entries.size());
        int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;

        for (String entry : entries) {
            if (entry == null || entry.isEmpty()) continue;

            String regex = buildRegex(entry);
            try {
                out.add(new CompiledEntry(entry, Pattern.compile(regex, flags)));
            } catch (RuntimeException ex) {
                warning("Invalid entry skipped: " + entry);
            }
        }
        return out;
    }

    private static String buildRegex(String template) {
        StringBuilder sb = new StringBuilder(template.length() + 32);
        int idx = 0;
        while (true) {
            int hit = template.indexOf(PLAYER_TOKEN, idx);
            if (hit < 0) {
                sb.append(Pattern.quote(template.substring(idx)));
                break;
            }
            if (hit > idx) {
                sb.append(Pattern.quote(template.substring(idx, hit)));
            }
            sb.append(PLAYER_REGEX);
            idx = hit + PLAYER_TOKEN.length();
        }
        return sb.toString();
    }

    private boolean matchesAny(String message, List<CompiledEntry> entries) {
        for (CompiledEntry e : entries) {
            if (e.pattern.matcher(message).find()) return true;
        }
        return false;
    }

    // ==================== Sender extraction ====================

    /** 自己发出的回显：me -> xxx / 我 -> xxx */
    private static final Pattern SELF_ARROW =
        Pattern.compile("(?:^|[\\s\\[({])(me|我)\\s*->");

    /** 箭头前第一个名字（英文/中文均可） */
    private static final Pattern FIRST_ARROW_SENDER =
        Pattern.compile("(" + TEXT_NAME + ")\\s*->");

    /** 其他格式兜底 */
    private static final Pattern[] SENDER_PATTERNS = {
        // Steve whispers to you / whispers
        Pattern.compile("(" + TEXT_NAME + ")\\s+whispers"),
        // From Steve:
        Pattern.compile("[Ff]rom\\s+(" + TEXT_NAME + "):"),
        // Steve пишет:
        Pattern.compile("(" + TEXT_NAME + ")\\s+пишет:"),
        // Steve 悄悄地对你说 / 悄悄对你说 / 悄悄的对你说
        Pattern.compile("(" + TEXT_NAME + ")\\s*悄悄[的地]*对你说"),
        // Steve 私聊了你
        Pattern.compile("(" + TEXT_NAME + ")\\s*私聊了你"),
        // Steve 私聊:（通用兜底）
        Pattern.compile("(" + TEXT_NAME + ")\\s*私聊"),
    };

    private String extractSender(Text msg, String raw) {
        // 1) 从消息原文提取（覆盖 %player% -> %player% 等所有文本匹配格式）
        String fromText = extractSenderFromText(raw);
        if (fromText != null) return fromText;

        // 2) 原版翻译键
        String transName = extractFromTranslation(msg, "commands.message.display.incoming");
        if (transName != null) return transName;

        // 3) 点击事件
        String clickName = extractFromClickEvent(msg);
        if (clickName != null) return clickName;

        return "Unknown";
    }

    private String extractSenderFromText(String raw) {
        // 自己发出的回显：me -> xxx / 我 -> xxx
        if (SELF_ARROW.matcher(raw).find()) {
            String self = mc.getSession().getUsername();
            if (self != null && !self.isEmpty()) return self;
        }

        // 箭头前第一个名字
        Matcher m = FIRST_ARROW_SENDER.matcher(raw);
        if (m.find()) return m.group(1);

        // 其他格式兜底
        for (Pattern p : SENDER_PATTERNS) {
            m = p.matcher(raw);
            if (m.find()) return m.group(1);
        }

        return null;
    }

    private String extractMentionSender(Text msg, String raw) {
        String clickName = extractFromClickEvent(msg);
        if (clickName != null) return clickName;

        int start = raw.indexOf('<');
        int end = raw.indexOf('>', start);
        if (start != -1 && end != -1 && end > start) {
            return raw.substring(start + 1, end);
        }

        // 公屏提及兜底：从文本提取
        String fromText = extractSenderFromText(raw);
        if (fromText != null) return fromText;

        return "Unknown";
    }

    // ==================== Low-level parsing ====================

    private boolean containsTranslationKey(Text text, String key) {
        if (text.getContent() instanceof TranslatableTextContent trans) {
            if (trans.getKey().equals(key)) return true;
        }
        for (Text sibling : text.getSiblings()) {
            if (containsTranslationKey(sibling, key)) return true;
        }
        return false;
    }

    private String extractFromTranslation(Text text, String key) {
        if (text.getContent() instanceof TranslatableTextContent trans) {
            if (trans.getKey().equals(key) && trans.getArgs().length > 0) {
                Object arg = trans.getArgs()[0];
                if (arg instanceof Text t) return t.getString();
                return arg.toString();
            }
        }
        for (Text sibling : text.getSiblings()) {
            String res = extractFromTranslation(sibling, key);
            if (res != null) return res;
        }
        return null;
    }

    private String extractFromClickEvent(Text text) {
        ClickEvent click = text.getStyle().getClickEvent();
        if (click != null) {
            String val = null;
            if (click instanceof ClickEvent.RunCommand(String command)) val = command;
            else if (click instanceof ClickEvent.SuggestCommand(String command)) val = command;

            if (val != null) {
                if (val.startsWith("/msg ") || val.startsWith("/tell ") || val.startsWith("/w ")) {
                    String[] parts = val.split(" ");
                    if (parts.length >= 2) return parts[1];
                }
            }
        }
        for (Text sibling : text.getSiblings()) {
            String res = extractFromClickEvent(sibling);
            if (res != null) return res;
        }
        return null;
    }

    // ==================== Record ====================

    private record CompiledEntry(String source, Pattern pattern) {}
}
