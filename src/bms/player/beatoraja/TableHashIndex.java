package bms.player.beatoraja;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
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

	public enum CourseSource {
		TABLE,
		LOCAL_TABLE,
		LOCAL_COURSE
	}

	/**
	 * 1-based stage membership ({@code stageIndex} in {@code 1..totalStages}) for pure-hash course lookup.
	 * Retains exact provenance ({@code source}, {@code sourceFile}, {@code courseIndex}, and target slot hashes)
	 * so duplicate course names across tables, same-table courses, or standalone JSON files always resolve accurately.
	 */
	public record CourseEntry(
			int order,
			CourseSource source,
			String tableUrl,
			String tableName,
			String sourceFile,
			int courseIndex,
			String courseName,
			int stageIndex,
			int totalStages,
			String slotMd5,
			String slotSha256) {

		public CourseEntry(int order, String tableUrl, String tableName, String courseName, int stageIndex, int totalStages) {
			this(order,
					(tableUrl != null && !tableUrl.isEmpty()) ? CourseSource.TABLE : CourseSource.LOCAL_COURSE,
					tableUrl != null ? tableUrl : "",
					tableName != null ? tableName : "",
					"",
					-1,
					courseName != null ? courseName : "",
					stageIndex,
					totalStages,
					"",
					"");
		}

		public boolean matchesCourse(CourseData cd) {
			if (cd == null) {
				return false;
			}
			return matchesSongs(cd.getSong(), cd.getName());
		}

		public boolean matchesSongs(SongData[] songs, String candidateName) {
			String normalizedCandidate = candidateName != null ? candidateName : "";
			String expectedName = courseName != null ? courseName : "";
			if (!expectedName.equals(normalizedCandidate)) {
				return false;
			}
			if (songs == null || songs.length != totalStages) {
				return false;
			}
			int idx = stageIndex - 1;
			if (idx < 0 || idx >= songs.length || songs[idx] == null) {
				return false;
			}
			boolean hasMd5 = slotMd5 != null && !slotMd5.isEmpty();
			boolean hasSha = slotSha256 != null && !slotSha256.isEmpty();
			if (!hasMd5 && !hasSha) {
				return true;
			}
			String candMd5 = normalizeHash(songs[idx].getMd5());
			String candSha = normalizeHash(songs[idx].getSha256());
			if (hasMd5 && slotMd5.equals(candMd5)) {
				return true;
			}
			if (hasSha && slotSha256.equals(candSha)) {
				return true;
			}
			return false;
		}
	}

	private record FileStamp(String name, long size, long mtimeNanos, boolean directory) {
	}

	private record CacheKey(String normalizedDir, List<String> urls, long generation, List<FileStamp> files) {
	}

	private record CourseDirCacheKey(String normalizedDir, long generation, List<FileStamp> files) {
	}

	private record CachedEntry(
			CacheKey key,
			Map<String, List<TableEntry>> md5Index,
			Map<String, List<TableEntry>> sha256Index,
			Map<String, List<CourseEntry>> courseMd5Index,
			Map<String, List<CourseEntry>> courseSha256Index) {

		TableMatch find(String md5, String sha256) {
			List<TableEntry> md5List = md5 != null ? md5Index.get(md5) : null;
			List<TableEntry> shaList = sha256 != null ? sha256Index.get(sha256) : null;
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
			List<TableEntry> md5List = md5 != null ? md5Index.get(md5) : null;
			List<TableEntry> shaList = sha256 != null ? sha256Index.get(sha256) : null;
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

		List<CourseEntry> findCourses(String md5, String sha256) {
			return mergeCourseHits(
					md5 != null ? courseMd5Index.get(md5) : null,
					sha256 != null ? courseSha256Index.get(sha256) : null);
		}
	}

	private record CachedCourseDir(
			CourseDirCacheKey key,
			Map<String, List<CourseEntry>> courseMd5Index,
			Map<String, List<CourseEntry>> courseSha256Index) {

		List<CourseEntry> findCourses(String md5, String sha256) {
			return mergeCourseHits(
					md5 != null ? courseMd5Index.get(md5) : null,
					sha256 != null ? courseSha256Index.get(sha256) : null);
		}
	}

	private static final String[] EMPTY_URLS = new String[0];
	private static final ConcurrentHashMap<String, AtomicLong> generations = new ConcurrentHashMap<>();
	private static final Object cacheLock = new Object();
	private static CachedEntry cached;
	private static final ConcurrentHashMap<String, AtomicLong> courseGenerations = new ConcurrentHashMap<>();
	private static final Object courseCacheLock = new Object();
	private static CachedCourseDir cachedCourseDir;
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

	public static void invalidateCourses(String coursedir) {
		if (coursedir == null) {
			return;
		}
		String norm = normalizeDir(coursedir);
		courseGenerations.computeIfAbsent(norm, k -> new AtomicLong()).incrementAndGet();
		synchronized (courseCacheLock) {
			if (cachedCourseDir != null && cachedCourseDir.key().normalizedDir().equals(norm)) {
				cachedCourseDir = null;
			}
		}
	}

	public static void clearCacheForTest() {
		generations.clear();
		courseGenerations.clear();
		buildCount.set(0);
		synchronized (cacheLock) {
			cached = null;
		}
		synchronized (courseCacheLock) {
			cachedCourseDir = null;
		}
	}

	public static long buildCountForTest() {
		return buildCount.get();
	}

	static TableMatch lookup(String tabledir, String[] urls, SongData song) {
		if (tabledir == null || urls == null || urls.length == 0 || song == null) {
			return null;
		}
		final String md5 = normalizeHash(song.getMd5());
		final String sha256 = normalizeHash(song.getSha256());
		if (md5 == null && sha256 == null) {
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
		final String md5 = normalizeHash(song.getMd5());
		final String sha256 = normalizeHash(song.getSha256());
		if (md5 == null && sha256 == null) {
			return List.of();
		}
		CachedEntry entry = getOrBuildIndex(tabledir, urls);
		return entry != null ? entry.findAll(md5, sha256) : List.of();
	}

	public static List<CourseEntry> lookupCourses(String tabledir, String[] urls, SongData song) {
		return lookupCourses(tabledir, urls, null, song);
	}

	/**
	 * Pure-hash reverse lookup for course stages matching {@code song} across configured table URLs,
	 * {@link LocalTableFile#FILE_NAME} in {@code tabledir}, and standalone JSON courses in {@code coursedir}.
	 * Strictly read-only: never creates directories and never falls back to title matching.
	 * Preserves all duplicate stage appearances while deduplicating exact dual MD5+SHA-256 hits on the same stage slot.
	 */
	public static List<CourseEntry> lookupCourses(String tabledir, String[] urls, String coursedir, SongData song) {
		if (song == null) {
			return List.of();
		}
		final String md5 = normalizeHash(song.getMd5());
		final String sha256 = normalizeHash(song.getSha256());
		if (md5 == null && sha256 == null) {
			return List.of();
		}
		List<CourseEntry> tableHits = List.of();
		if (tabledir != null && !tabledir.isEmpty()) {
			CachedEntry entry = getOrBuildIndex(tabledir, urls != null ? urls : EMPTY_URLS);
			if (entry != null) {
				tableHits = entry.findCourses(md5, sha256);
			}
		}
		List<CourseEntry> dirHits = List.of();
		if (coursedir != null && !coursedir.isEmpty()) {
			CachedCourseDir courseDir = getOrBuildCourseDirIndex(coursedir);
			if (courseDir != null) {
				dirHits = courseDir.findCourses(md5, sha256);
			}
		}
		if (dirHits.isEmpty()) {
			return tableHits;
		}
		if (tableHits.isEmpty()) {
			return dirHits;
		}
		List<CourseEntry> combined = new ArrayList<>(tableHits.size() + dirHits.size());
		combined.addAll(tableHits);
		int baseOrder = tableHits.get(tableHits.size() - 1).order() + 1;
		for (CourseEntry hit : dirHits) {
			combined.add(new CourseEntry(
					baseOrder + hit.order(),
					hit.source(),
					hit.tableUrl(),
					hit.tableName(),
					hit.sourceFile(),
					hit.courseIndex(),
					hit.courseName(),
					hit.stageIndex(),
					hit.totalStages(),
					hit.slotMd5(),
					hit.slotSha256()));
		}
		return Collections.unmodifiableList(combined);
	}

	private static List<CourseEntry> mergeCourseHits(List<CourseEntry> md5List, List<CourseEntry> shaList) {
		if ((md5List == null || md5List.isEmpty()) && (shaList == null || shaList.isEmpty())) {
			return List.of();
		}
		int mLen = md5List != null ? md5List.size() : 0;
		int sLen = shaList != null ? shaList.size() : 0;
		List<CourseEntry> merged = new ArrayList<>(mLen + sLen);
		int i = 0;
		int j = 0;
		int lastOrder = -1;
		while (i < mLen || j < sLen) {
			CourseEntry next;
			if (j >= sLen || (i < mLen && md5List.get(i).order() <= shaList.get(j).order())) {
				next = md5List.get(i++);
			} else {
				next = shaList.get(j++);
			}
			if (next.order() == lastOrder) {
				continue;
			}
			lastOrder = next.order();
			merged.add(next);
		}
		return Collections.unmodifiableList(merged);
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
		List<String> parsedTableFiles = new ArrayList<>(listedPaths.size());
		TableData localTableData = null;
		String localTableFile = "";
		boolean cacheable = true;
		for (Path path : listedPaths) {
			TableData td = TableData.read(path);
			if (td != null) {
				String normalizedPath = path.toAbsolutePath().normalize().toString();
				parsedTables.add(td);
				parsedTableFiles.add(normalizedPath);
				if (localTableData == null && path.getFileName().toString().equalsIgnoreCase(LocalTableFile.FILE_NAME)) {
					localTableData = td;
					localTableFile = normalizedPath;
				}
			} else if (!Files.isDirectory(path)) {
				String fname = path.getFileName().toString().toLowerCase(Locale.ROOT);
				if (fname.endsWith(".bmt") || fname.endsWith(".json")) {
					// A table file failed to parse (e.g. concurrent write in progress); return best-effort
					// without poisoning the cache.
					cacheable = false;
				}
			}
		}

		Map<String, List<TableEntry>> md5Index = new HashMap<>();
		Map<String, List<TableEntry>> sha256Index = new HashMap<>();
		Map<String, List<CourseEntry>> courseMd5Index = new HashMap<>();
		Map<String, List<CourseEntry>> courseSha256Index = new HashMap<>();
		IdentityHashMap<TableData, Boolean> courseIndexed = new IdentityHashMap<>();
		int nextOrder = 0;
		int[] nextCourseOrder = { 0 };
		for (String url : urlList) {
			if (url == null) {
				continue;
			}
			for (int t = 0; t < parsedTables.size(); t++) {
				TableData td = parsedTables.get(t);
				String tableFile = parsedTableFiles.get(t);
				if (url.equals(td.getUrl())) {
					String tableName = td.getName() != null ? td.getName() : "";
					TableFolder[] folders = td.getFolder();
					if (folders != null) {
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
								String md5 = normalizeHash(ts.getMd5());
								String sha256 = normalizeHash(ts.getSha256());
								if (md5 != null) {
									md5Index.computeIfAbsent(md5, k -> new ArrayList<>(1)).add(match);
								}
								if (sha256 != null) {
									sha256Index.computeIfAbsent(sha256, k -> new ArrayList<>(1)).add(match);
								}
							}
						}
					}
					indexTableCourses(
							td.getCourse(),
							CourseSource.TABLE,
							url,
							tableName,
							tableFile,
							nextCourseOrder,
							courseMd5Index,
							courseSha256Index);
					courseIndexed.put(td, Boolean.TRUE);
				}
			}
		}
		if (localTableData != null && !courseIndexed.containsKey(localTableData)) {
			String localUrl = localTableData.getUrl() != null ? localTableData.getUrl() : "";
			String localName = localTableData.getName() != null ? localTableData.getName() : "";
			indexTableCourses(
					localTableData.getCourse(),
					CourseSource.LOCAL_TABLE,
					localUrl,
					localName,
					localTableFile,
					nextCourseOrder,
					courseMd5Index,
					courseSha256Index);
		}

		buildCount.incrementAndGet();
		CachedEntry built = new CachedEntry(key, md5Index, sha256Index, courseMd5Index, courseSha256Index);
		if (cacheable && generationOf(normDir) == genBefore) {
			synchronized (cacheLock) {
				if (generationOf(normDir) == genBefore) {
					cached = built;
				}
			}
		}
		return built;
	}

	private static CachedCourseDir getOrBuildCourseDirIndex(String coursedir) {
		final Path dir = Paths.get(coursedir);
		if (!Files.isDirectory(dir)) {
			return null;
		}
		final String normDir = normalizeDir(coursedir);
		final long genBefore = courseGenerationOf(normDir);
		final List<Path> listedPaths = new ArrayList<>();
		final List<FileStamp> stamps = fingerprintDirectory(dir, listedPaths);
		if (stamps == null) {
			return null;
		}

		final CourseDirCacheKey key = new CourseDirCacheKey(normDir, genBefore, stamps);
		synchronized (courseCacheLock) {
			if (cachedCourseDir != null && cachedCourseDir.key().equals(key)) {
				return cachedCourseDir;
			}
		}

		List<Path> jsonFiles = new ArrayList<>();
		for (Path p : listedPaths) {
			String name = p.getFileName().toString();
			if (Files.isRegularFile(p) && name.length() > 5 && name.toLowerCase(Locale.ROOT).endsWith(".json")) {
				jsonFiles.add(p);
			}
		}
		jsonFiles.sort(Comparator.comparing((Path p) -> p.getFileName().toString().toLowerCase(Locale.ROOT))
				.thenComparing(p -> p.getFileName().toString()));

		Map<String, List<CourseEntry>> courseMd5Index = new HashMap<>();
		Map<String, List<CourseEntry>> courseSha256Index = new HashMap<>();
		int[] nextCourseOrder = { 0 };
		for (Path p : jsonFiles) {
			String fileName = p.getFileName().toString();
			String stem = fileName.substring(0, fileName.length() - 5);
			CourseData[] courses = CourseDataAccessor.readFileReadOnly(p);
			indexTableCourses(
					courses,
					CourseSource.LOCAL_COURSE,
					"",
					"COURSE / " + stem,
					p.toAbsolutePath().normalize().toString(),
					nextCourseOrder,
					courseMd5Index,
					courseSha256Index);
		}

		CachedCourseDir built = new CachedCourseDir(key, courseMd5Index, courseSha256Index);
		if (courseGenerationOf(normDir) == genBefore) {
			synchronized (courseCacheLock) {
				if (courseGenerationOf(normDir) == genBefore) {
					cachedCourseDir = built;
				}
			}
		}
		return built;
	}

	private static void indexTableCourses(
			CourseData[] courses,
			CourseSource source,
			String tableUrl,
			String tableName,
			String sourceFile,
			int[] nextCourseOrder,
			Map<String, List<CourseEntry>> courseMd5Index,
			Map<String, List<CourseEntry>> courseSha256Index) {
		if (courses == null || courses.length == 0) {
			return;
		}
		final String safeUrl = tableUrl != null ? tableUrl : "";
		final String safeTableName = tableName != null ? tableName : "";
		final String safeSourceFile = sourceFile != null ? sourceFile : "";
		for (int courseIdx = 0; courseIdx < courses.length; courseIdx++) {
			CourseData cd = courses[courseIdx];
			if (cd == null) {
				continue;
			}
			SongData[] songs = cd.getSong();
			if (songs == null || songs.length == 0) {
				continue;
			}
			String courseName = cd.getName() != null ? cd.getName() : "";
			for (int stage = 0; stage < songs.length; stage++) {
				SongData cs = songs[stage];
				if (cs == null) {
					continue;
				}
				String md5 = normalizeHash(cs.getMd5());
				String sha256 = normalizeHash(cs.getSha256());
				if (md5 == null && sha256 == null) {
					continue;
				}
				int order = nextCourseOrder[0]++;
				CourseEntry entry = new CourseEntry(
						order,
						source,
						safeUrl,
						safeTableName,
						safeSourceFile,
						courseIdx,
						courseName,
						stage + 1,
						songs.length,
						md5 != null ? md5 : "",
						sha256 != null ? sha256 : "");
				if (md5 != null) {
					courseMd5Index.computeIfAbsent(md5, k -> new ArrayList<>(1)).add(entry);
				}
				if (sha256 != null) {
					courseSha256Index.computeIfAbsent(sha256, k -> new ArrayList<>(1)).add(entry);
				}
			}
		}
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

	private static long courseGenerationOf(String normDir) {
		AtomicLong counter = courseGenerations.get(normDir);
		return counter != null ? counter.get() : 0L;
	}

	private static String normalizeDir(String tabledir) {
		try {
			return Paths.get(tabledir).toAbsolutePath().normalize().toString();
		} catch (RuntimeException e) {
			return Objects.toString(tabledir, "");
		}
	}

	private static String normalizeHash(String s) {
		if (s == null) {
			return null;
		}
		final String trimmed = s.trim();
		return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
	}
}
