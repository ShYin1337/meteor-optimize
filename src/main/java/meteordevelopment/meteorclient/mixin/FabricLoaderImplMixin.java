package meteordevelopment.meteorclient.mixin;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.stream.Collectors;

@Mixin(FabricLoaderImpl.class)
public class FabricLoaderImplMixin {
    @Inject(method = "getAllMods", at = @At("RETURN"), cancellable = true)
    private void filterSelf(CallbackInfoReturnable<Collection<ModContainer>> cir) {
        Collection<ModContainer> original = cir.getReturnValue();
        if (original != null) {
            cir.setReturnValue(original.stream()
                .filter(c -> {
                    String id = c.getMetadata().getId();
                    // 把有关联的全部过滤掉
                    return !id.equals("meteor-client") &&
                        !id.equals("orbit") &&
                        !id.equals("starscript") &&
                        !id.equals("discord-ipc") &&
                        !id.equals("baritone-meteor");
                })
                .collect(Collectors.toList()));
        }
    }
}
