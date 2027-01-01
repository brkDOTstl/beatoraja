package bms.player.beatoraja.mod.arena;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import bms.player.beatoraja.TableData;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.archive.SongArchives;

/**
 * Candidate chart filter, deduplicator, table-order sorter, and pre-load file integrity verifier.
 * <p>
 * Rules enforced (T859 / T1062):
 * <ul>
 *   <li>Identity is strictly SHA-256 (preferred) or MD5 fallback when SHA-256 is absent.</li>
 *   <li>Same title with different hashes are kept distinct; identical hash across multiple local
 *       paths is collapsed to one readable candidate entry.</li>
 *   <li>Difficulty table ordering uses actual {@link TableData} folder order rather than lexical
 *       string sorting on {@code sl}/{@code st} labels.</li>
 *   <li>Online intersection exchanges SHA-256 hashes only; local paths never cross the wire.</li>
 * </ul>
 */
public final class ArenaCandidatePool {

	private final List<ArenaModels.ArenaCandidate> candidates;
	private final Map<String, ArenaModels.ArenaCandidate> byCanonicalKey;
	private final Map<String, ArenaModels.ArenaCandidate> bySha256;

	private ArenaCandidatePool(List<ArenaModels.ArenaCandidate> candidates) {
		this.candidates = List.copyOf(candidates);
		final Map<String, ArenaModels.ArenaCandidate> keyMap = new LinkedHashMap<>();
		final Map<String, ArenaModels.ArenaCandidate> shaMap = new HashMap<>();
		for (ArenaModels.ArenaCandidate c : this.candidates) {
			keyMap.put(c.identity().canonicalKey(), c);
			if (c.identity().hasSha256()) {
				shaMap.put(c.identity().wireSha256(), c);
			}
		}
		this.byCanonicalKey = Map.copyOf(keyMap);
		this.bySha256 = Map.copyOf(shaMap);
	}

	public static ArenaCandidatePool empty() {
		return new ArenaCandidatePool(List.of());
	}

	/**
	 * Builds a deduplicated, mode-filtered candidate pool from {@link SongData} entries and an
	 * optional {@link TableData} for real difficulty folder ordering.
	 *
	 * @param songs             local song rows (from {@code SongDatabaseAccessor})
	 * @param requiredModeId    BMS {@code Mode.id} (e.g. {@code Mode.BEAT_7K.id == 7}), or {@code <= 0} for any
	 * @param table             optional difficulty table supplying real folder order & labels
	 * @param allowedFolders    optional set of table folder names to restrict the range (null/empty = all)
	 * @param requireReadable   when {@code true}, keeps only paths that currently exist on disk
	 */
	public static ArenaCandidatePool build(
			Collection<SongData> songs,
			int requiredModeId,
			TableData table,
			Set<String> allowedFolders,
			boolean requireReadable) {
		if (songs == null || songs.isEmpty()) {
			return empty();
		}

		final Map<String, TableSlot> tableSlots = indexTable(table, allowedFolders);
		final boolean filterByTable = table != null && !tableSlots.isEmpty();
		final boolean hasFolderRestriction = table != null && allowedFolders != null && !allowedFolders.isEmpty();

		final Map<String, ArenaModels.ArenaCandidate> deduped = new LinkedHashMap<>();
		for (SongData song : songs) {
			if (song == null) {
				continue;
			}
			if (requiredModeId > 0 && song.getMode() != requiredModeId) {
				continue;
			}
			final ArenaChartIdentity id = ArenaChartIdentity.fromSongData(song);
			if (!id.isValid()) {
				continue;
			}
			final TableSlot slot = lookupTableSlot(tableSlots, id);
			if (hasFolderRestriction && slot == null) {
				continue;
			}
			if (filterByTable && slot == null && allowedFolders != null) {
				continue;
			}

			final List<Path> rowPaths = collectPathsFromSong(song);
			final Path resolvedPath;
			if (requireReadable) {
				resolvedPath = firstReadablePath(rowPaths);
				if (resolvedPath == null) {
					continue;
				}
			} else {
				// Zero filesystem/archive I/O when caller deferred readability checks (#delivery #1854).
				resolvedPath = rowPaths.isEmpty() ? null : rowPaths.get(0);
			}

			final String key = id.canonicalKey();
			final ArenaModels.ArenaCandidate existing = deduped.get(key);
			if (existing != null) {
				// Preserve all unique local paths across duplicate-SHA SQLite rows (#delivery #1871/#1872)
				// without mutating any SongData object from the DB.
				deduped.put(key, existing.withAdditionalPaths(rowPaths, song));
				continue;
			}

			final List<Path> orderedPaths = requireReadable
					? prioritizePath(rowPaths, resolvedPath)
					: rowPaths;
			final String diffLabel = slot != null ? slot.folderName : ("Lv." + song.getLevel());
			final int tableOrder = slot != null ? slot.order : Integer.MAX_VALUE;
			deduped.put(key, new ArenaModels.ArenaCandidate(
					id,
					song.getTitle(),
					song.getSubtitle(),
					song.getArtist(),
					song.getMode(),
					song.getLevel(),
					song.getNotes(),
					song.getMinbpm(),
					song.getMaxbpm(),
					diffLabel,
					tableOrder,
					resolvedPath,
					song,
					orderedPaths));
		}

		final List<ArenaModels.ArenaCandidate> sorted = new ArrayList<>(deduped.values());
		sorted.sort(Comparator
				.comparingInt(ArenaModels.ArenaCandidate::tableSortOrder)
				.thenComparingInt(ArenaModels.ArenaCandidate::level)
				.thenComparing(ArenaModels.ArenaCandidate::fullTitle, String.CASE_INSENSITIVE_ORDER)
				.thenComparing(c -> c.identity().canonicalKey()));
		return new ArenaCandidatePool(sorted);
	}

