package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.ChartInformation;
import bms.model.LongNote;
import bms.model.MineNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;

import static bms.player.beatoraja.play.AbstractGrooveGauge.HARD;
import static bms.player.beatoraja.play.BMSPlayerRule.Beatoraja_7;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.3 (T793, Option A) headless parity tests for LR2 Target Score & Ghost Pace:
 * 1) Static LR2 rate targets vs standard beatoraja control + non-LR2/course/RANK_NEXT/native-score exclusions;
 * 2) Explicit fromTargetEx, fromCounts, 9-note EX=16 three-way disambiguation, & invalid-input guards;
 * 3) Recorded ghosts, unbounded LR2 target tape, real SP/DP LR2 judge ticks, & BATTLE live rival override.
 */
public final class Phase7G3Lr2ScorePaceTest {

    public static void main(String[] args) throws Exception {
        testSection1StaticLr2RateTargetsVsStandardControl();
        testSection2ExplicitTargetExCountsAndDisambiguation();
        testSection3GhostsUnboundedTapeRealJudgeAndBattleLiveOverride();
        System.out.println("Phase7G3Lr2ScorePaceTest passed (3/3 sections)");
    }

    // =========================================================================
    // Section 1: Static LR2 Rate Targets vs Standard Control
    // =========================================================================

    private static void testSection1StaticLr2RateTargetsVsStandardControl() throws Exception {
        // 1a) Exact 72 short-chart final EX vectors: N=1..12 x {88, 77, 66, 90, 50, 100}.
        int[] shortRates = {88, 77, 66, 90, 50, 100};
        int[][] expectedShortFinalEx = {
                // rate 88 (7/9): N=1..12
                {1, 3, 5, 7, 8, 10, 12, 14, 16, 17, 19, 21},
                // rate 77 (5/9): N=1..12
                {1, 3, 4, 6, 7, 9, 10, 12, 14, 15, 17, 18},
                // rate 66 (3/9): N=1..12
                {1, 2, 4, 5, 6, 8, 9, 10, 12, 13, 14, 16},
                // rate 90 (80/100): N=1..12
                {1, 3, 5, 7, 9, 10, 12, 14, 16, 18, 19, 21},
                // rate 50 (0/100): N=1..12
                {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12},
                // rate 100 (100/100): N=1..12
                {2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24}
        };
        int shortChecked = 0;
        for (int r = 0; r < shortRates.length; r++) {
            for (int n = 1; n <= 12; n++) {
                LunaticRave2ScorePace pace = LunaticRave2ScorePace.fromStaticRate(n, shortRates[r]);
                check(pace != null && pace.source() == LunaticRave2ScorePace.Source.STATIC_RATE,
                        "short pace non-null for N=" + n + " rate=" + shortRates[r]);
                checkEq(expectedShortFinalEx[r][n - 1], pace.finalEx(),
                        "short-chart finalEx N=" + n + " rate=" + shortRates[r]);
                checkEq(n, pace.notes(), "pace.notes() == " + n);
                checkEq(pace.finalEx(), pace.gr() + 2 * pace.pg(), "finalEx == gr + 2*pg");
                shortChecked++;
            }
        }
        checkEq(72, shortChecked, "checked all 72 short-chart vectors");

        // 1b) All 18 chart sizes x 9 static IDs under LunaticRave2 AND Beatoraja_7 control.
        int[] chartSizes = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 18, 37, 399, 800, 1166, 4096};
        String[] staticIds = {"RATE_AAA", "RATE_AA", "RATE_A", "RATE_90", "RATE_50", "MAX", "RATE_88.0", "RATE_77", "RATE_66"};
        int[] expectedMappedRate = {88, 77, 66, 90, 50, 100, 88, 77, 66};
        float[] legacyPercent = {
                100.0f * 24.0f / 27.0f,
                100.0f * 21.0f / 27.0f,
                100.0f * 18.0f / 27.0f,
                90.0f,
                50.0f,
                100.0f,
                88.0f,
                77.0f,
                66.0f
        };

