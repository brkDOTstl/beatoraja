package bms.player.beatoraja.song;

import java.beans.IntrospectionException;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.FileVisitResult;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import bms.player.beatoraja.SQLiteDatabaseAccessor;
import bms.player.beatoraja.Validatable;
import bms.player.beatoraja.Config.SongArchiveExtractMode;
import bms.player.beatoraja.song.archive.SongArchives;
import org.apache.commons.dbutils.QueryRunner;
import org.apache.commons.dbutils.ResultSetHandler;
import org.apache.commons.dbutils.handlers.BeanListHandler;
import org.apache.commons.dbutils.handlers.ColumnListHandler;
import org.apache.commons.dbutils.handlers.MapListHandler;
import org.apache.commons.dbutils.handlers.ScalarHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConfig.SynchronousMode;
import org.sqlite.SQLiteDataSource;
import bms.player.beatoraja.PooledSQLiteDataSource;

import bms.model.*;

/**
 * 楽曲データベースへのアクセスクラス
 * 
 * @author exch
 */
public class SQLiteSongDatabaseAccessor extends SQLiteDatabaseAccessor implements SongDatabaseAccessor, AutoCloseable {

	public enum SongUpdaterType {
		BATCHED,
		LEGACY
	}

	private javax.sql.DataSource ds;

	private final Path dbPath;

	private final Path root;

	private final ResultSetHandler<List<SongData>> songhandler = new BeanListHandler<SongData>(SongData.class);
	private final ResultSetHandler<List<FolderData>> folderhandler = new BeanListHandler<FolderData>(FolderData.class);

	private final QueryRunner qr;

	private final SongReviewAccessor reviewdb;

	private final String reviewpath;

	private final SongUpdaterType songUpdaterType;

	private final boolean scanSongArchives;

	private final SongArchiveExtractMode songArchiveExtractMode;

	private Map<String, SongReview> songReviewCache = Collections.emptyMap();

	private boolean songReviewCacheLoaded;

	private final AtomicLong songMetadataRevision = new AtomicLong();

	private List<SongDatabaseAccessorPlugin> plugins = new ArrayList();
	
	public SQLiteSongDatabaseAccessor(String filepath, String[] bmsroot) throws ClassNotFoundException {
		this(filepath, bmsroot, null, SongUpdaterType.BATCHED, false);
	}

	public SQLiteSongDatabaseAccessor(String filepath, String[] bmsroot, String reviewpath) throws ClassNotFoundException {
		this(filepath, bmsroot, reviewpath, SongUpdaterType.BATCHED, false);
	}

	public SQLiteSongDatabaseAccessor(String filepath, String[] bmsroot, String reviewpath,
			SongUpdaterType songUpdaterType) throws ClassNotFoundException {
		this(filepath, bmsroot, reviewpath, songUpdaterType, false);
	}

	public SQLiteSongDatabaseAccessor(String filepath, String[] bmsroot, String reviewpath,
			SongUpdaterType songUpdaterType, boolean scanSongArchives) throws ClassNotFoundException {
		this(filepath, bmsroot, reviewpath, songUpdaterType, scanSongArchives,
				SongArchiveExtractMode.NO_TEMPORARY_FILES);
	}

	public SQLiteSongDatabaseAccessor(String filepath, String[] bmsroot, String reviewpath,
			SongUpdaterType songUpdaterType, boolean scanSongArchives, SongArchiveExtractMode songArchiveExtractMode)
			throws ClassNotFoundException {
		super(new Table("folder", 
				new Column("title", "TEXT"),
				new Column("subtitle", "TEXT"),
				new Column("command", "TEXT"),
				new Column("path", "TEXT", 0, 1),
				new Column("banner", "TEXT"),
				new Column("parent", "TEXT"),
				new Column("type", "INTEGER"),
				new Column("date", "INTEGER"),
				new Column("adddate", "INTEGER"),
				new Column("max", "INTEGER"),
				// BatchedSongDatabaseUpdater が中を調べ終えた時の印。古い版が行を書き直すと NULL に戻る。
				// Set after a complete listing; older versions reset it to NULL when they rewrite the row.
				new Column("listed", "INTEGER")
				),
				new Table("song",
						new Column("md5", "TEXT", 1, 0),
						new Column("sha256", "TEXT", 1, 0),
						new Column("title", "TEXT"),
						new Column("subtitle", "TEXT"),
						new Column("genre", "TEXT"),
						new Column("artist", "TEXT"),
						new Column("subartist", "TEXT"),
						new Column("tag", "TEXT"),
						new Column("path", "TEXT", 0, 1),
						new Column("folder", "TEXT"),
						new Column("stagefile", "TEXT"),
						new Column("banner", "TEXT"),
						new Column("backbmp", "TEXT"),
						new Column("preview", "TEXT"),
						new Column("parent", "TEXT"),
						new Column("level", "INTEGER"),
						new Column("difficulty", "INTEGER"),
						new Column("maxbpm", "INTEGER"),
						new Column("minbpm", "INTEGER"),
						new Column("length", "INTEGER"),
						new Column("mode", "INTEGER"),
						new Column("judge", "INTEGER"),
						new Column("feature", "INTEGER"),
						new Column("content", "INTEGER"),
						new Column("date", "INTEGER"),
						new Column("favorite", "INTEGER"),
						new Column("adddate", "INTEGER"),
						new Column("notes", "INTEGER"),
						new Column("charthash", "TEXT")
						),
				new Table("song_resource",
						new Column("path", "TEXT", 1, 1),
						new Column("version", "INTEGER"),
						new Column("checkdate", "INTEGER"),
						new Column("sound_events", "INTEGER"),
						new Column("sound_missing_events", "INTEGER"),
						new Column("bga_refs", "INTEGER"),
						new Column("bga_missing", "INTEGER"),
						new Column("files", "TEXT")
						));
		
		Class.forName("org.sqlite.JDBC");
		SQLiteConfig conf = new SQLiteConfig();
		conf.setBusyTimeout(5000);
		conf.setTempStore(SQLiteConfig.TempStore.MEMORY);
		conf.setSynchronous(SynchronousMode.NORMAL);
		SQLiteDataSource source = new SQLiteDataSource(conf);
		source.setUrl("jdbc:sqlite:" + filepath);
		this.dbPath = filepath != null && !filepath.isEmpty() && !":memory:".equals(filepath) ? Paths.get(filepath) : null;
		ds = new PooledSQLiteDataSource(source);
		qr = new QueryRunner(ds);
		this.reviewpath = reviewpath;
		this.songUpdaterType = Objects.requireNonNullElse(songUpdaterType, SongUpdaterType.BATCHED);
		this.scanSongArchives = scanSongArchives;
		this.songArchiveExtractMode = Objects.requireNonNullElse(songArchiveExtractMode,
				SongArchiveExtractMode.NO_TEMPORARY_FILES);
		reviewdb = reviewpath != null && reviewpath.length() > 0 ? new SongReviewAccessor(reviewpath) : null;
		root = Paths.get(".");
		createTable();
		migrateLegacySongReviews();
	}
		
	/** A chart to (re)process; previousContent is -1 for a chart new to the database. */
	private record UpdateTarget(Path path, String pathname, long lastModifiedTime, int previousContent) {
	}

	/** song.content bits owned by the resource check. */
	static final int RESOURCE_CONTENT_MASK = SongData.CONTENT_MISSING_SOUND | SongData.CONTENT_MISSING_BGA
			| SongData.CONTENT_MISSING_IMAGE | SongData.CONTENT_RESOURCE_CHECKED;

	private static final String RESOURCE_COLUMNS = "sound_events, sound_missing_events, bga_refs, bga_missing, files";

	private static final ResultSetHandler<ResourceCheck> resourcehandler = rs -> {
		if (!rs.next()) {
			return null;
		}
		return new ResourceCheck(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
				ResourceCheck.parseMissing(rs.getString(5)));
	};

	@Override
	public ResourceCheck getResourceCheck(String path) {
		try {
			return qr.query("SELECT " + RESOURCE_COLUMNS + " FROM song_resource WHERE path = ?", resourcehandler, path);
		} catch (SQLException e) {
			Logger.getGlobal().warning("リソースチェック結果の読み込み失敗 : " + e.getMessage());
			return null;
		}
	}

	private static ResourceCheck getResourceCheck(QueryRunner qr, Connection conn, String path) throws SQLException {
		return qr.query(conn, "SELECT " + RESOURCE_COLUMNS + " FROM song_resource WHERE path = ?", resourcehandler, path);
	}

