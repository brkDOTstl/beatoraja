package bms.player.beatoraja.play;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.Json;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.BMSONDecoder;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.BMSResource;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MessageRenderer;
import bms.player.beatoraja.PixmapResourcePool;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDatabaseAccessor.KeyPressCount;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.ir.RankingDataCache;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.BarRenderer;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.PreviewMusicProcessor;
import bms.player.beatoraja.select.PrimaryScoreDataCache;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.HashBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.property.StringPropertyFactory;
import bms.player.beatoraja.song.SongData;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

/**
 * Stage 2 regression: global 2-switch PlayerConfig + one-time legacy migration, exact 2x2 runtime matrix with
 * zero score.db writes (score/player/keypress) under (LR2=ON, Sync=OFF), 4+4=8 replay slot isolation + legacy
 * zero-loss/conflict backup + delete protection + atomic writes + MISSING no-PLAY-fallback, and select-screen
 * effective rule / fallback indicators + BarManager replay lamps.
 */
public final class Stage2DualSwitchAndReplaySplitTest {

	private static final String ELIGIBLE_7K_BMS = """
			#PLAYER 1
			#TITLE Stage2 Eligible 7K
			#ARTIST Stage2
			#BPM 120
			#RANK 2
			#PLAYLEVEL 1
			#TOTAL 400
			#WAV01 tap.wav
			#00119:01
			#00219:01
			""";

	private static final String ELIGIBLE_7K_BMS_2 = """
			#PLAYER 1
			#TITLE Stage2 Eligible 7K Two
			#ARTIST Stage2
			#BPM 130
			#RANK 2
			#PLAYLEVEL 2
			#TOTAL 400
			#WAV01 tap.wav
			#00111:01
			#00212:01
			""";

	private static final String UNDEFINED_LN_7K_BMS = """
			#PLAYER 1
			#TITLE Stage2 Undefined LN 7K
			#ARTIST Stage2
			#BPM 120
			#RANK 2
			#PLAYLEVEL 1
			#TOTAL 400
			#WAV01 tap.wav
			#00151:0101
			#00219:01
			""";

	private static final String CN_7K_BMS = """
			#PLAYER 1
			#TITLE Stage2 CN 7K
			#ARTIST Stage2
			#BPM 120
			#RANK 2
			#LNMODE 2
			#PLAYLEVEL 1
			#TOTAL 400
			#WAV01 tap.wav
			#00151:0101
			#00219:01
			""";

	private static final String SIMPLE_BMSON = """
			{
			  "version": "1.0.0",
			  "info": {
			    "title": "Stage2 BMSON",
			    "artist": "Stage2",
			    "mode_hint": "beat-7k",
			    "init_bpm": 120,
			    "resolution": 240,
			    "total": 400
			  },
			  "sound_channels": [
			    {
			      "name": "tap.wav",
			      "notes": [
			        {"x": 1, "y": 240, "l": 0, "c": false},
			        {"x": 2, "y": 480, "l": 0, "c": false}
			      ]
			    }
			  ]
			}
			""";

	private static final List<AutoCloseable> OPEN = new ArrayList<>();

