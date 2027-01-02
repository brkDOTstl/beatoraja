package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.awt.Font;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Json;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.RivalDataAccessor;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.InGameMenuState.EscLayerResult;
import bms.player.beatoraja.menu.ModMenuRegistry.ItemType;
import bms.player.beatoraja.menu.ModMenuRegistry.ModActionResult;
import bms.player.beatoraja.menu.ModMenuRegistry.ModBackend;
import bms.player.beatoraja.menu.ModMenuRegistry.ModGroup;
import bms.player.beatoraja.menu.ModMenuRegistry.ModItem;
import bms.player.beatoraja.menu.ModMenuRegistry.ModStateSnapshot;
import bms.player.beatoraja.menu.ModMenuRegistry.RegisteredMod;
import bms.player.beatoraja.menu.ModMenuRegistry.SelectOption;
import bms.player.beatoraja.menu.ModMenuRegistry.StatusTone;
import bms.player.beatoraja.menu.ModMenuRegistry.StatusValue;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.play.TargetProperty;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.PrimaryScoreDataCache;
import bms.player.beatoraja.select.VirtualOppositeRuleScoreCache;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.CoreVisualSettings;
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
 *   <li>E Light / F Dark dual theme persistence, {@link PreviewGuard}, rollback, zero {@code config_sys.json}
 *       mutation, and state preservation across theme toggle.</li>
 *   <li>{@link View#MODS} extension seam: mock MOD listing, detail open, {@code TOGGLE}/{@code SLIDER}/
 *       {@code STEPPER}/{@code SELECT}/{@code ACTION}, 1-layer ESC peel, duplicate-ID &amp; throwing-backend isolation.</li>
 *   <li>Procedural refresh-rate-synced motion ({@code 60/120/144/165/240/360 Hz}) on {@link MenuWidgets.KeyDeckWidget}
 *       and {@link MenuWidgets.ToggleSwitch}.</li>
 *   <li>Terse UI copy verification ({@code #695–#697}/{@code #783}, zero tutorial walls).</li>
 *   <li>Phase 7F.1 ({@code T746}) {@link MenuI18n} locale matrix, {@code PlayerConfig.menuLanguage} persistence
 *       (profile-only, {@link PreviewGuard}, rollback), and EN/JA bundle + {@code VL-Gothic-Regular.ttf} integrity.</li>
 * </ol>
 */
public final class MenuRedesignInteractionTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1SetSettingValueAllTiersClampingPreviewDiskErrorAndLiveSync();
		testSection2DualColumnDirectCrossViewSwitchAndSingleLayerEsc();
		testSection3LivePlayZeroLnDropAndSwapCancelPriority();
		testSection4Popn9kAndPopn5kModeResolutionMatrix();
		testSection5DualThemePersistenceGuardRollbackAndStatePreservation();
		testSection6ModsExtensionSeamEscPeelAndIsolation();
		testSection7ProceduralRefreshRateSyncedMotion();
		testSection8TerseUiZeroTutorialWalls();
		testSection9MenuI18nLocaleMatrixPersistenceAndBundleIntegrity();
		testSection10Phase7F3HiDpiScalingTextInputGuardAndNumericInput();
		testSection11Phase7F4ScoringRulesSelectRivalAndTargetController();
		testSection12Phase7F6GreenNumberAndKeyConfigMenuController();
		testSection13Phase7GPlaySettingsPagesRootQuickSpeedAndIcons();
		testSection14Phase7HKeyConfigConflictAndDeviceStatus();
		testLiveSkinDrafts();
		System.out.println("MenuRedesignInteractionTest PASSED (" + passedSections
				+ "/15 sections: skin draft isolation/commit/rollback,  setSettingValue 4-tier/clamp/no-op/PreviewGuard/disk-error/live-sync, "
				+ "dual-column 1-click direct switch & single-layer ESC, "
				+ "LIVE_PLAY_MENU 0-LN-drop & swap-cancel ESC priority, "
				+ "D2 #693 POPN_9K/POPN_5K mode resolution matrix, "
				+ "E Light/F Dark dual theme persistence/rollback/state preservation, "
				+ "View.MODS extension seam/1-layer ESC/duplicate & throwing isolation, "
				+ "procedural 60..360Hz motion convergence, "
				+ "terse UI zero tutorial walls, "
				+ "7F.1 MenuI18n locale matrix/persistence/bundle & VL-Gothic glyph integrity, "
				+ "7F.3 HiDPI rasterScale/textInputActive nav guard/NumericInput headless contract, "
				+ "7F.4 ESC scoring rules/select rival/target controller, "
				+ "7F.6 lossless 5:3 Green Number & native KeyConfigMenuController + dual-device persistence, "
				+ "7G PlaySettingsPage/QuickSpeed/hasAnySessionOverrides/MenuTheme.Symbol 24..29 + T835 #997/#998/#999, "
				+ "7H T847/T851 KeyConfig conflict protection/real disconnect status/mirrorView/7-mode counts)");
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
			String expectedFail = MenuI18n.tf("menu.play.valueSaveFailed",
					InGameMenuController.labelFor(PlaySettingKey.HISPEED),
					InGameMenuController.formatSettingValue(PlaySettingKey.HISPEED, 6.5f));
			checkEq(expectedFail, menu.getStatusMessage(),
					"disk write failure sets localized error message");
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
	// Section 5: E Light / F Dark Dual Theme (default DARK, persist, PreviewGuard, rollback, state)
	// ============================================================================================

	private static void testSection5DualThemePersistenceGuardRollbackAndStatePreservation() throws Exception {
		// Legacy / missing JSON defaults strictly to "DARK"
		Json json = new Json();
		PlayerConfig legacy = json.fromJson(PlayerConfig.class, "{}");
		legacy.validate();
		checkEq("DARK", legacy.getMenuTheme(), "legacy/missing PlayerConfig defaults menuTheme to DARK");
		check(!legacy.isLightMenuTheme(), "legacy/missing PlayerConfig isLightMenuTheme == false");

		Path tempDir = Files.createTempDirectory("phase7f-sec5-theme-");
		try (Fixture fx = new Fixture(tempDir, "ThemeUser")) {
			Path sysConfigPath = tempDir.resolve("config_sys.json");
			Config.writeWithResult(sysConfigPath, fx.config);
			byte[] sysBytesBefore = Files.readAllBytes(sysConfigPath);

			InGameMenuController menu = fx.menuController;
			RandomTrainerMenuController rt = menu.getRandomTrainerMenuController();
			check(!menu.isLightMenuTheme(), "initial menu theme is F Dark");

			// Register a mock MOD and stage live state (view, focus, key-order, locks, selectedModId)
			ModMenuRegistry reg = menu.getModMenuRegistry();
			reg.register(makeSampleMod("theme-mod", "Theme Mod", new AtomicInteger()));
			fx.menuState.openModal(false);
			menu.openView(View.RANDOM_TRAINER);
			check(rt.applyLaneDigits(0, "3617425"), "seed 3617425 before theme toggle");
			check(rt.toggleToolboxLockRandom(0), "enable 鎖 before theme toggle");
			check(rt.toggleLockAtSlot(0, 1), "lock slot 1='6' before theme toggle");
			menu.openView(View.MODS);
			check(menu.openModDetail("theme-mod"), "open MOD detail before theme toggle");
			set(menu, InGameMenuController.class, "focusedIndex", 3);

			// Toggle F Dark -> E Light: persists to config_player.json, zero config_sys.json mutation, preserves ALL state!
			check(menu.toggleMenuTheme(), "toggleMenuTheme DARK -> LIGHT succeeds");
			check(menu.isLightMenuTheme(), "in-memory theme is now E Light");
			checkEq("LIGHT", fx.playerConfig.getMenuTheme(), "PlayerConfig.getMenuTheme() == LIGHT");
			PlayerConfig reloadedLight = PlayerConfig.readPlayerConfig(
					fx.playersDir.toString(), "ThemeUser", ControllerBackend.JINPUT);
			checkEq("LIGHT", reloadedLight.getMenuTheme(), "LIGHT persisted to config_player.json");
			check(Arrays.equals(sysBytesBefore, Files.readAllBytes(sysConfigPath)),
					"toggleMenuTheme writes zero bytes to config_sys.json");
			checkEq(View.MODS, menu.getCurrentView(), "theme toggle preserves current view");
			checkEq("theme-mod", menu.getSelectedModId(), "theme toggle preserves selectedModId");
			checkEq(3, menu.getFocusedIndex(), "theme toggle preserves focusedIndex");
			checkEq("3617425", RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)),
					"theme toggle preserves key-order");
			checkEq(5, rt.getEffectiveLockedPositions(0)[1], "theme toggle preserves locks");

			// PreviewGuard blocks theme write & keeps state + disk unchanged!
			byte[] diskBeforePreview = Files.readAllBytes(fx.playerConfigPath);
			PreviewSandbox sandbox = new PreviewSandbox();
			AtomicBoolean previewResult = new AtomicBoolean(true);
			PreviewGuard.run(sandbox, () -> previewResult.set(menu.toggleMenuTheme()));
			check(!previewResult.get(), "PreviewGuard blocks toggleMenuTheme (returns false)");
			check(menu.isLightMenuTheme(), "PreviewGuard leaves theme unchanged in memory");
			check(sandbox.blockedCount("menu theme") >= 1, "PreviewGuard recorded blocked menu theme write");
			check(Arrays.equals(diskBeforePreview, Files.readAllBytes(fx.playerConfigPath)),
					"PreviewGuard leaves config_player.json untouched");

			// Disk-write failure rolls back in-memory theme + flags statusError + leaves disk untouched!
			Path blocker = tempDir.resolve("theme-disk-blocker");
			Files.writeString(blocker, "blocked", StandardCharsets.UTF_8);
			String origPlayerPath = fx.config.getPlayerpath();
			fx.config.setPlayerpath(blocker.toString());
			byte[] diskBeforeFail = Files.readAllBytes(fx.playerConfigPath);
			check(!menu.toggleMenuTheme(), "toggleMenuTheme returns false on disk write failure");
			check(menu.isLightMenuTheme(), "disk write failure rolls back in-memory theme to LIGHT");
			checkEq("LIGHT", fx.playerConfig.getMenuTheme(), "PlayerConfig.menuTheme rolled back to LIGHT");
			check(menu.isStatusError(), "disk write failure sets statusError");
			check(Arrays.equals(diskBeforeFail, Files.readAllBytes(fx.playerConfigPath)),
					"disk write failure leaves config_player.json untouched");

			// Restore path & toggle E Light -> F Dark cleanly
			fx.config.setPlayerpath(origPlayerPath);
			check(menu.toggleMenuTheme(), "toggleMenuTheme LIGHT -> DARK succeeds");
			check(!menu.isLightMenuTheme(), "in-memory theme restored to DARK");
			PlayerConfig reloadedDark = PlayerConfig.readPlayerConfig(
					fx.playersDir.toString(), "ThemeUser", ControllerBackend.JINPUT);
			checkEq("DARK", reloadedDark.getMenuTheme(), "DARK persisted to config_player.json");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 6: View.MODS Extension Seam, 1-Layer ESC Peel, & Duplicate/Throwing Isolation
	// ============================================================================================

	private static void testSection6ModsExtensionSeamEscPeelAndIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f-sec6-mods-");
		try (Fixture fx = new Fixture(tempDir, "ModsUser")) {
			InGameMenuController menu = fx.menuController;
			ModMenuRegistry reg = menu.getModMenuRegistry();
			AtomicInteger actionCount = new AtomicInteger(0);

			// 6A. Register valid in-memory MOD -> stable listing
			RegisteredMod mockMod = makeSampleMod("alpha.mod", "Alpha Helper", actionCount);
			RegisteredMod stored = reg.register(mockMod);
			check(stored != null && !stored.isReadOnlyError(), "valid mock MOD registered cleanly");
			checkEq(1, reg.getLoadedMods().size(), "1 loaded MOD");
			checkEq("alpha.mod", reg.getLoadedMods().get(0).id(), "stable MOD id in listing");

			// 6B. Open View.MODS -> open detail -> edit TOGGLE/SLIDER/STEPPER/SELECT -> readback -> ACTION
			fx.menuState.openModal(false);
			menu.openView(View.MODS);
			checkEq(View.MODS, menu.getCurrentView(), "opened View.MODS");
			check(menu.getSelectedModId() == null, "list view has null selectedModId");
			check(menu.openModDetail("alpha.mod"), "open detail for alpha.mod");
			checkEq("alpha.mod", menu.getSelectedModId(), "selectedModId == alpha.mod");

			ModStateSnapshot snap0 = ModMenuRegistry.safeReadState(stored);
			check(snap0.errorMessage() == null && "r1".equals(snap0.revision()), "initial snapshot rev=r1");
			checkEq(Boolean.FALSE, snap0.values().get("enabled"), "initial TOGGLE == false");

			ModActionResult rToggle = ModMenuRegistry.safeApplyValue(stored, "enabled", Boolean.TRUE, snap0.revision());
			check(rToggle.ok() && Boolean.TRUE.equals(rToggle.values().get("enabled")), "TOGGLE edit applied");
			ModActionResult rSlider = ModMenuRegistry.safeApplyValue(stored, "gain", 0.75d, rToggle.revision());
			check(rSlider.ok() && Double.valueOf(0.75d).equals(rSlider.values().get("gain")), "SLIDER edit applied");
			ModActionResult rStepper = ModMenuRegistry.safeApplyValue(stored, "offset", 12, rSlider.revision());
			check(rStepper.ok() && Integer.valueOf(12).equals(rStepper.values().get("offset")), "STEPPER edit applied");
			ModActionResult rSelect = ModMenuRegistry.safeApplyValue(stored, "mode", "pro", rStepper.revision());
			check(rSelect.ok() && "pro".equals(rSelect.values().get("mode")), "SELECT edit applied");

			ModStateSnapshot snap1 = ModMenuRegistry.safeReadState(stored);
			checkEq(Boolean.TRUE, snap1.values().get("enabled"), "backend readback TOGGLE == true");
			checkEq(0.75d, snap1.values().get("gain"), "backend readback SLIDER == 0.75");
			checkEq(12, snap1.values().get("offset"), "backend readback STEPPER == 12");
			checkEq("pro", snap1.values().get("mode"), "backend readback SELECT == pro");

			ModActionResult rAct = ModMenuRegistry.safeTriggerAction(stored, "ping", snap1.revision());
			check(rAct.ok() && actionCount.get() == 1, "ACTION trigger executed mock backend");
			checkEq("pong#1", rAct.status().get("health").text(), "ACTION updated status readback");

			// 6C. Strict 1-layer ESC peel: detail -> View.MODS -> View.ROOT -> close
			checkEq(EscLayerResult.NONE, menu.handleBackAction(), "ESC #1 closes MOD detail only");
			checkEq(View.MODS, menu.getCurrentView(), "still in View.MODS after ESC #1");
			check(menu.getSelectedModId() == null, "selectedModId cleared after ESC #1");
			checkEq(EscLayerResult.POPPED_MENU_SUBLAYER, menu.handleBackAction(), "ESC #2 pops View.MODS -> ROOT");
			checkEq(View.ROOT, menu.getCurrentView(), "in View.ROOT after ESC #2");
			check(fx.menuState.isOpen(), "menu still open in View.ROOT");
			checkEq(EscLayerResult.CLOSED_MENU, menu.handleBackAction(), "ESC #3 closes menu");
			check(!fx.menuState.isOpen(), "menu closed after ESC #3");

			// 6D. Duplicate-ID conflict downgrades BOTH conflicting entries to read-only error!
			RegisteredMod dupA = reg.register(makeSampleMod("dup.mod", "Dup A", new AtomicInteger()));
			check(!dupA.isReadOnlyError(), "first dup.mod valid initially");
			RegisteredMod dupB = reg.register(makeSampleMod("dup.mod", "Dup B", new AtomicInteger()));
			check(dupB.isReadOnlyError(), "second dup.mod downgraded to read-only error");
			int dupCount = 0;
			for (RegisteredMod m : reg.getLoadedMods()) {
				if ("dup.mod".equals(m.id())) {
					dupCount++;
					check(m.isReadOnlyError(), "BOTH duplicate dup.mod entries are read-only errors");
				}
			}
			checkEq(2, dupCount, "both duplicate entries tracked without silent shadowing");
			check(!ModMenuRegistry.safeApplyValue(dupB, "enabled", Boolean.TRUE, "r1").ok(),
					"conflicting MOD rejects writes safely");

			// 6E. Throwing backend isolated cleanly without crashing ESC!
			ModBackend throwingBackend = new ModBackend() {
				@Override public ModStateSnapshot readState() { throw new IllegalStateException("boom-read"); }
				@Override public ModActionResult applyValue(String k, Object v, String rev) { throw new RuntimeException("boom-apply"); }
				@Override public ModActionResult triggerAction(String k, String rev) { throw new RuntimeException("boom-action"); }
			};
			RegisteredMod faulty = reg.register(new RegisteredMod(
					"faulty.mod", "Faulty Mod", "0.1", "fallback",
					List.of(new ModGroup("g", "G", List.of(
							new ModItem("k", ItemType.TOGGLE, "K", "", 0, 1, 1, "", List.of(), false, false, "IMMEDIATE"),
							new ModItem("a", ItemType.ACTION, "A", "", 0, 0, 0, "", List.of(), false, false, "IMMEDIATE")))),
					throwingBackend, null));
			check(!faulty.isReadOnlyError(), "schema valid; runtime faults isolated at call boundaries");
			ModStateSnapshot failSnap = ModMenuRegistry.safeReadState(faulty);
			check(failSnap.errorMessage() != null && failSnap.errorMessage().contains("boom-read"),
					"throwing readState isolated into error snapshot");
			ModActionResult failApply = ModMenuRegistry.safeApplyValue(faulty, "k", Boolean.TRUE, "r0");
			check(!failApply.ok() && failApply.message().contains("boom-apply"),
					"throwing applyValue isolated into failed result");
			ModActionResult failAction = ModMenuRegistry.safeTriggerAction(faulty, "a", "r0");
			check(!failAction.ok() && failAction.message().contains("boom-action"),
					"throwing triggerAction isolated into failed result");
			// ESC still works cleanly even with faulty MOD open!
			fx.menuState.openModal(false);
			menu.openView(View.MODS);
			check(menu.openModDetail("faulty.mod"), "can open faulty.mod detail safely");
			menu.handleBackAction();
			check(menu.getCurrentView() == View.MODS && menu.getSelectedModId() == null, "ESC peels faulty detail");
			menu.handleBackAction();
			check(menu.getCurrentView() == View.ROOT, "ESC peels MODS to ROOT");
			menu.handleBackAction();
			check(!fx.menuState.isOpen(), "ESC closes cleanly after faulty MOD");

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 7: Procedural Refresh-Rate-Synced Motion (60/120/144/165/240/360 Hz)
	// ============================================================================================

	private static void testSection7ProceduralRefreshRateSyncedMotion() throws Exception {
		com.badlogic.gdx.Files prevFiles = Gdx.files;
		Gdx.files = (com.badlogic.gdx.Files) Proxy.newProxyInstance(
				com.badlogic.gdx.Files.class.getClassLoader(),
				new Class<?>[] { com.badlogic.gdx.Files.class },
				(proxy, method, args) -> null);
		try {
			MenuTheme headlessTheme = createHeadlessMenuTheme();
			int[] refreshRates = { 60, 120, 144, 165, 240, 360 };
			int[] base7 = { 0, 1, 2, 3, 4, 5, 6 };
			int[] flipped7 = { 6, 5, 4, 3, 2, 1, 0 };

			for (int hz : refreshRates) {
				final float dt = 1f / hz;
				final int steps170ms = Math.round(0.17f * hz);
				final int steps200ms = Math.round(0.20f * hz);

				// 7A. KeyDeckWidget procedural spring/exp slide after flip
				MenuWidgets.KeyDeckWidget deck = new MenuWidgets.KeyDeckWidget(
						headlessTheme, Mode.BEAT_7K, 0, false, false, null, null, null);
				deck.pack();
				deck.validate();
				deck.refreshToolbox(base7, null, false, false, false, -1, i -> String.valueOf(i + 1));
				float startX0 = deck.getKeyVisualX(0);
				float endX0 = deck.getKeyVisualX(6);
				float totalDist = Math.abs(endX0 - startX0);
				check(totalDist > 20f, "KeyDeckWidget slots separated by >20px (dist=" + totalDist + ")");

				deck.refreshToolbox(flipped7, null, false, false, false, -1, i -> String.valueOf(i + 1));
				check(deck.isAnimating(), "KeyDeckWidget starts animating immediately after flip at " + hz + "Hz");

				for (int s = 0; s < steps170ms; s++) {
					deck.stepAnimation(dt);
				}
				float progress170 = Math.abs(deck.getKeyVisualX(0) - startX0) / totalDist;
				check(progress170 >= 0.94f,
						"KeyDeckWidget at " + hz + "Hz converges ~95%+ by 170ms (got " + progress170 + ")");

				for (int s = steps170ms; s < steps200ms; s++) {
					deck.stepAnimation(dt);
				}
				float progress200 = Math.abs(deck.getKeyVisualX(0) - startX0) / totalDist;
				check(progress200 >= 0.95f,
						"KeyDeckWidget at " + hz + "Hz >= 95% by 200ms (got " + progress200 + ")");

				// Step slightly further until fully settled -> isAnimating() MUST become false!
				for (int s = 0; s < hz; s++) {
					deck.stepAnimation(dt);
				}
				check(!deck.isAnimating(), "KeyDeckWidget settles with isAnimating()==false at " + hz + "Hz");
				check(Math.abs(deck.getKeyVisualX(0) - endX0) < 0.01f,
						"KeyDeckWidget key 0 landed exactly on slot 6 at " + hz + "Hz");

				// 7B. ToggleSwitch procedural knob slide
				MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(headlessTheme, false, null);
				check(!sw.isAnimating(), "ToggleSwitch idle before toggle at " + hz + "Hz");
				sw.setChecked(true);
				check(sw.isAnimating(), "ToggleSwitch animates after setChecked(true) at " + hz + "Hz");
				for (int s = 0; s < steps170ms; s++) {
					sw.act(dt);
				}
				check(sw.getKnobPosition() >= 0.95f,
						"ToggleSwitch at " + hz + "Hz >= 95% by 170ms (got " + sw.getKnobPosition() + ")");
				for (int s = steps170ms; s < steps200ms; s++) {
					sw.act(dt);
				}
				check(sw.getKnobPosition() >= 0.95f,
						"ToggleSwitch at " + hz + "Hz >= 95% by 200ms (got " + sw.getKnobPosition() + ")");
				for (int s = 0; s < hz; s++) {
					sw.act(dt);
				}
				check(!sw.isAnimating() && sw.getKnobPosition() == 1f,
						"ToggleSwitch settles cleanly to 1.0 with isAnimating()==false at " + hz + "Hz");
			}

			passedSections++;
		} finally {
			Gdx.files = prevFiles;
		}
	}

	// ============================================================================================
	// Section 8: Terse UI Copy Verification (#695-#697 / #783 — Zero Tutorial Walls)
	// ============================================================================================

	private static void testSection8TerseUiZeroTutorialWalls() throws Exception {
		Path overlaySrc = Path.of("src", "bms", "player", "beatoraja", "menu", "InGameMenuOverlay.java");
		if (Files.isRegularFile(overlaySrc)) {
			String src = Files.readString(overlaySrc, StandardCharsets.UTF_8);
			for (String forbidden : new String[] { "如何试排键", "点击锁轨" }) {
				check(!src.contains(forbidden),
						"InGameMenuOverlay must NOT contain verbose tutorial prose: " + forbidden);
			}
		}
		Path tempDir = Files.createTempDirectory("phase7f-sec8-terse-");
		try (Fixture fx = new Fixture(tempDir, "TerseUser")) {
			RandomTrainerMenuController rt = fx.menuController.getRandomTrainerMenuController();
			for (RandomTrainerMenuController.NavRow row : rt.getNavRows()) {
				String combined = (row.label() != null ? row.label() : "") + " " + (row.hint() != null ? row.hint() : "");
				check(!combined.contains("如何试排键") && !combined.contains("点击锁轨"),
						"RandomTrainer NavRow must remain terse: " + combined);
			}
			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 9: Phase 7F.1/7F.2 MenuI18n Locale Matrix (AUTO/ZH/JA/EN), Persistence, & Bundle + Font Integrity
	// ============================================================================================

	private static void testSection9MenuI18nLocaleMatrixPersistenceAndBundleIntegrity() throws Exception {
		final MenuI18n.UiLanguage savedActive = MenuI18n.getActive();
		Path tempDir = Files.createTempDirectory("phase7f1-sec9-i18n-");
		try {
			// 9A. MenuI18n.resolve(...) full locale matrix
			for (Locale zhLocale : new Locale[] {
					Locale.forLanguageTag("zh"),
					Locale.SIMPLIFIED_CHINESE,
					Locale.TRADITIONAL_CHINESE,
					Locale.forLanguageTag("zh-Hans-CN")
			}) {
				checkEq(MenuI18n.UiLanguage.ZH, MenuI18n.resolve("AUTO", zhLocale),
						"AUTO + " + zhLocale.toLanguageTag() + " -> ZH");
			}
			for (Locale jaLocale : new Locale[] {
					Locale.forLanguageTag("ja"),
					Locale.JAPAN,
					Locale.forLanguageTag("ja-Jpan-JP")
			}) {
				checkEq(MenuI18n.UiLanguage.JA, MenuI18n.resolve("AUTO", jaLocale),
						"AUTO + " + jaLocale.toLanguageTag() + " -> JA");
			}
			for (Locale enFallback : new Locale[] {
					Locale.ENGLISH,
					Locale.US,
					Locale.KOREA,
					Locale.FRANCE,
					Locale.ROOT,
					null
			}) {
				checkEq(MenuI18n.UiLanguage.EN, MenuI18n.resolve("AUTO", enFallback),
						"AUTO + " + (enFallback != null ? enFallback.toLanguageTag() : "null") + " -> EN");
			}
			// Explicit ZH / JA / EN override system locale
			checkEq(MenuI18n.UiLanguage.ZH, MenuI18n.resolve("ZH", Locale.US), "explicit ZH overrides en_US");
			checkEq(MenuI18n.UiLanguage.ZH, MenuI18n.resolve("zh", Locale.JAPAN), "case-insensitive zh overrides ja_JP");
			checkEq(MenuI18n.UiLanguage.JA, MenuI18n.resolve("JA", Locale.US), "explicit JA overrides en_US");
			checkEq(MenuI18n.UiLanguage.JA, MenuI18n.resolve("ja", Locale.SIMPLIFIED_CHINESE), "case-insensitive ja overrides zh_CN");
			checkEq(MenuI18n.UiLanguage.EN, MenuI18n.resolve("EN", Locale.JAPAN), "explicit EN overrides ja_JP");
			checkEq(MenuI18n.UiLanguage.EN, MenuI18n.resolve("en", Locale.SIMPLIFIED_CHINESE), "case-insensitive en overrides zh_CN");

			// null / invalid / legacy JSON defaults to "AUTO"
			checkEq(MenuI18n.LanguagePref.AUTO, MenuI18n.LanguagePref.fromConfig(null), "null -> AUTO");
			checkEq(MenuI18n.LanguagePref.AUTO, MenuI18n.LanguagePref.fromConfig(""), "empty -> AUTO");
			checkEq(MenuI18n.LanguagePref.AUTO, MenuI18n.LanguagePref.fromConfig("zh_CN"), "zh_CN token -> AUTO");
			checkEq(MenuI18n.LanguagePref.AUTO, MenuI18n.LanguagePref.fromConfig("fr"), "fr -> AUTO");
			checkEq(MenuI18n.LanguagePref.ZH, MenuI18n.LanguagePref.fromConfig("ZH"), "ZH -> ZH");
			checkEq(MenuI18n.LanguagePref.ZH, MenuI18n.LanguagePref.fromConfig(" zh "), "trimmed zh -> ZH");
			Json json = new Json();
			PlayerConfig legacy = json.fromJson(PlayerConfig.class, "{}");
			legacy.validate();
			checkEq("AUTO", legacy.getMenuLanguage(), "legacy/missing PlayerConfig defaults menuLanguage to AUTO");

			// 9B. PlayerConfig.menuLanguage persistence: profile-only (0 config_sys.json mutation), PreviewGuard, rollback
			try (Fixture fx = new Fixture(tempDir, "LangUser")) {
				Path sysConfigPath = tempDir.resolve("config_sys.json");
				Config.writeWithResult(sysConfigPath, fx.config);
				byte[] sysBytesBefore = Files.readAllBytes(sysConfigPath);
				FileTime sysMtimeBefore = Files.getLastModifiedTime(sysConfigPath);

				InGameMenuController menu = fx.menuController;
				menu.setSystemLocaleSupplier(() -> Locale.US);
				checkEq("AUTO", menu.getMenuLanguage(), "initial menuLanguage == AUTO");
				checkEq(MenuI18n.UiLanguage.EN, menu.getEffectiveUiLanguage(), "AUTO + en_US -> EN");

				// AUTO -> ZH -> JA -> EN -> AUTO writes ONLY config_player.json
				check(menu.setMenuLanguage("ZH"), "setMenuLanguage(ZH) succeeds");
				checkEq("ZH", menu.getMenuLanguage(), "in-memory menuLanguage == ZH");
				checkEq(MenuI18n.UiLanguage.ZH, menu.getEffectiveUiLanguage(), "effective == ZH");
				checkEq(MenuI18n.UiLanguage.ZH, MenuI18n.getActive(), "MenuI18n.active synced to ZH");
				PlayerConfig reloadedZh = PlayerConfig.readPlayerConfig(
						fx.playersDir.toString(), "LangUser", ControllerBackend.JINPUT);
				checkEq("ZH", reloadedZh.getMenuLanguage(), "ZH persisted to config_player.json");

				check(menu.setMenuLanguage("JA"), "setMenuLanguage(JA) succeeds");
				checkEq("JA", menu.getMenuLanguage(), "in-memory menuLanguage == JA");
				checkEq(MenuI18n.UiLanguage.JA, menu.getEffectiveUiLanguage(), "effective == JA");
				checkEq(MenuI18n.UiLanguage.JA, MenuI18n.getActive(), "MenuI18n.active synced to JA");
				PlayerConfig reloadedJa = PlayerConfig.readPlayerConfig(
						fx.playersDir.toString(), "LangUser", ControllerBackend.JINPUT);
				checkEq("JA", reloadedJa.getMenuLanguage(), "JA persisted to config_player.json");

				check(menu.setMenuLanguage("EN"), "setMenuLanguage(EN) succeeds");
				checkEq("EN", menu.getMenuLanguage(), "in-memory menuLanguage == EN");
				checkEq(MenuI18n.UiLanguage.EN, MenuI18n.getActive(), "MenuI18n.active synced to EN");
				PlayerConfig reloadedEn = PlayerConfig.readPlayerConfig(
						fx.playersDir.toString(), "LangUser", ControllerBackend.JINPUT);
				checkEq("EN", reloadedEn.getMenuLanguage(), "EN persisted to config_player.json");

				// Zero bytes & zero mtime change to config_sys.json!
				check(Arrays.equals(sysBytesBefore, Files.readAllBytes(sysConfigPath)),
						"setMenuLanguage never mutates config_sys.json bytes");
				checkEq(sysMtimeBefore, Files.getLastModifiedTime(sysConfigPath),
						"setMenuLanguage never touches config_sys.json mtime");

				// PreviewGuard blocks menuLanguage writes
				byte[] playerBytesBeforePreview = Files.readAllBytes(fx.playerConfigPath);
				PreviewSandbox sandbox = new PreviewSandbox();
				AtomicBoolean previewOk = new AtomicBoolean(true);
				PreviewGuard.run(sandbox, () -> previewOk.set(menu.setMenuLanguage("ZH")));
				check(!previewOk.get(), "PreviewGuard blocks setMenuLanguage");
				checkEq("EN", menu.getMenuLanguage(), "PreviewGuard leaves menuLanguage unchanged");
				check(sandbox.blockedCount("menu language") >= 1, "PreviewGuard recorded blocked menu language write");
				check(Arrays.equals(playerBytesBeforePreview, Files.readAllBytes(fx.playerConfigPath)),
						"PreviewGuard leaves config_player.json untouched");

				// Disk-write failure rolls back in-memory menuLanguage & MenuI18n.active!
				Path blocker = tempDir.resolve("lang-disk-blocker");
				Files.writeString(blocker, "blocked", StandardCharsets.UTF_8);
				String origPlayerPath = fx.config.getPlayerpath();
				fx.config.setPlayerpath(blocker.toString());
				byte[] playerBytesBeforeFail = Files.readAllBytes(fx.playerConfigPath);
				check(!menu.setMenuLanguage("ZH"), "setMenuLanguage returns false on disk write failure");
				checkEq("EN", menu.getMenuLanguage(), "disk failure rolls back menuLanguage to EN");
				checkEq(MenuI18n.UiLanguage.EN, MenuI18n.getActive(), "disk failure rolls back MenuI18n.active to EN");
				check(menu.isStatusError(), "disk failure sets statusError");
				check(Arrays.equals(playerBytesBeforeFail, Files.readAllBytes(fx.playerConfigPath)),
						"disk failure leaves config_player.json untouched");

				// Restore path & verify AUTO with zh_CN and ja_JP system locales
				fx.config.setPlayerpath(origPlayerPath);
				menu.setSystemLocaleSupplier(() -> Locale.SIMPLIFIED_CHINESE);
				check(menu.setMenuLanguage("AUTO"), "setMenuLanguage(AUTO) succeeds");
				checkEq("AUTO", menu.getMenuLanguage(), "in-memory menuLanguage == AUTO");
				checkEq(MenuI18n.UiLanguage.ZH, menu.getEffectiveUiLanguage(), "AUTO + zh_CN -> ZH");
				checkEq(MenuI18n.UiLanguage.ZH, MenuI18n.getActive(), "MenuI18n.active synced to ZH on AUTO+zh_CN");
				PlayerConfig reloadedAuto = PlayerConfig.readPlayerConfig(
						fx.playersDir.toString(), "LangUser", ControllerBackend.JINPUT);
				checkEq("AUTO", reloadedAuto.getMenuLanguage(), "AUTO persisted to config_player.json");

				menu.setSystemLocaleSupplier(() -> Locale.JAPAN);
				checkEq(MenuI18n.UiLanguage.JA, menu.getEffectiveUiLanguage(), "AUTO + ja_JP -> JA");
			}

			// 9C. 3-Way Resource Bundle Integrity + Format Placeholder Parity + VL-Gothic-Regular.ttf Glyph Check
			Properties enProps = loadUtf8Properties("resources/InGameMenu.properties");
			Properties jaProps = loadUtf8Properties("resources/InGameMenu_ja.properties");
			Properties zhProps = loadUtf8Properties("resources/InGameMenu_zh.properties");
			Set<String> enKeys = enProps.stringPropertyNames();
			Set<String> jaKeys = jaProps.stringPropertyNames();
			Set<String> zhKeys = zhProps.stringPropertyNames();
			checkEq(enKeys, jaKeys, "EN and JA resource bundles must have 100% key parity");
			checkEq(enKeys, zhKeys, "EN and ZH resource bundles must have 100% key parity");
			checkEq(enKeys, MenuI18n.keys(MenuI18n.UiLanguage.ZH), "MenuI18n.keys(ZH) matches ZH bundle");
			check(enKeys.size() == 1114, "expected 1114 i18n keys in all 3 bundles, got " + enKeys.size());
			check(enKeys.contains("floating.ui.resetLayout") && enKeys.contains("floating.status.layoutReset"),
					"Phase 7J floating layout reset i18n keys must exist in EN/ZH/JA");
			check(enKeys.contains("skin.ui.drawerTag") && enKeys.contains("skin.ui.floatingTag")
					&& enKeys.contains("skin.ui.unsavedDraft") && enKeys.contains("skin.ui.pin")
					&& enKeys.contains("skin.ui.pinned") && enKeys.contains("skin.ui.collapse")
					&& enKeys.contains("skin.ui.handleTag"),
					"Wave 1 right-edge skin drawer i18n keys must exist in EN/ZH/JA");
			check(enKeys.contains("kc6.title") && enKeys.contains("kc6.list.target")
					&& enKeys.contains("kc6.action.assign") && enKeys.contains("kc6.footer.shortcuts"),
					"Phase 7K kc6.* i18n keys must exist in EN/ZH/JA");

			// Key Stitch E/F Chinese spot checks
			checkEq("中文", MenuI18n.t(MenuI18n.UiLanguage.EN, "menu.lang.pref.zh"), "EN menu.lang.pref.zh == 中文");
			checkEq("中文", MenuI18n.t(MenuI18n.UiLanguage.JA, "menu.lang.pref.zh"), "JA menu.lang.pref.zh == 中文");
			checkEq("中文", MenuI18n.t(MenuI18n.UiLanguage.ZH, "menu.lang.pref.zh"), "ZH menu.lang.pref.zh == 中文");
			checkEq("正", MenuI18n.t(MenuI18n.UiLanguage.ZH, "rt.ui.tb.normal"), "ZH toolbox normal == 正");
			checkEq("镜", MenuI18n.t(MenuI18n.UiLanguage.ZH, "rt.ui.tb.mirror"), "ZH toolbox mirror == 镜");
			checkEq("乱", MenuI18n.t(MenuI18n.UiLanguage.ZH, "rt.ui.tb.random"), "ZH toolbox random == 乱");
			checkEq("组", MenuI18n.t(MenuI18n.UiLanguage.ZH, "rt.ui.tb.group"), "ZH toolbox group == 组");
			checkEq("锁", MenuI18n.t(MenuI18n.UiLanguage.ZH, "rt.ui.tb.lock"), "ZH toolbox lock == 锁");

			// Phase 7J.1 (#1109-#1112): Auto Judge Calibration "IIDX" UI label renamed to "Arcade" across EN/ZH/JA
			checkEq("Arcade", MenuI18n.t(MenuI18n.UiLanguage.EN, "hotkey.cal.iidx"), "EN hotkey.cal.iidx == Arcade");
			checkEq("Arcade", MenuI18n.t(MenuI18n.UiLanguage.ZH, "hotkey.cal.iidx"), "ZH hotkey.cal.iidx == Arcade");
			checkEq("Arcade", MenuI18n.t(MenuI18n.UiLanguage.JA, "hotkey.cal.iidx"), "JA hotkey.cal.iidx == Arcade");
			check(!"IIDX".equals(enProps.getProperty("hotkey.cal.iidx"))
					&& !"IIDX".equals(zhProps.getProperty("hotkey.cal.iidx"))
					&& !"IIDX".equals(jaProps.getProperty("hotkey.cal.iidx")),
					"hotkey.cal.iidx must not be IIDX in any bundle");
			{
				MainController calMain = allocate(MainController.class);
				PlayerConfig calPlayer = new PlayerConfig();
				calPlayer.setNotesDisplayTimingAutoAdjust(true);
				calPlayer.setAutoJudgeCalibrationMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX);
				set(calMain, MainController.class, "player", calPlayer);
				MenuI18n.UiLanguage prevActiveLang = MenuI18n.getActive();
				try {
					HotkeyMenuController hkCal = new HotkeyMenuController(calMain);
					checkEq(PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX, hkCal.getAutoJudgeCalibrationMode(),
							"persisted int value AUTO_JUDGE_CALIBRATION_IIDX (2) preserved");
					for (MenuI18n.UiLanguage lang : MenuI18n.UiLanguage.values()) {
						MenuI18n.syncActive(lang);
						checkEq("Arcade", hkCal.getAutoJudgeCalibrationModeLabel(),
								"getAutoJudgeCalibrationModeLabel() == Arcade in " + lang);
					}
					hkCal.updateHint(PlayHotkeyAction.TOGGLE_AUTO_JUDGE_CALIBRATION, 1000L);
					checkEq("AUTO ADJUST    Arcade", hkCal.hintAt(1000L),
							"HotkeyMenuController HUD hint for AUTO_JUDGE_CALIBRATION_IIDX == 'AUTO ADJUST    Arcade'");
				} finally {
					MenuI18n.syncActive(prevActiveLang);
				}
			}

			Path vlGothicPath = Path.of("font", "VL-Gothic-Regular.ttf");
			check(Files.isRegularFile(vlGothicPath), "font/VL-Gothic-Regular.ttf must exist in repo");
			Font vlGothic = Font.createFont(Font.TRUETYPE_FONT, vlGothicPath.toFile());

			Pattern otherFormatSpec = Pattern.compile("%(?!%)(?:\\d+\\$)?[\\-+#0,(]*\\d*(?:\\.\\d+)?[sdfoxXeEgGaAcbBhH]");
			for (String key : enKeys) {
				String enVal = enProps.getProperty(key);
				String jaVal = jaProps.getProperty(key);
				String zhVal = zhProps.getProperty(key);
				check(enVal != null && !enVal.isBlank(), "EN key must be non-blank: " + key);
				check(jaVal != null && !jaVal.isBlank(), "JA key must be non-blank: " + key);
				check(zhVal != null && !zhVal.isBlank(), "ZH key must be non-blank: " + key);

				// Zero stray %% in parameterless keys (values without any other format specifier)
				if (enVal.contains("%%")) {
					check(otherFormatSpec.matcher(enVal).find(),
							"EN parameterless key contains stray %% (will render literally in t()): " + key + "=" + enVal);
				}
				if (jaVal.contains("%%")) {
					check(otherFormatSpec.matcher(jaVal).find(),
							"JA parameterless key contains stray %% (will render literally in t()): " + key + "=" + jaVal);
				}
				if (zhVal.contains("%%")) {
					check(otherFormatSpec.matcher(zhVal).find(),
							"ZH parameterless key contains stray %% (will render literally in t()): " + key + "=" + zhVal);
				}

				// Format placeholder parity across EN, JA, and ZH
				java.util.List<String> enSpecs = extractFormatSpecs(enVal, otherFormatSpec);
				java.util.List<String> jaSpecs = extractFormatSpecs(jaVal, otherFormatSpec);
				java.util.List<String> zhSpecs = extractFormatSpecs(zhVal, otherFormatSpec);
				checkEq(enSpecs, jaSpecs, "JA format placeholders must match EN for key: " + key);
				checkEq(enSpecs, zhSpecs, "ZH format placeholders must match EN for key: " + key);

				// Zero CJK in EN bundle except menu.lang.pref.ja=日本語 and menu.lang.pref.zh=中文
				if ("menu.lang.pref.ja".equals(key)) {
					checkEq("日本語", enVal, "menu.lang.pref.ja must be 日本語");
				} else if ("menu.lang.pref.zh".equals(key)) {
					checkEq("中文", enVal, "menu.lang.pref.zh must be 中文");
				} else {
					check(!containsCjkOrKana(enVal), "EN bundle key must not contain CJK/Kana: " + key + "=" + enVal);
				}

				// Zero missing VL-Gothic-Regular.ttf glyphs across ALL EN and JA strings!
				int badEn = vlGothic.canDisplayUpTo(enVal);
				check(badEn == -1, "VL-Gothic missing glyph in EN key " + key + " at index " + badEn
						+ " (char='" + (badEn >= 0 ? enVal.charAt(badEn) : ' ') + "'): " + enVal);
				int badJa = vlGothic.canDisplayUpTo(jaVal);
				check(badJa == -1, "VL-Gothic missing glyph in JA key " + key + " at index " + badJa
						+ " (char='" + (badJa >= 0 ? jaVal.charAt(badJa) : ' ') + "'): " + jaVal);
			}

			// Every CoreVisualSettings.Tune constant maps to hotkey.tune.<NAME> in EN, JA, and ZH!
			for (CoreVisualSettings.Tune tune : CoreVisualSettings.Tune.values()) {
				String tuneKey = "hotkey.tune." + tune.name();
				check(enKeys.contains(tuneKey) && jaKeys.contains(tuneKey) && zhKeys.contains(tuneKey),
						"missing bundle key for CoreVisualSettings.Tune: " + tuneKey);
				String enTuneVal = MenuI18n.t(MenuI18n.UiLanguage.EN, tuneKey);
				check(!enTuneVal.equals(tuneKey) && !enTuneVal.isBlank() && !containsCjkOrKana(enTuneVal),
						"EN hotkey.tune." + tune.name() + " must be clean non-CJK: " + enTuneVal);
				String zhTuneVal = MenuI18n.t(MenuI18n.UiLanguage.ZH, tuneKey);
				check(!zhTuneVal.equals(tuneKey) && !zhTuneVal.isBlank(),
						"ZH hotkey.tune." + tune.name() + " must be non-blank: " + zhTuneVal);
			}

			passedSections++;
		} finally {
			MenuI18n.syncActive(savedActive);
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 10: Phase 7F.3 HiDPI Scaling, textInputActive Nav Guard & NumericInput Headless Contract
	// ============================================================================================

	private static void testSection10Phase7F3HiDpiScalingTextInputGuardAndNumericInput() throws Exception {
		// 1) InGameMenuOverlay.framebufferDensity & computeRasterScale
		checkFloat(1.0f, InGameMenuOverlay.framebufferDensity(1280, 720, 1280, 720), "density 1280x720 @1x");
		checkFloat(1.0f, InGameMenuOverlay.computeRasterScale(1280, 720, 1280, 720), "rasterScale 1280x720 @1x");
		checkFloat(1.0f, InGameMenuOverlay.framebufferDensity(1920, 1080, 1920, 1080), "density 1920x1080 @1x");
		checkFloat(1.2f, InGameMenuOverlay.computeRasterScale(1920, 1080, 1920, 1080), "rasterScale 1920x1080 @1x");
		checkFloat(1.5f, InGameMenuOverlay.framebufferDensity(1920, 1080, 2880, 1620), "density 1920x1080 @1.5x");
		checkFloat(1.8f, InGameMenuOverlay.computeRasterScale(1920, 1080, 2880, 1620), "rasterScale 1920x1080 @1.5x");
		checkFloat(2.0f, InGameMenuOverlay.framebufferDensity(1920, 1080, 3840, 2160), "density 1920x1080 @2x");
		checkFloat(2.4f, InGameMenuOverlay.computeRasterScale(1920, 1080, 3840, 2160), "rasterScale 1920x1080 @2x");
		checkFloat(1.0f, InGameMenuOverlay.framebufferDensity(0, 720, 1280, 720), "density non-positive guard");
		checkFloat(4.0f, InGameMenuOverlay.framebufferDensity(1000, 1000, 6000, 6000), "density capped at 4.0f");
		checkFloat(3.5f, InGameMenuOverlay.computeRasterScale(3840, 2160, 15360, 8640), "rasterScale capped at 3.5f");

		// 2) InGameMenuState.pollPrePlayNavigation returns NONE when isTextInputActive() == true
		InGameMenuState navState = new InGameMenuState();
		navState.openModal(false);
		BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new PlayerConfig().getMode7().getKeyboardConfig());
		boolean[] keyStates = new boolean[BMSPlayerInputProcessor.KEYSTATE_SIZE];
		long[] keyTimes = new long[BMSPlayerInputProcessor.KEYSTATE_SIZE];
		keyStates[0] = true; // White key 1 -> CONFIRM when textInputActive == false
		keyTimes[0] = 100L;
		set(input, BMSPlayerInputProcessor.class, "keystate", keyStates);
		set(input, BMSPlayerInputProcessor.class, "time", keyTimes);
		navState.setTextInputActive(true);
		check(navState.isTextInputActive(), "textInputActive must be true while menu is open");
		checkEq(InGameMenuState.PrePlayNavAction.NONE,
				navState.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1_000L),
				"pollPrePlayNavigation must return NONE while textInputActive is true");
		checkEq(EscLayerResult.IGNORED_TEXT_INPUT,
				navState.resolveEscPress(false, false, false, false, null, null, null, null),
				"resolveEscPress must return IGNORED_TEXT_INPUT while textInputActive is true");
		navState.setTextInputActive(false);
		check(!navState.isTextInputActive(), "textInputActive cleared");
		checkEq(InGameMenuState.PrePlayNavAction.CONFIRM,
				navState.pollPrePlayNavigation(input, Mode.BEAT_7K, false, 1_100L),
				"pollPrePlayNavigation resumes normal CONFIRM once textInputActive is false");
		navState.close();

		// 3) MenuWidgets.NumericInput headless contract (commit, displayScale=100, negative, clamp, ESC cancel, disabled)
		com.badlogic.gdx.Files prevFiles = Gdx.files;
		Gdx.files = (com.badlogic.gdx.Files) Proxy.newProxyInstance(
				com.badlogic.gdx.Files.class.getClassLoader(),
				new Class<?>[] { com.badlogic.gdx.Files.class },
				(proxy, method, args) -> null);
		try {
			MenuTheme theme = createHeadlessMenuTheme();
			MenuWidgets.cancelAllNumericEdits();
			check(!MenuWidgets.isAnyNumericEditing(), "clean initial NumericInput state");

			// 3a) Integer commit + onEditStateChanged lifecycle
			final double[] committed = { Double.NaN };
			final List<Boolean> editEvents = new java.util.ArrayList<>();
			MenuWidgets.NumericInput intInput = new MenuWidgets.NumericInput(
					theme, 100, 3000, false, false, 1.0, "500 ms", () -> "500",
					v -> committed[0] = v, editEvents::add);
			intInput.enterEdit();
			check(intInput.isEditing() && MenuWidgets.isAnyNumericEditing(), "intInput editing active");
			fireNumericKeys(intInput, "467", Keys.ENTER);
			check(!intInput.isEditing() && !MenuWidgets.isAnyNumericEditing(), "intInput exited editing on ENTER");
			checkDouble(467.0, committed[0], "intInput committed 467");
			checkEq(List.of(Boolean.TRUE, Boolean.FALSE), editEvents, "edit state transitions TRUE -> FALSE");

			// 3b) Decimal percentage (displayScale = 100.0): typing "30.5" -> commits 0.305; clamping >100% -> 1.0
			committed[0] = Double.NaN;
			MenuWidgets.NumericInput pctInput = new MenuWidgets.NumericInput(
					theme, 0.0, 1.0, true, false, 100.0, "20.0%", () -> "20.0",
					v -> committed[0] = v);
			pctInput.enterEdit();
			fireNumericKeys(pctInput, "30.5", Keys.ENTER);
			checkDouble(0.305, committed[0], "displayScale=100 decimal commit 30.5 -> 0.305");
			pctInput.enterEdit();
			fireNumericKeys(pctInput, "150", Keys.ENTER);
			checkDouble(1.0, committed[0], "displayScale=100 clamps 150% -> 1.0");
			pctInput.enterEdit();
			fireNumericKeys(pctInput, "-5", Keys.ENTER); // allowNegative=false ignores '-' -> parses "5" -> 0.05
			checkDouble(0.05, committed[0], "allowNegative=false ignores minus sign");

			// 3c) Signed negative input + lower/upper clamp
			committed[0] = Double.NaN;
			MenuWidgets.NumericInput signedInput = new MenuWidgets.NumericInput(
					theme, -200, 200, false, true, 1.0, "0 ms", () -> "0",
					v -> committed[0] = v);
			signedInput.enterEdit();
			fireNumericKeys(signedInput, "-12", Keys.ENTER);
			checkDouble(-12.0, committed[0], "signed commit -12");
			signedInput.enterEdit();
			fireNumericKeys(signedInput, "-999", Keys.ENTER);
			checkDouble(-200.0, committed[0], "signed clamps -999 -> -200");

			// 3d) ESCAPE cancel must NOT invoke onCommit
			committed[0] = 42.0;
			signedInput.enterEdit();
			fireNumericKeys(signedInput, "123", Keys.ESCAPE);
			check(!signedInput.isEditing() && !MenuWidgets.isAnyNumericEditing(), "ESCAPE exits edit mode");
			checkDouble(42.0, committed[0], "ESCAPE cancel must NOT commit typed text");

			// 3e) Disabled guard blocks enterEdit and cancels active edit
			signedInput.enterEdit();
			check(signedInput.isEditing(), "re-entered edit before disable");
			signedInput.updateDisplay("42 ms", true, theme.secondary);
			check(!signedInput.isEditing() && !MenuWidgets.isAnyNumericEditing(), "disabling cancels active edit");
			signedInput.enterEdit();
			check(!signedInput.isEditing() && !MenuWidgets.isAnyNumericEditing(), "disabled NumericInput ignores enterEdit");

			passedSections++;
		} finally {
			MenuWidgets.cancelAllNumericEdits();
			Gdx.files = prevFiles;
		}
	}

	// ============================================================================================
	// Section 11: Phase 7F.4 ESC Menu Scoring Rules, Select Rival & Target Controller
	// ============================================================================================

	private static void testSection11Phase7F4ScoringRulesSelectRivalAndTargetController() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7f4-sec11-");
		MenuI18n.UiLanguage savedLang = MenuI18n.getActive();
		try {
			MenuI18n.syncActive(MenuI18n.UiLanguage.EN);
			try (Fixture fx = new Fixture(tempDir, "ScoringUser")) {
				PrimaryScoreDataCache primaryCache = new PrimaryScoreDataCache(fx.pda, fx.playerConfig);
				VirtualOppositeRuleScoreCache virtualCache = new VirtualOppositeRuleScoreCache(fx.pda, fx.playerConfig, primaryCache);
				RivalDataAccessor rivals = new RivalDataAccessor();
				rivals.bindLocalOppositeRuleRival(fx.playerConfig, virtualCache);
				set(fx.main, MainController.class, "rivals", rivals);
				set(fx.selector, MusicSelector.class, "scorecache", primaryCache);
				set(fx.selector, MusicSelector.class, "manager", null); // avoid BarRenderer in headless test
				fx.main.refreshTargetList();

				InGameMenuController menu = fx.menuController;
				menu.setMenuLanguage("EN");

				// 1) isLr2Mode / setLr2Mode / toggleLr2Mode + persistence
				check(!menu.isLr2Mode(), "lr2Mode starts false");
				check(menu.setLr2Mode(true) && menu.isLr2Mode() && fx.playerConfig.isLr2Mode(), "setLr2Mode(true)");
				check(menu.setLr2Mode(true) && menu.isLr2Mode(), "setLr2Mode(true) idempotent succeeds");
				check(menu.toggleLr2Mode() && !menu.isLr2Mode() && !fx.playerConfig.isLr2Mode(), "toggleLr2Mode() -> false");

				// 2) isSyncScoring / setSyncScoring / toggleSyncScoring + auto-enable virtual rival + target reset to MAX
				check(!menu.isSyncScoring(), "syncScoring starts false");
				check(menu.setSyncScoring(true) && menu.isSyncScoring() && fx.playerConfig.isSyncScoring(), "setSyncScoring(true)");
				check(fx.selector.isVirtualOppositeRuleRivalActive(),
						"enabling syncScoring via ESC menu auto-enables virtual rival on MusicSelector");

				// Step target until LOCAL_OPPOSITE_RULE is selected
				boolean reachedLocalOpp = false;
				for (int i = 0; i < 32; i++) {
					if (TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID.equals(fx.playerConfig.getTargetid())) {
						reachedLocalOpp = true;
						break;
					}
					check(menu.stepTarget(1), "stepTarget(+1) succeeds");
				}
				check(reachedLocalOpp, "stepTarget(+1) reaches LOCAL_OPPOSITE_RULE when syncScoring=true");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_LR2, menu.getActiveTargetLabel(),
						"getActiveTargetLabel() returns LOCAL (LR2) under BEATORAJA primary");
				check(menu.setLr2Mode(true), "switch to LR2 primary");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, menu.getActiveTargetLabel(),
						"getActiveTargetLabel() returns LOCAL (beatoraja) under LR2 primary");

				// Disabling syncScoring resets LOCAL_OPPOSITE_RULE target back to "MAX" & clears virtual rival!
				check(menu.toggleSyncScoring() && !menu.isSyncScoring(), "toggleSyncScoring() -> false");
				checkEq("MAX", fx.playerConfig.getTargetid(),
						"disabling syncScoring resets LOCAL_OPPOSITE_RULE targetid back to MAX");
				check(fx.selector.getRival() == null && !fx.selector.isVirtualOppositeRuleRivalActive(),
						"disabling syncScoring clears virtual rival");

				// 3) canSwitchSelectRival / getActiveSelectRivalLabel / stepSelectRival (+1 / -1)
				check(menu.canSwitchSelectRival(), "canSwitchSelectRival true in MusicSelector");
				checkEq(MenuI18n.t(MenuI18n.UiLanguage.EN, "menu.profile.rivalNone"), menu.getActiveSelectRivalLabel(),
						"rival label == None when no rival selected");

				check(menu.setSyncScoring(true), "re-enable syncScoring");
				checkEq(VirtualOppositeRuleScoreCache.LABEL_BEATORAJA, menu.getActiveSelectRivalLabel(),
						"virtual rival auto-selected -> LOCAL (beatoraja) under LR2 primary");
				check(menu.stepSelectRival(1), "stepSelectRival(+1) Virtual -> None");
				check(fx.selector.getRival() == null, "rival cleared to None");
				check(menu.stepSelectRival(-1), "stepSelectRival(-1) None -> Virtual");
				check(fx.selector.isVirtualOppositeRuleRivalActive(), "stepSelectRival(-1) wraps back to Virtual");

				// Outside MusicSelector (e.g., BMSPlayer): canSwitchSelectRival == false & label == Select only
				set(fx.main, MainController.class, "current", fx.player);
				check(!menu.canSwitchSelectRival(), "canSwitchSelectRival false during BMSPlayer");
				checkEq(MenuI18n.t(MenuI18n.UiLanguage.EN, "menu.profile.rivalSelectOnly"), menu.getActiveSelectRivalLabel(),
						"rival label shows select-only outside MusicSelector");
				check(!menu.stepSelectRival(1), "stepSelectRival refuses outside MusicSelector");

				// Disk-write rollback on setLr2Mode / setSyncScoring / stepTarget
				set(fx.main, MainController.class, "current", fx.selector);
				Path blocker = tempDir.resolve("scoring-disk-blocker");
				Files.writeString(blocker, "blocker");
				fx.config.setPlayerpath(blocker.toString());
				boolean beforeLr2 = fx.playerConfig.isLr2Mode();
				check(!menu.setLr2Mode(!beforeLr2) && fx.playerConfig.isLr2Mode() == beforeLr2,
						"setLr2Mode rolls back on disk failure");
				boolean beforeSync = fx.playerConfig.isSyncScoring();
				check(!menu.setSyncScoring(!beforeSync) && fx.playerConfig.isSyncScoring() == beforeSync,
						"setSyncScoring rolls back on disk failure");
				String beforeTarget = fx.playerConfig.getTargetid();
				check(!menu.stepTarget(1) && beforeTarget.equals(fx.playerConfig.getTargetid()),
						"stepTarget rolls back on disk failure");

				passedSections++;
			}
		} finally {
			MenuI18n.syncActive(savedLang);
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 12: Phase 7F.6 Lossless 5:3 Green Number & Native KeyConfigMenuController
	// ============================================================================================

	private static void testSection12Phase7F6GreenNumberAndKeyConfigMenuController() throws Exception {
		// 12A. Exhaustive lossless 5:3 Green Number round-trip (1..6000) + spot checks
		for (int gn = InGameMenuController.GREEN_NUMBER_MIN; gn <= InGameMenuController.GREEN_NUMBER_MAX; gn++) {
			int dur = InGameMenuController.greenNumberToDuration(gn);
			int back = InGameMenuController.durationToGreenNumber(dur);
			checkEq(gn, back, "lossless 5:3 Green Number round-trip failed for gn=" + gn + " (dur=" + dur + ")");
		}
		checkEq(467, InGameMenuController.greenNumberToDuration(280), "GN 280 -> 467ms");
		checkEq(280, InGameMenuController.durationToGreenNumber(467), "467ms -> GN 280");
		checkEq(469, InGameMenuController.greenNumberToDuration(281), "GN 281 -> 469ms");
		checkEq(281, InGameMenuController.durationToGreenNumber(469), "469ms -> GN 281");
		checkEq(484, InGameMenuController.greenNumberToDuration(290), "GN 290 -> 484ms");
		checkEq(290, InGameMenuController.durationToGreenNumber(484), "484ms -> GN 290");
		checkEq(500, InGameMenuController.greenNumberToDuration(300), "GN 300 -> 500ms");
		checkEq(300, InGameMenuController.durationToGreenNumber(500), "500ms -> GN 300");
		checkEq(2, InGameMenuController.greenNumberToDuration(1), "GN 1 -> 2ms");
		checkEq(1, InGameMenuController.durationToGreenNumber(2), "2ms -> GN 1");
		checkEq(10000, InGameMenuController.greenNumberToDuration(6000), "GN 6000 -> 10000ms");
		checkEq(6000, InGameMenuController.durationToGreenNumber(10000), "10000ms -> GN 6000");

		Path tempDir = Files.createTempDirectory("phase7f6-sec12-");
		MenuI18n.UiLanguage savedLang = MenuI18n.getActive();
		try {
			MenuI18n.syncActive(MenuI18n.UiLanguage.EN);
			try (Fixture fx = new Fixture(tempDir, "KeyCfgUser")) {
				InGameMenuController menu = fx.menuController;
				menu.setMenuLanguage("EN");

				// 12B. formatSettingValue / computeSteppedValue / preset summary for Green Number
				checkEq("280", menu.formatSettingValue(PlaySettingKey.DURATION, 467), "formatSettingValue(467) == 280 (no ms)");
				checkEq("290", menu.formatSettingValue(PlaySettingKey.DURATION, 484), "formatSettingValue(484) == 290 (no ms)");
				checkEq("300", menu.formatSettingValue(PlaySettingKey.DURATION, 500), "formatSettingValue(500) == 300 (no ms)");
				check(!menu.formatSettingValue(PlaySettingKey.DURATION, 467).contains("ms"), "no ms unit in Green Number format");

				Method stepMethod = InGameMenuController.class.getDeclaredMethod(
						"computeSteppedValue", PlaySettingKey.class, Object.class, int.class);
				stepMethod.setAccessible(true);
				checkEq(492, stepMethod.invoke(menu, PlaySettingKey.DURATION, 500, -1),
						"computeSteppedValue(500, -1) -> GN 295 -> 492ms");
				checkEq(509, stepMethod.invoke(menu, PlaySettingKey.DURATION, 500, 1),
						"computeSteppedValue(500, +1) -> GN 305 -> 509ms");

				// Preset summary shows "GN 280" for duration = 467 (not "GN 467")
				fx.playerConfig.getMode7().getPlayconfig().setDuration(467);
				check(menu.savePreset(0, "GNTest"), "savePreset for Green Number summary");
				String presetSummary = menu.getPresetRows().get(0).summary();
				check(presetSummary.contains("GN 280") && !presetSummary.contains("GN 467"),
						"Preset summary must show GN 280 for duration=467, got: " + presetSummary);

				// 12C. KeyConfigMenuController + Dual-Device Persistence + Validation + Rollback + Shortcuts + PreviewGuard
				PlayModeConfig mode7 = fx.playerConfig.getMode7();
				mode7.getKeyboardConfig().getKeyAssign()[0] = Keys.A;
				mode7.getController()[0].setName("TestCtrl");
				mode7.getController()[0].getKeyAssign()[0] = 0;
				mode7.getMidiConfig().getKeys()[0] = new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60);

				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(mode7.getKeyboardConfig());
				BMControllerInputProcessor mockCtrl = new BMControllerInputProcessor(
						input, "TestCtrl", null, mode7.getController()[0]);
				set(mockCtrl, BMControllerInputProcessor.class, "enabled", true);
				set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { mockCtrl });
				MidiInputProcessor mockMidi = new MidiInputProcessor(input);
				set(input, BMSPlayerInputProcessor.class, "midiinput", mockMidi);
				set(fx.main, MainController.class, "input", input);
				KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();

				// SystemSettingsController.openKeyConfiguration() opens View.KEY_CONFIG natively when InGameMenuState is open
				fx.menuState.openModal(false);
				SystemSettingsController sys = fx.main.getSystemSettingsController();
				check(sys.canOpenKeyConfiguration(), "canOpenKeyConfiguration true in MusicSelector");
				check(sys.openKeyConfiguration(), "openKeyConfiguration succeeds natively");
				checkEq(View.KEY_CONFIG, menu.getCurrentView(), "openKeyConfiguration opens View.KEY_CONFIG");

				KeyConfigMenuController kc = menu.getKeyConfigMenuController();
				checkEq(Mode.BEAT_7K, kc.getActiveMode(), "KeyConfigMenuController opens on Mode.BEAT_7K");
				checkEq("7 KEYS", kc.getModeLabel(), "KeyConfigMenuController opens on 7 KEYS (NOT 5 KEYS)");

				// Bind Keyboard lane 0 -> Keys.Z via capture; Controller 1 (0) and MIDI (NOTE 60) MUST survive!
				check(kc.startCapture(0, KeyConfigMenuController.DeviceSlot.ALL), "startCapture lane 0 ALL");
				check(kc.isCapturingKey() && kc.isCapturingAny(), "capturingKey active");
				kb.setLastPressedKey(Keys.Z);
				check(kc.pollCapture(), "pollCapture assigns Keyboard lane 0 = Z");
				check(!kc.isCapturingAny() && !kc.isStatusError(), "capture finished cleanly");
				checkEq(Keys.Z, mode7.getKeyboardConfig().getKeyAssign()[0], "KB lane 0 == Z");
				checkEq(0, mode7.getController()[0].getKeyAssign()[0], "Controller 1 lane 0 preserved (0)");
				check(mode7.getMidiConfig().getKeys()[0] != null && mode7.getMidiConfig().getKeys()[0].value == 60,
						"MIDI lane 0 preserved (Note 60)");

				// Bind Controller 1 lane 0 -> button 1 via capture; Keyboard (Z) and MIDI (NOTE 60) MUST survive!
				check(kc.startCapture(0, KeyConfigMenuController.DeviceSlot.CONTROLLER_1), "startCapture lane 0 CTRL1");
				mockCtrl.setLastPressedButton(1);
				check(kc.pollCapture(), "pollCapture assigns Controller 1 lane 0 = 1");
				checkEq(Keys.Z, mode7.getKeyboardConfig().getKeyAssign()[0], "KB lane 0 preserved (Z)");
				checkEq(1, mode7.getController()[0].getKeyAssign()[0], "Controller 1 lane 0 == 1");
				check(mode7.getMidiConfig().getKeys()[0] != null && mode7.getMidiConfig().getKeys()[0].value == 60,
						"MIDI lane 0 preserved (Note 60)");

				// PlayerConfig.validate() + JSON round-trip + BMSPlayerInputProcessor.setPlayConfig preserve all 3 devices!
				fx.playerConfig.validate();
				checkEq(Keys.Z, mode7.getKeyboardConfig().getKeyAssign()[0], "validate() preserves KB Z");
				checkEq(1, mode7.getController()[0].getKeyAssign()[0], "validate() preserves CTRL1 #1");
				check(mode7.getMidiConfig().getKeys()[0] != null && mode7.getMidiConfig().getKeys()[0].value == 60,
						"validate() preserves MIDI 60");

				Json json = new Json();
				PlayerConfig reloaded = json.fromJson(PlayerConfig.class, json.toJson(fx.playerConfig));
				reloaded.validate();
				PlayModeConfig rMode7 = reloaded.getMode7();
				checkEq(Keys.Z, rMode7.getKeyboardConfig().getKeyAssign()[0], "JSON round-trip preserves KB Z");
				checkEq(1, rMode7.getController()[0].getKeyAssign()[0], "JSON round-trip preserves CTRL1 #1");
				check(rMode7.getMidiConfig().getKeys()[0] != null && rMode7.getMidiConfig().getKeys()[0].value == 60,
						"JSON round-trip preserves MIDI 60");

				input.setPlayConfig(mode7);
				checkEq(Keys.Z, mode7.getKeyboardConfig().getKeyAssign()[0], "setPlayConfig does NOT wipe KB Z");
				checkEq(1, mode7.getController()[0].getKeyAssign()[0], "setPlayConfig does NOT wipe CTRL1 #1");
				check(mode7.getMidiConfig().getKeys()[0] != null && mode7.getMidiConfig().getKeys()[0].value == 60,
						"setPlayConfig does NOT wipe MIDI 60");

				// clearSlot(0, KEYBOARD) clears ONLY Keyboard while keeping Controller 1 + MIDI intact
				check(kc.clearSlot(0, KeyConfigMenuController.DeviceSlot.KEYBOARD), "clearSlot(0, KEYBOARD)");
				checkEq(-1, mode7.getKeyboardConfig().getKeyAssign()[0], "KB lane 0 cleared to -1");
				checkEq(1, mode7.getController()[0].getKeyAssign()[0], "CTRL1 lane 0 intact after KB clear");
				check(mode7.getMidiConfig().getKeys()[0] != null && mode7.getMidiConfig().getKeys()[0].value == 60,
						"MIDI lane 0 intact after KB clear");

				// Re-bind KB lane 0 = Z, then verify validation rejection (Keys.ESCAPE direct + Keys.ENTER / shortcut conflict)
				check(kc.startCapture(0, KeyConfigMenuController.DeviceSlot.KEYBOARD), "re-arm KB lane 0");
				kb.setLastPressedKey(Keys.Z);
				check(kc.pollCapture(), "re-assigned KB lane 0 = Z");
				check(KeyConfiguration.validateKeyboardAssignment(fx.playerConfig, mode7.getKeyboardConfig(), 0, Keys.ESCAPE) != null,
						"validateKeyboardAssignment rejects Keys.ESCAPE");

				check(kc.startCapture(0, KeyConfigMenuController.DeviceSlot.KEYBOARD), "arm KB lane 0 for reserved key rejection");
				kb.setLastPressedKey(Keys.ENTER);
				check(kc.pollCapture(), "pollCapture processes rejected ENTER");
				check(kc.isStatusError() && mode7.getKeyboardConfig().getKeyAssign()[0] == Keys.Z,
						"reserved key sets statusError and preserves prior Z binding");

				int screenshotKey = KeyboardShortcut.key(fx.playerConfig.getShortcutBinding(KeyboardShortcut.SAVE_SCREENSHOT));
				kb.setLastPressedKey(screenshotKey);
				check(kc.pollCapture(), "pollCapture processes shortcut-conflicting key");
				check(kc.isStatusError() && mode7.getKeyboardConfig().getKeyAssign()[0] == Keys.Z,
						"global shortcut conflict sets statusError and preserves prior Z binding");

				// ESC while capturing cancels capture and keeps View.KEY_CONFIG open; next back leaves KEY_CONFIG
				check(kc.isCapturingKey(), "still capturing after rejected key");
				checkEq(EscLayerResult.NONE, menu.handleBackAction(), "1st back while capturing cancels capture (NONE)");
				check(!kc.isCapturingAny() && menu.getCurrentView() == View.KEY_CONFIG,
						"1st back cancels capture and keeps View.KEY_CONFIG open");
				menu.handleBackAction();
				check(menu.getCurrentView() != View.KEY_CONFIG, "2nd back leaves View.KEY_CONFIG");

				// Re-open View.KEY_CONFIG and test Shortcuts tab: bind, conflict, disable, restore default, reset all
				menu.openView(View.KEY_CONFIG);
				kc.setActiveTab(KeyConfigMenuController.Tab.SHORTCUTS);
				checkEq(KeyConfigMenuController.Tab.SHORTCUTS, kc.getActiveTab(), "switched to SHORTCUTS tab");
				int scIdx = 0; // SEARCH (or first shortcut)
				KeyboardShortcut sc0 = kc.getShortcutRows().get(scIdx).shortcut();
				KeyboardShortcut sc1 = kc.getShortcutRows().get(1).shortcut();
				int origSc0 = fx.playerConfig.getShortcutBinding(sc0);
				int sc1Binding = fx.playerConfig.getShortcutBinding(sc1);

				check(kc.startShortcutCapture(scIdx) && kc.isCapturingShortcut(), "startShortcutCapture");
				kb.setLastPressedKey(Keys.U);
				set(kb, KeyBoardInputProcesseor.class, "lastPressedModifiers", 0);
				check(kc.pollCapture(), "bind shortcut 0 -> U");
				checkEq(KeyboardShortcut.chord(Keys.U, 0), fx.playerConfig.getShortcutBinding(sc0), "shortcut 0 updated to U");

				// Conflict detection when binding shortcut 0 to shortcut 1's active binding
				check(kc.startShortcutCapture(scIdx), "arm shortcut 0 for conflict check");
				kb.setLastPressedKey(KeyboardShortcut.key(sc1Binding));
				set(kb, KeyBoardInputProcesseor.class, "lastPressedModifiers", KeyboardShortcut.modifiers(sc1Binding));
				check(kc.pollCapture(), "pollCapture detects shortcut conflict");
				check(kc.isStatusError() && fx.playerConfig.getShortcutBinding(sc0) == KeyboardShortcut.chord(Keys.U, 0),
						"shortcut conflict sets statusError and keeps U");
				kc.cancelCapture();

				check(kc.disableShortcut(scIdx) && fx.playerConfig.getShortcutBinding(sc0) == KeyboardShortcut.DISABLED,
						"disableShortcut sets DISABLED");
				check(kc.restoreShortcutDefault(scIdx) && fx.playerConfig.getShortcutBinding(sc0) == origSc0,
						"restoreShortcutDefault restores default");
				check(kc.disableShortcut(scIdx), "disable before resetAll");
				check(kc.resetAllShortcuts() && fx.playerConfig.getShortcutBinding(sc0) == origSc0,
						"resetAllShortcuts restores all defaults");

				// Save failure rollback restores previous binding cleanly
				kc.setActiveTab(KeyConfigMenuController.Tab.PLAY_KEYS);
				String origPlayerPath = fx.config.getPlayerpath();
				Path blocker = tempDir.resolve("kc-disk-blocker");
				Files.writeString(blocker, "blocker");
				fx.config.setPlayerpath(blocker.toString());
				check(!kc.clearSlot(0, KeyConfigMenuController.DeviceSlot.KEYBOARD), "clearSlot fails on disk blocker");
				check(kc.isStatusError() && mode7.getKeyboardConfig().getKeyAssign()[0] == Keys.Z,
						"disk failure rolls back KB lane 0 to Z");
				fx.config.setPlayerpath(origPlayerPath);

				// PreviewGuard blocks writes safely
				PreviewSandbox previewSandbox = new PreviewSandbox();
				PreviewGuard.run(previewSandbox, () -> {
					check(!kc.clearSlot(0, KeyConfigMenuController.DeviceSlot.KEYBOARD), "PreviewGuard blocks clearSlot");
					check(kc.isStatusError() && mode7.getKeyboardConfig().getKeyAssign()[0] == Keys.Z,
							"PreviewGuard keeps KB lane 0 = Z");
				});

				// SystemSettingsController.openKeyConfiguration() disabled during BMSPlayer
				set(fx.main, MainController.class, "current", fx.player);
				check(!sys.canOpenKeyConfiguration() && !sys.openKeyConfiguration(),
						"openKeyConfiguration disabled during BMSPlayer");

				fx.menuState.close();
				passedSections++;
			}
		} finally {
			MenuI18n.syncActive(savedLang);
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 13: Phase 7G PlaySettingsPage, Root Quick-Speed Drawer, hasAnySessionOverrides, Symbol 24..29
	// ============================================================================================

	private static void testSection13Phase7GPlaySettingsPagesRootQuickSpeedAndIcons() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7g-sec13-");
		try (Fixture fx = new Fixture(tempDir, "Phase7GUser")) {
			InGameMenuController menu = fx.menuController;
			InGameMenuState state = fx.menuState;
			set(fx.main, MainController.class, "current", fx.selector);

			// 13A. MenuTheme.Symbol exact ordinals 24..33 (total 34 incl. Wave 1 geometric drawer/chevron icons)
			MenuTheme.Symbol[] syms = MenuTheme.Symbol.values();
			checkEq(34, syms.length, "MenuTheme.Symbol must have exactly 34 icons (0..33)");
			checkEq(24, MenuTheme.Symbol.SPEED.ordinal(), "Symbol.SPEED ordinal == 24");
			checkEq(25, MenuTheme.Symbol.COVER_TOP.ordinal(), "Symbol.COVER_TOP ordinal == 25");
			checkEq(26, MenuTheme.Symbol.COVER_LIFT.ordinal(), "Symbol.COVER_LIFT ordinal == 26");
			checkEq(27, MenuTheme.Symbol.COVER_HIDDEN.ordinal(), "Symbol.COVER_HIDDEN ordinal == 27");
			checkEq(28, MenuTheme.Symbol.JUDGE_TIMING.ordinal(), "Symbol.JUDGE_TIMING ordinal == 28");
			checkEq(29, MenuTheme.Symbol.OVERRIDE_LAYER.ordinal(), "Symbol.OVERRIDE_LAYER ordinal == 29");
			checkEq(30, MenuTheme.Symbol.CHEVRON_DOWN.ordinal(), "Symbol.CHEVRON_DOWN ordinal == 30");
			checkEq(31, MenuTheme.Symbol.PIN.ordinal(), "Symbol.PIN ordinal == 31");
			checkEq(32, MenuTheme.Symbol.DRAWER_COLLAPSE.ordinal(), "Symbol.DRAWER_COLLAPSE ordinal == 32");
			checkEq(33, MenuTheme.Symbol.DRAWER_EXPAND.ordinal(), "Symbol.DRAWER_EXPAND ordinal == 33");

			// 13B. PlaySettingsPage switching, openPlaySettingsPage, and UP/DOWN auto-sync across all 23 rows (14 + 9)
			state.openModal(false);
			checkEq(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER, menu.getPlaySettingsPage(),
					"default PlaySettingsPage == SPEED_AND_COVER");
			menu.openView(View.PLAY_SETTINGS);
			final int totalPlayRows = PlaySettingKey.values().length;
			checkEq(23, totalPlayRows, "PlaySettingKey.values().length == 23 (14 + 9)");
			checkEq(totalPlayRows, menu.getSettingRows().size(), "total PLAY_SETTINGS rows == 23 (14 + 9)");
			checkEq(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER, menu.getPlaySettingsPage(),
					"PLAY_SETTINGS starts on SPEED_AND_COVER");
			checkEq(0, menu.getFocusedIndex(), "initial focusedIndex == 0");

			menu.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS);
			checkEq(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS, menu.getPlaySettingsPage(),
					"setPlaySettingsPage(JUDGE_AND_CONTROLS)");
			checkEq(14, menu.getFocusedIndex(), "JUDGE_AND_CONTROLS aligns focusedIndex to 14");

			menu.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER);
			checkEq(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER, menu.getPlaySettingsPage(),
					"setPlaySettingsPage(SPEED_AND_COVER)");
			checkEq(0, menu.getFocusedIndex(), "SPEED_AND_COVER aligns focusedIndex to 0");

			// Step DOWN across all 23 rows -> auto-syncs page so focus NEVER lands on a hidden page!
			for (int expectedIdx = 1; expectedIdx < totalPlayRows; expectedIdx++) {
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
				checkEq(expectedIdx, menu.getFocusedIndex(), "DOWN nav focusedIndex == " + expectedIdx);
				InGameMenuController.PlaySettingsPage expectedPage = expectedIdx < 14
						? InGameMenuController.PlaySettingsPage.SPEED_AND_COVER
						: InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS;
				checkEq(expectedPage, menu.getPlaySettingsPage(),
						"DOWN nav auto-synced playSettingsPage at row " + expectedIdx);
			}
			// Step UP back from row 22 -> 0 -> auto-syncs back to SPEED_AND_COVER at row 13!
			for (int expectedIdx = totalPlayRows - 2; expectedIdx >= 0; expectedIdx--) {
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
				checkEq(expectedIdx, menu.getFocusedIndex(), "UP nav focusedIndex == " + expectedIdx);
				InGameMenuController.PlaySettingsPage expectedPage = expectedIdx < 14
						? InGameMenuController.PlaySettingsPage.SPEED_AND_COVER
						: InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS;
				checkEq(expectedPage, menu.getPlaySettingsPage(),
						"UP nav auto-synced playSettingsPage at row " + expectedIdx);
			}

			// openPlaySettingsPage(JUDGE_AND_CONTROLS) from ROOT opens View.PLAY_SETTINGS on Page 2 directly
			menu.openView(View.ROOT);
			menu.openPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS);
			checkEq(View.PLAY_SETTINGS, menu.getCurrentView(), "openPlaySettingsPage opens View.PLAY_SETTINGS");
			checkEq(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS, menu.getPlaySettingsPage(),
					"openPlaySettingsPage lands on JUDGE_AND_CONTROLS");
			checkEq(14, menu.getFocusedIndex(), "openPlaySettingsPage(JUDGE_AND_CONTROLS) focuses row 14");

			// 13C. hasAnySessionOverrides() lifecycle: false -> true after SESSION edit -> false after undoAllSession()
			check(!menu.hasAnySessionOverrides(), "hasAnySessionOverrides() false cleanly before SESSION edit");
			menu.setExplicitEditTarget(SettingTier.SESSION);
			check(menu.setSettingValue(PlaySettingKey.HISPEED, 3.25f), "write HISPEED to SESSION tier");
			check(menu.hasAnySessionOverrides(), "hasAnySessionOverrides() true after SESSION edit");
			check(menu.undoAllSession(), "undoAllSession() clears SESSION overrides");
			check(!menu.hasAnySessionOverrides(), "hasAnySessionOverrides() false after undoAllSession()");
			menu.setExplicitEditTarget(null);

			// 13D. rootQuickSpeedOpen lifecycle & ESC priority
			menu.openView(View.ROOT);
			check(!menu.isRootQuickSpeedOpen(), "rootQuickSpeedOpen starts false on ROOT");
			menu.toggleRootQuickSpeed();
			check(menu.isRootQuickSpeedOpen(), "toggleRootQuickSpeed() opens Quick Speed drawer");
			checkEq(EscLayerResult.NONE, menu.handleBackAction(),
					"1st back while Quick Speed open closes drawer only (NONE)");
			check(!menu.isRootQuickSpeedOpen() && state.isOpen() && menu.getCurrentView() == View.ROOT,
					"1st back closed Quick Speed while keeping View.ROOT open");
			checkEq(EscLayerResult.CLOSED_MENU, menu.handleBackAction(),
					"2nd back on ROOT closes menu cleanly");
			check(!state.isOpen(), "menu closed after 2nd back");

			// openView(...) and closeMenu() auto-reset rootQuickSpeedOpen == false
			state.openModal(false);
			menu.setRootQuickSpeedOpen(true);
			check(menu.isRootQuickSpeedOpen(), "setRootQuickSpeedOpen(true)");
			menu.openView(View.PLAY_SETTINGS);
			check(!menu.isRootQuickSpeedOpen(), "openView(PLAY_SETTINGS) auto-resets rootQuickSpeedOpen");
			menu.openView(View.ROOT);
			menu.setRootQuickSpeedOpen(true);
			menu.closeMenu();
			check(!menu.isRootQuickSpeedOpen() && !state.isOpen(), "closeMenu() auto-resets rootQuickSpeedOpen");

			// 13E. T835 #997 (ReopenCheck): explicit Judge entry + all 4 normal re-entry paths reset to SPEED_AND_COVER row 0
			state.openModal(false);
			SettingsResolver resolver = fx.main.createSettingsResolver();
			Mode activeMode = menu.getActiveMode();
			String activeSkin = menu.getActiveSkinPath();
			menu.setExplicitEditTarget(SettingTier.SESSION);
			menu.openPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS);
			checkEq(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS, menu.getPlaySettingsPage(),
					"#997 explicit Judge entry lands on JUDGE_AND_CONTROLS");
			checkEq(14, menu.getFocusedIndex(), "#997 explicit Judge entry focuses row 14 (JUDGETIMING)");
			float hsBeforeJudge = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
			int jtBeforeJudge = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, activeMode, activeSkin);
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			float hsAfterJudge = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
			int jtAfterJudge = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, activeMode, activeSkin);
			check(jtAfterJudge != jtBeforeJudge && Math.abs(hsAfterJudge - hsBeforeJudge) < 1e-5f,
					"#997 RIGHT on explicit Judge entry modifies JUDGETIMING and leaves HISPEED untouched");

			// All 4 normal re-entry paths from Judge page MUST land on SPEED_AND_COVER row 0 (HISPEED)
			Runnable[] reopenPaths = new Runnable[] {
					() -> { menu.handleBackAction(); menu.executeRootAction(RootActionId.PLAY_SETTINGS); },
					() -> { menu.openView(View.ROOT); menu.openView(View.PLAY_SETTINGS); },
					() -> { menu.openView(View.PRESETS); menu.executeRootAction(RootActionId.PLAY_SETTINGS); },
					() -> { menu.executeRootAction(RootActionId.PLAY_SETTINGS); }
			};
			for (int p = 0; p < reopenPaths.length; p++) {
				menu.openPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS);
				checkEq(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS, menu.getPlaySettingsPage(),
						"#997 path " + p + " setup on Judge page");
				reopenPaths[p].run();
				checkEq(View.PLAY_SETTINGS, menu.getCurrentView(), "#997 path " + p + " on PLAY_SETTINGS");
				checkEq(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER, menu.getPlaySettingsPage(),
						"#997 path " + p + " resets to SPEED_AND_COVER");
				checkEq(0, menu.getFocusedIndex(), "#997 path " + p + " resets focusedIndex to 0");
				float hs0 = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
				int jt0 = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, activeMode, activeSkin);
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
				float hs1 = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
				int jt1 = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, activeMode, activeSkin);
				check(hs1 > hs0 + 0.001f && jt1 == jt0,
						"#997 path " + p + " RIGHT modifies visible HISPEED and leaves JUDGETIMING untouched");
			}
			menu.undoAllSession();
			menu.setExplicitEditTarget(null);

			// 13F. T835 #999 (DrawerCheck): Quick-Speed keyboard/controller nav & CONFIRM isolation
			menu.openView(View.ROOT);
			checkEq(0, menu.getFocusedIndex(), "#999 ROOT focusedIndex == 0 (RESUME)");
			menu.setExplicitEditTarget(SettingTier.SESSION);
			menu.toggleRootQuickSpeed();
			check(menu.isRootQuickSpeedOpen(), "#999 toggleRootQuickSpeed opens drawer");
			checkEq(0, menu.getRootQuickSpeedFocusIndex(), "#999 Quick-Speed focus starts on 0 (HISPEED)");
			checkEq(0, menu.getFocusedIndex(), "#999 ROOT focusedIndex preserved (0)");

			float drawerHsBefore = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			float drawerHsAfter = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, activeMode, activeSkin);
			check(drawerHsAfter > drawerHsBefore + 0.001f && menu.isRootQuickSpeedOpen(),
					"#999 RIGHT increments HISPEED while drawer stays open");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			checkEq(1, menu.getRootQuickSpeedFocusIndex(), "#999 DOWN moves Quick-Speed focus to 1 (DURATION)");
			int drawerDurBefore = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, activeMode, activeSkin);
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			int drawerDurAfter = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, activeMode, activeSkin);
			check(drawerDurAfter != drawerDurBefore && menu.isRootQuickSpeedOpen(),
					"#999 RIGHT on focus 1 steps DURATION while drawer stays open");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			check(!menu.isRootQuickSpeedOpen() && state.isOpen() && menu.getCurrentView() == View.ROOT,
					"#999 CONFIRM closes Quick-Speed drawer ONLY and keeps menu open (never triggers RESUME)");
			checkEq(EscLayerResult.CLOSED_MENU, menu.handleBackAction(),
					"#999 next handleBackAction closes menu cleanly");
			check(!state.isOpen(), "#999 menu closed after next back");
			menu.undoAllSession();
			menu.setExplicitEditTarget(null);

			// 13G. T835 #998 (PLAY_SOURCE_* popover state, ESC isolation, & page-switch auto-clear)
			state.openModal(false);
			menu.openView(View.PLAY_SETTINGS);
			check(menu.getSourcePopoverKey() == null, "#998 sourcePopoverKey starts null");
			menu.toggleSourcePopover(PlaySettingKey.HISPEED);
			checkEq(PlaySettingKey.HISPEED, menu.getSourcePopoverKey(), "#998 toggleSourcePopover(HISPEED)");
			checkEq(EscLayerResult.NONE, menu.handleBackAction(),
					"#998 handleBackAction clears popover ONLY (NONE)");
			check(menu.getSourcePopoverKey() == null && state.isOpen() && menu.getCurrentView() == View.PLAY_SETTINGS,
					"#998 popover cleared while remaining on PLAY_SETTINGS");
			menu.toggleSourcePopover(PlaySettingKey.HISPEED);
			checkEq(PlaySettingKey.HISPEED, menu.getSourcePopoverKey(), "#998 re-opened popover");
			menu.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS);
			check(menu.getSourcePopoverKey() == null, "#998 switching PlaySettingsPage auto-clears sourcePopoverKey");
			menu.closeMenu();

			passedSections++;
		} finally {
			TestFiles.deleteTree(tempDir);
		}
	}

	// ============================================================================================
	// Section 14: Phase 7H (T847 / T851) KeyConfig Conflict Protection, Real Disconnect & MirrorView
	// ============================================================================================

	private static void testSection14Phase7HKeyConfigConflictAndDeviceStatus() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7h-sec14-");
		MenuI18n.UiLanguage savedLang = MenuI18n.getActive();
		try {
			MenuI18n.syncActive(MenuI18n.UiLanguage.EN);
			try (Fixture fx = new Fixture(tempDir, "Phase7HUser")) {
				InGameMenuController menu = fx.menuController;
				InGameMenuState state = fx.menuState;
				set(fx.main, MainController.class, "current", fx.selector);

				// Wire real BMSPlayerInputProcessor with 2 proxy-backed controllers (ctrl2 supports live isConnected toggle)
				// and an empty MidiInputProcessor (hasOpenedDevices() == false).
				AtomicBoolean ctrl1Connected = new AtomicBoolean(true);
				AtomicBoolean ctrl2Connected = new AtomicBoolean(true);
				com.badlogic.gdx.controllers.Controller ctrl1Gdx = createMockGdxController("CtrlOne", ctrl1Connected);
				com.badlogic.gdx.controllers.Controller ctrl2Gdx = createMockGdxController("CtrlTwo", ctrl2Connected);

				PlayModeConfig mode14 = fx.playerConfig.getMode14();
				mode14.getController()[0].setName("CtrlOne");
				mode14.getController()[1].setName("CtrlTwo");
				PlayModeConfig mode48 = fx.playerConfig.getPlayConfig(Mode.KEYBOARD_24K_DOUBLE);
				mode48.getController()[0].setName("CtrlOne");
				mode48.getController()[1].setName("CtrlTwo");
				PlayerConfig.write(fx.playersDir.toString(), fx.playerConfig);

				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(mode14.getKeyboardConfig());
				BMControllerInputProcessor ctrl1 = new BMControllerInputProcessor(input, "CtrlOne", ctrl1Gdx, mode14.getController()[0]);
				BMControllerInputProcessor ctrl2 = new BMControllerInputProcessor(input, "CtrlTwo", ctrl2Gdx, mode14.getController()[1]);
				set(ctrl1, BMControllerInputProcessor.class, "enabled", true);
				set(ctrl2, BMControllerInputProcessor.class, "enabled", true);
				set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { ctrl1, ctrl2 });
				MidiInputProcessor emptyMidi = new MidiInputProcessor(input);
				set(input, BMSPlayerInputProcessor.class, "midiinput", emptyMidi);
				set(fx.main, MainController.class, "input", input);

				state.openModal(false);
				menu.openView(View.KEY_CONFIG);
				KeyConfigMenuController kc = menu.getKeyConfigMenuController();

				// 14A. All 7 mode target counts, single shared START/SELECT/FUNC (-1/-2/-3), & real controller slot counts
				Mode[] allModes = {
						Mode.BEAT_5K, Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_10K,
						Mode.BEAT_14K, Mode.KEYBOARD_24K, Mode.KEYBOARD_24K_DOUBLE
				};
				int[] expectedCounts = { 10, 12, 12, 17, 21, 29, 55 };
				boolean[] expectedCtrl2 = { false, false, false, true, true, false, true };
				for (int m = 0; m < allModes.length; m++) {
					kc.selectMode(allModes[m]);
					List<KeyConfigMenuController.KeyItem> items = kc.getKeyItems();
					checkEq(expectedCounts[m], items.size(), "7H target count for " + allModes[m]);
					int startCount = 0, selectCount = 0, funcCount = 0;
					for (KeyConfigMenuController.KeyItem it : items) {
						if (it.keyCodeIndex() == -1) startCount++;
						if (it.keyCodeIndex() == -2) selectCount++;
						if (it.keyCodeIndex() == -3) funcCount++;
					}
					check(startCount == 1 && selectCount == 1 && funcCount == 1,
							"7H single shared START/SELECT/FUNC in " + allModes[m]);
					checkEq(expectedCtrl2[m], kc.hasController2(), "7H hasController2 for " + allModes[m]);
					checkEq(expectedCtrl2[m] ? 4 : 3, kc.getTotalDeviceSlotCount(),
							"7H totalDeviceSlotCount for " + allModes[m]);
				}

				// 14B. 14K same-controller-slot conflict protection + zero disk write + clearSlot guard
				kc.selectMode(Mode.BEAT_14K);
				int[] c1Keys14 = mode14.getController()[0].getKeyAssign();
				int[] c2Keys14 = mode14.getController()[1].getKeyAssign();
				int[] kbKeys14 = mode14.getKeyboardConfig().getKeyAssign();
				Arrays.fill(c1Keys14, -1);
				Arrays.fill(c2Keys14, -1);
				mode14.getController()[1].setStart(-1);
				mode14.getController()[1].setSelect(-1);
				mode14.getController()[1].setFunction(-1);
				c1Keys14[6] = 5;   // Controller 1 BTN 5 on 1P-7 KEY (row 6) — different controller slot!
				c2Keys14[6] = 5;   // Controller 2 BTN 5 on 1P-7 KEY (row 6) — conflict owner!
				c2Keys14[12] = 9;  // Controller 2 BTN 9 on 2P-4 KEY (row 12) — target original binding!
				c2Keys14[0] = 2;   // Non-conflicting row 0 binding to verify clearSlot still works on other rows
				kbKeys14[12] = Keys.Z; // Keyboard Z on row 12 — must stay preserved!
				PlayerConfig.write(fx.playersDir.toString(), fx.playerConfig);
				byte[] bytesBeforeConflict = Files.readAllBytes(fx.playerConfigPath);

				check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm 14K row 12 CTRL2");
				ctrl2.setLastPressedButton(5);
				check(kc.pollCapture(), "pollCapture detects same-controller-slot conflict on BTN 5");
				check(kc.hasActiveConflict() && kc.isStatusError() && !kc.isCapturingAny(),
						"7H conflict sets hasActiveConflict & statusError and stops capture");
				KeyConfigMenuController.CaptureConflict conf = kc.getActiveConflict();
				check(conf != null && conf.targetRow() == 12 && conf.conflictingRow() == 6
								&& conf.slot() == KeyConfigMenuController.DeviceSlot.CONTROLLER_2
								&& conf.inputCode() == 5,
						"7H CaptureConflict metadata exact (targetRow=12, conflictingRow=6, CTRL2, code=5)");
				checkEq(5, c2Keys14[6], "7H conflict preserves owner BTN 5");
				checkEq(9, c2Keys14[12], "7H conflict preserves target original BTN 9");
				checkEq(Keys.Z, kbKeys14[12], "7H conflict preserves target Keyboard Z");
				checkEq(5, c1Keys14[6], "7H conflict preserves Controller 1 BTN 5");
				check(Arrays.equals(bytesBeforeConflict, Files.readAllBytes(fx.playerConfigPath)),
						"7H conflict performs ZERO disk write");

				// isClearDisabled & clearSlot refusal for CONTROLLER_2, ALL, and null on conflicting row 12
				check(kc.isClearDisabled(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2),
						"isClearDisabled(12, CONTROLLER_2) == true");
				check(kc.isClearDisabled(12, KeyConfigMenuController.DeviceSlot.ALL),
						"isClearDisabled(12, ALL) == true");
				check(kc.isClearDisabled(12, null), "isClearDisabled(12, null) == true");
				check(!kc.isClearDisabled(0, KeyConfigMenuController.DeviceSlot.CONTROLLER_2),
						"isClearDisabled(0, CONTROLLER_2) == false on non-conflicting row");
				check(!kc.clearSlot(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2),
						"clearSlot(12, CONTROLLER_2) refused during conflict");
				check(!kc.clearSlot(12, KeyConfigMenuController.DeviceSlot.ALL),
						"clearSlot(12, ALL) refused during conflict");
				check(!kc.clearSlot(12, null), "clearSlot(12, null) refused during conflict");
				checkEq(9, c2Keys14[12], "target BTN 9 intact after refused clearSlot");
				checkEq(Keys.Z, kbKeys14[12], "target KB Z intact after refused clearSlot");
				check(Arrays.equals(bytesBeforeConflict, Files.readAllBytes(fx.playerConfigPath)),
						"refused clearSlot performs ZERO disk write");

				// CONFIRM nav while hasActiveConflict() calls retryConflictCapture(); free BTN 8 succeeds!
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
				check(!kc.hasActiveConflict() && kc.isCapturingKey()
								&& kc.getCaptureSlot() == KeyConfigMenuController.DeviceSlot.CONTROLLER_2,
						"7H CONFIRM during conflict calls retryConflictCapture()");
				ctrl2.setLastPressedButton(8);
				check(kc.pollCapture(), "pollCapture assigns free BTN 8");
				check(!kc.hasActiveConflict() && !kc.isStatusError() && c2Keys14[12] == 8
								&& c2Keys14[6] == 5 && kbKeys14[12] == Keys.Z,
						"7H free BTN 8 assigned cleanly while preserving owner BTN 5 and KB Z");
				check(!kc.getLastCapturedSummary().isBlank(), "lastCapturedSummary populated on capture");

				// Non-conflicting row 0 still allows clear cleanly
				check(kc.clearSlot(0, KeyConfigMenuController.DeviceSlot.CONTROLLER_2) && c2Keys14[0] == -1,
						"7H non-conflicting row 0 clears cleanly");

				// ESC (handleBackAction) while hasActiveConflict() clears conflict ONLY keeping View.KEY_CONFIG open
				check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "re-arm row 12 for ESC test");
				ctrl2.setLastPressedButton(5);
				check(kc.pollCapture() && kc.hasActiveConflict(), "trigger conflict for ESC test");
				checkEq(EscLayerResult.NONE, menu.handleBackAction(),
						"7H ESC during conflict clears conflict ONLY (NONE)");
				check(!kc.hasActiveConflict() && state.isOpen() && menu.getCurrentView() == View.KEY_CONFIG,
						"7H ESC leaves View.KEY_CONFIG open after clearing conflict");

				// Switching key / mode / tab each clear activeConflict
				check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm for selectKey clear");
				ctrl2.setLastPressedButton(5);
				check(kc.pollCapture() && kc.hasActiveConflict(), "conflict active before selectKey");
				kc.selectKey(0);
				check(!kc.hasActiveConflict(), "selectKey clears activeConflict");

				check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm for tab clear");
				ctrl2.setLastPressedButton(5);
				check(kc.pollCapture() && kc.hasActiveConflict(), "conflict active before setActiveTab");
				kc.setActiveTab(KeyConfigMenuController.Tab.SHORTCUTS);
				check(!kc.hasActiveConflict(), "setActiveTab clears activeConflict");
				kc.setActiveTab(KeyConfigMenuController.Tab.PLAY_KEYS);

				check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm for stepMode clear");
				ctrl2.setLastPressedButton(5);
				check(kc.pollCapture() && kc.hasActiveConflict(), "conflict active before stepMode");
				kc.stepMode(1);
				check(!kc.hasActiveConflict(), "stepMode clears activeConflict");

				// 14C. 48K wheel (rows 24/25, 50/51) and START/SELECT/FUNC (rows 52/53/54) conflict rejection
				kc.selectMode(Mode.KEYBOARD_24K_DOUBLE);
				PlayModeConfig.ControllerConfig c2Cfg48 = mode48.getController()[1];
				Arrays.fill(c2Cfg48.getKeyAssign(), -1);
				c2Cfg48.getKeyAssign()[24] = 11; // 1P-WHEEL-UP (row 24)
				c2Cfg48.getKeyAssign()[50] = 12; // 2P-WHEEL-UP (row 50)
				c2Cfg48.setStart(13);            // START (row 52)
				c2Cfg48.setSelect(14);           // SELECT (row 53)
				c2Cfg48.setFunction(15);         // FUNCTION (row 54)
				// Wheel conflict: 2P-WHEEL-UP (row 50) trying to take 1P-WHEEL-UP's BTN 11
				check(kc.startCapture(50, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm 48K 2P-WHEEL-UP");
				ctrl2.setLastPressedButton(11);
				check(kc.pollCapture() && kc.hasActiveConflict()
								&& kc.getActiveConflict().conflictingRow() == 24
								&& c2Cfg48.getKeyAssign()[50] == 12,
						"7H 48K wheel conflict rejects duplicate BTN 11 and preserves row 50 = 12");
				kc.cancelCapture();
				// System key conflict: SELECT (row 53) trying to take START's BTN 13
				check(kc.startCapture(53, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm 48K SELECT");
				ctrl2.setLastPressedButton(13);
				check(kc.pollCapture() && kc.hasActiveConflict()
								&& kc.getActiveConflict().conflictingRow() == 52
								&& c2Cfg48.getSelect() == 14,
						"7H 48K START/SELECT conflict rejects duplicate BTN 13 and preserves SELECT = 14");
				kc.cancelCapture();
				// FUNCTION conflict: FUNCTION (row 54) trying to take SELECT's BTN 14
				check(kc.startCapture(54, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "arm 48K FUNCTION");
				ctrl2.setLastPressedButton(14);
				check(kc.pollCapture() && kc.hasActiveConflict()
								&& kc.getActiveConflict().conflictingRow() == 53
								&& c2Cfg48.getFunction() == 15,
						"7H 48K SELECT/FUNCTION conflict rejects duplicate BTN 14 and preserves FUNCTION = 15");
				kc.cancelCapture();

				// 14D. Real disconnect status (T851): mock Controller.isConnected() true -> false & empty MIDI
				kc.selectMode(Mode.BEAT_14K);
				check(!emptyMidi.hasOpenedDevices(), "empty MidiInputProcessor reports hasOpenedDevices() == false");
				check(!kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.MIDI),
						"empty MIDI reports isDeviceSlotOnline(MIDI) == false");
				check(kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.KEYBOARD), "KB online");
				check(kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.CONTROLLER_1), "CTRL1 online");
				check(kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "CTRL2 online");
				checkEq(3, kc.getOnlineDeviceCount(), "online count == 3 (KB + CTRL1 + CTRL2, MIDI offline)");

				ctrl2Connected.set(false);
				check(!kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.CONTROLLER_2),
						"T851 disconnected CTRL2 reports isDeviceSlotOnline == false");
				checkEq(2, kc.getOnlineDeviceCount(), "T851 online count decrements 3 -> 2 on CTRL2 disconnect");
				check(kc.hasSavedConfigForSlot(KeyConfigMenuController.DeviceSlot.CONTROLLER_2),
						"T851 disconnected CTRL2 keeps hasSavedConfigForSlot == true");
				checkEq(8, c2Keys14[12], "T851 disconnected CTRL2 preserves saved bindings untouched");
				ctrl2Connected.set(true);

				// 14E. toggleMirrorView() flips visual flag ONLY without mutating PlayModeConfig or logical targets
				kc.selectMode(Mode.BEAT_7K);
				int[] kbBeforeMirror = fx.playerConfig.getMode7().getKeyboardConfig().getKeyAssign().clone();
				List<String> labelsBefore = kc.getKeyItems().stream().map(KeyConfigMenuController.KeyItem::label).toList();
				check(!kc.isMirrorView(), "mirrorView starts false");
				kc.toggleMirrorView();
				check(kc.isMirrorView(), "toggleMirrorView() -> true");
				check(Arrays.equals(kbBeforeMirror, fx.playerConfig.getMode7().getKeyboardConfig().getKeyAssign()),
						"toggleMirrorView never mutates PlayModeConfig keyAssign");
				checkEq(labelsBefore, kc.getKeyItems().stream().map(KeyConfigMenuController.KeyItem::label).toList(),
						"toggleMirrorView never swaps logical target list");
				kc.toggleMirrorView();
				check(!kc.isMirrorView(), "toggleMirrorView() -> false");

				menu.closeMenu();
				passedSections++;
			}
		} finally {
			MenuI18n.syncActive(savedLang);
			TestFiles.deleteTree(tempDir);
		}
	}

	private static com.badlogic.gdx.controllers.Controller createMockGdxController(String name, AtomicBoolean connected) {
		return (com.badlogic.gdx.controllers.Controller) Proxy.newProxyInstance(
				com.badlogic.gdx.controllers.Controller.class.getClassLoader(),
				new Class<?>[] { com.badlogic.gdx.controllers.Controller.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "getName" -> name;
					case "isConnected" -> connected.get();
					case "getMinButtonIndex" -> 0;
					case "getMaxButtonIndex" -> 31;
					case "getAxisCount" -> 2;
					case "getButton" -> false;
					case "getAxis" -> 0f;
					default -> method.getReturnType() == boolean.class ? false
							: method.getReturnType() == int.class ? 0
							: method.getReturnType() == float.class ? 0f : null;
				});
	}

	private static void fireNumericKeys(MenuWidgets.NumericInput input, String chars, int endKeycode) {
		for (int i = 0; i < chars.length(); i++) {
			char ch = chars.charAt(i);
			int kc;
			if (ch >= '0' && ch <= '9') {
				kc = Keys.NUM_0 + (ch - '0');
			} else if (ch == '.') {
				kc = Keys.PERIOD;
			} else if (ch == '-') {
				kc = Keys.MINUS;
			} else {
				throw new IllegalArgumentException("Unsupported char: " + ch);
			}
			fireKeyDown(input, kc);
		}
		fireKeyDown(input, endKeycode);
	}

	private static void fireKeyDown(com.badlogic.gdx.scenes.scene2d.Actor actor, int keycode) {
		InputEvent ev = new InputEvent();
		ev.setType(InputEvent.Type.keyDown);
		ev.setKeyCode(keycode);
		ev.setTarget(actor);
		actor.fire(ev);
	}

	private static void checkFloat(float expected, float actual, String msg) {
		if (Math.abs(expected - actual) > 0.001f) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkDouble(double expected, double actual, String msg) {
		if (Math.abs(expected - actual) > 1e-6) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static java.util.List<String> extractFormatSpecs(String value, Pattern specPattern) {
		java.util.List<String> specs = new java.util.ArrayList<>();
		java.util.regex.Matcher m = specPattern.matcher(value);
		while (m.find()) {
			specs.add(m.group());
		}
		return specs;
	}

	private static Properties loadUtf8Properties(String resourcePath) throws Exception {
		try (InputStream in = MenuI18n.class.getClassLoader().getResourceAsStream(resourcePath)) {
			check(in != null, "classpath resource missing: " + resourcePath);
			Properties props = new Properties();
			try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
				props.load(reader);
			}
			return props;
		}
	}

	private static boolean containsCjkOrKana(String text) {
		if (text == null) return false;
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			if ((ch >= '\u3040' && ch <= '\u30FF')
					|| (ch >= '\u3400' && ch <= '\u4DBF')
					|| (ch >= '\u4E00' && ch <= '\u9FFF')
					|| (ch >= '\uF900' && ch <= '\uFAFF')) {
				return true;
			}
		}
		return false;
	}

	private static RegisteredMod makeSampleMod(String id, String name, AtomicInteger actionCount) {
		final Map<String, Object> state = new LinkedHashMap<>();
		state.put("enabled", Boolean.FALSE);
		state.put("gain", 0.50d);
		state.put("offset", 0);
		state.put("mode", "std");
		final Map<String, StatusValue> status = new LinkedHashMap<>();
		status.put("health", new StatusValue("idle", StatusTone.NEUTRAL));
		final AtomicInteger rev = new AtomicInteger(1);

		ModBackend backend = new ModBackend() {
			@Override
			public ModStateSnapshot readState() {
				return new ModStateSnapshot("r" + rev.get(), state, status, null);
			}

			@Override
			public ModActionResult applyValue(String key, Object value, String expectedRevision) {
				state.put(key, value);
				int r = rev.incrementAndGet();
				return new ModActionResult(true, "r" + r, state, status, "ok");
			}

			@Override
			public ModActionResult triggerAction(String key, String expectedRevision) {
				int c = actionCount.incrementAndGet();
				status.put("health", new StatusValue("pong#" + c, StatusTone.ACCENT));
				int r = rev.incrementAndGet();
				return new ModActionResult(true, "r" + r, state, status, "pong#" + c);
			}
		};

		List<ModItem> items = List.of(
				new ModItem("enabled", ItemType.TOGGLE, "启用功能", "", 0, 1, 1, "", List.of(), false, false, "IMMEDIATE"),
				new ModItem("gain", ItemType.SLIDER, "增益", "", 0.0, 1.0, 0.05, "", List.of(), false, false, "IMMEDIATE"),
				new ModItem("offset", ItemType.STEPPER, "偏移", "", -50, 50, 1, "ms", List.of(), false, false, "NEXT_PLAY"),
				new ModItem("mode", ItemType.SELECT, "模式", "", 0, 0, 0, "",
						List.of(new SelectOption("std", "标准"), new SelectOption("pro", "专业")),
						false, false, "NEXT_PLAY"),
				new ModItem("health", ItemType.STATUS, "状态", "", 0, 0, 0, "", List.of(), true, false, ""),
				new ModItem("ping", ItemType.ACTION, "测试动作", "", 0, 0, 0, "", List.of(), false, false, "IMMEDIATE"));
		return new RegisteredMod(id, name, "1.0.0", "fallback",
				List.of(new ModGroup("main", "基础设置", items)), backend, null);
	}

	private static MenuTheme createHeadlessMenuTheme() throws Exception {
		BitmapFont.BitmapFontData data = new BitmapFont.BitmapFontData();
		data.lineHeight = 16f;
		data.capHeight = 12f;
		data.ascent = -12f;
		data.descent = 4f;
		data.spaceXadvance = 8f;
		BitmapFont.Glyph fallbackGlyph = new BitmapFont.Glyph();
		fallbackGlyph.id = ' ';
		fallbackGlyph.width = 8;
		fallbackGlyph.height = 12;
		fallbackGlyph.xadvance = 8;
		data.missingGlyph = fallbackGlyph;
		for (int ch = 32; ch <= 126; ch++) {
			BitmapFont.Glyph g = new BitmapFont.Glyph();
			g.id = ch;
			g.width = 8;
			g.height = 12;
			g.xadvance = 8;
			data.setGlyph(ch, g);
		}
		BitmapFont.Glyph flipGlyph = new BitmapFont.Glyph();
		flipGlyph.id = '⇄';
		flipGlyph.width = 10;
		flipGlyph.height = 12;
		flipGlyph.xadvance = 10;
		data.setGlyph('⇄', flipGlyph);

		Texture stubTex = allocate(Texture.class);
		set(stubTex, Texture.class, "data", new com.badlogic.gdx.graphics.TextureData() {
			@Override public TextureDataType getType() { return TextureDataType.Custom; }
			@Override public boolean isPrepared() { return true; }
			@Override public void prepare() {}
			@Override public com.badlogic.gdx.graphics.Pixmap consumePixmap() { return null; }
			@Override public boolean disposePixmap() { return false; }
			@Override public void consumeCustomData(int target) {}
			@Override public int getWidth() { return 64; }
			@Override public int getHeight() { return 64; }
			@Override public com.badlogic.gdx.graphics.Pixmap.Format getFormat() { return com.badlogic.gdx.graphics.Pixmap.Format.RGBA8888; }
			@Override public boolean useMipMaps() { return false; }
			@Override public boolean isManaged() { return false; }
		});
		TextureRegion stubRegion = new TextureRegion(stubTex, 0, 0, 1, 1);
		BitmapFont font = new BitmapFont(data, stubRegion, true);
		return new MenuTheme(font, font, font, new TextureRegionDrawable(stubRegion));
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

	/** Isolate the UI contract from the loader. The engine tests exercise real replacement and rollback. */
	private static final class PreviewScreen extends MusicSelector {
		SkinType type;
		PlaySide side;
		boolean failPreview, failCommit;
		int previews, commits;
		SkinConfig.Property saved;
		List<PendingSkinStageCommit> otherStages;
		SkinOffset live;

		private PreviewScreen() { super(null, false); }

		@Override public SkinType getActiveSkinType() { return type; }
		@Override public PlaySide getActiveSkinPlaySide() { return side; }

		void display(SkinHeader header, SkinConfig.Property property) {
			try {
				final SkinHeader copy = header.copy();
				copy.setSkinConfigProperty(property);
				set(this, MainState.class, "skin", new MusicSelectSkin(copy));
				live.x = property.getOffset().length == 0 ? 0 : property.getOffset()[0].x;
			} catch (Exception ex) {
				throw new AssertionError(ex);
			}
		}

		@Override public boolean previewInGameMenuSkinChange(SkinHeader target, SkinConfig.Property property) {
			previews++;
			if (failPreview) return false;
			display(target != null ? target : getSkin().header, property);
			return true;
		}

		@Override public boolean commitInGameMenuSkinPreview(SkinHeader header, SkinConfig.Property property,
				List<PendingSkinStageCommit> others) {
			commits++;
			saved = property;
			otherStages = others;
			return !failCommit;
		}
	}

	private static void testLiveSkinDrafts() throws Exception {
		final Path dir = Files.createTempDirectory("live-skin-drafts-");
		try {
			final SkinHeader a = new SkinHeader();
			a.setName("A");
			a.setPath(dir.resolve("a.json"));
			a.setSkinType(SkinType.PLAY_7KEYS);
			a.setSourceResolution(Resolution.HD);
			a.setDestinationResolution(Resolution.HD);
			a.setCustomOptions(new SkinHeader.CustomOption[] {
					new SkinHeader.CustomOption("Side", new int[] { 910, 911 }, new String[] { "L", "R" }) });
			a.setCustomNumbers(new SkinHeader.CustomNumber[] { new SkinHeader.CustomNumber("Zoom", 10, 60, 30) });
			a.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("Judge", 930, true, false, false, false, false, false) });
			Files.createFile(dir.resolve("a.png"));
			Files.createFile(dir.resolve("b.png"));
			a.setCustomFiles(new SkinHeader.CustomFile[] {
					new SkinHeader.CustomFile("Note", dir.toString().replace('\\', '/') + "/*.png", "a.png") });
			a.setCustomCategories(new SkinHeader.CustomCategory[] {
					new SkinHeader.CustomCategory("Mixed", new SkinHeader.CustomItem[]{
							a.getCustomFiles()[0], a.getCustomOptions()[0], a.getCustomNumbers()[0] }),
					new SkinHeader.CustomCategory("Skip", new SkinHeader.CustomItem[0]) });
			final SkinHeader b = a.copy();
			b.setCustomCategories(new SkinHeader.CustomCategory[0]);
			b.setName("B");
			b.setPath(dir.resolve("b.json"));

			final PlayerConfig[] profiles = { new PlayerConfig() };
			profiles[0].setIndependentPlaySides(true);
			final SkinConfig config = new SkinConfig(a.getPath().toString());
			final SkinConfig.NumberValue extra = new SkinConfig.NumberValue();
			extra.name = "Other";
			extra.value = 7;
			final SkinConfig.Property original = new SkinConfig.Property();
			original.setNumber(new SkinConfig.NumberValue[] { extra });
			original.setNotesOffsetCenter(5);
			config.setProperties(original);
			profiles[0].setSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1, config);
			final PreviewScreen screen = allocate(PreviewScreen.class);
			screen.type = SkinType.PLAY_7KEYS;
			screen.side = PlaySide.P1;
			screen.live = new SkinOffset();
			screen.display(a, original);
			final SkinSettingsController ui = new SkinSettingsController(() -> screen, () -> profiles[0],
					() -> List.of(a, b), id -> screen.live);
			ui.refresh();
			final var groups = ui.getAuthorGroups();
			check(groups.size() == 2 && "Mixed".equals(groups.get(0).name()) && groups.get(1).name() == null,
					"skip empty categories and append uncategorized settings");
			check(groups.get(0).rows().stream().map(SkinSettingsController.RowRef::kind).toList().equals(List.of(
					SkinSettingsController.RowKind.FILE, SkinSettingsController.RowKind.OPTION,
					SkinSettingsController.RowKind.NUMBER)), "category order preserved through header copy");
			check(groups.get(1).rows().size() == 1 && groups.get(1).rows().get(0).kind()
					== SkinSettingsController.RowKind.OFFSET, "unlisted offset remains editable");
			check(ui.getNumberRows().get(0).value() == 30, "author numeric default");
			check(!ui.previewOffset(0, 1, 9) && ui.previewOffset(0, 0, 23), "enabled axes only");
			check(screen.live.x == 23 && screen.previews == 0, "offset updates in place");
			check(ui.previewOption(0, 1) && ui.previewNumber(0, 100), "option and number preview");
			check(ui.getNumberRows().get(0).value() == 60 && screen.live.x == 23, "clamp, preserve offsets");
			check(ui.previewFile(0, 1) && "b.png".equals(ui.getFileRows().get(0).currentChoice()), "swap note");
			check(original.getOption().length == 0 && original.getFile().length == 0
					&& original.getNumber().length == 1 && screen.commits == 0, "preview isolated from configuration");
			screen.failPreview = true;
			check(!ui.previewSkin(1) && !ui.previewOption(0, 0) && !ui.resetPreview(), "reject failed preview / reset");
			check("A".equals(ui.getActiveSkinName()) && ui.getOptionRows().get(0).selectedIndex() == 1
					&& ui.hasPendingChanges() && screen.live.x == 23, "failed swap keeps last valid preview");
			screen.failPreview = false;
			check(ui.previewSkin(1) && "B".equals(ui.getActiveSkinName()) && screen.live.x == 0, "new skin defaults");
			check(ui.getAuthorGroups().isEmpty(), "uncategorized skin keeps type tabs");
			check(ui.previewSkin(0) && screen.live.x == 23, "return to previously tuned skin");
			check(groups.equals(ui.getAuthorGroups()), "switching back restores real category associations");

			screen.side = PlaySide.P2;
			screen.display(a, new SkinConfig.Property());
			ui.refresh();
			check(screen.live.x == 0 && ui.previewOffset(0, 0, 44), "independent P2 draft");
			screen.side = PlaySide.P1;
			screen.display(a, original);
			screen.failPreview = true;
			ui.refresh();
			check(ui.isStatusError() && !ui.savePreviews() && screen.commits == 0 && !ui.previewOffset(0, 0, 1),
					"unrestored draft cannot be overwritten by the fallback or saved silently");
			screen.failPreview = false;
			ui.refresh();
			check(screen.live.x == 23 && ui.getNumberRows().get(0).value() == 60, "P1 draft restored");
			screen.type = SkinType.MUSIC_SELECT;
			screen.display(b, new SkinConfig.Property());
			ui.refresh();
			check(ui.previewOffset(0, 0, 31) && ui.resetPreview() && screen.live.x == 0, "reset current screen only");
			final int loads = screen.previews;
			screen.failCommit = true;
			check(!ui.savePreviews() && ui.isStatusError() && ui.hasPendingChanges(), "failed commit retains drafts");
			screen.failCommit = false;
			check(ui.savePreviews() && !ui.hasPendingChanges() && screen.commits == 2 && screen.previews == loads,
					"one write per attempt, no reload on save");
			check(screen.saved == null && screen.otherStages.size() == 2, "no overwrite of unchanged screen");
			final var first = screen.otherStages.get(0);
			check(first.playSide() == PlaySide.P1 && first.properties().getOffset()[0].x == 23
					&& first.properties().getNotesOffsetCenter() == 5 && first.properties().getNumber().length == 2
					&& first.properties().getNumber()[0].value == 7, "preserve unexposed properties");
			check(screen.otherStages.get(1).playSide() == PlaySide.P2
					&& screen.otherStages.get(1).properties().getOffset()[0].x == 44, "separate side commits");

			check(ui.previewOffset(0, 0, 12), "draft before player change");
			profiles[0] = new PlayerConfig();
			check(!ui.savePreviews(), "stale player rejected");
			screen.display(a, new SkinConfig.Property());
			ui.refresh();
			check(!ui.hasPendingChanges() && screen.live.x == 0, "no transfer to new player");
			final int beforePreview = screen.previews;
			final int beforeCommit = screen.commits;
			screen.getSkin().setLoadTimeOffsetAxes(Map.of(930, 1));
			check(ui.reloadForOffset(0, 0) && !ui.reloadForOffset(0, 1), "load-time observation is axis specific");
			screen.failPreview = true;
			check(!ui.previewOffset(0, 0, 44) && screen.live.x == 0 && ui.getOffsetRows().get(0).value(0) == 0
					&& !ui.hasPendingChanges(), "failed rebuild preserves current state");
			screen.failPreview = false;
			check(ui.previewOffset(0, 0, 35) && screen.live.x == 35 && screen.previews == beforePreview + 2
					&& screen.commits == beforeCommit, "one rebuild per request with no save");
			check(ui.resetPreview() && screen.live.x == 0, "load-time offset reset");
			final SkinHeader levels = a.copy();
			levels.setCustomOptions(new SkinHeader.CustomOption[] {
					new SkinHeader.CustomOption("Lane Brightness", new int[]{953, 954}, new String[]{"100%", "Custom (0-100)"}) });
			levels.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("BGA DARKNESS(0:normal , 100:dark)", 46, false, false, false, false, false, true),
					new SkinHeader.CustomOffset("IIDX Lane Brightness Custom (0~100, Custom only)", 47, false, false, false, false, false, true) });
			screen.display(levels, new SkinConfig.Property());
			ui.refresh();
			check(ui.percentAxis(0, 5) && ui.percentAxis(1, 5) && !ui.percentAxis(0, 0), "author alpha range");
			check("Lane Brightness".equals(ui.requiredCustomChoice(1)) && !ui.previewOffset(1, 5, 42),
					"fixed brightness disables custom slider");
			check(ui.previewOption(0, 1) && ui.requiredCustomChoice(1) == null, "custom selection enables slider");
			check(ui.previewOffset(1, 5, 255) && ui.getOffsetRows().get(1).value(5) == 100,
					"explicit percent axis clamped at 100");
			passedSections++;
		} finally {
			TestFiles.deleteTree(dir);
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
