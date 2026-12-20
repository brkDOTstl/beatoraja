package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;
import static bms.player.beatoraja.skin.SkinProperty.NUMBER_LANECOVER1;
import static bms.player.beatoraja.skin.SkinProperty.NUMBER_LANECOVER2;
import static bms.player.beatoraja.skin.SkinProperty.NUMBER_LIFT1;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_HIDDEN_COVER;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_LANECOVER;
import static bms.player.beatoraja.skin.SkinProperty.SLIDER_LANECOVER;
import static bms.player.beatoraja.skin.SkinProperty.TIMER_JUDGE_1P;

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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Json;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlayModeConfig.MouseScratchConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.play.AbstractGrooveGauge;
import bms.player.beatoraja.play.AbstractGrooveGauge.Gauge;
import bms.player.beatoraja.play.AbstractJudgeManager;
import bms.player.beatoraja.play.AutoJudgeCalibrator;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.ControlInputProcessor;
import bms.player.beatoraja.play.JudgeManager;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinHidden;
import bms.player.beatoraja.play.SkinJudge;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinImage;
import bms.player.beatoraja.skin.SkinObject;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinPropertyMapper;
import bms.player.beatoraja.skin.SkinSlider;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.skin.SkinVisualGroup;
import bms.player.beatoraja.skin.SkinVisualGroupClassifier;
import bms.player.beatoraja.skin.property.FloatProperty;
import bms.player.beatoraja.skin.property.FloatPropertyFactory;
import bms.player.beatoraja.skin.property.IntegerProperty;
import bms.player.beatoraja.skin.property.IntegerPropertyFactory;
import bms.player.beatoraja.song.SongData;

/**
 * Headless Wave 3 (`T571`) comprehensive regression suite covering:
 * <ol>
 *   <li>ESC abort default {@code 1000ms} &amp; custom value preservation.</li>
 *   <li>3rd bindable {@code FUNCTION} key (JSON compat, {@code KeyConfiguration} indices/2K projection, 1P/2P isolation, {@code LivePlayMenuInputFilter}).</li>
 *   <li>{@code FUNCTION} runtime controls ({@code ControlInputProcessor}: double-tap toggle, bidirectional scratch exclusion, direct {@code hiddenCover} adjust, battle 1P/2P isolation).</li>
 *   <li>{@code LIFT + SUDDEN+} dual-enable full-lane {@code 0-1000} &amp; schema v1-&gt;v2 migration.</li>
 *   <li>Configurable play hotkeys {@code 1-7 / 8-9 / 0} &amp; replay speed {@code 1-4} priority.</li>
 *   <li>LR2/IIDX unclamped {@link AutoJudgeCalibrator} (past {@code +-99ms}, outlier/BAD filtering).</li>
 *   <li>{@link SkinPropertyMapper} core-grouped visuals (strict BOMB vs HOLD split, translucent lane cover, {@code NO BLINK} vs {@code PGREAT FIX}).</li>
 *   <li>Separate {@link HotkeyMenuController} single backing storage, live-play 0-LN-drop, persistence failure visibility, and zero {@code SkinPropertyMapper} refs in {@code SkinSettings*}.</li>
 * </ol>
 */
public final class InGameMenuWave3ControlsAndVisualsTest {

	private static final long MS_TO_NS = 1_000_000L;
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1EscDefault1000AndCustomPreservation();
		testSection2ThirdBindableFunctionKeyAndKeyConfiguration();
		testSection3FunctionRuntimeControls();
		testSection4LiftSuddenDualEnableFullLaneAndSchemaV2Migration();
		testSection5ConfigurablePlayHotkeysAndReplaySpeedPriority();
		testPrePlayHotkeyStartGate();
		testSection6UnclampedAutoJudgeCalibration();
		testSection7CoreVisualGroupingBombHoldSplitTranslucentAndJudgeModes();
		testSection8HotkeyMenuSingleStorageLiveZeroLnDropAndPersistence();
		System.out.println("InGameMenuWave3ControlsAndVisualsTest PASSED (" + passedSections
				+ "/8 sections: ESC 1000ms default, FUNCTION key & KeyConfig 2K projection, "
				+ "FUNCTION runtime controls, LIFT+SUDDEN+ full-lane 0-1000 & schema v2 migration, "
				+ "configurable play hotkeys & replay 1-4 priority, unclamped AutoJudgeCalibrator, "
				+ "BOMB/HOLD split + translucent cover + NO BLINK/PGREAT FIX, "
				+ "HotkeyMenuController single storage + 0-LN-drop + persistence failure)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1EscDefault1000AndCustomPreservation() throws Exception {
		checkEq(1000L, EscHoldTracker.DEFAULT_ABORT_DURATION_MS, "EscHoldTracker default == 1000ms");
		checkEq(1000, PlayerConfig.ESC_ABORT_PRESS_DURATION_DEFAULT, "PlayerConfig default == 1000ms");
		checkEq(1000, PlaySettingKey.ESC_ABORT_PRESS_DURATION.defaultValue(), "PlaySettingKey default == 1000ms");
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(0L), "normalize(0) -> 1000ms");
		checkEq(1000L, EscHoldTracker.normalizeAbortDurationMs(-50L), "normalize(-50) -> 1000ms");
		checkEq(1800L, EscHoldTracker.normalizeAbortDurationMs(1800L), "normalize(1800) preserved");

