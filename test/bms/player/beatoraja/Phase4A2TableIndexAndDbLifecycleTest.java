package bms.player.beatoraja;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import bms.player.beatoraja.TableData.TableFolder;
import bms.player.beatoraja.song.SongData;

/**
 * Verifies Phase 4A-2 TableHashIndex cache & DatabaseShutdownCoordinator / Provider lifecycle:
 * 1) TableHashIndex fixes PlayerResource:736 md5-gating-sha256 bug (SHA-only charts match;
 *    different-MD5 + empty-SHA256 charts never false-match);
 * 2) Exact URL/table/folder/chart first-hit precedence when MD5 & SHA256 match different tables/folders;
 * 3) Full-directory fingerprint scope (non-.bmt files read by TableData.read are indexed) +
 *    explicit invalidation on TableDataAccessor.write() even under identical size & mtime +
 *    corrupt mid-write .bmt does not poison cache;
 * 4) DatabaseShutdownCoordinator prevents SongUpdateThread finishing concurrently with dispose()
 *    from spawning a new ResourceBackfill, defers DB close while a blocking worker is active,
 *    and closes exactly once when the last worker exits;
 * 5) GameLauncher.SongDatabaseAccessorProvider closes previous SQLite handles on DB switch & close().
 */
public final class Phase4A2TableIndexAndDbLifecycleTest {

	public static void main(String[] args) throws Exception {
		verifyTableHashIndexSemanticsAndInvalidation();
		verifyDatabaseShutdownCoordinatorRaces();
		verifySongDatabaseProviderClosesOnSwitchAndClose();
		System.out.println("Phase4A2TableIndexAndDbLifecycleTest passed");
	}

