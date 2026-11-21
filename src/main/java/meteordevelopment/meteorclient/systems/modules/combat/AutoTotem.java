/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.elements.StealthNotificationHud;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.SlotUtils;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AutoTotem extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgMainHand = settings.createGroup("Main Hand");
    private final SettingGroup sgMace = settings.createGroup("Mace Warning");
    private final SettingGroup sgAFK = settings.createGroup("AFK Protection");

    // ---- 副手相关设置 ----
    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Determines when to hold a totem.")
        .defaultValue(Mode.Smart)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("The ticks between slot movements.")
        .defaultValue(3)
        .min(0)
        .sliderMax(10)
        .build()
    );

    private final Setting<Integer> health = sgGeneral.add(new IntSetting.Builder()
        .name("health")
        .description("The health to hold a totem at.")
        .defaultValue(10)
        .range(0, 36)
        .sliderMax(36)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> elytra = sgGeneral.add(new BoolSetting.Builder()
        .name("elytra")
        .description("Will always hold a totem when flying with elytra.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> fall = sgGeneral.add(new BoolSetting.Builder()
        .name("fall")
        .description("Will hold a totem when fall damage could kill you.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> explosion = sgGeneral.add(new BoolSetting.Builder()
        .name("explosion")
        .description("Will hold a totem when explosion damage could kill you.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Integer> swapDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-delay")
        .description("Delay in ticks after opening inventory/container before swapping (Vanilla mode).")
        .defaultValue(3)
        .min(0)
        .max(10)
        .sliderMax(10)
        .visible(() -> mode.get() == Mode.Vanilla)
        .build()
    );

    private final Setting<List<Item>> offhandExempt = sgGeneral.add(new ItemListSetting.Builder()
        .name("offhand-exempt")
        .description("Vanilla mode will not move a totem to the offhand while the offhand holds one of these items.")
        .defaultValue(Items.SHIELD, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE)
        .visible(() -> mode.get() == Mode.Vanilla)
        .build()
    );

    // ---- 主手图腾相关设置 ----
    private final Setting<Boolean> mainHandEnable = sgMainHand.add(new BoolSetting.Builder()
        .name("enable")
        .description("Enable main-hand totem features (refill + lock).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> mainHandSlot = sgMainHand.add(new IntSetting.Builder()
        .name("slot")
        .description("Hotbar slot (1-9) to place the main-hand totem.")
        .defaultValue(1)
        .range(1, 9)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<Integer> mainHandMinHealth = sgMainHand.add(new IntSetting.Builder()
        .name("min-health")
        .description("Health threshold to switch to main-hand totem slot.")
        .defaultValue(8)
        .min(0)
        .max(36)
        .sliderMax(36)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<MainHandLockMode> mainHandLockMode = sgMainHand.add(new EnumSetting.Builder<MainHandLockMode>()
        .name("lock-mode")
        .description("How to lock the main hand to the totem slot when health is low.")
        .defaultValue(MainHandLockMode.Once)
        .visible(mainHandEnable::get)
        .build()
    );

    private final Setting<Boolean> mainHandPauseOnUse = sgMainHand.add(new BoolSetting.Builder()
        .name("pause-on-use")
        .description("Pause main-hand locking while using an item (eating, blocking, etc.).")
        .defaultValue(true)
        .visible(mainHandEnable::get)
        .build()
    );

    // ---- 重锤预警相关设置 ----
    private final Setting<Boolean> maceAlert = sgMace.add(new BoolSetting.Builder()
        .name("mace-alert")
        .description("Send a HUD notification and play a sound when someone is about to smash you with a mace.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> maceSwitch = sgMace.add(new BoolSetting.Builder()
        .name("mace-switch")
        .description("Force lock a totem (or switch to main hand) when a mace threat is detected.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> maceDistance = sgMace.add(new DoubleSetting.Builder()
        .name("mace-distance")
        .description("Maximum distance to check for mace threats.")
        .defaultValue(16.0)
        .min(3.0)
        .sliderRange(3.0, 20.0)
        .build()
    );

    private final Setting<Double> maceThreatRadius = sgMace.add(new DoubleSetting.Builder()
        .name("threat-radius")
        .description("Radius around you to check if the mace attacker's crosshair intersects.")
        .defaultValue(3.0)
        .min(1.0)
        .sliderRange(1.0, 10.0)
        .build()
    );

    private final Setting<Double> minApproachSpeed = sgMace.add(new DoubleSetting.Builder()
        .name("min-approach-speed")
        .description("Minimum distance the attacker must close per tick to count as a threat.")
        .defaultValue(0.3)
        .min(0.01)
        .sliderRange(0.01, 0.5)
        .build()
    );

    // ★ 调试开关
    private final Setting<Boolean> debugMace = sgMace.add(new BoolSetting.Builder()
        .name("debug")
        .description("Shows detailed mace detection info on the HUD (one persistent line below all notifications).")
        .defaultValue(false)
        .build()
    );

    // ---- AFK 防护设置 ----
    private final Setting<Boolean> afkProtection = sgAFK.add(new BoolSetting.Builder()
        .name("afk-protection")
        .description("Alerts you when you take heavy damage while AFK.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> afkTimeout = sgAFK.add(new IntSetting.Builder()
        .name("afk-timeout-ms")
        .description("Time in milliseconds without moving to be considered AFK.")
        .defaultValue(3000)
        .min(1000)
        .sliderRange(1000, 10000)
        .visible(afkProtection::get)
        .build()
    );

    private final Setting<Double> afkMinDamage = sgAFK.add(new DoubleSetting.Builder()
        .name("min-damage")
        .description("Minimum health lost in a single hit to trigger the alert while AFK.")
        .defaultValue(5.0)
        .min(1.0)
        .sliderRange(1.0, 20.0)
        .visible(afkProtection::get)
        .build()
    );

    // ---- 内部状态 ----
    public boolean locked;
    private int totems, ticks;
    private boolean screenOpenLastTick;
    private boolean processedScreen;
    private int openScreenDelay;

    // 主手状态
    private boolean mainHandNeedsRefill = false;
    private boolean mainHandLockOnce = false;

    // 图腾状态追踪
    private boolean prevMainHandHadTotem = false;
    private boolean prevOffHandHadTotem = false;

    // totem pop 追踪
    private int tickCounter = 0;
    private int lastTotemPopTick = -1;
    private static final int TOTEM_POP_WINDOW = 3;

    // 重锤预警状态
    private final Map<UUID, Double> lastMaceDistances = new HashMap<>();
    private long lastMaceAlertTime = 0;

    // AFK 与伤害状态
    private long lastMoveTime = 0;
    private float lastHealth = 0;
    private String lastAttackerName = "Unknown";
    private long lastAttackTime = 0;

    // Debug HUD key
    private static final String DEBUG_KEY = "auto-totem-mace";

    public AutoTotem() {
        super(Categories.Combat, "auto-totem", "Automatically equips a totem in your offhand and optionally main hand.");
    }

    @Override
    public void onActivate() {
        screenOpenLastTick = false;
        processedScreen = false;
        openScreenDelay = 0;
        mainHandNeedsRefill = false;
        mainHandLockOnce = false;
        tickCounter = 0;
        lastTotemPopTick = -1;
        lastMaceDistances.clear();
        lastMaceAlertTime = 0;

        StealthNotificationHud.clearDebugText(DEBUG_KEY);

        if (mc.player != null) {
            lastMoveTime = System.currentTimeMillis();
            lastHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount();
            lastAttackerName = "Unknown";
            lastAttackTime = 0;

            if (mainHandEnable.get()) {
                int targetSlot = mainHandSlot.get() - 1;
                prevMainHandHadTotem = mc.player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;
            } else {
                prevMainHandHadTotem = false;
            }
            prevOffHandHadTotem = mc.player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING;
        } else {
            prevMainHandHadTotem = false;
            prevOffHandHadTotem = false;
        }
    }

    @Override
    public void onDeactivate() {
        mainHandNeedsRefill = false;
        mainHandLockOnce = false;
        lastMaceDistances.clear();
        StealthNotificationHud.clearDebugText(DEBUG_KEY);
        resetHotbarKeys();
    }

    private void resetHotbarKeys() {
        if (mc.options != null) {
            for (int i = 0; i < 9; i++) {
                mc.options.hotbarKeys[i].setPressed(false);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        tickCounter++;

        handleAFKAndDamage();
        detectTotemConsumption();
        checkMaceThreat();

        FindItemResult allResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
        totems = allResult.count();

        if (totems <= 0) {
            locked = false;
        }

        if (mode.get() != Mode.Vanilla) {
            if (ticks >= delay.get()) {
                boolean low = mc.player.getHealth() + mc.player.getAbsorptionAmount() - PlayerUtils.possibleHealthReductions(explosion.get(), fall.get()) <= health.get();
                boolean ely = elytra.get() && mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA && mc.player.isGliding();

                locked = mode.get() == Mode.Strict || (mode.get() == Mode.Smart && (low || ely));

                if (locked && mc.player.getOffHandStack().getItem() != Items.TOTEM_OF_UNDYING) {
                    FindItemResult smartResult = InvUtils.find(Items.TOTEM_OF_UNDYING);
                    if (smartResult.found()) {
                        InvUtils.move().from(smartResult.slot()).toOffhand();
                    }
                }

                ticks = 0;
            } else {
                ticks++;
            }
        } else {
            boolean screenOpen = mc.currentScreen != null;

            if (screenOpen && !screenOpenLastTick) {
                openScreenDelay = swapDelay.get();
                processedScreen = false;
            }

            if (openScreenDelay > 0) {
                openScreenDelay--;
            }

            if (screenOpen && openScreenDelay == 0 && !processedScreen && ticks >= delay.get()) {
                boolean swapped = false;
                boolean isContainer = mc.currentScreen instanceof HandledScreen && !(mc.currentScreen instanceof InventoryScreen);
                boolean isInventory = mc.currentScreen instanceof InventoryScreen;

                ItemStack offhandStack = mc.player.getOffHandStack();
                boolean offhandExempted = offhandExempt.get().contains(offhandStack.getItem());

                if (!offhandExempted && offhandStack.getItem() != Items.TOTEM_OF_UNDYING) {
                    var interactionManager = mc.interactionManager;

                    if (interactionManager != null && isContainer) {
                        HandledScreen<?> screen = (HandledScreen<?>) mc.currentScreen;
                        ScreenHandler handler = screen.getScreenHandler();
                        int totalSlots = handler.slots.size();
                        int containerSlotCount = totalSlots - 37;

                        for (int i = 0; i < containerSlotCount; i++) {
                            ItemStack stack = handler.getSlot(i).getStack();
                            if (stack.getItem() == Items.TOTEM_OF_UNDYING) {
                                interactionManager.clickSlot(
                                    handler.syncId,
                                    i,
                                    40,
                                    SlotActionType.SWAP,
                                    mc.player
                                );
                                swapped = true;
                                break;
                            }
                        }

                        if (!swapped) {
                            FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                            if (result.found() && result.slot() != SlotUtils.OFFHAND) {
                                InvUtils.quickSwap().from(result.slot()).toOffhand();
                                swapped = true;
                            }
                        }
                    } else if (isInventory) {
                        FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                        if (result.found() && result.slot() != SlotUtils.OFFHAND) {
                            InvUtils.quickSwap().from(result.slot()).toOffhand();
                            swapped = true;
                        }
                    }
                }

                if (swapped) {
                    processedScreen = true;
                    ticks = 0;
                }
            }

            if (!screenOpen) {
                processedScreen = false;
                openScreenDelay = 0;
            }
            screenOpenLastTick = screenOpen;
            ticks++;
        }

        if (mainHandEnable.get() && mainHandNeedsRefill && mc.currentScreen instanceof HandledScreen) {
            int targetSlot = mainHandSlot.get() - 1;
            ItemStack mainStack = mc.player.getInventory().getStack(targetSlot);

            if (mainStack.getItem() != Items.TOTEM_OF_UNDYING) {
                FindItemResult result = InvUtils.find(itemStack -> itemStack.getItem() == Items.TOTEM_OF_UNDYING, 9, 35);
                if (result.found() && result.slot() != targetSlot) {
                    InvUtils.quickSwap().from(result.slot()).to(targetSlot);
                }
            }

            mainHandNeedsRefill = false;
        }

        if (mainHandEnable.get()) {
            int targetSlot = mainHandSlot.get() - 1;
            float currentHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount();
            int threshold = mainHandMinHealth.get();
            boolean healthLow = currentHealth <= threshold;

            boolean isUsingItem = mainHandPauseOnUse.get() && mc.player.isUsingItem();
            boolean hasTotem = mc.player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;

            boolean canLock = healthLow && !isUsingItem && hasTotem;

            if (!canLock) {
                mainHandLockOnce = false;
            } else {
                switch (mainHandLockMode.get()) {
                    case Continuous -> {
                        if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                            mc.player.getInventory().setSelectedSlot(targetSlot);
                        }
                        for (int i = 0; i < 9; i++) {
                            mc.options.hotbarKeys[i].setPressed(false);
                        }
                    }
                    case Once -> {
                        if (!mainHandLockOnce) {
                            if (mc.player.getInventory().getSelectedSlot() != targetSlot) {
                                mc.player.getInventory().setSelectedSlot(targetSlot);
                            }
                            mainHandLockOnce = true;
                        }
                    }
                    case Disabled -> mainHandLockOnce = false;
                }
            }
        }
    }

    private void handleAFKAndDamage() {
        if (!afkProtection.get() || mc.player == null || mc.options == null) return;

        long now = System.currentTimeMillis();

        boolean isMoving = mc.options.forwardKey.isPressed() ||
            mc.options.backKey.isPressed() ||
            mc.options.leftKey.isPressed() ||
            mc.options.rightKey.isPressed() ||
            mc.options.jumpKey.isPressed() ||
            mc.options.sneakKey.isPressed();

        if (isMoving) {
            lastMoveTime = now;
        }

        boolean isAfk = (now - lastMoveTime) >= afkTimeout.get();

        float currentHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount();
        float healthDrop = lastHealth - currentHealth;
        lastHealth = currentHealth;

        if (isAfk && healthDrop >= afkMinDamage.get()) {
            if (now - lastAttackTime < 1000) {
                ChatUtils.sendNotification(Text.literal("[!] AFK Hit by ").formatted(Formatting.GRAY)
                    .append(Text.literal(lastAttackerName).formatted(Formatting.RED))
                    .append(Text.literal(" (-" + String.format("%.1f", healthDrop) + " HP)").formatted(Formatting.YELLOW)));
            } else {
                ChatUtils.sendNotification(Text.literal("[!] AFK Damage taken: ").formatted(Formatting.GRAY)
                    .append(Text.literal(String.format("%.1f", healthDrop) + " HP").formatted(Formatting.RED)));
            }
            MeteorClient.playSound(MeteorClient.SOUND_WARNING, 1.0f);
            lastMoveTime = now;
        }
    }

    private void checkMaceThreat() {
        if (!maceAlert.get() && !maceSwitch.get() && !debugMace.get()) return;
        if (mc.world == null || mc.player == null) return;

        boolean threatDetected = false;
        PlayerEntity threatPlayer = null;
        double maxDist = maceDistance.get();
        double threatRadiusSq = maceThreatRadius.get() * maceThreatRadius.get();
        double minDelta = minApproachSpeed.get();

        MutableText bestDebugText = null;
        double bestDebugDist = Double.MAX_VALUE;

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player || !player.isAlive()) continue;

            double distSq = player.squaredDistanceTo(mc.player);
            if (distSq > maxDist * maxDist) {
                lastMaceDistances.remove(player.getUuid());
                continue;
            }

            double currentDist = Math.sqrt(distSq);
            double yVelocity = player.getVelocity().y;
            double lastDist = lastMaceDistances.getOrDefault(player.getUuid(), currentDist);
            lastMaceDistances.put(player.getUuid(), currentDist);
            double approach = lastDist - currentDist;

            Vec3d eyePos = player.getEyePos();
            Vec3d lookVec = player.getRotationVec(1.0f);
            Vec3d selfCenter = mc.player.getEntityPos().add(0, mc.player.getHeight() / 2.0, 0);

            Vec3d toSelfCenter = selfCenter.subtract(eyePos);
            double projection = toSelfCenter.dotProduct(lookVec);

            double distToRaySq = 999.0;
            if (projection > 0) {
                Vec3d closestPointOnRay = eyePos.add(lookVec.multiply(projection));
                distToRaySq = selfCenter.squaredDistanceTo(closestPointOnRay);
            }

            // ---- debug 文本：取最近的候选 ----
            if (debugMace.get() && currentDist < bestDebugDist) {
                bestDebugDist = currentDist;
                String aimStr = distToRaySq <= threatRadiusSq ? "§aYes"
                    : (projection <= 0 ? "§cBehind" : "§cNo");
                bestDebugText = Text.literal("§7[Mace] §e")
                    .append(player.getName())
                    .append(Text.literal(String.format(
                        " §7| Dist §f%.1f §7| YV §f%.2f §7| Appr §f%.2f §7| Aim %s",
                        currentDist, yVelocity, approach, aimStr)));
            }

            // ---- 威胁判断 ----
            if (yVelocity >= 0) continue;               // 必须正在下落
            if (approach < minDelta) continue;          // 必须持续靠近
            if (projection > 0 && distToRaySq <= threatRadiusSq) {
                threatDetected = true;
                threatPlayer = player;
                break;
            }
        }

        // 写入/清除持久 debug 行
        if (debugMace.get()) {
            if (bestDebugText == null) {
                bestDebugText = Text.literal("§7[Mace] §8No player in range");
            }
            StealthNotificationHud.setDebugText(DEBUG_KEY, bestDebugText);
        } else {
            StealthNotificationHud.clearDebugText(DEBUG_KEY);
        }

        if (threatDetected && threatPlayer != null) {
            long now = System.currentTimeMillis();
            if (now - lastMaceAlertTime > 1500) {
                lastMaceAlertTime = now;

                if (maceAlert.get()) {
                    ChatUtils.sendNotification(Text.literal("[!] Mace Threat: ").formatted(Formatting.GRAY)
                        .append(Text.literal(threatPlayer.getName().getString()).formatted(Formatting.RED)));
                    MeteorClient.playSound(MeteorClient.SOUND_WARNING, 1.0f);
                }

                if (maceSwitch.get()) {
                    locked = true;
                    if (mainHandEnable.get()) {
                        mainHandLockOnce = false;
                    }
                }
            }
        }
    }

    private void detectTotemConsumption() {
        if (mc.player == null) return;

        PlayerEntity player = mc.player;
        int targetSlot = mainHandSlot.get() - 1;

        boolean currentMainHadTotem = mainHandEnable.get()
            && player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING;

        boolean currentOffHadTotem = player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING;

        boolean recentTotemPop = lastTotemPopTick >= 0
            && (tickCounter - lastTotemPopTick) <= TOTEM_POP_WINDOW;

        if (mainHandEnable.get() && prevMainHandHadTotem && !currentMainHadTotem && recentTotemPop) {
            mainHandNeedsRefill = true;
            mainHandLockOnce = false;
        }

        if (prevOffHandHadTotem
            && !currentOffHadTotem
            && mode.get() == Mode.Vanilla
            && mainHandEnable.get()
            && player.getInventory().getStack(targetSlot).getItem() == Items.TOTEM_OF_UNDYING) {
            player.getInventory().setSelectedSlot(targetSlot);
        }

        prevMainHandHadTotem = currentMainHadTotem;
        prevOffHandHadTotem = currentOffHadTotem;
    }

    @EventHandler(priority = EventPriority.HIGH)
    private void onReceivePacket(PacketEvent.Receive event) {
        if (event.packet instanceof EntityDamageS2CPacket p) {
            if (mc.world != null && mc.player != null && p.entityId() == mc.player.getId()) {
                int causeId = p.sourceCauseId();
                if (causeId != 0) {
                    Entity attacker = mc.world.getEntityById(causeId);
                    if (attacker != null) {
                        lastAttackerName = attacker.getName().getString();
                        lastAttackTime = System.currentTimeMillis();
                    }
                } else {
                    lastAttackerName = "Environment";
                    lastAttackTime = System.currentTimeMillis();
                }
            }
        }

        if (!(event.packet instanceof EntityStatusS2CPacket p)) return;
        if (p.getStatus() != EntityStatuses.USE_TOTEM_OF_UNDYING) return;

        Entity entity = p.getEntity(mc.world);
        if (entity == null || !entity.equals(mc.player)) return;

        lastTotemPopTick = tickCounter;
        ticks = 0;
    }

    public boolean isLocked() {
        return isActive() && locked;
    }

    @Override
    public String getInfoString() {
        return String.valueOf(totems);
    }

    public enum Mode {
        Smart,
        Strict,
        Vanilla
    }

    public enum MainHandLockMode {
        Continuous,
        Once,
        Disabled
    }
}
