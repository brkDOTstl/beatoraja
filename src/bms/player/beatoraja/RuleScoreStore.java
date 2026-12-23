package bms.player.beatoraja;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.dbutils.QueryRunner;
import org.apache.commons.dbutils.ResultSetHandler;
import org.apache.commons.dbutils.handlers.BeanListHandler;
import org.apache.commons.dbutils.handlers.ScalarHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import bms.player.beatoraja.PlayDataAccessor.ScoreAttempt;
import bms.player.beatoraja.PlayDataAccessor.ScoreOutcome;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.song.SongData;

/** Coordinates the standard score accessors across attached, rule-specific SQLite files. */
final class RuleScoreStore implements AutoCloseable {
	private static final String LR2_MIGRATION = "score-lunaticrave2.db:v1";
	private static final String[] JUDGMENT_COLUMNS = {
			"epg", "lpg", "egr", "lgr", "egd", "lgd", "ebd", "lbd", "epr", "lpr", "ems", "lms"
	};
	private static final ResultSetHandler<List<ScoreData>> SCORE_HANDLER = new BeanListHandler<>(ScoreData.class);

	private final ScoreDatabaseAccessor scores;
	private final ScoreLogDatabaseAccessor bestLog;
	private final ScoreDataLogDatabaseAccessor history;
	private final Path scorePath;
	private final Path bestLogPath;
	private final Path historyPath;
	private final SQLiteDataSource source;
	private final QueryRunner query = new QueryRunner();
	private final boolean exOnlyMetadata;

	RuleScoreStore(Path profile, String suffix) throws SQLException, ClassNotFoundException {
		exOnlyMetadata = "_lr2".equals(suffix);
		scorePath = profile.resolve("score" + suffix + ".db");
		bestLogPath = profile.resolve("scorelog" + suffix + ".db");
		historyPath = profile.resolve("scoredatalog" + suffix + ".db");
		scores = new ScoreDatabaseAccessor(scorePath.toString());
		scores.createTable();
		bestLog = new ScoreLogDatabaseAccessor(bestLogPath.toString());
		history = new ScoreDataLogDatabaseAccessor(historyPath.toString());
		history.createAttemptColumns();
		var config = new SQLiteConfig();
		config.setBusyTimeout(1_000);
		config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
		source = new SQLiteDataSource(config);
		source.setUrl("jdbc:sqlite:" + scorePath);
		try (var connection = source.getConnection()) {
			query.update(connection, """
					CREATE TABLE IF NOT EXISTS native_score (
					sha256 TEXT NOT NULL, mode INTEGER NOT NULL, native_score INTEGER NOT NULL,
					native_max_score INTEGER NOT NULL, PRIMARY KEY (sha256, mode))
					""");
		}
	}

	ScoreData readBest(String sha256, int mode) throws SQLException {
		try (var connection = source.getConnection()) {
			var best = scores.getScoreData(connection, sha256, mode);
			readNativeScore(connection, best);
			return best;
		}
	}

	ScoreProvenanceStore.BestMetricSources readBestProvenance(String sha256, int mode) throws SQLException {
		return readBestProvenanceReadOnly(scorePath, sha256, mode);
	}

	static ScoreProvenanceStore.BestMetricSources readBestProvenanceReadOnly(
			Path scoreDbPath, String sha256, int mode) throws SQLException {
		if (scoreDbPath == null || sha256 == null || sha256.isEmpty() || !Files.isRegularFile(scoreDbPath)) {
			return null;
		}
		var cfg = new SQLiteConfig();
		cfg.setReadOnly(true);
		cfg.setBusyTimeout(1_000);
		cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
		try (var connection = cfg.createConnection("jdbc:sqlite:" + scoreDbPath.toAbsolutePath())) {
			return ScoreProvenanceStore.readBestSourcesReadOnly(connection, "main", sha256, mode);
		}
	}

