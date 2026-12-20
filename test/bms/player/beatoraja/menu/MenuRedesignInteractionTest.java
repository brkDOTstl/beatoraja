package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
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
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.song.SongData;

/**
 * Headless regression tests for Phase 7F (Native ESC Menu redesign & interaction overhaul, T714):
 * <ol>
 *   <li>{@link InGameMenuController#setSettingValue(PlaySettingKey, Object)} across all 4 tiers
 *       ({@code GLOBAL}/{@code MODE}/{@code SKIN}/{@code SESSION}), clamping, no-op skip,
 *       {@link PreviewGuard} disk protection, disk-write failure handling, and immediate live sync.</li>
 *   <li>Dual-column 1-click direct cross-view switching with normalized sublayer depth 1 and
 *       strict single-layer physical ESC return ({@code subview -> ROOT -> close}).</li>
 *   <li>{@code LIVE_PLAY_MENU} zero {@code setOverlayInput(true)} / zero LN drop across direct
 *       cross-view switches + swap-cancel priority on physical ESC.</li>
 *   <li>D2 {@code #693} {@code POPN_9K} / {@code POPN_5K} ({@code mode == 9}) resolution across
 *       {@code SongBar}, {@code GradeBar}, foreign-chart {@code POPN_5K} non-hijack, same-chart
 *       {@code POPN_5K} preservation, live {@code BMSPlayer} {@code POPN_5K}, and null-resource fallback.</li>
 * </ol>
 */
