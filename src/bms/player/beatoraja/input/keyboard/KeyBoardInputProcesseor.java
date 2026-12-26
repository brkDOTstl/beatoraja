package bms.player.beatoraja.input.keyboard;

import bms.player.beatoraja.input.BMSPlayerInputDevice;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.InputDiagnostics;
import bms.player.beatoraja.input.mouse.MouseScratchInput;
import bms.player.beatoraja.input.PollingLwjgl3Input;

import java.util.Arrays;

import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.MainState.MainStateType;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.Input.Keys;

/**
 * キーボード入力処理用クラス
 * 
 * @author exch
 */
public class KeyBoardInputProcesseor extends BMSPlayerInputDevice implements InputProcessor {

	public static final int MASK_SHIFT = 1 << 0;
	public static final int MASK_CTRL = 1 << 1;
	public static final int MASK_ALT = 1 << 2;

	private int[] keys = new int[] { Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT,
			Keys.CONTROL_LEFT, Keys.COMMA, Keys.L, Keys.PERIOD, Keys.SEMICOLON, Keys.SLASH, Keys.APOSTROPHE,
			Keys.BACKSLASH, Keys.SHIFT_RIGHT, Keys.CONTROL_RIGHT };
	private int[] secondaryKeys = new int[0];
	private int[] pollKeys = new int[0];
	private int[] control = new int[] { Keys.Q, Keys.W, -1 };
	private int[] secondaryControl = new int[] { -1, -1, -1 };
	private int[] configuredKeys;
	private int[] configuredSecondaryKeys;
	private KeyboardConfig keyboardConfig;
	private PlayerConfig shortcutProfile;
	private MainStateType shortcutScreen;
	private boolean shortcutEditorActive;
	private boolean livePlay;
	private final boolean[] heldDigitsAtEntry = new boolean[10];
	private final KeyboardShortcutInput shortcuts = new KeyboardShortcutInput();

	private MouseScratchInput mouseScratchInput;

	private final IntArray reserved;
	/**
	 * 最後に押されたキー
	 */
	private int lastPressedKey = -1;
	private int lastPressedModifiers;

	private boolean textmode = false;
	private final boolean[] suppressedTextControlKeys = new boolean[256];
	private boolean escapeTapConsumedThisFrame;

	/**
	 * 画面の解像度。マウスの入力イベント処理で使用
	 */
	private Resolution resolution;

	/**
	 * 各キーのon/off状態
	 */
	private final boolean[] keystate = new boolean[256];
	/**
	 * 各キーの状態変化時間
	 */
	private final long[] keytime = new long[256];
	/**
	 * 各キーが最後に押されたときで押されてる修飾キー
	 */
	private final int[] keymodifiers = new int[256];
	/**
	 * キーの最少入力間隔(ms)
	 */
	private int duration;
	private int[] queuedGameKeys = new int[0];
	private final long[] keyboardEventTimes = new long[256];
	private long lastRawDispatchedMicro = Long.MIN_VALUE;
	private boolean[] rawSkipLanes = new boolean[0];
	private boolean[] rawDeferredLanes = new boolean[0];
	private final long[] rawEventNanos = new long[1];
	private final boolean[] rawEventPressed = new boolean[1];

	public KeyBoardInputProcesseor(BMSPlayerInputProcessor bmsPlayerInputProcessor, KeyboardConfig config, Resolution resolution) {
		super(bmsPlayerInputProcessor, Type.KEYBOARD);
		this.mouseScratchInput = new MouseScratchInput(bmsPlayerInputProcessor, this, config);
		this.setConfig(config);
		this.resolution = resolution;
		
		reserved = new IntArray();
		Arrays.stream(ControlKeys.VALUES).forEach(keys -> reserved.add(keys.keycode));
		
		Arrays.fill(keytime, Long.MIN_VALUE);
		Arrays.fill(keyboardEventTimes, Long.MIN_VALUE);
	}

	public synchronized void setConfig(KeyboardConfig config) {
		this.keyboardConfig = config;
		this.configuredKeys = config.getKeyAssign().clone();
		final int[] secRaw = config.getSecondaryKeyAssign();
		if (secRaw != null) {
			this.configuredSecondaryKeys = new int[configuredKeys.length];
			Arrays.fill(this.configuredSecondaryKeys, -1);
			System.arraycopy(secRaw, 0, this.configuredSecondaryKeys, 0, Math.min(secRaw.length, configuredKeys.length));
		} else {
			this.configuredSecondaryKeys = null;
		}
		this.duration = config.getDuration();
		this.control = new int[] { config.getStart(), config.getSelect(), config.getFunction() };
		this.secondaryControl = new int[] { config.getSecondaryStart(), config.getSecondarySelect(), config.getSecondaryFunction() };
		if (config.getFunction() < 0 && config.getSecondaryFunction() < 0) {
			this.bmsPlayerInputProcessor.functionChanged(false);
		}
		mouseScratchInput.setConfig(config);
		configureShortcuts();
		rebuildLaneKeys(config);
	}