		Path tempDir = Files.createTempDirectory("wave3-sec1-");
		try {
			// Legacy JSON without escAbortPressDuration -> loads as 1000
			Files.createDirectories(tempDir.resolve("legacy"));
			Files.writeString(tempDir.resolve("legacy").resolve("config_player.json"),
					"{\"id\":\"legacy\",\"name\":\"Legacy\"}", StandardCharsets.UTF_8);
			PlayerConfig legacy = PlayerConfig.readPlayerConfig(tempDir.toString(), "legacy", ControllerBackend.JINPUT);
			check(legacy != null, "legacy profile loaded");
			checkEq(1000, legacy.getEscAbortPressDuration(), "legacy JSON without escAbortPressDuration loads as 1000");

			// Stock profiles have no hierarchicalSettings and use a remaining-lane cover.
			Path old = Files.createDirectories(tempDir.resolve("stock"));
			Files.writeString(old.resolve("config_player.json"),
					"""
					{"mode7":{"playconfig":{"enablelift":true,"lift":0.2,"enablelanecover":true,"lanecover":0.25}}}
					""");
			var stock = PlayerConfig.readPlayerConfig(tempDir.toString(), "stock");
			var strict = PlayerConfig.readPlayerConfigStrict(tempDir.toString(), "stock", ControllerBackend.JINPUT);
			check(strict.isOk(), "strict loader accepts stock profile");
			for (var profile : new PlayerConfig[]{stock, strict.player()}) {
				checkFloat(.20f, profile.getMode7().getPlayconfig().getLanecover(), "stock cover migrated once");
				checkFloat(.20f, profile.getMode7().getBattle2PPlayconfig().getLanecover(), "first battle inherits migrated 1P");
			}
			check(PlayerConfig.writeWithResult(tempDir.toString(), stock), "stock round trip saved");
			var reload = PlayerConfig.readPlayerConfig(tempDir.toString(), "stock");
			checkFloat(.20f, reload.getMode7().getPlayconfig().fullLaneCoverAmount(), "new profile skips second conversion");
			PlayConfig standalone = new PlayConfig();
			standalone.setLanecover(.25f);
			standalone.setLift(.20f);
			standalone.setEnablelift(true);
			var restored = standalone.clone();
			restored.normalizeLaneCover(true);
			var json = new Json();
			restored = json.fromJson(PlayConfig.class, json.toJson(restored));
			restored.normalizeLaneCover(true);
			checkFloat(.20f, restored.getLanecover(), "replay units round-trip");
			checkFloat(.25f, standalone.getLanecover(), "raw legacy replay unchanged");
			standalone.setEnablelanecover(false);
			standalone.normalizeLaneCover(true);
			checkFloat(0f, standalone.fullLaneCoverAmount(), "disabled legacy SUDDEN+ is invisible");
			standalone.setEnablelanecover(true);
			checkFloat(.20f, standalone.fullLaneCoverAmount(), "disabled legacy SUDDEN+ is converted once");

			// Explicit custom values 1800 and 750 preserved verbatim!
			for (int custom : new int[] { 1800, 750 }) {
				String id = "custom" + custom;
				Files.createDirectories(tempDir.resolve(id));
				Files.writeString(tempDir.resolve(id).resolve("config_player.json"),
						"{\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"escAbortPressDuration\":" + custom + "}",
						StandardCharsets.UTF_8);
				PlayerConfig loaded = PlayerConfig.readPlayerConfig(tempDir.toString(), id, ControllerBackend.JINPUT);
				check(loaded != null, "custom profile loaded: " + custom);
				checkEq(custom, loaded.getEscAbortPressDuration(), "custom escAbortPressDuration preserved: " + custom);
			}
		} finally {
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2ThirdBindableFunctionKeyAndKeyConfiguration() throws Exception {
		// 1. Old config_player.json without "function" deserializes cleanly with -1 / null and preserves all lane/START/SELECT indices
		Path tempDir = Files.createTempDirectory("wave3-sec2-");
		try {
			Files.createDirectories(tempDir.resolve("oldkey"));
			String oldJson = """
					{
					  "id": "oldkey",
					  "name": "OldKey",
					  "mode7": {
					    "keyboard": {
					      "keys": [54, 47, 52, 32, 31, 34, 50, 59, 129],
					      "start": 45,
					      "select": 51
					    },
					    "controller": [
					      { "name": "Pad1", "keys": [0, 1, 2, 3, 4, 5, 6, 7, 8], "start": 9, "select": 10 }
					    ],
					    "midi": { "start": { "type": "NOTE", "value": 60 }, "select": { "type": "NOTE", "value": 61 } }
					  }
					}
					""";
			Files.writeString(tempDir.resolve("oldkey").resolve("config_player.json"), oldJson, StandardCharsets.UTF_8);
			PlayerConfig loaded = PlayerConfig.readPlayerConfig(tempDir.toString(), "oldkey", ControllerBackend.JINPUT);
			check(loaded != null, "old key config loaded");
			PlayModeConfig m7 = loaded.getMode7();
			checkEq(-1, m7.getKeyboardConfig().getFunction(), "KeyboardConfig.function defaults to -1");
			checkEq(-1, m7.getKeyboardConfig().getMouseScratchConfig().getFunction(), "MouseScratchConfig.function defaults to -1");
			checkEq(-1, m7.getController()[0].getFunction(), "ControllerConfig.function defaults to -1");
			checkEq(null, m7.getMidiConfig().getFunction(), "MidiConfig.function defaults to null");
			checkEq(45, m7.getKeyboardConfig().getStart(), "existing START untouched");
			checkEq(51, m7.getKeyboardConfig().getSelect(), "existing SELECT untouched");
			checkEq(54, m7.getKeyboardConfig().getKeyAssign()[0], "existing lane 0 untouched");
			checkEq(9, m7.getController()[0].getStart(), "controller START untouched");
			checkEq(10, m7.getController()[0].getSelect(), "controller SELECT untouched");
		} finally {
			deleteTree(tempDir);
		}

		// 2. KeyConfiguration exposes "FUNCTION" (-3) at end of every mode without shifting any lane/START/SELECT index
		String[][] keyNames = (String[][]) getStaticField(KeyConfiguration.class, "KEYS");
		int[][] keyAssigns = (int[][]) getStaticField(KeyConfiguration.class, "KEYSA");
		checkEq(keyNames.length, keyAssigns.length, "KEYSA and KEYSA_ASSIGN mode count match");
		for (int m = 0; m < keyNames.length; m++) {
			String[] names = keyNames[m];
			int[] assigns = keyAssigns[m];
			checkEq(names.length, assigns.length, "mode " + m + " names/assigns length match");
			int last = names.length - 1;
			checkEq("FUNCTION", names[last], "mode " + m + " last entry is FUNCTION");
			checkEq(-3, assigns[last], "mode " + m + " FUNCTION assign index is -3");
			checkEq("SELECT", names[last - 1], "mode " + m + " SELECT precedes FUNCTION");
			checkEq(-2, assigns[last - 1], "mode " + m + " SELECT assign index unchanged (-2)");
			checkEq("START", names[last - 2], "mode " + m + " START precedes SELECT");
			checkEq(-1, assigns[last - 2], "mode " + m + " START assign index unchanged (-1)");
		}

		// Bind + delete FUNCTION for Keyboard, Controller, MouseScratch, MIDI via KeyConfiguration methods!
		PlayerConfig kcPlayer = new PlayerConfig();
		PlayModeConfig pm7 = kcPlayer.getMode7();
		KeyConfiguration keyConfig = allocate(KeyConfiguration.class);
		set(keyConfig, KeyConfiguration.class, "pc", pm7);
		set(keyConfig, KeyConfiguration.class, "keyboardConfig", pm7.getKeyboardConfig());
		set(keyConfig, KeyConfiguration.class, "controllerConfigs", pm7.getController());
		set(keyConfig, KeyConfiguration.class, "midiconfig", pm7.getMidiConfig());
		set(keyConfig, KeyConfiguration.class, "mode", 1); // 7K
		set(keyConfig, KeyConfiguration.class, "cursorpos", keyNames[1].length - 1); // FUNCTION (-3)

		pm7.getController()[0].setName("Pad1");
		Method getKbKey = KeyConfiguration.class.getDeclaredMethod("getKeyboardKeyAssign", int.class);
		getKbKey.setAccessible(true);
		Method getCtrlKey = KeyConfiguration.class.getDeclaredMethod("getControllerKeyAssign", int.class, int.class);
		getCtrlKey.setAccessible(true);
		Method assignCtrl = KeyConfiguration.class.getDeclaredMethod(
				"assignController", ControllerConfig[].class, int.class, String.class, int.class,
				java.util.function.IntConsumer.class, int.class);
		assignCtrl.setAccessible(true);
		Method deleteKey = KeyConfiguration.class.getDeclaredMethod("deleteKeyAssign", int.class);
		deleteKey.setAccessible(true);

		// Bind FUNCTION (-3) on Controller via real KeyConfiguration.assignController, plus Keyboard/MouseScratch/MIDI
		int assignedSlot = (Integer) assignCtrl.invoke(null, pm7.getController(), -3, "Pad1", 11,
				(java.util.function.IntConsumer) i -> {}, 0);
		checkEq(0, assignedSlot, "assignController bound FUNCTION (-3) to slot 0");
		checkEq(11, getCtrlKey.invoke(keyConfig, 0, -3), "getControllerKeyAssign(0, -3) == 11");

		pm7.getKeyboardConfig().setFunction(Keys.SPACE);
		checkEq(Keys.SPACE, getKbKey.invoke(keyConfig, -3), "getKeyboardKeyAssign(-3) == SPACE");

		pm7.getKeyboardConfig().getMouseScratchConfig().setFunction(0);
		checkEq(0, pm7.getKeyboardConfig().getMouseScratchConfig().getFunction(),
				"MouseScratch FUNCTION bound");
		pm7.getMidiConfig().setFunction(new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 64));
		check(pm7.getMidiConfig().getFunction() != null && pm7.getMidiConfig().getFunction().value == 64,
				"MIDI FUNCTION bound");

		// Delete via KeyConfiguration.deleteKeyAssign(-3) clears ALL 4 device FUNCTION bindings!
		deleteKey.invoke(keyConfig, -3);
		checkEq(-1, pm7.getKeyboardConfig().getFunction(), "resetKeyAssign(-3) clears keyboard FUNCTION");
		checkEq(-1, pm7.getKeyboardConfig().getMouseScratchConfig().getFunction(), "resetKeyAssign(-3) clears mouseScratch FUNCTION");
		checkEq(-1, pm7.getController()[0].getFunction(), "resetKeyAssign(-3) clears controller FUNCTION");
		checkEq(null, pm7.getMidiConfig().getFunction(), "resetKeyAssign(-3) clears MIDI FUNCTION");

		// Verify KeyConfiguration.drawLegacyView syncs shape.setProjectionMatrix(sprite.getProjectionMatrix()) (2K/4K fix)
		String kcSrc = Files.readString(Path.of("src/bms/player/beatoraja/config/KeyConfiguration.java"), StandardCharsets.UTF_8);
		check(kcSrc.contains("shape.setProjectionMatrix(sprite.getProjectionMatrix())"),
				"KeyConfiguration syncs shape.setProjectionMatrix(sprite.getProjectionMatrix())");

		// 3. BMSPlayerInputProcessor: strict 1P/2P functionChanged/isFunctionPressed isolation, resetStartSelect, and LivePlayMenuInputFilter
		PlayerConfig pcfg = new PlayerConfig();
		KeyboardConfig kb = pcfg.getMode7().getKeyboardConfig();
		kb.setFunction(Keys.E);
		BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(kb);
		input.setKeyboardConfig(kb);

		input.functionChanged(0, true);
		check(input.isFunctionPressed(0), "1P controller FUNCTION pressed");
		check(!input.isFunctionPressed(1), "2P controller FUNCTION isolated from 1P");
		input.functionChanged(1, true);
		check(input.isFunctionPressed(0) && input.isFunctionPressed(1), "both 1P & 2P FUNCTION independent");
		input.functionChanged(0, false);
		check(!input.isFunctionPressed(0) && input.isFunctionPressed(1), "releasing 1P keeps 2P pressed");

		input.resetStartSelect();
		check(!input.isFunctionPressed(0) && !input.isFunctionPressed(1) && !input.isFunctionPressed(),
				"resetStartSelect resets FUNCTION on all sides");

		check(input.isActivePlayKey(Keys.E, false), "isActivePlayKey(functionKey, false) == true");
		InGameMenuState.LivePlayMenuInputFilter filter = new InGameMenuState.LivePlayMenuInputFilter(
				new com.badlogic.gdx.InputAdapter() {
					@Override public boolean keyDown(int keycode) { return true; }
				},
				input, () -> true, () -> false);
		check(!filter.keyDown(Keys.E), "LivePlayMenuInputFilter blocks FUNCTION key during LIVE_PLAY_MENU");

		passedSections++;
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3FunctionRuntimeControls() throws Exception {
		Wave3PlayFixture fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, true);
		AtomicLong fakeNow = new AtomicLong(10_000L * MS_TO_NS);
		setControlNanoClock(fx.control, fakeNow);

		// Start with HIDDEN OFF, LIFT ON, LANECOVER ON
		fx.laneRenderer.setEnableHidden(false);
		fx.laneRenderer.setHiddenCover(0.15f);
		fx.laneRenderer.setEnableLift(true);
		fx.laneRenderer.setLiftRegion(0.12f);
		fx.laneRenderer.setEnableLanecover(true);
		fx.laneRenderer.setLanecover(0.20f);
		fx.playerConfig.getCoreVisualSettings().setLaneCoverAlpha(0.65f);

		// 1. Clean double-tap FUNCTION within 500ms toggles HIDDEN ON, second double-tap toggles HIDDEN OFF
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(40L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input(); // clean tap 1 release
		check(!fx.laneRenderer.isEnableHidden(), "single tap does NOT toggle HIDDEN");

		fakeNow.addAndGet(200L * MS_TO_NS);
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(40L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input(); // clean tap 2 release (<500ms)
		check(fx.laneRenderer.isEnableHidden(), "clean double-tap FUNCTION toggles HIDDEN ON");

		// Reset HIDDEN OFF for scratch tests
		fx.laneRenderer.setEnableHidden(false);
		fakeNow.addAndGet(1000L * MS_TO_NS);

		// 2. Scratch-adjust gesture exclusion Direction A:
		//    Hold FUNCTION + move analog scratch -> release -> clean tap FUNCTION within 500ms MUST NOT toggle HIDDEN!
		float hiddenBefore = fx.laneRenderer.getHiddenCover();
		float liftBefore = fx.laneRenderer.getLiftRegion();
		float lcBefore = fx.laneRenderer.getLanecover();
		int durBefore = fx.laneRenderer.getDuration();
		float hsBefore = fx.laneRenderer.getHispeed();

		fx.input.functionChanged(0, true); fx.control.input();
		fx.input.setAnalogState(7, true, 0f); fx.input.resetAnalogInput(7);
		fx.input.setAnalogState(7, true, 0.025f); // analog scratch ticks while holding FUNCTION
		fakeNow.addAndGet(50L * MS_TO_NS);
		fx.control.input();
		float hiddenAfterAnalog = fx.laneRenderer.getHiddenCover();
		check(Math.abs(hiddenAfterAnalog - hiddenBefore) > 1e-5f,
				"FUNCTION + analog scratch directly adjusts hiddenCover even while HIDDEN is OFF");
		check(!fx.laneRenderer.isEnableHidden(), "FUNCTION + analog scratch does NOT auto-enable HIDDEN");
		// Simultaneously with LIFT ON and LANECOVER ON: ALL other settings remain 100% UNCHANGED!
		checkFloat(liftBefore, fx.laneRenderer.getLiftRegion(), "LIFT height 100% unchanged");
		check(fx.laneRenderer.isEnableLift(), "enableLift 100% unchanged");
		checkFloat(lcBefore, fx.laneRenderer.getLanecover(), "LANECOVER height 100% unchanged");
		check(fx.laneRenderer.isEnableLanecover(), "enableLanecover 100% unchanged");
		checkEq(durBefore, fx.laneRenderer.getDuration(), "duration (GN) 100% unchanged");
		checkFloat(hsBefore, fx.laneRenderer.getHispeed(), "hispeed 100% unchanged");
		checkFloat(0.65f, fx.playerConfig.getCoreVisualSettings().getLaneCoverAlpha(), "laneCoverAlpha 100% unchanged");

		// Release FUNCTION after scratch adjust, then tap FUNCTION within 200ms -> MUST NOT toggle HIDDEN!
		fx.input.functionChanged(0, false); fx.control.input();
		fakeNow.addAndGet(150L * MS_TO_NS);
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(40L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input();
		check(!fx.laneRenderer.isEnableHidden(),
				"Direction A: scratch-adjust hold followed by tap within 500ms MUST NOT toggle HIDDEN");

		// 3. Scratch-adjust gesture exclusion Direction B:
		//    Clean tap FUNCTION -> press FUNCTION within 500ms + move DIGITAL scratch -> release MUST NOT toggle HIDDEN!
		fakeNow.addAndGet(1000L * MS_TO_NS);
		fx.input.setAnalogState(7, false, 0f);
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(40L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input(); // clean tap 1
		fakeNow.addAndGet(120L * MS_TO_NS);
		fx.input.functionChanged(0, true); fx.control.input(); // press 2 within 500ms
		float hiddenBeforeDigital = fx.laneRenderer.getHiddenCover();
		fx.input.setKeyState(7, true, 5000L);
		fakeNow.addAndGet(80L * MS_TO_NS);
		fx.control.input();
		float hiddenAfterDigital = fx.laneRenderer.getHiddenCover();
		check(Math.abs(hiddenAfterDigital - hiddenBeforeDigital) > 1e-5f,
				"FUNCTION + digital scratch directly adjusts hiddenCover");
		fx.input.setKeyState(7, false, 6000L);
		fx.input.functionChanged(0, false); fx.control.input(); // release press 2
		check(!fx.laneRenderer.isEnableHidden(),
				"Direction B: clean tap followed by scratch-adjust hold within 500ms MUST NOT toggle HIDDEN");

		// 4. Battle 1P/2P isolation: 1P FUNCTION only affects 1P LaneRenderer, NEVER 2P!
		boolean p2HiddenBefore = fx.battle2PLaneRenderer.isEnableHidden();
		float p2HiddenValBefore = fx.battle2PLaneRenderer.getHiddenCover();
		fakeNow.addAndGet(1000L * MS_TO_NS);
		// 1P double-tap toggles 1P HIDDEN ON, 2P untouched!
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(30L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input();
		fakeNow.addAndGet(100L * MS_TO_NS);
		fx.input.functionChanged(0, true); fx.control.input();
		fakeNow.addAndGet(30L * MS_TO_NS);
		fx.input.functionChanged(0, false); fx.control.input();
		check(fx.laneRenderer.isEnableHidden(), "1P HIDDEN toggled ON");
		checkEq(p2HiddenBefore, fx.battle2PLaneRenderer.isEnableHidden(), "2P enableHidden untouched by 1P FUNCTION");
		checkFloat(p2HiddenValBefore, fx.battle2PLaneRenderer.getHiddenCover(), "2P hiddenCover untouched by 1P FUNCTION");

		passedSections++;
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4LiftSuddenDualEnableFullLaneAndSchemaV2Migration() throws Exception {
		Wave3PlayFixture fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, false);
		LaneRenderer lr = fx.laneRenderer;

		// 1. Exact reference sequence with both enableLift=true & enableLanecover=true:
		lr.setEnableLift(true);
		lr.setEnableLanecover(true);
		lr.setLiftRegion(0.100f);
		lr.setLanecover(0.200f);
		checkFloat(0.100f, lr.getLiftRegion(), "start L=0.100");
		checkFloat(0.200f, lr.getLanecover(), "start S=0.200");

		// Step 1: setLiftRegion(0.150f) -> L=0.150, S=0.150 (visible 700)
		lr.setLiftRegion(0.150f);
		checkFloat(0.150f, lr.getLiftRegion(), "step 1 L=0.150");
		checkFloat(0.150f, lr.getLanecover(), "step 1 S=0.150");
		checkEq(150, evalIntProp(NUMBER_LIFT1, fx.player), "NUMBER_LIFT1 == 150");
		checkEq(150, evalIntProp(NUMBER_LANECOVER1, fx.player), "NUMBER_LANECOVER1 == 150");

		// Step 2: setLiftRegion(0.500f) -> L=0.500, S=0.000 (visible 500, enableLanecover stays true!)
		lr.setLiftRegion(0.500f);
		checkFloat(0.500f, lr.getLiftRegion(), "step 2 L=0.500");
		checkFloat(0.000f, lr.getLanecover(), "step 2 S=0.000");
		check(lr.isEnableLanecover(), "step 2 isEnableLanecover() stays true at S=0");
		checkEq(500, evalIntProp(NUMBER_LIFT1, fx.player), "NUMBER_LIFT1 == 500");
		checkEq(0, evalIntProp(NUMBER_LANECOVER1, fx.player), "NUMBER_LANECOVER1 == 0");

		// Step 3: setLiftRegion(0.150f) -> L=0.150, S=0.150 (visible 700, reversible clipping-debt repayment)
		lr.setLiftRegion(0.150f);
		checkFloat(0.150f, lr.getLiftRegion(), "step 3 L=0.150");
		checkFloat(0.150f, lr.getLanecover(), "step 3 S=0.150");
		checkEq(150, evalIntProp(NUMBER_LIFT1, fx.player), "NUMBER_LIFT1 == 150");
		checkEq(150, evalIntProp(NUMBER_LANECOVER1, fx.player), "NUMBER_LANECOVER1 == 150");
		checkEq(150, evalIntProp(NUMBER_LANECOVER2, fx.player), "NUMBER_LANECOVER2 == 150");

		// 2. Direct setLanecover(0.0f) allows S==0 (NO 42 floor, NO auto-off!), setLanecover(0.95f) with L=0.50 clamps to 0.50
		lr.setLanecover(0.0f);
		checkFloat(0.0f, lr.getLanecover(), "direct setLanecover(0.0f) allows exact 0.0 (no 42 floor)");
		check(lr.isEnableLanecover(), "setLanecover(0.0f) does NOT auto-off enableLanecover");
		lr.setLiftRegion(0.50f);
		lr.setLanecover(0.95f);
		checkFloat(0.50f, lr.getLanecover(), "setLanecover(0.95f) with L=0.50 clamps to 0.50 (L + S <= 1.0)");

		// 3. Vanilla speed/GN/BPM lock + SLIDER_LANECOVER direct S_full
		lr.setLiftRegion(0.20f);
		lr.setLanecover(0.20f); // S_full = 0.20, remaining = 1 - 0.20 = 0.80 -> effective ratio = 0.20 / 0.80 = 0.25!
		checkFloat(0.25f, lr.getEffectiveLanecoverRatio(), "getEffectiveLanecoverRatio() == S_full / (1 - L) == 0.25");
		lr.setDuration(500);
		lr.resetHispeed(120.0);
		checkEq(500, lr.getCurrentDuration(), "resetHispeed preserves exact visible duration (currentduration == 500)");
		float liftedSpeed = lr.getHispeed();
		lr.setEnableLift(false);
		check(lr.getHispeed() > liftedSpeed, "turning off LIFT recalculates fixed high speed");
		lr.setEnableLift(true);
		checkFloat(liftedSpeed, lr.getHispeed(), "LIFT round-trip preserves the fixed duration");
		for (int id : new int[]{14, 15, 316}) {
			var number = IntegerPropertyFactory.getIntegerProperty(id);
			checkEq(200, number.get(fx.player), "absolute SUDDEN+ #" + id);
			lr.setEnableLanecover(false);
			checkEq(0, number.get(fx.player), "disabled SUDDEN+ #" + id);
			lr.setEnableLanecover(true);
		}
		FloatProperty sliderProp = FloatPropertyFactory.getRateProperty(SLIDER_LANECOVER);
		check(sliderProp != null, "SLIDER_LANECOVER rate property exists");
		checkFloat(0.20f, sliderProp.get(fx.player),
				"FloatPropertyFactory(SLIDER_LANECOVER) returns S_full directly without double-multiplying (1-L)");

		// Interactive edits must persist the compensated pair at the same layer, never in the parent.
		var r = fx.main.createSettingsResolver();
		Mode mode = Mode.BEAT_7K;
		var layer = SettingTier.MODE;
		r.set(PlaySettingKey.ENABLE_LIFT, true, layer, mode, null);
		r.set(PlaySettingKey.ENABLE_LANECOVER, true, layer, mode, null);
		r.set(PlaySettingKey.LIFT, .10f, layer, mode, null);
		r.set(PlaySettingKey.LANECOVER, .20f, layer, mode, null);
		for (float[] pair : new float[][]{{.15f,.15f}, {.50f,0f}, {.15f,.15f}}) {
			var resolver = fx.main.createSettingsResolver();
			resolver.adjust(PlaySettingKey.LIFT, pair[0], SettingTier.SESSION, mode, null);
			var config = resolver.resolvePlayConfig(mode, null);
			checkFloat(pair[1], config.getLanecover(), "same-layer S compensation");
			fx.player.refreshAllLivePlaySettingsFromMenu();
			checkFloat(pair[1], lr.getLanecover(), "profile refresh never consumes S twice");
			checkFloat(.20f, fx.playerConfig.getMode7().getPlayconfig().getLanecover(), "parent S unchanged");
		}
		r.undoSession(mode);
		fx.player.refreshAllLivePlaySettingsFromMenu();
		checkFloat(.20f, lr.getLanecover(), "undo both trial values");
		var toggle = LaneRenderer.class.getDeclaredMethod("toggleCoverFromStart");
		toggle.setAccessible(true);
		toggle.invoke(lr);
		lr.setLiftRegion(.15f);
		toggle.invoke(lr);
		checkFloat(.15f, lr.getLanecover(), "adjusting LIFT behind hidden cover preserves window");

		// 4. Schema v1 -> v2 migration
		checkEq(2, HierarchicalSettingsConfig.CURRENT_SCHEMA_VERSION, "CURRENT_SCHEMA_VERSION == 2");
		Json json = new Json();
		json.setIgnoreUnknownFields(true);

		PlayerConfig scoped = new PlayerConfig();
		var layers = scoped.getHierarchicalSettings();
		layers.setSchemaVersion(1);
		var mode7 = scoped.getMode7().getPlayconfig();
		mode7.setLift(.20f);
		mode7.setEnablelift(true);
		var skinLayer = layers.getOrCreateSkin(Mode.BEAT_7K, "skin/local.json").getValues();
		skinLayer.set(PlaySettingKey.LANECOVER, .50f);
		var baseline = layers.getGlobal();
		baseline.set(PlaySettingKey.LANECOVER, .30f);
		baseline.set(PlaySettingKey.LIFT, .50f);
		baseline.set(PlaySettingKey.ENABLE_LIFT, true);
		layers.getPreset(0).setValues(baseline.copy());
		scoped.validate();
		scoped.validate();
		checkFloat(.40f, (Float)skinLayer.get(PlaySettingKey.LANECOVER), "skin inherits lift, migrates its own S once");
		checkFloat(.15f, (Float)baseline.get(PlaySettingKey.LANECOVER), "global cover converted once");
		checkFloat(.15f, (Float)layers.getPreset(0).getValues().get(PlaySettingKey.LANECOVER), "preset cover converted once");

		// Case 4a: schemaVersion=1 with enableLift=true, lift=0.2, enableLanecover=true, lanecover=0.25 -> migrates ONCE to 0.20 & schemaVersion=2!
		String v1DualJson = """
				{
				  "id": "v1dual",
				  "mode7": {
				    "playconfig": {
				      "enablelift": true,
				      "lift": 0.2,
				      "enablelanecover": true,
				      "lanecover": 0.25
				    }
				  },
				  "hierarchicalSettings": {
				    "schemaVersion": 1
				  }
				}
				""";
		PlayerConfig v1Dual = json.fromJson(PlayerConfig.class, v1DualJson);
		v1Dual.validate();
		checkEq(2, v1Dual.getHierarchicalSettings().getSchemaVersion(), "schemaVersion bumped 1 -> 2");
		checkFloat(0.20f, v1Dual.getMode7().getPlayconfig().getLanecover(),
				"v1->v2 migrated lanecover 0.25 * (1 - 0.2) = 0.20");
		// Calling validate() a second time MUST NOT migrate again!
		v1Dual.validate();
		checkFloat(0.20f, v1Dual.getMode7().getPlayconfig().getLanecover(), "migration runs ONCE (idempotent)");

		// Case 4b: enableLift=false stays bit-identical
		String v1NoLiftJson = """
				{
				  "id": "v1nolift",
				  "mode7": {
				    "playconfig": {
				      "enablelift": false,
				      "lift": 0.2,
				      "enablelanecover": true,
				      "lanecover": 0.25
				    }
				  },
				  "hierarchicalSettings": {
				    "schemaVersion": 1
				  }
				}
				""";
		PlayerConfig v1NoLift = json.fromJson(PlayerConfig.class, v1NoLiftJson);
		v1NoLift.validate();
		checkEq(2, v1NoLift.getHierarchicalSettings().getSchemaVersion(), "v1NoLift schemaVersion bumped to 2");
		checkFloat(0.25f, v1NoLift.getMode7().getPlayconfig().getLanecover(), "enableLift=false stays bit-identical (0.25)");

		// Case 4c: future schemaVersion=99 left untouched!
		String v99Json = """
				{
				  "id": "v99",
				  "mode7": {
				    "playconfig": {
				      "enablelift": true,
				      "lift": 0.2,
				      "enablelanecover": true,
				      "lanecover": 0.25
				    }
				  },
				  "hierarchicalSettings": {
				    "schemaVersion": 99
				  }
				}
				""";
		PlayerConfig v99 = json.fromJson(PlayerConfig.class, v99Json);
		v99.validate();
		checkEq(99, v99.getHierarchicalSettings().getSchemaVersion(), "schemaVersion=99 left untouched");
		checkFloat(0.25f, v99.getMode7().getPlayconfig().getLanecover(), "schemaVersion=99 values left untouched");

		passedSections++;
	}

	// ---- Section 5 -----------------------------------------------------------------------------

	private static void bindAlternateActions(PlayHotkeyConfig hotkeys) {
		hotkeys.setAction(0, PlayHotkeyAction.TOGGLE_HOTKEY_MENU);
		hotkeys.setAction(1, PlayHotkeyAction.TOGGLE_LANECOVER);
		hotkeys.setAction(2, PlayHotkeyAction.TOGGLE_LIFT);
		hotkeys.setAction(3, PlayHotkeyAction.TOGGLE_HIDDEN);
		hotkeys.setAction(4, PlayHotkeyAction.TOGGLE_AUTO_JUDGE_CALIBRATION);
		hotkeys.setAction(5, PlayHotkeyAction.CYCLE_TRANSLUCENT_LANECOVER);
		hotkeys.setAction(6, PlayHotkeyAction.TOGGLE_NO_BLINK);
		hotkeys.setAction(7, PlayHotkeyAction.TOGGLE_PGREAT_FIX);
	}

	private static void testSection5ConfigurablePlayHotkeysAndReplaySpeedPriority() throws Exception {
		// 1. Default PlayHotkeyConfig slots & JSON round-trip
		PlayHotkeyConfig hk = new PlayHotkeyConfig();
		checkEq(PlayHotkeyAction.ADJUST_LANE_POSITION, hk.getAction(1), "default 1 = ADJUST_LANE_POSITION");
		checkEq(PlayHotkeyAction.ADJUST_LANE_SCALE, hk.getAction(2), "default 2 = ADJUST_LANE_SCALE");
		checkEq(PlayHotkeyAction.ADJUST_JUDGE_POSITION, hk.getAction(3), "default 3 = ADJUST_JUDGE_POSITION");
		checkEq(PlayHotkeyAction.ADJUST_NOTE_SIZE, hk.getAction(4), "default 4 = ADJUST_NOTE_SIZE");
		checkEq(PlayHotkeyAction.CYCLE_DARK, hk.getAction(5), "default 5 = CYCLE_DARK");
		checkEq(PlayHotkeyAction.ADJUST_BOMB, hk.getAction(6), "default 6 = ADJUST_BOMB");
		checkEq(PlayHotkeyAction.ADJUST_BEAM, hk.getAction(7), "default 7 = ADJUST_BEAM");
		checkEq(PlayHotkeyAction.JUDGE_TIMING_MINUS, hk.getAction(8), "default 8 = JUDGE_TIMING_MINUS");
		checkEq(PlayHotkeyAction.JUDGE_TIMING_PLUS, hk.getAction(9), "default 9 = JUDGE_TIMING_PLUS");
		checkEq(PlayHotkeyAction.TOGGLE_AUTO_JUDGE_CALIBRATION, hk.getAction(0), "default 0 = TOGGLE_AUTO_JUDGE_CALIBRATION");

		hk.setAction(1, PlayHotkeyAction.LIFT_UP);
		Json json = new Json();
		json.setUsePrototypes(false);
		PlayHotkeyConfig rt = json.fromJson(PlayHotkeyConfig.class, json.toJson(hk));
		rt.validate();
		checkEq(PlayHotkeyAction.LIFT_UP, rt.getAction(1), "customized hotkey slot 1 round-trips");

		Path root = Files.createTempDirectory("wave3-digit-play-");
		try {
			checkInPlayHotkeys(root);
		} finally {
			deleteTree(root);
		}
	}

	private static PlayerConfig saved(Wave3PlayFixture fx) {
		return PlayerConfig.readPlayerConfig(fx.config.getPlayerpath(), fx.playerConfig.getId());
	}

	private static void checkInPlayHotkeys(Path root) throws Exception {
		Wave3PlayFixture fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, false, root);
		// Default digits show one line of feedback, never taking focus away from the chart.
		boolean auto = fx.playerConfig.isNotesDisplayTimingAutoAdjust();
		pressControlDigit(fx, ControlKeys.NUM0);
		checkEq(!auto, fx.playerConfig.isNotesDisplayTimingAutoAdjust(), "0 toggles calibration");
		check(!fx.main.isHotkeyMenuOpen(), "0 is independent of the shortcut panel");
		var feedback = fx.main.getHotkeyMenuController();
		for (PlayHotkeyAction action : PlayHotkeyAction.values()) {
			feedback.updateHint(action, 100);
			String text = feedback.hintAt(100);
			if (action == PlayHotkeyAction.NONE || action == PlayHotkeyAction.TOGGLE_HOTKEY_MENU) continue;
			check(text != null && !text.isBlank() && text.codePoints().allMatch(ch ->
					ch >= 32 && ch < 127 || "←→↑↓".indexOf(ch) >= 0), "plain, one-line English feedback " + action);
		}
		feedback.clearHint();
		checkEq(!auto, saved(fx).isNotesDisplayTimingAutoAdjust(), "auto timing change persisted immediately");
		setControlKey(fx.input, ControlKeys.NUM1, true, 1000L);
		fx.control.input();
		check(!fx.main.isHotkeyMenuOpen() && !fx.input.isLiveMenuInput(), "1 never captures the chart");
		check(fx.main.getHotkeyMenuController().hintAt(System.nanoTime()).contains("SCREEN POSITION"), "one-line play screen feedback");
		checkEq(PlayHotkeyAction.ADJUST_LANE_POSITION, fx.main.getHotkeyMenuController().getAdjustment(), "position group");
		pressControlDigit(fx, ControlKeys.RIGHT);
		checkEq(2, fx.playerConfig.getCoreVisualSettings().get(CoreVisualSettings.Tune.LANE_X), "right moves play screen");
		setControlKey(fx.input, ControlKeys.NUM1, false, Long.MIN_VALUE);
		fx.control.input();
		pressControlDigit(fx, ControlKeys.RIGHT);
		checkEq(2, fx.playerConfig.getCoreVisualSettings().get(CoreVisualSettings.Tune.LANE_X), "release ends adjustment");
		check(fx.main.getHotkeyMenuController().hintAt(System.nanoTime() + 2_000_000_000L) == null, "hint expires on release");
		float coverBefore = fx.laneRenderer.getLanecover();
		setControlKey(fx.input, ControlKeys.NUM2, true, 5000L);
		pressControlDigit(fx, ControlKeys.UP);
		setControlKey(fx.input, ControlKeys.NUM2, false, Long.MIN_VALUE);
		checkEq(101, fx.playerConfig.getCoreVisualSettings().get(CoreVisualSettings.Tune.LANE_HEIGHT), "same poll hotkey and arrow");
		check(fx.main.getHotkeyMenuController().hintAt(System.nanoTime()).contains("SCREEN SCALE"), "whole view scale feedback");
		checkFloat(coverBefore, fx.laneRenderer.getLanecover(), "adjusting scale never adjusts SUDDEN+");
		setControlKey(fx.input, ControlKeys.NUM7, true, 6000L);
		pressControlDigit(fx, ControlKeys.LEFT);
		checkEq(95, fx.playerConfig.getCoreVisualSettings().get(CoreVisualSettings.Tune.BEAM_ALPHA), "7 edits beam opacity");
		setControlKey(fx.input, ControlKeys.NUM7, false, Long.MIN_VALUE);
		fx.control.input();
		check(!fx.main.isHotkeyMenuOpen(), "digit adjustment never opens a floating panel");
		pressControlDigit(fx, ControlKeys.NUM5);
		var visual = fx.playerConfig.getCoreVisualSettings();
		var dark = CoreVisualSettings.Tune.DARK;
		fx.control.input();
		checkEq(0, visual.get(dark), "a tap shows DARK status and does not switch");
		check(fx.main.getHotkeyMenuController().hintAt(System.nanoTime()).contains("OFF"), "OFF hint");
		set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_READY);
		setControlKey(fx.input, ControlKeys.NUM5, true, 6500L);
		setControlKey(fx.input, ControlKeys.RIGHT, true, 6501L);
		fx.control.input();
		checkEq(1, visual.get(dark), "READY hold 5 + right");
		checkEq(0, saved(fx).getCoreVisualSettings().get(dark), "no file write while held");
		check(fx.main.getHotkeyMenuController().hintAt(System.nanoTime()).contains("DARK1"), "DARK1 hint");
		fx.control.input();
		checkEq(1, visual.get(dark), "held arrow does not spin modes");
		setControlKey(fx.input, ControlKeys.RIGHT, false, Long.MIN_VALUE);
		fx.control.input();
		pressControlDigit(fx, ControlKeys.RIGHT);
		checkEq(2, visual.get(dark), "DARK2");
		pressControlDigit(fx, ControlKeys.NUM9);
		checkEq(PlayHotkeyAction.CYCLE_DARK, fx.main.getHotkeyMenuController().getAdjustment(), "one-shot does not cancel held controls");
		pressControlDigit(fx, ControlKeys.LEFT);
		checkEq(1, visual.get(dark), "reverse step");
		setControlKey(fx.input, ControlKeys.NUM5, false, Long.MIN_VALUE);
		fx.control.input();
		checkEq(1, saved(fx).getCoreVisualSettings().get(dark), "release persists final value");
		checkEq(fx.playerConfig.getJudgetiming(), saved(fx).getJudgetiming(), "one-shot timing saved");
		set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
		ControlKeys[] adjustKeys = {ControlKeys.NUM3, ControlKeys.NUM4, ControlKeys.NUM6};
		for (ControlKeys key : adjustKeys) {
			setControlKey(fx.input, key, true, 7000L);
			for (int i = 0; i < 180; i++) {
				pressControlDigit(fx, ControlKeys.RIGHT);
				fx.control.input();
			}
			setControlKey(fx.input, key, false, Long.MIN_VALUE);
			fx.control.input();
		}
		checkEq(320, visual.get(CoreVisualSettings.Tune.JUDGE_X), "3 position bounded");
		checkEq(200, visual.get(CoreVisualSettings.Tune.NOTE_WIDTH), "4 note size bounded");
		checkFloat(1f, visual.getBombAlpha(), "6 opacity bounded");
		checkEq(visual.get(CoreVisualSettings.Tune.NOTE_WIDTH), saved(fx).getCoreVisualSettings().get(CoreVisualSettings.Tune.NOTE_WIDTH), "note edit persisted");
		bindAlternateActions(fx.playerConfig.getPlayHotkeys());
		// Bind NUM_2 to FUNCTION key to prove active-play-key protection blocks hotkey 2!
		fx.playerConfig.getMode7().getKeyboardConfig().setFunction(Keys.NUM_2);
		fx.input.setKeyboardConfig(fx.playerConfig.getMode7().getKeyboardConfig());

		boolean lcInit = fx.laneRenderer.isEnableLanecover();
		pressControlDigit(fx, ControlKeys.NUM1);
		checkEq(!lcInit, fx.laneRenderer.isEnableLanecover(), "PLAY digit 1 toggles lanecover");

		boolean liftInit = fx.laneRenderer.isEnableLift();
		pressControlDigit(fx, ControlKeys.NUM2);
		checkEq(liftInit, fx.laneRenderer.isEnableLift(), "digit 2 bound to active FUNCTION key MUST NOT fire hotkey");

		boolean hidInit = fx.laneRenderer.isEnableHidden();
		pressControlDigit(fx, ControlKeys.NUM3);
		checkEq(!hidInit, fx.laneRenderer.isEnableHidden(), "PLAY digit 3 toggles hidden");

		float alphaBefore = fx.playerConfig.getCoreVisualSettings().getLaneCoverAlpha();
		pressControlDigit(fx, ControlKeys.NUM5);
		check(Math.abs(fx.playerConfig.getCoreVisualSettings().getLaneCoverAlpha() - alphaBefore) > 0.05f,
				"PLAY digit 5 cycles translucent cover");

		pressControlDigit(fx, ControlKeys.NUM6);
		check(fx.playerConfig.getCoreVisualSettings().isNoBlink(), "PLAY digit 6 toggles NO BLINK");

		pressControlDigit(fx, ControlKeys.NUM7);
		check(fx.playerConfig.getCoreVisualSettings().isPgreatFix(), "PLAY digit 7 toggles PGREAT FIX");

		int jtBefore = fx.playerConfig.getJudgetiming();
		pressControlDigit(fx, ControlKeys.NUM8);
		checkEq(jtBefore - 1, fx.playerConfig.getJudgetiming(), "PLAY digit 8 adjusts judgetiming -1ms");
		pressControlDigit(fx, ControlKeys.NUM9);
		checkEq(jtBefore, fx.playerConfig.getJudgetiming(), "PLAY digit 9 adjusts judgetiming +1ms");

		check(!fx.main.isHotkeyMenuOpen(), "hotkey menu initially closed");
		pressControlDigit(fx, ControlKeys.NUM0);
		check(fx.main.isHotkeyMenuOpen(), "PLAY digit 0 opens Hotkey Menu");
		pressControlDigit(fx, ControlKeys.NUM0);
		check(!fx.main.isHotkeyMenuOpen(), "PLAY digit 0 again closes Hotkey Menu");

		// 3. AUTOPLAY & REPLAY: digits 1-4 ALWAYS drive replay speed (25/50/200/300%) and NEVER fire play hotkeys 1-4; 5-9 & 0 still work!
		for (BMSPlayerMode speedMode : new BMSPlayerMode[] { BMSPlayerMode.AUTOPLAY, BMSPlayerMode.REPLAY_1 }) {
			Wave3PlayFixture rfx = new Wave3PlayFixture(speedMode, false, root.resolve(speedMode.mode.name()));
			for (ControlKeys key : new ControlKeys[]{ControlKeys.NUM1, ControlKeys.NUM2, ControlKeys.NUM3, ControlKeys.NUM4}) {
				setControlKey(rfx.input, key, true, 1000L);
				pressControlDigit(rfx, ControlKeys.RIGHT);
				check(rfx.main.getHotkeyMenuController().getAdjustment() == null, "replay has priority over default digit");
				setControlKey(rfx.input, key, false, Long.MIN_VALUE);
				rfx.control.input();
			}
			check(rfx.playerConfig.getCoreVisualSettings().isDefault(), "replay speed keys leave visual settings alone");
			bindAlternateActions(rfx.playerConfig.getPlayHotkeys());
			boolean rLc = rfx.laneRenderer.isEnableLanecover();
			boolean rLift = rfx.laneRenderer.isEnableLift();
			boolean rHid = rfx.laneRenderer.isEnableHidden();
			boolean rAutoJt = rfx.playerConfig.isNotesDisplayTimingAutoAdjust();

			ControlKeys[] speedKeys = { ControlKeys.NUM1, ControlKeys.NUM2, ControlKeys.NUM3, ControlKeys.NUM4 };
			int[] expectedSpeeds = { 25, 50, 200, 300 };
			for (int i = 0; i < speedKeys.length; i++) {
				setControlKey(rfx.input, speedKeys[i], true, 1000L + i);
				rfx.control.input();
				checkEq(expectedSpeeds[i], rfx.lastPlaySpeed.get(),
						speedMode.mode + " digit " + (i + 1) + " drives speed " + expectedSpeeds[i] + "%");
				setControlKey(rfx.input, speedKeys[i], false, Long.MIN_VALUE);
				rfx.control.input();
			}
			checkEq(rLc, rfx.laneRenderer.isEnableLanecover(), speedMode.mode + " digit 1 NEVER fired TOGGLE_LANECOVER");
			checkEq(rLift, rfx.laneRenderer.isEnableLift(), speedMode.mode + " digit 2 NEVER fired TOGGLE_LIFT");
			checkEq(rHid, rfx.laneRenderer.isEnableHidden(), speedMode.mode + " digit 3 NEVER fired TOGGLE_HIDDEN");
			checkEq(rAutoJt, rfx.playerConfig.isNotesDisplayTimingAutoAdjust(), speedMode.mode + " digit 4 NEVER fired AUTO_JUDGE");

			rfx.playerConfig.getPlayHotkeys().setAction(5, PlayHotkeyAction.TOGGLE_LANECOVER);
			pressControlDigit(rfx, ControlKeys.NUM5);
			check(rfx.main.getHotkeyMenuController().hintAt(System.nanoTime()).endsWith("OFF"),
					"temporary replay cover is OFF even though profile cover is ON");
			check(rfx.playerConfig.getMode7().getPlayconfig().isEnablelanecover(), "replay never persists cover toggle");
			rfx.playerConfig.getPlayHotkeys().setAction(5, PlayHotkeyAction.TOGGLE_LIFT);
			pressControlDigit(rfx, ControlKeys.NUM5);
			check(rfx.main.getHotkeyMenuController().hintAt(System.nanoTime()).endsWith("100"), "live LIFT feedback");
			rfx.playerConfig.getPlayHotkeys().setAction(5, PlayHotkeyAction.TOGGLE_HIDDEN);
			pressControlDigit(rfx, ControlKeys.NUM5);
			check(rfx.main.getHotkeyMenuController().hintAt(System.nanoTime()).endsWith("100"), "live HIDDEN feedback");
			// Digits 5-9 & 0 still work in AUTOPLAY/REPLAY!
			pressControlDigit(rfx, ControlKeys.NUM6);
			check(rfx.playerConfig.getCoreVisualSettings().isNoBlink(), speedMode.mode + " digit 6 still works");
			pressControlDigit(rfx, ControlKeys.NUM0);
			check(rfx.main.isHotkeyMenuOpen(), speedMode.mode + " digit 0 still opens Hotkey Menu");
		}

		passedSections++;
	}

	private static void testPrePlayHotkeyStartGate() throws Exception {
		Path root = Files.createTempDirectory("preplay-digit-gate-");
		try {
			var fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, false, root);
			var probe = new bms.player.beatoraja.play.PrePlayStartupProbe(fx.player);
			AtomicLong clock = new AtomicLong();
			var time = new TimerManager(clock::get);
			set(fx.player, MainState.class, "timer", time);
			time.setMainState(fx.player);
			setControlNanoClock(fx.control, clock);
			fx.playSkin.setPlaystart(50);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PRELOAD);
			fx.playerConfig.setChartPreview(true);
			final int playTimer = bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;
			final int readyTimer = bms.player.beatoraja.skin.SkinProperty.TIMER_READY;

			// Media and load timer both ready. The frame renders BEFORE dispatching the first digit.
			clock.set(2_000L * MS_TO_NS);
			time.update();
			setControlKey(fx.input, ControlKeys.NUM1, true, 1);
			setControlKey(fx.input, ControlKeys.RIGHT, true, 1);
			fx.player.render();
			checkEq(BMSPlayer.STATE_PRELOAD, fx.player.getState(), "first preload edge holds even at load deadline");
			check(!time.isTimerOn(141) && !time.isTimerOn(readyTimer), "hotkeys do not start chart preview or READY");
			fx.player.input();
			checkEq(2, fx.playerConfig.getCoreVisualSettings().get(CoreVisualSettings.Tune.LANE_X), "adjust before READY");
			check(fx.main.getHotkeyMenuController().hintAt(clock.get()).contains("SCREEN POSITION"), "preload feedback");
			setControlKey(fx.input, ControlKeys.RIGHT, false, Long.MIN_VALUE);
			clock.set(8_000L * MS_TO_NS);
			time.update();
			fx.player.render();
			checkEq(BMSPlayer.STATE_PRELOAD, fx.player.getState(), "holding 1 for six seconds waits");
			setControlKey(fx.input, ControlKeys.NUM1, false, Long.MIN_VALUE);
			fx.player.input();
			clock.set(8_999L * MS_TO_NS);
			time.update();
			fx.player.render();
			checkEq(BMSPlayer.STATE_PRELOAD, fx.player.getState(), "release leaves time to switch digits");
			setControlKey(fx.input, ControlKeys.NUM5, true, 2);
			clock.set(9_200L * MS_TO_NS);
			time.update();
			fx.player.render();
			fx.player.input();
			checkEq(BMSPlayer.STATE_PRELOAD, fx.player.getState(), "switching digits renews the pre-load wait");
			check(!time.isTimerOn(141), "holding 5 never triggers START/EFFECT preview");
			setControlKey(fx.input, ControlKeys.NUM5, false, Long.MIN_VALUE);
			fx.player.input();
			clock.set(10_201L * MS_TO_NS);
			time.update();
			fx.player.render();
			checkEq(BMSPlayer.STATE_READY, fx.player.getState(), "release resumes READY");

			// Press 6 on the exact frame an extremely short READY would have advanced to PLAY.
			clock.set(10_252L * MS_TO_NS);
			time.update();
			setControlKey(fx.input, ControlKeys.NUM6, true, 3);
			fx.player.render();
			fx.player.input();
			checkEq(BMSPlayer.STATE_READY, fx.player.getState(), "same-frame READY input wins");
			clock.set(18_000L * MS_TO_NS);
			time.update();
			fx.player.render();
			check(!time.isTimerOn(playTimer) && probe.judgeStarts == 0 && probe.bgmStarts == 0,
					"pre-play hold starts neither chart clock nor judgment nor audio");
			setControlKey(fx.input, ControlKeys.NUM6, false, Long.MIN_VALUE);
			fx.player.input();
			clock.set(18_999L * MS_TO_NS);
			time.update();
			fx.player.render();
			checkEq(BMSPlayer.STATE_READY, fx.player.getState(), "short READY skin honors release grace");
			clock.set(19_001L * MS_TO_NS);
			time.update();
			fx.player.render();
			checkEq(BMSPlayer.STATE_PLAY, fx.player.getState(), "PLAY starts after release");
			check(time.isTimerOn(playTimer) && probe.judgeStarts == 1 && probe.bgmStarts == 1,
					"chart clock, judgment and audio all start once");
			setControlKey(fx.input, ControlKeys.NUM4, true, 4);
			fx.player.input();
			clock.addAndGet(400L * MS_TO_NS);
			time.update();
			checkEq(400L, time.getNowTime(playTimer), "a held digit cannot stop the running clock");
			check(!fx.main.isPrePlayMenuHoldActive(), "playing digits do not open a modal");

			for (int caseId = 0; caseId < 5; caseId++) {
				var mode = switch (caseId) { case 0 -> BMSPlayerMode.AUTOPLAY; case 1 -> BMSPlayerMode.REPLAY_1; default -> BMSPlayerMode.PLAY; };
				var other = new Wave3PlayFixture(mode, false);
				var initial = new bms.player.beatoraja.play.PrePlayStartupProbe(other.player);
				set(other.player, BMSPlayer.class, "state", BMSPlayer.STATE_PRELOAD);
				var otherTime = new TimerManager(clock::get);
				set(other.player, MainState.class, "timer", otherTime);
				otherTime.setMainState(other.player);
				if (caseId == 2) other.playerConfig.getPlayHotkeys().setEnabled(false);
				if (caseId == 3) other.playerConfig.getPlayHotkeys().setAction(1, PlayHotkeyAction.NONE);
				if (caseId == 4) {
					var kb = other.playerConfig.getMode7().getKeyboardConfig();
					kb.setFunction(Keys.NUM_1);
					other.input.setKeyboardConfig(kb);
				}
				setControlKey(other.input, ControlKeys.NUM1, true, 1);
				clock.addAndGet(2_100L * MS_TO_NS);
				otherTime.update();
				other.player.render();
				checkEq(BMSPlayer.STATE_READY, other.player.getState(), "ineligible digit cannot hold start " + caseId);
				clock.addAndGet(700L * MS_TO_NS);
				otherTime.update();
				other.player.render();
				checkEq(1, initial.judgeStarts, "no phantom delay at READY " + caseId);
			}
			System.out.println("PrePlayStart: PRELOAD -> READY -> PLAY, six/eight second holds, judge and audio start once; 5 exclusions passed");
		} finally {
			deleteTree(root);
		}
	}

	// ---- Section 6 -----------------------------------------------------------------------------

	private static void testSection6UnclampedAutoJudgeCalibration() {
		// 1. Positive calibration past +99ms (starting at +95ms, negative mfast -> increases judgetiming past +130ms!)
		AutoJudgeCalibrator calPos = new AutoJudgeCalibrator();
		int jtPos = 95;
		for (int i = 0; i < 40; i++) {
			jtPos = calPos.recordHit(1, -20_000L, jtPos); // -20ms systematic bias -> +10ms per 10-note window
		}
		check(jtPos >= 130, "positive auto-calibration crosses +99ms to >= +130ms, got " + jtPos);
		checkEq(40, calPos.getSampleCount(), "40 valid samples recorded");
		check(calPos.getTotalAppliedDeltaMs() >= 35, "totalAppliedDeltaMs tracked: " + calPos.getTotalAppliedDeltaMs());

		// 2. Negative calibration past -99ms (starting at -95ms, positive mfast -> decreases judgetiming past -130ms!)
		AutoJudgeCalibrator calNeg = new AutoJudgeCalibrator();
		int jtNeg = -95;
		for (int i = 0; i < 40; i++) {
			jtNeg = calNeg.recordHit(0, +20_000L, jtNeg); // +20ms systematic bias -> -10ms per 10-note window
		}
		check(jtNeg <= -130, "negative auto-calibration crosses -99ms to <= -130ms, got " + jtNeg);

		// 3. Ignores BAD (3), POOR (4/5), and outliers (|mfast| > 200ms)
		AutoJudgeCalibrator calFilter = new AutoJudgeCalibrator();
		int jt = 10;
		for (int i = 0; i < 25; i++) {
			jt = calFilter.recordHit(3, -50_000L, jt); // BAD ignored
			jt = calFilter.recordHit(4, -50_000L, jt); // POOR ignored
			jt = calFilter.recordHit(0, 250_000L, jt); // >200ms outlier ignored
			jt = calFilter.recordHit(1, -250_000L, jt); // <-200ms outlier ignored
		}
		checkEq(10, jt, "BAD/POOR and >200ms outliers never shift judgetiming");
		checkEq(0, calFilter.getSampleCount(), "ignored hits contribute 0 samples");

		var lr2 = new AutoJudgeCalibrator();
		int cursor = 125;
		for (int i = 0; i < 10; i++) cursor = lr2.recordLr2Hit(3, -20_000L, cursor, 42);
		checkEq(126, cursor, "ten hits including BAD move exactly 1 ms");
		for (int i = 0; i < 10; i++) cursor = lr2.recordLr2Hit(1, -20_000L, cursor, 42);
		checkEq(126, cursor, "at most one LR2 step per frame");
		for (int i = 0; i < 10; i++) cursor = lr2.recordLr2Hit(1, +20_000L, cursor, 43);
		checkEq(125, cursor, "opposite sign, next frame");
		lr2.useMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX);
		checkEq(0, lr2.getSampleCount(), "reset on estimator switch");

		// 4. PlayerConfig.validate() & PlaySettingKey.JUDGETIMING preserve +150ms and -180ms without +-99ms clamp!
		PlayerConfig pc = new PlayerConfig();
		pc.setJudgetiming(150);
		pc.validate();
		checkEq(150, pc.getJudgetiming(), "PlayerConfig preserves +150ms");
		checkEq(150, PlaySettingKey.JUDGETIMING.normalize(150), "PlaySettingKey.JUDGETIMING preserves +150ms");

		pc.setJudgetiming(-180);
		pc.validate();
		checkEq(-180, pc.getJudgetiming(), "PlayerConfig preserves -180ms");
		checkEq(-180, PlaySettingKey.JUDGETIMING.normalize(-180), "PlaySettingKey.JUDGETIMING preserves -180ms");

		passedSections++;
	}