	/**
	 * Batched read matching {@link ScoreDatabaseAccessor#getScoreDatas(ScoreDataCollector, SongData[], int)} semantics:
	 * opens one {@code BEGIN DEFERRED} snapshot transaction, chunks {@code IN} queries up to
	 * {@link ScoreDatabaseAccessor#SCORE_QUERY_BATCH_SIZE}, fetches matching {@code native_score} rows on the same
	 * snapshot, sets {@code scoreRule}, commits and closes the connection BEFORE invoking {@code collector.collect},
	 * and preserves input order, duplicates, and {@code null} for songs without a score row.
	 */
	void readBests(ScoreDataCollector collector, SongData[] songs, int lnmode, BMSPlayerRule scoreRule) throws SQLException {
		if (songs == null || songs.length == 0) {
			return;
		}
		final ScoreData[] results = new ScoreData[songs.length];
		var cfg = new SQLiteConfig();
		cfg.setReadOnly(true);
		cfg.setBusyTimeout(1_000);
		cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
		try (var connection = cfg.createConnection("jdbc:sqlite:" + scorePath.toAbsolutePath())) {
			connection.setAutoCommit(false);
			try {
				readBestsIntoArray(connection, query, songs, lnmode, true, true, scoreRule, results);
				readBestsIntoArray(connection, query, songs, 0, false, true, scoreRule, results);
				connection.commit();
			} catch (SQLException | RuntimeException e) {
				try {
					connection.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				throw e;
			}
		}
		emitCollectedResults(collector, songs, results);
	}

	/**
	 * Strictly read-only single-song lookup for {@code score_<rule>.db} (plus optional unmigrated legacy
	 * {@code score-lunaticrave2.db}). Opens only existing files with {@code SQLiteConfig.setReadOnly(true)} and
	 * {@code autoCommit=false} (single {@code BEGIN DEFERRED} snapshot), never creates any database or log files,
	 * returns {@code null} only when genuinely absent, and throws {@link SQLException} on transient read errors.
	 */
	static ScoreData readBestReadOnly(Path scoreDbPath, Path legacyLr2Path, String sha256, int mode,
			BMSPlayerRule scoreRule) throws SQLException {
		if (sha256 == null || sha256.isEmpty()) {
			return null;
		}
		ScoreData best = null;
		boolean migrated = false;
		final QueryRunner runner = new QueryRunner();

		if (scoreDbPath != null && Files.isRegularFile(scoreDbPath)) {
			var cfg = new SQLiteConfig();
			cfg.setReadOnly(true);
			cfg.setBusyTimeout(1_000);
			cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
			try (var connection = cfg.createConnection("jdbc:sqlite:" + scoreDbPath.toAbsolutePath())) {
				connection.setAutoCommit(false);
				try {
					boolean hasScore = tableExists(connection, "score");
					boolean hasNativeScore = tableExists(connection, "native_score");
					boolean hasMigration = tableExists(connection, "score_store_migration");
					if (hasScore) {
						for (ScoreData candidate : Validatable.removeInvalidElements(runner.query(
								connection, "SELECT * FROM score WHERE sha256 = ? AND mode = ?", SCORE_HANDLER, sha256, mode))) {
							if (best == null || candidate.getClear() > best.getClear()) {
								best = candidate;
							}
						}
						if (best != null) {
							best.setRule(scoreRule);
							if (hasNativeScore) {
								try (var stmt = connection.prepareStatement(
										"SELECT native_score, native_max_score FROM native_score WHERE sha256 = ? AND mode = ?")) {
									stmt.setString(1, sha256);
									stmt.setInt(2, mode);
									try (var rows = stmt.executeQuery()) {
										if (rows.next()) {
											best.setNativeScore(rows.getInt(1));
											best.setNativeMaxScore(rows.getInt(2));
										}
									}
								}
							}
						}
					}
					if (hasMigration) {
						try (var stmt = connection.prepareStatement("SELECT 1 FROM score_store_migration WHERE id = ?")) {
							stmt.setString(1, LR2_MIGRATION);
							try (var rs = stmt.executeQuery()) {
								migrated = rs.next();
							}
						}
					}
					connection.commit();
				} catch (SQLException | RuntimeException e) {
					try {
						connection.rollback();
					} catch (SQLException rollback) {
						e.addSuppressed(rollback);
					}
					throw e;
				}
			}
		}

		if (legacyLr2Path != null && Files.isRegularFile(legacyLr2Path) && !migrated) {
			var cfg = new SQLiteConfig();
			cfg.setReadOnly(true);
			cfg.setBusyTimeout(1_000);
			cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
			try (var connection = cfg.createConnection("jdbc:sqlite:" + legacyLr2Path.toAbsolutePath())) {
				connection.setAutoCommit(false);
				try {
					if (tableExists(connection, "play_history")) {
						try (var stmt = connection.prepareStatement(
								"SELECT * FROM play_history WHERE sha256 = ? AND mode = ? ORDER BY id")) {
							stmt.setString(1, sha256);
							stmt.setInt(2, mode);
							try (var rows = stmt.executeQuery()) {
								while (rows.next()) {
									ScoreAttempt attempt = legacyAttempt(rows);
									boolean allowed = rows.getInt("best_eligible") != 0;
									if (!(allowed && attempt.canUpdateBest())) {
										continue;
									}
									long date = rows.getLong("played_at");
									ScoreData score = attempt.toScoreData(null);
									score.setDate(date);
									if (best == null) {
										best = new ScoreData();
										best.setSha256(score.getSha256());
										best.setMode(score.getMode());
									}
									PlayDataAccessor.updateScore(best, score, score.getSha256(), true);
									var trophies = ScoreTrophies.forAttempt(score);
									best.setTrophy(ScoreTrophies.merge(best.getTrophy(), trophies));
									best.setPlaycount(best.getPlaycount() + 1);
									if (score.getClear() > ClearType.Failed.id) {
										best.setClearcount(best.getClearcount() + 1);
									}
									best.setDate(Math.max(best.getDate(), date));
									best.setScorehash(PlayDataAccessor.getScoreHash(best));
									best.setRule(scoreRule);
								}
							}
						}
					}
					connection.commit();
				} catch (SQLException | RuntimeException e) {
					try {
						connection.rollback();
					} catch (SQLException rollback) {
						e.addSuppressed(rollback);
					}
					throw e;
				}
			}
		}

		return best;
	}

	/**
	 * Strictly read-only batched lookup for {@code score_<rule>.db} (plus optional unmigrated legacy
	 * {@code score-lunaticrave2.db}). Opens only existing files with {@code SQLiteConfig.setReadOnly(true)} and
	 * {@code autoCommit=false} (single {@code BEGIN DEFERRED} snapshot), never creates any database or log files,
	 * and closes all SQLite connections BEFORE invoking {@code collector.collect(...)}.
	 */
	static void readBestsReadOnly(Path scoreDbPath, Path legacyLr2Path, ScoreDataCollector collector,
			SongData[] songs, int lnmode, BMSPlayerRule scoreRule) throws SQLException {
		if (songs == null || songs.length == 0) {
			return;
		}
		final ScoreData[] results = new ScoreData[songs.length];
		boolean migrated = false;
		final QueryRunner runner = new QueryRunner();

		if (scoreDbPath != null && Files.isRegularFile(scoreDbPath)) {
			var cfg = new SQLiteConfig();
			cfg.setReadOnly(true);
			cfg.setBusyTimeout(1_000);
			cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
			try (var connection = cfg.createConnection("jdbc:sqlite:" + scoreDbPath.toAbsolutePath())) {
				connection.setAutoCommit(false);
				try {
					boolean hasScore = tableExists(connection, "score");
					boolean hasNativeScore = tableExists(connection, "native_score");
					boolean hasMigration = tableExists(connection, "score_store_migration");
					if (hasScore) {
						readBestsIntoArray(connection, runner, songs, lnmode, true, hasNativeScore, scoreRule, results);
						readBestsIntoArray(connection, runner, songs, 0, false, hasNativeScore, scoreRule, results);
					}
					if (hasMigration) {
						try (var stmt = connection.prepareStatement("SELECT 1 FROM score_store_migration WHERE id = ?")) {
							stmt.setString(1, LR2_MIGRATION);
							try (var rs = stmt.executeQuery()) {
								migrated = rs.next();
							}
						}
					}
					connection.commit();
				} catch (SQLException | RuntimeException e) {
					try {
						connection.rollback();
					} catch (SQLException rollback) {
						e.addSuppressed(rollback);
					}
					throw e;
				}
			}
		}

		if (legacyLr2Path != null && Files.isRegularFile(legacyLr2Path) && !migrated) {
			mergeLegacyLr2ReadOnly(legacyLr2Path, songs, lnmode, scoreRule, results);
		}

		emitCollectedResults(collector, songs, results);
	}

	private static boolean tableExists(Connection connection, String tableName) throws SQLException {
		try (var stmt = connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
			stmt.setString(1, tableName);
			try (var rs = stmt.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static void readBestsIntoArray(Connection connection, QueryRunner runner, SongData[] songs, int mode,
			boolean hasln, boolean hasNativeScore, BMSPlayerRule scoreRule, ScoreData[] results) throws SQLException {
		final Set<String> distinctHashes = new LinkedHashSet<>();
		for (SongData song : songs) {
			if (song != null && song.hasUndefinedLongNote() == hasln) {
				final String sha256 = song.getSha256();
				if (sha256 != null && !sha256.isEmpty()) {
					distinctHashes.add(sha256);
				}
			}
		}
		if (distinctHashes.isEmpty()) {
			return;
		}
		final List<String> hashList = new ArrayList<>(distinctHashes);
		final Map<String, ScoreData> bySha256 = new HashMap<>(Math.min(hashList.size() * 2, 8192));
		final int batchSize = ScoreDatabaseAccessor.SCORE_QUERY_BATCH_SIZE;
		final int total = hashList.size();
		for (int offset = 0; offset < total; offset += batchSize) {
			final int count = Math.min(batchSize, total - offset);
			final String sql = buildSha256InQuery("SELECT * FROM score WHERE sha256 IN (", count);
			final Object[] params = new Object[count + 1];
			for (int i = 0; i < count; i++) {
				params[i] = hashList.get(offset + i);
			}
			params[count] = mode;
			final List<ScoreData> batchScores = Validatable.removeInvalidElements(
					runner.query(connection, sql, SCORE_HANDLER, params));
			if (batchScores.isEmpty()) {
				continue;
			}
			final List<String> foundHashes = new ArrayList<>(batchScores.size());
			for (ScoreData best : batchScores) {
				if (bySha256.putIfAbsent(best.getSha256(), best) == null) {
					best.setRule(scoreRule);
					foundHashes.add(best.getSha256());
				}
			}
			if (hasNativeScore && !foundHashes.isEmpty()) {
				readNativeScoresBatch(connection, bySha256, foundHashes, mode);
			}
		}
		for (int i = 0; i < songs.length; i++) {
			SongData song = songs[i];
			if (song != null && song.hasUndefinedLongNote() == hasln) {
				results[i] = bySha256.get(song.getSha256());
			}
		}
	}

	private static void mergeLegacyLr2ReadOnly(Path legacyLr2Path, SongData[] songs, int lnmode,
			BMSPlayerRule scoreRule, ScoreData[] results) throws SQLException {
		final Set<String> distinctHashes = new LinkedHashSet<>();
		final Map<String, ScoreData> merged = new HashMap<>();
		for (int i = 0; i < songs.length; i++) {
			SongData song = songs[i];
			if (song == null) continue;
			String sha = song.getSha256();
			if (sha == null || sha.isEmpty()) continue;
			distinctHashes.add(sha);
			int mode = song.hasUndefinedLongNote() ? lnmode : 0;
			if (results[i] != null) {
				merged.putIfAbsent(sha + ":" + mode, results[i]);
			}
		}
		if (distinctHashes.isEmpty()) {
			return;
		}
		var cfg = new SQLiteConfig();
		cfg.setReadOnly(true);
		cfg.setBusyTimeout(1_000);
		cfg.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
		try (var connection = cfg.createConnection("jdbc:sqlite:" + legacyLr2Path.toAbsolutePath())) {
			connection.setAutoCommit(false);
			try {
				if (!tableExists(connection, "play_history")) {
					connection.commit();
					return;
				}
				final List<String> hashList = new ArrayList<>(distinctHashes);
				final int batchSize = ScoreDatabaseAccessor.SCORE_QUERY_BATCH_SIZE;
				for (int offset = 0; offset < hashList.size(); offset += batchSize) {
					int count = Math.min(batchSize, hashList.size() - offset);
					StringBuilder sb = new StringBuilder(64 + count * 2);
					sb.append("SELECT * FROM play_history WHERE sha256 IN (");
					for (int i = 0; i < count; i++) {
						if (i > 0) sb.append(',');
						sb.append('?');
					}
					sb.append(") ORDER BY id");
					try (var stmt = connection.prepareStatement(sb.toString())) {
						for (int i = 0; i < count; i++) {
							stmt.setString(i + 1, hashList.get(offset + i));
						}
						try (var rows = stmt.executeQuery()) {
							while (rows.next()) {
								ScoreAttempt attempt = legacyAttempt(rows);
								boolean allowed = rows.getInt("best_eligible") != 0;
								if (!(allowed && attempt.canUpdateBest())) {
									continue;
								}
								long date = rows.getLong("played_at");
								ScoreData score = attempt.toScoreData(null);
								score.setDate(date);
								String key = score.getSha256() + ":" + score.getMode();
								ScoreData best = merged.get(key);
								if (best == null) {
									best = new ScoreData();
									best.setSha256(score.getSha256());
									best.setMode(score.getMode());
									merged.put(key, best);
								}
								PlayDataAccessor.updateScore(best, score, score.getSha256(), true);
								var trophies = ScoreTrophies.forAttempt(score);
								best.setTrophy(ScoreTrophies.merge(best.getTrophy(), trophies));
								best.setPlaycount(best.getPlaycount() + 1);
								if (score.getClear() > ClearType.Failed.id) {
									best.setClearcount(best.getClearcount() + 1);
								}
								best.setDate(Math.max(best.getDate(), date));
								best.setScorehash(PlayDataAccessor.getScoreHash(best));
								best.setRule(scoreRule);
							}
						}
					}
				}
				connection.commit();
			} catch (SQLException | RuntimeException e) {
				try {
					connection.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				throw e;
			}
		}
		for (int i = 0; i < songs.length; i++) {
			SongData song = songs[i];
			if (song == null) continue;
			String sha = song.getSha256();
			if (sha == null || sha.isEmpty()) continue;
			int mode = song.hasUndefinedLongNote() ? lnmode : 0;
			ScoreData best = merged.get(sha + ":" + mode);
			if (best != null) {
				best.setRule(scoreRule);
				results[i] = best;
			}
		}
	}

	private static void emitCollectedResults(ScoreDataCollector collector, SongData[] songs, ScoreData[] results) {
		for (int i = 0; i < songs.length; i++) {
			if (songs[i] != null) {
				collector.collect(songs[i], results[i]);
			}
		}
	}

	private static void readNativeScoresBatch(Connection connection, Map<String, ScoreData> bySha256,
			List<String> foundHashes, int mode) throws SQLException {
		final String sql = buildSha256InQuery(
				"SELECT sha256, native_score, native_max_score FROM native_score WHERE sha256 IN (",
				foundHashes.size());
		try (var statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < foundHashes.size(); i++) {
				statement.setString(i + 1, foundHashes.get(i));
			}
			statement.setInt(foundHashes.size() + 1, mode);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					ScoreData best = bySha256.get(rows.getString(1));
					if (best != null) {
						best.setNativeScore(rows.getInt(2));
						best.setNativeMaxScore(rows.getInt(3));
					}
				}
			}
		}
	}

	private static String buildSha256InQuery(String prefix, int count) {
		final StringBuilder sb = new StringBuilder(prefix.length() + count * 2 + 16);
		sb.append(prefix);
		for (int i = 0; i < count; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append('?');
		}
		sb.append(") AND mode = ?");
		return sb.toString();
	}

	private void readNativeScore(Connection connection, ScoreData score) throws SQLException {
		if (score == null) return;
		try (var statement = connection.prepareStatement("SELECT native_score, native_max_score FROM native_score WHERE sha256 = ? AND mode = ?")) {
			statement.setString(1, score.getSha256());
			statement.setInt(2, score.getMode());
			try (var rows = statement.executeQuery()) {
				if (rows.next()) {
					score.setNativeScore(rows.getInt(1));
					score.setNativeMaxScore(rows.getInt(2));
				}
			}
		}
	}

	void write(ScoreAttempt attempt, boolean allowed) throws SQLException {
		inTransaction(null, connection -> save(connection, attempt, allowed, System.currentTimeMillis() / 1000));
	}

	void writeCourse(String hash, int mode, int totalnotes, ScoreData newscore, boolean updateScore) throws SQLException {
		inTransaction(null, connection -> saveCourse(connection, hash, mode, totalnotes, newscore, updateScore,
				System.currentTimeMillis() / 1000L));
	}

	private void saveCourse(Connection connection, String hash, int mode, int totalnotes,
			ScoreData newscore, boolean updateScore, long date) throws SQLException {
		var best = scores.getScoreData(connection, hash, mode);
		if (best == null) {
			best = new ScoreData();
			best.setMode(mode);
		}
		best.setSha256(hash);
		if (newscore.getClear() > ClearType.Failed.id) {
			best.setClearcount(best.getClearcount() + 1);
		}
		final boolean clearImproved = best.getClear() < newscore.getClear();
		final boolean exImproved = updateScore && (best.getNotes() <= 0
				|| best.getRuleScore() < newscore.getRuleScore()
				|| (best.getNativeScore() < 0 && newscore.getNativeScore() >= 0));
		final boolean minbpImproved = updateScore && best.getMinbp() > newscore.getMinbp();
		final boolean comboImproved = updateScore && best.getCombo() < newscore.getCombo();

		var diff = PlayDataAccessor.updateScore(best, newscore, hash, updateScore, exOnlyMetadata);
		if (best.getNotes() <= 0) {
			best.setNotes(totalnotes);
		}
		best.setPlaycount(best.getPlaycount() + 1);
		best.setDate(Math.max(best.getDate(), date));
		best.setScorehash(PlayDataAccessor.getScoreHash(best));
		scores.setScoreData(connection, best);
		ScoreProvenanceStore.updateBestSources(connection, "main", best.getSha256(), best.getMode(),
				newscore.getArrangementSource(), clearImproved, exImproved, minbpImproved, comboImproved);
		if (diff.getSha256() != null) {
			diff.setMode(best.getMode());
			diff.setDate(best.getDate());
			bestLog.setScoreLog(connection, diff);
		}
	}

	void addKeyPressCounts(List<ScoreDatabaseAccessor.KeyPressCount> counts) {
		scores.addKeyPressCounts(ScoreDatabaseAccessor.today(), counts);
	}

	List<ScoreDatabaseAccessor.KeyPressCount> readKeyPressCounts(boolean todayOnly) {
		return scores.getKeyPressCounts(todayOnly ? ScoreDatabaseAccessor.today() : -1);
	}

	/** Releases the pooled connections of all three rule-specific files. */
	@Override
	public void close() {
		try (var s = scores; var b = bestLog; var h = history) {
			// Closed in reverse order with exception suppression by try-with-resources.
		}
	}

	void importLegacyLr2(Path legacy) throws SQLException {
		if (!Files.exists(legacy)) return;
		inTransaction(legacy, connection -> {
			query.update(connection, "CREATE TABLE IF NOT EXISTS main.score_store_migration (id TEXT PRIMARY KEY)");
			if (query.update(connection, "INSERT OR IGNORE INTO main.score_store_migration VALUES (?)", LR2_MIGRATION) == 0) {
				return;
			}
			// The old database wrote the history and aggregate together. Replaying eligible rows
			// in order reconstructs the aggregate and also provides the new best-update log.
			try (var statement = connection.createStatement();
				 var rows = statement.executeQuery("SELECT * FROM legacy.play_history ORDER BY id")) {
				while (rows.next()) {
					save(connection, legacyAttempt(rows), rows.getInt("best_eligible") != 0, rows.getLong("played_at"));
				}
			}
		});
	}

	private static ScoreAttempt legacyAttempt(ResultSet row) throws SQLException {
		var counts = new ArrayList<Integer>(12);
		for (String column : JUDGMENT_COLUMNS) counts.add(row.getInt(column));
		try {
			return new ScoreAttempt(row.getString("sha256"), row.getInt("mode"),
					ScoreOutcome.valueOf(row.getString("outcome")), row.getInt("notes"), row.getInt("passed"),
					row.getInt("combo"), row.getInt("minbp"), ClearType.getClearTypeByID(row.getInt("clear")),
					row.getInt("gauge"), row.getFloat("gauge_value"), counts);
		} catch (IllegalArgumentException | NullPointerException e) {
			throw new SQLException("Invalid entry in legacy LR2 history", e);
		}
	}

	private void save(Connection connection, ScoreAttempt attempt, boolean allowed, long date) throws SQLException {
		boolean eligible = allowed && attempt.canUpdateBest();
		var score = attempt.toScoreData(null);
		score.setDate(date);
		if (eligible) {
			var best = scores.getScoreData(connection, score.getSha256(), score.getMode());
			readNativeScore(connection, best);
			if (best == null) {
				best = new ScoreData();
				best.setSha256(score.getSha256());
				best.setMode(score.getMode());
			}
			final boolean clearImproved = best.getClear() < score.getClear();
			final boolean exImproved = best.getNotes() <= 0
					|| best.getRuleScore() < score.getRuleScore()
					|| (best.getNativeScore() < 0 && score.getNativeScore() >= 0);
			final boolean minbpImproved = best.getMinbp() > score.getMinbp();
			final boolean comboImproved = best.getCombo() < score.getCombo();
			var diff = PlayDataAccessor.updateScore(best, score, score.getSha256(), true, exOnlyMetadata);
			var trophies = ScoreTrophies.forAttempt(score);
			best.setTrophy(ScoreTrophies.merge(best.getTrophy(), trophies));
			score.setTrophy(ScoreTrophies.merge(null, trophies));
			best.setPlaycount(best.getPlaycount() + 1);
			if (score.getClear() > ClearType.Failed.id) best.setClearcount(best.getClearcount() + 1);
			best.setDate(Math.max(best.getDate(), date));
			best.setScorehash(PlayDataAccessor.getScoreHash(best));
			scores.setScoreData(connection, best);
			ScoreProvenanceStore.updateBestSources(connection, "main", best.getSha256(), best.getMode(),
					score.getArrangementSource(), clearImproved, exImproved, minbpImproved, comboImproved);
			if (best.getNativeScore() >= 0) {
				query.update(connection, "INSERT OR REPLACE INTO main.native_score VALUES (?, ?, ?, ?)",
						best.getSha256(), best.getMode(), best.getNativeScore(), best.getNativeMaxScore());
			}
			if (diff.getSha256() != null) {
				diff.setDate(date);
				diff.setMode(score.getMode());
				bestLog.setScoreLog(connection, diff);
			}
			score.setPlaycount(best.getPlaycount());
			score.setClearcount(best.getClearcount());
		}
		score.setScorehash(PlayDataAccessor.getScoreHash(score));
		history.setScoreDataLog(connection, score, attempt, eligible);
	}

	private void inTransaction(Path legacy, Transaction action) throws SQLException {
		try (var connection = source.getConnection()) {
			query.update(connection, "ATTACH DATABASE ? AS bestlog", bestLogPath.toString());
			query.update(connection, "ATTACH DATABASE ? AS history", historyPath.toString());
			if (legacy != null) {
				query.update(connection, "ATTACH DATABASE ? AS legacy", legacy.toUri().toASCIIString() + "?mode=ro");
			}
			// SQLite only guarantees an atomic commit across files with a disk-backed main
			// database and rollback journals, not WAL.
			for (String schema : new String[]{"main", "bestlog", "history"}) {
				var mode = query.query(connection, "PRAGMA " + schema + ".journal_mode=DELETE", new ScalarHandler<String>());
				if (!"delete".equalsIgnoreCase(mode)) throw new SQLException("Could not enable rollback journal for " + schema);
				query.update(connection, "PRAGMA " + schema + ".synchronous=FULL");
			}
			connection.setAutoCommit(false);
			try {
				action.run(connection);
				connection.commit();
			} catch (SQLException | RuntimeException e) {
				try {
					connection.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				throw e;
			}
		}
	}

	@FunctionalInterface
	private interface Transaction {
		void run(Connection connection) throws SQLException;
	}
}
