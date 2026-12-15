package bms.player.beatoraja.build;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** Exercise the actual archive, without a system JRE fallback, a display, or player data. */
public final class Phase5BPortableDistTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");
    private static final String ENTRY = "bms.player.beatoraja.DesktopLauncher";
    private static final Set<String> NON_FX_ROOTS = Set.of("java.base", "java.desktop", "java.instrument",
            "java.logging", "java.management", "java.naming", "java.net.http", "java.prefs", "java.scripting",
            "java.sql", "java.xml", "jdk.charsets", "jdk.crypto.ec", "jdk.httpserver", "jdk.jfr", "jdk.localedata",
            "jdk.management", "jdk.unsupported");
    private static final Set<String> REQUIRED_JAVAFX_MODULES = Set.of(
            "javafx.base", "javafx.graphics", "javafx.controls", "javafx.fxml",
            "javafx.media", "javafx.swing", "javafx.web");
    private static final Set<String> ROOTS = Set.of("java.base", "java.desktop", "java.instrument", "java.logging",
            "java.management", "java.naming", "java.net.http", "java.prefs", "java.scripting", "java.sql",
            "java.xml", "jdk.charsets", "jdk.crypto.ec", "jdk.httpserver", "jdk.jfr", "jdk.localedata",
            "jdk.management", "jdk.unsupported",
            "javafx.controls", "javafx.fxml", "javafx.media", "javafx.swing", "javafx.web");

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("ZIP and optional launcher path required");
        Path archive = Path.of(args[0]);
        String name = archive.getFileName().toString();
        check(name.matches("beatoraja-perf-[^/\\\\]+-portable\\.zip"), "Unexpected ZIP name " + name);
        String version = name.substring("beatoraja-perf-".length(), name.length() - "-portable.zip".length());
        Path temp = Files.createTempDirectory("beatoraja portable smoke ").toRealPath();
        try {
            Path root = temp.resolve(name.substring(0, name.length() - 4));
            extract(archive, root);
            verifyLayout(root, version, args.length == 2 ? Path.of(args[1]) : null);
            Path java = root.resolve(WINDOWS ? "runtime/bin/java.exe" : "runtime/bin/java");
            check(Files.isRegularFile(java), "Missing bundled java");
            // java.util.zip does not restore POSIX execution bits.
            if (!WINDOWS) check(java.toFile().setExecutable(true, true), "Cannot run extracted java");
            var modules = new HashSet<String>();
            for (String line : run(root, java, 0, "--list-modules").lines().toList()) {
                if (line.matches("[A-Za-z0-9_.]+(@.*)?")) modules.add(line.split("@", 2)[0]);
            }
            check(modules.containsAll(ROOTS), "Missing Java modules: " + modules);
            check(modules.contains("jdk.httpserver"), "Missing jdk.httpserver in portable runtime: " + modules);
            check(modules.containsAll(REQUIRED_JAVAFX_MODULES),
                    "Missing required JavaFX modules in portable runtime: " + modules);
            long javafxCount = modules.stream().filter(s -> s.startsWith("javafx.")).count();

            // Only this one standalone capability probe runs outside the production classpath.
            Path probe = temp.resolve("capabilities");
            String className = PortableRuntimeCapabilities.class.getName();
            String resource = className.replace('.', '/') + ".class";
            try (var bytes = Phase5BPortableDistTest.class.getResourceAsStream("/" + resource)) {
                Path target = probe.resolve(resource);
                Files.createDirectories(target.getParent());
                Files.copy(Objects.requireNonNull(bytes), target);
            }
            check(run(root, java, 0, "-cp", probe.toString(), className)
                    .contains("CHARSETS-JFR-HTTPSERVER-JAVAFX-OK"),
                    "Portable charset/JFR/HttpServer/JavaFX probe failed");
            check(run(root, java, 0, "-cp", probe + File.pathSeparator + "lib/*", className, "--check-entry")
                    .contains("ENTRY-READINESS-OK"),
                    "Portable DesktopLauncher/MainLoader readiness probe failed");
            verifyClean(root);

            String nativeLog = run(root, java, 0, "-cp", "lib/*", ENTRY, "--runtime-smoke");
            check(nativeLog.contains("Native probe failures=0"), "Packaged native probe failed: " + nativeLog);
            verifyClean(root);
            String nonFxModuleLimit = String.join(",", NON_FX_ROOTS);
            String config = run(root, java, 1, "--limit-modules", nonFxModuleLimit, "-cp", "lib/*", ENTRY);
            check(config.contains("--game") && config.contains("-s when config_sys.json exists"),
                    "Missing direct-game guidance when JavaFX is excluded: " + config);
            verifyClean(root);
            System.out.printf("Phase5BPortableDistTest passed: roots=%d modules=%d javafx=%d webkit=OK launcher=%s "
                    + "nativeFailures=0 entryReady=OK configFallbackExit=1 charsets=OK JFR=OK httpserver=OK%n",
                    ROOTS.size(), modules.size(), javafxCount, args.length == 2);
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void extract(Path archive, Path root) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                check(!name.contains("\\") && name.startsWith(root.getFileName() + "/")
                        && !name.contains("/../") && !name.contains(":"), "Invalid archive entry " + name);
                Path target = root.getParent().resolve(name).normalize();
                check(target.startsWith(root), "Path outside package " + name);
                if (entry.isDirectory()) Files.createDirectories(target);
                else {
                    Files.createDirectories(target.getParent());
                    try (var bytes = zip.getInputStream(entry)) { Files.copy(bytes, target); }
                }
            }
        }
    }

    private static void verifyLayout(Path root, String version, Path expectedLauncher) throws Exception {
        verifyClean(root);
        for (String path : List.of("folder/default.json", "portable.flag", "beatoraja-portable.bat",
                "lib/beatoraja-" + version + ".jar", "runtime/release", "runtime/lib/modules",
                "natives/jportaudio_x64.dll", "skin/default/select.json", "font/VL-Gothic-Regular.ttf")) {
            check(Files.isRegularFile(root.resolve(path)), "Missing " + path);
        }
        String webkitNative = WINDOWS ? "runtime/bin/jfxwebkit.dll"
                : MAC ? "runtime/lib/libjfxwebkit.dylib" : "runtime/lib/libjfxwebkit.so";
        check(Files.isRegularFile(root.resolve(webkitNative)), "Missing " + webkitNative);
        try (var table = Files.list(root.resolve("table"))) {
            check(table.findAny().isEmpty(), "Expected an empty table directory");
        }
        String script = Files.readString(root.resolve("beatoraja-portable.bat"), StandardCharsets.US_ASCII);
        for (String token : List.of("%~dp0runtime\\bin\\java.exe", "PATH=%~dp0natives;%PATH%",
                "-Dbeatoraja.gameProcess=true", "-Djava.library.path=.;natives", ENTRY + " --game %*")) {
            check(script.contains(token), "Missing portable start option " + token);
        }
        Path launcher = root.resolve("RajaLauncher.exe");
        if (expectedLauncher == null) check(!Files.exists(launcher), "Stale launcher copied from an earlier build");
        else check(MessageDigest.isEqual(hash(launcher), hash(expectedLauncher)), "RajaLauncher.exe checksum mismatch");
    }

    private static void verifyClean(Path root) {
        for (String path : List.of("config_sys.json", "config.json", "launcher_data.json", "songdata.db",
                "songinfo.db", "player", "test", "audio-test", "build-gradle")) {
            check(!Files.exists(root.resolve(path)), "Private or test data in portable root: " + path);
        }
    }

    private static byte[] hash(Path file) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(file), sha)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return sha.digest();
    }

    private static String run(Path root, Path java, int expected, String... args) throws Exception {
        var command = new ArrayList<>(List.of(java.toString(), "-Dfile.encoding=UTF-8",
                "-Djava.awt.headless=true", "-Djava.library.path=./natives"));
        Collections.addAll(command, args);
        Path log = Files.createTempFile(root.getParent(), "runtime-", ".log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        if (WINDOWS) {
            var env = builder.environment();
            env.put("PATH", root.resolve("natives") + ";" + env.getOrDefault("PATH", ""));
        }
        Process child = builder.start();
        try {
            check(child.waitFor(65, TimeUnit.SECONDS), "Portable process timed out " + command);
            String text = Files.readString(log, StandardCharsets.UTF_8);
            check(child.exitValue() == expected, "Unexpected exit " + child.exitValue() + " for " + command + "\n" + text);
            return text;
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}

/** Copied to a separate directory, never to the release ZIP. */
final class PortableRuntimeCapabilities {
    public static void main(String[] args) throws Exception {
        if (!Charset.forName("MS932").newEncoder().canEncode("\u697d\u66f2")
                || !Charset.forName("EUC-KR").newEncoder().canEncode("\ub178\ub798")) {
            throw new AssertionError("Missing legacy BMS charset");
        }
        try (var recording = new jdk.jfr.Recording()) {
            recording.setToDisk(false);
            recording.start();
            recording.stop();
        }
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            if (server.getAddress().getPort() <= 0) {
                throw new AssertionError("Expected ephemeral loopback port");
            }
        } finally {
            server.stop(0);
        }
        var expectedFxClasses = Map.of(
                "javafx.base", "javafx.beans.property.SimpleStringProperty",
                "javafx.graphics", "javafx.application.Application",
                "javafx.controls", "javafx.scene.control.Control",
                "javafx.fxml", "javafx.fxml.FXMLLoader",
                "javafx.media", "javafx.scene.media.Media",
                "javafx.swing", "javafx.embed.swing.JFXPanel",
                "javafx.web", "javafx.scene.web.WebView"
        );
        ClassLoader cl = PortableRuntimeCapabilities.class.getClassLoader();
        for (var entry : expectedFxClasses.entrySet()) {
            ModuleLayer.boot().findModule(entry.getKey())
                    .orElseThrow(() -> new AssertionError("Missing JavaFX module " + entry.getKey()));
            Class<?> cls = Class.forName(entry.getValue(), false, cl);
            if (!entry.getKey().equals(cls.getModule().getName())) {
                throw new AssertionError("Unexpected module for " + entry.getValue() + ": " + cls.getModule());
            }
            cls.getDeclaredMethods();
        }
        Class.forName("javafx.scene.web.WebEngine", false, cl).getDeclaredMethods();
        if (args.length > 0 && "--check-entry".equals(args[0])) {
            Class<?> desktop = Class.forName("bms.player.beatoraja.DesktopLauncher", false, cl);
            desktop.getMethod("main", String[].class);
            Class<?> mainLoader = Class.forName("bms.player.beatoraja.MainLoader", false, cl);
            Class<?> appClass = Class.forName("javafx.application.Application", false, cl);
            if (mainLoader.getSuperclass() != appClass) {
                throw new AssertionError("MainLoader must extend javafx.application.Application: "
                        + mainLoader.getSuperclass());
            }
            mainLoader.getMethod("main", String[].class);
            mainLoader.getDeclaredMethod("launchConfigUi", String[].class);
            mainLoader.getMethod("start", Class.forName("javafx.stage.Stage", false, cl));
            Class.forName("bms.player.beatoraja.launcher.PlayConfigurationView", false, cl).getDeclaredMethods();
            if (mainLoader.getResource("/bms/player/beatoraja/launcher/PlayConfigurationView.fxml") == null) {
                throw new AssertionError("Missing PlayConfigurationView.fxml");
            }
            if (ResourceBundle.getBundle("resources.UIResources") == null) {
                throw new AssertionError("Missing resources.UIResources");
            }
            System.out.println("ENTRY-READINESS-OK");
            return;
        }
        System.out.println("CHARSETS-JFR-HTTPSERVER-JAVAFX-OK");
    }
}
