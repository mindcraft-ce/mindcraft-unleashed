package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.texture.TextureManager;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips animated GPU texture uploads each tick in headless mode.
 */
@Mixin(TextureManager.class)
public abstract class TextureManagerMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessTextureTick(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
