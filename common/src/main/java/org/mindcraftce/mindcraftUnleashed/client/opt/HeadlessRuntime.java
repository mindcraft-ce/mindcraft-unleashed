package org.mindcraftce.mindcraftUnleashed.client.opt;

/**
 * Detects whether the client is running headless under HeadlessMc's LWJGL
 * redirection layer (no real display or GPU rendering). Normal GUI launches
 * always return {@code false} unless explicitly overridden via
 * {@code -Dmindcraft.headless=true}.
 */
public final class HeadlessRuntime {
    private static final String REASON;
    private static final boolean HEADLESS;

    static {
        String override = System.getProperty("mindcraft.headless");
        if (override != null && !override.isEmpty()) {
            HEADLESS = Boolean.parseBoolean(override);
            REASON = "system property mindcraft.headless=" + override;
        } else if (hasRedirectionApi()) {
            HEADLESS = true;
            REASON = "HeadlessMc LWJGL RedirectionApi present";
        } else if (Boolean.getBoolean("java.awt.headless")
            && "HeadlessMc".equalsIgnoreCase(System.getProperty("minecraft.launcher.brand"))) {
            HEADLESS = true;
            REASON = "java.awt.headless with HeadlessMc launcher brand";
        } else {
            HEADLESS = false;
            REASON = "GUI client";
        }
    }

    private HeadlessRuntime() {}

    public static boolean isHeadless() {
        return HEADLESS;
    }

    public static String detectionReason() {
        return REASON;
    }

    private static boolean hasRedirectionApi() {
        try {
            Class.forName(
                "io.github.headlesshq.headlessmc.lwjgl.api.RedirectionApi",
                false,
                HeadlessRuntime.class.getClassLoader()
            );
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
