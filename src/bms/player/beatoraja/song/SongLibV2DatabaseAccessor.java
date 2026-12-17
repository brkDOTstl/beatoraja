package bms.player.beatoraja.song;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.BMSONDecoder;
import bms.player.beatoraja.Config.SongArchiveExtractMode;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PooledSQLiteDataSource;
import bms.player.beatoraja.Validatable;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.song.archive.SongArchives;

/**
 * Unified {@code songlib_v2.db} implementation of {@link SongDatabaseAccessor} (Track 2 Phase 2B,
 * RFC Rev 2).
 *
 * <p>Key design properties:
 * <ul>
 *   <li>Direct, zero-reflection JDBC with manual {@link ResultSet} mapping (zero Commons DbUtils).</li>
 *   <li>Normalized {@code chart} + {@code chart_location} + compressed {@code chart_graph} + sparse
 *       {@code chart_resource_issue} + {@code folder_entry} + {@code library_root} + {@code container}.</li>
 *   <li>Hybrid FTS5 {@code trigram} + {@code LIKE} search with strict Unicode code-point gating and
 *       100% legacy {@code LIKE} result parity.</li>
 *   <li>Online-location preference ({@code availability ASC, loc_id ASC}) when deduplicating multi-location
 *       charts, and offline root preservation during updates.</li>
 *   <li>In-DB compatibility views ({@code song} and {@code information}) so cross-DB scoring queries
 *       never {@code ATTACH songinfo.db}.</li>
 *   <li>Fail-closed on pre-existing invalid/corrupt/0-byte DB files (never truncates or overwrites).</li>
 * </ul>
 */
public class SongLibV2DatabaseAccessor implements SongDatabaseAccessor, AutoCloseable {

	private static final boolean OS_IS_WINDOWS =
			System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

	private static final Pattern LIKE_WILDCARD_SPLIT = Pattern.compile("[%_]+");

	private static final String SONG_COLUMNS =
			"c.md5, c.sha256, c.title, c.subtitle, c.genre, c.artist, c.subartist, "
					+ "COALESCE(l.tag, ''), l.path, l.folder, COALESCE(l.stagefile, ''), COALESCE(l.banner, ''), "
					+ "COALESCE(l.backbmp, ''), COALESCE(l.preview, ''), l.parent, "
					+ "c.level, c.difficulty, c.maxbpm, c.minbpm, c.length, c.mode, c.judge, c.feature, "
					+ "l.content_flags, l.date, l.favorite, l.adddate, c.notes, c.charthash";

	private static final String DEDUP_OUTER_COLUMNS =
			"md5, sha256, title, subtitle, genre, artist, subartist, "
					+ "tag, path, folder, stagefile, banner, backbmp, preview, parent, "
					+ "level, difficulty, maxbpm, minbpm, length, mode, judge, feature, "
					+ "content_flags, date, favorite, adddate, notes, charthash";

	private static final String DEDUP_INNER_COLUMNS =
			"c.md5 AS md5, c.sha256 AS sha256, c.title AS title, c.subtitle AS subtitle, "
					+ "c.genre AS genre, c.artist AS artist, c.subartist AS subartist, "
					+ "COALESCE(l.tag, '') AS tag, l.path AS path, l.folder AS folder, "
					+ "COALESCE(l.stagefile, '') AS stagefile, COALESCE(l.banner, '') AS banner, "
					+ "COALESCE(l.backbmp, '') AS backbmp, COALESCE(l.preview, '') AS preview, l.parent AS parent, "
					+ "c.level AS level, c.difficulty AS difficulty, c.maxbpm AS maxbpm, c.minbpm AS minbpm, "
					+ "c.length AS length, c.mode AS mode, c.judge AS judge, c.feature AS feature, "
					+ "l.content_flags AS content_flags, l.date AS date, l.favorite AS favorite, l.adddate AS adddate, "
					+ "c.notes AS notes, c.charthash AS charthash, "
					+ "ROW_NUMBER() OVER (PARTITION BY c.chart_id ORDER BY l.availability ASC, l.loc_id ASC) AS rn";

	private static final String FOLDER_COLUMNS =
			"title, subtitle, command, path, banner, parent, type, date, adddate, max";

	private final PooledSQLiteDataSource ds;
	private final Path dbPath;
	private final Path root;
	private final SongReviewAccessor reviewdb;
	private final String reviewpath;
	private final boolean scanSongArchives;
	private final SongArchiveExtractMode songArchiveExtractMode;

	private static final int WRITE_BATCH_SIZE = 100;
	private static final int WRITE_BUSY_RETRIES = 10;

	private Map<String, SongReview> songReviewCache = Collections.emptyMap();
	private boolean songReviewCacheLoaded;
	private final AtomicLong songMetadataRevision = new AtomicLong();
	private final AtomicLong lastScanEpoch = new AtomicLong();
	private final AtomicBoolean closed = new AtomicBoolean();

	private final AtomicLong ftsQueryCount = new AtomicLong();
	private final AtomicLong likeFallbackQueryCount = new AtomicLong();
	private final AtomicLong graphBlobLoadCount = new AtomicLong();
	private final AtomicLong scalarInfoBatchCount = new AtomicLong();

	private final List<SQLiteSongDatabaseAccessor.SongDatabaseAccessorPlugin> plugins = new ArrayList<>();

	public SongLibV2DatabaseAccessor(String filepath, String[] bmsroot) throws ClassNotFoundException {
		this(filepath, bmsroot, null, false, SongArchiveExtractMode.NO_TEMPORARY_FILES);
	}

	public SongLibV2DatabaseAccessor(String filepath, String[] bmsroot, String reviewpath)
			throws ClassNotFoundException {
		this(filepath, bmsroot, reviewpath, false, SongArchiveExtractMode.NO_TEMPORARY_FILES);
	}

	public SongLibV2DatabaseAccessor(String filepath, String[] bmsroot, String reviewpath,
			boolean scanSongArchives, SongArchiveExtractMode songArchiveExtractMode)
			throws ClassNotFoundException {
		Class.forName("org.sqlite.JDBC");
		this.dbPath = filepath != null && !filepath.isEmpty() && !":memory:".equals(filepath)
				? Paths.get(filepath) : null;
		this.root = Paths.get(".");
		this.reviewpath = reviewpath;
		this.scanSongArchives = scanSongArchives;
		this.songArchiveExtractMode = Objects.requireNonNullElse(songArchiveExtractMode,
				SongArchiveExtractMode.NO_TEMPORARY_FILES);

		boolean existed = this.dbPath != null && Files.exists(this.dbPath);
		if (existed) {
			if (!SongLibV2Schema.isValidExistingDb(this.dbPath)) {
				throw new IllegalStateException("Invalid or corrupt existing songlib_v2.db: " + this.dbPath);
			}
		} else if (this.dbPath != null && PreviewGuard.blocks("songdb write")) {
			throw new IllegalStateException("Blocked creating songlib_v2.db during preview: " + this.dbPath);
		}

		if (!existed && this.dbPath != null) {
			Path parent = this.dbPath.toAbsolutePath().getParent();
			if (parent != null) {
				try {
					Files.createDirectories(parent);
				} catch (IOException e) {
					throw new IllegalStateException("Failed to create parent directory for songlib_v2.db: " + parent, e);
				}
			}
		}

		this.ds = new PooledSQLiteDataSource(SongLibV2Schema.createDataSource(filepath));
		this.reviewdb = reviewpath != null && !reviewpath.isEmpty() ? new SongReviewAccessor(reviewpath) : null;

		try {
			if (!existed) {
				initializeNewDatabase();
			} else {
				enableWalModeQuietly();
			}
			migrateLegacySongReviews();
		} catch (SQLException e) {
			close();
			throw new IllegalStateException("Failed to initialize songlib_v2.db: " + e.getMessage(), e);
		}
	}

	public static boolean isValidExistingDb(Path path) {
		return SongLibV2Schema.isValidExistingDb(path);
	}

	public static boolean isValidExistingDb(String filepath) {
		if (filepath == null || filepath.isEmpty() || ":memory:".equals(filepath)) {
			return false;
		}
		try {
			return SongLibV2Schema.isValidExistingDb(Paths.get(filepath));
		} catch (InvalidPathException e) {
			return false;
		}
	}

	/** Creates a {@link SongLibV2InformationAccessor} sharing this accessor's connection pool and counters. */
	public SongLibV2InformationAccessor createInformationAccessor() {
		return new SongLibV2InformationAccessor(this);
	}

	public void addPlugin(SQLiteSongDatabaseAccessor.SongDatabaseAccessorPlugin plugin) {
		if (plugin != null) {
			plugins.add(plugin);
		}
	}

	PooledSQLiteDataSource sharedDataSource() {
		return ds;
	}

	Path dbPath() {
		return dbPath;
	}

	boolean isClosed() {
		return closed.get();
	}

	AtomicLong graphBlobLoadCounter() {
		return graphBlobLoadCount;
	}

	AtomicLong scalarInfoBatchCounter() {
		return scalarInfoBatchCount;
	}

	public long ftsQueryCount() {
		return ftsQueryCount.get();
	}

	public long likeFallbackQueryCount() {
		return likeFallbackQueryCount.get();
	}

	public long graphBlobLoadCount() {
		return graphBlobLoadCount.get();
	}

	public long scalarInfoBatchCount() {
		return scalarInfoBatchCount.get();
	}

	public void resetQueryCounters() {
		ftsQueryCount.set(0L);
		likeFallbackQueryCount.set(0L);
		graphBlobLoadCount.set(0L);
		scalarInfoBatchCount.set(0L);
	}

	private void initializeNewDatabase() throws SQLException {
		try (Connection conn = ds.getConnection()) {
			try (Statement stmt = conn.createStatement()) {
				stmt.execute("PRAGMA journal_mode=WAL");
			}
			conn.setAutoCommit(false);
			try {
				SongLibV2Schema.createCoreSchema(conn);
				SongLibV2Schema.createFtsAndTriggers(conn);
				SongLibV2Schema.writeSchemaVersionMeta(conn);
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		}
		checkpointWal();
	}

	private void enableWalModeQuietly() {
		try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
			stmt.execute("PRAGMA journal_mode=WAL");
		} catch (SQLException e) {
			Logger.getGlobal().fine("songlib_v2 WAL mode skipped: " + e.getMessage());
		}
	}

	public void checkpointWal() {
		if (dbPath == null || closed.get()) {
			return;
		}
		try (Connection conn = ds.getConnection();
			 Statement stmt = conn.createStatement();
			 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
			if (rs.next()) {
				rs.getInt(1);
			}
		} catch (SQLException e) {
			Logger.getGlobal().fine("songlib_v2 WAL checkpoint skipped: " + e.getMessage());
		}
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		if (dbPath != null) {
			try (Connection conn = ds.getConnection();
				 Statement stmt = conn.createStatement();
				 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
				if (rs.next()) {
					rs.getInt(1);
				}
			} catch (SQLException e) {
				Logger.getGlobal().fine("songlib_v2 WAL checkpoint skipped on close: " + e.getMessage());
			}
		}
		if (reviewdb != null) {
			reviewdb.close();
		}
		ds.close();
	}

