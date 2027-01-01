package bms.player.beatoraja.mod;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Logger;

import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;

/**
 * Host-owned Mod Runtime surviving {@code MainController.changeState()} transitions.
 * <p>
 * Completely agnostic of any specific mod (contains zero feature-specific types or defaults).
 * When no mod is installed or enabled, every host dispatch is a fast no-op.
 */
public final class ModRuntime implements AutoCloseable {

	public static final String MOD_ENABLED_KEY = "__host_mod_enabled";
	private static final Logger LOG = Logger.getLogger(ModRuntime.class.getName());

	private record ManagedMod(
			String id,
			BeatorajaMod instance,
			Path sourceJar,
			boolean enabled) {
	}

	private record BoundListener(String modId, ModLifecycleListener listener) {
	}

	private record QueuedRenderTask(String modId, Runnable task) {
	}

	private final Object lock = new Object();
	private final Map<String, ManagedMod> mods = new LinkedHashMap<>();
	private final List<ModJarLoader.LoadedJar> loadedJars = new ArrayList<>();
	private final List<BoundListener> listeners = new CopyOnWriteArrayList<>();
	private final ConcurrentLinkedQueue<QueuedRenderTask> renderQueue = new ConcurrentLinkedQueue<>();
	private final ModSingleSongIrGate singleSongIrGate = new ModSingleSongIrGate();
	private final ModTextPromptOverlay textPromptOverlay = new ModTextPromptOverlay();

