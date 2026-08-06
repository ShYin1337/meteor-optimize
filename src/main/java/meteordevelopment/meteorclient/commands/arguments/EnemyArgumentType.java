/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.arguments;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import meteordevelopment.meteorclient.systems.enemies.Enemy;
import meteordevelopment.meteorclient.systems.enemies.Enemies;
import net.minecraft.command.CommandSource;
import net.minecraft.text.Text;

import java.util.concurrent.CompletableFuture;

public class EnemyArgumentType implements ArgumentType<Enemy> {
    private static final EnemyArgumentType INSTANCE = new EnemyArgumentType();
    private static final SimpleCommandExceptionType NOT_FOUND = new SimpleCommandExceptionType(Text.literal("Enemy not found."));

    public static EnemyArgumentType create() {
        return INSTANCE;
    }

    public static Enemy get(CommandContext<?> context) {
        return context.getArgument("enemy", Enemy.class);
    }

    @Override
    public Enemy parse(StringReader reader) throws CommandSyntaxException {
        String name = reader.readString();

        for (Enemy enemy : Enemies.get()) {
            if (enemy.getName().equalsIgnoreCase(name)) {
                return enemy;
            }
        }

        throw NOT_FOUND.create();
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder) {
        return CommandSource.suggestMatching(Enemies.get().getAll().stream().map(Enemy::getName), builder);
    }
}
