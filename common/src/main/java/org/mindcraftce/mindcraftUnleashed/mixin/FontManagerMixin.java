package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.gui.font.FontManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.util.Unit;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Skips loading Unifont and bitmap glyph atlases (~20 MB) in headless mode.
 * FontManager falls back cleanly to its pre-created missingFontSet.
 */
@Mixin(FontManager.class)
public abstract class FontManagerMixin {
    @Inject(method = "reload", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessFontReload(
        PreparableReloadListener.SharedState sharedState,
        Executor backgroundExecutor,
        PreparableReloadListener.PreparationBarrier barrier,
        Executor gameExecutor,
        CallbackInfoReturnable<CompletableFuture<Void>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(barrier.wait(Unit.INSTANCE).thenAcceptAsync(u -> {}, gameExecutor));
        }
    }
}
