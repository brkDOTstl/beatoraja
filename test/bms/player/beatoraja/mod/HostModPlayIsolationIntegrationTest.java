package bms.player.beatoraja.mod;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.Queue;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.ScoreDatabaseAccessor;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.ir.IRChartData;
import bms.player.beatoraja.ir.IRPlayerData;
import bms.player.beatoraja.ir.IRResponse;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.ir.IRSubmissionResponse;
import bms.player.beatoraja.ir.TestIRConnectionBase;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.AbstractJudgeManager;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.GaugeProperty;
import bms.player.beatoraja.play.GrooveGauge;
import bms.player.beatoraja.play.KeyPressLog;
import bms.player.beatoraja.play.KeyPressStats;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.PrimaryScoringSelection;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;

/**
 * Real-engine integration test for the generic Host Mod Runtime isolation and select-bar SPI:
 * <ol>
 *   <li>Real {@link MusicResult} + real temp SQLite {@link PlayDataAccessor} (standard + LR2 DB)
 *       + {@code saveReplayLog} + manual {@code saveReplayData} + mid-song mod disable retention
 *       + next normal single-player save recovery.</li>
 *   <li>Real {@link MusicResult#prepare()} async IR thread + {@link ModSingleSongIrGate} two-phase
 *       {@code PENDING} vs server-confirmed {@code ACKNOWLEDGED}, failure non-ACK, unknown outcome,
 *       3-way chart mismatch (locked A vs loaded B/score B), unseated spectator, and {@code FAILED} early exit.</li>
 *   <li>Real {@link BMSPlayer} {@code stopJudging} / {@link KeyPressStats} isolation, quick-restart block,
 *       and {@link AbstractJudgeManager#finishTimingAutoAdjust()} isolation.</li>
 *   <li>Real {@link BarManager} + {@link MusicSelector} + {@link ModRuntime} select-bar session
 *       with 2-level nested dirs, ordinary {@link SongBar} + {@code null} in {@code sourcebars},
 *       clicked-bar identity dispatch, blocked {@code AUTOPLAY}, and exact round-trip restore.</li>
 * </ol>
 */
public final class HostModPlayIsolationIntegrationTest {

	private static final String BMS_A = "#PLAYER 1\n#TITLE Chart A\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n#00111:01\n#00211:01\n";
	private static final String BMS_B = "#PLAYER 1\n#TITLE Chart B\n#BPM 150\n#RANK 2\n#TOTAL 400\n#WAV01 a.wav\n#00112:01\n#00212:01\n";

	public static void main(String[] args) throws Exception {
		testRealMusicResultSqliteReplayAndMidSongDisableIsolation();
		testRealMusicResultAsyncIrTwoPhaseAndGuards();
		testRealBmsPlayerKeyPressStatsQuickRestartAndAutoTimingIsolation();
		testRealBmsPlayerManualAbortVsNaturalGaugeFail();
		testRealBarManagerAndMusicSelectorRoundTripSession();
		testRealBarManagerDirectoryTreeFilterMode();
		testRealMusicResultHoldScreenAndShortSceneTimeout();
		System.out.println("HostModPlayIsolationIntegrationTest PASS (all 6 real-engine groups green)");
	}

