package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.Options;
import net.minecraft.nbt.CompoundTag;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Avoids waking up DataFixerUpper on a headless bot's first boot when the
 * minimal default options.txt does not carry a version header yet. Preserves
 * vanilla's behavior of defaulting unversioned options files to the "custom"
 * graphics preset so Minecraft does not overwrite individual tuning options.
 */
@Mixin(Options.class)
public abstract class OptionsMixin {
    @Inject(method = "dataFix", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipUnversionedHeadlessOptionsFix(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        if (HeadlessRuntime.isHeadless() && tag.getString("version").isEmpty()) {
            if (!tag.contains("graphicsPreset")) {
                tag.putString("graphicsPreset", "custom");
            }
            cir.setReturnValue(tag);
        }
    }
}
