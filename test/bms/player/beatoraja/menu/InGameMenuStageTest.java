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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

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
import bms.player.beatoraja.PlaySide;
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
			set(select, MusicSelector.class, "config", player);
			set(select, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			set(main, MainController.class, "current", select);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			controller = new InGameMenuController(main, skins);
			registerStageDemoMod(controller.getModMenuRegistry());
			state.setModeChangeListener(controller::onMenuModeChanged);
			overlay = new InGameMenuOverlay(main, controller);
			stage = overlay.stage();
			main.setInGameMenuHooks(stage, overlay::draw, controller::handleNavAction);
			state.openModal(false);
			overlay.draw();
			check(count("游玩设置") == 1 && count("随机与训练") == 1 && count("皮肤设置") == 1 && count("系统设置") == 1,
					"duplicate or missing menu entries");
			captureScreenshot("dark-01-root-dashboard.png");
			click("游玩设置");
			check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS, "settings click");
			captureScreenshot("dark-02-play-settings.png");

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

			// Phase 7B-2 + 7F v2: View.RANDOM_TRAINER (#690, #780, #792, #793, #701/#703/#716 24K piano, SC/RANDOM+, Dark PNGs)
			checkRandomTrainerStage(main, state, stageModel, select);

			// Phase 7F v2: View.MODS list/detail + 1-layer ESC + Dual Theme (E Light) scroll preservation & Light PNGs!
			checkModsAndLightThemeStage(main, state, stageModel, skins);

			click("皮肤设置");
			check(state.isDraggablePanelActive(), "missing floating skin panel");
			captureScreenshot("dark-10-skin-settings-floating.png");
			float oldX = skins.getPanelX(), oldY = skins.getPanelY();
			Vector2 from = stage.stageToScreenCoordinates(new Vector2(oldX + 72, oldY + skins.getPanelHeight() - 24));
			check(stage.touchDown((int)from.x, (int)from.y, 0, 0), "title not draggable");
			stage.touchDragged((int)from.x + 76, (int)from.y + 22, 0);
			stage.touchUp((int)from.x + 76, (int)from.y + 22, 0, 0);
			check(skins.getPanelX() > oldX && skins.getPanelY() < oldY, "panel did not move");
			click("返回菜单");
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(), "bad return");
			state.close();

			// LIVE_PLAY_MENU real-Stage check: open -> draw -> 0 clipped -> 1-layer ESC peel -> close
			state.openLivePlayMenu(false);
			overlay.draw();
			check(state.isLivePlayMenu(), "LIVE_PLAY_MENU open on Stage");
			checkNoClippedButtonsOrMissingGlyphs("LIVE_PLAY_MENU:ROOT");
			click("随机与训练");
			check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "LIVE_PLAY_MENU -> RANDOM_TRAINER");
			checkNoClippedButtonsOrMissingGlyphs("LIVE_PLAY_MENU:RANDOM_TRAINER");
			main.toggleInGameMenu();
			overlay.draw();
			check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isLivePlayMenu(),
					"LIVE_PLAY_MENU ESC #1 returns to ROOT");
			main.toggleInGameMenu();
			overlay.draw();
			check(!state.isOpen(), "LIVE_PLAY_MENU ESC #2 closes cleanly");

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
		captureScreenshot("dark-09-system-settings.png");

		clickByName("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from SYSTEM_SETTINGS to ROOT");
	}

	private void checkRandomTrainerStage(MainController main, InGameMenuState state, BMSModel stageModel, MusicSelector select) throws Exception {
		click("随机与训练");
		check(controller.getCurrentView() == InGameMenuController.View.RANDOM_TRAINER, "random trainer click");
		check(!state.isDraggablePanelActive(), "random trainer must remain centered");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:initial");

		// Explicitly verify all 5 Toolbox CJK glyphs (正 鏡 乱 組 鎖) are rendered with real font glyphs!
		for (String[] tbBtn : new String[][] {
				{ "RT_PRESET_IDENTITY", "正" },
				{ "RT_PRESET_MIRROR", "鏡" },
				{ "RT_MODE_OFF", "乱" },
				{ "RT_TB_GROUP", "組" },
				{ "RT_TB_LOCK", "鎖" }
		}) {
			Actor a = findVisibleByName(tbBtn[0]);
			check(a instanceof TextButton, "missing toolbox button " + tbBtn[0]);
			TextButton b = (TextButton) a;
			check(b.getText().toString().contains(tbBtn[1]),
					tbBtn[0] + " expected glyph '" + tbBtn[1] + "' got '" + b.getText() + "'");
			checkFontGlyphs(b.getLabel().getStyle().font, tbBtn[1], "toolbox " + tbBtn[0]);
		}

		RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();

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
		captureScreenshot("dark-03-rt-7k-3617425.png");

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
		captureScreenshot("dark-04-rt-7k-lock-group.png");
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
		// Verify ASSIST_MODIFIER provenance badge displays "辅助 (RANDOM+)" & "仅亮辅助灯" (NOT "正常计分")!
		Label provBadge = findVisibleLabelContaining("辅助 (RANDOM+)");
		check(provBadge != null, "ASSIST_MODIFIER provenance badge must show '辅助 (RANDOM+)'");
		String provText = provBadge.getText().toString();
		check(provText.contains("仅亮辅助灯") && !provText.contains("正常计分"),
				"ASSIST_MODIFIER badge must show '仅亮辅助灯' and NOT '正常计分' (got: " + provText + ")");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:7K_SC_P1");
		captureScreenshot("dark-05-rt-7k-sc.png");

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

		// 3) Training isolation banner & recovery + RT_SPEED_TRACK continuous drag
		clickByNameScrolled("RT_SPEED_MINUS");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 95, "stage speed stepped to 95%");
		check(count("恢复默认训练") == 1, "training banner visible at 95% speed");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:TRAINING_SPEED_BANNER");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(count("恢复默认训练") == 0, "training banner dismissed after RT_BANNER_RESET_TRAINING");
		check(main.getPlayerConfig().getRandomTrainer().getTrainingSpeedPercent() == 100, "speed restored to 100%");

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
		check(count("恢复默认训练") == 1, "training banner visible for constrainedAsTraining");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:CONSTRAINED_TRAINING_BANNER");
		clickByNameScrolled("RT_BANNER_RESET_TRAINING");
		check(count("恢复默认训练") == 0, "training banner dismissed after clearing constrainedAsTraining");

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
		captureScreenshot("dark-06-rt-24k-piano.png");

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
		clickByNameScrolled("RT_RESET_ALL");
		check(main.getPlayerConfig().getRandomTrainer().isDefaultInactive(), "RT_RESET_ALL restored default inactive");
		checkNoClippedButtonsOrMissingGlyphs("RANDOM_TRAINER:RESET_ALL");

		clickByName("返回菜单");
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

	private void checkModsAndLightThemeStage(
			MainController main, InGameMenuState state, BMSModel stageModel, SkinSettingsController skins) {
		// 1) View.MODS list -> open detail -> capture Dark PNGs -> 1-layer ESC peel (detail -> MODS -> ROOT)
		click("MOD / 插件");
		check(controller.getCurrentView() == InGameMenuController.View.MODS, "clicked View.MODS");
		checkNoClippedButtonsOrMissingGlyphs("MODS:DARK_LIST");
		captureScreenshot("dark-07-mods-list.png");

		clickByNameScrolled("MOD_OPEN_stage.demo");
		check("stage.demo".equals(controller.getSelectedModId()), "opened stage.demo detail");
		checkNoClippedButtonsOrMissingGlyphs("MODS:DARK_DETAIL");
		captureScreenshot("dark-08-mods-detail.png");

		// 1-layer ESC peel: detail -> MODS list -> ROOT
		main.toggleInGameMenu();
		overlay.draw();
		check(controller.getCurrentView() == InGameMenuController.View.MODS && controller.getSelectedModId() == null,
				"ESC #1 from MOD detail returns to View.MODS list");

		// 2) Toggle Dark (F) -> Light (E) via MENU_THEME_TOGGLE and verify scrollY preservation + capture ALL 10 Light PNGs!
		click("游玩设置");
		for (int i = 0; i < 8; i++) {
			controller.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			overlay.draw();
		}
		ScrollPane playScroll = (ScrollPane) stage.getScrollFocus();
		float scrollBeforeTheme = playScroll.getScrollY();
		check(scrollBeforeTheme > 0f, "PLAY_SETTINGS scrolled before theme toggle");
		clickByName("MENU_THEME_TOGGLE");
		check(controller.isLightMenuTheme(), "MENU_THEME_TOGGLE switched to E Light theme");
		ScrollPane playScrollAfter = (ScrollPane) stage.getScrollFocus();
		check(Math.abs(playScrollAfter.getScrollY() - scrollBeforeTheme) < 1.5f,
				"theme toggle preserved PLAY_SETTINGS scrollY (before=" + scrollBeforeTheme
						+ ", after=" + playScrollAfter.getScrollY() + ")");
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:PLAY_SETTINGS");
		captureScreenshot("light-02-play-settings.png");

		// Light Root
		clickByName("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT, "returned to Light ROOT");
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:ROOT");
		captureScreenshot("light-01-root-dashboard.png");

		// Light Random Trainer: 7K 3617425, 7K 鎖+組, 7K+SC, 24K Piano
		click("随机与训练");
		RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		check(rt.applyLaneDigits(0, "3617425"), "light 7K 3617425");
		overlay.draw();
		settleActiveKeyDeck();
		verifyKeyDeckVisualOrderMatches("LIGHT_FRAME1_7K_3617425", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:RT_7K_3617425");
		captureScreenshot("light-03-rt-7k-3617425.png");

		int prevLightRandom = main.getPlayerConfig().getRandom();
		main.getPlayerConfig().setRandom(2); // RANDOM active for clean active 組+鎖 screenshot (#805)
		clickByNameScrolled("RT_TB_LOCK");
		clickByNameScrolled("RT_LANE_1");
		clickByNameScrolled("RT_TB_GROUP");
		verifyKeyDeckVisualOrderMatches("LIGHT_FRAME1_7K_LOCK_GROUP", new int[] { 2, 5, 0, 6, 3, 1, 4 });
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:RT_7K_LOCK_GROUP");
		captureScreenshot("light-04-rt-7k-lock-group.png");
		main.getPlayerConfig().setRandom(prevLightRandom);

		clickByNameScrolled("RT_PRESET_IDENTITY");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:RT_7K_SC");
		captureScreenshot("light-05-rt-7k-sc.png");
		clickByNameScrolled("RT_INCLUDE_SCRATCH");

		stageModel.setMode(Mode.KEYBOARD_24K);
		overlay.draw();
		clickByNameScrolled("RT_PRESET_IDENTITY");
		settleActiveKeyDeck();
		scrollToTop();
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:RT_24K_PIANO");
		captureScreenshot("light-06-rt-24k-piano.png");

		stageModel.setMode(Mode.BEAT_7K);
		overlay.draw();
		clickByNameScrolled("RT_RESET_ALL");

		// Light MODS list + detail
		click("MOD / 插件");
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:MODS_LIST");
		captureScreenshot("light-07-mods-list.png");
		clickByNameScrolled("MOD_OPEN_stage.demo");
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:MODS_DETAIL");
		captureScreenshot("light-08-mods-detail.png");

		// Light System Settings
		click("系统设置");
		clickByName("SYSTEM_TAB_AUDIO");
		checkNoClippedButtonsOrMissingGlyphs("LIGHT:SYSTEM_SETTINGS");
		captureScreenshot("light-09-system-settings.png");

		// Light Floating Skin Panel
		clickByName("返回菜单");
		click("皮肤设置");
		check(state.isDraggablePanelActive(), "light floating skin panel active");
		captureScreenshot("light-10-skin-settings-floating.png");
		click("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT, "returned from light skin panel to ROOT");

		// Switch back to F Dark before remaining stage checks
		clickByName("MENU_THEME_TOGGLE");
		check(!controller.isLightMenuTheme(), "restored F Dark theme");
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
		stats.put("state", new ModMenuRegistry.StatusValue("就绪", ModMenuRegistry.StatusTone.ACCENT));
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
				new ModMenuRegistry.ModItem("overlay", ModMenuRegistry.ItemType.TOGGLE, "启用显示", "", 0, 1, 1, "", List.of(), false, false, "IMMEDIATE"),
				new ModMenuRegistry.ModItem("opacity", ModMenuRegistry.ItemType.SLIDER, "透明度", "", 0.0, 1.0, 0.05, "", List.of(), false, false, "IMMEDIATE"),
				new ModMenuRegistry.ModItem("preset", ModMenuRegistry.ItemType.SELECT, "外观方案", "", 0, 0, 0, "",
						List.of(new ModMenuRegistry.SelectOption("clean", "简洁"), new ModMenuRegistry.SelectOption("full", "完整")),
						false, false, "NEXT_PLAY"),
				new ModMenuRegistry.ModItem("state", ModMenuRegistry.ItemType.STATUS, "运行状态", "", 0, 0, 0, "", List.of(), true, false, ""),
				new ModMenuRegistry.ModItem("reload", ModMenuRegistry.ItemType.ACTION, "重载配置", "", 0, 0, 0, "", List.of(), false, false, "IMMEDIATE"));
		registry.register(new ModMenuRegistry.RegisteredMod(
				"stage.demo", "Demo HUD 插件", "1.2.0", "独立面板",
				List.of(new ModMenuRegistry.ModGroup("g1", "核心设置", items)), backend, null));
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
			if (controller.isLightMenuTheme()) {
				Gdx.gl.glClearColor(0.88f, 0.91f, 0.95f, 1f);
			} else {
				Gdx.gl.glClearColor(0.04f, 0.06f, 0.10f, 1f);
			}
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
