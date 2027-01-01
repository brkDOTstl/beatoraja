package bms.player.beatoraja.mod;

import java.util.function.Consumer;

import com.badlogic.gdx.graphics.Color;

import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Restricted, stable host facade passed to external {@link BeatorajaMod} implementations.
 * Keeps host internals decoupled while enabling universal skin-native selection lists,
 * isolated play sessions, Decide/Play/Result hooks, and read-only library/IR queries.
 */
public interface ModHostContext {

	ModMenuRegistry getModMenuRegistry();

	MainStateType getCurrentStateType();

	MainState getCurrentState();

	PlayerConfig getPlayerConfig();

	SongDatabaseAccessor getSongDatabase();

	PlayDataAccessor getPlayDataAccessor();

	TableData[] getLoadedTables();

	IRStatus[] getIrStatuses();

	ModSingleSongIrGate getSingleSongIrGate();

	void closeInGameMenu();

	void requestStateChange(MainStateType target);

	void showMessage(String text, Color color, int durationMs);

	/**
	 * Enters a skin-native virtual bar session inside {@code MusicSelector}, saving the player's
	 * current {@code BarManager} directory stack, source bars, and cursor index for exact restoration.
	 * {@code bars} MUST be non-empty (provide an explicit status/return bar when empty).
	 */
	boolean enterSelectBarSession(
			String modId,
			String parentTitle,
			Bar[] bars,
			int selectedIndex,
			ModSelectBarHandler handler);

	/** Replaces the displayed bars in an active select bar session owned by {@code modId}. */
	boolean updateSelectBars(String modId, String parentTitle, Bar[] bars, int selectedIndex);

	/** Exits {@code modId}'s active select bar session and restores the player's exact pre-session bars. */
	boolean exitSelectBarSession(String modId);

	boolean isSelectBarSessionActive(String modId);

	/**
	 * Enters a generic directory-tree filter session inside {@code MusicSelector}, preserving the
	 * player's normal folders, difficulty tables, and songs while filtering every opened level via
	 * {@code filter} and intercepting song confirmation without launching play or downloads.
	 */
	default boolean enterSelectFilterSession(String modId, ModSelectFilter filter) {
		return false;
	}

	/** Re-applies the active {@link ModSelectFilter} to the currently open directory level. */
	default boolean refreshSelectFilter(String modId) {
		return false;
	}

	/** Exits {@code modId}'s active directory-tree filter session and restores normal selection. */
	default boolean exitSelectFilterSession(String modId) {
		return false;
	}

	default boolean isSelectFilterSessionActive(String modId) {
		return false;
	}

	/**
	 * Launches a single-song chart under an immutable {@link ModPlayIsolationPolicy}.
	 * When {@code showDecide} is true, transitions through the player's native {@code MusicDecideSkin};
	 * otherwise enters {@code PLAY} directly.
	 */
	boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide);

	void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy);

	void clearPlayIsolationPolicy(String ownerModId);

	void addLifecycleListener(String modId, ModLifecycleListener listener);

	void removeLifecycleListener(String modId);

	/**
	 * Queues a UI, bar-list, or state-transition callback to run safely on the host render thread.
	 * Tasks belonging to a disabled or unloaded mod are dropped automatically before execution.
	 */
	void postToRenderThread(String modId, Runnable task);

	/**
	 * Opens a generic host modal short-text input prompt without penetrating the active screen's input.
	 * Pressing {@code ESC} cancels the prompt first. Automatically cancelled on mod disable or state change.
	 */
	default boolean requestShortTextInput(
			String modId,
			String title,
			String hint,
			String initialValue,
			int maxLength,
			Consumer<String> onConfirm,
			Runnable onCancel) {
		return false;
	}

	default boolean isShortTextInputActive() {
		return false;
	}

	default void cancelShortTextInput(String modId) {
	}
}
