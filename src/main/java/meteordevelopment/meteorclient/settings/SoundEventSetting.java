/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.settings;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

import java.util.function.Consumer;

public class SoundEventSetting extends Setting<SoundEvent> {
    public SoundEventSetting(String name, String description, SoundEvent defaultValue, Consumer<SoundEvent> onChanged, Consumer<Setting<SoundEvent>> onModuleActivated, IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    protected SoundEvent parseImpl(String str) {
        if (str == null) return null;
        str = str.trim();
        if (str.isEmpty() || str.equalsIgnoreCase("none")) return null;
        Identifier id = Identifier.tryParse(str);
        return id == null ? null : SoundEvent.of(id);
    }

    @Override
    protected boolean isValueValid(SoundEvent value) {
        // SoundEvent always carries an Identifier; no registry lookup needed.
        return true;
    }

    @Override
    public Iterable<Identifier> getIdentifierSuggestions() {
        return Registries.SOUND_EVENT.getIds();
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        tag.putString("value", value == null ? "" : value.id().toString());
        return tag;
    }

    @Override
    protected SoundEvent load(NbtCompound tag) {
        String s = tag.getString("value").orElse("");
        if (s.isEmpty()) {
            value = null;
        } else {
            Identifier id = Identifier.tryParse(s);
            value = (id == null) ? null : SoundEvent.of(id);
        }
        return value;
    }

    public static class Builder extends SettingBuilder<Builder, SoundEvent, SoundEventSetting> {
        public Builder() {
            super(null);
        }

        @Override
        public SoundEventSetting build() {
            return new SoundEventSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
