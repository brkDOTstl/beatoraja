package bms.player.beatoraja.select;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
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
import bms.player.beatoraja.ScoreDatabaseAccessor.KeyPressCount;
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
			verifyD2T408HardeningRepros(Files.createDirectory(root.resolve("d2_t408")));
		} finally {
			SongArchives.shutdownPackCache();
			deleteTree(root);
		}
		System.out.println("Stage3AFolderLampAndBatchScoreTest passed (S1 565-song single-pass >500 batched readRuleBests & read-only guard, "
				+ "S2 cold 25-level TableBar + multi-FolderBar single-batch & 100% legacy parity + SongBar batch prefetch, "
				+ "S3 restart folder_lamp_cache.v1.bin & mtime/WAL/elementsFp/corrupt invalidation, "
				+ "S4 O(degree) incremental update + syncScoring cross-context eviction + drifted-fp guard, "
				+ "S5 ScoreDataCache/FolderLampIndex thread barriers & BarManager.stopLoader, "
				+ "D2 T408 #260/#262/#264/#266 hardening repros)");
	}

	// =============================================================================================
	// S1: Batched RuleScoreStore.readBests / PlayDataAccessor.readRuleBests parity & read-only guard
	// =============================================================================================
	private static void verifyS1BatchedRuleScoreStoreAndReadOnlyGuard(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path p1 = Files.createDirectories(players.resolve("p1"));
		Path p2 = Files.createDirectories(players.resolve("p2"));

		// Build 525 non-LN songs (crossing SCORE_QUERY_BATCH_SIZE=500 in ONE single pass!) + 40 undefined-LN songs,
		// plus duplicates & non-hex/empty sha256 keys.
		final int nonLnCount = 525;
		final int undefLnCount = 40;
		final int distinctCount = nonLnCount + undefLnCount;
		List<SongData> songList = new ArrayList<>(distinctCount + 8);
		List<String> allHashes = new ArrayList<>(distinctCount);
		for (int i = 0; i < distinctCount; i++) {
			String sha = hex64(i + 1);
			allHashes.add(sha);
			SongData sd = new SongData();
			sd.setSha256(sha);
			sd.setMd5(hex32(i + 1));
			sd.setTitle("S1 Song " + i);
			sd.setMode(Mode.BEAT_7K.id);
			sd.setFeature((i >= nonLnCount) ? SongData.FEATURE_UNDEFINEDLN : 0);
			songList.add(sd);
		}
		// Add duplicates (same sha256 appearing multiple times in input array)
		songList.add(songList.get(0));
		songList.add(songList.get(524)); // 525th non-LN song (past 500-chunk boundary)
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
			// Populate played songs across both passes (explicitly ensuring song #524 past the 500-chunk boundary
			// has both clear and native_score!).
			for (int i = 0; i < distinctCount; i++) {
				if (i % 3 == 2 && i != 524) {
					continue; // unplayed
				}
				String sha = allHashes.get(i);
				boolean hasUndefLn = (i >= nonLnCount);
				int[] modesToWrite = hasUndefLn ? new int[]{0, 1, 2} : new int[]{0};
				for (int m : modesToWrite) {
					if (hasUndefLn && m == 2 && i % 2 == 1) {
						continue; // leave some mode-2 slots unplayed
					}
					int pg = 10 + (i % 40) + m * 3;
					int gr = 5 + (i % 20);
					int notes = pg + gr + 2;
					ClearType clear = CLEAR_CYCLE[(i + m) % CLEAR_CYCLE.length];
					boolean withNative = (i % 4 == 0) || (i == 524);
					int nativeScore = withNative ? (1000 + i * 2 + m) : -1;
					int nativeMax = withNative ? 3000 : -1;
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
				// Explicit assertion on 525th non-LN song (crossing 500-chunk boundary in one pass)
				ScoreData song524 = collected.get(songList.get(524));
				ScoreData single524 = pda.readRuleBest(SecondaryScoringRule.LR2, allHashes.get(524), 0);
				check(song524 != null && single524 != null
								&& song524.getNativeScore() == 1000 + 524 * 2
								&& song524.getNativeMaxScore() == 3000
								&& song524.getClear() == single524.getClear(),
						"S1 525th non-LN song (index 524) must cross 500-chunk boundary with exact native_score & clear");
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
			verifyColdScoreSort(w);
		}
	}

	// =============================================================================================
	private static void verifyColdScoreSort(World w) throws Exception {
		var manager = w.barManager;
		var renderer = allocate(BarRenderer.class);
		set(w.select, MusicSelector.class, "bar", renderer);
		set(manager, BarManager.class, "structureDirty", false);
		set(manager, BarManager.class, "currentDirIsSortable", true);
		w.pconfig.setSortid(BarSorter.CLEAR.name());
		set(w.select, MusicSelector.class, "rivalcache", null);
		final SongData a = w.allScannedSongs.get(0), b = w.allScannedSongs.get(1), c = w.allScannedSongs.get(2);
		AtomicInteger reads = new AtomicInteger();
		ScoreDataCache scores = new ScoreDataCache() {
			@Override protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				throw new AssertionError("Got a single score lookup during cold directory loading");
			}
			@Override protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
				reads.incrementAndGet();
				for (SongData song : songs) {
					ScoreData score = new ScoreData();
					score.setClear(song == a ? 7 : song == b ? 2 : 4);
					collector.collect(song, score);
				}
			}
		};
		set(w.select, MusicSelector.class, "scorecache", scores);
		Bar pinned = new SongBar(b), one = new SongBar(a), two = new SongBar(b), three = new SongBar(c);
		Bar[] initial = {pinned, one, two, three};
		manager.currentsongs = initial;
		manager.selectedindex = 1;
		var loader = new BarManager.BarContentsLoaderThread(w.select, initial, false, BarSorter.CLEAR, 1);
		set(manager, BarManager.class, "initialLoader", loader);
		manager.loader = loader;
		loader.start();
		loader.join(10000);
		check(!loader.isAlive(), "score sort finished");
		check(reads.get() == 1 && manager.currentsongs == initial && initial[1] == one, "worker never reorders the live bar array");
		manager.selectedindex = 3; // Player moved after the directory opened.
		// The bar renderer gets here before the selector's next render.
		check(manager.consumeFinishedLoader(), "terminal poll drains the pending score order");
		check(manager.loader == null && !manager.consumeFinishedLoader(), "terminal loader consumed exactly once");
		check(manager.currentsongs[0] == pinned && manager.currentsongs[1] == two
				&& manager.currentsongs[2] == three && manager.currentsongs[3] == one, "CLEAR sorted on first entry");
		check(manager.selectedindex == 2 && manager.getSelected() == three, "keep latest selected object");
		Bar[] applied = manager.currentsongs;
		manager.applyLoadedScoreOrder();
		check(applied == manager.currentsongs && reads.get() == 1, "no repeated work per frame");

		for (String change : new String[]{"sort", "directory", "stop", "fixed-order"}) {
			w.pconfig.setSortid("CLEAR");
			Bar[] stale = {new SongBar(a), new SongBar(b)};
			manager.currentsongs = stale;
			manager.selectedindex = 0;
			loader = new BarManager.BarContentsLoaderThread(w.select, stale, false, BarSorter.CLEAR, 0);
			set(manager, BarManager.class, "initialLoader", loader);
			manager.loader = loader;
			loader.run();
			switch (change) {
				case "sort" -> w.pconfig.setSortid("TITLE");
				case "directory" -> manager.currentsongs = stale.clone();
				case "stop" -> manager.stopLoader();
				case "fixed-order" -> set(manager, BarManager.class, "currentDirIsSortable", false);
			}
			Bar[] expected = manager.currentsongs;
			manager.applyLoadedScoreOrder();
			check(manager.currentsongs == expected && manager.getSelected() == stale[0], "discard stale sort after " + change);
		}
	}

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
				try (PlayDataAccessor walPda = new PlayDataAccessor(playerConfig(w.profileDir.getParent(), "p1"))) {
					set(w.select.main, MainController.class, "playdata", walPda);
					PrimaryScoreDataCache walScoreCache = new PrimaryScoreDataCache(walPda, w.pconfig);
					set(w.select, MusicSelector.class, "scorecache", walScoreCache);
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
					set(w.select.main, MainController.class, "playdata", w.pda);
					set(w.select, MusicSelector.class, "scorecache", w.primaryCache);
				}
			} finally {
				Files.deleteIfExists(scoreWal);
			}
			FolderLampIndex postScoreWalClean = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", postScoreWalClean);
			postScoreWalClean.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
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

			Path cacheFile = w.profileDir.resolve(FolderLampIndex.CACHE_FILE_NAME);
			FileTime cacheMtimeBeforeInc = Files.getLastModifiedTime(cacheFile);
			byte[] cacheBytesBeforeInc = Files.readAllBytes(cacheFile);
			w.songDb.resetCounters();
			long incBefore = idx.incrementalUpdates();
			long missesBefore = idx.cacheMisses();
			idx.onChartScoreChanged(w.select, chartX, effectiveNewStd);
			long incDelta = idx.incrementalUpdates() - incBefore;
			check(incDelta == 3, "S4 onChartScoreChanged MUST touch exact 3 affected nodes, got " + incDelta);
			check(w.songDb.totalCalls() == 0 && w.songDb.fingerprintCalls.get() == 0,
					"S4 incremental update MUST execute 0 song SQL and 0 fingerprint SQL, got sql="
							+ w.songDb.totalCalls() + " fp=" + w.songDb.fingerprintCalls.get());
			check(Files.getLastModifiedTime(cacheFile).equals(cacheMtimeBeforeInc)
							&& Arrays.equals(Files.readAllBytes(cacheFile), cacheBytesBeforeInc),
					"S4 onChartScoreChanged MUST perform 0 disk cache writes on UI thread");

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

			// Build Node B at fp2 -> M1: external drift MUST immediately purge stale fp1 Node A from memory too!
			idx.updateDirectoryBars(w.select, new Bar[]{nodeB}, null);
			FolderLampIndex.RollupContext liveCtx = idx.currentContext(w.select, false);
			check(idx.getCachedRollup(nodeA.getNodeKey(), liveCtx) == null,
					"S4 M1 drifted-fp guard: building Node B at fp2 MUST immediately purge stale fp1 Node A from memory");
			check(idx.getCachedRollup(nodeB.getNodeKey(), liveCtx) != null,
					"S4 M1 drifted-fp guard: freshly built Node B MUST be cached at fp2");

			// Play Chart X -> writes score.db (fp3) and invokes onChartScoreChanged (0 SQL / 0 disk I/O), then shutdown persist()
			ScoreData score3 = makeScore(w.chartX, 20, 0, ClearType.ExHard);
			w.pda.writeScoreData(score3, decodeFromPath(w.chartX), 0, true);
			w.primaryCache.update(w.chartX, 0);
			w.songDb.resetCounters();
			idx.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));
			check(w.songDb.fingerprintCalls.get() == 0, "S4 drifted-fp onChartScoreChanged executes 0 fingerprint SQL");
			idx.persist(w.select);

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
			check(w.songDb.totalCalls() == 0 && w.songDb.fingerprintCalls.get() == 0,
					"S4 L2 onChartsScoreChanged performs 0 song SQL and 0 fingerprint SQL");
			Bar[] afterCourse = freshCopyBars(w, w.tableBar.getLevels(), w.folderBarA, w.folderBarB);
			idx.updateDirectoryBars(w.select, afterCourse, null);
			check(w.songDb.totalCalls() == 0, "S4 L2 re-open after atomic course update hits warm (0 SQL)");
			for (Bar b : afterCourse) {
				DirectoryBar oracle = b instanceof HashBar hb ? legacyHashBarOracle(w.select, hb) : legacyFolderBarOracle(w.select, (FolderBar) b);
				assertRollupParity("S4 L2 course parity " + b.getTitle(), (DirectoryBar) b, oracle);
			}
			idx.persist(w.select);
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
	// D2 T408 v4 Hardening Repros (#leads #260, #262 ①/②, #264 ①/②, #266)
	// =============================================================================================
	private static void verifyD2T408HardeningRepros(Path dir) throws Exception {
		verifyD2_260_ExternalUpdateWriteChainAndIdleDrift(Files.createDirectory(dir.resolve("d2_260")));
		verifyD2_262_FingerprintCallCountsAndZeroCostPersist(Files.createDirectory(dir.resolve("d2_262_1")));
		verifyD2_262_ScoreDataCacheMidCollectorRace();
		verifyD2_266_DynamicCacheKeyAndFolderLampContextFlip(Files.createDirectory(dir.resolve("d2_266")));
		verifyD2_264_ReadOnlyPartialAndLegacyLr2AndSnapshot(Files.createDirectory(dir.resolve("d2_264")));
		verifyD2_276_SameSessionReopenAfterDriftAndMidBatchRetry(Files.createDirectory(dir.resolve("d2_276")));
	}

	// D2 #260: External UPDATE on unrelated Node A -> NO rebuild -> normal play on Node B -> restart must NOT stale-hit A;
	//          + positive contiguous multi-write chain (score + keypress BEATORAJA/LR2 + LR2 attempt) stays warm;
	//          + idle external drift before persist() refuses write & invalidates.
	private static void verifyD2_260_ExternalUpdateWriteChainAndIdleDrift(Path dir) throws Exception {
		// (a) Exact #260 repro: A and B built in same batch -> external UPDATE on song in A -> NO rebuild -> normal play on B
		try (World w = buildWorld(dir.resolve("repro"), false)) {
			FolderLampIndex idx = w.select.getFolderLampIndex();
			HashBar nodeA = w.tableBar.getLevels()[2]; // does NOT contain chartX
			HashBar nodeB = w.tableBar.getLevels()[0]; // contains chartX

			idx.updateDirectoryBars(w.select, new Bar[]{nodeA, nodeB}, null);

			// Pick a played song belonging to Node A (and NOT chartX / NOT in Node B)
			SongData songInA = null;
			SongData[] resolvedA = w.songDb.getSongDatas(nodeA.getElementsHash());
			for (SongData s : resolvedA) {
				if (s != null && !s.getSha256().equals(w.chartX.getSha256())
						&& w.pda.readScoreData(s.getSha256(), s.hasUndefinedLongNote(), 0) != null) {
					songInA = s;
					break;
				}
			}
			check(songInA != null, "D2 #260 setup: found played song in Node A");
			int extUpdated = executeSql(w.profileDir.resolve("score.db"),
					"UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + songInA.getSha256() + "' AND mode = 0");
			check(extUpdated == 1, "D2 #260 external UPDATE mutated 1 row in Node A");

			// Normal play on chartX (Node B) — NO rebuild of any node beforehand!
			ScoreData newB = makeScore(w.chartX, 20, 0, ClearType.FullCombo);
			w.pda.writeScoreData(newB, decodeFromPath(w.chartX), 0, true);
			w.primaryCache.update(w.chartX, 0);
			idx.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));
			idx.persist(w.select);

			// Clear ScoreDataCache and simulate restart with fresh FolderLampIndex:
			// Node A MUST NOT get a stale disk hit and MUST rebuild with clear=10 matching legacy oracle bit-for-bit!
			w.primaryCache.clear();
			FolderLampIndex restarted = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", restarted);
			HashBar freshA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			freshA.setNodeKey(nodeA.getNodeKey());
			HashBar freshB = new HashBar(w.select, nodeB.getTitle(), nodeB.getElements());
			freshB.setNodeKey(nodeB.getNodeKey());
			restarted.updateDirectoryBars(w.select, new Bar[]{freshA, freshB}, null);

			check(restarted.diskCacheHits() == 0 && restarted.cacheMisses() == 2,
					"D2 #260 external UPDATE before normal play MUST break chain so Node A never gets stale disk hit: hits="
							+ restarted.diskCacheHits() + " misses=" + restarted.cacheMisses());
			assertRollupParity("D2 #260 rebuilt Node A parity", freshA, legacyHashBarOracle(w.select, freshA));
			assertRollupParity("D2 #260 rebuilt Node B parity", freshB, legacyHashBarOracle(w.select, freshB));
			check(freshA.getLamps()[ClearType.Max.id] >= 1, "D2 #260 Node A reflects external clear=10 (Max)");
		}

		// (b) Positive contiguous multi-write chain: writeScoreData + addKeyPressCounts(BEATORAJA/LR2) + writeRuleAttempt(LR2)
		try (World w = buildWorld(dir.resolve("contiguous"), false)) {
			FolderLampIndex idx = w.select.getFolderLampIndex();
			HashBar nodeA = w.tableBar.getLevels()[2];
			HashBar nodeB = w.tableBar.getLevels()[0];
			Path cacheFile = w.profileDir.resolve(FolderLampIndex.CACHE_FILE_NAME);

			idx.updateDirectoryBars(w.select, new Bar[]{nodeA, nodeB}, null);
			FileTime mtimeBefore = Files.getLastModifiedTime(cacheFile);
			byte[] bytesBefore = Files.readAllBytes(cacheFile);

			w.pda.writeScoreData(makeScore(w.chartX, 20, 0, ClearType.FullCombo), decodeFromPath(w.chartX), 0, true);
			w.pda.addKeyPressCounts(SecondaryScoringRule.BEATORAJA, List.of(new KeyPressCount(0, 1, 10)));
			w.pda.addKeyPressCounts(SecondaryScoringRule.LR2, List.of(new KeyPressCount(0, 2, 5)));
			w.pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					w.chartX.getSha256(), 0, ScoreOutcome.FINISHED, 20, 20, 20, 0, ClearType.Perfect,
					AbstractGrooveGauge.NORMAL, 100f, List.of(20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)), true);
			w.primaryCache.update(w.chartX, 0);

			w.songDb.resetCounters();
			long incBefore = idx.incrementalUpdates();
			idx.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));
			check(idx.incrementalUpdates() - incBefore == 1, "D2 #260 contiguous chain updates Node B incrementally");
			check(w.songDb.totalCalls() == 0 && w.songDb.fingerprintCalls.get() == 0,
					"D2 #260 contiguous chain onChartScoreChanged executes 0 SQL / 0 fingerprint");
			check(Files.getLastModifiedTime(cacheFile).equals(mtimeBefore)
							&& Arrays.equals(Files.readAllBytes(cacheFile), bytesBefore),
					"D2 #260 contiguous chain onChartScoreChanged executes 0 disk I/O");

			idx.persist(w.select);
			w.primaryCache.clear();
			FolderLampIndex restarted = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", restarted);
			HashBar freshA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			freshA.setNodeKey(nodeA.getNodeKey());
			HashBar freshB = new HashBar(w.select, nodeB.getTitle(), nodeB.getElements());
			freshB.setNodeKey(nodeB.getNodeKey());
			w.songDb.resetCounters();
			restarted.updateDirectoryBars(w.select, new Bar[]{freshA, freshB}, null);
			check(restarted.diskCacheHits() == 2 && restarted.cacheMisses() == 0 && w.songDb.totalCalls() == 0,
					"D2 #260 contiguous chain restart hits 100% warm (2 disk hits, 0 misses, 0 song SQL)");
			assertRollupParity("D2 #260 contiguous Node A", freshA, legacyHashBarOracle(w.select, freshA));
			assertRollupParity("D2 #260 contiguous Node B", freshB, legacyHashBarOracle(w.select, freshB));

			// (c) Idle external drift AFTER onChartScoreChanged (dirty=true) and BEFORE persist() -> refuses write & invalidates!
			w.pda.writeScoreData(makeScore(w.chartX, 20, 0, ClearType.Max), decodeFromPath(w.chartX), 0, true);
			w.primaryCache.update(w.chartX, 0);
			restarted.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));
			Files.deleteIfExists(cacheFile);

			// Inject external SQL UPDATE while dirty=true before persist()
			SongData other = w.allScannedSongs.get(w.allScannedSongs.size() - 2);
			int drifted = executeSql(w.profileDir.resolve("score.db"),
					"UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + other.getSha256() + "' AND mode = 0");
			check(drifted == 1, "D2 #260 idle drift setup mutated 1 row");

			restarted.persist(w.select);
			check(!Files.exists(cacheFile), "D2 #260 idle external drift MUST make persist() refuse writing cache file");
			FolderLampIndex.RollupContext ctx = restarted.currentContext(w.select, false);
			check(restarted.getCachedRollup(nodeA.getNodeKey(), ctx) == null
							&& restarted.getCachedRollup(nodeB.getNodeKey(), ctx) == null,
					"D2 #260 idle external drift MUST conservatively invalidate cached entries");
		}
	}

	// D2 #276: (a) Same-session reopen A WITHOUT manually calling primaryCache.clear() after external UPDATE on A +
	//              normal play on B + onChartScoreChanged -> must NOT rebuild A from stale PrimaryScoreDataCache
	//              (including negative NULL_SENTINEL entries) or persist stale lamps to disk;
	//          (b) Mid-batch external SQLite UPDATE during buildHashBarsBatch -> must discard stale batch, clear
	//              ScoreDataCache, retry cleanly, and match fresh oracle both live and after restart.
	private static void verifyD2_276_SameSessionReopenAfterDriftAndMidBatchRetry(Path dir) throws Exception {
		// (a) Exact #leads #276 repro: NO manual primaryCache.clear() before same-session reopen A -> then restart!
		try (World w = buildWorld(dir.resolve("same_session"), false)) {
			FolderLampIndex idx = w.select.getFolderLampIndex();
			HashBar nodeA = w.tableBar.getLevels()[2]; // does NOT contain chartX
			HashBar nodeB = w.tableBar.getLevels()[0]; // contains chartX

			idx.updateDirectoryBars(w.select, new Bar[]{nodeA, nodeB}, null);

			SongData playedInA = null;
			SongData unplayedInA = null;
			for (SongData s : w.songDb.getSongDatas(nodeA.getElementsHash())) {
				if (s == null || s.getSha256().equals(w.chartX.getSha256())) continue;
				ScoreData existing = w.pda.readScoreData(s.getSha256(), s.hasUndefinedLongNote(), 0);
				if (existing != null && existing.getClear() != ClearType.Max.id && playedInA == null) {
					playedInA = s;
				} else if (existing == null && unplayedInA == null) {
					unplayedInA = s;
				}
			}
			check(playedInA != null, "D2 #276a setup: found played song in Node A");
			int oldClear = w.pda.readScoreData(playedInA.getSha256(), playedInA.hasUndefinedLongNote(), 0).getClear();
			int extUpdated = executeSql(w.profileDir.resolve("score.db"),
					"UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + playedInA.getSha256() + "' AND mode = 0");
			check(extUpdated == 1, "D2 #276a external UPDATE mutated 1 played row in Node A");

			// Also test negative cache (NULL_SENTINEL) eviction if Node A has an unplayed song
			if (unplayedInA != null) {
				int extInserted = executeSql(w.profileDir.resolve("score.db"),
						"INSERT INTO score (sha256, mode, clear, epg, lpg, egr, lgr, egd, lgd, ebd, lbd, epr, lpr, ems, lms, notes, combo, minbp, playcount, clearcount, trophy, ghost, option, seed, random, date, state, scorehash) "
								+ "VALUES ('" + unplayedInA.getSha256() + "', 0, " + ClearType.Max.id
								+ ", 20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 20, 20, 0, 1, 1, '', '', 0, 0, 0, 1000, 0, '')");
				check(extInserted == 1, "D2 #276a external INSERT added score for previously unplayed song in Node A");
			}

			// Normal play on chartX (Node B) + update + onChartScoreChanged — DO NOT manually call w.primaryCache.clear()!
			w.pda.writeScoreData(makeScore(w.chartX, 20, 0, ClearType.FullCombo), decodeFromPath(w.chartX), 0, true);
			w.primaryCache.update(w.chartX, 0);
			idx.onChartScoreChanged(w.select, w.chartX, w.primaryCache.readScoreData(w.chartX, 0));

			// Re-open A in the SAME session WITHOUT manually clearing PrimaryScoreDataCache!
			HashBar reopenA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			reopenA.setNodeKey(nodeA.getNodeKey());
			long missesBefore = idx.cacheMisses();
			idx.updateDirectoryBars(w.select, new Bar[]{reopenA}, null);
			idx.persist(w.select);
			check(idx.cacheMisses() - missesBefore == 1, "D2 #276a same-session reopen A must miss FolderLampIndex");

			// Build oracle using a fresh uncached PrimaryScoreDataCache to compare against true DB state
			PrimaryScoreDataCache freshOracleCache = new PrimaryScoreDataCache(w.pda, w.pconfig);
			set(w.select, MusicSelector.class, "scorecache", freshOracleCache);
			DirectoryBar oracleA = legacyHashBarOracle(w.select, reopenA);
			assertRollupParity("D2 #276a same-session reopen A (must NOT read stale PrimaryScoreDataCache)", reopenA, oracleA);
			check(reopenA.getLamps()[ClearType.Max.id] == oracleA.getLamps()[ClearType.Max.id]
							&& reopenA.getLamps()[oldClear] == oracleA.getLamps()[oldClear],
					"D2 #276a same-session reopen A reflects external clear=10 (and negative-cache insert) immediately");

			// Now simulate restart (fresh PrimaryScoreDataCache + fresh FolderLampIndex) -> must hit warm disk cache with fresh lamps!
			FolderLampIndex restarted = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", restarted);
			HashBar restartA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			restartA.setNodeKey(nodeA.getNodeKey());
			restarted.updateDirectoryBars(w.select, new Bar[]{restartA}, null);
			check(restarted.diskCacheHits() == 1 && restarted.cacheMisses() == 0,
					"D2 #276a restart hits newly persisted fresh A (diskHits=" + restarted.diskCacheHits() + ")");
			assertRollupParity("D2 #276a restart A matches fresh DB oracle bit-for-bit", restartA, oracleA);
		}

		// (b) Mid-batch external drift during buildHashBarsBatch: must discard stale batch, clear cache, retry cleanly!
		try (World w = buildWorld(dir.resolve("mid_batch"), false)) {
			HashBar nodeA = w.tableBar.getLevels()[2];
			SongData playedInA = null;
			for (SongData s : w.songDb.getSongDatas(nodeA.getElementsHash())) {
				if (s != null && w.pda.readScoreData(s.getSha256(), s.hasUndefinedLongNote(), 0) != null) {
					playedInA = s;
					break;
				}
			}
			check(playedInA != null, "D2 #276b setup: found played song in Node A");
			final SongData targetSong = playedInA;

			CountingScoreCache gatedCache = new CountingScoreCache(w.pda, w.pconfig);
			AtomicBoolean injectedOnce = new AtomicBoolean(false);
			gatedCache.afterBatchFetchHook = () -> {
				if (injectedOnce.compareAndSet(false, true)) {
					try {
						int u = executeSql(w.profileDir.resolve("score.db"),
								"UPDATE score SET clear = " + ClearType.Max.id + " WHERE sha256 = '" + targetSong.getSha256() + "' AND mode = 0");
						check(u == 1, "D2 #276b mid-batch external UPDATE mutated 1 row");
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				}
			};
			set(w.select, MusicSelector.class, "scorecache", gatedCache);
			FolderLampIndex idx = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", idx);

			HashBar liveA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			liveA.setNodeKey(nodeA.getNodeKey());
			idx.updateDirectoryBars(w.select, new Bar[]{liveA}, null);
			check(injectedOnce.get(), "D2 #276b external drift hook fired mid-batch");
			check(gatedCache.batchCalls.get() >= 2,
					"D2 #276b mid-batch drift must discard stale batch, clear scorecache, and retry cleanly: batchCalls="
							+ gatedCache.batchCalls.get());

			PrimaryScoreDataCache freshOracleCache = new PrimaryScoreDataCache(w.pda, w.pconfig);
			set(w.select, MusicSelector.class, "scorecache", freshOracleCache);
			DirectoryBar oracleA = legacyHashBarOracle(w.select, liveA);
			assertRollupParity("D2 #276b live A reflects post-drift DB after clean retry", liveA, oracleA);

			// Restore same CountingScoreCache context (scoringCtx=0) with fresh cache instance to simulate restart
			set(w.select, MusicSelector.class, "scorecache", new CountingScoreCache(w.pda, w.pconfig));
			FolderLampIndex restarted = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", restarted);
			HashBar restartA = new HashBar(w.select, nodeA.getTitle(), nodeA.getElements());
			restartA.setNodeKey(nodeA.getNodeKey());
			restarted.updateDirectoryBars(w.select, new Bar[]{restartA}, null);
			check(restarted.diskCacheHits() == 1 && restarted.cacheMisses() == 0,
					"D2 #276b restart hits clean post-retry disk cache");
			assertRollupParity("D2 #276b restart A matches post-drift oracle", restartA, oracleA);
		}
	}

	// D2 #262 ①: Single-fingerprint cold build (1), restart warm disk hit (1), onChartScoreChanged (0),
	//            empty persist (0) & clean already-persisted persist (0).
	private static void verifyD2_262_FingerprintCallCountsAndZeroCostPersist(Path dir) throws Exception {
		try (World w = buildWorld(dir, true)) {
			Path cacheFile = w.profileDir.resolve(FolderLampIndex.CACHE_FILE_NAME);
			Bar[] all28 = concatBars(w.tableBar.getLevels(), new FolderBar[]{w.folderBarA, w.folderBarB, w.packFolderBar});

			// (i) Empty index persist() -> 0 fingerprintCalls & no file written
			FolderLampIndex emptyIdx = new FolderLampIndex();
			w.songDb.resetCounters();
			emptyIdx.persist(w.select);
			check(w.songDb.fingerprintCalls.get() == 0 && !Files.exists(cacheFile),
					"D2 #262 empty FolderLampIndex.persist() must execute 0 fingerprintCalls and 0 disk writes");

			// (ii) Cold build of 25-level TableBar (+ 3 FolderBars) -> EXACTLY 1 getFolderLampFingerprint() call!
			FolderLampIndex coldIdx = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", coldIdx);
			w.songDb.resetCounters();
			coldIdx.updateDirectoryBars(w.select, all28, null);
			check(Files.isRegularFile(cacheFile), "D2 #262 cold build persisted cache");
			check(w.songDb.fingerprintCalls.get() == 1,
					"D2 #262 cold build MUST execute exactly 1 getFolderLampFingerprint() call, got "
							+ w.songDb.fingerprintCalls.get());

			// (iii) Clean already-persisted persist() -> 0 fingerprintCalls & 0 disk writes
			FileTime cleanMtime = Files.getLastModifiedTime(cacheFile);
			byte[] cleanBytes = Files.readAllBytes(cacheFile);
			w.songDb.resetCounters();
			coldIdx.persist(w.select);
			check(w.songDb.fingerprintCalls.get() == 0
							&& Files.getLastModifiedTime(cacheFile).equals(cleanMtime)
							&& Arrays.equals(Files.readAllBytes(cacheFile), cleanBytes),
					"D2 #262 clean persist() must execute 0 fingerprintCalls and 0 disk writes, got fp="
							+ w.songDb.fingerprintCalls.get());

			// (iv) Restart warm disk hit (28 nodes) -> EXACTLY 1 getFolderLampFingerprint() call, 0 song SQL, 0 score reads!
			w.primaryCache.clear();
			FolderLampIndex warmRestart = new FolderLampIndex();
			set(w.select, MusicSelector.class, "folderLampIndex", warmRestart);
			w.songDb.resetCounters();
			warmRestart.updateDirectoryBars(w.select, freshCopyBars(w, w.tableBar.getLevels()), null);
			check(warmRestart.diskCacheHits() == 28 && warmRestart.cacheMisses() == 0,
					"D2 #262 restart hits 28 warm disk entries");
			check(w.songDb.fingerprintCalls.get() == 1 && w.songDb.totalCalls() == 0,
					"D2 #262 restart warm disk hit MUST execute exactly 1 fingerprintCall and 0 song SQL, got fp="
							+ w.songDb.fingerprintCalls.get() + " sql=" + w.songDb.totalCalls());

			// Clean persist() after warm disk load (dirty == false) -> 0 fingerprintCalls!
			w.songDb.resetCounters();
			warmRestart.persist(w.select);
			check(w.songDb.fingerprintCalls.get() == 0,
					"D2 #262 clean persist() after warm disk load must execute 0 fingerprintCalls");
		}
	}

	// D2 #262 ②: ScoreDataCache.readScoreDatas 2-song mid-collector race (concurrent update(b) and concurrent clear())
	private static void verifyD2_262_ScoreDataCacheMidCollectorRace() throws Exception {
		SongData songA = new SongData();
		songA.setSha256(hex64(7101));
		songA.setTitle("MidRaceA");
		songA.setMode(Mode.BEAT_7K.id);
		SongData songB = new SongData();
		songB.setSha256(hex64(7102));
		songB.setTitle("MidRaceB");
		songB.setMode(Mode.BEAT_7K.id);

		// Case 1: pause inside collector(a), Thread B calls update(b) with CLEAR=5 -> collector(b) MUST receive 5 (never stale 1!)
		Map<String, ScoreData> store1 = new java.util.concurrent.ConcurrentHashMap<>();
		store1.put(songA.getSha256(), makeScore(songA, 2, 0, ClearType.Failed)); // CLEAR=1
		store1.put(songB.getSha256(), makeScore(songB, 2, 0, ClearType.Failed)); // CLEAR=1
		ScoreDataCache cache1 = new ScoreDataCache() {
			@Override protected ScoreData readScoreDatasFromSource(SongData s, int lnmode) { return store1.get(s.getSha256()); }
			@Override protected void readScoreDatasFromSource(ScoreDataCollector c, SongData[] ss, int lnmode) {
				for (SongData s : ss) c.collect(s, store1.get(s.getSha256()));
			}
		};

		CountDownLatch inCollectorA = new CountDownLatch(1);
		CountDownLatch releaseCollectorA = new CountDownLatch(1);
		Map<String, Integer> emitted1 = new java.util.concurrent.ConcurrentHashMap<>();
		AtomicReference<Throwable> err1 = new AtomicReference<>();
		Thread t1 = new Thread(() -> {
			try {
				cache1.readScoreDatas((song, score) -> {
					emitted1.put(song.getSha256(), score != null ? score.getClear() : -1);
					if (song == songA) {
						inCollectorA.countDown();
						awaitLatch(releaseCollectorA, "releaseCollectorA");
					}
				}, new SongData[]{songA, songB}, 0);
			} catch (Throwable t) {
				err1.set(t);
			}
		}, "d2-262-mid-collector-update");
		t1.start();
		awaitLatch(inCollectorA, "inCollectorA");

		store1.put(songB.getSha256(), makeScore(songB, 16, 4, ClearType.Normal)); // CLEAR=5
		cache1.update(songB, 0);
		releaseCollectorA.countDown();
		t1.join(5_000);
		check(!t1.isAlive() && err1.get() == null, "D2 #262 mid-collector update thread clean: " + err1.get());
		check(Integer.valueOf(ClearType.Normal.id).equals(emitted1.get(songB.getSha256())),
				"D2 #262 collector(b) MUST receive fresh CLEAR=5, never stale 1: emitted=" + emitted1);

		// Case 2: pause inside collector(a), Thread B calls clear() -> b MUST NOT be emitted with stale 1!
		ScoreDataCache cache2 = new ScoreDataCache() {
			@Override protected ScoreData readScoreDatasFromSource(SongData s, int lnmode) { return makeScore(s, 2, 0, ClearType.Failed); }
			@Override protected void readScoreDatasFromSource(ScoreDataCollector c, SongData[] ss, int lnmode) {
				for (SongData s : ss) c.collect(s, makeScore(s, 2, 0, ClearType.Failed));
			}
		};
		CountDownLatch inClearA = new CountDownLatch(1);
		CountDownLatch releaseClearA = new CountDownLatch(1);
		List<SongData> emitted2 = Collections.synchronizedList(new ArrayList<>());
		AtomicReference<Throwable> err2 = new AtomicReference<>();
		Thread t2 = new Thread(() -> {
			try {
				cache2.readScoreDatas((song, score) -> {
					emitted2.add(song);
					if (song == songA) {
						inClearA.countDown();
						awaitLatch(releaseClearA, "releaseClearA");
					}
				}, new SongData[]{songA, songB}, 0);
			} catch (Throwable t) {
				err2.set(t);
			}
		}, "d2-262-mid-collector-clear");
		t2.start();
		awaitLatch(inClearA, "inClearA");

		cache2.clear();
		releaseClearA.countDown();
		t2.join(5_000);
		check(!t2.isAlive() && err2.get() == null, "D2 #262 mid-collector clear thread clean: " + err2.get());
		check(emitted2.size() == 1 && emitted2.get(0) == songA,
				"D2 #262 concurrent clear() mid-collector MUST NOT emit stale songB, got " + emitted2);
	}

	// D2 #266: Dynamic cacheKey cross-view pollution (batch & single) + FolderLampIndex mid-batch context flip
	private static void verifyD2_266_DynamicCacheKeyAndFolderLampContextFlip(Path dir) throws Exception {
		SongData song = new SongData();
		song.setSha256(hex64(7201));
		song.setTitle("DynamicKeySong");
		song.setMode(Mode.BEAT_7K.id);

		// (a) Batch readScoreDatas dynamic cacheKey flip mid-fetch: viewId 1 (CLEAR=1) -> 2 (CLEAR=5)
		AtomicInteger viewId = new AtomicInteger(1);
		CountDownLatch enteredBatch = new CountDownLatch(1);
		CountDownLatch releaseBatch = new CountDownLatch(1);
		ScoreDataCache dynBatchCache = new ScoreDataCache() {
			@Override protected String cacheKey(SongData s, int lnmode) { return viewId.get() + ":" + s.getSha256(); }
			@Override protected ScoreData readScoreDatasFromSource(SongData s, int lnmode) {
				return makeScore(s, 15, 0, viewId.get() == 1 ? ClearType.Failed : ClearType.Normal);
			}
			@Override protected void readScoreDatasFromSource(ScoreDataCollector c, SongData[] ss, int lnmode) {
				ScoreData fetchedUnderView1 = makeScore(song, 2, 0, ClearType.Failed); // CLEAR=1
				enteredBatch.countDown();
				awaitLatch(releaseBatch, "releaseBatch");
				for (SongData s : ss) c.collect(s, fetchedUnderView1);
			}
		};
		List<Integer> batchEmitted = Collections.synchronizedList(new ArrayList<>());
		AtomicReference<Throwable> errBatch = new AtomicReference<>();
		Thread tBatch = new Thread(() -> {
			try {
				dynBatchCache.readScoreDatas((s, sc) -> batchEmitted.add(sc != null ? sc.getClear() : -1),
						new SongData[]{song}, 0);
			} catch (Throwable t) {
				errBatch.set(t);
			}
		}, "d2-266-dyn-batch");
		tBatch.start();
		awaitLatch(enteredBatch, "enteredBatch");

		viewId.set(2);
		releaseBatch.countDown();
		tBatch.join(5_000);
		check(!tBatch.isAlive() && errBatch.get() == null, "D2 #266 batch thread clean: " + errBatch.get());
		check(batchEmitted.isEmpty(), "D2 #266 batch readScoreDatas MUST discard stale viewId=1 result, got " + batchEmitted);
		ScoreData afterFlip = dynBatchCache.readScoreData(song, 0);
		check(afterFlip != null && afterFlip.getClear() == ClearType.Normal.id,
				"D2 #266 viewId=2 MUST NOT be polluted by stale CLEAR=1, got " + (afterFlip != null ? afterFlip.getClear() : null));

		// (b) Single-song readScoreData dynamic cacheKey flip mid-fetch: returns 5 and never pollutes viewId=2!
		AtomicInteger viewId2 = new AtomicInteger(1);
		CountDownLatch enteredSingle = new CountDownLatch(1);
		CountDownLatch releaseSingle = new CountDownLatch(1);
		AtomicBoolean firstCall = new AtomicBoolean(true);
		ScoreDataCache dynSingleCache = new ScoreDataCache() {
			@Override protected String cacheKey(SongData s, int lnmode) { return viewId2.get() + ":" + s.getSha256(); }
			@Override protected ScoreData readScoreDatasFromSource(SongData s, int lnmode) {
				if (firstCall.compareAndSet(true, false)) {
					ScoreData stale = makeScore(s, 2, 0, ClearType.Failed); // CLEAR=1
					enteredSingle.countDown();
					awaitLatch(releaseSingle, "releaseSingle");
					return stale;
				}
				return makeScore(s, 15, 0, viewId2.get() == 1 ? ClearType.Failed : ClearType.Normal); // CLEAR=5
			}
			@Override protected void readScoreDatasFromSource(ScoreDataCollector c, SongData[] ss, int lnmode) {
				for (SongData s : ss) c.collect(s, readScoreDatasFromSource(s, lnmode));
			}
		};
		AtomicReference<ScoreData> singleResult = new AtomicReference<>();
		AtomicReference<Throwable> errSingle = new AtomicReference<>();
		Thread tSingle = new Thread(() -> {
			try {
				singleResult.set(dynSingleCache.readScoreData(song, 0));
			} catch (Throwable t) {
				errSingle.set(t);
			}
		}, "d2-266-dyn-single");
		tSingle.start();
		awaitLatch(enteredSingle, "enteredSingle");

		viewId2.set(2);
		releaseSingle.countDown();
		tSingle.join(5_000);
		check(!tSingle.isAlive() && errSingle.get() == null, "D2 #266 single thread clean: " + errSingle.get());
		check(singleResult.get() != null && singleResult.get().getClear() == ClearType.Normal.id,
				"D2 #266 single readScoreData after view flip MUST return CLEAR=5, got "
						+ (singleResult.get() != null ? singleResult.get().getClear() : null));
		check(dynSingleCache.readScoreData(song, 0).getClear() == ClearType.Normal.id,
				"D2 #266 viewId=2 slot holds CLEAR=5 without pollution");

		// (c) FolderLampIndex mid-batch context flip (lr2Mode false -> true while buildHashBarsBatch is paused)
		try (World w = buildWorld(dir.resolve("fli_ctx_flip"), false)) {
			CountDownLatch fliEntered = new CountDownLatch(1);
			CountDownLatch fliRelease = new CountDownLatch(1);
			// Wrap PrimaryScoreDataCache-like selectionContext by keeping primaryCache as selector's cache?
			// FolderLampIndex.currentContext reads PrimaryScoreDataCache.selectionContext(), so keep primaryCache
			// on selector and pause via CountingSongDb.onFingerprintHook or getSongDatas? Let's pause via a custom hook!
			// Actually even cleaner: override getSongDatas(String[]) on a wrapper or use CountingSongDb!
			// Let's pause via a one-shot hook right after song fetch using a subclassed PrimaryScoreDataCache? PrimaryScoreDataCache is final,
			// so pause inside a SongDatabaseAccessor wrapper around w.songDb right after getSongDatas(String[]) returns!
			SongDatabaseAccessor flippingDb = new SongDatabaseAccessor() {
				@Override public SongData[] getSongDatas(String[] hashes) {
					SongData[] res = w.songDb.getSongDatas(hashes);
					fliEntered.countDown();
					awaitLatch(fliRelease, "fliRelease");
					return res;
				}
				@Override public SongData[] getSongDatas(String key, String value) { return w.songDb.getSongDatas(key, value); }
				@Override public SongData[] getSongDatas(String sql, String s, String sl, String i) { return w.songDb.getSongDatas(sql, s, sl, i); }
				@Override public SongData[] getSongDatasByText(String text) { return w.songDb.getSongDatasByText(text); }
				@Override public FolderData[] getFolderDatas(String key, String value) { return w.songDb.getFolderDatas(key, value); }
				@Override public void setSongDatas(SongData[] songs) { w.songDb.setSongDatas(songs); }
				@Override public void updateSongDatas(String p, String[] r, boolean u, bms.player.beatoraja.song.SongInformationAccessor i) { w.songDb.updateSongDatas(p, r, u, i); }
				@Override public String getFolderLampFingerprint() { return w.songDb.getFolderLampFingerprint(); }
				@Override public String getFolderLampQuickStamp() { return w.songDb.getFolderLampQuickStamp(); }
				@Override public long getSongMetadataRevision() { return w.songDb.getSongMetadataRevision(); }
			};
			((TestSelect) w.select).songdb = flippingDb;

			w.pconfig.setLr2Mode(false);
			FolderLampIndex idx = w.select.getFolderLampIndex();
			FolderLampIndex.RollupContext stdCtx = idx.currentContext(w.select, false);
			HashBar target = new HashBar(w.select, w.tableBar.getLevels()[0].getTitle(), w.tableBar.getLevels()[0].getElements());
			target.setNodeKey(w.tableBar.getLevels()[0].getNodeKey());

			AtomicReference<Throwable> errFlip = new AtomicReference<>();
			Thread tFlip = new Thread(() -> {
				try {
					idx.updateDirectoryBars(w.select, new Bar[]{target}, null);
				} catch (Throwable t) {
					errFlip.set(t);
				}
			}, "d2-266-fli-ctx-flip");
			tFlip.start();
			awaitLatch(fliEntered, "fliEntered");

			// Flip lr2Mode=true BEFORE Thread A finishes & publishes!
			w.pconfig.setLr2Mode(true);
			FolderLampIndex.RollupContext lr2Ctx = idx.currentContext(w.select, false);
			check(!stdCtx.equals(lr2Ctx), "D2 #266 flipping lr2Mode changes RollupContext");
			fliRelease.countDown();
			tFlip.join(5_000);
			check(!tFlip.isAlive() && errFlip.get() == null, "D2 #266 fli flip thread clean: " + errFlip.get());
			check(idx.getCachedRollup(target.getNodeKey(), stdCtx) == null
							&& idx.getCachedRollup(target.getNodeKey(), lr2Ctx) == null,
					"D2 #266 mid-batch context flip MUST reject publish under BOTH old and new contexts");
			check(sum(target.getLamps()) == 0,
					"D2 #266 mid-batch context flip MUST NOT mutate live HashBar lamps, got " + Arrays.toString(target.getLamps()));
		}
	}

	// D2 #264 ① & ②: Strictly read-only readRuleBests on partial score_lr2.db AND unmigrated legacy score-lunaticrave2.db;
	//                 + 2-LN-pass single-DEFERRED-snapshot consistency (no torn [5, 10] across concurrent UPDATE).
	private static void verifyD2_264_ReadOnlyPartialAndLegacyLr2AndSnapshot(Path dir) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));

		// (a) Partial score_lr2.db ONLY (score + keypress, NO scorelog_lr2.db, NO scoredatalog_lr2.db)
		Path partialProfile = Files.createDirectories(players.resolve("partial"));
		SongData sPartial = new SongData();
		sPartial.setSha256(hex64(8001));
		sPartial.setTitle("PartialLr2Song");
		sPartial.setMode(Mode.BEAT_7K.id);
		try (PlayDataAccessor writer = new PlayDataAccessor(playerConfig(players, "partial"))) {
			writer.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					sPartial.getSha256(), 0, ScoreOutcome.FINISHED, 20, 20, 18, 2, ClearType.Hard,
					AbstractGrooveGauge.NORMAL, 80f, List.of(15, 0, 3, 0, 0, 0, 0, 0, 2, 0, 0, 0),
					1800, 2000), true);
			writer.addKeyPressCounts(SecondaryScoringRule.LR2, List.of(new KeyPressCount(0, 1, 7)));
		}
		// Delete scorelog_lr2.db and scoredatalog_lr2.db so ONLY score_lr2.db exists!
		Files.deleteIfExists(partialProfile.resolve("scorelog_lr2.db"));
		Files.deleteIfExists(partialProfile.resolve("scoredatalog_lr2.db"));
		check(Files.isRegularFile(partialProfile.resolve("score_lr2.db"))
						&& !Files.exists(partialProfile.resolve("scorelog_lr2.db"))
						&& !Files.exists(partialProfile.resolve("scoredatalog_lr2.db")),
				"D2 #264 partial setup has ONLY score_lr2.db");

		try (PlayDataAccessor reader = new PlayDataAccessor(playerConfig(players, "partial"))) {
			AtomicReference<ScoreData> got = new AtomicReference<>();
			reader.readRuleBests(SecondaryScoringRule.LR2, (s, sc) -> got.set(sc), new SongData[]{sPartial}, 0);
			check(got.get() != null && got.get().getClear() == ClearType.Hard.id
							&& got.get().getExscore() == 33 && got.get().getNativeScore() == 1800
							&& got.get().getRule() == BMSPlayerRule.LunaticRave2,
					"D2 #264 partial score_lr2.db returns exact score: " + got.get());
			check(!Files.exists(partialProfile.resolve("scorelog_lr2.db"))
							&& !Files.exists(partialProfile.resolve("scoredatalog_lr2.db")),
					"D2 #264 readRuleBests on partial score_lr2.db MUST NOT create scorelog_lr2.db or scoredatalog_lr2.db");
		}

		// (b) Legacy-only score-lunaticrave2.db (NO score_lr2.db, NO logs) -> read-only reconstruction, 0 files created, bytes untouched!
		Path legacyProfile = Files.createDirectories(players.resolve("legacy_only"));
		Path legacyFile = legacyProfile.resolve("score-lunaticrave2.db");
		SongData sLegacy = new SongData();
		sLegacy.setSha256(hex64(8002));
		sLegacy.setTitle("LegacyLr2OnlySong");
		sLegacy.setMode(Mode.BEAT_7K.id);
		executeSql(legacyFile, """
				CREATE TABLE play_history (
					id INTEGER PRIMARY KEY, sha256 TEXT, mode INTEGER, outcome TEXT, played_at INTEGER,
					best_eligible INTEGER, notes INTEGER, passed INTEGER, exscore INTEGER, combo INTEGER,
					minbp INTEGER, clear INTEGER, gauge INTEGER, gauge_value REAL,
					epg INTEGER, lpg INTEGER, egr INTEGER, lgr INTEGER, egd INTEGER, lgd INTEGER,
					ebd INTEGER, lbd INTEGER, epr INTEGER, lpr INTEGER, ems INTEGER, lms INTEGER
				)
				""");
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + legacyFile);
				var ps = conn.prepareStatement("""
						INSERT INTO play_history VALUES
						(1, ?, 0, 'FINISHED', 10, 1, 250, 200, 180, 110, 5, 5, 2, 80, 90, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
						(2, ?, 0, 'INTERRUPTED', 11, 0, 250, 200, 240, 120, 1, 1, 2, 80, 120, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
						""")) {
			ps.setString(1, sLegacy.getSha256());
			ps.setString(2, sLegacy.getSha256());
			ps.executeUpdate();
		}
		String legacyDigestBefore = sha256Hex(Files.readAllBytes(legacyFile));

		try (PlayDataAccessor reader = new PlayDataAccessor(playerConfig(players, "legacy_only"))) {
			AtomicReference<ScoreData> got = new AtomicReference<>();
			reader.readRuleBests(SecondaryScoringRule.LR2, (s, sc) -> got.set(sc), new SongData[]{sLegacy}, 0);
			check(got.get() != null && got.get().getClear() == ClearType.Normal.id
							&& got.get().getExscore() == 180 && got.get().getCombo() == 110
							&& got.get().getMinbp() == 5 && got.get().getRule() == BMSPlayerRule.LunaticRave2,
					"D2 #264 legacy-only readRuleBests reconstructs exact best: " + got.get());
			check(!Files.exists(legacyProfile.resolve("score_lr2.db"))
							&& !Files.exists(legacyProfile.resolve("scorelog_lr2.db"))
							&& !Files.exists(legacyProfile.resolve("scoredatalog_lr2.db")),
					"D2 #264 legacy-only readRuleBests MUST create 0 files on disk");
			check(sha256Hex(Files.readAllBytes(legacyFile)).equals(legacyDigestBefore),
					"D2 #264 legacy-only score-lunaticrave2.db bytes must remain 100% untouched");
		}

		// (c) D2 #264 ②: 2-LN-pass single-DEFERRED-snapshot consistency (NEVER torn [5, 10] when external UPDATE runs during callback!)
		Path snapProfile = Files.createDirectories(players.resolve("snapshot"));
		SongData songA = new SongData();
		songA.setSha256(hex64(8011));
		songA.setTitle("SnapUndefLnA");
		songA.setMode(Mode.BEAT_7K.id);
		songA.setFeature(SongData.FEATURE_UNDEFINEDLN);
		SongData songB = new SongData();
		songB.setSha256(hex64(8012));
		songB.setTitle("SnapNoLnB");
		songB.setMode(Mode.BEAT_7K.id);
		songB.setFeature(0);

		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(players, "snapshot"))) {
			pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					songA.getSha256(), 1, ScoreOutcome.FINISHED, 20, 20, 15, 5, ClearType.Normal, // CLEAR=5
					AbstractGrooveGauge.NORMAL, 80f, List.of(10, 0, 5, 0, 0, 0, 0, 0, 5, 0, 0, 0)), true);
			pda.writeRuleAttempt(SecondaryScoringRule.LR2, new ScoreAttempt(
					songB.getSha256(), 0, ScoreOutcome.FINISHED, 20, 20, 15, 5, ClearType.Normal, // CLEAR=5
					AbstractGrooveGauge.NORMAL, 80f, List.of(10, 0, 5, 0, 0, 0, 0, 0, 5, 0, 0, 0)), true);

			Path lr2DbPath = snapProfile.resolve("score_lr2.db");
			CountDownLatch firstCbEntered = new CountDownLatch(1);
			CountDownLatch firstCbRelease = new CountDownLatch(1);
			List<Integer> snapshotClears = Collections.synchronizedList(new ArrayList<>());
			AtomicReference<Throwable> snapErr = new AtomicReference<>();
			AtomicBoolean first = new AtomicBoolean(true);

			Thread tSnap = new Thread(() -> {
				try {
					pda.readRuleBests(SecondaryScoringRule.LR2, (s, sc) -> {
						snapshotClears.add(sc != null ? sc.getClear() : -1);
						if (first.compareAndSet(true, false)) {
							firstCbEntered.countDown();
							awaitLatch(firstCbRelease, "firstCbRelease");
						}
					}, new SongData[]{songA, songB}, 1);
				} catch (Throwable t) {
					snapErr.set(t);
				}
			}, "d2-264-snapshot-reader");
			tSnap.start();
			awaitLatch(firstCbEntered, "firstCbEntered");

			// External single-statement UPDATE modifying BOTH songA and songB to CLEAR=10 (Max) while reader is paused in callback 1!
			// Also proves no SQLite read lock is held during collector callbacks (would otherwise SQLITE_BUSY / deadlock!).
			int updatedBoth = executeSql(lr2DbPath, "UPDATE score SET clear = " + ClearType.Max.id);
			check(updatedBoth == 2, "D2 #264 external UPDATE updated both rows without SQLITE_BUSY, got " + updatedBoth);

			firstCbRelease.countDown();
			tSnap.join(5_000);
			check(!tSnap.isAlive() && snapErr.get() == null, "D2 #264 snapshot reader thread clean: " + snapErr.get());
			check(snapshotClears.equals(List.of(ClearType.Normal.id, ClearType.Normal.id)),
					"D2 #264 2-LN-pass batch MUST return consistent snapshot [5, 5] (NEVER torn [5, 10]): " + snapshotClears);

			// Subsequent readRuleBests returns updated [10, 10]!
			List<Integer> afterClears = new ArrayList<>();
			pda.readRuleBests(SecondaryScoringRule.LR2, (s, sc) -> afterClears.add(sc != null ? sc.getClear() : -1),
					new SongData[]{songA, songB}, 1);
			check(afterClears.equals(List.of(ClearType.Max.id, ClearType.Max.id)),
					"D2 #264 subsequent readRuleBests returns [10, 10], got " + afterClears);
		}
	}

	private static String sha256Hex(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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
		final AtomicInteger fingerprintCalls = new AtomicInteger();
		volatile Runnable onFingerprintHook;

		CountingSongDb(SongDatabaseAccessor delegate) {
			this.delegate = delegate;
		}

		void resetCounters() {
			getSongDatasByHashesCalls.set(0);
			getSongDatasSingleCalls.set(0);
			getSongDatasByParentsCalls.set(0);
			getSongDatasByFoldersCalls.set(0);
			fingerprintCalls.set(0);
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
			fingerprintCalls.incrementAndGet();
			Runnable hook = onFingerprintHook;
			if (hook != null) {
				hook.run();
			}
			return delegate.getFolderLampFingerprint();
		}
		@Override public String getFolderLampQuickStamp() { return delegate.getFolderLampQuickStamp(); }
		@Override public long getSongMetadataRevision() { return delegate.getSongMetadataRevision(); }
	}
}
