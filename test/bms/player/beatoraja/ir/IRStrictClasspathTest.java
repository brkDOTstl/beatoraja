package bms.player.beatoraja.ir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.ToolProvider;

import bms.build.FatJarContent;

/**
 * Headless regression tests for the strict explicit IR plugin classpath contract:
 * 1) IRProcessSupport.classpaths(..., explicit):
 *    - explicit=false preserves legacy ir/*.jar scanning & parent -cp plugin extraction;
 *    - explicit=true + "" returns 0 plugins even when ir/*.jar exists on disk & on parent -cp,
 *      while still isolating parent -cp and validating manifest Class-Path;
 *    - explicit=true + single JAR returns strictly that JAR and ignores sibling ir/*.jar;
 * 2) IRConnectionManager + BundledIR gating & worker propagation (via real child JVMs):
 *    - explicit=true + "" skips BundledIR, discovers 0 IRs, spawns 0 workers (Outcome.SKIPPED);
 *    - explicit=true + single JAR propagates -Dbeatoraja.ir.classpath.explicit=true & exact
 *      beatoraja.ir.classpath through ensureParentClasspath re-exec and startWorker, ignoring
 *      both sibling ir/*.jar and BundledIR;
 *    - explicit=false (legacy) discovers both ir/*.jar and BundledIR.
 *
 * Uses harmless synthetic marker plugins only; zero live network calls.
 */
public final class IRStrictClasspathTest {

