package bms.player.beatoraja.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.portaudio.BlockingStream;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;

/**
 * 100% native-free headless regression tests for Phase 3A Windows WASAPI low-latency engine:
 * - Config parsing, Shared/Exclusive period alignment, sample-rate selection
 * - Endpoint identity pinning, duplicate-name ambiguity rejection, non-WASAPI host API bypass
 * - Zero-alloc stereo sample converter (all 5 formats, NaN/Inf/clamp, endianness, MSB alignment, bounds)
 * - WAVEFORMATEX / WAVEFORMATEXTENSIBLE stereo parsing and non-stereo rejection
 * - Full WindowsWasapiEngine state machine, BUFFER_SIZE_NOT_ALIGNED re-activation, Exclusive -> Shared -> PortAudio
 *   fallback, per-step init failure cleanup, cancel-before-start, runtime fatal termination, transient recovery,
 *   idempotent dispose(), join-timeout worker ownership, and PortAudioDriver headless integration.
 */
public final class WindowsWasapiTest {
    public static void main(String[] args) throws Exception {
        assertConfigAndPeriodAlignment();
        assertEndpointIdentityMatching();
        assertSampleConverterAndWaveFormat();
        assertExclusiveLifecycleAlignmentAndConversion();
        assertSharedLowLatencyLifecycleAndPadding();
        assertInitFallbackExclusiveToSharedToPortAudio();
        assertInitStepFailureCleanupTable();
        assertCancelBeforeStart();
        assertRuntimeFaultTerminationAndRecovery();
        assertBufferErrorRecoveryAndFatalCap();
        assertJoinTimeoutWorkerOwnsCleanup();
        assertStartTimeoutOwnershipAndRefusedFallback();
        assertInitTimeoutOwnershipAndRefusedFallback();
        assertExplicitDeviceIdentityEnforcedAcrossBackends();
        assertPortAudioDriverIntegrationHeadless();
        System.out.println("WindowsWasapiTest passed (config, endpoint identity, converter, state machine, faults, cross-backend handoff, cleanup)");
    }

