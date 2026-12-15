package bms.player.beatoraja.audio;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import com.badlogic.gdx.Audio;
import com.badlogic.gdx.audio.AudioDevice;
import com.portaudio.BlockingStream;
import com.portaudio.StreamInfo;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.audio.AudioDiagnostics.OutputLimiterSnapshot;
import bms.player.beatoraja.audio.AudioDiagnostics.WasapiTelemetrySnapshot;

/**
 * Native-free headless regression tests for the single output-stage OutputLimiter architecture:
 * 1) OutputLimiter core: positive/negative peaks, stereo-linked ratio preservation, mono,
 *    one-channel NaN + other-channel overload, +/-Inf zero-muting recovery, cross-block 150ms
 *    release decay, bit-exact idle pass-through <= 0.98f (including -0.0f / +-0.98f),
 *    reset/resetTelemetry, and 0 B steady-state allocation;
 * 2) AudioMixer alwaysLimitOutput=true vs false: single-pass parity with EQ/FX ON (zero double
 *    limiting), bit-exact <= 0.98f idle pass-through, smooth capping > 0.98f, accurate pre-limiter
 *    telemetry, and 0 B steady-state allocation on both quiet and overloaded blocks;
 * 3) Driver wiring + end-to-end WASAPI/PortAudio/GdxAudioDevice + AudioDiagnostics proof:
 *    PortAudioDriver (WASAPI & PortAudio fallback) and GdxAudioDeviceDriver enable
 *    alwaysLimitOutput=true and attach AudioMixer to AudioDiagnostics; feeding a 1.35f raw mix
 *    produces 0 WasapiSampleConverter clips (clippedSamples=0, maxPreClampPeak <= 0.98f) while
 *    OutputLimiter[...] reports alwaysOn=true, overUnity > 0, maxPreLimiterPeak ~ 1.3500, minGain < 1.0.
 */
public final class OutputLimiterAndDriverStageTest {

    private static final int RATE = 48_000;

    private OutputLimiterAndDriverStageTest() {
    }

    public static void main(String[] args) throws Exception {
        testOutputLimiterPositiveNegativeStereoLinkedAndMono();
        testOutputLimiterNanAndInfHardening();
        testOutputLimiterCrossBlockReleaseBitExactIdleResetAndZeroAlloc();
        testAudioMixerAlwaysLimitSinglePassParityAndZeroAlloc();
        testPortAudioDriverWasapiEndToEndZeroClipsAndDiagnostics();
        testPortAudioDriverFallbackAndGdxAudioDeviceDriverWiring();
        System.out.println("OutputLimiterAndDriverStageTest passed "
                + "(OutputLimiter NaN/Inf/release/0B, AudioMixer single-pass/0B, PortAudio/WASAPI/GdxAudioDevice wiring & telemetry)");
    }

    private static void testOutputLimiterPositiveNegativeStereoLinkedAndMono() {
        // 1) Stereo positive peak (+1.5f on L, +0.75f on R) -> capped at +0.98f / +0.49f (2:1 ratio preserved)
        OutputLimiter stereo = new OutputLimiter(2);
        float[] posBuf = {1.5f, 0.75f};
        stereo.process(posBuf, 1, RATE);
        check(Math.abs(posBuf[0] - OutputLimiter.CEILING) < 1e-6f,
                "positive L peak must cap at 0.98f, got " + posBuf[0]);
        check(Math.abs(posBuf[1] - (OutputLimiter.CEILING * 0.5f)) < 1e-6f,
                "stereo-linked R must preserve 2:1 ratio (0.49f), got " + posBuf[1]);
        check(!stereo.isIdle(), "limiter must be active after peak");

        // 2) Stereo negative peak (-1.8f on L, +0.9f on R) -> capped at -0.98f / +0.49f
        stereo.reset();
        float[] negBuf = {-1.8f, 0.9f};
        stereo.process(negBuf, 1, RATE);
        check(Math.abs(negBuf[0] - (-OutputLimiter.CEILING)) < 1e-6f,
                "negative L peak must cap at -0.98f, got " + negBuf[0]);
        check(Math.abs(negBuf[1] - (OutputLimiter.CEILING * 0.5f)) < 1e-6f,
                "stereo-linked R must preserve ratio on negative L overload, got " + negBuf[1]);
        check(stereo.getOverCeilingFrames() == 1L && stereo.getOverUnityFrames() == 1L
                        && stereo.getLimitedFrames() == 1L && stereo.getNonFiniteSamples() == 0L,
                "negative peak telemetry mismatch");
        check(Math.abs(stereo.getMaxPreLimiterPeak() - 1.8f) < 1e-6f
                        && Math.abs(stereo.getMinGain() - (0.98 / 1.8)) < 1e-6,
                "negative peak stats mismatch: peak=" + stereo.getMaxPreLimiterPeak() + " minGain=" + stereo.getMinGain());

        // 3) Mono (channels=1): positive and negative peaks capped <= 0.98f, idle pass-through bit-exact
        OutputLimiter mono = new OutputLimiter(1);
        float[] monoQuiet = {-0.0f, 0.5f, -0.98f, 0.98f};
        int[] monoQuietBits = rawBits(monoQuiet);
        mono.process(monoQuiet, monoQuiet.length, RATE);
        check(Arrays.equals(monoQuietBits, rawBits(monoQuiet)) && mono.isIdle(),
                "mono quiet buffer <= 0.98f must be bit-exact and idle");

        float[] monoHot = {1.6f, -1.4f};
        mono.process(monoHot, 2, RATE);
        check(Math.abs(monoHot[0] - OutputLimiter.CEILING) < 1e-6f,
                "mono +1.6f must cap at +0.98f, got " + monoHot[0]);
        check(Math.abs(monoHot[1]) <= OutputLimiter.CEILING + 1e-6f && monoHot[1] < 0f,
                "mono -1.4f must stay negative and <= 0.98f, got " + monoHot[1]);
        check(mono.getOverUnityFrames() == 2L && Math.abs(mono.getMaxPreLimiterPeak() - 1.6f) < 1e-6f,
                "mono telemetry mismatch");
    }

