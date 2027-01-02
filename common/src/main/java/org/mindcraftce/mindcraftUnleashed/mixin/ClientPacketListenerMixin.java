package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Prevents item and XP pickup packets from eagerly initializing all entity
 * renderers solely to construct an ItemPickupParticle that headless mode drops.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Redirect(
        method = "handleTakeItemEntity",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"
        )
    )
    private EntityRenderState mindcraftUnleashed$skipPickupParticleExtract(
        EntityRenderDispatcher dispatcher,
        Entity entity,
        float partialTick
    ) {
        if (HeadlessRuntime.isHeadless()) {
            return new EntityRenderState();
        }
        return dispatcher.extractEntity(entity, partialTick);
    }
}
