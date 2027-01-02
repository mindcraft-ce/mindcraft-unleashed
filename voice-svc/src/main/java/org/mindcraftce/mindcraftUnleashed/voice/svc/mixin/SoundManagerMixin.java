package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.voice.client.SoundManager;
import de.maxhenkel.voicechat.voice.client.speaker.SpeakerException;
import org.lwjgl.openal.ALCapabilities;
import org.mindcraftce.mindcraftUnleashed.voice.svc.SvcTransport;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = SoundManager.class, remap = false)
public abstract class SoundManagerMixin {
    @Unique
    private static final ThreadLocal<Boolean> mindcraft$inner = ThreadLocal.withInitial(() -> false);

    @Shadow
    @Final
    private String deviceName;

    @Shadow
    @Final
    private ALCapabilities alCaps;

    @Shadow
    private volatile long device;

    @Shadow
    private volatile long context;

    @Shadow
    private void closeSpeakers() {
        throw new AssertionError();
    }

    @Unique
    private boolean mindcraft$isFake() {
        return this.alCaps == null && "mindcraft-unleashed".equals(this.deviceName);
    }

    @Inject(method = "create(Ljava/lang/String;)Lde/maxhenkel/voicechat/voice/client/SoundManager;", at = @At("HEAD"), cancellable = true)
    private static void mindcraft$create(String name, CallbackInfoReturnable<SoundManager> cir) {
        if (mindcraft$inner.get()) return;
        mindcraft$inner.set(true);
        try {
            cir.setReturnValue(SoundManager.create(name));
            SvcTransport.INSTANCE.markFakeOutput(false);
        } catch (SpeakerException e) {
            SvcTransport.INSTANCE.markFakeOutput(true);
            cir.setReturnValue(new SoundManager("mindcraft-unleashed", 1L, 1L, null, 1f));
        } finally {
            mindcraft$inner.set(false);
        }
    }

    @Inject(method = "openContext", at = @At("HEAD"), cancellable = true)
    private void mindcraft$skipFakeOpenContext(CallbackInfoReturnable<Boolean> cir) {
        if (mindcraft$isFake()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "closeContext", at = @At("HEAD"), cancellable = true)
    private void mindcraft$skipFakeCloseContext(CallbackInfo ci) {
        if (mindcraft$isFake()) {
            ci.cancel();
        }
    }

    @Inject(method = "close", at = @At("HEAD"), cancellable = true)
    private void mindcraft$skipFakeClose(CallbackInfo ci) {
        if (mindcraft$isFake()) {
            closeSpeakers();
            this.context = 0L;
            this.device = 0L;
            ci.cancel();
        }
    }
}
