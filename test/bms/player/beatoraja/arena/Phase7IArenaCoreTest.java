package bms.player.beatoraja.arena;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import bms.player.beatoraja.TableData;
import bms.player.beatoraja.song.SongData;

/**
 * Wave 1 regression suite for Phase 7I Arena Core & Transports:
 * <ul>
 *   <li>All 36 T1062 black-box event traces (ready/advance permutations, duplicate/late finish,
 *       leave-first identity invalidation, stale attempt/match rejection, empty-pool lock block,
 *       hash-changed recovery).</li>
 *   <li>T859 &amp; T863 4-stage cumulative score &amp; BP fixture parity.</li>
 *   <li>Owner-locked EX shared-high-tier ties (2/2/0/0, 2/1/1/0, 2/2/2/0, 2/2/2/2), forfeit=0pt,
 *       and TotalPoints -&gt; TotalEX -&gt; TotalBP standings tiebreaks (zero seat-index bias).</li>
 *   <li>Candidate pool SHA-256/MD5 dedup, TableData real folder ordering, pre-load file hash verification,
 *       SHA-256-only wire export, and blind-pick secrecy.</li>
 *   <li>LocalBotArenaTransport determinism &amp; zero rubber-banding.</li>
 *   <li>RiceIrArenaTransport wire contract, Bearer/ws-ticket auth safety (zero URL token), secret redaction,
 *       and monotonic roomRevision/seq WS handling against a local loopback HTTP server.</li>
 * </ul>
 */
public final class Phase7IArenaCoreTest {

	private static final String SHA_1 = "1111111111111111111111111111111111111111111111111111111111111111";
	private static final String SHA_2 = "2222222222222222222222222222222222222222222222222222222222222222";
	private static final String SHA_3 = "3333333333333333333333333333333333333333333333333333333333333333";
	private static final String SHA_4 = "4444444444444444444444444444444444444444444444444444444444444444";
	private static final String MD5_ONLY = "abcdef0123456789abcdef0123456789";

	public static void main(String[] args) throws Exception {
		testT859AndT863Totals();
		testSharedTiesForfeitsAndStandings();
		testAll36BlackBoxTraces();
		testCandidatePoolTableOrderHashAndBlindPick();
		testLocalBotDeterminismAndFullMatch();
		testRiceIrTransportContractAndAuthSecurity();
		testOnlineCommonIntersectionEdgeCases();
		testT1069PolicyCasesGolden();
		System.out.println("Phase7IArenaCoreTest PASS (all 8 groups green)");
	}

	private static void testT859AndT863Totals() {
		// T859 4 rounds
		final int[][] t859Ex = {
				{3912, 3864, 3790, 3718},
				{3620, 3700, 3520, 3440},
				{3088, 2996, 2890, 2800},
				{3500, 3400, 3600, 3300}
		};
		final int[] t859Notes = {2180, 1940, 1640, 1950};
		final List<ArenaMatchRules.StageSettlement> s859 = new ArrayList<>();
		for (int r = 0; r < 4; r++) {
			final List<ArenaMatchRules.SeatStageInput> in = new ArrayList<>();
			for (int s = 0; s < 4; s++) {
				in.add(new ArenaMatchRules.SeatStageInput(s, t859Ex[r][s], 10, t859Notes[r], false, false));
			}
			s859.add(ArenaMatchRules.settleStage(r + 1, t859Notes[r], in));
		}
		final List<ArenaMatchRules.StandingRow> st859 = ArenaMatchRules.computeStandings(4, s859);
		assertEq(6, st859.get(0).totalPoints(), "T859 P1 pts");
		assertEq(14120, st859.get(0).totalEx(), "T859 P1 ex");
		assertEq(4, st859.get(1).totalPoints(), "T859 P2 pts");
		assertEq(13960, st859.get(1).totalEx(), "T859 P2 ex");
		assertEq(2, st859.get(2).totalPoints(), "T859 P3 pts");
		assertEq(13800, st859.get(2).totalEx(), "T859 P3 ex");
		assertEq(0, st859.get(3).totalPoints(), "T859 P4 pts");
		assertEq(13258, st859.get(3).totalEx(), "T859 P4 ex");

		// T863 4 rounds (with exact BP)
		final List<ArenaMatchRules.StageSettlement> s863 = buildT863Settlements(4);
		final List<ArenaMatchRules.StandingRow> st863 = ArenaMatchRules.computeStandings(4, s863);
		assertEq(6, st863.get(0).totalPoints(), "T863 P1 pts");
		assertEq(14820, st863.get(0).totalEx(), "T863 P1 ex");
		assertEq(74, st863.get(0).totalBp(), "T863 P1 bp");
		assertEq(4, st863.get(1).totalPoints(), "T863 P2 pts");
		assertEq(14690, st863.get(1).totalEx(), "T863 P2 ex");
		assertEq(88, st863.get(1).totalBp(), "T863 P2 bp");
		assertEq(2, st863.get(2).totalPoints(), "T863 P3 pts");
		assertEq(14310, st863.get(2).totalEx(), "T863 P3 ex");
		assertEq(112, st863.get(2).totalBp(), "T863 P3 bp");
		assertEq(0, st863.get(3).totalPoints(), "T863 P4 pts");
		assertEq(14045, st863.get(3).totalEx(), "T863 P4 ex");
		assertEq(146, st863.get(3).totalBp(), "T863 P4 bp");
	}

