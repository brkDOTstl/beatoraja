package bms.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure Java 17 stdlib packager for brkDOTstl/beatoraja enhanced Windows x64 modular releases.
 * Produces three deterministic component ZIPs (core, deps, runtime), enhanced-manifest.json (v1),
 * and SHA256SUMS.txt while enforcing strict path, protection, seed, and runtime invariants.
 */
public final class EnhancedReleasePackager {
    public static final int SCHEMA_VERSION = 1;
    public static final String CHANNEL = "enhanced";
    public static final String REPO = "brkDOTstl/beatoraja";
    public static final String PLATFORM = "windows-x64";

    public static final String CORE_ASSET = "beatoraja-enhanced-core-win-x64.zip";
    public static final String DEPS_ASSET = "beatoraja-enhanced-deps-win-x64.zip";
    public static final String RUNTIME_ASSET = "beatoraja-enhanced-runtime-win-x64.zip";
    public static final String MANIFEST_FILE = "enhanced-manifest.json";
    public static final String SHA256SUMS_FILE = "SHA256SUMS.txt";

    /** Fixed timezone-independent DOS timestamp (1980-02-01T00:00:00Z). */
    public static final LocalDateTime DETERMINISTIC_ZIP_TIME = LocalDateTime.of(1980, 2, 1, 0, 0, 0);

    public static final List<String> ENSURE_DIRS = List.of("table", "bgm", "sound", "ir");

    public static final List<String> PROTECTED_PATHS = List.of(
            "config_sys.json",
            "config_sys.json.bak",
            "config.json",
            "launcher_data.json",
            "player",
            "songdata.db",
            "songinfo.db",
            "skin",
            "mod",
            "bgm",
            "sound",
            "table",
            "folder",
            "ir",
            "runtime/everything"
    );

    public static final List<String> RUNTIME_PRESERVE_PATHS = List.of(
            "runtime/everything",
            "runtime/LICENSE",
            "runtime/readme.txt"
    );

