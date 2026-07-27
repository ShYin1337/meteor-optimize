/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.enemies;

import com.mojang.util.UndashedUuid;
import meteordevelopment.meteorclient.systems.System;
import meteordevelopment.meteorclient.systems.Systems;
import meteordevelopment.meteorclient.utils.misc.NbtUtils;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

public class Enemies extends System<Enemies> implements Iterable<Enemy> {
    private final List<Enemy> enemies = new ArrayList<>();

    public Enemies() {
        super("enemies");
    }

    public static Enemies get() {
        return Systems.get(Enemies.class);
    }

    public boolean add(Enemy enemy) {
        if (enemy.name.isEmpty() || enemy.name.contains(" ")) return false;
        if (get(enemy.name) != null) return false;

        enemies.add(enemy);
        save();

        return true;
    }

    public boolean remove(Enemy enemy) {
        if (enemies.remove(enemy)) {
            save();
            return true;
        }

        return false;
    }

    public Enemy get(String name) {
        for (Enemy enemy : enemies) {
            if (enemy.name.equalsIgnoreCase(name)) {
                return enemy;
            }
        }

        return null;
    }

    public Enemy get(PlayerEntity player) {
        return get(player.getName().getString());
    }

    public Enemy get(PlayerListEntry player) {
        return get(player.getProfile().name());
    }

    public boolean isEnemy(PlayerEntity player) {
        return player != null && get(player) != null;
    }

    public boolean isEnemy(PlayerListEntry player) {
        return get(player) != null;
    }

    public boolean shouldAttack(PlayerEntity player) {
        return !isEnemy(player);
    }

    public int count() {
        return enemies.size();
    }

    public boolean isEmpty() {
        return enemies.isEmpty();
    }

    @Override
    public @NotNull Iterator<Enemy> iterator() {
        return enemies.iterator();
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();

        tag.put("enemies", NbtUtils.listToTag(enemies));

        return tag;
    }

    @Override
    public Enemies fromTag(NbtCompound tag) {
        enemies.clear();

        for (NbtElement itemTag : tag.getListOrEmpty("enemies")) {
            NbtCompound enemyTag = (NbtCompound) itemTag;
            if (!enemyTag.contains("name")) continue;

            String name = enemyTag.getString("name", "");
            if (get(name) != null) continue;

            String uuid = enemyTag.getString("id", "");
            Enemy enemy = !uuid.isBlank()
                ? new Enemy(name, UndashedUuid.fromStringLenient(uuid))
                : new Enemy(name);

            enemies.add(enemy);
        }

        Collections.sort(enemies);

        MeteorExecutor.execute(() -> enemies.forEach(Enemy::updateInfo));

        return this;
    }
}
