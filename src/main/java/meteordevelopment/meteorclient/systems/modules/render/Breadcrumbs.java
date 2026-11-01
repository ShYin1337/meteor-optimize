/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.enemies.Enemies;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.TntEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.entity.projectile.thrown.ExperienceBottleEntity;
import net.minecraft.world.dimension.DimensionType;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Breadcrumbs extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Colors");

    // ---- 颜色 ----
    private final Setting<SettingColor> color = sgGeneral.add(new ColorSetting.Builder()
        .name("color")
        .description("The color of the Breadcrumbs trail (for non-friend/enemy entities).")
        .defaultValue(new SettingColor(225, 25, 25))
        .build()
    );

    private final Setting<SettingColor> friendColor = sgColors.add(new ColorSetting.Builder()
        .name("friend-color")
        .description("Color of trails for friends.")
        .defaultValue(new SettingColor(0, 255, 0))
        .build()
    );

    private final Setting<Boolean> friendColorEnable = sgColors.add(new BoolSetting.Builder()
        .name("friend-color-enable")
        .description("Use custom color for friends.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> enemyColor = sgColors.add(new ColorSetting.Builder()
        .name("enemy-color")
        .description("Color of trails for enemies.")
        .defaultValue(new SettingColor(255, 0, 0))
        .build()
    );

    private final Setting<Boolean> enemyColorEnable = sgColors.add(new BoolSetting.Builder()
        .name("enemy-color-enable")
        .description("Use custom color for enemies.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> maxSections = sgGeneral.add(new IntSetting.Builder()
        .name("max-sections")
        .description("The maximum number of sections per entity.")
        .defaultValue(1000)
        .min(1)
        .sliderRange(1, 5000)
        .build()
    );

    private final Setting<Double> sectionLength = sgGeneral.add(new DoubleSetting.Builder()
        .name("section-length")
        .description("The section length in blocks.")
        .defaultValue(0.5)
        .min(0)
        .sliderMax(1)
        .build()
    );

    private final Setting<Double> timeout = sgGeneral.add(new DoubleSetting.Builder()
        .name("timeout")
        .description("How many seconds before a trail section disappears. (0 = never)")
        .defaultValue(5.0)
        .min(0)
        .sliderMax(60)
        .build()
    );

    private final Setting<Boolean> showSelf = sgGeneral.add(new BoolSetting.Builder()
        .name("show-self")
        .description("Show your own trail.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showOthers = sgGeneral.add(new BoolSetting.Builder()
        .name("show-others")
        .description("Show other players' trails.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> showPearl = sgGeneral.add(new BoolSetting.Builder()
        .name("show-pearl")
        .description("Show ender pearl trails.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> showBottle = sgGeneral.add(new BoolSetting.Builder()
        .name("show-bottle")
        .description("Show experience bottle trails.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> showArrow = sgGeneral.add(new BoolSetting.Builder()
        .name("show-arrow")
        .description("Show arrow trails.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> showWindCharge = sgGeneral.add(new BoolSetting.Builder()
        .name("show-wind-charge")
        .description("Show wind charge trails (1.21+).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> showTnt = sgGeneral.add(new BoolSetting.Builder()
        .name("show-tnt")
        .description("Show ignited TNT trails.")
        .defaultValue(false)
        .build()
    );

    // ---- 数据结构 ----
    private final Pool<Section> sectionPool = new Pool<>(Section::new);
    private final Map<UUID, EntityPathData> pathMap = new ConcurrentHashMap<>();

    private DimensionType lastDimension;

    public Breadcrumbs() {
        super(Categories.Render, "breadcrumbs", "Displays a trail behind entities (players, projectiles, etc.).");
    }

    @Override
    public void onActivate() {
        pathMap.clear();
        lastDimension = (mc.world != null) ? mc.world.getDimension() : null;
    }

    @Override
    public void onDeactivate() {
        for (EntityPathData data : pathMap.values()) {
            sectionPool.freeAll(data.sections);
        }
        pathMap.clear();
    }

    private SettingColor getEntityColor(Entity entity) {
        if (entity instanceof PlayerEntity player) {
            if (enemyColorEnable.get() && Enemies.get().isEnemy(player)) {
                return enemyColor.get();
            }
            if (friendColorEnable.get() && Friends.get().isFriend(player)) {
                return friendColor.get();
            }
        }
        return color.get();
    }

    private List<Entity> getTargets() {
        List<Entity> result = new ArrayList<>();
        if (mc.world == null) return result;

        for (Entity entity : mc.world.getEntities()) {
            if (entity == null) continue;

            if (entity instanceof PlayerEntity) {
                if (entity == mc.player) {
                    if (showSelf.get()) result.add(entity);
                } else {
                    if (showOthers.get()) result.add(entity);
                }
            } else if (entity instanceof EnderPearlEntity) {
                if (showPearl.get()) result.add(entity);
            } else if (entity instanceof ExperienceBottleEntity) {
                if (showBottle.get()) result.add(entity);
            } else if (entity instanceof ArrowEntity) {
                if (showArrow.get()) result.add(entity);
            } else if (showWindCharge.get() && entity.getType() == EntityType.WIND_CHARGE) {
                result.add(entity);
            } else if (entity instanceof TntEntity) {
                if (showTnt.get()) result.add(entity);
            }
        }
        return result;
    }

    private void updatePath(Entity entity, EntityPathData data) {
        if (entity == null || mc.world == null) return;

        // 检查维度变化
        DimensionType currentDim = mc.world.getDimension();
        if (lastDimension != currentDim) {
            sectionPool.freeAll(data.sections);
            data.sections.clear();
            data.section = null;
            lastDimension = currentDim;
        }

        if (data.section == null) {
            data.section = sectionPool.get();
            data.section.set1(entity);
        }

        if (isFarEnough(data.section.x1, data.section.y1, data.section.z1, entity)) {
            data.section.set2(entity);

            if (data.sections.size() >= maxSections.get()) {
                Section old = data.sections.poll();
                if (old != null) sectionPool.free(old);
            }

            data.sections.add(data.section);
            data.section = sectionPool.get();
            data.section.set1(entity);
        }

        data.lastUpdateTime = System.currentTimeMillis();
    }

    private void expireOldSections(EntityPathData data) {
        if (timeout.get() <= 0) return;

        long now = System.currentTimeMillis();
        long timeoutMs = (long) (timeout.get() * 1000);

        Iterator<Section> it = data.sections.iterator();
        while (it.hasNext()) {
            Section section = it.next();
            if (now - section.createdAt > timeoutMs) {
                it.remove();
                sectionPool.free(section);
            }
        }

        if (data.section != null && now - data.section.createdAt > timeoutMs) {
            sectionPool.free(data.section);
            data.section = null;
        }
    }

    private boolean isFarEnough(double x, double y, double z, Entity entity) {
        return Math.abs(entity.getX() - x) >= sectionLength.get() ||
            Math.abs(entity.getY() - y) >= sectionLength.get() ||
            Math.abs(entity.getZ() - z) >= sectionLength.get();
    }

    // ---- 事件：Tick ----
    @EventHandler
    private void onTick(TickEvent.Post event) {
        // FIX: networkHandler 在断线 / 退出世界 / 重连瞬间为 null
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        if (handler == null) return;
        if (!handler.isLoaded()) return;
        if (mc.world == null || mc.player == null) return;

        List<Entity> targets = getTargets();
        Set<UUID> activeIds = new HashSet<>();

        for (Entity entity : targets) {
            UUID id = entity.getUuid();
            activeIds.add(id);

            EntityPathData data = pathMap.computeIfAbsent(id, k -> new EntityPathData());
            updatePath(entity, data);
            expireOldSections(data);
        }

        pathMap.keySet().removeIf(id -> !activeIds.contains(id));
    }

    // ---- 事件：渲染 ----
    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.world == null) return;

        for (Map.Entry<UUID, EntityPathData> entry : pathMap.entrySet()) {
            EntityPathData data = entry.getValue();
            if (data.sections.isEmpty()) continue;

            SettingColor trailColor = getEntityColorForUUID(entry.getKey());
            if (trailColor == null) trailColor = color.get();

            int iLast = -1;
            for (Section section : data.sections) {
                event.renderer.lines.ensureLineCapacity();

                if (iLast == -1) {
                    iLast = event.renderer.lines.vec3(section.x1, section.y1, section.z1)
                        .color(trailColor)
                        .next();
                }

                int i = event.renderer.lines.vec3(section.x2, section.y2, section.z2)
                    .color(trailColor)
                    .next();
                event.renderer.lines.line(iLast, i);
                iLast = i;
            }
        }
    }

    private SettingColor getEntityColorForUUID(UUID uuid) {
        if (mc.world == null) return color.get();
        for (Entity entity : mc.world.getEntities()) {
            if (entity.getUuid().equals(uuid)) {
                return getEntityColor(entity);
            }
        }
        return color.get();
    }

    // ---- 内部类：分段 ----
    private static class Section {
        public float x1, y1, z1;
        public float x2, y2, z2;
        public long createdAt;

        public void set1(Entity entity) {
            x1 = (float) entity.getX();
            y1 = (float) entity.getY();
            z1 = (float) entity.getZ();
            createdAt = System.currentTimeMillis();
        }

        public void set2(Entity entity) {
            x2 = (float) entity.getX();
            y2 = (float) entity.getY();
            z2 = (float) entity.getZ();
        }
    }

    // ---- 内部类：实体路径数据 ----
    private static class EntityPathData {
        public Queue<Section> sections = new ArrayDeque<>();
        public Section section = null;
        public long lastUpdateTime = System.currentTimeMillis();
    }

    @Override
    public String getInfoString() {
        int total = 0;
        for (EntityPathData data : pathMap.values()) {
            total += data.sections.size();
        }
        return "Sections: " + total;
    }
}
