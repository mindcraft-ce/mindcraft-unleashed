package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips random ambient block animation / particle ticks in headless mode.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "animateTick", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipAnimateTick(int posX, int posY, int posZ, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