    private static void testOutputLimiterNanAndInfHardening() {
        // Case A: L=NaN + R=+1.5f -> L sanitized to 0f AND R overload STILL detected & limited to 0.98f
        {
            OutputLimiter lim = new OutputLimiter(2);
            float[] buf = {Float.NaN, 1.5f};
            lim.process(buf, 1, RATE);
            check(Float.floatToRawIntBits(buf[0]) == 0, "L=NaN must be sanitized to +0.0f, got " + buf[0]);
            check(Math.abs(buf[1] - OutputLimiter.CEILING) < 1e-6f,
                    "R=+1.5f overload must NOT be masked by L=NaN, got " + buf[1]);
            check(lim.getNonFiniteSamples() == 1L && lim.getOverCeilingFrames() == 1L
                            && lim.getOverUnityFrames() == 1L && Math.abs(lim.getMaxPreLimiterPeak() - 1.5f) < 1e-6f,
                    "Case A telemetry mismatch");
        }

        // Case B: L=-1.6f + R=NaN -> R sanitized to 0f AND L overload limited to -0.98f
        {
            OutputLimiter lim = new OutputLimiter(2);
            float[] buf = {-1.6f, Float.NaN};
            lim.process(buf, 1, RATE);
            check(Math.abs(buf[0] - (-OutputLimiter.CEILING)) < 1e-6f,
                    "L=-1.6f overload must NOT be masked by R=NaN, got " + buf[0]);
            check(Float.floatToRawIntBits(buf[1]) == 0, "R=NaN must be sanitized to +0.0f, got " + buf[1]);
            check(lim.getNonFiniteSamples() == 1L && lim.getOverUnityFrames() == 1L, "Case B telemetry mismatch");
        }

        // Case C: +Inf / -Inf followed by normal valid audio (0.5f, -0.4f)
        // -> Inf sanitized to 0f, gain MUST remain 1.0 (NO collapse to 0.0 / NO 150ms muting!)
        {
            OutputLimiter lim = new OutputLimiter(2);
            float[] buf = {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, -0.4f};
            int expectedL1 = Float.floatToRawIntBits(0.5f);
            int expectedR1 = Float.floatToRawIntBits(-0.4f);
            lim.process(buf, 2, RATE);
            check(Float.floatToRawIntBits(buf[0]) == 0 && Float.floatToRawIntBits(buf[1]) == 0,
                    "+/-Inf must be sanitized to 0f");
            check(lim.isIdle() && lim.getGain() == 1.0 && lim.getMinGain() == 1.0,
                    "+/-Inf must NOT drive gain below 1.0, got gain=" + lim.getGain());
            check(Float.floatToRawIntBits(buf[2]) == expectedL1 && Float.floatToRawIntBits(buf[3]) == expectedR1,
                    "valid audio following +/-Inf must remain bit-exact and unmuted: " + buf[2] + ", " + buf[3]);
            check(lim.getNonFiniteSamples() == 2L && lim.getOverCeilingFrames() == 0L
                            && lim.getOverUnityFrames() == 0L && lim.getLimitedFrames() == 0L,
                    "Case C telemetry mismatch");
        }

        // Case D: L=+Inf, R=+1.4f followed by valid frame (0.5f, 0.5f)
        // -> L=0f, R limited to 0.98f with gain=0.7 (NOT 0.0!), next frame attenuated smoothly (~0.35f, never muted to 0f)
        {
            OutputLimiter lim = new OutputLimiter(2);
            float[] buf = {Float.POSITIVE_INFINITY, 1.4f, 0.5f, 0.5f};
            lim.process(buf, 2, RATE);
            check(Float.floatToRawIntBits(buf[0]) == 0, "L=+Inf sanitized to 0f");
            check(Math.abs(buf[1] - OutputLimiter.CEILING) < 1e-6f, "R=+1.4f limited to 0.98f");
            check(buf[2] > 0.34f && buf[2] < 0.36f && buf[3] > 0.34f && buf[3] < 0.36f,
                    "subsequent valid frame must be smoothly attenuated (~0.35), never muted to 0: " + buf[2]);
            check(lim.getNonFiniteSamples() == 1L && Math.abs(lim.getMinGain() - 0.7) < 1e-6,
                    "Case D minGain must be 0.98/1.4=0.7, got " + lim.getMinGain());
        }
    }

