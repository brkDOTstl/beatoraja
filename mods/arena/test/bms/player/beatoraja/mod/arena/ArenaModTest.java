package bms.player.beatoraja.mod.arena;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.mod.BeatorajaMod;
import bms.player.beatoraja.mod.ModHostContext;
import bms.player.beatoraja.mod.ModLifecycleListener;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.mod.ModRuntime;
import bms.player.beatoraja.mod.ModSelectBarHandler;
import bms.player.beatoraja.mod.ModSingleSongIrGate;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * End-to-end verification suite for the standalone drop-in Arena Mod ({@code beatoraja-arena-mod.jar}):
 * <ol>
 *   <li>Verifies core {@code beatoraja.jar} contains ZERO Arena classes (strict Mod separation #general #1246/#1247).</li>
 *   <li>Dynamically loads {@code beatoraja-arena-mod.jar} via {@link ModRuntime#loadFromDirectory(Path)},
 *       exercises ESC -&gt; Mods enable/disable/unload and verifies JAR file handle closes cleanly on Windows.</li>
 *   <li>Executes all 36 T1062 black-box traces, T859/T863 totals, T1069 golden policy cases, and all 18 T1075 RoomProbe cases.</li>
 *   <li>Verifies candidate pool SHA-256/MD5 dedup, TableData real order, tamper checks, blind-pick secrecy,
 *       LocalBot determinism, and RiceIrArenaTransport REST/WS auth &amp; wire contract.</li>
 *   <li>Verifies ArenaMod skin-native SelectBar (GROUP vs ACTION roles, SongBar blind-pick, non-empty empty-pool bars),
 *       Decide barrier hold, Play completion settlement, Result advance/rematch, and zero-residual disable/leave.</li>
 * </ol>
 */
public final class ArenaModTest {

	private static final String SHA_1 = "1111111111111111111111111111111111111111111111111111111111111111";
	private static final String SHA_2 = "2222222222222222222222222222222222222222222222222222222222222222";
	private static final String SHA_3 = "3333333333333333333333333333333333333333333333333333333333333333";
	private static final String SHA_4 = "4444444444444444444444444444444444444444444444444444444444444444";

	public static void main(String[] args) throws Exception {
		testStrictCoreJarSeparationAndDynamicModJarLoad();
		testT859AndT863Totals();
		testSharedTiesForfeitsAndStandings();
		testAll36BlackBoxTraces();
		testCandidatePoolTableOrderHashAndBlindPick();
		testLocalBotDeterminismAndFullMatch();
		testRiceIrTransportContractAndAuthSecurity();
		testOnlineCommonIntersectionEdgeCases();
		testT1069PolicyCasesGolden();
		testT1075WireBoundaryCases();
		testArenaModSkinNativeFlowAndDisableCleanup();
		testAsyncFastOpenCancelAndZeroIoPool();
		testLocalAbortVsOnlineStageDeathWaitingAndMatchForfeit();
		System.out.println("ArenaModTest PASS (all 13 groups green)");
	}

	private static void testStrictCoreJarSeparationAndDynamicModJarLoad() throws Exception {
		final String coreJarPath = System.getProperty("beatoraja.core.jar", "");
		final String modJarPath = System.getProperty("beatoraja.arenaMod.jar", "");
		assertTrue(!coreJarPath.isBlank() && Files.isRegularFile(Path.of(coreJarPath)), "beatoraja.core.jar provided");
		assertTrue(!modJarPath.isBlank() && Files.isRegularFile(Path.of(modJarPath)), "beatoraja.arenaMod.jar provided");

		// 1) Core beatoraja.jar MUST contain zero Arena classes
		try (JarFile jf = new JarFile(coreJarPath)) {
			final Enumeration<JarEntry> en = jf.entries();
			while (en.hasMoreElements()) {
				final String name = en.nextElement().getName();
				assertTrue(!name.contains("/arena/"), "Core JAR must not contain Arena classes: " + name);
			}
		}

		// 2) Copy standalone beatoraja-arena-mod.jar into a temp mods/ folder, load via ModRuntime, toggle & unload
		final Path tmpMods = Files.createTempDirectory("arena-mod-dropin-test");
		final Path copiedJar = tmpMods.resolve("beatoraja-arena-mod.jar");
		Files.copy(Path.of(modJarPath), copiedJar, StandardCopyOption.REPLACE_EXISTING);

		final ModMenuRegistry registry = new ModMenuRegistry();
		final ModRuntime runtime = new ModRuntime();
		runtime.attachHost(createStubHost(runtime, registry, new AtomicReference<>(MainStateType.MUSICSELECT),
				new AtomicReference<>(), new AtomicReference<>()));
		try {
			final int count = runtime.loadFromDirectory(tmpMods);
			assertEq(1, count, "Loaded 1 standalone mod from mods/ directory");
			assertTrue(runtime.isModEnabled(ArenaMod.MOD_ID), "ArenaMod enabled on drop-in load");
			final ModMenuRegistry.RegisteredMod reg = registry.findById(ArenaMod.MOD_ID);
			assertTrue(reg != null && !reg.isReadOnlyError(), "ArenaMod bridged cleanly into ESC -> Mods");
			assertTrue(ModMenuRegistry.safeApplyValue(reg, ModRuntime.MOD_ENABLED_KEY, false, "r0").ok(), "Disable via ESC -> Mods");
			assertTrue(!runtime.isModEnabled(ArenaMod.MOD_ID), "ArenaMod disabled cleanly");
			assertTrue(ModMenuRegistry.safeApplyValue(reg, ModRuntime.MOD_ENABLED_KEY, true, "r0").ok(), "Re-enable via ESC -> Mods");
			assertTrue(runtime.isModEnabled(ArenaMod.MOD_ID), "ArenaMod re-enabled cleanly");
		} finally {
			runtime.close();
		}
		// Prove URLClassLoader closed cleanly on Windows (delete succeeds immediately!)
		Files.delete(copiedJar);
		Files.delete(tmpMods);
	}

	private static void testArenaModSkinNativeFlowAndDisableCleanup() throws Exception {
		final ModMenuRegistry registry = new ModMenuRegistry();
		final ModRuntime runtime = new ModRuntime();
		final AtomicReference<MainStateType> stateRef = new AtomicReference<>(MainStateType.MUSICSELECT);
		final AtomicReference<Bar[]> activeBars = new AtomicReference<>();
		final AtomicReference<ModSelectBarHandler> activeHandler = new AtomicReference<>();
		final AtomicBoolean exitedSession = new AtomicBoolean(false);

		final ModHostContext host = new ModHostContext() {
			@Override public ModMenuRegistry getModMenuRegistry() { return registry; }
			@Override public MainStateType getCurrentStateType() { return stateRef.get(); }
			@Override public MainState getCurrentState() { return null; }
			@Override public PlayerConfig getPlayerConfig() {
				final PlayerConfig pc = new PlayerConfig();
				pc.setName("Buranka");
				return pc;
			}
			@Override public SongDatabaseAccessor getSongDatabase() { return null; }
			@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
			@Override public TableData[] getLoadedTables() { return new TableData[0]; }
			@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
			@Override public ModSingleSongIrGate getSingleSongIrGate() { return runtime.getSingleSongIrGate(); }
			@Override public void closeInGameMenu() {}
			@Override public void requestStateChange(MainStateType target) { stateRef.set(target); }
			@Override public void showMessage(String text, Color color, int durationMs) {}
			@Override public boolean enterSelectBarSession(String modId, String parentTitle, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) {
				assertTrue(bars != null && bars.length > 0, "Never pass empty bars to select skin");
				exitedSession.set(false);
				activeBars.set(bars);
				activeHandler.set(handler);
				return true;
			}
			@Override public boolean updateSelectBars(String modId, String parentTitle, Bar[] bars, int selectedIndex) {
				assertTrue(bars != null && bars.length > 0, "Never pass empty bars on update");
				activeBars.set(bars);
				return true;
			}
			@Override public boolean exitSelectBarSession(String modId) {
				exitedSession.set(true);
				activeBars.set(null);
				activeHandler.set(null);
				return true;
			}
			@Override public boolean isSelectBarSessionActive(String modId) { return activeHandler.get() != null; }
			@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) {
				runtime.setActivePlayIsolationPolicy(policy);
				stateRef.set(showDecide ? MainStateType.DECIDE : MainStateType.PLAY);
				return true;
			}
			@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
			@Override public void clearPlayIsolationPolicy(String ownerModId) { runtime.clearPlayIsolationPolicy(ownerModId); }
			@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
			@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
			@Override public void postToRenderThread(String modId, Runnable task) { runtime.postToRenderThread(modId, task); }
			@Override public boolean requestShortTextInput(
					String modId, String title, String hint, String initialValue, int maxLength,
					Consumer<String> onConfirm, Runnable onCancel) {
				return runtime.requestShortTextInput(modId, title, hint, initialValue, maxLength, onConfirm, onCancel);
			}
			@Override public boolean isShortTextInputActive() { return runtime.isShortTextInputActive(); }
			@Override public void cancelShortTextInput(String modId) { runtime.cancelShortTextInput(modId); }
		};

		runtime.attachHost(host);
		final ArenaMod mod = new ArenaMod();
		assertTrue(runtime.registerMod(mod, null), "Register ArenaMod");

		// 1) Open Hub in Select Skin -> ACTION bars shown, non-empty; online mode includes [ CODE ] Join by Code (#delivery #1478)
		//    and explicit leave / ESC / disable fires POST /leave at most once without clobbering a newly joined room (#delivery #1483)
		final AtomicReference<String> joinedCodePath = new AtomicReference<>("");
		final AtomicInteger leaveACount = new AtomicInteger(0);
		final AtomicInteger leaveBCount = new AtomicInteger(0);
		final java.util.concurrent.CountDownLatch releaseLeaveA = new java.util.concurrent.CountDownLatch(1);
		final HttpServer codeServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		codeServer.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		codeServer.createContext("/", (HttpExchange ex) -> {
			final String p = ex.getRequestURI().getPath();
			String resp = "{\"ok\":true}";
			int st = 200;
			if ("/api/auth/me".equals(p)) {
				resp = "{\"user\":{\"handle\":\"buranka_ir\",\"displayName\":\"Buranka\"}}";
			} else if ("/api/arena/rooms".equals(p)) {
				resp = "{\"rooms\":[]}";
			} else if (p.equals("/api/arena/rooms/code99ab/join")) {
				joinedCodePath.set(p);
				resp = "{\"ok\":true,\"state\":{\"code\":\"code99ab\",\"name\":\"Code Room\",\"mode\":\"4P_SCORE\",\"diffRange\":\"sl10\",\"phase\":\"LOBBY\",\"roomRevision\":1,\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"\",\"stageIndex\":0,\"totalTracks\":4,\"commonChartState\":\"UNKNOWN\",\"commonChartCount\":0,\"tracks\":[],\"players\":[{\"handle\":\"buranka_ir\",\"displayName\":\"Buranka\",\"seatIndex\":2,\"isBot\":false,\"ready\":false,\"loadState\":\"IDLE\",\"pickLocked\":false}],\"stageResults\":[],\"standings\":[],\"updatedAt\":1700000000000}}";
			} else if (p.equals("/api/arena/rooms/roomb222/join")) {
				resp = "{\"ok\":true,\"state\":{\"code\":\"roomb222\",\"name\":\"Room B\",\"mode\":\"4P_SCORE\",\"diffRange\":\"sl10\",\"phase\":\"LOBBY\",\"roomRevision\":1,\"matchSeq\":1,\"matchId\":\"m2\",\"stageId\":\"\",\"stageIndex\":0,\"totalTracks\":4,\"commonChartState\":\"UNKNOWN\",\"commonChartCount\":0,\"tracks\":[],\"players\":[{\"handle\":\"buranka_ir\",\"displayName\":\"Buranka\",\"seatIndex\":1,\"isBot\":false,\"ready\":false,\"loadState\":\"IDLE\",\"pickLocked\":false}],\"stageResults\":[],\"standings\":[],\"updatedAt\":1700000000000}}";
			} else if (p.equals("/api/arena/rooms/code99ab/leave")) {
				leaveACount.incrementAndGet();
				try { releaseLeaveA.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
				resp = "{\"ok\":true}";
			} else if (p.equals("/api/arena/rooms/roomb222/leave")) {
				leaveBCount.incrementAndGet();
				resp = "{\"ok\":true}";
			} else if (p.endsWith("/library")) {
				resp = "{\"ok\":true,\"code\":\"code99ab\",\"roomRevision\":2,\"commonChartState\":\"EMPTY\",\"commonChartCount\":0,\"commonHashes\":[]}";
			} else if (p.startsWith("/ws/arena/")) {
				st = 426; resp = "{\"error\":\"Expected WebSocket\"}";
			}
			final byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(st, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		codeServer.start();
		try {
			mod.configureOnlineEndpoint("http://127.0.0.1:" + codeServer.getAddress().getPort(), "tok_code", "");
			assertTrue(mod.openHub(), "Open Arena Hub on MUSICSELECT");
			// Refresh probe in HUB must NEVER fire POST /leave
			mod.onConfirm(ModSelectBarHandler.ModActionBar.action("refresh_rooms", "Refresh", ""));
			Thread.sleep(60L);
			assertEq(0, leaveACount.get() + leaveBCount.get(), "Hub list/probe never fires POST /leave (#1483)");
			assertTrue(activeBars.get() != null && activeBars.get().length >= 5, "Online Hub shows native bars");
			ModSelectBarHandler.ModActionBar joinCodeBar = null;
			for (Bar b : activeBars.get()) {
				if (b instanceof ModSelectBarHandler.ModActionBar ab && "join_code".equals(ab.getActionId())) {
					joinCodeBar = ab;
				}
			}
			assertTrue(joinCodeBar != null && joinCodeBar.getVisualRole() == ModSelectBarHandler.BarVisualRole.ACTION,
					"Hub includes [ CODE ] Join Room by Code ACTION bar (#delivery #1478)");
			// Trigger join_code -> opens generic host short-text prompt; ESC cancels prompt FIRST without leaving Hub
			assertTrue(mod.onConfirm(joinCodeBar), "Confirming join_code opens host short-text prompt");
			assertTrue(runtime.isShortTextInputActive(), "Host short-text prompt is active");
			assertTrue(mod.onEscape(), "ESC cancels short-text prompt first");
			assertTrue(!runtime.isShortTextInputActive(), "Prompt closed by ESC");
			assertEq(ArenaPhase.HUB, mod.getSession().getPhase(), "Still inside Arena HUB after ESC cancels prompt (no fall-through)");
			// Trigger join_code again, type room code, submit -> reuses join_online(code)
			assertTrue(mod.onConfirm(joinCodeBar), "Reopen short-text prompt");
			runtime.getTextPromptOverlay().pasteText("CODE99AB");
			assertTrue(runtime.getTextPromptOverlay().submit(), "Submit room code");
			for (int wait = 0; wait < 100 && mod.getSession().getPhase() != ArenaPhase.LOBBY; wait++) {
				Thread.sleep(20L);
				runtime.drainRenderQueue();
			}
			runtime.drainRenderQueue();
			assertEq("/api/arena/rooms/code99ab/join", joinedCodePath.get(), "join_code delegates to join_online(code)");
			assertEq(ArenaPhase.LOBBY, mod.getSession().getPhase(), "Joined online room by code -> LOBBY");
			assertEq(2, mod.getSession().getLocalSeatIndex(), "Confirmed handle preserved at seatIndex 2 even under UNKNOWN/EMPTY pool (#1479)");
			// Explicit leave fires POST /code99ab/leave ONCE asynchronously; repeated leave does NOT duplicate;
			// immediately joining roomb222 while room A's leave reply is still in-flight MUST NOT be clobbered!
			mod.leaveArenaCleanly();
			mod.leaveArenaCleanly();
			for (int wait = 0; wait < 50 && leaveACount.get() == 0; wait++) {
				Thread.sleep(20L);
			}
			assertEq(1, leaveACount.get(), "Explicit leave fires POST /leave exactly once (#1483)");
			assertTrue(mod.openHub(), "Reopen Hub to join room B");
			mod.onConfirm(ModSelectBarHandler.ModActionBar.action("join_code", "Code", "roomb222"));
			for (int wait = 0; wait < 100 && !"roomb222".equals(mod.getSession().getRoomCode()); wait++) {
				Thread.sleep(20L);
				runtime.drainRenderQueue();
			}
			releaseLeaveA.countDown();
			Thread.sleep(80L);
			runtime.drainRenderQueue();
			assertEq("roomb222", mod.getSession().getRoomCode(), "Delayed leave response from room A cannot clobber room B (#1483)");
			assertEq(ArenaPhase.LOBBY, mod.getSession().getPhase(), "Room B remains cleanly in LOBBY");
			// Disabling mod while seated in room B also fires POST /roomb222/leave once!
			assertTrue(runtime.disableMod(ArenaMod.MOD_ID), "Disable ArenaMod while seated in room B");
			for (int wait = 0; wait < 50 && leaveBCount.get() == 0; wait++) {
				Thread.sleep(20L);
			}
			assertEq(1, leaveBCount.get(), "Disabling mod fires POST /leave for seated room B once (#1483)");
			assertEq(1, leaveACount.get(), "Room A leave count stayed 1");
			assertTrue(runtime.enableMod(ArenaMod.MOD_ID), "Re-enable ArenaMod cleanly");
			mod.configureOnlineEndpoint("", "", "");
		} finally {
			releaseLeaveA.countDown();
			codeServer.stop(0);
		}
		assertTrue(mod.openHub(), "Reopen offline Hub cleanly");
		assertTrue(activeBars.get() != null && activeBars.get().length >= 3, "Hub shows native bars");
		assertTrue(activeBars.get()[0] instanceof ModSelectBarHandler.ModActionBar, "Hub bars use ModActionBar");

		// 2) Cannot open a second hub while in active match; enter local match -> immediate LOADING then async LOBBY
		assertTrue(mod.startQuickLocalMatch(), "Start quick local 4P match");
		for (int wait = 0; wait < 100 && mod.getSession().getPhase() != ArenaPhase.LOBBY; wait++) {
			runtime.drainRenderQueue();
			if (mod.getSession().getPhase() == ArenaPhase.LOBBY) break;
			Thread.sleep(15L);
		}
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.LOBBY, mod.getSession().getPhase(), "Phase is LOBBY after async pool build");
		boolean sawGroupSeat = false;
		boolean sawActionReady = false;
		for (Bar b : activeBars.get()) {
			if (b instanceof ModSelectBarHandler.ModActionBar ab) {
				if (ab.getVisualRole() == ModSelectBarHandler.BarVisualRole.GROUP) sawGroupSeat = true;
				if ("ready".equals(ab.getActionId()) && ab.getVisualRole() == ModSelectBarHandler.BarVisualRole.ACTION) sawActionReady = true;
			}
		}
		assertTrue(sawGroupSeat && sawActionReady, "Lobby distinguishes GROUP seat bars from ACTION control bars");

		// 3) Supply playable candidates with SongData & advance LOBBY -> PICK -> ModSongBar blind pick -> WAIT (Decide held!)
		final List<ArenaModels.ArenaCandidate> cands = sampleCandidatesWithSongData();
		mod.getSession().setCandidatePool(ArenaCandidatePool.fromCandidates(cands));
		mod.onConfirm(ModSelectBarHandler.ModActionBar.action("ready", "READY", ""));
		assertEq(ArenaPhase.PICK, mod.getSession().getPhase(), "Entered PICK");
		assertTrue(activeBars.get()[0] instanceof ModSelectBarHandler.ModSongBar, "Blind pick renders native SongBars");
		// Secondary actions (AUTOPLAY/PRACTICE/REPLAY) MUST be blocked cleanly
		assertTrue(mod.onSecondaryAction(activeBars.get()[0], BMSPlayerMode.AUTOPLAY), "Autoplay blocked in blind pick");

		// Confirming SongBar locks blind pick & enters WAIT on native MusicDecideSkin (drained on render thread!)
		mod.onConfirm(activeBars.get()[0]);
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.WAIT, mod.getSession().getPhase(), "Entered WAIT after blind pick reveal");
		assertEq(MainStateType.DECIDE, stateRef.get(), "Switched to native MusicDecideSkin");
		assertTrue(runtime.shouldHoldDecideScreen(null, 5000L), "Decide screen held during 10s ready barrier");

		// 4) Decide confirm -> triggers load -> PLAY (isolated policy active!)
		assertTrue(runtime.dispatchDecideInput(null, true, false), "Decide confirm consumed by ArenaMod");
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.PLAY, mod.getSession().getPhase(), "Entered PLAY");
		assertEq(MainStateType.PLAY, stateRef.get(), "Switched to native PlaySkin");
		assertTrue(runtime.getActivePlayIsolationPolicy().isolatesLocalScoreDb(), "Play isolation active");
		assertTrue(runtime.getActivePlayIsolationPolicy().suppressesPlaySkinScoreGraph(), "Scoregraph replacement active");

		// 5) Play completed -> settles stage 1 & transitions to isolated RESULT
		final ScoreData s = new ScoreData();
		s.setSha256(SHA_1);
		s.setEpg(1900);
		s.setMinbp(12);
		assertTrue(runtime.dispatchPlayCompleted(null, new ModLifecycleListener.PlayCompletionEvent(
				runtime.getActivePlayIsolationPolicy(), ModLifecycleListener.PlayOutcome.FINISHED,
				s, 3800, 12, 2000, "NORMAL", true, true)), "Play completion handled by ArenaMod");
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.RESULT, mod.getSession().getPhase(), "Stage 1 settled -> RESULT");
		assertEq(MainStateType.RESULT, stateRef.get(), "Switched to native isolated MusicResultSkin");

		// 5b) Stage 2 FAILED (mid-song fail/quit) -> MUST settle as forfeited=true / 0 pts (#1240/#1480)
		assertTrue(runtime.dispatchResultInput(null, true, false), "Advance Result -> Stage 2 WAIT");
		runtime.drainRenderQueue();
		assertTrue(runtime.dispatchDecideInput(null, true, false), "Decide confirm -> Stage 2 PLAY");
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.PLAY, mod.getSession().getPhase(), "Stage 2 in PLAY");
		final ScoreData failScore = new ScoreData();
		failScore.setSha256(SHA_2);
		failScore.setEpg(1950); // Even high partial EX before mid-song fail MUST score 0 pts!
		failScore.setMinbp(10);
		assertTrue(runtime.dispatchPlayCompleted(null, new ModLifecycleListener.PlayCompletionEvent(
				runtime.getActivePlayIsolationPolicy(), ModLifecycleListener.PlayOutcome.FAILED,
				failScore, 3900, 10, 2000, "DEAD", false, false)), "FAILED outcome handled by ArenaMod");
		runtime.drainRenderQueue();
		assertEq(ArenaPhase.RESULT, mod.getSession().getPhase(), "Stage 2 settled -> RESULT");
		final var st2 = mod.getSession().snapshot().stageResults().get(1);
		assertTrue(st2.bySeat().get(0).forfeited(), "FAILED settles local seat as forfeited (#1240/#1480)");
		assertEq(0, st2.bySeat().get(0).points(), "FAILED awards 0 stage points (#1240/#1480)");

		// 6) Queue a stale render callback BEFORE disabling, then disable -> queued callback MUST be dropped!
		final AtomicBoolean staleRan = new AtomicBoolean(false);
		runtime.postToRenderThread(ArenaMod.MOD_ID, () -> staleRan.set(true));
		assertTrue(runtime.disableMod(ArenaMod.MOD_ID), "Disable ArenaMod cleanly");
		runtime.drainRenderQueue();
		assertTrue(!staleRan.get(), "Queued render callback purged on disable (zero cursor/state clobber)");
		assertTrue(!mod.getSession().isActive(), "ArenaSession torn down on disable");
		assertTrue(!runtime.getActivePlayIsolationPolicy().active(), "Isolation policy cleared on disable");
		assertTrue(exitedSession.get(), "SelectBarSession exited and restored");
		runtime.close();
	}

	private static ModHostContext createStubHost(
			ModRuntime runtime, ModMenuRegistry registry, AtomicReference<MainStateType> state,
			AtomicReference<Bar[]> barsRef, AtomicReference<ModSelectBarHandler> handlerRef) {
		return new ModHostContext() {
			@Override public ModMenuRegistry getModMenuRegistry() { return registry; }
			@Override public MainStateType getCurrentStateType() { return state.get(); }
			@Override public MainState getCurrentState() { return null; }
			@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
			@Override public SongDatabaseAccessor getSongDatabase() { return null; }
			@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
			@Override public TableData[] getLoadedTables() { return new TableData[0]; }
			@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
			@Override public ModSingleSongIrGate getSingleSongIrGate() { return runtime.getSingleSongIrGate(); }
			@Override public void closeInGameMenu() {}
			@Override public void requestStateChange(MainStateType target) { state.set(target); }
			@Override public void showMessage(String text, Color color, int durationMs) {}
			@Override public boolean enterSelectBarSession(String modId, String parentTitle, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) {
				barsRef.set(bars);
				handlerRef.set(handler);
				return true;
			}
			@Override public boolean updateSelectBars(String modId, String parentTitle, Bar[] bars, int selectedIndex) {
				barsRef.set(bars);
				return true;
			}
			@Override public boolean exitSelectBarSession(String modId) {
				barsRef.set(null);
				handlerRef.set(null);
				return true;
			}
			@Override public boolean isSelectBarSessionActive(String modId) { return handlerRef.get() != null; }
			@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) {
				runtime.setActivePlayIsolationPolicy(policy);
				return true;
			}
			@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
			@Override public void clearPlayIsolationPolicy(String ownerModId) { runtime.clearPlayIsolationPolicy(ownerModId); }
			@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
			@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
			@Override public void postToRenderThread(String modId, Runnable task) { runtime.postToRenderThread(modId, task); }
			@Override public boolean requestShortTextInput(
					String modId, String title, String hint, String initialValue, int maxLength,
					Consumer<String> onConfirm, Runnable onCancel) {
				return runtime.requestShortTextInput(modId, title, hint, initialValue, maxLength, onConfirm, onCancel);
			}
			@Override public boolean isShortTextInputActive() { return runtime.isShortTextInputActive(); }
			@Override public void cancelShortTextInput(String modId) { runtime.cancelShortTextInput(modId); }
		};
	}

	private static List<ArenaModels.ArenaCandidate> sampleCandidatesWithSongData() throws Exception {
		final List<ArenaModels.ArenaCandidate> out = new ArrayList<>();
		final String[] shas = {SHA_1, SHA_2, SHA_3, SHA_4};
		final Path tmpDir = Files.createTempDirectory("arena-sample-cands-");
		tmpDir.toFile().deleteOnExit();
		for (int i = 0; i < 4; i++) {
			final Path chartPath = tmpDir.resolve("track_" + (i + 1) + ".bms");
			Files.writeString(chartPath, "#TITLE Track " + (i + 1) + "\n#00111:01\n", StandardCharsets.UTF_8);
			chartPath.toFile().deleteOnExit();
			final SongData sd = new SongData();
			sd.setTitle("Track " + (i + 1));
			sd.setSha256(shas[i]);
			sd.setMode(7);
			sd.setLevel(12);
			sd.setNotes(2000);
			sd.setPath(chartPath.toAbsolutePath().toString());
			out.add(new ArenaModels.ArenaCandidate(
					new ArenaChartIdentity(shas[i], ""), "Track " + (i + 1), "", "Artist", 7, 12, 2000, 170, 170, "sl10", i, null, sd));
		}
		return out;
	}

	// ---- Core rules, T1062 (36 traces), T859/T863, T1069, T1075 (18 checks), LocalBot, RiceIr ----

	private static void testT859AndT863Totals() {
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
		assertEq(13960, st859.get(1).totalEx(), "T859 P2 ex");
		assertEq(13800, st859.get(2).totalEx(), "T859 P3 ex");
		assertEq(13258, st859.get(3).totalEx(), "T859 P4 ex");

		final List<ArenaMatchRules.StandingRow> st863 = ArenaMatchRules.computeStandings(4, buildT863Settlements(4));
		assertEq(14820, st863.get(0).totalEx(), "T863 P1 ex");
		assertEq(74, st863.get(0).totalBp(), "T863 P1 bp");
		assertEq(14690, st863.get(1).totalEx(), "T863 P2 ex");
		assertEq(88, st863.get(1).totalBp(), "T863 P2 bp");
		assertEq(14310, st863.get(2).totalEx(), "T863 P3 ex");
		assertEq(112, st863.get(2).totalBp(), "T863 P3 bp");
		assertEq(14045, st863.get(3).totalEx(), "T863 P4 ex");
		assertEq(146, st863.get(3).totalBp(), "T863 P4 bp");
	}

	private static void testSharedTiesForfeitsAndStandings() {
		assertStagePoints(ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3500, 42, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3500, 3, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3400, 1, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3300, 0, 2000, false, false))),
				new int[]{2, 2, 0, 0}, new int[]{1, 1, 3, 4}, "2-way 1st tie");
		assertStagePoints(ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3600, 20, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(1, 3400, 50, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3400, 2, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3000, 5, 2000, false, false))),
				new int[]{2, 1, 1, 0}, new int[]{1, 2, 2, 4}, "2-way 2nd tie");
		assertStagePoints(ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3999, 0, 2000, true, false),
				new ArenaMatchRules.SeatStageInput(1, 1200, 90, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 1000, 110, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3998, 0, 2000, false, true))),
				new int[]{0, 2, 1, 0}, new int[]{3, 1, 2, 3}, "forfeit & disconnect = 0");
	}

	private static void testAll36BlackBoxTraces() throws IOException {
		final Path externalTraces = Path.of("..", "..", "bench", "runs", "20270101-d2-arena-flow", "traces.json").normalize();
		if (Files.isRegularFile(externalTraces)) {
			final JsonValue root = new JsonReader().parse(Files.readString(externalTraces, StandardCharsets.UTF_8));
			final JsonValue traces = root.get("traces");
			assertTrue(traces != null && traces.size == 36, "Expected 36 traces in T1062 traces.json");
			int executed = 0;
			for (JsonValue trace : traces) {
				runSingleTrace(trace);
				executed++;
			}
			assertEq(36, executed, "All 36 T1062 traces executed from JSON");
		}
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
			@Override public void onRequestChartLoad(long m, int s, int a, ArenaModels.ArenaStageTrack t) { loadCalls.incrementAndGet(); }
			@Override public void onStartPlay(long m, int s, int a, ArenaModels.ArenaStageTrack t, ArenaPlayContext ctx) {
				playCalls.incrementAndGet();
				assertTrue(ctx.matches(m, s, a), id + ": ctx match");
			}
			@Override public void onAdvanceScreen(ArenaPhase p, long m, int s) { screenAdvances.incrementAndGet(); }
			@Override public void onRestorePreArenaState() { restores.incrementAndGet(); }
			@Override public void onRecoveryNotice(String msg) { recoveryNotices.incrementAndGet(); }
		};

		final AtomicLong clock = new AtomicLong(1000L);
		final ArenaSession session = new ArenaSession(clock::get, hooks);
		final List<ArenaModels.ArenaCandidate> cands = sampleCandidates();
		final List<ArenaModels.ArenaStageTrack> tracks = new ArrayList<>();
		for (int i = 0; i < 4; i++) tracks.add(new ArenaModels.ArenaStageTrack(i + 1, i, cands.get(i)));
		final ArenaCandidatePool pool = "empty-pool".equals(id) ? ArenaCandidatePool.empty() : ArenaCandidatePool.fromCandidates(cands);
		session.resetForTrace(startPhase, activeMatch, activeStage, activeAttempt, sampleSeats(), tracks,
				buildT863Settlements(Math.max(0, activeStage - 1)), pool);

		int settleCalls = 0;
		Boolean lastLockAllowed = null;
		for (JsonValue ev : trace.get("events")) {
			final String name = ev.getString("event");
			final long m = ev.getLong("match");
			final int s = ev.getInt("stage");
			final int a = ev.getInt("attempt");
			switch (name) {
				case "ready", "readyRepeat" -> session.triggerStageLoad(m, s, a);
				case "deadline" -> {
					if (session.getPhase() == ArenaPhase.RESULT) session.onResultDeadline(m, s, a);
					else session.onWaitDeadline(m, s, a);
				}
				case "loaded" -> session.onChartLoaded(m, s, a);
				case "loadFailed" -> session.onChartLoadFailed(m, s, a, "LOAD_FAILED");
				case "hashChanged" -> session.onChartHashChanged(m, s, a);
				case "continue", "continueRepeat" -> session.advanceFromResult(m, s, a);
				case "finish" -> {
					final int r = Math.max(0, Math.min(3, s - 1));
					if (session.settleCurrentStage(m, s, a, T863_NOTES[r], t863Inputs(r))) settleCalls++;
				}
				case "leave" -> session.leaveMatch();
				case "lock" -> lastLockAllowed = session.lockLocalPick(m);
				default -> throw new AssertionError("Unknown trace event: " + name);
			}
		}

		final JsonValue expect = trace.get("expect");
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (expect.has("state")) assertEq(ArenaPhase.fromWireName(expect.getString("state")), snap.phase(), id + ": phase");
		if (expect.has("stage")) assertEq(expect.getInt("stage"), snap.stageIndex(), id + ": stage");
		if (expect.has("inMatch")) assertEq(expect.getBoolean("inMatch"), session.isInMatch(), id + ": inMatch");
		if (expect.has("loadCalls")) assertEq(expect.getInt("loadCalls"), loadCalls.get(), id + ": loadCalls");
		if (expect.has("playCalls")) assertEq(expect.getInt("playCalls"), playCalls.get(), id + ": playCalls");
		if (expect.has("settleCalls")) assertEq(expect.getInt("settleCalls"), settleCalls, id + ": settleCalls");
		if (expect.has("screenAdvances")) assertEq(expect.getInt("screenAdvances"), screenAdvances.get(), id + ": screenAdvances");
		if (expect.has("restores")) assertEq(expect.getInt("restores"), restores.get(), id + ": restores");
		if (expect.has("lockAllowed")) assertEq(expect.getBoolean("lockAllowed"), Boolean.TRUE.equals(lastLockAllowed), id + ": lockAllowed");
		if (expect.has("emptyHint")) assertEq(expect.getBoolean("emptyHint"), snap.blindPick().emptyPoolHint(), id + ": emptyHint");
		if (expect.has("showRecovery")) {
			assertEq(expect.getBoolean("showRecovery"), snap.recoveryNotice(), id + ": showRecovery");
			if (expect.getBoolean("showRecovery")) assertTrue(recoveryNotices.get() >= 1, id + ": recovery hook");
		}
		if (expect.has("points")) {
			final JsonValue pts = expect.get("points");
			for (int i = 0; i < pts.size; i++) assertEq(pts.getInt(i), snap.seats().get(i).totalPoints(), id + ": seat " + i + " pts");
		}
	}

	private static int runBuiltIn36Traces() {
		int count = 0;
		final String[][] p3 = {
				{"ready", "deadline", "readyRepeat"}, {"ready", "readyRepeat", "deadline"},
				{"deadline", "ready", "readyRepeat"}, {"deadline", "readyRepeat", "ready"},
				{"readyRepeat", "ready", "deadline"}, {"readyRepeat", "deadline", "ready"}
		};
		for (int i = 0; i < p3.length; i++) {
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-r" + i + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "\"events\":[{\"event\":\"" + p3[i][0] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"" + p3[i][1] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"" + p3[i][2] + "\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"loaded\",\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "{\"event\":\"loaded\",\"match\":11,\"stage\":1,\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"PLAY\",\"loadCalls\":1,\"playCalls\":1}}"));
			count++;
		}
		final String[][] adv = {
				{"continue", "deadline", "continueRepeat"}, {"continue", "continueRepeat", "deadline"},
				{"deadline", "continue", "continueRepeat"}, {"deadline", "continueRepeat", "continue"},
				{"continueRepeat", "continue", "deadline"}, {"continueRepeat", "deadline", "continue"}
		};
		for (int st : new int[]{1, 4}) {
			for (int i = 0; i < adv.length; i++) {
				runSingleTrace(new JsonReader().parse("{\"id\":\"bi-a" + st + "-" + i + "\",\"startingState\":\"RESULT\",\"active\":{\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
						+ "\"events\":[{\"event\":\"" + adv[i][0] + "\",\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
						+ "{\"event\":\"" + adv[i][1] + "\",\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
						+ "{\"event\":\"" + adv[i][2] + "\",\"match\":11,\"stage\":" + st + ",\"attempt\":1}],"
						+ "\"expect\":{\"state\":\"" + (st == 4 ? "FINAL" : "WAIT") + "\",\"stage\":" + (st == 4 ? 4 : 2) + ",\"settleCalls\":0,\"screenAdvances\":1}}"));
				count++;
			}
		}
		final String[] pts = {"[2,1,0,0]", "[3,3,0,0]", "[5,4,0,0]", "[6,4,2,0]"};
		for (int st = 1; st <= 4; st++) {
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-d" + st + "\",\"startingState\":\"PLAY\",\"active\":{\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
					+ "\"events\":[{\"event\":\"finish\",\"match\":11,\"stage\":" + st + ",\"attempt\":1},{\"event\":\"finish\",\"match\":11,\"stage\":" + st + ",\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"RESULT\",\"settleCalls\":1,\"points\":" + pts[st - 1] + "}}"));
			count++;
		}
		for (int st = 2; st <= 4; st++) {
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-l" + st + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":" + st + ",\"attempt\":1},"
					+ "\"events\":[{\"event\":\"finish\",\"match\":11,\"stage\":" + (st - 1) + ",\"attempt\":1}],"
					+ "\"expect\":{\"state\":\"WAIT\",\"stage\":" + st + ",\"settleCalls\":0,\"points\":" + pts[st - 2] + "}}"));
			count++;
		}
		for (String ev : new String[]{"loaded", "loadFailed", "deadline"}) {
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-ex-" + ev + "\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "\"events\":[{\"event\":\"leave\",\"match\":11,\"stage\":1,\"attempt\":1},{\"event\":\"" + ev + "\",\"match\":11,\"stage\":1,\"attempt\":1}],"
					+ "\"expect\":{\"inMatch\":false,\"playCalls\":0,\"settleCalls\":0,\"restores\":1}}"));
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-oa-" + ev + "\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":2},"
					+ "\"events\":[{\"event\":\"" + ev + "\",\"match\":11,\"stage\":1,\"attempt\":1}],\"expect\":{\"state\":\"LOADING\",\"playCalls\":0,\"settleCalls\":0}}"));
			runSingleTrace(new JsonReader().parse("{\"id\":\"bi-om-" + ev + "\",\"startingState\":\"WAIT\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
					+ "\"events\":[{\"event\":\"" + ev + "\",\"match\":10,\"stage\":1,\"attempt\":1}],\"expect\":{\"state\":\"WAIT\",\"playCalls\":0,\"settleCalls\":0}}"));
			count += 3;
		}
		runSingleTrace(new JsonReader().parse("{\"id\":\"empty-pool\",\"startingState\":\"PICK\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
				+ "\"events\":[{\"event\":\"lock\",\"match\":11,\"stage\":1,\"attempt\":1}],\"expect\":{\"state\":\"PICK\",\"lockAllowed\":false,\"loadCalls\":0,\"emptyHint\":true}}"));
		runSingleTrace(new JsonReader().parse("{\"id\":\"replaced-file\",\"startingState\":\"LOADING\",\"active\":{\"match\":11,\"stage\":1,\"attempt\":1},"
				+ "\"events\":[{\"event\":\"hashChanged\",\"match\":11,\"stage\":1,\"attempt\":1}],\"expect\":{\"playCalls\":0,\"settleCalls\":0,\"showRecovery\":true}}"));
		return count + 2;
	}

	private static void testCandidatePoolTableOrderHashAndBlindPick() throws IOException {
		final Path tmpDir = Files.createTempDirectory("arena-mod-pool-test");
		try {
			final Path f1 = tmpDir.resolve("sl9.bms");
			final Path f1Dup = tmpDir.resolve("sl9_dup.bms");
			final Path f2 = tmpDir.resolve("sl10.bms");
			final Path f3 = tmpDir.resolve("st0.bms");
			Files.writeString(f1, "#TITLE Dup\n#00111:01\n", StandardCharsets.UTF_8);
			Files.writeString(f1Dup, "#TITLE Dup\n#00111:01\n", StandardCharsets.UTF_8);
			Files.writeString(f2, "#TITLE Dup\n#00111:02\n", StandardCharsets.UTF_8);
			Files.writeString(f3, "#TITLE St0\n#00111:03\n", StandardCharsets.UTF_8);

			final String sha1 = ArenaCandidatePool.hashFile(f1, "SHA-256");
			final String sha2 = ArenaCandidatePool.hashFile(f2, "SHA-256");
			final String sha3 = ArenaCandidatePool.hashFile(f3, "SHA-256");
			final SongData s1 = makeSong("Dup", sha1, "", 7, 11, 1500, f1);
			final SongData s1Dup = makeSong("Dup", sha1, "", 7, 11, 1500, f1Dup);
			final SongData s2 = makeSong("Dup", sha2, "", 7, 12, 1800, f2);
			final SongData s3 = makeSong("St0", sha3, "", 7, 12, 2200, f3);

			final TableData table = new TableData();
			table.setName("Sat+St");
			final TableData.TableFolder sl9 = new TableData.TableFolder();
			sl9.setName("sl9"); sl9.setSong(new SongData[]{s1});
			final TableData.TableFolder sl10 = new TableData.TableFolder();
			sl10.setName("sl10"); sl10.setSong(new SongData[]{s2});
			final TableData.TableFolder st0 = new TableData.TableFolder();
			st0.setName("st0"); st0.setSong(new SongData[]{s3});
			table.setFolder(new TableData.TableFolder[]{sl9, sl10, st0});

			final ArenaCandidatePool pool = ArenaCandidatePool.build(List.of(s3, s2, s1, s1Dup), 7, table, null, true);
			assertEq(3, pool.size(), "Dedup by SHA-256, keep distinct hash with same title");
			assertEq("sl9", pool.candidates().get(0).difficultyLabel(), "Table folder order sl9 < sl10");
			assertEq("sl10", pool.candidates().get(1).difficultyLabel(), "Table folder order sl10");
			assertEq("st0", pool.candidates().get(2).difficultyLabel(), "Table folder order st0");

			final ArenaModels.ArenaCandidate c1 = pool.findBySha256(sha1);
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1), "Intact file ok");
			Files.writeString(f1, "#TITLE Tampered\n", StandardCharsets.UTF_8);
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1),
					"Tampered primary falls back to intact duplicate copy (#1871/#1872)");
			assertEq(f1Dup, ArenaCandidatePool.resolveVerifiedPlayablePath(c1),
					"Verified playable path switches to intact duplicate copy");
			Files.writeString(f1Dup, "#TITLE TamperedDup\n", StandardCharsets.UTF_8);
			assertTrue(!ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c1),
					"Tampered file detected once no intact copy remains");
			final ArenaModels.ArenaCandidate c2 = pool.findBySha256(sha2);
			Files.writeString(f2, "#TITLE TamperedSingle\n", StandardCharsets.UTF_8);
			assertTrue(!ArenaCandidatePool.verifyCandidateReadableAndUnchanged(c2),
					"Single-copy tampered file detected");

			// Archive virtual paths (!/ and !-) MUST be admitted by build(..., requireReadable=true) (#delivery #1497)
			final Path zipFile = tmpDir.resolve("pack.zip");
			final byte[] chartBytes = "#PLAYER 1\n#TITLE ZipChart\n#BPM 140\n".getBytes(StandardCharsets.UTF_8);
			try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(zipFile))) {
				zos.putNextEntry(new java.util.zip.ZipEntry("sub/chart.bms"));
				zos.write(chartBytes);
				zos.closeEntry();
			}
			final Path zipEntrySlash = Path.of(zipFile.toAbsolutePath() + "!/sub/chart.bms");
			final Path zipEntryDash = Path.of(zipFile.toAbsolutePath() + "!-sub/chart.bms");
			final String zipSha = ArenaCandidatePool.hashFile(zipEntrySlash, "SHA-256");
			final SongData sZip1 = makeSong("ZipSlash", zipSha, "", 7, 11, 1500, zipEntrySlash);
			final SongData sZip2 = makeSong("ZipDash", zipSha, "", 7, 11, 1500, zipEntryDash);
			final ArenaCandidatePool zipPool1 = ArenaCandidatePool.build(List.of(sZip1), 7, null, null, true);
			final ArenaCandidatePool zipPool2 = ArenaCandidatePool.build(List.of(sZip2), 7, null, null, true);
			assertEq(1, zipPool1.size(), "ZIP !/ virtual path admitted with requireReadable=true (#1497)");
			assertEq(1, zipPool2.size(), "ZIP !- virtual path admitted with requireReadable=true (#1497)");
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(zipPool1.candidates().get(0)), "ZIP !/ hash verified");
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(zipPool2.candidates().get(0)), "ZIP !- hash verified");
		} finally {
			Files.walk(tmpDir).sorted((a, b) -> b.compareTo(a)).forEach(p -> {
				try { Files.deleteIfExists(p); } catch (IOException ignored) {}
			});
		}
	}

	private static void testLocalBotDeterminismAndFullMatch() {
		final ArenaCandidatePool pool = ArenaCandidatePool.fromCandidates(sampleCandidates());
		final ArenaSession sA = new ArenaSession();
		final LocalBotArenaTransport tA = new LocalBotArenaTransport(sA, "BURANKA", 424242L);
		final ArenaSession sB = new ArenaSession();
		final LocalBotArenaTransport tB = new LocalBotArenaTransport(sB, "BURANKA", 424242L);

		tA.createRoom("A", ArenaMode.SCORE_4P, "sl10", pool).join();
		tB.createRoom("B", ArenaMode.SCORE_4P, "sl10", pool).join();
		tA.setReady(true).join(); tB.setReady(true).join();
		tA.submitBlindPick(pool.candidates().get(0)).join();
		tB.submitBlindPick(pool.candidates().get(0)).join();

		for (int stage = 1; stage <= 4; stage++) {
			tA.setReady(true).join(); tB.setReady(true).join();
			tA.reportLoadState(ArenaSeatPlayState.LOADED).join();
			tB.reportLoadState(ArenaSeatPlayState.LOADED).join();
			tA.sendLiveProgress(new ArenaModels.ArenaLiveTelemetry(1900, 1000, 2000, 2, 500, "NORMAL", 100f, true, false, false, 1));
			tB.sendLiveProgress(new ArenaModels.ArenaLiveTelemetry(400, 1000, 2000, 120, 10, "NORMAL", 22f, true, false, false, 1));
			for (int seat = 1; seat < 4; seat++) {
				assertEq(sA.snapshot().seats().get(seat).live().exScore(), sB.snapshot().seats().get(seat).live().exScore(), "Zero rubber-band");
			}
			tA.submitStageFinish(new ArenaMatchRules.SeatStageInput(0, 3900, 4, 2000, false, false), 2000, "NORMAL", true).join();
			tB.submitStageFinish(new ArenaMatchRules.SeatStageInput(0, 900, 240, 2000, false, false), 2000, "NORMAL", true).join();
			tA.advanceStage().join(); tB.advanceStage().join();
		}
		assertEq(ArenaPhase.FINAL, sA.getPhase(), "Reached FINAL");
		tA.close(); tB.close();
	}

	private static void testRiceIrTransportContractAndAuthSecurity() throws Exception {
		final String secretToken = "rice_secret_token_DO_NOT_LEAK_998877";
		final List<String> auths = new CopyOnWriteArrayList<>();
		final List<String> queries = new CopyOnWriteArrayList<>();
		final List<String> bodies = new CopyOnWriteArrayList<>();
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		final AtomicInteger rev = new AtomicInteger(1);
		server.createContext("/", (HttpExchange ex) -> {
			final String m = ex.getRequestMethod();
			final String p = ex.getRequestURI().getPath();
			if (ex.getRequestHeaders().getFirst("Authorization") != null) auths.add(ex.getRequestHeaders().getFirst("Authorization"));
			if (ex.getRequestURI().getRawQuery() != null) queries.add(ex.getRequestURI().getRawQuery());
			bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			int status = 200;
			String resp = "{\"ok\":true}";
			if ("POST".equals(m) && "/api/arena/rooms".equals(p)) {
				status = 201;
				resp = "{\"ok\":true,\"state\":" + mockRoomStateJson("ab12cd34", rev.incrementAndGet(), 1, "am_ab12cd34_m0001", "am_ab12cd34_m0001_s1", 1, "LOBBY", "IDLE") + "}";
			} else if ("POST".equals(m) && "/api/arena/rooms/ab12cd34/library".equals(p)) {
				resp = "{\"ok\":true,\"code\":\"ab12cd34\",\"roomRevision\":" + rev.incrementAndGet() + ",\"commonChartState\":\"READY\",\"commonHashes\":[\"" + SHA_1 + "\",\"" + SHA_2 + "\"]}";
			} else if ("POST".equals(m) && "/api/arena/rooms/ab12cd34/ws-ticket".equals(p)) {
				resp = "{\"ok\":true,\"ticket\":\"wst_12345\",\"expiresAt\":1700000030000}";
			} else if (p.startsWith("/ws/arena/")) {
				status = 426; resp = "{\"error\":\"Expected WebSocket\"}";
			}
			final byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(status, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		server.start();
		try {
			final ArenaSession session = new ArenaSession();
			final RiceIrArenaTransport tr = new RiceIrArenaTransport(session, "http://127.0.0.1:" + server.getAddress().getPort(), secretToken, "buranka");
			final ArenaCandidatePool pool = ArenaCandidatePool.fromCandidates(sampleCandidates());
			tr.createRoom("Test", ArenaMode.SCORE_4P, "sl10", pool).get(5, TimeUnit.SECONDS);
			tr.syncLibrary(pool).get(5, TimeUnit.SECONDS);
			final RiceIrArenaTransport.WsTicket tk = tr.requestWsTicket("ab12cd34").get(5, TimeUnit.SECONDS);
			final URI u = tr.buildWsUri("ab12cd34", null);
			assertTrue(!u.toString().contains("token=") && !u.toString().contains(secretToken), "No token in WS URI");
			assertTrue(tr.buildWsUri("ab12cd34", tk.ticket()).toString().endsWith("?ticket=wst_12345"), "Ticket URI ok");
			assertTrue(!RiceIrArenaTransport.redactSecrets("Bearer " + secretToken + " ?ticket=wst_123").contains(secretToken), "Redacted");
			assertTrue(auths.stream().allMatch(h -> h.equals("Bearer " + secretToken)), "Bearer header used");
			assertTrue(queries.stream().noneMatch(q -> q.contains("token") || q.contains(secretToken)), "Zero URL token");
			assertTrue(bodies.stream().noneMatch(b -> b.contains("D:\\") || b.contains("C:\\")), "Zero local paths");
			tr.close();
		} finally {
			server.stop(0);
		}
	}

	private static void testOnlineCommonIntersectionEdgeCases() {
		final ArenaCandidatePool raw = ArenaCandidatePool.fromCandidates(sampleCandidates());
		final ArenaSession s = new ArenaSession();
		s.setCandidatePool(raw);
		s.applyRemoteRoomState(2L, "room_a", "A", ArenaMode.SCORE_4P, "sl10", ArenaPhase.PICK,
				1L, "m1", "m1s1", 1, 4, sampleSeats(), List.of(), List.of(), 0L, null, 2, false);
		assertTrue(!s.isOnlineIntersectionKnown() && !s.lockLocalPick(1L), "Unknown blocks lock");
		s.applyOnlineCommonHashes("room_a", 2L, List.of(SHA_1, SHA_2));
		assertEq(2, s.getCandidatePool().size(), "[A,B]");
		s.applyOnlineCommonHashes("room_a", 3L, List.of());
		assertTrue(s.getCandidatePool().isEmpty() && !s.lockLocalPick(1L), "Explicit [] blocks lock");
		s.applyOnlineCommonHashes("room_a", 4L, List.of(SHA_2));
		assertEq(1, s.getCandidatePool().size(), "[A,B]->[]->[B] recovered from rawLocalPool");
	}

	private static void testT1069PolicyCasesGolden() throws IOException {
		final Path policyPath = Path.of("..", "..", "bench", "runs", "20270101-d2-arena-skin", "policy-cases.json").normalize();
		if (Files.isRegularFile(policyPath)) {
			final JsonValue root = new JsonReader().parse(Files.readString(policyPath, StandardCharsets.UTF_8));
			for (JsonValue sc : root.get("stage")) {
				final int notes = sc.getInt("notes");
				final JsonValue ex = sc.get("ex");
				final JsonValue bp = sc.get("bp");
				final Set<Integer> inactive = new java.util.HashSet<>();
				for (JsonValue in : sc.get("inactive")) inactive.add(in.asInt());
				final List<ArenaMatchRules.SeatStageInput> inputs = new ArrayList<>();
				for (int i = 0; i < ex.size; i++) {
					inputs.add(new ArenaMatchRules.SeatStageInput(i, ex.getInt(i), bp.getInt(i), notes, inactive.contains(i), false));
				}
				final ArenaMatchRules.StageSettlement st = ArenaMatchRules.settleStage(1, notes, inputs);
				for (int i = 0; i < sc.get("points").size; i++) {
					assertEq(sc.get("points").getInt(i), st.bySeat().get(i).points(), sc.getString("name") + " pts");
					if (!sc.get("activeRanks").get(i).isNull()) {
						assertEq(sc.get("activeRanks").getInt(i), st.bySeat().get(i).rank(), sc.getString("name") + " rank");
					}
				}
			}
		}
	}

	private static void testT1075WireBoundaryCases() throws Exception {
		final ArenaCandidatePool abPool = ArenaCandidatePool.fromCandidates(List.of(
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_1, ""), "A", "", "", 7, 12, 1000, 170, 170, "sl1", 0, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_2, ""), "B", "", "", 7, 12, 1000, 170, 170, "sl1", 1, null, null)));

		final ArenaSession sA = new ArenaSession();
		sA.setCandidatePool(abPool);
		final RiceIrArenaTransport tA = new RiceIrArenaTransport(sA, "http://127.0.0.1:1", "", "p1");
		tA.handleIncomingWsMessage(probeStateJson(10, "PICKING", "READY", "IDLE"));
		sA.applyOnlineCommonHashes("ROOM_A", 10L, List.of(SHA_1));
		tA.handleIncomingWsMessage(probeStateJson(11, "PICKING", "UNKNOWN", "IDLE"));
		assertTrue(!sA.isOnlineIntersectionKnown() && sA.getCandidatePool().isEmpty(), "T1075: explicit UNKNOWN clears READY");
		assertTrue(!sA.applyOnlineCommonHashes("ROOM_A", 10L, List.of(SHA_1)) && sA.getCandidatePool().isEmpty(), "T1075: pre-UNKNOWN cannot revive");

		final ArenaSession sB = new ArenaSession();
		sB.setCandidatePool(abPool);
		final RiceIrArenaTransport tB = new RiceIrArenaTransport(sB, "http://127.0.0.1:1", "", "p1");
		tB.handleIncomingWsMessage(probeStateJson(10, "PICKING", "READY", "IDLE"));
		sB.applyOnlineCommonHashes("ROOM_A", 10L, List.of(SHA_1));
		tB.handleIncomingWsMessage(probeStateJson(12, "PICKING", "EMPTY", "IDLE"));
		assertTrue(sB.getCandidatePool().isEmpty() && sB.isOnlineIntersectionKnown(), "T1075: EMPTY clears");
		assertTrue(!sB.applyOnlineCommonHashes("ROOM_A", 11L, List.of(SHA_1)), "T1075: stale before EMPTY rejected");
		assertTrue(sB.applyOnlineCommonHashes("ROOM_A", 13L, List.of(SHA_2)) && sB.getCandidatePool().findBySha256(SHA_2) != null, "T1075: EMPTY -> B recovers");

		final ArenaSession sC = new ArenaSession();
		sC.setCandidatePool(abPool);
		final RiceIrArenaTransport tC = new RiceIrArenaTransport(sC, "http://127.0.0.1:1", "", "p1");
		tC.handleIncomingWsMessage(probeStateJson(10, "PICKING", "READY", "IDLE"));
		tC.handleIncomingWsMessage("{\"type\":\"room_deleted\",\"code\":\"ROOM_B\"}");
		assertTrue(sC.isActive() && "ROOM_A".equals(sC.getRoomCode()), "T1075: foreign room_deleted ignored");

		for (String load : List.of("PLAYING", "FINISHED", "FORFEITED", "LOAD_FAILED")) {
			final ArenaSession sD = new ArenaSession();
			final RiceIrArenaTransport tD = new RiceIrArenaTransport(sD, "http://127.0.0.1:1", "", "p1");
			tD.handleIncomingWsMessage(probeStateJson(20, "PLAYING", "READY", load));
			tD.handleIncomingWsMessage(probeProgressJson("m1s1", 6));
			assertEq(600, sD.snapshot().seats().get(0).live().exScore(), "T1075: " + load + " lower seq");
			tD.handleIncomingWsMessage(probeProgressJson("old-stage", 9));
			assertEq(600, sD.snapshot().seats().get(0).live().exScore(), "T1075: " + load + " old stageId");

			final ArenaSession sE = new ArenaSession();
			final RiceIrArenaTransport tE = new RiceIrArenaTransport(sE, "http://127.0.0.1:1", "", "p1");
			tE.handleIncomingWsMessage(probeStateJson(20, "PLAYING", "READY", load));
			tE.handleIncomingWsMessage(probeProgressJson("m1s1", 9));
			assertEq("PLAYING".equals(load) ? 800 : 600, sE.snapshot().seats().get(0).live().exScore(), "T1075: " + load + " terminal guard");
		}

		// 5) Sparse/reordered seats ([0,2,3], [0,2,3,1], [1,0,3,2]) & startAt (#delivery #1474/#1475)
		final int[][] orders = {{0, 2, 3}, {0, 2, 3, 1}, {1, 0, 3, 2}};
		for (int idx = 0; idx < orders.length; idx++) {
			final int[] ord = orders[idx];
			final StringBuilder pJson = new StringBuilder("[");
			for (int k = 0; k < ord.length; k++) {
				if (k > 0) pJson.append(',');
				final int seatNo = ord[k];
				final boolean locked = seatNo == 2;
				pJson.append("{\"handle\":\"p").append(seatNo).append("\",\"displayName\":\"P").append(seatNo)
						.append("\",\"seatIndex\":").append(seatNo)
						.append(",\"pickLocked\":").append(locked)
						.append(",\"loadState\":\"READY\",\"currentEx\":0,\"lastSeq\":0}");
			}
			pJson.append(']');
			final ArenaSession sp = new ArenaSession();
			final RiceIrArenaTransport tp = new RiceIrArenaTransport(sp, "http://127.0.0.1:1", "", "p2");
			final long futureStart = System.currentTimeMillis() + 1500L;
			tp.handleIncomingWsMessage("{\"type\":\"room\",\"state\":{\"code\":\"SPARSE\",\"name\":\"S\",\"roomRevision\":" + (30 + idx)
					+ ",\"mode\":\"4P_SCORE\",\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"m1s1\",\"stageIndex\":1"
					+ ",\"phase\":\"PICKING\",\"startAt\":" + futureStart + ",\"commonChartState\":\"READY\",\"commonChartCount\":1"
					+ ",\"players\":" + pJson + "}}");
			final ArenaModels.ArenaSessionSnapshot snap = sp.snapshot();
			assertEq(2, snap.localSeatIndex(), "Sparse order " + idx + " localSeatIndex == 2");
			assertTrue(sp.isLocalSeated(), "Sparse order " + idx + " isLocalSeated == true under count-only READY snapshot (#1479)");
			assertTrue(snap.blindPick().localLocked(), "Sparse order " + idx + " seat2 localLocked MUST be true by seatIndex, not list position");
			assertTrue(snap.startAtMonoMs() > 0L, "startAt preserved into startAtMonoMs");
			// Explicit UNKNOWN / EMPTY pool transitions MUST NOT clobber confirmed localSeatIndex (#delivery #1479)
			tp.handleIncomingWsMessage("{\"type\":\"room\",\"state\":{\"code\":\"SPARSE\",\"name\":\"S\",\"roomRevision\":" + (40 + idx)
					+ ",\"mode\":\"4P_SCORE\",\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"m1s1\",\"stageIndex\":1"
					+ ",\"phase\":\"PICKING\",\"commonChartState\":\"UNKNOWN\",\"commonChartCount\":0"
					+ ",\"players\":" + pJson + "}}");
			assertEq(2, sp.getLocalSeatIndex(), "UNKNOWN pool transition keeps localSeatIndex == 2");
			assertTrue(sp.snapshot().blindPick().localLocked(), "UNKNOWN pool transition keeps localLocked == true");
			tp.handleIncomingWsMessage("{\"type\":\"room\",\"state\":{\"code\":\"SPARSE\",\"name\":\"S\",\"roomRevision\":" + (50 + idx)
					+ ",\"mode\":\"4P_SCORE\",\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"m1s1\",\"stageIndex\":1"
					+ ",\"phase\":\"PICKING\",\"commonChartState\":\"EMPTY\",\"commonChartCount\":0"
					+ ",\"players\":" + pJson + "}}");
			assertEq(2, sp.getLocalSeatIndex(), "EMPTY pool transition keeps localSeatIndex == 2");
		}
		assertTrue(RiceIrArenaTransport.MAX_WIRE_LIBRARY_HASHES * 67 + 20 < 256 * 1024, "Wire library cap fits cleanly inside 256 KiB guard");

		// 6) Online identity confirmation via /api/auth/me (local display name != IR handle) & spectator unseated (#delivery #1477)
		final ArenaSession specSession = new ArenaSession();
		final RiceIrArenaTransport specTransport = new RiceIrArenaTransport(specSession, "http://127.0.0.1:1", "", "spectator_user");
		specTransport.handleIncomingWsMessage(probeStateJson(40, "PICKING", "READY", "IDLE"));
		assertEq(ArenaSession.UNSEATED, specSession.getLocalSeatIndex(), "Spectator is UNSEATED (-1), never falls back to P1 (0)");
		assertTrue(!specSession.isLocalSeated(), "Spectator isLocalSeated == false");
		assertTrue(!specSession.lockLocalPick(1L), "Spectator cannot lock picks");
		assertTrue(!specSession.currentPlayContext().arenaActive(), "Spectator has no active ArenaPlayContext");

		final HttpServer authServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		authServer.createContext("/", (HttpExchange ex) -> {
			final String p = ex.getRequestURI().getPath();
			String resp = "{\"ok\":true}";
			int st = 200;
			if ("/api/auth/me".equals(p)) {
				resp = "{\"user\":{\"handle\":\"ir_real_handle\",\"displayName\":\"Local Display Diff\"}}";
			} else if ("/api/arena/rooms/rmid01/join".equals(p)) {
				resp = "{\"ok\":true,\"state\":{\"code\":\"rmid01\",\"name\":\"ID Test\",\"mode\":\"4P_SCORE\",\"diffRange\":\"sl10\",\"phase\":\"LOBBY\",\"roomRevision\":2,\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"\",\"stageIndex\":0,\"totalTracks\":4,\"commonChartState\":\"UNKNOWN\",\"commonChartCount\":0,\"tracks\":[],\"players\":["
						+ "{\"handle\":\"other_p0\",\"displayName\":\"Other\",\"seatIndex\":0,\"isBot\":false,\"ready\":true,\"loadState\":\"READY\",\"pickLocked\":false},"
						+ "{\"handle\":\"ir_real_handle\",\"displayName\":\"Local Display Diff\",\"seatIndex\":2,\"isBot\":false,\"ready\":false,\"loadState\":\"IDLE\",\"pickLocked\":false}"
						+ "],\"stageResults\":[],\"standings\":[],\"updatedAt\":1700000000000}}";
			} else if (p.startsWith("/ws/arena/")) {
				st = 426; resp = "{\"error\":\"Expected WebSocket\"}";
			}
			final byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(st, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		authServer.start();
		try {
			final ArenaSession idSession = new ArenaSession();
			// Pass empty localHandle -> transport MUST resolve real handle from /api/auth/me rather than assuming display name or seat 0!
			final RiceIrArenaTransport idTr = new RiceIrArenaTransport(idSession, "http://127.0.0.1:" + authServer.getAddress().getPort(), "tok_real", "");
			// Strict [a-z0-9]{4,12} validation without stripping invalid characters (#delivery #1481)
			assertEq("", RiceIrArenaTransport.normalizeAndValidateCode("ab_c!123"), "Rejects punctuation without stripping");
			assertEq("", RiceIrArenaTransport.normalizeAndValidateCode("rm_id"), "Rejects underscore");
			assertEq("", RiceIrArenaTransport.normalizeAndValidateCode("abc"), "Rejects < 4 chars");
			assertEq("", RiceIrArenaTransport.normalizeAndValidateCode("1234567890123"), "Rejects > 12 chars");
			assertEq("rmid01", RiceIrArenaTransport.normalizeAndValidateCode("  RMID01 "), "Accepts trimmed lowercase [a-z0-9]{4,12}");
			assertTrue(idTr.joinRoom("rm_id", ArenaCandidatePool.empty()).isCompletedExceptionally(), "joinRoom rejects invalid code fail-closed");
			idTr.joinRoom("rmid01", ArenaCandidatePool.fromCandidates(sampleCandidates())).get(5, TimeUnit.SECONDS);
			assertEq("ir_real_handle", idTr.getConfirmedHandle(), "Confirmed handle resolved from /api/auth/me");
			assertEq(2, idSession.getLocalSeatIndex(), "Matched seatIndex 2 by server handle even when display name differs");
			assertTrue(idSession.isLocalSeated(), "Confirmed seat isLocalSeated == true");
			idTr.close();
		} finally {
			authServer.stop(0);
		}

		// 7) Online startAt + local LOADED barrier (#delivery #1486): PLAYING snapshot MUST hold Decide until
		//    BOTH local seat is LOADED AND monotonic clock reaches startAtMonoMs!
		final AtomicLong fakeClock = new AtomicLong(10_000L);
		final AtomicInteger startPlayCount = new AtomicInteger(0);
		final ArenaSession startAtSession = new ArenaSession(fakeClock::get, new ArenaSession.Hooks() {
			@Override public void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track) {}
			@Override public void onStartPlay(long matchId, int stageIndex, int attemptId,
					ArenaModels.ArenaStageTrack track, ArenaPlayContext playContext) {
				startPlayCount.incrementAndGet();
			}
			@Override public void onAdvanceScreen(ArenaPhase newPhase, long matchId, int stageIndex) {}
			@Override public void onRestorePreArenaState() {}
			@Override public void onRecoveryNotice(String message) {}
		});
		startAtSession.setCandidatePool(abPool);
		final List<ArenaModels.ArenaSeat> onlineSeats = List.of(
				new ArenaModels.ArenaSeat(0, "p1", "P1", true, false, 1.0, true, true, ArenaSeatPlayState.READY, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY),
				new ArenaModels.ArenaSeat(1, "p2", "P2", false, false, 1.0, true, true, ArenaSeatPlayState.LOADED, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY));
		final List<ArenaModels.ArenaStageTrack> onlineTracks = List.of(
				new ArenaModels.ArenaStageTrack(1, 0, abPool.candidates().get(0)));
		// Server sends PLAYING with startAt = 12_000ms while local seat is NOT YET LOADED!
		startAtSession.applyRemoteRoomState(
				10L, "sync01", "Sync Room", ArenaMode.SCORE_4P, "sl10", ArenaPhase.PLAY, 1L, "m1", "m1s1", 1, 4,
				onlineSeats, onlineTracks, List.of(), 0L, 12_000L, List.of(SHA_1), 1, false);
		assertTrue(startAtSession.shouldHoldDecideNow(), "Hold Decide when PLAYING arrived before local LOADED + startAt (#1486)");
		assertEq(0, startPlayCount.get(), "onStartPlay MUST NOT fire before local LOADED");
		// Clock reaches 12_500ms, STILL not local LOADED -> still held!
		fakeClock.set(12_500L);
		startAtSession.tick();
		assertTrue(startAtSession.shouldHoldDecideNow(), "Still hold Decide when startAt reached but local seat not yet LOADED");
		assertEq(0, startPlayCount.get(), "Still 0 onStartPlay without local LOADED");
		// Now reset to before startAt (11_000ms) and mark local LOADED -> STILL held until startAt (12_000ms)!
		fakeClock.set(11_000L);
		assertTrue(startAtSession.markLocalChartLoaded(1L, 1, startAtSession.getAttemptId()), "Local seat marked LOADED");
		assertTrue(startAtSession.shouldHoldDecideNow(), "Hold Decide when LOADED but clock < startAtMonoMs (#1486)");
		assertEq(0, startPlayCount.get(), "0 onStartPlay before startAtMonoMs");
		// Clock reaches startAt (12_000ms) -> tick releases barrier ONCE!
		fakeClock.set(12_000L);
		startAtSession.tick();
		assertTrue(!startAtSession.shouldHoldDecideNow(), "Decide released at startAtMonoMs once LOADED");
		assertEq(1, startPlayCount.get(), "onStartPlay fired exactly once at startAt");
		startAtSession.tick();
		assertEq(1, startPlayCount.get(), "Subsequent ticks never duplicate onStartPlay");

		// 8) End-to-end REAL ArenaMod.onHostTick() + RiceIrArenaTransport + onDecideInput (#delivery #1525):
		//    Proves TITLE_WAIT dispatches LOADED + ready without 10s hang, and PLAYING with future startAt
		//    releases via ArenaMod.onHostTick() with ZERO additional WS/HTTP frames once startAt arrives!
		final Path tmpDir = Files.createTempDirectory("arena-online-start-");
		final Path chartFile = tmpDir.resolve("sync99.bms");
		final byte[] chartBytes = "#TITLE Sync99\n#00111:01\n".getBytes(StandardCharsets.UTF_8);
		Files.write(chartFile, chartBytes);
		final byte[] realDigest = java.security.MessageDigest.getInstance("SHA-256").digest(chartBytes);
		final StringBuilder realHex = new StringBuilder(64);
		for (byte b : realDigest) realHex.append(String.format("%02x", b & 0xFF));
		final String realSha = realHex.toString();
		final SongData realSong = makeSong("Sync99", realSha, "", 7, 12, 2000, chartFile);
		final bms.player.beatoraja.song.SongDatabaseAccessor realSongDb =
				(bms.player.beatoraja.song.SongDatabaseAccessor) java.lang.reflect.Proxy.newProxyInstance(
						bms.player.beatoraja.song.SongDatabaseAccessor.class.getClassLoader(),
						new Class<?>[]{bms.player.beatoraja.song.SongDatabaseAccessor.class},
						(proxy, method, args) -> "getSongDatas".equals(method.getName()) ? new SongData[]{realSong} : null);

		final AtomicInteger loadStatePosts = new AtomicInteger(0);
		final AtomicInteger readyPosts = new AtomicInteger(0);
		final AtomicReference<String> lastLoadStateBody = new AtomicReference<>("");
		final AtomicInteger decideLaunches = new AtomicInteger(0);
		final AtomicInteger playLaunches = new AtomicInteger(0);
		final HttpServer syncServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		final String trackJson = "[{\"stageIndex\":1,\"pickedBy\":\"buranka\",\"revealed\":true,\"chart\":{\"sha256\":\""
				+ realSha + "\",\"title\":\"Sync99\",\"level\":12,\"totalNotes\":2000}}]";
		syncServer.createContext("/api/arena/rooms/sync99/join", ex -> {
			final String body = "{\"selfHandle\":\"buranka\",\"state\":{\"code\":\"sync99\",\"name\":\"Sync99\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"TITLE_WAIT\",\"roomRevision\":1,\"matchSeq\":1,\"matchId\":\"m99\",\"stageId\":\"m99s1\",\"stageIndex\":1,\"trackIndex\":1,\"totalTracks\":4,\"commonChartCount\":1,\"readyDeadlineAt\":"
					+ (System.currentTimeMillis() + 5000L) + ",\"tracks\":" + trackJson
					+ ",\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":false,\"loadState\":\"IDLE\",\"libraryCount\":1,\"pickLocked\":true}],\"stageResults\":[],\"standings\":[]}}";
			final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		syncServer.createContext("/api/arena/rooms/sync99/library", ex -> {
			final byte[] bytes = ("{\"commonChartCount\":1,\"commonHashes\":[\"" + realSha + "\"]}").getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		syncServer.createContext("/api/arena/rooms/sync99/load-state", ex -> {
			final String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			lastLoadStateBody.set(reqBody);
			loadStatePosts.incrementAndGet();
			final String body = "{\"state\":{\"code\":\"sync99\",\"name\":\"Sync99\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"TITLE_WAIT\",\"roomRevision\":2,\"matchSeq\":1,\"matchId\":\"m99\",\"stageId\":\"m99s1\",\"stageIndex\":1,\"trackIndex\":1,\"totalTracks\":4,\"commonChartCount\":1,\"readyDeadlineAt\":"
					+ (System.currentTimeMillis() + 5000L) + ",\"tracks\":" + trackJson
					+ ",\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":false,\"loadState\":\"LOADED\",\"libraryCount\":1,\"pickLocked\":true}],\"stageResults\":[],\"standings\":[]}}";
			final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		syncServer.createContext("/api/arena/rooms/sync99/ready", ex -> {
			readyPosts.incrementAndGet();
			// Server broadcasts PLAYING with startAt 180ms in the future; NO further WS frames will be sent!
			final long futureStartAt = System.currentTimeMillis() + 180L;
			final String body = "{\"state\":{\"code\":\"sync99\",\"name\":\"Sync99\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"PLAYING\",\"roomRevision\":3,\"matchSeq\":1,\"matchId\":\"m99\",\"stageId\":\"m99s1\",\"stageIndex\":1,\"trackIndex\":1,\"totalTracks\":4,\"commonChartCount\":1,\"startAt\":"
					+ futureStartAt + ",\"tracks\":" + trackJson
					+ ",\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":true,\"loadState\":\"LOADED\",\"libraryCount\":1,\"pickLocked\":true}],\"stageResults\":[],\"standings\":[]}}";
			final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		syncServer.createContext("/api/arena/rooms/sync99/leave", ex -> {
			final byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
		});
		syncServer.start();
		try {
			final bms.player.beatoraja.mod.ModHostContext syncHost = new bms.player.beatoraja.mod.ModHostContext() {
				@Override public bms.player.beatoraja.menu.ModMenuRegistry getModMenuRegistry() { return new bms.player.beatoraja.menu.ModMenuRegistry(); }
				@Override public bms.player.beatoraja.MainState.MainStateType getCurrentStateType() { return bms.player.beatoraja.MainState.MainStateType.MUSICSELECT; }
				@Override public bms.player.beatoraja.MainState getCurrentState() { return null; }
				@Override public bms.player.beatoraja.PlayerConfig getPlayerConfig() { return new bms.player.beatoraja.PlayerConfig(); }
				@Override public bms.player.beatoraja.song.SongDatabaseAccessor getSongDatabase() { return realSongDb; }
				@Override public bms.player.beatoraja.PlayDataAccessor getPlayDataAccessor() { return null; }
				@Override public bms.player.beatoraja.TableData[] getLoadedTables() { return new bms.player.beatoraja.TableData[0]; }
				@Override public bms.player.beatoraja.MainController.IRStatus[] getIrStatuses() { return new bms.player.beatoraja.MainController.IRStatus[0]; }
				@Override public bms.player.beatoraja.mod.ModSingleSongIrGate getSingleSongIrGate() { return new bms.player.beatoraja.mod.ModSingleSongIrGate(); }
				@Override public void closeInGameMenu() {}
				@Override public void requestStateChange(bms.player.beatoraja.MainState.MainStateType target) {}
				@Override public void showMessage(String text, com.badlogic.gdx.graphics.Color color, int durationMs) {}
				@Override public boolean enterSelectBarSession(String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars, int selectedIndex, bms.player.beatoraja.mod.ModSelectBarHandler handler) { return true; }
				@Override public boolean updateSelectBars(String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars, int selectedIndex) { return true; }
				@Override public boolean exitSelectBarSession(String modId) { return true; }
				@Override public boolean isSelectBarSessionActive(String modId) { return false; }
				@Override public boolean launchIsolatedPlay(SongData song, bms.player.beatoraja.mod.ModPlayIsolationPolicy policy, boolean showDecide) {
					if (showDecide) decideLaunches.incrementAndGet();
					else playLaunches.incrementAndGet();
					return true;
				}
				@Override public void setActivePlayIsolationPolicy(bms.player.beatoraja.mod.ModPlayIsolationPolicy policy) {}
				@Override public void clearPlayIsolationPolicy(String ownerModId) {}
				@Override public void addLifecycleListener(String modId, bms.player.beatoraja.mod.ModLifecycleListener listener) {}
				@Override public void removeLifecycleListener(String modId) {}
				@Override public void postToRenderThread(String modId, Runnable task) { task.run(); }
			};
			final ArenaMod mod = new ArenaMod();
			mod.onLoad(syncHost);
			mod.onEnable(syncHost);
			mod.configureOnlineEndpoint("http://127.0.0.1:" + syncServer.getAddress().getPort(), "tok", "buranka");
			assertTrue(mod.openHub(), "Opened Arena Hub");
			mod.onConfirm(bms.player.beatoraja.mod.ModSelectBarHandler.ModActionBar.action("join_code", "Join", "sync99"));

			// Wait for join -> TITLE_WAIT -> MusicDecide launched, WITHOUT prematurely sending LOADED (#1534/#1535)!
			final long joinWaitEnd = System.currentTimeMillis() + 5000L;
			while (decideLaunches.get() < 1 && System.currentTimeMillis() < joinWaitEnd) {
				Thread.sleep(15L);
			}
			Thread.sleep(60L);
			assertEq(1, decideLaunches.get(), "MusicDecide launched on TITLE_WAIT");
			assertEq(0, loadStatePosts.get(), "TITLE_WAIT preserves 10s prep window without premature LOADED (#1534)");
			assertTrue(mod.holdDecideScreen(null, 0L), "MusicDecide held during TITLE_WAIT");
			assertEq(0, playLaunches.get(), "Play NOT launched yet during TITLE_WAIT");

			// Press confirm on MusicDecide -> sends /load-state(LOADED) + /ready -> server replies PLAYING + future startAt!
			assertTrue(mod.onDecideInput(null, true, false), "onDecideInput handled confirm");
			final long readyWaitEnd = System.currentTimeMillis() + 5000L;
			while ((loadStatePosts.get() < 1 || readyPosts.get() < 1 || mod.getSession().getPhase() != ArenaPhase.PLAY)
					&& System.currentTimeMillis() < readyWaitEnd) {
				Thread.sleep(15L);
			}
			assertEq(1, loadStatePosts.get(), "Decide confirm reported LOADED once after host Decide launch (#1525/#1534)");
			assertTrue(lastLoadStateBody.get().contains("\"LOADED\""), "POST /load-state payload carried LOADED");
			assertEq(1, readyPosts.get(), "POST /ready sent once on Decide confirm");
			assertTrue(mod.holdDecideScreen(null, 50L), "MusicDecide STILL held immediately after PLAYING while clock < startAt (#1525)");
			assertEq(0, playLaunches.get(), "Play NOT launched before startAt");

			// Drive ONLY real ArenaMod.onHostTick() with ZERO extra server broadcasts -> MUST release after startAt!
			final long tickEnd = System.currentTimeMillis() + 2000L;
			while (playLaunches.get() == 0 && System.currentTimeMillis() < tickEnd) {
				mod.onHostTick();
				Thread.sleep(20L);
			}
			assertEq(1, playLaunches.get(), "Real ArenaMod.onHostTick() released startAt barrier and launched PLAY once (#1525)");
			assertTrue(!mod.holdDecideScreen(null, 500L), "MusicDecide released after startAt");
			mod.onHostTick();
			assertEq(1, playLaunches.get(), "Subsequent onHostTick() calls never double-launch PLAY");

			// #delivery #1530 ResultHold: while phase == PLAY (local finished early, waiting for server settlement),
			// holdResultScreen MUST stay true, confirm input MUST be consumed (true), and onDisable() releases hold!
			assertTrue(mod.holdResultScreen(null, 3001L), "Result screen held during PLAY while waiting for server settlement (#1530)");
			assertTrue(mod.onResultInput(null, true, false), "Confirm on Result during PLAY consumed instead of falling through (#1530)");
			mod.onDisable();
			assertTrue(!mod.holdResultScreen(null, 3001L), "Disabling mod immediately releases holdResultScreen (#1530)");
			mod.onUnload();

			// 9) #delivery #1527 LostChart guards:
			//    (a) Missing local SHA (metadata-only candidate with songData==null) reports LOAD_FAILED (NEVER LOADED),
			//        never launches Decide/Play, and blocks onDecideInput setReady(true)!
			//    (b) Server already marking local seat LOAD_FAILED prevents subsequent PLAYING from reporting LOADED
			//        or launching Decide/Play, while next stage recovers cleanly when owned locally!
			final AtomicInteger lostLoadedPosts = new AtomicInteger(0);
			final AtomicInteger lostFailedPosts = new AtomicInteger(0);
			final AtomicInteger lostReadyPosts = new AtomicInteger(0);
			final AtomicInteger lostDecideLaunches = new AtomicInteger(0);
			final AtomicInteger lostPlayLaunches = new AtomicInteger(0);
			final String missingSha = "f".repeat(64);
			final HttpServer lostServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			lostServer.createContext("/api/arena/rooms/lost01/join", ex -> {
				final String body = "{\"selfHandle\":\"buranka\",\"state\":{\"code\":\"lost01\",\"name\":\"Lost01\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"TITLE_WAIT\",\"roomRevision\":1,\"matchSeq\":1,\"matchId\":\"mL\",\"stageId\":\"mLs1\",\"stageIndex\":1,\"trackIndex\":1,\"totalTracks\":4,\"commonChartCount\":0,\"tracks\":[{\"stageIndex\":1,\"pickedBy\":\"p2\",\"revealed\":true,\"chart\":{\"sha256\":\""
						+ missingSha + "\",\"title\":\"MissingChart\",\"level\":12,\"totalNotes\":1800}}],\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":false,\"loadState\":\"IDLE\",\"libraryCount\":1,\"pickLocked\":true}],\"stageResults\":[],\"standings\":[]}}";
				final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, bytes.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
			});
			lostServer.createContext("/api/arena/rooms/lost01/library", ex -> {
				final byte[] bytes = "{\"commonChartCount\":0,\"commonHashes\":[]}".getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, bytes.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
			});
			lostServer.createContext("/api/arena/rooms/lost01/load-state", ex -> {
				final String rb = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (rb.contains("\"LOADED\"")) lostLoadedPosts.incrementAndGet();
				if (rb.contains("\"LOAD_FAILED\"")) lostFailedPosts.incrementAndGet();
				final String body = "{\"state\":{\"code\":\"lost01\",\"name\":\"Lost01\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"PLAYING\",\"roomRevision\":2,\"matchSeq\":1,\"matchId\":\"mL\",\"stageId\":\"mLs1\",\"stageIndex\":1,\"trackIndex\":1,\"totalTracks\":4,\"commonChartCount\":0,\"startAt\":"
						+ (System.currentTimeMillis() - 10L) + ",\"tracks\":[{\"stageIndex\":1,\"pickedBy\":\"p2\",\"revealed\":true,\"chart\":{\"sha256\":\""
						+ missingSha + "\",\"title\":\"MissingChart\",\"level\":12,\"totalNotes\":1800}}],\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":false,\"loadState\":\"LOAD_FAILED\",\"libraryCount\":1,\"pickLocked\":true}],\"stageResults\":[],\"standings\":[]}}";
				final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, bytes.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
			});
			lostServer.createContext("/api/arena/rooms/lost01/ready", ex -> {
				lostReadyPosts.incrementAndGet();
				final byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, bytes.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
			});
			lostServer.createContext("/api/arena/rooms/lost01/leave", ex -> {
				final byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, bytes.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
			});
			lostServer.start();
			try {
				final bms.player.beatoraja.mod.ModHostContext lostHost = new bms.player.beatoraja.mod.ModHostContext() {
					@Override public bms.player.beatoraja.menu.ModMenuRegistry getModMenuRegistry() { return new bms.player.beatoraja.menu.ModMenuRegistry(); }
					@Override public bms.player.beatoraja.MainState.MainStateType getCurrentStateType() { return bms.player.beatoraja.MainState.MainStateType.MUSICSELECT; }
					@Override public bms.player.beatoraja.MainState getCurrentState() { return null; }
					@Override public bms.player.beatoraja.PlayerConfig getPlayerConfig() { return new bms.player.beatoraja.PlayerConfig(); }
					@Override public bms.player.beatoraja.song.SongDatabaseAccessor getSongDatabase() { return realSongDb; }
					@Override public bms.player.beatoraja.PlayDataAccessor getPlayDataAccessor() { return null; }
					@Override public bms.player.beatoraja.TableData[] getLoadedTables() { return new bms.player.beatoraja.TableData[0]; }
					@Override public bms.player.beatoraja.MainController.IRStatus[] getIrStatuses() { return new bms.player.beatoraja.MainController.IRStatus[0]; }
					@Override public bms.player.beatoraja.mod.ModSingleSongIrGate getSingleSongIrGate() { return new bms.player.beatoraja.mod.ModSingleSongIrGate(); }
					@Override public void closeInGameMenu() {}
					@Override public void requestStateChange(bms.player.beatoraja.MainState.MainStateType target) {}
					@Override public void showMessage(String text, com.badlogic.gdx.graphics.Color color, int durationMs) {}
					@Override public boolean enterSelectBarSession(String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars, int selectedIndex, bms.player.beatoraja.mod.ModSelectBarHandler handler) { return true; }
					@Override public boolean updateSelectBars(String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars, int selectedIndex) { return true; }
					@Override public boolean exitSelectBarSession(String modId) { return true; }
					@Override public boolean isSelectBarSessionActive(String modId) { return false; }
					@Override public boolean launchIsolatedPlay(SongData song, bms.player.beatoraja.mod.ModPlayIsolationPolicy policy, boolean showDecide) {
						if (showDecide) lostDecideLaunches.incrementAndGet();
						else lostPlayLaunches.incrementAndGet();
						return true;
					}
					@Override public void setActivePlayIsolationPolicy(bms.player.beatoraja.mod.ModPlayIsolationPolicy policy) {}
					@Override public void clearPlayIsolationPolicy(String ownerModId) {}
					@Override public void addLifecycleListener(String modId, bms.player.beatoraja.mod.ModLifecycleListener listener) {}
					@Override public void removeLifecycleListener(String modId) {}
					@Override public void postToRenderThread(String modId, Runnable task) { task.run(); }
				};
				final ArenaMod lostMod = new ArenaMod();
				lostMod.onLoad(lostHost);
				lostMod.onEnable(lostHost);
				lostMod.configureOnlineEndpoint("http://127.0.0.1:" + lostServer.getAddress().getPort(), "tok", "buranka");
				assertTrue(lostMod.openHub(), "Opened Arena Hub for lost01");
				lostMod.onConfirm(bms.player.beatoraja.mod.ModSelectBarHandler.ModActionBar.action("join_code", "Join", "lost01"));

				final long lostEnd = System.currentTimeMillis() + 5000L;
				while (lostFailedPosts.get() < 1 && System.currentTimeMillis() < lostEnd) {
					Thread.sleep(15L);
				}
				Thread.sleep(120L); // Allow PLAYING response from /load-state to settle
				lostMod.onDecideInput(null, true, false);
				lostMod.onHostTick();
				assertEq(1, lostFailedPosts.get(), "Missing local SHA reported LOAD_FAILED once (#1527)");
				assertEq(0, lostLoadedPosts.get(), "Missing local SHA & server LOAD_FAILED NEVER reported LOADED (#1527)");
				assertEq(0, lostReadyPosts.get(), "Terminal LOAD_FAILED seat NEVER sends setReady(true) (#1527)");
				assertEq(0, lostDecideLaunches.get(), "Terminal LOAD_FAILED seat NEVER launches MusicDecide (#1527)");
				assertEq(0, lostPlayLaunches.get(), "Terminal LOAD_FAILED seat NEVER launches BMSPlayer (#1527)");
				assertTrue(!lostMod.holdDecideScreen(null, 0L), "Terminal LOAD_FAILED seat does NOT hold Decide screen (#1527)");

				// Now server moves to stage 2 with locally-owned chart realSha -> launches Decide, then confirm reports LOADED!
				final ArenaModels.ArenaCandidate ownedCand = lostMod.getSession().getRawLocalPool().findBySha256(realSha);
				lostMod.getSession().applyRemoteRoomState(
						3L, "lost01", "Lost01", ArenaMode.SCORE_4P, "ALL", ArenaPhase.WAIT, 1L, "mL", "mLs2", 2, 4,
						List.of(new ArenaModels.ArenaSeat(0, "buranka", "BURANKA", true, false, 1.0, false, true, ArenaSeatPlayState.IDLE, 0, 0, 0, ArenaModels.ArenaLiveTelemetry.EMPTY)),
						List.of(new ArenaModels.ArenaStageTrack(1, 0, null), new ArenaModels.ArenaStageTrack(2, 0, ownedCand)),
						List.of(), 0L, 0L, List.of(realSha), 1, false);
				final long recDecideEnd = System.currentTimeMillis() + 5000L;
				while (lostDecideLaunches.get() < 1 && System.currentTimeMillis() < recDecideEnd) {
					Thread.sleep(15L);
				}
				assertEq(1, lostDecideLaunches.get(), "Stage 2 with locally owned chart launches MusicDecide normally");
				assertEq(0, lostLoadedPosts.get(), "Stage 2 waits for user confirm before reporting LOADED (#1534)");
				assertTrue(lostMod.onDecideInput(null, true, false), "Stage 2 Decide confirm accepted");
				final long recEnd = System.currentTimeMillis() + 5000L;
				while (lostLoadedPosts.get() < 1 && System.currentTimeMillis() < recEnd) {
					Thread.sleep(15L);
				}
				assertEq(1, lostLoadedPosts.get(), "Stage 2 with locally owned chart reports LOADED on confirm (#1527/#1534)");
				lostMod.onUnload();
			} finally {
				lostServer.stop(0);
			}

			// 10) #delivery #1533 Late REST replies held across leaveRoom()/rejoin/newroom/close MUST NEVER
			//     reactivate oldroom or overwrite newroom/same-code rejoin!
			final java.util.concurrent.CountDownLatch holdReply = new java.util.concurrent.CountDownLatch(1);
			final java.util.concurrent.CountDownLatch arrivedAtServer = new java.util.concurrent.CountDownLatch(3);
			final HttpServer lateServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			lateServer.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
			lateServer.createContext("/api/arena/rooms/oldroom/join", ex -> {
				final byte[] b = ("{\"selfHandle\":\"buranka\",\"state\":" + mockRoomStateJson("oldroom", 1, 1, "m1", "m1s1", 1, "LOBBY", "IDLE") + "}").getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, b.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(b); }
			});
			lateServer.createContext("/api/arena/rooms/oldroom/leave", ex -> {
				final byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, b.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(b); }
			});
			for (String ep : new String[]{"ready", "load-state", "advance"}) {
				lateServer.createContext("/api/arena/rooms/oldroom/" + ep, ex -> {
					arrivedAtServer.countDown();
					try { holdReply.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
					final byte[] b = ("{\"state\":" + mockRoomStateJson("oldroom", 99, 1, "m1", "m1s1", 1, "PLAYING", "LOADED") + "}").getBytes(StandardCharsets.UTF_8);
					ex.getResponseHeaders().add("Content-Type", "application/json");
					ex.sendResponseHeaders(200, b.length);
					try (OutputStream os = ex.getResponseBody()) { os.write(b); }
				});
			}
			lateServer.createContext("/api/arena/rooms/newroom/join", ex -> {
				final byte[] b = ("{\"selfHandle\":\"buranka\",\"state\":" + mockRoomStateJson("newroom", 1, 1, "m2", "m2s1", 0, "LOBBY", "IDLE") + "}").getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, b.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(b); }
			});
			lateServer.start();
			try {
				final String lateBase = "http://127.0.0.1:" + lateServer.getAddress().getPort();
				final ArenaSession lateSession = new ArenaSession();
				final RiceIrArenaTransport oldTr = new RiceIrArenaTransport(lateSession, lateBase, "tok", "buranka");
				oldTr.joinRoom("oldroom", abPool).get(5, TimeUnit.SECONDS);
				assertEq("oldroom", lateSession.getRoomCode(), "Joined oldroom");

				// Fire ready, load-state, advance concurrently while server holds all 3 responses!
				final var fReady = oldTr.setReady(true);
				final var fLoad = oldTr.reportLoadState(ArenaSeatPlayState.LOADED);
				final var fAdv = oldTr.advanceStage();
				assertTrue(arrivedAtServer.await(5, TimeUnit.SECONDS), "All 3 in-flight REST calls reached server");

				// Now leave oldroom BEFORE any of the 3 responses return!
				oldTr.leaveRoom().get(5, TimeUnit.SECONDS);
				assertTrue(!lateSession.isActive(), "Session inactive after leaveRoom()");

				// Release all 3 late responses -> MUST NOT reactivate oldroom!
				holdReply.countDown();
				java.util.concurrent.CompletableFuture.allOf(fReady, fLoad, fAdv).get(5, TimeUnit.SECONDS);
				assertTrue(!lateSession.isActive(), "Late ready/load-state/advance replies after leaveRoom NEVER reactivate oldroom (#1533)");
				assertEq("", lateSession.getRoomCode(), "roomCode stays cleared after late replies");

				// Also verify joining newroom after leaving oldroom is untouched by late oldTr close/replies!
				final RiceIrArenaTransport newTr = new RiceIrArenaTransport(lateSession, lateBase, "tok", "buranka");
				newTr.joinRoom("newroom", abPool).get(5, TimeUnit.SECONDS);
				oldTr.close();
				assertTrue(lateSession.isActive() && "newroom".equals(lateSession.getRoomCode()),
						"Joining newroom stays intact after closing old transport (#1533)");
				newTr.close();
			} finally {
				lateServer.stop(0);
			}
		} finally {
			syncServer.stop(0);
			Files.deleteIfExists(chartFile);
			Files.deleteIfExists(tmpDir);
		}
	}

	/**
	 * #general #1422 / T1239 / #delivery #1846/#1854:
	 * Verifies async non-blocking room opening (Local, Online Create, Online Join), immediate
	 * cancellable LOADING bars, zero DB/disk I/O on caller thread, stale-generation fencing on
	 * cancel/disable, zero archive decompression on {@code requireReadable=false} even with
	 * {@code getAllPaths()} populated, and lazy bot pick skipping unreadable files.
	 */
	private static void testAsyncFastOpenCancelAndZeroIoPool() throws Exception {
		final Path tmpDir = Files.createTempDirectory("arena-async-pool-");
		final Path realZip = tmpDir.resolve("pack.zip");
		final Path missingZip = tmpDir.resolve("missing_pack.zip");
		final byte[] chartBytes = "#TITLE AsyncZip\n#BPM 160\n".getBytes(StandardCharsets.UTF_8);
		try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(realZip))) {
			zos.putNextEntry(new java.util.zip.ZipEntry("songs/real.bms"));
			zos.write(chartBytes);
			zos.closeEntry();
		}
		final Path realZipEntry = bms.player.beatoraja.song.archive.SongArchives.virtualPath(realZip, "songs/real.bms");
		final Path missingZipEntry = bms.player.beatoraja.song.archive.SongArchives.virtualPath(missingZip, "songs/missing.bms");
		final String realZipSha = ArenaCandidatePool.hashFile(realZipEntry, "SHA-256");

		try {
			// 1) ArenaCandidatePool.build(..., requireReadable=false) MUST NOT open archives or stat files,
			//    even when song.getAllPaths() has multiple entries (#delivery #1854).
			final List<SongData> syntheticRows = new ArrayList<>(2050);
			final SongData multiPathSong = makeSong("MultiPathZip", realZipSha, "", 7, 12, 1800, realZipEntry);
			multiPathSong.setPath(missingZipEntry.toString());
			multiPathSong.addAnotherPath(realZipEntry.toString());
			syntheticRows.add(multiPathSong);
			for (int i = 0; i < 2048; i++) {
				final String h = String.format("%064x", i + 0x1000);
				final SongData s = makeSong("ZipChart-" + i, h, "", 7, 10, 1200, missingZipEntry);
				s.addAnotherPath(missingZipEntry.toString());
				syntheticRows.add(s);
			}
			final long t0 = System.nanoTime();
			final ArenaCandidatePool fastPool = ArenaCandidatePool.build(syntheticRows, 7, null, null, false);
			final long buildMs = (System.nanoTime() - t0) / 1_000_000L;
			assertEq(2049, fastPool.size(), "requireReadable=false keeps all deduplicated 7K rows without disk stat");
			assertTrue(buildMs < 500L, "Pure in-memory build of 2049 archive entries stays fast (" + buildMs + "ms)");
			// Multi-path fallback still finds the readable second path on verify!
			assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(fastPool.findBySha256(realZipSha)),
					"verifyCandidateReadableAndUnchanged resolves readable fallback in getAllPaths()");

			// 2) Fast browse container cache admits existing archive container & rejects missing container without openStream
			final java.util.Map<Path, Boolean> containerCache = new java.util.HashMap<>();
			final ArenaModels.ArenaCandidate presentCand = new ArenaModels.ArenaCandidate(
					new ArenaChartIdentity(realZipSha, ""), "Present", "", "Art", 7, 12, 1800, 150, 150, "Lv.12", 0, realZipEntry, multiPathSong);
			final ArenaModels.ArenaCandidate absentCand = new ArenaModels.ArenaCandidate(
					new ArenaChartIdentity(SHA_2, ""), "Absent", "", "Art", 7, 10, 1200, 150, 150, "Lv.10", 1, missingZipEntry, null);
			assertTrue(ArenaCandidatePool.isFastBrowseCandidateReadable(presentCand, containerCache),
					"Fast browse accepts existing archive container");
			assertTrue(!ArenaCandidatePool.isFastBrowseCandidateReadable(absentCand, containerCache),
					"Fast browse hides missing archive container");
			assertEq(Boolean.TRUE, containerCache.get(realZip), "Archive container check cached");

			// 3) LocalBotArenaTransport lazy bot pick skips missing local files and chooses readable chart
			final ArenaSession botSession = new ArenaSession();
			final ArenaCandidatePool mixedPool = ArenaCandidatePool.fromCandidates(List.of(absentCand, presentCand));
			final LocalBotArenaTransport botTr = new LocalBotArenaTransport(botSession, "YOU", 42L);
			botTr.createRoom("LAZY BOT", ArenaMode.SCORE_4P, "ALL", mixedPool).join();
			botTr.setReady(true).join();
			botTr.submitBlindPick(presentCand).join();
			assertEq(ArenaPhase.WAIT, botSession.getPhase(), "Bots finished lazy picking -> WAIT");
			for (ArenaModels.ArenaStageTrack tr : botSession.snapshot().revealedTracks()) {
				assertEq(realZipSha, tr.candidate().identity().sha256(),
						"Every bot skipped unreadable missingZipEntry and picked readable chart");
			}

			// 4) Real startQuickLocalMatch() with gated slow DB: MUST return immediately with LOADING UI,
			//    NEVER query DB on caller thread, and cancel cleanly if user backs out before DB returns!
			final Thread callerThread = Thread.currentThread();
			final AtomicBoolean dbQueriedOnCaller = new AtomicBoolean(false);
			final AtomicInteger dbQueries = new AtomicInteger(0);
			final java.util.concurrent.CountDownLatch dbStarted = new java.util.concurrent.CountDownLatch(1);
			final java.util.concurrent.CountDownLatch releaseDb = new java.util.concurrent.CountDownLatch(1);

			final SongDatabaseAccessor slowDb = new SongDatabaseAccessor() {
				@Override public SongData[] getSongDatas(String key, String value) {
					if (Thread.currentThread() == callerThread) dbQueriedOnCaller.set(true);
					dbQueries.incrementAndGet();
					dbStarted.countDown();
					try { releaseDb.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
					return new SongData[]{multiPathSong};
				}
				@Override public SongData[] getSongDatas(String[] hashes) { return SongData.EMPTY; }
				@Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) { return SongData.EMPTY; }
				@Override public SongData[] getSongDatasByText(String text) { return SongData.EMPTY; }
				@Override public bms.player.beatoraja.song.FolderData[] getFolderDatas(String key, String value) { return new bms.player.beatoraja.song.FolderData[0]; }
				@Override public void setSongDatas(SongData[] songs) {}
				@Override public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, bms.player.beatoraja.song.SongInformationAccessor info) {}
			};

			final ModRuntime runtime = new ModRuntime();
			final ModMenuRegistry registry = new ModMenuRegistry();
			final AtomicReference<MainStateType> stateRef = new AtomicReference<>(MainStateType.MUSICSELECT);
			final AtomicReference<Bar[]> activeBars = new AtomicReference<>();
			final AtomicReference<String> activeTitle = new AtomicReference<>("");
			final AtomicBoolean barSessionActive = new AtomicBoolean(false);

			final ModHostContext asyncHost = new ModHostContext() {
				@Override public MainState getCurrentState() { return null; }
				@Override public MainStateType getCurrentStateType() { return stateRef.get(); }
				@Override public SongDatabaseAccessor getSongDatabase() { return slowDb; }
				@Override public TableData[] getLoadedTables() { return new TableData[0]; }
				@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
				@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
				@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
				@Override public ModSingleSongIrGate getSingleSongIrGate() { return runtime.getSingleSongIrGate(); }
				@Override public ModMenuRegistry getModMenuRegistry() { return registry; }
				@Override public void showMessage(String message, Color color, int timeMs) {}
				@Override public void closeInGameMenu() {}
				@Override public void requestStateChange(MainStateType target) { stateRef.set(target); }
				@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean viaDecide) { return true; }
				@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
				@Override public void clearPlayIsolationPolicy(String modId) { runtime.clearPlayIsolationPolicy(modId); }
				@Override public boolean enterSelectBarSession(String modId, String title, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) {
					barSessionActive.set(true); activeTitle.set(title); activeBars.set(bars); return true;
				}
				@Override public boolean updateSelectBars(String modId, String title, Bar[] bars, int selectedIndex) {
					if (!barSessionActive.get()) return false;
					activeTitle.set(title); activeBars.set(bars); return true;
				}
				@Override public boolean exitSelectBarSession(String modId) {
					barSessionActive.set(false); activeBars.set(null); return true;
				}
				@Override public boolean isSelectBarSessionActive(String modId) { return barSessionActive.get(); }
				@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
				@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
				@Override public void postToRenderThread(String modId, Runnable task) { runtime.postToRenderThread(modId, task); }
			};

			final ArenaMod mod = new ArenaMod();
			runtime.attachHost(asyncHost);
			runtime.registerMod(mod, null);
			assertTrue(runtime.enableMod(ArenaMod.MOD_ID), "Enable ArenaMod");

			// Start Local while DB is gated: returns immediately with cancellable LOADING bar!
			final long callStart = System.nanoTime();
			assertTrue(mod.startQuickLocalMatch(), "startQuickLocalMatch returns immediately");
			final long callMs = (System.nanoTime() - callStart) / 1_000_000L;
			assertTrue(callMs < 200L, "startQuickLocalMatch did not block caller thread (" + callMs + "ms)");
			assertTrue(!dbQueriedOnCaller.get(), "DB query NEVER runs on caller/render thread");
			assertTrue(mod.isLoadingPool(), "Mod is in cancellable loadingPool state");
			assertEq("ARENA / LOADING", activeTitle.get(), "Immediate LOADING UI displayed before DB finishes");
			assertTrue(dbStarted.await(3, TimeUnit.SECONDS), "Background worker started DB query");

			// Cancel mid-load via onBack() -> release DB -> stale completion MUST be dropped!
			assertTrue(mod.onBack(), "Cancel mid-load via onBack()");
			assertTrue(!mod.isLoadingPool() && !mod.getSession().isActive(), "Session cleanly cancelled mid-load");
			releaseDb.countDown();
			Thread.sleep(80L);
			runtime.drainRenderQueue();
			assertTrue(!mod.getSession().isActive() && !barSessionActive.get(),
					"Late DB worker result after cancel MUST NOT resurrect Lobby");

			// Now re-open with DB unblocked -> enters LOBBY cleanly on background completion!
			assertTrue(mod.startQuickLocalMatch(), "Re-open Local Arena cleanly");
			for (int i = 0; i < 100 && mod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
				runtime.drainRenderQueue();
				if (mod.getSession().getPhase() == ArenaPhase.LOBBY) break;
				Thread.sleep(15L);
			}
			runtime.drainRenderQueue();
			assertEq(ArenaPhase.LOBBY, mod.getSession().getPhase(), "Async Local Arena entered LOBBY");
			assertEq(1, mod.getSession().getCandidatePool().size(), "Lobby pool populated from background DB query");

			// Cache invalidation via SPI 1.1 onSongDatabaseUpdated()
			final int queriesBeforeCache = dbQueries.get();
			mod.leaveArenaCleanly();
			assertTrue(mod.startQuickLocalMatch(), "Warm cached re-open");
			for (int i = 0; i < 100 && mod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
				runtime.drainRenderQueue();
				if (mod.getSession().getPhase() == ArenaPhase.LOBBY) break;
				Thread.sleep(15L);
			}
			runtime.drainRenderQueue();
			assertEq(queriesBeforeCache, dbQueries.get(), "Warm cache avoids re-querying DB until invalidated");
			mod.onSongDatabaseUpdated();
			mod.leaveArenaCleanly();
			assertTrue(mod.startQuickLocalMatch(), "Post-DB-update re-open re-queries DB");
			for (int i = 0; i < 100 && mod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
				runtime.drainRenderQueue();
				if (mod.getSession().getPhase() == ArenaPhase.LOBBY) break;
				Thread.sleep(15L);
			}
			runtime.drainRenderQueue();
			assertTrue(dbQueries.get() > queriesBeforeCache, "onSongDatabaseUpdated invalidated local pool cache");

			// 5) #delivery #1865: Mid-query invalidation (onSongDatabaseUpdated & onTablesReloaded) MUST NOT
			//    let the stale in-flight 1-row result backfill cachedLocalPool; next open must re-query and see 2 rows!
			final SongData secondSong = makeSong("SecondChart", SHA_3, "", 7, 11, 1400, realZipEntry);
			for (boolean useTableReload : new boolean[]{false, true}) {
				final AtomicInteger midCount = new AtomicInteger(0);
				final java.util.concurrent.CountDownLatch midEntered = new java.util.concurrent.CountDownLatch(1);
				final java.util.concurrent.CountDownLatch midRelease = new java.util.concurrent.CountDownLatch(1);
				final SongDatabaseAccessor midDb = new SongDatabaseAccessor() {
					@Override public SongData[] getSongDatas(String key, String value) {
						final int call = midCount.incrementAndGet();
						if (call == 1) {
							midEntered.countDown();
							try { midRelease.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
							return new SongData[]{multiPathSong};
						}
						return new SongData[]{multiPathSong, secondSong};
					}
					@Override public SongData[] getSongDatas(String[] hashes) { return SongData.EMPTY; }
					@Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) { return SongData.EMPTY; }
					@Override public SongData[] getSongDatasByText(String text) { return SongData.EMPTY; }
					@Override public bms.player.beatoraja.song.FolderData[] getFolderDatas(String key, String value) { return new bms.player.beatoraja.song.FolderData[0]; }
					@Override public void setSongDatas(SongData[] songs) {}
					@Override public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, bms.player.beatoraja.song.SongInformationAccessor info) {}
				};
				final ModRuntime midRt = new ModRuntime();
				final ModMenuRegistry midReg = new ModMenuRegistry();
				final AtomicBoolean midBarActive = new AtomicBoolean(false);
				final ModHostContext midHost = new ModHostContext() {
					@Override public MainState getCurrentState() { return null; }
					@Override public MainStateType getCurrentStateType() { return MainStateType.MUSICSELECT; }
					@Override public SongDatabaseAccessor getSongDatabase() { return midDb; }
					@Override public TableData[] getLoadedTables() { return new TableData[0]; }
					@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
					@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
					@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
					@Override public ModSingleSongIrGate getSingleSongIrGate() { return midRt.getSingleSongIrGate(); }
					@Override public ModMenuRegistry getModMenuRegistry() { return midReg; }
					@Override public void showMessage(String message, Color color, int timeMs) {}
					@Override public void closeInGameMenu() {}
					@Override public void requestStateChange(MainStateType target) {}
					@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean viaDecide) { return true; }
					@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { midRt.setActivePlayIsolationPolicy(policy); }
					@Override public void clearPlayIsolationPolicy(String modId) { midRt.clearPlayIsolationPolicy(modId); }
					@Override public boolean enterSelectBarSession(String modId, String title, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) { midBarActive.set(true); return true; }
					@Override public boolean updateSelectBars(String modId, String title, Bar[] bars, int selectedIndex) { return midBarActive.get(); }
					@Override public boolean exitSelectBarSession(String modId) { midBarActive.set(false); return true; }
					@Override public boolean isSelectBarSessionActive(String modId) { return midBarActive.get(); }
					@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { midRt.addLifecycleListener(modId, listener); }
					@Override public void removeLifecycleListener(String modId) { midRt.removeLifecycleListener(modId); }
					@Override public void postToRenderThread(String modId, Runnable task) { midRt.postToRenderThread(modId, task); }
				};
				final ArenaMod midMod = new ArenaMod();
				midRt.attachHost(midHost);
				midRt.registerMod(midMod, null);
				assertTrue(midRt.enableMod(ArenaMod.MOD_ID), "Enable midMod");
				assertTrue(midMod.startQuickLocalMatch(), "Start mid-query invalidation case");
				assertTrue(midEntered.await(3, TimeUnit.SECONDS), "First DB query entered");
				if (useTableReload) {
					midMod.onTablesReloaded(new TableData[0]);
				} else {
					midMod.onSongDatabaseUpdated();
				}
				midRelease.countDown();
				for (int i = 0; i < 100 && midMod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
					midRt.drainRenderQueue();
					if (midMod.getSession().getPhase() == ArenaPhase.LOBBY) break;
					Thread.sleep(15L);
				}
				midRt.drainRenderQueue();
				assertEq(1, midMod.getSession().getCandidatePool().size(), "In-flight first open completes cleanly with 1 row");
				midMod.leaveArenaCleanly();

				// Second open MUST re-query DB (count == 2) and see 2 rows because stale result was NOT cached (#1865)!
				assertTrue(midMod.startQuickLocalMatch(), "Second open after mid-query invalidation");
				for (int i = 0; i < 100 && midMod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
					midRt.drainRenderQueue();
					if (midMod.getSession().getPhase() == ArenaPhase.LOBBY) break;
					Thread.sleep(15L);
				}
				midRt.drainRenderQueue();
				assertEq(2, midCount.get(), "Mid-query " + (useTableReload ? "onTablesReloaded" : "onSongDatabaseUpdated")
						+ " prevented stale cache backfill (2 DB queries) (#1865)");
				assertEq(2, midMod.getSession().getCandidatePool().size(), "Second open observes fresh 2-row DB (#1865)");
				midRt.disableMod(ArenaMod.MOD_ID);
				midRt.close();
			}

			// 6) #delivery #1871/#1872/#1875: Multi-path getAllPaths(), duplicate-SHA SQLite rows,
			//    and first-file-tampered + second-file-intact MUST all aggregate paths with zero IO during
			//    build(..., false), pass verify/browse, deliver an INDEPENDENT playable SongData copy with
			//    getPath()==fixture.bme at BOTH DECIDE and PLAY, and NEVER mutate the original DB SongData!
			assertEq("1.0.1", ArenaMod.MOD_VERSION, "ArenaMod.MOD_VERSION bumped to 1.0.1 (#1875)");
			final Path fixtureBme = tmpDir.resolve("fixture.bme");
			final Path staleBme = tmpDir.resolve("stale.bme");
			final Path tamperedBme = tmpDir.resolve("tampered.bme");
			Files.writeString(fixtureBme, "#TITLE Fixture\n#BPM 150\n#00111:01\n", StandardCharsets.UTF_8);
			Files.writeString(tamperedBme, "#TITLE Tampered\n#BPM 999\n", StandardCharsets.UTF_8);
			final String fixtureSha = ArenaCandidatePool.hashFile(fixtureBme, "SHA-256");

			// Case A: Single SongData with merged getAllPaths() = [stale, fixture]
			final SongData mergedSingleRow = makeSong("MergedPaths", fixtureSha, "", 7, 12, 1600, staleBme);
			mergedSingleRow.addAnotherPath(fixtureBme.toString());
			// Case B: Two separate SQLite rows with same SHA (row1=stale deleted, row2=fixture valid)
			final SongData dupRow1Stale = makeSong("DupRows", fixtureSha, "", 7, 12, 1600, staleBme);
			final SongData dupRow2Valid = makeSong("DupRows", fixtureSha, "", 7, 12, 1600, fixtureBme);
			// Case C: Two separate SQLite rows with same SHA (row1=tampered exists w/ wrong SHA, row2=fixture valid)
			final SongData tamperedRow1 = makeSong("TamperedFirst", fixtureSha, "", 7, 12, 1600, tamperedBme);
			final SongData validRow2 = makeSong("TamperedFirst", fixtureSha, "", 7, 12, 1600, fixtureBme);

			final List<List<SongData>> threeCases = List.of(
					List.of(mergedSingleRow),
					List.of(dupRow1Stale, dupRow2Valid),
					List.of(tamperedRow1, validRow2));
			final String[] caseNames = {"merged-getAllPaths", "duplicate-rows-stale-first", "duplicate-rows-tampered-first"};

			for (int ci = 0; ci < threeCases.size(); ci++) {
				final List<SongData> rows = threeCases.get(ci);
				final SongData originalFirstRow = rows.get(0);
				final String originalFirstPath = originalFirstRow.getPath();
				final ArenaCandidatePool p = ArenaCandidatePool.build(rows, 7, null, null, false);
				assertEq(1, p.size(), caseNames[ci] + ": deduplicated to 1 candidate");
				final ArenaModels.ArenaCandidate cand = p.findBySha256(fixtureSha);
				assertTrue(cand != null, caseNames[ci] + ": candidate present");
				assertTrue(ArenaCandidatePool.isFastBrowseCandidateReadable(cand, new java.util.HashMap<>()),
						caseNames[ci] + ": fast browse accepts aggregated readable fallback");
				assertTrue(ArenaCandidatePool.verifyCandidateReadableAndUnchanged(cand),
						caseNames[ci] + ": verifyCandidateReadableAndUnchanged finds valid SHA fallback");
				assertEq(fixtureBme, ArenaCandidatePool.resolveVerifiedPlayablePath(cand),
						caseNames[ci] + ": resolves fixture.bme");
				assertEq(originalFirstPath, originalFirstRow.getPath(),
						caseNames[ci] + ": original DB SongData path untouched after verify");

				// Verify BOTH DECIDE (showDecide=true) and PLAY (showDecide=false) receive independent playable SongData!
				final AtomicReference<SongData> decideSong = new AtomicReference<>();
				final AtomicReference<SongData> playSong = new AtomicReference<>();
				final ModRuntime caseRt = new ModRuntime();
				final ModMenuRegistry caseReg = new ModMenuRegistry();
				final ModHostContext caseHost = new ModHostContext() {
					@Override public MainState getCurrentState() { return null; }
					@Override public MainStateType getCurrentStateType() { return MainStateType.MUSICSELECT; }
					@Override public SongDatabaseAccessor getSongDatabase() { return null; }
					@Override public TableData[] getLoadedTables() { return new TableData[0]; }
					@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
					@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
					@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
					@Override public ModSingleSongIrGate getSingleSongIrGate() { return caseRt.getSingleSongIrGate(); }
					@Override public ModMenuRegistry getModMenuRegistry() { return caseReg; }
					@Override public void showMessage(String message, Color color, int timeMs) {}
					@Override public void closeInGameMenu() {}
					@Override public void requestStateChange(MainStateType target) {}
					@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) {
						if (showDecide) decideSong.set(song);
						else playSong.set(song);
						return true;
					}
					@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) {}
					@Override public void clearPlayIsolationPolicy(String modId) {}
					@Override public boolean enterSelectBarSession(String modId, String title, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) { return true; }
					@Override public boolean updateSelectBars(String modId, String title, Bar[] bars, int selectedIndex) { return true; }
					@Override public boolean exitSelectBarSession(String modId) { return true; }
					@Override public boolean isSelectBarSessionActive(String modId) { return false; }
					@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { caseRt.addLifecycleListener(modId, listener); }
					@Override public void removeLifecycleListener(String modId) { caseRt.removeLifecycleListener(modId); }
					@Override public void postToRenderThread(String modId, Runnable task) { task.run(); }
				};
				final ArenaMod caseMod = new ArenaMod();
				caseRt.attachHost(caseHost);
				caseRt.registerMod(caseMod, null);
				assertTrue(caseRt.enableMod(ArenaMod.MOD_ID), caseNames[ci] + ": enable ArenaMod");
				final LocalBotArenaTransport caseTr = new LocalBotArenaTransport(caseMod.getSession(), "YOU", 7L);
				caseTr.createRoom("MULTI", ArenaMode.SCORE_4P, "ALL", p).join();
				caseTr.setReady(true).join();
				// Submit RAW un-resolved candidate from pool to prove WAIT (DECIDE) & PLAY both resolve independently too!
				caseMod.getSession().selectLocalCandidate(cand);
				caseMod.getSession().lockLocalPick(caseMod.getSession().getMatchId());
				for (int s = 1; s < 4; s++) {
					caseMod.getSession().submitSeatPick(caseMod.getSession().getMatchId(), s, cand);
				}
				assertEq(ArenaPhase.WAIT, caseMod.getSession().getPhase(), caseNames[ci] + ": entered WAIT");
				assertTrue(decideSong.get() != null, caseNames[ci] + ": DECIDE launched");
				assertEq(fixtureBme.toString(), decideSong.get().getPath(),
						caseNames[ci] + ": DECIDE received verified fixture.bme path");
				assertTrue(decideSong.get() != originalFirstRow,
						caseNames[ci] + ": DECIDE received independent SongData copy");
				assertEq(originalFirstPath, originalFirstRow.getPath(),
						caseNames[ci] + ": original DB SongData unmutated after DECIDE");

				caseTr.setReady(true).join();
				assertEq(ArenaPhase.PLAY, caseMod.getSession().getPhase(), caseNames[ci] + ": entered PLAY");
				assertTrue(playSong.get() != null, caseNames[ci] + ": PLAY launched");
				assertEq(fixtureBme.toString(), playSong.get().getPath(),
						caseNames[ci] + ": PLAY received verified fixture.bme path");
				assertTrue(playSong.get() != originalFirstRow,
						caseNames[ci] + ": PLAY received independent SongData copy");
				assertEq(originalFirstPath, originalFirstRow.getPath(),
						caseNames[ci] + ": original DB SongData unmutated after PLAY");
				caseRt.disableMod(ArenaMod.MOD_ID);
				caseRt.close();
			}

			// Negative control: when ONLY tamperedBme exists (no valid fallback), verify fails cleanly!
			final ArenaCandidatePool tamperedOnlyPool = ArenaCandidatePool.build(List.of(tamperedRow1), 7, null, null, false);
			assertTrue(!ArenaCandidatePool.verifyCandidateReadableAndUnchanged(tamperedOnlyPool.findBySha256(fixtureSha)),
					"Tampered-only candidate without valid fallback still fails verification");
			Files.deleteIfExists(fixtureBme);
			Files.deleteIfExists(tamperedBme);

			runtime.disableMod(ArenaMod.MOD_ID);
			runtime.close();
		} finally {
			Files.deleteIfExists(realZip);
			Files.deleteIfExists(tmpDir);
		}
	}

	/**
	 * #general #1422 / #delivery #1847/#1855/#1858:
	 * Verifies:
	 * 1) Local Arena manual ESC abort ({@code PlayOutcome.ABORTED}) exits directly back to Music Select,
	 *    while natural gauge failure ({@code PlayOutcome.FAILED}) settles normally.
	 * 2) Online Arena Stage 1 normal finish -> Stage 2 manual ESC abort ({@code ABORTED}, both with ScoreData
	 *    and with null ScoreData from PRELOAD/READY) submits stage forfeit (0 EX, DEAD), keeps the player
	 *    seated waiting for others with Stage 1 points intact, and NEVER leaves the room.
	 * 3) Held-ESC bleed-through within 400ms is ignored; 1st fresh ESC arms leave confirmation; 2nd fresh ESC
	 *    sends POST /leave ONCE and zeros the quitter's entire match (Stage 1 + Stage 2 = 0 pts / 0 EX)
	 *    while preserving other seats' locked historical points.
	 * 4) Remote Rice IR {@code abandonedMatch: true} zeroes abandoned seat in standings & rejects late progress.
	 */
	private static void testLocalAbortVsOnlineStageDeathWaitingAndMatchForfeit() throws Exception {
		final AtomicLong fakeClockMs = new AtomicLong(10_000L);
		final ModRuntime runtime = new ModRuntime();
		final ModMenuRegistry registry = new ModMenuRegistry();
		final AtomicReference<MainStateType> stateRef = new AtomicReference<>(MainStateType.MUSICSELECT);
		final AtomicReference<Bar[]> activeBars = new AtomicReference<>();
		final AtomicReference<String> activeTitle = new AtomicReference<>("");
		final AtomicBoolean barSessionActive = new AtomicBoolean(false);
		final List<String> messages = new CopyOnWriteArrayList<>();

		final ModHostContext host = new ModHostContext() {
			@Override public MainState getCurrentState() { return null; }
			@Override public MainStateType getCurrentStateType() { return stateRef.get(); }
			@Override public SongDatabaseAccessor getSongDatabase() { return null; }
			@Override public TableData[] getLoadedTables() { return new TableData[0]; }
			@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
			@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
			@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
			@Override public ModSingleSongIrGate getSingleSongIrGate() { return runtime.getSingleSongIrGate(); }
			@Override public ModMenuRegistry getModMenuRegistry() { return registry; }
			@Override public void showMessage(String message, Color color, int timeMs) { messages.add(message); }
			@Override public void closeInGameMenu() {}
			@Override public void requestStateChange(MainStateType target) { stateRef.set(target); }
			@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean viaDecide) {
				stateRef.set(viaDecide ? MainStateType.DECIDE : MainStateType.PLAY);
				return true;
			}
			@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
			@Override public void clearPlayIsolationPolicy(String modId) { runtime.clearPlayIsolationPolicy(modId); }
			@Override public boolean enterSelectBarSession(String modId, String title, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) {
				barSessionActive.set(true); activeTitle.set(title); activeBars.set(bars); return true;
			}
			@Override public boolean updateSelectBars(String modId, String title, Bar[] bars, int selectedIndex) {
				if (!barSessionActive.get()) return false;
				activeTitle.set(title); activeBars.set(bars); return true;
			}
			@Override public boolean exitSelectBarSession(String modId) {
				barSessionActive.set(false); activeBars.set(null); return true;
			}
			@Override public boolean isSelectBarSessionActive(String modId) { return barSessionActive.get(); }
			@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
			@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
			@Override public void postToRenderThread(String modId, Runnable task) { task.run(); }
		};

		// 1) Local Arena: PlayOutcome.ABORTED exits match immediately; PlayOutcome.FAILED settles normally
		final ArenaMod localMod = new ArenaMod(fakeClockMs::get);
		localMod.onLoad(host);
		localMod.onEnable(host);
		final List<ArenaModels.ArenaCandidate> cands = sampleCandidatesWithSongData();
		final List<ArenaModels.ArenaStageTrack> tracks = List.of(
				new ArenaModels.ArenaStageTrack(1, 0, cands.get(0)),
				new ArenaModels.ArenaStageTrack(2, 1, cands.get(1)));
		localMod.getSession().resetForTrace(ArenaPhase.PLAY, 1L, 1, 1, sampleSeats(), tracks, List.of(), ArenaCandidatePool.fromCandidates(cands));
		final ModPlayIsolationPolicy localPol = ModPlayIsolationPolicy.isolated(ArenaMod.MOD_ID, "m1_s1_a1", cands.get(0).identity().canonicalKey(), true, true, true);
		final ScoreData dummyScore = new ScoreData();
		assertTrue(localMod.onPlayCompleted(null, new ModLifecycleListener.PlayCompletionEvent(
				localPol, ModLifecycleListener.PlayOutcome.ABORTED, dummyScore, 400, 10, 2000, "DEAD", false, false)),
				"Local Arena handles PlayOutcome.ABORTED");
		assertTrue(!localMod.getSession().isActive(), "Local Arena ABORTED immediately exits match (no Result -> Stage 2)");
		assertEq(MainStateType.MUSICSELECT, stateRef.get(), "Local Arena ABORTED returns to MUSICSELECT");

		// Natural gauge death (FAILED) in Local Arena still settles normally into RESULT
		localMod.getSession().resetForTrace(ArenaPhase.PLAY, 2L, 1, 1, sampleSeats(), tracks, List.of(), ArenaCandidatePool.fromCandidates(cands));
		assertTrue(localMod.onPlayCompleted(null, new ModLifecycleListener.PlayCompletionEvent(
				localPol, ModLifecycleListener.PlayOutcome.FAILED, dummyScore, 1200, 35, 2000, "DEAD", false, false)),
				"Local Arena handles natural PlayOutcome.FAILED");
		assertEq(ArenaPhase.RESULT, localMod.getSession().getPhase(), "Natural gauge death in Local Arena settles into RESULT");
		assertEq(MainStateType.RESULT, stateRef.get(), "Natural gauge death enters RESULT");
		localMod.onUnload();

		// 2) Online Arena: Stage 1 earned 2 pts -> Stage 2 ESC ABORT (score != null AND score == null)
		final AtomicInteger finishCalls = new AtomicInteger(0);
		final AtomicReference<String> lastFinishBody = new AtomicReference<>("");
		final AtomicInteger leaveCalls = new AtomicInteger(0);
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/arena/rooms/wait01/join", ex -> {
			final byte[] b = ("{\"selfHandle\":\"p1\",\"state\":" + mockTwoPlayerOnlineJson("wait01", 1, "LOBBY", false) + "}").getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, b.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(b); }
		});
		server.createContext("/api/arena/rooms/wait01/library", ex -> {
			final byte[] b = "{\"code\":\"wait01\",\"roomRevision\":2,\"commonChartState\":\"READY\",\"commonHashes\":[]}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, b.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(b); }
		});
		server.createContext("/api/arena/rooms/wait01/stage-finish", ex -> {
			finishCalls.incrementAndGet();
			lastFinishBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			// Server keeps phase PLAYING while p2 is still playing
			final byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, b.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(b); }
		});
		server.createContext("/api/arena/rooms/wait01/leave", ex -> {
			leaveCalls.incrementAndGet();
			final byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, b.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(b); }
		});
		server.start();
		try {
			final String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			stateRef.set(MainStateType.MUSICSELECT);
			final ArenaMod onlineMod = new ArenaMod(fakeClockMs::get);
			onlineMod.onLoad(host);
			onlineMod.onEnable(host);
			onlineMod.configureOnlineEndpoint(baseUrl, "tok", "p1");
			assertTrue(onlineMod.openHub(), "Open Hub on MUSICSELECT");
			onlineMod.onConfirm(ModSelectBarHandler.ModActionBar.action("join_online", "Join", "wait01"));
			for (int i = 0; i < 100 && onlineMod.getSession().getPhase() != ArenaPhase.LOBBY; i++) {
				Thread.sleep(15L);
			}
			assertEq(ArenaPhase.LOBBY, onlineMod.getSession().getPhase(), "Joined online room wait01");

			// Seed Stage 1 settled (p1=2 pts 1800 EX, p2=1 pt 1600 EX) and move to Stage 2 PLAYING
			final ArenaMatchRules.StageSettlement stage1 = ArenaMatchRules.settleStage(1, 1000, List.of(
					new ArenaMatchRules.SeatStageInput(0, 1800, 5, 1000, false, false),
					new ArenaMatchRules.SeatStageInput(1, 1600, 12, 1000, false, false)));
			final List<ArenaModels.ArenaSeat> stage2Seats = List.of(
					new ArenaModels.ArenaSeat(0, "p1", "P1", true, false, 1.0, true, true, ArenaSeatPlayState.PLAYING, 2, 1800, 5, ArenaModels.ArenaLiveTelemetry.EMPTY),
					new ArenaModels.ArenaSeat(1, "p2", "P2", false, false, 1.0, true, true, ArenaSeatPlayState.PLAYING, 1, 1600, 12, ArenaModels.ArenaLiveTelemetry.EMPTY));
			onlineMod.getSession().applyRemoteRoomState(
					10L, "wait01", "Wait01", ArenaMode.SCORE_4P, "ALL", ArenaPhase.PLAY, 1L, "m1", "m1s2", 2, 4,
					stage2Seats, tracks, List.of(stage1), 0L, 0L, List.of(), 0, false);

			// 2a) Online Stage 2 manual ESC abort with null ScoreData (PRELOAD/READY abort):
			//     MUST stay seated, enter ARENA / STAGE 2 WAITING bars (NOT raw MusicSelect), submit 0 EX forfeit, keep Stage 1 pts!
			fakeClockMs.set(20_000L);
			final ModPlayIsolationPolicy onlinePol = ModPlayIsolationPolicy.isolated(ArenaMod.MOD_ID, "m1_s2_a1", cands.get(1).identity().canonicalKey(), true, true, true);
			assertTrue(onlineMod.onPlayCompleted(null, new ModLifecycleListener.PlayCompletionEvent(
					onlinePol, ModLifecycleListener.PlayOutcome.ABORTED, null, 500, 2, 1000, "NORMAL", true, false)),
					"Online Arena handles PRELOAD/READY ABORTED (null score)");
			for (int i = 0; i < 60 && finishCalls.get() < 1; i++) Thread.sleep(15L);
			assertEq(1, finishCalls.get(), "Online ESC abort submits /stage-finish once");
			assertTrue(lastFinishBody.get().contains("\"forfeited\":true") && lastFinishBody.get().contains("\"exScore\":0") && lastFinishBody.get().contains("\"alive\":false"),
					"Online ESC abort submits forfeited=true, exScore=0, alive=false: " + lastFinishBody.get());
			assertEq(0, leaveCalls.get(), "Online ESC abort MUST NOT send /leave");
			assertTrue(onlineMod.getSession().isActive() && onlineMod.getSession().getPhase() == ArenaPhase.PLAY,
					"Player stays in Online room waiting for p2 to finish Stage 2");
			assertEq(ArenaSeatPlayState.FORFEITED, onlineMod.getSession().snapshot().findSeat(0).playState(),
					"Local seat marked DEAD/FORFEITED for Stage 2 only");
			assertEq(2, onlineMod.getSession().snapshot().findSeat(0).totalPoints(),
					"Stage 1 earned points (2 pts) stay intact while waiting on Stage 2");
			assertTrue(barSessionActive.get() && activeTitle.get().contains("WAITING"),
					"Null-score online abort enters dedicated Arena Waiting Select session (not stranded in raw MusicSelect)");

			// 2b) Held-ESC bleed-through within < 400ms MUST be ignored completely!
			fakeClockMs.set(20_250L);
			assertTrue(onlineMod.onResultInput(null, false, true), "Bleed-through ESC consumed");
			assertTrue(!onlineMod.isLeaveConfirmArmed(), "Bleed-through ESC within 400ms does NOT arm leave");
			assertEq(0, leaveCalls.get(), "Bleed-through ESC NEVER leaves room");
			assertTrue(onlineMod.getSession().isActive(), "Still in room after bleed-through");

			// 2c) 1st fresh ESC after 400ms arms 2-step confirmation without leaving yet
			fakeClockMs.set(20_600L);
			assertTrue(onlineMod.onResultInput(null, false, true), "1st fresh ESC consumed");
			assertTrue(onlineMod.isLeaveConfirmArmed(), "1st fresh ESC arms 2-step leave confirmation");
			assertEq(0, leaveCalls.get(), "1st fresh ESC does NOT leave room yet");
			assertTrue(onlineMod.getSession().isActive(), "Still seated awaiting confirmation");

			// 2d) 2nd fresh ESC within 4s confirms voluntary leave -> full-match forfeit (0 pts / 0 EX all stages) + POST /leave ONCE!
			fakeClockMs.set(21_200L);
			assertTrue(onlineMod.onResultInput(null, false, true), "2nd fresh ESC confirms voluntary match leave");
			for (int i = 0; i < 60 && leaveCalls.get() < 1; i++) Thread.sleep(15L);
			assertEq(1, leaveCalls.get(), "Confirmed leave sends POST /leave once");
			assertTrue(!onlineMod.getSession().isActive(), "Session exited cleanly after confirmed leave");
			assertEq(MainStateType.MUSICSELECT, stateRef.get(), "Returned to MUSICSELECT after confirmed leave");
			onlineMod.onUnload();

			// 3) Match-wide abandonedMatch zeroing & zero-resurrection (aligned with D9 04fbd46)
			final ArenaSession forfeitSession = new ArenaSession();
			forfeitSession.applyRemoteRoomState(
					1L, "abn01", "Abn01", ArenaMode.SCORE_4P, "ALL", ArenaPhase.PLAY, 1L, "mA", "mAs2", 2, 4,
					stage2Seats, tracks, List.of(stage1), 0L, 0L, List.of(), 0, false);
			assertTrue(forfeitSession.markSeatAbandonedMatch(1L, 0), "Mark seat 0 abandonedMatch");
			final ArenaModels.ArenaSessionSnapshot abnSnap = forfeitSession.snapshot();
			assertTrue(abnSnap.findSeat(0).abandonedMatch(), "Seat 0 flagged abandonedMatch");
			assertEq(0, abnSnap.findSeat(0).totalPoints(), "Abandoned seat totalPoints zeroed to 0");
			assertEq(0, abnSnap.findSeat(0).totalEx(), "Abandoned seat totalEx zeroed to 0");
			assertEq(0, abnSnap.stageResults().get(0).bySeat().get(0).points(), "Abandoned seat Stage 1 points zeroed");
			assertEq(0, abnSnap.stageResults().get(0).bySeat().get(0).exScore(), "Abandoned seat Stage 1 EX zeroed");
			// Other player's Stage 1 earned points & EX MUST remain untouched!
			assertEq(1, abnSnap.findSeat(1).totalPoints(), "Other player's Stage 1 points preserved");
			assertEq(1600, abnSnap.findSeat(1).totalEx(), "Other player's Stage 1 EX preserved");
			assertEq(1, abnSnap.standings().get(0).seatIndex(), "Non-abandoned p2 ranks #1");
			assertEq(0, abnSnap.standings().get(1).seatIndex(), "Abandoned p1 ranks last");
			assertEq(0, abnSnap.standings().get(1).totalPoints(), "Abandoned p1 standing points == 0");

			// Late progress MUST NOT resurrect abandoned seat!
			final boolean resurrected = forfeitSession.updateSeatTelemetryByHandle("mA", "mAs2", 2, "p1",
					new ArenaModels.ArenaLiveTelemetry(1500, 800, 1000, 3, 200, "NORMAL", 80f, true, false, false, 99L),
					ArenaSeatPlayState.PLAYING);
			assertTrue(!resurrected, "Late progress NEVER resurrects abandonedMatch seat");
			assertEq(ArenaSeatPlayState.FORFEITED, forfeitSession.snapshot().findSeat(0).playState(),
					"Abandoned seat stays FORFEITED");

			// RiceIrArenaTransport parses wire abandonedMatch=true from server snapshot
			final ArenaSession wireSession = new ArenaSession();
			final RiceIrArenaTransport wireTr = new RiceIrArenaTransport(wireSession, baseUrl, "tok", "p2");
			wireTr.handleIncomingWsMessage("{\"type\":\"room\",\"state\":" + mockTwoPlayerOnlineJson("wait01", 20, "PLAYING", true) + "}");
			assertTrue(wireSession.snapshot().findSeat(0).abandonedMatch(), "RiceIrArenaTransport parses abandonedMatch=true");
			assertEq(0, wireSession.snapshot().findSeat(0).totalPoints(), "Wire abandonedMatch seat has 0 points");
			assertEq(ArenaSeatPlayState.FORFEITED, wireSession.snapshot().findSeat(0).playState(), "Wire abandonedMatch seat forced FORFEITED");
			wireTr.close();
		} finally {
			server.stop(0);
		}
	}

	private static String mockTwoPlayerOnlineJson(String code, int rev, String phase, boolean p1Abandoned) {
		return "{\"code\":\"" + code + "\",\"name\":\"WaitRoom\",\"mode\":\"4P_SCORE\",\"diffRange\":\"ALL\",\"phase\":\"" + phase
				+ "\",\"roomRevision\":" + rev + ",\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"m1s2\",\"stageIndex\":2,\"trackIndex\":2,\"totalTracks\":4,\"commonChartCount\":2,"
				+ "\"tracks\":[],\"players\":["
				+ "{\"handle\":\"p1\",\"displayName\":\"P1\",\"seatIndex\":0,\"isBot\":false,\"ready\":" + (!p1Abandoned) + ",\"loadState\":\"" + (p1Abandoned ? "FORFEITED" : "IDLE") + "\",\"abandonedMatch\":" + p1Abandoned + ",\"libraryCount\":2,\"pickLocked\":" + p1Abandoned + ",\"points\":" + (p1Abandoned ? 0 : 2) + ",\"totalEx\":" + (p1Abandoned ? 0 : 1800) + ",\"totalBp\":0,\"currentEx\":0,\"currentRate\":0,\"currentBp\":0,\"currentCombo\":0,\"judgedNotes\":0,\"totalNotes\":1000,\"gaugeType\":\"" + (p1Abandoned ? "DEAD" : "NORMAL") + "\",\"gaugePct\":" + (p1Abandoned ? 0 : 100) + ",\"alive\":" + (!p1Abandoned) + ",\"lastSeq\":0,\"lastSeenAt\":1700000000000},"
				+ "{\"handle\":\"p2\",\"displayName\":\"P2\",\"seatIndex\":1,\"isBot\":false,\"ready\":true,\"loadState\":\"PLAYING\",\"abandonedMatch\":false,\"libraryCount\":2,\"pickLocked\":true,\"points\":1,\"totalEx\":1600,\"totalBp\":12,\"currentEx\":800,\"currentRate\":40,\"currentBp\":4,\"currentCombo\":120,\"judgedNotes\":500,\"totalNotes\":1000,\"gaugeType\":\"NORMAL\",\"gaugePct\":88,\"alive\":true,\"lastSeq\":5,\"lastSeenAt\":1700000000000}"
				+ "],\"stageResults\":[],\"standings\":[],\"updatedAt\":1700000000000}";
	}

	private static String probeStateJson(int rev, String phase, String common, String load) {
		return "{\"type\":\"room\",\"state\":{\"code\":\"ROOM_A\",\"name\":\"Test\",\"roomRevision\":" + rev
				+ ",\"mode\":\"4P_SCORE\",\"matchSeq\":1,\"matchId\":\"m1\",\"stageId\":\"m1s1\",\"stageIndex\":1"
				+ ",\"phase\":\"" + phase + "\",\"commonChartState\":\"" + common + "\",\"commonChartCount\":" + ("READY".equals(common) ? 1 : 0)
				+ ",\"players\":[{\"handle\":\"p1\",\"displayName\":\"P1\",\"seatIndex\":0,\"loadState\":\"" + load + "\",\"currentEx\":600,\"lastSeq\":7}]}}";
	}

	private static String probeProgressJson(String stageId, int seq) {
		return "{\"type\":\"progress\",\"code\":\"ROOM_A\",\"stageIndex\":1,\"matchId\":\"m1\",\"stageId\":\"" + stageId
				+ "\",\"attemptId\":\"try1\",\"handle\":\"p1\",\"seq\":" + seq
				+ ",\"ex\":800,\"totalNotes\":1000,\"judgedNotes\":500,\"loadState\":\"PLAYING\"}";
	}

	private static String mockRoomStateJson(String code, int rev, int mSeq, String mId, String sId, int sIdx, String phase, String load) {
		return "{\"code\":\"" + code + "\",\"name\":\"Test\",\"mode\":\"4P_SCORE\",\"diffRange\":\"sl10\",\"phase\":\"" + phase
				+ "\",\"roomRevision\":" + rev + ",\"matchSeq\":" + mSeq + ",\"matchId\":\"" + mId + "\",\"stageId\":\"" + sId
				+ "\",\"stageIndex\":" + sIdx + ",\"trackIndex\":" + sIdx + ",\"totalTracks\":4,\"commonChartCount\":2,"
				+ "\"tracks\":[],\"players\":[{\"handle\":\"buranka\",\"displayName\":\"BURANKA\",\"seatIndex\":0,\"isBot\":false,\"ready\":true,\"loadState\":\"" + load + "\",\"libraryCount\":2,\"pickLocked\":false,\"points\":0,\"totalEx\":0,\"totalBp\":0,\"currentEx\":0,\"currentRate\":0,\"currentBp\":0,\"currentCombo\":0,\"judgedNotes\":0,\"totalNotes\":2000,\"gaugeType\":\"NORMAL\",\"gaugePct\":100,\"alive\":true,\"lastSeq\":0,\"lastSeenAt\":1700000000000}],\"stageResults\":[],\"standings\":[],\"updatedAt\":1700000000000}";
	}

	private static final int[] T863_NOTES = {2180, 1940, 2460, 1752};
	private static final int[][] T863_EX = {{3912, 3864, 3790, 3718}, {3420, 3500, 3300, 3290}, {4460, 4380, 4130, 4120}, {3028, 2946, 3090, 2917}};
	private static final int[][] T863_BP = {{18, 24, 31, 39}, {19, 15, 32, 35}, {15, 21, 31, 36}, {22, 28, 18, 36}};

	private static List<ArenaMatchRules.SeatStageInput> t863Inputs(int r) {
		final List<ArenaMatchRules.SeatStageInput> list = new ArrayList<>(4);
		for (int s = 0; s < 4; s++) list.add(new ArenaMatchRules.SeatStageInput(s, T863_EX[r][s], T863_BP[r][s], T863_NOTES[r], false, false));
		return list;
	}

	private static List<ArenaMatchRules.StageSettlement> buildT863Settlements(int rounds) {
		final List<ArenaMatchRules.StageSettlement> out = new ArrayList<>();
		for (int r = 0; r < rounds; r++) out.add(ArenaMatchRules.settleStage(r + 1, T863_NOTES[r], t863Inputs(r)));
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
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_1, ""), "Track 1", "", "A", 7, 12, 2000, 160, 160, "sl10", 0, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_2, ""), "Track 2", "", "B", 7, 12, 1940, 175, 175, "sl11", 1, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_3, ""), "Track 3", "", "C", 7, 12, 2460, 190, 190, "st0", 2, null, null),
				new ArenaModels.ArenaCandidate(new ArenaChartIdentity(SHA_4, ""), "Track 4", "", "D", 7, 12, 1752, 150, 150, "st1", 3, null, null));
	}

	private static SongData makeSong(String title, String sha, String md5, int mode, int level, int notes, Path path) {
		final SongData s = new SongData();
		s.setTitle(title); s.setSubtitle(""); s.setArtist("Art"); s.setSha256(sha); s.setMd5(md5);
		s.setMode(mode); s.setLevel(level); s.setNotes(notes); s.setMinbpm(150); s.setMaxbpm(150);
		s.setPath(path.toAbsolutePath().toString());
		return s;
	}

	private static void assertStagePoints(ArenaMatchRules.StageSettlement s, int[] expPts, int[] expRanks, String label) {
		for (int i = 0; i < expPts.length; i++) {
			assertEq(expPts[i], s.bySeat().get(i).points(), label + " seat " + i + " pts");
			assertEq(expRanks[i], s.bySeat().get(i).rank(), label + " seat " + i + " rank");
		}
	}

	private static void assertTrue(boolean cond, String msg) {
		if (!cond) throw new AssertionError("Assertion failed: " + msg);
	}

	private static void assertEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
		}
	}
}
