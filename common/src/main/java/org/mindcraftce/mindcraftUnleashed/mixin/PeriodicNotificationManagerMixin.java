package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.PeriodicNotificationManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Skips loading regional notification JSON and timer threads in headless mode.
 */
@Mixin(PeriodicNotificationManager.class)
public abstract class PeriodicNotificationManagerMixin {
    @Inject(
        method = "prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/lang/Object;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void mindcraftUnleashed$skipPrepare(ResourceManager resourceManager, ProfilerFiller profiler, CallbackInfoReturnable<Object> cir) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(Map.of());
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
