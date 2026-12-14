package bms.player.beatoraja.audio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.player.beatoraja.audio.AudioDiagnostics.ClockDriftSnapshot;

/**
 * Verifies Phase 3C submission-clock drift telemetry in AudioDiagnostics:
 * warmup gating (<1s or <4 writes), startup prefill isolation (+25ms / -15ms),
 * synthetic steady drift (+100ppm / -250ppm) and peak excursion tracking,
 * per-interval window advancement and honest log tagging, post-warmup discontinuities
 * (TIMEOUT / FAILED / UNDERFLOW vs CANCELLED), and invariance under pitch/stretch changes.
 */
public final class Phase3CAudioDriftTest {

	private static final int SAMPLE_RATE = 48_000;
	private static final int FRAMES_PER_WRITE = 480; // 10ms @ 48kHz
	private static final long NOMINAL_WRITE_NANOS = 10_000_000L;
	private static final long MIX_NANOS = 500_000L;

	public static void main(String[] args) {
		testWarmupBoundaryConditions();
		testStartupPrefillOffsetsIsolatedFromSteadyZeroPpm();
		testSyntheticSteadyDriftPpmAndPeakExcursion();
		testIntervalWindowAdvancementAndReportLogging();
		testPostWarmupDiscontinuitiesAndCloseSemantics();
		testPitchAndStretchDoNotDistortSubmissionClockDrift();
		System.out.println("Phase3CAudioDriftTest passed");
	}

