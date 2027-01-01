package bms.player.beatoraja.mod.arena;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.mod.BeatorajaMod;
import bms.player.beatoraja.mod.ModHostContext;
import bms.player.beatoraja.mod.ModLifecycleListener;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.mod.ModSelectBarHandler;
import bms.player.beatoraja.mod.ModSelectFilter;
import bms.player.beatoraja.mod.PlaySkinLayoutMetrics;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.ExecutableBar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.RandomCourseBar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Standalone external Arena Mod ({@code beatoraja-arena-mod.jar}).
 * <p>
 * Drives ANY player-equipped select/decide/play/result skin natively through the generic Host Mod SPI
 * ({@link ModHostContext}, {@link ModSelectBarHandler}, {@link ModLifecycleListener},
 * {@link ModPlayIsolationPolicy}), leaving core beatoraja 100% clean when uninstalled or disabled.
 */
public final class ArenaMod implements BeatorajaMod, ModSelectBarHandler, ModLifecycleListener {

	public static final String MOD_ID = "beatoraja.arena";
	public static final String MOD_VERSION = "1.0.1";

	public static final String KEY_MODE = "arena.mode";
	public static final String KEY_THEME = "arena.theme";
	public static final String KEY_STRIP = "arena.stripMode";
	public static final String KEY_IR_UPLOAD = "arena.singleSongIr";
	public static final String KEY_STATUS = "arena.status";
	public static final String ACTION_OPEN_HUB = "arena.openHub";
	public static final String ACTION_QUICK_LOCAL = "arena.quickLocal";
	public static final String ACTION_LEAVE = "arena.leave";

	public static final long ESC_BLEED_GUARD_MS = 400L;
	public static final long LEAVE_CONFIRM_WINDOW_MS = 4_000L;

	private final LongSupplier monoClockMs;
	private ModHostContext host;
	private ArenaSession session;
	private final AtomicReference<ArenaSessionTransport> transportRef = new AtomicReference<>();
	private final ArenaOverlayRenderer overlay = new ArenaOverlayRenderer();
	private final ModSelectFilter pickBrowseFilter = new ArenaPickBrowseFilter();
	private final ConcurrentHashMap<Path, Boolean> browseArchiveCache = new ConcurrentHashMap<>();
	private final Object poolCacheLock = new Object();
	private long poolCacheEpoch;
	private ArenaCandidatePool cachedLocalPool;
	private volatile ExecutorService poolExecutor;
	private volatile boolean loadingPool;
	private volatile String loadingLabel = "";

	private ArenaMode preferredMode = ArenaMode.SCORE_4P;
	private ArenaOverlayRenderer.Polarity overlayPolarity = ArenaOverlayRenderer.Polarity.DARK_A;
	private ArenaOverlayRenderer.StripMode selectStripMode = ArenaOverlayRenderer.StripMode.COMPACT_CORNER;
	private boolean allowSingleSongIr = true;
	private volatile boolean enabled;
	private String riceIrBaseUrl = "";
	private String riceIrBearerToken = "";
	private String riceIrHandle = "";
	private String localHandle = "local_p1";

	private final AtomicReference<List<ArenaModels.ArenaRoomSummary>> cachedOnlineRooms =
			new AtomicReference<>(List.of());
	private final AtomicLong transportGeneration = new AtomicLong(0L);
	private volatile long decideLaunchedMatchId = -1L;
	private volatile int decideLaunchedStage = -1;
	private volatile int decideLaunchedAttempt = -1;
	private volatile String lastSingleSongIrSummary = "N/A";
	private volatile long waitingEnteredMonoMs = Long.MIN_VALUE;
	private volatile long leaveConfirmArmedUntilMonoMs = 0L;
	private long lastTelemetrySeq;

	public ArenaMod() {
		this(() -> System.nanoTime() / 1_000_000L);
	}

	ArenaMod(LongSupplier monoClockMs) {
		this.monoClockMs = Objects.requireNonNull(monoClockMs, "monoClockMs");
	}

	@Override
	public String id() {
		return MOD_ID;
	}

	@Override
	public String name() {
		return "Arena Mode";
	}

	@Override
	public String version() {
		return MOD_VERSION;
	}

	@Override
	public String description() {
		return "4P Local & Rice IR Online Arena reusing your active skin components";
	}

	@Override
	public List<ModMenuRegistry.ModGroup> menuGroups() {
		return List.of(
				new ModMenuRegistry.ModGroup(
						"arena.actions",
						"Arena Match",
						List.of(
								new ModMenuRegistry.ModItem(
										KEY_STATUS, ModMenuRegistry.ItemType.STATUS, "Session",
										"Current Arena room / phase", 0, 0, 0, "", List.of(), true, false, "immediate"),
								new ModMenuRegistry.ModItem(
										ACTION_OPEN_HUB, ModMenuRegistry.ItemType.ACTION, "Open Arena Hub",
										"Enter Arena room list using your current select skin", 0, 0, 0, "", List.of(), false, false, "immediate"),
								new ModMenuRegistry.ModItem(
										ACTION_QUICK_LOCAL, ModMenuRegistry.ItemType.ACTION, "Quick Local 4P Match",
										"Start an offline 4P deterministic-bot match immediately", 0, 0, 0, "", List.of(), false, false, "immediate"),
								new ModMenuRegistry.ModItem(
										ACTION_LEAVE, ModMenuRegistry.ItemType.ACTION, "Leave Arena Match",
										"Exit Arena and restore your exact Music Select folder & cursor", 0, 0, 0, "", List.of(), false, false, "immediate"))),
				new ModMenuRegistry.ModGroup(
						"arena.options",
						"Arena Options",
						List.of(
								new ModMenuRegistry.ModItem(
										KEY_MODE, ModMenuRegistry.ItemType.SELECT, "Ruleset",
										"Match scoring format", 0, 0, 0, "",
										List.of(
												new ModMenuRegistry.SelectOption(ArenaMode.SCORE_4P.wireName(), "4P Score (2/1/0/0)"),
												new ModMenuRegistry.SelectOption(ArenaMode.SURVIVAL_4P.wireName(), "4P Survival"),
												new ModMenuRegistry.SelectOption(ArenaMode.BPL_1V1.wireName(), "BPL 1v1")),
										false, false, "next_match"),
								new ModMenuRegistry.ModItem(
										KEY_THEME, ModMenuRegistry.ItemType.SELECT, "Overlay Polarity",
										"Swiss A (Dark) or C (Paper-Ink) for minimal Arena overlays", 0, 0, 0, "",
										List.of(
												new ModMenuRegistry.SelectOption("DARK_A", "Theme A (Dark)"),
												new ModMenuRegistry.SelectOption("PAPER_C", "Theme C (Paper-Ink)")),
										false, false, "immediate"),
								new ModMenuRegistry.ModItem(
										KEY_STRIP, ModMenuRegistry.ItemType.SELECT, "Select Status Pill",
										"Compact corner badge or hidden during Music Select browsing", 0, 0, 0, "",
										List.of(
												new ModMenuRegistry.SelectOption("COMPACT_CORNER", "Compact Corner"),
												new ModMenuRegistry.SelectOption("HIDDEN", "Hidden")),
										false, false, "immediate"),
								new ModMenuRegistry.ModItem(
										KEY_IR_UPLOAD, ModMenuRegistry.ItemType.TOGGLE, "Eligible Single-Song IR Upload",
										"Allow your own eligible single-song play to upload to IR (local DB/replays remain isolated)",
										0, 1, 1, "", List.of(), false, false, "next_match"))));
	}

