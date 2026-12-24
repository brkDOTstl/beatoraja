package bms.player.beatoraja.menu;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.InputProcessor;

import bms.model.Mode;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;

/**
 * Tracks unified in-game menu visibility, layer depth, pre-play hold state,
 * pre-play turntable/white/black controller navigation, ESC priority layering,
 * and the non-disruptive live-play {@link InputProcessor} filter.
 */
public final class InGameMenuState {

	public enum PrePlayNavAction {
		NONE,
		UP,
		DOWN,
		LEFT,
		RIGHT,
		CONFIRM,
		BACK
	}

	public enum EscLayerResult {
		IGNORED_TEXT_INPUT,
		CLOSED_FAVORITE_OVERLAY,
		CLOSED_SKIN_ADJUSTMENT,
		CLOSED_SELECT_CLICK_PANEL,
		POPPED_MENU_SUBLAYER,
		CLOSED_MENU,
		OPENED_MENU,
		NONE
	}

	public static final String SUBLAYER_SYSTEM_SETTINGS = "system-settings";
	public static final String SUBLAYER_RANDOM_TRAINER = "random-trainer";
	public static final int DEFAULT_REPEAT_INITIAL_MS = 300;
	public static final int DEFAULT_REPEAT_INTERVAL_MS = 60;
	public static final int DEFAULT_ANALOG_TICKS_PER_STEP = 3;

	private MenuInputMode inputMode = MenuInputMode.CLOSED;
	private final Deque<String> subLayers = new ArrayDeque<>();
	private boolean prePlayHoldActive;
	private boolean draggablePanelActive;
	private boolean textInputActive;
	private Consumer<MenuInputMode> modeChangeListener;
	private Consumer<String> subLayerPopListener;
	private BooleanSupplier backInterceptor;

	// Pre-play controller navigation state (analog accumulator + digital repeat + held-key suppression)
	private int analogScrollBuffer;
	private int analogTicksPerStep = DEFAULT_ANALOG_TICKS_PER_STEP;
	private int repeatInitialMs = DEFAULT_REPEAT_INITIAL_MS;
	private int repeatIntervalMs = DEFAULT_REPEAT_INTERVAL_MS;
	private long nextDigitalRepeatMs;
	private int lastDigitalDirection;
	private final boolean[] prevKeyState = new boolean[BMSPlayerInputProcessor.KEYSTATE_SIZE];
	private final boolean[] suppressedUntilRelease = new boolean[BMSPlayerInputProcessor.KEYSTATE_SIZE];
	private boolean prevUpKey;
	private boolean prevDownKey;
	private boolean prevLeftKey;
	private boolean prevRightKey;

	public MenuInputMode getInputMode() {
		return inputMode;
	}

	public boolean isOpen() {
		return inputMode.isOpen();
	}

	public boolean isLivePlayMenu() {
		return inputMode.isLivePlayNonDisruptive();
	}

	public boolean isModalMenu() {
		return inputMode.isModal();
	}

	public boolean isPrePlayHoldActive() {
		return prePlayHoldActive && inputMode.isOpen();
	}

	public boolean isDraggablePanelActive() {
		return draggablePanelActive && inputMode.isOpen();
	}

	public void setDraggablePanelActive(boolean active) {
		this.draggablePanelActive = active && inputMode.isOpen();
	}

	public boolean isTextInputActive() {
		return textInputActive && inputMode.isOpen();
	}

	public void setTextInputActive(boolean active) {
		this.textInputActive = active && inputMode.isOpen();
	}

	/**
	 * Total active layers inside the unified menu: 0 when closed, 1 at root, 2+ with sub-dialogs/panels.
	 */
	public int getLayerDepth() {
		return inputMode.isOpen() ? 1 + subLayers.size() : 0;
	}

	public String getTopSubLayer() {
		return subLayers.peekLast();
	}

	public void setModeChangeListener(Consumer<MenuInputMode> listener) {
		this.modeChangeListener = listener;
	}

	public void setSubLayerPopListener(Consumer<String> listener) {
		this.subLayerPopListener = listener;
	}

	public void setBackInterceptor(BooleanSupplier interceptor) {
		this.backInterceptor = interceptor;
	}

	public void configureNavigation(int repeatInitialMs, int repeatIntervalMs, int analogTicksPerStep) {
		this.repeatInitialMs = Math.max(50, repeatInitialMs);
		this.repeatIntervalMs = Math.max(16, repeatIntervalMs);
		this.analogTicksPerStep = Math.max(1, analogTicksPerStep);
	}

