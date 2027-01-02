package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.SkinImage;
import bms.player.beatoraja.skin.SkinSlider;
import bms.player.beatoraja.play.SkinHidden;
import bms.player.beatoraja.skin.SkinProperty;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Button;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.RivalDataAccessor;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;

/**
 * Optional desktop regression, run with a GL context and a width/height pair.
 * Exercises real Scene2D layout and stage hits. No player files, window focus or sound device.
 */
public final class InGameMenuStageTest extends ApplicationAdapter {
	private final int targetWidth;
	private final int targetHeight;
	private final Path screenshotDir;
	private InGameMenuOverlay overlay;
	private InGameMenuController controller;
	private Stage stage;

	public InGameMenuStageTest() {
		this(640, 480, null);
	}

	public InGameMenuStageTest(Path screenshotDir) {
		this(640, 480, screenshotDir);
	}

	public InGameMenuStageTest(int targetWidth, int targetHeight, Path screenshotDir) {
		this.targetWidth = targetWidth;
		this.targetHeight = targetHeight;
		this.screenshotDir = screenshotDir;
	}

	public static void main(String[] args) {
		int width = args.length >= 2 ? Integer.parseInt(args[0]) : 640;
		int height = args.length >= 2 ? Integer.parseInt(args[1]) : 480;
		Path screenshotDir = args.length >= 3 && !args[2].isBlank() ? Path.of(args[2]) : null;
		if (screenshotDir == null) {
			String propDir = System.getProperty("beatoraja.menu.screenshotDir");
			if (propDir == null || propDir.isBlank()) {
				propDir = System.getProperty("beatoraja.menuStageTest.screenshotDir");
			}
			if (propDir != null && !propDir.isBlank()) {
				screenshotDir = Path.of(propDir);
			}
		}
		var config = new Lwjgl3ApplicationConfiguration();
		config.setTitle("Menu layout test");
		config.setInitialVisible(false);
		config.disableAudio(true);
		config.setWindowedMode(width, height);
		new Lwjgl3Application(new InGameMenuStageTest(width, height, screenshotDir), config);
		System.out.println("InGameMenuStageTest OK " + width + "x" + height
				+ (screenshotDir != null ? " (screenshots -> " + screenshotDir + ")" : ""));
	}

