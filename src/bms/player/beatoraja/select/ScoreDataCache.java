package bms.player.beatoraja.select;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.song.SongData;

/**
 * スコアデータのキャッシュ
 *
 * @author exch
 */
public abstract class ScoreDataCache {

    /** Sentinel storing a cached {@code null} (unplayed) entry in {@link ConcurrentHashMap} without Optional allocation. */
    private static final ScoreData NULL_SENTINEL = new ScoreData();

    /**
     * Sentinel returned by subclasses when a transient storage read error occurs (e.g. {@code SQLException}).
     * Never cached as {@link #NULL_SENTINEL}, so subsequent lookups retry cleanly.
     */
    protected static final ScoreData TRANSIENT_READ_ERROR = new ScoreData();

    protected String cacheKey(SongData song) { return song.getSha256(); }
    protected String cacheKey(SongData song, int lnmode) { return cacheKey(song); }

    /** Hook allowing subclasses (e.g. virtual rival caches) to return isolated defensive copies on every read. */
    protected ScoreData adaptResult(ScoreData cached) { return cached; }

    /**
     * スコアデータのキャッシュ (thread-safe across render thread and background loader thread).
     */
    private final ConcurrentHashMap<String, ScoreData>[] scorecache;

    /** Short lock guarding {@link #mutationEpoch} checks + cache publication; SQL/decoding ALWAYS run outside this lock. */
    private final Object publishLock = new Object();
    private long mutationEpoch;
    private long clearEpoch;

    @SuppressWarnings("unchecked")
    public ScoreDataCache() {
        scorecache = new ConcurrentHashMap[4];
        for (int i = 0; i < scorecache.length; i++) {
            scorecache[i] = new ConcurrentHashMap<>(2048);
        }
    }

    private static ScoreData encode(ScoreData score) {
        return score != null ? score : NULL_SENTINEL;
    }

    private static ScoreData decode(ScoreData raw) {
        return raw == NULL_SENTINEL ? null : raw;
    }

    /**
     * 指定した楽曲データ、LN MODEに対するスコアデータを返す
     * @param song 楽曲データ
     * @param lnmode LN MODE
     * @return スコアデータ。存在しない場合はnull
     */
    public ScoreData readScoreData(SongData song, int lnmode) {
        final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
        final String expectedKey = cacheKey(song, lnmode);
        final ScoreData cached = scorecache[cacheindex].get(expectedKey);
        if (cached != null) {
            return adaptResult(decode(cached));
        }
        final long capturedEpoch;
        synchronized (publishLock) {
            capturedEpoch = mutationEpoch;
        }
        final ScoreData score = readScoreDatasFromSource(song, lnmode);
        if (score == TRANSIENT_READ_ERROR) {
            return null;
        }
        final String currentKey = cacheKey(song, lnmode);
        if (!expectedKey.equals(currentKey)) {
            final ScoreData newer = scorecache[cacheindex].get(currentKey);
            if (newer != null) {
                return adaptResult(decode(newer));
            }
            final long retryEpoch;
            synchronized (publishLock) {
                retryEpoch = mutationEpoch;
            }
            final ScoreData fresh = readScoreDatasFromSource(song, lnmode);
            if (fresh == TRANSIENT_READ_ERROR) {
                return null;
            }
            synchronized (publishLock) {
                final String postRetryKey = cacheKey(song, lnmode);
                if (mutationEpoch == retryEpoch && currentKey.equals(postRetryKey)) {
                    scorecache[cacheindex].put(currentKey, encode(fresh));
                    return adaptResult(fresh);
                }
                final ScoreData afterRetry = scorecache[cacheindex].get(postRetryKey);
                if (afterRetry != null) {
                    return adaptResult(decode(afterRetry));
                }
            }
            return adaptResult(fresh);
        }
        synchronized (publishLock) {
            final String lockKey = cacheKey(song, lnmode);
            if (!expectedKey.equals(lockKey)) {
                final ScoreData newer = scorecache[cacheindex].get(lockKey);
                return adaptResult(newer != null ? decode(newer) : score);
            }
            if (mutationEpoch == capturedEpoch) {
                scorecache[cacheindex].put(expectedKey, encode(score));
                return adaptResult(score);
            }
            final ScoreData newer = scorecache[cacheindex].get(expectedKey);
            if (newer != null) {
                return adaptResult(decode(newer));
            }
        }
        return adaptResult(score);
    }