	private static void verifyTableHashIndexSemanticsAndInvalidation() throws Exception {
		Path dir = Files.createTempDirectory("p4a2-table-idx-");
		try {
			TableHashIndex.clearCacheForTest();
			TableDataAccessor accessor = new TableDataAccessor(dir.toString());

			String shaOnly = "a".repeat(64);
			String md5OnlyTable1 = "1".repeat(32);
			String crossMd5 = "2".repeat(32);
			String crossSha = "b".repeat(64);
			String dupMd5 = "3".repeat(32);

			// Table 1 (URL1): folder1 has md5OnlyTable1 (no sha) & dupMd5; folder2 has crossSha (no md5) & shaOnly
			TableData td1 = makeTable("http://example.test/t1", "TableOne",
					makeFolder("Lv1", song(md5OnlyTable1, ""), song(dupMd5, "")),
					makeFolder("Lv2", song("", crossSha), song("", shaOnly), song(dupMd5, "")));
			accessor.write(td1);

			// Table 2 (URL2): folderA has crossMd5 (no sha)
			TableData td2 = makeTable("http://example.test/t2", "TableTwo",
					makeFolder("LvA", song(crossMd5, "")));
			// Also verify non-.bmt (.json) file in tabledir is covered by full-directory fingerprint (readAllExcept scope)
			TableData.write(dir.resolve("custom_table.json"), td2);

			String[] urls = { "http://example.test/t1", "http://example.test/t2" };

			// 1. SHA256-only chart (empty MD5) matches TableOne / Lv2 (previously broken by line 736!)
			TableHashIndex.TableMatch m1 = TableHashIndex.lookup(dir.toString(), urls, song("", shaOnly));
			check(m1 != null && "TableOne".equals(m1.tableName()) && "Lv2".equals(m1.folderName()),
					"SHA256-only chart must match: " + m1);
			check(TableHashIndex.buildCountForTest() == 1, "first lookup builds once");

			// 2. Different MD5 + both SHA256 empty MUST NOT false-match md5OnlyTable1 (previously false-matched "".equals("")!)
			TableHashIndex.TableMatch mNoFalse = TableHashIndex.lookup(dir.toString(), urls, song("9".repeat(32), ""));
			check(mNoFalse == null, "different MD5 with empty SHA256 must NOT false-match: " + mNoFalse);
			check(TableHashIndex.buildCountForTest() == 1, "cache hit must not rebuild index");

			// 3. Cross-table precedence: SHA matches TableOne (URL1), MD5 matches TableTwo (URL2) -> TableOne wins!
			TableHashIndex.TableMatch mCross = TableHashIndex.lookup(dir.toString(), urls, song(crossMd5, crossSha));
			check(mCross != null && "TableOne".equals(mCross.tableName()) && "Lv2".equals(mCross.folderName()),
					"earlier URL (SHA match in TableOne) must beat later URL (MD5 match in TableTwo): " + mCross);

			// 4. Reversed URL order: TableTwo first -> TableTwo wins!
			String[] reversedUrls = { "http://example.test/t2", "http://example.test/t1" };
			TableHashIndex.TableMatch mRev = TableHashIndex.lookup(dir.toString(), reversedUrls, song(crossMd5, crossSha));
			check(mRev != null && "TableTwo".equals(mRev.tableName()) && "LvA".equals(mRev.folderName()),
					"reversed URL order must let TableTwo win: " + mRev);

			// 5. Duplicate hash inside same table returns first folder (Lv1, not Lv2)
			TableHashIndex.TableMatch mDup = TableHashIndex.lookup(dir.toString(), urls, song(dupMd5, ""));
			check(mDup != null && "TableOne".equals(mDup.tableName()) && "Lv1".equals(mDup.folderName()),
					"duplicate chart in table must keep first folder precedence: " + mDup);

			// 6. Active refresh with SAME file size & SAME mtime via TableDataAccessor.write() still invalidates!
			Path t1File;
			try (var s = Files.list(dir)) {
				t1File = s.filter(p -> p.getFileName().toString().endsWith(".bmt")).findFirst().orElseThrow();
			}
			FileTime origTime = Files.getLastModifiedTime(t1File);
			TableData td1Updated = makeTable("http://example.test/t1", "TableNew",
					makeFolder("Lv9", song(md5OnlyTable1, "")));
			accessor.write(td1Updated);
			Files.setLastModifiedTime(t1File, origTime);
			TableHashIndex.TableMatch mAfterWrite = TableHashIndex.lookup(dir.toString(), urls, song(md5OnlyTable1, ""));
			check(mAfterWrite != null && "TableNew".equals(mAfterWrite.tableName()) && "Lv9".equals(mAfterWrite.folderName()),
					"TableDataAccessor.write() must invalidate cache even under identical mtime: " + mAfterWrite);

			// 7. Corrupt/mid-write .bmt does not crash or poison cache; repairing file succeeds on next lookup
			Path broken = dir.resolve("in_flight.bmt");
			Files.writeString(broken, "corrupt-partial-gzip", StandardCharsets.UTF_8);
			long buildsBeforeCorrupt = TableHashIndex.buildCountForTest();
			TableHashIndex.TableMatch mDuringCorrupt = TableHashIndex.lookup(dir.toString(), urls, song(md5OnlyTable1, ""));
			check(mDuringCorrupt != null && "TableNew".equals(mDuringCorrupt.tableName()),
					"corrupt sibling .bmt must not break valid table lookup");
			// Next call while still corrupt must NOT serve a poisoned cached entry (re-checks until clean)
			TableHashIndex.lookup(dir.toString(), urls, song(md5OnlyTable1, ""));
			check(TableHashIndex.buildCountForTest() == buildsBeforeCorrupt + 2,
					"corrupt .bmt must prevent caching partial snapshot");

			// Finish writing the in-flight .bmt with valid table data -> builds once, caches cleanly, and serves new entry
			String t3Md5 = "5".repeat(32);
			TableData.write(broken, makeTable("http://example.test/t3", "TableThree",
					makeFolder("Lv3", song(t3Md5, ""))));
			String[] urls3 = { "http://example.test/t1", "http://example.test/t2", "http://example.test/t3" };
			long buildsAfterRepair = TableHashIndex.buildCountForTest();
			TableHashIndex.TableMatch m3a = TableHashIndex.lookup(dir.toString(), urls3, song(t3Md5, ""));
			TableHashIndex.TableMatch m3b = TableHashIndex.lookup(dir.toString(), urls3, song(t3Md5, ""));
			check(m3a != null && "TableThree".equals(m3a.tableName()) && "Lv3".equals(m3a.folderName()) && m3a.equals(m3b),
					"repaired .bmt must be indexed and served: " + m3a);
			check(TableHashIndex.buildCountForTest() == buildsAfterRepair + 1,
					"after corrupt file becomes valid, index builds once and caches cleanly");
		} finally {
			TableHashIndex.clearCacheForTest();
			deleteRecursively(dir);
		}
	}

