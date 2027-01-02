package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.server.packs.resources.ResourceManager;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips instantiating block entity renderers (chests, signs, banners, shulkers,
 * etc.) in headless mode; neither gameplay nor raycast vision uses them.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(method = "onResourceManagerReload", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessBlockEntityRenderers(ResourceManager resourceManager, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