        var main = allocateMainForTarget(null, null);
        int lr2Cases = 0;
        int stdCases = 0;
        for (int i = 0; i < staticIds.length; i++) {
            String id = staticIds[i];
            Integer resolved = LunaticRave2ScorePace.resolveStaticRate(id);
            check(resolved != null && resolved == expectedMappedRate[i],
                    "resolveStaticRate(" + id + ") expected " + expectedMappedRate[i] + ", got " + resolved);

            for (int n : chartSizes) {
                // --- LunaticRave2 ---
                TargetProperty lr2TargetProp = TargetProperty.getTargetProperty(id);
                ScoreData lr2Scoring = makeScoringScore(n, LunaticRave2, -1);
                ScoreData lr2Target = lr2TargetProp.getTarget(main, lr2Scoring);
                LunaticRave2ScorePace pace = lr2TargetProp.getTargetPace();
                check(pace != null, "LR2 targetPace present for id=" + id + " n=" + n);

                LunaticRave2ScorePace ref = LunaticRave2ScorePace.fromStaticRate(n, expectedMappedRate[i]);
                checkEq(ref.finalEx(), lr2Target.getExscore(), "LR2 target finalEx id=" + id + " n=" + n);
                checkEq(ref.pg(), lr2Target.getEpg(), "LR2 target epg id=" + id + " n=" + n);
                checkEq(ref.gr(), lr2Target.getEgr(), "LR2 target egr id=" + id + " n=" + n);
                if (n == 5 && "RATE_AAA".equals(id)) checkEq(8, lr2Target.getExscore(), "5-note AAA == 8");
                if (n == 37 && "RATE_AAA".equals(id)) checkEq(65, lr2Target.getExscore(), "37-note AAA == 65");
                if (n == 1 && "MAX".equals(id)) checkEq(2, lr2Target.getExscore(), "1-note MAX == 2");

                ScoreDataProperty lr2Prop = new ScoreDataProperty();
                lr2Prop.setTargetScore(0, null, lr2Target.getExscore(), null, n);
                lr2Prop.setTargetPace(pace);
                checkEq(ref.finalEx(), lr2Prop.getRivalScore(), "ScoreDataProperty rivalScore id=" + id + " n=" + n);
                for (int t : sampleTicks(n)) {
                    lr2Prop.update(lr2Scoring, t);
                    int exp = expectedStaticCurve(n, ref.pg(), ref.gr(), t);
                    checkEq(exp, lr2Prop.getNowRivalScore(), "LR2 curve id=" + id + " n=" + n + " t=" + t);
                    if (t <= 1) {
                        checkEq(0, lr2Prop.getNowRivalScore(), "LR2 tick " + t + " is always 0 (id=" + id + " n=" + n + ")");
                    }
                }
                if (n == 1 && "MAX".equals(id)) {
                    lr2Prop.update(lr2Scoring, 1);
                    checkEq(0, lr2Prop.getNowRivalScore(), "1-note MAX tick 1 == 0");
                    checkEq(2, lr2Prop.getRivalScore(), "1-note MAX final rivalScore == 2");
                }
                lr2Cases++;

                // --- Standard Beatoraja_7 control ---
                TargetProperty stdTargetProp = TargetProperty.getTargetProperty(id);
                ScoreData stdScoring = makeScoringScore(n, Beatoraja_7, -1);
                ScoreData stdTarget = stdTargetProp.getTarget(main, stdScoring);
                check(stdTargetProp.getTargetPace() == null, "Beatoraja_7 targetPace MUST be null for id=" + id + " n=" + n);
                int expLegacyFinal = (int) Math.ceil((2 * n) * legacyPercent[i] / 100f);
                checkEq(expLegacyFinal, stdTarget.getExscore(), "Beatoraja_7 legacy ceil id=" + id + " n=" + n);

                ScoreDataProperty stdProp = new ScoreDataProperty();
                stdProp.setTargetScore(0, null, stdTarget.getExscore(), null, n);
                for (int t : sampleTicks(n)) {
                    stdProp.update(stdScoring, t);
                    int expLinear = (int) (expLegacyFinal * (2.0 * t) / (2.0 * n));
                    checkEq(expLinear, stdProp.getNowRivalScore(), "Beatoraja_7 linear curve id=" + id + " n=" + n + " t=" + t);
                }
                stdCases++;
            }
        }
        checkEq(162, lr2Cases, "checked all 162 LR2 size x ID cases");
        checkEq(162, stdCases, "checked all 162 Beatoraja_7 control size x ID cases");

        // 1c) Non-LR2 static IDs, courses, RANK_NEXT, and nativeScore >= 0 keep targetPace == null & legacy behavior.
        String[] nonLr2StaticIds = {"RATE_A-", "RATE_AAA+", "RATE_MAX-", "RATE_45", "RATE_85.5"};
        for (String id : nonLr2StaticIds) {
            check(LunaticRave2ScorePace.resolveStaticRate(id) == null, "non-LR2 static ID resolves null: " + id);
            TargetProperty prop = TargetProperty.getTargetProperty(id);
            ScoreData target = prop.getTarget(main, makeScoringScore(37, LunaticRave2, -1));
            check(prop.getTargetPace() == null, "non-LR2 static ID keeps targetPace == null: " + id);
            check(target != null && target.getNotes() == 37, "non-LR2 static ID still returns legacy target: " + id);
        }
        check(LunaticRave2ScorePace.resolveStaticRate(null) == null, "resolveStaticRate(null) == null");
        check(LunaticRave2ScorePace.resolveStaticRate("UNKNOWN") == null, "resolveStaticRate(UNKNOWN) == null");

