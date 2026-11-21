package meteordevelopment.meteorclient.utils.world;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.orbit.EventHandler;

/**
 * 全局单例：统计每 tick 的发包数和收包数。
 * HUD 和 Starscript 都从这里读。
 */
public class PacketRateTracker {
    public static final PacketRateTracker INSTANCE = new PacketRateTracker();

    private int sentThisTick     = 0;
    private int receivedThisTick = 0;
    private int sentLastTick     = 0;
    private int receivedLastTick = 0;

    private PacketRateTracker() {}

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(INSTANCE);
    }

    public int getSentThisTick()     { return sentLastTick; }
    public int getReceivedThisTick() { return receivedLastTick; }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        sentThisTick++;
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        receivedThisTick++;
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        sentLastTick     = sentThisTick;
        receivedLastTick = receivedThisTick;
        sentThisTick     = 0;
        receivedThisTick = 0;
    }
}
