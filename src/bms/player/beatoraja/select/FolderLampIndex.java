package bms.player.beatoraja.select;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.FolderBar;
import bms.player.beatoraja.select.bar.HashBar;
import bms.player.beatoraja.select.bar.TableLookupBar;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * Bidirectional navigation graph and materialized incremental folder-lamp rollup index.
 *
 * <p>Eliminates per-level / per-folder N+1 SQL queries when opening difficulty tables or song directories,
 * supports {@code O(degree)} zero-SQL incremental updates after play, and persists validated rollups to
 * {@code player/<name>/folder_lamp_cache.v1.bin} for zero-SQL cold first-open across restarts.
 */
public final class FolderLampIndex {

	static final String CACHE_FILE_NAME = "folder_lamp_cache.v1.bin";
	private static final int CACHE_MAGIC = 0x42464C43; // "BFLC"
	private static final int CACHE_VERSION = 1;
	private static final int LAMP_COUNT = 11;
	private static final int RANK_COUNT = 28;

	/** Immutable rollup snapshot matching {@link DirectoryBar} arrays bit-for-bit. */
	public record Rollup(int[] lamps, int[] ranks, int[] rlamps) {
		public Rollup {
			lamps = lamps != null ? Arrays.copyOf(lamps, LAMP_COUNT) : new int[LAMP_COUNT];
			ranks = ranks != null ? Arrays.copyOf(ranks, RANK_COUNT) : new int[RANK_COUNT];
			rlamps = rlamps != null ? Arrays.copyOf(rlamps, LAMP_COUNT) : new int[LAMP_COUNT];
		}

		public void applyTo(DirectoryBar bar) {
			if (bar != null) {
				bar.applyRollup(lamps, ranks, rlamps);
			}
		}
	}

	/** Complete invalidation context for a materialized rollup. */
	public record RollupContext(int scoringContext, int lnmode, ModeFilter modeFilter,
			boolean showInvisible, String rivalKey, long songRevision) {
		public RollupContext {
			modeFilter = modeFilter != null ? modeFilter : ModeFilter.ALL;
			rivalKey = rivalKey != null ? rivalKey : "";
		}
	}

	private record CacheKey(String nodeKey, RollupContext context) {}

	private record DbFingerprints(String songFp, String scoreFp, String lr2Fp) {
		boolean isValid() {
			return songFp != null && !songFp.isEmpty()
					&& scoreFp != null && !scoreFp.isEmpty()
					&& lr2Fp != null && !lr2Fp.isEmpty();
		}
	}

	private record MemberContribution(int clearIndex, int rankIndex, int occurrences) {}

	private record NodeMembership(Set<String> sha256s, Set<String> md5s, long elementsFingerprint) {}

	private static final class CachedNode {
		final String nodeKey;
		final RollupContext context;
		final long elementsFingerprint;
		final int[] lamps;
		final int[] ranks;
		final int[] rlamps;
		final Map<String, MemberContribution> memberContributions;
		final long headerEpoch;
		boolean fromDisk;

		CachedNode(String nodeKey, RollupContext context, long elementsFingerprint,
				int[] lamps, int[] ranks, int[] rlamps,
				Map<String, MemberContribution> memberContributions,
				long headerEpoch, boolean fromDisk) {
			this.nodeKey = nodeKey;
			this.context = context;
			this.elementsFingerprint = elementsFingerprint;
			this.lamps = lamps;
			this.ranks = ranks;
			this.rlamps = rlamps;
			this.memberContributions = memberContributions;
			this.headerEpoch = headerEpoch;
			this.fromDisk = fromDisk;
		}

		Rollup toRollup() {
			return new Rollup(lamps, ranks, rlamps);
		}
	}

	private record ComputedNode(String nodeKey, RollupContext context, long elementsFingerprint,
			int[] lamps, int[] ranks, int[] rlamps,
			Map<String, MemberContribution> memberContributions,
			Set<String> sha256s, Set<String> md5s) {}

	/** Short lock guarding epoch checks and in-memory map publication; SQL & file I/O ALWAYS run outside this lock. */
	private final Object publishLock = new Object();
	private long mutationEpoch;
	private boolean diskLoadAttempted;
	private long activeHeaderEpoch;
	private PlayDataAccessor.ScoreHeaderPair expectedScoreHeaders;
	private String expectedSongQuickStamp;
	private long expectedSongRev;
	private DbFingerprints lastPersistedOrBuiltFp;
	private boolean dirty;

	private final Map<CacheKey, CachedNode> entries = new HashMap<>();
	private final Map<String, Set<CacheKey>> keysByNode = new HashMap<>();
	private final Map<String, NodeMembership> forwardGraph = new HashMap<>();
	private final Map<String, Set<String>> reverseBySha256 = new HashMap<>();
	private final Map<String, Set<String>> reverseByMd5 = new HashMap<>();

	private final AtomicLong diskCacheLoadedEntries = new AtomicLong();
	private final AtomicLong diskCacheHits = new AtomicLong();
	private final AtomicLong memoryCacheHits = new AtomicLong();
	private final AtomicLong cacheMisses = new AtomicLong();
	private final AtomicLong incrementalUpdates = new AtomicLong();

	public long cacheHits() {
		return diskCacheHits.get() + memoryCacheHits.get();
	}

	public long diskCacheLoadedEntries() {
		return diskCacheLoadedEntries.get();
	}

	public long diskCacheHits() {
		return diskCacheHits.get();
	}

	public long memoryCacheHits() {
		return memoryCacheHits.get();
	}

	public long cacheMisses() {
		return cacheMisses.get();
	}

	public long incrementalUpdates() {
		return incrementalUpdates.get();
	}

	public int nodeCount() {
		synchronized (publishLock) {
			return forwardGraph.size();
		}
	}

	public int reverseEdgeCount() {
		synchronized (publishLock) {
			int count = 0;
			for (Set<String> nodes : reverseBySha256.values()) {
				count += nodes.size();
			}
			for (Set<String> nodes : reverseByMd5.values()) {
				count += nodes.size();
			}
			return count;
		}
	}

	public Set<String> getAffectedNodes(SongData song) {
		if (song == null) {
			return Set.of();
		}
		String sha = song.getSha256();
		String md5 = song.getMd5();
		synchronized (publishLock) {
			Set<String> affected = null;
			if (sha != null && !sha.isEmpty()) {
				Set<String> bySha = reverseBySha256.get(sha);
				if (bySha != null && !bySha.isEmpty()) {
					affected = new LinkedHashSet<>(bySha);
				}
			}
			if (md5 != null && !md5.isEmpty()) {
				Set<String> byMd5 = reverseByMd5.get(md5);
				if (byMd5 != null && !byMd5.isEmpty()) {
					if (affected == null) {
						affected = new LinkedHashSet<>(byMd5);
					} else {
						affected.addAll(byMd5);
					}
				}
			}
			return affected != null ? Collections.unmodifiableSet(affected) : Set.of();
		}
	}

	public Rollup getCachedRollup(String nodeKey, RollupContext context) {
		if (nodeKey == null || context == null) {
			return null;
		}
		synchronized (publishLock) {
			CachedNode node = entries.get(new CacheKey(nodeKey, context));
			return node != null ? node.toRollup() : null;
		}
	}

