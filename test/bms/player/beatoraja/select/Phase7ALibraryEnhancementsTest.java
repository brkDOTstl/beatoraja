package bms.player.beatoraja.select;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.Queue;

import bms.model.BMSModel;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseDataAccessor;
import bms.player.beatoraja.LocalTableFile;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MessageRenderer;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.SystemSoundManager;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableData.TableFolder;
import bms.player.beatoraja.TableDataAccessor;
import bms.player.beatoraja.TableHashIndex;
import bms.player.beatoraja.TableHashIndex.CourseEntry;
import bms.player.beatoraja.TableHashIndex.CourseSource;
import bms.player.beatoraja.TableHashIndex.TableEntry;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.menu.InGameMenuController;
import bms.player.beatoraja.menu.InGameMenuController.LibraryAction;
import bms.player.beatoraja.menu.InGameMenuController.LibraryActionId;
import bms.player.beatoraja.menu.InGameMenuController.RootAction;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.InGameMenuState;
import bms.player.beatoraja.menu.SkinSettingsController;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.FolderBar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.HashBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.select.bar.TableBar;
import bms.player.beatoraja.select.bar.TableLookupBar;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.skin.property.Event;
import bms.player.beatoraja.skin.property.EventFactory;
import bms.player.beatoraja.skin.property.EventFactory.EventType;
import bms.player.beatoraja.song.FolderData;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Headless Phase 7A (Song Library Enhancements) regression suite covering:
 * <ol>
 *   <li>{@link BarSorter#RECENT_PLAYED} descending sort, strict weak ordering transitivity across mixed bar types,
 *       {@code LASTUPDATE}/{@code defaultSorter} compatibility, {@link PlayerConfig} JSON roundtrip, and BEATORAJA/LR2
 *       cold-cache &amp; post-play re-sort.</li>
 *   <li>{@link TableHashIndex#lookupCourses} pure-hash matching (MD5/SHA-256/dual), duplicate-stage preservation,
 *       course-only tables, local {@code course/} &amp; {@code LocalTableFile} with empty URLs (strictly read-only),
 *       and {@link TableLookupBar} combined {@code TableEntryFolderBar} + {@code CourseEntryBar} children.</li>
 *   <li>Enclosing {@link TableBar} {@code F2} ({@link EventType#update_folder}), {@link TableData#writeWithResult} /
 *       {@link TableDataAccessor#writeWithResult} (incl. uppercase {@code .BMT}/{@code .JSON} roundtrip &amp; invalid
 *       {@code TableData} protection), and {@code MainController.executeTableUpdate} rollback + timed toasts.</li>
 *   <li>MusicSelect-only ESC menu {@link View#LIBRARY} ({@link RootActionId#LIBRARY} &amp; all 5 {@link LibraryActionId} actions).</li>
 * </ol>
 */
public final class Phase7ALibraryEnhancementsTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1RecentPlayedSortTransitivityAndCompatibility();
		testSection2TableHashIndexCoursesAndTableLookupBar();
		testSection3EnclosingTableF2WriteWithResultAndTableUpdateToasts();
		testSection4MusicSelectEscMenuLibraryView();
		System.out.println("Phase7ALibraryEnhancementsTest PASSED (" + passedSections
				+ "/4 sections: BarSorter.RECENT_PLAYED transitivity & BEATORAJA/LR2 re-sort, "
				+ "TableHashIndex.lookupCourses & TableLookupBar courses, "
				+ "enclosing TableBar F2 + writeWithResult + executeTableUpdate toasts, "
				+ "MusicSelect ESC menu View.LIBRARY)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1RecentPlayedSortTransitivityAndCompatibility() throws Exception {
		// A. Compatibility invariants
		checkEq(8, BarSorter.defaultSorter.length, "defaultSorter stays 8-element");
		check(BarSorter.RECENT_PLAYED.isScoreDependent(), "RECENT_PLAYED isScoreDependent() == true");
		check(BarSorter.LASTUPDATE.isScoreDependent(), "LASTUPDATE isScoreDependent() == true");

		// Descending date, unplayed/<=0 at bottom, same-second title/difficulty/sha tie-breaker, missing strictly last
		SongBar newest = makeSongBar("Zeta", 3, "sha-z", true, 5000L);
		SongBar older = makeSongBar("Alpha", 3, "sha-a", true, 2000L);
		SongBar tieA = makeSongBar("Same", 1, "sha-1", true, 3000L);
		SongBar tieB = makeSongBar("Same", 2, "sha-2", true, 3000L);
		SongBar tieSameDiff1 = makeSongBar("Same", 2, "sha-0", true, 3000L);
		SongBar zeroDate = makeSongBar("ZeroDate", 1, "sha-zero", true, 0L);
		SongBar negDate = makeSongBar("NegDate", 1, "sha-neg", true, -5L);
		SongBar unplayed = makeSongBar("BetaUnplayed", 1, "sha-unp", true, null);
		SongBar missing = makeSongBar("AAA Missing", 1, "sha-miss", false, 99999L);

		Bar[] arr = { missing, unplayed, negDate, zeroDate, older, tieB, tieSameDiff1, tieA, newest };
		Arrays.sort(arr, BarSorter.RECENT_PLAYED.sorter);
		check(arr[0] == newest, "newest (5000) first");
		check(arr[1] == tieA, "3000 diff 1 before diff 2");
		check(arr[2] == tieSameDiff1, "3000 diff 2 sha-0 before sha-2");
		check(arr[3] == tieB, "3000 diff 2 sha-2");
		check(arr[4] == older, "older (2000) after 3000");
		// Unplayed / <=0 sorted by title (BetaUnplayed, NegDate, ZeroDate)
		check(arr[5] == unplayed && arr[6] == negDate && arr[7] == zeroDate,
				"unplayed and date<=0 sink below played charts in deterministic title order");
		check(arr[8] == missing, "missing chart strictly last even with huge historic date");

		// LASTUPDATE stays ascending
		Bar[] lu = { newest, older, unplayed };
		Arrays.sort(lu, BarSorter.LASTUPDATE.sorter);
		check(lu[0] == older && lu[1] == newest && lu[2] == unplayed, "LASTUPDATE remains ascending with unplayed last");

		// B. D2 #548 strict weak ordering transitivity stress test across mixed Bar types
		Bar[] mixed = {
				makeSongBar("Z New", 3, "s1", true, 9000L),
				makeSongBar("A Old", 2, "s2", true, 1000L),
				makeSongBar("M Tie", 2, "s3", true, 5000L),
				makeSongBar("M Tie", 1, "s4", true, 5000L),
				makeSongBar("M Unplayed", 1, "s5", true, null),
				makeSongBar("A Zero", 1, "s6", true, 0L),
				makeSongBar("Z Missing", 1, "s7", false, 99999L),
				makeSongBar("A Missing", 1, "s8", false, null),
				makeFolderBar("M Folder"),
				makeFolderBar("A Folder"),
				makeFolderBar("Z Folder"),
				makePlainBar("Other Z"),
				makePlainBar("Other A"),
				makePlainBar(null)
		};
		for (int i = 0; i < mixed.length; i++) {
			checkEq(0, BarSorter.RECENT_PLAYED.sorter.compare(mixed[i], mixed[i]), "reflexive at " + i);
			for (int j = 0; j < mixed.length; j++) {
				int cij = Integer.signum(BarSorter.RECENT_PLAYED.sorter.compare(mixed[i], mixed[j]));
				int cji = Integer.signum(BarSorter.RECENT_PLAYED.sorter.compare(mixed[j], mixed[i]));
				checkEq(-cij, cji, "antisymmetric (" + i + "," + j + ")");
				for (int k = 0; k < mixed.length; k++) {
					int cjk = Integer.signum(BarSorter.RECENT_PLAYED.sorter.compare(mixed[j], mixed[k]));
					int cik = Integer.signum(BarSorter.RECENT_PLAYED.sorter.compare(mixed[i], mixed[k]));
					if (cij < 0 && cjk < 0) {
						check(cik < 0, "transitivity (<) violated for (" + i + "," + j + "," + k + ")");
					}
					if (cij == 0 && cjk == 0) {
						check(cik == 0, "transitivity (==) violated for (" + i + "," + j + "," + k + ")");
					}
				}
			}
		}
		Random rng = new Random(777L);
		for (int round = 0; round < 40; round++) {
			List<Bar> shuffled = new ArrayList<>(Arrays.asList(mixed));
			Collections.shuffle(shuffled, rng);
			Bar[] copy = shuffled.toArray(Bar[]::new);
			Arrays.sort(copy, BarSorter.RECENT_PLAYED.sorter);
		}

		// C. PlayerConfig legacy JSON & RECENT_PLAYED persistence roundtrip
		Path tempDir = Files.createTempDirectory("phase7a-sec1-");
		try {
			// Legacy JSON: sort=3 with explicit null sortid -> resolves to defaultSorter[3] == LENGTH;
			// omitted sortid preserves constructor default TITLE while keeping sort=3 without crashing
			Path legacyDir = Files.createDirectories(tempDir.resolve("legacy"));
			Files.writeString(legacyDir.resolve("config_player.json"),
					"{\"id\":\"legacy\",\"name\":\"Legacy\",\"sort\":3,\"sortid\":null}", StandardCharsets.UTF_8);
			PlayerConfig legacy = PlayerConfig.readPlayerConfig(tempDir.toString(), "legacy", ControllerBackend.JINPUT);
			checkEq(BarSorter.defaultSorter[3].name(), legacy.getSortid(), "legacy sort=3 with null sortid maps to LENGTH");

			Path legacyOmitDir = Files.createDirectories(tempDir.resolve("legacy-omit"));
			Files.writeString(legacyOmitDir.resolve("config_player.json"),
					"{\"id\":\"legacy-omit\",\"name\":\"LegacyOmit\",\"sort\":3}", StandardCharsets.UTF_8);
			PlayerConfig legacyOmit = PlayerConfig.readPlayerConfig(tempDir.toString(), "legacy-omit", ControllerBackend.JINPUT);
			checkEq(3, legacyOmit.getSort(), "legacy omitted sortid preserves numeric sort=3");
			checkEq(BarSorter.TITLE.name(), legacyOmit.getSortid(), "legacy omitted sortid loads cleanly");

			// RECENT_PLAYED roundtrip
			Path rpDir = Files.createDirectories(tempDir.resolve("recent"));
			PlayerConfig rp = new PlayerConfig();
			rp.setId("recent");
			rp.setName("Recent");
			rp.setSortid(BarSorter.RECENT_PLAYED.name());
			check(PlayerConfig.writeWithResult(tempDir.toString(), rp), "write RECENT_PLAYED profile");
			PlayerConfig rpReloaded = PlayerConfig.readPlayerConfig(tempDir.toString(), "recent", ControllerBackend.JINPUT);
			checkEq(BarSorter.RECENT_PLAYED.name(), rpReloaded.getSortid(), "RECENT_PLAYED sortid roundtrips cleanly");

			// Unknown sortid falls back to defaultSorter[sort]
			Path unknownDir = Files.createDirectories(tempDir.resolve("unknown"));
			Files.writeString(unknownDir.resolve("config_player.json"),
					"{\"id\":\"unknown\",\"name\":\"Unknown\",\"sort\":2,\"sortid\":\"BOGUS_SORTER_999\"}",
					StandardCharsets.UTF_8);
			PlayerConfig unknown = PlayerConfig.readPlayerConfig(tempDir.toString(), "unknown", ControllerBackend.JINPUT);
			checkEq(BarSorter.defaultSorter[2].name(), unknown.getSortid(), "unknown sortid falls back cleanly");

			// D. PrimaryScoreDataCache (BEATORAJA & LR2) + cold-cache BarContentsLoaderThread re-sort + refreshAfterResult re-sort
			try (SelectFixture fx = new SelectFixture(tempDir.resolve("play"))) {
				BMSModel modelOld = writeAndDecodeChart(fx.root, "old.bme",
						"#PLAYER 1\n#TITLE OldChart\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
				BMSModel modelNew = writeAndDecodeChart(fx.root, "new.bme",
						"#PLAYER 1\n#TITLE NewChart\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00113:01\n#00214:01\n");
				SongData songOld = new SongData(modelOld, false);
				SongData songNew = new SongData(modelNew, false);

				// Write BEATORAJA scores with distinct dates (set date directly via SQL or sleep? Wait: PlayDataAccessor uses epoch seconds!
				// Write modelOld first, then update its date in score.db to now - 500, and write modelNew at now!)
				writeBeatorajaScore(fx.data, modelOld, 0, 1, 0, ClearType.Easy);
				writeBeatorajaScore(fx.data, modelNew, 0, 1, 0, ClearType.Normal);
				updateScoreDateInDb(fx.playerDir.resolve("score.db"), modelOld.getSHA256(), 1_700_000_100L);
				updateScoreDateInDb(fx.playerDir.resolve("score.db"), modelNew.getSHA256(), 1_700_000_900L);

				// Also write LR2 scores with REVERSED recency (modelOld played MORE recently under LR2!)
				writeLr2Attempt(fx.data, modelNew.getSHA256(), 0, 1, 0, ClearType.Easy);
				writeLr2Attempt(fx.data, modelOld.getSHA256(), 0, 1, 0, ClearType.Hard);
				updateScoreDateInDb(fx.playerDir.resolve("score_lr2.db"), modelNew.getSHA256(), 1_700_000_200L);
				updateScoreDateInDb(fx.playerDir.resolve("score_lr2.db"), modelOld.getSHA256(), 1_700_000_800L);

				fx.player.setSortid(BarSorter.RECENT_PLAYED.name());
				fx.player.setLr2Mode(false);
				fx.primaryCache.clear();

				// Cold-cache BarContentsLoaderThread re-sort under BEATORAJA -> modelNew (900) before modelOld (100)
				SongBar barOld = new SongBar(songOld);
				SongBar barNew = new SongBar(songNew);
				ContainerBar container = new ContainerBar(fx.selector, "RecentTest", new Bar[] { barOld, barNew });
				fx.updateAndDrain(container);
				check(fx.barManager.currentsongs[0] == barNew && fx.barManager.currentsongs[1] == barOld,
						"BEATORAJA cold-cache RECENT_PLAYED puts newer chart first");

				// Post-play refreshAfterResult re-sort: play modelOld NOW -> moves modelOld to index 0!
				writeBeatorajaScore(fx.data, modelOld, 0, 2, 0, ClearType.Hard);
				fx.primaryCache.update(songOld, 0);
				check(fx.barManager.refreshAfterResult(songOld, null), "refreshAfterResult succeeds");
				check(fx.barManager.currentsongs[0] == barOld && fx.barManager.currentsongs[1] == barNew,
						"refreshAfterResult re-sorts newly played chart to top under RECENT_PLAYED");

				// Switch to LR2 primary rule -> cold-cache BarContentsLoaderThread sorts by LR2 score dates (old=800 > new=200)
				fx.player.setLr2Mode(true);
				fx.primaryCache.clear();
				SongBar lr2BarNew = new SongBar(songNew);
				SongBar lr2BarOld = new SongBar(songOld);
				ContainerBar lr2Container = new ContainerBar(fx.selector, "RecentLr2", new Bar[] { lr2BarNew, lr2BarOld });
				fx.updateAndDrain(lr2Container);
				check(fx.barManager.currentsongs[0] == lr2BarOld && fx.barManager.currentsongs[1] == lr2BarNew,
						"LR2 cold-cache RECENT_PLAYED orders by LR2 score.date descending");
			}
			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2TableHashIndexCoursesAndTableLookupBar() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7a-sec2-");
		try {
			TableHashIndex.clearCacheForTest();
			Path tableDir = Files.createDirectories(tempDir.resolve("tables"));
			TableDataAccessor tda = new TableDataAccessor(tableDir.toString());

			String md5Only = "1".repeat(32);
			String shaOnly = "a".repeat(64);
			String dualMd5 = "2".repeat(32);
			String dualSha = "b".repeat(64);
			String dupMd5 = "3".repeat(32);
			String localCourseSha = "c".repeat(64);
			String localTableMd5 = "4".repeat(32);

			// Table 1: has folders AND a course with duplicate chart at stage 1 AND stage 3 + dual-hash at stage 2
			TableData td1 = new TableData();
			td1.setUrl("http://example.test/t1");
			td1.setName("MainTable");
			TableFolder f1 = new TableFolder();
			f1.setName("★10");
			f1.setSong(new SongData[] { hashSong(dupMd5, "", "Duplicate Title") });
			td1.setFolder(new TableFolder[] { f1 });

			CourseData c1 = new CourseData();
			c1.setName("Dan 1");
			c1.setSong(new SongData[] {
					hashSong(dupMd5, "", "Duplicate Title"),
					hashSong(dualMd5, dualSha, "Dual Title"),
					hashSong(dupMd5, "", "Duplicate Title"),
					hashSong("", shaOnly, "ShaOnly Title")
			});
			td1.setCourse(new CourseData[] { c1 });
			check(tda.writeWithResult(td1), "write td1");

			// Table 2: COURSE-ONLY TableData (empty folders, non-empty courses) with dupMd5 and md5Only
			TableData td2 = new TableData();
			td2.setUrl("http://example.test/t2");
			td2.setName("CourseOnlyTable");
			td2.setFolder(new TableFolder[0]);
			CourseData c2 = new CourseData();
			c2.setName("Skill Course");
			c2.setSong(new SongData[] {
					hashSong(md5Only, "", "Md5Only Title"),
					hashSong(dupMd5, "", "Duplicate Title")
			});
			td2.setCourse(new CourseData[] { c2 });
			check(tda.writeWithResult(td2), "write course-only td2");

			// LocalTableFile (default.json in tableDir) with a course (not in urlList!)
			TableData localTd = new TableData();
			localTd.setUrl("");
			localTd.setName("LocalCustomTable");
			localTd.setFolder(new TableFolder[0]);
			CourseData lc = new CourseData();
			lc.setName("Local Dan");
			lc.setSong(new SongData[] { hashSong(localTableMd5, "", "LocalTable Song") });
			localTd.setCourse(new CourseData[] { lc });
			check(tda.writeWithResult(localTd, LocalTableFile.FILE_NAME), "write default.json local table");

			String[] urls = { "http://example.test/t1", "http://example.test/t2" };

			// A. MD5-only, SHA-256-only, and dual MD5+SHA-256 (deduplicated to 1 on same stage slot)
			List<CourseEntry> md5Hits = TableHashIndex.lookupCourses(tableDir.toString(), urls, hashSong(md5Only, "", "Wrong"));
			checkEq(1, md5Hits.size(), "MD5-only hits CourseOnlyTable");
			checkEq("CourseOnlyTable", md5Hits.get(0).tableName(), "MD5-only tableName");
			checkEq("Skill Course", md5Hits.get(0).courseName(), "MD5-only courseName");
			checkEq(1, md5Hits.get(0).stageIndex(), "MD5-only 1-based stageIndex == 1");
			checkEq(2, md5Hits.get(0).totalStages(), "MD5-only totalStages == 2");

			List<CourseEntry> shaHits = TableHashIndex.lookupCourses(tableDir.toString(), urls, hashSong("", shaOnly, "Wrong"));
			checkEq(1, shaHits.size(), "SHA-256-only hits MainTable Dan 1");
			checkEq(4, shaHits.get(0).stageIndex(), "SHA-256-only stageIndex == 4");
			checkEq(4, shaHits.get(0).totalStages(), "SHA-256-only totalStages == 4");

			List<CourseEntry> dualHits = TableHashIndex.lookupCourses(tableDir.toString(), urls, hashSong(dualMd5, dualSha, "Wrong"));
			checkEq(1, dualHits.size(), "dual MD5+SHA-256 on same stage slot deduplicates to 1");
			checkEq(2, dualHits.get(0).stageIndex(), "dual hit stageIndex == 2");

			// B. Pure-hash rule: song missing BOTH hashes NEVER matches by title even with identical title!
			List<CourseEntry> noHashHits = TableHashIndex.lookupCourses(tableDir.toString(), urls, hashSong("", "", "Duplicate Title"));
			check(noHashHits.isEmpty(), "empty hashes NEVER match by title");

			// C. Duplicate chart preservation across stage 1 & stage 3 of Dan 1 + stage 2 of Skill Course (3 total!)
			List<CourseEntry> dupHits = TableHashIndex.lookupCourses(tableDir.toString(), urls, hashSong(dupMd5, "", "Any"));
			checkEq(3, dupHits.size(), "all 3 duplicate stage hits preserved: " + dupHits);
			checkEq("MainTable", dupHits.get(0).tableName(), "dup[0] MainTable");
			checkEq(1, dupHits.get(0).stageIndex(), "dup[0] stage 1");
			checkEq(4, dupHits.get(0).totalStages(), "dup[0] total 4");
			checkEq("MainTable", dupHits.get(1).tableName(), "dup[1] MainTable");
			checkEq(3, dupHits.get(1).stageIndex(), "dup[1] stage 3");
			checkEq("CourseOnlyTable", dupHits.get(2).tableName(), "dup[2] CourseOnlyTable");
			checkEq(2, dupHits.get(2).stageIndex(), "dup[2] stage 2");

			// D. Local course/ directory + LocalTableFile with EMPTY urls (strictly read-only!)
			Path missingCourseDir = tempDir.resolve("nonexistent-courses");
			check(!Files.exists(missingCourseDir), "precondition: nonexistent-courses absent");
			List<CourseEntry> emptyUrlLocalTableHits = TableHashIndex.lookupCourses(
					tableDir.toString(), new String[0], missingCourseDir.toString(), hashSong(localTableMd5, "", "Any"));
			check(!Files.exists(missingCourseDir), "lookupCourses MUST NOT create missing coursedir!");
			checkEq(1, emptyUrlLocalTableHits.size(), "empty urls still finds LocalTableFile default.json course");
			checkEq("LocalCustomTable", emptyUrlLocalTableHits.get(0).tableName(), "local table name");
			checkEq("Local Dan", emptyUrlLocalTableHits.get(0).courseName(), "local course name");

			// Now create local course dir via CourseDataAccessor and verify lookup + write invalidation!
			Path courseDir = Files.createDirectories(tempDir.resolve("course"));
			CourseDataAccessor cda = new CourseDataAccessor(courseDir.toString());
			CourseData localC1 = new CourseData();
			localC1.setName("My Custom Course");
			localC1.setSong(new SongData[] { hashSong("", localCourseSha, "LocalC") });
			cda.write("custom", new CourseData[] { localC1 });

			List<CourseEntry> localCourseHits = TableHashIndex.lookupCourses(
					tableDir.toString(), new String[0], courseDir.toString(), hashSong("", localCourseSha, "Any"));
			checkEq(1, localCourseHits.size(), "local course/ hit found with empty urls");
			checkEq("", localCourseHits.get(0).tableUrl(), "local course tableUrl empty");
			checkEq("COURSE / custom", localCourseHits.get(0).tableName(), "local course tableName == COURSE / custom");
			checkEq("My Custom Course", localCourseHits.get(0).courseName(), "local courseName");
			checkEq(1, localCourseHits.get(0).stageIndex(), "local course stageIndex == 1");
			checkEq(1, localCourseHits.get(0).totalStages(), "local course totalStages == 1");

			// Overwrite via CourseDataAccessor.write -> invalidates course cache immediately!
			CourseData localC2 = new CourseData();
			localC2.setName("Updated Custom Course");
			localC2.setSong(new SongData[] { hashSong(md5Only, "", "S1"), hashSong("", localCourseSha, "LocalC") });
			cda.write("custom", new CourseData[] { localC2 });
			List<CourseEntry> updatedHits = TableHashIndex.lookupCourses(
					tableDir.toString(), new String[0], courseDir.toString(), hashSong("", localCourseSha, "Any"));
			checkEq(1, updatedHits.size(), "updated local course hit");
			checkEq("Updated Custom Course", updatedHits.get(0).courseName(), "CourseDataAccessor.write invalidated cache");
			checkEq(2, updatedHits.get(0).stageIndex(), "updated stageIndex == 2");
			checkEq(2, updatedHits.get(0).totalStages(), "updated totalStages == 2");

			// E. TableLookupBar exposes both TableEntryFolderBar and CourseEntryBar children with exact formatting
			try (SelectFixture fx = new SelectFixture(tempDir.resolve("lookup"))) {
				fx.config.setTablepath(tableDir.toString());
				fx.config.setTableURL(urls);
				SongData querySong = hashSong(dupMd5, "", "Duplicate Title");
				List<TableEntry> tableEntries = TableHashIndex.lookupAll(tableDir.toString(), urls, querySong);
				List<CourseEntry> courseEntries = TableHashIndex.lookupCourses(tableDir.toString(), urls, courseDir.toString(), querySong);
				TableLookupBar lookupBar = new TableLookupBar(fx.selector, querySong, tableEntries, courseEntries);
				checkEq(tableEntries.size(), lookupBar.getEntries().size(), "TableLookupBar.getEntries() size");
				checkEq(courseEntries.size(), lookupBar.getCourseEntries().size(), "TableLookupBar.getCourseEntries() size");
				Bar[] children = lookupBar.getChildren();
				checkEq(1 + 3, children.length, "1 TableEntryFolderBar + 3 CourseEntryBars");
				check(children[0] instanceof TableLookupBar.TableEntryFolderBar, "child 0 is TableEntryFolderBar");
				checkEq("MainTable / ★10", children[0].getTitle(), "TableEntryFolderBar title");
				check(children[1] instanceof TableLookupBar.CourseEntryBar, "child 1 is CourseEntryBar");
				checkEq("MainTable / Dan 1 (#1/4)", children[1].getTitle(), "CourseEntryBar 1 title");
				checkEq("MainTable / Dan 1 (#3/4)", children[2].getTitle(), "CourseEntryBar 2 title");
				checkEq("CourseOnlyTable / Skill Course (#2/2)", children[3].getTitle(), "CourseEntryBar 3 title");
				Bar[] courseSongs = ((TableLookupBar.CourseEntryBar) children[1]).getChildren();
				checkEq(4, courseSongs.length, "CourseEntryBar.getChildren() resolves all 4 stage SongBars");

				// F. #554: Duplicate course names in SAME table + across TWO local JSON files + CourseEntryBar enclosing TableBar guard
				String sameNameShaA = "d".repeat(64);
				String sameNameShaB = "e".repeat(64);
				TableData dupNameTd = new TableData();
				dupNameTd.setUrl("http://example.test/dupname");
				dupNameTd.setName("DupNameTable");
				dupNameTd.setFolder(new TableFolder[0]);
				CourseData sameDan0 = new CourseData();
				sameDan0.setName("SameDan");
				sameDan0.setSong(new SongData[] { hashSong("", sameNameShaA, "ChartA") });
				CourseData sameDan1 = new CourseData();
				sameDan1.setName("SameDan");
				sameDan1.setSong(new SongData[] { hashSong("", sameNameShaB, "ChartB") });
				dupNameTd.setCourse(new CourseData[] { sameDan0, sameDan1 });
				check(tda.writeWithResult(dupNameTd), "write DupNameTable");
				String[] dupUrls = { "http://example.test/dupname" };
				fx.config.setTableURL(dupUrls);

				List<CourseEntry> hitsA = TableHashIndex.lookupCourses(tableDir.toString(), dupUrls, courseDir.toString(),
						hashSong("", sameNameShaA, "Any"));
				List<CourseEntry> hitsB = TableHashIndex.lookupCourses(tableDir.toString(), dupUrls, courseDir.toString(),
						hashSong("", sameNameShaB, "Any"));
				checkEq(1, hitsA.size(), "dup-name table course 0 hit");
				checkEq(1, hitsB.size(), "dup-name table course 1 hit");
				checkEq(CourseSource.TABLE, hitsA.get(0).source(), "table course source == TABLE");
				Bar[] resolvedA = new TableLookupBar.CourseEntryBar(fx.selector, hitsA.get(0)).getChildren();
				Bar[] resolvedB = new TableLookupBar.CourseEntryBar(fx.selector, hitsB.get(0)).getChildren();
				checkEq(1, resolvedA.length, "resolvedA length == 1");
				checkEq(1, resolvedB.length, "resolvedB length == 1");
				checkEq(sameNameShaA, ((SongBar) resolvedA[0]).getSongData().getSha256(),
						"#554: duplicate course name in same table resolves exact course 0");
				checkEq(sameNameShaB, ((SongBar) resolvedB[0]).getSongData().getSha256(),
						"#554: duplicate course name in same table resolves exact course 1");

				// Across TWO separate local JSON files with identical course name
				String localShaA = "f".repeat(64);
				String localShaB = "0".repeat(63) + "1";
				CourseData sharedA = new CourseData();
				sharedA.setName("SharedLocalDan");
				sharedA.setSong(new SongData[] { hashSong("", localShaA, "LocalA") });
				CourseData sharedB = new CourseData();
				sharedB.setName("SharedLocalDan");
				sharedB.setSong(new SongData[] { hashSong("", localShaB, "LocalB") });
				cda.write("packA", new CourseData[] { sharedA });
				cda.write("packB", new CourseData[] { sharedB });
				List<CourseEntry> locHitsA = TableHashIndex.lookupCourses(tableDir.toString(), dupUrls, courseDir.toString(),
						hashSong("", localShaA, "Any"));
				List<CourseEntry> locHitsB = TableHashIndex.lookupCourses(tableDir.toString(), dupUrls, courseDir.toString(),
						hashSong("", localShaB, "Any"));
				checkEq(1, locHitsA.size(), "local packA hit");
				checkEq(1, locHitsB.size(), "local packB hit");
				checkEq(CourseSource.LOCAL_COURSE, locHitsA.get(0).source(), "local course source == LOCAL_COURSE");
				Bar[] locResA = new TableLookupBar.CourseEntryBar(fx.selector, locHitsA.get(0)).getChildren();
				Bar[] locResB = new TableLookupBar.CourseEntryBar(fx.selector, locHitsB.get(0)).getChildren();
				checkEq(localShaA, ((SongBar) locResA[0]).getSongData().getSha256(),
						"#554: duplicate local course name resolves exact packA file");
				checkEq(localShaB, ((SongBar) locResB[0]).getSongData().getSha256(),
						"#554: duplicate local course name resolves exact packB file");

				// BarManager.findEnclosingTableBar on CourseEntryBar: remote TABLE matches; same-named LOCAL_COURSE does NOT!
				TableBar remoteTb = new TableBar(fx.selector, dupNameTd, stubAccessor("DupNameTable", () -> null, t -> false));
				set(fx.barManager, BarManager.class, "tables", new TableBar[] { remoteTb });
				@SuppressWarnings("unchecked")
				Queue<DirectoryBar> lookupDir = (Queue<DirectoryBar>) getField(fx.barManager, BarManager.class, "dir");
				lookupDir.clear();
				lookupDir.addLast(new TableLookupBar.CourseEntryBar(fx.selector, hitsA.get(0)));
				check(fx.barManager.findEnclosingTableBar(makeSongBar("X", 1, sameNameShaA, true, null)) == remoteTb,
						"#554: CourseEntryBar(source=TABLE) resolves enclosing remote TableBar");

				CourseEntry spoofedLocalWithSameTableName = new CourseEntry(
						0, CourseSource.LOCAL_COURSE, "", "DupNameTable", locHitsA.get(0).sourceFile(), 0,
						"SameDan", 1, 1, "", localShaA);
				lookupDir.clear();
				lookupDir.addLast(new TableLookupBar.CourseEntryBar(fx.selector, spoofedLocalWithSameTableName));
				check(fx.barManager.findEnclosingTableBar(makeSongBar("X", 1, localShaA, true, null)) == null,
						"#554: CourseEntryBar(source=LOCAL_COURSE) NEVER matches same-named remote TableBar");

				// #573: Shared CourseDataAccessor.readFileReadOnly (single source of truth for TableHashIndex & TableLookupBar)
				Path sharedMissingCourseDir = tempDir.resolve("never-created-course-dir");
				CourseData[] missingRead = CourseDataAccessor.readFileReadOnly(sharedMissingCourseDir.resolve("absent.json"));
				checkEq(0, missingRead.length, "#573: readFileReadOnly returns empty on missing file");
				check(!Files.exists(sharedMissingCourseDir), "#573: readFileReadOnly never creates directories");

				Path singleCourseFile = tempDir.resolve("single-course.json");
				CourseData singleCourse = new CourseData();
				singleCourse.setName("SingleObjectCourse");
				String singleSha = "e".repeat(64);
				singleCourse.setSong(new SongData[] { hashSong("", singleSha, "SingleStage") });
				Json singleJson = new Json();
				singleJson.setOutputType(com.badlogic.gdx.utils.JsonWriter.OutputType.json);
				Files.writeString(singleCourseFile, singleJson.prettyPrint(singleCourse), StandardCharsets.UTF_8);

				AtomicInteger courseOpened = new AtomicInteger();
				AtomicInteger courseClosed = new AtomicInteger();
				Path trackedSingleCourse = wrapPathWithStreamCounter(singleCourseFile, courseOpened, courseClosed);
				CourseData[] parsedSingle = CourseDataAccessor.readFileReadOnly(trackedSingleCourse);
				checkEq(1, parsedSingle.length, "#573: readFileReadOnly supports single-object JSON fallback");
				checkEq("SingleObjectCourse", parsedSingle[0].getName(), "#573: single-object course name preserved");
				check(courseOpened.get() >= 2 && courseOpened.get() == courseClosed.get(),
						"#573: readFileReadOnly closes every opened stream across array->single fallback");

				CourseEntry singleEntry = new CourseEntry(
						0, CourseSource.LOCAL_COURSE, "", "Local Course", singleCourseFile.toAbsolutePath().toString(), 0,
						"SingleObjectCourse", 1, 1, "", singleSha);
				Bar[] singleChildren = new TableLookupBar.CourseEntryBar(fx.selector, singleEntry).getChildren();
				checkEq(1, singleChildren.length, "#573: CourseEntryBar resolves single-object local course via shared reader");
				checkEq(singleSha, ((SongBar) singleChildren[0]).getSongData().getSha256(),
						"#573: CourseEntryBar resolved stage matches single-object local course");
			}

			passedSections++;
		} finally {
			TableHashIndex.clearCacheForTest();
			TestFiles.deleteTree(tempDir);
		}
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3EnclosingTableF2WriteWithResultAndTableUpdateToasts() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7a-sec3-");
		try {
			TableHashIndex.clearCacheForTest();

			// A. TableData.writeWithResult / TableDataAccessor.writeWithResult + D2 #550 checks (.BMT/.JSON & invalid TableData)
			Path tableDir = Files.createDirectories(tempDir.resolve("tables"));
			TableDataAccessor tda = new TableDataAccessor(tableDir.toString());

			TableData validTd = new TableData();
			validTd.setUrl("http://example.test/valid");
			validTd.setName("ValidTable");
			TableFolder vf = new TableFolder();
			vf.setName("Lv1");
			vf.setSong(new SongData[] { hashSong("1".repeat(32), "", "Chart1") });
			validTd.setFolder(new TableFolder[] { vf });

			// Uppercase .BMT and .JSON roundtrip (#442 item 4a)
			Path upperBmt = tableDir.resolve("UPPER_CASE.BMT");
			Path upperJson = tableDir.resolve("UPPER_CASE.JSON");
			check(TableData.writeWithResult(upperBmt, validTd), "writeWithResult succeeds on uppercase .BMT");
			TableData readUpperBmt = TableData.read(upperBmt);
			check(readUpperBmt != null && "ValidTable".equals(readUpperBmt.getName()), "TableData.read reads uppercase .BMT");
			check(TableData.writeWithResult(upperJson, validTd), "writeWithResult succeeds on uppercase .JSON");
			TableData readUpperJson = TableData.read(upperJson);
			check(readUpperJson != null && "ValidTable".equals(readUpperJson.getName()), "TableData.read reads uppercase .JSON");

			// #566: Truncated 3-byte GZIP header (.BmT and .bmt) MUST close the underlying raw InputStream immediately
			// without waiting for GC (fails deterministically on pre-fix code where opened=160, closed=0).
			byte[] truncatedGzipHeader = new byte[] { 0x1f, (byte) 0x8b, 0x08 };
			Path brokenMixedBmt = tableDir.resolve("truncated_header.BmT");
			Path brokenLowerBmt = tableDir.resolve("truncated_header.bmt");
			Files.write(brokenMixedBmt, truncatedGzipHeader);
			Files.write(brokenLowerBmt, truncatedGzipHeader);

			AtomicInteger mixedOpened = new AtomicInteger();
			AtomicInteger mixedClosed = new AtomicInteger();
			Path trackedMixedBmt = wrapPathWithStreamCounter(brokenMixedBmt, mixedOpened, mixedClosed);
			for (int i = 0; i < 160; i++) {
				check(TableData.read(trackedMixedBmt) == null, "#566: truncated .BmT returns null on iter " + i);
			}
			checkEq(160, mixedOpened.get(), "#566: 160 streams opened for truncated .BmT");
			checkEq(160, mixedClosed.get(), "#566: all 160 raw streams closed immediately for truncated .BmT (no FD leak)");

			AtomicInteger lowerOpened = new AtomicInteger();
			AtomicInteger lowerClosed = new AtomicInteger();
			Path trackedLowerBmt = wrapPathWithStreamCounter(brokenLowerBmt, lowerOpened, lowerClosed);
			for (int i = 0; i < 160; i++) {
				check(TableData.read(trackedLowerBmt) == null, "#566: truncated .bmt returns null on iter " + i);
			}
			checkEq(160, lowerOpened.get(), "#566: 160 streams opened for truncated .bmt");
			checkEq(160, lowerClosed.get(), "#566: all 160 raw streams closed immediately for truncated .bmt (no FD leak)");

			// Recovery after bad header: overwrite with valid .BmT and verify read + close parity
			check(TableData.writeWithResult(brokenMixedBmt, validTd), "#566: overwrite broken .BmT with valid table");
			TableData recoveredMixed = TableData.read(trackedMixedBmt);
			check(recoveredMixed != null && "ValidTable".equals(recoveredMixed.getName()),
					"#566: valid .BmT reads cleanly after truncated-header failures");
			checkEq(161, mixedOpened.get(), "#566: recovery opened stream #161");
			checkEq(161, mixedClosed.get(), "#566: recovery closed stream #161 cleanly");

			// Valid .JSON through counting wrapper also closes exactly once per open
			AtomicInteger jsonOpened = new AtomicInteger();
			AtomicInteger jsonClosed = new AtomicInteger();
			Path trackedUpperJson = wrapPathWithStreamCounter(upperJson, jsonOpened, jsonClosed);
			TableData trackedJsonTd = TableData.read(trackedUpperJson);
			check(trackedJsonTd != null && "ValidTable".equals(trackedJsonTd.getName()),
					"#566: valid .JSON reads cleanly through counting Path");
			checkEq(1, jsonOpened.get(), "#566: valid .JSON opened 1 stream");
			checkEq(1, jsonClosed.get(), "#566: valid .JSON closed 1 stream");

			// Invalid TableData (non-empty name, 0 folders, 0 courses) returns false and preserves existing valid file (#442 item 4b)
			byte[] originalBmtBytes = Files.readAllBytes(upperBmt);
			TableData invalidTd = new TableData();
			invalidTd.setUrl("http://example.test/valid");
			invalidTd.setName("InvalidEmptyTable");
			invalidTd.setFolder(new TableFolder[0]);
			invalidTd.setCourse(new CourseData[0]);
			check(!invalidTd.validate(), "precondition: empty-folder empty-course TableData is invalid");
			check(!TableData.writeWithResult(upperBmt, invalidTd), "writeWithResult rejects invalid TableData");
			check(Arrays.equals(originalBmtBytes, Files.readAllBytes(upperBmt)),
					"invalid TableData writeWithResult leaves original valid file bytes untouched");

			// Write error (target path is a directory) returns false WITHOUT invalidating TableHashIndex!
			Path dirBlocker = Files.createDirectories(tableDir.resolve("dir_blocker.bmt"));
			// Prime TableHashIndex cache on a clean sibling directory
			Path cleanIdxDir = Files.createDirectories(tempDir.resolve("clean-idx"));
			TableDataAccessor cleanTda = new TableDataAccessor(cleanIdxDir.toString());
			check(cleanTda.writeWithResult(validTd), "seed cleanIdxDir");
			String[] cleanUrls = { "http://example.test/valid" };
			TableHashIndex.clearCacheForTest();
			check(TableHashIndex.lookupAll(cleanIdxDir.toString(), cleanUrls, hashSong("1".repeat(32), "", "Chart1")).size() == 1,
					"prime TableHashIndex");
			long buildsBeforeFail = TableHashIndex.buildCountForTest();
			Files.createDirectories(cleanIdxDir.resolve("cannot_overwrite.bmt"));
			check(!cleanTda.writeWithResult(validTd, "cannot_overwrite.bmt"),
					"TableDataAccessor.writeWithResult returns false when target is a directory");
			// Lookup again -> cache should NOT have been invalidated by the failed write!
			// (Note: directory was created before lookup check; prime after creating blocker directory to verify generation unchanged!)
			TableHashIndex.clearCacheForTest();
			TableHashIndex.lookupAll(cleanIdxDir.toString(), cleanUrls, hashSong("1".repeat(32), "", "Chart1"));
			long buildsPrime = TableHashIndex.buildCountForTest();
			check(!cleanTda.writeWithResult(validTd, "cannot_overwrite.bmt"), "failed write returns false");
			TableHashIndex.lookupAll(cleanIdxDir.toString(), cleanUrls, hashSong("1".repeat(32), "", "Chart1"));
			checkEq(buildsPrime, TableHashIndex.buildCountForTest(),
					"failed TableDataAccessor.writeWithResult does NOT invalidate TableHashIndex");
			check(Files.isDirectory(dirBlocker), "dirBlocker still directory");

			// B. MainController.executeTableUpdate: read()==null, invalid TableData, writeWithResult()==false, RuntimeException, and success!
			try (SelectFixture fx = new SelectFixture(tempDir.resolve("exec"))) {
				RecordingMessageRenderer renderer = RecordingMessageRenderer.create();
				Object shutdown = newDatabaseShutdownCoordinator();

				// 1. read() == null -> keeps previous table, stops progress msg, leaves timed failure toast
				TableDataAccessor.TableAccessor nullReader = stubAccessor("NullTable", () -> null, td -> true);
				TableBar bar1 = new TableBar(fx.selector, validTd, nullReader);
				check(!invokeExecuteTableUpdate(shutdown, bar1, renderer), "read()==null returns false");
				checkEq("ValidTable", bar1.getTitle(), "read()==null preserves previous TableBar data");
				assertProgressStoppedAndToastActive(renderer, "Table update failed : ValidTable");

				// 2. invalid TableData -> keeps previous table, leaves timed failure toast (#442 item 4b)
				renderer.clear();
				AtomicBoolean invalidWriteCalled = new AtomicBoolean(false);
				TableDataAccessor.TableAccessor invalidReader = stubAccessor("ValidTable", () -> invalidTd, td -> {
					invalidWriteCalled.set(true);
					return true;
				});
				TableBar barInvalid = new TableBar(fx.selector, validTd, invalidReader);
				check(!invokeExecuteTableUpdate(shutdown, barInvalid, renderer), "invalid TableData returns false");
				check(!invalidWriteCalled.get(), "invalid TableData never calls writeWithResult");
				checkEq("ValidTable", barInvalid.getTitle(), "invalid TableData preserves previous TableBar data");
				assertProgressStoppedAndToastActive(renderer, "Table update failed : ValidTable");

				// 3. writeWithResult() == false -> keeps previous table, leaves timed failure toast
				renderer.clear();
				TableData replacementTd = new TableData();
				replacementTd.setUrl("http://example.test/valid");
				replacementTd.setName("ReplacementTable");
				replacementTd.setFolder(new TableFolder[] { vf });
				TableDataAccessor.TableAccessor failWriter = stubAccessor("ValidTable", () -> replacementTd, td -> false);
				TableBar bar2 = new TableBar(fx.selector, validTd, failWriter);
				check(!invokeExecuteTableUpdate(shutdown, bar2, renderer), "writeWithResult()==false returns false");
				checkEq("ValidTable", bar2.getTitle(), "writeWithResult()==false preserves previous TableBar data");
				assertProgressStoppedAndToastActive(renderer, "Table update failed : ValidTable");

				// 4. RuntimeException -> keeps previous table, leaves timed failure toast
				renderer.clear();
				TableDataAccessor.TableAccessor throwingReader = stubAccessor("ValidTable", () -> {
					throw new IllegalStateException("network boom");
				}, td -> true);
				TableBar bar3 = new TableBar(fx.selector, validTd, throwingReader);
				check(!invokeExecuteTableUpdate(shutdown, bar3, renderer), "RuntimeException returns false");
				checkEq("ValidTable", bar3.getTitle(), "RuntimeException preserves previous TableBar data");
				assertProgressStoppedAndToastActive(renderer, "Table update failed : ValidTable");

				// 5. #555: songDatabase throws inside TableBar.prepareTableData -> executeTableUpdate returns false,
				// writeCalls == 0, old TableBar title/levels/grades/children untouched, timed failure toast active!
				renderer.clear();
				java.util.concurrent.atomic.AtomicInteger writeCallsOnPrepareFail = new java.util.concurrent.atomic.AtomicInteger(0);
				TableData courseReplacementTd = new TableData();
				courseReplacementTd.setUrl("http://example.test/valid");
				courseReplacementTd.setName("ShouldNeverCommit");
				courseReplacementTd.setFolder(new TableFolder[] { vf });
				CourseData rc = new CourseData();
				rc.setName("CourseTriggeringSongDb");
				rc.setSong(new SongData[] { hashSong("1".repeat(32), "", "Chart1") });
				courseReplacementTd.setCourse(new CourseData[] { rc });

				TableBar barPrepareFail = new TableBar(fx.selector, validTd,
						stubAccessor("ValidTable", () -> courseReplacementTd, td -> {
							writeCallsOnPrepareFail.incrementAndGet();
							return true;
						}));
				HashBar[] origLevels = barPrepareFail.getLevels();
				GradeBar[] origGrades = barPrepareFail.getGrades();
				Bar[] origChildren = barPrepareFail.getChildren();

				SongDatabaseAccessor prevSelSongDb = (SongDatabaseAccessor) getField(fx.selector, MusicSelector.class, "songdb");
				SongDatabaseAccessor throwingSongDb = (SongDatabaseAccessor) Proxy.newProxyInstance(
						SongDatabaseAccessor.class.getClassLoader(),
						new Class<?>[] { SongDatabaseAccessor.class },
						(proxy, method, args) -> {
							if ("getSongDatas".equals(method.getName())) {
								throw new IllegalStateException("songdb prepare boom");
							}
							Class<?> rt = method.getReturnType();
							if (rt == SongData[].class) return new SongData[0];
							if (rt == FolderData[].class) return new FolderData[0];
							if (rt == boolean.class) return false;
							if (rt == int.class) return 0;
							if (rt == long.class) return 0L;
							return null;
						});
				try {
					set(fx.selector, MusicSelector.class, "songdb", throwingSongDb);
					check(!invokeExecuteTableUpdate(shutdown, barPrepareFail, renderer),
							"#555: songDatabase throw inside prepareTableData returns false");
					checkEq(0, writeCallsOnPrepareFail.get(),
							"#555: prepareTableData failure leaves writeCalls == 0 (no disk write!)");
					checkEq("ValidTable", barPrepareFail.getTitle(), "#555: old TableBar title untouched");
					check(barPrepareFail.getLevels() == origLevels
							&& barPrepareFail.getGrades() == origGrades
							&& barPrepareFail.getChildren() == origChildren,
							"#555: old TableBar levels/grades/children untouched (zero half-updated state)");
					assertProgressStoppedAndToastActive(renderer, "Table update failed : ValidTable");
				} finally {
					set(fx.selector, MusicSelector.class, "songdb", prevSelSongDb);
				}

				// 6. Valid read + real .bmt write (calling td.shrink()) -> updates TableBar, preserves resolved course
				//    SongData.path (#555), and emits timed success toast!
				renderer.clear();
				String resolvedCourseMd5 = "7".repeat(32);
				String expectedResolvedPath = tempDir.resolve("songs").resolve("resolved").resolve("course_stage.bms").toString();
				CourseData okCourse = new CourseData();
				okCourse.setName("ResolvedCourse");
				okCourse.setSong(new SongData[] { hashSong(resolvedCourseMd5, "", "ResolvedStage") });
				replacementTd.setCourse(new CourseData[] { okCourse });
				Path writtenBmt = tempDir.resolve("exec").resolve("replacement.bmt");
				SongData dbResolvedSong = hashSong(resolvedCourseMd5, "", "ResolvedStage");
				dbResolvedSong.setPath(expectedResolvedPath);
				SongDatabaseAccessor resolvingSongDb = (SongDatabaseAccessor) Proxy.newProxyInstance(
						SongDatabaseAccessor.class.getClassLoader(),
						new Class<?>[] { SongDatabaseAccessor.class },
						(proxy, method, args) -> {
							if ("getSongDatas".equals(method.getName())) {
								return new SongData[] { dbResolvedSong };
							}
							Class<?> rt = method.getReturnType();
							if (rt == SongData[].class) return new SongData[0];
							if (rt == FolderData[].class) return new FolderData[0];
							if (rt == boolean.class) return false;
							if (rt == int.class) return 0;
							if (rt == long.class) return 0L;
							return null;
						});
				TableDataAccessor.TableAccessor okAccessor = stubAccessor("ValidTable", () -> replacementTd,
						td -> TableData.writeWithResult(writtenBmt, td));
				TableBar bar4 = new TableBar(fx.selector, validTd, okAccessor);
				try {
					set(fx.selector, MusicSelector.class, "songdb", resolvingSongDb);
					check(invokeExecuteTableUpdate(shutdown, bar4, renderer), "valid executeTableUpdate returns true");
				} finally {
					set(fx.selector, MusicSelector.class, "songdb", prevSelSongDb);
				}
				checkEq("ReplacementTable", bar4.getTitle(), "valid executeTableUpdate updates TableBar data");
				check(Files.isRegularFile(writtenBmt), "#555: real .bmt file written during executeTableUpdate");
				checkEq(1, bar4.getGrades().length, "#555: committed GradeBar present");
				checkEq(expectedResolvedPath, bar4.getGrades()[0].getSongDatas()[0].getPath(),
						"#555: resolved course SongData.path preserved after .bmt write / TableData.shrink()");
				assertProgressStoppedAndToastActive(renderer, "Table updated : ValidTable");

				// C. EventType.update_folder (F2) routing across all 7 contexts!
				Event f2Event = EventFactory.getEvent(EventType.update_folder.id);
				AtomicReference<TableBar> lastUpdatedTable = new AtomicReference<>();
				AtomicReference<String> lastUpdatedSongPath = new AtomicReference<>();
				// Wire tracking via BarManager.findEnclosingTableBar + EventType.update_folder with a custom MainController?
				// MainController is final, so test BarManager.findEnclosingTableBar / canHandleLocalTableUpdate directly
				// AND test EventType.update_folder end-to-end by verifying MainController.updateTable / songUpdates!
				TableBar netTable = new TableBar(fx.selector, validTd, stubAccessor("NetTable", () -> null, td -> false));
				TableBar localTableBar = new TableBar(fx.selector, localTdForTest(),
						new TableDataAccessor.DifficultyTableAccessor(tableDir.toString(), ""));
				set(fx.barManager, BarManager.class, "tables", new TableBar[] { netTable, localTableBar });
				set(fx.barManager, BarManager.class, "localTable", localTableBar);

				HashBar levelBar = netTable.getLevels()[0];
				GradeBar gradeBar = new GradeBar(new CourseData());
				SongBar installedSong = makeSongBar("Installed", 1, "sha-inst", true, 100L);
				installedSong.getSongData().setPath(tempDir.resolve("songs").resolve("pack").resolve("a.bms").toString());
				SongBar missingSong = makeSongBar("Missing", 1, "sha-miss", false, null);

				@SuppressWarnings("unchecked")
				Queue<DirectoryBar> dir = (Queue<DirectoryBar>) getField(fx.barManager, BarManager.class, "dir");

				// 1) Directly on TableBar -> netTable
				dir.clear();
				check(fx.barManager.findEnclosingTableBar(netTable) == netTable, "F2 directly on TableBar -> netTable");

				// 2) Inside TableBar on HashBar, GradeBar, installed SongBar, missing SongBar -> all resolve netTable!
				dir.clear();
				dir.addLast(netTable);
				check(fx.barManager.findEnclosingTableBar(levelBar) == netTable, "F2 inside TableBar on HashBar -> netTable");
				check(fx.barManager.findEnclosingTableBar(gradeBar) == netTable, "F2 inside TableBar on GradeBar -> netTable");
				dir.addLast(levelBar);
				check(fx.barManager.findEnclosingTableBar(installedSong) == netTable,
						"F2 inside TableBar on installed SongBar -> netTable");
				check(fx.barManager.findEnclosingTableBar(missingSong) == netTable,
						"F2 inside TableBar on missing SongBar -> netTable");

				// 3) Inside TableLookupBar.TableEntryFolderBar -> resolves netTable!
				dir.clear();
				TableEntry te = new TableEntry(0, "http://example.test/valid", "ValidTable", "Lv1");
				TableLookupBar.TableEntryFolderBar tefb = new TableLookupBar.TableEntryFolderBar(
						fx.selector, te, installedSong.getSongData());
				dir.addLast(tefb);
				check(fx.barManager.findEnclosingTableBar(installedSong) == netTable,
						"F2 inside TableEntryFolderBar -> netTable");

				// 4) SongBar inside normal FolderBar -> findEnclosingTableBar is null, EventType.update_folder calls updateSong(parentDir)!
				dir.clear();
				FolderBar normalFolder = makeFolderBar("NormalPack");
				dir.addLast(normalFolder);
				check(fx.barManager.findEnclosingTableBar(installedSong) == null,
						"SongBar inside normal FolderBar has no enclosing TableBar");
				fx.barManager.currentsongs = new Bar[] { installedSong };
				fx.barManager.selectedindex = 0;
				// Set disposing=true? No: set dbShutdown disposing=true? Better: inspect SongUpdateQueue after F2!
				// With songdb stub + dbShutdown initialized, songUpdates queues task with exact parent path!
				Path expectedParent = Path.of(installedSong.getSongData().getPath()).getParent();
				AtomicReference<String> queuedPath = new AtomicReference<>();
				bms.player.beatoraja.song.SongUpdateQueue queue = new bms.player.beatoraja.song.SongUpdateQueue((t, ok) -> {});
				set(fx.main, MainController.class, "songUpdates", queue);
				set(fx.main, MainController.class, "dbShutdown", newDatabaseShutdownCoordinator());
				// Start with disposing=false and intercept via custom SongDatabaseAccessor!
				SongDatabaseAccessor recordingSongDb = (SongDatabaseAccessor) Proxy.newProxyInstance(
						SongDatabaseAccessor.class.getClassLoader(),
						new Class<?>[] { SongDatabaseAccessor.class },
						(proxy, method, args) -> {
							if ("updateSongDatas".equals(method.getName()) && args != null && args.length > 0
									&& args[0] instanceof bms.player.beatoraja.song.SongUpdateTask task) {
								queuedPath.set(task.path());
								return true;
							}
							Class<?> rt = method.getReturnType();
							if (rt == SongData[].class) return new SongData[0];
							if (rt == FolderData[].class) return new FolderData[0];
							if (rt == boolean.class) return false;
							if (rt == int.class) return 0;
							if (rt == long.class) return 0L;
							return null;
						});
				set(fx.main, MainController.class, "songdb", recordingSongDb);
				f2Event.exec(fx.selector, 0, 0);
				queue.awaitIdle(3000);
				checkEq(expectedParent.toString(), queuedPath.get(),
						"F2 on SongBar inside normal FolderBar triggers updateSong(parentDir)");

				// 5) Inside localTable -> canHandleLocalTableUpdate == true AND findEnclosingTableBar == null (never network updateTable!)
				dir.clear();
				dir.addLast(localTableBar);
				check(fx.barManager.findEnclosingTableBar(installedSong) == null,
						"localTable is excluded from network findEnclosingTableBar");
				check(fx.barManager.canHandleLocalTableUpdate(installedSong),
						"inside localTable is handled by handleLocalTableUpdate");
				set(fx.main, MainController.class, "messageRenderer", renderer);
				fx.config.setTablepath(tableDir.toString());
				renderer.clear();
				f2Event.exec(fx.selector, 0, 0);
				check(getField(fx.main, MainController.class, "updateTable") == null,
						"F2 inside localTable never spawns network TableUpdateThread");
				check(!renderer.added.isEmpty(), "F2 inside localTable handled via handleLocalTableUpdate");

				// 6) #559 nested cross-jumps: innermost scope stops walk cleanly!
				TableLookupBar crossLookup = new TableLookupBar(fx.selector, installedSong.getSongData(), List.of(), List.of());
				CourseEntry remoteCourseEntry = new CourseEntry(
						0, CourseSource.TABLE, "http://example.test/valid", "ValidTable", "", 0,
						"RemoteDan", 1, 1, "", "sha-inst");
				CourseEntry localCourseEntry = new CourseEntry(
						0, CourseSource.LOCAL_COURSE, "", "COURSE / local", "course/local.json", 0,
						"LocalDan", 1, 1, "", "sha-inst");
				CourseEntry staleRemoteCourseEntry = new CourseEntry(
						0, CourseSource.TABLE, "http://example.test/unloaded-stale", "StaleTable", "", 0,
						"StaleDan", 1, 1, "", "sha-inst");

				// 6a) localTable -> TableLookupBar -> CourseEntryBar(TABLE, remoteUrl) -> SongBar:
				//     canHandleLocalTableUpdate == false, findEnclosingTableBar == netTable!
				dir.clear();
				dir.addLast(localTableBar);
				dir.addLast(crossLookup);
				dir.addLast(new TableLookupBar.CourseEntryBar(fx.selector, remoteCourseEntry));
				check(!fx.barManager.canHandleLocalTableUpdate(installedSong),
						"#559: localTable -> CourseEntryBar(TABLE, remoteUrl) must NOT trigger local table update");
				check(fx.barManager.findEnclosingTableBar(installedSong) == netTable,
						"#559: localTable -> CourseEntryBar(TABLE, remoteUrl) resolves remote netTable");

				// 6b) remoteTable -> TableLookupBar -> CourseEntryBar(LOCAL_COURSE) -> SongBar:
				//     canHandleLocalTableUpdate == false, findEnclosingTableBar == null!
				dir.clear();
				dir.addLast(netTable);
				dir.addLast(crossLookup);
				dir.addLast(new TableLookupBar.CourseEntryBar(fx.selector, localCourseEntry));
				check(!fx.barManager.canHandleLocalTableUpdate(installedSong),
						"#559: remoteTable -> CourseEntryBar(LOCAL_COURSE) canHandleLocalTableUpdate == false");
				check(fx.barManager.findEnclosingTableBar(installedSong) == null,
						"#559: remoteTable -> CourseEntryBar(LOCAL_COURSE) does NOT fall through to outer remoteTable");

				// 6c) Stale/unloaded remote URL inside CourseEntryBar & TableEntryFolderBar does NOT fall through to outer table!
				dir.clear();
				dir.addLast(netTable);
				dir.addLast(crossLookup);
				dir.addLast(new TableLookupBar.CourseEntryBar(fx.selector, staleRemoteCourseEntry));
				check(fx.barManager.findEnclosingTableBar(installedSong) == null,
						"#559: stale/unloaded CourseEntryBar returns null without falling through to outer netTable");

				dir.clear();
				dir.addLast(netTable);
				dir.addLast(crossLookup);
				TableEntry staleTe = new TableEntry(0, "http://example.test/unloaded-stale", "StaleTable", "Lv99");
				dir.addLast(new TableLookupBar.TableEntryFolderBar(fx.selector, staleTe, installedSong.getSongData()));
				check(fx.barManager.findEnclosingTableBar(installedSong) == null,
						"#559: stale/unloaded TableEntryFolderBar returns null without falling through to outer netTable");
			}

			passedSections++;
		} finally {
			TableHashIndex.clearCacheForTest();
			TestFiles.deleteTree(tempDir);
		}
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4MusicSelectEscMenuLibraryView() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7a-sec4-");
		try {
			TableHashIndex.clearCacheForTest();
			try (SelectFixture fx = new SelectFixture(tempDir)) {
				InGameMenuState menuState = new InGameMenuState();
				set(fx.main, MainController.class, "inGameMenuState", menuState);
				set(fx.main, MainController.class, "messageRenderer", RecordingMessageRenderer.create());
				set(fx.main, MainController.class, "dbShutdown", newDatabaseShutdownCoordinator());

				SkinHeader header = new SkinHeader();
				header.setPath(Path.of("skin/phase7a-test.json"));
				header.setName("Phase7A Skin");
				header.setSkinType(SkinType.MUSIC_SELECT);
				SkinSettingsController skins = new SkinSettingsController(fx.main, () -> List.of(header), i -> null);
				InGameMenuController menu = new InGameMenuController(fx.main, skins);
				menuState.setModeChangeListener(menu::onMenuModeChanged);

				// A. RootActionId.LIBRARY present ONLY on MusicSelector (absent on BMSPlayer, MusicResult, CourseResult)
				set(fx.main, MainController.class, "current", fx.selector);
				check(hasRootAction(menu.getRootActions(), RootActionId.LIBRARY),
						"MusicSelector has RootActionId.LIBRARY");

				BMSPlayer bmsPlayer = allocate(BMSPlayer.class);
				set(bmsPlayer, MainState.class, "main", fx.main);
				set(fx.main, MainController.class, "current", bmsPlayer);
				check(!hasRootAction(menu.getRootActions(), RootActionId.LIBRARY),
						"BMSPlayer does NOT expose RootActionId.LIBRARY");

				MusicResult mres = allocate(MusicResult.class);
				set(mres, MainState.class, "main", fx.main);
				set(fx.main, MainController.class, "current", mres);
				check(!hasRootAction(menu.getRootActions(), RootActionId.LIBRARY),
						"MusicResult does NOT expose RootActionId.LIBRARY");

				CourseResult cres = allocate(CourseResult.class);
				set(cres, MainState.class, "main", fx.main);
				set(fx.main, MainController.class, "current", cres);
				check(!hasRootAction(menu.getRootActions(), RootActionId.LIBRARY),
						"CourseResult does NOT expose RootActionId.LIBRARY");

				// Back to MusicSelector & open View.LIBRARY
				set(fx.main, MainController.class, "current", fx.selector);
				menuState.openModal(false);
				check(menu.executeRootAction(RootActionId.LIBRARY), "execute RootActionId.LIBRARY");
				checkEq(View.LIBRARY, menu.getCurrentView(), "current view is View.LIBRARY");
				checkEq(InGameMenuController.SUBLAYER_LIBRARY, menuState.getTopSubLayer(), "top sublayer is library");

				// Seed a table + song in BarManager for LOOKUP & REFRESH assertions
				Path tableDir = Files.createDirectories(tempDir.resolve("tables"));
				TableDataAccessor tda = new TableDataAccessor(tableDir.toString());
				String md5 = "9".repeat(32);
				TableData td = new TableData();
				td.setUrl("http://example.test/lib");
				td.setName("LibTable");
				TableFolder tf = new TableFolder();
				tf.setName("Lv5");
				tf.setSong(new SongData[] { hashSong(md5, "", "LibSong") });
				td.setFolder(new TableFolder[] { tf });
				check(tda.writeWithResult(td), "write LibTable");
				fx.config.setTablepath(tableDir.toString());
				fx.config.setTableURL(new String[] { "http://example.test/lib" });

				SongBar songBar = makeSongBar("LibSong", 1, "", true, 100L);
				songBar.getSongData().setMd5(md5);
				FolderBar nonSongBar = makeFolderBar("SomeFolder");
				ContainerBar container = new ContainerBar(fx.selector, "LibContainer", new Bar[] { nonSongBar, songBar });
				fx.updateAndDrain(container);

				// B. #556: SORT_RECENT_PLAYED + CYCLE_SORT respecting custom enabledBarSorters ([CLEAR, SCORE])
				fx.player.setEnabledBarSorters(new BarSorter[] { BarSorter.CLEAR, BarSorter.SCORE });
				fx.player.setSortid(BarSorter.TITLE.name());
				check(menu.executeLibraryAction(LibraryActionId.SORT_RECENT_PLAYED), "SORT_RECENT_PLAYED succeeds");
				checkEq(BarSorter.RECENT_PLAYED.name(), fx.player.getSortid(), "sortid == RECENT_PLAYED");
				if (fx.barManager.loader != null) {
					fx.barManager.loader.join(5000);
				}

				// C. CYCLE_SORT delegates to player.cycleBarSorter(1): RECENT_PLAYED -> CLEAR -> SCORE
				check(menu.executeLibraryAction(LibraryActionId.CYCLE_SORT), "CYCLE_SORT #1 succeeds");
				checkEq(BarSorter.CLEAR.name(), fx.player.getSortid(), "#556: CYCLE_SORT #1 enters custom enabledBarSorters -> CLEAR");
				if (fx.barManager.loader != null) {
					fx.barManager.loader.join(5000);
				}
				check(menu.executeLibraryAction(LibraryActionId.CYCLE_SORT), "CYCLE_SORT #2 succeeds");
				checkEq(BarSorter.SCORE.name(), fx.player.getSortid(), "#556: CYCLE_SORT #2 advances -> SCORE");
				if (fx.barManager.loader != null) {
					fx.barManager.loader.join(5000);
				}

				// D. LOOKUP_TABLES_AND_COURSES: disabled on non-SongBar, enabled & opens TableLookupBar on SongBar!
				fx.barManager.currentsongs = new Bar[] { nonSongBar, songBar };
				fx.barManager.selectedindex = 0; // nonSongBar
				check(!findLibraryAction(menu.getLibraryActions(), LibraryActionId.LOOKUP_TABLES_AND_COURSES).enabled(),
						"LOOKUP_TABLES_AND_COURSES disabled on non-SongBar");
				check(!menu.executeLibraryAction(LibraryActionId.LOOKUP_TABLES_AND_COURSES),
						"execute LOOKUP_TABLES_AND_COURSES returns false on non-SongBar");

				fx.barManager.selectedindex = 1; // songBar
				check(findLibraryAction(menu.getLibraryActions(), LibraryActionId.LOOKUP_TABLES_AND_COURSES).enabled(),
						"LOOKUP_TABLES_AND_COURSES enabled on SongBar");
				check(menu.executeLibraryAction(LibraryActionId.LOOKUP_TABLES_AND_COURSES),
						"execute LOOKUP_TABLES_AND_COURSES succeeds on SongBar");
				check(!menuState.isOpen(), "LOOKUP_TABLES_AND_COURSES closes menu");
				@SuppressWarnings("unchecked")
				Queue<DirectoryBar> dir = (Queue<DirectoryBar>) getField(fx.barManager, BarManager.class, "dir");
				check(dir.size > 0 && dir.last() instanceof TableLookupBar,
						"LOOKUP_TABLES_AND_COURSES opened TableLookupBar");
				if (fx.barManager.loader != null) {
					fx.barManager.loader.join(5000);
				}

				// E. SCAN_ALL_SONGS triggers main.updateSong(null)
				AtomicBoolean scanAllCalled = new AtomicBoolean(false);
				AtomicReference<String> scanAllPath = new AtomicReference<>("UNSET");
				bms.player.beatoraja.song.SongUpdateQueue scanQueue = new bms.player.beatoraja.song.SongUpdateQueue((t, ok) -> {});
				set(fx.main, MainController.class, "songUpdates", scanQueue);
				SongDatabaseAccessor scanDb = (SongDatabaseAccessor) Proxy.newProxyInstance(
						SongDatabaseAccessor.class.getClassLoader(),
						new Class<?>[] { SongDatabaseAccessor.class },
						(proxy, method, args) -> {
							if ("updateSongDatas".equals(method.getName()) && args != null && args.length > 0
									&& args[0] instanceof bms.player.beatoraja.song.SongUpdateTask task) {
								scanAllCalled.set(true);
								scanAllPath.set(task.path());
								return true;
							}
							Class<?> rt = method.getReturnType();
							if (rt == SongData[].class) return new SongData[0];
							if (rt == FolderData[].class) return new FolderData[0];
							if (rt == boolean.class) return false;
							if (rt == int.class) return 0;
							if (rt == long.class) return 0L;
							return null;
						});
				set(fx.main, MainController.class, "songdb", scanDb);
				menuState.openModal(false);
				menu.executeRootAction(RootActionId.LIBRARY);
				check(menu.executeLibraryAction(LibraryActionId.SCAN_ALL_SONGS), "SCAN_ALL_SONGS succeeds");
				check(!menuState.isOpen(), "SCAN_ALL_SONGS closes menu");
				scanQueue.awaitIdle(3000);
				check(scanAllCalled.get() && scanAllPath.get() == null,
						"SCAN_ALL_SONGS triggered main.updateSong(null)");

				// F. REFRESH_CURRENT_TABLE: disabled outside tables, enabled on/inside TableBar!
				dir.clear();
				fx.barManager.currentsongs = new Bar[] { nonSongBar };
				fx.barManager.selectedindex = 0;
				check(!findLibraryAction(menu.getLibraryActions(), LibraryActionId.REFRESH_CURRENT_TABLE).enabled(),
						"REFRESH_CURRENT_TABLE disabled outside tables");

				TableBar tb = new TableBar(fx.selector, td, stubAccessor("LibTable", () -> null, t -> false));
				dir.clear();
				dir.addLast(tb);
				fx.barManager.currentsongs = new Bar[] { tb.getLevels()[0] };
				fx.barManager.selectedindex = 0;
				LibraryAction refreshEnabled = findLibraryAction(menu.getLibraryActions(), LibraryActionId.REFRESH_CURRENT_TABLE);
				check(refreshEnabled.enabled(), "REFRESH_CURRENT_TABLE enabled inside TableBar");
				check(refreshEnabled.hint().contains("LibTable"), "REFRESH_CURRENT_TABLE hint mentions LibTable");

				menuState.openModal(false);
				menu.executeRootAction(RootActionId.LIBRARY);
				check(menu.executeLibraryAction(LibraryActionId.REFRESH_CURRENT_TABLE),
						"execute REFRESH_CURRENT_TABLE succeeds inside TableBar");
				check(!menuState.isOpen(), "REFRESH_CURRENT_TABLE closes menu");
				Thread updateTableThread = (Thread) getField(fx.main, MainController.class, "updateTable");
				if (updateTableThread != null) {
					updateTableThread.join(5000);
				}
			}
			passedSections++;
		} finally {
			TableHashIndex.clearCacheForTest();
			TestFiles.deleteTree(tempDir);
		}
	}

	// ---- Fixtures & Helpers --------------------------------------------------------------------

	private static final class SelectFixture implements AutoCloseable {
		final Path root;
		final Path playerDir;
		final Config config;
		final PlayerConfig player;
		final PlayDataAccessor data;
		final PrimaryScoreDataCache primaryCache;
		final MainController main;
		final PlayerResource resource;
		final MusicSelector selector;
		final BarManager barManager;

		SelectFixture(Path rootDir) throws Exception {
			this.root = Files.createDirectories(rootDir);
			this.playerDir = Files.createDirectories(root.resolve("p7a"));
			this.config = new Config();
			this.config.setPlayerpath(root.toString());
			this.config.setPlayername("p7a");
			this.config.setFolderlamp(false);
			this.player = new PlayerConfig();
			this.player.setId("p7a");
			this.player.setName("P7A");
			this.player.setGauge(AbstractGrooveGauge.NORMAL);
			this.player.setRandomSelect(false);
			this.data = new PlayDataAccessor(config);
			this.primaryCache = new PrimaryScoreDataCache(data, player);

			SongDatabaseAccessor stubSongDb = (SongDatabaseAccessor) Proxy.newProxyInstance(
					SongDatabaseAccessor.class.getClassLoader(),
					new Class<?>[] { SongDatabaseAccessor.class },
					(proxy, method, args) -> {
						Class<?> rt = method.getReturnType();
						if (rt == SongData[].class) return new SongData[0];
						if (rt == FolderData[].class) return new FolderData[0];
						if (rt == boolean.class) return false;
						if (rt == int.class) return 0;
						if (rt == long.class) return 0L;
						return null;
					});

			this.main = allocate(MainController.class);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "playdata", data);
			set(main, MainController.class, "songdb", stubSongDb);
			SystemSoundManager ssm = allocate(SystemSoundManager.class);
			set(ssm, SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());
			set(main, MainController.class, "sound", ssm);

			this.resource = new PlayerResource(null, config, player);
			set(main, MainController.class, "resource", resource);

			this.selector = allocate(MusicSelector.class);
			set(selector, MainState.class, "main", main);
			set(selector, MainState.class, "resource", resource);
			set(selector, MainState.class, "score", new ScoreDataProperty());
			set(selector, MainState.class, "timer", new TimerManager());
			set(selector, MusicSelector.class, "config", player);
			set(selector, MusicSelector.class, "songdb", stubSongDb);
			set(selector, MusicSelector.class, "scorecache", primaryCache);
			set(selector, MusicSelector.class, "folderLampIndex", new FolderLampIndex());
			set(selector, MusicSelector.class, "preview", allocate(PreviewMusicProcessor.class));

			this.barManager = new BarManager(selector);
			set(barManager, BarManager.class, "randomFolderList", List.of());
			set(selector, MusicSelector.class, "manager", barManager);
			set(selector, MusicSelector.class, "bar", allocate(BarRenderer.class));
		}

		void updateAndDrain(ContainerBar container) throws Exception {
			@SuppressWarnings("unchecked")
			Queue<DirectoryBar> dir = (Queue<DirectoryBar>) getField(barManager, BarManager.class, "dir");
			dir.clear();
			@SuppressWarnings("unchecked")
			Queue<Bar> src = (Queue<Bar>) getField(barManager, BarManager.class, "sourcebars");
			src.clear();
			check(barManager.updateBar(container), "updateBar(container) returned true");
			if (barManager.loader != null) {
				barManager.loader.join(5000);
				check(!barManager.loader.isAlive(), "loader finished");
			}
			barManager.consumeFinishedLoader();
		}

		@Override
		public void close() {
			if (barManager != null && barManager.loader != null) {
				barManager.loader.stopRunning();
				try {
					barManager.loader.join(5000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				barManager.loader = null;
			}
			data.close();
		}
	}

	private static final class RecordingMessageRenderer extends MessageRenderer {
		List<Message> added;

		private RecordingMessageRenderer() {
			super(null);
		}

		static RecordingMessageRenderer create() throws Exception {
			RecordingMessageRenderer r = allocate(RecordingMessageRenderer.class);
			set(r, MessageRenderer.class, "messages", new com.badlogic.gdx.utils.Array<>());
			r.added = new ArrayList<>();
			return r;
		}

		void clear() {
			added.clear();
		}

		@Override
		public Message addMessage(String text, String characters, Color color, int type) {
			Message m = super.addMessage(text, characters, color, type);
			added.add(m);
			return m;
		}

		@Override
		public Message addMessage(String text, int time, Color color, int type) {
			Message m = super.addMessage(text, time, color, type);
			added.add(m);
			return m;
		}
	}

	private static void assertProgressStoppedAndToastActive(RecordingMessageRenderer renderer, String expectedToast)
			throws Exception {
		check(renderer.added.size() >= 2, "expected progress message + result toast, got " + renderer.added.size());
		MessageRenderer.Message progress = renderer.added.get(0);
		MessageRenderer.Message toast = renderer.added.get(renderer.added.size() - 1);
		long progressTime = (Long) getField(progress, MessageRenderer.Message.class, "time");
		long toastTime = (Long) getField(toast, MessageRenderer.Message.class, "time");
		String toastText = (String) getField(toast, MessageRenderer.Message.class, "text");
		checkEq(-1L, progressTime, "cyan progress message stopped in finally");
		check(toastTime > System.currentTimeMillis(), "result toast remains active (not stopped)");
		checkEq(expectedToast, toastText, "result toast text matches");
	}

	private static Object newDatabaseShutdownCoordinator() throws Exception {
		Class<?> cls = Class.forName("bms.player.beatoraja.MainController$DatabaseShutdownCoordinator");
		Constructor<?> ctor = cls.getDeclaredConstructor(Runnable.class);
		ctor.setAccessible(true);
		return ctor.newInstance((Runnable) () -> {});
	}

	private static boolean invokeExecuteTableUpdate(Object shutdown, TableBar bar, MessageRenderer renderer)
			throws Exception {
		Class<?> shutdownCls = Class.forName("bms.player.beatoraja.MainController$DatabaseShutdownCoordinator");
		Method m = MainController.class.getDeclaredMethod("executeTableUpdate", shutdownCls, TableBar.class, MessageRenderer.class);
		m.setAccessible(true);
		return (Boolean) m.invoke(null, shutdown, bar, renderer);
	}

	private static TableDataAccessor.TableAccessor stubAccessor(
			String name,
			java.util.function.Supplier<TableData> reader,
			java.util.function.Predicate<TableData> writer) {
		return new TableDataAccessor.TableAccessor(name) {
			@Override
			public TableData read() {
				return reader.get();
			}

			@Override
			public void write(TableData td) {
				writer.test(td);
			}

			@Override
			public boolean writeWithResult(TableData td) {
				return writer.test(td);
			}
		};
	}

	private static TableData localTdForTest() {
		TableData td = new TableData();
		td.setUrl("");
		td.setName("Local");
		TableFolder tf = new TableFolder();
		tf.setName("L1");
		tf.setSong(new SongData[] { hashSong("8".repeat(32), "", "L1Song") });
		td.setFolder(new TableFolder[] { tf });
		return td;
	}

	private static SongData hashSong(String md5, String sha256, String title) {
		SongData s = new SongData();
		s.setMd5(md5);
		s.setSha256(sha256);
		s.setTitle(title);
		return s;
	}

	private static SongBar makeSongBar(String title, int diff, String sha, boolean exists, Long date) {
		SongData s = new SongData();
		s.setTitle(title);
		s.setDifficulty(diff);
		s.setSha256(sha);
		if (exists) {
			s.setPath("charts/" + title + "_" + diff + ".bms");
		}
		SongBar bar = new SongBar(s);
		if (date != null) {
			ScoreData sc = new ScoreData();
			sc.setDate(date);
			sc.setNotes(100);
			bar.setScore(sc);
		}
		return bar;
	}

	private static FolderBar makeFolderBar(String title) {
		FolderData fd = new FolderData();
		fd.setTitle(title);
		fd.setPath("folders/" + title);
		return new FolderBar(null, fd, "crc-" + title);
	}

	private static Bar makePlainBar(String title) {
		return new Bar() {
			@Override
			public String getTitle() {
				return title;
			}

			@Override
			public int getLamp(boolean isPlayer) {
				return 0;
			}
		};
	}

	private static BMSModel writeAndDecodeChart(Path dir, String name, String content) throws Exception {
		Path file = dir.resolve(name);
		Files.writeString(file, content, StandardCharsets.UTF_8);
		return ChartDecoder.getDecoder(file).decode(new ChartInformation(file, 0, null));
	}

	private static void writeBeatorajaScore(
			PlayDataAccessor data, BMSModel model, int lnmode, int epg, int egr, ClearType clear) {
		ScoreData score = new ScoreData(model.getMode());
		score.setSha256(model.getSHA256());
		score.setNotes(model.getTotalNotes());
		score.setPassnotes(model.getTotalNotes());
		score.setEpg(epg);
		score.setEgr(egr);
		score.setClear(clear.id);
		data.writeScoreData(score, model, lnmode, true);
	}

	private static void writeLr2Attempt(
			PlayDataAccessor data, String sha256, int mode, int pg, int gr, ClearType clear) {
		int totalNotes = Math.max(2, pg + gr);
		int poor = Math.max(0, totalNotes - (pg + gr));
		data.writeRuleAttempt(
				SecondaryScoringRule.LR2,
				new PlayDataAccessor.ScoreAttempt(
						sha256,
						mode,
						PlayDataAccessor.ScoreOutcome.FINISHED,
						totalNotes,
						totalNotes,
						pg + gr,
						poor,
						clear,
						AbstractGrooveGauge.NORMAL,
						100,
						List.of(pg, 0, gr, 0, 0, 0, 0, 0, poor, 0, 0, 0)),
				true);
	}

	private static void updateScoreDateInDb(Path dbPath, String sha256, long epochSeconds) throws Exception {
		Class.forName("org.sqlite.JDBC");
		try (var conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
				var ps = conn.prepareStatement("UPDATE score SET date = ? WHERE sha256 = ?")) {
			ps.setLong(1, epochSeconds);
			ps.setString(2, sha256);
			int updated = ps.executeUpdate();
			check(updated >= 1, "updated score date in " + dbPath.getFileName());
		}
	}

	private static boolean hasRootAction(List<RootAction> actions, RootActionId id) {
		for (RootAction a : actions) {
			if (a.id() == id) return true;
		}
		return false;
	}

	private static LibraryAction findLibraryAction(List<LibraryAction> actions, LibraryActionId id) {
		for (LibraryAction a : actions) {
			if (a.id() == id) return a;
		}
		throw new AssertionError("Missing LibraryAction " + id);
	}

	private static Object getField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void check(boolean condition, String msg) {
		if (!condition) {
			throw new AssertionError("Assertion failed: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError("Assertion failed: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static Path wrapPathWithStreamCounter(Path real, AtomicInteger opened, AtomicInteger closed) {
		FileSystemProvider delegate = real.getFileSystem().provider();
		FileSystemProvider countingProvider = new FileSystemProvider() {
			@Override
			public String getScheme() {
				return delegate.getScheme();
			}

			@Override
			public InputStream newInputStream(Path path, OpenOption... options) throws IOException {
				InputStream raw = delegate.newInputStream(real, options);
				opened.incrementAndGet();
				AtomicBoolean once = new AtomicBoolean();
				return new FilterInputStream(raw) {
					@Override
					public void close() throws IOException {
						try {
							super.close();
						} finally {
							if (once.compareAndSet(false, true)) {
								closed.incrementAndGet();
							}
						}
					}
				};
			}

			@Override
			public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
					throws IOException {
				return delegate.readAttributes(real, type, options);
			}

			@Override
			public void checkAccess(Path path, AccessMode... modes) throws IOException {
				delegate.checkAccess(real, modes);
			}

			@Override
			public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
				throw new UnsupportedOperationException();
			}

			@Override
			public FileSystem getFileSystem(URI uri) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Path getPath(URI uri) {
				throw new UnsupportedOperationException();
			}

			@Override
			public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
					FileAttribute<?>... attrs) throws IOException {
				return delegate.newByteChannel(real, options, attrs);
			}

			@Override
			public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void createDirectory(Path dir, FileAttribute<?>... attrs) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void delete(Path path) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void copy(Path source, Path target, CopyOption... options) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void move(Path source, Path target, CopyOption... options) {
				throw new UnsupportedOperationException();
			}

			@Override
			public boolean isSameFile(Path path, Path path2) {
				return false;
			}

			@Override
			public boolean isHidden(Path path) {
				return false;
			}

			@Override
			public FileStore getFileStore(Path path) {
				throw new UnsupportedOperationException();
			}

			@Override
			public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type,
					LinkOption... options) {
				return delegate.getFileAttributeView(real, type, options);
			}

			@Override
			public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
					throws IOException {
				return delegate.readAttributes(real, attributes, options);
			}

			@Override
			public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
				throw new UnsupportedOperationException();
			}
		};
		FileSystem countingFs = new FileSystem() {
			@Override
			public FileSystemProvider provider() {
				return countingProvider;
			}

			@Override
			public void close() {
			}

			@Override
			public boolean isOpen() {
				return true;
			}

			@Override
			public boolean isReadOnly() {
				return true;
			}

			@Override
			public String getSeparator() {
				return FileSystems.getDefault().getSeparator();
			}

			@Override
			public Iterable<Path> getRootDirectories() {
				return FileSystems.getDefault().getRootDirectories();
			}

			@Override
			public Iterable<FileStore> getFileStores() {
				return FileSystems.getDefault().getFileStores();
			}

			@Override
			public Set<String> supportedFileAttributeViews() {
				return FileSystems.getDefault().supportedFileAttributeViews();
			}

			@Override
			public Path getPath(String first, String... more) {
				return real.getFileSystem().getPath(first, more);
			}

			@Override
			public PathMatcher getPathMatcher(String syntaxAndPattern) {
				return FileSystems.getDefault().getPathMatcher(syntaxAndPattern);
			}

			@Override
			public UserPrincipalLookupService getUserPrincipalLookupService() {
				return FileSystems.getDefault().getUserPrincipalLookupService();
			}

			@Override
			public WatchService newWatchService() {
				throw new UnsupportedOperationException();
			}
		};
		return (Path) Proxy.newProxyInstance(
				Path.class.getClassLoader(),
				new Class<?>[] { Path.class },
				(proxy, method, args) -> {
					if ("getFileSystem".equals(method.getName())) {
						return countingFs;
					}
					return method.invoke(real, args);
				});
	}
}
