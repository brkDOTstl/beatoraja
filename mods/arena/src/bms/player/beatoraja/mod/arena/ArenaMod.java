package bms.player.beatoraja.mod.arena;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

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
import bms.player.beatoraja.mod.PlaySkinLayoutMetrics;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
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
	public static final String MOD_VERSION = "1.0.0";

	public static final String KEY_MODE = "arena.mode";
	public static final String KEY_THEME = "arena.theme";
	public static final String KEY_IR_UPLOAD = "arena.singleSongIr";
	public static final String KEY_STATUS = "arena.status";
	public static final String ACTION_OPEN_HUB = "arena.openHub";
	public static final String ACTION_QUICK_LOCAL = "arena.quickLocal";
	public static final String ACTION_LEAVE = "arena.leave";

	private ModHostContext host;
	private ArenaSession session;
	private ArenaSessionTransport transport;
	private final ArenaOverlayRenderer overlay = new ArenaOverlayRenderer();

	private ArenaMode preferredMode = ArenaMode.SCORE_4P;
	private ArenaOverlayRenderer.Polarity overlayPolarity = ArenaOverlayRenderer.Polarity.DARK_A;
	private boolean allowSingleSongIr = true;
	private boolean enabled;
	private String riceIrBaseUrl = "";
	private String riceIrBearerToken = "";
	private String riceIrHandle = "";
	private String localHandle = "local_p1";

	private final AtomicReference<List<ArenaModels.ArenaRoomSummary>> cachedOnlineRooms =
			new AtomicReference<>(List.of());
	private final AtomicLong transportGeneration = new AtomicLong(0L);
	private volatile String lastSingleSongIrSummary = "N/A";
	private long lastTelemetrySeq;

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
		this.session = new ArenaSession(() -> System.nanoTime() / 1_000_000L, new SessionHooks());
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
		leaveArenaCleanly();
		if (host != null) {
			host.removeLifecycleListener(MOD_ID);
		}
		overlay.close();
	}

	@Override
	public void onUnload() {
		onDisable();
		closeTransport();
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
		closeTransport();
		session.enterHub();
		if (!riceIrBaseUrl.isEmpty()) {
			refreshOnlineRoomsAsync();
		}
		return host.enterSelectBarSession(MOD_ID, "ARENA / HUB", buildHubBars(), 0, this);
	}

	public boolean startQuickLocalMatch() {
		if (!enabled || host == null || session == null) {
			return false;
		}
		if (session.isInMatch() || host.getCurrentStateType() != MainStateType.MUSICSELECT) {
			return false;
		}
		host.closeInGameMenu();
		transportGeneration.incrementAndGet();
		closeTransport();
		final ArenaCandidatePool pool = buildLocalCandidatePool();
		final String playerName = resolveDisplayName();
		final LocalBotArenaTransport local = new LocalBotArenaTransport(
				session, localHandle, playerName, System.nanoTime(), currentPlayPolicy(), null);
		this.transport = local;
		local.createRoom("LOCAL 4P ARENA", preferredMode, "ALL", pool).join();
		final boolean entered = host.enterSelectBarSession(
				MOD_ID, "ARENA / LOBBY", buildLobbyBars(session.snapshot()), 0, this);
		return entered;
	}

	public void leaveArenaCleanly() {
		transportGeneration.incrementAndGet();
		closeTransport();
		if (session != null && session.isActive()) {
			session.leaveMatch();
		}
		if (host != null) {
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
			if (transport != null) {
				transport.submitBlindPick(cand);
			} else {
				session.selectLocalCandidate(cand);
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
		leaveArenaCleanly();
		return true;
	}

	@Override
	public boolean onEscape() {
		if (host != null && host.isShortTextInputActive()) {
			host.cancelShortTextInput(MOD_ID);
			return true;
		}
		return false;
	}

	@Override
	public void onRenderOverlay(MusicSelector selector, SpriteBatch batch, float width, float height) {
		if (!enabled || session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		final String hint = snap.statusBanner().isEmpty()
				? (snap.online() ? "ONLINE" : "LOCAL")
				: snap.statusBanner();
		overlay.renderSelectStrip(batch, width, height, snap, overlayPolarity, hint);
	}

	// ---- ModLifecycleListener (Decide / Play / Result Skin-Native Hooks) ----

	@Override
	public void onHostTick() {
		if (!enabled || session == null || !session.isActive()) {
			return;
		}
		if (transport != null) {
			transport.tick();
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
			if (transport != null) {
				transport.reportLoadState(ArenaSeatPlayState.LOAD_FAILED);
			}
			session.onChartLoadFailed(snap.matchId(), snap.stageIndex(), snap.attemptId(), reason);
			host.clearPlayIsolationPolicy(MOD_ID);
			refreshSelectBarsForPhase();
		}
	}

	@Override
	public boolean holdDecideScreen(MusicDecide decide, long elapsedMs) {
		if (session == null || !session.isActive()) {
			return false;
		}
		final ArenaPhase ph = session.getPhase();
		return ph == ArenaPhase.WAIT || ph == ArenaPhase.LOADING;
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
			if (transport != null) {
				transport.setReady(true);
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
		if (transport != null) {
			transport.sendLiveProgress(live);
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
		final boolean forfeited = event.outcome() == PlayOutcome.ABORTED
				|| event.outcome() == PlayOutcome.NO_SCORE
				|| event.outcome() == PlayOutcome.FAILED;
		final ArenaMatchRules.SeatStageInput localInput = new ArenaMatchRules.SeatStageInput(
				snap.localSeatIndex(),
				event.exScore(),
				event.bp(),
				Math.max(1, event.totalNotes()),
				forfeited,
				false);
		lastSingleSongIrSummary = (!forfeited && allowSingleSongIr && event.score() != null)
				? "ELIGIBLE (CHECKED BY IR GATE)"
				: "SKIPPED (FORFEIT / POLICY)";
		if (transport != null) {
			transport.submitStageFinish(localInput, Math.max(1, event.totalNotes()), event.gaugeType(), event.alive());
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
	public void onResultRenderOverlay(MusicResult result, SpriteBatch batch, float width, float height) {
		if (session == null || !session.isActive()) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() == ArenaPhase.RESULT || snap.phase() == ArenaPhase.FINAL) {
			final long nowMono = System.nanoTime() / 1_000_000L;
			final long remSec = snap.deadlineMonoMs() > 0L
					? Math.max(0L, (snap.deadlineMonoMs() - nowMono + 999L) / 1000L) : 0L;
			overlay.renderResultOverlay(batch, width, height, snap, lastSingleSongIrSummary, remSec, overlayPolarity);
		}
	}

	@Override
	public boolean onResultInput(MusicResult result, boolean confirmPressed, boolean cancelPressed) {
		if (session == null || !session.isActive()) {
			return false;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.phase() != ArenaPhase.RESULT && snap.phase() != ArenaPhase.FINAL) {
			return false;
		}
		if (cancelPressed) {
			leaveArenaCleanly();
			host.requestStateChange(MainStateType.MUSICSELECT);
			return true;
		}
		if (confirmPressed) {
			if (snap.phase() == ArenaPhase.RESULT) {
				if (transport != null) {
					transport.advanceStage();
				} else {
					session.advanceFromResult(snap.matchId(), snap.stageIndex(), snap.attemptId());
				}
			} else if (snap.phase() == ArenaPhase.FINAL) {
				if (transport != null) {
					transport.requestRematch();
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

	// ---- Internal Session Hooks & Bar Builders ----

	private final class SessionHooks implements ArenaSession.Hooks {
		@Override
		public void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track) {
			if (track == null || track.candidate() == null) {
				session.onChartLoadFailed(matchId, stageIndex, attemptId, "CHART_MISSING");
				return;
			}
			final ArenaModels.ArenaCandidate cand = track.candidate();
			if (cand.localPath() != null && !ArenaCandidatePool.verifyCandidateReadableAndUnchanged(cand)) {
				session.onChartHashChanged(matchId, stageIndex, attemptId);
				return;
			}
			if (transport != null) {
				transport.reportLoadState(ArenaSeatPlayState.LOADED);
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
				lastTelemetrySeq = 0L;
				final boolean seated = session.isLocalSeated();
				final ModPlayIsolationPolicy policy = ModPlayIsolationPolicy.isolated(
						MOD_ID,
						"m" + matchId + "_s" + stageIndex + "_a" + attemptId,
						playContext.expectedChartKey(),
						seated,
						seated && playContext.allowEligibleHumanIrUpload(),
						true);
				host.launchIsolatedPlay(track.candidate().songData(), policy, false);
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
					final ArenaModels.ArenaStageTrack track = session.snapshot().currentTrack();
					if (track != null && track.candidate() != null && track.candidate().songData() != null) {
						final boolean seated = session.isLocalSeated();
						final ModPlayIsolationPolicy policy = ModPlayIsolationPolicy.isolated(
								MOD_ID,
								"m" + matchId + "_s" + stageIndex + "_a" + session.getAttemptId(),
								track.candidate().identity().canonicalKey(),
								seated,
								seated && allowSingleSongIr,
								true);
						host.launchIsolatedPlay(track.candidate().songData(), policy, true);
					}
				} else if (newPhase == ArenaPhase.LOBBY || newPhase == ArenaPhase.PICK || newPhase == ArenaPhase.HUB) {
					refreshSelectBarsForPhase();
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
			final ArenaCandidatePool pool = buildLocalCandidatePool();
			final RiceIrArenaTransport online = new RiceIrArenaTransport(session, riceIrBaseUrl, riceIrBearerToken, riceIrHandle);
			this.transport = online;
			online.createRoom(resolveDisplayName() + " Arena", preferredMode, "ALL", pool)
					.thenCompose(v -> transportGeneration.get() == gen ? online.syncLibrary(pool) : java.util.concurrent.CompletableFuture.completedFuture(List.of()))
					.whenComplete((v, err) -> postGuardedOnRenderThread(gen, () -> {
						if (err != null) {
							host.showMessage("Arena create failed: " + RiceIrArenaTransport.redactSecrets(String.valueOf(err.getMessage())), Color.RED, 4000);
						} else {
							refreshSelectBarsForPhase();
						}
					}));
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
			if (transport != null) {
				transport.setReady(true);
			} else {
				session.beginPick(session.getMatchId());
			}
			refreshSelectBarsForPhase();
			return true;
		}
		if ("cycle_mode".equals(actionId)) {
			final ArenaMode[] modes = ArenaMode.values();
			preferredMode = modes[(preferredMode.ordinal() + 1) % modes.length];
			refreshSelectBarsForPhase();
			return true;
		}
		if ("sync_library".equals(actionId)) {
			if (transport != null) {
				final long gen = transportGeneration.get();
				transport.syncLibrary(buildLocalCandidatePool())
						.whenComplete((v, err) -> postGuardedOnRenderThread(gen, this::refreshSelectBarsForPhase));
			}
			return true;
		}
		if ("leave".equals(actionId) || "back".equals(actionId)) {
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
		final ArenaCandidatePool pool = buildLocalCandidatePool();
		final RiceIrArenaTransport online = new RiceIrArenaTransport(session, riceIrBaseUrl, riceIrBearerToken, riceIrHandle);
		this.transport = online;
		online.joinRoom(code, pool)
				.thenCompose(v -> transportGeneration.get() == gen ? online.syncLibrary(pool) : java.util.concurrent.CompletableFuture.completedFuture(List.of()))
				.whenComplete((v, err) -> postGuardedOnRenderThread(gen, () -> {
					if (err != null) {
						host.showMessage("Arena join failed: " + RiceIrArenaTransport.redactSecrets(String.valueOf(err.getMessage())), Color.RED, 4000);
					} else {
						refreshSelectBarsForPhase();
					}
				}));
	}

	private void refreshSelectBarsForPhase() {
		if (host == null || session == null || !session.isActive()) {
			return;
		}
		if (!host.isSelectBarSessionActive(MOD_ID) && host.getCurrentStateType() != MainStateType.MUSICSELECT) {
			return;
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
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
			case PICK -> {
				title = "ARENA / BLIND PICK";
				bars = buildPickBars(snap);
			}
			default -> {
				return;
			}
		}
		if (host.isSelectBarSessionActive(MOD_ID)) {
			host.updateSelectBars(MOD_ID, title, bars, 0);
		} else if (host.getCurrentStateType() == MainStateType.MUSICSELECT) {
			host.enterSelectBarSession(MOD_ID, title, bars, 0, this);
		}
	}

	private Bar[] buildHubBars() {
		final List<Bar> bars = new ArrayList<>();
		// Existing rooms use GROUP (native Folder bar style / group tint) so players visually separate
		// joinable rooms from room-creation & utility actions (ACTION -> Command/Feature bar style).
		if (!riceIrBaseUrl.isEmpty()) {
			for (ArenaModels.ArenaRoomSummary r : cachedOnlineRooms.get()) {
				final String label = String.format(Locale.ROOT, "[ %d/%d ] %s (%s · %s)",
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
					"[ P" + (s.seatIndex() + 1) + " ] " + s.displayName() + (s.ready() ? " · READY" : " · WAITING"), ""));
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

	private ArenaCandidatePool buildLocalCandidatePool() {
		if (host == null) {
			return ArenaCandidatePool.empty();
		}
		final SongDatabaseAccessor db = host.getSongDatabase();
		if (db == null) {
			return ArenaCandidatePool.empty();
		}
		final SongData[] all = db.getSongDatas("mode", "7");
		final List<SongData> list = all == null ? List.of() : List.of(all);
		final TableData[] tables = host.getLoadedTables();
		final TableData firstTable = (tables != null && tables.length > 0) ? tables[0] : null;
		return ArenaCandidatePool.build(list, 7, firstTable, null, true);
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
		final ArenaSessionTransport tr = this.transport;
		this.transport = null;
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
				? (snap.phase().name() + (snap.roomCode().isEmpty() ? "" : " · " + snap.roomCode()))
				: "IDLE";
		return new ModMenuRegistry.ModStateSnapshot(
				"r" + (snap != null ? snap.roomRevision() : 0L),
				Map.of(
						KEY_MODE, preferredMode.wireName(),
						KEY_THEME, overlayPolarity.name(),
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