	private Stage2DualSwitchAndReplaySplitTest() { }

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("stage2-dual-switch-replay-");
		try {
			playerConfigGlobalSwitchAndLegacyMigration(Files.createDirectory(root.resolve("config")));
			runtimeMatrix2x2AndZeroScoreDbWrites(Files.createDirectory(root.resolve("matrix")));
			replaySplitLegacyProtectionDeleteAndMissingGuard(Files.createDirectory(root.resolve("replay")));
			selectScreenEffectiveRuleFallbackIndicatorAndBarLamps(Files.createDirectory(root.resolve("select")));
			verifyT390AuditFixes(Files.createDirectory(root.resolve("t390")));
		} finally {
			closeTracked();
			deleteTree(root);
		}
		System.out.println("Stage2DualSwitchAndReplaySplitTest passed (PlayerConfig global switches & one-time migration, "
				+ "2x2 runtime matrix & zero score.db writes under LR2-only incl. keypress, 4+4 replay split / legacy backup / "
				+ "delete / atomic writes / MISSING no-PLAY-fallback, select-screen indicators & BarManager replay lamps)");
	}

	// =============================================================================================
	// 1. PlayerConfig Global 2-Switch & One-Time Legacy Migration
	// =============================================================================================
	@SuppressWarnings("unchecked")
	private static void playerConfigGlobalSwitchAndLegacyMigration(Path playersDir) throws Exception {
		// 1a. Fresh default PlayerConfig
		PlayerConfig fresh = new PlayerConfig();
		check(!fresh.isLr2Mode() && !fresh.isSyncScoring(),
				"Fresh PlayerConfig defaults to lr2Mode=false, syncScoring=false");
		for (Mode mode : Mode.values()) {
			check(fresh.getPrimaryScoringRule(mode) == SecondaryScoringRule.BEATORAJA,
					"Fresh PlayerConfig primary rule must be BEATORAJA for " + mode);
		}

		// 1b. Legacy BEAT_7K precedence: BEAT_7K=lr2 beats BEAT_14K=beatoraja -> (true, true)
		Path p1 = Files.createDirectories(playersDir.resolve("legacy_7k_lr2"));
		Files.writeString(p1.resolve("config_player.json"), """
				{
				  "id": "legacy_7k_lr2",
				  "name": "p1",
				  "primaryScoringRuleIds": {"BEAT_7K": "lr2", "BEAT_14K": "beatoraja"}
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loaded1 = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_7k_lr2");
		check(loaded1.isLr2Mode() && loaded1.isSyncScoring(),
				"Legacy BEAT_7K=lr2 must derive lr2Mode=true, syncScoring=true");

		// Inverse BEAT_7K precedence: BEAT_7K=beatoraja beats BEAT_14K=lr2 -> (false, false)
		Path p1b = Files.createDirectories(playersDir.resolve("legacy_7k_std"));
		Files.writeString(p1b.resolve("config_player.json"), """
				{
				  "id": "legacy_7k_std",
				  "name": "p1b",
				  "primaryScoringRuleIds": {"BEAT_7K": "beatoraja", "BEAT_14K": "lr2"}
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loaded1b = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_7k_std");
		check(!loaded1b.isLr2Mode() && !loaded1b.isSyncScoring(),
				"Legacy BEAT_7K=beatoraja must win over BEAT_14K=lr2 -> (false, false)");

		// 1c. Legacy BEAT_7K removed rule ("pulsus") pruned -> falls back to remaining BEAT_14K="lr2"
		Path p2 = Files.createDirectories(playersDir.resolve("legacy_pruned_7k"));
		Files.writeString(p2.resolve("config_player.json"), """
				{
				  "id": "legacy_pruned_7k",
				  "name": "p2",
				  "primaryScoringRuleIds": {"BEAT_7K": "pulsus", "BEAT_14K": "lr2"}
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loaded2 = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_pruned_7k");
		check(loaded2.isLr2Mode() && loaded2.isSyncScoring(),
				"Pruned BEAT_7K=pulsus must fall back to remaining BEAT_14K=lr2 -> (true, true)");

		// 1d. Legacy primary=beatoraja + secondary=["lr2"] -> (false, true)
		Path p3 = Files.createDirectories(playersDir.resolve("legacy_sec_lr2"));
		Files.writeString(p3.resolve("config_player.json"), """
				{
				  "id": "legacy_sec_lr2",
				  "name": "p3",
				  "primaryScoringRuleIds": {"BEAT_7K": "beatoraja"},
				  "secondaryScoringRuleIds": ["lr2"]
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loaded3 = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_sec_lr2");
		check(!loaded3.isLr2Mode() && loaded3.isSyncScoring(),
				"Legacy secondary=[lr2] with primary=beatoraja -> lr2Mode=false, syncScoring=true");

		// 1e. One-time migration + downgrade-safe preservation of legacy maps
		loaded1.setLr2Mode(false);
		loaded1.setSyncScoring(false);
		check(PlayerConfig.writeWithResult(playersDir.toString(), loaded1), "writeWithResult succeeds");
		String savedRaw = Files.readString(p1.resolve("config_player.json"), StandardCharsets.UTF_8);
		check(savedRaw.contains("lr2Mode") && savedRaw.contains("syncScoring"),
				"Persisted config_player.json must explicitly serialize lr2Mode and syncScoring");
		check(savedRaw.contains("primaryScoringRuleIds") && savedRaw.contains("BEAT_7K") && savedRaw.contains("lr2"),
				"Persisted config_player.json must preserve legacy primaryScoringRuleIds for downgrade safety");

		PlayerConfig reloaded1 = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_7k_lr2");
		check(!reloaded1.isLr2Mode() && !reloaded1.isSyncScoring(),
				"Reloaded config must keep explicit (false, false) and NEVER re-import legacy BEAT_7K=lr2");
		Field primaryMapField = PlayerConfig.class.getDeclaredField("primaryScoringRuleIds");
		primaryMapField.setAccessible(true);
		Map<String, String> preservedPrimary = (Map<String, String>) primaryMapField.get(reloaded1);
		check("lr2".equals(preservedPrimary.get("BEAT_7K")) && "beatoraja".equals(preservedPrimary.get("BEAT_14K")),
				"Legacy primaryScoringRuleIds preserved untouched after round-trip: " + preservedPrimary);

		// Also verify legacy secondaryScoringRuleIds preserved when syncScoring toggled off
		loaded3.setSyncScoring(false);
		check(PlayerConfig.writeWithResult(playersDir.toString(), loaded3), "writeWithResult p3 succeeds");
		String savedRaw3 = Files.readString(p3.resolve("config_player.json"), StandardCharsets.UTF_8);
		check(savedRaw3.contains("secondaryScoringRuleIds") && savedRaw3.contains("lr2"),
				"Persisted config_player.json preserves legacy secondaryScoringRuleIds for downgrade safety");
		PlayerConfig reloaded3 = PlayerConfig.readPlayerConfig(playersDir.toString(), "legacy_sec_lr2");
		check(!reloaded3.isLr2Mode() && !reloaded3.isSyncScoring(),
				"Reloaded p3 keeps explicit syncScoring=false and never re-imports legacy secondary=[lr2]");
		check(Arrays.equals(reloaded3.getSecondaryScoringRuleIds(), new String[]{"lr2"}),
				"Legacy secondaryScoringRuleIds array preserved on reload");

		// Materializing companion switch when toggling only one switch on raw Json-loaded legacy config
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		PlayerConfig rawLegacy = json.fromJson(PlayerConfig.class, """
				{
				  "id": "raw_leg",
				  "primaryScoringRuleIds": {"BEAT_7K": "lr2"}
				}
				""");
		rawLegacy.validate();
		rawLegacy.setLr2Mode(false); // must materialize syncScoring=true BEFORE changing lr2Mode=false
		check(!rawLegacy.isLr2Mode() && rawLegacy.isSyncScoring(),
				"setLr2Mode(false) on unmaterialized legacy LR2 profile materializes companion syncScoring=true");

		// Partial JSON: explicit lr2Mode=false with syncScoring omitted must NOT inherit syncScoring=true from stale legacy primary=lr2
		Path pPartialOff = Files.createDirectories(playersDir.resolve("partial_lr2_off"));
		Files.writeString(pPartialOff.resolve("config_player.json"), """
				{
				  "id": "partial_lr2_off",
				  "name": "partial",
				  "lr2Mode": false,
				  "primaryScoringRuleIds": {"BEAT_7K": "lr2"}
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loadedPartialOff = PlayerConfig.readPlayerConfig(playersDir.toString(), "partial_lr2_off");
		check(!loadedPartialOff.isLr2Mode() && !loadedPartialOff.isSyncScoring(),
				"Partial JSON lr2Mode=false without syncScoring must NOT derive syncScoring=true from legacy primary=lr2");

		// Partial JSON: explicit lr2Mode=false with legacy secondary=["lr2"] still derives syncScoring=true
		Path pPartialSec = Files.createDirectories(playersDir.resolve("partial_lr2_off_sec"));
		Files.writeString(pPartialSec.resolve("config_player.json"), """
				{
				  "id": "partial_lr2_off_sec",
				  "name": "partial_sec",
				  "lr2Mode": false,
				  "primaryScoringRuleIds": {"BEAT_7K": "lr2"},
				  "secondaryScoringRuleIds": ["lr2"]
				}
				""", StandardCharsets.UTF_8);
		PlayerConfig loadedPartialSec = PlayerConfig.readPlayerConfig(playersDir.toString(), "partial_lr2_off_sec");
		check(!loadedPartialSec.isLr2Mode() && loadedPartialSec.isSyncScoring(),
				"Partial JSON lr2Mode=false with legacy secondary=[lr2] must derive syncScoring=true");

		// 1f. Global lr2Mode applies to ALL Mode values
		fresh.setLr2Mode(true);
		for (Mode mode : Mode.values()) {
			check(fresh.getPrimaryScoringRule(mode) == SecondaryScoringRule.LR2,
					"Global lr2Mode=true must return LR2 for " + mode);
		}
		fresh.setLr2Mode(false);
		for (Mode mode : Mode.values()) {
			check(fresh.getPrimaryScoringRule(mode) == SecondaryScoringRule.BEATORAJA,
					"Global lr2Mode=false must return BEATORAJA for " + mode);
		}
	}

	// =============================================================================================
	// 2. Exact 2x2 Runtime Matrix + Zero score.db Writes under (LR2=ON, Sync=OFF) (incl. keypress!)
	// =============================================================================================
	private static void runtimeMatrix2x2AndZeroScoreDbWrites(Path dir) throws Exception {
		// 2a. (lr2Mode=false, syncScoring=false)
		runMatrixCell(Files.createDirectory(dir.resolve("cell_ff")), false, false);
		// 2b. (lr2Mode=false, syncScoring=true)
		runMatrixCell(Files.createDirectory(dir.resolve("cell_ft")), false, true);
		// 2c. (lr2Mode=true, syncScoring=false) — CRITICAL D2 #238 zero score.db writes
		runMatrixCell(Files.createDirectory(dir.resolve("cell_tf")), true, false);
		// 2d. (lr2Mode=true, syncScoring=true)
		runMatrixCell(Files.createDirectory(dir.resolve("cell_tt")), true, true);

		// 2e. readKeyPressCounts on a profile without score_lr2.db does NOT create score_lr2.db on disk
		Path noLr2Players = Files.createDirectory(dir.resolve("no_lr2_read_keypress"));
		Files.createDirectories(noLr2Players.resolve("p1"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(noLr2Players, "p1"))) {
			List<KeyPressCount> all = pda.readKeyPressCounts(false);
			List<KeyPressCount> today = pda.readKeyPressCounts(true);
			check(all.isEmpty() && today.isEmpty(), "Fresh profile has empty key press counts");
			check(!Files.exists(noLr2Players.resolve("p1").resolve("score_lr2.db")),
					"readKeyPressCounts must NEVER create score_lr2.db on read");
		}

		// 2f. readKeyPressCounts aggregates score.db + score_lr2.db cleanly when both exist
		Path aggPlayers = Files.createDirectory(dir.resolve("agg_keypress"));
		Files.createDirectories(aggPlayers.resolve("p1"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(aggPlayers, "p1"))) {
			pda.addKeyPressCounts(SecondaryScoringRule.BEATORAJA, List.of(new KeyPressCount(0, 1, 5), new KeyPressCount(0, 2, 3)));
			pda.addKeyPressCounts(SecondaryScoringRule.LR2, List.of(new KeyPressCount(0, 1, 7), new KeyPressCount(0, 3, 4)));
			List<KeyPressCount> all = pda.readKeyPressCounts(false);
			List<KeyPressCount> today = pda.readKeyPressCounts(true);
			check(keyCount(all, 0, 1) == 12 && keyCount(all, 0, 2) == 3 && keyCount(all, 0, 3) == 4,
					"All-time readKeyPressCounts aggregates score.db + score_lr2.db: " + all);
			check(keyCount(today, 0, 1) == 12 && keyCount(today, 0, 2) == 3 && keyCount(today, 0, 3) == 4,
					"Today readKeyPressCounts aggregates score.db + score_lr2.db: " + today);
		}

		// 2g. LR2 fallback charts (EX-HARD gauge, CN chart, .bmson chart) under (lr2Mode=true, syncScoring=false/true)
		verifyLr2FallbackRuntime(Files.createDirectory(dir.resolve("fallback_runtime")));
	}

	private static void runMatrixCell(Path cellDir, boolean lr2Mode, boolean syncScoring) throws Exception {
		Path players = Files.createDirectory(cellDir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		Config config = playerConfig(players, "p1");
		BMSModel chart = decodeBms(ELIGIBLE_7K_BMS, "cell_" + lr2Mode + "_" + syncScoring + ".bme");
		BMSPlayerRule.ChartParameters params = BMSPlayerRule.ChartParameters.fromBms(chart);
		BMSPlayerRule.validate(chart);

		try (PlayDataAccessor pda = new PlayDataAccessor(config)) {
			Path scoreDbPath = profile.resolve("score.db");
			Path lr2DbPath = profile.resolve("score_lr2.db");
			check(Files.exists(scoreDbPath), "score.db exists for cell (" + lr2Mode + "," + syncScoring + ")");
			check(!Files.exists(lr2DbPath), "score_lr2.db does not exist before play");
			ScoreDbSnapshot beforeScoreDb = snapshotScoreDb(scoreDbPath);
			check(beforeScoreDb.scoreRows == 0 && beforeScoreDb.playcount == 0 && beforeScoreDb.keypressSum == 0,
					"Fresh score.db starts empty: " + beforeScoreDb);

			PlayerConfig pconfig = new PlayerConfig();
			pconfig.setLr2Mode(lr2Mode);
			pconfig.setSyncScoring(syncScoring);
			pconfig.setGauge(AbstractGrooveGauge.NORMAL);

			SecondaryScoringRule requested = pconfig.getPrimaryScoringRule(chart.getMode());
			var probeFixture = new KeyboardJudgeCompatibilityTest.Fixture(chart, true, BMSPlayerRule.Beatoraja_7, params, AbstractGrooveGauge.NORMAL);
			PrimaryScoringSelection selection = PrimaryScoringSelection.resolve(requested, chart, probeFixture.resource, AbstractGrooveGauge.NORMAL);
			SecondaryScoringRule expectedEffective = lr2Mode ? SecondaryScoringRule.LR2 : SecondaryScoringRule.BEATORAJA;
			check(selection.requested() == expectedEffective && selection.effective() == expectedEffective && selection.reason().isEmpty(),
					"Cell (" + lr2Mode + "," + syncScoring + ") selection=" + selection);

			BMSPlayerRule primaryRule = selection.isStandard() ? BMSPlayerRule.Beatoraja_7 : selection.effective().scoreRule();
			var f = new KeyboardJudgeCompatibilityTest.Fixture(chart, true, primaryRule, params, AbstractGrooveGauge.NORMAL);
			f.playerConfig.setLr2Mode(lr2Mode);
			f.playerConfig.setSyncScoring(syncScoring);
			f.playerConfig.setGauge(AbstractGrooveGauge.NORMAL);
			set(f.resource, PlayerResource.class, "model", chart);
			set(f.resource, PlayerResource.class, "replay", new ReplayData());
			f.resource.setPlayMode(BMSPlayerMode.PLAY);
			f.resource.setUpdateScore(true);
			f.resource.setPrimaryScoringSelection(selection);
			for (var rule : SecondaryScoringRule.values()) {
				f.resource.setScoringEligibility(rule, ScoringEligibility.resolve(rule, f.playerConfig, true, 0, true));
			}

			// Exact SecondaryJudgingGroup creation check
			SecondaryJudgingGroup group = SecondaryJudgingGroup.create(f.player, chart, f.resource, 6_000_000L, AbstractGrooveGauge.NORMAL);
			if (!syncScoring) {
				check(group == null, "Cell (" + lr2Mode + "," + syncScoring + "): SecondaryJudgingGroup MUST be null (0 overhead)");
			} else {
				check(group != null && group.isRunning(), "Cell (" + lr2Mode + "," + syncScoring + "): SecondaryJudgingGroup MUST run");
			}

			// Drive real note input on lane 6 (17ms early: LR2 PG, beatoraja GR at RANK 2!)
			f.input.setKeyState(6, true, 2_017_000);
			f.judge.update(2_018_001, group);
			f.input.setKeyState(6, false, 2_050_000);
			f.input.setKeyState(6, true, 4_000_000);
			f.judge.update(4_001_000, group);

			// KeyPressStats: exact same target decision as BMSPlayer.java:656-661
			SecondaryScoringRule keyPressTarget = f.resource.getPrimaryScoringSelection().effective() == SecondaryScoringRule.LR2
					&& !f.playerConfig.isSyncScoring()
					? SecondaryScoringRule.LR2 : SecondaryScoringRule.BEATORAJA;
			KeyPressStats keyStats = new KeyPressStats();
			keyStats.load(pda, true, keyPressTarget);
			KeyPressLog keyLog = new KeyPressLog();
			keyLog.configure(new int[]{0, 0}, new int[]{0, 1});
			for (int i = 0; i < 4; i++) {
				keyLog.recordPress(1, 1, 1_000L + i * 100L, KeyPressLog.JUDGE_NONE, 0);
			}
			keyLog.drain(0);
			keyStats.save(keyLog, 0);

			// Finish secondary judging (mimicking BMSPlayer.stopJudging)
			List<PlayerResource.AlternateResultScore> alternates = new ArrayList<>();
			if (group != null) {
				for (var result : group.finish(true)) {
					var rule = result.rule();
					var secondary = result.judgment();
					var attempt = secondary.toLocalAttempt(chart);
					ScoreData secScore = attempt.toScoreData(chart.getMode());
					secScore.setRule(rule == SecondaryScoringRule.BEATORAJA ? BMSPlayerRule.Beatoraja_7 : rule.scoreRule());
					ScoreData prev = rule == SecondaryScoringRule.BEATORAJA
							? pda.readScoreData(chart, 0) : pda.readRuleBest(rule, attempt.sha256(), attempt.mode());
					alternates.add(new PlayerResource.AlternateResultScore(rule.id(), rule.displayName(),
							secScore, prev, secondary.gaugeHistory(), true));
					if (rule != SecondaryScoringRule.BEATORAJA) {
						pda.writeRuleAttempt(rule, attempt.withMetadata(secScore), true);
					}
				}
			}
			f.resource.setAlternateResultScores(alternates);

			// Prepare primary score + gauge history and run real MusicResult.updateScoreDatabase + prepareScoreDisplay + selectIRScore
			ScoreData primaryScore = f.judge.getScoreData();
			primaryScore.setSha256(chart.getSHA256());
			primaryScore.setClear(ClearType.Normal.id);
			primaryScore.setGauge(AbstractGrooveGauge.NORMAL);
			primaryScore.setRule(primaryRule);
			f.resource.setScoreData(primaryScore);
			f.resource.setGrooveGauge(new GrooveGauge(chart, AbstractGrooveGauge.NORMAL, GaugeProperty.SEVENKEYS));
			FloatArray[] gaugeSamples = new FloatArray[9];
			for (int i = 0; i < gaugeSamples.length; i++) gaugeSamples[i] = FloatArray.with(80f);
			f.resource.setGauge(gaugeSamples);

			MainController main = allocate(MainController.class);
			set(main, MainController.class, "resource", f.resource);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "player", f.playerConfig);
			set(main, MainController.class, "timer", new TimerManager());

			MusicResult result = new MusicResult(main);
			Method updateDb = MusicResult.class.getDeclaredMethod("updateScoreDatabase");
			updateDb.setAccessible(true);
			updateDb.invoke(result);
			Method prepareDisplay = MusicResult.class.getDeclaredMethod("prepareScoreDisplay");
			prepareDisplay.setAccessible(true);
			prepareDisplay.invoke(result);
			Method selectIr = MusicResult.class.getDeclaredMethod("selectIRScore");
			selectIr.setAccessible(true);
			Object irSelection = selectIr.invoke(result);

			ScoreDbSnapshot afterScoreDb = snapshotScoreDb(scoreDbPath);
			List<KeyPressCount> aggAll = pda.readKeyPressCounts(false);
			List<KeyPressCount> aggToday = pda.readKeyPressCounts(true);

			if (!lr2Mode && !syncScoring) {
				// (F, F): canonical score.db only, no score_lr2.db, IR active, keypress once in score.db
				check(!Files.exists(lr2DbPath), "(F,F) must NOT create score_lr2.db");
				check(afterScoreDb.scoreRows == 1 && afterScoreDb.playcount == 1,
						"(F,F) writes score + player to score.db: " + afterScoreDb);
				check(afterScoreDb.keypressSum == 4, "(F,F) writes keypress once to score.db: " + afterScoreDb);
				check(keyCount(aggAll, 0, 1) == 4 && keyCount(aggToday, 0, 1) == 4,
						"(F,F) readKeyPressCounts returns exact 4");
				check(!result.canSwitchScoreDisplay(), "(F,F) cannot switch score display");
				check(irSelection != null && irScore(irSelection) == primaryScore,
						"(F,F) selectIRScore returns primary BEATORAJA score");
			} else if (!lr2Mode && syncScoring) {
				// (F, T): primary BEATORAJA in score.db + secondary LR2 in score_lr2.db, keypress ONCE in score.db
				check(Files.exists(lr2DbPath), "(F,T) creates score_lr2.db");
				check(afterScoreDb.scoreRows == 1 && afterScoreDb.playcount == 1,
						"(F,T) writes score + player to score.db: " + afterScoreDb);
				check(afterScoreDb.keypressSum == 4, "(F,T) writes keypress ONCE to score.db: " + afterScoreDb);
				ScoreDbSnapshot lr2Snap = snapshotScoreDb(lr2DbPath);
				check(lr2Snap.scoreRows == 1 && lr2Snap.keypressSum == 0,
						"(F,T) writes LR2 score to score_lr2.db and zero keypresses to score_lr2.db: " + lr2Snap);
				check(keyCount(aggAll, 0, 1) == 4 && keyCount(aggToday, 0, 1) == 4,
						"(F,T) readKeyPressCounts has zero double-counting: " + aggAll);
				check(result.canSwitchScoreDisplay(), "(F,T) can switch score display");
				check(irSelection != null && irScore(irSelection) == primaryScore
						&& irScore(irSelection).getRule() == BMSPlayerRule.Beatoraja_7,
						"(F,T) selectIRScore returns BEATORAJA score");
			} else if (lr2Mode && !syncScoring) {
				// (T, F): CRITICAL D2 #238 — ZERO score.db writes across score, player, AND keypress!
				check(Files.exists(lr2DbPath), "(T,F) creates score_lr2.db");
				check(afterScoreDb.equals(beforeScoreDb),
						"(T,F) CRITICAL D2 #238: score.db MUST have ZERO score/player/keypress changes! before="
								+ beforeScoreDb + " after=" + afterScoreDb);
				ScoreDbSnapshot lr2Snap = snapshotScoreDb(lr2DbPath);
				check(lr2Snap.scoreRows == 1 && lr2Snap.keypressSum == 4,
						"(T,F) writes LR2 score AND physical keypresses exclusively into score_lr2.db: " + lr2Snap);
				check(keyCount(aggAll, 0, 1) == 4 && keyCount(aggToday, 0, 1) == 4,
						"(T,F) readKeyPressCounts aggregates LR2-only keypresses cleanly: all=" + aggAll + " today=" + aggToday);
				check(!result.canSwitchScoreDisplay(), "(T,F) cannot switch score display");
				check(irSelection == null, "(T,F) selectIRScore MUST be null (ZERO IR upload!)");
			} else {
				// (T, T): primary LR2 in score_lr2.db + secondary BEATORAJA in score.db, IR=BEATORAJA only, keypress ONCE in score.db
				check(Files.exists(lr2DbPath), "(T,T) creates score_lr2.db");
				check(afterScoreDb.scoreRows == 1 && afterScoreDb.playcount == 1,
						"(T,T) writes secondary BEATORAJA score + player to score.db: " + afterScoreDb);
				check(afterScoreDb.keypressSum == 4, "(T,T) writes keypress ONCE to score.db: " + afterScoreDb);
				ScoreDbSnapshot lr2Snap = snapshotScoreDb(lr2DbPath);
				check(lr2Snap.scoreRows == 1 && lr2Snap.keypressSum == 0,
						"(T,T) writes primary LR2 score to score_lr2.db and zero keypresses to score_lr2.db: " + lr2Snap);
				check(keyCount(aggAll, 0, 1) == 4 && keyCount(aggToday, 0, 1) == 4,
						"(T,T) readKeyPressCounts has zero double-counting: " + aggAll);
				check(result.canSwitchScoreDisplay(), "(T,T) can switch score display");
				check(irSelection != null && irScore(irSelection) != primaryScore
						&& irScore(irSelection).getRule() == BMSPlayerRule.Beatoraja_7,
						"(T,T) selectIRScore returns ONLY the independently judged BEATORAJA score");
				// Verify LR2 PG vs BEATORAJA GR difference proves independent judging!
				check(primaryScore.getEpg() + primaryScore.getLpg() == 2
						&& irScore(irSelection).getEgr() + irScore(irSelection).getLgr() == 1,
						"(T,T) LR2 primary (2 PG) and independent BEATORAJA secondary (1 GR at -17ms) remain distinct");
			}
		}
	}

	private static void verifyLr2FallbackRuntime(Path dir) throws Exception {
		// (i) EX-HARD is LR2-native (with sync=true spawning BEATORAJA secondary); ASSISTEASY falls back
		BMSModel chart = decodeBms(ELIGIBLE_7K_BMS, "exhard.bme");
		BMSPlayerRule.ChartParameters params = BMSPlayerRule.ChartParameters.fromBms(chart);
		BMSPlayerRule.validate(chart);
		for (boolean sync : new boolean[]{false, true}) {
			var fEx = new KeyboardJudgeCompatibilityTest.Fixture(chart, true, BMSPlayerRule.LunaticRave2, params, AbstractGrooveGauge.EXHARD);
			fEx.playerConfig.setLr2Mode(true);
			fEx.playerConfig.setSyncScoring(sync);
			fEx.playerConfig.setGauge(AbstractGrooveGauge.EXHARD);
			PrimaryScoringSelection exSel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, chart, fEx.resource, AbstractGrooveGauge.EXHARD);
			check(exSel.requested() == SecondaryScoringRule.LR2 && exSel.effective() == SecondaryScoringRule.LR2 && exSel.reason().isBlank(),
					"EX-HARD gauge resolves to native LR2: " + exSel);
			fEx.resource.setPrimaryScoringSelection(exSel);
			SecondaryJudgingGroup exGroup = SecondaryJudgingGroup.create(fEx.player, chart, fEx.resource, 6_000_000L, AbstractGrooveGauge.EXHARD);
			check(sync ? (exGroup != null && exGroup.finish(false).stream().anyMatch(r -> r.rule() == SecondaryScoringRule.BEATORAJA)) : exGroup == null,
					"EX-HARD LR2 secondary group matches sync=" + sync);

			var f = new KeyboardJudgeCompatibilityTest.Fixture(chart, true, BMSPlayerRule.Beatoraja_7, params, AbstractGrooveGauge.ASSISTEASY);
			f.playerConfig.setLr2Mode(true);
			f.playerConfig.setSyncScoring(sync);
			f.playerConfig.setGauge(AbstractGrooveGauge.ASSISTEASY);
			PrimaryScoringSelection sel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, chart, f.resource, AbstractGrooveGauge.ASSISTEASY);
			check(sel.requested() == SecondaryScoringRule.LR2 && sel.effective() == SecondaryScoringRule.BEATORAJA && !sel.reason().isBlank(),
					"ASSIST-EASY gauge falls back to BEATORAJA with reason: " + sel);
			f.resource.setPrimaryScoringSelection(sel);
			SecondaryJudgingGroup group = SecondaryJudgingGroup.create(f.player, chart, f.resource, 6_000_000L, AbstractGrooveGauge.ASSISTEASY);
			check(group == null, "Fallback chart must produce null SecondaryJudgingGroup (sync=" + sync + ")");
		}

		// (ii) CN/HCN chart fallback
		BMSModel cnChart = decodeBms(CN_7K_BMS, "cn_fallback.bme");
		BMSPlayerRule.ChartParameters cnParams = BMSPlayerRule.ChartParameters.fromBms(cnChart);
		BMSPlayerRule.validate(cnChart);
		var fCn = new KeyboardJudgeCompatibilityTest.Fixture(cnChart, true, BMSPlayerRule.Beatoraja_7, cnParams, AbstractGrooveGauge.NORMAL);
		fCn.playerConfig.setLr2Mode(true);
		fCn.playerConfig.setSyncScoring(false);
		PrimaryScoringSelection cnSel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, cnChart, fCn.resource, AbstractGrooveGauge.NORMAL);
		check(cnSel.requested() == SecondaryScoringRule.LR2 && cnSel.effective() == SecondaryScoringRule.BEATORAJA && !cnSel.reason().isBlank(),
				"CN chart falls back to BEATORAJA: " + cnSel);
		fCn.resource.setPrimaryScoringSelection(cnSel);
		check(SecondaryJudgingGroup.create(fCn.player, cnChart, fCn.resource, 6_000_000L, AbstractGrooveGauge.NORMAL) == null,
				"CN fallback has null SecondaryJudgingGroup");

		// (iii) .bmson chart fallback (BMSON charts have null BMS ChartParameters in PlayerResource)
		Path bmsonFile = dir.resolve("fallback.bmson");
		Files.writeString(bmsonFile, SIMPLE_BMSON, StandardCharsets.UTF_8);
		BMSModel bmsonModel = new BMSONDecoder(0).decode(new ChartInformation(bmsonFile, 0, null));
		BMSPlayerRule.validate(bmsonModel);
		var fBmson = new KeyboardJudgeCompatibilityTest.Fixture(bmsonModel, true, BMSPlayerRule.Beatoraja_7, null, AbstractGrooveGauge.NORMAL);
		fBmson.playerConfig.setLr2Mode(true);
		fBmson.playerConfig.setSyncScoring(false);
		PrimaryScoringSelection bmsonSel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, bmsonModel, fBmson.resource, AbstractGrooveGauge.NORMAL);
		PrimaryScoringSelection bmsonPreview = PrimaryScoringSelection.preview(fBmson.playerConfig, bmsonModel);
		check(bmsonSel.requested() == SecondaryScoringRule.LR2 && bmsonSel.effective() == SecondaryScoringRule.BEATORAJA && !bmsonSel.reason().isBlank(),
				"BMSON chart falls back to BEATORAJA: " + bmsonSel);
		check(bmsonPreview.effective() == SecondaryScoringRule.BEATORAJA && !bmsonPreview.reason().isBlank(),
				"BMSON preview falls back to BEATORAJA: " + bmsonPreview);
		fBmson.resource.setPrimaryScoringSelection(bmsonSel);
		check(SecondaryJudgingGroup.create(fBmson.player, bmsonModel, fBmson.resource, 6_000_000L, AbstractGrooveGauge.NORMAL) == null,
				"BMSON fallback has null SecondaryJudgingGroup");
	}

	// =============================================================================================
	// 3. 4+4=8 Replay Split, Legacy Zero-Loss / Conflict Backup, #253 Delete, Atomic Writes & MISSING Guard
	// =============================================================================================
	private static void replaySplitLegacyProtectionDeleteAndMissingGuard(Path dir) throws Exception {
		Path songs = Files.createDirectory(dir.resolve("songs"));
		Path chart1Path = songs.resolve("r1.bme");
		Path chart2Path = songs.resolve("r2.bme");
		Files.writeString(chart1Path, ELIGIBLE_7K_BMS, StandardCharsets.UTF_8);
		Files.writeString(chart2Path, ELIGIBLE_7K_BMS_2, StandardCharsets.UTF_8);

		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		Config config = playerConfig(players, "p1");
		config.setTablepath(Files.createDirectory(dir.resolve("table")).toString());
		config.setTableURL(new String[0]);

		BMSModel model1 = ChartDecoder.getDecoder(chart1Path).decode(new ChartInformation(chart1Path, 0, null));
		BMSModel model2 = ChartDecoder.getDecoder(chart2Path).decode(new ChartInformation(chart2Path, 0, null));
		Path replayDir = profile.resolve("replay");
		Path lr2ReplayDir = profile.resolve("replay_lr2");

		try (PlayDataAccessor pda = new PlayDataAccessor(config)) {
			// 3a. Independent 4+4 = 8 slots + atomic writes leaving zero .tmp files
			for (int slot = 0; slot < 4; slot++) {
				ReplayData std = makeReplay("beatoraja", model1, 100 + slot);
				ReplayData lr2 = makeReplay("lr2", model1, 200 + slot);
				check(pda.wrireReplayData(std, model1, 0, slot, SecondaryScoringRule.BEATORAJA), "write std slot " + slot);
				check(pda.wrireReplayData(lr2, model1, 0, slot, SecondaryScoringRule.LR2), "write lr2 slot " + slot);
			}
			for (int slot = 0; slot < 4; slot++) {
				check(pda.existsReplayData(model1, 0, slot, SecondaryScoringRule.BEATORAJA), "std slot exists " + slot);
				check(pda.existsReplayData(model1, 0, slot, SecondaryScoringRule.LR2), "lr2 slot exists " + slot);
				var stdInspect = pda.inspectReplayData(model1, 0, slot, SecondaryScoringRule.BEATORAJA);
				var lr2Inspect = pda.inspectReplayData(model1, 0, slot, SecondaryScoringRule.LR2);
				check(stdInspect.status() == PlayDataAccessor.ReplayLoadStatus.OK
						&& stdInspect.data().randomoptionseed == 100 + slot, "std inspect slot " + slot);
				check(lr2Inspect.status() == PlayDataAccessor.ReplayLoadStatus.OK
						&& lr2Inspect.data().randomoptionseed == 200 + slot, "lr2 inspect slot " + slot);
				check(pda.readReplayData(model1, 0, slot, SecondaryScoringRule.BEATORAJA).randomoptionseed == 100 + slot,
						"std read slot " + slot);
				check(pda.readReplayData(model1, 0, slot, SecondaryScoringRule.LR2).randomoptionseed == 200 + slot,
						"lr2 read slot " + slot);
			}
			// Course atomic write check
			BMSModel[] courseModels = {model1, model2};
			CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];
			check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", model1, 301), makeReplay("beatoraja", model2, 302)},
					courseModels, 0, 0, noConstraints), "write course replay");
			checkNoTmpFiles(replayDir);
			checkNoTmpFiles(lr2ReplayDir);

			// Clean slots on model1 for legacy tests below
			for (int slot = 0; slot < 4; slot++) {
				pda.deleteReplayData(model1, 0, slot, SecondaryScoringRule.BEATORAJA);
				pda.deleteReplayData(model1, 0, slot, SecondaryScoringRule.LR2);
			}

			// 3b. Legacy "lr2"-stamped .brd sitting in replay/ (zero-touch fallback when replay_lr2.db has no entry)
			Path stdSlot0 = replayDir.resolve(model1.getSHA256() + ".brd");
			Path lr2Slot0 = lr2ReplayDir.resolve(model1.getSHA256() + ".brd");
			writeLegacyFileInReplayDir(pda, makeReplay("lr2", model1, 501), model1, 0, stdSlot0);
			pda.getReplayStore().refreshIndex();
			check(!Files.exists(lr2Slot0) && Files.exists(stdSlot0), "Legacy lr2 placed in replay/ only");
			check(pda.existsReplayData(model1, 0, 0, SecondaryScoringRule.LR2), "Legacy lr2 in replay/ visible to LR2");
			var legacyLr2Inspect = pda.inspectReplayData(model1, 0, 0, SecondaryScoringRule.LR2);
			check(legacyLr2Inspect.status() == PlayDataAccessor.ReplayLoadStatus.OK
					&& legacyLr2Inspect.data().randomoptionseed == 501, "LR2 inspects legacy replay cleanly");
			check(!pda.existsReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"Legacy lr2 in replay/ hidden from BEATORAJA");
			check(pda.inspectReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA).status()
					== PlayDataAccessor.ReplayLoadStatus.MISSING,
					"BEATORAJA inspect on legacy lr2 returns MISSING");

			// Stage 1 invariant preserved: removed-rule ("pulsus" non-empty & empty keylog) in DB & corrupt legacy .brd STILL UNSUPPORTED_RULE / INVALID;
			// AND wrireReplayData rejects invalid/unsupported payloads pre-commit without modifying the DB!
			Path stdSlot1 = replayDir.resolve(model1.getSHA256() + "_1.brd");
			check(!pda.wrireReplayData(makeReplay("pulsus", model1, 601), model1, 0, 1, SecondaryScoringRule.BEATORAJA),
					"wrireReplayData rejects unsupported pulsus replay pre-commit");
			seedRawSingleReplayRow(profile.resolve("replay.db"), model1.getSHA256() + "_1", "pulsus", makeReplay("pulsus", model1, 601), 1);
			pda.getReplayStore().refreshIndex();
			var pulsusRes = pda.inspectReplayData(model1, 0, 1, SecondaryScoringRule.BEATORAJA);
			check(pulsusRes.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE
					&& "pulsus".equals(pulsusRes.unsupportedRule()), "Stage 1 non-empty pulsus still UNSUPPORTED_RULE");
			ReplayData emptyPulsus = new ReplayData();
			emptyPulsus.primaryScoringRuleId = "pulsus";
			emptyPulsus.sha256 = model1.getSHA256();
			emptyPulsus.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(emptyPulsus, model1, 0, 1, SecondaryScoringRule.BEATORAJA),
					"wrireReplayData rejects empty-keylog pulsus replay pre-commit");
			seedRawSingleReplayRow(profile.resolve("replay.db"), model1.getSHA256() + "_1", "pulsus", emptyPulsus, 1);
			pda.getReplayStore().refreshIndex();
			var emptyPulsusRes = pda.inspectReplayData(model1, 0, 1, SecondaryScoringRule.BEATORAJA);
			check(emptyPulsusRes.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE
					&& "pulsus".equals(emptyPulsusRes.unsupportedRule()), "Stage 1 empty-keylog pulsus still UNSUPPORTED_RULE");
			// Corrupt legacy .brd on an empty DB slot (slot 2) still returns INVALID
			Path stdSlot2Corrupt = replayDir.resolve(model1.getSHA256() + "_2.brd");
			Files.writeString(stdSlot2Corrupt, "corrupt-bytes", StandardCharsets.UTF_8);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(model1, 0, 2, SecondaryScoringRule.BEATORAJA).status()
					== PlayDataAccessor.ReplayLoadStatus.INVALID, "Stage 1 corrupt .brd still INVALID");
			Files.deleteIfExists(stdSlot2Corrupt);
			Files.deleteIfExists(stdSlot1);
			pda.getReplayStore().refreshIndex();

			// 3c. Stage 3B zero-touch legacy .brd preservation on wrireReplayData(..., BEATORAJA) over legacy "lr2" in replay/:
			//     replay.db stores BEATORAJA independently, legacy replay/<slot>.brd stays 100% byte-for-byte untouched,
			//     and LR2 transparently continues reading legacy "lr2" until LR2 itself writes/deletes!
			byte[] legacyBytesA = Files.readAllBytes(stdSlot0);
			String legacyHashA = sha256(legacyBytesA);
			check(pda.wrireReplayData(makeReplay("beatoraja", model1, 701), model1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"write BEATORAJA into replay.db while legacy lr2 sits in replay/");
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(legacyHashA),
					"Zero-touch: legacy lr2 .brd in replay/ stays 100% byte-for-byte untouched on disk");
			check(!Files.exists(lr2Slot0), "Zero-touch: no loose .brd moved into replay_lr2/");
			check(pda.readReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 701
					&& pda.readReplayData(model1, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 501,
					"Both DB BEATORAJA (701) and untouched legacy LR2 (501) readable independently");
			check(countBackups(lr2ReplayDir) == 0, "Zero conflict backup files created");

			// Writing a new LR2 replay into replay_lr2.db shadows legacy lr2 .brd while leaving disk bytes untouched
			check(pda.wrireReplayData(makeReplay("lr2", model1, 502), model1, 0, 0, SecondaryScoringRule.LR2),
					"write LR2 into replay_lr2.db");
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(legacyHashA),
					"Zero-touch: legacy lr2 .brd remains 100% untouched after LR2 DB write");
			check(pda.readReplayData(model1, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 502
					&& pda.readReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 701,
					"DB LR2 (502) shadows legacy LR2 while DB BEATORAJA (701) stays isolated");

			// Overwriting BEATORAJA again updates replay.db directly without touching legacy .brd
			check(pda.wrireReplayData(makeReplay("beatoraja", model1, 702), model1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"second BEATORAJA DB write");
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(legacyHashA),
					"Zero-touch: legacy .brd untouched across repeated BEATORAJA writes");
			check(pda.readReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 702
					&& pda.readReplayData(model1, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 502,
					"Both rules retain their exact independent DB replays");

			// 3d. deleteReplayData(..., LR2) & deleteReplayData(..., BEATORAJA) with DB tombstones + zero-touch legacy .brd
			// (i) Delete LR2 when both replay_lr2.db AND legacy lr2 .brd exist -> tombstone suppresses resurrection,
			//     BEATORAJA DB replay stays intact, and legacy .brd stays 100% byte-for-byte untouched!
			pda.deleteReplayData(model1, 0, 0, SecondaryScoringRule.LR2);
			check(!pda.existsReplayData(model1, 0, 0, SecondaryScoringRule.LR2)
					&& pda.inspectReplayData(model1, 0, 0, SecondaryScoringRule.LR2).status()
							== PlayDataAccessor.ReplayLoadStatus.MISSING,
					"Delete (i): LR2 tombstoned (NO resurrection of legacy lr2 .brd)");
			check(pda.readReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 702,
					"Delete (i): BEATORAJA DB replay completely untouched");
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(legacyHashA),
					"Delete (i): legacy .brd completely untouched on disk");

			// (ii) Fresh slot (slot 3) with ONLY legacy "lr2" in replay/:
			//      deleteReplayData(BEATORAJA) does NOT delete or tombstone it;
			//      deleteReplayData(LR2) tombstones it (exists==false) while leaving legacy .brd untouched!
			Path stdSlot3 = replayDir.resolve(model1.getSHA256() + "_3.brd");
			writeLegacyFileInReplayDir(pda, makeReplay("lr2", model1, 901), model1, 3, stdSlot3);
			pda.getReplayStore().refreshIndex();
			String legacy901Hash = sha256(Files.readAllBytes(stdSlot3));
			pda.deleteReplayData(model1, 0, 3, SecondaryScoringRule.BEATORAJA);
			check(pda.existsReplayData(model1, 0, 3, SecondaryScoringRule.LR2)
					&& Files.exists(stdSlot3) && sha256(Files.readAllBytes(stdSlot3)).equals(legacy901Hash),
					"Delete (ii): deleteReplayData(BEATORAJA) NEVER deletes/tombstones legacy lr2");
			pda.deleteReplayData(model1, 0, 3, SecondaryScoringRule.LR2);
			check(!pda.existsReplayData(model1, 0, 3, SecondaryScoringRule.LR2)
					&& pda.inspectReplayData(model1, 0, 3, SecondaryScoringRule.LR2).status()
							== PlayDataAccessor.ReplayLoadStatus.MISSING,
					"Delete (ii): deleteReplayData(LR2) tombstones sole legacy lr2 slot");
			check(Files.exists(stdSlot3) && sha256(Files.readAllBytes(stdSlot3)).equals(legacy901Hash),
					"Delete (ii): zero-touch legacy lr2 .brd stays untouched on disk");

			// (iii) Dual legacy .brd (both replay_lr2/ and replay/ lr2-stamped on model2 slot 0):
			//       deleteReplayData(LR2) writes tombstone -> NO resurrection of shadowed legacy replay, BOTH files untouched!
			Path m2Std0 = replayDir.resolve(model2.getSHA256() + ".brd");
			Path m2Lr20 = lr2ReplayDir.resolve(model2.getSHA256() + ".brd");
			writeLegacyFileInReplayDir(pda, makeReplay("lr2", model2, 903), model2, 0, m2Lr20);
			writeLegacyFileInReplayDir(pda, makeReplay("lr2", model2, 904), model2, 0, m2Std0);
			pda.getReplayStore().refreshIndex();
			String m2Lr2Hash = sha256(Files.readAllBytes(m2Lr20));
			String m2StdHash = sha256(Files.readAllBytes(m2Std0));
			check(pda.readReplayData(model2, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 903,
					"Delete (iii): replay_lr2/ takes precedence over replay/ before delete");
			pda.deleteReplayData(model2, 0, 0, SecondaryScoringRule.LR2);
			check(!pda.existsReplayData(model2, 0, 0, SecondaryScoringRule.LR2)
					&& pda.inspectReplayData(model2, 0, 0, SecondaryScoringRule.LR2).status()
							== PlayDataAccessor.ReplayLoadStatus.MISSING,
					"Delete (iii): tombstone prevents resurrection of shadowed legacy replay");
			check(Files.exists(m2Lr20) && sha256(Files.readAllBytes(m2Lr20)).equals(m2Lr2Hash)
					&& Files.exists(m2Std0) && sha256(Files.readAllBytes(m2Std0)).equals(m2StdHash),
					"Delete (iii): zero-touch leaves BOTH legacy .brd files untouched on disk");
			checkNoTmpFiles(replayDir);
			checkNoTmpFiles(lr2ReplayDir);
			checkNoTmpFiles(profile);
		}

		// 3e. MusicResult primary-only replay ownership across (LR2=ON, Sync=ON), (LR2=ON, Sync=OFF), (LR2=OFF, Sync=ON)
		verifyMusicResultReplayOwnership(Files.createDirectory(dir.resolve("result_replay")), model1);

		// 3f. MISSING replay slot no-PLAY-fallback in MusicSelector (single + course) AND BMSPlayer constructor
		verifyMissingReplayNoPlayFallback(Files.createDirectory(dir.resolve("missing_guard")), chart1Path, chart2Path);
	}

	private static void verifyMusicResultReplayOwnership(Path dir, BMSModel model) throws Exception {
		boolean[][] cases = {{true, true}, {true, false}, {false, true}};
		for (boolean[] c : cases) {
			boolean lr2Mode = c[0];
			boolean sync = c[1];
			Path players = Files.createDirectory(dir.resolve("own_" + lr2Mode + "_" + sync));
			Path profile = Files.createDirectories(players.resolve("p1"));
			Config config = playerConfig(players, "p1");
			try (PlayDataAccessor pda = new PlayDataAccessor(config)) {
				PlayerConfig pconfig = new PlayerConfig();
				pconfig.setLr2Mode(lr2Mode);
				pconfig.setSyncScoring(sync);
				pconfig.setGauge(AbstractGrooveGauge.NORMAL);
				SecondaryScoringRule eff = lr2Mode ? SecondaryScoringRule.LR2 : SecondaryScoringRule.BEATORAJA;

				PlayerResource resource = allocate(PlayerResource.class);
				set(resource, PlayerResource.class, "model", model);
				set(resource, PlayerResource.class, "pconfig", pconfig);
				resource.setPlayMode(BMSPlayerMode.PLAY);
				resource.setUpdateScore(true);
				ScoreData score = new ScoreData(model.getMode());
				score.setSha256(model.getSHA256());
				resource.setScoreData(score);
				resource.setPrimaryScoringSelection(new PrimaryScoringSelection(eff, eff, ""));
				ReplayData rd = makeReplay(eff.id(), model, lr2Mode ? 1111 : 2222);
				set(resource, PlayerResource.class, "replay", rd);

				MainController main = allocate(MainController.class);
				set(main, MainController.class, "resource", resource);
				set(main, MainController.class, "playdata", pda);
				set(main, MainController.class, "player", pconfig);
				set(main, MainController.class, "timer", new TimerManager());

				MusicResult result = new MusicResult(main);
				result.saveReplayData(0);

				Path replayDir = profile.resolve("replay");
				Path lr2Dir = profile.resolve("replay_lr2");
				Path replayDb = profile.resolve("replay.db");
				Path lr2ReplayDb = profile.resolve("replay_lr2.db");
				if (lr2Mode) {
					check(pda.existsReplayData(model, 0, 0, SecondaryScoringRule.LR2) && Files.exists(lr2ReplayDb),
							"MusicResult (" + lr2Mode + "," + sync + ") saves into replay_lr2.db");
					check(!Files.exists(replayDb) && !Files.exists(replayDir)
									&& !pda.existsReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA),
							"MusicResult (" + lr2Mode + "," + sync + ") NEVER touches replay.db or replay/");
				} else {
					check(pda.existsReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA) && Files.exists(replayDb),
							"MusicResult (F,T) saves into replay.db");
					check(!Files.exists(lr2ReplayDb) && !Files.exists(lr2Dir)
									&& !pda.existsReplayData(model, 0, 0, SecondaryScoringRule.LR2),
							"MusicResult (F,T) NEVER touches replay_lr2.db or replay_lr2/");
				}
			}
		}
	}

	private static void verifyMissingReplayNoPlayFallback(Path dir, Path chart1Path, Path chart2Path) throws Exception {
		Path players = Files.createDirectory(dir.resolve("players"));
		Path profile = Files.createDirectories(players.resolve("p1"));
		Config config = playerConfig(players, "p1");
		config.setTablepath(Files.createDirectory(dir.resolve("table")).toString());
		config.setTableURL(new String[0]);

		PlayerConfig pconfig = new PlayerConfig();
		pconfig.setGauge(AbstractGrooveGauge.NORMAL);
		PlayerResource resource = new PlayerResource(null, config, pconfig);
		set(resource, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));
		BMSModel model1 = resource.loadBMSModel(chart1Path, 0);
		BMSModel model2 = resource.loadBMSModel(chart2Path, 0);

		SongData song1 = new SongData(model1, false);
		song1.setPath(chart1Path.toString());
		SongData song2 = new SongData(model2, false);
		song2.setPath(chart2Path.toString());

		try (PlayDataAccessor pda = new PlayDataAccessor(config)) {
			TrackingMessageRenderer messages = newTrackingRenderer();
			MainController main = allocate(MainController.class);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "messageRenderer", messages);
			set(main, MainController.class, "player", pconfig);
			set(main, MainController.class, "config", null);
			set(main, MainController.class, "ircache", new RankingDataCache());
			set(main, MainController.class, "timer", new TimerManager());
			set(main, MainController.class, "resource", resource);

			PrimaryScoreDataCache scoreCache = new PrimaryScoreDataCache(pda, pconfig);
			MusicSelector select = allocate(TestSelector.class);
			set(select, MainState.class, "main", main);
			set(select, MainState.class, "resource", resource);
			set(select, MainState.class, "timer", new TimerManager());
			set(select, MusicSelector.class, "config", pconfig);
			set(select, MusicSelector.class, "scorecache", scoreCache);
			set(select, MusicSelector.class, "manager", new BarManager(select));

			Method readChart = MusicSelector.class.getDeclaredMethod("readChart", SongData.class, Bar.class);
			readChart.setAccessible(true);
			Method readCourse = MusicSelector.class.getDeclaredMethod("_readCourse", BMSPlayerMode.class, GradeBar.class);
			readCourse.setAccessible(true);
			Field playField = MusicSelector.class.getDeclaredField("play");
			playField.setAccessible(true);

			// (i) MusicSelector.readChart on empty slot -> stays off DECIDE, warns once with missingReplayMessage()
			pconfig.setLr2Mode(false);
			messages.clear();
			select.selectSong(BMSPlayerMode.REPLAY_1);
			readChart.invoke(select, song1, new SongBar(song1)); // reaching changeState would throw
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"readChart empty slot warns once: " + messages.texts());
			check(playField.get(select) == BMSPlayerMode.REPLAY_1, "readChart does not switch mode to PLAY");

			// (ii) Replay exists ONLY under BEATORAJA, active rule is LR2 -> rejected as MISSING
			check(pda.wrireReplayData(makeReplay("beatoraja", model1, 41), model1, 0, 0, SecondaryScoringRule.BEATORAJA),
					"write BEATORAJA-only replay");
			pconfig.setLr2Mode(true);
			scoreCache.clear();
			messages.clear();
			select.selectSong(BMSPlayerMode.REPLAY_1);
			readChart.invoke(select, song1, new SongBar(song1));
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"readChart LR2 rejects when only BEATORAJA replay exists: " + messages.texts());

			// (iii) Replay exists ONLY under LR2, active rule is BEATORAJA -> rejected as MISSING
			pda.deleteReplayData(model1, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(makeReplay("lr2", model1, 42), model1, 0, 0, SecondaryScoringRule.LR2),
					"write LR2-only replay");
			pconfig.setLr2Mode(false);
			scoreCache.clear();
			messages.clear();
			select.selectSong(BMSPlayerMode.REPLAY_1);
			readChart.invoke(select, song1, new SongBar(song1));
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"readChart BEATORAJA rejects when only LR2 replay exists: " + messages.texts());

			// (iv) MusicSelector._readCourse on MISSING course slot -> REJECTED_REPLAY + missingReplayMessage()
			CourseData courseData = new CourseData();
			courseData.setName("MissingCourse");
			courseData.setSong(new SongData[]{song1, song2});
			courseData.setConstraint(new CourseDataConstraint[0]);
			GradeBar gradeBar = new GradeBar(courseData);
			messages.clear();
			Object courseOutcome = readCourse.invoke(select, BMSPlayerMode.REPLAY_1, gradeBar);
			check("REJECTED_REPLAY".equals(String.valueOf(courseOutcome)),
					"_readCourse missing slot must return REJECTED_REPLAY, got " + courseOutcome);
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"_readCourse missing slot warns once: " + messages.texts());

			// (v) Direct BMSPlayer constructor on MISSING single-song slot (with replay only under OTHER rule!)
			ScoreDbSnapshot scoreBefore = snapshotScoreDb(profile.resolve("score.db"));
			PlayerResource singleRes = makeBmsPlayerResource(config, model1, song1, pconfig, BMSPlayerMode.REPLAY_1, null);
			set(main, MainController.class, "resource", singleRes);
			messages.clear();
			BMSPlayer singlePlayer = new BMSPlayer(main, singleRes);
			Method isRejected = BMSPlayer.class.getDeclaredMethod("isReplayRejected");
			isRejected.setAccessible(true);
			check((boolean) isRejected.invoke(singlePlayer),
					"BMSPlayer ctor MUST reject MISSING single-song replay (even when other rule has a replay)");
			check(PrimaryScoringSelection.missingReplayMessage().equals(singlePlayer.rejectedReplayReason()),
					"BMSPlayer records exact missingReplayMessage: " + singlePlayer.rejectedReplayReason());
			check(singleRes.getPlayMode() == BMSPlayerMode.REPLAY_1 && !singleRes.isUpdateScore(),
					"BMSPlayer MUST NOT convert MISSING REPLAY_1 to PLAY and MUST set updateScore=false");
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"BMSPlayer single missing warns once: " + messages.texts());
			set(singlePlayer, MainState.class, "skin", allocate(PlaySkin.class));
			try {
				singlePlayer.render();
				throw new AssertionError("BMSPlayer.render() must leave PLAY immediately on MISSING single replay");
			} catch (RuntimeException e) {
				check(reachedChangeState(e), "BMSPlayer.render() bounces via changeState on MISSING single replay: " + e);
			}

			// (vi) Direct BMSPlayer constructor on MISSING course slot
			PlayerResource courseRes = makeBmsPlayerResource(config, model1, song1, pconfig, BMSPlayerMode.REPLAY_1, new BMSModel[]{model1, model2});
			set(main, MainController.class, "resource", courseRes);
			messages.clear();
			BMSPlayer coursePlayer = new BMSPlayer(main, courseRes);
			check((boolean) isRejected.invoke(coursePlayer), "BMSPlayer ctor MUST reject MISSING course replay");
			check(PrimaryScoringSelection.missingReplayMessage().equals(coursePlayer.rejectedReplayReason()),
					"BMSPlayer course records exact missingReplayMessage");
			check(courseRes.getPlayMode() == BMSPlayerMode.REPLAY_1 && !courseRes.isUpdateScore(),
					"BMSPlayer course MUST NOT convert MISSING REPLAY_1 to PLAY");
			check(messages.texts().equals(List.of(PrimaryScoringSelection.missingReplayMessage())),
					"BMSPlayer course missing warns once: " + messages.texts());
			set(coursePlayer, MainState.class, "skin", allocate(PlaySkin.class));
			try {
				coursePlayer.render();
				throw new AssertionError("BMSPlayer.render() must leave PLAY immediately on MISSING course replay");
			} catch (RuntimeException e) {
				check(reachedChangeState(e), "BMSPlayer.render() bounces via changeState on MISSING course replay: " + e);
			}

			// Verify ZERO score / player / keypress writes in score.db and no score_lr2.db created
			check(snapshotScoreDb(profile.resolve("score.db")).equals(scoreBefore),
					"MISSING replay guards write zero rows to score.db");
			check(!Files.exists(profile.resolve("score_lr2.db")),
					"MISSING replay guards never create score_lr2.db");

			// (vii) MusicSelector -> BMSPlayer replay rule parity when longnoteMode > 0 causes BEATORAJA fallback
			//       (song2 has staggered lanes so ADD_CN adds a Charge Note -> PrimaryScoreDataCache classifies BEATORAJA,
			//       whereas unmodified PrimaryScoringSelection.preview(config, model2) would classify LR2!).
			check(pda.wrireReplayData(makeReplay("beatoraja", model2, 43), model2, 0, 0, SecondaryScoringRule.BEATORAJA),
					"write BEATORAJA replay for longnoteMode fallback parity check");
			pconfig.setLr2Mode(true);
			pconfig.setLongnoteMode(3); // ADD CN -> LR2 ineligible -> effective BEATORAJA
			scoreCache.clear();
			check(scoreCache.effectiveRule(song2, 0) == SecondaryScoringRule.BEATORAJA,
					"PrimaryScoreDataCache must classify song2 under longnoteMode=3 as BEATORAJA");
			check(PrimaryScoringSelection.preview(pconfig, model2).effective() == SecondaryScoringRule.LR2,
					"Unmodified preview(pconfig, model2) classifies LR2 (proving requestedReplayRule parity is required)");
			messages.clear();
			set(main, MainController.class, "resource", resource);
			set(main, MainController.class, "input", KeyboardQueueTestSupport.input(pconfig.getMode7().getKeyboardConfig()));
			select.selectSong(BMSPlayerMode.REPLAY_1);
			boolean reachedDecide = false;
			try {
				readChart.invoke(select, song2, new SongBar(song2));
			} catch (InvocationTargetException e) {
				reachedDecide = reachedChangeState(e.getTargetException());
			}
			check(reachedDecide, "readChart under longnoteMode=3 must locate BEATORAJA replay and reach DECIDE");
			check(resource.getRequestedReplayRule() == SecondaryScoringRule.BEATORAJA,
					"readChart must pass requestedReplayRule=BEATORAJA onto PlayerResource");
			BMSPlayer parityPlayer = new BMSPlayer(main, resource);
			check(!(boolean) isRejected.invoke(parityPlayer),
					"BMSPlayer must honor requestedReplayRule=BEATORAJA and NOT reject as MISSING in replay_lr2/");
			pconfig.setLongnoteMode(0);
			pconfig.setLr2Mode(false);
			scoreCache.clear();
		}
	}

	// =============================================================================================
	// 4. Select-Screen Effective Rule, Fallback Indicator, Replaceable Notice & BarManager Lamps
	// =============================================================================================
	private static void selectScreenEffectiveRuleFallbackIndicatorAndBarLamps(Path dir) throws Exception {
		Path songs = Files.createDirectory(dir.resolve("songs"));
		Path eligibleFile = songs.resolve("eligible.bme");
		Path cnFile = songs.resolve("cn.bme");
		Path undefLnFile = songs.resolve("undef_ln.bme");
		Path bmsonFile = songs.resolve("chart.bmson");
		Files.writeString(eligibleFile, ELIGIBLE_7K_BMS, StandardCharsets.UTF_8);
		Files.writeString(cnFile, CN_7K_BMS, StandardCharsets.UTF_8);
		Files.writeString(undefLnFile, UNDEFINED_LN_7K_BMS, StandardCharsets.UTF_8);
		Files.writeString(bmsonFile, SIMPLE_BMSON, StandardCharsets.UTF_8);

		BMSModel eligibleModel = ChartDecoder.getDecoder(eligibleFile).decode(new ChartInformation(eligibleFile, 0, null));
		BMSModel cnModel = ChartDecoder.getDecoder(cnFile).decode(new ChartInformation(cnFile, 0, null));
		BMSModel undefLnModel = ChartDecoder.getDecoder(undefLnFile).decode(new ChartInformation(undefLnFile, 0, null));
		BMSModel bmsonModel = ChartDecoder.getDecoder(bmsonFile).decode(new ChartInformation(bmsonFile, 0, null));

		SongData eligibleSong = new SongData(eligibleModel, false); eligibleSong.setPath(eligibleFile.toString());
		SongData cnSong = new SongData(cnModel, false); cnSong.setPath(cnFile.toString());
		SongData undefLnSong = new SongData(undefLnModel, false); undefLnSong.setPath(undefLnFile.toString());
		SongData bmsonSong = new SongData(bmsonModel, false); bmsonSong.setPath(bmsonFile.toString());

		CourseData course = new CourseData();
		course.setName("SelectCourse");
		course.setSong(new SongData[]{eligibleSong});
		course.setConstraint(new CourseDataConstraint[0]);

		CourseData ineligibleCourse = new CourseData();
		ineligibleCourse.setName("IneligibleCnCourse");
		ineligibleCourse.setSong(new SongData[]{eligibleSong});
		ineligibleCourse.setConstraint(new CourseDataConstraint[]{CourseDataConstraint.CN});

		Path players = Files.createDirectory(dir.resolve("players"));
		Files.createDirectories(players.resolve("p1"));
		Config config = playerConfig(players, "p1");
		PlayerConfig pconfig = new PlayerConfig();
		pconfig.setGauge(AbstractGrooveGauge.NORMAL);
		pconfig.setLnmode(0);

		try (PlayDataAccessor pda = new PlayDataAccessor(config)) {
			// Prepare distinct replays for BarManager lamp tests:
			// eligibleSong: BEATORAJA slot 0, LR2 slot 2
			check(pda.wrireReplayData(makeReplay("beatoraja", eligibleModel, 10), eligibleModel, 0, 0, SecondaryScoringRule.BEATORAJA),
					"lamp test write eligible std slot 0");
			check(pda.wrireReplayData(makeReplay("lr2", eligibleModel, 20), eligibleModel, 0, 2, SecondaryScoringRule.LR2),
					"lamp test write eligible lr2 slot 2");
			// undefLnSong: lnmode=0 -> LR2 slot 1; lnmode=1 (CN fallback -> BEATORAJA) -> BEATORAJA slot 3
			check(pda.wrireReplayData(makeReplay("lr2", undefLnModel, 30), undefLnModel, 0, 1, SecondaryScoringRule.LR2),
					"lamp test write undefLn lr2 slot 1 (lnmode=0)");
			check(pda.wrireReplayData(makeReplay("beatoraja", undefLnModel, 40), undefLnModel, 1, 3, SecondaryScoringRule.BEATORAJA),
					"lamp test write undefLn std slot 3 (lnmode=1)");

			PrimaryScoreDataCache cache = new PrimaryScoreDataCache(pda, pconfig);
			TrackingMessageRenderer messages = newTrackingRenderer();

			PlayerResource resource = allocate(PlayerResource.class);
			set(resource, PlayerResource.class, "config", config);
			set(resource, PlayerResource.class, "pconfig", pconfig);
			set(resource, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));

			MainController main = allocate(MainController.class);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "messageRenderer", messages);
			set(main, MainController.class, "player", pconfig);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "resource", resource);
			set(main, MainController.class, "timer", new TimerManager());

			MusicSelector selector = allocate(MusicSelector.class);
			BarManager barManager = new BarManager(selector);
			set(selector, MainState.class, "main", main);
			set(selector, MainState.class, "resource", resource);
			set(selector, MainState.class, "timer", new TimerManager());
			set(selector, MainState.class, "score", new bms.player.beatoraja.ScoreDataProperty());
			set(selector, MusicSelector.class, "config", pconfig);
			set(selector, MusicSelector.class, "scorecache", cache);
			set(selector, MusicSelector.class, "manager", barManager);
			set(selector, MusicSelector.class, "preview", allocate(NoOpPreviewMusicProcessor.class));
			set(selector, MusicSelector.class, "bar", allocate(BarRenderer.class));
			set(selector, MusicSelector.class, "banners", new PixmapResourcePool(0));
			set(selector, MusicSelector.class, "stagefiles", new PixmapResourcePool(0));

			SongBar eligibleBar = new SongBar(eligibleSong);
			SongBar cnBar = new SongBar(cnSong);
			SongBar undefLnBar = new SongBar(undefLnSong);
			SongBar bmsonBar = new SongBar(bmsonSong);
			GradeBar gradeBar = new GradeBar(course);
			GradeBar ineligibleGradeBar = new GradeBar(ineligibleCourse);
			HashBar folderBar = new HashBar(selector, "TestFolder", new SongData[]{eligibleSong});

			var spScoringRule = StringPropertyFactory.getStringProperty("scoring_rule");
			var spDetails = StringPropertyFactory.getStringProperty("primary_scoring_details");

			// 4a. Eligible 7K BMS under (lr2Mode=ON, sync=OFF), (lr2Mode=ON, sync=ON), (lr2Mode=OFF, sync=ON)
			selectBar(barManager, eligibleBar);
			pconfig.setLr2Mode(true);
			pconfig.setSyncScoring(false);
			cache.clear();
			PrimaryScoringSelection sel = selector.getSelectedPrimaryScoringSelection();
			check(sel != null && sel.requested() == SecondaryScoringRule.LR2
					&& sel.effective() == SecondaryScoringRule.LR2 && sel.reason().isEmpty(),
					"Eligible 7K (LR2=ON, Sync=OFF): " + sel);
			check("Lunatic Rave 2".equals(selector.getSelectedPrimaryScoringDetails())
					&& "Lunatic Rave 2".equals(selector.getSelectedScoringRuleSummary())
					&& "Lunatic Rave 2".equals(spDetails.get(selector))
					&& "Lunatic Rave 2".equals(spScoringRule.get(selector)),
					"Eligible 7K (LR2=ON, Sync=OFF) strings: details=" + spDetails.get(selector) + " summary=" + spScoringRule.get(selector));

			pconfig.setSyncScoring(true);
			check("Lunatic Rave 2 (+ Sync)".equals(selector.getSelectedScoringRuleSummary())
					&& "Lunatic Rave 2 (+ Sync)".equals(spScoringRule.get(selector)),
					"Eligible 7K (LR2=ON, Sync=ON) includes (+ Sync): " + spScoringRule.get(selector));

			pconfig.setLr2Mode(false);
			cache.clear();
			check("beatoraja (+ Sync)".equals(selector.getSelectedScoringRuleSummary())
					&& "beatoraja (+ Sync)".equals(spScoringRule.get(selector)),
					"Eligible 7K (LR2=OFF, Sync=ON) includes (+ Sync): " + spScoringRule.get(selector));

			// 4b. Ineligible charts & GradeBar under lr2Mode=ON
			pconfig.setLr2Mode(true);
			pconfig.setSyncScoring(false);

			// (i) EX-HARD stays native LR2; ASSIST-EASY falls back to BEATORAJA
			pconfig.setGauge(AbstractGrooveGauge.EXHARD);
			cache.clear();
			PrimaryScoringSelection exHardSel = cache.selectionFor(eligibleSong, 0);
			check(exHardSel.requested() == SecondaryScoringRule.LR2 && exHardSel.effective() == SecondaryScoringRule.LR2
					&& exHardSel.reason().isBlank(), "EX-HARD stays native LR2: " + exHardSel);
			check("Lunatic Rave 2".equals(spDetails.get(selector)) && "Lunatic Rave 2".equals(spScoringRule.get(selector)),
					"EX-HARD StringPropertyFactory stays Lunatic Rave 2: " + spDetails.get(selector));
			pconfig.setGauge(AbstractGrooveGauge.ASSISTEASY);
			cache.clear();
			PrimaryScoringSelection assistSel = cache.selectionFor(eligibleSong, 0);
			check(assistSel.requested() == SecondaryScoringRule.LR2 && assistSel.effective() == SecondaryScoringRule.BEATORAJA
					&& !assistSel.reason().isBlank(), "ASSIST-EASY fallback selection: " + assistSel);
			check(spDetails.get(selector).startsWith("Lunatic Rave 2 → beatoraja")
					&& spDetails.get(selector).contains(assistSel.reason())
					&& spScoringRule.get(selector).equals(spDetails.get(selector)),
					"ASSIST-EASY StringPropertyFactory fallback strings: " + spDetails.get(selector));
			pconfig.setGauge(AbstractGrooveGauge.NORMAL);
			cache.clear();

			// (ii) CN chart
			selectBar(barManager, cnBar);
			PrimaryScoringSelection cnSel = selector.getSelectedPrimaryScoringSelection();
			check(cnSel.requested() == SecondaryScoringRule.LR2 && cnSel.effective() == SecondaryScoringRule.BEATORAJA
					&& !cnSel.reason().isBlank(), "CN fallback selection: " + cnSel);
			check(spDetails.get(selector).contains("Lunatic Rave 2 → beatoraja")
					&& spDetails.get(selector).contains(cnSel.reason()),
					"CN StringPropertyFactory fallback: " + spDetails.get(selector));

			// (iii) .bmson chart
			selectBar(barManager, bmsonBar);
			PrimaryScoringSelection bmsonSel = selector.getSelectedPrimaryScoringSelection();
			check(bmsonSel.requested() == SecondaryScoringRule.LR2 && bmsonSel.effective() == SecondaryScoringRule.BEATORAJA
					&& !bmsonSel.reason().isBlank(), "BMSON fallback selection: " + bmsonSel);
			check(spDetails.get(selector).contains("Lunatic Rave 2 → beatoraja")
					&& spDetails.get(selector).contains(bmsonSel.reason()),
					"BMSON StringPropertyFactory fallback: " + spDetails.get(selector));

			// (iv) Eligible GradeBar routes to LR2; ineligible GradeBar (CN constraint) falls back to BEATORAJA
			selectBar(barManager, gradeBar);
			PrimaryScoringSelection gradeSel = selector.getSelectedPrimaryScoringSelection();
			check(gradeSel.requested() == SecondaryScoringRule.LR2 && gradeSel.effective() == SecondaryScoringRule.LR2
					&& gradeSel.reason().isEmpty(),
					"Eligible GradeBar routes to LR2: " + gradeSel);
			check("Lunatic Rave 2".equals(spDetails.get(selector))
					&& "Lunatic Rave 2".equals(spScoringRule.get(selector)),
					"Eligible GradeBar StringPropertyFactory routes to LR2: " + spDetails.get(selector));

			selectBar(barManager, ineligibleGradeBar);
			PrimaryScoringSelection ineligibleGradeSel = selector.getSelectedPrimaryScoringSelection();
			check(ineligibleGradeSel.requested() == SecondaryScoringRule.LR2
					&& ineligibleGradeSel.effective() == SecondaryScoringRule.BEATORAJA
					&& !ineligibleGradeSel.reason().isBlank(),
					"Ineligible GradeBar fallback selection: " + ineligibleGradeSel);
			check(spDetails.get(selector).startsWith("Lunatic Rave 2 → beatoraja")
					&& spDetails.get(selector).contains(ineligibleGradeSel.reason())
					&& spScoringRule.get(selector).equals(spDetails.get(selector)),
					"Ineligible GradeBar StringPropertyFactory fallback: " + spDetails.get(selector));

			// 4c. Replaceable scoringRuleNotice on selectedBarMoved() and dispose()
			messages.clear();
			selectBar(barManager, bmsonBar);
			selector.selectedBarMoved();
			check(messages.activeCount() == 1 && messages.activeTexts().get(0).contains("LR2 → beatoraja")
					&& messages.activeTexts().get(0).contains(bmsonSel.reason()),
					"selectedBarMoved on bmson posts 1 fallback notice: " + messages.activeTexts());
			TrackingMessage firstNotice = messages.tracked.get(0);

			// Move to second fallback bar (ineligible GradeBar) -> replaces first notice, does NOT accumulate!
			selectBar(barManager, ineligibleGradeBar);
			selector.selectedBarMoved();
			check(firstNotice.stopped, "Previous fallback notice MUST be stopped when moving to another fallback bar");
			check(messages.activeCount() == 1 && messages.activeTexts().get(0).contains(ineligibleGradeSel.reason()),
					"Moving between fallback charts replaces notice without accumulating: " + messages.activeTexts());
			TrackingMessage secondNotice = messages.tracked.get(1);

			// Move to eligible 7K chart -> clears notice (0 active)
			selectBar(barManager, eligibleBar);
			selector.selectedBarMoved();
			check(secondNotice.stopped && messages.activeCount() == 0,
					"Moving to eligible chart clears scoringRuleNotice");

			// Move back to fallback chart -> 1 active; move to DirectoryBar -> clears notice
			selectBar(barManager, cnBar);
			selector.selectedBarMoved();
			check(messages.activeCount() == 1, "Fallback notice reappears on CN bar");
			selectBar(barManager, folderBar);
			selector.selectedBarMoved();
			check(messages.activeCount() == 0, "Moving to directory bar clears scoringRuleNotice");

			// Move back to fallback chart -> 1 active; shutdown() clears notice (e.g. F5 CONFIG / F6 SKINCONFIG / folder AUTOPLAY)!
			selectBar(barManager, bmsonBar);
			selector.selectedBarMoved();
			check(messages.activeCount() == 1, "Fallback notice active before shutdown()");
			selector.shutdown();
			check(messages.activeCount() == 0, "MusicSelector.shutdown() clears scoringRuleNotice");

			// Move back to fallback chart -> 1 active; dispose() clears notice!
			selectBar(barManager, bmsonBar);
			selector.selectedBarMoved();
			check(messages.activeCount() == 1, "Fallback notice active before dispose()");
			selector.dispose();
			check(messages.activeCount() == 0, "MusicSelector.dispose() clears scoringRuleNotice");

			// 4d. BarManager replay lamps reflect active effective rule and update across lr2Mode / gauge / lnmode
			Method selectionContext = PrimaryScoreDataCache.class.getDeclaredMethod("selectionContext");
			selectionContext.setAccessible(true);

			// (i) lr2Mode=OFF, gauge=NORMAL -> eligibleBar shows BEATORAJA slot 0 only
			pconfig.setLr2Mode(false);
			pconfig.setGauge(AbstractGrooveGauge.NORMAL);
			pconfig.setLnmode(0);
			cache.clear();
			int ctxOff = (int) selectionContext.invoke(cache);
			runBarLoader(selector, eligibleBar, undefLnBar);
			check(eligibleBar.existsReplay(0) && !eligibleBar.existsReplay(2),
					"BarManager (lr2Mode=OFF): slot 0=true, slot 2=false");

			// (ii) lr2Mode=ON, gauge=NORMAL -> context changes, eligibleBar shows LR2 slot 2 only; undefLnBar (lnmode=0) shows LR2 slot 1
			pconfig.setLr2Mode(true);
			int ctxLr2 = (int) selectionContext.invoke(cache);
			check(ctxLr2 != ctxOff, "selectionContext changes when toggling lr2Mode");
			cache.clear();
			runBarLoader(selector, eligibleBar, undefLnBar);
			check(!eligibleBar.existsReplay(0) && eligibleBar.existsReplay(2),
					"BarManager (lr2Mode=ON, NORMAL): slot 0=false, slot 2=true");
			check(undefLnBar.existsReplay(1) && !undefLnBar.existsReplay(3),
					"BarManager (lr2Mode=ON, lnmode=0): undefLn uses LR2 slot 1");

			// (iii) lr2Mode=ON, gauge=EXHARD stays on LR2 (slot 2); gauge=ASSISTEASY falls back to BEATORAJA (slot 0)!
			pconfig.setGauge(AbstractGrooveGauge.EXHARD);
			int ctxExHard = (int) selectionContext.invoke(cache);
			check(ctxExHard != ctxLr2, "selectionContext changes when switching gauge to EXHARD");
			cache.clear();
			runBarLoader(selector, eligibleBar);
			check(!eligibleBar.existsReplay(0) && eligibleBar.existsReplay(2),
					"BarManager (lr2Mode=ON, EXHARD native LR2): slot 0=false, slot 2=true");
			pconfig.setGauge(AbstractGrooveGauge.ASSISTEASY);
			int ctxAssist = (int) selectionContext.invoke(cache);
			check(ctxAssist != ctxLr2 && ctxAssist != ctxExHard, "selectionContext changes when switching gauge to ASSISTEASY");
			cache.clear();
			runBarLoader(selector, eligibleBar);
			check(eligibleBar.existsReplay(0) && !eligibleBar.existsReplay(2),
					"BarManager (lr2Mode=ON, ASSISTEASY fallback): slot 0=true, slot 2=false");

			// (iv) lr2Mode=ON, gauge=NORMAL, lnmode=1 (CN) -> context changes, undefLnBar falls back to BEATORAJA slot 3!
			pconfig.setGauge(AbstractGrooveGauge.NORMAL);
			pconfig.setLnmode(1);
			int ctxLn1 = (int) selectionContext.invoke(cache);
			check(ctxLn1 != ctxLr2, "selectionContext changes when switching lnmode 0 -> 1");
			cache.clear();
			runBarLoader(selector, undefLnBar);
			check(!undefLnBar.existsReplay(1) && undefLnBar.existsReplay(3),
					"BarManager (lr2Mode=ON, lnmode=1 CN fallback): undefLn switches to BEATORAJA slot 3");

			// (v) BarManager.refreshAfterResult updates replay lamps for the active effective rule
			pconfig.setLnmode(0);
			pconfig.setLr2Mode(true);
			cache.clear();
			check(pda.wrireReplayData(makeReplay("lr2", eligibleModel, 99), eligibleModel, 0, 3, SecondaryScoringRule.LR2),
					"write new LR2 slot 3 before refreshAfterResult");
			eligibleBar.setExistsReplay(3, false);
			Bar[] bars = {eligibleBar};
			set(barManager, BarManager.class, "currentsongs", bars);
			set(barManager, BarManager.class, "selectedindex", 0);
			set(barManager, BarManager.class, "structureDirty", false);
			// Mark initialLoader non-pixmap phase completed so refreshAfterResult runs its fast path
			Object dummyLoader = createBarLoader(selector, bars);
			set(dummyLoader, dummyLoader.getClass(), "nonPixmapPhaseCompleted", true);
			set(barManager, BarManager.class, "initialLoader", dummyLoader);
			boolean refreshed = barManager.refreshAfterResult(eligibleSong, null);
			check(refreshed && !eligibleBar.existsReplay(0) && eligibleBar.existsReplay(2) && eligibleBar.existsReplay(3),
					"BarManager.refreshAfterResult updates replay lamps for active LR2 rule (0=F, 2=T, 3=T)");
		}
	}

	// =============================================================================================
	// 5. D2 T390 Audit Fixes (#leads #245 / #247)
	// =============================================================================================
	private static void verifyT390AuditFixes(Path dir) throws Exception {
		Path songs = Files.createDirectory(dir.resolve("songs"));
		Path chartPath = songs.resolve("eligible.bme");
		Files.writeString(chartPath, ELIGIBLE_7K_BMS, StandardCharsets.UTF_8);
		BMSModel model = ChartDecoder.getDecoder(chartPath).decode(new ChartInformation(chartPath, 0, null));

		// (1) Legacy unsupported ("pulsus") and corrupt files in replay/ are archived verbatim BEFORE BEATORAJA overwrite,
		//     and abort-on-IOException keeps the original untouched; deleteReplayData never silently deletes them.
		Path p1Dir = Files.createDirectory(dir.resolve("players_preserve"));
		Path profile1 = Files.createDirectories(p1Dir.resolve("p1"));
		Path replayDir = Files.createDirectories(profile1.resolve("replay"));
		Path lr2Dir = Files.createDirectories(profile1.resolve("replay_lr2"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(p1Dir, "p1"))) {
			Path stdSlot0 = replayDir.resolve(model.getSHA256() + ".brd");
			Path lr2Slot0 = lr2Dir.resolve(model.getSHA256() + ".brd");

			// (1a) Legacy unsupported "pulsus" in replay/ -> inspect returns UNSUPPORTED_RULE; delete(BEATORAJA) does NOT
			//      delete or tombstone it; wrireReplayData(BEATORAJA) writes into replay.db leaving legacy .brd 100% untouched;
			//      overwriting an unsupported DB row archives it verbatim into replay_preserved!
			writeLegacyFileInReplayDir(pda, makeReplay("pulsus", model, 701), model, 0, stdSlot0);
			pda.getReplayStore().refreshIndex();
			byte[] pulsusBytes = Files.readAllBytes(stdSlot0);
			String pulsusHash = sha256(pulsusBytes);
			check(pda.inspectReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA).status()
					== PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE,
					"T390-1a: legacy pulsus replay reports UNSUPPORTED_RULE");
			pda.deleteReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA);
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(pulsusHash)
					&& pda.inspectReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA).status()
							== PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE,
					"T390-1a: deleteReplayData(BEATORAJA) must NOT delete or tombstone unsupported legacy pulsus file");

			check(pda.wrireReplayData(makeReplay("beatoraja", model, 703), model, 0, 0, SecondaryScoringRule.BEATORAJA),
					"T390-1a: BEATORAJA DB write succeeds without touching legacy pulsus .brd");
			check(Files.exists(stdSlot0) && sha256(Files.readAllBytes(stdSlot0)).equals(pulsusHash),
					"T390-1a: legacy pulsus .brd stays 100% byte-for-byte untouched on disk");
			check(pda.readReplayData(model, 0, 0, SecondaryScoringRule.BEATORAJA).randomoptionseed == 703,
					"T390-1a: new BEATORAJA DB replay readable in slot 0");
			// Overwriting an unsupported DB row archives it into replay_preserved
			check(!pda.wrireReplayData(makeReplay("pulsus", model, 704), model, 0, 3, SecondaryScoringRule.BEATORAJA),
					"T390-1a: wrireReplayData rejects unsupported pulsus payload");
			seedRawSingleReplayRow(profile1.resolve("replay.db"), model.getSHA256() + "_3", "pulsus", makeReplay("pulsus", model, 704), 3);
			pda.getReplayStore().refreshIndex();
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 0,
					"T390-1a: no preserved rows before overwriting unsupported DB row");
			check(pda.wrireReplayData(makeReplay("beatoraja", model, 705), model, 0, 3, SecondaryScoringRule.BEATORAJA),
					"T390-1a: overwrite unsupported DB row with valid BEATORAJA");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 1,
					"T390-1a: unsupported DB row archived into replay_preserved");

			// (1b) Misplaced BEATORAJA (and blank-id) legacy .brd placed in replay_lr2/:
			//      existsReplayData(LR2)==false (no false lamp!), inspectReplayData(LR2)==INVALID (never OK!),
			//      deleteReplayData(LR2) leaves it untouched, and wrireReplayData(LR2) writes into replay_lr2.db
			//      leaving the legacy misplaced file 100% untouched on disk!
			writeLegacyFileInReplayDir(pda, makeReplay("beatoraja", model, 704), model, 0, lr2Slot0);
			pda.getReplayStore().refreshIndex();
			String misplacedHash = sha256(Files.readAllBytes(lr2Slot0));
			check(!pda.existsReplayData(model, 0, 0, SecondaryScoringRule.LR2),
					"T390-1b: misplaced beatoraja file in replay_lr2/ must NOT light LR2 lamp");
			check(pda.inspectReplayData(model, 0, 0, SecondaryScoringRule.LR2).status()
					== PlayDataAccessor.ReplayLoadStatus.INVALID,
					"T390-1b: inspectReplayData(LR2) on misplaced beatoraja file in replay_lr2/ must return INVALID, not OK");
			pda.deleteReplayData(model, 0, 0, SecondaryScoringRule.LR2);
			check(Files.exists(lr2Slot0) && sha256(Files.readAllBytes(lr2Slot0)).equals(misplacedHash)
					&& pda.inspectReplayData(model, 0, 0, SecondaryScoringRule.LR2).status()
							== PlayDataAccessor.ReplayLoadStatus.INVALID,
					"T390-1b: deleteReplayData(LR2) must NOT silently delete or tombstone misplaced foreign file");
			check(pda.wrireReplayData(makeReplay("lr2", model, 705), model, 0, 0, SecondaryScoringRule.LR2),
					"T390-1b: writing LR2 replay into replay_lr2.db succeeds");
			check(Files.exists(lr2Slot0) && sha256(Files.readAllBytes(lr2Slot0)).equals(misplacedHash),
					"T390-1b: legacy misplaced beatoraja .brd stays 100% byte-for-byte untouched on disk");
			check(pda.readReplayData(model, 0, 0, SecondaryScoringRule.LR2).randomoptionseed == 705,
					"T390-1b: LR2 DB replay readable in slot 0");

			// Also verify blank primaryScoringRuleId placed in replay_lr2/ (slot 2) is rejected as INVALID & lamp=false
			Path lr2Slot2 = lr2Dir.resolve(model.getSHA256() + "_2.brd");
			writeLegacyFileInReplayDir(pda, makeReplay(null, model, 706), model, 2, lr2Slot2);
			pda.getReplayStore().refreshIndex();
			check(!pda.existsReplayData(model, 0, 2, SecondaryScoringRule.LR2),
					"T390-1b: unstamped legacy file in replay_lr2/ must NOT light LR2 lamp");
			check(pda.inspectReplayData(model, 0, 2, SecondaryScoringRule.LR2).status()
					== PlayDataAccessor.ReplayLoadStatus.INVALID,
					"T390-1b: unstamped legacy file in replay_lr2/ must return INVALID");

			// (2) Corrupt non-gzip file repeated exists/inspect MUST NOT leak Windows file handle:
			//     immediate Files.move(tmp, target, REPLACE_EXISTING, ATOMIC_MOVE) AND wrireReplayData succeed WITHOUT GC!
			Path corruptSlot1 = replayDir.resolve(model.getSHA256() + "_1.brd");
			byte[] corruptBytes = "NOT_A_GZIP_HEADER_CORRUPT_PAYLOAD".getBytes(StandardCharsets.UTF_8);
			String corruptHash = sha256(corruptBytes);
			Files.write(corruptSlot1, corruptBytes);
			pda.getReplayStore().refreshIndex();
			for (int i = 0; i < 6; i++) {
				check(pda.existsReplayData(model, 0, 1, SecondaryScoringRule.BEATORAJA),
						"T390-2: corrupt slot1 exists under BEATORAJA");
				check(pda.inspectReplayData(model, 0, 1, SecondaryScoringRule.BEATORAJA).status()
						== PlayDataAccessor.ReplayLoadStatus.INVALID,
						"T390-2: corrupt slot1 inspect returns INVALID on repeat " + i);
			}
			// Exact D2 Windows repro: atomic overwrite of existing corrupt target WITHOUT System.gc()!
			Path tmpReplace = replayDir.resolve("atomic-replace-test.tmp");
			Files.write(tmpReplace, corruptBytes);
			try {
				Files.move(tmpReplace, corruptSlot1,
						java.nio.file.StandardCopyOption.REPLACE_EXISTING,
						java.nio.file.StandardCopyOption.ATOMIC_MOVE);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				Files.move(tmpReplace, corruptSlot1, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			}
			// Re-inspect corruptSlot1 repeatedly, then write valid replay to replay.db (leaving corrupt legacy .brd untouched!)
			for (int i = 0; i < 4; i++) {
				check(pda.inspectReplayData(model, 0, 1, SecondaryScoringRule.BEATORAJA).status()
						== PlayDataAccessor.ReplayLoadStatus.INVALID,
						"T390-2: re-inspect corrupt slot1 returns INVALID");
			}
			check(pda.wrireReplayData(makeReplay("beatoraja", model, 707), model, 0, 1, SecondaryScoringRule.BEATORAJA),
					"T390-2: wrireReplayData after corrupt inspects succeeds immediately without GC");
			check(Files.exists(corruptSlot1) && sha256(Files.readAllBytes(corruptSlot1)).equals(corruptHash),
					"T390-2: corrupt legacy .brd remains 100% untouched on disk");
			check(pda.readReplayData(model, 0, 1, SecondaryScoringRule.BEATORAJA).randomoptionseed == 707,
					"T390-2: new DB replay readable after corrupt legacy slot1");
			checkNoTmpFiles(replayDir);
			checkNoTmpFiles(lr2Dir);
		}

		// (3) Partial profile with ONLY score_lr2.db (and keypress rows) + legacy score-lunaticrave2.db:
		//     readKeyPressCounts(false/true) MUST return counts WITHOUT creating scorelog_lr2.db or scoredatalog_lr2.db!
		Path p2Dir = Files.createDirectory(dir.resolve("players_partial_lr2db"));
		Path profile2 = Files.createDirectories(p2Dir.resolve("p1"));
		Path partialLr2Db = profile2.resolve("score_lr2.db");
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + partialLr2Db);
				var stmt = conn.createStatement()) {
			stmt.executeUpdate("CREATE TABLE keypress (date INTEGER NOT NULL, side INTEGER NOT NULL, skin_offset INTEGER NOT NULL, [count] INTEGER NOT NULL, PRIMARY KEY (date, side, skin_offset))");
			long today = bms.player.beatoraja.ScoreDatabaseAccessor.today();
			stmt.executeUpdate("INSERT INTO keypress VALUES (" + today + ", 0, 1, 17)");
			stmt.executeUpdate("INSERT INTO keypress VALUES (" + (today - 86400) + ", 0, 1, 25)");
		}
		Path scorelogLr2 = profile2.resolve("scorelog_lr2.db");
		Path scoredatalogLr2 = profile2.resolve("scoredatalog_lr2.db");
		check(!Files.exists(scorelogLr2) && !Files.exists(scoredatalogLr2),
				"T390-3: precondition log DBs absent");
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(p2Dir, "p1"))) {
			List<KeyPressCount> total = pda.readKeyPressCounts(false);
			List<KeyPressCount> today = pda.readKeyPressCounts(true);
			check(keyCount(total, 0, 1) == 42L, "T390-3: readKeyPressCounts(false) reads 42 from partial score_lr2.db, got " + total);
			check(keyCount(today, 0, 1) == 17L, "T390-3: readKeyPressCounts(true) reads 17 from partial score_lr2.db, got " + today);
			check(!Files.exists(scorelogLr2), "T390-3: readKeyPressCounts MUST NOT create scorelog_lr2.db");
			check(!Files.exists(scoredatalogLr2), "T390-3: readKeyPressCounts MUST NOT create scoredatalog_lr2.db");
		}

		// (4) PrimaryScoreDataCache.isLr2EligibleForSync caches #RANDOM chart (0 disk reads after warmup across 12 summary calls!)
		Path randomFile = songs.resolve("random_sync.bme");
		Files.writeString(randomFile, """
				#PLAYER 1
				#TITLE Random Sync Cache Test
				#ARTIST Stage2
				#BPM 120
				#RANK 2
				#PLAYLEVEL 1
				#TOTAL 400
				#WAV01 tap.wav
				#RANDOM 2
				#IF 1
				#00111:01
				#ENDIF
				#IF 2
				#00112:01
				#ENDIF
				#00213:01
				""", StandardCharsets.UTF_8);
		BMSModel randomModel = ChartDecoder.getDecoder(randomFile).decode(new ChartInformation(randomFile, 0, null));
		SongData randomSong = new SongData(randomModel, false);
		randomSong.setPath(randomFile.toString());
		check(randomSong.hasRandomSequence(), "T390-4: precondition hasRandomSequence == true");

		Path p3Dir = Files.createDirectory(dir.resolve("players_sync_cache"));
		Files.createDirectories(p3Dir.resolve("p1"));
		Config c3 = playerConfig(p3Dir, "p1");
		PlayerConfig pc3 = new PlayerConfig();
		pc3.setLr2Mode(false);
		pc3.setSyncScoring(true);
		pc3.setGauge(AbstractGrooveGauge.NORMAL);
		try (PlayDataAccessor pda = new PlayDataAccessor(c3)) {
			PrimaryScoreDataCache cache = new PrimaryScoreDataCache(pda, pc3);
			MusicSelector selector = allocate(MusicSelector.class);
			BarManager bm = new BarManager(selector);
			set(selector, MusicSelector.class, "config", pc3);
			set(selector, MusicSelector.class, "scorecache", cache);
			set(selector, MusicSelector.class, "manager", bm);
			selectBar(bm, new SongBar(randomSong));

			String warmup = selector.getSelectedScoringRuleSummary();
			check("beatoraja (+ Sync)".equals(warmup), "T390-4: warmup summary must be 'beatoraja (+ Sync)', got " + warmup);
			// Delete chart file from disk after warmup: 12 repeated summary calls MUST hit cache with ZERO disk reads!
			Files.delete(randomFile);
			for (int i = 0; i < 12; i++) {
				String repeated = selector.getSelectedScoringRuleSummary();
				check("beatoraja (+ Sync)".equals(repeated),
						"T390-4: cached summary call #" + i + " must not re-read deleted chart file, got " + repeated);
			}
			// After cache.clear() (or context change), cache invalidates properly
			cache.clear();
			String afterClear = selector.getSelectedScoringRuleSummary();
			check("beatoraja".equals(afterClear),
					"T390-4: after cache.clear() deleted chart is re-evaluated as ineligible, got " + afterClear);
		}

		// (5) T396 INVALID-replay DB overwrite preservation symmetry (#leads #250 + Stage 3B replay_preserved):
		//     All 5 INVALID DB cases (raja empty keylog, LR2 empty keylog, 2-song course with 1 valid,
		//     2-song course with stage-2 empty keylog, 2-song course with 3 valid) archive original payload into
		//     replay_preserved before DB overwrite, while normal valid same-rule DB slots overwrite directly with
		//     ZERO extra replay_preserved rows (and zero mutation of any legacy .brd on disk).
		Path chart2Path = songs.resolve("eligible2.bme");
		Files.writeString(chart2Path, ELIGIBLE_7K_BMS_2, StandardCharsets.UTF_8);
		BMSModel model2 = ChartDecoder.getDecoder(chart2Path).decode(new ChartInformation(chart2Path, 0, null));
		BMSModel[] course2 = new BMSModel[]{model, model2};
		CourseDataConstraint[] noConstraints = new CourseDataConstraint[0];

		Path p4Dir = Files.createDirectory(dir.resolve("players_t396_invalid"));
		Path profile4 = Files.createDirectories(p4Dir.resolve("p1"));
		Path rDir4 = Files.createDirectories(profile4.resolve("replay"));
		Path lr2Dir4 = Files.createDirectories(profile4.resolve("replay_lr2"));
		try (PlayDataAccessor pda = new PlayDataAccessor(playerConfig(p4Dir, "p1"))) {
			// (5a) Single-song BEATORAJA empty keylog in replay.db -> archived into replay_preserved;
			//      subsequent valid overwrite creates NO extra preserved row!
			ReplayData emptyRaja = new ReplayData();
			emptyRaja.primaryScoringRuleId = "beatoraja";
			emptyRaja.sha256 = model.getSHA256();
			emptyRaja.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(emptyRaja, model, 0, 2, SecondaryScoringRule.BEATORAJA),
					"T396-5a: wrireReplayData rejects empty raja pre-commit");
			seedRawSingleReplayRow(profile4.resolve("replay.db"), model.getSHA256() + "_2", "beatoraja", emptyRaja, 2);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(model, 0, 2, SecondaryScoringRule.BEATORAJA).status()
					== PlayDataAccessor.ReplayLoadStatus.INVALID, "T396-5a: empty raja is INVALID");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 0,
					"T396-5a: 0 preserved rows before overwrite");
			check(pda.wrireReplayData(makeReplay("beatoraja", model, 801), model, 0, 2, SecondaryScoringRule.BEATORAJA),
					"T396-5a: valid raja overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 1,
					"T396-5a: empty raja DB row archived into replay_preserved");
			// Normal valid overwrite must NOT create a second preserved row
			check(pda.wrireReplayData(makeReplay("beatoraja", model, 802), model, 0, 2, SecondaryScoringRule.BEATORAJA),
					"T396-5a: second valid raja overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == 1,
					"T396-5a: valid same-rule overwrite must NOT create extra replay_preserved row");

			// (5b) Single-song LR2 empty keylog in replay_lr2.db -> archived into replay_preserved;
			//      subsequent valid LR2 overwrite creates NO extra preserved row!
			ReplayData emptyLr2 = new ReplayData();
			emptyLr2.primaryScoringRuleId = "lr2";
			emptyLr2.sha256 = model.getSHA256();
			emptyLr2.keylog = new KeyInputLog[0];
			check(!pda.wrireReplayData(emptyLr2, model, 0, 2, SecondaryScoringRule.LR2),
					"T396-5b: wrireReplayData rejects empty LR2 pre-commit");
			seedRawSingleReplayRow(profile4.resolve("replay_lr2.db"), model.getSHA256() + "_2", "lr2", emptyLr2, 2);
			pda.getReplayStore().refreshIndex();
			check(pda.inspectReplayData(model, 0, 2, SecondaryScoringRule.LR2).status()
					== PlayDataAccessor.ReplayLoadStatus.INVALID, "T396-5b: empty LR2 is INVALID");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == 0,
					"T396-5b: 0 LR2 preserved rows before overwrite");
			check(pda.wrireReplayData(makeReplay("lr2", model, 803), model, 0, 2, SecondaryScoringRule.LR2),
					"T396-5b: valid LR2 overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == 1,
					"T396-5b: empty LR2 DB row archived into replay_preserved");
			check(pda.wrireReplayData(makeReplay("lr2", model, 804), model, 0, 2, SecondaryScoringRule.LR2),
					"T396-5b: second valid LR2 overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.LR2) == 1,
					"T396-5b: valid LR2 overwrite must NOT create extra replay_preserved row");

			// (5c) 2-song course INVALID DB cases: (i) 1 valid entry, (ii) 2 entries with stage-2 empty keylog, (iii) 3 valid entries
			ReplayData emptyStage2 = new ReplayData();
			emptyStage2.primaryScoringRuleId = "beatoraja";
			emptyStage2.sha256 = model2.getSHA256();
			emptyStage2.keylog = new KeyInputLog[0];
			ReplayData[][] invalidCourseCases = new ReplayData[][]{
					new ReplayData[]{makeReplay("beatoraja", model, 811)},
					new ReplayData[]{makeReplay("beatoraja", model, 812), emptyStage2},
					new ReplayData[]{makeReplay("beatoraja", model, 813), makeReplay("beatoraja", model2, 814), makeReplay("beatoraja", model, 815)}
			};
			String course2FullKey = "v1|ln=0|lnmode=0|idx=0|c=|h=" + model.getSHA256() + "," + model2.getSHA256();
			int preservedBeforeCourse = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			for (int c = 0; c < invalidCourseCases.length; c++) {
				pda.deleteReplayData(course2, 0, 0, noConstraints);
				check(!pda.wrireReplayData(invalidCourseCases[c], course2, 0, 0, noConstraints),
						"T396-5c(" + c + "): wrireReplayData rejects invalid course pre-commit");
				seedRawCourseReplayRow(profile4.resolve("replay.db"), course2FullKey, "beatoraja",
						invalidCourseCases[c], model.getSHA256() + "," + model2.getSHA256(), 0);
				pda.getReplayStore().refreshIndex();
				check(pda.inspectReplayData(course2, 0, 0, noConstraints).status()
						== PlayDataAccessor.ReplayLoadStatus.INVALID,
						"T396-5c(" + c + "): invalid course inspect must return INVALID");
				// Overwrite with valid 2-stage course replay -> MUST archive invalid DB row into replay_preserved!
				check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", model, 820 + c), makeReplay("beatoraja", model2, 830 + c)},
						course2, 0, 0, noConstraints), "T396-5c(" + c + "): valid course overwrite succeeds");
				check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == preservedBeforeCourse + c + 1,
						"T396-5c(" + c + "): invalid course DB row archived into replay_preserved");
				check(pda.inspectReplayData(course2, 0, 0, noConstraints).status()
						== PlayDataAccessor.ReplayLoadStatus.OK,
						"T396-5c(" + c + "): new valid course replay is OK");
			}
			// Overwriting an already-valid 2-stage course with another valid 2-stage course creates NO extra preserved row!
			int preservedAfterInvalid = pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA);
			check(pda.wrireReplayData(new ReplayData[]{makeReplay("beatoraja", model, 840), makeReplay("beatoraja", model2, 841)},
					course2, 0, 0, noConstraints), "T396-5c: valid-over-valid course overwrite succeeds");
			check(pda.getReplayStore().preservedRowCount(SecondaryScoringRule.BEATORAJA) == preservedAfterInvalid,
					"T396-5c: valid-over-valid course overwrite must NOT create extra replay_preserved row");
			checkNoTmpFiles(rDir4);
			checkNoTmpFiles(lr2Dir4);
			checkNoTmpFiles(profile4);
		}
	}

	// =============================================================================================
	// Helpers
	// =============================================================================================
	private static void selectBar(BarManager manager, Bar bar) throws Exception {
		set(manager, BarManager.class, "currentsongs", new Bar[]{bar});
		set(manager, BarManager.class, "selectedindex", 0);
	}

	private static Object createBarLoader(MusicSelector selector, Bar[] bars) throws Exception {
		Class<?> loaderClass = Class.forName("bms.player.beatoraja.select.BarManager$BarContentsLoaderThread");
		Constructor<?> ctor = loaderClass.getDeclaredConstructor(MusicSelector.class, Bar[].class, boolean.class);
		ctor.setAccessible(true);
		return ctor.newInstance(selector, bars, false);
	}

	private static void runBarLoader(MusicSelector selector, Bar... bars) throws Exception {
		Object loader = createBarLoader(selector, bars);
		// Stop before pixmap phase isn't needed because songs have no banner/stagefile paths
		((Runnable) loader).run();
	}

	private static PlayerResource makeBmsPlayerResource(Config config, BMSModel model, SongData song, PlayerConfig pconfig,
			BMSPlayerMode playMode, BMSModel[] courseModels) throws Exception {
		PlayerResource res = new PlayerResource(null, config, pconfig);
		set(res, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));
		set(res, PlayerResource.class, "model", model);
		set(res, PlayerResource.class, "songdata", song);
		set(res, PlayerResource.class, "orgmode", model.getMode());
		set(res, PlayerResource.class, "replay", new ReplayData());
		set(res, PlayerResource.class, "course", courseModels);
		res.setPlayMode(playMode);
		res.setUpdateScore(true);
		res.setUpdateCourseScore(true);
		return res;
	}

	private static ScoreData irScore(Object irSelection) throws Exception {
		Method scoreMethod = irSelection.getClass().getDeclaredMethod("score");
		scoreMethod.setAccessible(true);
		return (ScoreData) scoreMethod.invoke(irSelection);
	}

	private static BMSModel decodeBms(String content, String fileName) {
		return new BMSDecoder().decode(content.getBytes(StandardCharsets.UTF_8), fileName, false, new int[0]);
	}

	private static Config playerConfig(Path playersDir, String name) {
		Config config = new Config();
		config.setPlayerpath(playersDir.toString());
		config.setPlayername(name);
		return config;
	}

	private static ReplayData makeReplay(String ruleId, BMSModel model, long seed) {
		ReplayData rd = new ReplayData();
		rd.primaryScoringRuleId = ruleId;
		rd.sha256 = model.getSHA256();
		rd.randomoption = 1;
		rd.randomoptionseed = seed;
		rd.gauge = AbstractGrooveGauge.NORMAL;
		rd.keylog = new KeyInputLog[]{new KeyInputLog(1000, 0, true), new KeyInputLog(2000, 0, false)};
		return rd;
	}

	/** Writes a legacy gzip-JSON {@code .brd} replay directly to {@code targetReplayPath}. */
	private static void writeLegacyFileInReplayDir(PlayDataAccessor pda, ReplayData replay, BMSModel model,
			int slot, Path targetReplayPath) throws Exception {
		Path parent = targetReplayPath.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Json json = new Json();
		json.setOutputType(com.badlogic.gdx.utils.JsonWriter.OutputType.json);
		replay.shrink();
		try (var writer = new OutputStreamWriter(
				new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(targetReplayPath))),
				StandardCharsets.UTF_8)) {
			writer.write(json.prettyPrint(replay));
			writer.flush();
		}
	}

	private static byte[] gzipReplayJson(Object obj) throws Exception {
		if (obj instanceof ReplayData rd) {
			rd.shrink();
		} else if (obj instanceof ReplayData[] arr) {
			for (ReplayData rd : arr) {
				if (rd != null) rd.shrink();
			}
		}
		Json json = new Json();
		json.setOutputType(com.badlogic.gdx.utils.JsonWriter.OutputType.json);
		var baos = new java.io.ByteArrayOutputStream();
		try (var writer = new OutputStreamWriter(new GZIPOutputStream(baos), StandardCharsets.UTF_8)) {
			writer.write(json.toJson(obj));
			writer.flush();
		}
		return baos.toByteArray();
	}

	private static void ensureReplayDbSchema(java.sql.Connection conn) throws Exception {
		try (var st = conn.createStatement()) {
			st.executeUpdate("""
					CREATE TABLE IF NOT EXISTS replay_entry (
					    entry_kind TEXT NOT NULL, slot_key TEXT NOT NULL, kind INTEGER NOT NULL,
					    rule_id TEXT NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, format INTEGER NOT NULL DEFAULT 1,
					    payload BLOB, blob_sha256 TEXT, updated_at INTEGER NOT NULL,
					    course_hashes TEXT, course_ln INTEGER, course_lnmode INTEGER,
					    course_constraints TEXT, slot_index INTEGER, PRIMARY KEY (entry_kind, slot_key)
					)""");
			st.executeUpdate("""
					CREATE TABLE IF NOT EXISTS replay_preserved (
					    id INTEGER PRIMARY KEY AUTOINCREMENT, slot_key TEXT NOT NULL, kind INTEGER NOT NULL,
					    tag TEXT NOT NULL, payload BLOB, blob_sha256 TEXT, archived_at INTEGER NOT NULL
					)""");
		}
	}

	private static void seedRawSingleReplayRow(Path dbPath, String slotKey, String ruleId, ReplayData rd, int slotIndex) throws Exception {
		Files.createDirectories(dbPath.getParent());
		byte[] payload = gzipReplayJson(rd);
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
			ensureReplayDbSchema(conn);
			try (var ps = conn.prepareStatement("""
					INSERT OR REPLACE INTO replay_entry
					(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at, slot_index)
					VALUES ('SINGLE', ?, 0, ?, 0, 1, ?, ?, ?, ?)
					""")) {
				ps.setString(1, slotKey);
				ps.setString(2, ruleId);
				ps.setBytes(3, payload);
				ps.setString(4, sha256(payload));
				ps.setLong(5, System.currentTimeMillis());
				ps.setInt(6, slotIndex);
				ps.executeUpdate();
			}
		}
	}

	private static void seedRawCourseReplayRow(Path dbPath, String fullKey, String ruleId, ReplayData[] rd,
			String hashesJoined, int slotIndex) throws Exception {
		Files.createDirectories(dbPath.getParent());
		byte[] payload = gzipReplayJson(rd);
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
			ensureReplayDbSchema(conn);
			try (var ps = conn.prepareStatement("""
					INSERT OR REPLACE INTO replay_entry
					(entry_kind, slot_key, kind, rule_id, deleted, format, payload, blob_sha256, updated_at,
					 course_hashes, course_ln, course_lnmode, course_constraints, slot_index)
					VALUES ('COURSE', ?, 1, ?, 0, 1, ?, ?, ?, ?, 0, 0, '', ?)
					""")) {
				ps.setString(1, fullKey);
				ps.setString(2, ruleId);
				ps.setBytes(3, payload);
				ps.setString(4, sha256(payload));
				ps.setLong(5, System.currentTimeMillis());
				ps.setString(6, hashesJoined);
				ps.setInt(7, slotIndex);
				ps.executeUpdate();
			}
		}
	}

	private static void checkNoTmpFiles(Path dir) throws IOException {
		if (!Files.exists(dir)) return;
		try (var stream = Files.list(dir)) {
			List<Path> tmps = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
			check(tmps.isEmpty(), "Zero .tmp files may remain in " + dir + ": " + tmps);
		}
	}

	private static long countBackups(Path lr2Dir) throws IOException {
		if (!Files.exists(lr2Dir)) return 0;
		try (var stream = Files.list(lr2Dir)) {
			return stream.filter(p -> p.getFileName().toString().contains(".legacy-lr2-backup")).count();
		}
	}

	private static long keyCount(List<KeyPressCount> counts, int side, int offset) {
		return counts.stream().filter(c -> c.side() == side && c.offset() == offset)
				.mapToLong(KeyPressCount::count).sum();
	}

	private record ScoreDbSnapshot(int scoreRows, long playcount, long clear, long epg, long lpg, long egr, long lgr,
			long playtime, int keypressRows, long keypressSum) { }

	private static ScoreDbSnapshot snapshotScoreDb(Path dbPath) throws Exception {
		try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				var stmt = conn.createStatement()) {
			int scoreRows = 0;
			try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM score")) {
				if (rs.next()) scoreRows = rs.getInt(1);
			}
			long playcount = 0, clear = 0, epg = 0, lpg = 0, egr = 0, lgr = 0, playtime = 0;
			try (var rs = stmt.executeQuery("SELECT playcount, clear, epg, lpg, egr, lgr, playtime FROM player ORDER BY date DESC LIMIT 1")) {
				if (rs.next()) {
					playcount = rs.getLong(1);
					clear = rs.getLong(2);
					epg = rs.getLong(3);
					lpg = rs.getLong(4);
					egr = rs.getLong(5);
					lgr = rs.getLong(6);
					playtime = rs.getLong(7);
				}
			}
			int keypressRows = 0;
			long keypressSum = 0;
			try (var rs = stmt.executeQuery("SELECT COUNT(*), COALESCE(SUM(count), 0) FROM keypress")) {
				if (rs.next()) {
					keypressRows = rs.getInt(1);
					keypressSum = rs.getLong(2);
				}
			}
			return new ScoreDbSnapshot(scoreRows, playcount, clear, epg, lpg, egr, lgr, playtime, keypressRows, keypressSum);
		}
	}

	private static boolean reachedChangeState(Throwable failure) {
		for (Throwable t = failure; t != null; t = t.getCause()) {
			for (StackTraceElement frame : t.getStackTrace()) {
				if (frame.getClassName().equals(MainController.class.getName()) && frame.getMethodName().equals("changeState")) {
					return true;
				}
			}
		}
		return false;
	}

	private static String sha256(byte[] data) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
	}

	private static void closeTracked() {
		for (int i = OPEN.size() - 1; i >= 0; i--) {
			try { OPEN.get(i).close(); } catch (Exception ignored) { }
		}
		OPEN.clear();
	}

	private static void deleteTree(Path root) throws IOException {
		if (!Files.exists(root)) return;
		try (var stream = Files.walk(root)) {
			for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	private static TrackingMessageRenderer newTrackingRenderer() throws Exception {
		TrackingMessageRenderer r = allocate(TrackingMessageRenderer.class);
		set(r, TrackingMessageRenderer.class, "tracked", new ArrayList<TrackingMessage>());
		return r;
	}

	private static final class TrackingMessage extends MessageRenderer.Message {
		final String recordedText;
		boolean stopped;

		TrackingMessage(String text, long time, Color color, int type) {
			super(text, time, color, type);
			this.recordedText = text;
		}

		@Override
		public void stop() {
			this.stopped = true;
			super.stop();
		}
	}

	private static final class TrackingMessageRenderer extends MessageRenderer {
		List<TrackingMessage> tracked = new ArrayList<>();

		TrackingMessageRenderer() { super(null); }

		@Override
		public Message addMessage(String text, Color color, int type) {
			return addMessage(text, 24 * 60 * 60 * 1000, color, type);
		}

		@Override
		public Message addMessage(String text, int time, Color color, int type) {
			TrackingMessage msg = new TrackingMessage(text, time, color, type);
			tracked.add(msg);
			return msg;
		}

		void clear() { tracked.clear(); }

		List<String> texts() {
			return tracked.stream().map(m -> m.recordedText).toList();
		}

		int activeCount() {
			return (int) tracked.stream().filter(m -> !m.stopped).count();
		}

		List<String> activeTexts() {
			return tracked.stream().filter(m -> !m.stopped).map(m -> m.recordedText).toList();
		}
	}

	private static final class TestSelector extends MusicSelector {
		TestSelector() { super(null, false); }
	}

	private static final class NoOpBmsResource extends BMSResource {
		NoOpBmsResource() { super(null, null, null); }
		@Override public boolean setBMSFile(BMSModel model, bms.player.beatoraja.song.SongResource chartResource, Config config, BMSPlayerMode mode) { return true; }
		@Override public void setBanner(com.badlogic.gdx.graphics.Pixmap banner) { }
		@Override public void setStagefile(com.badlogic.gdx.graphics.Pixmap stagefile) { }
	}

	private static final class NoOpPreviewMusicProcessor extends PreviewMusicProcessor {
		NoOpPreviewMusicProcessor() { super(null, null); }
		@Override public void start(SongData song) { }
		@Override public void stop() { }
	}
}
