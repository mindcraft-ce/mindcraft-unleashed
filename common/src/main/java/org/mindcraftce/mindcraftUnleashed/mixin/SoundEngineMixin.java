package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Disables OpenAL audio initialization, ticking, queuing, and playback in
 * headless mode so sound queues cannot grow unboundedly without ticking.
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
    @Inject(method = "loadLibrary", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipLoadLibrary(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "reload", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipReload(CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipTick(boolean isGamePaused, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "updateSource", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipUpdateSource(Camera camera, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipPlay(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        if (HeadlessRuntime.isHeadless()) {
            cir.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
        }
    }

    @Inject(method = "queueTickingSound", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipQueueTickingSound(TickableSoundInstance sound, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "playDelayed", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipPlayDelayed(SoundInstance sound, int delay, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }

    @Inject(method = "requestPreload", at = @At("HEAD"), cancellable = true)
    private void mindcraftUnleashed$skipRequestPreload(Sound sound, CallbackInfo ci) {
        if (HeadlessRuntime.isHeadless()) {
            ci.cancel();
        }
    }
}
