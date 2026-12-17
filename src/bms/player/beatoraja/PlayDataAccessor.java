package bms.player.beatoraja;

import java.nio.charset.StandardCharsets;

import java.io.*;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import static bms.player.beatoraja.ClearType.*;
import static bms.player.beatoraja.CourseData.CourseDataConstraint.*;

import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.ScoreData.SongTrophy;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.ScoreLogDatabaseAccessor.ScoreLog;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.song.SongData;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

/**
 * プレイデータアクセス用クラス
 * 
 * @author exch
 */
public final class PlayDataAccessor implements AutoCloseable {

	// TODO スコアハッシュを付与するかどうかの判定(前のスコアハッシュの正当性を確認できなかった時)
	// TODO BATTLEは別ハッシュで登録したい}			

	/**
	 * プレイヤー名
	 */
	private final String player;
	/**
	 * プレイヤーデータのルートパス
	 */
	private final String playerpath;
	/**
	 * スコアデータベースアクセサ
	 */
	private ScoreDatabaseAccessor scoredb;
	/**
	 * スコアログアクセサ
	 */
	private ScoreLogDatabaseAccessor scorelogdb;
	/**
	 * スコアデータログアクセサ
	 */
	private ScoreDataLogDatabaseAccessor scoredatalogdb;
	private final Map<SecondaryScoringRule, RuleScoreStore> ruleScores = new EnumMap<>(SecondaryScoringRule.class);

	/** Zero-SQL rollback-header snapshot across {@code score.db}, {@code score_lr2.db}, and legacy {@code score-lunaticrave2.db}. */
	public record ScoreHeaderPair(String scoreHeader, String lr2Header, String legacyLr2Header) {}

	/** Contiguous transition chain recorded across local {@link PlayDataAccessor} DB writes since the last consume. */
	public record ScoreWriteChain(ScoreHeaderPair start, ScoreHeaderPair end, boolean broken) {}

	private final Object writeChainLock = new Object();
	private int writeChainDepth;
	private long writeChainSeq;
	private ScoreHeaderPair writeChainStart;
	private ScoreHeaderPair writeChainEnd;
	private boolean writeChainBroken;


	private static final String[] replay = { "", "C", "H" };

	public PlayDataAccessor(Config config) {
		this.player = config.getPlayername();
		this.playerpath = config.getPlayerpath();

		try {
			Class.forName("org.sqlite.JDBC");
			scoredb = new ScoreDatabaseAccessor(playerpath + File.separatorChar + player + File.separatorChar + "score.db");
			scoredb.createTable();
			scorelogdb = new ScoreLogDatabaseAccessor(playerpath + File.separatorChar + player + File.separatorChar + "scorelog.db");
			scoredatalogdb = new ScoreDataLogDatabaseAccessor(playerpath + File.separatorChar + player + File.separatorChar + "scoredatalog.db");
		} catch (ClassNotFoundException e) {
			e.printStackTrace();
		}

	}

	public enum ScoreOutcome { FINISHED, FAILED, INTERRUPTED, INPUT_LOST, ERROR }
	public record ScoreQueryPaths(String score, String scorelog) {}
	public synchronized ScoreQueryPaths scoreQueryPaths(SecondaryScoringRule rule) {
		if (rule != SecondaryScoringRule.BEATORAJA) {
			try { getRuleScores(rule, true); }
			catch (SQLException | ClassNotFoundException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not prepare score query for " + rule.id(), e);
				return null;
			}
		}
		String suffix = rule == SecondaryScoringRule.BEATORAJA ? "" : rule.databaseSuffix();
		var profile = Path.of(playerpath, player);
		return new ScoreQueryPaths(profile.resolve("score" + suffix + ".db").toString(), profile.resolve("scorelog" + suffix + ".db").toString());
	}

	/** Immutable performance metadata, kept separate from aggregated best judgments. */
	public record ScoreMetadata(long avgjudge, long totalDuration, long playtime, int option, long seed, int assist,
			bms.player.beatoraja.input.BMSPlayerInputDevice.Type deviceType,
			bms.player.beatoraja.play.JudgeAlgorithm judgeAlgorithm, BMSPlayerRule rule, String skin, String ghost, Mode playmode, int[] progressMaxima) {
		public ScoreMetadata { progressMaxima = progressMaxima != null ? progressMaxima.clone() : null; }
		@Override public int[] progressMaxima() { return progressMaxima != null ? progressMaxima.clone() : null; }
		public ScoreMetadata(ScoreData score) {
			this(score.getAvgjudge(), score.getTotalDuration(), score.getPlaytime(), score.getOption(), score.getSeed(),
					score.getAssist(), score.getDeviceType(), score.getJudgeAlgorithm(), score.getRule(), score.getSkin(), score.getGhost(), score.getPlaymode(), score.getRuleProgressMaxima());
		}
		void apply(ScoreData score) {
			score.setAvgjudge(avgjudge); score.setTotalDuration(totalDuration); score.setPlaytime(playtime);
			score.setOption(option); score.setSeed(seed); score.setAssist(assist); score.setDeviceType(deviceType);
			score.setJudgeAlgorithm(judgeAlgorithm); score.setRule(rule); score.setSkin(skin); score.setGhost(ghost);
			score.setRuleProgressMaxima(progressMaxima);
		}
	}

	/** One rule's actual judgments, not an aggregate personal best. */
	public record ScoreAttempt(String sha256, int mode, ScoreOutcome outcome, int notes, int passed,
			int combo, int minbp, ClearType clear, int gauge, float gaugeValue, List<Integer> judgeCounts,
			int nativeScore, int nativeMaxScore, ScoreMetadata metadata) {
		public ScoreAttempt(String sha256, int mode, ScoreOutcome outcome, int notes, int passed,
				int combo, int minbp, ClearType clear, int gauge, float gaugeValue, List<Integer> judgeCounts,
				int nativeScore, int nativeMaxScore) {
			this(sha256, mode, outcome, notes, passed, combo, minbp, clear, gauge, gaugeValue, judgeCounts, nativeScore, nativeMaxScore, null);
		}
		public ScoreAttempt withMetadata(ScoreData score) {
			return new ScoreAttempt(sha256, mode, outcome, notes, passed, combo, minbp, ClearType.getClearTypeByID(score.getClear()), gauge, gaugeValue, judgeCounts,
					nativeScore, nativeMaxScore, new ScoreMetadata(score));
		}
		public ScoreAttempt(String sha256, int mode, ScoreOutcome outcome, int notes, int passed,
				int combo, int minbp, ClearType clear, int gauge, float gaugeValue, List<Integer> judgeCounts) {
			this(sha256, mode, outcome, notes, passed, combo, minbp, clear, gauge, gaugeValue, judgeCounts, -1, -1);
		}
		public ScoreAttempt {
			Objects.requireNonNull(outcome);
			Objects.requireNonNull(clear);
			judgeCounts = List.copyOf(judgeCounts);
			if (sha256 == null || sha256.length() != 64 || mode < 0 || mode > 2 || judgeCounts.size() != 12) {
				throw new IllegalArgumentException("Invalid score identity or judgment counts");
			}
		}

		public int exscore() {
			return (judgeCounts.get(0) + judgeCounts.get(1)) * 2 + judgeCounts.get(2) + judgeCounts.get(3);
		}

		public ScoreData toScoreData(Mode playMode) {
			var score = new ScoreData(playMode != null ? playMode : metadata != null ? metadata.playmode() : null);
			if (metadata != null) metadata.apply(score);
			score.setSha256(sha256);
			score.setMode(mode);
			score.setNotes(notes);
			score.setPassnotes(passed);
			score.setCombo(combo);
			score.setMinbp(minbp);
			score.setClear(clear.id);
			score.setGauge(gauge);
			score.setNativeScore(nativeScore);
			score.setNativeMaxScore(nativeMaxScore);
			for (int i = 0; i < 6; i++) {
				score.addJudgeCount(i, true, judgeCounts.get(i * 2));
				score.addJudgeCount(i, false, judgeCounts.get(i * 2 + 1));
			}
			return score;
		}

		boolean canUpdateBest() {
			return outcome == ScoreOutcome.FINISHED || outcome == ScoreOutcome.FAILED;
		}
	}

