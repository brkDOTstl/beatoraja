package bms.player.beatoraja.select;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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
import bms.model.BMSONDecoder;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.ChartSource;
import bms.model.Mode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.song.QuietChartDecoders;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;

/**
 * Verifies shared QuietChartDecoders and PrimaryScoreDataCache quiet preview decoding:
 * 1) Case-insensitive extension dispatch (.bms/.bme/.bml/.pms/.bmson vs unsupported/null);
 * 2) Reentrant decodeQuietly() and pre-existing custom Filter delegation + SEVERE pass-through;
 * 3) Noisy #RANDOM BMS through PrimaryScoreDataCache.readScoreDatas() emits 0 INFO/WARNING logs,
 *    preserves #RANDOM ChartScoringPlan & scoringMode, shares the exact single Filter instance
 *    with SQLiteSongDatabaseAccessor, preserves 100% of concurrent thread logs, and leaves real
 *    gameplay ChartDecoder.getDecoder(...).decode(...) unsuppressed.
 */
public final class QuietChartDecodersAndScoreCacheTest {

	// Noisy #RANDOM chart: triggers BOTH inline BMSDecoder Logger.warning (#TOTAL/#RANK bad)
	// AND ChartDecoder DecodeLog printLog (#BPM01, #ENDIF, #PLAYER 1 + 2P note), while containing
	// #RANDOM + an undefined LN branch so PrimaryScoreDataCache.needsPlannedMode() decodes it.
	private static final String NOISY_RANDOM_BMS = """
			#PLAYER 1
			#TITLE Noisy Random Chart
			#ARTIST Test
			#BPM 120
			#BPM01 bad_bpm
			#TOTAL bad_total
			#RANK bad_rank
			#ENDIF
			#WAV01 tap.wav
			#RANDOM 2
			#IF 1
			#00151:0101
			#00121:01
			#ENDIF
			#IF 2
			#00151:0101
			#00111:01
			#00121:01
			#ENDIF
			#ENDRANDOM
			#00211:01
			""";

	public static void main(String[] args) throws Exception {
		verifyExtensionDispatch();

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

		Path root = Files.createTempDirectory("quiet-decoders-cache-");
		try {
			verifyReentrantDecodeQuietlyAndCustomFilterDelegation(global, records);
			verifyPrimaryScoreDataCacheQuietRandomSharedFilterAndGameplayParity(root, global, records);
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(originalUseParentHandlers);
			global.setFilter(originalFilter);
			global.setLevel(originalLevel);
			deleteBestEffort(root);
		}
		System.out.println("QuietChartDecodersAndScoreCacheTest passed");
	}

	private static void verifyExtensionDispatch() {
		for (String name : List.of("a.bms", "A.BMS", "b.bme", "B.BME", "c.bml", "C.BML", "d.pms", "D.PMS")) {
			ChartDecoder byStr = QuietChartDecoders.getDecoder(name);
			ChartDecoder byPath = QuietChartDecoders.getDecoder(Path.of(name));
			ChartDecoder bySrc = QuietChartDecoders.getDecoder(dummySource(name));
			check(byStr instanceof BMSDecoder && byStr.getClass() != BMSDecoder.class,
					"expected QuietBMSDecoder for " + name);
			check(byPath instanceof BMSDecoder && byPath.getClass() != BMSDecoder.class,
					"expected QuietBMSDecoder(Path) for " + name);
			check(bySrc instanceof BMSDecoder && bySrc.getClass() != BMSDecoder.class,
					"expected QuietBMSDecoder(ChartSource) for " + name);
		}
		for (String name : List.of("song.bmson", "SONG.BMSON")) {
			ChartDecoder byStr = QuietChartDecoders.getDecoder(name);
			ChartDecoder byPath = QuietChartDecoders.getDecoder(Path.of(name));
			ChartDecoder bySrc = QuietChartDecoders.getDecoder(dummySource(name));
			check(byStr instanceof BMSONDecoder && byStr.getClass() != BMSONDecoder.class,
					"expected QuietBMSONDecoder for " + name);
			check(byPath instanceof BMSONDecoder && byPath.getClass() != BMSONDecoder.class,
					"expected QuietBMSONDecoder(Path) for " + name);
			check(bySrc instanceof BMSONDecoder && bySrc.getClass() != BMSONDecoder.class,
					"expected QuietBMSONDecoder(ChartSource) for " + name);
		}
		for (String bad : List.of("readme.txt", "audio.wav", "noext", "")) {
			check(QuietChartDecoders.getDecoder(bad) == null, "unsupported extension must return null: " + bad);
			check(QuietChartDecoders.getDecoder(Path.of(bad.isEmpty() ? "empty" : bad)) == null,
					"unsupported Path must return null: " + bad);
			check(QuietChartDecoders.getDecoder(dummySource(bad)) == null,
					"unsupported ChartSource must return null: " + bad);
		}
		check(QuietChartDecoders.getDecoder((String) null) == null, "null String -> null");
		check(QuietChartDecoders.getDecoder((Path) null) == null, "null Path -> null");
		check(QuietChartDecoders.getDecoder((ChartSource) null) == null, "null ChartSource -> null");
	}