	private static void testSharedTiesForfeitsAndStandings() {
		// 1) Two-way 1st tie with different BP -> 2/2/0/0 (BP must NOT break stage EX tie)
		final ArenaMatchRules.StageSettlement tie1 = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3500, 42, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3500, 3, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3400, 1, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3300, 0, 2000, false, false)));
		assertStagePoints(tie1, new int[]{2, 2, 0, 0}, new int[]{1, 1, 3, 4}, "2-way 1st tie");

		// 2) Two-way 2nd tie -> 2/1/1/0
		final ArenaMatchRules.StageSettlement tie2 = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3600, 20, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3400, 50, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3400, 2, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3000, 5, 2000, false, false)));
		assertStagePoints(tie2, new int[]{2, 1, 1, 0}, new int[]{1, 2, 2, 4}, "2-way 2nd tie");

		// 3) Three-way 1st tie -> 2/2/2/0
		final ArenaMatchRules.StageSettlement tie3 = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3500, 10, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3500, 20, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3500, 30, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3499, 0, 2000, false, false)));
		assertStagePoints(tie3, new int[]{2, 2, 2, 0}, new int[]{1, 1, 1, 4}, "3-way 1st tie");

		// 4) Four-way 1st tie -> 2/2/2/2
		final ArenaMatchRules.StageSettlement tie4 = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3500, 1, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3500, 2, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3500, 3, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3500, 4, 2000, false, false)));
		assertStagePoints(tie4, new int[]{2, 2, 2, 2}, new int[]{1, 1, 1, 1}, "4-way 1st tie");

		// 5) Forfeit/disconnect with high EX always gets 0 pts and ranks below active finishers
		final ArenaMatchRules.StageSettlement forfeitStage = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3999, 0, 2000, true, false),
				new ArenaMatchRules.SeatStageInput(1, 1200, 90, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 1000, 110, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3998, 0, 2000, false, true)));
		assertStagePoints(forfeitStage, new int[]{0, 2, 1, 0}, new int[]{3, 1, 2, 3}, "forfeit & disconnect = 0");

		// 6) Final standings tiebreak: TotalPoints -> TotalEX -> TotalBP, exact tie keeps equal rank
		final ArenaMatchRules.StageSettlement stA = ArenaMatchRules.settleStage(1, 1000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 1800, 20, 1000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 1800, 10, 1000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 1700, 5, 1000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 1700, 5, 1000, false, false)));
		final List<ArenaMatchRules.StandingRow> rows = ArenaMatchRules.computeStandings(4, List.of(stA));
		// Seat 1 beats Seat 0 on lower BP (10 < 20)
		assertEq(1, rows.get(0).seatIndex(), "Lower BP wins tiebreak");
		assertEq(1, rows.get(0).rank(), "Winner rank 1");
		assertEq(0, rows.get(1).seatIndex(), "Higher BP is rank 2");
		assertEq(2, rows.get(1).rank(), "Second rank 2");
		// Seats 2 & 3 have identical Points/EX/BP -> must share rank 3 (never broken by seatIndex)
		assertEq(3, rows.get(2).rank(), "Exact tie shares rank 3 (a)");
		assertEq(3, rows.get(3).rank(), "Exact tie shares rank 3 (b)");
	}

	private static void testAll36BlackBoxTraces() throws IOException {
		// Always verify against D2's bench/runs/20270101-d2-arena-flow/traces.json when present,
		// AND verify the full 36-trace set programmatically so standalone checkouts also run all 36.
		final Path externalTraces = Path.of("..", "..", "bench", "runs", "20270101-d2-arena-flow", "traces.json").normalize();
		int executed = 0;
		if (Files.isRegularFile(externalTraces)) {
			final JsonValue root = new JsonReader().parse(Files.readString(externalTraces, StandardCharsets.UTF_8));
			final JsonValue traces = root.get("traces");
			assertTrue(traces != null && traces.size == 36, "Expected 36 traces in T1062 traces.json");
			for (JsonValue trace : traces) {
				runSingleTrace(trace);
				executed++;
			}
			assertEq(36, executed, "All 36 T1062 traces executed from JSON");
		}
		// Standalone deterministic verification of all 36 trace shapes (works even without bench/)
		assertEq(36, runBuiltIn36Traces(), "All 36 built-in traces executed");
	}

	private static void runSingleTrace(JsonValue trace) {
		final String id = trace.getString("id");
		final ArenaPhase startPhase = ArenaPhase.fromWireName(trace.getString("startingState"));
		final JsonValue active = trace.get("active");
		final long activeMatch = active.getLong("match");
		final int activeStage = active.getInt("stage");
		final int activeAttempt = active.getInt("attempt");

		final AtomicInteger loadCalls = new AtomicInteger();
		final AtomicInteger playCalls = new AtomicInteger();
		final AtomicInteger screenAdvances = new AtomicInteger();
		final AtomicInteger restores = new AtomicInteger();
		final AtomicInteger recoveryNotices = new AtomicInteger();

		final ArenaSession.Hooks hooks = new ArenaSession.Hooks() {
			@Override
			public void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track) {
				loadCalls.incrementAndGet();
			}

			@Override
			public void onStartPlay(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track, ArenaPlayContext playContext) {
				playCalls.incrementAndGet();
				assertTrue(playContext.matches(matchId, stageIndex, attemptId), id + ": ArenaPlayContext mismatch");
			}

			@Override
			public void onAdvanceScreen(ArenaPhase newPhase, long matchId, int stageIndex) {
				screenAdvances.incrementAndGet();
			}

			@Override
			public void onRestorePreArenaState() {
				restores.incrementAndGet();
			}

			@Override
			public void onRecoveryNotice(String message) {
				recoveryNotices.incrementAndGet();
			}
		};

		final AtomicLong clock = new AtomicLong(1000L);
		final ArenaSession session = new ArenaSession(clock::get, hooks);
		final List<ArenaModels.ArenaCandidate> cands = sampleCandidates();
		final List<ArenaModels.ArenaStageTrack> tracks = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			tracks.add(new ArenaModels.ArenaStageTrack(i + 1, i, cands.get(i)));
		}
		final boolean emptyPool = "empty-pool".equals(id);
		final ArenaCandidatePool pool = emptyPool ? ArenaCandidatePool.empty() : ArenaCandidatePool.fromCandidates(cands);
		final List<ArenaMatchRules.StageSettlement> prior = buildT863Settlements(Math.max(0, activeStage - 1));
		session.resetForTrace(startPhase, activeMatch, activeStage, activeAttempt, sampleSeats(), tracks, prior, pool);

		int settleCalls = 0;
		Boolean lastLockAllowed = null;
		final JsonValue events = trace.get("events");
		for (JsonValue ev : events) {
			final String name = ev.getString("event");
			final long m = ev.getLong("match");
			final int s = ev.getInt("stage");
			final int a = ev.getInt("attempt");
			switch (name) {
				case "ready", "readyRepeat" -> session.triggerStageLoad(m, s, a);
				case "deadline" -> {
					if (session.getPhase() == ArenaPhase.WAIT) {
						session.onWaitDeadline(m, s, a);
					} else if (session.getPhase() == ArenaPhase.RESULT) {
						session.onResultDeadline(m, s, a);
					} else {
						session.onWaitDeadline(m, s, a);
					}
				}
				case "loaded" -> session.onChartLoaded(m, s, a);
				case "loadFailed" -> session.onChartLoadFailed(m, s, a, "LOAD_FAILED");
				case "hashChanged" -> session.onChartHashChanged(m, s, a);
				case "continue", "continueRepeat" -> session.advanceFromResult(m, s, a);
				case "finish" -> {
					final int roundIdx = Math.max(0, Math.min(3, s - 1));
					if (session.settleCurrentStage(m, s, a, T863_NOTES[roundIdx], t863Inputs(roundIdx))) {
						settleCalls++;
					}
				}
				case "leave" -> session.leaveMatch();
				case "lock" -> lastLockAllowed = session.lockLocalPick(m);
				default -> throw new AssertionError("Unknown trace event: " + name);
			}
		}

		final JsonValue expect = trace.get("expect");
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (expect.has("state")) {
			assertEq(ArenaPhase.fromWireName(expect.getString("state")), snap.phase(), id + ": phase");
		}
		if (expect.has("stage")) {
			assertEq(expect.getInt("stage"), snap.stageIndex(), id + ": stage");
		}
		if (expect.has("inMatch")) {
			assertEq(expect.getBoolean("inMatch"), session.isInMatch(), id + ": inMatch");
		}
		if (expect.has("loadCalls")) {
			assertEq(expect.getInt("loadCalls"), loadCalls.get(), id + ": loadCalls");
		}
		if (expect.has("playCalls")) {
			assertEq(expect.getInt("playCalls"), playCalls.get(), id + ": playCalls");
		}
		if (expect.has("settleCalls")) {
			assertEq(expect.getInt("settleCalls"), settleCalls, id + ": settleCalls");
		}
		if (expect.has("screenAdvances")) {
			assertEq(expect.getInt("screenAdvances"), screenAdvances.get(), id + ": screenAdvances");
		}
		if (expect.has("restores")) {
			assertEq(expect.getInt("restores"), restores.get(), id + ": restores");
		}
		if (expect.has("lockAllowed")) {
			assertEq(expect.getBoolean("lockAllowed"), Boolean.TRUE.equals(lastLockAllowed), id + ": lockAllowed");
		}
		if (expect.has("emptyHint")) {
			assertEq(expect.getBoolean("emptyHint"), snap.blindPick().emptyPoolHint(), id + ": emptyHint");
		}
		if (expect.has("showRecovery")) {
			assertEq(expect.getBoolean("showRecovery"), snap.recoveryNotice(), id + ": showRecovery");
			if (expect.getBoolean("showRecovery")) {
				assertTrue(recoveryNotices.get() >= 1, id + ": recovery notice hook fired");
			}
		}
		if (expect.has("points")) {
			final JsonValue pts = expect.get("points");
			for (int i = 0; i < pts.size; i++) {
				assertEq(pts.getInt(i), snap.seats().get(i).totalPoints(), id + ": seat " + i + " pts");
			}
		}
	}

	private static int runBuiltIn36Traces() {
		int count = 0;
		// 6 ready permutations
		final String[][] perms3 = {
				{"ready", "deadline", "readyRepeat"},
				{"ready", "readyRepeat", "deadline"},
				{"deadline", "ready", "readyRepeat"},
				{"deadline", "readyRepeat", "ready"},
				{"readyRepeat", "ready", "deadline"},
				{"readyRepeat", "deadline", "ready"}
		};
		for (int i = 0; i < perms3.length; i++) {
			final String json = "{\"id\":\"bi-ready-" + (i + 1) + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "\"events\":["
					+ "{\"event\":\"" + perms3[i][0] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"" + perms3[i][1] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"" + perms3[i][2] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"loaded\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"loaded\",\"match\":11,\"stage\":1,\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"PLAY\",\"loadCalls\":1,\"playCalls\":1}}";
			runSingleTrace(new JsonReader().parse(json));
			count++;
		}
		// 12 advance permutations (stage 1 -> WAIT 2, stage 4 -> FINAL 4)
		final String[][] advPerms = {
				{"continue", "deadline", "continueRepeat"},
				{"continue", "continueRepeat", "deadline"},
				{"deadline", "continue", "continueRepeat"},
				{"deadline", "continueRepeat", "continue"},
				{"continueRepeat", "continue", "deadline"},
				{"continueRepeat", "deadline", "continue"}
		};
		for (int stage : new int[]{1, 4}) {
			final String expState = stage == 4 ? "FINAL" : "WAIT";
			final int expStage = stage == 4 ? 4 : 2;
			for (int i = 0; i < advPerms.length; i++) {
				final String json = "{\"id\":\"bi-adv-" + stage + "-" + (i + 1) + "\",\"startingState\":\"RESULT\",\"active\":{\"match\":11,\"stage\":" + stage + ",\"attempt\":1},"
						+ "\"events\":["
						+ "{\"event\":\"" + advPerms[i][0] + "\",\"match\":11,\"stage\":" + stage + ",\"attempt\":1},"
						+ "{\"event\":\"" + advPerms[i][1] + "\",\"match\":11,\"stage\":" + stage + ",\"attempt\":1},"
						+ "{\"event\":\"" + advPerms[i][2] + "\",\"match\":11,\"stage\":" + stage + ",\"attempt\":1}],"
						+ "\"expect\":{\"state\":\"" + expState + "\",\"stage\":" + expStage + ",\"settleCalls\":0,\"screenAdvances\":1}}";
				runSingleTrace(new JsonReader().parse(json));
				count++;
			}
		}
		// 4 duplicate finish traces
		final String[] dupPts = {"[2,1,0,0]", "[3,3,0,0]", "[5,4,0,0]", "[6,4,2,0]"};
		for (int st = 1; st <= 4; st++) {
			final String json = "{\"id\":\"bi-dup-" + st + "\",\"startingState\":\"PLAY\",\"active\":{\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
					+ "\"events\":[{\"event\":\"finish\",\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
					+ "{\"event\":\"finish\",\"match\":11,\"stage\":" + st + ",\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"RESULT\",\"settleCalls\":1,\"points\":" + dupPts[st - 1] + "}}";
			runSingleTrace(new JsonReader().parse(json));
			count++;
		}
		// 3 late finish traces
		for (int st = 2; st <= 4; st++) {
			final String json = "{\"id\":\"bi-late-" + st + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
					+ "\"events\":[{\"event\":\"finish\",\"match\":11,\"stage\":" + (st - 1) + ",\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"WAIT\",\"stage\":" + st + ",\"settleCalls\":0,\"points\":" + dupPts[st - 2] + "}}";
			runSingleTrace(new JsonReader().parse(json));
			count++;
		}
		// 9 stale / exit races (loaded, loadFailed, deadline) x (exit, old-attempt, old-match)
		for (String ev : new String[]{"loaded", "loadFailed", "deadline"}) {
			runSingleTrace(new JsonReader().parse(
					"{\"id\":\"bi-exit-" + ev + "\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
							+ "\"events\":[{\"event\":\"leave\",\"match\":11,\"stage\":1,\"attempt\":1},{\"event\":\"" + ev + "\",\"match\":11,\"stage\":1,\"attempt\":1}],"
							+ "\"expect\":{\"inMatch\":false,\"playCalls\":0,\"settleCalls\":0,\"restores\":1}}"));
			runSingleTrace(new JsonReader().parse(
					"{\"id\":\"bi-oldatt-" + ev + "\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":2},"
							+ "\"events\":[{\"event\":\"" + ev + "\",\"match\":11,\"stage\":1,\"attempt\":1}],"
							+ "\"expect\":{\"state\":\"LOADING\",\"playCalls\":0,\"settleCalls\":0}}"));
			runSingleTrace(new JsonReader().parse(
					"{\"id\":\"bi-oldmatch-" + ev + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
							+ "\"events\":[{\"event\":\"" + ev + "\",\"match\":10,\"stage\":1,\"attempt\":1}],"
							+ "\"expect\":{\"state\":\"WAIT\",\"playCalls\":0,\"settleCalls\":0}}"));
			count += 3;
		}
		// 2 edge traces: empty-pool & replaced-file
		runSingleTrace(new JsonReader().parse(
				"{\"id\":\"empty-pool\",\"startingState\":\"PICK\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
						+ "\"events\":[{\"event\":\"lock\",\"match\":11,\"stage\":1,\"attempt\":1}],"
						+ "\"expect\":{\"state\":\"PICK\",\"lockAllowed\":false,\"loadCalls\":0,\"emptyHint\":true}}"));
		runSingleTrace(new JsonReader().parse(
				"{\"id\":\"replaced-file\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
						+ "\"events\":[{\"event\":\"hashChanged\",\"match\":11,\"stage\":1,\"attempt\":1}],"
						+ "\"expect\":{\"playCalls\":0,\"settleCalls\":0,\"showRecovery\":true}}"));
		count += 2;
		return count;
	}

	private static void testCandidatePoolTableOrderHashAndBlindPick() throws IOException {
		final Path tmpDir = Files.createTempDirectory("arena-pool-test");
		try {
			final Path f1 = tmpDir.resolve("song_sl9.bms");
			final Path f1Dup = tmpDir.resolve("song_sl9_copy.bms");
			final Path f2 = tmpDir.resolve("song_sl10.bms");
			final Path f3 = tmpDir.resolve("song_st0.bms");
			final Path f4 = tmpDir.resolve("song_md5only.bms");
			Files.writeString(f1, "#TITLE DuplicateTitle\n#00111:01\n", StandardCharsets.UTF_8);
			Files.writeString(f1Dup, "#TITLE DuplicateTitle\n#00111:01\n", StandardCharsets.UTF_8);
			Files.writeString(f2, "#TITLE DuplicateTitle\n#00111:02\n", StandardCharsets.UTF_8);
			Files.writeString(f3, "#TITLE StellaZero\n#00111:03\n", StandardCharsets.UTF_8);
			Files.writeString(f4, "#TITLE LegacyMd5\n#00111:04\n", StandardCharsets.UTF_8);

			final String shaF1 = ArenaCandidatePool.hashFile(f1, "SHA-256");
			final String shaF2 = ArenaCandidatePool.hashFile(f2, "SHA-256");
			final String shaF3 = ArenaCandidatePool.hashFile(f3, "SHA-256");
			final String md5F4 = ArenaCandidatePool.hashFile(f4, "MD5");

			final SongData s1 = makeSong("DuplicateTitle", shaF1, "", 7, 11, 1500, f1);
			final SongData s1Dup = makeSong("DuplicateTitle", shaF1, "", 7, 11, 1500, f1Dup);
			final SongData s2 = makeSong("DuplicateTitle", shaF2, "", 7, 12, 1800, f2);
			final SongData s3 = makeSong("StellaZero", shaF3, "", 7, 12, 2200, f3);
			final SongData s4 = makeSong("LegacyMd5", "", md5F4, 7, 10, 1200, f4);
			final SongData s14k = makeSong("WrongModeDP", SHA_4, "", 14, 12, 2000, f3);

			// Real TableData folder order: sl9 -> sl10 -> st0 (lexically "sl10" < "sl9", so table order MUST win!)
			final TableData table = new TableData();
			table.setName("Satellite + Stella");
			final TableData.TableFolder sl9 = new TableData.TableFolder();
			sl9.setName("sl9");
			sl9.setSong(new SongData[]{s1});
			final TableData.TableFolder sl10 = new TableData.TableFolder();
			sl10.setName("sl10");
			sl10.setSong(new SongData[]{s2});
			final TableData.TableFolder st0 = new TableData.TableFolder();
			st0.setName("st0");
			st0.setSong(new SongData[]{s3});
			table.setFolder(new TableData.TableFolder[]{sl9, sl10, st0});

			final ArenaCandidatePool pool = ArenaCandidatePool.build(
					List.of(s3, s2, s1, s1Dup, s4, s14k), 7, table, null, true);
			// 14K excluded; s1 & s1Dup deduplicated by SHA-256; s1 & s2 kept distinct despite identical title!
			assertEq(4, pool.size(), "Dedup & mode filter count");
			assertEq("sl9", pool.candidates().get(0).difficultyLabel(), "Table order 0: sl9 before sl10");
			assertEq("sl10", pool.candidates().get(1).difficultyLabel(), "Table order 1: sl10");
			assertEq("st0", pool.candidates().get(2).difficultyLabel(), "Table order 2: st0");
			assertEq("md5:" + md5F4, pool.candidates().get(3).identity().canonicalKey(), "MD5 fallback kept locally");

			// Wire export strictly SHA-256 only (never MD5 or paths)
			final List<String> wireHashes = pool.exportWireSha256List(4000);
			assertEq(3, wireHashes.size(), "Wire hashes exclude MD5-only chart");
			assertTrue(wireHashes.contains(shaF1) && wireHashes.contains(shaF2) && wireHashes.contains(shaF3), "All SHA-256 exported");

			// Pre-load file hash verification detects tamper & deletion
			final ArenaModels.ArenaCandidate c1 = pool.findBySha256(shaF1);
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1), "Intact file verifies true");
			Files.writeString(f1, "#TITLE Tampered\n", StandardCharsets.UTF_8);
			assertTrue(!ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1), "Tampered file verifies false");
			Files.delete(f1);
			assertTrue(!ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1), "Deleted file verifies false");

			// Blind-pick secrecy: opponent picks hidden until all seats lock
			final ArenaSession session = new ArenaSession();
			session.openLocalMatch("SECRECY", ArenaMode.SCORE_4P, "sl9~st0", sampleSeats(), pool, ArenaPlayPolicy.ARENA_DEFAULT);
			assertTrue(session.beginPick(session.getMatchId()), "Enter PICK");
			assertTrue(session.submitSeatPick(session.getMatchId(), 1, pool.candidates().get(1)), "Seat 1 locks");
			assertTrue(session.submitSeatPick(session.getMatchId(), 2, pool.candidates().get(2)), "Seat 2 locks");
			final ArenaModels.ArenaSessionSnapshot hiddenSnap = session.snapshot();
			assertTrue(!hiddenSnap.blindPick().revealed(), "Still hidden before all seats lock");
			assertTrue(hiddenSnap.revealedTracks().isEmpty(), "No opponent picks leaked in snapshot");
			assertTrue(hiddenSnap.blindPick().seatLockedFlags().get(1), "Seat 1 lock flag visible");
			assertTrue(!hiddenSnap.blindPick().seatLockedFlags().get(0), "Seat 0 still unlocked");

			// Lock remaining seats -> reveals all 4 and enters WAIT
			assertTrue(session.lockLocalPick(session.getMatchId()), "Local seat 0 locks");
			assertTrue(session.submitSeatPick(session.getMatchId(), 3, pool.candidates().get(3)), "Seat 3 locks");
			final ArenaModels.ArenaSessionSnapshot revealedSnap = session.snapshot();
			assertEq(ArenaPhase.WAIT, revealedSnap.phase(), "Enters WAIT on full lock");
			assertTrue(revealedSnap.blindPick().revealed(), "Tracks revealed");
			assertEq(4, revealedSnap.revealedTracks().size(), "All 4 tracks revealed");
		} finally {
			Files.walk(tmpDir)
					.sorted((a, b) -> b.compareTo(a))
					.forEach(p -> {
						try {
							Files.deleteIfExists(p);
						} catch (IOException ignored) {
						}
					});
		}
	}

	private static void testLocalBotDeterminismAndFullMatch() {
		final ArenaCandidatePool pool = ArenaCandidatePool.fromCandidates(sampleCandidates());

		// Run two independent sessions with identical seed but wildly different human EX scores.
		// Bot picks, mid-song telemetry, and final stage scores must be byte-for-byte identical.
		final ArenaSession sA = new ArenaSession();
		final LocalBotArenaTransport tA = new LocalBotArenaTransport(sA, "BURANKA", 424242L);
		final ArenaSession sB = new ArenaSession();
		final LocalBotArenaTransport tB = new LocalBotArenaTransport(sB, "BURANKA", 424242L);

		tA.createRoom("LOCAL-A", ArenaMode.SCORE_4P, "sl10", pool).join();
		tB.createRoom("LOCAL-B", ArenaMode.SCORE_4P, "sl10", pool).join();
		tA.setReady(true).join();
		tB.setReady(true).join();
		tA.submitBlindPick(pool.candidates().get(0)).join();
		tB.submitBlindPick(pool.candidates().get(0)).join();

		assertEq(sA.snapshot().revealedTracks().size(), 4, "4 tracks revealed");
		for (int i = 0; i < 4; i++) {
			assertEq(
					sA.snapshot().revealedTracks().get(i).candidate().identity().canonicalKey(),
					sB.snapshot().revealedTracks().get(i).candidate().identity().canonicalKey(),
					"Deterministic bot pick track " + (i + 1));
		}

		// Play all 4 stages to FINAL
		for (int stage = 1; stage <= 4; stage++) {
			tA.setReady(true).join();
			tB.setReady(true).join();
			tA.reportLoadState(ArenaSeatPlayState.LOADED).join();
			tB.reportLoadState(ArenaSeatPlayState.LOADED).join();

			// Mid-song telemetry: Human A has 1900 EX, Human B has 400 EX at 50% progress
			tA.sendLiveProgress(new ArenaModels.ArenaLiveTelemetry(1900, 1000, 2000, 2, 500, "NORMAL", 100f, true, false, false, 1));
			tB.sendLiveProgress(new ArenaModels.ArenaLiveTelemetry(400, 1000, 2000, 120, 10, "NORMAL", 22f, true, false, false, 1));

			for (int seat = 1; seat < 4; seat++) {
				assertEq(
						sA.snapshot().seats().get(seat).live().exScore(),
						sB.snapshot().seats().get(seat).live().exScore(),
						"Zero rubber-banding: bot live EX matches independent of human score (seat " + seat + ")");
			}

			tA.submitStageFinish(new ArenaMatchRules.SeatStageInput(0, 3900, 4, 2000, false, false), 2000, "NORMAL", true).join();
			tB.submitStageFinish(new ArenaMatchRules.SeatStageInput(0, 900, 240, 2000, false, false), 2000, "NORMAL", true).join();

			final ArenaMatchRules.StageSettlement resA = sA.snapshot().latestStageResult();
			final ArenaMatchRules.StageSettlement resB = sB.snapshot().latestStageResult();
			for (int seat = 1; seat < 4; seat++) {
				assertEq(resA.bySeat().get(seat).exScore(), resB.bySeat().get(seat).exScore(),
						"Deterministic bot final EX seat " + seat + " stage " + stage);
				assertEq(resA.bySeat().get(seat).bp(), resB.bySeat().get(seat).bp(),
						"Deterministic bot final BP seat " + seat + " stage " + stage);
			}

			tA.advanceStage().join();
			tB.advanceStage().join();
		}

		assertEq(ArenaPhase.FINAL, sA.getPhase(), "Reached FINAL after stage 4");
		final long oldMatchId = sA.getMatchId();
		tA.requestRematch().join();
		assertEq(ArenaPhase.LOBBY, sA.getPhase(), "Rematch returns to LOBBY");
		assertTrue(sA.getMatchId() > oldMatchId, "Rematch increments matchId");
		assertEq(0, sA.snapshot().seats().get(0).totalPoints(), "Rematch resets totals");
		tA.close();
		tB.close();
	}

	private static void testRiceIrTransportContractAndAuthSecurity() throws Exception {
		final String secretToken = "rice_secret_token_DO_NOT_LEAK_998877";
		final List<String> seenAuthHeaders = new CopyOnWriteArrayList<>();
		final List<String> seenQueries = new CopyOnWriteArrayList<>();
		final List<String> seenPaths = new CopyOnWriteArrayList<>();
		final List<String> seenBodies = new CopyOnWriteArrayList<>();

		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		final AtomicInteger rev = new AtomicInteger(1);
		server.createContext("/", (HttpExchange ex) -> {
			final String method = ex.getRequestMethod();
			final String path = ex.getRequestURI().getPath();
			final String query = ex.getRequestURI().getRawQuery();
			final String auth = ex.getRequestHeaders().getFirst("Authorization");
			final String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			seenPaths.add(method + " " + path);
			if (auth != null) seenAuthHeaders.add(auth);
			if (query != null) seenQueries.add(query);
			seenBodies.add(body);

			int status = 200;
			String resp = "{\"ok\":true}";
			if ("GET".equals(method) && "/api/arena/rooms".equals(path)) {
				resp = "{\"rooms\":[{\"code\":\"ab12cd34\",\"name\":\"Test Room\",\"mode\":\"4P_SCORE\",\"diffRange\":\"sl10\",\"phase\":\"LOBBY\",\"playerCount\":1,\"maxPlayers\":4,\"updatedAt\":1700000000000}]}";
			} else if ("POST".equals(method) && "/api/arena/rooms".equals(path)) {
				status = 201;
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "", 0, "LOBBY", "IDLE") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/library".equals(path)) {
				resp = "{\"ok\":true,\"libraryCount\":2,\"commonChartCount\":2,\"commonHashes\":[\"" + SHA_1 + "\",\"" + SHA_2 + "\"]}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/ready".equals(path)) {
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "am_ab12cd34_m0001_s1", 1, "PICKING", "READY") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/pick".equals(path)) {
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "am_ab12cd34_m0001_s1", 1, "TITLE_WAIT", "LOADING") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/load-state".equals(path)) {
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "am_ab12cd34_m0001_s1", 1, "PLAYING", "PLAYING") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/stage-finish".equals(path)) {
				resp = "{\"ok\":true,\"duplicate\":false,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "am_ab12cd34_m0001_s1", 1, "RESULT", "FINISHED") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/ws-ticket".equals(path)) {
				resp = "{\"ok\":true,\"ticket\":\"wst_ephemeral_ticket_12345\",\"expiresAt\":1700000030000}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/rematch".equals(path)) {
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 2, "am_ab12cd34_m0002", "", 0, "LOBBY", "IDLE") + "}";
			} else if ("POST".equals(method) && "/api/arena/rooms/ab12cd34/leave".equals(path)) {
				resp = "{\"ok\":true,\"deleted\":true}";
			} else if ("DELETE".equals(method) && "/api/arena/rooms/ab12cd34".equals(path)) {
				resp = "{\"ok\":true,\"deleted\":true}";
			} else if (path.startsWith("/ws/arena/")) {
				// Return 426 cleanly so createRoom's best-effort WS upgrade doesn't hang
				status = 426;
				resp = "{\"error\":\"Expected WebSocket\"}";
			}
			final byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(status, bytes.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(bytes);
			}
		});
		server.start();
		try {
			final String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			final ArenaSession session = new ArenaSession();
			final RiceIrArenaTransport transport = new RiceIrArenaTransport(session, baseUrl, secretToken, "buranka");
			final ArenaCandidatePool pool = ArenaCandidatePool.fromCandidates(sampleCandidates());

			// 1) List rooms
			final List<ArenaModels.ArenaRoomSummary> rooms = transport.listRooms().get(5, TimeUnit.SECONDS);
			assertEq(1, rooms.size(), "Listed 1 room");
			assertEq("ab12cd34", rooms.get(0).code(), "Room code parsed");

			// 2) Create room + sync library (SHA-256 only, zero local path)
			transport.createRoom("Test Room", ArenaMode.SCORE_4P, "sl10", pool).get(5, TimeUnit.SECONDS);
			assertEq("am_ab12cd34_m0001", session.getWireMatchId(), "Wire matchId stored");
			assertEq(ArenaPhase.LOBBY, session.getPhase(), "Online LOBBY");

			final List<String> common = transport.syncLibrary(pool).get(5, TimeUnit.SECONDS);
			assertEq(2, common.size(), "Common chart intersection returned");
			assertEq(2, session.getCandidatePool().size(), "Local candidate pool narrowed to common intersection");

			// 3) Ready -> PICK -> Blind Pick -> TITLE_WAIT -> load-state -> PLAYING -> stage-finish -> RESULT
			transport.setReady(true).get(5, TimeUnit.SECONDS);
			assertEq(ArenaPhase.PICK, session.getPhase(), "PICK phase");
			transport.submitBlindPick(pool.candidates().get(0)).get(5, TimeUnit.SECONDS);
			assertEq(ArenaPhase.WAIT, session.getPhase(), "WAIT phase");
			transport.reportLoadState(ArenaSeatPlayState.LOADED).get(5, TimeUnit.SECONDS);
			assertEq(ArenaPhase.PLAY, session.getPhase(), "PLAY phase");

			// 4) WS incoming messages: valid progress updates seat, stale seq & stale roomRevision rejected!
			transport.handleIncomingWsMessage("{\"type\":\"progress\",\"roomRevision\":10,\"matchId\":\"am_ab12cd34_m0001\",\"stageIndex\":1,\"handle\":\"buranka\",\"seq\":5,\"loadState\":\"PLAYING\",\"ex\":1234,\"bp\":6,\"judgedNotes\":700,\"totalNotes\":2000,\"combo\":320,\"gaugeType\":\"NORMAL\",\"gaugePct\":92.5,\"alive\":true}");
			assertEq(1234, session.snapshot().seats().get(0).live().exScore(), "WS progress seq=5 applied");
			transport.handleIncomingWsMessage("{\"type\":\"progress\",\"roomRevision\":10,\"matchId\":\"am_ab12cd34_m0001\",\"stageIndex\":1,\"handle\":\"buranka\",\"seq\":3,\"loadState\":\"PLAYING\",\"ex\":500,\"bp\":99,\"judgedNotes\":300,\"totalNotes\":2000,\"combo\":10,\"gaugeType\":\"NORMAL\",\"gaugePct\":50.0,\"alive\":true}");
			assertEq(1234, session.snapshot().seats().get(0).live().exScore(), "Stale WS progress seq=3 rejected");

			final long highRev = session.getRoomRevision();
			transport.handleIncomingWsMessage("{\"type\":\"room\",\"state\":" + mockRoomStateJson("ab12cd34", (int) (highRev - 1), 1, "am_ab12cd34_m0001", "", 0, "LOBBY", "IDLE") + "}");
			assertEq(ArenaPhase.PLAY, session.getPhase(), "Stale roomRevision rejected without rolling back PLAY");

			transport.submitStageFinish(new ArenaMatchRules.SeatStageInput(0, 3800, 12, 2000, false, false), 2000, "NORMAL", true).get(5, TimeUnit.SECONDS);
			assertEq(ArenaPhase.RESULT, session.getPhase(), "RESULT phase");

			// 5) WS ticket + URI security (NEVER ?token= in URL!)
			final RiceIrArenaTransport.WsTicket ticket = transport.requestWsTicket("ab12cd34").get(5, TimeUnit.SECONDS);
			assertEq("wst_ephemeral_ticket_12345", ticket.ticket(), "WS ticket issued");
			final URI wsNoTicket = transport.buildWsUri("ab12cd34", null);
			assertTrue(!wsNoTicket.toString().contains("token="), "WS URI has zero token query");
			assertTrue(!wsNoTicket.toString().contains(secretToken), "WS URI never embeds Bearer secret");
			final URI wsWithTicket = transport.buildWsUri("ab12cd34", ticket.ticket());
			assertTrue(wsWithTicket.toString().endsWith("/ws/arena/ab12cd34?ticket=wst_ephemeral_ticket_12345"), "Ticket URI formatted cleanly");

			// 6) Secret redaction
			final String redacted = RiceIrArenaTransport.redactSecrets(
					"Failed Authorization: Bearer " + secretToken + " on wss://x/ws/arena/a?ticket=wst_123&token=abc");
			assertTrue(!redacted.contains(secretToken), "Bearer token redacted");
			assertTrue(!redacted.contains("wst_123"), "Ticket redacted");
			assertTrue(!redacted.contains("=abc"), "Token query redacted");

			// 7) Rematch -> matchSeq=2 -> room_deleted -> leave
			transport.requestRematch().get(5, TimeUnit.SECONDS);
			assertEq("am_ab12cd34_m0002", session.getWireMatchId(), "Rematch advanced wire matchId");
			transport.handleIncomingWsMessage("{\"type\":\"room_deleted\",\"code\":\"ab12cd34\"}");
			assertTrue(!session.isActive(), "room_deleted exited session cleanly");

			// 8) Verify auth header was sent and NO query ever carried token, and NO body leaked local filesystem paths
			assertTrue(seenAuthHeaders.stream().allMatch(h -> h.equals("Bearer " + secretToken)), "All auth requests used Bearer header");
			assertTrue(seenQueries.stream().noneMatch(q -> q.contains("token") || q.contains(secretToken)), "Zero tokens in any request URL");
			assertTrue(seenBodies.stream().noneMatch(b -> b.contains("C:\\") || b.contains("D:\\") || b.contains("/tmp/")), "Zero local file paths in wire payloads");

			transport.close();
		} finally {
			server.stop(0);
		}
	}

	/**
	 * Verifies D2 #delivery #1446 online blind-pick intersection invariants:
	 * <ul>
	 *   <li>Distinguishes "unknown / not yet received" from "explicitly empty []".</li>
	 *   <li>Recomputes intersection from immutable rawLocalPool on every update: [A,B] -> [] -> [B].</li>
	 *   <li>Blocks lockLocalPick whenever intersection is unknown or empty.</li>
	 *   <li>Drops late common-charts responses from an older room or stale roomRevision.</li>
	 *   <li>Handles count-only snapshots (commonChartCount == 0 vs commonChartCount > 0 without hashes).</li>
	 * </ul>
	 */
	private static void testOnlineCommonIntersectionEdgeCases() throws Exception {
		final ArenaCandidatePool rawPool = ArenaCandidatePool.fromCandidates(sampleCandidates());
		final ArenaSession session = new ArenaSession();
		session.setCandidatePool(rawPool);

		// 1) Snapshot with only commonChartCount=2 (no commonHashes yet) -> unknown, pool empty, lock DENIED
		assertTrue(session.applyRemoteRoomState(
				2L, "room_a", "Room A", ArenaMode.SCORE_4P, "sl10", ArenaPhase.PICK,
				1L, "am_room_a_m0001", "am_room_a_m0001_s1", 1, 4,
				sampleSeats(), List.of(), List.of(), 0L, null, 2), "Apply count-only snapshot");
		assertTrue(!session.isOnlineIntersectionKnown(), "Count-only (>0) leaves intersection unknown");
		assertEq(0, session.getCandidatePool().size(), "Unknown intersection exposes 0 pickable charts (never whole local library)");
		assertTrue(!session.lockLocalPick(1L), "Lock forbidden while intersection unknown");

		// 2) [A, B] arrives -> 2 pickable charts, rawLocalPool still has all 4
		assertTrue(session.applyOnlineCommonHashes("room_a", 2L, List.of(SHA_1, SHA_2)), "Apply [A,B]");
		assertTrue(session.isOnlineIntersectionKnown(), "Intersection known after [A,B]");
		assertEq(2, session.getCandidatePool().size(), "[A,B] pickable size == 2");
		assertEq(4, session.getRawLocalPool().size(), "rawLocalPool preserved intact");

		// 3) Explicit empty [] arrives (e.g. disjoint player joins) -> 0 pickable charts (never whole library), lock DENIED
		assertTrue(session.applyOnlineCommonHashes("room_a", 3L, List.of()), "Apply explicit []");
		assertTrue(session.isOnlineIntersectionKnown(), "Explicit [] is known-empty");
		assertEq(0, session.getCandidatePool().size(), "Explicit [] clears pickable pool");
		assertTrue(session.snapshot().blindPick().emptyPoolHint(), "emptyPoolHint true on explicit []");
		assertTrue(!session.lockLocalPick(1L), "Lock forbidden on explicit empty intersection");

		// 4) [B] arrives later (e.g. disjoint player leaves) -> recomputed from rawLocalPool, restores [B]!
		assertTrue(session.applyOnlineCommonHashes("room_a", 4L, List.of(SHA_2)), "Apply [B] after []");
		assertEq(1, session.getCandidatePool().size(), "[A,B]->[]->[B] restores [B] from rawLocalPool");
		assertEq(SHA_2, session.getCandidatePool().candidates().get(0).identity().wireSha256(), "Restored chart is B");

		// 5) Stale revision & wrong room code late responses are dropped
		assertTrue(!session.applyOnlineCommonHashes("room_a", 3L, List.of(SHA_1, SHA_2, SHA_3)), "Stale revision rejected");
		assertTrue(!session.applyOnlineCommonHashes("old_room", 99L, List.of(SHA_1, SHA_2, SHA_3)), "Old room late response rejected");
		assertEq(1, session.getCandidatePool().size(), "Pool unchanged after stale/old-room responses");

		// 6) Count-only snapshot with commonChartCount=0 clears pool & blocks lock; count drift (>0) invalidates until fetched
		assertTrue(session.applyRemoteRoomState(
				5L, "room_a", "Room A", ArenaMode.SCORE_4P, "sl10", ArenaPhase.PICK,
				1L, "am_room_a_m0001", "am_room_a_m0001_s1", 1, 4,
				sampleSeats(), List.of(), List.of(), 0L, null, 0), "Apply count=0 snapshot");
		assertEq(0, session.getCandidatePool().size(), "count=0 clears pickable pool");
		assertTrue(!session.lockLocalPick(1L), "Lock forbidden on count=0");

		assertTrue(session.applyRemoteRoomState(
				6L, "room_a", "Room A", ArenaMode.SCORE_4P, "sl10", ArenaPhase.PICK,
				1L, "am_room_a_m0001", "am_room_a_m0001_s1", 1, 4,
				sampleSeats(), List.of(), List.of(), 0L, null, 3), "Apply drifted count=3 without hashes");
		assertTrue(!session.isOnlineIntersectionKnown(), "Drifted count without hashes marks intersection unknown");
		assertEq(0, session.getCandidatePool().size(), "Drifted count without hashes hides stale pool");
		assertTrue(!session.lockLocalPick(1L), "Lock forbidden until hashes fetched");

		// 7) Live RiceIrArenaTransport.syncLibrary with explicit commonHashes=[] MUST narrow to empty (never show full local library)
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		final AtomicInteger syncCall = new AtomicInteger(0);
		server.createContext("/", (HttpExchange ex) -> {
			final String path = ex.getRequestURI().getPath();
			String resp = "{\"ok\":true}";
			int status = 200;
			if ("POST".equals(ex.getRequestMethod()) && "/api/arena/rooms".equals(path)) {
				status = 201;
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("rm_empty", 2, 1, "am_rm_empty_m0001", "", 0, "PICKING", "IDLE") + "}";
			} else if ("POST".equals(ex.getRequestMethod()) && "/api/arena/rooms/rm_empty/library".equals(path)) {
				final int n = syncCall.incrementAndGet();
				if (n == 1) {
					resp = "{\"ok\":true,\"code\":\"rm_empty\",\"roomRevision\":3,\"commonChartState\":\"READY\",\"libraryCount\":4,\"commonChartCount\":2,\"commonHashes\":[\"" + SHA_1 + "\",\"" + SHA_2 + "\"]}";
				} else if (n == 2) {
					resp = "{\"ok\":true,\"code\":\"rm_empty\",\"roomRevision\":4,\"commonChartState\":\"EMPTY\",\"libraryCount\":4,\"commonChartCount\":0,\"commonHashes\":[]}";
				} else if (n == 3) {
					resp = "{\"ok\":true,\"code\":\"rm_empty\",\"roomRevision\":5,\"commonChartState\":\"UNKNOWN\",\"libraryCount\":4,\"commonChartCount\":0,\"commonHashes\":[]}";
				} else {
					resp = "{\"ok\":true,\"code\":\"rm_empty\",\"roomRevision\":6,\"commonChartState\":\"READY\",\"libraryCount\":4,\"commonChartCount\":1,\"commonHashes\":[\"" + SHA_2 + "\"]}";
				}
			} else if (path.startsWith("/ws/arena/")) {
				status = 426;
				resp = "{\"error\":\"Expected WebSocket\"}";
			}
			final byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(status, bytes.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(bytes);
			}
		});
		server.start();
		try {
			final ArenaSession s2 = new ArenaSession();
			final RiceIrArenaTransport tr = new RiceIrArenaTransport(s2, "http://127.0.0.1:" + server.getAddress().getPort(), "tok_test", "buranka");
			tr.createRoom("EmptyTest", ArenaMode.SCORE_4P, "sl10", rawPool).get(5, TimeUnit.SECONDS);
			assertEq(0, s2.getCandidatePool().size(), "Before syncLibrary, online pool stays empty");

			tr.syncLibrary(rawPool).get(5, TimeUnit.SECONDS);
			assertEq(2, s2.getCandidatePool().size(), "syncLibrary #1 -> [A,B]");

			tr.syncLibrary(rawPool).get(5, TimeUnit.SECONDS);
			assertEq(0, s2.getCandidatePool().size(), "syncLibrary #2 -> explicit EMPTY leaves 0 pickable charts");
			assertTrue(s2.isOnlineIntersectionKnown(), "syncLibrary #2 -> EMPTY is known-empty");
			assertTrue(!s2.lockLocalPick(s2.getMatchId()), "Cannot lock when syncLibrary returned EMPTY");

			tr.syncLibrary(rawPool).get(5, TimeUnit.SECONDS);
			assertEq(0, s2.getCandidatePool().size(), "syncLibrary #3 -> UNKNOWN leaves 0 pickable charts");
			assertTrue(!s2.isOnlineIntersectionKnown(), "syncLibrary #3 -> UNKNOWN distinguished from EMPTY");
			assertTrue(!s2.lockLocalPick(s2.getMatchId()), "Cannot lock when syncLibrary returned UNKNOWN");

			tr.syncLibrary(rawPool).get(5, TimeUnit.SECONDS);
			assertEq(1, s2.getCandidatePool().size(), "syncLibrary #4 -> [B] restored cleanly");
			assertEq(SHA_2, s2.getCandidatePool().candidates().get(0).identity().wireSha256(), "syncLibrary #4 chart == B");
			tr.close();
		} finally {
			server.stop(0);
		}
	}

	/**
	 * Executes all 7 stage cases and 3 standings cases from D2's T1069 {@code policy-cases.json}
	 * (both directly from disk when present and via embedded assertions for standalone builds).
	 */
	private static void testT1069PolicyCasesGolden() throws IOException {
		final Path policyPath = Path.of("..", "..", "bench", "runs", "20270101-d2-arena-skin", "policy-cases.json").normalize();
		if (Files.isRegularFile(policyPath)) {
			final JsonValue root = new JsonReader().parse(Files.readString(policyPath, StandardCharsets.UTF_8));
			final JsonValue stages = root.get("stage");
			assertTrue(stages != null && stages.size == 7, "T1069 policy-cases.json has 7 stage cases");
			for (JsonValue sc : stages) {
				final String name = sc.getString("name");
				final int notes = sc.getInt("notes");
				final JsonValue ex = sc.get("ex");
				final JsonValue bp = sc.get("bp");
				final JsonValue inactiveArr = sc.get("inactive");
				final Set<Integer> inactive = new java.util.HashSet<>();
				for (JsonValue in : inactiveArr) inactive.add(in.asInt());
				final List<ArenaMatchRules.SeatStageInput> inputs = new ArrayList<>();
				for (int i = 0; i < ex.size; i++) {
					inputs.add(new ArenaMatchRules.SeatStageInput(i, ex.getInt(i), bp.getInt(i), notes, inactive.contains(i), false));
				}
				final ArenaMatchRules.StageSettlement st = ArenaMatchRules.settleStage(1, notes, inputs);
				final JsonValue expRanks = sc.get("activeRanks");
				final JsonValue expPts = sc.get("points");
				for (int i = 0; i < expPts.size; i++) {
					assertEq(expPts.getInt(i), st.bySeat().get(i).points(), "T1069 stage '" + name + "' seat " + i + " pts");
					if (!expRanks.get(i).isNull()) {
						assertEq(expRanks.getInt(i), st.bySeat().get(i).rank(), "T1069 stage '" + name + "' seat " + i + " rank");
					}
				}
			}

			final JsonValue standings = root.get("standings");
			assertTrue(standings != null && standings.size == 3, "T1069 policy-cases.json has 3 standings cases");
			int idx = 0;
			for (JsonValue stCase : standings) {
				final JsonValue pts = stCase.get("points");
				final JsonValue ex = stCase.get("ex");
				final JsonValue bp = stCase.get("bp");
				final JsonValue expRanks = stCase.get("rank");
				final List<ArenaMatchRules.SeatStageOutcome> outcomes = new ArrayList<>();
				for (int s = 0; s < pts.size; s++) {
					outcomes.add(new ArenaMatchRules.SeatStageOutcome(s, ex.getInt(s), bp.getInt(s), 1, pts.getInt(s), false, false));
				}
				final List<ArenaMatchRules.StandingRow> rows = ArenaMatchRules.computeStandings(
						pts.size, List.of(new ArenaMatchRules.StageSettlement(1, 10000, outcomes)));
				final int[] actualRankBySeat = new int[pts.size];
				for (ArenaMatchRules.StandingRow r : rows) {
					actualRankBySeat[r.seatIndex()] = r.rank();
				}
				for (int s = 0; s < expRanks.size; s++) {
					assertEq(expRanks.getInt(s), actualRankBySeat[s], "T1069 standings #" + idx + " seat " + s + " rank");
				}
				idx++;
			}
		}

		// Built-in verification of two-quit (0/2/2/0) & all-quit (0/0/0/0) edge cases from T1069
		final ArenaMatchRules.StageSettlement twoQuit = ArenaMatchRules.settleStage(1, 1000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 1900, 0, 1000, true, false),
				new ArenaMatchRules.SeatStageInput(1, 1840, 4, 1000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 1840, 8, 1000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 1820, 3, 1000, true, false)));
		assertEq(0, twoQuit.bySeat().get(0).points(), "two-quit seat 0");
		assertEq(2, twoQuit.bySeat().get(1).points(), "two-quit seat 1");
		assertEq(2, twoQuit.bySeat().get(2).points(), "two-quit seat 2");
		assertEq(0, twoQuit.bySeat().get(3).points(), "two-quit seat 3");
		assertEq(1, twoQuit.bySeat().get(1).rank(), "two-quit active rank 1");
		assertEq(1, twoQuit.bySeat().get(2).rank(), "two-quit active rank 1 tie");

		final ArenaMatchRules.StageSettlement allQuit = ArenaMatchRules.settleStage(1, 1000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 1900, 0, 1000, true, false),
				new ArenaMatchRules.SeatStageInput(1, 1840, 4, 1000, true, false),
				new ArenaMatchRules.SeatStageInput(2, 1830, 8, 1000, true, false),
				new ArenaMatchRules.SeatStageInput(3, 1820, 3, 1000, true, false)));
		for (int s = 0; s < 4; s++) {
			assertEq(0, allQuit.bySeat().get(s).points(), "all-quit seat " + s + " = 0");
		}
	}

	private static String mockRoomStateJson(
			String code,
			int revision,
			int matchSeq,
			String matchId,
			String stageId,
			int stageIndex,
			String phase,
			String loadState) {
		return "{"
				+ "\"code\":\"" + code + "\","
				+ "\"name\":\"Test Room\","
				+ "\"mode\":\"4P_SCORE\","
				+ "\"diffRange\":\"sl10\","
				+ "\"phase\":\"" + phase + "\","
				+ "\"roomRevision\":" + revision + ","
				+ "\"matchSeq\":" + matchSeq + ","
				+ "\"matchId\":\"" + matchId + "\","
				+ "\"stageId\":\"" + stageId + "\","
				+ "\"stageIndex\":" + stageIndex + ","
				+ "\"trackIndex\":" + stageIndex + ","
				+ "\"totalTracks\":4,"
				+ "\"commonChartCount\":2,"
				+ "\"tracks\":[{\"stageIndex\":1,\"stageId\":\"" + matchId + "_s1\",\"pickedBy\":\"buranka\",\"revealed\":true,\"chart\":{\"sha256\":\"" + SHA_1 + "\",\"title\":\"Track 1\",\"level\":12,\"totalNotes\":2000}}],"
				+ "\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":true,\"loadState\":\"" + loadState + "\",\"libraryCount\":2,\"pickLocked\":true,\"points\":0,\"totalEx\":0,\"totalBp\":0,\"currentEx\":0,\"currentRate\":0,\"currentBp\":0,\"currentCombo\":0,\"judgedNotes\":0,\"totalNotes\":2000,\"gaugeType\":\"NORMAL\",\"gaugePct\":100,\"alive\":true,\"lastSeq\":0,\"lastSeenAt\":1700000000000}],"
				+ "\"stageResults\":[],"
				+ "\"standings\":[],"
				+ "\"updatedAt\":1700000000000"
				+ "}";
	}

	private static final int[] T863_NOTES = {2180, 1940, 2460, 1752};
	private static final int[][] T863_EX = {
			{3912, 3864, 3790, 3718},
			{3420, 3500, 3300, 3290},
			{4460, 4380, 4130, 4120},
			{3028, 2946, 3090, 2917}
	};
	private static final int[][] T863_BP = {
			{18, 24, 31, 39},
			{19, 15, 32, 35},
			{15, 21, 31, 36},
			{22, 28, 18, 36}
	};

	private static List<ArenaMatchRules.SeatStageInput> t863Inputs(int roundIdx) {
		final List<ArenaMatchRules.SeatStageInput> list = new ArrayList<>(4);
		for (int s = 0; s < 4; s++) {
			list.add(new ArenaMatchRules.SeatStageInput(s, T863_EX[roundIdx][s], T863_BP[roundIdx][s], T863_NOTES[roundIdx], false, false));
		}
		return list;
	}

	private static List<ArenaMatchRules.StageSettlement> buildT863Settlements(int rounds) {
		final List<ArenaMatchRules.StageSettlement> out = new ArrayList<>();
		for (int r = 0; r < rounds; r++) {
			out.add(ArenaMatchRules.settleStage(r + 1, T863_NOTES[r], t863Inputs(r)));
		}
		return out;
	}

	private static List<ArenaModels.ArenaSeat> sampleSeats() {
		return List.of(
				new ArenaModels.ArenaSeat(0, "p1", "P1", true, false, 1.0, true, false, ArenaSeatPlayState.IDLE, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY),
				new ArenaModels.ArenaSeat(1, "p2", "P2", false, true, 0.90, true, false, ArenaSeatPlayState.IDLE, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY),
				new ArenaModels.ArenaSeat(2, "p3", "P3", false, true, 0.85, true, false, ArenaSeatPlayState.IDLE, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY),
				new ArenaModels.ArenaSeat(3, "p4", "P4", false, true, 0.80, true, false, ArenaSeatPlayState.IDLE, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY));
	}

	private static List<ArenaModels.ArenaCandidate> sampleCandidates() {
		return List.of(
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_1, ""), "Track 1", "", "Artist A", 7, 12, 2000, 160, 160, "sl10", 0, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_2, ""), "Track 2", "", "Artist B", 7, 12, 1940, 175, 175, "sl11", 1, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_3, ""), "Track 3", "", "Artist C", 7, 12, 2460, 190, 190, "st0", 2, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_4, ""), "Track 4", "", "Artist D", 7, 12, 1752, 150, 150, "st1", 3, null, null));
	}

	private static SongData makeSong(String title, String sha256, String md5, int mode, int level, int notes, Path path) {
		final SongData s = new SongData();
		s.setTitle(title);
		s.setSubtitle("");
		s.setArtist("Test Artist");
		s.setSha256(sha256);
		s.setMd5(md5);
		s.setMode(mode);
		s.setLevel(level);
		s.setNotes(notes);
		s.setMinbpm(150);
		s.setMaxbpm(150);
		s.setPath(path.toAbsolutePath().toString());
		return s;
	}

	private static void assertStagePoints(ArenaMatchRules.StageSettlement s, int[] expPts, int[] expRanks, String label) {
		for (int i = 0; i < expPts.length; i++) {
			assertEq(expPts[i], s.bySeat().get(i).points(), label + " seat " + i + " points");
			assertEq(expRanks[i], s.bySeat().get(i).rank(), label + " seat " + i + " rank");
		}
	}

	private static void assertTrue(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("Assertion failed: " + msg);
		}
	}

	private static void assertEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
		}
	}
}
