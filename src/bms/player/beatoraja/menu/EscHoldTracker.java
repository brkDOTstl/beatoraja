package bms.player.beatoraja.menu;

/**
 * Deterministic ESC press/hold state machine shared by live-play and non-play screens.
 *
 * <p>Semantics:
 * <ul>
 *   <li>When {@code allowLongAbort == true} (live play / pre-play):
 *     <ul>
 *       <li>Short press (&lt; {@code abortDurationMs}) emits {@link Action#SHORT_RELEASE} on release.</li>
 *       <li>Long press (&gt;= {@code abortDurationMs}) emits {@link Action#LONG_ABORT} strictly once
 *           while held and suppresses {@link Action#SHORT_RELEASE} on subsequent release.</li>
 *     </ul>
 *   </li>
 *   <li>When {@code allowLongAbort == false} (Select / Result):
 *     <ul>
 *       <li>Press edge emits {@link Action#SHORT_PRESS} once; sustained hold and release emit {@link Action#NONE}.</li>
 *     </ul>
 *   </li>
 *   <li>Focus loss, state changes, or higher-priority ESC consumption cleanly reset/suppress the
 *       in-flight hold so a held ESC never triggers a phantom open or abort.</li>
 * </ul>
 */
public final class EscHoldTracker {

	public static final long DEFAULT_ABORT_DURATION_MS = 1000L;
	public static final long MIN_ABORT_DURATION_MS = 200L;
	public static final long MAX_ABORT_DURATION_MS = 10_000L;

	public enum Action {
		NONE,
		SHORT_PRESS,
		SHORT_RELEASE,
		LONG_ABORT;

		public boolean isToggleAction() {
			return this == SHORT_PRESS || this == SHORT_RELEASE;
		}
	}

	private boolean wasDown;
	private boolean armed;
	private boolean abortFired;
	private boolean suppressUntilRelease;
	private boolean pendingFocusReleaseCheck;
	private long pressStartNanos;
	private long lastTapFrame = Long.MIN_VALUE;

	/** A press and release already completed between polls. Never charge a later frame stall to it. */
	public Action completedTap(long frame, long nowNanos, long abortDurationMs) {
		if (lastTapFrame == frame) return Action.NONE;
		lastTapFrame = frame;
		if (!wasDown) update(true, nowNanos, abortDurationMs);
		return update(false, nowNanos, abortDurationMs);
	}

	public static long normalizeAbortDurationMs(long configuredMs) {
		if (configuredMs <= 0L) {
			return DEFAULT_ABORT_DURATION_MS;
		}
		if (configuredMs < MIN_ABORT_DURATION_MS) {
			return MIN_ABORT_DURATION_MS;
		}
		if (configuredMs > MAX_ABORT_DURATION_MS) {
			return MAX_ABORT_DURATION_MS;
		}
		return configuredMs;
	}

	/**
	 * Advances the hold-capable ESC state machine (default {@code allowLongAbort = true}).
	 */
	public Action update(boolean escPressed, long nowNanos, long abortDurationMs) {
		return update(escPressed, nowNanos, true, abortDurationMs);
	}

