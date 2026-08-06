/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.enemies;

import com.mojang.util.UndashedUuid;
import meteordevelopment.meteorclient.systems.System;
import meteordevelopment.meteorclient.systems.Systems;
import meteordevelopment.meteorclient.systems.friends.Friend;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.utils.misc.NbtUtils;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class Enemies extends System<Enemies> implements Iterable<Enemy> {
    private final List<Enemy> enemies = new ArrayList<>();

    public Enemies() {
        super("enemies");
    }

    public static Enemies get() {
        return Systems.get(Enemies.class);
    }

    /**
     * 添加敌人，如果该玩家是朋友则自动从朋友列表移除
     */
    public boolean add(Enemy enemy) {
        if (enemy.name.isEmpty() || enemy.name.contains(" ")) return false;
        if (get(enemy.name) != null) return false;

        // ---- 互斥：如果该玩家是朋友，先从朋友列表移除 ----
        Friend existingFriend = Friends.get().get(enemy.name);
        if (existingFriend != null) {
            Friends.get().remove(existingFriend);
        }

        enemies.add(enemy);
        save();

        // 异步更新头像信息
        MeteorExecutor.execute(enemy::updateInfo);

        return true;
    }

    public boolean remove(Enemy enemy) {
        if (enemies.remove(enemy)) {
            save();
            return true;
        }
        return false;
    }

    public boolean remove(String name) {
        Enemy enemy = get(name);
        if (enemy != null) {
            return remove(enemy);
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

    public Enemy get(UUID uuid) {
        for (Enemy enemy : enemies) {
            UUID enemyId = enemy.getId();
            if (enemyId != null && enemyId.equals(uuid)) {
                return enemy;
            }
        }
        return null;
    }

    public boolean isEnemy(PlayerEntity player) {
        if (player == null) return false;
        // 如果对方是朋友，则不是敌人
        if (Friends.get().isFriend(player)) return false;
        return get(player) != null;
    }

    public boolean isEnemy(PlayerListEntry player) {
        if (Friends.get().isFriend(player)) return false;
        return get(player) != null;
    }

    public boolean isEnemy(String name) {
        if (Friends.get().get(name) != null) return false;
        return get(name) != null;
    }

    public boolean shouldAttack(PlayerEntity player) {
        return isEnemy(player);
    }

    public int count() {
        return enemies.size();
    }

    public boolean isEmpty() {
        return enemies.isEmpty();
    }

    public List<Enemy> getAll() {
        return new ArrayList<>(enemies);
    }

    public List<String> getAllNames() {
        List<String> names = new ArrayList<>();
        for (Enemy enemy : enemies) {
            names.add(enemy.name);
        }
        return names;
    }

    public void clear() {
        enemies.clear();
        save();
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

        // 异步更新头像
        MeteorExecutor.execute(() -> enemies.forEach(Enemy::updateInfo));

        return this;
    }
}
