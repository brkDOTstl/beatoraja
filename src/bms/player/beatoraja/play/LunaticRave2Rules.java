package bms.player.beatoraja.play;

/** Timing and gauge parameters for the experimental LunaticRave2 rule. */
final class LunaticRave2Rules {
    enum JudgeTable {
        /** LR2 v2+ initial load table (single-song, retry, course stage 0, non-NONSTOP courses). */
        LOAD,
        /** LR2 v1 table and v2+ NONSTOP subsequent stages with explicit #RANK. */
        EVENT
    }

    enum CourseTable {
        /** Single-song LR2 gauge vectors. */
        SINGLE,
        /** LR2 course Table A (GRADE / class courses). */
        GRADE,
        /** LR2 course Table B (non-grade EXPERT / NONSTOP courses). */
        NON_GRADE
    }

    private static final int BAD_MS = 200;
    private static final int EMPTY_POOR_MS = 1_000;
    private static final int[][] LOAD_HIT_WINDOWS_MS = {{8, 24, 40}, {15, 30, 60}, {18, 40, 100}, {21, 60, 120}};
    private static final int[][] EVENT_HIT_WINDOWS_MS = {{12, 24, 60}, {15, 30, 80}, {18, 40, 100}, {21, 60, 120}};
    private static final int[] GAMBOL2_LOAD_WINDOWS_MS = {8, 12, 12};
    private static final int[] GAMBOL2_EVENT_WINDOWS_MS = {12, 12, 12};
    private static final int[] DAMAGE_BREAKS = {20, 30, 45, 60, 125, 250, 500, 1_000};
    private static final int[] DAMAGE_AT_START = {10, 7, 6, 5, 4, 3, 2};
    private static final int[] DAMAGE_DROP = {2, 1, 1, 1, 1, 1, 1};

    private final JudgeTable judgeTable;
    private final int effectiveRank;
    private final int[] hitWindows;
    private final int total;

    LunaticRave2Rules(BMSPlayerRule.ChartParameters chart, int notes) {
        this(chart, notes, JudgeTable.LOAD, 0);
    }

    static LunaticRave2Rules forJudgeTable(BMSPlayerRule.ChartParameters chart, int notes, JudgeTable table, int gambol) {
        return new LunaticRave2Rules(chart, notes, table, gambol);
    }

    private LunaticRave2Rules(BMSPlayerRule.ChartParameters chart, int notes, JudgeTable table, int gambol) {
        this.judgeTable = table != null ? table : JudgeTable.LOAD;
        int rawRank = chart != null ? chart.rank() : 2;
        this.effectiveRank = normalizeRank(rawRank);
        this.hitWindows = resolveHitWindows(this.effectiveRank, this.judgeTable, gambol);
        this.total = chart != null && chart.total() >= 1 ? (int) chart.total() : defaultTotal(notes);
    }

    static int normalizeRank(int rawRank) {
        return rawRank >= 0 && rawRank < LOAD_HIT_WINDOWS_MS.length ? rawRank : 2;
    }

    private static int[] resolveHitWindows(int normalizedRank, JudgeTable table, int gambol) {
        int[][] source = table == JudgeTable.EVENT ? EVENT_HIT_WINDOWS_MS : LOAD_HIT_WINDOWS_MS;
        if (gambol == 2) {
            return table == JudgeTable.EVENT ? GAMBOL2_EVENT_WINDOWS_MS : GAMBOL2_LOAD_WINDOWS_MS;
        }
        if (gambol == 1) {
            return source[0];
        }
        return source[normalizedRank];
    }

    JudgeTable judgeTable() {
        return judgeTable;
    }

    int effectiveRank() {
        return effectiveRank;
    }

    static int defaultTotal(int notes) {
        double autoVal = notes < 400
                ? notes / 5.0 + 200.0
                : notes < 600
                        ? (notes - 400) / 2.5 + 280.0
                        : (notes - 600) / 5.0 + 360.0;
        return (int) (autoVal * 0.8);
    }

    /**
     * Maps a BMSON {@code judge_rank} percentage (or legacy 0..3 rank) into an LR2 rank 0..3.
     * Negative values, {@code null}, and {@code 4} fall back to NORMAL ({@code 2});
     * {@code 0..3} pass through; {@code 5..58 -> 0} (VH), {@code 59..84 -> 1} (HARD),
     * {@code 85..113 -> 2} (NORMAL), {@code >= 114 -> 3} (EASY).
     */
    static int mapBmsonJudgeRank(Integer bmsonJudgeRank) {
        if (bmsonJudgeRank == null) return 2;
        int r = bmsonJudgeRank;
        if (r < 0 || r == 4) return 2;
        if (r <= 3) return r;
        if (r <= 58) return 0;
        if (r <= 84) return 1;
        if (r <= 113) return 2;
        return 3;
    }

    /**
     * Maps a BMSON {@code total} percentage onto LR2's integer default TOTAL formula.
     * Non-finite or {@code <= 0} percentages are treated as {@code 100.0}; tiny positive percentages clamp to {@code 1}.
     */
    static int mapBmsonTotal(double bmsonTotalPercent, int notes) {
        double pct = (!Double.isFinite(bmsonTotalPercent) || bmsonTotalPercent <= 0.0) ? 100.0 : bmsonTotalPercent;
        return Math.max(1, (int) (defaultTotal(notes) * pct / 100.0));
    }

    boolean isLate(long timeMs, long noteUs, boolean longNoteHead) {
        int lateWindowMs = longNoteHead ? hitWindows[2] : BAD_MS;
        return timeMs * 1_000 - noteUs > lateWindowMs * 1_000L;
    }