	/**
	 * Builds a pool directly from already-constructed candidates (useful for unit tests and online mocks).
	 */
	public static ArenaCandidatePool fromCandidates(List<ArenaModels.ArenaCandidate> raw) {
		if (raw == null || raw.isEmpty()) {
			return empty();
		}
		final Map<String, ArenaModels.ArenaCandidate> deduped = new LinkedHashMap<>();
		for (ArenaModels.ArenaCandidate c : raw) {
			if (c != null && c.identity().isValid()) {
				deduped.putIfAbsent(c.identity().canonicalKey(), c);
			}
		}
		return new ArenaCandidatePool(new ArrayList<>(deduped.values()));
	}

	public List<ArenaModels.ArenaCandidate> candidates() {
		return candidates;
	}

	public boolean isEmpty() {
		return candidates.isEmpty();
	}

	public int size() {
		return candidates.size();
	}

	public ArenaModels.ArenaCandidate findByKey(String canonicalKey) {
		return canonicalKey == null ? null : byCanonicalKey.get(canonicalKey);
	}

	public ArenaModels.ArenaCandidate findBySha256(String sha256) {
		final String norm = ArenaChartIdentity.normalizeHex(sha256, 64);
		return norm.isEmpty() ? null : bySha256.get(norm);
	}

	/**
	 * Returns only SHA-256 hashes (bounded by {@code maxHashes}) for online room intersection.
	 * Local file paths, titles, and non-SHA256 entries are never exported.
	 */
	public List<String> exportWireSha256List(int maxHashes) {
		final int limit = Math.max(0, maxHashes);
		final List<String> out = new ArrayList<>(Math.min(limit, candidates.size()));
		for (ArenaModels.ArenaCandidate c : candidates) {
			if (out.size() >= limit) {
				break;
			}
			if (c.identity().hasSha256()) {
				out.add(c.identity().wireSha256());
			}
		}
		return List.copyOf(out);
	}

	/**
	 * Restricts this pool to charts whose SHA-256 appears in the online room's common intersection.
	 */
	public ArenaCandidatePool intersectBySha256(Collection<String> commonSha256s) {
		if (commonSha256s == null || commonSha256s.isEmpty() || candidates.isEmpty()) {
			return empty();
		}
		final Set<String> allowed = new HashSet<>();
		for (String raw : commonSha256s) {
			final String norm = ArenaChartIdentity.normalizeHex(raw, 64);
			if (!norm.isEmpty()) {
				allowed.add(norm);
			}
		}
		final List<ArenaModels.ArenaCandidate> filtered = new ArrayList<>();
		for (ArenaModels.ArenaCandidate c : candidates) {
			if (c.identity().hasSha256() && allowed.contains(c.identity().wireSha256())) {
				filtered.add(c);
			}
		}
		return new ArenaCandidatePool(filtered);
	}

