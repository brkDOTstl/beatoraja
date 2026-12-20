package bms.player.beatoraja;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Write-only-on-mutation sidecar provenance tables for personal bests ({@code score_provenance})
 * and score-data logs ({@code scoredatalog_provenance}).
 *
 * <p>Read-only helpers strictly check {@code sqlite_master} first and never create or alter any
 * database table, preserving legacy {@code score} / {@code scoredatalog} schemas untouched.
 */
public final class ScoreProvenanceStore {

	public record BestMetricSources(
			String clearSource,
			String exscoreSource,
			String minbpSource,
			String maxcomboSource) {
	}

	public record AttemptProvenance(
			long logRowId,
			String source,
			String pattern) {
	}

	private ScoreProvenanceStore() {
	}

	private static String sanitizeSchema(String schema) {
		return "history".equals(schema) ? "history" : "main";
	}

	static boolean tableExists(Connection con, String schema, String tableName) throws SQLException {
		final String sc = sanitizeSchema(schema);
		try (PreparedStatement stmt = con.prepareStatement(
				"SELECT 1 FROM " + sc + ".sqlite_master WHERE type = 'table' AND name = ?")) {
			stmt.setString(1, tableName);
			try (ResultSet rs = stmt.executeQuery()) {
				return rs.next();
			}
		}
	}

	static long lastInsertRowId(Connection con) throws SQLException {
		try (Statement stmt = con.createStatement();
			 ResultSet rs = stmt.executeQuery("SELECT last_insert_rowid()")) {
			return rs.next() ? rs.getLong(1) : -1L;
		}
	}

	public static void updateBestSources(
			Connection con,
			String schema,
			String sha256,
			int mode,
			String attemptSource,
			boolean clearImproved,
			boolean exImproved,
			boolean minbpImproved,
			boolean comboImproved) throws SQLException {
		if (con == null || sha256 == null || sha256.isEmpty()
				|| !(clearImproved || exImproved || minbpImproved || comboImproved)) {
			return;
		}
		final String sc = sanitizeSchema(schema);
		final String normalizedSource = (attemptSource == null || attemptSource.isBlank()) ? null : attemptSource;
		if (normalizedSource == null) {
			if (!tableExists(con, sc, "score_provenance")) {
				return;
			}
		} else {
			try (Statement stmt = con.createStatement()) {
				stmt.executeUpdate(
						"CREATE TABLE IF NOT EXISTS " + sc + ".score_provenance ("
								+ "sha256 TEXT NOT NULL, "
								+ "mode INTEGER NOT NULL, "
								+ "clear_source TEXT, "
								+ "exscore_source TEXT, "
								+ "minbp_source TEXT, "
								+ "maxcombo_source TEXT, "
								+ "PRIMARY KEY (sha256, mode))");
			}
		}
		boolean rowFound = false;
		String clearSrc = null;
		String exSrc = null;
		String minbpSrc = null;
		String comboSrc = null;
		try (PreparedStatement sel = con.prepareStatement(
				"SELECT clear_source, exscore_source, minbp_source, maxcombo_source FROM "
						+ sc + ".score_provenance WHERE sha256 = ? AND mode = ?")) {
			sel.setString(1, sha256);
			sel.setInt(2, mode);
			try (ResultSet rs = sel.executeQuery()) {
				if (rs.next()) {
					rowFound = true;
					clearSrc = rs.getString(1);
					exSrc = rs.getString(2);
					minbpSrc = rs.getString(3);
					comboSrc = rs.getString(4);
				}
			}
		}
		if (normalizedSource == null && !rowFound) {
			return;
		}
		if (clearImproved) clearSrc = normalizedSource;
		if (exImproved) exSrc = normalizedSource;
		if (minbpImproved) minbpSrc = normalizedSource;
		if (comboImproved) comboSrc = normalizedSource;

		if (clearSrc == null && exSrc == null && minbpSrc == null && comboSrc == null) {
			try (PreparedStatement del = con.prepareStatement(
					"DELETE FROM " + sc + ".score_provenance WHERE sha256 = ? AND mode = ?")) {
				del.setString(1, sha256);
				del.setInt(2, mode);
				del.executeUpdate();
			}
			return;
		}

		try (PreparedStatement ins = con.prepareStatement(
				"INSERT OR REPLACE INTO " + sc + ".score_provenance "
						+ "(sha256, mode, clear_source, exscore_source, minbp_source, maxcombo_source) "
						+ "VALUES (?, ?, ?, ?, ?, ?)")) {
			ins.setString(1, sha256);
			ins.setInt(2, mode);
			ins.setString(3, clearSrc);
			ins.setString(4, exSrc);
			ins.setString(5, minbpSrc);
			ins.setString(6, comboSrc);
			ins.executeUpdate();
		}
	}

