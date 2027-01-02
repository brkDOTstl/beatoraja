package bms.player.beatoraja.play;

import static bms.player.beatoraja.skin.SkinProperty.*;

import java.util.Arrays;
import java.util.function.LongSupplier;

import com.badlogic.gdx.Gdx;

import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.menu.EscHoldTracker;
import bms.player.beatoraja.menu.PlayHotkeyAction;

/**
 * BMSPlayerの制御系の入力処理を行うクラス
 * 
 * @author exch
 */
public final class ControlInputProcessor {

	private final BMSPlayer player;
    private final int side;
    private ControlInputProcessor battle2PControls;

    private boolean startPressed(BMSPlayerInputProcessor input) {
        return player.isBattle() ? input.startPressed(side) : input.startPressed();
    }

    private boolean selectPressed(BMSPlayerInputProcessor input) {
        return player.isBattle() ? input.isSelectPressed(side) : input.isSelectPressed();
    }

    private boolean functionPressed(BMSPlayerInputProcessor input) {
        return player.isBattle() ? input.isFunctionPressed(side) : input.isFunctionPressed();
    }

	private static final ControlKeys[] DIGIT_CONTROL_KEYS = {
			ControlKeys.NUM0, ControlKeys.NUM1, ControlKeys.NUM2, ControlKeys.NUM3, ControlKeys.NUM4,
			ControlKeys.NUM5, ControlKeys.NUM6, ControlKeys.NUM7, ControlKeys.NUM8, ControlKeys.NUM9
	};

	private final int[] keybinds;
	private final int firstKey;
	private final int keyLimit;
	private boolean[] hschanged;
	private long startpressedtime;
	private boolean startpressed = false;
	private boolean selectpressed = false;
	private boolean startAndSelectPressed = false;
	private boolean functionpressed = false;
	private boolean functionAdjustedScratchDuringHold = false;
	private long lastCleanFunctionTapMs = 0L;
	private long hiddenScratchTiming = 0L;
	private long hiddenScratchStartTiming = Long.MIN_VALUE;
	private boolean cursorpressed;
	private long lanecovertiming;
	private long laneCoverStartTiming = Long.MIN_VALUE;
	private long exitpressedtime;

	private final long exitPressDuration;
	private final EscHoldTracker escHoldTracker = new EscHoldTracker();
	private boolean escAbortTriggeredPending;
	private long escAbortTriggeredNanos;
	private LongSupplier nanoClock = System::nanoTime;

	private boolean enableControl = true;
	private boolean enableCursor = true;

	private final BMSPlayerMode autoplay;

	private Runnable processStart;
	private Runnable processSelect;
	private Runnable processFunction;

	private boolean isChangeLift = true;

	private float coverChangeMarginLow = 0.001f;
	private float coverChangeMarginHigh = 0.01f;
	private long coverSpeedSwitchDuration = 500;

	private boolean hispeedAutoAdjust;
	private final boolean analogScratchHispeed;

    public ControlInputProcessor(BMSPlayer player, BMSPlayerMode autoplay) {
        this(player, autoplay, 0);
        if (player.isBattle()) battle2PControls = new ControlInputProcessor(player, autoplay, 1);
    }

