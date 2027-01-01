package bms.player.beatoraja.mod;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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

	// ---- Mod API 1.1 additive default extensions (100% backward-compatible with 1.0 mods) ----

	/** Returns the host's declared Mod API version string (e.g. {@code "1.1"}). */
	default String getModApiVersion() {
		return ModApiVersion.CURRENT;
	}

	/** Returns the immutable set of capability tokens supported by this host runtime. */
	default Set<String> getHostCapabilities() {
		return ModApiVersion.HOST_CAPABILITIES;
	}

	/**
	 * Returns an immutable read-only snapshot of host version, capabilities, and filesystem paths
	 * without exposing mutable host {@code Config} objects.
	 */
	default ModHostInfo getHostInfo() {
		return null;
	}

	/** Returns {@code true} if {@code modId} is currently registered and enabled in the host runtime. */
	default boolean isModEnabled(String modId) {
		return false;
	}

	/**
	 * Returns the monotonic enable generation for {@code modId} (0 when not enabled).
	 * Mods running asynchronous background queries should capture this generation before starting work
	 * and pass it to {@link #postToRenderThread(String, long, Runnable)} so stale callbacks from before
	 * a disable -&gt; enable cycle are automatically dropped.
	 */
	default long getModEnableGeneration(String modId) {
		return 0L;
	}

	/**
	 * Generation-fenced variant of {@link #postToRenderThread(String, Runnable)}: the task is dropped
	 * automatically if {@code modId} was disabled, unloaded, or re-enabled under a newer generation.
	 */
	default void postToRenderThread(String modId, long expectedGeneration, Runnable task) {
		if (expectedGeneration > 0L && getModEnableGeneration(modId) == expectedGeneration) {
			postToRenderThread(modId, task);
		}
	}

	/**
	 * Creates or updates a non-sortable dynamic root song folder owned by {@code (modId, folderKey)}
	 * inside normal {@code MusicSelector} root browsing without stealing exclusive mod sessions.
	 * Preserves exact {@code orderedSongs} order AND duplicate entries (e.g. {@code [A, B, A]}).
	 * Passing {@code null} or an empty list removes the folder cleanly.
	 */
	default boolean putRootSongFolder(String modId, String folderKey, String title, List<SongData> orderedSongs) {
		return false;
	}

	/**
	 * Registers or replaces an arbitrary root folder {@link Bar} owned by {@code (modId, folderKey)}.
	 * Passing {@code null} for {@code bar} removes the entry cleanly.
	 */
	default boolean putRootDirectoryBar(String modId, String folderKey, Bar bar) {
		return false;
	}

	/** Removes the root folder owned by {@code (modId, folderKey)}, cleanly evicting dead stack entries. */
	default boolean removeRootDirectoryBar(String modId, String folderKey) {
		return false;
	}

	/** Removes all root folders owned by {@code modId} and returns the number removed. */
	default int clearRootDirectoryBars(String modId) {
		return 0;
	}

	/**
	 * Performs a single batched read-only lookup for {@code hashes} (SHA-256 or MD5, case-insensitive)
	 * and returns resolved {@link SongData} entries in the exact input order, preserving duplicates.
	 */
	default List<SongData> findSongsByHashes(List<String> hashes) {
		return List.of();
	}

	/** Returns the currently focused {@link Bar} in {@code MusicSelector}, or {@code null}. Render-thread read-only. */
	default Bar getSelectedBar() {
		return null;
	}

	/** Returns the currently focused {@link SongData} in {@code MusicSelector}, or {@code null}. Render-thread read-only. */
	default SongData getSelectedSong() {
		return null;
	}

	/** Returns the {@link SongData} of the active play/decide/result resource, or {@code null}. */
	default SongData getActivePlaySong() {
		return null;
	}

	/**
	 * Resolves a sandboxed per-mod data directory inside {@code mods/config/<normalized-id>},
	 * rejecting path traversal, Windows case-alias collisions, reserved device names, and symlink escapes.
	 * Returns {@code null} if {@code modId} is invalid or outside the sandbox.
	 */
	default Path getModDataDirectory(String modId) {
		return null;
	}

	/**
	 * Returns an immutable list of sanitized JAR filenames (basename only, with directory path and
	 * {@code =options} stripped) for all {@code -javaagent:...} arguments passed to the current JVM.
	 */
	default List<String> getJvmJavaAgentJarNames() {
		return ModRuntime.readJvmJavaAgentJarNames();
	}

	/**
	 * Returns {@code true} if any JVM {@code -javaagent:...} JAR filename (basename only, excluding
	 * directory paths and {@code =options}) contains {@code token} (case-insensitive).
	 */
	default boolean hasJvmJavaAgentMatching(String token) {
		return ModRuntime.hasJvmJavaAgentMatching(token);
	}

	/** Returns the set of mod IDs explicitly designated as native-preferred via {@code -Dbeatoraja.mod.native}. */
	default Set<String> getNativeOverrideModIds() {
		return ModApiVersion.parseNativeOverrideModIds(System.getProperty(ModApiVersion.NATIVE_MODS_PROPERTY));
	}
}
