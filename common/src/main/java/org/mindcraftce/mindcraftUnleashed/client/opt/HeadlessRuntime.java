package org.mindcraftce.mindcraftUnleashed.client.opt;

/**
 * Detects whether the client is running headless under HeadlessMc's LWJGL
 * redirection layer (no real display or GPU rendering). Normal GUI launches
 * always return {@code false} unless explicitly overridden via
 * {@code -Dmindcraft.headless=true}.
 */
public final class HeadlessRuntime {
    private static final boolean HEADLESS = detect();

    private HeadlessRuntime() {}

    public static boolean isHeadless() {
        return HEADLESS;
    }

    private static boolean detect() {
        String override = System.getProperty("mindcraft.headless");
        if (override != null && !override.isEmpty()) {
            return Boolean.parseBoolean(override);
        }
        try {
            Class.forName(
                "io.github.headlesshq.headlessmc.lwjgl.api.RedirectionApi",
                false,
                HeadlessRuntime.class.getClassLoader()
            );
            return true;
        } catch (ClassNotFoundException ignored) {
            // Fall through to launcher brand + AWT headless check.
        }
        return Boolean.getBoolean("java.awt.headless")
            && "HeadlessMc".equalsIgnoreCase(System.getProperty("minecraft.launcher.brand"));
    }
}