	private static void verifyDatabaseShutdownCoordinatorRaces() throws Exception {
		// 1. Idle shutdown closes immediately & idempotently
		AtomicInteger idleCloses = new AtomicInteger();
		MainController.DatabaseShutdownCoordinator idleCoord =
				new MainController.DatabaseShutdownCoordinator(idleCloses::incrementAndGet);
		idleCoord.beginShutdown();
		idleCoord.closeIfIdle();
		idleCoord.closeIfIdle();
		check(idleCloses.get() == 1, "idle shutdown must close DB exactly once");
		check(!idleCoord.tryAcquireWorker(), "must reject new workers after beginShutdown()");

		// 2. Blocking SongUpdateThread finishes concurrently with shutdown:
		//    - must NOT close DB while update is active,
		//    - must NOT allow finishing update to acquire a new ResourceBackfill worker,
		//    - last exiting worker performs deferred close exactly once.
		AtomicInteger raceCloses = new AtomicInteger();
		MainController.DatabaseShutdownCoordinator raceCoord =
				new MainController.DatabaseShutdownCoordinator(raceCloses::incrementAndGet);
		CountDownLatch updateRunning = new CountDownLatch(1);
		CountDownLatch allowUpdateFinish = new CountDownLatch(1);
		AtomicBoolean backfillRejected = new AtomicBoolean(false);

		check(raceCoord.tryAcquireWorker(), "update acquires worker before shutdown");
		Thread fakeUpdate = new Thread(() -> {
			try {
				updateRunning.countDown();
				allowUpdateFinish.await(5, TimeUnit.SECONDS);
				// Mirrors SongUpdateThread:1094 trying to startResourceBackfill() upon completion
				backfillRejected.set(!raceCoord.tryAcquireWorker());
			} catch (InterruptedException ignored) {
			} finally {
				raceCoord.releaseWorker();
			}
		});
		fakeUpdate.start();
		check(updateRunning.await(2, TimeUnit.SECONDS), "fake update started");

		// Simulate MainController.dispose() hitting join timeout while update is still running
		raceCoord.beginShutdown();
		raceCoord.closeIfIdle();
		check(raceCloses.get() == 0, "DB must NOT close while SongUpdateThread is still active");

		// Now let fake update finish
		allowUpdateFinish.countDown();
		fakeUpdate.join(2000);
		check(!fakeUpdate.isAlive(), "fake update finished");
		check(backfillRejected.get(), "finishing SongUpdateThread must be blocked from starting ResourceBackfill during shutdown");
		check(raceCloses.get() == 1, "last exiting worker must perform deferred DB close exactly once");
		raceCoord.closeIfIdle();
		check(raceCloses.get() == 1, "subsequent closeIfIdle must remain idempotent");
	}

	private static void verifySongDatabaseProviderClosesOnSwitchAndClose() throws Exception {
		Path dir = Files.createTempDirectory("p4a2-provider-");
		try {
			Files.createDirectories(dir.resolve("player").resolve("p1"));
			Files.createDirectories(dir.resolve("player").resolve("p2"));

			GameLauncher.SongDatabaseAccessorProvider provider = new GameLauncher.SongDatabaseAccessorProvider();
			Path db1 = dir.resolve("song1.db");
			Path db2 = dir.resolve("song2.db");

			Config cfg = new Config();
			cfg.setBmsroot(new String[0]);
			cfg.setPlayerpath(dir.resolve("player").toString());
			cfg.setPlayername("p1");
			cfg.setSongpath(db1.toString());

			var acc1 = provider.get(cfg, "p1");
			check(acc1 != null, "first DB opened");
			// Switch DB path -> previous DB handle must be closed so Windows permits deleting db1 immediately
			cfg.setSongpath(db2.toString());
			var acc2 = provider.get(cfg, "p2");
			check(acc2 != null && acc2 != acc1, "second DB opened on path switch");
			Files.deleteIfExists(db1);
			check(!Files.exists(db1), "previous SQLite DB file must be unlocked & deletable after provider switch");

			// Explicit provider.close() (called from MainLoader.stop()) releases db2 handle too
			provider.close();
			Files.deleteIfExists(db2);
			check(!Files.exists(db2), "active SQLite DB file must be unlocked & deletable after provider.close()");
		} finally {
			deleteRecursively(dir);
		}
	}

	private static TableData makeTable(String url, String name, TableFolder... folders) {
		TableData td = new TableData();
		td.setUrl(url);
		td.setName(name);
		td.setFolder(folders);
		return td;
	}

	private static TableFolder makeFolder(String name, SongData... songs) {
		TableFolder tf = new TableFolder();
		tf.setName(name);
		tf.setSong(songs);
		return tf;
	}

	private static SongData song(String md5, String sha256) {
		SongData s = new SongData();
		s.setTitle("TestSong");
		s.setMd5(md5);
		s.setSha256(sha256);
		return s;
	}

	private static void deleteRecursively(Path root) throws IOException {
		try (var stream = Files.walk(root)) {
			stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
				try { Files.deleteIfExists(p); } catch (IOException ignored) {}
			});
		}
	}

	private static void check(boolean cond, String msg) {
		if (!cond) throw new AssertionError(msg);
	}
}
