package bms.player.beatoraja.select;

import java.util.ArrayList;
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

    protected String cacheKey(SongData song) { return song.getSha256(); }
    protected String cacheKey(SongData song, int lnmode) { return cacheKey(song); }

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
        final String key = cacheKey(song, lnmode);
        final ScoreData cached = scorecache[cacheindex].get(key);
        if (cached != null) {
            return decode(cached);
        }
        final long capturedEpoch;
        synchronized (publishLock) {
            capturedEpoch = mutationEpoch;
        }
        final ScoreData score = readScoreDatasFromSource(song, lnmode);
        synchronized (publishLock) {
            if (mutationEpoch == capturedEpoch) {
                scorecache[cacheindex].put(key, encode(score));
                return score;
            }
            final ScoreData newer = scorecache[cacheindex].get(key);
            if (newer != null) {
                return decode(newer);
            }
        }
        return score;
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
        // Lock-free cache hits; collect misses for batched source fetch.
        List<SongData> noscore = null;
        for (SongData song : songs) {
            if (song == null) {
                continue;
            }
            final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
            final String key = cacheKey(song, lnmode);
            final ScoreData cached = scorecache[cacheindex].get(key);
            if (cached != null) {
                collector.collect(song, decode(cached));
            } else {
                if (noscore == null) {
                    noscore = new ArrayList<>();
                }
                noscore.add(song);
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
        final ScoreDataCollector cachecollector = (song, score) -> {
            final int cacheindex = song.hasUndefinedLongNote() ? lnmode : 3;
            fetched.add(new FetchedEntry(song, cacheindex, cacheKey(song, lnmode), score));
        };
        readScoreDatasFromSource(cachecollector, noscores, lnmode);

        final List<FetchedEntry> toEmit = new ArrayList<>(fetched.size());
        synchronized (publishLock) {
            if (mutationEpoch == capturedEpoch) {
                for (FetchedEntry entry : fetched) {
                    scorecache[entry.cacheIndex()].put(entry.key(), encode(entry.score()));
                    toEmit.add(entry);
                }
            } else {
                for (FetchedEntry entry : fetched) {
                    final ScoreData newer = scorecache[entry.cacheIndex()].get(entry.key());
                    if (newer != null) {
                        toEmit.add(new FetchedEntry(entry.song(), entry.cacheIndex(), entry.key(), decode(newer)));
                    } else if (clearEpoch == capturedClearEpoch) {
                        toEmit.add(entry);
                    }
                }
            }
        }
        for (FetchedEntry entry : toEmit) {
            collector.collect(entry.song(), entry.score());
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
            scorecache[cacheindex].put(key, encode(score));
        }
    }

    protected abstract ScoreData readScoreDatasFromSource(SongData songs, int lnmode);

    protected abstract void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode);
}
