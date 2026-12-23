package bms.player.beatoraja.play;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.BMSONDecoder;
import bms.model.ChartInformation;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import com.badlogic.gdx.utils.Array;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.IntStream;

import static bms.player.beatoraja.play.AbstractGrooveGauge.NORMAL;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.7 headless parity tests for:
 * 1) LR2 LOAD vs EVENT judge tables, invalid rank fallback, and GAMBOL 1/2 windows;
 * 2) Real LunaticRave2JudgeManager boundary hits/misses across VH and HARD LOAD vs EVENT;
 * 3) NONSTOP multi-stage #RANK inheritance vs non-NONSTOP / retry / clear isolation;
 * 4) bmson judge_rank & total extension mapping, model immutability, and PrimaryScoringSelection fallback preservation.
 */
public final class Phase7G7Lr2EventJudgeAndBmsonMappingTest {

    public static void main(String[] args) throws Exception {
        testSection1JudgeTablesAndGambol();
        testSection2JudgeManagerLoadVsEventBoundaries();
        testSection3NonstopInheritanceAndIsolation();
        testSection4BmsonRankAndTotalExtensionMapping();
        System.out.println("Phase7G7Lr2EventJudgeAndBmsonMappingTest passed (4/4 sections)");
    }

    // =========================================================================
    // Section 1: LOAD vs EVENT Judge Tables, Invalid Ranks, & GAMBOL 1/2
    // =========================================================================
    private static void testSection1JudgeTablesAndGambol() {
        int[][] expectedLoad = {{8, 24, 40}, {15, 30, 60}, {18, 40, 100}, {21, 60, 120}};
        int[][] expectedEvent = {{12, 24, 60}, {15, 30, 80}, {18, 40, 100}, {21, 60, 120}};

        for (int rank = 0; rank < 4; rank++) {
            var params = new BMSPlayerRule.ChartParameters(rank, 300.0);
            var load = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.LOAD, 0);
            var event = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.EVENT, 0);

            check(load.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && load.effectiveRank() == rank,
                    "LOAD table metadata for rank " + rank);
            check(event.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT && event.effectiveRank() == rank,
                    "EVENT table metadata for rank " + rank);

            assertWindows(load, expectedLoad[rank], "LOAD rank=" + rank);
            assertWindows(event, expectedEvent[rank], "EVENT rank=" + rank);