	/**
	 * Fast existence/readability check invoked during directory-level filtering (#delivery #1494/#1495):
	 * hides candidates whose local file or archive entry disappeared after initial pooling without per-frame disk I/O.
	 */
	public static boolean isLocalChartReadable(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null || !candidate.identity().isValid()) {
			return false;
		}
		final List<Path> paths = allCandidatePaths(candidate);
		if (paths.isEmpty()) {
			return candidate.localPath() == null;
		}
		return resolveReadablePath(candidate) != null;
	}

	/**
	 * Fast browse-time container check for directory filtering (#general #1422 / #delivery #1871):
	 * avoids opening and decompressing every {@code .zip/.bmsz/.rar} archive entry on folder browse by
	 * caching container file existence across all aggregated paths for the chart, while full entry +
	 * hash verification still runs before lock and play.
	 */
	public static boolean isFastBrowseCandidateReadable(
			ArenaModels.ArenaCandidate candidate,
			Map<Path, Boolean> archiveContainerCache) {
		if (candidate == null || !candidate.identity().isValid()) {
			return false;
		}
		final List<Path> paths = allCandidatePaths(candidate);
		if (paths.isEmpty()) {
			return candidate.localPath() == null;
		}
		for (Path p : paths) {
			if (isFastPathReadable(p, archiveContainerCache)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isFastPathReadable(Path path, Map<Path, Boolean> archiveContainerCache) {
		if (path == null) {
			return false;
		}
		final Path archive = SongArchives.archivePath(path);
		if (archive != null) {
			if (archiveContainerCache != null) {
				return archiveContainerCache.computeIfAbsent(archive,
						a -> Files.isRegularFile(a) && Files.isReadable(a));
			}
			return Files.isRegularFile(archive) && Files.isReadable(archive);
		}
		return Files.isRegularFile(path) && Files.isReadable(path);
	}

	/**
	 * Resolves the first currently readable path for a candidate across its recorded {@code localPath},
	 * aggregated duplicate-row {@code candidatePaths}, and {@code songData.getAllPaths()}.
	 */
	public static Path resolveReadablePath(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null) {
			return null;
		}
		for (Path p : allCandidatePaths(candidate)) {
			if (isReadablePath(p)) {
				return p;
			}
		}
		return null;
	}

	/**
	 * Resolves the first candidate path that is BOTH currently readable (loose file or archive entry)
	 * AND matches the candidate's recorded SHA-256 (or MD5 fallback) hash (#delivery #1871/#1872).
	 * Continues searching subsequent aggregated paths if an earlier path is missing or modified.
	 */
	public static Path resolveVerifiedPlayablePath(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null || !candidate.identity().isValid()) {
			return null;
		}
		final boolean checkSha256 = candidate.identity().hasSha256();
		final String algorithm = checkSha256 ? "SHA-256" : "MD5";
		final String expected = checkSha256 ? candidate.identity().sha256() : candidate.identity().md5();
		for (Path p : allCandidatePaths(candidate)) {
			if (!isReadablePath(p)) {
				continue;
			}
			try {
				final String actual = hashFile(p, algorithm);
				if (expected.equals(actual)) {
					return p;
				}
			} catch (IOException ignored) {
				// Try next aggregated path if this path became unreadable mid-read.
			}
		}
		return null;
	}

	/**
	 * Resolves a verified playable path for lock/DECIDE/PLAY: enforces strict hash verification for
	 * DB-backed candidates ({@code localPath != null}) while keeping readability verification for
	 * synthetic test candidates ({@code localPath == null}).
	 */
	public static Path resolvePlayablePathForLaunch(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null || candidate.songData() == null) {
			return null;
		}
		if (candidate.localPath() != null) {
			return resolveVerifiedPlayablePath(candidate);
		}
		return resolveReadablePath(candidate);
	}

	/**
	 * Creates a fresh, independent playable {@link SongData} copy whose {@link SongData#getPath()}
	 * points to the verified readable path without mutating the original database {@link SongData}
	 * instance (#delivery #1871/#1872).
	 */
	public static SongData resolvePlayableSongData(ArenaModels.ArenaCandidate candidate) {
		final Path verified = resolvePlayablePathForLaunch(candidate);
		if (verified == null) {
			return null;
		}
		return copySongDataWithPath(candidate.songData(), verified);
	}

	/**
	 * Returns an updated {@link ArenaModels.ArenaCandidate} bound to the verified readable path and an
	 * independent playable {@link SongData} copy (never mutating the original database {@link SongData}).
	 * Pure metadata-only synthetic candidates ({@code localPath == null && songData == null}) are
	 * returned unchanged.
	 */
	public static ArenaModels.ArenaCandidate resolvePlayableCandidate(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null) {
			return null;
		}
		if (candidate.localPath() == null && candidate.songData() == null) {
			return candidate;
		}
		final Path verified = resolvePlayablePathForLaunch(candidate);
		if (verified == null) {
			return null;
		}
		final SongData playableSong = copySongDataWithPath(candidate.songData(), verified);
		final Path nextLocal = candidate.localPath() != null ? verified : null;
		return candidate.withResolvedPlayable(nextLocal, verified, playableSong);
	}

	/**
	 * Copies a {@link SongData} row into an independent instance bound strictly to {@code verifiedPath},
	 * leaving {@code original} completely unmodified (including its path list and lazy fields).
	 */
	public static SongData copySongDataWithPath(SongData original, Path verifiedPath) {
		if (original == null || verifiedPath == null) {
			return null;
		}
		final SongData copy = new SongData();
		copy.setTitle(original.getTitle());
		copy.setSubtitle(original.getSubtitle());
		copy.setGenre(original.getGenre());
		copy.setArtist(original.getArtist());
		copy.setSubartist(original.getSubartist());
		copy.setFavorite(original.getFavorite());
		copy.setTag(original.getTag());
		copy.setMd5(original.getMd5());
		copy.setSha256(original.getSha256());
		copy.setUrl(original.getUrl());
		copy.setAppendurl(original.getAppendurl());
		copy.setIpfs(original.getIpfs());
		copy.setAppendIpfs(original.getAppendIpfs());
		copy.setDate(original.getDate());
		copy.setAdddate(original.getAdddate());
		copy.setLevel(original.getLevel());
		copy.setMode(original.getMode());
		copy.setFeature(original.getFeature());
		copy.setDifficulty(original.getDifficulty());
		copy.setJudge(original.getJudge());
		copy.setMinbpm(original.getMinbpm());
		copy.setMaxbpm(original.getMaxbpm());
		copy.setLength(original.getLength());
		copy.setContent(original.getContent());
		copy.setNotes(original.getNotes());
		copy.setStagefile(original.getStagefile());
		copy.setBackbmp(original.getBackbmp());
		copy.setBanner(original.getBanner());
		copy.setPreview(original.getPreview());
		copy.setFolder(original.getFolder());
		copy.setParent(original.getParent());
		copy.setCharthash(original.getCharthash());
		if (original.getOrg_md5() != null) {
			copy.setOrg_md5(new ArrayList<>(original.getOrg_md5()));
		}
		copy.setInformation(original.getInformation());
		copy.setResourceCheck(original.getResourceCheck());
		copy.setResourceCheckLoaded(original.isResourceCheckLoaded());
		copy.setPath(verifiedPath.toString());
		return copy;
	}

	/**
	 * Checks readability for BOTH loose filesystem charts and {@link SongArchives} virtual archive
	 * paths ({@code !/} and {@code !-}) (#delivery #1497).
	 */
	public static boolean isReadablePath(Path path) {
		if (path == null) {
			return false;
		}
		if (Files.isRegularFile(path) && Files.isReadable(path)) {
			return true;
		}
		try (InputStream in = SongArchives.openStream(path)) {
			return in != null;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Verifies that at least one aggregated local/archive path for the candidate is readable and
	 * matches its recorded SHA-256 / MD5 hash before locking or entering PLAY.
	 */
	public static boolean verifyCandidateReadableAndUnchanged(ArenaModels.ArenaCandidate candidate) {
		return resolveVerifiedPlayablePath(candidate) != null;
	}

	/**
	 * Returns all unique candidate paths in priority order (zero filesystem/archive I/O).
	 */
	public static List<Path> allCandidatePaths(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null) {
			return List.of();
		}
		final LinkedHashSet<Path> unique = new LinkedHashSet<>();
		if (candidate.localPath() != null) {
			unique.add(candidate.localPath());
		}
		if (candidate.candidatePaths() != null) {
			for (Path p : candidate.candidatePaths()) {
				if (p != null) {
					unique.add(p);
				}
			}
		}
		if (candidate.songData() != null) {
			addSongPaths(unique, candidate.songData());
		}
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	static List<Path> collectCandidatePaths(Path primary, SongData song, List<Path> extra) {
		final LinkedHashSet<Path> unique = new LinkedHashSet<>();
		if (primary != null) {
			unique.add(primary);
		}
		if (extra != null) {
			for (Path p : extra) {
				if (p != null) {
					unique.add(p);
				}
			}
		}
		if (song != null) {
			addSongPaths(unique, song);
		}
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	static List<Path> mergeCandidatePaths(List<Path> existing, Path primary, List<Path> extra) {
		final LinkedHashSet<Path> unique = new LinkedHashSet<>();
		if (primary != null) {
			unique.add(primary);
		}
		if (existing != null) {
			for (Path p : existing) {
				if (p != null) {
					unique.add(p);
				}
			}
		}
		if (extra != null) {
			for (Path p : extra) {
				if (p != null) {
					unique.add(p);
				}
			}
		}
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	static List<Path> prioritizePath(List<Path> existing, Path first) {
		final LinkedHashSet<Path> unique = new LinkedHashSet<>();
		if (first != null) {
			unique.add(first);
		}
		if (existing != null) {
			for (Path p : existing) {
				if (p != null) {
					unique.add(p);
				}
			}
		}
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	public static String hashFile(Path path, String algorithm) throws IOException {
		try {
			final MessageDigest md = MessageDigest.getInstance(algorithm);
			final byte[] buf = new byte[16384];
			try (InputStream in = SongArchives.openStream(path)) {
				int read;
				while ((read = in.read(buf)) > 0) {
					md.update(buf, 0, read);
				}
			}
			final byte[] digest = md.digest();
			final StringBuilder sb = new StringBuilder(digest.length * 2);
			for (byte b : digest) {
				sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
				sb.append(Character.forDigit(b & 0xF, 16));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("Missing digest algorithm " + algorithm, e);
		}
	}

	private record TableSlot(String folderName, int order) {
	}

	private static Map<String, TableSlot> indexTable(TableData table, Set<String> allowedFolders) {
		final Map<String, TableSlot> map = new HashMap<>();
		if (table == null || table.getFolder() == null) {
			return map;
		}
		final Set<String> normalizedAllowed = allowedFolders == null || allowedFolders.isEmpty() ? null : new HashSet<>();
		if (normalizedAllowed != null) {
			for (String f : allowedFolders) {
				if (f != null && !f.isBlank()) {
					normalizedAllowed.add(f.trim().toLowerCase(Locale.ROOT));
				}
			}
		}
		int order = 0;
		for (TableData.TableFolder folder : table.getFolder()) {
			if (folder == null || folder.getSong() == null) {
				continue;
			}
			final String folderName = folder.getName() == null ? "" : folder.getName().trim();
			if (normalizedAllowed != null && !normalizedAllowed.contains(folderName.toLowerCase(Locale.ROOT))) {
				order++;
				continue;
			}
			for (SongData entry : folder.getSong()) {
				final ArenaChartIdentity id = ArenaChartIdentity.fromSongData(entry);
				if (id.hasSha256()) {
					map.putIfAbsent("sha256:" + id.sha256(), new TableSlot(folderName, order));
				}
				if (!id.md5().isEmpty()) {
					map.putIfAbsent("md5:" + id.md5(), new TableSlot(folderName, order));
				}
			}
			order++;
		}
		return map;
	}

	private static TableSlot lookupTableSlot(Map<String, TableSlot> slots, ArenaChartIdentity id) {
		if (slots.isEmpty()) {
			return null;
		}
		if (id.hasSha256()) {
			final TableSlot bySha = slots.get("sha256:" + id.sha256());
			if (bySha != null) {
				return bySha;
			}
		}
		if (!id.md5().isEmpty()) {
			return slots.get("md5:" + id.md5());
		}
		return null;
	}

	private static List<Path> collectPathsFromSong(SongData song) {
		final LinkedHashSet<Path> unique = new LinkedHashSet<>();
		addSongPaths(unique, song);
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	private static void addSongPaths(LinkedHashSet<Path> target, SongData song) {
		if (song == null) {
			return;
		}
		final String[] paths = song.getAllPaths();
		if (paths != null && paths.length > 0) {
			for (String raw : paths) {
				final Path parsed = parsePath(raw);
				if (parsed != null) {
					target.add(parsed);
				}
			}
			return;
		}
		final Path single = parsePath(song.getPath());
		if (single != null) {
			target.add(single);
		}
	}

	private static Path firstReadablePath(List<Path> paths) {
		for (Path p : paths) {
			if (isReadablePath(p)) {
				return p;
			}
		}
		return null;
	}

	private static Path parsePath(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return Path.of(raw);
		} catch (InvalidPathException e) {
			return null;
		}
	}
}
