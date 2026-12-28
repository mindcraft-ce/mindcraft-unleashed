package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Releases the client's post-join / respawn / dimension-change chunk wait as
 * soon as the player's chunk data arrives, since headless mode skips terrain
 * mesh compilation.
 */
@Mixin(targets = "net.minecraft.client.multiplayer.LevelLoadTracker$WaitingForPlayerChunk")
public abstract class WaitingForPlayerChunkMixin {
    @Shadow
    @Final
    private LocalPlayer player;

    @Shadow
    @Final
    private ClientLevel level;

    @Shadow
    @Final
    private long timeoutAfter;

    @Inject(method = "isReady()Z", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$readyWhenChunkLoaded(CallbackInfoReturnable<Boolean> cir) {
        if (!HeadlessRuntime.isHeadless() || Util.getMillis() > this.timeoutAfter) {
            return;
        }
        BlockPos pos = this.player.blockPosition();
        if (this.level.isOutsideBuildHeight(pos.getY()) || this.player.isSpectator() || !this.player.isAlive()) {
            cir.setReturnValue(true);
            return;
        }
        boolean loaded = this.level.getChunkSource().getChunk(
            SectionPos.blockToSectionCoord(pos.getX()),
            SectionPos.blockToSectionCoord(pos.getZ()),
            ChunkStatus.FULL,
            false
        ) != null;
        cir.setReturnValue(loaded);
    }
}
