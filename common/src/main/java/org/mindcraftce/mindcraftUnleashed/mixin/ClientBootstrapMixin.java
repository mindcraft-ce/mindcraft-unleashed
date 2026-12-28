package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.ClientBootstrap;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips client-only visual codec registration (item models, special model
 * renderers, item tint sources, sprite sources, dialog GUI handlers, and
 * Vulkan feature sets) in headless mode, avoiding loading ~700-1000 unused
 * classes into Metaspace.
 */
@Mixin(ClientBootstrap.class)
public abstract class ClientBootstrapMixin {
    @Inject(method = "bootstrap", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessClientBootstrap(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