        // Native-score (non-EX) rule keeps targetPace == null and uses legacy ceil.
        {
            TargetProperty prop = TargetProperty.getTargetProperty("RATE_AAA");
            ScoreData nativeScoring = makeScoringScore(100, LunaticRave2, 0);
            nativeScoring.setNativeMaxScore(1_000_000);
            ScoreData target = prop.getTarget(main, nativeScoring);
            check(prop.getTargetPace() == null, "nativeScore >= 0 keeps targetPace == null");
            int exp = (int) Math.ceil(1_000_000 * (100.0f * 24.0f / 27.0f) / 100f);
            checkEq(exp, target.getNativeScore(), "nativeScore >= 0 keeps legacy ceil target");
        }

        // Course target (getCourseTarget) keeps targetPace == null and legacy ceil.
        {
            BMSModel courseSong = makeNotesModel(Mode.BEAT_7K, 5);
            MainController courseMain = allocateMainForTarget(new BMSModel[]{courseSong}, null);
            TargetProperty prop = TargetProperty.getTargetProperty("RATE_AAA");
            ScoreData courseTarget = prop.getCourseTarget(courseMain, null);
            check(prop.getTargetPace() == null, "getCourseTarget leaves targetPace == null");
            checkEq((int) Math.ceil(10 * (100.0f * 24.0f / 27.0f) / 100f), courseTarget.getExscore(),
                    "getCourseTarget keeps legacy ceil (9, not LR2 8)");
        }

