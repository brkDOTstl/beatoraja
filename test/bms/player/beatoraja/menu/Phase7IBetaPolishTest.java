package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.LongSupplier;

import javax.sound.midi.MidiDevice;
import javax.sound.midi.MidiUnavailableException;
import javax.sound.midi.Receiver;
import javax.sound.midi.Transmitter;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Json;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.KeyConfigMenuController.DeviceSlot;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;

/**
 * Phase 7I Beta Polish automated regression suite (headless, standalone, zero JUnit):
 * <ol>
 *   <li>Dual-Column chronological queue ordering (60-case matrix: raw/legacy x 10 sequences x 3 batch modes).</li>
 *   <li>Cross-device + dual-column hold merge (4 devices x 2 columns) &amp; MIDI system controls &amp; slot-switch release.</li>
 *   <li>Permanent 5K/7K/24K 1P/2P input split + 1-8 profile slots + #1070-#1072 per-device 2-column model.</li>
 *   <li>SP/DP controller device memory, deterministic assignment, auto-takeover, hot-plug &amp; swap (#1060-#1063).</li>
 *   <li>Live non-capturing test feedback (#1058): physical press + turntable spin direction &amp; capture mute.</li>
 *   <li>SkinSettings direct selection + ApplyTimingReport + 3-way i18n parity + Simplified Chinese checks.</li>
 * </ol>
 */
public final class Phase7IBetaPolishTest {

	private static int passedSections = 0;
	private static int passedChecks = 0;

	public static void main(String[] args) throws Exception {
		testSection1DualColumnChronologicalQueueOrdering60CaseMatrix();
		testSection2CrossDeviceDualColumnHoldMergeAndMidiControls();
		testSection3PermanentSideSplitProfileSlotsAndTwoColumnModel();
		testSection4ControllerDeviceMemoryDeterministicAssignmentAndSwap();
		testSection5LiveTestFeedbackAndCaptureMute();
		testSection6SkinSettingsDirectSelectionAndI18nSimplifiedChinese();
		testSection7AllModesSidesBackendsRollbackMatrixAndI18nPolish();
		System.out.println("Phase7IBetaPolishTest PASSED (" + passedSections + "/7 sections, "
				+ passedChecks + " checks: 60-case dual-col queue matrix, 4x2 cross-device hold merge & MIDI controls, "
				+ "permanent 1P/2P input split + 1-8 slots + per-device 2-col model, "
				+ "SP/DP controller memory/hot-plug/swap, live test feedback, SkinSettings direct select + 3-way i18n, "
				+ "50-case mode/side/backend save-failure rollback matrix)");
	}

	// ============================================================================================
	// Section 1: Dual-Column Chronological Queue Ordering (60-case matrix)
	// ============================================================================================

