package bms.player.beatoraja.song;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.sqlite.SQLiteConnection;

import bms.player.beatoraja.PooledSQLiteDataSource;

/**
 * Verifies Phase 4A SQLite indexes, EXPLAIN QUERY PLAN on bundled sqlite-jdbc,
 * empty/single/mixed hash lookup semantics, WAL + PooledSQLiteDataSource reuse +
 * concurrent read/write + read-only DB compatibility, and SongInformationAccessor
 * O(N+M) lookup parity.
 */
public final class Phase4ASongDbAndCacheTest {

	private Phase4ASongDbAndCacheTest() {
	}

	public static void main(String[] args) throws Exception {
		Path dir = Files.createTempDirectory("phase4a-sqlitedb-");
		try {
			verifyIndexesQueryPlansAndHashSemantics(dir);
			verifyWalPoolConcurrencyAndReadOnly(dir);
			verifySongInformationBatchLookup(dir);
		} finally {
			deleteRecursively(dir);
		}
		System.out.println("Phase4ASongDbAndCacheTest passed");
	}

	private static void verifyIndexesQueryPlansAndHashSemantics(Path dir) throws Exception {
		Path dbPath = dir.resolve("songdata.db");
		SQLiteSongDatabaseAccessor db = new SQLiteSongDatabaseAccessor(dbPath.toString(), new String[0]);
		try {
			// Populate 10,000 synthetic rows directly so EXPLAIN QUERY PLAN reflects realistic scale
			final int rows = 10_000;
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
				conn.setAutoCommit(false);
				try (PreparedStatement ps = conn.prepareStatement(
						"INSERT INTO song (md5, sha256, title, path, folder, parent, mode, notes) VALUES (?,?,?,?,?,?,?,?)")) {
					for (int i = 0; i < rows; i++) {
						String md5 = String.format("%032x", i + 1);
						String sha = String.format("%064x", i + 1);
						String parent = String.format("parent%04d", i % 200);
						String folder = String.format("folder%04d", i % 500);
						ps.setString(1, md5);
						ps.setString(2, sha);
						ps.setString(3, "Song " + i);
						ps.setString(4, "songs/" + parent + "/" + i + ".bms");
						ps.setString(5, folder);
						ps.setString(6, parent);
						ps.setInt(7, 7);
						ps.setInt(8, 500);
						ps.addBatch();
					}
					// Duplicate hash on two different paths to verify multi-path preservation
					String dupMd5 = String.format("%032x", 1);
					String dupSha = String.format("%064x", 1);
					ps.setString(1, dupMd5);
					ps.setString(2, dupSha);
					ps.setString(3, "Song 0 mirror");
					ps.setString(4, "songs/mirror/0_dup.bms");
					ps.setString(5, "folder0000");
					ps.setString(6, "parent0000");
					ps.setInt(7, 7);
					ps.setInt(8, 500);
					ps.addBatch();
					ps.executeBatch();
				}
				conn.commit();
			}

			// Verify indexes & EXPLAIN QUERY PLAN using bundled sqlite-jdbc
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				 Statement st = conn.createStatement()) {
				String version = scalar(st, "SELECT sqlite_version()");
				String parentPlan = explain(st, "SELECT * FROM song WHERE parent = 'parent0042'");
				String md5Plan = explain(st, "SELECT * FROM song WHERE md5 IN ('" + String.format("%032x", 7) + "')");
				String shaPlan = explain(st, "SELECT * FROM song WHERE sha256 IN ('" + String.format("%064x", 8) + "')");
				String mixedPlan = explain(st, "SELECT * FROM song WHERE md5 IN ('" + String.format("%032x", 7)
						+ "') OR sha256 IN ('" + String.format("%064x", 8) + "')");

				System.out.println("SQLite " + version + " plans:");
				System.out.println("  parent -> " + parentPlan);
				System.out.println("  md5    -> " + md5Plan);
				System.out.println("  sha256 -> " + shaPlan);
				System.out.println("  mixed  -> " + mixedPlan);

				check(parentPlan.contains("idx_song_parent") && !parentPlan.contains("SCAN song"),
						"parent lookup must use idx_song_parent: " + parentPlan);
				check(md5Plan.contains("idx_song_md5") && !md5Plan.contains("SCAN song"),
						"md5 lookup must use idx_song_md5: " + md5Plan);
				check(shaPlan.contains("idx_song_sha256") && !shaPlan.contains("SCAN song"),
						"sha256 lookup must use idx_song_sha256: " + shaPlan);
				check(mixedPlan.contains("idx_song_md5") && mixedPlan.contains("idx_song_sha256")
						&& !mixedPlan.contains("SCAN song"),
						"mixed lookup must use MULTI-INDEX OR: " + mixedPlan);
			}

