package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Skips decoding and storing the cloud cell texture in headless mode.
 */
@Mixin(CloudRenderer.class)
public abstract class CloudRendererMixin {
    @Inject(
        method = "prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/lang/Object;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void mindcraftUnleashed$skipPrepare(ResourceManager resourceManager, ProfilerFiller profiler, CallbackInfoReturnable<Object> cir) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(Optional.empty());
        }
    }

    @Inject(
        method = "apply(Ljava/lang/Object;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void mindcraftUnleashed$skipApply(Object prepared, ResourceManager resourceManager, ProfilerFiller profiler, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
