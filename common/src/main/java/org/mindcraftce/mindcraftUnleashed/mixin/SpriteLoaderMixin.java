package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.metadata.MetadataSectionType;
import net.minecraft.server.packs.resources.ResourceManager;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Avoids decoding and stitching thousands of PNG textures into GPU atlases
 * when running headless. Returns a valid minimal atlas containing only the
 * built-in missing sprite; CPU vision and item icons read PNGs directly from
 * ResourceManager on demand.
 */
@Mixin(SpriteLoader.class)
public abstract class SpriteLoaderMixin {
    @Shadow
    private SpriteLoader.Preparations stitch(List<SpriteContents> contents, int mipLevel, Executor executor) {
        throw new AssertionError();
    }

    @Inject(method = "loadAndStitch", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$minimalHeadlessAtlas(
        ResourceManager resourceManager,
        Identifier atlasLocation,
        int mipLevel,
        Executor executor,
        Set<MetadataSectionType<?>> metadataSections,
        CallbackInfoReturnable<CompletableFuture<SpriteLoader.Preparations>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(CompletableFuture.completedFuture(
                this.stitch(List.of(MissingTextureAtlasSprite.create()), 0, executor)
            ));
        }
    }
}
