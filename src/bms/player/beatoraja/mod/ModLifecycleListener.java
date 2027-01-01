package bms.player.beatoraja.mod;

import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.MusicResult;

/**
 * Generic lifecycle and rendering hook interface for enabled Mods.
 * Mods subscribe via {@link ModHostContext#addLifecycleListener(String, ModLifecycleListener)}
 * and are automatically unsubscribed when disabled or unloaded.
 */
public interface ModLifecycleListener {

	enum PlayOutcome {
		FINISHED,
		FAILED,
		ABORTED,
		NO_SCORE
	}

	record PlayTelemetrySnapshot(
			String attemptKey,
			int exScore,
			int judgedNotes,
			int totalNotes,
			int bp,
			int combo,
			String gaugeType,
			float gaugePct,
			boolean alive,
			boolean finished) {
	}

	record PlayCompletionEvent(
			ModPlayIsolationPolicy policy,
			PlayOutcome outcome,
			ScoreData score,
			int exScore,
			int bp,
			int totalNotes,
			String gaugeType,
			boolean alive,
			boolean completed) {
	}

	/** Notifies the mod after a {@code MainState} transition completes. */
	default void onStateChanged(MainStateType from, MainStateType to, MainState newState) {
	}

	/** Notifies the mod when {@code MainController.playableState} rejects a chart load and falls back. */
	default void onChartLoadFailed(String reason) {
	}

	/**
	 * Called each frame on {@link MusicDecide}. Return {@code true} to hold the Decide screen open
	 * (suppressing automatic fadeout) until the mod is ready to proceed.
	 */
	default boolean holdDecideScreen(MusicDecide decide, long elapsedMs) {
		return false;
	}

	/**
	 * Intercepts Decide screen confirm/cancel input. Return {@code true} when consumed by the mod.
	 */
	default boolean onDecideInput(MusicDecide decide, boolean confirmPressed, boolean cancelPressed) {
		return false;
	}

	/** Optional lightweight overlay drawn after {@link MusicDecide}'s active skin renders. */
	default void onDecideRenderOverlay(MusicDecide decide, SpriteBatch batch, float width, float height) {
	}

	/** Read-only live gameplay telemetry callback during {@link BMSPlayer}. */
	default void onPlayTelemetry(BMSPlayer player, PlayTelemetrySnapshot snapshot) {
	}

	/** Optional lightweight overlay drawn after {@link BMSPlayer}'s active {@link PlaySkin} renders. */
	default void onPlayRenderOverlay(
			BMSPlayer player,
			PlaySkin skin,
			PlaySkinLayoutMetrics layout,
			SpriteBatch batch,
			float width,
			float height) {
	}

	/**
	 * Fires on every {@link BMSPlayer} exit path (finished, failed, aborted, or no-score)
	 * BEFORE stock {@code MusicResult} or {@code MUSICSELECT} transition occurs.
	 * Return {@code true} if the mod handled the state transition itself.
	 */
	default boolean onPlayCompleted(BMSPlayer player, PlayCompletionEvent event) {
		return false;
	}

	/**
	 * Called each frame on {@link MusicResult}. Return {@code true} to hold the Result screen open
	 * (suppressing skin scene-time auto-fadeout and normal quick-retry) until the mod finishes waiting
	 * or is disabled.
	 */
	default boolean holdResultScreen(MusicResult result, long elapsedMs) {
		return false;
	}

	/** Optional lightweight overlay drawn after {@link MusicResult}'s active result skin renders. */
	default void onResultRenderOverlay(MusicResult result, SpriteBatch batch, float width, float height) {
	}

	/**
	 * Intercepts Result screen confirm/cancel input. Return {@code true} when consumed by the mod.
	 */
	default boolean onResultInput(MusicResult result, boolean confirmPressed, boolean cancelPressed) {
		return false;
	}

	/** Periodic non-blocking host tick invoked once per frame while enabled. */
	default void onHostTick() {
	}
}