	// ---- Section 7 -----------------------------------------------------------------------------

	private static void testSection7CoreVisualGroupingBombHoldSplitTranslucentAndJudgeModes() throws Exception {
		// 1. Exhaustive loop over ALL player in {0, 1}, key in [0, 99]: strict BOMB vs HOLD/HCN separation!
		for (int player = 0; player <= 1; player++) {
			for (int key = 0; key < 100; key++) {
				int bombId = SkinPropertyMapper.bombTimerId(player, key);
				check(SkinPropertyMapper.isBombTimerId(bombId), "isBombTimerId true for p=" + player + " k=" + key + " id=" + bombId);
				check(!SkinPropertyMapper.isHoldOrHcnTimerId(bombId), "isHoldOrHcnTimerId false for bomb id=" + bombId);

				int holdId = SkinPropertyMapper.holdTimerId(player, key);
				int hcnAct = SkinPropertyMapper.hcnActiveTimerId(player, key);
				int hcnDmg = SkinPropertyMapper.hcnDamageTimerId(player, key);
				for (int hId : new int[] { holdId, hcnAct, hcnDmg }) {
					check(SkinPropertyMapper.isHoldOrHcnTimerId(hId), "isHoldOrHcnTimerId true for id=" + hId);
					check(!SkinPropertyMapper.isBombTimerId(hId), "isBombTimerId false for hold/hcn id=" + hId);
				}
			}
		}

		// 2. Classify real SkinObjects across standard + 24K extended BOMB/HOLD/HCN, LR2 SLIDER_LANECOVER, JSON OFFSET_LANECOVER, SkinHidden, SkinJudge
		Wave3PlayFixture fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, false);
		fx.timer.setTimerOn(SkinPropertyMapper.bombTimerId(0, 1));
		fx.timer.setTimerOn(SkinPropertyMapper.bombTimerId(0, 15)); // 24K extended bomb
		fx.timer.setTimerOn(SkinPropertyMapper.holdTimerId(0, 1));
		fx.timer.setTimerOn(SkinPropertyMapper.holdTimerId(0, 15)); // 24K extended hold
		fx.timer.setTimerOn(SkinPropertyMapper.hcnActiveTimerId(0, 1));
		fx.timer.setTimerOn(SkinPropertyMapper.hcnDamageTimerId(1, 12)); // 2P extended HCN
		fx.timer.setTimerOn(TIMER_JUDGE_1P);

