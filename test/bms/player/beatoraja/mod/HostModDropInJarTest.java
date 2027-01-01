package bms.player.beatoraja.mod;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import com.badlogic.gdx.graphics.Color;

import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.menu.ModMenuRegistry;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Pure core-classpath drop-in verification for standalone external mod JARs (ZERO {@code arenaMod.output}
 * on the parent JVM classpath!).
 * <p>
 * Proves:
 * <ol>
 *   <li>Core {@code beatoraja.jar} contains ZERO Arena classes, resources, SPI providers, or empty {@code arena/} directories.</li>
 *   <li>External {@code beatoraja-arena-mod.jar} is instantiated strictly by {@link ModJarLoader}'s child
 *       {@code URLClassLoader} (NOT the parent application classloader).</li>
 *   <li>3x enable/disable toggle via {@link ModMenuRegistry} works cleanly, blocks actions when disabled,
 *       and closing {@link ModRuntime} releases Windows file locks so the JAR can be moved/deleted immediately.</li>
 *   <li>Restarting with an empty {@code mods/} directory leaves core 100% clean (0 mods registered).</li>
 * </ol>
 */
public final class HostModDropInJarTest {

	public static void main(String[] args) throws Exception {
		final String coreJar = System.getProperty("beatoraja.core.jar", "");
		final String modJar = System.getProperty("beatoraja.arenaMod.jar", "");
		assertTrue(!coreJar.isBlank() && Files.isRegularFile(Path.of(coreJar)), "beatoraja.core.jar required");
		assertTrue(!modJar.isBlank() && Files.isRegularFile(Path.of(modJar)), "beatoraja.arenaMod.jar required");

		// 1) Prove parent classpath does NOT contain ArenaMod at all!
		boolean parentHasArena = true;
		try {
			Class.forName("bms.player.beatoraja.mod.arena.ArenaMod", false, HostModDropInJarTest.class.getClassLoader());
		} catch (ClassNotFoundException expected) {
			parentHasArena = false;
		}
		assertTrue(!parentHasArena, "Parent JVM classpath MUST NOT contain ArenaMod (proving true child URLClassLoader drop-in)");

		// 2) Core JAR audit: 0 Arena classes, 0 Arena SPI providers, 0 empty arena/ entries,
		//    AND exact Phase B MANIFEST.MF Beatoraja-Mod-Api-Version / Beatoraja-Mod-Capabilities match!
		try (JarFile jf = new JarFile(coreJar)) {
			final Manifest manifest = jf.getManifest();
			assertTrue(manifest != null, "Core JAR must contain MANIFEST.MF");
			final Attributes mainAttrs = manifest.getMainAttributes();
			assertEq(ModApiVersion.CURRENT,
					mainAttrs.getValue(ModApiVersion.MANIFEST_API_VERSION_HEADER),
					"Core JAR Beatoraja-Mod-Api-Version must match ModApiVersion.CURRENT");
			assertEq(ModApiVersion.hostCapabilitiesHeader(),
					mainAttrs.getValue(ModApiVersion.MANIFEST_CAPABILITIES_HEADER),
					"Core JAR Beatoraja-Mod-Capabilities must match ModApiVersion.hostCapabilitiesHeader()");
			final Enumeration<JarEntry> entries = jf.entries();
			while (entries.hasMoreElements()) {
				final String name = entries.nextElement().getName();
				assertTrue(!name.contains("/arena/"), "Core JAR must not contain any /arena/ entry: " + name);
				assertTrue(!name.endsWith("bms.player.beatoraja.mod.BeatorajaMod"),
						"Core JAR must not contain a hardcoded BeatorajaMod SPI provider: " + name);
			}
		}

		// 3) Drop external JAR into isolated temp mods/ directory & load strictly via child URLClassLoader
		final Path tmpDir = Files.createTempDirectory("host-mod-dropin-");
		final Path copiedJar = tmpDir.resolve("beatoraja-arena-mod.jar");
		final Path movedJar = tmpDir.resolve("beatoraja-arena-mod.moved.jar");
		try {
			Files.copy(Path.of(modJar), copiedJar, StandardCopyOption.REPLACE_EXISTING);

			// Verify ModJarLoader directly instantiates from child URLClassLoader
			final var loaded = ModJarLoader.discoverAndLoad(tmpDir);
			assertEq(1, loaded.size(), "Discovered 1 JAR");
			assertTrue(!loaded.get(0).failed(), "Loaded without error: " + loaded.get(0).errorMessage());
			assertEq(1, loaded.get(0).mods().size(), "Discovered 1 BeatorajaMod provider");
			final BeatorajaMod provider = loaded.get(0).mods().get(0);
			assertTrue(provider.getClass().getClassLoader() != MainController.class.getClassLoader(),
					"Provider MUST be loaded by child URLClassLoader, NOT parent loader");
			assertEq("beatoraja.arena", provider.id(), "Discovered ArenaMod id");
			loaded.get(0).close();

			// Full ModRuntime lifecycle + 3x menu toggle + blocked action while disabled + unload
			final ModMenuRegistry registry = new ModMenuRegistry();
			final ModRuntime runtime = new ModRuntime();
			runtime.attachHost(createHost(runtime, registry));
			assertEq(1, runtime.loadFromDirectory(tmpDir), "ModRuntime loaded 1 drop-in mod");

			final ModMenuRegistry.RegisteredMod reg = registry.findById("beatoraja.arena");
			assertTrue(reg != null && !reg.isReadOnlyError(), "Bridged into ModMenuRegistry");
			for (int cycle = 0; cycle < 3; cycle++) {
				assertTrue(ModMenuRegistry.safeApplyValue(reg, ModRuntime.MOD_ENABLED_KEY, false, "r0").ok(), "Disable cycle " + cycle);
				assertTrue(!runtime.isModEnabled("beatoraja.arena"), "Disabled in cycle " + cycle);
				final var blocked = ModMenuRegistry.safeTriggerAction(reg, "arena.openHub", "r0");
				assertTrue(!blocked.ok(), "Action blocked while disabled in cycle " + cycle);
				assertTrue(ModMenuRegistry.safeApplyValue(reg, ModRuntime.MOD_ENABLED_KEY, true, "r0").ok(), "Enable cycle " + cycle);
				assertTrue(runtime.isModEnabled("beatoraja.arena"), "Enabled in cycle " + cycle);
			}
			runtime.close();

			// Windows file-lock release verification: move & delete MUST succeed immediately after close()!
			Files.move(copiedJar, movedJar, StandardCopyOption.REPLACE_EXISTING);
			Files.delete(movedJar);

			// Restart with empty mods/ directory -> 0 mods registered
			final ModMenuRegistry cleanReg = new ModMenuRegistry();
			final ModRuntime cleanRuntime = new ModRuntime();
			cleanRuntime.attachHost(createHost(cleanRuntime, cleanReg));
			assertEq(0, cleanRuntime.loadFromDirectory(tmpDir), "Empty mods/ dir loads 0 mods");
			assertTrue(!cleanRuntime.hasEnabledMods(), "No enabled mods on clean restart");
			assertTrue(cleanReg.findById("beatoraja.arena") == null, "Zero Arena entries when uninstalled");
			cleanRuntime.close();

			// 4) Phase B Manifest fail-closed compatibility matrix with real compiled external JARs:
			//    valid 1.0 & 1.1 load; explicit blank / malformed / 2.0 / 0.9 / 1.2 / 1.10 rejected
			//    BEFORE ServiceLoader instantiation (zero static init, zero Windows lock, good neighbor still loads).
			verifyExternalManifestCompatibilityJars(tmpDir);
		} finally {
			try (var walk = Files.walk(tmpDir)) {
				walk.sorted(Comparator.reverseOrder()).forEach(p -> {
					try { Files.deleteIfExists(p); } catch (Exception ignored) {}
				});
			}
		}
		System.out.println("HostModDropInJarTest PASS (strict child URLClassLoader drop-in, Manifest 1.1 fail-closed, 0 parent Arena, Windows unlock OK)");
	}