	@Override
	public ModMenuRegistry.ModBackend menuBackend() {
		return new ModMenuRegistry.ModBackend() {
			@Override
			public ModMenuRegistry.ModStateSnapshot readState() {
				return buildMenuSnapshot(null);
			}

			@Override
			public ModMenuRegistry.ModActionResult applyValue(String key, Object value, String expectedRevision) {
				if (KEY_MODE.equals(key) && value != null) {
					preferredMode = ArenaMode.fromWireName(String.valueOf(value));
				} else if (KEY_THEME.equals(key) && value != null) {
					overlayPolarity = "PAPER_C".equalsIgnoreCase(String.valueOf(value))
							? ArenaOverlayRenderer.Polarity.PAPER_C
							: ArenaOverlayRenderer.Polarity.DARK_A;
				} else if (KEY_STRIP.equals(key) && value != null) {
					selectStripMode = "HIDDEN".equalsIgnoreCase(String.valueOf(value))
							? ArenaOverlayRenderer.StripMode.HIDDEN
							: ArenaOverlayRenderer.StripMode.COMPACT_CORNER;
				} else if (KEY_IR_UPLOAD.equals(key)) {
					allowSingleSongIr = Boolean.TRUE.equals(value);
				}
				final ModMenuRegistry.ModStateSnapshot snap = buildMenuSnapshot(null);
				return new ModMenuRegistry.ModActionResult(true, snap.revision(), snap.values(), snap.status(), "Updated");
			}

			@Override
			public ModMenuRegistry.ModActionResult triggerAction(String key, String expectedRevision) {
				boolean ok = false;
				String msg = "";
				if (ACTION_OPEN_HUB.equals(key)) {
					ok = openHub();
					msg = ok ? "Entered Arena Hub" : "Arena can only be opened from Music Select";
				} else if (ACTION_QUICK_LOCAL.equals(key)) {
					ok = startQuickLocalMatch();
					msg = ok ? "Local 4P Arena Lobby opened" : "Arena can only be started from Music Select";
				} else if (ACTION_LEAVE.equals(key)) {
					leaveArenaCleanly();
					ok = true;
					msg = "Left Arena";
				}
				final ModMenuRegistry.ModStateSnapshot snap = buildMenuSnapshot(null);
				return new ModMenuRegistry.ModActionResult(ok, snap.revision(), snap.values(), snap.status(), msg);
			}
		};
	}

	@Override
	public void onLoad(ModHostContext host) {
		this.host = Objects.requireNonNull(host, "host");
		this.session = new ArenaSession(monoClockMs, new SessionHooks());
		final String envUrl = System.getProperty("beatoraja.arena.riceIrUrl", "");
		if (envUrl != null && !envUrl.isBlank()) {
			this.riceIrBaseUrl = envUrl.trim();
		}
		final String envTok = System.getProperty("beatoraja.arena.riceIrToken", "");
		if (envTok != null && !envTok.isBlank()) {
			this.riceIrBearerToken = envTok.trim();
		}
		final String envHandle = System.getProperty("beatoraja.arena.riceIrHandle", "");
		if (envHandle != null && !envHandle.isBlank()) {
			this.riceIrHandle = envHandle.trim();
		}
		// Never assume PlayerConfig.getName() matches the online Rice IR account handle (#delivery #1477);
		// localHandle is strictly for offline LocalBotArenaTransport, while RiceIrArenaTransport confirms
		// identity via /api/auth/me or explicit riceIrHandle.
		this.localHandle = "local_p1";
	}

	@Override
	public void onEnable(ModHostContext host) {
		this.host = host;
		this.enabled = true;
		host.addLifecycleListener(MOD_ID, this);
	}

	@Override
	public void onDisable() {
		this.enabled = false;
		invalidateLocalPoolCache();
		leaveArenaCleanly();
		if (host != null) {
			host.removeLifecycleListener(MOD_ID);
		}
		shutdownPoolExecutor();
		overlay.close();
	}

	@Override
	public void onDispose() {
		onUnload();
	}

	@Override
	public void onUnload() {
		onDisable();
		closeTransport();
	}

	@Override
	public void onSongDatabaseUpdated() {
		invalidateLocalPoolCache();
	}

	@Override
	public void onTablesReloaded(TableData[] tables) {
		invalidateLocalPoolCache();
	}

	private void invalidateLocalPoolCache() {
		synchronized (poolCacheLock) {
			this.poolCacheEpoch++;
			this.cachedLocalPool = null;
		}
		this.browseArchiveCache.clear();
	}

	private synchronized ExecutorService getOrCreatePoolExecutor() {
		if (poolExecutor == null || poolExecutor.isShutdown()) {
			poolExecutor = Executors.newSingleThreadExecutor(r -> {
				final Thread t = new Thread(r, "beatoraja-arena-pool");
				t.setDaemon(true);
				return t;
			});
		}
		return poolExecutor;
	}

	private synchronized void shutdownPoolExecutor() {
		if (poolExecutor != null) {
			poolExecutor.shutdownNow();
			poolExecutor = null;
		}
	}

	public boolean isLoadingPool() {
		return loadingPool;
	}

	public boolean isLeaveConfirmArmed() {
		return leaveConfirmArmedUntilMonoMs > 0L && monoClockMs.getAsLong() <= leaveConfirmArmedUntilMonoMs;
	}

	public ArenaSession getSession() {
		return session;
	}

	public void configureOnlineEndpoint(String baseUrl, String bearerToken, String handle) {
		this.riceIrBaseUrl = baseUrl == null ? "" : baseUrl.trim();
		this.riceIrBearerToken = bearerToken == null ? "" : bearerToken.trim();
		this.riceIrHandle = handle == null ? "" : handle.trim();
	}

	/**
	 * Opens the Arena Hub directly inside the player's current {@code MusicSelectSkin} via
	 * {@link ModHostContext#enterSelectBarSession}. Blocked if not on {@code MUSICSELECT} or
	 * already inside an active Arena match.
	 */
	public boolean openHub() {
		if (!enabled || host == null || session == null) {
			return false;
		}
		if (session.isInMatch()) {
			return false;
		}
		if (host.getCurrentStateType() != MainStateType.MUSICSELECT) {
			return false;
		}
		host.closeInGameMenu();
		transportGeneration.incrementAndGet();
		loadingPool = false;
		loadingLabel = "";
		leaveConfirmArmedUntilMonoMs = 0L;
		closeTransport();
		session.enterHub();
		if (!riceIrBaseUrl.isEmpty()) {
			refreshOnlineRoomsAsync();
		}
		return enterOrUpdateSelectBars("ARENA / HUB", buildHubBars());
	}

	/**
	 * Opens a Local 4P Arena match without blocking the render thread (#general #1422):
	 * enters a cancellable {@code ARENA / LOADING} bar view immediately, loads the 7K song pool on a
	 * background worker with {@code requireReadable=false} (zero per-song archive decompression), and
	 * commits the Lobby strictly if the request generation is still live.
	 */
	public boolean startQuickLocalMatch() {
		if (!enabled || host == null || session == null) {
			return false;
		}
		if (session.isInMatch() || host.getCurrentStateType() != MainStateType.MUSICSELECT) {
			return false;
		}
		host.closeInGameMenu();
		final long gen = transportGeneration.incrementAndGet();
		closeTransport();
		leaveConfirmArmedUntilMonoMs = 0L;
		loadingPool = true;
		loadingLabel = "Preparing Local 4P Arena (" + preferredMode.wireName() + ")...";
		session.enterHub();
		final boolean entered = enterOrUpdateSelectBars("ARENA / LOADING", buildLoadingBars(loadingLabel));
		if (!entered) {
			loadingPool = false;
			loadingLabel = "";
			return false;
		}
		final ArenaMode targetMode = preferredMode;
		final ArenaPlayPolicy targetPolicy = currentPlayPolicy();
		final String playerName = resolveDisplayName();
		loadCandidatePoolAsync(gen, false, pool -> {
			if (!enabled || transportGeneration.get() != gen || !loadingPool) {
				return;
			}
			loadingPool = false;
			loadingLabel = "";
			final LocalBotArenaTransport local = new LocalBotArenaTransport(
					session, localHandle, playerName, System.nanoTime(), targetPolicy, null);
			this.transportRef.set(local);
			local.createRoom("LOCAL 4P ARENA", targetMode, "ALL", pool).join();
			enterOrUpdateSelectBars("ARENA / LOBBY", buildLobbyBars(session.snapshot()));
		});
		return true;
	}