	@Override
	public void setResourceCheck(String path, ResourceCheck check) {
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			writeResourceCheck(qr, conn, path, check, Calendar.getInstance().getTimeInMillis() / 1000);
			qr.update(conn, "UPDATE song SET content = (content & ?) | ? WHERE path = ?", ~RESOURCE_CONTENT_MASK,
					check.applyContent(0), path);
			conn.commit();
		} catch (SQLException e) {
			Logger.getGlobal().warning("リソースチェック結果の書き込み失敗 : " + e.getMessage());
		}
	}

	private static void writeResourceCheck(QueryRunner qr, Connection conn, String path, ResourceCheck check, long time)
			throws SQLException {
		if (check.isComplete()) {
			qr.update(conn, "DELETE FROM song_resource WHERE path = ?", path);
		} else {
			qr.update(conn, "INSERT OR REPLACE INTO song_resource "
					+ "(path, version, checkdate, sound_events, sound_missing_events, bga_refs, bga_missing, files) "
					+ "VALUES(?,?,?,?,?,?,?,?)", path, ResourceCheck.VERSION, time, check.getSoundEvents(),
					check.getSoundMissingEvents(), check.getBgaRefs(), check.getBgaMissing(), check.toJson());
		}
	}

	/** Drops details of charts no longer in the song table and logs a summary. */
	private void finishResourceUpdate(Connection conn) throws SQLException {
		qr.update(conn, "DELETE FROM song_resource WHERE path NOT IN (SELECT path FROM song)");
		final Number missing = qr.query(conn, "SELECT COUNT(*) FROM song WHERE (content & ?) != 0",
				new ScalarHandler<Number>(), SongData.CONTENT_MISSING_RESOURCE);
		final Number unchecked = qr.query(conn, "SELECT COUNT(*) FROM song WHERE (content & ?) = 0",
				new ScalarHandler<Number>(), SongData.CONTENT_RESOURCE_CHECKED);
		Logger.getGlobal().info("リソース不足の譜面 : " + (missing != null ? missing.intValue() : 0)
				+ " / 未チェック : " + (unchecked != null ? unchecked.intValue() : 0));
	}

	@Override
	public List<String> getResourceUncheckedPaths(int limit) {
		try {
			return qr.query("SELECT path FROM song WHERE (content & ?) = 0 LIMIT ?", new ColumnListHandler<String>(1),
					SongData.CONTENT_RESOURCE_CHECKED, limit);
		} catch (SQLException e) {
			Logger.getGlobal().warning("未チェック楽曲の取得失敗 : " + e.getMessage());
			return Collections.emptyList();
		}
	}

	@Override
	public int checkUncheckedResources(int limit) {
		return checkUncheckedResources(limit, () -> false);
	}

	/** Returns false when interrupted. */
	private static boolean waitWhile(BooleanSupplier held) {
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
		final List<String> paths = getResourceUncheckedPaths(limit);
		if (paths.isEmpty()) {
			return 0;
		}
		final long now = Calendar.getInstance().getTimeInMillis() / 1000;
		Map<String, ResourceCheck> results = new LinkedHashMap<>();
		BMSDecoder bmsDecoder = null;
		BMSONDecoder bmsonDecoder = null;
		for (String pathname : paths) {
			if (!waitWhile(held)) {
				return 0;
			}
			final Path chartPath = Paths.get(pathname);
			final BMSModel model;
			if (pathname.toLowerCase(Locale.ROOT).endsWith(".bmson")) {
				if (bmsonDecoder == null) {
					bmsonDecoder = QuietChartDecoders.newBmsonDecoder(BMSModel.LNTYPE_LONGNOTE);
				}
				model = decodeChart(chartPath, pathname, null, bmsonDecoder);
			} else {
				if (bmsDecoder == null) {
					bmsDecoder = QuietChartDecoders.newBmsDecoder(BMSModel.LNTYPE_LONGNOTE);
				}
				model = decodeChart(chartPath, pathname, bmsDecoder, null);
			}
			ResourceCheck check = model != null ? checkResources(model, chartPath, new FolderLookup[1], pathname) : null;
			if (check == null) {
				// Unreadable charts are marked checked so that they are not retried forever.
				check = new ResourceCheck(0, 0, 0, 0, List.of());
			}
			results.put(pathname, check);
		}
		if (!waitWhile(held)) {
			return 0;
		}
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			for (Map.Entry<String, ResourceCheck> entry : results.entrySet()) {
				writeResourceCheck(qr, conn, entry.getKey(), entry.getValue(), now);
				qr.update(conn, "UPDATE song SET content = (content & ?) | ? WHERE path = ?", ~RESOURCE_CONTENT_MASK,
						entry.getValue().applyContent(0), entry.getKey());
			}
			conn.commit();
		} catch (SQLException e) {
			Logger.getGlobal().warning("リソースチェック結果の書き込み失敗 : " + e.getMessage());
			return 0;
		}
		checkpointWal();
		return results.size();
	}

	@Override
	public int countUncheckedResourceSongs() {
		return countSongs("(content & ?) = 0", SongData.CONTENT_RESOURCE_CHECKED);
	}

	@Override
	public int countMissingResourceSongs() {
		return countSongs("(content & ?) != 0", SongData.CONTENT_MISSING_RESOURCE);
	}

	private int countSongs(String condition, int flags) {
		try {
			final Number count = qr.query("SELECT COUNT(*) FROM song WHERE " + condition,
					new ScalarHandler<Number>(), flags);
			return count != null ? count.intValue() : 0;
		} catch (SQLException e) {
			return 0;
		}
	}

	/**
	 * Lookup for the charts of one folder while updating. Plain folders share one
	 * listing; archive charts resolve through their song resource.
	 */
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
			Logger.getGlobal().warning("リソースチェック失敗 : " + pathname + " : " + e.getMessage());
			return null;
		}
	}

	/**
	 * 同時に読む譜面ファイルの数。解析は並列に行うが、ハードディスクでは多くを同時に読むほど遅くなる。
	 * Chart files read at the same time. Decoding runs on more threads, but reading many files at once is slow on hard disks.
	 */
	private static final Semaphore CHART_READS = new Semaphore(4);

	static BMSModel decodeChart(Path path, String pathname) {
		return decodeChart(path, pathname, null, null);
	}

	private static BMSModel decodeChart(Path path, String pathname, BMSDecoder reusableBmsDecoder,
			BMSONDecoder reusableBmsonDecoder) {
		try {
			final SongResource resource = SongResources.fromPath(path);
			final ChartInformation chart = new ChartInformation(new ChartSource() {
				@Override
				public String location() {
					return resource.displayPath();
				}

				@Override
				public java.io.InputStream openStream() throws IOException {
					CHART_READS.acquireUninterruptibly();
					try (java.io.InputStream stream = resource.openStream()) {
						return new java.io.ByteArrayInputStream(stream.readAllBytes());
					} finally {
						CHART_READS.release();
					}
				}
			}, BMSModel.LNTYPE_LONGNOTE, null);
			if (pathname.toLowerCase(Locale.ROOT).endsWith(".bmson")) {
				BMSONDecoder decoder = reusableBmsonDecoder != null
						? reusableBmsonDecoder
						: QuietChartDecoders.newBmsonDecoder(BMSModel.LNTYPE_LONGNOTE);
				return QuietChartDecoders.decodeQuietly(() -> decoder.decode(chart));
			}
			BMSDecoder decoder = reusableBmsDecoder != null
					? reusableBmsDecoder
					: QuietChartDecoders.newBmsDecoder(BMSModel.LNTYPE_LONGNOTE);
			if (SongArchives.isVirtualPath(path)) {
				byte[] data = SongArchives.readEntry(path);
				return QuietChartDecoders.decodeQuietly(() -> decoder.decode(data, false, null));
			}
			return QuietChartDecoders.decodeQuietly(() -> decoder.decode(chart));
		} catch (Exception | LinkageError e) {
			Logger.getGlobal().severe("Error while decoding chart at path: " + pathname + e.getMessage());
			return null;
		}
	}

	public void addPlugin(SongDatabaseAccessorPlugin plugin) {
		plugins.add(plugin);
	}
	
	/**
	 * 楽曲データベースを初期テーブルを作成する。 すでに初期テーブルを作成している場合は何もしない。
	 */
	private void createTable() {
		try {
			// songテーブル作成(存在しない場合)
			validate(qr);
			
			if(qr.query("PRAGMA TABLE_INFO(song)", new MapListHandler()).stream().anyMatch(m -> m.get("name").equals("sha256") && (int)(m.get("pk")) == 1)) {
				qr.update("ALTER TABLE [song] RENAME TO [old_song]");
				validate(qr);
				qr.update("INSERT INTO song SELECT "
						+ "md5, sha256, title, subtitle, genre, artist, subartist, tag, path,"
						+ "folder, stagefile, banner, backbmp, preview, parent, level, difficulty,"
						+ "maxbpm, minbpm, length, mode, judge, feature, content,"
						+ "date, favorite, notes, adddate, charthash "
						+ "FROM old_song GROUP BY path HAVING MAX(adddate)");
				qr.update("DROP TABLE old_song");
			}
			enableWalMode();
			createIndexes();
			checkpointWal();
		} catch (SQLException e) {
			Logger.getGlobal().severe("楽曲データベース初期化中の例外:" + e.getMessage());
		}
	}

	private void enableWalMode() {
		// Enable persistent WAL once at initialization; PooledSQLiteDataSource closes the
		// stateful PRAGMA connection so all subsequent pooled connections remain reusable.
		// Gracefully ignored on read-only databases.
		try {
			qr.query("PRAGMA journal_mode=WAL", new ScalarHandler<>());
		} catch (SQLException e) {
			Logger.getGlobal().fine("SQLite WAL mode skipped : " + e.getMessage());
		}
	}

	private void checkpointWal() {
		if (dbPath == null) {
			return;
		}
		try (Connection conn = ds.getConnection();
			 Statement stmt = conn.createStatement();
			 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
			if (rs.next()) {
				// Consume checkpoint summary row (busy, log, checkpointed) before closing.
				rs.getInt(1);
			}
		} catch (SQLException e) {
			Logger.getGlobal().fine("SQLite WAL checkpoint skipped : " + e.getMessage());
		}
	}

	private void createIndexes() throws SQLException {
		qr.update("CREATE INDEX IF NOT EXISTS idx_song_folder ON song(folder)");
		qr.update("CREATE INDEX IF NOT EXISTS idx_song_sha256 ON song(sha256)");
		qr.update("CREATE INDEX IF NOT EXISTS idx_song_md5 ON song(md5)");
		qr.update("CREATE INDEX IF NOT EXISTS idx_song_parent ON song(parent)");
		qr.update("CREATE INDEX IF NOT EXISTS idx_folder_parent ON folder(parent)");
	}

	public void close() {
		checkpointWal();
		if (reviewdb != null) {
			reviewdb.close();
		}
		if (ds instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (Exception e) {
				Logger.getGlobal().fine("SQLite song database close failed : " + e.getMessage());
			}
		}
	}

	private void migrateLegacySongReviews() {
		if (reviewdb == null) {
			return;
		}
		try {
			List<SongData> legacyReviews = qr.query(
					"SELECT sha256, tag, favorite FROM song WHERE (tag IS NOT NULL AND tag != '') OR favorite > 0",
					songhandler);
			Map<String, SongReview> existingReviews = reviewdb.getSongReviews();
			List<SongData> migrationTargets = new ArrayList<>();
			for (SongData legacyReview : legacyReviews) {
				SongReview existingReview = existingReviews.get(legacyReview.getSha256());
				SongReview review = existingReview != null ? existingReview : new SongReview();
				review.setSha256(legacyReview.getSha256());
				boolean migrate = false;
				if ((review.getTag() == null || review.getTag().length() == 0)
						&& legacyReview.getTag() != null && legacyReview.getTag().length() > 0) {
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
			reviewdb.setSongReviews(migrationTargets.toArray(new SongData[0]));
			qr.update("UPDATE song SET favorite = 0 WHERE favorite > 0");
			songReviewCacheLoaded = false;
		} catch (SQLException e) {
			Logger.getGlobal().severe("楽曲評価データ移行中の例外:" + e.getMessage());
		}
	}

	private SongData[] toSongDataArray(List<SongData> songs) {
		List<SongData> validSongs = Validatable.removeInvalidElements(songs);
		applySongReviews(validSongs);
		return validSongs.toArray(new SongData[validSongs.size()]);
	}

	private void applySongReviews(List<SongData> songs) {
		if (songs == null || songs.size() == 0) {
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
		if (reviewpath == null || reviewpath.length() == 0) {
			return "song";
		}
		return "(SELECT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist,"
				+ "COALESCE(review.tag, '') AS tag, path, folder, stagefile, banner, backbmp, preview, parent,"
				+ "level, difficulty, maxbpm, minbpm, length, mode, judge, feature, content, song.date AS date,"
				+ "((COALESCE(review.favorite, 0) & 3) | ((COALESCE(review.hidden, 0) & 3) << 2)) AS favorite, adddate, notes, charthash"
				+ " FROM song LEFT OUTER JOIN reviewdb.review AS review ON song.sha256 = review.sha256)";
	}

	
	/**
	 * 楽曲を取得する
	 * 
	 * @param key
	 *            属性
	 * @param value
	 *            属性値
	 * @return 検索結果
	 */
	public SongData[] getSongDatas(String key, String value) {
		try {
			final List<SongData> m = qr.query("SELECT * FROM song WHERE " + key + " = ?", songhandler, value);
			return toSongDataArray(m);
		} catch (Exception e) {
			e.printStackTrace();
			Logger.getGlobal().severe("song.db更新時の例外:" + e.getMessage());
		}
		return SongData.EMPTY;
	}

	@Override
	public SongData[] getSongDatasByParents(String[] parents) {
		return querySongsByColumnIn("parent", parents);
	}

	@Override
	public SongData[] getSongDatasByFolders(String[] folders) {
		return querySongsByColumnIn("folder", folders);
	}

	private SongData[] querySongsByColumnIn(String column, String[] values) {
		if (values == null || values.length == 0) {
			return SongData.EMPTY;
		}
		final Set<String> distinct = new LinkedHashSet<>();
		for (String v : values) {
			if (v != null && !v.isEmpty()) {
				distinct.add(v);
			}
		}
		if (distinct.isEmpty()) {
			return SongData.EMPTY;
		}
		final List<String> list = new ArrayList<>(distinct);
		final List<SongData> results = new ArrayList<>();
		final int batchSize = 500;
		try (Connection conn = ds.getConnection()) {
			for (int offset = 0; offset < list.size(); offset += batchSize) {
				int count = Math.min(batchSize, list.size() - offset);
				StringBuilder sb = new StringBuilder(36 + count * 2);
				sb.append("SELECT * FROM song WHERE ").append(column).append(" IN (");
				Object[] params = new Object[count];
				for (int i = 0; i < count; i++) {
					if (i > 0) sb.append(',');
					sb.append('?');
					params[i] = list.get(offset + i);
				}
				sb.append(')');
				results.addAll(qr.query(conn, sb.toString(), songhandler, params));
			}
			return toSongDataArray(results);
		} catch (Exception e) {
			Logger.getGlobal().severe("song.dbバッチ取得時の例外 (" + column + "): " + e.getMessage());
			return SongData.EMPTY;
		}
	}

	@Override
	public String getFolderLampFingerprint() {
		if (dbPath == null || bms.player.beatoraja.PlayDataAccessor.hasNonEmptyWal(dbPath) || !Files.isRegularFile(dbPath)) {
			return null;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement stmt = conn.prepareStatement(
					 "SELECT COUNT(*), COALESCE(MAX(date), 0), COALESCE(SUM(length(parent) + length(folder) + mode), 0) FROM song");
			 ResultSet rs = stmt.executeQuery()) {
			String agg = rs.next()
					? (rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getLong(3))
					: "0:0:0";
			return bms.player.beatoraja.PlayDataAccessor.computeSqliteFingerprint(dbPath, agg);
		} catch (SQLException e) {
			return null;
		}
	}

	@Override
	public String getFolderLampQuickStamp() {
		return bms.player.beatoraja.PlayDataAccessor.readQuickFileStamp(dbPath);
	}

	/**
	 * MD5/SHA256で指定した楽曲をまとめて取得する
	 * 
	 * @param hashes
	 *            楽曲のMD5/SHA256
	 * @return 取得した楽曲
	 */
	public SongData[] getSongDatas(String[] hashes) {
		if (hashes == null || hashes.length == 0) {
			return SongData.EMPTY;
		}
		try {
			// 16 進以外は保存済みのハッシュと一致し得ないので、SQL に入れない(難易度表など外部の値をそのまま埋め込まない)。
			// Non-hex strings can never match a stored hash; keep them (e.g. from external tables) out of the SQL.
			final List<String> valid = Stream.of(hashes).filter(SQLiteSongDatabaseAccessor::isHexHash).toList();
			if (valid.isEmpty()) {
				return SongData.EMPTY;
			}
			List<SongData> m = queryByHashes(qr, valid, group -> {
				var bySha256 = group.stream().collect(Collectors.partitioningBy(hash -> hash.length() > 32));
				List<String> md5s = bySha256.get(false);
				List<String> sha256s = bySha256.get(true);
				if (!md5s.isEmpty() && !sha256s.isEmpty()) {
					return "SELECT * FROM song WHERE md5 IN (" + quoteHashes(md5s) + ") OR sha256 IN ("
							+ quoteHashes(sha256s) + ")";
				} else if (!md5s.isEmpty()) {
					return "SELECT * FROM song WHERE md5 IN (" + quoteHashes(md5s) + ")";
				} else {
					return "SELECT * FROM song WHERE sha256 IN (" + quoteHashes(sha256s) + ")";
				}
			}, songhandler);
			// MD5 と SHA-256 の両方で指定された曲は、分けた検索の両方から返り得る。
			// A song asked for by both its MD5 and its SHA-256 can come from two groups.
			final Set<String> paths = new HashSet<>();
			m.removeIf(song -> song.getPath() != null && !paths.add(song.getPath()));
			// 検索並び順保持。以前は比較のたびに hashes 全体を走査していた(曲数の二乗 × log)。位置の表を一度だけ作る。
			// 規則は従来どおり: 重複したハッシュは最後の位置、SHA-256 と MD5 の位置の小さい方、安定な降順。
			// Keep the search order. Comparisons used to scan all hashes (n^2 log n); build the position table once.
			// Same rules as before: a repeated hash counts at its last position, the smaller of the SHA-256 and MD5
			// positions is used, and the sort is stable and descending.
			List<SongData> sorted = sortByHashPosition(m, hashes);

			return toSongDataArray(sorted);
		} catch (Exception e) {
			e.printStackTrace();
			Logger.getGlobal().severe("song.db更新時の例外:" + e.getMessage());
		}

		return SongData.EMPTY;
	}

	public static boolean isHexHash(String hash) {
		if (hash == null || hash.isEmpty() || hash.length() > 64) {
			return false;
		}
		for (int i = 0; i < hash.length(); i++) {
			char c = hash.charAt(i);
			if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) {
				return false;
			}
		}
		return true;
	}

	static List<SongData> sortByHashPosition(List<SongData> songs, String[] hashes) {
		final Map<String, Integer> lastPosition = new HashMap<>(hashes.length * 2);
		for (int i = 0; i < hashes.length; i++) {
			lastPosition.put(hashes[i], i);
		}
		final Map<SongData, Integer> rank = new IdentityHashMap<>(songs.size() * 2);
		for (SongData song : songs) {
			Integer sha256 = lastPosition.get(song.getSha256());
			Integer md5 = lastPosition.get(song.getMd5());
			rank.put(song, Math.min(sha256 != null ? sha256 : Integer.MAX_VALUE, md5 != null ? md5 : Integer.MAX_VALUE));
		}
		final List<SongData> sorted = new ArrayList<>(songs);
		sorted.sort((a, b) -> Integer.compare(rank.get(b), rank.get(a)));
		return sorted;
	}

	static final int PRIMARY_RULES_BATCH_SIZE = 2000;

	public SongData[] getSongDatas(String sql, String score, String scorelog, String info) {
		return querySongDatas(sql, score, scorelog, info, null);
	}

	@Override public SongData[] getSongDatasForScoring(String sql, String score, String scorelog, String info, int lnmode) {
		return querySongDatas(sql, score, scorelog, info, Math.max(0, Math.min(2, lnmode)));
	}

	private SongData[] querySongDatas(String sql, String score, String scorelog, String info, Integer lnmode) {
		return querySongDatas(sql, score, scorelog, info, lnmode, null, null, null, null);
	}

	@Override public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources, Map<String, String> rules, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, rules, null, null);
	}

	@Override public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources, Map<String, String> rules,
			Map<String, Integer> modes, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, rules, modes, null);
	}

	@Override public SongData[] getSongDatasForScoring(String sql, List<ScoringSource> sources,
			java.util.function.Function<SongData, ScoringRuleAssignment> resolver, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) return SongData.EMPTY;
		return querySongDatas(sql, sources.get(0).score(), sources.get(0).scorelog(), info,
				Math.max(0, Math.min(2, lnmode)), sources, null, null, resolver);
	}

	private SongData[] querySongDatas(String sql, String score, String scorelog, String info, Integer lnmode,
			List<ScoringSource> sources, Map<String, String> rules, Map<String, Integer> modes,
			java.util.function.Function<SongData, ScoringRuleAssignment> resolver) {
		try (Connection connection = qr.getDataSource().getConnection(); Statement stmt = connection.createStatement()) {
			// Execute all ATTACH DATABASE statements while autoCommit == true (SQLite forbids ATTACH inside a tx).
			stmt.execute("ATTACH DATABASE '" + score.replace("'", "''") + "' as scoredb");
			stmt.execute("ATTACH DATABASE '" + scorelog.replace("'", "''") + "' as scorelogdb");
			if (sources != null) {
				for (int i = 1; i < sources.size(); i++) {
					var source = sources.get(i);
					stmt.execute("ATTACH DATABASE '" + source.score().replace("'", "''") + "' AS rule_score" + i);
					stmt.execute("ATTACH DATABASE '" + source.scorelog().replace("'", "''") + "' AS rule_log" + i);
				}
			}
			if (reviewpath != null && reviewpath.length() > 0) {
				stmt.execute("ATTACH DATABASE '" + reviewpath + "' as reviewdb");
			}
			if (info != null) {
				stmt.execute("ATTACH DATABASE '" + info + "' as infodb");
			}

			// Execute all CREATE TEMP DDL before starting any transaction.
			if (sources != null) {
				stmt.execute("CREATE TEMP TABLE IF NOT EXISTS primary_rules (sha256 TEXT PRIMARY KEY, rule TEXT NOT NULL, mode INTEGER)");
				String modeCondition = "COALESCE(r.mode, CASE WHEN EXISTS (SELECT 1 FROM main.song c WHERE c.sha256 = s.sha256 AND (c.feature & "
						+ SongData.FEATURE_UNDEFINEDLN + ") != 0) THEN " + lnmode + " ELSE 0 END)";
				var scores = new ArrayList<String>();
				var logs = new ArrayList<String>();
				for (int i = 0; i < sources.size(); i++) {
					var source = sources.get(i);
					String scoreSchema = i == 0 ? "scoredb" : "rule_score" + i;
					String logSchema = i == 0 ? "scorelogdb" : "rule_log" + i;
					String filter = " JOIN primary_rules r ON r.sha256 = s.sha256 AND r.rule = '" + source.rule().replace("'", "''")
							+ "' WHERE s.mode = " + modeCondition;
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
				for (String table : new String[]{"score", "scorelog"}) {
					String schema = table.equals("score") ? "scoredb" : "scorelogdb";
					stmt.execute("CREATE TEMP VIEW " + table + " AS SELECT s.* FROM " + schema + "." + table
							+ " s WHERE s.mode = CASE WHEN EXISTS (SELECT 1 FROM main.song c WHERE c.sha256 = s.sha256 AND (c.feature & "
							+ SongData.FEATURE_UNDEFINEDLN + ") != 0) THEN " + lnmode + " ELSE 0 END");
				}
			}

			final String songSource = getReviewedSongSource();
			final String finalSql;
			if (info != null) {
				finalSql = "SELECT DISTINCT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist,path,folder,stagefile,banner,backbmp,parent,song.level AS level,difficulty,"
						+ "maxbpm,minbpm,song.mode AS mode, judge, feature, content, song.date AS date, favorite, song.notes AS notes, adddate, preview, length, charthash"
						+ " FROM " + songSource + " AS song INNER JOIN (information LEFT OUTER JOIN (score LEFT OUTER JOIN scorelog ON score.sha256 = scorelog.sha256) ON information.sha256 = score.sha256) "
						+ "ON song.sha256 = information.sha256 WHERE " + sql;
			} else {
				finalSql = "SELECT DISTINCT md5, song.sha256 AS sha256, title, subtitle, genre, artist, subartist,path,folder,stagefile,banner,backbmp,parent,song.level AS level,difficulty,"
						+ "maxbpm,minbpm,song.mode AS mode, judge, feature, content, song.date AS date, favorite, song.notes AS notes, adddate, preview, length, charthash"
						+ " FROM " + songSource + " AS song LEFT OUTER JOIN (score LEFT OUTER JOIN scorelog ON score.sha256 = scorelog.sha256) ON song.sha256 = score.sha256 WHERE " + sql;
			}

			final List<SongData> m;
			if (sources != null && resolver != null) {
				// Keep candidate selection, primary_rules population, and final SELECT in one DEFERRED snapshot
				// so concurrent score commits cannot produce a torn view between candidate selection and final query.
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
						m = songhandler.handle(rs);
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
					m = songhandler.handle(rs);
				}
			}
			return toSongDataArray(m);
		} catch (Throwable e) {
			e.printStackTrace();
		}

		return SongData.EMPTY;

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
		try (ResultSet rs = stmt.executeQuery(
				"SELECT * FROM main.song WHERE sha256 IN (" + union + ") GROUP BY sha256")) {
			return toSongDataArray(songhandler.handle(rs));
		}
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
		try (var insert = connection.prepareStatement("INSERT INTO primary_rules VALUES (?, ?, ?)")) {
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
				if (++pending >= PRIMARY_RULES_BATCH_SIZE) {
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
			if (t instanceof SQLException sqle) {
				throw sqle;
			}
			if (t instanceof RuntimeException re) {
				throw re;
			}
			if (t instanceof Error err) {
				throw err;
			}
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

	public SongData[] getSongDatasByText(String text) {
		try {
			List<SongData> m = qr.query(
					"SELECT * FROM song WHERE rtrim(title||' '||subtitle||' '||artist||' '||subartist||' '||genre) LIKE ?"
							+ " GROUP BY sha256",songhandler, "%" + text + "%");
			return toSongDataArray(m);
		} catch (Exception e) {
			bms.player.beatoraja.input.text.TextInputDiagnostics.failure("search-db-failure", 0, e);
			Logger.getGlobal().severe("song.db更新時の例外:" + e.getMessage());
		}

		return SongData.EMPTY;
	}

	@Override public SongData[] getAllSongDatas() {
		try { return toSongDataArray(qr.query("SELECT * FROM song GROUP BY sha256", songhandler)); }
		catch (SQLException e) { throw new IllegalStateException("Could not read scoring query chart metadata", e); }
	}
	
	/**
	 * 楽曲を取得する
	 * 
	 * @param key
	 *            属性
	 * @param value
	 *            属性値
	 * @return 検索結果
	 */
	public FolderData[] getFolderDatas(String key, String value) {
		try {
			final List<FolderData> m = qr.query("SELECT * FROM folder WHERE " + key + " = ?", folderhandler, value);
			return m.toArray(new FolderData[m.size()]);
		} catch (Exception e) {
			Logger.getGlobal().severe("song.db更新時の例外:" + e.getMessage());
		}

		return FolderData.EMPTY;
	}

	@Override
	public long getSongMetadataRevision() {
		return songMetadataRevision.get();
	}

	/**
	 * 楽曲を更新する
	 * 
	 * @param songs 更新する楽曲
	 */
	public void setSongDatas(SongData[] songs) {
		if (reviewdb != null) {
			reviewdb.setSongReviews(songs);
			songReviewCacheLoaded = false;
		}
		try (Connection conn = qr.getDataSource().getConnection()){
			conn.setAutoCommit(false);

			for (SongData sd : songs) {
				this.insert(qr, conn, "song", sd);
			}
			conn.commit();
			conn.close();
		} catch (Exception e) {
			Logger.getGlobal().severe("song.db更新時の例外:" + e.getMessage());
		} finally {
			checkpointWal();
			songMetadataRevision.incrementAndGet();
		}
	}

	public void setSongReviews(SongData[] songs) {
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
	public bms.player.beatoraja.ir.IRReviewState getIRReview(String account, String sha256, int lnmode) {
		return reviewdb != null ? reviewdb.getIRReview(account, sha256, lnmode) : null;
	}

	@Override
	public void setIRReview(String account, bms.player.beatoraja.ir.IRReviewState state) {
		if (reviewdb != null) {
			reviewdb.setIRReview(account, state);
			songMetadataRevision.incrementAndGet();
		}
	}

	@Override
	public SongReview getSongReview(String sha256) {
		return reviewdb != null ? reviewdb.getSongReview(sha256) : null;
	}

	@Override
	public boolean setSongReviewLevel(SongData song, double level) {
		if (reviewdb == null || song == null || !reviewdb.setLevelReview(song.getSha256(), level)) {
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

	/**
	 * データベースを更新する
	 * 
	 * @param path
	 *            LR2のルートパス
	 */
	public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, SongInformationAccessor info) {
		updateSongDatas(new SongUpdateTask(path, bmsroot,
				updateAll ? SongUpdateTask.newRebuildTime() : SongUpdateTask.DIFFERENTIAL, () -> false), info);
	}

	@Override
	public boolean updateSongDatas(SongUpdateTask task, SongInformationAccessor info) {
		final String path = task.path();
		final String[] bmsroot = task.bmsroot();
		boolean updated = false;
		try {
			if (bmsroot == null || bmsroot.length == 0) {
				Logger.getGlobal().warning("楽曲ルートフォルダが登録されていません");
				return false;
			}
			Logger.getGlobal().info("songdata.db updater : " + songUpdaterType);
			updated = true;
			if (songUpdaterType == SongUpdaterType.LEGACY && !scanSongArchives) {
				// 性能比較用。進捗と書き込みの保留には対応しない。 / For comparison only: no progress, no held writes.
				new LegacySongDatabaseUpdater(task.isRebuild(), bmsroot, info)
						.updateSongDatas(path == null ? Stream.of(bmsroot).map(p -> Paths.get(p)) : Stream.of(Paths.get(path)));
				return true;
			}
			return new BatchedSongDatabaseUpdater(task, info).updateSongDatas();
		} finally {
			if (updated) {
				checkpointWal();
				songMetadataRevision.incrementAndGet();
			}
			task.phase(SongUpdateTask.Phase.ENDED);
		}
	}

	/**
	 * song database更新用クラス。
	 *
	 * 読み取りと譜面の解析は書き込みトランザクションの外で行い、結果を {@link SongDatabaseUpdaterProperty} に溜めて、
	 * 短いトランザクションに分けて書く。更新中も選曲側は読み書きでき、プレイ中は書き込みだけを後回しにできる。
	 * フォルダの行は中の譜面より後に書くので、どこで中断しても次の差分更新で続きが行われる。
	 *
	 * Reads and decodes outside any write transaction, queues the results and writes them in short transactions, so
	 * the select screen stays usable and writes can be held during play. A folder row is written after its charts, so
	 * an update interrupted anywhere is completed by the next differential update.
	 * 
	 * @author exch
	 */
	class BatchedSongDatabaseUpdater {

		private final SongUpdateTask task;
		private final String[] bmsroot;

		private final SongInformationAccessor info;

		public BatchedSongDatabaseUpdater(SongUpdateTask task, SongInformationAccessor info) {
			this.task = task;
			this.bmsroot = Stream.of(task.bmsroot()).map(root -> normalize(Paths.get(root)).toString())
					.distinct().toArray(String[]::new);
			this.info = info;
		}

		/** データベースに登録する表記に揃える。"." は絶対パスにする。 / The spelling stored in the database; "." becomes absolute. */
		private static Path normalize(Path path) {
			final Path normalized = path.normalize();
			return normalized.toString().isEmpty() ? normalized.toAbsolutePath() : normalized;
		}

		/**
		 * データベースを更新する
		 * 
		 * @return 最後まで更新したかどうか
		 */
		public boolean updateSongDatas() {
			final List<Path> paths = task.path() == null ? Stream.of(bmsroot).map(p -> Paths.get(p)).toList()
					: List.of(normalize(Paths.get(task.path())));
			long time = System.currentTimeMillis();
			boolean completed = false;
			try (Connection conn = ds.getConnection();
					SongDatabaseUpdaterProperty property = new SongDatabaseUpdaterProperty(task, conn, info)) {
				// 楽曲のタグ,FAVORITEの保持
				if (reviewdb != null) {
					for (Map.Entry<String, SongReview> entry : getSongReviews().entrySet()) {
						SongReview review = entry.getValue();
						if (review.getTag() != null && review.getTag().length() > 0) {
							property.tags.put(entry.getKey(), review.getTag());
						}
					}
				} else {
					for (SongData record : qr.query(conn, "SELECT sha256, tag, favorite FROM song", songhandler)) {
						if (record.getTag() != null && record.getTag().length() > 0) {
							property.tags.put(record.getSha256(), record.getTag());
						}
						if (record.getFavorite() > 0) {
							property.favorites.put(record.getSha256(), record.getFavorite());
						}
					}
				}
				// 全更新でも先に消さない。更新中も選曲でき、登録し直さなかった行は最後に消す。
				// A rebuild does not empty the tables first: songs stay selectable, and rows not rewritten are removed at the end.
				if (!task.isRebuild()) {
					deleteOutsideRoots(property);
				}

				try {
					task.phase(SongUpdateTask.Phase.SCANNING);
					final RegisteredRows rows = RegisteredRows.load(conn, task.path() == null ? null : rowPrefix(paths.get(0)));
					property.rows = rows;
					final List<BMSFolder> folders = new ArrayList<>();
					int total = 0;
					for (Path p : paths) {
						try {
							if (scanSongArchives && songArchiveExtractMode == SongArchiveExtractMode.SONG_DIRECTORY) {
								migrateSongArchives(p, property);
							}
							BMSFolder folder = scan(p, rows);
							if (task.path() == null) {
								folder.registeredRoot(property, rows);
							}
							total += folder.countCharts();
							folders.add(folder);
						} catch (IOException e) {
							// 外付けドライブが外れている場合など。登録済みの行は残す。 / E.g. a disconnected drive; its rows are kept.
							Logger.getGlobal().severe("楽曲データベース更新時の例外:" + e.getMessage());
							property.keepPrefix(storedFolder(p));
						}
					}
					task.total(total);
					task.phase(SongUpdateTask.Phase.UPDATING);
					for (int i = 0; i < folders.size(); i++) {
						// 処理済みのツリーは手放す。 / Let go of processed trees.
						folders.set(i, null).process(property);
					}
					property.finishDecoding();
					if (task.path() != null && !folders.isEmpty()) {
						addMissingParents(paths.get(0), property);
					}
					property.flush();
					task.phase(SongUpdateTask.Phase.FINISHING);
					if (task.isRebuild()) {
						// 読めなかったフォルダの行は、なくなったとは限らないので残す。 / Rows of unreadable folders may still be valid.
						final String outdated = " WHERE adddate IS NOT ?" + notUnder(property.keptPrefixes);
						final List<Object> param = new ArrayList<>(List.of((int) property.updatetime));
						property.keptPrefixes.forEach(prefix -> param.addAll(List.of(prefix, prefix)));
						property.add(batch -> {
							batch.update("DELETE FROM folder" + outdated, param.toArray());
							batch.update("DELETE FROM song" + outdated, param.toArray());
						});
					}
					property.add(batch -> finishResourceUpdate(batch.conn));
					property.flush();
					completed = !property.failed;
				} catch (CancellationException e) {
					Logger.getGlobal().info("楽曲更新を中断しました");
					property.flushCancelled();
				}
			} catch (Exception e) {
				completed = false;
				Logger.getGlobal().severe("楽曲データベース更新時の例外:" + e.getMessage());
				e.printStackTrace();
			}

			long nowtime = System.currentTimeMillis();
			final int count = task.progress().updated();
			Logger.getGlobal().info((completed ? "楽曲更新完了" : "楽曲更新終了(未完了)") + " : Time - " + (nowtime - time)
					+ " 更新譜面数 - " + count + " 1曲あたりの時間 - " + (count > 0 ? (nowtime - time) / count : "不明"));
			return completed;
		}

		/**
		 * ルートディレクトリに含まれないフォルダの削除。登録時と同じ表記の、区切り文字までを含むルートで比べる。
		 * LIKE では "bms" が "bms2" にも一致し、表記が違うと登録済みの曲がすべて消える。
		 *
		 * Compares with the roots as stored, including the separator: with LIKE, "bms" also matches "bms2", and a root
		 * spelled differently from the stored paths would delete every song below it.
		 */
		private void deleteOutsideRoots(SongDatabaseUpdaterProperty property) {
			final List<String> prefixes = Stream.of(bmsroot).map(root -> storedFolder(Paths.get(root))).toList();
			final Object[] param = prefixes.stream().flatMap(prefix -> Stream.of(prefix, prefix)).toArray();
			final String outside = notUnder(prefixes);
			property.add(batch -> {
				batch.update("DELETE FROM folder WHERE path NOT LIKE 'LR2files%' AND path NOT LIKE '%.lr2folder'" + outside,
						param);
				batch.update("DELETE FROM song WHERE path IS NOT NULL" + outside, param);
			});
		}

		/** どの接頭辞でも始まらないという条件。1つにつき同じ値を2つ渡す。 / Matches paths under none of the prefixes; takes each prefix twice. */
		private static String notUnder(Collection<String> prefixes) {
			return " AND substr(path, 1, length(?)) <> ?".repeat(prefixes.size());
		}

		/** 1フォルダだけの更新で読む行の範囲。 / The rows an update of one folder needs. */
		private String rowPrefix(Path path) {
			final Path archive = SongArchives.archivePath(path);
			return archive != null && !SongArchives.isMultiSongPack(archive) ? storedPath(archive) + "!" : storedFolder(path);
		}

		/**
		 * 1フォルダだけの更新で、ルートまでの未登録の親フォルダを足す。ないと、選曲画面でルートからたどれない。
		 * 日付は入れず、次の全体の更新で登録し直す。
		 *
		 * Adds missing folders between an updated folder and its root; without them the select screen cannot reach it.
		 * They carry no date, so the next full update registers them properly.
		 */
		private void addMissingParents(Path path, SongDatabaseUpdaterProperty property) throws SQLException {
			for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
				final Path folderPath = parent;
				if (Stream.of(bmsroot).noneMatch(folderPath::startsWith)) {
					return;
				}
				if (qr.query(property.conn, "SELECT path FROM folder WHERE path = ?", folderhandler, storedFolder(folderPath)).isEmpty()) {
					final FolderData folder = new FolderData();
					folder.setTitle((folderPath.getFileName() != null ? folderPath.getFileName() : folderPath).toString());
					folder.setPath(storedFolder(folderPath));
					folder.setParent(parentCrc(folderPath, bmsroot));
					folder.setDate(-1);
					folder.setAdddate((int) property.updatetime);
					property.addFolder(folder);
				}
			}
		}

		private static final long RECENT_MILLIS = 2500;

		private long folderStamp(long modifiedMillis) {
			return modifiedMillis > 0 ? modifiedMillis * 2 + (scanSongArchives ? 1 : 0) : 0;
		}

		private long newFolderStamp(long modifiedMillis, long listedMillis) {
			return listedMillis - modifiedMillis >= RECENT_MILLIS ? folderStamp(modifiedMillis) : 0;
		}

		/** Windows は、FAT と exFAT のフォルダの日時を中の変更に合わせて更新しない。 / Windows does not update folder times on FAT and exFAT. */
		private boolean losesFolderTimes(Path path) {
			if (File.separatorChar != '\\') {
				return false;
			}
			try {
				return Files.getFileStore(path).type().toUpperCase(Locale.ROOT).contains("FAT");
			} catch (IOException | RuntimeException e) {
				return true;
			}
		}

		/** フォルダか、アーカイブ内を指すパスを探索する。 / Scans a folder, or the archive a virtual path points into. */
		private BMSFolder scan(Path start, RegisteredRows rows) throws IOException {
			// 全更新と、フォルダを指定した更新では、すべて調べる。 / Rebuilds and updates of one chosen folder list everything.
			final boolean useRows = !task.isRebuild() && task.path() == null
					&& !task.listsUnchangedFolders() && !losesFolderTimes(start);
			final Path archive = scanSongArchives ? SongArchives.archivePath(start) : null;
			if (archive != null && Files.isRegularFile(archive)) {
				final BMSFolder folder = scanArchive(archive, Files.getLastModifiedTime(archive).toMillis(), useRows, rows);
				if (folder == null || (!folder.containsChartFiles() && folder.dirs.isEmpty())) {
					throw new IOException("楽曲アーカイブに譜面がありません : " + archive);
				}
				task.addFound(folder.countCharts());
				return folder;
			}
			final BasicFileAttributes attributes = Files.readAttributes(start, BasicFileAttributes.class);
			if (!attributes.isDirectory() || SongArchives.isArchiveStorageDirectory(start)) {
				throw new IOException("楽曲フォルダを読み込めません : " + start);
			}
			return scanFolder(start, attributes, new ArrayDeque<>(), useRows, rows);
		}

		private BMSFolder scanArchive(Path file, long modifiedMillis, boolean useRows, RegisteredRows rows) throws IOException {
			if (SongArchives.isMultiSongPack(file)) {
				SongArchives.ArchiveContents contents = SongArchives.readContents(file);
				return createMultiSongPackFolder(file, bmsroot, modifiedMillis / 1000, contents);
			}
			if (useRows) {
				final BMSFolder registered = archiveFromRows(file, modifiedMillis, rows);
				if (registered != null) {
					return registered;
				}
			}
			final long listed = System.currentTimeMillis();
			SongArchives.ArchiveContents contents = SongArchives.readContents(file);
			BMSFolder archive = createArchiveFolder(file, bmsroot, modifiedMillis / 1000, contents.rootDirectory());
			archive.addArchiveFiles(file, contents);
			archive.stamp = newFolderStamp(modifiedMillis, listed);
			return archive;
		}

		private record ScanAncestor(Path path, Object key) {
		}

		private record ScanChild(Path path, BasicFileAttributes attributes) {
		}

		private BMSFolder scanFolder(Path dir, BasicFileAttributes attributes, Deque<ScanAncestor> ancestors,
				boolean useRows, RegisteredRows rows) throws IOException {
			task.checkCancelled();
			final List<ScanChild> children = new ArrayList<>();
			BMSFolder folder = useRows ? fromRows(dir, attributes.lastModifiedTime().toMillis(), children, rows) : null;
			if (folder == null) {
				checkLoop(dir, attributes, ancestors);
				children.clear();
				folder = listDirectory(dir, children, useRows, rows);
			}
			ancestors.push(new ScanAncestor(dir, attributes.fileKey()));
			try {
				for (ScanChild child : children) {
					try {
						folder.dirs.add(scanFolder(child.path, child.attributes, ancestors, useRows, rows));
					} catch (IOException e) {
						scanFailed(folder, child.path, e);
					}
				}
			} finally {
				ancestors.pop();
			}
			return folder;
		}

		private void checkLoop(Path dir, BasicFileAttributes attributes, Deque<ScanAncestor> ancestors) throws IOException {
			for (ScanAncestor ancestor : ancestors) {
				final Object key = attributes.fileKey();
				if (key != null && ancestor.key != null ? key.equals(ancestor.key) : Files.isSameFile(dir, ancestor.path)) {
					throw new FileSystemLoopException(dir.toString());
				}
			}
		}

		private void scanFailed(BMSFolder parent, Path path, IOException e) {
			Logger.getGlobal().warning("楽曲ファイル探索中の例外:" + path + " : " + e);
			if (!(e instanceof NoSuchFileException) && !(e instanceof FileSystemLoopException)) {
				parent.unreadable.add(storedPath(path));
				parent.unreadable.add(storedFolder(path));
			}
			parent.incomplete = true;
		}

		/** フォルダの中を1階層だけ列挙する。Windows では列挙で得た属性を使い回せる。 */
		private BMSFolder listDirectory(Path dir, List<ScanChild> children, boolean useRows, RegisteredRows rows) throws IOException {
			final long listed = System.currentTimeMillis();
			final BMSFolder[] result = new BMSFolder[1];
			final IOException[] unreadable = new IOException[1];
			Files.walkFileTree(dir, FOLLOW_LINKS, 1, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
					final long modified = attrs.lastModifiedTime().toMillis();
					result[0] = new BMSFolder(dir, bmsroot, modified / 1000);
					result[0].stamp = newFolderStamp(modified, listed);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					if (isHidden(file)) {
						return FileVisitResult.CONTINUE;
					}
					final BMSFolder folder = result[0];
					if (attrs.isDirectory()) {
						if (!SongArchives.isArchiveStorageDirectory(file)) {
							children.add(new ScanChild(file, attrs));
						}
					} else if (scanSongArchives && SongArchives.isSupportedArchive(file)) {
						addArchiveToFolder(folder, file, attrs, useRows, rows);
					} else {
						final int charts = folder.bmsfiles.size();
						folder.addFile(file, attrs.lastModifiedTime().toMillis() / 1000);
						task.addFound(folder.bmsfiles.size() - charts);
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException e) {
					if (result[0] == null) {
						unreadable[0] = e;
					} else {
						scanFailed(result[0], file, e);
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path directory, IOException e) {
					if (e != null) {
						Logger.getGlobal().warning("楽曲フォルダ探索中の例外:" + directory + " : " + e);
						result[0].partlyListed = true;
					}
					return FileVisitResult.CONTINUE;
				}
			});
			if (unreadable[0] != null) {
				throw unreadable[0];
			}
			if (result[0] == null) {
				throw new NoSuchFileException(dir.toString());
			}
			return result[0];
		}

		private void addArchiveToFolder(BMSFolder parent, Path file, BasicFileAttributes attrs,
				boolean useRows, RegisteredRows rows) {
			try {
				final BMSFolder archive = scanArchive(file, attrs.lastModifiedTime().toMillis(), useRows, rows);
				if (archive != null && (archive.containsChartFiles() || !archive.dirs.isEmpty())) {
					parent.dirs.add(archive);
					task.addFound(archive.countCharts());
					return;
				}
			} catch (IOException e) {
				Logger.getGlobal().warning("楽曲アーカイブ読み込み失敗:" + file + " : " + e.getMessage());
			}
			parent.incomplete = true;
		}

		/** 前に調べ終えたときから変わっていなければ、登録済みの行から作る。変わっていれば null。 */
		private BMSFolder fromRows(Path dir, long modifiedMillis, List<ScanChild> children, RegisteredRows rows) {
			final String prefix = storedFolder(dir);
			final RegisteredRows.Folder row = rows.folder(prefix);
			if (row == null || row.listed() == 0 || row.listed() != folderStamp(modifiedMillis)) {
				return null;
			}
			final BMSFolder folder = new BMSFolder(dir, bmsroot, modifiedMillis / 1000);
			folder.fromRows = true;
			folder.stamp = row.listed();
			final String crc = SongUtils.crc32(dir.toString(), bmsroot, root.toString());
			final List<BasicFileAttributes> archiveAttributes = new ArrayList<>();
			final List<Path> archiveFiles = new ArrayList<>();
			try {
				for (RegisteredRows.Chart chart : rows.charts(prefix)) {
					final Path file = dir.resolve(chart.path().substring(prefix.length()));
					final long time = Files.getLastModifiedTime(file).toMillis() / 1000;
					if (time != chart.date() || !crc.equals(chart.folder())) {
						return null;
					}
					folder.bmsfiles.add(new ChartFile(file, time));
				}
				if (folder.containsChartFiles()) {
					if (!rows.children(prefix).isEmpty()) {
						return null;
					}
				} else {
					for (RegisteredRows.Folder child : rows.children(prefix)) {
						final Path childPath = dir.resolve(child.path().substring(prefix.length()));
						final Path archive = scanSongArchives ? SongArchives.archivePath(childPath) : null;
						if (archive != null && SongArchives.isMultiSongPack(archive)) {
							return null;
						}
						final Path file = archive != null ? archive : childPath;
						final BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
						if (attrs.isDirectory() == (archive != null) || !crc.equals(child.parent())) {
							return null;
						}
						if (archive != null) {
							archiveFiles.add(file);
							archiveAttributes.add(attrs);
						} else {
							children.add(new ScanChild(childPath, attrs));
						}
					}
				}
			} catch (IOException | RuntimeException e) {
				return null;
			}
			task.addFound(folder.bmsfiles.size());
			for (int i = 0; i < archiveFiles.size(); i++) {
				addArchiveToFolder(folder, archiveFiles.get(i), archiveAttributes.get(i), true, rows);
			}
			return folder;
		}

		private BMSFolder archiveFromRows(Path file, long modifiedMillis, RegisteredRows rows) {
			final String key = storedPath(file) + "!";
			final RegisteredRows.Folder row = rows.archive(key);
			if (row == null || row.listed() == 0 || row.listed() != folderStamp(modifiedMillis)) {
				return null;
			}
			final BMSFolder archive = new BMSFolder(inArchive(file, key, row.path()), bmsroot, modifiedMillis / 1000,
					file.getFileName().toString());
			archive.fromRows = true;
			archive.stamp = row.listed();
			for (RegisteredRows.Chart chart : rows.charts(key)) {
				if (chart.date() != modifiedMillis / 1000) {
					return null;
				}
				archive.bmsfiles.add(new ChartFile(inArchive(file, key, chart.path()), chart.date()));
			}
			return archive.containsChartFiles() ? archive : null;
		}

		private Path inArchive(Path archive, String key, String stored) {
			return Path.of(archive + stored.substring(key.length() - 1));
		}

		private void migrateSongArchives(Path start, SongDatabaseUpdaterProperty property) throws IOException {
			List<Path> archives = new ArrayList<>();
			Files.walkFileTree(start, FOLLOW_LINKS, Integer.MAX_VALUE, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
					task.checkCancelled();
					if (!directory.equals(start) && isHidden(directory)) {
						return FileVisitResult.SKIP_SUBTREE;
					}
					return SongArchives.isArchiveStorageDirectory(directory) ? FileVisitResult.SKIP_SUBTREE
							: FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
					if (isHidden(file)) {
						return FileVisitResult.CONTINUE;
					}
					if (SongArchives.isSupportedArchive(file) && !SongArchives.isMultiSongPack(file)) {
						archives.add(file);
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException e) {
					// 続く探索で記録する。 / Logged by the scan that follows.
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, IOException e) {
					return FileVisitResult.CONTINUE;
				}
			});

			for (Path archive : archives) {
				// 展開は大量のファイルを書くので、プレイ中は行わない。 / Extraction writes many files; not during play.
				task.awaitWritable();
				try {
					Path normalizedArchive = archive.toAbsolutePath().normalize();
					Path destination = SongArchives.expandToSongDirectory(normalizedArchive);
					deleteArchiveRecords(property, normalizedArchive);
					Logger.getGlobal().info("楽曲アーカイブを展開しました : " + archive + " -> " + destination);
				} catch (IOException e) {
					Logger.getGlobal().warning("楽曲アーカイブ展開失敗:" + archive + " : " + e.getMessage());
				}
			}
		}

		private void deleteArchiveRecords(SongDatabaseUpdaterProperty property, Path archive) {
			String pathPrefix = escapeLike(archive.toString()) + "!%";
			property.add(batch -> {
				batch.update("DELETE FROM song WHERE path LIKE ? ESCAPE '\\'", pathPrefix);
				batch.update("DELETE FROM folder WHERE path LIKE ? ESCAPE '\\'", pathPrefix);
			});
		}

		private String escapeLike(String value) {
			return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
		}

		private BMSFolder createArchiveFolder(Path archive, String[] bmsroot, long lastModifiedTime, String rootDirectory) {
			return new BMSFolder(SongArchives.virtualRoot(archive, rootDirectory), bmsroot, lastModifiedTime,
					archive.getFileName().toString());
		}

		private BMSFolder createMultiSongPackFolder(Path pack, String[] bmsroot, long lastModifiedTime,
				SongArchives.ArchiveContents contents) {
			Set<String> sharedPackEntries = new HashSet<>(Math.max(16, contents.entries().size() * 2));
			for (String entry : contents.entries()) {
				if (!isHiddenEntry(entry)) {
					sharedPackEntries.add(entry.toLowerCase(Locale.ROOT));
				}
			}

			BMSFolder packRoot = new BMSFolder(SongArchives.virtualRoot(pack), bmsroot, lastModifiedTime,
					pack.getFileName().toString(), sharedPackEntries);
			Map<String, BMSFolder> byRelDir = new LinkedHashMap<>();
			byRelDir.put("", packRoot);

			for (String entry : contents.entries()) {
				if (isHiddenEntry(entry)) {
					continue;
				}
				int lastSlash = entry.lastIndexOf('/');
				String relDir = lastSlash >= 0 ? entry.substring(0, lastSlash) : "";
				String filename = lastSlash >= 0 ? entry.substring(lastSlash + 1) : entry;
				String lowerFilename = filename.toLowerCase(Locale.ROOT);
				boolean isTxt = lowerFilename.endsWith(".txt");
				boolean isPreview = packRoot.isPreviewFile(lowerFilename);
				boolean isChart = SongArchives.isChartEntry(entry, true);
				if (!isTxt && !isPreview && !isChart) {
					continue;
				}
				BMSFolder target = ensurePackSubfolder(pack, bmsroot, lastModifiedTime, relDir, byRelDir, sharedPackEntries);
				if (isTxt) {
					target.txt = true;
				}
				if (target.previewpath == null && isPreview) {
					target.previewpath = filename;
				}
				if (isChart) {
					target.bmsfiles.add(new ChartFile(SongArchives.virtualPath(pack, entry), lastModifiedTime));
				}
			}

			return pruneEmptyPackFolders(packRoot) ? packRoot : null;
		}

		private BMSFolder ensurePackSubfolder(Path pack, String[] bmsroot, long lastModifiedTime, String relDir,
				Map<String, BMSFolder> byRelDir, Set<String> sharedPackEntries) {
			BMSFolder existing = byRelDir.get(relDir);
			if (existing != null) {
				return existing;
			}
			int slash = relDir.lastIndexOf('/');
			String parentRel = slash >= 0 ? relDir.substring(0, slash) : "";
			String dirTitle = slash >= 0 ? relDir.substring(slash + 1) : relDir;
			BMSFolder parent = ensurePackSubfolder(pack, bmsroot, lastModifiedTime, parentRel, byRelDir, sharedPackEntries);
			BMSFolder created = new BMSFolder(SongArchives.virtualDirectory(pack, relDir), bmsroot, lastModifiedTime,
					dirTitle, sharedPackEntries);
			parent.dirs.add(created);
			byRelDir.put(relDir, created);
			return created;
		}

		private boolean pruneEmptyPackFolders(BMSFolder folder) {
			folder.dirs.removeIf(child -> !pruneEmptyPackFolders(child));
			return !folder.bmsfiles.isEmpty() || !folder.dirs.isEmpty();
		}

	}
	
	/**
	 * Pre-batch updater retained for performance comparison. It intentionally preserves
	 * the former directory traversal and parallel execution model.
	 */
	class LegacySongDatabaseUpdater {

		private final boolean updateAll;
		private final String[] bmsroot;
		private final SongInformationAccessor info;

		LegacySongDatabaseUpdater(boolean updateAll, String[] bmsroot, SongInformationAccessor info) {
			this.updateAll = updateAll;
			this.bmsroot = bmsroot;
			this.info = info;
		}

		public void updateSongDatas(Stream<Path> paths) {
			long time = System.currentTimeMillis();
			LegacyUpdaterProperty property = new LegacyUpdaterProperty(
					Calendar.getInstance().getTimeInMillis() / 1000, info);
			if (info != null) {
				info.startUpdate();
			}
			try (Connection conn = ds.getConnection()) {
				property.conn = conn;
				conn.setAutoCommit(false);
				loadReviews(property);
				deleteOutdatedRecords(conn, updateAll, bmsroot);

				paths.parallel().forEach(path -> {
					try {
						new LegacyBMSFolder(path).processDirectory(property);
					} catch (IOException | SQLException | IllegalArgumentException | ReflectiveOperationException | IntrospectionException e) {
						Logger.getGlobal().severe("楽曲データベース更新時の例外:" + e.getMessage());
					}
				});
				finishResourceUpdate(conn);
				conn.commit();
			} catch (Exception e) {
				Logger.getGlobal().severe("楽曲データベース更新時の例外:" + e.getMessage());
				e.printStackTrace();
			} finally {
				if (info != null) {
					info.endUpdate();
				}
			}

			long nowtime = System.currentTimeMillis();
			Logger.getGlobal().info("楽曲更新完了(legacy) : Time - " + (nowtime - time) + " 1曲あたりの時間 - "
					+ (property.count.get() > 0 ? (nowtime - time) / property.count.get() : "不明"));
		}

		private final class LegacyBMSFolder {
			private final Path path;
			private boolean updateFolder = true;
			private boolean txt;
			private final List<Path> bmsfiles = new ArrayList<>();
			private final FolderLookup[] sharedLookup = new FolderLookup[1];
			private final List<LegacyBMSFolder> dirs = new ArrayList<>();
			private String previewpath;

			private LegacyBMSFolder(Path path) {
				this.path = path;
			}

			private void processDirectory(LegacyUpdaterProperty property)
					throws IOException, SQLException, ReflectiveOperationException, IntrospectionException {
				List<SongData> records = qr.query(property.conn, "SELECT path, date, preview, content FROM song WHERE folder = ?",
						songhandler, SongUtils.crc32(path.toString(), bmsroot, root.toString()));
				List<FolderData> folders = qr.query(property.conn, "SELECT path,date FROM folder WHERE parent = ?",
						folderhandler, SongUtils.crc32(path.toString(), bmsroot, root.toString()));
				try (DirectoryStream<Path> paths = Files.newDirectoryStream(path)) {
					for (Path child : paths) {
						if (isHidden(child)) {
							continue;
						}
						if (Files.isDirectory(child)) {
							if (!SongArchives.isArchiveStorageDirectory(child)) {
								dirs.add(new LegacyBMSFolder(child));
							}
							continue;
						}
						String filename = child.getFileName().toString().toLowerCase(Locale.ROOT);
						if (!txt && filename.endsWith(".txt")) {
							txt = true;
						}
						if (previewpath == null && (filename.startsWith("preview") || filename.startsWith("_preview")) && (filename.endsWith(".wav")
								|| filename.endsWith(".ogg") || filename.endsWith(".mp3") || filename.endsWith(".flac"))) {
							previewpath = child.getFileName().toString();
						}
						if (filename.endsWith(".bms") || filename.endsWith(".bme") || filename.endsWith(".bml")
								|| filename.endsWith(".pms") || filename.endsWith(".bmson")) {
							bmsfiles.add(child);
						}
					}
				}

				boolean containsBMS = !bmsfiles.isEmpty();
				property.count.addAndGet(processBMSFolder(records, property));
				updateChildFolders(folders);

				if (!containsBMS) {
					dirs.parallelStream().forEach(folder -> {
						try {
							folder.processDirectory(property);
						} catch (IOException | SQLException | IllegalArgumentException | ReflectiveOperationException | IntrospectionException e) {
							Logger.getGlobal().severe("楽曲データベース更新時の例外:" + e.getMessage());
						}
					});
				}

				if (updateFolder) {
					Path parentPath = path.getParent() != null ? path.getParent() : path.toAbsolutePath().getParent();
					FolderData folder = new FolderData();
					folder.setTitle(path.getFileName().toString());
					folder.setPath(relativePath(path) + File.separatorChar);
					folder.setParent(SongUtils.crc32(parentPath.toString(), bmsroot, root.toString()));
					folder.setDate((int) (Files.getLastModifiedTime(path).toMillis() / 1000));
					folder.setAdddate((int) property.updatetime);
					SQLiteSongDatabaseAccessor.this.insert(qr, property.conn, "folder", folder);
				}
				folders.parallelStream().filter(Objects::nonNull).forEach(folder -> {
					try {
						qr.update(property.conn, "DELETE FROM folder WHERE path LIKE ?", folder.getPath() + "%");
						qr.update(property.conn, "DELETE FROM song WHERE path LIKE ?", folder.getPath() + "%");
					} catch (SQLException e) {
						Logger.getGlobal().severe("ディレクトリ内に存在しないフォルダレコード削除の例外:" + e.getMessage());
					}
				});
			}

			private void updateChildFolders(List<FolderData> folders) {
				for (LegacyBMSFolder child : dirs) {
					String childPath = relativePath(child.path) + File.separatorChar;
					for (int index = 0; index < folders.size(); index++) {
						FolderData record = folders.get(index);
						if (record == null || !record.getPath().equals(childPath)) {
							continue;
						}
						folders.set(index, null);
						try {
							child.updateFolder = record.getDate() != Files.getLastModifiedTime(child.path).toMillis() / 1000;
						} catch (IOException e) {
							throw new IllegalStateException(e);
						}
						break;
					}
				}
			}

			private int processBMSFolder(List<SongData> records, LegacyUpdaterProperty property) {
				int count = 0;
				BMSDecoder bmsdecoder = null;
				BMSONDecoder bmsondecoder = null;
				for (Path chartPath : bmsfiles) {
					long lastModifiedTime = getLastModifiedTime(chartPath);
					String pathname = relativePath(chartPath);
					SongData record = removeRecord(records, pathname);
					if (record != null && record.getDate() == lastModifiedTime) {
						updatePreview(record, chartPath, pathname, property);
						continue;
					}

					BMSModel model;
					try {
						if (pathname.toLowerCase(Locale.ROOT).endsWith(".bmson")) {
							if (bmsondecoder == null) {
								bmsondecoder = new BMSONDecoder(BMSModel.LNTYPE_LONGNOTE);
							}
							model = bmsondecoder.decode(chartPath);
						} else {
							if (bmsdecoder == null) {
								bmsdecoder = new BMSDecoder(BMSModel.LNTYPE_LONGNOTE);
							}
							model = bmsdecoder.decode(chartPath);
						}
					} catch (Exception | LinkageError e) {
						Logger.getGlobal().severe("Error while decoding chart at path: " + pathname + e.getMessage());
						continue;
					}
					if (model == null) {
						continue;
					}

					SongData song;
					try {
						song = new SongData(model, txt, false);
					} catch (RuntimeException e) {
						Logger.getGlobal().warning("Error while reading chart metadata at " + pathname + ": " + e.getMessage());
						continue;
					}
					if (song.getNotes() == 0 && model.getWavList().length == 0) {
						deleteSong(pathname, property);
						continue;
					}
					updateSong(song, model, chartPath, pathname, lastModifiedTime,
							record != null ? record.getContent() : -1, property);
					count++;
				}
				for (SongData record : records) {
					if (record != null) {
						deleteSong(record.getPath(), property);
					}
				}
				return count;
			}

			private SongData removeRecord(List<SongData> records, String pathname) {
				for (int index = 0; index < records.size(); index++) {
					SongData record = records.get(index);
					if (record != null && record.getPath().equals(pathname)) {
						records.set(index, null);
						return record;
					}
				}
				return null;
			}

			private void updatePreview(SongData record, Path chartPath, String pathname, LegacyUpdaterProperty property) {
				String oldPreview = record.getPreview() == null ? "" : record.getPreview();
				String newPreview = resolvePreview(chartPath, oldPreview);
				if (!oldPreview.equals(newPreview)) {
					try {
						qr.update(property.conn, "UPDATE song SET preview=? WHERE path=?", newPreview, pathname);
					} catch (SQLException e) {
						Logger.getGlobal().warning("Error while updating preview at " + pathname + ": " + e.getMessage());
					}
				}
			}

			private void updateSong(SongData song, BMSModel model, Path chartPath, String pathname, long lastModifiedTime,
					int previousContent, LegacyUpdaterProperty property) {
				assignDifficulty(song);
				song.setPreview(resolvePreview(chartPath, song.getPreview()));
				for (SongDatabaseAccessorPlugin plugin : plugins) {
					plugin.update(model, song);
				}
				song.setTag(property.tags.getOrDefault(song.getSha256(), ""));
				song.setPath(pathname);
				song.setFolder(SongUtils.crc32(chartPath.getParent().toString(), bmsroot, root.toString()));
				song.setParent(SongUtils.crc32(chartPath.getParent().getParent().toString(), bmsroot, root.toString()));
				song.setDate((int) lastModifiedTime);
				song.setFavorite(property.favorites.getOrDefault(song.getSha256(), 0));
				song.setAdddate((int) property.updatetime);
				final ResourceCheck check = checkResources(model, chartPath, sharedLookup, pathname);
				if (check != null) {
					song.setContent(check.applyContent(song.getContent()));
					try {
						property.writeResource(pathname, check, previousContent);
					} catch (SQLException e) {
						Logger.getGlobal().warning("リソースチェック結果の書き込み失敗 : " + pathname + " : " + e.getMessage());
					}
				}
				try {
					SQLiteSongDatabaseAccessor.this.insert(qr, property.conn, "song", song);
				} catch (SQLException e) {
					e.printStackTrace();
				}
				if (property.info != null) {
					property.info.update(model);
				}
			}

			private void assignDifficulty(SongData song) {
				if (song.getDifficulty() != 0) {
					return;
				}
				String fullTitle = (song.getTitle() + song.getSubtitle()).toLowerCase(Locale.ROOT);
				String diffName = song.getSubtitle().toLowerCase(Locale.ROOT);
				if (diffName.contains("beginner")) song.setDifficulty(1);
				else if (diffName.contains("normal")) song.setDifficulty(2);
				else if (diffName.contains("hyper")) song.setDifficulty(3);
				else if (diffName.contains("another")) song.setDifficulty(4);
				else if (diffName.contains("insane") || diffName.contains("leggendaria")) song.setDifficulty(5);
				else if (fullTitle.contains("beginner")) song.setDifficulty(1);
				else if (fullTitle.contains("normal")) song.setDifficulty(2);
				else if (fullTitle.contains("hyper")) song.setDifficulty(3);
				else if (fullTitle.contains("another")) song.setDifficulty(4);
				else if (fullTitle.contains("insane") || fullTitle.contains("leggendaria")) song.setDifficulty(5);
				else if (song.getNotes() < 250) song.setDifficulty(1);
				else if (song.getNotes() < 600) song.setDifficulty(2);
				else if (song.getNotes() < 1000) song.setDifficulty(3);
				else if (song.getNotes() < 2000) song.setDifficulty(4);
				else song.setDifficulty(5);
			}

			private void deleteSong(String pathname, LegacyUpdaterProperty property) {
				try {
					qr.update(property.conn, "DELETE FROM song WHERE path = ?", pathname);
				} catch (SQLException e) {
					e.printStackTrace();
				}
			}

			private long getLastModifiedTime(Path path) {
				try {
					return Files.getLastModifiedTime(path).toMillis() / 1000;
				} catch (IOException e) {
					return -1;
				}
			}

			private String resolvePreview(Path chartPath, String preview) {
				if (preview == null || preview.isEmpty()) {
					return previewpath != null ? previewpath : "";
				}
				if (Files.isRegularFile(chartPath.getParent().resolve(preview))) {
					return preview;
				}
				int separator = Math.max(preview.lastIndexOf('/'), preview.lastIndexOf('\\'));
				int extension = preview.lastIndexOf('.');
				if (extension <= separator) {
					return preview;
				}
				String baseName = preview.substring(0, extension);
				for (String fallbackExtension : List.of(".ogg", ".mp3", ".flac")) {
					String fallback = baseName + fallbackExtension;
					if (Files.isRegularFile(chartPath.getParent().resolve(fallback))) {
						return fallback;
					}
				}
				return preview;
			}

			private String relativePath(Path path) {
				return path.startsWith(root) ? root.relativize(path).toString() : path.toString();
			}
		}

		private void loadReviews(LegacyUpdaterProperty property) throws SQLException {
			if (reviewdb != null) {
				for (Map.Entry<String, SongReview> entry : getSongReviews().entrySet()) {
					SongReview review = entry.getValue();
					if (review.getTag() != null && !review.getTag().isEmpty()) {
						property.tags.put(entry.getKey(), review.getTag());
					}
				}
				return;
			}
			for (SongData record : qr.query(property.conn, "SELECT sha256, tag, favorite FROM song", songhandler)) {
				if (record.getTag() != null && !record.getTag().isEmpty()) {
					property.tags.put(record.getSha256(), record.getTag());
				}
				if (record.getFavorite() > 0) {
					property.favorites.put(record.getSha256(), record.getFavorite());
				}
			}
		}

		private void deleteOutdatedRecords(Connection conn, boolean updateAll, String[] roots) throws SQLException {
			if (updateAll) {
				qr.update(conn, "DELETE FROM folder");
				qr.update(conn, "DELETE FROM song");
				qr.update(conn, "DELETE FROM song_resource");
				return;
			}
			StringBuilder sql = new StringBuilder();
			Object[] params = new Object[roots.length];
			for (int index = 0; index < roots.length; index++) {
				sql.append("path NOT LIKE ?");
				params[index] = roots[index] + "%";
				if (index < roots.length - 1) {
					sql.append(" AND ");
				}
			}
			qr.update(conn, "DELETE FROM folder WHERE path NOT LIKE 'LR2files%' AND path NOT LIKE '%.lr2folder' AND " + sql, params);
			qr.update(conn, "DELETE FROM song WHERE " + sql, params);
		}
	}

	/** リンク先のフォルダも読む。 / Linked folders are read too. */
	private static final Set<FileVisitOption> FOLLOW_LINKS = EnumSet.of(FileVisitOption.FOLLOW_LINKS);

	/** データベースに登録するパス / The path as stored in the database. */
	private String storedPath(Path path) {
		return (path.startsWith(root) ? root.relativize(path) : path).toString();
	}

	/** フォルダの登録パス。区切り文字で終わる。 / A folder's path as stored, ending with a separator. */
	private String storedFolder(Path path) {
		final String stored = storedPath(path);
		return stored.endsWith(File.separator) ? stored : stored + File.separatorChar;
	}

	/** 親フォルダのCRC。ドライブ直下など、親がないフォルダは最上位に置く。 / CRC of the parent; a folder without one, such as a drive, is at the top. */
	private String parentCrc(Path path, String[] bmsroot) {
		final Path parent = path.getParent() != null ? path.getParent() : path.toAbsolutePath().getParent();
		return parent != null ? SongUtils.crc32(parent.toString(), bmsroot, root.toString()) : SongUtils.ROOT_CRC;
	}

	/**
	 * prefix のフォルダの直下かどうか。CRC32 は別のフォルダと一致することがあり、複数のルートの親は同じ値になるので、パスでも確かめる。
	 *
	 * Whether a stored path is directly in a folder. Different folders can share a CRC32, and the parents of all roots do.
	 */
	private static boolean isDirectChild(String path, String prefix) {
		if (path == null || !path.startsWith(prefix)) {
			return false;
		}
		final int separator = path.indexOf(File.separatorChar, prefix.length());
		return separator < 0 || separator == path.length() - 1;
	}

	private class BMSFolder {
		
		public final Path path;
		public boolean updateFolder = true;
		/** 読めなかった直下のファイルとフォルダの登録パス。なくなったとは限らないので行を消さない。 / Stored paths of unreadable children; their rows are kept. */
		private final Set<String> unreadable = new HashSet<>();
		/** 登録されないものがあり、登録済みの行だけでは次に何が変わったか分からない。 */
		private boolean incomplete;
		/** 中を列挙せず、登録済みの行から作った。 */
		private boolean fromRows;
		/** 調べ終えた印。0 なら次の差分更新でも列挙する。 */
		private long stamp;
		/** 登録済みの印 */
		private long registeredStamp;
		/** 途中で失敗した。フォルダの行を書かず、次の更新でやり直す。 */
		private boolean broken;
		/** 一覧の途中で失敗した。何がなくなったか分からないので行を消さない。 / Listing failed midway, so nothing is known to be gone. */
		private boolean partlyListed;
		private boolean txt = false;
		private final List<ChartFile> bmsfiles = new ArrayList<ChartFile>();
		private final List<BMSFolder> dirs = new ArrayList<BMSFolder>();
		private final Set<String> archiveEntries;
		private String previewpath = null;
		private final String[] bmsroot;
		private final long lastModifiedTime;
		private final String title;

		public BMSFolder(Path path, String[] bmsroot) {
			this(path, bmsroot, -1);
		}

		public BMSFolder(Path path, String[] bmsroot, long lastModifiedTime) {
			this(path, bmsroot, lastModifiedTime, (path.getFileName() != null ? path.getFileName() : path).toString());
		}

		private BMSFolder(Path path, String[] bmsroot, long lastModifiedTime, String title) {
			this(path, bmsroot, lastModifiedTime, title, new HashSet<>());
		}

		private BMSFolder(Path path, String[] bmsroot, long lastModifiedTime, String title, Set<String> archiveEntries) {
			this.path = path;
			this.bmsroot = bmsroot;
			this.lastModifiedTime = lastModifiedTime;
			this.title = title;
			this.archiveEntries = archiveEntries;
		}

		private void addFile(Path file, long lastModifiedTime) {
			if (isHidden(file)) {
				return;
			}
			final String s = file.getFileName().toString().toLowerCase(Locale.ROOT);
			if (!txt && s.endsWith(".txt")) {
				txt = true;
			}
			if (previewpath == null && isPreviewFile(s)) {
				previewpath = file.getFileName().toString();
			}
			if (isChartFile(s)) {
				bmsfiles.add(new ChartFile(file, lastModifiedTime));
			}
		}

		private void addArchiveFiles(Path archive, SongArchives.ArchiveContents contents) {
			for (String entry : contents.entries()) {
				if (isHiddenEntry(entry)) {
					continue;
				}
				if (contents.rootDirectory() != null && !entry.startsWith(contents.rootDirectory() + "/")) {
					continue;
				}
				String filename = Path.of(entry).getFileName().toString().toLowerCase(Locale.ROOT);
				if (!txt && filename.endsWith(".txt")) {
					txt = true;
				}
				archiveEntries.add(entry.toLowerCase(Locale.ROOT));
				if (previewpath == null && isPreviewFile(filename)) {
					previewpath = Path.of(entry).getFileName().toString();
				}
				if (SongArchives.isChartEntry(entry)) {
					bmsfiles.add(new ChartFile(SongArchives.virtualPath(archive, entry, contents.rootDirectory()), lastModifiedTime));
				}
			}
		}

		private boolean containsChartFiles() {
			return !bmsfiles.isEmpty();
		}
		
		/** 確認の対象になる譜面数。譜面のあるフォルダより下は対象外（.bmsz マルチパックは階層内も含む）。 / Charts to check; nothing below a normal folder with charts is. */
		private int countCharts() {
			Path archive = SongArchives.archivePath(path);
			if (archive != null && SongArchives.isMultiSongPack(archive)) {
				return bmsfiles.size() + dirs.stream().mapToInt(BMSFolder::countCharts).sum();
			}
			return containsChartFiles() ? bmsfiles.size() : dirs.stream().mapToInt(BMSFolder::countCharts).sum();
		}

		private record DecodedSong(UpdateTarget target, BMSModel model, SongData song, boolean playable,
				ResourceCheck check, SongInformation information) {}

		private record Recheck(UpdateTarget target, ResourceCheck check) {}

		private record ChartWork(List<Future<DecodedSong>> songs, List<Future<Recheck>> rechecks,
				List<UpdateTarget> storedRechecks, List<RegisteredRows.Chart> removed, FolderLookup[] sharedLookup) {}

		private interface Step {
			void run() throws SQLException;
		}

		/** ルートの登録済みの行と比べる。変更のないルートの行は書き直さない。 */
		private void registeredRoot(SongDatabaseUpdaterProperty property, RegisteredRows rows) {
			final RegisteredRows.Folder row = rows.folder(storedFolder(path));
			if (row != null) {
				registered(row, property);
				updateFolder |= !parentCrc(path, bmsroot).equals(row.parent());
			}
		}

		private void registered(RegisteredRows.Folder row, SongDatabaseUpdaterProperty property) {
			registeredStamp = row.listed();
			updateFolder = row.date() != getLastModifiedTime() || !property.isCurrent(row.adddate());
		}

		/** 1つのフォルダの失敗で更新全体を止めない。 / A failure in one folder does not stop the update. */
		private void process(SongDatabaseUpdaterProperty property) {
			if (!property.processed.add(path)) {
				// 別のルートの中にあるルート。 / A root inside another root.
				property.task.addProcessed(countCharts());
				return;
			}
			try {
				processDirectory(property);
			} catch (CancellationException e) {
				throw e;
			} catch (RuntimeException e) {
				failed(property, e);
			}
		}

		private void failed(SongDatabaseUpdaterProperty property, Exception e) {
			Logger.getGlobal().log(java.util.logging.Level.SEVERE, "楽曲データベース更新時の例外:" + path, e);
			broken = true;
			property.failed = true;
			property.keepPrefix(storedFolder(path));
		}

		private void defer(SongDatabaseUpdaterProperty property, List<? extends Future<?>> decoding, Step step) {
			property.defer(decoding, () -> {
				if (broken) {
					return;
				}
				try {
					step.run();
				} catch (CancellationException e) {
					throw e;
				} catch (SQLException | RuntimeException e) {
					failed(property, e);
				}
			});
		}

		private void processDirectory(SongDatabaseUpdaterProperty property) {
			property.task.checkCancelled();
			final String prefix = storedFolder(path);
			unreadable.forEach(property::keepPrefix);
			if (partlyListed) {
				property.keepPrefix(prefix);
			}
			final Path archive = SongArchives.archivePath(path);
			final boolean isMultiSongPack = archive != null && SongArchives.isMultiSongPack(archive);
			final String crc = SongUtils.crc32(path.toString(), bmsroot, root.toString());
			final List<RegisteredRows.Chart> records = archive != null && !isMultiSongPack
					? property.rows.takeCharts(storedPath(archive) + "!")
					: property.rows.takeCharts(prefix).stream().filter(record -> crc.equals(record.folder())).toList();
			final Map<String, RegisteredRows.Folder> folders = new LinkedHashMap<>();
			for (RegisteredRows.Folder folder : property.rows.takeChildren(prefix)) {
				if (crc.equals(folder.parent())) {
					folders.put(folder.path(), folder);
				}
			}

			final ChartWork work = startCharts(records, property);
			final List<Future<?>> decoding = new ArrayList<>(work.songs());
			decoding.addAll(work.rechecks());
			defer(property, decoding, () -> {
				property.task.addUpdated(finishCharts(work, property));
				property.task.addProcessed(bmsfiles.size());
			});

			for (BMSFolder dir : dirs) {
				final RegisteredRows.Folder record = folders.remove(storedFolder(dir.path));
				if (record != null) {
					dir.registered(record, property);
				}
			}
			if (!containsChartFiles() || isMultiSongPack) {
				dirs.forEach(dir -> dir.process(property));
			}
			defer(property, List.of(), () -> finishFolder(folders.values(), isMultiSongPack, property));
		}

		private void finishFolder(Collection<RegisteredRows.Folder> missing, boolean isMultiSongPack,
				SongDatabaseUpdaterProperty property) {
			final String prefix = storedFolder(path);
			// folderテーブルの更新
			if (updateFolder) {
				FolderData folder = new FolderData();
				folder.setTitle(title);
				folder.setPath(prefix);
				folder.setParent(parentCrc(path, bmsroot));
				folder.setDate((int) getLastModifiedTime());
				folder.setAdddate((int) property.updatetime);
				
				property.addFolder(folder);
			}
			// ディレクトリ内に存在しないフォルダレコードを削除
			if (!partlyListed) {
				for (RegisteredRows.Folder folder : missing) {
					if (unreadable.contains(folder.path())) {
						continue;
					}
					property.add(batch -> {
						batch.deletePrefix("folder", folder.path());
						batch.deletePrefix("song", folder.path());
					});
				}
			}
			stampFolder(prefix, isMultiSongPack, property);
			try {
				property.flushIfFull();
			} catch (SQLException e) {
				// 溜めたまま次の機会に書く。最後まで書けなければ更新の失敗になる。 / Stays queued for the next flush; the last one reports failure.
				Logger.getGlobal().warning("楽曲データベースの書き込みを後で再試行します : " + e.getMessage());
			}
		}

		private void stampFolder(String prefix, boolean isMultiSongPack, SongDatabaseUpdaterProperty property) {
			final long wanted = incomplete || partlyListed || !unreadable.isEmpty() || isMultiSongPack ? 0 : stamp;
			final long current = updateFolder ? 0 : registeredStamp;
			if (wanted == current && (wanted == 0 || fromRows)) {
				return;
			}
			if (wanted == 0) {
				property.add(batch -> batch.update("UPDATE folder SET listed = NULL WHERE path = ?", prefix));
				return;
			}
			final Path archive = SongArchives.archivePath(path);
			if (archive != null) {
				final String charts = storedPath(archive) + "!";
				property.add(batch -> batch.update("UPDATE folder SET listed = CASE WHEN "
						+ "(SELECT COUNT(*) FROM song WHERE path >= ? AND path < ?) = ? THEN ? END WHERE path = ?",
						charts, RegisteredRows.afterPrefix(charts), bmsfiles.size(), wanted, prefix));
				return;
			}
			final int folders = containsChartFiles() ? 0 : dirs.size();
			final String crc = SongUtils.crc32(path.toString(), bmsroot, root.toString());
			property.add(batch -> batch.update("UPDATE folder SET listed = CASE WHEN "
					+ "(SELECT COUNT(*) FROM song WHERE folder = ?) = ? AND "
					+ "(SELECT COUNT(*) FROM folder WHERE parent = ?) = ? THEN ? END WHERE path = ?",
					crc, bmsfiles.size(), crc, folders, wanted, prefix));
		}

		private ChartWork startCharts(List<RegisteredRows.Chart> rows, SongDatabaseUpdaterProperty property) {
			final FolderLookup[] sharedLookup = new FolderLookup[1];
			final List<UpdateTarget> targets = new ArrayList<>();
			// Unchanged charts whose resources must be checked again.
			final List<UpdateTarget> fullRechecks = new ArrayList<>();
			final List<UpdateTarget> storedRechecks = new ArrayList<>();
			final Map<String, RegisteredRows.Chart> records = new LinkedHashMap<>();
			rows.forEach(record -> records.put(record.path(), record));
			final Map<Path, String> parents = new HashMap<>();
			for (ChartFile chart : bmsfiles) {
				final Path chartPath = chart.path();
				final String pathname = storedPath(chartPath);
				final RegisteredRows.Chart record = records.remove(pathname);
				final UpdateTarget target = new UpdateTarget(chartPath, pathname, chart.lastModifiedTime(),
						record != null ? record.content() : -1);
				if (record == null || record.date() != chart.lastModifiedTime() || !property.isCurrent(record.adddate())) {
					targets.add(target);
					continue;
				}
				if (property.task.isRebuild()) {
					// Already rewritten before this rebuild was interrupted.
				} else if (updateFolder) {
					// Files were added, removed or renamed in this folder.
					fullRechecks.add(target);
				} else if ((record.content() & (SongData.CONTENT_MISSING_RESOURCE
						| SongData.CONTENT_MISSING_IMAGE)) != 0) {
					// Missing files may have been added to a subfolder.
					storedRechecks.add(target);
				}

				// ルートの追加や削除で、最上位に表示するフォルダが変わる。 / Adding or removing roots changes what is at the top level.
				final String parent = parents.computeIfAbsent(chartPath.getParent(), folder -> parentCrc(folder, bmsroot));
				if (!parent.equals(record.parent())) {
					property.add(batch -> batch.update("UPDATE song SET parent=? WHERE path=?", parent, pathname));
				}

				final String oldpp = record.preview() == null ? "" : record.preview();
				if (!fromRows || mayHaveChanged(oldpp)) {
					final String newpp = resolvePreview(chartPath, oldpp);
					if (!oldpp.equals(newpp)) {
						property.add(batch -> batch.update("UPDATE song SET preview=? WHERE path=?", newpp, pathname));
					}
				}
			}

			final List<Future<DecodedSong>> songs = new ArrayList<>(targets.size());
			for (UpdateTarget target : targets) {
				songs.add(property.decode(() -> decodeSong(target, sharedLookup, property)));
			}
			final List<Future<Recheck>> rechecks = new ArrayList<>(fullRechecks.size());
			for (UpdateTarget target : fullRechecks) {
				rechecks.add(property.decode(() -> recheck(target, sharedLookup)));
			}
			return new ChartWork(songs, rechecks, storedRechecks, List.copyOf(records.values()), sharedLookup);
		}

		private boolean mayHaveChanged(String preview) {
			return !SongArchives.isVirtualPath(path) && (preview.indexOf('/') >= 0 || preview.indexOf('\\') >= 0);
		}

		private DecodedSong decodeSong(UpdateTarget target, FolderLookup[] sharedLookup, SongDatabaseUpdaterProperty property) {
			final BMSModel model = decode(target.path(), target.pathname());
			if (model == null) {
				return null;
			}
			try {
				final SongData song = new SongData(model, txt, false);
				return new DecodedSong(target, plugins.isEmpty() ? null : model, song,
						song.getNotes() != 0 || model.getWavList().length != 0,
						checkResources(model, target.path(), sharedLookup, target.pathname()),
						property.createInformation(model));
			} catch (RuntimeException e) {
				Logger.getGlobal().warning("Error while reading chart metadata at " + target.pathname() + ": " + e.getMessage());
				return null;
			}
		}

		private int finishCharts(ChartWork work, SongDatabaseUpdaterProperty property) {
			int count = 0;
			for (Future<DecodedSong> result : work.songs()) {
				final DecodedSong decoded = property.await(result);
				if (decoded == null) {
					continue;
				}
				if (!decoded.playable()) {
					property.deleteSong(decoded.target().pathname());
					continue;
				}
				register(decoded, property);
				count++;
			}
			// ディレクトリ内のファイルに存在しないレコードを削除
			for (RegisteredRows.Chart record : work.removed()) {
				if (!partlyListed && !unreadable.contains(record.path())) {
					property.deleteSong(record.path());
				}
			}
			recheckResources(work, property);
			return count;
		}

		private void register(DecodedSong decoded, SongDatabaseUpdaterProperty property) {
			final SongData sd = decoded.song();
			if (sd.getDifficulty() == 0) {
				sd.setDifficulty(guessDifficulty(sd));
			}
			sd.setPreview(resolvePreview(decoded.target().path(), sd.getPreview()));
			final String tag = property.tags.get(sd.getSha256());
			final Integer favorite = property.favorites.get(sd.getSha256());

			for (SongDatabaseAccessorPlugin plugin : plugins) {
				plugin.update(decoded.model(), sd);
			}

			sd.setTag(tag != null ? tag : "");
			sd.setPath(decoded.target().pathname());
			sd.setFolder(SongUtils.crc32(decoded.target().path().getParent().toString(), bmsroot, root.toString()));
			sd.setParent(parentCrc(decoded.target().path().getParent(), bmsroot));
			sd.setDate((int) decoded.target().lastModifiedTime());
			sd.setFavorite(favorite != null ? favorite.intValue() : 0);
			sd.setAdddate((int) property.updatetime);
			final ResourceCheck check = decoded.check();
			if (check != null) {
				sd.setContent(check.applyContent(sd.getContent()));
				property.writeResource(decoded.target().pathname(), check, decoded.target().previousContent());
			}
			property.addSong(sd, decoded.information());
		}

		private static int guessDifficulty(SongData song) {
			for (String name : List.of(song.getSubtitle(), song.getTitle() + song.getSubtitle())) {
				final String lower = name.toLowerCase(Locale.ROOT);
				if (lower.contains("beginner")) {
					return 1;
				} else if (lower.contains("normal")) {
					return 2;
				} else if (lower.contains("hyper")) {
					return 3;
				} else if (lower.contains("another")) {
					return 4;
				} else if (lower.contains("insane") || lower.contains("leggendaria")) {
					return 5;
				}
			}
			final int notes = song.getNotes();
			return notes < 250 ? 1 : notes < 600 ? 2 : notes < 1000 ? 3 : notes < 2000 ? 4 : 5;
		}

		private void recheckResources(ChartWork work, SongDatabaseUpdaterProperty property) {
			final List<Future<Recheck>> rechecks = new ArrayList<>(work.rechecks());
			for (UpdateTarget target : work.storedRechecks()) {
				try {
					final ResourceCheck stored = getResourceCheck(qr, property.conn, target.pathname());
					if (stored == null) {
						rechecks.add(property.decode(() -> recheck(target, work.sharedLookup())));
						continue;
					}
					final ResourceCheck check = stored.recheck(resourceLookup(target.path(), work.sharedLookup()));
					property.updateResource(target.pathname(), check, target.previousContent());
				} catch (SQLException | IOException | RuntimeException e) {
					Logger.getGlobal().warning("リソース再チェック失敗 : " + target.pathname() + " : " + e.getMessage());
				}
			}
			for (Future<Recheck> future : rechecks) {
				final Recheck result = property.await(future);
				if (result != null && result.check() != null) {
					property.updateResource(result.target().pathname(), result.check(), result.target().previousContent());
				}
			}
		}

		private Recheck recheck(UpdateTarget target, FolderLookup[] sharedLookup) {
			final BMSModel model = decode(target.path(), target.pathname());
			return model == null ? null
					: new Recheck(target, checkResources(model, target.path(), sharedLookup, target.pathname()));
		}

		private BMSModel decode(Path path, String pathname) {
			return decodeChart(path, pathname);
		}

		private long getLastModifiedTime() {
			if (lastModifiedTime >= 0) {
				return lastModifiedTime;
			}
			try {
				return Files.getLastModifiedTime(path).toMillis() / 1000;
			} catch (IOException e) {
				return -1;
			}
		}

		private String resolvePreview(Path chartPath, String preview) {
			if (preview == null || preview.isEmpty()) {
				return previewpath != null ? previewpath : "";
			}
			if (previewExists(chartPath, preview)) {
				return preview;
			}

			int separator = Math.max(preview.lastIndexOf('/'), preview.lastIndexOf('\\'));
			int extension = preview.lastIndexOf('.');
			if (extension <= separator) {
				return preview;
			}
			String baseName = preview.substring(0, extension);
			for (String fallbackExtension : List.of(".ogg", ".mp3", ".flac")) {
				String fallback = baseName + fallbackExtension;
				if (previewExists(chartPath, fallback)) {
					return fallback;
				}
			}
			return preview;
		}

		private boolean previewExists(Path chartPath, String preview) {
			try {
				Path candidate = chartPath.getParent().resolve(preview).normalize();
				String archiveEntry = SongArchives.entryName(candidate);
				return archiveEntry != null ? archiveEntries.contains(archiveEntry.toLowerCase(Locale.ROOT))
						: Files.isRegularFile(candidate);
			} catch (InvalidPathException e) {
				return false;
			}
		}

		private boolean isPreviewFile(String filename) {
			return (filename.startsWith("preview") || filename.startsWith("_preview")) && (filename.endsWith(".wav")
					|| filename.endsWith(".ogg")
					|| filename.endsWith(".mp3")
					|| filename.endsWith(".flac"));
		}

		private boolean isChartFile(String filename) {
			return filename.endsWith(".bms")
					|| filename.endsWith(".bme")
					|| filename.endsWith(".bml")
					|| filename.endsWith(".pms")
					|| filename.endsWith(".bmson");
		}
	}

	private record ChartFile(Path path, long lastModifiedTime) {}
	
	/** 溜めておく書き込み1件。溜めた順に実行する。 / One queued write; run in the order queued. */
	private interface Write {
		void run(WriteBatch batch) throws SQLException;
	}

	/** 1つの書き込みトランザクション。 / One write transaction. */
	private static final class WriteBatch implements AutoCloseable {
		private final Connection conn;
		private final SongInformationAccessor info;
		private final QueryRunner runner = new QueryRunner();
		private PreparedStatement folderInsertStatement;
		private PreparedStatement songInsertStatement;

		WriteBatch(Connection conn, SongInformationAccessor info) {
			this.conn = conn;
			this.info = info;
		}

		void update(String sql, Object... params) throws SQLException {
			runner.update(conn, sql, params);
		}

		/** path が prefix で始まる行を消す。LIKE と違い、_ や % や大文字小文字で別のフォルダを巻き込まず、索引も使える。 / Exact, indexed prefix match, unlike LIKE. */
		void deletePrefix(String table, String prefix) throws SQLException {
			update("DELETE FROM " + table + " WHERE path >= ? AND path < ?", prefix, RegisteredRows.afterPrefix(prefix));
		}

		void insertFolder(Object[] row) throws SQLException {
			if (folderInsertStatement == null) {
				folderInsertStatement = conn.prepareStatement("INSERT OR REPLACE INTO folder "
						+ "(title,subtitle,command,path,banner,parent,type,date,adddate,max) "
						+ "VALUES(?,?,?,?,?,?,?,?,?,?)");
			}
			insert(folderInsertStatement, row);
		}

		void insertSong(Object[] row) throws SQLException {
			if (songInsertStatement == null) {
				songInsertStatement = conn.prepareStatement("INSERT OR REPLACE INTO song "
						+ "(md5,sha256,title,subtitle,genre,artist,subartist,tag,path,folder,stagefile,banner,backbmp,preview,parent,"
						+ "level,difficulty,maxbpm,minbpm,length,mode,judge,feature,content,date,favorite,adddate,notes,charthash) "
						+ "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
			}
			insert(songInsertStatement, row);
		}

		private static void insert(PreparedStatement statement, Object[] row) throws SQLException {
			for (int i = 0; i < row.length; i++) {
				statement.setObject(i + 1, row[i]);
			}
			statement.executeUpdate();
		}

		@Override
		public void close() throws SQLException {
			try (PreparedStatement folder = folderInsertStatement; PreparedStatement song = songInsertStatement) {
				// closes both
			}
		}
	}

	/** 更新1回分の状態と、まだ書いていない変更。更新スレッドだけが使う。 / State and unwritten changes of one update; used by the updating thread only. */
	final class SongDatabaseUpdaterProperty implements AutoCloseable {
		/** 1トランザクションの件数。短く保ち、プレイ開始や選曲側の操作を待たせない。 / Writes per transaction, kept short. */
		private static final int BATCH_SIZE = 500;
		/** 書き込み保留中に溜める件数の上限。達したら解析も止めて待つ。 / Writes kept in memory while held; decoding stops beyond this. */
		private static final int HELD_LIMIT = 10000;
		private static final int BUSY_RETRIES = 10;
		/** 解析待ちにする譜面とフォルダの数。書き込みの間も解析が止まらないだけ先に進める。 */
		private static final int DECODE_AHEAD = 256;

		private record Deferred(List<? extends Future<?>> decoding, Runnable step) {
			boolean ready() {
				return decoding.stream().allMatch(Future::isDone);
			}

			int size() {
				return decoding.size() + 1;
			}
		}

		private final SongUpdateTask task;
		private final Map<String, String> tags = new HashMap<String, String>();
		private final Map<String, Integer> favorites = new HashMap<String, Integer>();
		private final SongInformationAccessor info;
		private final long updatetime;
		/** 読み取り専用。書き込みは {@link #add} で溜める。 / For reading only; queue writes with {@link #add}. */
		private final Connection conn;
		private final ArrayDeque<Write> writes = new ArrayDeque<>();
		private ExecutorService decoders;
		private final Object heldDecoding = new Object();
		private volatile boolean closed;
		private final ArrayDeque<Deferred> deferred = new ArrayDeque<>();
		private int deferredSize;
		/** 更新を始めた時の行 / the rows when the update began */
		RegisteredRows rows;
		/** 処理したフォルダ / folders already processed */
		private final Set<Path> processed = new HashSet<>();
		/** 確認できなかったフォルダ。全更新でも下の行を消さない。 / Folders that could not be checked; a rebuild keeps their rows. */
		private final Set<String> keptPrefixes = new LinkedHashSet<>();
		private boolean failed;

		SongDatabaseUpdaterProperty(SongUpdateTask task, Connection conn, SongInformationAccessor info) {
			this.task = task;
			this.conn = conn;
			this.info = info;
			this.updatetime = task.isRebuild() ? task.rebuildTime() : System.currentTimeMillis() / 1000;
		}

		private void keepPrefix(String prefix) {
			keptPrefixes.add(prefix);
		}

		/** 全更新ではこの更新で登録し直した行だけが最新。 / In a rebuild only rows it has rewritten are current. */
		private boolean isCurrent(int adddate) {
			return !task.isRebuild() || adddate == (int) updatetime;
		}

		<R> Future<R> decode(Supplier<R> decoder) {
			if (decoders == null) {
				final AtomicInteger number = new AtomicInteger();
				decoders = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 1), job -> {
					final Thread thread = new Thread(job, "song-update-" + number.getAndIncrement());
					thread.setDaemon(true);
					thread.setPriority(Thread.MIN_PRIORITY);
					return thread;
				});
			}
			return decoders.submit(() -> {
				if (isEnded()) {
					return null;
				}
				if (task.isWriteHeld()) {
					synchronized (heldDecoding) {
						return isEnded() ? null : decoder.get();
					}
				}
				return decoder.get();
			});
		}

		private boolean isEnded() {
			return closed || task.isCancelled();
		}

		<R> R await(Future<R> future) {
			final R result;
			try {
				result = future.get();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				task.cancel();
				throw new CancellationException("song update interrupted");
			} catch (ExecutionException e) {
				if (e.getCause() instanceof Error error) {
					throw error;
				}
				throw e.getCause() instanceof RuntimeException exception ? exception : new IllegalStateException(e.getCause());
			}
			// 中断時の結果は欠けているので使わない。 / Results are incomplete once cancelled.
			task.checkCancelled();
			return result;
		}

		void defer(List<? extends Future<?>> decoding, Runnable step) {
			final Deferred added = new Deferred(decoding, step);
			deferred.add(added);
			deferredSize += added.size();
			while (!deferred.isEmpty() && (deferredSize > DECODE_AHEAD || deferred.peek().ready())) {
				finishFirst();
			}
		}

		void finishDecoding() {
			while (!deferred.isEmpty()) {
				finishFirst();
			}
		}

		private void finishFirst() {
			final Deferred first = deferred.poll();
			deferredSize -= first.size();
			first.step.run();
		}

		private SongInformation createInformation(BMSModel model) {
			if (info == null) {
				return null;
			}
			try {
				return new SongInformation(model);
			} catch (RuntimeException e) {
				Logger.getGlobal().warning("楽曲情報の更新をスキップしました : " + model.getPath() + " : " + e.getMessage());
				return null;
			}
		}

		private void add(Write write) {
			writes.add(write);
		}

		private void addFolder(FolderData folder) {
			final Object[] row = { folder.getTitle(), folder.getSubtitle(), folder.getCommand(), folder.getPath(),
					folder.getBanner(), folder.getParent(), folder.getType(), folder.getDate(), folder.getAdddate(),
					folder.getMax() };
			add(batch -> batch.insertFolder(row));
		}

		/** 譜面モデルを抱えないよう、行の値だけを溜める。 / Keeps only the row values, not the chart model. */
		private void addSong(SongData song, SongInformation information) {
			final Object[] row = { song.getMd5(), song.getSha256(), song.getTitle(), song.getSubtitle(), song.getGenre(),
					song.getArtist(), song.getSubartist(), song.getTag(), song.getPath(), song.getFolder(),
					song.getStagefile(), song.getBanner(), song.getBackbmp(), song.getPreview(), song.getParent(),
					song.getLevel(), song.getDifficulty(), song.getMaxbpm(), song.getMinbpm(), song.getLength(),
					song.getMode(), song.getJudge(), song.getFeature(), song.getContent(), song.getDate(),
					song.getFavorite(), song.getAdddate(), song.getNotes(), song.getCharthash() };
			add(batch -> {
				if (information != null) {
					batch.info.update(information);
				}
				batch.insertSong(row);
			});
		}

		private void deleteSong(String path) {
			add(batch -> batch.update("DELETE FROM song WHERE path = ?", path));
		}

		/**
		 * Writes the details row of a freshly checked chart. Rows of charts that
		 * had no missing files before are absent, so complete results only delete
		 * when something was recorded.
		 */
		private void writeResource(String path, ResourceCheck check, int previousContent) {
			final boolean hadRow = previousContent >= 0 && (previousContent
					& (SongData.CONTENT_MISSING_RESOURCE | SongData.CONTENT_MISSING_IMAGE)) != 0;
			if (!check.isComplete() || hadRow) {
				add(batch -> writeResourceCheck(batch.runner, batch.conn, path, check, updatetime));
			}
		}

		/** Stores a recheck of an unchanged chart: details row and content flags. */
		private void updateResource(String path, ResourceCheck check, int previousContent) {
			writeResource(path, check, previousContent);
			final int bits = check.applyContent(0);
			if (previousContent < 0 || (previousContent & RESOURCE_CONTENT_MASK) != bits) {
				add(batch -> batch.update("UPDATE song SET content = (content & ?) | ? WHERE path = ?",
						~RESOURCE_CONTENT_MASK, bits, path));
			}
		}

		private void flushIfFull() throws SQLException {
			if (writes.size() >= (task.isWriteHeld() ? HELD_LIMIT : BATCH_SIZE)) {
				flush();
			}
		}

		/** 溜めた変更をすべて書く。保留中なら待つ。 / Writes everything queued, waiting while writes are held. */
		private void flush() throws SQLException {
			while (!writes.isEmpty()) {
				task.awaitWritable();
				writeBatch();
			}
		}

		/** 中断時、書き込める状態なら解析済みの分を残す。 / On cancellation, keeps what was decoded if writing is allowed. */
		private void flushCancelled() throws SQLException {
			while (!writes.isEmpty() && !task.isWriteHeld()) {
				writeBatch();
			}
		}

		private void writeBatch() throws SQLException {
			final List<Write> batch = writes.stream().limit(BATCH_SIZE).toList();
			for (int retry = 0;; retry++) {
				try {
					writeBatch(batch);
					break;
				} catch (SQLException e) {
					if (!isBusy(e) || retry >= BUSY_RETRIES) {
						throw e;
					}
					// 他の接続が書き込み中。確定していないので、同じ分をやり直す。 / Another writer holds the database; nothing was committed.
					Logger.getGlobal().info("楽曲データベースが使用中のため再試行します : " + e.getMessage());
				}
			}
			for (int i = 0; i < batch.size(); i++) {
				writes.removeFirst();
			}
		}

		private void writeBatch(List<Write> batch) throws SQLException {
			// 楽曲情報を先に確定する。逆順で中断すると、譜面が登録済みとみなされて情報が作られない。
			// Information is committed first: otherwise an interruption would leave registered charts without it.
			final boolean informationOpen = info != null && info.startUpdate();
			try (Connection connection = ds.getConnection(); WriteBatch target = new WriteBatch(connection, info)) {
				connection.setAutoCommit(false);
				for (Write write : batch) {
					try {
						write.run(target);
					} catch (SQLException e) {
						if (isBusy(e)) {
							throw e;
						}
						// 1件の不正な値で更新全体を止めない。 / One bad row does not stop the update.
						Logger.getGlobal().warning("楽曲データベース書き込み失敗 : " + e.getMessage());
					}
				}
				if (informationOpen) {
					info.endUpdate();
				}
				connection.commit();
			} finally {
				if (informationOpen) {
					info.endUpdate();
				}
			}
		}

		private static boolean isBusy(SQLException e) {
			final int code = e.getErrorCode() & 0xff;
			return code == org.sqlite.SQLiteErrorCode.SQLITE_BUSY.code || code == org.sqlite.SQLiteErrorCode.SQLITE_LOCKED.code;
		}

		@Override
		public void close() {
			closed = true;
			if (decoders != null) {
				// 割り込むと読み込み中の譜面が失敗として記録される。待っている分は closed を見てすぐ終わる。
				decoders.shutdown();
			}
		}
	}

	/** {@link LegacySongDatabaseUpdater} の状態。 / State of {@link LegacySongDatabaseUpdater}. */
	private static final class LegacyUpdaterProperty {
		private final Map<String, String> tags = new HashMap<>();
		private final Map<String, Integer> favorites = new HashMap<>();
		private final SongInformationAccessor info;
		private final long updatetime;
		private final AtomicInteger count = new AtomicInteger();
		private final QueryRunner resourceRunner = new QueryRunner();
		private Connection conn;

		LegacyUpdaterProperty(long updatetime, SongInformationAccessor info) {
			this.updatetime = updatetime;
			this.info = info;
		}

		private void writeResource(String path, ResourceCheck check, int previousContent) throws SQLException {
			final boolean hadRow = previousContent >= 0 && (previousContent
					& (SongData.CONTENT_MISSING_RESOURCE | SongData.CONTENT_MISSING_IMAGE)) != 0;
			if (!check.isComplete() || hadRow) {
				writeResourceCheck(resourceRunner, conn, path, check, updatetime);
			}
		}
	}

	public static interface SongDatabaseAccessorPlugin {
		
		public void update(BMSModel model, SongData song);
	}
}
