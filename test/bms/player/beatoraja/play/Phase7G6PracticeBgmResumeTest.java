package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.BMSModelUtils;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig.FrequencyType;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.audio.BytePCM;
import bms.player.beatoraja.audio.FloatPCM;
import bms.player.beatoraja.audio.PCM;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.MemPcmDriver;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.MixerDispatch;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.MixerHandle;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.NonPcmDriver;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.NormalPlayCall;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.ResumedPlayCall;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport.SliceEntry;
import bms.player.beatoraja.audio.ShortDirectPCM;
import bms.player.beatoraja.audio.ShortPCM;
import bms.player.beatoraja.audio.TimeStretchProcessor;
import bms.player.beatoraja.pattern.PracticeModifier;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Phase 7G.6 / Option B (T779): Practice mode mid-chart BGM &amp; slice resume regression suite.
 *
 * <p>Covers:
 * 1) {@link KeySoundProcessor} mid-chart BGM &amp; slice resume across {@link FrequencyType#FREQUENCY}
 *    and {@link FrequencyType#SPEED} at 80% / 100% / 125%, last-trigger suppression, exact-end skip,
 *    -1/0/+1us boundary, {@code starttime <= 0}, restart idempotency / zero model mutation,
 *    no-future-notes tail exit, quick stop/restart race safety, legacy {@link Proxy}, and non-PCM drivers.
 * 2) {@link bms.player.beatoraja.audio.AbstractAudioDriver} {@code resumedVoices} lifecycle &amp;
 *    {@link bms.player.beatoraja.audio.AudioMixer} sample-exact PCM rendering.
 * 3) All 4 {@link PCM#slice(long, long)} subclasses ({@link BytePCM}, {@link ShortPCM},
 *    {@link ShortDirectPCM}, {@link FloatPCM}) across 8000 / 44100 / 48000 Hz.
 */
public final class Phase7G6PracticeBgmResumeTest {

    private static final int SR = 8_000;
    private static final long SEC = 1_000_000L;
    private static final float FEPS = 1e-6f;
    private static int checks;

    public static void main(String[] args) throws Exception {
        testSection1KeySoundProcessorMidChartResume();
        testSection2AbstractAudioDriverAndMixerLifecycle();
        testSection3AllFourPcmSliceSubclasses();
        System.out.println("Phase7G6PracticeBgmResumeTest passed (3/3 sections, checks=" + checks + ")");
    }

    // =========================================================================
    // Section 1: KeySoundProcessor mid-chart BGM & slice resume (T779 matrix)
    // =========================================================================

    private static void testSection1KeySoundProcessorMidChartResume() throws Exception {
        // 1a) Full T779 matrix across 80%, 100%, 125% for BOTH FrequencyType.FREQUENCY and FrequencyType.SPEED
        for (FrequencyType freqType : new FrequencyType[]{FrequencyType.FREQUENCY, FrequencyType.SPEED}) {
            for (int rate : new int[]{80, 100, 125}) {
                verifyT779Matrix(freqType, rate);
            }
        }

        // 1b) Full (non-sliced: start=0, dur=0) pre-start BG note resumes via wavmap[id]
        verifyFullWavPreStartResume();

        // 1c) -1us / 0us / +1us boundary around starttime
        verifyStarttimeBoundaryDeltas();

        // 1d) starttime <= 0 (0L and -500_000L) completely skips pre-start scan
        verifyZeroAndNegativeStarttimeSkipPreStartScan();

        // 1e) Restart idempotency & zero BMSModel/Note mutation
        verifyRestartIdempotencyAndZeroModelMutation();

        // 1f) Pre-start ringing note with ZERO future BG notes dispatches then exits cleanly without spinning
        verifyNoFutureNotesTailAndWaitBeforeStarttime();

        // 1g) Quick restart & stopBGPlay() mid-dispatch exits cleanly with zero stuck threads
        verifyMidDispatchStopAndQuickRestart();

        // 1h) Legacy Proxy stub (returns 0L/false/null) behaves cleanly without crash or bad offset
        verifyLegacyProxyCompatibility();

        // 1i) Non-PCM AbstractAudioDriver (Sound-like) returns 0L / false cleanly with zero fallback play
        verifyNonPcmAbstractAudioDriver();
    }