    private ControlInputProcessor(BMSPlayer player, BMSPlayerMode autoplay, int side) {
        this.side = side;
		this.player = player;
		this.autoplay = autoplay;
		hschanged = new boolean[BMSPlayerInputProcessor.KEYSTATE_SIZE];
		Arrays.fill(hschanged, true);

		final PlayConfig playConfig = player.getResolvedPlayConfig(side);
		coverChangeMarginLow = playConfig.getLanecovermarginlow();
		coverChangeMarginHigh = playConfig.getLanecovermarginhigh();
		coverSpeedSwitchDuration = playConfig.getLanecoverswitchduration();
		hispeedAutoAdjust = playConfig.isEnableHispeedAutoAdjust();
		analogScratchHispeed = playConfig.isAnalogScratchHispeed();

		exitPressDuration = player.main.getPlayerConfig().getExitPressDuration();
		if (side == 0 && player.main.getInputProcessor() != null) {
			player.main.getInputProcessor().setReplaySpeedKeysActive(
					autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY || autoplay.mode == BMSPlayerMode.Mode.REPLAY);
		}

		this.keybinds = switch (this.player.getMode()) {
			case BEAT_5K, BEAT_10K -> new int[]{-1, 1, -1, 1, -1, 2, -2, -1, 1, -1, 1, -1, 2, -2};
			case POPN_5K, POPN_9K -> new int[]{-1, 1, -1, 1, -1, 1, -1, 2, -2};
			case BEAT_7K, BEAT_14K -> new int[]{-1, 1, -1, 1, -1, 1, -1, 2, -2, -1, 1, -1, 1, -1, 1, -1, 2, -2};
			case KEYBOARD_24K, KEYBOARD_24K_DOUBLE ->
					new int[]{-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1,
							-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1, -2, 2,
							-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1,
							-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1, -2, 2};
		};

        this.firstKey = player.isBattle() ? side * (keybinds.length / 2) : 0;
        this.keyLimit = player.isBattle() ? (side + 1) * (keybinds.length / 2) : keybinds.length;
		processStart = () -> {
			final LaneRenderer lanerender = player.getLanerender(side);
			final BMSPlayerInputProcessor input = player.main.getInputProcessor();
			// change hi speed by START + Keys
			for(int i = firstKey; i < keyLimit; i++) {
				final boolean keystate = input.getKeyState(i);
				switch(keybinds[i]) {
					case -1 -> {
						if(keystate && !hschanged[i]) {
							lanerender.changeHispeed(false);
						}
					}
					case 1 -> {
						if(keystate && !hschanged[i]) {
							lanerender.changeHispeed(true);
						}
					}
					case 2 -> changeCoverValue(i, true);
					case -2 -> changeCoverValue(i, false);
				}
				hschanged[i] = keystate;
			}
		};
		processSelect = () -> {
			final LaneRenderer lanerender = player.getLanerender(side);
			final BMSPlayerInputProcessor input = player.main.getInputProcessor();
			// change duration by SELECT + Keys
			for(int i = firstKey; i < keyLimit; i++) {
				final boolean keystate = input.getKeyState(i);
				switch(keybinds[i]) {
					case -1 -> {
						if(keystate && !hschanged[i]) {
							lanerender.setDuration(lanerender.getDuration() -1);
						}
					}
					case 1 -> {
						if(keystate && !hschanged[i]) {
							lanerender.setDuration(lanerender.getDuration() +1);
						}
					}
					case 2 -> changeDuration(i, true);
					case -2 -> changeDuration(i, false);
				}
				hschanged[i] = keystate;
			}
		};
		processFunction = () -> {
			for (int i = firstKey; i < keyLimit; i++) {
				if (keybinds[i] == 2) {
					changeHiddenCoverValue(i, true);
				} else if (keybinds[i] == -2) {
					changeHiddenCoverValue(i, false);
				}
			}
		};
	}

	public void setEnableControl(boolean b) {
		enableControl = b;
        if (battle2PControls != null) battle2PControls.setEnableControl(b);
	}

	public void setEnableCursor(boolean b) {
		enableCursor = b;
        if (battle2PControls != null) battle2PControls.setEnableCursor(b);
	}

	public EscHoldTracker getEscHoldTracker() {
		return escHoldTracker;
	}

	private long resolveAbortDurationMs() {
		final var pconfig = player != null && player.main != null ? player.main.getPlayerConfig() : null;
		return EscHoldTracker.normalizeAbortDurationMs(
				pconfig != null ? pconfig.getEscAbortPressDuration() : EscHoldTracker.DEFAULT_ABORT_DURATION_MS);
	}

	private long resolveShortPressMaxMs(long abortDurationMs) {
		final var pconfig = player != null && player.main != null ? player.main.getPlayerConfig() : null;
		return EscHoldTracker.normalizeShortPressDurationMs(
				pconfig != null ? pconfig.getEscShortPressDuration() : EscHoldTracker.SHORT_PRESS_MAX_MS,
				abortDurationMs);
	}

	private long resolveExitPressDurationMs() {
		final var pconfig = player != null && player.main != null ? player.main.getPlayerConfig() : null;
		return pconfig != null ? pconfig.getExitPressDuration() : exitPressDuration;
	}

	public boolean isEscAbortHolding() {
		return escHoldTracker.isHoldingForAbort();
	}

	public boolean isEscAbortRingVisible() {
		final long abortMs = resolveAbortDurationMs();
		return escHoldTracker.isAbortRingVisible(nanoClock.getAsLong(), resolveShortPressMaxMs(abortMs), abortMs);
	}

