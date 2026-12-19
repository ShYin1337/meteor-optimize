/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import meteordevelopment.meteorclient.mixininterface.ICamera;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.render.CameraTweaks;
import meteordevelopment.meteorclient.systems.modules.render.FreeLook;
import meteordevelopment.meteorclient.systems.modules.render.Freecam;
import meteordevelopment.meteorclient.systems.modules.render.NoRender;
import meteordevelopment.meteorclient.systems.modules.render.SmoothCamera;
import meteordevelopment.meteorclient.systems.modules.world.HighwayBuilder;
import meteordevelopment.meteorclient.utils.player.Aim;
import net.minecraft.block.enums.CameraSubmersionType;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@SuppressWarnings("SpellCheckingInspection")
@Mixin(Camera.class)
public abstract class CameraMixin implements ICamera {
    @Shadow private boolean thirdPerson;

    @Shadow private float yaw;
    @Shadow private float pitch;

    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Shadow protected abstract void setPos(double x, double y, double z);

    @Inject(method = "getSubmersionType", at = @At("HEAD"), cancellable = true)
    private void getSubmergedFluidState(CallbackInfoReturnable<CameraSubmersionType> ci) {
        NoRender noRender = Modules.get().get(NoRender.class);
        if (noRender != null && noRender.noLiquidOverlay()) {
            ci.setReturnValue(CameraSubmersionType.NONE);
        }
    }

    @ModifyVariable(method = "clipToSpace", at = @At("HEAD"), ordinal = 0, argsOnly = true)
    private float modifyClipToSpace(float d) {
        if (Modules.get().isActive(Freecam.class)) return 0;

        CameraTweaks cameraTweaks = Modules.get().get(CameraTweaks.class);
        if (cameraTweaks != null && cameraTweaks.isActive()) {
            return (float) cameraTweaks.distance;
        }
        return d;
    }

    @Inject(method = "clipToSpace", at = @At("HEAD"), cancellable = true)
    private void onClipToSpace(float desiredCameraDistance, CallbackInfoReturnable<Float> info) {
        CameraTweaks cameraTweaks = Modules.get().get(CameraTweaks.class);
        if (cameraTweaks != null && cameraTweaks.clip()) {
            info.setReturnValue(desiredCameraDistance);
        }
    }

    @Inject(method = "update", at = @At("TAIL"))
    private void onUpdateTail(World area, Entity focusedEntity, boolean thirdPerson,
                              boolean inverseView, float tickProgress, CallbackInfo ci) {
        if (Modules.get().isActive(Freecam.class)) {
            this.thirdPerson = true;
        }
    }

    @ModifyArgs(method = "update", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/render/Camera;setPos(DDD)V"))
    private void onUpdateSetPosArgs(Args args, @Local(argsOnly = true) float tickDelta) {
        Freecam freecam = Modules.get().get(Freecam.class);
        if (freecam != null && freecam.isActive()) {
            args.set(0, freecam.getX(tickDelta));
            args.set(1, freecam.getY(tickDelta));
            args.set(2, freecam.getZ(tickDelta));
            return;
        }

        SmoothCamera smoothCamera = Modules.get().get(SmoothCamera.class);
        if (smoothCamera == null || !smoothCamera.isActive()) return;

        Vec3d correction = smoothCamera.getCorrection(tickDelta);
        if (correction == null) return;

        args.set(0, (double) args.get(0) + correction.x);
        args.set(1, (double) args.get(1) + correction.y);
        args.set(2, (double) args.get(2) + correction.z);
    }

    @ModifyArgs(method = "update", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/render/Camera;setRotation(FF)V"))
    private void onUpdateSetRotationArgs(Args args, @Local(argsOnly = true) float tickDelta) {
        Freecam freecam = Modules.get().get(Freecam.class);
        FreeLook freeLook = Modules.get().get(FreeLook.class);

        // ===== 用户主动视角（最高优先级） =====
        if (freecam != null && freecam.isActive()) {
            args.set(0, (float) freecam.getYaw(tickDelta));
            args.set(1, (float) freecam.getPitch(tickDelta));
        }
        else if (freeLook != null && freeLook.isActive()) {
            args.set(0, freeLook.cameraYaw);
            args.set(1, freeLook.cameraPitch);
        }
        // ===== 功能自带的视角修正（被用户主动视角覆盖） =====
        else if (Modules.get().isActive(HighwayBuilder.class)) {
            args.set(0, yaw);
            args.set(1, pitch);
        }
        else if (Aim.isSilentActive()) {
            // ★ 用 freelook 相机视角（跟随鼠标）覆盖相机显示
            //   真实视角（mc.player.yaw/pitch）由 Aim.applyRotation 拉到目标角度
            args.set(0, Aim.getCameraYaw());
            args.set(1, Aim.getCameraPitch());
        }
    }

    @Override
    public void meteor$setRot(double yaw, double pitch) {
        setRotation((float) yaw, (float) MathHelper.clamp(pitch, -90, 90));
    }
}
