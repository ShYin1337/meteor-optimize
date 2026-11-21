/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient;

import meteordevelopment.meteorclient.addons.AddonManager;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.events.game.OpenScreenEvent;
import meteordevelopment.meteorclient.events.meteor.KeyEvent;
import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.gui.GuiThemes;
import meteordevelopment.meteorclient.gui.WidgetScreen;
import meteordevelopment.meteorclient.gui.tabs.Tabs;
import meteordevelopment.meteorclient.systems.Systems;
import meteordevelopment.meteorclient.systems.config.Config;
import meteordevelopment.meteorclient.systems.hud.screens.HudEditorScreen;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.PostInit;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.ReflectInit;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.misc.StealthLogFilter;
import meteordevelopment.meteorclient.utils.misc.Version;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.meteorclient.utils.network.OnlinePlayers;
import meteordevelopment.orbit.EventBus;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import meteordevelopment.orbit.IEventBus;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;

import java.io.File;
import java.lang.invoke.MethodHandles;
import java.util.List;

public class MeteorClient implements ClientModInitializer {
    public static final String MOD_ID = "meteor-client";
    public static final ModMetadata MOD_META;
    public static final String NAME;
    public static final Version VERSION;
    public static final String BUILD_NUMBER;

    public static MeteorClient INSTANCE;
    public static MeteorAddon ADDON;

    public static MinecraftClient mc;
    public static final IEventBus EVENT_BUS = new EventBus();
    public static final File FOLDER = FabricLoader.getInstance().getGameDir().resolve(MOD_ID).toFile();
    public static final Logger LOG;

    // ---- Custom sounds (constructed directly, not registered) ----
    public static final SoundEvent SOUND_CLICK     = SoundEvent.of(Identifier.of(MOD_ID, "click"));
    public static final SoundEvent SOUND_COD       = SoundEvent.of(Identifier.of(MOD_ID, "cod"));
    public static final SoundEvent SOUND_CSS       = SoundEvent.of(Identifier.of(MOD_ID, "css"));
    public static final SoundEvent SOUND_HOVER     = SoundEvent.of(Identifier.of(MOD_ID, "hover"));
    public static final SoundEvent SOUND_ICQ       = SoundEvent.of(Identifier.of(MOD_ID, "icq"));
    public static final SoundEvent SOUND_NEVERLOSE = SoundEvent.of(Identifier.of(MOD_ID, "neverlose"));
    public static final SoundEvent SOUND_RCLICK    = SoundEvent.of(Identifier.of(MOD_ID, "rclick"));
    public static final SoundEvent SOUND_STALKER   = SoundEvent.of(Identifier.of(MOD_ID, "stalker"));
    public static final SoundEvent SOUND_STEAM     = SoundEvent.of(Identifier.of(MOD_ID, "steam"));
    public static final SoundEvent SOUND_TOOLBOX   = SoundEvent.of(Identifier.of(MOD_ID, "toolbox"));
    public static final SoundEvent SOUND_WARNING   = SoundEvent.of(Identifier.of(MOD_ID, "warning"));

    /** All custom sounds. */
    public static final List<SoundEvent> CUSTOM_SOUNDS = List.of(
        SOUND_CLICK, SOUND_COD, SOUND_CSS, SOUND_HOVER, SOUND_ICQ,
        SOUND_NEVERLOSE, SOUND_RCLICK, SOUND_STALKER, SOUND_STEAM,
        SOUND_TOOLBOX, SOUND_WARNING
    );

    static {
        MOD_META = FabricLoader.getInstance().getModContainer(MOD_ID).orElseThrow().getMetadata();

        NAME = MOD_META.getName();
        LOG = LoggerFactory.getLogger(NAME);

        String versionString = MOD_META.getVersion().getFriendlyString();
        if (versionString.contains("-")) versionString = versionString.split("-")[0];

        // When building and running through IntelliJ and not Gradle it doesn't replace the version so just use a dummy
        if (versionString.equals("${version}")) versionString = "0.0.0";

        VERSION = new Version(versionString);
        BUILD_NUMBER = MOD_META.getCustomValue(MeteorClient.MOD_ID + ":build_number").getAsString();
    }