	public RollupContext currentContext(MusicSelector selector, boolean showInvisible) {
		PlayerConfig config = selector != null && selector.main != null ? selector.main.getPlayerConfig() : null;
		if (config == null && selector != null && selector.resource != null) {
			config = selector.resource.getPlayerConfig();
		}
		int scoringCtx = (selector != null && selector.getScoreDataCache() instanceof PrimaryScoreDataCache cache)
				? cache.selectionContext() : 0;
		int lnmode = config != null ? config.getLnmode() : 0;
		ModeFilter modeFilter = config != null && config.getModeFilter() != null ? config.getModeFilter() : ModeFilter.ALL;
		PlayerInformation rival = selector != null ? selector.getRival() : null;
		String rivalKey = rival != null ? (Objects.toString(rival.getId(), "") + ":" + Objects.toString(rival.getName(), "")) : "";
		SongDatabaseAccessor db = selector != null ? selector.getSongDatabase() : null;
		long songRev = db != null ? db.getSongMetadataRevision() : 0L;
		return new RollupContext(scoringCtx, lnmode, modeFilter, showInvisible, rivalKey, songRev);
	}

	public void clear() {
		synchronized (publishLock) {
			mutationEpoch++;
			clearEntriesLocked();
		}
	}

	private void clearEntriesLocked() {
		expectedScoreHeaders = null;
		expectedSongQuickStamp = null;
		expectedSongRev = 0L;
		lastPersistedOrBuiltFp = null;
		dirty = false;
		entries.clear();
		keysByNode.clear();
		forwardGraph.clear();
		reverseBySha256.clear();
		reverseByMd5.clear();
	}