	/** Releases every pooled SQLite connection so the profile files can be moved or deleted (Windows). Idempotent. */
	@Override
	public synchronized void close() {
		if (scoredb != null) scoredb.close();
		if (scorelogdb != null) scorelogdb.close();
		if (scoredatalogdb != null) scoredatalogdb.close();
		for (var store : ruleScores.values()) store.close();
		ruleScores.clear();
	}

	private synchronized RuleScoreStore getRuleScores(SecondaryScoringRule rule, boolean create) throws SQLException, ClassNotFoundException {
		var store = ruleScores.get(rule);
		if (store != null) return store;
		var profile = Path.of(playerpath, player);
		var legacy = rule == SecondaryScoringRule.LR2 ? profile.resolve("score-lunaticrave2.db") : null;
		String suffix = rule.databaseSuffix();
		if (!create && (legacy == null || !Files.exists(legacy)) && !Files.exists(profile.resolve("score" + suffix + ".db"))) return null;
		store = new RuleScoreStore(profile, suffix);
		if (legacy != null) {
			try {
				store.importLegacyLr2(legacy);
			} catch (SQLException | RuntimeException e) {
				// A rolled-back migration must not leave this store's pooled connections (file locks) behind.
				store.close();
				throw e;
			}
		}
		ruleScores.put(rule, store);
		return store;
	}

	/** Read a local LR2 best without falling back to a beatoraja score. Mode is the effective LN key. */
	public ScoreData readLunaticRave2Best(String sha256, int mode) {
		return readRuleBest(SecondaryScoringRule.LR2, sha256, mode);
	}

	public ScoreData readRuleBest(SecondaryScoringRule rule, String sha256, int mode) {
		try {
			var scores = getRuleScores(rule, false);
			var best = scores == null ? null : scores.readBest(sha256, mode);
			if (best != null) best.setRule(rule.scoreRule());
			return best;
		} catch (SQLException | ClassNotFoundException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local score for " + rule.id(), e);
			return null;
		}
	}

	/**
	 * Batched rule-best lookup matching {@link #readScoreDatas(ScoreDataCollector, SongData[], int)} semantics.
	 * Strictly read-only: never creates {@code score_lr2.db}, {@code scorelog_lr2.db}, or {@code scoredatalog_lr2.db}.
	 */
	public void readRuleBests(SecondaryScoringRule rule, ScoreDataCollector collector, SongData[] songs, int lnmode) {
		if (songs == null || songs.length == 0) {
			return;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			readScoreDatas(collector, songs, lnmode);
			return;
		}
		if (playerpath == null || player == null) {
			emitNullScores(collector, songs);
			return;
		}
		Path profile = Path.of(playerpath, player);
		Path scoreDbPath = profile.resolve("score" + rule.databaseSuffix() + ".db");
		Path legacyPath = rule == SecondaryScoringRule.LR2 ? profile.resolve("score-lunaticrave2.db") : null;
		boolean hasScore = Files.isRegularFile(scoreDbPath);
		boolean hasLegacy = legacyPath != null && Files.isRegularFile(legacyPath);
		if (!hasScore && !hasLegacy) {
			emitNullScores(collector, songs);
			return;
		}
		try {
			RuleScoreStore.readBestsReadOnly(
					hasScore ? scoreDbPath : null,
					hasLegacy ? legacyPath : null,
					collector, songs, lnmode, rule.scoreRule());
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local scores for " + rule.id(), e);
			emitNullScores(collector, songs);
		}
	}

	private static void emitNullScores(ScoreDataCollector collector, SongData[] songs) {
		for (SongData song : songs) {
			if (song != null) {
				collector.collect(song, null);
			}
		}
	}

	/** Returns the player profile directory path, or {@code null} when unset. */
	public Path getPlayerDirectoryPath() {
		return (playerpath != null && player != null) ? Path.of(playerpath, player) : null;
	}

	/**
	 * Computes a strict staleness fingerprint for {@code score.db} ({@code BEATORAJA}) or {@code score_lr2.db}
	 * (plus legacy {@code score-lunaticrave2.db} for {@code LR2}) without ever creating database files.
	 * Returns {@code "absent"} for a missing {@code score_lr2.db} when no legacy LR2 DB or uncheckpointed
	 * {@code -wal} exists, and returns {@code null} when unverifiable (e.g. non-empty sibling {@code -wal},
	 * unreadable DB, or unset player directory).
	 */
	public String getScoreDbFingerprint(SecondaryScoringRule rule) {
		if (playerpath == null || player == null) {
			return null;
		}
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path profile = Path.of(playerpath, player);
		String fileName = effective == SecondaryScoringRule.BEATORAJA ? "score.db" : "score" + effective.databaseSuffix() + ".db";
		Path dbPath = profile.resolve(fileName);
		if (hasNonEmptyWal(dbPath)) {
			return null;
		}
		if (!Files.isRegularFile(dbPath)) {
			if (effective == SecondaryScoringRule.LR2) {
				Path legacy = profile.resolve("score-lunaticrave2.db");
				if (hasNonEmptyWal(legacy)) {
					return null;
				}
				if (Files.isRegularFile(legacy)) {
					String legacyAgg = queryLegacyLr2AggregateReadOnly(legacy);
					if (legacyAgg == null) {
						return null;
					}
					String legacyFp = computeSqliteFingerprint(legacy, legacyAgg);
					return legacyFp != null ? "legacy:" + legacyFp : null;
				}
				return "absent";
			}
			return null;
		}
		String aggregate = queryScoreAggregateReadOnly(dbPath);
		if (aggregate == null) {
			return null;
		}
		String mainFp = computeSqliteFingerprint(dbPath, aggregate);
		if (mainFp == null) {
			return null;
		}
		if (effective == SecondaryScoringRule.LR2) {
			Path legacy = profile.resolve("score-lunaticrave2.db");
			if (hasNonEmptyWal(legacy)) {
				return null;
			}
			if (Files.isRegularFile(legacy)) {
				String legacyAgg = queryLegacyLr2AggregateReadOnly(legacy);
				if (legacyAgg == null) {
					return null;
				}
				String legacyFp = computeSqliteFingerprint(legacy, legacyAgg);
				if (legacyFp == null) {
					return null;
				}
				return mainFp + "|legacy:" + legacyFp;
			}
		}
		return mainFp;
	}

	/**
	 * Zero-SQL 100-byte SQLite rollback-journal header stamp.
	 * Verifies SQLite file-format write/read versions are both {@code 1} (rollback journal, never WAL {@code 2})
	 * so SQLite's spec guarantees {@code changeCounter} increments on every commit, even same-size in-place updates
	 * with frozen {@code mtime}. Returns {@code "absent"} if the file does not exist (and no non-empty {@code -wal}
	 * exists), or {@code null} when unverifiable.
	 */
	public static String readRollbackHeaderStamp(Path dbPath) {
		if (dbPath == null || hasNonEmptyWal(dbPath)) {
			return null;
		}
		if (!Files.isRegularFile(dbPath)) {
			return "absent";
		}
		try {
			long size = Files.size(dbPath);
			byte[] header = new byte[100];
			int total = readFilePrefix(dbPath, header);
			if (total < 44) {
				return null;
			}
			if (header[18] != 1 || header[19] != 1) {
				return null;
			}
			int changeCounter = readBeInt(header, 24);
			int pageCount = readBeInt(header, 28);
			int schemaCookie = readBeInt(header, 40);
			return "rb:" + size + ":" + changeCounter + ":" + pageCount + ":" + schemaCookie;
		} catch (IOException e) {
			return null;
		}
	}

	/**
	 * Zero-SQL quick stamp for SQLite databases (such as {@code songdata.db}) combining file size, mtime,
	 * header counters, and journal-mode version bytes. Returns {@code null} when missing, unreadable, or backed
	 * by a non-empty {@code -wal}.
	 */
	public static String readQuickFileStamp(Path dbPath) {
		if (dbPath == null || hasNonEmptyWal(dbPath) || !Files.isRegularFile(dbPath)) {
			return null;
		}
		try {
			long size = Files.size(dbPath);
			long mtime = Files.getLastModifiedTime(dbPath).toMillis();
			byte[] header = new byte[100];
			int total = readFilePrefix(dbPath, header);
			if (total < 44) {
				return null;
			}
			int changeCounter = readBeInt(header, 24);
			int pageCount = readBeInt(header, 28);
			int schemaCookie = readBeInt(header, 40);
			int writeVer = header[18] & 0xff;
			int readVer = header[19] & 0xff;
			return size + ":" + mtime + ":" + changeCounter + ":" + pageCount + ":" + schemaCookie + ":" + writeVer + ":" + readVer;
		} catch (IOException e) {
			return null;
		}
	}

