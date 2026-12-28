package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessEntityModels;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Defers instantiating all ~130 entity renderers in headless mode until
 * {@link EntityRenderDispatcher#getRenderer(Entity)} is actually invoked
 * (for example by EntityMeshes in standard/heavy raycast vision).
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Shadow
    private Map<EntityType<?>, EntityRenderer<?, ?>> renderers;

    @Shadow
    public abstract void onResourceManagerReload(ResourceManager resourceManager);

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$deferHeadlessReload(ResourceManager resourceManager, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless() && !HeadlessEntityModels.isRequested()) {
            ci.cancel();
        }
    }

    @Inject(
        method = "getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;",
        at = @At("HEAD")
    )
    private void mindcraftUnleashed$ensureHeadlessRenderersLoaded(
        Entity entity,
        CallbackInfoReturnable<EntityRenderer<?, ?>> cir
    ) {
        if (HeadlessRuntime.isHeadless() && this.renderers.isEmpty()) {
            HeadlessEntityModels.request();
            this.onResourceManagerReload(Minecraft.getInstance().getResourceManager());
        }
    }
}
