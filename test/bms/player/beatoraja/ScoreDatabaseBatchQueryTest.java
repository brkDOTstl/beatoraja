package bms.player.beatoraja;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.model.Mode;
import bms.player.beatoraja.song.SongData;

/**
 * Verifies batched ScoreDatabaseAccessor.getScoreDatas() and concise error logging:
 * 1) Exact two-pass ordering (LN first with caller mode, non-LN second with mode=0),
 *    duplicate SongData entries, non-hex & missing hashes -> null, mode isolation, and batchSize=2 parity;
 * 2) Non-hex-only pass skips SQL completely while still delivering null callbacks; null/empty safe no-op;
 * 3) Large-scale 60,000-song query with duplicates succeeds without SQLITE_TOOBIG;
 * 4) summarizeQueryError() strips DbUtils " Query: ... Parameters: [...]" and caps length,
 *    and real error-path logs never dump giant SQL statements.
 */
public final class ScoreDatabaseBatchQueryTest {

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("score-batch-query-test-");
		try {
			verifyTwoPassOrderingDuplicatesNonHexAndBatchParity(root.resolve("two-pass.db"));
			verifyNonHexSkipsSqlAndNullEmptyNoOp(root.resolve("no-table.db"));
			verifyLargeScaleSixtyThousandSongsNoSqliteTooBig(root.resolve("large-60k.db"));
			verifySummarizeQueryErrorAndConciseErrorLog(root.resolve("missing-table.db"));
		} finally {
			deleteBestEffort(root);
		}
		System.out.println("ScoreDatabaseBatchQueryTest passed");
	}

	private static void verifyTwoPassOrderingDuplicatesNonHexAndBatchParity(Path dbPath) throws Exception {
		String hLn1 = hexHash(1);
		String hLn2 = hexHash(2);
		String hLn3 = hexHash(3);
		String hLnMissing = hexHash(4);
		String hStd1 = hexHash(11);
		String hStd2 = hexHash(12);
		String hStd3 = hexHash(13);
		String hStdMissing = hexHash(14);

		try (ScoreDatabaseAccessor db = new ScoreDatabaseAccessor(dbPath.toString())) {
			db.createTable();
			// Seed LN mode=2 scores + wrong-mode distractors (mode=0 on LN hash, mode=2 on non-LN hash)
			db.setScoreData(new ScoreData[] {
					makeScore(hLn1, 2, 100),
					makeScore(hLn1, 0, 999), // distractor: wrong mode for LN pass
					makeScore(hLn2, 2, 200),
					makeScore(hLn3, 2, 300),
					makeScore(hStd1, 0, 400),
					makeScore(hStd1, 2, 888), // distractor: wrong mode for non-LN pass
					makeScore(hStd2, 0, 500),
					makeScore(hStd3, 0, 600)
			});

			SongData std1A = makeSong("std1A", hStd1, false);
			SongData ln1A = makeSong("ln1A", hLn1, true);
			SongData stdNonHex = makeSong("stdNonHex", "not-hex-std", false);
			SongData lnMissing = makeSong("lnMissing", hLnMissing, true);
			SongData ln2 = makeSong("ln2", hLn2, true);
			SongData std2 = makeSong("std2", hStd2, false);
			SongData ln1Dup = makeSong("ln1Dup", hLn1, true);
			SongData std1Dup = makeSong("std1Dup", hStd1, false);
			SongData lnNonHex = makeSong("lnNonHex", "'; DROP TABLE score; --", true);
			SongData ln3 = makeSong("ln3", hLn3, true);
			SongData std3 = makeSong("std3", hStd3, false);
			SongData stdMissing = makeSong("stdMissing", hStdMissing, false);

			SongData[] songs = {
					std1A, ln1A, stdNonHex, lnMissing, ln2, std2,
					ln1Dup, std1Dup, lnNonHex, ln3, std3, stdMissing, null
			};

			List<String> expected = List.of(
					// Pass 1: hasUndefinedLongNote() == true (mode=2), in exact input order
					"ln1A:100",
					"lnMissing:null",
					"ln2:200",
					"ln1Dup:100",
					"lnNonHex:null",
					"ln3:300",
					// Pass 2: hasUndefinedLongNote() == false (mode=0), in exact input order
					"std1A:400",
					"stdNonHex:null",
					"std2:500",
					"std1Dup:400",
					"std3:600",
					"stdMissing:null"
			);

			for (int batchSize : new int[] { 1, 2, ScoreDatabaseAccessor.SCORE_QUERY_BATCH_SIZE }) {
				List<String> observed = new ArrayList<>();
				db.getScoreDatas((song, score) -> observed.add(
						song.getTitle() + ":" + (score != null ? score.getExscore() : "null")),
						songs, 2, batchSize);
				check(observed.equals(expected),
						"batchSize=" + batchSize + " mismatch:\n  expected=" + expected + "\n  observed=" + observed);
			}
		}
	}

	private static void verifyNonHexSkipsSqlAndNullEmptyNoOp(Path dbPath) throws Exception {
		List<LogRecord> logs = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logs);
		Logger global = Logger.getGlobal();
		boolean prevParent = global.getUseParentHandlers();
		global.setUseParentHandlers(false);
		global.addHandler(handler);
		// Intentionally do NOT call createTable(): if SQL executed at all, SQLite would throw "no such table: score"!
		try (ScoreDatabaseAccessor db = new ScoreDatabaseAccessor(dbPath.toString())) {
			AtomicInteger calls = new AtomicInteger();
			db.getScoreDatas((s, sc) -> calls.incrementAndGet(), null, 0);
			db.getScoreDatas((s, sc) -> calls.incrementAndGet(), new SongData[0], 0);
			check(calls.get() == 0, "null/empty songs must be a safe no-op");

			SongData[] nonHexOnly = {
					makeSong("stdBad1", "not-hex", false),
					makeSong("lnBad1", "ZZZZ", true),
					makeSong("lnNull", null, true),
					makeSong("stdEmpty", "", false)
			};
			List<String> observed = new ArrayList<>();
			db.getScoreDatas((s, sc) -> observed.add(s.getTitle() + ":" + sc), nonHexOnly, 2);
			check(observed.equals(List.of("lnBad1:null", "lnNull:null", "stdBad1:null", "stdEmpty:null")),
					"non-hex-only pass must skip SQL and still deliver null callbacks in 2-pass order: " + observed);
			check(logs.stream().noneMatch(r -> r.getLevel().intValue() >= Level.SEVERE.intValue()),
					"non-hex-only pass must not hit SQL or log SEVERE errors: " + logs);
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(prevParent);
		}
	}

	private static void verifyLargeScaleSixtyThousandSongsNoSqliteTooBig(Path dbPath) throws Exception {
		final int totalSongs = 60_000;
		final int distinctPerPass = 12_500; // 25,000 distinct hex hashes across 60,000 SongData rows (with duplicates)
		Map<String, Integer> seededEx = new HashMap<>();
		try (ScoreDatabaseAccessor db = new ScoreDatabaseAccessor(dbPath.toString())) {
			db.createTable();
			List<ScoreData> seedList = new ArrayList<>();
			// Seed targets spanning batch boundaries (0, 499, 500, 501, 6000, 12499) in both passes
			for (int idx : new int[] { 0, 499, 500, 501, 6000, distinctPerPass - 1 }) {
				String lnHash = hexHash(100_000 + idx);
				int lnEx = 1000 + idx;
				seedList.add(makeScore(lnHash, 1, lnEx));
				seededEx.put("LN:" + lnHash, lnEx);

				String stdHash = hexHash(200_000 + idx);
				int stdEx = 20_000 + idx;
				seedList.add(makeScore(stdHash, 0, stdEx));
				seededEx.put("STD:" + stdHash, stdEx);
			}
			db.setScoreData(seedList.toArray(new ScoreData[0]));

			SongData[] songs = new SongData[totalSongs];
			for (int i = 0; i < totalSongs; i++) {
				boolean ln = (i & 1) == 0;
				int slot = (i / 2) % distinctPerPass;
				String hash = hexHash((ln ? 100_000 : 200_000) + slot);
				songs[i] = makeSong("s" + i, hash, ln);
			}

			List<LogRecord> severeLogs = Collections.synchronizedList(new ArrayList<>());
			Handler handler = new Handler() {
				@Override public void publish(LogRecord r) {
					if (r != null && r.getLevel().intValue() >= Level.SEVERE.intValue()) {
						severeLogs.add(r);
					}
				}
				@Override public void flush() {}
				@Override public void close() {}
			};
			Logger global = Logger.getGlobal();
			global.addHandler(handler);
			AtomicInteger callbackCount = new AtomicInteger();
			AtomicInteger matchedCount = new AtomicInteger();
			boolean[] seenNonLn = { false };
			try {
				db.getScoreDatas((song, score) -> {
					callbackCount.incrementAndGet();
					boolean ln = song.hasUndefinedLongNote();
					if (!ln) {
						seenNonLn[0] = true;
					} else {
						check(!seenNonLn[0], "LN pass must complete strictly before non-LN pass");
					}
					String key = (ln ? "LN:" : "STD:") + song.getSha256();
					Integer expectedEx = seededEx.get(key);
					if (expectedEx != null) {
						check(score != null && score.getExscore() == expectedEx,
								"seeded score mismatch for " + key + ": got " + (score != null ? score.getExscore() : "null"));
						matchedCount.incrementAndGet();
					} else {
						check(score == null, "unseeded song must receive null score");
					}
				}, songs, 1);
			} finally {
				global.removeHandler(handler);
			}

			check(severeLogs.isEmpty(), "60k score query must produce 0 SEVERE logs / 0 SQLITE_TOOBIG: " + severeLogs);
			check(callbackCount.get() == totalSongs,
					"expected 60000 callbacks, got " + callbackCount.get());
			check(matchedCount.get() >= seedList.size() * 2,
					"expected seeded scores matched across duplicates, got " + matchedCount.get());
		}
	}

	private static void verifySummarizeQueryErrorAndConciseErrorLog(Path dbPath) throws Exception {
		// 1) Unit checks on summarizeQueryError
		check("unknown error".equals(ScoreDatabaseAccessor.summarizeQueryError(null)), "null error");
		check("IllegalStateException".equals(ScoreDatabaseAccessor.summarizeQueryError(new IllegalStateException("   "))),
				"blank message falls back to class simple name");

		String giantSql = "SELECT * FROM score WHERE sha256 IN (" + "'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',".repeat(5000) + ")";
		SQLException dbUtilsEx = new SQLException(
				"[SQLITE_TOOBIG] String or BLOB exceeds size limit Query: " + giantSql + " Parameters: [h1, h2]");
		String summary = ScoreDatabaseAccessor.summarizeQueryError(dbUtilsEx);
		check("[SQLITE_TOOBIG] String or BLOB exceeds size limit".equals(summary),
				"Query/Parameters tail must be stripped cleanly: " + summary);
		check(!summary.contains("SELECT * FROM") && !summary.contains("Parameters:"),
				"summary must never include raw SQL or Parameters");

		SQLException paramOnly = new SQLException("boom Parameters: [secret1, secret2]");
		check("boom".equals(ScoreDatabaseAccessor.summarizeQueryError(paramOnly)),
				"Parameters-only tail stripped: " + ScoreDatabaseAccessor.summarizeQueryError(paramOnly));

		SQLException longMsg = new SQLException("x".repeat(1000));
		String capped = ScoreDatabaseAccessor.summarizeQueryError(longMsg);
		check(capped.length() == 259 && capped.endsWith("..."),
				"long error must cap at 256 + '...': len=" + capped.length());

		// 2) Live error-path log capture on DB without score table (2000 distinct hashes -> multi-batch failure)
		List<LogRecord> logs = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logs);
		Logger global = Logger.getGlobal();
		boolean prevParent = global.getUseParentHandlers();
		global.setUseParentHandlers(false);
		global.addHandler(handler);
		try (ScoreDatabaseAccessor db = new ScoreDatabaseAccessor(dbPath.toString())) {
			SongData[] songs = new SongData[2000];
			for (int i = 0; i < songs.length; i++) {
				songs[i] = makeSong("err" + i, hexHash(300_000 + i), true);
			}
			db.getScoreDatas((s, sc) -> { }, songs, 2);

			List<String> severeMsgs = logs.stream()
					.filter(r -> Level.SEVERE.equals(r.getLevel()) && r.getMessage() != null)
					.map(LogRecord::getMessage)
					.toList();
			check(severeMsgs.size() == 1, "expected 1 concise SEVERE error log, got " + severeMsgs.size());
			String msg = severeMsgs.get(0);
			check(msg.contains("mode=2, distinctHashes=2000, batchSize=500"),
					"error log must include mode/distinctHashes/batchSize: " + msg);
			check(!msg.contains("SELECT * FROM") && !msg.contains("Parameters:") && msg.length() < 512,
					"error log must NOT dump raw SQL/Parameters: len=" + msg.length() + " msg=" + msg);
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(prevParent);
		}
	}

	private static String hexHash(int id) {
		return String.format("%064x", id);
	}

	private static SongData makeSong(String title, String sha256, boolean hasUndefinedLn) {
		SongData song = new SongData();
		song.setTitle(title);
		song.setSha256(sha256);
		song.setFeature(hasUndefinedLn ? SongData.FEATURE_UNDEFINEDLN : 0);
		return song;
	}

	private static ScoreData makeScore(String sha256, int mode, int exscore) {
		ScoreData score = new ScoreData(Mode.BEAT_7K);
		score.setSha256(sha256);
		score.setMode(mode);
		score.setClear(ClearType.Normal.id);
		score.setNotes(Math.max(1, exscore));
		score.setPassnotes(Math.max(1, exscore));
		score.setEpg(exscore / 2);
		score.setEgr(exscore % 2);
		score.setPlaycount(1);
		score.setDate(1_700_000_000L);
		return score;
	}

	private static Handler captureLogs(List<LogRecord> out) {
		return new Handler() {
			@Override public void publish(LogRecord r) {
				if (r != null) out.add(r);
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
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
