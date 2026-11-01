package meteordevelopment.meteorclient.mixin;

import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.render.SmoothCamera;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * SmoothCameraMixin类是一个Mixin类，用于修改Camera类的行为。
 * 通过@Mixin注解指定要混入的目标类为Camera类。
 * 该类抽象，因为它是作为mixin使用的，不需要实例化。
 */
@Mixin(Camera.class)
public abstract class SmoothCameraMixin {
    @Shadow protected abstract void setPos(double x, double y, double z);

    // 2. 修改方法签名，第一个参数类型改为 World
    @Inject(method = "update", at = @At("TAIL"))
    private void onUpdateTail(World area, Entity focusedEntity, boolean thirdPerson, boolean inverseView, float tickDelta, CallbackInfo ci) {
        SmoothCamera module = Modules.get().get(SmoothCamera.class);
        if (module == null || !module.isActive()) return;

        Vec3d pos = module.getTargetCameraPos(tickDelta);
        if (pos != null) {
            setPos(pos.x, pos.y, pos.z);
        }
    }
}