	/**
	 * Opens the menu in the requested mode.
	 *
	 * @param mode            {@link MenuInputMode#MODAL} or {@link MenuInputMode#LIVE_PLAY_MENU}
	 * @param prePlayHold     true when opened during {@code STATE_PRELOAD}/{@code STATE_READY} to hold play start
	 * @param draggablePanel  true when opening the live-play draggable skin/hotkey panel
	 */
	public void open(MenuInputMode mode, boolean prePlayHold, boolean draggablePanel) {
		if (mode == null || mode == MenuInputMode.CLOSED) {
			close();
			return;
		}
		final MenuInputMode previous = this.inputMode;
		this.inputMode = mode;
		this.subLayers.clear();
		this.prePlayHoldActive = prePlayHold && mode == MenuInputMode.MODAL;
		this.draggablePanelActive = draggablePanel && mode == MenuInputMode.LIVE_PLAY_MENU;
		this.textInputActive = false;
		resetNavigationTracking();
		if (previous != mode && modeChangeListener != null) {
			modeChangeListener.accept(mode);
		}
	}

	public void openModal(boolean prePlayHold) {
		open(MenuInputMode.MODAL, prePlayHold, false);
	}

	public void openLivePlayMenu(boolean draggablePanel) {
		open(MenuInputMode.LIVE_PLAY_MENU, false, draggablePanel);
	}

	public void pushSubLayer(String layerId) {
		if (!inputMode.isOpen()) {
			return;
		}
		subLayers.addLast(layerId != null ? layerId : "sublayer-" + (subLayers.size() + 1));
	}

	public boolean popSubLayer() {
		if (subLayers.isEmpty()) {
			return false;
		}
		final String popped = subLayers.removeLast();
		if ("skin-settings".equals(popped) || subLayers.isEmpty()) {
			draggablePanelActive = false;
		}
		if (subLayerPopListener != null) {
			subLayerPopListener.accept(popped);
		}
		return true;
	}

	/**
	 * Handles a single Back/ESC action inside the menu, peeling strictly 1 layer per invocation.
	 *
	 * @return {@link EscLayerResult#POPPED_MENU_SUBLAYER} if a sub-layer was closed,
	 *         {@link EscLayerResult#CLOSED_MENU} if the root menu was closed, or {@link EscLayerResult#NONE} if already closed
	 */
	public EscLayerResult handleBack() {
		if (!inputMode.isOpen()) {
			return EscLayerResult.NONE;
		}
		if (backInterceptor != null && backInterceptor.getAsBoolean()) {
			return EscLayerResult.NONE;
		}
		if (popSubLayer()) {
			return EscLayerResult.POPPED_MENU_SUBLAYER;
		}
		close();
		return EscLayerResult.CLOSED_MENU;
	}

	public void close() {
		final boolean wasOpen = this.inputMode != MenuInputMode.CLOSED;
		this.inputMode = MenuInputMode.CLOSED;
		this.subLayers.clear();
		this.prePlayHoldActive = false;
		this.draggablePanelActive = false;
		this.textInputActive = false;
		resetNavigationTracking();
		if (wasOpen && modeChangeListener != null) {
			modeChangeListener.accept(MenuInputMode.CLOSED);
		}
	}

	/**
	 * Closes any open menu cleanly on screen/state transitions and clears navigation baselines.
	 */
	public void onStateChanged() {
		close();
		Arrays.fill(suppressedUntilRelease, false);
	}

	/**
	 * Enforces strict 1-layer-per-press ESC priority:
	 * <ol>
	 *   <li>IME / Text Input ({@code anyTextInputActive})</li>
	 *   <li>Existing modals ({@code favoriteOverlay} &gt; {@code skinAdjustment} &gt; Select {@code clickPanel != 0})</li>
	 *   <li>Unified In-Game Menu (pop 1 sub-layer, or close root, or open menu)</li>
	 * </ol>
	 */
	public EscLayerResult resolveEscPress(
			boolean anyTextInputActive,
			boolean hasFavoriteOverlay,
			boolean hasSkinAdjustment,
			boolean hasSelectClickPanel,
			Runnable closeFavorite,
			Runnable closeSkinAdjustment,
			Runnable closeSelectClickPanel,
			Runnable openMenu) {
		if (anyTextInputActive || isTextInputActive()) {
			return EscLayerResult.IGNORED_TEXT_INPUT;
		}
		if (hasFavoriteOverlay) {
			if (closeFavorite != null) closeFavorite.run();
			return EscLayerResult.CLOSED_FAVORITE_OVERLAY;
		}
		if (hasSkinAdjustment) {
			if (closeSkinAdjustment != null) closeSkinAdjustment.run();
			return EscLayerResult.CLOSED_SKIN_ADJUSTMENT;
		}
		if (hasSelectClickPanel) {
			if (closeSelectClickPanel != null) closeSelectClickPanel.run();
			return EscLayerResult.CLOSED_SELECT_CLICK_PANEL;
		}
		if (isOpen()) {
			return handleBack();
		}
		if (openMenu != null) {
			openMenu.run();
			return EscLayerResult.OPENED_MENU;
		}
		return EscLayerResult.NONE;
	}