    private IRStrictClasspathTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("ir-strict-classpath-");
        try {
            Path pluginA = compileMarkerPlugin(root, "alpha", "AlphaIR", "Explicit Alpha IR");
            Path pluginB = compileMarkerPlugin(root, "beta", "BetaIR", "Explicit Beta IR");
            Path bundledPlugin = compileMarkerPlugin(root, "bundled", "BundledIRMarker", "Bundled Marker IR");

            testClasspathPlanStrictVsLegacy(root, pluginA, pluginB);
            testInProcessMetadataCacheClearWithExplicitEmpty();

            // Build a core JAR that embeds bundledPlugin via FatJarContent so BundledIR.isPresent() == true
            Path core = IRProcessSupport.applicationLocation();
            Path bundledStage = root.resolve("bundled-core-stage");
            FatJarContent.prepare(bundledStage, root.resolve("empty-ir-dir"),
                    List.of(core), List.of(), List.of(bundledPlugin));
            Path bundledCoreJar = root.resolve("bundled-core.jar");
            jar(bundledStage, bundledCoreJar, null);

            Path hostJar = compileHost(root);
            List<Path> deps = IRProcessSupport.classpaths().application().stream()
                    .filter(Files::isRegularFile)
                    .toList();

            // Scenario 1: explicit=true + "" with ir/beta.jar on disk, pluginA on legacy -cp, AND BundledIR present
            // -> 0 plugins discovered, 0 workers spawned, BundledIR skipped, parent -cp isolated!
            runChild(root.resolve("case-explicit-empty"), hostJar, bundledCoreJar, deps,
                    pluginB, pluginA, true, "", "explicit-empty");

            // Scenario 2: explicit=true + pluginA with ir/beta.jar on disk, pluginB on legacy -cp, AND BundledIR present
            // -> ONLY Explicit Alpha IR discovered; ensureParentClasspath & startWorker propagate explicit=true & exact classpath!
            runChild(root.resolve("case-explicit-single"), hostJar, bundledCoreJar, deps,
                    pluginB, pluginB, true, pluginA.toString(), "explicit-single");

            // Scenario 3: explicit=false (undeclared legacy mode) with ir/beta.jar on disk AND BundledIR present
            // -> BOTH Explicit Beta IR and Bundled Marker IR discovered!
            runChild(root.resolve("case-legacy"), hostJar, bundledCoreJar, deps,
                    pluginB, null, false, null, "legacy");

            System.out.println("IRStrictClasspathTest passed "
                    + "(classpaths explicit/legacy, parent isolation, BundledIR gating, 0-worker skip, worker flag propagation)");
        } finally {
            deleteTree(root);
        }
    }

    private static void testClasspathPlanStrictVsLegacy(Path root, Path pluginA, Path pluginB) throws Exception {
        Path core = IRProcessSupport.applicationLocation();
        Path irDir = Files.createDirectories(root.resolve("plan-ir"));
        Path irA = Files.copy(pluginA, irDir.resolve("alpha.jar"));
        Path irB = Files.copy(pluginB, irDir.resolve("beta.jar"));
        Path irHelper = irDir.resolve("helper.jar");
        jar(root.resolve("empty-dir"), irHelper, null);

        // 1) Legacy (explicit=false & 3-arg overload): scans ir/*.jar and extracts IR JARs from -cp
        var legacy3 = IRProcessSupport.classpaths(core.toString(), null, irDir);
        var legacy4 = IRProcessSupport.classpaths(core.toString(), null, irDir, false);
        check(legacy3.plugins().equals(legacy4.plugins()), "3-arg overload must match explicit=false");
        check(legacy4.plugins().containsAll(List.of(irA.toRealPath(), irB.toRealPath(), irHelper.toRealPath())),
                "legacy mode must scan ir/*.jar: " + legacy4.plugins());

        var legacyFromCp = IRProcessSupport.classpaths(core + File.pathSeparator + pluginA, null, root.resolve("missing-ir"), false);
        check(legacyFromCp.application().equals(List.of(core.toRealPath()))
                        && legacyFromCp.plugins().equals(List.of(pluginA.toRealPath())),
                "legacy mode must move -cp IR JAR into plugins");

        // 2) Explicit empty (explicit=true + "", null, whitespace, separator-only):
        //    0 plugins even with ir/*.jar on disk AND pluginA/irHelper on parent -cp, while keeping parent -cp isolated!
        for (String emptyConfigured : new String[]{"", null, "   ", File.pathSeparator + " " + File.pathSeparator}) {
            var explicitEmpty = IRProcessSupport.classpaths(
                    core + File.pathSeparator + pluginA + File.pathSeparator + irHelper,
                    emptyConfigured,
                    irDir,
                    true);
            check(explicitEmpty.plugins().isEmpty(),
                    "explicit empty (" + emptyConfigured + ") must yield 0 plugins, got " + explicitEmpty.plugins());
            check(explicitEmpty.application().equals(List.of(core.toRealPath())),
                    "explicit empty must still strip IR JARs and ir/ helpers from parent classpath: "
                            + explicitEmpty.application());
        }

        // 3) Explicit single JAR: strictly ONLY pluginA (ignores sibling ir/beta.jar and -cp pluginB)
        var explicitSingle = IRProcessSupport.classpaths(
                core + File.pathSeparator + pluginB,
                "  " + pluginA + File.pathSeparator + "   ",
                irDir,
                true);
        check(explicitSingle.plugins().equals(List.of(pluginA.toRealPath())),
                "explicit single must return strictly [pluginA], got " + explicitSingle.plugins());
        check(explicitSingle.application().equals(List.of(core.toRealPath())),
                "explicit single must still exclude pluginB from parent classpath: " + explicitSingle.application());

        // 4) Manifest Class-Path bypass check still enforced under explicit=true
        Manifest unsafeManifest = new Manifest();
        unsafeManifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        unsafeManifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, pluginA.toUri().toString());
        Path unsafeJar = root.resolve("unsafe-explicit-manifest.jar");
        jar(root.resolve("empty-dir"), unsafeJar, unsafeManifest);
        boolean rejected = false;
        try {
            IRProcessSupport.classpaths(core + File.pathSeparator + unsafeJar, "", irDir, true);
        } catch (IOException expected) {
            rejected = expected.getMessage() != null && expected.getMessage().contains("manifest");
        }
        check(rejected, "explicit=true must still reject unsafe manifest Class-Path pointing to IR JAR");
    }

    private static void testInProcessMetadataCacheClearWithExplicitEmpty() {
        String prevExplicit = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
        String prevClasspath = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH);
        try {
            System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, "true");
            System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, "");
            IRConnectionManager.clearMetadataCacheForTest();
            check(IRProcessSupport.isExplicitPluginClasspath(), "isExplicitPluginClasspath must be true");
            check(IRConnectionManager.getAllAvailableIRConnectionName().length == 0,
                    "explicit empty must discover 0 connections");
            check(!IRConnectionManager.hasIRConnection("Explicit Alpha IR"),
                    "hasIRConnection must be false under explicit empty");
            check(IRConnectionManager.getIRConnection("Explicit Alpha IR") == null,
                    "getIRConnection must return null under explicit empty");
        } finally {
            if (prevExplicit == null) System.clearProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT);
            else System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT, prevExplicit);
            if (prevClasspath == null) System.clearProperty(IRProcessSupport.PLUGIN_CLASSPATH);
            else System.setProperty(IRProcessSupport.PLUGIN_CLASSPATH, prevClasspath);
            IRConnectionManager.clearMetadataCacheForTest();
        }
    }

    private static void runChild(Path caseDir, Path hostJar, Path bundledCoreJar, List<Path> deps,
            Path irDirPlugin, Path legacyCpPlugin, boolean explicit, String configuredClasspath, String mode)
            throws Exception {
        Files.createDirectories(caseDir.resolve("ir"));
        Files.createDirectories(caseDir.resolve("tmp"));
        if (irDirPlugin != null) {
            Files.copy(irDirPlugin, caseDir.resolve("ir").resolve(irDirPlugin.getFileName()));
        }
        Path events = caseDir.resolve("events.txt");
        Path diagLog = caseDir.resolve("startup-diag.log");

        List<String> cp = new ArrayList<>();
        cp.add(hostJar.toString());
        cp.add(bundledCoreJar.toString());
        for (Path dep : deps) {
            cp.add(dep.toString());
        }
        if (legacyCpPlugin != null) {
            cp.add(legacyCpPlugin.toString());
        }

        List<String> command = new ArrayList<>();
        command.add(java());
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Djava.io.tmpdir=" + caseDir.resolve("tmp"));
        command.add("-Dfixture.events=" + events);
        command.add("-Dbeatoraja.startupDiagnostics=true");
        if (explicit) {
            command.add("-D" + IRProcessSupport.PLUGIN_CLASSPATH_EXPLICIT + "=true");
        }
        if (configuredClasspath != null) {
            command.add("-D" + IRProcessSupport.PLUGIN_CLASSPATH + "=" + configuredClasspath);
            command.add("-Dfixture.expected.classpath=" + (configuredClasspath.isEmpty() ? "" : Path.of(configuredClasspath).toRealPath().toString()));
        }
        command.add("-cp");
        command.add(String.join(File.pathSeparator, cp));
        command.add("fixture.StrictClasspathHost");
        command.add(mode);

        Process process = new ProcessBuilder(command)
                .directory(caseDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(diagLog.toFile())
                .start();
        try {
            check(process.waitFor(40, TimeUnit.SECONDS), "Child timed out for mode=" + mode);
            String output = Files.readString(diagLog);
            check(process.exitValue() == 0 && output.contains("STRICT-HOST-OK:" + mode),
                    "Child failed for mode=" + mode + " (exit=" + process.exitValue() + "):\n" + output);

            if ("explicit-empty".equals(mode)) {
                check(!Files.exists(events),
                        "explicit-empty must never initialize or instantiate any plugin; events existed!");
                check(!output.contains("IR_METADATA_WORKER_START"),
                        "explicit-empty must spawn 0 metadata workers:\n" + output);
                check(output.contains("IR_METADATA") && output.contains("SKIPPED"),
                        "explicit-empty must record IR_METADATA SKIPPED:\n" + output);
            } else if ("explicit-single".equals(mode)) {
                List<String> lines = Files.readAllLines(events);
                check(lines.stream().allMatch(l -> l.startsWith("AlphaIR:")),
                        "explicit-single must ONLY load AlphaIR (no BetaIR, no BundledIR): " + lines);
                check(lines.stream().anyMatch(l -> l.contains("worker-check:explicit=true")),
                        "worker must receive -Dbeatoraja.ir.classpath.explicit=true: " + lines);
                waitForEventPidsToExit(lines);
            } else if ("legacy".equals(mode)) {
                List<String> lines = Files.readAllLines(events);
                check(lines.stream().anyMatch(l -> l.startsWith("BetaIR:")),
                        "legacy mode must discover ir/beta.jar: " + lines);
                check(lines.stream().anyMatch(l -> l.startsWith("BundledIRMarker:")),
                        "legacy mode must discover BundledIR: " + lines);
                waitForEventPidsToExit(lines);
            }
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            process.waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static void waitForEventPidsToExit(List<String> lines) throws Exception {
        for (String line : lines) {
            int idx = line.indexOf("pid=");
            if (idx < 0) continue;
            int end = line.indexOf(';', idx);
            long pid = Long.parseLong(end < 0 ? line.substring(idx + 4) : line.substring(idx + 4, end));
            var handle = ProcessHandle.of(pid);
            if (handle.isPresent() && handle.get().isAlive()) {
                handle.get().onExit().get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Path compileMarkerPlugin(Path root, String id, String simpleName, String irName) throws Exception {
        Path classes = root.resolve("plugin-classes-" + id);
        Files.createDirectories(classes);
        String base = "bms/player/beatoraja/ir/TestIRConnectionBase.class";
        Files.createDirectories(classes.resolve(base).getParent());
        try (var input = IRStrictClasspathTest.class.getClassLoader().getResourceAsStream(base)) {
            check(input != null, "Missing TestIRConnectionBase.class");
            Files.copy(input, classes.resolve(base));
        }
        String pkg = "bms.player.beatoraja.ir.strict_" + id;
        String relPath = pkg.replace('.', '/') + "/" + simpleName + ".java";
        compile(root, classes, relPath, """
                package %s;
                import bms.player.beatoraja.ir.*;
                public final class %s extends TestIRConnectionBase {
                    public static final String NAME = init();
                    public static final String HOME = "https://example.invalid/%s";
                    private static String init() {
                        event("init");
                        return "%s";
                    }
                    public %s() {
                        event("ctor");
                    }
                    @Override
                    public String getPlayerURL(IRPlayerData player) {
                        boolean explicit = IRProcessSupport.isExplicitPluginClasspath();
                        String cp = System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH, "");
                        event("worker-check:explicit=" + explicit + ":cp=" + cp);
                        return "explicit=" + explicit + "|cp=" + cp + "|pid=" + ProcessHandle.current().pid();
                    }
                    private static void event(String msg) {
                        try {
                            java.nio.file.Files.writeString(
                                    java.nio.file.Path.of(System.getProperty("fixture.events")),
                                    "%s:" + msg + ";pid=" + ProcessHandle.current().pid() + "\\n",
                                    java.nio.file.StandardOpenOption.CREATE,
                                    java.nio.file.StandardOpenOption.APPEND);
                        } catch (java.io.IOException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                }
                """.formatted(pkg, simpleName, id, irName, simpleName, simpleName));
        Path jarPath = root.resolve("plugin-" + id + ".jar");
        jar(classes, jarPath, null);
        return jarPath;
    }

    private static Path compileHost(Path root) throws Exception {
        Path classes = root.resolve("host-classes");
        compile(root, classes, "fixture/StrictClasspathHost.java", """
                package fixture;
                import bms.player.beatoraja.ir.*;
                import java.util.Set;
                public final class StrictClasspathHost {
                    private static void check(boolean ok, String msg) {
                        if (!ok) throw new AssertionError(msg);
                    }
                    public static void main(String[] args) throws Exception {
                        String mode = args[0];
                        IRProcessSupport.ensureParentClasspath(StrictClasspathHost.class.getName(), args);
                        // Bundled IR index MUST exist in our core JAR for every scenario
                        var core = java.nio.file.Path.of(IRProcessSupport.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                        try (var jar = new java.util.jar.JarFile(core.toFile())) {
                            check(jar.getJarEntry("META-INF/beatoraja/bundled-ir/index.bin") != null,
                                    "Fixture core JAR must contain bundled-ir index.bin");
                        }
                        // Parent JVM must NEVER see any plugin class
                        for (String cls : new String[]{
                                "bms.player.beatoraja.ir.strict_alpha.AlphaIR",
                                "bms.player.beatoraja.ir.strict_beta.BetaIR",
                                "bms.player.beatoraja.ir.strict_bundled.BundledIRMarker"}) {
                            try {
                                Class.forName(cls, false, StrictClasspathHost.class.getClassLoader());
                                throw new AssertionError("Plugin class leaked into parent: " + cls);
                            } catch (ClassNotFoundException expected) { }
                        }

                        Set<String> names = Set.of(IRConnectionManager.getAllAvailableIRConnectionName());
                        if ("explicit-empty".equals(mode)) {
                            check(IRProcessSupport.isExplicitPluginClasspath(), "explicit flag lost after re-exec");
                            check("".equals(System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH)), "expected empty plugin classpath");
                            check(names.isEmpty(), "explicit-empty must discover 0 IRs, got " + names);
                            check(!IRConnectionManager.hasIRConnection("Explicit Alpha IR")
                                    && !IRConnectionManager.hasIRConnection("Explicit Beta IR")
                                    && !IRConnectionManager.hasIRConnection("Bundled Marker IR"),
                                    "explicit-empty hasIRConnection must be false for all plugins");
                        } else if ("explicit-single".equals(mode)) {
                            check(IRProcessSupport.isExplicitPluginClasspath(), "explicit flag lost after re-exec");
                            String expectedCp = System.getProperty("fixture.expected.classpath");
                            check(expectedCp.equals(System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH)),
                                    "parent plugin classpath mismatch: " + System.getProperty(IRProcessSupport.PLUGIN_CLASSPATH));
                            check(names.equals(Set.of("Explicit Alpha IR")),
                                    "explicit-single must discover strictly [Explicit Alpha IR], got " + names);
                            try (var conn = (IsolatedIRConnection) IRConnectionManager.getIRConnection("Explicit Alpha IR")) {
                                String reply = conn.getPlayerURL(null);
                                check(reply != null && reply.contains("explicit=true") && reply.contains("cp=" + expectedCp + "|"),
                                        "worker must receive explicit=true and exact plugin classpath: " + reply);
                            }
                            try (var paths = java.nio.file.Files.list(java.nio.file.Path.of(System.getProperty("java.io.tmpdir")))) {
                                check(paths.noneMatch(p -> p.getFileName().toString().startsWith("beatoraja-ir-")),
                                        "explicit-single must not extract BundledIR temp directories");
                            }
                        } else if ("legacy".equals(mode)) {
                            check(!IRProcessSupport.isExplicitPluginClasspath(), "legacy mode must have explicit=false");
                            check(names.equals(Set.of("Explicit Beta IR", "Bundled Marker IR")),
                                    "legacy mode must discover ir/*.jar + BundledIR, got " + names);
                        } else {
                            throw new AssertionError("Unknown mode: " + mode);
                        }
                        System.out.println("STRICT-HOST-OK:" + mode);
                    }
                }
                """);
        Path hostJar = root.resolve("strict-host.jar");
        jar(classes, hostJar, null);
        return hostJar;
    }

    private static void compile(Path root, Path classes, String name, String source) throws IOException {
        Path file = root.resolve("sources").resolve(name);
        Files.createDirectories(file.getParent());
        Files.createDirectories(classes);
        Files.writeString(file, source);
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", "17", "-encoding", "UTF-8",
                "-classpath", classes + File.pathSeparator + System.getProperty("java.class.path"),
                "-d", classes.toString(), file.toString());
        check(result == 0, "Fixture compilation failed: " + name);
    }

    private static void jar(Path classes, Path destination, Manifest manifest) throws IOException {
        try (var out = manifest == null
                ? new JarOutputStream(Files.newOutputStream(destination))
                : new JarOutputStream(Files.newOutputStream(destination), manifest)) {
            if (!Files.isDirectory(classes)) return;
            try (var files = Files.walk(classes)) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                    Files.copy(file, out);
                    out.closeEntry();
                }
            }
        }
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
    }

    private static void deleteTree(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
