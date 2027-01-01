package bms.player.beatoraja.mod;

import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.song.SongData;

/**
 * Generic, mod-agnostic directory-tree filter and pick interceptor for {@code MusicSelector}.
 * <p>
 * Allows an active mod to let players browse their real Music Select tree (difficulty tables,
 * local folders, all songs, search results) while hiding ineligible/missing charts at every folder
 * level and intercepting chart confirmation so it triggers the mod's pick callback instead of
 * launching normal play or triggering missing-chart download.
 */
public interface ModSelectFilter {

	/**
	 * Returns true if {@code bar} (a folder, table, hash folder, etc.) may appear while browsing.
	 * {@code SongBar} instances are filtered separately via {@link #acceptSong(SongData)} after the
	 * host unconditionally excludes missing/uninstalled ghost songs.
	 */
	boolean acceptBar(Bar bar);

	/**
	 * Returns true if this existing local chart is eligible to be displayed and picked.
	 */
	boolean acceptSong(SongData song);

	/**
	 * Invoked when the player confirms an eligible {@code SongBar}.
	 * Never launches normal gameplay or chart download.
	 */
	boolean onPickSong(SongData song);

	/** Invoked when the player triggers secondary modes (AUTOPLAY / PRACTICE / REPLAY) while filtering. */
	default boolean onSecondaryAction(Bar selectedBar, BMSPlayerMode mode) {
		return true;
	}

	/** Invoked when the player presses Back at the root directory while filtering is active. */
	default boolean onBackAtRoot() {
		return false;
	}

	/** Invoked when ESC is pressed during filtered browsing; return false to allow ESC menu. */
	default boolean onEscape() {
		return false;
	}

	/** Non-blank label displayed inside a folder/table that has zero matching charts. */
	default String emptyFolderLabel() {
		return "[ No eligible charts in this folder ]";
	}

	/** Optional lightweight overlay drawn on top of {@code MusicSelectSkin} during filtered browsing. */
	default void onRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
	}

	/** Invoked after the filter session exits or is revoked on mod disable. */
	default void onFilterClosed() {
	}
}