	/**
	 * Lazily loads and validates {@code player/<name>/folder_lamp_cache.v1.bin} once per index instance.
	 * Discards corrupt, version-mismatched, uncheckpointed-WAL, or stale-fingerprint files safely.
	 */
	public void ensureDiskLoaded(MusicSelector selector) {
		final long capturedEpoch;
		synchronized (publishLock) {
			if (diskLoadAttempted) {
				return;
			}
			diskLoadAttempted = true;
			capturedEpoch = mutationEpoch;
		}
		Path cacheFile = cacheFilePath(selector);
		if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
			return;
		}
		PlayDataAccessor pda = selector.main != null ? selector.main.getPlayDataAccessor() : null;
		SongDatabaseAccessor songdb = selector.getSongDatabase();
		if (pda == null || songdb == null) {
			return;
		}
		final long chainSeqBefore = pda.currentWriteChainSeq();
		PlayDataAccessor.ScoreHeaderPair hdrBefore = pda.captureScoreHeaderPair();
		String songQuickBefore = songdb.getFolderLampQuickStamp();
		long songRevBefore = songdb.getSongMetadataRevision();
		if (hdrBefore == null || songQuickBefore == null) {
			return;
		}
		DbFingerprints liveFp = captureFingerprints(selector);
		if (liveFp == null) {
			return;
		}
		List<DiskLoadedRecord> loaded = readDiskCacheFile(cacheFile, liveFp, songRevBefore);
		if (loaded == null || loaded.isEmpty()) {
			return;
		}
		PlayDataAccessor.ScoreHeaderPair hdrAfter = pda.captureScoreHeaderPair();
		String songQuickAfter = songdb.getFolderLampQuickStamp();
		long songRevAfter = songdb.getSongMetadataRevision();
		if (!hdrBefore.equals(hdrAfter) || !songQuickBefore.equals(songQuickAfter) || songRevBefore != songRevAfter) {
			return;
		}
		int inserted = 0;
		synchronized (publishLock) {
			if (mutationEpoch != capturedEpoch) {
				return;
			}
			activeHeaderEpoch = Math.max(1L, activeHeaderEpoch);
			expectedScoreHeaders = hdrAfter;
			expectedSongQuickStamp = songQuickAfter;
			expectedSongRev = songRevAfter;
			lastPersistedOrBuiltFp = liveFp;
			dirty = false;
			final long loadEpoch = activeHeaderEpoch;
			for (DiskLoadedRecord rec : loaded) {
				CacheKey key = new CacheKey(rec.nodeKey, rec.context);
				if (!entries.containsKey(key)) {
					CachedNode node = new CachedNode(
							rec.nodeKey, rec.context, rec.elementsFingerprint,
							rec.lamps, rec.ranks, rec.rlamps,
							rec.memberContributions, loadEpoch, true);
					entries.put(key, node);
					keysByNode.computeIfAbsent(rec.nodeKey, k -> new HashSet<>()).add(key);
					updateGraphLocked(rec.nodeKey, rec.sha256s, rec.md5s, rec.elementsFingerprint);
					inserted++;
				}
			}
		}
		if (inserted > 0) {
			pda.discardWriteChainUpTo(chainSeqBefore);
			diskCacheLoadedEntries.addAndGet(inserted);
		}
	}

	/**
	 * Resolves and applies folder lamps for all {@link DirectoryBar}s in {@code bars} using warm hits and
	 * single-batch cold SQL queries for missed sibling {@link HashBar}s, {@link TableLookupBar.TableEntryFolderBar}s,
	 * and {@link FolderBar}s.
	 */
	public void updateDirectoryBars(MusicSelector selector, Bar[] bars, BooleanSupplier cancelled) {
		if (selector == null || bars == null || bars.length == 0) {
			return;
		}
		ensureDiskLoaded(selector);
		if (isCancelled(cancelled)) {
			return;
		}

		final List<HashBarTarget> missedHashBars = new ArrayList<>();
		final List<FolderBar> missedFolderBars = new ArrayList<>();
		final List<DirectoryBar> otherDirs = new ArrayList<>();

		for (Bar bar : bars) {
			if (isCancelled(cancelled)) {
				return;
			}
			if (bar instanceof HashBar hb) {
				if (!tryApplyHit(selector, hb, hb.getNodeKey(), hb.getElementsFingerprint(), hb.isShowInvisibleChart())) {
					missedHashBars.add(new HashBarTarget(hb, hb));
				}
			} else if (bar instanceof TableLookupBar.TableEntryFolderBar tefb) {
				HashBar level = tefb.resolveLevel();
				if (level != null) {
					if (!tryApplyHit(selector, level, tefb, level.getNodeKey(), level.getElementsFingerprint(), level.isShowInvisibleChart())) {
						missedHashBars.add(new HashBarTarget(level, tefb));
					}
				}
			} else if (bar instanceof FolderBar fb) {
				if (!tryApplyHit(selector, fb, fb.getNodeKey(), 0L, fb.isShowInvisibleChart())) {
					missedFolderBars.add(fb);
				}
			} else if (bar instanceof DirectoryBar db) {
				otherDirs.add(db);
			}
		}

		DbFingerprints lastBuiltFp = null;
		if (!missedHashBars.isEmpty() && !isCancelled(cancelled)) {
			DbFingerprints fp = buildHashBarsBatch(selector, missedHashBars, cancelled);
			if (fp != null) {
				lastBuiltFp = fp;
			}
		}
		if (!missedFolderBars.isEmpty() && !isCancelled(cancelled)) {
			DbFingerprints fp = buildFolderBarsBatch(selector, missedFolderBars, cancelled);
			if (fp != null) {
				lastBuiltFp = fp;
			}
		}
		for (DirectoryBar other : otherDirs) {
			if (isCancelled(cancelled)) {
				return;
			}
			other.updateFolderStatus();
		}
		if (lastBuiltFp != null && !isCancelled(cancelled)) {
			persistWithKnownFingerprint(selector, cancelled);
		}
	}

	/** Direct single-bar entry point called by {@link HashBar#updateFolderStatus()}. */
	public void updateSingleHashBar(MusicSelector selector, HashBar bar) {
		if (selector == null || bar == null) {
			return;
		}
		ensureDiskLoaded(selector);
		if (tryApplyHit(selector, bar, bar.getNodeKey(), bar.getElementsFingerprint(), bar.isShowInvisibleChart())) {
			return;
		}
		if (buildHashBarsBatch(selector, List.of(new HashBarTarget(bar, bar)), null) != null) {
			persistWithKnownFingerprint(selector, null);
		}
	}

	/** Direct single-bar entry point called by {@link FolderBar#updateFolderStatus()}. */
	public void updateSingleFolderBar(MusicSelector selector, FolderBar bar) {
		if (selector == null || bar == null) {
			return;
		}
		ensureDiskLoaded(selector);
		if (tryApplyHit(selector, bar, bar.getNodeKey(), 0L, bar.isShowInvisibleChart())) {
			return;
		}
		if (buildFolderBarsBatch(selector, List.of(bar), null) != null) {
			persistWithKnownFingerprint(selector, null);
		}
	}

	/**
	 * {@code O(degree)} incremental update after a chart is played. Applies exact {@code O(1)} delta
	 * (zero SQL, zero disk I/O) to every affected node cached under the current context, and invalidates
	 * other cached contexts ONLY on those affected nodes. Conservatively invalidates the index on any
	 * unproved external DB drift.
	 */
	public void onChartScoreChanged(MusicSelector selector, SongData playedSong, ScoreData newScore) {
		if (selector == null || playedSong == null) {
			return;
		}
		onChartsScoreChanged(selector, Collections.singletonList(playedSong), Collections.singletonList(newScore));
	}

	/**
	 * Atomic batch variant of {@link #onChartScoreChanged} for multi-stage courses: applies all stage deltas
	 * under one {@code mutationEpoch} bump with strictly zero SQL and zero disk I/O on the UI thread.
	 */
	public void onChartsScoreChanged(MusicSelector selector, List<SongData> playedSongs, List<ScoreData> newScores) {
		if (selector == null || playedSongs == null || playedSongs.isEmpty()) {
			return;
		}
		boolean anyIdentifiable = false;
		for (SongData playedSong : playedSongs) {
			if (playedSong == null) continue;
			String sha = playedSong.getSha256();
			String md5 = playedSong.getMd5();
			if ((sha != null && !sha.isEmpty()) || (md5 != null && !md5.isEmpty())) {
				anyIdentifiable = true;
				break;
			}
		}
		if (!anyIdentifiable) {
			return;
		}
		final RollupContext currentCtx = currentContext(selector, false);
		final PlayDataAccessor pda = selector.main != null ? selector.main.getPlayDataAccessor() : null;
		final SongDatabaseAccessor songdb = selector.getSongDatabase();
		final boolean hasDiskProfile = (pda != null && pda.getPlayerDirectoryPath() != null);
		final PlayDataAccessor.ScoreWriteChain chain = hasDiskProfile ? pda.consumeScoreWriteChain() : null;
		final PlayDataAccessor.ScoreHeaderPair currentHeaders = hasDiskProfile ? pda.captureScoreHeaderPair() : null;
		final String currentSongQuick = songdb != null ? songdb.getFolderLampQuickStamp() : null;
		final long currentSongRev = songdb != null ? songdb.getSongMetadataRevision() : 0L;

		boolean touchedAny = false;
		boolean externalDrifted = false;

		synchronized (publishLock) {
			mutationEpoch++;
			if (hasDiskProfile) {
				boolean songClean = expectedSongQuickStamp != null
						&& expectedSongQuickStamp.equals(currentSongQuick)
						&& currentSongRev == expectedSongRev;
				boolean scoresClean = expectedScoreHeaders != null
						&& currentHeaders != null
						&& chain != null
						&& !chain.broken()
						&& ((chain.start() == null && currentHeaders.equals(expectedScoreHeaders))
								|| (chain.start() != null
										&& chain.start().equals(expectedScoreHeaders)
										&& chain.end().equals(currentHeaders)));
				if (!(songClean && scoresClean)) {
					clearEntriesLocked();
					externalDrifted = true;
				}
			}

			if (!externalDrifted) {
			for (int i = 0; i < playedSongs.size(); i++) {
				SongData playedSong = playedSongs.get(i);
				if (playedSong == null) {
					continue;
				}
				String sha = playedSong.getSha256();
				String md5 = playedSong.getMd5();
				if ((sha == null || sha.isEmpty()) && (md5 == null || md5.isEmpty())) {
					continue;
				}
				ScoreData newScore = (newScores != null && i < newScores.size()) ? newScores.get(i) : null;
				int newClear = clearIndex(newScore);
				int newRank = rankIndex(newScore);

				Set<String> affected = new LinkedHashSet<>();
				if (sha != null && !sha.isEmpty()) {
					Set<String> bySha = reverseBySha256.get(sha);
					if (bySha != null) affected.addAll(bySha);
				}
				if (md5 != null && !md5.isEmpty()) {
					Set<String> byMd5 = reverseByMd5.get(md5);
					if (byMd5 != null) affected.addAll(byMd5);
				}
				for (String nodeKey : affected) {
					Set<CacheKey> nodeKeys = keysByNode.get(nodeKey);
					if (nodeKeys == null || nodeKeys.isEmpty()) {
						continue;
					}
					List<CacheKey> toEvict = null;
					for (CacheKey ck : nodeKeys) {
						CachedNode cached = entries.get(ck);
						if (cached == null) {
							continue;
						}
						if (sameScoringView(ck.context(), currentCtx) && sha != null && !sha.isEmpty()) {
							MemberContribution old = cached.memberContributions.get(sha);
							if (old != null) {
								int occ = old.occurrences();
								if (old.clearIndex() != newClear) {
									cached.lamps[old.clearIndex()] -= occ;
									cached.lamps[newClear] += occ;
								}
								if (old.rankIndex() != newRank) {
									cached.ranks[old.rankIndex()] -= occ;
									cached.ranks[newRank] += occ;
								}
								cached.memberContributions.put(sha, new MemberContribution(newClear, newRank, occ));
								incrementalUpdates.incrementAndGet();
								touchedAny = true;
							}
						} else {
							if (toEvict == null) {
								toEvict = new ArrayList<>();
							}
							toEvict.add(ck);
						}
					}
					if (toEvict != null) {
						for (CacheKey evict : toEvict) {
							entries.remove(evict);
							nodeKeys.remove(evict);
							touchedAny = true;
						}
					}
				}
			}

			if (hasDiskProfile) {
				PlayDataAccessor.ScoreHeaderPair prevHeaders = expectedScoreHeaders;
				boolean headersChanged = !Objects.equals(prevHeaders, currentHeaders);
				if (headersChanged) {
					expectedScoreHeaders = currentHeaders;
					lastPersistedOrBuiltFp = null;
				}
				if (!entries.isEmpty() && (touchedAny || headersChanged)) {
					dirty = true;
				}
			}
			}
		}
		if (externalDrifted) {
			// Clear underlying score cache (including negative NULL_SENTINEL entries) OUTSIDE publishLock
			// so subsequent same-session cold rebuilds never stamp stale cached scores onto new fingerprints.
			ScoreDataCache sc = selector.getScoreDataCache();
			if (sc != null) {
				sc.clear();
			}
		}
	}

	/** Refreshes any currently displayed {@link DirectoryBar}s from cached rollups with zero SQL. */
	public void applyToLiveBars(MusicSelector selector, Bar[] bars) {
		if (selector == null || bars == null || bars.length == 0) {
			return;
		}
		synchronized (publishLock) {
			for (Bar bar : bars) {
				if (bar instanceof HashBar hb) {
					RollupContext ctx = currentContext(selector, hb.isShowInvisibleChart());
					CachedNode cached = entries.get(new CacheKey(hb.getNodeKey(), ctx));
					if (cached != null && isActiveHeaderEpochLocked(cached) && cached.elementsFingerprint == hb.getElementsFingerprint()) {
						hb.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
					}
				} else if (bar instanceof TableLookupBar.TableEntryFolderBar tefb) {
					HashBar level = tefb.resolveLevel();
					if (level != null) {
						RollupContext ctx = currentContext(selector, level.isShowInvisibleChart());
						CachedNode cached = entries.get(new CacheKey(level.getNodeKey(), ctx));
						if (cached != null && isActiveHeaderEpochLocked(cached) && cached.elementsFingerprint == level.getElementsFingerprint()) {
							level.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
							tefb.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
						}
					}
				} else if (bar instanceof FolderBar fb) {
					RollupContext ctx = currentContext(selector, fb.isShowInvisibleChart());
					CachedNode cached = entries.get(new CacheKey(fb.getNodeKey(), ctx));
					if (cached != null && isActiveHeaderEpochLocked(cached)) {
						fb.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
					}
				}
			}
		}
	}

	/**
	 * Persists validated rollups atomically to {@code player/<name>/folder_lamp_cache.v1.bin}.
	 * Zero-cost (0 SQL, 0 I/O) when clean or empty. Refuses to write when preview guard blocks writes,
	 * when any DB has drifted while idle, when any DB has a non-empty {@code -wal}, or when no entries
	 * match the active verified header epoch.
	 */
	public void persist(MusicSelector selector) {
		persistWithKnownFingerprint(selector, null);
	}

	private void persistWithKnownFingerprint(MusicSelector selector, BooleanSupplier cancelled) {
		if (selector == null || PreviewGuard.blocks("score write") || isCancelled(cancelled)) {
			return;
		}
		Path cacheFile = cacheFilePath(selector);
		if (cacheFile == null) {
			return;
		}
		final long expectedEpoch;
		final PlayDataAccessor.ScoreHeaderPair expectedHdr;
		final String expectedSongQ;
		final long expectedSongR;
		final long expectedMut;
		final DbFingerprints prebuiltFp;
		synchronized (publishLock) {
			if (!dirty || entries.isEmpty() || expectedScoreHeaders == null || expectedSongQuickStamp == null) {
				return;
			}
			expectedEpoch = activeHeaderEpoch;
			expectedHdr = expectedScoreHeaders;
			expectedSongQ = expectedSongQuickStamp;
			expectedSongR = expectedSongRev;
			expectedMut = mutationEpoch;
			prebuiltFp = lastPersistedOrBuiltFp;
		}

		PlayDataAccessor pda = selector.main != null ? selector.main.getPlayDataAccessor() : null;
		SongDatabaseAccessor songdb = selector.getSongDatabase();
		if (pda == null || songdb == null) {
			return;
		}
		PlayDataAccessor.ScoreHeaderPair liveHdr = pda.captureScoreHeaderPair();
		String liveSongQ = songdb.getFolderLampQuickStamp();
		long liveSongR = songdb.getSongMetadataRevision();
		if (!expectedHdr.equals(liveHdr) || !expectedSongQ.equals(liveSongQ) || liveSongR != expectedSongR) {
			synchronized (publishLock) {
				if (mutationEpoch == expectedMut) {
					clearEntriesLocked();
					mutationEpoch++;
				}
			}
			ScoreDataCache sc = selector.getScoreDataCache();
			if (sc != null) {
				sc.clear();
			}
			return;
		}

		if (isCancelled(cancelled)) {
			return;
		}
		DbFingerprints liveFp = prebuiltFp != null ? prebuiltFp : captureFingerprints(selector);
		if (liveFp == null || isCancelled(cancelled)) {
			return;
		}
		if (!expectedHdr.equals(pda.captureScoreHeaderPair())
				|| !expectedSongQ.equals(songdb.getFolderLampQuickStamp())
				|| songdb.getSongMetadataRevision() != expectedSongR) {
			return;
		}

		final List<DiskLoadedRecord> snapshot;
		synchronized (publishLock) {
			if (mutationEpoch != expectedMut || isCancelled(cancelled) || entries.isEmpty()) {
				return;
			}
			snapshot = new ArrayList<>(entries.size());
			for (CachedNode node : entries.values()) {
				if (node.headerEpoch != expectedEpoch) {
					continue;
				}
				NodeMembership mem = forwardGraph.get(node.nodeKey);
				Set<String> shas = mem != null ? new LinkedHashSet<>(mem.sha256s()) : Set.of();
				Set<String> md5s = mem != null ? new LinkedHashSet<>(mem.md5s()) : Set.of();
				snapshot.add(new DiskLoadedRecord(
						node.nodeKey,
						node.context,
						node.elementsFingerprint,
						Arrays.copyOf(node.lamps, LAMP_COUNT),
						Arrays.copyOf(node.ranks, RANK_COUNT),
						Arrays.copyOf(node.rlamps, LAMP_COUNT),
						new LinkedHashMap<>(node.memberContributions),
						shas,
						md5s));
			}
		}
		if (snapshot.isEmpty() || isCancelled(cancelled)) {
			return;
		}
		if (writeDiskCacheFileAtomically(cacheFile, liveFp, snapshot)) {
			synchronized (publishLock) {
				if (mutationEpoch == expectedMut) {
					dirty = false;
					lastPersistedOrBuiltFp = liveFp;
				}
			}
		}
	}

	private boolean tryApplyHit(MusicSelector selector, DirectoryBar bar, String nodeKey,
			long expectedElementsFingerprint, boolean showInvisible) {
		return tryApplyHit(selector, bar, null, nodeKey, expectedElementsFingerprint, showInvisible);
	}

	private boolean tryApplyHit(MusicSelector selector, DirectoryBar primaryBar, DirectoryBar secondaryBar,
			String nodeKey, long expectedElementsFingerprint, boolean showInvisible) {
		RollupContext ctx = currentContext(selector, showInvisible);
		CacheKey key = new CacheKey(nodeKey, ctx);
		synchronized (publishLock) {
			CachedNode cached = entries.get(key);
			if (cached != null && isActiveHeaderEpochLocked(cached) && cached.elementsFingerprint == expectedElementsFingerprint) {
				primaryBar.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
				if (secondaryBar != null && secondaryBar != primaryBar) {
					secondaryBar.applyRollup(cached.lamps, cached.ranks, cached.rlamps);
				}
				if (cached.fromDisk) {
					cached.fromDisk = false;
					diskCacheHits.incrementAndGet();
				} else {
					memoryCacheHits.incrementAndGet();
				}
				return true;
			}
		}
		return false;
	}

	private record HashBarTarget(HashBar levelBar, DirectoryBar displayBar) {}

	private DbFingerprints buildHashBarsBatch(MusicSelector selector, List<HashBarTarget> targets, BooleanSupplier cancelled) {
		for (int attempt = 0; attempt < 2; attempt++) {
			BatchBuildOutcome outcome = buildHashBarsBatchOnce(selector, targets, cancelled);
			if (!outcome.retryOnDrift() || isCancelled(cancelled)) {
				return outcome.validFp();
			}
		}
		return null;
	}

	private record BatchBuildOutcome(DbFingerprints validFp, boolean retryOnDrift) {}

	private BatchBuildOutcome buildHashBarsBatchOnce(MusicSelector selector, List<HashBarTarget> targets, BooleanSupplier cancelled) {
		SongDatabaseAccessor songdb = selector.getSongDatabase();
		ScoreDataCache scorecache = selector.getScoreDataCache();
		if (songdb == null || scorecache == null || targets.isEmpty()) {
			return new BatchBuildOutcome(null, false);
		}
		PlayDataAccessor pda = selector.main != null ? selector.main.getPlayDataAccessor() : null;
		// Capture RollupContext and 0-SQL stamps BEFORE any SQL/score fetch.
		final RollupContext[] capturedContexts = new RollupContext[targets.size()];
		for (int i = 0; i < targets.size(); i++) {
			capturedContexts[i] = currentContext(selector, targets.get(i).levelBar().isShowInvisibleChart());
		}
		final long chainSeqBefore = pda != null ? pda.currentWriteChainSeq() : 0L;
		final PlayDataAccessor.ScoreHeaderPair hdrBefore = pda != null ? pda.captureScoreHeaderPair() : null;
		final String songQuickBefore = songdb.getFolderLampQuickStamp();
		final long songRevBefore = songdb.getSongMetadataRevision();
		final long capturedEpoch;
		final DbFingerprints reusableFp;
		final boolean preBatchDrifted;
		synchronized (publishLock) {
			if (expectedScoreHeaders != null
					&& (hdrBefore == null || !expectedScoreHeaders.equals(hdrBefore)
							|| songQuickBefore == null || !Objects.equals(expectedSongQuickStamp, songQuickBefore)
							|| expectedSongRev != songRevBefore)) {
				clearEntriesLocked();
				mutationEpoch++;
				preBatchDrifted = true;
			} else {
				preBatchDrifted = false;
			}
			capturedEpoch = mutationEpoch;
			if (!preBatchDrifted && lastPersistedOrBuiltFp != null
					&& hdrBefore != null && hdrBefore.equals(expectedScoreHeaders)
					&& songQuickBefore != null && songQuickBefore.equals(expectedSongQuickStamp)
					&& songRevBefore == expectedSongRev) {
				reusableFp = lastPersistedOrBuiltFp;
			} else {
				reusableFp = null;
			}
		}
		if (preBatchDrifted) {
			scorecache.clear();
		} else if (scorecache instanceof PrimaryScoreDataCache psc) {
			psc.invalidateIfExternallyDrifted(hdrBefore);
		}
		DbFingerprints fpBefore = reusableFp != null
				? reusableFp
				: ((hdrBefore != null && songQuickBefore != null) ? captureFingerprints(selector) : null);
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		// 1) Union all valid hex hashes across every missed HashBar -> ONE songdb.getSongDatas call.
		Set<String> unionHashes = new LinkedHashSet<>();
		for (HashBarTarget target : targets) {
			String[] hashes = target.levelBar().getElementsHash();
			if (hashes == null) continue;
			for (String h : hashes) {
				if (SQLiteSongDatabaseAccessor.isHexHash(h)) {
					unionHashes.add(h);
				}
			}
		}
		SongData[] unionSongs = unionHashes.isEmpty()
				? SongData.EMPTY
				: songdb.getSongDatas(unionHashes.toArray(String[]::new));
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		// 2) Partition unionSongs back to each HashBar matching SQL `md5 IN (...) OR sha256 IN (...)` semantics.
		Map<String, List<SongData>> bySha = new HashMap<>(Math.max(16, unionSongs.length * 2));
		Map<String, List<SongData>> byMd5 = new HashMap<>(Math.max(16, unionSongs.length * 2));
		for (SongData s : unionSongs) {
			if (s == null) continue;
			String sha = s.getSha256();
			if (sha != null && !sha.isEmpty()) {
				bySha.computeIfAbsent(sha, k -> new ArrayList<>(1)).add(s);
			}
			String md5 = s.getMd5();
			if (md5 != null && !md5.isEmpty()) {
				byMd5.computeIfAbsent(md5, k -> new ArrayList<>(1)).add(s);
			}
		}

		List<SongData[]> perTargetSongs = new ArrayList<>(targets.size());
		Set<SongData> distinctSongsForScore = Collections.newSetFromMap(new IdentityHashMap<>());
		for (HashBarTarget target : targets) {
			String[] hashes = target.levelBar().getElementsHash();
			if (hashes == null || hashes.length == 0) {
				perTargetSongs.add(SongData.EMPTY);
				continue;
			}
			Set<SongData> matched = Collections.newSetFromMap(new IdentityHashMap<>());
			for (String h : hashes) {
				if (!SQLiteSongDatabaseAccessor.isHexHash(h)) continue;
				List<SongData> shaHits = h.length() > 32 ? bySha.get(h) : null;
				if (shaHits != null) matched.addAll(shaHits);
				List<SongData> md5Hits = h.length() <= 32 ? byMd5.get(h) : null;
				if (md5Hits != null) matched.addAll(md5Hits);
			}
			SongData[] arr = matched.isEmpty() ? SongData.EMPTY : matched.toArray(SongData[]::new);
			perTargetSongs.add(arr);
			Collections.addAll(distinctSongsForScore, arr);
		}

		// 3) ONE batched score lookup across all distinct resolved SongDatas using pre-fetch lnmode.
		int lnmode = capturedContexts[0].lnmode();
		Map<SongData, ScoreData> scoreBySong = fetchScoresBatch(scorecache, distinctSongsForScore, lnmode);
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		// 4) Compute rollups outside publishLock using pre-fetch RollupContexts.
		List<ComputedNode> computed = new ArrayList<>(targets.size());
		for (int i = 0; i < targets.size(); i++) {
			HashBarTarget target = targets.get(i);
			HashBar hb = target.levelBar();
			RollupContext ctx = capturedContexts[i];
			ComputedNode node = computeNode(hb.getNodeKey(), ctx, hb.getElementsFingerprint(),
					perTargetSongs.get(i), scoreBySong, ctx.modeFilter());
			computed.add(node);
		}

		// 5) Re-check 0-SQL headers/quickStamp: if DB drifted mid-batch, NEVER publish stale rollups or stamp a new fingerprint.
		final PlayDataAccessor.ScoreHeaderPair hdrAfter = pda != null ? pda.captureScoreHeaderPair() : null;
		final String songQuickAfter = songdb.getFolderLampQuickStamp();
		final long songRevAfter = songdb.getSongMetadataRevision();
		final boolean midBatchDrifted = (hdrBefore != null && !hdrBefore.equals(hdrAfter))
				|| (songQuickBefore != null && !songQuickBefore.equals(songQuickAfter))
				|| (songRevBefore != songRevAfter);
		if (midBatchDrifted) {
			synchronized (publishLock) {
				if (mutationEpoch != capturedEpoch) {
					return new BatchBuildOutcome(null, false);
				}
			}
			scorecache.clear();
			return new BatchBuildOutcome(null, true);
		}
		final DbFingerprints validFp = (fpBefore != null
				&& hdrBefore != null && hdrBefore.equals(hdrAfter)
				&& songQuickBefore != null && songQuickBefore.equals(songQuickAfter)
				&& songRevBefore == songRevAfter) ? fpBefore : null;
		cacheMisses.addAndGet(targets.size());
		boolean published = publishComputedNodes(selector, computed, capturedEpoch, validFp,
				hdrAfter, songQuickAfter, songRevAfter, cancelled, () -> {
			for (int i = 0; i < targets.size(); i++) {
				HashBarTarget target = targets.get(i);
				ComputedNode node = computed.get(i);
				target.levelBar().applyRollup(node.lamps(), node.ranks(), node.rlamps());
				if (target.displayBar() != target.levelBar()) {
					target.displayBar().applyRollup(node.lamps(), node.ranks(), node.rlamps());
				}
			}
		});
		if (published && validFp != null && pda != null) {
			pda.discardWriteChainUpTo(chainSeqBefore);
		}
		return new BatchBuildOutcome(published ? validFp : null, false);
	}

	private DbFingerprints buildFolderBarsBatch(MusicSelector selector, List<FolderBar> folderBars, BooleanSupplier cancelled) {
		for (int attempt = 0; attempt < 2; attempt++) {
			BatchBuildOutcome outcome = buildFolderBarsBatchOnce(selector, folderBars, cancelled);
			if (!outcome.retryOnDrift() || isCancelled(cancelled)) {
				return outcome.validFp();
			}
		}
		return null;
	}

	private BatchBuildOutcome buildFolderBarsBatchOnce(MusicSelector selector, List<FolderBar> folderBars, BooleanSupplier cancelled) {
		SongDatabaseAccessor songdb = selector.getSongDatabase();
		ScoreDataCache scorecache = selector.getScoreDataCache();
		if (songdb == null || scorecache == null || folderBars.isEmpty()) {
			return new BatchBuildOutcome(null, false);
		}
		PlayDataAccessor pda = selector.main != null ? selector.main.getPlayDataAccessor() : null;
		// Capture RollupContext and 0-SQL stamps BEFORE any SQL/score fetch.
		final RollupContext[] capturedContexts = new RollupContext[folderBars.size()];
		for (int i = 0; i < folderBars.size(); i++) {
			capturedContexts[i] = currentContext(selector, folderBars.get(i).isShowInvisibleChart());
		}
		final long chainSeqBefore = pda != null ? pda.currentWriteChainSeq() : 0L;
		final PlayDataAccessor.ScoreHeaderPair hdrBefore = pda != null ? pda.captureScoreHeaderPair() : null;
		final String songQuickBefore = songdb.getFolderLampQuickStamp();
		final long songRevBefore = songdb.getSongMetadataRevision();
		final long capturedEpoch;
		final DbFingerprints reusableFp;
		final boolean preBatchDrifted;
		synchronized (publishLock) {
			if (expectedScoreHeaders != null
					&& (hdrBefore == null || !expectedScoreHeaders.equals(hdrBefore)
							|| songQuickBefore == null || !Objects.equals(expectedSongQuickStamp, songQuickBefore)
							|| expectedSongRev != songRevBefore)) {
				clearEntriesLocked();
				mutationEpoch++;
				preBatchDrifted = true;
			} else {
				preBatchDrifted = false;
			}
			capturedEpoch = mutationEpoch;
			if (!preBatchDrifted && lastPersistedOrBuiltFp != null
					&& hdrBefore != null && hdrBefore.equals(expectedScoreHeaders)
					&& songQuickBefore != null && songQuickBefore.equals(expectedSongQuickStamp)
					&& songRevBefore == expectedSongRev) {
				reusableFp = lastPersistedOrBuiltFp;
			} else {
				reusableFp = null;
			}
		}
		if (preBatchDrifted) {
			scorecache.clear();
		} else if (scorecache instanceof PrimaryScoreDataCache psc) {
			psc.invalidateIfExternallyDrifted(hdrBefore);
		}
		DbFingerprints fpBefore = reusableFp != null
				? reusableFp
				: ((hdrBefore != null && songQuickBefore != null) ? captureFingerprints(selector) : null);
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		// 1) Batch-query parent IN (...) and (for multi-song packs) folder IN (...).
		Set<String> parentCrcs = new LinkedHashSet<>();
		Set<String> packFolderCrcs = new LinkedHashSet<>();
		String[] barCrcs = new String[folderBars.size()];
		boolean[] barIsPack = new boolean[folderBars.size()];
		for (int i = 0; i < folderBars.size(); i++) {
			FolderBar fb = folderBars.get(i);
			String ccrc = fb.getStatusCrc();
			boolean isPack = fb.isMultiSongPack();
			barCrcs[i] = ccrc;
			barIsPack[i] = isPack;
			if (ccrc != null && !ccrc.isEmpty()) {
				parentCrcs.add(ccrc);
				if (isPack) {
					packFolderCrcs.add(ccrc);
				}
			}
		}
		SongData[] allParentSongs = parentCrcs.isEmpty()
				? SongData.EMPTY
				: songdb.getSongDatasByParents(parentCrcs.toArray(String[]::new));
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}
		SongData[] allPackFolderSongs = packFolderCrcs.isEmpty()
				? SongData.EMPTY
				: songdb.getSongDatasByFolders(packFolderCrcs.toArray(String[]::new));
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		Map<String, List<SongData>> byParent = new HashMap<>(Math.max(16, parentCrcs.size() * 2));
		for (SongData s : allParentSongs) {
			if (s != null && s.getParent() != null) {
				byParent.computeIfAbsent(s.getParent(), k -> new ArrayList<>()).add(s);
			}
		}
		Map<String, List<SongData>> byFolder = new HashMap<>(Math.max(4, packFolderCrcs.size() * 2));
		for (SongData s : allPackFolderSongs) {
			if (s != null && s.getFolder() != null) {
				byFolder.computeIfAbsent(s.getFolder(), k -> new ArrayList<>()).add(s);
			}
		}

		List<SongData[]> perFolderSongs = new ArrayList<>(folderBars.size());
		Set<SongData> distinctSongsForScore = Collections.newSetFromMap(new IdentityHashMap<>());
		for (int i = 0; i < folderBars.size(); i++) {
			List<SongData> parentList = byParent.get(barCrcs[i]);
			List<SongData> directList = barIsPack[i] ? byFolder.get(barCrcs[i]) : null;
			int total = (parentList != null ? parentList.size() : 0) + (directList != null ? directList.size() : 0);
			if (total == 0) {
				perFolderSongs.add(SongData.EMPTY);
				continue;
			}
			SongData[] merged = new SongData[total];
			int idx = 0;
			if (parentList != null) {
				for (SongData s : parentList) {
					merged[idx++] = s;
					distinctSongsForScore.add(s);
				}
			}
			if (directList != null) {
				for (SongData s : directList) {
					merged[idx++] = s;
					distinctSongsForScore.add(s);
				}
			}
			perFolderSongs.add(merged);
		}

		// 2) ONE batched score lookup across all resolved songs using pre-fetch lnmode.
		int lnmode = capturedContexts[0].lnmode();
		Map<SongData, ScoreData> scoreBySong = fetchScoresBatch(scorecache, distinctSongsForScore, lnmode);
		if (isCancelled(cancelled)) {
			return new BatchBuildOutcome(null, false);
		}

		// 3) Compute rollups outside publishLock using pre-fetch RollupContexts.
		List<ComputedNode> computed = new ArrayList<>(folderBars.size());
		for (int i = 0; i < folderBars.size(); i++) {
			FolderBar fb = folderBars.get(i);
			RollupContext ctx = capturedContexts[i];
			ComputedNode node = computeNode(fb.getNodeKey(), ctx, 0L,
					perFolderSongs.get(i), scoreBySong, ctx.modeFilter());
			computed.add(node);
		}

		// 4) Re-check 0-SQL headers/quickStamp: if DB drifted mid-batch, NEVER publish stale rollups or stamp a new fingerprint.
		final PlayDataAccessor.ScoreHeaderPair hdrAfter = pda != null ? pda.captureScoreHeaderPair() : null;
		final String songQuickAfter = songdb.getFolderLampQuickStamp();
		final long songRevAfter = songdb.getSongMetadataRevision();
		final boolean midBatchDrifted = (hdrBefore != null && !hdrBefore.equals(hdrAfter))
				|| (songQuickBefore != null && !songQuickBefore.equals(songQuickAfter))
				|| (songRevBefore != songRevAfter);
		if (midBatchDrifted) {
			synchronized (publishLock) {
				if (mutationEpoch != capturedEpoch) {
					return new BatchBuildOutcome(null, false);
				}
			}
			scorecache.clear();
			return new BatchBuildOutcome(null, true);
		}
		final DbFingerprints validFp = (fpBefore != null
				&& hdrBefore != null && hdrBefore.equals(hdrAfter)
				&& songQuickBefore != null && songQuickBefore.equals(songQuickAfter)
				&& songRevBefore == songRevAfter) ? fpBefore : null;
		cacheMisses.addAndGet(folderBars.size());
		boolean published = publishComputedNodes(selector, computed, capturedEpoch, validFp,
				hdrAfter, songQuickAfter, songRevAfter, cancelled, () -> {
			for (int i = 0; i < folderBars.size(); i++) {
				ComputedNode node = computed.get(i);
				folderBars.get(i).applyRollup(node.lamps(), node.ranks(), node.rlamps());
			}
		});
		if (published && validFp != null && pda != null) {
			pda.discardWriteChainUpTo(chainSeqBefore);
		}
		return new BatchBuildOutcome(published ? validFp : null, false);
	}

	private Map<SongData, ScoreData> fetchScoresBatch(ScoreDataCache scorecache, Set<SongData> distinctSongs, int lnmode) {
		if (distinctSongs.isEmpty()) {
			return Collections.emptyMap();
		}
		SongData[] arr = distinctSongs.toArray(SongData[]::new);
		Map<SongData, ScoreData> scoreBySong = new IdentityHashMap<>(arr.length * 2);
		scorecache.readScoreDatas((song, score) -> {
			if (song != null && score != null) {
				scoreBySong.put(song, score);
			}
		}, arr, lnmode);
		return scoreBySong;
	}

	private static ComputedNode computeNode(String nodeKey, RollupContext ctx, long elementsFingerprint,
			SongData[] songs, Map<SongData, ScoreData> scoreBySong, ModeFilter modeFilter) {
		int[] lamps = new int[LAMP_COUNT];
		int[] ranks = new int[RANK_COUNT];
		int[] rlamps = new int[LAMP_COUNT];
		Map<String, MemberContribution> contributions = new LinkedHashMap<>();
		Set<String> sha256s = new LinkedHashSet<>();
		Set<String> md5s = new LinkedHashSet<>();

		for (SongData song : songs) {
			if (song == null) continue;
			String sha = song.getSha256();
			if (sha != null && !sha.isEmpty()) sha256s.add(sha);
			String md5 = song.getMd5();
			if (md5 != null && !md5.isEmpty()) md5s.add(md5);

			if (song.getPath() == null || !modeFilter.matches(song.getMode())) {
				continue;
			}
			ScoreData score = scoreBySong.get(song);
			int cIdx = clearIndex(score);
			int rIdx = rankIndex(score);
			lamps[cIdx]++;
			ranks[rIdx]++;
			if (sha != null && !sha.isEmpty()) {
				contributions.compute(sha, (k, existing) -> existing == null
						? new MemberContribution(cIdx, rIdx, 1)
						: new MemberContribution(existing.clearIndex(), existing.rankIndex(), existing.occurrences() + 1));
			}
		}
		return new ComputedNode(nodeKey, ctx, elementsFingerprint, lamps, ranks, rlamps, contributions, sha256s, md5s);
	}

	private boolean publishComputedNodes(MusicSelector selector, List<ComputedNode> computed, long capturedEpoch,
			DbFingerprints validFp, PlayDataAccessor.ScoreHeaderPair hdrAfter, String songQuickAfter, long songRevAfter,
			BooleanSupplier cancelled, Runnable applyLiveBars) {
		if (computed.isEmpty() || isCancelled(cancelled)) {
			return false;
		}
		synchronized (publishLock) {
			if (mutationEpoch != capturedEpoch || isCancelled(cancelled)) {
				return false;
			}
			for (ComputedNode node : computed) {
				if (!currentContext(selector, node.context().showInvisible()).equals(node.context())) {
					return false;
				}
			}
			final long nodeEpoch;
			if (validFp != null && hdrAfter != null && songQuickAfter != null) {
				if (expectedScoreHeaders == null
						|| !expectedScoreHeaders.equals(hdrAfter)
						|| !Objects.equals(expectedSongQuickStamp, songQuickAfter)
						|| expectedSongRev != songRevAfter) {
					if (expectedScoreHeaders != null) {
						clearEntriesLocked();
					}
					activeHeaderEpoch++;
					expectedScoreHeaders = hdrAfter;
					expectedSongQuickStamp = songQuickAfter;
					expectedSongRev = songRevAfter;
				}
				lastPersistedOrBuiltFp = validFp;
				nodeEpoch = activeHeaderEpoch;
				dirty = true;
			} else {
				nodeEpoch = -1L;
			}
			for (ComputedNode node : computed) {
				CacheKey key = new CacheKey(node.nodeKey(), node.context());
				CachedNode entry = new CachedNode(
						node.nodeKey(), node.context(), node.elementsFingerprint(),
						node.lamps(), node.ranks(), node.rlamps(),
						node.memberContributions(), nodeEpoch, false);
				entries.put(key, entry);
				keysByNode.computeIfAbsent(node.nodeKey(), k -> new HashSet<>()).add(key);
				updateGraphLocked(node.nodeKey(), node.sha256s(), node.md5s(), node.elementsFingerprint());
			}
			if (applyLiveBars != null) {
				applyLiveBars.run();
			}
			return true;
		}
	}

	private boolean isActiveHeaderEpochLocked(CachedNode cached) {
		return cached.headerEpoch < 0L || cached.headerEpoch == activeHeaderEpoch;
	}

	private void updateGraphLocked(String nodeKey, Set<String> newShas, Set<String> newMd5s, long elementsFingerprint) {
		NodeMembership old = forwardGraph.put(nodeKey, new NodeMembership(newShas, newMd5s, elementsFingerprint));
		if (old != null) {
			for (String s : old.sha256s()) {
				if (!newShas.contains(s)) {
					removeReverseEdge(reverseBySha256, s, nodeKey);
				}
			}
			for (String m : old.md5s()) {
				if (!newMd5s.contains(m)) {
					removeReverseEdge(reverseByMd5, m, nodeKey);
				}
			}
		}
		for (String s : newShas) {
			reverseBySha256.computeIfAbsent(s, k -> new HashSet<>()).add(nodeKey);
		}
		for (String m : newMd5s) {
			reverseByMd5.computeIfAbsent(m, k -> new HashSet<>()).add(nodeKey);
		}
	}

	private static void removeReverseEdge(Map<String, Set<String>> reverse, String hash, String nodeKey) {
		Set<String> set = reverse.get(hash);
		if (set != null) {
			set.remove(nodeKey);
			if (set.isEmpty()) {
				reverse.remove(hash);
			}
		}
	}

	private static boolean sameScoringView(RollupContext a, RollupContext b) {
		return a.scoringContext() == b.scoringContext()
				&& a.lnmode() == b.lnmode()
				&& a.songRevision() == b.songRevision()
				&& a.rivalKey().equals(b.rivalKey());
	}

	static int clearIndex(ScoreData score) {
		if (score == null) {
			return 0;
		}
		int clear = score.getClear();
		return (clear >= 0 && clear < LAMP_COUNT) ? clear : 0;
	}

	static int rankIndex(ScoreData score) {
		if (score == null || score.getNotes() == 0) {
			return 0;
		}
		int max = score.getRuleMaxScore();
		int rank = max > 0 ? (int) ((long) score.getRuleScore() * 27 / max) : 0;
		if (rank < 0) return 0;
		return Math.min(rank, RANK_COUNT - 1);
	}

	/** Deterministic 64-bit fingerprint over a {@link HashBar}'s element hashes. */
	public static long hashElements(String[] elementsHash) {
		if (elementsHash == null || elementsHash.length == 0) {
			return 0L;
		}
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			for (String h : elementsHash) {
				if (h != null) {
					md.update(h.getBytes(StandardCharsets.UTF_8));
				}
				md.update((byte) 0);
			}
			byte[] digest = md.digest();
			long v = 0L;
			for (int i = 0; i < 8; i++) {
				v = (v << 8) | (digest[i] & 0xffL);
			}
			return v == 0L ? 1L : v;
		} catch (NoSuchAlgorithmException e) {
			return Arrays.hashCode(elementsHash);
		}
	}

	private static boolean isCancelled(BooleanSupplier cancelled) {
		return cancelled != null && cancelled.getAsBoolean();
	}

	private static Path cacheFilePath(MusicSelector selector) {
		if (selector == null || selector.main == null || selector.main.getPlayDataAccessor() == null) {
			return null;
		}
		Path dir = selector.main.getPlayDataAccessor().getPlayerDirectoryPath();
		return dir != null ? dir.resolve(CACHE_FILE_NAME) : null;
	}

	private static DbFingerprints captureFingerprints(MusicSelector selector) {
		if (selector == null || selector.getSongDatabase() == null
				|| selector.main == null || selector.main.getPlayDataAccessor() == null) {
			return null;
		}
		String songFp = selector.getSongDatabase().getFolderLampFingerprint();
		if (songFp == null || songFp.isEmpty()) {
			return null;
		}
		PlayDataAccessor pda = selector.main.getPlayDataAccessor();
		String scoreFp = pda.getScoreDbFingerprint(SecondaryScoringRule.BEATORAJA);
		if (scoreFp == null || scoreFp.isEmpty()) {
			return null;
		}
		String lr2Fp = pda.getScoreDbFingerprint(SecondaryScoringRule.LR2);
		if (lr2Fp == null || lr2Fp.isEmpty()) {
			return null;
		}
		DbFingerprints fp = new DbFingerprints(songFp, scoreFp, lr2Fp);
		return fp.isValid() ? fp : null;
	}

	private record DiskLoadedRecord(String nodeKey, RollupContext context, long elementsFingerprint,
			int[] lamps, int[] ranks, int[] rlamps,
			Map<String, MemberContribution> memberContributions,
			Set<String> sha256s, Set<String> md5s) {}

	private static List<DiskLoadedRecord> readDiskCacheFile(Path cacheFile, DbFingerprints liveFp, long songRev) {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(cacheFile)))) {
			if (in.readInt() != CACHE_MAGIC || in.readInt() != CACHE_VERSION) {
				return null;
			}
			String songFp = in.readUTF();
			String scoreFp = in.readUTF();
			String lr2Fp = in.readUTF();
			if (!liveFp.songFp().equals(songFp) || !liveFp.scoreFp().equals(scoreFp) || !liveFp.lr2Fp().equals(lr2Fp)) {
				return null;
			}
			int count = in.readInt();
			if (count < 0 || count > 200_000) {
				return null;
			}
			List<DiskLoadedRecord> out = new ArrayList<>(count);
			for (int i = 0; i < count; i++) {
				String nodeKey = in.readUTF();
				long elementsFp = in.readLong();
				int scoringCtx = in.readInt();
				int lnmode = in.readInt();
				ModeFilter modeFilter = parseModeFilter(in.readUTF());
				boolean showInvisible = in.readBoolean();
				String rivalKey = in.readUTF();
				RollupContext ctx = new RollupContext(scoringCtx, lnmode, modeFilter, showInvisible, rivalKey, songRev);

				int[] lamps = new int[LAMP_COUNT];
				for (int j = 0; j < LAMP_COUNT; j++) lamps[j] = in.readInt();
				int[] ranks = new int[RANK_COUNT];
				for (int j = 0; j < RANK_COUNT; j++) ranks[j] = in.readInt();
				int[] rlamps = new int[LAMP_COUNT];
				for (int j = 0; j < LAMP_COUNT; j++) rlamps[j] = in.readInt();

				int contribCount = in.readInt();
				if (contribCount < 0 || contribCount > 500_000) return null;
				Map<String, MemberContribution> contribs = new LinkedHashMap<>(Math.max(16, contribCount * 2));
				for (int j = 0; j < contribCount; j++) {
					String sha = in.readUTF();
					int cIdx = in.readUnsignedByte();
					int rIdx = in.readUnsignedByte();
					int occ = in.readInt();
					if (cIdx >= LAMP_COUNT || rIdx >= RANK_COUNT || occ <= 0) return null;
					contribs.put(sha, new MemberContribution(cIdx, rIdx, occ));
				}

				int shaCount = in.readInt();
				if (shaCount < 0 || shaCount > 500_000) return null;
				Set<String> shas = new LinkedHashSet<>(Math.max(16, shaCount * 2));
				for (int j = 0; j < shaCount; j++) shas.add(in.readUTF());

				int md5Count = in.readInt();
				if (md5Count < 0 || md5Count > 500_000) return null;
				Set<String> md5s = new LinkedHashSet<>(Math.max(16, md5Count * 2));
				for (int j = 0; j < md5Count; j++) md5s.add(in.readUTF());

				out.add(new DiskLoadedRecord(nodeKey, ctx, elementsFp, lamps, ranks, rlamps, contribs, shas, md5s));
			}
			return out;
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.FINE, "Discarding invalid folder lamp cache: " + cacheFile, e);
			return null;
		}
	}

	private static ModeFilter parseModeFilter(String name) {
		try {
			return ModeFilter.valueOf(name);
		} catch (IllegalArgumentException e) {
			return ModeFilter.ALL;
		}
	}

	private static boolean writeDiskCacheFileAtomically(Path target, DbFingerprints fp, List<DiskLoadedRecord> records) {
		Path parent = target.getParent();
		if (parent == null || !Files.isDirectory(parent)) {
			return false;
		}
		Path tmp = null;
		try {
			tmp = Files.createTempFile(parent, ".folder-lamp-cache-", ".tmp");
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
				out.writeInt(CACHE_MAGIC);
				out.writeInt(CACHE_VERSION);
				out.writeUTF(fp.songFp());
				out.writeUTF(fp.scoreFp());
				out.writeUTF(fp.lr2Fp());
				out.writeInt(records.size());
				for (DiskLoadedRecord rec : records) {
					out.writeUTF(rec.nodeKey);
					out.writeLong(rec.elementsFingerprint);
					out.writeInt(rec.context.scoringContext());
					out.writeInt(rec.context.lnmode());
					out.writeUTF(rec.context.modeFilter().name());
					out.writeBoolean(rec.context.showInvisible());
					out.writeUTF(rec.context.rivalKey());
					for (int v : rec.lamps) out.writeInt(v);
					for (int v : rec.ranks) out.writeInt(v);
					for (int v : rec.rlamps) out.writeInt(v);
					out.writeInt(rec.memberContributions.size());
					for (Map.Entry<String, MemberContribution> e : rec.memberContributions.entrySet()) {
						out.writeUTF(e.getKey());
						out.writeByte(e.getValue().clearIndex());
						out.writeByte(e.getValue().rankIndex());
						out.writeInt(e.getValue().occurrences());
					}
					out.writeInt(rec.sha256s.size());
					for (String s : rec.sha256s) out.writeUTF(s);
					out.writeInt(rec.md5s.size());
					for (String m : rec.md5s) out.writeUTF(m);
				}
				out.flush();
			}
			try {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			}
			tmp = null;
			return true;
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().log(Level.FINE, "Could not persist folder lamp cache: " + target, e);
			return false;
		} finally {
			if (tmp != null) {
				try {
					Files.deleteIfExists(tmp);
				} catch (IOException ignored) {
					// Best-effort temp cleanup.
				}
			}
		}
	}
}
