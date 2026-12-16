package bms.player.beatoraja;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import bms.player.beatoraja.TableData.TableFolder;
import bms.player.beatoraja.song.SongData;

/**
 * In-memory hash index cache for {@link PlayerResource#setTableinfo()}.
 * <p>
 * Eliminates synchronous gunzip/JSON re-parsing of every file in {@code tabledir} on each song entry
 * while preserving exact URL, table, folder, and chart first-hit precedence and fixing MD5-gated
 * SHA-256 matching. Invalidates automatically on directory entry changes (matching
 * {@link TableDataAccessor#readAll()} scope) as well as explicit {@link #invalidate(String)} calls
 * from {@link TableDataAccessor#write} (covering same-size/same-mtime refreshes).
 */
public final class TableHashIndex {

	public record TableMatch(int order, String tableName, String folderName) {
	}

	public record TableEntry(int order, String tableUrl, String tableName, String folderName) {
	}

	private record FileStamp(String name, long size, long mtimeNanos, boolean directory) {
	}

	private record CacheKey(String normalizedDir, List<String> urls, long generation, List<FileStamp> files) {
	}

	private record CachedEntry(
			CacheKey key,
			Map<String, List<TableEntry>> md5Index,
			Map<String, List<TableEntry>> sha256Index) {

		TableMatch find(String md5, String sha256) {
			List<TableEntry> md5List = isNonEmpty(md5) ? md5Index.get(md5) : null;
			List<TableEntry> shaList = isNonEmpty(sha256) ? sha256Index.get(sha256) : null;
			TableEntry md5Hit = (md5List != null && !md5List.isEmpty()) ? md5List.get(0) : null;
			TableEntry shaHit = (shaList != null && !shaList.isEmpty()) ? shaList.get(0) : null;
			TableEntry best;
			if (md5Hit == null) {
				best = shaHit;
			} else if (shaHit == null) {
				best = md5Hit;
			} else {
				best = md5Hit.order() <= shaHit.order() ? md5Hit : shaHit;
			}
			return best != null ? new TableMatch(best.order(), best.tableName(), best.folderName()) : null;
		}

		List<TableEntry> findAll(String md5, String sha256) {
			List<TableEntry> md5List = isNonEmpty(md5) ? md5Index.get(md5) : null;
			List<TableEntry> shaList = isNonEmpty(sha256) ? sha256Index.get(sha256) : null;
			if ((md5List == null || md5List.isEmpty()) && (shaList == null || shaList.isEmpty())) {
				return List.of();
			}
			int cap = (md5List != null ? md5List.size() : 0) + (shaList != null ? shaList.size() : 0);
			List<TableEntry> merged = new ArrayList<>(cap);
			java.util.Set<String> seenKeys = new java.util.HashSet<>(Math.max(16, cap * 2));
			int i = 0;
			int j = 0;
			int mLen = md5List != null ? md5List.size() : 0;
			int sLen = shaList != null ? shaList.size() : 0;
			int lastOrder = -1;
			while (i < mLen || j < sLen) {
				TableEntry next;
				if (j >= sLen || (i < mLen && md5List.get(i).order() <= shaList.get(j).order())) {
					next = md5List.get(i++);
				} else {
					next = shaList.get(j++);
				}
				if (next.order() == lastOrder) {
					continue;
				}
				lastOrder = next.order();
				String dedupKey = next.tableUrl() + "\0" + next.tableName() + "\0" + next.folderName();
				if (seenKeys.add(dedupKey)) {
					merged.add(next);
				}
			}
			return Collections.unmodifiableList(merged);
		}
	}

	private static final ConcurrentHashMap<String, AtomicLong> generations = new ConcurrentHashMap<>();
	private static final Object cacheLock = new Object();
	private static CachedEntry cached;
	private static final AtomicLong buildCount = new AtomicLong();

	private TableHashIndex() {
	}

	static void invalidate(String tabledir) {
		if (tabledir == null) {
			return;
		}
		String norm = normalizeDir(tabledir);
		generations.computeIfAbsent(norm, k -> new AtomicLong()).incrementAndGet();
		synchronized (cacheLock) {
			if (cached != null && cached.key().normalizedDir().equals(norm)) {
				cached = null;
			}
		}
	}

	public static void clearCacheForTest() {
		generations.clear();
		buildCount.set(0);
		synchronized (cacheLock) {
			cached = null;
		}
	}

	public static long buildCountForTest() {
		return buildCount.get();
	}

	static TableMatch lookup(String tabledir, String[] urls, SongData song) {
		if (tabledir == null || urls == null || urls.length == 0 || song == null) {
			return null;
		}
		final String md5 = song.getMd5();
		final String sha256 = song.getSha256();
		if (!isNonEmpty(md5) && !isNonEmpty(sha256)) {
			return null;
		}
		CachedEntry entry = getOrBuildIndex(tabledir, urls);
		return entry != null ? entry.find(md5, sha256) : null;
	}