    /**
     *
     * @param collector
     * @param songs
     * @param lnmode
     */
    public void readScoreDatas(ScoreDataCollector collector, SongData[] songs, int lnmode) {
        if (songs == null || songs.length == 0) {
            return;
        }
        record PendingMiss(SongData song, int cacheIndex, String key) {}
        // Lock-free cache hits; collect misses with their PRE-FETCH cache keys for batched source fetch.
        List<SongData> noscore = null;
        IdentityHashMap<SongData, PendingMiss> pendingBySong = null;
        for (SongData song : songs) {
            if (song == null) {
                continue;
            }
            final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
            final String key = cacheKey(song, lnmode);
            final ScoreData cached = scorecache[cacheindex].get(key);
            if (cached != null) {
                collector.collect(song, adaptResult(decode(cached)));
            } else {
                if (noscore == null) {
                    noscore = new ArrayList<>();
                    pendingBySong = new IdentityHashMap<>();
                }
                noscore.add(song);
                pendingBySong.putIfAbsent(song, new PendingMiss(song, cacheindex, key));
            }
        }

        if (noscore == null) {
            return;
        }
        final SongData[] noscores = noscore.toArray(SongData[]::new);
        final long capturedEpoch;
        final long capturedClearEpoch;
        synchronized (publishLock) {
            capturedEpoch = mutationEpoch;
            capturedClearEpoch = clearEpoch;
        }

        record FetchedEntry(SongData song, int cacheIndex, String key, ScoreData score) {}
        final List<FetchedEntry> fetched = new ArrayList<>(noscores.length);
        final IdentityHashMap<SongData, PendingMiss> pendingLookup = pendingBySong;
        final ScoreDataCollector cachecollector = (song, score) -> {
            if (song == null || score == TRANSIENT_READ_ERROR) {
                return;
            }
            final PendingMiss pm = pendingLookup.get(song);
            if (pm != null) {
                fetched.add(new FetchedEntry(song, pm.cacheIndex(), pm.key(), score));
            } else {
                final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
                fetched.add(new FetchedEntry(song, cacheindex, cacheKey(song, lnmode), score));
            }
        };
        readScoreDatasFromSource(cachecollector, noscores, lnmode);

        final List<FetchedEntry> toEmit = new ArrayList<>(fetched.size());
        synchronized (publishLock) {
            final boolean sameEpoch = (mutationEpoch == capturedEpoch);
            for (FetchedEntry entry : fetched) {
                if (!entry.key().equals(cacheKey(entry.song(), lnmode))) {
                    continue;
                }
                if (sameEpoch) {
                    scorecache[entry.cacheIndex()].put(entry.key(), encode(entry.score()));
                }
                toEmit.add(entry);
            }
        }
        for (FetchedEntry entry : toEmit) {
            final boolean shouldEmit;
            final ScoreData valueToEmit;
            synchronized (publishLock) {
                if (!entry.key().equals(cacheKey(entry.song(), lnmode))) {
                    shouldEmit = false;
                    valueToEmit = null;
                } else if (mutationEpoch == capturedEpoch) {
                    shouldEmit = true;
                    valueToEmit = entry.score();
                } else {
                    final ScoreData newer = scorecache[entry.cacheIndex()].get(entry.key());
                    if (newer != null) {
                        shouldEmit = true;
                        valueToEmit = decode(newer);
                    } else if (clearEpoch == capturedClearEpoch) {
                        shouldEmit = true;
                        valueToEmit = entry.score();
                    } else {
                        shouldEmit = false;
                        valueToEmit = null;
                    }
                }
            }
            if (shouldEmit) {
                collector.collect(entry.song(), adaptResult(valueToEmit));
            }
        }
    }

    boolean existsScoreDataCache(SongData song, int lnmode) {
        final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
        return scorecache[cacheindex].containsKey(cacheKey(song, lnmode));
    }

    public void clear() {
        synchronized (publishLock) {
            mutationEpoch++;
            clearEpoch++;
            for (ConcurrentHashMap<String, ScoreData> cache : scorecache) {
                cache.clear();
            }
        }
    }

    public void update(SongData song, int lnmode) {
        final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
        final String key = cacheKey(song, lnmode);
        final ScoreData score = readScoreDatasFromSource(song, lnmode);
        synchronized (publishLock) {
            mutationEpoch++;
            if (key.equals(cacheKey(song, lnmode))) {
                if (score == TRANSIENT_READ_ERROR) {
                    scorecache[cacheindex].remove(key);
                } else {
                    scorecache[cacheindex].put(key, encode(score));
                }
            }
        }
    }

    protected abstract ScoreData readScoreDatasFromSource(SongData songs, int lnmode);

    protected abstract void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode);
}
