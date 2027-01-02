package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Shrinks per-layer off-heap chunk ByteBufferBuilders (normally ~8.75 MB per
 * pack) down to minimal stubs in headless mode.
 */
@Mixin(SectionBufferBuilderPack.class)
public abstract class SectionBufferBuilderPackMixin {
    @Redirect(
        method = "lambda$new$0",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;bufferSize()I"
        )
    )
    private static int mindcraftUnleashed$shrinkHeadlessSectionBuffers(ChunkSectionLayer layer) {
        return HeadlessRuntime.isHeadless() ? 64 : layer.bufferSize();
    }
}