			// Functional hash lookup semantics
			check(db.getSongDatas((String[]) null).length == 0, "null hashes returns empty");
			check(db.getSongDatas(new String[0]).length == 0, "empty hashes returns empty");
			check(db.getSongDatas(new String[] { "not-hex!", "zzzz", "" }).length == 0,
					"non-hex only hashes returns empty without error");

			String md5_1 = String.format("%032x", 1);
			String md5_5 = String.format("%032x", 5);
			String sha_9 = String.format("%064x", 9);

			// Multi-path preservation for md5_1 (2 rows share md5_1)
			SongData[] md5Only = db.getSongDatas(new String[] { md5_1, md5_5 });
			check(md5Only.length == 3, "md5-only returns all multi-path matches (expected 3, got " + md5Only.length + ")");
			check(md5Only[0].getMd5().equals(md5_5), "descending order puts later hash position first");
			check(md5Only[1].getMd5().equals(md5_1) && md5Only[2].getMd5().equals(md5_1), "duplicate-path songs preserved");

			// SHA-only
			SongData[] shaOnly = db.getSongDatas(new String[] { sha_9, "invalid' OR 1=1 --" });
			check(shaOnly.length == 1 && shaOnly[0].getSha256().equals(sha_9), "sha-only filters invalid hex and matches");

			// Mixed + duplicate hash uses LAST position
			// Positions: 0=md5_5, 1=sha_9, 2=md5_5 -> md5_5 last pos = 2, sha_9 = 1 -> md5_5 comes first
			SongData[] mixed = db.getSongDatas(new String[] { md5_5, sha_9, md5_5 });
			check(mixed.length == 2, "mixed returns both matches");
			check(mixed[0].getMd5().equals(md5_5) && mixed[1].getSha256().equals(sha_9),
					"repeated hash uses last position (descending)");

