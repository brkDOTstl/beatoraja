package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.PixmapIO;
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
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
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
	private final Path screenshotDir;
	private InGameMenuOverlay overlay;
	private InGameMenuController controller;
	private Stage stage;

	public InGameMenuStageTest() {
		this(null);
	}

	public InGameMenuStageTest(Path screenshotDir) {
		this.screenshotDir = screenshotDir;
	}

	public static void main(String[] args) {
		int width = args.length >= 2 ? Integer.parseInt(args[0]) : 640;
		int height = args.length >= 2 ? Integer.parseInt(args[1]) : 480;
		Path screenshotDir = args.length >= 3 && !args[2].isBlank() ? Path.of(args[2]) : null;
		var config = new Lwjgl3ApplicationConfiguration();
		config.setTitle("Menu layout test");
		config.setInitialVisible(false);
		config.disableAudio(true);
		config.setWindowedMode(width, height);
		new Lwjgl3Application(new InGameMenuStageTest(screenshotDir), config);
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
			header.setSkinType(SkinType.MUSIC_SELECT);
			header.setSourceResolution(Resolution.HD);
			header.setDestinationResolution(Resolution.HD);
			MusicSelector select = allocate(MusicSelector.class);
			set(select, MainState.class, "main", main);
			set(select, MainState.class, "skin", new MusicSelectSkin(header));
			set(main, MainController.class, "current", select);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			controller = new InGameMenuController(main, skins);
			state.setModeChangeListener(controller::onMenuModeChanged);
			overlay = new InGameMenuOverlay(main, controller);
			stage = overlay.stage();
			main.setInGameMenuHooks(stage, overlay::draw, controller::handleNavAction);
			state.openModal(false);
			overlay.draw();
			check(count("游玩设置") == 1 && count("随机与训练") == 1 && count("皮肤设置") == 1 && count("系统设置") == 1,
					"duplicate or missing menu entries");
			captureScreenshot("01-root-dashboard.png");
			click("游玩设置");
			check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS, "settings click");
			captureScreenshot("02-play-settings.png");

			// Phase 7F: SmoothSlider continuous drag on PLAY_SLIDER_HISPEED (instance survives drag without rebuild!)
			checkPlayHispeedSliderDrag(main);

			for (int i = 0; i < 14; i++) {
				controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
				overlay.draw();
			}
			ScrollPane scroll = (ScrollPane)stage.getScrollFocus();
			check(scroll.getScrollY() > 0f, "focus did not scroll");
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

			// Phase 7F: Dual-column 1-click direct cross-view switching without returning through ROOT!
			click("随机与训练");
			check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "1-click PLAY -> RANDOM_TRAINER");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:RANDOM_TRAINER");
			click("系统设置");
			check(controller.getCurrentView() == InGameMenuController.View.SYSTEM_SETTINGS, "1-click RANDOM_TRAINER -> SYSTEM_SETTINGS");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:SYSTEM_SETTINGS");
			click("自定义预设");
			check(controller.getCurrentView() == InGameMenuController.View.PRESETS, "1-click SYSTEM_SETTINGS -> PRESETS");
			checkNoClippedButtonsOrMissingGlyphs("DIRECT_SWITCH:PRESETS");
			controller.handleBackAction();
			overlay.draw();
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
					"single Back from direct-switched view returns to ROOT");

			// Wave 4: View.SYSTEM_SETTINGS across all 4 tabs + pending-restart banner (0 clipped buttons, 0 missing CJK glyphs)
			checkSystemSettingsStage(main, state);

			// Phase 7B-2 + 7F: View.RANDOM_TRAINER across SP/DP/POPN_9K/24K, zero-jump speed down (#690), slider drag, screenshots
			checkRandomTrainerStage(main, state, stageModel);

			click("皮肤设置");
			check(state.isDraggablePanelActive(), "missing floating skin panel");
			captureScreenshot("08-skin-settings-floating.png");
			float oldX = skins.getPanelX(), oldY = skins.getPanelY();
			Vector2 from = stage.stageToScreenCoordinates(new Vector2(oldX + 72, oldY + skins.getPanelHeight() - 24));
			check(stage.touchDown((int)from.x, (int)from.y, 0, 0), "title not draggable");
			stage.touchDragged((int)from.x + 76, (int)from.y + 22, 0);
			stage.touchUp((int)from.x + 76, (int)from.y + 22, 0, 0);
			check(skins.getPanelX() > oldX && skins.getPanelY() < oldY, "panel did not move");
			click("返回菜单");
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(), "bad return");
			state.close();
			overlay.drawEscAbortProgress(.55f, 1000);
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
		click("系统设置");
		check(controller.getCurrentView() == InGameMenuController.View.SYSTEM_SETTINGS, "system settings click");
		check(!state.isDraggablePanelActive(), "system settings must remain centered");
		SystemSettingsController sys = main.getSystemSettingsController();
		Resolution altRes = main.getConfig().getResolution() == Resolution.FULLHD ? Resolution.HD : Resolution.FULLHD;
		check(sys.setResolution(altRes), "stage pending restart resolution for banner verification");
		controller.markDirty();
		overlay.draw();
		check(count("撤销待重启") == 1, "pending-restart banner revert button must be visible");

		for (SystemSettingsController.Tab tab : SystemSettingsController.Tab.values()) {
			clickByName("SYSTEM_TAB_" + tab.name());
			check(sys.getActiveTab() == tab, "active tab switched to " + tab);
			check(count("撤销待重启") == 1, "pending-restart banner stays visible on tab " + tab);
			checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:" + tab.name());
		}

		click("撤销待重启");
		check(!sys.hasPendingRestartSettings(), "clicking 撤销待重启 clears pending restart settings");
		check(count("撤销待重启") == 0, "pending-restart banner dismissed after revert");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:reverted");

		clickByName("SYSTEM_TAB_AUDIO");
		check(sys.getActiveTab() == SystemSettingsController.Tab.AUDIO, "switched to AUDIO tab for screenshot");
		checkNoClippedButtonsOrMissingGlyphs("SYSTEM_SETTINGS:AUDIO_CLEAN");
		captureScreenshot("07-system-settings-audio.png");

		clickByName("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from SYSTEM_SETTINGS to ROOT");
	}

	private void checkRandomTrainerStage(MainController main, InGameMenuState state, BMSModel stageModel) {
		click("随机与训练");
		check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "random trainer click");
		check(!state.isDraggablePanelActive(), "random trainer must remain centered");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:initial");

		RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();

		// 1) SP MANUAL_FIXED: physical ESC cancels lane swap selection without leaving RANDOM_TRAINER (#514),
		//    then swap lane 0 <-> 2 (3214567) and MIRROR preset (7654321)
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_MANUAL");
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
		// Capture 03-random-trainer-sp-fixed.png with includeScratch ON (ivory white + cobalt blue + coral scratch disc!)
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		check(main.getPlayerConfig().getRandomTrainer().isIncludeScratch(), "includeScratch toggled ON");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_FIXED_SCRATCH");
		captureScreenshot("03-random-trainer-sp-fixed.png");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		check(!main.getPlayerConfig().getRandomTrainer().isIncludeScratch(), "includeScratch restored OFF");

		clickByNameScrolled("RT_PRESET_MIRROR");
		check("7654321".equals(RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(0))),
				"stage mirror preset persisted 7654321");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_MIRROR");

		// 2) CONSTRAINED_RANDOM: sameColor, lock slot 0, reroll preview
		clickByNameScrolled("RT_MODE_CONSTRAINED_RANDOM");
		clickByNameScrolled("RT_SAME_COLOR");
		clickByNameScrolled("RT_LOCK_0");
		clickByNameScrolled("RT_REROLL_PREVIEW");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:SP_CONSTRAINED");

		// 3) Training isolation banner & recovery: speed 95% -> banner visible -> capture 04 -> reset -> dismissed
		clickByNameScrolled("RT_SPEED_MINUS");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 95, "stage speed stepped to 95%");
		check(count("恢复默认训练") == 1, "training banner visible at 95% speed");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:TRAINING_SPEED_BANNER");
		captureScreenshot("04-random-trainer-training-banner.png");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(count("恢复默认训练") == 0, "training banner dismissed after RT_BANNER_RESET_TRAINING");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 100, "speed restored to 100%");

		// Continuous slider drag on RT_SPEED_TRACK: value changes smoothly & actor instance survives without rebuild!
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

		// Also CONSTRAINED_RANDOM + constrainedAsTraining -> banner visible -> banner reset dismisses it!
		clickByNameScrolled("RT_CONSTRAINED_TRAINING");
		check(count("恢复默认训练") == 1, "training banner visible for constrainedAsTraining");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:CONSTRAINED_TRAINING_BANNER");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(count("恢复默认训练") == 0, "training banner dismissed after clearing constrainedAsTraining");

		// 4) DP (BEAT_14K) 2P CONSTRAINED_RANDOM + D2 #690 zero-jump consecutive speed-down assertion!
		stageModel.setMode(Mode.BEAT_14K);
		overlay.draw();
		check(findVisibleByName("RT_SIDE_1P") != null && findVisibleByName("RT_SIDE_2P") != null,
				"DP 1P/2P side tabs visible after mode switch");
		clickByNameScrolled("RT_SIDE_2P");
		check(rt.getActiveSide() == 1, "switched to 2P tab");
		clickByNameScrolled("RT_MODE_CONSTRAINED_RANDOM");
		clickByNameScrolled("RT_LOCK_0");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:DP_2P_CONSTRAINED");
		captureScreenshot("05-random-trainer-dp-constrained.png");

		// D2 #690: scroll RT_SPEED_MINUS into view ONCE, then click TWICE at the EXACT SAME screen coordinates!
		Actor speedMinusBefore = scrollIntoView("RT_SPEED_MINUS");
		ScrollPane rtScroll = findEnclosingScrollPane(speedMinusBefore);
		check(rtScroll != null, "RT_SPEED_MINUS inside ScrollPane");
		float scrollBefore = rtScroll.getScrollY();
		Vector2 screenCenter = speedMinusBefore.localToScreenCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f));
		float stageYBefore = speedMinusBefore.localToStageCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f)).y;

		// Click #1 at fixed screen coordinates: 100% -> 95%
		check(stage.touchDown((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 1 down");
		check(stage.touchUp((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 1 up");
		overlay.draw();
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 95, "#690 click 1 -> 95%");
		check(count("恢复默认训练") == 1, "#690 alertBar training reset visible");
		float scrollAfter1 = rtScroll.getScrollY();
		float stageYAfter1 = speedMinusBefore.localToStageCoordinates(
				new Vector2(speedMinusBefore.getWidth() / 2f, speedMinusBefore.getHeight() / 2f)).y;
		check(Math.abs(scrollAfter1 - scrollBefore) < 0.5f,
				"#690 click 1 scroll jump: before=" + scrollBefore + " after=" + scrollAfter1);
		check(Math.abs(stageYAfter1 - stageYBefore) < 0.5f,
				"#690 click 1 button Y shift: before=" + stageYBefore + " after=" + stageYAfter1);
		check(findVisibleByName("RT_SPEED_MINUS") == speedMinusBefore,
				"#690 click 1 kept exact same RT_SPEED_MINUS actor instance (in-place update)");

		// Click #2 at EXACT SAME screen coordinates without re-scrolling: 95% -> 90%
		check(stage.touchDown((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 2 down");
		check(stage.touchUp((int) screenCenter.x, (int) screenCenter.y, 0, 0), "#690 click 2 up");
		overlay.draw();
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 90, "#690 click 2 -> 90%");
		float scrollAfter2 = rtScroll.getScrollY();
		check(Math.abs(scrollAfter2 - scrollBefore) < 0.5f,
				"#690 click 2 scroll jump: before=" + scrollBefore + " after=" + scrollAfter2);
		check(findVisibleByName("RT_SPEED_MINUS") == speedMinusBefore,
				"#690 click 2 kept exact same RT_SPEED_MINUS actor instance");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");

		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:DP_2P_MANUAL");

		// 5) POPN_9K staggered 9-color deck screenshot + 24K wrapping grid check
		stageModel.setMode(Mode.POPN_9K);
		overlay.draw();
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:POPN_9K_MANUAL");
		captureScreenshot("06-random-trainer-popn9k.png");

		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_MODE_MANUAL_FIXED");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:24K_MANUAL");

		// Restore BEAT_7K & reset all defaults
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_RESET_ALL");
		check(main.getPlayerConfig().getRandomTrainer().isDefaultInactive(), "RT_RESET_ALL restored default inactive");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:RESET_ALL");

		clickByName("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from RANDOM_TRAINER to ROOT");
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

	private void captureScreenshot(String filename) {
		if (screenshotDir == null) {
			return;
		}
		try {
			Files.createDirectories(screenshotDir);
			Gdx.gl.glClearColor(0.04f, 0.06f, 0.10f, 1f);
			Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
			overlay.draw();
			int w = Gdx.graphics.getBackBufferWidth();
			int h = Gdx.graphics.getBackBufferHeight();
			Pixmap raw = Pixmap.createFromFrameBuffer(0, 0, w, h);
			Pixmap flipped = new Pixmap(w, h, raw.getFormat());
			try {
				for (int y = 0; y < h; y++) {
					flipped.drawPixmap(raw, 0, y, 0, h - 1 - y, w, 1);
				}
				PixmapIO.writePNG(new FileHandle(screenshotDir.resolve(filename).toFile()), flipped);
			} finally {
				raw.dispose();
				flipped.dispose();
			}
		} catch (IOException e) {
			throw new AssertionError("Failed to write screenshot " + filename, e);
		}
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

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
