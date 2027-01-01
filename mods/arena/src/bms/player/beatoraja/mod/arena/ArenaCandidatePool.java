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

			final Path readablePath = resolveBestPath(song, requireReadable);
			if (requireReadable && readablePath == null) {
				continue;
			}

			final String key = id.canonicalKey();
			if (deduped.containsKey(key)) {
				continue;
			}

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
					readablePath,
					song));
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
		final Path p = candidate.localPath();
		if (p == null) {
			return true;
		}
		return isReadablePath(p);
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
	 * Verifies that a local candidate chart still exists on disk and (for non-archive regular files)
	 * matches its recorded SHA-256 / MD5 hash before entering PLAY.
	 */
	public static boolean verifyCandidateReadableAndUnchanged(ArenaModels.ArenaCandidate candidate) {
		if (candidate == null || !candidate.identity().isValid()) {
			return false;
		}
		final Path p = candidate.localPath();
		if (p == null) {
			return false;
		}
		// SongArchives.openStream handles both loose files and .zip/.bmsz/.rar archive entries (#1493).
		try {
			if (candidate.identity().hasSha256()) {
				final String actual = hashFile(p, "SHA-256");
				return candidate.identity().sha256().equals(actual);
			}
			final String actualMd5 = hashFile(p, "MD5");
			return candidate.identity().md5().equals(actualMd5);
		} catch (IOException e) {
			return false;
		}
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

	private static Path resolveBestPath(SongData song, boolean requireReadable) {
		final String[] paths = song.getAllPaths();
		if (paths != null && paths.length > 0) {
			Path firstValid = null;
			for (String raw : paths) {
				final Path parsed = parsePath(raw);
				if (parsed == null) {
					continue;
				}
				if (firstValid == null) {
					firstValid = parsed;
				}
				if (isReadablePath(parsed)) {
					return parsed;
				}
			}
			return requireReadable ? null : firstValid;
		}
		final Path single = parsePath(song.getPath());
		if (single == null) {
			return null;
		}
		if (requireReadable && !isReadablePath(single)) {
			return null;
		}
		return single;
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