	/**
	 * Captures zero-SQL rollback-header stamps across {@code score.db} (must exist), {@code score_lr2.db}
	 * ({@code "absent"} allowed), and {@code score-lunaticrave2.db} ({@code "absent"} allowed).
	 * Returns {@code null} when the player directory is unset, {@code score.db} is absent, or any file is unverifiable.
	 */
	public ScoreHeaderPair captureScoreHeaderPair() {
		if (playerpath == null || player == null) {
			return null;
		}
		Path profile = Path.of(playerpath, player);
		String scoreH = readRollbackHeaderStamp(profile.resolve("score.db"));
		if (scoreH == null || "absent".equals(scoreH)) {
			return null;
		}
		String lr2H = readRollbackHeaderStamp(profile.resolve("score" + SecondaryScoringRule.LR2.databaseSuffix() + ".db"));
		if (lr2H == null) {
			return null;
		}
		String legacyH = readRollbackHeaderStamp(profile.resolve("score-lunaticrave2.db"));
		if (legacyH == null) {
			return null;
		}
		return new ScoreHeaderPair(scoreH, lr2H, legacyH);
	}

	private Object writeChainLock() {
		return writeChainLock != null ? writeChainLock : this;
	}

	/** Non-destructive snapshot of the current local DB write transition chain (does not reset). */
	public ScoreWriteChain peekScoreWriteChain() {
		synchronized (writeChainLock()) {
			return new ScoreWriteChain(writeChainStart, writeChainEnd, writeChainBroken);
		}
	}

	/** Atomically consumes and resets the contiguous local DB write transition chain. */
	public ScoreWriteChain consumeScoreWriteChain() {
		synchronized (writeChainLock()) {
			ScoreWriteChain snapshot = new ScoreWriteChain(writeChainStart, writeChainEnd, writeChainBroken);
			writeChainStart = null;
			writeChainEnd = null;
			writeChainBroken = false;
			return snapshot;
		}
	}

	/** Returns the monotonic sequence number of completed local DB write transitions. */
	public long currentWriteChainSeq() {
		synchronized (writeChainLock()) {
			return writeChainSeq;
		}
	}

	/**
	 * Clears an already-absorbed write chain when a caller establishes a fresh DB baseline whose
	 * header was captured after {@code expectedSeq}. Never discards an in-flight or newer local write.
	 */
	public void discardWriteChainUpTo(long expectedSeq) {
		synchronized (writeChainLock()) {
			if (writeChainDepth == 0 && writeChainSeq == expectedSeq) {
				writeChainStart = null;
				writeChainEnd = null;
				writeChainBroken = false;
			}
		}
	}

	private void runTrackedDbWrite(Runnable action) {
		synchronized (writeChainLock()) {
			final boolean outermost = (writeChainDepth == 0);
			final ScoreHeaderPair before = outermost ? captureScoreHeaderPair() : null;
			writeChainDepth++;
			try {
				action.run();
			} finally {
				writeChainDepth--;
				if (outermost) {
					writeChainSeq++;
					final ScoreHeaderPair after = captureScoreHeaderPair();
					if (before == null || after == null) {
						writeChainBroken = true;
						writeChainStart = null;
						writeChainEnd = null;
					} else if (!writeChainBroken) {
						if (writeChainEnd == null) {
							writeChainStart = before;
							writeChainEnd = after;
						} else if (before.equals(writeChainEnd)) {
							writeChainEnd = after;
						} else {
							writeChainBroken = true;
							writeChainStart = null;
							writeChainEnd = null;
						}
					}
				}
			}
		}
	}

	/** Returns {@code true} if a sibling {@code -wal} file exists and has non-zero length. */
	public static boolean hasNonEmptyWal(Path dbPath) {
		if (dbPath == null) {
			return false;
		}
		Path wal = Path.of(dbPath.toString() + "-wal");
		try {
			return Files.isRegularFile(wal) && Files.size(wal) > 0L;
		} catch (IOException e) {
			return true;
		}
	}

	/**
	 * Builds a strict SQLite database fingerprint from the 100-byte SQLite header
	 * ({@code changeCounter}, {@code pageCount}, {@code schemaCookie}), file {@code (size, mtimeMillis)},
	 * and a caller-supplied read-only aggregate checksum. Returns {@code null} if a non-empty {@code -wal}
	 * exists or the header cannot be read.
	 */
	public static String computeSqliteFingerprint(Path dbPath, String aggregateChecksum) {
		if (dbPath == null || aggregateChecksum == null || hasNonEmptyWal(dbPath) || !Files.isRegularFile(dbPath)) {
			return null;
		}
		try {
			long size = Files.size(dbPath);
			long mtime = Files.getLastModifiedTime(dbPath).toMillis();
			byte[] header = new byte[100];
			int total = readFilePrefix(dbPath, header);
			if (total < 44) {
				return null;
			}
			int changeCounter = readBeInt(header, 24);
			int pageCount = readBeInt(header, 28);
			int schemaCookie = readBeInt(header, 40);
			return size + ":" + mtime + ":" + changeCounter + ":" + pageCount + ":" + schemaCookie + ":" + aggregateChecksum;
		} catch (IOException e) {
			return null;
		}
	}

	private static int readFilePrefix(Path dbPath, byte[] buf) throws IOException {
		int total = 0;
		try (InputStream in = Files.newInputStream(dbPath)) {
			while (total < buf.length) {
				int r = in.read(buf, total, buf.length - total);
				if (r < 0) {
					break;
				}
				total += r;
			}
		}
		return total;
	}

