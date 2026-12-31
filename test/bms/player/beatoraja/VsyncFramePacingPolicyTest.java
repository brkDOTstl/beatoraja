package bms.player.beatoraja;

import bms.player.beatoraja.util.FrameLimiter;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;

/** Verifies single-limiter VSync foreground FPS policy and legacy opt-out compatibility. */
public final class VsyncFramePacingPolicyTest {
    public static void main(String[] args) throws Exception {
        String previous = System.getProperty(MainLoader.VSYNC_FOREGROUND_CAP_PROPERTY);
        try {
            System.clearProperty(MainLoader.VSYNC_FOREGROUND_CAP_PROPERTY);
            testDefaultPolicy();
            testApplicationConfigurationTranslation();
            testLegacyOptOut();
            System.out.println("VsyncFramePacingPolicyTest passed (single-limiter VSync, explicit lower cap, legacy opt-out)");
        } finally {
            if (previous == null) System.clearProperty(MainLoader.VSYNC_FOREGROUND_CAP_PROPERTY);
            else System.setProperty(MainLoader.VSYNC_FOREGROUND_CAP_PROPERTY, previous);
        }
    }

    private static void testDefaultPolicy() {
        // VSync OFF always retains the configured FPS cap.
        for (int fps : new int[] {0, 30, 60, 120, 240, 1000}) {
            check(MainLoader.effectiveForegroundFps(false, fps, 120) == fps, "VSync OFF retains cap=" + fps);
            check(MainLoader.effectiveForegroundFps(false, fps, 0) == fps, "VSync OFF unknown Hz retains cap=" + fps);
        }
        // VSync ON with cap >= known refreshHz removes redundant foreground sync (returns 0).
        check(MainLoader.effectiveForegroundFps(true, 0, 120) == 0, "VSync ON uncapped stays 0");
        check(MainLoader.effectiveForegroundFps(true, 120, 120) == 0, "VSync ON cap==refreshHz becomes 0");
        check(MainLoader.effectiveForegroundFps(true, 240, 120) == 0, "VSync ON cap>refreshHz becomes 0");
        check(MainLoader.effectiveForegroundFps(true, 240, 240) == 0, "VSync ON 240/240 becomes 0");
        // Unknown refreshHz preserves the user's cap (never silently clears an explicit low cap like 30 FPS).
        check(MainLoader.effectiveForegroundFps(true, 30, 0) == 30, "VSync ON unknown refreshHz preserves 30 FPS cap");
        check(MainLoader.effectiveForegroundFps(true, 240, 0) == 240, "VSync ON unknown refreshHz preserves 240 FPS cap");
        // VSync ON preserves explicit lower FPS cap (< refreshHz).
        check(MainLoader.effectiveForegroundFps(true, 30, 60) == 30, "VSync ON explicit 30 < 60Hz retained");
        check(MainLoader.effectiveForegroundFps(true, 60, 120) == 60, "VSync ON explicit 60 < 120Hz retained");
        check(MainLoader.effectiveForegroundFps(true, 120, 240) == 120, "VSync ON explicit 120 < 240Hz retained");
    }

    private static void testApplicationConfigurationTranslation() throws Exception {
        var config = new Config();
        config.setAudioConfig(new AudioConfig());
        config.setDisplaymode(Config.DisplayMode.WINDOW);

        config.setVsync(true);
        config.setMaxFramePerSecond(30);
        var unknownHzCfg = MainLoader.createApplicationConfiguration(config);
        check((int) field(unknownHzCfg, "foregroundFPS") == 0
                        && FrameLimiter.configuredTargetFps(unknownHzCfg) == 30,
                "1-arg startup config preserves explicit 30 FPS when monitor refresh rate is unknown");

        config.setVsync(true);
        config.setMaxFramePerSecond(240);
        var cfg = MainLoader.createApplicationConfiguration(config, 120);
        check((boolean) field(cfg, "vSyncEnabled"), "VSync enabled");
        check((int) field(cfg, "foregroundFPS") == 0 && FrameLimiter.configuredTargetFps(cfg) == 0,
                "VSync ON with 240 FPS on 120Hz decouples foreground limiter");
        check((int) field(cfg, "idleFPS") == 240, "Idle FPS retains configured value");
        check(config.getMaxFramePerSecond() == 240, "Saved config maxFramePerSecond is never mutated");

        config.setMaxFramePerSecond(60);
        cfg = MainLoader.createApplicationConfiguration(config, 120);
        check((int) field(cfg, "foregroundFPS") == 0 && FrameLimiter.configuredTargetFps(cfg) == 60,
                "Explicit lower cap 60 FPS on 120Hz is preserved");

        config.setVsync(false);
        config.setMaxFramePerSecond(1000);
        cfg = MainLoader.createApplicationConfiguration(config, 120);
        check(!(boolean) field(cfg, "vSyncEnabled")
                        && (int) field(cfg, "foregroundFPS") == 0
                        && FrameLimiter.configuredTargetFps(cfg) == 1000,
                "VSync OFF keeps 1000 FPS cap via FrameLimiter");

        System.setProperty("beatoraja.frameLimiter", "false");
        try {
            cfg = MainLoader.createApplicationConfiguration(config, 120);
            check((int) field(cfg, "foregroundFPS") == 1000 && FrameLimiter.configuredTargetFps(cfg) == 1000,
                    "Disabling FrameLimiter restores libGDX foregroundFPS");
        } finally {
            System.clearProperty("beatoraja.frameLimiter");
        }
    }

    private static void testLegacyOptOut() throws Exception {
        System.setProperty(MainLoader.VSYNC_FOREGROUND_CAP_PROPERTY, "legacy");
        var config = new Config();
        config.setAudioConfig(new AudioConfig());
        config.setDisplaymode(Config.DisplayMode.WINDOW);
        config.setVsync(true);
        config.setMaxFramePerSecond(30);
        var unknownHzCfg = MainLoader.createApplicationConfiguration(config);
        check((int) field(unknownHzCfg, "foregroundFPS") == 0
                        && FrameLimiter.configuredTargetFps(unknownHzCfg) == 30,
                "1-arg startup config preserves explicit 30 FPS when monitor refresh rate is unknown");

        config.setVsync(true);
        config.setMaxFramePerSecond(240);
        var cfg = MainLoader.createApplicationConfiguration(config, 120);
        check((int) field(cfg, "foregroundFPS") == 0
                        && FrameLimiter.configuredTargetFps(cfg) == 240,
                "Legacy property restores previous double-limited behavior");
    }

    private static Object field(Lwjgl3ApplicationConfiguration instance, String name) throws Exception {
        for (Class<?> type = instance.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(instance);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