    private static void testOutputLimiterCrossBlockReleaseBitExactIdleResetAndZeroAlloc() {
        // 1) Bit-exact idle pass-through for <= 0.98f including -0.0f and +-0.98f
        OutputLimiter lim = new OutputLimiter(2);
        float[] idleSamples = {
                -0.0f, +0.0f,
                OutputLimiter.CEILING, -OutputLimiter.CEILING,
                0.12345679f, -0.8765432f,
                Float.MIN_VALUE, -Float.MIN_VALUE
        };
        int[] idleBeforeBits = rawBits(idleSamples);
        lim.process(idleSamples, 4, RATE);
        check(Arrays.equals(idleBeforeBits, rawBits(idleSamples)),
                "idle pass-through <= 0.98f must be bit-for-bit identical (including -0.0f and +-0.98f)");
        check(lim.isIdle() && lim.getOverCeilingFrames() == 0L && lim.getLimitedFrames() == 0L
                        && Math.abs(lim.getMaxPreLimiterPeak() - OutputLimiter.CEILING) < 1e-6f,
                "idle pass-through telemetry mismatch");

        // 2) Cross-block 150ms release curve -> smooth monotonic recovery to isIdle() == true
        lim.reset();
        float[] impulse = new float[480 * 2]; // 10ms block @ 48kHz
        impulse[0] = 2.0f;
        impulse[1] = 2.0f;
        lim.process(impulse, 480, RATE);
        check(!lim.isIdle() && Math.abs(lim.getMinGain() - 0.49) < 1e-6,
                "2.0f impulse must reduce minGain to 0.49, got " + lim.getMinGain());

        // Advance to exactly 1 time constant (0.15s = 7200 frames -> 14 more 480-frame blocks = 7200 total frames)
        float[] quietBlock = new float[480 * 2];
        double prevGain = lim.getGain();
        for (int b = 0; b < 14; b++) {
            Arrays.fill(quietBlock, 0.2f);
            lim.process(quietBlock, 480, RATE);
            check(lim.getGain() > prevGain, "gain must rise monotonically during release");
            prevGain = lim.getGain();
        }
        double expectedOneTau = 1.0 - (1.0 - 0.49) * Math.exp(-1.0);
        check(Math.abs(lim.getGain() - expectedOneTau) < 2e-3,
                "after 150ms (1 tau), gain should be ~" + expectedOneTau + ", got " + lim.getGain());

        // resetTelemetry() clears counters while preserving active gain < 1.0
        double activeGain = lim.getGain();
        check(activeGain < 1.0, "gain should still be < 1.0 after 1 tau");
        lim.resetTelemetry();
        check(lim.getGain() == activeGain && !lim.isIdle(),
                "resetTelemetry() must preserve active gain state");
        check(lim.getOverCeilingFrames() == 0L && lim.getOverUnityFrames() == 0L
                        && lim.getLimitedFrames() == 0L && lim.getNonFiniteSamples() == 0L
                        && lim.getMaxPreLimiterPeak() == 0f && lim.getMinGain() == 1.0,
                "resetTelemetry() must zero all telemetry counters");

        // Continue processing quiet blocks until full recovery to isIdle() == true (~2.2s)
        for (int b = 0; b < 250 && !lim.isIdle(); b++) {
            Arrays.fill(quietBlock, 0.2f);
            lim.process(quietBlock, 480, RATE);
        }
        check(lim.isIdle() && lim.getGain() == 1.0,
                "limiter must return to exact isIdle()==true after release completes, got gain=" + lim.getGain());

        // reset() restores both gain==1.0 and telemetry==0 from an active limited state
        float[] hot = {1.5f, -1.5f};
        lim.process(hot, 1, RATE);
        check(!lim.isIdle() && lim.getOverUnityFrames() == 1L, "pre-reset active state");
        lim.reset();
        check(lim.isIdle() && lim.getGain() == 1.0 && lim.getOverUnityFrames() == 0L
                        && lim.getMaxPreLimiterPeak() == 0f && lim.getMinGain() == 1.0,
                "reset() must restore idle gain and zero telemetry");

        // 3) 0 B steady-state allocation (ThreadMXBean) on both quiet and overloaded blocks
        OutputLimiter warmup = new OutputLimiter(2);
        float[] benchBuf = new float[336 * 2];
        for (int i = 0; i < 300; i++) {
            Arrays.fill(benchBuf, (i & 1) == 0 ? 0.5f : 1.4f);
            warmup.process(benchBuf, 336, RATE);
        }
        com.sun.management.ThreadMXBean allocBean = threadAllocBean();
        if (allocBean != null) {
            long tid = Thread.currentThread().getId();
            allocBean.getThreadAllocatedBytes(tid);
            OutputLimiter measured = new OutputLimiter(2);
            Arrays.fill(benchBuf, 0.5f);
            long b1 = allocBean.getThreadAllocatedBytes(tid);
            measured.process(benchBuf, 336, RATE);
            long a1 = allocBean.getThreadAllocatedBytes(tid);
            check(a1 - b1 == 0L, "OutputLimiter quiet block must allocate 0 B, allocated " + (a1 - b1));

            Arrays.fill(benchBuf, 1.4f);
            long b2 = allocBean.getThreadAllocatedBytes(tid);
            measured.process(benchBuf, 336, RATE);
            long a2 = allocBean.getThreadAllocatedBytes(tid);
            check(a2 - b2 == 0L, "OutputLimiter overloaded block must allocate 0 B, allocated " + (a2 - b2));
        }
    }