	public void leaveArenaCleanly() {
		transportGeneration.incrementAndGet();
		loadingPool = false;
		loadingLabel = "";
		waitingEnteredMonoMs = Long.MIN_VALUE;
		leaveConfirmArmedUntilMonoMs = 0L;
		browseArchiveCache.clear();
		final boolean wasSeatedOnline = session != null && session.isInMatch() && session.isLocalSeated();
		final ArenaSessionTransport tr = transportRef.getAndSet(null);
		if (tr instanceof RiceIrArenaTransport online) {
			if (wasSeatedOnline && !online.getActiveRoomCode().isEmpty()) {
				// Explicit leave / ESC / disable: asynchronously fire POST /leave at most once
				// without blocking the render thread or letting late replies clobber a new room (#1483).
				online.dispatchRemoteLeaveOnce();
			} else {
				online.close();
			}
		} else if (tr != null) {
			try {
				tr.close();
			} catch (Exception ignored) {
			}
		}
		if (session != null && session.isActive()) {
			session.leaveMatch();
		}
		if (host != null) {
			host.cancelShortTextInput(MOD_ID);
			host.clearPlayIsolationPolicy(MOD_ID);
			host.exitSelectBarSession(MOD_ID);
		}
		lastSingleSongIrSummary = "N/A";
	}

	// ---- ModSelectBarHandler (Universal Select-Skin Runtime Adapter) ----

