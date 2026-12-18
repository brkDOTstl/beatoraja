package bms.player.beatoraja.menu;

/**
 * Input routing mode for the unified in-game menu and live-play panels.
 *
 * <p>{@link #LIVE_PLAY_MENU} is strictly non-disruptive: it NEVER invokes
 * {@code BMSPlayerInputProcessor.setOverlayInput(true)} or {@code updateInputActivity()},
 * NEVER injects synthetic key-up events, NEVER clears {@code keystate[]}, and NEVER interrupts
 * raw keyboard, controller, MIDI polling, or {@code JudgeEventQueue}.
 */
public enum MenuInputMode {
	/** No unified menu or live-play panel is open. */
	CLOSED,

	/**
	 * Modal menu used outside live {@code STATE_PLAY} (Music Select, Pre-Play hold in
	 * {@code STATE_PRELOAD}/{@code STATE_READY}/{@code STATE_PRACTICE}, MusicResult, CourseResult).
	 * Accepts mouse, keyboard, and controller/turntable navigation without leaking to the screen behind it.
	 */
	MODAL,

	/**
	 * Non-disruptive live-play overlay mode used during {@code BMSPlayer.STATE_PLAY} for both
	 * the centered Play Menu and the draggable Skin/Hotkey Settings panel.
	 * Unlocks the mouse cursor and routes mouse plus non-conflicting keyboard events to the menu Stage
	 * while keeping all gameplay keys (including held LNs), START/SELECT, and active replay speed keys
	 * continuously live on the polling/judging pipeline.
	 */
	LIVE_PLAY_MENU;

	public boolean isOpen() {
		return this != CLOSED;
	}

	public boolean isModal() {
		return this == MODAL;
	}

	public boolean isLivePlayNonDisruptive() {
		return this == LIVE_PLAY_MENU;
	}
}