	/**
	 * Snapshots currently held controller/lane keys when opening or closing the pre-play menu so
	 * held buttons never double-trigger inside the menu or leak into {@code STATE_PLAY}/{@code STATE_PRACTICE}.
	 */
	public void captureHeldKeysAsSuppressed(BMSPlayerInputProcessor input, Mode mode) {
		if (input == null) {
			return;
		}
		final int[] roles = keyRolesForMode(mode);
		final int limit = Math.min(roles.length, BMSPlayerInputProcessor.KEYSTATE_SIZE);
		for (int i = 0; i < limit; i++) {
			final boolean held = input.getKeyState(i);
			suppressedUntilRelease[i] = held;
			prevKeyState[i] = held;
			input.resetKeyChangedTime(i);
			if (Math.abs(roles[i]) == 2 && input.isAnalogInput(i)) {
				input.resetAnalogInput(i);
			}
		}
		input.resetScroll();
		analogScrollBuffer = 0;
		nextDigitalRepeatMs = 0L;
		lastDigitalDirection = 0;
	}

	/**
	 * Returns true if the given lane key is still suppressed after closing the pre-play menu,
	 * automatically clearing suppression once the key is physically released.
	 */
	public boolean isKeySuppressedAfterPrePlayClose(BMSPlayerInputProcessor input, int keyIndex) {
		if (keyIndex < 0 || keyIndex >= suppressedUntilRelease.length || !suppressedUntilRelease[keyIndex]) {
			return false;
		}
		if (input != null && !input.getKeyState(keyIndex)) {
			suppressedUntilRelease[keyIndex] = false;
			return false;
		}
		return true;
	}