	private static void verifyReentrantDecodeQuietlyAndCustomFilterDelegation(
			Logger global, List<LogRecord> records) {
		AtomicInteger customFilterCalls = new AtomicInteger();
		Filter custom = record -> {
			customFilterCalls.incrementAndGet();
			return record == null || record.getMessage() == null || !record.getMessage().contains("CUSTOM_DROP");
		};
		global.setFilter(custom);
		records.clear();

		String result = QuietChartDecoders.decodeQuietly(() -> {
			global.info("OUTER_SUPPRESSED_INFO");
			global.warning("OUTER_SUPPRESSED_WARN");
			String inner = QuietChartDecoders.decodeQuietly(() -> {
				global.info("INNER_SUPPRESSED_INFO");
				global.warning("INNER_SUPPRESSED_WARN");
				global.severe("INNER_SEVERE_ALLOWED");
				return "inner-ok";
			});
			// Still inside outer decodeQuietly: suppression MUST remain active after inner exits!
			global.info("POST_INNER_STILL_SUPPRESSED_INFO");
			global.warning("POST_INNER_STILL_SUPPRESSED_WARN");
			return inner + "+outer-ok";
		});
		check("inner-ok+outer-ok".equals(result), "reentrant return value mismatch: " + result);
		check(countBetween(records, Level.INFO, Level.WARNING) == 0L,
				"reentrant decodeQuietly must suppress all INFO/WARNING across nested scopes: " + summarize(records));
		check(records.stream().anyMatch(r -> Level.SEVERE.equals(r.getLevel())
				&& "INNER_SEVERE_ALLOWED".equals(r.getMessage())),
				"SEVERE inside decodeQuietly must NOT be suppressed");

		// After outer decodeQuietly exits, logging resumes AND custom Filter remains delegated!
		records.clear();
		int callsBefore = customFilterCalls.get();
		global.warning("CUSTOM_DROP_after");
		global.warning("CUSTOM_KEEP_warn");
		global.info("CUSTOM_KEEP_info");
		check(customFilterCalls.get() >= callsBefore + 3, "custom Filter must remain delegated");
		check(records.stream().noneMatch(r -> "CUSTOM_DROP_after".equals(r.getMessage())),
				"custom Filter must continue dropping CUSTOM_DROP");
		check(records.stream().anyMatch(r -> "CUSTOM_KEEP_warn".equals(r.getMessage()))
				&& records.stream().anyMatch(r -> "CUSTOM_KEEP_info".equals(r.getMessage())),
				"same thread must resume logging after decodeQuietly finishes");
	}

