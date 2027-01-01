package bms.player.beatoraja.skin;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.skin.json.JSONSkinLoader;
import bms.player.beatoraja.skin.lr2.LR2SkinHeaderLoader;
import bms.player.beatoraja.skin.lua.LuaSkinLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class SkinCatalog {
    public static final String HEADER_CACHE_PROPERTY = "beatoraja.skinHeaderCache";
    static final int MAX_HEADER_CACHE_ENTRIES = 512;
    public static final long MAX_HASHABLE_DEPENDENCY_BYTES = 4L * 1024L * 1024L;
    private static final byte[] EMPTY_HASH = new byte[0];

    private static final Object HEADER_CACHE_LOCK = new Object();
    private static final Map<String, CachedHeaderEntry> HEADER_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedHeaderEntry> eldest) {
                    return size() > MAX_HEADER_CACHE_ENTRIES;
                }
            };
    private static final AtomicLong HEADER_CACHE_HITS = new AtomicLong();
    private static final AtomicLong HEADER_CACHE_MISSES = new AtomicLong();

    private SkinCatalog() { }

    public static List<SkinHeader> discover(Config config, Path root, SkinType type) {
        var result = new ArrayList<SkinHeader>();
        try (var files = Files.walk(root)) {
            files.filter(path -> Files.isRegularFile(path, NOFOLLOW_LINKS)).forEach(path -> {
                String name = path.toString().toLowerCase(Locale.ROOT);
                try {
                    SkinHeader header;
                    if (name.endsWith(".json") || name.endsWith(".luaskin")) {
                        header = loadCachedHeaderIfMatching(path, type);
                    } else if (name.endsWith(".lr2skin")) {
                        // Never cache .lr2skin headers: dynamic overlays (e.g. lr2skin-ext) and
                        // config.getSkinpath() substitutions must remain live on every scan.
                        header = new LR2SkinHeaderLoader(config).loadSkin(path, null);
                    } else {
                        header = null;
                    }
                    if (supports(header, type)) result.add(header);
                } catch (IOException | RuntimeException e) {
                    Logger.getGlobal().warning("Skipping unreadable skin header: " + path + " : " + e.getMessage());
                }
            });
        } catch (IOException | java.io.UncheckedIOException | SecurityException e) {
            Logger.getGlobal().warning("Skin scan incomplete: " + root + " : " + e.getMessage());
        }
        result.sort(Comparator.comparing((SkinHeader h) -> h.getName() == null ? "" : h.getName().toLowerCase(Locale.ROOT))
                .thenComparing(h -> h.getPath().toString()));
        return result;
    }

    /**
     * Loads a {@code .json} or {@code .luaskin} {@link SkinHeader} with dependency-tracked content
     * fingerprinting computed from the exact bytes consumed during parsing (zero post-parse TOCTOU
     * window). Every cache hit validates all tracked dependencies against disk via SHA-256 and
     * returns an independent deep copy via {@link SkinHeader#copy()}.
     */
    public static SkinHeader loadCachedHeader(Path path) {
        return loadCachedHeaderIfMatching(path, null);
    }

    private static SkinHeader loadCachedHeaderIfMatching(Path path, SkinType requiredType) {
        if (path == null) {
            return null;
        }
        final String lower = path.toString().toLowerCase(Locale.ROOT);
        final boolean isJson = lower.endsWith(".json");
        final boolean isLua = lower.endsWith(".luaskin");
        if (!isJson && !isLua) {
            return null;
        }
        if (!isHeaderCacheEnabled()) {
            return isJson ? new JSONSkinLoader().loadHeader(path) : LuaSkinLoader.loadSandboxedHeader(path);
        }

        final String cacheKey = headerCacheKey(path);
        final CachedHeaderEntry cached;
        synchronized (HEADER_CACHE_LOCK) {
            cached = HEADER_CACHE.get(cacheKey);
        }
        if (cached != null) {
            if (cached.matchesDisk()) {
                HEADER_CACHE_HITS.incrementAndGet();
                if (cached.template == null) {
                    return null;
                }
                if (requiredType != null && !supports(cached.template, requiredType)) {
                    return null;
                }
                return cached.template.copy();
            }
            synchronized (HEADER_CACHE_LOCK) {
                HEADER_CACHE.remove(cacheKey, cached);
            }
        }

        HEADER_CACHE_MISSES.incrementAndGet();
        final JSONSkinLoader.HeaderLoadResult loaded = isJson
                ? new JSONSkinLoader().loadHeaderWithDependencies(path)
                : LuaSkinLoader.loadSandboxedHeaderWithDependencies(path);
        if (loaded.cacheable() && loaded.snapshots() != null && !loaded.snapshots().isEmpty()) {
            final SkinHeader template = loaded.header() != null ? loaded.header().copy() : null;
            final CachedHeaderEntry entry = new CachedHeaderEntry(template, loaded.snapshots());
            // Verify disk still matches the exact parsed-byte snapshots before publishing to cache;
            // if a concurrent editor saved any file mid-scan, drop the cache entry immediately.
            if (entry.matchesDisk()) {
                synchronized (HEADER_CACHE_LOCK) {
                    HEADER_CACHE.put(cacheKey, entry);
                }
            }
        }
        return loaded.header();
    }

    public static void clearHeaderCache() {
        synchronized (HEADER_CACHE_LOCK) {
            HEADER_CACHE.clear();
        }
        HEADER_CACHE_HITS.set(0L);
        HEADER_CACHE_MISSES.set(0L);
    }

    static boolean isHeaderCacheEnabled() {
        final String raw = System.getProperty(HEADER_CACHE_PROPERTY);
        if (raw == null || raw.isBlank()) {
            return true;
        }
        final String v = raw.trim().toLowerCase(Locale.ROOT);
        return !"false".equals(v) && !"off".equals(v) && !"0".equals(v);
    }

    static long getHeaderCacheHitsForTest() {
        return HEADER_CACHE_HITS.get();
    }

    static long getHeaderCacheMissesForTest() {
        return HEADER_CACHE_MISSES.get();
    }

    static int getHeaderCacheSizeForTest() {
        synchronized (HEADER_CACHE_LOCK) {
            return HEADER_CACHE.size();
        }
    }

    private static String headerCacheKey(Path path) {
        final String abs = path.toAbsolutePath().normalize().toString();
        final String canonicalAbs = isWindows() ? abs.toLowerCase(Locale.ROOT) : abs;
        return canonicalAbs + "\0" + path.toString();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static final class CachedHeaderEntry {
        final SkinHeader template;
        final List<FileSnapshot> dependencies;

        CachedHeaderEntry(SkinHeader template, List<FileSnapshot> dependencies) {
            this.template = template;
            this.dependencies = dependencies;
        }

        boolean matchesDisk() {
            for (FileSnapshot expected : dependencies) {
                final FileSnapshot actual = FileSnapshot.fromDisk(expected.path);
                if (actual == null || !expected.matches(actual)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Exact byte-level content snapshot of a regular file (or missing path probe) captured at
     * read time so cache validation is strictly immune to mid-scan concurrent saves and same-mtime
     * same-size replacements.
     */
    public static final class FileSnapshot {
        private final Path path;
        private final boolean exists;
        private final long size;
        private final byte[] sha256;

        private FileSnapshot(Path path, boolean exists, long size, byte[] sha256) {
            this.path = path;
            this.exists = exists;
            this.size = size;
            this.sha256 = sha256;
        }

        public Path path() {
            return path;
        }

        public static FileSnapshot ofMissing(Path path) {
            if (path == null) {
                return null;
            }
            return new FileSnapshot(path.toAbsolutePath().normalize(), false, -1L, EMPTY_HASH);
        }

        public static FileSnapshot ofBytes(Path path, byte[] bytes) {
            if (path == null || bytes == null || bytes.length > MAX_HASHABLE_DEPENDENCY_BYTES) {
                return null;
            }
            try {
                final MessageDigest digest = MessageDigest.getInstance("SHA-256");
                return new FileSnapshot(
                        path.toAbsolutePath().normalize(),
                        true,
                        bytes.length,
                        digest.digest(bytes));
            } catch (NoSuchAlgorithmException e) {
                return null;
            }
        }

        public static FileSnapshot fromDisk(Path path) {
            if (path == null) {
                return null;
            }
            try {
                final Path normalized = path.toAbsolutePath().normalize();
                if (Files.isSymbolicLink(normalized)) {
                    return null;
                }
                if (!Files.exists(normalized, NOFOLLOW_LINKS)) {
                    return new FileSnapshot(normalized, false, -1L, EMPTY_HASH);
                }
                if (!Files.isRegularFile(normalized, NOFOLLOW_LINKS)) {
                    return null;
                }
                final long size = Files.size(normalized);
                if (size < 0L || size > MAX_HASHABLE_DEPENDENCY_BYTES) {
                    return null;
                }
                final MessageDigest digest = MessageDigest.getInstance("SHA-256");
                final byte[] buf = new byte[16384];
                long totalRead = 0L;
                try (InputStream in = Files.newInputStream(normalized)) {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        totalRead += n;
                        if (totalRead > MAX_HASHABLE_DEPENDENCY_BYTES) {
                            return null;
                        }
                        digest.update(buf, 0, n);
                    }
                }
                return new FileSnapshot(normalized, true, totalRead, digest.digest());
            } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
                return null;
            }
        }

        public boolean matches(FileSnapshot other) {
            return other != null
                    && this.exists == other.exists
                    && this.size == other.size
                    && Arrays.equals(this.sha256, other.sha256);
        }
    }

    public static boolean supports(SkinHeader header, SkinType type) {
        if (header == null || type == null) return false;
        if (header.getSkinType() == type) return true;
        return header.getType() == SkinHeader.TYPE_LR2SKIN
                && ((header.getSkinType() == SkinType.PLAY_7KEYS && type == SkinType.PLAY_5KEYS)
                    || (header.getSkinType() == SkinType.PLAY_14KEYS && type == SkinType.PLAY_10KEYS)
                    || (header.getSkinType() == SkinType.PLAY_7KEYS_BATTLE && type == SkinType.PLAY_5KEYS_BATTLE));
    }

    public static boolean samePath(String first, String second) {
        if (first == null || second == null) return false;
        try {
            return Path.of(first).toAbsolutePath().normalize().equals(Path.of(second).toAbsolutePath().normalize());
        } catch (RuntimeException e) {
            return false;
        }
    }
}