	private void rebuildLaneKeys(KeyboardConfig config) {
		keys = configuredKeys.clone();
		secondaryKeys = new int[keys.length];
		Arrays.fill(secondaryKeys, -1);
		boolean anySecondary = false;
		for (int i = 0; i < keys.length; i++) {
			if ((!livePlay && KeyboardShortcut.isDigit(keys[i]))
					|| (shortcutScreen == MainStateType.MUSICSELECT && shortcuts.owns(keys[i]))) keys[i] = -1;
			if (configuredSecondaryKeys != null && i < configuredSecondaryKeys.length) {
				int sec = configuredSecondaryKeys[i];
				if (sec >= 0 && sec != keys[i]
						&& !((!livePlay && KeyboardShortcut.isDigit(sec))
								|| (shortcutScreen == MainStateType.MUSICSELECT && shortcuts.owns(sec)))) {
					secondaryKeys[i] = sec;
					anySecondary = true;
				}
			}
		}
		if (anySecondary) {
			pollKeys = new int[keys.length * 2];
			System.arraycopy(keys, 0, pollKeys, 0, keys.length);
			System.arraycopy(secondaryKeys, 0, pollKeys, keys.length, keys.length);
		} else {
			pollKeys = keys;
		}
		var mouse = config.getMouseScratchConfig();
		queuedGameKeys = java.util.stream.IntStream.range(0, keys.length)
				.filter(i -> (keys[i] >= 0 || secondaryKeys[i] >= 0) && (!mouse.isMouseScratchEnabled()
						|| i >= mouse.getKeyAssign().length || mouse.getKeyAssign()[i] < 0)).toArray();
		if (Gdx.input instanceof PollingLwjgl3Input input) input.configureKeyboardEvents(textmode ? new int[0] : pollKeys);
	}

	public synchronized void setShortcutContext(PlayerConfig profile, MainStateType screen, boolean livePlay) {
		if (this.livePlay == livePlay && shortcutProfile == profile && shortcutScreen == screen) return;
		boolean resetDigits = this.livePlay != livePlay || screen == MainStateType.MUSICSELECT
				|| shortcutScreen == MainStateType.MUSICSELECT;
		shortcutProfile = profile;
		shortcutScreen = screen;
		shortcutEditorActive = false;
		this.livePlay = livePlay;
		configureShortcuts();
		for (int i = 0; i < keys.length; i++) {
			int key = keys[i];
			if (key < 0 || !((resetDigits && KeyboardShortcut.isDigit(key))
					|| (screen == MainStateType.MUSICSELECT && shortcuts.owns(key)))) continue;
			if (keystate[key]) bmsPlayerInputProcessor.setKeyState(i, false, Long.MIN_VALUE);
			keystate[key] = false;
			keytime[key] = keyboardEventTimes[key] = Long.MIN_VALUE;
		}
		if (resetDigits) for (int key = Keys.NUM_0; key <= Keys.NUM_9; key++) {
			keystate[key] = false;
			keytime[key] = Long.MIN_VALUE;
			keyboardEventTimes[key] = Long.MIN_VALUE;
			boolean held = physicalPressed(key);
			heldDigitsAtEntry[key - Keys.NUM_0] = livePlay && held;
			suppressedTextControlKeys[key] = !livePlay && held;
		}
		rebuildLaneKeys(keyboardConfig);
	}

	private void configureShortcuts() {
		shortcuts.configure(shortcutProfile, shortcutScreen, key -> {
			// A conflicting profile edited outside KeyConfig must not steal gameplay or result input.
			if (shortcutScreen == MainStateType.MUSICSELECT || shortcutScreen == MainStateType.CONFIG
					|| shortcutScreen == MainStateType.SKINCONFIG) return true;
			for (int assigned : configuredKeys) if (key == assigned) return false;
			if (configuredSecondaryKeys != null) {
				for (int assigned : configuredSecondaryKeys) if (assigned >= 0 && key == assigned) return false;
			}
			for (int ctrl : control) if (ctrl >= 0 && key == ctrl) return false;
			for (int ctrl : secondaryControl) if (ctrl >= 0 && key == ctrl) return false;
			return true;
		}, KeyBoardInputProcesseor::physicalPressed);
	}

