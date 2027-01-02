package org.mindcraftce.mindcraftUnleashed.client.opt;

import net.minecraft.client.model.geom.EntityModelSet;

/**
 * Defers building vanilla entity layer definitions (~15 MB of ModelPart vertices)
 * in headless mode until 3D entity mesh capture (vision standard/heavy mode)
 * actually needs them.
 */
public final class HeadlessEntityModels {
    private static volatile boolean requested;
    private static volatile EntityModelSet built;

    private HeadlessEntityModels() {}

    public static boolean isRequested() {
        return requested;
    }

    public static void request() {
        requested = true;
    }

    public static EntityModelSet getOrBuild() {
        EntityModelSet existing = built;
        if (existing != null) {
            return existing;
        }
        synchronized (HeadlessEntityModels.class) {
            existing = built;
            if (existing != null) {
                return existing;
            }
            requested = true;
            existing = EntityModelSet.vanilla();
            built = existing;
            return existing;
        }
    }
}
