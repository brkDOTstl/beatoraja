package bms.player.beatoraja.song;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.HashSet;
import java.util.Set;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConfig.SynchronousMode;
import org.sqlite.SQLiteDataSource;

/**
 * Schema DDL, binary hash encoding helpers, search-text normalization, and fail-closed
 * validation for {@code songlib_v2.db} (Track 2 Phase 2B, RFC Rev 2).
 */
public final class SongLibV2Schema {

	public static final String SCHEMA_VERSION = "2";
	public static final int QUERY_BATCH_SIZE = 500;
	public static final int IMPORT_BATCH_SIZE = 1000;

	private static final byte[] SQLITE_HEADER_MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] EMPTY_BYTES = new byte[0];
	private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();

	private static final Set<String> REQUIRED_TABLES = Set.of(
			"songlib_meta",
			"library_root",
			"container",
			"folder_entry",
			"chart",
			"chart_graph",
			"chart_location",
			"chart_resource_issue",
			"chart_fts");

	private SongLibV2Schema() {
	}

	/**
	 * Creates the standard {@link SQLiteConfig} for read-write {@code songlib_v2.db} access.
	 * Setting per-connection pragmas on {@link SQLiteConfig} ensures pooled connections remain
	 * reusable while always enforcing {@code foreign_keys=ON} and {@code mmap_size=268435456}.
	 */
	public static SQLiteConfig createReadWriteConfig() {
		SQLiteConfig conf = new SQLiteConfig();
		conf.setBusyTimeout(5000);
		conf.setTempStore(SQLiteConfig.TempStore.MEMORY);
		conf.setSynchronous(SynchronousMode.NORMAL);
		conf.enforceForeignKeys(true);
		conf.setPragma(SQLiteConfig.Pragma.MMAP_SIZE, "268435456");
		return conf;
	}

	public static SQLiteDataSource createDataSource(String filepath) {
		SQLiteDataSource ds = new SQLiteDataSource(createReadWriteConfig());
		ds.setUrl("jdbc:sqlite:" + filepath);
		return ds;
	}

	/**
	 * Checks whether {@code dbPath} is an existing, non-empty, regular SQLite file with a valid
	 * {@code songlib_v2.db} schema ({@code schema_version = '2'} and all required tables).
	 * Strictly read-only: never creates, truncates, or modifies {@code dbPath}.
	 */
	public static boolean isValidExistingDb(Path dbPath) {
		if (dbPath == null) {
			return false;
		}
		try {
			if (!Files.isRegularFile(dbPath) || Files.size(dbPath) < 100L) {
				return false;
			}
			if (!hasSqliteHeader(dbPath)) {
				return false;
			}
		} catch (IOException e) {
			return false;
		}

		SQLiteConfig conf = new SQLiteConfig();
		conf.setReadOnly(true);
		conf.setBusyTimeout(2000);
		// Use immutable=1 only when no non-empty WAL exists so we never create -shm files
		// while still validating cleanly if an uncheckpointed WAL is present.
		boolean hasWal = bms.player.beatoraja.PlayDataAccessor.hasNonEmptyWal(dbPath);
		String url;
		if (!hasWal) {
			conf.setOpenMode(org.sqlite.SQLiteOpenMode.READONLY);
			conf.setOpenMode(org.sqlite.SQLiteOpenMode.OPEN_URI);
			url = toImmutableReadOnlyUri(dbPath);
		} else {
			url = "jdbc:sqlite:" + dbPath.toAbsolutePath();
		}

		SQLiteDataSource ds = new SQLiteDataSource(conf);
		ds.setUrl(url);
		try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
			Set<String> tables = new HashSet<>();
			try (ResultSet rs = stmt.executeQuery(
					"SELECT name FROM sqlite_master WHERE type IN ('table', 'view')")) {
				while (rs.next()) {
					tables.add(rs.getString(1));
				}
			}
			if (!tables.containsAll(REQUIRED_TABLES)) {
				return false;
			}
			try (ResultSet rs = stmt.executeQuery(
					"SELECT value FROM songlib_meta WHERE key = 'schema_version'")) {
				return rs.next() && SCHEMA_VERSION.equals(rs.getString(1));
			}
		} catch (SQLException e) {
			return false;
		}
	}

	public static boolean hasSqliteHeader(Path path) throws IOException {
		byte[] header = new byte[SQLITE_HEADER_MAGIC.length];
		try (InputStream in = Files.newInputStream(path)) {
			int read = 0;
			while (read < header.length) {
				int n = in.read(header, read, header.length - read);
				if (n < 0) {
					return false;
				}
				read += n;
			}
		}
		for (int i = 0; i < SQLITE_HEADER_MAGIC.length; i++) {
			if (header[i] != SQLITE_HEADER_MAGIC[i]) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Builds a strictly read-only, immutable SQLite URI ({@code file:...?mode=ro&immutable=1})
	 * that never creates {@code -wal} or {@code -shm} sidecar files next to the source DB.
	 */
	public static String toImmutableReadOnlyUri(Path path) {
		Path abs = path.toAbsolutePath().normalize();
		String raw = abs.toString().replace('\\', '/');
		StringBuilder encoded = new StringBuilder(raw.length() + 32);
		encoded.append("jdbc:sqlite:file:");
		if (!raw.startsWith("/")) {
			encoded.append('/');
		}
		byte[] utf8 = raw.getBytes(StandardCharsets.UTF_8);
		for (byte b : utf8) {
			int c = b & 0xFF;
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
					|| c == '/' || c == ':' || c == '-' || c == '_' || c == '.' || c == '~') {
				encoded.append((char) c);
			} else {
				encoded.append('%');
				encoded.append(Character.toUpperCase(HEX_LOWER[(c >>> 4) & 0xF]));
				encoded.append(Character.toUpperCase(HEX_LOWER[c & 0xF]));
			}
		}
		encoded.append("?mode=ro&immutable=1");
		return encoded.toString();
	}

	public static void createCoreSchema(Connection conn) throws SQLException {
		try (Statement stmt = conn.createStatement()) {
			stmt.execute("""
					CREATE TABLE IF NOT EXISTS songlib_meta (
					    key   TEXT PRIMARY KEY,
					    value TEXT NOT NULL
					)""");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS library_root (
					    root_id         INTEGER PRIMARY KEY,
					    label           TEXT,
					    abs_path        TEXT NOT NULL UNIQUE,
					    enabled         INTEGER NOT NULL DEFAULT 1,
					    offline         INTEGER NOT NULL DEFAULT 0,
					    last_scan_epoch INTEGER NOT NULL DEFAULT 0
					)""");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS container (
					    container_id INTEGER PRIMARY KEY,
					    root_id      INTEGER NOT NULL REFERENCES library_root(root_id),
					    parent_id    INTEGER,
					    rel_path     TEXT NOT NULL,
					    kind         INTEGER NOT NULL DEFAULT 0,
					    mtime_ns     INTEGER NOT NULL DEFAULT 0,
					    size_bytes   INTEGER NOT NULL DEFAULT 0,
					    entry_count  INTEGER NOT NULL DEFAULT 0,
					    UNIQUE(root_id, rel_path)
					)""");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS folder_entry (
					    path     TEXT PRIMARY KEY,
					    title    TEXT,
					    subtitle TEXT,
					    command  TEXT,
					    type     INTEGER NOT NULL DEFAULT 0,
					    banner   TEXT,
					    parent   TEXT,
					    date     INTEGER NOT NULL DEFAULT 0,
					    adddate  INTEGER NOT NULL DEFAULT 0,
					    max      INTEGER NOT NULL DEFAULT 0
					)""");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_folder_entry_parent ON folder_entry(parent)");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS chart (
					    chart_id          INTEGER PRIMARY KEY,
					    sha256            UNIQUE NOT NULL,
					    md5,
					    charthash,
					    title             TEXT NOT NULL DEFAULT '',
					    subtitle          TEXT NOT NULL DEFAULT '',
					    genre             TEXT NOT NULL DEFAULT '',
					    artist            TEXT NOT NULL DEFAULT '',
					    subartist         TEXT NOT NULL DEFAULT '',
					    search_text       TEXT NOT NULL DEFAULT '',
					    mode              INTEGER NOT NULL DEFAULT 0,
					    level             INTEGER NOT NULL DEFAULT 0,
					    difficulty        INTEGER NOT NULL DEFAULT 0,
					    notes             INTEGER NOT NULL DEFAULT 0,
					    length            INTEGER NOT NULL DEFAULT 0,
					    minbpm            INTEGER NOT NULL DEFAULT 0,
					    maxbpm            INTEGER NOT NULL DEFAULT 0,
					    mainbpm           REAL NOT NULL DEFAULT 0,
					    judge             INTEGER NOT NULL DEFAULT 0,
					    feature           INTEGER NOT NULL DEFAULT 0,
					    first_added_epoch INTEGER NOT NULL DEFAULT 0,
					    has_info          INTEGER NOT NULL DEFAULT 0,
					    n                 INTEGER NOT NULL DEFAULT 0,
					    ln                INTEGER NOT NULL DEFAULT 0,
					    s                 INTEGER NOT NULL DEFAULT 0,
					    ls                INTEGER NOT NULL DEFAULT 0,
					    total             REAL NOT NULL DEFAULT 0,
					    density           REAL NOT NULL DEFAULT 0,
					    peakdensity       REAL NOT NULL DEFAULT 0,
					    enddensity        REAL NOT NULL DEFAULT 0
					)""");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_chart_md5 ON chart(md5)");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_chart_charthash ON chart(charthash)");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS chart_graph (
					    chart_id   INTEGER PRIMARY KEY REFERENCES chart(chart_id) ON DELETE CASCADE,
					    fmt        INTEGER NOT NULL DEFAULT 2,
					    graph_blob BLOB NOT NULL
					)""");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS chart_location (
					    loc_id          INTEGER PRIMARY KEY,
					    chart_id        INTEGER NOT NULL REFERENCES chart(chart_id) ON DELETE CASCADE,
					    root_id         INTEGER REFERENCES library_root(root_id),
					    container_id    INTEGER REFERENCES container(container_id),
					    path            TEXT NOT NULL UNIQUE,
					    folder          TEXT NOT NULL DEFAULT '',
					    parent          TEXT NOT NULL DEFAULT '',
					    rel_path        TEXT NOT NULL DEFAULT '',
					    entry_path      TEXT,
					    file_size       INTEGER NOT NULL DEFAULT 0,
					    mtime_ns        INTEGER NOT NULL DEFAULT 0,
					    stagefile       TEXT DEFAULT '',
					    banner          TEXT DEFAULT '',
					    backbmp         TEXT DEFAULT '',
					    preview         TEXT DEFAULT '',
					    content_flags   INTEGER NOT NULL DEFAULT 0,
					    favorite        INTEGER NOT NULL DEFAULT 0,
					    tag             TEXT DEFAULT '',
					    date            INTEGER NOT NULL DEFAULT 0,
					    adddate         INTEGER NOT NULL DEFAULT 0,
					    availability    INTEGER NOT NULL DEFAULT 0,
					    last_seen_epoch INTEGER NOT NULL DEFAULT 0
					)""");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_loc_chart ON chart_location(chart_id)");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_loc_folder ON chart_location(folder)");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_loc_parent ON chart_location(parent)");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_loc_root ON chart_location(root_id)");
			stmt.execute("CREATE INDEX IF NOT EXISTS idx_loc_container ON chart_location(container_id)");

			stmt.execute("""
					CREATE TABLE IF NOT EXISTS chart_resource_issue (
					    loc_id               INTEGER PRIMARY KEY REFERENCES chart_location(loc_id) ON DELETE CASCADE,
					    version              INTEGER NOT NULL DEFAULT 1,
					    checkdate            INTEGER NOT NULL DEFAULT 0,
					    sound_events         INTEGER NOT NULL DEFAULT 0,
					    sound_missing_events INTEGER NOT NULL DEFAULT 0,
					    bga_refs             INTEGER NOT NULL DEFAULT 0,
					    bga_missing          INTEGER NOT NULL DEFAULT 0,
					    ambiguous_entries_json TEXT,
					    missing_json         TEXT
					)""");

			stmt.execute("""
					CREATE VIEW IF NOT EXISTS song AS
					SELECT
					    CASE typeof(c.md5) WHEN 'blob' THEN lower(hex(c.md5)) ELSE COALESCE(c.md5, '') END AS md5,
					    CASE typeof(c.sha256) WHEN 'blob' THEN lower(hex(c.sha256)) ELSE c.sha256 END AS sha256,
					    c.title, c.subtitle, c.genre, c.artist, c.subartist,
					    COALESCE(l.tag, '') AS tag,
					    l.path, l.folder,
					    COALESCE(l.stagefile, '') AS stagefile,
					    COALESCE(l.banner, '') AS banner,
					    COALESCE(l.backbmp, '') AS backbmp,
					    COALESCE(l.preview, '') AS preview,
					    l.parent,
					    c.level, c.difficulty, c.maxbpm, c.minbpm, c.length, c.mode, c.judge, c.feature,
					    l.content_flags AS content,
					    l.date, l.favorite, l.adddate,
					    c.notes,
					    CASE typeof(c.charthash) WHEN 'blob' THEN lower(hex(c.charthash)) ELSE COALESCE(c.charthash, '') END AS charthash
					FROM chart_location l
					JOIN chart c ON c.chart_id = l.chart_id""");

			stmt.execute("""
					CREATE VIEW IF NOT EXISTS information AS
					SELECT
					    CASE typeof(sha256) WHEN 'blob' THEN lower(hex(sha256)) ELSE sha256 END AS sha256,
					    n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm
					FROM chart
					WHERE has_info = 1""");
		}
	}

	public static void createFtsAndTriggers(Connection conn) throws SQLException {
		try (Statement stmt = conn.createStatement()) {
			stmt.execute("""
					CREATE VIRTUAL TABLE IF NOT EXISTS chart_fts USING fts5(
					    search_text,
					    content='chart',
					    content_rowid='chart_id',
					    tokenize='trigram'
					)""");

			stmt.execute("""
					CREATE TRIGGER IF NOT EXISTS chart_ai AFTER INSERT ON chart BEGIN
					    INSERT INTO chart_fts(rowid, search_text) VALUES (new.chart_id, new.search_text);
					END""");

			stmt.execute("""
					CREATE TRIGGER IF NOT EXISTS chart_ad AFTER DELETE ON chart BEGIN
					    INSERT INTO chart_fts(chart_fts, rowid, search_text) VALUES ('delete', old.chart_id, old.search_text);
					END""");

			stmt.execute("""
					CREATE TRIGGER IF NOT EXISTS chart_au AFTER UPDATE OF search_text ON chart BEGIN
					    INSERT INTO chart_fts(chart_fts, rowid, search_text) VALUES ('delete', old.chart_id, old.search_text);
					    INSERT INTO chart_fts(rowid, search_text) VALUES (new.chart_id, new.search_text);
					END""");
		}
	}

	public static void rebuildFts(Connection conn) throws SQLException {
		try (Statement stmt = conn.createStatement()) {
			stmt.execute("INSERT INTO chart_fts(chart_fts) VALUES('rebuild')");
		}
	}

	public static void writeSchemaVersionMeta(Connection conn) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement(
				"INSERT OR REPLACE INTO songlib_meta(key, value) VALUES ('schema_version', ?)")) {
			ps.setString(1, SCHEMA_VERSION);
			ps.executeUpdate();
		}
	}

	/**
	 * Exact equivalent of SQLite {@code rtrim(title||' '||subtitle||' '||artist||' '||subartist||' '||genre)}
	 * with NULL columns normalized to {@code ""}.
	 */
	public static String buildSearchText(String title, String subtitle, String artist, String subartist, String genre) {
		String t = title != null ? title : "";
		String st = subtitle != null ? subtitle : "";
		String a = artist != null ? artist : "";
		String sa = subartist != null ? subartist : "";
		String g = genre != null ? genre : "";
		StringBuilder sb = new StringBuilder(t.length() + st.length() + a.length() + sa.length() + g.length() + 4);
		sb.append(t).append(' ').append(st).append(' ').append(a).append(' ').append(sa).append(' ').append(g);
		int end = sb.length();
		while (end > 0 && sb.charAt(end - 1) == ' ') {
			end--;
		}
		return sb.substring(0, end);
	}

	/**
	 * Binds a hash column using the RFC Rev 2 binary/text rule:
	 * canonical lowercase {@code expectedHexLen}-hex -> compact BLOB,
	 * {@code ""} -> {@code X''}, {@code null} -> {@code NULL},
	 * any non-canonical string -> verbatim {@code TEXT}.
	 */
	public static void bindHash(PreparedStatement ps, int paramIndex, String hash, int expectedHexLen)
			throws SQLException {
		if (hash == null) {
			ps.setNull(paramIndex, Types.NULL);
		} else if (hash.isEmpty()) {
			ps.setBytes(paramIndex, EMPTY_BYTES);
		} else if (hash.length() == expectedHexLen && isCanonicalLowerHex(hash)) {
			ps.setBytes(paramIndex, hexToBytes(hash));
		} else {
			ps.setString(paramIndex, hash);
		}
	}

	public static Object encodeHashValue(String hash, int expectedHexLen) {
		if (hash == null) {
			return null;
		}
		if (hash.isEmpty()) {
			return EMPTY_BYTES;
		}
		if (hash.length() == expectedHexLen && isCanonicalLowerHex(hash)) {
			return hexToBytes(hash);
		}
		return hash;
	}

	public static String readHashNonNull(ResultSet rs, int columnIndex) throws SQLException {
		String s = readHashNullable(rs, columnIndex);
		return s != null ? s : "";
	}

	public static String readHashNullable(ResultSet rs, int columnIndex) throws SQLException {
		Object obj = rs.getObject(columnIndex);
		if (obj == null) {
			return null;
		}
		if (obj instanceof byte[] bytes) {
			return bytes.length == 0 ? "" : bytesToLowerHex(bytes);
		}
		return obj.toString();
	}

	public static boolean isCanonicalLowerHex(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
				return false;
			}
		}
		return true;
	}

	public static byte[] hexToBytes(String hex) {
		int len = hex.length();
		byte[] out = new byte[len / 2];
		for (int i = 0; i < out.length; i++) {
			int hi = hexDigit(hex.charAt(i * 2));
			int lo = hexDigit(hex.charAt(i * 2 + 1));
			out[i] = (byte) ((hi << 4) | lo);
		}
		return out;
	}

	public static String bytesToLowerHex(byte[] bytes) {
		char[] out = new char[bytes.length * 2];
		for (int i = 0; i < bytes.length; i++) {
			int b = bytes[i] & 0xFF;
			out[i * 2] = HEX_LOWER[b >>> 4];
			out[i * 2 + 1] = HEX_LOWER[b & 0x0F];
		}
		return new String(out);
	}

	private static int hexDigit(char c) {
		return c <= '9' ? (c - '0') : (c - 'a' + 10);
	}
}
