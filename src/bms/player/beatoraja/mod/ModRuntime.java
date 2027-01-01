package bms.player.beatoraja.mod;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;

import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Host-owned Mod Runtime surviving {@code MainController.changeState()} transitions.
 * <p>
 * Completely agnostic of any specific mod (contains zero feature-specific types or defaults).
 * When no mod is installed or enabled, every host dispatch is a fast no-op.
 */
public final class ModRuntime implements AutoCloseable {

	public static final String MOD_ENABLED_KEY = "__host_mod_enabled";
	private static final String ROOT_FOLDER_KEY_PREFIX = "__mod_root__:";
	private static final int MAX_SETTLED_RESULT_IDS = 64;
	private static final Set<String> WINDOWS_RESERVED_DEVICE_NAMES = Set.of(
			"con", "prn", "aux", "nul", "clock$",
			"com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
			"lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");
	private static final Logger LOG = Logger.getLogger(ModRuntime.class.getName());

	private static final class ManagedMod {
		final String id;
		final BeatorajaMod instance;
		final Path sourceJar;
		volatile boolean enabled;
		long enableGeneration;
		boolean disposed;
		volatile boolean unloaded;
		String conflictReason;

		ManagedMod(String id, BeatorajaMod instance, Path sourceJar) {
			this.id = id;
			this.instance = instance;
			this.sourceJar = sourceJar;
		}
	}

	private static final class BoundListener {
		final String modId;
		final ManagedMod owner;
		final ModLifecycleListener listener;
		volatile boolean active = true;

		BoundListener(String modId, ManagedMod owner, ModLifecycleListener listener) {
			this.modId = modId;
			this.owner = owner;
			this.listener = listener;
		}

		boolean isDispatchable() {
			return active && owner != null && owner.enabled && !owner.unloaded;
		}
	}

	private record QueuedRenderTask(String modId, long expectedGeneration, Runnable task) {
	}

	private record RootFolderKey(String modId, String folderKey) {
		String toBarManagerKey() {
			return ROOT_FOLDER_KEY_PREFIX + modId + ":" + folderKey;
		}
	}

	private record SavedPropertyValue(boolean existed, String previousValue) {
	}