    int[] judgeArea() {
        return new int[]{-hitWindows[0], hitWindows[0], -hitWindows[1], hitWindows[1],
                -hitWindows[2], hitWindows[2], -BAD_MS, BAD_MS, -BAD_MS, EMPTY_POOR_MS};
    }

    long missAtMs(long noteUs, boolean longNoteHead) {
        return noteUs / 1_000 + (longNoteHead ? hitWindows[2] : BAD_MS) + 1;
    }

    int judge(long earlyMs) {
        long gap = Math.abs(earlyMs);
        for (int i = 0; i < hitWindows.length; i++) {
            if (gap <= hitWindows[i]) return i;
        }
        if (gap <= BAD_MS) return 3;
        return earlyMs < EMPTY_POOR_MS ? 5 : -1;
    }

    static boolean canChainBad(long earlyMs) {
        return Math.abs(earlyMs) <= BAD_MS;
    }

    boolean isEarlyLongNoteRelease(long endUs, long releaseMs) {
        return releaseMs * 1_000L < endUs - hitWindows[2] * 1_000L;
    }

    static long longNoteEndMs(long endUs) {
        return Math.floorDiv(endUs + 999L, 1_000L);
    }

    static int computeMinBp(int bad, int miss, int emptyPoor, int totalNotes, int passedNotes, boolean finished) {
        int unjudged = finished ? 0 : Math.max(0, totalNotes - passedNotes);
        return bad + miss + emptyPoor + unjudged;
    }

    boolean isMinePress(long timeMs, long noteUs) {
        return noteUs - timeMs * 1_000 < hitWindows[1] * 1_000L;
    }

    double[] gaugeChanges(int type, int notes) {
        return gaugeChanges(type, CourseTable.SINGLE, notes);
    }

    /**
     * LR2 gauge delta vectors aligned with {@code otoge-core/src/gauge/mod.rs:326-379}
     * ({@code ParseBmsFile@0x4B0690} Table A for GRADE and Table B for non-grade EXPERT/NONSTOP).
     * Order: {@code [PG, GR, GD, BAD, missPOOR, emptyPOOR]}.
     * Preserves accepted Phase 7G.4 EXHARD drains and existing HAZARD semantics.
     */
    double[] gaugeChanges(int type, CourseTable courseTable, int notes) {
        final CourseTable effective = courseTable != null ? courseTable : CourseTable.SINGLE;
        if (effective == CourseTable.GRADE) {
            return switch (type) {
                case GrooveGauge.CLASS, GrooveGauge.NORMAL, GrooveGauge.EASY ->
                        new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0};
                case GrooveGauge.HARD -> {
                    double damage = hardDamageMultiplier(notes);
                    yield new double[]{0.1, 0.1, 0.04, -6 * damage, -10 * damage, -2 * damage};
                }
                case GrooveGauge.EXHARD -> {
                    double damage = hardDamageMultiplier(notes);
                    yield new double[]{0.1, 0.1, 0.04, -12 * damage, -20 * damage, -4 * damage};
                }
                case GrooveGauge.HAZARD -> new double[]{0, 0, 0, -100, -100, 0};
                default -> null;
            };
        }
        if (effective == CourseTable.NON_GRADE) {
            return switch (type) {
                case GrooveGauge.NORMAL -> new double[]{0.1, 0.1, 0.04, -1.5, -2.0, -1.5};
                case GrooveGauge.EASY -> new double[]{0.12, 0.12, 0.048, -1.2, -1.6, -1.2};
                case GrooveGauge.HARD -> {
                    double damage = hardDamageMultiplier(notes);
                    yield new double[]{0.1, 0.1, 0.05, -6 * damage, -10 * damage, -2 * damage};
                }
                case GrooveGauge.EXHARD -> {
                    double damage = hardDamageMultiplier(notes);
                    yield new double[]{0.1, 0.1, 0.05, -12 * damage, -20 * damage, -4 * damage};
                }
                case GrooveGauge.CLASS -> new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0};
                case GrooveGauge.HAZARD -> new double[]{0, 0, 0, -100, -100, 0};
                default -> null;
            };
        }
        double recovery = total / (double) Math.max(notes, 1);
        return switch (type) {
            case GrooveGauge.NORMAL -> new double[]{recovery, recovery, recovery / 2, -4, -6, -2};
            case GrooveGauge.EASY -> new double[]{recovery * 1.2, recovery * 1.2, recovery / 2 * 1.2, -3.2, -4.800000000000001, -1.6};
            case GrooveGauge.HARD -> {
                double damage = hardDamageMultiplier(notes);
                yield new double[]{0.1, 0.1, 0.05, -6 * damage, -10 * damage, -2 * damage};
            }
            case GrooveGauge.EXHARD -> {
                double damage = hardDamageMultiplier(notes);
                yield new double[]{0.1, 0.1, 0.05, -12 * damage, -20 * damage, -4 * damage};
            }
            case GrooveGauge.HAZARD -> new double[]{0, 0, 0, -100, -100, 0};
            case GrooveGauge.CLASS -> new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0};
            default -> null;
        };
    }

    private double hardDamageMultiplier(int notes) {
        return Math.max(noteDamage(notes) * 10, 100.0 / Math.max(1, (int) ((total - 80) / 16))) / 10;
    }

    private static double noteDamage(int notes) {
        if (notes < DAMAGE_BREAKS[0]) return 10;
        for (int i = 0; i < DAMAGE_AT_START.length; i++) {
            if (notes < DAMAGE_BREAKS[i + 1]) {
                return DAMAGE_AT_START[i] - DAMAGE_DROP[i] * (notes - DAMAGE_BREAKS[i])
                        / (double) (DAMAGE_BREAKS[i + 1] - DAMAGE_BREAKS[i]);
            }
        }
        return 1;
    }
}