	private static void testSection1DualColumnChronologicalQueueOrdering60CaseMatrix() throws Exception {
		final int[][] sequences = new int[][] {
				{ 1, -1, 2, -2 },
				{ 2, -2, 1, -1 },
				{ 2, -2, 2, -2 },
				{ 1, -1, 1, -1 },
				{ 1, 2, -1, -2 },
				{ 2, 1, -2, -1 },
				{ 1, 2, -2, -1 },
				{ 2, 1, -1, -2 },
				{ 1, 1, 2, -1, -2 },
				{ 2, 2, 1, -2, -1 }
		};
		final int scancodeZ = 0x2C;
		final int scancodeX = 0x2D;
		final long originUs = 1_000_000L;
		final long baseStepUs = 10_000L;

		Input prevInput = Gdx.input;
		int casesPassed = 0;
		try {
			Constructor<RawKeyboardQueue> rawCtor = RawKeyboardQueue.class.getDeclaredConstructor(int.class, LongSupplier.class);
			rawCtor.setAccessible(true);

			for (boolean rawMode : new boolean[] { true, false }) {
				for (int seqIdx = 0; seqIdx < sequences.length; seqIdx++) {
					int[] seq = sequences[seqIdx];
					for (int batchMode = 0; batchMode < 3; batchMode++) {
						long[] clockNanos = { originUs * 1000L };
						RawKeyboardQueue rawQueue = rawMode
								? rawCtor.newInstance(RawKeyboardQueue.DEFAULT_CAPACITY, (LongSupplier) () -> clockNanos[0])
								: null;
						PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
						set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
						set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Keys.MAX_KEYCODE + 1]);
						Gdx.input = polling;

						PlayerConfig player = new PlayerConfig();
						KeyboardConfig kbCfg = player.getMode7().getKeyboardConfig();
						Arrays.fill(kbCfg.getKeyAssign(), -1);
						kbCfg.getKeyAssign()[0] = Keys.Z;
						int[] secKeys = kbCfg.ensureSecondaryKeyAssign();
						Arrays.fill(secKeys, -1);
						secKeys[0] = Keys.X;
						kbCfg.setDuration(0);
						kbCfg.getMouseScratchConfig().setMouseScratchEnabled(false);

						BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), player, new Array<>());
						try {
							input.setKeyboardConfig(kbCfg);
							input.resetAllKeyState();
							input.setStartTime(originUs);
							input.beginInputJudge(null, null, false);
							KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
							var legacy = polling.getKeyboardEvents();
							AtomicIntegerArray snap = new AtomicIntegerArray(256);

							// Neutral baseline poll
							clockNanos[0] = (originUs + 500_000L) * 1000L;
							if (!rawMode) {
								legacy.publish(true, snap);
							}
							kb.poll(500_000L, originUs);
							drainAndApply(input);

							long rawEpoch = rawMode ? rawQueue.currentSessionEpoch() : 0L;
							List<Edge> observedJudge = new ArrayList<>();
							List<Edge> expected = new ArrayList<>();
							boolean c1Held = false;
							boolean c2Held = false;
							boolean logicalHeld = false;

							for (int i = 0; i < seq.length; i++) {
								int ev = seq[i];
								boolean down = ev > 0;
								int col = Math.abs(ev) == 1 ? 0 : 1;
								int gdxKey = col == 0 ? Keys.Z : Keys.X;
								int scan = col == 0 ? scancodeZ : scancodeX;
								long relUs = 1_000_000L + (i + 1) * baseStepUs;
								long eventNanos = (originUs + relUs) * 1000L;
								clockNanos[0] = eventNanos;

								if (rawMode) {
									rawQueue.offerRawScancode(scan, gdxKey, down, eventNanos, rawEpoch);
								} else {
									legacy.offer(gdxKey, down, eventNanos);
									snap.set(gdxKey, down ? 1 : 0);
								}

								// Oracle tracks exact logical transitions
								if (col == 0) c1Held = down;
								else c2Held = down;
								boolean nextLogical = c1Held || c2Held;
								if (nextLogical != logicalHeld) {
									logicalHeld = nextLogical;
									expected.add(new Edge(nextLogical, relUs));
								}

								boolean shouldPoll;
								if (batchMode == 0) {
									shouldPoll = true;
								} else if (batchMode == 1) {
									shouldPoll = (i == seq.length - 1);
								} else {
									// Batch mode 2: middle pair (i == 1 and i == 2) batched together in one poll
									shouldPoll = (i != 1);
								}
								if (shouldPoll) {
									long pollRelUs = relUs + 1_000L;
									clockNanos[0] = (originUs + pollRelUs) * 1000L;
									if (!rawMode) {
										legacy.publish(true, snap);
									}
									kb.poll(pollRelUs, originUs);
									JudgeEventQueue.Batch b = drainAndApply(input);
									for (int k = 0; k < b.size; k++) {
										checkEq(0, b.keys[k], "lane 0 only");
										observedJudge.add(new Edge(b.pressed[k], b.times[k]));
									}
								}
							}

							String ctx = "raw=" + rawMode + " seq#" + seqIdx + " batch=" + batchMode;
							checkEq(expected.size(), observedJudge.size(),
									ctx + " judge edge count mismatch: expected=" + expected + " actual=" + observedJudge);
							for (int k = 0; k < expected.size(); k++) {
								checkEq(expected.get(k).pressed, observedJudge.get(k).pressed,
										ctx + " judge edge[" + k + "] polarity mismatch");
								if (rawMode) {
									checkEq(expected.get(k).timeUs, observedJudge.get(k).timeUs,
											ctx + " raw judge edge[" + k + "] timestamp mismatch");
								}
							}

							KeyInputLog[] replay = input.getKeyInputLog();
							checkEq(expected.size(), replay.length,
									ctx + " replay edge count mismatch: expected=" + expected.size() + " actual=" + replay.length);
							for (int k = 0; k < expected.size(); k++) {
								checkEq(expected.get(k).pressed, replay[k].isPressed(),
										ctx + " replay edge[" + k + "] polarity mismatch");
								checkEq(0, replay[k].getKeycode(), ctx + " replay edge[" + k + "] lane 0");
							}
							check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0),
									ctx + " final state must be released");
							casesPassed++;
						} finally {
							input.dispose();
						}
					}
				}
			}
		} finally {
			Gdx.input = prevInput;
		}
		checkEq(60, casesPassed, "all 60 dual-column matrix cases must execute and pass");
		passedSections++;
	}

	// ============================================================================================
	// Section 2: Cross-Device + Dual-Column Hold Merge & MIDI System Controls & Slot-Switch Release
	// ============================================================================================

	private static void testSection2CrossDeviceDualColumnHoldMergeAndMidiControls() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7i-sec2-");
		Input prevInput = Gdx.input;
		try {
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(new RawKeyboardQueue());
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			try (MenuFixture fx = new MenuFixture(tempDir, "Sec2User")) {
				PlayModeConfig mode14 = fx.playerConfig.getMode14();
				Arrays.fill(mode14.getKeyboardConfig().getKeyAssign(), -1);
				mode14.getKeyboardConfig().getKeyAssign()[0] = Keys.Z;
				mode14.getKeyboardConfig().ensureSecondaryKeyAssign()[0] = Keys.X;
				mode14.getKeyboardConfig().setDuration(0);
				mode14.getKeyboardConfig().getMouseScratchConfig().setMouseScratchEnabled(false);

				ControllerConfig c1Cfg = mode14.getController()[0];
				ControllerConfig c2Cfg = mode14.getController()[1];
				c1Cfg.setName("MergeC1");
				c2Cfg.setName("MergeC2");
				c1Cfg.setDuration(0);
				c2Cfg.setDuration(0);
				Arrays.fill(c1Cfg.getKeyAssign(), -1);
				Arrays.fill(c2Cfg.getKeyAssign(), -1);
				c1Cfg.getKeyAssign()[0] = 0;
				c1Cfg.ensureSecondaryKeyAssign()[0] = 1;
				c2Cfg.getKeyAssign()[0] = 2;
				c2Cfg.ensureSecondaryKeyAssign()[0] = 3;

				AtomicBoolean c1Conn = new AtomicBoolean(true);
				AtomicBoolean c2Conn = new AtomicBoolean(true);
				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), fx.playerConfig, new Array<>());
				try {
					BMControllerInputProcessor ctrl1 = new BMControllerInputProcessor(
							input, "MergeC1", mockController("MergeC1", c1Conn), c1Cfg);
					BMControllerInputProcessor ctrl2 = new BMControllerInputProcessor(
							input, "MergeC2", mockController("MergeC2", c2Conn), c2Cfg);
					ctrl1.setEnable(true);
					ctrl2.setEnable(true);
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { ctrl1, ctrl2 });
					input.setKeyboardConfig(mode14.getKeyboardConfig());
					set(fx.main, MainController.class, "input", input);

					@FunctionalInterface
					interface Src {
						void emit(long t, boolean down);
					}
					List<Src> sources = List.of(
							(t, d) -> input.keyboardKeyChanged(t, 0, d, null, 0),
							(t, d) -> input.keyboardKeyChanged(t, 0, d, null, 1),
							(t, d) -> input.controllerKeyChanged(ctrl1, t, 0, d, 0),
							(t, d) -> input.controllerKeyChanged(ctrl1, t, 0, d, 1),
							(t, d) -> input.controllerKeyChanged(ctrl2, t, 0, d, 0),
							(t, d) -> input.controllerKeyChanged(ctrl2, t, 0, d, 1),
							(t, d) -> input.midiKeyChanged(t, 0, d, 0),
							(t, d) -> input.midiKeyChanged(t, 0, d, 1));

					// 2A. 12 deterministic random-interleaved rounds across all 8 sources (4 devices x 2 columns)
					Random rng = new Random(7001L);
					for (int round = 0; round < 12; round++) {
						input.resetAllKeyState();
						input.setStartTime(1_000_000L);
						input.beginInputJudge(null, null, false);
						drainAndApply(input);

						List<Integer> orderDown = new ArrayList<>(List.of(0, 1, 2, 3, 4, 5, 6, 7));
						Collections.shuffle(orderDown, rng);
						int count = round == 0 ? 8 : (2 + rng.nextInt(7));
						List<Integer> active = new ArrayList<>(orderDown.subList(0, count));
						List<Integer> orderUp = new ArrayList<>(active);
						Collections.shuffle(orderUp, rng);

						long t = 2_000_000L;
						long firstT = t;
						for (int idx : active) {
							sources.get(idx).emit(t, true);
							check(input.getKeyState(0), "round " + round + " held after press src=" + idx);
							t += 5_000L;
						}
						for (int u = 0; u < orderUp.size(); u++) {
							int idx = orderUp.get(u);
							sources.get(idx).emit(t, false);
							boolean isLast = (u == orderUp.size() - 1);
							checkEq(!isLast, input.getKeyState(0),
									"round " + round + " release step " + u + "/" + orderUp.size());
							if (!isLast) {
								t += 5_000L;
							}
						}
						long lastT = t;
						JudgeEventQueue.Batch b = drainAndApply(input);
						checkEq(2, b.size, "round " + round + " strictly 2 judge events");
						check(b.pressed[0] && b.times[0] == firstT && !b.pressed[1] && b.times[1] == lastT,
								"round " + round + " judge timestamps exact [+first, -last]");
						check(!input.getJudgeEventQueue().held(0), "round " + round + " queue held(0)==false");
						KeyInputLog[] log = input.getKeyInputLog();
						checkEq(2, log.length, "round " + round + " strictly 2 replay events");
						check(log[0].isPressed() && log[0].getTime() == firstT
										&& !log[1].isPressed() && log[1].getTime() == lastT,
								"round " + round + " replay timestamps exact [+first, -last]");
					}

					// 2B. MIDI Col 1 + Col 2 and Keyboard + MIDI overlapping holds on START / SELECT / FUNCTION
					input.resetStartSelect();
					// MIDI Col1 + Col2 START
					input.midiStartChanged(true, 0);
					check(input.startPressed(), "MIDI Col1 START pressed");
					input.midiStartChanged(true, 1);
					input.midiStartChanged(false, 0);
					check(input.startPressed(), "START stays true while MIDI Col2 held");
					input.midiStartChanged(false, 1);
					check(!input.startPressed(), "START false after last MIDI col released");
					// Keyboard + MIDI START
					input.startChanged(true);
					input.midiStartChanged(true, 0);
					input.startChanged(false);
					check(input.startPressed(), "START stays true while MIDI held after KB release");
					input.midiStartChanged(false, 0);
					check(!input.startPressed(), "START false after KB+MIDI both released");

					// MIDI Col1 + Col2 & KB + MIDI SELECT
					input.midiSelectChanged(true, 0);
					input.midiSelectChanged(true, 1);
					input.midiSelectChanged(false, 0);
					check(input.isSelectPressed(), "SELECT stays true while MIDI Col2 held");
					input.midiSelectChanged(false, 1);
					check(!input.isSelectPressed(), "SELECT false after MIDI Col2 released");
					input.setSelectPressed(true);
					input.midiSelectChanged(true, 1);
					input.setSelectPressed(false);
					check(input.isSelectPressed(), "SELECT stays true while MIDI held after KB release");
					input.midiSelectChanged(false, 1);
					check(!input.isSelectPressed(), "SELECT false after KB+MIDI both released");

					// MIDI Col1 + Col2 & KB + MIDI FUNCTION
					input.midiFunctionChanged(true, 0);
					input.midiFunctionChanged(true, 1);
					input.midiFunctionChanged(false, 0);
					check(input.isFunctionPressed(), "FUNCTION stays true while MIDI Col2 held");
					input.midiFunctionChanged(false, 1);
					check(!input.isFunctionPressed(), "FUNCTION false after MIDI Col2 released");
					input.functionChanged(true);
					input.midiFunctionChanged(true, 0);
					input.functionChanged(false);
					check(input.isFunctionPressed(), "FUNCTION stays true while MIDI held after KB release");
					input.midiFunctionChanged(false, 0);
					check(!input.isFunctionPressed(), "FUNCTION false after KB+MIDI both released");

					// 2C. Switching profile slot while holding a key releases held state cleanly
					fx.menuState.openModal(false);
					fx.menuController.openView(View.KEY_CONFIG);
					KeyConfigMenuController kc = fx.menuController.getKeyConfigMenuController();
					kc.selectMode(Mode.BEAT_7K);
					check(kc.copyCurrentToProfileSlot(1), "populate Slot 2 for live slot-switch hold release");
					check(kc.selectProfileSlot(0), "switch back to Slot 1");
					input.keyboardKeyChanged(3_000_000L, 0, true, null, 0);
					check(input.getKeyState(0), "lane 0 held prior to profile slot switch");
					check(kc.selectProfileSlot(1), "switch to Slot 2 while lane 0 held");
					check(!input.getKeyState(0), "profile slot switch releases held lane 0 cleanly");
					fx.menuState.close();
				} finally {
					input.dispose();
				}
			}
		} finally {
			Gdx.input = prevInput;
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 3: Permanent 5K/7K/24K 1P/2P Input Split + 1-8 Profile Slots + #1070-#1072 2-Col Model
	// ============================================================================================

	private static void testSection3PermanentSideSplitProfileSlotsAndTwoColumnModel() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7i-sec3-");
		MenuI18n.UiLanguage savedLang = MenuI18n.getActive();
		try {
			MenuI18n.syncActive(MenuI18n.UiLanguage.EN);
			try (MenuFixture fx = new MenuFixture(tempDir, "Sec3User")) {
				PlayerConfig pc = fx.playerConfig;

				// 3A. isIndependentPlaySides() remains false by default (skin slots shared),
				//     while 5K/7K/24K 1P/2P PlayModeConfigs and KeyBindingSlotBanks are permanently independent!
				check(!pc.isIndependentPlaySides(), "isIndependentPlaySides() defaults to false");
				SkinConfig skinP1 = pc.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P1);
				SkinConfig skinP2 = pc.getSkinConfig(SkinType.PLAY_7KEYS, PlaySide.P2);
				check(skinP1 == skinP2, "skin slots remain shared while independentPlaySides=false");

				for (Mode sideMode : new Mode[] { Mode.BEAT_5K, Mode.BEAT_7K, Mode.KEYBOARD_24K }) {
					PlayModeConfig p1Cfg = pc.getPlayInputConfig(sideMode, PlaySide.P1);
					PlayModeConfig p2Cfg = pc.getPlayInputConfig(sideMode, PlaySide.P2);
					check(p1Cfg != p2Cfg, sideMode + " P1 and P2 PlayModeConfig must be distinct instances");
					p1Cfg.getKeyboardConfig().getKeyAssign()[0] = Keys.A;
					p2Cfg.getKeyboardConfig().getKeyAssign()[0] = Keys.K;
					checkEq(Keys.A, pc.getPlayInputConfig(sideMode, PlaySide.P1).getKeyboardConfig().getKeyAssign()[0],
							sideMode + " P1 lane 0 independent");
					checkEq(Keys.K, pc.getPlayInputConfig(sideMode, PlaySide.P2).getKeyboardConfig().getKeyAssign()[0],
							sideMode + " P2 lane 0 independent");
					// Independent slot banks: populating slot 2 on P1 does NOT populate slot 2 on P2!
					pc.copyCurrentToKeyBindingSlot(sideMode, PlaySide.P1, 2);
					check(pc.isKeyBindingSlotPopulated(sideMode, PlaySide.P1, 2), sideMode + " P1 slot 3 populated");
					check(!pc.isKeyBindingSlotPopulated(sideMode, PlaySide.P2, 2), sideMode + " P2 slot 3 stays empty");
					pc.deleteKeyBindingSlot(sideMode, PlaySide.P1, 2);
				}

				// 3B. Existing bindings migrate into Slot 1 (0); unpopulated Slot 4 prompt; copy/create/delete-last guard
				PlayModeConfig mode7P1 = pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				mode7P1.getKeyboardConfig().getKeyAssign()[0] = Keys.Q;
				pc.syncActivePlayInputToSlotBank(Mode.BEAT_7K, PlaySide.P1);

				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), pc, new Array<>());
				try {
				set(fx.main, MainController.class, "input", input);
				fx.menuState.openModal(false);
				fx.menuController.openView(View.KEY_CONFIG);
				KeyConfigMenuController kc = fx.menuController.getKeyConfigMenuController();
				kc.selectMode(Mode.BEAT_7K);
				kc.switchPlaySide(PlaySide.P1);

				checkEq(0, kc.getActiveProfileSlot(), "existing bindings migrated into Slot 1 (index 0)");
				check(kc.isProfileSlotPopulated(0), "Slot 1 populated");
				check(!kc.isProfileSlotPopulated(3), "Slot 4 initially unpopulated");

				check(!kc.selectProfileSlot(3), "selecting unpopulated Slot 4 returns false and sets prompt");
				checkEq(3, kc.getPendingEmptyProfileSlot(), "pendingEmptyProfileSlot == 3");
				checkEq(0, kc.getActiveProfileSlot(), "active slot stays 0");
				checkEq(Keys.Q, pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getKeyboardConfig().getKeyAssign()[0],
						"unpopulated Slot 4 click does NOT alter Slot 1 bindings");

				check(kc.copyCurrentToProfileSlot(3), "copyCurrentToProfileSlot(3) succeeds");
				checkEq(3, kc.getActiveProfileSlot(), "active slot switched to 3 after copy");
				checkEq(-1, kc.getPendingEmptyProfileSlot(), "pendingEmptyProfileSlot cleared after copy");
				checkEq(Keys.Q, pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getKeyboardConfig().getKeyAssign()[0],
						"Slot 4 inherited Slot 1 binding Q");

				check(kc.createEmptyProfileSlot(4), "createEmptyProfileSlot(4) succeeds");
				checkEq(4, kc.getActiveProfileSlot(), "active slot switched to 4 after createEmpty");
				checkEq(-1, pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getKeyboardConfig().getKeyAssign()[0],
						"Slot 5 created empty (lane 0 == -1)");

				// Verify validate() + JSON round-trip NEVER refills an intentionally empty slot!
				pc.validate();
				Json json = new Json();
				json.setUsePrototypes(false);
				PlayerConfig reloaded = json.fromJson(PlayerConfig.class, json.toJson(pc));
				reloaded.validate();
				checkEq(4, reloaded.getActiveKeyBindingSlot(Mode.BEAT_7K, PlaySide.P1),
						"JSON round-trip preserves active empty slot 4");
				checkEq(-1, reloaded.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getKeyboardConfig().getKeyAssign()[0],
						"validate()/JSON round-trip NEVER refills intentionally empty keyboard lane 0");
				checkEq(-1, reloaded.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getController()[0].getKeyAssign()[0],
						"validate()/JSON round-trip NEVER refills intentionally empty controller lane 0");
				check(reloaded.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1).getMidiConfig().getKeys()[0] == null,
						"validate()/JSON round-trip NEVER refills intentionally empty MIDI lane 0");

				// Delete Slots 5 & 4, then verify deleting the last remaining populated slot is BLOCKED!
				check(kc.deleteProfileSlot(4), "delete Slot 5");
				check(kc.deleteProfileSlot(3), "delete Slot 4");
				checkEq(1, kc.getPopulatedProfileSlotCount(), "only 1 populated slot remains");
				check(!kc.deleteProfileSlot(0), "deleteProfileSlot blocks deleting the last remaining populated slot");
				check(kc.isStatusError(), "blocked delete sets statusError");
				checkEq(1, kc.getPopulatedProfileSlotCount(), "last slot preserved");

				// 3C. Explicit #1028 restoreActiveSlotDefault() across Slots 1, 2, 3, and 4-8
				// Slot 1 (index 0): Keyboard default
				check(kc.selectProfileSlot(0), "on Slot 1");
				check(kc.restoreActiveSlotDefault(), "restoreActiveSlotDefault Slot 1 (Keyboard)");
				PlayModeConfig s1 = pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				check(s1.getKeyboardConfig().getKeyAssign()[0] >= 0, "Slot 1 default populates Keyboard keys");
				checkEq(-1, s1.getController()[0].getKeyAssign()[0], "Slot 1 default leaves Controller unbound");
				check(s1.getMidiConfig().getKeys()[0] == null, "Slot 1 default leaves MIDI unbound");

				// Slot 2 (index 1): Controller default
				check(kc.createEmptyProfileSlot(1), "create Slot 2");
				check(kc.restoreActiveSlotDefault(), "restoreActiveSlotDefault Slot 2 (Controller)");
				PlayModeConfig s2 = pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				checkEq(-1, s2.getKeyboardConfig().getKeyAssign()[0], "Slot 2 default leaves Keyboard unbound");
				check(s2.getController()[0].getKeyAssign()[0] >= 0, "Slot 2 default populates Controller keys");
				check(s2.getMidiConfig().getKeys()[0] == null, "Slot 2 default leaves MIDI unbound");

				// Slot 3 (index 2): MIDI default
				check(kc.createEmptyProfileSlot(2), "create Slot 3");
				check(kc.restoreActiveSlotDefault(), "restoreActiveSlotDefault Slot 3 (MIDI)");
				PlayModeConfig s3 = pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				checkEq(-1, s3.getKeyboardConfig().getKeyAssign()[0], "Slot 3 default leaves Keyboard unbound");
				checkEq(-1, s3.getController()[0].getKeyAssign()[0], "Slot 3 default leaves Controller unbound");
				check(s3.getMidiConfig().getKeys()[0] != null, "Slot 3 default populates MIDI keys");

				// Slots 4..8 (indices 3..7): Empty unbound + survives validate()
				for (int slotIdx = 3; slotIdx < PlayerConfig.MAX_KEY_BINDING_SLOTS; slotIdx++) {
					check(kc.copyCurrentToProfileSlot(slotIdx), "populate Slot " + (slotIdx + 1) + " before reset");
					check(kc.restoreActiveSlotDefault(), "restoreActiveSlotDefault Slot " + (slotIdx + 1) + " (Empty)");
					pc.validate();
					PlayModeConfig sx = pc.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
					checkEq(-1, sx.getKeyboardConfig().getKeyAssign()[0], "Slot " + (slotIdx + 1) + " KB unbound");
					checkEq(-1, sx.getController()[0].getKeyAssign()[0], "Slot " + (slotIdx + 1) + " Ctrl unbound");
					check(sx.getMidiConfig().getKeys()[0] == null, "Slot " + (slotIdx + 1) + " MIDI unbound");
				}

				// 3D. #1070-#1072 Per-Device 2-Column Model (no cross-device total-2 cap) + supportsSideSwitch
				kc.selectMode(Mode.BEAT_14K);
				PlayModeConfig m14 = pc.getPlayInputConfig(Mode.BEAT_14K, PlaySide.P1);
				Arrays.fill(m14.getKeyboardConfig().getKeyAssign(), -1);
				Arrays.fill(m14.getKeyboardConfig().ensureSecondaryKeyAssign(), -1);
				Arrays.fill(m14.getController()[0].getKeyAssign(), -1);
				Arrays.fill(m14.getController()[0].ensureSecondaryKeyAssign(), -1);
				Arrays.fill(m14.getController()[1].getKeyAssign(), -1);
				Arrays.fill(m14.getController()[1].ensureSecondaryKeyAssign(), -1);
				Arrays.fill(m14.getMidiConfig().getKeys(), null);
				Arrays.fill(m14.getMidiConfig().ensureSecondaryKeys(), null);
				m14.getController()[0].setName("TwoColC1");
				m14.getController()[1].setName("TwoColC2");
				m14.getController()[0].setStart(-1);
				m14.getController()[0].setSelect(-1);
				m14.getController()[0].setFunction(-1);
				m14.getController()[1].setStart(-1);
				m14.getController()[1].setSelect(-1);
				m14.getController()[1].setFunction(-1);

				AtomicBoolean c1On = new AtomicBoolean(true);
				AtomicBoolean c2On = new AtomicBoolean(true);
				BMControllerInputProcessor c1 = new BMControllerInputProcessor(
						input, "TwoColC1", mockController("TwoColC1", c1On), m14.getController()[0]);
				BMControllerInputProcessor c2 = new BMControllerInputProcessor(
						input, "TwoColC2", mockController("TwoColC2", c2On), m14.getController()[1]);
				c1.setEnable(true);
				c2.setEnable(true);
				set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { c1, c2 });
				MidiInputProcessor midi = createMockMidiProcessor(input, true);
				set(input, BMSPlayerInputProcessor.class, "midiinput", midi);
				KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();

				// Bind Col 1 (0) and Col 2 (1) on ALL 4 devices for row 0!
				kc.setActiveBindingColumn(0);
				check(kc.startCapture(0, DeviceSlot.KEYBOARD), "arm KB col0");
				kb.setLastPressedKey(Keys.Z);
				check(kc.pollCapture(), "bind KB col0 = Z");

				check(kc.startCapture(0, DeviceSlot.CONTROLLER_1), "arm C1 col0");
				c1.setLastPressedButton(0);
				check(kc.pollCapture(), "bind C1 col0 = BTN 0");

				check(kc.startCapture(0, DeviceSlot.CONTROLLER_2), "arm C2 col0");
				c2.setLastPressedButton(2);
				check(kc.pollCapture(), "bind C2 col0 = BTN 2");

				check(kc.startCapture(0, DeviceSlot.MIDI), "arm MIDI col0");
				setMidiLastNote(midi, 60);
				check(kc.pollCapture(), "bind MIDI col0 = Note 60");

				kc.setActiveBindingColumn(1);
				check(kc.startCapture(0, DeviceSlot.KEYBOARD), "arm KB col1");
				kb.setLastPressedKey(Keys.X);
				check(kc.pollCapture(), "bind KB col1 = X");

				check(kc.startCapture(0, DeviceSlot.CONTROLLER_1), "arm C1 col1");
				c1.setLastPressedButton(1);
				check(kc.pollCapture(), "bind C1 col1 = BTN 1");

				check(kc.startCapture(0, DeviceSlot.CONTROLLER_2), "arm C2 col1");
				c2.setLastPressedButton(3);
				check(kc.pollCapture(), "bind C2 col1 = BTN 3");

				check(kc.startCapture(0, DeviceSlot.MIDI), "arm MIDI col1");
				setMidiLastNote(midi, 62);
				check(kc.pollCapture(), "bind MIDI col1 = Note 62");

				checkEq(4, kc.getBoundDeviceCount(0), "getBoundDeviceCount(0) == 4 distinct devices");
				checkEq(8, kc.getRowTotalBindingCount(0), "getRowTotalBindingCount(0) == 8 (4 devices x 2 cols, no total-2 cap)");
				check(!kc.getSlotBindingText(0, DeviceSlot.KEYBOARD, 0).isEmpty()
								&& !kc.getSlotBindingText(0, DeviceSlot.KEYBOARD, 1).isEmpty(),
						"KB col 0 and col 1 both bound");

				// Clearing Col 1 on KB leaves KB Col 2 and all other devices intact!
				kc.setActiveBindingColumn(0);
				check(kc.clearSlot(0, DeviceSlot.KEYBOARD), "clear KB Col 1 only");
				check(kc.getSlotBindingText(0, DeviceSlot.KEYBOARD, 0).isEmpty(), "KB Col 1 cleared");
				check(!kc.getSlotBindingText(0, DeviceSlot.KEYBOARD, 1).isEmpty(), "KB Col 2 preserved");
				checkEq(4, kc.getBoundDeviceCount(0), "distinct bound device count stays 4 (KB still bound via Col 2)");
				checkEq(7, kc.getRowTotalBindingCount(0), "total binding count decremented 8 -> 7");
				checkEq(0, m14.getController()[0].getKeyAssign()[0], "C1 Col 1 intact");
				checkEq(2, m14.getController()[1].getKeyAssign()[0], "C2 Col 1 intact");
				check(m14.getMidiConfig().getKeys()[0] != null && m14.getMidiConfig().getKeys()[0].value == 60,
						"MIDI Col 1 intact");

				// supportsSideSwitch() matrix: true for 5K/7K/24K, false for 14K/10K/9K/48K
				Mode[] sideYes = { Mode.BEAT_5K, Mode.BEAT_7K, Mode.KEYBOARD_24K };
				Mode[] sideNo = { Mode.BEAT_14K, Mode.BEAT_10K, Mode.POPN_9K, Mode.KEYBOARD_24K_DOUBLE };
				for (Mode m : sideYes) {
					kc.selectMode(m);
					check(kc.supportsSideSwitch(), m + " supportsSideSwitch() MUST be true");
				}
				for (Mode m : sideNo) {
					kc.selectMode(m);
					check(!kc.supportsSideSwitch(), m + " supportsSideSwitch() MUST be false");
				}

				fx.menuState.close();
				} finally {
					input.dispose();
				}
			}
		} finally {
			MenuI18n.syncActive(savedLang);
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 4: SP/DP Controller Device Memory, Deterministic Assignment, Hot-Plug & Swap (#1060-#1063)
	// ============================================================================================

	private static void testSection4ControllerDeviceMemoryDeterministicAssignmentAndSwap() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7i-sec4-");
		MenuI18n.UiLanguage savedLang = MenuI18n.getActive();
		try {
			MenuI18n.syncActive(MenuI18n.UiLanguage.EN);
			try (MenuFixture fx = new MenuFixture(tempDir, "Sec4User")) {
				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), fx.playerConfig, new Array<>());
				try {
					set(fx.main, MainController.class, "input", input);
					AtomicBoolean connA = new AtomicBoolean(true);
					AtomicBoolean connB = new AtomicBoolean(true);
					AtomicBoolean connNew1 = new AtomicBoolean(true);
					AtomicBoolean connNew2 = new AtomicBoolean(true);

					// 4A. DP reversed plug order -> matches remembered 1P/2P names
					ControllerConfig dp1 = new ControllerConfig(new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 8 }, 9, 10);
					ControllerConfig dp2 = new ControllerConfig(new int[] { 10, 11, 12, 13, 14, 15, 16, 17, 18 }, 19, 20);
					dp1.setName("DAO-1P");
					dp2.setName("DAO-2P");
					BMControllerInputProcessor procA = new BMControllerInputProcessor(input, "DAO-1P", mockController("DAO-1P", connA), dp1);
					BMControllerInputProcessor procB = new BMControllerInputProcessor(input, "DAO-2P", mockController("DAO-2P", connB), dp2);
					// Plugged in REVERSED order [procB, procA]
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procB, procA });
					input.setControllerConfig(new ControllerConfig[] { dp1, dp2 });
					check(input.getActiveControllerForSlot(0) == procA, "DP reversed plug order: 1P matches DAO-1P");
					check(input.getActiveControllerForSlot(1) == procB, "DP reversed plug order: 2P matches DAO-2P");

					// 4B. DP single disconnect -> remaining controller stays on its side (never jumps!)
					connA.set(false);
					input.setControllerConfig(new ControllerConfig[] { dp1, dp2 });
					check(input.getActiveControllerForSlot(0) == null, "DP single disconnect: 1P open when DAO-1P disconnected");
					check(input.getActiveControllerForSlot(1) == procB, "DP single disconnect: DAO-2P stays on 2P (never jumps)");
					connA.set(true);

					// 4C. DP partial match (1 remembered + 1 brand-new) -> new fills open slot
					BMControllerInputProcessor procNew1 = new BMControllerInputProcessor(
							input, "YuanCon-New", mockController("YuanCon-New", connNew1), new ControllerConfig());
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procNew1, procA });
					input.setControllerConfig(new ControllerConfig[] { dp1, dp2 });
					check(input.getActiveControllerForSlot(0) == procA, "DP partial match: remembered DAO-1P keeps 1P");
					check(input.getActiveControllerForSlot(1) == procNew1, "DP partial match: brand-new fills open 2P slot");

					// 4D. DP two brand-new controllers (saved names blank) -> 1st discovered = 1P, 2nd discovered = 2P
					ControllerConfig fresh1 = new ControllerConfig(new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 8 }, 9, 10);
					ControllerConfig fresh2 = new ControllerConfig(new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 8 }, 9, 10);
					fresh1.setName("");
					fresh2.setName("");
					BMControllerInputProcessor procNew2 = new BMControllerInputProcessor(
							input, "PhoenixWAN-2", mockController("PhoenixWAN-2", connNew2), new ControllerConfig());
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procNew1, procNew2 });
					input.setControllerConfig(new ControllerConfig[] { fresh1, fresh2 });
					check(input.getActiveControllerForSlot(0) == procNew1 && "YuanCon-New".equals(fresh1.getName()),
							"DP 2 new controllers: 1st discovered assigned 1P & name saved");
					check(input.getActiveControllerForSlot(1) == procNew2 && "PhoenixWAN-2".equals(fresh2.getName()),
							"DP 2 new controllers: 2nd discovered assigned 2P & name saved");

					// 4E. SP single-controller auto-takeover keeps saved button numbers intact + KeyConfigMenuController reflects live name/online/capture
					PlayModeConfig mode7 = fx.playerConfig.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
					ControllerConfig spCfg = mode7.getController()[0];
					spCfg.setName("OldDisconnectedDAO");
					int[] savedButtons = { 7, 6, 5, 4, 3, 2, 1, 10, 11 };
					System.arraycopy(savedButtons, 0, spCfg.getKeyAssign(), 0, savedButtons.length);
					spCfg.setStart(-1);
					spCfg.setSelect(-1);
					spCfg.setFunction(-1);
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procNew1 });
					input.setControllerConfig(new ControllerConfig[] { spCfg });
					check(input.getActiveControllerForSlot(0) == procNew1, "SP auto-takeover binds live controller to slot 0");
					check(Arrays.equals(savedButtons, spCfg.getKeyAssign()),
							"SP auto-takeover preserves saved button numbers intact");

					fx.menuState.openModal(false);
					fx.menuController.openView(View.KEY_CONFIG);
					KeyConfigMenuController kc = fx.menuController.getKeyConfigMenuController();
					kc.selectMode(Mode.BEAT_7K);
					kc.switchPlaySide(PlaySide.P1);
					check(kc.isDeviceSlotOnline(DeviceSlot.CONTROLLER_1),
							"KeyConfigMenuController reports SP auto-takeover controller online");
					checkEq("YuanCon-New", kc.getDeviceDisplayName(DeviceSlot.CONTROLLER_1),
							"KeyConfigMenuController reflects live SP controller name");
					check(kc.startCapture(0, DeviceSlot.CONTROLLER_1), "SP auto-takeover arm capture");
					procNew1.setLastPressedButton(15);
					check(kc.pollCapture() && spCfg.getKeyAssign()[0] == 15,
							"SP auto-takeover live capture writes BTN 15 cleanly");

					// 4F. applyNewControllerConfig hot-plug updates activeSlotControllers
					dp1.setName("DAO-1P");
					dp2.setName("DAO-2P");
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procA });
					input.setControllerConfig(new ControllerConfig[] { dp1, dp2 });
					check(input.getActiveControllerForSlot(0) == procA && input.getActiveControllerForSlot(1) == null,
							"before hot-plug: slot 0=DAO-1P, slot 1=null");
					set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { procA, procB });
					Method applyNew = BMSPlayerInputProcessor.class.getDeclaredMethod(
							"applyNewControllerConfig", BMControllerInputProcessor.class);
					applyNew.setAccessible(true);
					applyNew.invoke(input, procB);
					check(input.getActiveControllerForSlot(0) == procA && input.getActiveControllerForSlot(1) == procB,
							"applyNewControllerConfig hot-plug updates activeSlotControllers[1] to DAO-2P");

					// 4G. DP swapControllerSides() swaps 1P/2P cleanly
					fx.playerConfig.setMusicselectinput(2); // 14 KEYS select input so reapplyActiveInputConfig binds mode14 live
					PlayModeConfig mode14 = fx.playerConfig.getMode14();
					mode14.getController()[0].setName("DAO-1P");
					mode14.getController()[1].setName("DAO-2P");
					kc.selectMode(Mode.BEAT_14K);
					check(kc.swapControllerSides(), "DP swapControllerSides() succeeds");
					checkEq("DAO-2P", mode14.getController()[0].getName(), "1P name swapped to DAO-2P");
					checkEq("DAO-1P", mode14.getController()[1].getName(), "2P name swapped to DAO-1P");
					check(input.getActiveControllerForSlot(0) == procB && input.getActiveControllerForSlot(1) == procA,
							"live activeSlotControllers updated cleanly after swapControllerSides()");

					fx.menuState.close();
				} finally {
					input.dispose();
				}
			}
		} finally {
			MenuI18n.syncActive(savedLang);
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 5: Live Test Feedback (#1058)
	// ============================================================================================

	private static void testSection5LiveTestFeedbackAndCaptureMute() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7i-sec5-");
		Input prevInput = Gdx.input;
		try {
			boolean[] pressedGdxKeys = new boolean[Keys.MAX_KEYCODE + 1];
			Gdx.input = (Input) Proxy.newProxyInstance(
					Input.class.getClassLoader(),
					new Class<?>[] { Input.class },
					(proxy, method, args) -> {
						if ("isKeyPressed".equals(method.getName()) && args != null && args.length == 1) {
							int code = (Integer) args[0];
							return code >= 0 && code < pressedGdxKeys.length && pressedGdxKeys[code];
						}
						return method.getReturnType() == boolean.class ? false
								: method.getReturnType() == int.class ? 0 : null;
					});

			try (MenuFixture fx = new MenuFixture(tempDir, "Sec5User")) {
				PlayModeConfig mode7 = fx.playerConfig.getPlayInputConfig(Mode.BEAT_7K, PlaySide.P1);
				Arrays.fill(mode7.getKeyboardConfig().getKeyAssign(), -1);
				Arrays.fill(mode7.getKeyboardConfig().ensureSecondaryKeyAssign(), -1);
				mode7.getKeyboardConfig().getKeyAssign()[0] = Keys.Z; // Row 0 Col 1
				mode7.getKeyboardConfig().ensureSecondaryKeyAssign()[0] = Keys.X; // Row 0 Col 2
				mode7.getKeyboardConfig().getKeyAssign()[7] = Keys.SHIFT_LEFT; // Row 7 (F-SCR) Col 1
				mode7.getKeyboardConfig().getKeyAssign()[8] = Keys.CONTROL_LEFT; // Row 8 (R-SCR) Col 1

				BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), fx.playerConfig, new Array<>());
				try {
				set(fx.main, MainController.class, "input", input);

				fx.menuState.openModal(false);
				fx.menuController.openView(View.KEY_CONFIG);
				KeyConfigMenuController kc = fx.menuController.getKeyConfigMenuController();
				kc.selectMode(Mode.BEAT_7K);
				kc.switchPlaySide(PlaySide.P1);

				check(!kc.isCapturingAny(), "not capturing initially");
				check(!kc.isRowPhysicallyPressed(0), "row 0 idle -> false");
				checkEq(0, kc.getTurntableSpinDirection(0), "turntable idle -> 0");

				// Col 1 press on row 0
				pressedGdxKeys[Keys.Z] = true;
				check(kc.isRowPhysicallyPressed(0), "row 0 Col 1 pressed -> true");
				pressedGdxKeys[Keys.Z] = false;
				check(!kc.isRowPhysicallyPressed(0), "row 0 Col 1 released -> false");

				// Col 2 press on row 0
				pressedGdxKeys[Keys.X] = true;
				check(kc.isRowPhysicallyPressed(0), "row 0 Col 2 pressed -> true");
				pressedGdxKeys[Keys.X] = false;

				// Turntable spin direction: F-SCR (+1), R-SCR (-1), both pressed (0), idle (0)
				pressedGdxKeys[Keys.SHIFT_LEFT] = true;
				checkEq(1, kc.getTurntableSpinDirection(0), "F-SCR pressed -> turntable spin +1");
				pressedGdxKeys[Keys.CONTROL_LEFT] = true;
				checkEq(0, kc.getTurntableSpinDirection(0), "both F-SCR and R-SCR pressed -> turntable spin 0");
				pressedGdxKeys[Keys.SHIFT_LEFT] = false;
				checkEq(-1, kc.getTurntableSpinDirection(0), "R-SCR pressed -> turntable spin -1");

				// While capturing: BOTH isRowPhysicallyPressed and getTurntableSpinDirection MUST return false / 0!
				pressedGdxKeys[Keys.Z] = true;
				check(kc.startCapture(0, DeviceSlot.ALL), "arm capture to test feedback mute");
				check(kc.isCapturingAny(), "capturing active");
				check(!kc.isRowPhysicallyPressed(0), "isRowPhysicallyPressed MUST return false while capturing");
				checkEq(0, kc.getTurntableSpinDirection(0), "getTurntableSpinDirection MUST return 0 while capturing");

				kc.cancelCapture();
				check(kc.isRowPhysicallyPressed(0), "feedback resumes after cancelCapture");
				checkEq(-1, kc.getTurntableSpinDirection(0), "turntable feedback resumes after cancelCapture");

				fx.menuState.close();
				} finally {
					input.dispose();
				}
			}
		} finally {
			Gdx.input = prevInput;
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 6: SkinSettings Direct Selection + ApplyTimingReport + 3-Way i18n + Simplified Chinese
	// ============================================================================================

	private static void testSection6SkinSettingsDirectSelectionAndI18nSimplifiedChinese() throws Exception {
		Path tempDir = Files.createTempDirectory("phase7i-sec6-");
		try (MenuFixture fx = new MenuFixture(tempDir, "Sec6User")) {
			// 6A. SkinSettingsController selectSkin / selectOption / selectFile (valid + OOB) + ApplyTimingReport
			Path skinDir = Files.createDirectories(tempDir.resolve("skin-files"));
			Files.writeString(skinDir.resolve("a.png"), "a");
			Files.writeString(skinDir.resolve("b.png"), "b");

			SkinHeader h0 = makeTestSkinHeader(tempDir.resolve("skinA.json"), "Skin Alpha", skinDir);
			SkinHeader h1 = makeTestSkinHeader(tempDir.resolve("skinB.json"), "Skin Beta", skinDir);

			MusicSelector selector = allocate(MusicSelector.class);
			set(selector, MainState.class, "main", fx.main);
			set(selector, MainState.class, "skin", new MusicSelectSkin(h0));
			set(selector, MusicSelector.class, "config", fx.playerConfig);
			set(selector, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			set(fx.main, MainController.class, "current", selector);

			SkinSettingsController ssc = new SkinSettingsController(fx.main, () -> List.of(h0, h1), id -> null);
			ssc.refresh();

			List<String> skinNames = ssc.getAvailableSkinNames();
			checkEq(2, skinNames.size(), "getAvailableSkinNames() returns 2 skins");
			checkEq("Skin Alpha", skinNames.get(0), "skin 0 name");
			checkEq("Skin Beta", skinNames.get(1), "skin 1 name");

			// Valid + OOB selectSkin
			check(!ssc.selectSkin(-1), "selectSkin(-1) OOB returns false");
			check(!ssc.selectSkin(2), "selectSkin(2) OOB returns false");
			check(ssc.selectSkin(1), "selectSkin(1) valid");
			checkEq(1, ssc.getSelectedSkinIndex(), "selectedSkinIndex == 1");
			check(ssc.selectSkin(0), "selectSkin(0) back to active skin");
			checkEq(0, ssc.getSelectedSkinIndex(), "selectedSkinIndex == 0");

			// Valid + OOB selectOption
			check(ssc.getOptionRows().size() == 1, "1 custom option row present");
			int optCount = ssc.getOptionRows().get(0).labels().size();
			check(optCount >= 3, "option row exposes all custom choices (plus Random)");
			check(!ssc.selectOption(-1, 0), "selectOption OOB row -1");
			check(!ssc.selectOption(1, 0), "selectOption OOB row 1");
			check(!ssc.selectOption(0, -1), "selectOption OOB option -1");
			check(!ssc.selectOption(0, optCount), "selectOption OOB option == size");
			check(ssc.selectOption(0, 2), "selectOption(0, 2) valid");
			checkEq(2, ssc.getOptionRows().get(0).selectedIndex(), "option 0 selectedIndex == 2");

			// Valid + OOB selectFile
			check(ssc.getFileRows().size() == 1, "1 custom file row present");
			int choiceCount = ssc.getFileRows().get(0).choices().size();
			check(choiceCount >= 2, "at least 2 file choices discovered");
			check(!ssc.selectFile(-1, 0), "selectFile OOB row -1");
			check(!ssc.selectFile(1, 0), "selectFile OOB row 1");
			check(!ssc.selectFile(0, -1), "selectFile OOB choice -1");
			check(!ssc.selectFile(0, choiceCount), "selectFile OOB choice == size");
			check(ssc.selectFile(0, 1), "selectFile(0, 1) valid");
			checkEq(1, ssc.getFileRows().get(0).selectedIndex(), "file 0 selectedIndex == 1");

			// applyLive() populates non-null ApplyTimingReport
			ssc.applyLive();
			SkinSettingsController.ApplyTimingReport timing = ssc.getLastApplyTiming();
			check(timing != null && timing.totalMs() >= 0L && timing.loadMs() >= 0L
							&& timing.replaceMs() >= 0L && timing.persistMs() >= 0L,
					"ApplyTimingReport must be non-null with non-negative stage timings after applyLive()");

			// 6B. 3-Way i18n parity + Simplified Chinese toolbox & zero traditional seiki
			Properties enProps = loadUtf8Properties("resources/InGameMenu.properties");
			Properties zhProps = loadUtf8Properties("resources/InGameMenu_zh.properties");
			Properties jaProps = loadUtf8Properties("resources/InGameMenu_ja.properties");
			Set<String> enKeys = enProps.stringPropertyNames();
			Set<String> zhKeys = zhProps.stringPropertyNames();
			Set<String> jaKeys = jaProps.stringPropertyNames();
			checkEq(enKeys, zhKeys, "EN and ZH resource bundles must have exact equal key sets");
			checkEq(enKeys, jaKeys, "EN and JA resource bundles must have exact equal key sets");

			// Simplified Chinese toolbox keys: \u6b63 / \u955c / \u4e71 / \u7ec4 / \u9501
			checkEq("\u6b63", zhProps.getProperty("rt.ui.tb.normal"), "ZH rt.ui.tb.normal == Simplified");
			checkEq("\u955c", zhProps.getProperty("rt.ui.tb.mirror"), "ZH rt.ui.tb.mirror == Simplified");
			checkEq("\u4e71", zhProps.getProperty("rt.ui.tb.random"), "ZH rt.ui.tb.random == Simplified");
			checkEq("\u7ec4", zhProps.getProperty("rt.ui.tb.group"), "ZH rt.ui.tb.group == Simplified");
			checkEq("\u9501", zhProps.getProperty("rt.ui.tb.lock"), "ZH rt.ui.tb.lock == Simplified");

			// Zero occurrences of traditional \u6b63\u898f in InGameMenu_zh.properties
			for (String key : zhKeys) {
				String val = zhProps.getProperty(key);
				check(val != null && !val.contains("\u6b63\u898f"),
						"InGameMenu_zh.properties must have zero traditional seiki at key=" + key);
			}
			// JA & EN D9 #1011 polish spot checks
			checkEq("\u30b9\u30ed\u30c3\u30c8", jaProps.getProperty("kc.ui.profileLabel"), "JA kc.ui.profileLabel");
			checkEq("1P \u00b7 \u6b63\u898f", jaProps.getProperty("kc.ui.side1pTag"), "JA kc.ui.side1pTag");
			checkEq("1 device bound", enProps.getProperty("kc.ui.boundDeviceSingle"), "EN kc.ui.boundDeviceSingle");
		} finally {
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Section 7: 50-Case (Mode x PlaySide x ControllerBackend) Save-Failure Rollback Matrix (#1022/#1025)
	// ============================================================================================

	private static void testSection7AllModesSidesBackendsRollbackMatrixAndI18nPolish() throws Exception {
		final Object[][] modeSides = new Object[][] {
				{ Mode.BEAT_5K, PlaySide.P1, 7 },
				{ Mode.BEAT_5K, PlaySide.P2, 7 },
				{ Mode.BEAT_7K, PlaySide.P1, 9 },
				{ Mode.BEAT_7K, PlaySide.P2, 9 },
				{ Mode.POPN_9K, PlaySide.P1, 9 },
				{ Mode.BEAT_10K, PlaySide.P1, 14 },
				{ Mode.BEAT_14K, PlaySide.P1, 18 },
				{ Mode.KEYBOARD_24K, PlaySide.P1, 26 },
				{ Mode.KEYBOARD_24K, PlaySide.P2, 26 },
				{ Mode.KEYBOARD_24K_DOUBLE, PlaySide.P1, 52 }
		};
		final ControllerBackend[] backends = new ControllerBackend[] {
				ControllerBackend.JINPUT,
				ControllerBackend.SDL,
				ControllerBackend.SDL_ASYNC,
				ControllerBackend.SDL_RAW,
				ControllerBackend.SDL_RAW_ASYNC
		};

		Path tempDir = Files.createTempDirectory("phase7i-sec7-");
		try {
			Path blockingFile = tempDir.resolve("not-a-directory");
			Files.writeString(blockingFile, "block-save");

			for (Object[] ms : modeSides) {
				final Mode mode = (Mode) ms[0];
				final PlaySide side = (PlaySide) ms[1];
				final int expectedKeys = (Integer) ms[2];
				for (ControllerBackend backend : backends) {
					final String label = mode + "/" + side + "/" + backend;
					Path caseDir = Files.createDirectories(tempDir.resolve(mode.name() + "_" + side.name() + "_" + backend.name()));
					try (MenuFixture fx = new MenuFixture(caseDir, "RBUser")) {
						fx.playerConfig.selectControllerBackend(backend);
						PlayModeConfig pm = fx.playerConfig.getPlayInputConfig(mode, side);
						checkEq(expectedKeys, pm.getKeyboardConfig().getKeyAssign().length, label + " initial kb len");

						pm.getKeyboardConfig().getKeyAssign()[0] = Keys.Z;
						pm.getKeyboardConfig().ensureSecondaryKeyAssign()[0] = Keys.A;
						ControllerConfig[] ctrls = pm.getController();
						check(ctrls != null && ctrls.length == mode.player, label + " initial ctrl bank len");
						for (int c = 0; c < ctrls.length; c++) {
							ctrls[c].setName("Pad-" + backend.name() + "-" + (c + 1));
							ctrls[c].getKeyAssign()[0] = 3 + c;
							ctrls[c].ensureSecondaryKeyAssign()[0] = 7 + c;
							if (expectedKeys > 5) {
								ctrls[c].getKeyAssign()[5] = 11 + c;
								ctrls[c].ensureSecondaryKeyAssign()[5] = 15 + c;
							}
						}
						pm.getMidiConfig().getKeys()[0] = new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 60);
						pm.getMidiConfig().ensureSecondaryKeys()[0] = new MidiConfig.Input(MidiConfig.Input.Type.NOTE, 62);
						fx.playerConfig.syncActivePlayInputToSlotBank(mode, side);

						fx.menuState.openModal(false);
						fx.menuController.openView(View.KEY_CONFIG);
						KeyConfigMenuController kc = fx.menuController.getKeyConfigMenuController();
						kc.selectMode(mode);
						if (PlaySide.supports(mode)) {
							kc.switchPlaySide(side);
						}

						// Point playerpath to regular file to force atomic save failure
						fx.config.setPlayerpath(blockingFile.toString());

						// 1) clearSlot save failure must preserve exact object, backend, all keys, 2nd col, and ctrl names
						check(!kc.clearSlot(0, DeviceSlot.KEYBOARD), label + " clearSlot fails on unwritable dir");
						check(kc.isStatusError(), label + " clearSlot sets error status");
						PlayModeConfig afterClear = fx.playerConfig.getPlayInputConfig(mode, side);
						check(afterClear == pm, label + " PlayModeConfig must NOT be reconstructed");
						checkEq(expectedKeys, afterClear.getKeyboardConfig().getKeyAssign().length, label + " kb len preserved");
						checkEq(Keys.Z, afterClear.getKeyboardConfig().getKeyAssign()[0], label + " kb col1 restored");
						checkEq(Keys.A, afterClear.getKeyboardConfig().ensureSecondaryKeyAssign()[0], label + " kb col2 restored");
						ControllerConfig[] afterCtrls = afterClear.getController();
						check(afterCtrls != null && afterCtrls.length == mode.player, label + " ctrl bank preserved");
						for (int c = 0; c < afterCtrls.length; c++) {
							checkEq("Pad-" + backend.name() + "-" + (c + 1), afterCtrls[c].getName(),
									label + " ctrl[" + c + "] name preserved (backend stayed " + backend + ")");
							checkEq(3 + c, afterCtrls[c].getKeyAssign()[0], label + " ctrl[" + c + "] col1 restored");
							checkEq(7 + c, afterCtrls[c].ensureSecondaryKeyAssign()[0], label + " ctrl[" + c + "] col2 restored");
							if (expectedKeys > 5) {
								checkEq(11 + c, afterCtrls[c].getKeyAssign()[5], label + " ctrl[" + c + "] key5 col1 restored");
								checkEq(15 + c, afterCtrls[c].ensureSecondaryKeyAssign()[5], label + " ctrl[" + c + "] key5 col2 restored");
							}
						}
						checkEq(60, afterClear.getMidiConfig().getKeys()[0].value, label + " midi col1 restored");
						checkEq(62, afterClear.getMidiConfig().ensureSecondaryKeys()[0].value, label + " midi col2 restored");

						// 2) restoreDefaults save failure must also preserve backend and all bindings
						check(!kc.restoreDefaults(DeviceSlot.KEYBOARD), label + " restoreDefaults fails on unwritable dir");
						checkEq(Keys.Z, afterClear.getKeyboardConfig().getKeyAssign()[0], label + " restoreDefaults kb col1 restored");
						checkEq(Keys.A, afterClear.getKeyboardConfig().ensureSecondaryKeyAssign()[0], label + " restoreDefaults kb col2 restored");
						checkEq("Pad-" + backend.name() + "-1", afterClear.getController()[0].getName(),
								label + " restoreDefaults ctrl0 name/backend preserved");

						// 3) For DP modes, swapControllerSides save failure must also preserve both controllers & backend
						if (mode.player == 2) {
							check(!kc.swapControllerSides(), label + " swapControllerSides fails on unwritable dir");
							checkEq("Pad-" + backend.name() + "-1", afterClear.getController()[0].getName(),
									label + " swap rollback ctrl0 name");
							checkEq("Pad-" + backend.name() + "-2", afterClear.getController()[1].getName(),
									label + " swap rollback ctrl1 name");
						}
					}
				}
			}
		} finally {
			TestFiles.deleteTree(tempDir);
		}
		passedSections++;
	}

	// ============================================================================================
	// Helpers & Fixtures
	// ============================================================================================

	private record Edge(boolean pressed, long timeUs) {
	}

	private static JudgeEventQueue.Batch drainAndApply(BMSPlayerInputProcessor input) {
		JudgeEventQueue.Batch batch = new JudgeEventQueue.Batch();
		JudgeEventQueue q = input.getJudgeEventQueue();
		q.drain(batch);
		for (int i = 0; i < batch.size; i++) {
			q.apply(batch.keys[i], batch.pressed[i]);
		}
		return batch;
	}

	private static Controller mockController(String name, AtomicBoolean connected) {
		return (Controller) Proxy.newProxyInstance(
				Controller.class.getClassLoader(),
				new Class<?>[] { Controller.class },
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

	private static MidiInputProcessor createMockMidiProcessor(BMSPlayerInputProcessor input, boolean withDevice) throws Exception {
		List<MidiDevice> devs = new ArrayList<>();
		if (withDevice) {
			devs.add(new StubMidiDevice("StubMIDI-1"));
		}
		Constructor<MidiInputProcessor> ctor = MidiInputProcessor.class.getDeclaredConstructor(
				BMSPlayerInputProcessor.class, List.class);
		ctor.setAccessible(true);
		MidiInputProcessor midi = ctor.newInstance(input, devs);
		if (withDevice) {
			midi.open();
		}
		return midi;
	}

	private static void setMidiLastNote(MidiInputProcessor midi, int note) throws Exception {
		set(midi, MidiInputProcessor.class, "lastPressedKeyAvailable", true);
		set(midi, MidiInputProcessor.class, "lastPressedKey", new MidiConfig.Input(MidiConfig.Input.Type.NOTE, note));
	}

	private static SkinHeader makeTestSkinHeader(Path path, String name, Path fileDir) {
		SkinHeader h = new SkinHeader();
		h.setPath(path);
		h.setName(name);
		h.setSkinType(SkinType.MUSIC_SELECT);
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		SkinHeader.CustomOption opt = new SkinHeader.CustomOption(
				"JudgeDisplay", new int[] { 900, 901, 902 }, new String[] { "Off", "Fast", "Detail" }, "Off");
		h.setCustomOptions(new SkinHeader.CustomOption[] { opt });
		SkinHeader.CustomFile file = new SkinHeader.CustomFile(
				"BgImage", fileDir.toString().replace('\\', '/') + "/*.png", "a.png");
		h.setCustomFiles(new SkinHeader.CustomFile[] { file });
		return h;
	}

	private static Properties loadUtf8Properties(String resourcePath) throws Exception {
		Properties props = new Properties();
		try (InputStream in = Phase7IBetaPolishTest.class.getClassLoader().getResourceAsStream(resourcePath)) {
			check(in != null, "missing resource: " + resourcePath);
			try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
				props.load(reader);
			}
		}
		return props;
	}

	private static final class StubMidiDevice implements MidiDevice {
		private final Info info;
		private boolean open;

		StubMidiDevice(String name) {
			this.info = new Info(name, "Test", "Stub MIDI input", "1.0") {};
		}

		@Override public Info getDeviceInfo() { return info; }
		@Override public void open() { open = true; }
		@Override public void close() { open = false; }
		@Override public boolean isOpen() { return open; }
		@Override public long getMicrosecondPosition() { return -1L; }
		@Override public int getMaxReceivers() { return 0; }
		@Override public int getMaxTransmitters() { return 1; }
		@Override public Receiver getReceiver() throws MidiUnavailableException { throw new MidiUnavailableException(); }
		@Override public List<Receiver> getReceivers() { return List.of(); }
		@Override public Transmitter getTransmitter() {
			return new Transmitter() {
				private Receiver r;
				@Override public void setReceiver(Receiver receiver) { this.r = receiver; }
				@Override public Receiver getReceiver() { return r; }
				@Override public void close() {}
			};
		}
		@Override public List<Transmitter> getTransmitters() { return List.of(); }
	}

	private static final class MenuFixture implements AutoCloseable {
		final Path playersDir;
		final Config config;
		final PlayerConfig playerConfig;
		final MainController main;
		final InGameMenuState menuState;
		final InGameMenuController menuController;
		final MusicSelector selector;

		MenuFixture(Path tempDir, String playerId) throws Exception {
			this.playersDir = Files.createDirectories(tempDir.resolve("players"));
			Files.createDirectories(playersDir.resolve(playerId));
			this.config = new Config();
			this.config.setPlayerpath(playersDir.toString());
			this.config.setPlayername(playerId);
			this.playerConfig = new PlayerConfig();
			this.playerConfig.setId(playerId);
			this.playerConfig.setName(playerId);
			PlayerConfig.write(playersDir.toString(), this.playerConfig);

			this.main = allocate(MainController.class);
			this.menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "systemConfigPathOverride", tempDir.resolve("config_sys.json"));

			PlayerResource res = allocate(PlayerResource.class);
			set(res, PlayerResource.class, "pconfig", playerConfig);
			set(res, PlayerResource.class, "config", config);
			set(main, MainController.class, "resource", res);

			this.selector = allocate(MusicSelector.class);
			set(selector, MainState.class, "main", main);
			set(selector, MusicSelector.class, "config", playerConfig);
			set(selector, MusicSelector.class, "selectedPlaySide", PlaySide.P1);
			set(main, MainController.class, "current", selector);

			this.menuController = new InGameMenuController(main);
			set(main, MainController.class, "inGameMenuController", menuController);
			this.menuState.setModeChangeListener(menuController::onMenuModeChanged);
		}

		@Override
		public void close() {
			menuState.close();
		}
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError("FAILED: " + message);
		}
		passedChecks++;
	}

	private static void checkEq(Object expected, Object actual, String message) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + message + " (expected=" + expected + ", actual=" + actual + ")");
		}
		passedChecks++;
	}
}