	private static void verifyPrimaryScoreDataCacheQuietRandomSharedFilterAndGameplayParity(
			Path root, Logger global, List<LogRecord> records) throws Exception {
		Path songsDir = Files.createDirectory(root.resolve("songs"));
		Path packDir = Files.createDirectory(songsDir.resolve("pack"));
		Path chartFile = packDir.resolve("noisy_random.bme");
		Files.writeString(chartFile, NOISY_RANDOM_BMS, StandardCharsets.UTF_8);

		// 1) Precondition: raw gameplay ChartDecoder emits warnings/DecodeLog on this noisy #RANDOM chart
		records.clear();
		BMSModel rawModel = ChartDecoder.getDecoder(chartFile).decode(new ChartInformation(chartFile, 0, null));
		check(rawModel != null, "raw gameplay decode must succeed");
		long rawNoisyCount = countBetween(records, Level.INFO, Level.WARNING);
		check(rawNoisyCount >= 3L,
				"test precondition failed: noisy #RANDOM chart must emit >=3 raw warnings/DecodeLog, got " + rawNoisyCount);

		// 2) Set up PlayDataAccessor + PrimaryScoreDataCache with a known score on mode=1 (CN)
		SongData song = new SongData(rawModel, false);
		check(song.hasRandomSequence(), "noisy chart must have hasRandomSequence()==true so PrimaryScoreDataCache decodes it");
		Path playerDir = Files.createDirectories(root.resolve("player").resolve("test"));
		Config config = new Config();
		config.setPlayerpath(root.resolve("player").toString());
		config.setPlayername("test");
		PlayDataAccessor data = new PlayDataAccessor(config);

		ScoreData seeded = new ScoreData(Mode.BEAT_7K);
		seeded.setSha256(rawModel.getSHA256());
		seeded.setNotes(3);
		seeded.setPassnotes(3);
		seeded.setEpg(2);
		seeded.setEgr(1);
		seeded.setClear(ClearType.Normal.id);
		// Store under mode=1 (CN) since chart has undefined LN in both #RANDOM branches
		data.writeScoreData(seeded, rawModel, 1, true);

		PlayerConfig playerConfig = new PlayerConfig();
		playerConfig.setGauge(AbstractGrooveGauge.NORMAL);
		playerConfig.setLnmode(1);
		PrimaryScoreDataCache cache = new PrimaryScoreDataCache(data, playerConfig);

		// 3) PrimaryScoreDataCache.readScoreDatas & scoringMode must emit 0 INFO/WARNING logs
		//    and preserve #RANDOM ChartScoringPlan & scoringMode!
		records.clear();
		List<ScoreData> collected = new ArrayList<>();
		cache.readScoreDatas((s, sc) -> collected.add(sc), new SongData[] { song }, 1);
		int computedMode = cache.scoringMode(song, 1);
		long cacheNoisyCount = countBetween(records, Level.INFO, Level.WARNING);
		check(cacheNoisyCount == 0L,
				"PrimaryScoreDataCache.readScoreDatas must emit 0 INFO/WARNING logs, got " + cacheNoisyCount
						+ ": " + summarize(records));
		check(computedMode == 1, "expected scoringMode==1 for undefined-LN #RANDOM chart, got " + computedMode);
		check(collected.size() == 1 && collected.get(0) != null && collected.get(0).getExscore() == 5,
				"PrimaryScoreDataCache.readScoreDatas must still resolve mode=1 score (EX=5): " + collected);
		// Verify ChartScoringPlan recorded the #RANDOM roll deterministically and scoringInfo matches that exact branch
		BMSModel plannedReplay = QuietChartDecoders.decodeQuietly(() ->
				playerConfig.getChartScoringPlan(song.getSha256())
						.decode(QuietChartDecoders.getDecoder(chartFile), new ChartInformation(chartFile, 1, null)));
		check(plannedReplay != null && plannedReplay.getRandom() != null && plannedReplay.getRandom().length == 1,
				"PrimaryScoreDataCache must preserve #RANDOM branch selection in ChartScoringPlan");
		var scoringInfo = cache.scoringInfo(song, 1);
		check(scoringInfo != null && scoringInfo.notes() == plannedReplay.getTotalNotes(),
				"PrimaryScoreDataCache.scoringInfo must match exact #RANDOM branch notes: info="
						+ scoringInfo + " replayNotes=" + plannedReplay.getTotalNotes());

		// Capture installed Filter instance after PrimaryScoreDataCache ran
		Filter filterAfterCache = global.getFilter();
		check(filterAfterCache != null, "QuietChartDecoders must install DecoderWarningFilter on Logger.getGlobal()");

		// 4) Run SQLiteSongDatabaseAccessor.checkUncheckedResources on the same noisy chart:
		//    must emit 0 warnings AND share the EXACT same single Filter instance (no double-wrap!)
		Path songDbPath = root.resolve("songdata.db");
		String[] roots = { songsDir.toString() };
		try (SQLiteSongDatabaseAccessor songDb = new SQLiteSongDatabaseAccessor(
				songDbPath.toString(), roots, null, SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, false)) {
			songDb.updateSongDatas(null, roots, true, null);
			try (var conn = DriverManager.getConnection("jdbc:sqlite:" + songDbPath);
					var stmt = conn.createStatement()) {
				stmt.executeUpdate("UPDATE song SET content = content & ~" + SongData.CONTENT_RESOURCE_CHECKED);
			}
			records.clear();
			int checked = songDb.checkUncheckedResources(10);
			check(checked == 1, "backfill processed noisy #RANDOM chart");
			check(countBetween(records, Level.INFO, Level.WARNING) == 0L,
					"backfill checkUncheckedResources must emit 0 INFO/WARNING logs: " + summarize(records));
			Filter filterAfterBackfill = global.getFilter();
			check(filterAfterBackfill == filterAfterCache,
					"PrimaryScoreDataCache and SQLiteSongDatabaseAccessor must share the exact same single Filter instance");
		}

		// 5) Concurrent thread logging to Logger.getGlobal() keeps 100% of INFO/WARNING records
		//    while PrimaryScoreDataCache repeatedly clears & decodes noisy #RANDOM charts
		records.clear();
		final int concurrentPerLevel = 1000;
		CountDownLatch ready = new CountDownLatch(2);
		AtomicReference<Throwable> err = new AtomicReference<>();
		Thread cacheWorker = new Thread(() -> {
			ready.countDown();
			try {
				ready.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < 40; i++) {
					cache.clear();
					cache.readScoreDatas((s, sc) -> { }, new SongData[] { song }, 1);
				}
			} catch (Throwable t) {
				err.compareAndSet(null, t);
			}
		}, "cache-quiet-worker");