	/**
	 * Consumes the one-shot ESC long-hold abort trigger edge. Intentionally survives
	 * {@link BMSPlayer#stopPlay()}, {@link EscHoldTracker#suppressCurrentHold()}, and
	 * terminal play states so the HUD can render the same-frame full-ring red flash.
	 */
	public boolean consumeEscAbortTriggered() {
		if (!escAbortTriggeredPending) {
			return false;
		}
		escAbortTriggeredPending = false;
		return true;
	}

	/**
	 * Monotonic timestamp (nanos) of the latest ESC long-hold abort in this play session,
	 * or {@code 0L} if none occurred (START+SELECT exits never set this).
	 */
	public long getEscAbortTriggeredNanos() {
		return escAbortTriggeredNanos;
	}

	public void clearEscAbortTriggered() {
		escAbortTriggeredPending = false;
		escAbortTriggeredNanos = 0L;
	}

	public float getEscAbortHoldProgress() {
		return escHoldTracker.getHoldProgress(nanoClock.getAsLong(), resolveAbortDurationMs());
	}

	public void syncLiveControlConfig(PlayConfig playConfig) {
		if (playConfig == null) {
			return;
		}
		coverChangeMarginLow = playConfig.getLanecovermarginlow();
		coverChangeMarginHigh = playConfig.getLanecovermarginhigh();
		coverSpeedSwitchDuration = playConfig.getLanecoverswitchduration();
		hispeedAutoAdjust = playConfig.isEnableHispeedAutoAdjust();
	}

	public void onFocusLost() {
		escHoldTracker.onFocusLost();
	}

	public void resetEscHold(boolean escCurrentlyDown) {
		escHoldTracker.reset(escCurrentlyDown);
	}

	void setNanoClockForTest(LongSupplier clock) {
		this.nanoClock = clock != null ? clock : System::nanoTime;
	}

	private int heldAdjustment = -1;
	private long lastTapFrame = Long.MIN_VALUE;

	private boolean acceptsDigitInput(PlayerConfig config) {
		return enableControl && side == 0 && player.acceptsPlayHotkeys()
				&& config != null && config.getPlayHotkeys().isEnabled()
				&& (player.getSkin() == null || !player.getSkin().isTextInputActive())
				&& !player.main.getInGameMenuState().isOpen() && !player.isEscAbortHolding()
				&& !(Gdx.input instanceof PollingLwjgl3Input polling && !polling.isWindowInputActive());
	}

	private boolean reservedForSpeed(int digit) {
		return digit >= 1 && digit <= 4 && (autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY
				|| autoplay.mode == BMSPlayerMode.Mode.REPLAY);
	}

	/** Non-consuming pre-render check. Lane/control bindings and replay speed keys take priority. */
	boolean holdsPlayStart(BMSPlayerInputProcessor input) {
		var config = player.resource.getPlayerConfig();
		if (input == null || !acceptsDigitInput(config)) return false;
		var keyboard = input.getKeyBoardInputProcesseor();
		for (int digit = 0; digit < DIGIT_CONTROL_KEYS.length; digit++) {
			if (reservedForSpeed(digit)) continue;
			ControlKeys key = DIGIT_CONTROL_KEYS[digit];
			if (!input.getControlKeyState(key)
					&& (keyboard == null || !keyboard.isFreshPlayControl(key, false))) continue;
			if (!input.isActivePlayKey(key.keycode, false)
					&& config.getPlayHotkeys().getAction(digit) != PlayHotkeyAction.NONE) return true;
		}
		return false;
	}

