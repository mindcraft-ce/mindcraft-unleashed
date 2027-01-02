package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.RenderBuffers;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Shrinks the native ByteBufferBuilders allocated by RenderBuffers in headless mode.
 */
@Mixin(RenderBuffers.class)
public abstract class RenderBuffersMixin {
    @ModifyArg(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;<init>(I)V"
        ),
        index = 0
    )
    private int mindcraftUnleashed$shrinkHeadlessSharedBuffer(int size) {
        return HeadlessRuntime.isHeadless() ? Math.min(size, 1024) : size;
    }

    @ModifyArg(
        method = "put",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;<init>(I)V"
        ),
        index = 0
    )
    private static int mindcraftUnleashed$shrinkHeadlessFixedBuffer(int size) {
        return HeadlessRuntime.isHeadless() ? Math.min(size, 1024) : size;
    }
}
