package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.pattern.KeyModeConvert;

/** Frozen before play. The effective rule owns note consumption, sound, gauges and closure for the whole song. */
public record PrimaryScoringSelection(SecondaryScoringRule requested, SecondaryScoringRule effective, String reason) {
    public record ScoringInfo(int notes, int maximumScore) {}

    public static ScoringInfo scoringInfo(SecondaryScoringRule effective, BMSModel model) throws java.io.IOException {
        int notes = model.getTotalNotes();
        return new ScoringInfo(notes, notes * 2);
    }
    public static PrimaryScoringSelection standard() {
        return new PrimaryScoringSelection(SecondaryScoringRule.BEATORAJA, SecondaryScoringRule.BEATORAJA, "");
    }

    public boolean isStandard() { return effective == SecondaryScoringRule.BEATORAJA; }

    /**
     * Returns the primary scoring rule id recorded in a replay that this build can no longer play back, or
     * {@code null} when the replay is supported. A missing or blank id is a legacy beatoraja replay and is
     * supported; {@code beatoraja} and {@code lr2} are supported; every other id (for example a removed rule) is not.
     */
    public static String unsupportedReplayRule(ReplayData replay) {
        if (replay == null) return null;
        String id = replay.primaryScoringRuleId;
        if (id == null || id.isBlank()) return null;
        return SecondaryScoringRule.byId(id) == null ? id : null;
    }

    /** {@code true} unless the replay was recorded with a primary scoring rule this build does not implement. */
    public static boolean isReplaySupported(ReplayData replay) {
        return unsupportedReplayRule(replay) == null;
    }

    /** User-facing message for a replay rejected by {@link #unsupportedReplayRule(ReplayData)}. */
    public static String unsupportedReplayMessage(String ruleId) {
        return "Replay uses unsupported scoring rule \"" + ruleId + "\" and cannot be played back";
    }

    /** User-facing message for an existing replay file that is corrupt, empty or mismatched in course length. */
    public static String invalidReplayMessage() {
        return "Replay data is invalid or could not be loaded";
    }

    /** User-facing message when an explicit replay slot has no replay for the active scoring rule. */
    public static String missingReplayMessage() {
        return "Replay data was not found for the active scoring rule";
    }

    static PrimaryScoringSelection resolveReplay(ReplayData replay, BMSModel model, PlayerResource resource) {
        String unsupported = unsupportedReplayRule(replay);
        // Callers reject unsupported replays before play; never report this as a plain beatoraja replay.
        if (unsupported != null) return fallback(SecondaryScoringRule.BEATORAJA, unsupportedReplayMessage(unsupported));
        var rule = SecondaryScoringRule.byId(replay.primaryScoringRuleId);
        if (rule == null) return standard();
        if (replay.scoringRuleVersion != 1) return fallback(rule, "Unsupported replay rule version");
        var selection = resolve(rule, model, resource, replay.gauge);
        var requested = SecondaryScoringRule.byId(replay.requestedPrimaryScoringRuleId);
        if (rule == SecondaryScoringRule.BEATORAJA && requested != null) {
            return new PrimaryScoringSelection(requested, SecondaryScoringRule.BEATORAJA,
                    replay.primaryScoringFallbackReason != null ? replay.primaryScoringFallbackReason : "");
        }
        return selection;
    }

    static PrimaryScoringSelection resolve(SecondaryScoringRule requested, BMSModel model, PlayerResource resource, int gauge) {
        return resolve(requested, model, resource.getOriginalMode(), resource.getPlayMode(),
                resource.getCourseBMSModels() != null, gauge, resource.getChartRuleParameters());
    }

    /** Selection preview uses the same eligibility checks as play, before chart normalization. */
    public static PrimaryScoringSelection preview(SecondaryScoringRule requested, BMSModel model, int gauge) {
        return resolve(requested, model, model.getMode(), BMSPlayerMode.PLAY, false, gauge,
                model.getPath() != null && model.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".bmson")
                        ? null : BMSPlayerRule.ChartParameters.fromBms(model));
    }

    /** Selection preview using the player's current global scoring switch, gauge, and key-mode conversion. */
    public static PrimaryScoringSelection preview(PlayerConfig config, BMSModel model) {
        if (config == null || model == null) return standard();
        var requested = config.getPrimaryScoringRule(model.getMode());
        if (requested == SecondaryScoringRule.BEATORAJA) return standard();
        if (KeyModeConvert.Setting.of(config).target(model.getMode()) != null) {
            return fallback(requested, "Converted key mode");
        }
        return preview(requested, model, config.getGauge());
    }

    private static PrimaryScoringSelection resolve(SecondaryScoringRule requested, BMSModel model, Mode originalMode,
            BMSPlayerMode playMode, boolean course, int gauge, BMSPlayerRule.ChartParameters parameters) {
        if (requested == null || requested == SecondaryScoringRule.BEATORAJA) return standard();
        if (playMode == null || course
                || (playMode.mode != BMSPlayerMode.Mode.PLAY && playMode.mode != BMSPlayerMode.Mode.REPLAY)) {
            return fallback(requested, "Single-song play only");
        }
        if (model.getMode() != originalMode) return fallback(requested, "Converted key mode");
        // LR2 is the only non-standard primary rule.
        boolean eligible = BMSPlayerRule.select(BMSPlayerRule.LunaticRave2, model, originalMode,
                BMSPlayerMode.PLAY, false, gauge, parameters) == BMSPlayerRule.LunaticRave2;
        return eligible ? selected(requested) : fallback(requested, "Unsupported gauge, key mode or LN format");
    }

    private static PrimaryScoringSelection selected(SecondaryScoringRule rule) { return new PrimaryScoringSelection(rule, rule, ""); }
    private static PrimaryScoringSelection fallback(SecondaryScoringRule rule, String reason) {
        return new PrimaryScoringSelection(rule, SecondaryScoringRule.BEATORAJA, reason);
    }
}
