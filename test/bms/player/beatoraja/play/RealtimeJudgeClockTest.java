package bms.player.beatoraja.play;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.play.KeyboardJudgeCompatibilityTest.Fixture;
import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

/** Verifies Phase 2B realtime play clock decoupling, playspeed continuity, instant event wakeup, and parity. */
public final class RealtimeJudgeClockTest {

    private static final String CHART = """
            #PLAYER 1
            #BPM 120
            #RANK 2
            #TOTAL 84
            #WAV01 silent.wav
            #00111:01
            #00112:01
            #00219:01
            """;

    public static void main(String[] args) throws Exception {
        testRenderSnapshotFrozenWhileRealtimeAdvances();
        testPlaySpeedRateChangesMonotonic();
        testClearAndOptOutFallback();
        testReplayClockWithShortTaps();
        testJudgeThreadEventDrivenWakeupWithoutRenderFrames();
        testWakeListenerInvokedOutsideLock();
        System.out.println("RealtimeJudgeClockTest passed (render decoupling, playspeed continuity, instant event wakeup, opt-out & parity)");
    }

    private static void testRenderSnapshotFrozenWhileRealtimeAdvances() {
        System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
        AtomicLong fakeNanos = new AtomicLong(1_000_000_000L);
        TimerManager timer = new TimerManager(fakeNanos::get);
        timer.setMainState(null);

        // Render frame at +100ms starts TIMER_PLAY with starttimeoffset = 500ms
        fakeNanos.addAndGet(100_000_000L);
        timer.update();
        long micronow = timer.getNowMicroTime();
        timer.setMicroTimer(TIMER_PLAY, micronow - 500_000L);
        timer.startPlayClock(micronow, 500_000L, 100);

        check(timer.hasRealtimePlayClock(), "Realtime play clock should be active");
        check(timer.getNowMicroTime(TIMER_PLAY) == 500_000L, "Frame snapshot at start is 500ms");
        check(timer.getRealtimePlayMicroTime() == 500_000L, "Realtime play time at start is 500ms");

        // Advance real clock by 4.250ms WITHOUT calling timer.update() (simulating 120Hz VSync / render hitch)
        fakeNanos.addAndGet(4_250_000L);
        check(timer.getNowMicroTime(TIMER_PLAY) == 500_000L,
                "Skin frame snapshot must remain frozen between render frames");
        check(timer.getRealtimePlayMicroTime() == 504_250L,
                "Realtime play clock must advance to 504250us without render frame, got " + timer.getRealtimePlayMicroTime());

        // Advance to 50ms hitch without render update
        fakeNanos.addAndGet(45_750_000L);
        check(timer.getRealtimePlayMicroTime() == 550_000L,
                "Realtime play clock must track full 50ms hitch, got " + timer.getRealtimePlayMicroTime());

        // Now render thread catches up; both frame snapshot and realtime clock agree exactly!
        timer.update();
        check(timer.getNowMicroTime(TIMER_PLAY) == 550_000L, "Frame snapshot catches up to 550ms");
        check(timer.getRealtimePlayMicroTime() == 550_000L, "Realtime clock matches frame snapshot exactly");
    }

    private static void testPlaySpeedRateChangesMonotonic() {
        System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
        AtomicLong fakeNanos = new AtomicLong(5_000_000_000L);
        TimerManager timer = new TimerManager(fakeNanos::get);
        timer.setMainState(null);
        timer.update();
        timer.setMicroTimer(TIMER_PLAY, 0L);
        timer.startPlayClock(0L, 0L, 100);

        // 10ms at 100% -> 10_000us
        fakeNanos.addAndGet(10_000_000L);
        check(timer.getRealtimePlayMicroTime() == 10_000L, "10ms at 100%");

        // Switch to 200% fast-forward for 10ms -> +20_000us = 30_000us
        timer.updatePlayClockRate(200);
        fakeNanos.addAndGet(10_000_000L);
        check(timer.getRealtimePlayMicroTime() == 30_000L, "10ms at 200%, got " + timer.getRealtimePlayMicroTime());

        // Switch to 50% slow-mo for 10ms -> +5_000us = 35_000us
        timer.updatePlayClockRate(50);
        fakeNanos.addAndGet(10_000_000L);
        check(timer.getRealtimePlayMicroTime() == 35_000L, "10ms at 50%, got " + timer.getRealtimePlayMicroTime());

        // Switch to 0% pause for 20ms -> stays 35_000us
        timer.updatePlayClockRate(0);
        fakeNanos.addAndGet(20_000_000L);
        check(timer.getRealtimePlayMicroTime() == 35_000L, "20ms at 0%, got " + timer.getRealtimePlayMicroTime());

        // Back to 100% for 5ms -> 40_000us
        timer.updatePlayClockRate(100);
        fakeNanos.addAndGet(5_000_000L);
        check(timer.getRealtimePlayMicroTime() == 40_000L, "5ms back at 100%, got " + timer.getRealtimePlayMicroTime());
    }