	/**
	 * Advances the ESC state machine using an explicit monotonic timestamp in nanoseconds.
	 *
	 * @param escPressed      whether ESC is physically/currently held
	 * @param nowNanos        monotonic clock timestamp in nanoseconds
	 * @param allowLongAbort  true in play states (short-on-release + long-hold abort), false on non-play screens (instant press edge)
	 * @param abortDurationMs long-press abort threshold in milliseconds (uses {@link #DEFAULT_ABORT_DURATION_MS} if &lt;= 0)
	 * @return the single action emitted on this tick
	 */
	public Action update(boolean escPressed, long nowNanos, boolean allowLongAbort, long abortDurationMs) {
		if (pendingFocusReleaseCheck) {
			pendingFocusReleaseCheck = false;
			if (escPressed) {
				suppressUntilRelease = true;
				wasDown = true;
			} else {
				suppressUntilRelease = false;
				wasDown = false;
			}
			armed = false;
			abortFired = false;
			return Action.NONE;
		}

		if (suppressUntilRelease) {
			if (!escPressed) {
				suppressUntilRelease = false;
				wasDown = false;
				armed = false;
				abortFired = false;
			} else {
				wasDown = true;
			}
			return Action.NONE;
		}

		if (escPressed && !wasDown) {
			wasDown = true;
			if (!allowLongAbort) {
				armed = false;
				abortFired = false;
				return Action.SHORT_PRESS;
			}
			armed = true;
			abortFired = false;
			pressStartNanos = nowNanos;
			return Action.NONE;
		}

		if (escPressed && wasDown) {
			if (allowLongAbort && armed && !abortFired) {
				final long thresholdMs = abortDurationMs > 0L ? abortDurationMs : DEFAULT_ABORT_DURATION_MS;
				final long elapsedNanos = Math.max(0L, nowNanos - pressStartNanos);
				if (elapsedNanos >= thresholdMs * 1_000_000L) {
					abortFired = true;
					armed = false;
					return Action.LONG_ABORT;
				}
			}
			return Action.NONE;
		}

		if (!escPressed && wasDown) {
			wasDown = false;
			final boolean wasArmed = armed && !abortFired;
			armed = false;
			if (wasArmed && allowLongAbort) {
				final long thresholdMs = abortDurationMs > 0L ? abortDurationMs : DEFAULT_ABORT_DURATION_MS;
				final long elapsedNanos = Math.max(0L, nowNanos - pressStartNanos);
				if (elapsedNanos >= thresholdMs * 1_000_000L) {
					abortFired = false;
					return Action.LONG_ABORT;
				}
			}
			abortFired = false;
			return wasArmed ? Action.SHORT_RELEASE : Action.NONE;
		}

		return Action.NONE;
	}

	/**
	 * Marks the current physical hold as consumed by a higher-priority layer (IME/text input or modal).
	 * Releasing the key will NOT emit {@link Action#SHORT_RELEASE}.
	 */
	public void suppressCurrentHold() {
		armed = false;
		abortFired = false;
		suppressUntilRelease = true;
		wasDown = true;
	}

	/**
	 * Resets tracker state on window focus loss. If ESC is still held when focus returns,
	 * it stays suppressed until released; if released while unfocused, the next press works normally.
	 */
	public void onFocusLost() {
		armed = false;
		abortFired = false;
		wasDown = false;
		suppressUntilRelease = false;
		pendingFocusReleaseCheck = true;
	}

	/**
	 * Resets tracker state on screen/state transitions.
	 *
	 * @param escCurrentlyDown whether ESC is currently physically held at the transition boundary
	 */
	public void reset(boolean escCurrentlyDown) {
		armed = false;
		abortFired = false;
		pendingFocusReleaseCheck = false;
		wasDown = escCurrentlyDown;
		suppressUntilRelease = escCurrentlyDown;
	}

	public boolean isHoldingForAbort() {
		return armed && !abortFired && wasDown && !suppressUntilRelease && !pendingFocusReleaseCheck;
	}

	public boolean isAbortFired() {
		return abortFired;
	}

	public long getHeldDurationMs(long nowNanos) {
		if (!isHoldingForAbort()) {
			return 0L;
		}
		return Math.max(0L, nowNanos - pressStartNanos) / 1_000_000L;
	}

	/**
	 * Returns abort hold progress in {@code [0.0f, 1.0f]} for optional HUD feedback.
	 */
	public float getHoldProgress(long nowNanos, long abortDurationMs) {
		if (abortFired && wasDown) {
			return 1.0f;
		}
		if (!isHoldingForAbort()) {
			return 0.0f;
		}
		final long thresholdMs = abortDurationMs > 0L ? abortDurationMs : DEFAULT_ABORT_DURATION_MS;
		final long elapsedNanos = Math.max(0L, nowNanos - pressStartNanos);
		return Math.min(1.0f, (float) elapsedNanos / (thresholdMs * 1_000_000.0f));
	}
}