	private static void verifyExternalManifestCompatibilityJars(Path tmpRoot) throws Exception {
		final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertTrue(compiler != null, "JDK javac compiler required for external JAR compatibility test");

		final Path workDir = Files.createTempDirectory(tmpRoot, "manifest-compat-");
		final Path modsDir = Files.createDirectory(workDir.resolve("mods"));
		final Path markerDir = Files.createDirectory(workDir.resolve("markers"));

		// Build 2 compatible JARs (1.0 and 1.1) and 6 incompatible JARs (blank, malformed, 0.9, 2.0, 1.2, 1.10)
		buildProbeModJar(compiler, workDir, modsDir.resolve("01-good-1_0.jar"), "ext.good10", "Good10Mod", "1.0", markerDir.resolve("good10.flag"));
		buildProbeModJar(compiler, workDir, modsDir.resolve("02-good-1_1.jar"), "ext.good11", "Good11Mod", "1.1", markerDir.resolve("good11.flag"));
		final Path badBlank = buildProbeModJar(compiler, workDir, modsDir.resolve("03-bad-blank.jar"), "ext.badblank", "BadBlankMod", "   ", markerDir.resolve("badblank.flag"));
		final Path badMalformed = buildProbeModJar(compiler, workDir, modsDir.resolve("04-bad-malformed.jar"), "ext.badmal", "BadMalMod", "1.1.0", markerDir.resolve("badmal.flag"));
		final Path badMajorOld = buildProbeModJar(compiler, workDir, modsDir.resolve("05-bad-0_9.jar"), "ext.bad09", "Bad09Mod", "0.9", markerDir.resolve("bad09.flag"));
		final Path badMajorNew = buildProbeModJar(compiler, workDir, modsDir.resolve("06-bad-2_0.jar"), "ext.bad20", "Bad20Mod", "2.0", markerDir.resolve("bad20.flag"));
		final Path badMinor12 = buildProbeModJar(compiler, workDir, modsDir.resolve("07-bad-1_2.jar"), "ext.bad12", "Bad12Mod", "1.2", markerDir.resolve("bad12.flag"));
		final Path badMinor110 = buildProbeModJar(compiler, workDir, modsDir.resolve("08-bad-1_10.jar"), "ext.bad110", "Bad110Mod", "1.10", markerDir.resolve("bad110.flag"));

		final ModMenuRegistry registry = new ModMenuRegistry();
		final ModRuntime runtime = new ModRuntime();
		runtime.attachHost(createHost(runtime, registry));

		final int registered = runtime.loadFromDirectory(modsDir);
		assertEq(2, registered, "Exactly the 2 compatible JARs (1.0 & 1.1) load despite 6 incompatible siblings");
		assertTrue(runtime.isModEnabled("ext.good10"), "1.0 mod enabled");
		assertTrue(runtime.isModEnabled("ext.good11"), "1.1 mod enabled");
		assertTrue(Files.exists(markerDir.resolve("good10.flag")), "1.0 mod class loaded & initialized");
		assertTrue(Files.exists(markerDir.resolve("good11.flag")), "1.1 mod class loaded & initialized");

		// Prove ZERO static initializer ran for any rejected JAR
		for (String badFlag : List.of("badblank.flag", "badmal.flag", "bad09.flag", "bad20.flag", "bad12.flag", "bad110.flag")) {
			assertTrue(!Files.exists(markerDir.resolve(badFlag)), "Rejected JAR must NEVER run static init: " + badFlag);
		}
		// Prove read-only diagnostic error entries exist for rejected JARs
		for (Path badJar : List.of(badBlank, badMalformed, badMajorOld, badMajorNew, badMinor12, badMinor110)) {
			final String errId = "broken:" + badJar.getFileName();
			final var errEntry = registry.findById(errId);
			assertTrue(errEntry != null && errEntry.isReadOnlyError(), "Rejected JAR recorded fail-closed: " + errId);
			// Prove ZERO Windows file lock even WHILE runtime is still open!
			final Path moved = badJar.resolveSibling(badJar.getFileName() + ".unlocked");
			Files.move(badJar, moved, StandardCopyOption.REPLACE_EXISTING);
			Files.delete(moved);
		}
		runtime.close();
	}