    private static void testAudioMixerAlwaysLimitSinglePassParityAndZeroAlloc() {
        FloatPCM v1 = constantStereoPcm(4096, 0.70f);
        FloatPCM v2 = constantStereoPcm(4096, 0.65f); // sum = 1.35f
        FloatPCM quiet1 = constantStereoPcm(4096, 0.50f);
        FloatPCM quiet2 = constantStereoPcm(4096, 0.48f); // sum = 0.98f (exact ceiling)

        // 1) Default alwaysLimitOutput==false preserves raw >1.0f mix; alwaysLimitOutput==true caps <= 0.98f
        AudioMixer defaultMixer = new AudioMixer(16, 2);
        AudioMixer limitedMixer = new AudioMixer(16, 2);
        try {
            check(!defaultMixer.isAlwaysLimitOutput(), "default AudioMixer must have alwaysLimitOutput==false");
            limitedMixer.setAlwaysLimitOutput(true);
            check(limitedMixer.isAlwaysLimitOutput(), "setAlwaysLimitOutput(true) must enable limiter");

            // Quiet <= 0.98f while idle -> bit-for-bit identical!
            defaultMixer.put(quiet1, 0, 1f, 1f, true, AudioBus.KEY);
            defaultMixer.put(quiet2, 1, 1f, 1f, true, AudioBus.BG);
            limitedMixer.put(quiet1, 0, 1f, 1f, true, AudioBus.KEY);
            limitedMixer.put(quiet2, 1, 1f, 1f, true, AudioBus.BG);

            float[] outDefaultQuiet = new float[256 * 2];
            float[] outLimitedQuiet = new float[256 * 2];
            defaultMixer.mix(outDefaultQuiet, 256, 1f, RATE);
            limitedMixer.mix(outLimitedQuiet, 256, 1f, RATE);
            check(Arrays.equals(rawBits(outDefaultQuiet), rawBits(outLimitedQuiet)),
                    "alwaysLimitOutput=true on <=0.98f idle mix must be bit-for-bit identical to false");
            check(limitedMixer.getOutputLimiter().isIdle()
                            && limitedMixer.getOutputLimiter().getOverCeilingFrames() == 0L,
                    "<=0.98f mix must keep limiter idle");

            // Overloaded 1.35f mix -> defaultMixer outputs 1.35f, limitedMixer caps smoothly at 0.98f
            defaultMixer.stop(quiet1); defaultMixer.stop(quiet2);
            limitedMixer.stop(quiet1); limitedMixer.stop(quiet2);
            defaultMixer.put(v1, 0, 1f, 1f, true, AudioBus.KEY);
            defaultMixer.put(v2, 1, 1f, 1f, true, AudioBus.BG);
            limitedMixer.put(v1, 0, 1f, 1f, true, AudioBus.KEY);
            limitedMixer.put(v2, 1, 1f, 1f, true, AudioBus.BG);

            float[] outDefaultHot = new float[256 * 2];
            float[] outLimitedHot = new float[256 * 2];
            defaultMixer.mix(outDefaultHot, 256, 1f, RATE);
            limitedMixer.mix(outLimitedHot, 256, 1f, RATE);
            check(Math.abs(outDefaultHot[0] - 1.35f) < 1e-5f,
                    "default AudioMixer must preserve raw 1.35f mix, got " + outDefaultHot[0]);
            for (float s : outLimitedHot) {
                check(Math.abs(s) <= OutputLimiter.CEILING + 1e-6f,
                        "alwaysLimitOutput=true must cap every sample <= 0.98f, got " + s);
            }
            OutputLimiter lim = limitedMixer.getOutputLimiter();
            check(lim.getOverCeilingFrames() == 256L && lim.getOverUnityFrames() == 256L
                            && lim.getLimitedFrames() == 256L
                            && Math.abs(lim.getMaxPreLimiterPeak() - 1.35f) < 1e-4f
                            && Math.abs(lim.getMinGain() - (0.98 / 1.35)) < 1e-4,
                    "AudioMixer pre-limiter telemetry mismatch: peak=" + lim.getMaxPreLimiterPeak()
                            + " minGain=" + lim.getMinGain());
        } finally {
            defaultMixer.close();
            limitedMixer.close();
        }

        // 2) Single limiting pass even with EQ ON: alwaysLimitOutput=true + EQ ON == alwaysLimitOutput=false + EQ ON bit-for-bit!
        EqualizerSettings boostedEq = EqualizerSettings.of(true, new float[]{6f, 6f, 6f, 6f, 6f, 6f, 6f});
        AudioMixer eqDefault = new AudioMixer(16, 2);
        AudioMixer eqAlways = new AudioMixer(16, 2);
        try {
            eqDefault.setAlwaysLimitOutput(false);
            eqAlways.setAlwaysLimitOutput(true);
            eqDefault.setMasterEqualizer(boostedEq);
            eqAlways.setMasterEqualizer(boostedEq);

            FloatPCM sine = sineStereoPcm(2048, 440.0, 0.75f);
            eqDefault.put(sine, 0, 1f, 1f, true, AudioBus.KEY);
            eqAlways.put(sine, 0, 1f, 1f, true, AudioBus.KEY);

            float[] a = new float[336 * 2];
            float[] b = new float[336 * 2];
            for (int block = 0; block < 4; block++) {
                eqDefault.mix(a, 336, 1f, RATE);
                eqAlways.mix(b, 336, 1f, RATE);
                check(Arrays.equals(rawBits(a), rawBits(b)),
                        "EQ ON + alwaysLimitOutput=true must be bit-for-bit identical to EQ ON + alwaysLimitOutput=false (0 double-limiting) on block " + block);
                for (float s : b) {
                    check(Math.abs(s) <= OutputLimiter.CEILING + 1e-6f,
                            "EQ boosted output must stay capped <= 0.98f, got " + s);
                }
            }
            check(eqAlways.getOutputLimiter().getOverUnityFrames() > 0L,
                    "boosted EQ test signal must actually drive the limiter past 1.0f");
        } finally {
            eqDefault.close();
            eqAlways.close();
        }

        // 3) 0 B steady-state allocation in AudioMixer.mix() with alwaysLimitOutput=true (quiet & overloaded)
        AudioMixer warmup = new AudioMixer(16, 2);
        AudioMixer allocMixer = new AudioMixer(16, 2);
        try {
            warmup.setAlwaysLimitOutput(true);
            warmup.put(v1, 0, 1f, 1f, true, AudioBus.KEY);
            warmup.put(v2, 1, 1f, 1f, true, AudioBus.BG);
            float[] out = new float[336 * 2];
            for (int i = 0; i < 300; i++) {
                warmup.mix(out, 336, 1f, RATE);
            }

            allocMixer.setAlwaysLimitOutput(true);
            allocMixer.put(quiet1, 0, 1f, 1f, true, AudioBus.KEY);
            com.sun.management.ThreadMXBean allocBean = threadAllocBean();
            if (allocBean != null) {
                long tid = Thread.currentThread().getId();
                allocBean.getThreadAllocatedBytes(tid);
                long qBefore = allocBean.getThreadAllocatedBytes(tid);
                allocMixer.mix(out, 336, 1f, RATE);
                long qAfter = allocBean.getThreadAllocatedBytes(tid);
                check(qAfter - qBefore == 0L,
                        "AudioMixer(alwaysLimitOutput=true) quiet mix must allocate 0 B, allocated " + (qAfter - qBefore));

                allocMixer.stop(quiet1);
                allocMixer.put(v1, 0, 1f, 1f, true, AudioBus.KEY);
                allocMixer.put(v2, 1, 1f, 1f, true, AudioBus.BG);
                long hBefore = allocBean.getThreadAllocatedBytes(tid);
                allocMixer.mix(out, 336, 1f, RATE);
                long hAfter = allocBean.getThreadAllocatedBytes(tid);
                check(hAfter - hBefore == 0L,
                        "AudioMixer(alwaysLimitOutput=true) overloaded mix must allocate 0 B, allocated " + (hAfter - hBefore));
            }
        } finally {
            warmup.close();
            allocMixer.close();
        }
    }