	private static int readBeInt(byte[] b, int off) {
		return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16) | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
	}

	private static String queryScoreAggregateReadOnly(Path dbPath) {
		var sqliteConfig = new org.sqlite.SQLiteConfig();
		sqliteConfig.setReadOnly(true);
		sqliteConfig.setBusyTimeout(1_000);
		String url = "jdbc:sqlite:" + dbPath.toAbsolutePath();
		try (var conn = sqliteConfig.createConnection(url)) {
			try (var check = conn.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'score'");
				 var exists = check.executeQuery()) {
				if (!exists.next()) {
					return "no_score_table";
				}
			}
			try (var stmt = conn.prepareStatement(
					"SELECT COUNT(*), COALESCE(SUM(clear), 0), COALESCE(SUM(epg + lpg + egr + lgr), 0), "
							+ "COALESCE(SUM(playcount), 0), COALESCE(MAX(date), 0) FROM score");
				 var rs = stmt.executeQuery()) {
				if (rs.next()) {
					return rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getLong(3) + ":" + rs.getLong(4) + ":" + rs.getLong(5);
				}
				return "0:0:0:0:0";
			}
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.FINE, "Could not read score DB fingerprint: " + dbPath, e);
			return null;
		}
	}

	private static String queryLegacyLr2AggregateReadOnly(Path dbPath) {
		var sqliteConfig = new org.sqlite.SQLiteConfig();
		sqliteConfig.setReadOnly(true);
		sqliteConfig.setBusyTimeout(1_000);
		String url = "jdbc:sqlite:" + dbPath.toAbsolutePath();
		try (var conn = sqliteConfig.createConnection(url)) {
			try (var check = conn.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'play_history'");
				 var exists = check.executeQuery()) {
				if (!exists.next()) {
					return "no_play_history_table";
				}
			}
			try (var stmt = conn.prepareStatement(
					"SELECT COUNT(*), COALESCE(MAX(id), 0), COALESCE(SUM(clear), 0), "
							+ "COALESCE(SUM(epg + lpg + egr + lgr), 0), COALESCE(SUM(best_eligible), 0), "
							+ "COALESCE(MAX(played_at), 0) FROM play_history");
				 var rs = stmt.executeQuery()) {
				if (rs.next()) {
					return rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getLong(3) + ":"
							+ rs.getLong(4) + ":" + rs.getLong(5) + ":" + rs.getLong(6);
				}
				return "0:0:0:0:0:0";
			}
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.FINE, "Could not read legacy LR2 DB fingerprint: " + dbPath, e);
			return null;
		}
	}

	public void writeLunaticRave2Attempt(ScoreAttempt attempt, boolean scoreAllowed) {
		writeRuleAttempt(SecondaryScoringRule.LR2, attempt, scoreAllowed);
	}

	public void writeRuleAttempt(SecondaryScoringRule rule, ScoreAttempt attempt, boolean scoreAllowed) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return;
		runTrackedDbWrite(() -> {
			try {
				getRuleScores(rule, true).write(attempt, scoreAllowed);
			} catch (SQLException | ClassNotFoundException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not save local score for " + rule.id(), e);
			}
		});
	}

	/**
	 * レーン毎の打鍵数を読む。 Reads the presses per lane, aggregating canonical and existing LR2 stores
	 * without creating {@code score_lr2.db} on read.
	 *
	 * @param todayOnly 今日の分だけ(0時区切り) / today only (midnight boundary)
	 */
	public List<ScoreDatabaseAccessor.KeyPressCount> readKeyPressCounts(boolean todayOnly) {
		List<ScoreDatabaseAccessor.KeyPressCount> base = scoredb != null
				? scoredb.getKeyPressCounts(todayOnly ? ScoreDatabaseAccessor.today() : -1) : List.of();
		List<ScoreDatabaseAccessor.KeyPressCount> lr2Counts = List.of();
		RuleScoreStore openLr2;
		synchronized (this) {
			openLr2 = ruleScores != null ? ruleScores.get(SecondaryScoringRule.LR2) : null;
		}
		if (openLr2 != null) {
			lr2Counts = openLr2.readKeyPressCounts(todayOnly);
		} else if (playerpath != null && player != null) {
			Path lr2ScorePath = Path.of(playerpath, player, "score" + SecondaryScoringRule.LR2.databaseSuffix() + ".db");
			if (Files.isRegularFile(lr2ScorePath)) {
				lr2Counts = readKeyPressCountsReadOnly(lr2ScorePath, todayOnly);
			}
		}
		if (lr2Counts.isEmpty()) {
			return base;
		}
		if (base.isEmpty()) {
			return lr2Counts;
		}
		Map<Long, ScoreDatabaseAccessor.KeyPressCount> merged = new LinkedHashMap<>();
		for (var c : base) {
			long k = ((long) c.side() << 32) | (c.offset() & 0xffffffffL);
			merged.merge(k, c, (a, b) -> new ScoreDatabaseAccessor.KeyPressCount(a.side(), a.offset(), a.count() + b.count()));
		}
		for (var c : lr2Counts) {
			long k = ((long) c.side() << 32) | (c.offset() & 0xffffffffL);
			merged.merge(k, c, (a, b) -> new ScoreDatabaseAccessor.KeyPressCount(a.side(), a.offset(), a.count() + b.count()));
		}
		return new ArrayList<>(merged.values());
	}

	/**
	 * Reads {@code keypress} rows directly via a read-only SQLite connection so querying key presses on a
	 * profile that contains only {@code score_lr2.db} never instantiates {@link RuleScoreStore}, never creates
	 * {@code scorelog_lr2.db}/{@code scoredatalog_lr2.db}, and never triggers legacy migration.
	 */
	private static List<ScoreDatabaseAccessor.KeyPressCount> readKeyPressCountsReadOnly(Path dbPath, boolean todayOnly) {
		var sqliteConfig = new org.sqlite.SQLiteConfig();
		sqliteConfig.setReadOnly(true);
		sqliteConfig.setBusyTimeout(1_000);
		String url = "jdbc:sqlite:" + dbPath.toAbsolutePath();
		try (var conn = sqliteConfig.createConnection(url)) {
			try (var check = conn.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'keypress'");
				 var exists = check.executeQuery()) {
				if (!exists.next()) {
					return List.of();
				}
			}
			String sql = todayOnly
					? "SELECT side, skin_offset, SUM([count]) FROM keypress WHERE date = ? GROUP BY side, skin_offset"
					: "SELECT side, skin_offset, SUM([count]) FROM keypress GROUP BY side, skin_offset";
			try (var stmt = conn.prepareStatement(sql)) {
				if (todayOnly) {
					stmt.setLong(1, ScoreDatabaseAccessor.today());
				}
				try (var rs = stmt.executeQuery()) {
					List<ScoreDatabaseAccessor.KeyPressCount> result = new ArrayList<>();
					while (rs.next()) {
						result.add(new ScoreDatabaseAccessor.KeyPressCount(rs.getInt(1), rs.getInt(2), rs.getLong(3)));
					}
					return result;
				}
			}
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read LR2 key press counts from " + dbPath, e);
			return List.of();
		}
	}

	/** 今日の打鍵数に加算する / Adds presses to today's counts */
	public void addKeyPressCounts(List<ScoreDatabaseAccessor.KeyPressCount> counts) {
		addKeyPressCounts(SecondaryScoringRule.BEATORAJA, counts);
	}

	/** 今日の打鍵数を指定ルールのストアへ加算する / Adds presses to today's counts in the target rule store */
	public void addKeyPressCounts(SecondaryScoringRule targetRule, List<ScoreDatabaseAccessor.KeyPressCount> counts) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write") || counts == null || counts.isEmpty()) {
			return;
		}
		runTrackedDbWrite(() -> {
			if (targetRule == SecondaryScoringRule.LR2) {
				try {
					getRuleScores(SecondaryScoringRule.LR2, true).addKeyPressCounts(counts);
				} catch (SQLException | ClassNotFoundException e) {
					Logger.getGlobal().log(Level.WARNING, "Could not save LR2 key press counts", e);
				}
				return;
			}
			if (scoredb != null) {
				scoredb.addKeyPressCounts(ScoreDatabaseAccessor.today(), counts);
			}
		});
	}

	public PlayerData readPlayerData() {
		return scoredb.getPlayerData();
	}

	public PlayerData readTodayPlayerData() {
		PlayerData[] pd = scoredb.getPlayerDatas(2);
		if (pd.length > 1) {
			pd[0].setPlaycount(pd[0].getPlaycount() - pd[1].getPlaycount());
			pd[0].setClear(pd[0].getClear() - pd[1].getClear());
			pd[0].setEpg(pd[0].getEpg() - pd[1].getEpg());
			pd[0].setLpg(pd[0].getLpg() - pd[1].getLpg());
			pd[0].setEgr(pd[0].getEgr() - pd[1].getEgr());
			pd[0].setLgr(pd[0].getLgr() - pd[1].getLgr());
			pd[0].setEgd(pd[0].getEgd() - pd[1].getEgd());
			pd[0].setLgd(pd[0].getLgd() - pd[1].getLgd());
			pd[0].setEbd(pd[0].getEbd() - pd[1].getEbd());
			pd[0].setLbd(pd[0].getLbd() - pd[1].getLbd());
			pd[0].setEpr(pd[0].getEpr() - pd[1].getEpr());
			pd[0].setLpr(pd[0].getLpr() - pd[1].getLpr());
			pd[0].setEms(pd[0].getEms() - pd[1].getEms());
			pd[0].setLms(pd[0].getLms() - pd[1].getLms());
			pd[0].setPlaytime(pd[0].getPlaytime() - pd[1].getPlaytime());
			return pd[0];
		} else if (pd.length == 1) {
			return pd[0];
		}
		return null;
	}

	/**
	 * 指定されたスコアデータを元にプレイヤーデータを更新する
	 * 
	 * @param score スコアデータ
	 * @param time プレイ時間
	 */
	public void updatePlayerData(ScoreData score, long time) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return;
		runTrackedDbWrite(() -> {
			PlayerData pd = readPlayerData();
			pd.setEpg(pd.getEpg() + score.getEpg());
			pd.setLpg(pd.getLpg() + score.getLpg());
			pd.setEgr(pd.getEgr() + score.getEgr());
			pd.setLgr(pd.getLgr() + score.getLgr());
			pd.setEgd(pd.getEgd() + score.getEgd());
			pd.setLgd(pd.getLgd() + score.getLgd());
			pd.setEbd(pd.getEbd() + score.getEbd());
			pd.setLbd(pd.getLbd() + score.getLbd());
			pd.setEpr(pd.getEpr() + score.getEpr());
			pd.setLpr(pd.getLpr() + score.getLpr());
			pd.setEms(pd.getEms() + score.getEms());
			pd.setLms(pd.getLms() + score.getLms());

			pd.setPlaycount(pd.getPlaycount() + 1);
			if (score.getClear() > Failed.id) {
				pd.setClear(pd.getClear() + 1);
			}
			pd.setPlaytime(pd.getPlaytime() + time);
			scoredb.setPlayerData(pd);
		});
	}

	/**
	 * スコアデータを読み込む
	 * 
	 * @param model
	 *            対象のモデル
	 * @param lnmode
	 *            LNモード
	 * @return スコアデータ
	 */
	public ScoreData readScoreData(BMSModel model, int lnmode) {
		String hash = model.getSHA256();
		boolean ln = model.containsUndefinedLongNote();
		return readScoreData(hash, ln, lnmode);
	}

	/**
	 * スコアデータを読み込む
	 *
	 * @param hash
	 *            楽曲のハッシュ値
	 * @param ln
	 *            対象のbmsが未定義LNを含む場合はtrueを入れる
	 * @param lnmode
	 *            LNモード
	 * @return スコアデータ
	 */
	public ScoreData readScoreData(String hash, boolean ln, int lnmode) {
		return scoredb.getScoreData(hash, ln ? lnmode : 0);
	}

	int getLastPlayedLnMode(String sha256, int fallback) {
		return scoredb != null ? scoredb.getLastPlayedLnMode(sha256, fallback) : fallback;
	}

	/**
	 * スコアデータをまとめて読み込み、collectorに渡す
	 * @param collector スコアデータのcollector
	 * @param songs 楽曲データ
	 * @param lnmode LNモード
	 */
	public void readScoreDatas(ScoreDataCollector collector, SongData[] songs, int lnmode) {
		scoredb.getScoreDatas(collector, songs, lnmode);
	}

	public List<ScoreData> readScoreDatas(String sql) {
		return scoredb.getScoreDatas(sql);
	}

	/**
	 * スコアデータを書き込む
	 * 
	 * @param newscore
	 *            スコアデータ
	 * @param model
	 *            対象のモデル
	 * @param lnmode
	 *            LNモード
	 * @param updateScore
	 *            プレイ回数のみ反映する場合はfalse
	 */
	public void writeScoreData(ScoreData newscore, BMSModel model, int lnmode, boolean updateScore) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return;
		String hash = model.getSHA256();
		if (newscore == null) {
			return;
		}
		runTrackedDbWrite(() -> {
			ScoreData score = scoredb.getScoreData(hash, model.containsUndefinedLongNote() ? lnmode : 0);

			if (score == null) {
				score = new ScoreData();
				score.setMode(model.containsUndefinedLongNote() ? lnmode : 0);
			}
			score.setSha256(hash);

			if (newscore.getClear() > Failed.id) {
				score.setClearcount(score.getClearcount() + 1);
			}

			ScoreLog log = updateScore(score, newscore, hash, updateScore);
			if (score.getNotes() <= 0) score.setNotes(model.getTotalNotes());

			Set<SongTrophy> newTrophies = ScoreTrophies.forAttempt(newscore);
			score.setTrophy(ScoreTrophies.merge(score.getTrophy(), newTrophies));

			score.setPlaycount(score.getPlaycount() + 1);
			score.setDate(Calendar.getInstance(TimeZone.getDefault()).getTimeInMillis() / 1000L);
			score.setScorehash(getScoreHash(score));
			scoredb.setScoreData(score);
			if (log.getSha256() != null && scorelogdb != null) {
				log.setMode(score.getMode());
				log.setDate(score.getDate());
				scorelogdb.setScoreLog(log);
			}

			if (scoredatalogdb != null) {
				StringBuilder newScoresb = new StringBuilder();
				for(SongTrophy trophy : newTrophies) {
					newScoresb.append(trophy.character);
				}
				newscore.setTrophy(newScoresb.toString());
				newscore.setMode(score.getMode());
				newscore.setDate(score.getDate());
				newscore.setPlaycount(score.getPlaycount());
				newscore.setClearcount(score.getClearcount());
				newscore.setScorehash(getScoreHash(newscore));

				scoredatalogdb.setScoreDataLog(newscore);
			}

			// 楽曲のプレイ時間算出(秒)
			long time = 0;
			for (TimeLine tl : model.getAllTimeLines()) {
				for (int i = 0; i < model.getMode().key; i++) {
					if (tl.getNote(i) != null && tl.getNote(i).getState() != 0) {
						time = tl.getMicroTime() / 1000000;
					}
				}
			}
			updatePlayerData(newscore, time);
			Logger.getGlobal().info("スコアデータベース更新完了 ");
		});
	}
	
	public ScoreData readScoreData(String hash, boolean ln, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) {
		int hispeed = 0;
		int judge = 0;
		int gauge = 0;
		for (CourseData.CourseDataConstraint c : constraint) {
			switch(c) {
				case NO_SPEED -> hispeed = 1;
				case NO_GOOD -> judge = 1;
				case NO_GREAT -> judge = 2;
				case GAUGE_LR2 -> gauge = 1;
				case GAUGE_5KEYS -> gauge = 2;
				case GAUGE_7KEYS -> gauge = 3;
				case GAUGE_9KEYS -> gauge = 4;
				case GAUGE_24KEYS -> gauge = 5;
			}
		}
		return scoredb.getScoreData(hash, (ln ? lnmode : 0) + option * 10 + hispeed * 100 + judge * 1000 + gauge * 10000);
	}

	public ScoreData readScoreData(BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) {
		String[] hash = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hash[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return readScoreData(hash, ln, lnmode, option, constraint);
	}

	public ScoreData readScoreData(String[] hashes, boolean ln, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) {
		String hash = "";
		for (String s : hashes) {
			hash += s;
		}
		return readScoreData(hash, ln, lnmode, option, constraint);
	}

	/**
	 * コーススコアデータを書き込む
	 */
	public void writeScoreData(ScoreData newscore, BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint, boolean updateScore) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return;
		if (newscore == null) {
			return;
		}
		runTrackedDbWrite(() -> {
			String hash = "";
			int totalnotes = 0;
			boolean ln = false;
			for (BMSModel model : models) {
				hash += model.getSHA256();
				totalnotes += model.getTotalNotes();
				ln |= model.containsUndefinedLongNote();
			}
			int hispeed = 0;
			int judge = 0;
			int gauge = 0;
			for (CourseData.CourseDataConstraint c : constraint) {
				switch(c) {
					case NO_SPEED -> hispeed = 1;
					case NO_GOOD -> judge = 1;
					case NO_GREAT -> judge = 2;
					case GAUGE_LR2 -> gauge = 1;
					case GAUGE_5KEYS -> gauge = 2;
					case GAUGE_7KEYS -> gauge = 3;
					case GAUGE_9KEYS -> gauge = 4;
					case GAUGE_24KEYS -> gauge = 5;
				}
			}
			ScoreData score = scoredb.getScoreData(hash, (ln ? lnmode : 0) + option * 10 + hispeed * 100 + judge * 1000 + gauge * 10000);

			if (score == null) {
				score = new ScoreData();
				score.setMode((ln ? lnmode : 0) + option * 10 + hispeed * 100 + judge * 1000 + gauge * 10000);
			}
			score.setSha256(hash);

			if (newscore.getClear() != Failed.id) {
				score.setClearcount(score.getClearcount() + 1);
			}

			ScoreLog log = updateScore(score, newscore, hash, updateScore);
			if (score.getNotes() <= 0) score.setNotes(totalnotes);

			score.setPlaycount(score.getPlaycount() + 1);
			score.setDate(Calendar.getInstance(TimeZone.getDefault()).getTimeInMillis() / 1000L);
			score.setScorehash(getScoreHash(score));
			scoredb.setScoreData(score);
			if (log.getSha256() != null && scorelogdb != null) {
				log.setMode(score.getMode());
				log.setDate(score.getDate());
				scorelogdb.setScoreLog(log);
			}

			Logger.getGlobal().info("スコアデータベース更新完了 ");
		});
	}

	static String getScoreHash(ScoreData score) {
		byte[] cipher_byte;
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update((score.getSha256() + "," + score.getExscore() + "," + score.getEpg() + ","
					+ score.getLpg() + "," + score.getEgr() + "," + score.getLgr() + "," + score.getEgd() + ","
					+ score.getLgd() + "," + score.getEbd() + "," + score.getLbd() + "," + score.getEpr() + ","
					+ score.getLpr() + "," + score.getEms() + "," + score.getLms() + "," + score.getClear() + ","
					+ score.getMinbp() + "," + score.getCombo() + "," + score.getMode() + "," + score.getClearcount()
					+ "," + score.getPlaycount() + "," + score.getOption() + "," + score.getRandom() + ","
					+ score.getTrophy() + "," + score.getDate()).getBytes());
			cipher_byte = md.digest();
			StringBuilder sb = new StringBuilder(2 * cipher_byte.length);
			for (byte b : cipher_byte) {
				sb.append(String.format("%02x", b & 0xff));
			}
			return "035" + sb.toString();
		} catch (Exception e) {
			e.printStackTrace();
		}
		return null;
	}

	static ScoreLog updateScore(ScoreData score, ScoreData newscore, String hash, boolean updateScore) {
		ScoreLog log = new ScoreLog();
		
		log.setOldclear(score.getClear());
		log.setClear(score.getClear());
		if (score.getClear() < newscore.getClear()) {
			log.setSha256(hash);
			log.setClear(newscore.getClear());
		}
		log.setOldscore(score.getRuleScore());
		log.setScore(score.getRuleScore());
		if (score.getRuleScore() < newscore.getRuleScore() && updateScore) {
			log.setSha256(hash);
			log.setScore(newscore.getRuleScore());
		}
		log.setOldminbp(score.getMinbp());
		log.setMinbp(score.getMinbp());
		if (score.getMinbp() > newscore.getMinbp() && updateScore) {
			log.setSha256(hash);
			log.setMinbp(newscore.getMinbp());
		}
		log.setOldavgjudge(score.getAvgjudge());
		log.setAvgjudge(score.getAvgjudge());
		if (score.getAvgjudge() > newscore.getAvgjudge() && updateScore) {
			log.setSha256(hash);
			log.setAvgjudge(newscore.getAvgjudge());
		}
		log.setOldcombo(score.getCombo());
		log.setCombo(score.getCombo());
		if (score.getCombo() < newscore.getCombo() && updateScore) {
			log.setSha256(hash);
			log.setCombo(newscore.getCombo());
		}
		
		score.update(newscore, updateScore);

		return log;
	}

	public void deleteScoreData(BMSModel model, int lnmode) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return;
		runTrackedDbWrite(() -> scoredb.deleteScoreData(model.getSHA256(), model.containsUndefinedLongNote() ? lnmode : 0));
	}

	public boolean existsReplayData(BMSModel model, int lnmode, int index) {
		return existsReplayData(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public boolean existsReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		return existsReplayData(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index, rule);
	}

	public boolean existsReplayData(String hash, boolean ln, int lnmode, int index) {
		return existsReplayData(hash, ln, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public boolean existsReplayData(String hash, boolean ln, int lnmode, int index, SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path legacyPath = getReplayDataPath(hash, ln, lnmode, index, SecondaryScoringRule.BEATORAJA);
		if (effective == SecondaryScoringRule.LR2) {
			Path lr2Path = getReplayDataPath(hash, ln, lnmode, index, SecondaryScoringRule.LR2);
			if (Files.exists(lr2Path)) {
				return isLr2Stamped(lr2Path);
			}
			return isLr2Stamped(legacyPath);
		}
		if (!Files.exists(legacyPath)) {
			return false;
		}
		return !isLr2Stamped(legacyPath);
	}

	public boolean existsReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		String[] hash = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			BMSModel model = models[i];
			hash[i] = model.getSHA256();
			ln |= model.containsUndefinedLongNote();
		}
		return Files.exists(Paths.get(this.getReplayDataFilePath(hash, ln, lnmode, index, constraint) + ".brd"));
	}

	public boolean existsReplayData(String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return Files.exists(Paths.get(this.getReplayDataFilePath(hash, ln, lnmode, index, constraint) + ".brd"));
	}

	public enum ReplayLoadStatus {
		OK,
		MISSING,
		UNSUPPORTED_RULE,
		INVALID
	}

	/**
	 * Outcome of reading an explicit replay slot. Distinguishes an absent file from an existing file whose
	 * scoring rule was removed or whose payload failed parsing/validation (or course stage count checks),
	 * without modifying the underlying {@code .brd} file.
	 */
	public record ReplayLoadResult<T>(ReplayLoadStatus status, T data, String unsupportedRule) {
		static <T> ReplayLoadResult<T> ok(T data) {
			return new ReplayLoadResult<>(ReplayLoadStatus.OK, data, null);
		}

		static <T> ReplayLoadResult<T> missing() {
			return new ReplayLoadResult<>(ReplayLoadStatus.MISSING, null, null);
		}

		static <T> ReplayLoadResult<T> unsupportedRule(String ruleId) {
			return new ReplayLoadResult<>(ReplayLoadStatus.UNSUPPORTED_RULE, null, ruleId);
		}

		static <T> ReplayLoadResult<T> invalid() {
			return new ReplayLoadResult<>(ReplayLoadStatus.INVALID, null, null);
		}
	}

	/**
	 * Inspects a single-song replay slot for the standard beatoraja rule.
	 */
	public ReplayLoadResult<ReplayData> inspectReplayData(BMSModel model, int lnmode, int index) {
		return inspectReplayData(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	/**
	 * Inspects a single-song replay slot for {@code rule}, routing {@code LR2} to {@code replay_lr2/} (with
	 * read-only fallback to legacy {@code "lr2"}-stamped files in {@code replay/}) and keeping {@code BEATORAJA}
	 * strictly isolated from {@code "lr2"}-stamped legacy files. Checks {@code primaryScoringRuleId} before
	 * {@code ReplayData.validate()} so removed-rule replays are still reported as {@code UNSUPPORTED_RULE}.
	 */
	public ReplayLoadResult<ReplayData> inspectReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		Path legacyPath = getReplayDataPath(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
		Path replayPath;
		ReplayData result;
		if (effective == SecondaryScoringRule.LR2) {
			Path lr2Path = getReplayDataPath(model, lnmode, index, SecondaryScoringRule.LR2);
			if (Files.exists(lr2Path)) {
				replayPath = lr2Path;
				result = readReplayFile(replayPath, ReplayData.class);
			} else if (Files.exists(legacyPath)) {
				ReplayData rawLegacy = readReplayFile(legacyPath, ReplayData.class);
				if (!isLr2Owned(rawLegacy)) {
					return ReplayLoadResult.missing();
				}
				replayPath = legacyPath;
				result = rawLegacy;
			} else {
				return ReplayLoadResult.missing();
			}
		} else {
			if (!Files.exists(legacyPath)) {
				return ReplayLoadResult.missing();
			}
			replayPath = legacyPath;
			result = readReplayFile(replayPath, ReplayData.class);
			if (isLr2Owned(result)) {
				return ReplayLoadResult.missing();
			}
		}
		if (result == null) {
			return ReplayLoadResult.invalid();
		}
		String unsupported = PrimaryScoringSelection.unsupportedReplayRule(result);
		if (unsupported != null) {
			return ReplayLoadResult.unsupportedRule(unsupported);
		}
		if (effective == SecondaryScoringRule.LR2 && !isLr2Owned(result)) {
			Logger.getGlobal().warning("replay_lr2 内のリプレイが lr2 以外のルールに属しています : " + replayPath
					+ " (primaryScoringRuleId=" + result.primaryScoringRuleId + ")");
			return ReplayLoadResult.invalid();
		}
		if (!isValidReplay(result, replayPath)) {
			return ReplayLoadResult.invalid();
		}
		return ReplayLoadResult.ok(result);
	}

	/**
	 * Inspects a course replay slot, checking every stage's {@code primaryScoringRuleId} before validation and
	 * requiring the stored replay array length to match {@code models.length} (and be non-empty).
	 */
	public ReplayLoadResult<ReplayData[]> inspectReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		if (models == null || models.length == 0) {
			return ReplayLoadResult.invalid();
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		if (!existsReplayData(hashes, ln, lnmode, index, constraint)) {
			return ReplayLoadResult.missing();
		}
		Path replayPath = Paths.get(this.getReplayDataFilePath(hashes, ln, lnmode, index, constraint) + ".brd");
		ReplayData[] result = readReplayFile(replayPath, ReplayData[].class);
		if (result == null) {
			return ReplayLoadResult.invalid();
		}
		for (ReplayData rd : result) {
			String unsupported = PrimaryScoringSelection.unsupportedReplayRule(rd);
			if (unsupported != null) {
				return ReplayLoadResult.unsupportedRule(unsupported);
			}
		}
		if (result.length != models.length) {
			Logger.getGlobal().warning("コースリプレイの曲数が一致しません : " + replayPath
					+ " (expected=" + models.length + ", actual=" + result.length + ")");
			return ReplayLoadResult.invalid();
		}
		for (ReplayData rd : result) {
			if (!isValidReplay(rd, replayPath)) {
				return ReplayLoadResult.invalid();
			}
		}
		return ReplayLoadResult.ok(result);
	}

	/**
	 * リプレイデータを読み込む
	 * 
	 * @param model
	 *            対象のBMS
	 * @param lnmode
	 *            LNモード
	 * @return リプレイデータ
	 */
	public ReplayData readReplayData(BMSModel model, int lnmode, int index) {
		return readReplayData(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public ReplayData readReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		var loaded = inspectReplayData(model, lnmode, index, rule);
		return loaded.status() == ReplayLoadStatus.OK ? loaded.data() : null;
	}

	/**
	 * Reads a compressed replay without allowing malformed local replay data to
	 * interrupt selection or play startup.
	 */
	static <T> T readReplayFile(Path path, Class<T> type) {
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		try (InputStream raw = Files.newInputStream(path);
			 InputStream gzip = new GZIPInputStream(raw);
			 InputStream input = new BufferedInputStream(gzip)) {
			return json.fromJson(type, input);
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().warning("リプレイデータ読み込み失敗 : " + path + " : " + e.getMessage());
			return null;
		}
	}

	private static boolean isValidReplay(ReplayData replay, Path path) {
		if (replay == null) {
			return false;
		}
		try {
			return replay.validate();
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("リプレイデータ検証失敗 : " + path + " : " + e.getMessage());
			return false;
		}
	}

	/**
	 * リプレイデータを書き込む
	 * 
	 * @param rd
	 *            リプレイデータ
	 * @param model
	 *            対象のBMS
	 * @param lnmode
	 *            LNモード
	 */
	public boolean wrireReplayData(ReplayData rd, BMSModel model, int lnmode, int index) {
		return wrireReplayData(rd, model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public boolean wrireReplayData(ReplayData rd, BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		String fileName = getReplayDataFileName(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		Path targetPath = getReplayDataPath(model, lnmode, index, effective);
		Json json = new Json();
		json.setOutputType(OutputType.json);
		try {
			Path lr2Path = getReplayDataPath(model, lnmode, index, SecondaryScoringRule.LR2);
			preserveExistingReplayBeforeOverwrite(targetPath, lr2Path, fileName, effective);
			rd.shrink();
			writeReplayAtomically(targetPath, json.prettyPrint(rd));
			return true;
		} catch (IOException e) {
			e.printStackTrace();
			return false;
		}
	}

	public ReplayData[] readReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return this.readReplayData(hashes, ln, lnmode, index, constraint);
	}

	/**
	 * コースリプレイデータを読み込む
	 * 
	 * @param hash
	 *            対象のBMSハッシュ群
	 * @param lnmode
	 *            LNモード
	 * @return リプレイデータ
	 */
	public ReplayData[] readReplayData(String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		if (existsReplayData(hash, ln, lnmode, index, constraint)) {
			String path = this.getReplayDataFilePath(hash, ln, lnmode, index, constraint);
			Path replayPath = Paths.get(path + ".brd");
			ReplayData[] result = readReplayFile(replayPath, ReplayData[].class);
			if(result != null) {
				for(ReplayData rd : result) {
					if(!isValidReplay(rd, replayPath)) {
						return null;
					}
				}
				return result;
			}
		}
		return null;
	}

	public boolean wrireReplayData(ReplayData[] rd, BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return this.wrireReplayData(rd, hashes, ln, lnmode, index, constraint);

	}

	/**
	 * コースリプレイデータを書き込む
	 * 
	 * @param rd
	 *            リプレイデータ
	 * @param hash
	 *            対象のBMSハッシュ群
	 * @param lnmode
	 *            LNモード
	 */
	public boolean wrireReplayData(ReplayData[] rd, String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		Json json = new Json();
		json.setOutputType(OutputType.json);
		try {
			Path targetPath = Paths.get(this.getReplayDataFilePath(hash, ln, lnmode, index, constraint) + ".brd");
			preserveExistingCourseReplayBeforeOverwrite(targetPath, hash != null ? hash.length : 0);
			Stream.of(rd).forEach(ReplayData::shrink);
			writeReplayAtomically(targetPath, json.prettyPrint(rd));
			Logger.getGlobal().info("コースリプレイを保存:" + targetPath);
			return true;
		} catch (IOException e) {
			e.printStackTrace();
			return false;
		}
	}

	public void deleteReplayData(BMSModel model, int lnmode, int index) {
		deleteReplayData(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public void deleteReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return;
		SecondaryScoringRule effective = rule != null ? rule : SecondaryScoringRule.BEATORAJA;
		String fileName = getReplayDataFileName(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		Path legacyPath = getReplayDataPath(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
		try {
			if (effective == SecondaryScoringRule.LR2) {
				Path lr2Path = getReplayDataPath(model, lnmode, index, SecondaryScoringRule.LR2);
				boolean lr2FileExists = Files.exists(lr2Path);
				if (lr2FileExists && !isLr2Stamped(lr2Path)) {
					// Never silently delete a foreign, unsupported, or unreadable file placed in replay_lr2/.
					return;
				}
				boolean hasLr2 = lr2FileExists;
				boolean hasLegacyLr2 = isLr2Stamped(legacyPath);
				if (hasLr2 && hasLegacyLr2) {
					if (Files.mismatch(legacyPath, lr2Path) == -1L) {
						Files.deleteIfExists(lr2Path);
						Files.deleteIfExists(legacyPath);
					} else {
						// Archive shadowed legacy copy BEFORE deleting the visible replay_lr2 file.
						// If archiving throws IOException, abort leaving both files untouched.
						archiveLegacyLr2Backup(legacyPath, fileName);
						Files.deleteIfExists(lr2Path);
					}
				} else if (hasLr2) {
					Files.deleteIfExists(lr2Path);
				} else if (hasLegacyLr2) {
					Files.deleteIfExists(legacyPath);
				}
			} else {
				if (Files.exists(legacyPath) && isBeatorajaOwned(readReplayFile(legacyPath, ReplayData.class))) {
					Files.deleteIfExists(legacyPath);
				}
			}
		} catch (IOException e) {
			Logger.getGlobal().log(Level.WARNING, "リプレイデータ削除失敗 : " + fileName, e);
		}
	}

	private static boolean isLr2Owned(ReplayData raw) {
		return raw != null && SecondaryScoringRule.LR2.id().equals(raw.primaryScoringRuleId);
	}

	private static boolean isBeatorajaOwned(ReplayData raw) {
		if (raw == null) {
			return false;
		}
		String id = raw.primaryScoringRuleId;
		return id == null || id.isBlank() || SecondaryScoringRule.BEATORAJA.id().equals(id);
	}

	private static boolean isLr2Stamped(Path path) {
		if (!Files.exists(path)) {
			return false;
		}
		return isLr2Owned(readReplayFile(path, ReplayData.class));
	}

	/**
	 * Preserves any existing replay at {@code targetPath} that does not belong to {@code effective}
	 * (legacy LR2, removed/unknown scoring rule, foreign rule, unreadable/corrupt bytes) OR is an
	 * {@code INVALID} same-rule replay (for example empty keylog) before {@code targetPath} is
	 * overwritten. Normal valid same-rule slots overwrite directly without extra backups. If archiving
	 * fails, throws {@link IOException} so the original file remains untouched.
	 */
	private void preserveExistingReplayBeforeOverwrite(Path targetPath, Path lr2Path, String fileName,
			SecondaryScoringRule effective) throws IOException {
		if (!Files.exists(targetPath)) {
			return;
		}
		ReplayData raw = readReplayFile(targetPath, ReplayData.class);
		if (effective == SecondaryScoringRule.BEATORAJA) {
			if (isBeatorajaOwned(raw)) {
				if (!isValidReplay(raw, targetPath)) {
					archivePreservedReplay(targetPath, "invalid");
				}
				return;
			}
			if (isLr2Owned(raw)) {
				preserveLegacyLr2BeforeOverwrite(targetPath, lr2Path, fileName);
				return;
			}
			String unsupported = PrimaryScoringSelection.unsupportedReplayRule(raw);
			String tag = unsupported != null ? "unsupported-" + sanitizeArchiveTag(unsupported) : "unreadable";
			archivePreservedReplay(targetPath, tag);
			return;
		}
		// effective == LR2
		if (isLr2Owned(raw)) {
			if (!isValidReplay(raw, targetPath)) {
				archivePreservedReplay(targetPath, "invalid");
			}
			return;
		}
		if (raw == null) {
			archivePreservedReplay(targetPath, "unreadable");
			return;
		}
		String unsupported = PrimaryScoringSelection.unsupportedReplayRule(raw);
		if (unsupported != null) {
			archivePreservedReplay(targetPath, "unsupported-" + sanitizeArchiveTag(unsupported));
			return;
		}
		archivePreservedReplay(targetPath, "foreign-beatoraja");
	}

	private static void preserveExistingCourseReplayBeforeOverwrite(Path targetPath, int expectedStages) throws IOException {
		if (!Files.exists(targetPath)) {
			return;
		}
		ReplayData[] raw = readReplayFile(targetPath, ReplayData[].class);
		if (raw == null) {
			archivePreservedReplay(targetPath, "unreadable");
			return;
		}
		for (ReplayData rd : raw) {
			String unsupported = PrimaryScoringSelection.unsupportedReplayRule(rd);
			if (unsupported != null) {
				archivePreservedReplay(targetPath, "unsupported-" + sanitizeArchiveTag(unsupported));
				return;
			}
		}
		if (expectedStages <= 0 || raw.length != expectedStages) {
			archivePreservedReplay(targetPath, "invalid");
			return;
		}
		for (ReplayData rd : raw) {
			if (!isValidReplay(rd, targetPath)) {
				archivePreservedReplay(targetPath, "invalid");
				return;
			}
		}
	}

	private static String sanitizeArchiveTag(String value) {
		if (value == null || value.isBlank()) {
			return "unknown";
		}
		String cleaned = value.replaceAll("[^A-Za-z0-9._-]", "_");
		return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
	}

	private static Path archivePreservedReplay(Path sourcePath, String tag) throws IOException {
		Path dir = sourcePath.getParent();
		if (dir != null) {
			Files.createDirectories(dir);
		}
		String fileName = sourcePath.getFileName().toString();
		String baseName = fileName.endsWith(".brd") ? fileName.substring(0, fileName.length() - 4) : fileName;
		for (int suffix = 0; ; suffix++) {
			String backupName = suffix == 0
					? baseName + ".preserved-" + tag + ".brd"
					: baseName + ".preserved-" + tag + "." + suffix + ".brd";
			Path backupPath = dir != null ? dir.resolve(backupName) : Paths.get(backupName);
			if (Files.exists(backupPath)) {
				continue;
			}
			try {
				Files.move(sourcePath, backupPath);
				Logger.getGlobal().warning("Preserved non-target replay before overwrite at " + backupPath);
				return backupPath;
			} catch (FileAlreadyExistsException ignored) {
				// Retry with next suffix.
			}
		}
	}

	private void preserveLegacyLr2BeforeOverwrite(Path legacyPath, Path lr2Path, String fileName) throws IOException {
		Path lr2Dir = lr2Path.getParent();
		if (lr2Dir != null) {
			Files.createDirectories(lr2Dir);
		}
		if (!Files.exists(lr2Path)) {
			try {
				Files.move(legacyPath, lr2Path);
				return;
			} catch (FileAlreadyExistsException ignored) {
				// Fall through to conflict check below.
			}
		}
		if (Files.mismatch(legacyPath, lr2Path) != -1L) {
			archiveLegacyLr2Backup(legacyPath, fileName);
		}
	}

	private Path archiveLegacyLr2Backup(Path legacyPath, String fileName) throws IOException {
		Path lr2Dir = Paths.get(getReplayDataFolder(SecondaryScoringRule.LR2));
		Files.createDirectories(lr2Dir);
		String baseName = fileName.endsWith(".brd") ? fileName.substring(0, fileName.length() - 4) : fileName;
		for (int suffix = 0; ; suffix++) {
			String backupName = suffix == 0
					? baseName + ".legacy-lr2-backup.brd"
					: baseName + ".legacy-lr2-backup." + suffix + ".brd";
			Path backupPath = lr2Dir.resolve(backupName);
			if (Files.exists(backupPath)) {
				continue;
			}
			try {
				Files.move(legacyPath, backupPath);
				Logger.getGlobal().warning("Preserved legacy LR2 replay conflict at " + backupPath);
				return backupPath;
			} catch (FileAlreadyExistsException ignored) {
				// Retry with next suffix.
			}
		}
	}

	private static void writeReplayAtomically(Path target, String jsonPayload) throws IOException {
		Path targetDir = target.getParent();
		if (targetDir != null) {
			Files.createDirectories(targetDir);
		}
		Path tmp = Files.createTempFile(targetDir, ".replay-", ".tmp");
		try {
			try (var writer = new OutputStreamWriter(
					new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp))),
					StandardCharsets.UTF_8)) {
				writer.write(jsonPayload);
				writer.flush();
			}
			try {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException | RuntimeException e) {
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException suppressed) {
				e.addSuppressed(suppressed);
			}
			throw e;
		}
	}

	private String getReplayDataFileName(String hash, boolean ln, int lnmode, int index) {
		return (ln ? replay[lnmode] : "") + hash + (index > 0 ? "_" + index : "") + ".brd";
	}

	private Path getReplayDataPath(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		return getReplayDataPath(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index, rule);
	}

	private Path getReplayDataPath(String hash, boolean ln, int lnmode, int index, SecondaryScoringRule rule) {
		return Paths.get(getReplayDataFolder(rule), getReplayDataFileName(hash, ln, lnmode, index));
	}

	private String getReplayDataFilePath(BMSModel model, int lnmode, int index) {
		return getReplayDataFilePath(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
	}

	private String getReplayDataFilePath(String hash, boolean ln, int lnmode, int index) {
		return this.getReplayDataFolder(SecondaryScoringRule.BEATORAJA) + File.separatorChar
				+ (ln ? replay[lnmode] : "") + hash + (index > 0 ? "_" + index : "");
	}

	private String getReplayDataFilePath(String[] hashes, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		StringBuilder hash = new StringBuilder();
		for (String s : hashes) {
			hash.append(s.substring(0, 10));
		}
		StringBuilder sb = new StringBuilder();
		for (CourseData.CourseDataConstraint c : constraint) {
			if (c != CLASS && c != MIRROR && c != RANDOM) {
				for(int i = 0;i < CourseDataConstraint.values().length;i++) {
					if(c == CourseDataConstraint.values()[i]) {
						sb.append(String.format("%02d", i + 1));
						break;
					}
				}
			}
		}
		return this.getReplayDataFolder(SecondaryScoringRule.BEATORAJA) + File.separatorChar
				+ (ln ? replay[lnmode] : "") + hash + (sb.length() > 0 ? "_" + sb.toString() : "")
				+ (index > 0 ? "_" + index : "");
	}

	private String getReplayDataFolder(SecondaryScoringRule rule) {
		return playerpath + File.separatorChar + player + File.separatorChar
				+ (rule == SecondaryScoringRule.LR2 ? "replay_lr2" : "replay");
	}
}