    private static void testClearAndOptOutFallback() {
        AtomicLong fakeNanos = new AtomicLong(2_000_000_000L);
        TimerManager timer = new TimerManager(fakeNanos::get);
        timer.setMainState(null);
        timer.update();
        timer.setMicroTimer(TIMER_PLAY, 0L);
        timer.startPlayClock(0L, 0L, 100);

        fakeNanos.addAndGet(12_000_000L); // 12ms real time, frame snapshot still 0
        System.setProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY, "false");
        try {
            check(!timer.hasRealtimePlayClock(), "Opt-out disables realtime play clock");
            check(timer.getRealtimePlayMicroTime() == 0L,
                    "Opt-out must fall back to frozen frame snapshot getNowMicroTime(TIMER_PLAY)");
        } finally {
            System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
        }

        check(timer.hasRealtimePlayClock(), "Re-enabled after clearing opt-out");
        timer.setTimerOff(TIMER_PLAY);
        check(!timer.hasRealtimePlayClock(), "setTimerOff(TIMER_PLAY) must clear realtime anchor");
    }

    private static BMSModel decodeChart() throws Exception {
        BMSModel model = new BMSDecoder(BMSModel.LNTYPE_LONGNOTE)
                .decode(CHART.getBytes(StandardCharsets.US_ASCII), "realtime.bme", false, new int[0]);
        check(model != null && model.getMode() == Mode.BEAT_7K, "Expected 7K model");
        BMSPlayerRule.validate(model);
        return model;
    }

    private static void testReplayClockWithShortTaps() throws Exception {
        // Two keys pressed and released one millisecond apart inside a single 120 Hz frame.
        // A legacy slot sees only the release. FIFO keys keep both edges at their original times.
        replayShortTaps(null, null, null, 0, false);
        replayShortTaps(new int[]{0}, null, null, 2, false);
        replayShortTaps(null, new int[]{0}, new int[]{1}, 4, true);
    }

    private static void replayShortTaps(int[] keyboard, int[] controller, int[] mouse, int expectedEx, boolean useRealtime)
            throws Exception {
        var model = decodeChart();
        var f = new Fixture(model, false);
        f.input.beginInputJudge(keyboard, controller, mouse, true);
        var log = new KeyInputLog[]{
                new KeyInputLog(1_963_000L, 0, true), new KeyInputLog(1_963_000L, 1, true),
                new KeyInputLog(1_964_000L, 0, false), new KeyInputLog(1_964_000L, 1, false)
        };
        long[] frames = {1_999_000L, 2_008_333L, 4_100_000L, 20_000_000L};
        long[] realtime = {1_999_000L, 2_000_000L, 2_001_000L, 4_100_000L, 20_000_000L};
        var reads = new AtomicInteger();
        var timer = new TimerManager(() -> realtime[reads.getAndIncrement()] * 1000L) {
            int frame;
            @Override public long getNowMicroTime(int id) {
                return id == TIMER_PLAY ? frames[frame++] : super.getNowMicroTime(id);
            }
        };
        timer.setMicroTimer(TIMER_PLAY, 0L);
        timer.startPlayClock(0L, 0L, 100);
        KeyboardQueueTestSupport.set(f.player, MainState.class, "timer", timer);
        var processor = new KeyInputProccessor(f.player, new LaneProperty(model.getMode()));
        processor.new JudgeThread(model.getAllTimeLines(), log, 37).run();
        var score = new IRScoreData(f.judge.getScoreData());
        check(score.getExscore() == expectedEx, "Short replay taps expected EX " + expectedEx
                + ", got " + score.getExscore());
        check((reads.get() > 0) == useRealtime, "Only fully queued replays can use the realtime clock");
    }

    private static void testJudgeThreadEventDrivenWakeupWithoutRenderFrames() throws Exception {
        System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
        BMSModel model = decodeChart();
        var chart = BMSPlayerRule.ChartParameters.fromBms(model);

        Fixture live = new Fixture(model, false, BMSPlayerRule.Beatoraja_7, chart, GrooveGauge.NORMAL);
        new BMSPlayer.PlayerProperty(null, live.judge, live.gauge, null);
        live.judge.init(model, live.resource);
        live.input.beginInputJudge(new int[] { 0, 1, 6 }, null, null, false);

        // Frozen render snapshot at t=0, while real monotonic clock advances freely!
        AtomicLong fakeNanos = new AtomicLong(10_000_000_000L);
        TimerManager timer = new TimerManager(fakeNanos::get);
        timer.setMainState(null);
        timer.update();
        timer.setMicroTimer(TIMER_PLAY, 0L);
        timer.startPlayClock(0L, 0L, 100);
        KeyboardQueueTestSupport.set(live.player, MainState.class, "timer", timer);

        var processor = new KeyInputProccessor(live.player, new LaneProperty(model.getMode()));
        var judgeThread = processor.new JudgeThread(model.getAllTimeLines(), null, 0);
        judgeThread.start();
        try {
            // Advance real clock to note 1 (measure 1 @ 120 BPM = 2_000_000us) WITHOUT calling timer.update()!
            fakeNanos.addAndGet(2_000_000_000L);
            live.input.keyboardKeyChanged(2_000_000L, 0, true);
            live.input.keyboardKeyChanged(2_001_000L, 1, true);

            long waitStart = System.nanoTime();
            while (live.judge.getPastNotes() < 2 && (System.nanoTime() - waitStart) < 1_000_000_000L) {
                Thread.sleep(1);
            }
            check(live.judge.getPastNotes() == 2,
                    "JudgeThread must settle both notes while render snapshot stays frozen at 0ms, got pastNotes="
                            + live.judge.getPastNotes());
            check(timer.getNowMicroTime(TIMER_PLAY) == 0L,
                    "Render snapshot must still be frozen at 0 during decoupled judgment");

            // Advance to note 3 (measure 2, key 6 = 4_000_000us) and send delayed press (+10ms)
            fakeNanos.addAndGet(2_010_000_000L);
            live.input.keyboardKeyChanged(4_010_000L, 6, true);

            waitStart = System.nanoTime();
            while (live.judge.getPastNotes() < 3 && (System.nanoTime() - waitStart) < 1_000_000_000L) {
                Thread.sleep(1);
            }
            check(live.judge.getPastNotes() == 3, "Expected all 3 notes judged, got " + live.judge.getPastNotes());

            // Advance past end-of-song margin so JudgeThread finishes naturally
            fakeNanos.addAndGet(20_000_000_000L);
            judgeThread.join(2000);
            check(!judgeThread.isAlive(), "JudgeThread must terminate cleanly after lasttime");
        } finally {
            judgeThread.interrupt();
            judgeThread.join(1000);
        }

        // Compare final IRScoreData against synchronous frame-stepped reference on a fresh model with identical edges!
        BMSModel refModel = decodeChart();
        var refChart = BMSPlayerRule.ChartParameters.fromBms(refModel);
        Fixture ref = new Fixture(refModel, false, BMSPlayerRule.Beatoraja_7, refChart, GrooveGauge.NORMAL);
        new BMSPlayer.PlayerProperty(null, ref.judge, ref.gauge, null);
        ref.judge.init(refModel, ref.resource);
        ref.input.beginInputJudge(new int[] { 0, 1, 6 }, null, null, false);
        ref.input.keyboardKeyChanged(2_000_000L, 0, true);
        ref.input.keyboardKeyChanged(2_001_000L, 1, true);
        ref.judge.update(2_008_333L);
        ref.input.keyboardKeyChanged(4_010_000L, 6, true);
        ref.judge.update(4_020_000L);
        ref.judge.update(20_000_000L);

        live.judge.completeScoreStatistics();
        ref.judge.completeScoreStatistics();
        IRScoreData liveIr = new IRScoreData(live.judge.getScoreData());
        IRScoreData refIr = new IRScoreData(ref.judge.getScoreData());
        check(liveIr.getExscore() == refIr.getExscore()
                && liveIr.maxcombo == refIr.maxcombo
                && liveIr.epg == refIr.epg && liveIr.lpg == refIr.lpg
                && liveIr.egr == refIr.egr && liveIr.lgr == refIr.lgr,
                "Realtime JudgeThread IR score must match synchronous reference: liveEX=" + liveIr.getExscore()
                        + " refEX=" + refIr.getExscore());
    }

    private static void testWakeListenerInvokedOutsideLock() {
        JudgeEventQueue queue = new JudgeEventQueue();
        queue.begin(new int[] { 0 }, new boolean[256]);
        AtomicInteger wakes = new AtomicInteger();
        queue.setWakeListener(() -> {
            check(!Thread.holdsLock(queue), "wakeListener must NOT be invoked while holding JudgeEventQueue monitor");
            wakes.incrementAndGet();
        });
        queue.offer(0, true, 1000L);
        queue.offer(1, true, 1000L); // unqueued key -> no wake
        check(wakes.get() == 1, "Expected exactly 1 wake for queued key, got " + wakes.get());
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