	public synchronized void setShortcutEditorActive(boolean active) {
		shortcutEditorActive = active;
		configureShortcuts();
	}

	private static boolean physicalPressed(int key) {
		return Gdx.input != null && Gdx.input.isKeyPressed(key);
	}

	public synchronized boolean isShortcutHeld(KeyboardShortcut action) {
		return !textmode && !shortcutEditorActive && shortcutProfile != null
				&& shortcuts.held(action, shortcutProfile.getShortcutBinding(action));
	}

	public synchronized boolean consumeShortcut(KeyboardShortcut action) {
		return !imeTextMode && !shortcutEditorActive && shortcuts.consume(action);
	}

	/** The overlay owns the render-thread input while ordinary polling is suspended. */
	public synchronized boolean isOverlayTogglePressed() {
		if (textmode || shortcutProfile == null) return false;
		int binding = shortcutProfile.getShortcutBinding(KeyboardShortcut.ADJUST_SKIN);
		int key = KeyboardShortcut.key(binding);
		return binding >= 0 && Gdx.input.isKeyJustPressed(key)
				&& shortcuts.match(key, currentlyHeldModifiers()) == KeyboardShortcut.ADJUST_SKIN;
	}

	public boolean keyDown(int keycode) {
		if (WindowsConversionKeyDiagnostics.enabledFor(keycode))
			WindowsConversionKeyDiagnostics.log("keyDown", keycode,
					"textMode=" + textmode + ", ime=" + imeTextMode);
		lastPressedModifiers = currentlyHeldModifiers();
		setLastPressedKey(keycode);
		return true;
	}

	public boolean keyTyped(char keycode) {
		return false;
	}

	public boolean keyUp(int keycode) {
		return true;
	}

	public synchronized void clear() {
		// Arrays.fill(keystate, false);
		Arrays.fill(keytime, Long.MIN_VALUE);
		Arrays.fill(keyboardEventTimes, Long.MIN_VALUE);
		lastRawDispatchedMicro = Long.MIN_VALUE;
		Arrays.fill(suppressedTextControlKeys, false);
		escapeTapConsumedThisFrame = true;
		lastPressedKey = -1;
		mouseScratchInput.clear();
		if (Gdx.input instanceof PollingLwjgl3Input input) input.resetKeyboardEvents();
	}

    public synchronized int[] getQueuedMouseScratchGameKeys() { return mouseScratchInput.getQueuedGameKeys(); }

    public synchronized void resetWindowInput() {
        clear();
        shortcuts.reset(KeyBoardInputProcesseor::physicalPressed);
        mouseScratchInput.resetWindowInput();
        Arrays.fill(keystate, false);
        Arrays.fill(keymodifiers, 0);
    }

	public synchronized void poll(final long microtime) {
		pollInternal(microtime, bmsPlayerInputProcessor.getStartTime());
	}