		TextureRegion dummyRegion = new TextureRegion();
		SkinImage bombStd = makeDestImage(dummyRegion, SkinPropertyMapper.bombTimerId(0, 1), 100f, 100f, 80f, 80f, 0);
		SkinImage bombExt = makeDestImage(dummyRegion, SkinPropertyMapper.bombTimerId(0, 15), 100f, 100f, 80f, 80f, 0);
		SkinImage holdStd = makeDestImage(dummyRegion, SkinPropertyMapper.holdTimerId(0, 1), 100f, 100f, 80f, 80f, 0);
		SkinImage holdExt = makeDestImage(dummyRegion, SkinPropertyMapper.holdTimerId(0, 15), 100f, 100f, 80f, 80f, 0);
		SkinImage hcnStd = makeDestImage(dummyRegion, SkinPropertyMapper.hcnActiveTimerId(0, 1), 100f, 100f, 80f, 80f, 0);
		SkinImage hcnExt = makeDestImage(dummyRegion, SkinPropertyMapper.hcnDamageTimerId(1, 12), 100f, 100f, 80f, 80f, 0);
		SkinSlider lr2Cover = new SkinSlider(new TextureRegion[] { dummyRegion }, 0, 0, 2, 400, SLIDER_LANECOVER, false);
		lr2Cover.setDestination(0, 0, 0, 200, 400, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
		SkinImage jsonCover = makeDestImage(dummyRegion, 0, 0f, 0f, 200f, 400f, OFFSET_LANECOVER);
		SkinHidden hiddenCover = new SkinHidden(new TextureRegion[] { dummyRegion }, 0, 0);
		hiddenCover.setDestination(0, 0, 0, 200, 200, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, OFFSET_HIDDEN_COVER);
		SkinJudge skinJudge = new SkinJudge(0, false);

		checkEq(SkinVisualGroup.BOMB, SkinVisualGroupClassifier.classify(bombStd, fx.playSkin), "std BOMB classified");
		checkEq(SkinVisualGroup.BOMB, SkinVisualGroupClassifier.classify(bombExt, fx.playSkin), "24K ext BOMB classified");
		checkEq(SkinVisualGroup.HOLD, SkinVisualGroupClassifier.classify(holdStd, fx.playSkin), "std HOLD classified");
		checkEq(SkinVisualGroup.HOLD, SkinVisualGroupClassifier.classify(holdExt, fx.playSkin), "24K ext HOLD classified");
		checkEq(SkinVisualGroup.HOLD, SkinVisualGroupClassifier.classify(hcnStd, fx.playSkin), "std HCN classified as HOLD");
		checkEq(SkinVisualGroup.HOLD, SkinVisualGroupClassifier.classify(hcnExt, fx.playSkin), "24K ext HCN classified as HOLD");
		checkEq(SkinVisualGroup.LANE_COVER, SkinVisualGroupClassifier.classify(lr2Cover, fx.playSkin), "LR2 SLIDER_LANECOVER classified");
		checkEq(SkinVisualGroup.LANE_COVER, SkinVisualGroupClassifier.classify(jsonCover, fx.playSkin), "JSON OFFSET_LANECOVER classified");
		checkEq(SkinVisualGroup.NONE, SkinVisualGroupClassifier.classify(hiddenCover, fx.playSkin), "SkinHidden(OFFSET_HIDDEN_COVER) excluded from LANE_COVER");
		checkEq(SkinVisualGroup.JUDGE, SkinVisualGroupClassifier.classify(skinJudge, fx.playSkin), "SkinJudge classified as JUDGE");

		bombStd.setVisualGroup(SkinVisualGroup.BOMB);
		bombExt.setVisualGroup(SkinVisualGroup.BOMB);
		holdStd.setVisualGroup(SkinVisualGroup.HOLD);
		holdExt.setVisualGroup(SkinVisualGroup.HOLD);
		hcnStd.setVisualGroup(SkinVisualGroup.HOLD);
		hcnExt.setVisualGroup(SkinVisualGroup.HOLD);
		lr2Cover.setVisualGroup(SkinVisualGroup.LANE_COVER);
		jsonCover.setVisualGroup(SkinVisualGroup.LANE_COVER);
		hiddenCover.setVisualGroup(SkinVisualGroup.NONE);

		// 3. HARD INVARIANT: bombAlpha=0 & bombScale=0.5 hides/shrinks BOMB while ALL HOLD/HCN stay 100% UNTOUCHED!
		CoreVisualSettings vis = fx.playerConfig.getCoreVisualSettings();
		for (int side : new int[]{0, 1}) for (int key : new int[]{0, 1, 9, 10, 23, 99}) {
			for (int tid : new int[]{SkinPropertyMapper.keyOnTimerId(side, key), SkinPropertyMapper.keyOffTimerId(side, key)}) {
				check(SkinPropertyMapper.isKeyBeamTimerId(tid), "beam timer " + tid);
				check(!SkinPropertyMapper.isBombTimerId(tid) && !SkinPropertyMapper.isHoldOrHcnTimerId(tid), "distinct beam");
				fx.timer.setTimerOn(tid);
				var beam = makeDestImage(dummyRegion, tid, 60f, 80f, 40f, 100f, 0);
				beam.setVisualGroup(SkinVisualGroupClassifier.classify(beam, fx.playSkin));
				checkEq(SkinVisualGroup.KEY_BEAM, beam.getVisualGroup(), "beam classification");
				vis.set(CoreVisualSettings.Tune.BEAM_ALPHA, 40);
				vis.set(CoreVisualSettings.Tune.BEAM_HEIGHT, 125);
				beam.prepare(0L, fx.player);
				checkFloat(.40f, beam.getColor().a, "beam alpha");
				checkFloat(125, beam.region.height, "beam height");
				beam.prepare(0L, fx.player);
				checkFloat(125, beam.region.height, "no frame accumulation");
			}
		}
		vis.resetToDefaults();
		vis.setBombAlpha(0f);
		vis.setBombScale(0.5f);
		vis.setHoldAlpha(1.0f);
		vis.setHoldScale(1.0f);

		for (SkinImage b : new SkinImage[] { bombStd, bombExt }) {
			b.prepare(100L, fx.player);
			check(!b.draw && b.color.a == 0f, "bombAlpha=0 hides BOMB");
		}
		for (SkinImage h : new SkinImage[] { holdStd, holdExt, hcnStd, hcnExt }) {
			h.prepare(100L, fx.player);
			check(h.draw, "HOLD/HCN remains draw=true when bombAlpha=0");
			checkFloat(1.0f, h.color.a, "HOLD/HCN alpha stays 1.0");
			checkFloat(80f, h.region.width, "HOLD/HCN width stays 80");
			checkFloat(80f, h.region.height, "HOLD/HCN height stays 80");
		}
		// Non-zero bombAlpha=0.5 + bombScale=0.5 shrinks BOMB around center without affecting HOLD
		vis.setBombAlpha(0.5f);
		bombStd.prepare(100L, fx.player);
		check(bombStd.draw, "bombAlpha=0.5 draws BOMB");
		checkFloat(0.5f, bombStd.color.a, "bombAlpha=0.5 applied to BOMB");
		checkFloat(40f, bombStd.region.width, "bombScale=0.5 shrinks BOMB width 80->40");
		checkFloat(40f, bombStd.region.height, "bombScale=0.5 shrinks BOMB height 80->40");
		checkFloat(120f, bombStd.region.x, "bombScale=0.5 keeps center X (100+20=120)");

		// holdAlpha=0.4 affects ONLY HOLD (NOT BOMB!)
		vis.resetToDefaults();
		vis.setHoldAlpha(0.4f);
		bombStd.prepare(100L, fx.player);
		holdStd.prepare(100L, fx.player);
		checkFloat(1.0f, bombStd.color.a, "holdAlpha=0.4 does NOT touch BOMB alpha");
		checkFloat(0.4f, holdStd.color.a, "holdAlpha=0.4 scales HOLD alpha to 0.4");

		// 4. Translucent Lane Cover: laneCoverAlpha=0.45 scales SLIDER_LANECOVER & OFFSET_LANECOVER while SkinHidden stays 1.0!
		vis.resetToDefaults();
		vis.setLaneCoverAlpha(0.45f);
		lr2Cover.prepare(100L, fx.player);
		jsonCover.prepare(100L, fx.player);
		hiddenCover.prepare(100L, fx.player);
		check(lr2Cover.draw && jsonCover.draw && hiddenCover.draw, "all cover objects draw");
		checkFloat(0.45f, lr2Cover.color.a, "SLIDER_LANECOVER alpha scaled to 0.45");
		checkFloat(0.45f, jsonCover.color.a, "OFFSET_LANECOVER alpha scaled to 0.45");
		checkFloat(1.0f, hiddenCover.color.a, "SkinHidden(OFFSET_HIDDEN_COVER) alpha untouched (1.0)");

		// 5. NO BLINK vs PGREAT FIX on SkinJudge!
		vis.resetToDefaults();
		TextureRegion frame0 = new TextureRegion();
		TextureRegion frame1 = new TextureRegion();
		TextureRegion frame2 = new TextureRegion();
		TextureRegion[] animFrames = new TextureRegion[] { frame0, frame1, frame2 };

		// Judge images with 3 animated frames over 300ms cycle AND cyclic alpha blink (255 -> 80 -> 255) over 200ms, timer=TIMER_JUDGE_1P
		SkinImage pgImg = makeAnimatedBlinkingJudgeImage(animFrames, TIMER_JUDGE_1P);
		SkinImage pgMaxImg = makeAnimatedBlinkingJudgeImage(new TextureRegion[] { frame2, frame1, frame0 }, TIMER_JUDGE_1P);
		SkinImage grImg = makeAnimatedBlinkingJudgeImage(animFrames, TIMER_JUDGE_1P);
		SkinJudge judgeObj = new SkinJudge(0, false);
		judgeObj.setDestination(0, 0, 0, 100, 50, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, TIMER_JUDGE_1P, 0, 0, 0, 0);
		judgeObj.setJudge(0, pgImg);
		judgeObj.setJudge(1, grImg);
		judgeObj.setJudge(6, pgMaxImg);

		// Wire judge manager judgenow + max gauge on BMSPlayer
		int[] judgeArr = new int[2];
		set(fx.judgeManager, AbstractJudgeManager.class, "judgenow", judgeArr);
		AbstractGrooveGauge groove = bms.player.beatoraja.play.GrooveGauge.create(fx.model, 0, fx.resource);
		groove.setValue(groove.getGauge().getProperty().max);
		set(fx.player, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[] {
				new BMSPlayer.PlayerProperty(fx.laneRenderer, fx.judgeManager, groove, null)
		});

		// Case 5a: pgreatFix=true, noBlink=false -> PGREAT (judgenow==0) uses judge[0] frozen at frame0 with stabilized alpha,
		//          while GREAT (judgenow==1) STILL cycles animated frames!
		vis.setPgreatFix(true);
		vis.setNoBlink(false);
		judgeArr[0] = 1; // judgenow = 0 (PGREAT)
		judgeObj.prepare(150L, fx.player);
		check(judgeObj.draw, "PGREAT draws under pgreatFix");
		check(getField(judgeObj, SkinJudge.class, "nowJudge") == pgImg, "pgreatFix selects judge[0] even at MAX gauge");
		check(getField(pgImg, SkinImage.class, "currentImage") == frame0, "pgreatFix freezes PGREAT to static frame 0");
		checkFloat(1.0f, pgImg.color.a, "pgreatFix stabilizes PGREAT blink alpha to peak 1.0");

		judgeArr[0] = 2; // judgenow = 1 (GREAT)
		judgeObj.prepare(150L, fx.player); // t=150ms in 300ms 3-frame cycle -> frame 1!
		check(judgeObj.draw, "GREAT draws under pgreatFix");
		check(getField(grImg, SkinImage.class, "currentImage") == frame1,
				"pgreatFix alone lets GREAT keep cycling animated frames (frame1 at t=150ms)");

		// Case 5b: noBlink=true -> freezes BOTH PGREAT and GREAT to static frame0 with stabilized alpha, and hides when timer off / past endtime!
		vis.setPgreatFix(false);
		vis.setNoBlink(true);
		judgeArr[0] = 2; // GREAT
		judgeObj.prepare(150L, fx.player);
		check(judgeObj.draw, "GREAT draws under noBlink");
		check(getField(grImg, SkinImage.class, "currentImage") == frame0, "noBlink freezes GREAT to static frame 0");
		checkFloat(1.0f, grImg.color.a, "noBlink stabilizes GREAT blink alpha to peak 1.0");

		judgeArr[0] = 1; // PGREAT
		judgeObj.prepare(150L, fx.player);
		check(judgeObj.draw, "PGREAT draws under noBlink");
		check(getField(pgMaxImg, SkinImage.class, "currentImage") == frame2,
				"noBlink freezes PGREAT (judge[6] at MAX gauge) to its static frame 0");
		checkFloat(1.0f, pgMaxImg.color.a, "noBlink stabilizes PGREAT blink alpha to peak 1.0");

		// Timer off -> hides cleanly even with noBlink=true!
		fx.timer.setTimerOff(TIMER_JUDGE_1P);
		judgeObj.prepare(150L, fx.player);
		check(!judgeObj.draw, "SkinJudge hides cleanly when TIMER_JUDGE_1P is off");

		passedSections++;
	}

