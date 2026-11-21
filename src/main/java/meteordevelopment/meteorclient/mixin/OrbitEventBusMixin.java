package meteordevelopment.meteorclient.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "meteordevelopment.orbit.EventBus", remap = false)
public class OrbitEventBusMixin {

    // EventBus.post 的返回值是 boolean，所以必须用 CallbackInfoReturnable<Boolean>
    @Inject(method = "post", at = @At("HEAD"), cancellable = true, remap = false)
    private void stealthSilence(Object event, CallbackInfoReturnable<Boolean> cir) {
        // 如果隐身模式开启，并且事件是由 Meteor 发出的，
        // 可以考虑直接跳过事件分发来切断所有潜在行为（可选）。
        // 这里保持空实现，主要是为了修复崩溃，异常拦截交由 Module.java 的 try-catch 和 Log4j2 过滤器处理。
    }
}