        // RANK_NEXT keeps targetPace == null and legacy behavior.
        Path tempDir = Files.createTempDirectory("phase7g3-rank-next");
        PlayDataAccessor pda = null;
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(tempDir.toString());
            cfg.setPlayername("p1");
            Files.createDirectory(tempDir.resolve("p1"));
            pda = new PlayDataAccessor(cfg);
            BMSModel song = makeNotesModel(Mode.BEAT_7K, 37);
            MainController rankMain = allocateMainForTarget(null, song);
            KeyboardQueueTestSupport.set(rankMain, MainController.class, "playdata", pda);
            TargetProperty nextProp = TargetProperty.getTargetProperty("RANK_NEXT");
            ScoreData nextTarget = nextProp.getTarget(rankMain, makeScoringScore(37, LunaticRave2, -1));
            check(nextProp.getTargetPace() == null, "RANK_NEXT keeps targetPace == null");
            checkEq((int) Math.ceil(74 * 15 / 27f), nextTarget.getExscore(), "RANK_NEXT keeps legacy ceil");
        } finally {
            if (pda != null) pda.close();
            TestFiles.deleteTree(tempDir);
        }
    }

    // =========================================================================
    // Section 2: Explicit fromTargetEx, fromCounts, and Same-EX Disambiguation
    // =========================================================================

    private static void testSection2ExplicitTargetExCountsAndDisambiguation() {
        // 2a) All 8 fromTargetEx vectors (including IEEE-754 quirks 5/4->6, 5/8->9, 7/6->7) + full tick curves.
        int[][] targetExVectors = {
                // {notes, targetEx, expectedPg, expectedGr, expectedFinalEx}
                {5, 4, 1, 4, 6},
                {5, 8, 4, 1, 9},
                {7, 6, 0, 7, 7},
                {10, 0, -10, 20, 0},
                {10, 10, 0, 10, 10},
                {10, 15, 5, 5, 15},
                {10, 20, 10, 0, 20},
                {9, 16, 7, 2, 16}
        };
        for (int[] v : targetExVectors) {
            int n = v[0], targetEx = v[1], expPg = v[2], expGr = v[3], expFinal = v[4];
            LunaticRave2ScorePace pace = LunaticRave2ScorePace.fromTargetEx(n, targetEx);
            check(pace != null && pace.source() == LunaticRave2ScorePace.Source.TARGET_EX,
                    "fromTargetEx(" + n + "," + targetEx + ") non-null");
            checkEq(expPg, pace.pg(), "fromTargetEx(" + n + "," + targetEx + ").pg");
            checkEq(expGr, pace.gr(), "fromTargetEx(" + n + "," + targetEx + ").gr");
            checkEq(expFinal, pace.finalEx(), "fromTargetEx(" + n + "," + targetEx + ").finalEx");

            ScoreData scoring = makeScoringScore(n, LunaticRave2, -1);
            ScoreDataProperty prop = new ScoreDataProperty();
            prop.setTargetScore(0, null, 0, null, n);
            prop.setTargetPace(pace);
            checkEq(expFinal, prop.getRivalScore(), "ScoreDataProperty rivalScore for fromTargetEx(" + n + "," + targetEx + ")");
            for (int t = 0; t <= n; t++) {
                prop.update(scoring, t);
                int expTick = expectedStaticCurve(n, expPg, expGr, t);
                checkEq(expTick, pace.scoreAt(t), "fromTargetEx(" + n + "," + targetEx + ") scoreAt(" + t + ")");
                checkEq(expTick, prop.getNowRivalScore(),
                        "ScoreDataProperty fromTargetEx(" + n + "," + targetEx + ") tick " + t);
            }
        }

        // 2b) All 3 fromCounts vectors: (10,4,3->11), (10,0,0->0), (10,10,0->20).
        int[][] countsVectors = {
                {10, 4, 3, 11},
                {10, 0, 0, 0},
                {10, 10, 0, 20}
        };
        for (int[] v : countsVectors) {
            int n = v[0], pg = v[1], gr = v[2], expFinal = v[3];
            LunaticRave2ScorePace pace = LunaticRave2ScorePace.fromCounts(n, pg, gr);
            check(pace != null && pace.source() == LunaticRave2ScorePace.Source.COUNTS,
                    "fromCounts(" + n + "," + pg + "," + gr + ") non-null");
            checkEq(expFinal, pace.finalEx(), "fromCounts finalEx");
            ScoreData scoring = makeScoringScore(n, LunaticRave2, -1);
            ScoreDataProperty prop = new ScoreDataProperty();
            prop.setTargetScore(0, null, 0, null, n);
            prop.setTargetPace(pace);
            checkEq(expFinal, prop.getRivalScore(), "fromCounts rivalScore");
            for (int t = 0; t <= n; t++) {
                prop.update(scoring, t);
                int expTick = expectedStaticCurve(n, pg, gr, t);
                checkEq(expTick, prop.getNowRivalScore(), "fromCounts tick " + t);
            }
        }

        // 2c) 9-note EX=16 three-way disambiguation at tick 5:
        //     fromStaticRate(9, 88) -> 7, fromCounts(9, 8, 0) -> 8, fromGhost([0,0,0,0,0,0,0,0,2]) -> 10, all ending at 16!
        {
            LunaticRave2ScorePace pStatic = LunaticRave2ScorePace.fromStaticRate(9, 88);
            LunaticRave2ScorePace pCounts = LunaticRave2ScorePace.fromCounts(9, 8, 0);
            LunaticRave2ScorePace pGhost = LunaticRave2ScorePace.fromGhost(new int[]{0, 0, 0, 0, 0, 0, 0, 0, 2});
            checkEq(16, pStatic.finalEx(), "9-note static EX=16");
            checkEq(16, pCounts.finalEx(), "9-note counts EX=16");
            checkEq(16, pGhost.finalEx(), "9-note ghost EX=16");
            checkEq(7, pStatic.scoreAt(5), "9-note static tick 5 == 7");
            checkEq(8, pCounts.scoreAt(5), "9-note counts tick 5 == 8");
            checkEq(10, pGhost.scoreAt(5), "9-note ghost tick 5 == 10");

            ScoreData scoring = makeScoringScore(9, LunaticRave2, -1);
            int[] expectedTick5 = {7, 8, 10};
            LunaticRave2ScorePace[] paces = {pStatic, pCounts, pGhost};
            for (int i = 0; i < paces.length; i++) {
                ScoreDataProperty prop = new ScoreDataProperty();
                prop.setTargetScore(0, null, 0, null, 9);
                prop.setTargetPace(paces[i]);
                prop.update(scoring, 5);
                checkEq(expectedTick5[i], prop.getNowRivalScore(), "ScoreDataProperty 3-way tick 5 case " + i);
                prop.update(scoring, 9);
                checkEq(16, prop.getNowRivalScore(), "ScoreDataProperty 3-way end == 16 case " + i);
            }
        }

        // 2d) Invalid inputs return null and leave existing ScoreDataProperty pace untouched.
        check(LunaticRave2ScorePace.fromStaticRate(0, 88) == null, "fromStaticRate(0, 88) == null");
        check(LunaticRave2ScorePace.fromStaticRate(-5, 88) == null, "fromStaticRate(-5, 88) == null");
        check(LunaticRave2ScorePace.fromStaticRate(10, 49) == null, "fromStaticRate(10, 49) == null");
        check(LunaticRave2ScorePace.fromStaticRate(10, 101) == null, "fromStaticRate(10, 101) == null");
        check(LunaticRave2ScorePace.fromTargetEx(0, 0) == null, "fromTargetEx(0, 0) == null");
        check(LunaticRave2ScorePace.fromTargetEx(10, -1) == null, "fromTargetEx(10, -1) == null");
        check(LunaticRave2ScorePace.fromTargetEx(10, 21) == null, "fromTargetEx(10, 2*n+1) == null");
        check(LunaticRave2ScorePace.fromCounts(0, 0, 0) == null, "fromCounts(0, 0, 0) == null");
        check(LunaticRave2ScorePace.fromCounts(10, -1, 0) == null, "fromCounts negative pg == null");
        check(LunaticRave2ScorePace.fromCounts(10, 0, -1) == null, "fromCounts negative gr == null");
        check(LunaticRave2ScorePace.fromCounts(10, 6, 5) == null, "fromCounts pg+gr>n == null");
        check(LunaticRave2ScorePace.fromGhost(null) == null, "fromGhost(null) == null");
        check(LunaticRave2ScorePace.fromGhost(new int[0]) == null, "fromGhost(empty) == null");

        ScoreDataProperty guarded = new ScoreDataProperty();
        ScoreData sc = makeScoringScore(9, LunaticRave2, -1);
        LunaticRave2ScorePace valid = LunaticRave2ScorePace.fromStaticRate(9, 88);
        guarded.setTargetScore(0, null, valid.finalEx(), null, 9);
        guarded.setTargetPace(valid);
        guarded.setTargetPace(null); // invalid/null must NOT overwrite existing pace!
        check(guarded.getTargetPace() == valid, "setTargetPace(null) leaves existing pace untouched");
        guarded.update(sc, 5);
        checkEq(7, guarded.getNowRivalScore(), "existing pace remains active after setTargetPace(null)");
    }

    // =========================================================================
    // Section 3: Ghosts, Unbounded LR2 Target Tape, Real LR2 Judge Ticks, & BATTLE Live Override
    // =========================================================================

    private static void testSection3GhostsUnboundedTapeRealJudgeAndBattleLiveOverride() throws Exception {
        // 3a) Real SP (7K) & DP (14K) LunaticRave2JudgeManager ticks:
        //     empty POOR and mines do NOT advance pastNotes/pace; LN head does NOT advance, tail advances once;
        //     repeated update(score, t) at same t is idempotent; Java 0=PG, 1=GR ghost encoding preserved.
        for (Mode mode : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
            int lane = mode == Mode.BEAT_14K ? 8 : 0;
            int key = mode == Mode.BEAT_14K ? 9 : 0;
            BMSModel model = new BMSModel();
            model.setMode(mode);
            model.setJudgerank(100);
            model.setTotal(300);
            model.setBpm(120);
            model.setSHA256("e".repeat(64));
            model.setChartInformation(new ChartInformation(Path.of("phase7g3-judge.bms"),
                    BMSModel.LNTYPE_LONGNOTE, new int[0]));

            TimeLine tl1 = line(mode, 2_000_000L);
            tl1.setNote(lane, new NormalNote(1));
            TimeLine tlMine = line(mode, 3_000_000L);
            tlMine.setNote(lane, new MineNote(99, 10.0));
            TimeLine tlLnHead = line(mode, 4_000_000L);
            TimeLine tlLnTail = line(mode, 5_000_000L);
            LongNote head = new LongNote(2);
            LongNote tail = new LongNote(2);
            head.setType(LongNote.TYPE_LONGNOTE);
            tail.setType(LongNote.TYPE_LONGNOTE);
            tlLnHead.setNote(lane, head);
            tlLnTail.setNote(lane, tail);
            head.setPair(tail);
            TimeLine tl3 = line(mode, 6_000_000L);
            tl3.setNote(lane, new NormalNote(3));
            model.setAllTimeLine(new TimeLine[]{tl1, tlMine, tlLnHead, tlLnTail, tl3});

            var fx = new JudgeFixture(model, mode);
            fx.gauge.setValue(HARD, 80f);
            // Ghost: [0=PG (+2), 1=GR (+1), 2=GD (+0)] -> cumulative [0, 2, 3, 3]
            int[] ghost = {0, 1, 2};
            LunaticRave2ScorePace ghostPace = LunaticRave2ScorePace.fromGhost(ghost);
            ScoreDataProperty prop = new ScoreDataProperty();
            prop.setTargetScore(0, null, ghostPace.finalEx(), null, 3);
            prop.setTargetPace(ghostPace);

            // Empty POOR at 1_500_000 (+500ms before note 1): pastNotes stays 0, pace stays 0!
            fx.input.setKeyState(key, true, 1_500_000L);
            fx.input.setKeyState(key, false, 1_550_000L);
            fx.judge.update(1_550_000L);
            checkEq(1, fx.judge.getJudgeCount(5, true), mode + ": empty POOR recorded");
            checkEq(0, fx.judge.getPastNotes(), mode + ": empty POOR does not advance pastNotes");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(0, prop.getNowRivalScore(), mode + ": empty POOR does not advance pace");

            // Hit note 1 -> pastNotes=1, pace=2; repeated update at same t=1 is idempotent!
            fx.input.setKeyState(key, true, 2_000_000L);
            fx.input.setKeyState(key, false, 2_050_000L);
            fx.judge.update(2_050_000L);
            checkEq(1, fx.judge.getPastNotes(), mode + ": note 1 advances pastNotes to 1");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(2, prop.getNowRivalScore(), mode + ": ghost[0]=0(PG) gives +2");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(2, prop.getNowRivalScore(), mode + ": repeated update at same pastNotes is idempotent");

            // Hit mine at 3_000_000 -> lms=1, pastNotes stays 1, pace stays 2!
            fx.input.setKeyState(key, true, 3_000_000L);
            fx.input.setKeyState(key, false, 3_050_000L);
            fx.judge.update(3_050_000L);
            checkEq(1, fx.judge.getJudgeCount(5, false), mode + ": mine hit recorded in lms");
            checkEq(1, fx.judge.getPastNotes(), mode + ": mine does not advance pastNotes");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(2, prop.getNowRivalScore(), mode + ": mine does not advance pace");

            // Press LN head at 4_000_000 -> holding, pastNotes stays 1, pace stays 2!
            fx.input.setKeyState(key, true, 4_000_000L);
            fx.judge.update(4_500_000L);
            check(fx.judge.getProcessingLongNote(lane) != null, mode + ": LN holding after head");
            checkEq(1, fx.judge.getPastNotes(), mode + ": LN head does not advance pastNotes");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(2, prop.getNowRivalScore(), mode + ": LN head does not advance pace");

            // LN tail settles at 5_000_000 -> pastNotes=2, pace=3!
            fx.judge.update(5_000_000L);
            check(fx.judge.getProcessingLongNote(lane) == null, mode + ": LN settled at tail");
            checkEq(2, fx.judge.getPastNotes(), mode + ": LN tail advances pastNotes once");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(3, prop.getNowRivalScore(), mode + ": ghost[1]=1(GR) advances pace to 3");
            fx.input.setKeyState(key, false, 5_100_000L);

            // Hit note 3 at 6_000_000 -> pastNotes=3, ghost[2]=2(GD) adds 0 -> pace stays 3!
            fx.input.setKeyState(key, true, 6_000_000L);
            fx.judge.update(6_050_000L);
            checkEq(3, fx.judge.getPastNotes(), mode + ": note 3 advances pastNotes to 3");
            prop.update(fx.judge.getScoreData(), fx.judge.getPastNotes());
            checkEq(3, prop.getNowRivalScore(), mode + ": ghost[2]=2(GD) adds 0");
        }

        // 3b) Unbounded LR2 target ghost tape (len=2, len=5, len=7 on n=5):
        //     LR2 uses prefix sum directly for all 3 lengths; Beatoraja_7 falls back to linear on mismatched lengths;
        //     bestGhost keeps strict length == totalnotes on BOTH rules!
        {
            int n = 5;
            int[][] tapes = {
                    {0, 1},                      // len=2 -> prefix [0, 2, 3, 3, 3, 3]
                    {0, 1, 0, 2, 1},             // len=5 -> prefix [0, 2, 3, 5, 5, 6]
                    {0, 0, 1, 2, 0, 0, 0}        // len=7 -> prefix [0, 2, 4, 5, 5, 7] (first 5 notes)
            };
            int[][] expectedPrefix = {
                    {0, 2, 3, 3, 3, 3},
                    {0, 2, 3, 5, 5, 6},
                    {0, 2, 4, 5, 5, 7}
            };
            int[] targetTotals = {3, 6, 11}; // rivalscore stored on ScoreDataProperty

            ScoreData lr2Score = makeScoringScore(n, LunaticRave2, -1);
            ScoreData stdScore = makeScoringScore(n, Beatoraja_7, -1);

            for (int c = 0; c < tapes.length; c++) {
                int[] tape = tapes[c];
                int targetTotal = targetTotals[c];
                boolean exactLen = tape.length == n;

                // LR2 rivalGhost: always uses prefix sum (unbounded). bestGhost: strict length == n!
                ScoreDataProperty lr2Prop = new ScoreDataProperty();
                lr2Prop.setTargetScore(targetTotal, tape, targetTotal, tape, n);
                for (int t = 0; t <= n; t++) {
                    lr2Prop.update(lr2Score, t);
                    checkEq(expectedPrefix[c][t], lr2Prop.getNowRivalScore(),
                            "LR2 unbounded rivalGhost len=" + tape.length + " t=" + t);
                    int expBest = exactLen
                            ? expectedPrefix[c][t]
                            : (int) (targetTotal * (2.0 * t) / (2.0 * n));
                    checkEq(expBest, lr2Prop.getNowBestScore(),
                            "LR2 bestGhost keeps strict length==n len=" + tape.length + " t=" + t);
                }

                // Beatoraja_7 rivalGhost & bestGhost: strict length == n (linear on mismatch).
                ScoreDataProperty stdProp = new ScoreDataProperty();
                stdProp.setTargetScore(targetTotal, tape, targetTotal, tape, n);
                for (int t = 0; t <= n; t++) {
                    stdProp.update(stdScore, t);
                    int expStd = exactLen
                            ? expectedPrefix[c][t]
                            : (int) (targetTotal * (2.0 * t) / (2.0 * n));
                    checkEq(expStd, stdProp.getNowRivalScore(),
                            "Beatoraja_7 rivalGhost strict len=" + tape.length + " t=" + t);
                    checkEq(expStd, stdProp.getNowBestScore(),
                            "Beatoraja_7 bestGhost strict len=" + tape.length + " t=" + t);
                }
            }
        }

        // 3c) BATTLE updateLiveRivalScore(v) overrides & clears lr2TargetPace, ignores subsequent setTargetPace/updateTargetScore,
        //     and clear() / setTargetScore(...) cleanly restores normal tracking.
        //     Also verify updateTargetScore(v) and setTargetScore(...) clear previous lr2TargetPace!
        {
            ScoreData sc = makeScoringScore(10, LunaticRave2, -1);
            LunaticRave2ScorePace pace = LunaticRave2ScorePace.fromStaticRate(10, 88);
            ScoreDataProperty prop = new ScoreDataProperty();
            prop.setTargetScore(0, null, pace.finalEx(), null, 10);
            prop.setTargetPace(pace);
            check(prop.getTargetPace() == pace, "initial lr2TargetPace set");

            // updateTargetScore clears lr2TargetPace and switches to linear.
            prop.updateTargetScore(14);
            check(prop.getTargetPace() == null && prop.getRivalScore() == 14,
                    "updateTargetScore clears lr2TargetPace");
            prop.update(sc, 5);
            checkEq(7, prop.getNowRivalScore(), "after updateTargetScore(14), linear at 5/10 == 7");

            // setTargetScore clears lr2TargetPace.
            prop.setTargetPace(pace);
            check(prop.getTargetPace() == pace, "lr2TargetPace re-attached");
            prop.setTargetScore(0, null, 12, null, 10);
            check(prop.getTargetPace() == null && prop.getRivalScore() == 12,
                    "setTargetScore clears lr2TargetPace");

            // BATTLE live rival override
            prop.setTargetPace(pace);
            prop.updateLiveRivalScore(7);
            check(prop.getTargetPace() == null && prop.getRivalScore() == 7 && prop.getNowRivalScore() == 7,
                    "updateLiveRivalScore(7) clears lr2TargetPace and pins rivalScore/nowRivalScore to 7");
            prop.setTargetPace(pace);
            check(prop.getTargetPace() == null && prop.getRivalScore() == 7,
                    "setTargetPace ignored while liveRival is active");
            prop.updateTargetScore(18);
            checkEq(7, prop.getRivalScore(), "updateTargetScore ignored while liveRival is active");
            prop.update(sc, 8);
            checkEq(7, prop.getNowRivalScore(), "update(score, t) preserves liveRival value 7");

            // setTargetScore exits liveRival mode cleanly
            prop.setTargetScore(0, null, pace.finalEx(), null, 10);
            prop.setTargetPace(pace);
            check(prop.getTargetPace() == pace, "setTargetScore exits liveRival and restores setTargetPace");
            prop.update(sc, 5);
            checkEq(pace.scoreAt(5), prop.getNowRivalScore(), "pace works normally after setTargetScore exits liveRival");

            // clear() also exits liveRival mode cleanly
            prop.updateLiveRivalScore(9);
            prop.clear();
            check(prop.getTargetPace() == null && prop.getRivalScore() == 0 && prop.getNowRivalScore() == 0,
                    "clear() resets liveRival and lr2TargetPace");
            prop.setTargetScore(0, null, pace.finalEx(), null, 10);
            prop.setTargetPace(pace);
            check(prop.getTargetPace() == pace, "setTargetPace works after clear()");
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static int expectedStaticCurve(int notes, int pg, int gr, int t) {
        if (t <= 1 || notes <= 0) return 0;
        long clamped = Math.min(t, notes);
        long value = ((long) gr * clamped / notes) + 2L * ((long) pg * clamped / notes);
        return (int) Math.max(0L, value);
    }

    private static int[] sampleTicks(int n) {
        if (n <= 18) {
            return IntStream.rangeClosed(0, n).toArray();
        }
        return new int[]{0, 1, 2, 3, n / 4, n / 2, (3 * n) / 4, n - 1, n};
    }

    private static ScoreData makeScoringScore(int notes, BMSPlayerRule rule, int nativeScore) {
        ScoreData score = new ScoreData(Mode.BEAT_7K);
        score.setNotes(notes);
        score.setRule(rule);
        score.setNativeScore(nativeScore);
        return score;
    }

    private static BMSModel makeNotesModel(Mode mode, int noteCount) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(300);
        model.setBpm(120);
        model.setSHA256("d".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g3-notes.bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        TimeLine[] tls = new TimeLine[noteCount];
        for (int i = 0; i < noteCount; i++) {
            tls[i] = line(mode, (i + 1) * 1_000_000L);
            tls[i].setNote(0, new NormalNote(1));
        }
        model.setAllTimeLine(tls);
        return model;
    }

    private static MainController allocateMainForTarget(BMSModel[] courseModels, BMSModel songModel) throws Exception {
        PlayerConfig pc = new PlayerConfig();
        PlayerResource resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "pconfig", pc);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "primaryScoringSelection",
                new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
        if (courseModels != null) {
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "course", courseModels);
        }
        if (songModel != null) {
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "model", songModel);
        }
        MainController main = KeyboardQueueTestSupport.allocate(MainController.class);
        KeyboardQueueTestSupport.set(main, MainController.class, "player", pc);
        KeyboardQueueTestSupport.set(main, MainController.class, "resource", resource);
        return main;
    }

    private static TimeLine line(Mode mode, long timeUs) {
        return new TimeLine(timeUs / 2_000_000.0, timeUs, mode.key);
    }

    private static final class JudgeFixture {
        final BMSPlayerInputProcessor input;
        final AbstractJudgeManager judge;
        final AbstractGrooveGauge gauge;

        JudgeFixture(BMSModel model, Mode mode) throws Exception {
            var config = new Config();
            config.setAudioConfig(new AudioConfig());
            var playerConfig = new PlayerConfig();
            playerConfig.setGauge(HARD);
            playerConfig.setGaugeAutoShift(PlayerConfig.GAUGEAUTOSHIFT_NONE);
            playerConfig.setNotesDisplayTimingAutoAdjust(false);
            var lanes = new LaneProperty(mode);
            input = KeyboardQueueTestSupport.input(playerConfig.getPlayConfig(mode).getKeyboardConfig());
            int[] keys = IntStream.range(0, lanes.getKeyLaneAssign().length).toArray();
            input.beginKeyboardJudge(keys, true);

            var audio = (AudioDriver) Proxy.newProxyInstance(AudioDriver.class.getClassLoader(),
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
            KeyboardQueueTestSupport.set(resource, PlayerResource.class, "chartRuleParameters",
                    new BMSPlayerRule.ChartParameters(2, 300.0));

            var timer = new TimerManager();
            var player = KeyboardQueueTestSupport.allocate(TestPlayer.class);
            KeyboardQueueTestSupport.set(player, MainState.class, "main", controller);
            KeyboardQueueTestSupport.set(player, MainState.class, "timer", timer);
            KeyboardQueueTestSupport.set(player, MainState.class, "resource", resource);
            KeyboardQueueTestSupport.set(player, MainState.class, "skin", KeyboardQueueTestSupport.allocate(PlaySkin.class));
            timer.setMainState(player);

            player.lanes = lanes;
            player.gauge = gauge = AbstractGrooveGauge.create(model, HARD, resource, LunaticRave2);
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

    private static void checkEq(int expected, int actual, String message) {
        if (expected != actual) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