	/** Returns whether the arrow keys are consumed by an in-play adjustment. */
	private boolean handlePlayHotkeys(BMSPlayerInputProcessor input) {
		var config = player.resource.getPlayerConfig();
		if (!acceptsDigitInput(config)) {
			if (heldAdjustment >= 0) player.main.getHotkeyMenuController().clearHint();
			heldAdjustment = -1;
			return false;
		}
		long frame = Gdx.graphics != null ? Gdx.graphics.getFrameId() : Long.MIN_VALUE;
		boolean readTaps = frame != lastTapFrame;
		lastTapFrame = frame;
		for (int digit = 0; digit < DIGIT_CONTROL_KEYS.length; digit++) {
			if (reservedForSpeed(digit)) continue;
			ControlKeys key = DIGIT_CONTROL_KEYS[digit];
			boolean down = input.getControlKeyState(key);
			if (!down && (!readTaps || !input.isPlayControlTap(key))) continue;
			if (input.isActivePlayKey(key.keycode, false) || (down && !input.isControlKeyPressed(key))) continue;
			PlayHotkeyAction action = config.getPlayHotkeys().getAction(digit);
			if (action == PlayHotkeyAction.NONE) continue;
			long now = nanoClock.getAsLong();
			if (!player.executePlayHotkey(action, now)) continue;
			if (action.isAdjustment()) {
				if (!down) {
					var tips = player.main.getHotkeyMenuController();
					tips.applyArrowInput(input, now);
					tips.endAdjustment(now);
					heldAdjustment = -1;
					return true;
				}
				heldAdjustment = digit;
			} else if (heldAdjustment < 0) {
				player.main.getHotkeyMenuController().updateHint(action, now);
			}
		}
		if (heldAdjustment < 0) return false;
		var tips = player.main.getHotkeyMenuController();
		long now = nanoClock.getAsLong();
		if (!input.getControlKeyState(DIGIT_CONTROL_KEYS[heldAdjustment]) || tips.getAdjustment() == null
				|| input.isActivePlayKey(DIGIT_CONTROL_KEYS[heldAdjustment].keycode, false)) {
			tips.endAdjustment(now);
			heldAdjustment = -1;
			return false;
		}
		tips.applyArrowInput(input, now);
		return true;
	}

