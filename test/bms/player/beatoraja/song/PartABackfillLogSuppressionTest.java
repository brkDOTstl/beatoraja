package bms.player.beatoraja.song;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Filter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.model.BMSDecoder;
import bms.model.BMSModel;

/**
 * Verifies Part A Track 2 background resource-check log suppression in SQLiteSongDatabaseAccessor:
 * - Noisy BMS triggering BOTH inline BMSDecoder Logger.warning() and ChartDecoder DecodeLog printLog()
 *   emits 0 INFO/WARNING logs through decodeChart() and checkUncheckedResources();
 * - ThreadLocal scope leaves concurrent threads on Logger.getGlobal() preserving 100% of INFO/WARNING logs;
 * - Pre-existing custom Filter on Logger.getGlobal() remains delegated;
 * - SEVERE logs on decode failure are NOT suppressed.
 */
public final class PartABackfillLogSuppressionTest {

	// Deliberately noisy BMS: triggers BOTH inline BMSDecoder Logger.getGlobal().warning(...)
	// (malformed numeric/header values & unknown channel data) AND ChartDecoder DecodeLog printLog()
	// (#PLAYER 1 with 2P notes, #ENDIF without #IF, odd-length data, etc.).
	private static final String NOISY_BMS = """
			#PLAYER 1
			#TITLE Noisy Backfill Chart
			#ARTIST Test
			#BPM 120
			#BPM01 not_a_number
			#STOP01 bad_stop
			#TOTAL bad_total
			#PLAYLEVEL bad_level
			#RANK bad_rank
			#LNOBJ ZZ
			#ENDIF
			#WAV01 kick.wav
			#WAV01 duplicate.wav
			#00111:01
			#00121:01
			#00111:010
			#00202:bad_scale
			#00211:01
			""";

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("parta-backfill-logs-");
		Logger global = Logger.getGlobal();
		Filter originalFilter = global.getFilter();
		Level originalLevel = global.getLevel();
		boolean originalUseParentHandlers = global.getUseParentHandlers();
		List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());
		Handler handler = new Handler() {
			@Override public void publish(LogRecord record) {
				if (record != null) records.add(record);
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
		global.setUseParentHandlers(false);
		global.addHandler(handler);
		try {
			Path noisyBms = root.resolve("noisy.bms");
			Files.writeString(noisyBms, NOISY_BMS, StandardCharsets.UTF_8);

			verifyRawDecoderIsNoisy(noisyBms, records);
			verifyDecodeChartSuppressesAndDelegatesCustomFilter(noisyBms, global, records);
			verifyConcurrentThreadsPreserve100PercentLogs(noisyBms, global, records);
			verifyCheckUncheckedResourcesQuietAndAccurate(Files.createDirectory(root.resolve("db")), records);
			verifySevereDecodeErrorNotSuppressed(root.resolve("missing_dir_chart.bms"), records);
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(originalUseParentHandlers);
			global.setFilter(originalFilter);
			global.setLevel(originalLevel);
			deleteRecursively(root);
		}
		System.out.println("PartABackfillLogSuppressionTest passed");
	}

	private static void verifyRawDecoderIsNoisy(Path noisyBms, List<LogRecord> records) {
		records.clear();
		BMSModel raw = new BMSDecoder(BMSModel.LNTYPE_LONGNOTE).decode(noisyBms);
		check(raw != null, "raw BMSDecoder must decode noisy BMS");
		long warnings = countLevel(records, Level.WARNING);
		long infos = countLevel(records, Level.INFO);
		check(warnings > 0 && (warnings + infos) >= 2,
				"test precondition failed: noisy BMS must trigger raw BMSDecoder warnings/DecodeLog (warnings="
						+ warnings + ", infos=" + infos + ")");
	}

	private static void verifyDecodeChartSuppressesAndDelegatesCustomFilter(
			Path noisyBms, Logger global, List<LogRecord> records) {
		AtomicInteger customFilterCalls = new AtomicInteger();
		Filter customFilter = record -> {
			customFilterCalls.incrementAndGet();
			return record == null || record.getMessage() == null || !record.getMessage().contains("CUSTOM_BLOCKED");
		};
		global.setFilter(customFilter);
		records.clear();

		BMSModel model = SQLiteSongDatabaseAccessor.decodeChart(noisyBms, noisyBms.toString());
		check(model != null, "decodeChart must still decode noisy BMS cleanly");
		long decodeWarningsOrInfos = records.stream()
				.filter(r -> r.getLevel().intValue() >= Level.INFO.intValue()
						&& r.getLevel().intValue() <= Level.WARNING.intValue())
				.count();
		check(decodeWarningsOrInfos == 0L,
				"decodeChart must emit 0 INFO/WARNING logs for noisy BMS, got " + decodeWarningsOrInfos
						+ ": " + summarize(records));

		// Immediately after decodeChart returns, ThreadLocal suppression must be cleared AND custom filter still active!
		records.clear();
		int callsBefore = customFilterCalls.get();
		global.info("CUSTOM_BLOCKED_after_decode");
		global.warning("CUSTOM_ALLOWED_warning");
		global.info("CUSTOM_ALLOWED_info");
		check(customFilterCalls.get() >= callsBefore + 3, "pre-existing custom Filter must be delegated");
		check(records.stream().noneMatch(r -> "CUSTOM_BLOCKED_after_decode".equals(r.getMessage())),
				"custom Filter must continue blocking CUSTOM_BLOCKED messages");
		check(records.stream().anyMatch(r -> "CUSTOM_ALLOWED_warning".equals(r.getMessage()))
				&& records.stream().anyMatch(r -> "CUSTOM_ALLOWED_info".equals(r.getMessage())),
				"same thread must resume logging INFO/WARNING once decodeChart exits");
	}

	private static void verifyConcurrentThreadsPreserve100PercentLogs(
			Path noisyBms, Logger global, List<LogRecord> records) throws Exception {
		Filter customFilter = record -> record == null || record.getMessage() == null
				|| !record.getMessage().contains("CUSTOM_BLOCKED");
		global.setFilter(customFilter);
		records.clear();

		final int infoCount = 1500;
		final int warnCount = 1500;
		final int blockedCount = 200;
		CountDownLatch bothReady = new CountDownLatch(2);
		CountDownLatch decodeDone = new CountDownLatch(1);
		AtomicReference<Throwable> err = new AtomicReference<>();

		Thread decodeThread = new Thread(() -> {
			bothReady.countDown();
			try {
				bothReady.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < 60; i++) {
					BMSModel m = SQLiteSongDatabaseAccessor.decodeChart(noisyBms, noisyBms.toString());
					if (m == null) {
						throw new AssertionError("decodeChart returned null on iteration " + i);
					}
				}
			} catch (Throwable t) {
				err.compareAndSet(null, t);
			} finally {
				decodeDone.countDown();
			}
		}, "backfill-decode-worker");

		Thread audioDiagThread = new Thread(() -> {
			bothReady.countDown();
			try {
				bothReady.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < infoCount; i++) {
					global.info("CONCURRENT_INFO_" + i);
				}
				for (int i = 0; i < warnCount; i++) {
					global.warning("CONCURRENT_WARN_" + i);
				}
				for (int i = 0; i < blockedCount; i++) {
					global.warning("CUSTOM_BLOCKED_" + i);
				}
			} catch (Throwable t) {
				err.compareAndSet(null, t);
			}
		}, "concurrent-logger-worker");

		decodeThread.start();
		audioDiagThread.start();
		check(decodeDone.await(15, TimeUnit.SECONDS), "decode worker finished");
		audioDiagThread.join(15_000);
		decodeThread.join(5_000);
		check(err.get() == null, "concurrent worker failed: " + err.get());

		long keptInfo = 0L;
		long keptWarn = 0L;
		long leakedBlocked = 0L;
		long leakedDecoder = 0L;
		synchronized (records) {
			for (LogRecord r : records) {
				String msg = r.getMessage() != null ? r.getMessage() : "";
				if (msg.startsWith("CONCURRENT_INFO_")) {
					keptInfo++;
				} else if (msg.startsWith("CONCURRENT_WARN_")) {
					keptWarn++;
				} else if (msg.startsWith("CUSTOM_BLOCKED_")) {
					leakedBlocked++;
				} else if (r.getLevel().intValue() >= Level.INFO.intValue()
						&& r.getLevel().intValue() <= Level.WARNING.intValue()) {
					leakedDecoder++;
				}
			}
		}
		check(keptInfo == infoCount, "concurrent INFO logs lost: expected " + infoCount + ", got " + keptInfo);
		check(keptWarn == warnCount, "concurrent WARNING logs lost: expected " + warnCount + ", got " + keptWarn);
		check(leakedBlocked == 0L, "custom Filter delegation broken under concurrency: leaked=" + leakedBlocked);
		check(leakedDecoder == 0L, "noisy BMS warnings leaked during concurrent backfill: leaked=" + leakedDecoder);
	}

	private static void verifyCheckUncheckedResourcesQuietAndAccurate(Path dir, List<LogRecord> records) throws Exception {
		Path songs = Files.createDirectory(dir.resolve("songs"));
		Path songDir = Files.createDirectory(songs.resolve("noisy_pack"));
		Path chart1 = songDir.resolve("chart1.bms");
		Path chart2 = songDir.resolve("chart2.bms");
		Files.writeString(chart1, NOISY_BMS, StandardCharsets.UTF_8);
		Files.writeString(chart2, NOISY_BMS + "#00311:01\n", StandardCharsets.UTF_8);
		// Intentionally omit kick.wav so resource check marks missing sound

		Path dbPath = dir.resolve("songdata.db");
		String[] roots = { songs.toString() };
		try (SQLiteSongDatabaseAccessor db = new SQLiteSongDatabaseAccessor(
				dbPath.toString(), roots, null, SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, false)) {
			db.updateSongDatas(null, roots, true, null);

			// Reset resource-checked flag in DB to force checkUncheckedResources() to backfill both noisy charts
			try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
					var stmt = conn.createStatement()) {
				stmt.executeUpdate("UPDATE song SET content = content & ~" + SQLiteSongDatabaseAccessor.RESOURCE_CONTENT_MASK);
			}
			check(db.getResourceUncheckedPaths(10).size() == 2, "expected 2 unchecked charts before backfill");

			records.clear();
			int checked = db.checkUncheckedResources(10);
			check(checked == 2, "checkUncheckedResources must process both noisy charts, got " + checked);

			long warningOrInfoCount = records.stream()
					.filter(r -> r.getLevel().intValue() >= Level.INFO.intValue()
							&& r.getLevel().intValue() <= Level.WARNING.intValue())
					.count();
			check(warningOrInfoCount == 0L,
					"checkUncheckedResources emitted unexpected INFO/WARNING logs: " + summarize(records));
			check(db.getResourceUncheckedPaths(10).isEmpty(), "both charts marked checked after backfill");
			check(db.countMissingResourceSongs() == 2, "both noisy charts still accurately detected missing WAV");
		}
	}

	private static void verifySevereDecodeErrorNotSuppressed(Path missingPath, List<LogRecord> records) {
		records.clear();
		BMSModel model = SQLiteSongDatabaseAccessor.decodeChart(missingPath, missingPath.toString());
		check(model == null, "missing chart path returns null");
		long severeCount = countLevel(records, Level.SEVERE);
		check(severeCount >= 1L,
				"SEVERE decode errors must NOT be suppressed by DecoderWarningFilter, got severeCount=" + severeCount);
	}

	private static long countLevel(List<LogRecord> records, Level level) {
		synchronized (records) {
			return records.stream().filter(r -> level.equals(r.getLevel())).count();
		}
	}

	private static String summarize(List<LogRecord> records) {
		List<String> out = new ArrayList<>();
		synchronized (records) {
			for (int i = 0; i < Math.min(records.size(), 10); i++) {
				LogRecord r = records.get(i);
				out.add(r.getLevel() + ":" + r.getMessage());
			}
		}
		return out.toString();
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		}
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
	}
}
