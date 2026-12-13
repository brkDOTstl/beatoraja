package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;

/** Verifies bit-for-bit parity between LaneRenderer's pre-extracted speed path and the original full timeline scan. */
public final class LaneSpeedFastPathTest {
    public static void main(String[] args) throws Exception {
        testNoSpeedChart();
        testSpeedChangesAndStops();
        testReinitClearsSpeedCache();
        testUnsafeAllocatedFallback();
        testNonMonotonicFallback();
        System.out.println("LaneSpeedFastPathTest passed (no-speed O(1), #SPEED/STOP/duplicate parity, reinit, fallback)");
    }

    private static LaneRenderer newRenderer() throws Exception {
        var renderer = KeyboardQueueTestSupport.allocate(LaneRenderer.class);
        var playerConfig = new PlayerConfig();
        playerConfig.setShowjudgearea(false);
        var playConfig = new PlayConfig();
        playConfig.setHispeed(1.0f);
        playConfig.setLanecover(0.0f);
        playConfig.setFixhispeed(PlayConfig.FIX_HISPEED_OFF);
        KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "config", playerConfig);
        KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "playconfig", playConfig);
        return renderer;
    }

    private static BMSModel modelOf(TimeLine[] tls) {
        var model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setBpm(120);
        model.setAllTimeLine(tls);
        return model;
    }

    private static TimeLine tl(double section, long microtime) {
        var line = new TimeLine(section, microtime, Mode.BEAT_7K.key);
        line.setBPM(120);
        line.setScroll(1.0);
        line.setNote(0, new NormalNote(1));
        return line;
    }

    private static int findNextTimeline(TimeLine[] tls, long microtime) {
        int next = 0;
        while (next < tls.length && tls[next].getMicroTime() <= microtime) {
            next++;
        }
        return next;
    }

    private static void assertBitExact(LaneRenderer renderer, TimeLine[] tls, long microtime, String label) {
        int next = findNextTimeline(tls, microtime);
        double fast = renderer.getCurrentSpeed(microtime, next, true);
        double legacy = renderer.getCurrentSpeed(microtime, next, false);
        check(Double.doubleToLongBits(fast) == Double.doubleToLongBits(legacy),
                label + " at " + microtime + "us: fast=" + fast + " legacy=" + legacy);
    }

    private static void testNoSpeedChart() throws Exception {
        var renderer = newRenderer();
        var tls = new TimeLine[5000];
        for (int i = 0; i < tls.length; i++) {
            tls[i] = tl(i * 0.25, i * 500_000L);
        }
        renderer.init(modelOf(tls));
        for (long t : new long[] {0L, 1_234_567L, 1_250_000_000L, 2_499_500_000L, 3_000_000_000L}) {
            assertBitExact(renderer, tls, t, "no-speed");
            check(renderer.getCurrentSpeed(t, findNextTimeline(tls, t), true) == 1.0, "no-speed returns 1.0");
        }
    }

    private static void testSpeedChangesAndStops() throws Exception {
        var renderer = newRenderer();
        // Includes: before first #SPEED, exact boundary, STOP pause during transition,
        // duplicate timestamp #SPEED entries, equal-section degenerate pair, and post-last #SPEED.
        var tls = new TimeLine[] {
                tl(0.0, 0L),
                tl(0.5, 1_000_000L),
                tl(1.0, 2_000_000L), // speed 2.0
                tl(1.5, 3_000_000L), // STOP 500ms
                tl(2.0, 4_500_000L), // speed 0.5
                tl(2.5, 5_500_000L), // duplicate timestamp 1 -> speed 1.25
                tl(2.5, 5_500_000L), // duplicate timestamp 2 -> speed 3.0
                tl(3.0, 6_500_000L), // speed 0.75
                tl(4.0, 8_500_000L)
        };
        tls[2].setSpeedObj(2.0);
        tls[3].setStop(500_000L);
        tls[4].setSpeedObj(0.5);
        tls[5].setSpeedObj(1.25);
        tls[6].setSpeedObj(3.0);
        tls[7].setSpeedObj(0.75);

        renderer.init(modelOf(tls));
        for (long t = -100_000L; t <= 9_000_000L; t += 125_000L) {
            assertBitExact(renderer, tls, t, "speed-sweep");
        }
        // Explicitly test exact timestamps and +/-1 us edges around boundaries & STOP.
        for (long boundary : new long[] {0L, 1_000_000L, 2_000_000L, 3_000_000L, 3_500_000L, 4_500_000L, 5_500_000L, 6_500_000L}) {
            assertBitExact(renderer, tls, boundary - 1, "edge-before");
            assertBitExact(renderer, tls, boundary, "edge-exact");
            assertBitExact(renderer, tls, boundary + 1, "edge-after");
        }
    }

    private static void testReinitClearsSpeedCache() throws Exception {
        var renderer = newRenderer();
        var withSpeed = new TimeLine[] {tl(0.0, 0L), tl(1.0, 2_000_000L)};
        withSpeed[0].setSpeedObj(2.5);
        withSpeed[1].setSpeedObj(0.5);
        renderer.init(modelOf(withSpeed));
        check(renderer.getCurrentSpeed(1_000_000L, 1, true) == 1.5, "first init uses speed");

        var withoutSpeed = new TimeLine[] {tl(0.0, 0L), tl(1.0, 2_000_000L)};
        renderer.init(modelOf(withoutSpeed));
        check(renderer.getCurrentSpeed(1_000_000L, 1, true) == 1.0, "reinit clears stale speedTimelines");
    }

    private static void testUnsafeAllocatedFallback() throws Exception {
        var renderer = KeyboardQueueTestSupport.allocate(LaneRenderer.class);
        var tls = new TimeLine[] {tl(0.0, 0L), tl(1.0, 2_000_000L)};
        tls[0].setSpeedObj(2.0);
        tls[1].setSpeedObj(4.0);
        KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "timelines", tls);
        // speedTimelines remains null; must safely fall back to full scan without NPE.
        assertBitExact(renderer, tls, 1_000_000L, "unsafe-null-cache");
        check(renderer.getCurrentSpeed(1_000_000L, 1, true) == 3.0, "unsafe fallback matches interpolation");
    }

    private static void testNonMonotonicFallback() throws Exception {
        var renderer = newRenderer();
        var tls = new TimeLine[] {
                tl(0.0, 0L),
                tl(1.0, 3_000_000L),
                tl(1.5, 2_000_000L), // out-of-order timestamp
                tl(2.0, 4_000_000L)
        };
        tls[1].setSpeedObj(2.0);
        tls[2].setSpeedObj(0.5);
        tls[3].setSpeedObj(1.5);
        renderer.init(modelOf(tls));
        for (long t : new long[] {0L, 1_000_000L, 2_000_000L, 2_500_000L, 3_000_000L, 3_500_000L, 4_500_000L}) {
            assertBitExact(renderer, tls, t, "non-monotonic");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
