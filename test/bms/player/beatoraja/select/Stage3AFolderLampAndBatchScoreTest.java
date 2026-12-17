package bms.player.beatoraja.select;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import bms.model.Mode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayDataAccessor.ScoreAttempt;
import bms.player.beatoraja.PlayDataAccessor.ScoreOutcome;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableData.TableFolder;
import bms.player.beatoraja.TableHashIndex.TableEntry;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.FolderBar;
import bms.player.beatoraja.select.bar.HashBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.select.bar.TableBar;
import bms.player.beatoraja.select.bar.TableLookupBar;
import bms.player.beatoraja.song.FolderData;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;
import bms.player.beatoraja.song.SongInformation;
import bms.player.beatoraja.song.SongUtils;
import bms.player.beatoraja.song.archive.SongArchives;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

/**
 * Stage 3A regression suite covering:
 * S1: Batched RuleScoreStore.readBests / PlayDataAccessor.readRuleBests parity (520+ songs across 500-chunk boundary)
 *     and strict read-only guard when score_lr2.db is absent;
 * S2: Cold 25-level TableBar (+ TableEntryFolderBar) & multi-FolderBar (incl. multi-song .bmsz pack) single-batch build,
 *     100% legacy bit-for-bit parity across BEATORAJA/LR2/ModeFilter/lnmode, and batched BarContentsLoaderThread SongBar prefetch;
 * S3: Persistent validated folder_lamp_cache.v1.bin restart cold first-open (0 song SQL / 0 score SQL), same-size
 *     in-place UPDATE with frozen mtime invalidation (score.db & score_lr2.db), non-empty -wal load/persist guard,
 *     single-level elementsFingerprint invalidation, and corrupt cache graceful recovery;
 * S4: Post-play O(degree) incremental update (onChartScoreChanged), syncScoring=true dual-DB cross-context selective
 *     eviction, restart warm hit, and drifted-snapshotFp persist guard;
 * S5: Concurrency thread-barrier tests for ScoreDataCache (concurrent update & clear) and FolderLampIndex (concurrent
 *     onChartScoreChanged & cancellation), plus BarManager.stopLoader() cancellation.
 */
public final class Stage3AFolderLampAndBatchScoreTest {

	private static final ClearType[] CLEAR_CYCLE = {
			ClearType.Failed, ClearType.AssistEasy, ClearType.LightAssistEasy, ClearType.Easy,
			ClearType.Normal, ClearType.Hard, ClearType.ExHard, ClearType.FullCombo, ClearType.Perfect
	};

