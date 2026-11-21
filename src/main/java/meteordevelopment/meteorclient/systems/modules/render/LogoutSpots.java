/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.EntityAddedEvent;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.Renderer2D;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.CrystalAura;
import meteordevelopment.meteorclient.systems.modules.combat.KillAura;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.sound.SoundEvent;
import net.minecraft.world.dimension.DimensionType;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class LogoutSpots extends Module {
    private static final Color GREEN = new Color(25, 225, 25);
    private static final Color ORANGE = new Color(225, 105, 25);
    private static final Color RED = new Color(225, 25, 25);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");
    private final SettingGroup sgNotify = settings.createGroup("Notify");

    // General

    private final Setting<Double> scale = sgGeneral.add(new DoubleSetting.Builder()
        .name("scale")
        .description("The scale.")
        .defaultValue(1)
        .min(0)
        .build()
    );

    private final Setting<Boolean> fullHeight = sgGeneral.add(new BoolSetting.Builder()
        .name("full-height")
        .description("Displays the height as the player's full height.")
        .defaultValue(true)
        .build()
    );

    // Render

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The side color.")
        .defaultValue(new SettingColor(255, 0, 255, 55))
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The line color.")
        .defaultValue(new SettingColor(255, 0, 255))
        .build()
    );

    private final Setting<SettingColor> nameColor = sgRender.add(new ColorSetting.Builder()
        .name("name-color")
        .description("The name color.")
        .defaultValue(new SettingColor(255, 255, 255))
        .build()
    );

    private final Setting<SettingColor> nameBackgroundColor = sgRender.add(new ColorSetting.Builder()
        .name("name-background-color")
        .description("The name background color.")
        .defaultValue(new SettingColor(0, 0, 0, 75))
        .build()
    );

    // Notify

    private final Setting<Boolean> notifyAttackedLogout = sgNotify.add(new BoolSetting.Builder()
        .name("attack-logout-sound")
        .description("Plays a sound when a player you recently attacked logs out.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> attackLogoutTimeout = sgNotify.add(new IntSetting.Builder()
        .name("attack-timeout")
        .description("Milliseconds after attacking a player during which their logout counts.")
        .defaultValue(30000)
        .min(1000)
        .sliderRange(1000, 60000)
        .visible(notifyAttackedLogout::get)
        .build()
    );

    private final Setting<SoundEvent> attackLogoutSound = sgNotify.add(new SoundEventSetting.Builder()
        .name("attack-logout-sound-event")
        .description("Sound played when an attacked player logs out.")
        .defaultValue(MeteorClient.SOUND_ICQ)
        .visible(notifyAttackedLogout::get)
        .build()
    );

    private final Setting<Double> attackLogoutVolume = sgNotify.add(new DoubleSetting.Builder()
        .name("attack-logout-sound-volume")
        .description("Volume of the logout sound.")
        .defaultValue(1.0)
        .min(0.0)
        .sliderRange(0.0, 1.0)
        .visible(notifyAttackedLogout::get)
        .build()
    );

    private final List<Entry> players = new ArrayList<>();

    private final List<PlayerListEntry> lastPlayerList = new ArrayList<>();
    private final List<PlayerEntity> lastPlayers = new ArrayList<>();

    private final Map<UUID, Long> attackedPlayers = new HashMap<>();

    private int timer;
    private DimensionType lastDimension;

    public LogoutSpots() {
        super(Categories.Render, "logout-spots", "Displays a box where another player has logged out at.");
        lineColor.onChanged();
    }

    @Override
    public void onActivate() {
        // ---- 修复：networkHandler / world 可能为 null ----
        if (mc.getNetworkHandler() != null) {
            lastPlayerList.addAll(mc.getNetworkHandler().getPlayerList());
        }
        updateLastPlayers();

        timer = 10;
        // ---- 修复：mc.world 可能为 null ----
        lastDimension = mc.world != null ? mc.world.getDimension() : null;
        // ------------------------------------

        attackedPlayers.clear();
    }

    @Override
    public void onDeactivate() {
        players.clear();
        lastPlayerList.clear();
        attackedPlayers.clear();
    }

    private void updateLastPlayers() {
        lastPlayers.clear();
        // ---- 修复：mc.world 可能为 null ----
        if (mc.world == null) return;
        // ------------------------------------
        for (Entity entity : mc.world.getEntities()) {
            if (entity instanceof PlayerEntity) lastPlayers.add((PlayerEntity) entity);
        }
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (!notifyAttackedLogout.get()) return;
        if (mc.player == null) return;

        Entity target = event.entity;
        if (target == null) return;
        if (!(target instanceof PlayerEntity)) return;
        if (target.equals(mc.player)) return;

        attackedPlayers.put(target.getUuid(), System.currentTimeMillis());
    }

    @EventHandler
    private void onEntityAdded(EntityAddedEvent event) {
        if (event.entity instanceof PlayerEntity) {
            int toRemove = -1;

            for (int i = 0; i < players.size(); i++) {
                if (players.get(i).uuid.equals(event.entity.getUuid())) {
                    toRemove = i;
                    break;
                }
            }

            if (toRemove != -1) {
                players.remove(toRemove);
            }
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        // ---- 修复：mc.world / mc.getNetworkHandler() 可能为 null ----
        if (mc.world == null || mc.getNetworkHandler() == null) return;
        // -----------------------------------------------------------

        long now = System.currentTimeMillis();

        // Refresh attackedPlayers with current aura targets so their logout also counts
        if (notifyAttackedLogout.get()) {
            KillAura killAura = Modules.get().get(KillAura.class);
            // ---- 修复：killAura 可能为 null ----
            if (killAura != null && killAura.isActive()) {
                Entity t = killAura.getTarget();
                if (t instanceof PlayerEntity) attackedPlayers.put(t.getUuid(), now);
            }

            CrystalAura crystalAura = Modules.get().get(CrystalAura.class);
            // ---- 修复：crystalAura 可能为 null ----
            if (crystalAura != null && crystalAura.isActive()) {
                for (LivingEntity t : crystalAura.getTargets()) {
                    if (t instanceof PlayerEntity) attackedPlayers.put(t.getUuid(), now);
                }
            }
            // -------------------------------------
        }

        // Purge stale attack entries
        long timeoutMs = attackLogoutTimeout.get();
        attackedPlayers.entrySet().removeIf(e -> now - e.getValue() > timeoutMs);

        if (mc.getNetworkHandler().getPlayerList().size() != lastPlayerList.size()) {
            for (PlayerListEntry entry : lastPlayerList) {
                if (mc.getNetworkHandler().getPlayerList().stream().anyMatch(playerListEntry -> playerListEntry.getProfile().equals(entry.getProfile()))) continue;

                for (PlayerEntity player : lastPlayers) {
                    if (player.getUuid().equals(entry.getProfile().id())) {
                        add(new Entry(player));
                    }
                }

                // Attack logout notification
                if (notifyAttackedLogout.get()) {
                    UUID id = entry.getProfile().id();
                    Long lastAttack = attackedPlayers.get(id);

                    if (lastAttack != null && now - lastAttack <= timeoutMs) {
                        attackedPlayers.remove(id);

                        SoundEvent sound = attackLogoutSound.get();
                        if (sound != null) {
                            MeteorClient.playSound(sound, attackLogoutVolume.get().floatValue());
                        }
                    }
                }
            }

            lastPlayerList.clear();
            lastPlayerList.addAll(mc.getNetworkHandler().getPlayerList());
            updateLastPlayers();
        }

        if (timer <= 0) {
            updateLastPlayers();
            timer = 10;
        } else {
            timer--;
        }

        DimensionType dimension = mc.world.getDimension();
        if (dimension != lastDimension) players.clear();
        lastDimension = dimension;
    }

    private void add(Entry entry) {
        players.removeIf(player -> player.uuid.equals(entry.uuid));
        players.add(entry);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        for (Entry player : players) player.render3D(event);
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        for (Entry player : players) player.render2D();
    }

    @Override
    public String getInfoString() {
        return Integer.toString(players.size());
    }

    private static final Vector3d pos = new Vector3d();

    private class Entry {
        public final double x, y, z;
        public final double xWidth, zWidth, halfWidth, height;

        public final UUID uuid;
        public final String name;
        public final int health, maxHealth;
        public final String healthText;

        public Entry(PlayerEntity entity) {
            halfWidth = entity.getWidth() / 2;
            x = entity.getX() - halfWidth;
            y = entity.getY();
            z = entity.getZ() - halfWidth;

            xWidth = entity.getBoundingBox().getLengthX();
            zWidth = entity.getBoundingBox().getLengthZ();
            height = entity.getBoundingBox().getLengthY();

            uuid = entity.getUuid();
            name = entity.getName().getString();
            health = Math.round(entity.getHealth() + entity.getAbsorptionAmount());
            maxHealth = Math.round(entity.getMaxHealth() + entity.getAbsorptionAmount());

            healthText = " " + health;
        }

        public void render3D(Render3DEvent event) {
            if (fullHeight.get()) event.renderer.box(x, y, z, x + xWidth, y + height, z + zWidth, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
            else event.renderer.sideHorizontal(x, y, z, x + xWidth, z, sideColor.get(), lineColor.get(), shapeMode.get());
        }

        public void render2D() {
            if (!PlayerUtils.isWithinCamera(x, y, z, mc.options.getViewDistance().getValue() * 16)) return;

            TextRenderer text = TextRenderer.get();
            double scale = LogoutSpots.this.scale.get();
            pos.set(x + halfWidth, y + height + 0.5, z + halfWidth);

            if (!NametagUtils.to2D(pos, scale)) return;

            NametagUtils.begin(pos);

            // Compute health things
            double healthPercentage = (double) health / maxHealth;

            // Get health color
            Color healthColor;
            if (healthPercentage <= 0.333) healthColor = RED;
            else if (healthPercentage <= 0.666) healthColor = ORANGE;
            else healthColor = GREEN;

            // Render background
            double i = text.getWidth(name) / 2.0 + text.getWidth(healthText) / 2.0;
            Renderer2D.COLOR.begin();
            Renderer2D.COLOR.quad(-i, 0, i * 2, text.getHeight(), nameBackgroundColor.get());
            Renderer2D.COLOR.render();

            // Render name and health texts
            text.beginBig();
            double hX = text.render(name, -i, 0, nameColor.get());
            text.render(healthText, hX, 0, healthColor);
            text.end();

            NametagUtils.end();
        }
    }
}