	@Override public void create() {
		Path tempDir = null;
		try {
			tempDir = Files.createTempDirectory("menu-stage-test-");
			MainController main = allocate(MainController.class);
			Path playersDir = Files.createDirectories(tempDir.resolve("players"));
			Files.createDirectories(playersDir.resolve("MenuTest"));
			Config appConfig = new Config();
			appConfig.setPlayerpath(playersDir.toString());
			appConfig.setPlayername("MenuTest");
			PlayerConfig player = new PlayerConfig();
			player.setId("MenuTest");
			player.setName("MenuTest");
			PlayerConfig.write(playersDir.toString(), player);
			InGameMenuState state = new InGameMenuState();
			set(main, MainController.class, "config", appConfig);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "rivals", new RivalDataAccessor());
			set(main, MainController.class, "inGameMenuState", state);
			setSystemConfigPath(main, tempDir.resolve("config_sys.json"));
			PlayerResource stageResource = allocate(PlayerResource.class);
			BMSModel stageModel = new BMSModel();
			stageModel.setMode(Mode.BEAT_7K);
			set(stageResource, PlayerResource.class, "model", stageModel);
			set(stageResource, PlayerResource.class, "pconfig", player);
			set(stageResource, PlayerResource.class, "config", appConfig);
			set(main, MainController.class, "resource", stageResource);
			SkinHeader header = new SkinHeader();
			header.setPath(Path.of("skin/menu-test.json"));
			header.setName("Test skin");
			header.setCustomOptions(new SkinHeader.CustomOption[] {
					new SkinHeader.CustomOption("Side", new int[] { 910, 911 }, new String[] { "Left", "Right" }) });
			header.setCustomNumbers(new SkinHeader.CustomNumber[] { new SkinHeader.CustomNumber("Zoom", 50, 175, 100) });
			header.setCustomOffsets(new SkinHeader.CustomOffset[] {
					new SkinHeader.CustomOffset("Judge", 930, true, false, true, false, false, false) });
			header.setSkinType(SkinType.MUSIC_SELECT);
			header.setSourceResolution(Resolution.HD);
			header.setDestinationResolution(Resolution.HD);
			MusicSelector select = allocate(MusicSelector.class);
			set(select, MainState.class, "main", main);
			set(select, MainState.class, "skin", new MusicSelectSkin(header));
			set(select, MusicSelector.class, "config", player);
			set(select, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			set(main, MainController.class, "current", select);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			controller = new InGameMenuController(main, skins);
			set(main, MainController.class, "inGameMenuController", controller);
			controller.setMenuLanguage("EN"); // Deterministic baseline regardless of host Locale.getDefault()
			registerStageDemoMod(controller.getModMenuRegistry());
			state.setModeChangeListener(controller::onMenuModeChanged);
			overlay = new InGameMenuOverlay(main, controller);
			overlay.resize(targetWidth, targetHeight);
			stage = overlay.stage();
			main.setInGameMenuHooks(stage, overlay::draw, controller::handleNavAction);
			state.openModal(false);
			overlay.draw();
			check(findVisibleByName("PLAY_SETTINGS") != null
					&& findVisibleByName("RANDOM_TRAINER") != null
					&& findVisibleByName("SKIN_SETTINGS") != null
					&& findVisibleByName("SYSTEM_SETTINGS") != null,
					"missing primary sidebar menu entries");
			verifyZeroClippedSidebarNavButtons("EN:ROOT");
			captureScreenshot("en-dark-01-root-dashboard.png");

			// Phase 7G: Overview Quick-Speed drawer + Judge Timing shortcut (Real-GL)
			checkRootQuickSpeedAndJudgeShortcut(main, state);

			clickByName("PLAY_SETTINGS");
			check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS, "settings click");
			clickByNameScrolled("PLAY_TAB_SPEED");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("EN_DARK:PLAY_SETTINGS_SPEED");
			if (targetWidth >= 1024 && targetHeight >= 720) {
				verifyPlaySettingsFirstScreenPageFlip("EN_DARK:PLAY_SETTINGS_SPEED");
			}
			captureScreenshot("en-dark-02-play-settings.png");

			// Phase 7F: SmoothSlider continuous drag on PLAY_SLIDER_HISPEED (instance survives drag without rebuild!)
			checkPlayHispeedSliderDrag(main);

			// Phase 7F.3 + 7F.6 + 7G: Click-to-type NumericInput + fine-step + Page 1/Page 2 tabs + PLAY_PAGE_FLIP
			checkPlaySettingsNumericInputAndFineSteps(main, state);

			// Phase 7G: DOWN nav from row 0 across row 14 auto-syncs SPEED_AND_COVER -> JUDGE_AND_CONTROLS!
			controller.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER);
			overlay.draw();
			ScrollPane scroll = (ScrollPane) stage.getScrollFocus();
			for (int i = 0; i < PlaySettingKey.values().length; i++) {
				controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
				overlay.draw();
				scroll = (ScrollPane) stage.getScrollFocus();
				if (controller.getFocusedIndex() >= 18) {
					break;
				}
			}
			check(controller.getPlaySettingsPage() == InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS
					&& controller.getFocusedIndex() >= 14,
					"DOWN nav must auto-sync PLAY_SETTINGS to JUDGE_AND_CONTROLS (page="
							+ controller.getPlaySettingsPage() + ", focused=" + controller.getFocusedIndex() + ")");
			if (scroll.getMaxY() > 1f) {
				check(scroll.getScrollY() > 0f, "focus did not scroll when scrollable (focusedIndex="
						+ controller.getFocusedIndex() + ", maxY=" + scroll.getMaxY() + ")");
			}
			String label = controller.getSettingRows().get(controller.getFocusedIndex()).label();
			Actor focused = visible().stream().filter(a -> a instanceof Label l && l.getText().toString().equals(label))
					.findFirst().orElseThrow();
			float y = focused.localToAscendantCoordinates(scroll, new Vector2(0, focused.getHeight() / 2)).y;
			check(y >= 0 && y < scroll.getHeight(), "focused row outside scroll viewport");
			for (Actor actor : visible()) {
				if (!(actor instanceof TextButton)) continue;
				float right = actor.localToStageCoordinates(new Vector2(actor.getWidth(), 0)).x;
				check(right <= stage.getWidth() + 1, "clipped button " + actor);
			}
			controller.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			check(controller.isAdjustMode(), "not adjusting");
			main.toggleInGameMenu();
			check(!controller.isAdjustMode() && controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS,
					"ESC skipped a layer");
			controller.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER);
			overlay.draw();

			// Phase 7F: Dual-column 1-click direct cross-view switching without returning through ROOT!
			clickByName("RANDOM_TRAINER");
			check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "1-click PLAY -> RANDOM_TRAINER");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:RANDOM_TRAINER");
			clickByName("SYSTEM_SETTINGS");
			check(controller.getCurrentView() == InGameMenuController.View.SYSTEM_SETTINGS, "1-click RANDOM_TRAINER -> SYSTEM_SETTINGS");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:SYSTEM_SETTINGS");
			clickByName("PRESETS");
			check(controller.getCurrentView() == InGameMenuController.View.PRESETS, "1-click SYSTEM_SETTINGS -> PRESETS");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:PRESETS");
			controller.handleBackAction();
			overlay.draw();
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
					"single Back from direct-switched view returns to ROOT");

			// Wave 4 + 7F.1: View.SYSTEM_SETTINGS across all 4 tabs + UI Language mouse/keyboard + pending-restart banner
			checkSystemSettingsStage(main, state);

			// Phase 7F.4: View.PLAYER_PROFILE Scoring & Rival card (LR2 / SyncScoring / Select Rival / Target)
			checkPlayerProfileScoringAndRivalStage(main, state);

			// Phase 7F.6: Native Stitch E/F View.KEY_CONFIG (Play Keys + Shortcuts, Dark & Light, zero clipping)
			checkKeyConfigStage(main, state);

			// Phase 7B-2 + 7F v2 + 7F.1: View.RANDOM_TRAINER (#690, #780, #792, #793, #701/#703/#716 24K piano, SC/RANDOM+, EN/JA toolbox)
			checkRandomTrainerStage(main, state, stageModel, select);

			// Phase 7F v2 + 7F.1: View.MODS, EN/JA live switch scroll/state preservation, Light cGold #B45309, HotkeyMenuOverlay EN check, & EN/JA Dark+Light PNGs!
			checkModsAndDualLocaleThemeStage(main, state, stageModel, skins);

			// Phase 7J.1: Random Trainer locked-grey keycaps + RT_FLIP disabled tint + HotkeyMenu "Arcade" label
			checkPhase7J1RandomLockedGreyAndArcadeLabel(main, state, stageModel);

			clickByName("SKIN_SETTINGS");
			check(state.isDraggablePanelActive(), "missing floating skin panel");
			check(overlay.skinSettingsPanel().isDockedDrawer() && overlay.skinSettingsPanel().isDrawerExpanded(),
					"Wave1 SKIN_SETTINGS opens expanded right-edge docked drawer");
			captureScreenshot("en-dark-10-skin-settings-floating.png");
			verifyZeroCyanFramebuffer("EN_DARK:SKIN_DRAWER_EXPANDED");
			checkWave1SkinDrawerHoverPinRetractAndZeroJump(state, skins);
			// Detach from right-edge drawer by dragging title bar LEFT; verify detach & panel move!
			float oldX = skins.getPanelX(), oldY = skins.getPanelY();
			Vector2 from = stage.stageToScreenCoordinates(new Vector2(oldX + 72, oldY + skins.getPanelHeight() - 24));
			check(stage.touchDown((int)from.x, (int)from.y, 0, 0), "title not draggable");
			stage.touchDragged((int)from.x - 76, (int)from.y + 12, 0);
			stage.touchUp((int)from.x - 76, (int)from.y + 12, 0, 0);
			check(skins.getPanelX() < oldX && !skins.isDockedDrawer(), "panel did not detach and move left");
			// Phase 7J: Compact 280x220 zero child overflow + SKIN_RESET_LAYOUT snaps back to right-edge docked drawer
			checkPhase7JFloatingCompactAndReset(skins);
			clickByName("SKIN_BACK");
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(), "bad return");
			// Wave 1 edit-mode-only guard: right-edge hover MUST NOT activate once SKIN_SETTINGS is closed!
			check(findVisibleByName("SKIN_DRAWER_HANDLE") == null,
					"Wave1 SKIN_DRAWER_HANDLE must be absent after leaving SKIN_SETTINGS");
			Vector2 edgeOut = stage.stageToScreenCoordinates(new Vector2(stage.getWidth() - 4f, stage.getHeight() * 0.5f));
			stage.mouseMoved((int) edgeOut.x, (int) edgeOut.y);
			overlay.skinSettingsPanel().actDrawer(0.50f);
			check(!overlay.skinSettingsPanel().getRootActor().isVisible()
					&& findVisibleByName("SKIN_DRAWER_HANDLE") == null,
					"Wave1 right-edge hover must stay strictly inactive outside SKIN_SETTINGS");
			verifyZeroCyanFramebuffer("EN_DARK:ROOT_AFTER_SKIN");
			// Phase 7J: ESC shell 4-outer-corner zero bleed in Dark & Light themes
			checkPhase7JEscOuterCornersZeroBleed();
			state.close();

			// LIVE_PLAY_MENU real-Stage check: open -> draw -> 0 clipped -> 1-layer ESC peel -> close
			state.openLivePlayMenu(false);
			overlay.draw();
			check(state.isLivePlayMenu(), "LIVE_PLAY_MENU open on Stage");
			checkNoClippedButtonsOrMissingGlyphs("LIVE_PLAY_MENU:ROOT");
			clickByName("RANDOM_TRAINER");
			check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "LIVE_PLAY_MENU -> RANDOM_TRAINER");
			checkNoClippedButtonsOrMissingGlyphs("LIVE_PLAY_MENU:RANDOM_TRAINER");
			main.toggleInGameMenu();
			overlay.draw();
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isLivePlayMenu(),
					"LIVE_PLAY_MENU ESC #1 returns to ROOT");
			main.toggleInGameMenu();
			overlay.draw();
			check(!state.isOpen(), "LIVE_PLAY_MENU ESC #2 closes cleanly");

			// The real host enters a standalone drawer, not the legacy modal skin layer.
			final var layout = main.getPlayerConfig().getSkinPanelLayout();
			layout.setHasPosition(true);
			layout.setHasSize(true);
			layout.setX(100f);
			layout.setY(72f);
			layout.setWidth(320f);
			layout.setHeight(265f);
			layout.setScale(1.15f);
			skins.setUserPanelBounds(100f, 72f, 320f, 265f, stage.getWidth(), stage.getHeight());
			main.attachInGameMenuOverlay(overlay);
			state.openModal(false);
			overlay.draw();
			check(controller.executeRootAction(InGameMenuController.RootActionId.SKIN_SETTINGS),
					"enter persistent drawer");
			overlay.drawPersistentSkinDrawer();
			check(main.isPersistentSkinDrawerActive() && !state.isOpen(), "game stays interactive");
			final Actor drawer = overlay.skinSettingsPanel().getRootActor();
			check(overlay.skinSettingsPanel().isDockedDrawer() && Math.abs(drawer.getY()) < 1f
					&& Math.abs(stage.getHeight() - drawer.getHeight()) < 1f
					&& Math.abs(stage.getWidth() - drawer.getX() - drawer.getWidth()) < 1f,
					"old floating geometry must not override the persistent right-edge drawer");
			check(layout.isHasPosition() && layout.isHasSize() && layout.getX() == 100f && layout.getScale() == 1.15f,
					"opening the drawer must preserve saved legacy layout");
			check(!overlay.isPersistentSkinDrawerHit(12, 12), "outside drawer remains gameplay");
			final float startWidth = drawer.getWidth();
			final Vector2 edgePoint = drawer.localToScreenCoordinates(new Vector2(4f, drawer.getHeight() * .5f));
			final int edgeX = Math.round(edgePoint.x), edgeY = Math.round(edgePoint.y);
			check(stage.touchDown(edgeX, edgeY, 0, 0), "drawer left grip captures press");
			stage.touchDragged(edgeX - 45, edgeY, 0);
			check(drawer.getWidth() > startWidth + 10f && layout.getDockedWidth() == 0f,
					"drag updates width without writing layout");
			stage.cancelTouchFocus();
			check(Math.abs(startWidth - drawer.getWidth()) < 1f && layout.getDockedWidth() == 0f,
					"cancelled drag restores width without saving");
			check(stage.touchDown(edgeX, edgeY, 0, 0), "drawer accepts drag after cancellation");
			stage.touchDragged(edgeX - 45, edgeY, 0);
			stage.touchUp(edgeX - 45, edgeY, 0, 0);
			overlay.drawPersistentSkinDrawer();
			final float resized = drawer.getWidth();
			check(resized > startWidth + 10f && Math.abs(layout.getDockedWidth() - resized) < 1f
					&& Math.abs(stage.getWidth() - drawer.getX() - resized) < 1f
					&& Math.abs(drawer.getHeight() - stage.getHeight()) < 1f && overlay.skinSettingsPanel().isDockedDrawer(),
					"resize commits only the docked width and stays flush right");
			check(layout.getWidth() == 320f && layout.getHeight() == 265f && layout.getX() == 100f
					&& layout.getScale() == 1.15f, "docked width must not change old floating geometry");
			check(skins.previewOffset(0, 0, 21), "in-place edit");
			overlay.skinSettingsPanel().collapseDrawer();
			overlay.skinSettingsPanel().actDrawer(.4f);
			check(!overlay.isPersistentSkinDrawerHit(targetWidth - 80, 140), "collapsed drawer passes through");
			overlay.skinSettingsPanel().expandDrawer();
			overlay.skinSettingsPanel().actDrawer(.2f);
			stage.mouseMoved(targetWidth - 60, 90);
			check(overlay.isPersistentSkinDrawerHit(targetWidth - 60, 90), "expanded drawer handles pointer");
			overlay.drawPersistentSkinDrawer();
			clickByName("SKIN_BACK");
			check(!main.isPersistentSkinDrawerActive() && !state.isOpen() && !skins.hasPendingChanges(),
					"discard exits the standalone drawer without reopening ESC");
			state.openModal(false);
			overlay.draw();
			check(findVisibleByName("NAV_ROOT") != null, "discard returns to visible menu on next ESC");
			check(controller.executeRootAction(InGameMenuController.RootActionId.SKIN_SETTINGS), "reopen drawer");
			overlay.drawPersistentSkinDrawer();
			check(Math.abs(drawer.getWidth() - resized) < 1f, "restore docked width on reopen");
			skins.setUserPanelBounds(55f, 40f, 358f, 318f, stage.getWidth(), stage.getHeight());
			overlay.skinSettingsPanel().rebuild();
			overlay.drawPersistentSkinDrawer();
			clickByName("SKIN_CLOSE");
			state.openModal(false);
			overlay.draw();
			check(findVisibleByName("MENU_SHELL") != null && findVisibleByName("NAV_ROOT") != null,
					"closing a detached drawer with X must not leave only the blur layer");
			clickByName("PLAY_SETTINGS");
			check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS,
					"reopened menu accepts clicks");
			state.close();
			main.attachInGameMenuOverlay(null);

			checkEscRingPixels();
			checkDarkLayers();
			checkScreenView();
		} catch (Exception ex) {
			throw new AssertionError(ex);
		} finally {
			if (overlay != null) overlay.dispose();
			if (tempDir != null) {
				try { deleteRecursively(tempDir); } catch (IOException ignored) {}
			}
			Gdx.app.exit();
		}
	}

	private void checkSystemSettingsStage(MainController main, InGameMenuState state) {
		clickByName("SYSTEM_SETTINGS");
		check(controller.getCurrentView() == InGameMenuController.View.SYSTEM_SETTINGS, "system settings click");
		check(!state.isDraggablePanelActive(), "system settings must remain centered");
		SystemSettingsController sys = main.getSystemSettingsController();

		// 7F.1 + 7F.2 Display tab UI Language mouse clicks (AUTO / ZH / JA / EN) + row 0 focus highlight!
		check(sys.getActiveTab() == SystemSettingsController.Tab.DISPLAY, "starts on DISPLAY tab");
		check(controller.getFocusedIndex() == 0, "DISPLAY tab starts with focusedIndex == 0 (UI Language row)");
		Actor langAutoBtn = scrollIntoView("MENU_LANG_AUTO");
		check(langAutoBtn != null
						&& findVisibleByName("MENU_LANG_ZH") != null
						&& findVisibleByName("MENU_LANG_JA") != null
						&& findVisibleByName("MENU_LANG_EN") != null,
				"MENU_LANG_AUTO/ZH/JA/EN buttons visible on DISPLAY tab");
		// Verify row 0 (UI Language row) has theme.selected highlight when focusedIndex == 0!
		com.badlogic.gdx.scenes.scene2d.ui.Table langRowTable = findAncestorTableWithBackground(langAutoBtn, overlay.theme().selected);
		check(langRowTable != null, "#825: UI Language row must highlight with theme.selected when focusedIndex == 0");

		clickByNameScrolled("MENU_LANG_ZH");
		check("ZH".equals(controller.getMenuLanguage()) && controller.getEffectiveUiLanguage() == MenuI18n.UiLanguage.ZH,
				"MENU_LANG_ZH click switched to ZH");
		verifyZeroClippedSidebarNavButtons("ZH:SYSTEM_SETTINGS");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:ZH_DISPLAY");

		clickByNameScrolled("MENU_LANG_JA");
		check("JA".equals(controller.getMenuLanguage()) && controller.getEffectiveUiLanguage() == MenuI18n.UiLanguage.JA,
				"MENU_LANG_JA click switched to JA");
		verifyZeroClippedSidebarNavButtons("JA:SYSTEM_SETTINGS");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:JA_DISPLAY");

		clickByNameScrolled("MENU_LANG_EN");
		check("EN".equals(controller.getMenuLanguage()) && controller.getEffectiveUiLanguage() == MenuI18n.UiLanguage.EN,
				"MENU_LANG_EN click switched to EN");
		verifyZeroClippedSidebarNavButtons("EN:SYSTEM_SETTINGS");

		// Keyboard RIGHT on row 0 cycles EN -> AUTO -> ZH -> JA -> EN (4 steps) while keeping focusedIndex == 0 and row highlight!
		controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
		overlay.draw();
		check("AUTO".equals(controller.getMenuLanguage()) && controller.getFocusedIndex() == 0,
				"#825 keyboard RIGHT EN -> AUTO keeps focusedIndex == 0");
		check(findAncestorTableWithBackground(findVisibleByName("MENU_LANG_AUTO"), overlay.theme().selected) != null,
				"#825 UI Language row retains theme.selected highlight on AUTO");
		controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
		overlay.draw();
		check("ZH".equals(controller.getMenuLanguage()) && controller.getFocusedIndex() == 0,
				"#825 keyboard RIGHT AUTO -> ZH keeps focusedIndex == 0");
		check(findAncestorTableWithBackground(findVisibleByName("MENU_LANG_ZH"), overlay.theme().selected) != null,
				"#825 UI Language row retains theme.selected highlight on ZH");
		controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
		overlay.draw();
		check("JA".equals(controller.getMenuLanguage()) && controller.getFocusedIndex() == 0,
				"#825 keyboard RIGHT ZH -> JA keeps focusedIndex == 0");
		check(findAncestorTableWithBackground(findVisibleByName("MENU_LANG_JA"), overlay.theme().selected) != null,
				"#825 UI Language row retains theme.selected highlight on JA");
		controller.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
		overlay.draw();
		check("EN".equals(controller.getMenuLanguage()) && controller.getFocusedIndex() == 0,
				"#825 keyboard RIGHT JA -> EN keeps focusedIndex == 0");
		check(findAncestorTableWithBackground(findVisibleByName("MENU_LANG_EN"), overlay.theme().selected) != null,
				"#825 UI Language row retains theme.selected highlight after keyboard cycling");

		Resolution altRes = main.getConfig().getResolution() == Resolution.FULLHD ? Resolution.HD : Resolution.FULLHD;
		check(sys.setResolution(altRes), "stage pending restart resolution for banner verification");
		controller.markDirty();
		overlay.draw();
		check(findVisibleByName("SYS_REVERT_PENDING") != null, "pending-restart banner revert button must be visible");

		for (SystemSettingsController.Tab tab : SystemSettingsController.Tab.values()) {
			clickByName("SYSTEM_TAB_" + tab.name());
			check(sys.getActiveTab() == tab, "active tab switched to " + tab);
			check(findVisibleByName("SYS_REVERT_PENDING") != null, "pending-restart banner stays visible on tab " + tab);
			checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:" + tab.name());
		}

		clickByName("SYS_REVERT_PENDING");
		check(!sys.hasPendingRestartSettings(), "clicking SYS_REVERT_PENDING clears pending restart settings");
		check(findVisibleByName("SYS_REVERT_PENDING") == null, "pending-restart banner dismissed after revert");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:reverted");

		clickByName("SYSTEM_TAB_DISPLAY");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:DISPLAY_CLEAN");
		// Phase 7F.3: Click-to-type NumericInput on SYSTEM_SETTINGS (SYS_INPUT_MAX_FPS & SYS_INPUT_SYSTEM_VOLUME)
		int origMaxFps = main.getConfig().getMaxFramePerSecond();
		float origSysVol = main.getConfig().getAudioConfig().getSystemvolume();
		typeIntoNumericInput("SYS_INPUT_MAX_FPS", "240", true, state);
		check(main.getConfig().getMaxFramePerSecond() == 240,
				"7F.3 SYS_INPUT_MAX_FPS expected 240, got " + main.getConfig().getMaxFramePerSecond());
		clickByNameScrolled("SYSTEM_TAB_AUDIO");
		typeIntoNumericInput("SYS_INPUT_SYSTEM_VOLUME", "51", true, state);
		check(Math.abs(main.getConfig().getAudioConfig().getSystemvolume() - 0.51f) < 0.005f,
				"7F.3 SYS_INPUT_SYSTEM_VOLUME expected 0.51, got " + main.getConfig().getAudioConfig().getSystemvolume());
		// Restore original System Settings values cleanly
		sys.setMaxFps(origMaxFps);
		sys.setSystemVolume(origSysVol);
		controller.markDirty();
		overlay.draw();
		clickByNameScrolled("SYSTEM_TAB_DISPLAY");
		scrollToTop();
		captureScreenshot("en-dark-09-system-settings.png");

		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from SYSTEM_SETTINGS to ROOT");
	}

	private void checkPlayerProfileScoringAndRivalStage(MainController main, InGameMenuState state) {
		clickByName("PLAYER_PROFILE");
		check(controller.getCurrentView() == InGameMenuController.View.PLAYER_PROFILE, "player profile click");
		scrollToTop();
		check(findVisibleByName("ESC_TOGGLE_LR2_MODE") != null
						&& findVisibleByName("ESC_TOGGLE_SYNC_SCORING") != null
						&& findVisibleByName("ESC_RIVAL_PREV") != null
						&& findVisibleByName("ESC_RIVAL_VALUE") != null
						&& findVisibleByName("ESC_RIVAL_NEXT") != null
						&& findVisibleByName("ESC_TARGET_PREV") != null
						&& findVisibleByName("ESC_TARGET_VALUE") != null
						&& findVisibleByName("ESC_TARGET_NEXT") != null,
				"7F.4 PLAYER_PROFILE Scoring & Rival actors must all be visible");
		checkNoClippedButtonsOrMissingGlyphs("PLAYER_PROFILE:INITIAL");

		String origTargetId = main.getPlayerConfig().getTargetid();
		main.refreshTargetList();

		// Toggle syncScoring ON -> verify player.isSyncScoring() == true
		clickByNameScrolled("ESC_TOGGLE_SYNC_SCORING");
		check(main.getPlayerConfig().isSyncScoring(),
				"7F.4 clicking ESC_TOGGLE_SYNC_SCORING enables syncScoring");

		// Step target via ESC_TARGET_NEXT -> verify targetid updates
		clickByNameScrolled("ESC_TARGET_NEXT");
		check(!java.util.Objects.equals(origTargetId, main.getPlayerConfig().getTargetid()),
				"7F.4 clicking ESC_TARGET_NEXT stepped targetid from " + origTargetId);
		checkNoClippedButtonsOrMissingGlyphs("PLAYER_PROFILE:SYNC_ON");

		// Restore cleanly (lr2Mode=false, syncScoring=false, original targetid) so screenshots stay deterministic
		controller.setLr2Mode(false);
		controller.setSyncScoring(false);
		main.getPlayerConfig().setTargetid(origTargetId);
		main.refreshTargetList();
		overlay.draw();
		check(!main.getPlayerConfig().isLr2Mode() && !main.getPlayerConfig().isSyncScoring(),
				"7F.4 restored lr2Mode=false, syncScoring=false");

		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from PLAYER_PROFILE to ROOT");
	}

	private void checkKeyConfigStage(MainController main, InGameMenuState state) throws Exception {
		// Open View.KEY_CONFIG via SYSTEM_SETTINGS -> INPUT -> SYS_OPEN_KEY_CONFIG
		clickByName("SYSTEM_SETTINGS");
		clickByNameScrolled("SYSTEM_TAB_INPUT");
		clickByNameScrolled("SYS_OPEN_KEY_CONFIG");
		check(controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG,
				"7F.6 SYS_OPEN_KEY_CONFIG opens View.KEY_CONFIG natively");

		KeyConfigMenuController kc = controller.getKeyConfigMenuController();
		check(kc.getActiveMode() == Mode.BEAT_7K && "7 KEYS".equals(kc.getModeLabel()),
				"7F.6 View.KEY_CONFIG defaults to 7 KEYS, got " + kc.getModeLabel());
		scrollToTop();
		check(findVisibleByName("KC_MODE_PREV") != null
						&& findVisibleByName("KC_MODE_LABEL") != null
						&& findVisibleByName("KC_MODE_NEXT") != null
						&& findVisibleByName("KC_KEY_0") != null
						&& findVisibleByName("KC_BIND_KEYBOARD") != null
						&& findVisibleByName("KC_CLEAR_KEYBOARD") != null
						&& findVisibleByName("KC_DEVICE_CONTROLLER_1") != null
						&& findVisibleByName("KC_DEVICE_MIDI") != null
						&& findVisibleByName("KC_BIND_CONTROLLER_1") == null
						&& findVisibleByName("KC_BIND_MIDI") == null,
				"7F.6 KEY_CONFIG Play Keys core actors must be visible");
		check(findVisibleByName("KC_DECK_P1") != null && findVisibleByName("KC_DECK_P2") != null,
				"SP must show both sides for key binding");
		clickByNameScrolled("KC_DEVICE_CONTROLLER_1");
		check(findVisibleByName("KC_BIND_CONTROLLER_1") != null && findVisibleByName("KC_BIND_KEYBOARD") == null,
				"controller tab isolates bindings");
		clickByNameScrolled("KC_DEVICE_MIDI");
		check(findVisibleByName("KC_BIND_MIDI") != null && findVisibleByName("KC_BIND_CONTROLLER_1") == null,
				"MIDI tab isolates bindings");
		clickByNameScrolled("KC_DEVICE_KEYBOARD");
		check(findVisibleByName("KC_CTRL_CYCLE_0") == null && findVisibleByName("KC_OPEN_LEGACY") == null,
				"device tools are not mixed with the binding list");
		clickByNameScrolled("KC_DEVICE_TOOLS");
		check(findVisibleByName("KC_OPEN_LEGACY") != null && findVisibleByName("KC_CTRL_CYCLE_0") != null
				&& findVisibleByName("KC_SELECT_PREV") != null && findVisibleByName("KC_KEY_0") == null,
				"device and reset controls have their own tab");
		clickByNameScrolled("KC_DEVICE_KEYBOARD");
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:DARK_PLAY_KEYS");
		captureScreenshot("en-dark-11-key-config-play.png");
		captureScreenshot("en-dark-09-key-config.png");

		// Phase 7I: KC_SIDE_SWITCH real 1P/2P toggle on 7K (shows target side "2P"/"1P", restores cleanly)
		check(kc.getActivePlaySide() == PlaySide.P1, "7I KC_SIDE_SWITCH starts on P1");
		check(findVisibleByName("KC_TURNTABLE_0") != null, "7I 7K rotating turntable actor present");
		check(findVisibleByName("KC_PROFILE_SLOT_0") != null && findVisibleByName("KC_PROFILE_SLOT_7") != null,
				"7I profile slots 1..8 visible");
		check(findVisibleByName("KC_COL_1") != null && findVisibleByName("KC_COL_2") != null,
				"7I Col 1 / Col 2 toggles visible");
		clickByNameScrolled("KC_SIDE_SWITCH");
		check(kc.getActivePlaySide() == PlaySide.P2, "7I clicking KC_SIDE_SWITCH switches to P2");
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:7K_2P");
		clickByNameScrolled("KC_SIDE_SWITCH");
		check(kc.getActivePlaySide() == PlaySide.P1, "7I second click restores P1");
		// Empty profile slot prompt without altering Slot 1
		clickByNameScrolled("KC_PROFILE_SLOT_3");
		check(kc.getPendingEmptyProfileSlot() == 3 && findVisibleByName("KC_SLOT_EMPTY_PROMPT") != null,
				"7I clicking empty slot opens KC_SLOT_EMPTY_PROMPT");
		clickByNameScrolled("KC_SLOT_CANCEL");
		check(kc.getPendingEmptyProfileSlot() == -1 && findVisibleByName("KC_SLOT_EMPTY_PROMPT") == null,
				"7I KC_SLOT_CANCEL dismisses empty-slot prompt");
		// Dual-column switcher toggles cleanly in-place
		clickByNameScrolled("KC_COL_2");
		check(kc.getActiveBindingColumn() == 1, "7I KC_COL_2 selects Column 2");
		check(findVisibleByName("KC_COL_BADGE_KEYBOARD_0") == null && findVisibleByName("KC_COL_BADGE_KEYBOARD_1") != null,
				"show just the selected binding column");
		clickByNameScrolled("KC_COL_1");
		check(kc.getActiveBindingColumn() == 0, "7I KC_COL_1 selects Column 1");

		// 1-click KC_KEY_0 arms capture & sets state.isTextInputActive() == true; second click cancels cleanly!
		clickByNameScrolled("KC_KEY_0");
		check(kc.isCapturingKey() && state.isTextInputActive(),
				"7F.6 1st click on KC_KEY_0 arms capture and sets textInputActive");
		clickByNameScrolled("KC_KEY_0");
		check(!kc.isCapturingAny() && !state.isTextInputActive(),
				"7F.6 2nd click on KC_KEY_0 cancels capture and clears textInputActive");

		// Switch to Shortcuts tab cleanly (zero clipping) + Dark screenshot
		clickByNameScrolled("KC_TAB_SHORTCUTS");
		check(kc.getActiveTab() == KeyConfigMenuController.Tab.SHORTCUTS,
				"7F.6 KC_TAB_SHORTCUTS switched to SHORTCUTS tab");
		scrollToTop();
		check(findVisibleByName("KC_SHORTCUTS_RESET_ALL") != null && findVisibleByName("KC_SC_BIND_0") != null,
				"7F.6 KEY_CONFIG Shortcuts actors must be visible");
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:DARK_SHORTCUTS");
		captureScreenshot("en-dark-12-key-config-shortcuts.png");

		// Switch back to Play Keys + Light theme screenshot (EN & ZH 7K)
		clickByNameScrolled("KC_TAB_PLAY_KEYS");
		check(kc.getActiveTab() == KeyConfigMenuController.Tab.PLAY_KEYS, "switched back to PLAY_KEYS tab");
		clickByName("MENU_THEME_TOGGLE");
		check(controller.isLightMenuTheme(), "switched KEY_CONFIG to Light theme");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:LIGHT_PLAY_KEYS");
		captureScreenshot("en-light-11-key-config-play.png");
		captureScreenshot("en-light-09-key-config.png");

		controller.setMenuLanguage("ZH");
		overlay.draw();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:ZH_LIGHT_7K");
		captureScreenshot("zh-light-09-key-config.png");
		clickByName("MENU_THEME_TOGGLE");
		check(!controller.isLightMenuTheme(), "switched to ZH Dark for 7K KeyConfig");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:ZH_DARK_7K");
		captureScreenshot("zh-dark-09-key-config.png");
		controller.setMenuLanguage("EN");
		overlay.draw();

		// Phase 7H: 14K DP Dual Deck + Live Conflict + 24K Dual-Octave Piano hit-testing
		BMSPlayerInputProcessor origInput = main.getInputProcessor();
		PlayModeConfig mode14 = main.getPlayerConfig().getMode14();
		String origC1Name = mode14.getController()[0].getName();
		String origC2Name = mode14.getController()[1].getName();
		int[] origC1Keys = mode14.getController()[0].getKeyAssign().clone();
		int[] origC2Keys = mode14.getController()[1].getKeyAssign().clone();
		int[] origKb14Keys = mode14.getKeyboardConfig().getKeyAssign().clone();
		try {
			mode14.getController()[0].setName("StageCtrl1");
			mode14.getController()[1].setName("StageCtrl2");
			Arrays.fill(mode14.getController()[0].getKeyAssign(), -1);
			Arrays.fill(mode14.getController()[1].getKeyAssign(), -1);
			mode14.getController()[0].getKeyAssign()[6] = 5;
			mode14.getController()[1].getKeyAssign()[6] = 5;  // Owner: 1P-7 KEY (row 6) BTN 5
			mode14.getController()[1].getKeyAssign()[12] = 9; // Target: 2P-4 KEY (row 12) BTN 9
			mode14.getKeyboardConfig().getKeyAssign()[12] = Keys.Z;

			AtomicBoolean c1Connected = new AtomicBoolean(true);
			AtomicBoolean c2Connected = new AtomicBoolean(true);
			com.badlogic.gdx.controllers.Controller gdxC1 = createStageMockController("StageCtrl1", c1Connected);
			com.badlogic.gdx.controllers.Controller gdxC2 = createStageMockController("StageCtrl2", c2Connected);
			BMSPlayerInputProcessor stageInput = KeyboardQueueTestSupport.input(mode14.getKeyboardConfig());
			BMControllerInputProcessor ctrl1 = new BMControllerInputProcessor(stageInput, "StageCtrl1", gdxC1, mode14.getController()[0]);
			BMControllerInputProcessor ctrl2 = new BMControllerInputProcessor(stageInput, "StageCtrl2", gdxC2, mode14.getController()[1]);
			set(ctrl1, BMControllerInputProcessor.class, "enabled", true);
			set(ctrl2, BMControllerInputProcessor.class, "enabled", true);
			set(stageInput, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { ctrl1, ctrl2 });
			set(stageInput, BMSPlayerInputProcessor.class, "midiinput", new MidiInputProcessor(stageInput));
			set(main, MainController.class, "input", stageInput);

			// 14K DP Dual Deck: KC_SIDE_SWITCH hidden on 14K + twin turntables + live hot-plug bitmask refresh on draw() WITHOUT markDirty()
			kc.selectMode(Mode.BEAT_14K);
			overlay.draw();
			check(findVisibleByName("KC_SIDE_SWITCH") == null, "7I KC_SIDE_SWITCH must be hidden on 14K DP");
			check(findVisibleByName("KC_TURNTABLE_0") != null && findVisibleByName("KC_TURNTABLE_1") != null,
					"7I 14K DP must render both 1P and 2P rotating turntables");
			check(findVisibleLabelContaining("3 / 4") != null && findVisibleLabelContaining("2 / 4") == null,
					"7I T855 initial 14K online badge must show 3 / 4");
			c2Connected.set(false);
			overlay.draw(); // NO controller.markDirty()!
			check(findVisibleLabelContaining("2 / 4") != null && findVisibleLabelContaining("3 / 4") == null,
					"7I T855 disconnect must update online badge 3 / 4 -> 2 / 4 automatically on next draw()");
			c2Connected.set(true);
			overlay.draw(); // NO controller.markDirty()!
			check(findVisibleLabelContaining("3 / 4") != null && findVisibleLabelContaining("2 / 4") == null,
					"7I T855 reconnect must update online badge 2 / 4 -> 3 / 4 automatically on next draw()");

			// 14K DP Dual Deck + Live Conflict (trigger under each active locale so banner + status match!)
			check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "7H arm 14K row 12 CTRL2");
			ctrl2.setLastPressedButton(5);
			overlay.draw(); // invokes kc.pollCapture() & rebuilds conflict UI!
			check(kc.hasActiveConflict()
							&& findVisibleByName("KC_CONFLICT_BAR") != null
							&& findVisibleByName("KC_CONFLICT_RETRY") != null
							&& findVisibleByName("KC_CONFLICT_CANCEL") != null,
					"7H 14K conflict displays KC_CONFLICT_BAR / RETRY / CANCEL");
			Actor clearC2 = findVisibleByName("KC_CLEAR_CONTROLLER_2");
			check(clearC2 instanceof Button && ((Button) clearC2).isDisabled(),
					"7H KC_CLEAR_CONTROLLER_2 MUST be disabled during active conflict on row 12");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_EN_DARK");
			captureScreenshot("en-dark-09b-key-config-14k-conflict.png");

			clickByName("MENU_THEME_TOGGLE");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_EN_LIGHT");
			captureScreenshot("en-light-09b-key-config-14k-conflict.png");

			controller.setMenuLanguage("ZH");
			kc.cancelCapture();
			check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "7H re-arm 14K conflict in ZH");
			ctrl2.setLastPressedButton(5);
			overlay.draw();
			check(kc.hasActiveConflict(), "7H ZH conflict active");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_ZH_LIGHT");
			captureScreenshot("zh-light-09b-key-config-14k-conflict.png");

			clickByName("MENU_THEME_TOGGLE");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_ZH_DARK");
			captureScreenshot("zh-dark-09b-key-config-14k-conflict.png");

			controller.setMenuLanguage("JA");
			kc.cancelCapture();
			check(kc.startCapture(12, KeyConfigMenuController.DeviceSlot.CONTROLLER_2), "7H re-arm 14K conflict in JA");
			ctrl2.setLastPressedButton(5);
			overlay.draw();
			check(kc.hasActiveConflict(), "7H JA conflict active");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_JA_DARK");
			captureScreenshot("ja-dark-09b-key-config-14k-conflict.png");

			clickByName("MENU_THEME_TOGGLE");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:14K_CONFLICT_JA_LIGHT");
			captureScreenshot("ja-light-09b-key-config-14k-conflict.png");

			// Restore EN Dark and cancel conflict cleanly via KC_CONFLICT_CANCEL
			clickByName("MENU_THEME_TOGGLE");
			controller.setMenuLanguage("EN");
			overlay.draw();
			clickByNameScrolled("KC_CONFLICT_CANCEL");
			check(!kc.hasActiveConflict() && findVisibleByName("KC_CONFLICT_BAR") == null,
					"7H KC_CONFLICT_CANCEL clears conflict and removes KC_CONFLICT_BAR");

			// 24K Dual-Octave Piano + Real Stage.hit(...) white/black key occlusion verification (T847)
			kc.selectMode(Mode.KEYBOARD_24K);
			overlay.draw();
			List<KeyConfigMenuController.KeyItem> items24 = kc.getKeyItems();
			check(items24.size() == 29, "7H 24K must expose exactly 29 logical items, got " + items24.size());
			int sCount = 0, selCount = 0, fnCount = 0;
			for (int i = 0; i < items24.size(); i++) {
				int code = items24.get(i).keyCodeIndex();
				if (code == -1) sCount++;
				if (code == -2) selCount++;
				if (code == -3) fnCount++;
				check(findVisibleByName("KC_KEY_" + i) != null, "7H 24K missing visible actor KC_KEY_" + i);
			}
			check(sCount == 1 && selCount == 1 && fnCount == 1, "7H 24K single shared START/SELECT/FUNC");

			Actor whiteC2 = scrollIntoView("KC_KEY_12"); // C2 white key
			Actor blackCs2 = findVisibleByName("KC_KEY_13"); // C#2 black key
			check(whiteC2 != null && blackCs2 != null, "7H 24K C2 (KC_KEY_12) & C#2 (KC_KEY_13) present");
			Vector2 whiteLowerStage = whiteC2.localToStageCoordinates(
					new Vector2(whiteC2.getWidth() * 0.5f, whiteC2.getHeight() * 0.25f));
			Actor hitWhite = stage.hit(whiteLowerStage.x, whiteLowerStage.y, true);
			check(isSelfOrDescendantOf(hitWhite, whiteC2) && !isSelfOrDescendantOf(hitWhite, blackCs2),
					"7H T847 stage.hit on C2 lower half must hit KC_KEY_12 without black-key occlusion (hit=" + hitWhite + ")");

			Vector2 blackCenterStage = blackCs2.localToStageCoordinates(
					new Vector2(blackCs2.getWidth() * 0.5f, blackCs2.getHeight() * 0.5f));
			Actor hitBlack = stage.hit(blackCenterStage.x, blackCenterStage.y, true);
			check(isSelfOrDescendantOf(hitBlack, blackCs2) && !isSelfOrDescendantOf(hitBlack, whiteC2),
					"7H T847 stage.hit on C#2 center must hit KC_KEY_13 without white-key occlusion (hit=" + hitBlack + ")");

			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:24K_PIANO_EN_DARK");
			captureScreenshot("en-dark-09c-key-config-24k-piano.png");

			clickByName("MENU_THEME_TOGGLE");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:24K_PIANO_EN_LIGHT");
			captureScreenshot("en-light-09c-key-config-24k-piano.png");

			controller.setMenuLanguage("ZH");
			overlay.draw();
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:24K_PIANO_ZH_LIGHT");
			captureScreenshot("zh-light-09c-key-config-24k-piano.png");

			clickByName("MENU_THEME_TOGGLE");
			scrollToTop();
			checkNoClippedButtonsOrMissingGlyphs("KEY_CONFIG:24K_PIANO_ZH_DARK");
			captureScreenshot("zh-dark-09c-key-config-24k-piano.png");
		} finally {
			controller.setMenuLanguage("EN");
			if (controller.isLightMenuTheme()) {
				controller.setLightMenuTheme(false);
			}
			kc.selectMode(Mode.BEAT_7K);
			mode14.getController()[0].setName(origC1Name);
			mode14.getController()[1].setName(origC2Name);
			System.arraycopy(origC1Keys, 0, mode14.getController()[0].getKeyAssign(), 0, origC1Keys.length);
			System.arraycopy(origC2Keys, 0, mode14.getController()[1].getKeyAssign(), 0, origC2Keys.length);
			System.arraycopy(origKb14Keys, 0, mode14.getKeyboardConfig().getKeyAssign(), 0, origKb14Keys.length);
			set(main, MainController.class, "input", origInput);
			overlay.draw();
		}

		// Back returns cleanly from View.KEY_CONFIG -> SYSTEM_SETTINGS -> ROOT
		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.SYSTEM_SETTINGS,
				"7F.6 MENU_BACK from KEY_CONFIG returns to SYSTEM_SETTINGS");
		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back returns from SYSTEM_SETTINGS to ROOT");
	}

	private static boolean isSelfOrDescendantOf(Actor candidate, Actor ancestor) {
		for (Actor a = candidate; a != null; a = a.getParent()) {
			if (a == ancestor) {
				return true;
			}
		}
		return false;
	}

	private static com.badlogic.gdx.controllers.Controller createStageMockController(String name, AtomicBoolean connected) {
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

	private void checkRandomTrainerStage(MainController main, InGameMenuState state, BMSModel stageModel, MusicSelector select) throws Exception {
		clickByName("RANDOM_TRAINER");
		check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "random trainer click");
		check(!state.isDraggablePanelActive(), "random trainer must remain centered");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:initial");

		// Verify EN, ZH, and JA Toolbox 5 buttons unclipped (with >=10px diagonal breathing room in wide mode)!
		verifyToolboxModeButtons("EN", new String[][] {
				{ "RT_PRESET_IDENTITY", "STD" },
				{ "RT_PRESET_MIRROR", "MIR" },
				{ "RT_MODE_OFF", "RAN" },
				{ "RT_TB_GROUP", "GRP" },
				{ "RT_TB_LOCK", "LCK" }
		});
		controller.setMenuLanguage("ZH");
		overlay.draw();
		verifyToolboxModeButtons("ZH", new String[][] {
				{ "RT_PRESET_IDENTITY", "正" },
				{ "RT_PRESET_MIRROR", "镜" },
				{ "RT_MODE_OFF", "乱" },
				{ "RT_TB_GROUP", "组" },
				{ "RT_TB_LOCK", "锁" }
		});
		controller.setMenuLanguage("JA");
		overlay.draw();
		verifyToolboxModeButtons("JA", new String[][] {
				{ "RT_PRESET_IDENTITY", "正" },
				{ "RT_PRESET_MIRROR", "鏡" },
				{ "RT_MODE_OFF", "乱" },
				{ "RT_TB_GROUP", "組" },
				{ "RT_TB_LOCK", "鎖" }
		});
		controller.setMenuLanguage("EN");
		overlay.draw();

		check(findVisibleByName("RT_SPEED_TRACK") == null && findVisibleByName("RT_RESET_ALL") == null,
				"training controls must not crowd arrangement");
		clickByNameScrolled("RT_TAB_TRAINING");
		check(findVisibleByName("RT_LANE_0") == null && findVisibleByName("RT_SPEED_TRACK") != null,
				"training tab isolates score and speed controls");
		// At 1280x720, the training reset must be reachable without scrolling.
		if (targetWidth >= 1200 && targetHeight >= 700) {
			Actor rtScrollActor = stage.getScrollFocus();
			check(rtScrollActor instanceof ScrollPane, "RANDOM_TRAINER scrollFocus must be ScrollPane");
			ScrollPane rtWideScroll = (ScrollPane) rtScrollActor;
			rtWideScroll.validate();
			float rtMaxY = rtWideScroll.getMaxY();
			Actor resetAllBtn = findVisibleByName("RT_RESET_ALL");
			check(resetAllBtn != null, "RT_RESET_ALL visible at 1280x720");
			float resetBottomInScroll = resetAllBtn.localToAscendantCoordinates(rtWideScroll, new Vector2(0f, 0f)).y;
			System.out.println("RT_7K_1280x720 scrollMaxY=" + rtMaxY + ", resetAllBottomInScroll=" + resetBottomInScroll
					+ ", scrollH=" + rtWideScroll.getHeight());
			check(rtMaxY <= 2f || resetBottomInScroll >= -0.5f,
					"RANDOM_TRAINER 7K overflows 1280x720 viewport (scrollMaxY=" + rtMaxY
							+ ", resetAllBottomInScroll=" + resetBottomInScroll + ")");
		}

		RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();

		clickByNameScrolled("RT_TAB_RECENT");
		check(findVisibleByName("RT_HISTORY_EMPTY") != null && findVisibleByName("RT_INPUT_SPEED") == null,
				"only recent orders appear in history");
		clickByNameScrolled("RT_TAB_ORDER");
		clickByNameScrolled("RT_ENTER_CODE");
		final var field = (com.badlogic.gdx.scenes.scene2d.ui.TextField) findVisibleByName("RT_CODE_FIELD");
		check(field != null && state.isTextInputActive(), "typing an order owns keyboard focus");
		field.setText("1123456");
		clickByName("RT_CODE_APPLY");
		check(findVisibleByName("RT_CODE_FIELD") == field && rt.isStatusError(), "reject duplicate lanes");
		field.setText("1,2,3,4,5,6,7");
		clickByName("RT_CODE_APPLY");
		check(findVisibleByName("RT_CODE_FIELD") == null && !state.isTextInputActive()
				&& "1234567".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0))),
				"apply a valid order and release focus");

		for (int i = 0; i < rt.getNavRows().size() && findVisibleByName("RT_SPEED_TRACK") == null; i++) {
			controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			overlay.draw();
		}
		check(findVisibleByName("RT_SPEED_TRACK") != null && findVisibleByName("RT_LANE_0") == null,
				"keyboard focus on training must display the training tab");
		controller.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
		overlay.draw();
		check(findVisibleByName("RT_LANE_0") != null && findVisibleByName("RT_SPEED_TRACK") == null,
				"moving keyboard focus back to arrangement restores the order tab");

		// 1) SP MANUAL_FIXED + #792 KeyDeckCanvas.isTransform() & pads inside keyWell + 3617425 Dark PNG
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_MANUAL");
		verifyKeyDeckTransformAndKeyWellAlignment("SP_7K_MANUAL");

		clickByNameScrolled("RT_LANE_0");
		check(rt.getSelectedSwapSlot() == 0, "clicking RT_LANE_0 arms swap slot 0");
		main.toggleInGameMenu();
		overlay.draw();
		check(rt.getSelectedSwapSlot() == -1
				&& controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER,
				"#514: physical ESC cancels lane swap selection without leaving RANDOM_TRAINER");

		clickByNameScrolled("RT_LANE_0");
		clickByNameScrolled("RT_LANE_2");
		check("3214567".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0))),
				"stage swap persisted 3214567, got " + RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)));

		// Seed 3617425 for Dark screenshot & #780 locked-key drag verification
		check(rt.applyLaneDigits(0, "3617425"), "seed 3617425");
		overlay.draw();
		settleActiveKeyDeck();
		verifyKeyDeckVisualOrderMatches("DARK_7K_3617425", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:7K_3617425");
		captureScreenshot("en-dark-03-rt-7k-3617425.png");

		// D2 #780: Locked-key drag on real Stage (pin slot 1='6', drag slot 1->5 keeps lock; clean tap toggles once; cancelTouchFocus fires no click!)
		int prevRandomOpt = main.getPlayerConfig().getRandom();
		main.getPlayerConfig().setRandom(2); // RANDOM active so 鎖 / 組+鎖 show active state cleanly (#805)
		clickByNameScrolled("RT_TB_LOCK");
		check(rt.isToolboxLockRandomActive(0), "#780 鎖 active");
		// Verify frame-1 immediately after RT_TB_LOCK rebuild does NOT stack all 7 keys at x=0 (#588/#805)!
		verifyKeyDeckVisualOrderMatches("FRAME1_AFTER_RT_TB_LOCK", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		clickByNameScrolled("RT_LANE_1");
		check(rt.getEffectiveLockedPositions(0)[1] == 5, "#780 slot 1 pinned to key 5 ('6')");

		Actor lockedPad1 = scrollIntoView("RT_LANE_1");
		Actor targetPad5 = findVisibleByName("RT_LANE_5");
		check(targetPad5 != null, "#780 RT_LANE_5 visible");
		Vector2 p1Scr = lockedPad1.localToScreenCoordinates(new Vector2(lockedPad1.getWidth() / 2f, lockedPad1.getHeight() / 2f));
		Vector2 p5Scr = targetPad5.localToScreenCoordinates(new Vector2(targetPad5.getWidth() / 2f, targetPad5.getHeight() / 2f));
		check(stage.touchDown((int) p1Scr.x, (int) p1Scr.y, 0, 0), "#780 down on locked slot 1");
		stage.touchDragged((int) ((p1Scr.x + p5Scr.x) * 0.5f), (int) p1Scr.y, 0);
		stage.touchDragged((int) p5Scr.x, (int) p5Scr.y, 0);
		stage.touchUp((int) p5Scr.x, (int) p5Scr.y, 0, 0);
		overlay.draw();
		check(rt.getEffectiveLockedPositions(0)[1] == 5,
				"#780: dragging locked slot 1 to slot 5 MUST keep lock active (onPadClick NOT fired)");

		// Clean tap toggles lock OFF once, then tap again pins back ON
		Vector2 tap1 = findVisibleByName("RT_LANE_1").localToScreenCoordinates(
				new Vector2(lockedPad1.getWidth() / 2f, lockedPad1.getHeight() / 2f));
		check(stage.touchDown((int) tap1.x, (int) tap1.y, 0, 0), "#780 clean tap down");
		check(stage.touchUp((int) tap1.x, (int) tap1.y, 0, 0), "#780 clean tap up");
		overlay.draw();
		check(rt.getEffectiveLockedPositions(0)[1] == -1, "#780 clean tap toggled lock OFF once");
		clickByNameScrolled("RT_LANE_1");
		check(rt.getEffectiveLockedPositions(0)[1] == 5, "#780 re-pinned slot 1='6'");

		// cancelTouchFocus fires no click
		Actor pad1ForCancel = scrollIntoView("RT_LANE_1");
		Vector2 cancelPt = pad1ForCancel.localToScreenCoordinates(
				new Vector2(pad1ForCancel.getWidth() / 2f, pad1ForCancel.getHeight() / 2f));
		check(stage.touchDown((int) cancelPt.x, (int) cancelPt.y, 0, 0), "#780 down before cancelTouchFocus");
		stage.cancelTouchFocus();
		stage.touchUp((int) cancelPt.x, (int) cancelPt.y, 0, 0);
		overlay.draw();
		check(rt.getEffectiveLockedPositions(0)[1] == 5, "#780 cancelTouchFocus fired no click (lock stayed active)");

		// Enable 組 alongside 鎖 for Dark 鎖+組 screenshot
		clickByNameScrolled("RT_TB_GROUP");
		check(rt.isToolboxGroupActive(0) && rt.isToolboxLockRandomActive(0), "鎖+組 dual active on Stage");
		// Verify frame-1 immediately after RT_TB_GROUP rebuild does NOT stack keys at x=0 (#588/#805)!
		verifyKeyDeckVisualOrderMatches("FRAME1_AFTER_RT_TB_GROUP", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:7K_LOCK_GROUP");
		captureScreenshot("en-dark-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevRandomOpt);

		// SC / RANDOM+ (#693/#700/#712/#713) verification on BEAT_7K (P1 & P2), BEAT_5K (P1), and ASSIST_MODIFIER badge!
		clickByNameScrolled("RT_PRESET_IDENTITY");
		check(findVisibleByName("RT_LANE_7") == null, "includeScratch=false omits SC pad RT_LANE_7");
		Label codeBoxOff = (Label) findVisibleByName("RT_CODE_BOX");
		check(codeBoxOff != null && !codeBoxOff.getText().toString().contains("SC"),
				"includeScratch=false RT_CODE_BOX omits SC");

		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		check(main.getPlayerConfig().getRandomTrainer().isIncludeScratch(), "includeScratch toggled ON");
		scrollToTop();
		Actor scPad1P = findVisibleByName("RT_LANE_7");
		Actor key1Pad1P = findVisibleByName("RT_LANE_0");
		check(scPad1P != null && key1Pad1P != null, "1P SC and key 1 pads visible");
		float scX1P = scPad1P.localToStageCoordinates(new Vector2(0f, 0f)).x;
		float key1X1P = key1Pad1P.localToStageCoordinates(new Vector2(0f, 0f)).x;
		check(scX1P < key1X1P, "1P SC must be strictly LEFT of key 1 (scX=" + scX1P + ", key1X=" + key1X1P + ")");
		Label codeBox7kP1 = (Label) findVisibleByName("RT_CODE_BOX");
		check("SC,1,2,3,4,5,6,7".equals(codeBox7kP1.getText().toString().trim()),
				"7K P1 RT_CODE_BOX expected SC,1,2,3,4,5,6,7 got " + codeBox7kP1.getText());
		// Verify ASSIST_MODIFIER provenance badge displays localized RANDOM+ assist text (NOT normal/ranked)!
		String expectedAssistBadge = MenuI18n.t("rt.ui.prov.assist");
		Label provBadge = findVisibleLabelContaining(expectedAssistBadge);
		check(provBadge != null, "ASSIST_MODIFIER provenance badge must show '" + expectedAssistBadge + "'");
		String provText = provBadge.getText().toString();
		check(provText.contains("RANDOM+") && !provText.contains(MenuI18n.t("rt.ui.policy.ranked")),
				"ASSIST_MODIFIER badge must show RANDOM+ assist and NOT ranked (got: " + provText + ")");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:7K_SC_P1");
		captureScreenshot("en-dark-05-rt-7k-sc.png");

		// 5K P1 RT_CODE_BOX -> SC,1,2,3,4,5
		stageModel.setMode(Mode.BEAT_5K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		Label codeBox5kP1 = (Label) findVisibleByName("RT_CODE_BOX");
		check("SC,1,2,3,4,5".equals(codeBox5kP1.getText().toString().trim()),
				"5K P1 RT_CODE_BOX expected SC,1,2,3,4,5 got " + codeBox5kP1.getText());

		// 7K P2 (physical PlaySide.P2) -> SC strictly RIGHT of key 7, RT_CODE_BOX == 1,2,3,4,5,6,7,SC
		stageModel.setMode(Mode.BEAT_7K);
		main.getPlayerConfig().setIndependentPlaySides(true);
		set(select, MusicSelector.class, "selectedPlaySide", PlaySide.P2);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		Actor scPad2P = findVisibleByName("RT_LANE_7");
		Actor key7Pad2P = findVisibleByName("RT_LANE_6");
		check(scPad2P != null && key7Pad2P != null, "2P SC and key 7 pads visible");
		float scX2P = scPad2P.localToStageCoordinates(new Vector2(0f, 0f)).x;
		float key7X2P = key7Pad2P.localToStageCoordinates(new Vector2(0f, 0f)).x;
		check(scX2P > key7X2P, "2P SC must be strictly RIGHT of key 7 (scX=" + scX2P + ", key7X=" + key7X2P + ")");
		Label codeBox7kP2 = (Label) findVisibleByName("RT_CODE_BOX");
		check("1,2,3,4,5,6,7,SC".equals(codeBox7kP2.getText().toString().trim()),
				"7K P2 RT_CODE_BOX expected 1,2,3,4,5,6,7,SC got " + codeBox7kP2.getText());

		// Restore P1 + includeScratch OFF
		set(select, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
		main.getPlayerConfig().setIndependentPlaySides(false);
		overlay.draw();
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		check(!main.getPlayerConfig().getRandomTrainer().isIncludeScratch(), "includeScratch restored OFF");

		clickByNameScrolled("RT_PRESET_MIRROR");
		check("7654321".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0))),
				"stage mirror preset persisted 7654321");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_MIRROR");

		// 2) Legacy CONSTRAINED_RANDOM: sameColor, lock slot 0, reroll preview
		clickByNameScrolled("RT_MODE_CONSTRAINED_RANDOM");
		clickByNameScrolled("RT_SAME_COLOR");
		clickByNameScrolled("RT_LOCK_0");
		clickByNameScrolled("RT_REROLL_PREVIEW");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_CONSTRAINED");

		// 3) Training isolation banner & recovery + RT_SPEED_TRACK continuous drag + 7F.3 RT_INPUT_SPEED click-to-type
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_SPEED_MINUS");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 99,
				"7F.3 stage speed fine-stepped to 99%, got " + main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent());
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") != null, "training banner visible at 99% speed");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:TRAINING_SPEED_BANNER");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") == null, "training banner dismissed after RT_BANNER_RESET_TRAINING");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 100, "speed restored to 100%");

		typeIntoNumericInput("RT_INPUT_SPEED", "93", true, state);
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 93,
				"7F.3 RT_INPUT_SPEED expected 93, got " + main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent());
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") != null, "training banner visible at 93% speed");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 100,
				"7F.3 RT_BANNER_RESET_TRAINING restored speed to 100%");

		Actor speedTrackBefore = scrollIntoView("RT_SPEED_TRACK");
		int speedBeforeDrag = main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent();
		dragSliderTrack(speedTrackBefore, 0.20f, 0.50f, 0.80f);
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() != speedBeforeDrag,
				"RT_SPEED_TRACK drag updated trainingSpeedPercent");
		check(findVisibleByName("RT_SPEED_TRACK") == speedTrackBefore,
				"RT_SPEED_TRACK actor instance survived continuous drag without rebuild");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 100,
				"speed restored to 100% after slider drag");

		clickByNameScrolled("RT_CONSTRAINED_TRAINING");
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") != null, "training banner visible for constrainedAsTraining");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:CONSTRAINED_TRAINING_BANNER");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") == null, "training banner dismissed after clearing constrainedAsTraining");

		clickByNameScrolled("RT_TAB_ORDER");
		// 4) DP (BEAT_14K) 2P + #792 compact non-overlapping DP sideBar + D2 #690 zero-jump consecutive speed-down!
		stageModel.setMode(Mode.BEAT_14K);
		overlay.draw();
		TextButton side1PBtn = (TextButton) findVisibleByName("RT_SIDE_1P");
		TextButton side2PBtn = (TextButton) findVisibleByName("RT_SIDE_2P");
		check(side1PBtn != null && side2PBtn != null, "DP 1P/2P side tabs visible after mode switch");
		clickByNameScrolled("RT_SIDE_2P");
		check(rt.getActiveSide() == 1, "switched to 2P tab");
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_TB_GROUP");
		clickByNameScrolled("RT_LANE_0");
		scrollToTop();
		// Verify #792 DP sideBar labels are compact & strictly non-overlapping (no sibling bounding-box collision!)
		side1PBtn = (TextButton) findVisibleByName("RT_SIDE_1P");
		side2PBtn = (TextButton) findVisibleByName("RT_SIDE_2P");
		float right1P = side1PBtn.localToStageCoordinates(new Vector2(side1PBtn.getWidth(), 0f)).x;
		float left2P = side2PBtn.localToStageCoordinates(new Vector2(0f, 0f)).x;
		check(right1P <= left2P + 1f,
				"#792 DP sideBar 1P and 2P buttons must not overlap (right1P=" + right1P + ", left2P=" + left2P + ")");
		check(side1PBtn.getText().length() <= 18 && side2PBtn.getText().length() <= 18,
				"#792 DP sideBar labels must stay compact: '" + side1PBtn.getText() + "' | '" + side2PBtn.getText() + "'");
		check(side1PBtn.getClip() && side2PBtn.getClip(), "#792 SegmentedBar buttons clip text cleanly");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:DP_2P_CONSTRAINED");

		clickByNameScrolled("RT_TAB_TRAINING");
		// D2 #690: scroll RT_SPEED_MINUS into view ONCE, then click TWICE at the EXACT SAME screen coordinates!
		Actor speedMinusBefore = scrollIntoView("RT_SPEED_MINUS");
		ScrollPane rtScroll = findEnclosingScrollPane(speedMinusBefore);
		check(rtScroll != null, "RT_SPEED_MINUS inside ScrollPane");
		float scrollBefore = rtScroll.getScrollY();
		Vector2 screenCenter = speedMinusBefore.localToScreenCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f));
		float stageYBefore = speedMinusBefore.localToStageCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f)).y;

		check(stage.touchDown((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 1 down");
		check(stage.touchUp((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 1 up");
		overlay.draw();
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 99, "#690 click 1 -> 99%");
		check(findVisibleByName("RT_BANNER_RESET_TRAINING") != null, "#690 alertBar training reset visible");
		float scrollAfter1 = rtScroll.getScrollY();
		float stageYAfter1 = speedMinusBefore.localToStageCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f)).y;
		check(Math.abs(scrollAfter1 - scrollBefore) < 0.5f,
				"#690 click 1 scroll jump: before=" + scrollBefore + " after=" + scrollAfter1);
		check(Math.abs(stageYAfter1 - stageYBefore) < 0.5f,
				"#690 click 1 button Y shift: before=" + stageYBefore + " after=" + stageYAfter1);
		check(findVisibleByName("RT_SPEED_MINUS") == speedMinusBefore,
				"#690 click 1 kept exact same RT_SPEED_MINUS actor instance (in-place update)");

		check(stage.touchDown((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 2 down");
		check(stage.touchUp((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 2 up");
		overlay.draw();
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 98, "#690 click 2 -> 98%");
		float scrollAfter2 = rtScroll.getScrollY();
		check(Math.abs(scrollAfter2 - scrollBefore) < 0.5f,
				"#690 click 2 scroll jump: before=" + scrollBefore + " after=" + scrollAfter2);
		check(findVisibleByName("RT_SPEED_MINUS") == speedMinusBefore,
				"#690 click 2 kept exact same RT_SPEED_MINUS actor instance");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		clickByNameScrolled("RT_TAB_ORDER");
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:DP_2P_MANUAL");

		// 5) POPN_9K check
		stageModel.setMode(Mode.POPN_9K);
		overlay.draw();
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:POPN_9K_MANUAL");

		// 6) KEYBOARD_24K: Buranka #701/#703/#716 Piano Layout & Morphing Drag + D2 #793 Vertical Drag inside ScrollPane + WU/WD code!
		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:24K_PIANO");
		verify24kPianoLayoutMorphingAndVerticalDrag(rt);
		captureScreenshot("en-dark-06-rt-24k-piano.png");

		// 24K + includeScratch=true -> RT_CODE_BOX starts with WU,WD,
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		scrollToTop();
		Label codeBox24Sc = (Label) findVisibleByName("RT_CODE_BOX");
		check(codeBox24Sc != null && codeBox24Sc.getText().toString().trim().startsWith("WU,WD,"),
				"24K P1 + wheel RT_CODE_BOX expected WU,WD,... got " + (codeBox24Sc != null ? codeBox24Sc.getText() : "null"));
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:24K_PIANO_WHEEL");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");

		// Restore BEAT_7K & reset all defaults
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_RESET_ALL");
		check(main.getPlayerConfig().getRandomTrainer().isDefaultInactive(), "RT_RESET_ALL restored default inactive");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:RESET_ALL");

		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from RANDOM_TRAINER to ROOT");
	}

	private void verifyKeyDeckTransformAndKeyWellAlignment(String ctx) {
		MenuWidgets.KeyDeckWidget deck = overlay.activeKeyDeck();
		check(deck != null, ctx + ": activeKeyDeck must be non-null");
		Group canvasGroup = null;
		for (Actor child : deck.getChildren()) {
			if (child instanceof Group g && g.getClass().getSimpleName().contains("KeyDeckCanvas")) {
				canvasGroup = g;
				break;
			}
		}
		check(canvasGroup != null && canvasGroup.isTransform(),
				ctx + " (#792): KeyDeckCanvas must have isTransform() == true");
		Actor keyWell = deck.getParent();
		check(keyWell != null, ctx + " (#792): KeyDeckWidget parent keyWell must exist");
		Vector2 wellBL = keyWell.localToStageCoordinates(new Vector2(0f, 0f));
		Vector2 wellTR = keyWell.localToStageCoordinates(new Vector2(keyWell.getWidth(), keyWell.getHeight()));
		for (int i = 0; i < deck.getPadCount(); i++) {
			Actor pad = deck.getPad(i);
			Vector2 pBL = pad.localToStageCoordinates(new Vector2(0f, 0f));
			Vector2 pTR = pad.localToStageCoordinates(new Vector2(pad.getWidth(), pad.getHeight()));
			check(pBL.x >= wellBL.x - 1.5f && pTR.x <= wellTR.x + 1.5f
					&& pBL.y >= wellBL.y - 1.5f && pTR.y <= wellTR.y + 1.5f,
					ctx + " (#792): pad " + i + " outside keyWell bounds");
		}
	}

	private void verify24kPianoLayoutMorphingAndVerticalDrag(RandomTrainerMenuController rt) {
		MenuWidgets.KeyDeckWidget deck = overlay.activeKeyDeck();
		check(deck != null && deck.getPadCount() == 24, "24K piano must have 24 pads");
		verifyKeyDeckTransformAndKeyWellAlignment("24K_PIANO");

		// Verify 14 white slots (taller) + 10 black slots (shorter, overlaid in 2+3 pattern per octave)
		int[] colors = RandomTrainerConfig.keyColorGroups(Mode.KEYBOARD_24K, 0, false);
		int whiteCount = 0;
		int blackCount = 0;
		float whiteH = deck.getSlotNominalH(0);
		float blackH = deck.getSlotNominalH(1);
		check(blackH < whiteH - 10f, "24K black slots must be strictly shorter than white slots (" + blackH + " vs " + whiteH + ")");
		for (int s = 0; s < 24; s++) {
			if (colors[s] == 0) {
				whiteCount++;
				check(Math.abs(deck.getSlotNominalH(s) - whiteH) < 0.5f, "white slot " + s + " height matches whiteH");
			} else {
				blackCount++;
				check(Math.abs(deck.getSlotNominalH(s) - blackH) < 0.5f, "black slot " + s + " height matches blackH");
				check(deck.getSlotNominalY(s) > 10f, "black slot " + s + " overlaid at upper portion of white keys");
			}
		}
		check(whiteCount == 14 && blackCount == 10, "24K piano has 14 white + 10 black slots");

		// Black key wins stage hit-test over overlapping white key!
		Actor blackPad1 = scrollIntoView("RT_LANE_1");
		Vector2 blackCenterStage = blackPad1.localToStageCoordinates(
				new Vector2(blackPad1.getWidth() / 2f, blackPad1.getHeight() / 2f));
		Actor hitActor = stage.hit(blackCenterStage.x, blackCenterStage.y, true);
		check(hitActor != null && (hitActor == blackPad1 || hitActor.isDescendantOf(blackPad1)),
				"#701: overlaid black key slot 1 must win hit-test over white keys (hit=" + hitActor + ")");

		// D2 #793 + Buranka #703/#716: vertical drag white key '5' (slot 4) UP onto short black key '4' (slot 3) inside ScrollPane!
		Actor pad4 = scrollIntoView("RT_LANE_4"); // white key 5 (0-based key 4)
		Actor pad3 = findVisibleByName("RT_LANE_3"); // black key 4 (0-based key 3)
		ScrollPane sp = findEnclosingScrollPane(pad4);
		check(sp != null && pad3 != null, "#793 24K pads inside ScrollPane");
		// Nudge scroll slightly if scrollable so non-zero scrollY is explicitly tested!
		if (sp.getMaxY() > 20f && sp.getScrollY() < 5f) {
			sp.setScrollY(Math.min(18f, sp.getMaxY()));
			sp.updateVisualScroll();
			sp.layout();
			stage.act(0f);
		}
		float scrollBefore = sp.getScrollY();
		boolean flickBefore = isFlickScroll(sp);

		Vector2 startScr = pad4.localToScreenCoordinates(new Vector2(pad4.getWidth() / 2f, pad4.getHeight() * 0.25f));
		Vector2 liftOutScr = new Vector2(startScr.x, Math.max(4f, startScr.y - 120f)); // lifted well outside piano slots!
		Vector2 target3Scr = pad3.localToScreenCoordinates(new Vector2(pad3.getWidth() / 2f, pad3.getHeight() / 2f));

		check(stage.touchDown((int) startScr.x, (int) startScr.y, 0, 0), "#793 down on white key 5 (slot 4)");
		// 1) Drag UP & OUT outside slots -> morphs toward compact square (36 or 28) AND ScrollPane scrollY preserved!
		stage.touchDragged((int) liftOutScr.x, (int) liftOutScr.y, 0);
		for (int i = 0; i < 30; i++) {
			deck.stepAnimation(0.016f);
		}
		float visWOut = deck.getKeyVisualW(4);
		float visHOut = deck.getKeyVisualH(4);
		check(Math.abs(visWOut - visHOut) < 2.5f && visWOut >= 26f && visWOut <= 38f,
				"#703 dragged-out key 5 must morph toward compact square 28/36 (got " + visWOut + "x" + visHOut + ")");
		check(Math.abs(sp.getScrollY() - scrollBefore) < 0.5f,
				"#793 vertical lift inside ScrollPane must preserve scrollY (before=" + scrollBefore + ", now=" + sp.getScrollY() + ")");

		// 2) Hover directly over target black slot 3 -> morphs toward slot 3's (getSlotNominalW(3), getSlotNominalH(3))!
		stage.touchDragged((int) target3Scr.x, (int) target3Scr.y, 0);
		for (int i = 0; i < 30; i++) {
			deck.stepAnimation(0.016f);
		}
		float visWOver = deck.getKeyVisualW(4);
		float visHOver = deck.getKeyVisualH(4);
		check(Math.abs(visWOver - deck.getSlotNominalW(3)) < 2.5f
				&& Math.abs(visHOver - deck.getSlotNominalH(3)) < 2.5f,
				"#703 hovering slot 3 must morph toward nominal (" + deck.getSlotNominalW(3) + "x"
						+ deck.getSlotNominalH(3) + "), got " + visWOver + "x" + visHOver);

		// 3) Drop on slot 3 -> reorder succeeds ('5' stays white short at slot 3, '4' stays black long at slot 4), scrollY & flickScroll restored!
		stage.touchUp((int) target3Scr.x, (int) target3Scr.y, 0, 0);
		overlay.draw();
		int[] afterLanes = rt.getEffectiveFixedLanes(0);
		check(afterLanes[3] == 4 && afterLanes[4] == 3,
				"#793/#716 drop white 5 onto black 4: expected slot3=4('5'), slot4=3('4'), got slot3="
						+ afterLanes[3] + ", slot4=" + afterLanes[4]);
		check(colors[afterLanes[3]] == 0 && deck.getSlotNominalH(3) == blackH,
				"#716 key '5' stays WHITE (color 0) in SHORT black slot 3");
		check(colors[afterLanes[4]] == 1 && deck.getSlotNominalH(4) == whiteH,
				"#716 key '4' stays BLACK (color 1) in LONG white slot 4");
		check(Math.abs(sp.getScrollY() - scrollBefore) < 0.5f,
				"#793 scrollY preserved after drop (before=" + scrollBefore + ", after=" + sp.getScrollY() + ")");
		check(isFlickScroll(sp) == flickBefore, "#793 ScrollPane.flickScroll restored after drop");

		// 4) Verify ScrollPane.flickScroll also restored on cancelTouchFocus AND resetKeyDrags()!
		Actor pad4Again = scrollIntoView("RT_LANE_4");
		Vector2 againScr = pad4Again.localToScreenCoordinates(new Vector2(pad4Again.getWidth() / 2f, pad4Again.getHeight() * 0.25f));
		check(stage.touchDown((int) againScr.x, (int) againScr.y, 0, 0), "#793 down for cancel test");
		stage.cancelTouchFocus();
		stage.touchUp((int) againScr.x, (int) againScr.y, 0, 0);
		check(isFlickScroll(sp) == flickBefore, "#793 ScrollPane.flickScroll restored after cancelTouchFocus");

		check(stage.touchDown((int) againScr.x, (int) againScr.y, 0, 0), "#793 down for resetKeyDrags test");
		MenuWidgets.resetKeyDrags();
		stage.cancelTouchFocus();
		check(isFlickScroll(sp) == flickBefore, "#793 ScrollPane.flickScroll restored after resetKeyDrags()");

		// Restore clean identity 24K and settle animation before screenshot
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
	}

	private void checkModsAndDualLocaleThemeStage(
			MainController main, InGameMenuState state, BMSModel stageModel, SkinSettingsController skins) throws Exception {
		// 1) View.MODS list -> open detail -> capture EN Dark PNGs -> live EN <-> JA preserves selectedModId -> 1-layer ESC peel
		clickByName("MODS");
		check(controller.getCurrentView() == InGameMenuController.View.MODS, "clicked View.MODS");
		checkNoClippedButtonsOrMissingGlyphs("MODS:EN_DARK_LIST");
		captureScreenshot("en-dark-07-mods-list.png");

		clickByNameScrolled("MOD_OPEN_stage.demo");
		check("stage.demo".equals(controller.getSelectedModId()), "opened stage.demo detail");
		checkNoClippedButtonsOrMissingGlyphs("MODS:EN_DARK_DETAIL");
		captureScreenshot("en-dark-08-mods-detail.png");

		// Live language switch EN -> JA -> EN preserves selectedModId & View.MODS!
		controller.setMenuLanguage("JA");
		overlay.draw();
		check(controller.getCurrentView() == InGameMenuController.View.MODS && "stage.demo".equals(controller.getSelectedModId()),
				"live language switch preserves View.MODS and selectedModId");
		controller.setMenuLanguage("EN");
		overlay.draw();

		// 1-layer ESC peel: detail -> MODS list
		main.toggleInGameMenu();
		overlay.draw();
		check(controller.getCurrentView() == InGameMenuController.View.MODS && controller.getSelectedModId() == null,
				"ESC #1 from MOD detail returns to View.MODS list");

		// 2) Live EN -> JA language switch on PLAY_SETTINGS preserves scrollY (0.0px jump!), view, focus, key-order & locks!
		RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		check(rt.applyLaneDigits(0, "3617425"), "seed 3617425 before live lang/theme switch");
		check(rt.toggleToolboxLockRandom(0), "arm 鎖 before live lang/theme switch");
		check(rt.toggleLockAtSlot(0, 1), "lock slot 1='6' before live lang/theme switch");

		clickByName("PLAY_SETTINGS");
		controller.setPlaySettingsPage(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER);
		overlay.draw();
		ScrollPane playScroll = (ScrollPane) stage.getScrollFocus();
		for (int i = 0; i < 13; i++) {
			controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			overlay.draw();
			playScroll = (ScrollPane) stage.getScrollFocus();
			if (playScroll.getScrollY() > 0f) {
				break;
			}
		}
		float scrollBeforeLang = playScroll.getScrollY();
		int focusBeforeLang = controller.getFocusedIndex();
		InGameMenuController.PlaySettingsPage pageBeforeLang = controller.getPlaySettingsPage();
		if (playScroll.getMaxY() > 2f) {
			check(scrollBeforeLang > 0f, "PLAY_SETTINGS scrolled before live language switch (focusedIndex="
					+ focusBeforeLang + ", maxY=" + playScroll.getMaxY() + ")");
		}
		controller.setMenuLanguage("JA");
		overlay.draw();
		ScrollPane playScrollAfterLang = (ScrollPane) stage.getScrollFocus();
		check(Math.abs(playScrollAfterLang.getScrollY() - scrollBeforeLang) < 0.5f,
				"live EN -> JA switch preserved PLAY_SETTINGS scrollY (before=" + scrollBeforeLang
						+ ", after=" + playScrollAfterLang.getScrollY() + ")");
		check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS
				&& controller.getFocusedIndex() == focusBeforeLang
				&& controller.getPlaySettingsPage() == pageBeforeLang,
				"live EN -> JA switch preserved view, page, and focus");
		check("3617425".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)))
				&& rt.getEffectiveLockedPositions(0)[1] == 5,
				"live EN -> JA switch preserved key-order and locks");
		verifyZeroClippedSidebarNavButtons("JA:PLAY_SETTINGS");
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:PLAY_SETTINGS");

		// Also verify live EN -> ZH switch preserves scrollY, view, page, focus, key-order & locks!
		controller.setMenuLanguage("EN");
		overlay.draw();
		float scrollBeforeZh = ((ScrollPane) stage.getScrollFocus()).getScrollY();
		controller.setMenuLanguage("ZH");
		overlay.draw();
		ScrollPane playScrollAfterZh = (ScrollPane) stage.getScrollFocus();
		check(Math.abs(playScrollAfterZh.getScrollY() - scrollBeforeZh) < 0.5f,
				"live EN -> ZH switch preserved PLAY_SETTINGS scrollY (before=" + scrollBeforeZh
						+ ", after=" + playScrollAfterZh.getScrollY() + ")");
		check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS
				&& controller.getFocusedIndex() == focusBeforeLang
				&& controller.getPlaySettingsPage() == pageBeforeLang,
				"live EN -> ZH switch preserved view, page, and focus");
		check("3617425".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0)))
				&& rt.getEffectiveLockedPositions(0)[1] == 5,
				"live EN -> ZH switch preserved key-order and locks");
		verifyZeroClippedSidebarNavButtons("ZH:PLAY_SETTINGS");
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:PLAY_SETTINGS");

		// Switch back to EN & toggle Dark (F) -> Light (E) via MENU_THEME_TOGGLE; verify Light cGold == #B45309!
		controller.setMenuLanguage("EN");
		overlay.draw();
		float scrollBeforeTheme = ((ScrollPane) stage.getScrollFocus()).getScrollY();
		clickByName("MENU_THEME_TOGGLE");
		check(controller.isLightMenuTheme(), "MENU_THEME_TOGGLE switched to E Light theme");
		Color expectedLightGold = Color.valueOf("B45309");
		Color actualLightGold = overlay.theme().cGold;
		check(Math.abs(actualLightGold.r - expectedLightGold.r) < 0.01f
				&& Math.abs(actualLightGold.g - expectedLightGold.g) < 0.01f
				&& Math.abs(actualLightGold.b - expectedLightGold.b) < 0.01f,
				"Light theme MenuTheme.cGold must equal #B45309, got " + actualLightGold);
		ScrollPane playScrollAfter = (ScrollPane) stage.getScrollFocus();
		check(Math.abs(playScrollAfter.getScrollY() - scrollBeforeTheme) < 1.5f,
				"theme toggle preserved PLAY_SETTINGS scrollY (before=" + scrollBeforeTheme
						+ ", after=" + playScrollAfter.getScrollY() + ")");
		clickByNameScrolled("PLAY_TAB_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:PLAY_SETTINGS");
		captureScreenshot("en-light-02-play-settings.png");

		clickByNameScrolled("PLAY_TAB_JUDGE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:PLAY_SETTINGS_JUDGE");
		captureScreenshot("en-light-02b-play-settings-judge.png");
		clickByNameScrolled("PLAY_TAB_SPEED");

		// EN Light Root + Quick Speed
		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT, "returned to EN Light ROOT");
		verifyZeroClippedSidebarNavButtons("EN_LIGHT:ROOT");
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:ROOT");
		captureScreenshot("en-light-01-root-dashboard.png");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:ROOT_QUICKSPEED");
		captureScreenshot("en-light-01b-overview-quickspeed.png");
		clickByNameScrolled("ROOT_QUICK_SPEED_DONE");

		// EN Light Random Trainer: 7K 3617425, 7K LCK+GRP, 7K+SC, 24K Piano
		clickByName("RANDOM_TRAINER");
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		check(rt.applyLaneDigits(0, "3617425"), "en-light 7K 3617425");
		overlay.draw();
		settleActiveKeyDeck();
		verifyKeyDeckVisualOrderMatches("EN_LIGHT_7K_3617425", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:RT_7K_3617425");
		captureScreenshot("en-light-03-rt-7k-3617425.png");

		int prevLightRandom = main.getPlayerConfig().getRandom();
		main.getPlayerConfig().setRandom(2);
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_LANE_1");
		clickByNameScrolled("RT_TB_GROUP");
		verifyKeyDeckVisualOrderMatches("EN_LIGHT_7K_LOCK_GROUP", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:RT_7K_LOCK_GROUP");
		captureScreenshot("en-light-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevLightRandom);

		clickByNameScrolled("RT_PRESET_IDENTITY");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:RT_7K_SC");
		captureScreenshot("en-light-05-rt-7k-sc.png");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");

		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:RT_24K_PIANO");
		captureScreenshot("en-light-06-rt-24k-piano.png");

		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_RESET_ALL");

		// EN Light MODS list + detail, System Settings, Floating Skin Panel
		clickByName("MODS");
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:MODS_LIST");
		captureScreenshot("en-light-07-mods-list.png");
		clickByNameScrolled("MOD_OPEN_stage.demo");
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:MODS_DETAIL");
		captureScreenshot("en-light-08-mods-detail.png");

		clickByName("SYSTEM_SETTINGS");
		clickByName("SYSTEM_TAB_DISPLAY");
		checkNoClippedButtonsOrMissingGlyphs("EN_LIGHT:SYSTEM_SETTINGS");
		captureScreenshot("en-light-09-system-settings.png");

		clickByName("MENU_BACK");
		clickByName("SKIN_SETTINGS");
		check(state.isDraggablePanelActive(), "en-light floating skin panel active");
		captureScreenshot("en-light-10-skin-settings-floating.png");
		clickByName("SKIN_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT, "returned from en-light skin panel to ROOT");

		// 3) JA Light & JA Dark captures + full zero-clipped sidebar & glyph verification!
		controller.setMenuLanguage("JA");
		overlay.draw();
		verifyZeroClippedSidebarNavButtons("JA_LIGHT:ROOT");
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:ROOT");
		captureScreenshot("ja-light-01-root-dashboard.png");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:ROOT_QUICKSPEED");
		captureScreenshot("ja-light-01b-overview-quickspeed.png");
		clickByNameScrolled("ROOT_QUICK_SPEED_DONE");

		clickByName("PLAY_SETTINGS");
		clickByNameScrolled("PLAY_TAB_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:PLAY_SETTINGS");
		captureScreenshot("ja-light-02-play-settings.png");
		clickByNameScrolled("PLAY_TAB_JUDGE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:PLAY_SETTINGS_JUDGE");
		captureScreenshot("ja-light-02b-play-settings-judge.png");
		clickByNameScrolled("PLAY_TAB_SPEED");

		clickByName("SYSTEM_SETTINGS");
		clickByName("SYSTEM_TAB_DISPLAY");
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:SYSTEM_SETTINGS");
		captureScreenshot("ja-light-09-system-settings.png");

		clickByName("RANDOM_TRAINER");
		check(rt.applyLaneDigits(0, "3617425"), "ja-light 7K 3617425");
		main.getPlayerConfig().setRandom(2);
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_LANE_1");
		clickByNameScrolled("RT_TB_GROUP");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_LIGHT:RT_7K_LOCK_GROUP");
		captureScreenshot("ja-light-04-rt-7k-lock-group.png");

		// Switch JA Light -> JA Dark
		clickByName("MENU_THEME_TOGGLE");
		check(!controller.isLightMenuTheme(), "switched to JA Dark");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:RT_7K_LOCK_GROUP");
		captureScreenshot("ja-dark-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevLightRandom);
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_RESET_ALL");

		clickByName("PLAY_SETTINGS");
		clickByNameScrolled("PLAY_TAB_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:PLAY_SETTINGS");
		captureScreenshot("ja-dark-02-play-settings.png");
		clickByNameScrolled("PLAY_TAB_JUDGE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:PLAY_SETTINGS_JUDGE");
		captureScreenshot("ja-dark-02b-play-settings-judge.png");
		clickByNameScrolled("PLAY_TAB_SPEED");

		clickByName("SYSTEM_SETTINGS");
		clickByName("SYSTEM_TAB_DISPLAY");
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:SYSTEM_SETTINGS");
		captureScreenshot("ja-dark-09-system-settings.png");

		clickByName("MENU_BACK");
		verifyZeroClippedSidebarNavButtons("JA_DARK:ROOT");
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:ROOT");
		captureScreenshot("ja-dark-01-root-dashboard.png");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("JA_DARK:ROOT_QUICKSPEED");
		captureScreenshot("ja-dark-01b-overview-quickspeed.png");
		clickByNameScrolled("ROOT_QUICK_SPEED_DONE");

		// 4) ZH Light (Day E) & ZH Dark (Dusk F) full module verification + 1280x720 captures!
		captureZhLightAndDarkShowcase(main, state, stageModel, rt, prevLightRandom);

		// 5) HotkeyMenuOverlay: EN zero-CJK check + ZH Light (Day E) & ZH Dark (Dusk F) captures!
		controller.setMenuLanguage("EN");
		overlay.draw();
		HotkeyMenuController hkCtrl = new HotkeyMenuController(main);
		HotkeyMenuOverlay hkOverlay = new HotkeyMenuOverlay(main, hkCtrl, overlay);
		try {
			hkOverlay.resize(targetWidth, targetHeight);
			set(main, MainController.class, "hotkeyMenuOpen", true);
			hkCtrl.setActiveTab(HotkeyMenuController.Tab.VISUAL);
			hkOverlay.draw();
			List<Actor> hkVisible = new ArrayList<>();
			addVisible(hkOverlay.stage().getRoot(), hkVisible);
			int checkedTuneLabels = 0;
			for (Actor a : hkVisible) {
				String txt = null;
				if (a instanceof Label l && l.getText() != null) {
					txt = l.getText().toString();
				} else if (a instanceof TextButton b && b.getText() != null) {
					txt = b.getText().toString();
				}
				if (txt != null && !txt.isEmpty()) {
					check(!containsCjkOrKana(txt),
							"HotkeyMenuOverlay EN visual tab must have 0 Chinese/CJK characters, got: " + txt);
					for (CoreVisualSettings.Tune tune : CoreVisualSettings.Tune.values()) {
						if (txt.equals(MenuI18n.t(MenuI18n.UiLanguage.EN, "hotkey.tune." + tune.name()))) {
							checkedTuneLabels++;
						}
					}
				}
			}
			check(checkedTuneLabels >= CoreVisualSettings.Tune.values().length,
					"HotkeyMenuOverlay EN visual tab must render all " + CoreVisualSettings.Tune.values().length
							+ " localized CoreVisualSettings.Tune labels (found " + checkedTuneLabels + ")");

			// Capture HotkeyMenuOverlay in ZH Light (Day E) & ZH Dark (Dusk F)
			controller.setMenuLanguage("ZH");
			controller.setLightMenuTheme(true);
			overlay.draw();
			hkOverlay.draw();
			captureStageScreenshot(hkOverlay.stage(), () -> {
				hkOverlay.resize(targetWidth, targetHeight);
				hkOverlay.draw();
			}, "zh-light-12-hotkey-floating.png");

			controller.setLightMenuTheme(false);
			overlay.draw();
			hkOverlay.draw();
			captureStageScreenshot(hkOverlay.stage(), () -> {
				hkOverlay.resize(targetWidth, targetHeight);
				hkOverlay.draw();
			}, "zh-dark-12-hotkey-floating.png");

			controller.setMenuLanguage("EN");
			overlay.draw();
		} finally {
			set(main, MainController.class, "hotkeyMenuOpen", false);
			hkOverlay.dispose();
		}
	}

	private void captureZhLightAndDarkShowcase(
			MainController main, InGameMenuState state, BMSModel stageModel,
			RandomTrainerMenuController rt, int prevRandomOpt) {
		controller.setMenuLanguage("ZH");
		// Start in ZH Light (Day E)
		if (!controller.isLightMenuTheme()) {
			clickByName("MENU_THEME_TOGGLE");
		}
		check(controller.isLightMenuTheme(), "ZH showcase starts in Light (Day E)");

		// 01 Overview + Quick Speed
		clickByName("NAV_ROOT");
		verifyZeroClippedSidebarNavButtons("ZH_LIGHT:ROOT");
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:ROOT");
		captureScreenshot("zh-light-01-overview.png");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:ROOT_QUICKSPEED");
		captureScreenshot("zh-light-01b-overview-quickspeed.png");
		clickByNameScrolled("ROOT_QUICK_SPEED_DONE");

		// 02 Play Settings (Page 1 Speed & Cover + Page 2 Judge & Controls)
		clickByName("PLAY_SETTINGS");
		clickByNameScrolled("PLAY_TAB_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:PLAY_SETTINGS");
		captureScreenshot("zh-light-02-play-settings.png");
		clickByNameScrolled("PLAY_TAB_JUDGE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:PLAY_SETTINGS_JUDGE");
		captureScreenshot("zh-light-02b-play-settings-judge.png");
		clickByNameScrolled("PLAY_TAB_SPEED");

		// 03 RT 7K 3617425
		clickByName("RANDOM_TRAINER");
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		check(rt.applyLaneDigits(0, "3617425"), "zh-light 7K 3617425");
		overlay.draw();
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:RT_7K_3617425");
		captureScreenshot("zh-light-03-rt-7k-3617425.png");

		// 04 RT 7K Lock + Group
		main.getPlayerConfig().setRandom(2);
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_LANE_1");
		clickByNameScrolled("RT_TB_GROUP");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:RT_7K_LOCK_GROUP");
		captureScreenshot("zh-light-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevRandomOpt);

		// 05 RT 14K DP
		stageModel.setMode(Mode.BEAT_14K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:RT_14K_DP");
		captureScreenshot("zh-light-05-rt-14k-dp.png");

		// 06 RT 24K Piano
		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:RT_24K_PIANO");
		captureScreenshot("zh-light-06-rt-24k-piano.png");

		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_RESET_ALL");

		// 07-10 System Settings (Display, Audio, Input, Performance)
		clickByName("SYSTEM_SETTINGS");
		clickByName("SYSTEM_TAB_DISPLAY");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:SYSTEM_DISPLAY");
		captureScreenshot("zh-light-07-system-display.png");

		clickByName("SYSTEM_TAB_AUDIO");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:SYSTEM_AUDIO");
		captureScreenshot("zh-light-08-system-audio.png");

		clickByName("SYSTEM_TAB_INPUT");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:SYSTEM_INPUT");
		captureScreenshot("zh-light-09-system-input.png");

		clickByName("SYSTEM_TAB_PERFORMANCE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:SYSTEM_PERF");
		captureScreenshot("zh-light-10-system-perf.png");

		// 13 Library, 14 Presets, 15 Player Profile, 16 Mods List, 17 Mods Detail
		clickByName("LIBRARY");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:LIBRARY");
		captureScreenshot("zh-light-13-library.png");

		clickByName("PRESETS");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:PRESETS");
		captureScreenshot("zh-light-14-presets.png");

		clickByName("PLAYER_PROFILE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:PLAYER_PROFILE");
		captureScreenshot("zh-light-15-player-profile.png");

		clickByName("MODS");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:MODS_LIST");
		captureScreenshot("zh-light-16-mods-list.png");

		clickByNameScrolled("MOD_OPEN_stage.demo");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:MODS_DETAIL");
		captureScreenshot("zh-light-17-mods-detail.png");

		// 11 Skin Drawer + Dropdown Popover + Collapsed Handle (ZH Light Paper Ink C)
		clickByName("NAV_ROOT");
		verifyZeroCyanFramebuffer("ZH_LIGHT:ROOT");
		clickByName("SKIN_SETTINGS");
		check(state.isDraggablePanelActive(), "zh-light skin drawer active");
		checkNoClippedButtonsOrMissingGlyphs("ZH_LIGHT:SKIN_FLOATING");
		verifyZeroCyanFramebuffer("ZH_LIGHT:SKIN_DRAWER_EXPANDED");
		captureScreenshot("zh-light-11-skin-floating.png");
		if (findVisibleByName("SKIN_OPT_DROPDOWN_0") != null) {
			clickByName("SKIN_OPT_DROPDOWN_0");
			overlay.draw();
			check(overlay.skinSettingsPanel().isDropdownOpen() && findVisibleByName("SKIN_DROPDOWN_POPOVER") != null,
					"7I ZH Light option dropdown opened");
			captureScreenshot("zh-light-11b-skin-dropdown.png");
			overlay.consumeTransientEscape();
		} else if (findVisibleByName("SKIN_SELECT_DROPDOWN") != null) {
			clickByName("SKIN_SELECT_DROPDOWN");
			overlay.draw();
			captureScreenshot("zh-light-11b-skin-dropdown.png");
			overlay.consumeTransientEscape();
		}
		overlay.skinSettingsPanel().collapseDrawer();
		overlay.skinSettingsPanel().actDrawer(0.30f);
		overlay.draw();
		verifyZeroCyanFramebuffer("ZH_LIGHT:SKIN_DRAWER_COLLAPSED");
		captureScreenshot("zh-light-11c-skin-drawer-collapsed.png");
		overlay.skinSettingsPanel().expandDrawer();
		overlay.skinSettingsPanel().actDrawer(0.30f);
		overlay.draw();
		clickByName("SKIN_BACK");

		// Switch to ZH Dark (Dusk F)
		clickByName("MENU_THEME_TOGGLE");
		check(!controller.isLightMenuTheme(), "switched to ZH Dark (Dusk F)");

		// 01 Overview + Quick Speed (Dark)
		verifyZeroClippedSidebarNavButtons("ZH_DARK:ROOT");
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:ROOT");
		captureScreenshot("zh-dark-01-overview.png");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:ROOT_QUICKSPEED");
		captureScreenshot("zh-dark-01b-overview-quickspeed.png");
		clickByNameScrolled("ROOT_QUICK_SPEED_DONE");

		// 02 Play Settings (Dark: Page 1 Speed & Cover + Page 2 Judge & Controls)
		clickByName("PLAY_SETTINGS");
		clickByNameScrolled("PLAY_TAB_SPEED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:PLAY_SETTINGS");
		captureScreenshot("zh-dark-02-play-settings.png");
		clickByNameScrolled("PLAY_TAB_JUDGE");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:PLAY_SETTINGS_JUDGE");
		captureScreenshot("zh-dark-02b-play-settings-judge.png");
		clickByNameScrolled("PLAY_TAB_SPEED");

		// 03 RT 7K 3617425 (Dark)
		clickByName("RANDOM_TRAINER");
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		check(rt.applyLaneDigits(0, "3617425"), "zh-dark 7K 3617425");
		overlay.draw();
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:RT_7K_3617425");
		captureScreenshot("zh-dark-03-rt-7k-3617425.png");

		// 04 RT 7K Lock + Group (Dark)
		main.getPlayerConfig().setRandom(2);
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_LANE_1");
		clickByNameScrolled("RT_TB_GROUP");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:RT_7K_LOCK_GROUP");
		captureScreenshot("zh-dark-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevRandomOpt);

		// 05 RT 14K DP (Dark)
		stageModel.setMode(Mode.BEAT_14K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:RT_14K_DP");
		captureScreenshot("zh-dark-05-rt-14k-dp.png");

		// 06 RT 24K Piano (Dark)
		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:RT_24K_PIANO");
		captureScreenshot("zh-dark-06-rt-24k-piano.png");

		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_TAB_TRAINING");
		clickByNameScrolled("RT_RESET_ALL");

		// 07 System Display (Dark)
		clickByName("SYSTEM_SETTINGS");
		clickByName("SYSTEM_TAB_DISPLAY");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:SYSTEM_DISPLAY");
		captureScreenshot("zh-dark-07-system-display.png");

		// 11 Skin Drawer Expanded & Collapsed (ZH Dark Monochrome A)
		clickByName("NAV_ROOT");
		verifyZeroCyanFramebuffer("ZH_DARK:ROOT");
		clickByName("SKIN_SETTINGS");
		check(state.isDraggablePanelActive(), "zh-dark skin drawer active");
		checkNoClippedButtonsOrMissingGlyphs("ZH_DARK:SKIN_FLOATING");
		verifyZeroCyanFramebuffer("ZH_DARK:SKIN_DRAWER_EXPANDED");
		captureScreenshot("zh-dark-11-skin-floating.png");
		overlay.skinSettingsPanel().collapseDrawer();
		overlay.skinSettingsPanel().actDrawer(0.30f);
		overlay.draw();
		verifyZeroCyanFramebuffer("ZH_DARK:SKIN_DRAWER_COLLAPSED");
		captureScreenshot("zh-dark-11b-skin-drawer-collapsed.png");
		overlay.skinSettingsPanel().expandDrawer();
		overlay.skinSettingsPanel().actDrawer(0.30f);
		overlay.draw();
		clickByName("SKIN_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT, "returned to ROOT after ZH Dark showcase");
	}

	private TextureRegion drawerPinRegion() {
		var button = (TextButton) findVisibleByName("SKIN_DRAWER_PIN");
		var image = (com.badlogic.gdx.scenes.scene2d.ui.Image) button.getChildren().first();
		return ((com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable) image.getDrawable()).getRegion();
	}

	private void verifyZeroClippedSidebarNavButtons(String ctx) {
		String[] navNames = {
				"NAV_ROOT", "PLAY_SETTINGS", "RANDOM_TRAINER", "SKIN_SETTINGS",
				"HOTKEY_SETTINGS", "PRESETS", "SYSTEM_SETTINGS", "PLAYER_PROFILE", "LIBRARY", "MODS"
		};
		int checked = 0;
		for (String name : navNames) {
			Actor a = findVisibleByName(name);
			if (!(a instanceof TextButton btn)) {
				continue;
			}
			checked++;
			float left = btn.localToStageCoordinates(new Vector2(0f, 0f)).x;
			float right = btn.localToStageCoordinates(new Vector2(btn.getWidth(), 0f)).x;
			check(left >= -1f && right <= stage.getWidth() + 1f,
					ctx + " clipped sidebar button " + name + " [" + left + ", " + right + "] stageW=" + stage.getWidth());
			Label lbl = btn.getLabel();
			if (lbl != null) {
				float prefW = lbl.getPrefWidth();
				float actualW = lbl.getWidth();
				check(prefW <= actualW + 0.5f,
						ctx + " sidebar nav '" + name + "' label '" + lbl.getText()
								+ "' clipped: prefWidth=" + prefW + " > width=" + actualW);
			}
		}
		check(checked >= 5, ctx + ": expected at least 5 visible sidebar nav buttons, found " + checked);
	}

	private void verifyToolboxModeButtons(String langCtx, String[][] expected) {
		for (String[] tbBtn : expected) {
			Actor a = findVisibleByName(tbBtn[0]);
			check(a instanceof TextButton, langCtx + " missing toolbox button " + tbBtn[0]);
			TextButton b = (TextButton) a;
			check(b.getText().toString().trim().equals(tbBtn[1]),
					langCtx + " " + tbBtn[0] + " expected '" + tbBtn[1] + "' got '" + b.getText() + "'");
			checkFontGlyphs(b.getLabel().getStyle().font, tbBtn[1], langCtx + " toolbox " + tbBtn[0]);
			Label lbl = b.getLabel();
			float minBreathing = targetWidth >= 760 ? 10f : 0f;
			check(b.getWidth() >= lbl.getPrefWidth() + minBreathing - 0.5f,
					langCtx + " toolbox button " + tbBtn[0] + " ('" + tbBtn[1] + "') lacks horizontal breathing room: prefW="
							+ lbl.getPrefWidth() + ", btnW=" + b.getWidth() + ", minBreathing=" + minBreathing);
		}
	}

	private static com.badlogic.gdx.scenes.scene2d.ui.Table findAncestorTableWithBackground(
			Actor actor, com.badlogic.gdx.scenes.scene2d.utils.Drawable targetBg) {
		for (Actor p = actor; p != null; p = p.getParent()) {
			if (p instanceof com.badlogic.gdx.scenes.scene2d.ui.Table t && t.getBackground() == targetBg) {
				return t;
			}
		}
		return null;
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

	private void settleActiveKeyDeck() {
		MenuWidgets.KeyDeckWidget deck = overlay.activeKeyDeck();
		if (deck == null) return;
		for (int i = 0; i < 60 && deck.isAnimating(); i++) {
			deck.stepAnimation(0.016f);
		}
		overlay.draw();
	}

	private void verifyKeyDeckVisualOrderMatches(String ctx, int[] expectedLanes) {
		MenuWidgets.KeyDeckWidget deck = overlay.activeKeyDeck();
		check(deck != null && deck.getPadCount() == expectedLanes.length,
				ctx + ": activeKeyDeck padCount mismatch");
		float prevX = Float.NEGATIVE_INFINITY;
		for (int slot = 0; slot < expectedLanes.length; slot++) {
			int keyId = expectedLanes[slot];
			Actor pad = deck.getPad(slot);
			float visX = deck.getKeyVisualX(keyId);
			float slotX = pad.getX();
			check(Math.abs(visX - slotX) <= 1.5f,
					ctx + " (#588/#805): slot " + slot + " keyId " + keyId
							+ " visualX=" + visX + " diverged from slotX=" + slotX + " (stacked at x=0?)");
			check(visX > prevX + 10f,
					ctx + " (#588/#805): slot " + slot + " overlaps previous key (visX=" + visX + ", prevX=" + prevX + ")");
			prevX = visX;
		}
	}

	private Label findVisibleLabelContaining(String needle) {
		for (Actor a : visible()) {
			if (a instanceof Label l && l.getText() != null && l.getText().toString().contains(needle)) {
				return l;
			}
		}
		return null;
	}

	private static void registerStageDemoMod(ModMenuRegistry registry) {
		final Map<String, Object> vals = new LinkedHashMap<>();
		vals.put("overlay", Boolean.TRUE);
		vals.put("opacity", 0.85d);
		vals.put("preset", "clean");
		final Map<String, ModMenuRegistry.StatusValue> stats = new LinkedHashMap<>();
		stats.put("state", new ModMenuRegistry.StatusValue("Ready", ModMenuRegistry.StatusTone.ACCENT));
		final AtomicInteger rev = new AtomicInteger(1);
		ModMenuRegistry.ModBackend backend = new ModMenuRegistry.ModBackend() {
			@Override public ModMenuRegistry.ModStateSnapshot readState() {
				return new ModMenuRegistry.ModStateSnapshot("r" + rev.get(), vals, stats, null);
			}
			@Override public ModMenuRegistry.ModActionResult applyValue(String k, Object v, String r) {
				vals.put(k, v);
				return new ModMenuRegistry.ModActionResult(true, "r" + rev.incrementAndGet(), vals, stats, "ok");
			}
			@Override public ModMenuRegistry.ModActionResult triggerAction(String k, String r) {
				return new ModMenuRegistry.ModActionResult(true, "r" + rev.incrementAndGet(), vals, stats, "ok");
			}
		};
		List<ModMenuRegistry.ModItem> items = List.of(
				new ModMenuRegistry.ModItem("overlay", ModMenuRegistry.ItemType.TOGGLE, "Enable HUD", "", 0, 1, 1, "", List.of(), false, false, "IMMEDIATE"),
				new ModMenuRegistry.ModItem("opacity", ModMenuRegistry.ItemType.SLIDER, "Opacity", "", 0.0, 1.0, 0.05, "", List.of(), false, false, "IMMEDIATE"),
				new ModMenuRegistry.ModItem("preset", ModMenuRegistry.ItemType.SELECT, "Layout", "", 0, 0, 0, "",
						List.of(new ModMenuRegistry.SelectOption("clean", "Clean"), new ModMenuRegistry.SelectOption("full", "Full")),
						false, false, "NEXT_PLAY"),
				new ModMenuRegistry.ModItem("state", ModMenuRegistry.ItemType.STATUS, "Status", "", 0, 0, 0, "", List.of(), true, false, ""),
				new ModMenuRegistry.ModItem("reload", ModMenuRegistry.ItemType.ACTION, "Reload Config", "", 0, 0, 0, "", List.of(), false, false, "IMMEDIATE"));
		registry.register(new ModMenuRegistry.RegisteredMod(
				"stage.demo", "Demo HUD Mod", "1.2.0", "Standalone panel",
				List.of(new ModMenuRegistry.ModGroup("g1", "Core Settings", items)), backend, null));
	}

	private void checkRootQuickSpeedAndJudgeShortcut(MainController main, InGameMenuState state) {
		SettingsResolver resolver = main.createSettingsResolver();
		Mode mode = controller.getActiveMode();
		String skinPath = "skin/menu-test.json";
		int origDuration = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);

		check(controller.getCurrentView() == InGameMenuController.View.ROOT && !controller.isRootQuickSpeedOpen(),
				"7G starts on View.ROOT with Quick Speed closed");
		clickByNameScrolled("ROOT_BTN_QUICK_SPEED");
		check(controller.isRootQuickSpeedOpen() && findVisibleByName("ROOT_QUICK_SPEED_CARD") != null,
				"7G ROOT_BTN_QUICK_SPEED opens ROOT_QUICK_SPEED_CARD");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_DARK:ROOT_QUICKSPEED");
		captureScreenshot("en-dark-01b-overview-quickspeed.png");

		typeIntoNumericInput("ROOT_QS_INPUT_DURATION", "290", true, state);
		int durAfter = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(durAfter == 484, "7G ROOT_QS_INPUT_DURATION GN 290 expected 484ms, got " + durAfter);
		controller.setSettingValue(PlaySettingKey.DURATION, origDuration);
		overlay.draw();

		// T835 #1000: defaultSaveTarget=SESSION + explicitEditTarget=GLOBAL (shadowed by MODE) ->
		// ROOT_QS_TITLE shows GLOBAL (never SESSION!), ROOT_QS_TARGET_DURATION shows GLOBAL, ROOT_QS_SHADOW_DURATION visible!
		SettingTier origDefaultSave = controller.getDefaultSaveTarget();
		SettingTier origExplicitEdit = controller.getExplicitEditTarget();
		try {
			controller.setExplicitEditTarget(SettingTier.MODE);
			controller.setSettingValue(PlaySettingKey.DURATION, 467);
			controller.setDefaultSaveTarget(SettingTier.SESSION);
			controller.setExplicitEditTarget(SettingTier.GLOBAL);
			overlay.draw();

			Actor qsTitleActor = findVisibleByName("ROOT_QS_TITLE");
			check(qsTitleActor instanceof Label, "#1000 ROOT_QS_TITLE must be visible Label");
			String qsTitleText = ((Label) qsTitleActor).getText().toString();
			String expectedGlobal = InGameMenuController.formatExplicitEditTarget(SettingTier.GLOBAL);
			String sessionLabel = InGameMenuController.formatDefaultSaveTarget(SettingTier.SESSION);
			check(qsTitleText.contains(expectedGlobal) && !qsTitleText.contains(sessionLabel),
					"#1000 ROOT_QS_TITLE must show explicit GLOBAL ('" + expectedGlobal
							+ "') and NOT SESSION ('" + sessionLabel + "'), got: '" + qsTitleText + "'");

			Actor qsTargetDur = findVisibleByName("ROOT_QS_TARGET_DURATION");
			check(qsTargetDur instanceof Label, "#1000 ROOT_QS_TARGET_DURATION must be visible Label");
			String targetText = ((Label) qsTargetDur).getText().toString();
			check(targetText.contains(MenuI18n.t("ui.play.pill.global")),
					"#1000 ROOT_QS_TARGET_DURATION must reflect Global write target, got: '" + targetText + "'");

			Actor qsShadowDur = findVisibleByName("ROOT_QS_SHADOW_DURATION");
			check(qsShadowDur instanceof Label && !((Label) qsShadowDur).getText().toString().isBlank(),
					"#1000 ROOT_QS_SHADOW_DURATION must be visible when MODE shadows explicit GLOBAL");
			checkNoClippedButtonsOrMissingGlyphs("EN_DARK:ROOT_QUICKSPEED_GLOBAL_SHADOW");
		} finally {
			controller.setExplicitEditTarget(SettingTier.MODE);
			controller.setSettingValue(PlaySettingKey.DURATION, origDuration);
			controller.setDefaultSaveTarget(origDefaultSave);
			controller.setExplicitEditTarget(origExplicitEdit);
			overlay.draw();
		}

		// handleBackAction() closes Quick Speed while keeping View.ROOT open!
		InGameMenuState.EscLayerResult backRes = controller.handleBackAction();
		overlay.draw();
		check(backRes == InGameMenuState.EscLayerResult.NONE
				&& !controller.isRootQuickSpeedOpen()
				&& state.isOpen()
				&& controller.getCurrentView() == InGameMenuController.View.ROOT,
				"7G handleBackAction() closes Quick Speed drawer while keeping View.ROOT open");

		// ROOT_BTN_JUDGE_TIMING jumps straight to PLAY_SETTINGS Page 2 (JUDGE_AND_CONTROLS)
		clickByNameScrolled("ROOT_BTN_JUDGE_TIMING");
		check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS
				&& controller.getPlaySettingsPage() == InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS
				&& controller.getFocusedIndex() >= 14,
				"7G ROOT_BTN_JUDGE_TIMING opens PLAY_SETTINGS on JUDGE_AND_CONTROLS (focused="
						+ controller.getFocusedIndex() + ")");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("EN_DARK:PLAY_SETTINGS_JUDGE");
		captureScreenshot("en-dark-02b-play-settings-judge.png");

		// Return to ROOT cleanly so subsequent PLAY_SETTINGS entry starts from Page 1
		clickByName("MENU_BACK");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"7G MENU_BACK returns from JUDGE_AND_CONTROLS to ROOT");
	}

	private void verifyPlaySettingsFirstScreenPageFlip(String ctx) {
		ScrollPane sp = (ScrollPane) stage.getScrollFocus();
		check(sp != null, ctx + " ScrollPane missing");
		sp.validate();
		check(sp.getScrollY() <= 0.5f, ctx + " expected scrollY == 0, got " + sp.getScrollY());
		Actor band = findVisibleByName("PLAY_PAGE_BAND");
		Actor flip = findVisibleByName("PLAY_PAGE_FLIP");
		check(band != null && flip != null, ctx + " PLAY_PAGE_BAND and PLAY_PAGE_FLIP must be visible");
		Vector2 spBot = sp.localToStageCoordinates(new Vector2(0f, 0f));
		Vector2 spTop = sp.localToStageCoordinates(new Vector2(0f, sp.getHeight()));
		for (Actor a : new Actor[] { band, flip }) {
			Vector2 aBot = a.localToStageCoordinates(new Vector2(0f, 0f));
			Vector2 aTop = a.localToStageCoordinates(new Vector2(0f, a.getHeight()));
			check(aBot.y >= spBot.y - 1f && aTop.y <= spTop.y + 1f,
					ctx + " #998 " + a.getName() + " must fit in first screen at scrollY=0 (actor=["
							+ aBot.y + ", " + aTop.y + "], scrollPane=[" + spBot.y + ", " + spTop.y
							+ "], maxY=" + sp.getMaxY() + ")");
		}
	}

	private void checkPlayHispeedSliderDrag(MainController main) {
		SettingsResolver resolver = main.createSettingsResolver();
		float before = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, controller.getActiveMode(), "skin/menu-test.json");
		Actor trackBefore = scrollIntoView("PLAY_SLIDER_HISPEED");
		dragSliderTrack(trackBefore, 0.20f, 0.55f, 0.85f);
		float after = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, controller.getActiveMode(), "skin/menu-test.json");
		check(Math.abs(after - before) > 0.01f,
				"PLAY_SLIDER_HISPEED drag updated HISPEED (before=" + before + ", after=" + after + ")");
		check(findVisibleByName("PLAY_SLIDER_HISPEED") == trackBefore,
				"PLAY_SLIDER_HISPEED actor instance survived drag without rebuild");
		// Reset scroll to top so subsequent DOWN nav test starts cleanly from row 0
		scrollToTop();
	}

	private void checkPlaySettingsNumericInputAndFineSteps(MainController main, InGameMenuState state) {
		SettingsResolver resolver = main.createSettingsResolver();
		Mode mode = controller.getActiveMode();
		String skinPath = "skin/menu-test.json";
		float origHispeed = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, mode, skinPath);
		int origDuration = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		float origLanecover = (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, mode, skinPath);
		int origJudgeTiming = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, mode, skinPath);

		// 1) PLAY_INPUT_HISPEED -> "2.06" + ENTER
		typeIntoNumericInput("PLAY_INPUT_HISPEED", "2.06", true, state);
		float hs = (Float) resolver.effectiveValue(PlaySettingKey.HISPEED, mode, skinPath);
		check(Math.abs(hs - 2.06f) < 0.001f, "7F.3 PLAY_INPUT_HISPEED expected 2.06, got " + hs);

		// 2) Phase 7F.6: PLAY_INPUT_DURATION displays & accepts pure unitless Green Number (no "ms"!)
		MenuWidgets.NumericInput durInput = (MenuWidgets.NumericInput) scrollIntoView("PLAY_INPUT_DURATION");
		String durDisplay = durInput.getFormattedText();
		check(durDisplay != null && !durDisplay.contains("ms") && durDisplay.trim().matches("\\d+"),
				"7F.6 PLAY_INPUT_DURATION must show pure unitless Green Number (no ms), got '" + durDisplay + "'");

		typeIntoNumericInput("PLAY_INPUT_DURATION", "280", true, state);
		int dur = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(dur == 467, "7F.6 PLAY_INPUT_DURATION GN 280 expected 467ms, got " + dur);

		typeIntoNumericInput("PLAY_INPUT_DURATION", "290", true, state);
		dur = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(dur == 484, "7F.6 PLAY_INPUT_DURATION GN 290 expected 484ms, got " + dur);

		typeIntoNumericInput("PLAY_INPUT_DURATION", "1500", true, state);
		dur = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(dur == 2500, "7F.6 PLAY_INPUT_DURATION GN 1500 expected 2500ms, got " + dur);

		clickByNameScrolled("PLAY_MINUS_DURATION");
		dur = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(dur == 2499, "7F.6 PLAY_MINUS_DURATION fine -1 GN (1499) expected 2499ms, got " + dur);

		typeIntoNumericInput("PLAY_INPUT_DURATION", "123", false, state);
		dur = (Integer) resolver.effectiveValue(PlaySettingKey.DURATION, mode, skinPath);
		check(dur == 2499 && state.isOpen() && controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS,
				"7F.6 PLAY_INPUT_DURATION ESC cancel must keep 2499ms and leave menu open (dur=" + dur + ")");

		// 3) PLAY_INPUT_LANECOVER -> "30.5" + ENTER -> 0.305f
		typeIntoNumericInput("PLAY_INPUT_LANECOVER", "30.5", true, state);
		float lc = (Float) resolver.effectiveValue(PlaySettingKey.LANECOVER, mode, skinPath);
		check(Math.abs(lc - 0.305f) < 0.0005f, "7F.3 PLAY_INPUT_LANECOVER expected 0.305, got " + lc);

		// 3B) T835 #998: Inline Source Popover (PLAY_SOURCE_HISPEED -> PLAY_SOURCE_POPOVER -> PLAY_ROW_CLOSE)
		clickByNameScrolled("PLAY_SOURCE_HISPEED");
		check(controller.getSourcePopoverKey() == PlaySettingKey.HISPEED
				&& findVisibleByName("PLAY_SOURCE_POPOVER") != null
				&& findVisibleByName("PLAY_ROW_FOLLOW") != null
				&& findVisibleByName("PLAY_ROW_DEFAULT") != null
				&& findVisibleByName("PLAY_ROW_CLOSE") != null,
				"#998 clicking PLAY_SOURCE_HISPEED opens PLAY_SOURCE_POPOVER with FOLLOW/DEFAULT/CLOSE");
		checkNoClippedButtonsOrMissingGlyphs("PLAY_SETTINGS:SOURCE_POPOVER");
		clickByNameScrolled("PLAY_ROW_CLOSE");
		check(controller.getSourcePopoverKey() == null
				&& findVisibleByName("PLAY_SOURCE_POPOVER") == null
				&& controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS,
				"#998 clicking PLAY_ROW_CLOSE dismisses PLAY_SOURCE_POPOVER cleanly while staying on PLAY_SETTINGS");

		// 4) Phase 7G: Switch to Page 2 (PLAY_TAB_JUDGE) -> verify page, focusedIndex >= 14, PLAY_JUDGE_SUMMARY_CARD -> edit JUDGETIMING -> flip back via PLAY_PAGE_FLIP
		clickByNameScrolled("PLAY_TAB_JUDGE");
		check(controller.getPlaySettingsPage() == InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS
				&& controller.getFocusedIndex() >= 14,
				"7G PLAY_TAB_JUDGE switches to JUDGE_AND_CONTROLS with focusedIndex >= 14 (got "
						+ controller.getFocusedIndex() + ")");
		check(findVisibleByName("PLAY_JUDGE_SUMMARY_CARD") != null,
				"7G PLAY_JUDGE_SUMMARY_CARD must be visible on Page 2");
		checkNoClippedButtonsOrMissingGlyphs("PLAY_SETTINGS:PAGE_JUDGE");

		typeIntoNumericInput("PLAY_INPUT_JUDGETIMING", "-12", true, state);
		int jt = (Integer) resolver.effectiveValue(PlaySettingKey.JUDGETIMING, mode, skinPath);
		check(jt == -12, "7F.3 PLAY_INPUT_JUDGETIMING expected -12, got " + jt);
		final int oldTap = controller.getEscShortPressDuration();
		final int oldHold = controller.getEscAbortPressDuration();
		final int oldCombo = main.getPlayerConfig().getExitPressDuration();
		typeIntoNumericInput("PLAY_INPUT_ESC_ABORT_PRESS_DURATION", "800", true, state);
		typeIntoNumericInput("PLAY_INPUT_ESC_SHORT_PRESS_DURATION", "250", true, state);
		typeIntoNumericInput("PLAY_INPUT_EXIT_PRESS_DURATION", "2500", true, state);
		check(controller.getEscShortPressDuration() == 250 && controller.getEscAbortPressDuration() == 800
						&& main.getPlayerConfig().getExitPressDuration() == 2500, "three exit timings are independent");
		typeIntoNumericInput("PLAY_INPUT_ESC_ABORT_PRESS_DURATION", "200", true, state);
		check(controller.getEscShortPressDuration() == 150 && controller.getEscAbortPressDuration() == 200
						&& main.getPlayerConfig().getExitPressDuration() == 2500, "short ceiling follows long threshold");
		controller.setSettingValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, oldHold);
		controller.setSettingValue(PlaySettingKey.ESC_SHORT_PRESS_DURATION, oldTap);
		controller.setSettingValue(PlaySettingKey.EXIT_PRESS_DURATION, oldCombo);
		overlay.draw();

		clickByNameScrolled("PLAY_PAGE_FLIP");
		final int expectedPlaySettingRows = PlaySettingKey.values().length;
		check(controller.getPlaySettingsPage() == InGameMenuController.PlaySettingsPage.SPEED_AND_COVER
				&& controller.getFocusedIndex() < 14
				&& controller.getSettingRows().size() == expectedPlaySettingRows,
				"7G PLAY_PAGE_FLIP returns to SPEED_AND_COVER with focusedIndex < 14 and total rows == "
						+ expectedPlaySettingRows);

		// Restore original play settings cleanly for deterministic subsequent assertions/screenshots
		controller.setSettingValue(PlaySettingKey.HISPEED, origHispeed);
		controller.setSettingValue(PlaySettingKey.DURATION, origDuration);
		controller.setSettingValue(PlaySettingKey.LANECOVER, origLanecover);
		controller.setSettingValue(PlaySettingKey.JUDGETIMING, origJudgeTiming);
		overlay.draw();
		check(!MenuWidgets.isAnyNumericEditing() && !state.isTextInputActive(),
				"7F.3 no active numeric edit or textInputActive after PLAY_SETTINGS edits");
		scrollToTop();
	}

	private void typeIntoNumericInput(String actorName, String text, boolean commit, InGameMenuState state) {
		Actor input = scrollIntoView(actorName);
		check(input instanceof MenuWidgets.NumericInput,
				"Expected MenuWidgets.NumericInput for " + actorName + ", got " + input);
		Vector2 at = input.localToScreenCoordinates(new Vector2(input.getWidth() / 2f, input.getHeight() / 2f));
		check(stage.touchDown((int) at.x, (int) at.y, 0, 0), "down " + actorName);
		stage.touchUp((int) at.x, (int) at.y, 0, 0);
		overlay.draw();
		check(MenuWidgets.isAnyNumericEditing() && state.isTextInputActive(),
				actorName + " must enter edit mode and set state.isTextInputActive()");
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			int keycode;
			if (ch >= '0' && ch <= '9') {
				keycode = com.badlogic.gdx.Input.Keys.NUM_0 + (ch - '0');
			} else if (ch == '.') {
				keycode = com.badlogic.gdx.Input.Keys.PERIOD;
			} else if (ch == '-') {
				keycode = com.badlogic.gdx.Input.Keys.MINUS;
			} else {
				throw new IllegalArgumentException("Unsupported numeric char: " + ch);
			}
			stage.keyDown(keycode);
			stage.keyTyped(ch);
			stage.keyUp(keycode);
		}
		int endKey = commit ? com.badlogic.gdx.Input.Keys.ENTER : com.badlogic.gdx.Input.Keys.ESCAPE;
		stage.keyDown(endKey);
		stage.keyUp(endKey);
		overlay.draw();
		check(!MenuWidgets.isAnyNumericEditing() && !state.isTextInputActive(),
				actorName + " must exit edit mode and clear state.isTextInputActive()");
	}

	private void dragSliderTrack(Actor track, float startFrac, float midFrac, float endFrac) {
		float cy = track.getHeight() / 2f;
		Vector2 p0 = track.localToScreenCoordinates(new Vector2(track.getWidth() * startFrac, cy));
		Vector2 p1 = track.localToScreenCoordinates(new Vector2(track.getWidth() * midFrac, cy));
		Vector2 p2 = track.localToScreenCoordinates(new Vector2(track.getWidth() * endFrac, cy));
		check(stage.touchDown((int) p0.x, (int) p0.y, 0, 0), "slider touchDown " + track.getName());
		overlay.draw();
		stage.touchDragged((int) p1.x, (int) p1.y, 0);
		overlay.draw();
		stage.touchDragged((int) p2.x, (int) p2.y, 0);
		overlay.draw();
		stage.touchUp((int) p2.x, (int) p2.y, 0, 0);
		overlay.draw();
	}

	private ScrollPane findEnclosingScrollPane(Actor target) {
		for (Actor p = target.getParent(); p != null; p = p.getParent()) {
			if (p instanceof ScrollPane sp) {
				return sp;
			}
		}
		return null;
	}

	private Actor scrollIntoView(String name) {
		Actor target = findVisibleByName(name);
		check(target != null, "Missing visible actor named " + name);
		ScrollPane enclosingScroll = findEnclosingScrollPane(target);
		if (enclosingScroll != null && enclosingScroll.getActor() != null) {
			enclosingScroll.validate();
			Vector2 inContent = target.localToAscendantCoordinates(enclosingScroll.getActor(), new Vector2(0f, 0f));
			enclosingScroll.scrollTo(inContent.x, inContent.y, target.getWidth(), target.getHeight(), true, true);
			enclosingScroll.updateVisualScroll();
			enclosingScroll.layout();
			stage.act(0f);
		}
		return target;
	}

	private void scrollToTop() {
		Actor sf = stage.getScrollFocus();
		if (sf instanceof ScrollPane sp) {
			sp.setScrollY(0f);
			sp.updateVisualScroll();
			sp.layout();
			stage.act(0f);
		}
	}

	private void captureStageScreenshot(Stage targetStage, Runnable prepareDraw, String filename) {
		if (screenshotDir == null) {
			return;
		}
		try {
			Files.createDirectories(screenshotDir);
			int backW = Gdx.graphics.getBackBufferWidth();
			int backH = Gdx.graphics.getBackBufferHeight();
			boolean useFbo = backW != targetWidth || backH != targetHeight;
			Pixmap raw;
			if (useFbo) {
				prepareDraw.run();
				FrameBuffer fbo = new FrameBuffer(Pixmap.Format.RGBA8888, targetWidth, targetHeight, false);
				try {
					fbo.begin();
					Gdx.gl.glViewport(0, 0, targetWidth, targetHeight);
					clearBackdropForTheme();
					targetStage.getViewport().apply();
					targetStage.act(0f);
					targetStage.draw();
					raw = Pixmap.createFromFrameBuffer(0, 0, targetWidth, targetHeight);
				} finally {
					fbo.end();
					fbo.dispose();
					Gdx.gl.glViewport(0, 0, backW, backH);
					overlay.resize(backW, backH);
					overlay.draw();
				}
			} else {
				clearBackdropForTheme();
				prepareDraw.run();
				raw = Pixmap.createFromFrameBuffer(0, 0, targetWidth, targetHeight);
			}
			Pixmap flipped = new Pixmap(targetWidth, targetHeight, raw.getFormat());
			Path outFile = screenshotDir.resolve(filename);
			try {
				for (int y = 0; y < targetHeight; y++) {
					flipped.drawPixmap(raw, 0, y, 0, targetHeight - 1 - y, targetWidth, 1);
				}
				PixmapIO.writePNG(new FileHandle(outFile.toFile()), flipped);
			} finally {
				raw.dispose();
				flipped.dispose();
			}
			assertPngIhdrDimensions(outFile, targetWidth, targetHeight);
		} catch (Exception e) {
			throw new AssertionError("Failed to write stage screenshot " + filename, e);
		}
	}

	private void captureScreenshot(String filename) {
		if (screenshotDir == null) {
			return;
		}
		try {
			Files.createDirectories(screenshotDir);
			int backW = Gdx.graphics.getBackBufferWidth();
			int backH = Gdx.graphics.getBackBufferHeight();
			boolean useFbo = backW != targetWidth || backH != targetHeight;
			Pixmap raw;
			if (useFbo) {
				overlay.resize(targetWidth, targetHeight);
				invokeRebuildIfNeeded(overlay);
				FrameBuffer fbo = new FrameBuffer(Pixmap.Format.RGBA8888, targetWidth, targetHeight, false);
				try {
					fbo.begin();
					Gdx.gl.glViewport(0, 0, targetWidth, targetHeight);
					clearBackdropForTheme();
					stage.getViewport().apply();
					stage.act(0f);
					stage.draw();
					raw = Pixmap.createFromFrameBuffer(0, 0, targetWidth, targetHeight);
				} finally {
					fbo.end();
					fbo.dispose();
					Gdx.gl.glViewport(0, 0, backW, backH);
					overlay.resize(backW, backH);
					overlay.draw();
				}
			} else {
				overlay.resize(targetWidth, targetHeight);
				clearBackdropForTheme();
				overlay.draw();
				raw = Pixmap.createFromFrameBuffer(0, 0, targetWidth, targetHeight);
			}
			Pixmap flipped = new Pixmap(targetWidth, targetHeight, raw.getFormat());
			Path outFile = screenshotDir.resolve(filename);
			try {
				for (int y = 0; y < targetHeight; y++) {
					flipped.drawPixmap(raw, 0, y, 0, targetHeight - 1 - y, targetWidth, 1);
				}
				PixmapIO.writePNG(new FileHandle(outFile.toFile()), flipped);
			} finally {
				raw.dispose();
				flipped.dispose();
			}
			assertPngIhdrDimensions(outFile, targetWidth, targetHeight);
		} catch (Exception e) {
			throw new AssertionError("Failed to write screenshot " + filename, e);
		}
	}

	private void clearBackdropForTheme() {
		if (controller.isLightMenuTheme()) {
			Gdx.gl.glClearColor(0.88f, 0.91f, 0.95f, 1f);
		} else {
			Gdx.gl.glClearColor(0.04f, 0.06f, 0.10f, 1f);
		}
		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
	}

	private static void invokeRebuildIfNeeded(InGameMenuOverlay ov) throws Exception {
		Method m = InGameMenuOverlay.class.getDeclaredMethod("rebuildIfNeeded", boolean.class);
		m.setAccessible(true);
		m.invoke(ov, false);
	}

	private static void assertPngIhdrDimensions(Path pngPath, int expectedW, int expectedH) throws IOException {
		byte[] bytes = Files.readAllBytes(pngPath);
		check(bytes.length >= 24, "PNG too small: " + pngPath);
		// PNG magic (8 bytes) + IHDR length (4 bytes) + "IHDR" (4 bytes) -> width @ 16..19, height @ 20..23
		check(bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
				&& bytes[12] == 'I' && bytes[13] == 'H' && bytes[14] == 'D' && bytes[15] == 'R',
				"Invalid PNG IHDR header: " + pngPath);
		int actualW = ByteBuffer.wrap(bytes, 16, 4).getInt();
		int actualH = ByteBuffer.wrap(bytes, 20, 4).getInt();
		check(actualW == expectedW && actualH == expectedH,
				"PNG IHDR mismatch for " + pngPath.getFileName() + ": expected=" + expectedW + "x" + expectedH
						+ ", actual=" + actualW + "x" + actualH);
	}

	private Actor findVisibleByName(String name) {
		return visible().stream().filter(a -> name.equals(a.getName())).findFirst().orElse(null);
	}

	private void clickByNameScrolled(String name) {
		Actor target = findVisibleByName(name);
		check(target != null, "Missing visible actor named " + name);
		ScrollPane enclosingScroll = null;
		for (Actor p = target.getParent(); p != null; p = p.getParent()) {
			if (p instanceof ScrollPane sp) {
				enclosingScroll = sp;
				break;
			}
		}
		if (enclosingScroll != null && enclosingScroll.getActor() != null) {
			enclosingScroll.validate();
			Vector2 inContent = target.localToAscendantCoordinates(enclosingScroll.getActor(), new Vector2(0f, 0f));
			enclosingScroll.scrollTo(inContent.x, inContent.y, target.getWidth(), target.getHeight(), true, true);
			enclosingScroll.updateVisualScroll();
			enclosingScroll.layout();
			stage.act(0f);
		}
		Vector2 at = target.localToScreenCoordinates(new Vector2(target.getWidth() / 2f, target.getHeight() / 2f));
		check(stage.touchDown((int)at.x, (int)at.y, 0, 0), "down " + name);
		check(stage.touchUp((int)at.x, (int)at.y, 0, 0), "up " + name);
		overlay.draw();
	}

	private void checkNoClippedButtonsOrMissingGlyphs(String context) {
		for (Actor actor : visible()) {
			if (actor instanceof TextButton btn) {
				float left = btn.localToStageCoordinates(new Vector2(0, 0)).x;
				float right = btn.localToStageCoordinates(new Vector2(btn.getWidth(), 0)).x;
				check(left >= -1f && right <= stage.getWidth() + 1f,
						context + " clipped button '" + btn.getText() + "' [" + left + ", " + right
								+ "] stageWidth=" + stage.getWidth());
				checkFontGlyphs(btn.getLabel().getStyle().font, btn.getText(), context + " button");
			} else if (actor instanceof Label lbl) {
				checkFontGlyphs(lbl.getStyle().font, lbl.getText(), context + " label");
			}
		}
	}

	private static void checkFontGlyphs(BitmapFont font, CharSequence text, String context) {
		if (font == null || text == null || text.length() == 0) return;
		BitmapFont.BitmapFontData data = font.getData();
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			if (Character.isWhitespace(ch) || Character.isISOControl(ch)) continue;
			BitmapFont.Glyph glyph = data.getGlyph(ch);
			check(glyph != null && glyph != data.missingGlyph && glyph.id == ch,
					context + " missing glyph U+" + Integer.toHexString(ch) + " ('" + ch + "') in text: " + text);
		}
	}

	private void clickByName(String name) {
		Actor target = visible().stream()
				.filter(a -> name.equals(a.getName()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("Missing visible actor named " + name));
		Vector2 at = target.localToScreenCoordinates(new Vector2(target.getWidth() / 2f, target.getHeight() / 2f));
		check(stage.touchDown((int)at.x, (int)at.y, 0, 0), "down " + name);
		check(stage.touchUp((int)at.x, (int)at.y, 0, 0), "up " + name);
		overlay.draw();
	}

	private static void setSystemConfigPath(MainController main, Path path) throws Exception {
		Method m = MainController.class.getDeclaredMethod("setSystemConfigPathForTest", Path.class);
		m.setAccessible(true);
		m.invoke(main, path);
	}

	private static void deleteRecursively(Path root) throws IOException {
		if (root == null || !Files.exists(root)) return;
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	/** Inspect the actual framebuffer, including off-lane objects and both draw paths. */
	private void checkDarkLayers() throws Exception {
		var fx = new InGameMenuWave3ControlsAndVisualsTest.Wave3PlayFixture(BMSPlayerMode.PLAY, false);
		BMSPlayer player = fx.player;
		PlaySkin skin = new PlaySkin(fx.playSkin.header);
		skin.setLaneRegion(new Rectangle[]{new Rectangle(420, 90, 100, 500), new Rectangle(526, 90, 100, 500)});
		player.setSkin(skin);
		fx.laneRenderer.setEnableLift(true);
		fx.laneRenderer.setLiftRegion(.2f);
		Pixmap pixel = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
		pixel.setColor(Color.WHITE);
		pixel.fill();
		Texture texture = new Texture(pixel);
		pixel.dispose();
		TextureRegion sample = new TextureRegion(texture);
		SpriteBatch batch = new SpriteBatch();
		HotkeyMenuOverlay hints = new HotkeyMenuOverlay(fx.main, fx.main.getHotkeyMenuController(), overlay);
		try {
			int[][] boxes = {
				{420, 90, 206, 500, 80, 110, 140, 0},
				{420, 90, 206, 100, 245, 200, 110, SkinProperty.OFFSET_LIFT},
				{420, 190, 206, 14, 60, 130, 255, SkinProperty.OFFSET_LIFT},
				{450, 285, 42, 15, 255, 255, 255, SkinProperty.OFFSET_NOTES_1P}
			};
			for (int[] d : boxes) {
				var image = new SkinImage(new TextureRegion[]{sample}, 0, 0);
				image.setDestination(0, d[0], d[1], d[2], d[3], 0, 255, d[4], d[5], d[6], 0, 0, 0, 0, 0, 0, 0, 0, 0, d[7]);
				skin.add(image);
			}
			// Separate static decoration, secondary HUD, rhythm line, LIFT and SUDDEN+.
			var decoration = new SkinImage(new TextureRegion[]{sample}, 0, 0);
			decoration.setDestination(0, 760, 420, 100, 75, 0, 255, 225, 130, 70, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(decoration);
			var hud = new SkinSlider(new TextureRegion[]{sample}, 0, 0, 0, 0, state -> 0f);
			hud.setDestination(0, 760, 320, 100, 60, 0, 255, 65, 200, 165, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(hud);
			var beat = new SkinImage(new TextureRegion[]{sample}, SkinProperty.TIMER_RHYTHM, 0);
			beat.setDestination(0, 420, 268, 206, 8, 0, 255, 100, 120, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(beat);
			var badge = new SkinImage(new TextureRegion[]{sample}, SkinProperty.TIMER_RHYTHM, 0);
			badge.setDestination(0, 760, 260, 100, 30, 0, 255, 100, 120, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(badge);
			var lift = new SkinHidden(new TextureRegion[]{sample}, 0, 0);
			lift.setDestination(0, 420, 100, 55, 64, 0, 255, 225, 115, 22, 0, 0, 0, 0, 0, 0, 0, 0, 0, SkinProperty.OFFSET_LIFT);
			skin.add(lift);
			var top = new SkinSlider(new TextureRegion[]{sample}, 0, 0, 2, 0, SkinProperty.SLIDER_LANECOVER, false);
			top.setDestination(0, 420, 500, 206, 90, 0, 255, 26, 211, 195, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(top);
			fx.timer.setTimerOn(SkinProperty.TIMER_RHYTHM);
			skin.prepare(player);
			batch.getProjectionMatrix().setToOrtho2D(0, 0, 1280, 720);
			int[] expected = null;
			for (int level : new int[]{0, 1, 2, 0}) {
				fx.playerConfig.getCoreVisualSettings().set(CoreVisualSettings.Tune.DARK, level);
				fx.timer.update();
				Gdx.gl.glClearColor(.07f, .11f, .16f, 1f);
				Gdx.gl.glClear(com.badlogic.gdx.graphics.GL20.GL_COLOR_BUFFER_BIT);
				batch.begin();
				if (level == 1) skin.drawAllObjectsSafely(batch, player);
				else skin.drawAllObjects(batch, player);
				batch.end();
				int empty = sampleRgb(100, 400);
				int[] colors = {sampleRgb(500, 150), sampleRgb(444, 196), sampleRgb(465, 290), sampleRgb(504, 272)};
				if (expected == null) expected = colors;
				for (int color : colors) check(color != empty, "foreground lost in DARK " + level);
				check(java.util.Arrays.equals(colors, expected), "DARK changed the judge line, notes or beat line");
				check((sampleRgb(810, 272) == empty) == (level != 0), "off-lane beat badge hidden");
				check((sampleRgb(805, 450) == empty) == (level != 0), "peripheral decoration level " + level);
				check((sampleRgb(805, 350) == empty) == (level == 2), "secondary HUD level " + level);
				check((sampleRgb(505, 400) == empty) == (level != 0), "lane background must disappear without a mask");
				check(sampleRgb(505, 400) == sampleRgb(523, 400), "gap visible in the dark layer");
				check((sampleRgb(444, 150) == 0) == (level == 2), "LIFT should be black only at DARK2");
				check((sampleRgb(502, 545) == 0) == (level == 2), "SUDDEN+ should be black only at DARK2");
			}
			Gdx.gl.glClearColor(1f, 0f, 0f, 1f);
			Gdx.gl.glClear(com.badlogic.gdx.graphics.GL20.GL_COLOR_BUFFER_BIT);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PRELOAD);
			check(player.acceptsPlayHotkeys() && player.executePlayHotkey(PlayHotkeyAction.ADJUST_BOMB),
					"PRELOAD accepts a visible adjustment before the chart starts");
			hints.drawHint(System.nanoTime());
			checkVisibleHint();
			check(!fx.main.isHotkeyMenuOpen() && !fx.input.isLiveMenuInput(), "inline feedback captured input");
		} finally {
			hints.dispose();
			batch.dispose();
			player.setSkin(null);
			texture.dispose();
		}
	}

	private static void checkVisibleHint() {
		int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
		int strip = Math.min(h, Math.round(70 * InGameMenuOverlay.displayScale(w, h)));
		var pixels = Pixmap.createFromFrameBuffer(0, h - strip, w, strip);
		try {
			int glyphs = 0;
			for (int y = 0; y < strip; y++) {
				for (int x = 0; x < w; x++) {
					int rgba = pixels.getPixel(x, y);
					check((rgba >>> 24) >= 254, "a tinted backdrop was drawn behind the text");
					if (((rgba >>> 16) & 255) > 160) glyphs++;
				}
			}
			check(glyphs > 10, "inline BOMB hint must draw bright glyphs in the top strip");
			check(sampleRgb(640, 360) == 0xff0000, "hint must leave the center clear");
		} finally {
			pixels.dispose();
		}
	}

	private static SkinImage rectangle(PlaySkin skin, TextureRegion tex, int timer, int offset,
			int x, int y, int w, int h, int rgb) {
		var image = new SkinImage(new TextureRegion[]{tex}, 0, 0);
		image.setDestination(0, x, y, w, h, 0, 255, rgb >> 16, (rgb >> 8) & 255, rgb & 255,
				0, 0, 0, 0, 0, timer, 0, 0, 0, offset);
		skin.add(image);
		return image;
	}

	private void checkScreenView() throws Exception {
		var fx = new InGameMenuWave3ControlsAndVisualsTest.Wave3PlayFixture(BMSPlayerMode.PLAY, false);
		BMSPlayer player = fx.player;
		PlaySkin skin = new PlaySkin(fx.playSkin.header);
		skin.setLaneRegion(new Rectangle[]{new Rectangle(120, 160, 90, 360)});
		player.setSkin(skin);
		Pixmap pix = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
		pix.setColor(Color.WHITE);
		pix.fill();
		Texture texture = new Texture(pix);
		pix.dispose();
		var tex = new TextureRegion(texture);
		var batch = new SpriteBatch();
		try {
			// Oversize art, a clipped off-lane panel, an offset-bound lane, a judge and a hover target.
			rectangle(skin, tex, 0, 0, -300, -200, 1900, 1120, 0x303030);
			var panel = rectangle(skin, tex, 0, 0, 880, 410, 160, 100, 0x00ff00);
			panel.setDestinationClip(0, new Rectangle(920, 430, 80, 50));
			rectangle(skin, tex, 0, SkinProperty.OFFSET_NOTES_1P, 120, 160, 90, 360, 0xff0000);
			rectangle(skin, tex, SkinProperty.TIMER_JUDGE_1P, 0, 300, 380, 80, 40, 0x0000ff);
			var hover = rectangle(skin, tex, 0, 0, 990, 125, 80, 70, 0xffff00);
			hover.setMouseRect(0, 0, 80, 70);
			float[] value = {-1f};
			var slider = new SkinSlider(new TextureRegion[]{tex}, 0, 0, 1, 200, state -> 0f,
					(state, position) -> value[0] = position);
			slider.setDestination(0, 100, 100, 14, 24, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			skin.add(slider);
			set(fx.input, bms.player.beatoraja.input.BMSPlayerInputProcessor.class, "mousex", 910);
			set(fx.input, bms.player.beatoraja.input.BMSPlayerInputProcessor.class, "mousey", 168);
			fx.timer.setTimerOn(SkinProperty.TIMER_JUDGE_1P);
			skin.prepare(player);
			var view = fx.playerConfig.getCoreVisualSettings();
			view.set(CoreVisualSettings.Tune.LANE_X, 80);
			view.set(CoreVisualSettings.Tune.LANE_Y, -36);
			view.set(CoreVisualSettings.Tune.LANE_WIDTH, 50);
			view.set(CoreVisualSettings.Tune.LANE_HEIGHT, 75);
			view.set(CoreVisualSettings.Tune.JUDGE_X, 40);
			view.set(CoreVisualSettings.Tune.JUDGE_Y, 16);
			batch.getProjectionMatrix().setToOrtho2D(0, 0, 1280, 720);
			for (boolean safe : new boolean[]{false, true}) {
				Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
				Gdx.gl.glClear(com.badlogic.gdx.graphics.GL20.GL_COLOR_BUFFER_BIT);
				fx.timer.update();
				batch.begin();
				if (safe) skin.drawAllObjectsSafely(batch, player);
				else skin.drawAllObjects(batch, player);
				check(java.util.Arrays.equals(batch.getTransformMatrix().val, new com.badlogic.gdx.math.Matrix4().val), "play transform leaked into system overlays");
				batch.end();
				// Center (640,360) -> (720,324); x'=400+.5x, y'=54+.75y.
				check(sampleRgb(380, 300) == 0 && sampleRgb(1060, 300) == 0, "art leaked into horizontal margins");
				check(sampleRgb(640, 40) == 0 && sampleRgb(640, 605) == 0, "art leaked into vertical margins");
				check(sampleRgb(415, 120) != 0, "background did not follow the screen");
				check(sampleRgb(878, 390) == 0x00ff00, "off-lane panel did not move with the play screen");
				check(sampleRgb(848, 390) != 0x00ff00, "transformed clip ignored");
				check(sampleRgb(477, 244) == 0xff0000, "lane moved around the wrong anchor");
				check(sampleRgb(600, 375) == 0x0000ff && sampleRgb(558, 366) != 0x0000ff, "judge offset composed incorrectly");
				check(skin.containsObjectWithTimer(SkinProperty.TIMER_JUDGE_1P, 600, 375), "transformed judge hit");
				check(!skin.containsObjectWithTimer(SkinProperty.TIMER_JUDGE_1P, 340, 400), "old hit region remained active");
				check(sampleRgb(910, 168) == 0xffff00, "hover did not use inverse screen transform");
				skin.mousePressed(player, 0, 500, 138);
				check(Math.abs(value[0] - .5f) < .001f, "slider hit does not follow position and scale");
				skin.mouseDragged(player, 0, 525, 138);
				check(Math.abs(value[0] - .75f) < .001f, "slider drag does not follow position and scale");
			}
			// Existing skin offsets are already in the batch. Compose them before the view,
			// restore them exactly and verify the cursor is unprojected with both transforms.
			var offset = new com.badlogic.gdx.math.Matrix4().setToTranslation(24, 12, 0);
			batch.setTransformMatrix(offset);
			fx.timer.update();
			batch.begin();
			skin.drawAllObjects(batch, player);
			batch.end();
			check(java.util.Arrays.equals(batch.getTransformMatrix().val, offset.val), "lost existing skin offset");
			skin.mousePressed(player, 0, 512, 147);
			check(Math.abs(value[0] - .5f) < .001f, "existing offset must be applied before zoom");
			check(sampleRgb(608, 385) == 0x0000ff, "judge lost the original skin offset");
			batch.setTransformMatrix(offset.idt());
			view.resetToDefaults();
			fx.timer.update();
			batch.begin();
			skin.drawAllObjects(batch, player);
			batch.end();
			check(sampleRgb(970, 450) == 0x00ff00 && sampleRgb(380, 300) != 0,
					"reset did not restore the original viewport and panel");
			skin.mousePressed(player, 0, 200, 112);
			check(Math.abs(value[0] - .5f) < .001f, "reset did not restore the original click region");
		} finally {
			batch.dispose();
			player.setSkin(null);
			texture.dispose();
		}
	}

	private void checkPhase7J1RandomLockedGreyAndArcadeLabel(
			MainController main, InGameMenuState state, BMSModel stageModel) throws Exception {
		// 1) Direct KeyDeckWidget verification across Dark & Light themes and all keycap branches (5K/7K+SC/10K/14K+SC/24K/POPN_9K)
		var padsField = MenuWidgets.KeyDeckWidget.class.getDeclaredField("pads");
		padsField.setAccessible(true);
		var flipBtnField = MenuWidgets.KeyDeckWidget.class.getDeclaredField("flipButton");
		flipBtnField.setAccessible(true);
		var flipIconField = MenuWidgets.KeyDeckWidget.class.getDeclaredField("flipIcon");
		flipIconField.setAccessible(true);

		boolean prevLight = controller.isLightMenuTheme();
		String prevLang = main.getPlayerConfig().getMenuLanguage();
		boolean prevAutoAdj = main.getPlayerConfig().isNotesDisplayTimingAutoAdjust();
		int prevCalMode = main.getPlayerConfig().getAutoJudgeCalibrationMode();
		Mode prevModelMode = stageModel.getMode();
		try {
			Mode[] modesToCheck = {
					Mode.BEAT_5K, Mode.BEAT_7K, Mode.BEAT_10K, Mode.BEAT_14K, Mode.KEYBOARD_24K, Mode.POPN_9K
			};
			for (boolean light : new boolean[] { false, true }) {
				controller.setLightMenuTheme(light);
				overlay.draw();
				MenuTheme activeTheme = overlay.theme();
				for (Mode m : modesToCheck) {
					boolean includeScratch = (m == Mode.BEAT_7K || m == Mode.BEAT_14K);
					MenuWidgets.KeyDeckWidget deck = new MenuWidgets.KeyDeckWidget(
							activeTheme, m, 0, includeScratch, false, i -> {}, (a, b) -> {}, () -> {});
					TextButton[] pads = (TextButton[]) padsField.get(deck);
					TextButton flipBtn = (TextButton) flipBtnField.get(deck);
					com.badlogic.gdx.scenes.scene2d.ui.Image flipIcon =
							(com.badlogic.gdx.scenes.scene2d.ui.Image) flipIconField.get(deck);

					int laneCount = pads.length;
					int[] lanes = new int[laneCount];
					for (int i = 0; i < laneCount; i++) {
						lanes[i] = i;
					}
					// Random-Off mode: every pad disabled with distinct disabled style/font, flip disabled + muted icon
					deck.refreshToolbox(lanes, null, false, false, true, -1, i -> String.valueOf(i + 1));
					for (int i = 0; i < laneCount; i++) {
						TextButton pad = pads[i];
						TextButton.TextButtonStyle st = pad.getStyle();
						check(pad.isDisabled(), "7J.1 pad[" + i + "] must be disabled in randomOffMode (" + m + ", light=" + light + ")");
						check(st.disabled != null && st.disabled != st.up,
								"7J.1 pad[" + i + "] style.disabled must differ from style.up (" + m + ", light=" + light + ")");
						check(st.disabledFontColor != null && !st.disabledFontColor.equals(st.fontColor),
								"7J.1 pad[" + i + "] style.disabledFontColor must differ from style.fontColor (" + m + ", light=" + light + ")");
					}
					if (flipBtn != null) {
						check(flipBtn.isDisabled(), "7J.1 RT_FLIP must be disabled in randomOffMode (" + m + ", light=" + light + ")");
						check(flipIcon != null && flipIcon.getColor().equals(activeTheme.cKeyDisabledIcon)
										&& !flipIcon.getColor().equals(activeTheme.cText),
								"7J.1 RT_FLIP flipIcon must use cKeyDisabledIcon in randomOffMode (" + m + ", light=" + light + ")");
					}

					// Interactive Normal mode: every pad enabled, flip enabled + theme.cText
					deck.refreshToolbox(lanes, null, false, false, false, -1, i -> String.valueOf(i + 1));
					for (int i = 0; i < laneCount; i++) {
						check(!pads[i].isDisabled(), "7J.1 pad[" + i + "] must be enabled in Normal mode (" + m + ", light=" + light + ")");
					}
					if (flipBtn != null) {
						check(!flipBtn.isDisabled(), "7J.1 RT_FLIP must be enabled in Normal mode (" + m + ", light=" + light + ")");
						check(flipIcon != null && flipIcon.getColor().equals(activeTheme.cText),
								"7J.1 RT_FLIP flipIcon must restore cText in Normal mode (" + m + ", light=" + light + ")");
					}
				}
			}

			// 2) Real-GL Random Trainer framebuffer pixel readback in ZH Dark & ZH Light + captures
			stageModel.setMode(Mode.BEAT_7K);
			controller.setMenuLanguage("ZH");
			clickByName("RANDOM_TRAINER");
			for (boolean light : new boolean[] { false, true }) {
				controller.setLightMenuTheme(light);
				overlay.draw();
				clickByNameScrolled("RT_PRESET_IDENTITY");
				scrollToTop();
				overlay.draw();
				Actor normalWhitePad = findVisibleByName("RT_LANE_0");
				Actor normalFlip = findVisibleByName("RT_FLIP");
				check(normalWhitePad instanceof TextButton tb && !tb.isDisabled(),
						"7J.1 RT_LANE_0 enabled in Normal (light=" + light + ")");
				check(normalFlip instanceof TextButton fb && !fb.isDisabled(),
						"7J.1 RT_FLIP enabled in Normal (light=" + light + ")");
				int normalLuma = sampleActorLuma(normalWhitePad, 0.25f, 0.25f);
				if (!light) {
					captureScreenshot("zh-dark-rt-normal-active.png");
				}

				clickByNameScrolled("RT_MODE_OFF");
				scrollToTop();
				overlay.draw();
				Actor randomWhitePad = findVisibleByName("RT_LANE_0");
				Actor randomFlip = findVisibleByName("RT_FLIP");
				check(randomWhitePad instanceof TextButton tb && tb.isDisabled(),
						"7J.1 RT_LANE_0 disabled in Random (light=" + light + ")");
				check(randomFlip instanceof TextButton fb && fb.isDisabled(),
						"7J.1 RT_FLIP disabled in Random (light=" + light + ")");
				int randomLuma = sampleActorLuma(randomWhitePad, 0.25f, 0.25f);
				check(randomLuma < normalLuma - 15,
						"7J.1 Random white keycap must render distinctly darker/greyer than Normal (light=" + light
								+ ", normalLuma=" + normalLuma + ", randomLuma=" + randomLuma + ")");
				captureScreenshot(light ? "zh-light-rt-random-locked-grey.png" : "zh-dark-rt-random-locked-grey.png");

				// Switching back to Normal restores bright interactive keycaps & RT_FLIP
				clickByNameScrolled("RT_PRESET_IDENTITY");
				scrollToTop();
				overlay.draw();
				Actor restoredPad = findVisibleByName("RT_LANE_0");
				int restoredLuma = sampleActorLuma(restoredPad, 0.25f, 0.25f);
				check(restoredLuma > randomLuma + 15,
						"7J.1 Restored Normal white keycap must return to bright interactive color (light=" + light
								+ ", randomLuma=" + randomLuma + ", restoredLuma=" + restoredLuma + ")");
			}

			// 3) Real-GL HotkeyMenuOverlay PLAY_TUNING tab with AUTO_JUDGE_CALIBRATION_IIDX -> renders "Arcade" (never "IIDX")
			main.getPlayerConfig().setNotesDisplayTimingAutoAdjust(true);
			main.getPlayerConfig().setAutoJudgeCalibrationMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX);
			controller.setMenuLanguage("ZH");
			controller.setLightMenuTheme(false);
			overlay.draw();
			HotkeyMenuController hkCtrl = new HotkeyMenuController(main);
			HotkeyMenuOverlay hkOverlay = new HotkeyMenuOverlay(main, hkCtrl, overlay);
			try {
				hkOverlay.resize(targetWidth, targetHeight);
				set(main, MainController.class, "hotkeyMenuOpen", true);
				hkCtrl.setActiveTab(HotkeyMenuController.Tab.PLAY_TUNING);
				hkOverlay.draw();
				List<Actor> hkActors = new ArrayList<>();
				addVisible(hkOverlay.stage().getRoot(), hkActors);
				boolean foundArcade = false;
				for (Actor a : hkActors) {
					String txt = null;
					if (a instanceof Label l && l.getText() != null) {
						txt = l.getText().toString();
					} else if (a instanceof TextButton b && b.getText() != null) {
						txt = b.getText().toString();
					}
					if (txt != null) {
						if (txt.contains("Arcade")) {
							foundArcade = true;
						}
						check(!txt.contains("IIDX"),
								"7J.1 HotkeyMenuOverlay PLAY_TUNING must never show 'IIDX', got: " + txt);
					}
				}
				check(foundArcade, "7J.1 HotkeyMenuOverlay PLAY_TUNING must render 'Arcade' for AUTO_JUDGE_CALIBRATION_IIDX");
				captureStageScreenshot(hkOverlay.stage(), () -> {
					hkOverlay.resize(targetWidth, targetHeight);
					hkOverlay.draw();
				}, "zh-dark-hotkey-arcade.png");
			} finally {
				set(main, MainController.class, "hotkeyMenuOpen", false);
				hkOverlay.dispose();
			}
		} finally {
			stageModel.setMode(prevModelMode);
			main.getPlayerConfig().setNotesDisplayTimingAutoAdjust(prevAutoAdj);
			main.getPlayerConfig().setAutoJudgeCalibrationMode(prevCalMode);
			controller.setMenuLanguage(prevLang != null ? prevLang : "EN");
			controller.setLightMenuTheme(prevLight);
			overlay.draw();
		}
	}

	private int sampleActorLuma(Actor actor, float relX, float relY) {
		Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
		overlay.draw();
		int bbW = Gdx.graphics.getBackBufferWidth();
		int bbH = Gdx.graphics.getBackBufferHeight();
		float sx = bbW / (float) Math.max(1, Gdx.graphics.getWidth());
		float sy = bbH / (float) Math.max(1, Gdx.graphics.getHeight());
		Vector2 scr = actor.localToScreenCoordinates(new Vector2(actor.getWidth() * relX, actor.getHeight() * relY));
		int px = Math.max(0, Math.min(bbW - 1, Math.round(scr.x * sx)));
		int py = Math.max(0, Math.min(bbH - 1, bbH - 1 - Math.round(scr.y * sy)));
		Pixmap sample = Pixmap.createFromFrameBuffer(px, py, 1, 1);
		try {
			int rgba = sample.getPixel(0, 0);
			int r = (rgba >>> 24) & 0xFF;
			int g = (rgba >>> 16) & 0xFF;
			int b = (rgba >>> 8) & 0xFF;
			return (r * 299 + g * 587 + b * 114) / 1000;
		} finally {
			sample.dispose();
		}
	}

	private void checkPhase7JFloatingCompactAndReset(SkinSettingsController skins) {
		check(findVisibleByName("SKIN_RESET_LAYOUT") != null, "7J SKIN_RESET_LAYOUT button must be visible");
		skins.setUserPanelBounds(24f, 60f, 280f, 220f, stage.getWidth(), stage.getHeight());
		overlay.skinSettingsPanel().rebuild();
		overlay.draw();
		Actor panelRoot = overlay.skinSettingsPanel().getRootActor();
		Vector2 rootBL = panelRoot.localToStageCoordinates(new Vector2(0f, 0f));
		Vector2 rootTR = panelRoot.localToStageCoordinates(new Vector2(panelRoot.getWidth(), panelRoot.getHeight()));
		List<Actor> children = new ArrayList<>();
		if (panelRoot instanceof Group g) {
			for (Actor c : g.getChildren()) {
				addVisible(c, children);
			}
		}
		for (Actor child : children) {
			if (child instanceof ScrollPane) {
				continue;
			}
			// Skip actors scrolled inside a ScrollPane (they are scissor-clipped by ScrollPane)
			boolean insideScroll = false;
			for (Actor p = child.getParent(); p != null && p != panelRoot; p = p.getParent()) {
				if (p instanceof ScrollPane) {
					insideScroll = true;
					break;
				}
			}
			if (insideScroll || child.getWidth() <= 0f || child.getHeight() <= 0f) {
				continue;
			}
			Vector2 bl = child.localToStageCoordinates(new Vector2(0f, 0f));
			Vector2 tr = child.localToStageCoordinates(new Vector2(child.getWidth(), child.getHeight()));
			check(bl.x >= rootBL.x - 1.5f && tr.x <= rootTR.x + 1.5f
							&& bl.y >= rootBL.y - 1.5f && tr.y <= rootTR.y + 1.5f,
					"7J compact 280x220 SkinSettingsPanel child overflowed root bounds: " + child
							+ " child=[" + bl.x + "," + bl.y + ".." + tr.x + "," + tr.y + "]"
							+ " root=[" + rootBL.x + "," + rootBL.y + ".." + rootTR.x + "," + rootTR.y + "]");
		}
		clickByName("SKIN_RESET_LAYOUT");
		check(Math.abs(skins.getPanelScale() - 1.0f) < 0.001f, "7J SKIN_RESET_LAYOUT restores scale=1.0");
		check(!skins.hasUserPosition() && !skins.hasUserSize(), "7J SKIN_RESET_LAYOUT clears user pos/size");
		check(skins.isDockedDrawer(), "Wave1 SKIN_RESET_LAYOUT re-docks right-edge drawer");
		float expectedW = SkinSettingsController.defaultDrawerWidth(stage.getWidth());
		float expectedX = SkinSettingsController.defaultDrawerX(stage.getWidth(), expectedW);
		check(Math.abs(skins.getPanelX() - expectedX) < 1.0f,
				"Wave1 SKIN_RESET_LAYOUT restores right-edge docked X=" + expectedX + ", got " + skins.getPanelX());
		check(Math.abs(skins.getPanelY()) < 1.0f,
				"Wave1 SKIN_RESET_LAYOUT restores docked Y=0, got " + skins.getPanelY());
	}

	private void checkWave1SkinDrawerHoverPinRetractAndZeroJump(
			InGameMenuState state, SkinSettingsController skins) {
		final SkinSettingsPanel panel = overlay.skinSettingsPanel();
		final float vpW = stage.getWidth();
		final float vpH = stage.getHeight();
		final float camX0 = stage.getCamera().position.x;
		final float camY0 = stage.getCamera().position.y;
		final float worldW0 = stage.getViewport().getWorldWidth();
		final float worldH0 = stage.getViewport().getWorldHeight();

		// 1. Dropdown trigger uses geometric vector chevron icon (ZERO Unicode \u25BE/\u25BC tofu chars!)
		Actor skinDropActor = findVisibleByName("SKIN_SELECT_DROPDOWN");
		check(skinDropActor instanceof TextButton, "Wave1 SKIN_SELECT_DROPDOWN must be visible");
		TextButton skinDropBtn = (TextButton) skinDropActor;
		String dropLabelText = skinDropBtn.getLabel().getText().toString();
		check(!dropLabelText.contains("\u25BE") && !dropLabelText.contains("\u25BC"),
				"Wave1 dropdown trigger must not use Unicode caret glyphs: " + dropLabelText);
		boolean hasVectorIcon = false;
		for (Actor c : skinDropBtn.getChildren()) {
			if (c instanceof com.badlogic.gdx.scenes.scene2d.ui.Image) {
				hasVectorIcon = true;
				break;
			}
		}
		check(hasVectorIcon, "Wave1 dropdown trigger must render a procedural geometric chevron Image");

		// 2. Dropdown open blocks auto-retract + ESC closes dropdown FIRST while keeping drawer open
		clickByName("SKIN_SELECT_DROPDOWN");
		check(panel.isDropdownOpen() && findVisibleByName("SKIN_DROPDOWN_POPOVER") != null,
				"7I SKIN_SELECT_DROPDOWN opens SKIN_DROPDOWN_POPOVER");
		Vector2 inDrawerScr = stage.stageToScreenCoordinates(new Vector2(vpW - 100f, vpH * 0.5f));
		stage.mouseMoved((int) inDrawerScr.x, (int) inDrawerScr.y);
		panel.actDrawer(0.05f);
		Vector2 playfieldScr = stage.stageToScreenCoordinates(new Vector2(60f, vpH * 0.5f));
		stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
		panel.actDrawer(0.50f);
		check(panel.isDrawerExpanded(), "Wave1 open dropdown popover must block auto-retract");
		check(overlay.consumeTransientEscape(), "7I ESC closes dropdown popover first");
		check(!panel.isDropdownOpen() && state.isDraggablePanelActive() && panel.isDrawerExpanded(),
				"7I ESC closed only dropdown while keeping SkinSettingsPanel open");

		// 3. Create an unconfirmed draft edit -> hover out 320ms retracts while PRESERVING draft & 0px jump!
		boolean createdDraft = skins.stepOffset(0, SkinSettingsController.AXIS_X, 5);
		if (!createdDraft && skins.getAvailableSkins().size() > 1) {
			createdDraft = skins.stepSkin(1);
		}
		panel.rebuild();
		overlay.draw();
		if (createdDraft) {
			check(skins.hasPendingChanges(), "Wave1 draft edit marks controller.hasPendingChanges()");
		}
		stage.mouseMoved((int) inDrawerScr.x, (int) inDrawerScr.y);
		panel.actDrawer(0.05f);
		stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
		panel.actDrawer(0.15f);
		check(panel.isDrawerExpanded(), "Wave1 drawer must stay expanded during <320ms leave grace");
		panel.actDrawer(0.25f);
		panel.actDrawer(0.25f);
		overlay.draw();
		check(!panel.isDrawerExpanded() && panel.getDrawerSlideProgress() <= 0.001f,
				"Wave1 drawer auto-retracted after 320ms leave grace");
		check(panel.getRootActor().getX() >= vpW - 1f, "Wave1 retracted drawer slid cleanly off right edge");
		Actor handle = findVisibleByName("SKIN_DRAWER_HANDLE");
		check(handle != null && handle.getX() >= vpW - SkinSettingsPanel.HANDLE_WIDTH - 2f,
				"Wave1 SKIN_DRAWER_HANDLE visible at right edge when collapsed");
		if (createdDraft) {
			check(skins.hasPendingChanges(), "Wave1 auto-retract MUST preserve unconfirmed drafts");
		}
		check(Math.abs(stage.getCamera().position.x - camX0) < 0.01f
				&& Math.abs(stage.getCamera().position.y - camY0) < 0.01f
				&& Math.abs(stage.getViewport().getWorldWidth() - worldW0) < 0.01f
				&& Math.abs(stage.getViewport().getWorldHeight() - worldH0) < 0.01f,
				"Wave1 drawer retract caused 0.0px camera/viewport displacement");
		verifyZeroCyanFramebuffer("EN_DARK:SKIN_DRAWER_COLLAPSED");
		captureScreenshot("en-dark-10b-skin-drawer-collapsed.png");

		// 4. Hover right-edge hotzone for 105ms -> smoothly expands drawer with draft still intact & 0px jump!
		Vector2 rightEdgeScr = stage.stageToScreenCoordinates(new Vector2(vpW - 8f, vpH * 0.5f));
		stage.mouseMoved((int) rightEdgeScr.x, (int) rightEdgeScr.y);
		panel.actDrawer(0.05f);
		check(!panel.isDrawerExpanded(), "Wave1 drawer waits 105ms hover dwell before expanding");
		panel.actDrawer(0.08f);
		panel.actDrawer(0.25f);
		overlay.draw();
		check(panel.isDrawerExpanded() && panel.getDrawerSlideProgress() >= 0.999f,
				"Wave1 right-edge hover expanded drawer cleanly");
		if (createdDraft) {
			check(skins.hasPendingChanges(), "Wave1 draft still intact after hover re-expand");
		}
		check(Math.abs(stage.getCamera().position.x - camX0) < 0.01f
				&& Math.abs(stage.getCamera().position.y - camY0) < 0.01f,
				"Wave1 drawer expand caused 0.0px camera displacement");

		// 5. NumericInput editing blocks auto-retract even when pointer leaves drawer!
		check(findVisibleByName("SKIN_TAB_OPTIONS") != null && findVisibleByName("SKIN_TAB_FILES") == null,
				"skin tabs reflect the author's declarations");
		check(findVisibleByName("SKIN_NUMBER_0") instanceof MenuWidgets.NumericInput,
				"author-defined number exposes direct entry");
		clickByName("SKIN_TAB_OFFSETS");
		check(findVisibleByName("SKIN_OFFSET_0_1") == null, "undeclared offset Y must not be exposed");
		Actor offsetInput = findVisibleByName("SKIN_OFFSET_0_0");
		check(offsetInput instanceof MenuWidgets.NumericInput, "X offset exposes direct entry");
		if (offsetInput instanceof MenuWidgets.NumericInput ni) {
			ni.enterEdit();
			check(MenuWidgets.isAnyNumericEditing(), "Wave1 NumericInput entered edit mode");
			stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
			panel.actDrawer(0.50f);
			check(panel.isDrawerExpanded(), "Wave1 active NumericInput editing must block auto-retract");
			ni.cancelEdit();
			check(!MenuWidgets.isAnyNumericEditing(), "Wave1 NumericInput edit cancelled cleanly");
		}

		Actor offsetTrack = findVisibleByName("SKIN_OFFSET_0_0_TRACK");
		check(offsetTrack != null, "skin offset has a drag track");
		dragSliderTrack(offsetTrack, .3f, .6f, .8f);
		check(skins.getOffsetRows().get(0).value(0) > 0 && !MenuWidgets.isAnySliderDragging(),
				"offset drag stays focused and releases cleanly");
		check(findVisibleByName("SKIN_REVERT") != null && findVisibleByName("SKIN_APPLY") != null,
				"reset and save remain accessible after scrolling");

		// 6. Keep a distinct filled glyph when locked, not just a background highlight.
		final var outline = drawerPinRegion();
		clickByName("SKIN_DRAWER_PIN");
		check(panel.isDrawerPinned(), "Wave1 SKIN_DRAWER_PIN toggled pinned=true");
		final var filled = drawerPinRegion();
		check(outline.getTexture() == filled.getTexture()
				&& (outline.getRegionX() != filled.getRegionX() || outline.getRegionY() != filled.getRegionY()),
				"pin switches to a dedicated locked glyph on the existing atlas");
		stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
		panel.actDrawer(0.60f);
		check(panel.isDrawerExpanded(), "Wave1 pinned drawer must NEVER auto-retract");
		clickByName("SKIN_DRAWER_PIN");
		check(!panel.isDrawerPinned(), "Wave1 SKIN_DRAWER_PIN toggled pinned=false");
		final var restoredPin = drawerPinRegion();
		check(outline.getRegionX() == restoredPin.getRegionX() && outline.getRegionY() == restoredPin.getRegionY(),
				"unlock restores the outline glyph");

		// 6B. Holding a drawer button OR dragging ScrollPane outside drawer blocks auto-retract for 650ms+;
		// only after release does the 320ms grace timer start!
		stage.mouseMoved((int) inDrawerScr.x, (int) inDrawerScr.y);
		panel.actDrawer(0.05f);
		Actor backBtn = findVisibleByName("SKIN_BACK");
		check(backBtn instanceof com.badlogic.gdx.scenes.scene2d.ui.Button, "Wave1 SKIN_BACK button visible");
		Vector2 backBtnScr = backBtn.localToScreenCoordinates(new Vector2(backBtn.getWidth() * 0.5f, backBtn.getHeight() * 0.5f));
		check(stage.touchDown((int) backBtnScr.x, (int) backBtnScr.y, 0, 0), "Wave1 SKIN_BACK touchDown");
		stage.touchDragged((int) playfieldScr.x, (int) playfieldScr.y, 0);
		stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
		panel.actDrawer(0.65f);
		check(panel.isDrawerExpanded(), "Wave1 pressed button dragged outside drawer must block auto-retract (650ms)");
		stage.touchUp((int) playfieldScr.x, (int) playfieldScr.y, 0, 0);
		// Simulate ScrollPane dragging state directly (vKnob drag outside drawer for 650ms)
		ScrollPane drawerScroll = null;
		for (Actor a : visible()) {
			if (a instanceof ScrollPane sp && a.isDescendantOf(panel.getRootActor())) {
				drawerScroll = sp;
				break;
			}
		}
		check(drawerScroll != null, "Wave1 SkinSettingsPanel ScrollPane must be present");
		try {
			var draggingPtrF = ScrollPane.class.getDeclaredField("draggingPointer");
			draggingPtrF.setAccessible(true);
			draggingPtrF.setInt(drawerScroll, 0);
			try {
				check(drawerScroll.isDragging(), "Wave1 ScrollPane.isDragging() active during vKnob drag");
				stage.mouseMoved((int) playfieldScr.x, (int) playfieldScr.y);
				panel.actDrawer(0.65f);
				check(panel.isDrawerExpanded(), "Wave1 active ScrollPane vKnob drag outside drawer must block auto-retract (650ms)");
			} finally {
				draggingPtrF.setInt(drawerScroll, -1);
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("Cannot access ScrollPane.draggingPointer", e);
		}
		// After drag ends while pointer stays outside: must stay open during <320ms grace, then retract!
		panel.actDrawer(0.15f);
		check(panel.isDrawerExpanded(), "Wave1 post-scroll-release waits full 320ms grace before retracting");
		panel.actDrawer(0.25f);
		panel.actDrawer(0.25f);
		check(!panel.isDrawerExpanded(), "Wave1 retracts cleanly 320ms after scroll drag release");
		// Re-expand cleanly via clicking SKIN_DRAWER_HANDLE
		overlay.draw();
		clickByName("SKIN_DRAWER_HANDLE");
		panel.actDrawer(0.25f);
		overlay.draw();
		check(panel.isDrawerExpanded(), "Wave1 clicking SKIN_DRAWER_HANDLE expands drawer cleanly");

		// 7. Revert draft cleanly before drag/compact checks
		if (createdDraft) {
			clickByName("SKIN_REVERT");
			check(!skins.hasPendingChanges(), "Wave1 SKIN_REVERT cleared pending draft cleanly");
		}
		// Ensure drawer stays expanded & centered pointer inside before drag test
		stage.mouseMoved((int) inDrawerScr.x, (int) inDrawerScr.y);
		panel.actDrawer(0.05f);
		overlay.draw();
	}

	private void verifyZeroCyanFramebuffer(String context) {
		Gdx.gl.glClearColor(0.067f, 0.071f, 0.078f, 1f);
		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
		overlay.draw();
		int bbW = Gdx.graphics.getBackBufferWidth();
		int bbH = Gdx.graphics.getBackBufferHeight();
		if (bbW <= 0 || bbH <= 0) {
			return;
		}
		Pixmap frame = Pixmap.createFromFrameBuffer(0, 0, bbW, bbH);
		try {
			int cyanCount = 0;
			int blueCount = 0;
			final boolean paper = controller.isLightMenuTheme();
			if (paper) {
				check(Color.rgb888(overlay.theme().cAccent) == 0x2658c5, "paper uses the approved cobalt accent");
			}
			int firstX = -1, firstY = -1, firstR = 0, firstG = 0, firstB = 0;
			for (int y = 0; y < bbH; y += 2) {
				for (int x = 0; x < bbW; x += 2) {
					int rgba = frame.getPixel(x, y);
					int r = (rgba >>> 24) & 0xFF;
					int g = (rgba >>> 16) & 0xFF;
					int b = (rgba >>> 8) & 0xFF;
					// Paper has a deliberate blue accent (#2658c5), including its antialiasing
					// against warm paper. Continue rejecting cyan/sky-blue and all blue in dark mode.
					if (paper && b > 120 && b - r > 35 && b - g > (b - r) * .52f && g >= r) {
						if (Math.abs(r-38) + Math.abs(g-88) + Math.abs(b-197) <= 5) blueCount++;
						continue;
					}
					if (b > 120 && (b - r) > 35 && b >= g - 25) {
						if (cyanCount == 0) {
							firstX = x; firstY = y; firstR = r; firstG = g; firstB = b;
						}
						cyanCount++;
					}
				}
			}
			if (paper && context.endsWith(":ROOT")) check(blueCount > 10, "missing cobalt navigation");
			check(cyanCount == 0, context + " leaked " + cyanCount
					+ " cyan/sky-blue pixels! First at (" + firstX + "," + firstY
					+ ") rgb=(" + firstR + "," + firstG + "," + firstB + ")");
		} finally {
			frame.dispose();
		}
	}

	private void checkPhase7JEscOuterCornersZeroBleed() {
		boolean wasLight = controller.isLightMenuTheme();
		try {
			// Dark theme: clear to pure green (0,1,0); outer corner pixels outside r=10 must retain high green (no dark cSurface/cSidebar bleed)
			controller.setLightMenuTheme(false);
			overlay.draw();
			verifyEscFrame4OuterCorners(false);

			// Light theme: clear to pure black (0,0,0); outer corner pixels outside r=10 must stay dark (no white cSurface/cSidebar bleed)
			controller.setLightMenuTheme(true);
			overlay.draw();
			verifyEscFrame4OuterCorners(true);
		} finally {
			controller.setLightMenuTheme(wasLight);
			overlay.draw();
		}
	}

	private void verifyEscFrame4OuterCorners(boolean lightTheme) {
		com.badlogic.gdx.scenes.scene2d.ui.Table shellFrame = null;
		for (Actor a : visible()) {
			if (a instanceof com.badlogic.gdx.scenes.scene2d.ui.Table t && t.getBackground() == overlay.theme().shellFrame) {
				shellFrame = t;
				break;
			}
		}
		check(shellFrame != null, "7J ESC shell frame table must be visible");
		if (lightTheme) {
			Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
		} else {
			Gdx.gl.glClearColor(0f, 1f, 0f, 1f);
		}
		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
		overlay.draw();

		int bbW = Gdx.graphics.getBackBufferWidth();
		int bbH = Gdx.graphics.getBackBufferHeight();
		float sx = bbW / (float) Math.max(1, Gdx.graphics.getWidth());
		float sy = bbH / (float) Math.max(1, Gdx.graphics.getHeight());
		Vector2 blScreen = shellFrame.localToScreenCoordinates(new Vector2(0f, 0f));
		Vector2 trScreen = shellFrame.localToScreenCoordinates(new Vector2(shellFrame.getWidth(), shellFrame.getHeight()));
		// Note: localToScreenCoordinates is Y-down; GL framebuffer createFromFrameBuffer is Y-up
		int xL = Math.max(0, Math.min(bbW - 1, Math.round(blScreen.x * sx)));
		int xR = Math.max(0, Math.min(bbW - 1, Math.round(trScreen.x * sx) - 1));
		int yTopGl = Math.max(0, Math.min(bbH - 1, bbH - 1 - Math.round(trScreen.y * sy)));
		int yBotGl = Math.max(0, Math.min(bbH - 1, bbH - 1 - Math.round(blScreen.y * sy) + 1));

		// The central workspace now stays opaque. Sample the outer edge of the actual
		// framebuffer for the four sentinels, plus both inner margins for background bleed.
		for (int x : new int[]{xL + Math.max(15, bbW / 40), xR - Math.max(15, bbW / 40)}) {
			final Pixmap point = Pixmap.createFromFrameBuffer(x, yTopGl, 1, 1);
			try {
				int color = point.getPixel(0,0);
				int red = color >>> 24, green = (color >>> 16) & 255;
				check(lightTheme ? red > 220 && green > 220 : green < 40 && red < 40,
						"no underlying game color may reach the workspace margin");
			} finally {
				point.dispose();
			}
		}
		int[][] corners = { { 0, yTopGl }, { bbW-1, yTopGl }, { 0, yBotGl }, { bbW-1, yBotGl } };
		String[] names = { "TOP_LEFT", "TOP_RIGHT", "BOTTOM_LEFT", "BOTTOM_RIGHT" };
		for (int i = 0; i < corners.length; i++) {
			Pixmap p = Pixmap.createFromFrameBuffer(corners[i][0], corners[i][1], 1, 1);
			try {
				int rgba = p.getPixel(0, 0);
				int r = (rgba >>> 24) & 0xFF;
				int g = (rgba >>> 16) & 0xFF;
				int b = (rgba >>> 8) & 0xFF;
				if (lightTheme) {
					check(r < 140 && g < 140 && b < 140,
							"7J ESC Light corner " + names[i] + " bled bright fill: rgb=(" + r + "," + g + "," + b + ")");
				} else {
					check(g > 90 && g > r + 40 && g > b + 40,
							"7J ESC Dark corner " + names[i] + " bled opaque fill over green sentinel: rgb=(" + r + "," + g + "," + b + ")");
				}
			} finally {
				p.dispose();
			}
		}
	}

	private void checkEscRingPixels() {
		final int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
		final int half = (int) Math.ceil(Math.max(34, Math.min(w, h) * .067)) + 2;
		for (float progress : new float[] {.1f, .55f, 1f}) {
			Gdx.gl.glClearColor(0, 0, 0, 1);
			Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
			overlay.drawEscAbortProgress(progress, 1000L, progress == 1f);
			if (progress == 1f) check(overlay.isEscAbortFlashActive(), "same-frame abort flash");
			Pixmap frame = Pixmap.createFromFrameBuffer(w/2 - half, h/2 - half, half*2, half*2);
			try {
				int bright = 0;
				for (int y = 0; y < half * 2; y++) {
					for (int x = 0; x < half * 2; x++) {
						int color = frame.getPixel(x, y);
						int r = color >>> 24;
						int g = (color >>> 16) & 255;
						int b = (color >>> 8) & 255;
						if (r + g + b < 90) continue;
						check(Math.hypot(x - half, y - half) > half * .36f, "abort center must stay empty");
						if (progress == .1f) throw new AssertionError("no ring during first 100 ms");
						if ((progress < 1f && r > 110 && Math.abs(r - b) < 16)
								|| (progress == 1f && r > 130 && r > g * 2)) bright++;
					}
				}
				if (progress > .1f) check(bright > half, "expected luminous arc at " + progress);
			} finally {
				frame.dispose();
			}
		}
	}

	private static int sampleRgb(int x, int y) {
		var sample = Pixmap.createFromFrameBuffer(x * Gdx.graphics.getBackBufferWidth() / 1280,
				y * Gdx.graphics.getBackBufferHeight() / 720, 1, 1);
		try { return sample.getPixel(0, 0) >>> 8; }
		finally { sample.dispose(); }
	}

	private static void addVisible(Actor actor, List<Actor> out) {
		if (!actor.isVisible()) return;
		out.add(actor);
		if (actor instanceof Group group) {
			for (Actor child : group.getChildren()) addVisible(child, out);
		}
	}

	private List<Actor> visible() {
		List<Actor> actors = new ArrayList<>();
		addVisible(stage.getRoot(), actors);
		return actors;
	}

	private List<Actor> buttons(String label) {
		return visible().stream().filter(a -> a instanceof TextButton b && b.getText().toString().trim().equals(label))
				.toList();
	}

	private int count(String label) {
		return buttons(label).size();
	}

	private void click(String text) {
		Actor button = buttons(text).get(0);
		Vector2 at = button.localToScreenCoordinates(new Vector2(button.getWidth() / 2f, button.getHeight() / 2f));
		check(stage.touchDown((int)at.x, (int)at.y, 0, 0), "down " + text);
		check(stage.touchUp((int)at.x, (int)at.y, 0, 0), "up " + text);
		overlay.draw();
	}

	private static boolean isFlickScroll(ScrollPane sp) {
		try {
			var f = ScrollPane.class.getDeclaredField("flickScroll");
			f.setAccessible(true);
			return f.getBoolean(sp);
		} catch (Exception e) {
			throw new AssertionError("Cannot read ScrollPane.flickScroll", e);
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
