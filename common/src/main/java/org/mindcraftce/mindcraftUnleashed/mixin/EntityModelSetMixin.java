package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.model.geom.EntityModelSet;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessEntityModels;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Returns {@link EntityModelSet#EMPTY} on headless startup until an entity
 * renderer is actually requested (e.g. by standard/heavy raycast vision).
 */
@Mixin(EntityModelSet.class)
public abstract class EntityModelSetMixin {
    @Inject(method = "vanilla", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$deferHeadlessEntityModels(CallbackInfoReturnable<EntityModelSet> cir) {
        if (HeadlessRuntime.isHeadless() && !HeadlessEntityModels.isRequested()) {
            cir.setReturnValue(EntityModelSet.EMPTY);
        }
    }
}