	private final Object lock = new Object();
	private final Map<String, ManagedMod> mods = new LinkedHashMap<>();
	private final List<ModJarLoader.LoadedJar> loadedJars = new ArrayList<>();
	private final List<BoundListener> listeners = new CopyOnWriteArrayList<>();
	private final ConcurrentLinkedQueue<QueuedRenderTask> renderQueue = new ConcurrentLinkedQueue<>();
	private final ModSingleSongIrGate singleSongIrGate = new ModSingleSongIrGate();
	private final ModTextPromptOverlay textPromptOverlay = new ModTextPromptOverlay();
	private final Map<RootFolderKey, Bar> ownedRootFolders = new LinkedHashMap<>();
	private final Set<Bar> pendingUpdatedRootFolders = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Set<Bar> pendingEvictedRootFolders = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Map<String, SavedPropertyValue> ownedActiveProperties = new LinkedHashMap<>();
	private final LinkedHashMap<Long, Boolean> settledResultPlayIds = new LinkedHashMap<>(MAX_SETTLED_RESULT_IDS, 0.75f, false) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
			return size() > MAX_SETTLED_RESULT_IDS;
		}
	};

	private volatile ModHostContext hostContext;
	private volatile ModMenuRegistry boundRegistry;
	private volatile MusicSelector boundSelector;
	private volatile boolean hasEnabledMods;
	private volatile boolean pendingRootFolderRefresh;
	private volatile Supplier<List<String>> jvmInputArgsProvider = ModRuntime::defaultJvmInputArgs;

	private final AtomicReference<ModPlayIsolationPolicy> activePlayPolicy = new AtomicReference<>(ModPlayIsolationPolicy.NONE);
	private volatile String selectSessionModId = "";
	private volatile ModSelectBarHandler selectSessionHandler;
	private volatile String selectFilterModId = "";
	private volatile ModSelectFilter selectFilter;
	private volatile BarManager.SavedBarContext savedBarContext;

	public void attachHost(ModHostContext hostContext) {
		this.hostContext = Objects.requireNonNull(hostContext, "hostContext");
		this.boundRegistry = hostContext.getModMenuRegistry();
		syncAllMenuEntries();
	}

	public void attachSelector(MusicSelector selector) {
		this.boundSelector = selector;
	}

	void setJvmInputArgsProviderForTest(Supplier<List<String>> provider) {
		this.jvmInputArgsProvider = provider != null ? provider : ModRuntime::defaultJvmInputArgs;
	}

	private static List<String> defaultJvmInputArgs() {
		try {
			final List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
			return args != null ? args : List.of();
		} catch (Throwable ignored) {
			return List.of();
		}
	}

	public static List<String> readJvmJavaAgentJarNames() {
		return extractJavaAgentJarNames(defaultJvmInputArgs());
	}

	public static boolean hasJvmJavaAgentMatching(String token) {
		return findMatchingJavaAgentJarName(readJvmJavaAgentJarNames(), token) != null;
	}

	public static boolean isActivePropertySet(String modId) {
		final String key = ModApiVersion.activeModPropertyKey(modId);
		return !key.isEmpty() && "true".equalsIgnoreCase(System.getProperty(key));
	}

	/**
	 * Extracts sanitized JAR filenames (basename only, stripping directory paths and {@code =options})
	 * from JVM {@code -javaagent:...} arguments so directory names or secret agent options never cause
	 * false matches or leak into diagnostics.
	 */
	public static String extractJavaAgentJarName(String arg) {
		if (arg == null) {
			return null;
		}
		final String trimmed = arg.trim();
		final String prefix = "-javaagent:";
		if (trimmed.length() <= prefix.length()
				|| !trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
			return null;
		}
		String spec = trimmed.substring(prefix.length());
		final int eq = spec.indexOf('=');
		if (eq >= 0) {
			spec = spec.substring(0, eq);
		}
		spec = spec.trim();
		if (spec.length() >= 2
				&& ((spec.startsWith("\"") && spec.endsWith("\""))
						|| (spec.startsWith("'") && spec.endsWith("'")))) {
			spec = spec.substring(1, spec.length() - 1).trim();
		}
		final int slash = Math.max(spec.lastIndexOf('/'), spec.lastIndexOf('\\'));
		final String basename = slash >= 0 ? spec.substring(slash + 1).trim() : spec;
		return basename.isEmpty() ? null : basename;
	}

	private static List<String> extractJavaAgentJarNames(List<String> inputArgs) {
		if (inputArgs == null || inputArgs.isEmpty()) {
			return List.of();
		}
		final List<String> names = new ArrayList<>();
		for (String arg : inputArgs) {
			final String jarName = extractJavaAgentJarName(arg);
			if (jarName != null) {
				names.add(jarName);
			}
		}
		return List.copyOf(names);
	}

	private static String findMatchingJavaAgentJarName(List<String> jarNames, String token) {
		if (jarNames == null || jarNames.isEmpty() || token == null || token.isBlank()) {
			return null;
		}
		final String lowerToken = token.trim().toLowerCase(Locale.ROOT);
		for (String jarName : jarNames) {
			if (jarName != null && jarName.toLowerCase(Locale.ROOT).contains(lowerToken)) {
				return jarName;
			}
		}
		return null;
	}

	public List<String> getConfiguredJvmJavaAgentJarNames() {
		return extractJavaAgentJarNames(jvmInputArgsProvider.get());
	}

	public boolean hasConfiguredJvmJavaAgentMatching(String token) {
		return findMatchingJavaAgentJarName(getConfiguredJvmJavaAgentJarNames(), token) != null;
	}

	public ModSingleSongIrGate getSingleSongIrGate() {
		return singleSongIrGate;
	}

	public boolean hasEnabledMods() {
		return hasEnabledMods;
	}

	/**
	 * Discovers and loads all valid {@code *.jar} mods from {@code modsDir}.
	 * Safe to call when {@code modsDir} does not exist (returns 0).
	 */
	public int loadFromDirectory(Path modsDir) {
		final List<ModJarLoader.LoadedJar> jars = ModJarLoader.discoverAndLoad(modsDir);
		int registered = 0;
		for (ModJarLoader.LoadedJar jar : jars) {
			synchronized (lock) {
				loadedJars.add(jar);
			}
			if (jar.failed()) {
				registerBrokenJarError(jar);
				continue;
			}
			for (BeatorajaMod mod : jar.mods()) {
				if (registerMod(mod, jar.jarPath())) {
					registered++;
				}
			}
		}
		return registered;
	}

	/**
	 * Registers a {@link BeatorajaMod} instance (used by JAR loader and in-process tests).
	 * Duplicate mod IDs are rejected fail-closed without shadowing an already loaded mod.
	 */
	public boolean registerMod(BeatorajaMod mod, Path sourceJar) {
		if (mod == null || mod.id() == null || mod.id().isBlank()) {
			return false;
		}
		final String id = mod.id().trim();
		final ManagedMod managed = new ManagedMod(id, mod, sourceJar);
		synchronized (lock) {
			for (String existingId : mods.keySet()) {
				if (existingId.equalsIgnoreCase(id)) {
					LOG.warning("Duplicate mod id ignored (case-insensitive match): " + id);
					return false;
				}
			}
			mods.put(id, managed);
		}
		try {
			if (hostContext != null) {
				mod.onLoad(hostContext);
			}
		} catch (Throwable t) {
			LOG.warning("Mod onLoad failed for " + id + ": " + t);
			synchronized (lock) {
				managed.unloaded = true;
				mods.remove(id, managed);
				recomputeEnabledFlagLocked();
			}
			revokeModResourcesForOwner(managed);
			registerModError(mod, "onLoad failed: " + t.getMessage());
			return false;
		}
		if (mod.enabledByDefault()) {
			enableMod(id);
		} else {
			syncMenuEntry(id);
		}
		return true;
	}

	public boolean enableMod(String id) {
		final ManagedMod target;
		synchronized (lock) {
			target = mods.get(id);
			if (target == null || target.unloaded) {
				return false;
			}
			if (target.enabled) {
				return true;
			}
		}
		final String conflict = findConflictingJavaAgent(target.instance);
		if (conflict != null) {
			LOG.warning("Blocked native mod enable due to javaagent conflict (" + id + "): " + conflict);
			synchronized (lock) {
				target.conflictReason = conflict;
			}
			registerModError(target.instance, conflict);
			return false;
		}
		synchronized (lock) {
			if (target.unloaded) {
				return false;
			}
			if (target.enabled) {
				return true;
			}
			target.conflictReason = null;
			target.enableGeneration++;
			target.enabled = true;
			recomputeEnabledFlagLocked();
		}
		acquireActiveProperty(id);
		try {
			if (hostContext != null) {
				target.instance.onEnable(hostContext);
			}
		} catch (Throwable t) {
			LOG.warning("Mod onEnable failed for " + id + ": " + t);
			disableMod(id);
			registerModError(target.instance, "onEnable failed: " + t.getMessage());
			return false;
		}
		syncMenuEntry(id);
		return true;
	}

	public boolean disableMod(String id) {
		final ManagedMod target;
		synchronized (lock) {
			target = mods.get(id);
			if (target == null || !target.enabled) {
				return false;
			}
			target.enabled = false;
			recomputeEnabledFlagLocked();
		}
		releaseActiveProperty(id);
		try {
			target.instance.onDisable();
		} catch (Throwable t) {
			LOG.warning("Mod onDisable error for " + id + ": " + t);
		}
		// Automatically revoke every host hook owned by the disabled mod so zero residual state lingers.
		revokeModResourcesForOwner(target);
		syncMenuEntry(id);
		return true;
	}

	public boolean isModEnabled(String id) {
		synchronized (lock) {
			final ManagedMod m = mods.get(id);
			return m != null && m.enabled;
		}
	}

	public long getModEnableGeneration(String id) {
		if (id == null || id.isBlank()) {
			return 0L;
		}
		synchronized (lock) {
			final ManagedMod m = mods.get(id);
			return m != null && m.enabled ? m.enableGeneration : 0L;
		}
	}

	public List<String> getLoadedModIds() {
		synchronized (lock) {
			return List.copyOf(mods.keySet());
		}
	}

	public boolean unloadMod(String id) {
		return unloadModInternal(id, false);
	}

	private boolean unloadModInternal(String id, boolean hostDisposing) {
		disableMod(id);
		final ManagedMod removed;
		final boolean invokeDispose;
		final boolean invokeUnload;
		synchronized (lock) {
			removed = mods.remove(id);
			recomputeEnabledFlagLocked();
			if (removed == null) {
				return false;
			}
			invokeDispose = hostDisposing && !removed.disposed;
			if (invokeDispose) {
				removed.disposed = true;
			}
			invokeUnload = !removed.unloaded;
			if (invokeUnload) {
				removed.unloaded = true;
			}
		}
		if (invokeDispose) {
			try {
				removed.instance.onDispose();
			} catch (Throwable t) {
				LOG.warning("Mod onDispose error for " + id + ": " + t);
			}
		}
		if (invokeUnload) {
			try {
				removed.instance.onUnload();
			} catch (Throwable t) {
				LOG.warning("Mod onUnload error for " + id + ": " + t);
			}
		}
		// Always revoke resources owned by this exact ManagedMod (even if never enabled or conflict-blocked),
		// without affecting any later re-registration using the same mod ID.
		revokeModResourcesForOwner(removed);
		if (boundRegistry != null) {
			synchronized (lock) {
				if (!mods.containsKey(id)) {
					boundRegistry.unregister(id);
				}
			}
		}
		return true;
	}

	@Override
	public void close() {
		textPromptOverlay.close();
		final List<String> ids = getLoadedModIds();
		for (String id : ids) {
			unloadModInternal(id, true);
		}
		releaseAllActiveProperties();
		final List<ModJarLoader.LoadedJar> jars;
		synchronized (lock) {
			jars = new ArrayList<>(loadedJars);
			loadedJars.clear();
		}
		for (ModJarLoader.LoadedJar jar : jars) {
			jar.close();
		}
	}

	private String findConflictingJavaAgent(BeatorajaMod mod) {
		if (mod == null) {
			return null;
		}
		final List<String> tokens;
		try {
			tokens = mod.conflictingJavaAgentTokens();
		} catch (Throwable t) {
			return null;
		}
		if (tokens == null || tokens.isEmpty()) {
			return null;
		}
		final Set<String> nativeOverrides = ModApiVersion.parseNativeOverrideModIds(
				System.getProperty(ModApiVersion.NATIVE_MODS_PROPERTY));
		final String id = mod.id() != null ? mod.id().trim() : "";
		if (!id.isEmpty() && nativeOverrides.contains(id)) {
			return null;
		}
		final List<String> agentJarNames = getConfiguredJvmJavaAgentJarNames();
		for (String token : tokens) {
			final String matched = findMatchingJavaAgentJarName(agentJarNames, token);
			if (matched != null) {
				return "Dual-load conflict: matching -javaagent JAR is already active (" + matched
						+ "); remove -javaagent or pass -D" + ModApiVersion.NATIVE_MODS_PROPERTY + "=" + id;
			}
		}
		return null;
	}

	private void acquireActiveProperty(String modId) {
		final String key = ModApiVersion.activeModPropertyKey(modId);
		if (key.isEmpty()) {
			return;
		}
		synchronized (lock) {
			if (!ownedActiveProperties.containsKey(key)) {
				final String prev = System.getProperty(key);
				ownedActiveProperties.put(key, new SavedPropertyValue(prev != null, prev));
			}
			System.setProperty(key, "true");
		}
	}

	private void releaseActiveProperty(String modId) {
		final String key = ModApiVersion.activeModPropertyKey(modId);
		if (key.isEmpty()) {
			return;
		}
		synchronized (lock) {
			final SavedPropertyValue saved = ownedActiveProperties.remove(key);
			if (saved != null) {
				if (saved.existed() && saved.previousValue() != null) {
					System.setProperty(key, saved.previousValue());
				} else {
					System.clearProperty(key);
				}
			}
		}
	}

	private void releaseAllActiveProperties() {
		synchronized (lock) {
			for (Map.Entry<String, SavedPropertyValue> e : ownedActiveProperties.entrySet()) {
				final SavedPropertyValue saved = e.getValue();
				if (saved != null && saved.existed() && saved.previousValue() != null) {
					System.setProperty(e.getKey(), saved.previousValue());
				} else {
					System.clearProperty(e.getKey());
				}
			}
			ownedActiveProperties.clear();
		}
	}

	// ---- Lifecycle listeners & play isolation policy ----

	public void addLifecycleListener(String modId, ModLifecycleListener listener) {
		if (modId == null || modId.isBlank() || listener == null) {
			return;
		}
		final String trimmed = modId.trim();
		final ManagedMod owner;
		synchronized (lock) {
			owner = mods.get(trimmed);
			if (owner == null || owner.unloaded) {
				return;
			}
			deactivateListenersForOwnerLocked(owner);
			listeners.add(new BoundListener(owner.id, owner, listener));
		}
	}

	public void removeLifecycleListener(String modId) {
		if (modId == null || modId.isBlank()) {
			return;
		}
		final String trimmed = modId.trim();
		synchronized (lock) {
			final ManagedMod owner = mods.get(trimmed);
			if (owner != null) {
				deactivateListenersForOwnerLocked(owner);
			} else {
				for (BoundListener b : listeners) {
					if (trimmed.equals(b.modId)) {
						b.active = false;
					}
				}
				listeners.removeIf(b -> !b.active);
			}
		}
	}

	private void deactivateListenersForOwnerLocked(ManagedMod owner) {
		if (owner == null) {
			return;
		}
		for (BoundListener b : listeners) {
			if (b.owner == owner) {
				b.active = false;
			}
		}
		listeners.removeIf(b -> !b.active || b.owner == owner);
	}

	public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) {
		activePlayPolicy.set(policy == null ? ModPlayIsolationPolicy.NONE : policy);
	}

	public void clearPlayIsolationPolicy(String ownerModId) {
		if (ownerModId == null || ownerModId.isBlank()) {
			activePlayPolicy.set(ModPlayIsolationPolicy.NONE);
			return;
		}
		activePlayPolicy.updateAndGet(cur ->
				cur != null && ownerModId.equals(cur.ownerModId()) ? ModPlayIsolationPolicy.NONE : cur);
	}

	public ModPlayIsolationPolicy getActivePlayIsolationPolicy() {
		final ModPlayIsolationPolicy p = activePlayPolicy.get();
		return p != null ? p : ModPlayIsolationPolicy.NONE;
	}

	public boolean isConfigWritebackIsolated() {
		return getActivePlayIsolationPolicy().isolatesConfigWriteback();
	}

	// ---- Generic skin-native MusicSelector / BarManager session bridge ----

	public boolean enterSelectBarSession(
			String modId,
			MusicSelector selector,
			String parentTitle,
			Bar[] bars,
			int selectedIndex,
			ModSelectBarHandler handler) {
		if (modId == null || modId.isBlank() || selector == null || handler == null) {
			return false;
		}
		final BarManager bm = selector.getBarManager();
		if (bm == null) {
			return false;
		}
		final Bar[] safeBars = ensureNonEmptyBars(bars);
		final int clamped = Math.max(0, Math.min(selectedIndex, safeBars.length - 1));
		synchronized (lock) {
			if ((!selectSessionModId.isEmpty() && !selectSessionModId.equals(modId))
					|| (!selectFilterModId.isEmpty() && !selectFilterModId.equals(modId))) {
				return false;
			}
			if (savedBarContext == null) {
				savedBarContext = bm.captureBarContext();
			}
			selectFilterModId = "";
			selectFilter = null;
			bm.setModSelectFilter(null);
			selectSessionModId = modId;
			selectSessionHandler = handler;
		}
		bm.setBars(new ContainerBar(parentTitle == null ? modId : parentTitle, safeBars), safeBars, clamped);
		return true;
	}

	public boolean updateSelectBars(
			String modId,
			MusicSelector selector,
			String parentTitle,
			Bar[] bars,
			int selectedIndex) {
		if (modId == null || selector == null) {
			return false;
		}
		synchronized (lock) {
			if (!modId.equals(selectSessionModId)) {
				return false;
			}
		}
		final BarManager bm = selector.getBarManager();
		if (bm == null) {
			return false;
		}
		final Bar[] safeBars = ensureNonEmptyBars(bars);
		final int clamped = Math.max(0, Math.min(selectedIndex, safeBars.length - 1));
		bm.setBars(new ContainerBar(parentTitle == null ? modId : parentTitle, safeBars), safeBars, clamped);
		return true;
	}

	public boolean exitSelectBarSession(String modId, MusicSelector selector) {
		final ModSelectBarHandler previousHandler;
		final ModSelectFilter previousFilter;
		final BarManager.SavedBarContext toRestore;
		synchronized (lock) {
			if (selectSessionModId.isEmpty() && selectFilterModId.isEmpty()) {
				return false;
			}
			if (modId != null && !modId.isBlank()
					&& !modId.equals(selectSessionModId) && !modId.equals(selectFilterModId)) {
				return false;
			}
			previousHandler = selectSessionHandler;
			previousFilter = selectFilter;
			toRestore = savedBarContext;
			selectSessionModId = "";
			selectSessionHandler = null;
			selectFilterModId = "";
			selectFilter = null;
			savedBarContext = null;
		}
		if (selector != null && selector.getBarManager() != null) {
			selector.getBarManager().setModSelectFilter(null);
			if (toRestore != null) {
				selector.getBarManager().restoreBarContext(toRestore);
			}
			flushPendingRootFolderChanges(selector, true);
		}
		if (previousFilter != null) {
			try {
				previousFilter.onFilterClosed();
			} catch (Throwable ignored) {
			}
		}
		if (previousHandler != null) {
			try {
				previousHandler.onSessionClosed();
			} catch (Throwable ignored) {
			}
		}
		return true;
	}

	/**
	 * Switches {@code MusicSelector} into filtered browsing of the player's normal directory tree
	 * (tables, local folders, all songs). If {@code modId} was previously showing virtual bars
	 * (e.g. a Hub/Lobby), restores the saved directory tree first while keeping {@code savedBarContext}
	 * intact for final exit restoration.
	 */
	public boolean enterSelectFilterSession(String modId, MusicSelector selector, ModSelectFilter filter) {
		if (modId == null || modId.isBlank() || selector == null || filter == null) {
			return false;
		}
		final BarManager bm = selector.getBarManager();
		if (bm == null) {
			return false;
		}
		final BarManager.SavedBarContext restoreTree;
		synchronized (lock) {
			if ((!selectSessionModId.isEmpty() && !selectSessionModId.equals(modId))
					|| (!selectFilterModId.isEmpty() && !selectFilterModId.equals(modId))) {
				return false;
			}
			if (savedBarContext == null) {
				savedBarContext = bm.captureBarContext();
				restoreTree = null;
			} else if (!selectSessionModId.isEmpty()) {
				restoreTree = savedBarContext;
			} else {
				restoreTree = null;
			}
			selectSessionModId = "";
			selectSessionHandler = null;
			selectFilterModId = modId;
			selectFilter = filter;
		}
		if (restoreTree != null) {
			bm.restoreBarContext(restoreTree);
		}
		bm.setModSelectFilter(filter);
		bm.updateBar();
		return true;
	}

	public boolean refreshSelectFilter(String modId, MusicSelector selector) {
		if (modId == null || selector == null || selector.getBarManager() == null) {
			return false;
		}
		synchronized (lock) {
			if (!modId.equals(selectFilterModId) || selectFilter == null) {
				return false;
			}
		}
		selector.getBarManager().updateBar();
		return true;
	}

	public boolean exitSelectFilterSession(String modId, MusicSelector selector) {
		return exitSelectBarSession(modId, selector);
	}

	public boolean isSelectFilterSessionActive() {
		return !selectFilterModId.isEmpty() && selectFilter != null;
	}

	public boolean isSelectFilterSessionActive(String modId) {
		return modId != null && modId.equals(selectFilterModId) && selectFilter != null;
	}

	public ModSelectFilter getActiveSelectFilter() {
		return selectFilter;
	}

	public boolean isSelectBarSessionActive() {
		return !selectSessionModId.isEmpty() && selectSessionHandler != null;
	}

	public boolean isSelectBarSessionActive(String modId) {
		return modId != null && modId.equals(selectSessionModId) && selectSessionHandler != null;
	}

	public boolean dispatchSelectConfirm(Bar selectedBar) {
		final ModSelectBarHandler h = selectSessionHandler;
		if (h == null) {
			return false;
		}
		try {
			return h.onConfirm(selectedBar);
		} catch (Throwable t) {
			LOG.warning("Mod select confirm error: " + t);
			return true;
		}
	}

	public boolean dispatchSelectSecondary(Bar selectedBar, BMSPlayerMode mode) {
		final ModSelectBarHandler h = selectSessionHandler;
		if (h == null) {
			return false;
		}
		try {
			return h.onSecondaryAction(selectedBar, mode);
		} catch (Throwable t) {
			LOG.warning("Mod select secondary error: " + t);
			return true;
		}
	}

	public boolean dispatchSelectBack() {
		final ModSelectBarHandler h = selectSessionHandler;
		if (h == null) {
			return false;
		}
		try {
			return h.onBack();
		} catch (Throwable t) {
			LOG.warning("Mod select back error: " + t);
			return true;
		}
	}

	public boolean dispatchSelectEscape() {
		final ModSelectBarHandler h = selectSessionHandler;
		if (h != null) {
			try {
				return h.onEscape();
			} catch (Throwable t) {
				LOG.warning("Mod select escape error: " + t);
				return true;
			}
		}
		final ModSelectFilter f = selectFilter;
		if (f != null) {
			try {
				return f.onEscape();
			} catch (Throwable t) {
				LOG.warning("Mod select filter escape error: " + t);
				return true;
			}
		}
		return false;
	}

	public void dispatchSelectSelectionChanged(Bar selectedBar) {
		final ModSelectBarHandler h = selectSessionHandler;
		if (h == null) {
			return;
		}
		try {
			h.onSelectionChanged(selectedBar);
		} catch (Throwable ignored) {
		}
	}

	public void dispatchSelectRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
		if (batch == null) {
			return;
		}
		final ModSelectBarHandler h = selectSessionHandler;
		if (h != null) {
			try {
				h.onRenderOverlay(selector, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod select overlay error: " + t);
			}
			return;
		}
		final ModSelectFilter f = selectFilter;
		if (f != null) {
			try {
				f.onRenderOverlay(selector, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod select filter overlay error: " + t);
			}
		}
	}

	// ---- Generic modal short-text input prompt ----

	public void setTextPromptVisibilityListener(Runnable listener) {
		textPromptOverlay.setVisibilityListener(listener);
	}

	public boolean requestShortTextInput(
			String modId,
			String title,
			String hint,
			String initialValue,
			int maxLength,
			Consumer<String> onConfirm,
			Runnable onCancel) {
		if (modId == null || modId.isBlank() || !isModEnabled(modId)) {
			return false;
		}
		return textPromptOverlay.open(modId, title, hint, initialValue, maxLength, onConfirm, onCancel);
	}

	public boolean isShortTextInputActive() {
		return textPromptOverlay.isActive();
	}

	public boolean cancelShortTextInput(String modIdOrNull) {
		return textPromptOverlay.cancel(modIdOrNull);
	}

	public InputProcessor getShortTextInputProcessor() {
		return textPromptOverlay;
	}

	public ModTextPromptOverlay getTextPromptOverlay() {
		return textPromptOverlay;
	}

	public void renderShortTextPrompt(SpriteBatch batch, BitmapFont hostFont, float width, float height) {
		if (textPromptOverlay.isActive()) {
			textPromptOverlay.render(batch, hostFont, width, height);
		}
	}

	// ---- Dynamic non-sortable root folders owned by (modId, folderKey) ----

	public boolean putRootSongFolder(
			String modId,
			String folderKey,
			MusicSelector selector,
			boolean onNormalSelect,
			String title,
			List<SongData> orderedSongs) {
		if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()) {
			return false;
		}
		final String trimmedMod = modId.trim();
		final String trimmedKey = folderKey.trim();
		if (!isModEnabled(trimmedMod)) {
			return false;
		}
		if (orderedSongs == null || orderedSongs.isEmpty()) {
			removeRootDirectoryBar(trimmedMod, trimmedKey, selector, onNormalSelect);
			return true;
		}
		final MusicSelector activeSelector = selector != null ? selector : boundSelector;
		final RootFolderKey key = new RootFolderKey(trimmedMod, trimmedKey);
		final Bar activeBar;
		final Bar replacedOldBar;
		synchronized (lock) {
			final Bar existing = ownedRootFolders.get(key);
			if (existing instanceof ModOrderedSongFolderBar orderedExisting) {
				orderedExisting.updateContents(title, orderedSongs);
				activeBar = orderedExisting;
				replacedOldBar = null;
			} else {
				activeBar = new ModOrderedSongFolderBar(activeSelector, trimmedMod, trimmedKey, title, orderedSongs);
				replacedOldBar = ownedRootFolders.put(key, activeBar);
			}
			if (replacedOldBar != null) {
				sanitizeSavedBarContextLocked(replacedOldBar);
			}
		}
		if (activeSelector != null && activeSelector.getBarManager() != null) {
			activeSelector.getBarManager().setAppendDirectoryBar(key.toBarManagerKey(), activeBar);
		}
		applyOrDeferRootFolderUpdate(activeSelector, onNormalSelect, activeBar, replacedOldBar);
		return true;
	}

	public boolean putRootDirectoryBar(
			String modId,
			String folderKey,
			MusicSelector selector,
			boolean onNormalSelect,
			Bar bar) {
		if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()) {
			return false;
		}
		final String trimmedMod = modId.trim();
		final String trimmedKey = folderKey.trim();
		if (!isModEnabled(trimmedMod)) {
			return false;
		}
		if (bar == null) {
			removeRootDirectoryBar(trimmedMod, trimmedKey, selector, onNormalSelect);
			return true;
		}
		final MusicSelector activeSelector = selector != null ? selector : boundSelector;
		final RootFolderKey key = new RootFolderKey(trimmedMod, trimmedKey);
		final Bar replacedOldBar;
		synchronized (lock) {
			final Bar prev = ownedRootFolders.put(key, bar);
			replacedOldBar = prev != bar ? prev : null;
			if (replacedOldBar != null) {
				sanitizeSavedBarContextLocked(replacedOldBar);
			}
		}
		if (activeSelector != null && activeSelector.getBarManager() != null) {
			activeSelector.getBarManager().setAppendDirectoryBar(key.toBarManagerKey(), bar);
		}
		applyOrDeferRootFolderUpdate(activeSelector, onNormalSelect, bar, replacedOldBar);
		return true;
	}

	public boolean removeRootDirectoryBar(
			String modId,
			String folderKey,
			MusicSelector selector,
			boolean onNormalSelect) {
		if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()) {
			return false;
		}
		final RootFolderKey key = new RootFolderKey(modId.trim(), folderKey.trim());
		final Bar removed;
		synchronized (lock) {
			removed = ownedRootFolders.remove(key);
			if (removed == null) {
				return false;
			}
			sanitizeSavedBarContextLocked(removed);
		}
		final MusicSelector activeSelector = selector != null ? selector : boundSelector;
		if (activeSelector != null && activeSelector.getBarManager() != null) {
			activeSelector.getBarManager().removeAppendDirectoryBar(key.toBarManagerKey());
		}
		applyOrDeferRootFolderRemoval(activeSelector, onNormalSelect, removed);
		return true;
	}

	public int clearRootDirectoryBars(String modId, MusicSelector selector, boolean onNormalSelect) {
		if (modId == null || modId.isBlank()) {
			return 0;
		}
		final String trimmedMod = modId.trim();
		final List<Map.Entry<RootFolderKey, Bar>> removedEntries = new ArrayList<>();
		synchronized (lock) {
			final var it = ownedRootFolders.entrySet().iterator();
			while (it.hasNext()) {
				final Map.Entry<RootFolderKey, Bar> entry = it.next();
				if (trimmedMod.equals(entry.getKey().modId())) {
					removedEntries.add(entry);
					sanitizeSavedBarContextLocked(entry.getValue());
					it.remove();
				}
			}
		}
		if (removedEntries.isEmpty()) {
			return 0;
		}
		final MusicSelector activeSelector = selector != null ? selector : boundSelector;
		final BarManager bm = activeSelector != null ? activeSelector.getBarManager() : null;
		for (Map.Entry<RootFolderKey, Bar> entry : removedEntries) {
			if (bm != null) {
				bm.removeAppendDirectoryBar(entry.getKey().toBarManagerKey());
			}
			applyOrDeferRootFolderRemoval(activeSelector, onNormalSelect, entry.getValue());
		}
		return removedEntries.size();
	}

	public void flushPendingRootFolderChanges(MusicSelector selector, boolean onNormalSelect) {
		if (!pendingRootFolderRefresh || !onNormalSelect || isSelectBarSessionActive() || isSelectFilterSessionActive()) {
			return;
		}
		final MusicSelector activeSelector = selector != null ? selector : boundSelector;
		final BarManager bm = activeSelector != null ? activeSelector.getBarManager() : null;
		if (bm == null) {
			return;
		}
		final List<Bar> evicted;
		final List<Bar> updated;
		synchronized (lock) {
			evicted = new ArrayList<>(pendingEvictedRootFolders);
			pendingEvictedRootFolders.clear();
			updated = new ArrayList<>(pendingUpdatedRootFolders);
			pendingUpdatedRootFolders.clear();
			pendingRootFolderRefresh = false;
		}
		boolean needRebuild = false;
		for (Bar removed : evicted) {
			if (bm.evictRemovedDirectoryBar(removed)) {
				needRebuild = true;
			}
		}
		if (needRebuild) {
			bm.updateBar(bm.isAtRootDirectory() ? null : bm.getDirectory().last());
			return;
		}
		if (bm.isAtRootDirectory()) {
			bm.updateBar(null);
			return;
		}
		for (Bar bar : updated) {
			if (bar instanceof DirectoryBar db && bm.isViewingDirectory(db)) {
				bm.updateBar(db);
				return;
			}
		}
	}

	private void applyOrDeferRootFolderUpdate(
			MusicSelector selector,
			boolean onNormalSelect,
			Bar updatedBar,
			Bar replacedOldBar) {
		final BarManager bm = selector != null ? selector.getBarManager() : null;
		if (bm == null || !onNormalSelect || isSelectBarSessionActive() || isSelectFilterSessionActive()) {
			synchronized (lock) {
				pendingRootFolderRefresh = true;
				if (updatedBar != null) {
					pendingUpdatedRootFolders.add(updatedBar);
				}
				if (replacedOldBar != null) {
					pendingEvictedRootFolders.add(replacedOldBar);
				}
			}
			return;
		}
		if (replacedOldBar != null && bm.evictRemovedDirectoryBar(replacedOldBar)) {
			bm.updateBar(bm.isAtRootDirectory() ? null : bm.getDirectory().last());
			return;
		}
		if (bm.isAtRootDirectory()) {
			bm.updateBar(null);
		} else if (updatedBar instanceof DirectoryBar db && bm.isViewingDirectory(db)) {
			bm.updateBar(db);
		}
	}

	private void applyOrDeferRootFolderRemoval(MusicSelector selector, boolean onNormalSelect, Bar removedBar) {
		final BarManager bm = selector != null ? selector.getBarManager() : null;
		if (bm == null || !onNormalSelect || isSelectBarSessionActive() || isSelectFilterSessionActive()) {
			synchronized (lock) {
				pendingRootFolderRefresh = true;
				if (removedBar != null) {
					pendingEvictedRootFolders.add(removedBar);
					pendingUpdatedRootFolders.remove(removedBar);
				}
			}
			return;
		}
		if (bm.evictRemovedDirectoryBar(removedBar)) {
			bm.updateBar(bm.isAtRootDirectory() ? null : bm.getDirectory().last());
		} else if (bm.isAtRootDirectory()) {
			bm.updateBar(null);
		}
	}

	private void sanitizeSavedBarContextLocked(Bar removedBar) {
		final BarManager.SavedBarContext ctx = savedBarContext;
		if (ctx == null || removedBar == null) {
			return;
		}
		final List<DirectoryBar> dirs = ctx.dirStack();
		int evictedIdx = -1;
		if (dirs != null) {
			for (int i = 0; i < dirs.size(); i++) {
				if (dirs.get(i) == removedBar) {
					evictedIdx = i;
					break;
				}
			}
		}
		boolean sourceMatched = false;
		final List<Bar> sources = ctx.sourceBars();
		if (sources != null) {
			for (Bar b : sources) {
				if (b == removedBar) {
					sourceMatched = true;
					break;
				}
			}
		}
		boolean currentMatched = false;
		final Bar[] currentSongs = ctx.currentSongs();
		if (currentSongs != null) {
			for (Bar b : currentSongs) {
				if (b == removedBar) {
					currentMatched = true;
					break;
				}
			}
		}
		if (evictedIdx == -1 && !sourceMatched && !currentMatched) {
			return;
		}
		final List<DirectoryBar> newDirs = new ArrayList<>();
		if (dirs != null) {
			final int limit = evictedIdx >= 0 ? evictedIdx : dirs.size();
			for (int i = 0; i < limit; i++) {
				newDirs.add(dirs.get(i));
			}
		}
		final List<Bar> newSources = new ArrayList<>();
		if (sources != null) {
			final int limit = Math.min(sources.size(), newDirs.size());
			for (int i = 0; i < limit; i++) {
				final Bar b = sources.get(i);
				newSources.add(b == removedBar ? null : b);
			}
		}
		final StringBuilder dirStr = new StringBuilder();
		for (DirectoryBar d : newDirs) {
			dirStr.append(d.getTitle()).append(" > ");
		}
		savedBarContext = new BarManager.SavedBarContext(
				Collections.unmodifiableList(newDirs),
				Collections.unmodifiableList(newSources),
				dirStr.toString(),
				(evictedIdx >= 0 || currentMatched) ? null : currentSongs,
				(evictedIdx >= 0 || currentMatched) ? 0 : ctx.selectedIndex(),
				true,
				ctx.savedModeFilter(),
				ctx.savedDifficultyFilter());
	}

	/**
	 * Resolves a Windows-safe per-mod data directory strictly inside {@code <modsDir>/config/<normalized-id>}.
	 * Rejects path traversal, invalid characters, leading/trailing dots, Windows case-alias collisions
	 * (by normalizing to lowercase), reserved Windows device names ({@code CON}, {@code NUL}, {@code COM1}, etc.),
	 * and symlink escapes. Returns {@code null} on any violation.
	 */
	public static Path resolveModDataDirectory(Path modsDir, String modId) {
		if (modsDir == null || modId == null) {
			return null;
		}
		final String trimmed = modId.trim();
		if (trimmed.isEmpty() || trimmed.length() > 64) {
			return null;
		}
		if (trimmed.startsWith(".") || trimmed.endsWith(".") || trimmed.contains("..")) {
			return null;
		}
		for (int i = 0; i < trimmed.length(); i++) {
			final char ch = trimmed.charAt(i);
			final boolean ok = (ch >= 'a' && ch <= 'z')
					|| (ch >= 'A' && ch <= 'Z')
					|| (ch >= '0' && ch <= '9')
					|| ch == '.' || ch == '_' || ch == '-';
			if (!ok) {
				return null;
			}
		}
		final String normalized = trimmed.toLowerCase(Locale.ROOT);
		final int firstDot = normalized.indexOf('.');
		final String baseSegment = firstDot >= 0 ? normalized.substring(0, firstDot) : normalized;
		if (WINDOWS_RESERVED_DEVICE_NAMES.contains(normalized)
				|| WINDOWS_RESERVED_DEVICE_NAMES.contains(baseSegment)) {
			return null;
		}
		try {
			final Path base = modsDir.toAbsolutePath().normalize();
			final Path configRoot = base.resolve("config").normalize();
			final Path target = configRoot.resolve(normalized).normalize();
			if (!configRoot.startsWith(base) || !target.startsWith(configRoot)
					|| !configRoot.equals(target.getParent())) {
				return null;
			}
			if (Files.exists(base, LinkOption.NOFOLLOW_LINKS)) {
				final Path realBase = base.toRealPath();
				if (Files.exists(configRoot, LinkOption.NOFOLLOW_LINKS)) {
					if (Files.isSymbolicLink(configRoot) || !configRoot.toRealPath().startsWith(realBase)) {
						return null;
					}
				}
				if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
					if (Files.isSymbolicLink(target) || !target.toRealPath().startsWith(realBase)) {
						return null;
					}
				}
			}
			return target;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/**
	 * Performs a single batched read-only lookup for {@code hashes} (SHA-256 or MD5, case-insensitive)
	 * and returns resolved {@link SongData} entries in exact input order, preserving duplicates.
	 */
	public static List<SongData> findSongsByHashes(SongDatabaseAccessor db, List<String> hashes) {
		if (db == null || hashes == null || hashes.isEmpty()) {
			return List.of();
		}
		final Set<String> uniqueQueries = new LinkedHashSet<>();
		for (String h : hashes) {
			if (h != null) {
				final String trimmed = h.trim();
				if (!trimmed.isEmpty()) {
					final String lower = trimmed.toLowerCase(Locale.ROOT);
					uniqueQueries.add(lower);
					if (!lower.equals(trimmed)) {
						uniqueQueries.add(trimmed);
					}
				}
			}
		}
		if (uniqueQueries.isEmpty()) {
			return List.of();
		}
		final SongData[] fetched = db.getSongDatas(uniqueQueries.toArray(String[]::new));
		if (fetched == null || fetched.length == 0) {
			return List.of();
		}
		final Map<String, SongData> bySha = new HashMap<>(fetched.length * 2);
		final Map<String, SongData> byMd5 = new HashMap<>(fetched.length * 2);
		for (SongData s : fetched) {
			if (s == null) {
				continue;
			}
			if (s.getSha256() != null && !s.getSha256().isBlank()) {
				bySha.putIfAbsent(s.getSha256().trim().toLowerCase(Locale.ROOT), s);
			}
			if (s.getMd5() != null && !s.getMd5().isBlank()) {
				byMd5.putIfAbsent(s.getMd5().trim().toLowerCase(Locale.ROOT), s);
			}
		}
		final List<SongData> ordered = new ArrayList<>(hashes.size());
		for (String h : hashes) {
			if (h == null) {
				continue;
			}
			final String lower = h.trim().toLowerCase(Locale.ROOT);
			if (lower.isEmpty()) {
				continue;
			}
			SongData match = bySha.get(lower);
			if (match == null) {
				match = byMd5.get(lower);
			}
			if (match != null) {
				ordered.add(match);
			}
		}
		return List.copyOf(ordered);
	}

	// ---- Host lifecycle dispatches (fast no-op when no mod enabled) ----

	public void postToRenderThread(String modId, Runnable task) {
		if (modId == null || modId.isBlank() || task == null) {
			return;
		}
		final long generation = getModEnableGeneration(modId);
		if (generation <= 0L) {
			return;
		}
		renderQueue.add(new QueuedRenderTask(modId, generation, task));
	}

	public void postToRenderThread(String modId, long expectedGeneration, Runnable task) {
		if (modId == null || modId.isBlank() || task == null || expectedGeneration <= 0L) {
			return;
		}
		if (getModEnableGeneration(modId) != expectedGeneration) {
			return;
		}
		renderQueue.add(new QueuedRenderTask(modId, expectedGeneration, task));
	}

	public int drainRenderQueue() {
		int ran = 0;
		QueuedRenderTask next;
		while ((next = renderQueue.poll()) != null) {
			if (getModEnableGeneration(next.modId()) != next.expectedGeneration()) {
				continue;
			}
			try {
				next.task().run();
				ran++;
			} catch (Throwable t) {
				LOG.warning("Mod render task error (" + next.modId() + "): " + t);
			}
		}
		return ran;
	}

	public void dispatchPlayStarted(BMSPlayer player, ModLifecycleListener.PlayStartEvent event) {
		if (!hasEnabledMods || event == null) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onPlayStarted(player, event);
			} catch (Throwable t) {
				LOG.warning("Mod playStarted error (" + b.modId + "): " + t);
			}
		}
	}

	/**
	 * Dispatches a pure-scalar {@link ModLifecycleListener.ResultSnapshotEvent} AT MOST ONCE per {@code playId}.
	 * Returns {@code true} if newly dispatched, {@code false} if skipped or duplicate.
	 */
	public boolean dispatchResultSnapshot(MusicResult result, ModLifecycleListener.ResultSnapshotEvent event) {
		if (event == null || event.playId() <= 0L) {
			return false;
		}
		synchronized (lock) {
			if (settledResultPlayIds.containsKey(event.playId())) {
				return false;
			}
			settledResultPlayIds.put(event.playId(), Boolean.TRUE);
		}
		if (!hasEnabledMods) {
			return false;
		}
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onResultSnapshot(result, event);
			} catch (Throwable t) {
				LOG.warning("Mod resultSnapshot error (" + b.modId + "): " + t);
			}
		}
		return true;
	}

	public void dispatchSelectBarChanged(Bar selectedBar, SongData selectedSong) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onSelectBarChanged(selectedBar, selectedSong);
			} catch (Throwable t) {
				LOG.warning("Mod selectBarChanged error (" + b.modId + "): " + t);
			}
		}
	}

	public void dispatchTablesReloaded(TableData[] tables) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onTablesReloaded(tables != null ? tables.clone() : new TableData[0]);
			} catch (Throwable t) {
				LOG.warning("Mod tablesReloaded error (" + b.modId + "): " + t);
			}
		}
	}

	public void dispatchSongDatabaseUpdated() {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onSongDatabaseUpdated();
			} catch (Throwable t) {
				LOG.warning("Mod songDatabaseUpdated error (" + b.modId + "): " + t);
			}
		}
	}

	public void notifyHostTick() {
		drainRenderQueue();
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onHostTick();
			} catch (Throwable t) {
				LOG.warning("Mod tick error (" + b.modId + "): " + t);
			}
		}
	}

	public void notifyStateChanged(MainStateType from, MainStateType to, MainState newState) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onStateChanged(from, to, newState);
			} catch (Throwable t) {
				LOG.warning("Mod stateChanged error (" + b.modId + "): " + t);
			}
		}
	}

	public void notifyChartLoadFailed(String reason) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onChartLoadFailed(reason);
			} catch (Throwable t) {
				LOG.warning("Mod chartLoadFailed error (" + b.modId + "): " + t);
			}
		}
	}

	public boolean shouldHoldDecideScreen(MusicDecide decide, long elapsedMs) {
		if (!hasEnabledMods) return false;
		boolean held = false;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				if (b.listener.holdDecideScreen(decide, elapsedMs)) {
					held = true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod holdDecide error (" + b.modId + "): " + t);
			}
		}
		return held;
	}

	public boolean dispatchDecideInput(MusicDecide decide, boolean confirmPressed, boolean cancelPressed) {
		if (!hasEnabledMods) return false;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				if (b.listener.onDecideInput(decide, confirmPressed, cancelPressed)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod decideInput error (" + b.modId + "): " + t);
			}
		}
		return false;
	}

	public void dispatchDecideRenderOverlay(MusicDecide decide, SpriteBatch batch, float width, float height) {
		if (!hasEnabledMods || batch == null) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onDecideRenderOverlay(decide, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod decideOverlay error (" + b.modId + "): " + t);
			}
		}
	}

	public void dispatchPlayTelemetry(BMSPlayer player, ModLifecycleListener.PlayTelemetrySnapshot snapshot) {
		if (!hasEnabledMods || snapshot == null) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onPlayTelemetry(player, snapshot);
			} catch (Throwable ignored) {
			}
		}
	}

	public void dispatchPlayRenderOverlay(
			BMSPlayer player,
			PlaySkin skin,
			PlaySkinLayoutMetrics layout,
			SpriteBatch batch,
			float width,
			float height) {
		if (!hasEnabledMods || batch == null) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onPlayRenderOverlay(player, skin, layout, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod playOverlay error (" + b.modId + "): " + t);
			}
		}
	}

	public boolean dispatchPlayCompleted(BMSPlayer player, ModLifecycleListener.PlayCompletionEvent event) {
		if (!hasEnabledMods || event == null) return false;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				if (b.listener.onPlayCompleted(player, event)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod playCompleted error (" + b.modId + "): " + t);
			}
		}
		return false;
	}

	public void dispatchResultRenderOverlay(MusicResult result, SpriteBatch batch, float width, float height) {
		if (!hasEnabledMods || batch == null) return;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				b.listener.onResultRenderOverlay(result, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod resultOverlay error (" + b.modId + "): " + t);
			}
		}
	}

	public boolean shouldHoldResultScreen(MusicResult result, long elapsedMs) {
		if (!hasEnabledMods) return false;
		boolean held = false;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				if (b.listener.holdResultScreen(result, elapsedMs)) {
					held = true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod holdResult error (" + b.modId + "): " + t);
			}
		}
		return held;
	}

	public boolean dispatchResultInput(MusicResult result, boolean confirmPressed, boolean cancelPressed) {
		if (!hasEnabledMods) return false;
		for (BoundListener b : listeners) {
			if (!b.isDispatchable()) continue;
			try {
				if (b.listener.onResultInput(result, confirmPressed, cancelPressed)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod resultInput error (" + b.modId + "): " + t);
			}
		}
		return false;
	}

	// ---- Internal helpers ----

	private void revokeModResourcesForOwner(ManagedMod owner) {
		if (owner == null) {
			return;
		}
		final String modId = owner.id;
		final boolean replacedByNewInstance;
		synchronized (lock) {
			deactivateListenersForOwnerLocked(owner);
			final ManagedMod current = mods.get(modId);
			replacedByNewInstance = current != null && current != owner;
		}
		if (replacedByNewInstance) {
			return;
		}
		textPromptOverlay.cancel(modId);
		renderQueue.removeIf(q -> modId.equals(q.modId()));
		clearPlayIsolationPolicy(modId);
		singleSongIrGate.clearForMod(modId);
		final MainState cur = hostContext != null ? hostContext.getCurrentState() : null;
		final MusicSelector activeSelector = cur instanceof MusicSelector sel ? sel : boundSelector;
		final boolean onNormalSelect = cur instanceof MusicSelector;
		clearRootDirectoryBars(modId, activeSelector, onNormalSelect);
		exitSelectBarSession(modId, activeSelector);
	}

	private void recomputeEnabledFlagLocked() {
		boolean any = false;
		for (ManagedMod m : mods.values()) {
			if (m.enabled) {
				any = true;
				break;
			}
		}
		hasEnabledMods = any;
	}

	private static Bar[] ensureNonEmptyBars(Bar[] bars) {
		if (bars != null && bars.length > 0) {
			return bars;
		}
		return new Bar[]{new ModSelectBarHandler.ModActionBar("__back", "< Back", "")};
	}

	private void syncAllMenuEntries() {
		for (String id : getLoadedModIds()) {
			syncMenuEntry(id);
		}
	}

	private void syncMenuEntry(String id) {
		final ModMenuRegistry registry = boundRegistry;
		if (registry == null) {
			return;
		}
		final ManagedMod managed;
		synchronized (lock) {
			managed = mods.get(id);
		}
		if (managed == null) {
			return;
		}
		if (managed.conflictReason != null && !managed.conflictReason.isBlank()) {
			registerModError(managed.instance, managed.conflictReason);
			return;
		}
		final BeatorajaMod mod = managed.instance;
		final List<ModMenuRegistry.ModGroup> groups = new ArrayList<>();
		groups.add(new ModMenuRegistry.ModGroup(
				"__host_lifecycle",
				"Mod Control",
				List.of(new ModMenuRegistry.ModItem(
						MOD_ENABLED_KEY,
						ModMenuRegistry.ItemType.TOGGLE,
						"Enabled",
						"Enable or disable this mod cleanly without restarting",
						0, 1, 1, "", List.of(), false, false, "immediate"))));
		final List<ModMenuRegistry.ModGroup> customGroups = mod.menuGroups();
		if (customGroups != null) {
			groups.addAll(customGroups);
		}

		final ModMenuRegistry.ModBackend delegate = mod.menuBackend();
		final ModMenuRegistry.ModBackend wrapped = new ModMenuRegistry.ModBackend() {
			@Override
			public ModMenuRegistry.ModStateSnapshot readState() throws Exception {
				final Map<String, Object> vals = new LinkedHashMap<>();
				final Map<String, ModMenuRegistry.StatusValue> statuses = new LinkedHashMap<>();
				String rev = isModEnabled(id) ? "on" : "off";
				String err = null;
				if (delegate != null && isModEnabled(id)) {
					final ModMenuRegistry.ModStateSnapshot sub = delegate.readState();
					if (sub != null) {
						vals.putAll(sub.values());
						statuses.putAll(sub.status());
						if (sub.revision() != null) rev = sub.revision();
						err = sub.errorMessage();
					}
				}
				vals.put(MOD_ENABLED_KEY, isModEnabled(id));
				return new ModMenuRegistry.ModStateSnapshot(rev, vals, statuses, err);
			}

			@Override
			public ModMenuRegistry.ModActionResult applyValue(String key, Object value, String expectedRevision) throws Exception {
				if (MOD_ENABLED_KEY.equals(key)) {
					final boolean want = Boolean.TRUE.equals(value);
					final boolean ok = want ? enableMod(id) : disableMod(id);
					final ModMenuRegistry.ModStateSnapshot snap = readState();
					return new ModMenuRegistry.ModActionResult(
							ok, snap.revision(), snap.values(), snap.status(),
							want ? (mod.name() + " enabled") : (mod.name() + " disabled"));
				}
				if (!isModEnabled(id) || delegate == null) {
					return new ModMenuRegistry.ModActionResult(false, expectedRevision, Map.of(MOD_ENABLED_KEY, false),
							Map.of(), "Enable mod first");
				}
				final ModMenuRegistry.ModActionResult res = delegate.applyValue(key, value, expectedRevision);
				final Map<String, Object> vals = new LinkedHashMap<>(res.values());
				vals.put(MOD_ENABLED_KEY, true);
				return new ModMenuRegistry.ModActionResult(res.ok(), res.revision(), vals, res.status(), res.message());
			}

			@Override
			public ModMenuRegistry.ModActionResult triggerAction(String key, String expectedRevision) throws Exception {
				if (!isModEnabled(id) || delegate == null) {
					return new ModMenuRegistry.ModActionResult(false, expectedRevision, Map.of(MOD_ENABLED_KEY, false),
							Map.of(), "Enable mod first");
				}
				final ModMenuRegistry.ModActionResult res = delegate.triggerAction(key, expectedRevision);
				final Map<String, Object> vals = new LinkedHashMap<>(res.values());
				vals.put(MOD_ENABLED_KEY, isModEnabled(id));
				return new ModMenuRegistry.ModActionResult(res.ok(), res.revision(), vals, res.status(), res.message());
			}
		};

		registry.unregister(id);
		registry.register(new ModMenuRegistry.RegisteredMod(
				id,
				mod.name(),
				mod.version(),
				mod.description(),
				groups,
				wrapped,
				null));
	}

	private void registerBrokenJarError(ModJarLoader.LoadedJar jar) {
		final ModMenuRegistry registry = boundRegistry;
		if (registry == null) {
			return;
		}
		final String fileName = jar.jarPath() != null && jar.jarPath().getFileName() != null
				? jar.jarPath().getFileName().toString() : "unknown.jar";
		final String id = "broken:" + fileName;
		registry.unregister(id);
		registry.register(new ModMenuRegistry.RegisteredMod(
				id, fileName, "", "", List.of(), null, jar.errorMessage()));
	}

	private void registerModError(BeatorajaMod mod, String message) {
		final ModMenuRegistry registry = boundRegistry;
		if (registry == null || mod == null) {
			return;
		}
		registry.unregister(mod.id());
		registry.register(new ModMenuRegistry.RegisteredMod(
				mod.id(), mod.name(), mod.version(), mod.description(), List.of(), null, message));
	}
}
