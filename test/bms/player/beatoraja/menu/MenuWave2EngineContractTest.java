package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import com.badlogic.gdx.Input.Keys;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.BMSResource;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.SystemSoundManager;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.menu.KeyConfigMenuController.DeviceSlot;
import bms.player.beatoraja.play.AbstractJudgeManager;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.ControlInputProcessor;
import bms.player.beatoraja.play.JudgeManager;
import bms.player.beatoraja.play.LaneRenderer;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.song.SongData;

/**
 * Headless contract tests for Built-In Settings Menu Wave 2 D1 engine/controller contracts:
 * <ol>
 *   <li>#1950/#1992 ESC 100ms short-press threshold, full-hold linear 0..1 progress,
 *       {@code isEscAbortRingVisible (>100ms)}, and {@code consumeEscAbortTriggered()} /
 *       {@code getEscAbortTriggeredNanos()} surviving real {@link BMSPlayer#stopPlay()},
 *       {@code suppressInGameMenuEscHold()}, and {@code STATE_FAILED} / {@code STATE_PRACTICE_FINISHED}
 *       while {@code START+SELECT} never triggers it and {@code restartFromInGameMenu()} clears it.</li>
 *   <li>#1976 Pure read-only {@link KeyConfigMenuController#getSlotBindingText(PlaySide, int, DeviceSlot, int)}
 *       for SP 1P+2P simultaneous display with zero side effects (no play-side switch, no disk persist,
 *       no input reset, no capture cancel, no lazy {@code rightSideInput} allocation) plus DP row mapping.</li>
 *   <li>#1978/#1992 Persisted 5-level {@code menuWidthMode} ({@code 0..4}) in {@link PlayerConfig} and
 *       {@link InGameMenuController} with clamping, no-op {@code true}, legacy JSON default {@code 0},
 *       {@link PreviewGuard} block, and disk-write-failure rollback returning {@code false}.</li>
 * </ol>
 */
public final class MenuWave2EngineContractTest {

