package bms.player.beatoraja.select;

import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.model.*;
import bms.player.beatoraja.*;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.play.*;
import bms.player.beatoraja.song.*;
import java.nio.file.Path;
import java.util.*;

/** Song lamps and personal bests follow the same rule eligibility as single-song play. */
public final class PrimaryScoreDataCache extends ScoreDataCache {
    private static final Mode[] MODES = Mode.values();
    private final PlayDataAccessor data;
    private final PlayerConfig config;
    private final Map<String, PrimaryScoringSelection> selections = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, PrimaryScoringSelection.ScoringInfo> scoringInfos = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Integer> scoringModes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Boolean> lr2SyncEligibility = new java.util.concurrent.ConcurrentHashMap<>();
    private final Object baselineLock = new Object();
    private PlayDataAccessor.ScoreHeaderPair baselineHeaders;

    /** One effective score/log view preserves global SQL ordering, limits and per-song fallback. */
    public SongData[] querySongs(SongDatabaseAccessor database, String sql, String info) {
        var rules = java.util.EnumSet.of(SecondaryScoringRule.BEATORAJA);
        for (var mode : MODES) rules.add(config.getPrimaryScoringRule(mode));
        var sources = new java.util.ArrayList<SongDatabaseAccessor.ScoringSource>();
        var ordered = new java.util.ArrayList<SecondaryScoringRule>();
        ordered.add(SecondaryScoringRule.BEATORAJA);
        rules.remove(SecondaryScoringRule.BEATORAJA);
        ordered.addAll(rules);
        for (var rule : ordered) {
            var paths = data.scoreQueryPaths(rule);
            if (paths != null) sources.add(new SongDatabaseAccessor.ScoringSource(rule.id(), paths.score(), paths.scorelog()));
        }
        int lnmode = config.getLnmode();
        return database.getSongDatasForScoring(sql, sources,
                song -> new SongDatabaseAccessor.ScoringRuleAssignment(effectiveRule(song, lnmode).id(), scoringMode(song, lnmode)),
                info, lnmode);
    }

    public boolean usesStandardRule(SongData song, int lnmode) { return effectiveRule(song, lnmode) == SecondaryScoringRule.BEATORAJA; }

    @Override public void clear() {
        super.clear();
        selections.clear();
        scoringInfos.clear();
        scoringModes.clear();
        lr2SyncEligibility.clear();
        synchronized (baselineLock) {
            baselineHeaders = null;
        }
    }

    /**
     * Checks whether score databases drifted externally relative to this cache's verified baseline headers.
     * Clears both positive and negative ({@code NULL_SENTINEL}) entries outside any {@code FolderLampIndex} lock
     * if unproved external drift occurred.
     */
    boolean invalidateIfExternallyDrifted(PlayDataAccessor.ScoreHeaderPair liveHdr) {
        if (data == null || data.getPlayerDirectoryPath() == null) {
            return false;
        }
        final PlayDataAccessor.ScoreWriteChain chain = data.peekScoreWriteChain();
        final boolean shouldClear;
        synchronized (baselineLock) {
            if (baselineHeaders == null) {
                baselineHeaders = liveHdr;
                return false;
            }
            if (liveHdr != null && baselineHeaders.equals(liveHdr)) {
                return false;
            }
            boolean contiguousLocal = liveHdr != null
                    && chain != null
                    && !chain.broken()
                    && chain.start() != null
                    && chain.start().equals(baselineHeaders)
                    && chain.end().equals(liveHdr);
            if (contiguousLocal) {
                // Local writes occurred via PlayDataAccessor; caller may have updated only specific songs or not yet updated.
                // Stay conservative if another song changed without update(); only keep if unchanged above.
                shouldClear = true;
            } else {
                shouldClear = true;
            }
        }
        if (shouldClear) {
            clear();
            synchronized (baselineLock) {
                baselineHeaders = liveHdr;
            }
        }
        return shouldClear;
    }

    @Override public void update(SongData song, int lnmode) {
        if (data != null && data.getPlayerDirectoryPath() != null) {
            final PlayDataAccessor.ScoreHeaderPair liveHdr = data.captureScoreHeaderPair();
            final PlayDataAccessor.ScoreWriteChain chain = data.peekScoreWriteChain();
            final boolean externalDrift;
            synchronized (baselineLock) {
                if (baselineHeaders == null) {
                    baselineHeaders = liveHdr;
                    externalDrift = false;
                } else if (liveHdr == null) {
                    externalDrift = true;
                } else if (baselineHeaders.equals(liveHdr)) {
                    externalDrift = false;
                } else if (chain != null
                        && !chain.broken()
                        && chain.start() != null
                        && chain.start().equals(baselineHeaders)
                        && chain.end().equals(liveHdr)) {
                    baselineHeaders = liveHdr;
                    externalDrift = false;
                } else {
                    externalDrift = true;
                }
            }
            if (externalDrift) {
                clear();
                synchronized (baselineLock) {
                    baselineHeaders = liveHdr;
                }
            }
        }
        super.update(song, lnmode);
    }

