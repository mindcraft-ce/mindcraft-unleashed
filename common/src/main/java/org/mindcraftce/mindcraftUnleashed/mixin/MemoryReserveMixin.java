package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.util.MemoryReserve;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips the 10 MB OOM-screen byte[] reserve when running headless, where no
 * crash screen UI can ever be rendered.
 */
@Mixin(MemoryReserve.class)
public abstract class MemoryReserveMixin {
    @Inject(method = "allocate", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessReserve(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
