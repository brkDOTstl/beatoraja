package bms.player.beatoraja.select;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.song.SongData;

/**
 * Dedicated score cache for the virtual local opposite-rule rival under {@code syncScoring}.
 *
 * <p>Strictly isolated from {@link PrimaryScoreDataCache}: never shares mutable {@link ScoreData}
 * instances, never creates LR2 databases on read, never caches transient {@link SQLException}
 * failures as missing scores, and never falls back to the player's own primary-rule score.
 */
public final class VirtualOppositeRuleScoreCache extends ScoreDataCache {

	public static final String LABEL_LR2 = "LOCAL (LR2)";
	public static final String LABEL_BEATORAJA = "LOCAL (beatoraja)";

	private final PlayDataAccessor data;
	private final PlayerConfig config;
	private final PrimaryScoreDataCache primaryCache;
	private final Object baselineLock = new Object();
	private PlayDataAccessor.ScoreHeaderPair baselineHeaders;

	public VirtualOppositeRuleScoreCache(
			PlayDataAccessor data,
			PlayerConfig config,
			PrimaryScoreDataCache primaryCache) {
		this.data = data;
		this.config = config;
		this.primaryCache = primaryCache;
	}

	public static String labelForOppositeRule(SecondaryScoringRule opposite) {
		if (opposite == null) {
			return "";
		}
		return opposite == SecondaryScoringRule.LR2 ? LABEL_LR2 : LABEL_BEATORAJA;
	}

	public String activeRivalName() {
		return config != null && config.isLr2Mode() ? LABEL_BEATORAJA : LABEL_LR2;
	}

	/**
	 * Resolves the strictly opposite local rule for {@code song}, or {@code null} when
	 * {@code syncScoring} is disabled, the chart is unsupported for dual-rule comparison, or
	 * {@code LR2} fell back to {@code BEATORAJA} (preventing self-score comparison).
	 */
	public SecondaryScoringRule oppositeRuleFor(SongData song, int lnmode) {
		if (song == null || config == null || primaryCache == null || !config.isSyncScoring()) {
			return null;
		}
		final SecondaryScoringRule primary = primaryCache.effectiveRule(song, lnmode);
		if (primary == SecondaryScoringRule.LR2) {
			return SecondaryScoringRule.BEATORAJA;
		}
		if (config.isLr2Mode()) {
			// Primary fell back LR2 -> BEATORAJA on an LR2-ineligible chart; never compare against self.
			return null;
		}
		if (!primaryCache.isLr2EligibleForSync(song, lnmode)) {
			return null;
		}
		return SecondaryScoringRule.LR2;
	}

	public String oppositeRuleLabel(SongData song, int lnmode) {
		return labelForOppositeRule(oppositeRuleFor(song, lnmode));
	}

	public boolean canCompare(SongData song, int lnmode) {
		return oppositeRuleFor(song, lnmode) != null;
	}

	public void onScoringContextChanged() {
		clear();
	}

	@Override
	public void clear() {
		super.clear();
		synchronized (baselineLock) {
			baselineHeaders = null;
		}
	}

	/**
	 * Clears only this virtual opposite-rule cache when underlying local score DB headers drifted
	 * relative to this cache's verified baseline. Never touches {@link PrimaryScoreDataCache}.
	 */
	public boolean invalidateIfExternallyDrifted(PlayDataAccessor.ScoreHeaderPair liveHdr) {
		if (data == null || data.getPlayerDirectoryPath() == null) {
			return false;
		}
		final boolean shouldClear;
		synchronized (baselineLock) {
			if (baselineHeaders == null) {
				baselineHeaders = liveHdr;
				return false;
			}
			if (liveHdr != null && baselineHeaders.equals(liveHdr)) {
				return false;
			}
			shouldClear = true;
		}
		if (shouldClear) {
			clear();
			synchronized (baselineLock) {
				baselineHeaders = liveHdr;
			}
		}
		return shouldClear;
	}