	public void input() {
        if (battle2PControls != null) battle2PControls.input();
		final LaneRenderer lanerender = player.getLanerender(side);
		final BMSPlayerInputProcessor input = player.main.getInputProcessor();
		// 各種コントロール入力判定
		if (enableControl) {
			boolean wasLive = input.isLiveMenuInput();
			boolean adjusting = side == 0 && handlePlayHotkeys(input);
			if (adjusting) cursorpressed = input.getControlKeyState(ControlKeys.UP) || input.getControlKeyState(ControlKeys.DOWN);
			final boolean liveMenuOpen = adjusting || wasLive || input.isLiveMenuInput();
			if (enableCursor && side == 0 && !liveMenuOpen) {
				if (input.getControlKeyState(ControlKeys.UP)) {
					if (!cursorpressed) {
						setCoverValue(-0.01f);
						cursorpressed = true;
					}
				} else if (input.getControlKeyState(ControlKeys.DOWN)) {
					if (!cursorpressed) {
						setCoverValue(0.01f);
						cursorpressed = true;
					}
				} else {
					cursorpressed = false;
				}
			}
			// move lane cover by mouse wheel
			if (side == 0 && !liveMenuOpen && input.getScroll() != 0) {
				setCoverValue(- input.getScroll() * 0.005f);
				input.resetScroll();
			}
			if ((startPressed(input) && !selectPressed(input))
					|| (!functionPressed(input) && player.resource.getPlayerConfig().isWindowHold() && player.timer.isTimerOn(TIMER_PLAY) && !player.isNoteEnd())) {
				if ((autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) && startpressed) {
					processStart.run();
				} else if ((autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) && !startpressed) {
					Arrays.fill(hschanged, true);
				}
				// show-hide lane cover by double-press START
				if (!startpressed && startPressed(input)) {
					long stime = System.currentTimeMillis();
					if (stime < startpressedtime + 500) {
						lanerender.toggleCoverFromStart();
						startpressedtime = 0;
					} else {
						startpressedtime = stime;
					}
				}
				startpressed = true;
			} else {
				startpressed = false;
			}
			if(selectPressed(input) && !startPressed(input)){
				if ((autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) && selectpressed) {
					processSelect.run();
				} else if ((autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) && !selectpressed) {
					Arrays.fill(hschanged, true);
				}
				selectpressed = true;
			} else {
				selectpressed = false;
			}
			if ((startPressed(input) && selectPressed(input))) {
				if(!startAndSelectPressed) {
					isChangeLift = !isChangeLift;
				}
				startAndSelectPressed = true;
			} else {
				startAndSelectPressed = false;
			}
			// FUNCTION key: hold + scratch directly adjusts HIDDEN height; clean double-tap toggles HIDDEN
			if (functionPressed(input) && !startPressed(input) && !selectPressed(input)) {
				if (!functionpressed) {
					functionAdjustedScratchDuringHold = false;
					hiddenScratchStartTiming = Long.MIN_VALUE;
					for (int i = firstKey; i < keyLimit; i++) {
						if ((keybinds[i] == 2 || keybinds[i] == -2) && input.isAnalogInput(i)) {
							input.resetAnalogInput(i);
						}
					}
				} else if (autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) {
					processFunction.run();
				}
				functionpressed = true;
			} else {
				if (functionpressed) {
					final long nowMs = nanoClock.getAsLong() / 1_000_000L;
					if (functionAdjustedScratchDuringHold) {
						lastCleanFunctionTapMs = 0L;
					} else if (lastCleanFunctionTapMs > 0L && nowMs - lastCleanFunctionTapMs <= 500L) {
						lanerender.setEnableHidden(!lanerender.isEnableHidden());
						lastCleanFunctionTapMs = 0L;
					} else {
						lastCleanFunctionTapMs = nowMs;
					}
					functionAdjustedScratchDuringHold = false;
					hiddenScratchStartTiming = Long.MIN_VALUE;
				}
				functionpressed = false;
			}
		}
		long now = System.currentTimeMillis();
		if((startPressed(input) && selectPressed(input) && now - exitpressedtime > resolveExitPressDurationMs() )||
				(player.isNoteEnd() && (startPressed(input) || selectPressed(input)))){
			input.resetStartSelect();
			player.stopPlay();
		}else if(!(startPressed(input) && selectPressed(input))){
			exitpressedtime = now;
		}
		// ESC: short-press-on-release (<= escShortPressDuration) toggles unified in-game menu; long-press >= escAbortPressDuration aborts play once
		if (side == 0) {
			final boolean textActive = player.getSkin() != null && player.getSkin().isTextInputActive();
			final boolean windowInactive = Gdx.input instanceof PollingLwjgl3Input polling && !polling.isWindowInputActive();
			if (windowInactive) {
				escHoldTracker.onFocusLost();
			} else if (textActive) {
				if (input.getControlKeyState(ControlKeys.ESCAPE)) {
					escHoldTracker.suppressCurrentHold();
				}
			} else {
				final boolean escDown = input.getControlKeyState(ControlKeys.ESCAPE);
				final long abortDurationMs = resolveAbortDurationMs();
				final long shortPressMaxMs = resolveShortPressMaxMs(abortDurationMs);
				final long nowNanos = nanoClock.getAsLong();
				final EscHoldTracker.Action escAction = !escDown && Gdx.graphics != null && input.isPlayControlTap(ControlKeys.ESCAPE)
						? escHoldTracker.completedTap(Gdx.graphics.getFrameId(), nowNanos, abortDurationMs)
						: escHoldTracker.update(escDown, nowNanos, true, abortDurationMs, shortPressMaxMs);
				// Consume legacy ESC edge so no downstream handler double-triggers.
				input.isControlKeyPressed(ControlKeys.ESCAPE);
				if (escAction == EscHoldTracker.Action.LONG_ABORT) {
					if (!player.isInTerminalPlayState()) {
						escAbortTriggeredPending = true;
						escAbortTriggeredNanos = nowNanos;
					}
					player.stopPlay();
				} else if (escAction == EscHoldTracker.Action.SHORT_RELEASE) {
					player.toggleInGameMenu();
				}
			}
		}
		// play speed change (autoplay or replay only)
		if (side == 0 && (autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY || autoplay.mode == BMSPlayerMode.Mode.REPLAY)) {
			if (input.getControlKeyState(ControlKeys.NUM1)) {
				player.setPlaySpeed(25);
			} else if (input.getControlKeyState(ControlKeys.NUM2)) {
				player.setPlaySpeed(50);
			} else if (input.getControlKeyState(ControlKeys.NUM3)) {
				player.setPlaySpeed(200);
			} else if (input.getControlKeyState(ControlKeys.NUM4)) {
				player.setPlaySpeed(300);
			} else {
				player.setPlaySpeed(100);
			}
		}
	}