	@Override
	public boolean onConfirm(Bar selectedBar) {
		if (selectedBar == null || session == null || !session.isActive()) {
			return false;
		}
		if (selectedBar instanceof ModActionBar act) {
			return handleActionBarConfirm(act.getActionId(), act.getPayload());
		}
		if (selectedBar instanceof ModSongBar songBar && session.getPhase() == ArenaPhase.PICK) {
			final ArenaModels.ArenaCandidate cand = session.getCandidatePool().findByKey(songBar.getEntryKey());
			if (cand == null) {
				host.showMessage("Chart unavailable in current common pool", Color.ORANGE, 3000);
				return true;
			}
			final ArenaModels.ArenaCandidate resolved = cand.localPath() != null
					? ArenaCandidatePool.resolvePlayableCandidate(cand)
					: cand;
			if (resolved == null) {
				host.showMessage("Chart file missing or changed on disk; pick rejected", Color.RED, 3500);
				return true;
			}
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				tr.submitBlindPick(resolved);
			} else {
				session.selectLocalCandidate(resolved);
				session.lockLocalPick(session.getMatchId());
			}
			refreshSelectBarsForPhase();
			return true;
		}
		return true;
	}

	@Override
	public boolean onBack() {
		if (host != null && host.isShortTextInputActive()) {
			host.cancelShortTextInput(MOD_ID);
			return true;
		}
		if (loadingPool) {
			leaveArenaCleanly();
			return true;
		}
		if (session == null || !session.isActive()) {
			return false;
		}
		final ArenaPhase phase = session.getPhase();
		if (phase == ArenaPhase.HUB) {
			leaveArenaCleanly();
			return true;
		}
		if (phase == ArenaPhase.PICK && session.cancelLocalPick(session.getMatchId())) {
			refreshSelectBarsForPhase();
			return true;
		}
		if (session.snapshot().online() && (phase == ArenaPhase.PLAY || phase == ArenaPhase.RESULT)) {
			return handleOnlineMidMatchLeaveRequest();
		}
		leaveArenaCleanly();
		return true;
	}

	@Override
	public boolean onEscape() {
		if (host != null && host.isShortTextInputActive()) {
			host.cancelShortTextInput(MOD_ID);
			return true;
		}
		if (loadingPool) {
			leaveArenaCleanly();
			return true;
		}
		if (session != null && session.isActive() && session.snapshot().online()
				&& (session.getPhase() == ArenaPhase.PLAY || session.getPhase() == ArenaPhase.RESULT)) {
			return handleOnlineMidMatchLeaveRequest();
		}
		return false;
	}

	@Override
	public void onRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
		if (!enabled || session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		final String hint = loadingPool
				? ("LOADING: " + loadingLabel)
				: (snap.statusBanner().isEmpty()
						? (snap.online() ? "ONLINE" : "LOCAL")
						: snap.statusBanner());
		overlay.renderSelectStrip(batch, width, height, snap, overlayPolarity, selectStripMode, hint);
	}

	// ---- ModLifecycleListener (Decide / Play / Result Skin-Native Hooks) ----

	@Override
	public void onHostTick() {
		if (!enabled || session == null || !session.isActive()) {
			return;
		}
		final ArenaSessionTransport tr = transportRef.get();
		if (tr != null) {
			tr.tick();
		} else {
			session.tick();
		}
	}

	@Override
	public void onChartLoadFailed(String reason) {
		if (session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() == ArenaPhase.LOADING || snap.phase() == ArenaPhase.PLAY || snap.phase() == ArenaPhase.WAIT) {
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
			}
			session.onChartLoadFailed(snap.matchId(), snap.stageIndex(), snap.attemptId(), reason);
			host.clearPlayIsolationPolicy(MOD_ID);
			refreshSelectBarsForPhase();
		}
	}

	@Override
	public boolean holdDecideScreen(MusicDecide decide, long elapsedMs) {
		return session != null && session.shouldHoldDecideNow();
	}

	@Override
	public boolean onDecideInput(MusicDecide decide, boolean confirmPressed, boolean cancelPressed) {
		if (session == null || !session.isActive()) {
			return false;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() != ArenaPhase.WAIT && snap.phase() != ArenaPhase.LOADING) {
			return false;
		}
		if (cancelPressed) {
			leaveArenaCleanly();
			host.requestStateChange(MainStateType.MUSICSELECT);
			return true;
		}
		if (confirmPressed && snap.phase() == ArenaPhase.WAIT) {
			if (!session.isLocalSeated() || session.isLocalSeatTerminalForStage()) {
				return true;
			}
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				if (tr.isOnline()) {
					// #delivery #1534/#1535: Only confirm LOADED/ready after host MusicDecide launch succeeded
					// (or chart is verified locally readable), preserving the 10s prep window until user confirms.
					if (decideLaunchedMatchId != snap.matchId()
							|| decideLaunchedStage != snap.stageIndex()
							|| decideLaunchedAttempt != snap.attemptId()) {
						final ArenaModels.ArenaStageTrack track = snap.currentTrack();
						if (track == null || ArenaCandidatePool.resolvePlayableSongData(track.candidate()) == null) {
							tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
							session.onChartLoadFailed(snap.matchId(), snap.stageIndex(), snap.attemptId(), "CHART_MISSING");
							return true;
						}
					}
					session.requestOnlineChartLoadIfNeeded();
					if (session.isLocalSeatTerminalForStage()) {
						return true;
					}
				}
				tr.setReady(true);
			} else {
				session.triggerStageLoad(snap.matchId(), snap.stageIndex(), snap.attemptId());
			}
			return true;
		}
		return true;
	}

	@Override
	public void onDecideRenderOverlay(MusicDecide decide, SpriteBatch batch, float width, float height) {
		if (session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() == ArenaPhase.WAIT || snap.phase() == ArenaPhase.LOADING) {
			final long nowMono = System.nanoTime() / 1_000_000L;
			final long remSec = snap.deadlineMonoMs() > 0L
					? Math.max(0L, (snap.deadlineMonoMs() - nowMono + 999L) / 1000L) : 0L;
			overlay.renderDecideOverlay(batch, width, height, snap, remSec, overlayPolarity);
		}
	}

	@Override
	public void onPlayTelemetry(BMSPlayer player, PlayTelemetrySnapshot t) {
		if (session == null || !session.isActive() || session.getPhase() != ArenaPhase.PLAY) {
			return;
		}
		lastTelemetrySeq++;
		final ArenaModels.ArenaLiveTelemetry live = new ArenaModels.ArenaLiveTelemetry(
				t.exScore(), t.judgedNotes(), t.totalNotes(), t.bp(), t.combo(),
				t.gaugeType(), t.gaugePct(), t.alive(), t.finished(), false, lastTelemetrySeq);
		final ArenaSessionTransport tr = transportRef.get();
		if (tr != null) {
			tr.sendLiveProgress(live);
		} else {
			final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
			session.updateSeatTelemetry(snap.matchId(), snap.stageIndex(), snap.localSeatIndex(), live);
		}
	}

	@Override
	public void onPlayRenderOverlay(
			BMSPlayer player, PlaySkin skin, PlaySkinLayoutMetrics layout, SpriteBatch batch, float width, float height) {
		if (session == null || !session.isActive() || session.getPhase() != ArenaPhase.PLAY) {
			return;
		}
		overlay.renderPlayHudOverlay(batch, width, height, layout, session.snapshot(), overlayPolarity);
	}

	@Override
	public boolean onPlayCompleted(BMSPlayer player, PlayCompletionEvent event) {
		if (session == null || !session.isActive() || !session.isLocalSeated()
				|| !event.policy().ownerModId().equals(MOD_ID)) {
			return false;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() != ArenaPhase.PLAY) {
			return false;
		}
		// #general #1422: Local Arena allows aborting mid-song directly (long-press ESC / menu abort)
		// without forcing the player through Result -> next stage. Natural gauge failure still settles.
		if (!snap.online() && event.outcome() == PlayOutcome.ABORTED) {
			leaveArenaCleanly();
			host.showMessage("Local Arena aborted", Color.LIGHT_GRAY, 2500);
			host.requestStateChange(MainStateType.MUSICSELECT);
			return true;
		}
		final boolean manualAbort = event.outcome() == PlayOutcome.ABORTED;
		final boolean forfeited = manualAbort
				|| event.outcome() == PlayOutcome.NO_SCORE
				|| event.outcome() == PlayOutcome.FAILED;
		// In Online Arena, long-press ESC kills ONLY this stage (0 EX, DEAD/FORFEITED) while keeping
		// the player seated in the room to wait for others and continue subsequent stages (#general #1422).
		final int submittedEx = (snap.online() && manualAbort) ? 0 : event.exScore();
		final ArenaMatchRules.SeatStageInput localInput = new ArenaMatchRules.SeatStageInput(
				snap.localSeatIndex(),
				submittedEx,
				event.bp(),
				Math.max(1, event.totalNotes()),
				forfeited,
				false);
		lastSingleSongIrSummary = (!forfeited && allowSingleSongIr && event.score() != null)
				? "ELIGIBLE (CHECKED BY IR GATE)"
				: (manualAbort
						? "STAGE FAILED (ABORTED) - WAITING FOR OTHER PLAYERS"
						: "SKIPPED (FORFEIT / POLICY)");
		waitingEnteredMonoMs = monoClockMs.getAsLong();
		leaveConfirmArmedUntilMonoMs = 0L;
		if (snap.online() && forfeited) {
			session.markLocalStageForfeited(snap.matchId(), snap.stageIndex(), snap.attemptId());
		}
		final ArenaSessionTransport tr = transportRef.get();
		if (tr != null) {
			tr.submitStageFinish(localInput, Math.max(1, event.totalNotes()), event.gaugeType(), !forfeited && event.alive());
		} else {
			session.settleCurrentStage(snap.matchId(), snap.stageIndex(), snap.attemptId(),
					Math.max(1, event.totalNotes()), List.of(localInput));
		}
		if (event.score() != null) {
			host.requestStateChange(MainStateType.RESULT);
		} else {
			host.requestStateChange(MainStateType.MUSICSELECT);
			refreshSelectBarsForPhase();
		}
		return true;
	}

	@Override
	public boolean holdResultScreen(MusicResult result, long elapsedMs) {
		if (!enabled || session == null || !session.isActive()) {
			return false;
		}
		final ArenaPhase phase = session.getPhase();
		return phase == ArenaPhase.PLAY || phase == ArenaPhase.RESULT || phase == ArenaPhase.FINAL;
	}

	@Override
	public void onResultRenderOverlay(MusicResult result, SpriteBatch batch, float width, float height) {
		if (session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() == ArenaPhase.PLAY || snap.phase() == ArenaPhase.RESULT || snap.phase() == ArenaPhase.FINAL) {
			final long nowMono = monoClockMs.getAsLong();
			final long remSec = snap.deadlineMonoMs() > 0L
					? Math.max(0L, (snap.deadlineMonoMs() - nowMono + 999L) / 1000L) : 0L;
			final String statusLine;
			if (isLeaveConfirmArmed()) {
				statusLine = "PRESS ESC AGAIN TO LEAVE & FORFEIT ENTIRE MATCH (0 PTS ALL STAGES)";
			} else if (snap.phase() == ArenaPhase.PLAY) {
				statusLine = "WAITING FOR OTHER PLAYERS... (" + lastSingleSongIrSummary + ")";
			} else {
				statusLine = lastSingleSongIrSummary;
			}
			overlay.renderResultOverlay(batch, width, height, snap, statusLine, remSec, overlayPolarity);
		}
	}

	@Override
	public boolean onResultInput(MusicResult result, boolean confirmPressed, boolean cancelPressed) {
		if (session == null || !session.isActive()) {
			return false;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() != ArenaPhase.PLAY && snap.phase() != ArenaPhase.RESULT && snap.phase() != ArenaPhase.FINAL) {
			return false;
		}
		if (cancelPressed) {
			if (snap.online() && (snap.phase() == ArenaPhase.PLAY || snap.phase() == ArenaPhase.RESULT)) {
				return handleOnlineMidMatchLeaveRequest();
			}
			final long nowMono = monoClockMs.getAsLong();
			if (waitingEnteredMonoMs != Long.MIN_VALUE && (nowMono - waitingEnteredMonoMs) < ESC_BLEED_GUARD_MS) {
				return true;
			}
			leaveArenaCleanly();
			host.requestStateChange(MainStateType.MUSICSELECT);
			return true;
		}
		if (snap.phase() == ArenaPhase.PLAY) {
			// Local player finished/died early while others are still PLAYING: consume confirm so Result
			// never falls through to stock fadeout/retry while awaiting server settlement (#1530).
			leaveConfirmArmedUntilMonoMs = 0L;
			return confirmPressed;
		}
		if (confirmPressed) {
			leaveConfirmArmedUntilMonoMs = 0L;
			final ArenaSessionTransport tr = transportRef.get();
			if (snap.phase() == ArenaPhase.RESULT) {
				if (tr != null) {
					tr.advanceStage();
				} else {
					session.advanceFromResult(snap.matchId(), snap.stageIndex(), snap.attemptId());
				}
			} else if (snap.phase() == ArenaPhase.FINAL) {
				if (tr != null) {
					tr.requestRematch();
				} else {
					session.rematchSameRoom();
				}
				host.requestStateChange(MainStateType.MUSICSELECT);
				refreshSelectBarsForPhase();
			}
			return true;
		}
		return false;
	}

	/**
	 * Guards against held-ESC bleed-through after mid-song abort and requires a second explicit
	 * confirmation before abandoning an active Online Arena match (full-match 0-pt forfeit).
	 */
	private boolean handleOnlineMidMatchLeaveRequest() {
		final long nowMono = monoClockMs.getAsLong();
		if (waitingEnteredMonoMs != Long.MIN_VALUE && (nowMono - waitingEnteredMonoMs) < ESC_BLEED_GUARD_MS) {
			return true;
		}
		if (nowMono > leaveConfirmArmedUntilMonoMs) {
			leaveConfirmArmedUntilMonoMs = nowMono + LEAVE_CONFIRM_WINDOW_MS;
			if (host != null) {
				host.showMessage("Press ESC again to LEAVE Arena (all stages become 0 pts / 0 EX)", Color.ORANGE, 4000);
			}
			if (host != null && host.isSelectBarSessionActive(MOD_ID)) {
				refreshSelectBarsForPhase();
			}
			return true;
		}
		leaveConfirmArmedUntilMonoMs = 0L;
		if (session != null && session.isActive() && session.isLocalSeated()) {
			session.markSeatAbandonedMatch(session.getMatchId(), session.getLocalSeatIndex());
		}
		leaveArenaCleanly();
		if (host != null) {
			host.requestStateChange(MainStateType.MUSICSELECT);
		}
		return true;
	}

	// ---- Internal Session Hooks & Bar Builders ----

	private final class SessionHooks implements ArenaSession.Hooks {
		@Override
		public void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track) {
			if (session == null || !session.isLocalSeated() || session.isLocalSeatTerminalForStage()) {
				return;
			}
			final ArenaSessionTransport tr = transportRef.get();
			if (track == null || track.candidate() == null || track.candidate().songData() == null) {
				if (tr != null && tr.isOnline()) {
					tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
				}
				session.onChartLoadFailed(matchId, stageIndex, attemptId, "CHART_MISSING");
				return;
			}
			final ArenaModels.ArenaCandidate cand = track.candidate();
			if (ArenaCandidatePool.resolvePlayableSongData(cand) == null) {
				if (tr != null && tr.isOnline()) {
					tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
				}
				if (cand.localPath() != null) {
					session.onChartHashChanged(matchId, stageIndex, attemptId);
				} else {
					session.onChartLoadFailed(matchId, stageIndex, attemptId, "CHART_UNREADABLE");
				}
				return;
			}
			if (tr != null) {
				if (tr.isOnline()) {
					session.markLocalChartLoaded(matchId, stageIndex, attemptId);
				}
				tr.reportLoadState(ArenaSeatPlayState.LOADED);
			} else {
				session.onChartLoaded(matchId, stageIndex, attemptId);
			}
		}

		@Override
		public void onStartPlay(
				long matchId,
				int stageIndex,
				int attemptId,
				ArenaModels.ArenaStageTrack track,
				ArenaPlayContext playContext) {
			if (host == null || track == null || track.candidate() == null || track.candidate().songData() == null) {
				return;
			}
			final long gen = transportGeneration.get();
			postGuardedOnRenderThread(gen, () -> {
				if (session == null || !session.isActive()
						|| session.getMatchId() != matchId || session.getStageIndex() != stageIndex) {
					return;
				}
				final SongData playableSong = ArenaCandidatePool.resolvePlayableSongData(track.candidate());
				if (playableSong == null) {
					final ArenaSessionTransport tr = transportRef.get();
					if (tr != null && tr.isOnline()) {
						tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
					}
					session.onChartLoadFailed(matchId, stageIndex, attemptId, "CHART_UNREADABLE");
					return;
				}
				lastTelemetrySeq = 0L;
				final boolean seated = session.isLocalSeated();
				final ModPlayIsolationPolicy policy = ModPlayIsolationPolicy.isolated(
						MOD_ID,
						"m" + matchId + "_s" + stageIndex + "_a" + attemptId,
						playContext.expectedChartKey(),
						seated,
						seated && playContext.allowEligibleHumanIrUpload(),
						true);
				host.launchIsolatedPlay(playableSong, policy, false);
			});
		}

		@Override
		public void onAdvanceScreen(ArenaPhase newPhase, long matchId, int stageIndex) {
			if (host == null) {
				return;
			}
			final long gen = transportGeneration.get();
			postGuardedOnRenderThread(gen, () -> {
				if (session == null || !session.isActive() || session.getMatchId() != matchId) {
					return;
				}
				if (newPhase == ArenaPhase.WAIT) {
					if (!session.isLocalSeated() || session.isLocalSeatTerminalForStage()) {
						return;
					}
					final ArenaModels.ArenaStageTrack track = session.snapshot().currentTrack();
					final ArenaSessionTransport tr = transportRef.get();
					if (track == null || track.candidate() == null || track.candidate().songData() == null) {
						if (tr != null && tr.isOnline()) {
							tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
						}
						session.onChartLoadFailed(matchId, stageIndex, session.getAttemptId(), "CHART_MISSING");
						return;
					}
					final ArenaModels.ArenaCandidate cand = track.candidate();
					final SongData playableSong = ArenaCandidatePool.resolvePlayableSongData(cand);
					if (playableSong == null) {
						if (tr != null && tr.isOnline()) {
							tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
						}
						if (cand.localPath() != null) {
							session.onChartHashChanged(matchId, stageIndex, session.getAttemptId());
						} else {
							session.onChartLoadFailed(matchId, stageIndex, session.getAttemptId(), "CHART_UNREADABLE");
						}
						return;
					}
					final ModPlayIsolationPolicy policy = ModPlayIsolationPolicy.isolated(
							MOD_ID,
							"m" + matchId + "_s" + stageIndex + "_a" + session.getAttemptId(),
							cand.identity().canonicalKey(),
							true,
							allowSingleSongIr,
							true);
					final boolean launched = host.launchIsolatedPlay(playableSong, policy, true);
					if (launched) {
						decideLaunchedMatchId = matchId;
						decideLaunchedStage = stageIndex;
						decideLaunchedAttempt = session.getAttemptId();
					} else {
						if (tr != null && tr.isOnline()) {
							tr.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
						}
						session.onChartLoadFailed(matchId, stageIndex, session.getAttemptId(), "CHART_LOAD_FAILED");
					}
				} else if (newPhase == ArenaPhase.LOBBY || newPhase == ArenaPhase.PICK || newPhase == ArenaPhase.HUB) {
					refreshSelectBarsForPhase();
				} else if (newPhase == ArenaPhase.RESULT || newPhase == ArenaPhase.FINAL) {
					leaveConfirmArmedUntilMonoMs = 0L;
					// If player is waiting inside MusicSelect (e.g. aborted during PRELOAD/READY with null score),
					// update the Select session immediately to show Stage Result / Final Standings.
					if (host.isSelectBarSessionActive(MOD_ID) || host.getCurrentStateType() == MainStateType.MUSICSELECT) {
						refreshSelectBarsForPhase();
					}
				}
			});
		}

		@Override
		public void onRestorePreArenaState() {
			if (host == null) {
				return;
			}
			host.postToRenderThread(MOD_ID, () -> {
				if (session == null || !session.isActive()) {
					host.clearPlayIsolationPolicy(MOD_ID);
					host.exitSelectBarSession(MOD_ID);
				}
			});
		}

		@Override
		public void onRecoveryNotice(String message) {
			if (host == null) {
				return;
			}
			final long gen = transportGeneration.get();
			postGuardedOnRenderThread(gen, () -> host.showMessage("Arena: " + message, Color.ORANGE, 4000));
		}
	}

	private void postGuardedOnRenderThread(long expectedGeneration, Runnable action) {
		if (host == null || action == null) {
			return;
		}
		host.postToRenderThread(MOD_ID, () -> {
			if (!enabled || transportGeneration.get() != expectedGeneration) {
				return;
			}
			action.run();
		});
	}

	private boolean handleActionBarConfirm(String actionId, String payload) {
		if ("cancel_loading".equals(actionId)) {
			leaveArenaCleanly();
			return true;
		}
		if ("loading_info".equals(actionId) || "seat_info".equals(actionId) || "wait_info".equals(actionId)) {
			return true;
		}
		if ("local_match".equals(actionId)) {
			startQuickLocalMatch();
			return true;
		}
		if ("create_online".equals(actionId)) {
			if (riceIrBaseUrl.isEmpty()) {
				host.showMessage("Configure Rice IR URL to create online rooms", Color.ORANGE, 3500);
				return true;
			}
			final long gen = transportGeneration.incrementAndGet();
			closeTransport();
			leaveConfirmArmedUntilMonoMs = 0L;
			loadingPool = true;
			loadingLabel = "Preparing Online Room (" + preferredMode.wireName() + ")...";
			enterOrUpdateSelectBars("ARENA / LOADING", buildLoadingBars(loadingLabel));
			final String roomTitle = resolveDisplayName() + " Arena";
			final ArenaMode targetMode = preferredMode;
			loadCandidatePoolAsync(gen, false, pool -> {
				if (!enabled || transportGeneration.get() != gen || !loadingPool) {
					return;
				}
				loadingPool = false;
				loadingLabel = "";
				final RiceIrArenaTransport online = new RiceIrArenaTransport(session, riceIrBaseUrl, riceIrBearerToken, riceIrHandle);
				this.transportRef.set(online);
				online.createRoom(roomTitle, targetMode, "ALL", pool)
						.thenCompose(v -> transportGeneration.get() == gen ? online.syncLibrary(pool) : java.util.concurrent.CompletableFuture.completedFuture(List.of()))
						.whenComplete((v, err) -> postGuardedOnRenderThread(gen, () -> {
							if (err != null) {
								host.showMessage("Arena create failed: " + RiceIrArenaTransport.redactSecrets(String.valueOf(err.getMessage())), Color.RED, 4000);
								refreshSelectBarsForPhase();
							} else {
								refreshSelectBarsForPhase();
							}
						}));
			});
			return true;
		}
		if ("join_online".equals(actionId) && !payload.isEmpty()) {
			joinOnlineRoom(payload);
			return true;
		}
		if ("join_code".equals(actionId)) {
			if (riceIrBaseUrl.isEmpty()) {
				host.showMessage("Configure Rice IR URL to join rooms by code", Color.ORANGE, 3500);
				return true;
			}
			if (payload != null && !payload.isBlank()) {
				joinOnlineRoom(payload);
				return true;
			}
			final boolean opened = host.requestShortTextInput(
					MOD_ID,
					"Join Arena Room by Code",
					"Enter room code (4-12 letters/digits)",
					"",
					12,
					this::joinOnlineRoom,
					null);
			if (!opened) {
				host.showMessage("Unable to open room code input", Color.ORANGE, 3000);
			}
			return true;
		}
		if ("refresh_rooms".equals(actionId)) {
			refreshOnlineRoomsAsync();
			return true;
		}
		if ("ready".equals(actionId)) {
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				tr.setReady(true);
			} else {
				session.beginPick(session.getMatchId());
			}
			refreshSelectBarsForPhase();
			return true;
		}
		if ("advance_stage".equals(actionId)) {
			final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
			final ArenaSessionTransport tr = transportRef.get();
			if (snap.phase() == ArenaPhase.RESULT) {
				if (tr != null) {
					tr.advanceStage();
				} else {
					session.advanceFromResult(snap.matchId(), snap.stageIndex(), snap.attemptId());
				}
			} else if (snap.phase() == ArenaPhase.FINAL) {
				if (tr != null) {
					tr.requestRematch();
				} else {
					session.rematchSameRoom();
				}
				refreshSelectBarsForPhase();
			}
			return true;
		}
		if ("cycle_mode".equals(actionId)) {
			final ArenaMode[] modes = ArenaMode.values();
			preferredMode = modes[(preferredMode.ordinal() + 1) % modes.length];
			refreshSelectBarsForPhase();
			return true;
		}
		if ("sync_library".equals(actionId)) {
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				final long gen = transportGeneration.get();
				invalidateLocalPoolCache();
				host.showMessage("Arena: refreshing song library...", Color.LIGHT_GRAY, 2000);
				loadCandidatePoolAsync(gen, true, pool -> {
					if (!enabled || transportGeneration.get() != gen || transportRef.get() != tr) {
						return;
					}
					tr.syncLibrary(pool)
							.whenComplete((v, err) -> postGuardedOnRenderThread(gen, this::refreshSelectBarsForPhase));
				});
			}
			return true;
		}
		if ("leave_forfeit".equals(actionId)) {
			handleOnlineMidMatchLeaveRequest();
			return true;
		}
		if ("leave".equals(actionId) || "back".equals(actionId)) {
			if (session != null && session.isActive() && session.snapshot().online()
					&& (session.getPhase() == ArenaPhase.PLAY || session.getPhase() == ArenaPhase.RESULT)) {
				handleOnlineMidMatchLeaveRequest();
				return true;
			}
			leaveArenaCleanly();
			return true;
		}
		return true;
	}

	private void joinOnlineRoom(String rawCode) {
		if (host == null || riceIrBaseUrl.isEmpty()) {
			return;
		}
		final String code = RiceIrArenaTransport.normalizeAndValidateCode(rawCode);
		if (code.isEmpty()) {
			host.showMessage("Invalid room code (use 4-12 letters/digits only)", Color.ORANGE, 3500);
			return;
		}
		final long gen = transportGeneration.incrementAndGet();
		closeTransport();
		leaveConfirmArmedUntilMonoMs = 0L;
		loadingPool = true;
		loadingLabel = "Joining Room " + code.toUpperCase(Locale.ROOT) + "...";
		enterOrUpdateSelectBars("ARENA / LOADING", buildLoadingBars(loadingLabel));
		loadCandidatePoolAsync(gen, false, pool -> {
			if (!enabled || transportGeneration.get() != gen || !loadingPool) {
				return;
			}
			loadingPool = false;
			loadingLabel = "";
			final RiceIrArenaTransport online = new RiceIrArenaTransport(session, riceIrBaseUrl, riceIrBearerToken, riceIrHandle);
			this.transportRef.set(online);
			online.joinRoom(code, pool)
					.thenCompose(v -> transportGeneration.get() == gen ? online.syncLibrary(pool) : java.util.concurrent.CompletableFuture.completedFuture(List.of()))
					.whenComplete((v, err) -> postGuardedOnRenderThread(gen, () -> {
						if (err != null) {
							host.showMessage("Arena join failed: " + RiceIrArenaTransport.redactSecrets(String.valueOf(err.getMessage())), Color.RED, 4000);
							refreshSelectBarsForPhase();
						} else {
							refreshSelectBarsForPhase();
						}
					}));
		});
	}

	private void refreshSelectBarsForPhase() {
		if (host == null || session == null || !session.isActive()) {
			return;
		}
		final boolean inAnyModSelect = host.isSelectBarSessionActive(MOD_ID) || host.isSelectFilterSessionActive(MOD_ID);
		if (!inAnyModSelect && host.getCurrentStateType() != MainStateType.MUSICSELECT) {
			return;
		}
		if (loadingPool) {
			enterOrUpdateSelectBars("ARENA / LOADING", buildLoadingBars(loadingLabel));
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() == ArenaPhase.PICK) {
			browseArchiveCache.clear();
			// #general #1259: Blind Pick returns to the player's normal directory tree (tables, folders,
			// all songs) with a temporary host filter hiding ineligible/missing charts.
			if (host.isSelectFilterSessionActive(MOD_ID)) {
				host.refreshSelectFilter(MOD_ID);
				return;
			}
			if (host.enterSelectFilterSession(MOD_ID, pickBrowseFilter)) {
				return;
			}
			// Fallback for minimal test stubs that do not implement BarManager directory browsing.
			final Bar[] fallbackBars = buildPickBars(snap);
			enterOrUpdateSelectBars("ARENA / BLIND PICK", fallbackBars);
			return;
		}
		final String title;
		final Bar[] bars;
		switch (snap.phase()) {
			case HUB -> {
				title = "ARENA / HUB";
				bars = buildHubBars();
			}
			case LOBBY -> {
				title = "ARENA / ROOM " + snap.roomCode();
				bars = buildLobbyBars(snap);
			}
			case PLAY -> {
				// Online player aborted/died before a ScoreData existed (e.g. PRELOAD/READY):
				// stay cleanly inside an Arena Waiting view rather than dropping to raw Music Select.
				title = "ARENA / STAGE " + Math.max(1, snap.stageIndex()) + " WAITING";
				bars = buildWaitingBars(snap);
			}
			case RESULT -> {
				title = "ARENA / STAGE " + Math.max(1, snap.stageIndex()) + " RESULT";
				bars = buildResultSelectBars(snap);
			}
			case FINAL -> {
				title = "ARENA / FINAL STANDINGS";
				bars = buildFinalSelectBars(snap);
			}
			default -> {
				return;
			}
		}
		enterOrUpdateSelectBars(title, bars);
	}

	private boolean enterOrUpdateSelectBars(String title, Bar[] bars) {
		if (host == null) {
			return false;
		}
		if (host.isSelectBarSessionActive(MOD_ID)) {
			host.updateSelectBars(MOD_ID, title, bars, 0);
			return true;
		}
		if (host.getCurrentStateType() == MainStateType.MUSICSELECT) {
			return host.enterSelectBarSession(MOD_ID, title, bars, 0, this);
		}
		return false;
	}

	/**
	 * Native directory-tree filter for Phase 04 Blind Pick (#general #1259): keeps normal tables,
	 * local folders, and all-songs navigation while hiding ineligible/missing charts and intercepting
	 * song confirmation to lock blind pick.
	 */
	private final class ArenaPickBrowseFilter implements ModSelectFilter {
		@Override
		public boolean acceptBar(Bar bar) {
			if (bar == null) {
				return false;
			}
			// Keep CommandBar (SQL/query folders such as All Songs / Favorites / custom folders) while
			// blocking courses, random-play executors, and function shortcuts (#delivery #1493).
			if (bar instanceof GradeBar || bar instanceof RandomCourseBar
					|| bar instanceof ExecutableBar) {
				return false;
			}
			return bar instanceof DirectoryBar;
		}

		@Override
		public boolean acceptSong(SongData song) {
			final ArenaModels.ArenaCandidate cand = findEligibleCandidate(song);
			return cand != null && ArenaCandidatePool.isFastBrowseCandidateReadable(cand, browseArchiveCache);
		}

		@Override
		public boolean onPickSong(SongData song) {
			if (session == null || !session.isActive() || session.getPhase() != ArenaPhase.PICK) {
				return true;
			}
			final ArenaModels.ArenaCandidate cand = findEligibleCandidate(song);
			if (cand == null) {
				if (host != null) {
					host.showMessage("Chart unavailable in current Arena pool", Color.ORANGE, 3000);
				}
				return true;
			}
			// Verify real local/archive readability & hash integrity BEFORE locking/broadcasting (#1493)
			// and bind an independent playable SongData copy (#delivery #1871/#1872).
			final ArenaModels.ArenaCandidate resolved = cand.localPath() != null
					? ArenaCandidatePool.resolvePlayableCandidate(cand)
					: cand;
			if (resolved == null) {
				if (host != null) {
					host.showMessage("Chart file missing or changed on disk; pick rejected", Color.RED, 3500);
				}
				return true;
			}
			final ArenaSessionTransport tr = transportRef.get();
			if (tr != null) {
				tr.submitBlindPick(resolved);
			} else {
				session.selectLocalCandidate(resolved);
				session.lockLocalPick(session.getMatchId());
			}
			return true;
		}

		@Override
		public boolean onBackAtRoot() {
			if (session != null && session.getPhase() == ArenaPhase.PICK
					&& session.cancelLocalPick(session.getMatchId())) {
				if (host != null) {
					host.showMessage("Arena blind pick unlocked", Color.LIGHT_GRAY, 2000);
				}
				return true;
			}
			return false;
		}

		@Override
		public boolean onEscape() {
			return ArenaMod.this.onEscape();
		}

		@Override
		public String emptyFolderLabel() {
			if (session != null && session.snapshot().online() && !session.isOnlineIntersectionKnown()) {
				return "[ ARENA: Syncing common chart intersection... ]";
			}
			return "[ ARENA: No eligible charts in this folder ]";
		}

		@Override
		public void onRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
			ArenaMod.this.onRenderOverlay(selector, batch, width, height);
		}
	}

	private ArenaModels.ArenaCandidate findEligibleCandidate(SongData song) {
		if (song == null || session == null || !session.isActive() || session.getPhase() != ArenaPhase.PICK) {
			return null;
		}
		if (session.snapshot().online() && !session.isOnlineIntersectionKnown()) {
			return null;
		}
		final ArenaCandidatePool pool = session.getCandidatePool();
		if (pool == null || pool.isEmpty()) {
			return null;
		}
		final String sha = song.getSha256();
		if (sha != null && !sha.isBlank()) {
			final ArenaModels.ArenaCandidate bySha = pool.findBySha256(sha);
			if (bySha != null) {
				return bySha;
			}
		}
		final String md5 = song.getMd5();
		if (md5 != null && !md5.isBlank()) {
			return pool.findByKey("md5:" + md5.trim().toLowerCase(Locale.ROOT));
		}
		return null;
	}

	private Bar[] buildLoadingBars(String label) {
		final String msg = (label == null || label.isBlank()) ? "Loading Arena library..." : label;
		return new Bar[] {
				ModActionBar.group("loading_info", "[ LOADING ] " + msg, ""),
				ModActionBar.action("cancel_loading", "[ CANCEL ] Return to Music Select", "")
		};
	}

	private Bar[] buildWaitingBars(ArenaModels.ArenaSessionSnapshot snap) {
		final List<Bar> bars = new ArrayList<>();
		bars.add(ModActionBar.group("wait_info",
				String.format(Locale.ROOT, "[ STAGE %02d/%02d ] STAGE FAILED (DEAD) - Waiting for other players...",
						Math.max(1, snap.stageIndex()), Math.max(1, snap.totalStages())), ""));
		for (ArenaModels.ArenaSeat s : snap.seats()) {
			final String st = s.abandonedMatch()
					? "LEFT (0 PTS ALL)"
					: (s.playState() == ArenaSeatPlayState.FORFEITED ? "DEAD / FAILED" : s.playState().name());
			final int ex = s.live() != null ? s.live().exScore() : 0;
			bars.add(ModActionBar.group("seat_info",
					"[ P" + (s.seatIndex() + 1) + " ] " + s.displayName() + " - " + st + " (EX " + ex + ")", ""));
		}
		final String leaveLabel = isLeaveConfirmArmed()
				? "[ CONFIRM LEAVE ] Click/ESC again: Forfeit ENTIRE Match (0 pts / 0 EX all stages)"
				: "[ LEAVE MATCH ] Quit Arena & Forfeit Entire Match (0 pts all stages)";
		bars.add(ModActionBar.action("leave_forfeit", leaveLabel, ""));
		return bars.toArray(new Bar[0]);
	}

	private Bar[] buildResultSelectBars(ArenaModels.ArenaSessionSnapshot snap) {
		final List<Bar> bars = new ArrayList<>();
		final ArenaMatchRules.StageSettlement st = snap.latestStageResult();
		if (st != null) {
			for (ArenaMatchRules.SeatStageOutcome o : st.bySeat()) {
				final ArenaModels.ArenaSeat seat = snap.findSeat(o.seatIndex());
				final String name = seat != null ? seat.displayName() : ("P" + (o.seatIndex() + 1));
				final String tag = (seat != null && seat.abandonedMatch()) ? " [LEFT 0]" : (o.forfeited() ? " [DEAD]" : "");
				bars.add(ModActionBar.group("seat_info",
						String.format(Locale.ROOT, "[ #%d P%d ] %s  EX:%d  +%d pts%s",
								o.rank(), o.seatIndex() + 1, name, o.exScore(), o.points(), tag), ""));
			}
		}
		bars.add(ModActionBar.action("advance_stage", "[ NEXT ] Ready for Next Stage", ""));
		final String leaveLabel = isLeaveConfirmArmed()
				? "[ CONFIRM LEAVE ] Click/ESC again: Forfeit ENTIRE Match (0 pts all stages)"
				: "[ LEAVE MATCH ] Quit Arena & Forfeit Entire Match (0 pts all stages)";
		bars.add(ModActionBar.action("leave_forfeit", leaveLabel, ""));
		return bars.toArray(new Bar[0]);
	}

	private Bar[] buildFinalSelectBars(ArenaModels.ArenaSessionSnapshot snap) {
		final List<Bar> bars = new ArrayList<>();
		for (ArenaMatchRules.StandingRow r : snap.standings()) {
			final ArenaModels.ArenaSeat seat = snap.findSeat(r.seatIndex());
			final String name = seat != null ? seat.displayName() : ("P" + (r.seatIndex() + 1));
			final String tag = (seat != null && seat.abandonedMatch()) ? " [LEFT 0]" : "";
			bars.add(ModActionBar.group("seat_info",
					String.format(Locale.ROOT, "[ #%d P%d ] %s  PTS:%d  EX:%d  BP:%d%s",
							r.rank(), r.seatIndex() + 1, name, r.totalPoints(), r.totalEx(), r.totalBp(), tag), ""));
		}
		bars.add(ModActionBar.action("advance_stage", "[ REMATCH ] Play Another Match", ""));
		bars.add(ModActionBar.action("leave", "[ LEAVE ] Return to Music Select", ""));
		return bars.toArray(new Bar[0]);
	}

	private Bar[] buildHubBars() {
		final List<Bar> bars = new ArrayList<>();
		// Existing rooms use GROUP (native Folder bar style / group tint) so players visually separate
		// joinable rooms from room-creation & utility actions (ACTION -> Command/Feature bar style).
		if (!riceIrBaseUrl.isEmpty()) {
			for (ArenaModels.ArenaRoomSummary r : cachedOnlineRooms.get()) {
				final String label = String.format(Locale.ROOT, "[ %d/%d ] %s (%s - %s)",
						r.playerCount(), r.maxPlayers(), r.name(), r.mode().wireName(), r.diffRange());
				bars.add(ModActionBar.group("join_online", label, r.code()));
			}
		}
		bars.add(ModActionBar.action("local_match", "[ LOCAL ] Quick 4P Match (" + preferredMode.wireName() + ")", ""));
		if (!riceIrBaseUrl.isEmpty()) {
			bars.add(ModActionBar.action("create_online", "[ + ] Create Online Room", ""));
			bars.add(ModActionBar.action("join_code", "[ CODE ] Join Room by Code", ""));
			bars.add(ModActionBar.action("refresh_rooms", "[ REFRESH ] Refresh Online Rooms", ""));
		}
		bars.add(ModActionBar.action("cycle_mode", "[ MODE ] " + preferredMode.wireName(), ""));
		bars.add(ModActionBar.action("back", "[ BACK ] Return to Music Select", ""));
		return bars.toArray(new Bar[0]);
	}

	private Bar[] buildLobbyBars(ArenaModels.ArenaSessionSnapshot snap) {
		final List<Bar> bars = new ArrayList<>();
		for (ArenaModels.ArenaSeat s : snap.seats()) {
			bars.add(ModActionBar.group("seat_info",
					"[ P" + (s.seatIndex() + 1) + " ] " + s.displayName() + (s.ready() ? " - READY" : " - WAITING"), ""));
		}
		bars.add(ModActionBar.action("ready", "[ READY ] Start Blind Pick (" + snap.roomCode() + ")", ""));
		if (snap.online()) {
			bars.add(ModActionBar.action("sync_library", "[ SYNC ] Sync Common Chart Library", ""));
		}
		bars.add(ModActionBar.action("leave", "[ LEAVE ] Leave Room", ""));
		return bars.toArray(new Bar[0]);
	}

	private Bar[] buildPickBars(ArenaModels.ArenaSessionSnapshot snap) {
		final List<Bar> bars = new ArrayList<>();
		if (snap.online() && !session.isOnlineIntersectionKnown()) {
			bars.add(ModActionBar.action("sync_library", "[ SYNCING ] Waiting for common chart intersection...", ""));
			bars.add(ModActionBar.action("leave", "[ LEAVE ] Leave Room", ""));
			return bars.toArray(new Bar[0]);
		}
		final List<ArenaModels.ArenaCandidate> candidates = session.getCandidatePool().candidates();
		if (candidates.isEmpty()) {
			bars.add(ModActionBar.action("sync_library", "[ EMPTY ] No playable common charts in range", ""));
			bars.add(ModActionBar.action("leave", "[ LEAVE ] Leave Room", ""));
			return bars.toArray(new Bar[0]);
		}
		for (ArenaModels.ArenaCandidate c : candidates) {
			if (c.songData() != null) {
				bars.add(new ModSongBar(c.identity().canonicalKey(), c.songData()));
			} else {
				final SongData synth = new SongData();
				synth.setTitle(c.title());
				synth.setSubtitle(c.subtitle());
				synth.setArtist(c.artist());
				synth.setMode(c.modeId());
				synth.setLevel(c.level());
				synth.setNotes(c.totalNotes());
				synth.setMinbpm(c.minBpm());
				synth.setMaxbpm(c.maxBpm());
				synth.setSha256(c.identity().sha256());
				synth.setMd5(c.identity().md5());
				bars.add(new ModSongBar(c.identity().canonicalKey(), synth));
			}
		}
		bars.add(ModActionBar.action("leave", "[ LEAVE ] Cancel & Leave Room", ""));
		return bars.toArray(new Bar[0]);
	}

	private void loadCandidatePoolAsync(long expectedGen, boolean forceRefresh, Consumer<ArenaCandidatePool> onReady) {
		final ModHostContext capturedHost = this.host;
		final ExecutorService exec = getOrCreatePoolExecutor();
		exec.execute(() -> {
			if (!enabled || transportGeneration.get() != expectedGen) {
				return;
			}
			try {
				final long startEpoch;
				final ArenaCandidatePool existing;
				synchronized (poolCacheLock) {
					startEpoch = this.poolCacheEpoch;
					existing = forceRefresh ? null : this.cachedLocalPool;
				}
				final ArenaCandidatePool pool = existing != null ? existing : buildLocalCandidatePool(capturedHost);
				if (!enabled || transportGeneration.get() != expectedGen) {
					return;
				}
				if (existing == null) {
					synchronized (poolCacheLock) {
						// Only publish to cache if no DB/table invalidation or disable occurred mid-query (#delivery #1865).
						if (this.poolCacheEpoch == startEpoch && enabled) {
							this.cachedLocalPool = pool;
						}
					}
				}
				postGuardedOnRenderThread(expectedGen, () -> onReady.accept(pool));
			} catch (Throwable t) {
				postGuardedOnRenderThread(expectedGen, () -> {
					if (transportGeneration.get() != expectedGen) {
						return;
					}
					loadingPool = false;
					loadingLabel = "";
					if (host != null) {
						host.showMessage("Arena library load failed: " + t.getMessage(), Color.RED, 4000);
					}
					refreshSelectBarsForPhase();
				});
			}
		});
	}

	/**
	 * Builds the deduplicated 7K candidate index strictly in memory ({@code requireReadable=false}):
	 * zero per-song filesystem stat or archive stream decompression at room-open time (#general #1422).
	 */
	private ArenaCandidatePool buildLocalCandidatePool(ModHostContext targetHost) {
		if (targetHost == null) {
			return ArenaCandidatePool.empty();
		}
		final SongDatabaseAccessor db = targetHost.getSongDatabase();
		if (db == null) {
			return ArenaCandidatePool.empty();
		}
		final SongData[] all = db.getSongDatas("mode", "7");
		final List<SongData> list = all == null ? List.of() : List.of(all);
		final TableData[] tables = targetHost.getLoadedTables();
		final TableData firstTable = (tables != null && tables.length > 0) ? tables[0] : null;
		return ArenaCandidatePool.build(list, 7, firstTable, null, false);
	}

	private void refreshOnlineRoomsAsync() {
		if (riceIrBaseUrl.isEmpty() || session == null) {
			return;
		}
		final long gen = transportGeneration.get();
		final RiceIrArenaTransport probe = new RiceIrArenaTransport(session, riceIrBaseUrl, riceIrBearerToken, riceIrHandle);
		probe.listRooms().whenComplete((rooms, err) -> {
			probe.close();
			if (err == null && rooms != null) {
				postGuardedOnRenderThread(gen, () -> {
					if (session != null && session.isActive() && session.getPhase() == ArenaPhase.HUB) {
						cachedOnlineRooms.set(rooms);
						refreshSelectBarsForPhase();
					}
				});
			}
		});
	}

	private void closeTransport() {
		final ArenaSessionTransport tr = this.transportRef.getAndSet(null);
		if (tr != null) {
			try {
				tr.close();
			} catch (Exception ignored) {
			}
		}
	}

	private ArenaPlayPolicy currentPlayPolicy() {
		return allowSingleSongIr ? ArenaPlayPolicy.ARENA_DEFAULT : ArenaPlayPolicy.STRICT_NO_IR;
	}

	private String resolveDisplayName() {
		final PlayerConfig pc = host != null ? host.getPlayerConfig() : null;
		if (pc != null && pc.getName() != null && !pc.getName().isBlank()) {
			return pc.getName().trim();
		}
		return "PLAYER";
	}

	private ModMenuRegistry.ModStateSnapshot buildMenuSnapshot(String error) {
		final ArenaModels.ArenaSessionSnapshot snap = session != null ? session.snapshot() : null;
		final String phaseText = (snap != null && snap.active())
				? (snap.phase().name() + (snap.roomCode().isEmpty() ? "" : " - " + snap.roomCode()))
				: "IDLE";
		return new ModMenuRegistry.ModStateSnapshot(
				"r" + (snap != null ? snap.roomRevision() : 0L),
				Map.of(
						KEY_MODE, preferredMode.wireName(),
						KEY_THEME, overlayPolarity.name(),
						KEY_STRIP, selectStripMode.name(),
						KEY_IR_UPLOAD, allowSingleSongIr),
				Map.of(
						KEY_STATUS, new ModMenuRegistry.StatusValue(
								phaseText,
								snap != null && snap.active()
										? ModMenuRegistry.StatusTone.ACCENT
										: ModMenuRegistry.StatusTone.NEUTRAL)),
				error);
	}
}