	private static Path buildProbeModJar(
			JavaCompiler compiler,
			Path workDir,
			Path targetJar,
			String modId,
			String className,
			String manifestApiVersion,
			Path initMarkerFile) throws Exception {
		final Path srcDir = Files.createTempDirectory(workDir, "src-" + className + "-");
		final Path classesDir = Files.createTempDirectory(workDir, "cls-" + className + "-");
		final String pkg = "ext.probe." + className.toLowerCase(java.util.Locale.ROOT);
		final Path pkgDir = Files.createDirectories(srcDir.resolve(pkg.replace('.', '/')));
		final String escapedMarker = initMarkerFile.toAbsolutePath().toString().replace("\\", "\\\\");
		final String src = "package " + pkg + ";\n"
				+ "import java.nio.file.*;\n"
				+ "import bms.player.beatoraja.mod.*;\n"
				+ "public final class " + className + " implements BeatorajaMod {\n"
				+ "  static {\n"
				+ "    try { Files.writeString(Path.of(\"" + escapedMarker + "\"), \"init\"); } catch (Exception ignored) {}\n"
				+ "  }\n"
				+ "  @Override public String id() { return \"" + modId + "\"; }\n"
				+ "  @Override public String name() { return \"" + className + "\"; }\n"
				+ "  @Override public String version() { return \"1.0.0\"; }\n"
				+ "}\n";
		final Path javaFile = pkgDir.resolve(className + ".java");
		Files.writeString(javaFile, src, StandardCharsets.UTF_8);

		final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		final int rc = compiler.run(null, null, errBuf,
				"-cp", System.getProperty("java.class.path"),
				"-d", classesDir.toString(),
				javaFile.toString());
		assertEq(0, rc, "Compile probe mod " + className + " failed: " + errBuf.toString(StandardCharsets.UTF_8));

		final Manifest mf = new Manifest();
		mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
		if (manifestApiVersion != null) {
			mf.getMainAttributes().putValue(ModApiVersion.MANIFEST_API_VERSION_HEADER, manifestApiVersion);
		}
		try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(targetJar), mf)) {
			final String entryPath = pkg.replace('.', '/') + "/" + className + ".class";
			jos.putNextEntry(new JarEntry(entryPath));
			jos.write(Files.readAllBytes(classesDir.resolve(entryPath)));
			jos.closeEntry();

			jos.putNextEntry(new JarEntry("META-INF/services/" + BeatorajaMod.class.getName()));
			jos.write((pkg + "." + className + "\n").getBytes(StandardCharsets.UTF_8));
			jos.closeEntry();
		}
		return targetJar;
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

	private static void assertTrue(boolean cond, String msg) {
		if (!cond) throw new AssertionError("Assertion failed: " + msg);
	}

	private static void assertEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
		}
	}
}
