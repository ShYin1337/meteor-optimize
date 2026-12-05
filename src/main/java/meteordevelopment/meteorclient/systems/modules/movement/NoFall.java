/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.movement;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.EntityBucketItemAccessor;
import meteordevelopment.meteorclient.mixin.PlayerMoveC2SPacketAccessor;
import meteordevelopment.meteorclient.mixininterface.IPlayerMoveC2SPacket;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.player.Aim;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.fluid.FluidState;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

public class NoFall extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("The way you are saved from fall damage.")
        .defaultValue(Mode.Vanilla)
        .build()
    );

    private final Setting<Integer> rotationSpeed = sgGeneral.add(new IntSetting.Builder()
        .name("Rotation-speed")
        .description("What should we set the rotation speed to?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(3)
        .min(1)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> minFallDistance = sgGeneral.add(new IntSetting.Builder()
        .name("Min-fall-distance")
        .description("How should we set the min execution distance?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(3)
        .min(3)
        .sliderMax(8)
        .build()
    );

    private final Setting<Boolean> onlyLooking = sgGeneral.add(new BoolSetting.Builder()
        .name("Waiting-rotate")
        .description("Should we wait for the rotate to finish turning before performing the operation?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> disabled = sgGeneral.add(new BoolSetting.Builder()
        .name("Disabled")
        .description("Should we close this after finishing the operation?")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Return to the original hotbar slot after the operation.")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> hayBale = sgGeneral.add(new BoolSetting.Builder()
        .name("hay-bale")
        .description("Use a hay bale as a fallback to break your fall (no retrieval).")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> cobweb = sgGeneral.add(new BoolSetting.Builder()
        .name("cobweb")
        .description("Use a cobweb as a fallback to break your fall (no retrieval).")
        .visible(() -> mode.get() == Mode.Vanilla)
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> pauseOnMace = sgGeneral.add(new BoolSetting.Builder()
        .name("pause-on-mace")
        .visible(() -> mode.get() == Mode.Packet)
        .description("Pauses NoFall when using a mace.")
        .defaultValue(true)
        .build()
    );

    // ★ 调试开关
    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Show NoFall state machine and packet mode details on the notification HUD (one persistent line).")
        .defaultValue(false)
        .build()
    );

    // Vanilla 落地水状态机
    private enum VanillaState {
        IDLE,
        AIMING,
        EXECUTING,
        DONE
    }

    private enum MLGType {
        WATER_BUCKET,
        ENTITY_BUCKET,
        BLOCK,
        PASSIVE
    }

    private VanillaState vanillaState = VanillaState.IDLE;
    private float vanillaOriginalYaw;
    private float vanillaOriginalPitch;
    private int vanillaPrevSlot = -1;
    private BlockPos vanillaTargetPos;
    private boolean aimingReady;

    private MLGType mlgType = MLGType.WATER_BUCKET;
    private Item mlgItem = Items.WATER_BUCKET;
    private int mlgSlot = -1;

    private static final double AIM_DISTANCE = 8.0;
    private static final double CLICK_DISTANCE = 4.5;
    private static final int WATER_SEARCH_RADIUS = 5;

    // ---- Debug HUD ----
    private static final String DEBUG_KEY = "no-fall";
    private boolean wasDebugOn = false;
    // Packet 模式：最近一次改包 / 跳过原因
    private String debugPacketLast = "-";
    private long debugPacketLastTime = 0;
    // Vanilla 模式：最近一次状态迁移原因
    private String debugVanillaNote = "";

    public NoFall() {
        super(Categories.Movement, "no-fall", "Attempts to prevent you from taking fall damage.");
    }

    @Override
    public void onActivate() {
        if (mode.get() == Mode.Packet && PathManagers.get() != null && PathManagers.get().getSettings() != null) {
            PathManagers.get().getSettings().getNoFall().set(true);
        }
        vanillaState = VanillaState.IDLE;
        vanillaTargetPos = null;
        aimingReady = false;
        vanillaPrevSlot = -1;
        mlgType = MLGType.WATER_BUCKET;
        mlgItem = Items.WATER_BUCKET;
        mlgSlot = -1;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
        debugPacketLast = "-";
        debugPacketLastTime = 0;
        debugVanillaNote = "";
    }

    @Override
    public void onDeactivate() {
        Aim.stopLooking();
        if (mc.options != null) mc.options.useKey.setPressed(false);

        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        wasDebugOn = false;
    }

    private void safeSetSelectedSlot(int slot) {
        if (mc.player == null) return;
        if (slot < 0 || slot > 8) return;
        mc.player.getInventory().setSelectedSlot(slot);
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (mc.player == null || mc.world == null) return;

        boolean log = debug.get() && event.packet instanceof PlayerMoveC2SPacket;

        if (pauseOnMace.get() && mc.player.getMainHandStack().getItem() instanceof MaceItem) {
            if (log) debugPacketLast = "skip:mace";
            return;
        }
        if (mc.player.getAbilities().creativeMode
            || !(event.packet instanceof PlayerMoveC2SPacket)
            || mode.get() != Mode.Packet
            || ((IPlayerMoveC2SPacket) event.packet).meteor$getTag() == 1337) return;

        if (!Modules.get().isActive(Flight.class)) {
            if (mc.player.isGliding()) {
                if (log) debugPacketLast = "skip:gliding";
                return;
            }
            if (mc.player.getVelocity().y > -0.5) {
                if (log) debugPacketLast = String.format("skip:vy=%.2f", mc.player.getVelocity().y);
                return;
            }
            ((PlayerMoveC2SPacketAccessor) event.packet).meteor$setOnGround(true);
            if (log) { debugPacketLast = "setOnGround(true)"; debugPacketLastTime = System.currentTimeMillis(); }
        } else {
            ((PlayerMoveC2SPacketAccessor) event.packet).meteor$setOnGround(true);
            if (log) { debugPacketLast = "setOnGround(true) [Flight]"; debugPacketLastTime = System.currentTimeMillis(); }
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        try {
            tickInternal();
        } finally {
            updateDebugHud();
        }
    }

    private void tickInternal() {
        if (mc.player == null || mc.world == null || mc.options == null) return;
        if (!Utils.canUpdate()) return;

        if (mc.player.getAbilities().creativeMode) return;
        if (pauseOnMace.get() && mc.player.getMainHandStack().getItem() instanceof MaceItem) return;

        // 落地重置
        if (mc.player.isOnGround() || mc.player.fallDistance <= 0.5f) {
            if (vanillaState == VanillaState.AIMING || vanillaState == VanillaState.DONE ||
                (vanillaState == VanillaState.EXECUTING && mc.player.isOnGround())) {

                if (vanillaState == VanillaState.AIMING
                    && vanillaPrevSlot >= 0
                    && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()
                    && swapBack.get()) {
                    safeSetSelectedSlot(vanillaPrevSlot);
                }
                if (vanillaState != VanillaState.IDLE) debugVanillaNote = "landed -> IDLE";
                vanillaState = VanillaState.IDLE;
                vanillaTargetPos = null;
                aimingReady = false;
                vanillaPrevSlot = -1;
                mlgSlot = -1;
            }
            return;
        }

        // ===================== Vanilla 模式 =====================
        if (mode.get() != Mode.Vanilla) return;
        if (mc.player.getAbilities().flying
            || mc.player.isGliding()
            || EntityUtils.isAboveWater(mc.player)
            || mc.currentScreen != null) return;
        if (mc.player.getVelocity().y >= 0) return;

        long duration = Math.max(1, (11 - rotationSpeed.get()) * 20L);

        // IDLE
        if (vanillaState == VanillaState.IDLE) {
            if (mc.player.fallDistance <= minFallDistance.get()) return;

            Vec3d start = mc.player.getEntityPos();
            Vec3d end = start.subtract(0, 16, 0);
            BlockHitResult hit = mc.world.raycast(new RaycastContext(
                start, end,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                mc.player
            ));

            if (hit.getType() != HitResult.Type.BLOCK) {
                debugVanillaNote = "no ground raycast";
                return;
            }
            double distToGround = start.y - hit.getPos().y;
            if (distToGround <= 0 || distToGround >= AIM_DISTANCE) {
                debugVanillaNote = String.format("distToGround %.1f out of range", distToGround);
                return;
            }

            if (!findMLGItem()) {
                debugVanillaNote = "no fall-break item";
                return;
            }

            vanillaOriginalYaw = mc.player.getYaw();
            vanillaOriginalPitch = mc.player.getPitch();
            vanillaPrevSlot = mc.player.getInventory().getSelectedSlot();
            vanillaTargetPos = hit.getBlockPos().up();

            safeSetSelectedSlot(mlgSlot);

            aimingReady = false;
            Aim.rotate(
                Rotations.getYaw(vanillaTargetPos),
                Rotations.getPitch(vanillaTargetPos),
                80, true, duration,
                () -> aimingReady = true
            );

            debugVanillaNote = "IDLE -> AIMING (" + mlgType.name() + ")";
            vanillaState = VanillaState.AIMING;
        }

        // AIMING
        else if (vanillaState == VanillaState.AIMING) {
            if (mc.player.isOnGround() || mc.player.fallDistance <= 1.5f) {
                if (swapBack.get() && vanillaPrevSlot >= 0
                    && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
                    safeSetSelectedSlot(vanillaPrevSlot);
                }
                debugVanillaNote = "aim aborted -> IDLE";
                vanillaState = VanillaState.IDLE;
                vanillaTargetPos = null;
                aimingReady = false;
                vanillaPrevSlot = -1;
                mlgSlot = -1;
                return;
            }

            if (onlyLooking.get() && !aimingReady) return;

            if (mc.crosshairTarget instanceof BlockHitResult blockHit
                && blockHit.getType() == HitResult.Type.BLOCK) {
                Vec3d eyes = mc.player.getCameraPosVec(1.0F);
                double dist = eyes.distanceTo(blockHit.getPos());
                if (dist <= CLICK_DISTANCE) {
                    debugVanillaNote = "AIMING -> EXECUTING (click)";
                    vanillaState = VanillaState.EXECUTING;

                    mc.options.useKey.setPressed(true);
                    new Thread(() -> {
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        mc.execute(() -> {
                            mc.options.useKey.setPressed(false);
                            attemptRetrieve(duration);
                        });
                    }).start();
                }
            }
        }
    }

    private BlockPos findNearestWater() {
        if (mc.player == null || mc.world == null) return null;

        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos nearest = null;
        double nearestDist = Double.MAX_VALUE;
        Vec3d playerVec = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());

        for (int dx = -WATER_SEARCH_RADIUS; dx <= WATER_SEARCH_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -WATER_SEARCH_RADIUS; dz <= WATER_SEARCH_RADIUS; dz++) {
                    BlockPos pos = playerPos.add(dx, dy, dz);
                    FluidState fluidState = mc.world.getBlockState(pos).getFluidState();
                    // 静水源（含水方块也视为收水源）
                    if (fluidState.getFluid() == Fluids.WATER) {
                        double dist = playerVec.squaredDistanceTo(Vec3d.ofCenter(pos));
                        if (dist < nearestDist) {
                            nearestDist = dist;
                            nearest = pos;
                        }
                    }
                }
            }
        }
        return nearest;
    }

    private void attemptRetrieve(long duration) {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        switch (mlgType) {
            case WATER_BUCKET -> attemptRetrieveWater(duration);
            case ENTITY_BUCKET -> attemptRetrieveEntity(duration);
            case BLOCK -> attemptRetrieveBlock(duration);
            case PASSIVE -> finishRetrieve(duration, "EXECUTING -> DONE (no retrieval)");
        }
    }

    private void finishRetrieve(long duration, String note) {
        if (mc.player == null) return;

        if (swapBack.get() && vanillaPrevSlot >= 0
            && vanillaPrevSlot != mc.player.getInventory().getSelectedSlot()) {
            safeSetSelectedSlot(vanillaPrevSlot);
        }
        Aim.rotate(vanillaOriginalYaw, vanillaOriginalPitch, rotationSpeed.get(), false, duration, null);

        debugVanillaNote = note;
        vanillaState = VanillaState.DONE;
        vanillaTargetPos = null;
        aimingReady = false;
        vanillaPrevSlot = -1;
        mlgSlot = -1;

        if (disabled.get() && isActive()) {
            toggle();
        }
    }

    private void attemptRetrieveWater(long duration) {
        BlockPos currentWater = findNearestWater();

        if (currentWater == null) {
            finishRetrieve(duration, "EXECUTING -> DONE (no water found)");
            return;
        }

        Aim.rotate(
            Rotations.getYaw(currentWater),
            Rotations.getPitch(currentWater),
            80, false, duration,
            () -> {
                if (mc.player == null) return;

                mc.options.useKey.setPressed(true);
                new Thread(() -> {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    mc.execute(() -> {
                        if (mc.player == null) return;
                        mc.options.useKey.setPressed(false);
                        finishRetrieve(duration, "EXECUTING -> DONE");
                    });
                }).start();
            }
        );
    }

    private void attemptRetrieveEntity(long duration) {
        Entity entity = findBucketEntity();

        if (entity == null) {
            finishRetrieve(duration, "EXECUTING -> DONE (no entity found)");
            return;
        }

        // 生物桶放置后已变为空桶，瞄准生物右键即可装回
        Aim.rotate(
            Rotations.getYaw(entity),
            Rotations.getPitch(entity),
            80, false, duration,
            () -> {
                if (mc.player == null) return;

                mc.options.useKey.setPressed(true);
                new Thread(() -> {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    mc.execute(() -> {
                        if (mc.player == null) return;
                        mc.options.useKey.setPressed(false);
                        finishRetrieve(duration, "EXECUTING -> DONE (entity)");
                    });
                }).start();
            }
        );
    }

    private void attemptRetrieveBlock(long duration) {
        BlockPos blockPos = vanillaTargetPos;

        if (blockPos == null) {
            finishRetrieve(duration, "EXECUTING -> DONE (no block pos)");
            return;
        }

        // 瞄准方块后左键破坏（粘液块/蜂蜜块硬度 0，可秒破坏）
        Aim.rotate(
            Rotations.getYaw(blockPos),
            Rotations.getPitch(blockPos),
            80, false, duration,
            () -> {
                if (mc.player == null || mc.interactionManager == null) return;

                mc.interactionManager.attackBlock(blockPos, Direction.UP);
                mc.player.swingHand(Hand.MAIN_HAND);
                finishRetrieve(duration, "EXECUTING -> DONE (block broken)");
            }
        );
    }

    private Entity findBucketEntity() {
        if (mc.player == null || mc.world == null) return null;
        if (!(mlgItem instanceof EntityBucketItem bucketItem)) return null;

        EntityType<?> type = ((EntityBucketItemAccessor) bucketItem).meteor$getEntityType();
        if (type == null) return null;

        Vec3d center = vanillaTargetPos != null ? Vec3d.ofCenter(vanillaTargetPos) : mc.player.getEntityPos();
        Entity nearest = null;
        double nearestDist = Double.MAX_VALUE;

        for (Entity entity : mc.world.getEntities()) {
            if (entity.getType() != type || !entity.isAlive()) continue;
            double dist = entity.getEntityPos().squaredDistanceTo(center);
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = entity;
            }
        }

        return nearest;
    }

    private boolean findMLGItem() {
        if (mc.player == null) return false;

        // 1. 水桶（最优先）
        if (acceptMLG(InvUtils.findInHotbar(Items.WATER_BUCKET), MLGType.WATER_BUCKET, Items.WATER_BUCKET)) return true;

        // 2. 生物桶
        FindItemResult entityBucket = InvUtils.findInHotbar(stack -> stack.getItem() instanceof EntityBucketItem);
        if (entityBucket.found() && isHotbarSlot(entityBucket.slot())) {
            mlgType = MLGType.ENTITY_BUCKET;
            mlgItem = mc.player.getInventory().getStack(entityBucket.slot()).getItem();
            mlgSlot = entityBucket.slot();
            return true;
        }

        // 3. 粘液块
        if (acceptMLG(InvUtils.findInHotbar(Items.SLIME_BLOCK), MLGType.BLOCK, Items.SLIME_BLOCK)) return true;

        // 4. 蜂蜜块
        if (acceptMLG(InvUtils.findInHotbar(Items.HONEY_BLOCK), MLGType.BLOCK, Items.HONEY_BLOCK)) return true;

        // 5. 干草块（可选，不收回）
        if (hayBale.get() && acceptMLG(InvUtils.findInHotbar(Items.HAY_BLOCK), MLGType.PASSIVE, Items.HAY_BLOCK)) return true;

        // 6. 蜘蛛网（可选，不收回）
        if (cobweb.get() && acceptMLG(InvUtils.findInHotbar(Items.COBWEB), MLGType.PASSIVE, Items.COBWEB)) return true;

        return false;
    }

    private boolean isHotbarSlot(int slot) {
        return slot >= 0 && slot <= 8;
    }

    private boolean acceptMLG(FindItemResult result, MLGType type, Item item) {
        if (!result.found() || !isHotbarSlot(result.slot())) return false;
        mlgType = type;
        mlgItem = item;
        mlgSlot = result.slot();
        return true;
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
        if (mc.player == null) return Text.literal("NoFall");

        MutableText t = Text.literal("§7[§bNF§7] ");
        t.append(Text.literal("§f" + mode.get().name()));

        if (mode.get() == Mode.Vanilla) {
            // 状态机状态
            Formatting stateColor = switch (vanillaState) {
                case IDLE      -> Formatting.GRAY;
                case AIMING    -> Formatting.AQUA;
                case EXECUTING -> Formatting.GOLD;
                case DONE      -> Formatting.GREEN;
            };
            t.append(Text.literal(" §7| ").append(Text.literal(vanillaState.name()).formatted(stateColor)));

            // 下落距离 / vy
            t.append(Text.literal(String.format(" §7| FD §f%.2f §7| vy §f%.2f",
                mc.player.fallDistance, mc.player.getVelocity().y)));

            // 目标方块
            if (vanillaTargetPos != null) {
                t.append(Text.literal(String.format(" §7| Tgt §e[%d,%d,%d]",
                    vanillaTargetPos.getX(), vanillaTargetPos.getY(), vanillaTargetPos.getZ())));
            }

            // 瞄准状态
            if (vanillaState == VanillaState.AIMING) {
                String aimColor = aimingReady ? "§a" : "§e";
                t.append(Text.literal(" §7| Aim " + aimColor + (aimingReady ? "ready" : "…")));
            }

            // 槽位
            if (vanillaPrevSlot >= 0) {
                int cur = mc.player.getInventory().getSelectedSlot();
                t.append(Text.literal(" §7| Slot " + vanillaPrevSlot + "->" + cur));
            }

            // 最近迁移 / 跳过原因
            if (!debugVanillaNote.isEmpty()) {
                t.append(Text.literal(" §7| §8" + abbreviate(debugVanillaNote, 40)));
            }
        } else {
            // Packet 模式
            t.append(Text.literal(" §7| vy §f" +
                String.format("%.2f", mc.player.getVelocity().y)));
            t.append(Text.literal(" §7| FD §f" +
                String.format("%.2f", mc.player.fallDistance)));

            if (mc.player.isGliding()) {
                t.append(Text.literal(" §7| §bGLD"));
            }
            if (mc.player.getMainHandStack().getItem() instanceof MaceItem) {
                t.append(Text.literal(" §7| §cMACE"));
            }

            // 最近一次改包 / 跳过
            if (!debugPacketLast.equals("-")) {
                long age = System.currentTimeMillis() - debugPacketLastTime;
                String color = age < 1000 ? "§a" : "§8";
                t.append(Text.literal(" §7| Last " + color + abbreviate(debugPacketLast, 40)));
            }
        }

        return t;
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    public enum Mode {
        Packet,
        Vanilla
    }
}