	private void pollInternal(final long microtime, final long origin) {
		final PollingLwjgl3Input pollingInput = Gdx.input instanceof PollingLwjgl3Input input ? input : null;
		final InputDiagnostics diagnostics = pollingInput != null ? pollingInput.getDiagnostics() : null;
		if (!imeTextMode && !shortcutEditorActive)
			shortcuts.poll(KeyBoardInputProcesseor::physicalPressed, KeyBoardInputProcesseor::currentlyHeldModifiers, textmode);
		if (!textmode) {
			final RawKeyboardQueue rawQueue = pollingInput != null ? pollingInput.getActiveRawKeyboardQueue() : null;
			if (rawQueue != null) {
				pollRawLaneKeys(rawQueue, pollingInput, diagnostics, microtime, origin);
			} else {
				final int[] activePollKeys = pollKeys.length > 0 ? pollKeys : keys;
				final int laneLen = keys.length;
				if (pollingInput != null) {
					final KeyboardEventQueue kbEvents = pollingInput.getKeyboardEvents();
					// Pass 1: consume held-digit baseline edges before lane polling.
					for (int slot = 0; slot < activePollKeys.length; slot++) {
						final int gdxKey = activePollKeys[slot];
						if (gdxKey < 0) {
							continue;
						}
						final int digit = KeyboardShortcut.isDigit(gdxKey) ? gdxKey - Keys.NUM_0 : -1;
						if (digit >= 0 && heldDigitsAtEntry[digit]) {
							if (kbEvents.pollReady(gdxKey, true, microtime, Long.MIN_VALUE, 0) == 0) {
								heldDigitsAtEntry[digit] = false;
							}
						}
					}
					// Pass 2: drain eligible edges across both primary and secondary columns in exact
					// chronological offer order so overlapping dual-key holds never emit phantom releases
					// and true sequential re-hits across columns are never swallowed.
					boolean[] reportedDeferred = null;
					while (true) {
						int bestSlot = -1;
						long bestSeq = Long.MAX_VALUE;
						for (int slot = 0; slot < activePollKeys.length; slot++) {
							final int gdxKey = activePollKeys[slot];
							if (gdxKey < 0) {
								continue;
							}
							final int digit = KeyboardShortcut.isDigit(gdxKey) ? gdxKey - Keys.NUM_0 : -1;
							if (digit >= 0 && heldDigitsAtEntry[digit]) {
								continue;
							}
							final long seq = kbEvents.peekReadySeq(gdxKey, keystate[gdxKey], microtime,
									keyboardEventTimes[gdxKey], duration);
							if (seq == -2L) {
								if (diagnostics != null) {
									if (reportedDeferred == null) {
										reportedDeferred = new boolean[activePollKeys.length];
									}
									if (!reportedDeferred[slot]) {
										reportedDeferred[slot] = true;
										diagnostics.keyboardDecision(gdxKey, false, System.nanoTime());
									}
								}
								continue;
							}
							if (seq >= 0L && seq < bestSeq) {
								bestSeq = seq;
								bestSlot = slot;
							}
						}
						if (bestSlot < 0) {
							break;
						}
						final int gdxKey = activePollKeys[bestSlot];
						final int lane = bestSlot < laneLen ? bestSlot : (bestSlot - laneLen);
						final int col = bestSlot < laneLen ? 0 : 1;
						final int value = kbEvents.pollReady(gdxKey, keystate[gdxKey], microtime,
								keyboardEventTimes[gdxKey], duration);
						if (value < 0) {
							continue;
						}
						if (diagnostics != null) {
							diagnostics.keyboardEventRead(gdxKey, kbEvents.callbackTime(gdxKey),
									kbEvents.publicationTime(gdxKey), System.nanoTime());
							diagnostics.keyboardDecision(gdxKey, true, System.nanoTime());
						}
						keystate[gdxKey] = value != 0;
						keytime[gdxKey] = microtime;
						keyboardEventTimes[gdxKey] = microtime;
						var timing = kbEvents.lastTrace(gdxKey);
						var acceptedTrace = timing != null ? new KeyboardTimingTrace.Accepted(timing, System.nanoTime()) : null;
						if (col == 0) {
							bmsPlayerInputProcessor.keyboardKeyChanged(microtime, lane, value != 0, acceptedTrace);
						} else {
							bmsPlayerInputProcessor.keyboardKeyChanged(microtime, lane, value != 0, acceptedTrace, col);
						}
						bmsPlayerInputProcessor.setAnalogState(lane, false, 0);
					}
				} else {
					for (int pass = 0; pass < 2; pass++) {
						final boolean wantPressed = pass == 0;
						for (int slot = 0; slot < activePollKeys.length; slot++) {
							final int gdxKey = activePollKeys[slot];
							if (gdxKey < 0) {
								continue;
							}
							final int lane = slot < laneLen ? slot : (slot - laneLen);
							final int col = slot < laneLen ? 0 : 1;
							final int digit = KeyboardShortcut.isDigit(gdxKey) ? gdxKey - Keys.NUM_0 : -1;
							final boolean pressed = Gdx.input.isKeyPressed(gdxKey);
							if (digit >= 0 && heldDigitsAtEntry[digit]) {
								if (!pressed) heldDigitsAtEntry[digit] = false;
								continue;
							}
							if (pressed != wantPressed) {
								continue;
							}
							if (diagnostics != null && pressed != keystate[gdxKey])
								diagnostics.keyboardDecision(gdxKey, microtime >= keytime[gdxKey] + duration * 1000, System.nanoTime());
							if (pressed != keystate[gdxKey] && microtime >= keytime[gdxKey] + duration * 1000) {
								keystate[gdxKey] = pressed;
								keytime[gdxKey] = microtime;
								if (col == 0) {
									bmsPlayerInputProcessor.keyboardKeyChanged(microtime, lane, pressed, null);
								} else {
									bmsPlayerInputProcessor.keyboardKeyChanged(microtime, lane, pressed, null, col);
								}
								this.bmsPlayerInputProcessor.setAnalogState(lane, false, 0);
							}
						}
					}
				}
			}

			pollMergedControl(0, () -> this.bmsPlayerInputProcessor.startChanged(true),
					() -> this.bmsPlayerInputProcessor.startChanged(false));
			pollMergedControl(1, () -> this.bmsPlayerInputProcessor.setSelectPressed(true),
					() -> this.bmsPlayerInputProcessor.setSelectPressed(false));
			pollMergedControl(2, () -> this.bmsPlayerInputProcessor.functionChanged(true),
					() -> this.bmsPlayerInputProcessor.functionChanged(false));
		}
		
		for (ControlKeys key : ControlKeys.VALUES) {
			if (livePlay && KeyboardShortcut.isDigit(key.keycode)) {
				if (isBoundToLaneOrControl(key.keycode)) continue;
				final int digit = key.keycode - Keys.NUM_0;
				final boolean pressed = physicalPressed(key.keycode);
				if (heldDigitsAtEntry[digit]) {
					if (!pressed) {
						heldDigitsAtEntry[digit] = false;
						keystate[key.keycode] = false;
						keytime[key.keycode] = Long.MIN_VALUE;
					}
					continue;
				}
				if (suppressedTextControlKeys[key.keycode]) {
					if (!pressed) {
						suppressedTextControlKeys[key.keycode] = false;
						keystate[key.keycode] = false;
						keytime[key.keycode] = Long.MIN_VALUE;
					}
					continue;
				}
				if (!(textmode && isEditingControl(key)) && pressed != keystate[key.keycode]) {
					keystate[key.keycode] = pressed;
					keytime[key.keycode] = microtime;
					keymodifiers[key.keycode] = pressed ? currentlyHeldModifiers() : 0;
				}
				continue;
			}
			final boolean pressed = controlState(key.keycode);
			if (suppressedTextControlKeys[key.keycode]) {
				if (!pressed) {
					suppressedTextControlKeys[key.keycode] = false;
					keystate[key.keycode] = false;
					keytime[key.keycode] = Long.MIN_VALUE;
				}
				continue;
			}
			if (!(textmode && isEditingControl(key)) && pressed != keystate[key.keycode]) {
				keystate[key.keycode] = pressed;
				keytime[key.keycode] = microtime;
				keymodifiers[key.keycode] = pressed ? currentlyHeldModifiers() : 0;
			}
		}
		
		mouseScratchInput.poll(microtime);
	}

