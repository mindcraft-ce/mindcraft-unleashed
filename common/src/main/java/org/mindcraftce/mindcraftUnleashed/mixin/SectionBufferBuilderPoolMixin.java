package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.SectionBufferBuilderPool;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Keeps only a single minimal section buffer pack when running headless.
 */
@Mixin(SectionBufferBuilderPool.class)
public abstract class SectionBufferBuilderPoolMixin {
    @ModifyVariable(method = "allocate", at = @At("HEAD"), argsOnly = true, index = 0)
    private static int mindcraftUnleashed$singleHeadlessBufferPack(int maxBuffers) {
        return HeadlessRuntime.isHeadless() ? 1 : maxBuffers;
    }
}
