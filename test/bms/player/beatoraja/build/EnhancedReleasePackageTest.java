package bms.player.beatoraja.build;

import bms.build.EnhancedReleasePackager;
import bms.build.EnhancedReleasePackager.InputFile;
import bms.build.EnhancedReleasePackager.PackageSpec;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Comprehensive smoke and contract verification for the modular Windows x64 enhanced release output
 * produced by EnhancedReleasePackager, plus direct negative-guard tests.
 */
public final class EnhancedReleasePackageTest {
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final List<String> EXPECTED_ENSURE_DIRS = List.of("table", "bgm", "sound", "ir");
    private static final List<String> EXPECTED_PROTECTED_PATHS = List.of(
            "config_sys.json", "config_sys.json.bak", "config.json", "launcher_data.json",
            "player", "songdata.db", "songinfo.db", "skin", "mod", "bgm", "sound",
            "table", "folder", "ir", "runtime/everything");
    private static final List<String> EXPECTED_RUNTIME_PRESERVE = List.of(
            "runtime/everything", "runtime/LICENSE", "runtime/readme.txt");
    private static final List<String> EXPECTED_JAVAFX_MODULES = List.of(
            "javafx.base", "javafx.graphics", "javafx.controls", "javafx.fxml",
            "javafx.media", "javafx.swing", "javafx.web");
    private static final LocalDateTime EXPECTED_ZIP_TIME = LocalDateTime.of(1980, 2, 1, 0, 0, 0);

