package bms.player.beatoraja.audio;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.audio.WasapiConfig.EndpointInfo;
import bms.player.beatoraja.audio.WasapiConfig.EndpointMatch;
import bms.player.beatoraja.audio.WasapiConfig.MatchStatus;
import bms.player.beatoraja.audio.WasapiConfig.Mode;

/**
 * Native-free headless regression tests for T688 Track A (WASAPI {@code 0x88890004} strict-endpoint
 * auto-reconnect, outage discard, sample-rate refresh, {@code CLEANUP_UNCONFIRMED} abort, and
 * deferred {@code dispose()} cleanup):
 * <ol>
 *   <li>{@link WasapiConfig} defaults, opt-out properties, &amp; {@code matchPinnedEndpoint}</li>
 *   <li>3-site {@code AUDCLNT_E_DEVICE_INVALIDATED} ({@code 0x88890004}) runtime reconnect</li>
 *   <li>Strict explicit-device identity pinning (same-name different-ID rejected, zero PortAudio fallback)</li>
 *   <li>Implicit default-endpoint follow on blank {@code driverName}</li>
 *   <li>Non-{@code 0x88890004} fatal HR &amp; {@code autoReconnect=false} terminal stop</li>
 *   <li>Outage audio discard &amp; zero delayed burst on reconnect</li>
 *   <li>Sample-rate change ({@code 48000 -> 44100}) &amp; fresh {@link AudioDiagnostics}</li>
 *   <li>{@code CLEANUP_UNCONFIRMED} permanent abort &amp; stale exit safety</li>
 *   <li>{@code dispose()} races &amp; deferred cleanup (backoff, {@code late-1} {@code releaseBuffer},
 *       {@code candidate-delay2} {@code activateAudioClient} &amp; {@code start()})</li>
 * </ol>
 */
public final class WasapiAutoReconnectTest {