    private void recordBaselineIfUnset() {
        if (data == null || data.getPlayerDirectoryPath() == null) {
            return;
        }
        synchronized (baselineLock) {
            if (baselineHeaders != null) {
                return;
            }
        }
        PlayDataAccessor.ScoreHeaderPair hdr = data.captureScoreHeaderPair();
        if (hdr != null) {
            synchronized (baselineLock) {
                if (baselineHeaders == null) {
                    baselineHeaders = hdr;
                }
            }
        }
    }

    boolean needsPlannedMode(SongData song) { return song.hasRandomSequence() || config.getLongnoteMode() > 0; }

    int scoringMode(SongData song, int lnmode) {
        if (!needsPlannedMode(song)) return song.hasUndefinedLongNote() ? lnmode : 0;
        return scoringModes.computeIfAbsent(cacheKey(song, lnmode), key -> {
            try {
                var model = loadModel(song, lnmode);
                if (model != null) return model.containsUndefinedLongNote() ? model.getLntype() : 0;
            } catch (RuntimeException ignored) { /* Keep indexed metadata when the chart cannot be previewed. */ }
            return song.hasUndefinedLongNote() ? lnmode : 0;
        });
    }

    @Override protected String cacheKey(SongData song, int lnmode) { return cacheKey(song) + ":" + lnmode; }

    public PrimaryScoringSelection.ScoringInfo scoringInfo(SongData song, int lnmode) {
        return scoringInfos.computeIfAbsent(cacheKey(song) + ":" + lnmode, key -> {
            var rule = effectiveRule(song, lnmode);
            if ((rule == SecondaryScoringRule.BEATORAJA || rule == SecondaryScoringRule.LR2)
                    && config.getLongnoteMode() == 0 && config.getExtranoteDepth() == 0 && !song.hasRandomSequence())
                return new PrimaryScoringSelection.ScoringInfo(song.getNotes(), song.getNotes() * 2);
            try {
                var model = loadModel(song, lnmode);
                return model != null ? PrimaryScoringSelection.scoringInfo(rule, model) : null;
            } catch (java.io.IOException | RuntimeException e) { return null; }
        });
    }

    private BMSModel loadModel(SongData song, int lnmode) {
        BMSModel model;
        if (song.getPath() == null) {
            var original = song.getBMSModel();
            var info = original != null ? original.getChartInformation() : null;
            if (info == null) return config.getLongnoteMode() == 0 ? original : null;
            var decoder = info.source != null ? QuietChartDecoders.getDecoder(info.source) : QuietChartDecoders.getDecoder(info.path);
            var input = info.source != null ? new ChartInformation(info.source, lnmode, null) : new ChartInformation(info.path, lnmode, null);
            model = decoder != null
                    ? QuietChartDecoders.decodeQuietly(() -> config.getChartScoringPlan(song.getSha256()).decode(decoder, input))
                    : null;
        }
        else {
            var file = SongResources.fromPath(Path.of(song.getPath()));
            var source = new ChartSource() {
                public String location() { return file.displayPath(); }
                public java.io.InputStream openStream() throws java.io.IOException { return file.openStream(); }
            };
            var decoder = QuietChartDecoders.getDecoder(source);
            var input = new ChartInformation(source, lnmode, null);
            model = decoder != null
                    ? QuietChartDecoders.decodeQuietly(() -> config.getChartScoringPlan(song.getSha256()).decode(decoder, input))
                    : null;
        }
        if (model != null) {
            bms.model.BMSModelUtils.setStartNoteTime(model, 1000);
            BMSPlayerRule.validate(model);
            for (var modifier : config.getChartScoringPlan(song.getSha256()).modifiers(config)) modifier.modify(model);
        }
        return model;
    }

    public PrimaryScoreDataCache(PlayDataAccessor data, PlayerConfig config) { this.data = data; this.config = config; }

    private static Mode mode(SongData song) {
        if (song == null) {
            return null;
        }
        int id = song.getMode();
        if (id == Mode.POPN_9K.id) {
            BMSModel model = song.getBMSModel();
            if (model != null && model.getMode() == Mode.POPN_5K) {
                return Mode.POPN_5K;
            }
            return Mode.POPN_9K;
        }
        for (Mode mode : MODES) {
            if (mode.id == id) {
                return mode;
            }
        }
        return null;
    }

    int selectionContext() {
        return Objects.hash(config.getGauge(), config.getLnmode(), keyModeConvertContext(), config.getDoubleoption(),
                config.getLongnoteMode(), config.getLongnoteRate(), modifierContext(),
                config.isLr2Mode(), config.isSyncScoring());
    }

    @Override protected String cacheKey(SongData song) {
        return song.getSha256() + ":" + config.getPrimaryScoringRule(mode(song)).id() + ":" + config.getGauge()
                + ":" + keyModeConvertContext() + ":" + config.getDoubleoption() + ":" + config.getLongnoteMode()
                + ":" + config.getLongnoteRate() + ":" + modifierContext() + ":" + config.getChartScoringPlan(song.getSha256()).seed();
    }