    private EnhancedReleasePackageTest() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected enhanced-release output directory path");
        }
        Path releaseDir = Path.of(args[0]).toAbsolutePath().normalize();
        check(Files.isDirectory(releaseDir), "Release directory does not exist: " + releaseDir);

        // 1. Parse and verify enhanced-manifest.json schema v1
        Path manifestPath = releaseDir.resolve(EnhancedReleasePackager.MANIFEST_FILE);
        check(Files.isRegularFile(manifestPath), "Missing " + manifestPath);
        String manifestRaw = Files.readString(manifestPath, StandardCharsets.UTF_8);
        check(!manifestRaw.contains("\r"), "enhanced-manifest.json must use LF line endings only");
        Map<String, Object> manifest = asObject(StrictJsonParser.parse(manifestRaw), "manifest");

        check(asLong(manifest, "schemaVersion") == 1L, "schemaVersion must be 1");
        check("enhanced".equals(asString(manifest, "channel")), "channel must be 'enhanced'");
        check("brkDOTstl/beatoraja".equals(asString(manifest, "repo")), "repo mismatch");
        check("windows-x64".equals(asString(manifest, "platform")), "platform must be 'windows-x64'");
        String tag = asString(manifest, "tag");
        check(tag.startsWith("enhanced-v") && tag.length() > "enhanced-v".length(), "Invalid tag: " + tag);
        long buildId = asLong(manifest, "buildId");
        check(buildId > 0L, "buildId must be > 0: " + buildId);
        String gameVersion = asString(manifest, "gameVersion");
        String expectedGameVersion = System.getProperty("beatoraja.enhancedRelease.expectedGameVersion");
        if (expectedGameVersion != null && !expectedGameVersion.isBlank()) {
            check(expectedGameVersion.equals(gameVersion),
                    "gameVersion mismatch: manifest=" + gameVersion + " expected=" + expectedGameVersion);
        }
        verifyEnhancedTagBaseVersion(tag, gameVersion);
        String commitSha = asString(manifest, "commitSha");
        check(commitSha.matches("[0-9a-f]{40}"), "Invalid commitSha: " + commitSha);
        String publishedAt = asString(manifest, "publishedAt");
        check(publishedAt.endsWith("Z"), "publishedAt must be UTC: " + publishedAt);
        Instant.parse(publishedAt);
        String minLauncherVersion = asString(manifest, "minLauncherVersion");
        check(!minLauncherVersion.isBlank(), "minLauncherVersion must not be blank");
        check(EXPECTED_ENSURE_DIRS.equals(asStringList(manifest, "ensureDirs")), "ensureDirs mismatch");
        check(EXPECTED_PROTECTED_PATHS.equals(asStringList(manifest, "protectedPaths")), "protectedPaths mismatch");

        Map<String, Object> components = asObject(manifest.get("components"), "components");
        check(components.keySet().equals(Set.of("core", "deps", "runtime")),
                "Unexpected components keys: " + components.keySet());

        ParsedComponent core = parseComponent(asObject(components.get("core"), "components.core"),
                "core", EnhancedReleasePackager.CORE_ASSET, true, false, false);
        ParsedComponent deps = parseComponent(asObject(components.get("deps"), "components.deps"),
                "deps", EnhancedReleasePackager.DEPS_ASSET, false, true, false);
        ParsedComponent runtime = parseComponent(asObject(components.get("runtime"), "components.runtime"),
                "runtime", EnhancedReleasePackager.RUNTIME_ASSET, false, false, true);

        String expectedCoreJarPath = "lib/beatoraja-" + gameVersion + ".jar";
        check(expectedCoreJarPath.equals(core.coreJarPath),
                "core.coreJarPath mismatch: " + core.coreJarPath + " vs " + expectedCoreJarPath);
        check(EXPECTED_RUNTIME_PRESERVE.equals(runtime.preservePaths), "runtime.preservePaths mismatch");

        // 2. Verify SHA256SUMS.txt matches exact bytes & SHA-256 of all 3 ZIPs + enhanced-manifest.json
        verifySha256Sums(releaseDir, manifestPath, core, deps, runtime);

        // 3. Global disjointness, protection/preserve guards, seed whitelist, and expected file counts
        verifyDisjointAndContents(core, deps, runtime, expectedCoreJarPath);

        // 4. Independently recompute canonical fileListSha256 and 12-char version for each component
        verifyCanonicalHashes(core);
        verifyCanonicalHashes(deps);
        verifyCanonicalHashes(runtime);

        // 5. Open every ZIP, verify 1-to-1 entry set, deterministic order/timestamp, exact byte size & sha256
        verifyZipAgainstManifest(releaseDir, core);
        verifyZipAgainstManifest(releaseDir, deps);
        verifyZipAgainstManifest(releaseDir, runtime);

        // 6. Simulate clean first-install extraction + ensureDirs + probe bundled runtime & DesktopLauncher
        String expectedDisplayVersion = System.getProperty("beatoraja.enhancedRelease.expectedDisplayVersion");
        if (expectedDisplayVersion == null || expectedDisplayVersion.isBlank()) {
            expectedDisplayVersion = "beatoraja-e " + gameVersion;
        }
        verifyCleanInstallAndRuntimeProbes(releaseDir, core, deps, runtime, gameVersion, expectedDisplayVersion);

        // 7. Direct negative-guard tests on EnhancedReleasePackager
        verifyPackagerNegativeGuards();

        System.out.printf(Locale.ROOT,
                "EnhancedReleasePackageTest PASSED: tag=%s buildId=%d core=%s (%d files) "
                        + "deps=%s (%d managed + %d seed) runtime=%s (%d files) zgc=OK desktopSmoke=OK negativeGuards=OK%n",
                tag, buildId,
                core.version, core.managedFiles.size(),
                deps.version, deps.managedFiles.size(), deps.seedFiles.size(),
                runtime.version, runtime.managedFiles.size());
    }

    private static void verifySha256Sums(
            Path releaseDir,
            Path manifestPath,
            ParsedComponent core,
            ParsedComponent deps,
            ParsedComponent runtime
    ) throws Exception {
        Path sumsPath = releaseDir.resolve(EnhancedReleasePackager.SHA256SUMS_FILE);
        check(Files.isRegularFile(sumsPath), "Missing " + sumsPath);
        String raw = Files.readString(sumsPath, StandardCharsets.UTF_8);
        check(!raw.contains("\r"), "SHA256SUMS.txt must use LF line endings");
        check(raw.endsWith("\n"), "SHA256SUMS.txt must end with LF");

        List<String> lines = raw.lines().toList();
        List<String> expectedOrder = List.of(
                EnhancedReleasePackager.CORE_ASSET,
                EnhancedReleasePackager.DEPS_ASSET,
                EnhancedReleasePackager.RUNTIME_ASSET,
                EnhancedReleasePackager.MANIFEST_FILE);
        check(lines.size() == expectedOrder.size(), "Unexpected SHA256SUMS line count: " + lines.size());

        Map<String, String> parsed = new LinkedHashMap<>();
        List<String> actualOrder = new ArrayList<>();
        for (String line : lines) {
            int sep = line.indexOf("  ");
            check(sep == 64, "Malformed SHA256SUMS line: " + line);
            String hash = line.substring(0, 64);
            String fileName = line.substring(66);
            check(hash.matches("[0-9a-f]{64}"), "Invalid SHA-256 hex in SHA256SUMS: " + line);
            check(parsed.put(fileName, hash) == null, "Duplicate filename in SHA256SUMS: " + fileName);
            actualOrder.add(fileName);
        }
        check(expectedOrder.equals(actualOrder), "SHA256SUMS filename order mismatch: " + actualOrder);

        for (ParsedComponent comp : List.of(core, deps, runtime)) {
            Path zip = releaseDir.resolve(comp.asset);
            check(Files.isRegularFile(zip), "Missing ZIP asset: " + zip);
            long actualSize = Files.size(zip);
            String actualHash = sha256File(zip);
            check(actualSize == comp.size, comp.asset + " size mismatch: disk=" + actualSize + " manifest=" + comp.size);
            check(actualHash.equals(comp.sha256), comp.asset + " sha256 mismatch vs manifest");
            check(actualHash.equals(parsed.get(comp.asset)), comp.asset + " sha256 mismatch vs SHA256SUMS.txt");
        }
        String actualManifestHash = sha256File(manifestPath);
        check(actualManifestHash.equals(parsed.get(EnhancedReleasePackager.MANIFEST_FILE)),
                "enhanced-manifest.json sha256 mismatch vs SHA256SUMS.txt");
    }

    private static void verifyDisjointAndContents(
            ParsedComponent core,
            ParsedComponent deps,
            ParsedComponent runtime,
            String expectedCoreJarPath
    ) {
        Set<String> seenExact = new HashSet<>();
        Map<String, String> seenLower = new HashMap<>();

        List<ManifestEntry> allManaged = new ArrayList<>();
        allManaged.addAll(core.managedFiles);
        allManaged.addAll(deps.managedFiles);
        allManaged.addAll(runtime.managedFiles);

        List<ManifestEntry> allEntries = new ArrayList<>(allManaged);
        allEntries.addAll(deps.seedFiles);

        for (ManifestEntry entry : allEntries) {
            EnhancedReleasePackager.validateArchivePath(entry.path);
            check(seenExact.add(entry.path), "Duplicate exact path across components: " + entry.path);
            String lower = entry.path.toLowerCase(Locale.ROOT);
            String prev = seenLower.putIfAbsent(lower, entry.path);
            check(prev == null, "Case-insensitive collision across components: " + prev + " vs " + entry.path);
        }

        for (ManifestEntry managed : allManaged) {
            for (String prot : EXPECTED_PROTECTED_PATHS) {
                check(!EnhancedReleasePackager.overlapsPrefixAware(managed.path, prot),
                        "managedFile overlaps protectedPath: " + managed.path + " vs " + prot);
            }
            for (String pres : EXPECTED_RUNTIME_PRESERVE) {
                check(!EnhancedReleasePackager.overlapsPrefixAware(managed.path, pres),
                        "managedFile overlaps runtime.preservePath: " + managed.path + " vs " + pres);
            }
        }

        for (ManifestEntry seed : deps.seedFiles) {
            check(EnhancedReleasePackager.isAllowedSeedPath(seed.path),
                    "seedFile outside strict whitelist: " + seed.path);
        }

        // Core expectations
        Map<String, ManifestEntry> coreMap = toPathMap(core.managedFiles);
        check(coreMap.containsKey(expectedCoreJarPath), "core missing " + expectedCoreJarPath);
        check(coreMap.containsKey("beatoraja-portable.bat"), "core missing beatoraja-portable.bat");
        check(coreMap.containsKey("portable.flag"), "core missing portable.flag");
        ManifestEntry portableFlag = coreMap.get("portable.flag");
        check(portableFlag.size == 0L && EMPTY_SHA256.equals(portableFlag.sha256),
                "portable.flag expected empty file with canonical empty SHA-256");

        // Deps managed expectations: 76 third-party JARs + 6 natives/* + 2 bin/ scripts
        long thirdPartyJars = deps.managedFiles.stream()
                .filter(e -> e.path.startsWith("lib/") && e.path.endsWith(".jar")).count();
        long beatorajaJarsInDeps = deps.managedFiles.stream()
                .filter(e -> e.path.toLowerCase(Locale.ROOT).startsWith("lib/beatoraja-")).count();
        long nativesCount = deps.managedFiles.stream()
                .filter(e -> e.path.startsWith("natives/")).count();
        Map<String, ManifestEntry> depsManagedMap = toPathMap(deps.managedFiles);
        check(thirdPartyJars == 76L, "Expected 76 third-party JARs in deps.managedFiles, got " + thirdPartyJars);
        check(beatorajaJarsInDeps == 0L, "deps.managedFiles must not contain beatoraja-*.jar");
        check(nativesCount == 6L, "Expected 6 natives/* files in deps.managedFiles, got " + nativesCount);
        check(depsManagedMap.containsKey("bin/beatoraja") && depsManagedMap.containsKey("bin/beatoraja.bat"),
                "deps.managedFiles missing bin/beatoraja or bin/beatoraja.bat");

        // Deps seed expectations: font (3), skin/default (69), defaultsound (4), folder/default.json, random/default.json, LICENSE, README.md, manual (2)
        Map<String, ManifestEntry> depsSeedMap = toPathMap(deps.seedFiles);
        long fontCount = deps.seedFiles.stream().filter(e -> e.path.startsWith("font/")).count();
        long skinDefaultCount = deps.seedFiles.stream().filter(e -> e.path.startsWith("skin/default/")).count();
        long defaultSoundCount = deps.seedFiles.stream().filter(e -> e.path.startsWith("defaultsound/")).count();
        long manualCount = deps.seedFiles.stream().filter(e -> e.path.startsWith("manual/")).count();
        check(fontCount == 3L, "Expected 3 font/ seed files, got " + fontCount);
        check(skinDefaultCount == 69L, "Expected 69 skin/default/ seed files, got " + skinDefaultCount);
        check(defaultSoundCount == 4L, "Expected 4 defaultsound/ seed files, got " + defaultSoundCount);
        check(manualCount == 2L, "Expected 2 manual/ seed files, got " + manualCount);
        check(depsSeedMap.containsKey("folder/default.json"), "deps.seedFiles missing folder/default.json");
        check(depsSeedMap.containsKey("random/default.json"), "deps.seedFiles missing random/default.json");
        check(depsSeedMap.containsKey("skin/default/skinselect/palette.png"), "deps.seedFiles missing skin/default/skinselect/palette.png");
        check(depsSeedMap.containsKey("skin/default/skinselect/studio.png"), "deps.seedFiles missing skin/default/skinselect/studio.png");
        check(depsSeedMap.containsKey("LICENSE"), "deps.seedFiles missing LICENSE");
        check(depsSeedMap.containsKey("README.md"), "deps.seedFiles missing README.md");

        // Runtime expectations: 247 files including release, jfxwebkit.dll, java.exe
        Map<String, ManifestEntry> runtimeMap = toPathMap(runtime.managedFiles);
        check(runtime.managedFiles.size() == 247,
                "Expected 247 runtime.managedFiles entries, got " + runtime.managedFiles.size());
        check(runtimeMap.containsKey("runtime/release"), "runtime missing runtime/release");
        check(runtimeMap.containsKey("runtime/bin/jfxwebkit.dll"), "runtime missing runtime/bin/jfxwebkit.dll");
        check(runtimeMap.containsKey("runtime/bin/java.exe"), "runtime missing runtime/bin/java.exe");
    }

    private static void verifyCanonicalHashes(ParsedComponent component) throws Exception {
        // Independent recomputation of #leads #141 canonical fileListSha256 & 12-char version
        record LineItem(String kind, String path, long size, String sha256) { }
        List<LineItem> items = new ArrayList<>();
        for (ManifestEntry m : component.managedFiles) items.add(new LineItem("M", m.path, m.size, m.sha256));
        for (ManifestEntry s : component.seedFiles) items.add(new LineItem("S", s.path, s.size, s.sha256));
        items.sort(Comparator.comparing(LineItem::path));

        StringBuilder canonical = new StringBuilder();
        for (LineItem item : items) {
            canonical.append(item.kind).append('\t')
                    .append(item.path).append('\t')
                    .append(item.size).append('\t')
                    .append(item.sha256).append('\n');
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String recomputed = HexFormat.of().formatHex(md.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        check(recomputed.equals(component.fileListSha256),
                component.name + " fileListSha256 mismatch: manifest=" + component.fileListSha256 + " recomputed=" + recomputed);
        String expectedVersion = recomputed.substring(0, 12);
        check(expectedVersion.equals(component.version),
                component.name + " version mismatch: manifest=" + component.version + " expected=" + expectedVersion);
    }

    private static void verifyZipAgainstManifest(Path releaseDir, ParsedComponent component) throws Exception {
        Map<String, ManifestEntry> expected = new LinkedHashMap<>();
        for (ManifestEntry m : component.managedFiles) expected.put(m.path, m);
        for (ManifestEntry s : component.seedFiles) expected.put(s.path, s);

        Path zipPath = releaseDir.resolve(component.asset);
        Set<String> seenInZip = new HashSet<>();
        String previousName = null;

        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                check(!entry.isDirectory(), "Unexpected directory entry in " + component.asset + ": " + name);
                EnhancedReleasePackager.validateArchivePath(name);
                if (previousName != null) {
                    check(previousName.compareTo(name) < 0,
                            "ZIP entries not strictly sorted in " + component.asset + ": " + previousName + " >= " + name);
                }
                previousName = name;
                check(seenInZip.add(name), "Duplicate ZIP entry in " + component.asset + ": " + name);
                check(entry.getMethod() == ZipEntry.DEFLATED,
                        "Expected DEFLATED compression in " + component.asset + " for " + name);
                check(EXPECTED_ZIP_TIME.equals(entry.getTimeLocal()),
                        "Non-deterministic ZIP entry time in " + component.asset + " for " + name + ": " + entry.getTimeLocal());

                ManifestEntry manifestEntry = expected.get(name);
                check(manifestEntry != null, "Extra ZIP entry not in manifest (" + component.asset + "): " + name);

                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long byteCount = 0;
                byte[] buf = new byte[65536];
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        digest.update(buf, 0, n);
                        byteCount += n;
                    }
                }
                String actualHash = HexFormat.of().formatHex(digest.digest());
                check(byteCount == manifestEntry.size,
                        "Entry byte size mismatch in " + component.asset + " for " + name
                                + ": zip=" + byteCount + " manifest=" + manifestEntry.size);
                check(actualHash.equals(manifestEntry.sha256),
                        "Entry SHA-256 mismatch in " + component.asset + " for " + name);
            }
        }

        check(seenInZip.equals(expected.keySet()),
                "Entry set mismatch in " + component.asset
                        + ": missing=" + difference(expected.keySet(), seenInZip)
                        + " extra=" + difference(seenInZip, expected.keySet()));
    }

    private static void verifyCleanInstallAndRuntimeProbes(
            Path releaseDir,
            ParsedComponent core,
            ParsedComponent deps,
            ParsedComponent runtime,
            String gameVersion,
            String expectedDisplayVersion
    ) throws Exception {
        Path tempRoot = Files.createTempDirectory("beatoraja-enhanced-smoke-").toRealPath();
        try {
            Path installRoot = tempRoot.resolve("install");
            Files.createDirectories(installRoot);

            for (ParsedComponent comp : List.of(core, deps, runtime)) {
                extractZipNoOverwrite(releaseDir.resolve(comp.asset), installRoot);
            }
            for (String dir : EXPECTED_ENSURE_DIRS) {
                Files.createDirectories(installRoot.resolve(dir));
            }

            // Confirm no private/dev artifacts leaked
            for (String forbidden : List.of("config_sys.json", "config.json", "launcher_data.json",
                    "songdata.db", "songinfo.db", "player", "test", "audio-test", "build-gradle")) {
                check(!Files.exists(installRoot.resolve(forbidden)),
                        "Private or test artifact present in clean install: " + forbidden);
            }

            // Confirm runtime/release lists all 7 JavaFX modules + jdk.httpserver
            String releaseText = Files.readString(installRoot.resolve("runtime/release"), StandardCharsets.UTF_8);
            String modulesLine = releaseText.lines().filter(l -> l.startsWith("MODULES=")).findFirst()
                    .orElseThrow(() -> new AssertionError("Missing MODULES= in extracted runtime/release"));
            String rawModules = modulesLine.substring("MODULES=".length()).replace("\"", "");
            Set<String> releaseModules = Set.of(rawModules.trim().split("\\s+"));
            for (String fx : EXPECTED_JAVAFX_MODULES) {
                check(releaseModules.contains(fx), "Extracted runtime/release missing " + fx);
            }
            check(releaseModules.contains("jdk.httpserver"), "Extracted runtime/release missing jdk.httpserver");
            check(Files.isRegularFile(installRoot.resolve("runtime/bin/jfxwebkit.dll")),
                    "Extracted install missing runtime/bin/jfxwebkit.dll");

            Path bundledJava = installRoot.resolve("runtime/bin/java.exe");
            check(Files.isRegularFile(bundledJava), "Extracted install missing runtime/bin/java.exe");

            // Probe 1: ZGC support
            String zgcOut = runProcess(installRoot, tempRoot, bundledJava, 0, "-XX:+UseZGC", "-version");
            check(zgcOut.contains("17."), "Unexpected bundled java -XX:+UseZGC -version output: " + zgcOut);

            // Probe 2: --list-modules confirms 7 JavaFX + jdk.httpserver at runtime
            String modulesOut = runProcess(installRoot, tempRoot, bundledJava, 0, "--list-modules");
            Set<String> liveModules = new HashSet<>();
            for (String line : modulesOut.lines().toList()) {
                if (line.matches("[A-Za-z0-9_.]+(@.*)?")) {
                    liveModules.add(line.split("@", 2)[0]);
                }
            }
            for (String fx : EXPECTED_JAVAFX_MODULES) {
                check(liveModules.contains(fx), "Bundled java --list-modules missing " + fx);
            }
            check(liveModules.contains("jdk.httpserver"), "Bundled java --list-modules missing jdk.httpserver");

            // Probe 3: Headless classpath check loading bms.player.beatoraja.DesktopLauncher via <temp>/lib/* (no window)
            String smokeOut = runProcess(installRoot, tempRoot, bundledJava, 0,
                    "-Dfile.encoding=UTF-8",
                    "-Djava.awt.headless=true",
                    "-Djava.library.path=./natives",
                    "-cp", installRoot.resolve("lib") + File.separator + "*",
                    "bms.player.beatoraja.DesktopLauncher",
                    "--runtime-smoke");
            check(smokeOut.contains("Native probe failures=0"),
                    "DesktopLauncher --runtime-smoke failed on clean extracted install:\n" + smokeOut);

            // Probe 4: Verify extracted core JAR manifest & live MainController display/protocol versions under bundled JRE
            Path coreJar = installRoot.resolve(core.coreJarPath);
            String defaultDisplay = "beatoraja-e " + gameVersion;
            try (java.util.jar.JarFile jar = new java.util.jar.JarFile(coreJar.toFile())) {
                String manifestVal = jar.getManifest() == null || jar.getManifest().getMainAttributes() == null
                        ? null : jar.getManifest().getMainAttributes().getValue("Beatoraja-Enhanced-Display-Version");
                if (defaultDisplay.equals(expectedDisplayVersion)) {
                    check(manifestVal == null || defaultDisplay.equals(manifestVal),
                            "Default/Beta build must not inject non-default display version header: " + manifestVal);
                } else {
                    check(expectedDisplayVersion.equals(manifestVal),
                            "Release core JAR manifest display version mismatch: actual=" + manifestVal
                                    + " expected=" + expectedDisplayVersion);
                }
            }
            Path probeDir = tempRoot.resolve("version-probe");
            String probeRel = VersionProbe.class.getName().replace('.', '/') + ".class";
            Path probeTarget = probeDir.resolve(probeRel);
            Files.createDirectories(probeTarget.getParent());
            try (InputStream in = VersionProbe.class.getClassLoader().getResourceAsStream(probeRel)) {
                check(in != null, "Could not locate compiled VersionProbe.class resource");
                Files.copy(in, probeTarget);
            }
            String versionOut = runProcess(installRoot, tempRoot, bundledJava, 0,
                    "-Dfile.encoding=UTF-8",
                    "-Djava.awt.headless=true",
                    "-cp", installRoot.resolve("lib") + File.separator + "*" + File.pathSeparator + probeDir,
                    VersionProbe.class.getName());
            Map<String, String> probeLines = parseExactVersionProbeLines(versionOut);
            check("beatoraja-e".equals(probeLines.get("CLIENT")),
                    "Bundled JRE MainController.getClientName() exact-line mismatch: actual="
                            + probeLines.get("CLIENT") + "\n" + versionOut);
            check(expectedDisplayVersion.equals(probeLines.get("DISPLAY")),
                    "Bundled JRE MainController.getDisplayVersion() exact-line mismatch: actual="
                            + probeLines.get("DISPLAY") + " expected=" + expectedDisplayVersion + "\n" + versionOut);
            check(("beatoraja " + gameVersion).equals(probeLines.get("VERSION")),
                    "Bundled JRE MainController.getVersion() exact-line mismatch: actual="
                            + probeLines.get("VERSION") + " expected=beatoraja " + gameVersion + "\n" + versionOut);
        } finally {
            deleteTree(tempRoot);
        }
    }

    private static void verifyEnhancedTagBaseVersion(String tag, String gameVersion) {
        java.util.regex.Matcher enhancedTagMatch = java.util.regex.Pattern
                .compile("^enhanced-v([0-9]+\\.[0-9]+\\.[0-9]+)_e([0-9]+)$")
                .matcher(tag);
        if (enhancedTagMatch.matches() && !gameVersion.equals(enhancedTagMatch.group(1))) {
            throw new IllegalArgumentException("Enhanced tag base version '" + enhancedTagMatch.group(1)
                    + "' does not match manifest gameVersion '" + gameVersion + "'");
        }
    }

    private static Map<String, String> parseExactVersionProbeLines(String output) {
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String rawLine : output.lines().toList()) {
            String line = rawLine.trim();
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq);
            if ("CLIENT".equals(key) || "DISPLAY".equals(key) || "VERSION".equals(key)) {
                String value = line.substring(eq + 1);
                check(parsed.putIfAbsent(key, value) == null,
                        "Duplicate " + key + "= line in VersionProbe output:\n" + output);
            }
        }
        return parsed;
    }

    public static final class VersionProbe {
        public static void main(String[] args) throws Exception {
            Class<?> mc = Class.forName("bms.player.beatoraja.MainController");
            System.out.println("CLIENT=" + mc.getMethod("getClientName").invoke(null));
            System.out.println("DISPLAY=" + mc.getMethod("getDisplayVersion").invoke(null));
            System.out.println("VERSION=" + mc.getMethod("getVersion").invoke(null));
        }
    }

    private static void verifyPackagerNegativeGuards() throws Exception {
        Path temp = Files.createTempDirectory("beatoraja-packager-neg-").toRealPath();
        try {
            SyntheticFixture fx = createSyntheticFixture(temp);

            // Sanity: baseline synthetic spec must succeed
            PackageSpec validSpec = fx.baseSpec(temp.resolve("out-valid"));
            EnhancedReleasePackager.packageRelease(validSpec);
            check(Files.isRegularFile(temp.resolve("out-valid").resolve(EnhancedReleasePackager.MANIFEST_FILE)),
                    "Baseline synthetic fixture failed to package");

            // 1. Duplicate exact path across components
            expectReject("duplicate exact path", () -> {
                List<InputFile> depsWithDup = new ArrayList<>(validSpec.depsManagedFiles());
                depsWithDup.add(new InputFile("portable.flag", fx.dummyFile));
                EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, depsWithDup));
            });

            // 2. Case-insensitive path collision (#199)
            expectReject("case-insensitive collision across components", () -> {
                List<InputFile> depsCase = new ArrayList<>(validSpec.depsManagedFiles());
                depsCase.add(new InputFile("PORTABLE.FLAG", fx.dummyFile));
                EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, depsCase));
            });
            expectReject("case-insensitive collision within component", () -> {
                List<InputFile> depsCase = new ArrayList<>(validSpec.depsManagedFiles());
                depsCase.add(new InputFile("lib/Alpha.jar", fx.dummyFile));
                depsCase.add(new InputFile("lib/alpha.jar", fx.dummyFile));
                EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, depsCase));
            });

            // 3. Windows reserved device names (#199)
            for (String reserved : List.of("CON", "NUL.txt", "lib/PRN.jar", "lib/AUX.bin",
                    "lib/COM1.jar", "lib/com9.dat", "skin/default/LPT1.png", "skin/default/lpt9.json")) {
                expectReject("Windows reserved name " + reserved, () -> {
                    List<InputFile> list = new ArrayList<>(validSpec.depsManagedFiles());
                    list.add(new InputFile(reserved, fx.dummyFile));
                    EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, list));
                });
            }

            // 4. Trailing spaces or dots in any path segment (#199)
            for (String badTrail : List.of("lib/foo ", "lib/foo.", "lib /bar.jar", "lib./bar.jar")) {
                expectReject("trailing space/dot " + badTrail, () -> {
                    List<InputFile> list = new ArrayList<>(validSpec.depsManagedFiles());
                    list.add(new InputFile(badTrail, fx.dummyFile));
                    EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, list));
                });
            }

            // 5. managedFiles inside protectedPaths or runtime.preservePaths
            for (String forbiddenManaged : List.of(
                    "config_sys.json", "config_sys.json.bak", "config.json", "launcher_data.json",
                    "player/profile.json", "skin/default/select.json", "songdata.db", "songinfo.db",
                    "ir/plugin.jar", "mod/patch.dll", "table/user.json", "folder/custom.json",
                    "runtime/everything/Everything.exe", "runtime/LICENSE", "runtime/readme.txt")) {
                expectReject("managedFile in protected/preserve " + forbiddenManaged, () -> {
                    List<InputFile> list = new ArrayList<>(validSpec.depsManagedFiles());
                    list.add(new InputFile(forbiddenManaged, fx.dummyFile));
                    EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, list));
                });
            }

            // 6. seedFiles outside strict whitelist
            for (String forbiddenSeed : List.of(
                    "config_sys.json", "config.json", "launcher_data.json",
                    "player/default.json", "songdata.db", "songinfo.db",
                    "skin/custom/select.json", "folder/other.json", "ir/plugin.jar", "mod/a.dll")) {
                expectReject("seedFile outside whitelist " + forbiddenSeed, () -> {
                    List<InputFile> list = new ArrayList<>(validSpec.depsSeedFiles());
                    list.add(new InputFile(forbiddenSeed, fx.dummyFile));
                    EnhancedReleasePackager.validateSpec(withDepsSeed(validSpec, list));
                });
            }

            // 7. Invalid tags not starting with "enhanced-v"
            for (String badTag : List.of("v0.9.0", "master", "enhanced-v", "enhanced-v0.9.0 bad", "")) {
                expectReject("invalid tag '" + badTag + "'", () ->
                        EnhancedReleasePackager.validateSpec(withTag(validSpec, badTag)));
            }

            // 8. Invalid buildId <= 0
            for (long badBuildId : new long[]{0L, -1L, Long.MIN_VALUE}) {
                expectReject("invalid buildId " + badBuildId, () ->
                        EnhancedReleasePackager.validateSpec(withBuildId(validSpec, badBuildId)));
            }

            // 9. gameVersion mismatching coreJarPath (#200) — both spec and CLI levels
            expectReject("spec coreJarPath/gameVersion mismatch", () ->
                    EnhancedReleasePackager.validateSpec(withGameVersion(validSpec, "0.9.1")));
            expectReject("CLI --game-version mismatching --core-jar filename", () ->
                    EnhancedReleasePackager.parseCliArgs(new String[]{
                            "--output-dir", temp.resolve("out-mismatch").toString(),
                            "--tag", "enhanced-v0.9.1-test",
                            "--build-id", "123",
                            "--game-version", "0.9.1",
                            "--commit-sha", "0123456789abcdef0123456789abcdef01234567",
                            "--published-at", "2026-12-16T00:00:00Z",
                            "--core-jar", fx.coreJar.toString(),
                            "--portable-files-dir", fx.portableDir.toString(),
                            "--deps-lib-jars", fx.depJar.toString(),
                            "--start-scripts-dir", fx.scriptsDir.toString(),
                            "--project-dir", fx.projectDir.toString(),
                            "--runtime-dir", fx.runtimeDir.toString()
                    }));

            // 10. Invalid commitSha
            expectReject("invalid commitSha", () ->
                    EnhancedReleasePackager.validateSpec(withCommitSha(validSpec, "ABCDEF0123456789abcdef0123456789abcdef01")));

            // 11. Path traversal / absolute / backslash
            for (String badPath : List.of("../evil.txt", "/abs.txt", "lib\\dep.jar", "a//b.txt")) {
                expectReject("unsafe path " + badPath, () ->
                        EnhancedReleasePackager.validateArchivePath(badPath));
            }

            // 12. beatoraja-*.jar forbidden in deps
            expectReject("core jar in deps.managedFiles", () -> {
                List<InputFile> list = new ArrayList<>(validSpec.depsManagedFiles());
                list.add(new InputFile("lib/beatoraja-0.8.8.jar", fx.dummyFile));
                EnhancedReleasePackager.validateSpec(withDepsManaged(validSpec, list));
            });

            // 13. Runtime missing javafx.web or jfxwebkit.dll
            expectReject("runtime missing jfxwebkit.dll", () -> {
                List<InputFile> rt = validSpec.runtimeManagedFiles().stream()
                        .filter(f -> !"runtime/bin/jfxwebkit.dll".equals(f.archivePath())).toList();
                EnhancedReleasePackager.validateSpec(withRuntimeManaged(validSpec, rt));
            });
            Path brokenRelease = temp.resolve("broken-release");
            Files.writeString(brokenRelease, "MODULES=\"java.base javafx.base javafx.graphics\"\n", StandardCharsets.UTF_8);
            expectReject("runtime/release missing required modules", () -> {
                List<InputFile> rt = validSpec.runtimeManagedFiles().stream()
                        .map(f -> "runtime/release".equals(f.archivePath())
                                ? new InputFile("runtime/release", brokenRelease) : f)
                        .toList();
                EnhancedReleasePackager.validateSpec(withRuntimeManaged(validSpec, rt));
            });

            // 14. Enhanced _eN tag base version parity & exact-line version probe guards
            verifyEnhancedTagBaseVersion("enhanced-v0.9.0_e1", "0.9.0");
            verifyEnhancedTagBaseVersion("enhanced-v0.9.0_e01", "0.9.0");
            verifyEnhancedTagBaseVersion("enhanced-v0.9.0-local", "0.9.0");
            expectReject("mismatched _eN base version vs gameVersion", () ->
                    verifyEnhancedTagBaseVersion("enhanced-v0.9.1_e1", "0.9.0"));
            Map<String, String> exactSample = parseExactVersionProbeLines(
                    "CLIENT=beatoraja-e\nDISPLAY=beatoraja-e 0.9.0_e1\nVERSION=beatoraja 0.9.0\n");
            check(!"beatoraja-e 0.9.0".equals(exactSample.get("DISPLAY")),
                    "Exact-line parser must not treat suffixed display version as default prefix");
            check("beatoraja-e 0.9.0_e1".equals(exactSample.get("DISPLAY")),
                    "Exact-line parser must preserve full suffixed display version");
            expectReject("duplicate DISPLAY line rejected", () -> {
                try {
                    parseExactVersionProbeLines("DISPLAY=beatoraja-e 0.9.0\nDISPLAY=beatoraja-e 0.9.0_e1\n");
                } catch (AssertionError e) {
                    throw new IllegalArgumentException(e.getMessage(), e);
                }
            });
        } finally {
            deleteTree(temp);
        }
    }

    private static final class SyntheticFixture {
        final Path coreJar;
        final Path depJar;
        final Path dummyFile;
        final Path portableDir;
        final Path scriptsDir;
        final Path projectDir;
        final Path runtimeDir;

        SyntheticFixture(Path root) throws IOException {
            this.coreJar = root.resolve("beatoraja-0.9.0.jar");
            this.depJar = root.resolve("dep-1.0.jar");
            this.dummyFile = root.resolve("dummy.bin");
            Files.writeString(coreJar, "core", StandardCharsets.UTF_8);
            Files.writeString(depJar, "dep", StandardCharsets.UTF_8);
            Files.writeString(dummyFile, "x", StandardCharsets.UTF_8);

            this.portableDir = Files.createDirectories(root.resolve("portable"));
            Files.writeString(portableDir.resolve("beatoraja-portable.bat"), "@echo off\r\n", StandardCharsets.US_ASCII);
            Files.writeString(portableDir.resolve("portable.flag"), "", StandardCharsets.UTF_8);

            this.scriptsDir = Files.createDirectories(root.resolve("scripts"));
            Files.writeString(scriptsDir.resolve("beatoraja"), "#!/bin/sh\n", StandardCharsets.UTF_8);
            Files.writeString(scriptsDir.resolve("beatoraja.bat"), "@echo off\r\n", StandardCharsets.US_ASCII);

            this.projectDir = Files.createDirectories(root.resolve("project"));
            Files.createDirectories(projectDir.resolve("gradle"));
            Files.writeString(projectDir.resolve("gradle/distribution-files.txt"),
                    "LICENSE\nnatives/portaudio_x64.dll\n", StandardCharsets.UTF_8);
            Files.writeString(projectDir.resolve("LICENSE"), "GPL", StandardCharsets.UTF_8);
            Files.createDirectories(projectDir.resolve("natives"));
            Files.writeString(projectDir.resolve("natives/portaudio_x64.dll"), "dll", StandardCharsets.UTF_8);

            this.runtimeDir = Files.createDirectories(root.resolve("runtime"));
            Files.createDirectories(runtimeDir.resolve("bin"));
            Files.writeString(runtimeDir.resolve("release"),
                    "JAVA_VERSION=\"17.0.21\"\nMODULES=\"java.base javafx.base javafx.graphics javafx.controls "
                            + "javafx.fxml javafx.media javafx.swing javafx.web jdk.httpserver\"\n",
                    StandardCharsets.UTF_8);
            Files.writeString(runtimeDir.resolve("bin/jfxwebkit.dll"), "webkit", StandardCharsets.UTF_8);
            Files.writeString(runtimeDir.resolve("bin/java.exe"), "java", StandardCharsets.UTF_8);
        }

        PackageSpec baseSpec(Path outputDir) {
            return new PackageSpec(
                    outputDir,
                    "enhanced-v0.9.0-test",
                    2026121601L,
                    "0.9.0",
                    "0123456789abcdef0123456789abcdef01234567",
                    "2026-12-16T00:00:00Z",
                    "0.2.0",
                    "lib/beatoraja-0.9.0.jar",
                    List.of(
                            new InputFile("lib/beatoraja-0.9.0.jar", coreJar),
                            new InputFile("beatoraja-portable.bat", portableDir.resolve("beatoraja-portable.bat")),
                            new InputFile("portable.flag", portableDir.resolve("portable.flag"))
                    ),
                    List.of(
                            new InputFile("lib/dep-1.0.jar", depJar),
                            new InputFile("bin/beatoraja", scriptsDir.resolve("beatoraja")),
                            new InputFile("bin/beatoraja.bat", scriptsDir.resolve("beatoraja.bat")),
                            new InputFile("natives/portaudio_x64.dll", projectDir.resolve("natives/portaudio_x64.dll"))
                    ),
                    List.of(
                            new InputFile("LICENSE", projectDir.resolve("LICENSE"))
                    ),
                    List.of(
                            new InputFile("runtime/release", runtimeDir.resolve("release")),
                            new InputFile("runtime/bin/jfxwebkit.dll", runtimeDir.resolve("bin/jfxwebkit.dll")),
                            new InputFile("runtime/bin/java.exe", runtimeDir.resolve("bin/java.exe"))
                    )
            );
        }
    }

    private static SyntheticFixture createSyntheticFixture(Path temp) throws IOException {
        return new SyntheticFixture(temp);
    }

    private static PackageSpec withDepsManaged(PackageSpec s, List<InputFile> depsManaged) {
        return new PackageSpec(s.outputDir(), s.tag(), s.buildId(), s.gameVersion(), s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), depsManaged, s.depsSeedFiles(), s.runtimeManagedFiles());
    }

    private static PackageSpec withDepsSeed(PackageSpec s, List<InputFile> depsSeed) {
        return new PackageSpec(s.outputDir(), s.tag(), s.buildId(), s.gameVersion(), s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), depsSeed, s.runtimeManagedFiles());
    }

    private static PackageSpec withRuntimeManaged(PackageSpec s, List<InputFile> runtimeManaged) {
        return new PackageSpec(s.outputDir(), s.tag(), s.buildId(), s.gameVersion(), s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), s.depsSeedFiles(), runtimeManaged);
    }

    private static PackageSpec withTag(PackageSpec s, String tag) {
        return new PackageSpec(s.outputDir(), tag, s.buildId(), s.gameVersion(), s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), s.depsSeedFiles(), s.runtimeManagedFiles());
    }

    private static PackageSpec withBuildId(PackageSpec s, long buildId) {
        return new PackageSpec(s.outputDir(), s.tag(), buildId, s.gameVersion(), s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), s.depsSeedFiles(), s.runtimeManagedFiles());
    }

    private static PackageSpec withGameVersion(PackageSpec s, String gameVersion) {
        return new PackageSpec(s.outputDir(), s.tag(), s.buildId(), gameVersion, s.commitSha(),
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), s.depsSeedFiles(), s.runtimeManagedFiles());
    }

    private static PackageSpec withCommitSha(PackageSpec s, String commitSha) {
        return new PackageSpec(s.outputDir(), s.tag(), s.buildId(), s.gameVersion(), commitSha,
                s.publishedAt(), s.minLauncherVersion(), s.coreJarPath(),
                s.coreManagedFiles(), s.depsManagedFiles(), s.depsSeedFiles(), s.runtimeManagedFiles());
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }

    private static void expectReject(String label, ThrowingAction action) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException for negative case: " + label);
    }

    private static void extractZipNoOverwrite(Path archive, Path installRoot) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                EnhancedReleasePackager.validateArchivePath(name);
                Path target = installRoot.resolve(name).normalize();
                check(target.startsWith(installRoot), "Zip-Slip path escaped installRoot: " + name);
                check(!Files.exists(target), "Cross-ZIP collision while extracting " + archive.getFileName() + ": " + name);
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, target);
                }
            }
        }
    }

    private static String runProcess(Path workDir, Path logDir, Path exe, int expectedExit, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(exe.toString());
        Collections.addAll(cmd, args);
        Path log = Files.createTempFile(logDir, "probe-", ".log");
        ProcessBuilder pb = new ProcessBuilder(cmd)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        Map<String, String> env = pb.environment();
        env.put("PATH", workDir.resolve("natives") + File.pathSeparator + env.getOrDefault("PATH", ""));
        Process child = pb.start();
        try {
            check(child.waitFor(65, TimeUnit.SECONDS), "Process timed out: " + cmd);
            String out = Files.readString(log, StandardCharsets.UTF_8);
            check(child.exitValue() == expectedExit,
                    "Unexpected exit " + child.exitValue() + " (expected " + expectedExit + ") for " + cmd + "\n" + out);
            return out;
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor();
            }
        }
    }

    private static record ManifestEntry(String path, String sha256, long size) { }

    private static record ParsedComponent(
            String name,
            String version,
            String fileListSha256,
            String coreJarPath,
            String asset,
            long size,
            String sha256,
            List<ManifestEntry> managedFiles,
            List<ManifestEntry> seedFiles,
            List<String> preservePaths
    ) { }

    private static ParsedComponent parseComponent(
            Map<String, Object> obj,
            String name,
            String expectedAsset,
            boolean expectCoreJarPath,
            boolean expectSeedFiles,
            boolean expectPreservePaths
    ) {
        String version = asString(obj, "version");
        check(version.matches("[0-9a-f]{12}"), name + ".version must be 12 lowercase hex: " + version);
        String fileListSha256 = asString(obj, "fileListSha256");
        check(fileListSha256.matches("[0-9a-f]{64}"), name + ".fileListSha256 must be 64 lowercase hex");
        String coreJarPath = null;
        if (expectCoreJarPath) {
            coreJarPath = asString(obj, "coreJarPath");
        } else {
            check(!obj.containsKey("coreJarPath"), name + " must not contain coreJarPath");
        }
        String asset = asString(obj, "asset");
        check(expectedAsset.equals(asset), name + ".asset mismatch: " + asset);
        long size = asLong(obj, "size");
        check(size > 0L, name + ".size must be > 0");
        String sha256 = asString(obj, "sha256");
        check(sha256.matches("[0-9a-f]{64}"), name + ".sha256 must be 64 lowercase hex");

        List<ManifestEntry> managed = parseFileList(obj.get("managedFiles"), name + ".managedFiles");
        List<ManifestEntry> seed = expectSeedFiles
                ? parseFileList(obj.get("seedFiles"), name + ".seedFiles")
                : List.of();
        if (!expectSeedFiles) {
            check(!obj.containsKey("seedFiles"), name + " must not contain seedFiles");
        }
        List<String> preserve = expectPreservePaths
                ? asStringList(obj, "preservePaths")
                : List.of();
        if (!expectPreservePaths) {
            check(!obj.containsKey("preservePaths"), name + " must not contain preservePaths");
        }
        return new ParsedComponent(name, version, fileListSha256, coreJarPath, asset, size, sha256, managed, seed, preserve);
    }

    private static List<ManifestEntry> parseFileList(Object value, String label) {
        List<Object> list = asList(value, label);
        List<ManifestEntry> result = new ArrayList<>(list.size());
        String prev = null;
        for (int i = 0; i < list.size(); i++) {
            Map<String, Object> item = asObject(list.get(i), label + "[" + i + "]");
            check(item.keySet().equals(Set.of("path", "sha256", "size")),
                    label + "[" + i + "] unexpected keys: " + item.keySet());
            String path = asString(item, "path");
            String sha = asString(item, "sha256");
            long size = asLong(item, "size");
            check(sha.matches("[0-9a-f]{64}"), label + "[" + i + "] invalid sha256: " + sha);
            check(size >= 0L, label + "[" + i + "] negative size: " + size);
            if (prev != null) {
                check(prev.compareTo(path) < 0, label + " not sorted: " + prev + " >= " + path);
            }
            prev = path;
            result.add(new ManifestEntry(path, sha, size));
        }
        return result;
    }

    private static Map<String, ManifestEntry> toPathMap(List<ManifestEntry> list) {
        Map<String, ManifestEntry> map = new LinkedHashMap<>();
        for (ManifestEntry e : list) map.put(e.path, e);
        return map;
    }

    private static Set<String> difference(Set<String> a, Set<String> b) {
        Set<String> diff = new HashSet<>(a);
        diff.removeAll(b);
        return diff;
    }

    private static String sha256File(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), md)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object o, String label) {
        check(o instanceof Map<?, ?>, label + " must be a JSON object");
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o, String label) {
        check(o instanceof List<?>, label + " must be a JSON array");
        return (List<Object>) o;
    }

    private static String asString(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        check(v instanceof String, "Expected JSON string for key '" + key + "', got " + v);
        return (String) v;
    }

    private static long asLong(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        check(v instanceof Long, "Expected JSON integer for key '" + key + "', got " + v);
        return (Long) v;
    }

    private static List<String> asStringList(Map<String, Object> obj, String key) {
        List<Object> raw = asList(obj.get(key), key);
        List<String> out = new ArrayList<>(raw.size());
        for (Object item : raw) {
            check(item instanceof String, "Expected string element in " + key + ", got " + item);
            out.add((String) item);
        }
        return out;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** Minimal strict RFC-8259 JSON parser (ensures manifest has valid syntax and exact integer types). */
    private static final class StrictJsonParser {
        private final String src;
        private int pos;

        private StrictJsonParser(String src) {
            this.src = src;
        }

        static Object parse(String text) {
            StrictJsonParser p = new StrictJsonParser(text);
            Object val = p.readValue();
            p.skipWs();
            if (p.pos != p.src.length()) {
                throw new AssertionError("Trailing JSON content at offset " + p.pos);
            }
            return val;
        }

        private Object readValue() {
            skipWs();
            if (pos >= src.length()) throw new AssertionError("Unexpected end of JSON");
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield readNumber();
                    throw new AssertionError("Unexpected JSON char '" + c + "' at offset " + pos);
                }
            };
        }

        private Map<String, Object> readObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = readString();
                skipWs();
                expect(':');
                Object val = readValue();
                if (map.put(key, val) != null) {
                    throw new AssertionError("Duplicate JSON object key: " + key);
                }
                skipWs();
                if (peek(',')) {
                    pos++;
                } else {
                    expect('}');
                    return map;
                }
            }
        }

        private List<Object> readArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWs();
                if (peek(',')) {
                    pos++;
                } else {
                    expect(']');
                    return list;
                }
            }
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new AssertionError("Unescaped control char in JSON string at " + pos);
                if (c == '\\') {
                    if (pos >= src.length()) throw new AssertionError("Unterminated escape in JSON string");
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) throw new AssertionError("Truncated \\u escape");
                            int code = Integer.parseInt(src.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                        }
                        default -> throw new AssertionError("Invalid JSON escape \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new AssertionError("Unterminated JSON string");
        }

        private Number readNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length()) throw new AssertionError("Invalid JSON number at " + start);
            if (src.charAt(pos) == '0') {
                pos++;
            } else if (src.charAt(pos) >= '1' && src.charAt(pos) <= '9') {
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            } else {
                throw new AssertionError("Invalid JSON number at " + start);
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                int fracStart = pos;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
                if (pos == fracStart) throw new AssertionError("Empty fraction in JSON number at " + start);
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                int expStart = pos;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
                if (pos == expStart) throw new AssertionError("Empty exponent in JSON number at " + start);
            }
            String token = src.substring(start, pos);
            if (isFloat) {
                return Double.valueOf(token);
            }
            return Long.valueOf(token);
        }

        private Object readLiteral(String lit, Object val) {
            if (!src.startsWith(lit, pos)) {
                throw new AssertionError("Expected JSON literal " + lit + " at offset " + pos);
            }
            pos += lit.length();
            return val;
        }

        private void skipWs() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private boolean peek(char c) {
            return pos < src.length() && src.charAt(pos) == c;
        }

        private void expect(char c) {
            if (pos >= src.length() || src.charAt(pos) != c) {
                throw new AssertionError("Expected '" + c + "' at offset " + pos);
            }
            pos++;
        }
    }
}