	private static final int E_FAIL = 0x80004005;
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1ConfigDefaultsOptOutAndMatchPinnedEndpoint();
		testSection2ThreeSiteDeviceInvalidatedReconnect();
		testSection3StrictExplicitEndpointPinningAndNoPortAudioFallback();
		testSection4ImplicitDefaultEndpointFollow();
		testSection5NonInvalidatedFatalHrAndAutoReconnectDisabled();
		testSection6OutageDiscardAndZeroDelayedBurst();
		testSection7SampleRateChangeAndFreshDiagnostics();
		testSection8CleanupUnconfirmedPermanentAbort();
		testSection9DisposeRacesAndDeferredCleanup();
		System.out.println("WasapiAutoReconnectTest PASSED (" + passedSections
				+ "/9 sections: config/matchPinnedEndpoint, 3-site 0x88890004 reconnect, "
				+ "strict explicit pinning + zero PortAudio fallback, implicit default follow, "
				+ "non-0x88890004 & opt-out terminal stop, outage discard + zero burst, "
				+ "48000->44100 sample-rate & diagnostics refresh, CLEANUP_UNCONFIRMED abort, "
				+ "dispose races & deferred cleanup)");
	}

	// ============================================================================================
	// 1. Config defaults, opt-out & matchPinnedEndpoint
	// ============================================================================================

	private static void testSection1ConfigDefaultsOptOutAndMatchPinnedEndpoint() {
		String prevAuto = System.getProperty(WasapiConfig.AUTO_RECONNECT_PROPERTY);
		String prevMode = System.getProperty(WasapiConfig.MODE_PROPERTY);
		try {
			System.clearProperty(WasapiConfig.AUTO_RECONNECT_PROPERTY);
			System.setProperty(WasapiConfig.MODE_PROPERTY, "shared-lowlatency");
			WasapiConfig def = WasapiConfig.fromSystemProperties();
			check(def.isAutoReconnect(), "default autoReconnect is true");
			check(new WasapiConfig(Mode.SHARED_LOWLATENCY, 336).isAutoReconnect(), "2-arg ctor defaults autoReconnect=true");
			check(!new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, false).isAutoReconnect(), "3-arg ctor honors false");

			for (String off : new String[] { "false", "FALSE", " 0 ", "off", "Off" }) {
				System.setProperty(WasapiConfig.AUTO_RECONNECT_PROPERTY, off);
				check(!WasapiConfig.fromSystemProperties().isAutoReconnect(),
						"autoReconnect disabled for '" + off + "'");
			}
			for (String on : new String[] { "", "  ", "true", "1", "on" }) {
				System.setProperty(WasapiConfig.AUTO_RECONNECT_PROPERTY, on);
				check(WasapiConfig.fromSystemProperties().isAutoReconnect(),
						"autoReconnect enabled for '" + on + "'");
			}

			EndpointInfo ep1 = new EndpointInfo("{id-1}", "Studio DAC", false);
			EndpointInfo ep1Renamed = new EndpointInfo("{id-1}", "Studio DAC (USB-C)", false);
			EndpointInfo ep2SameName = new EndpointInfo("{id-2}", "Studio DAC", true);
			List<EndpointInfo> onlyEp2 = List.of(ep2SameName);

			EndpointMatch exact = WasapiConfig.matchPinnedEndpoint("{id-1}", List.of(ep2SameName, ep1));
			checkEq(MatchStatus.MATCHED, exact.status(), "matchPinnedEndpoint exact ID matches");
			checkEq("{id-1}", exact.endpoint().id(), "matched exact ID");

			EndpointMatch renamed = WasapiConfig.matchPinnedEndpoint("{id-1}", List.of(ep2SameName, ep1Renamed));
			checkEq(MatchStatus.MATCHED, renamed.status(), "matchPinnedEndpoint matches renamed endpoint with same ID");
			checkEq("{id-1}", renamed.endpoint().id(), "matched renamed ID");

			EndpointMatch diffId = WasapiConfig.matchPinnedEndpoint("{id-1}", onlyEp2);
			checkEq(MatchStatus.NOT_FOUND, diffId.status(),
					"matchPinnedEndpoint rejects same-name different-ID even when default");
			checkEq(MatchStatus.NOT_FOUND, WasapiConfig.matchPinnedEndpoint("", List.of(ep1)).status(),
					"matchPinnedEndpoint rejects blank ID");
			checkEq(MatchStatus.NOT_FOUND, WasapiConfig.matchPinnedEndpoint(null, List.of(ep1)).status(),
					"matchPinnedEndpoint rejects null ID");
			checkEq(MatchStatus.NOT_FOUND, WasapiConfig.matchPinnedEndpoint("{id-1}", List.of()).status(),
					"matchPinnedEndpoint rejects empty endpoint list");
		} finally {
			restoreProp(WasapiConfig.AUTO_RECONNECT_PROPERTY, prevAuto);
			restoreProp(WasapiConfig.MODE_PROPERTY, prevMode);
		}
		passedSections++;
	}

	// ============================================================================================
	// 2. 3-site AUDCLNT_E_DEVICE_INVALIDATED (0x88890004) runtime reconnect
	// ============================================================================================

	private static void testSection2ThreeSiteDeviceInvalidatedReconnect() throws Exception {
		for (FailureSite site : FailureSite.values()) {
			ReconnectMockBackend backend = new ReconnectMockBackend();
			backend.setEndpoints(List.of(new EndpointInfo("{ep-3site}", "Test DAC", true)));
			backend.onActivate(1, s -> s.injectFailureAt(site, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

			AtomicInteger fallbackCalls = new AtomicInteger();
			PortAudioDriver driver = new PortAudioDriver(
					makeConfig("Windows WASAPI : Test DAC"),
					new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
					backend,
					(cfg, fpb, flags) -> {
						fallbackCalls.incrementAndGet();
						throw new AssertionError("PortAudio fallback must NEVER run on WASAPI reconnect");
					},
					2000L, 1000L, 20L, 80L);
			try {
				check(driver.isAudioOutputReady(), site + ": initial stream ready");
				checkEq(0, driver.getWasapiReconnectCount(), site + ": initial reconnect count == 0");

				// Trigger failure on stream #1
				MockStream stream1 = backend.stream(1);
				stream1.enqueueAudioReady();

				// Wait for reconnect to stream #2
				awaitCondition(() -> driver.getWasapiReconnectCount() == 1 && driver.isAudioOutputReady(),
						4000L, site + ": reconnected cleanly");
				check(!driver.isWasapiReconnecting(), site + ": no longer reconnecting");
				checkEq(0, fallbackCalls.get(), site + ": zero PortAudio fallback calls");
				checkEq(2, backend.activationCount(), site + ": activated exactly 2 streams");

				// Confirm stream #2 actually renders audio cleanly
				MockStream stream2 = backend.stream(2);
				stream2.enqueueAudioReady();
				awaitCondition(() -> stream2.runtimeReleaseCount() >= 1, 3000L, site + ": stream #2 renders cleanly");
			} finally {
				driver.dispose();
			}
			backend.assertZeroLeaks("3-site " + site);
			check(isMixerClosed(driver), site + ": mixer closed after dispose");
		}
		passedSections++;
	}

	// ============================================================================================
	// 3. Strict explicit-device identity pinning & zero PortAudio fallback
	// ============================================================================================

	private static void testSection3StrictExplicitEndpointPinningAndNoPortAudioFallback() throws Exception {
		ReconnectMockBackend backend = new ReconnectMockBackend();
		EndpointInfo original = new EndpointInfo("{ep-dac-1}", "Studio DAC", false);
		EndpointInfo impostorSameName = new EndpointInfo("{ep-dac-2}", "Studio DAC", true);
		EndpointInfo returnedRenamed = new EndpointInfo("{ep-dac-1}", "Studio DAC (USB-C)", false);
		backend.setEndpoints(List.of(original));
		backend.onActivate(1, s -> s.injectFailureAt(FailureSite.RELEASE_BUFFER, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

		AtomicInteger fallbackCalls = new AtomicInteger();
		PortAudioDriver driver = new PortAudioDriver(
				makeConfig("Windows WASAPI : Studio DAC"),
				new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
				backend,
				(cfg, fpb, flags) -> {
					fallbackCalls.incrementAndGet();
					throw new AssertionError("PortAudio fallback must NEVER run");
				},
				2000L, 1000L, 20L, 60L);
		try {
			checkEq("{ep-dac-1}", driver.getWasapiPinnedEndpointId(), "pinned explicit endpoint ID locked");
			check(driver.isAudioOutputReady(), "initial explicit stream ready");

			// Remove {ep-dac-1} and present ONLY same-name different-ID default {ep-dac-2}
			backend.setEndpoints(List.of(impostorSameName));
			backend.stream(1).enqueueAudioReady();

			awaitCondition(() -> driver.isWasapiReconnecting() && !driver.isAudioOutputReady(),
					3000L, "entered reconnecting outage state");
			int enumsBefore = backend.enumerationCount();
			// Wait for multiple reconnect backoff cycles to verify impostor is NEVER opened
			awaitCondition(() -> backend.enumerationCount() >= enumsBefore + 3,
					3000L, "multiple reconnect polls occurred while pinned endpoint absent");
			check(driver.isWasapiReconnecting(), "still reconnecting while only impostor present");
			check(!driver.isAudioOutputReady(), "output remains not-ready while pinned endpoint absent");
			checkEq(0, driver.getWasapiReconnectCount(), "reconnectCount stays 0 while pinned ID absent");
			checkEq(1, backend.activationCount(), "impostor endpoint {ep-dac-2} was NEVER activated");
			checkEq(0, fallbackCalls.get(), "PortAudio fallback was NEVER called");

			// Return original {ep-dac-1} with changed friendlyName alongside impostor {ep-dac-2}
			backend.setEndpoints(List.of(impostorSameName, returnedRenamed));
			awaitCondition(() -> driver.getWasapiReconnectCount() == 1 && driver.isAudioOutputReady(),
					4000L, "reconnected when original pinned ID returned");
			checkEq("{ep-dac-1}", backend.activatedEndpointIds().get(1),
					"reconnected strictly to original endpoint ID {ep-dac-1}");
			checkEq(0, fallbackCalls.get(), "still zero PortAudio fallback calls");
		} finally {
			driver.dispose();
		}
		backend.assertZeroLeaks("strict explicit pinning");
		passedSections++;
	}

	// ============================================================================================
	// 4. Implicit default-endpoint follow (blank driverName)
	// ============================================================================================

	private static void testSection4ImplicitDefaultEndpointFollow() throws Exception {
		ReconnectMockBackend backend = new ReconnectMockBackend();
		backend.setEndpoints(List.of(new EndpointInfo("{ep-def-1}", "Primary Speakers", true)));
		backend.onActivate(1, s -> s.injectFailureAt(FailureSite.GET_CURRENT_PADDING, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

		PortAudioDriver driver = new PortAudioDriver(
				makeConfig(""),
				new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
				backend, null, 2000L, 1000L, 20L, 80L);
		try {
			check(driver.getWasapiPinnedEndpointId() == null, "blank driverName does not pin endpoint ID");
			checkEq("{ep-def-1}", backend.activatedEndpointIds().get(0), "initially opened default {ep-def-1}");

			// OS default switches to {ep-def-2}
			backend.setEndpoints(List.of(
					new EndpointInfo("{ep-def-1}", "Primary Speakers", false),
					new EndpointInfo("{ep-def-2}", "USB Headset", true)));
			backend.stream(1).enqueueAudioReady();

			awaitCondition(() -> driver.getWasapiReconnectCount() == 1 && driver.isAudioOutputReady(),
					4000L, "implicit default followed to {ep-def-2}");
			checkEq("{ep-def-2}", backend.activatedEndpointIds().get(1), "reconnected to new OS default {ep-def-2}");
		} finally {
			driver.dispose();
		}
		backend.assertZeroLeaks("implicit default follow");
		passedSections++;
	}

	// ============================================================================================
	// 5. Non-0x88890004 fatal HR & autoReconnect=false
	// ============================================================================================

	private static void testSection5NonInvalidatedFatalHrAndAutoReconnectDisabled() throws Exception {
		// 5A. Non-0x88890004 fatal runtime error (E_FAIL 0x80004005) -> terminal shutdown, no reconnect
		{
			ReconnectMockBackend backend = new ReconnectMockBackend();
			backend.setEndpoints(List.of(new EndpointInfo("{ep-fatal}", "Test DAC", true)));
			backend.onActivate(1, s -> s.injectFailureAt(FailureSite.ACQUIRE_BUFFER, E_FAIL));

			PortAudioDriver driver = new PortAudioDriver(
					makeConfig("Windows WASAPI : Test DAC"),
					new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
					backend, null, 2000L, 1000L, 20L, 80L);
			try {
				backend.stream(1).enqueueAudioReady();
				awaitCondition(() -> !driver.isAudioOutputReady() && isMixerClosed(driver),
						3000L, "non-0x88890004 fatal error closes mixer terminally");
				Thread.sleep(100L);
				checkEq(0, driver.getWasapiReconnectCount(), "E_FAIL does NOT reconnect");
				check(!driver.isWasapiReconnecting(), "E_FAIL does NOT start reconnect supervisor");
				checkEq(1, backend.activationCount(), "E_FAIL never spawns second activation");
			} finally {
				driver.dispose();
			}
			backend.assertZeroLeaks("non-0x88890004 fatal");
		}

		// 5B. 0x88890004 with autoReconnect=false -> terminal shutdown, no reconnect
		{
			ReconnectMockBackend backend = new ReconnectMockBackend();
			backend.setEndpoints(List.of(new EndpointInfo("{ep-optout}", "Test DAC", true)));
			backend.onActivate(1, s -> s.injectFailureAt(FailureSite.RELEASE_BUFFER, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

			PortAudioDriver driver = new PortAudioDriver(
					makeConfig("Windows WASAPI : Test DAC"),
					new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, false),
					backend, null, 2000L, 1000L, 20L, 80L);
			try {
				backend.stream(1).enqueueAudioReady();
				awaitCondition(() -> !driver.isAudioOutputReady() && isMixerClosed(driver),
						3000L, "autoReconnect=false closes mixer terminally on 0x88890004");
				Thread.sleep(100L);
				checkEq(0, driver.getWasapiReconnectCount(), "autoReconnect=false does NOT reconnect");
				check(!driver.isWasapiReconnecting(), "autoReconnect=false does NOT start supervisor");
				checkEq(1, backend.activationCount(), "autoReconnect=false never spawns second activation");
			} finally {
				driver.dispose();
			}
			backend.assertZeroLeaks("autoReconnect=false");
		}
		passedSections++;
	}

	// ============================================================================================
	// 6. Outage discard & zero delayed burst
	// ============================================================================================

	private static void testSection6OutageDiscardAndZeroDelayedBurst() throws Exception {
		ReconnectMockBackend backend = new ReconnectMockBackend();
		EndpointInfo ep = new EndpointInfo("{ep-burst}", "Burst DAC", true);
		backend.setEndpoints(List.of(ep));
		// Stream #1 renders 1 audible wake, then fails with 0x88890004 on wake #2
		backend.onActivate(1, s -> s.injectFailureAfterGoodWakes(1, FailureSite.GET_CURRENT_PADDING,
				WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

		PortAudioDriver driver = new PortAudioDriver(
				makeConfig("Windows WASAPI : Burst DAC"),
				new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
				backend, null, 2000L, 1000L, 20L, 60L);
		try {
			PCM longTone = makeConstantTonePcm(48_000, 48_000, 0.4f); // 1 second sustained voice
			driver.play(longTone, 1, 1.0f, 1.0f, AudioBus.KEY);
			MockStream s1 = backend.stream(1);
			s1.enqueueAudioReady();
			awaitCondition(() -> s1.runtimeReleaseCount() >= 1, 3000L, "stream #1 rendered initial voice");
			check(s1.peakAbsAt(0) > 0.05f, "pre-outage stream rendered audible PCM, peak=" + s1.peakAbsAt(0));

			// Enter outage (remove endpoint first so driver stays in !isAudioOutputReady())
			backend.setEndpoints(List.of());
			s1.enqueueAudioReady();
			awaitCondition(() -> driver.isWasapiReconnecting() && !driver.isAudioOutputReady(),
					3000L, "entered outage");

			// Attempt to queue voices during outage -> MUST be discarded!
			driver.play(longTone, 2, 1.0f, 1.0f, AudioBus.KEY);
			driver.playReplacing(longTone, 3, 1.0f, 1.0f, AudioBus.BG);

			// Restore endpoint and wait for reconnect
			backend.setEndpoints(List.of(ep));
			awaitCondition(() -> driver.getWasapiReconnectCount() == 1 && driver.isAudioOutputReady(),
					4000L, "reconnected after outage");

			// Feed 3 wakes BEFORE any post-reconnect play() -> MUST be pure silence (zero delayed burst!)
			MockStream s2 = backend.stream(2);
			s2.enqueueAudioReady();
			s2.enqueueAudioReady();
			s2.enqueueAudioReady();
			awaitCondition(() -> s2.runtimeReleaseCount() >= 3, 3000L, "stream #2 rendered 3 post-reconnect buffers");
			for (int i = 0; i < 3; i++) {
				check(s2.peakAbsAt(i) == 0.0f,
						"post-reconnect buffer #" + i + " must be pure silence (zero delayed burst), peak=" + s2.peakAbsAt(i));
			}

			// New play() AFTER reconnect renders audible non-zero PCM
			driver.play(longTone, 4, 1.0f, 1.0f, AudioBus.KEY);
			s2.enqueueAudioReady();
			awaitCondition(() -> s2.runtimeReleaseCount() >= 4, 3000L, "stream #2 rendered post-reconnect play()");
			check(s2.peakAbsAt(3) > 0.05f,
					"new play() after reconnect renders audible PCM, peak=" + s2.peakAbsAt(3));
		} finally {
			driver.dispose();
		}
		backend.assertZeroLeaks("outage discard zero burst");
		passedSections++;
	}

	// ============================================================================================
	// 7. Sample-rate change on reconnect (48000 -> 44100) & fresh AudioDiagnostics
	// ============================================================================================

	private static void testSection7SampleRateChangeAndFreshDiagnostics() throws Exception {
		String prevDiag = System.getProperty("beatoraja.audioDiagnostics");
		String prevInterval = System.getProperty("beatoraja.audioDiagnostics.intervalSeconds");
		try {
			System.setProperty("beatoraja.audioDiagnostics", "true");
			System.setProperty("beatoraja.audioDiagnostics.intervalSeconds", "60");

			ReconnectMockBackend backend = new ReconnectMockBackend();
			EndpointInfo ep = new EndpointInfo("{ep-rate}", "RateChange DAC", true);
			backend.setEndpoints(List.of(ep));
			backend.onActivate(1, s -> {
				s.sampleRate = 48_000;
				s.periodFrames = 336;
				s.bufferFrames = 738;
				s.injectFailureAt(FailureSite.RELEASE_BUFFER, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED);
			});
			backend.onActivate(2, s -> {
				s.sampleRate = 44_100;
				s.periodFrames = 448;
				s.bufferFrames = 1024;
			});

			PortAudioDriver driver = new PortAudioDriver(
					makeConfig("Windows WASAPI : RateChange DAC"),
					new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
					backend, null, 2000L, 1000L, 20L, 80L);
			AudioDiagnostics oldDiag = getDiagnostics(driver);
			Thread oldReporter = getReporterThread(oldDiag);
			try {
				checkEq(48_000, driver.getSampleRate(), "initial sampleRate == 48000");
				check(oldDiag != null && !isDiagnosticsClosed(oldDiag), "initial AudioDiagnostics active");
				check(oldReporter != null && oldReporter.isAlive(), "initial diagnostics reporter alive");

				// Trigger invalidation -> reconnect at 44100 Hz with larger 1024-frame buffer
				backend.stream(1).enqueueAudioReady();
				awaitCondition(() -> driver.getWasapiReconnectCount() == 1 && driver.isAudioOutputReady(),
						4000L, "reconnected at 44100 Hz");

				checkEq(44_100, driver.getSampleRate(), "reconnected sampleRate updated to 44100");
				check(isDiagnosticsClosed(oldDiag), "old AudioDiagnostics closed on reconnect");
				awaitCondition(() -> !oldReporter.isAlive(), 3000L, "old diagnostics reporter stopped");

				AudioDiagnostics newDiag = getDiagnostics(driver);
				Thread newReporter = getReporterThread(newDiag);
				check(newDiag != null && newDiag != oldDiag && !isDiagnosticsClosed(newDiag),
						"fresh AudioDiagnostics started on reconnect");
				check(newReporter != null && newReporter.isAlive(), "fresh diagnostics reporter alive");

				// Render a 44100 Hz tone cleanly into larger 448-frame period buffer
				PCM tone44k = makeSineTonePcm(44_100, 4410, 440.0, 0.35f);
				driver.play(tone44k, 1, 1.0f, 1.0f, AudioBus.KEY);
				MockStream s2 = backend.stream(2);
				s2.enqueueAudioReady();
				awaitCondition(() -> s2.runtimeReleaseCount() >= 1, 3000L, "44100 Hz stream rendered audio");
				checkEq(448, s2.lastReleasedFrames(), "44100 Hz stream wrote full 448-frame period");
				check(s2.peakAbsAt(0) > 0.05f, "44100 Hz tone audible without crash/silence, peak=" + s2.peakAbsAt(0));
			} finally {
				driver.dispose();
			}
			AudioDiagnostics finalDiag = getDiagnostics(driver);
			check(finalDiag == null || isDiagnosticsClosed(finalDiag), "new diagnostics closed on dispose");
			backend.assertZeroLeaks("sample-rate change 48000->44100");
		} finally {
			restoreProp("beatoraja.audioDiagnostics", prevDiag);
			restoreProp("beatoraja.audioDiagnostics.intervalSeconds", prevInterval);
		}
		passedSections++;
	}

	// ============================================================================================
	// 8. CLEANUP_UNCONFIRMED permanent abort & stale exit safety
	// ============================================================================================

	private static void testSection8CleanupUnconfirmedPermanentAbort() throws Exception {
		ReconnectMockBackend backend = new ReconnectMockBackend();
		EndpointInfo ep = new EndpointInfo("{ep-stuck}", "Stuck DAC", true);
		backend.setEndpoints(List.of(ep));
		backend.onActivate(1, s -> s.injectFailureAt(FailureSite.GET_CURRENT_PADDING, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

		CountDownLatch activateEntered = new CountDownLatch(1);
		CountDownLatch releaseStuckActivate = new CountDownLatch(1);
		backend.blockActivateOn(2, activateEntered, releaseStuckActivate);

		PortAudioDriver driver = new PortAudioDriver(
				makeConfig("Windows WASAPI : Stuck DAC"),
				new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
				backend, null, 120L, 120L, 20L, 60L);
		try {
			backend.stream(1).enqueueAudioReady();
			check(activateEntered.await(3, TimeUnit.SECONDS), "reconnect candidate #2 entered activateAudioClient");

			// Wait for openAttempt timeout (120ms) + join timeout (120ms) -> CLEANUP_UNCONFIRMED permanent abort!
			awaitCondition(() -> !driver.isWasapiReconnecting() && !driver.isAudioOutputReady(),
					4000L, "CLEANUP_UNCONFIRMED aborts supervisor permanently");
			checkEq(0, driver.getWasapiReconnectCount(), "CLEANUP_UNCONFIRMED reconnectCount == 0");
			Thread.sleep(150L);
			checkEq(2, backend.activationCount(), "CLEANUP_UNCONFIRMED NEVER spawns a 3rd open attempt");
		} finally {
			releaseStuckActivate.countDown();
			driver.dispose();
		}
		awaitCondition(() -> backend.openSessions.get() == 0 && backend.openClients.get() == 0,
				3000L, "unblocked stuck candidate finished cleanup");
		awaitCondition(() -> isMixerClosed(driver), 3000L, "deferred cleanup closed mixer after stuck candidate exit");
		backend.assertZeroLeaks("CLEANUP_UNCONFIRMED abort");
		passedSections++;
	}

	// ============================================================================================
	// 9. dispose() races & deferred cleanup (backoff, late-1, candidate-delay2 open & start)
	// ============================================================================================

	private static void testSection9DisposeRacesAndDeferredCleanup() throws Exception {
		String prevDiag = System.getProperty("beatoraja.audioDiagnostics");
		String prevInterval = System.getProperty("beatoraja.audioDiagnostics.intervalSeconds");
		try {
			System.setProperty("beatoraja.audioDiagnostics", "true");
			System.setProperty("beatoraja.audioDiagnostics.intervalSeconds", "60");

			// 9A. dispose() during backoff wait -> returns promptly, stops supervisor, closes inputs
			{
				ReconnectMockBackend backend = new ReconnectMockBackend();
				backend.setEndpoints(List.of(new EndpointInfo("{ep-backoff}", "Backoff DAC", true)));
				backend.onActivate(1, s -> s.injectFailureAt(FailureSite.RELEASE_BUFFER, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

				PortAudioDriver driver = new PortAudioDriver(
						makeConfig("Windows WASAPI : Backoff DAC"),
						new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
						backend, null, 500L, 300L, 500L, 1000L);
				backend.setEndpoints(List.of());
				backend.stream(1).enqueueAudioReady();
				awaitCondition(() -> driver.isWasapiReconnecting(), 3000L, "entered backoff wait");

				long t0 = System.nanoTime();
				driver.dispose();
				long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
				check(elapsedMs < 1000L, "dispose during backoff returned promptly: " + elapsedMs + "ms");
				check(!driver.isWasapiReconnecting(), "supervisor stopped on dispose");
				check(isMixerClosed(driver), "mixer closed on dispose during backoff");
				backend.assertZeroLeaks("dispose during backoff");
			}

			// 9B. late-1: dispose() while published active stream is blocked in releaseBuffer()
			{
				ReconnectMockBackend backend = new ReconnectMockBackend();
				backend.setEndpoints(List.of(new EndpointInfo("{ep-late1}", "Late1 DAC", true)));
				CountDownLatch enteredRelease = new CountDownLatch(1);
				CountDownLatch unblockRelease = new CountDownLatch(1);
				backend.onActivate(1, s -> s.blockReleaseBuffer(enteredRelease, unblockRelease));

				PortAudioDriver driver = new PortAudioDriver(
						makeConfig("Windows WASAPI : Late1 DAC"),
						new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
						backend, null, 500L, 150L, 20L, 80L);
				AudioDiagnostics activeDiag = getDiagnostics(driver);
				Thread activeReporter = getReporterThread(activeDiag);
				check(activeDiag != null && activeReporter != null && activeReporter.isAlive(),
						"late-1: initial diagnostics active");

				try {
					backend.stream(1).enqueueAudioReady();
					check(enteredRelease.await(3, TimeUnit.SECONDS), "late-1: worker entered blocked releaseBuffer");

					long t0 = System.nanoTime();
					driver.dispose();
					long disposeMs = (System.nanoTime() - t0) / 1_000_000L;
					check(disposeMs < 1000L, "late-1: dispose returned bounded: " + disposeMs + "ms");
					check(backend.openSessions.get() == 1, "late-1: blocked worker still holds session before unblock");
				} finally {
					unblockRelease.countDown();
				}

				awaitCondition(() -> backend.openSessions.get() == 0 && backend.openClients.get() == 0
						&& backend.openRenderClients.get() == 0,
						3000L, "late-1: native handles cleaned up after unblock");
				awaitCondition(() -> isDiagnosticsClosed(activeDiag) && !activeReporter.isAlive() && isMixerClosed(driver),
						3000L, "late-1: deferred cleanup closed AudioDiagnostics, reporter, and AudioMixer");
				backend.assertZeroLeaks("late-1 blocked releaseBuffer");
			}

			// 9C. candidate-delay2a: dispose() while reconnect candidate is blocked in activateAudioClient()
			{
				ReconnectMockBackend backend = new ReconnectMockBackend();
				EndpointInfo ep = new EndpointInfo("{ep-cand-open}", "CandOpen DAC", true);
				backend.setEndpoints(List.of(ep));
				backend.onActivate(1, s -> s.injectFailureAt(FailureSite.GET_CURRENT_PADDING, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

				CountDownLatch enteredOpen = new CountDownLatch(1);
				CountDownLatch unblockOpen = new CountDownLatch(1);
				backend.blockActivateOn(2, enteredOpen, unblockOpen);

				PortAudioDriver driver = new PortAudioDriver(
						makeConfig("Windows WASAPI : CandOpen DAC"),
						new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
						backend, null, 1500L, 150L, 20L, 80L);
				try {
					backend.stream(1).enqueueAudioReady();
					check(enteredOpen.await(3, TimeUnit.SECONDS), "candidate-delay2a: candidate #2 blocked in activateAudioClient");

					long t0 = System.nanoTime();
					driver.dispose();
					long disposeMs = (System.nanoTime() - t0) / 1_000_000L;
					check(disposeMs < 1200L, "candidate-delay2a: dispose returned bounded: " + disposeMs + "ms");
				} finally {
					unblockOpen.countDown();
				}

				awaitCondition(() -> backend.openSessions.get() == 0 && backend.openClients.get() == 0
						&& backend.openRenderClients.get() == 0,
						3000L, "candidate-delay2a: zero leaked handles after unblock");
				awaitCondition(() -> isMixerClosed(driver),
						3000L, "candidate-delay2a: deferred cleanup closed AudioMixer");
				awaitCondition(() -> countLiveReporterThreads() == 0,
						3000L, "candidate-delay2a: zero live AudioDiagnostics reporter threads");
				backend.assertZeroLeaks("candidate-delay2a blocked activateAudioClient");
			}

			// 9D. candidate-delay2b: dispose() while reconnect candidate is blocked in client.start()
			{
				ReconnectMockBackend backend = new ReconnectMockBackend();
				EndpointInfo ep = new EndpointInfo("{ep-cand-start}", "CandStart DAC", true);
				backend.setEndpoints(List.of(ep));
				backend.onActivate(1, s -> s.injectFailureAt(FailureSite.GET_CURRENT_PADDING, WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED));

				CountDownLatch enteredStart = new CountDownLatch(1);
				CountDownLatch unblockStart = new CountDownLatch(1);
				backend.onActivate(2, s -> s.blockClientStart(enteredStart, unblockStart));

				PortAudioDriver driver = new PortAudioDriver(
						makeConfig("Windows WASAPI : CandStart DAC"),
						new WasapiConfig(Mode.SHARED_LOWLATENCY, 336, true),
						backend, null, 1500L, 150L, 20L, 80L);
				try {
					backend.stream(1).enqueueAudioReady();
					check(enteredStart.await(3, TimeUnit.SECONDS), "candidate-delay2b: candidate #2 blocked in start()");

					long t0 = System.nanoTime();
					driver.dispose();
					long disposeMs = (System.nanoTime() - t0) / 1_000_000L;
					check(disposeMs < 1200L, "candidate-delay2b: dispose returned bounded: " + disposeMs + "ms");
				} finally {
					unblockStart.countDown();
				}

				awaitCondition(() -> backend.openSessions.get() == 0 && backend.openClients.get() == 0
						&& backend.openRenderClients.get() == 0,
						3000L, "candidate-delay2b: zero leaked handles after unblock");
				awaitCondition(() -> isMixerClosed(driver),
						3000L, "candidate-delay2b: deferred cleanup closed AudioMixer");
				awaitCondition(() -> countLiveReporterThreads() == 0,
						3000L, "candidate-delay2b: zero live AudioDiagnostics reporter threads");
				backend.assertZeroLeaks("candidate-delay2b blocked start()");
			}
		} finally {
			restoreProp("beatoraja.audioDiagnostics", prevDiag);
			restoreProp("beatoraja.audioDiagnostics.intervalSeconds", prevInterval);
		}
		passedSections++;
	}

	// ============================================================================================
	// Mock WASAPI Backend (multi-generation, per-stream sample rate / PCM / failure injection)
	// ============================================================================================

	private enum FailureSite {
		GET_CURRENT_PADDING,
		ACQUIRE_BUFFER,
		RELEASE_BUFFER
	}

	@FunctionalInterface
	private interface StreamConfigurator {
		void configure(MockStream stream);
	}

	private static final class ReconnectMockBackend implements WasapiBackend {
		private volatile List<EndpointInfo> endpoints = List.of();
		private final List<String> activatedEndpointIds = Collections.synchronizedList(new ArrayList<>());
		private final List<MockStream> streams = Collections.synchronizedList(new ArrayList<>());
		private final java.util.Map<Integer, StreamConfigurator> configurators =
				new java.util.concurrent.ConcurrentHashMap<>();
		private final java.util.Map<Integer, CountDownLatch[]> activateBlockers =
				new java.util.concurrent.ConcurrentHashMap<>();

		final AtomicInteger openSessions = new AtomicInteger();
		final AtomicInteger openClients = new AtomicInteger();
		final AtomicInteger openRenderClients = new AtomicInteger();
		final AtomicInteger enumerations = new AtomicInteger();
		final AtomicInteger activations = new AtomicInteger();

		void setEndpoints(List<EndpointInfo> eps) {
			this.endpoints = List.copyOf(eps);
		}

		void onActivate(int activationNumber1Based, StreamConfigurator cfg) {
			configurators.put(activationNumber1Based, cfg);
		}

		void blockActivateOn(int activationNumber1Based, CountDownLatch entered, CountDownLatch release) {
			activateBlockers.put(activationNumber1Based, new CountDownLatch[] { entered, release });
		}

		int activationCount() {
			return activations.get();
		}

		int enumerationCount() {
			return enumerations.get();
		}

		List<String> activatedEndpointIds() {
			return new ArrayList<>(activatedEndpointIds);
		}

		MockStream stream(int activationNumber1Based) {
			return streams.get(activationNumber1Based - 1);
		}

		void assertZeroLeaks(String ctx) {
			checkEq(0, openSessions.get(), ctx + ": zero leaked sessions");
			checkEq(0, openClients.get(), ctx + ": zero leaked clients");
			checkEq(0, openRenderClients.get(), ctx + ": zero leaked renderClients");
		}

		@Override
		public SessionContext beginThreadSession() {
			openSessions.incrementAndGet();
			return new MockSession(Thread.currentThread());
		}

		@Override
		public List<EndpointInfo> enumerateRenderEndpoints(SessionContext session) {
			((MockSession) session).assertOwner();
			enumerations.incrementAndGet();
			return endpoints;
		}

		@Override
		public ClientHandle activateAudioClient(SessionContext session, String endpointId) {
			MockSession ms = (MockSession) session;
			ms.assertOwner();
			int num = activations.incrementAndGet();
			activatedEndpointIds.add(endpointId);

			CountDownLatch[] blocker = activateBlockers.get(num);
			if (blocker != null) {
				blocker[0].countDown();
				try {
					blocker[1].await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}

			openClients.incrementAndGet();
			MockStream stream = new MockStream(this, ms);
			StreamConfigurator cfg = configurators.get(num);
			if (cfg != null) {
				cfg.configure(stream);
			}
			streams.add(stream);
			return stream;
		}

		private final class MockSession implements SessionContext {
			final Thread owner;
			final Object waitLock = new Object();
			final Deque<WaitOutcome> waitQueue = new ArrayDeque<>();
			volatile boolean stopped;
			boolean closed;

			MockSession(Thread owner) {
				this.owner = owner;
			}

			void assertOwner() {
				check(Thread.currentThread() == owner, "COM call off worker thread");
			}

			void enqueue(WaitOutcome outcome) {
				synchronized (waitLock) {
					waitQueue.addLast(outcome);
					waitLock.notifyAll();
				}
			}

			@Override public boolean isMmcssProAudioActive() { return true; }

			@Override
			public void signalStop() {
				synchronized (waitLock) {
					stopped = true;
					waitLock.notifyAll();
				}
			}

			@Override
			public WaitOutcome waitNext(long timeoutMs) {
				assertOwner();
				synchronized (waitLock) {
					while (waitQueue.isEmpty() && !stopped) {
						try {
							waitLock.wait(25L);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return WaitOutcome.STOP_REQUESTED;
						}
					}
					if (stopped) {
						return WaitOutcome.STOP_REQUESTED;
					}
					return waitQueue.removeFirst();
				}
			}

			@Override
			public void close() {
				assertOwner();
				if (!closed) {
					closed = true;
					openSessions.decrementAndGet();
				}
			}
		}
	}

	private static final class MockStream implements WasapiBackend.ClientHandle {
		final ReconnectMockBackend backend;
		final ReconnectMockBackend.MockSession session;
		int sampleRate = 48_000;
		int periodFrames = 336;
		int bufferFrames = 738;
		boolean closed;

		FailureSite failSite;
		int failHr = WasapiBackend.S_OK;
		int goodWakesBeforeFail = 0;

		CountDownLatch blockStartEntered;
		CountDownLatch blockStartRelease;
		CountDownLatch blockReleaseEntered;
		CountDownLatch blockReleaseUnblock;

		final AtomicInteger paddingCalls = new AtomicInteger();
		final AtomicInteger acquireCalls = new AtomicInteger();
		final AtomicInteger releaseCalls = new AtomicInteger();
		final List<float[]> releasedPcm = new CopyOnWriteArrayList<>();
		volatile int lastReleasedFrames;

		MockStream(ReconnectMockBackend backend, ReconnectMockBackend.MockSession session) {
			this.backend = backend;
			this.session = session;
		}

		void injectFailureAt(FailureSite site, int hr) {
			injectFailureAfterGoodWakes(0, site, hr);
		}

		void injectFailureAfterGoodWakes(int goodWakes, FailureSite site, int hr) {
			this.goodWakesBeforeFail = goodWakes;
			this.failSite = site;
			this.failHr = hr;
		}

		void blockClientStart(CountDownLatch entered, CountDownLatch release) {
			this.blockStartEntered = entered;
			this.blockStartRelease = release;
		}

		void blockReleaseBuffer(CountDownLatch entered, CountDownLatch release) {
			this.blockReleaseEntered = entered;
			this.blockReleaseUnblock = release;
		}

		void enqueueAudioReady() {
			session.enqueue(WasapiBackend.WaitOutcome.AUDIO_READY);
		}

		int runtimeReleaseCount() {
			return releaseCalls.get();
		}

		int lastReleasedFrames() {
			return lastReleasedFrames;
		}

		float peakAbsAt(int index) {
			float[] data = releasedPcm.get(index);
			float peak = 0.0f;
			for (float v : data) {
				float a = Math.abs(v);
				if (a > peak) peak = a;
			}
			return peak;
		}

		@Override
		public WasapiBackend.DevicePeriods getDevicePeriods() {
			session.assertOwner();
			return new WasapiBackend.DevicePeriods(100_000L, 30_000L);
		}

		@Override
		public WasapiBackend.SharedPeriodInfo querySharedEnginePeriod() {
			session.assertOwner();
			return new WasapiBackend.SharedPeriodInfo(
					sampleRate, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK, WasapiSampleFormat.FLOAT32,
					periodFrames, periodFrames, periodFrames, periodFrames * 2);
		}

		@Override
		public boolean isExclusiveFormatSupported(int rate, int ch, WasapiSampleFormat fmt) {
			session.assertOwner();
			return ch == 2 && rate == sampleRate;
		}

		@Override
		public int initializeExclusive(int rate, int ch, WasapiSampleFormat fmt, long bufHns, long perHns) {
			session.assertOwner();
			return WasapiBackend.S_OK;
		}

		@Override
		public int initializeSharedLowLatency(int pFrames) {
			session.assertOwner();
			return WasapiBackend.S_OK;
		}

		@Override public int getBufferSize() { session.assertOwner(); return bufferFrames; }
		@Override public long getStreamLatencyHns() { session.assertOwner(); return 30_000L; }
		@Override public int setEventHandle(WasapiBackend.SessionContext s) { session.assertOwner(); return WasapiBackend.S_OK; }

		@Override
		public int getCurrentPadding() {
			session.assertOwner();
			int call = paddingCalls.incrementAndGet();
			if (failSite == FailureSite.GET_CURRENT_PADDING && call > goodWakesBeforeFail) {
				return failHr;
			}
			return Math.max(0, bufferFrames - periodFrames);
		}

		@Override
		public WasapiBackend.RenderClientHandle getRenderClient() {
			session.assertOwner();
			backend.openRenderClients.incrementAndGet();
			return new MockRenderClient();
		}

		@Override
		public int start() {
			session.assertOwner();
			if (blockStartEntered != null) {
				blockStartEntered.countDown();
				try {
					blockStartRelease.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			return WasapiBackend.S_OK;
		}

		@Override public int stop() { session.assertOwner(); return WasapiBackend.S_OK; }
		@Override public int reset() { session.assertOwner(); return WasapiBackend.S_OK; }

		@Override
		public void close() {
			session.assertOwner();
			if (!closed) {
				closed = true;
				backend.openClients.decrementAndGet();
			}
		}

		private final class MockRenderClient implements WasapiBackend.RenderClientHandle {
			boolean renderClosed;
			boolean primed;
			float[] currentPcm;

			@Override
			public int acquireBuffer(int frames) {
				session.assertOwner();
				if (!primed) {
					currentPcm = new float[frames * 2];
					return WasapiBackend.S_OK;
				}
				int call = acquireCalls.incrementAndGet();
				if (failSite == FailureSite.ACQUIRE_BUFFER && call > goodWakesBeforeFail) {
					return failHr;
				}
				currentPcm = new float[frames * 2];
				return WasapiBackend.S_OK;
			}

			@Override
			public void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat format) {
				session.assertOwner();
				if (currentPcm != null && currentPcm.length >= frames * 2) {
					System.arraycopy(interleavedStereo, 0, currentPcm, 0, frames * 2);
				}
			}

			@Override
			public int releaseBuffer(int frames, int flags) {
				session.assertOwner();
				if (!primed) {
					primed = true;
					currentPcm = null;
					return WasapiBackend.S_OK;
				}
				if (blockReleaseEntered != null) {
					blockReleaseEntered.countDown();
					try {
						blockReleaseUnblock.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
				int call = releaseCalls.incrementAndGet();
				lastReleasedFrames = frames;
				releasedPcm.add(currentPcm != null ? currentPcm.clone() : new float[0]);
				currentPcm = null;
				if (failSite == FailureSite.RELEASE_BUFFER && call > goodWakesBeforeFail) {
					return failHr;
				}
				return WasapiBackend.S_OK;
			}

			@Override
			public void close() {
				session.assertOwner();
				if (!renderClosed) {
					renderClosed = true;
					backend.openRenderClients.decrementAndGet();
				}
			}
		}
	}

	// ============================================================================================
	// Helpers
	// ============================================================================================

	private static Config makeConfig(String driverName) {
		AudioConfig audio = new AudioConfig();
		audio.setDriver(AudioConfig.DriverType.PortAudio);
		audio.setDriverName(driverName);
		audio.setSampleRate(48_000);
		audio.setDeviceBufferSize(336);
		audio.setDeviceSimultaneousSources(16);
		Config cfg = new Config();
		cfg.setAudioConfig(audio);
		return cfg;
	}

	private static FloatPCM makeConstantTonePcm(int sampleRate, int frames, float amp) {
		float[] samples = new float[frames * 2];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = amp;
		}
		return new FloatPCM(2, sampleRate, 0, samples.length, samples);
	}

	private static FloatPCM makeSineTonePcm(int sampleRate, int frames, double freqHz, float amp) {
		float[] samples = new float[frames * 2];
		for (int f = 0; f < frames; f++) {
			float v = (float) (Math.sin(2.0 * Math.PI * freqHz * f / sampleRate) * amp);
			samples[f * 2] = v;
			samples[f * 2 + 1] = v;
		}
		return new FloatPCM(2, sampleRate, 0, samples.length, samples);
	}

	private static boolean isMixerClosed(PortAudioDriver driver) throws Exception {
		Field inputsField = PortAudioDriver.class.getDeclaredField("inputs");
		inputsField.setAccessible(true);
		Object mixer = inputsField.get(driver);
		Field closedField = AudioMixer.class.getDeclaredField("closed");
		closedField.setAccessible(true);
		return closedField.getBoolean(mixer);
	}

	private static AudioDiagnostics getDiagnostics(PortAudioDriver driver) throws Exception {
		Field f = PortAudioDriver.class.getDeclaredField("diagnostics");
		f.setAccessible(true);
		return (AudioDiagnostics) f.get(driver);
	}

	private static boolean isDiagnosticsClosed(AudioDiagnostics diag) throws Exception {
		if (diag == null) return true;
		Field f = AudioDiagnostics.class.getDeclaredField("closed");
		f.setAccessible(true);
		return f.getBoolean(diag);
	}

	private static Thread getReporterThread(AudioDiagnostics diag) throws Exception {
		if (diag == null) return null;
		Field f = AudioDiagnostics.class.getDeclaredField("reporter");
		f.setAccessible(true);
		return (Thread) f.get(diag);
	}

	private static int countLiveReporterThreads() {
		int count = 0;
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			if (t.isAlive() && t.getName() != null && t.getName().contains("AudioDiagnostics")) {
				count++;
			}
		}
		return count;
	}

	private static void restoreProp(String key, String prev) {
		if (prev == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, prev);
		}
	}

	@FunctionalInterface
	private interface ThrowingBooleanSupplier {
		boolean getAsBoolean() throws Exception;
	}

	private static void awaitCondition(ThrowingBooleanSupplier cond, long timeoutMs, String desc) throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			if (cond.getAsBoolean()) {
				return;
			}
			Thread.sleep(10L);
		}
		throw new AssertionError("Timed out waiting for: " + desc);
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("FAILED: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
