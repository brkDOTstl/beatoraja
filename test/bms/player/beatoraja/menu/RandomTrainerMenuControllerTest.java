package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.utils.Array;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.menu.InGameMenuController.RootAction;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.InGameMenuState.EscLayerResult;
import bms.player.beatoraja.menu.InGameMenuState.PrePlayNavAction;
import bms.player.beatoraja.menu.RandomTrainerMenuController.NavRow;
import bms.player.beatoraja.menu.RandomTrainerMenuController.RowId;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ArrangementMode;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ManualIrPolicy;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.PlayProvenance.Source;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.song.SongData;

/**
 * Headless regression suite for Phase 7B-2 ({@link RandomTrainerMenuController} &amp; unified ESC
 * menu integration, Track 3A):
 * <ol>
 *   <li>1P/2P independence, legacy migration, SP/DP cross-mode preservation ({@code cross-1}), &amp; resets</li>
 *   <li>Fixed lane click-to-swap, presets, scratch adaptation, stale-swap auto-clear, &amp; Recent-10 lock</li>
 *   <li>SP/DP song switch &amp; replay extraction safety (all D2 {@code #641 selected-1} cases)</li>
 *   <li>Constrained random controls, real-time feasibility, &amp; unsatisfiable edit rejection ({@code #642 unsat-1})</li>
 *   <li>Training isolation, live {@link PlayProvenance}, restricted course context, &amp; persistence/rollback</li>
 *   <li>Strict {@link PreviewGuard} isolation with zero memory/disk mutations</li>
 *   <li>Unified ESC menu integration, single-layer BACK peel, {@code MODAL} nav, &amp; {@code LIVE_PLAY_MENU} 0-LN-drop</li>
 *   <li>Phase 7F v2 Toolbox 5-button/{@code 鎖}/{@code 組+鎖}/{@code ⇄}, {@code #779} {@code previewProvenance},
 *       {@code #788} SP physical {@link PlaySide}, &amp; {@code #798} physical-order scratch flip/drag</li>
 * </ol>
 */
public final class RandomTrainerMenuControllerTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1SideIndependenceLegacyMigrationAndCrossModePreservation();
		testSection2FixedLaneClickToSwapPresetsScratchAdaptationAndRecent10();
		testSection3SpDpSongSwitchAndReplayExtractionSafety();
		testSection4ConstrainedRandomControlsAndUnsatisfiableRejection();
		testSection5TrainingIsolationProvenanceAndPersistenceRollback();
		testSection6PreviewGuardStrictIsolation();
		testSection7EscMenuIntegrationBackPeelModalNavAndLivePlayZeroLnDrop();
		testSection8Toolbox5ButtonProvenancePhysicalSideAndScratchFlipDrag();
		System.out.println("RandomTrainerMenuControllerTest PASSED (" + passedSections
				+ "/8 sections: 1P/2P independence & cross-1 preservation, click-to-swap/presets/scratch/recent-10, "
				+ "selected-1 replay extraction safety, unsat-1 constrained feasibility guard, "
				+ "training/provenance/persistence rollback, PreviewGuard strict isolation, "
				+ "ESC menu integration + MODAL nav + LIVE_PLAY_MENU 0-LN-drop, "
				+ "7F v2 Toolbox 5-button/#779 provenance/#788 physical PlaySide/#798 scratch flip+drag)");
	}

	// ============================================================================================
	// Section 1: 1P/2P Independence, Legacy Migration & Cross-Mode Preservation (cross-1)
	// ============================================================================================

	private static void testSection1SideIndependenceLegacyMigrationAndCrossModePreservation() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec1-");
		try (Fixture fx = new Fixture(tempDir, "Sec1User")) {
			RandomTrainerMenuController rt = fx.rt;

			// DP mode (BEAT_14K): 1P MANUAL_FIXED (2314567) and 2P CONSTRAINED_RANDOM (sameColor + lock slot 0)
			fx.selectSongMode(Mode.BEAT_14K, "dp-song-1");
			check(rt.isDoublePlayMode(), "BEAT_14K is DP mode");
			checkEq(0, rt.getActiveSide(), "initial active side is 1P (0)");
			check(rt.applyLaneDigits(0, "2314567"), "set 1P fixed 2314567");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(0), "1P is MANUAL_FIXED");

			rt.setActiveSide(1);
			checkEq(1, rt.getActiveSide(), "switched to 2P (1)");
			check(rt.setArrangementMode(1, ArrangementMode.CONSTRAINED_RANDOM), "set 2P CONSTRAINED_RANDOM");
			check(rt.setSameColor(1, true), "set 2P sameColor=true");
			check(rt.setLockedPosition(1, 0, 2), "lock 2P slot 0 -> lane 2 (same white color)");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(0), "1P remains MANUAL_FIXED");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0), "1P lanes untouched");
			checkEq(ArrangementMode.CONSTRAINED_RANDOM, rt.getArrangementMode(1), "2P is CONSTRAINED_RANDOM");
			check(fx.playerConfig.getRandomTrainer().isSameColor(1) && !fx.playerConfig.getRandomTrainer().isSameColor(0),
					"sameColor independent per side");

			// cross-1: DP saving 2P fixed 2314567 + locks -> switch to 7K SP -> toggle shared includeScratch ON ->
			// switch back to 14K DP (2P adapted cleanly to 8 lanes & locks preserved!) -> toggle OFF (2P restored to 2314567!)
			check(rt.applyLaneDigits(1, "2314567"), "save 2P fixed 2314567");
			check(rt.setLockedPosition(1, 0, 2), "save 2P lock slot 0 -> 2");
			// Select swap slot 2 on 2P in DP, then switch to 7K SP -> getSelectedSwapSlot() MUST auto-clear to -1!
			rt.setActiveSide(1);
			check(rt.clickLaneSlot(2), "select swap slot 2 on 2P in DP");
			checkEq(2, rt.getSelectedSwapSlot(), "swap slot 2 selected on 2P");

			fx.selectSongMode(Mode.BEAT_7K, "sp-song-1");
			check(!rt.isDoublePlayMode(), "BEAT_7K is SP mode");
			checkEq(0, rt.getActiveSide(), "SP clamps getActiveSide() == 0");
			checkEq(-1, rt.getSelectedSwapSlot(), "cross-1: switching DP 2P -> SP auto-clears selectedSwapSlot to -1");

			// Toggle shared includeScratch ON while viewing 7K SP
			check(rt.setIncludeScratch(true), "cross-1: toggle includeScratch ON in SP");
			// Return to 14K DP -> 2P MUST have been adapted to 8 lanes (scratch fixed at index 7) & lock preserved!
			fx.selectSongMode(Mode.BEAT_14K, "dp-song-1");
			checkEq(8, rt.getLaneCount(1), "14K DP + scratch has 8 lanes on 2P");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6, 7 }, fx.playerConfig.getRandomTrainer().getFixedLanes2P(),
					"cross-1: 2P fixedLanes adapted cleanly from 7 -> 8 lanes during SP scratch toggle");
			int[] locks2p8 = fx.playerConfig.getRandomTrainer().getLockedPositions2P();
			check(locks2p8 != null && locks2p8.length == 8 && locks2p8[0] == 2 && locks2p8[7] == -1,
					"cross-1: 2P lockedPositions adapted cleanly to 8 lanes with slot 0 lock preserved");

			// Toggle includeScratch OFF -> 2P cleanly restored to exact 2314567 & lock preserved!
			check(rt.setIncludeScratch(false), "cross-1: toggle includeScratch OFF");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, fx.playerConfig.getRandomTrainer().getFixedLanes2P(),
					"cross-1: 2P fixedLanes cleanly restored to 2314567");
			int[] locks2p7 = fx.playerConfig.getRandomTrainer().getLockedPositions2P();
			check(locks2p7 != null && locks2p7.length == 7 && locks2p7[0] == 2,
					"cross-1: 2P lockedPositions cleanly restored to 7 lanes with slot 0 lock preserved");

			// Legacy migration: profile with ONLY arrangementMode = MANUAL_FIXED (arrangementMode1P == null, 2P == null)
			RandomTrainerConfig legacy = fx.playerConfig.getRandomTrainer();
			legacy.setArrangementMode(ArrangementMode.MANUAL_FIXED);
			legacy.setArrangementMode1P(null);
			legacy.setArrangementMode2P(null);
			check(rt.setArrangementMode(0, ArrangementMode.OFF), "disable 1P on legacy config");
			checkEq(ArrangementMode.OFF, rt.getArrangementMode(0), "legacy migration: 1P is OFF");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(1),
					"legacy migration: changing 1P to OFF preserves 2P as MANUAL_FIXED");

			// Independent resets: resetSide(0), resetTraining(), resetAll() (preserving recentPatterns!)
			fx.playerConfig.getRandomTrainer().recordRecentPattern(0, new int[] { 6, 5, 4, 3, 2, 1, 0 });
			check(rt.applyLaneDigits(0, "7654321"), "set 1P lanes");
			check(rt.applyLaneDigits(1, "2314567"), "set 2P lanes");
			check(rt.setTrainingSpeedPercent(80), "set training speed 80%");
			check(rt.setTrainingJudgeRank(25), "set training judge 25");

			check(rt.resetSide(0), "resetSide(0)");
			checkEq(ArrangementMode.OFF, rt.getArrangementMode(0), "resetSide(0) turns 1P OFF");
			check(fx.playerConfig.getRandomTrainer().getFixedLanes1P() == null, "resetSide(0) clears 1P fixedLanes");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(1), "resetSide(0) preserves 2P");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, fx.playerConfig.getRandomTrainer().getFixedLanes2P(),
					"resetSide(0) preserves 2P lanes");
			checkEq(80, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(), "resetSide(0) preserves training speed");

			check(rt.resetTraining(), "resetTraining()");
			checkEq(100, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(), "resetTraining resets speed to 100");
			checkEq(-1, fx.playerConfig.getRandomTrainer().getTrainingJudgeRank(), "resetTraining resets judge to -1");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(1), "resetTraining preserves 2P arrangement");

			check(rt.resetAll(), "resetAll()");
			check(fx.playerConfig.getRandomTrainer().isDefaultInactive(), "resetAll returns isDefaultInactive() == true");
			checkEq(1, rt.getRecentPatterns(0).size(), "resetAll preserves recentPatterns history");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 2: Fixed Lane Click-to-Swap, Presets, Scratch Adaptation & Recent-10
	// ============================================================================================

	private static void testSection2FixedLaneClickToSwapPresetsScratchAdaptationAndRecent10() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec2-");
		try (Fixture fx = new Fixture(tempDir, "Sec2User")) {
			RandomTrainerMenuController rt = fx.rt;
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec2");

			// Click-to-swap: first click selects without writing disk; clicking same cancels; second click swaps & persists
			byte[] diskBeforeSelect = Files.readAllBytes(fx.playerConfigPath);
			check(rt.clickLaneSlot(0), "first click selects slot 0");
			checkEq(0, rt.getSelectedSwapSlot(), "selectedSwapSlot == 0");
			check(Arrays.equals(diskBeforeSelect, Files.readAllBytes(fx.playerConfigPath)),
					"first click does NOT write disk yet");

			check(rt.clickLaneSlot(0), "clicking same slot cancels selection");
			checkEq(-1, rt.getSelectedSwapSlot(), "selectedSwapSlot == -1 after cancel");

			check(rt.clickLaneSlot(0), "select slot 0");
			check(rt.clickLaneSlot(2), "click slot 2 swaps 0 <-> 2");
			checkEq(-1, rt.getSelectedSwapSlot(), "selection cleared after swap");
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(0), "swap activates MANUAL_FIXED");
			checkArrayEq(new int[] { 2, 1, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0), "lanes == 3214567");

			// Presets: IDENTITY, MIRROR, SHIFT_LEFT (+1), SHIFT_RIGHT (-1), deterministic RANDOM
			check(rt.applyIdentityPreset(0), "IDENTITY preset");
			checkArrayEq(new int[] { 0, 1, 2, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0), "IDENTITY == 1234567");
			check(rt.applyMirrorPreset(0), "MIRROR preset");
			checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rt.getEffectiveFixedLanes(0), "MIRROR == 7654321");
			check(rt.applyIdentityPreset(0), "back to IDENTITY");
			check(rt.applyShiftPreset(0, 1), "SHIFT_LEFT (+1)");
			checkArrayEq(new int[] { 1, 2, 3, 4, 5, 6, 0 }, rt.getEffectiveFixedLanes(0), "SHIFT_LEFT == 2345671");
			check(rt.applyShiftPreset(0, -1), "SHIFT_RIGHT (-1)");
			checkArrayEq(new int[] { 0, 1, 2, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0), "SHIFT_RIGHT restores 1234567");

			check(rt.applyRandomPreset(0), "deterministic RANDOM preset");
			int[] randPerm = rt.getEffectiveFixedLanes(0);
			check(FixedLaneShuffleModifier.isValidPermutation(randPerm, 7), "RANDOM preset is valid bijection");
			check(!Arrays.equals(new int[] { 0, 1, 2, 3, 4, 5, 6 }, randPerm), "RANDOM preset is non-identity");

			// applyLaneDigits rejects invalid/duplicate/wrong-length without overwriting previous valid lanes
			check(rt.applyLaneDigits(0, "2314567"), "apply valid 2314567");
			for (String bad : new String[] { "1123456", "123456", "12345678", "abcdefg", "" }) {
				check(!rt.applyLaneDigits(0, bad), "applyLaneDigits rejects '" + bad + "'");
				check(rt.isStatusError(), "invalid applyLaneDigits flags statusError");
				checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0),
						"invalid applyLaneDigits leaves previous 2314567 intact");
			}

			// Scratch adaptation: 7 -> 8 (scratch fixed in place) -> 7 exact restoration!
			check(rt.setIncludeScratch(true), "enable includeScratch");
			checkEq(8, rt.getLaneCount(0), "7K + scratch -> 8 lanes");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6, 7 }, fx.playerConfig.getRandomTrainer().getFixedLanes1P(),
					"includeScratch=true extends 7 -> 8 with scratch fixed at 7");
			check(rt.setIncludeScratch(false), "disable includeScratch");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, fx.playerConfig.getRandomTrainer().getFixedLanes1P(),
					"includeScratch=false strips back to exact original 7-lane perm");

			// When scratch WAS swapped with a key, disabling includeScratch clears mismatched lanes safely
			check(rt.setIncludeScratch(true), "re-enable includeScratch");
			check(rt.clickLaneSlot(0), "select slot 0");
			check(rt.clickLaneSlot(7), "swap slot 0 with scratch slot 7");
			checkEq(7, fx.playerConfig.getRandomTrainer().getFixedLanes1P()[0], "scratch moved to slot 0");
			check(rt.setIncludeScratch(false), "disable includeScratch after scratch swap");
			check(fx.playerConfig.getRandomTrainer().getFixedLanes1P() == null,
					"disabling includeScratch clears fixedLanes when scratch was swapped out of its slot");

			// Recent-10 lock: matching-length succeeds, length-mismatched rejected without overwriting!
			check(rt.applyLaneDigits(0, "2314567"), "set current 2314567");
			fx.playerConfig.getRandomTrainer().recordRecentPattern(0, new int[] { 0, 1, 2, 3, 4, 5, 6, 7 }); // 8-lane (mismatch!)
			fx.playerConfig.getRandomTrainer().recordRecentPattern(0, new int[] { 6, 5, 4, 3, 2, 1, 0 }); // 7-lane (match, idx 0)
			check(!rt.lockRecentPattern(0, 1), "length-mismatched 8-lane recent pattern rejected in 7K");
			check(rt.isStatusError(), "mismatched recent pattern flags statusError");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0),
					"mismatched recent pattern does NOT overwrite 2314567");
			check(rt.lockRecentPattern(0, 0), "matching 7-lane recent pattern locked cleanly");
			checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rt.getEffectiveFixedLanes(0),
					"locked matching recent pattern 7654321");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 3: SP/DP Song Switch & Replay Extraction Safety (D2 #641 selected-1)
	// ============================================================================================

	private static void testSection3SpDpSongSwitchAndReplayExtractionSafety() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec3-");
		try (Fixture fx = new Fixture(tempDir, "Sec3User")) {
			RandomTrainerMenuController rt = fx.rt;

			String shaSpNoReplay = "11".repeat(32);
			String shaSpSranOnly = "22".repeat(32);
			String shaDpValid = "33".repeat(32);

			// Seed saved replays via PlayDataAccessor:
			// 1) shaSpSranOnly has ONLY an S-RAN (randomoption=4) replay in slot 0
			ReplayData sranRd = makeSavedReplay(shaSpSranOnly, 0);
			sranRd.randomoption = 4; // S_RANDOM
			sranRd.randomoptionseed = 12345L;
			check(fx.pda.wrireReplayData(sranRd, makeLookupModel(shaSpSranOnly, Mode.BEAT_7K), 0, 0,
					SecondaryScoringRule.BEATORAJA), "write S-RAN replay for shaSpSranOnly");

			// 2) shaDpValid has fixedLanePattern 1P=4321567, 2P=7654321 in slot 0
			ReplayData dpRd = makeSavedReplay(shaDpValid, 0);
			dpRd.arrangementMode = "MANUAL_FIXED";
			dpRd.fixedLanePattern = new int[][] {
					{ 3, 2, 1, 0, 4, 5, 6 }, // 4321567
					{ 6, 5, 4, 3, 2, 1, 0 }  // 7654321
			};
			check(fx.pda.wrireReplayData(dpRd, makeLookupModel(shaDpValid, Mode.BEAT_14K), 0, 0,
					SecondaryScoringRule.BEATORAJA), "write DP fixed replay for shaDpValid");

			// Case A: MusicSelector on SP song with NO saved replay + non-null empty new ReplayData() shell in PlayerResource
			fx.selectSongMode(Mode.BEAT_7K, shaSpNoReplay);
			set(fx.resource, PlayerResource.class, "replay", new ReplayData()); // empty shell!
			check(rt.applyLaneDigits(0, "2314567"), "pre-set 2314567");
			byte[] diskBefore = Files.readAllBytes(fx.playerConfigPath);

			check(!rt.extractFromCurrentReplay(0),
					"selected-1A: SP song with no replay + empty ReplayData shell returns false");
			check(rt.isStatusError(), "selected-1A: sets statusError");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0),
					"selected-1A: leaves existing 2314567 untouched");
			check(Arrays.equals(diskBefore, Files.readAllBytes(fx.playerConfigPath)),
					"selected-1A: leaves disk bytes untouched");

			// Case B: MusicSelector on SP song with ONLY an S-RAN replay -> returns false, leaves 2314567 untouched
			fx.selectSongMode(Mode.BEAT_7K, shaSpSranOnly);
			check(!rt.extractFromCurrentReplay(0), "selected-1B: SP song with only S-RAN replay returns false");
			check(rt.isStatusError(), "selected-1B: sets statusError");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0),
					"selected-1B: leaves existing 2314567 untouched");

			// Case C: Switch MusicSelector to DP song while PlayerResource holds a STALE SP replay!
			ReplayData staleSpRd = makeSavedReplay("99".repeat(32), 0);
			staleSpRd.fixedLanePattern = new int[][] { { 0, 1, 2, 3, 4, 5, 6 } };
			set(fx.resource, PlayerResource.class, "replay", staleSpRd);
			fx.selectSongMode(Mode.BEAT_14K, shaDpValid);

			check(rt.extractFromCurrentReplay(0), "selected-1C: DP song extracts actual 1P replay (ignoring stale SP resource)");
			checkArrayEq(new int[] { 3, 2, 1, 0, 4, 5, 6 }, rt.getEffectiveFixedLanes(0), "selected-1C: DP 1P == 4321567");
			check(rt.extractFromCurrentReplay(1), "selected-1C: DP song extracts actual 2P replay");
			checkArrayEq(new int[] { 6, 5, 4, 3, 2, 1, 0 }, rt.getEffectiveFixedLanes(1), "selected-1C: DP 2P == 7654321");

			// Case D: Switch back to SP song with only S-RAN while PlayerResource holds STALE DP replay!
			set(fx.resource, PlayerResource.class, "replay", dpRd);
			fx.selectSongMode(Mode.BEAT_7K, shaSpSranOnly);
			check(rt.applyLaneDigits(0, "2314567"), "re-set 2314567");
			check(!rt.extractFromCurrentReplay(0),
					"selected-1D: SP S-RAN song with stale DP replay in resource returns false");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, rt.getEffectiveFixedLanes(0),
					"selected-1D: never imports stale DP 4321567");

			// Case E: Non-select (BMSPlayer / MusicResult) strict SHA attribution + result-ln2 (rd.mode == lnmode 0/1/2)!
			String shaPlay = "44".repeat(32);
			BMSModel playModel = new BMSModel() {
				@Override
				public boolean containsUndefinedLongNote() {
					return true;
				}
			};
			playModel.setSHA256(shaPlay);
			playModel.setMode(Mode.BEAT_7K);
			playModel.setAllTimeLine(new TimeLine[] { new TimeLine(0, 0, Mode.BEAT_7K.key) });
			set(fx.player, BMSPlayer.class, "model", playModel);
			set(fx.resource, PlayerResource.class, "model", playModel);
			SongData playSong = new SongData();
			playSong.setSha256(shaPlay);
			playSong.setMode(Mode.BEAT_7K.id);
			set(fx.resource, PlayerResource.class, "songdata", playSong);
			set(fx.main, MainController.class, "current", fx.result);

			// Empty shell rejected
			set(fx.resource, PlayerResource.class, "replay", new ReplayData());
			check(!rt.extractFromCurrentReplay(0), "selected-1E: Result rejects empty ReplayData shell");

			// Unattributed replay (rd.sha256 == null even with non-empty keylog & date > 0) rejected!
			ReplayData unattributed = makeSavedReplay(null, 0);
			unattributed.fixedLanePattern = new int[][] { { 6, 5, 4, 3, 2, 1, 0 } };
			set(fx.resource, PlayerResource.class, "replay", unattributed);
			check(!rt.extractFromCurrentReplay(0), "result-ln2: Result rejects unattributed rd.sha256==null replay");

			// Mismatched SHA rejected
			ReplayData wrongSha = makeSavedReplay("55".repeat(32), 0);
			wrongSha.fixedLanePattern = new int[][] { { 6, 5, 4, 3, 2, 1, 0 } };
			set(fx.resource, PlayerResource.class, "replay", wrongSha);
			check(!rt.extractFromCurrentReplay(0), "selected-1E: Result rejects mismatched chart SHA-256");

			// Mismatched LN mode on undefined-LN chart rejected!
			fx.playerConfig.setLnmode(1); // CN
			ReplayData wrongLnMode = makeSavedReplay(shaPlay, 2); // HCN != CN
			wrongLnMode.fixedLanePattern = new int[][] { { 6, 5, 4, 3, 2, 1, 0 } };
			set(fx.resource, PlayerResource.class, "replay", wrongLnMode);
			check(!rt.extractFromCurrentReplay(0), "result-ln2: Result rejects mismatched rd.mode on undefined-LN chart");

			// Same 7K chart + matching SHA with lnmode=0, 1, 2 all extract cleanly when rd.mode == player.getLnmode()!
			for (int lnmode : new int[] { 0, 1, 2 }) {
				fx.playerConfig.setLnmode(lnmode);
				ReplayData validPlayRd = makeSavedReplay(shaPlay, lnmode);
				int[] expectedPerm = lnmode == 0 ? new int[] { 5, 4, 3, 2, 1, 0, 6 }
						: (lnmode == 1 ? new int[] { 4, 3, 2, 1, 0, 5, 6 } : new int[] { 6, 5, 4, 3, 2, 1, 0 });
				validPlayRd.fixedLanePattern = new int[][] { expectedPerm };
				set(fx.resource, PlayerResource.class, "replay", validPlayRd);
				check(rt.extractFromCurrentReplay(0),
						"result-ln2: Result extracts matching SHA replay for lnmode=" + lnmode);
				checkArrayEq(expectedPerm, rt.getEffectiveFixedLanes(0),
						"result-ln2: extracted exact perm for lnmode=" + lnmode);
			}
			fx.playerConfig.setLnmode(0);

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 4: Constrained Random Controls & Unsatisfiable Rejection (D2 #642 unsat-1)
	// ============================================================================================

	private static void testSection4ConstrainedRandomControlsAndUnsatisfiableRejection() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec4-");
		try (Fixture fx = new Fixture(tempDir, "Sec4User")) {
			RandomTrainerMenuController rt = fx.rt;
			fx.selectSongMode(Mode.BEAT_14K, "dp-sec4");

			// Basic controls: CONSTRAINED_RANDOM, sameColor, cycleLockedPosition, duplicate/cross-color rejection, clearLocks, stepMaxOriginal
			check(rt.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM), "1P CONSTRAINED_RANDOM");
			check(rt.setSameColor(0, true), "1P sameColor=true");
			check(rt.cycleLockedPosition(0, 0), "cycleLockedPosition(0, 0) locks slot 0 to own lane 0");
			checkEq(0, rt.getEffectiveLockedPositions(0)[0], "slot 0 locked to 0");
			// Duplicate target rejected
			check(!rt.setLockedPosition(0, 2, 0), "duplicate target lock rejected");
			check(rt.isStatusError(), "duplicate target flags statusError");
			// (f) Cross-color lock while sameColor already ON rejected!
			check(!rt.setLockedPosition(0, 2, 1), "unsat-1(f): cross-color lock rejected while sameColor ON");
			check(rt.isStatusError(), "unsat-1(f): flags statusError");
			check(rt.clearLockedPositions(0), "clearLockedPositions(0)");
			check(rt.stepMaxOriginalPositions(1), "step maxOriginalPositions -1 -> 0");
			checkEq(0, fx.playerConfig.getRandomTrainer().getMaxOriginalPositions(), "maxOriginalPositions == 0");
			check(rt.stepMaxOriginalPositions(1), "step maxOriginalPositions 0 -> 1");
			checkEq(1, fx.playerConfig.getRandomTrainer().getMaxOriginalPositions(), "maxOriginalPositions == 1");
			check(rt.setMaxOriginalPositions(-1), "restore maxOriginalPositions=-1");
			check(rt.setSameColor(0, false), "restore sameColor=false");

			// Feasible constrained preview returns valid bijection
			check(rt.isConstrainedFeasible(0), "1P feasible");
			int[] preview = rt.previewConstrainedPermutation(0);
			check(preview != null && FixedLaneShuffleModifier.isValidPermutation(preview, 7),
					"previewConstrainedPermutation returns valid 7K bijection");

			// unsat-1(a): Lock self (slot 0 -> 0), then try setMaxOriginalPositions(0) -> MUST reject & rollback!
			check(rt.setLockedPosition(0, 0, 0), "lock 1P slot 0 -> 0");
			byte[] diskA = Files.readAllBytes(fx.playerConfigPath);
			check(!rt.setMaxOriginalPositions(0), "unsat-1(a): lock self then maxOrig=0 rejected");
			check(rt.isStatusError(), "unsat-1(a): statusError == true");
			checkEq(-1, fx.playerConfig.getRandomTrainer().getMaxOriginalPositions(), "unsat-1(a): memory rolled back");
			check(Arrays.equals(diskA, Files.readAllBytes(fx.playerConfigPath)), "unsat-1(a): disk untouched");
			check(rt.isConstrainedFeasible(0), "unsat-1(a): 1P remains feasible");

			// unsat-1(b): Clear locks, set maxOrig=0, then try locking self (slot 0 -> 0) -> MUST reject!
			check(rt.clearLockedPositions(0), "clear locks");
			check(rt.setMaxOriginalPositions(0), "set maxOrig=0");
			byte[] diskB = Files.readAllBytes(fx.playerConfigPath);
			check(!rt.setLockedPosition(0, 0, 0), "unsat-1(b): maxOrig=0 then lock self rejected");
			check(rt.isStatusError(), "unsat-1(b): statusError == true");
			checkEq(-1, rt.getEffectiveLockedPositions(0)[0], "unsat-1(b): memory rolled back");
			check(Arrays.equals(diskB, Files.readAllBytes(fx.playerConfigPath)), "unsat-1(b): disk untouched");

			// unsat-1(c): Disable maxOrig, set cross-color lock (slot 0 [white] -> lane 1 [blue]), then try setSameColor(0, true) -> MUST reject!
			check(rt.setMaxOriginalPositions(-1), "clear maxOrig");
			check(rt.setLockedPosition(0, 0, 1), "set cross-color lock while sameColor OFF");
			byte[] diskC = Files.readAllBytes(fx.playerConfigPath);
			check(!rt.setSameColor(0, true), "unsat-1(c): cross-color lock then sameColor=true rejected");
			check(rt.isStatusError(), "unsat-1(c): statusError == true");
			check(!fx.playerConfig.getRandomTrainer().isSameColor(0), "unsat-1(c): sameColor rolled back to false");
			check(Arrays.equals(diskC, Files.readAllBytes(fx.playerConfigPath)), "unsat-1(c): disk untouched");

			// unsat-1(d): Only 2P has CONSTRAINED_RANDOM + locked self (slot 0 -> 0); from 1P (OFF), try shared maxOrig=0 -> MUST reject!
			check(rt.resetSide(0), "reset 1P to OFF");
			check(rt.setArrangementMode(1, ArrangementMode.CONSTRAINED_RANDOM), "2P CONSTRAINED_RANDOM");
			check(rt.setLockedPosition(1, 0, 0), "2P lock slot 0 -> 0");
			rt.setActiveSide(0);
			byte[] diskD = Files.readAllBytes(fx.playerConfigPath);
			check(!rt.setMaxOriginalPositions(0), "unsat-1(d): 2P self-lock rejects shared maxOrig=0 from 1P");
			check(rt.isStatusError(), "unsat-1(d): statusError == true");
			checkEq(-1, fx.playerConfig.getRandomTrainer().getMaxOriginalPositions(), "unsat-1(d): maxOrig rolled back");
			check(Arrays.equals(diskD, Files.readAllBytes(fx.playerConfigPath)), "unsat-1(d): disk untouched");
			check(rt.isConstrainedFeasible(0) && rt.isConstrainedFeasible(1), "unsat-1(d): both sides remain feasible");

			// unsat-1(e): 1P CONSTRAINED_RANDOM + sameColor=true + maxOrig=0 -> try includeScratch=true (singleton scratch forced fixed point!) -> MUST reject!
			check(rt.resetSide(1), "reset 2P");
			check(rt.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM), "1P CONSTRAINED_RANDOM");
			check(rt.setSameColor(0, true), "1P sameColor=true");
			check(rt.setMaxOriginalPositions(0), "1P maxOrig=0 (feasible without scratch)");
			check(rt.isConstrainedFeasible(0), "1P sameColor+maxOrig=0 feasible without scratch");
			byte[] diskE = Files.readAllBytes(fx.playerConfigPath);
			check(!rt.setIncludeScratch(true), "unsat-1(e): sameColor+maxOrig=0 then includeScratch=true rejected");
			check(rt.isStatusError(), "unsat-1(e): statusError == true");
			check(!fx.playerConfig.getRandomTrainer().isIncludeScratch(), "unsat-1(e): includeScratch rolled back");
			check(Arrays.equals(diskE, Files.readAllBytes(fx.playerConfigPath)), "unsat-1(e): disk untouched");

			// Recovery from pre-existing hand-edited infeasible config MUST be allowed!
			RandomTrainerConfig handEdited = fx.playerConfig.getRandomTrainer();
			handEdited.setArrangementMode1P(ArrangementMode.CONSTRAINED_RANDOM);
			handEdited.setLockedPositions1P(new int[] { 0, -1, -1, -1, -1, -1, -1 });
			handEdited.setMaxOriginalPositions(0);
			check(!rt.isConstrainedFeasible(0), "hand-edited pre-existing config is infeasible");
			check(rt.clearLockedPositions(0), "recovery: clearing locks on pre-existing infeasible config succeeds");
			check(rt.isConstrainedFeasible(0), "recovery: feasible again after clearing locks");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 5: Training Isolation, Live PlayProvenance & Persistence / Rollback
	// ============================================================================================

	private static void testSection5TrainingIsolationProvenanceAndPersistenceRollback() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec5-");
		try (Fixture fx = new Fixture(tempDir, "Sec5User")) {
			RandomTrainerMenuController rt = fx.rt;
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec5");
			byte[] sysBefore = Files.readAllBytes(fx.sysConfigPath);

			// Default provenance is STANDARD
			PlayProvenance pDef = rt.previewProvenance();
			checkEq(Source.STANDARD, pDef.source(), "default provenance STANDARD");
			check(pDef.localScoreEligible() && pDef.autoReplayEligible() && pDef.irUploadEligible(), "default all eligible");

			// Training speed (+/-5% within 50..200%) activates TRAINING provenance
			check(rt.stepTrainingSpeed(-1), "step speed 100 -> 95%");
			checkEq(95, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(), "speed == 95%");
			PlayProvenance pSpeed = rt.previewProvenance();
			checkEq(Source.TRAINING, pSpeed.source(), "95% speed -> TRAINING");
			check(!pSpeed.localScoreEligible() && !pSpeed.autoReplayEligible() && !pSpeed.irUploadEligible(),
					"95% speed disables local, autoReplay, IR");
			check(rt.setTrainingSpeedPercent(100), "restore speed 100%");

			// Training judge presets (-1, 25, 50, 75, 100, 125) activate TRAINING provenance
			check(rt.stepTrainingJudgeRank(1), "step judge -1 -> 25");
			checkEq(25, fx.playerConfig.getRandomTrainer().getTrainingJudgeRank(), "judge == 25");
			checkEq("VERY HARD (25)", RandomTrainerMenuController.formatJudgeRank(25), "formatJudgeRank(25)");
			PlayProvenance pJudge = rt.previewProvenance();
			checkEq(Source.TRAINING, pJudge.source(), "judge=25 -> TRAINING");
			check(!pJudge.localScoreEligible() && !pJudge.autoReplayEligible() && !pJudge.irUploadEligible(),
					"judge=25 disables local, autoReplay, IR");
			check(rt.setTrainingJudgeRank(-1), "restore judge -1");

			// MANUAL_FIXED / CONSTRAINED_RANDOM default ALLOW_IR + independent IR/training toggles
			check(rt.applyMirrorPreset(0), "set 1P MANUAL_FIXED mirror");
			PlayProvenance pManAllow = rt.previewProvenance();
			checkEq(Source.MANUAL_FIXED, pManAllow.source(), "MANUAL_FIXED provenance");
			check(pManAllow.localScoreEligible() && pManAllow.irUploadEligible(), "MANUAL_FIXED default ALLOW_IR");

			check(rt.toggleManualIrPolicy(), "toggle manualIrPolicy -> BLOCK_IR");
			check(!rt.previewProvenance().irUploadEligible(), "manualIrPolicy=BLOCK_IR blocks IR");
			check(rt.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM), "switch to CONSTRAINED_RANDOM");
			check(rt.previewProvenance().irUploadEligible(),
					"constrainedIrPolicy stays ALLOW_IR independently of manualIrPolicy");
			check(rt.toggleConstrainedIrPolicy(), "toggle constrainedIrPolicy -> BLOCK_IR");
			check(!rt.previewProvenance().irUploadEligible(), "constrainedIrPolicy=BLOCK_IR blocks IR");
			check(rt.toggleConstrainedAsTraining(), "toggle constrainedAsTraining -> true");
			PlayProvenance pConTrain = rt.previewProvenance();
			checkEq(Source.TRAINING, pConTrain.source(), "constrainedAsTraining -> TRAINING");
			check(!pConTrain.localScoreEligible() && !pConTrain.autoReplayEligible() && !pConTrain.irUploadEligible(),
					"constrainedAsTraining disables all 3 gates");

			// isRestrictedCourseContext + banner-1: CLASS/MIRROR Dan suppresses arrangements in previewProvenance()
			// while still honoring training speed/judge, and resetTraining() clears constrainedAsTraining too!
			check(!rt.isRestrictedCourseContext(), "normal song is not restricted course");
			CourseData classCd = new CourseData();
			classCd.setName("TestDanClass");
			classCd.setConstraint(new CourseDataConstraint[] { CourseDataConstraint.CLASS });
			fx.selectBar(new GradeBar(classCd));
			check(rt.isRestrictedCourseContext(), "CLASS GradeBar detected as restricted course context");
			checkEq(Source.STANDARD, rt.previewProvenance().source(),
					"banner-1: CLASS GradeBar suppresses CONSTRAINED_RANDOM (+constrainedAsTraining) -> STANDARD");
			check(rt.setTrainingSpeedPercent(85), "set 85% speed inside CLASS GradeBar");
			checkEq(Source.TRAINING, rt.previewProvenance().source(),
					"banner-1: training speed still reports TRAINING inside CLASS GradeBar");
			check(rt.setTrainingSpeedPercent(100), "restore speed 100%");

			CourseData freeCd = new CourseData();
			freeCd.setName("TestFreeCourse");
			freeCd.setConstraint(new CourseDataConstraint[] { CourseDataConstraint.NO_SPEED });
			fx.selectBar(new GradeBar(freeCd));
			check(!rt.isRestrictedCourseContext(), "unrestricted course GradeBar is NOT restricted context");

			set(fx.resource, PlayerResource.class, "coursedata", classCd);
			check(rt.isRestrictedCourseContext(), "resource CourseData CLASS detected as restricted course context");
			set(fx.resource, PlayerResource.class, "coursedata", null);
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec5");

			// Byte-for-byte config_sys.json immutability + PlayerConfig JSON reload roundtrip!
			check(Arrays.equals(sysBefore, Files.readAllBytes(fx.sysConfigPath)),
					"config_sys.json is 100% byte-for-byte immutable across all RandomTrainer edits");
			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(
					fx.playersDir.toString(), fx.playerId, ControllerBackend.JINPUT);
			check(reloaded != null, "PlayerConfig reloads cleanly from disk");
			RandomTrainerConfig rtDisk = reloaded.getRandomTrainer();
			checkEq(ArrangementMode.CONSTRAINED_RANDOM, rtDisk.getArrangementMode(0), "disk 1P mode preserved");
			checkEq(ManualIrPolicy.BLOCK_IR, rtDisk.getEffectiveManualIrPolicy(), "disk manualIrPolicy preserved");
			checkEq(ManualIrPolicy.BLOCK_IR, rtDisk.getEffectiveConstrainedIrPolicy(), "disk constrainedIrPolicy preserved");
			check(rtDisk.isConstrainedTreatedAsTraining(), "disk constrainedAsTraining preserved");

			// banner-1: resetTraining() clears constrainedAsTraining too while preserving 1P CONSTRAINED_RANDOM!
			check(rt.resetTraining(), "banner-1: resetTraining() clears constrainedAsTraining");
			check(!fx.playerConfig.getRandomTrainer().isConstrainedTreatedAsTraining(),
					"banner-1: constrainedAsTraining cleared to false");
			checkEq(ArrangementMode.CONSTRAINED_RANDOM, rt.getArrangementMode(0),
					"banner-1: resetTraining() preserves 1P arrangement");
			check(rt.previewProvenance().localScoreEligible(),
					"banner-1: localScoreEligible restored after resetTraining()");

			// Simulated unwritable player path -> mutateAndPersist returns false, sets statusError, rolls back in-memory state!
			Path blocker = tempDir.resolve("file-blocker");
			Files.writeString(blocker, "not-a-directory", StandardCharsets.UTF_8);
			fx.config.setPlayerpath(blocker.toString());
			int speedBefore = fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent();
			check(!rt.setTrainingSpeedPercent(65), "unwritable playerpath fails persistence");
			check(rt.isStatusError(), "persistence failure sets statusError");
			checkEq(speedBefore, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(),
					"persistence failure rolls back in-memory RandomTrainerConfig completely");
			fx.config.setPlayerpath(fx.playersDir.toString());

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 6: Strict PreviewGuard Isolation
	// ============================================================================================

	private static void testSection6PreviewGuardStrictIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec6-");
		try (Fixture fx = new Fixture(tempDir, "Sec6User")) {
			RandomTrainerMenuController rt = fx.rt;
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec6");

			// Pre-configure known state before entering preview
			check(rt.applyLaneDigits(0, "2314567"), "pre-set 2314567 before preview");
			byte[] diskBefore = Files.readAllBytes(fx.playerConfigPath);
			byte[] sysBefore = Files.readAllBytes(fx.sysConfigPath);

			PreviewSandbox sandbox = new PreviewSandbox();
			PreviewGuard.run(sandbox, () -> {
				check(!rt.setArrangementMode(0, ArrangementMode.OFF), "preview blocks setArrangementMode");
				check(rt.isStatusError(), "preview sets statusError");
				check(!rt.clickLaneSlot(0), "preview blocks clickLaneSlot");
				checkEq(-1, rt.getSelectedSwapSlot(), "preview never leaves selectedSwapSlot armed");
				check(!rt.applyMirrorPreset(0), "preview blocks applyMirrorPreset");
				check(!rt.applyShiftPreset(0, 1), "preview blocks applyShiftPreset");
				check(!rt.applyRandomPreset(0), "preview blocks applyRandomPreset");
				check(!rt.setIncludeScratch(true), "preview blocks setIncludeScratch");
				check(!rt.setSameColor(0, true), "preview blocks setSameColor");
				check(!rt.setLockedPosition(0, 0, 0), "preview blocks setLockedPosition");
				check(!rt.setMaxOriginalPositions(0), "preview blocks setMaxOriginalPositions");
				check(!rt.setTrainingSpeedPercent(70), "preview blocks setTrainingSpeedPercent");
				check(!rt.setTrainingJudgeRank(25), "preview blocks setTrainingJudgeRank");
				check(!rt.toggleManualIrPolicy(), "preview blocks toggleManualIrPolicy");
				check(!rt.toggleConstrainedIrPolicy(), "preview blocks toggleConstrainedIrPolicy");
				check(!rt.toggleConstrainedAsTraining(), "preview blocks toggleConstrainedAsTraining");
				check(!rt.resetSide(0), "preview blocks resetSide");
				check(!rt.resetAll(), "preview blocks resetAll");
			});

			check(sandbox.blockedCount(null) >= 15, "PreviewSandbox recorded blocked random trainer actions");
			RandomTrainerConfig after = fx.playerConfig.getRandomTrainer();
			checkEq(ArrangementMode.MANUAL_FIXED, after.getArrangementMode(0), "preview left arrangementMode untouched");
			checkArrayEq(new int[] { 1, 2, 0, 3, 4, 5, 6 }, after.getFixedLanes1P(), "preview left fixedLanes1P untouched");
			check(!after.isIncludeScratch(), "preview left includeScratch untouched");
			checkEq(100, after.getTrainingSpeedPercent(), "preview left speed untouched");
			checkEq(-1, after.getTrainingJudgeRank(), "preview left judge untouched");
			checkEq(ManualIrPolicy.ALLOW_IR, after.getEffectiveManualIrPolicy(), "preview left manualIrPolicy untouched");
			check(Arrays.equals(diskBefore, Files.readAllBytes(fx.playerConfigPath)),
					"preview wrote ZERO bytes to config_player.json");
			check(Arrays.equals(sysBefore, Files.readAllBytes(fx.sysConfigPath)),
					"preview wrote ZERO bytes to config_sys.json");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 7: Unified ESC Menu Integration, Back Peel, MODAL Nav & LIVE_PLAY_MENU Zero LN Drop
	// ============================================================================================

	private static void testSection7EscMenuIntegrationBackPeelModalNavAndLivePlayZeroLnDrop() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7b2-sec7-");
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try (Fixture fx = new Fixture(tempDir, "Sec7User")) {
			InGameMenuController menu = fx.menuController;
			RandomTrainerMenuController rt = menu.getRandomTrainerMenuController();

			// A. RootActionId.RANDOM_TRAINER present & enabled across MusicSelector, BMSPlayer, MusicResult
			set(fx.main, MainController.class, "current", fx.selector);
			RootAction raSel = findRootAction(menu.getRootActions(), RootActionId.RANDOM_TRAINER);
			check(raSel != null && raSel.enabled(), "MusicSelector exposes enabled RootActionId.RANDOM_TRAINER");

			set(fx.main, MainController.class, "current", fx.result);
			RootAction raRes = findRootAction(menu.getRootActions(), RootActionId.RANDOM_TRAINER);
			check(raRes != null && raRes.enabled(), "MusicResult exposes enabled RootActionId.RANDOM_TRAINER");

			set(fx.main, MainController.class, "current", fx.player);
			RootAction raPlay = findRootAction(menu.getRootActions(), RootActionId.RANDOM_TRAINER);
			check(raPlay != null && raPlay.enabled(), "BMSPlayer exposes enabled RootActionId.RANDOM_TRAINER");

			// B. Single-layer handleBackAction() peel + MODAL navigation in MusicSelector
			set(fx.main, MainController.class, "current", fx.selector);
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec7");
			fx.menuState.openModal(false);
			check(menu.executeRootAction(RootActionId.RANDOM_TRAINER), "open View.RANDOM_TRAINER");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "current view is RANDOM_TRAINER");
			checkEq(InGameMenuState.SUBLAYER_RANDOM_TRAINER, fx.menuState.getTopSubLayer(),
					"top sublayer is random-trainer");

			// Peel swap selection first -> stays in RANDOM_TRAINER!
			check(rt.clickLaneSlot(1), "select swap slot 1");
			checkEq(1, rt.getSelectedSwapSlot(), "swap slot 1 active");
			EscLayerResult peelSwap = menu.handleBackAction();
			checkEq(EscLayerResult.NONE, peelSwap, "Back #1 cancels swap selection without popping sublayer");
			checkEq(-1, rt.getSelectedSwapSlot(), "swap slot cleared");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "still in View.RANDOM_TRAINER after swap peel");

			// Peel adjustMode before leaving view
			set(menu, InGameMenuController.class, "adjustMode", true);
			EscLayerResult peelAdj = menu.handleBackAction();
			checkEq(EscLayerResult.NONE, peelAdj, "Back peels adjustMode first without popping sublayer");
			check(!menu.isAdjustMode(), "adjustMode cleared");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "still in RANDOM_TRAINER after adjustMode peel");

			// MODAL UP/DOWN/LEFT/RIGHT/CONFIRM drives getNavRows() cleanly
			List<NavRow> rows = rt.getNavRows();
			int modeIdx = findNavRowIndex(rows, RowId.ARRANGEMENT_MODE);
			int speedIdx = findNavRowIndex(rows, RowId.TRAINING_SPEED);
			check(modeIdx >= 0 && speedIdx > modeIdx, "NavRows include ARRANGEMENT_MODE and TRAINING_SPEED");
			while (menu.getFocusedIndex() != modeIdx) {
				menu.handleNavAction(PrePlayNavAction.DOWN);
			}
			checkEq(ArrangementMode.OFF, rt.getArrangementMode(0), "before RIGHT, mode is OFF");
			menu.handleNavAction(PrePlayNavAction.RIGHT);
			checkEq(ArrangementMode.MANUAL_FIXED, rt.getArrangementMode(0), "RIGHT steps ARRANGEMENT_MODE -> MANUAL_FIXED");
			while (menu.getFocusedIndex() != speedIdx) {
				menu.handleNavAction(PrePlayNavAction.DOWN);
			}
			menu.handleNavAction(PrePlayNavAction.LEFT);
			checkEq(95, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(), "LEFT steps TRAINING_SPEED -> 95%");
			menu.handleNavAction(PrePlayNavAction.RIGHT);
			checkEq(100, fx.playerConfig.getRandomTrainer().getTrainingSpeedPercent(), "RIGHT restores TRAINING_SPEED -> 100%");

			// consumeDirty() forwarding
			menu.consumeDirty();
			check(!menu.consumeDirty(), "dirty cleared");
			rt.markDirty();
			check(menu.consumeDirty(), "InGameMenuController.consumeDirty() forwards RandomTrainerMenuController dirty");

			// Next Back pops RANDOM_TRAINER -> ROOT; next Back closes menu
			checkEq(EscLayerResult.POPPED_MENU_SUBLAYER, menu.handleBackAction(), "Back pops RANDOM_TRAINER -> ROOT");
			checkEq(View.ROOT, menu.getCurrentView(), "returned to ROOT");
			checkEq(EscLayerResult.CLOSED_MENU, menu.handleBackAction(), "Back at ROOT closes menu");
			check(!fx.menuState.isOpen(), "menu closed");

			// B2. #514/#515: 14K selected song -> opening ESC immediately sets menu.getActiveMode() == BEAT_14K at View.ROOT;
			//     AND physical MainController.toggleInGameMenu() peels swap selection before popping RANDOM_TRAINER -> ROOT -> close,
			//     while IME/textInputActive retains strict higher priority!
			fx.selectSongMode(Mode.BEAT_14K, "dp-esc-14k");
			fx.main.toggleInGameMenu();
			check(fx.menuState.isOpen() && menu.getCurrentView() == View.ROOT, "toggleInGameMenu opens modal ROOT");
			checkEq(Mode.BEAT_14K, menu.getActiveMode(),
					"#514: opening ESC on 14K selected song sets menu.getActiveMode() == BEAT_14K right at View.ROOT");

			check(menu.executeRootAction(RootActionId.RANDOM_TRAINER), "enter RANDOM_TRAINER on 14K");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "view == RANDOM_TRAINER");
			checkEq(2, fx.menuState.getLayerDepth(), "layer depth == 2");
			check(rt.clickLaneSlot(0), "arm lane swap slot 0");
			checkEq(0, rt.getSelectedSwapSlot(), "selectedSwapSlot == 0");

			// IME / textInputActive retains strict priority over swap cancel!
			fx.menuState.setTextInputActive(true);
			fx.main.toggleInGameMenu();
			checkEq(0, rt.getSelectedSwapSlot(),
					"#514: textInputActive=true takes strict priority (leaves selectedSwapSlot==0 untouched)");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "remains in RANDOM_TRAINER while textInputActive");
			fx.menuState.setTextInputActive(false);

			// Physical ESC #1 cancels swap selection and STAYS in View.RANDOM_TRAINER at layer depth 2!
			fx.main.toggleInGameMenu();
			checkEq(-1, rt.getSelectedSwapSlot(), "#514: physical ESC #1 cancels swap selection");
			checkEq(MenuI18n.t("rt.status.swapCancelled"), rt.getStatusMessage(),
					"#656: physical ESC swap cancel updates status message (no stale selected-slot hint)");
			check(!rt.isStatusError(), "#656: swap cancel status is non-error");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "#514: stays in View.RANDOM_TRAINER");
			checkEq(2, fx.menuState.getLayerDepth(), "#514: remains at layer depth 2");

			// Physical ESC #2 pops RANDOM_TRAINER -> ROOT; ESC #3 closes menu!
			fx.main.toggleInGameMenu();
			checkEq(View.ROOT, menu.getCurrentView(), "#514: physical ESC #2 pops to View.ROOT");
			check(fx.menuState.isOpen(), "#514: menu still open at ROOT");
			fx.main.toggleInGameMenu();
			check(!fx.menuState.isOpen(), "#514: physical ESC #3 closes menu");
			fx.selectSongMode(Mode.BEAT_7K, "sp-sec7");

			// B3. #660 lifecycle-1: null-model BMSPlayer (with resource != null AND resource == null) never throws NPE,
			//     and live BMSPlayer BEAT_14K model takes priority over stale BEAT_7K resource!
			BMSPlayer nullModelPlayer = allocate(BMSPlayer.class);
			set(nullModelPlayer, MainState.class, "main", fx.main);
			set(nullModelPlayer, BMSPlayer.class, "model", null);
			set(fx.main, MainController.class, "current", nullModelPlayer);
			check(!menu.getRootActions().isEmpty(), "lifecycle-1: getRootActions() safe with null-model BMSPlayer (resource!=null)");
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			check(menu.getActiveMode() != null && rt.getActiveMode() != null,
					"lifecycle-1: getActiveMode() safe with null-model BMSPlayer (resource!=null)");

			set(fx.main, MainController.class, "resource", null);
			try {
				check(!menu.getRootActions().isEmpty(), "lifecycle-1: getRootActions() safe with null-model BMSPlayer & resource==null");
				menu.onMenuModeChanged(MenuInputMode.MODAL);
				check(menu.getActiveMode() != null && rt.getActiveMode() != null,
						"lifecycle-1: getActiveMode() safe with null-model BMSPlayer & resource==null");
			} finally {
				set(fx.main, MainController.class, "resource", fx.resource);
			}
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			BMSModel dpLiveModel = makeLookupModel("dp-live".repeat(8) + "00000000", Mode.BEAT_14K);
			BMSModel spStaleModel = makeLookupModel("sp-stle".repeat(8) + "00000000", Mode.BEAT_7K);
			set(fx.resource, PlayerResource.class, "model", spStaleModel);
			set(nullModelPlayer, BMSPlayer.class, "model", dpLiveModel);
			checkEq(Mode.BEAT_14K, rt.getActiveMode(),
					"lifecycle-1: RandomTrainerMenuController.getActiveMode() prioritizes live BMSPlayer 14K over stale 7K resource");
			checkEq(Mode.BEAT_14K, menu.getActiveMode(),
					"lifecycle-1: InGameMenuController.getActiveMode() prioritizes live BMSPlayer 14K over stale 7K resource");

			// C. LIVE_PLAY_MENU during active BMSPlayer play: 0 setOverlayInput(true), 0 setTextInputActive(true),
			//    0 LN drop, and running BMSPlayer activeTrainingSpeedPercent / activeTrainingJudgeRank NEVER mutated!
			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(fx.player, BMSPlayer.class, "activeTrainingSpeedPercent", 100);
			set(fx.player, BMSPlayer.class, "activeTrainingJudgeRank", -1);

			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			PlayModeConfig.KeyboardConfig kb = fx.playerConfig.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT
			});
			kb.setStart(Keys.Q);
			kb.setSelect(Keys.W);

			realInput = KeyboardQueueTestSupport.input(fx.config, fx.playerConfig, new Array<>());
			realInput.setKeyboardConfig(kb);
			realInput.resetAllKeyState();
			realInput.beginInputJudge(null, null, null, false);
			set(fx.main, MainController.class, "input", realInput);

			final BMSPlayerInputProcessor inputRef = realInput;
			AtomicInteger overlayInputTrueCalls = new AtomicInteger(0);
			fx.menuState.setModeChangeListener(mode -> {
				if (mode == MenuInputMode.MODAL) {
					overlayInputTrueCalls.incrementAndGet();
					inputRef.setOverlayInput(true);
				} else {
					inputRef.setOverlayInput(false);
				}
				inputRef.setLiveMenuInput(mode == MenuInputMode.LIVE_PLAY_MENU);
				menu.onMenuModeChanged(mode);
			});

			// Hold lane 0 LN BEFORE opening LIVE_PLAY_MENU
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long boundaryBefore = getInputBoundaryGeneration(realInput);
			check(realInput.getKeyState(0), "LN key 0 held before opening LIVE_PLAY_MENU");

			fx.menuState.openLivePlayMenu(false);
			checkEq(MenuInputMode.LIVE_PLAY_MENU, fx.menuState.getInputMode(), "opened LIVE_PLAY_MENU");
			check(menu.executeRootAction(RootActionId.RANDOM_TRAINER), "open RANDOM_TRAINER in LIVE_PLAY_MENU");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "view == RANDOM_TRAINER in LIVE_PLAY_MENU");

			// Mutate lanes, speed, and judge during active play
			check(rt.applyMirrorPreset(0), "edit mirror preset during LIVE_PLAY_MENU");
			check(rt.setTrainingSpeedPercent(75), "edit training speed 75% during LIVE_PLAY_MENU");
			check(rt.setTrainingJudgeRank(25), "edit training judge 25 during LIVE_PLAY_MENU");

			// Verify 0 setOverlayInput(true), 0 boundary invalidations, 0 LN drops, and running BMSPlayer untouched!
			checkEq(0, overlayInputTrueCalls.get(), "0 setOverlayInput(true) calls in LIVE_PLAY_MENU");
			checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 input boundary invalidations");
			check(realInput.getKeyState(0), "LN key 0 NEVER dropped while editing RANDOM_TRAINER");
			checkEq(100, getIntField(fx.player, BMSPlayer.class, "activeTrainingSpeedPercent"),
					"running BMSPlayer activeTrainingSpeedPercent NOT mutated mid-play");
			checkEq(-1, getIntField(fx.player, BMSPlayer.class, "activeTrainingJudgeRank"),
					"running BMSPlayer activeTrainingJudgeRank NOT mutated mid-play");

			// Close cleanly via 2x Back -> still 0 LN drops
			checkEq(EscLayerResult.POPPED_MENU_SUBLAYER, menu.handleBackAction(), "Back #1 pops RANDOM_TRAINER");
			checkEq(EscLayerResult.CLOSED_MENU, menu.handleBackAction(), "Back #2 closes LIVE_PLAY_MENU");
			checkEq(0, overlayInputTrueCalls.get(), "0 setOverlayInput(true) across entire LIVE_PLAY_MENU lifecycle");
			check(realInput.getKeyState(0), "LN key 0 STILL held continuously after closing menu");

			passedSections++;
		} finally {
			if (realInput != null) {
				realInput.dispose();
			}
			Gdx.input = previousGdxInput;
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 8: Phase 7F v2 Toolbox 5-Button, #779 previewProvenance, #788 Physical PlaySide, #798 Scratch Flip/Drag
	// ============================================================================================

	private static void testSection8Toolbox5ButtonProvenancePhysicalSideAndScratchFlipDrag() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-rt-sec8-");
		try (Fixture fx = new Fixture(tempDir, "Sec8User")) {
			RandomTrainerMenuController rt = fx.rt;
			RandomTrainerConfig rtc = fx.playerConfig.getRandomTrainer();

			// 8A. Toolbox 5-button + 鎖 + 組+鎖 + ⇄ (3617425)
			fx.selectSongMode(Mode.BEAT_7K, "tb-7k");
			check(rt.applyLaneDigits(0, "3617425"), "seed 3617425");
			check(rt.dragMoveLaneSlot(0, 0, 3), "drag 0->3 on 3617425");
			checkEq("6173425", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"3617425 drag 0->3 => 6173425");

			// Reset to 3617425, enable 鎖, pin slot 1 -> displayed[1] == key 5 ("6"), NOT original slot 1!
			check(rt.applyLaneDigits(0, "3617425"), "restore 3617425");
			check(rt.toggleToolboxLockRandom(0), "enable 鎖");
			check(rt.isToolboxLockRandomActive(0), "鎖 active");
			check(rt.clickLaneSlot(1), "鎖 click slot 1 pins displayed[1]='6'");
			int[] locks1 = rt.getEffectiveLockedPositions(0);
			checkEq(5, locks1[1], "slot 1 pinned to key 5 (displayed '6'), NOT original slot 1");

			// Drag 0->3 across locked 6 => 1673425 and arms pendingManualOnce; dragging locked slot 1 returns false!
			check(rt.dragMoveLaneSlot(0, 0, 3), "drag 0->3 across locked slot 1 succeeds");
			checkEq("1673425", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"drag 0->3 across locked '6' => 1673425");
			check(rtc.isPendingManualOnce(0), "drag under 鎖 arms pendingManualOnce");
			check(!rt.dragMoveLaneSlot(0, 1, 4), "dragging locked slot 1 ('6') returns false");
			checkEq("1673425", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"rejected drag of locked slot leaves arrangement unchanged");

			// Locking 0, 1, 6, and all 7 keys are all legal under 鎖
			check(rt.clearLockedPositions(0), "0 locks legal");
			checkEq(0, countLocked(rt.getEffectiveLockedPositions(0)), "0 keys locked");
			check(rt.toggleLockAtSlot(0, 1), "1 lock legal");
			checkEq(1, countLocked(rt.getEffectiveLockedPositions(0)), "1 key locked");
			for (int s = 0; s < 6; s++) {
				if (rt.getEffectiveLockedPositions(0)[s] < 0) {
					check(rt.toggleLockAtSlot(0, s), "lock slot " + s);
				}
			}
			checkEq(6, countLocked(rt.getEffectiveLockedPositions(0)), "6 keys locked legal");
			check(rt.toggleLockAtSlot(0, 6), "7th lock legal");
			checkEq(7, countLocked(rt.getEffectiveLockedPositions(0)), "7/7 keys locked legal");
			check(rt.clearLockedPositions(0), "clear 7/7 locks before 組+鎖 test");

			// 組+鎖 dual-active on 3617425 with slot 1='6' pinned -> WBWWBBW across 128+ seeds
			check(rt.applyLaneDigits(0, "3617425"), "restore 3617425 for 組+鎖");
			check(rt.toggleToolboxLockRandom(0), "enable 鎖");
			check(rt.toggleLockAtSlot(0, 1), "pin slot 1='6'");
			check(rt.toggleToolboxGroup(0), "enable 組 alongside 鎖");
			check(rt.isToolboxLockRandomActive(0) && rt.isToolboxGroupActive(0), "組+鎖 dual-active");
			int[] cg7 = RandomTrainerConfig.keyColorGroups(Mode.BEAT_7K, 0, false);
			int[] expectedSig = new int[] { 0, 1, 0, 0, 1, 1, 0 }; // WBWWBBW
			for (int i = 0; i < 128; i++) {
				rt.rerollConstrainedPreview();
				int[] preview = rt.previewConstrainedPermutation(0);
				check(preview != null && FixedLaneShuffleModifier.isValidPermutation(preview, 7),
						"組+鎖 preview valid on seed #" + i);
				checkEq(5, preview[1], "組+鎖 slot 1='6' pinned on seed #" + i);
				for (int slot = 0; slot < 7; slot++) {
					checkEq(expectedSig[slot], cg7[preview[slot]],
							"組+鎖 preserves WBWWBBW at slot " + slot + " seed #" + i);
				}
			}

			// ⇄ Flip reverses order AND mirrors locks (3617425 slot 0='3' -> 5247163 slot 6='3', double-flip restores both)
			check(rt.applyLaneDigits(0, "3617425"), "restore 3617425 for flip");
			check(rt.toggleToolboxLockRandom(0), "enable 鎖 for flip");
			check(rt.toggleLockAtSlot(0, 0), "pin slot 0='3' (key 2)");
			checkEq(2, rt.getEffectiveLockedPositions(0)[0], "slot 0 locked to key 2 ('3')");
			check(rt.flipCurrentArrangement(0), "flip #1");
			checkEq("5247163", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"flip 3617425 => 5247163");
			checkEq(-1, rt.getEffectiveLockedPositions(0)[0], "flip #1 clears old slot 0 lock");
			checkEq(2, rt.getEffectiveLockedPositions(0)[6], "flip #1 mirrors lock to slot 6='3'");
			check(rtc.isPendingManualOnce(0), "flip under 鎖 arms pendingManualOnce");
			check(rt.flipCurrentArrangement(0), "flip #2 restores both");
			checkEq("3617425", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"double-flip restores 3617425");
			checkEq(2, rt.getEffectiveLockedPositions(0)[0], "double-flip restores slot 0='3'");
			checkEq(-1, rt.getEffectiveLockedPositions(0)[6], "double-flip clears slot 6 lock");

			// 正 / 鏡 / 乱 mutually exclusive with 鎖 and disarm groupColor / lockRandom / pendingManualOnce
			check(rt.clearLockedPositions(0), "clear flip locks before 正/鏡/乱 test");
			for (int action = 0; action < 3; action++) {
				check(rt.applyLaneDigits(0, "3617425"), "arm 3617425");
				check(rt.toggleToolboxLockRandom(0), "enable 鎖");
				check(rt.toggleToolboxGroup(0), "enable 組");
				check(rt.toggleLockAtSlot(0, 1), "lock slot 1");
				check(rt.dragMoveLaneSlot(0, 0, 3), "arm pendingManualOnce");
				check(rtc.isLockRandom(0) && rtc.isGroupColor(0) && rtc.isPendingManualOnce(0),
						"precondition: 鎖+組+pendingManualOnce active");
				if (action == 0) {
					check(rt.applyToolboxNormal(0), "apply 正");
					check(rt.isToolboxNormalActive(0), "正 active");
				} else if (action == 1) {
					check(rt.applyToolboxMirror(0), "apply 鏡");
					check(rt.isToolboxMirrorActive(0), "鏡 active");
				} else {
					check(rt.applyToolboxRandom(0), "apply 乱");
					check(rt.isToolboxRandomActive(0), "乱 active");
				}
				check(!rtc.isLockRandom(0) && !rtc.isGroupColor(0) && !rtc.isPendingManualOnce(0),
						"正/鏡/乱 action " + action + " disarms lockRandom, groupColor, and pendingManualOnce");
				checkEq(0, countLocked(rt.getEffectiveLockedPositions(0)),
						"正/鏡/乱 action " + action + " clears locks");
			}

			// 8B. #779 previewProvenance() alignment
			check(rt.resetAll(), "clean reset before #779");
			fx.selectSongMode(Mode.BEAT_7K, "prov-7k");
			check(rt.applyLaneDigits(0, "3617425"), "set 3617425");
			check(rt.toggleToolboxLockRandom(0), "enable 鎖");
			check(rt.toggleToolboxGroup(0), "enable 組");
			check(rt.toggleConstrainedAsTraining(), "enable constrainedAsTraining=true");
			// 1P = IDENTITY (0) -> toolbox policy dormant -> localScoreEligible && irUploadEligible!
			fx.playerConfig.setRandom(0);
			PlayProvenance p7Id = rt.previewProvenance();
			check(p7Id.localScoreEligible() && p7Id.irUploadEligible(),
					"#779: 7K 鎖+組 + constrainedAsTraining with 1P=IDENTITY stays local+IR eligible");
			// 1P = RANDOM (2) -> toolbox active -> !localScoreEligible (TRAINING)!
			fx.playerConfig.setRandom(2);
			PlayProvenance p7Ran = rt.previewProvenance();
			check(!p7Ran.localScoreEligible() && p7Ran.source() == Source.TRAINING,
					"#779: 7K 鎖+組 + constrainedAsTraining with 1P=RANDOM escalates to TRAINING");

			// Legacy non-toolbox CONSTRAINED_RANDOM untouched (still TRAINING even with 1P=IDENTITY)
			check(rt.resetAll(), "reset before legacy constrained");
			check(rt.setArrangementMode(0, ArrangementMode.CONSTRAINED_RANDOM), "legacy CONSTRAINED_RANDOM");
			check(rt.toggleConstrainedAsTraining(), "constrainedAsTraining=true");
			fx.playerConfig.setRandom(0);
			PlayProvenance pLegacy = rt.previewProvenance();
			check(!pLegacy.localScoreEligible() && pLegacy.source() == Source.TRAINING,
					"#779: legacy non-toolbox CONSTRAINED_RANDOM untouched when 1P=IDENTITY");

			// DP 1P=IDENTITY / 2P=RANDOM alignment
			check(rt.resetAll(), "reset before DP #779");
			fx.selectSongMode(Mode.BEAT_14K, "prov-14k");
			check(rt.applyLaneDigits(0, "1234567"), "init 1P");
			check(rt.toggleToolboxLockRandom(0), "1P 鎖");
			check(rt.toggleToolboxGroup(0), "1P 組");
			check(rt.applyLaneDigits(1, "1234567"), "init 2P");
			check(rt.toggleToolboxLockRandom(1), "2P 鎖");
			check(rt.toggleToolboxGroup(1), "2P 組");
			check(rt.toggleConstrainedAsTraining(), "DP constrainedAsTraining=true");
			fx.playerConfig.setRandom(0);  // 1P = IDENTITY
			fx.playerConfig.setRandom2(0); // 2P = IDENTITY
			PlayProvenance dpIdId = rt.previewProvenance();
			check(dpIdId.localScoreEligible() && dpIdId.irUploadEligible(),
					"#779 DP: 1P=IDENTITY / 2P=IDENTITY stays local+IR eligible");
			fx.playerConfig.setRandom2(2); // 2P = RANDOM
			PlayProvenance dpIdRan = rt.previewProvenance();
			check(!dpIdRan.localScoreEligible() && dpIdRan.source() == Source.TRAINING,
					"#779 DP: 1P=IDENTITY / 2P=RANDOM escalates to TRAINING");

			// 8C. #788 SP Physical PlaySide across BEAT_5K, BEAT_7K, KEYBOARD_24K
			check(rt.resetAll(), "reset before #788");
			fx.playerConfig.setIndependentPlaySides(true);
			int[] sentinel2P = new int[] { 6, 5, 4, 3, 2, 1, 0 };
			rtc.setFixedLanes2P(sentinel2P);
			for (Mode spMode : new Mode[] { Mode.BEAT_5K, Mode.BEAT_7K, Mode.KEYBOARD_24K }) {
				// Via MusicSelector with independentPlaySides=true
				fx.selectSongMode(spMode, "phys-" + spMode.name());
				set(fx.selector, MusicSelector.class, "selectedPlaySide", PlaySide.P2);
				checkEq(PlaySide.P2, rt.getActivePhysicalSide(), "#788 MusicSelector P2 for " + spMode);
				checkEq(1, rt.getVisualDeckSide(), "#788 visualDeckSide==1 on MusicSelector P2 for " + spMode);
				checkEq("2P", rt.getVisualSideLabel(), "#788 visualSideLabel=='2P' on MusicSelector P2 for " + spMode);
				checkEq(0, rt.getActiveSide(), "#788 logical getActiveSide()==0 in SP " + spMode);

				// Via PlayerResource.setPlaySide(PlaySide.P2) under BMSPlayer
				BMSModel spModel = makeLookupModel("res-" + spMode.name(), spMode);
				set(fx.resource, PlayerResource.class, "model", spModel);
				set(fx.resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
				fx.resource.setPlaySide(PlaySide.P2);
				set(fx.player, BMSPlayer.class, "model", spModel);
				set(fx.main, MainController.class, "current", fx.player);
				checkEq(PlaySide.P2, rt.getActivePhysicalSide(), "#788 resource P2 for " + spMode);
				checkEq(1, rt.getVisualDeckSide(), "#788 visualDeckSide==1 on resource P2 for " + spMode);
				checkEq("2P", rt.getVisualSideLabel(), "#788 visualSideLabel=='2P' on resource P2 for " + spMode);

				// Editing key order in SP P2 writes strictly to logical fixedLanes1P (side=0), NEVER fixedLanes2P!
				int n = rt.getLaneCount(0);
				check(rt.applyToolboxNormal(0), "init identity for " + spMode);
				check(rt.dragMoveLaneSlot(0, 0, 2), "edit SP P2 key order for " + spMode);
				checkEq(n, rtc.getFixedLanes1P().length, "SP P2 edit wrote logical fixedLanes1P for " + spMode);
				checkArrayEq(sentinel2P, rtc.getFixedLanes2P(),
						"#788: SP P2 edit NEVER mutates fixedLanes2P for " + spMode);
			}

			// 8D. #798 Physical-Slot-Order Single-Flip (with Lock Mirror) & Drag for includeScratch=true (P1 & P2)
			set(fx.main, MainController.class, "current", fx.selector);
			fx.playerConfig.setIndependentPlaySides(true);

			// 8D-1: BEAT_5K P1 (SC on LEFT: SC,1,2,3,4,5)
			check(rt.resetAll(), "reset for #798 5K P1");
			fx.selectSongMode(Mode.BEAT_5K, "s798-5k-p1");
			set(fx.selector, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			check(rt.setIncludeScratch(true), "5K includeScratch=true");
			check(rt.applyToolboxNormal(0), "5K P1 identity");
			checkEq("SC,1,2,3,4,5", physicalCode(rt, Mode.BEAT_5K, 0, 0, true), "5K P1 initial screen code");
			// Lock physical slot 1 (logical slot 0 = key '1'), single-flip -> 5,4,3,2,1,SC with lock mirrored to phys 4 (log 3)!
			check(rt.toggleToolboxLockRandom(0), "5K P1 鎖");
			check(rt.toggleLockAtSlot(0, 0), "5K P1 lock logical 0 ('1', phys 1)");
			check(rt.flipCurrentArrangement(0), "5K P1 single-flip");
			checkEq("5,4,3,2,1,SC", physicalCode(rt, Mode.BEAT_5K, 0, 0, true),
					"#798 5K P1 single-flip SC,1,2,3,4,5 -> 5,4,3,2,1,SC");
			int[] locks5kFlipped = rt.getEffectiveLockedPositions(0);
			int[] ord5kP1 = RandomTrainerMenuController.buildPhysicalSlotOrder(Mode.BEAT_5K, 0, true, 6);
			checkEq(-1, locks5kFlipped[ord5kP1[1]], "#798 5K P1 old phys slot 1 unlocked");
			checkEq(0, locks5kFlipped[ord5kP1[4]], "#798 5K P1 lock mirrored to phys slot 4 (key '1')");
			check(rt.flipCurrentArrangement(0), "5K P1 double-flip");
			checkEq("SC,1,2,3,4,5", physicalCode(rt, Mode.BEAT_5K, 0, 0, true), "5K P1 double-flip restores order");
			checkEq(0, rt.getEffectiveLockedPositions(0)[ord5kP1[1]], "5K P1 double-flip restores phys slot 1 lock");
			// Drag SC (phys 0 / log 5) to '1' (phys 1 / log 0) -> 1,SC,2,3,4,5
			check(rt.clearLockedPositions(0), "clear locks for 5K P1 drag");
			check(rt.dragMoveLaneSlot(0, 5, 0), "#798 5K P1 drag SC(log 5) -> 1(log 0)");
			checkEq("1,SC,2,3,4,5", physicalCode(rt, Mode.BEAT_5K, 0, 0, true),
					"#798 5K P1 drag SC -> 1 yields 1,SC,2,3,4,5");

			// 8D-2: BEAT_7K P1 (SC on LEFT: SC,1..7 -> 7..1,SC with lock mirror)
			check(rt.resetAll(), "reset for #798 7K P1");
			fx.selectSongMode(Mode.BEAT_7K, "s798-7k-p1");
			set(fx.selector, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			check(rt.setIncludeScratch(true), "7K includeScratch=true");
			check(rt.applyToolboxNormal(0), "7K P1 identity");
			checkEq("SC,1,2,3,4,5,6,7", physicalCode(rt, Mode.BEAT_7K, 0, 0, true), "7K P1 initial screen code");
			check(rt.toggleToolboxLockRandom(0), "7K P1 鎖");
			check(rt.toggleLockAtSlot(0, 7), "7K P1 lock SC (log 7, phys 0)");
			check(rt.flipCurrentArrangement(0), "7K P1 single-flip");
			checkEq("7,6,5,4,3,2,1,SC", physicalCode(rt, Mode.BEAT_7K, 0, 0, true),
					"#798 7K P1 single-flip SC,1..7 -> 7..1,SC");
			int[] ord7kP1 = RandomTrainerMenuController.buildPhysicalSlotOrder(Mode.BEAT_7K, 0, true, 8);
			checkEq(7, rt.getEffectiveLockedPositions(0)[ord7kP1[7]],
					"#798 7K P1 SC lock mirrored from phys 0 to phys 7");

			// 8D-3: KEYBOARD_24K P1 (WU,WD,1..24 -> 24..1,WD,WU with lock mirror)
			check(rt.resetAll(), "reset for #798 24K P1");
			fx.selectSongMode(Mode.KEYBOARD_24K, "s798-24k-p1");
			set(fx.selector, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			check(rt.setIncludeScratch(true), "24K includeScratch=true");
			check(rt.applyToolboxNormal(0), "24K P1 identity");
			String code24P1Before = physicalCode(rt, Mode.KEYBOARD_24K, 0, 0, true);
			check(code24P1Before.startsWith("WU,WD,1,2,") && code24P1Before.endsWith(",23,24"),
					"24K P1 initial code WU,WD,1..24: " + code24P1Before);
			check(rt.toggleToolboxLockRandom(0), "24K P1 鎖");
			check(rt.toggleLockAtSlot(0, 24), "24K P1 lock WU (log 24, phys 0)");
			check(rt.flipCurrentArrangement(0), "24K P1 single-flip");
			String code24P1After = physicalCode(rt, Mode.KEYBOARD_24K, 0, 0, true);
			check(code24P1After.startsWith("24,23,") && code24P1After.endsWith(",2,1,WD,WU"),
					"#798 24K P1 single-flip WU,WD,1..24 -> 24..1,WD,WU: " + code24P1After);
			int[] ord24P1 = RandomTrainerMenuController.buildPhysicalSlotOrder(Mode.KEYBOARD_24K, 0, true, 26);
			checkEq(24, rt.getEffectiveLockedPositions(0)[ord24P1[25]],
					"#798 24K P1 WU lock mirrored from phys 0 to phys 25");

			// 8D-4: P2 unchanged across BEAT_5K, BEAT_7K, KEYBOARD_24K (SC/WU·WD on RIGHT!)
			set(fx.selector, MusicSelector.class, "selectedPlaySide", PlaySide.P2);
			check(rt.resetAll(), "reset for #798 P2");
			fx.selectSongMode(Mode.BEAT_5K, "s798-5k-p2");
			check(rt.setIncludeScratch(true), "5K P2 scratch");
			check(rt.applyToolboxNormal(0), "5K P2 identity");
			checkEq("1,2,3,4,5,SC", physicalCode(rt, Mode.BEAT_5K, 0, 1, true), "5K P2 initial 1..5,SC");
			check(rt.flipCurrentArrangement(0), "5K P2 single-flip");
			checkEq("SC,5,4,3,2,1", physicalCode(rt, Mode.BEAT_5K, 0, 1, true), "5K P2 flip -> SC,5..1");
			check(rt.applyToolboxNormal(0), "5K P2 restore");
			check(rt.dragMoveLaneSlot(0, 5, 0), "5K P2 drag SC(5)->0");
			checkEq("SC,1,2,3,4,5", physicalCode(rt, Mode.BEAT_5K, 0, 1, true), "5K P2 drag SC->0 -> SC,1..5");

			fx.selectSongMode(Mode.BEAT_7K, "s798-7k-p2");
			check(rt.applyToolboxNormal(0), "7K P2 identity");
			checkEq("1,2,3,4,5,6,7,SC", physicalCode(rt, Mode.BEAT_7K, 0, 1, true), "7K P2 initial 1..7,SC");
			check(rt.flipCurrentArrangement(0), "7K P2 single-flip");
			checkEq("SC,7,6,5,4,3,2,1", physicalCode(rt, Mode.BEAT_7K, 0, 1, true), "7K P2 flip -> SC,7..1");

			fx.selectSongMode(Mode.KEYBOARD_24K, "s798-24k-p2");
			check(rt.applyToolboxNormal(0), "24K P2 identity");
			String code24P2Before = physicalCode(rt, Mode.KEYBOARD_24K, 0, 1, true);
			check(code24P2Before.startsWith("1,2,") && code24P2Before.endsWith(",24,WU,WD"),
					"24K P2 initial 1..24,WU,WD: " + code24P2Before);
			check(rt.flipCurrentArrangement(0), "24K P2 single-flip");
			String code24P2After = physicalCode(rt, Mode.KEYBOARD_24K, 0, 1, true);
			check(code24P2After.startsWith("WD,WU,24,23,") && code24P2After.endsWith(",2,1"),
					"24K P2 flip -> WD,WU,24..1: " + code24P2After);

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	private static int countLocked(int[] locks) {
		int n = 0;
		if (locks != null) {
			for (int v : locks) {
				if (v >= 0) n++;
			}
		}
		return n;
	}

	private static String physicalCode(RandomTrainerMenuController rt, Mode mode, int logicalSide, int visualSide, boolean incScratch) {
		int[] lanes = rt.getEffectiveFixedLanes(logicalSide);
		int[] order = RandomTrainerMenuController.buildPhysicalSlotOrder(mode, visualSide, incScratch, lanes.length);
		StringBuilder sb = new StringBuilder();
		for (int v = 0; v < order.length; v++) {
			if (v > 0) sb.append(',');
			sb.append(rt.getLaneLabel(logicalSide, lanes[order[v]]));
		}
		return sb.toString();
	}

	// ============================================================================================
	// Fixture & Helpers
	// ============================================================================================

	private static final class Fixture implements AutoCloseable {
		final Path playersDir;
		final Path sysConfigPath;
		final Path playerConfigPath;
		final String playerId;
		final Config config;
		final PlayerConfig playerConfig;
		final PlayDataAccessor pda;
		final MainController main;
		final InGameMenuState menuState;
		final InGameMenuController menuController;
		final RandomTrainerMenuController rt;
		final MusicSelector selector;
		final BarManager barManager;
		final MusicResult result;
		final BMSPlayer player;
		final PlayerResource resource;
		final AtomicLong seedSeq = new AtomicLong(424242L);

		Fixture(Path tempDir, String playerId) throws Exception {
			this.playerId = playerId;
			this.playersDir = Files.createDirectories(tempDir.resolve("players"));
			Files.createDirectories(playersDir.resolve(playerId));
			this.sysConfigPath = tempDir.resolve("config_sys.json");

			PlayerConfig seedPc = new PlayerConfig();
			seedPc.setId(playerId);
			seedPc.setName(playerId);
			PlayerConfig.write(playersDir.toString(), seedPc);
			this.playerConfigPath = playersDir.resolve(playerId).resolve("config_player.json");

			this.config = new Config();
			this.config.setAudioConfig(new AudioConfig());
			this.config.setPlayerpath(playersDir.toString());
			this.config.setPlayername(playerId);
			Config.writeWithResult(sysConfigPath, config);

			this.playerConfig = PlayerConfig.readPlayerConfig(playersDir.toString(), playerId, ControllerBackend.JINPUT);
			check(this.playerConfig != null, "loaded PlayerConfig for " + playerId);
			this.pda = new PlayDataAccessor(config);

			this.main = allocate(MainController.class);
			this.menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "timer", new TimerManager());

			this.resource = allocate(PlayerResource.class);
			BMSModel model = makeLookupModel("00".repeat(32), Mode.BEAT_7K);
			SongData song = new SongData();
			song.setSha256("00".repeat(32));
			song.setMode(Mode.BEAT_7K.id);
			set(resource, PlayerResource.class, "model", model);
			set(resource, PlayerResource.class, "songdata", song);
			set(resource, PlayerResource.class, "orgmode", Mode.BEAT_7K);
			set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
			set(resource, PlayerResource.class, "config", config);
			set(resource, PlayerResource.class, "pconfig", playerConfig);
			set(main, MainController.class, "resource", resource);

			this.selector = allocate(MusicSelector.class);
			set(selector, MainState.class, "main", main);
			set(selector, MainState.class, "resource", resource);
			set(selector, MainState.class, "timer", new TimerManager());
			set(selector, MusicSelector.class, "config", playerConfig);
			this.barManager = allocate(BarManager.class);
			set(selector, MusicSelector.class, "manager", barManager);

			this.result = allocate(MusicResult.class);
			set(result, MainState.class, "main", main);
			set(result, MainState.class, "resource", resource);
			set(result, MainState.class, "timer", new TimerManager());

			this.player = allocate(BMSPlayer.class);
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", new TimerManager());
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

			set(main, MainController.class, "current", selector);

			SkinHeader header = new SkinHeader();
			header.setPath(Path.of("skin/phase7b2-test.json"));
			header.setName("Phase7B2 Skin");
			header.setSkinType(SkinType.MUSIC_SELECT);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			this.rt = new RandomTrainerMenuController(main, seedSeq::incrementAndGet);
			this.menuController = new InGameMenuController(main, skins, rt);
			this.menuState.setModeChangeListener(menuController::onMenuModeChanged);
		}

		void selectSongMode(Mode mode, String sha256) throws Exception {
			SongData sd = new SongData();
			sd.setSha256(sha256);
			sd.setPath("songs/" + sha256 + ".bms");
			sd.setMode(mode.id);
			sd.setTitle("Song " + mode.name());
			selectBar(new SongBar(sd));
			set(main, MainController.class, "current", selector);
		}

		void selectBar(Bar bar) throws Exception {
			set(barManager, BarManager.class, "currentsongs", new Bar[] { bar });
			set(barManager, BarManager.class, "selectedindex", 0);
		}

		@Override
		public void close() {
			pda.close();
		}
	}

	private static BMSModel makeLookupModel(String sha256, Mode mode) {
		BMSModel m = new BMSModel();
		m.setSHA256(sha256);
		m.setMode(mode);
		m.setAllTimeLine(new TimeLine[] { new TimeLine(0, 0, mode.key) });
		return m;
	}

	private static ReplayData makeSavedReplay(String sha256, int lnmode) {
		ReplayData rd = new ReplayData();
		rd.sha256 = sha256;
		rd.mode = lnmode;
		rd.date = System.currentTimeMillis() / 1000L;
		rd.keylog = new KeyInputLog[] { new KeyInputLog(1000L, 0, true) };
		return rd;
	}

	private static RootAction findRootAction(List<RootAction> actions, RootActionId id) {
		for (RootAction a : actions) {
			if (a.id() == id) {
				return a;
			}
		}
		return null;
	}

	private static int findNavRowIndex(List<NavRow> rows, RowId id) {
		for (int i = 0; i < rows.size(); i++) {
			if (rows.get(i).id() == id) {
				return i;
			}
		}
		return -1;
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
	}

	private static int getIntField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.getInt(target);
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("FAILED: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkArrayEq(int[] expected, int[] actual, String msg) {
		if (!Arrays.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg
					+ " (expected=" + Arrays.toString(expected) + ", actual=" + Arrays.toString(actual) + ")");
		}
	}
}