	private static void testWarmupBoundaryConditions() {
		// 1) >=4 writes but <1.0s of submitted audio -> steadyReady=false until reaching >=1.0s
		{
			AudioDiagnostics d = new AudioDiagnostics("warmup-time", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
			long t = 1_000_000_000L;
			for (int i = 0; i < 99; i++) {
				d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE,
						AudioDiagnostics.RETURNED, 1.0f, 1.0f);
				t += NOMINAL_WRITE_NANOS;
			}
			ClockDriftSnapshot pre = d.driftSnapshot();
			check(!pre.steadyReady(), "990ms (<1.0s) must have steadyReady=false");
			check(Double.isNaN(pre.startupOffsetMs()), "startupOffsetMs must be NaN before warmup");
			check(Double.isNaN(pre.steadyDriftPpm()) && Double.isNaN(pre.windowDriftPpm()),
					"drift ppm must be NaN before warmup");
			check(pre.steadySubmittedSeconds() == 0.0 && pre.steadyElapsedSeconds() == 0.0
					&& pre.steadyOffsetDeltaMs() == 0.0 && pre.maxAbsSteadyOffsetDeltaMs() == 0.0
					&& pre.postWarmupDiscontinuities() == 0L && pre.windowDiscontinuities() == 0L,
					"pre-warmup fields must be zeroed: " + pre);

			// 100th RETURNED write crosses 48_000 frames (1.0s) with 100 >= 4 writes -> anchored
			d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE,
					AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			ClockDriftSnapshot anchored = d.driftSnapshot();
			check(anchored.steadyReady(), "100 writes / 1.0s must anchor warmup");
			near(anchored.startupOffsetMs(), 0.0, 1e-6, "0ms startup offset");
			check(Double.isNaN(anchored.steadyDriftPpm()) && Double.isNaN(anchored.windowDriftPpm()),
					"drift ppm must be NaN immediately at anchor when elapsed==0");
		}

		// 2) >=1.0s of submitted audio in <4 writes -> steadyReady=false until 4th RETURNED write
		{
			AudioDiagnostics d = new AudioDiagnostics("warmup-writes", SAMPLE_RATE, 24_000, 5000);
			long t = 2_000_000_000L;
			long chunkNs = 500_000_000L; // 24_000 frames @ 48kHz = 0.5s
			for (int i = 0; i < 3; i++) {
				d.stream(t, t + MIX_NANOS, t + chunkNs, 24_000, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
				t += chunkNs;
			}
			// 1.5s submitted, but only 3 completed writes (< 4)
			check(!d.driftSnapshot().steadyReady(), "3 writes (<4) must stay steadyReady=false even with 1.5s audio");

			// Non-RETURNED outcomes must NOT anchor or count as post-warmup discontinuities
			d.stream(t, t + MIX_NANOS, t + 10_000_000L, 24_000, AudioDiagnostics.TIMEOUT, 1.0f, 1.0f);
			t += 10_000_000L;
			d.stream(t, t + MIX_NANOS, t + 10_000_000L, 24_000, AudioDiagnostics.FAILED, 1.0f, 1.0f);
			t += 10_000_000L;
			d.stream(t, t + MIX_NANOS, t + 10_000_000L, 24_000, AudioDiagnostics.CANCELLED, 1.0f, 1.0f);
			t += 10_000_000L;
			// UNDERFLOW increments completed to 4, but anchor requires outcome == RETURNED
			d.stream(t, t + MIX_NANOS, t + chunkNs, 24_000, AudioDiagnostics.UNDERFLOW, 1.0f, 1.0f);
			t += chunkNs;
			ClockDriftSnapshot stillPre = d.driftSnapshot();
			check(!stillPre.steadyReady() && stillPre.postWarmupDiscontinuities() == 0L,
					"UNDERFLOW/FAILED/TIMEOUT/CANCELLED before anchor must not anchor or count as post-warmup discontinuities");

			// Next RETURNED write anchors cleanly
			d.stream(t, t + MIX_NANOS, t + chunkNs, 24_000, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			ClockDriftSnapshot nowReady = d.driftSnapshot();
			check(nowReady.steadyReady(), "first RETURNED write after >=1s and >=4 writes must anchor");
			check(nowReady.postWarmupDiscontinuities() == 0L, "pre-warmup failures must not leak into postWarmupDiscontinuities");
		}

		// 3) sampleRate <= 0 never anchors
		{
			AudioDiagnostics d = new AudioDiagnostics("zero-rate", 0, 480, 5000);
			long t = 0L;
			for (int i = 0; i < 200; i++) {
				d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, 480, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
				t += NOMINAL_WRITE_NANOS;
			}
			check(!d.driftSnapshot().steadyReady(), "sampleRate==0 must never anchor steady drift");
		}
	}

	private static void testStartupPrefillOffsetsIsolatedFromSteadyZeroPpm() {
		// +25ms startup prefill (submitted audio 25ms ahead of elapsed wall time during warmup)
		verifyStartupOffsetWithZeroPpmSteady(+25.0);
		// -15ms startup delay (submitted audio 15ms behind elapsed wall time during warmup)
		verifyStartupOffsetWithZeroPpmSteady(-15.0);
	}

	private static void verifyStartupOffsetWithZeroPpmSteady(double startupOffsetMs) {
		AudioDiagnostics d = new AudioDiagnostics("startup-" + startupOffsetMs, SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
		long anchorEndNanos = feedWarmupWithStartupOffset(d, 5_000_000_000L, startupOffsetMs, 1.0f, 1.0f);

		ClockDriftSnapshot atAnchor = d.driftSnapshot();
		check(atAnchor.steadyReady(), "warmup must anchor");
		near(atAnchor.startupOffsetMs(), startupOffsetMs, 1e-6, "startupOffsetMs at anchor");
		check(Double.isNaN(atAnchor.steadyDriftPpm()), "steadyDriftPpm NaN at anchor");

		// Follow with 5.0s (500 writes) of exact 0 ppm steady stream
		feedSteadyStream(d, anchorEndNanos, 500, 0.0, 1.0f, 1.0f);

		ClockDriftSnapshot after = d.driftSnapshot();
		check(after.steadyReady(), "steadyReady must remain true");
		near(after.startupOffsetMs(), startupOffsetMs, 1e-6, "startupOffsetMs must remain constant");
		near(after.steadySubmittedSeconds(), 5.0, 1e-9, "steadySubmittedSeconds");
		near(after.steadyElapsedSeconds(), 5.0, 1e-9, "steadyElapsedSeconds");
		near(after.steadyOffsetDeltaMs(), 0.0, 1e-6, "0 ppm stream must report steadyOffsetDeltaMs ~= 0");
		near(after.steadyDriftPpm(), 0.0, 1e-3, "0 ppm stream must report steadyDriftPpm ~= 0");
		near(after.maxAbsSteadyOffsetDeltaMs(), 0.0, 1e-6, "0 ppm stream must report maxAbsSteadyOffsetDeltaMs ~= 0");
		near(after.windowOffsetDeltaMs(), 0.0, 1e-6, "0 ppm windowOffsetDeltaMs");
		near(after.windowDriftPpm(), 0.0, 1e-3, "0 ppm windowDriftPpm");
		check(after.postWarmupDiscontinuities() == 0L && after.windowDiscontinuities() == 0L,
				"0 ppm clean stream has zero discontinuities");
	}

	private static void testSyntheticSteadyDriftPpmAndPeakExcursion() {
		// +100 ppm steady stream with +25ms startup offset
		verifySyntheticDrift(+25.0, +100.0, 1000);

		// -250 ppm steady stream with -15ms startup offset
		verifySyntheticDrift(-15.0, -250.0, 1000);

		// Non-monotonic excursion: +4ms excursion that later returns to 0ms -> maxAbsSteadyOffsetDeltaMs retains peak
		AudioDiagnostics d = new AudioDiagnostics("peak-excursion", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
		long t = feedWarmupWithStartupOffset(d, 10_000_000_000L, 10.0, 1.0f, 1.0f);
		// 4 writes submitting 40ms audio in 36ms wall -> +4.0ms offset delta
		for (int i = 0; i < 4; i++) {
			long dt = 9_000_000L;
			d.stream(t, t + MIX_NANOS, t + dt, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			t += dt;
		}
		ClockDriftSnapshot peak = d.driftSnapshot();
		near(peak.steadyOffsetDeltaMs(), 4.0, 1e-6, "peak steadyOffsetDeltaMs");
		near(peak.maxAbsSteadyOffsetDeltaMs(), 4.0, 1e-6, "peak maxAbsSteadyOffsetDeltaMs");

		// 4 writes submitting 40ms audio in 44ms wall -> net steady offset returns to 0.0ms
		for (int i = 0; i < 4; i++) {
			long dt = 11_000_000L;
			d.stream(t, t + MIX_NANOS, t + dt, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			t += dt;
		}
		ClockDriftSnapshot recovered = d.driftSnapshot();
		near(recovered.steadyOffsetDeltaMs(), 0.0, 1e-6, "recovered steadyOffsetDeltaMs returns to 0");
		near(recovered.steadyDriftPpm(), 0.0, 1e-3, "recovered steadyDriftPpm returns to 0");
		near(recovered.maxAbsSteadyOffsetDeltaMs(), 4.0, 1e-6,
				"maxAbsSteadyOffsetDeltaMs must preserve peak +4.0ms excursion after recovery");
	}

	private static void verifySyntheticDrift(double startupOffsetMs, double targetPpm, int steadyWrites) {
		AudioDiagnostics d = new AudioDiagnostics("drift-" + targetPpm, SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
		long anchorEndNanos = feedWarmupWithStartupOffset(d, 20_000_000_000L, startupOffsetMs, 1.0f, 1.0f);
		long endNanos = feedSteadyStream(d, anchorEndNanos, steadyWrites, targetPpm, 1.0f, 1.0f);

		ClockDriftSnapshot s = d.driftSnapshot();
		double expectedSubmittedSec = (steadyWrites * (double) FRAMES_PER_WRITE) / SAMPLE_RATE;
		double expectedElapsedSec = (endNanos - anchorEndNanos) / 1_000_000_000.0;
		double expectedDeltaMs = (expectedSubmittedSec - expectedElapsedSec) * 1_000.0;

		check(s.steadyReady(), "steadyReady must be true");
		near(s.startupOffsetMs(), startupOffsetMs, 1e-6, "startupOffsetMs preserved for " + targetPpm + "ppm");
		near(s.steadySubmittedSeconds(), expectedSubmittedSec, 1e-9, "steadySubmittedSeconds");
		near(s.steadyElapsedSeconds(), expectedElapsedSec, 1e-9, "steadyElapsedSeconds");
		near(s.steadyOffsetDeltaMs(), expectedDeltaMs, 1e-6, "steadyOffsetDeltaMs for " + targetPpm + "ppm");
		near(s.steadyDriftPpm(), targetPpm, 0.05, "steadyDriftPpm for " + targetPpm + "ppm");
		near(s.maxAbsSteadyOffsetDeltaMs(), Math.abs(expectedDeltaMs), 1e-5,
				"maxAbsSteadyOffsetDeltaMs for monotonic " + targetPpm + "ppm");
		near(s.windowDriftPpm(), targetPpm, 0.05, "windowDriftPpm matches before window advance");
		check(s.postWarmupDiscontinuities() == 0L && s.windowDiscontinuities() == 0L,
				"synthetic steady stream has zero discontinuities");
	}

	private static void testIntervalWindowAdvancementAndReportLogging() {
		List<String> logged = Collections.synchronizedList(new ArrayList<>());
		Handler handler = new Handler() {
			@Override public void publish(LogRecord record) {
				if (record != null && record.getMessage() != null) {
					logged.add(record.getMessage());
				}
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
		Logger global = Logger.getGlobal();
		global.addHandler(handler);
		try {
			AudioDiagnostics d = new AudioDiagnostics("window-test", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
			long t = feedWarmupWithStartupOffset(d, 30_000_000_000L, 20.0, 1.0f, 1.0f);

			// Window 1: 5.0s at +100 ppm
			t = feedSteadyStream(d, t, 500, +100.0, 1.0f, 1.0f);

			// Non-destructive peek twice must match identically
			ClockDriftSnapshot peek1 = d.driftSnapshot();
			ClockDriftSnapshot peek2 = d.driftSnapshot(false);
			check(peek1.equals(peek2), "non-destructive driftSnapshot() must not advance window cursor");
			near(peek1.windowSubmittedSeconds(), 5.0, 1e-9, "window 1 submitted seconds");
			near(peek1.windowDriftPpm(), +100.0, 0.05, "window 1 drift ppm");

			// report() snapshots and advances window cursor, logging honest tags + ClockDriftSnapshot
			logged.clear();
			d.report();
			check(logged.size() == 1, "report() must emit one log message, got " + logged.size());
			String reportLine = logged.get(0);
			check(reportLine.contains("submissionClockOnly=true")
					&& reportLine.contains("writeReturnNotAudible=true")
					&& reportLine.contains("hardwareLatencyMeasured=false")
					&& reportLine.contains("hardwareUnderrunsMeasured=false"),
					"report() must include honest telemetry tags: " + reportLine);
			check(reportLine.contains("ClockDriftSnapshot[steadyReady=true")
					&& reportLine.contains("startupOffsetMs=20.000")
					&& reportLine.contains("windowDriftPpm=100.00")
					&& reportLine.contains("windowDiscontinuities=0]"),
					"report() must include formatted ClockDriftSnapshot: " + reportLine);

			// Immediately after report(), window cursor is reset while cumulative steady totals persist
			ClockDriftSnapshot afterReport = d.driftSnapshot();
			near(afterReport.steadySubmittedSeconds(), 5.0, 1e-9, "cumulative steady submitted preserved");
			near(afterReport.steadyDriftPpm(), +100.0, 0.05, "cumulative steady drift preserved");
			check(afterReport.windowSubmittedSeconds() == 0.0 && afterReport.windowElapsedSeconds() == 0.0
					&& afterReport.windowOffsetDeltaMs() == 0.0 && Double.isNaN(afterReport.windowDriftPpm())
					&& afterReport.windowDiscontinuities() == 0L,
					"window cursor must reset after report(): " + afterReport);

			// Window 2: 5.0s at -200 ppm -> consumeIntervalDrift() reports window=-200ppm, cumulative~=-50ppm
			t = feedSteadyStream(d, t, 500, -200.0, 1.0f, 1.0f);
			ClockDriftSnapshot win2 = d.consumeIntervalDrift();
			near(win2.windowSubmittedSeconds(), 5.0, 1e-9, "window 2 submitted seconds");
			near(win2.windowDriftPpm(), -200.0, 0.05, "window 2 drift ppm");
			near(win2.steadySubmittedSeconds(), 10.0, 1e-9, "cumulative steady submitted after window 2");
			near(win2.steadyDriftPpm(), -50.0, 0.5, "cumulative steady drift averages +100ppm and -200ppm");

			// Window 3: 2.0s at 0 ppm -> clean window reports ~0 ppm independently of earlier windows
			feedSteadyStream(d, t, 200, 0.0, 1.0f, 1.0f);
			ClockDriftSnapshot win3 = d.driftSnapshot(true);
			near(win3.windowSubmittedSeconds(), 2.0, 1e-9, "window 3 submitted seconds");
			near(win3.windowOffsetDeltaMs(), 0.0, 1e-6, "window 3 offset delta");
			near(win3.windowDriftPpm(), 0.0, 1e-3, "window 3 drift ppm");
		} finally {
			global.removeHandler(handler);
		}
	}

	private static void testPostWarmupDiscontinuitiesAndCloseSemantics() {
		AudioDiagnostics d = new AudioDiagnostics("discontinuities", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
		long t = 40_000_000_000L;

		// Pre-warmup FAILED and TIMEOUT must NOT increment postWarmupDiscontinuities
		d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE, AudioDiagnostics.FAILED, 1.0f, 1.0f);
		t += NOMINAL_WRITE_NANOS;
		d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE, AudioDiagnostics.TIMEOUT, 1.0f, 1.0f);
		t += NOMINAL_WRITE_NANOS;
		t = feedWarmupWithStartupOffset(d, t, 0.0, 1.0f, 1.0f);
		check(d.driftSnapshot().steadyReady() && d.driftSnapshot().postWarmupDiscontinuities() == 0L,
				"pre-warmup errors must not increment postWarmupDiscontinuities");

		// Post-warmup TIMEOUT
		d.stream(t, t + MIX_NANOS, t + 25_000_000L, FRAMES_PER_WRITE, AudioDiagnostics.TIMEOUT, 1.0f, 1.0f);
		t += 25_000_000L;
		ClockDriftSnapshot s1 = d.driftSnapshot();
		check(s1.postWarmupDiscontinuities() == 1L && s1.windowDiscontinuities() == 1L,
				"TIMEOUT after warmup must increment discontinuity counts: " + s1);

		// Post-warmup FAILED
		d.stream(t, t + MIX_NANOS, t + 15_000_000L, FRAMES_PER_WRITE, AudioDiagnostics.FAILED, 1.0f, 1.0f);
		t += 15_000_000L;
		ClockDriftSnapshot s2 = d.driftSnapshot();
		check(s2.postWarmupDiscontinuities() == 2L && s2.windowDiscontinuities() == 2L,
				"FAILED after warmup must increment discontinuity counts: " + s2);

		// Post-warmup UNDERFLOW
		d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE, AudioDiagnostics.UNDERFLOW, 1.0f, 1.0f);
		t += NOMINAL_WRITE_NANOS;
		ClockDriftSnapshot s3 = d.driftSnapshot();
		check(s3.postWarmupDiscontinuities() == 3L && s3.windowDiscontinuities() == 3L,
				"UNDERFLOW after warmup must increment discontinuity counts: " + s3);

		// Post-warmup CANCELLED must NOT increment discontinuities or skew steady timestamps
		double elapsedBeforeCancel = s3.steadyElapsedSeconds();
		d.stream(t, t + MIX_NANOS, t + 500_000_000L, FRAMES_PER_WRITE, AudioDiagnostics.CANCELLED, 1.0f, 1.0f);
		ClockDriftSnapshot sCancel = d.driftSnapshot();
		check(sCancel.postWarmupDiscontinuities() == 3L && sCancel.windowDiscontinuities() == 3L,
				"CANCELLED must not increment discontinuity counts: " + sCancel);
		near(sCancel.steadyElapsedSeconds(), elapsedBeforeCancel, 1e-12,
				"CANCELLED must not distort steadyElapsedSeconds");

		// Advance window: returned snapshot reports 3 windowDiscontinuities, next clean window resets to 0
		ClockDriftSnapshot consumed = d.consumeIntervalDrift();
		check(consumed.postWarmupDiscontinuities() == 3L && consumed.windowDiscontinuities() == 3L,
				"consumed interval must report all 3 discontinuities");

		// Subsequent clean 1.0s 0 ppm window recovers clean window slope while cumulative counter stays 3
		t = feedSteadyStream(d, t, 100, 0.0, 1.0f, 1.0f);
		ClockDriftSnapshot cleanWin = d.driftSnapshot();
		check(cleanWin.postWarmupDiscontinuities() == 3L, "cumulative postWarmupDiscontinuities stays 3");
		check(cleanWin.windowDiscontinuities() == 0L, "clean window has windowDiscontinuities=0");
		near(cleanWin.windowDriftPpm(), 0.0, 1e-3, "clean window after discontinuities reports accurate 0 ppm");

		// close() ignores any further writes
		d.close();
		d.stream(t, t + MIX_NANOS, t + NOMINAL_WRITE_NANOS, FRAMES_PER_WRITE, AudioDiagnostics.FAILED, 1.0f, 1.0f);
		d.stream(t + NOMINAL_WRITE_NANOS, t + NOMINAL_WRITE_NANOS + MIX_NANOS, t + 2 * NOMINAL_WRITE_NANOS,
				FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
		check(d.driftSnapshot().equals(cleanWin), "observations after close() must be ignored");
	}

	private static void testPitchAndStretchDoNotDistortSubmissionClockDrift() {
		AudioDiagnostics baseline = new AudioDiagnostics("baseline-1x", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);
		AudioDiagnostics varied = new AudioDiagnostics("varied-pitch-stretch", SAMPLE_RATE, FRAMES_PER_WRITE, 5000);

		float[] pitches = { 0.5f, 2.0f, 0.5f, 2.0f };
		float[] stretches = { 0.75f, 1.5f, 1.5f, 0.75f };

		// Warmup with +25ms startup prefill while varying pitch/stretch on varied instance
		long startNanos = 50_000_000_000L;
		long warmupWallTotal = 1_000_000_000L - 25_000_000L;
		long prevWall = startNanos;
		for (int i = 1; i <= 100; i++) {
			long nextWall = startNanos + Math.round(i * (warmupWallTotal / 100.0));
			long mixEnd = Math.min(nextWall, prevWall + MIX_NANOS);
			baseline.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			varied.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED,
					pitches[i % pitches.length], stretches[i % stretches.length]);
			prevWall = nextWall;
		}

		// Window 1: 5.0s at 0 ppm under alternating pitch (0.5/2.0) and stretch (0.75/1.5)
		long win1Start = prevWall;
		for (int i = 1; i <= 500; i++) {
			long nextWall = win1Start + i * NOMINAL_WRITE_NANOS;
			long mixEnd = prevWall + MIX_NANOS;
			baseline.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			varied.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED,
					pitches[i % pitches.length], stretches[i % stretches.length]);
			prevWall = nextWall;
		}

		ClockDriftSnapshot b1 = baseline.consumeIntervalDrift();
		ClockDriftSnapshot v1 = varied.consumeIntervalDrift();
		check(v1.equals(b1), "pitch/stretch changes distorted 0 ppm drift metrics: varied=" + v1 + " baseline=" + b1);
		near(v1.steadyDriftPpm(), 0.0, 1e-3, "0 ppm steadyDriftPpm invariant under pitch/stretch");
		near(v1.startupOffsetMs(), 25.0, 1e-6, "startupOffsetMs invariant under pitch/stretch");

		// Window 2: 5.0s at +100 ppm under pitch=2.0, stretch=1.5 then pitch=0.5, stretch=0.75
		long win2Start = prevWall;
		double scale = 1.0 + 100.0e-6;
		for (int i = 1; i <= 500; i++) {
			long nextWall = win2Start + Math.round(i * (NOMINAL_WRITE_NANOS / scale));
			long mixEnd = prevWall + MIX_NANOS;
			float p = i <= 250 ? 2.0f : 0.5f;
			float st = i <= 250 ? 1.5f : 0.75f;
			baseline.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, 1.0f, 1.0f);
			varied.stream(prevWall, mixEnd, nextWall, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, p, st);
			prevWall = nextWall;
		}

		ClockDriftSnapshot b2 = baseline.driftSnapshot();
		ClockDriftSnapshot v2 = varied.driftSnapshot();
		check(v2.equals(b2), "pitch/stretch changes distorted +100 ppm drift metrics: varied=" + v2 + " baseline=" + b2);
		near(v2.windowDriftPpm(), +100.0, 0.05, "+100 ppm windowDriftPpm invariant under pitch/stretch");
		check(varied.snapshot().lastPitch() == 0.5f && varied.snapshot().lastStretch() == 0.75f,
				"Snapshot must still record lastPitch/lastStretch");
	}

	/**
	 * Feeds 100 writes (1.000s of 48kHz audio) whose total wall duration is (1000ms - startupOffsetMs),
	 * anchoring warmup at exact startupOffsetMs and returning the anchor wall timestamp in nanos.
	 */
	private static long feedWarmupWithStartupOffset(
			AudioDiagnostics d, long startNanos, double startupOffsetMs, float pitch, float stretch) {
		long warmupWallTotal = Math.round((1000.0 - startupOffsetMs) * 1_000_000.0);
		long prev = startNanos;
		for (int i = 1; i <= 100; i++) {
			long next = startNanos + Math.round(i * (warmupWallTotal / 100.0));
			long mixEnd = Math.min(next, prev + MIX_NANOS);
			d.stream(prev, mixEnd, next, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, pitch, stretch);
			prev = next;
		}
		return prev;
	}

	/**
	 * Feeds {@code writes} steady RETURNED writes of 480 frames (10ms audio each) whose wall-clock
	 * progression produces exact {@code driftPpm} = (submitted - elapsed) / elapsed * 1e6.
	 */
	private static long feedSteadyStream(
			AudioDiagnostics d, long startNanos, int writes, double driftPpm, float pitch, float stretch) {
		double rateRatio = 1.0 + driftPpm * 1e-6;
		long prev = startNanos;
		for (int i = 1; i <= writes; i++) {
			long next = startNanos + Math.round(i * (NOMINAL_WRITE_NANOS / rateRatio));
			long mixEnd = Math.min(next, prev + MIX_NANOS);
			d.stream(prev, mixEnd, next, FRAMES_PER_WRITE, AudioDiagnostics.RETURNED, pitch, stretch);
			prev = next;
		}
		return prev;
	}

	private static void near(double actual, double expected, double tol, String msg) {
		if (!Double.isFinite(actual) || Math.abs(actual - expected) > tol) {
			throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual + " tol=" + tol);
		}
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError(msg);
		}
	}
}
