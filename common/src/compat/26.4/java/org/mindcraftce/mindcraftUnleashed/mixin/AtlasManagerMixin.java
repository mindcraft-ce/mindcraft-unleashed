package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.resources.model.sprite.AtlasManager;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips animated atlas texture ticking in headless mode (replaces TextureManager.tick in 26.4+).
 */
@Mixin(AtlasManager.class)
public abstract class AtlasManagerMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessAtlasTick(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
