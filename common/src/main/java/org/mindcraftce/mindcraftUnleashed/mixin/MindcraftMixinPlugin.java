package org.mindcraftce.mindcraftUnleashed.mixin;

import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Registers version-gated mixins and restricts headless-only mixins so normal
 * GUI clients never apply rendering/audio/model bypass patches.
 */
public final class MindcraftMixinPlugin implements IMixinConfigPlugin {
    private static final Set<String> ALWAYS_APPLIED = Set.of(
        "ConnectionMixin",
        "DataFixersMixin",
        "UtilMixin"
    );

    private static final String[] OPTIONAL_HEADLESS_MIXINS = {
        "AtlasManagerMixin",
        "ClientBootstrapMixin",
        "PalettedTextureManagerMixin",
        "StagingBufferMixin",
        "TextureManagerMixin"
    };

    private String mixinPackagePath = "";

    @Override
    public void onLoad(String mixinPackage) {
        this.mixinPackagePath = mixinPackage.replace('.', '/');
        LoggerFactory.getLogger("MindcraftOpt").info(
            "Headless optimizations {} ({})",
            HeadlessRuntime.isHeadless() ? "ENABLED" : "disabled",
            HeadlessRuntime.detectionReason()
        );
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return ALWAYS_APPLIED.contains(simpleName) || HeadlessRuntime.isHeadless();
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        if (MixinEnvironment.getCurrentEnvironment().getSide() != MixinEnvironment.Side.CLIENT
            || !HeadlessRuntime.isHeadless()) {
            return List.of();
        }
        List<String> extra = new ArrayList<>(OPTIONAL_HEADLESS_MIXINS.length);
        for (String name : OPTIONAL_HEADLESS_MIXINS) {
            if (hasMixinClass(name)) {
                extra.add(name);
            }
        }
        return extra;
    }

    private boolean hasMixinClass(String simpleName) {
        String resource = mixinPackagePath + "/" + simpleName + ".class";
        try (InputStream in = MixinService.getService().getResourceAsStream(resource)) {
            if (in != null) {
                return true;
            }
        } catch (IOException ignored) {
        }
        ClassLoader cl = MindcraftMixinPlugin.class.getClassLoader();
        return cl != null && cl.getResource(resource) != null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