			// Parent lookup benchmark (100 calls against 10,000 rows)
			long t0 = System.nanoTime();
			int totalFound = 0;
			for (int i = 0; i < 100; i++) {
				totalFound += db.getSongDatas("parent", String.format("parent%04d", i % 200)).length;
			}
			long parentMs = (System.nanoTime() - t0) / 1_000_000L;
			check(totalFound >= 5000, "parent query returned expected rows: " + totalFound);
			System.out.println("Indexed parent lookup (100x on 10k rows): " + parentMs + " ms, rows=" + totalFound);
		} finally {
			db.close();
		}
	}

	private static void verifyWalPoolConcurrencyAndReadOnly(Path dir) throws Exception {
		Path dbPath = dir.resolve("wal-test.db");
		SQLiteSongDatabaseAccessor db = new SQLiteSongDatabaseAccessor(dbPath.toString(), new String[0]);
		try {
			// Verify WAL active on disk
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				 Statement st = conn.createStatement()) {
				String mode = scalar(st, "PRAGMA journal_mode");
				check("wal".equalsIgnoreCase(mode), "writable DB should be in WAL mode, got: " + mode);
			}

			// Verify PooledSQLiteDataSource reuses connections across normal queries
			Field dsField = SQLiteSongDatabaseAccessor.class.getDeclaredField("ds");
			dsField.setAccessible(true);
			PooledSQLiteDataSource pool = (PooledSQLiteDataSource) dsField.get(db);

			db.getSongDatas("parent", "p0");
			SQLiteConnection c1;
			try (Connection conn = pool.getConnection()) {
				c1 = conn.unwrap(SQLiteConnection.class);
			}
			SQLiteConnection c2;
			try (Connection conn = pool.getConnection()) {
				c2 = conn.unwrap(SQLiteConnection.class);
			}
			check(c1 == c2, "PooledSQLiteDataSource must reuse connections after WAL initialization");

			// Concurrent reader + writer under WAL + busy_timeout
			ExecutorService exec = Executors.newFixedThreadPool(2);
			AtomicInteger busyErrors = new AtomicInteger();
			try {
				Callable<Void> writer = () -> {
					for (int i = 0; i < 30; i++) {
						SongData s = new SongData();
						s.setMd5(String.format("%032x", 1000 + i));
						s.setSha256(String.format("%064x", 1000 + i));
						s.setTitle("Concurrent " + i);
						s.setPath("songs/c/" + i + ".bms");
						s.setParent("p_conc");
						s.setFolder("f_conc");
						s.setMode(7);
						db.setSongDatas(new SongData[] { s });
					}
					return null;
				};
				Callable<Void> reader = () -> {
					for (int i = 0; i < 60; i++) {
						try {
							db.getSongDatas("parent", "p_conc");
						} catch (Throwable t) {
							busyErrors.incrementAndGet();
						}
					}
					return null;
				};
				Future<Void> wf = exec.submit(writer);
				Future<Void> rf = exec.submit(reader);
				wf.get();
				rf.get();
			} finally {
				exec.shutdownNow();
			}
			check(busyErrors.get() == 0, "concurrent WAL read/write should incur zero errors");
			check(db.getSongDatas("parent", "p_conc").length == 30, "all 30 concurrent writes persisted");
		} finally {
			db.close();
		}

		// Verify read-only DELETE-mode DB opens cleanly without throwing SQLITE_READONLY
		Path roPath = dir.resolve("readonly-delete.db");
		SQLiteSongDatabaseAccessor setup = new SQLiteSongDatabaseAccessor(roPath.toString(), new String[0]);
		try {
			SongData s = new SongData();
			s.setMd5(String.format("%032x", 99));
			s.setSha256(String.format("%064x", 99));
			s.setTitle("ReadOnly Song");
			s.setPath("songs/ro/1.bms");
			s.setParent("p_ro");
			s.setFolder("f_ro");
			s.setMode(7);
			setup.setSongDatas(new SongData[] { s });
		} finally {
			setup.close();
		}
		// Switch back to DELETE mode so we explicitly test a read-only non-WAL DB
		try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + roPath);
			 Statement st = conn.createStatement()) {
			scalar(st, "PRAGMA journal_mode=DELETE");
		}
		check(roPath.toFile().setReadOnly(), "failed to mark temp DB read-only");
		SQLiteSongDatabaseAccessor roDb = null;
		try {
			roDb = new SQLiteSongDatabaseAccessor(roPath.toString(), new String[0]);
			SongData[] found = roDb.getSongDatas("parent", "p_ro");
			check(found.length == 1 && "ReadOnly Song".equals(found[0].getTitle()),
					"read-only DELETE-mode DB must still open and serve queries");
		} finally {
			if (roDb != null) roDb.close();
			roPath.toFile().setWritable(true);
		}
	}

	private static void verifySongInformationBatchLookup(Path dir) throws Exception {
		Path infoPath = dir.resolve("songinfo.db");
		SongInformationAccessor accessor = new SongInformationAccessor(infoPath.toString());
		try {
			final int count = 2_000;
			SongData[] songs = new SongData[count];
			try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + infoPath)) {
				conn.setAutoCommit(false);
				try (PreparedStatement ps = conn.prepareStatement(
						"INSERT INTO information (sha256, n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm, distribution, speedchange, lanenotes) "
								+ "VALUES (?, ?, 0, 0, 0, 300.0, 10.0, 20.0, 8.0, 180.0, '', '', '')")) {
					for (int i = 0; i < count; i++) {
						String sha = String.format("%064x", i + 1);
						SongData s = new SongData();
						s.setSha256(sha);
						songs[i] = s;
						if (i % 2 == 0) {
							ps.setString(1, sha);
							ps.setInt(2, 100 + i);
							ps.addBatch();
						}
					}
					ps.executeBatch();
				}
				conn.commit();
			}

			// Edge cases
			accessor.getInformation((SongData[]) null);
			accessor.getInformation(new SongData[0]);
			SongData invalid = new SongData();
			invalid.setSha256("not-a-hex' OR 1=1 --");
			accessor.getInformation(new SongData[] { invalid, new SongData() });
			check(invalid.getInformation() == null, "invalid sha256 skipped cleanly");

			long t0 = System.nanoTime();
			accessor.getInformation(songs);
			long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
			for (int i = 0; i < count; i++) {
				if (i % 2 == 0) {
					check(songs[i].getInformation() != null && songs[i].getInformation().getN() == 100 + i,
							"matched info for index " + i);
				} else {
					check(songs[i].getInformation() == null, "unmatched info remains null for index " + i);
				}
			}
			System.out.println("SongInformationAccessor batch join (2000 songs / 1000 rows): " + elapsedMs + " ms");
		} finally {
			accessor.close();
		}
	}

	private static String scalar(Statement st, String sql) throws Exception {
		try (ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : "";
		}
	}

	private static String explain(Statement st, String sql) throws Exception {
		List<String> details = new ArrayList<>();
		try (ResultSet rs = st.executeQuery("EXPLAIN QUERY PLAN " + sql)) {
			while (rs.next()) {
				details.add(rs.getString("detail"));
			}
		}
		return String.join(" | ", details);
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			List<Path> paths = stream.sorted((a, b) -> b.compareTo(a)).toList();
			for (Path p : paths) {
				p.toFile().setWritable(true);
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
