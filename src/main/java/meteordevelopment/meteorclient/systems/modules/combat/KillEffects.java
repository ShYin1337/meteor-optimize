/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.LightningEntity;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

import java.util.*;

public class KillEffects extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgLightning = settings.createGroup("Lightning");
    private final SettingGroup sgSound = settings.createGroup("Sound");
    private final SettingGroup sgManual = settings.createGroup("Manual Kill");

    // General

    private final Setting<Set<EntityType<?>>> entities = sgGeneral.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Which entity types trigger kill effects when they die.")
        .onlyAttackable()
        .defaultValue(EntityType.PLAYER)
        .build()
    );

    private final Setting<Boolean> showKillMessage = sgGeneral.add(new BoolSetting.Builder()
        .name("show-kill-message")
        .description("Displays a message on the HUD when you kill an entity.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show KillEffects status on the notification HUD (one persistent line below all notifications).")
        .defaultValue(false)
        .build()
    );

    // Lightning

    private final Setting<Boolean> lightning = sgLightning.add(new BoolSetting.Builder()
        .name("lightning")
        .description("Renders client-side lightning bolts at the kill location.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> lightningCount = sgLightning.add(new IntSetting.Builder()
        .name("lightning-count")
        .description("How many lightning bolts to spawn per kill.")
        .defaultValue(3)
        .min(1)
        .sliderRange(1, 10)
        .visible(lightning::get)
        .build()
    );

    private final Setting<Integer> lightningSpacing = sgLightning.add(new IntSetting.Builder()
        .name("lightning-spacing")
        .description("Ticks between successive lightning bolts.")
        .defaultValue(3)
        .min(0)
        .sliderRange(0, 20)
        .visible(lightning::get)
        .build()
    );

    // Sound

    private final Setting<Boolean> soundEnabled = sgSound.add(new BoolSetting.Builder()
        .name("sound")
        .description("Plays a sound when a kill happens.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SoundEvent> killSound = sgSound.add(new SoundEventSetting.Builder()
        .name("sound-event")
        .description("Sound to play on kill.")
        .defaultValue(MeteorClient.SOUND_STALKER)
        .visible(soundEnabled::get)
        .build()
    );

    private final Setting<Double> soundVolume = sgSound.add(new DoubleSetting.Builder()
        .name("sound-volume")
        .description("Volume of the kill sound.")
        .defaultValue(1.0)
        .min(0.0)
        .sliderRange(0.0, 1.0)
        .visible(soundEnabled::get)
        .build()
    );

    // Manual Kill

    private final Setting<Boolean> manualKill = sgManual.add(new BoolSetting.Builder()
        .name("manual-kill")
        .description("Also trigger effects when you manually hit a target and it dies within the timeout.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> manualKillTimeout = sgManual.add(new IntSetting.Builder()
        .name("manual-kill-timeout")
        .description("Milliseconds after hitting a target during which its death counts as your kill.")
        .defaultValue(3000)
        .min(100)
        .sliderRange(100, 10000)
        .visible(manualKill::get)
        .build()
    );

    // State

    private static final long KILL_COOLDOWN_MS = 500;

    private record TargetInfo(String name, Vec3d pos) {}

    private final Map<UUID, TargetInfo> lastTargets = new HashMap<>();
    private final Map<UUID, Long> manualAttackTimes = new HashMap<>();
    private final Map<UUID, Long> killCooldown = new HashMap<>();
    private final Deque<Vec3d> pendingLightning = new ArrayDeque<>();
    private int lightningTimer = 0;

    // ---- Debug HUD ----
    private static final String DEBUG_KEY = "kill-effects";
    private boolean wasDebugOn = false;
    private String lastKillName = null;
    private long lastKillTime = 0;

    public KillEffects() {
        super(Categories.Combat, "kill-effects", "Plays lightning and sound when an aura target dies.");
    }

    @Override
    public void onActivate() {
        lastTargets.clear();
        manualAttackTimes.clear();
        killCooldown.clear();
        pendingLightning.clear();
        lightningTimer = 0;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
        lastKillName = null;
        lastKillTime = 0;
    }

    @Override
    public void onDeactivate() {
        lastTargets.clear();
        manualAttackTimes.clear();
        killCooldown.clear();
        pendingLightning.clear();

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    // Manual attack tracking

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (!manualKill.get()) return;
        if (mc.player == null || mc.world == null) return;
        if (!(event.entity instanceof LivingEntity)) return;
        if (event.entity.equals(mc.player)) return;
        if (!entities.get().contains(event.entity.getType())) return;

        manualAttackTimes.put(event.entity.getUuid(), System.currentTimeMillis());
    }

    // Tick

    @EventHandler
    private void onTick(TickEvent.Post event) {
        try {
            tickInternal();
        } finally {
            updateDebugHud();
        }
    }

    private void tickInternal() {
        if (mc.player == null || mc.world == null) return;

        long now = System.currentTimeMillis();

        killCooldown.entrySet().removeIf(e -> now - e.getValue() > KILL_COOLDOWN_MS);

        // ---- Aura target detection ----
        Map<UUID, TargetInfo> currentTargets = new HashMap<>();

        KillAura killAura = Modules.get().get(KillAura.class);
        if (killAura != null && killAura.isActive()) {
            Entity t = killAura.getTarget();
            if (t != null && entities.get().contains(t.getType())) {
                currentTargets.put(t.getUuid(), new TargetInfo(t.getName().getString(), t.getEntityPos()));
            }
        }

        CrystalAura crystalAura = Modules.get().get(CrystalAura.class);
        if (crystalAura != null && crystalAura.isActive()) {
            for (LivingEntity t : crystalAura.getTargets()) {
                if (entities.get().contains(t.getType())) {
                    currentTargets.put(t.getUuid(), new TargetInfo(t.getName().getString(), t.getEntityPos()));
                }
            }
        }

        for (Map.Entry<UUID, TargetInfo> entry : lastTargets.entrySet()) {
            if (!currentTargets.containsKey(entry.getKey()) && isDeadOrGone(entry.getKey())) {
                triggerEffects(entry.getKey(), entry.getValue().name(), entry.getValue().pos());
            }
        }

        lastTargets.clear();
        lastTargets.putAll(currentTargets);

        // ---- Manual attack detection ----
        if (manualKill.get()) {
            long timeout = manualKillTimeout.get();

            Iterator<Map.Entry<UUID, Long>> it = manualAttackTimes.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Long> e = it.next();
                long elapsed = now - e.getValue();

                if (elapsed > timeout) {
                    it.remove();
                    continue;
                }

                LivingEntity le = findLivingEntity(e.getKey());
                if (le != null && !le.isAlive()) {
                    Vec3d pos = le.getEntityPos();
                    String name = le.getName().getString();
                    it.remove();
                    triggerEffects(e.getKey(), name, pos);
                }
            }
        }

        // ---- Lightning queue ----
        if (!pendingLightning.isEmpty()) {
            if (lightningTimer > 0) {
                lightningTimer--;
            } else {
                spawnLightning(pendingLightning.removeFirst());
                lightningTimer = lightningSpacing.get();
            }
        }
    }

    private LivingEntity findLivingEntity(UUID uuid) {
        if (mc.world == null) return null;
        for (Entity e : mc.world.getEntities()) {
            if (e.getUuid().equals(uuid) && e instanceof LivingEntity le) return le;
        }
        return null;
    }

    private boolean isDeadOrGone(UUID id) {
        if (mc.world == null) return true;
        for (Entity e : mc.world.getEntities()) {
            if (e.getUuid().equals(id)) {
                if (e instanceof LivingEntity le) return !le.isAlive();
                return false;
            }
        }
        return true;
    }

    private void triggerEffects(UUID uuid, String targetName, Vec3d pos) {
        long now = System.currentTimeMillis();
        if (killCooldown.getOrDefault(uuid, 0L) + KILL_COOLDOWN_MS > now) return;
        killCooldown.put(uuid, now);

        // 记录最近一次击杀（供 debug HUD 显示）
        lastKillName = targetName;
        lastKillTime = now;

        if (showKillMessage.get()) {
            ChatUtils.sendNotification(Text.literal("[!] You killed ").formatted(Formatting.GRAY)
                .append(Text.literal(targetName).formatted(Formatting.RED)));
        }

        if (lightning.get()) {
            for (int i = 0; i < lightningCount.get(); i++) {
                pendingLightning.addLast(pos);
            }
        }

        if (soundEnabled.get() && killSound.get() != null) {
            MeteorClient.playSound(killSound.get(), soundVolume.get().floatValue());
        }
    }

    private void spawnLightning(Vec3d pos) {
        if (mc.world == null) return;
        LightningEntity bolt = new LightningEntity(EntityType.LIGHTNING_BOLT, mc.world);
        bolt.setPosition(pos.x, pos.y, pos.z);
        mc.world.addEntity(bolt);
    }

    // ================================================================
    //  Debug HUD
    // ================================================================

    private void updateDebugHud() {
        if (!debug.get()) {
            if (wasDebugOn) {
                StealthNotificationHud.clearDebugText(DEBUG_KEY);
                wasDebugOn = false;
            }
            return;
        }
        wasDebugOn = true;

        if (mc.player == null) return;
        StealthNotificationHud.setDebugText(DEBUG_KEY, buildDebugText());
    }

    private Text buildDebugText() {
        MutableText t = Text.literal("§7[§bKE§7] ");

        // 最近击杀（5s 内亮红，之后变暗）
        if (lastKillName != null) {
            long age = System.currentTimeMillis() - lastKillTime;
            String color = age < 5000 ? "§c" : "§8";
            String ago = age < 60000
                ? String.format("%.1fs", age / 1000.0)
                : String.format("%.0fm", age / 60000.0);
            t.append(Text.literal("Last " + color + abbreviate(lastKillName, 12) + " §7(" + ago + ")"));
        } else {
            t.append(Text.literal("Last §8none"));
        }

        // Aura 追踪
        t.append(Text.literal(" §7| Track §e" + lastTargets.size()));

        // 手动追踪
        t.append(Text.literal(" §7| Manual §e" + manualAttackTimes.size()));

        // 待生成闪电
        if (lightning.get()) {
            String boltColor = pendingLightning.isEmpty() ? "§8" : "§e";
            t.append(Text.literal(" §7| Bolt " + boltColor + pendingLightning.size()));
        }

        // 冷却中条目
        if (!killCooldown.isEmpty()) {
            t.append(Text.literal(" §7| CD §e" + killCooldown.size()));
        }

        return t;
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