	private volatile ModHostContext hostContext;
	private volatile ModMenuRegistry boundRegistry;
	private volatile boolean hasEnabledMods;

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
		synchronized (lock) {
			if (mods.containsKey(id)) {
				LOG.warning("Duplicate mod id ignored: " + id);
				return false;
			}
			mods.put(id, new ManagedMod(id, mod, sourceJar, false));
		}
		try {
			if (hostContext != null) {
				mod.onLoad(hostContext);
			}
		} catch (Throwable t) {
			LOG.warning("Mod onLoad failed for " + id + ": " + t);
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
			if (target == null) {
				return false;
			}
			if (target.enabled()) {
				return true;
			}
			mods.put(id, new ManagedMod(target.id(), target.instance(), target.sourceJar(), true));
			recomputeEnabledFlagLocked();
		}
		try {
			if (hostContext != null) {
				target.instance().onEnable(hostContext);
			}
		} catch (Throwable t) {
			LOG.warning("Mod onEnable failed for " + id + ": " + t);
			disableMod(id);
			registerModError(target.instance(), "onEnable failed: " + t.getMessage());
			return false;
		}
		syncMenuEntry(id);
		return true;
	}

	public boolean disableMod(String id) {
		final ManagedMod target;
		synchronized (lock) {
			target = mods.get(id);
			if (target == null || !target.enabled()) {
				return false;
			}
			mods.put(id, new ManagedMod(target.id(), target.instance(), target.sourceJar(), false));
			recomputeEnabledFlagLocked();
		}
		try {
			target.instance().onDisable();
		} catch (Throwable t) {
			LOG.warning("Mod onDisable error for " + id + ": " + t);
		}
		// Automatically revoke every host hook owned by the disabled mod so zero residual state lingers.
		revokeModResources(id);
		syncMenuEntry(id);
		return true;
	}

	public boolean isModEnabled(String id) {
		synchronized (lock) {
			final ManagedMod m = mods.get(id);
			return m != null && m.enabled();
		}
	}

	public List<String> getLoadedModIds() {
		synchronized (lock) {
			return List.copyOf(mods.keySet());
		}
	}

	public boolean unloadMod(String id) {
		disableMod(id);
		final ManagedMod removed;
		synchronized (lock) {
			removed = mods.remove(id);
			recomputeEnabledFlagLocked();
		}
		if (removed == null) {
			return false;
		}
		try {
			removed.instance().onUnload();
		} catch (Throwable t) {
			LOG.warning("Mod onUnload error for " + id + ": " + t);
		}
		if (boundRegistry != null) {
			boundRegistry.unregister(id);
		}
		return true;
	}

	@Override
	public void close() {
		textPromptOverlay.close();
		final List<String> ids = getLoadedModIds();
		for (String id : ids) {
			unloadMod(id);
		}
		final List<ModJarLoader.LoadedJar> jars;
		synchronized (lock) {
			jars = new ArrayList<>(loadedJars);
			loadedJars.clear();
		}
		for (ModJarLoader.LoadedJar jar : jars) {
			jar.close();
		}
	}

	// ---- Lifecycle listeners & play isolation policy ----

	public void addLifecycleListener(String modId, ModLifecycleListener listener) {
		if (modId == null || modId.isBlank() || listener == null) {
			return;
		}
		removeLifecycleListener(modId);
		listeners.add(new BoundListener(modId, listener));
	}

	public void removeLifecycleListener(String modId) {
		if (modId == null || modId.isBlank()) {
			return;
		}
		listeners.removeIf(b -> modId.equals(b.modId()));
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

	// ---- Host lifecycle dispatches (fast no-op when no mod enabled) ----

	public void postToRenderThread(String modId, Runnable task) {
		if (modId == null || modId.isBlank() || task == null || !isModEnabled(modId)) {
			return;
		}
		renderQueue.add(new QueuedRenderTask(modId, task));
	}

	public int drainRenderQueue() {
		int ran = 0;
		QueuedRenderTask next;
		while ((next = renderQueue.poll()) != null) {
			if (!isModEnabled(next.modId())) {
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

	public void notifyHostTick() {
		drainRenderQueue();
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onHostTick();
			} catch (Throwable t) {
				LOG.warning("Mod tick error (" + b.modId() + "): " + t);
			}
		}
	}

	public void notifyStateChanged(MainStateType from, MainStateType to, MainState newState) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onStateChanged(from, to, newState);
			} catch (Throwable t) {
				LOG.warning("Mod stateChanged error (" + b.modId() + "): " + t);
			}
		}
	}

	public void notifyChartLoadFailed(String reason) {
		if (!hasEnabledMods) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onChartLoadFailed(reason);
			} catch (Throwable t) {
				LOG.warning("Mod chartLoadFailed error (" + b.modId() + "): " + t);
			}
		}
	}

	public boolean shouldHoldDecideScreen(MusicDecide decide, long elapsedMs) {
		if (!hasEnabledMods) return false;
		boolean held = false;
		for (BoundListener b : listeners) {
			try {
				if (b.listener().holdDecideScreen(decide, elapsedMs)) {
					held = true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod holdDecide error (" + b.modId() + "): " + t);
			}
		}
		return held;
	}

	public boolean dispatchDecideInput(MusicDecide decide, boolean confirmPressed, boolean cancelPressed) {
		if (!hasEnabledMods) return false;
		for (BoundListener b : listeners) {
			try {
				if (b.listener().onDecideInput(decide, confirmPressed, cancelPressed)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod decideInput error (" + b.modId() + "): " + t);
			}
		}
		return false;
	}

	public void dispatchDecideRenderOverlay(MusicDecide decide, SpriteBatch batch, float width, float height) {
		if (!hasEnabledMods || batch == null) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onDecideRenderOverlay(decide, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod decideOverlay error (" + b.modId() + "): " + t);
			}
		}
	}

	public void dispatchPlayTelemetry(BMSPlayer player, ModLifecycleListener.PlayTelemetrySnapshot snapshot) {
		if (!hasEnabledMods || snapshot == null) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onPlayTelemetry(player, snapshot);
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
			try {
				b.listener().onPlayRenderOverlay(player, skin, layout, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod playOverlay error (" + b.modId() + "): " + t);
			}
		}
	}

	public boolean dispatchPlayCompleted(BMSPlayer player, ModLifecycleListener.PlayCompletionEvent event) {
		if (!hasEnabledMods || event == null) return false;
		for (BoundListener b : listeners) {
			try {
				if (b.listener().onPlayCompleted(player, event)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod playCompleted error (" + b.modId() + "): " + t);
			}
		}
		return false;
	}

	public void dispatchResultRenderOverlay(MusicResult result, SpriteBatch batch, float width, float height) {
		if (!hasEnabledMods || batch == null) return;
		for (BoundListener b : listeners) {
			try {
				b.listener().onResultRenderOverlay(result, batch, width, height);
			} catch (Throwable t) {
				LOG.warning("Mod resultOverlay error (" + b.modId() + "): " + t);
			}
		}
	}

	public boolean shouldHoldResultScreen(MusicResult result, long elapsedMs) {
		if (!hasEnabledMods) return false;
		boolean held = false;
		for (BoundListener b : listeners) {
			try {
				if (b.listener().holdResultScreen(result, elapsedMs)) {
					held = true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod holdResult error (" + b.modId() + "): " + t);
			}
		}
		return held;
	}

	public boolean dispatchResultInput(MusicResult result, boolean confirmPressed, boolean cancelPressed) {
		if (!hasEnabledMods) return false;
		for (BoundListener b : listeners) {
			try {
				if (b.listener().onResultInput(result, confirmPressed, cancelPressed)) {
					return true;
				}
			} catch (Throwable t) {
				LOG.warning("Mod resultInput error (" + b.modId() + "): " + t);
			}
		}
		return false;
	}

	// ---- Internal helpers ----

	private void revokeModResources(String modId) {
		textPromptOverlay.cancel(modId);
		renderQueue.removeIf(q -> modId.equals(q.modId()));
		removeLifecycleListener(modId);
		clearPlayIsolationPolicy(modId);
		singleSongIrGate.clearForMod(modId);
		final MainState cur = hostContext != null ? hostContext.getCurrentState() : null;
		exitSelectBarSession(modId, cur instanceof MusicSelector sel ? sel : null);
	}

	private void recomputeEnabledFlagLocked() {
		boolean any = false;
		for (ManagedMod m : mods.values()) {
			if (m.enabled()) {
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
		final BeatorajaMod mod = managed.instance();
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
