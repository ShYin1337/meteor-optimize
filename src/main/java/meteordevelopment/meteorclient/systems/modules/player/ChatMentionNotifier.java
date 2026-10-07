/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.SoundEventSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.sound.SoundEvent;

public class ChatMentionNotifier extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgPrivateMessage = settings.createGroup("Private Message");

    // General

    private final Setting<Boolean> caseSensitive = sgGeneral.add(new BoolSetting.Builder()
        .name("case-sensitive")
        .description("Whether mention matching should be case-sensitive. When disabled, \"Steve\" will also match \"steve\".")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> nameLength = sgGeneral.add(new IntSetting.Builder()
        .name("name-length")
        .description("The number of leading characters of your username required to trigger a mention. For example, with a value of 3 and the username \"Steve\", any message containing \"Ste\" will trigger the notification.")
        .defaultValue(3)
        .min(1)
        .sliderRange(1, 16)
        .build()
    );

    private final Setting<Boolean> ignoreSelf = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-self")
        .description("Whether messages sent by yourself should be ignored to prevent self-triggering.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SoundEvent> mentionSound = sgGeneral.add(new SoundEventSetting.Builder()
        .name("mention-sound")
        .description("The sound played when your name is mentioned. Set to None to disable the notification.")
        .defaultValue(MeteorClient.SOUND_COD)
        .build()
    );

    private final Setting<Double> mentionVolume = sgGeneral.add(new DoubleSetting.Builder()
        .name("mention-volume")
        .description("The volume of the mention notification sound.")
        .defaultValue(1.0)
        .min(0.0)
        .sliderRange(0.0, 1.0)
        .build()
    );

    // Private Message

    private final Setting<Boolean> pmEnabled = sgGeneral.add(new BoolSetting.Builder()
        .name("pm-enabled")
        .description("Whether notifications for private messages should be enabled.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SoundEvent> pmSound = sgPrivateMessage.add(new SoundEventSetting.Builder()
        .name("pm-sound")
        .description("The sound played when a private message is received. Set to None to disable the notification.")
        .defaultValue(MeteorClient.SOUND_TOOLBOX)
        .build()
    );

    private final Setting<Double> pmVolume = sgPrivateMessage.add(new DoubleSetting.Builder()
        .name("pm-volume")
        .description("The volume of the private message notification sound.")
        .defaultValue(1.0)
        .min(0.0)
        .sliderRange(0.0, 1.0)
        .build()
    );

    public ChatMentionNotifier() {
        super(Categories.Player, "chat-mention-notifier", "Plays a notification sound when your username is mentioned in chat or when you receive a private message.");
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        if (mc.player == null) return;

        String raw = event.getMessage().getString();
        if (raw.isEmpty()) return;

        String selfName = mc.getSession().getUsername();
        if (selfName == null || selfName.isEmpty()) return;

        // 1) Private message check
        if (pmEnabled.get() && isPrivateMessage(raw)) {
            SoundEvent s = pmSound.get();
            if (s != null) MeteorClient.playSound(s, pmVolume.get().floatValue());
            return;
        }

        // 2) Ignore messages sent by the player
        if (ignoreSelf.get() && raw.startsWith("<" + selfName + ">")) return;

        // 3) Mention matching
        int length = Math.min(nameLength.get(), selfName.length());
        if (length <= 0) return;

        String prefix = selfName.substring(0, length);
        String haystack = caseSensitive.get() ? raw : raw.toLowerCase();
        String needle = caseSensitive.get() ? prefix : prefix.toLowerCase();

        if (haystack.contains(needle)) {
            SoundEvent s = mentionSound.get();
            if (s != null) MeteorClient.playSound(s, mentionVolume.get().floatValue());
        }
    }

    /**
     * Determines whether a chat message represents a private message.
     * Covers the common formats used by vanilla-like servers, including /msg, /w and /tell.
     */
    private boolean isPrivateMessage(String message) {
        String lower = message.toLowerCase();
        return lower.contains("whispers to you")
            || lower.contains("whisper to you")
            || lower.contains("tells you")
            || lower.contains("said to you")
            || lower.contains("-> you:")
            || lower.contains("-> me]")
            || lower.contains("-> me:")
            || lower.contains("msg ->");
    }
}
