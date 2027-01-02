package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_ALL;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_NOTES_1P;
import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.utils.Array;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.menu.InGameMenuController.PresetRow;
import bms.player.beatoraja.menu.InGameMenuController.RootAction;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.SettingRow;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.play.AbstractJudgeManager;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.ControlInputProcessor;
import bms.player.beatoraja.play.JudgeManager;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.CourseResultSkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.result.MusicResultSkin;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinCatalog;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.song.SongData;

/**
 * Headless Wave 2 regression suite covering:
 * <ol>
 *   <li>Screen-aware root menu actions and centered vs draggable layout separation.</li>
 *   <li>4-tier settings editor UI logic, scoped reset, persistence rules, live {@code BMSPlayer} sync &amp; {@code NO_SPEED} guard.</li>
 *   <li>3 custom presets UI flow (save, apply, clear, disabled-skin rejection, live refresh, JSON persistence).</li>
 *   <li>Player switch {@code PENDING_RESTART} UX, cancel restore, and corrupt-profile failure safety.</li>
 *   <li>Pre-play / modal controller navigation ({@code UP/DOWN/LEFT/RIGHT/CONFIRM/BACK} + adjust mode).</li>
 *   <li>Draggable {@link SkinSettingsController} native metadata, live offset preview/rollback, viewport clamping, and zero {@code SkinPropertyMapper} refs.</li>
 *   <li>Live in-play &amp; non-play skin switching ({@link BMSPlayer} + {@link MainState}), rollback, replay/same-skin guards, and F5 coexistence.</li>
 *   <li>ESC long-press progress HUD hook and live-play menu zero-LN-drop across centered &lt;-&gt; draggable panel switches.</li>
 * </ol>
 */
public final class InGameMenuWave2UiAndSkinSwitchTest {

	private static final long MS_TO_NS = 1_000_000L;
	private static final String SKIN_A_PATH = "skin/wave2/alpha_play7.json";
	private static final String SKIN_B_PATH = "skin/wave2/beta_play7.json";
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1RootActionsAndLayoutSeparation();
		testSection2FourTierEditorScopedResetAndLiveSync();
		testSection3CustomPresetsUiFlow();
		testSection4PlayerSwitchPendingRestartAndFailureSafety();
		testSection5PrePlayModalControllerNavigation();
		testSection6DraggableSkinSettingsMetadataOffsetsAndClamping();
		testSection7LivePlayAndNonPlaySkinSwitchingAndF5Coexistence();
		testSection8EscAbortProgressHudAndLiveMenuZeroLnDrop();
		testSection9StrictExplicitEditTargetIsolationAndZeroSilentFallback();
		testSection10LiveSkinSwitchOffsetsSameSkinOmittedRollbackAndCrossScreen();
		testSection11PersistenceFailureVisibility();
		testSection12RealEscExitsAdjustModeFirstAndFocusChangedAndCjkFonts();
		LiveSkinHotSwapEngineTest.runAll();
		MenuWave2EngineContractTest.runAll();
		System.out.println("InGameMenuWave2UiAndSkinSwitchTest PASSED (" + passedSections
				+ "/12 sections: root actions & layout separation, 4-tier editor/scoped reset/live sync, "
				+ "3 presets UI flow, PENDING_RESTART player switch & failure safety, modal controller nav, "
				+ "draggable SkinSettingsController & clamping, live in-play/non-play skin switch & F5 coexistence, "
				+ "ESC abort progress HUD & zero-LN-drop, strict explicit target isolation, "
				+ "live skin-switch offset preservation & cross-screen reopen, persistence failure visibility, "
				+ "real ESC adjust-mode exit + focusChanged + system CJK fallback fonts)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1RootActionsAndLayoutSeparation() throws Exception {
		PlayFixture fx = new PlayFixture(null);

		// A. MusicSelector root actions: has QUIT_GAME, no RESTART_PLAY / ABORT_PLAY
		MusicSelector select = allocate(MusicSelector.class);
		set(select, MainState.class, "main", fx.main);
		set(select, MainState.class, "resource", fx.resource);
		set(select, MainState.class, "timer", new TimerManager());
		set(select, MainState.class, "skin", new ProbeSelectSkin(makeHeader("skin/select.json", SkinType.MUSIC_SELECT, "Sel")));
		set(fx.main, MainController.class, "current", select);

		List<RootAction> selectActions = fx.controller.getRootActions();
		check(hasAction(selectActions, RootActionId.QUIT_GAME), "MusicSelector has QUIT_GAME");
		check(!hasAction(selectActions, RootActionId.RESTART_PLAY), "MusicSelector has no RESTART_PLAY");
		check(!hasAction(selectActions, RootActionId.ABORT_PLAY), "MusicSelector has no ABORT_PLAY");
		check(findAction(selectActions, RootActionId.SKIN_SETTINGS).enabled(), "MusicSelector SKIN_SETTINGS enabled");

		// B. MusicResult & CourseResult root actions
		MusicResult mres = allocate(MusicResult.class);
		set(mres, MainState.class, "main", fx.main);
		set(mres, MainState.class, "resource", fx.resource);
		set(mres, MainState.class, "skin", new ProbeResultSkin(makeHeader("skin/result.json", SkinType.RESULT, "Res")));
		set(fx.main, MainController.class, "current", mres);
		List<RootAction> mresActions = fx.controller.getRootActions();
		check(hasAction(mresActions, RootActionId.QUIT_GAME) && !hasAction(mresActions, RootActionId.RESTART_PLAY),
				"MusicResult has QUIT_GAME and no RESTART_PLAY");

		CourseResult cres = allocate(CourseResult.class);
		set(cres, MainState.class, "main", fx.main);
		set(cres, MainState.class, "resource", fx.resource);
		set(cres, MainState.class, "skin", new ProbeCourseResultSkin(makeHeader("skin/cresult.json", SkinType.COURSE_RESULT, "CRes")));
		set(fx.main, MainController.class, "current", cres);
		List<RootAction> cresActions = fx.controller.getRootActions();
		check(hasAction(cresActions, RootActionId.QUIT_GAME) && !hasAction(cresActions, RootActionId.ABORT_PLAY),
				"CourseResult has QUIT_GAME and no ABORT_PLAY");

		// C. BMSPlayer root actions across PLAY / PRACTICE / AUTOPLAY / REPLAY / COURSE
		set(fx.main, MainController.class, "current", fx.player);
		set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
		for (BMSPlayerMode mode : new BMSPlayerMode[] { BMSPlayerMode.PLAY, BMSPlayerMode.PRACTICE, BMSPlayerMode.AUTOPLAY }) {
			fx.resource.setPlayMode(mode);
			set(fx.resource, PlayerResource.class, "course", null);
			List<RootAction> playActions = fx.controller.getRootActions();
			check(hasAction(playActions, RootActionId.RESUME), "Play has RESUME");
			check(hasAction(playActions, RootActionId.ABORT_PLAY), "Play has ABORT_PLAY");
			check(!hasAction(playActions, RootActionId.QUIT_GAME), "Play has no QUIT_GAME");
			check(findAction(playActions, RootActionId.RESTART_PLAY).enabled(),
					"RESTART_PLAY enabled for single-song " + mode.mode);
		}
		// Course disables RESTART_PLAY
		fx.resource.setPlayMode(BMSPlayerMode.PLAY);
		set(fx.resource, PlayerResource.class, "course", new BMSModel[] { fx.model });
		check(!findAction(fx.controller.getRootActions(), RootActionId.RESTART_PLAY).enabled(),
				"RESTART_PLAY disabled in Course mode");
		set(fx.resource, PlayerResource.class, "course", null);
		// Replay disables RESTART_PLAY
		fx.resource.setPlayMode(BMSPlayerMode.REPLAY_1);
		check(!findAction(fx.controller.getRootActions(), RootActionId.RESTART_PLAY).enabled(),
				"RESTART_PLAY disabled in Replay mode");
		fx.resource.setPlayMode(BMSPlayerMode.PLAY);
		// Preload still allows RESTART_PLAY
		set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PRELOAD);
		check(findAction(fx.controller.getRootActions(), RootActionId.RESTART_PLAY).enabled(),
				"RESTART_PLAY enabled in STATE_PRELOAD");
		set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

		// D. Centered vs Draggable Layout Separation on BOTH MODAL and LIVE_PLAY_MENU + strict 1-layer ESC
		for (MenuInputMode openMode : new MenuInputMode[] { MenuInputMode.MODAL, MenuInputMode.LIVE_PLAY_MENU }) {
			if (openMode == MenuInputMode.MODAL) {
				fx.menuState.openModal(false);
			} else {
				fx.menuState.openLivePlayMenu(false);
			}
			check(!fx.menuState.isDraggablePanelActive(), openMode + " ROOT is centered (not draggable)");
			for (View centeredView : new View[] { View.PLAY_SETTINGS, View.PRESETS, View.PLAYER_PROFILE }) {
				fx.controller.openView(centeredView);
				checkEq(centeredView, fx.controller.getCurrentView(), "opened " + centeredView);
				check(!fx.menuState.isDraggablePanelActive(), openMode + " " + centeredView + " stays centered");
			}
			// Entering SKIN_SETTINGS pushes "skin-settings" and activates draggable panel!
			fx.controller.openView(View.SKIN_SETTINGS);
			checkEq(View.SKIN_SETTINGS, fx.controller.getCurrentView(), "in SKIN_SETTINGS");
			checkEq(SkinSettingsController.SUBLAYER_ID, fx.menuState.getTopSubLayer(), "top sublayer is skin-settings");
			check(fx.menuState.isDraggablePanelActive(), openMode + " SKIN_SETTINGS activates draggable panel");

			// ESC press 1 -> pops "skin-settings", clears draggablePanelActive, back to ROOT
			InGameMenuState.EscLayerResult r1 = fx.menuState.resolveEscPress(
					false, false, false, false, null, null, null, () -> {});
			checkEq(InGameMenuState.EscLayerResult.POPPED_MENU_SUBLAYER, r1, openMode + " ESC #1 pops skin-settings");
			check(!fx.menuState.isDraggablePanelActive(), openMode + " draggablePanelActive cleared on pop");
			checkEq(View.ROOT, fx.controller.getCurrentView(), openMode + " returned to ROOT");
			check(fx.menuState.isOpen(), openMode + " menu still open after ESC #1");

			// ESC press 2 -> closes menu
			InGameMenuState.EscLayerResult r2 = fx.menuState.resolveEscPress(
					false, false, false, false, null, null, null, () -> {});
			checkEq(InGameMenuState.EscLayerResult.CLOSED_MENU, r2, openMode + " ESC #2 closes menu");
			check(!fx.menuState.isOpen(), openMode + " menu now CLOSED");
		}

		passedSections++;
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2FourTierEditorScopedResetAndLiveSync() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-editor-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			Path playerJson = tempDir.resolve(fx.playerConfig.getId()).resolve("config_player.json");
			check(Files.exists(playerJson), "initial config_player.json written in temp dir");
			// Create a dummy skin file to prove editing SKIN settings NEVER mutates any skin file!
			Path dummySkinFile = tempDir.resolve("alpha_play7.json");
			String skinFileContent = "{\"type\":0,\"name\":\"Alpha\"}";
			Files.writeString(dummySkinFile, skinFileContent, StandardCharsets.UTF_8);

			fx.menuState.openLivePlayMenu(false);
			fx.controller.openView(View.PLAY_SETTINGS);

			// 1. Verify SettingRow metadata accuracy (sourceTier, saveTarget, applyTiming)
			List<SettingRow> rows = fx.controller.getSettingRows();
			checkEq(PlaySettingKey.values().length, rows.size(), "all PlaySettingKeys exposed in SettingRows");
			SettingRow lcRow = findSettingRow(rows, PlaySettingKey.LANECOVER);
			SettingRow fixRow = findSettingRow(rows, PlaySettingKey.FIX_HISPEED);
			SettingRow jtRow = findSettingRow(rows, PlaySettingKey.JUDGETIMING);
			checkEq(ApplyTiming.IMMEDIATE, lcRow.applyTiming(), "LANECOVER is IMMEDIATE");
			checkEq(ApplyTiming.NEXT_PLAY, fixRow.applyTiming(), "FIX_HISPEED is NEXT_PLAY");
			checkEq(ApplyTiming.NEXT_PLAY, jtRow.applyTiming(), "JUDGETIMING is NEXT_PLAY");
			checkEq(SettingTier.MODE, lcRow.sourceTier(), "initial LANECOVER source is MODE");

