/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class SelfTrap extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgParts = settings.createGroup("Parts");
    private final SettingGroup sgRender = settings.createGroup("Render");
    private final SettingGroup sgBypass = settings.createGroup("Bypass");

    // ---- 通用设置 ----
    private final Setting<List<Block>> blocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("blocks")
        .description("Which blocks to use for trapping.")
        .defaultValue(Blocks.OBSIDIAN, Blocks.NETHERITE_BLOCK)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay")
        .description("Ticks between block placements.")
        .defaultValue(0)
        .min(0)
        .sliderMax(10)
        .build()
    );

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Rotate to the block before placing.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> turnOff = sgGeneral.add(new BoolSetting.Builder()
        .name("turn-off")
        .description("Turn off after all blocks are placed.")
        .defaultValue(true)
        .build()
    );

    // ---- 速度优化设置 ----
    private final Setting<Integer> rotationSpeed = sgBypass.add(new IntSetting.Builder()
        .name("rotation-speed")
        .description("Speed of rotation (lower = faster). 50ms is very fast.")
        .defaultValue(80)
        .min(30)
        .max(200)
        .sliderMax(150)
        .build()
    );

    // ---- 各部分独立开关 ----
    private final Setting<Boolean> head = sgParts.add(new BoolSetting.Builder()
        .name("head")
        .description("Place blocks above your head.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> headLayers = sgParts.add(new IntSetting.Builder()
        .name("head-layers")
        .description("How many layers above your head to place.")
        .defaultValue(1)
        .min(1)
        .max(4)
        .sliderMax(4)
        .visible(head::get)
        .build()
    );

    private final Setting<Boolean> face = sgParts.add(new BoolSetting.Builder()
        .name("face")
        .description("Place blocks around your head level (4 sides, no corners).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> feet = sgParts.add(new BoolSetting.Builder()
        .name("feet")
        .description("Place blocks around your feet level (4 sides, no corners).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> down = sgParts.add(new BoolSetting.Builder()
        .name("down")
        .description("Place blocks directly below your feet.")
        .defaultValue(false)
        .build()
    );

    // ---- 渲染 ----
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render")
        .description("Render block overlay where blocks will be placed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("Color of the block sides.")
        .defaultValue(new SettingColor(204, 0, 0, 10))
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("Color of the block lines.")
        .defaultValue(new SettingColor(204, 0, 0, 255))
        .build()
    );

    // ---- Bypass设置 ----
    private final Setting<Integer> placeRange = sgBypass.add(new IntSetting.Builder()
        .name("place-range")
        .description("Maximum distance to place blocks.")
        .defaultValue(5)
        .min(1)
        .max(6)
        .sliderMax(6)
        .build()
    );

    private final Setting<Integer> rotationPriority = sgBypass.add(new IntSetting.Builder()
        .name("rotation-priority")
        .description("Priority of rotation.")
        .defaultValue(80)
        .min(0)
        .max(100)
        .build()
    );

    private final List<BlockPos> placePositions = new ArrayList<>();
    private final Map<BlockPos, Direction> placeSupportDirs = new HashMap<>();
    private int placeTimer;
    private boolean rotating;

    // ---- 玩家位置追踪 ----
    private BlockPos lastPlayerBlockPos;
    private boolean hasMoved;

    // ---- 缓存的物品槽位 ----
    private Block cachedBlock;
    private FindItemResult cachedItemResult;

    public SelfTrap() {
        super(Categories.Combat, "self-trap", "Surround yourself with blocks.");
    }

    @Override
    public void onActivate() {
        placePositions.clear();
        placeSupportDirs.clear();
        placeTimer = 0;
        rotating = false;
        lastPlayerBlockPos = null;
        hasMoved = false;
        cachedBlock = null;
        cachedItemResult = null;
    }

    @Override
    public void onDeactivate() {
        rotating = false;
        Rotations.stopLooking();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (rotating) return;

        // ---- 检测玩家位置变化 ----
        BlockPos currentPos = mc.player.getBlockPos();
        if (lastPlayerBlockPos == null) {
            lastPlayerBlockPos = currentPos;
        } else if (!lastPlayerBlockPos.equals(currentPos)) {
            lastPlayerBlockPos = currentPos;
            hasMoved = true;
            placePositions.clear();
            placeSupportDirs.clear();
            placeTimer = 0;
            cachedBlock = null;
            cachedItemResult = null;
        } else {
            hasMoved = false;
        }

        // ---- 缓存方块查找（避免重复查找） ----
        if (cachedBlock == null || cachedItemResult == null || !cachedItemResult.found()) {
            cachedBlock = getFirstAvailableBlock();
            if (cachedBlock != null) {
                cachedItemResult = InvUtils.findInHotbar(cachedBlock.asItem());
            }
        }

        if (cachedBlock == null || !cachedItemResult.found()) {
            if (turnOff.get() && placePositions.isEmpty()) toggle();
            return;
        }

        if (hasMoved || placePositions.isEmpty()) {
            calculatePlacePositions(cachedBlock);
            hasMoved = false;
        }

        if (placePositions.isEmpty()) {
            if (turnOff.get()) toggle();
            return;
        }

        // ---- 执行放置 ----
        if (placeTimer >= delay.get()) {
            BlockPos targetPos = placePositions.getFirst();
            Direction supportDir = placeSupportDirs.get(targetPos);

            // 检查位置是否仍有效
            if (!canPlace(targetPos, cachedBlock)) {
                placePositions.remove(targetPos);
                placeSupportDirs.remove(targetPos);
                placeTimer = 0;
                return;
            }

            BlockPos supportPos = targetPos.offset(supportDir);
            Direction face = supportDir.getOpposite();
            Vec3d aimPoint = Rotations.getFaceCenter(supportPos, face);

            if (rotate.get()) {
                rotating = true;
                // ---- 使用更快的旋转速度 ----
                Rotations.rotate(
                    Rotations.getYaw(aimPoint),
                    Rotations.getPitch(aimPoint),
                    rotationPriority.get(),
                    false,
                    rotationSpeed.get(), // 可配置的旋转速度
                    0,
                    () -> {
                        rotating = false;
                        placeBlock(targetPos, supportPos, face, cachedItemResult);
                        placePositions.remove(targetPos);
                        placeSupportDirs.remove(targetPos);
                        placeTimer = 0;
                    }
                );
            } else {
                placeBlock(targetPos, supportPos, face, cachedItemResult);
                placePositions.remove(targetPos);
                placeSupportDirs.remove(targetPos);
                placeTimer = 0;
            }
        } else {
            placeTimer++;
        }
    }

    /**
     * 手动放置方块（绕过 BlockUtils.place 的自动面计算）
     */
    private void placeBlock(BlockPos targetPos, BlockPos supportPos, Direction face, FindItemResult itemResult) {
        Vec3d hitVec = Rotations.getFaceCenter(supportPos, face);
        BlockHitResult bhr = new BlockHitResult(hitVec, face, supportPos, false);

        // 记录当前槽位
        int prevSlot = mc.player.getInventory().getSelectedSlot();

        // 切换到目标槽位（快捷栏）
        if (itemResult.isHotbar()) {
            if (prevSlot != itemResult.slot()) {
                mc.player.getInventory().setSelectedSlot(itemResult.slot());
            }
            BlockUtils.interact(bhr, Hand.MAIN_HAND, true);
            // 恢复原槽位
            if (prevSlot != itemResult.slot()) {
                mc.player.getInventory().setSelectedSlot(prevSlot);
            }
        } else if (itemResult.isOffhand()) {
            BlockUtils.interact(bhr, Hand.OFF_HAND, true);
        }
    }

    private Block getFirstAvailableBlock() {
        for (Block block : blocks.get()) {
            FindItemResult result = InvUtils.findInHotbar(block.asItem());
            if (result.found()) return block;
        }
        return null;
    }

    private Set<BlockPos> getPlayerOccupiedBlocks() {
        Set<BlockPos> occupied = new HashSet<>();
        Box box = mc.player.getBoundingBox();
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.ceil(box.maxX) - 1;
        int minY = (int) Math.floor(box.minY);
        int maxY = (int) Math.ceil(box.maxY) - 1;
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.ceil(box.maxZ) - 1;

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    occupied.add(new BlockPos(x, y, z));
                }
            }
        }
        return occupied;
    }

    private int[] getBoundaries(Set<BlockPos> occupied) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

        for (BlockPos pos : occupied) {
            if (pos.getX() < minX) minX = pos.getX();
            if (pos.getX() > maxX) maxX = pos.getX();
            if (pos.getY() < minY) minY = pos.getY();
            if (pos.getY() > maxY) maxY = pos.getY();
            if (pos.getZ() < minZ) minZ = pos.getZ();
            if (pos.getZ() > maxZ) maxZ = pos.getZ();
        }
        return new int[]{minX, maxX, minY, maxY, minZ, maxZ};
    }

    /**
     * 检测目标方块的最佳支撑方向
     * 只检查支撑面的法线是否指向玩家（不关心目标在身前还是身后）
     */
    private Direction findBestSupportDir(BlockPos pos) {
        Vec3d lookVec = mc.player.getRotationVector();
        Direction bestDir = null;
        double bestDot = -1;

        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.offset(dir);
            if (!mc.world.getBlockState(neighbor).isSolidBlock(mc.world, neighbor)) continue;

            // 法线方向：从目标方块指向支撑方块
            Vec3d normal = new Vec3d(dir.getUnitVector());
            double dot = normal.dotProduct(lookVec);

            if (dot > 0 && dot > bestDot) {
                bestDot = dot;
                bestDir = dir;
            }
        }

        return bestDir;
    }

    private void calculatePlacePositions(Block block) {
        Set<BlockPos> occupied = getPlayerOccupiedBlocks();
        int[] bounds = getBoundaries(occupied);
        int minX = bounds[0], maxX = bounds[1];
        int minY = bounds[2], maxY = bounds[3];
        int minZ = bounds[4], maxZ = bounds[5];

        Set<BlockPos> allPositions = new HashSet<>();
        Map<BlockPos, Direction> directionMap = new HashMap<>();
        int range = placeRange.get();

        // 1. HEAD
        if (head.get()) {
            int layers = headLayers.get();
            for (int layer = 1; layer <= layers; layer++) {
                int y = maxY + layer;
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (!occupied.contains(pos) && canPlace(pos, block)) {
                            Direction dir = findBestSupportDir(pos);
                            if (dir != null) {
                                allPositions.add(pos);
                                directionMap.put(pos, dir);
                            }
                        }
                    }
                }
            }
        }

        // 2. FACE
        if (face.get()) {
            int y = maxY;
            for (int x = minX; x <= maxX; x++) {
                BlockPos posNorth = new BlockPos(x, y, minZ - 1);
                if (!occupied.contains(posNorth) && canPlace(posNorth, block)) {
                    Direction dir = findBestSupportDir(posNorth);
                    if (dir != null) { allPositions.add(posNorth); directionMap.put(posNorth, dir); }
                }
                BlockPos posSouth = new BlockPos(x, y, maxZ + 1);
                if (!occupied.contains(posSouth) && canPlace(posSouth, block)) {
                    Direction dir = findBestSupportDir(posSouth);
                    if (dir != null) { allPositions.add(posSouth); directionMap.put(posSouth, dir); }
                }
            }
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos posWest = new BlockPos(minX - 1, y, z);
                if (!occupied.contains(posWest) && canPlace(posWest, block)) {
                    Direction dir = findBestSupportDir(posWest);
                    if (dir != null) { allPositions.add(posWest); directionMap.put(posWest, dir); }
                }
                BlockPos posEast = new BlockPos(maxX + 1, y, z);
                if (!occupied.contains(posEast) && canPlace(posEast, block)) {
                    Direction dir = findBestSupportDir(posEast);
                    if (dir != null) { allPositions.add(posEast); directionMap.put(posEast, dir); }
                }
            }
        }

        // 3. FEET
        if (feet.get()) {
            int y = minY;
            for (int x = minX; x <= maxX; x++) {
                BlockPos posNorth = new BlockPos(x, y, minZ - 1);
                if (!occupied.contains(posNorth) && canPlace(posNorth, block)) {
                    Direction dir = findBestSupportDir(posNorth);
                    if (dir != null) { allPositions.add(posNorth); directionMap.put(posNorth, dir); }
                }
                BlockPos posSouth = new BlockPos(x, y, maxZ + 1);
                if (!occupied.contains(posSouth) && canPlace(posSouth, block)) {
                    Direction dir = findBestSupportDir(posSouth);
                    if (dir != null) { allPositions.add(posSouth); directionMap.put(posSouth, dir); }
                }
            }
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos posWest = new BlockPos(minX - 1, y, z);
                if (!occupied.contains(posWest) && canPlace(posWest, block)) {
                    Direction dir = findBestSupportDir(posWest);
                    if (dir != null) { allPositions.add(posWest); directionMap.put(posWest, dir); }
                }
                BlockPos posEast = new BlockPos(maxX + 1, y, z);
                if (!occupied.contains(posEast) && canPlace(posEast, block)) {
                    Direction dir = findBestSupportDir(posEast);
                    if (dir != null) { allPositions.add(posEast); directionMap.put(posEast, dir); }
                }
            }
        }

        // 4. DOWN
        if (down.get()) {
            int y = minY - 1;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!occupied.contains(pos) && canPlace(pos, block)) {
                        Direction dir = findBestSupportDir(pos);
                        if (dir != null) {
                            allPositions.add(pos);
                            directionMap.put(pos, dir);
                        }
                    }
                }
            }
        }

        // 过滤超出范围
        Vec3d eyePos = mc.player.getEyePos();
        placePositions.clear();
        placeSupportDirs.clear();

        for (BlockPos pos : allPositions) {
            double dist = eyePos.squaredDistanceTo(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            if (dist <= range * range) {
                placePositions.add(pos);
                placeSupportDirs.put(pos, directionMap.get(pos));
            }
        }
    }

    private boolean canPlace(BlockPos pos, Block block) {
        if (pos == null) return false;
        if (!mc.world.getBlockState(pos).isReplaceable()) return false;
        return mc.world.canPlace(block.getDefaultState(), pos, ShapeContext.absent());
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get() || placePositions.isEmpty()) return;
        for (BlockPos pos : placePositions) {
            event.renderer.box(pos, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
        }
    }

    @Override
    public String getInfoString() {
        return placePositions.isEmpty() ? "✅" : "⏳ " + placePositions.size();
    }
}