	private static final long MS_TO_NS = 1_000_000L;
	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		runAll();
	}

	public static void runAll() throws Exception {
		passedSections = 0;
		testSection1EscAbortSurvivalThroughRealStopPlayAndStartSelectIsolation();
		testSection2ReadOnlyKeySlotBindingTextZeroSideEffects();
		testSection3PersistedFiveLevelMenuWidthModeAndRollback();
		testSection4ConfigurablePressDurationsAndLiveRuntimeSync();
		testSection5MenuGaugeEditAndPlayReadOnlyGuard();
		System.out.println("MenuWave2EngineContractTest PASSED (" + passedSections
				+ "/5 sections: ESC 100ms & real stopPlay abort signal survival, "
				+ "pure read-only SP 1P+2P/DP getSlotBindingText, persisted 5-level menuWidthMode 0..4 & rollback, "
				+ "configurable ESC short/long & START+SELECT exit press durations + short<abort constraint, "
				+ "overview setMenuGauge 0..5 + play read-only + rollback)");
	}

	// ---- Section 1: ESC 100ms + abort trigger survival through real BMSPlayer.stopPlay() --------

	private static void testSection1EscAbortSurvivalThroughRealStopPlayAndStartSelectIsolation() throws Exception {
		// 1A. Real BMSPlayer.stopPlay() transitions STATE_PLAY -> STATE_FAILED + TIMER_FAILED + suppressInGameMenuEscHold(),
		//     yet consumeEscAbortTriggered() & getEscAbortTriggeredNanos() MUST survive for same-frame HUD red flash!
		{
			EscPlayFixture fx = new EscPlayFixture(BMSPlayer.STATE_PLAY, 1000);
			AtomicLong clock = fx.fakeNow;

			setControlKey(fx.input, ControlKeys.ESCAPE, true, 100L);
			fx.control.input();
			check(fx.player.isEscAbortHolding(), "holding ESC at 0ms");
			check(!fx.player.isEscAbortRingVisible(), "ring hidden at 0ms");
			checkFloat(0f, fx.player.getEscAbortHoldProgress(), "progress 0f at 0ms");

			// Exact 100ms: still holding, progress == 0.1f (full-hold linear including first 100ms), ring still hidden
			clock.addAndGet(100L * MS_TO_NS);
			fx.control.input();
			check(fx.player.isEscAbortHolding(), "still holding ESC at 100ms");
			check(!fx.player.isEscAbortRingVisible(), "ring still hidden at exact 100ms");
			checkFloat(0.10f, fx.player.getEscAbortHoldProgress(), "full-hold linear progress == 0.10f at 100ms/1000ms");

			// 101ms: ring becomes visible, progress == 0.101f
			clock.addAndGet(1L * MS_TO_NS);
			fx.control.input();
			check(fx.player.isEscAbortRingVisible(), "ring visible at 101ms");
			check(fx.player.getEscAbortHoldProgress() > 0.10f && fx.player.getEscAbortHoldProgress() < 0.11f,
					"progress ~0.101f at 101ms");

			// Reach 1000ms -> LONG_ABORT latches trigger BEFORE real stopPlay() transitions state to STATE_FAILED!
			clock.addAndGet(899L * MS_TO_NS);
			final long abortNanos = clock.get();
			fx.control.input();

			// Verify real stopPlay() actually ran and entered STATE_FAILED + TIMER_FAILED (native shutter active)
			checkEq(BMSPlayer.STATE_FAILED, getIntField(fx.player, BMSPlayer.class, "state"),
					"real stopPlay() transitioned state to STATE_FAILED");
			check(fx.timer.isTimerOn(SkinProperty.TIMER_FAILED), "real stopPlay() started TIMER_FAILED shutter");
			check(!fx.player.isEscAbortHolding(), "isEscAbortHolding() is false in STATE_FAILED");
			check(!fx.player.isEscAbortRingVisible(), "isEscAbortRingVisible() is false in STATE_FAILED");
			checkFloat(0f, fx.player.getEscAbortHoldProgress(), "getEscAbortHoldProgress() is 0f in STATE_FAILED");

			// CRITICAL #1950/#1992 invariant: trigger survives stopPlay() + suppressInGameMenuEscHold() + STATE_FAILED!
			checkEq(abortNanos, fx.player.getEscAbortTriggeredNanos(),
					"getEscAbortTriggeredNanos() survives real stopPlay() & STATE_FAILED");
			check(fx.player.consumeEscAbortTriggered(),
					"consumeEscAbortTriggered() returns true on same frame after real stopPlay() & STATE_FAILED");
			check(!fx.player.consumeEscAbortTriggered(),
					"consumeEscAbortTriggered() is strictly one-shot (2nd call returns false)");
			checkEq(abortNanos, fx.player.getEscAbortTriggeredNanos(),
					"getEscAbortTriggeredNanos() stays intact after edge consumption");

			// Releasing ESC and pressing/holding again in STATE_FAILED must NOT fire a phantom second flash
			setControlKey(fx.input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
			clock.addAndGet(50L * MS_TO_NS);
			fx.control.input();
			setControlKey(fx.input, ControlKeys.ESCAPE, true, 200L);
			clock.addAndGet(50L * MS_TO_NS);
			fx.control.input();
			clock.addAndGet(1500L * MS_TO_NS);
			fx.control.input();
			check(!fx.player.consumeEscAbortTriggered(),
					"holding ESC while already in STATE_FAILED never latches a second red flash");
			checkEq(abortNanos, fx.player.getEscAbortTriggeredNanos(),
					"abortTriggeredNanos unchanged by ESC hold in STATE_FAILED");
		}

		// 1B. STATE_READY abort via real stopPlay() (-> STATE_PRACTICE_FINISHED + TIMER_FADEOUT) also preserves signal
		{
			EscPlayFixture fx = new EscPlayFixture(BMSPlayer.STATE_READY, 400);
			setControlKey(fx.input, ControlKeys.ESCAPE, true, 100L);
			fx.control.input();
			fx.fakeNow.addAndGet(400L * MS_TO_NS);
			final long abortNanos = fx.fakeNow.get();
			fx.control.input();
			checkEq(BMSPlayer.STATE_PRACTICE_FINISHED, getIntField(fx.player, BMSPlayer.class, "state"),
					"STATE_READY stopPlay transitions to STATE_PRACTICE_FINISHED");
			check(fx.timer.isTimerOn(SkinProperty.TIMER_FADEOUT), "STATE_READY stopPlay starts TIMER_FADEOUT");
			check(fx.player.consumeEscAbortTriggered(), "STATE_READY LONG_ABORT survives stopPlay()");
			checkEq(abortNanos, fx.player.getEscAbortTriggeredNanos(), "STATE_READY records abortNanos");
		}

		// 1C. START + SELECT exit MUST NEVER set escAbortTriggered or escAbortTriggeredNanos
		{
			EscPlayFixture fx = new EscPlayFixture(BMSPlayer.STATE_PLAY, 1000);
			fx.playerConfig.setExitPressDuration(0);
			fx.input.startChanged(true);
			fx.input.setSelectPressed(true);
			// Set exitpressedtime far in the past so start+select triggers immediately without Thread.sleep
			set(fx.control, ControlInputProcessor.class, "exitpressedtime", System.currentTimeMillis() - 10_000L);
			fx.control.input();
			checkEq(BMSPlayer.STATE_FAILED, getIntField(fx.player, BMSPlayer.class, "state"),
					"START+SELECT calls real stopPlay() -> STATE_FAILED");
			check(!fx.player.consumeEscAbortTriggered(), "START+SELECT exit must NEVER set escAbortTriggered");
			checkEq(0L, fx.player.getEscAbortTriggeredNanos(), "START+SELECT exit keeps escAbortTriggeredNanos == 0");
		}

		// 1D. clearEscAbortTriggered() / restart resets abort signal cleanly
		{
			EscPlayFixture fx = new EscPlayFixture(BMSPlayer.STATE_PLAY, 500);
			setControlKey(fx.input, ControlKeys.ESCAPE, true, 100L);
			fx.control.input();
			fx.fakeNow.addAndGet(500L * MS_TO_NS);
			fx.control.input();
			check(fx.player.getEscAbortTriggeredNanos() > 0L, "abort nanos populated");
			fx.control.clearEscAbortTriggered();
			check(!fx.player.consumeEscAbortTriggered(), "clearEscAbortTriggered clears pending flag");
			checkEq(0L, fx.player.getEscAbortTriggeredNanos(), "clearEscAbortTriggered resets nanos to 0");
		}

		// 1E. Bridge methods on InGameMenuOverlay compile & exist with exact #1992 signatures
		{
			Method m3 = InGameMenuOverlay.class.getMethod("drawEscAbortProgress", float.class, long.class, boolean.class);
			checkEq(void.class, m3.getReturnType(), "drawEscAbortProgress(float,long,boolean) returns void");
			Method m2 = InGameMenuOverlay.class.getMethod("drawEscAbortProgress", float.class, long.class);
			checkEq(void.class, m2.getReturnType(), "legacy drawEscAbortProgress(float,long) preserved");
			Method mFlash = InGameMenuOverlay.class.getMethod("isEscAbortFlashActive");
			checkEq(boolean.class, mFlash.getReturnType(), "isEscAbortFlashActive() returns boolean");
		}

		passedSections++;
	}

	// ---- Section 2: Pure read-only KeyConfigMenuController.getSlotBindingText(PlaySide,...) -----

	private static void testSection2ReadOnlyKeySlotBindingTextZeroSideEffects() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-kc-readonly-");
		try {
			Config config = new Config();
			Path playersDir = tempDir.resolve("players");
			Files.createDirectories(playersDir.resolve("p1"));
			config.setPlayerpath(playersDir.toString());

			PlayerConfig player = new PlayerConfig();
			player.setId("p1");
			player.setActivePlaySide(PlaySide.P1);
			// Ensure rightSideInput is initially NULL to prove peekPlayInputConfig does NOT lazily allocate it!
			set(player, PlayerConfig.class, "rightSideInput", null);
			check(PlayerConfig.writeWithResult(config.getPlayerpath(), player), "seed player config");
			Path playerJson = playersDir.resolve("p1").resolve("config_player.json");
			byte[] diskBytesBefore = Files.readAllBytes(playerJson);

			BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(player.getMode7().getKeyboardConfig());
			input.setKeyState(0, true, 12345L); // held key must NOT be reset!

			MainController main = allocate(MainController.class);
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "input", input);

			KeyConfigMenuController kc = new KeyConfigMenuController(main);
			kc.onOpen(Mode.BEAT_7K);
			checkEq(Mode.BEAT_7K, kc.getActiveMode(), "opened on BEAT_7K");
			checkEq(PlaySide.P1, kc.getActivePlaySide(), "active side is P1");
			kc.consumeDirty(); // clear dirty flag

			// Start an active capture on row 0 KEYBOARD — read-only P2 queries MUST NOT cancel it!
			check(kc.startCapture(0, DeviceSlot.KEYBOARD), "start capture on row 0 KEYBOARD");
			check(kc.isCapturingKey(), "capture is active");
			kc.consumeDirty();

			// Case A: rightSideInput is NULL -> P2 read-only query falls back to P1 defaults WITHOUT allocating rightSideInput!
			String p1Row0Kb = kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.KEYBOARD, 0);
			String p2Row0Kb = kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.KEYBOARD, 0);
			check(!p1Row0Kb.isEmpty(), "P1 row 0 keyboard binding present: " + p1Row0Kb);
			checkEq(p1Row0Kb, p2Row0Kb, "unmaterialized P2 matches P1 default text");
			Field rightSideInputField = PlayerConfig.class.getDeclaredField("rightSideInput");
			rightSideInputField.setAccessible(true);
			check(rightSideInputField.get(player) == null,
					"read-only P2 query MUST NOT lazily allocate PlayerConfig.rightSideInput");
			checkEq(PlaySide.P1, kc.getActivePlaySide(), "active side stayed P1");
			checkEq(PlaySide.P1, player.getActivePlaySide(), "PlayerConfig.activePlaySide stayed P1");
			check(kc.isCapturingKey() && kc.getCaptureSlot() == DeviceSlot.KEYBOARD,
					"read-only P2 query MUST NOT cancel active capture");
			check(!kc.consumeDirty(), "read-only P2 query MUST NOT mark controller dirty");
			check(input.getKeyState(0), "read-only P2 query MUST NOT reset live input key state");
			check(Arrays.equals(diskBytesBefore, Files.readAllBytes(playerJson)),
					"read-only P2 query MUST NOT write config_player.json");

			// Case B: Distinct P1 & P2 bindings across Keyboard (col 0 & col 1 + START), C1, MIDI
			PlayModeConfig p1Cfg = player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
			PlayModeConfig p2Cfg = player.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P2);
			p1Cfg.getKeyboardConfig().getKeyAssign()[0] = Keys.Z;
			p1Cfg.getKeyboardConfig().ensureSecondaryKeyAssign()[0] = Keys.A;
			p1Cfg.getKeyboardConfig().setStart(Keys.Q);
			p1Cfg.getController()[0].getKeyAssign()[0] = 0; // BM1
			p1Cfg.getController()[0].ensureSecondaryKeyAssign()[0] = 1; // BM2
			p1Cfg.getMidiConfig().setKeyAssign(0, new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60));

			p2Cfg.getKeyboardConfig().getKeyAssign()[0] = Keys.M;
			p2Cfg.getKeyboardConfig().ensureSecondaryKeyAssign()[0] = Keys.N;
			p2Cfg.getKeyboardConfig().setStart(Keys.P);
			p2Cfg.getController()[0].getKeyAssign()[0] = 5; // BM6
			p2Cfg.getController()[0].ensureSecondaryKeyAssign()[0] = 6; // BM7
			p2Cfg.getMidiConfig().setKeyAssign(0, new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 72));

			// Query BOTH P1 and P2 while active side is still P1 and capture is STILL running
			checkEq("Z", kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.KEYBOARD, 0), "P1 row0 KB col0");
			checkEq("A", kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.KEYBOARD, 1), "P1 row0 KB col1");
			checkEq("Q", kc.getSlotBindingText(PlaySide.P1, 9, DeviceSlot.KEYBOARD, 0), "P1 START KB col0");
			checkEq(BMControllerInputProcessor.BMKeys.toString(0),
					kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.CONTROLLER_1, 0), "P1 row0 C1 col0");
			checkEq(BMControllerInputProcessor.BMKeys.toString(1),
					kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.CONTROLLER_1, 1), "P1 row0 C1 col1");
			checkEq("", kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.CONTROLLER_2, 0), "SP has no C2");
			checkEq(new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60).toString(),
					kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.MIDI, 0), "P1 row0 MIDI col0");

			checkEq("M", kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.KEYBOARD, 0), "P2 row0 KB col0");
			checkEq("N", kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.KEYBOARD, 1), "P2 row0 KB col1");
			checkEq("P", kc.getSlotBindingText(PlaySide.P2, 9, DeviceSlot.KEYBOARD, 0), "P2 START KB col0");
			checkEq(BMControllerInputProcessor.BMKeys.toString(5),
					kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.CONTROLLER_1, 0), "P2 row0 C1 col0");
			checkEq(BMControllerInputProcessor.BMKeys.toString(6),
					kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.CONTROLLER_1, 1), "P2 row0 C1 col1");
			checkEq("", kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.CONTROLLER_2, 0), "SP P2 has no C2");
			checkEq(new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 72).toString(),
					kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.MIDI, 0), "P2 row0 MIDI col0");

			// null side defaults to current active side (P1)
			checkEq("Z", kc.getSlotBindingText(null, 0, DeviceSlot.KEYBOARD, 0), "null side uses current P1");
			// Invalid bounds & DeviceSlot.ALL & null slot safely return ""
			checkEq("", kc.getSlotBindingText(PlaySide.P2, -1, DeviceSlot.KEYBOARD, 0), "negative row -> empty");
			checkEq("", kc.getSlotBindingText(PlaySide.P2, 999, DeviceSlot.KEYBOARD, 0), "OOB row -> empty");
			checkEq("", kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.ALL, 0), "DeviceSlot.ALL -> empty");
			checkEq("", kc.getSlotBindingText(PlaySide.P2, 0, null, 0), "null slot -> empty");

			// Still capturing, still on P1, still not dirty, live input still untouched, disk still untouched!
			check(kc.isCapturingKey(), "capture STILL active after all P1+P2 read-only queries");
			checkEq(PlaySide.P1, kc.getActivePlaySide(), "side STILL P1 after all P1+P2 queries");
			check(!kc.consumeDirty(), "dirty STILL false after all P1+P2 queries");
			check(input.getKeyState(0), "live input key 0 STILL held");
			check(Arrays.equals(diskBytesBefore, Files.readAllBytes(playerJson)), "disk STILL untouched");

			// Case C: DP mode (BEAT_14K) ignores PlaySide and reads existing 14K row mapping + both C1 & C2
			kc.cancelCapture();
			kc.selectMode(Mode.BEAT_14K);
			PlayModeConfig dpCfg = player.getPlayConfig(Mode.BEAT_14K);
			dpCfg.getKeyboardConfig().getKeyAssign()[0] = Keys.Z;   // row 0 = 1P-1 KEY
			dpCfg.getKeyboardConfig().getKeyAssign()[9] = Keys.U;   // row 9 = 2P-1 KEY
			dpCfg.getController()[0].getKeyAssign()[0] = 2;         // C1 row 0
			dpCfg.getController()[1].getKeyAssign()[9] = 4;         // C2 row 9
			checkEq("Z", kc.getSlotBindingText(PlaySide.P1, 0, DeviceSlot.KEYBOARD, 0), "DP row0 via P1");
			checkEq("Z", kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.KEYBOARD, 0), "DP row0 ignores P2 side");
			checkEq("U", kc.getSlotBindingText(PlaySide.P1, 9, DeviceSlot.KEYBOARD, 0), "DP row9 2P-1 via P1");
			checkEq("U", kc.getSlotBindingText(PlaySide.P2, 9, DeviceSlot.KEYBOARD, 0), "DP row9 2P-1 via P2");
			checkEq(BMControllerInputProcessor.BMKeys.toString(2),
					kc.getSlotBindingText(PlaySide.P2, 0, DeviceSlot.CONTROLLER_1, 0), "DP C1 row0");
			checkEq(BMControllerInputProcessor.BMKeys.toString(4),
					kc.getSlotBindingText(PlaySide.P1, 9, DeviceSlot.CONTROLLER_2, 0), "DP C2 row9");
		} finally {
			deleteRecursively(tempDir);
		}
		passedSections++;
	}

	// ---- Section 3: Persisted 5-level menuWidthMode (0..4) + clamping + failure rollback --------

	private static void testSection3PersistedFiveLevelMenuWidthModeAndRollback() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-menu-width-");
		try {
			Config config = new Config();
			Path playersDir = tempDir.resolve("players");
			Files.createDirectories(playersDir.resolve("wplayer"));
			config.setPlayerpath(playersDir.toString());

			// 3A. Legacy JSON omitting menuWidthMode defaults cleanly to 0 (Auto); out-of-range JSON clamps to [0..4]
			Path legacyFile = playersDir.resolve("wplayer").resolve("config_player.json");
			Files.writeString(legacyFile, "{\"id\":\"wplayer\",\"name\":\"Legacy\"}\n", StandardCharsets.UTF_8);
			PlayerConfig loadedLegacy = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer");
			checkEq(0, loadedLegacy.getMenuWidthMode(), "legacy JSON omitting menuWidthMode defaults to 0");

			Files.writeString(legacyFile, "{\"id\":\"wplayer\",\"name\":\"High\",\"menuWidthMode\":99}\n", StandardCharsets.UTF_8);
			PlayerConfig loadedHigh = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer");
			checkEq(4, loadedHigh.getMenuWidthMode(), "out-of-range high JSON menuWidthMode clamps to 4");

			Files.writeString(legacyFile, "{\"id\":\"wplayer\",\"name\":\"Low\",\"menuWidthMode\":-7}\n", StandardCharsets.UTF_8);
			PlayerConfig loadedLow = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer");
			checkEq(0, loadedLow.getMenuWidthMode(), "out-of-range low JSON menuWidthMode clamps to 0");

			// 3B. Controller get/set for all 5 modes [0..4], clamping, same-value no-op true, and JSON round-trip
			PlayerConfig player = new PlayerConfig();
			player.setId("wplayer");
			check(PlayerConfig.writeWithResult(config.getPlayerpath(), player), "seed wplayer config");

			MainController main = allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "inGameMenuState", menuState);
			InGameMenuController ctrl = new InGameMenuController(main);

			checkEq(0, ctrl.getMenuWidthMode(), "initial menuWidthMode == 0");

			// Same-value no-op (0 -> 0 and clamped -5 -> 0) returns true without rewriting disk
			byte[] bytesBeforeNoop = Files.readAllBytes(legacyFile);
			long mtimeBeforeNoop = Files.getLastModifiedTime(legacyFile).toMillis();
			check(ctrl.setMenuWidthMode(0), "same-value setMenuWidthMode(0) returns true");
			check(ctrl.setMenuWidthMode(-5), "clamped same-value setMenuWidthMode(-5 -> 0) returns true");
			check(!ctrl.isStatusError(), "no-op does not set statusError");
			check(Arrays.equals(bytesBeforeNoop, Files.readAllBytes(legacyFile)), "no-op does not mutate disk");
			checkEq(mtimeBeforeNoop, Files.getLastModifiedTime(legacyFile).toMillis(), "no-op does not rewrite disk");

			// Cycle through all 5 modes 1, 2, 3, 4, 0 and verify disk persistence each time
			for (int mode : new int[] { 1, 2, 3, 4, 0 }) {
				check(ctrl.setMenuWidthMode(mode), "setMenuWidthMode(" + mode + ") succeeds");
				checkEq(mode, ctrl.getMenuWidthMode(), "in-memory menuWidthMode == " + mode);
				checkEq(mode, player.getMenuWidthMode(), "PlayerConfig.menuWidthMode == " + mode);
				check(!ctrl.isStatusError(), "successful save clears statusError");
				PlayerConfig reloaded = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer");
				checkEq(mode, reloaded.getMenuWidthMode(), "reloaded disk menuWidthMode == " + mode);
			}

			// Out-of-range high clamping (99 -> 4) & low clamping (-12 -> 0)
			check(ctrl.setMenuWidthMode(99), "setMenuWidthMode(99) clamps to 4 and saves");
			checkEq(4, ctrl.getMenuWidthMode(), "99 clamped to 4");
			checkEq(4, PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer").getMenuWidthMode(), "4 persisted");
			check(ctrl.setMenuWidthMode(-12), "setMenuWidthMode(-12) clamps to 0 and saves");
			checkEq(0, ctrl.getMenuWidthMode(), "-12 clamped to 0");
			checkEq(0, PlayerConfig.readPlayerConfig(config.getPlayerpath(), "wplayer").getMenuWidthMode(), "0 persisted");

			// Set to 2 (Standard 76%) as baseline for guard & failure tests
			check(ctrl.setMenuWidthMode(2), "set baseline width mode 2");
			byte[] baselineBytes = Files.readAllBytes(legacyFile);

			// 3C. PreviewGuard blocks write and returns false without changing memory or disk
			PreviewSandbox sandbox = new PreviewSandbox();
			AtomicBoolean previewResult = new AtomicBoolean(true);
			PreviewGuard.run(sandbox, () -> previewResult.set(ctrl.setMenuWidthMode(3)));
			check(!previewResult.get(), "PreviewGuard blocks setMenuWidthMode returning false");
			checkEq(2, ctrl.getMenuWidthMode(), "PreviewGuard leaves menuWidthMode unchanged at 2");
			check(ctrl.isStatusError(), "PreviewGuard sets statusError");
			check(Arrays.equals(baselineBytes, Files.readAllBytes(legacyFile)), "PreviewGuard leaves disk untouched");

			// 3D. Disk write failure rolls back in-memory value, sets error status, and returns false
			Path blocker = tempDir.resolve("width-disk-blocker");
			Files.writeString(blocker, "blocked", StandardCharsets.UTF_8);
			String origPlayerPath = config.getPlayerpath();
			config.setPlayerpath(blocker.toString());
			try {
				check(!ctrl.setMenuWidthMode(4), "disk write failure returns false");
				checkEq(2, ctrl.getMenuWidthMode(), "disk write failure rolls back in-memory menuWidthMode to 2");
				checkEq(2, player.getMenuWidthMode(), "disk write failure rolls back PlayerConfig.menuWidthMode to 2");
				check(ctrl.isStatusError(), "disk write failure sets statusError");
				check(!ctrl.getStatusMessage().isEmpty(), "disk write failure sets non-empty status message");
				check(Arrays.equals(baselineBytes, Files.readAllBytes(legacyFile)),
						"disk write failure leaves original config_player.json untouched");
			} finally {
				config.setPlayerpath(origPlayerPath);
			}

			// 3E. Null player/config returns 0 on get and false on set
			set(main, MainController.class, "player", null);
			checkEq(0, ctrl.getMenuWidthMode(), "null player defaults getMenuWidthMode() to 0");
			check(!ctrl.setMenuWidthMode(3), "null player setMenuWidthMode returns false");
			check(ctrl.isStatusError(), "null player sets statusError");
		} finally {
			deleteRecursively(tempDir);
		}
		passedSections++;
	}

	// ---- Section 4: Configurable ESC short/long & START+SELECT exit press durations (#1600/#1997)

	private static void testSection4ConfigurablePressDurationsAndLiveRuntimeSync() throws Exception {
		// 4A. EscHoldTracker.normalizeShortPressDurationMs clamping & short < abort invariant
		checkEq(100L, EscHoldTracker.normalizeShortPressDurationMs(0L, 1000L), "0 -> default 100ms");
		checkEq(100L, EscHoldTracker.normalizeShortPressDurationMs(-50L, 1000L), "negative -> default 100ms");
		checkEq(50L, EscHoldTracker.normalizeShortPressDurationMs(10L, 1000L), "10 -> min 50ms");
		checkEq(50L, EscHoldTracker.normalizeShortPressDurationMs(50L, 1000L), "50 preserved");
		checkEq(240L, EscHoldTracker.normalizeShortPressDurationMs(240L, 1000L), "240 preserved");
		checkEq(500L, EscHoldTracker.normalizeShortPressDurationMs(999L, 1000L), "999 -> max 500ms");
		checkEq(250L, EscHoldTracker.normalizeShortPressDurationMs(400L, 300L), "400 clamped to abort(300)-50 = 250ms");
		checkEq(150L, EscHoldTracker.normalizeShortPressDurationMs(200L, 200L), "200 clamped to abort(200)-50 = 150ms");
		checkEq(150L, EscHoldTracker.normalizeShortPressDurationMs(500L, 200L), "500 clamped to abort(200)-50 = 150ms");

		// 4B. PlayerConfig & JSON persistence + cross-field clamping in BOTH directions
		Path tempDir = Files.createTempDirectory("wave2-press-durations-");
		try {
			Config config = new Config();
			Path playersDir = tempDir.resolve("players");
			Files.createDirectories(playersDir.resolve("p_dur"));
			config.setPlayerpath(playersDir.toString());

			Path jsonPath = playersDir.resolve("p_dur").resolve("config_player.json");
			// Legacy JSON omitting escShortPressDuration defaults to 100ms
			Files.writeString(jsonPath, "{\"id\":\"p_dur\",\"name\":\"Legacy\",\"exitPressDuration\":1500}\n",
					StandardCharsets.UTF_8);
			PlayerConfig legacy = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "p_dur");
			checkEq(100, legacy.getEscShortPressDuration(), "legacy JSON defaults escShortPressDuration to 100ms");
			checkEq(1000, legacy.getEscAbortPressDuration(), "legacy JSON defaults escAbortPressDuration to 1000ms");
			checkEq(1500, legacy.getExitPressDuration(), "legacy JSON preserves exitPressDuration 1500ms");

			// Hand-edited JSON with short >= abort gets sanitized on validate()
			Files.writeString(jsonPath,
					"{\"id\":\"p_dur\",\"escShortPressDuration\":400,\"escAbortPressDuration\":220,\"exitPressDuration\":-10}\n",
					StandardCharsets.UTF_8);
			PlayerConfig sanitized = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "p_dur");
			checkEq(220, sanitized.getEscAbortPressDuration(), "sanitized abort == 220ms");
			checkEq(170, sanitized.getEscShortPressDuration(), "sanitized short == abort(220)-50 = 170ms");
			checkEq(0, sanitized.getExitPressDuration(), "negative exitPressDuration clamped to 0");

			// Controller PlaySettingKey integration: ESC_SHORT_PRESS_DURATION, ESC_ABORT_PRESS_DURATION, EXIT_PRESS_DURATION
			PlayerConfig player = new PlayerConfig();
			player.setId("p_dur");
			check(PlayerConfig.writeWithResult(config.getPlayerpath(), player), "seed p_dur");

			MainController main = allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "inGameMenuState", menuState);
			InGameMenuController ctrl = new InGameMenuController(main);

			var controlsRows = ctrl.getSettingRows(InGameMenuController.SettingGroup.CONTROLS_AND_ABORT);
			check(controlsRows.stream().anyMatch(r -> r.key() == PlaySettingKey.ESC_SHORT_PRESS_DURATION),
					"CONTROLS_AND_ABORT exposes ESC_SHORT_PRESS_DURATION");
			check(controlsRows.stream().anyMatch(r -> r.key() == PlaySettingKey.ESC_ABORT_PRESS_DURATION),
					"CONTROLS_AND_ABORT exposes ESC_ABORT_PRESS_DURATION");
			check(controlsRows.stream().anyMatch(r -> r.key() == PlaySettingKey.EXIT_PRESS_DURATION),
					"CONTROLS_AND_ABORT exposes EXIT_PRESS_DURATION");
			checkEq("100 ms", InGameMenuController.formatSettingValue(PlaySettingKey.ESC_SHORT_PRESS_DURATION, 100),
					"ESC_SHORT_PRESS_DURATION formats as ms");
			checkEq("1000 ms", InGameMenuController.formatSettingValue(PlaySettingKey.EXIT_PRESS_DURATION, 1000),
					"EXIT_PRESS_DURATION formats as ms");
			check(!InGameMenuController.labelFor(PlaySettingKey.ESC_SHORT_PRESS_DURATION).startsWith("menu.play.key."),
					"ESC_SHORT_PRESS_DURATION label has human-readable fallback before .properties update");
			check(!InGameMenuController.labelFor(PlaySettingKey.EXIT_PRESS_DURATION).startsWith("menu.play.key."),
					"EXIT_PRESS_DURATION label has human-readable fallback before .properties update");

			// Step short press +10ms (100 -> 110) and exitPressDuration +100ms (1000 -> 1100)
			check(ctrl.stepSetting(PlaySettingKey.ESC_SHORT_PRESS_DURATION, 1), "step ESC short +10ms");
			checkEq(110, ctrl.getEscShortPressDuration(), "ctrl.getEscShortPressDuration() == 110");
			check(ctrl.stepSetting(PlaySettingKey.EXIT_PRESS_DURATION, 1), "step EXIT_PRESS_DURATION +100ms");
			checkEq(1100, player.getExitPressDuration(), "player.getExitPressDuration() == 1100");
			// Independent of ESC abort duration (still 1000ms)
			checkEq(1000, ctrl.getEscAbortPressDuration(), "changing EXIT_PRESS_DURATION does not mutate ESC abort");

			// Cross-constraint via controller: set abort=300, set short=400 -> clamped to 250; second set(400) is clean no-op false
			check(ctrl.setSettingValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, 300), "set abort to 300ms");
			check(ctrl.setSettingValue(PlaySettingKey.ESC_SHORT_PRESS_DURATION, 400), "set short to 400 -> clamped to 250");
			checkEq(250, ctrl.getEscShortPressDuration(), "short clamped to 250ms (< 300ms)");
			check(!ctrl.setSettingValue(PlaySettingKey.ESC_SHORT_PRESS_DURATION, 400),
					"re-setting capped short 400 returns false (clean no-op)");
			// Lowering abort to 200 pulls short down to 150 and persists both cleanly!
			check(ctrl.setSettingValue(PlaySettingKey.ESC_ABORT_PRESS_DURATION, 200), "lower abort to 200ms");
			checkEq(200, ctrl.getEscAbortPressDuration(), "abort == 200ms");
			checkEq(150, ctrl.getEscShortPressDuration(), "lowering abort to 200 pulls short to 150ms");
			PlayerConfig reloaded = PlayerConfig.readPlayerConfig(config.getPlayerpath(), "p_dur");
			checkEq(200, reloaded.getEscAbortPressDuration(), "disk abort == 200ms");
			checkEq(150, reloaded.getEscShortPressDuration(), "disk short == 150ms");
			checkEq(1100, reloaded.getExitPressDuration(), "disk exitPressDuration == 1100ms");
		} finally {
			deleteRecursively(tempDir);
		}

		// 4C. Live runtime effect in ControlInputProcessor & BMSPlayer:
		//     raising escShortPressDuration to 220ms delays ring appearance to >220ms and treats 220ms release as SHORT_RELEASE!
		{
			EscPlayFixture fx = new EscPlayFixture(BMSPlayer.STATE_PLAY, 1000);
			fx.playerConfig.setEscShortPressDuration(220);

			setControlKey(fx.input, ControlKeys.ESCAPE, true, 100L);
			fx.control.input();
			fx.fakeNow.addAndGet(220L * MS_TO_NS);
			fx.control.input();
			check(!fx.player.isEscAbortRingVisible(), "ring stays hidden at exact configured 220ms short-press ceiling");
			setControlKey(fx.input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
			fx.control.input();
			checkEq(MenuInputMode.LIVE_PLAY_MENU, fx.menuState.getInputMode(),
					"release at exact configured 220ms opens LIVE_PLAY_MENU");
			fx.menuState.close();

			// Next hold: at 221ms ring becomes visible; releasing at 300ms cancels cleanly (NONE)
			fx.fakeNow.addAndGet(50L * MS_TO_NS);
			setControlKey(fx.input, ControlKeys.ESCAPE, true, 200L);
			fx.control.input();
			fx.fakeNow.addAndGet(221L * MS_TO_NS);
			fx.control.input();
			check(fx.player.isEscAbortRingVisible(), "ring visible at 221ms (> configured 220ms)");
			fx.fakeNow.addAndGet(79L * MS_TO_NS);
			setControlKey(fx.input, ControlKeys.ESCAPE, false, Long.MIN_VALUE);
			fx.control.input();
			check(!fx.menuState.isOpen(), "release at 300ms (> 220ms, < 1000ms) does NOT open menu");

			// Live exitPressDuration change takes effect immediately mid-song (not stale constructor value)
			fx.playerConfig.setExitPressDuration(5000);
			fx.input.startChanged(true);
			fx.input.setSelectPressed(true);
			set(fx.control, ControlInputProcessor.class, "exitpressedtime", System.currentTimeMillis() - 1500L);
			fx.control.input();
			checkEq(BMSPlayer.STATE_PLAY, getIntField(fx.player, BMSPlayer.class, "state"),
					"live exitPressDuration=5000 prevents START+SELECT abort at 1500ms");

			fx.playerConfig.setExitPressDuration(500);
			fx.control.input();
			checkEq(BMSPlayer.STATE_FAILED, getIntField(fx.player, BMSPlayer.class, "state"),
					"lowering live exitPressDuration=500 triggers START+SELECT abort immediately at 1500ms");
			check(!fx.player.consumeEscAbortTriggered(), "START+SELECT abort never sets escAbortTriggered");
		}

		passedSections++;
	}

	// ---- Section 5: Overview setMenuGauge(0..5), play read-only guard, PreviewGuard & rollback --

	private static void testSection5MenuGaugeEditAndPlayReadOnlyGuard() throws Exception {
		Path tempDir = Files.createTempDirectory("wave2-menu-gauge-");
		try {
			Config config = new Config();
			Path playersDir = tempDir.resolve("players");
			Files.createDirectories(playersDir.resolve("gplayer"));
			config.setPlayerpath(playersDir.toString());

			PlayerConfig player = new PlayerConfig();
			player.setId("gplayer");
			player.setGauge(2);
			check(PlayerConfig.writeWithResult(config.getPlayerpath(), player), "seed gplayer config");
			Path jsonPath = playersDir.resolve("gplayer").resolve("config_player.json");

			MainController main = allocate(MainController.class);
			InGameMenuState menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", player);
			set(main, MainController.class, "inGameMenuState", menuState);
			InGameMenuController ctrl = new InGameMenuController(main);

			check(ctrl.isMenuGaugeEditable(), "gauge editable outside BMSPlayer");
			checkEq(2, ctrl.getMenuGauge(), "initial gauge == 2");

			// Same-value no-op returns true without touching disk
			byte[] beforeNoop = Files.readAllBytes(jsonPath);
			check(ctrl.setMenuGauge(2), "same-value setMenuGauge(2) returns true");
			check(Arrays.equals(beforeNoop, Files.readAllBytes(jsonPath)), "no-op setMenuGauge does not rewrite disk");

			// All 6 gauges 0..5 + out-of-range clamping (-3 -> 0, 99 -> 5)
			for (int g : new int[] { 0, 1, 3, 4, 5 }) {
				ctrl.consumeDirty();
				check(ctrl.setMenuGauge(g), "setMenuGauge(" + g + ") succeeds");
				checkEq(g, ctrl.getMenuGauge(), "in-memory gauge == " + g);
				check(ctrl.consumeDirty(), "setMenuGauge marks dirty");
				checkEq(g, PlayerConfig.readPlayerConfig(config.getPlayerpath(), "gplayer").getGauge(),
						"persisted disk gauge == " + g);
			}
			check(ctrl.setMenuGauge(-3), "setMenuGauge(-3) clamps to 0");
			checkEq(0, ctrl.getMenuGauge(), "-3 clamped to 0");
			check(ctrl.setMenuGauge(99), "setMenuGauge(99) clamps to 5");
			checkEq(5, ctrl.getMenuGauge(), "99 clamped to 5");
			check(ctrl.setMenuGauge(3), "set baseline gauge 3");
			byte[] baselineBytes = Files.readAllBytes(jsonPath);

			// PreviewGuard blocks without changing memory or disk
			PreviewSandbox sandbox = new PreviewSandbox();
			AtomicBoolean previewOk = new AtomicBoolean(true);
			ctrl.consumeDirty();
			PreviewGuard.run(sandbox, () -> previewOk.set(ctrl.setMenuGauge(4)));
			check(!previewOk.get(), "PreviewGuard blocks setMenuGauge");
			checkEq(3, ctrl.getMenuGauge(), "PreviewGuard leaves gauge unchanged at 3");
			check(ctrl.isStatusError() && ctrl.consumeDirty(), "PreviewGuard sets error & marks dirty");
			check(Arrays.equals(baselineBytes, Files.readAllBytes(jsonPath)), "PreviewGuard leaves disk untouched");

			// Disk write failure rolls back in-memory value and marks dirty
			Path blocker = tempDir.resolve("gauge-blocker");
			Files.writeString(blocker, "blocked", StandardCharsets.UTF_8);
			String origPlayerPath = config.getPlayerpath();
			config.setPlayerpath(blocker.toString());
			try {
				ctrl.consumeDirty();
				check(!ctrl.setMenuGauge(4), "disk failure setMenuGauge returns false");
				checkEq(3, ctrl.getMenuGauge(), "disk failure rolls back gauge to 3");
				checkEq(3, player.getGauge(), "disk failure rolls back PlayerConfig.gauge to 3");
				check(ctrl.isStatusError() && ctrl.consumeDirty(), "disk failure sets statusError & dirty");
				check(Arrays.equals(baselineBytes, Files.readAllBytes(jsonPath)), "disk failure leaves json untouched");
			} finally {
				config.setPlayerpath(origPlayerPath);
			}

			// During live play (BMSPlayer), gauge is strictly read-only!
			BMSPlayer playState = allocate(BMSPlayer.class);
			set(main, MainController.class, "current", playState);
			check(!ctrl.isMenuGaugeEditable(), "isMenuGaugeEditable() false during BMSPlayer");
			ctrl.consumeDirty();
			check(!ctrl.setMenuGauge(1), "setMenuGauge blocked during BMSPlayer");
			checkEq(3, ctrl.getMenuGauge(), "gauge unchanged during BMSPlayer");
			check(ctrl.isStatusError() && ctrl.consumeDirty(), "play-state rejection sets error & marks dirty");
			check(Arrays.equals(baselineBytes, Files.readAllBytes(jsonPath)), "play-state rejection leaves disk untouched");
		} finally {
			deleteRecursively(tempDir);
		}
		passedSections++;
	}

	// ---- Fixtures & helpers --------------------------------------------------------------------

	private static final class EscPlayFixture {
		final PlayerConfig playerConfig;
		final BMSPlayerInputProcessor input;
		final MainController main;
		final InGameMenuState menuState;
		final TimerManager timer;
		final BMSPlayer player;
		final ControlInputProcessor control;
		final AtomicLong fakeNow;

		EscPlayFixture(int initialState, int abortMs) throws Exception {
			this.playerConfig = new PlayerConfig();
			this.playerConfig.setEscAbortPressDuration(abortMs);
			PlayConfig saved = playerConfig.getMode7().getPlayconfig();
			saved.setLanecover(0.25f);
			saved.setEnablelanecover(true);

			this.input = KeyboardQueueTestSupport.input(playerConfig.getMode7().getKeyboardConfig());
			this.main = allocate(MainController.class);
			this.menuState = new InGameMenuState();
			menuState.setModeChangeListener(mode -> input.setLiveMenuInput(mode == MenuInputMode.LIVE_PLAY_MENU));
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "input", input);
			set(main, MainController.class, "player", playerConfig);
			SystemSoundManager ssm = allocate(SystemSoundManager.class);
			set(ssm, SystemSoundManager.class, "soundmap", new com.badlogic.gdx.utils.ObjectMap<>());
			set(main, MainController.class, "sound", ssm);
			AudioDriver noopAudio = (AudioDriver) Proxy.newProxyInstance(
					AudioDriver.class.getClassLoader(),
					new Class<?>[] { AudioDriver.class },
					(p, m, a) -> {
						Class<?> rt = m.getReturnType();
						if (rt == boolean.class) return false;
						if (rt == int.class) return 0;
						if (rt == long.class) return 0L;
						if (rt == float.class) return 0f;
						if (rt == double.class) return 0d;
						return null;
					});
			set(main, MainController.class, "audio", noopAudio);

			BMSResource bmsResource = allocate(BMSResource.class);
			set(bmsResource, BMSResource.class, "audioloaders", new ArrayDeque<>());
			set(bmsResource, BMSResource.class, "bgaloaders", new ArrayDeque<>());
			PlayerResource resource = allocate(PlayerResource.class);
			set(resource, PlayerResource.class, "pconfig", playerConfig);
			set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
			set(resource, PlayerResource.class, "bmsresource", bmsResource);
			SongData song = new SongData();
			song.setNotes(10);
			set(resource, PlayerResource.class, "songdata", song);

			BMSModel model = new BMSModel();
			model.setMode(Mode.BEAT_7K);

			LaneRenderer renderer = allocate(LaneRenderer.class);
			PlayConfig runtime = saved.clone();
			set(renderer, LaneRenderer.class, "playconfig", runtime);
			set(renderer, LaneRenderer.class, "basebpm", 120d);
			set(renderer, LaneRenderer.class, "nowbpm", 120d);
			set(renderer, LaneRenderer.class, "basehispeed", 2f);
			set(renderer, LaneRenderer.class, "hispeedmargin", 0.25f);

			this.timer = new TimerManager();
			this.timer.setTimerOff(SkinProperty.TIMER_FAILED);
			this.timer.setTimerOff(SkinProperty.TIMER_FADEOUT);
			this.player = allocate(BMSPlayer.class);
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", timer);
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", initialState);
			set(player, BMSPlayer.class, "playTimeTracker",
					allocate(Class.forName("bms.player.beatoraja.play.BMSPlayer$PlayTimeTracker")));

			ScoreData score = new ScoreData();
			score.setNotes(10);
			JudgeManager judge = allocate(JudgeManager.class);
			set(judge, AbstractJudgeManager.class, "score", score);
			set(player, BMSPlayer.class, "players", new BMSPlayer.PlayerProperty[] {
					new BMSPlayer.PlayerProperty(renderer, judge, null, null)
			});
			set(main, MainController.class, "current", player);

			this.control = new ControlInputProcessor(player, BMSPlayerMode.PLAY);
			set(player, BMSPlayer.class, "control", control);

			this.fakeNow = new AtomicLong(10_000_000_000L);
			Method setClock = ControlInputProcessor.class.getDeclaredMethod("setNanoClockForTest", LongSupplier.class);
			setClock.setAccessible(true);
			setClock.invoke(control, (LongSupplier) fakeNow::get);
		}
	}

	private static void setControlKey(BMSPlayerInputProcessor input, ControlKeys key, boolean pressed, long keyTime)
			throws Exception {
		KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
		Field stateField = KeyBoardInputProcesseor.class.getDeclaredField("keystate");
		stateField.setAccessible(true);
		boolean[] states = (boolean[]) stateField.get(kb);
		states[key.keycode] = pressed;

		Field timeField = KeyBoardInputProcesseor.class.getDeclaredField("keytime");
		timeField.setAccessible(true);
		long[] times = (long[]) timeField.get(kb);
		times[key.keycode] = keyTime;
	}

	private static int getIntField(Object target, Class<?> cls, String name) throws Exception {
		Field f = cls.getDeclaredField(name);
		f.setAccessible(true);
		return f.getInt(target);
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

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkFloat(float expected, float actual, String message) {
		if (Math.abs(expected - actual) > 0.005f) {
			throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
