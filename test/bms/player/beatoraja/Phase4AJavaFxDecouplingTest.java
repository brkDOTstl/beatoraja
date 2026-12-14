package bms.player.beatoraja;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongUtils;

/**
 * Verifies JavaFX-free game entry decoupling:
 * 1) Game-path classes (DesktopLauncher, GameLauncher, MainController, BMSResource, BarManager, StartupMonitor)
 *    contain zero bytecode references to javafx.*;
 * 2) MainLoader preserves full ABI compatibility (extends javafx.application.Application, start(Stage), static facade);
 * 3) Real sub-JVM with --limit-modules excluding all javafx.* modules executes DesktopLauncher -> GameLauncher ->
 *    GameLauncher.play() through real arg parsing, config/player/DB init & illegal-song check with zero javafx.*
 *    classloading and single-PID -javaagent preservation;
 * 4) Requesting the built-in config UI without JavaFX fails cleanly with an actionable diagnostic message.
 */
public final class Phase4AJavaFxDecouplingTest {

	private static final String NON_FX_MODULES =
			"java.base,java.desktop,java.logging,java.management,java.naming,java.sql,java.xml,jdk.unsupported";

	private Phase4AJavaFxDecouplingTest() {
	}

	public static void main(String[] args) throws Exception {
		verifyArgParsing();
		verifyZeroJavaFxBytecodeReferences();
		verifyMainLoaderAbiCompatibility();
		verifyNonJavaFxSubJvmGamePathAndAgent();
		verifyNonJavaFxSubJvmConfigUiMessage();
		System.out.println("Phase4AJavaFxDecouplingTest passed");
	}

	private static void verifyArgParsing() {
		GameLauncher.LaunchArgs empty = GameLauncher.parseArgs(new String[0]);
		check(!empty.shouldLaunchGame(true) && !empty.shouldLaunchGame(false), "empty args open config UI");

		GameLauncher.LaunchArgs gameFlag = GameLauncher.parseArgs(new String[] { "--game" });
		check(gameFlag.shouldLaunchGame(false) && gameFlag.gameRequested(), "--game launches game even without config");

		GameLauncher.LaunchArgs playFlag = GameLauncher.parseArgs(new String[] { "-s" });
		check(playFlag.mode() == BMSPlayerMode.PLAY && playFlag.shouldLaunchGame(true) && !playFlag.shouldLaunchGame(false),
				"-s launches game when config exists");

		GameLauncher.LaunchArgs auto = GameLauncher.parseArgs(new String[] { "--game", "-a", "songs/test.bms" });
		check(auto.mode() == BMSPlayerMode.AUTOPLAY && auto.bmsPath() != null && auto.shouldLaunchGame(false),
				"-a chart.bms selects AUTOPLAY");

		GameLauncher.LaunchArgs r2 = GameLauncher.parseArgs(new String[] { "--game", "-r2" });
		check(r2.mode() == BMSPlayerMode.REPLAY_2, "-r2 selects REPLAY_2");

		GameLauncher.LaunchArgs chartOnly = GameLauncher.parseArgs(new String[] { "songs/test.bms" });
		check(chartOnly.mode() == BMSPlayerMode.PLAY && chartOnly.bmsPath() != null, "chart only defaults to PLAY");
	}

	private static void verifyZeroJavaFxBytecodeReferences() throws Exception {
		String[] gameClasses = {
				"bms.player.beatoraja.DesktopLauncher",
				"bms.player.beatoraja.GameLauncher",
				"bms.player.beatoraja.MainController",
				"bms.player.beatoraja.BMSResource",
				"bms.player.beatoraja.StartupMonitor",
				"bms.player.beatoraja.select.BarManager"
		};
		for (String name : gameClasses) {
			String resource = "/" + name.replace('.', '/') + ".class";
			try (InputStream in = Phase4AJavaFxDecouplingTest.class.getResourceAsStream(resource)) {
				check(in != null, "class resource missing: " + resource);
				byte[] bytes = in.readAllBytes();
				String latin1 = new String(bytes, StandardCharsets.ISO_8859_1);
				check(!latin1.contains("javafx/"), name + " must not contain any bytecode reference to javafx/*");
				if (!"bms.player.beatoraja.DesktopLauncher".equals(name)) {
					check(!latin1.contains("bms/player/beatoraja/MainLoader"),
							name + " must not reference MainLoader (must use GameLauncher)");
				}
			}
		}
	}

	private static void verifyMainLoaderAbiCompatibility() throws Exception {
		Class<?> ml = Class.forName("bms.player.beatoraja.MainLoader");
		check("javafx.application.Application".equals(ml.getSuperclass().getName()),
				"MainLoader must still extend javafx.application.Application");
		Method startMethod = ml.getMethod("start", Class.forName("javafx.stage.Stage"));
		check(startMethod != null, "MainLoader must still declare public start(javafx.stage.Stage)");

		// Verify static delegation parity
		check(MainLoader.effectiveForegroundFps(true, 120, 120) == GameLauncher.effectiveForegroundFps(true, 120, 120),
				"MainLoader.effectiveForegroundFps delegates to GameLauncher");
		GameLauncher.clearIllegalSongsForTest();
		MainLoader.putIllegalSong("0".repeat(64));
		check(GameLauncher.getIllegalSongCount() == 1 && MainLoader.getIllegalSongCount() == 1,
				"MainLoader illegal song state delegates to GameLauncher");
		GameLauncher.clearIllegalSongsForTest();
	}