    private static void testPortAudioDriverWasapiEndToEndZeroClipsAndDiagnostics() throws Exception {
        String prevDiag = System.getProperty("beatoraja.audioDiagnostics");
        String prevInterval = System.getProperty("beatoraja.audioDiagnostics.intervalMillis");
        System.setProperty("beatoraja.audioDiagnostics", "true");
        System.setProperty("beatoraja.audioDiagnostics.intervalMillis", "60000");

        List<String> logged = Collections.synchronizedList(new ArrayList<>());
        Handler handler = captureLogs(logged);
        Logger global = Logger.getGlobal();
        boolean prevParent = global.getUseParentHandlers();
        global.setUseParentHandlers(false);
        global.addHandler(handler);

        MiniWasapiBackend backend = new MiniWasapiBackend(336, 738);
        CountDownLatch twoWakesDone = new CountDownLatch(2);
        backend.onReleaseBuffer = twoWakesDone::countDown;

        PortAudioDriver driver = null;
        try {
            Config config = new Config();
            AudioConfig ac = new AudioConfig();
            ac.setSampleRate(RATE);
            ac.setDeviceBufferSize(336);
            ac.setDeviceSimultaneousSources(32);
            config.setAudioConfig(ac);

            driver = new PortAudioDriver(
                    config,
                    new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336),
                    backend,
                    null,
                    3000L,
                    2000L);

            AudioMixer inputs = readField(driver, PortAudioDriver.class, "inputs");
            AudioDiagnostics diag = readField(driver, PortAudioDriver.class, "diagnostics");
            check(inputs != null && inputs.isAlwaysLimitOutput(),
                    "PortAudioDriver WASAPI path must enable AudioMixer.alwaysLimitOutput=true");
            check(diag != null && diag.outputLimiterSnapshot() != null && diag.outputLimiterSnapshot().alwaysOn(),
                    "PortAudioDriver WASAPI path must attach AudioMixer to AudioDiagnostics");

            // Feed 0.70f + 0.65f = 1.35f raw mix into AudioMixer
            FloatPCM p1 = constantStereoPcm(4096, 0.70f);
            FloatPCM p2 = constantStereoPcm(4096, 0.65f);
            inputs.put(p1, 0, 1f, 1f, true, AudioBus.KEY);
            inputs.put(p2, 1, 1f, 1f, true, AudioBus.BG);

            backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            check(twoWakesDone.await(5, TimeUnit.SECONDS), "WASAPI worker must complete 2 wakes");

            awaitCondition(() -> diag.wasapiSnapshot().observations() >= 2L,
                    "diagnostics must record both WASAPI wakes");

            // 1) ZERO WasapiSampleConverter clips!
            WasapiTelemetrySnapshot wasapiSnap = diag.wasapiSnapshot();
            check(wasapiSnap.clippedSamples() == 0L && wasapiSnap.clipRuns() == 0L,
                    "1.35f raw mix through OutputLimiter must hit 0 WasapiSampleConverter clips: " + wasapiSnap);
            check(wasapiSnap.maxPreClampPeak() <= OutputLimiter.CEILING + 1e-5f
                            && wasapiSnap.maxPreClampPeak() >= OutputLimiter.CEILING - 1e-3f,
                    "WasapiTelemetry maxPreClampPeak must stay capped at ~0.98f, got " + wasapiSnap.maxPreClampPeak());

            // Verify actual rendered FLOAT32 bytes delivered to WASAPI render buffer
            byte[] rendered = backend.lastReleasedBytes;
            check(rendered != null && rendered.length == 336 * 8, "expected 336 stereo float32 frames");
            ByteBuffer bb = ByteBuffer.wrap(rendered).order(ByteOrder.LITTLE_ENDIAN);
            while (bb.hasRemaining()) {
                float s = bb.getFloat();
                check(Float.isFinite(s) && Math.abs(s) <= OutputLimiter.CEILING + 1e-5f,
                        "rendered WASAPI float32 sample must be finite and <= 0.98f, got " + s);
            }

            // 2) AudioDiagnostics OutputLimiter[...] honestly reports 1.35f pre-limiter peak & overUnity > 0
            OutputLimiterSnapshot limSnap = diag.outputLimiterSnapshot();
            check(limSnap.alwaysOn() && limSnap.overCeilingFrames() >= 672L
                            && limSnap.overUnityFrames() >= 672L && limSnap.limitedFrames() >= 672L
                            && limSnap.nonFiniteSamples() == 0L
                            && Math.abs(limSnap.maxPreLimiterPeak() - 1.35f) < 1e-4f
                            && limSnap.minGain() < 1.0 && Math.abs(limSnap.minGain() - (0.98 / 1.35)) < 1e-4,
                    "OutputLimiterSnapshot mismatch: " + limSnap);

            logged.clear();
            diag.report();
            String reportLine = logged.stream()
                    .filter(m -> m.contains("OutputLimiter["))
                    .findFirst().orElse(null);
            check(reportLine != null, "report() must emit OutputLimiter[...] when mixer is attached");
            check(reportLine.contains("OutputLimiter[alwaysOn=true,")
                            && reportLine.contains("overUnity=672, winOverUnity=672,")
                            && reportLine.contains("maxPreLimiterPeak=1.3500,")
                            && reportLine.contains("minGain=0.7259]"),
                    "OutputLimiter[...] formatted report mismatch: " + reportLine);

            // Advancing window in report() resets window counters while preserving session totals
            OutputLimiterSnapshot afterReport = diag.outputLimiterSnapshot();
            check(afterReport.overUnityFrames() == 672L && afterReport.windowOverUnityFrames() == 0L
                            && afterReport.windowOverCeilingFrames() == 0L && afterReport.windowLimitedFrames() == 0L,
                    "post-report limiter window reset mismatch: " + afterReport);
        } finally {
            if (driver != null) {
                driver.dispose();
            }
            global.removeHandler(handler);
            global.setUseParentHandlers(prevParent);
            restoreProperty("beatoraja.audioDiagnostics", prevDiag);
            restoreProperty("beatoraja.audioDiagnostics.intervalMillis", prevInterval);
        }
    }

    private static void testPortAudioDriverFallbackAndGdxAudioDeviceDriverWiring() throws Exception {
        String prevDiag = System.getProperty("beatoraja.audioDiagnostics");
        String prevInterval = System.getProperty("beatoraja.audioDiagnostics.intervalMillis");
        System.setProperty("beatoraja.audioDiagnostics", "true");
        System.setProperty("beatoraja.audioDiagnostics.intervalMillis", "60000");

        Logger global = Logger.getGlobal();
        boolean prevParent = global.getUseParentHandlers();
        global.setUseParentHandlers(false);
        try {
            // 1) PortAudioDriver non-WASAPI fallback (PortAudio / ASIO) wiring
            {
                Config config = new Config();
                AudioConfig ac = new AudioConfig();
                ac.setSampleRate(RATE);
                ac.setDeviceBufferSize(256);
                ac.setDeviceSimultaneousSources(32);
                config.setAudioConfig(ac);

                CountDownLatch hotBlockWritten = new CountDownLatch(1);
                AtomicReference<float[]> capturedFloatBlock = new AtomicReference<>();
                AtomicReference<AudioMixer> mixerRef = new AtomicReference<>();
                BlockingStream fakeStream = new BlockingStream() {
                    @Override public int getWriteAvailable() { return 512; }
                    @Override public void start() { }
                    @Override public void stop() { }
                    @Override public void abort() { }
                    @Override public void close() { }
                    @Override public StreamInfo getInfo() { return new StreamInfo(); }
                    @Override public boolean write(float[] buf, int frames) {
                        AudioMixer m = mixerRef.get();
                        if (m != null && m.getOutputLimiter().getOverUnityFrames() > 0L
                                && capturedFloatBlock.compareAndSet(null, buf.clone())) {
                            hotBlockWritten.countDown();
                        }
                        try { Thread.sleep(2); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        return false;
                    }
                };
                PortAudioDriver driver = new PortAudioDriver(
                        config,
                        new WasapiConfig(WasapiConfig.Mode.OFF, 0),
                        null,
                        (cfg, frames, flags) -> new PortAudioDriver.StreamOpenResult(fakeStream, 0, null, RATE, 256),
                        3000L,
                        2000L);
                try {
                    AudioMixer inputs = readField(driver, PortAudioDriver.class, "inputs");
                    AudioDiagnostics diag = readField(driver, PortAudioDriver.class, "diagnostics");
                    check(inputs != null && inputs.isAlwaysLimitOutput(),
                            "PortAudioDriver fallback must enable alwaysLimitOutput=true");
                    check(diag != null && diag.outputLimiterSnapshot() != null && diag.outputLimiterSnapshot().alwaysOn(),
                            "PortAudioDriver fallback must attach mixer to AudioDiagnostics");

                    mixerRef.set(inputs);
                    inputs.put(constantStereoPcm(4096, 0.70f), 0, 1f, 1f, true, AudioBus.KEY);
                    inputs.put(constantStereoPcm(4096, 0.65f), 1, 1f, 1f, true, AudioBus.BG);

                    check(hotBlockWritten.await(5, TimeUnit.SECONDS), "PortAudio fallback mixer must write hot block");
                    float[] written = capturedFloatBlock.get();
                    check(written != null && written.length == 256 * 2, "captured fallback float block");
                    for (float s : written) {
                        check(Math.abs(s) <= OutputLimiter.CEILING + 1e-5f,
                                "PortAudio fallback output must be limited <= 0.98f, got " + s);
                    }
                    OutputLimiterSnapshot snap = diag.outputLimiterSnapshot();
                    check(snap.overUnityFrames() > 0L && Math.abs(snap.maxPreLimiterPeak() - 1.35f) < 1e-4f,
                            "PortAudio fallback OutputLimiterSnapshot mismatch: " + snap);
                } finally {
                    driver.dispose();
                }
            }

            // 2) GdxAudioDeviceDriver wiring (alwaysLimitOutput=true + diagnostics.attachMixer + <=0.98f short output)
            {
                Config config = new Config();
                AudioConfig ac = new AudioConfig();
                ac.setSampleRate(RATE);
                ac.setDeviceBufferSize(1024);
                ac.setDeviceSimultaneousSources(32);
                config.setAudioConfig(ac);

                CountDownLatch hotBlockWritten = new CountDownLatch(1);
                AtomicReference<short[]> capturedShortBlock = new AtomicReference<>();
                AtomicReference<AudioMixer> mixerRef = new AtomicReference<>();

                AudioDevice fakeDevice = (AudioDevice) Proxy.newProxyInstance(
                        AudioDevice.class.getClassLoader(),
                        new Class<?>[]{AudioDevice.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "isMono" -> false;
                            case "getLatency" -> 2048;
                            case "writeSamples" -> {
                                short[] samples = (short[]) args[0];
                                AudioMixer m = mixerRef.get();
                                if (m != null && m.getOutputLimiter().getOverUnityFrames() > 0L
                                        && capturedShortBlock.compareAndSet(null, samples.clone())) {
                                    hotBlockWritten.countDown();
                                }
                                try { Thread.sleep(2); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                                yield null;
                            }
                            default -> null;
                        });
                Audio fakeAudio = (Audio) Proxy.newProxyInstance(
                        Audio.class.getClassLoader(),
                        new Class<?>[]{Audio.class},
                        (proxy, method, args) -> "newAudioDevice".equals(method.getName()) ? fakeDevice : null);

                GdxAudioDeviceDriver driver = new GdxAudioDeviceDriver(config, fakeAudio, Thread::new);
                try {
                    AudioMixer inputs = readField(driver, GdxAudioDeviceDriver.class, "inputs");
                    AudioDiagnostics diag = readField(driver, GdxAudioDeviceDriver.class, "diagnostics");
                    check(inputs != null && inputs.isAlwaysLimitOutput(),
                            "GdxAudioDeviceDriver must enable alwaysLimitOutput=true");
                    check(diag != null && diag.outputLimiterSnapshot() != null && diag.outputLimiterSnapshot().alwaysOn(),
                            "GdxAudioDeviceDriver must attach mixer to AudioDiagnostics");

                    mixerRef.set(inputs);
                    inputs.put(constantStereoPcm(4096, 0.70f), 0, 1f, 1f, true, AudioBus.KEY);
                    inputs.put(constantStereoPcm(4096, 0.65f), 1, 1f, 1f, true, AudioBus.BG);

                    check(hotBlockWritten.await(5, TimeUnit.SECONDS), "GdxAudioDeviceDriver must write hot block");
                    short[] written = capturedShortBlock.get();
                    check(written != null && written.length == 1024 * 2, "captured GdxAudioDevice short block");
                    int maxAbsShort = 0;
                    for (short s : written) {
                        int abs = Math.abs((int) s);
                        if (abs > maxAbsShort) maxAbsShort = abs;
                    }
                    // 0.98 * 32767 = 32111.66 -> strictly below hard-clip 32767
                    check(maxAbsShort > 30_000 && maxAbsShort <= 32_150,
                            "GdxAudioDeviceDriver limited short peak expected ~32111 (<=0.98f), got " + maxAbsShort);
                    OutputLimiterSnapshot snap = diag.outputLimiterSnapshot();
                    check(snap.overUnityFrames() > 0L && Math.abs(snap.maxPreLimiterPeak() - 1.35f) < 1e-4f,
                            "GdxAudioDeviceDriver OutputLimiterSnapshot mismatch: " + snap);
                } finally {
                    driver.dispose();
                }
            }
        } finally {
            global.setUseParentHandlers(prevParent);
            restoreProperty("beatoraja.audioDiagnostics", prevDiag);
            restoreProperty("beatoraja.audioDiagnostics.intervalMillis", prevInterval);
        }
    }

    private static FloatPCM constantStereoPcm(int frames, float value) {
        float[] samples = new float[frames * 2];
        Arrays.fill(samples, value);
        return new FloatPCM(2, RATE, 0, samples.length, samples);
    }

    private static FloatPCM sineStereoPcm(int frames, double freqHz, float amp) {
        float[] samples = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            float v = (float) (amp * Math.sin(2.0 * Math.PI * freqHz * i / RATE));
            samples[i * 2] = v;
            samples[i * 2 + 1] = v;
        }
        return new FloatPCM(2, RATE, 0, samples.length, samples);
    }

    private static int[] rawBits(float[] arr) {
        int[] bits = new int[arr.length];
        for (int i = 0; i < arr.length; i++) {
            bits[i] = Float.floatToRawIntBits(arr[i]);
        }
        return bits;
    }

    private static com.sun.management.ThreadMXBean threadAllocBean() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean tmx && tmx.isThreadAllocatedMemorySupported()) {
            tmx.setThreadAllocatedMemoryEnabled(true);
            return tmx;
        }
        return null;
    }

    private static Handler captureLogs(List<String> sink) {
        return new Handler() {
            @Override public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    sink.add(record.getMessage());
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
    }

    private static void awaitCondition(java.util.function.BooleanSupplier cond, String msg) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!cond.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        check(cond.getAsBoolean(), msg);
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object target, Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(target);
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Minimal native-free WASAPI backend for verifying PortAudioDriver WASAPI end-to-end limiting. */
    private static final class MiniWasapiBackend implements WasapiBackend {
        final int periodFrames;
        final int bufferFrames;
        final BlockingQueue<WaitOutcome> waitQueue = new LinkedBlockingQueue<>();
        volatile Runnable onReleaseBuffer;
        volatile byte[] lastReleasedBytes;

        MiniWasapiBackend(int periodFrames, int bufferFrames) {
            this.periodFrames = periodFrames;
            this.bufferFrames = bufferFrames;
        }

        void enqueueWait(WaitOutcome outcome) {
            waitQueue.add(outcome);
        }

        @Override public SessionContext beginThreadSession() {
            return new SessionContext() {
                @Override public boolean isMmcssProAudioActive() { return true; }
                @Override public void signalStop() { waitQueue.offer(WaitOutcome.STOP_REQUESTED); }
                @Override public WaitOutcome waitNext(long timeoutMs) {
                    try {
                        WaitOutcome w = waitQueue.poll(timeoutMs, TimeUnit.MILLISECONDS);
                        return w != null ? w : WaitOutcome.TIMEOUT;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return WaitOutcome.STOP_REQUESTED;
                    }
                }
                @Override public void close() { }
            };
        }

        @Override public List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext session) {
            return List.of(new WasapiConfig.EndpointInfo("{ep-lim}", "Limiter Test DAC", true));
        }

        @Override public ClientHandle activateAudioClient(SessionContext session, String endpointId) {
            return new ClientHandle() {
                @Override public DevicePeriods getDevicePeriods() { return new DevicePeriods(100_000L, 30_000L); }
                @Override public SharedPeriodInfo querySharedEnginePeriod() {
                    return new SharedPeriodInfo(RATE, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK,
                            WasapiSampleFormat.FLOAT32, periodFrames, periodFrames, periodFrames, bufferFrames);
                }
                @Override public boolean isExclusiveFormatSupported(int sr, int ch, WasapiSampleFormat fmt) {
                    return fmt == WasapiSampleFormat.FLOAT32;
                }
                @Override public int initializeExclusive(int sr, int ch, WasapiSampleFormat fmt, long bHns, long pHns) {
                    return S_OK;
                }
                @Override public int initializeSharedLowLatency(int pf) { return S_OK; }
                @Override public int getBufferSize() { return bufferFrames; }
                @Override public long getStreamLatencyHns() { return 30_000L; }
                @Override public int setEventHandle(SessionContext s) { return S_OK; }
                @Override public int getCurrentPadding() { return bufferFrames - periodFrames; }
                @Override public RenderClientHandle getRenderClient() {
                    return new RenderClientHandle() {
                        boolean primed;
                        ByteBuffer acquired;
                        @Override public int acquireBuffer(int frames) {
                            acquired = ByteBuffer.allocate(frames * WasapiSampleFormat.FLOAT32.bytesPerFrame(2))
                                    .order(ByteOrder.LITTLE_ENDIAN);
                            return S_OK;
                        }
                        @Override public void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat f) {
                            WasapiSampleConverter.convertStereo(interleavedStereo, frames, f, acquired);
                        }
                        @Override public int releaseBuffer(int frames, int flags) {
                            if (!primed) {
                                primed = true;
                                acquired = null;
                                return S_OK;
                            }
                            if (acquired != null) {
                                lastReleasedBytes = acquired.array().clone();
                                acquired = null;
                            }
                            Runnable cb = onReleaseBuffer;
                            if (cb != null) cb.run();
                            return S_OK;
                        }
                        @Override public void close() { }
                    };
                }
                @Override public int start() { return S_OK; }
                @Override public int stop() { return S_OK; }
                @Override public int reset() { return S_OK; }
                @Override public void close() { }
            };
        }
    }
}