    @Override
    public void onInitializeClient() {
        // ★ 1. 安装日志过滤器（在最早期执行）
        StealthLogFilter.install();

        if (INSTANCE == null) {
            INSTANCE = this;
            return;
        }

        // Global minecraft client accessor
        mc = MinecraftClient.getInstance();

        if (FabricLoader.getInstance().isDevelopmentEnvironment()) {
            // ★ 2. 隐身模式下静默 Mixin 审计
            LOG.info("Force loading mixins");
            MixinEnvironment.getCurrentEnvironment().audit();
        }

        // Pre-load
        if (!FOLDER.exists()) {
            FOLDER.getParentFile().mkdirs();
            FOLDER.mkdir();
        }

        // Register addons
        AddonManager.init();

        // Register event handlers
        AddonManager.ADDONS.forEach(addon -> {
            try {
                EVENT_BUS.registerLambdaFactory(addon.getPackage(), (lookupInMethod, klass) -> (MethodHandles.Lookup) lookupInMethod.invoke(null, klass, MethodHandles.lookup()));
            } catch (AbstractMethodError e) {
                throw new RuntimeException("Addon \"%s\" is too old and cannot be ran.".formatted(addon.name), e);
            }
        });

        // Register init classes
        ReflectInit.registerPackages();

        // Pre init
        ReflectInit.init(PreInit.class);

        // Register module categories
        Categories.init();

        // Load systems
        Systems.init();

        // Subscribe after systems are loaded
        EVENT_BUS.subscribe(this);

        // Initialise addons
        AddonManager.ADDONS.forEach(MeteorAddon::onInitialize);

        // Sort modules after addons have added their own
        Modules.get().sortModules();

        // Load configs
        Systems.load();

        // Post init
        ReflectInit.init(PostInit.class);

        // Save on shutdown
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            OnlinePlayers.leave();
            Systems.save();
            GuiThemes.save();
        }));
    }

    // 彻底移除原版 onTick 中的 KeyBinds 检测，交由下面的 onKey 处理

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press) {
            // 1.21.11 中 event.input 是 KeyInput 对象，用 .key() 获取整数键码
            int keyCode = event.input.key();

            // 判断键盘输入是否与配置中的 GUI 键位匹配
            if (Config.get().openGuiKey.get().getValue() == keyCode) {
                toggleGui();
            }
            // 判断键盘输入是否与配置中的指令键位匹配
            else if (Config.get().openCommandsKey.get().getValue() == keyCode) {
                if (mc.currentScreen == null && mc.getOverlay() == null) {
                    mc.setScreen(new ChatScreen(Config.get().prefix.get(), true));
                }
            }
        }
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Press) {
            // 1.21.11 中 event.click 是 Click 对象，用 .button() 获取整数键码
            int mouseButton = event.click.button();

            // 判断鼠标点击是否与配置中的 GUI 键位匹配
            if (Config.get().openGuiKey.get().getValue() == mouseButton) {
                toggleGui();
            }
        }
    }

    private void toggleGui() {
        // 加上判空，消除 IDE 警告并防止意外 NPE
        if (mc.currentScreen != null && Utils.canCloseGui()) {
            mc.currentScreen.close();
        } else if (Utils.canOpenGui()) {
            Tabs.get().getFirst().openScreen(GuiThemes.get());
        }
    }

    // Hide HUD

    private boolean wasWidgetScreen, wasHudHiddenRoot;

    @EventHandler(priority = EventPriority.LOWEST)
    private void onOpenScreen(OpenScreenEvent event) {
        if (event.screen instanceof WidgetScreen) {
            if (!wasWidgetScreen) wasHudHiddenRoot = mc.options.hudHidden;
            if (GuiThemes.get().hideHUD() || wasHudHiddenRoot) {
                // Always show the MC HUD in the HUD editor screen since people like
                // to align some items with the hotbar or chat
                mc.options.hudHidden = !(event.screen instanceof HudEditorScreen);
            }
        } else {
            if (wasWidgetScreen) mc.options.hudHidden = wasHudHiddenRoot;
            wasHudHiddenRoot = mc.options.hudHidden;
        }

        wasWidgetScreen = event.screen instanceof WidgetScreen;
    }

    public static Identifier identifier(String path) {
        return Identifier.of(MeteorClient.MOD_ID, path);
    }

    // ---- Sounds ----

    /** Plays a sound. volume range 0~1, pitch default 1.0. */
    public static void playSound(SoundEvent event, float volume, float pitch) {
        if (mc == null || event == null) return;
        mc.getSoundManager().play(PositionedSoundInstance.master(event, pitch, volume));
    }

    public static void playSound(SoundEvent event, float volume) {
        playSound(event, volume, 1.0F);
    }

    public static void playSound(SoundEvent event) {
        playSound(event, 1.0F, 1.0F);
    }
}