	// ---- Section 8 -----------------------------------------------------------------------------

	private static void testSection8HotkeyMenuSingleStorageLiveZeroLnDropAndPersistence() throws Exception {
		Path tempDir = Files.createTempDirectory("wave3-sec8-");
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try {
			// 1. Single backing storage between HotkeyMenuController and ESC Menu / SettingsResolver / PlayerConfig
			Wave3PlayFixture fx = new Wave3PlayFixture(BMSPlayerMode.PLAY, false, tempDir);
			HotkeyMenuController hkCtrl = new HotkeyMenuController(fx.main);

			check(hkCtrl.setBombAlpha(0.35f), "HotkeyMenuController.setBombAlpha persists");
			checkFloat(0.35f, fx.playerConfig.getCoreVisualSettings().getBombAlpha(), "same CoreVisualSettings backing");
			check(hkCtrl.setNoBlink(true), "HotkeyMenuController.setNoBlink persists");
			check(fx.playerConfig.getCoreVisualSettings().isNoBlink(), "same noBlink backing");

			check(hkCtrl.stepJudgeTiming(12), "HotkeyMenuController.stepJudgeTiming(+12)");
			checkEq(12, fx.main.createSettingsResolver().effectiveValue(PlaySettingKey.JUDGETIMING, Mode.BEAT_7K, null),
					"JUDGETIMING edit immediately reflected in SettingsResolver");
			check(hkCtrl.setAutoJudgeTimingEnabled(true), "HotkeyMenuController.setAutoJudgeTimingEnabled(true)");
			checkEq(true, fx.main.createSettingsResolver().effectiveValue(PlaySettingKey.AUTO_JUDGETIMING, Mode.BEAT_7K, null),
					"AUTO_JUDGETIMING edit immediately reflected in SettingsResolver");

			check(hkCtrl.stepLaneCover(5), "HotkeyMenuController.stepLaneCover(+5%)");
			checkFloat(0.25f, (Float) fx.main.createSettingsResolver().effectiveValue(PlaySettingKey.LANECOVER, Mode.BEAT_7K, null),
					"LANECOVER edit immediately reflected in SettingsResolver");
			check(hkCtrl.setPlayHotkeysEnabled(false), "HotkeyMenuController.setPlayHotkeysEnabled(false)");
			check(!fx.playerConfig.getPlayHotkeys().isEnabled(), "same PlayHotkeyConfig backing");

			// 2. Persistence failure visibility -> isStatusError() == true!
			Path regularFile = tempDir.resolve("file_not_dir.txt");
			Files.writeString(regularFile, "blocker", StandardCharsets.UTF_8);
			fx.config.setPlayerpath(regularFile.toString());
			check(!hkCtrl.setHoldAlpha(0.60f), "setHoldAlpha returns false on write failure");
			check(hkCtrl.isStatusError(), "HotkeyMenuController sets isStatusError=true on write failure");
			check(!hkCtrl.stepJudgeTiming(-2), "stepJudgeTiming returns false on write failure");
			check(hkCtrl.isStatusError(), "stepJudgeTiming sets isStatusError=true on write failure");
			hkCtrl.selectAdjustment(PlayHotkeyAction.CYCLE_DARK, 0);
			hkCtrl.getCoreVisualSettings().set(CoreVisualSettings.Tune.DARK, 1);
			hkCtrl.clearHint();
			check(hkCtrl.isStatusError() && hkCtrl.getStatusMessage().contains("config_player.json"),
					"ending a pending adjustment retains a failed write status after the transient hint closes");

			// 3. Live-play toggleHotkeyMenu() during STATE_PLAY: sets liveMenuInput=true, NEVER overlayInput=true,
			//    0 LN drop, inputBoundaryGeneration unchanged, and ESC closes Hotkey Menu in 1 press without opening ESC menu!
			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			Config config = new Config();
			PlayerConfig pcfg = new PlayerConfig();
			KeyboardConfig kb = pcfg.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] { Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT });
			realInput = KeyboardQueueTestSupport.input(config, pcfg, new Array<>());
			realInput.setKeyboardConfig(kb);
			realInput.resetAllKeyState();
			realInput.beginInputJudge(null, null, null, false);
			Gdx.input = null; // headless PollingLwjgl3Input has null GLFW window for isCursorCatched()

