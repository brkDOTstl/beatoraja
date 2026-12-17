package bms.player.beatoraja.song;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteOpenMode;

import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.song.archive.SongArchives;

/**
 * Strictly non-destructive, read-only importer that migrates legacy {@code songdata.db} and
 * optional {@code songinfo.db} into a new {@code songlib_v2.db} via collision-free temp staging
 * and atomic swap.
 *
 * <p>Safety invariants:
 * <ul>
 *   <li>Honors {@link PreviewGuard#blocks(String)} before touching the filesystem.</li>
 *   <li>Refuses to clobber an existing {@code targetSongLibV2Db} when {@code overwrite == false}.</li>
 *   <li>Fails closed if either legacy source DB has a non-empty {@code -wal} file (never misses
 *       uncheckpointed rows, never checkpoints source DBs, never creates {@code -shm} sidecars).</li>
 *   <li>Opens source DBs via {@code file:...?mode=ro&immutable=1} + {@code SQLiteConfig.setReadOnly(true)}
 *       so source files remain byte-for-byte untouched.</li>
 *   <li>Streams all tables in bounded batches ({@code <= 1,000} rows) into a unique temp file created
 *       with {@link Files#createTempFile} and removes all temp artifacts on any failure.</li>
 * </ul>
 */
public final class SongLibV2Importer {

	private static final boolean OS_IS_WINDOWS =
			System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

	private SongLibV2Importer() {
	}

	/** Explicit read-only CLI entry point; never mutates config_sys.json or source DBs. */
	public static void main(String[] args) {
		System.exit(runCli(args, System.out, System.err));
	}

	/**
	 * Executes the explicit CLI importer.
	 *
	 * @return {@code 0} on success or {@code --help}, {@code 1} on import failure, {@code 2} on invalid arguments
	 */
	public static int runCli(String[] args, PrintStream out, PrintStream err) {
		PrintStream stdout = out != null ? out : System.out;
		PrintStream stderr = err != null ? err : System.err;
		if (args == null || args.length == 0) {
			stderr.println("Missing required arguments.");
			printCliUsage(stderr);
			return 2;
		}
		Path songData = null;
		Path songInfo = null;
		Path output = null;
		List<String> roots = new ArrayList<>();
		boolean overwrite = false;

		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			if ("--help".equals(arg) || "-h".equals(arg)) {
				printCliUsage(stdout);
				return 0;
			} else if ("--overwrite".equals(arg)) {
				overwrite = true;
			} else if ("--songdata".equals(arg)) {
				if (++i >= args.length) {
					stderr.println("Missing value for --songdata");
					printCliUsage(stderr);
					return 2;
				}
				try {
					songData = Paths.get(args[i]);
				} catch (InvalidPathException e) {
					stderr.println("Invalid --songdata path: " + args[i]);
					return 2;
				}
			} else if ("--songinfo".equals(arg)) {
				if (++i >= args.length) {
					stderr.println("Missing value for --songinfo");
					printCliUsage(stderr);
					return 2;
				}
				try {
					songInfo = Paths.get(args[i]);
				} catch (InvalidPathException e) {
					stderr.println("Invalid --songinfo path: " + args[i]);
					return 2;
				}
			} else if ("--output".equals(arg)) {
				if (++i >= args.length) {
					stderr.println("Missing value for --output");
					printCliUsage(stderr);
					return 2;
				}
				try {
					output = Paths.get(args[i]);
				} catch (InvalidPathException e) {
					stderr.println("Invalid --output path: " + args[i]);
					return 2;
				}
			} else if ("--root".equals(arg)) {
				if (++i >= args.length) {
					stderr.println("Missing value for --root");
					printCliUsage(stderr);
					return 2;
				}
				roots.add(args[i]);
			} else {
				stderr.println("Unknown argument: " + arg);
				printCliUsage(stderr);
				return 2;
			}
		}

		if (songData == null || output == null) {
			stderr.println("Both --songdata and --output are required.");
			printCliUsage(stderr);
			return 2;
		}