	private static void verifyNonJavaFxSubJvmGamePathAndAgent() throws Exception {
		Path work = Files.createTempDirectory("phase4a-nonfx-game-");
		try {
			// Minimal config_sys.json + player config + songdata.db containing 1 known illegal song hash
			// so real DesktopLauncher -> GameLauncher.launchFromEntry -> GameLauncher.play() runs through
			// arg parsing, logger init, IRConnectionManager, Config.read, PlayerConfig, SQLiteSongDatabaseAccessor,
			// IRStartup, and detectIllegalSongs(), then exits cleanly with exitCode=1 before opening a GLFW window.
			Files.createDirectories(work.resolve("player").resolve("default"));

			// Write minimal valid config_sys.json & config_player.json
			Files.writeString(work.resolve("config_sys.json"),
					"{\"playername\":\"default\",\"songpath\":\"songdata.db\",\"playerpath\":\"player\","
							+ "\"bmsroot\":[],\"updatesong\":false,\"useDiscordRPC\":false,\"enableHttp\":false,\"enableIpfs\":false}",
					StandardCharsets.UTF_8);
			Files.writeString(work.resolve("player").resolve("default").resolve("config_player.json"),
					"{\"id\":\"default\",\"name\":\"default\",\"irconfig\":[]}",
					StandardCharsets.UTF_8);

			check(SongUtils.illegalsongs.length > 0, "expected built-in illegal song hash");
			String illegalSha = SongUtils.illegalsongs[0];
			SQLiteSongDatabaseAccessor db = new SQLiteSongDatabaseAccessor(work.resolve("songdata.db").toString(), new String[0]);
			try {
				SongData s = new SongData();
				s.setSha256(illegalSha);
				s.setMd5(illegalSha.substring(0, 32));
				s.setTitle("Illegal Fixture");
				s.setPath("songs/illegal.bms");
				s.setFolder("f");
				s.setParent("p");
				s.setMode(7);
				db.setSongDatas(new SongData[] { s });
			} finally {
				db.close();
			}

			Path agentJar = buildMarkerAgentJar(work);

			String mainCp = mainOnlyClasspath();
			List<String> cmd = new ArrayList<>();
			cmd.add(javaExe());
			cmd.add("--limit-modules");
			cmd.add(NON_FX_MODULES);
			cmd.add("-javaagent:" + agentJar.toAbsolutePath());
			cmd.add("-Dbeatoraja.gameProcess=true");
			cmd.add("-verbose:class");
			cmd.add("-cp");
			cmd.add(mainCp);
			cmd.add("bms.player.beatoraja.DesktopLauncher");
			cmd.add("--game");
			cmd.add("-s");

			ProcessResult res = runProcess(cmd, work);
			String combined = res.stdout + "\n" + res.stderr;
			List<String> loadedClasses = new ArrayList<>();
			List<String> appLines = new ArrayList<>();
			for (String line : combined.split("\\R")) {
				if (line.contains("[class,load]")) {
					loadedClasses.add(line);
				} else {
					appLines.add(line);
				}
			}
			String loadedText = String.join("\n", loadedClasses);
			String appText = String.join("\n", appLines);

			check(res.exitCode == 1, "expected clean illegal-song exit=1, got " + res.exitCode + "\n" + tail(appText));
			check(appText.contains("MARKER_AGENT_LOADED_PID="), "test -javaagent must execute in game JVM\n" + tail(appText));
			check(loadedText.contains("bms.player.beatoraja.GameLauncher"),
					"GameLauncher must execute inside the --limit-modules JVM (no IR re-exec)\n" + tail(appText));
			check(appText.contains("This Application detects 1 illegal BMS songs"),
					"must reach real GameLauncher.play() illegal-song boundary\n" + tail(appText));
			check(!loadedText.contains(" javafx.") && !appText.contains("javafx.application.Application"),
					"javafx.* must NOT be loaded on --game path\n" + tail(appText));
			check(!loadedText.contains("bms.player.beatoraja.MainLoader"),
					"MainLoader must NOT be loaded on --game path\n" + tail(appText));
			check(!appText.contains("NoClassDefFoundError") && !appText.contains("LinkageError")
					&& !appText.contains("Exception in thread"),
					"no LinkageError/NoClassDefFoundError/uncaught exception allowed on --game path\n" + tail(appText));

			// Also verify javafx.application.Application is genuinely absent under NON_FX_MODULES
			List<String> probeCmd = List.of(javaExe(), "--limit-modules", NON_FX_MODULES,
					"-cp", System.getProperty("java.class.path"),
					"bms.player.beatoraja.Phase4AJavaFxDecouplingTest$JavaFxAbsenceProbe");
			ProcessResult probe = runProcess(probeCmd, work);
			check(probe.exitCode == 0 && probe.stdout.contains("JAVAFX_ABSENT_CONFIRMED"),
					"probe must confirm javafx is excluded by --limit-modules: " + probe.stdout + probe.stderr);
		} finally {
			deleteRecursively(work);
		}
	}