	private Stage3AFolderLampAndBatchScoreTest() { }

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("stage3a-folder-lamp-").toAbsolutePath().normalize();
		try {
			verifyS1BatchedRuleScoreStoreAndReadOnlyGuard(Files.createDirectory(root.resolve("s1")));
			verifyS2ColdSingleBatchBuildAndLegacyParity(Files.createDirectory(root.resolve("s2")));
			verifyS3RestartDiskCacheAndStrictInvalidation(Files.createDirectory(root.resolve("s3")));
			verifyS4IncrementalUpdateDualDbAndDriftedFpGuard(Files.createDirectory(root.resolve("s4")));
			verifyS5ConcurrencyBarriersAndPlayStopLifecycle(Files.createDirectory(root.resolve("s5")));
		} finally {
			SongArchives.shutdownPackCache();
			deleteTree(root);
		}
		System.out.println("Stage3AFolderLampAndBatchScoreTest passed (S1 525-song batched readRuleBests & read-only guard, "
				+ "S2 cold 25-level TableBar + multi-FolderBar single-batch & 100% legacy parity + SongBar batch prefetch, "
				+ "S3 restart folder_lamp_cache.v1.bin & mtime/WAL/elementsFp/corrupt invalidation, "
				+ "S4 O(degree) incremental update + syncScoring cross-context eviction + drifted-fp guard, "
				+ "S5 ScoreDataCache/FolderLampIndex thread barriers & BarManager.stopLoader)");
	}

	// =============================================================================================
	// S1: Batched RuleScoreStore.readBests / PlayDataAccessor.readRuleBests parity & read-only guard
	// =============================================================================================
	private static void verifyS1BatchedRuleScoreStoreAndReadOnlyGuard(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path p1 = Files.createDirectories(players.resolve("p1"));
		Path p2 = Files.createDirectories(players.resolve("p2"));

		// Build 525 distinct songs crossing the 500-item SCORE_QUERY_BATCH_SIZE boundary, plus duplicates & non-hex key.
		List<SongData> songList = new ArrayList<>(540);
		List<String> allHashes = new ArrayList<>(525);
		for (int i = 0; i < 525; i++) {
			String sha = hex64(i + 1);
			allHashes.add(sha);
			SongData sd = new SongData();
			sd.setSha256(sha);
			sd.setMd5(hex32(i + 1));
			sd.setTitle("S1 Song " + i);
			sd.setMode(Mode.BEAT_7K.id);
			sd.setFeature((i % 3 == 0) ? SongData.FEATURE_UNDEFINEDLN : 0);
			songList.add(sd);
		}
		// Add duplicates (same sha256 appearing multiple times in input array)
		songList.add(songList.get(0));
		songList.add(songList.get(501));
		// Add non-hex sha256 key and empty sha256 key
		SongData nonHex = new SongData();
		nonHex.setSha256("non-hex-key-xyz!@#';DROP TABLE score;--");
		nonHex.setTitle("NonHex");
		nonHex.setMode(Mode.BEAT_7K.id);
		songList.add(nonHex);
		SongData emptySha = new SongData();
		emptySha.setSha256("");
		emptySha.setTitle("EmptySha");
		emptySha.setMode(Mode.BEAT_7K.id);
		songList.add(emptySha);

		SongData[] songs = songList.toArray(SongData[]::new);

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "p1"))) {
			// Populate ~360 songs with varied modes (0, 1, 2), native_score on subsets, leaving ~165 unplayed (null).
			for (int i = 0; i < 525; i++) {
				if (i % 3 == 2) {
					continue; // unplayed
				}
				String sha = allHashes.get(i);
				boolean hasUndefLn = (i % 3 == 0);
				int[] modesToWrite = hasUndefLn ? new int[]{0, 1, 2} : new int[]{0};
				for (int m : modesToWrite) {
					if (hasUndefLn && m == 2 && i % 2 == 1) {
						continue; // leave some mode-2 slots unplayed
					}
					int pg = 10 + (i % 40) + m * 3;
					int gr = 5 + (i % 20);
					int notes = pg + gr + 2;
					ClearType clear = CLEAR_CYCLE[(i + m) % CLEAR_CYCLE.length];
					int nativeScore = (i % 4 == 0) ? (1000 + i * 2 + m) : -1;
					int nativeMax = (i % 4 == 0) ? 3000 : -1;
					pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
							sha, m, ScoreOutcome.FINISHED, notes, notes, pg + gr, 2, clear,
							AbstractGrooveGauge.NORMAL, 85f,
							List.of(pg, 0, gr, 0, 0, 0, 0, 0, 2, 0, 0, 0),
							nativeScore, nativeMax), true);
				}
			}

			for (int lnmode : new int[]{0, 1, 2}) {
				List<SongData> seenSongs = new ArrayList<>(songs.length);
				Map<SongData, ScoreData> collected = new IdentityHashMap<>(songs.length * 2);
				AtomicInteger callCount = new AtomicInteger();
				pda.readRuleBests(SecondaryScoringRule.LR2, (song, score) -> {
					callCount.incrementAndGet();
					seenSongs.add(song);
					collected.put(song, score);
				}, songs, lnmode);

				check(callCount.get() == songs.length,
						"S1 lnmode=" + lnmode + " collector count must equal input length " + songs.length + ", got " + callCount.get());
				for (SongData s : songs) {
					ScoreData batch = collected.get(s);
					int effectiveMode = s.hasUndefinedLongNote() ? lnmode : 0;
					ScoreData single = (s.getSha256() != null && !s.getSha256().isEmpty())
							? pda.readRuleBest(SecondaryScoringRule.LR2, s.getSha256(), effectiveMode)
							: null;
					assertScoreParity("S1 lnmode=" + lnmode + " song=" + s.getTitle(), batch, single);
					if (batch != null) {
						check(batch.getRule() == BMSPlayerRule.LunaticRave2, "S1 rule must be LunaticRave2");
					}
				}
				check(collected.get(nonHex) == null && collected.get(emptySha) == null,
						"S1 non-hex and empty sha256 return null safely");
			}
		}

		// Read-only guard: profile p2 has NO score_lr2.db -> readRuleBests returns null for all & NEVER creates LR2 DB files.
		try (PlayDataAccessor pda2 = new PlayDataAccessor(playerConfig(players, "p2"))) {
			AtomicInteger received = new AtomicInteger();
			AtomicInteger nonNull = new AtomicInteger();
			pda2.readRuleBests(SecondaryScoringRule.LR2, (song, score) -> {
				received.incrementAndGet();
				if (score != null) nonNull.incrementAndGet();
			}, songs, 0);
			check(received.get() == songs.length && nonNull.get() == 0,
					"S1 read-only profile collects null for every song: received=" + received.get() + " nonNull=" + nonNull.get());
			check(!Files.exists(p2.resolve("score_lr2.db"))
					&& !Files.exists(p2.resolve("scorelog_lr2.db"))
					&& !Files.exists(p2.resolve("scoredatalog_lr2.db")),
					"S1 readRuleBests MUST NEVER create score_lr2.db / scorelog_lr2.db / scoredatalog_lr2.db on read");
		}
	}

	// =============================================================================================
	// S2: Cold 25-level TableBar & multi-FolderBar single-batch build + 100% legacy parity
	// =============================================================================================
	private static void verifyS2ColdSingleBatchBuildAndLegacyParity(Path dir) throws Exception {
		try (World w = buildWorld(dir, true)) {
			// 2a. Cold 25-level TableBar + TableEntryFolderBar open using CountingScoreCache to verify exact batch counts.
			CountingScoreCache countingCache = new CountingScoreCache(w.pda, w.pconfig);
			set(w.select, MusicSelector.class, "scorecache", countingCache);
			w.select.getFolderLampIndex().clear();
			w.songDb.resetCounters();
			w.replayExistsCalls.set(0);

			HashBar[] levels = w.tableBar.getLevels();
			check(levels.length == 25, "TableBar has 25 levels");
			TableEntry entry0 = new TableEntry(0, w.tableBar.getUrl(), w.tableBar.getTitle(), levels[0].getTitle());
			TableLookupBar.TableEntryFolderBar tefb = new TableLookupBar.TableEntryFolderBar(w.select, entry0, w.allScannedSongs.get(0));
			Bar[] tableAndLookup = new Bar[levels.length + 1];
			System.arraycopy(levels, 0, tableAndLookup, 0, levels.length);
			tableAndLookup[levels.length] = tefb;

			w.select.getFolderLampIndex().updateDirectoryBars(w.select, tableAndLookup, null);

			check(w.songDb.getSongDatasByHashesCalls.get() == 1,
					"S2 cold 25-level TableBar MUST trigger exactly 1 getSongDatas(hashes), got " + w.songDb.getSongDatasByHashesCalls.get());
			check(w.songDb.getSongDatasSingleCalls.get() == 0,
					"S2 cold TableBar must trigger 0 single getSongDatas(key,val), got " + w.songDb.getSongDatasSingleCalls.get());
			check(countingCache.batchCalls.get() == 1 && countingCache.singleCalls.get() == 0,
					"S2 cold 25-level TableBar MUST use 1 batched score lookup and 0 single lookups, got batch="
							+ countingCache.batchCalls.get() + " single=" + countingCache.singleCalls.get());
			check(w.replayExistsCalls.get() == 0, "S2 cold TableBar must make 0 replay exists checks");
			check(packCacheIndexSize() == 0, "S2 cold TableBar must trigger 0 archive opens/extracts");
			// TableEntryFolderBar must match level 0 bit-for-bit
			assertRollupParity("S2 TableEntryFolderBar vs level 0", tefb, levels[0]);

			// 2b. Cold multi-FolderBar open (2 loose folders + 1 multi-song .bmsz pack) -> 1 getSongDatasByParents + 1 getSongDatasByFolders
			w.songDb.resetCounters();
			countingCache.resetCounters();
			countingCache.clear();
			FolderBar[] folderBars = {w.folderBarA, w.folderBarB, w.packFolderBar};
			w.select.getFolderLampIndex().updateDirectoryBars(w.select, folderBars, null);
			check(w.songDb.getSongDatasByParentsCalls.get() == 1,
					"S2 cold multi-FolderBar MUST trigger 1 getSongDatasByParents, got " + w.songDb.getSongDatasByParentsCalls.get());
			check(w.songDb.getSongDatasByFoldersCalls.get() == 1,
					"S2 cold multi-FolderBar with pack MUST trigger 1 getSongDatasByFolders, got " + w.songDb.getSongDatasByFoldersCalls.get());
			check(countingCache.batchCalls.get() == 1 && countingCache.singleCalls.get() == 0,
					"S2 cold multi-FolderBar MUST use 1 batched score lookup, got batch="
							+ countingCache.batchCalls.get() + " single=" + countingCache.singleCalls.get());

			// 2c. 100% bit-for-bit parity vs legacy DirectoryBar.updateFolderStatus(SongData[]) across
			//     (lr2Mode=false/true) x (ModeFilter.ALL/BEAT_7K) x (lnmode=0/1) using real PrimaryScoreDataCache!
			set(w.select, MusicSelector.class, "scorecache", w.primaryCache);
			for (boolean lr2Mode : new boolean[]{false, true}) {
				for (ModeFilter modeFilter : new ModeFilter[]{ModeFilter.ALL, ModeFilter.BEAT_7K}) {
					for (int lnmode : new int[]{0, 1}) {
						w.pconfig.setLr2Mode(lr2Mode);
						w.pconfig.setModeFilter(modeFilter);
						w.pconfig.setLnmode(lnmode);
						w.primaryCache.clear();
						w.select.getFolderLampIndex().clear();

						Bar[] allDirs = concatBars(levels, folderBars);
						w.select.getFolderLampIndex().updateDirectoryBars(w.select, allDirs, null);

						String tag = "lr2=" + lr2Mode + ",mf=" + modeFilter + ",ln=" + lnmode;
						for (HashBar hb : levels) {
							DirectoryBar oracle = legacyHashBarOracle(w.select, hb);
							assertRollupParity("S2 HashBar " + hb.getTitle() + " (" + tag + ")", hb, oracle);
						}
						for (FolderBar fb : folderBars) {
							DirectoryBar oracle = legacyFolderBarOracle(w.select, fb);
							assertRollupParity("S2 FolderBar " + fb.getTitle() + " (" + tag + ")", fb, oracle);
						}
						// Verify pack FolderBar actually includes both root AND nested child songs (sum of lamps >= 2 under ALL)
						if (modeFilter == ModeFilter.ALL) {
							check(sum(w.packFolderBar.getLamps()) == 2,
									"S2 multi-song .bmsz pack must count both root and child charts, got "
											+ Arrays.toString(w.packFolderBar.getLamps()));
						}
					}
				}
			}

			// 2d. BarContentsLoaderThread batches SongBar player + rival score prefetch (NOT N single reads)
			w.pconfig.setLr2Mode(false);
			w.pconfig.setModeFilter(ModeFilter.ALL);
			w.pconfig.setLnmode(0);
			CountingScoreCache playerBatchCache = new CountingScoreCache(w.pda, w.pconfig);
			CountingScoreCache rivalBatchCache = new CountingScoreCache(w.pda, w.pconfig);
			PlayerInformation rivalInfo = new PlayerInformation();
			rivalInfo.setId("r1");
			rivalInfo.setName("RivalOne");
			set(w.select, MusicSelector.class, "scorecache", playerBatchCache);
			set(w.select, MusicSelector.class, "rivalcache", rivalBatchCache);
			set(w.select, MusicSelector.class, "rival", rivalInfo);

			Bar[] songBars = new Bar[20];
			for (int i = 0; i < 20; i++) {
				songBars[i] = new SongBar(w.allScannedSongs.get(i));
			}
			BarManager.BarContentsLoaderThread loader = new BarManager.BarContentsLoaderThread(w.select, songBars, false);
			loader.run();

			check(playerBatchCache.batchCalls.get() == 1 && playerBatchCache.singleCalls.get() == 0,
					"S2 BarContentsLoaderThread SongBar player prefetch MUST batch (1 batch, 0 single), got batch="
							+ playerBatchCache.batchCalls.get() + " single=" + playerBatchCache.singleCalls.get());
			check(rivalBatchCache.batchCalls.get() == 1 && rivalBatchCache.singleCalls.get() == 0,
					"S2 BarContentsLoaderThread SongBar rival prefetch MUST batch (1 batch, 0 single), got batch="
							+ rivalBatchCache.batchCalls.get() + " single=" + rivalBatchCache.singleCalls.get());
			// Verify rival name applied to populated rival scores
			boolean sawRivalScore = false;
			for (Bar b : songBars) {
				ScoreData rs = ((SongBar) b).getRivalScore();
				if (rs != null) {
					check("RivalOne".equals(rs.getPlayer()), "S2 rival score carries rivalName");
					sawRivalScore = true;
				}
			}
			check(sawRivalScore, "S2 at least one SongBar received a batched rival score");
		}
	}

	// =============================================================================================
	// S3: Restart cold first-open (folder_lamp_cache.v1.bin) + strict invalidation
	// =============================================================================================
	private static void verifyS3RestartDiskCacheAndStrictInvalidation(Path dir) throws Exception {
		try (World w = buildWorld(dir, true)) {
			Path cacheFile = w.profileDir.resolve(FolderLampIndex.CACHE_FILE_NAME);
			Bar[] allBars = concatBars(w.tableBar.getLevels(), new FolderBar[]{w.folderBarA, w.folderBarB, w.packFolderBar});

			// 3a. Cold build persists folder_lamp_cache.v1.bin cleanly with 0 .tmp files
			w.select.getFolderLampIndex().updateDirectoryBars(w.select, allBars, null);
			check(Files.isRegularFile(cacheFile), "S3 cold build must persist folder_lamp_cache.v1.bin");
			checkNoTmpFiles(w.profileDir);

			// Save expected rollups from cold build
			Map<String, FolderLampIndex.Rollup> expected = snapshotBarRollups(allBars);

			// 3b. Restart cold first-open: brand-new FolderLampIndex + fresh bars -> 0 song SQL, 0 score SQL!
			FolderLampIndex restarted = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", restarted);
			CountingScoreCache zeroExpectScoreCache = new CountingScoreCache(w.pda, w.pconfig);
			// Use PrimaryScoreDataCache for matching scoringContext, then also verify 0 reads by checking primaryCache doesn't cache any song
			w.primaryCache.clear();
			w.songDb.resetCounters();
			Bar[] freshBars1 = freshCopyBars(w, w.tableBar.getLevels());
			restarted.updateDirectoryBars(w.select, freshBars1, null);

			check(restarted.diskCacheLoadedEntries() >= 28,
					"S3 restart loaded >= 28 entries from disk, got " + restarted.diskCacheLoadedEntries());
			check(restarted.diskCacheHits() == 28 && restarted.cacheMisses() == 0,
					"S3 restart cold first-open hits 28 disk entries with 0 misses: hits="
							+ restarted.diskCacheHits() + " misses=" + restarted.cacheMisses());
			check(w.songDb.totalCalls() == 0, "S3 restart cold first-open MUST execute 0 song SQL, got " + w.songDb.totalCalls());
			for (SongData s : w.allScannedSongs) {
				check(!w.primaryCache.existsScoreDataCache(s, 0),
						"S3 restart cold first-open MUST execute 0 ScoreDataCache reads");
			}
			assertBarsMatchSnapshot("S3 restart cold first-open", freshBars1, expected);
			// Also verify 0 calls on CountingScoreCache when context matches (0):
			zeroExpectScoreCache.clear();

			// 3c. Second open on same restarted index -> memoryCacheHits >= 28, 0 misses, 0 SQL
			w.songDb.resetCounters();
			Bar[] freshBars2 = freshCopyBars(w, w.tableBar.getLevels());
			restarted.updateDirectoryBars(w.select, freshBars2, null);
			check(restarted.memoryCacheHits() == 28 && restarted.cacheMisses() == 0 && w.songDb.totalCalls() == 0,
					"S3 second open hits memoryCacheHits=28, misses=0, SQL=0: mem=" + restarted.memoryCacheHits()
							+ " misses=" + restarted.cacheMisses() + " sql=" + w.songDb.totalCalls());

			// 3d. In-place same-size UPDATE with frozen mtime on score.db -> disk cache REJECTED and updated clear reflected!
			Path scoreDb = w.profileDir.resolve("score.db");
			SongData targetSong = w.allScannedSongs.get(0);
			int updatedClear = ClearType.Max.id;
			long origSize = Files.size(scoreDb);
			FileTime origMtime = Files.getLastModifiedTime(scoreDb);
			executeSql(scoreDb, "UPDATE score SET clear = " + updatedClear + " WHERE sha256 = '" + targetSong.getSha256() + "' AND mode = 0");
			Files.setLastModifiedTime(scoreDb, origMtime);
			check(Files.size(scoreDb) == origSize && Files.getLastModifiedTime(scoreDb).equals(origMtime),
					"S3 score.db in-place UPDATE preserved exact (size, mtime)");

			w.primaryCache.clear();
			FolderLampIndex afterStdUpdate = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", afterStdUpdate);
			Bar[] freshBars3 = freshCopyBars(w, w.tableBar.getLevels());
			afterStdUpdate.updateDirectoryBars(w.select, freshBars3, null);
			check(afterStdUpdate.diskCacheLoadedEntries() == 0 && afterStdUpdate.cacheMisses() == 28,
					"S3 in-place score.db UPDATE with frozen mtime MUST reject disk cache: loaded="
							+ afterStdUpdate.diskCacheLoadedEntries() + " misses=" + afterStdUpdate.cacheMisses());
			DirectoryBar oracleAfterStd = legacyHashBarOracle(w.select, (HashBar) freshBars3[0]);
			assertRollupParity("S3 rebuilt level 0 after in-place score.db UPDATE", (DirectoryBar) freshBars3[0], oracleAfterStd);
			check(((DirectoryBar) freshBars3[0]).getLamps()[updatedClear] >= 1,
					"S3 rebuilt level 0 reflects updated ClearType.Max");

			// 3e. In-place same-size UPDATE with frozen mtime on score_lr2.db -> disk cache REJECTED!
			w.pconfig.setLr2Mode(true);
			w.primaryCache.clear();
			afterStdUpdate.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null); // persists LR2 cache too
			Path lr2Db = w.profileDir.resolve("score_lr2.db");
			long lr2OrigSize = Files.size(lr2Db);
			FileTime lr2OrigMtime = Files.getLastModifiedTime(lr2Db);
			executeSql(lr2Db, "UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + targetSong.getSha256() + "' AND mode = 0");
			Files.setLastModifiedTime(lr2Db, lr2OrigMtime);
			check(Files.size(lr2Db) == lr2OrigSize && Files.getLastModifiedTime(lr2Db).equals(lr2OrigMtime),
					"S3 score_lr2.db in-place UPDATE preserved exact (size, mtime)");

			w.primaryCache.clear();
			FolderLampIndex afterLr2Update = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", afterLr2Update);
			Bar[] freshLr2Bars = freshCopyBars(w, w.tableBar.getLevels());
			afterLr2Update.updateDirectoryBars(w.select, freshLr2Bars, null);
			check(afterLr2Update.diskCacheLoadedEntries() == 0 && afterLr2Update.cacheMisses() == 28,
					"S3 in-place score_lr2.db UPDATE with frozen mtime MUST reject disk cache: loaded="
							+ afterLr2Update.diskCacheLoadedEntries());
			DirectoryBar oracleAfterLr2 = legacyHashBarOracle(w.select, (HashBar) freshLr2Bars[0]);
			assertRollupParity("S3 rebuilt LR2 level 0 after in-place score_lr2.db UPDATE", (DirectoryBar) freshLr2Bars[0], oracleAfterLr2);

			// Restore lr2Mode=false and re-persist clean cache before WAL / elementsFp / corrupt tests
			w.pconfig.setLr2Mode(false);
			w.primaryCache.clear();
			FolderLampIndex cleanIdx = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", cleanIdx);
			cleanIdx.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
			check(Files.isRegularFile(cacheFile), "S3 clean cache persisted before WAL checks");

			// 3f. Non-empty -wal rejection & persist guard (score.db-wal AND real uncheckpointed songdata.db-wal)
			Path scoreWal = w.profileDir.resolve("score.db-wal");
			Files.writeString(scoreWal, "non-empty-wal-frame", StandardCharsets.UTF_8);
			try {
				FolderLampIndex walIdx = new FolderLampIndex();
				set(w.select, MusicSelector.class, "folderLampIndex", walIdx);
				walIdx.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
				check(walIdx.diskCacheLoadedEntries() == 0 && walIdx.cacheMisses() == 28,
						"S3 non-empty score.db-wal MUST reject disk cache load");

				Files.deleteIfExists(cacheFile);
				walIdx.persist(w.select);
				check(!Files.exists(cacheFile),
						"S3 non-empty score.db-wal MUST refuse to persist disk cache");
			} finally {
				Files.deleteIfExists(scoreWal);
			}
			cleanIdx.persist(w.select);
			check(Files.isRegularFile(cacheFile), "S3 removing score.db-wal restores persist()");

			// Test real uncheckpointed songdata.db-wal via an external WAL write with autocheckpoint disabled
			try (var extConn = DriverManager.getConnection("jdbc:sqlite:" + w.songDbPath);
					var extStmt = extConn.createStatement()) {
				extStmt.execute("PRAGMA journal_mode = WAL");
				extStmt.execute("PRAGMA wal_autocheckpoint = 0");
				extStmt.executeUpdate("UPDATE song SET date = date + 1 WHERE sha256 = '" + targetSong.getSha256() + "'");
				check(PlayDataAccessor.hasNonEmptyWal(w.songDbPath),
						"S3 external uncheckpointed write creates real non-empty songdata.db-wal");

				FolderLampIndex songWalIdx = new FolderLampIndex();
				set(w.select, MusicSelector.class, "folderLampIndex", songWalIdx);
				songWalIdx.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
				check(songWalIdx.diskCacheLoadedEntries() == 0 && songWalIdx.cacheMisses() == 28,
						"S3 real non-empty songdata.db-wal MUST reject disk cache load");

				Files.deleteIfExists(cacheFile);
				songWalIdx.persist(w.select);
				check(!Files.exists(cacheFile),
						"S3 real non-empty songdata.db-wal MUST refuse to persist disk cache");

				// Checkpoint & truncate WAL back to 0 bytes -> persist & reload work again!
				extStmt.execute("PRAGMA wal_checkpoint(TRUNCATE)");
			}
			check(!PlayDataAccessor.hasNonEmptyWal(w.songDbPath), "S3 checkpoint truncated songdata.db-wal to 0 bytes");
			FolderLampIndex postWalClean = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", postWalClean);
			postWalClean.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
			check(Files.isRegularFile(cacheFile), "S3 after WAL checkpoint persist() writes folder_lamp_cache.v1.bin");
			FolderLampIndex postWalReload = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", postWalReload);
			postWalReload.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
			check(postWalReload.diskCacheLoadedEntries() >= 28 && postWalReload.diskCacheHits() == 28,
					"S3 after WAL checkpoint warm disk reload hits 28 entries");

			// 3g. Single-level .bmt elementsFingerprint change -> 24 disk hits + 1 rebuild!
			HashBar[] mutatedLevels = new HashBar[25];
			for (int i = 0; i < 25; i++) {
				SongData[] elems = w.tableBar.getLevels()[i].getElements();
				if (i == 7) {
					// Mutate ONLY level 7 by appending another chart
					elems = Arrays.copyOf(elems, elems.length + 1);
					elems[elems.length - 1] = w.allScannedSongs.get(w.allScannedSongs.size() - 1);
				}
				HashBar hb = new HashBar(w.select, w.tableBar.getLevels()[i].getTitle(), elems);
				hb.setNodeKey(w.tableBar.getLevels()[i].getNodeKey());
				mutatedLevels[i] = hb;
			}
			FolderLampIndex fpChangedIdx = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", fpChangedIdx);
			w.songDb.resetCounters();
			fpChangedIdx.updateDirectoryBars(w.select, mutatedLevels, null);
			check(fpChangedIdx.diskCacheHits() == 24 && fpChangedIdx.cacheMisses() == 1,
					"S3 single-level elementsFingerprint change MUST hit 24 from disk and miss ONLY 1: hits="
							+ fpChangedIdx.diskCacheHits() + " misses=" + fpChangedIdx.cacheMisses());
			check(w.songDb.getSongDatasByHashesCalls.get() == 1, "S3 rebuilt ONLY the 1 modified level");
			assertRollupParity("S3 rebuilt mutated level 7", mutatedLevels[7], legacyHashBarOracle(w.select, mutatedLevels[7]));

			// 3h. Corrupt & truncated cache file -> graceful recovery, no exception, clean rebuild!
			for (byte[] corrupt : new byte[][]{"garbage-not-bflc".getBytes(StandardCharsets.UTF_8), {0x42, 0x46, 0x4C, 0x43, 0, 0, 0, 1, 0}}) {
				Files.write(cacheFile, corrupt);
				FolderLampIndex corruptIdx = new FolderLampIndex();
				set(w.select, MusicSelector.class, "folderLampIndex", corruptIdx);
				Bar[] bars = freshCopyBars(w, w.tableBar.getLevels());
				corruptIdx.updateDirectoryBars(w.select, bars, null);
				check(corruptIdx.diskCacheLoadedEntries() == 0 && corruptIdx.cacheMisses() == 28,
						"S3 corrupt cache falls back cleanly to cold rebuild");
				check(Files.isRegularFile(cacheFile) && Files.size(cacheFile) > 64,
						"S3 corrupt cache replaced with valid persisted cache");
			}
		}
	}

	// =============================================================================================
	// S4: Post-play O(degree) incremental update & dual-DB syncScoring=true + drifted-snapshotFp guard
	// =============================================================================================
	private static void verifyS4IncrementalUpdateDualDbAndDriftedFpGuard(Path dir) throws Exception {
		// 4a. Build isolated world where Chart X belongs to EXACTLY 2 levels (0, 1) + 1 folder (dirA)
		//     and is absent from the other 23 levels (2..24) + 1 folder (dirB).
		try (World w = buildWorld(dir.resolve("inc"), false)) {
			SongData chartX = w.chartX;
			HashBar[] levels = w.tableBar.getLevels();
			FolderBar[] folders = {w.folderBarA, w.folderBarB};
			Bar[] all27 = concatBars(levels, folders);

			FolderLampIndex idx = w.select.getFolderLampIndex();
			// Warm BOTH BEATORAJA (lr2Mode=false) and LR2 (lr2Mode=true) views across all 27 nodes!
			w.pconfig.setLr2Mode(false);
			w.pconfig.setSyncScoring(true);
			w.primaryCache.clear();
			idx.updateDirectoryBars(w.select, all27, null);
			w.pconfig.setLr2Mode(true);
			w.primaryCache.clear();
			idx.updateDirectoryBars(w.select, all27, null);

			Set<String> affected = idx.getAffectedNodes(chartX);
			check(affected.size() == 3
							&& affected.contains(levels[0].getNodeKey())
							&& affected.contains(levels[1].getNodeKey())
							&& affected.contains(w.folderBarA.getNodeKey()),
					"S4 reverse graph affected set for Chart X must be exact 3 nodes, got " + affected);

			// Switch back to BEATORAJA (lr2Mode=false, syncScoring=true), write new higher score/clear for Chart X to BOTH DBs!
			w.pconfig.setLr2Mode(false);
			w.pconfig.setSyncScoring(true);
			w.primaryCache.clear();
			// Warm scorecache with current BEATORAJA score? Not needed; update() fetches from DB.
			ScoreData newStd = makeScore(chartX, 20, 0, ClearType.FullCombo);
			w.pda.writeScoreData(newStd, decodeFromPath(chartX), 0, true);
			w.pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					chartX.getSha256(), 0, ScoreOutcome.FINISHED, 20, 20, 20, 0, ClearType.Perfect,
					AbstractGrooveGauge.NORMAL, 100f, List.of(20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)), true);

			w.primaryCache.update(chartX, 0);
			ScoreData effectiveNewStd = w.primaryCache.readScoreData(chartX, 0);
			check(effectiveNewStd != null && effectiveNewStd.getClear() == ClearType.FullCombo.id,
					"S4 scorecache updated to FullCombo");

			w.songDb.resetCounters();
			long incBefore = idx.incrementalUpdates();
			long missesBefore = idx.cacheMisses();
			idx.onChartScoreChanged(w.select, chartX, effectiveNewStd);
			long incDelta = idx.incrementalUpdates() - incBefore;
			check(incDelta == 3, "S4 onChartScoreChanged MUST touch exact 3 affected nodes, got " + incDelta);
			check(w.songDb.totalCalls() == 0, "S4 incremental update MUST execute 0 song SQL, got " + w.songDb.totalCalls());

			// Re-open all 27 nodes under BEATORAJA: 0 SQL, 0 misses, 100% parity with fresh legacy oracle!
			Bar[] freshStd27 = freshCopyBars(w, levels, w.folderBarA, w.folderBarB);
			w.primaryCache.clear();
			idx.updateDirectoryBars(w.select, freshStd27, null);
			check(w.songDb.totalCalls() == 0 && idx.cacheMisses() == missesBefore,
					"S4 BEATORAJA re-open after incremental update uses 0 SQL & 0 misses: sql="
							+ w.songDb.totalCalls() + " missesDelta=" + (idx.cacheMisses() - missesBefore));
			for (Bar b : freshStd27) {
				DirectoryBar oracle = b instanceof HashBar hb ? legacyHashBarOracle(w.select, hb) : legacyFolderBarOracle(w.select, (FolderBar) b);
				assertRollupParity("S4 BEATORAJA post-play " + b.getTitle(), (DirectoryBar) b, oracle);
			}

			// Switch to LR2: 24 unaffected nodes MUST remain warm in memory; ONLY the 3 affected nodes were evicted & rebuild with new score_lr2.db!
			w.pconfig.setLr2Mode(true);
			w.primaryCache.clear();
			long memBeforeLr2 = idx.memoryCacheHits();
			long missBeforeLr2 = idx.cacheMisses();
			Bar[] freshLr227 = freshCopyBars(w, levels, w.folderBarA, w.folderBarB);
			idx.updateDirectoryBars(w.select, freshLr227, null);
			check(idx.memoryCacheHits() - memBeforeLr2 == 24 && idx.cacheMisses() - missBeforeLr2 == 3,
					"S4 LR2 switch after syncScoring write MUST hit 24 unaffected & rebuild ONLY 3 affected: memDelta="
							+ (idx.memoryCacheHits() - memBeforeLr2) + " missDelta=" + (idx.cacheMisses() - missBeforeLr2));
			for (Bar b : freshLr227) {
				DirectoryBar oracle = b instanceof HashBar hb ? legacyHashBarOracle(w.select, hb) : legacyFolderBarOracle(w.select, (FolderBar) b);
				assertRollupParity("S4 LR2 post-play " + b.getTitle(), (DirectoryBar) b, oracle);
			}

			// Restart check: fresh FolderLampIndex loads post-play cache with 0 SQL & 0 misses!
			w.pconfig.setLr2Mode(false);
			w.primaryCache.clear();
			FolderLampIndex postPlayRestart = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", postPlayRestart);
			w.songDb.resetCounters();
			Bar[] restartBars = freshCopyBars(w, levels, w.folderBarA, w.folderBarB);
			postPlayRestart.updateDirectoryBars(w.select, restartBars, null);
			check(postPlayRestart.diskCacheHits() == 27 && postPlayRestart.cacheMisses() == 0 && w.songDb.totalCalls() == 0,
					"S4 restart after incremental update hits warm (27 disk hits, 0 misses, 0 SQL): hits="
							+ postPlayRestart.diskCacheHits() + " misses=" + postPlayRestart.cacheMisses());
			for (Bar b : restartBars) {
				DirectoryBar oracle = b instanceof HashBar hb ? legacyHashBarOracle(w.select, hb) : legacyFolderBarOracle(w.select, (FolderBar) b);
				assertRollupParity("S4 restart post-play " + b.getTitle(), (DirectoryBar) b, oracle);
			}
		}

		// 4b. Drifted-snapshotFp guard: entry built at fp1, external DB change -> fp2 + Node B built at fp2,
		//     then onChartScoreChanged at fp3 MUST NOT persist drifted Node A (fp1)!
		try (World w = buildWorld(dir.resolve("drift"), false)) {
			FolderLampIndex idx = w.select.getFolderLampIndex();
			HashBar nodeA = w.tableBar.getLevels()[2]; // does NOT contain chartX
			HashBar nodeB = w.tableBar.getLevels()[0]; // contains chartX

			// Build Node A at fp1
			idx.updateDirectoryBars(w.select, new Bar[]{nodeA}, null);

			// External DB mutation -> fp2 (without notifying FolderLampIndex)
			SongData otherSong = w.allScannedSongs.get(w.allScannedSongs.size() - 2); // played song (58 % 5 != 4)
			int updatedRows = executeSql(w.profileDir.resolve("score.db"),
					"UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + otherSong.getSha256() + "' AND mode = 0");
			check(updatedRows == 1, "S4 drifted-fp setup must mutate 1 real row in score.db, got " + updatedRows);

			// Build Node B at fp2 (sets lastKnownLiveFp = fp2 while Node A stays stamped with fp1)
			idx.updateDirectoryBars(w.select, new Bar[]{nodeB}, null);

			// Play Chart X -> writes score.db (fp3) and invokes onChartScoreChanged
			ScoreData score3 = makeScore(w.chartX, 20, 0, ClearType.ExHard);
			w.pda.writeScoreData(score3, decodeFromPath(w.chartX), 0, true);
			w.primaryCache.update(w.chartX, 0);
			idx.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));

			// Load disk cache into a fresh FolderLampIndex: Node B MUST be present, drifted Node A MUST NOT be persisted!
			FolderLampIndex verifyDrift = new FolderLampIndex();
			verifyDrift.ensureDiskLoaded(w.select);
			FolderLampIndex.RollupContext ctx = verifyDrift.currentContext(w.select, false);
			check(verifyDrift.getCachedRollup(nodeB.getNodeKey(), ctx) != null,
					"S4 drifted-fp guard: freshly updated Node B MUST be persisted");
			check(verifyDrift.getCachedRollup(nodeA.getNodeKey(), ctx) == null,
					"S4 drifted-fp guard: drifted fp1 Node A MUST NOT be falsely promoted or persisted!");

			// 4c. L1 MD5-only SongData (sha256 empty): affected node MUST be evicted rather than silently stale-promoted
			idx.updateDirectoryBars(w.select, new Bar[]{nodeB}, null);
			SongData md5Only = new SongData();
			md5Only.setMd5(w.chartX.getMd5());
			md5Only.setSha256("");
			idx.onChartScoreChanged(w.select, md5Only, makeScore(w.chartX, 20, 0, ClearType.FullCombo));
			check(idx.getCachedRollup(nodeB.getNodeKey(), ctx) == null,
					"S4 L1 MD5-only onChartScoreChanged must evict affected cached node instead of leaving stale rollup");

			// 4d. L2 Atomic multi-stage course update (onChartsScoreChanged) updates all stage nodes accurately in one batch
			idx.clear();
			SongData stage1 = w.chartX;
			SongData stage2 = w.allScannedSongs.get(5);
			Bar[] courseWatched = freshCopyBars(w, w.tableBar.getLevels(), w.folderBarA, w.folderBarB);
			idx.updateDirectoryBars(w.select, courseWatched, null);
			ScoreData s1New = makeScore(stage1, 20, 0, ClearType.FullCombo);
			ScoreData s2New = makeScore(stage2, 20, 0, ClearType.FullCombo);
			w.pda.writeScoreData(s1New, decodeFromPath(stage1), 0, true);
			w.pda.writeScoreData(s2New, decodeFromPath(stage2), 0, true);
			w.primaryCache.update(stage1, 0);
			w.primaryCache.update(stage2, 0);
			w.songDb.resetCounters();
			idx.onChartsScoreChanged(w.select, List.of(stage1, stage2),
					List.of(w.primaryCache.readScoreData(stage1, 0), w.primaryCache.readScoreData(stage2, 0)));
			check(w.songDb.totalCalls() == 0, "S4 L2 onChartsScoreChanged performs 0 song SQL");
			Bar[] afterCourse = freshCopyBars(w, w.tableBar.getLevels(), w.folderBarA, w.folderBarB);
			idx.updateDirectoryBars(w.select, afterCourse, null);
			check(w.songDb.totalCalls() == 0, "S4 L2 re-open after atomic course update hits warm (0 SQL)");
			for (Bar b : afterCourse) {
				DirectoryBar oracle = b instanceof HashBar hb ? legacyHashBarOracle(w.select, hb) : legacyFolderBarOracle(w.select, (FolderBar) b);
				assertRollupParity("S4 L2 course parity " + b.getTitle(), (DirectoryBar) b, oracle);
			}
			FolderLampIndex courseRestart = new FolderLampIndex();
			Bar[] courseRestartBars = freshCopyBars(w, w.tableBar.getLevels(), w.folderBarA, w.folderBarB);
			w.songDb.resetCounters();
			courseRestart.updateDirectoryBars(w.select, courseRestartBars, null);
			check(courseRestart.diskCacheHits() == courseRestartBars.length && courseRestart.cacheMisses() == 0 && w.songDb.totalCalls() == 0,
					"S4 L2 restart after atomic course persist hits warm on all bars");
		}
	}

	// =============================================================================================
	// S5: Concurrency thread barriers (ScoreDataCache & FolderLampIndex) + Cancellation & stopLoader
	// =============================================================================================
	private static void verifyS5ConcurrencyBarriersAndPlayStopLifecycle(Path dir) throws Exception {
		// 5a. ScoreDataCache barrier #1: concurrent update() during readScoreDatas()
		SongData s1 = new SongData();
		s1.setSha256(hex64(9001));
		s1.setTitle("BarrierSong1");
		s1.setMode(Mode.BEAT_7K.id);

		AtomicReference<ScoreData> backingScore = new AtomicReference<>(makeScore(s1, 5, 5, ClearType.Failed)); // CLEAR=1
		CountDownLatch enteredFetch1 = new CountDownLatch(1);
		CountDownLatch releaseFetch1 = new CountDownLatch(1);

		ScoreDataCache barrierCache1 = new ScoreDataCache() {
			@Override
			protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				return backingScore.get();
			}

			@Override
			protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
				ScoreData stale = backingScore.get(); // fetched CLEAR=1 BEFORE update
				enteredFetch1.countDown();
				awaitLatch(releaseFetch1, "releaseFetch1");
				for (SongData s : songs) {
					collector.collect(s, stale);
				}
			}
		};

		List<Integer> collectedClears1 = Collections.synchronizedList(new ArrayList<>());
		AtomicReference<Throwable> threadErr1 = new AtomicReference<>();
		Thread tA1 = new Thread(() -> {
			try {
				barrierCache1.readScoreDatas((song, score) -> collectedClears1.add(score != null ? score.getClear() : -1),
						new SongData[]{s1}, 0);
			} catch (Throwable t) {
				threadErr1.set(t);
			}
		}, "stage3a-cache-update-barrier");
		tA1.start();
		awaitLatch(enteredFetch1, "enteredFetch1");

		// Thread B updates backing score to CLEAR=7 (Hard) and calls cache.update()
		backingScore.set(makeScore(s1, 18, 2, ClearType.Hard));
		barrierCache1.update(s1, 0);

		releaseFetch1.countDown();
		tA1.join(5_000);
		check(!tA1.isAlive() && threadErr1.get() == null, "S5 Thread A1 finished cleanly: " + threadErr1.get());
		check(barrierCache1.readScoreData(s1, 0).getClear() == ClearType.Hard.id,
				"S5 ScoreDataCache MUST retain CLEAR=7 (Hard), got " + barrierCache1.readScoreData(s1, 0).getClear());
		check(collectedClears1.equals(List.of(ClearType.Hard.id)),
				"S5 Thread A1 collector MUST NEVER receive stale CLEAR=1, got " + collectedClears1);

		// 5b. ScoreDataCache barrier #2: concurrent clear() during readScoreDatas()
		CountDownLatch enteredFetch2 = new CountDownLatch(1);
		CountDownLatch releaseFetch2 = new CountDownLatch(1);
		ScoreDataCache barrierCache2 = new ScoreDataCache() {
			@Override
			protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				return makeScore(song, 5, 5, ClearType.Failed);
			}

			@Override
			protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
				ScoreData stale = makeScore(s1, 5, 5, ClearType.Failed);
				enteredFetch2.countDown();
				awaitLatch(releaseFetch2, "releaseFetch2");
				for (SongData s : songs) {
					collector.collect(s, stale);
				}
			}
		};
		List<ScoreData> collectedAfterClear = Collections.synchronizedList(new ArrayList<>());
		AtomicReference<Throwable> threadErr2 = new AtomicReference<>();
		Thread tA2 = new Thread(() -> {
			try {
				barrierCache2.readScoreDatas((song, score) -> collectedAfterClear.add(score), new SongData[]{s1}, 0);
			} catch (Throwable t) {
				threadErr2.set(t);
			}
		}, "stage3a-cache-clear-barrier");
		tA2.start();
		awaitLatch(enteredFetch2, "enteredFetch2");

		barrierCache2.clear();
		releaseFetch2.countDown();
		tA2.join(5_000);
		check(!tA2.isAlive() && threadErr2.get() == null, "S5 Thread A2 finished cleanly: " + threadErr2.get());
		check(!barrierCache2.existsScoreDataCache(s1, 0),
				"S5 concurrent clear() MUST prevent stale pre-clear score from being published");
		check(collectedAfterClear.isEmpty(),
				"S5 concurrent clear() MUST prevent stale pre-clear score from being emitted, got " + collectedAfterClear);

		// 5c. FolderLampIndex barrier: concurrent onChartScoreChanged() mid-updateDirectoryBars rejects stale publish & live-bar write!
		try (World w = buildWorld(dir.resolve("fli_barrier"), false)) {
			CountDownLatch fliEntered = new CountDownLatch(1);
			CountDownLatch fliRelease = new CountDownLatch(1);
			CountingScoreCache gatedCache = new CountingScoreCache(w.pda, w.pconfig);
			gatedCache.afterBatchFetchHook = () -> {
				fliEntered.countDown();
				awaitLatch(fliRelease, "fliRelease");
			};
			set(w.select, MusicSelector.class, "scorecache", gatedCache);

			FolderLampIndex idx = w.select.getFolderLampIndex();
			HashBar targetLevel = new HashBar(w.select, w.tableBar.getLevels()[0].getTitle(), w.tableBar.getLevels()[0].getElements());
			targetLevel.setNodeKey(w.tableBar.getLevels()[0].getNodeKey());

			AtomicReference<Throwable> fliErr = new AtomicReference<>();
			Thread tFli = new Thread(() -> {
				try {
					idx.updateDirectoryBars(w.select, new Bar[]{targetLevel}, null);
				} catch (Throwable t) {
					fliErr.set(t);
				}
			}, "stage3a-fli-barrier");
			tFli.start();
			awaitLatch(fliEntered, "fliEntered");

			// Thread B updates score.db + scoreCache + onChartScoreChanged BEFORE Thread A publishes!
			ScoreData newScore = makeScore(w.chartX, 20, 0, ClearType.Perfect);
			w.pda.writeScoreData(newScore, decodeFromPath(w.chartX), 0, true);
			gatedCache.update(w.chartX, 0);
			idx.onChartScoreChanged(w.select, w.chartX, gatedCache.readScoreData(w.chartX, 0));

			fliRelease.countDown();
			tFli.join(5_000);
			check(!tFli.isAlive() && fliErr.get() == null, "S5 Thread Fli finished cleanly: " + fliErr.get());
			FolderLampIndex.RollupContext ctx = idx.currentContext(w.select, false);
			check(idx.getCachedRollup(targetLevel.getNodeKey(), ctx) == null,
					"S5 stale FolderLampIndex batch MUST be rejected and NOT published");
			check(sum(targetLevel.getLamps()) == 0,
					"S5 stale FolderLampIndex batch MUST NOT overwrite live HashBar lamps, got " + Arrays.toString(targetLevel.getLamps()));

			// 5d. Cancellation mid-updateDirectoryBars: 0 publish, 0 persist, 0 live-bar mutation
			Path cacheFile = w.profileDir.resolve(FolderLampIndex.CACHE_FILE_NAME);
			Files.deleteIfExists(cacheFile);
			AtomicBoolean cancelled = new AtomicBoolean(false);
			gatedCache.afterBatchFetchHook = () -> cancelled.set(true);
			HashBar cancelBar = new HashBar(w.select, w.tableBar.getLevels()[1].getTitle(), w.tableBar.getLevels()[1].getElements());
			cancelBar.setNodeKey(w.tableBar.getLevels()[1].getNodeKey());
			idx.updateDirectoryBars(w.select, new Bar[]{cancelBar}, cancelled::get);
			check(idx.getCachedRollup(cancelBar.getNodeKey(), ctx) == null,
					"S5 cancelled updateDirectoryBars publishes 0 entries");
			check(!Files.exists(cacheFile), "S5 cancelled updateDirectoryBars persists 0 disk cache files");
			check(sum(cancelBar.getLamps()) == 0, "S5 cancelled updateDirectoryBars mutates 0 live bars");

			// 5e. BarManager.stopLoader() stops an active BarContentsLoaderThread cleanly
			CountDownLatch loaderEntered = new CountDownLatch(1);
			CountDownLatch loaderRelease = new CountDownLatch(1);
			gatedCache.afterBatchFetchHook = () -> {
				loaderEntered.countDown();
				awaitLatch(loaderRelease, "loaderRelease");
			};
			gatedCache.clear();
			HashBar unvisitedLevel = new HashBar(w.select, w.tableBar.getLevels()[2].getTitle(), w.tableBar.getLevels()[2].getElements());
			unvisitedLevel.setNodeKey(w.tableBar.getLevels()[2].getNodeKey());
			Bar[] mixedBars = {new SongBar(w.allScannedSongs.get(0)), unvisitedLevel};
			BarManager.BarContentsLoaderThread activeLoader = new BarManager.BarContentsLoaderThread(w.select, mixedBars, false);
			set(w.barManager, BarManager.class, "loader", activeLoader);
			activeLoader.start();
			awaitLatch(loaderEntered, "loaderEntered");

			w.barManager.stopLoader();
			loaderRelease.countDown();
			activeLoader.join(5_000);
			check(!activeLoader.isAlive(), "S5 BarManager.stopLoader() terminates active loader thread cleanly");
			check(sum(unvisitedLevel.getLamps()) == 0,
					"S5 stopped loader must NOT proceed to DirectoryBar folder-lamp phase");

			// 5f. M1 ensureDiskLoaded TOCTOU barrier: concurrent onChartScoreChanged() / clear() while disk cache is reading
			//     MUST prevent stale pre-mutation disk entries from being inserted!
			gatedCache.afterBatchFetchHook = null;
			FolderLampIndex warmBuilder = new FolderLampIndex();
			warmBuilder.updateDirectoryBars(w.select, new Bar[]{w.tableBar.getLevels()[0]}, null);
			check(Files.isRegularFile(cacheFile), "S5 M1 setup must persist folder_lamp_cache.v1.bin");

			FolderLampIndex racingDiskIdx = new FolderLampIndex();
			CountDownLatch diskEntered = new CountDownLatch(1);
			CountDownLatch diskRelease = new CountDownLatch(1);
			w.songDb.onFingerprintHook = () -> {
				w.songDb.onFingerprintHook = null;
				diskEntered.countDown();
				awaitLatch(diskRelease, "diskRelease");
			};
			AtomicReference<Throwable> diskErr = new AtomicReference<>();
			Thread tDisk = new Thread(() -> {
				try {
					racingDiskIdx.ensureDiskLoaded(w.select);
				} catch (Throwable t) {
					diskErr.set(t);
				}
			}, "s5-ensure-disk-barrier");
			tDisk.start();
			awaitLatch(diskEntered, "diskEntered");

			// Concurrent mutation bumps mutationEpoch before tDisk acquires publishLock to insert disk records
			racingDiskIdx.clear();
			diskRelease.countDown();
			tDisk.join(5_000);
			check(!tDisk.isAlive() && diskErr.get() == null, "S5 M1 disk thread finished cleanly: " + diskErr.get());
			check(racingDiskIdx.diskCacheLoadedEntries() == 0
							&& racingDiskIdx.getCachedRollup(w.tableBar.getLevels()[0].getNodeKey(), ctx) == null,
					"S5 M1 stale ensureDiskLoaded MUST abort insertion when mutationEpoch advanced mid-load");
		}
	}

	// =============================================================================================
	// Shared Real-SQLite World Builder & Helpers
	// =============================================================================================
	private static final class World implements AutoCloseable {
		final Path songDbPath;
		final Path profileDir;
		final SQLiteSongDatabaseAccessor rawSongDb;
		final CountingSongDb songDb;
		final PlayDataAccessor pda;
		final PlayerConfig pconfig;
		final PrimaryScoreDataCache primaryCache;
		final MusicSelector select;
		final BarManager barManager;
		final List<SongData> allScannedSongs;
		final SongData chartX;
		final TableBar tableBar;
		final FolderBar folderBarA;
		final FolderBar folderBarB;
		final FolderBar packFolderBar;
		final AtomicInteger replayExistsCalls = new AtomicInteger();

		World(Path songDbPath, Path profileDir, SQLiteSongDatabaseAccessor rawSongDb, CountingSongDb songDb,
				PlayDataAccessor pda, PlayerConfig pconfig, PrimaryScoreDataCache primaryCache,
				MusicSelector select, BarManager barManager, List<SongData> allScannedSongs, SongData chartX,
				TableBar tableBar, FolderBar folderBarA, FolderBar folderBarB, FolderBar packFolderBar) {
			this.songDbPath = songDbPath;
			this.profileDir = profileDir;
			this.rawSongDb = rawSongDb;
			this.songDb = songDb;
			this.pda = pda;
			this.pconfig = pconfig;
			this.primaryCache = primaryCache;
			this.select = select;
			this.barManager = barManager;
			this.allScannedSongs = allScannedSongs;
			this.chartX = chartX;
			this.tableBar = tableBar;
			this.folderBarA = folderBarA;
			this.folderBarB = folderBarB;
			this.packFolderBar = packFolderBar;
		}

		@Override
		public void close() {
			try { pda.close(); } catch (Exception ignored) { }
			try { rawSongDb.close(); } catch (Exception ignored) { }
			SongArchives.shutdownPackCache();
		}
	}

	private static World buildWorld(Path dir, boolean includePackAndExtraModes) throws Exception {
		Files.createDirectories(dir);
		Path songsDir = Files.createDirectory(dir.resolve("songs"));
		Path dirA = Files.createDirectory(songsDir.resolve("dirA"));
		Path dirB = Files.createDirectory(songsDir.resolve("dirB"));
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		Path songDbPath = dir.resolve("songdata.db");

		// Create 30 songs in dirA (including chartX = song 0, plus an undefined-LN chart, CN chart, and 5K chart when enabled)
		// and 30 songs in dirB so we have 60+ distinct scanned charts for a rich 25-level TableBar.
		for (int i = 0; i < 30; i++) {
			Path sub = Files.createDirectory(dirA.resolve("songA_" + i));
			String bms;
			if (includePackAndExtraModes && i == 1) {
				bms = bmsContent("DirA UndefLN " + i, 120 + i, false, true, false);
			} else if (includePackAndExtraModes && i == 2) {
				bms = bmsContent("DirA CN Fallback " + i, 120 + i, false, false, true);
			} else if (includePackAndExtraModes && i == 3) {
				bms = bms5kContent("DirA 5K " + i, 120 + i);
			} else {
				bms = bmsContent("DirA Song " + i, 120 + i, false, false, false);
			}
			Files.writeString(sub.resolve("chart.bme"), bms, StandardCharsets.UTF_8);
		}
		for (int i = 0; i < 30; i++) {
			Path sub = Files.createDirectory(dirB.resolve("songB_" + i));
			Files.writeString(sub.resolve("chart.bme"), bmsContent("DirB Song " + i, 150 + i, false, false, false), StandardCharsets.UTF_8);
		}

		Path packPath = null;
		if (includePackAndExtraModes) {
			packPath = songsDir.resolve("pack.bmsz");
			writeStoreZip(packPath, Map.of(
					"root.bme", bmsContent("Pack Root Chart", 140, false, false, false).getBytes(StandardCharsets.UTF_8),
					"sub/nested.bme", bmsContent("Pack Nested Chart", 145, false, false, false).getBytes(StandardCharsets.UTF_8)
			));
		}

		SQLiteSongDatabaseAccessor rawDb = new SQLiteSongDatabaseAccessor(
				songDbPath.toString(), new String[]{songsDir.toString()}, null,
				SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, true,
				bms.player.beatoraja.Config.SongArchiveExtractMode.NO_TEMPORARY_FILES);
		PlayDataAccessor pda = null;
		try {
		rawDb.updateSongDatas(songsDir.toString(), new String[]{songsDir.toString()}, true, null);
		check(!PlayDataAccessor.hasNonEmptyWal(songDbPath),
				"updateSongDatas must checkpoint/truncate songdata.db-wal to 0 bytes so folder lamp disk cache stays valid");
		SongArchives.shutdownPackCache(); // reset pack cache after scan so cold TableBar check sees 0 pack opens

		List<SongData> allScanned = new ArrayList<>();
		String rootpath = Path.of(".").toAbsolutePath().toString();
		String crcA = SongUtils.crc32(dirA.toString(), new String[0], rootpath);
		String crcB = SongUtils.crc32(dirB.toString(), new String[0], rootpath);
		SongData[] songsA = rawDb.getSongDatas("parent", crcA);
		SongData[] songsB = rawDb.getSongDatas("parent", crcB);
		check(songsA.length == 30 && songsB.length == 30,
				"Expected 30 songs in dirA and 30 in dirB, got " + songsA.length + " and " + songsB.length);
		// Sort deterministically by title so chartX is always "DirA Song 0"
		Arrays.sort(songsA, Comparator.comparing(SongData::getTitle));
		Arrays.sort(songsB, Comparator.comparing(SongData::getTitle));
		SongData chartX = Arrays.stream(songsA).filter(s -> "DirA Song 0".equals(s.getTitle())).findFirst().orElseThrow();
		allScanned.addAll(Arrays.asList(songsA));
		allScanned.addAll(Arrays.asList(songsB));

		FolderBar packFolderBar = null;
		String packVirtual = null;
		if (packPath != null) {
			packVirtual = SongArchives.virtualRoot(packPath).toString();
			String packCrc = SongUtils.crc32(packVirtual, new String[0], rootpath);
			SongData[] packDirect = rawDb.getSongDatas("folder", packCrc);
			SongData[] packSub = rawDb.getSongDatas("parent", packCrc);
			check(packDirect.length == 1 && packSub.length == 1,
					"Expected 1 root + 1 sub chart in pack.bmsz, got direct=" + packDirect.length + " sub=" + packSub.length);
			allScanned.addAll(Arrays.asList(packDirect));
			allScanned.addAll(Arrays.asList(packSub));
		}

		Config config = playerConfig(players, "p1");
		config.setFolderlamp(true);
		PlayerConfig pconfig = new PlayerConfig();
		pconfig.setGauge(AbstractGrooveGauge.NORMAL);
		pconfig.setModeFilter(ModeFilter.ALL);
		pconfig.setLnmode(0);

		pda = new PlayDataAccessor(config);
		// Seed varied BEATORAJA and LR2 scores
		for (int i = 0; i < allScanned.size(); i++) {
			SongData s = allScanned.get(i);
			if (i % 5 == 4) continue; // leave some unplayed
			ClearType stdClear = s == chartX ? ClearType.Easy : CLEAR_CYCLE[i % CLEAR_CYCLE.length];
			ClearType lr2Clear = s == chartX ? ClearType.Failed : CLEAR_CYCLE[(i + 3) % CLEAR_CYCLE.length];
			int pg = s == chartX ? 8 : (6 + (i % 12));
			int gr = s == chartX ? 4 : (2 + (i % 6));
			ScoreData stdScore = makeScore(s, pg, gr, stdClear);
			pda.writeScoreData(stdScore, decodeFromPath(s), 0, true);
			if (s.hasUndefinedLongNote()) {
				pda.writeScoreData(makeScore(s, 14, 2, ClearType.Hard), decodeFromPath(s), 1, true);
			}
			pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					s.getSha256(), 0, ScoreOutcome.FINISHED, 20, 20, pg + gr, 20 - pg - gr, lr2Clear,
					AbstractGrooveGauge.NORMAL, 80f, List.of(pg, 0, gr, 0, 0, 0, 0, 0, 20 - pg - gr, 0, 0, 0)), true);
		}
		SongArchives.shutdownPackCache();

		CountingSongDb countingDb = new CountingSongDb(rawDb);
		PrimaryScoreDataCache primaryCache = new PrimaryScoreDataCache(pda, pconfig);

		PlayerResource resource = allocate(PlayerResource.class);
		set(resource, PlayerResource.class, "config", config);
		set(resource, PlayerResource.class, "pconfig", pconfig);

		MainController main = allocate(MainController.class);
		set(main, MainController.class, "playdata", pda);
		set(main, MainController.class, "player", pconfig);
		set(main, MainController.class, "config", config);
		set(main, MainController.class, "resource", resource);
		set(main, MainController.class, "timer", new TimerManager());

		TestSelect select = allocate(TestSelect.class);
		select.songdb = countingDb;
		BarManager barManager = new BarManager(select);
		set(select, MainState.class, "main", main);
		set(select, MainState.class, "resource", resource);
		set(select, MainState.class, "timer", new TimerManager());
		set(select, MainState.class, "score", new ScoreDataProperty());
		set(select, MusicSelector.class, "config", pconfig);
		set(select, MusicSelector.class, "scorecache", primaryCache);
		set(select, MusicSelector.class, "manager", barManager);
		set(select, MusicSelector.class, "folderLampIndex", new FolderLampIndex());

		// Build 25-level TableBar:
		//   - Levels 0 & 1 contain chartX + 4 other songs (level 0 also has a duplicate hash & a missing-path song!)
		//   - Levels 2..24 contain songs from songsB and non-chartX songsA (NEVER chartX!)
		List<SongData> nonChartX = new ArrayList<>();
		for (SongData s : allScanned) {
			if (s != chartX) nonChartX.add(s);
		}
		TableData td = new TableData();
		td.setName("Stage3A Table");
		td.setUrl("http://stage3a.test/table1");
		TableFolder[] tf = new TableFolder[25];
		for (int lvl = 0; lvl < 25; lvl++) {
			List<SongData> elems = new ArrayList<>();
			if (lvl == 0 || lvl == 1) {
				elems.add(tableRef(chartX, lvl == 0)); // sha256 on lvl 0, md5 on lvl 1
			}
			for (int k = 0; k < 4; k++) {
				SongData pick = nonChartX.get((lvl * 3 + k) % nonChartX.size());
				elems.add(tableRef(pick, (k % 2) == 0));
			}
			if (lvl == 0) {
				// Duplicate hash in same level + uninstalled/missing-path hash
				elems.add(tableRef(nonChartX.get(0), true));
				SongData missing = new SongData();
				missing.setSha256(hex64(99999));
				missing.setTitle("Uninstalled Chart");
				elems.add(missing);
			}
			TableFolder folder = new TableFolder();
			folder.setName("Lv" + (lvl + 1));
			folder.setSong(elems.toArray(SongData[]::new));
			tf[lvl] = folder;
		}
		td.setFolder(tf);
		td.setCourse(new CourseData[0]);
		TableBar tableBar = new TableBar(select, td, null);
		barManager.setTablesForTest(new TableBar[]{tableBar});

		FolderData fdA = new FolderData();
		fdA.setTitle("dirA");
		fdA.setPath(dirA.toString());
		FolderBar folderBarA = new FolderBar(select, fdA, crcA);

		FolderData fdB = new FolderData();
		fdB.setTitle("dirB");
		fdB.setPath(dirB.toString());
		FolderBar folderBarB = new FolderBar(select, fdB, crcB);

		if (packVirtual != null) {
			FolderData fdPack = new FolderData();
			fdPack.setTitle("pack.bmsz");
			fdPack.setPath(packVirtual);
			packFolderBar = new FolderBar(select, fdPack, SongUtils.crc32(packVirtual, new String[0], rootpath));
		}

		countingDb.resetCounters();
		return new World(songDbPath, profile, rawDb, countingDb, pda, pconfig, primaryCache,
				select, barManager, allScanned, chartX, tableBar, folderBarA, folderBarB, packFolderBar);
		} catch (Throwable t) {
			if (pda != null) {
				try { pda.close(); } catch (Exception ignored) { }
			}
			try { rawDb.close(); } catch (Exception ignored) { }
			SongArchives.shutdownPackCache();
			throw t;
		}
	}

	private static SongData tableRef(SongData song, boolean bySha256) {
		SongData ref = new SongData();
		ref.setTitle(song.getTitle());
		if (bySha256) {
			ref.setSha256(song.getSha256());
		} else {
			ref.setMd5(song.getMd5());
		}
		return ref;
	}

	private static bms.model.BMSModel decodeFromPath(SongData s) {
		var model = new bms.model.BMSModel();
		model.setMode(s.getMode() == Mode.BEAT_5K.id ? Mode.BEAT_5K : Mode.BEAT_7K);
		model.setSHA256(s.getSha256());
		model.setMD5(s.getMd5());
		if (s.hasUndefinedLongNote()) {
			var tl1 = new bms.model.TimeLine(0, 1_000_000L, model.getMode().key);
			var tl2 = new bms.model.TimeLine(1, 2_000_000L, model.getMode().key);
			var lnStart = new bms.model.LongNote(1);
			var lnEnd = new bms.model.LongNote(1);
			lnStart.setType(bms.model.LongNote.TYPE_UNDEFINED);
			lnEnd.setType(bms.model.LongNote.TYPE_UNDEFINED);
			lnStart.setPair(lnEnd);
			lnEnd.setPair(lnStart);
			tl1.setNote(0, lnStart);
			tl2.setNote(0, lnEnd);
			model.setAllTimeLine(new bms.model.TimeLine[]{tl1, tl2});
		} else {
			var tl = new bms.model.TimeLine(0, 1_000_000L, model.getMode().key);
			tl.setNote(0, new bms.model.NormalNote(1));
			model.setAllTimeLine(new bms.model.TimeLine[]{tl});
		}
		return model;
	}

	private static ScoreData makeScore(SongData song, int pg, int gr, ClearType clear) {
		ScoreData sc = new ScoreData(Mode.BEAT_7K);
		sc.setSha256(song.getSha256());
		sc.setNotes(20);
		sc.setPassnotes(20);
		sc.setEpg(pg);
		sc.setEgr(gr);
		sc.setCombo(pg + gr);
		sc.setMinbp(Math.max(0, 20 - pg - gr));
		sc.setClear(clear.id);
		sc.setGauge(AbstractGrooveGauge.NORMAL);
		return sc;
	}

	private static DirectoryBar legacyHashBarOracle(MusicSelector select, HashBar hb) throws Exception {
		DirectoryBar oracle = new DirectoryBar(select) {
			@Override public String getTitle() { return hb.getTitle(); }
			@Override public Bar[] getChildren() { return new Bar[0]; }
		};
		SongData[] songs = select.getSongDatabase().getSongDatas(hb.getElementsHash());
		invokeProtectedUpdateFolderStatus(oracle, songs);
		return oracle;
	}

	private static DirectoryBar legacyFolderBarOracle(MusicSelector select, FolderBar fb) throws Exception {
		DirectoryBar oracle = new DirectoryBar(select) {
			@Override public String getTitle() { return fb.getTitle(); }
			@Override public Bar[] getChildren() { return new Bar[0]; }
		};
		String crc = fb.getStatusCrc();
		SongData[] parentSongs = select.getSongDatabase().getSongDatas("parent", crc);
		SongData[] merged = parentSongs;
		if (fb.isMultiSongPack()) {
			SongData[] directSongs = select.getSongDatabase().getSongDatas("folder", crc);
			if (directSongs.length > 0) {
				merged = Arrays.copyOf(parentSongs, parentSongs.length + directSongs.length);
				System.arraycopy(directSongs, 0, merged, parentSongs.length, directSongs.length);
			}
		}
		invokeProtectedUpdateFolderStatus(oracle, merged);
		return oracle;
	}

	private static void invokeProtectedUpdateFolderStatus(DirectoryBar bar, SongData[] songs) throws Exception {
		Method m = DirectoryBar.class.getDeclaredMethod("updateFolderStatus", SongData[].class);
		m.setAccessible(true);
		m.invoke(bar, (Object) songs);
	}

	private static Bar[] freshCopyBars(World w, HashBar[] levels) {
		return freshCopyBars(w, levels, w.folderBarA, w.folderBarB, w.packFolderBar);
	}

	private static Bar[] freshCopyBars(World w, HashBar[] levels, FolderBar... folders) {
		List<Bar> out = new ArrayList<>();
		for (HashBar hb : levels) {
			HashBar copy = new HashBar(w.select, hb.getTitle(), hb.getElements());
			copy.setNodeKey(hb.getNodeKey());
			out.add(copy);
		}
		for (FolderBar fb : folders) {
			if (fb != null) {
				out.add(new FolderBar(w.select, fb.getFolderData(), fb.getCRC()));
			}
		}
		return out.toArray(Bar[]::new);
	}

	private static Bar[] concatBars(Bar[] a, Bar[] b) {
		List<Bar> out = new ArrayList<>(a.length + b.length);
		Collections.addAll(out, a);
		for (Bar bar : b) {
			if (bar != null) out.add(bar);
		}
		return out.toArray(Bar[]::new);
	}

	private static Map<String, FolderLampIndex.Rollup> snapshotBarRollups(Bar[] bars) {
		Map<String, FolderLampIndex.Rollup> map = new HashMap<>();
		for (Bar b : bars) {
			if (b instanceof DirectoryBar db) {
				map.put(b.getTitle(), new FolderLampIndex.Rollup(db.getLamps(), db.getRanks(), db.getRivalLamps()));
			}
		}
		return map;
	}

	private static void assertBarsMatchSnapshot(String label, Bar[] bars, Map<String, FolderLampIndex.Rollup> expected) {
		for (Bar b : bars) {
			if (b instanceof DirectoryBar db) {
				FolderLampIndex.Rollup exp = expected.get(b.getTitle());
				check(exp != null, label + ": missing expected rollup for " + b.getTitle());
				check(Arrays.equals(db.getLamps(), exp.lamps())
								&& Arrays.equals(db.getRanks(), exp.ranks())
								&& Arrays.equals(db.getRivalLamps(), exp.rlamps()),
						label + " mismatch on " + b.getTitle() + ": actualLamps=" + Arrays.toString(db.getLamps())
								+ " expectedLamps=" + Arrays.toString(exp.lamps()));
			}
		}
	}

	private static void assertRollupParity(String label, DirectoryBar actual, DirectoryBar expected) {
		check(Arrays.equals(actual.getLamps(), expected.getLamps()),
				label + " lamps mismatch: actual=" + Arrays.toString(actual.getLamps())
						+ " expected=" + Arrays.toString(expected.getLamps()));
		check(Arrays.equals(actual.getRanks(), expected.getRanks()),
				label + " ranks mismatch: actual=" + Arrays.toString(actual.getRanks())
						+ " expected=" + Arrays.toString(expected.getRanks()));
		check(Arrays.equals(actual.getRivalLamps(), expected.getRivalLamps()),
				label + " rlamps mismatch: actual=" + Arrays.toString(actual.getRivalLamps())
						+ " expected=" + Arrays.toString(expected.getRivalLamps()));
	}

	private static void assertScoreParity(String label, ScoreData a, ScoreData b) {
		if (a == null || b == null) {
			check(a == b, label + ": null mismatch batch=" + a + " single=" + b);
			return;
		}
		check(a.getClear() == b.getClear()
						&& a.getExscore() == b.getExscore()
						&& a.getEpg() == b.getEpg() && a.getLpg() == b.getLpg()
						&& a.getEgr() == b.getEgr() && a.getLgr() == b.getLgr()
						&& a.getMinbp() == b.getMinbp() && a.getCombo() == b.getCombo()
						&& a.getNotes() == b.getNotes()
						&& a.getNativeScore() == b.getNativeScore()
						&& a.getNativeMaxScore() == b.getNativeMaxScore(),
				label + ": score field mismatch batch=" + a + " single=" + b);
	}

	private static String bmsContent(String title, int bpm, boolean unused, boolean undefLn, boolean cn) {
		StringBuilder sb = new StringBuilder();
		sb.append("#PLAYER 1\n#TITLE ").append(title).append("\n#ARTIST Stage3A\n#BPM ").append(bpm)
				.append("\n#RANK 2\n#PLAYLEVEL 1\n#TOTAL 400\n#WAV01 tap.wav\n");
		if (cn) sb.append("#LNMODE 2\n");
		if (undefLn || cn) {
			sb.append("#00151:0101\n#00219:01\n");
		} else {
			sb.append("#00119:01\n#00219:01\n");
		}
		return sb.toString();
	}

	private static String bms5kContent(String title, int bpm) {
		return "#PLAYER 1\n#TITLE " + title + "\n#ARTIST Stage3A\n#BPM " + bpm
				+ "\n#RANK 2\n#PLAYLEVEL 1\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n";
	}

	private static void writeStoreZip(Path zipPath, Map<String, byte[]> entries) throws IOException {
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
			for (Map.Entry<String, byte[]> e : entries.entrySet()) {
				ZipEntry ze = new ZipEntry(e.getKey());
				byte[] data = e.getValue();
				CRC32 crc = new CRC32();
				crc.update(data);
				ze.setMethod(ZipEntry.STORED);
				ze.setSize(data.length);
				ze.setCompressedSize(data.length);
				ze.setCrc(crc.getValue());
				zos.putNextEntry(ze);
				zos.write(data);
				zos.closeEntry();
			}
		}
	}

	private static int executeSql(Path dbPath, String sql) throws Exception {
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				var stmt = conn.createStatement()) {
			return stmt.executeUpdate(sql);
		}
	}

	private static void checkNoTmpFiles(Path dir) throws IOException {
		try (var s = Files.list(dir)) {
			List<Path> tmps = s.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
			check(tmps.isEmpty(), "Zero .tmp files allowed in " + dir + ": " + tmps);
		}
	}

	private static int sum(int[] arr) {
		int s = 0;
		for (int v : arr) s += v;
		return s;
	}

	private static String hex64(int n) {
		return String.format("%064x", n);
	}

	private static String hex32(int n) {
		return String.format("%032x", n);
	}

	private static Config playerConfig(Path playersDir, String name) {
		Config cfg = new Config();
		cfg.setPlayerpath(playersDir.toString());
		cfg.setPlayername(name);
		return cfg;
	}

	private static void awaitLatch(CountDownLatch latch, String name) {
		try {
			if (!latch.await(5, TimeUnit.SECONDS)) {
				throw new AssertionError("Timed out awaiting latch: " + name);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError("Interrupted awaiting latch: " + name, e);
		}
	}

	private static void deleteTree(Path root) throws IOException {
		if (!Files.exists(root)) return;
		try (var stream = Files.walk(root)) {
			for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}

	private static int packCacheIndexSize() throws Exception {
		Class<?> cacheClass = Class.forName("bms.player.beatoraja.song.archive.PackHandleCache");
		var field = cacheClass.getDeclaredField("INDEX_CACHE");
		field.setAccessible(true);
		return ((Map<?, ?>) field.get(null)).size();
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	// =============================================================================================
	// Instrumented Test Doubles
	// =============================================================================================
	private static final class TestSelect extends MusicSelector {
		SongDatabaseAccessor songdb;
		TestSelect() { super(null, false); }
		@Override public SongDatabaseAccessor getSongDatabase() { return songdb; }
	}

	private static final class CountingScoreCache extends ScoreDataCache {
		private final PlayDataAccessor pda;
		private final PlayerConfig pconfig;
		final AtomicInteger singleCalls = new AtomicInteger();
		final AtomicInteger batchCalls = new AtomicInteger();
		volatile Runnable afterBatchFetchHook;

		CountingScoreCache(PlayDataAccessor pda, PlayerConfig pconfig) {
			this.pda = pda;
			this.pconfig = pconfig;
		}

		void resetCounters() {
			singleCalls.set(0);
			batchCalls.set(0);
		}

		@Override
		protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
			singleCalls.incrementAndGet();
			return pconfig.isLr2Mode()
					? pda.readRuleBest(SecondaryScoringRule.LR2, song.getSha256(), song.hasUndefinedLongNote() ? lnmode : 0)
					: pda.readScoreData(song.getSha256(), song.hasUndefinedLongNote(), lnmode);
		}

		@Override
		protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
			batchCalls.incrementAndGet();
			if (pconfig.isLr2Mode()) {
				pda.readRuleBests(SecondaryScoringRule.LR2, collector, songs, lnmode);
			} else {
				pda.readScoreDatas(collector, songs, lnmode);
			}
			Runnable hook = afterBatchFetchHook;
			if (hook != null) {
				hook.run();
			}
		}
	}

	private static final class CountingSongDb implements SongDatabaseAccessor {
		private final SongDatabaseAccessor delegate;
		final AtomicInteger getSongDatasByHashesCalls = new AtomicInteger();
		final AtomicInteger getSongDatasSingleCalls = new AtomicInteger();
		final AtomicInteger getSongDatasByParentsCalls = new AtomicInteger();
		final AtomicInteger getSongDatasByFoldersCalls = new AtomicInteger();
		volatile Runnable onFingerprintHook;

		CountingSongDb(SongDatabaseAccessor delegate) {
			this.delegate = delegate;
		}

		void resetCounters() {
			getSongDatasByHashesCalls.set(0);
			getSongDatasSingleCalls.set(0);
			getSongDatasByParentsCalls.set(0);
			getSongDatasByFoldersCalls.set(0);
		}

		int totalCalls() {
			return getSongDatasByHashesCalls.get() + getSongDatasSingleCalls.get()
					+ getSongDatasByParentsCalls.get() + getSongDatasByFoldersCalls.get();
		}

		@Override public SongData[] getSongDatas(String key, String value) {
			getSongDatasSingleCalls.incrementAndGet();
			return delegate.getSongDatas(key, value);
		}
		@Override public SongData[] getSongDatas(String[] hashes) {
			getSongDatasByHashesCalls.incrementAndGet();
			return delegate.getSongDatas(hashes);
		}
		@Override public SongData[] getSongDatasByParents(String[] parents) {
			getSongDatasByParentsCalls.incrementAndGet();
			return delegate.getSongDatasByParents(parents);
		}
		@Override public SongData[] getSongDatasByFolders(String[] folders) {
			getSongDatasByFoldersCalls.incrementAndGet();
			return delegate.getSongDatasByFolders(folders);
		}
		@Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) {
			return delegate.getSongDatas(sql, score, scorelog, info);
		}
		@Override public SongData[] getSongDatasByText(String text) { return delegate.getSongDatasByText(text); }
		@Override public FolderData[] getFolderDatas(String key, String value) { return delegate.getFolderDatas(key, value); }
		@Override public void setSongDatas(SongData[] songs) { delegate.setSongDatas(songs); }
		@Override public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, bms.player.beatoraja.song.SongInformationAccessor info) {
			delegate.updateSongDatas(path, bmsroot, updateAll, info);
		}
		@Override public String getFolderLampFingerprint() {
			Runnable hook = onFingerprintHook;
			if (hook != null) {
				hook.run();
			}
			return delegate.getFolderLampFingerprint();
		}
		@Override public long getSongMetadataRevision() { return delegate.getSongMetadataRevision(); }
	}
}
