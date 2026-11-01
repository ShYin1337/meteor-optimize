/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.EntityPosition;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.network.packet.s2c.play.PositionFlag;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

public class SmoothCamera extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> tpsSync = sgGeneral.add(new BoolSetting.Builder()
        .name("tps-sync")
        .description("Show the position the server currently believes you are at (client position delayed by half the round-trip time). When off, uses classic EMA smoothing against the live client position.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> maxLag = sgGeneral.add(new IntSetting.Builder()
        .name("max-lag")
        .description("If no new position packet has been sent for this long, fall back to live client position via EMA.")
        .defaultValue(500)
        .min(50)
        .sliderRange(50, 2000)
        .visible(tpsSync::get)
        .build()
    );

    private final Setting<Double> smoothness = sgGeneral.add(new DoubleSetting.Builder()
        .name("smoothness")
        .description("EMA smoothing factor (used when tps-sync is off, or as fallback).")
        .defaultValue(0.15)
        .range(0.01, 1.0)
        .sliderRange(0.01, 0.5)
        .build()
    );

    private final Deque<TimedPos> timeline = new ArrayDeque<>();
    private Vec3d smoothedPos;
    private boolean firstFrame = true;

    private static final class TimedPos {
        final long time;
        final Vec3d pos;

        TimedPos(long time, Vec3d pos) {
            this.time = time;
            this.pos = pos;
        }
    }

    public SmoothCamera() {
        super(Categories.Render, "smooth-camera", "Smooths camera movement for a cinematic feel.");
    }

    @Override
    public void onActivate() {
        timeline.clear();
        smoothedPos = null;
        firstFrame = true;
    }

    @Override
    public void onDeactivate() {
        timeline.clear();
        smoothedPos = null;
    }

    // ------------------------------------------------------------------
    //  Timeline recording
    // ------------------------------------------------------------------

    /**
     * Every tick the client sends one PlayerMoveC2SPacket. The server receives
     * that packet roughly RTT/2 later, so from the server's point of view the
     * player is at that position at (localSendTime + rtt/2).
     * Recording (sendTime + rtt/2, position) lets us sample "where the server
     * thinks we are right now" by looking up the current local time in this
     * timeline.
     */
    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!tpsSync.get()) return;
        if (!(event.packet instanceof PlayerMoveC2SPacket)) return;
        if (mc.player == null) return;

        long now = System.currentTimeMillis();
        long rtt = getPing();
        long serverViewTime = now + rtt / 2;

        Vec3d pos = mc.player.getCameraPosVec(1.0f);

        timeline.addLast(new TimedPos(serverViewTime, pos));

        // Drop entries older than 2 seconds
        while (!timeline.isEmpty() && serverViewTime - timeline.peekFirst().time > 2000) {
            timeline.removeFirst();
        }
    }

    /**
     * When the server corrects our position, that is a hard reset: the timeline
     * before this moment is no longer accurate relative to the server's view.
     */
    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (!tpsSync.get()) return;
        if (!(event.packet instanceof PlayerPositionLookS2CPacket packet)) return;
        if (mc.player == null) return;

        EntityPosition change = packet.change();
        Set<PositionFlag> relatives = packet.relatives();

        double x = relatives.contains(PositionFlag.X) ? mc.player.getX() + change.position().x : change.position().x;
        double y = relatives.contains(PositionFlag.Y) ? mc.player.getY() + change.position().y : change.position().y;
        double z = relatives.contains(PositionFlag.Z) ? mc.player.getZ() + change.position().z : change.position().z;

        Vec3d corrected = new Vec3d(x, y, z);
        long now = System.currentTimeMillis();

        timeline.clear();
        timeline.addLast(new TimedPos(now, corrected));
    }

    private long getPing() {
        if (mc.getNetworkHandler() == null || mc.player == null) return 0;
        var entry = mc.getNetworkHandler().getPlayerListEntry(mc.player.getUuid());
        return entry == null ? 0 : entry.getLatency();
    }

    // ------------------------------------------------------------------
    //  Called by mixin
    // ------------------------------------------------------------------

    /**
     * Returns the position the camera should be placed at, or null to keep
     * vanilla behavior.
     */
    public Vec3d getTargetCameraPos(float tickDelta) {
        if (mc.player == null) return null;

        Vec3d livePos = mc.player.getCameraPosVec(tickDelta);

        if (!tpsSync.get()) {
            return emaSmooth(livePos);
        }

        Vec3d timelinePos = sampleTimeline(System.currentTimeMillis());
        if (timelinePos == null) {
            // No packet yet, or haven't sent one for too long: fall back to EMA
            return emaSmooth(livePos);
        }

        smoothedPos = timelinePos;
        firstFrame = false;
        return timelinePos;
    }

    /**
     * Samples the timeline at the given local wall-clock time.
     * Returns null when the timeline cannot produce a position (empty, or
     * stale beyond maxLag).
     */
    private Vec3d sampleTimeline(long now) {
        if (timeline.isEmpty()) return null;

        TimedPos[] arr = timeline.toArray(new TimedPos[0]);

        if (arr.length == 1) {
            // Only the initial correction packet so far: hold that position
            return arr[0].pos;
        }

        // Inside a [a, b] interval -> lerp
        for (int i = 0; i < arr.length - 1; i++) {
            TimedPos a = arr[i];
            TimedPos b = arr[i + 1];

            if (now >= a.time && now < b.time) {
                long span = b.time - a.time;
                if (span <= 0) return b.pos;
                double p = (double) (now - a.time) / span;
                return a.pos.lerp(b.pos, p);
            }
        }

        // Older than the first entry -> use the earliest
        if (now < arr[0].time) {
            return arr[0].pos;
        }

        // Newer than the last entry -> stale check
        TimedPos last = arr[arr.length - 1];
        if (now - last.time > maxLag.get()) {
            return null;
        }

        return last.pos;
    }

    private Vec3d emaSmooth(Vec3d target) {
        if (firstFrame || smoothedPos == null) {
            firstFrame = false;
            smoothedPos = target;
            return target;
        }
        smoothedPos = smoothedPos.lerp(target, smoothness.get());
        return smoothedPos;
    }

    @Override
    public String getInfoString() {
        return tpsSync.get() ? "SRV" : "EMA";
    }
}