	/**
	 * Polls turntable/scratch (select or adjust), white key (confirm), black key (back), and
	 * keyboard arrows/ENTER for modal Pre-Play/Select/Result menu navigation.
	 *
	 * <p>NEVER call this while {@link #isLivePlayMenu()} is true (live-play uses mouse + conflict-filtered keys).
	 *
	 * @param input      input processor
	 * @param mode       active BMS key mode (defaults to {@link Mode#BEAT_7K} if null)
	 * @param adjustMode when true, turntable/scratch maps to {@link PrePlayNavAction#LEFT}/{@link PrePlayNavAction#RIGHT}
	 * @param nowMs      current monotonic/wall time in milliseconds for digital key repeat
	 */
	public PrePlayNavAction pollPrePlayNavigation(BMSPlayerInputProcessor input, Mode mode, boolean adjustMode, long nowMs) {
		if (input == null || !inputMode.isModal()) {
			return PrePlayNavAction.NONE;
		}
		if (isTextInputActive()) {
			resetNavigationTracking();
			return PrePlayNavAction.NONE;
		}
		final int[] roles = keyRolesForMode(mode);
		final int limit = Math.min(roles.length, BMSPlayerInputProcessor.KEYSTATE_SIZE);

		// 1. White key (confirm) & Black key (back) rising-edge detection (consuming key changed time)
		boolean confirmTriggered = false;
		boolean backTriggered = false;
		int analogDelta = 0;
		boolean digitalScratchUp = false;
		boolean digitalScratchDown = false;

		for (int i = 0; i < limit; i++) {
			final int role = roles[i];
			final boolean down = input.getKeyState(i);
			if (suppressedUntilRelease[i]) {
				if (!down) {
					suppressedUntilRelease[i] = false;
				}
				prevKeyState[i] = down;
				if (Math.abs(role) == 2 && input.isAnalogInput(i)) {
					input.resetAnalogInput(i);
				}
				continue;
			}
			final boolean risingEdge = down && !prevKeyState[i];
			prevKeyState[i] = down;

			if (role == -1 && risingEdge) {
				input.resetKeyChangedTime(i);
				confirmTriggered = true;
			} else if (role == 1 && risingEdge) {
				input.resetKeyChangedTime(i);
				backTriggered = true;
			} else if (role == 2 || role == -2) {
				final int sign = role == 2 ? 1 : -1;
				if (input.isAnalogInput(i)) {
					analogDelta += input.getAnalogDiffAndReset(i, 200) * sign;
				} else if (down) {
					if (sign > 0) digitalScratchUp = true;
					else digitalScratchDown = true;
				}
			}
		}

		// Keyboard ENTER confirm
		if (input.isControlKeyPressed(ControlKeys.ENTER)) {
			confirmTriggered = true;
		}

		if (backTriggered) {
			return PrePlayNavAction.BACK;
		}
		if (confirmTriggered) {
			return PrePlayNavAction.CONFIRM;
		}

		// 2. Analog turntable ticks
		if (analogDelta != 0) {
			analogScrollBuffer += analogDelta;
			if (Math.abs(analogScrollBuffer) >= analogTicksPerStep) {
				final int dir = analogScrollBuffer > 0 ? 1 : -1;
				analogScrollBuffer %= analogTicksPerStep;
				return directionToAction(dir, adjustMode);
			}
		}

		// 3. Keyboard arrow keys (rising edge) + digital scratch (with repeat cadence)
		final boolean upKey = input.getControlKeyState(ControlKeys.UP);
		final boolean downKey = input.getControlKeyState(ControlKeys.DOWN);
		final boolean leftKey = input.getControlKeyState(ControlKeys.LEFT);
		final boolean rightKey = input.getControlKeyState(ControlKeys.RIGHT);

		final boolean upEdge = upKey && !prevUpKey;
		final boolean downEdge = downKey && !prevDownKey;
		final boolean leftEdge = leftKey && !prevLeftKey;
		final boolean rightEdge = rightKey && !prevRightKey;
		prevUpKey = upKey;
		prevDownKey = downKey;
		prevLeftKey = leftKey;
		prevRightKey = rightKey;

		if (leftEdge) return PrePlayNavAction.LEFT;
		if (rightEdge) return PrePlayNavAction.RIGHT;
		if (upEdge) return PrePlayNavAction.UP;
		if (downEdge) return PrePlayNavAction.DOWN;

		int digitalDir = 0;
		if (digitalScratchUp && !digitalScratchDown) digitalDir = -1;
		else if (digitalScratchDown && !digitalScratchUp) digitalDir = 1;

		if (digitalDir != 0) {
			if (lastDigitalDirection != digitalDir || nextDigitalRepeatMs == 0L) {
				lastDigitalDirection = digitalDir;
				nextDigitalRepeatMs = nowMs + repeatInitialMs;
				return directionToAction(digitalDir, adjustMode);
			}
			if (nowMs >= nextDigitalRepeatMs) {
				nextDigitalRepeatMs = nowMs + repeatIntervalMs;
				return directionToAction(digitalDir, adjustMode);
			}
		} else {
			lastDigitalDirection = 0;
			nextDigitalRepeatMs = 0L;
		}

		return PrePlayNavAction.NONE;
	}

	private static PrePlayNavAction directionToAction(int dir, boolean adjustMode) {
		if (adjustMode) {
			return dir > 0 ? PrePlayNavAction.RIGHT : PrePlayNavAction.LEFT;
		}
		return dir > 0 ? PrePlayNavAction.DOWN : PrePlayNavAction.UP;
	}

	private void resetNavigationTracking() {
		analogScrollBuffer = 0;
		nextDigitalRepeatMs = 0L;
		lastDigitalDirection = 0;
		Arrays.fill(prevKeyState, false);
		prevUpKey = false;
		prevDownKey = false;
		prevLeftKey = false;
		prevRightKey = false;
	}

