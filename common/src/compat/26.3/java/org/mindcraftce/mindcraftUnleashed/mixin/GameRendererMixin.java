package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips frame extraction and GPU rendering in headless mode once initial
 * resource reload and LoadingOverlay completion have finished.
 * Level light updates, camera updates, picking (hitResult), and frame-rate
 * limiting all stay untouched in Minecraft.renderFrame.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Unique
    private boolean mindcraftUnleashed$shouldSkipFrame() {
        return HeadlessRuntime.isHeadless()
            && this.minecraft.isGameLoadFinished()
            && this.minecraft.gui.overlay() == null;
    }

    @Inject(method = "extract", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessExtract(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (mindcraftUnleashed$shouldSkipFrame()) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessRender(CallbackInfo ci) {
        if (mindcraftUnleashed$shouldSkipFrame()) {
            ci.cancel();
        }
    }
}
