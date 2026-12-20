/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;

public class XCarry extends Module {
    public XCarry() {
        super(Categories.Misc, "XCarry", "Allows you to store four extra item stacks in your crafting grid.");
    }

    // XCarry

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (!(event.packet instanceof CloseHandledScreenC2SPacket packet)) return;

        if (packet.getSyncId() == mc.player.playerScreenHandler.syncId) {
            // 只有合成栏（2x2 合成格，索引 1-4）里有物品时才取消关闭包
            if (hasCraftingItems()) {
                event.cancel();
            }
        }
    }

    /**
     * 检查玩家 2x2 合成栏里是否有物品。
     * PlayerScreenHandler 槽位：0 = 合成结果, 1-4 = 合成格, 5-8 = 盔甲, 9-35 = 背包, 36-44 = 快捷栏, 45 = 副手
     */
    private boolean hasCraftingItems() {
        for (int i = 1; i <= 4; i++) {
            if (!mc.player.playerScreenHandler.getSlot(i).getStack().isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