    public static final List<String> REQUIRED_RUNTIME_MODULES = List.of(
            "javafx.base",
            "javafx.graphics",
            "javafx.controls",
            "javafx.fxml",
            "javafx.media",
            "javafx.swing",
            "javafx.web",
            "jdk.httpserver"
    );

    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private static final Pattern TAG_PATTERN = Pattern.compile("enhanced-v[A-Za-z0-9._-]+");
    private static final Pattern VERSION_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]*");
    private static final Pattern COMMIT_SHA_PATTERN = Pattern.compile("[0-9a-f]{40}");

    private EnhancedReleasePackager() { }

    public record InputFile(String archivePath, Path sourceFile) {
        public InputFile {
            Objects.requireNonNull(archivePath, "archivePath");
            Objects.requireNonNull(sourceFile, "sourceFile");
        }
    }

    public record PackageSpec(
            Path outputDir,
            String tag,
            long buildId,
            String gameVersion,
            String commitSha,
            String publishedAt,
            String minLauncherVersion,
            String coreJarPath,
            List<InputFile> coreManagedFiles,
            List<InputFile> depsManagedFiles,
            List<InputFile> depsSeedFiles,
            List<InputFile> runtimeManagedFiles
    ) { }

    public record FileMetadata(String path, String sha256, long size) { }

    public record ComponentResult(
            String name,
            String version,
            String fileListSha256,
            String coreJarPath,
            String asset,
            long size,
            String sha256,
            List<FileMetadata> managedFiles,
            List<FileMetadata> seedFiles,
            List<String> preservePaths
    ) { }

    public record PackageResult(
            Path outputDir,
            ComponentResult core,
            ComponentResult deps,
            ComponentResult runtime,
            Path manifestPath,
            String manifestSha256,
            long manifestSize,
            Path sha256SumsPath
    ) { }

    public static void main(String[] args) throws Exception {
        PackageSpec spec = parseCliArgs(args);
        PackageResult result = packageRelease(spec);
        System.out.printf(Locale.ROOT,
                "EnhancedReleasePackager succeeded: tag=%s buildId=%d core=%s (%d B, %d files) "
                        + "deps=%s (%d B, %d managed + %d seed) runtime=%s (%d B, %d files)%n",
                spec.tag(), spec.buildId(),
                result.core().version(), result.core().size(), result.core().managedFiles().size(),
                result.deps().version(), result.deps().size(),
                result.deps().managedFiles().size(), result.deps().seedFiles().size(),
                result.runtime().version(), result.runtime().size(), result.runtime().managedFiles().size());
    }

    public static PackageSpec parseCliArgs(String[] args) throws IOException {
        Path outputDir = null;
        String tag = null;
        Long buildId = null;
        String gameVersion = null;
        String commitSha = null;
        String publishedAt = null;
        String minLauncherVersion = "0.2.0";
        Path coreJar = null;
        Path portableFilesDir = null;
        List<Path> depsLibJars = new ArrayList<>();
        Path startScriptsDir = null;
        Path projectDir = null;
        Path runtimeDir = null;

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            switch (flag) {
                case "--output-dir" -> outputDir = Path.of(requireValue(args, ++i, flag));
                case "--tag" -> tag = requireValue(args, ++i, flag);
                case "--build-id" -> buildId = parseBuildId(requireValue(args, ++i, flag));
                case "--game-version" -> gameVersion = requireValue(args, ++i, flag);
                case "--commit-sha" -> commitSha = requireValue(args, ++i, flag);
                case "--published-at" -> publishedAt = requireValue(args, ++i, flag);
                case "--min-launcher-version" -> minLauncherVersion = requireValue(args, ++i, flag);
                case "--core-jar" -> coreJar = Path.of(requireValue(args, ++i, flag));
                case "--portable-files-dir" -> portableFilesDir = Path.of(requireValue(args, ++i, flag));
                case "--deps-lib-jars" -> {
                    int start = i + 1;
                    while (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                        depsLibJars.add(Path.of(args[++i]));
                    }
                    if (i < start) {
                        throw new IllegalArgumentException("--deps-lib-jars requires at least one JAR path");
                    }
                }
                case "--start-scripts-dir" -> startScriptsDir = Path.of(requireValue(args, ++i, flag));
                case "--project-dir" -> projectDir = Path.of(requireValue(args, ++i, flag));
                case "--runtime-dir" -> runtimeDir = Path.of(requireValue(args, ++i, flag));
                default -> throw new IllegalArgumentException("Unknown argument: " + flag);
            }
        }

        if (outputDir == null) throw new IllegalArgumentException("Missing required --output-dir");
        if (tag == null) throw new IllegalArgumentException("Missing required --tag");
        if (buildId == null) throw new IllegalArgumentException("Missing required --build-id");
        if (gameVersion == null) throw new IllegalArgumentException("Missing required --game-version");
        if (commitSha == null) throw new IllegalArgumentException("Missing required --commit-sha");
        if (coreJar == null) throw new IllegalArgumentException("Missing required --core-jar");
        if (portableFilesDir == null) throw new IllegalArgumentException("Missing required --portable-files-dir");
        if (depsLibJars.isEmpty()) throw new IllegalArgumentException("Missing required --deps-lib-jars");
        if (startScriptsDir == null) throw new IllegalArgumentException("Missing required --start-scripts-dir");
        if (projectDir == null) throw new IllegalArgumentException("Missing required --project-dir");
        if (runtimeDir == null) throw new IllegalArgumentException("Missing required --runtime-dir");

        String effectivePublishedAt = (publishedAt == null || publishedAt.isBlank())
                ? Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
                : publishedAt.trim();

        validateMetadata(tag, buildId, gameVersion, commitSha, effectivePublishedAt, minLauncherVersion);

        requireRegularNonSymlinkFile(coreJar, "--core-jar");
        String coreJarName = coreJar.getFileName().toString();
        String coreJarPath = "lib/" + coreJarName;
        String expectedCoreJarPath = "lib/beatoraja-" + gameVersion + ".jar";
        if (!coreJarPath.equals(expectedCoreJarPath)) {
            throw new IllegalArgumentException("Core JAR path mismatch: derived '" + coreJarPath
                    + "' from --core-jar does not match expected '" + expectedCoreJarPath
                    + "' for --game-version " + gameVersion);
        }

        List<InputFile> coreManaged = new ArrayList<>();
        coreManaged.add(new InputFile(coreJarPath, coreJar));
        List<InputFile> portableFiles = collectDirectoryFiles(portableFilesDir, "", "--portable-files-dir");
        Set<String> portableNames = new HashSet<>();
        for (InputFile file : portableFiles) {
            portableNames.add(file.archivePath());
            coreManaged.add(file);
        }
        if (!portableNames.contains("beatoraja-portable.bat") || !portableNames.contains("portable.flag")) {
            throw new IllegalArgumentException("--portable-files-dir must contain beatoraja-portable.bat and portable.flag");
        }

        List<InputFile> depsManaged = new ArrayList<>();
        for (Path jar : depsLibJars) {
            requireRegularNonSymlinkFile(jar, "--deps-lib-jars entry");
            String name = jar.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".jar")) {
                throw new IllegalArgumentException("--deps-lib-jars entry is not a JAR: " + jar);
            }
            if (lower.startsWith("beatoraja-")) {
                throw new IllegalArgumentException("--deps-lib-jars must strictly exclude any beatoraja-*.jar: " + jar);
            }
            depsManaged.add(new InputFile("lib/" + name, jar));
        }

        List<InputFile> startScripts = collectDirectoryFiles(startScriptsDir, "bin/", "--start-scripts-dir");
        Set<String> scriptNames = new HashSet<>();
        for (InputFile file : startScripts) {
            scriptNames.add(file.archivePath());
            depsManaged.add(file);
        }
        if (!scriptNames.contains("bin/beatoraja") || !scriptNames.contains("bin/beatoraja.bat")) {
            throw new IllegalArgumentException("--start-scripts-dir must contain beatoraja and beatoraja.bat");
        }

        List<InputFile> depsSeed = new ArrayList<>();
        collectDistributionAssets(projectDir, depsManaged, depsSeed);

        List<InputFile> runtimeManaged = collectDirectoryFiles(runtimeDir, "runtime/", "--runtime-dir");

        return new PackageSpec(
                outputDir,
                tag,
                buildId,
                gameVersion,
                commitSha,
                effectivePublishedAt,
                minLauncherVersion,
                coreJarPath,
                List.copyOf(coreManaged),
                List.copyOf(depsManaged),
                List.copyOf(depsSeed),
                List.copyOf(runtimeManaged)
        );
    }

    public static PackageResult packageRelease(PackageSpec spec) throws IOException {
        Objects.requireNonNull(spec, "spec");
        validateSpec(spec);

        Path outputDir = spec.outputDir();
        if (Files.exists(outputDir, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(outputDir) || !Files.isDirectory(outputDir, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("--output-dir must be a real directory, not a symlink or file: " + outputDir);
            }
        } else {
            Files.createDirectories(outputDir);
        }

        List<InputFile> coreManagedSorted = sortByArchivePath(spec.coreManagedFiles());
        List<InputFile> depsManagedSorted = sortByArchivePath(spec.depsManagedFiles());
        List<InputFile> depsSeedSorted = sortByArchivePath(spec.depsSeedFiles());
        List<InputFile> runtimeManagedSorted = sortByArchivePath(spec.runtimeManagedFiles());

        ComponentResult core = buildComponent(
                "core", CORE_ASSET, spec.coreJarPath(), outputDir,
                coreManagedSorted, List.of(), List.of());
        ComponentResult deps = buildComponent(
                "deps", DEPS_ASSET, null, outputDir,
                depsManagedSorted, depsSeedSorted, List.of());
        ComponentResult runtime = buildComponent(
                "runtime", RUNTIME_ASSET, null, outputDir,
                runtimeManagedSorted, List.of(), RUNTIME_PRESERVE_PATHS);

        String manifestJson = renderManifestJson(spec, core, deps, runtime);
        byte[] manifestBytes = manifestJson.getBytes(StandardCharsets.UTF_8);
        Path manifestPath = outputDir.resolve(MANIFEST_FILE);
        Files.write(manifestPath, manifestBytes);
        String manifestSha256 = sha256Hex(manifestBytes);
        long manifestSize = manifestBytes.length;

        Map<String, String> checksums = new LinkedHashMap<>();
        checksums.put(core.asset(), core.sha256());
        checksums.put(deps.asset(), deps.sha256());
        checksums.put(runtime.asset(), runtime.sha256());
        checksums.put(MANIFEST_FILE, manifestSha256);

        List<String> sortedNames = new ArrayList<>(checksums.keySet());
        sortedNames.sort(String::compareTo);
        StringBuilder sumsBuilder = new StringBuilder();
        for (String name : sortedNames) {
            sumsBuilder.append(checksums.get(name)).append("  ").append(name).append('\n');
        }
        Path sha256SumsPath = outputDir.resolve(SHA256SUMS_FILE);
        Files.writeString(sha256SumsPath, sumsBuilder.toString(), StandardCharsets.UTF_8);

        return new PackageResult(
                outputDir, core, deps, runtime,
                manifestPath, manifestSha256, manifestSize, sha256SumsPath);
    }

    /**
     * Validates all build-time invariants before writing any archives or manifest files.
     */
    public static void validateSpec(PackageSpec spec) throws IOException {
        validateMetadata(spec.tag(), spec.buildId(), spec.gameVersion(),
                spec.commitSha(), spec.publishedAt(), spec.minLauncherVersion());

        String expectedCoreJarPath = "lib/beatoraja-" + spec.gameVersion() + ".jar";
        if (!expectedCoreJarPath.equals(spec.coreJarPath())) {
            throw new IllegalArgumentException("coreJarPath '" + spec.coreJarPath()
                    + "' must equal '" + expectedCoreJarPath + "'");
        }
        boolean foundCoreJar = false;
        for (InputFile f : spec.coreManagedFiles()) {
            if (spec.coreJarPath().equals(f.archivePath())) {
                foundCoreJar = true;
                break;
            }
        }
        if (!foundCoreJar) {
            throw new IllegalArgumentException("core.managedFiles must contain coreJarPath: " + spec.coreJarPath());
        }

        if (spec.coreManagedFiles().isEmpty()) {
            throw new IllegalArgumentException("core.managedFiles must not be empty");
        }
        if (spec.depsManagedFiles().isEmpty()) {
            throw new IllegalArgumentException("deps.managedFiles must not be empty");
        }
        if (spec.runtimeManagedFiles().isEmpty()) {
            throw new IllegalArgumentException("runtime.managedFiles must not be empty");
        }

        // Global path hygiene, symlink check, exact & case-insensitive uniqueness, and file/dir collision checks.
        Set<String> exactPaths = new HashSet<>();
        Map<String, String> lowerPaths = new HashMap<>();
        Map<String, String> dirPrefixesLower = new HashMap<>();

        validateBucket("core.managedFiles", spec.coreManagedFiles(), true, false,
                exactPaths, lowerPaths, dirPrefixesLower);
        validateBucket("deps.managedFiles", spec.depsManagedFiles(), true, false,
                exactPaths, lowerPaths, dirPrefixesLower);
        validateBucket("deps.seedFiles", spec.depsSeedFiles(), false, true,
                exactPaths, lowerPaths, dirPrefixesLower);
        validateBucket("runtime.managedFiles", spec.runtimeManagedFiles(), true, false,
                exactPaths, lowerPaths, dirPrefixesLower);

        // Enforce that no deps.managedFiles entry is a beatoraja-*.jar.
        for (InputFile f : spec.depsManagedFiles()) {
            String path = f.archivePath();
            if (path.startsWith("lib/")) {
                String leaf = path.substring("lib/".length()).toLowerCase(Locale.ROOT);
                if (leaf.startsWith("beatoraja-") && leaf.endsWith(".jar")) {
                    throw new IllegalArgumentException("deps.managedFiles must not include core JAR: " + path);
                }
            }
        }

        // Enforce all runtime files live under runtime/ and satisfy runtime completeness checks.
        Map<String, Path> runtimeByPath = new HashMap<>();
        for (InputFile f : spec.runtimeManagedFiles()) {
            if (!f.archivePath().startsWith("runtime/")) {
                throw new IllegalArgumentException("runtime.managedFiles entry must start with runtime/: " + f.archivePath());
            }
            runtimeByPath.put(f.archivePath(), f.sourceFile());
        }
        validateRuntimeCompleteness(runtimeByPath);
    }

    private static void validateBucket(
            String bucketName,
            List<InputFile> files,
            boolean isManaged,
            boolean isSeed,
            Set<String> exactPaths,
            Map<String, String> lowerPaths,
            Map<String, String> dirPrefixesLower
    ) throws IOException {
        for (InputFile file : files) {
            String path = file.archivePath();
            validateArchivePath(path);
            requireRegularNonSymlinkFile(file.sourceFile(), bucketName + " (" + path + ")");

            if (!exactPaths.add(path)) {
                throw new IllegalArgumentException("Duplicate archive path across components: " + path);
            }
            String lower = path.toLowerCase(Locale.ROOT);
            String previous = lowerPaths.putIfAbsent(lower, path);
            if (previous != null) {
                throw new IllegalArgumentException("Case-insensitive archive path collision: '"
                        + previous + "' vs '" + path + "'");
            }
            if (dirPrefixesLower.containsKey(lower)) {
                throw new IllegalArgumentException("Archive file path collides with existing directory prefix: '"
                        + path + "' vs '" + dirPrefixesLower.get(lower) + "'");
            }
            int slash = lower.indexOf('/');
            while (slash >= 0) {
                String dirPrefix = lower.substring(0, slash);
                if (lowerPaths.containsKey(dirPrefix)) {
                    throw new IllegalArgumentException("Archive directory prefix collides with existing file: '"
                            + path + "' vs '" + lowerPaths.get(dirPrefix) + "'");
                }
                dirPrefixesLower.putIfAbsent(dirPrefix, path);
                slash = lower.indexOf('/', slash + 1);
            }

            if (isManaged) {
                for (String protectedPath : PROTECTED_PATHS) {
                    if (overlapsPrefixAware(path, protectedPath)) {
                        throw new IllegalArgumentException(bucketName + " entry '" + path
                                + "' overlaps protectedPath '" + protectedPath + "'");
                    }
                }
                for (String preservePath : RUNTIME_PRESERVE_PATHS) {
                    if (overlapsPrefixAware(path, preservePath)) {
                        throw new IllegalArgumentException(bucketName + " entry '" + path
                                + "' overlaps runtime.preservePath '" + preservePath + "'");
                    }
                }
            }
            if (isSeed && !isAllowedSeedPath(path)) {
                throw new IllegalArgumentException("deps.seedFiles entry outside strict whitelist: " + path);
            }
        }
    }

    public static void validateMetadata(
            String tag,
            long buildId,
            String gameVersion,
            String commitSha,
            String publishedAt,
            String minLauncherVersion
    ) {
        if (tag == null || !TAG_PATTERN.matcher(tag).matches()) {
            throw new IllegalArgumentException("Invalid tag (must start with 'enhanced-v' followed by [A-Za-z0-9._-]+): " + tag);
        }
        if (buildId <= 0) {
            throw new IllegalArgumentException("Invalid buildId (must be > 0): " + buildId);
        }
        if (gameVersion == null || !VERSION_PATTERN.matcher(gameVersion).matches() || gameVersion.contains("..")) {
            throw new IllegalArgumentException("Invalid gameVersion: " + gameVersion);
        }
        if (commitSha == null || !COMMIT_SHA_PATTERN.matcher(commitSha).matches()) {
            throw new IllegalArgumentException("Invalid commitSha (expected 40-char lowercase hex): " + commitSha);
        }
        if (publishedAt == null || !publishedAt.endsWith("Z")) {
            throw new IllegalArgumentException("Invalid publishedAt (expected ISO-8601 UTC ending with 'Z'): " + publishedAt);
        }
        try {
            Instant.parse(publishedAt);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid publishedAt ISO-8601 UTC timestamp: " + publishedAt, e);
        }
        if (minLauncherVersion == null || !VERSION_PATTERN.matcher(minLauncherVersion).matches()) {
            throw new IllegalArgumentException("Invalid minLauncherVersion: " + minLauncherVersion);
        }
    }

    public static void validateArchivePath(String path) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("Archive path must not be empty");
        }
        if (path.startsWith("/") || path.endsWith("/") || path.contains("\\") || path.contains("//")) {
            throw new IllegalArgumentException("Archive path must be normalized relative forward-slash path: " + path);
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7F || c == ':' || c == '<' || c == '>' || c == '"' || c == '|' || c == '?' || c == '*') {
                throw new IllegalArgumentException("Archive path contains illegal character '" + c + "': " + path);
            }
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("Archive path contains invalid segment '" + segment + "': " + path);
            }
            char last = segment.charAt(segment.length() - 1);
            if (last == ' ' || last == '.') {
                throw new IllegalArgumentException("Archive path segment must not end with space or dot: " + path);
            }
            int dot = segment.indexOf('.');
            String base = (dot >= 0 ? segment.substring(0, dot) : segment).toUpperCase(Locale.ROOT);
            if (WINDOWS_RESERVED_NAMES.contains(base)) {
                throw new IllegalArgumentException("Archive path contains Windows reserved device name '"
                        + segment + "': " + path);
            }
        }
    }

    public static boolean overlapsPrefixAware(String path, String rule) {
        String p = path.toLowerCase(Locale.ROOT);
        String r = rule.toLowerCase(Locale.ROOT);
        return p.equals(r) || p.startsWith(r + "/") || r.startsWith(p + "/");
    }

    public static boolean isAllowedSeedPath(String path) {
        return "LICENSE".equals(path)
                || "README.md".equals(path)
                || "folder/default.json".equals(path)
                || "random/default.json".equals(path)
                || path.startsWith("skin/default/")
                || path.startsWith("defaultsound/")
                || path.startsWith("font/")
                || path.startsWith("manual/");
    }

    private static void validateRuntimeCompleteness(Map<String, Path> runtimeByPath) throws IOException {
        Path releaseFile = runtimeByPath.get("runtime/release");
        if (releaseFile == null) {
            throw new IllegalArgumentException("Runtime is missing runtime/release");
        }
        if (!runtimeByPath.containsKey("runtime/bin/jfxwebkit.dll")) {
            throw new IllegalArgumentException("Runtime is missing runtime/bin/jfxwebkit.dll");
        }
        if (!runtimeByPath.containsKey("runtime/bin/java.exe")) {
            throw new IllegalArgumentException("Runtime is missing runtime/bin/java.exe");
        }

        List<String> lines = Files.readAllLines(releaseFile, StandardCharsets.UTF_8);
        String modulesLine = null;
        for (String line : lines) {
            if (line.startsWith("MODULES=")) {
                modulesLine = line;
                break;
            }
        }
        if (modulesLine == null) {
            throw new IllegalArgumentException("runtime/release is missing MODULES= entry");
        }
        String raw = modulesLine.substring("MODULES=".length()).trim();
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        Set<String> presentModules = new HashSet<>();
        for (String token : raw.split("\\s+")) {
            if (!token.isEmpty()) {
                presentModules.add(token);
            }
        }
        List<String> missing = new ArrayList<>();
        for (String required : REQUIRED_RUNTIME_MODULES) {
            if (!presentModules.contains(required)) {
                missing.add(required);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("runtime/release is missing required modules: " + missing);
        }
    }

    /**
     * Computes the canonical component fileListSha256 (#leads #141 algorithm).
     * Each entry is formatted as "<M|S>\t<path>\t<size>\t<sha256>\n" sorted by path (UTF-8/Unicode order).
     */
    public static String computeFileListSha256(List<FileMetadata> managedFiles, List<FileMetadata> seedFiles) {
        record TaggedEntry(String kind, FileMetadata meta) { }
        List<TaggedEntry> combined = new ArrayList<>(managedFiles.size() + seedFiles.size());
        for (FileMetadata m : managedFiles) combined.add(new TaggedEntry("M", m));
        for (FileMetadata s : seedFiles) combined.add(new TaggedEntry("S", s));
        combined.sort(Comparator.comparing(e -> e.meta().path()));

        StringBuilder canonical = new StringBuilder();
        for (TaggedEntry entry : combined) {
            canonical.append(entry.kind())
                    .append('\t')
                    .append(entry.meta().path())
                    .append('\t')
                    .append(entry.meta().size())
                    .append('\t')
                    .append(entry.meta().sha256())
                    .append('\n');
        }
        return sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static ComponentResult buildComponent(
            String componentName,
            String assetName,
            String coreJarPath,
            Path outputDir,
            List<InputFile> managedInputs,
            List<InputFile> seedInputs,
            List<String> preservePaths
    ) throws IOException {
        List<FileMetadata> managedMeta = hashAll(managedInputs);
        List<FileMetadata> seedMeta = hashAll(seedInputs);
        String fileListSha256 = computeFileListSha256(managedMeta, seedMeta);
        String version = fileListSha256.substring(0, 12);

        List<InputFile> allEntries = new ArrayList<>(managedInputs.size() + seedInputs.size());
        allEntries.addAll(managedInputs);
        allEntries.addAll(seedInputs);
        allEntries.sort(Comparator.comparing(InputFile::archivePath));

        Path zipPath = outputDir.resolve(assetName);
        writeDeterministicZip(zipPath, allEntries);
        long zipSize = Files.size(zipPath);
        String zipSha256 = sha256File(zipPath);

        return new ComponentResult(
                componentName, version, fileListSha256, coreJarPath,
                assetName, zipSize, zipSha256, managedMeta, seedMeta, preservePaths);
    }

    private static void writeDeterministicZip(Path zipPath, List<InputFile> sortedEntries) throws IOException {
        byte[] buffer = new byte[65536];
        try (OutputStream out = Files.newOutputStream(zipPath);
             ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);
            for (InputFile inputFile : sortedEntries) {
                ZipEntry entry = new ZipEntry(inputFile.archivePath());
                entry.setMethod(ZipEntry.DEFLATED);
                entry.setTimeLocal(DETERMINISTIC_ZIP_TIME);
                zos.putNextEntry(entry);
                try (InputStream in = Files.newInputStream(inputFile.sourceFile())) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        zos.write(buffer, 0, n);
                    }
                }
                zos.closeEntry();
            }
        }
    }

    private static List<FileMetadata> hashAll(List<InputFile> inputs) throws IOException {
        List<FileMetadata> result = new ArrayList<>(inputs.size());
        for (InputFile input : inputs) {
            long size = Files.size(input.sourceFile());
            String sha256 = sha256File(input.sourceFile());
            result.add(new FileMetadata(input.archivePath(), sha256, size));
        }
        return List.copyOf(result);
    }

    private static void collectDistributionAssets(
            Path projectDir,
            List<InputFile> depsManaged,
            List<InputFile> depsSeed
    ) throws IOException {
        requireRealDirectory(projectDir, "--project-dir");
        Path distListFile = projectDir.resolve("gradle/distribution-files.txt");
        requireRegularNonSymlinkFile(distListFile, "gradle/distribution-files.txt");

        Path normalizedProject = projectDir.toAbsolutePath().normalize();
        for (String rawLine : Files.readAllLines(distListFile, StandardCharsets.UTF_8)) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            validateArchivePath(line);
            if (line.startsWith("docs/") || line.startsWith("native/") || line.startsWith("scripts/")) {
                continue;
            }
            Path source = normalizedProject.resolve(line).normalize();
            if (!source.startsWith(normalizedProject)) {
                throw new IllegalArgumentException("distribution-files.txt path escapes projectDir: " + line);
            }
            for (Path cur = source; cur != null && !cur.equals(normalizedProject); cur = cur.getParent()) {
                if (Files.isSymbolicLink(cur)) {
                    throw new IllegalArgumentException("Symbolic link forbidden in distribution-files.txt asset path: " + cur);
                }
            }
            requireRegularNonSymlinkFile(source, "distribution-files.txt asset " + line);
            if (line.startsWith("natives/")) {
                depsManaged.add(new InputFile(line, source));
            } else if (isAllowedSeedPath(line)) {
                depsSeed.add(new InputFile(line, source));
            } else {
                throw new IllegalArgumentException("Unclassified asset in gradle/distribution-files.txt: " + line);
            }
        }
    }

    private static List<InputFile> collectDirectoryFiles(Path dir, String prefix, String label) throws IOException {
        requireRealDirectory(dir, label);
        Path root = dir.toAbsolutePath().normalize();
        List<InputFile> files = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            List<Path> entries = stream.sorted().toList();
            for (Path p : entries) {
                if (Files.isSymbolicLink(p)) {
                    throw new IllegalArgumentException("Symbolic link forbidden inside " + label + ": " + p);
                }
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Non-regular file forbidden inside " + label + ": " + p);
                }
                String rel = root.relativize(p).toString().replace('\\', '/');
                files.add(new InputFile(prefix + rel, p));
            }
        }
        return files;
    }

    private static List<InputFile> sortByArchivePath(List<InputFile> inputs) {
        List<InputFile> copy = new ArrayList<>(inputs);
        copy.sort(Comparator.comparing(InputFile::archivePath));
        return copy;
    }

    private static void requireRealDirectory(Path path, String label) {
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException(label + " must be an existing non-symlink directory: " + path);
        }
    }

    private static void requireRegularNonSymlinkFile(Path path, String label) {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException(label + " must be an existing non-symlink regular file: " + path);
        }
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static long parseBuildId(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for --build-id: " + raw, e);
        }
    }

    public static String sha256File(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public static String sha256Hex(byte[] bytes) {
        MessageDigest digest = newSha256();
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 unavailable", e);
        }
    }

    private static String renderManifestJson(
            PackageSpec spec,
            ComponentResult core,
            ComponentResult deps,
            ComponentResult runtime
    ) {
        StringBuilder sb = new StringBuilder(65536);
        sb.append("{\n");
        appendIntField(sb, 2, "schemaVersion", SCHEMA_VERSION, true);
        appendStringField(sb, 2, "channel", CHANNEL, true);
        appendStringField(sb, 2, "repo", REPO, true);
        appendStringField(sb, 2, "platform", PLATFORM, true);
        appendStringField(sb, 2, "tag", spec.tag(), true);
        appendLongField(sb, 2, "buildId", spec.buildId(), true);
        appendStringField(sb, 2, "gameVersion", spec.gameVersion(), true);
        appendStringField(sb, 2, "commitSha", spec.commitSha(), true);
        appendStringField(sb, 2, "publishedAt", spec.publishedAt(), true);
        appendStringField(sb, 2, "minLauncherVersion", spec.minLauncherVersion(), true);
        appendStringArrayField(sb, 2, "ensureDirs", ENSURE_DIRS, true);
        appendStringArrayField(sb, 2, "protectedPaths", PROTECTED_PATHS, true);
        sb.append("  \"components\": {\n");
        appendComponent(sb, 4, core, false, false, true);
        appendComponent(sb, 4, deps, true, false, true);
        appendComponent(sb, 4, runtime, false, true, false);
        sb.append("  }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static void appendComponent(
            StringBuilder sb,
            int indent,
            ComponentResult component,
            boolean includeSeedFiles,
            boolean includePreservePaths,
            boolean trailingComma
    ) {
        appendIndent(sb, indent);
        sb.append(jsonString(component.name())).append(": {\n");
        int inner = indent + 2;
        appendStringField(sb, inner, "version", component.version(), true);
        appendStringField(sb, inner, "fileListSha256", component.fileListSha256(), true);
        if (component.coreJarPath() != null) {
            appendStringField(sb, inner, "coreJarPath", component.coreJarPath(), true);
        }
        appendStringField(sb, inner, "asset", component.asset(), true);
        appendLongField(sb, inner, "size", component.size(), true);
        appendStringField(sb, inner, "sha256", component.sha256(), true);
        if (includePreservePaths) {
            appendStringArrayField(sb, inner, "preservePaths", component.preservePaths(), true);
        }
        appendFileMetadataArrayField(sb, inner, "managedFiles", component.managedFiles(), includeSeedFiles);
        if (includeSeedFiles) {
            appendFileMetadataArrayField(sb, inner, "seedFiles", component.seedFiles(), false);
        }
        appendIndent(sb, indent);
        sb.append(trailingComma ? "},\n" : "}\n");
    }

    private static void appendFileMetadataArrayField(
            StringBuilder sb,
            int indent,
            String key,
            List<FileMetadata> files,
            boolean trailingComma
    ) {
        appendIndent(sb, indent);
        sb.append(jsonString(key)).append(": [");
        if (files.isEmpty()) {
            sb.append(trailingComma ? "],\n" : "]\n");
            return;
        }
        sb.append('\n');
        int itemIndent = indent + 2;
        for (int i = 0; i < files.size(); i++) {
            FileMetadata f = files.get(i);
            appendIndent(sb, itemIndent);
            sb.append("{\"path\": ").append(jsonString(f.path()))
                    .append(", \"sha256\": ").append(jsonString(f.sha256()))
                    .append(", \"size\": ").append(f.size())
                    .append(i + 1 < files.size() ? "},\n" : "}\n");
        }
        appendIndent(sb, indent);
        sb.append(trailingComma ? "],\n" : "]\n");
    }

    private static void appendStringArrayField(
            StringBuilder sb,
            int indent,
            String key,
            List<String> values,
            boolean trailingComma
    ) {
        appendIndent(sb, indent);
        sb.append(jsonString(key)).append(": [");
        if (values.isEmpty()) {
            sb.append(trailingComma ? "],\n" : "]\n");
            return;
        }
        sb.append('\n');
        int itemIndent = indent + 2;
        for (int i = 0; i < values.size(); i++) {
            appendIndent(sb, itemIndent);
            sb.append(jsonString(values.get(i)));
            sb.append(i + 1 < values.size() ? ",\n" : "\n");
        }
        appendIndent(sb, indent);
        sb.append(trailingComma ? "],\n" : "]\n");
    }

    private static void appendStringField(StringBuilder sb, int indent, String key, String value, boolean trailingComma) {
        appendIndent(sb, indent);
        sb.append(jsonString(key)).append(": ").append(jsonString(value));
        sb.append(trailingComma ? ",\n" : "\n");
    }

    private static void appendIntField(StringBuilder sb, int indent, String key, int value, boolean trailingComma) {
        appendIndent(sb, indent);
        sb.append(jsonString(key)).append(": ").append(value);
        sb.append(trailingComma ? ",\n" : "\n");
    }

    private static void appendLongField(StringBuilder sb, int indent, String key, long value, boolean trailingComma) {
        appendIndent(sb, indent);
        sb.append(jsonString(key)).append(": ").append(value);
        sb.append(trailingComma ? ",\n" : "\n");
    }

    private static void appendIndent(StringBuilder sb, int indent) {
        for (int i = 0; i < indent; i++) {
            sb.append(' ');
        }
    }

    public static String jsonString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
