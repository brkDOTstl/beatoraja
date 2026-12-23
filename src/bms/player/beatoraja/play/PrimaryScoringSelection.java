package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.song.SongData;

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
        if (resource != null && resource.getCourseBMSModels() != null) {
            return resolveCourse(requested, model, resource, gauge);
        }
        return resolve(requested, model, resource.getOriginalMode(), resource.getPlayMode(),
                false, gauge, resource.getChartRuleParameters());
    }

    /** Selection preview uses the same eligibility checks as play, before chart normalization. */
    public static PrimaryScoringSelection preview(SecondaryScoringRule requested, BMSModel model, int gauge) {
        return resolve(requested, model, model.getMode(), BMSPlayerMode.PLAY, false, gauge,
                isBmsonPath(model.getPath()) ? null : BMSPlayerRule.ChartParameters.fromBms(model));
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

    /** Course selection preview using indexed song metadata (avoids decoding every song in a course list). */
    public static PrimaryScoringSelection previewCourse(PlayerConfig config, CourseData course, SongData[] songs, int lnmode) {
        if (config == null || !config.isLr2Mode()) return standard();
        final var requested = SecondaryScoringRule.LR2;
        if (course == null || songs == null || songs.length == 0) {
            return fallback(requested, "Single-song play only");
        }
        if (hasUnsupportedCourseConstraint(course)) {
            return fallback(requested, "Unsupported course constraint");
        }
        final int gauge = config.getGauge();
        if (!isLr2SupportedGauge(gauge)) {
            return fallback(requested, "Unsupported gauge");
        }
        final int effectiveLnmode = hasCourseConstraint(course, CourseDataConstraint.LN) ? 0 : lnmode;
        final KeyModeConvert.Setting convert = KeyModeConvert.Setting.of(config);
        for (SongData song : songs) {
            if (song == null) return fallback(requested, "Unsupported chart");
            Mode mode = modeOfSong(song);
            if (mode != null && convert.target(mode) != null) {
                return fallback(requested, "Converted key mode");
            }
            if (!isLr2SupportedMode(mode)) {
                return fallback(requested, "Unsupported key mode");
            }
            if (isBmsonPath(song.getPath())) {
                return fallback(requested, "BMSON chart");
            }
            boolean ordinaryLn = !song.hasChargeNote() && !song.hasHellChargeNote()
                    && (!song.hasUndefinedLongNote() || effectiveLnmode == 0);
            if (!ordinaryLn) {
                return fallback(requested, "Unsupported LN format");
            }
        }
        return selected(requested);
    }

    /** Course selection preview using decoded course stage models. */
    public static PrimaryScoringSelection previewCourse(PlayerConfig config, CourseData course, BMSModel[] models, int lnmode) {
        if (config == null || !config.isLr2Mode()) return standard();
        final var requested = SecondaryScoringRule.LR2;
        if (course == null || models == null || models.length == 0) {
            return fallback(requested, "Single-song play only");
        }
        if (hasUnsupportedCourseConstraint(course)) {
            return fallback(requested, "Unsupported course constraint");
        }
        final int gauge = config.getGauge();
        if (!isLr2SupportedGauge(gauge)) {
            return fallback(requested, "Unsupported gauge");
        }
        final boolean forceOrdinaryLn = hasCourseConstraint(course, CourseDataConstraint.LN);
        final KeyModeConvert.Setting convert = KeyModeConvert.Setting.of(config);
        for (BMSModel stage : models) {
            if (stage == null || stage.getMode() == null) return fallback(requested, "Unsupported chart");
            if (convert.target(stage.getMode()) != null) {
                return fallback(requested, "Converted key mode");
            }
            if (!isLr2SupportedMode(stage.getMode())) {
                return fallback(requested, "Unsupported key mode");
            }
            if (isBmsonPath(stage.getPath())) {
                return fallback(requested, "BMSON chart");
            }
            var params = BMSPlayerRule.ChartParameters.fromBms(stage);
            boolean eligible = BMSPlayerRule.selectForCourse(BMSPlayerRule.LunaticRave2, stage, stage.getMode(),
                    BMSPlayerMode.PLAY, gauge, params, forceOrdinaryLn) == BMSPlayerRule.LunaticRave2;
            if (!eligible) {
                return fallback(requested, "Unsupported gauge, key mode or LN format");
            }
            if (!forceOrdinaryLn && stage.containsUndefinedLongNote() && lnmode != 0) {
                return fallback(requested, "Unsupported LN format");
            }
        }
        return selected(requested);
    }

    private static PrimaryScoringSelection resolveCourse(SecondaryScoringRule requested, BMSModel model,
            PlayerResource resource, int gauge) {
        if (requested == null || requested == SecondaryScoringRule.BEATORAJA) return standard();
        final CourseData courseData = resource.getCourseData();
        final BMSModel[] courseModels = resource.getCourseBMSModels();
        final BMSPlayerMode playMode = resource.getPlayMode();
        if (courseData == null || courseModels == null || courseModels.length == 0
                || playMode == null
                || (playMode.mode != BMSPlayerMode.Mode.PLAY && playMode.mode != BMSPlayerMode.Mode.REPLAY)) {
            return fallback(requested, "Single-song play only");
        }
        if (hasUnsupportedCourseConstraint(courseData)) {
            return fallback(requested, "Unsupported course constraint");
        }
        if (!isLr2SupportedGauge(gauge)) {
            return fallback(requested, "Unsupported gauge, key mode or LN format");
        }
        final Mode originalMode = resource.getOriginalMode();
        if (model == null || model.getMode() != originalMode) {
            return fallback(requested, "Converted key mode");
        }
        final boolean forceOrdinaryLn = hasCourseConstraint(courseData, CourseDataConstraint.LN);
        if (isBmsonPath(model.getPath())) {
            return fallback(requested, "BMSON chart");
        }
        if (BMSPlayerRule.selectForCourse(BMSPlayerRule.LunaticRave2, model, originalMode,
                BMSPlayerMode.PLAY, gauge, resource.getChartRuleParameters(), forceOrdinaryLn) != BMSPlayerRule.LunaticRave2) {
            return fallback(requested, "Unsupported gauge, key mode or LN format");
        }
        final PlayerConfig pconfig = resource.getPlayerConfig();
        final KeyModeConvert.Setting convert = playMode.mode == BMSPlayerMode.Mode.PLAY && pconfig != null
                ? KeyModeConvert.Setting.of(pconfig) : null;
        final BMSPlayerRule.ChartParameters[] stageParams = resource.getCourseChartRuleParameters();
        for (int i = 0; i < courseModels.length; i++) {
            BMSModel stage = courseModels[i];
            if (stage == null || stage.getMode() == null) {
                return fallback(requested, "Unsupported chart");
            }
            if (convert != null && convert.target(stage.getMode()) != null) {
                return fallback(requested, "Converted key mode");
            }
            if (isBmsonPath(stage.getPath())) {
                return fallback(requested, "BMSON chart");
            }
            BMSPlayerRule.ChartParameters params;
            if (stageParams != null && i < stageParams.length) {
                params = stageParams[i];
            } else if (stage == model) {
                params = resource.getChartRuleParameters();
            } else {
                params = BMSPlayerRule.ChartParameters.fromBms(stage);
            }
            if (BMSPlayerRule.selectForCourse(BMSPlayerRule.LunaticRave2, stage, stage.getMode(),
                    BMSPlayerMode.PLAY, gauge, params, forceOrdinaryLn) != BMSPlayerRule.LunaticRave2) {
                return fallback(requested, "Unsupported gauge, key mode or LN format");
            }
        }
        return selected(requested);
    }

    private static boolean hasUnsupportedCourseConstraint(CourseData course) {
        if (course == null || course.getConstraint() == null) return false;
        for (CourseDataConstraint c : course.getConstraint()) {
            if (c == null) continue;
            switch (c) {
                case CN, HCN, GAUGE_5KEYS, GAUGE_7KEYS, GAUGE_9KEYS, GAUGE_24KEYS -> { return true; }
                default -> {}
            }
        }
        return false;
    }

    private static boolean hasCourseConstraint(CourseData course, CourseDataConstraint target) {
        if (course == null || course.getConstraint() == null) return false;
        for (CourseDataConstraint c : course.getConstraint()) {
            if (c == target) return true;
        }
        return false;
    }

    private static boolean isLr2SupportedGauge(int gauge) {
        return gauge == AbstractGrooveGauge.EASY || gauge == AbstractGrooveGauge.NORMAL
                || gauge == AbstractGrooveGauge.HARD || gauge == AbstractGrooveGauge.EXHARD
                || gauge == AbstractGrooveGauge.HAZARD;
    }

    private static boolean isLr2SupportedMode(Mode mode) {
        return mode == Mode.BEAT_5K || mode == Mode.BEAT_7K || mode == Mode.POPN_9K
                || mode == Mode.BEAT_10K || mode == Mode.BEAT_14K;
    }

    private static boolean isBmsonPath(String path) {
        return path != null && path.toLowerCase(java.util.Locale.ROOT).endsWith(".bmson");
    }

    private static Mode modeOfSong(SongData song) {
        int id = song.getMode();
        if (id == Mode.POPN_9K.id) {
            if (song.getBMSModel() != null && song.getBMSModel().getMode() == Mode.POPN_5K) {
                return Mode.POPN_5K;
            }
            return Mode.POPN_9K;
        }
        for (Mode mode : Mode.values()) {
            if (mode.id == id) return mode;
        }
        return null;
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