	private void pollMergedControl(int idx, Runnable onDown, Runnable onUp) {
		final int p = idx < control.length ? control[idx] : -1;
		final int s = idx < secondaryControl.length ? secondaryControl[idx] : -1;
		final boolean pValid = p >= 0 && p < keystate.length;
		final boolean sValid = s >= 0 && s < keystate.length && s != p;
		if (!pValid && !sValid) return;
		final boolean prevAny = (pValid && keystate[p]) || (sValid && keystate[s]);
		if (pValid) keystate[p] = unsuppressedControlState(p);
		if (sValid) keystate[s] = unsuppressedControlState(s);
		final boolean nextAny = (pValid && keystate[p]) || (sValid && keystate[s]);
		if (nextAny != prevAny) {
			if (nextAny) onDown.run();
			else onUp.run();
		}
	}

	private void pollRawLaneKeys(RawKeyboardQueue rawQueue, PollingLwjgl3Input pollingInput,
			InputDiagnostics diagnostics, long microtime, long origin) {
		final int[] activePollKeys = pollKeys.length > 0 ? pollKeys : keys;
		final int laneLen = keys.length;
		if (rawSkipLanes.length < activePollKeys.length) {
			rawSkipLanes = new boolean[activePollKeys.length];
			rawDeferredLanes = new boolean[activePollKeys.length];
		}
		Arrays.fill(rawSkipLanes, 0, activePollKeys.length, false);
		Arrays.fill(rawDeferredLanes, 0, activePollKeys.length, false);

		for (int i = 0; i < activePollKeys.length; i++) {
			if (activePollKeys[i] < 0) continue;
			int digit = KeyboardShortcut.isDigit(activePollKeys[i]) ? activePollKeys[i] - Keys.NUM_0 : -1;
			if (digit >= 0 && heldDigitsAtEntry[digit]) {
				if (rawQueue.pollReady(activePollKeys[i], true, microtime, Long.MIN_VALUE, 0, rawEventNanos) != 0) {
					rawSkipLanes[i] = true;
				} else {
					heldDigitsAtEntry[digit] = false;
				}
			}
		}

		final KeyboardTimingTrace trace = pollingInput.getKeyboardTrace();
		final long pollNowNanos = System.nanoTime();
		int slot;
		while ((slot = rawQueue.pollEarliestReady(activePollKeys, keystate, keyboardEventTimes, rawSkipLanes,
				microtime, origin, duration, pollNowNanos, rawEventNanos, rawEventPressed, rawDeferredLanes)) >= 0) {
			final int gdxKey = activePollKeys[slot];
			final int lane = slot < laneLen ? slot : (slot - laneLen);
			final int col = slot < laneLen ? 0 : 1;
			final boolean pressed = rawEventPressed[0];
			final long arrivalNanos = rawEventNanos[0];

			long eventMicro = Math.min(microtime, arrivalNanos / 1000L - origin);
			if (duration > 0 && keyboardEventTimes[gdxKey] != Long.MIN_VALUE) {
				eventMicro = Math.max(eventMicro, keyboardEventTimes[gdxKey] + duration * 1000L);
			}
			if (lastRawDispatchedMicro != Long.MIN_VALUE) {
				eventMicro = Math.max(eventMicro, lastRawDispatchedMicro);
			}
			if (eventMicro > microtime) {
				eventMicro = microtime;
			}
			lastRawDispatchedMicro = eventMicro;

			final long readNanos = (diagnostics != null || trace != null) ? System.nanoTime() : 0L;
			if (diagnostics != null) {
				diagnostics.keyboardEventRead(gdxKey, arrivalNanos, arrivalNanos, readNanos);
				diagnostics.keyboardDecision(gdxKey, true, readNanos);
			}
			keystate[gdxKey] = pressed;
			keytime[gdxKey] = eventMicro;
			keyboardEventTimes[gdxKey] = eventMicro;
			KeyboardTimingTrace.Accepted accepted = null;
			if (trace != null) {
				var edge = trace.unmatched(arrivalNanos);
				edge.publishedNanos = arrivalNanos;
				accepted = new KeyboardTimingTrace.Accepted(edge, readNanos);
			}
			bmsPlayerInputProcessor.keyboardKeyChanged(eventMicro, lane, pressed, accepted, col);
			bmsPlayerInputProcessor.setAnalogState(lane, false, 0);
		}
		if (diagnostics != null) {
			long decisionNanos = System.nanoTime();
			for (int i = 0; i < activePollKeys.length; i++) {
				if (rawDeferredLanes[i] && activePollKeys[i] >= 0) {
					diagnostics.keyboardDecision(activePollKeys[i], false, decisionNanos);
				}
			}
		}
	}

