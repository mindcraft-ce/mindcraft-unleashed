package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.resources.model.ClientItemInfoLoader;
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
 * Skips baking client item display models in headless mode; ItemIcons reads
 * item JSONs and PNGs directly from ResourceManager on demand.
 */
@Mixin(ClientItemInfoLoader.class)
public abstract class ClientItemInfoLoaderMixin {
    @Inject(method = "scheduleLoad", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessItemInfos(
        ResourceManager resourceManager,
        Executor executor,
        CallbackInfoReturnable<CompletableFuture<ClientItemInfoLoader.LoadedClientInfos>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(CompletableFuture.completedFuture(new ClientItemInfoLoader.LoadedClientInfos(Map.of())));
        }
    }
}
