/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.events.meteor.MouseScrollEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.render.BreakIndicators;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.SurroundUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ButtonBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerInputC2SPacket;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.jspecify.annotations.NonNull;

import java.util.*;

public class SelfSurround extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ==================== 自围设置 ====================
    private final Setting<List<Item>> surroundBlocks = sgGeneral.add(new ItemListSetting.Builder()
        .name("surround-blocks").description("Blocks used for surrounding.")
        .defaultValue(Items.OBSIDIAN, Items.CRYING_OBSIDIAN)
        .build()
    );
    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay").description("Delay between surround placements (ticks).")
        .defaultValue(1).min(0).sliderMax(10).build()
    );
    private final Setting<Boolean> onlyOnGround = sgGeneral.add(new BoolSetting.Builder()
        .name("only-on-ground").description("Only surround when on ground.")
        .defaultValue(false).build()
    );
    private final Setting<Boolean> sneakOnInteractable = sgGeneral.add(new BoolSetting.Builder()
        .name("sneak-on-interactable")
        .description("Briefly sneak before placing on interactable blocks (chests, ender chests, etc.) to avoid opening GUI.")
        .defaultValue(true)
        .build()
    );

    // ==================== 通用 ====================
    private final Setting<Double> interactRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("interact-range").description("Maximum distance to interact with blocks.")
        .defaultValue(4.5).min(1).sliderMax(6).build()
    );
    private final Setting<Boolean> ignoreWalls = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-walls")
        .description("If enabled, use interactBlock directly to bypass client crosshairTarget check (real through-wall placement).")
        .defaultValue(false).build()
    );
    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back").description("Return to original hotbar slot after placements.")
        .defaultValue(true).build()
    );

    // ==================== 转头速度 ====================
    private final Setting<Double> turnSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("turn-speed")
        .description("Aim interpolation factor. 1.0 = instant, lower = slower/smoother.")
        .defaultValue(0.3)
        .min(0.01)
        .sliderRange(0.01, 1.0)
        .build()
    );

    // ==================== 状态 ====================
    private enum Stage {
        IDLE,
        SURROUND_ROTATING,
        SURROUND_HOLDING,
        FINISHING
    }

    private Stage stage = Stage.IDLE;
    private int timer = 0;
    private int prevSlot = -1;
    private boolean needSwapBack = false;

    private BlockPos surroundTarget;
    private BlockHitResult surroundHit;
    private int surroundTargetSlot = -1;
    private int surroundRotateTimer = 0;

    private boolean guiInteractedThisTick = false;

    /** 每个目标方块最多允许的支架方块数量（递归深度上限） */
    private static final int MAX_SUPPORT_DEPTH = 3;

    /** 玩家占据格子的 y 范围（用于优先级分类），每 tick 更新一次 */
    private int playerMinY = Integer.MAX_VALUE;
    private int playerMaxY = Integer.MIN_VALUE;

    // ==================== per-tick 缓存 ====================
    private final Map<BlockPos, Boolean> hasSupportCache = new HashMap<>();
    private final Map<BlockPos, Boolean> isPlaceableCache = new HashMap<>();
    private final Map<BlockPos, BlockHitResult> hitCache = new HashMap<>();
    private final Map<BlockPos, List<BlockPos>> chainCache = new HashMap<>();
    private Set<BlockPos> occupiedCache = null;
    private int cacheTick = -1;

    public SelfSurround() {
        super(Categories.Combat, "self-surround",
            "Surround yourself with blocks (including foot/head if supported).");
    }

    // ==================== 生命周期 ====================
    @Override
    public void onActivate() {
        Aim.ensureSubscribed();
        reset();
        if (mc.player == null) return;

        if (findSurroundBlock() == null) {
            error("No surround blocks found.");
            toggle();
            return;
        }

        BreakIndicators bi = Modules.get().get(BreakIndicators.class);
        if (bi == null || !bi.isActive()) {
            warning("BreakIndicators is not active; Instant-state filtering is disabled.");
        }

        stage = Stage.SURROUND_ROTATING;
    }

    @Override
    public void onDeactivate() {
        swapBack();
        Aim.stopLooking();
        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        timer = 0;
        prevSlot = -1;
        needSwapBack = false;
        surroundTarget = null;
        surroundHit = null;
        surroundTargetSlot = -1;
        surroundRotateTimer = 0;
        guiInteractedThisTick = false;
        playerMinY = Integer.MAX_VALUE;
        playerMaxY = Integer.MIN_VALUE;

        hasSupportCache.clear();
        isPlaceableCache.clear();
        hitCache.clear();
        chainCache.clear();
        occupiedCache = null;
        cacheTick = -1;
    }

    private void swapBack() {
        if (swapBack.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        needSwapBack = false;
        prevSlot = -1;
    }

    private void switchTo(int targetSlot) {
        if (mc.player == null) return;
        int cur = mc.player.getInventory().getSelectedSlot();
        if (prevSlot == -1) prevSlot = cur;
        needSwapBack = prevSlot != targetSlot;
        if (cur != targetSlot) {
            mc.player.getInventory().setSelectedSlot(targetSlot);
        }
    }

    // ==================== 缓存管理 ====================
    private void ensureCacheFresh() {
        if (mc.player == null) return;
        int tick = mc.player.age;
        if (tick != cacheTick) {
            hasSupportCache.clear();
            isPlaceableCache.clear();
            hitCache.clear();
            chainCache.clear();
            occupiedCache = null;
            cacheTick = tick;
        }
    }

    private Set<BlockPos> getOccupiedCached() {
        ensureCacheFresh();
        if (occupiedCache == null) {
            occupiedCache = SurroundUtils.getPlayerOccupiedPositions();
        }
        return occupiedCache;
    }

    private boolean hasSupportCached(BlockPos pos) {
        ensureCacheFresh();
        Boolean cached = hasSupportCache.get(pos);
        if (cached != null) return cached;
        boolean result = hasSupport(pos);
        hasSupportCache.put(pos, result);
        return result;
    }

    private boolean isPlaceableCached(BlockPos pos) {
        ensureCacheFresh();
        Boolean cached = isPlaceableCache.get(pos);
        if (cached != null) return cached;
        boolean result = isPlaceable(pos);
        isPlaceableCache.put(pos, result);
        return result;
    }

    private BlockHitResult findPlacementHitCached(BlockPos pos) {
        ensureCacheFresh();
        if (hitCache.containsKey(pos)) return hitCache.get(pos);
        BlockHitResult hit = Aim.findPlacementHit(pos, interactRange.get(), ignoreWalls.get());
        hitCache.put(pos, hit);
        return hit;
    }

    private List<BlockPos> findPlacementChainCached(BlockPos target, int priority) {
        ensureCacheFresh();
        if (chainCache.containsKey(target)) return chainCache.get(target);
        Set<BlockPos> occupied = getOccupiedCached();
        List<BlockPos> chain = findPlacementChain(target, occupied, new HashSet<>(), 0, priority);
        chainCache.put(target, chain);
        return chain;
    }

    // ==================== 玩家 y 范围 ====================
    private void updatePlayerYRange() {
        Set<BlockPos> occupied = getOccupiedCached();
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (BlockPos p : occupied) {
            if (p.getY() < minY) minY = p.getY();
            if (p.getY() > maxY) maxY = p.getY();
        }
        playerMinY = minY;
        playerMaxY = maxY;
    }

    // ==================== 鼠标事件订阅 ====================
    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (mc.currentScreen != null) {
            guiInteractedThisTick = true;
        }
    }

    @EventHandler
    private void onMouseScroll(MouseScrollEvent event) {
        if (mc.currentScreen != null) {
            guiInteractedThisTick = true;
        }
    }

    // ==================== 转头速度 ====================
    private void aimAt(Vec3d point) {
        if (point == null) return;
        Aim.lookAt(point, turnSpeed.get().floatValue());
    }

    private int getTurnTimeout() {
        float speed = MathHelper.clamp(turnSpeed.get().floatValue(), 0.01f, 1.0f);
        return (int) Math.max(20, Math.min(300, 30 / speed));
    }

    // ==================== 潜行放置可交互方块 ====================
    private boolean isInteractable(BlockPos pos) {
        if (mc.world == null) return false;
        BlockState state = mc.world.getBlockState(pos);

        if (state.hasBlockEntity()) return true;

        return state.isIn(BlockTags.ANVIL)
            || state.isIn(BlockTags.BEDS)
            || state.isIn(BlockTags.SHULKER_BOXES)
            || state.isOf(Blocks.CRAFTING_TABLE)
            || state.isOf(Blocks.CARTOGRAPHY_TABLE)
            || state.isOf(Blocks.LOOM)
            || state.isOf(Blocks.STONECUTTER)
            || state.isOf(Blocks.SMITHING_TABLE)
            || state.isOf(Blocks.GRINDSTONE)
            || state.isOf(Blocks.LECTERN)
            || state.isOf(Blocks.BELL)
            || state.isOf(Blocks.JUKEBOX)
            || state.isOf(Blocks.NOTE_BLOCK)
            || state.isOf(Blocks.DAYLIGHT_DETECTOR)
            || state.isOf(Blocks.REPEATER)
            || state.isOf(Blocks.COMPARATOR)
            || state.isOf(Blocks.LEVER)
            || state.getBlock() instanceof ButtonBlock;
    }

    private void sendSneakingPacket(boolean sneaking) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        PlayerInput current = mc.player.input.playerInput;
        PlayerInput newInput = new PlayerInput(
            current.forward(),
            current.backward(),
            current.left(),
            current.right(),
            current.jump(),
            sneaking,
            current.sprint()
        );

        mc.getNetworkHandler().sendPacket(new PlayerInputC2SPacket(newInput));
    }

    // ==================== 统一放置 ====================
    private void doPlace(BlockHitResult hit) {
        if (mc.player == null || mc.interactionManager == null || hit == null) return;

        boolean needSneak = sneakOnInteractable.get()
            && isInteractable(hit.getBlockPos())
            && !mc.player.isSneaking();

        if (needSneak) {
            sendSneakingPacket(true);
        }

        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);

        if (needSneak) {
            sendSneakingPacket(false);
        }
    }

    // ==================== Tick.Pre ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (stage == Stage.IDLE || stage == Stage.FINISHING) return;

        // 实时阻挡动作进行中的情况（物理按键 + MC 状态双保险）：
        //   - 挖掘中（isBreakingBlock）
        //   - 攻击中（attackKey 物理按键）
        //   - 使用物品/交互中（useKey 物理按键 + isUsingItem 状态）
        // useKey/attackKey 反映键盘物理状态，与 tick 顺序无关 →
        // 玩家按下右键那一瞬间就是 true，TickEvent.Pre 时也能立刻看到，避免与"本 tick 开始使用物品"冲突。
        // 这些 flag 一旦变 false，下一 tick 立即可以放置。
        // 不再检查 handSwinging —— 它只是 6-tick 动画状态，不代表动作进行中。
        if (mc.interactionManager != null && mc.interactionManager.isBreakingBlock()) return;
        if (mc.options.attackKey.isPressed()) return;
        if (mc.options.useKey.isPressed()) return;
        if (mc.player.isUsingItem()) return;

        if (guiInteractedThisTick) {
            guiInteractedThisTick = false;
            return;
        }

        if (timer > 0) {
            timer--;
            return;
        }

        if (stage == Stage.SURROUND_ROTATING) {
            handleSurroundRotating();
        }
    }

    // ==================== 递归放置链搜索 ====================
    private List<BlockPos> findPlacementChain(BlockPos target, Set<BlockPos> playerOccupied,
                                              Set<BlockPos> visited, int depth,
                                              int targetPriority) {
        if (depth > MAX_SUPPORT_DEPTH) return null;
        if (target == null) return null;
        if (playerOccupied.contains(target)) return null;
        if (visited.contains(target)) return null;
        if (!isPlaceableCached(target)) return null;

        if (hasSupportCached(target)) {
            BlockHitResult hit = findPlacementHitCached(target);
            if (hit != null) {
                List<BlockPos> chain = new ArrayList<>(1);
                chain.add(target);
                return chain;
            }
        }

        Set<BlockPos> localVisited = new HashSet<>(visited);
        localVisited.add(target);

        List<BlockPos> bestChain = null;
        int bestSize = Integer.MAX_VALUE;

        for (Direction dir : Direction.values()) {
            BlockPos supp = target.offset(dir);

            if (playerOccupied.contains(supp)) continue;
            if (localVisited.contains(supp)) continue;
            if (!isPlaceableCached(supp)) continue;

            int suppPriority = getTargetPriority(supp, playerMinY, playerMaxY);
            if (suppPriority > targetPriority) continue;

            List<BlockPos> subChain = findPlacementChain(supp, playerOccupied, localVisited,
                depth + 1, suppPriority);
            if (subChain == null) continue;

            int size = subChain.size() + 1;
            if (size < bestSize) {
                bestSize = size;
                bestChain = new ArrayList<>(size);
                bestChain.addAll(subChain);
                bestChain.add(target);
            }
        }

        return bestChain;
    }

    // ==================== Surround 主循环 ====================
    private void handleSurroundRotating() {
        if (mc.player == null) return;
        if (onlyOnGround.get() && !mc.player.isOnGround()) {
            Aim.stopLooking();
            return;
        }

        updatePlayerYRange();

        Set<BlockPos> required = getRequiredPositions();
        if (required.isEmpty()) {
            Aim.stopLooking();
            return;
        }

        if (surroundTarget != null) {
            surroundRotateTimer++;

            boolean stillValid = isPlaceableCached(surroundTarget);

            if (stillValid && !required.contains(surroundTarget)) {
                stillValid = isNeededSupport(surroundTarget, required);
            }

            if (stillValid) {
                BlockHitResult hit = findPlacementHitCached(surroundTarget);

                if (hit != null) {
                    surroundHit = hit;

                    // isAimedAt（便宜）优先 → 命中时短路，省掉 isLookingAtSupport 的 raycast
                    boolean canPlace = isAimedAt(hit.getPos())
                        || surroundRotateTimer > getTurnTimeout()
                        || Aim.isLookingAtSupport(
                        hit.getBlockPos(), hit.getSide(),
                        interactRange.get(), ignoreWalls.get());

                    if (canPlace) {
                        placeSurroundBlock();
                        return;
                    }
                    aimAt(hit.getPos());
                    return;
                }
            }

            surroundTarget = null;
            surroundHit = null;
            surroundRotateTimer = 0;
        }

        BlockPos next = findBestSurroundTarget(required);
        if (next == null) {
            Aim.stopLooking();
            return;
        }

        FindItemResult block = findSurroundBlock();
        if (block == null) {
            error("No surround blocks found, disabling.");
            toggle();
            return;
        }

        surroundTarget = next;
        surroundTargetSlot = block.slot();
        surroundRotateTimer = 0;

        if (surroundHit != null) {
            aimAt(surroundHit.getPos());
        }
    }

    private boolean isNeededSupport(BlockPos pos, Set<BlockPos> required) {
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.offset(dir);
            if (required.contains(neighbor) && !hasSupportCached(neighbor)) {
                return true;
            }
        }

        for (BlockPos req : required) {
            if (!isPlaceableCached(req)) continue;
            int reqPriority = getTargetPriority(req, playerMinY, playerMaxY);
            List<BlockPos> chain = findPlacementChainCached(req, reqPriority);
            if (chain != null && chain.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private void placeSurroundBlock() {
        if (mc.player == null || surroundTarget == null
            || surroundTargetSlot < 0 || surroundHit == null) {
            stage = Stage.SURROUND_ROTATING;
            return;
        }

        BreakIndicators breakIndicators = Modules.get().get(BreakIndicators.class);
        if (breakIndicators != null && breakIndicators.isInstant(surroundTarget)) {
            surroundTarget = null;
            surroundHit = null;
            surroundRotateTimer = 0;
            stage = Stage.SURROUND_ROTATING;
            return;
        }

        switchTo(surroundTargetSlot);
        doPlace(surroundHit);
        stage = Stage.SURROUND_HOLDING;
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (stage == Stage.SURROUND_HOLDING) {
            swapBack();
            surroundTarget = null;
            surroundHit = null;
            surroundTargetSlot = -1;
            surroundRotateTimer = 0;
            stage = Stage.SURROUND_ROTATING;
            timer = placeDelay.get();
            return;
        }

        if (stage == Stage.FINISHING) {
            swapBack();
            toggle();
        }
    }

    // ==================== 自围位置计算 ====================
    private Set<BlockPos> getRequiredPositions() {
        Set<BlockPos> required = new HashSet<>();
        if (mc.world == null) return required;

        Set<BlockPos> canSurround = SurroundUtils.getCanSurroundPositions();
        for (BlockPos pos : canSurround) {
            if (mc.world.getBlockState(pos).isReplaceable()) {
                required.add(pos);
            }
        }
        return required;
    }

    private boolean hasSupport(BlockPos pos) {
        if (mc.world == null) return false;
        for (Direction dir : Direction.values()) {
            if (!mc.world.getBlockState(pos.offset(dir)).isReplaceable()) {
                return true;
            }
        }
        return false;
    }

    // ==================== 目标优先级 ====================
    private int getTargetPriority(BlockPos pos, int minY, int maxY) {
        int y = pos.getY();
        if (y <= minY - 1) return 1;   // 脚底
        if (y == minY)      return 2;   // 脚周围
        if (y >= maxY + 1)  return 3;   // 头顶
        return 4;                       // 胸部周围
    }

    // ==================== 最佳放置目标 ====================
    private BlockPos findBestSurroundTarget(Set<BlockPos> required) {
        if (mc.player == null || required.isEmpty()) return null;

        Vec3d eye = mc.player.getEyePos();
        List<BlockPos> candidates = getBlockPos(required);

        BlockPos bestPlacePos = null;
        BlockHitResult bestHit = null;
        int bestPriority = Integer.MAX_VALUE;
        int bestChainSize = Integer.MAX_VALUE;
        double bestAimDist = Double.MAX_VALUE;

        for (BlockPos target : candidates) {
            if (!isPlaceableCached(target)) continue;

            int priority = getTargetPriority(target, playerMinY, playerMaxY);

            if (bestPlacePos != null && priority > bestPriority) break;

            List<BlockPos> chain = findPlacementChainCached(target, priority);
            if (chain == null || chain.isEmpty()) continue;

            BlockPos placePos = chain.getFirst();
            BlockHitResult hit = findPlacementHitCached(placePos);
            if (hit == null) continue;

            int chainSize = chain.size();
            double aimDist = eye.distanceTo(hit.getPos());

            boolean better = bestPlacePos == null || priority < bestPriority
                || chainSize < bestChainSize
                || (chainSize == bestChainSize && aimDist < bestAimDist);

            if (better) {
                bestPlacePos = placePos;
                bestHit = hit;
                bestPriority = priority;
                bestChainSize = chainSize;
                bestAimDist = aimDist;
            }
        }

        if (bestPlacePos != null) {
            surroundHit = bestHit;
            return bestPlacePos;
        }
        return null;
    }

    private @NonNull List<BlockPos> getBlockPos(Set<BlockPos> required) {
        if (mc.player == null) return Collections.emptyList();
        final Vec3d playerPos = mc.player.getEntityPos();

        List<BlockPos> candidates = new ArrayList<>(required);
        candidates.sort((a, b) -> {
            int pa = getTargetPriority(a, playerMinY, playerMaxY);
            int pb = getTargetPriority(b, playerMinY, playerMaxY);
            if (pa != pb) return Integer.compare(pa, pb);
            return Double.compare(
                a.toCenterPos().squaredDistanceTo(playerPos),
                b.toCenterPos().squaredDistanceTo(playerPos)
            );
        });
        return candidates;
    }

    private boolean isPlaceable(BlockPos pos) {
        if (mc.player == null) return false;
        return isPlaceable(pos, mc.player.getEyePos());
    }

    private boolean isPlaceable(BlockPos pos, Vec3d eye) {
        if (mc.world == null || mc.player == null) return false;

        BreakIndicators breakIndicators = Modules.get().get(BreakIndicators.class);
        if (breakIndicators != null && breakIndicators.isInstant(pos)) return false;

        // ★ 改用 AABB 最近点距离（原版语义）
        if (SurroundUtils.isWithinReach(eye, pos, interactRange.get())) return false;

        BlockState state = mc.world.getBlockState(pos);
        if (!state.isReplaceable()) return false;

        Box box = new Box(pos);
        List<Entity> blockingEntities = mc.world.getOtherEntities(mc.player, box, entity ->
            !(entity instanceof ItemEntity) && !(entity instanceof ExperienceOrbEntity)
        );
        return blockingEntities.isEmpty();
    }

    // ==================== 朝向判定 ====================
    private boolean isAimedAt(Vec3d point) {
        if (mc.player == null || point == null) return false;

        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = point.subtract(eye);
        if (dir.lengthSquared() < 1e-6) return false;
        dir = dir.normalize();

        double horiz = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dir.y, horiz));

        float yawDiff = Math.abs(MathHelper.wrapDegrees(targetYaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(targetPitch - mc.player.getPitch());
        return yawDiff < (float) 3.0 && pitchDiff < (float) 3.0;
    }

    // ==================== 物品查找 ====================
    private FindItemResult findSurroundBlock() {
        for (Item item : surroundBlocks.get()) {
            FindItemResult result = InvUtils.findInHotbar(item);
            if (result.found()) return result;
        }
        return null;
    }
}
