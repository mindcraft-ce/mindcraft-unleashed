package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceStream;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransports;
import su.plo.voice.api.addon.AddonInitializer;
import su.plo.voice.api.addon.AddonLoaderScope;
import su.plo.voice.api.addon.InjectPlasmoVoice;
import su.plo.voice.api.addon.annotation.Addon;
import su.plo.voice.api.client.PlasmoVoiceClient;
import su.plo.voice.api.client.audio.device.DeviceManager;
import su.plo.voice.api.client.audio.device.InputDevice;
import su.plo.voice.api.client.audio.source.ClientAudioSource;
import su.plo.voice.api.client.event.audio.capture.AudioCaptureInitializeEvent;
import su.plo.voice.api.client.event.audio.source.AudioSourceClosedEvent;
import su.plo.voice.api.client.event.audio.source.AudioSourceResetEvent;
import su.plo.voice.api.client.event.audio.source.AudioSourceWriteEvent;
import su.plo.voice.api.client.event.connection.ServerInfoInitializedEvent;
import su.plo.voice.api.client.event.socket.UdpClientClosedEvent;
import su.plo.voice.api.event.EventSubscribe;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.audio.source.SourceInfo;

import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;

@Addon(id = "mindcraftunleashed", name = "Mindcraft Unleashed", scope = AddonLoaderScope.CLIENT, version = "1.0", authors = {"mindcraft-ce"})
public class PlasmoAddon implements AddonInitializer {
    private final PlasmoTransport transport = PlasmoTransport.INSTANCE;

    @InjectPlasmoVoice
    private PlasmoVoiceClient voice;

    static void load() {
        PlasmoVoiceClient.getAddonsLoader().load(new PlasmoAddon());
    }

    @Override
    public void onAddonInitialize() {
        transport.voice = voice;
        VoiceTransports.INSTANCE.register(transport);
    }

    @EventSubscribe
    public void onAudioCaptureInit(AudioCaptureInitializeEvent e) {
        // install before VoiceAudioCapture.initialize checks getDevice(), preventing an async hardware mic reload
        var devices = voice.getDeviceManager();
        CompletableFuture<?> pending;
        InputDevice displaced;
        synchronized (devices) {
            pending = pendingReload(devices, "inputReload");
            displaced = installInputDeviceLocked(devices);
        }
        closeIfForeignInput(displaced);
        if (pending != null) {
            pending.whenComplete((result, err) -> {
                closeIfForeignInput(result);
                installInputWhenReady(devices, 5);
            });
        }
    }

    @EventSubscribe
    public void onServerInfo(ServerInfoInitializedEvent e) {
        var devices = voice.getDeviceManager();
        installOutputWhenReady(devices, 5);
        installInputWhenReady(devices, 5);
        transport.connected = true;
    }

    @EventSubscribe
    public void onClosed(UdpClientClosedEvent e) {
        transport.connected = false;
        transport.input.clear();
        transport.releasePtt();
    }

    private InputDevice installInputDeviceLocked(DeviceManager devices) {
        if (!transport.input.isOpen()) {
            transport.input.reopen();
        }
        InputDevice current = devices.getInputDevice().orElse(null);
        if (current != transport.input) {
            devices.setInputDevice(transport.input);
            return current;
        }
        return null;
    }

    private void closeIfForeignInput(Object candidate) {
        if (candidate instanceof InputDevice dev && dev != transport.input && dev.isOpen()) {
            try {
                dev.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void installInputWhenReady(DeviceManager devices, int retries) {
        CompletableFuture<?> pending;
        InputDevice displaced = null;
        synchronized (devices) {
            pending = pendingReload(devices, "inputReload");
            if (pending == null || retries <= 0) {
                if (voice.getServerInfo().isPresent()) {
                    displaced = installInputDeviceLocked(devices);
                }
                pending = null;
            }
        }
        closeIfForeignInput(displaced);
        if (pending != null) {
            pending.whenComplete((result, err) -> {
                closeIfForeignInput(result);
                installInputWhenReady(devices, retries - 1);
            });
        }
    }

    private void installOutputWhenReady(DeviceManager devices, int retries) {
        CompletableFuture<?> pending;
        synchronized (devices) {
            pending = pendingReload(devices, "outputReload");
            if (pending == null || retries <= 0) {
                // headless clients have no output device so use a stub to let sources init
                if (voice.getServerInfo().isPresent() && devices.getOutputDevice().isEmpty()) {
                    devices.setOutputDevice(new FakeOutputDevice());
                }
                return;
            }
        }
        pending.whenComplete((ignored, err) -> installOutputWhenReady(devices, retries - 1));
    }

    // Plasmo Voice 26.4-2.2.2 reloads devices asynchronously on executor threads after ServerInfoInitializedEvent
    private static CompletableFuture<?> pendingReload(DeviceManager devices, String fieldName) {
        try {
            Field f = devices.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(devices);
            return v instanceof CompletableFuture<?> cf && !cf.isDone() ? cf : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @EventSubscribe
    public void onWrite(AudioSourceWriteEvent e) {
        transport.heard(stream(e.getSource()), e.getSamples());
    }

    @EventSubscribe
    public void onReset(AudioSourceResetEvent e) {
        transport.closed(stream(e.getSource()));
    }

    @EventSubscribe
    public void onSourceClosed(AudioSourceClosedEvent e) {
        transport.closed(stream(e.getSource()));
    }

    private static VoiceStream stream(ClientAudioSource<?> source) {
        SourceInfo info = source.getSourceInfo();
        String line;
        try {
            line = source.getSourceLine().getName();
        } catch (RuntimeException ex) {
            line = null;
        }
        if (info instanceof PlayerSourceInfo p) {
            return new VoiceStream(info.getId(), p.getPlayerInfo().getPlayerId(), VoiceStream.Kind.PLAYER, line, null);
        }
        return new VoiceStream(info.getId(), null, VoiceStream.Kind.OTHER, line, null);
    }
}
