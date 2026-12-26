/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.WorldRendererAccessor;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.enemies.Enemies;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.world.HighwayBuilder;
import meteordevelopment.meteorclient.systems.modules.world.PacketMine;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.player.BlockBreakingInfo;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import org.joml.Vector3d;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class BreakIndicators extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgName = settings.createGroup("Breaker Name");
    private final SettingGroup sgProgress = settings.createGroup("Progress");
    private final SettingGroup sgSpecial = settings.createGroup("Special States");
    private final SettingGroup sgColors = settings.createGroup("Colors");

    // ============ General ============
    private final Setting<ShapeMode> shapeMode = sgGeneral.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    public final Setting<Boolean> packetMine = sgGeneral.add(new BoolSetting.Builder()
        .name("packet-mine")
        .description("Whether or not to render blocks being packet mined.")
        .defaultValue(true)
        .build()
    );

    // ============ 外框颜色 ============
    private final Setting<SettingColor> boxNormalColor = sgColors.add(new ColorSetting.Builder()
        .name("box-normal-color")
        .description("Color of the normal block outline box (side).")
        .defaultValue(new SettingColor(255, 255, 255, 80))
        .build()
    );

    private final Setting<SettingColor> boxNormalLineColor = sgColors.add(new ColorSetting.Builder()
        .name("box-normal-line-color")
        .description("Color of the normal block outline box (line).")
        .defaultValue(new SettingColor(255, 255, 255, 180))
        .build()
    );

    private final Setting<SettingColor> boxAirColor = sgColors.add(new ColorSetting.Builder()
        .name("box-air-color")
        .description("Color of the block outline box for 'Air' state (side).")
        .defaultValue(new SettingColor(255, 165, 0, 80))
        .build()
    );

    private final Setting<SettingColor> boxAirLineColor = sgColors.add(new ColorSetting.Builder()
        .name("box-air-line-color")
        .description("Color of the block outline box for 'Air' state (line).")
        .defaultValue(new SettingColor(255, 165, 0, 180))
        .build()
    );

    private final Setting<SettingColor> boxInstantColor = sgColors.add(new ColorSetting.Builder()
        .name("box-instant-color")
        .description("Color of the block outline box for 'Instant' state (side).")
        .defaultValue(new SettingColor(255, 0, 0, 80))
        .build()
    );

    private final Setting<SettingColor> boxInstantLineColor = sgColors.add(new ColorSetting.Builder()
        .name("box-instant-line-color")
        .description("Color of the block outline box for 'Instant' state (line).")
        .defaultValue(new SettingColor(255, 0, 0, 180))
        .build()
    );

    // ============ Breaker Name ============
    private final Setting<Boolean> showBreakerName = sgName.add(new BoolSetting.Builder()
        .name("show-breaker-name")
        .description("Show the name of the player breaking the block.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> nameScale = sgName.add(new DoubleSetting.Builder()
        .name("name-scale")
        .description("Scale of the breaker name text.")
        .defaultValue(0.8)
        .min(0.1)
        .sliderMax(2)
        .visible(showBreakerName::get)
        .build()
    );

    private final Setting<SettingColor> nameColor = sgName.add(new ColorSetting.Builder()
        .name("name-color")
        .description("Color of the breaker name text for normal players.")
        .defaultValue(new SettingColor(230, 230, 230))
        .visible(showBreakerName::get)
        .build()
    );

    private final Setting<SettingColor> friendNameColor = sgName.add(new ColorSetting.Builder()
        .name("friend-name-color")
        .description("Color of the breaker name text for friends.")
        .defaultValue(new SettingColor(0, 230, 0))
        .visible(showBreakerName::get)
        .build()
    );

    private final Setting<Boolean> friendNameColorEnable = sgName.add(new BoolSetting.Builder()
        .name("friend-name-color-enable")
        .description("Enable custom color for friends.")
        .defaultValue(true)
        .visible(showBreakerName::get)
        .build()
    );

    private final Setting<SettingColor> enemyNameColor = sgName.add(new ColorSetting.Builder()
        .name("enemy-name-color")
        .description("Color of the breaker name text for enemies.")
        .defaultValue(new SettingColor(230, 0, 0))
        .visible(showBreakerName::get)
        .build()
    );

    private final Setting<Boolean> enemyNameColorEnable = sgName.add(new BoolSetting.Builder()
        .name("enemy-name-color-enable")
        .description("Enable custom color for enemies.")
        .defaultValue(true)
        .visible(showBreakerName::get)
        .build()
    );

    // ============ Progress ============
    private final Setting<Boolean> showProgress = sgProgress.add(new BoolSetting.Builder()
        .name("show-progress")
        .description("Show progress percentage above the block.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> progressScale = sgProgress.add(new DoubleSetting.Builder()
        .name("progress-scale")
        .description("Scale of the progress text.")
        .defaultValue(0.8)
        .min(0.1)
        .sliderMax(3)
        .visible(showProgress::get)
        .build()
    );

    private final Setting<SettingColor> progressColor = sgProgress.add(new ColorSetting.Builder()
        .name("progress-color")
        .description("Color of the progress text.")
        .defaultValue(new SettingColor(230, 230, 230))
        .visible(showProgress::get)
        .build()
    );

    private final Setting<SettingColor> progressDoneColor = sgProgress.add(new ColorSetting.Builder()
        .name("progress-done-color")
        .description("Color of the progress text when completed (100%).")
        .defaultValue(new SettingColor(0, 230, 0))
        .visible(showProgress::get)
        .build()
    );

    private final Setting<Double> smoothSpeed = sgProgress.add(new DoubleSetting.Builder()
        .name("smooth-speed")
        .description("Speed of progress animation (0 = instant, 1 = slow).")
        .defaultValue(0.15)
        .min(0)
        .max(1)
        .sliderMax(1)
        .visible(showProgress::get)
        .build()
    );

    // ============ Special States ============
    private final Setting<Boolean> detectAir = sgSpecial.add(new BoolSetting.Builder()
        .name("detect-air")
        .description("Show 'Air' on blocks that are mined into air.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> airTextColor = sgSpecial.add(new ColorSetting.Builder()
        .name("air-text-color")
        .description("Color for 'Air' text.")
        .defaultValue(new SettingColor(230, 130, 0))
        .visible(detectAir::get)
        .build()
    );

    private final Setting<Boolean> detectInstant = sgSpecial.add(new BoolSetting.Builder()
        .name("detect-instant")
        .description("Show 'Instant' on blocks that are broken and replaced within a short time.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> instantThreshold = sgSpecial.add(new IntSetting.Builder()
        .name("instant-threshold")
        .description("Ticks threshold for 'Instant' detection.")
        .defaultValue(10)
        .min(1)
        .max(100)
        .sliderRange(1, 100)
        .visible(detectInstant::get)
        .build()
    );

    private final Setting<SettingColor> instantTextColor = sgSpecial.add(new ColorSetting.Builder()
        .name("instant-text-color")
        .description("Color for 'Instant' text.")
        .defaultValue(new SettingColor(230, 0, 0))
        .visible(detectInstant::get)
        .build()
    );

    // ============ State Tracking ============
    private static class BreakState {
        public BlockPos pos;
        public BlockState lastState;
        public int lastSeenTick;
        public int entityId;
        public double targetProgress;
        public double smoothProgress;
        public boolean isComplete;
        public String specialState;
        public int lastPlaceTick = -9999;

        public BreakState(BlockPos pos, BlockState state, int tick, int entityId) {
            this.pos = pos;
            this.lastState = state;
            this.lastSeenTick = tick;
            this.entityId = entityId;
            this.targetProgress = 0;
            this.smoothProgress = 0;
            this.isComplete = false;
            this.specialState = null;
        }
    }

    private final Map<Integer, BlockPos> playerTargets = new ConcurrentHashMap<>();
    private final Map<BlockPos, BreakState> trackedBlocks = new ConcurrentHashMap<>();

    private final Vector3d pos = new Vector3d();

    public BreakIndicators() {
        super(Categories.Render, "break-indicators", "Renders breaking progress with advanced features.");
    }

    @Override
    public void onActivate() {
        playerTargets.clear();
        trackedBlocks.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        // ★ 核心修复：判空 mc.world 和 mc.player
        if (mc.world == null || mc.player == null || mc.worldRenderer == null) return;

        int currentTick = mc.player.age;
        Map<Integer, BlockBreakingInfo> blocks = ((WorldRendererAccessor) mc.worldRenderer).meteor$getBlockBreakingInfos();

        for (Map.Entry<Integer, BlockBreakingInfo> entry : blocks.entrySet()) {
            int entityId = entry.getKey();
            BlockBreakingInfo info = entry.getValue();
            BlockPos pos = info.getPos();
            int stage = info.getStage();

            BlockPos oldTarget = playerTargets.get(entityId);
            if (oldTarget != null && !oldTarget.equals(pos)) {
                BreakState oldState = trackedBlocks.get(oldTarget);
                if (oldState != null && oldState.entityId == entityId) {
                    trackedBlocks.remove(oldTarget);
                }
            }

            playerTargets.put(entityId, pos);

            BreakState state = trackedBlocks.computeIfAbsent(pos, p -> new BreakState(p, mc.world.getBlockState(p), currentTick, entityId));
            state.lastSeenTick = currentTick;
            state.entityId = entityId;
            // 进度从 0 到 1，限制在 0~1 之间
            double target = Math.max(0, Math.min(1.0, (stage) / 8.0));
            state.targetProgress = target;
            state.lastState = mc.world.getBlockState(pos);

            state.isComplete = target >= 1.0;
        }

        for (Map.Entry<BlockPos, BreakState> entry : trackedBlocks.entrySet()) {
            BlockPos pos = entry.getKey();
            BreakState state = entry.getValue();
            BlockState currentState = mc.world.getBlockState(pos);

            if (state.lastState.getBlock() == Blocks.AIR && currentState.getBlock() != Blocks.AIR) {
                state.lastPlaceTick = currentTick;
                if (state.specialState != null) {
                    state.specialState = null;
                    state.isComplete = false;
                    state.targetProgress = 0;
                    state.smoothProgress = 0;
                }
            }

            if (currentState.getBlock() == Blocks.AIR) {
                if (state.lastState.getBlock() != Blocks.AIR) {
                    if (detectInstant.get() && currentTick - state.lastPlaceTick <= instantThreshold.get()) {
                        state.specialState = "Instant";
                        state.isComplete = true;
                        state.targetProgress = 1.0;
                    } else if (detectAir.get()) {
                        state.specialState = "Air";
                        state.isComplete = true;
                        state.targetProgress = 1.0;
                    }
                } else if (state.specialState == null && detectAir.get()) {
                    state.specialState = "Air";
                    state.isComplete = true;
                    state.targetProgress = 1.0;
                }
            }

            state.lastState = currentState;
        }

        // ---- 玩家下线后清除方框 ----
        for (Iterator<Map.Entry<BlockPos, BreakState>> it = trackedBlocks.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<BlockPos, BreakState> entry = it.next();
            BreakState state = entry.getValue();
            PlayerEntity player = (PlayerEntity) mc.world.getEntityById(state.entityId);
            if (player == null) {
                playerTargets.entrySet().removeIf(e -> e.getValue().equals(entry.getKey()));
                it.remove();
            }
        }

        // 清理：移除不再被任何玩家破坏且没有特殊状态的跟踪
        trackedBlocks.entrySet().removeIf(entry -> {
            BreakState state = entry.getValue();
            if (state.specialState != null || state.isComplete) {
                return false;
            }
            for (BlockPos target : playerTargets.values()) {
                if (target.equals(entry.getKey())) {
                    return false;
                }
            }
            return currentTick - state.lastSeenTick > 100;
        });

        double speed = smoothSpeed.get();
        for (BreakState state : trackedBlocks.values()) {
            if (speed <= 0) {
                state.smoothProgress = state.targetProgress;
            } else {
                state.smoothProgress += (state.targetProgress - state.smoothProgress) * speed;
                if (Math.abs(state.smoothProgress - state.targetProgress) < 0.001) {
                    state.smoothProgress = state.targetProgress;
                }
            }
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        // ★ 核心修复：防止渲染时世界丢失导致崩溃
        if (mc.world == null || mc.player == null) return;
        renderBlocks(event);
    }

    private void renderBlocks(Render3DEvent event) {
        // ★ 并发判空
        if (mc.world == null) return;

        for (BreakState state : trackedBlocks.values()) {
            BlockPos pos = state.pos;
            BlockState blockState = mc.world.getBlockState(pos);
            VoxelShape shape = blockState.getOutlineShape(mc.world, pos);
            Box orig = shape == null || shape.isEmpty() ? new Box(0, 0, 0, 1, 1, 1) : shape.getBoundingBox();
            renderBox(event, pos, orig, state);
        }

        PacketMine packetMineModule = Modules.get().get(PacketMine.class);
        if (packetMine.get() && packetMineModule != null && !packetMineModule.blocks.isEmpty()) {
            for (PacketMine.MyBlock block : packetMineModule.blocks) {
                if (block.mining && block.progress() != Double.POSITIVE_INFINITY) {
                    renderBlockBox(event, block.blockPos);
                }
            }
        }

        HighwayBuilder b = Modules.get().get(HighwayBuilder.class);
        if (b != null && b.isActive()) {
            if (b.normalMining != null) renderBlockBox(event, b.normalMining.blockPos);
            if (b.packetMining != null) renderBlockBox(event, b.packetMining.blockPos);
        }
    }

    private void renderBox(Render3DEvent event, BlockPos pos, Box orig, BreakState state) {
        double x1 = pos.getX() + orig.minX;
        double y1 = pos.getY() + orig.minY;
        double z1 = pos.getZ() + orig.minZ;
        double x2 = pos.getX() + orig.maxX;
        double y2 = pos.getY() + orig.maxY;
        double z2 = pos.getZ() + orig.maxZ;

        SettingColor sideColor;
        SettingColor lineColor;

        if (state.specialState != null) {
            if (state.specialState.equals("Air")) {
                sideColor = boxAirColor.get();
                lineColor = boxAirLineColor.get();
            } else if (state.specialState.equals("Instant")) {
                sideColor = boxInstantColor.get();
                lineColor = boxInstantLineColor.get();
            } else {
                sideColor = boxNormalColor.get();
                lineColor = boxNormalLineColor.get();
            }
        } else {
            sideColor = boxNormalColor.get();
            lineColor = boxNormalLineColor.get();
        }

        event.renderer.box(x1, y1, z1, x2, y2, z2, sideColor, lineColor, shapeMode.get(), 0);
    }

    private void renderBlockBox(Render3DEvent event, BlockPos pos) {
        // ★ 并发判空
        if (mc.world == null) return;

        BlockState state = mc.world.getBlockState(pos);
        VoxelShape shape = state.getOutlineShape(mc.world, pos);
        if (shape == null || shape.isEmpty()) return;

        Box orig = shape.getBoundingBox();
        double x1 = pos.getX() + orig.minX;
        double y1 = pos.getY() + orig.minY;
        double z1 = pos.getZ() + orig.minZ;
        double x2 = pos.getX() + orig.maxX;
        double y2 = pos.getY() + orig.maxY;
        double z2 = pos.getZ() + orig.maxZ;

        event.renderer.box(x1, y1, z1, x2, y2, z2, boxNormalColor.get(), boxNormalLineColor.get(), shapeMode.get(), 0);
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        // ★ 核心修复：防止 2D 文字渲染时崩溃
        if (mc.world == null || mc.player == null) return;
        if (!showBreakerName.get() && !showProgress.get()) return;

        TextRenderer renderer = TextRenderer.get();
        for (BreakState state : trackedBlocks.values()) {
            PlayerEntity player = (PlayerEntity) mc.world.getEntityById(state.entityId);
            if (player == null) continue;

            renderBillboardText2D(renderer, state, player);
        }
    }

    private void renderBillboardText2D(TextRenderer renderer, BreakState state, PlayerEntity player) {
        BlockPos blockPos = state.pos;

        String name = player.getName().getString();

        SettingColor textColor;
        if (enemyNameColorEnable.get() && Enemies.get().isEnemy(player)) {
            textColor = enemyNameColor.get();
        } else if (friendNameColorEnable.get() && Friends.get().isFriend(player)) {
            textColor = friendNameColor.get();
        } else {
            textColor = nameColor.get();
        }

        String progressText = "";
        SettingColor progressColorToUse = progressColor.get();

        if (state.specialState != null) {
            progressText = state.specialState;
            progressColorToUse = state.specialState.equals("Air") ? airTextColor.get() :
                state.specialState.equals("Instant") ? instantTextColor.get() :
                    progressColor.get();
        } else if (showProgress.get()) {
            double progress = state.smoothProgress;
            if (progress >= 1.0) {
                progressText = "100%";
                progressColorToUse = progressDoneColor.get();
            } else {
                progressText = String.format("%.0f%%", progress * 100);
                progressColorToUse = progressColor.get();
            }
        }

        Vec3d blockCenter = new Vec3d(blockPos.getX() + 0.5, blockPos.getY() + 0.5, blockPos.getZ() + 0.5);

        if (!progressText.isEmpty()) {
            pos.set(blockCenter.x, blockCenter.y + 0.7, blockCenter.z);
            if (NametagUtils.to2D(pos, progressScale.get())) {
                renderer.begin(progressScale.get(), false, true);
                double width = renderer.getWidth(progressText);
                renderer.render(progressText, pos.x - width / 2, pos.y - 5, progressColorToUse, true);
                renderer.end();
            }
        }

        if (showBreakerName.get()) {
            double nameY = progressText.isEmpty() ? blockCenter.y + 0.3 : blockCenter.y + 0.2;
            pos.set(blockCenter.x, nameY, blockCenter.z);
            if (NametagUtils.to2D(pos, nameScale.get())) {
                renderer.begin(nameScale.get(), false, true);
                double width = renderer.getWidth(name);
                renderer.render(name, pos.x - width / 2, pos.y + 5, textColor, true);
                renderer.end();
            }
        }
    }

    @Override
    public String getInfoString() {
        return "Tracking: " + trackedBlocks.size();
    }

    /**
     * 判断指定位置是否处于 "Instant" 状态（被快速破坏并放置）。
     * 通常意味着对手正在用 PacketMine / 秒破手段处理这个方块。
     */
    public boolean isInstant(BlockPos pos) {
        if (pos == null) return false;
        BreakState state = trackedBlocks.get(pos);
        return state != null && "Instant".equals(state.specialState);
    }
}