	/**
	 * Role table matching {@code ControlInputProcessor}:
	 * {@code -1} = white key (confirm), {@code 1} = black key (back),
	 * {@code 2}/{@code -2} = turntable/scratch up/down.
	 */
	public static int[] keyRolesForMode(Mode mode) {
		final Mode effective = mode != null ? mode : Mode.BEAT_7K;
		return switch (effective) {
			case BEAT_5K, BEAT_10K -> new int[] { -1, 1, -1, 1, -1, 2, -2, -1, 1, -1, 1, -1, 2, -2 };
			case POPN_5K, POPN_9K -> new int[] { -1, 1, -1, 1, -1, 1, -1, 2, -2 };
			case BEAT_7K, BEAT_14K -> new int[] { -1, 1, -1, 1, -1, 1, -1, 2, -2, -1, 1, -1, 1, -1, 1, -1, 2, -2 };
			case KEYBOARD_24K, KEYBOARD_24K_DOUBLE -> new int[] {
					-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1,
					-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1, -2, 2,
					-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1,
					-1, 1, -1, 1, -1, -1, 1, -1, 1, -1, 1, -1, -2, 2 };
		};
	}

	/**
	 * Non-disruptive {@link InputProcessor} wrapper for {@link MenuInputMode#LIVE_PLAY_MENU}.
	 *
	 * <p>Routes mouse events to the menu Stage while filtering keyboard events so that active
	 * gameplay lane keys, START/SELECT, active replay speed keys (1-4 in Auto/Replay), and ESC
	 * ALWAYS take priority and NEVER leak or double-trigger in the live-play menu.
	 */
	public static final class LivePlayMenuInputFilter implements InputProcessor {
		private final InputProcessor menuDelegate;
		private final BMSPlayerInputProcessor input;
		private final BooleanSupplier activeSupplier;
		private final BooleanSupplier replayOrAutoplaySupplier;
		private boolean suppressNextKeyTyped;

		public LivePlayMenuInputFilter(
				InputProcessor menuDelegate,
				BMSPlayerInputProcessor input,
				BooleanSupplier activeSupplier,
				BooleanSupplier replayOrAutoplaySupplier) {
			this.menuDelegate = Objects.requireNonNull(menuDelegate, "menuDelegate");
			this.input = Objects.requireNonNull(input, "input");
			this.activeSupplier = Objects.requireNonNull(activeSupplier, "activeSupplier");
			this.replayOrAutoplaySupplier = replayOrAutoplaySupplier != null ? replayOrAutoplaySupplier : () -> false;
		}

		private boolean isBlockedForMenu(int keycode) {
			if (keycode == Keys.ESCAPE) {
				return true;
			}
			return input.isActivePlayKey(keycode, replayOrAutoplaySupplier.getAsBoolean());
		}

		@Override
		public boolean keyDown(int keycode) {
			if (!activeSupplier.getAsBoolean()) {
				suppressNextKeyTyped = false;
				return false;
			}
			if (isBlockedForMenu(keycode)) {
				suppressNextKeyTyped = true;
				return false;
			}
			suppressNextKeyTyped = false;
			return menuDelegate.keyDown(keycode);
		}

		@Override
		public boolean keyUp(int keycode) {
			if (!activeSupplier.getAsBoolean() || isBlockedForMenu(keycode)) {
				return false;
			}
			return menuDelegate.keyUp(keycode);
		}

		@Override
		public boolean keyTyped(char character) {
			if (!activeSupplier.getAsBoolean() || suppressNextKeyTyped) {
				return false;
			}
			return menuDelegate.keyTyped(character);
		}

		@Override
		public boolean touchDown(int screenX, int screenY, int pointer, int button) {
			return activeSupplier.getAsBoolean() && menuDelegate.touchDown(screenX, screenY, pointer, button);
		}

		@Override
		public boolean touchUp(int screenX, int screenY, int pointer, int button) {
			return activeSupplier.getAsBoolean() && menuDelegate.touchUp(screenX, screenY, pointer, button);
		}

		@Override
		public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
			return activeSupplier.getAsBoolean() && menuDelegate.touchCancelled(screenX, screenY, pointer, button);
		}

		@Override
		public boolean touchDragged(int screenX, int screenY, int pointer) {
			return activeSupplier.getAsBoolean() && menuDelegate.touchDragged(screenX, screenY, pointer);
		}

		@Override
		public boolean mouseMoved(int screenX, int screenY) {
			return activeSupplier.getAsBoolean() && menuDelegate.mouseMoved(screenX, screenY);
		}

		@Override
		public boolean scrolled(float amountX, float amountY) {
			if (!activeSupplier.getAsBoolean()) {
				return false;
			}
			menuDelegate.scrolled(amountX, amountY);
			// Consume scroll while live menu is visible so mouse wheel never drifts lane cover underneath.
			return true;
		}
	}
}
