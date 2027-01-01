package bms.player.beatoraja.mod;

import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.BarRenderer;
import bms.player.beatoraja.select.MusicSelectSkin;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.SkinBar;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.CommandBar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinImage;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Comprehensive Phase B (Mod API 1.1) regression suite covering:
 * <ol>
 *   <li>{@link ModApiVersion} strict integer-segment parsing &amp; absent-vs-blank fail-closed rules.</li>
 *   <li>Two-key {@code (modId, folderKey)} non-sortable {@link ModOrderedSongFolderBar} preserving exact
 *       {@code [A, B, A]} order &amp; duplicates, real {@link BarRenderer#prepare} drawability ({@code ba.value == 5}),
 *       stack eviction, empty/disable/unload removal, and Arena exclusive-session non-interference.</li>
 *   <li>Case-insensitive batched {@link ModRuntime#findSongsByHashes} against real SQLite lowercase hashes.</li>
 *   <li>{@code enableGeneration} fencing dropping stale async render callbacks across disable -&gt; enable.</li>
 *   <li>At-most-once {@code onDisable -> onDispose -> onUnload} lifecycle ordering &amp; case-alias dedup.</li>
 *   <li>Pure-scalar {@link ModLifecycleListener.ResultSnapshotEvent} (at-most-once per {@code playId},
 *       {@code hasOldScore} accuracy, mode/course/isolated flags).</li>
 *   <li>Anti-double-activation ({@code beatoraja.mod.active.<id>}, sanitized {@code -javaagent} JAR basename
 *       matching with zero option leaks, and {@code -Dbeatoraja.mod.native} override).</li>
 *   <li>Windows-hardened {@link ModRuntime#resolveModDataDirectory} &amp; defensive-copy guarantees.</li>
 * </ol>
 */
public final class HostModPhaseBSpiTest {

	private static final String SHA_A = "1111111111111111111111111111111111111111111111111111111111111111";
	private static final String MD5_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
	private static final String SHA_B = "2222222222222222222222222222222222222222222222222222222222222222";
	private static final String MD5_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

	public static void main(String[] args) throws Exception {
		testModApiVersionParsingAndMatrix();
		testDynamicRootFoldersOrderDrawabilityAndEviction();
		testFindSongsByHashesCaseInsensitiveRealSqlite();
		testEnableGenerationFencingDropsStaleAsyncTasks();
		testLifecycleAtMostOnceOrderAndCaseAliasDuplicate();
		testPureScalarResultSnapshotOncePerPlayId();
		testAntiDoubleActivationAndSanitizedJavaAgentMatching();
		testWindowsHardenedDataDirectoryAndDefensiveCopies();
		testInactiveAndMidDispatchListenerIsolation();
		System.out.println("HostModPhaseBSpiTest PASS (all 9 groups green)");
	}

	private static void testModApiVersionParsingAndMatrix() {
		// Absent header -> legacy 1.0 fallback
		final Attributes emptyAttrs = new Attributes();
		final var absentRes = ModApiVersion.checkManifestCompatibility(emptyAttrs);
		assertTrue(absentRes.compatible() && absentRes.legacyFallback(), "Absent header falls back to 1.0");
		assertEq(new ModApiVersion.ParsedVersion(1, 0), absentRes.required(), "Legacy fallback version is 1.0");

		// Explicitly present blank header -> REJECT fail-closed!
		final Attributes blankAttrs = new Attributes();
		blankAttrs.putValue(ModApiVersion.MANIFEST_API_VERSION_HEADER, "   ");
		final var blankRes = ModApiVersion.checkManifestCompatibility(blankAttrs);
		assertTrue(!blankRes.compatible(), "Explicit blank header MUST be rejected fail-closed");

		// Compatible versions
		assertTrue(ModApiVersion.checkDeclaredVersion(null).compatible(), "null declared -> legacy 1.0");
		assertTrue(ModApiVersion.checkDeclaredVersion("1.0").compatible(), "1.0 compatible with 1.1");
		assertTrue(ModApiVersion.checkDeclaredVersion("1.1").compatible(), "1.1 compatible with 1.1");

		// Incompatible versions (including integer-segment 1.10 > 1.1!)
		for (String bad : List.of("", "  ", "1", "1.1.0", "abc", "-1.0", "1.-1", "0.9", "2.0", "1.2", "1.10", "99999999999.0")) {
			final var res = ModApiVersion.checkDeclaredVersion(bad);
			assertTrue(!res.compatible(), "Expected rejection for version '" + bad + "'");
		}
		assertTrue(ModApiVersion.parse("1.10").compareTo(ModApiVersion.parse("1.1")) > 0, "Integer compare: 1.10 > 1.1");
		assertTrue(ModApiVersion.HOST_CAPABILITIES.contains("mod-api:1.1"), "Capabilities contain mod-api:1.1");
		assertTrue(ModApiVersion.HOST_CAPABILITIES.contains("root-song-folders"), "Capabilities contain root-song-folders");
		assertTrue(ModApiVersion.HOST_CAPABILITIES.contains("result-snapshot-v1"), "Capabilities contain result-snapshot-v1");
	}

	private static void testDynamicRootFoldersOrderDrawabilityAndEviction() throws Exception {
		final SongData songA = makeSong("Song A", SHA_A, MD5_A, "a.bms");
		final SongData songB = makeSong("Song B", SHA_B, MD5_B, "b.bms");

		// 1) ModOrderedSongFolderBar preserves [A, B, A] order AND duplicates, isSortable == false
		final ModOrderedSongFolderBar orderedBar = new ModOrderedSongFolderBar(
				null, "raja.songreq", "request", "[REQUEST]", List.of(songA, songB, songA));
		assertTrue(!orderedBar.isSortable(), "ModOrderedSongFolderBar must be non-sortable");
		final Bar[] kids = orderedBar.getChildren();
		assertEq(3, kids.length, "[A, B, A] preserves duplicates");
		assertEq(SHA_A, ((SongBar) kids[0]).getSongData().getSha256(), "Index 0 is A");
		assertEq(SHA_B, ((SongBar) kids[1]).getSongData().getSha256(), "Index 1 is B");
		assertEq(SHA_A, ((SongBar) kids[2]).getSongData().getSha256(), "Index 2 is A");

		// 2) Real BarRenderer.prepare drawability check (#delivery #1788/#1789):
		//    BOTH ModOrderedSongFolderBar AND arbitrary custom DirectoryBar MUST get ba.value == 5 (never -1)!
		final DirectoryBar customDirBar = new DirectoryBar(null) {
			@Override public String getTitle() { return "[CUSTOM DIR]"; }
			@Override public Bar[] getChildren() { return new Bar[]{new SongBar(songA)}; }
		};
		final CommandBar commandBar = new CommandBar(null, "[CMD]", "");
		assertEq(5, probeRealBarRendererValue(commandBar), "CommandBar maps to ba.value=5");
		assertEq(5, probeRealBarRendererValue(orderedBar), "ModOrderedSongFolderBar maps to ba.value=5 (drawable!)");
		assertEq(5, probeRealBarRendererValue(customDirBar), "Custom DirectoryBar maps to ba.value=5 (drawable!)");

		// 3) Two-key (modId, folderKey) ownership, BarManager appendFolders lifecycle,
		//    stack eviction on removal, and zero Arena exclusive-session theft!
		try (HeadlessSelectHarness harness = new HeadlessSelectHarness()) {
			final ModMenuRegistry reg = new ModMenuRegistry();
			final ModRuntime runtime = new ModRuntime();
			runtime.attachHost(createHost(runtime, reg));
			runtime.attachSelector(harness.selector);

			final BeatorajaMod modA = simpleMod("mod.arena", true);
			final BeatorajaMod modB = simpleMod("raja.songreq", true);
			assertTrue(runtime.registerMod(modA, null), "Register modA");
			assertTrue(runtime.registerMod(modB, null), "Register modB");

			// Put root folder [A, B, A] on non-select state (deferred dirty) -> visible in BarManager appendFolders
			assertTrue(runtime.putRootSongFolder("raja.songreq", "request", harness.selector, false, "[REQUEST]",
					List.of(songA, songB, songA)), "Put [A, B, A] folder while not on select");
			final Bar stored = harness.barManager.getAppendDirectoryBar("__mod_root__:raja.songreq:request");
			assertTrue(stored instanceof ModOrderedSongFolderBar, "Stored under namespaced (modId, folderKey)");
			assertEq(3, ((ModOrderedSongFolderBar) stored).getChildren().length, "Stored folder keeps [A, B, A]");

			// Simulate player entering the mod folder inside BarManager.dir, then Arena entering exclusive session!
			harness.barManager.getDirectory().addLast((DirectoryBar) stored);
			assertTrue(harness.barManager.isInDirectorySubtree((DirectoryBar) stored), "Player inside mod folder");
			final Bar[] arenaLobby = new Bar[]{ModSelectBarHandler.ModActionBar.action("join", "Join Arena", "")};
			assertTrue(runtime.enterSelectBarSession("mod.arena", harness.selector, "Arena", arenaLobby, 0,
					new ModSelectBarHandler() {
						@Override public boolean onConfirm(Bar b) { return true; }
						@Override public boolean onBack() { return true; }
					}), "Arena enters exclusive selectBarSession");

			// While Arena holds exclusive session, modB empties its folder -> MUST NOT steal Arena session!
			assertTrue(runtime.putRootSongFolder("raja.songreq", "request", harness.selector, true, "[REQUEST]", List.of()),
					"Emptying folder removes it cleanly");
			assertTrue(runtime.isSelectBarSessionActive("mod.arena"), "Arena exclusive session MUST remain active");
			assertTrue(harness.barManager.getAppendDirectoryBar("__mod_root__:raja.songreq:request") == null,
					"Empty list removed appendFolder entry");

			// Test direct evictRemovedDirectoryBar cleans both dir and sourcebars
			assertTrue(runtime.putRootSongFolder("raja.songreq", "q2", harness.selector, false, "[Q2]", List.of(songA)),
					"Register q2");
			final DirectoryBar q2 = (DirectoryBar) harness.barManager.getAppendDirectoryBar("__mod_root__:raja.songreq:q2");
			harness.barManager.getDirectory().clear();
			harness.barManager.getDirectory().addLast(q2);
			assertTrue(harness.barManager.evictRemovedDirectoryBar(q2), "Evicts removed dir from active stack");
			assertTrue(harness.barManager.isAtRootDirectory(), "Active dir stack cleanly returned to root");

			// Disabling modB auto-removes all its remaining folders
			assertTrue(runtime.putRootSongFolder("raja.songreq", "q3", harness.selector, false, "[Q3]", List.of(songB)),
					"Register q3");
			assertTrue(harness.barManager.getAppendDirectoryBar("__mod_root__:raja.songreq:q3") != null, "q3 present");
			runtime.disableMod("raja.songreq");
			assertTrue(harness.barManager.getAppendDirectoryBar("__mod_root__:raja.songreq:q3") == null,
					"disableMod auto-removes all owned root folders");
			assertTrue(runtime.isSelectBarSessionActive("mod.arena"), "Disabling modB never touches modA's session");

			runtime.close();
		}
	}

	private static void testFindSongsByHashesCaseInsensitiveRealSqlite() throws Exception {
		// 1) Mock DB asserting single batch call + lowercase query normalization + [A, B, A] order & duplicates
		final SongData songA = makeSong("Alpha", SHA_A, MD5_A, "alpha.bms");
		final SongData songB = makeSong("Beta", SHA_B, MD5_B, "beta.bms");
		final AtomicInteger dbCalls = new AtomicInteger();
		final SongDatabaseAccessor caseSensitiveMockDb = new SongDatabaseAccessor() {
			@Override public SongData[] getSongDatas(String key, String value) { return new SongData[0]; }
			@Override public SongData[] getSongDatas(String[] hashes) {
				dbCalls.incrementAndGet();
				final List<SongData> out = new ArrayList<>();
				for (String h : hashes) {
					if (SHA_A.equals(h) || MD5_A.equals(h)) out.add(songA);
					if (SHA_B.equals(h) || MD5_B.equals(h)) out.add(songB);
				}
				return out.toArray(SongData[]::new);
			}
			@Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) { return new SongData[0]; }
			@Override public SongData[] getSongDatasByText(String text) { return new SongData[0]; }
			@Override public bms.player.beatoraja.song.FolderData[] getFolderDatas(String key, String value) { return new bms.player.beatoraja.song.FolderData[0]; }
			@Override public void setSongDatas(SongData[] songs) {}
			@Override public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, bms.player.beatoraja.song.SongInformationAccessor info) {}
		};

		final List<SongData> resolved = ModRuntime.findSongsByHashes(caseSensitiveMockDb, List.of(
				SHA_A.toUpperCase(Locale.ROOT),
				MD5_B.toUpperCase(Locale.ROOT),
				"deadbeef",
				SHA_A));
		assertEq(1, dbCalls.get(), "Single batched getSongDatas call");
		assertEq(3, resolved.size(), "Resolved [A, B, A] skipping missing hash");
		assertEq(SHA_A, resolved.get(0).getSha256(), "Upper SHA_A matched lowercase DB at index 0");
		assertEq(SHA_B, resolved.get(1).getSha256(), "Upper MD5_B matched lowercase DB at index 1");
		assertEq(SHA_A, resolved.get(2).getSha256(), "Duplicate SHA_A preserved at index 2");

		// 2) Real SQLiteSongDatabaseAccessor lowercase DB queried with UPPERCASE SHA256/MD5 (#delivery #1795)
		final Path tmpDir = Files.createTempDirectory("mod-spi-sqlite-");
		try {
			final Path dbPath = tmpDir.resolve("song.db");
			final SQLiteSongDatabaseAccessor sqlite = new SQLiteSongDatabaseAccessor(dbPath.toString(), new String[0]);
			sqlite.setSongDatas(new SongData[]{songA, songB});
			final List<SongData> fromSqlite = ModRuntime.findSongsByHashes(sqlite, List.of(
					SHA_A.toUpperCase(Locale.ROOT),
					MD5_B.toUpperCase(Locale.ROOT),
					SHA_A.toUpperCase(Locale.ROOT)));
			assertEq(3, fromSqlite.size(), "Real SQLite lowercase DB resolves UPPERCASE SHA256/MD5 in [A, B, A]");
			assertEq(SHA_A, fromSqlite.get(0).getSha256(), "SQLite index 0 A");
			assertEq(SHA_B, fromSqlite.get(1).getSha256(), "SQLite index 1 B");
			assertEq(SHA_A, fromSqlite.get(2).getSha256(), "SQLite index 2 A");
			sqlite.close();
		} finally {
			deleteRecursively(tmpDir);
		}
	}

	private static void testEnableGenerationFencingDropsStaleAsyncTasks() {
		final ModRuntime runtime = new ModRuntime();
		runtime.attachHost(createHost(runtime, new ModMenuRegistry()));
		assertTrue(runtime.registerMod(simpleMod("gen.mod", true), null), "Register gen.mod");
		final long gen1 = runtime.getModEnableGeneration("gen.mod");
		assertTrue(gen1 > 0L, "Enabled mod has positive generation");

		final AtomicInteger staleRan = new AtomicInteger();
		final AtomicInteger freshRan = new AtomicInteger();
		runtime.postToRenderThread("gen.mod", staleRan::incrementAndGet);
		runtime.postToRenderThread("gen.mod", gen1, staleRan::incrementAndGet);

		// Toggle OFF -> ON before render queue drains!
		assertTrue(runtime.disableMod("gen.mod"), "Disable gen.mod");
		assertEq(0L, runtime.getModEnableGeneration("gen.mod"), "Disabled mod has generation 0");
		assertTrue(runtime.enableMod("gen.mod"), "Re-enable gen.mod");
		final long gen2 = runtime.getModEnableGeneration("gen.mod");
		assertTrue(gen2 > gen1, "Re-enable increments enableGeneration");

		// Attempting to post with stale gen1 is rejected immediately
		runtime.postToRenderThread("gen.mod", gen1, staleRan::incrementAndGet);
		// Posting with current gen2 succeeds
		runtime.postToRenderThread("gen.mod", gen2, freshRan::incrementAndGet);

		assertEq(1, runtime.drainRenderQueue(), "Only fresh gen2 task runs");
		assertEq(0, staleRan.get(), "Zero stale gen1 tasks ran across disable -> enable");
		assertEq(1, freshRan.get(), "Fresh gen2 task ran once");
		runtime.close();
	}

	private static void testLifecycleAtMostOnceOrderAndCaseAliasDuplicate() {
		final ModRuntime runtime = new ModRuntime();
		runtime.attachHost(createHost(runtime, new ModMenuRegistry()));

		final List<String> events = new ArrayList<>();
		final BeatorajaMod mod = new BeatorajaMod() {
			@Override public String id() { return "Life.Mod"; }
			@Override public String name() { return "Life Mod"; }
			@Override public String version() { return "1.0"; }
			@Override public void onLoad(ModHostContext host) { events.add("load"); }
			@Override public void onEnable(ModHostContext host) { events.add("enable"); }
			@Override public void onDisable() { events.add("disable"); }
			@Override public void onDispose() { events.add("dispose"); }
			@Override public void onUnload() { events.add("unload"); }
		};
		assertTrue(runtime.registerMod(mod, null), "Register Life.Mod");
		// Case-insensitive duplicate rejected fail-closed!
		assertTrue(!runtime.registerMod(simpleMod("life.mod", true), null), "Case-alias duplicate rejected");

		// Runtime disable does NOT fire onDispose or onUnload
		assertTrue(runtime.disableMod("Life.Mod"), "Disable Life.Mod");
		assertEq(List.of("load", "enable", "disable"), events, "Disable invokes only onDisable");
		assertTrue(runtime.enableMod("Life.Mod"), "Re-enable Life.Mod");

		// Host shutdown close() invokes onDisable -> onDispose -> onUnload strictly once
		runtime.close();
		assertEq(List.of("load", "enable", "disable", "enable", "disable", "dispose", "unload"),
				events, "close() fires exact order onDisable -> onDispose -> onUnload");
		// Second close() is strictly idempotent (zero duplicate callbacks)
		runtime.close();
		assertEq(7, events.size(), "At-most-once onDispose & onUnload across repeated close()");

		// Explicit unloadMod does NOT call onDispose (only host shutdown does)
		final ModRuntime runtime2 = new ModRuntime();
		runtime2.attachHost(createHost(runtime2, new ModMenuRegistry()));
		final List<String> ev2 = new ArrayList<>();
		runtime2.registerMod(new BeatorajaMod() {
			@Override public String id() { return "unload.only"; }
			@Override public String name() { return "Unload"; }
			@Override public String version() { return "1.0"; }
			@Override public void onDisable() { ev2.add("disable"); }
			@Override public void onDispose() { ev2.add("dispose"); }
			@Override public void onUnload() { ev2.add("unload"); }
		}, null);
		assertTrue(runtime2.unloadMod("unload.only"), "Explicit unloadMod");
		assertEq(List.of("disable", "unload"), ev2, "Explicit unloadMod omits host-only onDispose");
		runtime2.close();
	}

	private static void testPureScalarResultSnapshotOncePerPlayId() {
		// Verify ResultSnapshotEvent & PlayStartEvent contain ONLY pure scalars/Strings/enums (zero mutable host objects)
		for (RecordComponent c : ModLifecycleListener.ResultSnapshotEvent.class.getRecordComponents()) {
			final Class<?> t = c.getType();
			assertTrue(t.isPrimitive() || t == String.class || t.isEnum(),
					"ResultSnapshotEvent component must be pure scalar/String/enum: " + c.getName() + " (" + t.getName() + ")");
		}
		for (RecordComponent c : ModLifecycleListener.PlayStartEvent.class.getRecordComponents()) {
			final Class<?> t = c.getType();
			assertTrue(t.isPrimitive() || t == String.class || t.isEnum(),
					"PlayStartEvent component must be pure scalar/String/enum: " + c.getName() + " (" + t.getName() + ")");
		}

		final ModRuntime runtime = new ModRuntime();
		runtime.attachHost(createHost(runtime, new ModMenuRegistry()));
		assertTrue(runtime.registerMod(simpleMod("snap.mod", true), null), "Register snap.mod");

		final List<ModLifecycleListener.ResultSnapshotEvent> received = new ArrayList<>();
		runtime.addLifecycleListener("snap.mod", new ModLifecycleListener() {
			@Override public void onResultSnapshot(bms.player.beatoraja.result.MusicResult result, ResultSnapshotEvent event) {
				received.add(event);
			}
		});

		// First play (no old score): hasOldScore=false, prevMinBp=-1 (never bogus Integer.MAX_VALUE)
		final var firstPlay = new ModLifecycleListener.ResultSnapshotEvent(
				1L, SHA_A, MD5_A, "Song A [7]", "Artist A", "Song A", "[7]", "Artist A", "",
				true, false, true, 5, 0, 12, -1, 2100, 0, 1200, 800,
				"beatoraja", BMSPlayerMode.Mode.PLAY, false, false, "", false, true);
		assertTrue(runtime.dispatchResultSnapshot(null, firstPlay), "First dispatch for playId=1 succeeds");
		// Duplicate dispatch for SAME playId=1 (e.g. rule switch / re-enter) MUST be suppressed!
		assertTrue(!runtime.dispatchResultSnapshot(null, firstPlay), "Duplicate playId=1 suppressed");
		assertEq(1, received.size(), "Listener notified strictly once for playId=1");
		assertTrue(!received.get(0).hasOldScore(), "First play reports hasOldScore=false");
		assertEq(-1, received.get(0).prevMinBp(), "First play prevMinBp=-1 (not Integer.MAX_VALUE)");

		// Next play (playId=2, isolated Arena play with existing prior score) dispatches cleanly
		final var secondPlay = new ModLifecycleListener.ResultSnapshotEvent(
				2L, SHA_A, MD5_A, "Song A [7]", "Artist A", "Song A", "[7]", "Artist A", "",
				true, true, true, 6, 5, 8, 12, 2250, 2100, 1200, 950,
				"lr2", BMSPlayerMode.Mode.PLAY, false, true, "beatoraja.arena", false, false);
		assertTrue(runtime.dispatchResultSnapshot(null, secondPlay), "New playId=2 dispatches");
		assertEq(2, received.size(), "Listener notified for playId=2");
		assertTrue(received.get(1).hasOldScore() && received.get(1).isolated(), "Isolated + hasOldScore preserved");
		assertEq("beatoraja.arena", received.get(1).isolationOwnerModId(), "Isolation owner preserved");
		runtime.close();
	}

	private static void testAntiDoubleActivationAndSanitizedJavaAgentMatching() {
		// 1) Sanitized JAR basename extraction (#delivery #1794): strips path & =options
		assertEq("songrequest-1.2.1.jar",
				ModRuntime.extractJavaAgentJarName("-javaagent:C:\\Games\\mods\\songrequest-1.2.1.jar=token=rir_secret123"),
				"Extracts basename only, stripping Windows path and =options");
		assertEq("other.jar",
				ModRuntime.extractJavaAgentJarName("-javaagent:/opt/tools/other.jar=dataDir=/home/user/songrequest"),
				"Options containing songrequest never pollute JAR basename");
		assertEq(null, ModRuntime.extractJavaAgentJarName("-Xmx4g"), "Non-javaagent ignored");

		final String nativePropKey = ModApiVersion.NATIVE_MODS_PROPERTY;
		final String prevNativeProp = System.getProperty(nativePropKey);
		final String activePropKey = ModApiVersion.activeModPropertyKey("raja.songreq");
		final String prevActiveProp = System.getProperty(activePropKey);
		try {
			System.clearProperty(nativePropKey);
			System.clearProperty(activePropKey);

			// 2) Unrelated -javaagent with "songrequest" in =options MUST NOT false-block native mod!
			final ModMenuRegistry reg1 = new ModMenuRegistry();
			final ModRuntime rt1 = new ModRuntime();
			rt1.setJvmInputArgsProviderForTest(() -> List.of(
					"-Xmx4g",
					"-javaagent:C:\\tools\\other.jar=dataDir=C:\\users\\songrequest&secret=TOPSECRET"));
			rt1.attachHost(createHost(rt1, reg1));
			assertEq(List.of("other.jar"), rt1.getConfiguredJvmJavaAgentJarNames(), "Exposes basename only");
			assertTrue(!rt1.hasConfiguredJvmJavaAgentMatching("songrequest"), "No false match on =options");

			final AtomicInteger enableCalls1 = new AtomicInteger();
			assertTrue(rt1.registerMod(new BeatorajaMod() {
				@Override public String id() { return "raja.songreq"; }
				@Override public String name() { return "SongReq"; }
				@Override public String version() { return "2.0"; }
				@Override public List<String> conflictingJavaAgentTokens() { return List.of("songrequest"); }
				@Override public void onEnable(ModHostContext host) { enableCalls1.incrementAndGet(); }
			}, null), "Register native songreq");
			assertTrue(rt1.isModEnabled("raja.songreq"), "Enabled with unrelated -javaagent");
			assertEq(1, enableCalls1.get(), "onEnable ran once");
			assertTrue(ModRuntime.isActivePropertySet("raja.songreq"), "beatoraja.mod.active.raja.songreq=true set");
			rt1.disableMod("raja.songreq");
			assertTrue(!ModRuntime.isActivePropertySet("raja.songreq"), "Property cleared on disable");
			rt1.close();

			// 3) Conflicting -javaagent JAR basename WITHOUT -Dbeatoraja.mod.native -> blocked BEFORE onEnable,
			//    diagnostic names ONLY the JAR basename (zero paths, zero secret options)!
			final ModMenuRegistry reg2 = new ModMenuRegistry();
			final ModRuntime rt2 = new ModRuntime();
			rt2.setJvmInputArgsProviderForTest(() -> List.of(
					"-javaagent:C:\\SecretPath\\songrequest-1.2.1.jar=token=rir_super_secret"));
			rt2.attachHost(createHost(rt2, reg2));
			final AtomicInteger enableCalls2 = new AtomicInteger();
			rt2.registerMod(new BeatorajaMod() {
				@Override public String id() { return "raja.songreq"; }
				@Override public String name() { return "SongReq"; }
				@Override public String version() { return "2.0"; }
				@Override public List<String> conflictingJavaAgentTokens() { return List.of("songrequest"); }
				@Override public void onEnable(ModHostContext host) { enableCalls2.incrementAndGet(); }
			}, null);
			assertTrue(!rt2.isModEnabled("raja.songreq"), "Dual-load blocked fail-closed");
			assertEq(0, enableCalls2.get(), "onEnable MUST NOT run on dual-load conflict");
			assertTrue(!ModRuntime.isActivePropertySet("raja.songreq"), "Active property NOT set when blocked");
			final var errEntry = reg2.findById("raja.songreq");
			assertTrue(errEntry != null && errEntry.isReadOnlyError(), "Conflict recorded as diagnostic entry");
			assertTrue(errEntry.conflictOrError().contains("songrequest-1.2.1.jar"), "Diagnostic cites JAR basename");
			assertTrue(!errEntry.conflictOrError().contains("SecretPath"), "Diagnostic leaks ZERO directory paths");
			assertTrue(!errEntry.conflictOrError().contains("rir_super_secret"), "Diagnostic leaks ZERO agent options");
			rt2.close();

			// 4) With -Dbeatoraja.mod.native=raja.songreq -> native mod proceeds cleanly!
			System.setProperty(nativePropKey, "other.mod, raja.songreq");
			final ModRuntime rt3 = new ModRuntime();
			rt3.setJvmInputArgsProviderForTest(() -> List.of(
					"-javaagent:C:\\mods\\songrequest-1.2.1.jar"));
			rt3.attachHost(createHost(rt3, new ModMenuRegistry()));
			rt3.registerMod(new BeatorajaMod() {
				@Override public String id() { return "raja.songreq"; }
				@Override public String name() { return "SongReq"; }
				@Override public String version() { return "2.0"; }
				@Override public List<String> conflictingJavaAgentTokens() { return List.of("songrequest"); }
			}, null);
			assertTrue(rt3.isModEnabled("raja.songreq"), "-Dbeatoraja.mod.native allows native takeover");
			assertTrue(ModRuntime.isActivePropertySet("raja.songreq"), "Active property set under native override");
			rt3.close();
			assertTrue(!ModRuntime.isActivePropertySet("raja.songreq"), "Active property cleaned on close()");
		} finally {
			restoreSystemProperty(nativePropKey, prevNativeProp);
			restoreSystemProperty(activePropKey, prevActiveProp);
		}
	}

	private static void testWindowsHardenedDataDirectoryAndDefensiveCopies() throws Exception {
		final Path tmpMods = Files.createTempDirectory("mod-data-dir-");
		try {
			// Valid normalized lowercase path & case-alias unification
			final Path p1 = ModRuntime.resolveModDataDirectory(tmpMods, "Raja.SongReq-1_0");
			final Path p2 = ModRuntime.resolveModDataDirectory(tmpMods, "raja.songreq-1_0");
			assertTrue(p1 != null && p1.equals(p2), "Case aliases normalize to identical canonical directory");
			assertTrue(p1.startsWith(tmpMods.toAbsolutePath().normalize().resolve("config")),
					"Data directory strictly inside <modsDir>/config/");

			// Malicious, traversal, trailing-dot, and Windows reserved device names MUST return null
			for (String bad : List.of(
					"", "   ", ".", "..", "../escape", "a/b", "a\\b", ".leading", "trailing.",
					"a..b", "bad:colon", "bad*star", "bad space",
					"CON", "con", "PRN", "prn.cfg", "AUX", "NUL", "nul.mod", "CLOCK$",
					"COM1", "com9.json", "LPT1", "lpt9.dat",
					"a".repeat(65))) {
				assertEq(null, ModRuntime.resolveModDataDirectory(tmpMods, bad),
						"Invalid/reserved modId must be rejected: '" + bad + "'");
			}

			// ModHostInfo immutability
			final List<String> mutableRoots = new ArrayList<>(List.of("D:\\songs"));
			final ModHostInfo info = new ModHostInfo("1.1", ModApiVersion.HOST_CAPABILITIES, "beatoraja-e",
					"player1", "songdata.db", "table", "skin", mutableRoots, tmpMods);
			mutableRoots.add("D:\\hacked");
			assertEq(1, info.bmsRoots().size(), "ModHostInfo defensively copies bmsRoots");
			boolean immutableCaught = false;
			try {
				info.bmsRoots().add("x");
			} catch (UnsupportedOperationException expected) {
				immutableCaught = true;
			}
			assertTrue(immutableCaught, "ModHostInfo.bmsRoots() is unmodifiable");

			// onTablesReloaded delivers defensive array clone to each listener
			final ModRuntime rt = new ModRuntime();
			rt.attachHost(createHost(rt, new ModMenuRegistry()));
			rt.registerMod(simpleMod("t1", true), null);
			rt.registerMod(simpleMod("t2", true), null);
			final TableData td = new TableData();
			td.setName("Insane");
			final TableData[] original = new TableData[]{td};
			final List<String> observedNames = new ArrayList<>();
			rt.addLifecycleListener("t1", new ModLifecycleListener() {
				@Override public void onTablesReloaded(TableData[] tables) {
					observedNames.add(tables[0].getName());
					tables[0] = null; // hostile mutation of array slot
				}
			});
			rt.addLifecycleListener("t2", new ModLifecycleListener() {
				@Override public void onTablesReloaded(TableData[] tables) {
					observedNames.add(tables[0] != null ? tables[0].getName() : "CORRUPTED");
				}
			});
			rt.dispatchTablesReloaded(original);
			assertEq(List.of("Insane", "Insane"), observedNames, "Each listener receives isolated TableData[] clone");
			assertTrue(original[0] == td, "Host array untouched by listener mutation");
			rt.close();
		} finally {
			deleteRecursively(tmpMods);
		}
	}

	private static void testInactiveAndMidDispatchListenerIsolation() {
		final ModRuntime rt = new ModRuntime();
		rt.setJvmInputArgsProviderForTest(() -> List.of("-javaagent:C:\\agents\\MarkerAlpha.jar"));
		rt.attachHost(createHost(rt, new ModMenuRegistry()));

		final AtomicInteger activeTicks = new AtomicInteger();
		final AtomicInteger disabledByDefaultHits = new AtomicInteger();
		final AtomicInteger conflictBlockedHits = new AtomicInteger();
		final AtomicInteger failedOnLoadHits = new AtomicInteger();
		final AtomicInteger targetBHits = new AtomicInteger();
		final AtomicInteger replacementHits = new AtomicInteger();

		// Active mod keeps hasEnabledMods == true
		assertTrue(rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "active.mod"; }
			@Override public String name() { return "Active"; }
			@Override public String version() { return "1.0"; }
			@Override public void onEnable(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onHostTick() { activeTicks.incrementAndGet(); }
					@Override public void onSongDatabaseUpdated() {
						// Mid-dispatch disable of modB inside CopyOnWriteArrayList iteration (#delivery #1801)
						rt.disableMod("mid.victim");
					}
				});
			}
		}, null), "Register active.mod");

		// 1) Disabled-by-default mod registers listener inside onLoad -> must receive 0 events before & after unload
		assertTrue(rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "off.mod"; }
			@Override public String name() { return "Off"; }
			@Override public String version() { return "1.0"; }
			@Override public boolean enabledByDefault() { return false; }
			@Override public void onLoad(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onHostTick() { disabledByDefaultHits.incrementAndGet(); }
					@Override public void onSongDatabaseUpdated() { disabledByDefaultHits.incrementAndGet(); }
				});
			}
		}, null), "Register off.mod");

		// 2) Conflict-blocked mod registers listener inside onLoad -> blocked before onEnable -> 0 events before & after unload
		assertTrue(rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "conflict.mod"; }
			@Override public String name() { return "Conflict"; }
			@Override public String version() { return "1.0"; }
			@Override public List<String> conflictingJavaAgentTokens() { return List.of("MarkerAlpha"); }
			@Override public void onLoad(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onHostTick() { conflictBlockedHits.incrementAndGet(); }
					@Override public void onSongDatabaseUpdated() { conflictBlockedHits.incrementAndGet(); }
				});
			}
		}, null), "Register conflict.mod");
		assertTrue(!rt.isModEnabled("conflict.mod"), "conflict.mod blocked before onEnable");

		// 3) Mod whose onLoad throws AFTER registering listener -> cleaned immediately -> 0 events
		assertTrue(!rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "failing.mod"; }
			@Override public String name() { return "Failing"; }
			@Override public String version() { return "1.0"; }
			@Override public void onLoad(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onHostTick() { failedOnLoadHits.incrementAndGet(); }
				});
				throw new IllegalStateException("boom in onLoad");
			}
		}, null), "Failing onLoad returns false");

		// 4) Enabled victim mod that will be disabled mid-dispatch by active.mod's onSongDatabaseUpdated
		assertTrue(rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "mid.victim"; }
			@Override public String name() { return "Victim"; }
			@Override public String version() { return "1.0"; }
			@Override public void onEnable(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onSongDatabaseUpdated() { targetBHits.incrementAndGet(); }
				});
			}
		}, null), "Register mid.victim");

		rt.notifyHostTick();
		rt.dispatchSongDatabaseUpdated();
		assertEq(1, activeTicks.get(), "Active mod received tick");
		assertEq(0, disabledByDefaultHits.get(), "Disabled-by-default onLoad listener received 0 events");
		assertEq(0, conflictBlockedHits.get(), "Conflict-blocked onLoad listener received 0 events");
		assertEq(0, failedOnLoadHits.get(), "Failed onLoad listener received 0 events");
		assertEq(0, targetBHits.get(), "Mid-dispatch disabled mod received 0 same-round events");

		// Unloading disabled/conflict mods cleans their onLoad listeners; re-registering same ID works cleanly
		assertTrue(rt.unloadMod("off.mod"), "Unload off.mod");
		assertTrue(rt.unloadMod("conflict.mod"), "Unload conflict.mod");
		rt.notifyHostTick();
		rt.dispatchSongDatabaseUpdated();
		assertEq(0, disabledByDefaultHits.get(), "off.mod still 0 after unload");
		assertEq(0, conflictBlockedHits.get(), "conflict.mod still 0 after unload");

		assertTrue(rt.registerMod(new BeatorajaMod() {
			@Override public String id() { return "off.mod"; }
			@Override public String name() { return "Off Reborn"; }
			@Override public String version() { return "2.0"; }
			@Override public void onEnable(ModHostContext host) {
				host.addLifecycleListener(id(), new ModLifecycleListener() {
					@Override public void onHostTick() { replacementHits.incrementAndGet(); }
				});
			}
		}, null), "Re-register off.mod");
		rt.notifyHostTick();
		assertEq(1, replacementHits.get(), "Re-registered same ID receives events cleanly");
		assertEq(0, disabledByDefaultHits.get(), "Old unloaded binding stays dead");
		rt.close();
	}

	private static int probeRealBarRendererValue(Bar targetBar) throws Exception {
		try (HeadlessSelectHarness harness = new HeadlessSelectHarness()) {
			harness.barManager.setBars(null, new Bar[]{targetBar}, 0);

			final SkinHeader header = new SkinHeader();
			header.setSourceResolution(Resolution.HD);
			header.setDestinationResolution(Resolution.HD);
			final MusicSelectSkin skin = new MusicSelectSkin(header);
			skin.setCenterBar(0);
			harness.selector.setSkin(skin);

			final SkinBar skinBar = new SkinBar(0);
			final SkinImage[] onImgs = new SkinImage[SkinBar.BAR_COUNT];
			final SkinImage[] offImgs = new SkinImage[SkinBar.BAR_COUNT];
			final SkinImage centerImg = new SkinImage(new TextureRegion[]{new TextureRegion()}, 0, 0);
			centerImg.draw = true;
			centerImg.region.set(10f, 20f, 200f, 30f);
			onImgs[0] = centerImg;
			offImgs[0] = centerImg;
			skinBar.setBarImage(onImgs, offImgs);

			final BarRenderer renderer = harness.selector.getBarRender();
			renderer.prepare(skinBar, 0L);

			final Field barAreaField = BarRenderer.class.getDeclaredField("bararea");
			barAreaField.setAccessible(true);
			final Object[] areas = (Object[]) barAreaField.get(renderer);
			final Object centerArea = areas[0];
			final Field sdField = centerArea.getClass().getField("sd");
			final Field valField = centerArea.getClass().getField("value");
			sdField.setAccessible(true);
			valField.setAccessible(true);
			assertTrue(sdField.get(centerArea) == targetBar, "Center bar slot points to exact target bar instance");
			return valField.getInt(centerArea);
		}
	}

	private static final class HeadlessSelectHarness implements AutoCloseable {
		final Path tmpRoot;
		final MainController main;
		final MusicSelector selector;
		final BarManager barManager;

		HeadlessSelectHarness() throws Exception {
			this.tmpRoot = Files.createTempDirectory("mod-spi-select-");
			final Path playerDir = Files.createDirectories(tmpRoot.resolve("player"));
			Files.createDirectories(playerDir.resolve("p1"));
			final Config cfg = new Config();
			cfg.setPlayerpath(playerDir.toString());
			cfg.setPlayername("p1");
			cfg.setAudioConfig(new AudioConfig());
			final PlayerConfig pc = new PlayerConfig();
			pc.setId("p1");
			pc.setRandomSelect(false);
			final SongDatabaseAccessor emptyDb = new SongDatabaseAccessor() {
				@Override public SongData[] getSongDatas(String key, String value) { return new SongData[0]; }
				@Override public SongData[] getSongDatas(String[] hashes) { return new SongData[0]; }
				@Override public SongData[] getSongDatas(String sql, String score, String scorelog, String info) { return new SongData[0]; }
				@Override public SongData[] getSongDatasByText(String text) { return new SongData[0]; }
				@Override public bms.player.beatoraja.song.FolderData[] getFolderDatas(String key, String value) { return new bms.player.beatoraja.song.FolderData[0]; }
				@Override public void setSongDatas(SongData[] songs) {}
				@Override public void updateSongDatas(String path, String[] bmsroot, boolean updateAll, bms.player.beatoraja.song.SongInformationAccessor info) {}
			};
			this.main = new MainController(null, cfg, pc, null, true, emptyDb);
			final PlayerResource resource = new PlayerResource(null, cfg, pc);
			resource.setSongDatabase(emptyDb);
			this.selector = new TestableSelector(main, new TimerManager(), resource, emptyDb);
			this.barManager = this.selector.getBarManager();
			final Field commandsField = BarManager.class.getDeclaredField("commands");
			commandsField.setAccessible(true);
			commandsField.set(this.barManager, new Bar[0]);
			final Field coursesField = BarManager.class.getDeclaredField("courses");
			coursesField.setAccessible(true);
			final TableData emptyCourseTable = new TableData();
			emptyCourseTable.setName("COURSE");
			coursesField.set(this.barManager, new bms.player.beatoraja.select.bar.TableBar(this.selector, emptyCourseTable, null));
		}

		@Override
		public void close() {
			try {
				if (main.getPlayDataAccessor() != null) {
					main.getPlayDataAccessor().close();
				}
			} catch (Exception ignored) {
			}
			deleteRecursively(tmpRoot);
		}

		private static final class TestableSelector extends MusicSelector {
			private final SongDatabaseAccessor testDb;

			TestableSelector(MainController main, TimerManager timer, PlayerResource resource, SongDatabaseAccessor testDb) {
				super(main, timer, resource);
				this.testDb = testDb;
			}

			@Override
			public SongDatabaseAccessor getSongDatabase() {
				return testDb;
			}
		}
	}

	private static BeatorajaMod simpleMod(String id, boolean enabledByDefault) {
		return new BeatorajaMod() {
			@Override public String id() { return id; }
			@Override public String name() { return id; }
			@Override public String version() { return "1.0.0"; }
			@Override public boolean enabledByDefault() { return enabledByDefault; }
		};
	}

	private static SongData makeSong(String title, String sha256, String md5, String path) {
		final SongData s = new SongData();
		s.setTitle(title);
		s.setSha256(sha256);
		s.setMd5(md5);
		s.setPath(path);
		s.setMode(7);
		return s;
	}

	private static ModHostContext createHost(ModRuntime runtime, ModMenuRegistry registry) {
		return new ModHostContext() {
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
			@Override public boolean enterSelectBarSession(String modId, String parentTitle, Bar[] bars, int selectedIndex, ModSelectBarHandler handler) { return true; }
			@Override public boolean updateSelectBars(String modId, String parentTitle, Bar[] bars, int selectedIndex) { return true; }
			@Override public boolean exitSelectBarSession(String modId) { return true; }
			@Override public boolean isSelectBarSessionActive(String modId) { return false; }
			@Override public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) { return true; }
			@Override public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) { runtime.setActivePlayIsolationPolicy(policy); }
			@Override public void clearPlayIsolationPolicy(String ownerModId) { runtime.clearPlayIsolationPolicy(ownerModId); }
			@Override public void addLifecycleListener(String modId, ModLifecycleListener listener) { runtime.addLifecycleListener(modId, listener); }
			@Override public void removeLifecycleListener(String modId) { runtime.removeLifecycleListener(modId); }
			@Override public void postToRenderThread(String modId, Runnable task) { runtime.postToRenderThread(modId, task); }
		};
	}

	private static void restoreSystemProperty(String key, String prev) {
		if (prev == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, prev);
		}
	}

	private static void deleteRecursively(Path root) {
		try (var walk = Files.walk(root)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try { Files.deleteIfExists(p); } catch (Exception ignored) {}
			});
		} catch (Exception ignored) {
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