		ImportReport report = importFromLegacy(songData, songInfo, output,
				roots.toArray(new String[0]), overwrite);
		if (report.success()) {
			stdout.println(report.message());
			return 0;
		}
		stderr.println(report.message());
		return 1;
	}

	private static void printCliUsage(PrintStream stream) {
		stream.println("Usage: SongLibV2Importer --songdata <path> [--songinfo <path>] --output <path> [--root <dir>]... [--overwrite] [--help]");
	}

	public record ImportReport(
			boolean success,
			boolean blockedByPreview,
			int foldersImported,
			int chartsImported,
			int locationsImported,
			int infoRowsMerged,
			int infoOrphansPruned,
			int resourceIssuesImported,
			String message) {

		static ImportReport failure(boolean blockedByPreview, String message) {
			return new ImportReport(false, blockedByPreview, 0, 0, 0, 0, 0, 0, message);
		}
	}

	public static ImportReport importFromLegacy(
			Path legacySongDataDb,
			Path legacySongInfoDb,
			Path targetSongLibV2Db,
			String[] bmsRoots) {
		return importFromLegacy(legacySongDataDb, legacySongInfoDb, targetSongLibV2Db, bmsRoots, false);
	}

	public static ImportReport importFromLegacy(
			Path legacySongDataDb,
			Path legacySongInfoDb,
			Path targetSongLibV2Db,
			String[] bmsRoots,
			boolean overwrite) {
		if (PreviewGuard.blocks("songdb write")) {
			return ImportReport.failure(true, "Import blocked during preview sandbox");
		}
		if (targetSongLibV2Db == null) {
			return ImportReport.failure(false, "Target songlib_v2.db path must not be null");
		}
		Path targetAbs = targetSongLibV2Db.toAbsolutePath().normalize();

		// Pre-flight target guards BEFORE opening source DBs or creating temp files.
		if (Files.isDirectory(targetAbs)) {
			return ImportReport.failure(false, "Target songlib_v2.db path is a directory: " + targetAbs);
		}
		if (aliasesSourceOrSidecar(targetAbs, legacySongDataDb)) {
			return ImportReport.failure(false,
					"Target songlib_v2.db (or its WAL/SHM sidecar) aliases source songdata.db: " + targetAbs);
		}
		if (aliasesSourceOrSidecar(targetAbs, legacySongInfoDb)) {
			return ImportReport.failure(false,
					"Target songlib_v2.db (or its WAL/SHM sidecar) aliases source songinfo.db: " + targetAbs);
		}
		if (PlayDataAccessor.hasNonEmptyWal(targetAbs)) {
			return ImportReport.failure(false,
					"Target songlib_v2.db has an active non-empty WAL file (" + targetAbs
							+ "-wal); close any process using it before importing.");
		}
		if (!overwrite && Files.exists(targetAbs)) {
			return ImportReport.failure(false,
					"Target songlib_v2.db already exists and overwrite is false: " + targetSongLibV2Db);
		}

		// Validate legacy songdata.db BEFORE opening anything.
		String songDataError = validateLegacySource(legacySongDataDb, "songdata.db", true);
		if (songDataError != null) {
			return ImportReport.failure(false, songDataError);
		}

		boolean hasSongInfo = legacySongInfoDb != null && Files.exists(legacySongInfoDb);
		if (hasSongInfo) {
			String songInfoError = validateLegacySource(legacySongInfoDb, "songinfo.db", false);
			if (songInfoError != null) {
				return ImportReport.failure(false, songInfoError);
			}
		}

		try {
			Class.forName("org.sqlite.JDBC");
		} catch (ClassNotFoundException e) {
			return ImportReport.failure(false, "SQLite JDBC driver unavailable: " + e.getMessage());
		}

		Path targetParent = targetAbs.getParent();
		Path tempFile = null;
		boolean moved = false;

		try (Connection srcSongConn = openImmutableReadOnly(legacySongDataDb);
			 Connection srcInfoConn = hasSongInfo ? openImmutableReadOnly(legacySongInfoDb) : null) {

			if (!tableExists(srcSongConn, "song")) {
				return ImportReport.failure(false, "Source songdata.db does not contain required 'song' table");
			}
			if (srcInfoConn != null && !tableExists(srcInfoConn, "information")) {
				return ImportReport.failure(false, "Source songinfo.db does not contain required 'information' table");
			}

			if (targetParent != null) {
				Files.createDirectories(targetParent);
			}
			tempFile = Files.createTempFile(
					targetParent != null ? targetParent : Paths.get(".").toAbsolutePath().normalize(),
					".songlib-v2-import-",
					".tmp");

			int foldersImported;
			int chartsImported;
			int locationsImported;
			int infoRowsMerged = 0;
			int infoOrphansPruned = 0;
			int resourceIssuesImported = 0;

			SQLiteDataSource destDs = SongLibV2Schema.createDataSource(tempFile.toString());
			try (Connection destConn = destDs.getConnection()) {
				try (Statement stmt = destConn.createStatement()) {
					stmt.execute("PRAGMA journal_mode=WAL");
				}
				destConn.setAutoCommit(false);
				try {
					SongLibV2Schema.createCoreSchema(destConn);

					// 1. library_root
					RootTable roots = populateLibraryRoots(destConn, bmsRoots);

					// 2. folder -> folder_entry
					foldersImported = tableExists(srcSongConn, "folder")
							? streamFolders(srcSongConn, destConn) : 0;

					// 3. song -> chart + container + chart_location
					Map<String, Long> shaToChartId = new HashMap<>();
					Map<String, Long> pathToLocId = new HashMap<>();
					int[] counts = streamSongs(srcSongConn, destConn, roots.rootIds(), roots.rootOffline(),
							shaToChartId, pathToLocId);
					chartsImported = counts[0];
					locationsImported = counts[1];

					// 4. song_resource -> chart_resource_issue (sparse)
					if (tableExists(srcSongConn, "song_resource")) {
						resourceIssuesImported = streamResourceIssues(srcSongConn, destConn, pathToLocId);
					}

					// 5. information -> chart scalar cols + chart_graph (L2 lossless), pruning orphans
					if (srcInfoConn != null) {
						int[] infoCounts = streamInformation(srcInfoConn, destConn, shaToChartId);
						infoRowsMerged = infoCounts[0];
						infoOrphansPruned = infoCounts[1];
					}

					// 6. songlib_meta
					writeMeta(destConn, legacySongDataDb, hasSongInfo ? legacySongInfoDb : null);

					// 7. Create FTS5 + triggers and bulk-rebuild FTS index
					SongLibV2Schema.createFtsAndTriggers(destConn);
					SongLibV2Schema.rebuildFts(destConn);

					destConn.commit();
				} catch (SQLException | RuntimeException e) {
					destConn.rollback();
					throw e;
				}

				// Truncate WAL cleanly before closing and moving on Windows.
				destConn.setAutoCommit(true);
				try (Statement stmt = destConn.createStatement();
					 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
					if (rs.next()) {
						rs.getInt(1);
					}
				}
			}

			// Remove any empty temp WAL/SHM sidecars now that destConn is closed.
			deleteQuietly(Paths.get(tempFile.toString() + "-wal"));
			deleteQuietly(Paths.get(tempFile.toString() + "-shm"));

			if (PlayDataAccessor.hasNonEmptyWal(targetAbs)) {
				return ImportReport.failure(false,
						"Target songlib_v2.db gained an active non-empty WAL file during import (" + targetAbs
								+ "-wal); aborting swap to prevent corruption.");
			}
			if (overwrite) {
				moveReplacing(tempFile, targetAbs);
				moved = true;
				deleteQuietly(Paths.get(targetAbs.toString() + "-wal"));
				deleteQuietly(Paths.get(targetAbs.toString() + "-shm"));
			} else {
				if (Files.exists(targetAbs)) {
					return ImportReport.failure(false,
							"Target songlib_v2.db appeared concurrently and overwrite is false: " + targetAbs);
				}
				moveWithoutReplace(tempFile, targetAbs);
				moved = true;
			}

			String summary = "Imported " + chartsImported + " charts (" + locationsImported + " locations, "
					+ foldersImported + " folders, " + infoRowsMerged + " info rows, "
					+ infoOrphansPruned + " info orphans pruned, " + resourceIssuesImported + " resource issues)";
			Logger.getGlobal().info("SongLibV2Importer: " + summary);
			return new ImportReport(true, false, foldersImported, chartsImported, locationsImported,
					infoRowsMerged, infoOrphansPruned, resourceIssuesImported, summary);
		} catch (Exception e) {
			Logger.getGlobal().severe("SongLibV2Importer failed: " + e.getMessage());
			return ImportReport.failure(false, "Import failed: " + e.getMessage());
		} finally {
			if (!moved && tempFile != null) {
				deleteQuietly(Paths.get(tempFile.toString() + "-wal"));
				deleteQuietly(Paths.get(tempFile.toString() + "-shm"));
				deleteQuietly(tempFile);
			}
		}
	}

	private static boolean aliasesSourceOrSidecar(Path targetAbs, Path sourcePath) {
		if (targetAbs == null || sourcePath == null) {
			return false;
		}
		Path[] targets = {
				targetAbs,
				Paths.get(targetAbs.toString() + "-wal"),
				Paths.get(targetAbs.toString() + "-shm")
		};
		Path sourceAbs = sourcePath.toAbsolutePath().normalize();
		Path[] sources = {
				sourceAbs,
				Paths.get(sourceAbs.toString() + "-wal"),
				Paths.get(sourceAbs.toString() + "-shm")
		};
		for (Path t : targets) {
			for (Path s : sources) {
				if (pathsAlias(t, s)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean pathsAlias(Path a, Path b) {
		Path normA = a.toAbsolutePath().normalize();
		Path normB = b.toAbsolutePath().normalize();
		if (pathEquals(normA.toString(), normB.toString())) {
			return true;
		}
		Path realA = resolveRealOrParent(normA);
		Path realB = resolveRealOrParent(normB);
		if (pathEquals(realA.toString(), realB.toString())) {
			return true;
		}
		if (Files.exists(normA) && Files.exists(normB)) {
			try {
				if (Files.isSameFile(normA, normB)) {
					return true;
				}
			} catch (IOException ignored) {
			}
		}
		return false;
	}

	private static Path resolveRealOrParent(Path normalized) {
		try {
			if (Files.exists(normalized)) {
				return normalized.toRealPath();
			}
			Path parent = normalized.getParent();
			Path fileName = normalized.getFileName();
			if (parent != null && fileName != null && Files.exists(parent)) {
				return parent.toRealPath().resolve(fileName);
			}
		} catch (IOException ignored) {
		}
		return normalized;
	}

	private static boolean pathEquals(String a, String b) {
		return OS_IS_WINDOWS ? a.equalsIgnoreCase(b) : a.equals(b);
	}

	private static String pathKey(String path) {
		return OS_IS_WINDOWS ? path.toLowerCase(Locale.ROOT) : path;
	}

	private static String validateLegacySource(Path path, String label, boolean required) {
		if (path == null) {
			return required ? ("Source " + label + " path must not be null") : null;
		}
		if (!Files.exists(path)) {
			return required ? ("Source " + label + " does not exist: " + path) : null;
		}
		if (!Files.isRegularFile(path)) {
			return "Source " + label + " is not a regular file: " + path;
		}
		try {
			if (Files.size(path) < 100L || !SongLibV2Schema.hasSqliteHeader(path)) {
				return "Source " + label + " is empty or not a valid SQLite database: " + path;
			}
		} catch (IOException e) {
			return "Failed to inspect source " + label + ": " + e.getMessage();
		}
		if (PlayDataAccessor.hasNonEmptyWal(path)) {
			return "Source " + label + " has an uncheckpointed non-empty WAL file (" + path
					+ "-wal). Close the legacy application first so its WAL is checkpointed before importing.";
		}
		return null;
	}

	private static Connection openImmutableReadOnly(Path dbPath) throws SQLException {
		SQLiteConfig conf = new SQLiteConfig();
		conf.setReadOnly(true);
		conf.setOpenMode(SQLiteOpenMode.READONLY);
		conf.setOpenMode(SQLiteOpenMode.OPEN_URI);
		conf.setBusyTimeout(5000);
		SQLiteDataSource ds = new SQLiteDataSource(conf);
		ds.setUrl(SongLibV2Schema.toImmutableReadOnlyUri(dbPath));
		return ds.getConnection();
	}

	private static boolean tableExists(Connection conn, String tableName) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement(
				"SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
			ps.setString(1, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private record RootTable(Map<String, Long> rootIds, Map<Long, Boolean> rootOffline) {}

	private static RootTable populateLibraryRoots(Connection destConn, String[] bmsRoots)
			throws SQLException {
		Map<String, Long> rootIds = new LinkedHashMap<>();
		Map<Long, Boolean> rootOffline = new HashMap<>();
		Set<String> seenKeys = new HashSet<>();
		if (bmsRoots == null || bmsRoots.length == 0) {
			return new RootTable(rootIds, rootOffline);
		}
		long now = Instant.now().getEpochSecond();
		try (PreparedStatement ins = destConn.prepareStatement(
				"INSERT OR IGNORE INTO library_root (label, abs_path, enabled, offline, last_scan_epoch) VALUES (?, ?, 1, ?, ?)");
			 PreparedStatement sel = destConn.prepareStatement(
				"SELECT root_id FROM library_root WHERE abs_path = ?")) {
			for (String raw : bmsRoots) {
				if (raw == null || raw.isBlank()) {
					continue;
				}
				Path p;
				try {
					p = Paths.get(raw);
				} catch (InvalidPathException e) {
					continue;
				}
				String abs = p.toAbsolutePath().normalize().toString();
				if (!seenKeys.add(pathKey(abs))) {
					continue;
				}
				String label = p.getFileName() != null ? p.getFileName().toString() : abs;
				boolean online = Files.isDirectory(p);
				ins.setString(1, label);
				ins.setString(2, abs);
				ins.setInt(3, online ? 0 : 1);
				ins.setLong(4, online ? now : 0L);
				ins.executeUpdate();

				sel.setString(1, abs);
				try (ResultSet rs = sel.executeQuery()) {
					if (rs.next()) {
						long id = rs.getLong(1);
						rootIds.put(abs, id);
						rootOffline.put(id, !online);
					}
				}
			}
		}
		return new RootTable(rootIds, rootOffline);
	}

	private static int streamFolders(Connection srcConn, Connection destConn) throws SQLException {
		int count = 0;
		int pending = 0;
		try (Statement srcStmt = srcConn.createStatement();
			 ResultSet rs = srcStmt.executeQuery(
					 "SELECT path, title, subtitle, command, type, banner, parent, date, adddate, max FROM folder");
			 PreparedStatement ins = destConn.prepareStatement(
					 "INSERT OR REPLACE INTO folder_entry (path, title, subtitle, command, type, banner, parent, date, adddate, max) "
							 + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
			while (rs.next()) {
				String path = rs.getString(1);
				if (path == null) {
					continue;
				}
				ins.setString(1, path);
				ins.setString(2, rs.getString(2));
				ins.setString(3, rs.getString(3));
				ins.setString(4, rs.getString(4));
				ins.setInt(5, rs.getInt(5));
				ins.setString(6, rs.getString(6));
				ins.setString(7, rs.getString(7));
				ins.setInt(8, rs.getInt(8));
				ins.setInt(9, rs.getInt(9));
				ins.setInt(10, rs.getInt(10));
				ins.addBatch();
				count++;
				if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					ins.executeBatch();
					pending = 0;
				}
			}
			if (pending > 0) {
				ins.executeBatch();
			}
		}
		return count;
	}

	private static int[] streamSongs(
			Connection srcConn,
			Connection destConn,
			Map<String, Long> rootIds,
			Map<Long, Boolean> rootOffline,
			Map<String, Long> shaToChartId,
			Map<String, Long> pathToLocId) throws SQLException {
		long nextChartId = 1L;
		long nextLocId = 1L;
		long nextContainerId = 1L;
		long now = Instant.now().getEpochSecond();

		Map<String, Long> containerKeyToId = new HashMap<>();
		Map<Long, Integer> containerCounts = new HashMap<>();
		Map<Long, Long> chartFirstAdded = new HashMap<>();
		Map<Long, Long> chartFirstAddedUpdates = new HashMap<>();

		int chartBatch = 0;
		int locBatch = 0;
		int containerBatch = 0;

		try (Statement srcStmt = srcConn.createStatement();
			 ResultSet rs = srcStmt.executeQuery(
					 "SELECT md5, sha256, title, subtitle, genre, artist, subartist, tag, path, folder, "
							 + "stagefile, banner, backbmp, preview, parent, level, difficulty, maxbpm, minbpm, "
							 + "length, mode, judge, feature, content, date, favorite, adddate, notes, charthash FROM song");
			 PreparedStatement insChart = destConn.prepareStatement("""
					INSERT INTO chart (
					    chart_id, sha256, md5, charthash, title, subtitle, genre, artist, subartist, search_text,
					    mode, level, difficulty, notes, length, minbpm, maxbpm, judge, feature, first_added_epoch, has_info
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)""");
			 PreparedStatement insContainer = destConn.prepareStatement("""
					INSERT INTO container (container_id, root_id, parent_id, rel_path, kind, mtime_ns, size_bytes, entry_count)
					VALUES (?, ?, NULL, ?, ?, 0, 0, 0)""");
			 PreparedStatement insLoc = destConn.prepareStatement("""
					INSERT OR REPLACE INTO chart_location (
					    loc_id, chart_id, root_id, container_id, path, folder, parent, rel_path, entry_path,
					    file_size, mtime_ns, stagefile, banner, backbmp, preview,
					    content_flags, favorite, tag, date, adddate, availability, last_seen_epoch
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {

			while (rs.next()) {
				String md5 = nonNull(rs.getString(1));
				String sha256 = rs.getString(2);
				String path = rs.getString(9);
				if (path == null || sha256 == null || sha256.isEmpty()) {
					continue;
				}
				String title = nonNull(rs.getString(3));
				String subtitle = nonNull(rs.getString(4));
				String genre = nonNull(rs.getString(5));
				String artist = nonNull(rs.getString(6));
				String subartist = nonNull(rs.getString(7));
				String tag = nonNull(rs.getString(8));
				String folder = nonNull(rs.getString(10));
				String stagefile = nonNull(rs.getString(11));
				String banner = nonNull(rs.getString(12));
				String backbmp = nonNull(rs.getString(13));
				String preview = nonNull(rs.getString(14));
				String parent = nonNull(rs.getString(15));
				int level = rs.getInt(16);
				int difficulty = rs.getInt(17);
				int maxbpm = rs.getInt(18);
				int minbpm = rs.getInt(19);
				int length = rs.getInt(20);
				int mode = rs.getInt(21);
				int judge = rs.getInt(22);
				int feature = rs.getInt(23);
				int content = rs.getInt(24);
				int date = rs.getInt(25);
				int favorite = rs.getInt(26);
				int adddate = rs.getInt(27);
				int notes = rs.getInt(28);
				String charthash = rs.getString(29);

				Long chartId = shaToChartId.get(sha256);
				if (chartId == null) {
					chartId = nextChartId++;
					shaToChartId.put(sha256, chartId);
					long firstAdded = adddate > 0 ? adddate : now;
					chartFirstAdded.put(chartId, firstAdded);

					String searchText = SongLibV2Schema.buildSearchText(title, subtitle, artist, subartist, genre);
					insChart.setLong(1, chartId);
					SongLibV2Schema.bindHash(insChart, 2, sha256, 64);
					SongLibV2Schema.bindHash(insChart, 3, md5, 32);
					SongLibV2Schema.bindHash(insChart, 4, charthash, 64);
					insChart.setString(5, title);
					insChart.setString(6, subtitle);
					insChart.setString(7, genre);
					insChart.setString(8, artist);
					insChart.setString(9, subartist);
					insChart.setString(10, searchText);
					insChart.setInt(11, mode);
					insChart.setInt(12, level);
					insChart.setInt(13, difficulty);
					insChart.setInt(14, notes);
					insChart.setInt(15, length);
					insChart.setInt(16, minbpm);
					insChart.setInt(17, maxbpm);
					insChart.setInt(18, judge);
					insChart.setInt(19, feature);
					insChart.setLong(20, firstAdded);
					insChart.addBatch();
					if (++chartBatch >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
						insChart.executeBatch();
						chartBatch = 0;
					}
				} else if (adddate > 0) {
					Long existingFirst = chartFirstAdded.get(chartId);
					if (existingFirst != null && adddate < existingFirst) {
						chartFirstAdded.put(chartId, (long) adddate);
						chartFirstAddedUpdates.put(chartId, (long) adddate);
					}
				}

				Long rootId = null;
				Long containerId = null;
				String relPath = path;
				String entryPath = null;
				try {
					Path parsed = Paths.get(path);
					entryPath = SongArchives.entryName(parsed);
					Path physicalPath = SongArchives.archivePath(parsed);
					Path matchPath = physicalPath != null ? physicalPath : parsed;
					RootMatch rm = matchRoot(matchPath, rootIds);
					if (rm != null) {
						rootId = rm.rootId();
						relPath = rm.relPath();
						String containerRel = physicalPath != null ? rm.relPath() : parentDirOf(rm.relPath());
						int kind = physicalPath != null ? 1 : 0;
						String cKey = rootId + "\0" + containerRel;
						containerId = containerKeyToId.get(cKey);
						if (containerId == null) {
							containerId = nextContainerId++;
							containerKeyToId.put(cKey, containerId);
							insContainer.setLong(1, containerId);
							insContainer.setLong(2, rootId);
							insContainer.setString(3, containerRel);
							insContainer.setInt(4, kind);
							insContainer.addBatch();
							if (++containerBatch >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
								insContainer.executeBatch();
								containerBatch = 0;
							}
						}
						containerCounts.merge(containerId, 1, Integer::sum);
					}
				} catch (InvalidPathException ignored) {
					// Keep raw path verbatim.
				}

				// Flush parent tables before child chart_location batch when approaching chunk boundary
				// so foreign key constraints (chart_id, container_id) are always satisfied.
				if (chartBatch > 0 && locBatch + 1 >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					insChart.executeBatch();
					chartBatch = 0;
				}
				if (containerBatch > 0 && locBatch + 1 >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					insContainer.executeBatch();
					containerBatch = 0;
				}

				long locId = nextLocId++;
				pathToLocId.put(path, locId);
				int availability = (rootId != null && Boolean.TRUE.equals(rootOffline.get(rootId))) ? 1 : 0;
				insLoc.setLong(1, locId);
				insLoc.setLong(2, chartId);
				if (rootId != null) insLoc.setLong(3, rootId);
				else insLoc.setNull(3, Types.INTEGER);
				if (containerId != null) insLoc.setLong(4, containerId);
				else insLoc.setNull(4, Types.INTEGER);
				insLoc.setString(5, path);
				insLoc.setString(6, folder);
				insLoc.setString(7, parent);
				insLoc.setString(8, relPath);
				if (entryPath != null) insLoc.setString(9, entryPath);
				else insLoc.setNull(9, Types.VARCHAR);
				insLoc.setString(10, stagefile);
				insLoc.setString(11, banner);
				insLoc.setString(12, backbmp);
				insLoc.setString(13, preview);
				insLoc.setInt(14, content);
				insLoc.setInt(15, favorite);
				insLoc.setString(16, tag);
				insLoc.setInt(17, date);
				insLoc.setInt(18, adddate);
				insLoc.setInt(19, availability);
				insLoc.setLong(20, now);
				insLoc.addBatch();
				if (++locBatch >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					if (chartBatch > 0) {
						insChart.executeBatch();
						chartBatch = 0;
					}
					if (containerBatch > 0) {
						insContainer.executeBatch();
						containerBatch = 0;
					}
					insLoc.executeBatch();
					locBatch = 0;
				}
			}

			if (chartBatch > 0) insChart.executeBatch();
			if (containerBatch > 0) insContainer.executeBatch();
			if (locBatch > 0) insLoc.executeBatch();
		}

		// Persist earlier first_added_epoch discovered on duplicate locations.
		if (!chartFirstAddedUpdates.isEmpty()) {
			int pending = 0;
			try (PreparedStatement upd = destConn.prepareStatement(
					"UPDATE chart SET first_added_epoch = ? WHERE chart_id = ?")) {
				for (var entry : chartFirstAddedUpdates.entrySet()) {
					upd.setLong(1, entry.getValue());
					upd.setLong(2, entry.getKey());
					upd.addBatch();
					if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
						upd.executeBatch();
						pending = 0;
					}
				}
				if (pending > 0) {
					upd.executeBatch();
				}
			}
		}

		// Update container entry counts in bounded batches.
		if (!containerCounts.isEmpty()) {
			int pending = 0;
			try (PreparedStatement upd = destConn.prepareStatement(
					"UPDATE container SET entry_count = ? WHERE container_id = ?")) {
				for (var entry : containerCounts.entrySet()) {
					upd.setInt(1, entry.getValue());
					upd.setLong(2, entry.getKey());
					upd.addBatch();
					if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
						upd.executeBatch();
						pending = 0;
					}
				}
				if (pending > 0) {
					upd.executeBatch();
				}
			}
		}

		return new int[] { shaToChartId.size(), pathToLocId.size() };
	}

	private static int streamResourceIssues(Connection srcConn, Connection destConn, Map<String, Long> pathToLocId)
			throws SQLException {
		int imported = 0;
		int pending = 0;
		try (Statement srcStmt = srcConn.createStatement();
			 ResultSet rs = srcStmt.executeQuery(
					 "SELECT path, version, checkdate, sound_events, sound_missing_events, bga_refs, bga_missing, files "
							 + "FROM song_resource");
			 PreparedStatement ins = destConn.prepareStatement(
					 "INSERT OR REPLACE INTO chart_resource_issue "
							 + "(loc_id, version, checkdate, sound_events, sound_missing_events, bga_refs, bga_missing, missing_json) "
							 + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
			while (rs.next()) {
				String path = rs.getString(1);
				Long locId = path != null ? pathToLocId.get(path) : null;
				if (locId == null) {
					continue;
				}
				ins.setLong(1, locId);
				ins.setInt(2, rs.getInt(2));
				ins.setLong(3, rs.getLong(3));
				ins.setInt(4, rs.getInt(4));
				ins.setInt(5, rs.getInt(5));
				ins.setInt(6, rs.getInt(6));
				ins.setInt(7, rs.getInt(7));
				ins.setString(8, rs.getString(8));
				ins.addBatch();
				imported++;
				if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					ins.executeBatch();
					pending = 0;
				}
			}
			if (pending > 0) {
				ins.executeBatch();
			}
		}
		return imported;
	}

	private static int[] streamInformation(Connection srcInfoConn, Connection destConn, Map<String, Long> shaToChartId)
			throws SQLException {
		int merged = 0;
		int orphansPruned = 0;
		int pending = 0;
		try (Statement srcStmt = srcInfoConn.createStatement();
			 ResultSet rs = srcStmt.executeQuery(
					 "SELECT sha256, n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm, "
							 + "distribution, speedchange, lanenotes FROM information");
			 PreparedStatement updChart = destConn.prepareStatement("""
					UPDATE chart SET
					    has_info = 1, n = ?, ln = ?, s = ?, ls = ?, total = ?,
					    density = ?, peakdensity = ?, enddensity = ?, mainbpm = ?
					WHERE chart_id = ?""");
			 PreparedStatement insGraph = destConn.prepareStatement(
					 "INSERT OR REPLACE INTO chart_graph (chart_id, fmt, graph_blob) VALUES (?, ?, ?)")) {
			while (rs.next()) {
				String sha = rs.getString(1);
				Long chartId = sha != null ? shaToChartId.get(sha) : null;
				if (chartId == null) {
					orphansPruned++;
					continue;
				}
				updChart.setInt(1, rs.getInt(2));
				updChart.setInt(2, rs.getInt(3));
				updChart.setInt(3, rs.getInt(4));
				updChart.setInt(4, rs.getInt(5));
				updChart.setDouble(5, rs.getDouble(6));
				updChart.setDouble(6, rs.getDouble(7));
				updChart.setDouble(7, rs.getDouble(8));
				updChart.setDouble(8, rs.getDouble(9));
				updChart.setDouble(9, rs.getDouble(10));
				updChart.setLong(10, chartId);
				updChart.addBatch();

				byte[] graphBlob = ChartGraphCodec.encode(rs.getString(11), rs.getString(12), rs.getString(13));
				insGraph.setLong(1, chartId);
				insGraph.setInt(2, ChartGraphCodec.FORMAT_VERSION);
				insGraph.setBytes(3, graphBlob);
				insGraph.addBatch();

				merged++;
				if (++pending >= SongLibV2Schema.IMPORT_BATCH_SIZE) {
					updChart.executeBatch();
					insGraph.executeBatch();
					pending = 0;
				}
			}
			if (pending > 0) {
				updChart.executeBatch();
				insGraph.executeBatch();
			}
		}
		return new int[] { merged, orphansPruned };
	}

	private static void writeMeta(Connection destConn, Path legacySongDataDb, Path legacySongInfoDb)
			throws SQLException {
		try (PreparedStatement ps = destConn.prepareStatement(
				"INSERT OR REPLACE INTO songlib_meta (key, value) VALUES (?, ?)")) {
			putMeta(ps, "schema_version", SongLibV2Schema.SCHEMA_VERSION);
			String songDataStamp = PlayDataAccessor.readQuickFileStamp(legacySongDataDb);
			putMeta(ps, "source_songdata_stamp", songDataStamp != null ? songDataStamp : "");
			String songInfoStamp = legacySongInfoDb != null ? PlayDataAccessor.readQuickFileStamp(legacySongInfoDb) : null;
			putMeta(ps, "source_songinfo_stamp", songInfoStamp != null ? songInfoStamp : "");
			putMeta(ps, "imported_at", Long.toString(Instant.now().getEpochSecond()));
		}
	}

	private static void putMeta(PreparedStatement ps, String key, String value) throws SQLException {
		ps.setString(1, key);
		ps.setString(2, value);
		ps.executeUpdate();
	}

	private record RootMatch(long rootId, String relPath) {}

	private static RootMatch matchRoot(Path filePath, Map<String, Long> rootIds) {
		if (filePath == null || rootIds.isEmpty()) {
			return null;
		}
		String abs = filePath.toAbsolutePath().normalize().toString();
		String absCmp = pathKey(abs).replace('\\', '/');
		Long bestId = null;
		String bestRoot = null;
		int bestLen = -1;
		for (var entry : rootIds.entrySet()) {
			String rootAbs = entry.getKey();
			String rootCmp = pathKey(rootAbs).replace('\\', '/');
			while (rootCmp.length() > 1 && rootCmp.endsWith("/")) {
				if (rootCmp.length() == 3 && rootCmp.charAt(1) == ':') {
					break;
				}
				rootCmp = rootCmp.substring(0, rootCmp.length() - 1);
			}
			boolean matches = absCmp.equals(rootCmp)
					|| (absCmp.startsWith(rootCmp) && (rootCmp.endsWith("/")
							|| (absCmp.length() > rootCmp.length() && absCmp.charAt(rootCmp.length()) == '/')));
			if (matches && rootCmp.length() > bestLen) {
				bestLen = rootCmp.length();
				bestRoot = rootAbs;
				bestId = entry.getValue();
			}
		}
		if (bestId == null) {
			return null;
		}
		try {
			String rel = Paths.get(bestRoot).relativize(filePath.toAbsolutePath().normalize())
					.toString().replace('\\', '/');
			return new RootMatch(bestId, rel);
		} catch (IllegalArgumentException e) {
			return new RootMatch(bestId, abs.replace('\\', '/'));
		}
	}

	private static String parentDirOf(String relPath) {
		if (relPath == null || relPath.isEmpty()) {
			return "";
		}
		int slash = relPath.lastIndexOf('/');
		return slash >= 0 ? relPath.substring(0, slash) : "";
	}

	private static void moveReplacing(Path source, Path target) throws IOException {
		try {
			Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static void moveWithoutReplace(Path source, Path target) throws IOException {
		try {
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(source, target);
		}
	}

	private static void deleteQuietly(Path path) {
		if (path == null) {
			return;
		}
		try {
			Files.deleteIfExists(path);
		} catch (IOException ignored) {
		}
	}

	private static String nonNull(String s) {
		return s != null ? s : "";
	}
}
