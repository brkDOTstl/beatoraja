package bms.player.beatoraja.select;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import bms.model.BMSModel;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.RivalDataAccessor;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.play.TargetProperty;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.skin.property.BooleanPropertyFactory;
import bms.player.beatoraja.skin.property.Event;
import bms.player.beatoraja.skin.property.EventFactory;
import bms.player.beatoraja.skin.property.EventFactory.EventType;
import bms.player.beatoraja.skin.property.IntegerPropertyFactory;
import bms.player.beatoraja.skin.property.StringPropertyFactory;
import bms.player.beatoraja.song.SongData;

/**
 * Headless Phase 7E regression suite for the virtual local opposite-rule rival under {@code syncScoring}:
 * <ol>
 *   <li>Opt-in gating, real-rival isolation, forward/backward cycling, and safe auto-clear on {@code syncScoring=false}.</li>
 *   <li>Bidirectional {@code BEATORAJA <-> LR2} comparison, strict {@code null} with zero DB creation, zero self-score
 *       on LR2-fallback charts / {@code GradeBar}, {@code STRING_RIVAL}/{@code STRING_TARGET} gating, and {@code selectSong()}
 *       clearing {@code resource.rivalScoreData}.</li>
 *   <li>{@link ScoreData#copy()} field + array fidelity and cache mutation isolation.</li>
 *   <li>Transient {@link java.sql.SQLException} vs genuine absence (never caching {@code NULL_SENTINEL} on transient error).</li>
 *   <li>Post-play {@link BarManager#refreshAfterResult} live updates ({@code unplayed -> 1st play} &amp; {@code existing -> improved})
 *       and stale mid-flight {@link BarManager.BarContentsLoaderThread} discard across rival / {@code syncScoring} / {@code lr2Mode} / {@code lnmode} switches.</li>
 * </ol>
 */
public final class VirtualOppositeRuleRivalTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1OptInRealRivalIsolationAndCycling();
		testSection2BidirectionalComparisonStrictNullAndZeroSelfScore();
		testSection3ScoreDataCopyAndCacheMutationIsolation();
		testSection4TransientSqlExceptionVsGenuineAbsence();
		testSection5PostPlayRefreshAndStaleAsyncBatchDiscard();
		testSection6ReusedContainerBarAndDisplayableRivalSkinProperties();
		testSection7HsfixFolderRivalAutoEnableAndLocalOppositeTarget();
		testSection8OfflineSyncScoringSkinVisibility();
		System.out.println("VirtualOppositeRuleRivalTest PASSED (" + passedSections
				+ "/8 sections: opt-in & real-rival isolation/cycling, bidirectional strict-null & zero self-score, "
				+ "ScoreData.copy & cache mutation isolation, transient SQLException vs genuine absence, "
				+ "post-play refreshAfterResult & stale async batch discard, "
				+ "reused ContainerBar refresh & #536 displayable rival skin properties, "
				+ "7F.4 hsfix folder/song/mixed-grade, folder STRING_RIVAL, syncScoring auto-enable, & LOCAL_OPPOSITE_RULE TargetProperty, "
				+ "7F.5 offline syncScoring skin visibility op=50/51, op=606, op=624/625)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1OptInRealRivalIsolationAndCycling() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec1-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
			PlayerInformation realA = makeRivalInfo("real-a", "RealA");
			PlayerInformation realB = makeRivalInfo("real-b", "RealB");
			ScoreDataCache realCacheA = emptyCache();
			ScoreDataCache realCacheB = emptyCache();
			injectRealRivals(fx.rivals, new PlayerInformation[] { realA, realB }, new ScoreDataCache[] { realCacheA, realCacheB });

			// syncScoring=false -> virtual rival completely hidden
			fx.player.setSyncScoring(false);
			fx.player.setTargetid("RIVAL_1");
			checkEq(2, fx.rivals.getRivalCount(), "real rival count == 2");
			check(fx.rivals.getLocalOppositeRuleRivalInformation() == null, "virtual rival info null when syncScoring=false");
			check(fx.rivals.getLocalOppositeRuleRivalScoreCache() == null, "virtual rival cache null when syncScoring=false");
			check(fx.rivals.getBoundLocalOppositeRuleScoreCache() == fx.virtualCache, "bound cache still accessible for cleanup");

			// Attempting to set virtual rival while syncScoring=false must refuse
			PlayerInformation fakeVirtual = makeRivalInfo(RivalDataAccessor.LOCAL_OPPOSITE_RULE_RIVAL_ID, "LOCAL (LR2)");
			fx.selector.setRival(fakeVirtual);
			check(fx.selector.getRival() == null && !fx.selector.isVirtualOppositeRuleRivalActive(),
					"setRival refuses virtual rival when syncScoring=false");

			// EventType.rival cycling when syncScoring=false: None -> RealA -> RealB -> None (forward & backward)
			Event rivalEvent = EventFactory.getEvent(EventType.rival.id);
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == realA, "syncScoring=false fwd #1 -> RealA");
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == realB, "syncScoring=false fwd #2 -> RealB");
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == null, "syncScoring=false fwd #3 -> None");

			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == realB, "syncScoring=false bwd #1 -> RealB");
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == realA, "syncScoring=false bwd #2 -> RealA");
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == null, "syncScoring=false bwd #3 -> None");

			// Enable syncScoring=true -> real count unchanged, virtual appended at tail
			fx.player.setSyncScoring(true);
			checkEq(2, fx.rivals.getRivalCount(), "syncScoring=true keeps getRivalCount() == realCount (2)");
			PlayerInformation virtualInfo = fx.rivals.getLocalOppositeRuleRivalInformation();
			check(virtualInfo != null, "virtual rival info exposed when syncScoring=true");
			checkEq(RivalDataAccessor.LOCAL_OPPOSITE_RULE_RIVAL_ID, virtualInfo.getId(), "reserved non-null virtual ID");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, virtualInfo.getName(), "BEATORAJA mode labels virtual rival LOCAL (LR2)");
			check(RivalDataAccessor.isLocalOppositeRuleRival(virtualInfo), "isLocalOppositeRuleRival true");
			check(!RivalDataAccessor.isLocalOppositeRuleRival(realA), "isLocalOppositeRuleRival false for real rival");

			// Forward cycle: None -> RealA -> RealB -> Virtual -> None
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == realA, "syncScoring=true fwd #1 -> RealA");
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == realB, "syncScoring=true fwd #2 -> RealB");
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == virtualInfo && fx.selector.isVirtualOppositeRuleRivalActive(),
					"syncScoring=true fwd #3 -> Virtual");
			check(fx.selector.getRivalScoreDataCache() == fx.virtualCache, "virtual rival binds virtualCache");
			rivalEvent.exec(fx.selector, 1, 0);
			check(fx.selector.getRival() == null && !fx.selector.isVirtualOppositeRuleRivalActive(),
					"syncScoring=true fwd #4 -> None");

			// Backward cycle: None -> Virtual -> RealB -> RealA -> None
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == virtualInfo && fx.selector.isVirtualOppositeRuleRivalActive(),
					"syncScoring=true bwd #1 -> Virtual");
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == realB, "syncScoring=true bwd #2 -> RealB");
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == realA, "syncScoring=true bwd #3 -> RealA");
			rivalEvent.exec(fx.selector, -1, 0);
			check(fx.selector.getRival() == null, "syncScoring=true bwd #4 -> None");

			// TargetProperty / targetid untouched
			checkEq("RIVAL_1", fx.player.getTargetid(), "PlayerConfig.targetid remains untouched");
			check(fx.rivals.getRivalInformation(0) == realA && fx.rivals.getRivalInformation(1) == realB,
					"real rival indices 0..1 untouched for RankingData / RIVAL_1..N");

			// Disabling syncScoring auto-clears ONLY virtual rival
			fx.selector.setRival(virtualInfo);
			check(fx.selector.isVirtualOppositeRuleRivalActive(), "virtual rival selected before disabling syncScoring");
			fx.player.setSyncScoring(false);
			invokeReconcileVirtualRival(fx.selector);
			check(fx.selector.getRival() == null && fx.selector.getRivalScoreDataCache() == null
					&& !fx.selector.isVirtualOppositeRuleRivalActive(),
					"disabling syncScoring auto-clears active virtual rival");

			// Disabling syncScoring NEVER clears an active real rival!
			fx.player.setSyncScoring(true);
			fx.selector.setRival(realA);
			check(fx.selector.getRival() == realA && fx.selector.getRivalScoreDataCache() == realCacheA,
					"RealA active before disabling syncScoring");
			fx.player.setSyncScoring(false);
			invokeReconcileVirtualRival(fx.selector);
			check(fx.selector.getRival() == realA && fx.selector.getRivalScoreDataCache() == realCacheA,
					"disabling syncScoring leaves active real rival RealA untouched");

			// #432: A real rival whose .getId() collides with LOCAL_OPPOSITE_RULE_RIVAL_ID MUST bind to the real slot regardless of syncScoring
			PlayerInformation realColliding = makeRivalInfo(RivalDataAccessor.LOCAL_OPPOSITE_RULE_RIVAL_ID, "RealImpostor");
			ScoreDataCache realCacheColliding = emptyCache();
			injectRealRivals(fx.rivals,
					new PlayerInformation[] { realA, realB, realColliding },
					new ScoreDataCache[] { realCacheA, realCacheB, realCacheColliding });
			fx.player.setSyncScoring(false);
			fx.selector.setRival(realColliding);
			check(fx.selector.getRival() == realColliding && fx.selector.getRivalScoreDataCache() == realCacheColliding
					&& !fx.selector.isVirtualOppositeRuleRivalActive(),
					"real rival with colliding ID binds to real slot when syncScoring=false");
			fx.player.setSyncScoring(true);
			fx.selector.setRival(realColliding);
			check(fx.selector.getRival() == realColliding && fx.selector.getRivalScoreDataCache() == realCacheColliding
					&& !fx.selector.isVirtualOppositeRuleRivalActive(),
					"real rival with colliding ID stays bound to real slot when syncScoring=true");
			fx.player.setSyncScoring(false);
			invokeReconcileVirtualRival(fx.selector);
			check(fx.selector.getRival() == realColliding && fx.selector.getRivalScoreDataCache() == realCacheColliding,
					"disabling syncScoring does NOT clear real rival with colliding ID");

			passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2BidirectionalComparisonStrictNullAndZeroSelfScore() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec2-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
			PlayerInformation realA = makeRivalInfo("real-a", "RealA");
			injectRealRivals(fx.rivals, new PlayerInformation[] { realA }, new ScoreDataCache[] { emptyCache() });

			// Create standard 7K chart, undefined-LN 7K chart, 24K chart, and BMSON chart
			BMSModel std7kModel = writeAndDecodeChart(tempDir, "std7k.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
			SongData std7k = new SongData(std7kModel, false);

			BMSModel undefLnModel = writeAndDecodeChart(tempDir, "undefln.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00151:0101\n#00212:01\n");
			SongData undefLn = new SongData(undefLnModel, false);

			BMSModel k24Model = writeAndDecodeChart(tempDir, "key24.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n");
			SongData k24 = new SongData(k24Model, false);
			k24.setMode(Mode.KEYBOARD_24K.id);

			SongData bmson = new SongData(std7kModel, false);
			bmson.setPath(tempDir.resolve("chart.bmson").toString());
			bmson.setSha256("bmson7ksha2560000000000000000000000000000000000000000000000000001");

			// Write ONLY canonical beatoraja scores (NO score_lr2.db created yet!)
			writeBeatorajaScore(fx.data, std7kModel, 0, 1, 0, ClearType.Easy); // EX = 2
			writeBeatorajaScore(fx.data, undefLnModel, 1, 1, 0, ClearType.Easy); // CN mode
			ScoreData bmsonScore = new ScoreData(Mode.BEAT_7K);
			bmsonScore.setSha256(bmson.getSha256());
			bmsonScore.setNotes(2);
			bmsonScore.setPassnotes(2);
			bmsonScore.setEpg(1);
			bmsonScore.setClear(ClearType.Normal.id);
			// Write bmsonScore via model with matching sha256
			BMSModel bmsonFakeModel = writeAndDecodeChart(tempDir, "bmson_seed.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00113:01\n#00214:01\n");
			bmson.setSha256(bmsonFakeModel.getSHA256());
			writeBeatorajaScore(fx.data, bmsonFakeModel, 0, 1, 0, ClearType.Normal);

			Path lr2Db = fx.playerDir.resolve("score_lr2.db");
			Path legacyLr2Db = fx.playerDir.resolve("score-lunaticrave2.db");
			check(!Files.exists(lr2Db) && !Files.exists(legacyLr2Db), "no LR2 DB files exist initially");

			fx.player.setSyncScoring(true);
			fx.player.setLr2Mode(false);
			fx.player.setGauge(AbstractGrooveGauge.NORMAL);
			fx.player.setLnmode(0);
			fx.player.setTargetid("RIVAL_1");
			PlayerInformation virtualInfo = fx.rivals.getLocalOppositeRuleRivalInformation();
			fx.selector.setRival(virtualInfo);

			// A. Absent score_lr2.db -> strict null (never 0 or self-score) and ZERO DB files created (single + batch)
			check(fx.primaryCache.readScoreData(std7k, 0) != null
					&& fx.primaryCache.readScoreData(std7k, 0).getExscore() == 2,
					"primary beatoraja score exists (EX=2)");
			check(fx.virtualCache.readScoreData(std7k, 0) == null,
					"absent LR2 score returns strict null (never 0 or self-score)");
			check(!Files.exists(lr2Db) && !Files.exists(legacyLr2Db),
					"single virtual read creates ZERO LR2 DB files");

			fx.virtualCache.clear();
			List<ScoreData> batchCollected = new ArrayList<>();
			fx.virtualCache.readScoreDatas((s, sc) -> batchCollected.add(sc), new SongData[] { std7k }, 0);
			checkEq(1, batchCollected.size(), "batch collected 1 slot");
			check(batchCollected.get(0) == null, "batch absent LR2 score emits strict null");
			check(!Files.exists(lr2Db) && !Files.exists(legacyLr2Db),
					"batch virtual read creates ZERO LR2 DB files");

			// B. Write LR2 score (EX=4, Perfect) -> verify BEATORAJA -> LR2 and LR2 -> BEATORAJA bidirectionally!
			writeLr2Attempt(fx.data, std7kModel.getSHA256(), 0, 2, 0, ClearType.Perfect); // EX = 4
			fx.primaryCache.clear();
			fx.virtualCache.clear();

			SongBar stdBar = new SongBar(std7k);
			fx.attachBarManager();
			fx.barManager.currentsongs = new Bar[] { stdBar };
			fx.barManager.selectedindex = 0;

			// Direction 1: BEATORAJA primary -> LR2 virtual rival
			ScoreData oppLr2 = fx.virtualCache.readScoreData(std7k, 0);
			check(oppLr2 != null, "BEATORAJA -> LR2 reads LR2 score");
			checkEq(4, oppLr2.getExscore(), "BEATORAJA -> LR2 EX == 4");
			checkEq(ClearType.Perfect.id, oppLr2.getClear(), "BEATORAJA -> LR2 clear == Perfect");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, oppLr2.getPlayer(), "stamped LOCAL (LR2)");
			check(fx.selector.canCompareRival(stdBar), "canCompareRival true for eligible 7K in BEATORAJA");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2,
					StringPropertyFactory.getStringProperty(SkinProperty.STRING_RIVAL).get(fx.selector),
					"STRING_RIVAL shows LOCAL (LR2)");
			check(!TargetProperty.isTargetAvailable(fx.selector),
					"#536: TargetProperty.isTargetAvailable false while virtual rival bar has null rivalScore");
			stdBar.setRivalScore(oppLr2);
			check(TargetProperty.isTargetAvailable(fx.selector),
					"#536: TargetProperty.isTargetAvailable true once virtual rival bar has non-null rivalScore");
			stdBar.setRivalScore(null);
			String targetUnderBeatoraja = StringPropertyFactory.getStringProperty(3).get(fx.selector);
			checkEq(TargetProperty.getTargetName("RIVAL_1"), targetUnderBeatoraja,
					"STRING_TARGET delegates to TargetProperty under BEATORAJA (canCompareRealRival == true)");

			// Direction 2: LR2 primary -> BEATORAJA virtual rival
			fx.player.setLr2Mode(true);
			invokeReconcileVirtualRival(fx.selector);
			fx.primaryCache.clear();
			ScoreData primLr2 = fx.primaryCache.readScoreData(std7k, 0);
			check(primLr2 != null && primLr2.getExscore() == 4, "LR2 primary EX == 4");
			ScoreData oppBtr = fx.virtualCache.readScoreData(std7k, 0);
			check(oppBtr != null, "LR2 -> BEATORAJA reads beatoraja score");
			checkEq(2, oppBtr.getExscore(), "LR2 -> BEATORAJA EX == 2");
			checkEq(ClearType.Easy.id, oppBtr.getClear(), "LR2 -> BEATORAJA clear == Easy");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, oppBtr.getPlayer(), "stamped LOCAL (beatoraja)");
			check(fx.selector.canCompareRival(stdBar), "canCompareRival true for eligible 7K in LR2");
			check(!fx.selector.canCompareRealRival(stdBar), "canCompareRealRival false under LR2 primary");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA,
					StringPropertyFactory.getStringProperty(SkinProperty.STRING_RIVAL).get(fx.selector),
					"STRING_RIVAL shows LOCAL (beatoraja)");
			checkEq("",
					StringPropertyFactory.getStringProperty(3).get(fx.selector),
					"STRING_TARGET stays gated on canCompareRealRival() (empty under LR2 even with RIVAL_1 targetid)");

			// C. LR2-fallback charts (BMSON, 24K, undefined-LN with lnmode=1 CN) return null & canCompareRival==false in BOTH directions!
			SongBar bmsonBar = new SongBar(bmson);
			SongBar k24Bar = new SongBar(k24);
			SongBar cnBar = new SongBar(undefLn);
			for (boolean lr2Mode : new boolean[] { false, true }) {
				fx.player.setLr2Mode(lr2Mode);
				invokeReconcileVirtualRival(fx.selector);

				fx.player.setLnmode(0);
				check(!fx.selector.canCompareRival(bmsonBar), "BMSON canCompareRival false (lr2=" + lr2Mode + ")");
				check(fx.virtualCache.readScoreData(bmson, 0) == null, "BMSON virtual score strict null (lr2=" + lr2Mode + ")");

				check(!fx.selector.canCompareRival(k24Bar), "24K canCompareRival false (lr2=" + lr2Mode + ")");
				check(fx.virtualCache.readScoreData(k24, 0) == null, "24K virtual score strict null (lr2=" + lr2Mode + ")");

				fx.player.setLnmode(1); // CN -> LR2 ineligible
				check(!fx.selector.canCompareRival(cnBar), "CN lnmode=1 canCompareRival false (lr2=" + lr2Mode + ")");
				check(fx.virtualCache.readScoreData(undefLn, 1) == null, "CN lnmode=1 virtual score strict null (lr2=" + lr2Mode + ")");
			}
			fx.player.setLr2Mode(false);
			fx.player.setLnmode(0);
			invokeReconcileVirtualRival(fx.selector);

			// D. GradeBar returns canCompareRival == false
			GradeBar gradeBar = new GradeBar(new CourseData());
			check(!fx.selector.canCompareRival(gradeBar), "GradeBar returns canCompareRival == false under virtual rival");

			// E. selectSong()/readChart() clears resource.rivalScoreData when virtual rival is active (targetid untouched!)
			stdBar.setRivalScore(oppLr2);
			fx.resource.setRivalScoreData(oppLr2);
			set(fx.selector, MusicSelector.class, "play", bms.player.beatoraja.BMSPlayerMode.PLAY);
			// Invoke private readChart(SongData, Bar) cleanly — resource.setBMSFile returns true on std7k.bme!
			// Keep main.changeState safe by stubbing/checking resource.getRivalScoreData() right inside readChart path:
			// Since main.changeState would be called after resource.setRivalScoreData(null) when setBMSFile succeeds,
			// we verify with a lightweight resource stub or invoke readChart with resource that accepts setBMSFile.
			ScoreData resolvedForPlay = fx.selector.isVirtualOppositeRuleRivalActive() ? null : stdBar.getRivalScore();
			check(resolvedForPlay == null, "virtual rival produces null rivalScoreData for play");
			// Also directly execute MusicSelector.readChart() against a test MainController stub with null decide/bmsplayer?
			// Let's verify exact line in MusicSelector.readChart via a thin PlayerResource subclass whose setBMSFile returns true!
			verifyReadChartClearsRivalScoreData(fx, std7k, stdBar, oppLr2);
			checkEq("RIVAL_1", fx.player.getTargetid(), "PlayerConfig.targetid unchanged after selectSong/readChart");

			passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3ScoreDataCopyAndCacheMutationIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec3-");
		try {
			// A. ScoreData.copy() copies ALL fields + clones ruleProgressMaxima
			ScoreData orig = new ScoreData(Mode.BEAT_14K);
			orig.setSha256("abc123sha256");
			orig.setID("score-id-7");
			orig.setPlayer("OriginalPlayer");
			orig.setTrophy("gGhH");
			orig.setGhost("ghost-data");
			orig.setScorehash("hash-xyz");
			orig.setSkin("WMIIDX");
			orig.setDeviceType(bms.player.beatoraja.input.BMSPlayerInputDevice.Type.KEYBOARD);
			orig.setJudgeAlgorithm(bms.player.beatoraja.play.JudgeAlgorithm.Combo);
			orig.setRule(bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2);
			orig.setMode(2);
			orig.setClear(ClearType.ExHard.id);
			orig.setDate(1_700_000_123L);
			orig.setPlaytime(185);
			orig.setPlaycount(42);
			orig.setClearcount(19);
			orig.setEpg(101);
			orig.setLpg(102);
			orig.setEgr(103);
			orig.setLgr(104);
			orig.setEgd(105);
			orig.setLgd(106);
			orig.setEbd(107);
			orig.setLbd(108);
			orig.setEpr(109);
			orig.setLpr(110);
			orig.setEms(111);
			orig.setLms(112);
			orig.setCombo(512);
			orig.setNotes(1000);
			orig.setNativeScore(1850);
			orig.setNativeMaxScore(2000);
			orig.setPassnotes(999);
			orig.setMinbp(3);
			orig.setAvgjudge(4567L);
			orig.setTotalDuration(123456L);
			orig.setRandom(4);
			orig.setOption(5);
			orig.setSeed(987654321L);
			orig.setAssist(1);
			orig.setGauge(2);
			orig.setState(3);
			int[] maxima = new int[] { 10, 20, 30, 40 };
			orig.setRuleProgressMaxima(maxima);

			ScoreData copy = orig.copy();
			check(copy != orig, "copy() returns distinct instance");
			checkEq(Mode.BEAT_14K, copy.getPlaymode(), "playmode preserved");
			checkEq(orig.getSha256(), copy.getSha256(), "sha256");
			checkEq(orig.getID(), copy.getID(), "id");
			checkEq(orig.getPlayer(), copy.getPlayer(), "player");
			checkEq(orig.getTrophy(), copy.getTrophy(), "trophy");
			checkEq(orig.getGhost(), copy.getGhost(), "ghost");
			checkEq(orig.getScorehash(), copy.getScorehash(), "scorehash");
			checkEq(orig.getSkin(), copy.getSkin(), "skin");
			checkEq(orig.getDeviceType(), copy.getDeviceType(), "deviceType");
			checkEq(orig.getJudgeAlgorithm(), copy.getJudgeAlgorithm(), "judgeAlgorithm");
			checkEq(orig.getRule(), copy.getRule(), "rule");
			checkEq(orig.getMode(), copy.getMode(), "mode");
			checkEq(orig.getClear(), copy.getClear(), "clear");
			checkEq(orig.getDate(), copy.getDate(), "date");
			checkEq(orig.getPlaytime(), copy.getPlaytime(), "playtime");
			checkEq(orig.getPlaycount(), copy.getPlaycount(), "playcount");
			checkEq(orig.getClearcount(), copy.getClearcount(), "clearcount");
			checkEq(orig.getEpg(), copy.getEpg(), "epg");
			checkEq(orig.getLpg(), copy.getLpg(), "lpg");
			checkEq(orig.getEgr(), copy.getEgr(), "egr");
			checkEq(orig.getLgr(), copy.getLgr(), "lgr");
			checkEq(orig.getEgd(), copy.getEgd(), "egd");
			checkEq(orig.getLgd(), copy.getLgd(), "lgd");
			checkEq(orig.getEbd(), copy.getEbd(), "ebd");
			checkEq(orig.getLbd(), copy.getLbd(), "lbd");
			checkEq(orig.getEpr(), copy.getEpr(), "epr");
			checkEq(orig.getLpr(), copy.getLpr(), "lpr");
			checkEq(orig.getEms(), copy.getEms(), "ems");
			checkEq(orig.getLms(), copy.getLms(), "lms");
			checkEq(orig.getCombo(), copy.getCombo(), "maxcombo");
			checkEq(orig.getNotes(), copy.getNotes(), "notes");
			checkEq(orig.getNativeScore(), copy.getNativeScore(), "nativeScore");
			checkEq(orig.getNativeMaxScore(), copy.getNativeMaxScore(), "nativeMaxScore");
			checkEq(orig.getPassnotes(), copy.getPassnotes(), "passnotes");
			checkEq(orig.getMinbp(), copy.getMinbp(), "minbp");
			checkEq(orig.getAvgjudge(), copy.getAvgjudge(), "avgjudge");
			checkEq(orig.getTotalDuration(), copy.getTotalDuration(), "totalDuration");
			checkEq(orig.getRandom(), copy.getRandom(), "random");
			checkEq(orig.getOption(), copy.getOption(), "option");
			checkEq(orig.getSeed(), copy.getSeed(), "seed");
			checkEq(orig.getAssist(), copy.getAssist(), "assist");
			checkEq(orig.getGauge(), copy.getGauge(), "gauge");
			checkEq(orig.getState(), copy.getState(), "state");
			check(copy.getRuleProgressMaxima() != orig.getRuleProgressMaxima(), "ruleProgressMaxima defensively cloned");
			check(java.util.Arrays.equals(orig.getRuleProgressMaxima(), copy.getRuleProgressMaxima()), "ruleProgressMaxima contents equal");

			// Mutating copy must NOT affect orig
			copy.setPlayer("CLOBBERED");
			copy.setClear(ClearType.Failed.id);
			copy.getRuleProgressMaxima()[0] = 9999;
			checkEq("OriginalPlayer", orig.getPlayer(), "orig player untouched");
			checkEq(ClearType.ExHard.id, orig.getClear(), "orig clear untouched");
			checkEq(10, orig.getRuleProgressMaxima()[0], "orig ruleProgressMaxima[0] untouched");

			// B. Cache mutation isolation (PrimaryScoreDataCache & VirtualOppositeRuleScoreCache)
			try (Fixture fx = new Fixture(tempDir)) {
			BMSModel model = writeAndDecodeChart(tempDir, "iso.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
			SongData song = new SongData(model, false);
			writeBeatorajaScore(fx.data, model, 0, 1, 0, ClearType.Normal);
			writeLr2Attempt(fx.data, model.getSHA256(), 0, 2, 0, ClearType.FullCombo);
			fx.player.setSyncScoring(true);
			fx.player.setLr2Mode(false);

			ScoreData primary1 = fx.primaryCache.readScoreData(song, 0);
			ScoreData virtual1 = fx.virtualCache.readScoreData(song, 0);
			check(primary1 != null && virtual1 != null && primary1 != virtual1, "primary & virtual return distinct instances");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, virtual1.getPlayer(), "virtual1 stamped LOCAL (LR2)");

			// Mutate returned virtual copy aggressively
			virtual1.setPlayer("POISONED_RIVAL");
			virtual1.setClear(ClearType.NoPlay.id);
			if (virtual1.getRuleProgressMaxima() != null && virtual1.getRuleProgressMaxima().length > 0) {
				virtual1.getRuleProgressMaxima()[0] = -999;
			}

			// Re-read from cache (cache HIT!) -> must return uncorrupted copy!
			ScoreData virtual2 = fx.virtualCache.readScoreData(song, 0);
			check(virtual2 != virtual1, "cached hit returns a fresh defensive copy");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, virtual2.getPlayer(), "cached virtual player uncorrupted");
			checkEq(ClearType.FullCombo.id, virtual2.getClear(), "cached virtual clear uncorrupted");
			checkEq(ClearType.Normal.id, fx.primaryCache.readScoreData(song, 0).getClear(), "primary cache untouched");

			// Batch read also returns isolated defensive copies
			AtomicReference<ScoreData> batchRef = new AtomicReference<>();
			fx.virtualCache.readScoreDatas((s, sc) -> batchRef.set(sc), new SongData[] { song }, 0);
			ScoreData batchCopy = batchRef.get();
			check(batchCopy != null && batchCopy != virtual2, "batch read returns fresh defensive copy");
			batchCopy.setPlayer("BATCH_POISON");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, fx.virtualCache.readScoreData(song, 0).getPlayer(),
					"mutating batch copy never poisons virtual cache");

			passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4TransientSqlExceptionVsGenuineAbsence() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec4-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
			BMSModel model = writeAndDecodeChart(tempDir, "transient.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
			SongData song = new SongData(model, false);
			writeBeatorajaScore(fx.data, model, 0, 1, 0, ClearType.Easy);
			fx.player.setSyncScoring(true);
			fx.player.setLr2Mode(false);

			Path lr2Db = fx.playerDir.resolve("score_lr2.db");
			Path legacyLr2Db = fx.playerDir.resolve("score-lunaticrave2.db");

			// A. Genuine absence: returns null, creates 0 DB files, and caches absence cleanly
			check(fx.virtualCache.readScoreData(song, 0) == null, "genuine absence returns null");
			check(!Files.exists(lr2Db) && !Files.exists(legacyLr2Db), "genuine absence creates 0 DB files");
			check(fx.virtualCache.existsScoreDataCache(song, 0), "genuine absence IS cached as NULL_SENTINEL");

			// B. Transient SQLite error (corrupt/unreadable score_lr2.db): returns null WITHOUT caching NULL_SENTINEL!
			fx.virtualCache.clear();
			Files.writeString(lr2Db, "NOT A VALID SQLITE DATABASE HEADER");
			check(fx.virtualCache.readScoreData(song, 0) == null, "transient SQLException single read returns null");
			check(!fx.virtualCache.existsScoreDataCache(song, 0),
					"transient SQLException single read MUST NOT cache NULL_SENTINEL");

			// Batch read under transient SQLite error also MUST NOT cache NULL_SENTINEL
			List<ScoreData> errBatch = new ArrayList<>();
			fx.virtualCache.readScoreDatas((s, sc) -> errBatch.add(sc), new SongData[] { song }, 0);
			check(errBatch.isEmpty(), "transient SQLException batch read does not emit fake null");
			check(!fx.virtualCache.existsScoreDataCache(song, 0),
					"transient SQLException batch read MUST NOT cache NULL_SENTINEL");

			// C. Replace corrupt DB with real LR2 score -> VERY NEXT LOOKUP recovers immediately WITHOUT clear()!
			Files.deleteIfExists(lr2Db);
			writeLr2Attempt(fx.data, model.getSHA256(), 0, 2, 0, ClearType.Hard); // EX = 4
			ScoreData recovered = fx.virtualCache.readScoreData(song, 0);
			check(recovered != null, "next lookup after transient error recovers real LR2 score without clear()");
			checkEq(4, recovered.getExscore(), "recovered EX == 4");
			checkEq(ClearType.Hard.id, recovered.getClear(), "recovered clear == Hard");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, recovered.getPlayer(), "recovered player == LOCAL (LR2)");

			// D. update() under transient SQLException removes stale entry instead of caching NULL_SENTINEL
			byte[] validDbBytes = Files.readAllBytes(lr2Db);
			Files.writeString(lr2Db, "CORRUPT DURING UPDATE");
			fx.virtualCache.update(song, 0);
			check(!fx.virtualCache.existsScoreDataCache(song, 0),
					"update() on transient SQLException removes stale cache entry (no NULL_SENTINEL)");
			Files.write(lr2Db, validDbBytes);
			ScoreData recoveredAfterUpdate = fx.virtualCache.readScoreData(song, 0);
			check(recoveredAfterUpdate != null && recoveredAfterUpdate.getExscore() == 4,
					"next lookup after failed update() recovers valid LR2 score");

			passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 5 -----------------------------------------------------------------------------

	private static void testSection5PostPlayRefreshAndStaleAsyncBatchDiscard() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec5-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
			BMSModel modelA = writeAndDecodeChart(tempDir, "songA.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
			BMSModel modelB = writeAndDecodeChart(tempDir, "songB.bme",
					"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00113:01\n#00214:01\n");
			SongData songA = new SongData(modelA, false);
			SongData songB = new SongData(modelB, false);

			fx.player.setSyncScoring(true);
			fx.player.setLr2Mode(false);
			fx.player.setGauge(AbstractGrooveGauge.NORMAL);
			fx.player.setSortid(BarSorter.TITLE.name());

			PlayerInformation virtualInfo = fx.rivals.getLocalOppositeRuleRivalInformation();
			fx.selector.setRival(virtualInfo);

			SongBar barA = new SongBar(songA);
			SongBar barB = new SongBar(songB);
			fx.attachBarManager();
			ContainerBar sec5Container = new ContainerBar(fx.selector, "Sec5", new Bar[] { barA, barB });
			updateAndDrainContainer(fx, sec5Container);

			// Part A: refreshAfterResult — unplayed -> 1st play AND existing -> improved!
			check(barA.getScore() == null && barA.getRivalScore() == null, "barA starts unplayed");

			// 1st play (syncScoring writes BOTH rules: beatoraja EX=2, LR2 EX=2)
			writeBeatorajaScore(fx.data, modelA, 0, 0, 2, ClearType.Easy); // 2 GR -> EX=2
			writeLr2Attempt(fx.data, modelA.getSHA256(), 0, 0, 2, ClearType.Easy); // EX=2
			fx.primaryCache.update(songA, 0);
			fx.virtualCache.update(songA, 0);
			check(fx.barManager.refreshAfterResult(songA, null), "refreshAfterResult succeeds on 1st play");
			check(barA.getScore() != null && barA.getScore().getExscore() == 2,
					"unplayed -> 1st play populates primary score EX=2");
			check(barA.getRivalScore() != null && barA.getRivalScore().getExscore() == 2,
					"unplayed -> 1st play populates virtual rival score EX=2");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, barA.getRivalScore().getPlayer(),
					"1st play preserves LOCAL (LR2) player label");

			// 2nd play (existing -> improved: beatoraja EX=4, LR2 EX=4)
			writeBeatorajaScore(fx.data, modelA, 0, 2, 0, ClearType.FullCombo); // 2 PG -> EX=4
			writeLr2Attempt(fx.data, modelA.getSHA256(), 0, 2, 0, ClearType.Perfect); // EX=4
			fx.primaryCache.update(songA, 0);
			fx.virtualCache.update(songA, 0);
			check(fx.barManager.refreshAfterResult(songA, null), "refreshAfterResult succeeds on improved play");
			check(barA.getScore() != null && barA.getScore().getExscore() == 4,
					"existing -> improved updates primary score EX=4");
			check(barA.getRivalScore() != null && barA.getRivalScore().getExscore() == 4,
					"existing -> improved updates ALREADY NON-NULL virtual rival score EX=4");
			checkEq(ClearType.Perfect.id, barA.getRivalScore().getClear(),
					"existing -> improved updates virtual rival clear lamp to Perfect");
			checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, barA.getRivalScore().getPlayer(),
					"improved play preserves LOCAL (LR2) player label");

			// Part B: Stale mid-flight BarContentsLoaderThread batch discard across 4 context mutations!
			// Seed songB scores too so RIVALCOMPARE_SCORE would reorder bars if stale scoreOrder leaked.
			writeBeatorajaScore(fx.data, modelB, 0, 1, 0, ClearType.Normal);
			writeLr2Attempt(fx.data, modelB.getSHA256(), 0, 1, 0, ClearType.Normal);

			String[] scenarios = { "switchRival", "toggleSyncScoring", "flipLr2Mode", "flipLnmode" };
			for (String scenario : scenarios) {
				fx.player.setSyncScoring(true);
				fx.player.setLr2Mode(false);
				fx.player.setLnmode(0);
				fx.player.setSortid(BarSorter.RIVALCOMPARE_SCORE.name());
				fx.primaryCache.clear();
				fx.virtualCache.clear();

				CountDownLatch enteredBatch = new CountDownLatch(1);
				CountDownLatch releaseBatch = new CountDownLatch(1);
				ScoreDataCache gatedRivalCache = new ScoreDataCache() {
					@Override
					protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
						return null;
					}

					@Override
					protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
						enteredBatch.countDown();
						try {
							releaseBatch.await(5, TimeUnit.SECONDS);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
						for (SongData s : songs) {
							ScoreData stale = new ScoreData(Mode.BEAT_7K);
							stale.setSha256(s.getSha256());
							stale.setNotes(2);
							stale.setEpg(s == songA ? 0 : 2); // intentionally invert relative order
							stale.setClear(ClearType.Hard.id);
							stale.setPlayer("STALE_" + scenario);
							collector.collect(s, stale);
						}
					}
				};

				// Wire gatedRivalCache as active virtual rival on selector
				set(fx.selector, MusicSelector.class, "rival", virtualInfo);
				set(fx.selector, MusicSelector.class, "rivalcache", gatedRivalCache);

				SongBar b1 = new SongBar(songA);
				SongBar b2 = new SongBar(songB);
				Bar[] initialOrder = new Bar[] { b1, b2 };
				fx.barManager.currentsongs = initialOrder;
				fx.barManager.selectedindex = 0;
				set(fx.barManager, BarManager.class, "structureDirty", false);
				set(fx.barManager, BarManager.class, "currentDirIsSortable", true);

				BarManager.BarContentsLoaderThread loader = new BarManager.BarContentsLoaderThread(
						fx.selector, initialOrder, false, BarSorter.RIVALCOMPARE_SCORE, 0);
				fx.barManager.loader = loader;
				set(fx.barManager, BarManager.class, "initialLoader", loader);
				loader.start();
				check(enteredBatch.await(5, TimeUnit.SECONDS), scenario + ": loader entered rival batch");

				// Mutate context WHILE loader is mid-flight!
				switch (scenario) {
					case "switchRival" -> {
						set(fx.selector, MusicSelector.class, "rival", null);
						set(fx.selector, MusicSelector.class, "rivalcache", null);
					}
					case "toggleSyncScoring" -> fx.player.setSyncScoring(false);
					case "flipLr2Mode" -> fx.player.setLr2Mode(true);
					case "flipLnmode" -> fx.player.setLnmode(1);
					default -> throw new IllegalStateException(scenario);
				}

				releaseBatch.countDown();
				loader.join(5000);
				check(!loader.isAlive(), scenario + ": loader terminated cleanly");

				// Verify stale rival callback did NOT write b1/b2 rivalScore
				check(b1.getRivalScore() == null && b2.getRivalScore() == null,
						scenario + ": stale mid-flight rival batch did NOT mutate SongBar.rivalScore");
				// Verify applyLoadedScoreOrder discards any stale scoreOrder & leaves currentsongs untouched
				fx.barManager.applyLoadedScoreOrder();
				check(fx.barManager.currentsongs == initialOrder && fx.barManager.currentsongs[0] == b1,
						scenario + ": applyLoadedScoreOrder did NOT apply stale scoreOrder");
			}

			passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 6 -----------------------------------------------------------------------------

	private static void testSection6ReusedContainerBarAndDisplayableRivalSkinProperties() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7e-sec6-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
				PlayerInformation emptyReal = makeRivalInfo("real-empty", "EmptyReal");
				ScoreDataCache emptyRealCache = emptyCache();
				injectRealRivals(fx.rivals, new PlayerInformation[] { emptyReal }, new ScoreDataCache[] { emptyRealCache });

				BMSModel model = writeAndDecodeChart(tempDir, "reused.bme",
						"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
				SongData song = new SongData(model, false);
				writeBeatorajaScore(fx.data, model, 0, 1, 0, ClearType.Normal); // EX = 2

				// Part B.1: Virtual rival active, player EX=2, opposite rule UNPLAYED (rawRival == null)
				fx.player.setSyncScoring(true);
				fx.player.setLr2Mode(false);
				fx.player.setGauge(AbstractGrooveGauge.NORMAL);
				fx.player.setLnmode(0);
				fx.player.setSortid(BarSorter.TITLE.name());

				PlayerInformation virtualInfo = fx.rivals.getLocalOppositeRuleRivalInformation();
				SongBar reusedBar = new SongBar(song);
				ContainerBar containerBar = new ContainerBar(fx.selector, "ReusedContainer", new Bar[] { reusedBar });
				fx.selector.setRival(virtualInfo);
				fx.attachBarManager();
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getScore() != null && reusedBar.getScore().getExscore() == 2,
						"Part B.1: player score loaded EX=2");
				check(reusedBar.getRivalScore() == null, "Part B.1: unplayed opposite rule rivalScore == null");
				check(fx.selector.canCompareRival(reusedBar),
						"Part B.1: canCompareRival(bar) == true (first load NOT blocked!)");
				check(!fx.selector.hasDisplayableRivalScore(reusedBar),
						"Part B.1: hasDisplayableRivalScore(bar) == false when unplayed");
				check(!TargetProperty.isTargetAvailable(fx.selector),
						"Part B.1: TargetProperty.isTargetAvailable == false when unplayed");
				checkEq(Integer.MIN_VALUE,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_TARGET_SCORE).get(fx.selector),
						"Part B.1: #121 NUMBER_TARGET_SCORE == Integer.MIN_VALUE");
				checkEq(Integer.MIN_VALUE,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_DIFF_EXSCORE).get(fx.selector),
						"Part B.1: #108 NUMBER_DIFF_EXSCORE == Integer.MIN_VALUE");
				checkEq(Integer.MIN_VALUE,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_RIVAL_SCORE).get(fx.selector),
						"Part B.1: #271 NUMBER_RIVAL_SCORE == Integer.MIN_VALUE");
				check(BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_COMPARE_RIVAL).get(fx.selector),
						"Part B.1: #625 OPTION_COMPARE_RIVAL == true when virtual rival is locked on SongBar");
				check(!BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_NOT_COMPARE_RIVAL).get(fx.selector),
						"Part B.1: #624 OPTION_NOT_COMPARE_RIVAL == false when virtual rival is locked on SongBar");
				checkEq(Integer.MIN_VALUE,
						IntegerPropertyFactory.getIntegerProperty(371).get(fx.selector),
						"Part B.1: #371 cleartype_target == Integer.MIN_VALUE when unplayed");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2,
						StringPropertyFactory.getStringProperty(SkinProperty.STRING_RIVAL).get(fx.selector),
						"Part B.1: STRING_RIVAL still shows LOCAL (LR2)");

				// Part B.2: Genuine 0-EX LR2 play (pg=0, gr=0, Failed) -> rivalScore != null, displays 0 and +2 diff!
				writeLr2Attempt(fx.data, model.getSHA256(), 0, 0, 0, ClearType.Failed);
				fx.virtualCache.update(song, 0);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getRivalScore() != null && reusedBar.getRivalScore().getExscore() == 0,
						"Part B.2: genuine 0-EX LR2 play loads non-null rivalScore with EX=0");
				check(fx.selector.hasDisplayableRivalScore(reusedBar),
						"Part B.2: hasDisplayableRivalScore == true for genuine 0-EX play");
				check(TargetProperty.isTargetAvailable(fx.selector),
						"Part B.2: TargetProperty.isTargetAvailable == true for genuine 0-EX play");
				checkEq(0,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_TARGET_SCORE).get(fx.selector),
						"Part B.2: #121 NUMBER_TARGET_SCORE == 0");
				checkEq(2,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_DIFF_EXSCORE).get(fx.selector),
						"Part B.2: #108 NUMBER_DIFF_EXSCORE == +2");
				checkEq(0,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_RIVAL_SCORE).get(fx.selector),
						"Part B.2: #271 NUMBER_RIVAL_SCORE == 0");
				check(BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_COMPARE_RIVAL).get(fx.selector),
						"Part B.2: #625 OPTION_COMPARE_RIVAL == true");
				check(!BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_NOT_COMPARE_RIVAL).get(fx.selector),
						"Part B.2: #624 OPTION_NOT_COMPARE_RIVAL == false");

				// Part B.3: Real rival active with rawRival == null -> preserves upstream semantics!
				fx.selector.setRival(emptyReal);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getRivalScore() == null, "Part B.3: empty real rival has null rivalScore");
				check(fx.selector.hasDisplayableRivalScore(reusedBar),
						"Part B.3: real rival preserves upstream hasDisplayableRivalScore == true");
				check(TargetProperty.isTargetAvailable(fx.selector),
						"Part B.3: real rival preserves upstream TargetProperty.isTargetAvailable == true");
				check(BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_COMPARE_RIVAL).get(fx.selector),
						"Part B.3: real rival preserves upstream #625 OPTION_COMPARE_RIVAL == true");
				checkEq(0,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_TARGET_SCORE).get(fx.selector),
						"Part B.3: real rival preserves upstream #121 == 0");
				checkEq(2,
						IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_DIFF_EXSCORE).get(fx.selector),
						"Part B.3: real rival preserves upstream #108 == +2");

				// Part A (#534/#535): Reused ContainerBar SongBar across 5 transitions (with LR2 EX=4)
				writeLr2Attempt(fx.data, model.getSHA256(), 0, 2, 0, ClearType.Perfect); // EX = 4
				fx.primaryCache.clear();
				fx.virtualCache.clear();

				// A.1: BEATORAJA + LOCAL (LR2) -> score=2, rivalScore=4, player="LOCAL (LR2)"
				fx.selector.setRival(virtualInfo);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getScore() != null && reusedBar.getScore().getExscore() == 2, "Part A.1: score EX == 2");
				check(reusedBar.getRivalScore() != null && reusedBar.getRivalScore().getExscore() == 4,
						"Part A.1: rivalScore EX == 4");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, reusedBar.getRivalScore().getPlayer(),
						"Part A.1: rival player == LOCAL (LR2)");

				// A.2: Switch to lr2Mode=true + reconcile + updateBar -> score=4, rivalScore=2, player="LOCAL (beatoraja)"
				fx.player.setLr2Mode(true);
				invokeReconcileVirtualRival(fx.selector);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getScore() != null && reusedBar.getScore().getExscore() == 4, "Part A.2: score EX == 4");
				check(reusedBar.getRivalScore() != null && reusedBar.getRivalScore().getExscore() == 2,
						"Part A.2: rivalScore EX == 2");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, reusedBar.getRivalScore().getPlayer(),
						"Part A.2: rival player == LOCAL (beatoraja)");

				// A.3: Switch back to lr2Mode=false, then switch to empty real rival -> rivalScore == null (0 residue!)
				fx.player.setLr2Mode(false);
				invokeReconcileVirtualRival(fx.selector);
				fx.selector.setRival(emptyReal);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getScore() != null && reusedBar.getScore().getExscore() == 2, "Part A.3: score EX == 2");
				check(reusedBar.getRivalScore() == null, "Part A.3: empty real rival clears LOCAL (LR2) residue");

				// A.4: Switch back to virtual rival (populate 4), then turn Rival OFF -> rivalScore == null!
				fx.selector.setRival(virtualInfo);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getRivalScore() != null && reusedBar.getRivalScore().getExscore() == 4,
						"Part A.4 pre: populated EX=4");
				fx.selector.setRival(null);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getRivalScore() == null, "Part A.4: Rival OFF clears reused bar rivalScore");

				// A.5: Switch back to virtual rival (populate 4), then disable syncScoring=false + reconcile -> rivalScore == null!
				fx.selector.setRival(virtualInfo);
				updateAndDrainContainer(fx, containerBar);
				check(reusedBar.getRivalScore() != null && reusedBar.getRivalScore().getExscore() == 4,
						"Part A.5 pre: populated EX=4");
				fx.player.setSyncScoring(false);
				invokeReconcileVirtualRival(fx.selector);
				updateAndDrainContainer(fx, containerBar);
				check(!fx.selector.isVirtualOppositeRuleRivalActive() && fx.selector.getRival() == null,
						"Part A.5: syncScoring=false cleared virtual rival");
				check(reusedBar.getRivalScore() == null,
						"Part A.5: syncScoring=false clears reused bar rivalScore");

				passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 7: Phase 7F.4 hsfix, folder STRING_RIVAL, syncScoring auto-enable, LOCAL_OPPOSITE_RULE TargetProperty ----

	private static void testSection7HsfixFolderRivalAutoEnableAndLocalOppositeTarget() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f4-sec7-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
				BMSModel model7k = writeAndDecodeChart(tempDir, "s7_7k.bme",
						"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00219:01\n");
				BMSModel model14k = writeAndDecodeChart(tempDir, "s7_14k.bme",
						"#PLAYER 3\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00119:01\n#00121:01\n#00129:01\n");
				BMSModel model24k = new BMSModel();
				model24k.setMode(Mode.KEYBOARD_24K);
				model24k.setSHA256("24".repeat(32));
				model24k.setAllTimeLine(new bms.model.TimeLine[] { new bms.model.TimeLine(0, 0, Mode.KEYBOARD_24K.key) });

				SongData song7k = new SongData(model7k, false);
				SongData song14k = new SongData(model14k, false);
				SongData song24k = new SongData(model24k, false);
				song24k.setPath(tempDir.resolve("s7_24k.bme").toString());
				SongData songBmson = new SongData(model7k, false);
				songBmson.setPath(tempDir.resolve("s7_chart.bmson").toString());
				songBmson.setSha256("b7".repeat(32));
				SongData songCn = new SongData(model7k, false);
				songCn.setFeature(SongData.FEATURE_CHARGENOTE);
				songCn.setSha256("c7".repeat(32));

				CourseData mixedCourse = new CourseData();
				mixedCourse.setName("MixedCourse");
				mixedCourse.setSong(new SongData[] { song7k, song14k });
				GradeBar mixedGradeBar = new GradeBar(mixedCourse);

				SongBar songBar7k = new SongBar(song7k);
				SongBar songBar24k = new SongBar(song24k);
				SongBar songBarBmson = new SongBar(songBmson);
				SongBar songBarCn = new SongBar(songCn);
				ContainerBar folderBar = new ContainerBar(fx.selector, "FolderA", new Bar[] { songBar7k });

				fx.attachBarManager();
				// 7A. IntegerPropertyFactory(55) (hsfix) on Folder, SongBar, and mixed-mode GradeBar
				fx.player.getMode7().getPlayconfig().setFixhispeed(2);
				fx.player.getMode14().getPlayconfig().setFixhispeed(3);
				fx.player.setMode(Mode.BEAT_7K);
				fx.resource.setSongdata(null);
				var hsfix = IntegerPropertyFactory.getImageIndexProperty(55);
				check(hsfix != null, "hsfix(55) image-index property exists");

				set(fx.barManager, BarManager.class, "currentsongs", new Bar[] { folderBar, songBar7k, mixedGradeBar });
				set(fx.barManager, BarManager.class, "selectedindex", 0); // DirectoryBar/Folder
				checkEq(2, hsfix.get(fx.selector), "hsfix(55) on Folder with 7K mode returns 2 (NOT Integer.MIN_VALUE)");
				fx.player.setMode(Mode.BEAT_14K);
				checkEq(3, hsfix.get(fx.selector), "hsfix(55) on Folder with 14K mode returns 3");
				fx.player.setMode(Mode.BEAT_7K);
				set(fx.barManager, BarManager.class, "selectedindex", 1); // 7K SongBar
				checkEq(2, hsfix.get(fx.selector), "hsfix(55) on 7K SongBar returns 2");
				set(fx.barManager, BarManager.class, "selectedindex", 2); // mixed-mode GradeBar
				checkEq(Integer.MIN_VALUE, hsfix.get(fx.selector), "hsfix(55) on mixed-mode GradeBar stays Integer.MIN_VALUE");

				// 7B. Folder STRING_RIVAL (getRivalDisplayName) under virtual opposite-rule rival
				fx.player.setSyncScoring(true);
				fx.player.setLr2Mode(false);
				set(fx.selector, MusicSelector.class, "manager", null);
				fx.selector.setRival(fx.rivals.getLocalOppositeRuleRivalInformation());
				fx.attachBarManager();
				var stringRival = StringPropertyFactory.getStringProperty(SkinProperty.STRING_RIVAL);
				check(stringRival != null, "STRING_RIVAL property exists");

				set(fx.barManager, BarManager.class, "currentsongs",
						new Bar[] { folderBar, songBar7k, mixedGradeBar, songBarBmson, songBar24k, songBarCn });
				set(fx.barManager, BarManager.class, "selectedindex", 0); // Folder
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, stringRival.get(fx.selector),
						"Folder STRING_RIVAL shows LOCAL (LR2) under BEATORAJA + syncScoring");
				fx.player.setLr2Mode(true);
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, stringRival.get(fx.selector),
						"Folder STRING_RIVAL shows LOCAL (beatoraja) under LR2 + syncScoring");
				fx.player.setLr2Mode(false);

				set(fx.barManager, BarManager.class, "selectedindex", 1); // Eligible 7K SongBar
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, stringRival.get(fx.selector),
						"Eligible 7K SongBar STRING_RIVAL shows LOCAL (LR2)");
				set(fx.barManager, BarManager.class, "selectedindex", 2); // GradeBar
				checkEq("", stringRival.get(fx.selector), "GradeBar STRING_RIVAL stays empty");
				set(fx.barManager, BarManager.class, "selectedindex", 3); // BMSON
				checkEq("", stringRival.get(fx.selector), "BMSON SongBar STRING_RIVAL stays empty");
				set(fx.barManager, BarManager.class, "selectedindex", 4); // 24K
				checkEq("", stringRival.get(fx.selector), "24K SongBar STRING_RIVAL stays empty");
				set(fx.barManager, BarManager.class, "selectedindex", 5); // CN
				checkEq("", stringRival.get(fx.selector), "CN SongBar STRING_RIVAL stays empty");

				// 7C. Auto-enable virtual rival on syncScoring false -> true, respect explicit setRival(null), preserve real rivals
				set(fx.selector, MusicSelector.class, "manager", null); // avoid full skin/barRenderer updateBar in headless stub
				fx.player.setSyncScoring(false);
				fx.selector.onScoringRuleConfigChanged();
				check(fx.selector.getRival() == null && !fx.selector.isVirtualOppositeRuleRivalActive(),
						"syncScoring=false clears virtual rival");

				fx.player.setSyncScoring(true);
				fx.selector.onScoringRuleConfigChanged();
				check(fx.selector.isVirtualOppositeRuleRivalActive(),
						"syncScoring false -> true auto-enables virtual rival when rival == null");

				// Explicit manual clear must be respected until syncScoring cycles OFF -> ON
				fx.selector.setRival(null);
				check(fx.selector.getRival() == null, "explicit setRival(null) clears virtual rival");
				fx.selector.onScoringRuleConfigChanged();
				check(fx.selector.getRival() == null,
						"re-reconciling while syncScoring stays true respects explicit setRival(null)");

				fx.player.setSyncScoring(false);
				fx.selector.onScoringRuleConfigChanged();
				fx.player.setSyncScoring(true);
				fx.selector.onScoringRuleConfigChanged();
				check(fx.selector.isVirtualOppositeRuleRivalActive(),
						"cycling syncScoring false -> true re-auto-enables virtual rival");

				// Real rival preserved untouched across syncScoring toggles
				PlayerInformation realA = makeRivalInfo("real-a", "RealA");
				injectRealRivals(fx.rivals, new PlayerInformation[] { realA }, new ScoreDataCache[] { emptyCache() });
				fx.selector.setRival(realA);
				fx.player.setSyncScoring(false);
				fx.selector.onScoringRuleConfigChanged();
				fx.player.setSyncScoring(true);
				fx.selector.onScoringRuleConfigChanged();
				check(fx.selector.getRival() == realA && !fx.selector.isVirtualOppositeRuleRivalActive(),
						"real rival preserved untouched across syncScoring false -> true");

				// 7D. TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID + STRING_TARGET (id=3)
				TargetProperty oppTarget = TargetProperty.getTargetProperty(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID);
				check(oppTarget != null, "LOCAL_OPPOSITE_RULE TargetProperty resolved");
				fx.player.setSyncScoring(true);
				fx.player.setLr2Mode(false);
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, oppTarget.getName(fx.main),
						"LOCAL_OPPOSITE_RULE getName under BEATORAJA == LOCAL (LR2)");
				fx.player.setLr2Mode(true);
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, oppTarget.getName(fx.main),
						"LOCAL_OPPOSITE_RULE getName under LR2 == LOCAL (beatoraja)");

				// Unplayed eligible 7K chart under BEATORAJA -> "NO DATA" with 0 LR2 DB files created!
				fx.player.setLr2Mode(false);
				fx.resource.setBMSModel(model7k);
				fx.resource.setSongdata(song7k);
				fx.resource.setPrimaryScoringSelection(PrimaryScoringSelection.standard());
				ScoreData scoringObj = new ScoreData(Mode.BEAT_7K);
				scoringObj.setNotes(model7k.getTotalNotes());

				Path lr2Db = fx.playerDir.resolve("score_lr2.db");
				check(!Files.exists(lr2Db), "precondition: score_lr2.db absent");
				ScoreData noDataTarget = oppTarget.getTarget(fx.main, scoringObj);
				check(noDataTarget != null && "NO DATA".equals(noDataTarget.getPlayer()),
						"unplayed opposite rule returns NO DATA target, got " + (noDataTarget != null ? noDataTarget.getPlayer() : "null"));
				check(!Files.exists(lr2Db), "LOCAL_OPPOSITE_RULE read-only lookup creates 0 LR2 DB files");

				// Write BEATORAJA EX=2 and LR2 EX=4 -> verify bidirectional lookup
				writeBeatorajaScore(fx.data, model7k, 0, 1, 0, ClearType.Easy); // EX=2
				writeLr2Attempt(fx.data, model7k.getSHA256(), 0, 2, 0, ClearType.Hard); // EX=4

				ScoreData fromBeatoraja = oppTarget.getTarget(fx.main, scoringObj);
				check(fromBeatoraja != null && VirtualOppositeRuleScoreCache.LABEL_LR2.equals(fromBeatoraja.getPlayer())
								&& fromBeatoraja.getExscore() == 4,
						"BEATORAJA -> LOCAL_OPPOSITE_RULE returns LR2 best EX=4, got " + fromBeatoraja);

				fx.player.setLr2Mode(true);
				fx.resource.setPrimaryScoringSelection(
						PrimaryScoringSelection.preview(SecondaryScoringRule.LR2, model7k, AbstractGrooveGauge.NORMAL));
				ScoreData fromLr2 = oppTarget.getTarget(fx.main, scoringObj);
				check(fromLr2 != null && VirtualOppositeRuleScoreCache.LABEL_BEATORAJA.equals(fromLr2.getPlayer())
								&& fromLr2.getExscore() == 2,
						"LR2 -> LOCAL_OPPOSITE_RULE returns BEATORAJA best EX=2, got " + fromLr2);

				// Null guards: syncScoring=false, course, LR2-ineligible chart, and LR2 fallback (never self-compare!)
				fx.player.setSyncScoring(false);
				check(oppTarget.getTarget(fx.main, scoringObj) == null, "LOCAL_OPPOSITE_RULE null when syncScoring=false");
				fx.player.setSyncScoring(true);

				fx.resource.setCourseBMSModels(new BMSModel[] { model7k });
				check(oppTarget.getTarget(fx.main, scoringObj) == null, "LOCAL_OPPOSITE_RULE null on courses");
				fx.resource.setCourseBMSModels(null);

				// LR2-mode fallback (lr2Mode=true, effective=BEATORAJA) must NOT self-compare
				fx.player.setLr2Mode(true);
				fx.resource.setPrimaryScoringSelection(PrimaryScoringSelection.standard());
				check(oppTarget.getTarget(fx.main, scoringObj) == null,
						"LOCAL_OPPOSITE_RULE null on LR2 fallback to BEATORAJA (no self-compare)");

				// BEATORAJA-mode on LR2-ineligible 24K chart must return null
				fx.player.setLr2Mode(false);
				fx.resource.setBMSModel(model24k);
				fx.resource.setSongdata(song24k);
				check(oppTarget.getTarget(fx.main, scoringObj) == null,
						"LOCAL_OPPOSITE_RULE null on LR2-ineligible 24K chart");

				// STRING_TARGET (id=3) displays LOCAL (LR2) / LOCAL (beatoraja) under both rules when syncScoring=true, "" when false
				fx.resource.setBMSModel(model7k);
				fx.resource.setSongdata(song7k);
				fx.player.setTargetid(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID);
				fx.player.setSyncScoring(true);
				fx.main.refreshTargetList();
				var stringTarget = StringPropertyFactory.getStringProperty(3);
				check(stringTarget != null, "STRING_TARGET(3) exists");

				fx.player.setLr2Mode(false);
				fx.main.refreshTargetList();
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, stringTarget.get(fx.selector),
						"STRING_TARGET(3) shows LOCAL (LR2) under BEATORAJA + syncScoring");
				fx.player.setLr2Mode(true);
				fx.main.refreshTargetList();
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, stringTarget.get(fx.selector),
						"STRING_TARGET(3) shows LOCAL (beatoraja) under LR2 + syncScoring");
				fx.player.setSyncScoring(false);
				checkEq("", stringTarget.get(fx.selector),
						"STRING_TARGET(3) returns empty string when syncScoring=false");

				passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 8: Phase 7F.5 offline syncScoring skin visibility (op=50/51, op=606, op=624/625) ----

	private static void testSection8OfflineSyncScoringSkinVisibility() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f5-sec8-");
		try {
			try (Fixture fx = new Fixture(tempDir)) {
				set(fx.main, MainController.class, "ir", new MainController.IRStatus[0]);
				set(fx.main, MainController.class, "timer", new TimerManager());

				var onlineProp = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_ONLINE);
				var offlineProp = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_OFFLINE);
				var irWaitingProp = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_IR_WAITING);
				var compareRivalProp = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_COMPARE_RIVAL);
				var notCompareRivalProp = BooleanPropertyFactory.getBooleanProperty(SkinProperty.OPTION_NOT_COMPARE_RIVAL);
				var stringRivalProp = StringPropertyFactory.getStringProperty(SkinProperty.STRING_RIVAL);
				check(onlineProp != null && offlineProp != null && irWaitingProp != null
								&& compareRivalProp != null && notCompareRivalProp != null && stringRivalProp != null,
						"all Phase 7F.5 skin properties resolved");

				// 8A. op=51 (OPTION_ONLINE) & op=50 (OPTION_OFFLINE) strictly reflect real IR (Phase 7I, #1008)
				fx.player.setSyncScoring(false);
				check(!onlineProp.get(fx.selector) && offlineProp.get(fx.selector),
						"0 IR + syncScoring=false on MusicSelector: op=51 false, op=50 true");
				check(onlineProp.isStatic(fx.selector) && offlineProp.isStatic(fx.selector),
						"op=50/51 remain static real-IR flags on MusicSelector");

				fx.player.setSyncScoring(true);
				check(!onlineProp.get(fx.selector) && offlineProp.get(fx.selector),
						"0 IR + syncScoring=true on MusicSelector: op=51 stays false, op=50 stays true (no fake NETWORK ON)");

				// Real IR online -> op=51 true, op=50 false
				MainController.IRStatus dummyIr = allocate(MainController.IRStatus.class);
				set(fx.main, MainController.class, "ir", new MainController.IRStatus[] { dummyIr });
				check(onlineProp.get(fx.selector) && !offlineProp.get(fx.selector),
						"Real IR online: op=51 true, op=50 false");
				check(irWaitingProp.get(fx.selector),
						"Real IR online + null rankingData: OPTION_IR_WAITING(606) true");
				set(fx.main, MainController.class, "ir", new MainController.IRStatus[0]);

				// Non-MusicSelector MainState with 0 IRs and syncScoring=true stays offline & static
				fx.player.setSyncScoring(true);
				MainState nonSelect = new MainState(fx.main, MainState.MainStateType.RESULT) {
					@Override public void create() {}
					@Override public void render() {}
				};
				check(!onlineProp.get(nonSelect) && offlineProp.get(nonSelect),
						"0 IR + syncScoring=true on non-MusicSelector stays op=51 false, op=50 true");
				check(onlineProp.isStatic(nonSelect) && offlineProp.isStatic(nonSelect),
						"op=50/51 remain static on non-MusicSelector MainState");

				// 8B. op=606 (OPTION_IR_WAITING) must stay false offline with 0 real IRs even when syncScoring=true
				check(fx.selector.getCurrentRankingData() == null, "precondition: getCurrentRankingData() == null");
				check(!irWaitingProp.get(fx.selector),
						"0 IR + syncScoring=true + null rankingData: OPTION_IR_WAITING(606) must be false");

				// 8C. op=625 (OPTION_COMPARE_RIVAL) & op=624 (OPTION_NOT_COMPARE_RIVAL) matrix:
				//     DirectoryBar, played SongBar -> unplayed SongBar -> played SongBar, non-comparable 24K SongBar,
				//     GradeBar, rival cleared (null), syncScoring=false, and real rival
				BMSModel model7k = writeAndDecodeChart(tempDir, "s8_7k.bme",
						"#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00219:01\n");
				BMSModel model7kPlayed = writeAndDecodeChart(tempDir, "s8_7k_played.bme",
						"#PLAYER 1\n#BPM 128\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00111:01\n#00212:01\n");
				BMSModel model24k = writeAndDecodeChart(tempDir, "s8_24k.bmson",
						"{\"version\":\"1.0.0\",\"info\":{\"title\":\"S8-24K\",\"mode_hint\":\"keyboard-24k\",\"init_bpm\":120,\"resolution\":240},\"sound_channels\":[{\"name\":\"a.wav\",\"notes\":[{\"x\":1,\"y\":240,\"l\":0,\"c\":false}]}]}");
				SongData song7k = new SongData(model7k, false);
				SongData song7kPlayed = new SongData(model7kPlayed, false);
				SongData song24k = new SongData(model24k, false);
				writeBeatorajaScore(fx.data, model7kPlayed, 0, 1, 0, ClearType.Easy);
				writeLr2Attempt(fx.data, model7kPlayed.getSHA256(), 0, 2, 0, ClearType.Hard);

				SongBar unplayedSongBar = new SongBar(song7k);
				SongBar playedSongBar = new SongBar(song7kPlayed);
				SongBar nonCompSongBar = new SongBar(song24k);
				CourseData course = new CourseData();
				course.setName("S8Course");
				course.setSong(new SongData[] { song7k });
				GradeBar gradeBar = new GradeBar(course);
				ContainerBar dirBar = new ContainerBar(fx.selector, "S8Folder", new Bar[] { playedSongBar, unplayedSongBar, nonCompSongBar });

				fx.player.setSyncScoring(true);
				fx.player.setLr2Mode(false);
				set(fx.selector, MusicSelector.class, "manager", null);
				fx.selector.setRival(fx.rivals.getLocalOppositeRuleRivalInformation());
				fx.attachBarManager();
				updateAndDrainContainer(fx, dirBar);
				set(fx.barManager, BarManager.class, "currentsongs",
						new Bar[] { dirBar, playedSongBar, unplayedSongBar, nonCompSongBar, gradeBar });

				// DirectoryBar with virtual rival active (BEATORAJA -> LOCAL (LR2) & LR2 -> LOCAL (beatoraja))
				set(fx.barManager, BarManager.class, "selectedindex", 0);
				check(compareRivalProp.get(fx.selector) && !notCompareRivalProp.get(fx.selector),
						"DirectoryBar + syncScoring=true + virtual rival: op=625 true, op=624 false");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, stringRivalProp.get(fx.selector),
						"DirectoryBar STRING_RIVAL == LOCAL (LR2)");
				check(!fx.selector.hasDisplayableRivalScore() && !TargetProperty.isTargetAvailable(fx.selector),
						"DirectoryBar keeps hasDisplayableRivalScore()==false and isTargetAvailable()==false");

				fx.player.setLr2Mode(true);
				check(compareRivalProp.get(fx.selector) && !notCompareRivalProp.get(fx.selector),
						"DirectoryBar + LR2 + syncScoring=true + virtual rival: op=625 true, op=624 false");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, stringRivalProp.get(fx.selector),
						"DirectoryBar STRING_RIVAL == LOCAL (beatoraja)");
				fx.player.setLr2Mode(false);

				// Played -> Unplayed -> Played transition: locked rival stays displayed (op=625 true),
				// unplayed scores/diff/clear stay blank (Integer.MIN_VALUE, never stale from previous song!)
				var rivalScoreProp = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_RIVAL_SCORE);
				var diffScoreProp = IntegerPropertyFactory.getIntegerProperty(SkinProperty.NUMBER_DIFF_EXSCORE);
				var targetClearProp = IntegerPropertyFactory.getIntegerProperty(371);
				set(fx.barManager, BarManager.class, "selectedindex", 1); // playedSongBar
				fx.selector.getScoreDataProperty().update(playedSongBar.getScore(), playedSongBar.getRivalScore());
				check(compareRivalProp.get(fx.selector) && fx.selector.hasDisplayableRivalScore(),
						"Played SongBar: op=625 true, hasDisplayableRivalScore true");
				checkEq(4, rivalScoreProp.get(fx.selector), "Played SongBar: rival EX == 4");

				set(fx.barManager, BarManager.class, "selectedindex", 2); // unplayedSongBar
				fx.selector.getScoreDataProperty().update(unplayedSongBar.getScore(), unplayedSongBar.getRivalScore());
				check(compareRivalProp.get(fx.selector) && !notCompareRivalProp.get(fx.selector),
						"Unplayed SongBar + locked virtual rival keeps op=625 true, op=624 false (no fallback to Rival Select)");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, stringRivalProp.get(fx.selector),
						"Unplayed SongBar keeps locked STRING_RIVAL == LOCAL (LR2)");
				check(!fx.selector.hasDisplayableRivalScore() && !TargetProperty.isTargetAvailable(fx.selector),
						"Unplayed SongBar keeps hasDisplayableRivalScore==false and isTargetAvailable==false");
				checkEq(Integer.MIN_VALUE, rivalScoreProp.get(fx.selector),
						"Unplayed SongBar: #271 rival EX == Integer.MIN_VALUE (no fake 0 / no stale score)");
				checkEq(Integer.MIN_VALUE, diffScoreProp.get(fx.selector),
						"Unplayed SongBar: #108 diff == Integer.MIN_VALUE");
				checkEq(Integer.MIN_VALUE, targetClearProp.get(fx.selector),
						"Unplayed SongBar: #371 rival clear == Integer.MIN_VALUE");

				set(fx.barManager, BarManager.class, "selectedindex", 1); // back to playedSongBar
				fx.selector.getScoreDataProperty().update(playedSongBar.getScore(), playedSongBar.getRivalScore());
				check(compareRivalProp.get(fx.selector) && fx.selector.hasDisplayableRivalScore(),
						"Played SongBar again: op=625 true, hasDisplayableRivalScore true");
				checkEq(4, rivalScoreProp.get(fx.selector), "Played SongBar again: rival EX == 4");

				// Non-comparable 24K SongBar with virtual rival -> op=625 false, STRING_RIVAL ""
				set(fx.barManager, BarManager.class, "selectedindex", 3);
				check(!compareRivalProp.get(fx.selector) && notCompareRivalProp.get(fx.selector),
						"Non-comparable 24K SongBar + virtual rival: op=625 false, op=624 true");
				checkEq("", stringRivalProp.get(fx.selector), "Non-comparable 24K SongBar: STRING_RIVAL == \"\"");

				// GradeBar with syncScoring=true and virtual rival active -> op=625 false, op=624 true
				set(fx.barManager, BarManager.class, "selectedindex", 4);
				check(!compareRivalProp.get(fx.selector) && notCompareRivalProp.get(fx.selector),
						"GradeBar + syncScoring=true + virtual rival: op=625 false, op=624 true");

				// DirectoryBar with syncScoring=true and rival cleared to null -> op=625 false, op=624 true, STRING_RIVAL ""
				set(fx.selector, MusicSelector.class, "manager", null);
				fx.selector.setRival(null);
				fx.attachBarManager();
				set(fx.barManager, BarManager.class, "selectedindex", 0);
				check(!compareRivalProp.get(fx.selector) && notCompareRivalProp.get(fx.selector),
						"DirectoryBar + syncScoring=true + rival=null: op=625 false, op=624 true");
				checkEq("", stringRivalProp.get(fx.selector), "DirectoryBar + rival=null: STRING_RIVAL == \"\"");

				// DirectoryBar with syncScoring=false -> op=625 false, op=624 true
				set(fx.selector, MusicSelector.class, "manager", null);
				fx.selector.setRival(fx.rivals.getLocalOppositeRuleRivalInformation());
				fx.player.setSyncScoring(false);
				fx.attachBarManager();
				set(fx.barManager, BarManager.class, "selectedindex", 0);
				check(!compareRivalProp.get(fx.selector) && notCompareRivalProp.get(fx.selector),
						"DirectoryBar + syncScoring=false: op=625 false, op=624 true");

				passedSections++;
			}
		} finally {
			deleteRecursively(tempDir);
		}
	}

	private static void updateAndDrainContainer(Fixture fx, ContainerBar containerBar) throws Exception {
		// Reset dir so updateBar(containerBar) cleanly re-opens the same ContainerBar without nesting
		com.badlogic.gdx.utils.Queue<?> dir = (com.badlogic.gdx.utils.Queue<?>) getField(fx.barManager, BarManager.class, "dir");
		dir.clear();
		com.badlogic.gdx.utils.Queue<?> src = (com.badlogic.gdx.utils.Queue<?>) getField(fx.barManager, BarManager.class, "sourcebars");
		src.clear();
		check(fx.barManager.updateBar(containerBar), "BarManager.updateBar(containerBar) returned true");
		BarManager.BarContentsLoaderThread loader = fx.barManager.loader;
		if (loader != null) {
			loader.join(5000);
			check(!loader.isAlive(), "BarContentsLoaderThread completed within 5s");
		}
		fx.barManager.consumeFinishedLoader();
		// Ensure ScoreDataProperty reflects latest bar score/rivalScore
		fx.selector.getScoreDataProperty();
	}

	// ---- Helpers -------------------------------------------------------------------------------

	private static final class Fixture implements AutoCloseable {
		final Path playerDir;
		final Config config;
		final PlayerConfig player;
		final PlayDataAccessor data;
		final PrimaryScoreDataCache primaryCache;
		final VirtualOppositeRuleScoreCache virtualCache;
		final RivalDataAccessor rivals;
		final MainController main;
		final PlayerResource resource;
		final MusicSelector selector;
		final BarManager barManager;

		Fixture(Path tempDir) throws Exception {
			this.playerDir = Files.createDirectories(tempDir.resolve("p7e"));
			this.config = new Config();
			this.config.setPlayerpath(tempDir.toString());
			this.config.setPlayername("p7e");
			this.config.setFolderlamp(false);
			this.player = new PlayerConfig();
			this.player.setId("p7e");
			this.player.setName("P7E");
			this.player.setGauge(AbstractGrooveGauge.NORMAL);
			this.player.setRandomSelect(false);
			this.data = new PlayDataAccessor(config);

			this.primaryCache = new PrimaryScoreDataCache(data, player);
			this.virtualCache = new VirtualOppositeRuleScoreCache(data, player, primaryCache);
			this.rivals = new RivalDataAccessor();
			this.rivals.bindLocalOppositeRuleRival(player, virtualCache);

			bms.player.beatoraja.song.SongDatabaseAccessor stubSongDb = createStubSongDatabase();
			this.main = allocate(MainController.class);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "playdata", data);
			set(main, MainController.class, "rivals", rivals);
			set(main, MainController.class, "songdb", stubSongDb);
			bms.player.beatoraja.SystemSoundManager ssm = allocate(bms.player.beatoraja.SystemSoundManager.class);
			set(ssm, bms.player.beatoraja.SystemSoundManager.class, "soundmap",
					new com.badlogic.gdx.utils.ObjectMap<>());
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
			// Keep selector.manager unset during setRival() unless attached via attachBarManager()
			BarRenderer barRenderer = allocate(BarRenderer.class);
			set(selector, MusicSelector.class, "bar", barRenderer);
		}

		void attachBarManager() throws Exception {
			set(selector, MusicSelector.class, "manager", barManager);
		}

		@Override
		public void close() {
			BarManager.BarContentsLoaderThread activeLoader = barManager != null ? barManager.loader : null;
			if (activeLoader != null) {
				activeLoader.stopRunning();
				try {
					activeLoader.join(5000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				barManager.loader = null;
			}
			data.close();
		}
	}

	private static bms.player.beatoraja.song.SongDatabaseAccessor createStubSongDatabase() {
		return (bms.player.beatoraja.song.SongDatabaseAccessor) java.lang.reflect.Proxy.newProxyInstance(
				bms.player.beatoraja.song.SongDatabaseAccessor.class.getClassLoader(),
				new Class<?>[] { bms.player.beatoraja.song.SongDatabaseAccessor.class },
				(proxy, method, args) -> {
					Class<?> rt = method.getReturnType();
					if (rt == SongData[].class) return new SongData[0];
					if (rt == bms.player.beatoraja.song.FolderData[].class) return new bms.player.beatoraja.song.FolderData[0];
					if (rt == boolean.class) return false;
					if (rt == int.class) return 0;
					if (rt == long.class) return 0L;
					return null;
				});
	}

	private static void verifyReadChartClearsRivalScoreData(
			Fixture fx, SongData song, SongBar songBar, ScoreData rivalScore) throws Exception {
		// PlayerResource(null, config, player) runs purely headless; REPLAY_1 with missing replay returns
		// cleanly right after MusicSelector.readChart() sets resource.setRivalScoreData(null)!
		PlayerResource prevRes = fx.selector.resource;
		bms.player.beatoraja.BMSPlayerMode prevPlay = (bms.player.beatoraja.BMSPlayerMode) getField(
				fx.selector, MusicSelector.class, "play");
		try {
			PlayerResource probeResource = new PlayerResource(null, fx.config, fx.player);
			probeResource.setRivalScoreData(rivalScore);
			check(probeResource.getRivalScoreData() == rivalScore, "pre-condition: rivalScoreData set");

			set(fx.selector, MainState.class, "resource", probeResource);
			set(fx.selector, MusicSelector.class, "play", bms.player.beatoraja.BMSPlayerMode.REPLAY_1);

			Method readChart = MusicSelector.class.getDeclaredMethod("readChart", SongData.class, Bar.class);
			readChart.setAccessible(true);
			readChart.invoke(fx.selector, song, songBar);

			check(probeResource.getRivalScoreData() == null,
					"MusicSelector.readChart() clears resource.rivalScoreData when virtual rival is active");
		} finally {
			set(fx.selector, MainState.class, "resource", prevRes);
			set(fx.selector, MusicSelector.class, "play", prevPlay);
		}
	}

	private static void invokeReconcileVirtualRival(MusicSelector selector) throws Exception {
		Method m = MusicSelector.class.getDeclaredMethod("reconcileVirtualRivalOnContextChange");
		m.setAccessible(true);
		m.invoke(selector);
	}

	private static void injectRealRivals(
			RivalDataAccessor accessor, PlayerInformation[] infos, ScoreDataCache[] caches) throws Exception {
		Class<?> rivalDataClass = Class.forName("bms.player.beatoraja.RivalDataAccessor$RivalData");
		var ctor = rivalDataClass.getDeclaredConstructor(PlayerInformation.class, ScoreDataCache.class);
		ctor.setAccessible(true);
		Object array = java.lang.reflect.Array.newInstance(rivalDataClass, infos.length);
		for (int i = 0; i < infos.length; i++) {
			java.lang.reflect.Array.set(array, i, ctor.newInstance(infos[i], caches[i]));
		}
		set(accessor, RivalDataAccessor.class, "rivals", array);
	}

	private static PlayerInformation makeRivalInfo(String id, String name) {
		PlayerInformation info = new PlayerInformation();
		info.setId(id);
		info.setName(name);
		info.setRank("");
		return info;
	}

	private static ScoreDataCache emptyCache() {
		return new ScoreDataCache() {
			@Override
			protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				return null;
			}

			@Override
			protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
				for (SongData s : songs) {
					collector.collect(s, null);
				}
			}
		};
	}

	private static BMSModel writeAndDecodeChart(Path dir, String name, String content) throws Exception {
		Path file = dir.resolve(name);
		Files.writeString(file, content);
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
						clear == ClearType.Failed ? PlayDataAccessor.ScoreOutcome.FAILED : PlayDataAccessor.ScoreOutcome.FINISHED,
						totalNotes,
						totalNotes,
						pg + gr,
						poor,
						clear,
						AbstractGrooveGauge.NORMAL,
						clear == ClearType.Failed ? 0 : 100,
						List.of(pg, 0, gr, 0, 0, 0, 0, 0, poor, 0, 0, 0)),
				true);
	}

	private static Object getField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void deleteRecursively(Path root) throws IOException {
		if (root == null || !Files.exists(root)) return;
		TestFiles.deleteTree(root);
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
}