    /** KEY MODE CONVERT and its options as a cache key component. */
    private String keyModeConvertContext() {
        var convert = KeyModeConvert.Setting.of(config);
        return convert.convert() == KeyModeConvert.OFF ? "0"
                : convert.convert().id() + "/" + convert.sevenToNinePattern() + "/" + convert.sevenToNineType() + "/" + convert.doubleMirrorScratch();
    }

    private int modifierContext() {
        return Objects.hash(config.getScrollMode(), config.getScrollSection(), config.getScrollRate(), config.getMineMode(),
                config.getExtranoteType(), config.getExtranoteDepth(), config.isExtranoteScratch());
    }

    public PrimaryScoringSelection selectionFor(SongData song, int lnmode) {
        return selections.computeIfAbsent(cacheKey(song) + ":" + lnmode, key -> computeSelection(song, lnmode));
    }

    public SecondaryScoringRule effectiveRule(SongData song, int lnmode) {
        return selectionFor(song, lnmode).effective();
    }

    /** Whether LR2 scoring is eligible for this song under the current select options (including sync gauge mapping). */
    public boolean isLr2EligibleForSync(SongData song, int lnmode) {
        if (config.isLr2Mode()) {
            return selectionFor(song, lnmode).effective() == SecondaryScoringRule.LR2;
        }
        return lr2SyncEligibility.computeIfAbsent(cacheKey(song) + ":" + lnmode, key -> {
            int mappedGauge = LunaticRave2GrooveGauge.mapBeatorajaGauge(config.getGauge());
            return computeLr2Selection(song, lnmode, mappedGauge).effective() == SecondaryScoringRule.LR2;
        });
    }

    private PrimaryScoringSelection computeSelection(SongData song, int lnmode) {
        var requested = config.getPrimaryScoringRule(mode(song));
        if (requested == SecondaryScoringRule.BEATORAJA) return PrimaryScoringSelection.standard();
        return computeLr2Selection(song, lnmode, config.getGauge());
    }

    private PrimaryScoringSelection computeLr2Selection(SongData song, int lnmode, int gauge) {
        var mode = mode(song);
        if (mode != null && KeyModeConvert.Setting.of(config).target(mode) != null)
            return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Converted key mode");
        // Ordinary LR2 eligibility is fully described by indexed chart features. Avoid decoding every song in a folder.
        if (config.getLongnoteMode() == 0 && !song.hasRandomSequence()) {
            boolean keys = mode == Mode.BEAT_5K || mode == Mode.BEAT_7K || mode == Mode.POPN_9K || mode == Mode.BEAT_10K || mode == Mode.BEAT_14K;
            if (!keys) return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Unsupported key mode");
            boolean supportedGauge = gauge == AbstractGrooveGauge.NORMAL || gauge == AbstractGrooveGauge.EASY
                    || gauge == AbstractGrooveGauge.HARD || gauge == AbstractGrooveGauge.EXHARD
                    || gauge == AbstractGrooveGauge.HAZARD;
            if (!supportedGauge) return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Unsupported gauge");
            boolean bms = song.getPath() == null
                    || !song.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".bmson");
            if (!bms) return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "BMSON chart");
            boolean ordinaryLn = !song.hasChargeNote() && !song.hasHellChargeNote() && (!song.hasUndefinedLongNote() || lnmode == 0);
            if (!ordinaryLn) return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Unsupported LN format");
            return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, "");
        }
        try {
            BMSModel model = loadModel(song, lnmode);
            return model != null ? PrimaryScoringSelection.preview(SecondaryScoringRule.LR2, model, gauge)
                    : new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Unsupported chart");
        } catch (RuntimeException e) {
            return new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.BEATORAJA, "Unsupported chart");
        }
    }

    private ScoreData read(SongData song, int lnmode, SecondaryScoringRule rule) {
        int mode = scoringMode(song, lnmode);
        return rule == SecondaryScoringRule.BEATORAJA
                ? data.readScoreData(song.getSha256(), true, mode)
                : data.readRuleBest(rule, song.getSha256(), mode);
    }

    @Override protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
        recordBaselineIfUnset();
        return read(song, lnmode, effectiveRule(song, lnmode));
    }

    @Override protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
        recordBaselineIfUnset();
        var standardBatch = new ArrayList<SongData>();
        var lr2Batch = new ArrayList<SongData>();
        var planned = new ArrayList<SongData>();
        for (var song : songs) {
            if (song == null) continue;
            var rule = effectiveRule(song, lnmode);
            if (needsPlannedMode(song)) {
                planned.add(song);
            } else if (rule == SecondaryScoringRule.BEATORAJA) {
                standardBatch.add(song);
            } else {
                lr2Batch.add(song);
            }
        }
        if (!standardBatch.isEmpty()) {
            data.readScoreDatas(collector, standardBatch.toArray(SongData[]::new), lnmode);
        }
        if (!lr2Batch.isEmpty()) {
            data.readRuleBests(SecondaryScoringRule.LR2, collector, lr2Batch.toArray(SongData[]::new), lnmode);
        }
        for (var song : planned) {
            collector.collect(song, read(song, lnmode, effectiveRule(song, lnmode)));
        }
    }
}