	public synchronized void poll(long microtime, long origin) {
		if (origin == bmsPlayerInputProcessor.getStartTime()) pollInternal(microtime, origin);
	}

	private boolean controlState(int key) {
		if (Gdx.input instanceof PollingLwjgl3Input) {
			for (int assigned : keys) if (assigned == key) return keystate[key];
			for (int assigned : secondaryKeys) if (assigned >= 0 && assigned == key) return keystate[key];
		}
		return Gdx.input.isKeyPressed(key);
	}

	private boolean unsuppressedControlState(int key) {
		if ((!livePlay && KeyboardShortcut.isDigit(key))
				|| (shortcutScreen == MainStateType.MUSICSELECT && shortcuts.owns(key))) return false;
		if (suppressedTextControlKeys[key]) {
			if (!Gdx.input.isKeyPressed(key)) suppressedTextControlKeys[key] = false;
			return false;
		}
		return controlState(key);
	}

	private boolean isBoundToLaneOrControl(int keycode) {
		for (int assigned : keys) {
			if (assigned == keycode) return true;
		}
		for (int assigned : secondaryKeys) {
			if (assigned >= 0 && assigned == keycode) return true;
		}
		for (int ctrl : control) {
			if (ctrl >= 0 && ctrl == keycode) return true;
		}
		for (int ctrl : secondaryControl) {
			if (ctrl >= 0 && ctrl == keycode) return true;
		}
		return false;
	}

	public synchronized void suppressHeldControlKeys() {
		shortcuts.reset(KeyBoardInputProcesseor::physicalPressed);
		for (ControlKeys key : ControlKeys.VALUES) {
			if (livePlay && KeyboardShortcut.isDigit(key.keycode) && isBoundToLaneOrControl(key.keycode)) continue;
			suppressedTextControlKeys[key.keycode] = Gdx.input.isKeyPressed(key.keycode);
			if (KeyboardShortcut.isDigit(key.keycode))
				keytime[key.keycode] = Long.MIN_VALUE;
		}
		for (int key : control) {
			if (key >= 0 && key < suppressedTextControlKeys.length) {
				suppressedTextControlKeys[key] = Gdx.input.isKeyPressed(key);
			}
		}
		escapeTapConsumedThisFrame = true;
	}