	@Override
	public void update(SongData song, int lnmode) {
		if (song == null) {
			return;
		}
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
		final PlayDataAccessor.ScoreHeaderPair hdr = data.captureScoreHeaderPair();
		if (hdr != null) {
			synchronized (baselineLock) {
				if (baselineHeaders == null) {
					baselineHeaders = hdr;
				}
			}
		}
	}

	@Override
	protected String cacheKey(SongData song, int lnmode) {
		final SecondaryScoringRule opposite = oppositeRuleFor(song, lnmode);
		final String base = primaryCache != null ? primaryCache.cacheKey(song, lnmode) : (song.getSha256() + ":" + lnmode);
		return base + "|opp:" + (opposite != null ? opposite.id() : "none");
	}

	@Override
	protected ScoreData adaptResult(ScoreData cached) {
		return cached != null ? cached.copy() : null;
	}

	private static ScoreData stampCopy(ScoreData raw, SecondaryScoringRule opposite) {
		if (raw == null) {
			return null;
		}
		final ScoreData copy = raw.copy();
		copy.setPlayer(labelForOppositeRule(opposite));
		return copy;
	}

	@Override
	protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
		recordBaselineIfUnset();
		if (song == null || data == null) {
			return null;
		}
		final SecondaryScoringRule opposite = oppositeRuleFor(song, lnmode);
		if (opposite == null) {
			return null;
		}
		final int mode = primaryCache.scoringMode(song, lnmode);
		try {
			final ScoreData score = data.findRuleBestReadOnly(opposite, song.getSha256(), mode);
			return stampCopy(score, opposite);
		} catch (SQLException e) {
			Logger.getGlobal().log(Level.WARNING, "Could not read virtual opposite-rule score for " + opposite.id(), e);
			return TRANSIENT_READ_ERROR;
		}
	}

	@Override
	protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
		recordBaselineIfUnset();
		if (songs == null || songs.length == 0) {
			return;
		}
		if (data == null) {
			for (SongData song : songs) {
				if (song != null) {
					collector.collect(song, null);
				}
			}
			return;
		}
		final var beatorajaBatch = new ArrayList<SongData>();
		final var lr2Batch = new ArrayList<SongData>();
		final var planned = new ArrayList<SongData>();
		for (SongData song : songs) {
			if (song == null) {
				continue;
			}
			final SecondaryScoringRule opposite = oppositeRuleFor(song, lnmode);
			if (opposite == null) {
				collector.collect(song, null);
			} else if (primaryCache.needsPlannedMode(song)) {
				planned.add(song);
			} else if (opposite == SecondaryScoringRule.BEATORAJA) {
				beatorajaBatch.add(song);
			} else {
				lr2Batch.add(song);
			}
		}
		if (!beatorajaBatch.isEmpty()) {
			data.readScoreDatas(
					(song, score) -> collector.collect(song, stampCopy(score, SecondaryScoringRule.BEATORAJA)),
					beatorajaBatch.toArray(SongData[]::new),
					lnmode);
		}
		if (!lr2Batch.isEmpty()) {
			data.readRuleBestsReadOnly(
					SecondaryScoringRule.LR2,
					(song, score) -> collector.collect(song, stampCopy(score, SecondaryScoringRule.LR2)),
					lr2Batch.toArray(SongData[]::new),
					lnmode);
		}
		for (SongData song : planned) {
			final SecondaryScoringRule opposite = oppositeRuleFor(song, lnmode);
			if (opposite == null) {
				collector.collect(song, null);
				continue;
			}
			final int mode = primaryCache.scoringMode(song, lnmode);
			try {
				final ScoreData score = data.findRuleBestReadOnly(opposite, song.getSha256(), mode);
				collector.collect(song, stampCopy(score, opposite));
			} catch (SQLException e) {
				Logger.getGlobal().log(Level.WARNING, "Could not read virtual opposite-rule score for " + opposite.id(), e);
			}
		}
	}
}
