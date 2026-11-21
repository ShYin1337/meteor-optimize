/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixininterface.IMinecraftClient;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

public class AnchorAura extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTiming = settings.createGroup("Timing");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // 通用
    private final Setting<Double> interactRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("interact-range").description("Maximum distance to interact with blocks.").defaultValue(4.5).min(1).sliderMax(6).build()
    );
    private final Setting<Boolean> swapback = sgGeneral.add(new BoolSetting.Builder()
        .name("swapback").description("Swap back to original slot after each action.").defaultValue(true).build()
    );

    // 时机
    private final Setting<Integer> placeDelay = sgTiming.add(new IntSetting.Builder()
        .name("place-delay").description("Cooldown after placing an anchor (ticks). 0 = every tick.").defaultValue(0).range(0, 20).build()
    );
    private final Setting<Integer> chargeDelay = sgTiming.add(new IntSetting.Builder()
        .name("charge-delay").description("Cooldown after charging an anchor (ticks). 0 = every tick.").defaultValue(0).range(0, 20).build()
    );
    private final Setting<Integer> breakDelay = sgTiming.add(new IntSetting.Builder()
        .name("break-delay").description("Cooldown after exploding an anchor (ticks). 0 = every tick.").defaultValue(0).range(0, 40).build()
    );
    private final Setting<Integer> pressDuration = sgTiming.add(new IntSetting.Builder()
        .name("press-duration").description("How long to hold the swapped slot before returning (ticks). 1 = instant swap. This controls the swap-back timing, not how long the key is pressed.").defaultValue(1).range(1, 20).build()
    );

    // 渲染
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder().name("render").defaultValue(true).build());
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>().name("shape-mode").defaultValue(ShapeMode.Both).visible(render::get).build());
    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder().name("side-color").defaultValue(new SettingColor(15, 255, 211, 41)).visible(() -> render.get() && shapeMode.get().sides()).build());
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder().name("line-color").defaultValue(new SettingColor(15, 255, 211)).visible(() -> render.get() && shapeMode.get().lines()).build());

    private enum State { IDLE, HOLDING, COOLDOWN }

    private State state = State.IDLE;
    private int pressTimer, cooldownTimer;
    private int prevSlot = -1;
    private boolean needSwapBack;
    private BlockPos renderPos;

    public AnchorAura() {
        super(Categories.Combat, "anchor-aura", "Places, charges and explodes Respawn Anchors under your crosshair.");
    }

    @Override
    public void onActivate() { reset(); }

    @Override
    public void onDeactivate() {
        if (swapback.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        reset();
    }

    private void reset() {
        state = State.IDLE;
        pressTimer = cooldownTimer = 0;
        prevSlot = -1;
        needSwapBack = false;
        renderPos = null;
    }

    // ═══════════════════════════════════════════════════════
    // Pre：检测准星 → 切槽 → meteor$rightClick() 触发 doItemUse
    // ═══════════════════════════════════════════════════════
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.world == null || mc.player == null) return;

        if (mc.world.getRegistryKey() == World.NETHER) {
            error("Cannot use anchors in the Nether, disabling.");
            toggle();
            return;
        }

        if (state == State.COOLDOWN) {
            if (--cooldownTimer <= 0) state = State.IDLE;
            return;
        }
        if (state == State.HOLDING) return;
        if (mc.currentScreen != null) return;

        if (!(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            renderPos = null;
            return;
        }

        BlockPos pos = hit.getBlockPos();
        if (mc.player.getEyePos().distanceTo(hit.getPos()) > interactRange.get()) {
            renderPos = null;
            return;
        }

        BlockState blockState = mc.world.getBlockState(pos);

        int targetSlot;
        int delay;

        if (blockState.getBlock() == Blocks.RESPAWN_ANCHOR) {
            int charges = blockState.get(Properties.CHARGES);
            if (charges == 0) {
                FindItemResult glow = InvUtils.findInHotbar(Items.GLOWSTONE);
                if (!glow.found()) { renderPos = pos; return; }
                targetSlot = glow.slot();
                delay = chargeDelay.get();
            } else {
                targetSlot = findNonGlowstoneSlot();
                if (targetSlot == -1) { renderPos = pos; return; }
                delay = breakDelay.get();
            }
        } else {
            BlockPos placePos = pos.offset(hit.getSide());
            BlockState placeState = mc.world.getBlockState(placePos);
            if (!placeState.isReplaceable()) { renderPos = pos; return; }
            if (!mc.world.getOtherEntities(null, new Box(placePos)).isEmpty()) { renderPos = pos; return; }

            FindItemResult anchor = InvUtils.findInHotbar(Items.RESPAWN_ANCHOR);
            if (!anchor.found()) { renderPos = pos; return; }
            targetSlot = anchor.slot();
            delay = placeDelay.get();
        }

        if (targetSlot < 0 || targetSlot > 8) return;

        renderPos = pos;

        // 切槽
        prevSlot = mc.player.getInventory().getSelectedSlot();
        needSwapBack = prevSlot != targetSlot;
        if (needSwapBack) mc.player.getInventory().setSelectedSlot(targetSlot);

        // ★ 核心：调用 meteor$rightClick()，Pre 事件后 Meteor 会立刻执行 doItemUse()
        // 此时手持物品已是 targetSlot，doItemUse 用新槽位发包，绕过 handleInputEvents 的 cooldown
        ((IMinecraftClient) mc).meteor$rightClick();

        pressTimer = pressDuration.get();
        cooldownTimer = delay;
        state = State.HOLDING;
    }

    // ═══════════════════════════════════════════════════════
    // Post：tick 末尾（handleInputEvents 之后）切回原槽位
    // ═══════════════════════════════════════════════════════
    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (state != State.HOLDING) return;

        if (--pressTimer > 0) return;

        if (swapback.get() && needSwapBack && prevSlot >= 0 && mc.player != null) {
            mc.player.getInventory().setSelectedSlot(prevSlot);
        }
        needSwapBack = false;
        prevSlot = -1;
        state = cooldownTimer > 0 ? State.COOLDOWN : State.IDLE;
    }

    private int findNonGlowstoneSlot() {
        if (mc.player == null) return -1;

        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).getItem() == Items.TOTEM_OF_UNDYING) return i;
        }
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).getItem() == Items.RESPAWN_ANCHOR) return i;
        }
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).getItem() != Items.GLOWSTONE) return i;
        }
        return -1;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get() || renderPos == null) return;
        event.renderer.box(renderPos, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
    }
}