	public static BestMetricSources readBestSourcesReadOnly(
			Connection con, String schema, String sha256, int mode) throws SQLException {
		if (con == null || sha256 == null || sha256.isEmpty()) {
			return null;
		}
		final String sc = sanitizeSchema(schema);
		if (!tableExists(con, sc, "score_provenance")) {
			return null;
		}
		try (PreparedStatement sel = con.prepareStatement(
				"SELECT clear_source, exscore_source, minbp_source, maxcombo_source FROM "
						+ sc + ".score_provenance WHERE sha256 = ? AND mode = ?")) {
			sel.setString(1, sha256);
			sel.setInt(2, mode);
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new BestMetricSources(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));
			}
		}
	}

	public static void writeAttemptProvenance(
			Connection con, String schema, long logRowId, String source, String pattern) throws SQLException {
		if (con == null || logRowId <= 0L || source == null || source.isBlank()) {
			return;
		}
		final String sc = sanitizeSchema(schema);
		try (Statement stmt = con.createStatement()) {
			stmt.executeUpdate(
					"CREATE TABLE IF NOT EXISTS " + sc + ".scoredatalog_provenance ("
							+ "log_rowid INTEGER PRIMARY KEY, "
							+ "arrangement_source TEXT, "
							+ "arrangement_pattern TEXT)");
		}
		try (PreparedStatement ins = con.prepareStatement(
				"INSERT OR REPLACE INTO " + sc + ".scoredatalog_provenance "
						+ "(log_rowid, arrangement_source, arrangement_pattern) VALUES (?, ?, ?)")) {
			ins.setLong(1, logRowId);
			ins.setString(2, source);
			ins.setString(3, pattern);
			ins.executeUpdate();
		}
	}

	public static AttemptProvenance readAttemptProvenanceReadOnly(
			Connection con, String schema, long logRowId) throws SQLException {
		if (con == null || logRowId <= 0L) {
			return null;
		}
		final String sc = sanitizeSchema(schema);
		if (!tableExists(con, sc, "scoredatalog_provenance")) {
			return null;
		}
		try (PreparedStatement sel = con.prepareStatement(
				"SELECT log_rowid, arrangement_source, arrangement_pattern FROM "
						+ sc + ".scoredatalog_provenance WHERE log_rowid = ?")) {
			sel.setLong(1, logRowId);
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new AttemptProvenance(rs.getLong(1), rs.getString(2), rs.getString(3));
			}
		}
	}

	public static AttemptProvenance readLatestAttemptProvenanceReadOnly(
			Connection con, String schema, String sha256, int mode) throws SQLException {
		if (con == null || sha256 == null || sha256.isEmpty()) {
			return null;
		}
		final String sc = sanitizeSchema(schema);
		if (!tableExists(con, sc, "scoredatalog_provenance") || !tableExists(con, sc, "scoredatalog")) {
			return null;
		}
		try (PreparedStatement sel = con.prepareStatement(
				"SELECT p.log_rowid, p.arrangement_source, p.arrangement_pattern "
						+ "FROM (SELECT rowid AS log_rowid FROM " + sc + ".scoredatalog "
						+ "WHERE sha256 = ? AND mode = ? ORDER BY rowid DESC LIMIT 1) latest "
						+ "LEFT JOIN " + sc + ".scoredatalog_provenance p ON p.log_rowid = latest.log_rowid")) {
			sel.setString(1, sha256);
			sel.setInt(2, mode);
			try (ResultSet rs = sel.executeQuery()) {
				if (!rs.next() || rs.getObject(1) == null) {
					return null;
				}
				return new AttemptProvenance(rs.getLong(1), rs.getString(2), rs.getString(3));
			}
		}
	}
}
