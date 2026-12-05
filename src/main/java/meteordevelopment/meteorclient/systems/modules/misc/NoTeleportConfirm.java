package meteordevelopment.meteorclient.systems.modules.misc;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.network.packet.c2s.play.TeleportConfirmC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerRespawnS2CPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

public class NoTeleportConfirm extends Module {

    private boolean pendingDimensionCancel = false;
    // 传送落点处的碰撞箱快照，null 表示当前没有要渲染的框
    private Box frozenBox = null;

    public NoTeleportConfirm() {
        super(Categories.Misc, "no-teleport-confirm", "TeleportConfirmC2SPacket");
    }

    @Override
    public void onActivate() {
        pendingDimensionCancel = false;
        frozenBox = null;
    }

    @Override
    public void onDeactivate() {
        pendingDimensionCancel = false;
        frozenBox = null;
    }

    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (event.packet instanceof PlayerRespawnS2CPacket respawn) {
            if (mc.world == null) return;

            RegistryKey<World> newDimension = respawn.commonPlayerSpawnInfo().dimension();
            if (!newDimension.equals(mc.world.getRegistryKey())) {
                pendingDimensionCancel = true;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onSend(PacketEvent.Send event) {
        if (event.packet instanceof TeleportConfirmC2SPacket) {
            if (pendingDimensionCancel) {
                pendingDimensionCancel = false;

                // 关键：在此刻把传送落点的包围盒固定下来
                if (mc.player != null) {
                    frozenBox = mc.player.getBoundingBox();
                }

                event.cancel();
            }
        }
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (frozenBox == null) return;

        event.renderer.box(
            frozenBox,
            new Color(255, 0, 0, 80),
            new Color(255, 0, 0, 220),
            ShapeMode.Both,
            0
        );
    }
}