    private static void assertConfigAndPeriodAlignment() {
        check(WasapiConfig.Mode.parse(null) == WasapiConfig.Mode.OFF, "null -> OFF");
        check(WasapiConfig.Mode.parse("") == WasapiConfig.Mode.OFF, "blank -> OFF");
        check(WasapiConfig.Mode.parse("off") == WasapiConfig.Mode.OFF, "off -> OFF");
        check(WasapiConfig.Mode.parse("false") == WasapiConfig.Mode.OFF, "false -> OFF");
        check(WasapiConfig.Mode.parse("disabled") == WasapiConfig.Mode.OFF, "disabled -> OFF");
        check(WasapiConfig.Mode.parse("portaudio") == WasapiConfig.Mode.OFF, "portaudio -> OFF");
        check(WasapiConfig.Mode.parse("bogus") == WasapiConfig.Mode.OFF, "unknown -> OFF");
        check(WasapiConfig.Mode.parse("exclusive") == WasapiConfig.Mode.EXCLUSIVE, "exclusive -> EXCLUSIVE");
        check(WasapiConfig.Mode.parse("EXCL") == WasapiConfig.Mode.EXCLUSIVE, "EXCL -> EXCLUSIVE");
        check(WasapiConfig.Mode.parse("shared-lowlatency") == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "shared-lowlatency -> SHARED_LOWLATENCY");
        check(WasapiConfig.Mode.parse("shared_lowlatency") == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "shared_lowlatency -> SHARED_LOWLATENCY");
        check(WasapiConfig.Mode.parse("shared-low") == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "shared-low -> SHARED_LOWLATENCY");
        check(WasapiConfig.Mode.parse("shared") == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "shared -> SHARED_LOWLATENCY");

        check(new WasapiConfig(null, -10).mode() == WasapiConfig.Mode.OFF, "null mode defaults to OFF");
        check(new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, -10).requestedBufferFrames() == 0,
                "negative requestedBufferFrames clamps to 0");
        check(new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 99999).requestedBufferFrames() == WasapiConfig.MAX_BUFFER_FRAMES,
                "excessive requestedBufferFrames clamps to MAX_BUFFER_FRAMES");

        // Shared engine period selection: [min, max] and exact multiple of fundamental
        // Case 1: NZXT-like (default=480, fundamental=48, min=336, max=480)
        check(WasapiConfig.selectSharedEnginePeriod(0, 480, 48, 336, 480) == 336, "auto selects lowest valid period");
        check(WasapiConfig.selectSharedEnginePeriod(128, 480, 48, 336, 480) == 336, "below min clamps up to min");
        check(WasapiConfig.selectSharedEnginePeriod(336, 480, 48, 336, 480) == 336, "exact min preserved");
        check(WasapiConfig.selectSharedEnginePeriod(350, 480, 48, 336, 480) == 384, "rounds up to fundamental multiple");
        check(WasapiConfig.selectSharedEnginePeriod(480, 480, 48, 336, 480) == 480, "exact max preserved");
        check(WasapiConfig.selectSharedEnginePeriod(1000, 480, 48, 336, 480) == 480, "above max clamps down to max");

        // Case 2: USB Audio-like (default=480, fundamental=480, min=480, max=480) — arbitrary 192/256/384 forbidden
        for (int req : new int[] {0, 144, 192, 256, 384, 480, 1024}) {
            check(WasapiConfig.selectSharedEnginePeriod(req, 480, 480, 480, 480) == 480,
                    "must enforce fundamental=480 for req=" + req);
        }

        // Case 3: min not a multiple of fundamental, and ceil > max edge case
        check(WasapiConfig.selectSharedEnginePeriod(0, 480, 128, 150, 512) == 256,
                "min not multiple of fundamental rounds up to first valid multiple");
        check(WasapiConfig.selectSharedEnginePeriod(220, 200, 100, 100, 250) == 200,
                "when ceilMultiple exceeds max, falls back to largest valid multiple <= max");

        // Case 4: invalid bounds rejected
        check(WasapiConfig.selectSharedEnginePeriod(256, 480, 0, 128, 480) == -1, "fundamental=0 invalid");
        check(WasapiConfig.selectSharedEnginePeriod(256, 480, 48, 0, 480) == -1, "min=0 invalid");
        check(WasapiConfig.selectSharedEnginePeriod(256, 480, 48, 480, 336) == -1, "max<min invalid");
        check(WasapiConfig.selectSharedEnginePeriod(150, 150, 100, 110, 190) == -1, "no multiple in [min,max] invalid");

        // Exclusive period & alignment math
        check(WasapiConfig.selectExclusivePeriodHns(0, 48000, 30_000L, 100_000L) == 30_000L,
                "auto exclusive uses device minPeriodHns");
        check(WasapiConfig.selectExclusivePeriodHns(64, 48000, 30_000L, 100_000L) == 30_000L,
                "exclusive request below minPeriodHns floored at min");
        check(WasapiConfig.selectExclusivePeriodHns(240, 48000, 30_000L, 100_000L) == 50_000L,
                "exclusive request above minPeriodHns honored");
        check(WasapiConfig.selectExclusivePeriodHns(0, 48000, 0L, 100_000L) == 100_000L,
                "fallback to defaultPeriodHns when min is 0");
        check(WasapiConfig.alignedFramesToHns(144, 48000) == 30_000L, "144f @ 48kHz == 30000 hns");
        check(WasapiConfig.alignedFramesToHns(160, 48000) == 33_333L, "160f @ 48kHz == 33333 hns");
        check(WasapiConfig.alignedFramesToHns(0, 48000) == -1L, "0 aligned frames invalid");

        // Sample rate candidate ordering
        check(Arrays.equals(WasapiConfig.candidateSampleRates(96000, 48000), new int[] {96000, 48000, 44100}),
                "candidateSampleRates order with 96k");
        check(Arrays.equals(WasapiConfig.candidateSampleRates(48000, 48000), new int[] {48000, 44100}),
                "candidateSampleRates deduplicates 48k");
        check(Arrays.equals(WasapiConfig.candidateSampleRates(0, 44100), new int[] {44100, 48000}),
                "candidateSampleRates honors device default first when configured is 0");
    }

    private static void assertEndpointIdentityMatching() {
        List<WasapiConfig.EndpointInfo> endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-nzxt}", "Headphones (NZXT Capsule Elite)", true),
                new WasapiConfig.EndpointInfo("{ep-usb}", "\u626c\u58f0\u5668 (USB Audio)", false),
                new WasapiConfig.EndpointInfo("{ep-dup-1}", "Duplicate Speaker", false),
                new WasapiConfig.EndpointInfo("{ep-dup-2}", "Duplicate Speaker", false)
        );

        // Blank driver -> default console endpoint pinned by immutable id
        var defMatch = WasapiConfig.matchEndpoint("", endpoints);
        check(defMatch.status() == WasapiConfig.MatchStatus.MATCHED
                && "{ep-nzxt}".equals(defMatch.endpoint().id()), "blank selects default endpoint");

        // Exact WASAPI prefixed UTF-16 CJK name
        var cjkMatch = WasapiConfig.matchEndpoint("Windows WASAPI : \u626c\u58f0\u5668 (USB Audio)", endpoints);
        check(cjkMatch.status() == WasapiConfig.MatchStatus.MATCHED
                && "{ep-usb}".equals(cjkMatch.endpoint().id()), "UTF-16 CJK friendlyName matches exact endpoint");

        // Legacy bare friendlyName
        var bareMatch = WasapiConfig.matchEndpoint("Headphones (NZXT Capsule Elite)", endpoints);
        check(bareMatch.status() == WasapiConfig.MatchStatus.MATCHED
                && "{ep-nzxt}".equals(bareMatch.endpoint().id()), "bare friendlyName matches exact endpoint");

        // Explicit non-WASAPI host APIs MUST bypass WASAPI untouched
        for (String nonWasapi : List.of("ASIO : ASIO4ALL v2", "MME : Speakers", "Windows DirectSound : Primary")) {
            check(WasapiConfig.isExplicitNonWasapiHostApi(nonWasapi), "detect non-WASAPI: " + nonWasapi);
            var m = WasapiConfig.matchEndpoint(nonWasapi, endpoints);
            check(m.status() == WasapiConfig.MatchStatus.NON_WASAPI_HOST_API && m.endpoint() == null,
                    "non-WASAPI returns NON_WASAPI_HOST_API: " + nonWasapi);
        }

        // Duplicate friendlyName MUST be rejected as ambiguous (never pick arbitrarily)
        var dupMatch = WasapiConfig.matchEndpoint("Windows WASAPI : Duplicate Speaker", endpoints);
        check(dupMatch.status() == WasapiConfig.MatchStatus.AMBIGUOUS_NAME && dupMatch.endpoint() == null,
                "duplicate friendlyName rejected as AMBIGUOUS_NAME");

        // Missing explicit name MUST NOT silently fall back to default speaker
        var missingMatch = WasapiConfig.matchEndpoint("Windows WASAPI : Unplugged DAC", endpoints);
        check(missingMatch.status() == WasapiConfig.MatchStatus.NOT_FOUND && missingMatch.endpoint() == null,
                "missing device rejected as NOT_FOUND");

        // Blank driver when no endpoint is marked default
        var noDef = WasapiConfig.matchEndpoint(null, List.of(
                new WasapiConfig.EndpointInfo("{ep-1}", "Only Non-Default", false)));
        check(noDef.status() == WasapiConfig.MatchStatus.NO_DEFAULT_ENDPOINT,
                "missing default endpoint rejected as NO_DEFAULT_ENDPOINT");

        check(WasapiConfig.matchEndpoint("", List.of()).status() == WasapiConfig.MatchStatus.NOT_FOUND,
                "empty endpoint list returns NOT_FOUND");
    }

    private static void assertSampleConverterAndWaveFormat() {
        check(WasapiSampleConverter.sanitizeSample(Float.NaN) == 0f, "NaN -> 0");
        check(WasapiSampleConverter.sanitizeSample(Float.POSITIVE_INFINITY) == 1f, "+Inf -> +1");
        check(WasapiSampleConverter.sanitizeSample(Float.NEGATIVE_INFINITY) == -1f, "-Inf -> -1");
        check(WasapiSampleConverter.sanitizeSample(1.75f) == 1f, ">1 clamps to +1");
        check(WasapiSampleConverter.sanitizeSample(-2.25f) == -1f, "<-1 clamps to -1");

        // 5 stereo frames (10 samples) exercising boundaries, stereo interleaving, NaN, +/-Inf, out-of-range
        float[] src = {
                -1.0f, 1.0f,
                0.0f, 0.5f,
                Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, 1.75f,
                -1.75f, -0.5f
        };
        int frames = 5;

        // FLOAT32 (with non-zero initial position check)
        ByteBuffer f32 = ByteBuffer.allocate(4 + frames * 8).order(ByteOrder.LITTLE_ENDIAN);
        f32.position(4);
        WasapiSampleConverter.convertStereo(src, frames, WasapiSampleFormat.FLOAT32, f32);
        check(f32.position() == 4 + frames * 8, "FLOAT32 advances position accurately");
        float[] expectedF32 = {-1f, 1f, 0f, 0.5f, 0f, 1f, -1f, 1f, -1f, -0.5f};
        for (int i = 0; i < expectedF32.length; i++) {
            check(Float.compare(f32.getFloat(4 + i * 4), expectedF32[i]) == 0,
                    "FLOAT32 sample " + i + " mismatch");
        }

        // PCM16
        ByteBuffer p16 = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN);
        WasapiSampleConverter.convertStereo(src, frames, WasapiSampleFormat.PCM16, p16);
        short[] expected16 = {-32768, 32767, 0, 16384, 0, 32767, -32768, 32767, -32768, -16384};
        for (int i = 0; i < expected16.length; i++) {
            check(p16.getShort(i * 2) == expected16[i], "PCM16 sample " + i + " got " + p16.getShort(i * 2));
        }

        // PCM24_PACKED (3-byte little-endian)
        ByteBuffer p24 = ByteBuffer.allocate(frames * 6).order(ByteOrder.LITTLE_ENDIAN);
        WasapiSampleConverter.convertStereo(src, frames, WasapiSampleFormat.PCM24_PACKED, p24);
        check(p24.position() == frames * 6, "PCM24_PACKED writes 6 bytes per stereo frame");
        // Sample 0: -1.0 -> -8388608 = 0x800000 -> LE bytes [0x00, 0x00, 0x80]
        check(p24.get(0) == 0x00 && p24.get(1) == 0x00 && p24.get(2) == (byte) 0x80,
                "PCM24_PACKED -1.0 LE byte order");
        // Sample 1: +1.0 -> +8388607 = 0x7FFFFF -> LE bytes [0xFF, 0xFF, 0x7F]
        check(p24.get(3) == (byte) 0xFF && p24.get(4) == (byte) 0xFF && p24.get(5) == 0x7F,
                "PCM24_PACKED +1.0 LE byte order");
        // Sample 2: 0.0 -> [0x00, 0x00, 0x00]
        check(p24.get(6) == 0 && p24.get(7) == 0 && p24.get(8) == 0, "PCM24_PACKED 0.0");
        // Sample 3: +0.5 -> round(0.5 * 8388607) = 4194304 = 0x400000 -> LE [0x00, 0x00, 0x40]
        check(p24.get(9) == 0x00 && p24.get(10) == 0x00 && p24.get(11) == 0x40,
                "PCM24_PACKED +0.5 LE byte order");
        // Sample 4: NaN -> 0
        check(p24.get(12) == 0 && p24.get(13) == 0 && p24.get(14) == 0, "PCM24_PACKED NaN -> 0");
        // Sample 5: +Inf -> +1.0 -> [0xFF, 0xFF, 0x7F]
        check(p24.get(15) == (byte) 0xFF && p24.get(16) == (byte) 0xFF && p24.get(17) == 0x7F,
                "PCM24_PACKED +Inf -> +1.0");

        // PCM24_IN_32 (MSB-aligned in 32-bit container: low byte MUST be 0x00)
        ByteBuffer p24in32 = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN);
        WasapiSampleConverter.convertStereo(src, frames, WasapiSampleFormat.PCM24_IN_32, p24in32);
        int[] expected24in32 = {
                0x80000000, 0x7FFFFF00,
                0x00000000, 0x40000000,
                0x00000000, 0x7FFFFF00,
                0x80000000, 0x7FFFFF00,
                0x80000000, 0xC0000000
        };
        for (int i = 0; i < expected24in32.length; i++) {
            int actual = p24in32.getInt(i * 4);
            check((actual & 0xFF) == 0, "PCM24_IN_32 low byte must be zero at " + i);
            check(actual == expected24in32[i], "PCM24_IN_32 sample " + i + " expected 0x"
                    + Integer.toHexString(expected24in32[i]) + " got 0x" + Integer.toHexString(actual));
        }

        // PCM32
        ByteBuffer p32 = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN);
        WasapiSampleConverter.convertStereo(src, frames, WasapiSampleFormat.PCM32, p32);
        check(p32.getInt(0) == Integer.MIN_VALUE, "PCM32 -1.0 -> MIN_VALUE");
        check(p32.getInt(4) == Integer.MAX_VALUE, "PCM32 +1.0 -> MAX_VALUE");
        check(p32.getInt(8) == 0, "PCM32 0.0 -> 0");
        check(p32.getInt(16) == 0, "PCM32 NaN -> 0");
        check(p32.getInt(20) == Integer.MAX_VALUE, "PCM32 +Inf -> MAX_VALUE");
        check(p32.getInt(24) == Integer.MIN_VALUE, "PCM32 -Inf -> MIN_VALUE");

        // Bounds checks
        expectIllegalArg(() -> WasapiSampleConverter.convertStereo(src, -1, WasapiSampleFormat.FLOAT32, f32));
        expectIllegalArg(() -> WasapiSampleConverter.convertStereo(src, 1, null, f32));
        expectIllegalArg(() -> WasapiSampleConverter.convertStereo(new float[1], 1, WasapiSampleFormat.FLOAT32,
                ByteBuffer.allocate(8)));
        expectIllegalArg(() -> WasapiSampleConverter.convertStereo(src, 2, WasapiSampleFormat.PCM24_PACKED,
                ByteBuffer.allocate(11))); // needs 12 bytes

        // WAVEFORMATEXTENSIBLE round-trip for all 5 formats
        ByteBuffer wfx = ByteBuffer.allocate(WasapiSampleConverter.WAVEFORMATEXTENSIBLE_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        for (WasapiSampleFormat fmt : WasapiSampleFormat.values()) {
            WasapiSampleConverter.writeWaveFormatExtensible(wfx, 48000, 2, fmt);
            var parsed = WasapiSampleConverter.parseStereoWaveFormat(wfx);
            check(parsed != null && parsed.channels() == 2 && parsed.sampleRate() == 48000
                    && parsed.channelMask() == WasapiSampleConverter.SPEAKER_STEREO_MASK
                    && parsed.sampleFormat() == fmt, "round-trip failed for " + fmt);
        }

        // Channel mask 0 is allowed for stereo
        WasapiSampleConverter.writeWaveFormatExtensible(wfx, 44100, 2, WasapiSampleFormat.FLOAT32);
        wfx.putInt(20, 0);
        check(WasapiSampleConverter.parseStereoWaveFormat(wfx) != null, "channelMask=0 stereo accepted");

        // Non-stereo channel mask MUST be rejected
        wfx.putInt(20, 0x3F);
        check(WasapiSampleConverter.parseStereoWaveFormat(wfx) == null, "5.1 channel mask rejected");

        // Surround channels rejected
        WasapiSampleConverter.writeWaveFormatExtensible(wfx, 48000, 6, WasapiSampleFormat.FLOAT32);
        check(WasapiSampleConverter.parseStereoWaveFormat(wfx) == null, "6-channel rejected");

        // Mono rejected
        WasapiSampleConverter.writeWaveFormatExtensible(wfx, 48000, 1, WasapiSampleFormat.PCM16);
        check(WasapiSampleConverter.parseStereoWaveFormat(wfx) == null, "1-channel rejected");

        // Invalid blockAlign rejected
        WasapiSampleConverter.writeWaveFormatExtensible(wfx, 48000, 2, WasapiSampleFormat.PCM16);
        wfx.putShort(12, (short) 8); // should be 4
        check(WasapiSampleConverter.parseStereoWaveFormat(wfx) == null, "invalid blockAlign rejected");

        // Plain 18-byte WAVE_FORMAT_PCM and WAVE_FORMAT_IEEE_FLOAT accepted
        ByteBuffer plain18 = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
        plain18.putShort(0, (short) WasapiSampleConverter.WAVE_FORMAT_PCM);
        plain18.putShort(2, (short) 2);
        plain18.putInt(4, 48000);
        plain18.putInt(8, 48000 * 4);
        plain18.putShort(12, (short) 4);
        plain18.putShort(14, (short) 16);
        plain18.putShort(16, (short) 0);
        var parsedPlain = WasapiSampleConverter.parseStereoWaveFormat(plain18);
        check(parsedPlain != null && parsedPlain.sampleFormat() == WasapiSampleFormat.PCM16,
                "plain 18-byte stereo PCM16 accepted");
    }

    private static void assertExclusiveLifecycleAlignmentAndConversion() throws Exception {
        FakeWasapiBackend backend = new FakeWasapiBackend();
        backend.endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-nzxt}", "Headphones (NZXT Capsule Elite)", true));
        backend.supportedExclusiveFormats = EnumSet.of(WasapiSampleFormat.PCM24_PACKED);
        backend.firstExclusiveAlignFailureFrames = 160; // triggers AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED -> re-activate!
        backend.exclusiveBufferFrames = 160;
        backend.streamLatencyHns = 33_333L;

        AtomicLong fakeClock = new AtomicLong(1_000_000_000L);
        CountDownLatch rendered3 = new CountDownLatch(3);
        AtomicInteger mixCalls = new AtomicInteger();

        WindowsWasapiEngine engine = WindowsWasapiEngine.open(
                backend,
                new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "",
                48000,
                (out, frames, pitch, rate) -> {
                    check(frames == 160 && rate == 48000, "unexpected Exclusive mix args");
                    int call = mixCalls.incrementAndGet();
                    out[0] = -1.0f;
                    out[1] = 1.0f;
                    out[2] = 0.0f;
                    out[3] = 0.5f;
                    fakeClock.addAndGet(3_333_333L);
                    if (call <= 3) rendered3.countDown();
                },
                () -> 1.0,
                () -> 1.0,
                fakeClock::get,
                3000L,
                2000L,
                null);

        check(engine != null, "Exclusive engine should open");
        check(engine.getState() == WindowsWasapiEngine.State.READY, "engine must pause in READY until start()");
        check(backend.startCalls.get() == 0, "IAudioClient::Start must not be called before engine.start()");
        var info = engine.getOpenInfo();
        check(info.activeMode() == WasapiConfig.Mode.EXCLUSIVE, "activeMode == EXCLUSIVE");
        check("{ep-nzxt}".equals(info.endpointId()), "pinned endpointId preserved");
        check(info.format() == WasapiSampleFormat.PCM24_PACKED, "negotiated PCM24_PACKED");
        check(info.actualBufferFrames() == 160 && info.periodFrames() == 160, "aligned 160f buffer & period");
        check(Math.abs(info.reportedStreamLatencyMs() - 3.3333) < 0.01, "reportedStreamLatencyMs parsed");
        check(backend.lastExclusiveBufferHns == backend.lastExclusivePeriodHns
                && backend.lastExclusivePeriodHns == WasapiConfig.alignedFramesToHns(160, 48000),
                "re-initialized Exclusive with aligned bufferHns == periodHns");
        check(backend.activatedEndpointIds.stream().allMatch("{ep-nzxt}"::equals),
                "all activations stayed on pinned endpointId");
        check(backend.primeSilentReleases.get() == 1, "pre-filled 1 silent buffer before Start()");

        AudioDiagnostics diag = new AudioDiagnostics("WASAPI-test", 48000, 160, 60000);
        engine.setDiagnostics(diag);

        // Queue 3 audio ready wakes then block until stop
        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);

        check(engine.start(), "engine.start() should succeed");
        check(rendered3.await(5, TimeUnit.SECONDS), "must render 3 periods");
        check(backend.startCalls.get() == 1, "IAudioClient::Start called exactly once");

        // Verify exact PCM24_PACKED bytes written to fake WASAPI render buffer
        byte[] lastBytes = backend.lastReleasedBytes;
        check(lastBytes != null && lastBytes.length == 160 * 6, "render buffer length == 160 * 6");
        check(lastBytes[0] == 0x00 && lastBytes[1] == 0x00 && lastBytes[2] == (byte) 0x80,
                "rendered L=-1.0 PCM24_PACKED");
        check(lastBytes[3] == (byte) 0xFF && lastBytes[4] == (byte) 0xFF && lastBytes[5] == 0x7F,
                "rendered R=+1.0 PCM24_PACKED");

        // Advance fake clock during dispose to verify stopToExitMs telemetry
        backend.onWaitStop = () -> fakeClock.addAndGet(2_500_000L);
        engine.dispose();
        engine.dispose(); // idempotent!
        engine.dispose();

        check(!engine.isWorkerAlive(), "worker exited cleanly");
        check(engine.getState() == WindowsWasapiEngine.State.CLOSED, "final state CLOSED");
        var summary = engine.getSummary();
        check(summary.completed() == 3 && summary.fatal() == 0 && summary.underflow() == 0
                && summary.timeout() == 0 && summary.cancelled() == 1, "summary counters exact: " + summary);
        check(summary.stopToExitMs() >= 2.4, "stopToExitMs recorded: " + summary.stopToExitMs());
        var snap = diag.snapshot();
        check(snap.returned() == 3 && snap.returnedFrames() == 480 && snap.fatal() == 0,
                "AudioDiagnostics exact: " + snap);
        check(backend.stopCalls.get() == 1, "IAudioClient::Stop called once");
        backend.assertZeroLeaks("Exclusive lifecycle");
        diag.close();
    }

    private static void assertSharedLowLatencyLifecycleAndPadding() throws Exception {
        FakeWasapiBackend backend = new FakeWasapiBackend();
        backend.endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-nzxt}", "Headphones (NZXT Capsule Elite)", true));
        backend.sharedPeriodInfo = new WasapiBackend.SharedPeriodInfo(
                48000, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK, WasapiSampleFormat.FLOAT32,
                480, 48, 336, 480);
        backend.sharedBufferFrames = 738;
        backend.streamLatencyHns = 153_750L;

        // Padding sequence: 738 (available=0 -> skip!), 402 (available=336), 400 (available=338)
        backend.paddingQueue.add(738);
        backend.paddingQueue.add(402);
        backend.paddingQueue.add(400);

        AtomicLong fakeClock = new AtomicLong(10_000_000L);
        List<Integer> mixedFrames = new ArrayList<>();
        CountDownLatch done2 = new CountDownLatch(2);

        WindowsWasapiEngine engine = WindowsWasapiEngine.open(
                backend,
                new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 200),
                "Windows WASAPI : Headphones (NZXT Capsule Elite)",
                48000,
                (out, frames, pitch, rate) -> {
                    mixedFrames.add(frames);
                    // Trigger a delayed wake (> 2 * 7ms = 14ms) before the second mixed buffer
                    fakeClock.addAndGet(20_000_000L);
                    done2.countDown();
                },
                () -> 1.0,
                () -> 1.0,
                fakeClock::get,
                3000L,
                2000L,
                null);

        check(engine != null, "Shared-lowlatency engine should open");
        var info = engine.getOpenInfo();
        check(info.activeMode() == WasapiConfig.Mode.SHARED_LOWLATENCY, "activeMode == SHARED_LOWLATENCY");
        check(backend.lastSharedPeriodFrames == 336, "period aligned to min 336 (multiple of 48)");
        check(info.actualBufferFrames() == 738 && info.periodFrames() == 336,
                "separates actualBufferFrames (738) from periodFrames (336)");
        check(Math.abs(info.periodMs() - 7.0) < 0.001, "periodMs == 7.0");
        check(Math.abs(info.reportedStreamLatencyMs() - 15.375) < 0.001, "reportedStreamLatencyMs == 15.375");

        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        check(engine.start(), "Shared engine starts");
        check(done2.await(5, TimeUnit.SECONDS), "rendered both non-zero padding wakes");

        engine.dispose();
        check(mixedFrames.equals(List.of(336, 338)), "skipped 0-available wake and mixed exact available frames: " + mixedFrames);
        check(engine.getSummary().completed() == 2 && engine.getSummary().delayedWakes() == 1,
                "delayed wake counted: " + engine.getSummary());
        backend.assertZeroLeaks("Shared low-latency");
    }

    private static void assertInitFallbackExclusiveToSharedToPortAudio() throws Exception {
        // Case A: Exclusive DEVICE_IN_USE -> falls back to SHARED_LOWLATENCY on the SAME pinned endpointId
        FakeWasapiBackend b1 = new FakeWasapiBackend();
        b1.endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-default}", "Default Speaker", true),
                new WasapiConfig.EndpointInfo("{ep-target}", "Target Headphones", false));
        b1.exclusiveInitHrOverride = WasapiBackend.AUDCLNT_E_DEVICE_IN_USE;
        WindowsWasapiEngine e1 = WindowsWasapiEngine.open(
                b1, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "Windows WASAPI : Target Headphones", 48000,
                (out, frames, p, r) -> { }, () -> 1.0, () -> 1.0);
        check(e1 != null && e1.getOpenInfo().activeMode() == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "Exclusive DEVICE_IN_USE falls back to SHARED_LOWLATENCY");
        check("{ep-target}".equals(e1.getOpenInfo().endpointId()),
                "fallback stayed on pinned endpointId");
        check(b1.activatedEndpointIds.stream().allMatch("{ep-target}"::equals),
                "never touched another endpoint during fallback");
        e1.dispose();
        b1.assertZeroLeaks("Exclusive->Shared fallback");

        // Case B: Exclusive NOT_ALLOWED AND Shared fails -> returns null with zero leaks (for PortAudio fallback)
        FakeWasapiBackend b2 = new FakeWasapiBackend();
        b2.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        b2.exclusiveInitHrOverride = WasapiBackend.AUDCLNT_E_EXCLUSIVE_MODE_NOT_ALLOWED;
        b2.sharedInitHrOverride = WasapiBackend.AUDCLNT_E_UNSUPPORTED_FORMAT;
        WindowsWasapiEngine e2 = WindowsWasapiEngine.open(
                b2, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                (out, frames, p, r) -> { }, () -> 1.0, () -> 1.0);
        check(e2 == null, "both Exclusive and Shared failing returns null for PortAudio fallback");
        b2.assertZeroLeaks("Exclusive->Shared->PortAudio fallback");

        // Case C: Exclusive pre-fill GetBuffer fails -> closes Exclusive renderClient & falls back to Shared
        FakeWasapiBackend b3 = new FakeWasapiBackend();
        b3.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        b3.failPrimeAcquireOnExclusive = true;
        WindowsWasapiEngine e3 = WindowsWasapiEngine.open(
                b3, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                (out, frames, p, r) -> { }, () -> 1.0, () -> 1.0);
        check(e3 != null && e3.getOpenInfo().activeMode() == WasapiConfig.Mode.SHARED_LOWLATENCY,
                "Exclusive pre-fill failure falls back cleanly to Shared");
        e3.dispose();
        b3.assertZeroLeaks("Exclusive pre-fill fallback");
    }

    private static void assertInitStepFailureCleanupTable() {
        // 1. Non-WASAPI host API: worker never even created
        FakeWasapiBackend bAsio = new FakeWasapiBackend();
        check(WindowsWasapiEngine.open(bAsio, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "ASIO : Focusrite USB ASIO", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0) == null,
                "ASIO skips WASAPI");
        check(bAsio.sessionOpenCalls.get() == 0, "ASIO must not open COM session");

        // 2. beginThreadSession throws
        FakeWasapiBackend bSess = new FakeWasapiBackend();
        bSess.throwOnBeginSession = true;
        check(WindowsWasapiEngine.open(bSess, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0) == null, "beginSession throw -> null");
        bSess.assertZeroLeaks("beginSession throw");

        // 3. Empty endpoints
        FakeWasapiBackend bEmpty = new FakeWasapiBackend();
        bEmpty.endpoints = List.of();
        check(WindowsWasapiEngine.open(bEmpty, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0) == null, "empty endpoints -> null");
        bEmpty.assertZeroLeaks("empty endpoints");

        // 4. Duplicate friendlyName (ambiguous)
        FakeWasapiBackend bDup = new FakeWasapiBackend();
        bDup.endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-1}", "USB", true),
                new WasapiConfig.EndpointInfo("{ep-2}", "USB", false));
        check(WindowsWasapiEngine.open(bDup, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "Windows WASAPI : USB", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0) == null,
                "ambiguous name -> null");
        bDup.assertZeroLeaks("ambiguous name");

        // 5-10. Shared/Exclusive step failures
        for (String stage : List.of("activateNull", "periodsNull", "setEventFail", "renderNull",
                "primeAcquireFail", "primeReleaseFail")) {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            switch (stage) {
                case "activateNull" -> b.activateReturnsNull = true;
                case "periodsNull" -> b.periodsReturnsNull = true;
                case "setEventFail" -> b.setEventHr = -1;
                case "renderNull" -> b.renderClientReturnsNull = true;
                case "primeAcquireFail" -> b.primeAcquireHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
                case "primeReleaseFail" -> b.primeReleaseHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
            }
            WasapiConfig.Mode mode = "periodsNull".equals(stage)
                    ? WasapiConfig.Mode.EXCLUSIVE : WasapiConfig.Mode.SHARED_LOWLATENCY;
            if ("periodsNull".equals(stage)) b.sharedInitHrOverride = -1;
            WindowsWasapiEngine e = WindowsWasapiEngine.open(b, new WasapiConfig(mode, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0);
            check(e == null, "stage " + stage + " must fail cleanly");
            b.assertZeroLeaks("init failure stage " + stage);
        }

        // 11. IAudioClient::Start() fails -> engine.start() returns false & cleans up with zero leaks
        FakeWasapiBackend bStart = new FakeWasapiBackend();
        bStart.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        bStart.startHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
        WindowsWasapiEngine eStart = WindowsWasapiEngine.open(bStart, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                "", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0);
        check(eStart != null, "open succeeds before Start");
        check(!eStart.start(), "start() returns false when IAudioClient::Start fails");
        eStart.dispose();
        check(eStart.getSummary().fatal() == 1 && eStart.getSummary().terminationReason().startsWith("start-failed"),
                "start failure recorded: " + eStart.getSummary());
        bStart.assertZeroLeaks("start failure");
    }

    private static void assertCancelBeforeStart() {
        FakeWasapiBackend backend = new FakeWasapiBackend();
        backend.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        AtomicInteger exitCalls = new AtomicInteger();
        WindowsWasapiEngine engine = WindowsWasapiEngine.open(
                backend, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                exitCalls::incrementAndGet);
        check(engine != null && engine.getState() == WindowsWasapiEngine.State.READY, "ready before cancel");
        engine.dispose();
        check(!engine.isWorkerAlive() && engine.getState() == WindowsWasapiEngine.State.CLOSED, "closed after cancel");
        check(backend.startCalls.get() == 0 && backend.stopCalls.get() == 0,
                "cancelled engine never calls Start or Stop");
        check("cancelled-before-start".equals(engine.getSummary().terminationReason()),
                "terminationReason == cancelled-before-start");
        check(exitCalls.get() == 0, "onWorkerExit only fires for started engines");
        backend.assertZeroLeaks("cancel-before-start");
    }

    private static void assertRuntimeFaultTerminationAndRecovery() throws Exception {
        // Case A: AUDCLNT_E_DEVICE_INVALIDATED on acquireBuffer -> immediate fatal stop, no retry, no speaker switch
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            b.runtimeAcquireHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
            CountDownLatch exited = new CountDownLatch(1);
            AudioDiagnostics diag = new AudioDiagnostics("test", 48000, 144, 60000);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            int activationsBeforeStart = b.activatedEndpointIds.size();
            e.setDiagnostics(diag);
            b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits immediately on DEVICE_INVALIDATED");
            e.dispose();
            check(e.getSummary().fatal() == 1 && e.getSummary().attempts() == 1,
                    "no retry on DEVICE_INVALIDATED: " + e.getSummary());
            check(b.activatedEndpointIds.size() == activationsBeforeStart, "no silent speaker re-activation");
            check(diag.snapshot().fatal() == 1, "AudioDiagnostics fatal==1");
            b.assertZeroLeaks("runtime acquireBuffer invalidated");
            diag.close();
        }

        // Case B: AUDCLNT_E_DEVICE_INVALIDATED on releaseBuffer
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            b.runtimeReleaseHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
            CountDownLatch exited = new CountDownLatch(1);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits on ReleaseBuffer failure");
            e.dispose();
            check(e.getSummary().fatal() == 1 && e.getSummary().terminationReason().startsWith("releaseBuffer-failed"),
                    "releaseBuffer fatal: " + e.getSummary());
            b.assertZeroLeaks("runtime releaseBuffer invalidated");
        }

        // Case C: AUDCLNT_E_DEVICE_INVALIDATED on GetCurrentPadding (Shared mode)
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            b.paddingQueue.add(WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED);
            CountDownLatch exited = new CountDownLatch(1);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits on GetCurrentPadding failure");
            e.dispose();
            check(e.getSummary().fatal() == 1 && e.getSummary().terminationReason().startsWith("padding-failed"),
                    "padding fatal: " + e.getSummary());
            b.assertZeroLeaks("runtime padding invalidated");
        }

        // Case D: WaitOutcome.ERROR -> immediate fatal stop
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            CountDownLatch exited = new CountDownLatch(1);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            b.enqueueWait(WasapiBackend.WaitOutcome.ERROR);
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits on wait error");
            e.dispose();
            check(e.getSummary().fatal() == 1 && "wait-error".equals(e.getSummary().terminationReason()),
                    "wait-error fatal: " + e.getSummary());
            b.assertZeroLeaks("runtime wait-error");
        }

        // Case E: TIMEOUT recovery then fatal cap at MAX_CONSECUTIVE_TIMEOUTS
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            CountDownLatch exited = new CountDownLatch(1);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            // 3 timeouts -> 1 recovery AUDIO_READY -> MAX_CONSECUTIVE_TIMEOUTS timeouts -> fatal exit
            for (int i = 0; i < 3; i++) b.enqueueWait(WasapiBackend.WaitOutcome.TIMEOUT);
            b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            for (int i = 0; i < WindowsWasapiEngine.MAX_CONSECUTIVE_TIMEOUTS; i++) {
                b.enqueueWait(WasapiBackend.WaitOutcome.TIMEOUT);
            }
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits after MAX_CONSECUTIVE_TIMEOUTS");
            e.dispose();
            var s = e.getSummary();
            check(s.completed() == 1 && s.timeout() == 3 + WindowsWasapiEngine.MAX_CONSECUTIVE_TIMEOUTS
                    && s.fatal() == 1, "timeout recovery + cap exact: " + s);
            b.assertZeroLeaks("runtime timeout cap");
        }

        // Case F: Transient AUDCLNT_E_BUFFER_TOO_LARGE recovery then fatal cap
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            b.runtimeAcquireHrQueue.add(WasapiBackend.AUDCLNT_E_BUFFER_TOO_LARGE);
            b.runtimeAcquireHrQueue.add(WasapiBackend.AUDCLNT_E_BUFFER_TOO_LARGE);
            b.runtimeAcquireHrQueue.add(WasapiBackend.S_OK);
            for (int i = 0; i < WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS; i++) {
                b.runtimeAcquireHrQueue.add(WasapiBackend.AUDCLNT_E_BUFFER_TOO_LARGE);
            }
            CountDownLatch exited = new CountDownLatch(1);
            AudioDiagnostics diag = new AudioDiagnostics("test", 48000, 144, 60000);
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                    exited::countDown);
            e.setDiagnostics(diag);
            for (int i = 0; i < 3 + WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS; i++) {
                b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            }
            check(e.start(), "starts");
            e.confirmActiveOwner();
            check(exited.await(5, TimeUnit.SECONDS), "exits after transient buffer error cap");
            e.dispose();
            var s = e.getSummary();
            check(s.completed() == 1
                    && s.underflow() == 2 + WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS
                    && s.fatal() == 1, "transient buffer error recovery + cap: " + s);
            check(diag.snapshot().fatal() == 1, "AudioDiagnostics records fatal on transient cap");
            b.assertZeroLeaks("runtime transient buffer error cap");
            diag.close();
        }
    }

    private static void assertBufferErrorRecoveryAndFatalCap() throws Exception {
        // AUDCLNT_E_BUFFER_ERROR (0x88890018): single/transient errors must wait for next pass and recover;
        // MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS consecutive errors must terminate cleanly with fatal=1.
        FakeWasapiBackend b = new FakeWasapiBackend();
        b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        b.runtimeAcquireHrQueue.add(WasapiBackend.AUDCLNT_E_BUFFER_ERROR);
        b.runtimeAcquireHrQueue.add(WasapiBackend.S_OK);
        for (int i = 0; i < WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS; i++) {
            b.runtimeAcquireHrQueue.add(WasapiBackend.AUDCLNT_E_BUFFER_ERROR);
        }
        CountDownLatch exited = new CountDownLatch(1);
        AudioDiagnostics diag = new AudioDiagnostics("test", 48000, 144, 60000);
        WindowsWasapiEngine e = WindowsWasapiEngine.open(
                b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 2000L,
                exited::countDown);
        e.setDiagnostics(diag);
        for (int i = 0; i < 2 + WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS; i++) {
            b.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
        }
        check(e.start(), "starts");
        e.confirmActiveOwner();
        check(exited.await(5, TimeUnit.SECONDS), "exits after AUDCLNT_E_BUFFER_ERROR cap");
        e.dispose();
        var s = e.getSummary();
        check(s.completed() == 1
                && s.underflow() == 1 + WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS
                && s.fatal() == 1
                && s.terminationReason().contains("0x88890018"),
                "AUDCLNT_E_BUFFER_ERROR single recovery + consecutive fatal cap: " + s);
        check(diag.snapshot().writes() == 2 + WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS
                && diag.snapshot().underflow() == WindowsWasapiEngine.MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS
                && diag.snapshot().returnedFrames() == 144
                && diag.snapshot().fatal() == 1,
                "AudioDiagnostics counts transient underflows, recovered frames, and terminal fatal: " + diag.snapshot());
        b.assertZeroLeaks("AUDCLNT_E_BUFFER_ERROR recovery and cap");
        diag.close();
    }

    private static void assertJoinTimeoutWorkerOwnsCleanup() throws Exception {
        FakeWasapiBackend backend = new FakeWasapiBackend();
        backend.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        CountDownLatch inWait = new CountDownLatch(1);
        CountDownLatch releaseWait = new CountDownLatch(1);
        backend.blockingWaitHook = () -> {
            inWait.countDown();
            try {
                releaseWait.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return WasapiBackend.WaitOutcome.STOP_REQUESTED;
        };

        WindowsWasapiEngine engine = WindowsWasapiEngine.open(
                backend, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                (o, f, p, r) -> { }, () -> 1.0, () -> 1.0, System::nanoTime, 3000L, 50L, null);
        check(engine != null && engine.start(), "engine starts");
        check(inWait.await(5, TimeUnit.SECONDS), "worker blocked inside waitNext");

        // dispose() must time out joining after 50ms WITHOUT freeing worker-owned handles!
        engine.dispose();
        check(engine.isWorkerAlive(), "worker still alive after short join timeout");
        check(backend.openSessions.get() == 1 && backend.openClients.get() == 1
                && backend.openRenderClients.get() == 1,
                "caller MUST NOT close worker-owned native handles on join timeout");

        // Now release waitNext; worker's finally block must clean up everything exactly once.
        releaseWait.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (engine.isWorkerAlive() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        check(!engine.isWorkerAlive(), "worker exits once unblocked");
        check(backend.sessionCloseCalls.get() == 1, "session closed exactly once by worker");
        backend.assertZeroLeaks("join-timeout deferred worker cleanup");
    }

    private static void assertStartTimeoutOwnershipAndRefusedFallback() throws Exception {
        // 1. Engine-level reproduction: start() times out while client.start() is blocked ->
        // abortAndConfirmExited() returns false; releasing client.start() later MUST NOT invoke onWorkerExit or mixCallback!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            CountDownLatch inStart = new CountDownLatch(1);
            CountDownLatch releaseStart = new CountDownLatch(1);
            b.blockingStartHook = () -> {
                inStart.countDown();
                try { releaseStart.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return WasapiBackend.S_OK;
            };
            AtomicInteger exitHookCalls = new AtomicInteger();
            AtomicInteger mixCalls = new AtomicInteger();
            WindowsWasapiEngine e = WindowsWasapiEngine.open(
                    b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), "", 48000,
                    (o, f, p, r) -> mixCalls.incrementAndGet(), () -> 1.0, () -> 1.0,
                    System::nanoTime, 1000L, 40L, exitHookCalls::incrementAndGet);
            check(e != null, "engine ready");
            check(!e.start(), "start() must return false on timeout");
            check(inStart.await(5, TimeUnit.SECONDS), "worker entered client.start()");
            check(!e.abortAndConfirmExited(), "abortAndConfirmExited must report false while worker is stuck in Start()");

            // Release delayed Start() returning S_OK; worker must stop cleanly without firing onWorkerExit or mixing.
            releaseStart.countDown();
            waitUntilWorkerExits(e);
            check(exitHookCalls.get() == 0, "stale worker MUST NOT invoke onWorkerExit after start timeout");
            check(mixCalls.get() == 0, "stale worker MUST NOT render frames after start timeout");
            check("cancelled-during-start".equals(e.getSummary().terminationReason()),
                    "unexpected terminationReason: " + e.getSummary());
            check(b.stopCalls.get() == 1, "delayed Start() returning S_OK must still call client.stop() on teardown");
            b.assertZeroLeaks("engine start timeout stale completion");
        }

        // 2. Cross-backend PortAudioDriver test: start() timeout with unconfirmed worker exit MUST refuse fallback!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            CountDownLatch releaseStart = new CountDownLatch(1);
            b.blockingStartHook = () -> {
                try { releaseStart.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return WasapiBackend.S_OK;
            };
            AtomicInteger fallbackCalls = new AtomicInteger();
            Config cfg = configFor("");
            try {
                expectIllegalState(() -> new PortAudioDriver(
                        cfg, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                        (ac, frames, flags) -> {
                            fallbackCalls.incrementAndGet();
                            return fakePortAudioResult();
                        }, 1000L, 40L));
                check(fallbackCalls.get() == 0,
                        "PortAudioDriver MUST refuse unsafe PortAudio fallback when old WASAPI worker is still alive");
            } finally {
                releaseStart.countDown();
            }
            waitUntilZeroLeaks(b, "PortAudioDriver start-timeout worker teardown");
        }

        // 3. Cross-backend PortAudioDriver test: clean start failure (worker confirmed exited) safely falls back to PortAudio!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
            b.startHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
            AtomicInteger fallbackCalls = new AtomicInteger();
            FakePortAudioStream paStream = new FakePortAudioStream();
            PortAudioDriver driver = new PortAudioDriver(
                    configFor(""), new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return new PortAudioDriver.StreamOpenResult(paStream, 0, null, 48000, 128);
                    }, 1000L, 500L);
            try {
                check(fallbackCalls.get() == 1, "clean start failure with confirmed exit safely falls back to PortAudio");
                check(driver.getWasapiOpenInfo() == null, "driver is now backed by PortAudio");
                b.assertZeroLeaks("clean start failure before PortAudio fallback");
            } finally {
                driver.dispose();
            }
            check(paStream.closed.get() == 1, "fallback PortAudio stream closed cleanly");
        }
    }

    private static void assertInitTimeoutOwnershipAndRefusedFallback() throws Exception {
        FakeWasapiBackend b = new FakeWasapiBackend();
        b.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        CountDownLatch releaseEnum = new CountDownLatch(1);
        b.blockingEnumerateHook = () -> {
            try { releaseEnum.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };

        AtomicInteger fallbackCalls = new AtomicInteger();
        try {
            expectIllegalState(() -> new PortAudioDriver(
                    configFor(""), new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 40L, 40L));
            check(fallbackCalls.get() == 0,
                    "PortAudioDriver MUST refuse PortAudio fallback when WASAPI init worker did not exit");
        } finally {
            releaseEnum.countDown();
        }
        waitUntilZeroLeaks(b, "init-timeout worker teardown");
    }

    private static void assertExplicitDeviceIdentityEnforcedAcrossBackends() throws Exception {
        List<WasapiConfig.EndpointInfo> endpoints = List.of(
                new WasapiConfig.EndpointInfo("{ep-default}", "Default Speaker", true),
                new WasapiConfig.EndpointInfo("{ep-dup-1}", "Duplicate USB DAC", false),
                new WasapiConfig.EndpointInfo("{ep-dup-2}", "Duplicate USB DAC", false)
        );

        // Case 1: opt-in EXCLUSIVE + missing explicit device -> DEVICE_IDENTITY_UNRESOLVED, NO PortAudio fallback!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            var attempt = WindowsWasapiEngine.openAttempt(b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                    "Windows WASAPI : Missing DAC", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0,
                    System::nanoTime, 1000L, 500L, null);
            check(attempt.outcome() == WindowsWasapiEngine.OpenOutcome.DEVICE_IDENTITY_UNRESOLVED,
                    "missing explicit device must return DEVICE_IDENTITY_UNRESOLVED: " + attempt);
            AtomicInteger fallbackCalls = new AtomicInteger();
            expectIllegalState(() -> new PortAudioDriver(
                    configFor("Windows WASAPI : Missing DAC"),
                    new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 1000L, 500L));
            check(fallbackCalls.get() == 0, "missing explicit WASAPI device MUST NOT fall back to PortAudio default speaker");
            b.assertZeroLeaks("missing explicit device");
        }

        // Case 2: opt-in SHARED_LOWLATENCY + duplicate friendlyName -> DEVICE_IDENTITY_UNRESOLVED, NO PortAudio fallback!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            var attempt = WindowsWasapiEngine.openAttempt(b, new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336),
                    "Windows WASAPI : Duplicate USB DAC", 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0,
                    System::nanoTime, 1000L, 500L, null);
            check(attempt.outcome() == WindowsWasapiEngine.OpenOutcome.DEVICE_IDENTITY_UNRESOLVED,
                    "duplicate friendlyName must return DEVICE_IDENTITY_UNRESOLVED: " + attempt);
            AtomicInteger fallbackCalls = new AtomicInteger();
            expectIllegalState(() -> new PortAudioDriver(
                    configFor("Windows WASAPI : Duplicate USB DAC"),
                    new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 1000L, 500L));
            check(fallbackCalls.get() == 0, "ambiguous WASAPI device MUST NOT fall back to PortAudio first match");
            b.assertZeroLeaks("ambiguous explicit device");
        }

        // Case 3: default wasapiMode=OFF -> existing PortAudio behavior is completely untouched!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            AtomicInteger fallbackCalls = new AtomicInteger();
            PortAudioDriver driver = new PortAudioDriver(
                    configFor("Windows WASAPI : Missing DAC"),
                    new WasapiConfig(WasapiConfig.Mode.OFF, 0), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 1000L, 500L);
            try {
                check(fallbackCalls.get() == 1 && b.sessionOpenCalls.get() == 0,
                        "wasapiMode=OFF must leave PortAudio behavior completely untouched");
            } finally {
                driver.dispose();
            }
        }

        // Case 4: opt-in EXCLUSIVE + explicit ASIO device -> WASAPI skipped, PortAudio ASIO path untouched!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            AtomicInteger fallbackCalls = new AtomicInteger();
            PortAudioDriver driver = new PortAudioDriver(
                    configFor("ASIO : Focusrite USB ASIO"),
                    new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 1000L, 500L);
            try {
                check(fallbackCalls.get() == 1 && b.sessionOpenCalls.get() == 0,
                        "ASIO device must bypass WASAPI and use PortAudio untouched");
            } finally {
                driver.dispose();
            }
        }

        // Case 5: opt-in EXCLUSIVE + valid matched device where Exclusive+Shared both fail init -> safe fallback!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            b.exclusiveInitHrOverride = WasapiBackend.AUDCLNT_E_UNSUPPORTED_FORMAT;
            b.sharedInitHrOverride = WasapiBackend.AUDCLNT_E_UNSUPPORTED_FORMAT;
            AtomicInteger fallbackCalls = new AtomicInteger();
            PortAudioDriver driver = new PortAudioDriver(
                    configFor("Windows WASAPI : Default Speaker"),
                    new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 1000L, 500L);
            try {
                check(fallbackCalls.get() == 1, "matched device with unsupported format safely falls back to PortAudio");
                b.assertZeroLeaks("matched device safe PortAudio fallback");
            } finally {
                driver.dispose();
            }
        }

        // Case 6: init timeout during enum -> signalStop unblocks enum within join window -> NOT_FOUND (empty)
        // MUST return DEVICE_IDENTITY_UNRESOLVED and refuse PortAudio fallback (fallbackCalls == 0)!
        {
            for (boolean ambiguous : new boolean[] {false, true}) {
                FakeWasapiBackend b = new FakeWasapiBackend();
                b.endpoints = ambiguous ? endpoints : List.of();
                CountDownLatch stopSignaled = new CountDownLatch(1);
                b.onSignalStop = stopSignaled::countDown;
                b.blockingEnumerateHook = () -> {
                    try { stopSignaled.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                };
                String target = ambiguous ? "Windows WASAPI : Duplicate USB DAC" : "Windows WASAPI : Missing DAC";

                var attempt = WindowsWasapiEngine.openAttempt(b, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
                        target, 48000, (o, f, p, r) -> { }, () -> 1.0, () -> 1.0,
                        System::nanoTime, 40L, 1000L, null);
                check(attempt.outcome() == WindowsWasapiEngine.OpenOutcome.DEVICE_IDENTITY_UNRESOLVED,
                        "init timeout then resolved " + (ambiguous ? "ambiguous" : "missing")
                                + " must be DEVICE_IDENTITY_UNRESOLVED, got " + attempt);
                b.assertZeroLeaks("init timeout then unresolved attempt (ambiguous=" + ambiguous + ")");

                // Cross-backend PortAudioDriver check: fallbackCalls MUST be 0
                CountDownLatch stopSignaled2 = new CountDownLatch(1);
                b.onSignalStop = stopSignaled2::countDown;
                b.blockingEnumerateHook = () -> {
                    try { stopSignaled2.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                };
                AtomicInteger fallbackCalls = new AtomicInteger();
                expectIllegalState(() -> new PortAudioDriver(
                        configFor(target), new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                        (ac, frames, flags) -> {
                            fallbackCalls.incrementAndGet();
                            return fakePortAudioResult();
                        }, 40L, 1000L));
                check(fallbackCalls.get() == 0,
                        "init timeout then " + (ambiguous ? "ambiguous" : "missing")
                                + " MUST NOT fall back to PortAudio");
                b.assertZeroLeaks("init timeout then unresolved cross-backend (ambiguous=" + ambiguous + ")");
            }
        }

        // Case 7: init timeout BEFORE explicit device identity is ever checked (cancelled right after beginSession)
        // Even though worker exits cleanly within join window, unconfirmed explicit identity MUST NOT fall back!
        {
            FakeWasapiBackend b = new FakeWasapiBackend();
            b.endpoints = endpoints;
            b.beginSessionDelayMs = 80L;
            AtomicInteger fallbackCalls = new AtomicInteger();
            expectIllegalState(() -> new PortAudioDriver(
                    configFor("Windows WASAPI : Missing DAC"),
                    new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), b,
                    (ac, frames, flags) -> {
                        fallbackCalls.incrementAndGet();
                        return fakePortAudioResult();
                    }, 30L, 1000L));
            check(fallbackCalls.get() == 0,
                    "unconfirmed explicit device identity after init timeout MUST NOT fall back to PortAudio");
            b.assertZeroLeaks("init timeout before enum unconfirmed explicit identity");
        }
    }

    private static Config configFor(String driverName) {
        Config config = new Config();
        AudioConfig audioConfig = new AudioConfig();
        audioConfig.setDriverName(driverName);
        audioConfig.setSampleRate(48000);
        audioConfig.setDeviceBufferSize(128);
        audioConfig.setDeviceSimultaneousSources(16);
        config.setAudioConfig(audioConfig);
        return config;
    }

    private static PortAudioDriver.StreamOpenResult fakePortAudioResult() {
        return new PortAudioDriver.StreamOpenResult(new FakePortAudioStream(), 0, null, 48000, 128);
    }

    private static void waitUntilWorkerExits(WindowsWasapiEngine engine) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (engine.isWorkerAlive() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        check(!engine.isWorkerAlive(), "WASAPI worker failed to exit after unblock");
    }

    private static void waitUntilZeroLeaks(FakeWasapiBackend backend, String context) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((backend.openSessions.get() > 0 || backend.openClients.get() > 0 || backend.openRenderClients.get() > 0)
                && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        backend.assertZeroLeaks(context);
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
        }
    }

    private static final class FakePortAudioStream extends BlockingStream {
        final AtomicInteger closed = new AtomicInteger();
        private volatile boolean aborted;

        @Override public boolean isStopped() { return aborted; }
        @Override public int getWriteAvailable() { return 512; }
        @Override public void start() { }
        @Override public boolean write(float[] buffer, int frames) {
            if (aborted) throw new RuntimeException("Aborted");
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return false;
        }
        @Override public void abort() { aborted = true; }
        @Override public void close() { closed.incrementAndGet(); }
    }

    private static void assertPortAudioDriverIntegrationHeadless() throws Exception {
        FakeWasapiBackend backend = new FakeWasapiBackend();
        backend.endpoints = List.of(new WasapiConfig.EndpointInfo("{ep-1}", "DAC", true));
        backend.supportedExclusiveFormats = EnumSet.of(WasapiSampleFormat.FLOAT32);
        backend.exclusiveBufferFrames = 144;

        Config config = new Config();
        AudioConfig audioConfig = new AudioConfig();
        audioConfig.setDriverName("");
        audioConfig.setSampleRate(48000);
        audioConfig.setDeviceSimultaneousSources(16);
        config.setAudioConfig(audioConfig);

        CountDownLatch rendered = new CountDownLatch(1);
        backend.onReleaseBuffer = () -> rendered.countDown();

        String prevDiag = System.getProperty("beatoraja.audioDiagnostics");
        System.setProperty("beatoraja.audioDiagnostics", "true");
        PortAudioDriver driver = new PortAudioDriver(
                config, new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144), backend);
        try {
            check(driver.getSampleRate() == 48000, "PortAudioDriver adopts negotiated WASAPI sampleRate");
            var openInfo = driver.getWasapiOpenInfo();
            check(openInfo != null && openInfo.activeMode() == WasapiConfig.Mode.EXCLUSIVE,
                    "PortAudioDriver activated WASAPI backend without loading JPortAudio");

            float[] tone = new float[144 * 2];
            tone[0] = 0.25f;
            tone[1] = -0.5f;
            FloatPCM pcm = new FloatPCM(2, 48000, 0, tone.length, tone);
            driver.play(pcm, 0, 1.0f, 1.0f, AudioBus.KEY);

            backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
            check(rendered.await(5, TimeUnit.SECONDS), "PortAudioDriver rendered played PCM through WASAPI");

            ByteBuffer out = ByteBuffer.wrap(backend.lastReleasedBytes).order(ByteOrder.LITTLE_ENDIAN);
            check(Math.abs(out.getFloat(0) - 0.25f) < 1e-6f && Math.abs(out.getFloat(4) - (-0.5f)) < 1e-6f,
                    "WASAPI output contains exact AudioMixer PCM samples");
        } finally {
            driver.dispose();
            driver.dispose(); // idempotent
            if (prevDiag == null) System.clearProperty("beatoraja.audioDiagnostics");
            else System.setProperty("beatoraja.audioDiagnostics", prevDiag);
        }
        check(driver.getWasapiSummary() != null && driver.getWasapiSummary().completed() >= 1,
                "PortAudioDriver dispose records WASAPI summary");
        backend.assertZeroLeaks("PortAudioDriver headless integration");
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    /** 100% pure-Java injectable WasapiBackend double with strict handle leak & thread-ownership tracking. */
    private static final class FakeWasapiBackend implements WasapiBackend {
        List<WasapiConfig.EndpointInfo> endpoints = List.of();
        Set<WasapiSampleFormat> supportedExclusiveFormats = EnumSet.allOf(WasapiSampleFormat.class);
        SharedPeriodInfo sharedPeriodInfo = new SharedPeriodInfo(
                48000, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK, WasapiSampleFormat.FLOAT32,
                480, 48, 336, 480);

        boolean throwOnBeginSession;
        long beginSessionDelayMs;
        boolean activateReturnsNull;
        boolean periodsReturnsNull;
        boolean renderClientReturnsNull;
        boolean failPrimeAcquireOnExclusive;
        int exclusiveInitHrOverride = S_OK;
        int sharedInitHrOverride = S_OK;
        int firstExclusiveAlignFailureFrames = 0;
        int exclusiveBufferFrames = 144;
        int sharedBufferFrames = 738;
        long streamLatencyHns = 30_000L;
        int setEventHr = S_OK;
        int primeAcquireHr = S_OK;
        int primeReleaseHr = S_OK;
        int startHr = S_OK;
        int runtimeAcquireHr = S_OK;
        int runtimeReleaseHr = S_OK;

        final Deque<Integer> paddingQueue = new ArrayDeque<>();
        final Deque<Integer> runtimeAcquireHrQueue = new ArrayDeque<>();
        final Deque<WaitOutcome> waitQueue = new ArrayDeque<>();
        final Object waitLock = new Object();
        volatile Runnable onWaitStop;
        volatile Runnable onSignalStop;
        volatile Runnable onReleaseBuffer;
        volatile Runnable blockingEnumerateHook;
        volatile java.util.function.IntSupplier blockingStartHook;
        volatile java.util.function.Supplier<WaitOutcome> blockingWaitHook;

        final AtomicInteger sessionOpenCalls = new AtomicInteger();
        final AtomicInteger sessionCloseCalls = new AtomicInteger();
        final AtomicInteger openSessions = new AtomicInteger();
        final AtomicInteger openClients = new AtomicInteger();
        final AtomicInteger openRenderClients = new AtomicInteger();
        final AtomicInteger startCalls = new AtomicInteger();
        final AtomicInteger stopCalls = new AtomicInteger();
        final AtomicInteger primeSilentReleases = new AtomicInteger();
        final List<String> activatedEndpointIds = java.util.Collections.synchronizedList(new ArrayList<>());

        volatile long lastExclusiveBufferHns;
        volatile long lastExclusivePeriodHns;
        volatile int lastSharedPeriodFrames;
        volatile byte[] lastReleasedBytes;
        private boolean alignFailureTriggered;

        void enqueueWait(WaitOutcome outcome) {
            synchronized (waitLock) {
                waitQueue.add(outcome);
                waitLock.notifyAll();
            }
        }

        void assertZeroLeaks(String context) {
            check(openSessions.get() == 0, context + ": leaked sessions=" + openSessions.get());
            check(openClients.get() == 0, context + ": leaked clients=" + openClients.get());
            check(openRenderClients.get() == 0, context + ": leaked renderClients=" + openRenderClients.get());
        }

        @Override
        public SessionContext beginThreadSession() {
            sessionOpenCalls.incrementAndGet();
            if (beginSessionDelayMs > 0L) {
                try { Thread.sleep(beginSessionDelayMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (throwOnBeginSession) {
                throw new IllegalStateException("injected beginThreadSession failure");
            }
            openSessions.incrementAndGet();
            Thread owner = Thread.currentThread();
            return new FakeSession(owner);
        }

        @Override
        public List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext session) {
            ((FakeSession) session).assertOwnerThread();
            if (blockingEnumerateHook != null) {
                blockingEnumerateHook.run();
            }
            return endpoints;
        }

        @Override
        public ClientHandle activateAudioClient(SessionContext session, String endpointId) {
            FakeSession fs = (FakeSession) session;
            fs.assertOwnerThread();
            activatedEndpointIds.add(endpointId);
            if (activateReturnsNull) return null;
            openClients.incrementAndGet();
            return new FakeClient(fs);
        }

        private final class FakeSession implements SessionContext {
            final Thread ownerThread;
            volatile boolean stopped;
            boolean closed;

            FakeSession(Thread ownerThread) {
                this.ownerThread = ownerThread;
            }

            void assertOwnerThread() {
                check(Thread.currentThread() == ownerThread,
                        "COM call off owning worker thread! expected=" + ownerThread + " actual=" + Thread.currentThread());
            }

            @Override
            public boolean isMmcssProAudioActive() {
                return true;
            }

            @Override
            public void signalStop() {
                if (onSignalStop != null) onSignalStop.run();
                synchronized (waitLock) {
                    stopped = true;
                    waitLock.notifyAll();
                }
            }

            @Override
            public WaitOutcome waitNext(long timeoutMs) {
                assertOwnerThread();
                if (blockingWaitHook != null) {
                    return blockingWaitHook.get();
                }
                synchronized (waitLock) {
                    while (waitQueue.isEmpty() && !stopped) {
                        try {
                            waitLock.wait(50L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return WaitOutcome.STOP_REQUESTED;
                        }
                    }
                    if (!waitQueue.isEmpty()) {
                        return waitQueue.removeFirst();
                    }
                    if (onWaitStop != null) onWaitStop.run();
                    return WaitOutcome.STOP_REQUESTED;
                }
            }

            @Override
            public void close() {
                assertOwnerThread();
                if (!closed) {
                    closed = true;
                    sessionCloseCalls.incrementAndGet();
                    openSessions.decrementAndGet();
                }
            }
        }

        private final class FakeClient implements ClientHandle {
            final FakeSession session;
            boolean closed;
            boolean exclusiveMode;
            boolean alignedFailurePending;
            int bufferFrames;
            WasapiSampleFormat format;

            FakeClient(FakeSession session) {
                this.session = session;
            }

            @Override
            public DevicePeriods getDevicePeriods() {
                session.assertOwnerThread();
                if (periodsReturnsNull) return null;
                return new DevicePeriods(100_000L, 30_000L);
            }

            @Override
            public SharedPeriodInfo querySharedEnginePeriod() {
                session.assertOwnerThread();
                if (sharedPeriodInfo != null) {
                    format = sharedPeriodInfo.format();
                }
                return sharedPeriodInfo;
            }

            @Override
            public boolean isExclusiveFormatSupported(int sampleRate, int channels, WasapiSampleFormat fmt) {
                session.assertOwnerThread();
                return channels == 2 && supportedExclusiveFormats.contains(fmt);
            }

            @Override
            public int initializeExclusive(int sampleRate, int channels, WasapiSampleFormat fmt,
                    long bufferHns, long periodHns) {
                session.assertOwnerThread();
                exclusiveMode = true;
                format = fmt;
                lastExclusiveBufferHns = bufferHns;
                lastExclusivePeriodHns = periodHns;
                if (exclusiveInitHrOverride < 0) return exclusiveInitHrOverride;
                if (firstExclusiveAlignFailureFrames > 0 && !alignFailureTriggered) {
                    alignFailureTriggered = true;
                    alignedFailurePending = true;
                    bufferFrames = firstExclusiveAlignFailureFrames;
                    return AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED;
                }
                bufferFrames = exclusiveBufferFrames;
                return S_OK;
            }

            @Override
            public int initializeSharedLowLatency(int periodFrames) {
                session.assertOwnerThread();
                exclusiveMode = false;
                lastSharedPeriodFrames = periodFrames;
                if (sharedInitHrOverride < 0) return sharedInitHrOverride;
                bufferFrames = sharedBufferFrames;
                return S_OK;
            }

            @Override
            public int getBufferSize() {
                session.assertOwnerThread();
                return bufferFrames;
            }

            @Override
            public long getStreamLatencyHns() {
                session.assertOwnerThread();
                return streamLatencyHns;
            }

            @Override
            public int setEventHandle(SessionContext s) {
                session.assertOwnerThread();
                return setEventHr;
            }

            @Override
            public int getCurrentPadding() {
                session.assertOwnerThread();
                if (!paddingQueue.isEmpty()) {
                    return paddingQueue.removeFirst();
                }
                return 0;
            }

            @Override
            public RenderClientHandle getRenderClient() {
                session.assertOwnerThread();
                if (renderClientReturnsNull) return null;
                openRenderClients.incrementAndGet();
                return new FakeRenderClient(session, exclusiveMode, format);
            }

            @Override
            public int start() {
                session.assertOwnerThread();
                startCalls.incrementAndGet();
                if (blockingStartHook != null) {
                    return blockingStartHook.getAsInt();
                }
                return startHr;
            }

            @Override
            public int stop() {
                session.assertOwnerThread();
                stopCalls.incrementAndGet();
                return S_OK;
            }

            @Override
            public int reset() {
                session.assertOwnerThread();
                return S_OK;
            }

            @Override
            public void close() {
                session.assertOwnerThread();
                if (!closed) {
                    closed = true;
                    openClients.decrementAndGet();
                }
            }
        }

        private final class FakeRenderClient implements RenderClientHandle {
            final FakeSession session;
            final boolean exclusive;
            final WasapiSampleFormat format;
            boolean closed;
            boolean primed;
            ByteBuffer acquiredBuf;

            FakeRenderClient(FakeSession session, boolean exclusive, WasapiSampleFormat format) {
                this.session = session;
                this.exclusive = exclusive;
                this.format = format;
            }

            @Override
            public int acquireBuffer(int frames) {
                session.assertOwnerThread();
                if (!primed) {
                    if (exclusive && failPrimeAcquireOnExclusive) {
                        return AUDCLNT_E_DEVICE_INVALIDATED;
                    }
                    if (primeAcquireHr < 0) return primeAcquireHr;
                    acquiredBuf = ByteBuffer.allocate(frames * format.bytesPerFrame(2)).order(ByteOrder.LITTLE_ENDIAN);
                    return S_OK;
                }
                int hr = !runtimeAcquireHrQueue.isEmpty() ? runtimeAcquireHrQueue.removeFirst() : runtimeAcquireHr;
                if (hr < 0) return hr;
                acquiredBuf = ByteBuffer.allocate(frames * format.bytesPerFrame(2)).order(ByteOrder.LITTLE_ENDIAN);
                return S_OK;
            }

            @Override
            public void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat fmt) {
                session.assertOwnerThread();
                check(acquiredBuf != null, "writeAcquiredStereo called without acquired buffer");
                WasapiSampleConverter.convertStereo(interleavedStereo, frames, fmt, acquiredBuf);
            }

            @Override
            public int releaseBuffer(int frames, int flags) {
                session.assertOwnerThread();
                if (!primed) {
                    primed = true;
                    acquiredBuf = null;
                    if (primeReleaseHr < 0) return primeReleaseHr;
                    if ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0) {
                        primeSilentReleases.incrementAndGet();
                    }
                    return S_OK;
                }
                if (acquiredBuf != null) {
                    lastReleasedBytes = acquiredBuf.array().clone();
                    acquiredBuf = null;
                }
                if (runtimeReleaseHr < 0) return runtimeReleaseHr;
                if (onReleaseBuffer != null) onReleaseBuffer.run();
                return S_OK;
            }

            @Override
            public void close() {
                session.assertOwnerThread();
                if (!closed) {
                    closed = true;
                    openRenderClients.decrementAndGet();
                }
            }
        }
    }
}
