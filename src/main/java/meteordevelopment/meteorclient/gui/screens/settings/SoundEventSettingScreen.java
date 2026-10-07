/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.gui.screens.settings;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WindowScreen;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.settings.Setting;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class SoundEventSettingScreen extends WindowScreen {
    private final Setting<SoundEvent> setting;

    private WTable table;
    private WTextBox filter;
    private String filterText = "";

    public SoundEventSettingScreen(GuiTheme theme, Setting<SoundEvent> setting) {
        super(theme, "Select Sound");
        this.setting = setting;
    }

    @Override
    public void initWidgets() {
        // None button
        WButton none = add(theme.button("None")).expandX().widget();
        none.action = () -> {
            setting.set(null);
            close();
        };

        // Filter box
        filter = add(theme.textBox("", (text, c) -> true)).minWidth(400).expandX().widget();
        filter.setFocused(true);
        filter.action = () -> {
            filterText = filter.get().trim();
            table.clear();
            initTable();
        };

        add(theme.horizontalSeparator()).expandX();

        table = add(theme.table()).expandX().widget();
        initTable();
    }

    private void initTable() {
        List<SoundEvent> sounds = new ArrayList<>(MeteorClient.CUSTOM_SOUNDS);

        // De-duplicate (in case the same id was added twice) and sort by display name
        Set<Identifier> seen = new HashSet<>();
        sounds.removeIf(s -> !seen.add(s.id()));
        sounds.sort(Comparator.comparing(s -> s.id().getPath()));

        for (SoundEvent sound : sounds) {
            Identifier id = sound.id();
            String name = id.getPath();   // file name only, no namespace

            if (!filterText.isEmpty() && !name.toLowerCase().contains(filterText.toLowerCase())) continue;

            WButton button = table.add(theme.button(name)).expandX().widget();

            // Left click: select and close
            button.action = () -> {
                setting.set(sound);
                close();
            };

            // Right click: preview only
            button.actionRight = () -> MeteorClient.playSound(sound, 0.5F);

            table.row();
        }
    }
}
