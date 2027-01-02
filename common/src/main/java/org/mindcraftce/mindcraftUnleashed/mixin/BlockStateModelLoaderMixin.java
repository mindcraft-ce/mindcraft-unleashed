package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.resources.model.BlockStateModelLoader;
import net.minecraft.server.packs.resources.ResourceManager;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Skips loading blockstate model definitions in headless mode; CPU vision
 * resolves block textures directly from ResourceManager on demand.
 */
@Mixin(BlockStateModelLoader.class)
public abstract class BlockStateModelLoaderMixin {
    @Inject(method = "loadBlockStates", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessBlockStates(
        ResourceManager resourceManager,
        Executor executor,
        CallbackInfoReturnable<CompletableFuture<BlockStateModelLoader.LoadedModels>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(CompletableFuture.completedFuture(new BlockStateModelLoader.LoadedModels(Map.of())));
        }
    }
}
