package bms.player.beatoraja.mod.arena;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

/**
 * Asynchronous Rice IR online Arena transport aligned with {@code Beatoraja-IR-Hub}'s
 * {@code ArenaRoomDO} REST + WebSocket v1 contract (#delivery #1436, #1438, #1439, #1440, #1442).
 * <p>
 * Security &amp; threading invariants:
 * <ul>
 *   <li>Uses JDK 17 {@link HttpClient} + {@link WebSocket} exclusively via async APIs (never blocks render thread).</li>
 *   <li>Long-lived Bearer tokens are sent ONLY in the {@code Authorization: Bearer} HTTP header (or exchanged
 *       for a short-lived single-use ticket via {@code POST /api/arena/rooms/:code/ws-ticket}); NEVER put in URLs.</li>
 *   <li>All diagnostic/error text passes through {@link #redactSecrets(String)} before surfacing.</li>
 *   <li>Library uploads send SHA-256 hashes only (capped at 4000); local file paths never leave the machine.</li>
 * </ul>
 */
public final class RiceIrArenaTransport implements ArenaSessionTransport {

	/**
	 * Max SHA-256 hashes per {@code POST /library} request, safely bounded inside the server's
	 * 256 KiB JSON payload guard ({@code 3700 * 67 + 16 = 247,916 B < 262,144 B}; #delivery #1474/#1475).
	 */
	public static final int MAX_WIRE_LIBRARY_HASHES = 3700;
	public static final int MAX_WIRE_LIBRARY_JSON_BYTES = 250_000;
	public static final long PROGRESS_MIN_INTERVAL_MS = 200L;

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
	private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-~+/=]+");
	private static final Pattern QUERY_SECRET_PATTERN = Pattern.compile("(?i)([?&](?:token|ticket)=)[^&\\s]+");
	/** Exact mirror of Beatoraja-IR-Hub security.ts ROOM_CODE_RE (#delivery #1481). */
	public static final Pattern ROOM_CODE_PATTERN = Pattern.compile("^[a-z0-9]{4,12}$");

	public record WsTicket(String ticket, long expiresAtMs) {
	}

	private final ArenaSession session;
	private final String baseUrl;
	private final String bearerToken;
	private final AtomicReference<String> confirmedHandle;
	private final HttpClient httpClient;
	private final boolean useWsTicket;

	private final AtomicReference<String> activeRoomCode = new AtomicReference<>("");
	private final AtomicBoolean closed = new AtomicBoolean(false);
	private final AtomicLong roomEpoch = new AtomicLong(0L);
	private final AtomicBoolean leaveDispatched = new AtomicBoolean(false);
	private final AtomicReference<WebSocket> activeSocket = new AtomicReference<>();
	private final AtomicLong socketGeneration = new AtomicLong(0L);
	private final AtomicLong progressSeq = new AtomicLong(0L);
	private final AtomicLong lastProgressSentMs = new AtomicLong(0L);
	private final AtomicReference<String> lastError = new AtomicReference<>("");

	public RiceIrArenaTransport(
			ArenaSession session,
			String baseUrl,
			String bearerToken,
			String localHandle) {
		this(session, baseUrl, bearerToken, localHandle, false, null);
	}

	public RiceIrArenaTransport(
			ArenaSession session,
			String baseUrl,
			String bearerToken,
			String localHandle,
			boolean useWsTicket,
			HttpClient customClient) {
		this.session = Objects.requireNonNull(session, "session");
		this.baseUrl = normalizeBaseUrl(baseUrl);
		this.bearerToken = bearerToken == null ? "" : bearerToken.trim();
		this.confirmedHandle = new AtomicReference<>(localHandle == null ? "" : localHandle.trim());
		this.useWsTicket = useWsTicket;
		this.httpClient = customClient != null ? customClient : HttpClient.newBuilder()
				.connectTimeout(CONNECT_TIMEOUT)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	@Override
	public boolean isOnline() {
		return true;
	}

	public String getLastError() {
		return lastError.get();
	}

	public String getActiveRoomCode() {
		return activeRoomCode.get();
	}

	public boolean isWebSocketConnected() {
		final WebSocket ws = activeSocket.get();
		return ws != null && !ws.isInputClosed() && !ws.isOutputClosed();
	}

	@Override
	public CompletableFuture<List<ArenaModels.ArenaRoomSummary>> listRooms() {
		final HttpRequest req = baseRequest("/api/arena/rooms", false).GET().build();
		return sendJson(req).thenApply(root -> {
			final List<ArenaModels.ArenaRoomSummary> out = new ArrayList<>();
			final JsonValue rooms = root != null ? root.get("rooms") : null;
			if (rooms != null && rooms.isArray()) {
				for (JsonValue item : rooms) {
					out.add(new ArenaModels.ArenaRoomSummary(
							str(item, "code", ""),
							str(item, "name", ""),
							ArenaMode.fromWireName(str(item, "mode", "4P_SCORE")),
							str(item, "diffRange", ""),
							ArenaPhase.fromWireName(str(item, "phase", "LOBBY")),
							item.getInt("playerCount", 0),
							item.getInt("maxPlayers", 4),
							item.getLong("updatedAt", 0L)));
				}
			}
			return List.copyOf(out);
		});
	}

	public String getConfirmedHandle() {
		return confirmedHandle.get();
	}

	/**
	 * Resolves the authenticated server-side IR account handle via {@code GET /api/auth/me},
	 * ensuring local player display names are never conflated with Rice IR handles (#delivery #1477).
	 */
	public CompletableFuture<String> fetchAuthenticatedHandle() {
		if (bearerToken.isEmpty()) {
			return CompletableFuture.completedFuture(confirmedHandle.get());
		}
		final HttpRequest req = baseRequest("/api/auth/me", true).GET().build();
		return sendJson(req).thenApply(root -> {
			final JsonValue user = root != null ? root.get("user") : null;
			final String h = user != null ? str(user, "handle", "") : "";
			if (!h.isEmpty()) {
				confirmedHandle.set(h);
			}
			return confirmedHandle.get();
		}).exceptionally(ex -> confirmedHandle.get());
	}

	private CompletableFuture<Void> ensureHandleConfirmedBeforeRoomOp() {
		if (!confirmedHandle.get().isEmpty() || bearerToken.isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		return fetchAuthenticatedHandle().thenAccept(h -> {});
	}

	private boolean isEpochLive(long expectedEpoch) {
		return !closed.get() && expectedEpoch > 0L && roomEpoch.get() == expectedEpoch;
	}

	@Override
	public CompletableFuture<Void> createRoom(
			String roomName,
			ArenaMode mode,
			String diffRange,
			ArenaCandidatePool pool) {
		if (closed.get()) {
			return CompletableFuture.failedFuture(new IllegalStateException("Transport closed"));
		}
		final long opEpoch = roomEpoch.incrementAndGet();
		activeRoomCode.set("");
		closeWebSocket();
		if (pool != null) {
			session.setCandidatePool(pool);
		}
		final ArenaMode m = mode == null ? ArenaMode.SCORE_4P : mode;
		final String body = "{\"name\":" + jsonString(roomName == null ? "" : roomName)
				+ ",\"mode\":" + jsonString(m.wireName())
				+ ",\"diffRange\":" + jsonString(diffRange == null ? "" : diffRange) + "}";
		return ensureHandleConfirmedBeforeRoomOp().thenCompose(ignored -> {
			if (!isEpochLive(opEpoch)) {
				return CompletableFuture.completedFuture(null);
			}
			final HttpRequest req = baseRequest("/api/arena/rooms", true)
					.POST(HttpRequest.BodyPublishers.ofString(body))
					.build();
			return sendJson(req).thenCompose(root -> {
				if (!isEpochLive(opEpoch)) {
					return CompletableFuture.completedFuture(null);
				}
				absorbSelfHandle(root);
				final JsonValue state = root != null ? root.get("state") : null;
				final String code = state != null ? str(state, "code", "") : "";
				if (!code.isEmpty()) {
					leaveDispatched.set(false);
					activeRoomCode.set(code);
					applyPublicStateJson(state, null);
					return connectWebSocketForEpoch(code, opEpoch).exceptionally(ex -> null);
				}
				return CompletableFuture.completedFuture(null);
			});
		});
	}

	@Override
	public CompletableFuture<Void> joinRoom(String roomCode, ArenaCandidatePool pool) {
		if (closed.get()) {
			return CompletableFuture.failedFuture(new IllegalStateException("Transport closed"));
		}
		final String code = normalizeAndValidateCode(roomCode);
		if (code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid room code (must match [a-z0-9]{4,12})"));
		}
		final long opEpoch = roomEpoch.incrementAndGet();
		activeRoomCode.set("");
		closeWebSocket();
		if (pool != null) {
			session.setCandidatePool(pool);
		}
		return ensureHandleConfirmedBeforeRoomOp().thenCompose(ignored -> {
			if (!isEpochLive(opEpoch)) {
				return CompletableFuture.completedFuture(null);
			}
			final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/join", true)
					.POST(HttpRequest.BodyPublishers.ofString("{}"))
					.build();
			return sendJson(req).thenCompose(root -> {
				if (!isEpochLive(opEpoch)) {
					return CompletableFuture.completedFuture(null);
				}
				absorbSelfHandle(root);
				final JsonValue state = root != null ? root.get("state") : null;
				leaveDispatched.set(false);
				activeRoomCode.set(code);
				if (state != null) {
					applyPublicStateJson(state, null);
				}
				return connectWebSocketForEpoch(code, opEpoch).exceptionally(ex -> null);
			});
		});
	}

	private void absorbSelfHandle(JsonValue envelope) {
		if (envelope == null || !envelope.isObject()) {
			return;
		}
		final String h = str(envelope, "selfHandle", str(envelope, "handle", ""));
		if (!h.isEmpty()) {
			confirmedHandle.set(h);
		}
	}

	public CompletableFuture<Void> fetchRoomState(String roomCode) {
		final String requestCode = normalizeAndValidateCode(roomCode);
		if (requestCode.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid room code (must match [a-z0-9]{4,12})"));
		}
		final long opEpoch = roomEpoch.get();
		final boolean hadActiveEpoch = opEpoch > 0L && !currentCode().isEmpty();
		final HttpRequest req = baseRequest("/api/arena/rooms/" + requestCode, false).GET().build();
		return sendJson(req).thenAccept(root -> {
			if (closed.get()) {
				return;
			}
			if (hadActiveEpoch && (!isEpochLive(opEpoch) || !requestCode.equals(currentCode()))) {
				return;
			}
			if (!currentCode().isEmpty() && !requestCode.equals(currentCode())) {
				return;
			}
			final JsonValue state = root != null ? root.get("state") : null;
			if (state != null) {
				applyPublicStateJson(state, null);
			}
		});
	}

	@Override
	public CompletableFuture<Void> leaveRoom() {
		final CompletableFuture<Void> future = dispatchRemoteLeaveOnce();
		session.leaveMatch();
		return future;
	}

	/**
	 * Asynchronously notifies the server ({@code POST /api/arena/rooms/:code/leave}) at most once for
	 * the room this transport actively joined, invalidating its {@code roomEpoch} and closing its
	 * WebSocket immediately so any in-flight REST/WS responses can never reactivate an exited room
	 * or clobber a newly joined room (#delivery #1483/#1533).
	 */
	public CompletableFuture<Void> dispatchRemoteLeaveOnce() {
		roomEpoch.incrementAndGet();
		final String code = activeRoomCode.getAndSet("");
		closeWebSocket();
		final String validated = normalizeAndValidateCode(code);
		if (validated.isEmpty() || !leaveDispatched.compareAndSet(false, true)) {
			return CompletableFuture.completedFuture(null);
		}
		final HttpRequest req = baseRequest("/api/arena/rooms/" + validated + "/leave", true)
				.POST(HttpRequest.BodyPublishers.ofString("{}"))
				.build();
		return sendJson(req).handle((root, err) -> null);
	}

	@Override
	public CompletableFuture<Void> deleteRoom() {
		roomEpoch.incrementAndGet();
		final String code = activeRoomCode.getAndSet("");
		leaveDispatched.set(true);
		closeWebSocket();
		session.leaveMatch();
		final String validated = normalizeAndValidateCode(code);
		if (validated.isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		final HttpRequest req = baseRequest("/api/arena/rooms/" + validated, true)
				.DELETE()
				.build();
		return sendJson(req).handle((root, err) -> null);
	}

	@Override
	public CompletableFuture<Void> setReady(boolean ready) {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException("No active Arena room"));
		}
		final long opMatchId = session.getMatchId();
		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/ready", true)
				.POST(HttpRequest.BodyPublishers.ofString("{\"ready\":" + ready + "}"))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	@Override
	public CompletableFuture<List<String>> syncLibrary(ArenaCandidatePool pool) {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException("No active Arena room"));
		}
		final ArenaCandidatePool target = pool == null ? ArenaCandidatePool.empty() : pool;
		session.setCandidatePool(target);
		final List<String> hashes = target.exportWireSha256List(MAX_WIRE_LIBRARY_HASHES);
		final StringBuilder sb = new StringBuilder(Math.min(MAX_WIRE_LIBRARY_JSON_BYTES, hashes.size() * 67 + 20));
		sb.append("{\"hashes\":[");
		int emitted = 0;
		for (int i = 0; i < hashes.size(); i++) {
			final String quoted = jsonString(hashes.get(i));
			if (sb.length() + quoted.length() + 4 > MAX_WIRE_LIBRARY_JSON_BYTES) {
				break;
			}
			if (emitted > 0) sb.append(',');
			sb.append(quoted);
			emitted++;
		}
		sb.append("]}");
		final String requestCode = code;
		final HttpRequest req = baseRequest("/api/arena/rooms/" + requestCode + "/library", true)
				.POST(HttpRequest.BodyPublishers.ofString(sb.toString()))
				.build();
		return sendJson(req).thenApply(root -> {
			if (!isEpochLive(opEpoch)) {
				return List.of();
			}
			final String respCode = str(root, "code", "");
			if (!requestCode.equals(currentCode()) || (!respCode.isEmpty() && !requestCode.equalsIgnoreCase(respCode))) {
				return List.of();
			}
			final String commonState = str(root, "commonChartState", "").toUpperCase(Locale.ROOT);
			final JsonValue commonNode = root != null ? root.get("commonHashes") : null;
			final long rev = root != null ? root.getLong("roomRevision", 0L) : 0L;
			if ("UNKNOWN".equals(commonState)) {
				session.applyOnlineCommonHashes(requestCode, rev, null);
				return List.of();
			}
			if ("EMPTY".equals(commonState)) {
				session.applyOnlineCommonHashes(requestCode, rev, List.of());
				return List.of();
			}
			if (commonNode != null && commonNode.isArray()) {
				final List<String> common = parseStringArray(commonNode);
				session.applyOnlineCommonHashes(requestCode, rev, common);
				return common;
			}
			// Response omitted commonHashes -> keep intersection unknown and block locking.
			session.applyOnlineCommonHashes(requestCode, rev, null);
			return List.of();
		});
	}

	public CompletableFuture<List<String>> fetchCommonCharts() {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException("No active Arena room"));
		}
		final String requestCode = code;
		final HttpRequest req = baseRequest("/api/arena/rooms/" + requestCode + "/common-charts", true)
				.GET()
				.build();
		return sendJson(req).thenApply(root -> {
			if (!isEpochLive(opEpoch)) {
				return List.of();
			}
			final String respCode = str(root, "code", "");
			if (!requestCode.equals(currentCode()) || (!respCode.isEmpty() && !requestCode.equalsIgnoreCase(respCode))) {
				return List.of();
			}
			final String commonState = str(root, "commonChartState", "").toUpperCase(Locale.ROOT);
			final JsonValue commonNode = root != null ? root.get("commonHashes") : null;
			final long rev = root != null ? root.getLong("roomRevision", 0L) : 0L;
			if ("UNKNOWN".equals(commonState)) {
				session.applyOnlineCommonHashes(requestCode, rev, null);
				return List.of();
			}
			if ("EMPTY".equals(commonState)) {
				session.applyOnlineCommonHashes(requestCode, rev, List.of());
				return List.of();
			}
			if (commonNode != null && commonNode.isArray()) {
				final List<String> common = parseStringArray(commonNode);
				session.applyOnlineCommonHashes(requestCode, rev, common);
				return common;
			}
			session.applyOnlineCommonHashes(requestCode, rev, null);
			return List.of();
		});
	}

	@Override
	public CompletableFuture<Void> submitBlindPick(ArenaModels.ArenaCandidate candidate) {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException("No active Arena room"));
		}
		if (candidate == null || !candidate.identity().hasSha256()) {
			return CompletableFuture.failedFuture(new IllegalArgumentException("Online Arena pick requires valid SHA-256"));
		}
		final long opMatchId = session.getMatchId();
		final String wireMatchId = session.getWireMatchId();
		final StringBuilder sb = new StringBuilder(256);
		sb.append('{');
		if (!wireMatchId.isEmpty()) {
			sb.append("\"matchId\":").append(jsonString(wireMatchId)).append(',');
		}
		sb.append("\"chart\":{");
		sb.append("\"sha256\":").append(jsonString(candidate.identity().wireSha256()));
		if (!candidate.identity().md5().isEmpty()) {
			sb.append(",\"md5\":").append(jsonString(candidate.identity().md5()));
		}
		sb.append(",\"title\":").append(jsonString(candidate.title()));
		if (!candidate.subtitle().isEmpty()) {
			sb.append(",\"subtitle\":").append(jsonString(candidate.subtitle()));
		}
		if (!candidate.artist().isEmpty()) {
			sb.append(",\"artist\":").append(jsonString(candidate.artist()));
		}
		sb.append(",\"level\":").append(candidate.level());
		if (!candidate.difficultyLabel().isEmpty()) {
			sb.append(",\"tableTag\":").append(jsonString(candidate.difficultyLabel()));
		}
		if (candidate.totalNotes() > 0) {
			sb.append(",\"totalNotes\":").append(candidate.totalNotes());
		}
		sb.append("}}");

		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/pick", true)
				.POST(HttpRequest.BodyPublishers.ofString(sb.toString()))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	@Override
	public void tick() {
		// Drive online startAt barrier release on every host frame even when no further WS frame arrives (#1525),
		// strictly while this transport is still live and bound to an active room (#1533).
		if (!closed.get() && !activeRoomCode.get().isEmpty()) {
			session.tick();
		}
	}

	@Override
	public CompletableFuture<Void> reportLoadState(ArenaSeatPlayState state) {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty() || state == null) {
			return CompletableFuture.completedFuture(null);
		}
		final long opMatchId = session.getMatchId();
		final String wireMatchId = session.getWireMatchId();
		final String wireStageId = session.getWireStageId();
		final int stageIndex = Math.max(1, session.getStageIndex());
		final StringBuilder sb = new StringBuilder(160);
		sb.append('{');
		if (!wireMatchId.isEmpty()) {
			sb.append("\"matchId\":").append(jsonString(wireMatchId)).append(',');
		}
		if (!wireStageId.isEmpty()) {
			sb.append("\"stageId\":").append(jsonString(wireStageId)).append(',');
		}
		sb.append("\"stageIndex\":").append(stageIndex);
		sb.append(",\"loadState\":").append(jsonString(state.name()));
		sb.append('}');

		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/load-state", true)
				.POST(HttpRequest.BodyPublishers.ofString(sb.toString()))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	@Override
	public void sendLiveProgress(ArenaModels.ArenaLiveTelemetry telemetry) {
		final WebSocket ws = activeSocket.get();
		if (ws == null || ws.isOutputClosed() || telemetry == null) {
			return;
		}
		final String wireMatchId = session.getWireMatchId();
		if (wireMatchId.isEmpty()) {
			return;
		}
		final long now = System.currentTimeMillis();
		final long prev = lastProgressSentMs.get();
		if (!telemetry.finished() && !telemetry.forfeited() && (now - prev) < PROGRESS_MIN_INTERVAL_MS) {
			return;
		}
		if (!lastProgressSentMs.compareAndSet(prev, now)) {
			return;
		}
		final long seq = progressSeq.incrementAndGet();
		final int stageIndex = Math.max(1, session.getStageIndex());
		final String wireStageId = session.getWireStageId();
		final int totalNotes = Math.max(1, telemetry.totalNotes());
		final String attemptId = "att_" + session.getAttemptId();
		final StringBuilder sb = new StringBuilder(256);
		sb.append("{\"type\":\"progress\"");
		sb.append(",\"matchId\":").append(jsonString(wireMatchId));
		sb.append(",\"stageIndex\":").append(stageIndex);
		if (!wireStageId.isEmpty()) {
			sb.append(",\"stageId\":").append(jsonString(wireStageId));
		}
		sb.append(",\"attemptId\":").append(jsonString(attemptId));
		sb.append(",\"seq\":").append(seq);
		sb.append(",\"ex\":").append(Math.max(0, telemetry.exScore()));
		sb.append(",\"bp\":").append(Math.max(0, telemetry.bp()));
		sb.append(",\"judgedNotes\":").append(Math.max(0, telemetry.judgedNotes()));
		sb.append(",\"totalNotes\":").append(totalNotes);
		sb.append(",\"maxEx\":").append(totalNotes * 2);
		sb.append(",\"combo\":").append(Math.max(0, telemetry.combo()));
		sb.append(",\"gaugeType\":").append(jsonString(normalizeGauge(telemetry.gaugeType(), telemetry.alive())));
		sb.append(",\"gaugePct\":").append(String.format(Locale.ROOT, "%.2f", clampFloat(telemetry.gaugePct(), 0f, 100f)));
		sb.append(",\"alive\":").append(telemetry.alive());
		sb.append('}');
		try {
			ws.sendText(sb.toString(), true);
		} catch (Exception ignored) {
		}
	}

	@Override
	public CompletableFuture<Void> submitStageFinish(
			ArenaMatchRules.SeatStageInput localResult,
			int totalNotes,
			String gaugeType,
			boolean alive) {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException("No active Arena room"));
		}
		final long opMatchId = session.getMatchId();
		final String wireMatchId = session.getWireMatchId();
		final String wireStageId = session.getWireStageId();
		final int stageIndex = Math.max(1, session.getStageIndex());
		final String attemptId = "att_" + Math.max(1, session.getAttemptId());
		final int maxEx = Math.max(2, totalNotes * 2);

		final StringBuilder sb = new StringBuilder(256);
		sb.append('{');
		sb.append("\"matchId\":").append(jsonString(wireMatchId));
		sb.append(",\"stageIndex\":").append(stageIndex);
		if (!wireStageId.isEmpty()) {
			sb.append(",\"stageId\":").append(jsonString(wireStageId));
		}
		sb.append(",\"attemptId\":").append(jsonString(attemptId));
		sb.append(",\"exScore\":").append(localResult.clampedEx());
		sb.append(",\"maxEx\":").append(maxEx);
		sb.append(",\"bp\":").append(localResult.clampedBp());
		sb.append(",\"gaugeType\":").append(jsonString(normalizeGauge(gaugeType, alive && !localResult.forfeited())));
		sb.append(",\"alive\":").append(alive && !localResult.forfeited());
		sb.append(",\"forfeited\":").append(localResult.forfeited());
		sb.append('}');

		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/stage-finish", true)
				.POST(HttpRequest.BodyPublishers.ofString(sb.toString()))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	@Override
	public CompletableFuture<Void> advanceStage() {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		final long opMatchId = session.getMatchId();
		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/advance", true)
				.POST(HttpRequest.BodyPublishers.ofString("{}"))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	@Override
	public CompletableFuture<Void> requestRematch() {
		final long opEpoch = roomEpoch.get();
		final String code = currentCode();
		if (!isEpochLive(opEpoch) || code.isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		final long opMatchId = session.getMatchId();
		progressSeq.set(0L);
		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/rematch", true)
				.POST(HttpRequest.BodyPublishers.ofString("{}"))
				.build();
		return sendJson(req).thenAccept(root -> applyStateFromEnvelope(root, null, opEpoch, code, opMatchId));
	}

	public CompletableFuture<WsTicket> requestWsTicket(String roomCode) {
		final String code = sanitizeCode(roomCode);
		final HttpRequest req = baseRequest("/api/arena/rooms/" + code + "/ws-ticket", true)
				.POST(HttpRequest.BodyPublishers.ofString("{}"))
				.build();
		return sendJson(req).thenApply(root -> new WsTicket(
				str(root, "ticket", ""),
				root != null ? root.getLong("expiresAt", 0L) : 0L));
	}

	public CompletableFuture<Void> connectWebSocket(String roomCode) {
		return connectWebSocketForEpoch(roomCode, roomEpoch.get());
	}

	private CompletableFuture<Void> connectWebSocketForEpoch(String roomCode, long expectedEpoch) {
		if (closed.get() || (expectedEpoch > 0L && !isEpochLive(expectedEpoch))) {
			return CompletableFuture.completedFuture(null);
		}
		final String code = sanitizeCode(roomCode);
		if (code.isEmpty()) {
			return CompletableFuture.completedFuture(null);
		}
		closeWebSocket();
		if (useWsTicket) {
			return requestWsTicket(code).thenCompose(ticket -> {
				if (closed.get() || (expectedEpoch > 0L && !isEpochLive(expectedEpoch))) {
					return CompletableFuture.completedFuture(null);
				}
				return openSocketUri(buildWsUri(code, ticket.ticket()), false, expectedEpoch);
			});
		}
		return openSocketUri(buildWsUri(code, null), true, expectedEpoch);
	}

	private CompletableFuture<Void> openSocketUri(URI wsUri, boolean attachBearerHeader, long expectedEpoch) {
		final long gen = socketGeneration.incrementAndGet();
		final WebSocket.Builder builder = httpClient.newWebSocketBuilder()
				.connectTimeout(CONNECT_TIMEOUT);
		if (attachBearerHeader && !bearerToken.isEmpty()) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		return builder.buildAsync(wsUri, new ArenaSocketListener(gen))
				.thenAccept(ws -> {
					if (closed.get() || socketGeneration.get() != gen
							|| (expectedEpoch > 0L && !isEpochLive(expectedEpoch))) {
						try {
							ws.abort();
						} catch (Exception ignored) {
						}
						return;
					}
					final WebSocket prev = activeSocket.getAndSet(ws);
					if (prev != null && prev != ws) {
						try {
							prev.abort();
						} catch (Exception ignored) {
						}
					}
				});
	}

	/**
	 * Builds the WebSocket URI for a room. Never embeds long-lived Bearer tokens in URL query strings;
	 * only an optional short-lived single-use {@code ticket} may be attached when {@code useWsTicket} is enabled.
	 */
	public URI buildWsUri(String roomCode, String singleUseTicket) {
		final String code = normalizeAndValidateCode(roomCode);
		if (code.isEmpty()) {
			throw new IllegalArgumentException("Invalid room code (must match [a-z0-9]{4,12})");
		}
		final String wsBase;
		if (baseUrl.startsWith("https://")) {
			wsBase = "wss://" + baseUrl.substring("https://".length());
		} else if (baseUrl.startsWith("http://")) {
			wsBase = "ws://" + baseUrl.substring("http://".length());
		} else {
			wsBase = "wss://" + baseUrl;
		}
		final String path = wsBase + "/ws/arena/" + code;
		if (singleUseTicket != null && !singleUseTicket.isBlank()) {
			return URI.create(path + "?ticket=" + singleUseTicket.trim());
		}
		return URI.create(path);
	}

	/**
	 * Parses and applies an incoming WebSocket JSON frame (exposed package-publicly for deterministic unit tests).
	 */
	public void handleIncomingWsMessage(String text) {
		if (closed.get() || text == null || text.isBlank() || "pong".equals(text)) {
			return;
		}
		final JsonValue root;
		try {
			root = new JsonReader().parse(text);
		} catch (Exception e) {
			return;
		}
		if (root == null || !root.isObject()) {
			return;
		}
		final String type = str(root, "type", "");
		if ("init".equals(type) || "room".equals(type)) {
			final JsonValue state = root.get("state");
			if (state != null && state.isObject()) {
				final String stateCode = str(state, "code", "");
				final String activeCode = activeRoomCode.get();
				if (activeCode != null && !activeCode.isEmpty() && !stateCode.isEmpty()
						&& !activeCode.equalsIgnoreCase(stateCode)) {
					return;
				}
				applyPublicStateJson(state, null);
			}
		} else if ("progress".equals(type)) {
			final String msgCode = str(root, "code", "");
			final String curCode = currentRoomCodeRaw();
			if (!msgCode.isEmpty() && !curCode.isEmpty() && !msgCode.equalsIgnoreCase(curCode)) {
				return;
			}
			final String wireMatchId = str(root, "matchId", "");
			final String wireStageId = str(root, "stageId", "");
			final int stageIndex = root.getInt("stageIndex", 0);
			final String handle = str(root, "handle", "");
			final long seq = root.getLong("seq", 0L);
			final ArenaSeatPlayState ls = ArenaSeatPlayState.fromWireName(
					str(root, "loadState", str(root, "playState", "PLAYING")));
			final boolean alive = root.getBoolean("alive", true);
			final ArenaModels.ArenaLiveTelemetry live = new ArenaModels.ArenaLiveTelemetry(
					root.getInt("ex", 0),
					root.getInt("judgedNotes", 0),
					root.getInt("totalNotes", 0),
					root.getInt("bp", 0),
					root.getInt("combo", 0),
					str(root, "gaugeType", "NORMAL"),
					root.getFloat("gaugePct", 100.0f),
					alive,
					ls == ArenaSeatPlayState.FINISHED,
					ls == ArenaSeatPlayState.FORFEITED,
					seq);
			session.updateSeatTelemetryByHandle(wireMatchId, wireStageId, stageIndex, handle, live, ls);
		} else if ("room_deleted".equals(type)) {
			final String deletedCode = str(root, "code", "");
			final String curCode = currentRoomCodeRaw();
			if (!deletedCode.isEmpty() && !curCode.isEmpty() && !deletedCode.equalsIgnoreCase(curCode)) {
				return;
			}
			closeWebSocket();
			activeRoomCode.set("");
			session.onRemoteRoomDeleted("ROOM_CLOSED");
		}
	}

	@Override
	public void close() {
		closed.set(true);
		roomEpoch.incrementAndGet();
		activeRoomCode.set("");
		closeWebSocket();
	}

	private void closeWebSocket() {
		socketGeneration.incrementAndGet();
		final WebSocket ws = activeSocket.getAndSet(null);
		if (ws != null) {
			try {
				ws.sendClose(WebSocket.NORMAL_CLOSURE, "closing");
			} catch (Exception e) {
				try {
					ws.abort();
				} catch (Exception ignored) {
				}
			}
		}
	}

	private final class ArenaSocketListener implements WebSocket.Listener {
		private final long generation;
		private final StringBuilder textBuf = new StringBuilder();

		ArenaSocketListener(long generation) {
			this.generation = generation;
		}

		@Override
		public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
			if (closed.get() || socketGeneration.get() != generation) {
				return null;
			}
			textBuf.append(data);
			if (last) {
				final String full = textBuf.toString();
				textBuf.setLength(0);
				handleIncomingWsMessage(full);
			}
			webSocket.request(1);
			return null;
		}

		@Override
		public void onError(WebSocket webSocket, Throwable error) {
			if (socketGeneration.get() != generation) {
				return;
			}
			lastError.set(redactSecrets(error == null ? "WebSocket error" : String.valueOf(error.getMessage())));
		}
	}

	private HttpRequest.Builder baseRequest(String path, boolean authenticated) {
		final HttpRequest.Builder b = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl + path))
				.timeout(REQUEST_TIMEOUT)
				.header("Accept", "application/json")
				.header("Content-Type", "application/json");
		if (authenticated && !bearerToken.isEmpty()) {
			b.header("Authorization", "Bearer " + bearerToken);
		}
		return b;
	}

	private CompletableFuture<JsonValue> sendJson(HttpRequest request) {
		return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(resp -> {
					final int status = resp.statusCode();
					final String body = resp.body() == null ? "" : resp.body();
					JsonValue parsed = null;
					if (!body.isBlank()) {
						try {
							parsed = new JsonReader().parse(body);
						} catch (Exception ignored) {
						}
					}
					if (status < 200 || status >= 300) {
						final String serverErr = parsed != null ? str(parsed, "error", "HTTP " + status) : ("HTTP " + status);
						final String safe = redactSecrets("Arena HTTP " + status + ": " + serverErr);
						lastError.set(safe);
						throw new IllegalStateException(safe);
					}
					return parsed;
				});
	}

	private void applyStateFromEnvelope(
			JsonValue envelope,
			List<String> commonHashes,
			long expectedEpoch,
			String expectedCode,
			long minMatchId) {
		if (!isEpochLive(expectedEpoch)) {
			return;
		}
		if (expectedCode != null && !expectedCode.isEmpty() && !expectedCode.equals(currentCode())) {
			return;
		}
		if (envelope == null || !envelope.isObject()) {
			return;
		}
		final JsonValue state = envelope.get("state");
		if (state == null || !state.isObject()) {
			return;
		}
		final String stateCode = str(state, "code", "");
		if (expectedCode != null && !expectedCode.isEmpty() && !stateCode.isEmpty()
				&& !expectedCode.equalsIgnoreCase(stateCode)) {
			return;
		}
		if (minMatchId > 0L) {
			final long incomingMatchSeq = state.getLong("matchSeq", 0L);
			if (incomingMatchSeq > 0L && incomingMatchSeq < minMatchId) {
				return;
			}
		}
		applyPublicStateJson(state, commonHashes);
	}

	private void applyPublicStateJson(JsonValue state, List<String> overrideCommonHashes) {
		final long revision = state.getLong("roomRevision", 0L);
		final String code = str(state, "code", currentCode());
		final String name = str(state, "name", "");
		final ArenaMode mode = ArenaMode.fromWireName(str(state, "mode", "4P_SCORE"));
		final String diffRange = str(state, "diffRange", "");
		final ArenaPhase phase = ArenaPhase.fromWireName(str(state, "phase", "LOBBY"));
		final long matchSeq = Math.max(1L, state.getLong("matchSeq", 1L));
		final String wireMatchId = str(state, "matchId", "");
		final String wireStageId = str(state, "stageId", "");
		final int stageIndex = state.has("stageIndex")
				? state.getInt("stageIndex", 0)
				: state.getInt("trackIndex", 0);
		final int totalTracks = state.getInt("totalTracks", mode.defaultTracks());

		final long deadlineEpoch = state.has("readyDeadlineAt") && !state.get("readyDeadlineAt").isNull()
				? state.getLong("readyDeadlineAt", 0L)
				: (state.has("pickDeadlineAt") && !state.get("pickDeadlineAt").isNull()
						? state.getLong("pickDeadlineAt", 0L)
						: 0L);
		final long deadlineMono = deadlineEpoch > 0L
				? ((System.nanoTime() / 1_000_000L) + Math.max(0L, deadlineEpoch - System.currentTimeMillis()))
				: 0L;
		final long startAtEpoch = state.has("startAt") && !state.get("startAt").isNull()
				? state.getLong("startAt", 0L) : 0L;
		final long startAtMono = startAtEpoch > 0L
				? ((System.nanoTime() / 1_000_000L) + Math.max(0L, startAtEpoch - System.currentTimeMillis()))
				: 0L;

		final List<ArenaModels.ArenaSeat> seats = new ArrayList<>();
		final JsonValue players = state.get("players");
		if (players != null && players.isArray()) {
			int idx = 0;
			for (JsonValue p : players) {
				final int seatIdx = p.getInt("seatIndex", idx);
				final String handle = str(p, "handle", "");
				final String displayName = str(p, "displayName", "P" + (seatIdx + 1));
				final boolean isBot = p.getBoolean("isBot", false);
				final String myHandle = confirmedHandle.get();
				final boolean isLocal = !isBot && myHandle != null && !myHandle.isEmpty() && myHandle.equals(handle);
				final boolean abandonedMatch = p.getBoolean("abandonedMatch", p.getBoolean("matchForfeited", false));
				final ArenaSeatPlayState rawState = ArenaSeatPlayState.fromWireName(
						str(p, "loadState", str(p, "playState", "IDLE")));
				final ArenaSeatPlayState ls = abandonedMatch ? ArenaSeatPlayState.FORFEITED : rawState;
				final ArenaModels.ArenaLiveTelemetry live = new ArenaModels.ArenaLiveTelemetry(
						abandonedMatch ? 0 : p.getInt("currentEx", 0),
						abandonedMatch ? 0 : p.getInt("judgedNotes", 0),
						p.getInt("totalNotes", 0),
						abandonedMatch ? 0 : p.getInt("currentBp", 0),
						abandonedMatch ? 0 : p.getInt("currentCombo", 0),
						abandonedMatch ? "DEAD" : str(p, "gaugeType", "NORMAL"),
						abandonedMatch ? 0.0f : p.getFloat("gaugePct", 100.0f),
						!abandonedMatch && p.getBoolean("alive", true),
						!abandonedMatch && ls == ArenaSeatPlayState.FINISHED,
						abandonedMatch || ls == ArenaSeatPlayState.FORFEITED,
						p.getLong("lastSeq", 0L));
				seats.add(new ArenaModels.ArenaSeat(
						seatIdx,
						handle,
						displayName,
						isLocal,
						isBot,
						0.0,
						!abandonedMatch && p.getBoolean("ready", false),
						abandonedMatch || p.getBoolean("pickLocked", false),
						ls,
						abandonedMatch ? 0 : p.getInt("points", 0),
						abandonedMatch ? 0 : p.getInt("totalEx", 0),
						abandonedMatch ? 0 : p.getInt("totalBp", 0),
						live,
						abandonedMatch));
				idx++;
			}
		}

		final List<ArenaModels.ArenaStageTrack> tracks = new ArrayList<>();
		final JsonValue tracksJson = state.get("tracks");
		final ArenaCandidatePool localPool = session.getRawLocalPool();
		if (tracksJson != null && tracksJson.isArray()) {
			for (JsonValue t : tracksJson) {
				if (!t.getBoolean("revealed", true)) {
					continue;
				}
				final int stIdx = t.getInt("stageIndex", tracks.size() + 1);
				final String pickedBy = str(t, "pickedBy", "");
				int pickedSeat = resolveSeatIndex(seats, pickedBy);
				final JsonValue chart = t.get("chart");
				final String sha = chart != null ? str(chart, "sha256", "") : "";
				ArenaModels.ArenaCandidate cand = !sha.isEmpty() ? localPool.findBySha256(sha) : null;
				if (cand == null && chart != null) {
					final ArenaChartIdentity id = new ArenaChartIdentity(sha, str(chart, "md5", ""));
					if (id.isValid()) {
						cand = new ArenaModels.ArenaCandidate(
								id,
								str(chart, "title", ""),
								str(chart, "subtitle", ""),
								str(chart, "artist", ""),
								0,
								chart.getInt("level", 0),
								chart.getInt("totalNotes", 0),
								0,
								0,
								str(chart, "tableTag", ""),
								Integer.MAX_VALUE,
								null,
								null);
					}
				}
				tracks.add(new ArenaModels.ArenaStageTrack(stIdx, pickedSeat, cand));
			}
		}

		final List<ArenaMatchRules.StageSettlement> settlements = new ArrayList<>();
		final JsonValue resultsJson = state.get("stageResults");
		if (resultsJson != null && resultsJson.isArray()) {
			for (JsonValue sr : resultsJson) {
				final int stIdx = sr.getInt("stageIndex", settlements.size() + 1);
				final JsonValue entries = sr.get("results");
				final List<ArenaMatchRules.SeatStageOutcome> outcomes = new ArrayList<>();
				int stageNotes = 0;
				if (entries != null && entries.isArray()) {
					for (JsonValue e : entries) {
						final String h = str(e, "handle", "");
						final int sIdx = Math.max(0, resolveSeatIndex(seats, h));
						final int maxEx = e.getInt("maxEx", 0);
						if (maxEx > 0) {
							stageNotes = Math.max(stageNotes, maxEx / 2);
						}
						outcomes.add(new ArenaMatchRules.SeatStageOutcome(
								sIdx,
								e.getInt("exScore", 0),
								e.getInt("bp", 0),
								e.getInt("stageRank", 1),
								e.getInt("pointsEarned", 0),
								e.getBoolean("forfeited", false),
								false));
					}
				}
				settlements.add(new ArenaMatchRules.StageSettlement(stIdx, stageNotes, List.copyOf(outcomes)));
			}
		}

		final String commonState = str(state, "commonChartState", "").toUpperCase(Locale.ROOT);
		final JsonValue commonNode = state.get("commonHashes");
		List<String> commonHashes = overrideCommonHashes != null
				? overrideCommonHashes
				: ((commonNode != null && commonNode.isArray()) ? parseStringArray(commonNode) : null);
		int reportedCommonCount = state.has("commonChartCount") && !state.get("commonChartCount").isNull()
				? state.getInt("commonChartCount", -1)
				: (commonHashes != null ? commonHashes.size() : -1);
		boolean explicitUnknown = false;
		if ("UNKNOWN".equals(commonState)) {
			commonHashes = null;
			reportedCommonCount = -1;
			explicitUnknown = true;
		} else if ("EMPTY".equals(commonState)) {
			commonHashes = List.of();
			reportedCommonCount = 0;
		}

		session.applyRemoteRoomState(
				revision,
				code,
				name,
				mode,
				diffRange,
				phase,
				matchSeq,
				wireMatchId,
				wireStageId,
				stageIndex,
				totalTracks,
				seats,
				tracks,
				settlements,
				deadlineMono,
				startAtMono,
				commonHashes,
				reportedCommonCount,
				explicitUnknown);
	}

	private static int resolveSeatIndex(List<ArenaModels.ArenaSeat> seats, String handle) {
		if (handle == null || handle.isEmpty()) {
			return -1;
		}
		for (ArenaModels.ArenaSeat s : seats) {
			if (handle.equals(s.handle())) {
				return s.seatIndex();
			}
		}
		return -1;
	}

	private String currentRoomCodeRaw() {
		final String local = activeRoomCode.get();
		if (local != null && !local.isEmpty()) {
			return local;
		}
		final String sc = session.getRoomCode();
		return sc == null ? "" : sc.trim();
	}

	private String currentCode() {
		final String local = activeRoomCode.get();
		if (local != null && !local.isEmpty()) {
			return local;
		}
		return sanitizeCode(session.getRoomCode());
	}

	/**
	 * Strips Bearer tokens and query-string secrets from logs and error messages.
	 */
	public static String redactSecrets(String input) {
		if (input == null || input.isEmpty()) {
			return "";
		}
		String out = BEARER_PATTERN.matcher(input).replaceAll("Bearer [REDACTED]");
		out = QUERY_SECRET_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
		return out;
	}

	private static String normalizeBaseUrl(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalArgumentException("Rice IR baseUrl is required");
		}
		String s = raw.trim();
		while (s.endsWith("/")) {
			s = s.substring(0, s.length() - 1);
		}
		return s;
	}

	/**
	 * Normalizes (trim + lowercase) and strictly validates a room code against {@link #ROOM_CODE_PATTERN}
	 * ({@code [a-z0-9]{4,12}}). Never strips invalid characters into a different room code (#delivery #1481).
	 *
	 * @return validated lowercase code, or {@code ""} if invalid
	 */
	public static String normalizeAndValidateCode(String raw) {
		if (raw == null) {
			return "";
		}
		final String normalized = raw.trim().toLowerCase(Locale.ROOT);
		return ROOM_CODE_PATTERN.matcher(normalized).matches() ? normalized : "";
	}

	private static String sanitizeCode(String raw) {
		return normalizeAndValidateCode(raw);
	}

	private static String normalizeGauge(String raw, boolean alive) {
		if (!alive) {
			return "DEAD";
		}
		if (raw == null || raw.isBlank()) {
			return "NORMAL";
		}
		final String u = raw.trim().toUpperCase(Locale.ROOT);
		return switch (u) {
			case "HAZARD", "EX-HARD", "HARD", "NORMAL", "DEAD" -> u;
			default -> "NORMAL";
		};
	}

	private static float clampFloat(float v, float min, float max) {
		if (Float.isNaN(v) || Float.isInfinite(v)) {
			return min;
		}
		return Math.max(min, Math.min(max, v));
	}

	private static String str(JsonValue obj, String key, String fallback) {
		if (obj == null || !obj.has(key)) {
			return fallback;
		}
		final JsonValue v = obj.get(key);
		if (v == null || v.isNull()) {
			return fallback;
		}
		final String s = v.asString();
		return s == null ? fallback : s;
	}

	private static List<String> parseStringArray(JsonValue arr) {
		if (arr == null || !arr.isArray()) {
			return List.of();
		}
		final List<String> out = new ArrayList<>();
		for (JsonValue v : arr) {
			if (v != null && !v.isNull()) {
				final String s = v.asString();
				if (s != null && !s.isBlank()) {
					out.add(s);
				}
			}
		}
		return List.copyOf(out);
	}

	private static String jsonString(String raw) {
		if (raw == null) {
			return "\"\"";
		}
		final StringBuilder sb = new StringBuilder(raw.length() + 2);
		sb.append('"');
		for (int i = 0; i < raw.length(); i++) {
			final char c = raw.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
		return sb.toString();
	}
}
