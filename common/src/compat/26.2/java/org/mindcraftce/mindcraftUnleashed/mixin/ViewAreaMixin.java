package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.ViewArea;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Shrinks the client render-section grid (ViewArea) in headless mode since
 * terrain meshes are never compiled or drawn. Does not affect chunk loading
 * or ClientLevel view distance.
 */
@Mixin(ViewArea.class)
public abstract class ViewAreaMixin {
    @ModifyArg(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/RotatingSectionStorage;<init>(IIILnet/minecraft/client/RotatingSectionStorage$ValueCreator;)V"
        ),
        index = 0
    )
    private int mindcraftUnleashed$shrinkHeadlessRenderSections(int viewDistance) {
        return HeadlessRuntime.isHeadless() ? Math.min(viewDistance, 1) : viewDistance;
    }
}