			// 2. Writing to SKIN requires explicit opt-in
			fx.controller.setExplicitEditTarget(SettingTier.SKIN);
			check(!fx.controller.isSkinOverrideEnabled(), "skin override starts disabled");
			check(!fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1),
					"stepSetting to SKIN fails when skin override disabled");
			check(fx.controller.isStatusError(), "disabled SKIN edit sets statusError=true");

			// Enable explicit skin override -> write to Skin A succeeds, persists to playerJson, never touches skin file
			check(fx.controller.setSkinOverrideEnabled(true), "enable skin override for Skin A");
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1), "stepSetting to enabled SKIN succeeds");
			float skinALc = (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A_PATH);
			checkFloat(0.21f, skinALc, "Skin A lanecover stepped 0.20 -> 0.21");
			checkEq(SettingTier.SKIN, findSettingRow(fx.controller.getSettingRows(), PlaySettingKey.LANECOVER).sourceTier(),
					"LANECOVER sourceTier is now SKIN");
			checkEq(skinFileContent, Files.readString(dummySkinFile, StandardCharsets.UTF_8),
					"skin file on disk untouched");

			// 3. Writing to SESSION NEVER writes to disk; persistent write DOES write to disk
			String diskBeforeSession = Files.readString(playerJson, StandardCharsets.UTF_8);
			fx.controller.setExplicitEditTarget(SettingTier.SESSION);
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1), "stepSetting to SESSION succeeds");
			checkFloat(0.22f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A_PATH),
					"SESSION lanecover = 0.22");
			checkEq(diskBeforeSession, Files.readString(playerJson, StandardCharsets.UTF_8),
					"SESSION edit NEVER writes to config_player.json");

			// Live LaneRenderer & playSettingsStart synced immediately on IMMEDIATE edit!
			checkFloat(0.22f, fx.laneRenderer.getLanecover(), "live LaneRenderer updated to 0.22 immediately");
			checkFloat(0.22f, fx.playSettingsStart().getLanecover(), "playSettingsStart synced to 0.22");

			// Toggle ENABLE_LIFT in SESSION -> immediately updates live LaneRenderer!
			check(fx.controller.toggleSetting(PlaySettingKey.ENABLE_LIFT), "toggle ENABLE_LIFT in SESSION");
			check(fx.laneRenderer.isEnableLift(), "live LaneRenderer.isEnableLift() == true immediately");
			// Step DURATION in SESSION -> updates live LaneRenderer duration (7F.6: -5 Green Number step) + resets hispeed
			int durBefore = fx.laneRenderer.getDuration();
			int expectedDurAfter = InGameMenuController.greenNumberToDuration(
					InGameMenuController.durationToGreenNumber(durBefore) - 5);
			check(fx.controller.stepSetting(PlaySettingKey.DURATION, -1), "step DURATION -5 GN in SESSION");
			checkEq(expectedDurAfter, fx.laneRenderer.getDuration(), "live LaneRenderer duration stepped by -5 Green Number");
			// Step LANECOVER_MARGIN_LOW in SESSION -> updates live ControlInputProcessor!
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER_MARGIN_LOW, 1), "step LANECOVER_MARGIN_LOW");
			float ctrlMarginLow = (Float) getField(fx.control, ControlInputProcessor.class, "coverChangeMarginLow");
			checkFloat(0.002f, ctrlMarginLow, "ControlInputProcessor synced live coverChangeMarginLow=0.002");

			// Calling saveConfig(0) right after menu edits must NOT double-write or clobber MODE!
			invokeSaveConfig0(fx.player);
			checkFloat(0.20f, fx.playerConfig.getMode7().getPlayconfig().getLanecover(),
					"saveConfig(0) after menu SESSION edit does NOT clobber MODE lanecover");

			// undoSession(key) and undoAllSession()
			check(fx.controller.undoSession(PlaySettingKey.LANECOVER), "undoSession(LANECOVER) succeeds");
			checkFloat(0.21f, fx.laneRenderer.getLanecover(), "live LaneRenderer reverted to SKIN 0.21");
			check(fx.controller.undoAllSession(), "undoAllSession clears remaining SESSION overrides");
			check(!fx.laneRenderer.isEnableLift(), "live LaneRenderer enableLift reverted to false");
			checkEq(durBefore, fx.laneRenderer.getDuration(), "live LaneRenderer duration reverted");

			// 4. Persistent write to GLOBAL/MODE persists to disk; defaultSaveTarget + resetToInherit work
			fx.controller.setDefaultSaveTarget(SettingTier.SKIN);
			checkEq(SettingTier.SKIN, fx.controller.getDefaultSaveTarget(), "defaultSaveTarget set to SKIN");
			fx.controller.setExplicitEditTarget(SettingTier.GLOBAL);
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1), "step GLOBAL lanecover");
			// MODE stays 0.20, GLOBAL is now 0.21+0.01=0.22 (stepped from effective 0.21)
			String diskAfterPersistent = Files.readString(playerJson, StandardCharsets.UTF_8);
			check(!diskBeforeSession.equals(diskAfterPersistent), "persistent edit persisted to config_player.json");

			// 5. Scoped resetToDefault on Skin A NEVER clobbers parent MODE/GLOBAL, sibling Skin B, or disabled skins!
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.30f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.26f, SettingTier.MODE, Mode.BEAT_7K, null);
			// Sibling Skin B (enabled) and disabled Skin C
			fx.playerConfig.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_B_PATH, true);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.44f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_B_PATH);
			SkinSettingsOverride skinC = fx.playerConfig.getHierarchicalSettings().getOrCreateSkin(Mode.BEAT_7K, "skin/wave2/gamma_disabled.json");
			skinC.getValues().set(PlaySettingKey.LANECOVER, 0.55f); // disabled!
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.38f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A_PATH);

			fx.controller.setExplicitEditTarget(SettingTier.SKIN);
			check(fx.controller.resetToDefault(PlaySettingKey.LANECOVER), "scoped resetToDefault on Skin A");
			checkFloat(0.20f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A_PATH),
					"Skin A reset to built-in default 0.20");
			checkFloat(0.26f, fx.playerConfig.getMode7().getPlayconfig().getLanecover(),
					"parent MODE (0.26) NOT clobbered by scoped Skin A resetToDefault");
			checkFloat(0.30f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.LANECOVER),
					"parent GLOBAL (0.30) NOT clobbered by scoped Skin A resetToDefault");
			checkFloat(0.44f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_B_PATH),
					"sibling Skin B (0.44) NOT clobbered by scoped Skin A resetToDefault");
			checkFloat(0.55f, (Float) skinC.getValues().get(PlaySettingKey.LANECOVER),
					"disabled Skin C (0.55) NOT clobbered by scoped Skin A resetToDefault");

			// resetToInherit removes Skin A's override so Skin A falls back to MODE (0.26)
			check(fx.controller.resetToInherit(PlaySettingKey.LANECOVER), "resetToInherit on Skin A");
			checkFloat(0.26f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A_PATH),
					"Skin A inherits parent MODE (0.26) after resetToInherit");

			// 6. NO_SPEED course constraint blocks live LaneRenderer changes for speed/cover keys!
			CourseData noSpeedCourse = new CourseData();
			noSpeedCourse.setConstraint(new CourseData.CourseDataConstraint[] { CourseData.CourseDataConstraint.NO_SPEED });
			set(fx.resource, PlayerResource.class, "coursedata", noSpeedCourse);
			float lcBeforeNoSpeed = fx.laneRenderer.getLanecover();
			fx.controller.setExplicitEditTarget(SettingTier.SESSION);
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1), "controller writes SESSION under NO_SPEED");
			checkFloat(lcBeforeNoSpeed, fx.laneRenderer.getLanecover(),
					"NO_SPEED constraint blocks live LaneRenderer lanecover mutation");
			set(fx.resource, PlayerResource.class, "coursedata", null);
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3CustomPresetsUiFlow() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-presets-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			fx.menuState.openLivePlayMenu(false);
			fx.controller.openView(View.PRESETS);

			// Save slot 0, 1, 2 with distinct effective settings
			fx.resolver().set(PlaySettingKey.DURATION, 340, SettingTier.MODE, Mode.BEAT_7K, null);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.31f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(fx.controller.savePreset(0, "SpeedRun"), "savePreset slot 0");

			fx.resolver().set(PlaySettingKey.DURATION, 580, SettingTier.MODE, Mode.BEAT_7K, null);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.14f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(fx.controller.savePreset(1, "SlowRead"), "savePreset slot 1");

			fx.resolver().set(PlaySettingKey.DURATION, 460, SettingTier.MODE, Mode.BEAT_7K, null);
			check(fx.controller.savePreset(2, "DefaultMid"), "savePreset slot 2");

			List<PresetRow> rows = fx.controller.getPresetRows();
			checkEq(3, rows.size(), "3 preset rows");
			check(!rows.get(0).empty() && "SpeedRun".equals(rows.get(0).name()), "slot 0 populated");
			check(!rows.get(1).empty() && "SlowRead".equals(rows.get(1).name()), "slot 1 populated");
			check(!rows.get(2).empty() && "DefaultMid".equals(rows.get(2).name()), "slot 2 populated");

			// Applying to SKIN while skin override disabled MUST fail cleanly with statusError=true
			check(!fx.controller.isSkinOverrideEnabled(), "skin override disabled");
			check(!fx.controller.applyPreset(0, SettingTier.SKIN), "applyPreset(SKIN) rejected when skin override disabled");
			check(fx.controller.isStatusError(), "disabled SKIN preset apply sets statusError=true");

			// Apply slot 0 -> SESSION -> live LaneRenderer refreshes immediately, MODE untouched!
			check(fx.controller.applyPreset(0, SettingTier.SESSION), "applyPreset(0, SESSION)");
			checkEq(340, fx.laneRenderer.getDuration(), "live LaneRenderer duration refreshed to 340");
			checkFloat(0.31f, fx.laneRenderer.getLanecover(), "live LaneRenderer lanecover refreshed to 0.31");
			checkEq(460, fx.playerConfig.getMode7().getPlayconfig().getDuration(), "MODE untouched by SESSION preset");

			// Undo session, enable Skin A override, apply slot 1 -> SKIN -> live LaneRenderer refreshes to 580!
			fx.controller.undoAllSession();
			fx.controller.setSkinOverrideEnabled(true);
			check(fx.controller.applyPreset(1, SettingTier.SKIN), "applyPreset(1, SKIN) with enabled override");
			checkEq(580, fx.laneRenderer.getDuration(), "live LaneRenderer refreshed to Skin A preset 580");
			checkEq(460, fx.playerConfig.getMode7().getPlayconfig().getDuration(), "MODE untouched by SKIN preset");

			// Apply slot 0 -> MODE, clear slot 2, reload from disk & verify persistence
			fx.controller.setSkinOverrideEnabled(false);
			check(fx.controller.applyPreset(0, SettingTier.MODE), "applyPreset(0, MODE)");
			checkEq(340, fx.playerConfig.getMode7().getPlayconfig().getDuration(), "MODE updated to 340");
			check(fx.controller.clearPreset(2), "clearPreset(2)");
			check(fx.controller.getPresetRows().get(2).empty(), "slot 2 empty after clear");

			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(
					tempDir.toString(), fx.playerConfig.getId(), fx.config.getControllerBackend());
			check(reloaded != null, "reloaded PlayerConfig after preset ops");
			checkEq("SpeedRun", reloaded.getHierarchicalSettings().getPreset(0).getName(), "slot 0 persisted");
			checkEq(340, reloaded.getHierarchicalSettings().getPreset(0).getValues().get(PlaySettingKey.DURATION), "slot 0 duration persisted");
			checkEq("SlowRead", reloaded.getHierarchicalSettings().getPreset(1).getName(), "slot 1 persisted");
			check(reloaded.getHierarchicalSettings().getPreset(2).isEmpty(), "cleared slot 2 persisted empty");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4PlayerSwitchPendingRestartAndFailureSafety() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-playerswitch-");
		try {
			Path playerRoot = tempDir.resolve("players");
			Path tmpConfigSys = tempDir.resolve("config_sys.json");
			Files.createDirectories(playerRoot.resolve("alice"));
			Files.createDirectories(playerRoot.resolve("bob"));
			Files.createDirectories(playerRoot.resolve("broken"));

			Config config = new Config();
			config.setPlayerpath(playerRoot.toString());
			config.setPlayername("alice");

			PlayerConfig alice = new PlayerConfig();
			alice.setId("alice");
			alice.setName("Alice");
			alice.setEscAbortPressDuration(900);
			SettingsResolver rAlice = new SettingsResolver(alice);
			rAlice.set(PlaySettingKey.LANECOVER, 0.25f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(PlayerConfig.writeWithResult(playerRoot.toString(), alice), "wrote alice");

			PlayerConfig bob = new PlayerConfig();
			bob.setId("bob");
			bob.setName("Bob");
			bob.setEscAbortPressDuration(2300);
			new SettingsResolver(bob).set(PlaySettingKey.LANECOVER, 0.45f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(PlayerConfig.writeWithResult(playerRoot.toString(), bob), "wrote bob");

			// Corrupt JSON profile "broken"
			Path brokenJson = playerRoot.resolve("broken").resolve("config_player.json");
			Files.writeString(brokenJson, "{ corrupt json !!!", StandardCharsets.UTF_8);

			// Add live in-memory SESSION draft on Alice that MUST survive staging & failed switches
			rAlice.set(PlaySettingKey.LANECOVER, 0.77f, SettingTier.SESSION, Mode.BEAT_7K, null);

			MainController main = allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", alice);
			invokeSetSystemConfigPathForTest(main, tmpConfigSys);

			InGameMenuController controller = new InGameMenuController(main);
			menuState.setModeChangeListener(controller::onMenuModeChanged);
			menuState.openModal(false);
			controller.openView(View.PLAYER_PROFILE);

			// 1. Stage alice -> bob: PENDING_RESTART, menu STAYS OPEN on PLAYER_PROFILE!
			PlayerProfileSwitchHelper.CommitResult resBob = controller.requestSwitchToPlayer("bob");
			checkEq(PlayerProfileSwitchHelper.CommitStatus.PENDING_RESTART, resBob.status(), "alice->bob returns PENDING_RESTART");
			check(menuState.isOpen(), "menu STAYS OPEN after staging switch");
			checkEq(View.PLAYER_PROFILE, controller.getCurrentView(), "menu stays on PLAYER_PROFILE");
			check(controller.isPendingRestartSwitch(), "isPendingRestartSwitch() == true");
			checkEq("bob", controller.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == bob");
			String banner = controller.getPendingRestartBannerText();
			checkEq(MenuI18n.tf("menu.profile.pendingBanner", "alice", "bob"), banner,
					"banner matches localized pendingBanner for alice -> bob: " + banner);

			// Live process stays 100% on alice (ZERO bleed, SESSION preserved!)
			check(main.getPlayerConfig() == alice, "live main.player stays alice");
			checkEq("alice", config.getPlayername(), "live config.playername stays alice");
			checkFloat(0.77f, (Float) main.createSettingsResolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null),
					"alice live SESSION draft 0.77 preserved");
			check(Files.readString(tmpConfigSys, StandardCharsets.UTF_8).contains("\"bob\""),
					"tmp config_sys.json durably staged bob");

			// 2. Stage broken (corrupt JSON) WHILE bob is staged -> FAILED, preserves prior pending "bob", ZERO backups!
			PlayerProfileSwitchHelper.CommitResult resBroken = controller.requestSwitchToPlayer("broken");
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, resBroken.status(), "broken profile returns FAILED");
			check(controller.isStatusError(), "failed switch sets isStatusError=true");
			checkEq("bob", controller.getPendingPlayerSwitchId(), "prior pendingPlayerSwitchId (bob) preserved");
			check(main.getPlayerConfig() == alice, "live player stays alice after broken failure");
			checkFloat(0.77f, (Float) main.createSettingsResolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null),
					"alice SESSION draft preserved after broken failure");
			checkZeroBackupFiles(playerRoot);

			// 3. cancelPendingSwitch() restores tmpConfigSys to alice, clears pending & banner
			check(controller.cancelPendingSwitch(), "cancelPendingSwitch() succeeds");
			check(!controller.isPendingRestartSwitch(), "isPendingRestartSwitch() == false after cancel");
			checkEq(null, controller.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == null after cancel");
			checkEq("", controller.getPendingRestartBannerText(), "banner cleared after cancel");
			check(Files.readString(tmpConfigSys, StandardCharsets.UTF_8).contains("\"alice\""),
					"tmp config_sys.json restored to alice");

			// 4. Stage broken with no prior pending -> FAILED, pending stays null, ZERO backups
			PlayerProfileSwitchHelper.CommitResult resBroken2 = controller.requestSwitchToPlayer("broken");
			checkEq(PlayerProfileSwitchHelper.CommitStatus.FAILED, resBroken2.status(), "broken profile fails cleanly");
			checkEq(null, controller.getPendingPlayerSwitchId(), "pending stays null");
			checkFloat(0.77f, (Float) main.createSettingsResolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null),
					"alice SESSION draft still intact");
			checkZeroBackupFiles(playerRoot);
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 5 -----------------------------------------------------------------------------

	private static void testSection5PrePlayModalControllerNavigation() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-nav-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			// Add a second player "bob" + isolated config_sys.json for PLAYER_PROFILE nav check
			Path tmpConfigSys = tempDir.resolve("config_sys.json");
			invokeSetSystemConfigPathForTest(fx.main, tmpConfigSys);
			Files.createDirectories(tempDir.resolve("bob"));
			PlayerConfig bob = new PlayerConfig();
			bob.setId("bob");
			bob.setName("Bob");
			check(PlayerConfig.writeWithResult(tempDir.toString(), bob), "wrote bob for nav test");

			fx.menuState.openModal(true);
			checkEq(View.ROOT, fx.controller.getCurrentView(), "starts at ROOT");

			// 1. Navigate ROOT -> PLAY_SETTINGS via DOWN + CONFIRM
			List<RootAction> rootActions = fx.controller.getRootActions();
			int playSettingsIdx = indexOfAction(rootActions, RootActionId.PLAY_SETTINGS);
			for (int i = 0; i < playSettingsIdx; i++) {
				fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			}
			checkEq(playSettingsIdx, fx.controller.getFocusedIndex(), "focused on PLAY_SETTINGS");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq(View.PLAY_SETTINGS, fx.controller.getCurrentView(), "CONFIRM opened PLAY_SETTINGS");

			// Row 0 in PLAY_SETTINGS is HISPEED (non-bool): CONFIRM enters adjustMode, RIGHT steps, BACK exits adjustMode ONLY!
			float hsBefore = (Float) fx.controller.getSettingRows().get(0).effectiveValue();
			check(!fx.controller.isAdjustMode(), "adjustMode starts false");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			check(fx.controller.isAdjustMode(), "CONFIRM enters adjustMode");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			float hsAfterRight = (Float) fx.controller.getSettingRows().get(0).effectiveValue();
			check(hsAfterRight > hsBefore, "RIGHT increased HISPEED (" + hsBefore + " -> " + hsAfterRight + ")");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.LEFT);
			float hsAfterLeft = (Float) fx.controller.getSettingRows().get(0).effectiveValue();
			checkFloat(hsBefore, hsAfterLeft, "LEFT stepped HISPEED back to " + hsBefore);

			// First BACK exits adjustMode without leaving PLAY_SETTINGS
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.BACK);
			check(!fx.controller.isAdjustMode(), "first BACK exits adjustMode");
			checkEq(View.PLAY_SETTINGS, fx.controller.getCurrentView(), "first BACK stays in PLAY_SETTINGS");
			// Second BACK pops PLAY_SETTINGS -> ROOT
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.BACK);
			checkEq(View.ROOT, fx.controller.getCurrentView(), "second BACK pops to ROOT");
			check(fx.menuState.isOpen(), "menu still open at ROOT");
			// Third BACK closes menu
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.BACK);
			check(!fx.menuState.isOpen(), "third BACK closes menu");

			// 2. PRESETS navigation: LEFT/RIGHT cycles presetApplyTarget, CONFIRM saves empty / applies non-empty
			fx.menuState.openModal(true);
			fx.controller.openView(View.PRESETS);
			SettingTier initialTarget = fx.controller.getPresetApplyTarget();
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			check(fx.controller.getPresetApplyTarget() != initialTarget, "RIGHT cycles presetApplyTarget");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.LEFT);
			checkEq(initialTarget, fx.controller.getPresetApplyTarget(), "LEFT cycles presetApplyTarget back");
			// Slot 0 is empty -> CONFIRM saves
			check(fx.controller.getPresetRows().get(0).empty(), "slot 0 initially empty");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			check(!fx.controller.getPresetRows().get(0).empty(), "CONFIRM on empty slot 0 saves preset");
			// Modify MODE duration then CONFIRM on non-empty slot 0 -> applies back!
			fx.resolver().set(PlaySettingKey.DURATION, 777, SettingTier.MODE, Mode.BEAT_7K, null);
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq(500, fx.playerConfig.getMode7().getPlayconfig().getDuration(), "CONFIRM on filled slot 0 applied preset");

			// 3. PLAYER_PROFILE navigation: CONFIRM switches to bob, then DOWN to cancel row + CONFIRM cancels!
			fx.controller.openView(View.PLAYER_PROFILE);
			List<String> players = fx.controller.getAvailablePlayerIds();
			int bobIdx = players.indexOf("bob");
			check(bobIdx >= 0, "bob present in available players");
			for (int i = 0; i < bobIdx; i++) {
				fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			}
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq("bob", fx.controller.getPendingPlayerSwitchId(), "nav CONFIRM staged switch to bob");
			// Cancel row is at index players.size()
			while (fx.controller.getFocusedIndex() != players.size()) {
				fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			}
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq(null, fx.controller.getPendingPlayerSwitchId(), "nav CONFIRM on cancel row cleared pending switch");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 6 -----------------------------------------------------------------------------

	private static void testSection6DraggableSkinSettingsMetadataOffsetsAndClamping() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-skinsettings-");
		try {
			// Prepare real file choices for SkinHeader.CustomFile
			Path notesDir = tempDir.resolve("notes");
			Files.createDirectories(notesDir);
			Files.writeString(notesDir.resolve("blue.png"), "png1", StandardCharsets.UTF_8);
			Files.writeString(notesDir.resolve("red.png"), "png2", StandardCharsets.UTF_8);

			SkinHeader header = makeHeader(tempDir.resolve("play7.json").toString(), SkinType.PLAY_7KEYS, "Native7K");
			header.setCustomOptions(new SkinHeader.CustomOption[] {
					new SkinHeader.CustomOption("BGA Size", new int[] { 900, 901 }, new String[] { "Normal", "Full" }, "Normal")
			});
			header.setCustomFiles(new SkinHeader.CustomFile[] {
					new SkinHeader.CustomFile("Note Image", notesDir.toString().replace('\\', '/') + "/*.png", "blue.png")
			});
			header.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All Offset", OFFSET_ALL, true, true, true, true, true, true)
			});

			PlayFixture fx = new PlayFixture(tempDir);
			ProbePlaySkin skin = new ProbePlaySkin(header);
			SkinConfig.Offset initialOffset = makeOffset("All Offset", 10, -5, 2, 4, 15, 3);
			skin.getOffset().put(OFFSET_ALL, initialOffset);
			fx.player.setSkin(skin);

			// Populate live SkinOffset to match initial values
			SkinOffset liveOffset = fx.liveOffsets[OFFSET_ALL];
			checkFloat(10f, liveOffset.x, "initial live offset X=10");
			checkFloat(-5f, liveOffset.y, "initial live offset Y=-5");

			SkinSettingsController skinCtrl = new SkinSettingsController(
					fx.main, () -> List.of(header), fx.main::getOffset);
			InGameMenuController menuCtrl = new InGameMenuController(fx.main, skinCtrl);
			fx.menuState.setModeChangeListener(menuCtrl::onMenuModeChanged);
			fx.menuState.openLivePlayMenu(false);
			menuCtrl.openView(View.SKIN_SETTINGS);

			// 1. Verify native CustomOption (incl. Random), CustomFile, and 6-axis CustomOffset
			List<SkinSettingsController.OptionRow> optRows = skinCtrl.getOptionRows();
			checkEq(1, optRows.size(), "1 CustomOption loaded");
			check(optRows.get(0).labels().contains("Random"), "CustomOption includes Random choice");
			check(skinCtrl.stepOption(0, 1), "stepOption advances");
			checkEq("Full", skinCtrl.getOptionRows().get(0).currentLabel(), "stepOption -> Full");
			check(skinCtrl.stepOption(0, 1), "stepOption advances to Random");
			checkEq("Random", skinCtrl.getOptionRows().get(0).currentLabel(), "stepOption -> Random");

			List<SkinSettingsController.FileRow> fileRows = skinCtrl.getFileRows();
			checkEq(1, fileRows.size(), "1 CustomFile loaded");
			check(fileRows.get(0).choices().contains("blue.png") && fileRows.get(0).choices().contains("red.png"),
					"CustomFile discovered png choices");
			check(skinCtrl.stepFile(0, 1), "stepFile advances");

			List<SkinSettingsController.OffsetRow> offRows = skinCtrl.getOffsetRows();
			checkEq(1, offRows.size(), "1 CustomOffset loaded");
			for (int axis = 0; axis < SkinSettingsController.AXIS_COUNT; axis++) {
				check(offRows.get(0).isAxisEnabled(axis), "axis " + axis + " enabled");
			}

			// 2. stepOffset updates live SkinOffset immediately on all 6 axes (X/Y/W/H/R/A); cancel() reverts cleanly!
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 5), "step X +5");
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_Y, -3), "step Y -3");
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_W, 7), "step W +7");
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_H, -2), "step H -2");
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_R, 10), "step R +10");
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_A, 4), "step A +4");
			check(skinCtrl.hasUnsavedOffsetEdits(), "hasUnsavedOffsetEdits() == true");
			checkFloat(15f, liveOffset.x, "live X=15 immediately");
			checkFloat(-8f, liveOffset.y, "live Y=-8 immediately");
			checkFloat(9f, liveOffset.w, "live W=9 immediately");
			checkFloat(2f, liveOffset.h, "live H=2 immediately");
			checkFloat(25f, liveOffset.r, "live R=25 immediately");
			checkFloat(7f, liveOffset.a, "live A=7 immediately");

			skinCtrl.cancel();
			check(!skinCtrl.hasUnsavedOffsetEdits(), "cancel clears hasUnsavedOffsetEdits");
			checkFloat(10f, liveOffset.x, "cancel reverted X=10");
			checkFloat(-5f, liveOffset.y, "cancel reverted Y=-5");
			checkFloat(2f, liveOffset.w, "cancel reverted W=2");
			checkFloat(4f, liveOffset.h, "cancel reverted H=4");
			checkFloat(15f, liveOffset.r, "cancel reverted R=15");
			checkFloat(3f, liveOffset.a, "cancel reverted A=3");

			// 3. Stepping offset then backing out / closing via InGameMenuController also reverts live SkinOffset!
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 20), "step X +20");
			checkFloat(30f, liveOffset.x, "live X=30 before back");
			menuCtrl.handleBackAction();
			checkFloat(10f, liveOffset.x, "handleBackAction reverted live X=10");
			check(!skinCtrl.hasUnsavedOffsetEdits(), "unsaved offset edits cleared on back");

			menuCtrl.openView(View.SKIN_SETTINGS);
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_Y, 12), "step Y +12");
			checkFloat(7f, liveOffset.y, "live Y=7 before closeMenu");
			menuCtrl.closeMenu();
			checkFloat(-5f, liveOffset.y, "closeMenu reverted live Y=-5");

			// 4. Viewport clamping & dragBy geometry (never lost off-screen even under extreme drags or tiny viewports!)
			skinCtrl.setPanelSize(430f, 540f);
			skinCtrl.dragBy(99999f, 99999f, 1280f, 720f);
			checkFloat(1280f - 430f, skinCtrl.getPanelX(), "extreme +dx clamped to vpW - panelW");
			checkFloat(720f - 540f, skinCtrl.getPanelY(), "extreme +dy clamped to vpH - panelH");

			skinCtrl.dragBy(-99999f, -99999f, 1280f, 720f);
			checkFloat(0f, skinCtrl.getPanelX(), "extreme -dx clamped to 0");
			checkFloat(0f, skinCtrl.getPanelY(), "extreme -dy clamped to 0");

			// Small viewport (smaller than panel itself) -> clamped to [0, 0]
			skinCtrl.dragBy(200f, 200f, 300f, 400f);
			checkFloat(0f, skinCtrl.getPanelX(), "small viewport X clamped to 0");
			checkFloat(0f, skinCtrl.getPanelY(), "small viewport Y clamped to 0");

			skinCtrl.clampToViewport(1920f, 1080f);
			check(skinCtrl.getPanelX() >= 0f && skinCtrl.getPanelX() <= 1920f - 430f, "clamped X in range");
			check(skinCtrl.getPanelY() >= 0f && skinCtrl.getPanelY() <= 1080f - 540f, "clamped Y in range");

			// 5. ZERO references to SkinPropertyMapper in SkinSettingsController & SkinSettingsPanel!
			String ctrlSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsController.java"), StandardCharsets.UTF_8);
			String panelSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsPanel.java"), StandardCharsets.UTF_8);
			check(!ctrlSrc.contains("SkinPropertyMapper"), "SkinSettingsController has ZERO references to SkinPropertyMapper");
			check(!panelSrc.contains("SkinPropertyMapper"), "SkinSettingsPanel has ZERO references to SkinPropertyMapper");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 7 -----------------------------------------------------------------------------

	private static void testSection7LivePlayAndNonPlaySkinSwitchingAndF5Coexistence() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-skinswitch-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);

			// 1. BMSPlayer.canSwitchSkinFromMenu() vs F5 canPreviewSkin() coexistence
			fx.resource.setPlayMode(BMSPlayerMode.PLAY);
			fx.timer.setTimerOff(TIMER_PLAY);
			for (int allowedState : new int[] {
					BMSPlayer.STATE_PRELOAD, BMSPlayer.STATE_READY, BMSPlayer.STATE_PLAY, BMSPlayer.STATE_PRACTICE }) {
				set(fx.player, BMSPlayer.class, "state", allowedState);
				check(fx.player.canSwitchSkinFromMenu(), "canSwitchSkinFromMenu() true in state " + allowedState);
			}
			for (int disallowedState : new int[] {
					BMSPlayer.STATE_FAILED, BMSPlayer.STATE_FINISHED, BMSPlayer.STATE_PRACTICE_FINISHED }) {
				set(fx.player, BMSPlayer.class, "state", disallowedState);
				check(!fx.player.canSwitchSkinFromMenu(), "canSwitchSkinFromMenu() false in state " + disallowedState);
			}
			// F5 canPreviewSkin() remains PRACTICE-only!
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			fx.resource.setPlayMode(BMSPlayerMode.PLAY);
			check(!fx.player.canPreviewSkin(), "F5 canPreviewSkin() false in STATE_PLAY");
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_READY);
			fx.resource.setPlayMode(BMSPlayerMode.PRACTICE);
			check(!fx.player.canPreviewSkin(), "F5 canPreviewSkin() false in STATE_READY");
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PRACTICE);
			check(fx.player.canPreviewSkin(), "F5 canPreviewSkin() true in STATE_PRACTICE with PRACTICE mode & TIMER_PLAY off");

			// 2. Live STATE_PLAY Skin A -> Skin B switch via SkinSettingsController + injected loader
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			fx.resource.setPlayMode(BMSPlayerMode.PLAY);

			SkinHeader headerA = makeHeader(SKIN_A_PATH, SkinType.PLAY_7KEYS, "SkinA");
			SkinHeader headerB = makeHeader(SKIN_B_PATH, SkinType.PLAY_7KEYS, "SkinB");
			ProbePlaySkin skinA = new ProbePlaySkin(headerA);
			skinA.getOffset().put(OFFSET_NOTES_1P, makeOffset("NotesA", 1, 2, 3, 4, 5, 6));
			fx.player.setSkin(skinA);

			// Configure Skin A override (lanecover=0.30) and Skin B override (lanecover=0.45, lift=0.18), plus SESSION enableHidden=true
			fx.playerConfig.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_A_PATH, true);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.30f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A_PATH);
			fx.playerConfig.getHierarchicalSettings().setSkinOverrideEnabled(Mode.BEAT_7K, SKIN_B_PATH, true);
			fx.resolver().set(PlaySettingKey.LANECOVER, 0.45f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_B_PATH);
			fx.resolver().set(PlaySettingKey.LIFT, 0.18f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_B_PATH);
			fx.resolver().set(PlaySettingKey.ENABLE_HIDDEN, true, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A_PATH);
			fx.player.refreshAllLivePlaySettingsFromMenu();
			checkFloat(0.30f, fx.laneRenderer.getLanecover(), "starting on Skin A lanecover=0.30");

			// Simulate a mid-song START+scratch lanecover adjustment on Skin A (0.30 -> 0.33) BEFORE switching to Skin B!
			fx.laneRenderer.setLanecover(0.33f);
			Object rhythmBefore = getField(fx.player, BMSPlayer.class, "rhythm");

			ProbePlaySkin skinB = new ProbePlaySkin(headerB);
			skinB.getOffset().put(OFFSET_ALL, makeOffset("AllB", 7, 8, 9, 10, 11, 12));
			fx.injectedLoader.set((type, cfg) -> skinB);

			SkinSettingsController skinCtrl = new SkinSettingsController(
					fx.main, () -> List.of(headerA, headerB), fx.main::getOffset);
			skinCtrl.refresh();
			check(skinCtrl.stepSkin(1), "select Skin B");
			check(skinCtrl.isSwitchingToDifferentSkin(), "switching == true");
			check(skinCtrl.applyLive(), "Skin A -> Skin B live swap succeeds in STATE_PLAY");

			check(fx.player.getSkin() == skinB, "active PlaySkin replaced with skinB");
			check(skinB.prepared && skinA.disposals == 1, "skinB prepared and skinA disposed");
			check(getField(fx.player, BMSPlayer.class, "rhythm") != rhythmBefore, "rhythm rebuilt on swap");
			check(SkinCatalog.samePath(SKIN_B_PATH, fx.player.getActiveSkinKey()), "activeSkinKey updated to Skin B");
			check(fx.playerConfig.getSkinHistory(PlaySide.P1) != null && fx.playerConfig.getSkinHistory(PlaySide.P1).length >= 2,
					"skinHistory recorded previous & selected skins");
			// Mid-song START+scratch diff on Skin A (0.33) flushed to Skin A's target tier BEFORE switching!
			checkFloat(0.33f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, SKIN_A_PATH),
					"Skin A mid-song diff 0.33 flushed to Skin A tier before switch");
			// Skin B's resolved settings applied while preserving SESSION override (enableHidden=true)!
			checkFloat(0.45f, fx.laneRenderer.getLanecover(), "live LaneRenderer switched to Skin B lanecover=0.45");
			checkFloat(0.18f, fx.laneRenderer.getLiftRegion(), "live LaneRenderer switched to Skin B lift=0.18");
			check(fx.laneRenderer.isEnableHidden(), "SESSION enableHidden=true preserved across skin switch");

			// 3. Failed Skin C load (null AND prepare throw) preserves Skin B, restores offsets atomically, sets statusError!
			SkinHeader headerC = makeHeader("skin/wave2/broken_play7.json", SkinType.PLAY_7KEYS, "SkinC");
			SkinSettingsController failCtrl = new SkinSettingsController(
					fx.main, () -> List.of(headerB, headerC), fx.main::getOffset);
			failCtrl.refresh();
			// Case 3a: loader returns null
			fx.injectedLoader.set((type, cfg) -> null);
			failCtrl.selectSkinIndex(1);
			check(!failCtrl.applyLive(), "null loader fails cleanly");
			check(failCtrl.isStatusError(), "null loader sets isStatusError=true");
			check(fx.player.getSkin() == skinB && skinB.disposals == 0, "skinB preserved on null loader");
			check(SkinCatalog.samePath(SKIN_B_PATH, fx.player.getActiveSkinKey()), "activeSkinKey stays Skin B");
			checkFloat(7f, fx.liveOffsets[OFFSET_ALL].x, "offsets preserved on null loader");

			// Case 3b: loader returns candidate that throws during prepare()
			ProbePlaySkin brokenSkin = new ProbePlaySkin(headerC);
			brokenSkin.failPrepare = true;
			brokenSkin.getOffset().put(OFFSET_ALL, makeOffset("Broken", 99, 99, 99, 99, 99, 99));
			fx.injectedLoader.set((type, cfg) -> brokenSkin);
			failCtrl.selectSkinIndex(1);
			check(!failCtrl.applyLive(), "throwing prepare() fails cleanly");
			check(failCtrl.isStatusError(), "throwing prepare() sets isStatusError=true");
			check(fx.player.getSkin() == skinB && skinB.disposals == 0 && brokenSkin.disposals == 1,
					"skinB preserved and broken candidate disposed");
			checkFloat(7f, fx.liveOffsets[OFFSET_ALL].x, "live offset X atomically rolled back to 7");
			checkFloat(12f, fx.liveOffsets[OFFSET_ALL].a, "live offset A atomically rolled back to 12");

			// 4. Same-skin option/offset update (switching == false) does NOT clobber live LaneRenderer!
			fx.laneRenderer.setLanecover(0.39f); // unsaved mid-song tweak
			ProbePlaySkin skinBReloaded = new ProbePlaySkin(headerB);
			fx.injectedLoader.set((type, cfg) -> skinBReloaded);
			SkinConfig.Property sameSkinDraft = new SkinConfig.Property();
			check(fx.player.applyInGameMenuSkinChange(null, sameSkinDraft), "same-skin reload succeeds");
			check(fx.player.getSkin() == skinBReloaded, "skinBReloaded active");
			checkFloat(0.39f, fx.laneRenderer.getLanecover(), "same-skin reload does NOT clobber live LaneRenderer lanecover");

			// 5. HSReplay (restoredHSReplayConfig != null) skin switch does NOT clobber replay HS!
			PlayConfig replayCfg = new PlayConfig();
			replayCfg.setDuration(615);
			replayCfg.setLanecover(0.51f);
			set(fx.player, BMSPlayer.class, "restoredHSReplayConfig", replayCfg);
			fx.laneRenderer.setDuration(615);
			fx.laneRenderer.setLanecover(0.51f);
			ProbePlaySkin skinAReplay = new ProbePlaySkin(headerA);
			fx.injectedLoader.set((type, cfg) -> skinAReplay);
			check(fx.player.applyInGameMenuSkinChange(headerA, null), "HSReplay skin switch succeeds");
			checkEq(615, fx.laneRenderer.getDuration(), "HSReplay switch does NOT clobber replay duration");
			checkFloat(0.51f, fx.laneRenderer.getLanecover(), "HSReplay switch does NOT clobber replay lanecover");
			set(fx.player, BMSPlayer.class, "restoredHSReplayConfig", null);

			// 6. Non-play MainState (MusicSelector, MusicResult, CourseResult): getActiveSkinType + wrong class / null rollback!
			TestableMusicSelector select = allocate(TestableMusicSelector.class);
			select.loaderRef = new AtomicReference<>();
			set(select, MainState.class, "main", fx.main);
			set(select, MainState.class, "resource", fx.resource);
			set(select, MainState.class, "timer", new TimerManager());
			SkinHeader selHeaderA = makeHeader("skin/wave2/select_a.json", SkinType.MUSIC_SELECT, "SelectA");
			SkinHeader selHeaderB = makeHeader("skin/wave2/select_b.json", SkinType.MUSIC_SELECT, "SelectB");
			ProbeSelectSkin selSkinA = new ProbeSelectSkin(selHeaderA);
			selSkinA.getOffset().put(OFFSET_ALL, makeOffset("SelOff", 21, 22, 0, 0, 0, 0));
			select.setSkin(selSkinA);
			checkEq(SkinType.MUSIC_SELECT, select.getActiveSkinType(), "MusicSelector activeSkinType == MUSIC_SELECT");

			// Wrong skin class (PlaySkin returned for MusicSelector) rejected + disposed, selSkinA & offsets kept!
			ProbePlaySkin wrongClassSkin = new ProbePlaySkin(selHeaderB);
			select.loaderRef.set((type, cfg) -> wrongClassSkin);
			check(!select.applyInGameMenuSkinChange(selHeaderB, null), "wrong skin class rejected on MusicSelector");
			check(select.getSkin() == selSkinA && wrongClassSkin.disposals == 1, "wrong class disposed, selSkinA kept");
			checkFloat(21f, fx.liveOffsets[OFFSET_ALL].x, "MusicSelector offset preserved on wrong class");

			// Load failure (exception) rejected cleanly
			select.loaderRef.set((type, cfg) -> { throw new RuntimeException("boom"); });
			check(!select.applyInGameMenuSkinChange(selHeaderB, null), "throwing loader rejected on MusicSelector");
			check(select.getSkin() == selSkinA, "selSkinA preserved on loader exception");

			// Valid MusicSelectSkin succeeds
			ProbeSelectSkin selSkinB = new ProbeSelectSkin(selHeaderB);
			select.loaderRef.set((type, cfg) -> selSkinB);
			check(select.applyInGameMenuSkinChange(selHeaderB, null), "valid MusicSelectSkin swap succeeds");
			check(select.getSkin() == selSkinB && selSkinA.disposals == 1, "selSkinB active, selSkinA disposed");

			// Verify MusicResult and CourseResult active skin types
			MusicResult mres = allocate(MusicResult.class);
			CourseResult cres = allocate(CourseResult.class);
			checkEq(SkinType.RESULT, mres.getActiveSkinType(), "MusicResult activeSkinType == RESULT");
			checkEq(SkinType.COURSE_RESULT, cres.getActiveSkinType(), "CourseResult activeSkinType == COURSE_RESULT");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 8 -----------------------------------------------------------------------------

	private static void testSection8EscAbortProgressHudAndLiveMenuZeroLnDrop() throws Exception {
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try {
			// Part A: ESC long-press progress HUD hook monotonic [0..1] + 0f in MODAL / STATE_FAILED / STATE_FINISHED
			PlayFixture fx = new PlayFixture(null);
			fx.playerConfig.setEscAbortPressDuration(1000);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

			AtomicLong fakeNow = new AtomicLong(5_000_000_000L);
			Method setClock = ControlInputProcessor.class.getDeclaredMethod("setNanoClockForTest", LongSupplier.class);
			setClock.setAccessible(true);
			setClock.invoke(fx.control, (LongSupplier) fakeNow::get);

			check(!fx.player.isEscAbortHolding(), "not holding ESC initially");
			checkFloat(0f, fx.player.getEscAbortHoldProgress(), "initial progress == 0f");

			setControlKey(fx.input, ControlKeys.ESCAPE, true, 1000L);
			fx.control.input();
			check(fx.player.isEscAbortHolding(), "holding ESC in STATE_PLAY");
			check(!fx.player.isEscAbortRingVisible(), "ring hidden at 0ms <= 100ms");
			float p0 = fx.player.getEscAbortHoldProgress();

			fakeNow.addAndGet(250L * MS_TO_NS);
			fx.control.input();
			check(fx.player.isEscAbortRingVisible(), "ring visible at 250ms > 100ms");
			float p25 = fx.player.getEscAbortHoldProgress();

			fakeNow.addAndGet(250L * MS_TO_NS);
			fx.control.input();
			float p50 = fx.player.getEscAbortHoldProgress();

			fakeNow.addAndGet(400L * MS_TO_NS);
			fx.control.input();
			float p90 = fx.player.getEscAbortHoldProgress();

			check(p0 >= 0f && p25 > p0 && p50 > p25 && p90 > p50 && p90 <= 1f,
					"ESC abort progress ramps monotonically [0..1]: " + p0 + " -> " + p25 + " -> " + p50 + " -> " + p90);

			// MODAL menu suppresses abort progress HUD to 0f / false
			fx.menuState.openModal(false);
			check(!fx.player.isEscAbortHolding(), "isEscAbortHolding() false when MODAL menu is open");
			checkFloat(0f, fx.player.getEscAbortHoldProgress(), "progress 0f when MODAL menu is open");
			fx.menuState.close();

			// LIVE_PLAY_MENU still allows ESC long-press abort HUD!
			fx.menuState.openLivePlayMenu(false);
			check(fx.player.isEscAbortHolding(), "isEscAbortHolding() true in LIVE_PLAY_MENU");
			check(fx.player.getEscAbortHoldProgress() > 0.85f, "progress remains visible in LIVE_PLAY_MENU");

			// STATE_FAILED and STATE_FINISHED return false / 0f
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_FAILED);
			check(!fx.player.isEscAbortHolding() && fx.player.getEscAbortHoldProgress() == 0f,
					"STATE_FAILED reports 0f progress");
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_FINISHED);
			check(!fx.player.isEscAbortHolding() && fx.player.getEscAbortHoldProgress() == 0f,
					"STATE_FINISHED reports 0f progress");

			// Part B: LIVE_PLAY_MENU + LivePlayMenuInputFilter + InGameMenuController (ROOT <-> SKIN_SETTINGS) ZERO LN DROP!
			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			Config config = new Config();
			PlayerConfig pcfg = new PlayerConfig();
			PlayModeConfig.KeyboardConfig kb = pcfg.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT
			});
			kb.setStart(Keys.Q);
			kb.setSelect(Keys.W);

			realInput = KeyboardQueueTestSupport.input(config, pcfg, new Array<>());
			realInput.setKeyboardConfig(kb);
			realInput.resetAllKeyState();
			realInput.beginInputJudge(null, null, null, false);

			MainController main = allocate(MainController.class);
			SkinOffset[] liveOffsets = new SkinOffset[MainController.offsetCount];
			Arrays.setAll(liveOffsets, i -> new SkinOffset());
			set(main, MainController.class, "offset", liveOffsets);
			InGameMenuState liveMenuState = new InGameMenuState();
			set(main, MainController.class, "inGameMenuState", liveMenuState);
			set(main, MainController.class, "input", realInput);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", pcfg);

			SkinHeader playHeader = makeHeader(SKIN_A_PATH, SkinType.PLAY_7KEYS, "LivePlaySkin");
			playHeader.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All", OFFSET_ALL, true, true, false, false, false, false)
			});
			ProbePlaySkin playSkin = new ProbePlaySkin(playHeader);
			BMSPlayer livePlayer = allocate(BMSPlayer.class);
			PlayerResource liveRes = allocate(PlayerResource.class);
			set(liveRes, PlayerResource.class, "pconfig", pcfg);
			set(liveRes, PlayerResource.class, "config", config);
			BMSModel liveModel = new BMSModel();
			liveModel.setMode(Mode.BEAT_7K);
			liveModel.setAllTimeLine(new TimeLine[0]);
			set(livePlayer, MainState.class, "main", main);
			set(livePlayer, MainState.class, "resource", liveRes);
			set(livePlayer, MainState.class, "timer", new TimerManager());
			set(livePlayer, BMSPlayer.class, "model", liveModel);
			set(livePlayer, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			livePlayer.setSkin(playSkin);
			set(main, MainController.class, "current", livePlayer);

			SkinSettingsController liveSkinCtrl = new SkinSettingsController(
					main, () -> List.of(playHeader), main::getOffset);
			InGameMenuController liveMenuCtrl = new InGameMenuController(main, liveSkinCtrl);
			final BMSPlayerInputProcessor inputRef = realInput;
			liveMenuState.setModeChangeListener(next -> {
				inputRef.setLiveMenuInput(next == MenuInputMode.LIVE_PLAY_MENU);
				liveMenuCtrl.onMenuModeChanged(next);
			});

			// Hold LN lane 0
			JudgeEventQueue queue = realInput.getJudgeEventQueue();
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long genBefore = getInputBoundaryGeneration(realInput);
			check(realInput.getKeyState(0) && queue.available() == 1, "LN lane 0 held before opening live menu");

			// Open LIVE_PLAY_MENU (centered ROOT), interact with filter, switch to draggable SKIN_SETTINGS, drag & edit offset, switch back to ROOT, close!
			liveMenuState.openLivePlayMenu(false);
			AtomicInteger delegateMouseEvents = new AtomicInteger();
			InGameMenuState.LivePlayMenuInputFilter filter = new InGameMenuState.LivePlayMenuInputFilter(
					new InputAdapter() {
						@Override public boolean touchDown(int x, int y, int p, int b) { delegateMouseEvents.incrementAndGet(); return true; }
						@Override public boolean touchDragged(int x, int y, int p) { delegateMouseEvents.incrementAndGet(); return true; }
						@Override public boolean scrolled(float ax, float ay) { delegateMouseEvents.incrementAndGet(); return false; }
					},
					realInput, liveMenuState::isLivePlayMenu, () -> false);

			check(!liveMenuState.isDraggablePanelActive(), "starts centered on ROOT");
			liveMenuCtrl.openView(View.SKIN_SETTINGS);
			check(liveMenuState.isDraggablePanelActive(), "switched to draggable SKIN_SETTINGS");
			check(filter.touchDown(40, 80, 0, Input.Buttons.LEFT), "mouse click reaches draggable panel");
			check(filter.touchDragged(140, 180, 0), "mouse drag reaches draggable panel");
			check(filter.scrolled(0f, -1f), "scroll consumed in draggable panel");
			check(!filter.keyDown(Keys.Z), "held lane key Z still blocked from leaking to panel");
			liveSkinCtrl.dragBy(100f, 50f, 1280f, 720f);
			liveSkinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 5);
			// Switch back to centered ROOT, then close
			liveMenuCtrl.handleBackAction();
			check(!liveMenuState.isDraggablePanelActive() && liveMenuCtrl.getCurrentView() == View.ROOT,
					"returned to centered ROOT");
			liveMenuCtrl.closeMenu();

			// Verify ZERO LN disruption throughout entire centered <-> draggable sequence!
			check(!realInput.isOverlayInput(), "isOverlayInput() stayed false throughout");
			check(!realInput.isLiveMenuInput(), "liveMenuInput false after close");
			checkEq(genBefore, getInputBoundaryGeneration(realInput), "0 inputBoundaryGeneration increments");
			check(realInput.getKeyState(0), "LN lane 0 STILL held after centered<->draggable & close");
			checkEq(1, queue.available(), "0 synthetic key-ups during entire menu session");
			checkEq(3, delegateMouseEvents.get(), "delegate received all 3 mouse/scroll events");

			// Final genuine LN release
			realInput.keyboardKeyChanged(90_000L, 0, false);
			JudgeEventQueue.Batch batch = new JudgeEventQueue.Batch();
			queue.drain(batch);
			checkEq(2, batch.size, "JudgeEventQueue contains ONLY genuine press + release");
			check(batch.pressed[0] && !batch.pressed[1] && batch.times[0] == 10_000L && batch.times[1] == 90_000L,
					"exact press & release timestamps intact");
		} finally {
			if (realInput != null) {
				realInput.dispose();
			}
			Gdx.input = previousGdxInput;
		}
		passedSections++;
	}

	// ---- Section 9 -----------------------------------------------------------------------------

	private static void testSection9StrictExplicitEditTargetIsolationAndZeroSilentFallback() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-sec9-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			fx.menuState.openLivePlayMenu(false);
			fx.controller.openView(View.PLAY_SETTINGS);

			// Setup: MODE LIFT = 0.35, GLOBAL LIFT = 0.42, Skin A override enabled (NO LIFT override on Skin A), Skin B untouched
			fx.resolver().set(PlaySettingKey.LIFT, 0.42f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			fx.resolver().set(PlaySettingKey.LIFT, 0.35f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(fx.controller.setSkinOverrideEnabled(true), "enable Skin A override");
			fx.controller.setExplicitEditTarget(SettingTier.SKIN);

			// 1. SettingRow metadata under explicitEditTarget=SKIN: LIFT editable at SKIN, JUDGETIMING & ESC_ABORT not editable!
			List<SettingRow> rows = fx.controller.getSettingRows();
			SettingRow liftRow = findSettingRow(rows, PlaySettingKey.LIFT);
			SettingRow jtRow = findSettingRow(rows, PlaySettingKey.JUDGETIMING);
			SettingRow escRow = findSettingRow(rows, PlaySettingKey.ESC_ABORT_PRESS_DURATION);
			checkEq(SettingTier.SKIN, liftRow.saveTarget(), "LIFT saveTarget == SKIN");
			check(liftRow.isEditableAtTarget(), "LIFT isEditableAtTarget() == true at SKIN");
			checkEq(null, jtRow.saveTarget(), "JUDGETIMING saveTarget == null at SKIN");
			check(!jtRow.isEditableAtTarget(), "JUDGETIMING isEditableAtTarget() == false at SKIN");
			checkEq(null, escRow.saveTarget(), "ESC_ABORT_PRESS_DURATION saveTarget == null at SKIN");
			check(!escRow.isEditableAtTarget(), "ESC_ABORT_PRESS_DURATION isEditableAtTarget() == false at SKIN");

			// 2. Clicking resetToInherit(LIFT) TWICE on Skin A (no Skin A LIFT override) returns false both times
			//    and NEVER deletes MODE (0.35), GLOBAL (0.42), or Skin B effective LIFT (0.35)!
			check(!fx.controller.resetToInherit(PlaySettingKey.LIFT), "resetToInherit(LIFT) #1 returns false");
			check(!fx.controller.resetToInherit(PlaySettingKey.LIFT), "resetToInherit(LIFT) #2 returns false");
			checkFloat(0.35f, (Float) fx.resolver().effectiveValue(PlaySettingKey.LIFT, Mode.BEAT_7K, SKIN_B_PATH),
					"Skin B effective LIFT stays 0.35");
			checkFloat(0.35f, fx.playerConfig.getMode7().getPlayconfig().getLift(), "MODE LIFT stays 0.35");
			check(!fx.playerConfig.getHierarchicalSettings().isModeFollowingGlobal(Mode.BEAT_7K, PlaySettingKey.LIFT),
					"MODE LIFT did not revert to followGlobal");
			checkFloat(0.42f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.LIFT),
					"GLOBAL LIFT stays 0.42 (NOT deleted)");

			// 3. Zero silent fallback under explicitEditTarget=SKIN for GLOBAL-only / PLAYER-only keys!
			final int defaultAbortMs = PlayerConfig.ESC_ABORT_PRESS_DURATION_DEFAULT;
			checkEq(defaultAbortMs, fx.playerConfig.getEscAbortPressDuration(), "baseline escAbortPressDuration == default");
			checkEq(0, fx.playerConfig.getJudgetiming(), "baseline judgetiming == 0");
			check(!fx.controller.stepSetting(PlaySettingKey.ESC_ABORT_PRESS_DURATION, 1),
					"stepSetting(ESC_ABORT) rejected at explicit SKIN");
			check(fx.controller.isStatusError(), "statusError=true on rejected ESC_ABORT at SKIN");
			checkEq(defaultAbortMs, fx.playerConfig.getEscAbortPressDuration(), "escAbortPressDuration stayed default");

			check(!fx.controller.stepSetting(PlaySettingKey.JUDGETIMING, 1),
					"stepSetting(JUDGETIMING) rejected at explicit SKIN");
			check(fx.controller.isStatusError(), "statusError=true on rejected JUDGETIMING at SKIN");
			checkEq(0, fx.playerConfig.getJudgetiming(), "judgetiming stayed 0");

			// 4. Zero silent fallback under explicitEditTarget=SESSION for ESC_ABORT_PRESS_DURATION (GLOBAL-only)!
			fx.controller.setExplicitEditTarget(SettingTier.SESSION);
			check(!fx.controller.stepSetting(PlaySettingKey.ESC_ABORT_PRESS_DURATION, 1),
					"stepSetting(ESC_ABORT) rejected at explicit SESSION");
			check(fx.controller.isStatusError(), "statusError=true on rejected ESC_ABORT at SESSION");
			checkEq(defaultAbortMs, fx.playerConfig.getEscAbortPressDuration(), "escAbortPressDuration stayed default at SESSION");

			// 5. Under explicitEditTarget=SKIN with skin override OFF: saveTarget==null and step/resetToInherit/resetToDefault all reject cleanly!
			check(fx.controller.setSkinOverrideEnabled(false), "disable Skin A override");
			fx.controller.setExplicitEditTarget(SettingTier.SKIN);
			SettingRow liftDisabledRow = findSettingRow(fx.controller.getSettingRows(), PlaySettingKey.LIFT);
			checkEq(null, liftDisabledRow.saveTarget(), "LIFT saveTarget == null when skin override OFF");
			check(!liftDisabledRow.isEditableAtTarget(), "LIFT isEditableAtTarget() == false when skin override OFF");

			check(!fx.controller.stepSetting(PlaySettingKey.LIFT, 1), "stepSetting(LIFT) rejected when skin override OFF");
			check(fx.controller.isStatusError(), "stepSetting sets statusError=true");
			check(!fx.controller.resetToInherit(PlaySettingKey.LIFT), "resetToInherit(LIFT) rejected when skin override OFF");
			check(!fx.controller.resetToDefault(PlaySettingKey.LIFT), "resetToDefault(LIFT) rejected when skin override OFF");
			checkFloat(0.35f, fx.playerConfig.getMode7().getPlayconfig().getLift(), "MODE LIFT untouched (0.35)");
			checkFloat(0.42f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.LIFT),
					"GLOBAL LIFT untouched (0.42)");

			// 6. Auto mode (explicitEditTarget == null) with defaultSaveTarget == SKIN (#leads #433):
			//    GLOBAL HISPEED=2.45, MODE HISPEED=1.55, Skin A override enabled with NO HISPEED override.
			//    Row displays source=MODE, saveTarget=SKIN -> clicking resetToInherit TWICE must be a safe no-op
			//    and NEVER clear MODE (1.55) or GLOBAL (2.45) or change sibling Skin B!
			fx.resolver().set(PlaySettingKey.HISPEED, 2.45f, SettingTier.GLOBAL, Mode.BEAT_7K, null);
			fx.resolver().set(PlaySettingKey.HISPEED, 1.55f, SettingTier.MODE, Mode.BEAT_7K, null);
			check(fx.controller.setSkinOverrideEnabled(true), "re-enable Skin A override for auto-mode check");
			check(fx.controller.setDefaultSaveTarget(SettingTier.SKIN), "set defaultSaveTarget=SKIN");
			fx.controller.setExplicitEditTarget(null);

			SettingRow hsAutoSkinRow = findSettingRow(fx.controller.getSettingRows(), PlaySettingKey.HISPEED);
			checkEq(SettingTier.MODE, hsAutoSkinRow.sourceTier(), "auto-SKIN HISPEED sourceTier == MODE");
			checkEq(SettingTier.SKIN, hsAutoSkinRow.saveTarget(), "auto-SKIN HISPEED saveTarget == SKIN");

			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SKIN resetToInherit #1 is no-op");
			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SKIN resetToInherit #2 is no-op");
			checkFloat(1.55f, (Float) fx.resolver().effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, SKIN_B_PATH),
					"Skin B HISPEED stays 1.55");
			checkFloat(1.55f, fx.playerConfig.getMode7().getPlayconfig().getHispeed(), "MODE HISPEED stays 1.55");
			checkFloat(2.45f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.HISPEED),
					"GLOBAL HISPEED stays 2.45");

			// When Skin A DOES have a SKIN override (2.10), #1 clears ONLY Skin A (back to 1.55) and #2 is no-op!
			fx.resolver().set(PlaySettingKey.HISPEED, 2.10f, SettingTier.SKIN, Mode.BEAT_7K, SKIN_A_PATH);
			check(fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SKIN resetToInherit clears Skin A override");
			checkFloat(1.55f, (Float) fx.resolver().effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, SKIN_A_PATH),
					"Skin A falls back to MODE 1.55");
			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SKIN resetToInherit #2 after clear is no-op");
			checkFloat(1.55f, (Float) fx.resolver().effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, SKIN_B_PATH),
					"Skin B HISPEED still 1.55");
			checkFloat(2.45f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.HISPEED),
					"GLOBAL HISPEED still 2.45");

			// 7. Auto mode (explicitEditTarget == null) with defaultSaveTarget == SESSION:
			//    Row displays source=MODE, saveTarget=SESSION -> resetToInherit ONLY clears SESSION, NEVER MODE/GLOBAL!
			check(fx.controller.setDefaultSaveTarget(SettingTier.SESSION), "set defaultSaveTarget=SESSION");
			SettingRow hsAutoSessionRow = findSettingRow(fx.controller.getSettingRows(), PlaySettingKey.HISPEED);
			checkEq(SettingTier.MODE, hsAutoSessionRow.sourceTier(), "auto-SESSION HISPEED sourceTier == MODE");
			checkEq(SettingTier.SESSION, hsAutoSessionRow.saveTarget(), "auto-SESSION HISPEED saveTarget == SESSION");

			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SESSION resetToInherit #1 is no-op");
			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SESSION resetToInherit #2 is no-op");
			checkFloat(1.55f, fx.playerConfig.getMode7().getPlayconfig().getHispeed(), "MODE HISPEED stays 1.55 under auto-SESSION");
			checkFloat(2.45f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.HISPEED),
					"GLOBAL HISPEED stays 2.45 under auto-SESSION");

			fx.resolver().set(PlaySettingKey.HISPEED, 2.85f, SettingTier.SESSION, Mode.BEAT_7K, SKIN_A_PATH);
			check(fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SESSION resetToInherit clears SESSION override");
			checkFloat(1.55f, (Float) fx.resolver().effectiveValue(PlaySettingKey.HISPEED, Mode.BEAT_7K, SKIN_A_PATH),
					"Skin A returns to MODE 1.55 after SESSION clear");
			check(!fx.controller.resetToInherit(PlaySettingKey.HISPEED), "auto-SESSION resetToInherit #2 after clear is no-op");
			checkFloat(2.45f, (Float) fx.playerConfig.getHierarchicalSettings().getGlobal().get(PlaySettingKey.HISPEED),
					"GLOBAL HISPEED still 2.45 after SESSION clear");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 10 ----------------------------------------------------------------------------

	private static void testSection10LiveSkinSwitchOffsetsSameSkinOmittedRollbackAndCrossScreen() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-sec10-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);

			SkinHeader headerA = makeHeader(SKIN_A_PATH, SkinType.PLAY_7KEYS, "SkinA10");
			headerA.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All", OFFSET_ALL, true, true, false, false, false, false)
			});
			SkinHeader headerB = makeHeader(SKIN_B_PATH, SkinType.PLAY_7KEYS, "SkinB10");
			headerB.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All", OFFSET_ALL, true, true, false, false, false, false)
			});
			SkinHeader headerC = makeHeader("skin/wave2/gamma_no_offset.json", SkinType.PLAY_7KEYS, "SkinC10");
			// headerC declares NO OFFSET_ALL!
			SkinHeader headerD = makeHeader("skin/wave2/broken_d.json", SkinType.PLAY_7KEYS, "SkinD10");

			ProbePlaySkin skinA = new ProbePlaySkin(headerA);
			skinA.getOffset().put(OFFSET_ALL, makeOffset("All", 10, 0, 0, 0, 0, 0));
			fx.player.setSkin(skinA);
			checkFloat(10f, fx.liveOffsets[OFFSET_ALL].x, "Skin A initial OFFSET_ALL.x == 10");

			SkinSettingsController skinCtrl = new SkinSettingsController(
					fx.main, () -> List.of(headerA, headerB, headerC, headerD), fx.main::getOffset);
			skinCtrl.refresh();

			// 1. Skin A (x=10) -> Skin B (x=71): applyLive() preserves 71 (NOT reverted back to 10!)
			ProbePlaySkin skinB = new ProbePlaySkin(headerB);
			skinB.getOffset().put(OFFSET_ALL, makeOffset("All", 71, 0, 0, 0, 0, 0));
			fx.injectedLoader.set((type, cfg) -> skinB);
			check(skinCtrl.stepSkin(1), "select Skin B");
			check(skinCtrl.applyLive(), "Skin A -> Skin B applyLive succeeds");
			check(fx.player.getSkin() == skinB, "active skin is B");
			checkFloat(71f, fx.liveOffsets[OFFSET_ALL].x, "Skin B OFFSET_ALL.x == 71 (NOT 10)");

			// 2. Adjust B offset +3 -> 74, then cancel() -> reverts to 71 (NOT 10!)
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 3), "step B X +3");
			checkFloat(74f, fx.liveOffsets[OFFSET_ALL].x, "live preview X == 74");
			skinCtrl.cancel();
			checkFloat(71f, fx.liveOffsets[OFFSET_ALL].x, "cancel reverted B X to 71 (NOT 10)");

			// 3. Same-skin offset apply: adjust B offset +5 -> 76 -> applyLive() -> stays 76, subsequent cancel() stays 76!
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 5), "step B X +5 -> 76");
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x, "live preview X == 76");
			fx.injectedLoader.set((type, cfg) -> {
				ProbePlaySkin reloadedB = new ProbePlaySkin(headerB);
				SkinConfig.Offset applied = cfg.getProperties() != null && cfg.getProperties().getOffset() != null
						&& cfg.getProperties().getOffset().length > 0
						? cfg.getProperties().getOffset()[0]
						: makeOffset("All", 76, 0, 0, 0, 0, 0);
				reloadedB.getOffset().put(OFFSET_ALL, applied);
				return reloadedB;
			});
			check(skinCtrl.applyLive(), "same-skin offset apply succeeds");
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x, "committed same-skin B X == 76");
			skinCtrl.cancel();
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x, "cancel after commit keeps B X == 76");

			// 4. Failed switch B (with unsaved preview edit +4 -> 80) -> Broken D rolls back cleanly to B & 76!
			Skin skinBBeforeFail = fx.player.getSkin();
			check(skinCtrl.stepOffset(0, SkinSettingsController.AXIS_X, 4), "unsaved edit on B -> 80");
			checkFloat(80f, fx.liveOffsets[OFFSET_ALL].x, "unsaved preview 80");
			ProbePlaySkin brokenD = new ProbePlaySkin(headerD);
			brokenD.failPrepare = true;
			brokenD.getOffset().put(OFFSET_ALL, makeOffset("All", 999, 0, 0, 0, 0, 0));
			fx.injectedLoader.set((type, cfg) -> brokenD);
			check(skinCtrl.selectSkinIndex(3), "select Broken D");
			check(!skinCtrl.applyLive(), "switch B -> Broken D fails cleanly");
			check(skinCtrl.isStatusError(), "Broken D failure sets statusError=true");
			check(fx.player.getSkin() == skinBBeforeFail, "Skin B preserved on Broken D failure");
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x, "B baseline offset 76 preserved on failure rollback");

			// 5. Switch B (OFFSET_ALL.x = 76) -> Skin C (no OFFSET_ALL declared) -> main.getOffset(OFFSET_ALL).x == 0!
			ProbePlaySkin skinC = new ProbePlaySkin(headerC); // no OFFSET_ALL in skinC.getOffset()
			fx.injectedLoader.set((type, cfg) -> skinC);
			check(skinCtrl.selectSkinIndex(2), "select Skin C (no OFFSET_ALL)");
			check(skinCtrl.applyLive(), "switch B -> Skin C succeeds");
			check(fx.player.getSkin() == skinC, "active skin is C");
			checkFloat(0f, fx.liveOffsets[OFFSET_ALL].x, "omitted OFFSET_ALL cleared to 0 (NOT 76)");

			// 6. Cross-screen reopen: commit B (76), switch current to MusicSelector, call refresh() -> X is NOT overwritten back to 10!
			ProbePlaySkin skinBRecommit = new ProbePlaySkin(headerB);
			skinBRecommit.getOffset().put(OFFSET_ALL, makeOffset("All", 76, 0, 0, 0, 0, 0));
			fx.injectedLoader.set((type, cfg) -> skinBRecommit);
			check(skinCtrl.selectSkinIndex(1), "select Skin B again");
			check(skinCtrl.applyLive(), "switch back to B (76)");
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x, "B offset is 76 before cross-screen reopen");

			MusicSelector select = allocate(MusicSelector.class);
			set(select, MainState.class, "main", fx.main);
			set(select, MainState.class, "resource", fx.resource);
			set(select, MainState.class, "timer", new TimerManager());
			SkinHeader selHeader = makeHeader("skin/wave2/select_reopen.json", SkinType.MUSIC_SELECT, "SelectReopen");
			ProbeSelectSkin selSkin = new ProbeSelectSkin(selHeader);
			select.setSkin(selSkin);
			set(fx.main, MainController.class, "current", select);

			skinCtrl.refresh();
			checkFloat(76f, fx.liveOffsets[OFFSET_ALL].x,
					"cross-screen MusicSelector refresh does NOT overwrite OFFSET_ALL.x back to 10");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 11 ----------------------------------------------------------------------------

	private static void testSection11PersistenceFailureVisibility() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-sec11-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			fx.menuState.openLivePlayMenu(false);
			fx.controller.openView(View.PLAY_SETTINGS);

			// Seed preset slot 0 while disk is still writable so applyPreset(0, MODE) & clearPreset(0) exercise persistence!
			check(fx.controller.savePreset(0, "PreFail"), "seed preset 0 before breaking playerpath");

			// Point config.playerpath to a regular FILE (NOT a directory) so PlayerConfig.writeWithResult MUST fail!
			Path regularFile = tempDir.resolve("not_a_directory.txt");
			Files.writeString(regularFile, "blocker", StandardCharsets.UTF_8);
			fx.config.setPlayerpath(regularFile.toString());

			// 1. Persistent MODE edits return false AND statusError == true
			fx.controller.setExplicitEditTarget(SettingTier.MODE);
			check(!fx.controller.stepSetting(PlaySettingKey.LIFT, 1), "stepSetting(LIFT) at MODE returns false on write fail");
			check(fx.controller.isStatusError(), "stepSetting write fail sets statusError=true");

			check(!fx.controller.resetToDefault(PlaySettingKey.LIFT), "resetToDefault(LIFT) at MODE returns false on write fail");
			check(fx.controller.isStatusError(), "resetToDefault write fail sets statusError=true");

			check(!fx.controller.setSkinOverrideEnabled(true), "setSkinOverrideEnabled(true) returns false on write fail");
			check(fx.controller.isStatusError(), "setSkinOverrideEnabled write fail sets statusError=true");

			check(!fx.controller.setDefaultSaveTarget(SettingTier.SESSION), "setDefaultSaveTarget(SESSION) returns false on write fail");
			check(fx.controller.isStatusError(), "setDefaultSaveTarget write fail sets statusError=true");

			// 2. Preset persistent ops return false AND statusError == true
			check(!fx.controller.savePreset(0, "FailSave"), "savePreset(0) returns false on write fail");
			check(fx.controller.isStatusError(), "savePreset write fail sets statusError=true");

			check(!fx.controller.applyPreset(0, SettingTier.MODE), "applyPreset(0, MODE) returns false on write fail");
			check(fx.controller.isStatusError(), "applyPreset(MODE) write fail sets statusError=true");

			check(!fx.controller.clearPreset(0), "clearPreset(0) returns false on write fail");
			check(fx.controller.isStatusError(), "clearPreset write fail sets statusError=true");

			// 3. Transient SESSION stepSetting(LIFT, +1) STILL returns true AND isStatusError == false (never writes disk!)
			fx.controller.setExplicitEditTarget(SettingTier.SESSION);
			check(fx.controller.stepSetting(PlaySettingKey.LIFT, 1), "transient SESSION stepSetting(LIFT) succeeds despite unwritable playerpath");
			check(!fx.controller.isStatusError(), "transient SESSION stepSetting has statusError=false");

			// 4. SkinSettingsController.applyLive() on BMSPlayer returns false + statusError=true while keeping new skin's live offset!
			SkinHeader headerA = makeHeader(SKIN_A_PATH, SkinType.PLAY_7KEYS, "SkinA11");
			SkinHeader headerB = makeHeader(SKIN_B_PATH, SkinType.PLAY_7KEYS, "SkinB11");
			headerB.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("All", OFFSET_ALL, true, false, false, false, false, false)
			});
			ProbePlaySkin skinA = new ProbePlaySkin(headerA);
			skinA.getOffset().put(OFFSET_ALL, makeOffset("All", 12, 0, 0, 0, 0, 0));
			fx.player.setSkin(skinA);
			ProbePlaySkin skinB = new ProbePlaySkin(headerB);
			skinB.getOffset().put(OFFSET_ALL, makeOffset("All", 88, 0, 0, 0, 0, 0));
			fx.injectedLoader.set((type, cfg) -> skinB);

			SkinSettingsController playSkinCtrl = new SkinSettingsController(
					fx.main, () -> List.of(headerA, headerB), fx.main::getOffset);
			playSkinCtrl.refresh();
			check(playSkinCtrl.stepSkin(1), "select Skin B on BMSPlayer");
			check(!playSkinCtrl.applyLive(), "BMSPlayer applyLive() returns false when persistence fails");
			check(playSkinCtrl.isStatusError(), "BMSPlayer applyLive() sets statusError=true on persistence fail");
			check(fx.player.getSkin() == skinB, "newly applied PlaySkin B remains active live");
			checkFloat(88f, fx.liveOffsets[OFFSET_ALL].x, "newly applied PlaySkin B live offset 88 preserved");

			// 5. SkinSettingsController.applyLive() on MusicSelector returns false + statusError=true while keeping new skin's live offset!
			TestableMusicSelector select = allocate(TestableMusicSelector.class);
			select.loaderRef = new AtomicReference<>();
			set(select, MainState.class, "main", fx.main);
			set(select, MainState.class, "resource", fx.resource);
			set(select, MainState.class, "timer", new TimerManager());
			SkinHeader selA = makeHeader("skin/wave2/sel11_a.json", SkinType.MUSIC_SELECT, "SelA11");
			SkinHeader selB = makeHeader("skin/wave2/sel11_b.json", SkinType.MUSIC_SELECT, "SelB11");
			ProbeSelectSkin selSkinA = new ProbeSelectSkin(selA);
			selSkinA.getOffset().put(OFFSET_ALL, makeOffset("All", 14, 0, 0, 0, 0, 0));
			select.setSkin(selSkinA);
			ProbeSelectSkin selSkinB = new ProbeSelectSkin(selB);
			selSkinB.getOffset().put(OFFSET_ALL, makeOffset("All", 92, 0, 0, 0, 0, 0));
			select.loaderRef.set((type, cfg) -> selSkinB);
			set(fx.main, MainController.class, "current", select);

			SkinSettingsController selSkinCtrl = new SkinSettingsController(
					fx.main, () -> List.of(selA, selB), fx.main::getOffset);
			selSkinCtrl.refresh();
			check(selSkinCtrl.stepSkin(1), "select SelB11 on MusicSelector");
			check(!selSkinCtrl.applyLive(), "MusicSelector applyLive() returns false when persistence fails");
			check(selSkinCtrl.isStatusError(), "MusicSelector applyLive() sets statusError=true on persistence fail");
			check(select.getSkin() == selSkinB, "newly applied MusicSelectSkin B remains active live");
			checkFloat(92f, fx.liveOffsets[OFFSET_ALL].x, "newly applied MusicSelectSkin B live offset 92 preserved");
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 12 ----------------------------------------------------------------------------

	private static void testSection12RealEscExitsAdjustModeFirstAndFocusChangedAndCjkFonts() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-sec12-");
		try {
			PlayFixture fx = new PlayFixture(tempDir);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_READY);

			// Wire inGameMenuNavListener into MainController just like MainController.create() does!
			fx.main.setInGameMenuHooks(null, null, fx.controller::handleNavAction);

			// 1. Open MODAL menu via real MainController.toggleInGameMenu(), enter PLAY_SETTINGS, CONFIRM into adjustMode
			fx.main.toggleInGameMenu();
			checkEq(MenuInputMode.MODAL, fx.menuState.getInputMode(), "STATE_READY toggleInGameMenu opens MODAL");
			fx.controller.openView(View.PLAY_SETTINGS);
			checkEq(View.PLAY_SETTINGS, fx.controller.getCurrentView(), "in PLAY_SETTINGS");
			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			check(fx.controller.isAdjustMode(), "adjustMode == true after CONFIRM on HISPEED");

			// ESC #1 via real MainController.toggleInGameMenu() -> exits adjustMode ONLY, STAYS in PLAY_SETTINGS!
			fx.main.toggleInGameMenu();
			check(!fx.controller.isAdjustMode(), "real ESC #1 exited adjustMode");
			checkEq(View.PLAY_SETTINGS, fx.controller.getCurrentView(), "real ESC #1 stayed in PLAY_SETTINGS (NOT ROOT)");
			check(fx.menuState.isOpen(), "menu still open after ESC #1");

			// ESC #2 -> pops PLAY_SETTINGS to ROOT
			fx.main.toggleInGameMenu();
			checkEq(View.ROOT, fx.controller.getCurrentView(), "real ESC #2 popped to ROOT");
			check(fx.menuState.isOpen(), "menu still open at ROOT after ESC #2");

			// ESC #3 -> closes menu
			fx.main.toggleInGameMenu();
			check(!fx.menuState.isOpen(), "real ESC #3 closed menu");

			// 2. consumeFocusChanged(): true on UP/DOWN focus moves, false on pure value edits (stepSetting)
			fx.menuState.openModal(true);
			fx.controller.openView(View.PLAY_SETTINGS);
			fx.controller.consumeFocusChanged(); // drain initial open flag
			check(!fx.controller.consumeFocusChanged(), "consumeFocusChanged drains to false");

			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			check(fx.controller.consumeFocusChanged(), "DOWN focus move sets focusChanged=true");
			check(!fx.controller.consumeFocusChanged(), "consumeFocusChanged resets after read");

			fx.controller.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
			check(fx.controller.consumeFocusChanged(), "UP focus move sets focusChanged=true");

			// Pure value edit via stepSetting must NOT trigger focusChanged (no scroll jump on mouse click!)
			check(fx.controller.stepSetting(PlaySettingKey.LANECOVER, 1), "pure stepSetting succeeds");
			check(!fx.controller.consumeFocusChanged(), "pure value edit leaves focusChanged=false");

			// 3. InGameMenuOverlay.discoverSystemCjkFallbackFonts() returns non-empty readable font paths on Windows!
			String[] cjkFonts = InGameMenuOverlay.discoverSystemCjkFallbackFonts();
			check(cjkFonts != null && cjkFonts.length > 0, "discoverSystemCjkFallbackFonts() non-empty on Windows");
			boolean anyReadable = false;
			for (String fontPath : cjkFonts) {
				if (fontPath != null && Files.isRegularFile(Path.of(fontPath)) && Files.isReadable(Path.of(fontPath))) {
					anyReadable = true;
					break;
				}
			}
			check(anyReadable, "at least one discovered system CJK fallback font is a readable file: " + Arrays.toString(cjkFonts));
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Fixtures & Helpers --------------------------------------------------------------------

	private static final class PlayFixture {
		final Config config = new Config();
		final PlayerConfig playerConfig = new PlayerConfig();
		final MainController main;
		final SkinOffset[] liveOffsets;
		final InGameMenuState menuState = new InGameMenuState();
		final BMSPlayerInputProcessor input;
		final PlayerResource resource;
		final TimerManager timer = new TimerManager();
		final BMSModel model = new BMSModel();
		final LaneRenderer laneRenderer;
		final ControlInputProcessor control;
		final TestableBMSPlayer player;
		final InGameMenuController controller;
		final AtomicReference<BiFunction<SkinType, SkinConfig, Skin>> injectedLoader = new AtomicReference<>();

		PlayFixture(Path tempPlayerRoot) throws Exception {
			playerConfig.setId("player1");
			playerConfig.setName("Player1");
			PlayConfig pc7 = playerConfig.getMode7().getPlayconfig();
			pc7.setHispeed(2.0f);
			pc7.setDuration(500);
			pc7.setFixhispeed(PlayConfig.FIX_HISPEED_MAINBPM);
			pc7.setLanecover(0.20f);
			pc7.setEnablelanecover(true);
			pc7.setLift(0.10f);
			pc7.setEnablelift(false);
			pc7.setHidden(0.10f);
			pc7.setEnablehidden(false);
			pc7.setLanecovermarginlow(0.001f);

			SkinConfig skinCfgA = new SkinConfig(SKIN_A_PATH);
			skinCfgA.validate();
			playerConfig.setSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1, skinCfgA);

			if (tempPlayerRoot != null) {
				config.setPlayerpath(tempPlayerRoot.toString());
				config.setPlayername(playerConfig.getId());
				Files.createDirectories(tempPlayerRoot.resolve(playerConfig.getId()));
				check(PlayerConfig.writeWithResult(tempPlayerRoot.toString(), playerConfig), "wrote initial player1");
			}

			input = KeyboardQueueTestSupport.input(playerConfig.getMode7().getKeyboardConfig());
			main = allocate(MainController.class);
			liveOffsets = new SkinOffset[MainController.offsetCount];
			Arrays.setAll(liveOffsets, i -> new SkinOffset());
			set(main, MainController.class, "offset", liveOffsets);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "input", input);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);

			resource = allocate(PlayerResource.class);
			set(resource, PlayerResource.class, "config", config);
			set(resource, PlayerResource.class, "pconfig", playerConfig);
			resource.setPlayMode(BMSPlayerMode.PLAY);
			SongData song = new SongData();
			song.setNotes(10);
			set(resource, PlayerResource.class, "songdata", song);

			model.setMode(Mode.BEAT_7K);
			model.setAllTimeLine(new TimeLine[0]);

			laneRenderer = allocate(LaneRenderer.class);
			PlayConfig runtime = pc7.clone();
			set(laneRenderer, LaneRenderer.class, "playconfig", runtime);
			set(laneRenderer, LaneRenderer.class, "basebpm", 120d);
			set(laneRenderer, LaneRenderer.class, "nowbpm", 120d);
			set(laneRenderer, LaneRenderer.class, "basehispeed", 2.0f);
			set(laneRenderer, LaneRenderer.class, "hispeedmargin", 0.25f);

			player = allocate(TestableBMSPlayer.class);
			player.loaderRef = injectedLoader;
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", timer);
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(player, BMSPlayer.class, "settingsResolver", new SettingsResolver(playerConfig));
			set(player, BMSPlayer.class, "activeSkinKey", SettingsResolver.skinPathFor(playerConfig, SkinType.PLAY_7KEYS, PlaySide.P1));
			set(player, BMSPlayer.class, "playSettingsStart", runtime.clone());

			ScoreData score = new ScoreData();
			score.setNotes(10);
			JudgeManager judge = allocate(JudgeManager.class);
			set(judge, AbstractJudgeManager.class, "score", score);
			set(player, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[] {
					new BMSPlayer.PlayerProperty(laneRenderer, judge, null, null)
			});

			ProbePlaySkin initialSkin = new ProbePlaySkin(makeHeader(SKIN_A_PATH, SkinType.PLAY_7KEYS, "SkinA"));
			initialSkin.setEditableNoteProperties(skinCfgA.getProperties());
			player.setSkin(initialSkin);

			control = new ControlInputProcessor(player, BMSPlayerMode.PLAY);
			set(player, BMSPlayer.class, "control", control);
			set(main, MainController.class, "current", player);
			set(main, MainController.class, "resource", resource);

			controller = new InGameMenuController(main);
			menuState.setModeChangeListener(next -> {
				input.setLiveMenuInput(next == MenuInputMode.LIVE_PLAY_MENU);
				controller.onMenuModeChanged(next);
			});
		}

		SettingsResolver resolver() {
			return player.getSettingsResolver();
		}

		PlayConfig playSettingsStart() throws Exception {
			return (PlayConfig) getField(player, BMSPlayer.class, "playSettingsStart");
		}
	}

	private static final class TestableBMSPlayer extends BMSPlayer {
		AtomicReference<BiFunction<SkinType, SkinConfig, Skin>> loaderRef;

		TestableBMSPlayer() {
			super(null, null);
		}

		@Override
		public boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
			BiFunction<SkinType, SkinConfig, Skin> loader = loaderRef != null ? loaderRef.get() : null;
			return loader != null
					? super.applyInGameMenuSkinChange(target, draft, loader)
					: super.applyInGameMenuSkinChange(target, draft);
		}
	}

	private static final class TestableMusicSelector extends MusicSelector {
		AtomicReference<BiFunction<SkinType, SkinConfig, Skin>> loaderRef;

		TestableMusicSelector() {
			super(null, false);
		}

		@Override
		public boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
			BiFunction<SkinType, SkinConfig, Skin> loader = loaderRef != null ? loaderRef.get() : null;
			return loader != null
					? super.applyInGameMenuSkinChange(target, draft, loader)
					: super.applyInGameMenuSkinChange(target, draft);
		}
	}

	private static final class ProbePlaySkin extends PlaySkin {
		int disposals;
		boolean failPrepare;
		boolean prepared;

		ProbePlaySkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
			if (failPrepare) {
				throw new IllegalStateException("injected prepare failure");
			}
			prepared = true;
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static final class ProbeSelectSkin extends MusicSelectSkin {
		int disposals;

		ProbeSelectSkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
			disposals++;
		}
	}

	private static final class ProbeResultSkin extends MusicResultSkin {
		ProbeResultSkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
		}
	}

	private static final class ProbeCourseResultSkin extends CourseResultSkin {
		ProbeCourseResultSkin(SkinHeader header) {
			super(header);
		}

		@Override
		public void prepare(MainState state) {
		}

		@Override
		public void dispose() {
		}
	}

	private static SkinHeader makeHeader(String path, SkinType type, String name) {
		SkinHeader h = new SkinHeader();
		h.setPath(Path.of(path));
		h.setSkinType(type);
		h.setName(name);
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		return h;
	}

	private static SkinConfig.Offset makeOffset(String name, int x, int y, int w, int h, int r, int a) {
		SkinConfig.Offset o = new SkinConfig.Offset();
		o.name = name;
		o.x = x;
		o.y = y;
		o.w = w;
		o.h = h;
		o.r = r;
		o.a = a;
		return o;
	}

	private static boolean hasAction(List<RootAction> actions, RootActionId id) {
		for (RootAction a : actions) {
			if (a.id() == id) return true;
		}
		return false;
	}

	private static RootAction findAction(List<RootAction> actions, RootActionId id) {
		for (RootAction a : actions) {
			if (a.id() == id) return a;
		}
		throw new AssertionError("Missing RootAction " + id + " in " + actions);
	}

	private static int indexOfAction(List<RootAction> actions, RootActionId id) {
		for (int i = 0; i < actions.size(); i++) {
			if (actions.get(i).id() == id) return i;
		}
		throw new AssertionError("Missing RootAction " + id);
	}

	private static SettingRow findSettingRow(List<SettingRow> rows, PlaySettingKey key) {
		for (SettingRow r : rows) {
			if (r.key() == key) return r;
		}
		throw new AssertionError("Missing SettingRow " + key);
	}

	private static void invokeSaveConfig0(BMSPlayer player) throws Exception {
		Method m = BMSPlayer.class.getDeclaredMethod("saveConfig", int.class);
		m.setAccessible(true);
		m.invoke(player, 0);
	}

	private static void invokeSetSystemConfigPathForTest(MainController main, Path path) throws Exception {
		Method m = MainController.class.getDeclaredMethod("setSystemConfigPathForTest", Path.class);
		m.setAccessible(true);
		m.invoke(main, path);
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
	}

	private static Object getField(Object target, Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(target);
	}

	private static void setControlKey(BMSPlayerInputProcessor input, ControlKeys key, boolean pressed, long keyTime)
			throws Exception {
		KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
		Field stateField = KeyBoardInputProcesseor.class.getDeclaredField("keystate");
		stateField.setAccessible(true);
		((boolean[]) stateField.get(kb))[key.keycode] = pressed;

		Field timeField = KeyBoardInputProcesseor.class.getDeclaredField("keytime");
		timeField.setAccessible(true);
		((long[]) timeField.get(kb))[key.keycode] = keyTime;
	}

	private static void checkZeroBackupFiles(Path root) throws IOException {
		try (var stream = Files.walk(root)) {
			List<Path> backups = stream
					.filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().toLowerCase().contains("backup"))
					.toList();
			check(backups.isEmpty(), "expected ZERO backup files, found: " + backups);
		}
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) return;
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}
			@Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkFloat(float expected, float actual, String message) {
		if (Float.floatToIntBits(expected) != Float.floatToIntBits(actual) && Math.abs(expected - actual) > 1e-5f) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
