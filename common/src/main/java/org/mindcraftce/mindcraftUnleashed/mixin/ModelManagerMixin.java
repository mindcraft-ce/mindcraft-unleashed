package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.state.BlockState;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessEntityModels;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Skips parsing and baking thousands of block/item JSON models in headless
 * mode while keeping EntityModelSet intact for raycast entity meshes.
 */
@Mixin(ModelManager.class)
public abstract class ModelManagerMixin {
    @Inject(method = "loadBlockModels", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipHeadlessBlockModels(
        ResourceManager resourceManager,
        Executor executor,
        CallbackInfoReturnable<CompletableFuture<Map<Identifier, UnbakedModel>>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(CompletableFuture.completedFuture(Map.of()));
        }
    }

    @Inject(method = "createBlockStateToModelDispatch", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$emptyHeadlessDispatch(
        Map<BlockState, BlockStateModel> models,
        BlockStateModel missingModel,
        CallbackInfoReturnable<Map<BlockState, BlockStateModel>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(Map.of());
        }
    }

    @Inject(method = "lambda$reload$0", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipHeadlessBuiltInBlockModels(
        CallbackInfoReturnable<Map<BlockState, BlockModel.Unbaked>> cir
    ) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(Map.of());
        }
    }

    @Inject(method = "lambda$entityModels$0", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$supplyLazyEntityModels(CallbackInfoReturnable<EntityModelSet> cir) {
        if (HeadlessRuntime.isHeadless() && HeadlessEntityModels.isRequested()) {
            cir.setReturnValue(HeadlessEntityModels.getOrBuild());
        }
    }
}