            // Default constructor must stay on LOAD table.
            var defaultCtor = new LunaticRave2Rules(params, 100);
            check(defaultCtor.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD
                            && Arrays.equals(defaultCtor.judgeArea(), load.judgeArea()),
                    "Default ctor uses LOAD table for rank " + rank);
        }

        // Invalid ranks fall back to NORMAL (rank 2, {18, 40, 100}) in both LOAD and EVENT.
        for (int invalidRank : new int[]{-100, -1, 4, 5, 99}) {
            var params = new BMSPlayerRule.ChartParameters(invalidRank, 300.0);
            for (var table : LunaticRave2Rules.JudgeTable.values()) {
                var rules = LunaticRave2Rules.forJudgeTable(params, 100, table, 0);
                check(rules.effectiveRank() == 2,
                        "Invalid rank " + invalidRank + " normalizes to 2 on " + table + ", got " + rules.effectiveRank());
                assertWindows(rules, new int[]{18, 40, 100}, table + " invalidRank=" + invalidRank);
            }
        }

        // GAMBOL 1: overrides to VH windows of the active judge table regardless of chart rank.
        for (int rank = 0; rank < 4; rank++) {
            var params = new BMSPlayerRule.ChartParameters(rank, 300.0);
            var gambol1Load = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.LOAD, 1);
            var gambol1Event = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.EVENT, 1);
            assertWindows(gambol1Load, new int[]{8, 24, 40}, "GAMBOL1 LOAD rank=" + rank);
            assertWindows(gambol1Event, new int[]{12, 24, 60}, "GAMBOL1 EVENT rank=" + rank);
        }

        // GAMBOL 2: {8, 12, 12} on LOAD, {12, 12, 12} on EVENT regardless of chart rank.
        for (int rank = 0; rank < 4; rank++) {
            var params = new BMSPlayerRule.ChartParameters(rank, 300.0);
            var gambol2Load = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.LOAD, 2);
            var gambol2Event = LunaticRave2Rules.forJudgeTable(params, 100, LunaticRave2Rules.JudgeTable.EVENT, 2);
            assertWindows(gambol2Load, new int[]{8, 12, 12}, "GAMBOL2 LOAD rank=" + rank);
            assertWindows(gambol2Event, new int[]{12, 12, 12}, "GAMBOL2 EVENT rank=" + rank);

            // GAMBOL 2 EVENT has PG=GR=GD=12, so 12 -> PG and 13 -> BAD directly.
            check(gambol2Event.judge(12) == 0 && gambol2Event.judge(-12) == 0, "GAMBOL2 EVENT ±12 is PG");
            check(gambol2Event.judge(13) == 3 && gambol2Event.judge(-13) == 3, "GAMBOL2 EVENT ±13 skips GR/GD to BAD");
            // GAMBOL 2 LOAD has PG=8, GR=12, GD=12, so 8 -> PG, 9 -> GR, 12 -> GR, 13 -> BAD.
            check(gambol2Load.judge(8) == 0 && gambol2Load.judge(9) == 1
                            && gambol2Load.judge(12) == 1 && gambol2Load.judge(13) == 3,
                    "GAMBOL2 LOAD 8=PG, 9..12=GR, 13=BAD");
        }
    }

    private static void assertWindows(LunaticRave2Rules rules, int[] w, String tag) {
        int pg = w[0];
        int gr = w[1];
        int gd = w[2];
        int[] expectedArea = {-pg, pg, -gr, gr, -gd, gd, -200, 200, -200, 1_000};
        check(Arrays.equals(rules.judgeArea(), expectedArea),
                tag + ": judgeArea expected " + Arrays.toString(expectedArea)
                        + ", got " + Arrays.toString(rules.judgeArea()));

        // PG boundaries (early and late)
        check(rules.judge(pg) == 0 && rules.judge(-pg) == 0, tag + ": ±" + pg + " is PG");
        if (gr > pg) {
            check(rules.judge(pg + 1) == 1 && rules.judge(-(pg + 1)) == 1, tag + ": ±" + (pg + 1) + " is GR");
            check(rules.judge(gr) == 1 && rules.judge(-gr) == 1, tag + ": ±" + gr + " is GR");
        }
        if (gd > gr) {
            check(rules.judge(gr + 1) == 2 && rules.judge(-(gr + 1)) == 2, tag + ": ±" + (gr + 1) + " is GD");
            check(rules.judge(gd) == 2 && rules.judge(-gd) == 2, tag + ": ±" + gd + " is GD");
        }
        check(rules.judge(gd + 1) == 3 && rules.judge(-(gd + 1)) == 3, tag + ": ±" + (gd + 1) + " is BAD");
        check(rules.judge(200) == 3 && rules.judge(-200) == 3, tag + ": ±200 is BAD");
        check(rules.judge(201) == 5, tag + ": +201 early is empty POOR");
        check(rules.judge(999) == 5 && rules.judge(1_000) == -1, tag + ": empty POOR cutoff at 1000ms");

        // LN head late/miss/early-release and mine press windows track the active table's GD / GR.
        long noteUs = 2_000_000L;
        check(!rules.isLate(2_000L + gd, noteUs, true), tag + ": LN head at +" + gd + "ms not late");
        check(rules.isLate(2_000L + gd + 1, noteUs, true), tag + ": LN head at +" + (gd + 1) + "ms is late");
        check(rules.missAtMs(noteUs, true) == 2_000L + gd + 1, tag + ": LN head missAtMs");
        check(rules.missAtMs(noteUs, false) == 2_201L, tag + ": normal note missAtMs stays 2201");
        check(!rules.isEarlyLongNoteRelease(noteUs, 2_000L - gd), tag + ": LN release at -" + gd + "ms ok");
        check(rules.isEarlyLongNoteRelease(noteUs, 2_000L - gd - 1), tag + ": LN release at -" + (gd + 1) + "ms early");
        check(rules.isMinePress(2_000L - (gr - 1), noteUs), tag + ": mine press inside GR window");
        check(!rules.isMinePress(2_000L - gr, noteUs), tag + ": mine press at exact -GR boundary not triggered");
    }

    // =========================================================================
    // Section 2: Real LunaticRave2JudgeManager Boundary Hits/Misses (LOAD vs EVENT)
    // =========================================================================
    private static void testSection2JudgeManagerLoadVsEventBoundaries() throws Exception {
        // VH (#RANK 0) LOAD: PG=8, GR=24, GD=40
        assertManagerHit(0, false, 8, 0, "VH LOAD +8ms -> PG");
        assertManagerHit(0, false, -8, 0, "VH LOAD -8ms -> PG");
        assertManagerHit(0, false, 9, 1, "VH LOAD +9ms -> GR");
        assertManagerHit(0, false, -9, 1, "VH LOAD -9ms -> GR");
        assertManagerHit(0, false, 24, 1, "VH LOAD +24ms -> GR");
        assertManagerHit(0, false, 25, 2, "VH LOAD +25ms -> GD");
        assertManagerHit(0, false, 40, 2, "VH LOAD +40ms -> GD");
        assertManagerHit(0, false, -40, 2, "VH LOAD -40ms -> GD");
        assertManagerHit(0, false, 41, 3, "VH LOAD +41ms -> BAD");
        assertManagerHit(0, false, -41, 3, "VH LOAD -41ms -> BAD");

        // VH (#RANK 0) EVENT: PG=12, GR=24, GD=60
        assertManagerHit(0, true, 12, 0, "VH EVENT +12ms -> PG");
        assertManagerHit(0, true, -12, 0, "VH EVENT -12ms -> PG");
        assertManagerHit(0, true, 13, 1, "VH EVENT +13ms -> GR");
        assertManagerHit(0, true, -13, 1, "VH EVENT -13ms -> GR");
        assertManagerHit(0, true, 24, 1, "VH EVENT +24ms -> GR");
        assertManagerHit(0, true, 25, 2, "VH EVENT +25ms -> GD");
        assertManagerHit(0, true, 60, 2, "VH EVENT +60ms -> GD");
        assertManagerHit(0, true, -60, 2, "VH EVENT -60ms -> GD");
        assertManagerHit(0, true, 61, 3, "VH EVENT +61ms -> BAD");
        assertManagerHit(0, true, -61, 3, "VH EVENT -61ms -> BAD");

        // HARD (#RANK 1) LOAD: PG=15, GR=30, GD=60
        assertManagerHit(1, false, 15, 0, "HARD LOAD +15ms -> PG");
        assertManagerHit(1, false, 16, 1, "HARD LOAD +16ms -> GR");
        assertManagerHit(1, false, 30, 1, "HARD LOAD +30ms -> GR");
        assertManagerHit(1, false, 31, 2, "HARD LOAD +31ms -> GD");
        assertManagerHit(1, false, 60, 2, "HARD LOAD +60ms -> GD");
        assertManagerHit(1, false, -60, 2, "HARD LOAD -60ms -> GD");
        assertManagerHit(1, false, 61, 3, "HARD LOAD +61ms -> BAD");
        assertManagerHit(1, false, -61, 3, "HARD LOAD -61ms -> BAD");

        // HARD (#RANK 1) EVENT: PG=15, GR=30, GD=80
        assertManagerHit(1, true, 15, 0, "HARD EVENT +15ms -> PG");
        assertManagerHit(1, true, 16, 1, "HARD EVENT +16ms -> GR");
        assertManagerHit(1, true, 30, 1, "HARD EVENT +30ms -> GR");
        assertManagerHit(1, true, 31, 2, "HARD EVENT +31ms -> GD");
        assertManagerHit(1, true, 80, 2, "HARD EVENT +80ms -> GD");
        assertManagerHit(1, true, -80, 2, "HARD EVENT -80ms -> GD");
        assertManagerHit(1, true, 81, 3, "HARD EVENT +81ms -> BAD");
        assertManagerHit(1, true, -81, 3, "HARD EVENT -81ms -> BAD");
    }

    private static void assertManagerHit(int rank, boolean eventStage, int offsetMs, int expectedJudge, String label)
            throws Exception {
        long noteTimeUs = 2_000_000L;
        BMSModel model = singleNoteModel(noteTimeUs);
        var params = new BMSPlayerRule.ChartParameters(rank, 300.0, LunaticRave2NoteTimes.NONE, true);

        var f = new JudgeFixture(model, params, eventStage);
        int[] expectedArea = LunaticRave2Rules.forJudgeTable(
                params, model.getTotalNotes(),
                eventStage ? LunaticRave2Rules.JudgeTable.EVENT : LunaticRave2Rules.JudgeTable.LOAD,
                0).judgeArea();
        check(Arrays.equals(f.judge.getTimingJudgeArea(), expectedArea),
                label + ": getTimingJudgeArea mismatch: " + Arrays.toString(f.judge.getTimingJudgeArea()));

        long pressUs = noteTimeUs + offsetMs * 1_000L;
        f.input.setKeyState(0, true, pressUs);
        f.judge.update(pressUs + 50_000L);
        check(f.judge.getPastNotes() == 1, label + ": expected 1 past note, got " + f.judge.getPastNotes());
        check(f.judge.getJudgeCount(expectedJudge) == 1,
                label + ": expected judge=" + expectedJudge + ", counts=["
                        + f.judge.getJudgeCount(0) + "," + f.judge.getJudgeCount(1) + ","
                        + f.judge.getJudgeCount(2) + "," + f.judge.getJudgeCount(3) + ","
                        + f.judge.getJudgeCount(4) + "," + f.judge.getJudgeCount(5) + "]");
    }

    // =========================================================================
    // Section 3: NONSTOP Multi-Stage Inheritance & Non-NONSTOP / Retry Isolation
    // =========================================================================
    private static void testSection3NonstopInheritanceAndIsolation() throws Exception {
        Path tempDir = Files.createTempDirectory("phase7g7-bms-");
        try {
            BMSModel vhExplicit = decodeBms(tempDir.resolve("vh.bms"), buildBms("VH", "0"));
            BMSModel hardExplicit = decodeBms(tempDir.resolve("hard.bms"), buildBms("HARD", "1"));
            BMSModel omitted = decodeBms(tempDir.resolve("omitted.bms"), buildBms("OMITTED", null));
            BMSModel rank4Explicit = decodeBms(tempDir.resolve("rank4.bms"), buildBms("RANK4", "4"));

            var pVh = BMSPlayerRule.ChartParameters.fromBms(vhExplicit);
            var pHard = BMSPlayerRule.ChartParameters.fromBms(hardExplicit);
            var pOmitted = BMSPlayerRule.ChartParameters.fromBms(omitted);
            var pRank4 = BMSPlayerRule.ChartParameters.fromBms(rank4Explicit);

            check(pVh.rankDeclared() && pVh.rank() == 0, "Explicit #RANK 0 sets rankDeclared=true, rank=0");
            check(pHard.rankDeclared() && pHard.rank() == 1, "Explicit #RANK 1 sets rankDeclared=true, rank=1");
            check(!pOmitted.rankDeclared() && pOmitted.rank() == 2, "Omitted #RANK sets rankDeclared=false, rank=2");
            check(pRank4.rankDeclared() && pRank4.rank() == 4, "Explicit #RANK 4 preserves rankDeclared=true, rank=4");

            // 5-stage NONSTOP sequence:
            //   Stage 0: explicit VH     -> LOAD  {8, 24, 40}
            //   Stage 1: omitted #RANK   -> inherits LOAD {8, 24, 40}
            //   Stage 2: explicit VH     -> EVENT {12, 24, 60}
            //   Stage 3: omitted #RANK   -> inherits EVENT {12, 24, 60}
            //   Stage 4: explicit HARD   -> EVENT {15, 30, 80}
            PlayerResource res = allocateResource();
            BMSModel[] nonstopStages = {vhExplicit, omitted, vhExplicit, omitted, hardExplicit};
            res.setCourseBMSModels(nonstopStages);
            res.setLr2NonstopCourse(true);
            check(!res.hasLr2LastStageJudge(), "setCourseBMSModels resets prior stage judge state");

            var s0 = resolveStage(res, vhExplicit, pVh, 0);
            check(s0.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && s0.effectiveRank() == 0,
                    "NONSTOP stage 0 explicit VH -> LOAD rank 0");
            assertWindows(s0, new int[]{8, 24, 40}, "NONSTOP stage 0");

            var s1 = resolveStage(res, omitted, pOmitted, 1);
            check(s1.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && s1.effectiveRank() == 0,
                    "NONSTOP stage 1 omitted #RANK inherits LOAD rank 0");
            assertWindows(s1, new int[]{8, 24, 40}, "NONSTOP stage 1");

            var s2 = resolveStage(res, vhExplicit, pVh, 2);
            check(s2.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT && s2.effectiveRank() == 0,
                    "NONSTOP stage 2 explicit VH switches to EVENT rank 0");
            assertWindows(s2, new int[]{12, 24, 60}, "NONSTOP stage 2");

            var s3 = resolveStage(res, omitted, pOmitted, 3);
            check(s3.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT && s3.effectiveRank() == 0,
                    "NONSTOP stage 3 omitted #RANK inherits EVENT rank 0");
            assertWindows(s3, new int[]{12, 24, 60}, "NONSTOP stage 3");

            var s4 = resolveStage(res, hardExplicit, pHard, 4);
            check(s4.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT && s4.effectiveRank() == 1,
                    "NONSTOP stage 4 explicit HARD uses EVENT rank 1");
            assertWindows(s4, new int[]{15, 30, 80}, "NONSTOP stage 4");
            check(res.hasLr2LastStageJudge() && res.isLr2LastStageEventTable() && res.getLr2LastStageRank() == 1,
                    "NONSTOP stage 4 recorded EVENT rank 1 on resource");

            // Stage 5 explicit LR2-invalid #RANK 4 (beatoraja VERY EASY) -> EVENT normalized to NORMAL (2)
            var s5 = resolveStage(res, rank4Explicit, pRank4, 5);
            check(s5.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT && s5.effectiveRank() == 2,
                    "NONSTOP stage 5 explicit #RANK 4 normalizes to EVENT rank 2");

            // Retry back to Stage 0 on same resource -> MUST return to LOAD with zero EVENT bleed!
            var retryS0 = resolveStage(res, vhExplicit, pVh, 0);
            check(retryS0.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && retryS0.effectiveRank() == 0,
                    "Retry at stage 0 returns to LOAD rank 0");
            check(res.hasLr2LastStageJudge() && !res.isLr2LastStageEventTable() && res.getLr2LastStageRank() == 0,
                    "Retry at stage 0 overwrites resource state with LOAD rank 0");

            // Explicit reset hooks: clear(), setCourseData(null), setCourseBMSModels(...)
            res.recordLr2StageJudge(true, 1);
            res.clear();
            check(!res.hasLr2LastStageJudge() && !res.isLr2NonstopCourse(),
                    "resource.clear() clears both NONSTOP flag and last stage judge");

            res.setCourseBMSModels(nonstopStages);
            res.setLr2NonstopCourse(true);
            res.recordLr2StageJudge(true, 0);
            res.setCourseData(null);
            check(!res.hasLr2LastStageJudge() && !res.isLr2NonstopCourse(),
                    "setCourseData(null) clears both NONSTOP flag and last stage judge");

            // Stage 1 omitted #RANK with no prior stage recorded safely falls back to LOAD NORMAL.
            res.setCourseBMSModels(nonstopStages);
            res.setLr2NonstopCourse(true);
            var orphanS1 = resolveStage(res, omitted, pOmitted, 1);
            check(orphanS1.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && orphanS1.effectiveRank() == 2,
                    "NONSTOP stage 1 omitted with no prior stage falls back to LOAD NORMAL");

            // Single-song play after NONSTOP resets stage judge state and always uses LOAD.
            res.recordLr2StageJudge(true, 0);
            res.setCourseBMSModels(null);
            var single = resolveStage(res, vhExplicit, pVh, 0);
            check(single.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && single.effectiveRank() == 0
                            && !res.hasLr2LastStageJudge(),
                    "Single-song play uses LOAD and resets stage judge cache");

            // Non-NONSTOP course (e.g. regular Grade/Class/EX-Class course from 7G.5):
            // NEVER inherits #RANK and NEVER switches to EVENT!
            res.setCourseBMSModels(new BMSModel[]{vhExplicit, omitted, vhExplicit});
            res.setLr2NonstopCourse(false);

            var g0 = resolveStage(res, vhExplicit, pVh, 0);
            check(g0.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && g0.effectiveRank() == 0
                            && !res.hasLr2LastStageJudge(),
                    "Non-NONSTOP stage 0 explicit VH -> LOAD rank 0, no cache recorded");

            var g1 = resolveStage(res, omitted, pOmitted, 1);
            check(g1.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && g1.effectiveRank() == 2
                            && !res.hasLr2LastStageJudge(),
                    "Non-NONSTOP stage 1 omitted #RANK -> LOAD NORMAL (does NOT inherit VH)");

            var g2 = resolveStage(res, vhExplicit, pVh, 2);
            check(g2.judgeTable() == LunaticRave2Rules.JudgeTable.LOAD && g2.effectiveRank() == 0
                            && !res.hasLr2LastStageJudge(),
                    "Non-NONSTOP stage 2 explicit VH -> LOAD rank 0 (does NOT switch to EVENT)");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static LunaticRave2Rules resolveStage(PlayerResource res, BMSModel model,
            BMSPlayerRule.ChartParameters params, int courseIndex) throws Exception {
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "chartRuleParameters", params);
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "courseindex", courseIndex);
        return LunaticRave2JudgeManager.resolveRules(model, res);
    }

    // =========================================================================
    // Section 4: bmson RANK & TOTAL Extension Mapping + Fallback Preservation
    // =========================================================================
    private static void testSection4BmsonRankAndTotalExtensionMapping() throws Exception {
        // 4A) Exhaustive mapBmsonJudgeRank boundaries
        check(LunaticRave2Rules.mapBmsonJudgeRank(null) == 2, "bmson judge_rank null -> 2");
        int[][] rankCases = {
                {-100, 2}, {-1, 2},
                {0, 0}, {1, 1}, {2, 2}, {3, 3},
                {4, 2},
                {5, 0}, {58, 0},
                {59, 1}, {84, 1},
                {85, 2}, {100, 2}, {113, 2},
                {114, 3}, {150, 3}, {200, 3}
        };
        for (int[] c : rankCases) {
            int got = LunaticRave2Rules.mapBmsonJudgeRank(c[0]);
            check(got == c[1], "mapBmsonJudgeRank(" + c[0] + ") expected " + c[1] + ", got " + got);
        }

        // 4B) Exhaustive defaultTotal & mapBmsonTotal boundaries
        int[][] defaultTotalCases = {
                {0, 160}, {399, 223}, {400, 224}, {401, 224},
                {599, 287}, {600, 288}, {601, 288}
        };
        for (int[] c : defaultTotalCases) {
            int def = LunaticRave2Rules.defaultTotal(c[0]);
            check(def == c[1], "defaultTotal(" + c[0] + ") expected " + c[1] + ", got " + def);
            check(LunaticRave2Rules.mapBmsonTotal(100.0, c[0]) == c[1],
                    "mapBmsonTotal(100%, " + c[0] + ") expected " + c[1]);
        }
        check(LunaticRave2Rules.mapBmsonTotal(150.0, 401) == 336,
                "mapBmsonTotal(150%, 401) expected 336, got " + LunaticRave2Rules.mapBmsonTotal(150.0, 401));
        check(LunaticRave2Rules.mapBmsonTotal(150.0, 399) == 334,
                "mapBmsonTotal(150%, 399) expected 334, got " + LunaticRave2Rules.mapBmsonTotal(150.0, 399));
        check(LunaticRave2Rules.mapBmsonTotal(150.0, 601) == 432,
                "mapBmsonTotal(150%, 601) expected 432, got " + LunaticRave2Rules.mapBmsonTotal(150.0, 601));

        for (double invalidPct : new double[]{0.0, -10.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            int got = LunaticRave2Rules.mapBmsonTotal(invalidPct, 401);
            check(got == 224, "mapBmsonTotal(" + invalidPct + ", 401) expected 224, got " + got);
        }
        check(LunaticRave2Rules.mapBmsonTotal(0.01, 401) == 1,
                "mapBmsonTotal(0.01%, 401) clamps to 1 (never 0 / never reverts to default)");
        check(LunaticRave2Rules.mapBmsonTotal(0.01, 0) == 1,
                "mapBmsonTotal(0.01%, 0) clamps to 1");

        // 4C) Real BMSONDecoder end-to-end decode, immutability, & PrimaryScoringSelection fallback preservation
        Path tempDir = Files.createTempDirectory("phase7g7-bmson-");
        try {
            int[][] decoderRankCases = {
                    {0, 0}, {3, 3}, {4, 2}, {5, 0}, {58, 0}, {59, 1}, {84, 1}, {85, 2}, {113, 2}, {114, 3}
            };
            for (int[] c : decoderRankCases) {
                Path p = tempDir.resolve("rank_" + c[0] + ".bmson");
                BMSModel model = decodeBmson(p, buildBmson(Integer.valueOf(c[0]), Double.valueOf(100.0), 10));
                int origJudgeRank = model.getJudgerank();
                BMSModel.JudgeRankType origJudgeRankType = model.getJudgerankType();
                double origTotal = model.getTotal();
                BMSModel.TotalType origTotalType = model.getTotalType();
                BMSModel.JudgeType origJudgeType = model.getJudgeType();

                var params = BMSPlayerRule.ChartParameters.fromBmson(model);
                check(params.rankDeclared(), "bmson judge_rank=" + c[0] + " sets rankDeclared=true");
                check(params.rank() == c[1],
                        "fromBmson(judge_rank=" + c[0] + ") expected rank " + c[1] + ", got " + params.rank());

                // Native BMSModel fields MUST NOT be mutated!
                check(model.getJudgerank() == origJudgeRank
                                && model.getJudgerankType() == origJudgeRankType
                                && Double.compare(model.getTotal(), origTotal) == 0
                                && model.getTotalType() == origTotalType
                                && model.getJudgeType().equals(origJudgeType),
                        "fromBmson must NOT mutate native BMSModel fields (judge_rank=" + c[0] + ")");
            }

            // Omitted judge_rank + total=150 with 401 notes
            BMSModel model401 = decodeBmson(tempDir.resolve("total_150_401.bmson"),
                    buildBmson(null, Double.valueOf(150.0), 401));
            check(model401.getTotalNotes() == 401, "decoded 401-note bmson has 401 notes, got " + model401.getTotalNotes());
            var params401 = BMSPlayerRule.ChartParameters.fromBmson(model401);
            check(!params401.rankDeclared() && params401.rank() == 2,
                    "omitted bmson judge_rank sets rankDeclared=false and rank=2");
            check(params401.total() == 336.0,
                    "401-note bmson total=150% maps to 336, got " + params401.total());
            var rules401 = new LunaticRave2Rules(params401, model401.getTotalNotes());
            double expectedPg401 = 336.0 / 401.0;
            check(Math.abs(rules401.gaugeChanges(NORMAL, 401)[0] - expectedPg401) < 1e-9,
                    "401-note bmson LR2 NORMAL PG gain uses mapped total 336");

            // Tiny positive total=0.01% with 401 notes -> mappedTotal=1, never reverts to defaultTotal=224!
            BMSModel modelTiny = decodeBmson(tempDir.resolve("total_tiny_401.bmson"),
                    buildBmson(Integer.valueOf(58), Double.valueOf(0.01), 401));
            var paramsTiny = BMSPlayerRule.ChartParameters.fromBmson(modelTiny);
            check(paramsTiny.rankDeclared() && paramsTiny.rank() == 0, "bmson judge_rank=58 -> VH (0)");
            check(paramsTiny.total() == 1.0, "bmson total=0.01% maps to 1, got " + paramsTiny.total());
            var rulesTiny = new LunaticRave2Rules(paramsTiny, modelTiny.getTotalNotes());
            check(Math.abs(rulesTiny.gaugeChanges(NORMAL, 401)[0] - (1.0 / 401.0)) < 1e-9,
                    "bmson total=0.01% retains mapped total 1 in LunaticRave2Rules (never reverts to 224)");

            // Non-positive total (-50) -> BMSONDecoder leaves TotalType != BMSON, fromBmson falls back to defaultTotal(401)=224.
            BMSModel modelNegTotal = decodeBmson(tempDir.resolve("total_neg_401.bmson"),
                    buildBmson(Integer.valueOf(85), Double.valueOf(-50.0), 401));
            var paramsNeg = BMSPlayerRule.ChartParameters.fromBmson(modelNegTotal);
            check(paramsNeg.total() == 224.0,
                    "bmson total=-50 falls back to defaultTotal(401)=224, got " + paramsNeg.total());

            // PrimaryScoringSelection MUST STILL fall back .bmson to beatoraja (untouched contract)!
            PlayerConfig lr2Config = new PlayerConfig();
            lr2Config.setLr2Mode(true);
            lr2Config.setGauge(NORMAL);
            PrimaryScoringSelection preview = PrimaryScoringSelection.preview(lr2Config, model401);
            check(preview.requested() == SecondaryScoringRule.LR2
                            && preview.effective() == SecondaryScoringRule.BEATORAJA
                            && preview.isStandard(),
                    "PrimaryScoringSelection.preview must still fall back .bmson to beatoraja: " + preview);
        } finally {
            deleteRecursively(tempDir);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================
    private static BMSModel singleNoteModel(long noteTimeUs) {
        var model = new BMSModel();
        model.setMode(Mode.BEAT_7K);
        model.setJudgerank(100);
        model.setTotal(300);
        model.setBpm(120);
        model.setSHA256("0".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("synthetic_7g7.bms"), BMSModel.LNTYPE_LONGNOTE, new int[0]));
        var tl = new TimeLine(noteTimeUs / 2_000_000.0, noteTimeUs, Mode.BEAT_7K.key);
        tl.setNote(0, new NormalNote(1));
        model.setAllTimeLine(new TimeLine[]{tl});
        return model;
    }

    private static String buildBms(String title, String rankLine) {
        StringBuilder sb = new StringBuilder();
        sb.append("#PLAYER 1\n");
        sb.append("#TITLE ").append(title).append("\n");
        sb.append("#BPM 120\n");
        if (rankLine != null) {
            sb.append("#RANK ").append(rankLine).append("\n");
        }
        sb.append("#TOTAL 300\n");
        sb.append("#WAV01 a.wav\n");
        sb.append("#00111:01\n");
        sb.append("#00212:01\n");
        return sb.toString();
    }

    private static BMSModel decodeBms(Path path, String content) throws IOException {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        BMSModel model = new BMSDecoder(BMSModel.LNTYPE_LONGNOTE).decode(path);
        check(model != null, "Failed to decode synthetic BMS: " + path);
        return model;
    }

    private static String buildBmson(Integer judgeRank, Double total, int noteCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":\"1.0.0\",\"info\":{\"title\":\"TestBmson\",\"init_bpm\":120,\"resolution\":240,\"mode_hint\":\"beat-7k\"");
        if (judgeRank != null) {
            sb.append(",\"judge_rank\":").append(judgeRank);
        }
        if (total != null) {
            sb.append(",\"total\":").append(total);
        }
        sb.append("},\"sound_channels\":[{\"name\":\"a.wav\",\"notes\":[");
        for (int i = 0; i < noteCount; i++) {
            if (i > 0) sb.append(',');
            int x = (i % 7) + 1;
            int y = (i + 1) * 60;
            sb.append("{\"x\":").append(x).append(",\"y\":").append(y).append(",\"l\":0,\"c\":false}");
        }
        sb.append("]}]}");
        return sb.toString();
    }

    private static BMSModel decodeBmson(Path path, String json) throws IOException {
        Files.writeString(path, json, StandardCharsets.UTF_8);
        BMSModel model = new BMSONDecoder(BMSModel.LNTYPE_LONGNOTE).decode(path);
        check(model != null, "Failed to decode synthetic BMSON: " + path);
        return model;
    }

    private static PlayerResource allocateResource() throws Exception {
        PlayerResource res = KeyboardQueueTestSupport.allocate(PlayerResource.class);
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "config", new Config());
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "pconfig", new PlayerConfig());
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "orgmode", Mode.BEAT_7K);
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "courseReplay", new Array<>());
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "coursegauge", new Array<>());
        KeyboardQueueTestSupport.set(res, PlayerResource.class, "lr2LastStageRank", -1);
        return res;
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static final class JudgeFixture {
        final BMSPlayerInputProcessor input;
        final AbstractJudgeManager judge;

        JudgeFixture(BMSModel model, BMSPlayerRule.ChartParameters chart, boolean nonstopEventStage) throws Exception {
            var config = new Config();
            config.setAudioConfig(new AudioConfig());
            var playerConfig = new PlayerConfig();
            playerConfig.setGauge(NORMAL);
            playerConfig.setNotesDisplayTimingAutoAdjust(false);
            var mode = model.getMode();
            var lanes = new LaneProperty(mode);
            input = KeyboardQueueTestSupport.input(playerConfig.getPlayConfig(mode).getKeyboardConfig());
            int[] keys = IntStream.range(0, lanes.getKeyLaneAssign().length).toArray();
            input.beginKeyboardJudge(keys, true);

            var audio = (AudioDriver) Proxy.newProxyInstance(
                    AudioDriver.class.getClassLoader(),
                    new Class<?>[]{AudioDriver.class},
                    (proxy, method, values) -> {
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == float.class) return 1f;
                        return null;
                    });
            var controller = KeyboardQueueTestSupport.allocate(MainController.class);
            KeyboardQueueTestSupport.set(controller, MainController.class, "input", input);
            KeyboardQueueTestSupport.set(controller, MainController.class, "audio", audio);
            KeyboardQueueTestSupport.set(controller, MainController.class, "config", config);
            KeyboardQueueTestSupport.set(controller, MainController.class, "player", playerConfig);

            var resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "config", config);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "pconfig", playerConfig);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "orgmode", mode);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "chartRuleParameters", chart);
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "lr2LastStageRank", -1);
            if (nonstopEventStage) {
                resource.setCourseBMSModels(new BMSModel[]{model, model});
                resource.setLr2NonstopCourse(true);
                KeyboardQueueTestSupport.set(resource, PlayerResource.class, "courseindex", 1);
            }

            var player = KeyboardQueueTestSupport.allocate(TestPlayer.class);
            KeyboardQueueTestSupport.set(player, MainState.class, "main", controller);
            KeyboardQueueTestSupport.set(player, MainState.class, "timer", new TimerManager());
            KeyboardQueueTestSupport.set(player, MainState.class, "resource", resource);
            KeyboardQueueTestSupport.set(player, MainState.class, "skin", KeyboardQueueTestSupport.allocate(PlaySkin.class));
            player.lanes = lanes;
            player.gauge = AbstractGrooveGauge.create(model, NORMAL, resource, LunaticRave2);
            player.input = KeyboardQueueTestSupport.allocate(TestKeyInput.class);
            judge = player.judge = AbstractJudgeManager.create(player, LunaticRave2);
            judge.init(model, resource);
        }
    }

    private static final class TestPlayer extends BMSPlayer {
        LaneProperty lanes;
        AbstractGrooveGauge gauge;
        TestKeyInput input;
        AbstractJudgeManager judge;

        private TestPlayer() { super(null, null); }
        @Override public void update(int judge, long time) { gauge.updateJudgment(judge, this.judge.lastJudgmentDelta()); }
        @Override public LaneProperty getLaneProperty() { return lanes; }
        @Override public AbstractGrooveGauge getGauge() { return gauge; }
        @Override public KeyInputProccessor getKeyinput() { return input; }
        @Override public AbstractJudgeManager getJudgeManager() { return judge; }
        @Override public boolean isPlayerReady(int player) { return player == 0 && judge != null && gauge != null; }
    }

    private static final class TestKeyInput extends KeyInputProccessor {
        private TestKeyInput() { super(null, null); }
        @Override public void inputKeyOn(int lane) {}
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