	private static int currentlyHeldModifiers() {
		boolean shift = physicalPressed(Keys.SHIFT_LEFT) || physicalPressed(Keys.SHIFT_RIGHT);
		boolean ctrl = physicalPressed(Keys.CONTROL_LEFT) || physicalPressed(Keys.CONTROL_RIGHT);
		boolean alt = physicalPressed(Keys.ALT_LEFT) || physicalPressed(Keys.ALT_RIGHT);
		return (shift ? MASK_SHIFT : 0) | (ctrl ? MASK_CTRL : 0) | (alt ? MASK_ALT : 0);
	}


	public synchronized void beginRenderFrame() {
		escapeTapConsumedThisFrame = false;
	}

	public synchronized void consumeEscapeTapThisFrame() {
		escapeTapConsumedThisFrame = true;
		isKeyPressed(ControlKeys.ESCAPE.keycode);
	}

	/**
	 * Render-thread only. Consumes a single ESC press for non-PLAY menus/panels,
	 * catching ultra-short press+release taps completed between two keyboard polls
	 * while guaranteeing at most one consumer per render frame (1-layer priority).
	 */
	public boolean consumeMenuEscape() {
		final int code = ControlKeys.ESCAPE.keycode;
		final boolean justPressedReleased = Gdx.input != null
				&& Gdx.input.isKeyJustPressed(code)
				&& !Gdx.input.isKeyPressed(code)
				&& (!(Gdx.input instanceof PollingLwjgl3Input input) || input.isWindowInputActive());
		synchronized (this) {
			if (escapeTapConsumedThisFrame) {
				isKeyPressed(code);
				return false;
			}
			if (isKeyPressed(code)) {
				escapeTapConsumedThisFrame = true;
				return true;
			}
			if (!justPressedReleased
					|| textmode
					|| imeTextMode
					|| shortcutEditorActive
					|| suppressedTextControlKeys[code]) {
				return false;
			}
			escapeTapConsumedThisFrame = true;
			return true;
		}
	}

	/** Render-thread only. Catch control taps completed between two keyboard polls.
	 * Scoring lanes and held-at-entry controls must never be synthesized here. */
	public boolean isPlayControlTap(ControlKeys key) {
		return isFreshPlayControl(key, true);
	}

	/** Includes a fresh physical press before the next keyboard poll when releasedOnly is false. */
	public boolean isFreshPlayControl(ControlKeys key, boolean releasedOnly) {
		int code = key.keycode;
		if (Gdx.input == null || !Gdx.input.isKeyJustPressed(code)
				|| (releasedOnly && Gdx.input.isKeyPressed(code))) return false;
		if (Gdx.input instanceof PollingLwjgl3Input input && !input.isWindowInputActive()) return false;
		// Only fresh presses need the flags shared with the polling thread.
		synchronized (this) {
			if (shortcutScreen != MainStateType.PLAY || textmode || imeTextMode || shortcutEditorActive
					|| bmsPlayerInputProcessor.isOverlayInput() || suppressedTextControlKeys[code]
					|| isBoundToLaneOrControl(code)) return false;
			return !KeyboardShortcut.isDigit(code) || !heldDigitsAtEntry[code - Keys.NUM_0];
		}
	}

	public boolean getKeyState(int keycode) {
		return keystate[keycode];
	}
	
	protected void setKeyState(int keycode, boolean pressed) {
		keystate[keycode] = pressed;
	}

	public boolean isKeyPressed(int keycode) {
		if(keystate[keycode] && keytime[keycode] != Long.MIN_VALUE) {
			keytime[keycode] = Long.MIN_VALUE;
			return true;
		}
		return false;
	}

	public boolean isKeyPressed(int keycode, int heldModifiers, int... notHeldModifiers) {
		if(keystate[keycode] && keytime[keycode] != Long.MIN_VALUE) {
			int modifiers = keymodifiers[keycode];
			if ((modifiers & heldModifiers) != heldModifiers) return false;
			for (int i = 0; i < notHeldModifiers.length; i++) {
				if ((modifiers & notHeldModifiers[i]) == notHeldModifiers[i]) return false;
			}
			keytime[keycode] = Long.MIN_VALUE;
			return true;
		}
		return false;
	}

	public boolean mouseMoved(int x, int y) {
		bmsPlayerInputProcessor.mouseMoved(x, y, resolution);
		return false;
	}

	/**
	 * 旧InputProcessorのメソッド
	 * libGDX更新時に削除
	 */
	public boolean scrolled(int amount) {
		return scrolled(0, amount);
	}

	public boolean scrolled(float amountX, float amountY) {
		bmsPlayerInputProcessor.addScroll(amountX, amountY);
		return false;
	}

	public boolean touchDown(int x, int y, int point, int button) {
		bmsPlayerInputProcessor.mousePressed(x, y, button, resolution);
		return false;
	}