public final class MenuRedesignInteractionTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1SetSettingValueAllTiersClampingPreviewDiskErrorAndLiveSync();
		testSection2DualColumnDirectCrossViewSwitchAndSingleLayerEsc();
		testSection3LivePlayZeroLnDropAndSwapCancelPriority();
		testSection4Popn9kAndPopn5kModeResolutionMatrix();
		System.out.println("MenuRedesignInteractionTest PASSED (" + passedSections
				+ "/4 sections: setSettingValue 4-tier/clamp/no-op/PreviewGuard/disk-error/live-sync, "
				+ "dual-column 1-click direct switch & single-layer ESC, "
				+ "LIVE_PLAY_MENU 0-LN-drop & swap-cancel ESC priority, "
				+ "D2 #693 POPN_9K/POPN_5K mode resolution matrix)");
	}

	// ============================================================================================
	// Section 1: InGameMenuController.setSettingValue (4 tiers, clamp, no-op, PreviewGuard, disk error, live sync)
	// ============================================================================================

	private static void testSection1SetSettingValueAllTiersClampingPreviewDiskErrorAndLiveSync() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-sec1-");
		try (Fixture fx = new Fixture(tempDir, "SetValUser")) {
			InGameMenuController menu = fx.menuController;
			SettingsResolver resolver = fx.main.createSettingsResolver();
			menu.setSelectedMode(Mode.BEAT_7K);
			String skinPath = menu.getActiveSkinPath();
			check(skinPath != null && !skinPath.isBlank(), "active skin path should be resolved for BEAT_7K");

			// 1A. GLOBAL tier (ESC_ABORT_PRESS_DURATION is GLOBAL-only) + clamping + no-op skip
			check(menu.setSettingValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, 99999),
					"setSettingValue GLOBAL ESC_ABORT_PRESS_DURATION clamps high");
			checkEq(PlayerConfig.ESC_ABORT_PRESS_DURATION_MAX,
					resolver.effectiveValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, Mode.BEAT_7K, skinPath),
					"ESC_ABORT_PRESS_DURATION clamped to max");
			byte[] diskAfterGlobal = Files.readAllBytes(fx.playerConfigPath);
			check(!menu.setSettingValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, PlayerConfig.ESC_ABORT_PRESS_DURATION_MAX),
					"unchanged value returns false (no-op)");
			check(Arrays.equals(diskAfterGlobal, Files.readAllBytes(fx.playerConfigPath)),
					"no-op setSettingValue does NOT write disk");

			// 1B. MODE tier (HISPEED default write target when skin override off & not in active play)
			menu.setSelectedMode(Mode.BEAT_7K);
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 3.25f), "setSettingValue MODE HISPEED=3.25");
			checkEq(3.25f, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath), "MODE HISPEED == 3.25");
			checkEq(SettingTier.MODE, resolver.resolve(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath).sourceTier(),
					"HISPEED resolved from MODE tier");
			// Out-of-range clamp (low & high)
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 0.01f), "setSettingValue clamps low HISPEED");
			checkEq(PlayConfig.HISPEED_MIN, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath),
					"HISPEED clamped to HISPEED_MIN");
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 50.0f), "setSettingValue clamps high HISPEED");
			checkEq(PlayConfig.HISPEED_MAX, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath),
					"HISPEED clamped to HISPEED_MAX");

			// 1C. SKIN tier (enable skin override + explicit SKIN target -> writes to SKIN without clobbering MODE!)
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 2.5f), "reset MODE HISPEED=2.5");
			check(menu.setSkinOverrideEnabled(true), "enable SKIN override");
			menu.setExplicitEditTarget(SettingTier.SKIN);
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 4.0f), "setSettingValue SKIN HISPEED=4.0");
			checkEq(4.0f, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath), "SKIN HISPEED == 4.0");
			checkEq(SettingTier.SKIN, resolver.resolve(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath).sourceTier(),
					"HISPEED resolved from SKIN tier");
			check(menu.setSkinOverrideEnabled(false), "disable SKIN override");
			checkEq(2.5f, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath),
					"disabling SKIN override reveals untouched MODE HISPEED=2.5");

			// 1D. SESSION tier + IMMEDIATE live sync to BMSPlayer (HISPEED & LANECOVER!)
			AtomicInteger liveSyncCalls = new AtomicInteger(0);
			AtomicBoolean syncedHispeed = new AtomicBoolean(false);
			AtomicBoolean syncedLanecover = new AtomicBoolean(false);
			TestableBMSPlayer livePlayer = new TestableBMSPlayer(liveSyncCalls, syncedHispeed, syncedLanecover);
			set(livePlayer, MainState.class, "main", fx.main);
			set(livePlayer, MainState.class, "resource", fx.resource);
			set(livePlayer, BMSPlayer.class, "model", makeModel("7f-live".repeat(8) + "00000000", Mode.BEAT_7K));
			set(livePlayer, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(fx.main, MainController.class, "current", livePlayer);
			menu.setExplicitEditTarget(SettingTier.SESSION);
			byte[] diskBeforeSession = Files.readAllBytes(fx.playerConfigPath);

			check(menu.setSettingValue(PlaySettingKey.HISPEED, 3.75f), "SESSION setSettingValue HISPEED=3.75");
			checkEq(SettingTier.SESSION, resolver.resolve(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath).sourceTier(),
					"HISPEED written to SESSION tier");
			checkEq(3.75f, resolver.effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, skinPath), "SESSION HISPEED == 3.75");
			check(syncedHispeed.get(), "IMMEDIATE HISPEED synced live to BMSPlayer");
			check(Arrays.equals(diskBeforeSession, Files.readAllBytes(fx.playerConfigPath)),
					"SESSION tier does NOT write disk");

			check(menu.setSettingValue(PlaySettingKey.LANECOVER, 0.35f), "SESSION setSettingValue LANECOVER=0.35");
			check(syncedLanecover.get(), "IMMEDIATE LANECOVER synced live to BMSPlayer");
			checkEq(2, liveSyncCalls.get(), "both IMMEDIATE keys triggered applyLivePlaySettingFromMenu");
			menu.undoSession(PlaySettingKey.HISPEED);
			menu.undoSession(PlaySettingKey.LANECOVER);

			// 1E. PreviewGuard protection: zero disk writes under PreviewSandbox!
			set(fx.main, MainController.class, "current", fx.selector);
			menu.setExplicitEditTarget(SettingTier.MODE);
			byte[] diskBeforePreview = Files.readAllBytes(fx.playerConfigPath);
			PreviewSandbox sandbox = new PreviewSandbox();
			PreviewGuard.run(sandbox, () -> {
				menu.setSettingValue(PlaySettingKey.DURATION, 420);
			});
			check(sandbox.blockedCount("player config write") >= 1,
					"PreviewGuard recorded blocked player config write during setSettingValue");
			check(Arrays.equals(diskBeforePreview, Files.readAllBytes(fx.playerConfigPath)),
					"PreviewGuard prevented any bytes written to config_player.json");

			// 1F. Disk write failure handling: returns false, flags statusError, leaves disk file untouched!
			Path blocker = tempDir.resolve("disk-blocker");
			Files.writeString(blocker, "blocker", StandardCharsets.UTF_8);
			fx.config.setPlayerpath(blocker.toString());
			byte[] diskBeforeFail = Files.readAllBytes(fx.playerConfigPath);
			check(!menu.setSettingValue(PlaySettingKey.HISPEED, 6.5f),
					"setSettingValue returns false when disk write fails");
			check(menu.isStatusError(), "disk write failure flags isStatusError() == true");
			check(menu.getStatusMessage().contains("保存到磁盘失败"),
					"disk write failure sets clear error message: " + menu.getStatusMessage());
			check(Arrays.equals(diskBeforeFail, Files.readAllBytes(fx.playerConfigPath)),
					"disk write failure leaves original config_player.json bytes untouched");
			fx.config.setPlayerpath(fx.playersDir.toString());

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 2: Dual-Column 1-Click Direct Cross-View Switching & Strict Single-Layer ESC
	// ============================================================================================

	private static void testSection2DualColumnDirectCrossViewSwitchAndSingleLayerEsc() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-sec2-");
		try (Fixture fx = new Fixture(tempDir, "NavUser")) {
			InGameMenuController menu = fx.menuController;
			InGameMenuState state = fx.menuState;
			set(fx.main, MainController.class, "current", fx.selector);

			state.openModal(false);
			checkEq(View.ROOT, menu.getCurrentView(), "starts at ROOT");
			checkEq(1, state.getLayerDepth(), "ROOT layerDepth == 1");

			// Direct 1-click chain: PLAY_SETTINGS -> RANDOM_TRAINER -> SYSTEM_SETTINGS -> PRESETS -> PLAYER_PROFILE -> LIBRARY -> ROOT
			View[] directChain = new View[] {
					View.PLAY_SETTINGS,
					View.RANDOM_TRAINER,
					View.SYSTEM_SETTINGS,
					View.PRESETS,
					View.PLAYER_PROFILE,
					View.LIBRARY
			};
			for (View v : directChain) {
				menu.openView(v);
				checkEq(v, menu.getCurrentView(), "1-click direct switch to " + v);
				checkEq(2, state.getLayerDepth(), "sublayer depth normalized to 1 (total layerDepth == 2) on " + v);
				checkEq(v.subLayerId(), state.getTopSubLayer(), "top sublayer matches " + v);
			}

			// Single physical ESC from any directly-switched subview pops cleanly to ROOT (depth 1),
			// second ESC closes the menu (depth 0)!
			fx.main.toggleInGameMenu();
			checkEq(View.ROOT, menu.getCurrentView(), "physical ESC #1 pops LIBRARY -> ROOT");
			checkEq(1, state.getLayerDepth(), "layerDepth == 1 at ROOT");
			check(state.isOpen(), "menu still open at ROOT");

			fx.main.toggleInGameMenu();
			check(!state.isOpen(), "physical ESC #2 closes menu from ROOT");
			checkEq(0, state.getLayerDepth(), "layerDepth == 0 when closed");

			// Also verify executeRootAction direct jumps normalize sublayer depth to 1
			state.openModal(false);
			check(menu.executeRootAction(RootActionId.PLAY_SETTINGS), "execute PLAY_SETTINGS");
			check(menu.executeRootAction(RootActionId.RANDOM_TRAINER), "direct execute RANDOM_TRAINER");
			check(menu.executeRootAction(RootActionId.SYSTEM_SETTINGS), "direct execute SYSTEM_SETTINGS");
			checkEq(View.SYSTEM_SETTINGS, menu.getCurrentView(), "current view is SYSTEM_SETTINGS");
			checkEq(2, state.getLayerDepth(), "layerDepth stays 2 across direct executeRootAction jumps");
			menu.openView(View.ROOT);
			checkEq(View.ROOT, menu.getCurrentView(), "direct click to 概览 (ROOT)");
			checkEq(1, state.getLayerDepth(), "layerDepth == 1 after returning to ROOT");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 3: LIVE_PLAY_MENU Zero LN Drop & Swap-Cancel ESC Priority
	// ============================================================================================

	private static void testSection3LivePlayZeroLnDropAndSwapCancelPriority() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-sec3-");
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try (Fixture fx = new Fixture(tempDir, "LiveUser")) {
			InGameMenuController menu = fx.menuController;
			InGameMenuState state = fx.menuState;
			RandomTrainerMenuController rt = menu.getRandomTrainerMenuController();

			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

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
			state.setModeChangeListener(mode -> {
				if (mode == MenuInputMode.MODAL) {
					overlayInputTrueCalls.incrementAndGet();
					inputRef.setOverlayInput(true);
				} else {
					inputRef.setOverlayInput(false);
				}
				inputRef.setLiveMenuInput(mode == MenuInputMode.LIVE_PLAY_MENU);
				menu.onMenuModeChanged(mode);
			});

			// Hold LN lane 0 BEFORE opening LIVE_PLAY_MENU
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long boundaryBefore = getInputBoundaryGeneration(realInput);
			check(realInput.getKeyState(0), "LN key 0 held before opening menu");

			state.openLivePlayMenu(false);
			checkEq(MenuInputMode.LIVE_PLAY_MENU, state.getInputMode(), "LIVE_PLAY_MENU active");

			// Direct 1-click cross-view switches across ALL centered play subviews!
			for (View v : new View[] { View.PLAY_SETTINGS, View.RANDOM_TRAINER, View.SYSTEM_SETTINGS, View.PRESETS, View.PLAYER_PROFILE, View.RANDOM_TRAINER }) {
				menu.openView(v);
				checkEq(v, menu.getCurrentView(), "LIVE_PLAY_MENU direct switch -> " + v);
				checkEq(0, overlayInputTrueCalls.get(), "0 setOverlayInput(true) on " + v);
				checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 boundary invalidations on " + v);
				check(realInput.getKeyState(0), "0 LN drops on " + v);
			}

			// Swap-cancel priority on physical ESC inside LIVE_PLAY_MENU!
			check(rt.clickLaneSlot(2), "arm swap slot 2 in RANDOM_TRAINER during LIVE_PLAY_MENU");
			checkEq(2, rt.getSelectedSwapSlot(), "selectedSwapSlot == 2");
			fx.main.togglePlayInGameMenu(fx.player, false, false);
			checkEq(-1, rt.getSelectedSwapSlot(), "physical ESC #1 cancels swap selection only");
			checkEq(View.RANDOM_TRAINER, menu.getCurrentView(), "remains in View.RANDOM_TRAINER after swap cancel");
			checkEq(2, state.getLayerDepth(), "layerDepth stays 2");

			fx.main.togglePlayInGameMenu(fx.player, false, false);
			checkEq(View.ROOT, menu.getCurrentView(), "physical ESC #2 pops RANDOM_TRAINER -> ROOT");
			fx.main.togglePlayInGameMenu(fx.player, false, false);
			check(!state.isOpen(), "physical ESC #3 closes LIVE_PLAY_MENU");

			checkEq(0, overlayInputTrueCalls.get(), "0 setOverlayInput(true) across entire LIVE_PLAY_MENU flow");
			checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 boundary invalidations across entire flow");
			check(realInput.getKeyState(0), "LN key 0 STILL held continuously across entire LIVE_PLAY_MENU flow");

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
	// Section 4: D2 #693 POPN_9K / POPN_5K (mode == 9) Resolution Matrix
	// ============================================================================================

	private static void testSection4Popn9kAndPopn5kModeResolutionMatrix() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-sec4-");
		try (Fixture fx = new Fixture(tempDir, "PopnUser")) {
			InGameMenuController menu = fx.menuController;
			RandomTrainerMenuController rt = menu.getRandomTrainerMenuController();

			// Direct modeFromId(9) contract
			checkEq(Mode.POPN_9K, RandomTrainerMenuController.modeFromId(9), "modeFromId(9) == POPN_9K");
			checkEq(Mode.POPN_9K, RandomTrainerMenuController.modeFromId(Mode.POPN_9K.id), "modeFromId(POPN_9K.id) == POPN_9K");

			// Case 1: MusicSelector selected SongBar (mode=9) with NO loaded model -> POPN_9K (9 lanes) on BOTH controllers!
			set(fx.resource, PlayerResource.class, "model", null);
			set(fx.resource, PlayerResource.class, "songdata", null);
			String sha9k = "9a".repeat(32);
			fx.selectSong(Mode.POPN_9K.id, sha9k, "songs/popn9k.pms");
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			checkEq(Mode.POPN_9K, rt.getActiveMode(), "SongBar(mode=9, no model) -> RT POPN_9K");
			checkEq(9, rt.getLaneCount(0), "SongBar(mode=9, no model) -> 9 lanes");
			checkEq(Mode.POPN_9K, menu.getActiveMode(), "SongBar(mode=9, no model) -> MenuController POPN_9K");
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			// Case 2: MusicSelector selected GradeBar containing mode=9 songs with NO loaded model -> POPN_9K!
			CourseData pmsCourse = new CourseData();
			pmsCourse.setName("Popn9kDan");
			SongData courseStage = new SongData();
			courseStage.setSha256("9b".repeat(32));
			courseStage.setMode(9);
			pmsCourse.setSong(new SongData[] { courseStage });
			fx.selectBar(new GradeBar(pmsCourse));
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			checkEq(Mode.POPN_9K, rt.getActiveMode(), "GradeBar(mode=9, no model) -> RT POPN_9K");
			checkEq(9, rt.getLaneCount(0), "GradeBar(mode=9, no model) -> 9 lanes");
			checkEq(Mode.POPN_9K, menu.getActiveMode(), "GradeBar(mode=9, no model) -> MenuController POPN_9K");
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			// Case 3: Foreign POPN_5K model left in PlayerResource MUST NOT hijack selected mode=9 SongBar!
			String shaForeign5k = "5f".repeat(32);
			BMSModel foreign5kModel = makeModel(shaForeign5k, Mode.POPN_5K);
			SongData foreign5kSong = new SongData();
			foreign5kSong.setSha256(shaForeign5k);
			foreign5kSong.setPath("songs/foreign5k.pms");
			foreign5kSong.setMode(9);
			set(fx.resource, PlayerResource.class, "model", foreign5kModel);
			set(fx.resource, PlayerResource.class, "songdata", foreign5kSong);
			fx.selectSong(9, sha9k, "songs/popn9k.pms");
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			checkEq(Mode.POPN_9K, rt.getActiveMode(),
					"foreign POPN_5K model in PlayerResource does NOT hijack selected mode=9 SongBar");
			checkEq(9, rt.getLaneCount(0), "non-hijacked SongBar keeps 9 lanes");
			checkEq(Mode.POPN_9K, menu.getActiveMode(), "MenuController also stays POPN_9K");
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			// Case 4: Same-chart POPN_5K model ALREADY loaded in PlayerResource -> preserves POPN_5K (5 lanes, zero file I/O)!
			fx.selectSong(9, shaForeign5k, "songs/foreign5k.pms");
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			checkEq(Mode.POPN_5K, rt.getActiveMode(),
					"same-chart loaded POPN_5K model in PlayerResource preserves POPN_5K");
			checkEq(5, rt.getLaneCount(0), "same-chart POPN_5K has 5 lanes");
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			// Case 5: BMSPlayer live playing POPN_5K -> preserves POPN_5K (5 lanes)!
			set(fx.player, BMSPlayer.class, "model", foreign5kModel);
			set(fx.main, MainController.class, "current", fx.player);
			menu.onMenuModeChanged(MenuInputMode.MODAL);
			checkEq(Mode.POPN_5K, rt.getActiveMode(), "BMSPlayer live POPN_5K -> RT POPN_5K");
			checkEq(5, rt.getLaneCount(0), "BMSPlayer live POPN_5K -> 5 lanes");
			menu.onMenuModeChanged(MenuInputMode.CLOSED);

			// Case 6: Null PlayerResource & no model -> safe fallback with ZERO NPE!
			set(fx.main, MainController.class, "resource", null);
			set(fx.main, MainController.class, "current", fx.selector);
			fx.selectSong(9, "9c".repeat(32), "songs/popn9k_nullres.pms");
			try {
				menu.onMenuModeChanged(MenuInputMode.MODAL);
				checkEq(Mode.POPN_9K, rt.getActiveMode(), "null resource + SongBar(mode=9) -> POPN_9K without NPE");
				checkEq(Mode.POPN_9K, menu.getActiveMode(), "null resource + SongBar(mode=9) -> MenuController POPN_9K");
				fx.selectBar(null);
				checkEq(Mode.BEAT_7K, rt.getActiveMode(), "null resource + null bar -> safe fallback BEAT_7K");
				menu.onMenuModeChanged(MenuInputMode.CLOSED);
			} finally {
				set(fx.main, MainController.class, "resource", fx.resource);
			}

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Fixture & Helpers
	// ============================================================================================

	private static final class TestableBMSPlayer extends BMSPlayer {
		private final AtomicInteger calls;
		private final AtomicBoolean hitHispeed;
		private final AtomicBoolean hitLanecover;

		TestableBMSPlayer(AtomicInteger calls, AtomicBoolean hitHispeed, AtomicBoolean hitLanecover) {
			super(null, null, makeMinimalResource(), null);
			this.calls = calls;
			this.hitHispeed = hitHispeed;
			this.hitLanecover = hitLanecover;
		}

		private static PlayerResource makeMinimalResource() {
			try {
				PlayerResource r = allocate(PlayerResource.class);
				set(r, PlayerResource.class, "model", makeModel("00".repeat(32), Mode.BEAT_7K));
				return r;
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}

		@Override
		public void applyLivePlaySettingFromMenu(PlaySettingKey key) {
			calls.incrementAndGet();
			if (key == PlaySettingKey.HISPEED) {
				hitHispeed.set(true);
			} else if (key == PlaySettingKey.LANECOVER) {
				hitLanecover.set(true);
			}
		}
	}

	private static final class Fixture implements AutoCloseable {
		final Path playersDir;
		final Path playerConfigPath;
		final Config config;
		final PlayerConfig playerConfig;
		final PlayDataAccessor pda;
		final MainController main;
		final InGameMenuState menuState;
		final InGameMenuController menuController;
		final MusicSelector selector;
		final BarManager barManager;
		final BMSPlayer player;
		final PlayerResource resource;
		final AtomicLong seedSeq = new AtomicLong(700700L);

		Fixture(Path tempDir, String playerId) throws Exception {
			this.playersDir = Files.createDirectories(tempDir.resolve("players"));
			Files.createDirectories(playersDir.resolve(playerId));

			PlayerConfig seedPc = new PlayerConfig();
			seedPc.setId(playerId);
			seedPc.setName(playerId);
			PlayerConfig.write(playersDir.toString(), seedPc);
			this.playerConfigPath = playersDir.resolve(playerId).resolve("config_player.json");

			this.config = new Config();
			this.config.setAudioConfig(new AudioConfig());
			this.config.setPlayerpath(playersDir.toString());
			this.config.setPlayername(playerId);

			this.playerConfig = PlayerConfig.readPlayerConfig(playersDir.toString(), playerId, ControllerBackend.JINPUT);
			check(this.playerConfig != null, "loaded PlayerConfig");
			this.pda = new PlayDataAccessor(config);

			this.main = allocate(MainController.class);
			this.menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);
			set(main, MainController.class, "playdata", pda);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "timer", new TimerManager());

			this.resource = allocate(PlayerResource.class);
			BMSModel model = makeModel("00".repeat(32), Mode.BEAT_7K);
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

			this.player = allocate(BMSPlayer.class);
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", new TimerManager());
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

			set(main, MainController.class, "current", selector);

			SkinHeader header = new SkinHeader();
			header.setPath(Path.of("skin/phase7f-test.json"));
			header.setName("Phase7F Skin");
			header.setSkinType(SkinType.PLAY_7KEYS);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			RandomTrainerMenuController rt = new RandomTrainerMenuController(main, seedSeq::incrementAndGet);
			this.menuController = new InGameMenuController(main, skins, rt);
			this.menuState.setModeChangeListener(menuController::onMenuModeChanged);
		}

		void selectSong(int modeId, String sha256, String path) throws Exception {
			SongData sd = new SongData();
			sd.setSha256(sha256);
			sd.setPath(path);
			sd.setMode(modeId);
			sd.setTitle("Song " + modeId);
			selectBar(new SongBar(sd));
			set(main, MainController.class, "current", selector);
		}

		void selectBar(Bar bar) throws Exception {
			set(barManager, BarManager.class, "currentsongs", bar != null ? new Bar[] { bar } : new Bar[0]);
			set(barManager, BarManager.class, "selectedindex", 0);
		}

		@Override
		public void close() {
			pda.close();
		}
	}

	private static BMSModel makeModel(String sha256, Mode mode) {
		BMSModel m = new BMSModel();
		m.setSHA256(sha256);
		m.setMode(mode);
		m.setAllTimeLine(new TimeLine[] { new TimeLine(0, 0, mode.key) });
		return m;
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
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
}
