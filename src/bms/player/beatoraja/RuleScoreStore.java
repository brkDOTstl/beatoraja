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
	private final Path bestLogPath;
	private final Path historyPath;
	private final SQLiteDataSource source;
	private final QueryRunner query = new QueryRunner();

	RuleScoreStore(Path profile, String suffix) throws SQLException, ClassNotFoundException {
		var scorePath = profile.resolve("score" + suffix + ".db");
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

	/**
	 * Batched read matching {@link ScoreDatabaseAccessor#getScoreDatas(ScoreDataCollector, SongData[], int)} semantics:
	 * opens one connection, chunks {@code IN} queries up to {@link ScoreDatabaseAccessor#SCORE_QUERY_BATCH_SIZE},
	 * fetches matching {@code native_score} rows on the same connection, sets {@code scoreRule}, and preserves
	 * {@code null} for songs without a score row.
	 */
	void readBests(ScoreDataCollector collector, SongData[] songs, int lnmode, BMSPlayerRule scoreRule) throws SQLException {
		if (songs == null || songs.length == 0) {
			return;
		}
		try (var connection = source.getConnection()) {
			readBestsPass(connection, collector, songs, lnmode, true, scoreRule);
			readBestsPass(connection, collector, songs, 0, false, scoreRule);
		}
	}

	private void readBestsPass(Connection connection, ScoreDataCollector collector, SongData[] songs, int mode,
			boolean hasln, BMSPlayerRule scoreRule) throws SQLException {
		boolean anyMatching = false;
		final Set<String> distinctHashes = new LinkedHashSet<>();
		for (SongData song : songs) {
			if (song != null && song.hasUndefinedLongNote() == hasln) {
				anyMatching = true;
				final String sha256 = song.getSha256();
				if (sha256 != null && !sha256.isEmpty()) {
					distinctHashes.add(sha256);
				}
			}
		}
		if (!anyMatching) {
			return;
		}
		if (distinctHashes.isEmpty()) {
			for (SongData song : songs) {
				if (song != null && song.hasUndefinedLongNote() == hasln) {
					collector.collect(song, null);
				}
			}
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
					query.query(connection, sql, SCORE_HANDLER, params));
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
			if (!foundHashes.isEmpty()) {
				readNativeScoresBatch(connection, bySha256, foundHashes, mode);
			}
		}
		for (SongData song : songs) {
			if (song != null && song.hasUndefinedLongNote() == hasln) {
				collector.collect(song, bySha256.get(song.getSha256()));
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
			var diff = PlayDataAccessor.updateScore(best, score, score.getSha256(), true);
			var trophies = ScoreTrophies.forAttempt(score);
			best.setTrophy(ScoreTrophies.merge(best.getTrophy(), trophies));
			score.setTrophy(ScoreTrophies.merge(null, trophies));
			best.setPlaycount(best.getPlaycount() + 1);
			if (score.getClear() > ClearType.Failed.id) best.setClearcount(best.getClearcount() + 1);
			best.setDate(Math.max(best.getDate(), date));
			best.setScorehash(PlayDataAccessor.getScoreHash(best));
			scores.setScoreData(connection, best);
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