	private static void verifyNonJavaFxSubJvmConfigUiMessage() throws Exception {
		Path work = Files.createTempDirectory("phase4a-nonfx-config-");
		try {
			List<String> cmd = List.of(
					javaExe(),
					"--limit-modules", NON_FX_MODULES,
					"-cp", mainOnlyClasspath(),
					"bms.player.beatoraja.DesktopLauncher");
			ProcessResult res = runProcess(cmd, work);
			String combined = res.stdout + "\n" + res.stderr;
			check(res.exitCode == 1, "config UI without JavaFX should exit 1, got " + res.exitCode + "\n" + tail(combined));
			check(combined.contains("JavaFX runtime is unavailable"),
					"config UI without JavaFX must emit actionable diagnostic message:\n" + tail(combined));
		} finally {
			deleteRecursively(work);
		}
	}

	private static String mainOnlyClasspath() {
		String cp = System.getProperty("java.class.path", "");
		List<String> kept = new ArrayList<>();
		for (String entry : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
			String norm = entry.replace('\\', '/');
			if (norm.endsWith("/classes/java/test") || norm.endsWith("/resources/test")) {
				continue;
			}
			kept.add(entry);
		}
		return String.join(File.pathSeparator, kept);
	}

	public static final class JavaFxAbsenceProbe {
		public static void main(String[] args) {
			try {
				Class.forName("javafx.application.Application");
				System.err.println("UNEXPECTED: javafx.application.Application was present");
				System.exit(2);
			} catch (ClassNotFoundException expected) {
				System.out.println("JAVAFX_ABSENT_CONFIRMED");
			}
		}
	}

	private static Path buildMarkerAgentJar(Path work) throws Exception {
		Path srcDir = work.resolve("agent-src");
		Path clsDir = work.resolve("agent-cls");
		Files.createDirectories(srcDir);
		Files.createDirectories(clsDir);
		Path src = srcDir.resolve("MarkerAgent.java");
		Files.writeString(src,
				"public final class MarkerAgent {\n"
						+ "  public static void premain(String args) {\n"
						+ "    System.out.println(\"MARKER_AGENT_LOADED_PID=\" + ProcessHandle.current().pid());\n"
						+ "  }\n"
						+ "}\n",
				StandardCharsets.UTF_8);
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		check(compiler != null, "JDK compiler required to build marker agent");
		int rc = compiler.run(null, null, null, "-d", clsDir.toString(), src.toString());
		check(rc == 0, "marker agent compile failed");

		Path jarPath = work.resolve("marker-agent.jar");
		Manifest manifest = new Manifest();
		manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
		manifest.getMainAttributes().putValue("Premain-Class", "MarkerAgent");
		try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath), manifest)) {
			jos.putNextEntry(new JarEntry("MarkerAgent.class"));
			jos.write(Files.readAllBytes(clsDir.resolve("MarkerAgent.class")));
			jos.closeEntry();
		}
		return jarPath;
	}

	private static String javaExe() {
		return Path.of(System.getProperty("java.home"), "bin",
				System.getProperty("os.name", "").startsWith("Windows") ? "java.exe" : "java").toString();
	}

	private record ProcessResult(int exitCode, String stdout, String stderr) { }

	private static ProcessResult runProcess(List<String> cmd, Path cwd) throws Exception {
		Process p = new ProcessBuilder(cmd).directory(cwd.toFile()).start();
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		Thread tOut = new Thread(() -> drain(p.getInputStream(), outBuf));
		Thread tErr = new Thread(() -> drain(p.getErrorStream(), errBuf));
		tOut.start();
		tErr.start();
		boolean finished = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
		if (!finished) {
			p.destroyForcibly();
			throw new AssertionError("Sub-JVM timed out: " + cmd);
		}
		tOut.join(2000);
		tErr.join(2000);
		return new ProcessResult(p.exitValue(),
				outBuf.toString(StandardCharsets.UTF_8),
				errBuf.toString(StandardCharsets.UTF_8));
	}

	private static void drain(InputStream in, ByteArrayOutputStream out) {
		try {
			in.transferTo(out);
		} catch (IOException ignored) {
		}
	}

	private static String tail(String text) {
		return text.length() > 2000 ? text.substring(text.length() - 2000) : text;
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			List<Path> paths = stream.sorted((a, b) -> b.compareTo(a)).toList();
			for (Path p : paths) {
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
