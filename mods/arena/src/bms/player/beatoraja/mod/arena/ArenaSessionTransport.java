package bms.player.beatoraja.mod.arena;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Unified transport abstraction backing both local 4P deterministic-bot Arena matches
 * ({@link LocalBotArenaTransport}) and online Rice IR {@code ArenaRoomDO} rooms
 * ({@link RiceIrArenaTransport}).
 * <p>
 * All network operations are strictly asynchronous so the LibGDX render/gameplay loop
 * is never blocked on HTTP or WebSocket I/O.
 */
public interface ArenaSessionTransport extends AutoCloseable {

	boolean isOnline();

	CompletableFuture<List<ArenaModels.ArenaRoomSummary>> listRooms();

	CompletableFuture<Void> createRoom(String roomName, ArenaMode mode, String diffRange, ArenaCandidatePool pool);

	CompletableFuture<Void> joinRoom(String roomCode, ArenaCandidatePool pool);

	CompletableFuture<Void> leaveRoom();

	CompletableFuture<Void> deleteRoom();

	CompletableFuture<Void> setReady(boolean ready);

	CompletableFuture<List<String>> syncLibrary(ArenaCandidatePool pool);

	CompletableFuture<Void> submitBlindPick(ArenaModels.ArenaCandidate candidate);

	CompletableFuture<Void> reportLoadState(ArenaSeatPlayState state);

	void sendLiveProgress(ArenaModels.ArenaLiveTelemetry telemetry);

	CompletableFuture<Void> submitStageFinish(
			ArenaMatchRules.SeatStageInput localResult,
			int totalNotes,
			String gaugeType,
			boolean alive);

	CompletableFuture<Void> advanceStage();

	CompletableFuture<Void> requestRematch();

	default void tick() {
	}

	@Override
	void close();
}