    private static void verifyT779Matrix(FrequencyType freqType, int rate) throws Exception {
        BMSModel model = buildT779Chart();
        final long startMs = 5_000L;
        final long endMs = 8_000L;
        final float rateF = rate / 100f;
        if (rate != 100) {
            BMSModelUtils.changeFrequency(model, rateF);
        }
        Note movedKeyBefore = model.getAllTimeLines()[1].getNote(0);
        new PracticeModifier(startMs * 100 / rate, endMs * 100 / rate, AbstractGrooveGauge.NORMAL).modify(model);

        final long starttime = (startMs - 1_000L) * 100L / rate * 1_000L;
        final long expectedStarttime = Math.round(4.0 * SEC / rateF);
        check(starttime == expectedStarttime,
                freqType + " rate=" + rate + " starttime=" + starttime + " expected=" + expectedStarttime);

        TimeLine[] lines = model.getAllTimeLines();
        check(lines[1].getNote(0) == null && lines[1].getBackGroundNotes()[0] == movedKeyBefore
                        && movedKeyBefore.getLayeredNotes().length == 1,
                "PracticeModifier moved pre-range key note + layer to BGM");
        check(lines[5].getNote(0) != null && lines[5].getNote(0).getWav() == 8,
                "WAV #8 stays active key note inside practice range");
        check(lines[6].getNote(0) == null,
                "WAV #9 after practice range moved to BGM");

        try (MemPcmDriver driver = buildT779Driver(freqType, rateF)) {
            if (freqType == FrequencyType.SPEED && rate != 100) {
                // Verify WSOLA duration cap protects WAV #10 against ~1-hop padding
                Note w10 = lines[0].getBackGroundNotes()[2];
                check(w10.getWav() == 10, "WAV #10 on timeline 0");
                long expectedLogical = Math.round(3L * SEC / (double) rateF);
                long reported = driver.getNoteDurationMicros(w10);
                check(reported == expectedLogical,
                        "SPEED rate=" + rate + " WAV #10 duration capped to logical " + expectedLogical
                                + ", got " + reported);
                driver.clearLogs();
            }

            AtomicLong clock = new AtomicLong(20L * SEC);
            KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);
            runToCompletion(proc, model, starttime, 2_000L);

            // Expected elapsed offsets passed to playResumed
            final long expElapsed1 = (freqType == FrequencyType.FREQUENCY)
                    ? 3L * SEC
                    : Math.round(3.0 * SEC / rateF);
            final long expElapsed2 = (freqType == FrequencyType.FREQUENCY)
                    ? 2L * SEC
                    : Math.round(2.0 * SEC / rateF);
            final long expElapsed4 = (freqType == FrequencyType.FREQUENCY)
                    ? 2L * SEC
                    : Math.round(2.0 * SEC / rateF);

            // Exactly 3 resumed voices: WAV #1, #2, #4
            check(driver.resumedPlayCalls.size() == 3,
                    freqType + " rate=" + rate + " expected 3 resumed calls, got " + driver.resumedPlayCalls);
            ResumedPlayCall r1 = findResumed(driver.resumedPlayCalls, 1);
            ResumedPlayCall r2 = findResumed(driver.resumedPlayCalls, 2);
            ResumedPlayCall r4 = findResumed(driver.resumedPlayCalls, 4);
            check(r1 != null && r1.dispatched() && r1.elapsedMicros() == expElapsed1 && r1.bus() == AudioBus.BG,
                    freqType + " rate=" + rate + " WAV #1 resumed mismatch: " + r1);
            check(r2 != null && r2.dispatched() && r2.elapsedMicros() == expElapsed2
                            && r2.noteStart() == SEC && r2.noteDur() == 4L * SEC && r2.bus() == AudioBus.BG,
                    freqType + " rate=" + rate + " WAV #2 resumed mismatch: " + r2);
            check(r4 != null && r4.dispatched() && r4.elapsedMicros() == expElapsed4
                            && r4.noteStart() == 2L * SEC && r4.noteDur() == 5L * SEC && r4.bus() == AudioBus.BG,
                    freqType + " rate=" + rate + " WAV #4 resumed mismatch: " + r4);

            // WAV #3 (earlier long + newer short ended before starttime) MUST be suppressed
            check(findResumed(driver.resumedPlayCalls, 3) == null && countNormal(driver.normalPlayCalls, 3) == 0,
                    freqType + " rate=" + rate + " WAV #3 must be suppressed");

            // WAV #10 (ends exactly AT starttime) MUST be skipped
            check(findResumed(driver.resumedPlayCalls, 10) == null && countNormal(driver.normalPlayCalls, 10) == 0,
                    freqType + " rate=" + rate + " WAV #10 ending at starttime must be skipped");

            // WAV #6 (== starttime), #7 (> starttime), #9 (> endtime moved to BG) dispatched normally ONCE via play(...)
            check(driver.normalPlayCalls.size() == 3,
                    freqType + " rate=" + rate + " expected 3 normal play calls (#6,#7,#9), got " + driver.normalPlayCalls);
            check(countNormal(driver.normalPlayCalls, 6) == 1 && findResumed(driver.resumedPlayCalls, 6) == null,
                    freqType + " rate=" + rate + " WAV #6 dispatched normally once");
            check(countNormal(driver.normalPlayCalls, 7) == 1 && findResumed(driver.resumedPlayCalls, 7) == null,
                    freqType + " rate=" + rate + " WAV #7 dispatched normally once");
            check(countNormal(driver.normalPlayCalls, 9) == 1 && findResumed(driver.resumedPlayCalls, 9) == null,
                    freqType + " rate=" + rate + " WAV #9 dispatched normally once");
            for (NormalPlayCall nc : driver.normalPlayCalls) {
                check(nc.bus() == AudioBus.BG, freqType + " rate=" + rate + " normal BGM bus must be BG: " + nc);
            }

            // WAV #8 (in-range active key note) untouched
            check(countNormal(driver.normalPlayCalls, 8) == 0 && findResumed(driver.resumedPlayCalls, 8) == null,
                    freqType + " rate=" + rate + " WAV #8 active key note must stay untouched");

            // For FREQUENCY mode, verify exact PCM tail start/len on AudioMixer dispatches
            if (freqType == FrequencyType.FREQUENCY) {
                MixerDispatch d1 = findDispatchByChannel(driver.mixerDispatches, channel(1, 0));
                MixerDispatch d2 = findDispatchByChannel(driver.mixerDispatches, channel(2, 0));
                MixerDispatch d4 = findDispatchByChannel(driver.mixerDispatches, channel(4, 0));
                check(d1 != null && d1.start() == 3 * SR && d1.len() == 5 * SR,
                        "FREQ rate=" + rate + " WAV #1 tail start/len mismatch: " + d1);
                check(d2 != null && d2.start() == 3 * SR && d2.len() == 2 * SR,
                        "FREQ rate=" + rate + " WAV #2 slice tail start/len mismatch: " + d2);
                check(d4 != null && d4.start() == 4 * SR && d4.len() == 3 * SR,
                        "FREQ rate=" + rate + " WAV #4 layer slice tail start/len mismatch: " + d4);
            }
        }
    }

    private static void verifyFullWavPreStartResume() throws Exception {
        BMSModel model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setBpm(120);
        TimeLine tl0 = line(SEC);
        tl0.addBackGroundNote(note(1, 0, 0)); // full wavmap[1] entry (no slice)
        TimeLine tl1 = line(5L * SEC);
        tl1.addBackGroundNote(note(6, 0, 0));
        model.setAllTimeLine(new TimeLine[]{tl0, tl1});

        try (MemPcmDriver driver = new MemPcmDriver(SR, 8, 1)) {
            PCM<?>[] wavs = new PCM<?>[8];
            wavs[1] = synthSignal(1, 8 * SR);
            wavs[6] = synthSignal(6, SR);
            driver.installAssets(wavs, new SliceEntry[8][], 1.0f);

            AtomicLong clock = new AtomicLong(10L * SEC);
            KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);
            runToCompletion(proc, model, 4L * SEC, 1_500L);

            check(driver.resumedPlayCalls.size() == 1 && driver.resumedPlayCalls.get(0).wav() == 1
                            && driver.resumedPlayCalls.get(0).elapsedMicros() == 3L * SEC
                            && driver.resumedPlayCalls.get(0).dispatched(),
                    "Full wavmap pre-start note resumed at 3s: " + driver.resumedPlayCalls);
            MixerDispatch d1 = findDispatchByChannel(driver.mixerDispatches, channel(1, 0));
            check(d1 != null && d1.start() == 3 * SR && d1.len() == 5 * SR,
                    "Full wavmap tail start/len exact: " + d1);
            check(driver.normalPlayCalls.size() == 1 && driver.normalPlayCalls.get(0).wav() == 6,
                    "Future normal note #6 dispatched once");
        }
    }

    private static void verifyStarttimeBoundaryDeltas() throws Exception {
        final long starttime = 4L * SEC;
        for (long delta : new long[]{-1L, 0L, +1L}) {
            BMSModel model = new BMSModel();
            model.setMode(Mode.BEAT_7K);
            model.setBpm(120);
            TimeLine tl = line(starttime + delta);
            tl.addBackGroundNote(note(1, 0, 0));
            model.setAllTimeLine(new TimeLine[]{tl});

            try (MemPcmDriver driver = new MemPcmDriver(SR, 8, 1)) {
                PCM<?>[] wavs = new PCM<?>[4];
                wavs[1] = synthSignal(1, 8 * SR);
                driver.installAssets(wavs, new SliceEntry[4][], 1.0f);

                AtomicLong clock = new AtomicLong(5L * SEC);
                KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);
                runToCompletion(proc, model, starttime, 1_500L);

                if (delta < 0L) {
                    check(driver.resumedPlayCalls.size() == 1
                                    && driver.resumedPlayCalls.get(0).elapsedMicros() == 1L
                                    && driver.resumedPlayCalls.get(0).dispatched()
                                    && driver.normalPlayCalls.isEmpty(),
                            "delta=-1us must route to playResumed(elapsed=1us) and NOT play()");
                } else {
                    check(driver.resumedPlayCalls.isEmpty()
                                    && driver.normalPlayCalls.size() == 1
                                    && driver.normalPlayCalls.get(0).wav() == 1,
                            "delta=" + delta + "us must route to normal play() and NOT playResumed()");
                }
            }
        }
    }

    private static void verifyZeroAndNegativeStarttimeSkipPreStartScan() throws Exception {
        BMSModel model = buildT779Chart();
        new PracticeModifier(5_000L, 8_000L, AbstractGrooveGauge.NORMAL).modify(model);

        for (long starttime : new long[]{0L, -500_000L}) {
            try (MemPcmDriver driver = buildT779Driver(FrequencyType.FREQUENCY, 1.0f)) {
                AtomicLong clock = new AtomicLong(20L * SEC);
                KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);
                runToCompletion(proc, model, starttime, 2_000L);

                check(driver.durationQueries.get() == 0,
                        "starttime=" + starttime + " must perform ZERO pre-start duration queries");
                check(driver.resumedPlayCalls.isEmpty(),
                        "starttime=" + starttime + " must perform ZERO playResumed calls");
                // All BG notes dispatched normally: #1, #3 (x2), #10, #2 (with layer #4), #6, #7, #9 => 8 primary BG calls
                check(countNormal(driver.normalPlayCalls, 1) == 1
                                && countNormal(driver.normalPlayCalls, 2) == 1
                                && countNormal(driver.normalPlayCalls, 3) == 2
                                && countNormal(driver.normalPlayCalls, 10) == 1
                                && countNormal(driver.normalPlayCalls, 6) == 1
                                && countNormal(driver.normalPlayCalls, 7) == 1
                                && countNormal(driver.normalPlayCalls, 9) == 1,
                        "starttime=" + starttime + " normal play calls intact: " + driver.normalPlayCalls);
            }
        }
    }

    private static void verifyRestartIdempotencyAndZeroModelMutation() throws Exception {
        BMSModel model = buildT779Chart();
        new PracticeModifier(5_000L, 8_000L, AbstractGrooveGauge.NORMAL).modify(model);
        List<String> snapshotBefore = snapshotModel(model);

        try (MemPcmDriver driver = buildT779Driver(FrequencyType.FREQUENCY, 1.0f)) {
            AtomicLong clock = new AtomicLong(20L * SEC);
            KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);

            runToCompletion(proc, model, 4L * SEC, 2_000L);
            List<ResumedPlayCall> resumed1 = List.copyOf(driver.resumedPlayCalls);
            List<NormalPlayCall> normal1 = List.copyOf(driver.normalPlayCalls);

            driver.clearLogs();
            runToCompletion(proc, model, 4L * SEC, 2_000L);
            List<ResumedPlayCall> resumed2 = List.copyOf(driver.resumedPlayCalls);
            List<NormalPlayCall> normal2 = List.copyOf(driver.normalPlayCalls);

            check(resumed1.equals(resumed2) && normal1.equals(normal2),
                    "Restart at same starttime must produce identical dispatches");
            List<String> snapshotAfter = snapshotModel(model);
            check(snapshotBefore.equals(snapshotAfter),
                    "BMSModel and Notes must NOT be mutated by mid-chart resume");
        }
    }

    private static void verifyNoFutureNotesTailAndWaitBeforeStarttime() throws Exception {
        BMSModel model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setBpm(120);
        TimeLine tl0 = line(SEC);
        tl0.addBackGroundNote(note(1, 0, 0)); // only pre-start BG note, ZERO future notes!
        model.setAllTimeLine(new TimeLine[]{tl0});

        try (MemPcmDriver driver = new MemPcmDriver(SR, 8, 1)) {
            PCM<?>[] wavs = new PCM<?>[4];
            wavs[1] = synthSignal(1, 8 * SR);
            driver.installAssets(wavs, new SliceEntry[4][], 1.0f);

            // Start with clock BEFORE starttime (3s < 4s): must wait without dispatching early,
            // then dispatch once clock hits 4s, and exit cleanly without spinning!
            AtomicLong clock = new AtomicLong(3L * SEC);
            KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0);
            try {
                proc.startBGPlay(model, 4L * SEC);
                Thread worker = proc.currentThreadForTest();
                check(worker != null, "worker started");
                Thread.sleep(35L);
                check(driver.resumedPlayCalls.isEmpty() && worker.isAlive(),
                        "Must NOT dispatch pre-start tail before clock reaches starttime");

                clock.set(4L * SEC);
                proc.notifyPlayClockChanged();
                worker.join(1_500L);
                check(!worker.isAlive(), "Worker with zero future BG notes must exit cleanly after tail dispatch");
                check(driver.resumedPlayCalls.size() == 1
                                && driver.resumedPlayCalls.get(0).wav() == 1
                                && driver.resumedPlayCalls.get(0).elapsedMicros() == 3L * SEC,
                        "Tail dispatched once clock reached starttime: " + driver.resumedPlayCalls);
                check(driver.normalPlayCalls.isEmpty(), "No normal play calls when no future notes");
            } finally {
                proc.stopBGPlay();
            }
        }
    }

    private static void verifyMidDispatchStopAndQuickRestart() throws Exception {
        BMSModel model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setBpm(120);
        TimeLine tl0 = line(SEC);
        tl0.addBackGroundNote(note(1, 0, 0));
        tl0.addBackGroundNote(note(2, 0, 0));
        tl0.addBackGroundNote(note(3, 0, 0));
        TimeLine tl1 = line(4L * SEC);
        tl1.addBackGroundNote(note(6, 0, 0));
        model.setAllTimeLine(new TimeLine[]{tl0, tl1});

        try (MemPcmDriver driver = new MemPcmDriver(SR, 16, 1)) {
            PCM<?>[] wavs = new PCM<?>[8];
            for (int id : new int[]{1, 2, 3, 6}) {
                wavs[id] = synthSignal(id, 8 * SR);
            }
            driver.installAssets(wavs, new SliceEntry[8][], 1.0f);

            // Case A: stopBGPlay() while playGate is held mid-dispatch
            ReentrantLock gate = new ReentrantLock();
            AtomicLong clock = new AtomicLong(5L * SEC);
            KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0, gate);
            CountDownLatch enteredFirst = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            AtomicInteger hookCount = new AtomicInteger();
            driver.onBeforePlayResumed = () -> {
                if (hookCount.incrementAndGet() == 1) {
                    enteredFirst.countDown();
                    try {
                        releaseFirst.await(1, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            };

            proc.startBGPlay(model, 4L * SEC);
            Thread firstWorker = proc.currentThreadForTest();
            check(enteredFirst.await(1_500L, TimeUnit.MILLISECONDS), "entered first playResumed");
            proc.stopBGPlay();
            releaseFirst.countDown();
            firstWorker.join(1_500L);
            check(!firstWorker.isAlive(), "Stopped mid-dispatch worker must exit cleanly");
            check(driver.resumedPlayCalls.size() == 1,
                    "Stopped mid-dispatch worker must not dispatch remaining candidates: " + driver.resumedPlayCalls.size());

            // Case B: rapid back-to-back restart
            driver.onBeforePlayResumed = null;
            driver.clearLogs();
            proc.startBGPlay(model, 4L * SEC);
            Thread t1 = proc.currentThreadForTest();
            proc.startBGPlay(model, 4L * SEC);
            Thread t2 = proc.currentThreadForTest();
            t1.join(1_500L);
            t2.join(1_500L);
            check(!t1.isAlive() && !t2.isAlive(), "Both rapid-restart workers exited cleanly");
            check(countNormal(driver.normalPlayCalls, 6) >= 1, "Latest restarted worker completed dispatch");
            proc.stopBGPlay();
        }
    }

    private static void verifyLegacyProxyCompatibility() throws Exception {
        BMSModel model = buildT779Chart();
        new PracticeModifier(5_000L, 8_000L, AbstractGrooveGauge.NORMAL).modify(model);

        List<Integer> playedWavs = new CopyOnWriteArrayList<>();
        AudioDriver proxy = (AudioDriver) Proxy.newProxyInstance(
                AudioDriver.class.getClassLoader(),
                new Class<?>[]{AudioDriver.class},
                (p, m, a) -> {
                    if ("play".equals(m.getName()) && a != null && a.length >= 1 && a[0] instanceof Note n) {
                        playedWavs.add(n.getWav());
                    }
                    if (m.getReturnType() == long.class) return 0L;
                    if (m.getReturnType() == float.class) return 1.0f;
                    if (m.getReturnType() == boolean.class) return false;
                    return null;
                });

        AtomicLong clock = new AtomicLong(20L * SEC);
        KeySoundProcessor proc = new KeySoundProcessor(proxy, clock::get, () -> 1.0);
        runToCompletion(proc, model, 4L * SEC, 1_500L);

        check(playedWavs.equals(List.of(6, 7, 9)),
                "Legacy Proxy returning 0L/false must dispatch only >=starttime notes without crashing: " + playedWavs);

        // Also all-notes-before-starttime exits cleanly without spinning
        BMSModel preOnly = new BMSModel();
        preOnly.setMode(Mode.BEAT_7K);
        TimeLine tl = line(SEC);
        tl.addBackGroundNote(note(1, 0, 8L * SEC));
        preOnly.setAllTimeLine(new TimeLine[]{tl});
        playedWavs.clear();
        runToCompletion(proc, preOnly, 4L * SEC, 1_500L);
        check(playedWavs.isEmpty(), "Legacy Proxy all-notes-before-starttime dispatches 0 notes and exits");
    }

    private static void verifyNonPcmAbstractAudioDriver() throws Exception {
        NonPcmDriver nonPcm = new NonPcmDriver();
        Note fullNote = note(1, 0, 0);
        Note sliceNote = note(2, SEC, 4L * SEC);
        Object[] wavs = new Object[4];
        wavs[1] = new Object();
        nonPcm.installOpaqueAssets(wavs, sliceNote, new Object(), 2);

        check(nonPcm.getNoteDurationMicros(fullNote) == 0L,
                "Non-PCM AbstractAudioDriver getNoteDurationMicros(full) == 0L");
        check(nonPcm.getNoteDurationMicros(sliceNote) == 0L,
                "Non-PCM AbstractAudioDriver getNoteDurationMicros(slice) == 0L");
        check(!nonPcm.playResumed(fullNote, 1f, 0, AudioBus.BG, 2L * SEC),
                "Non-PCM playResumed(full) returns false");
        check(!nonPcm.playResumed(sliceNote, 1f, 0, AudioBus.BG, SEC),
                "Non-PCM playResumed(slice) returns false");
        check(!nonPcm.playResumed(fullNote, 1f, 0, AudioBus.BG, 0L),
                "Non-PCM playResumed(elapsed=0) returns false");
        check(nonPcm.playReplacingCalls.get() == 0,
                "Non-PCM playResumed must NEVER fall back to playing from offset 0");
    }

    // =========================================================================
    // Section 2: AbstractAudioDriver resumedVoices lifecycle & AudioMixer PCM rendering
    // =========================================================================

    private static void testSection2AbstractAudioDriverAndMixerLifecycle() throws Exception {
        // 2a) playResumed lookup key, driver.volume * volume, channel(id, pitchShift), AudioBus.BG, no layer recursion
        try (MemPcmDriver driver = new MemPcmDriver(SR, 16, 1)) {
            FloatPCM w1 = synthSignal(1, 8 * SR);
            FloatPCM w2 = synthSignal(2, 8 * SR);
            FloatPCM w1Slice = w1.slice(2L * SEC, 4L * SEC);
            FloatPCM w2Slice = w2.slice(SEC, 2L * SEC);
            PCM<?>[] wavs = new PCM<?>[6];
            wavs[1] = w1;
            wavs[2] = w2;
            SliceEntry[][] slices = new SliceEntry[6][];
            slices[1] = new SliceEntry[]{
                    new SliceEntry(note(1, 2L * SEC, 4L * SEC), w1Slice),
                    new SliceEntry(note(1, 6L * SEC, SEC / 2), w1.slice(6L * SEC, SEC / 2))
            };
            slices[2] = new SliceEntry[]{new SliceEntry(note(2, SEC, 2L * SEC), w2Slice)};
            driver.installAssets(wavs, slices, 1.0f);
            driver.setDriverVolume(0.5f);

            // Unregistered slice key returns false & dispatches nothing
            check(!driver.playResumed(note(1, 3_500_000L, 2_500_000L), 1f, 0, AudioBus.BG, 500_000L),
                    "Unregistered slice key returns false");
            check(driver.mixerDispatches.isEmpty(), "Unregistered slice dispatches 0 voices");

            // Elapsed >= duration returns false & dispatches nothing
            check(!driver.playResumed(note(1, 2L * SEC, 4L * SEC), 1f, 0, AudioBus.BG, 4L * SEC),
                    "elapsed == duration returns false");
            check(!driver.playResumed(note(1, 2L * SEC, 4L * SEC), 1f, 0, AudioBus.BG, 4L * SEC + 1),
                    "elapsed > duration returns false");

            // Parent with layered child: playResumed MUST NOT recurse into getLayeredNotes()!
            Note parent = note(1, 2L * SEC, 4L * SEC);
            Note layer = note(2, SEC, 2L * SEC);
            parent.addLayeredNote(layer);

            check(driver.playResumed(parent, 0.4f, 0, AudioBus.BG, 1_500_000L),
                    "playResumed registered slice succeeds");
            check(driver.mixerDispatches.size() == 1,
                    "playResumed must NOT recurse into getLayeredNotes() (expected 1 dispatch, got "
                            + driver.mixerDispatches.size() + ")");
            MixerDispatch d = driver.mixerDispatches.get(0);
            check(d.channel() == channel(1, 0), "channel(1, 0) preserved");
            check(Math.abs(d.volume() - 0.2f) < FEPS, "this.volume * volume (0.5 * 0.4 = 0.2): " + d.volume());
            check(Math.abs(d.pitch() - 1.0f) < FEPS, "pitchShift=0 -> 1.0f");
            check(d.bus() == AudioBus.BG, "AudioBus.BG preserved");
            check(d.start() == 28_000 && d.len() == 20_000,
                    "tail slice start=28000, len=20000: start=" + d.start() + " len=" + d.len());
            check(driver.resumedVoicesView().containsKey(channel(1, 0)),
                    "resumedVoices tracks resumed channel");

            // pitchShift=12 -> channel(2, 12), pitch=2.0f, null bus defaults to AudioBus.KEY
            check(driver.playResumed(layer, 0.8f, 12, null, 500_000L),
                    "playResumed with pitchShift=12 and null bus succeeds");
            MixerDispatch dPitch = driver.mixerDispatches.get(1);
            check(dPitch.channel() == channel(2, 12), "channel(2, 12) preserved");
            check(Math.abs(dPitch.pitch() - 2.0f) < FEPS, "pitchShift=12 -> 2.0f: " + dPitch.pitch());
            check(Math.abs(dPitch.volume() - 0.4f) < FEPS, "this.volume * volume (0.5 * 0.8 = 0.4)");
            check(dPitch.bus() == AudioBus.KEY, "null bus defaults to AudioBus.KEY");

            // elapsed <= 0 clears stale resumedVoices entry on that channel and plays from slice start
            check(driver.playResumed(parent, 1.0f, 0, AudioBus.BG, 0L),
                    "playResumed(elapsed=0) succeeds");
            check(!driver.resumedVoicesView().containsKey(channel(1, 0)),
                    "playResumed(elapsed=0) clears stale resumedVoices entry");
            MixerDispatch dZero = driver.mixerDispatches.get(2);
            check(dZero.start() == 2 * SR && dZero.len() == 4 * SR,
                    "playResumed(elapsed=0) starts at original slice start");
        }

        // 2b) stop((Note) null) stops all resumed BG voices while preserving AudioBus.SYSTEM (channel == -1)
        try (MemPcmDriver driver = new MemPcmDriver(SR, 16, 1)) {
            FloatPCM w1 = synthSignal(1, 8 * SR);
            FloatPCM w2 = synthSignal(2, 8 * SR);
            FloatPCM sys = synthSignal(7, 2 * SR);
            PCM<?>[] wavs = new PCM<?>[4];
            wavs[1] = w1;
            SliceEntry[][] slices = new SliceEntry[4][];
            slices[2] = new SliceEntry[]{new SliceEntry(note(2, SEC, 4L * SEC), w2.slice(SEC, 4L * SEC))};
            driver.installAssets(wavs, slices, 1.0f);

            check(driver.playSystemSound(sys, 1.0f) >= 0, "SYSTEM sound started on channel -1");
            check(driver.playResumed(note(1, 0, 0), 1.0f, 0, AudioBus.BG, 3L * SEC), "resumed full WAV #1");
            check(driver.playResumed(note(2, SEC, 4L * SEC), 1.0f, 0, AudioBus.BG, 2L * SEC), "resumed sliced WAV #2");
            check(driver.resumedVoicesView().size() == 2, "2 resumed voices tracked");

            driver.stop((Note) null);
            check(driver.resumedVoicesView().isEmpty(), "stop((Note)null) clears resumedVoices");
            check(driver.isMixerPlaying(sys), "stop((Note)null) MUST preserve AudioBus.SYSTEM voice");
            float sampleAfterStop = driver.mixFirstSample(1.0f);
            checkFloat(synthValue(7, 0), sampleAfterStop,
                    "After stop((Note)null), ONLY AudioBus.SYSTEM renders");
        }

        // 2c) stop(note), setVolume(note, vol), normal play(note) clearing stale resumedVoices, and dispose()
        try (MemPcmDriver driver = new MemPcmDriver(SR, 16, 1)) {
            FloatPCM w1 = synthSignal(1, 8 * SR);
            FloatPCM w2 = synthSignal(2, 8 * SR);
            PCM<?>[] wavs = new PCM<?>[4];
            wavs[1] = w1;
            wavs[2] = w2;
            SliceEntry[][] slices = new SliceEntry[4][];
            slices[1] = new SliceEntry[]{
                    new SliceEntry(note(1, 2L * SEC, 4L * SEC), w1.slice(2L * SEC, 4L * SEC)),
                    new SliceEntry(note(1, 6L * SEC, SEC / 2), w1.slice(6L * SEC, SEC / 2))
            };
            slices[2] = new SliceEntry[]{new SliceEntry(note(2, SEC, 2L * SEC), w2.slice(SEC, 2L * SEC))};
            driver.installAssets(wavs, slices, 1.0f);

            Note n1 = note(1, 2L * SEC, 4L * SEC);
            Note n2 = note(2, SEC, 2L * SEC);
            check(driver.playResumed(n1, 1.0f, 0, AudioBus.BG, 1_500_000L), "start resumed n1");
            check(driver.playResumed(n2, 1.0f, 0, AudioBus.BG, 500_000L), "start resumed n2");

            // setVolume(n1, 0.25f) scales n1 without altering n2
            driver.setVolume(n1, 0.25f);
            float mixedScaled = driver.mixFirstSample(1.0f);
            float expectedScaled = 0.25f * synthValue(1, 28_000) + synthValue(2, 12_000);
            checkFloat(expectedScaled, mixedScaled,
                    "setVolume(note, 0.25f) updates resumed tail amplitude without affecting other layers");

            // stop(n1) stops n1 tail and removes its resumedVoices entry while n2 continues!
            driver.stop(n1);
            check(!driver.resumedVoicesView().containsKey(channel(1, 0))
                            && driver.resumedVoicesView().containsKey(channel(2, 0)),
                    "stop(n1) removes only n1 from resumedVoices");
            float mixedAfterStopN1 = driver.mixFirstSample(1.0f);
            checkFloat(synthValue(2, 12_004), mixedAfterStopN1,
                    "After stop(n1), resumed n2 continues cleanly at next frame");

            // Normal play(n2, ...) replacing resumed channel clears stale resumedVoices & renders from slice start!
            driver.play(n2, 1.0f, 0, AudioBus.BG);
            check(!driver.resumedVoicesView().containsKey(channel(2, 0)),
                    "Normal play(note) replacing resumed channel clears stale resumedVoices entry");
            float mixedNormalN2 = driver.mixFirstSample(1.0f);
            checkFloat(synthValue(2, SR), mixedNormalN2,
                    "Normal play(n2) renders from slice start (8000), not resumed offset");

            // D2BgmPcm regression parity: replace-one-keep-layer, stop-current-layer-continues, stop-parent-and-child
            driver.stop((Note) null);
            Note parent = note(1, 2L * SEC, 4L * SEC);
            Note child = note(2, SEC, 2L * SEC);
            parent.addLayeredNote(child);
            driver.play(parent, 1f, 0, AudioBus.BG);
            checkFloat(synthValue(1, 2 * SR) + synthValue(2, SR), driver.mixFirstSample(1f), "D2 loaded-pair");
            Note replacement = note(1, 6L * SEC, SEC / 2);
            driver.play(replacement, 1f, 0, AudioBus.KEY);
            checkFloat(synthValue(1, 6 * SR) + synthValue(2, SR + 4), driver.mixFirstSample(1f),
                    "D2 replace-one-keep-layer");
            driver.stop(replacement);
            checkFloat(synthValue(2, SR + 8), driver.mixFirstSample(1f), "D2 stop-current-layer-continues");
            driver.stop(parent);
            checkFloat(0f, driver.mixFirstSample(1f), "D2 stop-parent-and-child");

            // A3 (#leads #904 P3): if playReplacing throws during playResumed, resumedVoices must stay clean!
            driver.failPlayReplacing = true;
            boolean okAfterThrow = driver.playResumed(n1, 1.0f, 0, AudioBus.BG, 1_000_000L);
            driver.failPlayReplacing = false;
            check(!okAfterThrow, "playResumed returns false when playReplacing throws");
            check(driver.resumedVoicesView().isEmpty(),
                    "playResumed throwing in playReplacing MUST NOT leave stale resumedVoices entry: "
                            + driver.resumedVoicesView());

            // dispose() clears resumedVoices cleanly
            check(driver.playResumed(n1, 1f, 0, AudioBus.BG, 1_500_000L), "re-start resumed n1 before dispose");
            check(!driver.resumedVoicesView().isEmpty(), "resumedVoices non-empty before dispose");
            driver.dispose();
            check(driver.resumedVoicesView().isEmpty(), "dispose() clears resumedVoices");
        }

        // 2d) Sample-by-sample AudioMixer rendering parity (matching D2BgmPcm oracle across 1.0x, 1.25x, 0.5x)
        for (float rate : new float[]{1.0f, 1.25f, 0.5f}) {
            verifyMixerSliceRender(2L * SEC, 4L * SEC, 1_500_000L, rate);
            verifyMixerSliceRender(2L * SEC, 4L * SEC, 4L * SEC, rate);
            verifyMixerSliceRender(2L * SEC, 4L * SEC, 4L * SEC + 1L, rate);
            verifyMixerSliceRender(0L, 0L, 3L * SEC, rate);
            verifyMixerSliceRender(SEC, 0L, 6L * SEC, rate);
            verifyMixerSliceRender(6L * SEC, 4L * SEC, SEC, rate);
            verifyMixerSliceRender(0L, SEC, SEC - 125L, rate); // 1-frame tail at 8kHz
        }

        // 2e) Multi-voice T779 resumed mix (WAV #1 + #2 + #4) sample-for-sample across 0.8x, 1.0x, 1.25x
        verifyMultiVoiceResumedMix(0.8f);
        verifyMultiVoiceResumedMix(1.0f);
        verifyMultiVoiceResumedMix(1.25f);
    }

    private static void verifyMixerSliceRender(long sliceStart, long limit, long elapsed, float rate) {
        FloatPCM all = synthSignal(1, 8 * SR);
        FloatPCM base = all.slice(sliceStart, limit);
        check(base != null, "base slice non-null");
        FloatPCM tail = base.slice(elapsed, 0L);

        long baseLenUs = Math.min(limit == 0L ? 8L * SEC - sliceStart : limit, 8L * SEC - sliceStart);
        long remUs = Math.max(0L, baseLenUs - elapsed);
        int expectedStart = (int) ((sliceStart + elapsed) * SR / SEC);
        int expectedCount = (int) (remUs * SR / SEC);

        if (expectedCount == 0) {
            check(tail == null, "Expected null tail for sliceStart=" + sliceStart + " limit=" + limit + " elapsed=" + elapsed);
            return;
        }
        check(tail != null && tail.start == expectedStart && tail.len == expectedCount && tail.sample == all.sample,
                "Tail metadata mismatch: start=" + (tail != null ? tail.start : -1) + " len=" + (tail != null ? tail.len : -1));

        try (MixerHandle mixer = PracticeBgmResumeAudioTestSupport.newMixer(2, 1)) {
            check(mixer.replace(tail, 384, 1f, 1f, false, AudioBus.BG) >= 0, "mixer replace");
            int expectedFrames = (int) Math.ceil(expectedCount / rate);
            int read = 0;
            float[] block = new float[127];
            while (read < expectedFrames + 128) {
                Arrays.fill(block, 0f);
                mixer.mix(block, block.length, rate, SR);
                for (float x : block) {
                    float expected = read >= expectedFrames
                            ? 0f
                            : synthValue(1, expectedStart + (int) Math.floor(read * rate));
                    if (x != expected) {
                        throw new AssertionError("Sample mismatch at read=" + read + " rate=" + rate
                                + " expected=" + expected + " actual=" + x);
                    }
                    read++;
                }
            }
            check(!mixer.isPlaying(tail), "Mixer voice stopped after end of tail");
        }
    }

    private static void verifyMultiVoiceResumedMix(float rate) throws Exception {
        try (MemPcmDriver driver = buildT779Driver(FrequencyType.FREQUENCY, rate)) {
            check(driver.playResumed(note(1, 0, 8L * SEC), 1f, 0, AudioBus.BG, 3L * SEC), "mix #1");
            check(driver.playResumed(note(2, SEC, 4L * SEC), 1f, 0, AudioBus.BG, 2L * SEC), "mix #2");
            check(driver.playResumed(note(4, 2L * SEC, 5L * SEC), 1f, 0, AudioBus.BG, 2L * SEC), "mix #4");

            // WAV #1: [24000, +40000), WAV #2: [24000, +16000), WAV #4: [32000, +24000)
            int maxFrames = (int) Math.ceil(40_000 / rate) + 64;
            float[] block = new float[256];
            int read = 0;
            while (read < maxFrames) {
                int n = Math.min(block.length, maxFrames - read);
                Arrays.fill(block, 0, n, 0f);
                driver.mixBlock(block, n, rate);
                for (int i = 0; i < n; i++) {
                    int pos = (int) Math.floor(read * rate);
                    float exp = 0f;
                    if (pos < 40_000) exp += synthValue(1, 24_000 + pos);
                    if (pos < 16_000) exp += synthValue(2, 24_000 + pos);
                    if (pos < 24_000) exp += synthValue(4, 32_000 + pos);
                    if (Math.abs(block[i] - exp) > 1e-6f) {
                        throw new AssertionError("Multi-voice mix mismatch at frame=" + read + " rate=" + rate
                                + " exp=" + exp + " act=" + block[i]);
                    }
                    read++;
                }
            }
            checks++;
        }
    }

    // =========================================================================
    // Section 3: All 4 PCM.slice(start, duration) subclasses across 8000/44100/48000 Hz
    // =========================================================================

    private static void testSection3AllFourPcmSliceSubclasses() {
        for (int sr : new int[]{8_000, 44_100, 48_000}) {
            for (int ch : new int[]{1, 2}) {
                final int totalFrames = sr; // exactly 1.0 second
                final int totalSamples = totalFrames * ch;

                byte[] byteData = new byte[totalSamples];
                short[] shortData = new short[totalSamples];
                ByteBuffer directBuf = ByteBuffer.allocateDirect(totalSamples * 2).order(ByteOrder.nativeOrder());
                float[] floatData = new float[totalSamples];

                for (int i = 0; i < totalSamples; i++) {
                    // Non-zero pattern so trailing-zero trim does not alter non-zero slices
                    byte b = (byte) ((i % 120) + 1);
                    short s = (short) ((i % 30_000) + 1);
                    byteData[i] = b;
                    shortData[i] = s;
                    directBuf.putShort(i * 2, s);
                    floatData[i] = ((i % 1000) + 1) / 1024f;
                }

                verifyPcmSliceContract("BytePCM",
                        PracticeBgmResumeAudioTestSupport.bytePcm(ch, sr, 0, totalSamples, byteData), sr, ch, totalFrames);
                verifyPcmSliceContract("ShortPCM",
                        PracticeBgmResumeAudioTestSupport.shortPcm(ch, sr, 0, totalSamples, shortData), sr, ch, totalFrames);
                verifyPcmSliceContract("ShortDirectPCM",
                        PracticeBgmResumeAudioTestSupport.shortDirectPcm(ch, sr, 0, totalSamples, directBuf), sr, ch, totalFrames);
                verifyPcmSliceContract("FloatPCM",
                        PracticeBgmResumeAudioTestSupport.floatPcm(ch, sr, 0, totalSamples, floatData), sr, ch, totalFrames);

                // Trailing-zero trim check across all 4 subclasses (last 10 frames zero -> trimmed cleanly;
                // all-zero buffer -> keeps 1 frame)
                verifyTrailingZeroTrim(sr, ch);
            }
        }
    }

    private static void verifyPcmSliceContract(String name, PCM<?> pcm, int sr, int ch, int totalFrames) {
        final String tag = name + "@" + sr + "Hz/ch=" + ch;

        // 1) elapsed == 0, duration == 0 (full to EOF)
        PCM<?> full = pcm.slice(0L, 0L);
        check(full != null && full.start == 0 && full.len == totalFrames * ch && full.sample == pcm.sample,
                tag + " slice(0,0) full");

        // 2) elapsed == 0, half duration (500ms)
        int halfFrames = (int) ((500_000L * sr) / SEC);
        PCM<?> firstHalf = pcm.slice(0L, 500_000L);
        check(firstHalf != null && firstHalf.start == 0 && firstHalf.len == halfFrames * ch,
                tag + " slice(0,500ms)");

        // 3) mid-slice (250ms, 500ms) + chained sub-slice (+250ms, 0 -> remaining 250ms of base)
        int qFrames = (int) ((250_000L * sr) / SEC);
        PCM<?> mid = pcm.slice(250_000L, 500_000L);
        check(mid != null && mid.start == qFrames * ch && mid.len == halfFrames * ch && mid.sample == pcm.sample,
                tag + " mid-slice");
        PCM<?> subTail = mid.slice(250_000L, 0L);
        check(subTail != null && subTail.start == (qFrames + qFrames) * ch
                        && subTail.len == (halfFrames - qFrames) * ch && subTail.sample == pcm.sample,
                tag + " chained sub-slice");

        // 4) duration == 0 from mid to EOF
        PCM<?> toEof = pcm.slice(250_000L, 0L);
        check(toEof != null && toEof.start == qFrames * ch && toEof.len == (totalFrames - qFrames) * ch,
                tag + " slice(250ms,0) to EOF");

        // 5) Exact end (1.0s) -> null
        check(pcm.slice(SEC, 0L) == null, tag + " exact end -> null");
        check(mid.slice(500_000L, 0L) == null, tag + " mid-slice exact end -> null");

        // 6) elapsed > len -> null
        check(pcm.slice(SEC + 1_000L, 0L) == null, tag + " elapsed > len -> null");

        // 7) Negative args -> null
        check(pcm.slice(-1L, 0L) == null, tag + " negative starttime -> null");
        check(pcm.slice(0L, -1L) == null, tag + " negative duration -> null");
        check(pcm.slice(-100L, -100L) == null, tag + " negative both -> null");

        // 8) 1-frame tail preserved (exact last frame boundary!)
        long lastFrameUs = ((long) (totalFrames - 1) * SEC + sr - 1L) / sr;
        PCM<?> oneFrame = pcm.slice(lastFrameUs, 0L);
        check(oneFrame != null && oneFrame.start == (totalFrames - 1) * ch && oneFrame.len == ch,
                tag + " 1-frame tail preserved at startUs=" + lastFrameUs
                        + " got=" + (oneFrame != null ? (oneFrame.start + "/" + oneFrame.len) : "null"));

        // 9) Overflow-safe huge values (no ArithmeticException, no wrap)
        check(pcm.slice(Long.MAX_VALUE, 0L) == null, tag + " starttime=Long.MAX_VALUE -> null");
        check(pcm.slice((Long.MAX_VALUE / sr) + 1L, 0L) == null, tag + " starttime overflow boundary -> null");
        PCM<?> hugeDur = pcm.slice(250_000L, Long.MAX_VALUE);
        check(hugeDur != null && hugeDur.start == qFrames * ch && hugeDur.len == (totalFrames - qFrames) * ch,
                tag + " duration=Long.MAX_VALUE clamps cleanly to remainingFrames");
        PCM<?> hugeDurZeroStart = pcm.slice(0L, (Long.MAX_VALUE / sr) + 1L);
        check(hugeDurZeroStart != null && hugeDurZeroStart.start == 0 && hugeDurZeroStart.len == totalFrames * ch,
                tag + " duration overflow boundary clamps cleanly to totalFrames");
    }

    private static void verifyTrailingZeroTrim(int sr, int ch) {
        final int frames = 100;
        final int activeFrames = 90;
        final int totalSamples = frames * ch;

        byte[] b = new byte[totalSamples];
        short[] s = new short[totalSamples];
        ByteBuffer d = ByteBuffer.allocateDirect(totalSamples * 2).order(ByteOrder.nativeOrder());
        float[] f = new float[totalSamples];
        for (int i = 0; i < activeFrames * ch; i++) {
            b[i] = 5;
            s[i] = 500;
            d.putShort(i * 2, (short) 500);
            f[i] = 0.5f;
        }

        PCM<?>[] pcms = {
                PracticeBgmResumeAudioTestSupport.bytePcm(ch, sr, 0, totalSamples, b),
                PracticeBgmResumeAudioTestSupport.shortPcm(ch, sr, 0, totalSamples, s),
                PracticeBgmResumeAudioTestSupport.shortDirectPcm(ch, sr, 0, totalSamples, d),
                PracticeBgmResumeAudioTestSupport.floatPcm(ch, sr, 0, totalSamples, f)
        };
        for (PCM<?> p : pcms) {
            PCM<?> trimmed = p.slice(0L, 0L);
            check(trimmed != null && trimmed.len == activeFrames * ch,
                    p.getClass().getSimpleName() + " trailing-zero trim expected " + (activeFrames * ch)
                            + " got " + (trimmed != null ? trimmed.len : -1));
        }

        // All-zero buffer still keeps 1 frame (length > channels guard)
        ByteBuffer zeroDirect = ByteBuffer.allocateDirect(totalSamples * 2).order(ByteOrder.nativeOrder());
        PCM<?>[] zeroPcms = {
                PracticeBgmResumeAudioTestSupport.bytePcm(ch, sr, 0, totalSamples, new byte[totalSamples]),
                PracticeBgmResumeAudioTestSupport.shortPcm(ch, sr, 0, totalSamples, new short[totalSamples]),
                PracticeBgmResumeAudioTestSupport.shortDirectPcm(ch, sr, 0, totalSamples, zeroDirect),
                PracticeBgmResumeAudioTestSupport.floatPcm(ch, sr, 0, totalSamples, new float[totalSamples])
        };
        for (PCM<?> p : zeroPcms) {
            PCM<?> oneZero = p.slice(0L, 0L);
            check(oneZero != null && oneZero.len == ch,
                    p.getClass().getSimpleName() + " all-zero keeps 1 frame (len=" + ch + ")");
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static TimeLine line(long microTime) {
        TimeLine tl = new TimeLine(microTime / (2.0 * SEC), microTime, Mode.BEAT_7K.key);
        tl.setBPM(120);
        return tl;
    }

    private static NormalNote note(int wav, long microStart, long microDur) {
        NormalNote n = new NormalNote(wav);
        n.setMicroStarttime(microStart);
        n.setMicroDuration(microDur);
        return n;
    }

    private static BMSModel buildT779Chart() {
        BMSModel m = new BMSModel();
        m.setMode(Mode.BEAT_7K);
        m.setTotal(320);
        m.setBpm(120);
        TimeLine[] l = {
                line(1L * SEC),
                line(2L * SEC),
                line(3L * SEC),
                line(4L * SEC),
                line(4L * SEC + 100_000L),
                line(6L * SEC),
                line(9L * SEC)
        };
        l[0].addBackGroundNote(note(1, 0, 8L * SEC));
        l[0].addBackGroundNote(note(3, 0, 8L * SEC));
        l[0].addBackGroundNote(note(10, 0, 3L * SEC));
        NormalNote before = note(2, SEC, 4L * SEC);
        before.addLayeredNote(note(4, 2L * SEC, 5L * SEC));
        l[1].setNote(0, before);
        l[2].addBackGroundNote(note(3, 6L * SEC, SEC / 2));
        l[3].addBackGroundNote(note(6, 0, 0));
        l[4].addBackGroundNote(note(7, 0, 0));
        l[5].setNote(0, note(8, 0, 0));
        l[6].setNote(0, note(9, 0, 0));
        m.setAllTimeLine(l);
        return m;
    }

    private static MemPcmDriver buildT779Driver(FrequencyType freqType, float rate) throws Exception {
        MemPcmDriver driver = new MemPcmDriver(SR, 16, 1);
        final boolean stretch = (freqType == FrequencyType.SPEED && rate != 1.0f);
        final float stretchRate = stretch ? rate : 1.0f;
        driver.setGlobalPitch(freqType == FrequencyType.FREQUENCY ? rate : 1.0f);

        PCM<?>[] wavs = new PCM<?>[12];
        SliceEntry[][] slices = new SliceEntry[12][];
        for (int id = 1; id <= 10; id++) {
            FloatPCM base = synthSignal(id, 8 * SR);
            wavs[id] = maybeStretch(base, stretch, rate);
        }
        slices[1] = new SliceEntry[]{
                new SliceEntry(note(1, 0, 8L * SEC), maybeStretch(synthSignal(1, 8 * SR), stretch, rate))
        };
        slices[2] = new SliceEntry[]{
                new SliceEntry(note(2, SEC, 4L * SEC),
                        maybeStretch(synthSignal(2, 8 * SR).slice(SEC, 4L * SEC), stretch, rate))
        };
        slices[3] = new SliceEntry[]{
                new SliceEntry(note(3, 0, 8L * SEC), maybeStretch(synthSignal(3, 8 * SR), stretch, rate)),
                new SliceEntry(note(3, 6L * SEC, SEC / 2),
                        maybeStretch(synthSignal(3, 8 * SR).slice(6L * SEC, SEC / 2), stretch, rate))
        };
        slices[4] = new SliceEntry[]{
                new SliceEntry(note(4, 2L * SEC, 5L * SEC),
                        maybeStretch(synthSignal(4, 8 * SR).slice(2L * SEC, 5L * SEC), stretch, rate))
        };
        slices[10] = new SliceEntry[]{
                new SliceEntry(note(10, 0, 3L * SEC),
                        maybeStretch(synthSignal(10, 8 * SR).slice(0L, 3L * SEC), stretch, rate))
        };

        driver.installAssets(wavs, slices, stretchRate);
        return driver;
    }

    private static PCM<?> maybeStretch(PCM<?> pcm, boolean stretch, float rate) {
        return stretch ? TimeStretchProcessor.stretch(pcm, rate) : pcm;
    }

    private static float synthValue(int id, int frame) {
        return (id * 17 + frame / (SR / 2)) / 512f;
    }

    private static FloatPCM synthSignal(int id, int totalFrames) {
        float[] frames = new float[totalFrames];
        for (int i = 0; i < totalFrames; i++) {
            frames[i] = synthValue(id, i);
        }
        return PracticeBgmResumeAudioTestSupport.floatPcm(1, SR, 0, totalFrames, frames);
    }

    private static int channel(int wavId, int pitchShift) {
        return wavId * 256 + pitchShift + 128;
    }

    private static void runToCompletion(KeySoundProcessor proc, BMSModel model, long starttime, long timeoutMs)
            throws InterruptedException {
        try {
            proc.startBGPlay(model, starttime);
            Thread worker = proc.currentThreadForTest();
            if (worker != null) {
                worker.join(timeoutMs);
                check(!worker.isAlive(), "KeySoundProcessor worker did not exit within " + timeoutMs + "ms");
            }
        } finally {
            proc.stopBGPlay();
        }
    }

    private static ResumedPlayCall findResumed(List<ResumedPlayCall> calls, int wav) {
        ResumedPlayCall found = null;
        for (ResumedPlayCall c : calls) {
            if (c.wav() == wav) {
                check(found == null, "Duplicate resumed call for wav=" + wav);
                found = c;
            }
        }
        return found;
    }

    private static int countNormal(List<NormalPlayCall> calls, int wav) {
        int count = 0;
        for (NormalPlayCall c : calls) {
            if (c.wav() == wav) {
                count++;
            }
        }
        return count;
    }

    private static MixerDispatch findDispatchByChannel(List<MixerDispatch> dispatches, int channel) {
        for (MixerDispatch d : dispatches) {
            if (d.channel() == channel) {
                return d;
            }
        }
        return null;
    }

    private static List<String> snapshotModel(BMSModel model) {
        List<String> out = new ArrayList<>();
        for (TimeLine tl : model.getAllTimeLines()) {
            StringBuilder sb = new StringBuilder();
            sb.append("t=").append(tl.getMicroTime()).append(";bg=[");
            for (Note bg : tl.getBackGroundNotes()) {
                sb.append(bg.getWav()).append(':')
                        .append(bg.getMicroStarttime()).append('/')
                        .append(bg.getMicroDuration()).append('{');
                for (Note ln : bg.getLayeredNotes()) {
                    sb.append(ln.getWav()).append(':')
                            .append(ln.getMicroStarttime()).append('/')
                            .append(ln.getMicroDuration()).append(',');
                }
                sb.append("},");
            }
            sb.append("];k0=");
            Note k0 = tl.getNote(0);
            sb.append(k0 == null ? "null" : k0.getWav() + ":" + k0.getMicroStarttime() + "/" + k0.getMicroDuration());
            out.add(sb.toString());
        }
        return out;
    }

    private static void checkFloat(float expected, float actual, String message) {
        checks++;
        if (Math.abs(expected - actual) > FEPS) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
