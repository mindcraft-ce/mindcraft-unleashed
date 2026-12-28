package org.mindcraftce.mindcraftUnleashed.mixin;

import com.mojang.text2speech.Narrator;
import net.minecraft.client.GameNarrator;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Avoids probing native speech libraries (flite/JNA) when running headless.
 */
@Mixin(GameNarrator.class)
public abstract class GameNarratorMixin {
    @Redirect(
        method = "<init>",
        at = @At(value = "INVOKE", target = "Lcom/mojang/text2speech/Narrator;getNarrator()Lcom/mojang/text2speech/Narrator;")
    )
    private Narrator mindcraftUnleashed$emptyHeadlessNarrator() {
        return HeadlessRuntime.isHeadless() ? Narrator.EMPTY : Narrator.getNarrator();
    }
}
