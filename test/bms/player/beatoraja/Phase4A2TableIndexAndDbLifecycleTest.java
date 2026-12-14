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
		verifyDuplicateUrlMatchesReadAllTraversalOrder();
		verifyDatabaseShutdownCoordinatorRaces();
		verifyTableUpdateAndCloseCompletedWait();
		verifyForceExitDeferredOnTimeoutAndInterrupt();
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

	/**
	 * Verifies D2 T54 (#review #24): TableHashIndex preserves Files.list() traversal order
	 * (matching TableDataAccessor.readAll()) when duplicate-URL/duplicate-hash table files exist.
	 */
	private static void verifyDuplicateUrlMatchesReadAllTraversalOrder() throws Exception {
		Path dir = Files.createTempDirectory("p4a2-dup-url-");
		try {
			TableHashIndex.clearCacheForTest();
			String sharedUrl = "http://dup.example.test/table";
			String sharedMd5 = "7".repeat(32);

			// Create multiple files with non-lexicographical creation order (z before a before m)
			// sharing the exact same URL and chart hash but distinct table names.
			TableData.write(dir.resolve("z_first.bmt"), makeTable(sharedUrl, "TableZ",
					makeFolder("LvZ", song(sharedMd5, ""))));
			TableData.write(dir.resolve("a_second.bmt"), makeTable(sharedUrl, "TableA",
					makeFolder("LvA", song(sharedMd5, ""))));
			TableData.write(dir.resolve("m_third.json"), makeTable(sharedUrl, "TableM",
					makeFolder("LvM", song(sharedMd5, ""))));

			TableDataAccessor legacyAccessor = new TableDataAccessor(dir.toString());
			TableData[] legacyAll = legacyAccessor.readAll();
			String expectedFirstTable = null;
			String expectedFirstFolder = null;
			for (TableData td : legacyAll) {
				if (sharedUrl.equals(td.getUrl())) {
					expectedFirstTable = td.getName();
					expectedFirstFolder = td.getFolder()[0].getName();
					break;
				}
			}
			check(expectedFirstTable != null, "legacy readAll() must find duplicate-URL table");

			TableHashIndex.TableMatch actual = TableHashIndex.lookup(
					dir.toString(), new String[] { sharedUrl }, song(sharedMd5, ""));
			check(actual != null
					&& expectedFirstTable.equals(actual.tableName())
					&& expectedFirstFolder.equals(actual.folderName()),
					"TableHashIndex must match legacy readAll() exact first-hit order: expected="
							+ expectedFirstTable + "/" + expectedFirstFolder + " actual=" + actual);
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

	/**
	 * Verifies D2 T54 (#review #22/#24):
	 * 1) TableUpdateThread shutdown-first: slow network fetch does NOT block shutdown, and late result
	 *    is discarded with 0 DB touches once beginShutdown() ran.
	 * 2) TableUpdateThread result-first + slow closeAction: shutdown waits not only for activeWorkers==0
	 *    but until closeAction actually finishes (closeCompleted==true), preventing System.exit mid-close.
	 */
	private static void verifyTableUpdateAndCloseCompletedWait() throws Exception {
		// Timing 1: Shutdown happens while remote table fetch is still in flight -> instant close, late apply discarded
		AtomicInteger closes1 = new AtomicInteger();
		AtomicInteger dbTouches1 = new AtomicInteger();
		MainController.DatabaseShutdownCoordinator coord1 =
				new MainController.DatabaseShutdownCoordinator(closes1::incrementAndGet);
		CountDownLatch networkEntered = new CountDownLatch(1);
		CountDownLatch allowNetworkReturn = new CountDownLatch(1);
		AtomicBoolean applied1 = new AtomicBoolean(true);

		Thread slowNetWorker = new Thread(() -> {
			networkEntered.countDown();
			try {
				allowNetworkReturn.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			}
			TableData lateTd = makeTable("http://net.test/t", "LateTable",
					makeFolder("Lv1", song("4".repeat(32), "")));
			boolean ok = MainController.applyTableUpdate(coord1, lateTd, dbTouches1::incrementAndGet);
			applied1.set(ok);
		});
		slowNetWorker.start();
		check(networkEntered.await(2, TimeUnit.SECONDS), "slow network thread started");

		long t0 = System.nanoTime();
		coord1.beginShutdown();
		coord1.closeIfIdle();
		boolean completed1 = coord1.awaitCloseCompleted(1000L);
		long elapsedMs1 = (System.nanoTime() - t0) / 1_000_000L;
		check(completed1 && elapsedMs1 < 250, "shutdown must NOT block on remote table fetch: elapsedMs=" + elapsedMs1);
		check(closes1.get() == 1 && coord1.isCloseCompleted(), "DB must close immediately while network fetch is idle");

		allowNetworkReturn.countDown();
		slowNetWorker.join(2000);
		check(!applied1.get() && dbTouches1.get() == 0,
				"late table fetch returning after shutdown must be discarded with 0 DB touches");

		// Timing 2: Table apply acquired permit BEFORE shutdown, AND closeAction itself takes time ->
		//           awaitCloseCompleted must wait until closeAction finishes (not merely activeWorkers==0).
		CountDownLatch applyEntered = new CountDownLatch(1);
		CountDownLatch allowApplyFinish = new CountDownLatch(1);
		CountDownLatch closeEntered = new CountDownLatch(1);
		CountDownLatch allowCloseFinish = new CountDownLatch(1);
		AtomicInteger closes2 = new AtomicInteger();
		AtomicInteger dbTouches2 = new AtomicInteger();
		AtomicBoolean shutdownDone = new AtomicBoolean(false);

		MainController.DatabaseShutdownCoordinator coord2 = new MainController.DatabaseShutdownCoordinator(() -> {
			closes2.incrementAndGet();
			closeEntered.countDown();
			try {
				allowCloseFinish.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			}
		});

		TableData td2 = makeTable("http://net.test/t2", "InFlightTable",
				makeFolder("Lv1", song("6".repeat(32), "")));
		Thread applyWorker = new Thread(() -> MainController.applyTableUpdate(coord2, td2, () -> {
			dbTouches2.incrementAndGet();
			applyEntered.countDown();
			try {
				allowApplyFinish.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			}
		}));
		applyWorker.start();
		check(applyEntered.await(2, TimeUnit.SECONDS), "table apply entered DB phase");

		Thread shutdownThread = new Thread(() -> {
			coord2.beginShutdown();
			coord2.closeIfIdle();
			boolean ok = coord2.awaitCloseCompleted(3000L);
			if (ok) {
				shutdownDone.set(true);
			}
		});
		shutdownThread.start();
		Thread.sleep(60);
		check(closes2.get() == 0 && !shutdownDone.get(),
				"close must not start and shutdown must wait while table apply is active");

		// Release table apply -> worker enters closeAction (activeWorkers is now 0, but closeAction still running!)
		allowApplyFinish.countDown();
		check(closeEntered.await(2, TimeUnit.SECONDS), "last exiting worker must start closeAction");
		Thread.sleep(80);
		check(!shutdownDone.get() && !coord2.isCloseCompleted(),
				"awaitCloseCompleted must NOT return before closeAction finishes (prevents System.exit mid-close)");

		// Release closeAction -> shutdownThread now completes cleanly
		allowCloseFinish.countDown();
		applyWorker.join(2000);
		shutdownThread.join(2000);
		check(shutdownDone.get() && coord2.isCloseCompleted(), "shutdown must complete once closeAction returns");
		check(closes2.get() == 1 && dbTouches2.get() == 1,
				"closeAction must run once and in-flight apply must finish cleanly");
	}

	/**
	 * Verifies D2 T62 (#review #29-#32):
	 * 1) Normal synchronous path: when closeCompleted==true, exitAfterDatabaseShutdown fires once synchronously
	 *    and ignores duplicate registrations.
	 * 2) Timeout path (exitCode=0): awaitCloseCompleted(80) times out with closeCompleted==false;
	 *    exitAfterDatabaseShutdown defers exit onto a non-daemon waiter thread (keeping JVM alive even for
	 *    daemon ResourceBackfill), never invokes fakeExit before closeAction returns, and fires exactly once
	 *    with exitCode=0 strictly after closeAction finishes.
	 * 3) Interrupt path (exitCode=1): interrupted caller returns false immediately from awaitCloseCompleted(5000);
	 *    exitAfterDatabaseShutdown defers exit cleanly, survives a spurious interrupt on the waiter thread without
	 *    premature exit or busy-spin, and fires exactly once with exitCode=1 strictly after closeAction finishes.
	 */
	private static void verifyForceExitDeferredOnTimeoutAndInterrupt() throws Exception {
		// 1. Already closed -> synchronous single invocation
		AtomicInteger syncExits = new AtomicInteger();
		AtomicInteger syncCode = new AtomicInteger(-1);
		Thread[] syncCaller = new Thread[1];
		MainController.DatabaseShutdownCoordinator syncCoord = new MainController.DatabaseShutdownCoordinator(() -> {});
		syncCoord.beginShutdown();
		syncCoord.closeIfIdle();
		Thread syncWaiter = GameLauncher.exitAfterDatabaseShutdown(syncCoord, 0, code -> {
			syncExits.incrementAndGet();
			syncCode.set(code);
			syncCaller[0] = Thread.currentThread();
		});
		// Duplicate registration must be ignored
		GameLauncher.exitAfterDatabaseShutdown(syncCoord, 42, code -> syncExits.incrementAndGet());
		check(syncWaiter == null && syncExits.get() == 1 && syncCode.get() == 0 && syncCaller[0] == Thread.currentThread(),
				"already-closed forceExit must execute once synchronously on caller thread");

		// 2. Timeout path: slow closeAction exceeds 80ms budget -> non-daemon waiter defers exit until close returns
		CountDownLatch releaseWorkerT = new CountDownLatch(1);
		CountDownLatch closeEnteredT = new CountDownLatch(1);
		CountDownLatch releaseCloseT = new CountDownLatch(1);
		CountDownLatch exitFiredT = new CountDownLatch(1);
		AtomicBoolean closeReturnedT = new AtomicBoolean(false);
		AtomicInteger exitCountT = new AtomicInteger();
		AtomicInteger exitCodeT = new AtomicInteger(-1);
		AtomicBoolean exitSawCloseReturnedT = new AtomicBoolean(false);

		MainController.DatabaseShutdownCoordinator timeoutCoord = new MainController.DatabaseShutdownCoordinator(() -> {
			closeEnteredT.countDown();
			try {
				releaseCloseT.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			}
			closeReturnedT.set(true);
		});
		check(timeoutCoord.tryAcquireWorker(), "acquire worker for timeout test");
		Thread workerT = new Thread(() -> {
			try {
				releaseWorkerT.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			} finally {
				timeoutCoord.releaseWorker();
			}
		});
		workerT.setDaemon(true); // mirrors daemon ResourceBackfill
		workerT.start();

		timeoutCoord.beginShutdown();
		timeoutCoord.closeIfIdle();
		check(!timeoutCoord.awaitCloseCompleted(80L), "awaitCloseCompleted must time out while worker holds permit");
		check(!timeoutCoord.isCloseCompleted(), "closeCompleted must still be false after timeout");

		Thread waiterT = GameLauncher.exitAfterDatabaseShutdown(timeoutCoord, 0, code -> {
			exitSawCloseReturnedT.set(closeReturnedT.get() && timeoutCoord.isCloseCompleted());
			exitCodeT.set(code);
			exitCountT.incrementAndGet();
			exitFiredT.countDown();
		});
		// Duplicate call must not schedule a second exit
		check(GameLauncher.exitAfterDatabaseShutdown(timeoutCoord, 77, code -> exitCountT.incrementAndGet()) == null,
				"duplicate exitAfterDatabaseShutdown must be ignored");
		check(waiterT != null && !waiterT.isDaemon(),
				"deferred exit waiter must be non-daemon to protect daemon ResourceBackfill close");

		releaseWorkerT.countDown();
		check(closeEnteredT.await(2, TimeUnit.SECONDS), "closeAction started by daemon worker");
		Thread.sleep(80);
		check(exitCountT.get() == 0, "fakeExit must NOT fire before closeAction returns");

		releaseCloseT.countDown();
		check(exitFiredT.await(2, TimeUnit.SECONDS), "fakeExit must fire once closeAction completes");
		waiterT.join(1000);
		workerT.join(1000);
		check(exitCountT.get() == 1 && exitCodeT.get() == 0 && exitSawCloseReturnedT.get(),
				"timeout path must invoke fakeExit exactly once with code 0 strictly after closeAction returned");

		// 3. Interrupt path: caller interrupted during awaitCloseCompleted -> preserves exitCode=1, survives waiter interrupt
		CountDownLatch releaseWorkerI = new CountDownLatch(1);
		CountDownLatch closeEnteredI = new CountDownLatch(1);
		CountDownLatch releaseCloseI = new CountDownLatch(1);
		CountDownLatch exitFiredI = new CountDownLatch(1);
		AtomicBoolean closeReturnedI = new AtomicBoolean(false);
		AtomicInteger exitCountI = new AtomicInteger();
		AtomicInteger exitCodeI = new AtomicInteger(-1);
		AtomicBoolean exitSawCloseReturnedI = new AtomicBoolean(false);
		AtomicBoolean callerReturnedFalse = new AtomicBoolean(false);
		AtomicBoolean callerPreservedInterrupt = new AtomicBoolean(false);
		Thread[] waiterRefI = new Thread[1];

		MainController.DatabaseShutdownCoordinator intCoord = new MainController.DatabaseShutdownCoordinator(() -> {
			closeEnteredI.countDown();
			try {
				releaseCloseI.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			}
			closeReturnedI.set(true);
		});
		check(intCoord.tryAcquireWorker(), "acquire worker for interrupt test");
		Thread workerI = new Thread(() -> {
			try {
				releaseWorkerI.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			} finally {
				intCoord.releaseWorker();
			}
		});
		workerI.start();

		Thread interruptedCaller = new Thread(() -> {
			intCoord.beginShutdown();
			intCoord.closeIfIdle();
			Thread.currentThread().interrupt();
			boolean ok = intCoord.awaitCloseCompleted(5000L);
			callerReturnedFalse.set(!ok);
			callerPreservedInterrupt.set(Thread.currentThread().isInterrupted());
			Thread.interrupted(); // clear before test finishes
			waiterRefI[0] = GameLauncher.exitAfterDatabaseShutdown(intCoord, 1, code -> {
				exitSawCloseReturnedI.set(closeReturnedI.get() && intCoord.isCloseCompleted());
				exitCodeI.set(code);
				exitCountI.incrementAndGet();
				exitFiredI.countDown();
			});
		});
		long ti0 = System.nanoTime();
		interruptedCaller.start();
		interruptedCaller.join(2000);
		long elapsedIntMs = (System.nanoTime() - ti0) / 1_000_000L;
		check(elapsedIntMs < 500 && callerReturnedFalse.get() && callerPreservedInterrupt.get(),
				"interrupted awaitCloseCompleted must return false quickly while preserving interrupt flag");
		check(waiterRefI[0] != null && !waiterRefI[0].isDaemon(), "interrupt path must hand off to non-daemon waiter");

		// Spurious interrupt on the waiter thread must NOT fire exit early or busy-spin
		waiterRefI[0].interrupt();
		Thread.sleep(60);
		check(exitCountI.get() == 0 && waiterRefI[0].isAlive(),
				"waiter thread must handle interrupt without premature exit");

		releaseWorkerI.countDown();
		check(closeEnteredI.await(2, TimeUnit.SECONDS), "closeAction started on interrupt path");
		Thread.sleep(60);
		check(exitCountI.get() == 0, "fakeExit must NOT fire while closeAction is still running");

		releaseCloseI.countDown();
		check(exitFiredI.await(2, TimeUnit.SECONDS), "fakeExit must fire after closeAction returns on interrupt path");
		waiterRefI[0].join(1000);
		workerI.join(1000);
		check(exitCountI.get() == 1 && exitCodeI.get() == 1 && exitSawCloseReturnedI.get(),
				"interrupt path must invoke fakeExit exactly once with code 1 strictly after closeAction returned");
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
