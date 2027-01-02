package org.mindcraftce.mindcraftUnleashed.mixin;

import com.mojang.datafixers.DSL;
import com.mojang.datafixers.types.Type;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Skips the startup-only DFU schema presence validation in
 * {@link Util#fetchChoiceType} (both EntityType and BlockEntityTypes discard
 * the return value), which otherwise eagerly materializes the entire
 * DataFixerUpper schema graph during registry bootstrap.
 */
@Mixin(Util.class)
public abstract class UtilMixin {
    @Inject(method = "fetchChoiceType", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipChoiceTypeCheck(
        DSL.TypeReference type,
        String id,
        CallbackInfoReturnable<Type<?>> cir
    ) {
        cir.setReturnValue(null);
    }
}
