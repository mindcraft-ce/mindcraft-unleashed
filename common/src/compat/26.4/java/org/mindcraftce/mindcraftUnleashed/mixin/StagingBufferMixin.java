package org.mindcraftce.mindcraftUnleashed.mixin;

import com.mojang.blaze3d.vertex.StagingBuffer;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Avoids allocating the 64 MB CPU chunk staging buffer when running headless
 * (terrain meshes are never compiled or uploaded).
 */
@Mixin(StagingBuffer.class)
public abstract class StagingBufferMixin {
    @ModifyVariable(
        method = "create(Ljava/lang/String;Lcom/mojang/renderpearl/api/device/GpuDevice;I)Lcom/mojang/blaze3d/vertex/StagingBuffer;",
        at = @At("HEAD"),
        argsOnly = true,
        index = 2
    )
    private static int mindcraftUnleashed$shrinkHeadlessStagingBuffer(int size) {
        return HeadlessRuntime.isHeadless() ? Math.min(size, 1024) : size;
    }
}
