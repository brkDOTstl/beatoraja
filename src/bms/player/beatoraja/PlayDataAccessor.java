package bms.player.beatoraja;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import static bms.player.beatoraja.ClearType.*;

import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.ScoreData.SongTrophy;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.ScoreLogDatabaseAccessor.ScoreLog;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.song.SongData;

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
	private ReplayStore replayStore;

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
	private static final DateTimeFormatter REPLAY_LOG_MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT);
	private static final DateTimeFormatter REPLAY_LOG_DAY_FORMATTER = DateTimeFormatter.ofPattern("dd", Locale.ROOT);
	private static final DateTimeFormatter REPLAY_LOG_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT);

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
			bms.player.beatoraja.play.JudgeAlgorithm judgeAlgorithm, BMSPlayerRule rule, String skin, String ghost, Mode playmode, int[] progressMaxima,
			String arrangementSource, int[][] arrangementPattern, String replayFile) {
		public ScoreMetadata {
			progressMaxima = progressMaxima != null ? progressMaxima.clone() : null;
			arrangementPattern = ReplayData.copyLanePattern(arrangementPattern);
		}
		public ScoreMetadata(long avgjudge, long totalDuration, long playtime, int option, long seed, int assist,
				bms.player.beatoraja.input.BMSPlayerInputDevice.Type deviceType,
				bms.player.beatoraja.play.JudgeAlgorithm judgeAlgorithm, BMSPlayerRule rule, String skin, String ghost, Mode playmode, int[] progressMaxima) {
			this(avgjudge, totalDuration, playtime, option, seed, assist, deviceType, judgeAlgorithm, rule, skin, ghost, playmode, progressMaxima, null, null, null);
		}
		public ScoreMetadata(long avgjudge, long totalDuration, long playtime, int option, long seed, int assist,
				bms.player.beatoraja.input.BMSPlayerInputDevice.Type deviceType,
				bms.player.beatoraja.play.JudgeAlgorithm judgeAlgorithm, BMSPlayerRule rule, String skin, String ghost, Mode playmode, int[] progressMaxima, String replayFile) {
			this(avgjudge, totalDuration, playtime, option, seed, assist, deviceType, judgeAlgorithm, rule, skin, ghost, playmode, progressMaxima, null, null, replayFile);
		}
		public ScoreMetadata(long avgjudge, long totalDuration, long playtime, int option, long seed, int assist,
				bms.player.beatoraja.input.BMSPlayerInputDevice.Type deviceType,
				bms.player.beatoraja.play.JudgeAlgorithm judgeAlgorithm, BMSPlayerRule rule, String skin, String ghost, Mode playmode, int[] progressMaxima,
				String arrangementSource, int[][] arrangementPattern) {
			this(avgjudge, totalDuration, playtime, option, seed, assist, deviceType, judgeAlgorithm, rule, skin, ghost, playmode, progressMaxima, arrangementSource, arrangementPattern, null);
		}
		@Override public int[] progressMaxima() { return progressMaxima != null ? progressMaxima.clone() : null; }
		@Override public int[][] arrangementPattern() { return ReplayData.copyLanePattern(arrangementPattern); }
		public ScoreMetadata(ScoreData score) {
			this(score.getAvgjudge(), score.getTotalDuration(), score.getPlaytime(), score.getOption(), score.getSeed(),
					score.getAssist(), score.getDeviceType(), score.getJudgeAlgorithm(), score.getRule(), score.getSkin(), score.getGhost(), score.getPlaymode(), score.getRuleProgressMaxima(),
					score.getArrangementSource(), score.getArrangementPattern(), score.getReplayFile());
		}
		void apply(ScoreData score) {
			score.setAvgjudge(avgjudge); score.setTotalDuration(totalDuration); score.setPlaytime(playtime);
			score.setOption(option); score.setSeed(seed); score.setAssist(assist); score.setDeviceType(deviceType);
			score.setJudgeAlgorithm(judgeAlgorithm); score.setRule(rule); score.setSkin(skin); score.setGhost(ghost);
			score.setRuleProgressMaxima(progressMaxima);
			score.setArrangementSource(arrangementSource);
			score.setArrangementPattern(arrangementPattern);
			score.setReplayFile(replayFile);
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

	/** Releases every pooled SQLite connection and replay watcher so profile files can be moved or deleted (Windows). Idempotent. */
	@Override
	public synchronized void close() {
		try {
			if (replayStore != null) {
				replayStore.close();
				replayStore = null;
			}
		} finally {
			if (scoredb != null) scoredb.close();
			if (scorelogdb != null) scorelogdb.close();
			if (scoredatalogdb != null) scoredatalogdb.close();
			if (ruleScores != null) {
				for (var store : ruleScores.values()) store.close();
				ruleScores.clear();
			}
		}
	}

	/** Lazily returns the profile's {@link ReplayStore}, or {@code null} when player directory is unset. */
	public synchronized ReplayStore getReplayStore() {
		if (replayStore == null && playerpath != null && player != null) {
			replayStore = new ReplayStore(Path.of(playerpath, player));
		}
		return replayStore;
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
			return findRuleBest(rule, sha256, mode);
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local score for " + rule.id(), e);
			return null;
		}
	}

	/** {@link #readRuleBest} と同じ。読めなかったときは「スコアなし」と区別して例外を投げる。 / Throws if unreadable. */
	public ScoreData findRuleBest(SecondaryScoringRule rule, String sha256, int mode) throws SQLException {
		try {
			var scores = getRuleScores(rule, false);
			var best = scores == null ? null : scores.readBest(sha256, mode);
			if (best != null) best.setRule(rule.scoreRule());
			return best;
		} catch (ClassNotFoundException e) {
			throw new SQLException(e);
		}
	}

	/**
	 * Strictly read-only single-song best lookup that NEVER creates {@code score_lr2.db}, {@code scorelog_lr2.db},
	 * or {@code scoredatalog_lr2.db} and never runs legacy write-migration. Returns {@code null} only when genuinely
	 * absent, and throws {@link SQLException} on transient storage errors so caches do not poison negative entries.
	 */
	public ScoreData findRuleBestReadOnly(SecondaryScoringRule rule, String sha256, int mode) throws SQLException {
		if (sha256 == null || sha256.isEmpty()) {
			return null;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			return scoredb != null ? scoredb.findScoreData(sha256, mode) : null;
		}
		if (playerpath == null || player == null) {
			return null;
		}
		Path profile = Path.of(playerpath, player);
		Path scoreDbPath = profile.resolve("score" + rule.databaseSuffix() + ".db");
		Path legacyPath = rule == SecondaryScoringRule.LR2 ? profile.resolve("score-lunaticrave2.db") : null;
		boolean hasScore = Files.isRegularFile(scoreDbPath);
		boolean hasLegacy = legacyPath != null && Files.isRegularFile(legacyPath);
		if (!hasScore && !hasLegacy) {
			return null;
		}
		return RuleScoreStore.readBestReadOnly(
				hasScore ? scoreDbPath : null,
				hasLegacy ? legacyPath : null,
				sha256, mode, rule.scoreRule());
	}

	/**
	 * Batched rule-best lookup matching {@link #readScoreDatas(ScoreDataCollector, SongData[], int)} semantics.
	 * Strictly read-only: never creates {@code score_lr2.db}, {@code scorelog_lr2.db}, or {@code scoredatalog_lr2.db}.
	 */
	public void readRuleBests(SecondaryScoringRule rule, ScoreDataCollector collector, SongData[] songs, int lnmode) {
		readRuleBestsReadOnly(rule, collector, songs, lnmode);
	}

	/**
	 * Strictly read-only batched lookup returning {@code true} when every song was authoritatively resolved
	 * (including genuinely absent databases emitting {@code null}), or {@code false} when a transient
	 * {@link SQLException} aborted the query (emitting nothing so callers do not cache negative sentinels).
	 */
	public boolean readRuleBestsReadOnly(SecondaryScoringRule rule, ScoreDataCollector collector, SongData[] songs, int lnmode) {
		if (songs == null || songs.length == 0) {
			return true;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			readScoreDatas(collector, songs, lnmode);
			return true;
		}
		if (playerpath == null || player == null) {
			emitNullScores(collector, songs);
			return true;
		}
		Path profile = Path.of(playerpath, player);
		Path scoreDbPath = profile.resolve("score" + rule.databaseSuffix() + ".db");
		Path legacyPath = rule == SecondaryScoringRule.LR2 ? profile.resolve("score-lunaticrave2.db") : null;
		boolean hasScore = Files.isRegularFile(scoreDbPath);
		boolean hasLegacy = legacyPath != null && Files.isRegularFile(legacyPath);
		if (!hasScore && !hasLegacy) {
			emitNullScores(collector, songs);
			return true;
		}
		try {
			RuleScoreStore.readBestsReadOnly(
					hasScore ? scoreDbPath : null,
					hasLegacy ? legacyPath : null,
					collector, songs, lnmode, rule.scoreRule());
			return true;
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local scores for " + rule.id(), e);
			return false;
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
		tryWriteRuleAttempt(rule, attempt, scoreAllowed);
	}

	/** @return 保存に失敗したら false / false if saving failed */
	public boolean tryWriteRuleAttempt(SecondaryScoringRule rule, ScoreAttempt attempt, boolean scoreAllowed) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return true;
		final boolean[] saved = { false };
		runTrackedDbWrite(() -> {
			try {
				getRuleScores(rule, true).write(attempt, scoreAllowed);
				saved[0] = true;
			} catch (SQLException | ClassNotFoundException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not save local score for " + rule.id(), e);
			}
		});
		return saved[0];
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
			if (pd == null) {
				// 読めないまま続けると、累計が 0 から数え直しになる。 / Going on would restart the totals from zero.
				Logger.getGlobal().warning("プレイヤーデータを読み込めないため、更新しません");
				return;
			}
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

	/** {@link #readScoreData(BMSModel, int)} と同じ。読めなかったときは「スコアなし」と区別して例外を投げる。 / Throws if unreadable. */
	public ScoreData findScoreData(BMSModel model, int lnmode) throws SQLException {
		return scoredb.findScoreData(model.getSHA256(), model.containsUndefinedLongNote() ? lnmode : 0);
	}

	int getLastPlayedLnMode(String sha256, int fallback) {
		return scoredb != null ? scoredb.getLastPlayedLnMode(sha256, fallback) : fallback;
	}

	public ScoreProvenanceStore.BestMetricSources readBestProvenance(BMSModel model, int lnmode) {
		if (model == null) {
			return null;
		}
		return readRuleBestProvenance(SecondaryScoringRule.BEATORAJA, model.getSHA256(),
				model.containsUndefinedLongNote() ? lnmode : 0);
	}

	public ScoreProvenanceStore.BestMetricSources readRuleBestProvenance(
			SecondaryScoringRule rule, String sha256, int mode) {
		if (sha256 == null || sha256.isEmpty()) {
			return null;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			return scoredb != null ? scoredb.readBestProvenance(sha256, mode) : null;
		}
		if (playerpath == null || player == null) {
			return null;
		}
		Path scoreDbPath = Path.of(playerpath, player, "score" + rule.databaseSuffix() + ".db");
		try {
			return RuleScoreStore.readBestProvenanceReadOnly(scoreDbPath, sha256, mode);
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local score provenance for " + rule.id(), e);
			return null;
		}
	}

	public ScoreProvenanceStore.AttemptProvenance readLatestAttemptProvenance(String sha256, int mode) {
		return scoredatalogdb != null ? scoredatalogdb.readLatestAttemptProvenance(sha256, mode) : null;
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
		tryWriteScoreData(newscore, model, lnmode, updateScore);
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
	 * @return 保存に失敗したらfalse
	 */
	public boolean tryWriteScoreData(ScoreData newscore, BMSModel model, int lnmode, boolean updateScore) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return true;
		String hash = model.getSHA256();
		if (newscore == null) {
			return true;
		}
		final boolean[] saved = { false };
		runTrackedDbWrite(() -> {
			ScoreData score;
			try {
				score = scoredb.findScoreData(hash, model.containsUndefinedLongNote() ? lnmode : 0);
			} catch (SQLException e) {
				// 読めないまま書くと、自己ベストとプレイ回数が今回の結果だけになってしまう。
				// Writing without it would reduce the best score and play count to this play alone.
				Logger.getGlobal().severe("自己ベストを読み込めないため、スコアを保存しません:" + e.getMessage());
				return;
			}

			if (score == null) {
				score = new ScoreData();
				score.setMode(model.containsUndefinedLongNote() ? lnmode : 0);
			}
			score.setSha256(hash);

			if (newscore.getClear() > Failed.id) {
				score.setClearcount(score.getClearcount() + 1);
			}

			final boolean clearImproved = score.getClear() < newscore.getClear();
			final boolean exImproved = updateScore && (score.getNotes() <= 0
					|| score.getRuleScore() < newscore.getRuleScore()
					|| (score.getNativeScore() < 0 && newscore.getNativeScore() >= 0));
			final boolean minbpImproved = updateScore && score.getMinbp() > newscore.getMinbp();
			final boolean comboImproved = updateScore && score.getCombo() < newscore.getCombo();

			ScoreLog log = updateScore(score, newscore, hash, updateScore);
			if (score.getNotes() <= 0) score.setNotes(model.getTotalNotes());

			Set<SongTrophy> newTrophies = ScoreTrophies.forAttempt(newscore);
			score.setTrophy(ScoreTrophies.merge(score.getTrophy(), newTrophies));

			score.setPlaycount(score.getPlaycount() + 1);
			score.setDate(Calendar.getInstance(TimeZone.getDefault()).getTimeInMillis() / 1000L);
			score.setScorehash(getScoreHash(score));
			saved[0] = scoredb.trySetScoreDataWithProvenance(score, newscore.getArrangementSource(),
					clearImproved, exImproved, minbpImproved, comboImproved);
			if (!saved[0]) {
				return;
			}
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
			if (saved[0]) Logger.getGlobal().info("スコアデータベース更新完了 ");
		});
		return saved[0];
	}
	
	public ScoreData readScoreData(String hash, boolean ln, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) {
		return scoredb.getScoreData(hash, courseMode(ln, lnmode, option, constraint));
	}

	/** コーススコアを読み込む。読めなかったときは「スコアなし」と区別して例外を投げる。 / Reads a course score; throws if unreadable. */
	public ScoreData findScoreData(BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) throws SQLException {
		StringBuilder hash = new StringBuilder();
		boolean ln = false;
		for (BMSModel model : models) {
			hash.append(model.getSHA256());
			ln |= model.containsUndefinedLongNote();
		}
		return scoredb.findScoreData(hash.toString(), courseMode(ln, lnmode, option, constraint));
	}

	static int courseMode(boolean ln, int lnmode, int option, CourseData.CourseDataConstraint[] constraint) {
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
		return (ln ? lnmode : 0) + option * 10 + hispeed * 100 + judge * 1000 + gauge * 10000;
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
		tryWriteScoreData(newscore, models, lnmode, option, constraint, updateScore);
	}

	/**
	 * コーススコアデータを書き込む
	 * @return 保存に失敗したらfalse
	 */
	public boolean tryWriteScoreData(ScoreData newscore, BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint, boolean updateScore) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return true;
		if (newscore == null) {
			return true;
		}
		final boolean[] saved = { false };
		runTrackedDbWrite(() -> {
			String hash = "";
			int totalnotes = 0;
			boolean ln = false;
			for (BMSModel model : models) {
				hash += model.getSHA256();
				totalnotes += model.getTotalNotes();
				ln |= model.containsUndefinedLongNote();
			}
			final int mode = courseMode(ln, lnmode, option, constraint);
			ScoreData score;
			try {
				score = scoredb.findScoreData(hash, mode);
			} catch (SQLException e) {
				Logger.getGlobal().severe("自己ベストを読み込めないため、コーススコアを保存しません:" + e.getMessage());
				return;
			}

			if (score == null) {
				score = new ScoreData();
				score.setMode(mode);
			}
			score.setSha256(hash);

			if (newscore.getClear() != Failed.id) {
				score.setClearcount(score.getClearcount() + 1);
			}

			final boolean clearImproved = score.getClear() < newscore.getClear();
			final boolean exImproved = updateScore && (score.getNotes() <= 0
					|| score.getRuleScore() < newscore.getRuleScore()
					|| (score.getNativeScore() < 0 && newscore.getNativeScore() >= 0));
			final boolean minbpImproved = updateScore && score.getMinbp() > newscore.getMinbp();
			final boolean comboImproved = updateScore && score.getCombo() < newscore.getCombo();

			ScoreLog log = updateScore(score, newscore, hash, updateScore);
			if (score.getNotes() <= 0) score.setNotes(totalnotes);

			score.setPlaycount(score.getPlaycount() + 1);
			score.setDate(Calendar.getInstance(TimeZone.getDefault()).getTimeInMillis() / 1000L);
			score.setScorehash(getScoreHash(score));
			saved[0] = scoredb.trySetScoreDataWithProvenance(score, newscore.getArrangementSource(),
					clearImproved, exImproved, minbpImproved, comboImproved);
			if (!saved[0]) {
				return;
			}
			if (log.getSha256() != null && scorelogdb != null) {
				log.setMode(score.getMode());
				log.setDate(score.getDate());
				scorelogdb.setScoreLog(log);
			}

			if (saved[0]) Logger.getGlobal().info("スコアデータベース更新完了 ");
		});
		return saved[0];
	}

	/**
	 * Strictly read-only rule-specific course best lookup. Never creates {@code score_<rule>.db} on read and
	 * never consults legacy single-song {@code score-lunaticrave2.db}.
	 */
	public ScoreData readRuleCourseBestReadOnly(SecondaryScoringRule rule, String[] hashes, boolean ln, int lnmode,
			int option, CourseData.CourseDataConstraint[] constraint) {
		if (hashes == null || hashes.length == 0) {
			return null;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			return readScoreData(hashes, ln, lnmode, option, constraint);
		}
		if (playerpath == null || player == null) {
			return null;
		}
		StringBuilder hash = new StringBuilder();
		for (String s : hashes) {
			hash.append(s);
		}
		Path scoreDbPath = Path.of(playerpath, player, "score" + rule.databaseSuffix() + ".db");
		if (!Files.isRegularFile(scoreDbPath)) {
			return null;
		}
		try {
			return RuleScoreStore.readBestReadOnly(scoreDbPath, null, hash.toString(),
					courseMode(ln, lnmode, option, constraint), rule.scoreRule());
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local course score for " + rule.id(), e);
			return null;
		}
	}

	public ScoreData readRuleCourseBest(SecondaryScoringRule rule, BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) {
		try {
			return findRuleCourseBest(rule, models, lnmode, option, constraint);
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read local course score for "
					+ (rule != null ? rule.id() : SecondaryScoringRule.BEATORAJA.id()), e);
			return null;
		}
	}

	public ScoreData readRuleCourseBest(SecondaryScoringRule rule, String[] hashes, boolean ln, int lnmode,
			int option, CourseData.CourseDataConstraint[] constraint) {
		return readRuleCourseBestReadOnly(rule, hashes, ln, lnmode, option, constraint);
	}

	/** Strictly read-only course best lookup throwing {@link SQLException} if unreadable; never creates DB files. */
	public ScoreData findRuleCourseBest(SecondaryScoringRule rule, BMSModel[] models, int lnmode, int option,
			CourseData.CourseDataConstraint[] constraint) throws SQLException {
		if (models == null || models.length == 0) {
			return null;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			return findScoreData(models, lnmode, option, constraint);
		}
		if (playerpath == null || player == null) {
			return null;
		}
		StringBuilder hash = new StringBuilder();
		boolean ln = false;
		for (BMSModel model : models) {
			hash.append(model.getSHA256());
			ln |= model.containsUndefinedLongNote();
		}
		Path scoreDbPath = Path.of(playerpath, player, "score" + rule.databaseSuffix() + ".db");
		if (!Files.isRegularFile(scoreDbPath)) {
			return null;
		}
		return RuleScoreStore.readBestReadOnly(scoreDbPath, null, hash.toString(),
				courseMode(ln, lnmode, option, constraint), rule.scoreRule());
	}

	/** Atomically writes a rule-specific course score into {@code score_<rule>.db} + {@code scorelog_<rule>.db}. */
	public boolean tryWriteRuleCourseScoreData(SecondaryScoringRule rule, ScoreData newscore, BMSModel[] models,
			int lnmode, int option, CourseData.CourseDataConstraint[] constraint, boolean updateScore) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("score write")) return true;
		if (newscore == null || models == null || models.length == 0) {
			return true;
		}
		if (rule == null || rule == SecondaryScoringRule.BEATORAJA) {
			return tryWriteScoreData(newscore, models, lnmode, option, constraint, updateScore);
		}
		final boolean[] saved = { false };
		runTrackedDbWrite(() -> {
			StringBuilder hash = new StringBuilder();
			int totalnotes = 0;
			boolean ln = false;
			for (BMSModel model : models) {
				hash.append(model.getSHA256());
				totalnotes += model.getTotalNotes();
				ln |= model.containsUndefinedLongNote();
			}
			final int mode = courseMode(ln, lnmode, option, constraint);
			try {
				getRuleScores(rule, true).writeCourse(hash.toString(), mode, totalnotes, newscore, updateScore);
				saved[0] = true;
			} catch (SQLException | ClassNotFoundException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not save local course score for " + rule.id(), e);
			}
		});
		return saved[0];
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
		return updateScore(score, newscore, hash, updateScore, false);
	}

	static ScoreLog updateScore(ScoreData score, ScoreData newscore, String hash, boolean updateScore, boolean exOnlyMetadata) {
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
		
		score.update(newscore, updateScore, exOnlyMetadata);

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
		ReplayStore store = getReplayStore();
		if (store == null || hash == null || hash.isEmpty()) {
			return false;
		}
		return store.existsSingle(ReplayStore.singleSlotKey(hash, ln, lnmode, index), rule);
	}

	public boolean existsReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return existsReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public boolean existsReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (models == null || models.length == 0) {
			return false;
		}
		String[] hash = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			BMSModel model = models[i];
			hash[i] = model.getSHA256();
			ln |= model.containsUndefinedLongNote();
		}
		return existsReplayData(hash, ln, lnmode, index, constraint, rule);
	}

	public boolean existsReplayData(String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return existsReplayData(hash, ln, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public boolean existsReplayData(String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		ReplayStore store = getReplayStore();
		if (store == null || hash == null || hash.length == 0) {
			return false;
		}
		return store.existsCourse(ReplayStore.courseSlotKey(hash, ln, lnmode, index, constraint), rule);
	}

	public enum ReplayLoadStatus {
		OK,
		MISSING,
		UNSUPPORTED_RULE,
		INVALID
	}

	/**
	 * Outcome of reading an explicit replay slot. Distinguishes an absent slot from an existing replay whose
	 * scoring rule was removed or whose payload failed parsing/validation (or course stage count checks),
	 * without modifying the underlying DB or legacy {@code .brd} file.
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
	 * Inspects a single-song replay slot for {@code rule}, checking the rule's SQLite replay DB first
	 * ({@code replay.db} / {@code replay_lr2.db}) and falling back read-only to legacy {@code .brd} files.
	 * Checks {@code primaryScoringRuleId} before {@code ReplayData.validate()} so removed-rule replays are
	 * always reported as {@code UNSUPPORTED_RULE}.
	 */
	public ReplayLoadResult<ReplayData> inspectReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		ReplayStore store = getReplayStore();
		if (store == null || model == null || model.getSHA256() == null) {
			return ReplayLoadResult.missing();
		}
		String slotKey = ReplayStore.singleSlotKey(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		return store.inspectSingle(slotKey, model.getSHA256(), rule);
	}

	/**
	 * Inspects a course replay slot, checking every stage's {@code primaryScoringRuleId} before validation and
	 * requiring the stored replay array length to match {@code models.length} (and be non-empty).
	 */
	public ReplayLoadResult<ReplayData[]> inspectReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return inspectReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public ReplayLoadResult<ReplayData[]> inspectReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (models == null || models.length == 0) {
			return ReplayLoadResult.invalid();
		}
		ReplayStore store = getReplayStore();
		if (store == null) {
			return ReplayLoadResult.missing();
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return store.inspectCourse(ReplayStore.courseSlotKey(hashes, ln, lnmode, index, constraint), rule);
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
		return ReplayStore.readReplayFile(path, type);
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
		ReplayStore store = getReplayStore();
		if (store == null || rd == null || model == null || model.getSHA256() == null) {
			return false;
		}
		String slotKey = ReplayStore.singleSlotKey(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		return store.writeSingle(rd, slotKey, model.getSHA256(), index, rule);
	}

	/**
	 * Saves a per-play replay log under {@code replaylog/YYYY-MM/DD/} and returns its
	 * player-relative path using forward slashes, or {@code null} when not saved.
	 */
	public String writeReplayLog(ReplayData rd) {
		return writeReplayLog(rd, ZoneId.systemDefault());
	}

	String writeReplayLog(ReplayData rd, ZoneId zone) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return null;
		if (rd == null) return null;
		boolean hasKeylog = rd.keylog != null && rd.keylog.length > 0;
		boolean hasKeyinput = rd.keyinput != null && !rd.keyinput.isEmpty();
		if (!hasKeylog && !hasKeyinput) {
			return null;
		}
		if (hasKeylog) {
			rd.shrink();
		}
		if (rd.keyinput == null || rd.keyinput.isEmpty()) {
			return null;
		}

		long epochSeconds = rd.date > 0 ? rd.date : Instant.now().getEpochSecond();
		ZonedDateTime timestampZdt = Instant.ofEpochSecond(epochSeconds).atZone(zone != null ? zone : ZoneId.systemDefault());
		String monthDir = REPLAY_LOG_MONTH_FORMATTER.format(timestampZdt);
		String dayDir = REPLAY_LOG_DAY_FORMATTER.format(timestampZdt);
		String timestamp = REPLAY_LOG_TIMESTAMP_FORMATTER.format(timestampZdt);

		Path targetDir = Paths.get(playerpath, player, "replaylog", monthDir, dayDir);
		try {
			Files.createDirectories(targetDir);
		} catch (IOException e) {
			Logger.getGlobal().log(Level.WARNING, "リプレイ履歴ディレクトリ作成失敗 : " + targetDir, e);
			return null;
		}

		Json json = new Json();
		json.setOutputType(OutputType.json);
		String payload = json.prettyPrint(rd);
		String baseName = timestamp;
		String fileName = baseName + ".brd";
		Path target = targetDir.resolve(fileName);
		for (int suffix = 1; Files.exists(target); suffix++) {
			fileName = baseName + "_" + suffix + ".brd";
			target = targetDir.resolve(fileName);
		}

		try (var writer = new OutputStreamWriter(
				new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(target))), StandardCharsets.UTF_8)) {
			writer.write(payload);
			return "replaylog/" + monthDir + "/" + dayDir + "/" + fileName;
		} catch (IOException e) {
			Logger.getGlobal().log(Level.WARNING, "リプレイ履歴保存失敗 : " + target, e);
			return null;
		}
	}

	public ReplayData[] readReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return readReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public ReplayData[] readReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (models == null || models.length == 0) {
			return null;
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return this.readReplayData(hashes, ln, lnmode, index, constraint, rule);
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
		return readReplayData(hash, ln, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public ReplayData[] readReplayData(String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		ReplayStore store = getReplayStore();
		if (store == null || hash == null || hash.length == 0) {
			return null;
		}
		return store.readCourse(ReplayStore.courseSlotKey(hash, ln, lnmode, index, constraint), rule);
	}

	public boolean wrireReplayData(ReplayData[] rd, BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		return wrireReplayData(rd, models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public boolean wrireReplayData(ReplayData[] rd, BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		if (models == null || models.length == 0) {
			return false;
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return this.wrireReplayData(rd, hashes, ln, lnmode, index, constraint, rule);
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
		return wrireReplayData(rd, hash, ln, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public boolean wrireReplayData(ReplayData[] rd, String[] hash, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		ReplayStore store = getReplayStore();
		if (store == null || rd == null || hash == null || hash.length == 0) {
			return false;
		}
		return store.writeCourse(rd, ReplayStore.courseSlotKey(hash, ln, lnmode, index, constraint), rule);
	}

	public void deleteReplayData(BMSModel model, int lnmode, int index) {
		deleteReplayData(model, lnmode, index, SecondaryScoringRule.BEATORAJA);
	}

	public void deleteReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return;
		ReplayStore store = getReplayStore();
		if (store == null || model == null || model.getSHA256() == null) {
			return;
		}
		String slotKey = ReplayStore.singleSlotKey(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		store.deleteSingle(slotKey, index, rule);
	}

	public void deleteReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		deleteReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public void deleteReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return;
		if (models == null || models.length == 0) {
			return;
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		deleteReplayData(hashes, ln, lnmode, index, constraint, rule);
	}

	public void deleteReplayData(String[] hashes, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint) {
		deleteReplayData(hashes, ln, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA);
	}

	public void deleteReplayData(String[] hashes, boolean ln, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return;
		ReplayStore store = getReplayStore();
		if (store == null || hashes == null || hashes.length == 0) {
			return;
		}
		store.deleteCourse(ReplayStore.courseSlotKey(hashes, ln, lnmode, index, constraint), rule);
	}

	/**
	 * Exports a single-song replay to {@code outputPath} as a standard gzip-JSON {@code .brd} file without
	 * clobbering an existing file ({@code overwrite=false}). Strictly read-only on replay DBs.
	 */
	public boolean exportReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule, Path outputPath) {
		return exportReplayData(model, lnmode, index, rule, outputPath, false);
	}

	public boolean exportReplayData(BMSModel model, int lnmode, int index, SecondaryScoringRule rule,
			Path outputPath, boolean overwrite) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		ReplayStore store = getReplayStore();
		if (store == null || model == null || model.getSHA256() == null) {
			return false;
		}
		String slotKey = ReplayStore.singleSlotKey(model.getSHA256(), model.containsUndefinedLongNote(), lnmode, index);
		return store.exportSingle(slotKey, model.getSHA256(), rule, outputPath, overwrite);
	}

	/**
	 * Exports a course replay to {@code outputPath} as a standard gzip-JSON {@code .brd} file without
	 * clobbering an existing file ({@code overwrite=false}). Strictly read-only on replay DBs.
	 */
	public boolean exportReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, Path outputPath) {
		return exportReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA, outputPath, false);
	}

	public boolean exportReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, Path outputPath, boolean overwrite) {
		return exportReplayData(models, lnmode, index, constraint, SecondaryScoringRule.BEATORAJA, outputPath, overwrite);
	}

	public boolean exportReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule, Path outputPath) {
		return exportReplayData(models, lnmode, index, constraint, rule, outputPath, false);
	}

	public boolean exportReplayData(BMSModel[] models, int lnmode, int index,
			CourseData.CourseDataConstraint[] constraint, SecondaryScoringRule rule, Path outputPath, boolean overwrite) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) return false;
		ReplayStore store = getReplayStore();
		if (store == null || models == null || models.length == 0) {
			return false;
		}
		String[] hashes = new String[models.length];
		boolean ln = false;
		for (int i = 0; i < models.length; i++) {
			hashes[i] = models[i].getSHA256();
			ln |= models[i].containsUndefinedLongNote();
		}
		return store.exportCourse(ReplayStore.courseSlotKey(hashes, ln, lnmode, index, constraint),
				rule, outputPath, overwrite);
	}

	/** Non-destructively imports valid legacy {@code .brd} replays into {@code replay.db} / {@code replay_lr2.db}. */
	public ReplayStore.ImportReport importLegacyReplays(SecondaryScoringRule rule) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("replay write")) {
			return new ReplayStore.ImportReport(0, 0, 0, 0);
		}
		ReplayStore store = getReplayStore();
		return store != null ? store.importLegacyReplays(rule) : new ReplayStore.ImportReport(0, 0, 0, 0);
	}
}