	private static void testRealMusicResultSqliteReplayAndMidSongDisableIsolation() throws Exception {
		final Path dir = Files.createTempDirectory("host-mod-iso-result-");
		try {
			final Config config = new Config();
			config.setPlayerpath(dir.toString());
			config.setPlayername("testp");
			Files.createDirectories(dir.resolve("testp"));
			final PlayDataAccessor pda = new PlayDataAccessor(config);
			final BMSModel model = decode(BMS_A, "a.bme");
			final PlayerConfig pc = new PlayerConfig();
			pc.setSaveReplayLog(true);

			// Seed an existing pre-isolated best so we can prove read-only PB works while DB stays untouched.
			final ScoreData prior = makeScore(model, 1, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7);
			assertTrue(pda.tryWriteScoreData(prior, model, 0, true), "Seed prior PB");
			assertEq(2, pda.readScoreData(model, 0).getExscore(), "Prior PB seeded at EX=2");

			final ModRuntime runtime = new ModRuntime();
			final BeatorajaMod mod = simpleMod("iso.mod");
			assertTrue(runtime.registerMod(mod, null), "Register mod");
			final ModPlayIsolationPolicy isoPolicy = ModPlayIsolationPolicy.isolated(
					"iso.mod", "att_iso_1", "sha256:" + model.getSHA256(), true, true, true);
			runtime.setActivePlayIsolationPolicy(isoPolicy);

			final MainController main = allocate(MainController.class);
			final PlayerResource res = allocate(PlayerResource.class);
			set(main, MainController.class, "modRuntime", runtime);
			set(main, MainController.class, "resource", res);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "player", pc);
			set(main, MainController.class, "config", config);

			final ScoreData better = makeScore(model, 2, 0, ClearType.Hard.id, BMSPlayerRule.Beatoraja_7);
			final ReplayData replay = makeReplay();
			set(res, PlayerResource.class, "model", model);
			set(res, PlayerResource.class, "pconfig", pc);
			res.setPlayMode(BMSPlayerMode.PLAY);
			res.setUpdateScore(true);
			res.setScoreData(better);
			res.setReplayData(replay);
			res.setGrooveGauge(new GrooveGauge(model, AbstractGrooveGauge.NORMAL, GaugeProperty.SEVENKEYS));
			res.setPrimaryScoringSelection(PrimaryScoringSelection.standard());

			// Simulate BMSPlayer construction capturing policy (sets lastPlayIsolationPolicy), then mid-song mod disable!
			final ModPlayIsolationPolicy captured = main.resolvePlayIsolationPolicy();
			assertTrue(captured.isolatesLocalScoreDb(), "Captured policy isolates DB");
			assertTrue(runtime.disableMod("iso.mod"), "Disable mod mid-song");
			assertTrue(!runtime.isConfigWritebackIsolated(), "Active runtime policy cleared on disable");

			// Build MusicResult: captures frozen lastPlayIsolationPolicy even though mod was disabled mid-song!
			final MusicResult result = new MusicResult(main);
			set(result, MusicResult.class, "resultIsolationPolicy", main.getLastPlayIsolationPolicy());
			set(main, MainController.class, "current", result);
			assertTrue(main.isConfigWritebackIsolated(), "MainController STILL blocks config writeback while isolated MusicResult is active");

			final Method saveLog = MusicResult.class.getDeclaredMethod("saveReplayLog");
			saveLog.setAccessible(true);
			saveLog.invoke(result);
			final Method updateDb = MusicResult.class.getDeclaredMethod("updateScoreDatabase");
			updateDb.setAccessible(true);
			updateDb.invoke(result);
			result.saveReplayData(0);

			// Verify 0 writes to standard DB, 0 replay log, 0 manual replay, while display ScoreDataProperty shows run!
			assertEq(2, pda.readScoreData(model, 0).getExscore(), "Isolated run MUST NOT overwrite score.db PB");
			assertEq(ClearType.Normal.id, pda.readScoreData(model, 0).getClear(), "Isolated run MUST NOT overwrite clear lamp");
			assertTrue(better.getReplayFile() == null || better.getReplayFile().isEmpty(), "Isolated run MUST NOT write replay log");
			assertTrue(!pda.existsReplayData(model, 0, 0), "Isolated run MUST NOT save manual replay");
			assertEq(4, result.getScoreDataProperty().getNowEXScore(), "Result skin still displays isolated run EX=4");

			// Verify LR2 alternate rule DB is ALSO isolated!
			final ScoreData lr2Score = makeScore(model, 2, 0, ClearType.Hard.id, BMSPlayerRule.LunaticRave2);
			lr2Score.setNativeScore(900);
			lr2Score.setNativeMaxScore(1000);
			res.setScoreData(lr2Score);
			res.setPrimaryScoringSelection(new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
			updateDb.invoke(result);
			assertEq(null, pda.readRuleBest(SecondaryScoringRule.LR2, model.getSHA256(), 0),
					"Isolated run MUST NOT write LR2 alternate rule DB");

			// Simulate safe return to MUSICSELECT -> clear frozen policy -> next ordinary play MUST save normally!
			set(main, MainController.class, "lastPlayIsolationPolicy", ModPlayIsolationPolicy.NONE);
			set(main, MainController.class, "current", null);
			assertTrue(!main.isConfigWritebackIsolated(), "Normal play no longer config-isolated after returning to select");

			res.setPrimaryScoringSelection(PrimaryScoringSelection.standard());
			res.setScoreData(better);
			final MusicResult normalResult = new MusicResult(main);
			set(normalResult, MusicResult.class, "resultIsolationPolicy", main.getLastPlayIsolationPolicy());
			updateDb.invoke(normalResult);
			normalResult.saveReplayData(0);
			assertEq(4, pda.readScoreData(model, 0).getExscore(), "Next normal play saves PB normally (EX=4)");
			assertTrue(pda.existsReplayData(model, 0, 0), "Next normal play saves manual replay normally");
			runtime.close();
		} finally {
			deleteRecursive(dir);
		}
	}

