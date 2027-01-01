package bms.player.beatoraja.mod;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;

/**
 * Generic handler interface allowing an enabled Mod to temporarily drive {@link MusicSelector}'s
 * native {@code SkinBar} / {@code BarManager} / {@code BarRenderer} with virtual entries while
 * preserving the player's currently equipped select skin (JSON, Lua, or LR2).
 */
public interface ModSelectBarHandler {

	/**
	 * Semantic bar appearance role rendered natively by {@code BarRenderer}:
	 * {@link #GROUP} maps to the skin's folder bar style (index 1);
	 * {@link #ACTION} maps to the skin's command/feature bar style (index 5).
	 */
	enum BarVisualRole {
		GROUP,
		ACTION
	}

	/** Invoked when the player confirms (Enter / Play / Folder Open / Left-Click) a bar. */
	boolean onConfirm(Bar selectedBar);

	/**
	 * Invoked when the player presses Practice / Autoplay / Replay keys on a bar.
	 * Defaults to returning {@code true} (consumed/blocked) so mod sessions never accidentally
	 * trigger normal autoplay or replay launches.
	 */
	default boolean onSecondaryAction(Bar selectedBar, BMSPlayerMode requestedMode) {
		return true;
	}

	/** Invoked when the player navigates back (Left / Folder Close / Right-Click). */
	boolean onBack();

	/** Invoked when the player presses ESC while this select bar session is active. */
	default boolean onEscape() {
		return onBack();
	}

	/** Invoked when cursor focus moves to another bar in the mod's virtual list. */
	default void onSelectionChanged(Bar selectedBar) {
	}

	/** Optional lightweight overlay drawn after the active select skin renders. */
	default void onRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
	}

	/** Invoked when the host exits or revokes the mod's select bar session. */
	default void onSessionClosed() {
	}

	/**
	 * Generic actionable bar extending {@link ContainerBar} with semantic {@link BarVisualRole}
	 * ({@code GROUP} vs {@code ACTION}) and optional fallback tint when a skin lacks distinct
	 * folder/command textures.
	 */
	final class ModActionBar extends ContainerBar {
		private static final Color DEFAULT_GROUP_FALLBACK_TINT = new Color(0.84f, 0.93f, 1.00f, 1.0f);
		private static final Color DEFAULT_ACTION_FALLBACK_TINT = new Color(1.00f, 0.90f, 0.78f, 1.0f);

		private final String actionId;
		private final String payload;
		private final BarVisualRole visualRole;
		private final Color explicitTint;

		public ModActionBar(String actionId, String title, String payload) {
			this(actionId, title, payload, BarVisualRole.ACTION, null);
		}

		public ModActionBar(String actionId, String title, String payload, BarVisualRole visualRole, Color explicitTint) {
			super(title == null ? "" : title, new Bar[0]);
			this.actionId = actionId == null ? "" : actionId;
			this.payload = payload == null ? "" : payload;
			this.visualRole = visualRole == null ? BarVisualRole.ACTION : visualRole;
			this.explicitTint = explicitTint;
		}

		public static ModActionBar group(String actionId, String title, String payload) {
			return new ModActionBar(actionId, title, payload, BarVisualRole.GROUP, null);
		}

		public static ModActionBar action(String actionId, String title, String payload) {
			return new ModActionBar(actionId, title, payload, BarVisualRole.ACTION, null);
		}

		public String getActionId() {
			return actionId;
		}

		public String getPayload() {
			return payload;
		}

		public BarVisualRole getVisualRole() {
			return visualRole;
		}

		public Color getExplicitTint() {
			return explicitTint;
		}

		public Color getFallbackTint() {
			return visualRole == BarVisualRole.GROUP ? DEFAULT_GROUP_FALLBACK_TINT : DEFAULT_ACTION_FALLBACK_TINT;
		}
	}

	/**
	 * Generic selectable chart bar extending {@link SongBar} so every existing select skin renders
	 * the chart's native title, level, BPM, lamp, and artwork directly.
	 */
	final class ModSongBar extends SongBar {
		private final String entryKey;

		public ModSongBar(String entryKey, SongData song) {
			super(song);
			this.entryKey = entryKey == null ? "" : entryKey;
		}

		public String getEntryKey() {
			return entryKey;
		}
	}
}