	private void migrateLegacySongReviews() {
		if (reviewdb == null || PreviewGuard.blocks("songdb write")) {
			return;
		}
		try (Connection conn = ds.getConnection()) {
			List<SongData> legacyReviews = new ArrayList<>();
			try (PreparedStatement ps = conn.prepareStatement(
					"SELECT c.sha256, COALESCE(l.tag, ''), l.favorite "
							+ "FROM chart_location l JOIN chart c ON c.chart_id = l.chart_id "
							+ "WHERE (l.tag IS NOT NULL AND l.tag != '') OR l.favorite > 0");
				 ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					SongData sd = new SongData();
					sd.setSha256(SongLibV2Schema.readHashNonNull(rs, 1));
					sd.setTag(rs.getString(2));
					sd.setFavorite(rs.getInt(3));
					legacyReviews.add(sd);
				}
			}
			if (legacyReviews.isEmpty()) {
				return;
			}
			Map<String, SongReview> existingReviews = reviewdb.getSongReviews();
			List<SongData> migrationTargets = new ArrayList<>();
			for (SongData legacyReview : legacyReviews) {
				SongReview existingReview = existingReviews.get(legacyReview.getSha256());
				SongReview review = existingReview != null ? existingReview : new SongReview();
				review.setSha256(legacyReview.getSha256());
				boolean migrate = false;
				if ((review.getTag() == null || review.getTag().isEmpty())
						&& legacyReview.getTag() != null && !legacyReview.getTag().isEmpty()) {
					review.setTag(legacyReview.getTag());
					migrate = true;
				}
				if (review.getFavorite() == 0 && legacyReview.getFavorite() > 0) {
					review.setFavorite(legacyReview.getFavorite());
					migrate = true;
				}
				if (migrate) {
					legacyReview.setSongReview(review);
					migrationTargets.add(legacyReview);
				}
			}
			if (!migrationTargets.isEmpty()) {
				reviewdb.setSongReviews(migrationTargets.toArray(new SongData[0]));
			}
			try (Statement stmt = conn.createStatement()) {
				stmt.executeUpdate("UPDATE chart_location SET favorite = 0 WHERE favorite > 0");
			}
			songReviewCacheLoaded = false;
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 legacy review migration failed: " + e.getMessage());
		}
	}

	private SongData[] toSongDataArray(List<SongData> songs) {
		List<SongData> validSongs = Validatable.removeInvalidElements(songs);
		applySongReviews(validSongs);
		return validSongs.toArray(new SongData[validSongs.size()]);
	}

	private void applySongReviews(List<SongData> songs) {
		if (songs == null || songs.isEmpty()) {
			return;
		}
		Map<String, SongReview> reviews = reviewdb != null ? getSongReviews() : Collections.emptyMap();
		for (SongData song : songs) {
			SongReview review = reviews.get(song.getSha256());
			if (review == null) {
				review = new SongReview();
				review.setSha256(song.getSha256());
			}
			song.setSongReview(review);
		}
	}

	private Map<String, SongReview> getSongReviews() {
		if (reviewdb == null) {
			return Collections.emptyMap();
		}
		if (!songReviewCacheLoaded) {
			songReviewCache = reviewdb.getSongReviews();
			songReviewCacheLoaded = true;
		}
		return songReviewCache;
	}

	private String getReviewedSongSource() {
		if (reviewpath == null || reviewpath.isEmpty()) {
			return "song";
		}
		return "(SELECT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist,"
				+ "COALESCE(review.tag, '') AS tag, path, folder, stagefile, banner, backbmp, preview, parent,"
				+ "level, difficulty, maxbpm, minbpm, length, mode, judge, feature, content, song.date AS date,"
				+ "((COALESCE(review.favorite, 0) & 3) | ((COALESCE(review.hidden, 0) & 3) << 2)) AS favorite, adddate, notes, charthash"
				+ " FROM song LEFT OUTER JOIN reviewdb.review AS review ON song.sha256 = review.sha256)";
	}

	private static SongData mapSongRow(ResultSet rs) throws SQLException {
		SongData sd = new SongData();
		sd.setMd5(SongLibV2Schema.readHashNonNull(rs, 1));
		sd.setSha256(SongLibV2Schema.readHashNonNull(rs, 2));
		sd.setTitle(nonNull(rs.getString(3)));
		sd.setSubtitle(nonNull(rs.getString(4)));
		sd.setGenre(nonNull(rs.getString(5)));
		sd.setArtist(nonNull(rs.getString(6)));
		sd.setSubartist(nonNull(rs.getString(7)));
		sd.setTag(nonNull(rs.getString(8)));
		String path = rs.getString(9);
		if (path != null) {
			sd.setPath(path);
		}
		sd.setFolder(nonNull(rs.getString(10)));
		sd.setStagefile(nonNull(rs.getString(11)));
		sd.setBanner(nonNull(rs.getString(12)));
		sd.setBackbmp(nonNull(rs.getString(13)));
		sd.setPreview(nonNull(rs.getString(14)));
		sd.setParent(nonNull(rs.getString(15)));
		sd.setLevel(rs.getInt(16));
		sd.setDifficulty(rs.getInt(17));
		sd.setMaxbpm(rs.getInt(18));
		sd.setMinbpm(rs.getInt(19));
		sd.setLength(rs.getInt(20));
		sd.setMode(rs.getInt(21));
		sd.setJudge(rs.getInt(22));
		sd.setFeature(rs.getInt(23));
		sd.setContent(rs.getInt(24));
		sd.setDate(rs.getInt(25));
		sd.setFavorite(rs.getInt(26));
		sd.setAdddate(rs.getInt(27));
		sd.setNotes(rs.getInt(28));
		sd.setCharthash(SongLibV2Schema.readHashNullable(rs, 29));
		return sd;
	}

	private static SongData mapScoringJoinRow(ResultSet rs) throws SQLException {
		SongData sd = new SongData();
		sd.setMd5(nonNull(rs.getString(1)));
		sd.setSha256(nonNull(rs.getString(2)));
		sd.setTitle(nonNull(rs.getString(3)));
		sd.setSubtitle(nonNull(rs.getString(4)));
		sd.setGenre(nonNull(rs.getString(5)));
		sd.setArtist(nonNull(rs.getString(6)));
		sd.setSubartist(nonNull(rs.getString(7)));
		String path = rs.getString(8);
		if (path != null) {
			sd.setPath(path);
		}
		sd.setFolder(nonNull(rs.getString(9)));
		sd.setStagefile(nonNull(rs.getString(10)));
		sd.setBanner(nonNull(rs.getString(11)));
		sd.setBackbmp(nonNull(rs.getString(12)));
		sd.setParent(nonNull(rs.getString(13)));
		sd.setLevel(rs.getInt(14));
		sd.setDifficulty(rs.getInt(15));
		sd.setMaxbpm(rs.getInt(16));
		sd.setMinbpm(rs.getInt(17));
		sd.setMode(rs.getInt(18));
		sd.setJudge(rs.getInt(19));
		sd.setFeature(rs.getInt(20));
		sd.setContent(rs.getInt(21));
		sd.setDate(rs.getInt(22));
		sd.setFavorite(rs.getInt(23));
		sd.setNotes(rs.getInt(24));
		sd.setAdddate(rs.getInt(25));
		sd.setPreview(nonNull(rs.getString(26)));
		sd.setLength(rs.getInt(27));
		sd.setCharthash(rs.getString(28));
		return sd;
	}

	private static FolderData mapFolderRow(ResultSet rs) throws SQLException {
		FolderData fd = new FolderData();
		fd.setTitle(rs.getString(1));
		fd.setSubtitle(rs.getString(2));
		fd.setCommand(rs.getString(3));
		fd.setPath(rs.getString(4));
		fd.setBanner(rs.getString(5));
		fd.setParent(rs.getString(6));
		fd.setType(rs.getInt(7));
		fd.setDate(rs.getInt(8));
		fd.setAdddate(rs.getInt(9));
		fd.setMax(rs.getInt(10));
		return fd;
	}

	private static String nonNull(String s) {
		return s != null ? s : "";
	}

	private static String resolveSongColumn(String key) {
		if (key == null) {
			return null;
		}
		return switch (key) {
			case "md5" -> "c.md5";
			case "sha256" -> "c.sha256";
			case "charthash" -> "c.charthash";
			case "title" -> "c.title";
			case "subtitle" -> "c.subtitle";
			case "genre" -> "c.genre";
			case "artist" -> "c.artist";
			case "subartist" -> "c.subartist";
			case "tag" -> "l.tag";
			case "path" -> "l.path";
			case "folder" -> "l.folder";
			case "stagefile" -> "l.stagefile";
			case "banner" -> "l.banner";
			case "backbmp" -> "l.backbmp";
			case "preview" -> "l.preview";
			case "parent" -> "l.parent";
			case "level" -> "c.level";
			case "difficulty" -> "c.difficulty";
			case "maxbpm" -> "c.maxbpm";
			case "minbpm" -> "c.minbpm";
			case "length" -> "c.length";
			case "mode" -> "c.mode";
			case "judge" -> "c.judge";
			case "feature" -> "c.feature";
			case "content" -> "l.content_flags";
			case "date" -> "l.date";
			case "favorite" -> "l.favorite";
			case "adddate" -> "l.adddate";
			case "notes" -> "c.notes";
			default -> null;
		};
	}

	private static String resolveFolderColumn(String key) {
		if (key == null) {
			return null;
		}
		return switch (key) {
			case "path", "title", "subtitle", "command", "banner", "parent", "type", "date", "adddate", "max" -> key;
			default -> null;
		};
	}

	@Override
	public SongData[] getSongDatas(String key, String value) {
		String col = resolveSongColumn(key);
		if (col == null) {
			Logger.getGlobal().warning("songlib_v2 rejected unsupported song key: " + key);
			return SongData.EMPTY;
		}
		String sql = "SELECT " + SONG_COLUMNS
				+ " FROM chart_location l JOIN chart c ON c.chart_id = l.chart_id"
				+ " WHERE " + col + " = ? ORDER BY l.availability ASC, l.loc_id ASC";
		try (Connection conn = ds.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
			if ("sha256".equals(key) || "charthash".equals(key)) {
				SongLibV2Schema.bindHash(ps, 1, value, 64);
			} else if ("md5".equals(key)) {
				SongLibV2Schema.bindHash(ps, 1, value, 32);
			} else {
				ps.setString(1, value);
			}
			List<SongData> results = new ArrayList<>();
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					results.add(mapSongRow(rs));
				}
			}
			return toSongDataArray(results);
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 getSongDatas(" + key + ") failed: " + e.getMessage());
			return SongData.EMPTY;
		}
	}

	@Override
	public SongData[] getSongDatasByParents(String[] parents) {
		return querySongsByLocationColumnIn("parent", parents);
	}

	@Override
	public SongData[] getSongDatasByFolders(String[] folders) {
		return querySongsByLocationColumnIn("folder", folders);
	}

	private SongData[] querySongsByLocationColumnIn(String column, String[] values) {
		if (values == null || values.length == 0) {
			return SongData.EMPTY;
		}
		Set<String> distinct = new LinkedHashSet<>();
		for (String v : values) {
			if (v != null && !v.isEmpty()) {
				distinct.add(v);
			}
		}
		if (distinct.isEmpty()) {
			return SongData.EMPTY;
		}
		List<String> list = new ArrayList<>(distinct);
		List<SongData> results = new ArrayList<>();
		try (Connection conn = ds.getConnection()) {
			for (int offset = 0; offset < list.size(); offset += SongLibV2Schema.QUERY_BATCH_SIZE) {
				int count = Math.min(SongLibV2Schema.QUERY_BATCH_SIZE, list.size() - offset);
				StringBuilder sb = new StringBuilder(160 + count * 2);
				sb.append("SELECT ").append(SONG_COLUMNS)
						.append(" FROM chart_location l JOIN chart c ON c.chart_id = l.chart_id WHERE l.")
						.append(column).append(" IN (");
				for (int i = 0; i < count; i++) {
					if (i > 0) sb.append(',');
					sb.append('?');
				}
				sb.append(") ORDER BY l.availability ASC, l.loc_id ASC");
				try (PreparedStatement ps = conn.prepareStatement(sb.toString())) {
					for (int i = 0; i < count; i++) {
						ps.setString(i + 1, list.get(offset + i));
					}
					try (ResultSet rs = ps.executeQuery()) {
						while (rs.next()) {
							results.add(mapSongRow(rs));
						}
					}
				}
			}
			return toSongDataArray(results);
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 batch query (" + column + ") failed: " + e.getMessage());
			return SongData.EMPTY;
		}
	}

	@Override
	public SongData[] getSongDatas(String[] hashes) {
		if (hashes == null || hashes.length == 0) {
			return SongData.EMPTY;
		}
		Set<String> sha256Set = new LinkedHashSet<>();
		Set<String> md5Set = new LinkedHashSet<>();
		for (String hash : hashes) {
			if (!SQLiteSongDatabaseAccessor.isHexHash(hash)) {
				continue;
			}
			if (hash.length() > 32) {
				sha256Set.add(hash);
			} else {
				md5Set.add(hash);
			}
		}
		if (sha256Set.isEmpty() && md5Set.isEmpty()) {
			return SongData.EMPTY;
		}

		Map<String, SongData> byPath = new LinkedHashMap<>();
		try (Connection conn = ds.getConnection()) {
			if (!sha256Set.isEmpty()) {
				queryHashesChunked(conn, "c.sha256", 64, new ArrayList<>(sha256Set), byPath);
			}
			if (!md5Set.isEmpty()) {
				queryHashesChunked(conn, "c.md5", 32, new ArrayList<>(md5Set), byPath);
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 hash batch query failed: " + e.getMessage());
			return SongData.EMPTY;
		}
		if (byPath.isEmpty()) {
			return SongData.EMPTY;
		}
		List<SongData> sorted = SQLiteSongDatabaseAccessor.sortByHashPosition(new ArrayList<>(byPath.values()), hashes);
		return toSongDataArray(sorted);
	}

	private static void queryHashesChunked(Connection conn, String col, int expectedHexLen,
			List<String> hashes, Map<String, SongData> byPath) throws SQLException {
		for (int offset = 0; offset < hashes.size(); offset += SongLibV2Schema.QUERY_BATCH_SIZE) {
			int count = Math.min(SongLibV2Schema.QUERY_BATCH_SIZE, hashes.size() - offset);
			StringBuilder sb = new StringBuilder(160 + count * 2);
			sb.append("SELECT ").append(SONG_COLUMNS)
					.append(" FROM chart c JOIN chart_location l ON l.chart_id = c.chart_id WHERE ")
					.append(col).append(" IN (");
			for (int i = 0; i < count; i++) {
				if (i > 0) sb.append(',');
				sb.append('?');
			}
			sb.append(") ORDER BY l.availability ASC, l.loc_id ASC");
			try (PreparedStatement ps = conn.prepareStatement(sb.toString())) {
				for (int i = 0; i < count; i++) {
					SongLibV2Schema.bindHash(ps, i + 1, hashes.get(offset + i), expectedHexLen);
				}
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						SongData sd = mapSongRow(rs);
						String path = sd.getPath();
						if (path != null) {
							byPath.putIfAbsent(path, sd);
						} else {
							byPath.putIfAbsent(sd.getSha256() + "#" + byPath.size(), sd);
						}
					}
				}
			}
		}
	}

	/**
	 * Builds an FTS5 trigram MATCH expression from {@code text}, returning {@code null} when
	 * the query must take the {@code LIKE} fallback (e.g., empty or no contiguous non-wildcard run
	 * with at least 3 Unicode code points).
	 */
	static String buildFtsTrigramQuery(String text) {
		if (text == null || text.isEmpty()) {
			return null;
		}
		String[] parts = LIKE_WILDCARD_SPLIT.split(text, -1);
		StringBuilder fts = new StringBuilder();
		for (String run : parts) {
			if (run.isEmpty() || run.indexOf('\0') >= 0) {
				continue;
			}
			if (run.codePointCount(0, run.length()) >= 3) {
				if (fts.length() > 0) {
					fts.append(' ');
				}
				fts.append('"');
				for (int i = 0; i < run.length(); i++) {
					char c = run.charAt(i);
					if (c == '"') {
						fts.append("\"\"");
					} else {
						fts.append(c);
					}
				}
				fts.append('"');
			}
		}
		return fts.length() > 0 ? fts.toString() : null;
	}

	@Override
	public SongData[] getSongDatasByText(String text) {
		String queryText = text != null ? text : "";
		String likePattern = "%" + queryText + "%";
		String ftsQuery = buildFtsTrigramQuery(queryText);

		try (Connection conn = ds.getConnection()) {
			if (ftsQuery != null) {
				String sql = "SELECT " + DEDUP_OUTER_COLUMNS + " FROM ("
						+ "SELECT " + DEDUP_INNER_COLUMNS
						+ " FROM chart_fts f"
						+ " JOIN chart c ON c.chart_id = f.rowid"
						+ " JOIN chart_location l ON l.chart_id = c.chart_id"
						+ " WHERE chart_fts MATCH ? AND c.search_text LIKE ?"
						+ ") WHERE rn = 1";
				ftsQueryCount.incrementAndGet();
				try (PreparedStatement ps = conn.prepareStatement(sql)) {
					ps.setString(1, ftsQuery);
					ps.setString(2, likePattern);
					return readSongList(ps);
				}
			}

			String sql = "SELECT " + DEDUP_OUTER_COLUMNS + " FROM ("
					+ "SELECT " + DEDUP_INNER_COLUMNS
					+ " FROM chart c"
					+ " JOIN chart_location l ON l.chart_id = c.chart_id"
					+ " WHERE c.search_text LIKE ?"
					+ ") WHERE rn = 1";
			likeFallbackQueryCount.incrementAndGet();
			try (PreparedStatement ps = conn.prepareStatement(sql)) {
				ps.setString(1, likePattern);
				return readSongList(ps);
			}
		} catch (Exception e) {
			bms.player.beatoraja.input.text.TextInputDiagnostics.failure("search-db-failure", 0, e);
			Logger.getGlobal().severe("songlib_v2 search failed: " + e.getMessage());
			return SongData.EMPTY;
		}
	}

	private SongData[] readSongList(PreparedStatement ps) throws SQLException {
		List<SongData> results = new ArrayList<>();
		try (ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				results.add(mapSongRow(rs));
			}
		}
		return toSongDataArray(results);
	}

	@Override
	public SongData[] getAllSongDatas() {
		String sql = "SELECT " + DEDUP_OUTER_COLUMNS + " FROM ("
				+ "SELECT " + DEDUP_INNER_COLUMNS
				+ " FROM chart c JOIN chart_location l ON l.chart_id = c.chart_id"
				+ ") WHERE rn = 1";
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(sql)) {
			return readSongList(ps);
		} catch (SQLException e) {
			throw new IllegalStateException("Could not read scoring query chart metadata from songlib_v2", e);
		}
	}

	@Override
	public FolderData[] getFolderDatas(String key, String value) {
		String col = resolveFolderColumn(key);
		if (col == null) {
			Logger.getGlobal().warning("songlib_v2 rejected unsupported folder key: " + key);
			return FolderData.EMPTY;
		}
		String sql = "SELECT " + FOLDER_COLUMNS + " FROM folder_entry WHERE " + col + " = ?";
		try (Connection conn = ds.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
			ps.setString(1, value);
			List<FolderData> results = new ArrayList<>();
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					results.add(mapFolderRow(rs));
				}
			}
			return results.toArray(new FolderData[results.size()]);
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 getFolderDatas(" + key + ") failed: " + e.getMessage());
			return FolderData.EMPTY;
		}
	}

	@Override
	public SongData[] getSongDatas(String sql, String score, String scorelog, String info) {
		return querySongDatas(sql, score, scorelog, info, null, null, null, null, null);
	}

	@Override
	public SongData[] getSongDatasForScoring(String sql, String score, String scorelog, String info, int lnmode) {
		return querySongDatas(sql, score, scorelog, info, Math.max(0, Math.min(2, lnmode)), null, null, null, null);
	}

	@Override
	public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources,
			Map<String, String> rules, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, rules, null, null);
	}

	@Override
	public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources,
			Map<String, String> rules, Map<String, Integer> modes, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, rules, modes, null);
	}

	@Override
	public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources,
			java.util.function.Function<SongData, ScoringRuleAssignment> resolver, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, null, null, resolver);
	}

	private SongData[] querySongDatas(String sql, String score, String scorelog, String info, Integer lnmode,
			List<ScoringSource> sources, Map<String, String> rules, Map<String, Integer> modes,
			java.util.function.Function<SongData, ScoringRuleAssignment> resolver) {
		try (Connection connection = ds.getConnection(); Statement stmt = connection.createStatement()) {
			stmt.execute("ATTACH DATABASE '" + score.replace("'", "''") + "' AS scoredb");
			stmt.execute("ATTACH DATABASE '" + scorelog.replace("'", "''") + "' AS scorelogdb");
			if (sources != null) {
				for (int i = 1; i < sources.size(); i++) {
					var source = sources.get(i);
					stmt.execute("ATTACH DATABASE '" + source.score().replace("'", "''") + "' AS rule_score" + i);
					stmt.execute("ATTACH DATABASE '" + source.scorelog().replace("'", "''") + "' AS rule_log" + i);
				}
			}
			if (reviewpath != null && !reviewpath.isEmpty()) {
				stmt.execute("ATTACH DATABASE '" + reviewpath.replace("'", "''") + "' AS reviewdb");
			}
			// NEVER ATTACH songinfo.db in V2: main.information is an in-DB compatibility VIEW on chart.

			if (sources != null) {
				stmt.execute("CREATE TEMP TABLE IF NOT EXISTS primary_rules (sha256 TEXT PRIMARY KEY, rule TEXT NOT NULL, mode INTEGER)");
				var scores = new ArrayList<String>();
				var logs = new ArrayList<String>();
				for (int i = 0; i < sources.size(); i++) {
					var source = sources.get(i);
					String scoreSchema = i == 0 ? "scoredb" : "rule_score" + i;
					String logSchema = i == 0 ? "scorelogdb" : "rule_log" + i;
					String filter = " JOIN primary_rules r ON r.sha256 = s.sha256 AND r.rule = '" + source.rule().replace("'", "''")
							+ "' WHERE s.mode = COALESCE(r.mode, CASE WHEN EXISTS (SELECT 1 FROM main.song c WHERE c.sha256 = s.sha256 AND (c.feature & "
							+ SongData.FEATURE_UNDEFINEDLN + ") != 0) THEN " + lnmode + " ELSE 0 END)";
					String ex = "(s.epg * 2 + s.lpg * 2 + s.egr + s.lgr)";
					String nativeJoin = source.rule().equals("beatoraja") ? "" : " LEFT JOIN " + scoreSchema + ".native_score n ON n.sha256 = s.sha256 AND n.mode = s.mode";
					String points = source.rule().equals("beatoraja") ? ex : "COALESCE(n.native_score, " + ex + ")";
					String maximum = source.rule().equals("beatoraja") ? "s.notes * 2" : "COALESCE(n.native_max_score, s.notes * 2)";
					scores.add("SELECT s.*, " + points + " AS rule_score, " + maximum + " AS rule_max_score FROM " + scoreSchema + ".score s" + nativeJoin + filter);
					logs.add("SELECT s.* FROM " + logSchema + ".scorelog s" + filter);
				}
				stmt.execute("CREATE TEMP VIEW score AS " + String.join(" UNION ALL ", scores));
				stmt.execute("CREATE TEMP VIEW scorelog AS " + String.join(" UNION ALL ", logs));
			} else if (lnmode != null) {
				for (String table : new String[] { "score", "scorelog" }) {
					String schema = table.equals("score") ? "scoredb" : "scorelogdb";
					stmt.execute("CREATE TEMP VIEW " + table + " AS SELECT s.* FROM " + schema + "." + table
							+ " s WHERE s.mode = CASE WHEN EXISTS (SELECT 1 FROM main.song c WHERE c.sha256 = s.sha256 AND (c.feature & "
							+ SongData.FEATURE_UNDEFINEDLN + ") != 0) THEN " + lnmode + " ELSE 0 END");
				}
			}

			final String songSource = getReviewedSongSource();
			final String finalSql;
			if (info != null) {
				finalSql = "SELECT DISTINCT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist, path, folder, stagefile, banner, backbmp, parent, song.level AS level, difficulty,"
						+ " maxbpm, minbpm, song.mode AS mode, judge, feature, content, song.date AS date, favorite, song.notes AS notes, adddate, preview, length, charthash"
						+ " FROM " + songSource + " AS song INNER JOIN (main.information AS information LEFT OUTER JOIN (score LEFT OUTER JOIN scorelog ON score.sha256 = scorelog.sha256) ON information.sha256 = score.sha256)"
						+ " ON song.sha256 = information.sha256 WHERE " + sql;
			} else {
				finalSql = "SELECT DISTINCT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist, path, folder, stagefile, banner, backbmp, parent, song.level AS level, difficulty,"
						+ " maxbpm, minbpm, song.mode AS mode, judge, feature, content, song.date AS date, favorite, song.notes AS notes, adddate, preview, length, charthash"
						+ " FROM " + songSource + " AS song LEFT OUTER JOIN (score LEFT OUTER JOIN scorelog ON score.sha256 = scorelog.sha256) ON song.sha256 = score.sha256 WHERE " + sql;
			}

			final List<SongData> results = new ArrayList<>();
			if (sources != null && resolver != null) {
				boolean prevAutoCommit = connection.getAutoCommit();
				boolean outerTxStarted = false;
				Throwable primaryFailure = null;
				if (prevAutoCommit) {
					connection.setAutoCommit(false);
					outerTxStarted = true;
				}
				try {
					SongData[] candidates = queryScoringCandidates(stmt, sources);
					int capacity = Math.max(16, (int) (candidates.length / 0.75f) + 1);
					Map<String, String> effectiveRules = new HashMap<>(capacity);
					Map<String, Integer> effectiveModes = new HashMap<>(capacity);
					for (SongData song : candidates) {
						String sha256 = song.getSha256();
						if (sha256 == null || sha256.isEmpty()) {
							continue;
						}
						ScoringRuleAssignment assignment = resolver.apply(song);
						if (assignment != null && assignment.rule() != null) {
							effectiveRules.put(sha256, assignment.rule());
							effectiveModes.put(sha256, assignment.mode());
						}
					}
					populatePrimaryRules(connection, stmt, effectiveRules, effectiveModes);
					try (ResultSet rs = stmt.executeQuery(finalSql)) {
						while (rs.next()) {
							results.add(mapScoringJoinRow(rs));
						}
					}
					if (outerTxStarted) {
						connection.commit();
						outerTxStarted = false;
					}
				} catch (Throwable t) {
					primaryFailure = t;
					if (outerTxStarted) {
						try {
							connection.rollback();
						} catch (Throwable rollbackError) {
							t.addSuppressed(rollbackError);
						}
						outerTxStarted = false;
					}
					throw t;
				} finally {
					if (prevAutoCommit) {
						try {
							connection.setAutoCommit(true);
						} catch (Throwable restoreError) {
							if (primaryFailure != null) {
								primaryFailure.addSuppressed(restoreError);
							} else {
								throw restoreError;
							}
						}
					}
				}
			} else {
				if (sources != null) {
					populatePrimaryRules(connection, stmt, rules, modes);
				}
				try (ResultSet rs = stmt.executeQuery(finalSql)) {
					while (rs.next()) {
						results.add(mapScoringJoinRow(rs));
					}
				}
			}
			return toSongDataArray(results);
		} catch (Throwable e) {
			Logger.getGlobal().severe("songlib_v2 scoring query failed: " + e.getMessage());
			return SongData.EMPTY;
		}
	}

	private SongData[] queryScoringCandidates(Statement stmt, List<ScoringSource> sources) throws SQLException {
		StringBuilder union = new StringBuilder();
		for (int i = 0; i < sources.size(); i++) {
			String scoreSchema = i == 0 ? "scoredb" : "rule_score" + i;
			String logSchema = i == 0 ? "scorelogdb" : "rule_log" + i;
			if (i > 0) {
				union.append(" UNION ");
			}
			union.append("SELECT sha256 FROM ").append(scoreSchema)
					.append(".score WHERE sha256 IS NOT NULL UNION SELECT sha256 FROM ")
					.append(logSchema).append(".scorelog WHERE sha256 IS NOT NULL");
		}
		String query = "SELECT " + DEDUP_OUTER_COLUMNS + " FROM ("
				+ "SELECT " + DEDUP_INNER_COLUMNS
				+ " FROM main.chart c JOIN main.chart_location l ON l.chart_id = c.chart_id"
				+ " WHERE (CASE typeof(c.sha256) WHEN 'blob' THEN lower(hex(c.sha256)) ELSE c.sha256 END) IN (" + union + ")"
				+ ") WHERE rn = 1";
		List<SongData> candidates = new ArrayList<>();
		try (ResultSet rs = stmt.executeQuery(query)) {
			while (rs.next()) {
				candidates.add(mapSongRow(rs));
			}
		}
		return toSongDataArray(candidates);
	}

	private static void populatePrimaryRules(Connection connection, Statement stmt,
			Map<String, String> rules, Map<String, Integer> modes) throws SQLException {
		boolean prevAutoCommit = connection.getAutoCommit();
		if (prevAutoCommit) {
			stmt.execute("CREATE TEMP TABLE IF NOT EXISTS primary_rules (sha256 TEXT PRIMARY KEY, rule TEXT NOT NULL, mode INTEGER)");
		}
		if (rules == null || rules.isEmpty()) {
			return;
		}
		boolean txStarted = false;
		Throwable primaryFailure = null;
		if (prevAutoCommit) {
			connection.setAutoCommit(false);
			txStarted = true;
		}
		try (PreparedStatement insert = connection.prepareStatement("INSERT INTO primary_rules VALUES (?, ?, ?)")) {
			int pending = 0;
			for (var entry : rules.entrySet()) {
				String sha256 = entry.getKey();
				String rule = entry.getValue();
				if (sha256 == null || rule == null) {
					continue;
				}
				insert.setString(1, sha256);
				insert.setString(2, rule);
				insert.setObject(3, modes != null ? modes.get(sha256) : null);
				insert.addBatch();
				if (++pending >= SQLiteSongDatabaseAccessor.PRIMARY_RULES_BATCH_SIZE) {
					insert.executeBatch();
					pending = 0;
				}
			}
			if (pending > 0) {
				insert.executeBatch();
			}
			if (txStarted) {
				connection.commit();
				txStarted = false;
			}
		} catch (Throwable t) {
			primaryFailure = t;
			if (txStarted) {
				try {
					connection.rollback();
				} catch (Throwable rollbackError) {
					t.addSuppressed(rollbackError);
				}
				txStarted = false;
			}
			if (t instanceof SQLException sqle) throw sqle;
			if (t instanceof RuntimeException re) throw re;
			if (t instanceof Error err) throw err;
			throw new SQLException("Failed to populate primary_rules", t);
		} finally {
			if (prevAutoCommit) {
				try {
					connection.setAutoCommit(true);
				} catch (Throwable restoreError) {
					if (primaryFailure != null) {
						primaryFailure.addSuppressed(restoreError);
					} else if (restoreError instanceof SQLException sqle) {
						throw sqle;
					} else if (restoreError instanceof RuntimeException re) {
						throw re;
					} else if (restoreError instanceof Error err) {
						throw err;
					} else {
						throw new SQLException("Failed to restore autoCommit", restoreError);
					}
				}
			}
		}
	}

	@Override
	public String getFolderLampFingerprint() {
		if (dbPath == null || PlayDataAccessor.hasNonEmptyWal(dbPath) || !Files.isRegularFile(dbPath)) {
			return null;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT COUNT(*), COALESCE(MAX(l.date), 0), COALESCE(SUM(length(l.parent) + length(l.folder) + c.mode), 0) "
							 + "FROM chart_location l JOIN chart c ON c.chart_id = l.chart_id");
			 ResultSet rs = ps.executeQuery()) {
			String agg = rs.next()
					? (rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getLong(3))
					: "0:0:0";
			return PlayDataAccessor.computeSqliteFingerprint(dbPath, agg);
		} catch (SQLException e) {
			return null;
		}
	}

	@Override
	public String getFolderLampQuickStamp() {
		return PlayDataAccessor.readQuickFileStamp(dbPath);
	}

	@Override
	public long getSongMetadataRevision() {
		return songMetadataRevision.get();
	}

	@Override
	public void setSongDatas(SongData[] songs) {
		if (songs == null || songs.length == 0 || PreviewGuard.blocks("songdb write")) {
			return;
		}
		if (reviewdb != null) {
			reviewdb.setSongReviews(songs);
			songReviewCacheLoaded = false;
		}
		long now = Calendar.getInstance().getTimeInMillis() / 1000L;
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try (V2WriteStatements writers = new V2WriteStatements(conn)) {
				for (SongData sd : songs) {
					if (sd == null || sd.getPath() == null || sd.getSha256() == null || sd.getSha256().isEmpty()) {
						continue;
					}
					long chartId = writers.upsertChart(sd, now);
					writers.upsertLocation(chartId, null, null, sd, sd.getPath(), null, 0L, 0L, 0, now);
				}
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 setSongDatas failed: " + e.getMessage());
		} finally {
			checkpointWal();
			songMetadataRevision.incrementAndGet();
		}
	}

	@Override
	public void setSongReviews(SongData[] songs) {
		if (songs == null || songs.length == 0 || PreviewGuard.blocks("songdb write")) {
			return;
		}
		if (reviewdb != null) {
			reviewdb.setSongReviews(songs);
			songReviewCacheLoaded = false;
			songMetadataRevision.incrementAndGet();
		} else {
			for (SongData song : songs) {
				if (song != null) {
					song.setFavorite(song.getSongReview().getFavorite());
				}
			}
			setSongDatas(songs);
		}
	}

	@Override
	public boolean setSongReviewLevel(SongData song, double level) {
		if (PreviewGuard.blocks("songdb write") || reviewdb == null || song == null
				|| !reviewdb.setLevelReview(song.getSha256(), level)) {
			return false;
		}
		SongReview review = song.getSongReview();
		review.setLevelreview(level);
		SongReview cached = songReviewCache.get(song.getSha256());
		if (cached == null) {
			songReviewCacheLoaded = false;
		} else if (cached != review) {
			cached.setLevelreview(level);
		}
		songMetadataRevision.incrementAndGet();
		return true;
	}

	@Override
	public bms.player.beatoraja.ir.IRReviewState getIRReview(String account, String sha256, int lnmode) {
		return reviewdb != null ? reviewdb.getIRReview(account, sha256, lnmode) : null;
	}

	@Override
	public void setIRReview(String account, bms.player.beatoraja.ir.IRReviewState state) {
		if (PreviewGuard.blocks("songdb write") || reviewdb == null) {
			return;
		}
		reviewdb.setIRReview(account, state);
		songMetadataRevision.incrementAndGet();
	}

	@Override
	public SongReview getSongReview(String sha256) {
		return reviewdb != null ? reviewdb.getSongReview(sha256) : null;
	}

	@Override
	public ResourceCheck getResourceCheck(String path) {
		if (path == null || path.isEmpty()) {
			return null;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT i.sound_events, i.sound_missing_events, i.bga_refs, i.bga_missing, i.missing_json "
							 + "FROM chart_resource_issue i JOIN chart_location l ON l.loc_id = i.loc_id WHERE l.path = ?")) {
			ps.setString(1, path);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new ResourceCheck(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
						ResourceCheck.parseMissing(rs.getString(5)));
			}
		} catch (SQLException e) {
			Logger.getGlobal().warning("songlib_v2 getResourceCheck failed: " + e.getMessage());
			return null;
		}
	}

	private static ResourceCheck getResourceCheck(Connection conn, String path) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement(
				"SELECT i.sound_events, i.sound_missing_events, i.bga_refs, i.bga_missing, i.missing_json "
						+ "FROM chart_resource_issue i JOIN chart_location l ON l.loc_id = i.loc_id WHERE l.path = ?")) {
			ps.setString(1, path);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new ResourceCheck(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
						ResourceCheck.parseMissing(rs.getString(5)));
			}
		}
	}

	@Override
	public void setResourceCheck(String path, ResourceCheck check) {
		if (path == null || check == null || PreviewGuard.blocks("songdb write")) {
			return;
		}
		long now = Calendar.getInstance().getTimeInMillis() / 1000L;
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try {
				writeResourceCheckByPath(conn, path, check, now);
				try (PreparedStatement ps = conn.prepareStatement(
						"UPDATE chart_location SET content_flags = (content_flags & ?) | ? WHERE path = ?")) {
					ps.setInt(1, ~SQLiteSongDatabaseAccessor.RESOURCE_CONTENT_MASK);
					ps.setInt(2, check.applyContent(0));
					ps.setString(3, path);
					ps.executeUpdate();
				}
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().warning("songlib_v2 setResourceCheck failed: " + e.getMessage());
		} finally {
			checkpointWal();
		}
	}

	private static void writeResourceCheckByPath(Connection conn, String path, ResourceCheck check, long time)
			throws SQLException {
		long locId = -1L;
		try (PreparedStatement lookup = conn.prepareStatement("SELECT loc_id FROM chart_location WHERE path = ?")) {
			lookup.setString(1, path);
			try (ResultSet rs = lookup.executeQuery()) {
				if (rs.next()) {
					locId = rs.getLong(1);
				}
			}
		}
		if (locId <= 0L) {
			return;
		}
		writeResourceCheckByLocId(conn, locId, check, time);
	}

	private static void writeResourceCheckByLocId(Connection conn, long locId, ResourceCheck check, long time)
			throws SQLException {
		if (check.isComplete()) {
			try (PreparedStatement del = conn.prepareStatement("DELETE FROM chart_resource_issue WHERE loc_id = ?")) {
				del.setLong(1, locId);
				del.executeUpdate();
			}
		} else {
			try (PreparedStatement ins = conn.prepareStatement(
					"INSERT OR REPLACE INTO chart_resource_issue "
							+ "(loc_id, version, checkdate, sound_events, sound_missing_events, bga_refs, bga_missing, missing_json) "
							+ "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
				ins.setLong(1, locId);
				ins.setInt(2, ResourceCheck.VERSION);
				ins.setLong(3, time);
				ins.setInt(4, check.getSoundEvents());
				ins.setInt(5, check.getSoundMissingEvents());
				ins.setInt(6, check.getBgaRefs());
				ins.setInt(7, check.getBgaMissing());
				ins.setString(8, check.toJson());
				ins.executeUpdate();
			}
		}
	}

	@Override
	public List<String> getResourceUncheckedPaths(int limit) {
		if (limit <= 0) {
			return Collections.emptyList();
		}
		List<String> paths = new ArrayList<>();
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT path FROM chart_location WHERE (content_flags & ?) = 0 AND availability = 0 LIMIT ?")) {
			ps.setInt(1, SongData.CONTENT_RESOURCE_CHECKED);
			ps.setInt(2, limit);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					paths.add(rs.getString(1));
				}
			}
		} catch (SQLException e) {
			Logger.getGlobal().warning("songlib_v2 getResourceUncheckedPaths failed: " + e.getMessage());
		}
		return paths;
	}

	@Override
	public int checkUncheckedResources(int limit) {
		return checkUncheckedResources(limit, () -> false);
	}

	private static boolean waitWhileHeld(BooleanSupplier held) {
		if (held == null) {
			return true;
		}
		try {
			while (held.getAsBoolean()) {
				Thread.sleep(200);
			}
			return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	@Override
	public int checkUncheckedResources(int limit, BooleanSupplier held) {
		if (PreviewGuard.blocks("songdb write") || isClosed()) {
			return 0;
		}
		List<String> paths = getResourceUncheckedPaths(limit);
		if (paths.isEmpty()) {
			return 0;
		}
		long now = Calendar.getInstance().getTimeInMillis() / 1000L;
		Map<String, ResourceCheck> results = new LinkedHashMap<>();
		for (String pathname : paths) {
			if (!waitWhileHeld(held)) {
				return 0;
			}
			Path chartPath = Paths.get(pathname);
			BMSModel model = SQLiteSongDatabaseAccessor.decodeChart(chartPath, pathname);
			ResourceCheck check = model != null ? checkResources(model, chartPath, new FolderLookup[1], pathname) : null;
			if (check == null) {
				check = new ResourceCheck(0, 0, 0, 0, List.of());
			}
			results.put(pathname, check);
		}
		while (true) {
			if (!waitWhileHeld(held)) {
				return 0;
			}
			try (Connection conn = ds.getConnection()) {
				conn.setAutoCommit(false);
				try (PreparedStatement updateFlags = conn.prepareStatement(
						"UPDATE chart_location SET content_flags = (content_flags & ?) | ? WHERE path = ?")) {
					if (held != null && held.getAsBoolean()) {
						conn.rollback();
						continue;
					}
					for (var entry : results.entrySet()) {
						writeResourceCheckByPath(conn, entry.getKey(), entry.getValue(), now);
						updateFlags.setInt(1, ~SQLiteSongDatabaseAccessor.RESOURCE_CONTENT_MASK);
						updateFlags.setInt(2, entry.getValue().applyContent(0));
						updateFlags.setString(3, entry.getKey());
						updateFlags.addBatch();
					}
					updateFlags.executeBatch();
					if (held != null && held.getAsBoolean()) {
						conn.rollback();
						continue;
					}
					conn.commit();
					break;
				} catch (SQLException e) {
					rollbackQuietly(conn);
					throw e;
				}
			} catch (SQLException e) {
				Logger.getGlobal().warning("songlib_v2 checkUncheckedResources failed: " + e.getMessage());
				return 0;
			}
		}
		if (held == null || !held.getAsBoolean()) {
			checkpointWal();
		}
		return results.size();
	}

	@Override
	public int countUncheckedResourceSongs() {
		if (isClosed()) {
			return 0;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT COUNT(*) FROM chart_location WHERE (content_flags & ?) = 0")) {
			ps.setInt(1, SongData.CONTENT_RESOURCE_CHECKED);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getInt(1) : 0;
			}
		} catch (SQLException e) {
			return 0;
		}
	}

	@Override
	public int countMissingResourceSongs() {
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT COUNT(*) FROM chart_location WHERE (content_flags & ?) != 0")) {
			ps.setInt(1, SongData.CONTENT_MISSING_RESOURCE);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getInt(1) : 0;
			}
		} catch (SQLException e) {
			return 0;
		}
	}

	/**
	 * Marks a registered library root (and all its {@code chart_location} rows) offline or online.
	 * Offline roots and their locations are preserved across {@link #updateSongDatas} rescans.
	 */
	public void setRootOffline(String rootPath, boolean offline) {
		if (rootPath == null || rootPath.isEmpty() || PreviewGuard.blocks("songdb write")) {
			return;
		}
		String abs = normalizeRootPath(rootPath);
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try {
				long rootId = ensureLibraryRoot(conn, abs, offline, 0L);
				int avail = offline ? 1 : 0;
				try (PreparedStatement ps = conn.prepareStatement(
						"UPDATE chart_location SET availability = ? WHERE root_id = ?")) {
					ps.setInt(1, avail);
					ps.setLong(2, rootId);
					ps.executeUpdate();
				}
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().warning("songlib_v2 setRootOffline failed: " + e.getMessage());
		} finally {
			checkpointWal();
			songMetadataRevision.incrementAndGet();
		}
	}

	/**
	 * Deletes a single {@code chart_location} by path (if online) and prunes the parent {@code chart}
	 * (plus {@code chart_graph} and {@code chart_fts}) ONLY if no other {@code chart_location}
	 * references that {@code chart_id}. Offline locations ({@code availability = 1}) are never pruned.
	 */
	public boolean deleteOnlineLocation(String path) {
		if (path == null || path.isEmpty() || PreviewGuard.blocks("songdb write")) {
			return false;
		}
		boolean deleted = false;
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try {
				try (PreparedStatement ps = conn.prepareStatement(
						"DELETE FROM chart_location WHERE path = ? AND availability = 0")) {
					ps.setString(1, path);
					deleted = ps.executeUpdate() > 0;
				}
				if (deleted) {
					pruneOrphanCharts(conn);
				}
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().warning("songlib_v2 deleteOnlineLocation failed: " + e.getMessage());
			return false;
		}
		if (deleted) {
			checkpointWal();
			songMetadataRevision.incrementAndGet();
		}
		return deleted;
	}

	@Override
	public void updateSongDatas(String updatepath, String[] bmsroot, boolean updateAll,
			SongInformationAccessor info) {
		updateSongDatas(new SongUpdateTask(updatepath, bmsroot,
				updateAll ? SongUpdateTask.newRebuildTime() : SongUpdateTask.DIFFERENTIAL, () -> false), info);
	}

	@FunctionalInterface
	private interface SqlWriteAction {
		void run(Connection conn) throws SQLException;
	}

	private static boolean isSqliteBusy(SQLException e) {
		int code = e.getErrorCode() & 0xff;
		return code == org.sqlite.SQLiteErrorCode.SQLITE_BUSY.code
				|| code == org.sqlite.SQLiteErrorCode.SQLITE_LOCKED.code;
	}

	private static void rollbackQuietly(Connection conn) {
		if (conn != null) {
			try {
				conn.rollback();
			} catch (SQLException ignored) {
			}
		}
	}

	/**
	 * Runs a short SQLite write transaction guarded by {@link SongUpdateTask#awaitWritable()} and
	 * {@link SongUpdateTask#checkCancelled()}. Never sleeps while holding an open connection or
	 * transaction: if PLAY write-hold engages mid-unit, rolls back immediately, closes the
	 * connection to release the write lock, and loops back to {@code awaitWritable()}.
	 */
	private void runWriteUnit(SongUpdateTask task, SqlWriteAction action) throws SQLException {
		int busyRetries = 0;
		while (true) {
			task.checkCancelled();
			task.awaitWritable();
			task.checkCancelled();
			try (Connection conn = ds.getConnection()) {
				conn.setAutoCommit(false);
				try {
					if (task.isWriteHeld()) {
						conn.rollback();
						continue;
					}
					action.run(conn);
					task.checkCancelled();
					if (task.isWriteHeld()) {
						conn.rollback();
						continue;
					}
					conn.commit();
					return;
				} catch (CancellationException e) {
					rollbackQuietly(conn);
					throw e;
				} catch (SQLException e) {
					rollbackQuietly(conn);
					if (isSqliteBusy(e) && busyRetries++ < WRITE_BUSY_RETRIES) {
						Logger.getGlobal().fine("songlib_v2 write unit busy, retrying: " + e.getMessage());
					} else {
						throw e;
					}
				} catch (Throwable t) {
					rollbackQuietly(conn);
					throw t;
				}
			}
			try {
				Thread.sleep(25L);
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				task.cancel();
				task.checkCancelled();
			}
		}
	}

	@Override
	public boolean updateSongDatas(SongUpdateTask task, SongInformationAccessor info) {
		if (task == null) {
			return false;
		}
		final String updatepath = task.path();
		final String[] bmsroot = task.bmsroot();
		final boolean updateAll = task.isRebuild();
		boolean inlineV2Info = info instanceof SongLibV2InformationAccessor v2Info && v2Info.sharesDatabaseWith(this);
		long startTime = System.currentTimeMillis();
		AtomicInteger updatedCount = new AtomicInteger();
		boolean committedAny = false;

		try {
			if (PreviewGuard.blocks("songdb write") || isClosed()) {
				return false;
			}
			if (bmsroot == null || bmsroot.length == 0) {
				Logger.getGlobal().warning("楽曲ルートフォルダが登録されていません");
				return false;
			}

			task.phase(SongUpdateTask.Phase.SCANNING);
			task.checkCancelled();

			long nowSec = Calendar.getInstance().getTimeInMillis() / 1000L;

			// 1. Discover configured roots and perform pure read-only filesystem scanning BEFORE
			// acquiring any SQLite write lock, so PLAY write-hold pauses cleanly with zero DB writes.
			record PendingRoot(String rawRoot, String absRoot, String relRoot, Path path, boolean online) {}
			List<PendingRoot> pendingRoots = new ArrayList<>();
			Set<String> seenRootKeys = new HashSet<>();
			for (String rawRoot : bmsroot) {
				if (rawRoot == null || rawRoot.isBlank()) {
					continue;
				}
				Path p;
				try {
					p = Paths.get(rawRoot);
				} catch (InvalidPathException e) {
					continue;
				}
				String abs = p.toAbsolutePath().normalize().toString();
				if (!seenRootKeys.add(normalizeComparable(abs))) {
					continue;
				}
				boolean online = Files.isDirectory(p);
				pendingRoots.add(new PendingRoot(rawRoot, abs, relativePath(p), p, online));
			}
			pendingRoots.sort(Comparator.comparingInt((PendingRoot r) -> r.absRoot().length())
					.thenComparing(PendingRoot::absRoot));

			List<Path> onlineRoots = new ArrayList<>();
			for (PendingRoot r : pendingRoots) {
				if (r.online()) {
					onlineRoots.add(r.path());
				}
			}

			List<Path> scanTargets;
			if (updatepath != null) {
				Path single = Paths.get(updatepath);
				scanTargets = Files.isDirectory(single) ? List.of(single) : List.of();
			} else {
				scanTargets = onlineRoots;
			}

			List<String> unreadablePrefixes = new ArrayList<>();
			List<V2ScanResult> scannedTrees = new ArrayList<>(scanTargets.size());
			for (Path target : scanTargets) {
				task.checkCancelled();
				try {
					V2ScanResult scanned = scanDirectory(target, bmsroot, task);
					scannedTrees.add(scanned);
					for (String unreadable : scanned.unreadablePrefixes()) {
						addUniquePrefix(unreadablePrefixes, unreadable);
					}
				} catch (CancellationException e) {
					throw e;
				} catch (IOException e) {
					Logger.getGlobal().severe("songlib_v2 scan failed for " + target + ": " + e.getMessage());
					addUniquePrefix(unreadablePrefixes, relativePath(target));
					addUniquePrefix(unreadablePrefixes, target.toAbsolutePath().normalize().toString());
				}
			}

			int totalCharts = 0;
			for (V2ScanResult scanned : scannedTrees) {
				totalCharts += countV2Charts(scanned.rootFolder());
			}
			task.total(totalCharts);
			task.phase(SongUpdateTask.Phase.UPDATING);
			task.checkCancelled();

			// 2. Read-only snapshot: compute strictly monotonic scanEpoch (so same-second consecutive
			// updateAll rebuilds always have distinct epochs) and preserve review tags/favorites.
			long maxDbSeenEpoch = 0L;
			Map<String, String> tags = new HashMap<>();
			Map<String, Integer> favorites = new HashMap<>();
			try (Connection roConn = ds.getConnection()) {
				try (Statement st = roConn.createStatement();
					 ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(last_seen_epoch), 0) FROM chart_location")) {
					if (rs.next()) {
						maxDbSeenEpoch = rs.getLong(1);
					}
				}
				if (reviewdb != null) {
					for (var entry : getSongReviews().entrySet()) {
						SongReview r = entry.getValue();
						if (r.getTag() != null && !r.getTag().isEmpty()) {
							tags.put(entry.getKey(), r.getTag());
						}
					}
				} else {
					try (PreparedStatement ps = roConn.prepareStatement(
							"SELECT c.sha256, l.tag, l.favorite FROM chart_location l JOIN chart c ON c.chart_id = l.chart_id");
						 ResultSet rs = ps.executeQuery()) {
						while (rs.next()) {
							String sha = SongLibV2Schema.readHashNonNull(rs, 1);
							String tag = rs.getString(2);
							int fav = rs.getInt(3);
							if (tag != null && !tag.isEmpty()) {
								tags.put(sha, tag);
							}
							if (fav > 0) {
								favorites.put(sha, fav);
							}
						}
					}
				}
			}
			final long dbEpochFloor = maxDbSeenEpoch;
			final long scanEpoch = lastScanEpoch.updateAndGet(
					prev -> Math.max(Math.max(nowSec, dbEpochFloor + 1L), prev + 1L));

			// 3. Register roots & mark offline/online roots in ONE short write unit (respects write-hold).
			Map<String, Long> rootIds = new LinkedHashMap<>();
			List<ConfiguredRoot> configuredRoots = new ArrayList<>(pendingRoots.size());
			List<String> offlinePrefixes = new ArrayList<>();
			List<String> onlineRootPrefixes = new ArrayList<>();
			runWriteUnit(task, conn -> {
				rootIds.clear();
				configuredRoots.clear();
				offlinePrefixes.clear();
				onlineRootPrefixes.clear();
				for (PendingRoot pr : pendingRoots) {
					long rootId = ensureLibraryRoot(conn, pr.absRoot(), !pr.online(), pr.online() ? nowSec : 0L);
					rootIds.put(pr.absRoot(), rootId);
					configuredRoots.add(new ConfiguredRoot(
							pr.rawRoot(), pr.absRoot(), pr.relRoot(), pr.path(), pr.online(), rootId));
				}
				for (ConfiguredRoot r : configuredRoots) {
					List<ConfiguredRoot> deeperRoots = new ArrayList<>();
					for (ConfiguredRoot candidate : configuredRoots) {
						if (candidate != r && isStrictDescendantPath(candidate.absRoot(), r.absRoot())) {
							deeperRoots.add(candidate);
						}
					}
					markLocationsForRoot(conn, r, deeperRoots);
					if (!r.online()) {
						addUniquePrefix(offlinePrefixes, r.rawRoot());
						addUniquePrefix(offlinePrefixes, r.absRoot());
						addUniquePrefix(offlinePrefixes, r.relRoot());
					} else {
						addUniquePrefix(onlineRootPrefixes, r.rawRoot());
						addUniquePrefix(onlineRootPrefixes, r.absRoot());
						addUniquePrefix(onlineRootPrefixes, r.relRoot());
					}
				}
			});
			committedAny = true;

			V2UpdateContext ctx = new V2UpdateContext(updatepath, updateAll, bmsroot, rootIds, tags, favorites,
					offlinePrefixes, onlineRootPrefixes, unreadablePrefixes, nowSec, scanEpoch,
					info, inlineV2Info, updatedCount, task);
			ctx.committedAny = true;

			// 4. Process scanned folders: read & decode OUTSIDE write transactions, commit per-folder
			// (or per <= WRITE_BATCH_SIZE chunk) in short write units. updateAll never pre-deletes rows,
			// so mid-update pause or cancellation preserves all existing library data intact.
			for (V2ScanResult scanned : scannedTrees) {
				processDirectory(scanned.rootFolder(), ctx);
			}
			committedAny = ctx.committedAny;

			// 5. FINISHING: apply deferred updateAll / out-of-root cleanup & prune orphan charts atomically.
			task.phase(SongUpdateTask.Phase.FINISHING);
			task.checkCancelled();
			runWriteUnit(task, conn -> {
				if (updatepath == null) {
					if (updateAll) {
						deleteStaleOnlineLocations(conn, ctx);
						deleteUntouchedOnlineFolders(conn, ctx);
					} else {
						deleteOutOfRootEntries(conn, configuredRoots);
					}
				}
				pruneOrphanCharts(conn);
			});
			committedAny = true;

			long elapsed = System.currentTimeMillis() - startTime;
			Logger.getGlobal().info("songlib_v2 更新完了 : Time - " + elapsed + "ms / Charts - " + updatedCount.get());
			return true;
		} catch (CancellationException e) {
			Logger.getGlobal().info("songlib_v2 更新を中断しました");
			return false;
		} catch (Throwable e) {
			Logger.getGlobal().severe("songlib_v2 updateSongDatas failed: " + e.getMessage());
			return false;
		} finally {
			if (committedAny) {
				if (!task.isWriteHeld()) {
					checkpointWal();
				}
				songMetadataRevision.incrementAndGet();
			}
			task.phase(SongUpdateTask.Phase.ENDED);
		}
	}

	private static int countV2Charts(V2Folder folder) {
		Path archive = SongArchives.archivePath(folder.path);
		boolean isMultiSongPack = archive != null && SongArchives.isMultiSongPack(archive);
		int sum = folder.bmsfiles.size();
		if (folder.bmsfiles.isEmpty() || isMultiSongPack) {
			for (V2Folder child : folder.dirs) {
				sum += countV2Charts(child);
			}
		}
		return sum;
	}

	private static String normalizeRootPath(String rawRoot) {
		try {
			return Paths.get(rawRoot).toAbsolutePath().normalize().toString();
		} catch (InvalidPathException e) {
			return rawRoot;
		}
	}

	private static long ensureLibraryRoot(Connection conn, String absPath, boolean offline, long scanEpoch)
			throws SQLException {
		try (PreparedStatement ins = conn.prepareStatement(
				"INSERT INTO library_root (label, abs_path, enabled, offline, last_scan_epoch) "
						+ "VALUES (?, ?, 1, ?, ?) "
						+ "ON CONFLICT(abs_path) DO UPDATE SET offline = excluded.offline, "
						+ "last_scan_epoch = CASE WHEN excluded.last_scan_epoch > 0 THEN excluded.last_scan_epoch ELSE library_root.last_scan_epoch END")) {
			Path p = Paths.get(absPath);
			String label = p.getFileName() != null ? p.getFileName().toString() : absPath;
			ins.setString(1, label);
			ins.setString(2, absPath);
			ins.setInt(3, offline ? 1 : 0);
			ins.setLong(4, scanEpoch);
			ins.executeUpdate();
		}
		try (PreparedStatement sel = conn.prepareStatement("SELECT root_id FROM library_root WHERE abs_path = ?")) {
			sel.setString(1, absPath);
			try (ResultSet rs = sel.executeQuery()) {
				if (rs.next()) {
					return rs.getLong(1);
				}
			}
		}
		throw new SQLException("Failed to resolve root_id for " + absPath);
	}

	private record ConfiguredRoot(String rawRoot, String absRoot, String relRoot,
			Path path, boolean online, long rootId) {}

	private record V2ScanResult(V2Folder rootFolder, List<String> unreadablePrefixes) {}

	private static String normalizeComparable(String path) {
		return OS_IS_WINDOWS ? path.toLowerCase(Locale.ROOT) : path;
	}

	/** ASCII-only lowercasing matching SQLite's built-in {@code lower()} semantics. */
	private static String toAsciiLower(String s) {
		StringBuilder sb = null;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				if (sb == null) {
					sb = new StringBuilder(s.length());
					sb.append(s, 0, i);
				}
				sb.append((char) (c + 32));
			} else if (sb != null) {
				sb.append(c);
			}
		}
		return sb != null ? sb.toString() : s;
	}

	private static String normalizeSlashComparable(String path) {
		return normalizeComparable(stripTrailingSeparators(path)).replace('\\', '/');
	}

	private static boolean isStrictDescendantPath(String candidateAbs, String parentAbs) {
		String c = normalizeSlashComparable(candidateAbs);
		String p = normalizeSlashComparable(parentAbs);
		if (c.length() <= p.length() || !c.startsWith(p)) {
			return false;
		}
		return p.endsWith("/") || p.endsWith("!") || c.charAt(p.length()) == '/';
	}

	private static boolean matchesPrefix(String path, String rawPrefix) {
		if (path == null || rawPrefix == null || rawPrefix.isEmpty()) {
			return false;
		}
		String p = normalizeSlashComparable(path);
		String b = normalizeSlashComparable(rawPrefix);
		if (b.endsWith("!")) {
			return p.startsWith(b);
		}
		if (p.equals(b)) {
			return true;
		}
		String bSlash = b.endsWith("/") ? b : (b + "/");
		return p.startsWith(bSlash);
	}

	private static boolean matchesAnyPrefix(String path, List<String> prefixes) {
		if (path == null || prefixes == null || prefixes.isEmpty()) {
			return false;
		}
		for (String prefix : prefixes) {
			if (matchesPrefix(path, prefix)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAncestorOfAnyPrefix(String dirPath, List<String> prefixes) {
		if (dirPath == null || prefixes == null || prefixes.isEmpty()) {
			return false;
		}
		String d = normalizeSlashComparable(dirPath);
		if (d.endsWith("!")) {
			return false;
		}
		String dSlash = d.endsWith("/") ? d : (d + "/");
		for (String prefix : prefixes) {
			if (prefix == null || prefix.isEmpty()) {
				continue;
			}
			String p = normalizeSlashComparable(prefix);
			if (p.length() > dSlash.length() && p.startsWith(dSlash)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isProtectedPath(String path, V2UpdateContext ctx) {
		if (matchesAnyPrefix(path, ctx.unreadablePrefixes)) {
			return true;
		}
		if (path == null || ctx.offlinePrefixes.isEmpty()) {
			return false;
		}
		for (String off : ctx.offlinePrefixes) {
			if (!matchesPrefix(path, off)) {
				continue;
			}
			boolean overriddenByDeeperOnline = false;
			for (String on : ctx.onlineRootPrefixes) {
				if (isStrictDescendantPath(on, off) && matchesPrefix(path, on)) {
					overriddenByDeeperOnline = true;
					break;
				}
			}
			if (!overriddenByDeeperOnline) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAncestorOfProtectedPath(String dirPath, V2UpdateContext ctx) {
		if (isAncestorOfAnyPrefix(dirPath, ctx.unreadablePrefixes)) {
			return true;
		}
		return isAncestorOfAnyPrefix(dirPath, ctx.offlinePrefixes);
	}

	private static void appendEffectiveProtectedExclusions(StringBuilder sql, List<Object> params,
			V2UpdateContext ctx) {
		for (String unreadable : ctx.unreadablePrefixes) {
			sql.append(" AND ");
			appendPathPrefixPredicate(sql, params, "path", unreadable, true);
		}
		for (String off : ctx.offlinePrefixes) {
			List<String> deeperOnline = new ArrayList<>();
			for (String on : ctx.onlineRootPrefixes) {
				if (isStrictDescendantPath(on, off)) {
					deeperOnline.add(on);
				}
			}
			if (deeperOnline.isEmpty()) {
				sql.append(" AND ");
				appendPathPrefixPredicate(sql, params, "path", off, true);
			} else {
				sql.append(" AND (");
				appendPathPrefixPredicate(sql, params, "path", off, true);
				for (String on : deeperOnline) {
					sql.append(" OR ");
					appendPathPrefixPredicate(sql, params, "path", on, false);
				}
				sql.append(')');
			}
		}
	}

	private static void addUniquePrefix(List<String> target, String prefix) {
		if (prefix == null || prefix.isEmpty()) {
			return;
		}
		String key = normalizeSlashComparable(prefix);
		for (String existing : target) {
			if (normalizeSlashComparable(existing).equals(key)) {
				return;
			}
		}
		target.add(prefix);
	}

	private static String stripTrailingSeparators(String path) {
		int end = path.length();
		while (end > 1 && (path.charAt(end - 1) == '\\' || path.charAt(end - 1) == '/')) {
			if (end == 3 && path.charAt(1) == ':') {
				break;
			}
			end--;
		}
		return path.substring(0, end);
	}

	/**
	 * Appends an exact, wildcard-free, separator-bounded path prefix predicate:
	 * matches {@code column = base}, {@code column} under {@code base + '\'}, or {@code base + '/'}
	 * via literal {@code substr} so {@code D:\Songs} NEVER matches {@code D:\Songs2} and
	 * {@code _}/{@code %} characters in folder names are treated literally.
	 */
	private static void appendPathPrefixPredicate(StringBuilder sql, List<Object> params,
			String column, String rawPrefix, boolean negate) {
		String base = stripTrailingSeparators(rawPrefix);
		String colExpr = OS_IS_WINDOWS ? ("lower(" + column + ")") : column;
		String cmpBase = OS_IS_WINDOWS ? toAsciiLower(base) : base;
		if (negate) {
			sql.append("NOT ");
		}
		if (cmpBase.endsWith("!")) {
			sql.append("(substr(").append(colExpr).append(", 1, ?) = ?)");
			params.add(cmpBase.length());
			params.add(cmpBase);
			return;
		}
		String withBackslash = cmpBase.endsWith("\\") || cmpBase.endsWith("/") ? cmpBase : (cmpBase + "\\");
		String withSlash = cmpBase.endsWith("\\") || cmpBase.endsWith("/")
				? (cmpBase.substring(0, cmpBase.length() - 1) + "/")
				: (cmpBase + "/");
		sql.append("(").append(colExpr).append(" = ? OR substr(").append(colExpr).append(", 1, ?) = ? OR substr(")
				.append(colExpr).append(", 1, ?) = ?)");
		params.add(cmpBase);
		params.add(withBackslash.length());
		params.add(withBackslash);
		params.add(withSlash.length());
		params.add(withSlash);
	}

	private static void appendRootMatchPredicate(StringBuilder sql, List<Object> params, ConfiguredRoot r) {
		sql.append("(COALESCE(root_id, -1) = ?");
		params.add(r.rootId());
		List<String> forms = new ArrayList<>(3);
		addUniquePrefix(forms, r.rawRoot());
		addUniquePrefix(forms, r.absRoot());
		addUniquePrefix(forms, r.relRoot());
		for (String form : forms) {
			sql.append(" OR ");
			appendPathPrefixPredicate(sql, params, "path", form, false);
		}
		sql.append(')');
	}

	private static void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
		for (int i = 0; i < params.size(); i++) {
			Object v = params.get(i);
			if (v instanceof Integer iv) {
				ps.setInt(i + 1, iv);
			} else if (v instanceof Long lv) {
				ps.setLong(i + 1, lv);
			} else {
				ps.setString(i + 1, v != null ? v.toString() : null);
			}
		}
	}

	private static void markLocationsForRoot(Connection conn, ConfiguredRoot r, List<ConfiguredRoot> deeperRoots)
			throws SQLException {
		StringBuilder sql = new StringBuilder(
				"UPDATE chart_location SET availability = ?, root_id = ? WHERE ");
		List<Object> params = new ArrayList<>();
		params.add(r.online() ? 0 : 1);
		params.add(r.rootId());
		appendRootMatchPredicate(sql, params, r);
		for (ConfiguredRoot deeper : deeperRoots) {
			sql.append(" AND NOT ");
			appendRootMatchPredicate(sql, params, deeper);
		}
		try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
			bindParams(ps, params);
			ps.executeUpdate();
		}
	}

	private static void deleteStaleOnlineLocations(Connection conn, V2UpdateContext ctx) throws SQLException {
		StringBuilder locDel = new StringBuilder(
				"DELETE FROM chart_location WHERE availability = 0 AND COALESCE(last_seen_epoch, 0) < ?");
		List<Object> locParams = new ArrayList<>();
		locParams.add(ctx.scanEpoch);
		appendEffectiveProtectedExclusions(locDel, locParams, ctx);
		try (PreparedStatement ps = conn.prepareStatement(locDel.toString())) {
			bindParams(ps, locParams);
			ps.executeUpdate();
		}
	}

	private static void deleteUntouchedOnlineFolders(Connection conn, V2UpdateContext ctx) throws SQLException {
		List<String> toDelete = new ArrayList<>();
		try (Statement stmt = conn.createStatement();
			 ResultSet rs = stmt.executeQuery("SELECT path FROM folder_entry")) {
			while (rs.next()) {
				String candidate = rs.getString(1);
				if (ctx.touchedFolderPaths.contains(normalizeSlashComparable(candidate))) {
					continue;
				}
				if (!isProtectedPath(candidate, ctx) && !isAncestorOfProtectedPath(candidate, ctx)) {
					toDelete.add(candidate);
				}
			}
		}
		if (toDelete.isEmpty()) {
			return;
		}
		int pending = 0;
		try (PreparedStatement ps = conn.prepareStatement("DELETE FROM folder_entry WHERE path = ?")) {
			for (String path : toDelete) {
				ps.setString(1, path);
				ps.addBatch();
				if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					ps.executeBatch();
					pending = 0;
				}
			}
			if (pending > 0) {
				ps.executeBatch();
			}
		}
	}

	private static void deleteOutOfRootEntries(Connection conn, List<ConfiguredRoot> configuredRoots) throws SQLException {
		List<String> prefixes = new ArrayList<>();
		for (ConfiguredRoot r : configuredRoots) {
			addUniquePrefix(prefixes, r.rawRoot());
			addUniquePrefix(prefixes, r.absRoot());
			addUniquePrefix(prefixes, r.relRoot());
		}
		if (prefixes.isEmpty()) {
			return;
		}
		StringBuilder pred = new StringBuilder();
		List<Object> params = new ArrayList<>();
		for (int i = 0; i < prefixes.size(); i++) {
			if (i > 0) pred.append(" AND ");
			appendPathPrefixPredicate(pred, params, "path", prefixes.get(i), true);
		}
		try (PreparedStatement psFolder = conn.prepareStatement(
				"DELETE FROM folder_entry WHERE substr(path, 1, 8) != 'LR2files' "
						+ "AND (length(path) < 10 OR substr(path, length(path) - 9) != '.lr2folder') AND " + pred)) {
			bindParams(psFolder, params);
			psFolder.executeUpdate();
		}
		try (PreparedStatement psLoc = conn.prepareStatement(
				"DELETE FROM chart_location WHERE availability = 0 AND " + pred)) {
			bindParams(psLoc, params);
			psLoc.executeUpdate();
		}
	}

	private static void pruneOrphanCharts(Connection conn) throws SQLException {
		try (Statement stmt = conn.createStatement()) {
			stmt.executeUpdate(
					"DELETE FROM chart WHERE NOT EXISTS (SELECT 1 FROM chart_location l WHERE l.chart_id = chart.chart_id)");
		}
	}

	private Long resolveRootId(Path filePath, Map<String, Long> rootIds) {
		if (filePath == null || rootIds.isEmpty()) {
			return null;
		}
		Path physical = SongArchives.archivePath(filePath);
		Path target = physical != null ? physical : filePath;
		String absCmp = normalizeSlashComparable(target.toAbsolutePath().normalize().toString());
		Long bestId = null;
		int bestLen = -1;
		for (var entry : rootIds.entrySet()) {
			String rootCmp = normalizeSlashComparable(entry.getKey());
			boolean matches = absCmp.equals(rootCmp)
					|| (absCmp.startsWith(rootCmp) && (rootCmp.endsWith("/")
							|| (absCmp.length() > rootCmp.length() && absCmp.charAt(rootCmp.length()) == '/')));
			if (matches && rootCmp.length() > bestLen) {
				bestLen = rootCmp.length();
				bestId = entry.getValue();
			}
		}
		return bestId;
	}

	private static String computeRelPath(Path filePath, Long rootId, Map<String, Long> rootIds, String fallbackPath) {
		if (rootId == null || filePath == null) {
			return fallbackPath != null ? fallbackPath : "";
		}
		for (var entry : rootIds.entrySet()) {
			if (rootId.equals(entry.getValue())) {
				try {
					Path rootPath = Paths.get(entry.getKey());
					Path rel = rootPath.relativize(filePath.toAbsolutePath().normalize());
					return rel.toString().replace('\\', '/');
				} catch (IllegalArgumentException e) {
					break;
				}
			}
		}
		return fallbackPath != null ? fallbackPath : "";
	}

	private V2ScanResult scanDirectory(Path start, String[] bmsroot, SongUpdateTask task) throws IOException {
		Map<Path, V2Folder> folders = new LinkedHashMap<>();
		List<String> unreadablePrefixes = new ArrayList<>();
		Files.walkFileTree(start, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				task.checkCancelled();
				if (!dir.equals(start) && isHidden(dir)) {
					return FileVisitResult.SKIP_SUBTREE;
				}
				if (SongArchives.isArchiveStorageDirectory(dir)) {
					return FileVisitResult.SKIP_SUBTREE;
				}
				V2Folder folder = new V2Folder(dir, attrs.lastModifiedTime().toMillis() / 1000L,
						dir.getFileName() != null ? dir.getFileName().toString() : dir.toString());
				folders.put(dir, folder);
				Path parent = dir.getParent();
				V2Folder parentFolder = parent != null ? folders.get(parent) : null;
				if (parentFolder != null) {
					parentFolder.dirs.add(folder);
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				task.checkCancelled();
				if (isHidden(file)) {
					return FileVisitResult.CONTINUE;
				}
				V2Folder parent = folders.get(file.getParent());
				if (parent != null) {
					int beforeCharts = parent.bmsfiles.size();
					if (scanSongArchives && SongArchives.isSupportedArchive(file)) {
						try {
							long mtime = attrs.lastModifiedTime().toMillis() / 1000L;
							long archiveMtimeNs = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
							long archiveFileSize = attrs.size();
							SongArchives.ArchiveContents contents = SongArchives.readContents(file);
							if (SongArchives.isMultiSongPack(file)) {
								V2Folder pack = createMultiSongPackFolder(file, mtime, archiveMtimeNs,
										archiveFileSize, contents);
								if (pack != null) {
									parent.dirs.add(pack);
									task.addFound(countV2Charts(pack));
								}
							} else {
								V2Folder archive = new V2Folder(SongArchives.virtualRoot(file, contents.rootDirectory()),
										mtime, file.getFileName().toString());
								archive.addArchiveFiles(file, contents, archiveMtimeNs, archiveFileSize);
								if (!archive.bmsfiles.isEmpty()) {
									parent.dirs.add(archive);
									task.addFound(archive.bmsfiles.size());
								}
							}
						} catch (CancellationException e) {
							throw e;
						} catch (IOException | RuntimeException | java.util.zip.ZipError e) {
							Logger.getGlobal().warning("songlib_v2 archive read failed (preserving existing entries): "
									+ file + " : " + e.getMessage());
							addUniquePrefix(unreadablePrefixes, relativePath(file) + "!");
							addUniquePrefix(unreadablePrefixes, file.toAbsolutePath().normalize().toString() + "!");
						}
					} else {
						parent.addFile(file, attrs.lastModifiedTime().toMillis() / 1000L,
								attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS), attrs.size());
						task.addFound(parent.bmsfiles.size() - beforeCharts);
					}
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException e) {
				Logger.getGlobal().warning("songlib_v2 walk failed: " + file + " : " + e.getMessage());
				if (!(e instanceof NoSuchFileException)) {
					addUniquePrefix(unreadablePrefixes, relativePath(file));
					addUniquePrefix(unreadablePrefixes, file.toAbsolutePath().normalize().toString());
					if (scanSongArchives && SongArchives.isSupportedArchive(file)) {
						addUniquePrefix(unreadablePrefixes, relativePath(file) + "!");
						addUniquePrefix(unreadablePrefixes, file.toAbsolutePath().normalize().toString() + "!");
					}
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
				if (exc != null && !(exc instanceof NoSuchFileException)) {
					Logger.getGlobal().warning("songlib_v2 directory traversal error (preserving existing entries): "
							+ dir + " : " + exc.getMessage());
					addUniquePrefix(unreadablePrefixes, relativePath(dir));
					addUniquePrefix(unreadablePrefixes, dir.toAbsolutePath().normalize().toString());
				}
				return FileVisitResult.CONTINUE;
			}
		});

		V2Folder rootFolder = folders.get(start);
		if (rootFolder == null) {
			throw new IOException("Cannot read song directory: " + start);
		}
		return new V2ScanResult(rootFolder, unreadablePrefixes);
	}

	private V2Folder createMultiSongPackFolder(Path pack, long lastModifiedTime,
			long archiveMtimeNs, long archiveFileSize, SongArchives.ArchiveContents contents) {
		Set<String> sharedEntries = new HashSet<>(Math.max(16, contents.entries().size() * 2));
		for (String entry : contents.entries()) {
			if (!isHiddenEntry(entry)) {
				sharedEntries.add(entry.toLowerCase(Locale.ROOT));
			}
		}
		V2Folder packRoot = new V2Folder(SongArchives.virtualRoot(pack), lastModifiedTime,
				pack.getFileName().toString(), sharedEntries);
		Map<String, V2Folder> byRelDir = new LinkedHashMap<>();
		byRelDir.put("", packRoot);

		for (String entry : contents.entries()) {
			if (isHiddenEntry(entry)) {
				continue;
			}
			int lastSlash = entry.lastIndexOf('/');
			String relDir = lastSlash >= 0 ? entry.substring(0, lastSlash) : "";
			String filename = lastSlash >= 0 ? entry.substring(lastSlash + 1) : entry;
			String lower = filename.toLowerCase(Locale.ROOT);
			boolean isTxt = lower.endsWith(".txt");
			boolean isPreview = isPreviewFile(lower);
			boolean isChart = SongArchives.isChartEntry(entry, true);
			if (!isTxt && !isPreview && !isChart) {
				continue;
			}
			V2Folder target = ensurePackSubfolder(pack, lastModifiedTime, relDir, byRelDir, sharedEntries);
			if (isTxt) target.txt = true;
			if (target.previewpath == null && isPreview) target.previewpath = filename;
			if (isChart) {
				target.bmsfiles.add(new ChartFile(SongArchives.virtualPath(pack, entry),
						lastModifiedTime, archiveMtimeNs, archiveFileSize));
			}
		}
		return pruneEmptyPackFolders(packRoot) ? packRoot : null;
	}

	private V2Folder ensurePackSubfolder(Path pack, long mtime, String relDir,
			Map<String, V2Folder> byRelDir, Set<String> sharedEntries) {
		V2Folder existing = byRelDir.get(relDir);
		if (existing != null) {
			return existing;
		}
		int slash = relDir.lastIndexOf('/');
		String parentRel = slash >= 0 ? relDir.substring(0, slash) : "";
		String dirTitle = slash >= 0 ? relDir.substring(slash + 1) : relDir;
		V2Folder parent = ensurePackSubfolder(pack, mtime, parentRel, byRelDir, sharedEntries);
		V2Folder created = new V2Folder(SongArchives.virtualDirectory(pack, relDir), mtime, dirTitle, sharedEntries);
		parent.dirs.add(created);
		byRelDir.put(relDir, created);
		return created;
	}

	private boolean pruneEmptyPackFolders(V2Folder folder) {
		folder.dirs.removeIf(child -> !pruneEmptyPackFolders(child));
		return !folder.bmsfiles.isEmpty() || !folder.dirs.isEmpty();
	}

	private List<ExistingLoc> loadExistingLocations(Path archive, boolean isMultiSongPack,
			String folderCrc, String currentDirPath) throws SQLException {
		List<ExistingLoc> existingLocs = new ArrayList<>();
		try (Connection conn = ds.getConnection()) {
			if (archive != null && !isMultiSongPack) {
				String archiveName = relativePath(archive);
				try (PreparedStatement ps = conn.prepareStatement(
						"SELECT loc_id, path, date, COALESCE(preview, ''), content_flags, file_size, mtime_ns FROM chart_location "
								+ "WHERE path >= ? AND path < ? AND availability = 0")) {
					ps.setString(1, archiveName + "!");
					ps.setString(2, archiveName + "\"");
					try (ResultSet rs = ps.executeQuery()) {
						while (rs.next()) {
							existingLocs.add(new ExistingLoc(rs.getLong(1), rs.getString(2), rs.getInt(3),
									rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7)));
						}
					}
				}
			} else {
				try (PreparedStatement ps = conn.prepareStatement(
						"SELECT loc_id, path, date, COALESCE(preview, ''), content_flags, file_size, mtime_ns FROM chart_location "
								+ "WHERE folder = ? AND availability = 0")) {
					ps.setString(1, folderCrc);
					try (ResultSet rs = ps.executeQuery()) {
						while (rs.next()) {
							String locPath = rs.getString(2);
							if (!isStrictDescendantPath(locPath, currentDirPath)) {
								continue;
							}
							existingLocs.add(new ExistingLoc(rs.getLong(1), locPath, rs.getInt(3),
									rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7)));
						}
					}
				}
			}
		}
		return existingLocs;
	}

	private List<ExistingFolder> loadExistingFolders(String folderCrc, String currentDirPath) throws SQLException {
		List<ExistingFolder> existingFolders = new ArrayList<>();
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement("SELECT path, date FROM folder_entry WHERE parent = ?")) {
			ps.setString(1, folderCrc);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					String childPath = rs.getString(1);
					// Never treat currentDirPath itself or sibling/other roots colliding on
					// SongUtils.crc32 == "e2977170" as stale children of this directory.
					if (!isStrictDescendantPath(childPath, currentDirPath)) {
						continue;
					}
					existingFolders.add(new ExistingFolder(childPath, rs.getInt(2)));
				}
			}
		}
		return existingFolders;
	}

	private FolderData buildFolderData(V2Folder folder, String currentDirPath, V2UpdateContext ctx) {
		Path parentPath = folder.path.getParent();
		if (parentPath == null) {
			parentPath = folder.path.toAbsolutePath().getParent();
		}
		FolderData fd = new FolderData();
		fd.setTitle(folder.title);
		fd.setPath(currentDirPath);
		fd.setParent(parentPath != null ? SongUtils.crc32(parentPath.toString(), ctx.bmsroot, root.toString()) : "");
		fd.setDate((int) folder.lastModifiedTime);
		fd.setAdddate((int) ctx.updatetime);
		return fd;
	}

	private static void deleteStaleChildFolders(Connection conn, List<ExistingFolder> staleFolders,
			V2UpdateContext ctx) throws SQLException {
		for (ExistingFolder stale : staleFolders) {
			if (stale == null || isProtectedPath(stale.path(), ctx)) {
				continue;
			}
			if (!isAncestorOfProtectedPath(stale.path(), ctx)) {
				StringBuilder folderDel = new StringBuilder("DELETE FROM folder_entry WHERE ");
				List<Object> folderParams = new ArrayList<>();
				appendPathPrefixPredicate(folderDel, folderParams, "path", stale.path(), false);
				appendEffectiveProtectedExclusions(folderDel, folderParams, ctx);
				try (PreparedStatement delFolder = conn.prepareStatement(folderDel.toString())) {
					bindParams(delFolder, folderParams);
					delFolder.executeUpdate();
				}
			} else {
				// Stale folder is an ancestor of an offline/unreadable descendant: delete only
				// unprotected child folder_entry rows while keeping this ancestor and protected subtrees.
				StringBuilder folderSel = new StringBuilder("SELECT path FROM folder_entry WHERE ");
				List<Object> selParams = new ArrayList<>();
				appendPathPrefixPredicate(folderSel, selParams, "path", stale.path(), false);
				List<String> toDelete = new ArrayList<>();
				try (PreparedStatement psSel = conn.prepareStatement(folderSel.toString())) {
					bindParams(psSel, selParams);
					try (ResultSet rs = psSel.executeQuery()) {
						while (rs.next()) {
							String candidate = rs.getString(1);
							if (!isProtectedPath(candidate, ctx) && !isAncestorOfProtectedPath(candidate, ctx)) {
								toDelete.add(candidate);
							}
						}
					}
				}
				if (!toDelete.isEmpty()) {
					try (PreparedStatement delOne = conn.prepareStatement(
							"DELETE FROM folder_entry WHERE path = ?")) {
						for (String delPath : toDelete) {
							delOne.setString(1, delPath);
							delOne.addBatch();
						}
						delOne.executeBatch();
					}
				}
			}

			StringBuilder locDel = new StringBuilder("DELETE FROM chart_location WHERE availability = 0 AND ");
			List<Object> locParams = new ArrayList<>();
			appendPathPrefixPredicate(locDel, locParams, "path", stale.path(), false);
			appendEffectiveProtectedExclusions(locDel, locParams, ctx);
			try (PreparedStatement delLoc = conn.prepareStatement(locDel.toString())) {
				bindParams(delLoc, locParams);
				delLoc.executeUpdate();
			}
		}
	}

	private void processDirectory(V2Folder folder, V2UpdateContext ctx) throws SQLException {
		ctx.task.checkCancelled();
		ctx.task.awaitWritable();
		ctx.task.checkCancelled();

		Path archive = SongArchives.archivePath(folder.path);
		boolean isMultiSongPack = archive != null && SongArchives.isMultiSongPack(archive);
		String folderCrc = SongUtils.crc32(folder.path.toString(), ctx.bmsroot, root.toString());
		String currentDirPath = relativePath(folder.path) + File.separatorChar;

		List<ExistingLoc> existingLocs = loadExistingLocations(archive, isMultiSongPack, folderCrc, currentDirPath);
		List<ExistingFolder> existingFolders = loadExistingFolders(folderCrc, currentDirPath);

		boolean containsBMS = !folder.bmsfiles.isEmpty();
		boolean recurseChildren = (!containsBMS || isMultiSongPack) && !folder.dirs.isEmpty();

		for (V2Folder child : folder.dirs) {
			String childPath = relativePath(child.path) + File.separatorChar;
			for (int i = 0; i < existingFolders.size(); i++) {
				ExistingFolder ef = existingFolders.get(i);
				if (ef != null && ef.path().equals(childPath)) {
					existingFolders.set(i, null);
					if (!ctx.updateAll && ef.date() == child.lastModifiedTime) {
						child.updateFolder = false;
					}
					break;
				}
			}
		}

		List<ExistingFolder> staleChildFolders = Collections.emptyList();
		if (!ctx.updateAll || ctx.updatepath != null) {
			List<ExistingFolder> stale = new ArrayList<>();
			for (ExistingFolder ef : existingFolders) {
				if (ef != null) {
					stale.add(ef);
				}
			}
			staleChildFolders = stale;
		}
		FolderData folderRow = folder.updateFolder ? buildFolderData(folder, currentDirPath, ctx) : null;

		if (!recurseChildren) {
			processBMSFolder(folder, existingLocs, ctx, folderRow, staleChildFolders);
			ctx.touchedFolderPaths.add(normalizeSlashComparable(currentDirPath));
			return;
		}

		processBMSFolder(folder, existingLocs, ctx, null, Collections.emptyList());
		for (V2Folder child : folder.dirs) {
			processDirectory(child, ctx);
		}
		if (folderRow != null || !staleChildFolders.isEmpty()) {
			final List<ExistingFolder> staleToDelete = staleChildFolders;
			runWriteUnit(ctx.task, conn -> {
				if (folderRow != null) {
					try (V2WriteStatements writers = new V2WriteStatements(conn)) {
						writers.upsertFolder(folderRow);
					}
				}
				if (!staleToDelete.isEmpty()) {
					deleteStaleChildFolders(conn, staleToDelete, ctx);
				}
			});
			ctx.committedAny = true;
		}
		ctx.touchedFolderPaths.add(normalizeSlashComparable(currentDirPath));
	}

	private static SongInformation createSongInformationQuietly(BMSModel model) {
		if (model == null || !SongInformation.isAnalyzable(model)) {
			return null;
		}
		try {
			return new SongInformation(model);
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("songlib_v2 SongInformation build skipped: " + model.getPath() + " : " + e.getMessage());
			return null;
		}
	}

	private record UpdateTarget(Path path, String pathname, long lastModifiedTime, long mtimeNs,
			long fileSize, int previousContent) {}

	private record DecodedSong(UpdateTarget target, BMSModel model, SongData song, ResourceCheck check) {}

	private record PreparedChart(SongData song, Long rootId, String relPath, String entryPath,
			long fileSize, long mtimeNs, int previousContent, ResourceCheck check, SongInformation songInfo) {}

	private record PreviewUpdate(long locId, String preview) {}

	private record RecheckResult(String pathname, ResourceCheck check, int previousContent) {}

	private static DecodedSong decodeSingleTarget(UpdateTarget target, boolean hasTxt, FolderLookup[] sharedLookup) {
		BMSModel model = SQLiteSongDatabaseAccessor.decodeChart(target.path(), target.pathname());
		if (model == null) {
			return new DecodedSong(target, null, null, null);
		}
		try {
			return new DecodedSong(target, model, new SongData(model, hasTxt, false),
					checkResources(model, target.path(), sharedLookup, target.pathname()));
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("Error while reading chart metadata at " + target.pathname() + ": " + e.getMessage());
			return new DecodedSong(target, model, null, null);
		}
	}

	private void processBMSFolder(V2Folder folder, List<ExistingLoc> records, V2UpdateContext ctx,
			FolderData trailingFolderRow, List<ExistingFolder> trailingStaleFolders) throws SQLException {
		FolderLookup[] sharedLookup = new FolderLookup[1];
		List<UpdateTarget> targets = new ArrayList<>();
		List<UpdateTarget> fullRechecks = new ArrayList<>();
		List<UpdateTarget> storedRechecks = new ArrayList<>();
		List<PreviewUpdate> previewUpdates = new ArrayList<>();
		int unchangedCount = 0;

		for (ChartFile chart : folder.bmsfiles) {
			Path chartPath = chart.path();
			long mtime = chart.lastModifiedTime();
			long mtimeNs = chart.mtimeNs();
			String pathname = relativePath(chartPath);
			boolean needsUpdate = true;
			int previousContent = -1;

			for (int i = 0; i < records.size(); i++) {
				ExistingLoc rec = records.get(i);
				if (rec != null && rec.path().equals(pathname)) {
					records.set(i, null);
					previousContent = rec.contentFlags();
					if (!ctx.updateAll) {
						boolean hasRecordedStamp = !(rec.fileSize() == 0L && rec.mtimeNs() == 0L);
						boolean hasScannedStamp = !(chart.fileSize() == 0L && mtimeNs == 0L);
						boolean unchangedFile = hasRecordedStamp && hasScannedStamp
								&& rec.fileSize() == chart.fileSize()
								&& rec.mtimeNs() == mtimeNs;
						if (unchangedFile) {
							needsUpdate = false;
							unchangedCount++;
							UpdateTarget unchanged = new UpdateTarget(
									chartPath, pathname, mtime, mtimeNs, chart.fileSize(), previousContent);
							if (folder.updateFolder) {
								fullRechecks.add(unchanged);
							} else if ((rec.contentFlags() & (SongData.CONTENT_MISSING_RESOURCE | SongData.CONTENT_MISSING_IMAGE)) != 0) {
								storedRechecks.add(unchanged);
							}
							String oldpp = rec.preview();
							String newpp = folder.resolvePreview(chartPath, oldpp);
							if (!oldpp.equals(newpp)) {
								previewUpdates.add(new PreviewUpdate(rec.locId(), newpp));
							}
						}
					}
					break;
				}
			}
			if (needsUpdate) {
				targets.add(new UpdateTarget(chartPath, pathname, mtime, mtimeNs, chart.fileSize(), previousContent));
			}
		}

		// Collect stale locations only for incremental or single-folder updates (full updateAll defers
		// deletion to FINISHING via scanEpoch so mid-update cancellation never wipes existing rows).
		List<Long> staleLocIds = new ArrayList<>();
		if (!ctx.updateAll || ctx.updatepath != null) {
			for (ExistingLoc stale : records) {
				if (stale != null && !isProtectedPath(stale.path(), ctx)) {
					staleLocIds.add(stale.locId());
				}
			}
		}

		// Compute resource rechecks for unchanged charts OUTSIDE any write transaction.
		List<RecheckResult> recheckResults = new ArrayList<>();
		if (!storedRechecks.isEmpty() || !fullRechecks.isEmpty()) {
			ctx.task.checkCancelled();
			ctx.task.awaitWritable();
			ctx.task.checkCancelled();
			List<UpdateTarget> full = new ArrayList<>(fullRechecks);
			if (!storedRechecks.isEmpty()) {
				try (Connection roConn = ds.getConnection()) {
					for (UpdateTarget target : storedRechecks) {
						ctx.task.checkCancelled();
						try {
							ResourceCheck stored = getResourceCheck(roConn, target.pathname());
							if (stored == null) {
								full.add(target);
								continue;
							}
							ResourceCheck updated = stored.recheck(resourceLookup(target.path(), sharedLookup));
							recheckResults.add(new RecheckResult(target.pathname(), updated, target.previousContent()));
						} catch (SQLException | IOException | RuntimeException e) {
							Logger.getGlobal().warning("songlib_v2 resource recheck failed: " + target.pathname() + " : " + e.getMessage());
						}
					}
				}
			}
			if (!full.isEmpty()) {
				List<RecheckResult> checked = (full.size() <= 1 || ctx.task.isWriteHeld())
						? full.stream().map(target -> {
							ctx.task.checkCancelled();
							BMSModel m = SQLiteSongDatabaseAccessor.decodeChart(target.path(), target.pathname());
							ResourceCheck c = m == null ? null : checkResources(m, target.path(), sharedLookup, target.pathname());
							return c == null ? null : new RecheckResult(target.pathname(), c, target.previousContent());
						}).filter(Objects::nonNull).collect(Collectors.toList())
						: full.parallelStream().map(target -> {
							if (ctx.task.isCancelled()) {
								return null;
							}
							BMSModel m = SQLiteSongDatabaseAccessor.decodeChart(target.path(), target.pathname());
							ResourceCheck c = m == null ? null : checkResources(m, target.path(), sharedLookup, target.pathname());
							return c == null ? null : new RecheckResult(target.pathname(), c, target.previousContent());
						}).filter(Objects::nonNull).collect(Collectors.toList());
				ctx.task.checkCancelled();
				recheckResults.addAll(checked);
			}
		}

		boolean hasTrailingWork = !previewUpdates.isEmpty() || !recheckResults.isEmpty()
				|| !staleLocIds.isEmpty() || trailingFolderRow != null || !trailingStaleFolders.isEmpty();

		if (targets.isEmpty()) {
			if (hasTrailingWork) {
				runWriteUnit(ctx.task, conn -> applyTrailingFolderWrites(
						conn, previewUpdates, recheckResults, staleLocIds, trailingFolderRow, trailingStaleFolders, ctx));
				ctx.committedAny = true;
			}
			if (unchangedCount > 0) {
				ctx.task.addProcessed(unchangedCount);
			}
			return;
		}

		// Decode & commit targets in short chunks (1 short write unit for normal song folders).
		for (int start = 0; start < targets.size(); start += WRITE_BATCH_SIZE) {
			ctx.task.checkCancelled();
			ctx.task.awaitWritable();
			ctx.task.checkCancelled();

			int end = Math.min(targets.size(), start + WRITE_BATCH_SIZE);
			boolean isLastChunk = (end == targets.size());
			List<UpdateTarget> chunk = targets.subList(start, end);

			List<DecodedSong> decodedSongs;
			if (chunk.size() <= 1 || ctx.task.isWriteHeld()) {
				decodedSongs = new ArrayList<>(chunk.size());
				for (UpdateTarget target : chunk) {
					ctx.task.checkCancelled();
					decodedSongs.add(decodeSingleTarget(target, folder.txt, sharedLookup));
				}
			} else {
				decodedSongs = chunk.parallelStream().map(target -> {
					if (ctx.task.isCancelled()) {
						return null;
					}
					return decodeSingleTarget(target, folder.txt, sharedLookup);
				}).collect(Collectors.toList());
				ctx.task.checkCancelled();
			}

			List<PreparedChart> preparedCharts = new ArrayList<>(decodedSongs.size());
			List<SongInformation> externalInfos = (ctx.info != null && !ctx.inlineV2Info)
					? new ArrayList<>(decodedSongs.size()) : Collections.emptyList();
			List<String> emptyPathsToDelete = new ArrayList<>();

			for (DecodedSong decoded : decodedSongs) {
				if (decoded == null || decoded.model() == null || decoded.song() == null) {
					continue;
				}
				BMSModel model = decoded.model();
				SongData sd = decoded.song();
				if (sd.getNotes() != 0 || model.getWavList().length != 0) {
					assignDifficultyIfUnset(sd);
					sd.setPreview(folder.resolvePreview(decoded.target().path(), sd.getPreview()));
					for (var plugin : plugins) {
						plugin.update(model, sd);
					}
					String tag = ctx.tags.get(sd.getSha256());
					Integer fav = ctx.favorites.get(sd.getSha256());
					sd.setTag(tag != null ? tag : "");
					sd.setPath(decoded.target().pathname());
					Path parentDir = decoded.target().path().getParent();
					Path grandParent = parentDir != null ? parentDir.getParent() : null;
					sd.setFolder(parentDir != null ? SongUtils.crc32(parentDir.toString(), ctx.bmsroot, root.toString()) : "");
					sd.setParent(grandParent != null ? SongUtils.crc32(grandParent.toString(), ctx.bmsroot, root.toString()) : "");
					sd.setDate((int) decoded.target().lastModifiedTime());
					sd.setFavorite(fav != null ? fav : 0);
					sd.setAdddate((int) ctx.updatetime);

					ResourceCheck check = decoded.check();
					if (check != null) {
						sd.setContent(check.applyContent(sd.getContent()));
					}

					Long rootId = resolveRootId(decoded.target().path(), ctx.rootIds);
					String relPath = computeRelPath(decoded.target().path(), rootId, ctx.rootIds, decoded.target().pathname());
					String entryPath = SongArchives.entryName(decoded.target().path());
					SongInformation songInfo = ctx.info != null ? createSongInformationQuietly(model) : null;
					if (songInfo != null && !ctx.inlineV2Info) {
						externalInfos.add(songInfo);
					}
					preparedCharts.add(new PreparedChart(sd, rootId, relPath, entryPath,
							decoded.target().fileSize(), decoded.target().mtimeNs(),
							decoded.target().previousContent(), check, songInfo));
				} else {
					emptyPathsToDelete.add(decoded.target().pathname());
				}
			}

			boolean applyTrailingHere = isLastChunk && hasTrailingWork;
			boolean hasDbWrites = !preparedCharts.isEmpty() || !emptyPathsToDelete.isEmpty() || applyTrailingHere;
			if (hasDbWrites) {
				runWriteUnit(ctx.task, conn -> {
					try (V2WriteStatements writers = new V2WriteStatements(conn)) {
						for (PreparedChart pc : preparedCharts) {
							long chartId = writers.upsertChart(pc.song(), ctx.updatetime);
							long locId = writers.upsertLocation(chartId, pc.rootId(), null, pc.song(),
									pc.relPath(), pc.entryPath(), pc.fileSize(), pc.mtimeNs(), 0, ctx.scanEpoch);
							if (pc.check() != null && locId > 0L) {
								boolean hadRow = pc.previousContent() >= 0
										&& (pc.previousContent() & (SongData.CONTENT_MISSING_RESOURCE | SongData.CONTENT_MISSING_IMAGE)) != 0;
								if (!pc.check().isComplete() || hadRow) {
									writeResourceCheckByLocId(conn, locId, pc.check(), ctx.updatetime);
								}
							}
							if (ctx.inlineV2Info && pc.songInfo() != null) {
								SongLibV2InformationAccessor.upsertInformationOnConnection(conn, pc.songInfo());
							}
						}
						if (!emptyPathsToDelete.isEmpty()) {
							try (PreparedStatement del = conn.prepareStatement(
									"DELETE FROM chart_location WHERE path = ? AND availability = 0")) {
								for (String emptyPath : emptyPathsToDelete) {
									del.setString(1, emptyPath);
									del.addBatch();
								}
								del.executeBatch();
							}
						}
						if (applyTrailingHere) {
							applyTrailingFolderWrites(conn, writers, previewUpdates, recheckResults,
									staleLocIds, trailingFolderRow, trailingStaleFolders, ctx);
						}
					}
					if (!externalInfos.isEmpty()) {
						ctx.task.checkCancelled();
						if (ctx.task.isWriteHeld()) {
							// Let runWriteUnit rollback and wait before touching external songinfo.db.
							return;
						}
						if (ctx.info.startUpdate()) {
							try {
								for (SongInformation si : externalInfos) {
									ctx.info.update(si);
								}
							} finally {
								ctx.info.endUpdate();
							}
						}
					}
				});
				ctx.committedAny = true;
			}

			int chunkUpdated = preparedCharts.size();
			if (chunkUpdated > 0) {
				ctx.updatedCount.addAndGet(chunkUpdated);
				ctx.task.addUpdated(chunkUpdated);
			}
			ctx.task.addProcessed(chunk.size() + (isLastChunk ? unchangedCount : 0));
		}
	}

	private static void applyTrailingFolderWrites(Connection conn,
			List<PreviewUpdate> previewUpdates, List<RecheckResult> recheckResults, List<Long> staleLocIds,
			FolderData trailingFolderRow, List<ExistingFolder> trailingStaleFolders,
			V2UpdateContext ctx) throws SQLException {
		try (V2WriteStatements writers = new V2WriteStatements(conn)) {
			applyTrailingFolderWrites(conn, writers, previewUpdates, recheckResults,
					staleLocIds, trailingFolderRow, trailingStaleFolders, ctx);
		}
	}

	private static void applyTrailingFolderWrites(Connection conn, V2WriteStatements writers,
			List<PreviewUpdate> previewUpdates, List<RecheckResult> recheckResults, List<Long> staleLocIds,
			FolderData trailingFolderRow, List<ExistingFolder> trailingStaleFolders,
			V2UpdateContext ctx) throws SQLException {
		if (!previewUpdates.isEmpty()) {
			try (PreparedStatement ps = conn.prepareStatement(
					"UPDATE chart_location SET preview = ? WHERE loc_id = ?")) {
				for (PreviewUpdate pu : previewUpdates) {
					ps.setString(1, pu.preview());
					ps.setLong(2, pu.locId());
					ps.addBatch();
				}
				ps.executeBatch();
			}
		}
		if (!staleLocIds.isEmpty()) {
			try (PreparedStatement del = conn.prepareStatement(
					"DELETE FROM chart_location WHERE loc_id = ? AND availability = 0")) {
				for (Long locId : staleLocIds) {
					del.setLong(1, locId);
					del.addBatch();
				}
				del.executeBatch();
			}
		}
		for (RecheckResult r : recheckResults) {
			applyResourceRecheck(conn, r.pathname(), r.check(), r.previousContent(), ctx.updatetime);
		}
		if (trailingFolderRow != null) {
			writers.upsertFolder(trailingFolderRow);
		}
		if (!trailingStaleFolders.isEmpty()) {
			deleteStaleChildFolders(conn, trailingStaleFolders, ctx);
		}
	}

	private static void applyResourceRecheck(Connection conn, String pathname, ResourceCheck check,
			int previousContent, long updatetime) throws SQLException {
		boolean hadRow = previousContent >= 0
				&& (previousContent & (SongData.CONTENT_MISSING_RESOURCE | SongData.CONTENT_MISSING_IMAGE)) != 0;
		if (!check.isComplete() || hadRow) {
			writeResourceCheckByPath(conn, pathname, check, updatetime);
		}
		int bits = check.applyContent(0);
		if (previousContent < 0 || (previousContent & SQLiteSongDatabaseAccessor.RESOURCE_CONTENT_MASK) != bits) {
			try (PreparedStatement ps = conn.prepareStatement(
					"UPDATE chart_location SET content_flags = (content_flags & ?) | ? WHERE path = ?")) {
				ps.setInt(1, ~SQLiteSongDatabaseAccessor.RESOURCE_CONTENT_MASK);
				ps.setInt(2, bits);
				ps.setString(3, pathname);
				ps.executeUpdate();
			}
		}
	}

	private static void assignDifficultyIfUnset(SongData sd) {
		if (sd.getDifficulty() != 0) {
			return;
		}
		String fullTitle = (sd.getTitle() + sd.getSubtitle()).toLowerCase(Locale.ROOT);
		String diffName = sd.getSubtitle().toLowerCase(Locale.ROOT);
		if (diffName.contains("beginner")) sd.setDifficulty(1);
		else if (diffName.contains("normal")) sd.setDifficulty(2);
		else if (diffName.contains("hyper")) sd.setDifficulty(3);
		else if (diffName.contains("another")) sd.setDifficulty(4);
		else if (diffName.contains("insane") || diffName.contains("leggendaria")) sd.setDifficulty(5);
		else if (fullTitle.contains("beginner")) sd.setDifficulty(1);
		else if (fullTitle.contains("normal")) sd.setDifficulty(2);
		else if (fullTitle.contains("hyper")) sd.setDifficulty(3);
		else if (fullTitle.contains("another")) sd.setDifficulty(4);
		else if (fullTitle.contains("insane") || fullTitle.contains("leggendaria")) sd.setDifficulty(5);
		else if (sd.getNotes() < 250) sd.setDifficulty(1);
		else if (sd.getNotes() < 600) sd.setDifficulty(2);
		else if (sd.getNotes() < 1000) sd.setDifficulty(3);
		else if (sd.getNotes() < 2000) sd.setDifficulty(4);
		else sd.setDifficulty(5);
	}

	private String relativePath(Path path) {
		return path.startsWith(root) ? root.relativize(path).toString() : path.toString();
	}

	private static ResourceResolver.Lookup resourceLookup(Path chartPath, FolderLookup[] shared) {
		if (SongArchives.isVirtualPath(chartPath)) {
			return ResourceResolver.Lookup.of(SongResources.fromPath(chartPath).parent());
		}
		synchronized (shared) {
			if (shared[0] == null) {
				shared[0] = new FolderLookup(chartPath.getParent());
			}
			return shared[0];
		}
	}

	private static ResourceCheck checkResources(BMSModel model, Path chartPath, FolderLookup[] shared, String pathname) {
		try {
			return ResourceChecker.check(model, resourceLookup(chartPath, shared));
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().warning("songlib_v2 resource check failed: " + pathname + " : " + e.getMessage());
			return null;
		}
	}

	private static boolean isHidden(Path path) {
		Path name = path.getFileName();
		return name != null && name.toString().startsWith(".");
	}

	private static boolean isHiddenEntry(String entry) {
		for (String name : entry.split("[/\\\\]")) {
			if (!name.isEmpty() && !name.equals(".") && !name.equals("..") && name.startsWith(".")) {
				return true;
			}
		}
		return false;
	}

	private static boolean isPreviewFile(String filename) {
		return (filename.startsWith("preview") || filename.startsWith("_preview"))
				&& (filename.endsWith(".wav") || filename.endsWith(".ogg")
						|| filename.endsWith(".mp3") || filename.endsWith(".flac"));
	}

	private static boolean isChartFile(String filename) {
		return filename.endsWith(".bms") || filename.endsWith(".bme") || filename.endsWith(".bml")
				|| filename.endsWith(".pms") || filename.endsWith(".bmson");
	}

	private record ChartFile(Path path, long lastModifiedTime, long mtimeNs, long fileSize) {}

	private record ExistingLoc(long locId, String path, int date, String preview, int contentFlags,
			long fileSize, long mtimeNs) {}

	private record ExistingFolder(String path, int date) {}

	private static final class V2UpdateContext {
		final String updatepath;
		final boolean updateAll;
		final String[] bmsroot;
		final Map<String, Long> rootIds;
		final Map<String, String> tags;
		final Map<String, Integer> favorites;
		final List<String> offlinePrefixes;
		final List<String> onlineRootPrefixes;
		final List<String> unreadablePrefixes;
		final long updatetime;
		final long scanEpoch;
		final Set<String> touchedFolderPaths = new HashSet<>();
		final SongInformationAccessor info;
		final boolean inlineV2Info;
		final AtomicInteger updatedCount;
		final SongUpdateTask task;
		boolean committedAny;

		V2UpdateContext(String updatepath, boolean updateAll, String[] bmsroot, Map<String, Long> rootIds,
				Map<String, String> tags, Map<String, Integer> favorites,
				List<String> offlinePrefixes, List<String> onlineRootPrefixes, List<String> unreadablePrefixes,
				long updatetime, long scanEpoch, SongInformationAccessor info, boolean inlineV2Info,
				AtomicInteger updatedCount, SongUpdateTask task) {
			this.updatepath = updatepath;
			this.updateAll = updateAll;
			this.bmsroot = bmsroot;
			this.rootIds = rootIds;
			this.tags = tags;
			this.favorites = favorites;
			this.offlinePrefixes = offlinePrefixes;
			this.onlineRootPrefixes = onlineRootPrefixes;
			this.unreadablePrefixes = unreadablePrefixes;
			this.updatetime = updatetime;
			this.scanEpoch = scanEpoch;
			this.info = info;
			this.inlineV2Info = inlineV2Info;
			this.updatedCount = updatedCount;
			this.task = task;
		}
	}

	private static final class V2Folder {
		final Path path;
		final long lastModifiedTime;
		final String title;
		final List<ChartFile> bmsfiles = new ArrayList<>();
		final List<V2Folder> dirs = new ArrayList<>();
		final Set<String> archiveEntries;
		boolean updateFolder = true;
		boolean txt;
		String previewpath;

		V2Folder(Path path, long lastModifiedTime, String title) {
			this(path, lastModifiedTime, title, new HashSet<>());
		}

		V2Folder(Path path, long lastModifiedTime, String title, Set<String> archiveEntries) {
			this.path = path;
			this.lastModifiedTime = lastModifiedTime;
			this.title = title;
			this.archiveEntries = archiveEntries;
		}

		void addFile(Path file, long mtime, long mtimeNs, long size) {
			if (isHidden(file)) return;
			String s = file.getFileName().toString().toLowerCase(Locale.ROOT);
			if (!txt && s.endsWith(".txt")) txt = true;
			if (previewpath == null && isPreviewFile(s)) previewpath = file.getFileName().toString();
			if (isChartFile(s)) bmsfiles.add(new ChartFile(file, mtime, mtimeNs, size));
		}

		void addArchiveFiles(Path archive, SongArchives.ArchiveContents contents,
				long archiveMtimeNs, long archiveFileSize) {
			for (String entry : contents.entries()) {
				if (isHiddenEntry(entry)) continue;
				if (contents.rootDirectory() != null && !entry.startsWith(contents.rootDirectory() + "/")) continue;
				String filename = Path.of(entry).getFileName().toString().toLowerCase(Locale.ROOT);
				if (!txt && filename.endsWith(".txt")) txt = true;
				archiveEntries.add(entry.toLowerCase(Locale.ROOT));
				if (previewpath == null && isPreviewFile(filename)) {
					previewpath = Path.of(entry).getFileName().toString();
				}
				if (SongArchives.isChartEntry(entry)) {
					bmsfiles.add(new ChartFile(SongArchives.virtualPath(archive, entry, contents.rootDirectory()),
							lastModifiedTime, archiveMtimeNs, archiveFileSize));
				}
			}
		}

		String resolvePreview(Path chartPath, String preview) {
			if (preview == null || preview.isEmpty()) {
				return previewpath != null ? previewpath : "";
			}
			if (previewExists(chartPath, preview)) {
				return preview;
			}
			int sep = Math.max(preview.lastIndexOf('/'), preview.lastIndexOf('\\'));
			int ext = preview.lastIndexOf('.');
			if (ext <= sep) {
				return preview;
			}
			String baseName = preview.substring(0, ext);
			for (String fallbackExt : List.of(".ogg", ".mp3", ".flac")) {
				String fallback = baseName + fallbackExt;
				if (previewExists(chartPath, fallback)) {
					return fallback;
				}
			}
			return preview;
		}

		private boolean previewExists(Path chartPath, String preview) {
			try {
				Path candidate = chartPath.getParent().resolve(preview).normalize();
				String entry = SongArchives.entryName(candidate);
				return entry != null ? archiveEntries.contains(entry.toLowerCase(Locale.ROOT))
						: Files.isRegularFile(candidate);
			} catch (InvalidPathException e) {
				return false;
			}
		}
	}

	private static final class V2WriteStatements implements AutoCloseable {
		private final Connection conn;
		private PreparedStatement upsertChartStmt;
		private PreparedStatement selectChartIdStmt;
		private PreparedStatement upsertLocStmt;
		private PreparedStatement selectLocIdStmt;
		private PreparedStatement upsertFolderStmt;

		V2WriteStatements(Connection conn) {
			this.conn = conn;
		}

		private void ensureChartStatements() throws SQLException {
			if (upsertChartStmt != null) {
				return;
			}
			this.upsertChartStmt = conn.prepareStatement("""
					INSERT INTO chart (
					    sha256, md5, charthash, title, subtitle, genre, artist, subartist, search_text,
					    mode, level, difficulty, notes, length, minbpm, maxbpm, judge, feature, first_added_epoch
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					ON CONFLICT(sha256) DO UPDATE SET
					    md5 = excluded.md5,
					    charthash = excluded.charthash,
					    title = excluded.title,
					    subtitle = excluded.subtitle,
					    genre = excluded.genre,
					    artist = excluded.artist,
					    subartist = excluded.subartist,
					    search_text = excluded.search_text,
					    mode = excluded.mode,
					    level = excluded.level,
					    difficulty = excluded.difficulty,
					    notes = excluded.notes,
					    length = excluded.length,
					    minbpm = excluded.minbpm,
					    maxbpm = excluded.maxbpm,
					    judge = excluded.judge,
					    feature = excluded.feature,
					    first_added_epoch = CASE WHEN chart.first_added_epoch > 0 THEN chart.first_added_epoch ELSE excluded.first_added_epoch END
					""");
			this.selectChartIdStmt = conn.prepareStatement("SELECT chart_id FROM chart WHERE sha256 = ?");
		}

		private void ensureLocationStatements() throws SQLException {
			if (upsertLocStmt != null) {
				return;
			}
			this.upsertLocStmt = conn.prepareStatement("""
					INSERT INTO chart_location (
					    chart_id, root_id, container_id, path, folder, parent, rel_path, entry_path,
					    file_size, mtime_ns, stagefile, banner, backbmp, preview,
					    content_flags, favorite, tag, date, adddate, availability, last_seen_epoch
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					ON CONFLICT(path) DO UPDATE SET
					    chart_id = excluded.chart_id,
					    root_id = COALESCE(excluded.root_id, chart_location.root_id),
					    container_id = COALESCE(excluded.container_id, chart_location.container_id),
					    folder = excluded.folder,
					    parent = excluded.parent,
					    rel_path = excluded.rel_path,
					    entry_path = excluded.entry_path,
					    file_size = excluded.file_size,
					    mtime_ns = excluded.mtime_ns,
					    stagefile = excluded.stagefile,
					    banner = excluded.banner,
					    backbmp = excluded.backbmp,
					    preview = excluded.preview,
					    content_flags = excluded.content_flags,
					    favorite = excluded.favorite,
					    tag = excluded.tag,
					    date = excluded.date,
					    adddate = CASE WHEN chart_location.adddate > 0 THEN chart_location.adddate ELSE excluded.adddate END,
					    availability = excluded.availability,
					    last_seen_epoch = excluded.last_seen_epoch
					""");
			this.selectLocIdStmt = conn.prepareStatement("SELECT loc_id FROM chart_location WHERE path = ?");
		}

		private void ensureFolderStatement() throws SQLException {
			if (upsertFolderStmt != null) {
				return;
			}
			this.upsertFolderStmt = conn.prepareStatement("""
					INSERT OR REPLACE INTO folder_entry (
					    path, title, subtitle, command, type, banner, parent, date, adddate, max
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					""");
		}

		long upsertChart(SongData sd, long nowEpoch) throws SQLException {
			ensureChartStatements();
			String sha = sd.getSha256();
			String title = nonNull(sd.getTitle());
			String subtitle = nonNull(sd.getSubtitle());
			String genre = nonNull(sd.getGenre());
			String artist = nonNull(sd.getArtist());
			String subartist = nonNull(sd.getSubartist());
			String searchText = SongLibV2Schema.buildSearchText(title, subtitle, artist, subartist, genre);

			SongLibV2Schema.bindHash(upsertChartStmt, 1, sha, 64);
			SongLibV2Schema.bindHash(upsertChartStmt, 2, sd.getMd5(), 32);
			SongLibV2Schema.bindHash(upsertChartStmt, 3, sd.getCharthash(), 64);
			upsertChartStmt.setString(4, title);
			upsertChartStmt.setString(5, subtitle);
			upsertChartStmt.setString(6, genre);
			upsertChartStmt.setString(7, artist);
			upsertChartStmt.setString(8, subartist);
			upsertChartStmt.setString(9, searchText);
			upsertChartStmt.setInt(10, sd.getMode());
			upsertChartStmt.setInt(11, sd.getLevel());
			upsertChartStmt.setInt(12, sd.getDifficulty());
			upsertChartStmt.setInt(13, sd.getNotes());
			upsertChartStmt.setInt(14, sd.getLength());
			upsertChartStmt.setInt(15, sd.getMinbpm());
			upsertChartStmt.setInt(16, sd.getMaxbpm());
			upsertChartStmt.setInt(17, sd.getJudge());
			upsertChartStmt.setInt(18, sd.getFeature());
			upsertChartStmt.setLong(19, sd.getAdddate() > 0 ? sd.getAdddate() : nowEpoch);
			upsertChartStmt.executeUpdate();

			SongLibV2Schema.bindHash(selectChartIdStmt, 1, sha, 64);
			try (ResultSet rs = selectChartIdStmt.executeQuery()) {
				if (rs.next()) {
					return rs.getLong(1);
				}
			}
			throw new SQLException("Failed to resolve chart_id for sha256=" + sha);
		}

		long upsertLocation(long chartId, Long rootId, Long containerId, SongData sd,
				String relPath, String entryPath, long fileSize, long mtimeNs, int availability, long nowEpoch)
				throws SQLException {
			ensureLocationStatements();
			upsertLocStmt.setLong(1, chartId);
			if (rootId != null) upsertLocStmt.setLong(2, rootId);
			else upsertLocStmt.setNull(2, Types.INTEGER);
			if (containerId != null) upsertLocStmt.setLong(3, containerId);
			else upsertLocStmt.setNull(3, Types.INTEGER);
			upsertLocStmt.setString(4, sd.getPath());
			upsertLocStmt.setString(5, nonNull(sd.getFolder()));
			upsertLocStmt.setString(6, nonNull(sd.getParent()));
			upsertLocStmt.setString(7, nonNull(relPath));
			if (entryPath != null) upsertLocStmt.setString(8, entryPath);
			else upsertLocStmt.setNull(8, Types.VARCHAR);
			upsertLocStmt.setLong(9, fileSize);
			upsertLocStmt.setLong(10, mtimeNs);
			upsertLocStmt.setString(11, nonNull(sd.getStagefile()));
			upsertLocStmt.setString(12, nonNull(sd.getBanner()));
			upsertLocStmt.setString(13, nonNull(sd.getBackbmp()));
			upsertLocStmt.setString(14, nonNull(sd.getPreview()));
			upsertLocStmt.setInt(15, sd.getContent());
			upsertLocStmt.setInt(16, sd.getFavorite());
			upsertLocStmt.setString(17, nonNull(sd.getTag()));
			upsertLocStmt.setInt(18, sd.getDate());
			upsertLocStmt.setInt(19, sd.getAdddate());
			upsertLocStmt.setInt(20, availability);
			upsertLocStmt.setLong(21, nowEpoch);
			upsertLocStmt.executeUpdate();

			selectLocIdStmt.setString(1, sd.getPath());
			try (ResultSet rs = selectLocIdStmt.executeQuery()) {
				return rs.next() ? rs.getLong(1) : -1L;
			}
		}

		void upsertFolder(FolderData fd) throws SQLException {
			ensureFolderStatement();
			upsertFolderStmt.setString(1, fd.getPath());
			upsertFolderStmt.setString(2, fd.getTitle());
			upsertFolderStmt.setString(3, fd.getSubtitle());
			upsertFolderStmt.setString(4, fd.getCommand());
			upsertFolderStmt.setInt(5, fd.getType());
			upsertFolderStmt.setString(6, fd.getBanner());
			upsertFolderStmt.setString(7, fd.getParent());
			upsertFolderStmt.setInt(8, fd.getDate());
			upsertFolderStmt.setInt(9, fd.getAdddate());
			upsertFolderStmt.setInt(10, fd.getMax());
			upsertFolderStmt.executeUpdate();
		}

		@Override
		public void close() throws SQLException {
			SQLException failure = null;
			for (PreparedStatement ps : new PreparedStatement[] {
					upsertChartStmt, selectChartIdStmt, upsertLocStmt, selectLocIdStmt, upsertFolderStmt }) {
				if (ps != null) {
					try {
						ps.close();
					} catch (SQLException e) {
						if (failure == null) failure = e;
						else failure.addSuppressed(e);
					}
				}
			}
			if (failure != null) {
				throw failure;
			}
		}
	}
}
