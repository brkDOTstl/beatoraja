package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.nio.file.Path;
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
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.SkinImage;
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
		try {
			MainController main = allocate(MainController.class);
			PlayerConfig player = new PlayerConfig();
			player.setId("MenuTest");
			InGameMenuState state = new InGameMenuState();
			set(main, MainController.class, "config", new Config());
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "inGameMenuState", state);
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
			check(count("游玩设置") == 1 && count("皮肤设置") == 1, "duplicate menu entries");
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
			checkLaneBackdrop();
		} catch (Exception ex) {
			throw new AssertionError(ex);
		} finally {
			if (overlay != null) overlay.dispose();
			Gdx.app.exit();
		}
	}

	/** A skin may draw a lifted judge line and key lights before notes. DARK belongs below them. */
	private void checkLaneBackdrop() throws Exception {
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
			skin.prepare(player);
			batch.getProjectionMatrix().setToOrtho2D(0, 0, 1280, 720);
			int[] expected = new int[3];
			for (int level = 0; level <= 2; level++) {
				fx.playerConfig.getCoreVisualSettings().set(CoreVisualSettings.Tune.DARK, level);
				fx.timer.update();
				batch.begin();
				skin.drawAllObjects(batch, player);
				batch.end();
				int[] colors = {sampleRgb(444, 150), sampleRgb(444, 196), sampleRgb(465, 290)};
				if (level == 0) expected = colors;
				check(colors[0] != 0 && colors[1] != 0 && colors[2] != 0, "foreground lost");
				check(java.util.Arrays.equals(colors, expected), "DARK changed LIFT, judge line or note pixels");
				check(sampleRgb(505, 400) == sampleRgb(523, 400), "gap visible in the dark layer");
				check((level == 2) == (sampleRgb(505, 400) == 0), "opaque dark mode only at level 2");
			}
			player.executePlayHotkey(PlayHotkeyAction.ADJUST_NOTE_SIZE);
			hints.drawHint(System.nanoTime());
			check(!fx.main.isHotkeyMenuOpen() && !fx.input.isLiveMenuInput(), "inline feedback captured input");
		} finally {
			hints.dispose();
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