	private static void testRealMusicResultAsyncIrTwoPhaseAndGuards() throws Exception {
		final Path dir = Files.createTempDirectory("host-mod-iso-ir-");
		try {
			final Config config = new Config();
			config.setPlayerpath(dir.toString());
			config.setPlayername("testp");
			config.setIrSendCount(0); // 1 attempt, no extra retries
			config.setAudioConfig(new bms.player.beatoraja.AudioConfig());
			Files.createDirectories(dir.resolve("testp"));
			final PlayDataAccessor pda = new PlayDataAccessor(config);
			final BMSModel modelA = decode(BMS_A, "a.bme");
			final BMSModel modelB = decode(BMS_B, "b.bme");
			final PlayerConfig pc = new PlayerConfig();

			final ModRuntime runtime = new ModRuntime();
			assertTrue(runtime.registerMod(simpleMod("ir.mod"), null), "Register ir.mod");

			// 1) Eligible human: verify PENDING while in-flight -> ACKNOWLEDGED after real irc.send() success -> deduped!
			final CountDownLatch enteredSend = new CountDownLatch(1);
			final CountDownLatch releaseSend = new CountDownLatch(1);
			final AtomicInteger sendCalls = new AtomicInteger(0);
			final TestIRConnectionBase mockIr = new TestIRConnectionBase() {
				@Override
				public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
					sendCalls.incrementAndGet();
					enteredSend.countDown();
					try { releaseSend.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
					return okResponse();
				}
			};
			final ModPlayIsolationPolicy okPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_ok", "sha256:" + modelA.getSHA256(), true, true, true);
			final MusicResult res1 = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelA, makeScore(modelA, 2, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7),
					okPolicy, new MainController.ModPlayOutcomeSummary("att_ok", ModLifecycleListener.PlayOutcome.FINISHED, true, true),
					mockIr, IRConfig.IR_SEND_ALWAYS);
			res1.prepare();
			assertTrue(enteredSend.await(5, TimeUnit.SECONDS), "Async irprocess reached mock IRConnection");
			// While in-flight BEFORE server returns: MUST be PENDING, MUST NOT yet be ACKNOWLEDGED (#1480)!
			assertTrue(runtime.getSingleSongIrGate().isPending("ir.mod", "att_ok", modelA.getSHA256(), "beatoraja", "mock-ir"),
					"In-flight async IR send is PENDING");
			assertTrue(!runtime.getSingleSongIrGate().isAcknowledged("ir.mod", "att_ok", modelA.getSHA256(), "beatoraja", "mock-ir"),
					"In-flight async IR send is NOT yet ACKNOWLEDGED");
			releaseSend.countDown();
			waitUntil(() -> runtime.getSingleSongIrGate().isAcknowledged("ir.mod", "att_ok", modelA.getSHA256(), "beatoraja", "mock-ir"), 3000);
			assertEq(1, sendCalls.get(), "Exactly 1 IR submission sent");
			assertTrue(!runtime.getSingleSongIrGate().isPending("ir.mod", "att_ok", modelA.getSHA256(), "beatoraja", "mock-ir"),
					"No longer PENDING after ACK");
			// Re-running prepare() on the same attempt MUST NOT resend!
			res1.prepare();
			Thread.sleep(80L);
			assertEq(1, sendCalls.get(), "Post-ACK duplicate strictly blocked");

			// 2) Failed IR send (known non-success) MUST NOT be marked ACKNOWLEDGED!
			final AtomicInteger failCalls = new AtomicInteger(0);
			final TestIRConnectionBase failIr = new TestIRConnectionBase() {
				@Override
				public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
					failCalls.incrementAndGet();
					return failResponse();
				}
			};
			final ModPlayIsolationPolicy failPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_fail", "sha256:" + modelA.getSHA256(), true, true, true);
			final MusicResult resFail = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelA, makeScore(modelA, 2, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7),
					failPolicy, new MainController.ModPlayOutcomeSummary("att_fail", ModLifecycleListener.PlayOutcome.FINISHED, true, true),
					failIr, IRConfig.IR_SEND_ALWAYS);
			resFail.prepare();
			waitUntil(() -> failCalls.get() >= 1 && !runtime.getSingleSongIrGate().isPending("ir.mod", "att_fail", modelA.getSHA256(), "beatoraja", "mock-ir"), 3000);
			assertTrue(!runtime.getSingleSongIrGate().isAcknowledged("ir.mod", "att_fail", modelA.getSHA256(), "beatoraja", "mock-ir"),
					"Failed IR send MUST NOT be marked ACKNOWLEDGED (#1480)");

			// 3) Unknown outcome IR send MUST NOT be marked ACKNOWLEDGED and MUST NOT auto-resend!
			final AtomicInteger unkCalls = new AtomicInteger(0);
			final TestIRConnectionBase unkIr = new TestIRConnectionBase() {
				@Override
				public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
					unkCalls.incrementAndGet();
					return IRSubmissionResponse.unknown("timeout");
				}
			};
			final ModPlayIsolationPolicy unkPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_unk", "sha256:" + modelA.getSHA256(), true, true, true);
			final MusicResult resUnk = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelA, makeScore(modelA, 2, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7),
					unkPolicy, new MainController.ModPlayOutcomeSummary("att_unk", ModLifecycleListener.PlayOutcome.FINISHED, true, true),
					unkIr, IRConfig.IR_SEND_ALWAYS);
			resUnk.prepare();
			waitUntil(() -> unkCalls.get() == 1 && !runtime.getSingleSongIrGate().isPending("ir.mod", "att_unk", modelA.getSHA256(), "beatoraja", "mock-ir"), 3000);
			assertTrue(!runtime.getSingleSongIrGate().isAcknowledged("ir.mod", "att_unk", modelA.getSHA256(), "beatoraja", "mock-ir"),
					"Unknown outcome is NOT ACKNOWLEDGED");
			resUnk.prepare();
			Thread.sleep(80L);
			assertEq(1, unkCalls.get(), "Unknown outcome blocks blind duplicate re-enqueue");

			// 4) Room locked Chart A, but loaded model & score are BOTH Chart B -> 0 sends (#1480)!
			final AtomicInteger guardCalls = new AtomicInteger(0);
			final TestIRConnectionBase guardIr = new TestIRConnectionBase() {
				@Override
				public IRResponse<Object> sendPlayData(IRChartData chart, IRScoreData score) {
					guardCalls.incrementAndGet();
					return okResponse();
				}
			};
			final ModPlayIsolationPolicy lockedAPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_ab", "sha256:" + modelA.getSHA256(), true, true, true);
			final MusicResult resMismatch = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelB, makeScore(modelB, 2, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7),
					lockedAPolicy, new MainController.ModPlayOutcomeSummary("att_ab", ModLifecycleListener.PlayOutcome.FINISHED, true, true),
					guardIr, IRConfig.IR_SEND_ALWAYS);
			resMismatch.prepare();
			Thread.sleep(80L);
			assertEq(0, guardCalls.get(), "Locked Chart A vs loaded Chart B / score B sends 0 IR requests (#1480)");

			// 5) Unseated / unknown identity -> 0 sends (#1480)!
			final ModPlayIsolationPolicy unseatedPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_spec", "sha256:" + modelA.getSHA256(), false, true, true);
			final MusicResult resSpec = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelA, makeScore(modelA, 2, 0, ClearType.Normal.id, BMSPlayerRule.Beatoraja_7),
					unseatedPolicy, new MainController.ModPlayOutcomeSummary("att_spec", ModLifecycleListener.PlayOutcome.FINISHED, true, true),
					guardIr, IRConfig.IR_SEND_ALWAYS);
			resSpec.prepare();
			Thread.sleep(80L);
			assertEq(0, guardCalls.get(), "Unseated / unknown identity sends 0 IR requests (#1480)");

			// 6) PlayOutcome.FAILED (early mid-song fail/quit) -> 0 sends (#1480)!
			final ModPlayIsolationPolicy failedRunPolicy = ModPlayIsolationPolicy.isolated(
					"ir.mod", "att_early", "sha256:" + modelA.getSHA256(), true, true, true);
			final MusicResult resEarly = buildIsolatedResultForIr(
					runtime, config, pda, pc, modelA, makeScore(modelA, 1, 0, ClearType.Failed.id, BMSPlayerRule.Beatoraja_7),
					failedRunPolicy, new MainController.ModPlayOutcomeSummary("att_early", ModLifecycleListener.PlayOutcome.FAILED, true, false),
					guardIr, IRConfig.IR_SEND_ALWAYS);
			resEarly.prepare();
			Thread.sleep(80L);
			assertEq(0, guardCalls.get(), "Early FAILED outcome sends 0 IR requests (#1480)");

			runtime.close();
		} finally {
			deleteRecursive(dir);
		}
	}

	private static void testRealBmsPlayerKeyPressStatsQuickRestartAndAutoTimingIsolation() throws Exception {
		final Path dir = Files.createTempDirectory("host-mod-iso-play-");
		try {
			final ScoreDatabaseAccessor db = new ScoreDatabaseAccessor(dir.resolve("score.db").toString());
			db.createTable();
			final PlayDataAccessor pda = allocate(PlayDataAccessor.class);
			set(pda, PlayDataAccessor.class, "scoredb", db);

			final KeyPressStats stats = new KeyPressStats();
			stats.load(pda, true);
			final KeyPressLog log = new KeyPressLog();
			log.configure(new int[]{0, 0}, new int[]{0, 1});
			for (int i = 0; i < 5; i++) {
				log.recordPress(1, 1, i, KeyPressLog.JUDGE_NONE, 0);
			}
			log.drain(0);

			final MainController main = allocate(MainController.class);
			final PlayerResource res = allocate(PlayerResource.class);
			final PlayerConfig pc = new PlayerConfig();
			pc.setJudgetiming(15);
			pc.setNotesDisplayTimingAutoAdjust(true);
			set(res, PlayerResource.class, "pconfig", pc);
			res.setPlayMode(BMSPlayerMode.PLAY);
			set(main, MainController.class, "resource", res);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "player", pc);

			final BMSPlayer play = allocate(BMSPlayer.class);
			final ModPlayIsolationPolicy iso = ModPlayIsolationPolicy.isolated(
					"play.mod", "att_p1", "sha256:" + "1".repeat(64), true, true, true);
			final BMSPlayer.PlayerProperty prop0 = new BMSPlayer.PlayerProperty(null, null, null, null);
			prop0.keyPressStats.load(pda, true);
			prop0.keyPressLog.configure(new int[]{0, 0}, new int[]{0, 1});
			for (int i = 0; i < 5; i++) {
				prop0.keyPressLog.recordPress(1, 1, i, KeyPressLog.JUDGE_NONE, 0);
			}
			prop0.keyPressLog.drain(0);
			final Object realKeyInput = allocate(Class.forName("bms.player.beatoraja.play.KeyInputProccessor"));
			set(play, MainState.class, "main", main);
			set(play, MainState.class, "resource", res);
			set(play, MainState.class, "timer", new TimerManager());
			set(play, BMSPlayer.class, "playIsolationPolicy", iso);
			set(play, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[]{prop0});
			set(play, BMSPlayer.class, "keyinput", realKeyInput);
			set(play, BMSPlayer.class, "model", decode(BMS_A, "a.bme"));

			// 1) Quick restart blocked under isolated policy
			assertTrue(!play.canRestartFromInGameMenu(), "canRestartFromInGameMenu() blocked under isolated policy");

			// 2) stopJudging() under isolated policy runs real keyinput.stopJudge without writing KeyPressStats!
			final Method stopJudging = BMSPlayer.class.getDeclaredMethod("stopJudging");
			stopJudging.setAccessible(true);
			stopJudging.invoke(play);
			assertTrue(db.getKeyPressCounts(-1).isEmpty(), "Isolated stopJudging() wrote 0 KeyPressStats rows to score.db");

			// Control check: under ModPlayIsolationPolicy.NONE, stopJudging() DOES persist KeyPressStats!
			set(play, BMSPlayer.class, "playIsolationPolicy", ModPlayIsolationPolicy.NONE);
			stopJudging.invoke(play);
			assertTrue(!db.getKeyPressCounts(-1).isEmpty(), "Normal (non-isolated) stopJudging() saves KeyPressStats normally");

			// 3) AbstractJudgeManager.finishTimingAutoAdjust() blocked under isolated policy
			final AbstractJudgeManager jm = allocate(bms.player.beatoraja.play.JudgeManager.class);
			set(jm, AbstractJudgeManager.class, "main", play);
			jm.finishTimingAutoAdjust();
			assertEq(15, pc.getJudgetiming(), "Isolated play did not mutate PlayerConfig.judgetiming");
		} finally {
			deleteRecursive(dir);
		}
	}

	private static void testRealBmsPlayerManualAbortVsNaturalGaugeFail() throws Exception {
		// 1) Manual stopPlay() from STATE_PLAY sets manuallyAborted=true and transitions to STATE_FAILED
		final MainController main = allocate(MainController.class);
		set(main, MainController.class, "sound", silentSoundManager());
		final bms.player.beatoraja.audio.AudioDriver noOpAudio =
				(bms.player.beatoraja.audio.AudioDriver) java.lang.reflect.Proxy.newProxyInstance(
						bms.player.beatoraja.audio.AudioDriver.class.getClassLoader(),
						new Class<?>[]{bms.player.beatoraja.audio.AudioDriver.class},
						(proxy, method, args) -> {
							final Class<?> rt = method.getReturnType();
							if (rt == boolean.class) return false;
							if (rt == int.class) return 0;
							if (rt == long.class) return 0L;
							if (rt == float.class) return 0f;
							if (rt == double.class) return 0d;
							return null;
						});
		set(main, MainController.class, "audio", noOpAudio);
		final BMSPlayer playAborted = allocate(BMSPlayer.class);
		final PlayerResource res = allocate(PlayerResource.class);
		final bms.player.beatoraja.BMSResource bmsRes = allocate(bms.player.beatoraja.BMSResource.class);
		set(bmsRes, bms.player.beatoraja.BMSResource.class, "audioloaders", new java.util.ArrayDeque<Thread>());
		set(bmsRes, bms.player.beatoraja.BMSResource.class, "bgaloaders", new java.util.ArrayDeque<Thread>());
		set(res, PlayerResource.class, "bmsresource", bmsRes);
		res.setPlayMode(BMSPlayerMode.PLAY);
		final BMSModel model = decode(BMS_A, "a.bme");
		final TimerManager playTimer = new TimerManager();
		playTimer.setTimerOff(bms.player.beatoraja.skin.SkinProperty.TIMER_FAILED);
		playTimer.setTimerOff(bms.player.beatoraja.skin.SkinProperty.TIMER_FADEOUT);
		final AbstractJudgeManager jm = allocate(bms.player.beatoraja.play.JudgeManager.class);
		final ScoreData partialScore = new ScoreData();
		partialScore.setNotes(Math.max(2, model.getTotalNotes()));
		set(jm, AbstractJudgeManager.class, "score", partialScore);
		final BMSPlayer.PlayerProperty prop0 = new BMSPlayer.PlayerProperty(null, jm, null, null);
		final Object tracker = allocate(BMSPlayer.class.getDeclaredField("playTimeTracker").getType());
		set(playAborted, MainState.class, "main", main);
		set(playAborted, MainState.class, "resource", res);
		set(playAborted, MainState.class, "timer", playTimer);
		set(playAborted, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[]{prop0});
		set(playAborted, BMSPlayer.class, "playTimeTracker", tracker);
		set(playAborted, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
		set(playAborted, BMSPlayer.class, "model", model);
		set(playAborted, BMSPlayer.class, "playIsolationPolicy",
				ModPlayIsolationPolicy.isolated("arena.mod", "att_abort", "sha256:" + "1".repeat(64), true, false, true));

		playAborted.stopPlay();
		assertEq(BMSPlayer.STATE_FAILED, getField(playAborted, BMSPlayer.class, "state"),
				"Manual stopPlay() during STATE_PLAY enters STATE_FAILED");
		assertEq(Boolean.TRUE, getField(playAborted, BMSPlayer.class, "manuallyAborted"),
				"Manual stopPlay() during STATE_PLAY sets manuallyAborted=true -> emits PlayOutcome.ABORTED");

		// 2) Manual stopPlay() during STATE_PRELOAD also sets manuallyAborted=true -> STATE_PRACTICE_FINISHED
		final BMSPlayer preloadAborted = allocate(BMSPlayer.class);
		final TimerManager preloadTimer = new TimerManager();
		preloadTimer.setTimerOff(bms.player.beatoraja.skin.SkinProperty.TIMER_FAILED);
		preloadTimer.setTimerOff(bms.player.beatoraja.skin.SkinProperty.TIMER_FADEOUT);
		set(preloadAborted, MainState.class, "main", main);
		set(preloadAborted, MainState.class, "resource", res);
		set(preloadAborted, MainState.class, "timer", preloadTimer);
		set(preloadAborted, BMSPlayer.class, "state", BMSPlayer.STATE_PRELOAD);
		preloadAborted.stopPlay();
		assertEq(BMSPlayer.STATE_PRACTICE_FINISHED, getField(preloadAborted, BMSPlayer.class, "state"),
				"Manual stopPlay() during STATE_PRELOAD enters STATE_PRACTICE_FINISHED");
		assertEq(Boolean.TRUE, getField(preloadAborted, BMSPlayer.class, "manuallyAborted"),
				"Manual stopPlay() during STATE_PRELOAD sets manuallyAborted=true");

		// 3) Natural gauge failure leaves manuallyAborted=false (distinct from manual ESC abort)
		final BMSPlayer naturalFailed = allocate(BMSPlayer.class);
		set(naturalFailed, BMSPlayer.class, "state", BMSPlayer.STATE_FAILED);
		assertEq(Boolean.FALSE, getField(naturalFailed, BMSPlayer.class, "manuallyAborted"),
				"Natural gauge failure keeps manuallyAborted=false -> emits PlayOutcome.FAILED");
	}

	private static void testRealBarManagerAndMusicSelectorRoundTripSession() throws Exception {
		final MainController main = allocate(MainController.class);
		final ModRuntime runtime = new ModRuntime();
		set(main, MainController.class, "modRuntime", runtime);
		set(main, MainController.class, "sound", silentSoundManager());

		final MusicSelector selector = allocate(MusicSelector.class);
		final TimerManager timer = new TimerManager();
		set(selector, MainState.class, "main", main);
		set(selector, MainState.class, "timer", timer);
		set(selector, MainState.class, "score", new ScoreDataProperty());

		final BarManager bm = new BarManager(selector);
		set(selector, MusicSelector.class, "manager", bm);

		// Populate real BarManager with 2-level nested dirs, ordinary SongBar + null in sourcebars, and selectedindex=2
		final SongData s1 = makeSong("Alpha", "1".repeat(64));
		final SongData s2 = makeSong("Beta", "2".repeat(64));
		final SongData s3 = makeSong("Gamma", "3".repeat(64));
		final SongBar b1 = new SongBar(s1);
		final SongBar b2 = new SongBar(s2);
		final SongBar b3 = new SongBar(s3);
		final DirectoryBar dirRoot = new ContainerBar("RootFolder", new Bar[]{b1, b2, b3});
		final DirectoryBar dirSub = new ContainerBar("SubFolder", new Bar[]{b1, b2, b3});

		@SuppressWarnings("unchecked")
		final Queue<DirectoryBar> dirQueue = (Queue<DirectoryBar>) getField(bm, BarManager.class, "dir");
		@SuppressWarnings("unchecked")
		final Queue<Bar> sourceQueue = (Queue<Bar>) getField(bm, BarManager.class, "sourcebars");
		dirQueue.addLast(dirRoot);
		dirQueue.addLast(dirSub);
		sourceQueue.addLast(b1);   // Ordinary SongBar (NOT DirectoryBar!)
		sourceQueue.addLast(null); // Explicit null placeholder (#1466)
		set(bm, BarManager.class, "dirString", "RootFolder > SubFolder > ");
		set(bm, BarManager.class, "currentsongs", new Bar[]{b1, b2, b3});
		set(bm, BarManager.class, "selectedindex", 2);

		// Enter mod select-bar session with GROUP + ACTION bars
		final AtomicReference<Bar> confirmedBar = new AtomicReference<>();
		final AtomicReference<BMSPlayerMode> blockedMode = new AtomicReference<>();
		final AtomicInteger backCalls = new AtomicInteger(0);
		final ModSelectBarHandler handler = new ModSelectBarHandler() {
			@Override public boolean onConfirm(Bar selectedBar) { confirmedBar.set(selectedBar); return true; }
			@Override public boolean onSecondaryAction(Bar selectedBar, BMSPlayerMode mode) { blockedMode.set(mode); return true; }
			@Override public boolean onBack() { backCalls.incrementAndGet(); return true; }
		};
		final ModSelectBarHandler.ModActionBar roomBar = ModSelectBarHandler.ModActionBar.group("join", "[ 2/4 ] Room", "abcd12");
		final ModSelectBarHandler.ModActionBar createBar = ModSelectBarHandler.ModActionBar.action("create", "[ + ] Create", "");
		assertTrue(runtime.enterSelectBarSession("sel.mod", selector, "MOD / HUB", new Bar[]{roomBar, createBar}, 0, handler),
				"Entered mod select bar session");
		assertEq(2, currentBars(bm).length, "BarManager now displays mod bars");
		assertTrue(bm.getSelected() == roomBar, "Cursor starts on index 0");

		// Clicking non-focused bar (index 1 = createBar) via selector.select(createBar) MUST dispatch createBar, NOT roomBar (#1465)!
		selector.select(createBar);
		assertTrue(confirmedBar.get() == createBar, "select(clickedBar) dispatches clicked bar identity");

		// selectSong(AUTOPLAY) MUST be intercepted by onSecondaryAction without starting play!
		selector.selectSong(BMSPlayerMode.AUTOPLAY);
		assertEq(BMSPlayerMode.AUTOPLAY, blockedMode.get(), "selectSong(AUTOPLAY) routed to onSecondaryAction");

		// Right-click / back routed through dispatchSelectBack()
		assertTrue(runtime.dispatchSelectBack(), "dispatchSelectBack handled");
		assertEq(1, backCalls.get(), "onBack called");

		// Exit session -> EXACT restoration of dir stack, SongBar + null sourcebars, currentsongs, and cursor=2!
		assertTrue(runtime.exitSelectBarSession("sel.mod", selector), "Exited mod select bar session");
		assertEq(2, dirQueue.size, "Restored 2-level dir stack");
		assertTrue(dirQueue.get(0) == dirRoot && dirQueue.get(1) == dirSub, "Restored exact DirectoryBar objects");
		assertEq(2, sourceQueue.size, "Restored 2-entry sourcebars");
		assertTrue(sourceQueue.get(0) == b1, "Restored ordinary SongBar in sourcebars[0]");
		assertTrue(sourceQueue.get(1) == null, "Restored null placeholder in sourcebars[1]");
		assertEq(3, currentBars(bm).length, "Restored 3 original song bars");
		assertTrue(bm.getSelected() == b3, "Restored exact cursor index 2 (Gamma)");
		assertEq("RootFolder > SubFolder > ", bm.getDirectoryString(), "Restored exact dirString");
		runtime.close();
	}

	/**
	 * Verifies #general #1259: generic host directory-tree filtering preserves real folders/tables,
	 * hides ineligible AND missing/downloadable ghost songs at every folder level, blocks play/download
	 * on song confirm, dispatches pick callback, handles empty folders safely, and restores cleanly.
	 */
	private static void testRealBarManagerDirectoryTreeFilterMode() throws Exception {
		final MainController main = allocate(MainController.class);
		final ModRuntime runtime = new ModRuntime();
		final PlayerConfig pc = new PlayerConfig();
		pc.validate();
		pc.setRandomSelect(false);
		final Config cfg = new Config();
		cfg.setShowNoSongExistingBar(true); // Even when ghost bars are enabled globally, filter MUST hide missing songs!
		final PlayerResource res = allocate(PlayerResource.class);
		set(res, PlayerResource.class, "config", cfg);
		set(res, PlayerResource.class, "pconfig", pc);
		set(main, MainController.class, "modRuntime", runtime);
		set(main, MainController.class, "player", pc);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "resource", res);
		set(main, MainController.class, "sound", silentSoundManager());

		final MusicSelector selector = allocate(MusicSelector.class);
		final TimerManager timer = new TimerManager();
		final bms.player.beatoraja.select.BarRenderer mockRender = allocate(bms.player.beatoraja.select.BarRenderer.class);
		set(selector, MainState.class, "main", main);
		set(selector, MainState.class, "resource", res);
		set(selector, MainState.class, "timer", timer);
		set(selector, MusicSelector.class, "config", pc);
		set(selector, MusicSelector.class, "bar", mockRender);
		set(selector, MainState.class, "score", new ScoreDataProperty());

		final BarManager bm = new BarManager(selector);
		set(selector, MusicSelector.class, "manager", bm);
		set(bm, BarManager.class, "disposed", true); // Skip async BarContentsLoaderThread in headless unit test

		final SongData eligible = makeSong("Eligible Track", "a".repeat(64));
		eligible.setPath("eligible.bms");
		final SongData ineligible = makeSong("Ineligible Track", "b".repeat(64));
		ineligible.setPath("ineligible.bms");
		final SongData missingGhost = makeSong("Missing Downloadable Track", "c".repeat(64));
		// path == null -> existsSong() == false (ghost bar that would normally trigger download!)

		final SongBar sbEligible = new SongBar(eligible);
		final SongBar sbIneligible = new SongBar(ineligible);
		final SongBar sbMissing = new SongBar(missingGhost);
		final DirectoryBar mixedFolder = new ContainerBar("Table sl10", new Bar[]{sbEligible, sbIneligible, sbMissing});
		final DirectoryBar emptyAfterFilterFolder = new ContainerBar("Table st9", new Bar[]{sbIneligible, sbMissing});
		final DirectoryBar rootDir = new ContainerBar("Tables Root", new Bar[]{mixedFolder, emptyAfterFilterFolder});

		@SuppressWarnings("unchecked")
		final Queue<DirectoryBar> dirQueue = (Queue<DirectoryBar>) getField(bm, BarManager.class, "dir");
		dirQueue.addLast(rootDir);
		set(bm, BarManager.class, "currentsongs", new Bar[]{mixedFolder, emptyAfterFilterFolder});
		set(bm, BarManager.class, "selectedindex", 0);

		final AtomicReference<SongData> picked = new AtomicReference<>();
		final ModSelectFilter filter = new ModSelectFilter() {
			@Override public boolean acceptBar(Bar bar) { return bar instanceof DirectoryBar; }
			@Override public boolean acceptSong(SongData song) { return eligible.getSha256().equals(song.getSha256()); }
			@Override public boolean onPickSong(SongData song) { picked.set(song); return true; }
			@Override public String emptyFolderLabel() { return "[ ARENA: No eligible charts ]"; }
		};

		// Enter filter session -> normal folders still visible!
		assertTrue(runtime.enterSelectFilterSession("browse.mod", selector, filter), "Entered directory-tree filter session");
		assertEq(2, currentBars(bm).length, "Both folders preserved at root level");
		// Calling selectSong(PLAY) while focused on a DirectoryBar MUST NOT queue play (#delivery #1494)!
		selector.selectSong(BMSPlayerMode.PLAY);
		assertEq(null, getField(selector, MusicSelector.class, "play"), "selectSong(PLAY) on DirectoryBar never queues play");
		assertEq(1, currentBars(bm).length, "selectSong(PLAY) opened DirectoryBar and filtered its children");
		assertTrue(bm.getSelected() instanceof SongBar sb && eligible.getSha256().equals(sb.getSongData().getSha256()),
				"Only eligible chart visible");

		// Confirm eligible SongBar -> calls onPickSong WITHOUT setting selector play mode!
		selector.select(bm.getSelected());
		assertTrue(picked.get() == eligible, "Confirming eligible SongBar invokes onPickSong");
		assertEq(null, getField(selector, MusicSelector.class, "play"), "Confirming SongBar in filter mode does NOT launch normal play");

		// Confirming a stale/ineligible SongBar directly -> blocked cleanly!
		picked.set(null);
		selector.select(sbIneligible);
		assertEq(null, picked.get(), "Stale ineligible SongBar rejected on confirm");
		selector.select(sbMissing);
		assertEq(null, picked.get(), "Missing/ghost SongBar rejected without triggering download");

		// Open folder that becomes empty after filtering -> safe non-empty placeholder bar, zero crash!
		selector.select(emptyAfterFilterFolder);
		assertEq(1, currentBars(bm).length, "Empty filtered folder shows 1 safe placeholder bar");
		assertTrue(bm.getSelected() instanceof ModSelectBarHandler.ModActionBar, "Placeholder is non-pickable ModActionBar");

		// Exit filter session -> filter cleared and pre-session directory restored!
		assertTrue(runtime.exitSelectFilterSession("browse.mod", selector), "Exited filter session");
		assertEq(null, bm.getModSelectFilter(), "BarManager filter cleared on exit");
		assertEq(2, currentBars(bm).length, "Original bars restored");
		runtime.close();
	}

	/**
	 * Verifies #delivery #1530: generic host {@code holdResultScreen} suppresses short-scene
	 * {@code MusicResultSkin} {@code TIMER_FADEOUT} at 3001ms while active, and releases cleanly
	 * once the mod disables or stops holding.
	 */
	private static void testRealMusicResultHoldScreenAndShortSceneTimeout() throws Exception {
		final MainController main = allocate(MainController.class);
		final ModRuntime runtime = new ModRuntime();
		final PlayerResource res = allocate(PlayerResource.class);
		final Config cfg = new Config();
		final PlayerConfig pc = new PlayerConfig();
		set(res, PlayerResource.class, "config", cfg);
		set(res, PlayerResource.class, "pconfig", pc);
		res.setPlayMode(BMSPlayerMode.PLAY);
		set(main, MainController.class, "modRuntime", runtime);
		set(main, MainController.class, "resource", res);
		set(main, MainController.class, "config", cfg);
		set(main, MainController.class, "player", pc);
		set(main, MainController.class, "sound", silentSoundManager());

		final java.util.concurrent.atomic.AtomicBoolean holdFlag = new java.util.concurrent.atomic.AtomicBoolean(true);
		final BeatorajaMod holdMod = simpleMod("hold.mod");
		runtime.registerMod(holdMod, null);
		runtime.addLifecycleListener("hold.mod", new ModLifecycleListener() {
			@Override public boolean holdResultScreen(MusicResult result, long elapsedMs) {
				return holdFlag.get();
			}
		});

		final TimerManager timer = new TimerManager();
		timer.setTimerOff(bms.player.beatoraja.skin.SkinProperty.TIMER_FADEOUT);
		set(timer, TimerManager.class, "nowmicrotime", 3_001_000L);
		final bms.player.beatoraja.result.MusicResultSkin shortSkin = allocate(bms.player.beatoraja.result.MusicResultSkin.class);
		shortSkin.setScene(3000);
		shortSkin.setFadeout(500);

		final MusicResult mr = new MusicResult(main);
		set(mr, MainState.class, "timer", timer);
		set(mr, MainState.class, "skin", shortSkin);
		set(mr, MusicResult.class, "resultIsolationPolicy",
				ModPlayIsolationPolicy.isolated("hold.mod", "att_hold", "sha256:" + "1".repeat(64), true, false, true));

		// At 3001ms (> 3000ms skin scene), holdResultScreen=true MUST suppress TIMER_FADEOUT (#1530)!
		mr.render();
		assertTrue(!timer.isTimerOn(bms.player.beatoraja.skin.SkinProperty.TIMER_FADEOUT),
				"holdResultScreen suppresses short-scene TIMER_FADEOUT at 3001ms (#1530)");

		// Releasing hold (or disabling mod) immediately allows normal TIMER_FADEOUT at 3001ms!
		runtime.disableMod("hold.mod");
		mr.render();
		assertTrue(timer.isTimerOn(bms.player.beatoraja.skin.SkinProperty.TIMER_FADEOUT),
				"Disabling mod releases holdResultScreen and restores normal TIMER_FADEOUT (#1530)");
		runtime.close();
	}

	private static MusicResult buildIsolatedResultForIr(
			ModRuntime runtime,
			Config config,
			PlayDataAccessor pda,
			PlayerConfig pc,
			BMSModel model,
			ScoreData score,
			ModPlayIsolationPolicy policy,
			MainController.ModPlayOutcomeSummary outcomeSummary,
			TestIRConnectionBase irConn,
			int sendPolicy) throws Exception {
		final MainController main = allocate(MainController.class);
		final PlayerResource res = allocate(PlayerResource.class);
		final TimerManager timer = new TimerManager();
		set(main, MainController.class, "modRuntime", runtime);
		set(main, MainController.class, "resource", res);
		set(main, MainController.class, "playdata", pda);
		set(main, MainController.class, "player", pc);
		set(main, MainController.class, "config", config);
		set(main, MainController.class, "sound", silentSoundManager());
		set(main, MainController.class, "lastPlayIsolationPolicy", policy);
		main.recordPlayOutcomeSummary(outcomeSummary);

		final IRConfig irCfg = new IRConfig();
		irCfg.setIrname("mock-ir");
		irCfg.setIrsend(sendPolicy);
		final MainController.IRStatus status = new MainController.IRStatus(irCfg, irConn, new IRPlayerData("id1", "p1", ""));
		set(main, MainController.class, "ir", new MainController.IRStatus[]{status});

		final SongData sd = makeSong(model.getTitle(), model.getSHA256());
		sd.setMd5(model.getMD5());
		set(res, PlayerResource.class, "config", config);
		set(res, PlayerResource.class, "model", model);
		set(res, PlayerResource.class, "songdata", sd);
		set(res, PlayerResource.class, "pconfig", pc);
		res.setPlayMode(BMSPlayerMode.PLAY);
		res.setUpdateScore(true);
		res.recordStageProvenance(PlayProvenance.standard());
		res.setScoreData(score);
		final GrooveGauge gg = new GrooveGauge(model, AbstractGrooveGauge.NORMAL, GaugeProperty.SEVENKEYS);
		res.setGrooveGauge(gg);
		final FloatArray[] logs = new FloatArray[6];
		for (int i = 0; i < logs.length; i++) {
			logs[i] = FloatArray.with(80f);
		}
		res.setGauge(logs);
		res.setPrimaryScoringSelection(PrimaryScoringSelection.standard());

		final MusicResult mr = new MusicResult(main);
		set(mr, MainState.class, "timer", timer);
		set(mr, MusicResult.class, "resultIsolationPolicy", policy);
		set(mr, bms.player.beatoraja.result.AbstractResult.class, "oldscore", new ScoreData());
		set(mr, MusicResult.class, "resultChart", new IRChartData(sd));
		return mr;
	}

	private static bms.player.beatoraja.SystemSoundManager silentSoundManager() throws Exception {
		final bms.player.beatoraja.SystemSoundManager sm = allocate(bms.player.beatoraja.SystemSoundManager.class);
		set(sm, bms.player.beatoraja.SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());
		return sm;
	}

	private static BMSModel decode(String bms, String fileName) {
		return new BMSDecoder().decode(bms.getBytes(StandardCharsets.UTF_8), fileName, false, new int[0]);
	}

	private static ScoreData makeScore(BMSModel model, int pg, int gr, int clear, BMSPlayerRule rule) {
		final ScoreData s = new ScoreData(model.getMode());
		s.setSha256(model.getSHA256());
		s.setNotes(2);
		s.setPassnotes(2);
		s.setEpg(pg);
		s.setEgr(gr);
		s.setCombo(2);
		s.setMinbp(0);
		s.setClear(clear);
		s.setGauge(AbstractGrooveGauge.NORMAL);
		s.setRule(rule);
		return s;
	}

	private static ReplayData makeReplay() {
		final ReplayData rd = new ReplayData();
		rd.keylog = new KeyInputLog[]{new KeyInputLog(1000, 0, true), new KeyInputLog(1100, 0, false)};
		return rd;
	}

	private static SongData makeSong(String title, String sha) {
		final SongData s = new SongData();
		s.setTitle(title);
		s.setSha256(sha);
		s.setMode(7);
		s.setNotes(2);
		return s;
	}

	private static BeatorajaMod simpleMod(String id) {
		return new BeatorajaMod() {
			@Override public String id() { return id; }
			@Override public String name() { return id; }
			@Override public String version() { return "1.0"; }
		};
	}

	private static IRResponse<Object> okResponse() {
		return new IRResponse<>() {
			@Override public boolean isSucceeded() { return true; }
			@Override public String getMessage() { return "ok"; }
			@Override public Object getData() { return null; }
		};
	}

	private static IRResponse<Object> failResponse() {
		return new IRResponse<>() {
			@Override public boolean isSucceeded() { return false; }
			@Override public String getMessage() { return "server error"; }
			@Override public Object getData() { return null; }
		};
	}

	private static Bar[] currentBars(BarManager bm) throws Exception {
		final Bar[] bars = (Bar[]) getField(bm, BarManager.class, "currentsongs");
		return bars != null ? bars : new Bar[0];
	}

	private static Object getField(Object target, Class<?> cls, String name) throws Exception {
		final Field f = cls.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
		final long deadline = System.currentTimeMillis() + timeoutMs;
		while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
			Thread.sleep(15L);
		}
	}

	private static void deleteRecursive(Path dir) throws Exception {
		if (dir == null || !Files.exists(dir)) return;
		try (var walk = Files.walk(dir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try { Files.deleteIfExists(p); } catch (Exception ignored) {}
			});
		}
	}

	private static void assertTrue(boolean cond, String msg) {
		if (!cond) throw new AssertionError("Assertion failed: " + msg);
	}

	private static void assertEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
		}
	}
}