		Thread otherLogger = new Thread(() -> {
			ready.countDown();
			try {
				ready.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < concurrentPerLevel; i++) {
					global.info("OTHER_INFO_" + i);
					global.warning("OTHER_WARN_" + i);
				}
			} catch (Throwable t) {
				err.compareAndSet(null, t);
			}
		}, "other-thread-logger");

		cacheWorker.start();
		otherLogger.start();
		cacheWorker.join(15_000);
		otherLogger.join(15_000);
		check(!cacheWorker.isAlive() && !otherLogger.isAlive(), "concurrent workers finished");
		check(err.get() == null, "concurrent worker error: " + err.get());

		long keptInfo = 0L;
		long keptWarn = 0L;
		long leakedDecoder = 0L;
		synchronized (records) {
			for (LogRecord r : records) {
				String m = r.getMessage() != null ? r.getMessage() : "";
				if (m.startsWith("OTHER_INFO_")) keptInfo++;
				else if (m.startsWith("OTHER_WARN_")) keptWarn++;
				else if (r.getLevel().intValue() >= Level.INFO.intValue()
						&& r.getLevel().intValue() <= Level.WARNING.intValue()) leakedDecoder++;
			}
		}
		check(keptInfo == concurrentPerLevel && keptWarn == concurrentPerLevel,
				"concurrent thread logs lost: info=" + keptInfo + " warn=" + keptWarn);
		check(leakedDecoder == 0L, "decoder warnings leaked during concurrent PrimaryScoreDataCache scan: " + leakedDecoder);

		// 6) Real gameplay decode (ChartDecoder.getDecoder(...).decode(...)) remains UNSUPPRESSED
		records.clear();
		BMSModel gameplayModel = ChartDecoder.getDecoder(chartFile).decode(new ChartInformation(chartFile, 0, null));
		check(gameplayModel != null, "real gameplay decode succeeded");
		long gameplayWarnings = countBetween(records, Level.INFO, Level.WARNING);
		check(gameplayWarnings >= 3L,
				"real gameplay ChartDecoder.getDecoder(...).decode(...) must remain unsuppressed, got " + gameplayWarnings);
	}

	private static ChartSource dummySource(String location) {
		return new ChartSource() {
			@Override public String location() { return location; }
			@Override public InputStream openStream() { return new ByteArrayInputStream(new byte[0]); }
		};
	}

	private static long countBetween(List<LogRecord> records, Level min, Level max) {
		synchronized (records) {
			return records.stream()
					.filter(r -> r.getLevel() != null
							&& r.getLevel().intValue() >= min.intValue()
							&& r.getLevel().intValue() <= max.intValue())
					.count();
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

	private static void deleteBestEffort(Path root) {
		if (!Files.exists(root)) return;
		try (var paths = Files.walk(root)) {
			for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
				try {
					Files.deleteIfExists(p);
				} catch (Exception ignored) {
				}
			}
		} catch (Exception ignored) {
		}
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
	}
}
