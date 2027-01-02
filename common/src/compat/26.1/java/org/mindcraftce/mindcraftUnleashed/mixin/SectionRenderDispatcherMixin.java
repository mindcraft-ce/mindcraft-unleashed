package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips chunk mesh compilation and GPU buffer uploads in headless mode.
 */
@Mixin(SectionRenderDispatcher.class)
public abstract class SectionRenderDispatcherMixin {
    @Inject(method = "schedule", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipSchedule(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "runTask", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipRunTask(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "uploadGlobalGeomBuffersToGPU", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipUpload(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