	/**
	 * Returns all matching difficulty table entries for {@code song} in deterministic
	 * URL -> file-traversal -> folder -> chart order, deduplicating dual MD5/SHA-256 matches
	 * and repeated {@code (tableUrl, tableName, folderName)} entries (keeping earliest order).
	 */
	public static List<TableEntry> lookupAll(String tabledir, String[] urls, SongData song) {
		if (tabledir == null || urls == null || urls.length == 0 || song == null) {
			return List.of();
		}
		final String md5 = song.getMd5();
		final String sha256 = song.getSha256();
		if (!isNonEmpty(md5) && !isNonEmpty(sha256)) {
			return List.of();
		}
		CachedEntry entry = getOrBuildIndex(tabledir, urls);
		return entry != null ? entry.findAll(md5, sha256) : List.of();
	}

	private static CachedEntry getOrBuildIndex(String tabledir, String[] urls) {
		final String normDir = normalizeDir(tabledir);
		final long genBefore = generationOf(normDir);
		final List<String> urlList = copyUrls(urls);
		final List<Path> listedPaths = new ArrayList<>();
		final List<FileStamp> stamps = fingerprintDirectory(Paths.get(tabledir), listedPaths);
		if (stamps == null) {
			return null;
		}

		final CacheKey key = new CacheKey(normDir, urlList, genBefore, stamps);
		synchronized (cacheLock) {
			if (cached != null && cached.key().equals(key)) {
				return cached;
			}
		}

		// Parse all entries in tabledir (matching TableDataAccessor.readAllExcept(null) scope).
		List<TableData> parsedTables = new ArrayList<>(listedPaths.size());
		boolean cacheable = true;
		for (Path path : listedPaths) {
			TableData td = TableData.read(path);
			if (td != null) {
				parsedTables.add(td);
			} else if (!Files.isDirectory(path)) {
				String fname = path.getFileName().toString().toLowerCase();
				if (fname.endsWith(".bmt") || fname.endsWith(".json")) {
					// A table file failed to parse (e.g. concurrent write in progress); return best-effort
					// without poisoning the cache.
					cacheable = false;
				}
			}
		}

		Map<String, List<TableEntry>> md5Index = new HashMap<>();
		Map<String, List<TableEntry>> sha256Index = new HashMap<>();
		int nextOrder = 0;
		for (String url : urlList) {
			if (url == null) {
				continue;
			}
			for (TableData td : parsedTables) {
				if (url.equals(td.getUrl())) {
					TableFolder[] folders = td.getFolder();
					if (folders == null) {
						continue;
					}
					String tableName = td.getName() != null ? td.getName() : "";
					for (TableFolder tf : folders) {
						if (tf == null) {
							continue;
						}
						SongData[] songs = tf.getSong();
						if (songs == null) {
							continue;
						}
						String folderName = tf.getName() != null ? tf.getName() : "";
						for (SongData ts : songs) {
							if (ts == null) {
								continue;
							}
							int order = nextOrder++;
							TableEntry match = new TableEntry(order, url, tableName, folderName);
							if (isNonEmpty(ts.getMd5())) {
								md5Index.computeIfAbsent(ts.getMd5(), k -> new ArrayList<>(1)).add(match);
							}
							if (isNonEmpty(ts.getSha256())) {
								sha256Index.computeIfAbsent(ts.getSha256(), k -> new ArrayList<>(1)).add(match);
							}
						}
					}
				}
			}
		}

		buildCount.incrementAndGet();
		CachedEntry built = new CachedEntry(key, md5Index, sha256Index);
		if (cacheable && generationOf(normDir) == genBefore) {
			synchronized (cacheLock) {
				if (generationOf(normDir) == genBefore) {
					cached = built;
				}
			}
		}
		return built;
	}

	private static List<FileStamp> fingerprintDirectory(Path dir, List<Path> listedOut) {
		List<Path> entries = new ArrayList<>();
		try (Stream<Path> stream = Files.list(dir)) {
			stream.forEach(entries::add);
		} catch (IOException e) {
			return null;
		}
		// Preserve Files.list(dir) traversal order so duplicate-URL/hash first-hit precedence
		// matches TableDataAccessor.readAllExcept(null), and capture that order in the fingerprint.
		List<FileStamp> stamps = new ArrayList<>(entries.size());
		for (Path p : entries) {
			listedOut.add(p);
			try {
				BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
				stamps.add(new FileStamp(
						p.getFileName().toString(),
						attrs.size(),
						attrs.lastModifiedTime().toInstant().getEpochSecond() * 1_000_000_000L
								+ attrs.lastModifiedTime().toInstant().getNano(),
						attrs.isDirectory()));
			} catch (IOException e) {
				// Entry disappeared/changed mid-scan; mark non-matching ephemeral stamp.
				stamps.add(new FileStamp(p.getFileName().toString(), -1L, System.nanoTime(), false));
			}
		}
		return Collections.unmodifiableList(stamps);
	}

	private static List<String> copyUrls(String[] urls) {
		List<String> copy = new ArrayList<>(urls.length);
		for (String url : urls) {
			copy.add(url);
		}
		return Collections.unmodifiableList(copy);
	}

	private static long generationOf(String normDir) {
		AtomicLong counter = generations.get(normDir);
		return counter != null ? counter.get() : 0L;
	}

	private static String normalizeDir(String tabledir) {
		try {
			return Paths.get(tabledir).toAbsolutePath().normalize().toString();
		} catch (RuntimeException e) {
			return Objects.toString(tabledir, "");
		}
	}

	private static boolean isNonEmpty(String s) {
		return s != null && !s.isEmpty();
	}
}
