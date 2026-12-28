package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.RenderBuffers;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Shrinks the 4 MB native StagedVertexBuffer backing RenderBuffers in headless
 * mode.
 */
@Mixin(RenderBuffers.class)
public abstract class RenderBuffersMixin {
    @ModifyArg(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;<init>(Ljava/util/function/Supplier;I)V"
        ),
        index = 1
    )
    private int mindcraftUnleashed$shrinkHeadlessStagedVertexBuffer(int size) {
        return HeadlessRuntime.isHeadless() ? Math.min(size, 1024) : size;
    }
}