	public boolean touchDragged(int x, int y, int point) {
		bmsPlayerInputProcessor.mouseDragged(x, y, resolution);
		return false;
	}

	public boolean touchUp(int arg0, int arg1, int arg2, int arg3) {
		return false;
	}

	@Override
	public boolean touchCancelled(int x, int y, int pointer, int button) {
		bmsPlayerInputProcessor.setMousePressed();
		bmsPlayerInputProcessor.setMouseDragged();
		return false;
	}

	public int getLastPressedKey() {
		return lastPressedKey;
	}

	public int getLastPressedModifiers() { return lastPressedModifiers; }

	public void setLastPressedKey(int lastPressedKey) {
		this.lastPressedKey = lastPressedKey;
	}

	public MouseScratchInput getMouseScratchInput() {
		return mouseScratchInput;
	}

	public synchronized void setTextInputMode(boolean textmode) {
		setTextInputMode(textmode, false);
	}

	private boolean imeTextMode;

	/** Native IME sessions reserve function keys too; legacy editing keeps its shortcuts. */
	public synchronized void setTextInputMode(boolean textmode, boolean ime) {
		if (this.textmode != textmode) shortcuts.reset(KeyBoardInputProcesseor::physicalPressed);
		if (textmode) imeTextMode = ime;
		if (!this.textmode && textmode) {
			for (ControlKeys key : ControlKeys.VALUES) if (isEditingControl(key)) {
				keystate[key.keycode] = false;
				keytime[key.keycode] = Long.MIN_VALUE;
			}
		}
		if (this.textmode && !textmode) {
			escapeTapConsumedThisFrame = true;
			if (Gdx.input instanceof PollingLwjgl3Input input) input.suppressHeldConversionKeys();
			for (ControlKeys key : ControlKeys.VALUES) {
				if (isEditingControl(key) && Gdx.input.isKeyPressed(key.keycode)) {
					suppressedTextControlKeys[key.keycode] = true;
					keystate[key.keycode] = false;
					keytime[key.keycode] = Long.MIN_VALUE;
				}
			}
		}
		this.textmode = textmode;
		if (!textmode) imeTextMode = false;
		if (Gdx.input instanceof PollingLwjgl3Input input) input.configureKeyboardEvents(textmode ? new int[0] : keys);
	}

	public synchronized int[] getQueuedGameKeys() {
		return Gdx.input instanceof PollingLwjgl3Input ? queuedGameKeys.clone() : new int[0];
	}
	
	public boolean isReservedKey(int key) {
		return reserved.contains(key);
	}
	
	private boolean isEditingControl(ControlKeys key) {
		if (livePlay && KeyboardShortcut.isDigit(key.keycode) && isBoundToLaneOrControl(key.keycode)) return false;
		return imeTextMode || key.text || switch (key) {
			case UP, DOWN, LEFT, RIGHT, DEL, ESCAPE -> true;
			default -> false;
		};
	}

	public enum ControlKeys {
		NUM0(0, Keys.NUM_0, true),
		NUM1(1, Keys.NUM_1, true),
		NUM2(2, Keys.NUM_2, true),
		NUM3(3, Keys.NUM_3, true),
		NUM4(4, Keys.NUM_4, true),
		NUM5(5, Keys.NUM_5, true),
		NUM6(6, Keys.NUM_6, true),
		NUM7(7, Keys.NUM_7, true),
		NUM8(8, Keys.NUM_8, true),
		NUM9(9, Keys.NUM_9, true),
		
		F1(10, Keys.F1, false),
		F2(11, Keys.F2, false),
		F3(12, Keys.F3, false),
		F4(13, Keys.F4, false),
		F5(14, Keys.F5, false),
		F6(15, Keys.F6, false),
		F7(16, Keys.F7, false),
		F8(17, Keys.F8, false),
		F9(18, Keys.F9, false),
		F10(19, Keys.F10, false),
		F11(20, Keys.F11, false),
		F12(21, Keys.F12, false),
		
		UP(22, Keys.UP, false),
		DOWN(23, Keys.DOWN, false),
		LEFT(24, Keys.LEFT, false),
		RIGHT(25, Keys.RIGHT, false),
		
		ENTER(26, Keys.ENTER, true),
		DEL(27, Keys.FORWARD_DEL, false),
		ESCAPE(28, Keys.ESCAPE, false),
		;

		private static final ControlKeys[] VALUES = values();
		
		public final int id;
		
		public final int keycode;
		
		public final boolean text;
		
		private ControlKeys(int id, int keycode, boolean text) {
			this.id = id;
			this.keycode = keycode;
			this.text = text;
		}
	}

}