			MainController main = allocate(MainController.class);
			InGameMenuState escMenuState = new InGameMenuState();
			set(main, MainController.class, "inGameMenuState", escMenuState);
			set(main, MainController.class, "input", realInput);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", pcfg);

			BMSPlayer livePlayer = allocate(BMSPlayer.class);
			PlayerResource liveRes = allocate(PlayerResource.class);
			set(liveRes, PlayerResource.class, "pconfig", pcfg);
			set(liveRes, PlayerResource.class, "config", config);
			BMSModel m = new BMSModel();
			m.setMode(Mode.BEAT_7K);
			m.setAllTimeLine(new TimeLine[0]);
			set(livePlayer, MainState.class, "main", main);
			set(livePlayer, MainState.class, "resource", liveRes);
			set(livePlayer, MainState.class, "timer", new TimerManager());
			set(livePlayer, BMSPlayer.class, "model", m);
			set(livePlayer, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(main, MainController.class, "current", livePlayer);

			// Hold LN lane 0
			JudgeEventQueue queue = realInput.getJudgeEventQueue();
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long genBefore = getInputBoundaryGeneration(realInput);

			// Open Hotkey Menu during STATE_PLAY
			main.toggleHotkeyMenu();
			check(main.isHotkeyMenuOpen(), "Hotkey Menu open");
			check(realInput.isLiveMenuInput(), "Hotkey Menu activates liveMenuInput=true");
			check(!realInput.isOverlayInput(), "Hotkey Menu NEVER sets overlayInput=true");
			checkEq(genBefore, getInputBoundaryGeneration(realInput), "0 inputBoundaryGeneration increments on Hotkey Menu open");
			check(realInput.getKeyState(0) && queue.available() == 1, "LN lane 0 held with 0 synthetic key-ups");

			// ESC press closes Hotkey Menu in 1 press WITHOUT opening root ESC menu!
			main.toggleInGameMenu();
			check(!main.isHotkeyMenuOpen(), "ESC closed Hotkey Menu in 1 press");
			check(!escMenuState.isOpen(), "ESC did NOT open root ESC menu on same press");
			check(!realInput.isLiveMenuInput(), "liveMenuInput cleared after closing Hotkey Menu");
			checkEq(genBefore, getInputBoundaryGeneration(realInput), "0 inputBoundaryGeneration increments on close");
			check(realInput.getKeyState(0) && queue.available() == 1, "LN lane 0 STILL held after Hotkey Menu close");

			realInput.keyboardKeyChanged(80_000L, 0, false);
			JudgeEventQueue.Batch batch = new JudgeEventQueue.Batch();
			queue.drain(batch);
			checkEq(2, batch.size, "JudgeEventQueue has ONLY genuine press + release");

			// 4. SkinSettingsController.java and SkinSettingsPanel.java still have ZERO references to SkinPropertyMapper!
			String scSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsController.java"), StandardCharsets.UTF_8);
			String spSrc = Files.readString(Path.of("src/bms/player/beatoraja/menu/SkinSettingsPanel.java"), StandardCharsets.UTF_8);
			check(!scSrc.contains("SkinPropertyMapper"), "SkinSettingsController has ZERO SkinPropertyMapper refs");
			check(!spSrc.contains("SkinPropertyMapper"), "SkinSettingsPanel has ZERO SkinPropertyMapper refs");
		} finally {
			if (realInput != null) {
				realInput.dispose();
			}
			Gdx.input = previousGdxInput;
			deleteTree(tempDir);
		}
		passedSections++;
	}

	// ---- Fixtures & Helpers --------------------------------------------------------------------

	static final class Wave3PlayFixture {
		final Config config = new Config();
		final PlayerConfig playerConfig = new PlayerConfig();
		final MainController main;
		final InGameMenuState menuState = new InGameMenuState();
		final BMSPlayerInputProcessor input;
		final PlayerResource resource;
		final TimerManager timer = new TimerManager();
		final BMSModel model = new BMSModel();
		final LaneRenderer laneRenderer;
		final LaneRenderer battle2PLaneRenderer;
		final JudgeManager judgeManager;
		final PlaySkin playSkin;
		final SpeedTrackingBMSPlayer player;
		final ControlInputProcessor control;
		final AtomicInteger lastPlaySpeed = new AtomicInteger(100);

		Wave3PlayFixture(BMSPlayerMode playMode, boolean battle) throws Exception {
			this(playMode, battle, null);
		}

		Wave3PlayFixture(BMSPlayerMode playMode, boolean battle, Path tempPlayerRoot) throws Exception {
			playerConfig.setId("wave3player");
			playerConfig.setName("Wave3Player");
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
			pc7.setLanecovermarginhigh(0.01f);

			if (tempPlayerRoot != null) {
				config.setPlayerpath(tempPlayerRoot.toString());
				config.setPlayername(playerConfig.getId());
				Files.createDirectories(tempPlayerRoot.resolve(playerConfig.getId()));
				check(PlayerConfig.writeWithResult(tempPlayerRoot.toString(), playerConfig), "wrote initial wave3player");
			}

			input = KeyboardQueueTestSupport.input(playerConfig.getMode7().getKeyboardConfig());
			input.setKeyboardConfig(playerConfig.getMode7().getKeyboardConfig());
			set(input, BMSPlayerInputProcessor.class, "analogScroll", true);
			set(input, BMSPlayerInputProcessor.class, "lastAnalogValue", new float[256]);
			set(input, BMSPlayerInputProcessor.class, "analogLastResetTime", new long[256]);

			main = allocate(MainController.class);
			SkinOffset[] offsets = new SkinOffset[MainController.offsetCount];
			Arrays.setAll(offsets, i -> new SkinOffset());
			set(main, MainController.class, "offset", offsets);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "input", input);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);

			resource = allocate(PlayerResource.class);
			set(resource, PlayerResource.class, "config", config);
			set(resource, PlayerResource.class, "pconfig", playerConfig);
			resource.setPlayMode(playMode);
			SongData song = new SongData();
			song.setNotes(10);
			set(resource, PlayerResource.class, "songdata", song);

			model.setMode(Mode.BEAT_7K);
			model.setAllTimeLine(new TimeLine[0]);

			laneRenderer = allocate(LaneRenderer.class);
			set(laneRenderer, LaneRenderer.class, "config", playerConfig);
			PlayConfig runtime = pc7.clone();
			set(laneRenderer, LaneRenderer.class, "playconfig", runtime);
			set(laneRenderer, LaneRenderer.class, "basebpm", 120d);
			set(laneRenderer, LaneRenderer.class, "nowbpm", 120d);
			set(laneRenderer, LaneRenderer.class, "basehispeed", 2.0f);
			set(laneRenderer, LaneRenderer.class, "hispeedmargin", 0.25f);
			set(laneRenderer, LaneRenderer.class, "currentduration", 500);

			if (battle) {
				battle2PLaneRenderer = allocate(LaneRenderer.class);
				PlayConfig runtime2P = pc7.clone();
				set(battle2PLaneRenderer, LaneRenderer.class, "playconfig", runtime2P);
				set(battle2PLaneRenderer, LaneRenderer.class, "basebpm", 120d);
				set(battle2PLaneRenderer, LaneRenderer.class, "nowbpm", 120d);
				set(battle2PLaneRenderer, LaneRenderer.class, "basehispeed", 2.0f);
				set(battle2PLaneRenderer, LaneRenderer.class, "hispeedmargin", 0.25f);
				set(battle2PLaneRenderer, LaneRenderer.class, "currentduration", 500);
			} else {
				battle2PLaneRenderer = null;
			}

			player = allocate(SpeedTrackingBMSPlayer.class);
			player.speedRef = lastPlaySpeed;
			player.battleFlag = battle;
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", timer);
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			set(player, BMSPlayer.class, "settingsResolver", new SettingsResolver(playerConfig));
			set(player, BMSPlayer.class, "playSettingsStart", runtime.clone());
			if (battle2PLaneRenderer != null) {
				set(player, BMSPlayer.class, "battleLaneRenderer", battle2PLaneRenderer);
			}

			ScoreData score = new ScoreData();
			score.setNotes(10);
			judgeManager = allocate(JudgeManager.class);
			set(judgeManager, AbstractJudgeManager.class, "score", score);
			set(player, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[] {
					new BMSPlayer.PlayerProperty(laneRenderer, judgeManager, null, null)
			});

			SkinHeader h = new SkinHeader();
			h.setSkinType(SkinType.PLAY_7KEYS);
			h.setSourceResolution(Resolution.HD);
			h.setDestinationResolution(Resolution.HD);
			playSkin = new PlaySkin(h) {
				@Override public void prepare(MainState state) {}
				@Override public void dispose() {}
			};
			player.setSkin(playSkin);

			control = new ControlInputProcessor(player, playMode);
			set(player, BMSPlayer.class, "control", control);
			set(main, MainController.class, "current", player);
			set(main, MainController.class, "resource", resource);
		}
	}

	private static final class SpeedTrackingBMSPlayer extends BMSPlayer {
		AtomicInteger speedRef;
		boolean battleFlag;
		@Override public void play(bms.player.beatoraja.SystemSoundManager.SoundType sound) {}

		SpeedTrackingBMSPlayer() {
			super(null, null);
		}

		@Override
		public boolean isBattle() {
			return battleFlag;
		}

		@Override
		public void setPlaySpeed(int playspeed) {
			if (speedRef != null) {
				speedRef.set(playspeed);
			}
		}
	}

	private static SkinImage makeDestImage(TextureRegion region, int timerId, float x, float y, float w, float h, int offsetId) {
		SkinImage img = new SkinImage(new TextureRegion[] { region }, timerId, 0);
		img.setDestination(0, x, y, w, h, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, timerId, 0, 0, 0, offsetId);
		return img;
	}

	private static SkinImage makeAnimatedBlinkingJudgeImage(TextureRegion[] frames, int timerId) {
		SkinImage img = new SkinImage(frames, timerId, 300); // 3 frames over 300ms
		// Cyclic blink: 0ms alpha=255 -> 100ms alpha=80 -> 200ms alpha=255 (loop=0)
		img.setDestination(0, 100, 100, 120, 40, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, timerId, 0, 0, 0, 0);
		img.setDestination(100, 100, 100, 120, 40, 0, 80, 255, 255, 255, 0, 0, 0, 0, 0, timerId, 0, 0, 0, 0);
		img.setDestination(200, 100, 100, 120, 40, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, timerId, 0, 0, 0, 0);
		return img;
	}

	private static int evalIntProp(int propertyId, MainState state) {
		IntegerProperty prop = IntegerPropertyFactory.getIntegerProperty(propertyId);
		check(prop != null, "IntegerProperty exists for id=" + propertyId);
		return prop.get(state);
	}

	private static void pressControlDigit(Wave3PlayFixture fx, ControlKeys digit) throws Exception {
		setControlKey(fx.input, digit, true, 1000L);
		fx.control.input();
		setControlKey(fx.input, digit, false, Long.MIN_VALUE);
	}

	private static void setControlNanoClock(ControlInputProcessor control, AtomicLong fakeNow) throws Exception {
		Method m = ControlInputProcessor.class.getDeclaredMethod("setNanoClockForTest", LongSupplier.class);
		m.setAccessible(true);
		m.invoke(control, (LongSupplier) fakeNow::get);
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

	private static Object getStaticField(Class<?> owner, String name) throws Exception {
		Field f = owner.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(null);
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
