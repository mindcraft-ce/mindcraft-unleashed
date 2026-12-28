package org.mindcraftce.mindcraftUnleashed.mixin;

import org.objectweb.asm.tree.ClassNode;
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
 * Registers version-gated mixins (compiled only for Minecraft versions that
 * ship the corresponding target classes) without duplicating mixins.json.
 */
public final class MindcraftMixinPlugin implements IMixinConfigPlugin {
    private static final String[] OPTIONAL_CLIENT_MIXINS = {
        "PalettedTextureManagerMixin",
        "StagingBufferMixin"
    };

    private String mixinPackagePath = "";

    @Override
    public void onLoad(String mixinPackage) {
        this.mixinPackagePath = mixinPackage.replace('.', '/');
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        if (MixinEnvironment.getCurrentEnvironment().getSide() != MixinEnvironment.Side.CLIENT) {
            return List.of();
        }
        List<String> extra = new ArrayList<>(OPTIONAL_CLIENT_MIXINS.length);
        for (String name : OPTIONAL_CLIENT_MIXINS) {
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
