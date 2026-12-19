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
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;

/**
 * Optional desktop regression, run with a GL context and a width/height pair.
 * Exercises real Scene2D layout and stage hits. No player files, window focus or sound device.
 */
public final class InGameMenuStageTest extends ApplicationAdapter {
	private InGameMenuOverlay overlay;
	private InGameMenuController controller;
	private Stage stage;

	public static void main(String[] args) {
		int width = args.length == 2 ? Integer.parseInt(args[0]) : 640;
		int height = args.length == 2 ? Integer.parseInt(args[1]) : 480;
		var config = new Lwjgl3ApplicationConfiguration();
		config.setTitle("Menu layout test");
		config.setInitialVisible(false);
		config.disableAudio(true);
		config.setWindowedMode(width, height);
		new Lwjgl3Application(new InGameMenuStageTest(), config);
		System.out.println("InGameMenuStageTest OK " + width + "x" + height);
	}

	@Override public void create() {
		Path tempDir = null;
		try {
			tempDir = Files.createTempDirectory("menu-stage-test-");
			MainController main = allocate(MainController.class);
			PlayerConfig player = new PlayerConfig();
			player.setId("MenuTest");
			InGameMenuState state = new InGameMenuState();
			set(main, MainController.class, "config", new Config());
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "inGameMenuState", state);
			setSystemConfigPath(main, tempDir.resolve("config_sys.json"));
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
			check(count("游玩设置") == 1 && count("皮肤设置") == 1 && count("系统设置") == 1, "duplicate or missing menu entries");
			click("游玩设置");
			check(controller.getCurrentView() == InGameMenuController.View.PLAY_SETTINGS, "settings click");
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
			controller.handleBackAction();
			overlay.draw();

			// Wave 4: View.SYSTEM_SETTINGS across all 4 tabs + pending-restart banner (0 clipped buttons, 0 missing CJK glyphs)
			checkSystemSettingsStage(main, state);

			click("皮肤设置");
			check(state.isDraggablePanelActive(), "missing floating skin panel");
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

		clickByName("返回菜单");
		check(controller.getCurrentView() == InGameMenuController.View.ROOT && state.isOpen(),
				"header back button returns from SYSTEM_SETTINGS to ROOT");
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