	/*
	 * 状況に応じてレーンカバー/リフト/HIDDENの表示量を変える
	 * レーンカバー: 「レーンカバーがオン」もしくは「リフトとHIDDENが共にオフ」
	 * リフト: 「レーンカバーがオフ」
	 * HIDDEN: 「レーンカバーがオフ」かつ「リフトがオフ」
	 * 「レーンカバーがオフ」で「リフトとHIDDENが共にオン」の時は「START+SELECT短押し」で切り替え
	 */
	private void setCoverValue(float value) {
		final LaneRenderer lanerender = player.getLanerender(side);
		if(lanerender.isEnableLanecover() || (!lanerender.isEnableLift() && !lanerender.isEnableHidden())) {
			lanerender.setLanecover(lanerender.getLanecover() + value);
		} else if(lanerender.isEnableLift() && (!lanerender.isEnableHidden() || isChangeLift)) {
			lanerender.setLiftRegion(lanerender.getLiftRegion() - value);
		} else {
			lanerender.setHiddenCover(lanerender.getHiddenCover() - value);
		}

		if (hispeedAutoAdjust && lanerender.getNowBPM() > 0) {
			lanerender.resetHispeed(lanerender.getNowBPM());
		}
	}

	private void changeCoverValue(int key, boolean up) {
		final BMSPlayerInputProcessor input = player.main.getInputProcessor();
		final LaneRenderer lanerender = player.getLanerender(side);

		// move lane cover by START + Scratch
		if(input.isAnalogInput(key)) {
			// analog
			int dTicks = input.getAnalogDiffAndReset(key, 200) * (up ? 1 : -1);
			if (dTicks != 0) {
				if (analogScratchHispeed && !hispeedAutoAdjust && !lanerender.isEnableLanecover()
						&& !lanerender.isEnableLift() && !lanerender.isEnableHidden()) {
					lanerender.addHispeed(-dTicks * 0.01f);
				} else {
					setCoverValue(dTicks*coverChangeMarginLow);
				}
			}
		} else {
			// non-analog
			if (input.getKeyState(key)) {
				long l = System.currentTimeMillis();
				if(laneCoverStartTiming == Long.MIN_VALUE) laneCoverStartTiming = l;
				if (l - lanecovertiming > 50) {
					setCoverValue((up ? 1 : -1) * (l - laneCoverStartTiming > coverSpeedSwitchDuration ? coverChangeMarginHigh : coverChangeMarginLow));
					lanecovertiming = l;
				}
			} else if(laneCoverStartTiming != Long.MIN_VALUE) {
				laneCoverStartTiming = Long.MIN_VALUE;
			}
		}
	}

	private void changeHiddenCoverValue(int key, boolean up) {
		final BMSPlayerInputProcessor input = player.main.getInputProcessor();
		final LaneRenderer lanerender = player.getLanerender(side);
		if (input.isAnalogInput(key)) {
			final int dTicks = input.getAnalogDiffAndReset(key, 200) * (up ? 1 : -1);
			if (dTicks != 0) {
				functionAdjustedScratchDuringHold = true;
				lanerender.setHiddenCover(lanerender.getHiddenCover() - dTicks * coverChangeMarginLow);
			}
		} else {
			if (input.getKeyState(key)) {
				functionAdjustedScratchDuringHold = true;
				final long nowMs = nanoClock.getAsLong() / 1_000_000L;
				if (hiddenScratchStartTiming == Long.MIN_VALUE) {
					hiddenScratchStartTiming = nowMs;
				}
				if (hiddenScratchTiming == 0L || nowMs - hiddenScratchTiming > 50L) {
					final float margin = (nowMs - hiddenScratchStartTiming > coverSpeedSwitchDuration)
							? coverChangeMarginHigh : coverChangeMarginLow;
					lanerender.setHiddenCover(lanerender.getHiddenCover() - (up ? 1 : -1) * margin);
					hiddenScratchTiming = nowMs;
				}
			} else if (hiddenScratchStartTiming != Long.MIN_VALUE) {
				hiddenScratchStartTiming = Long.MIN_VALUE;
			}
		}
	}

	private void changeDuration(int key, boolean up) {
		final LaneRenderer lanerender = player.getLanerender(side);
		final BMSPlayerInputProcessor input = player.main.getInputProcessor();

		// change duration by SELECT + Scratch
		if(input.isAnalogInput(key)) {
			// analog
			int dTicks = input.getAnalogDiffAndReset(key, 200) * (up ? 1 : -1);
			if (dTicks != 0) {
				lanerender.setDuration(lanerender.getDuration() + dTicks);
			}
		} else {
			// non-analog
			if (input.getKeyState(key)) {
				long l = System.currentTimeMillis();
				if (l - lanecovertiming > 50) {
					lanerender.setDuration(lanerender.getDuration() + (up ? 1 : -1));
					lanecovertiming = l;
				}
			}
		}
	}
}
