package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.ClientBootstrap;
import net.minecraft.client.gui.screens.dialog.DialogScreens;
import net.minecraft.client.gui.screens.dialog.body.DialogBodyHandlers;
import net.minecraft.client.gui.screens.dialog.input.InputControlHandlers;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips client-only visual codec registration (item models, special model
 * renderers, item tint sources, sprite sources, and Vulkan feature sets) in
 * headless mode while keeping server dialog handlers registered so server
 * dialogs still open and work normally.
 */
@Mixin(ClientBootstrap.class)
public abstract class ClientBootstrapMixin {
    @Shadow
    private static volatile boolean isBootstrapped;

    @Inject(method = "bootstrap", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessClientBootstrap(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            if (!isBootstrapped) {
                isBootstrapped = true;
                DialogScreens.bootstrap();
                InputControlHandlers.bootstrap();
                DialogBodyHandlers.bootstrap();
            }
            ci.cancel();
        }
    }
}
