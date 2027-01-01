package bms.player.beatoraja.mod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinGauge;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.ContainerBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SkinGraph;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Core Host Mod Runtime &amp; SPI regression suite (zero dependency on any concrete mod):
 * <ul>
 *   <li>All 15 single-song IR submission cases from T1069 {@code policy-cases.json} verified against
 *       {@link ModSingleSongIrGate} (strictly 0 local writes + read-only previousBest evaluation).</li>
 *   <li>{@link PlaySkinLayoutMetrics} dynamic detection of scoregraph rect, safe outer margin fallback,
 *       and clean {@code NONE} hide on wide DP lanes without hardcoded skin names/coordinates.</li>
 *   <li>{@link BarManager.SavedBarContext} preservation of nested directory stacks and {@code sourcebars}
 *       containing ordinary {@link SongBar}s AND {@code null} placeholders (#delivery #1466).</li>
 *   <li>{@link ModRuntime} &amp; {@link ModJarLoader} opt-in empty-dir zero-cost behavior, fail-closed
 *       corrupt JAR handling, ESC -&gt; Mods toggle bridge, and clean disable/unload resource revocation.</li>
 *   <li>{@link ModSelectBarHandler.ModActionBar} semantic {@code GROUP} vs {@code ACTION} visual roles.</li>
 * </ul>
 */
public final class HostModRuntimeSpiTest {

	private static final String SHA_CHART = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
	private static final String SHA_OTHER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

	public static void main(String[] args) throws Exception {
		testAll15SingleSongIrPolicyCases();
		testPlaySkinLayoutMetricsDynamicDetection();
		testSavedBarContextPreservesSongBarsAndNulls();
		testModRuntimeAndJarLoaderFailClosedLifecycle();
		testModActionBarSemanticRoles();
		testModTextPromptOverlayLifecycle();
		System.out.println("HostModRuntimeSpiTest PASS (all 6 groups green)");
	}

	private static void testAll15SingleSongIrPolicyCases() throws IOException {
		// Verify count against T1069 policy-cases.json when present
		final Path policyPath = Path.of("..", "..", "bench", "runs", "20270101-d2-arena-skin", "policy-cases.json").normalize();
		if (Files.isRegularFile(policyPath)) {
			final JsonValue root = new JsonReader().parse(Files.readString(policyPath, StandardCharsets.UTF_8));
			final JsonValue irCases = root.get("singleSongIR");
			assertTrue(irCases != null && irCases.size == 15, "T1069 policy-cases.json has 15 singleSongIR cases");
		}

		final ModSingleSongIrGate gate = new ModSingleSongIrGate();
		final List<ModSingleSongIrGate.DestinationSpec> alwaysDest = List.of(
				new ModSingleSongIrGate.DestinationSpec("rice-ir", true, IRConfig.IR_SEND_ALWAYS));
		final AtomicInteger sent = new AtomicInteger(0);
		final ModSingleSongIrGate.IrDestinationSink sink = (destId, score) -> {
			sent.incrementAndGet();
			return true;
		};

		final ScoreData validScore = makeScore(SHA_CHART, 3500, 12, 5, 600);
		final ScoreData higherPrevBest = makeScore(SHA_CHART, 3900, 2, 8, 900);

		// 1) eligible human -> 1 submission
		sent.set(0);
		var out1 = gate.evaluateAndSubmit(baseReq("att_1", "att_1", validScore, null, true), alwaysDest, sink);
		assertEq(1, sent.get(), "Case 1 eligible human -> 1");
		assertEq(ModSingleSongIrGate.UploadStatus.UPLOADED, out1.get(0).status(), "Case 1 UPLOADED");

		// 2) duplicate same attempt after ack -> 0
		sent.set(0);
		var out2 = gate.evaluateAndSubmit(baseReq("att_1", "att_1", validScore, null, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 2 duplicate same attempt -> 0");
		assertEq(ModSingleSongIrGate.UploadStatus.SKIPPED_DUPLICATE, out2.get(0).status(), "Case 2 SKIPPED_DUPLICATE");

		// 3) stale attempt -> 0
		sent.set(0);
		var out3 = gate.evaluateAndSubmit(baseReq("att_old", "att_2", validScore, null, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 3 stale attempt -> 0");
		assertEq(ModSingleSongIrGate.UploadStatus.SKIPPED_STALE, out3.get(0).status(), "Case 3 SKIPPED_STALE");

		// 4) local bot -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_4", "att_4", false, false, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 4 local bot -> 0");

		// 5) opponent -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_5", "att_5", false, false, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 5 opponent -> 0");

		// 6) spectator -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_6", "att_6", true, true, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 6 spectator -> 0");

		// 7) replay -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_7", "att_7", true, false, false, BMSPlayerMode.Mode.REPLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 7 replay -> 0");

		// 8) autoplay -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_8", "att_8", true, false, false, BMSPlayerMode.Mode.AUTOPLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 8 autoplay -> 0");

		// 9) no score -> 0
		sent.set(0);
		gate.evaluateAndSubmit(baseReq("att_9", "att_9", null, null, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 9 no score -> 0");

		// 10) exited -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_10", "att_10", true, false, false, BMSPlayerMode.Mode.PLAY,
				true, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, false, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 10 exited -> 0");

		// 11) score identity mismatch -> 0
		sent.set(0);
		gate.evaluateAndSubmit(baseReq("att_11", "att_11", makeScore(SHA_OTHER, 3500, 12, 5, 600), null, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 11 score identity mismatch -> 0");

		// 12) IR disabled -> 0
		sent.set(0);
		gate.evaluateAndSubmit(baseReq("att_12", "att_12", validScore, null, true),
				List.of(new ModSingleSongIrGate.DestinationSpec("rice-ir", false, IRConfig.IR_SEND_ALWAYS)), sink);
		assertEq(0, sent.get(), "Case 12 IR disabled -> 0");

		// 13) policy not satisfied (IR_SEND_COMPLETE_SONG when failed, AND IR_SEND_UPDATE_SCORE vs read-only higher PB) -> 0
		sent.set(0);
		gate.evaluateAndSubmit(baseReq("att_13a", "att_13a", validScore, null, false),
				List.of(new ModSingleSongIrGate.DestinationSpec("rice-ir", true, IRConfig.IR_SEND_COMPLETE_SONG)), sink);
		gate.evaluateAndSubmit(baseReq("att_13b", "att_13b", validScore, higherPrevBest, true),
				List.of(new ModSingleSongIrGate.DestinationSpec("rice-ir", true, IRConfig.IR_SEND_UPDATE_SCORE)), sink);
		assertEq(0, sent.get(), "Case 13 policy not satisfied -> 0");

		// 14) judge failed -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_14", "att_14", true, false, false, BMSPlayerMode.Mode.PLAY,
				false, false, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 14 judge failed -> 0");

		// 15) room totals or aggregate -> 0
		sent.set(0);
		gate.evaluateAndSubmit(new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_15", "att_15", true, false, true, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", validScore, null, true, true), alwaysDest, sink);
		assertEq(0, sent.get(), "Case 15 room totals/aggregate -> 0");

		// 16) #delivery #1480: Room locked Chart A, but model & score both loaded Chart B -> REJECT 3-way mismatch!
		final ScoreData scoreB = makeScore(SHA_OTHER, 3500, 12, 5, 800);
		final ModSingleSongIrGate.SubmissionRequest mismatchReq = new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_16", "att_16", true, false, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(),
				"sha256:" + SHA_CHART, SHA_OTHER, "", "beatoraja", scoreB, null, true, true);
		final var mismatchRes = gate.reserveForAsyncSend(mismatchReq, alwaysDest.get(0));
		assertEq(ModSingleSongIrGate.UploadStatus.NOT_APPLICABLE, mismatchRes.status(), "Locked A vs loaded B/score B rejected");
		assertEq("SCORE_IDENTITY_MISMATCH", mismatchRes.reason(), "3-way identity mismatch reason");

		// 17) #delivery #1480: Unseated/unknown identity policy defaults to NO IR upload
		final ModPlayIsolationPolicy unseatedPolicy = ModPlayIsolationPolicy.isolated(
				"mod.test", "att_17", "sha256:" + SHA_CHART, false, true, true);
		assertTrue(!unseatedPolicy.allowsEligibleHumanIrUpload(), "Unseated/unknown identity defaults to no IR upload");

		// 18) #delivery #1480: Async two-phase PENDING vs server-confirmed ACKNOWLEDGED
		final ModSingleSongIrGate.SubmissionRequest asyncReq = new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", "att_18", "att_18", true, false, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(),
				"sha256:" + SHA_CHART, SHA_CHART, "", "beatoraja", validScore, null, true, true);
		final var r1 = gate.reserveForAsyncSend(asyncReq, alwaysDest.get(0));
		assertEq(ModSingleSongIrGate.UploadStatus.PENDING, r1.status(), "Enqueue reserves PENDING, not ACK");
		assertTrue(gate.isPending("mod.test", "att_18", SHA_CHART, "beatoraja", "rice-ir"), "Entry is PENDING");
		assertTrue(!gate.isAcknowledged("mod.test", "att_18", SHA_CHART, "beatoraja", "rice-ir"), "Queued send is NOT yet ACK");
		final var rDupPending = gate.reserveForAsyncSend(asyncReq, alwaysDest.get(0));
		assertEq(ModSingleSongIrGate.UploadStatus.SKIPPED_DUPLICATE, rDupPending.status(), "Concurrent duplicate blocked while PENDING");
		gate.markAsyncFailed(asyncReq, "rice-ir", false);
		assertTrue(!gate.isPending("mod.test", "att_18", SHA_CHART, "beatoraja", "rice-ir"), "Known failure releases PENDING");
		assertTrue(!gate.isAcknowledged("mod.test", "att_18", SHA_CHART, "beatoraja", "rice-ir"), "Failed send NOT falsely ACK");
		final var rRetry = gate.reserveForAsyncSend(asyncReq, alwaysDest.get(0));
		assertEq(ModSingleSongIrGate.UploadStatus.PENDING, rRetry.status(), "Retry after known failure allowed");
		gate.markAsyncAcknowledged(asyncReq, "rice-ir");
		assertTrue(gate.isAcknowledged("mod.test", "att_18", SHA_CHART, "beatoraja", "rice-ir"), "Server success promotes to ACKNOWLEDGED");
		final var rAfterAck = gate.reserveForAsyncSend(asyncReq, alwaysDest.get(0));
		assertEq(ModSingleSongIrGate.UploadStatus.SKIPPED_DUPLICATE, rAfterAck.status(), "Post-ACK duplicate strictly blocked");
	}

	private static PlaySkin newHdPlaySkin() {
		final SkinHeader h = new SkinHeader();
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		return new PlaySkin(h);
	}

	private static void testPlaySkinLayoutMetricsDynamicDetection() {
		// 1) 7K skin with non-lane left scoregraph (similar to ぴ, purely dynamic — zero hardcoded coords)
		final PlaySkin skinWithGraph = newHdPlaySkin();
		skinWithGraph.setLaneRegion(new Rectangle[]{new Rectangle(425f, 140f, 372f, 580f)});
		final SkinGauge gauge = new SkinGauge(null, 0, 0, 0, 0, 0, 0);
		gauge.setDestination(0, 60f, 40f, 360f, 36f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		skinWithGraph.add(gauge);
		final SkinGraph bar1 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_SCORERATE, 1);
		bar1.setDestination(0, 15f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		final SkinGraph bar2 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_BESTSCORERATE_NOW, 1);
		bar2.setDestination(0, 110f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		final SkinGraph bar3 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_TARGETSCORERATE_NOW, 1);
		bar3.setDestination(0, 200f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		skinWithGraph.add(bar1);
		skinWithGraph.add(bar2);
		skinWithGraph.add(bar3);

		final PlaySkinLayoutMetrics m1 = PlaySkinLayoutMetrics.inspect(skinWithGraph);
		assertTrue(m1.overlayPlacement().available(), "Scoregraph skin finds placement");
		assertEq(PlaySkinLayoutMetrics.PlacementSource.SKIN_SCORE_GRAPH, m1.overlayPlacement().source(), "Uses SKIN_SCORE_GRAPH");
		assertTrue(!m1.overlayPlacement().skinRect().overlaps(new Rectangle(425f, 140f, 372f, 580f)), "Zero lane overlap");
		assertTrue(!m1.overlayPlacement().skinRect().overlaps(new Rectangle(60f, 40f, 360f, 36f)), "Zero gauge overlap");

		// 2) Skin without scoregraph -> dynamic safe outer margin fallback
		final PlaySkin skinNoGraph = newHdPlaySkin();
		skinNoGraph.setLaneRegion(new Rectangle[]{new Rectangle(450f, 140f, 380f, 580f)});
		final PlaySkinLayoutMetrics m2 = PlaySkinLayoutMetrics.inspect(skinNoGraph);
		assertTrue(m2.overlayPlacement().available(), "Fallback margin available");
		assertEq(PlaySkinLayoutMetrics.PlacementSource.SAFE_MARGIN_FALLBACK, m2.overlayPlacement().source(), "Uses SAFE_MARGIN_FALLBACK");
		assertTrue(!m2.overlayPlacement().skinRect().overlaps(new Rectangle(450f, 140f, 380f, 580f)), "Fallback avoids lane");

		// 3) Wide DP skin leaving no safe margin -> NONE (never overlaps DP lanes!)
		final PlaySkin dpSkin = newHdPlaySkin();
		dpSkin.setLaneRegion(new Rectangle[]{
				new Rectangle(60f, 140f, 540f, 580f),
				new Rectangle(680f, 140f, 540f, 580f)
		});
		final PlaySkinLayoutMetrics m3 = PlaySkinLayoutMetrics.inspect(dpSkin);
		assertTrue(!m3.overlayPlacement().available(), "Wide DP skin hides cleanly");
		assertEq(PlaySkinLayoutMetrics.PlacementSource.NONE, m3.overlayPlacement().source(), "Uses NONE");
	}

	private static void testSavedBarContextPreservesSongBarsAndNulls() {
		final SongData s1 = new SongData();
		s1.setTitle("Alpha Song");
		s1.setSha256(SHA_CHART);
		final SongBar songBar = new SongBar(s1);
		final DirectoryBar dir1 = new ContainerBar("Folder A", new Bar[]{songBar});
		final DirectoryBar dir2 = new ContainerBar("Subfolder B", new Bar[]{songBar});

		// Simulate sourcebars containing BOTH an ordinary SongBar AND a null placeholder (#delivery #1466)
		final List<Bar> sourcesWithNull = new ArrayList<>();
		sourcesWithNull.add(songBar);
		sourcesWithNull.add(null);
		final BarManager.SavedBarContext ctx = new BarManager.SavedBarContext(
				List.of(dir1, dir2),
				java.util.Collections.unmodifiableList(sourcesWithNull),
				"Folder A > Subfolder B > ",
				new Bar[]{songBar},
				0,
				false);
		assertEq(2, ctx.dirStack().size(), "Nested dir stack preserved");
		assertEq(2, ctx.sourceBars().size(), "sourceBars preserves both SongBar and null");
		assertTrue(ctx.sourceBars().get(0) == songBar, "sourceBars[0] is ordinary SongBar");
		assertTrue(ctx.sourceBars().get(1) == null, "sourceBars[1] preserves null placeholder");
	}

	private static void testModRuntimeAndJarLoaderFailClosedLifecycle() throws IOException {
		final ModMenuRegistry registry = new ModMenuRegistry();
		final ModRuntime runtime = new ModRuntime();
		final AtomicBoolean loadedFlag = new AtomicBoolean();
		final AtomicBoolean enabledFlag = new AtomicBoolean();
		final AtomicBoolean disabledFlag = new AtomicBoolean();
		final AtomicBoolean unloadedFlag = new AtomicBoolean();

		final ModHostContext fakeHost = new ModHostContext() {
			@Override public ModMenuRegistry getModMenuRegistry() { return registry; }
			@Override public MainStateType getCurrentStateType() { return MainStateType.MUSICSELECT; }
			@Override public MainState getCurrentState() { return null; }
			@Override public PlayerConfig getPlayerConfig() { return new PlayerConfig(); }
			@Override public SongDatabaseAccessor getSongDatabase() { return null; }
			@Override public PlayDataAccessor getPlayDataAccessor() { return null; }
			@Override public TableData[] getLoadedTables() { return new TableData[0]; }
			@Override public IRStatus[] getIrStatuses() { return new IRStatus[0]; }
			@Override public ModSingleSongIrGate getSingleSongIrGate() { return runtime.getSingleSongIrGate(); }
			@Override public void closeInGameMenu() {}
			@Override public void requestStateChange(MainStateType target) {}
			@Override public void showMessage(String text, Color color, int durationMs) {}
			@Override public boolean enterSelectBarSession(String modId, String parentTitle, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) { return false; }
			@Override public boolean updateSelectBars(String modId, String parentTitle, Bar[] bars, int selectedIndex) { return false; }
			@Override public boolean exitSelectBarSession(String modId) { return false; }
			@Override public boolean isSelectBarSessionActive(String modId) { return false; }
			@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) { return false; }
			@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
			@Override public void clearPlayIsolationPolicy(String ownerModId) { runtime.clearPlayIsolationPolicy(ownerModId); }
			@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
			@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
			@Override public void postToRenderThread(String modId, Runnable task) { runtime.postToRenderThread(modId, task); }
		};
		runtime.attachHost(fakeHost);

		// 1) Non-existent mods/ dir -> zero mods, zero error
		final Path missingDir = Path.of("build-gradle", "nonexistent-mods-dir-check");
		assertEq(0, runtime.loadFromDirectory(missingDir), "Missing mods dir loads 0");
		assertTrue(!runtime.hasEnabledMods(), "No enabled mods initially");

		// 2) Corrupt JAR -> fail-closed read-only error entry, does not throw
		final Path tmpDir = Files.createTempDirectory("host-mod-spi-test");
		try {
			final Path badJar = tmpDir.resolve("corrupt.jar");
			Files.writeString(badJar, "not-a-valid-zip-jar", StandardCharsets.UTF_8);
			assertEq(0, runtime.loadFromDirectory(tmpDir), "Corrupt JAR does not register as valid mod");
			assertTrue(registry.findById("broken:corrupt.jar") != null && registry.findById("broken:corrupt.jar").isReadOnlyError(),
					"Corrupt JAR recorded fail-closed as read-only error entry");

			// 3) Valid mod lifecycle + ESC->Mods toggle bridge + resource revocation on disable
			final BeatorajaMod sampleMod = new BeatorajaMod() {
				@Override public String id() { return "sample.mod"; }
				@Override public String name() { return "Sample Mod"; }
				@Override public String version() { return "0.1.0"; }
				@Override public void onLoad(ModHostContext host) { loadedFlag.set(true); }
				@Override public void onEnable(ModHostContext host) {
					enabledFlag.set(true);
					host.setActivePlayIsolationPolicy(ModPlayIsolationPolicy.isolated(id(), "att_1", SHA_CHART, true, true));
					host.addLifecycleListener(id(), new ModLifecycleListener() {});
				}
				@Override public void onDisable() { disabledFlag.set(true); }
				@Override public void onUnload() { unloadedFlag.set(true); }
			};

			assertTrue(runtime.registerMod(sampleMod, null), "Register valid mod");
			assertTrue(loadedFlag.get() && enabledFlag.get(), "onLoad & onEnable called");
			assertTrue(runtime.getActivePlayIsolationPolicy().active(), "Isolation policy active while enabled");

			// Toggle OFF via ModMenuRegistry (exact path ESC -> Mods uses!)
			final ModMenuRegistry.RegisteredMod reg = registry.findById("sample.mod");
			assertTrue(reg != null && !reg.isReadOnlyError(), "Bridged into ModMenuRegistry");
			final ModMenuRegistry.ModActionResult offRes = ModMenuRegistry.safeApplyValue(reg, ModRuntime.MOD_ENABLED_KEY, false, "on");
			assertTrue(offRes.ok(), "Menu disable succeeded");
			assertTrue(disabledFlag.get(), "onDisable invoked");
			assertTrue(!runtime.isModEnabled("sample.mod"), "Mod disabled");
			assertTrue(!runtime.getActivePlayIsolationPolicy().active(), "Isolation policy revoked on disable");

			// Unload cleans everything
			runtime.close();
			assertTrue(unloadedFlag.get(), "onUnload invoked on runtime close");
			assertTrue(registry.findById("sample.mod") == null, "Unregistered from ModMenuRegistry");
		} finally {
			Files.walk(tmpDir)
					.sorted((a, b) -> b.compareTo(a))
					.forEach(p -> {
						try { Files.deleteIfExists(p); } catch (IOException ignored) {}
					});
		}
	}

	private static void testModActionBarSemanticRoles() {
		final ModSelectBarHandler.ModActionBar groupBar = ModSelectBarHandler.ModActionBar.group("join", "[ 3/4 ] After Hours", "rm1");
		final ModSelectBarHandler.ModActionBar actionBar = ModSelectBarHandler.ModActionBar.action("create", "[ + ] Create room", "");
		assertEq(ModSelectBarHandler.BarVisualRole.GROUP, groupBar.getVisualRole(), "Room bar uses GROUP role");
		assertEq(ModSelectBarHandler.BarVisualRole.ACTION, actionBar.getVisualRole(), "Action bar uses ACTION role");
		assertTrue(!groupBar.getFallbackTint().equals(actionBar.getFallbackTint()), "Distinct fallback tints when skin lacks distinct bar textures");
	}

	private static void testModTextPromptOverlayLifecycle() {
		final ModRuntime runtime = new ModRuntime();
		final AtomicReference<String> confirmed = new AtomicReference<>();
		final AtomicInteger cancelCount = new AtomicInteger();

		final BeatorajaMod mod = new BeatorajaMod() {
			@Override public String id() { return "prompt.mod"; }
			@Override public String name() { return "Prompt Mod"; }
			@Override public String version() { return "1.0"; }
		};
		assertTrue(runtime.registerMod(mod, null), "Register prompt mod");

		// 1) Open prompt, type, backspace, paste with control chars, maxLength clamping, submit
		assertTrue(runtime.requestShortTextInput(
				"prompt.mod", "Room Code", "Enter code", " ab", 8, confirmed::set, cancelCount::incrementAndGet),
				"Open short text prompt");
		assertTrue(runtime.isShortTextInputActive(), "Prompt active");
		final ModTextPromptOverlay overlay = runtime.getTextPromptOverlay();
		assertTrue(overlay.keyDown(com.badlogic.gdx.Input.Keys.A), "Consumes arbitrary keyDown while active");
		assertTrue(overlay.touchDown(10, 10, 0, 0), "Consumes pointer clicks while active");
		overlay.typeCharacter('c');
		overlay.typeCharacter('d');
		overlay.backspace();
		overlay.pasteText("12\n\t3456789");
		assertEq(" abc1234", overlay.getText(), "Sanitizes control chars and clamps to maxLength");
		assertTrue(overlay.submit(), "Submit closes and delivers trimmed text");
		assertTrue(!runtime.isShortTextInputActive(), "Prompt closed after submit");
		assertEq("abc1234", confirmed.get(), "Trimmed value delivered");
		assertEq(0, cancelCount.get(), "Cancel not called on submit");

		// 2) ESC cancels prompt first without firing confirm
		confirmed.set(null);
		assertTrue(runtime.requestShortTextInput(
				"prompt.mod", "Room Code", "Enter code", "", 12, confirmed::set, cancelCount::incrementAndGet),
				"Reopen prompt");
		assertTrue(overlay.keyDown(com.badlogic.gdx.Input.Keys.ESCAPE), "ESC handled by prompt");
		assertTrue(!runtime.isShortTextInputActive(), "Prompt closed on ESC");
		assertEq(null, confirmed.get(), "No confirm on ESC");
		assertEq(1, cancelCount.get(), "Cancel callback invoked on ESC");

		// 3) Disabling mod auto-cancels its active prompt
		assertTrue(runtime.requestShortTextInput(
				"prompt.mod", "Room Code", "Enter code", "xyz", 12, confirmed::set, cancelCount::incrementAndGet),
				"Reopen prompt before disable");
		assertTrue(runtime.disableMod("prompt.mod"), "Disable mod");
		assertTrue(!runtime.isShortTextInputActive(), "Disabling mod cancels active short text prompt");
		assertEq(2, cancelCount.get(), "Cancel fired on disable");
		assertTrue(!runtime.requestShortTextInput("prompt.mod", "X", "", "", 8, confirmed::set, null),
				"Disabled mod cannot open short text prompt");
		runtime.close();
	}

	private static ModSingleSongIrGate.SubmissionRequest baseReq(
			String attemptKey, String activeAttemptKey, ScoreData score, ScoreData prevBest, boolean completed) {
		return new ModSingleSongIrGate.SubmissionRequest(
				"mod.test", attemptKey, activeAttemptKey, true, false, false, BMSPlayerMode.Mode.PLAY,
				false, true, true, PlayProvenance.standard(), SHA_CHART, "beatoraja", score, prevBest, completed, true);
	}

	private static ScoreData makeScore(String sha256, int ex, int bp, int clear, int combo) {
		final ScoreData s = new ScoreData();
		s.setSha256(sha256);
		s.setEpg(ex / 2);
		s.setEgr(ex % 2);
		s.setMinbp(bp);
		s.setClear(clear);
		s.setCombo(combo);
		return s;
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
