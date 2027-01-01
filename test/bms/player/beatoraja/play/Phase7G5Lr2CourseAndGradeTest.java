package bms.player.beatoraja.play;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.ChartDecoder;
import bms.model.ChartInformation;
import bms.model.LongNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.BMSResource;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ReplayStore;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.ScoreDataProperty;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.ir.IRConnection;
import bms.player.beatoraja.ir.RankingData;
import bms.player.beatoraja.ir.RankingDataCache;
import bms.player.beatoraja.result.AbstractResult;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.result.MusicResultSkin;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.PrimaryScoreDataCache;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.song.SongData;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter;

import java.io.BufferedOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

import static bms.player.beatoraja.PlayerConfig.GAUGEAUTOSHIFT_BESTCLEAR;
import static bms.player.beatoraja.PlayerConfig.GAUGEAUTOSHIFT_SELECT_TO_UNDER;
import static bms.player.beatoraja.PlayerConfig.GAUGEAUTOSHIFT_SURVIVAL_TO_GROOVE;
import static bms.player.beatoraja.play.AbstractGrooveGauge.ASSISTEASY;
import static bms.player.beatoraja.play.AbstractGrooveGauge.CLASS;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EASY;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EXCLASS;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EXHARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EXHARDCLASS;
import static bms.player.beatoraja.play.AbstractGrooveGauge.HARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.HAZARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.NORMAL;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.5 headless parity tests for LR2 Courses & Grades:
 * 1) 5-mode x course-type x constraint x gauge matrix, exact float carry, & dead-carry lock;
 * 2) Auto-shift blocking in courses & MusicResult stage-exit closure at 1.999%;
 * 3) Mixed-stage/constraint fallback, CourseDataConstraint.LN consistency, & standard beatoraja preservation;
 * 4) DB/replay/IR/CourseResult graph cycle isolation, GradeBar select-screen routing, & stage 2+ re-resolution.
 */
public final class Phase7G5Lr2CourseAndGradeTest {

    private static final float FEPS = 1e-4f;

    private static final String ELIGIBLE_7K_BMS_A = ""
            + "#PLAYER 1\n#TITLE CourseStageA\n#BPM 120\n#RANK 2\n#TOTAL 400\n"
            + "#WAV01 a.wav\n#00111:01\n#00212:01\n#00313:01\n";
    private static final String ELIGIBLE_7K_BMS_B = ""
            + "#PLAYER 1\n#TITLE CourseStageB\n#BPM 120\n#RANK 2\n#TOTAL 400\n"
            + "#WAV01 b.wav\n#00114:01\n#00215:01\n#00316:01\n#00411:01\n";
    private static final String UNDEFINED_LN_7K_BMS = ""
            + "#PLAYER 1\n#TITLE CourseUndefLn\n#BPM 120\n#RANK 2\n#TOTAL 400\n"
            + "#WAV01 a.wav\n#00151:0101\n#00219:01\n";
    private static final String CN_7K_BMS = ""
            + "#PLAYER 1\n#TITLE CourseCn\n#BPM 120\n#RANK 2\n#TOTAL 400\n#LNMODE 2\n"
            + "#WAV01 a.wav\n#00151:0101\n#00219:01\n";
    private static final String SIMPLE_BMSON = ""
            + "{\"version\":\"1.0.0\",\"info\":{\"title\":\"CourseBmson\",\"init_bpm\":120,\"resolution\":240,\"mode_hint\":\"beat-7k\"},"
            + "\"sound_channels\":[{\"name\":\"a.wav\",\"notes\":[{\"x\":1,\"y\":240,\"l\":0,\"c\":false}]}]}";

    public static void main(String[] args) throws Exception {
        testSection1MatrixCarryAndDeadLock();
        testSection2AutoShiftAndMusicResultStageClosure();
        testSection3FallbacksLnConstraintAndStandardPreservation();
        testSection4DbReplayIrGraphSelectBarAndStage2ReResolution();
        System.out.println("Phase7G5Lr2CourseAndGradeTest passed (4/4 sections)");
    }

    // =========================================================================
    // Section 1: 5-Mode x Course-Type x Constraint x Gauge Matrix, Carry, & Dead Lock
    // =========================================================================

    private static void testSection1MatrixCarryAndDeadLock() throws Exception {
        Mode[] lr2Modes = {Mode.BEAT_5K, Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_10K, Mode.BEAT_14K};
        CourseDataConstraint[] courseTypes = {null, CourseDataConstraint.CLASS, CourseDataConstraint.MIRROR, CourseDataConstraint.RANDOM};
        boolean[] gaugeLr2Flags = {false, true};
        int[] lr2Gauges = {EASY, NORMAL, HARD, EXHARD, HAZARD};

        int matrixChecked = 0;
        for (Mode mode : lr2Modes) {
            BMSModel stage1 = makeDenseModel(mode, 2000, 400.0, "1");
            BMSModel stage2 = makeDenseModel(mode, 2000, 400.0, "2");
            for (CourseDataConstraint typeConstraint : courseTypes) {
                boolean isGrade = typeConstraint != null;
                for (boolean addGaugeLr2 : gaugeLr2Flags) {
                    CourseData course = makeCourse("Course_" + mode + "_" + typeConstraint + "_" + addGaugeLr2,
                            constraints(typeConstraint, addGaugeLr2 ? CourseDataConstraint.GAUGE_LR2 : null));
                    for (int g : lr2Gauges) {
                        PlayerResource res = makeCourseResource(mode, course, new BMSModel[]{stage1, stage2},
                                new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                                g, true);
                        var sel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, stage1, res, g);
                        check(sel.effective() == SecondaryScoringRule.LR2 && sel.reason().isEmpty(),
                                "matrix resolve LR2 failed for " + mode + "/" + typeConstraint + "/gaugeLr2=" + addGaugeLr2 + "/g=" + g + ": " + sel);

                        AbstractGrooveGauge gauge = AbstractGrooveGauge.create(stage1, g, res, LunaticRave2);
                        check(gauge instanceof LunaticRave2GrooveGauge, "LR2 course uses LunaticRave2GrooveGauge");
                        check(gauge.isCourseGauge(), "LR2 course gauge reports isCourseGauge() == true");

                        int expectedType = (isGrade && (g == EASY || g == NORMAL)) ? CLASS : g;
                        check(gauge.getType() == expectedType,
                                "course gauge type mismatch for " + mode + "/grade=" + isGrade + "/g=" + g
                                        + ": expected " + expectedType + ", got " + gauge.getType());

                        if (expectedType == HARD) {
                            checkFloat(100.0f, gauge.getValue(), "HARD init=100");
                            gauge.setValue(HARD, 50.0f);
                            gauge.update(2); // GOOD: +0.04 on GRADE (Table A), +0.05 on non-GRADE (Table B)
                            checkFloat(isGrade ? 50.04f : 50.05f, gauge.getValue(),
                                    isGrade ? "grade HARD GOOD +0.04" : "non-grade HARD GOOD +0.05");
                            gauge.setValue(HARD, 50.0f);
                            gauge.update(4); // MISS -10b (b=1)
                            checkFloat(40.0f, gauge.getValue(), "grade HARD MISS -10");
                            gauge.setValue(HARD, 28.0f);
                            gauge.update(5); // EMPTY at 28% (<32% x0.6 -> -1.2)
                            checkFloat(26.8f, gauge.getValue(), "grade HARD empty@28 -1.2");
                            gauge.setValue(HARD, 12.0f);
                            gauge.applyMine(10.0);
                            checkFloat(2.0f, gauge.getValue(), "grade HARD raw mine 12-10=2.0");
                            check(!gauge.isFailed(), "grade HARD 2.0 alive");
                            gauge.setValue(HARD, 11.999f);
                            gauge.applyMine(10.0);
                            check(gauge.isFailed(), "grade HARD raw mine 11.999-10=1.999 dead");
                        } else if (expectedType == EXHARD) {
                            checkFloat(100.0f, gauge.getValue(), "EXHARD init=100");
                            gauge.setValue(EXHARD, 50.0f);
                            gauge.update(2); // GOOD: +0.04 on GRADE (Table A), +0.05 on non-GRADE (Table B)
                            checkFloat(isGrade ? 50.04f : 50.05f, gauge.getValue(),
                                    isGrade ? "grade EXHARD GOOD +0.04" : "non-grade EXHARD GOOD +0.05");
                            gauge.setValue(EXHARD, 50.0f);
                            gauge.update(4); // MISS -20b (b=1)
                            checkFloat(30.0f, gauge.getValue(), "grade EXHARD MISS -20");
                            gauge.setValue(EXHARD, 28.0f);
                            gauge.update(5); // EMPTY at 28% (NO guts -> -4.0)
                            checkFloat(24.0f, gauge.getValue(), "grade EXHARD empty@28 -4.0 (no guts)");
                            gauge.setValue(EXHARD, 12.0f);
                            gauge.applyMine(10.0);
                            checkFloat(2.0f, gauge.getValue(), "grade EXHARD raw mine 12-10=2.0");
                            check(!gauge.isFailed(), "grade EXHARD 2.0 alive");
                            gauge.setValue(EXHARD, 11.999f);
                            gauge.applyMine(10.0);
                            check(gauge.isFailed(), "grade EXHARD raw mine 11.999-10=1.999 dead");
                        } else if (expectedType == CLASS) {
                            checkFloat(100.0f, gauge.getValue(), "CLASS init=100");
                            gauge.setValue(CLASS, 50.0f);
                            gauge.update(0); // PG +0.10
                            checkFloat(50.10f, gauge.getValue(), "CLASS PG +0.10");
                            gauge.update(1); // GR +0.10
                            checkFloat(50.20f, gauge.getValue(), "CLASS GR +0.10");
                            gauge.update(2); // GD +0.04 (LR2 GRADE Table A)
                            checkFloat(50.24f, gauge.getValue(), "CLASS GD +0.04");
                            gauge.setValue(CLASS, 50.0f);
                            gauge.update(3); // BAD -2
                            checkFloat(48.0f, gauge.getValue(), "CLASS BAD -2");
                            gauge.update(4); // MISS -3
                            checkFloat(45.0f, gauge.getValue(), "CLASS MISS -3");
                            gauge.update(5); // EMPTY -2
                            checkFloat(43.0f, gauge.getValue(), "CLASS EMPTY -2");
                            gauge.setValue(CLASS, 28.0f);
                            gauge.update(5); // EMPTY at 28% (<32% x0.6 -> -1.2)
                            checkFloat(26.8f, gauge.getValue(), "CLASS empty@28 -1.2");
                            gauge.setValue(CLASS, 28.0f);
                            gauge.update(4); // MISS at 28% (<32% x0.6 -> -1.8)
                            checkFloat(26.2f, gauge.getValue(), "CLASS miss@28 -1.8");
                            gauge.setValue(CLASS, 12.0f);
                            gauge.applyMine(10.0);
                            checkFloat(2.0f, gauge.getValue(), "CLASS raw mine 12-10=2.0");
                            check(!gauge.isFailed(), "CLASS 2.0 alive");
                            gauge.setValue(CLASS, 11.999f);
                            gauge.applyMine(10.0);
                            check(gauge.isFailed(), "CLASS raw mine 11.999-10=1.999 dead");
                        }
                        matrixChecked++;
                    }
                }
            }
        }
        check(matrixChecked == 5 * 4 * 2 * 5, "checked all 200 matrix combinations, got " + matrixChecked);

        // Exact float carry (37.375f) across stage 1 -> stage 2 across CLASS, HARD, EXHARD, NORMAL, EASY, HAZARD.
        {
            BMSModel s1 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "1");
            BMSModel s2 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "2");
            for (int[] pair : new int[][]{
                    {NORMAL, 1, CLASS}, {HARD, 1, HARD}, {EXHARD, 1, EXHARD},
                    {NORMAL, 0, NORMAL}, {EASY, 0, EASY}, {HAZARD, 0, HAZARD}}) {
                int startGauge = pair[0];
                boolean isGrade = pair[1] == 1;
                int activeType = pair[2];
                CourseData course = makeCourse("CarryTest",
                        isGrade ? new CourseDataConstraint[]{CourseDataConstraint.CLASS} : new CourseDataConstraint[0]);
                PlayerResource res = makeCourseResource(Mode.BEAT_7K, course, new BMSModel[]{s1, s2},
                        new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                        startGauge, true);
                FloatArray[] carried = new FloatArray[9];
                for (int i = 0; i < 9; i++) {
                    carried[i] = new FloatArray();
                    carried[i].add(37.375f);
                }
                res.setGauge(carried);
                AbstractGrooveGauge stage2Gauge = AbstractGrooveGauge.create(s2, startGauge, res, LunaticRave2);
                check(stage2Gauge.getType() == activeType, "stage 2 carry keeps type " + activeType);
                checkFloat(37.375f, stage2Gauge.getValue(), "stage 2 exact float carry 37.375f for type " + activeType);
            }
        }

        // Dead carry (1.999f and 0f) on CLASS/HARD/EXHARD locks dead at 0f and NEVER revives!
        {
            BMSModel s1 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "1");
            BMSModel s2 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "2");
            CourseData gradeCourse = makeCourse("DeadCarry", new CourseDataConstraint[]{CourseDataConstraint.CLASS});
            for (int[] tc : new int[][]{{NORMAL, CLASS}, {HARD, HARD}, {EXHARD, EXHARD}}) {
                for (float deadVal : new float[]{1.999f, 0.0f}) {
                    PlayerResource res = makeCourseResource(Mode.BEAT_7K, gradeCourse, new BMSModel[]{s1, s2},
                            new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                            tc[0], true);
                    FloatArray[] carried = new FloatArray[9];
                    for (int i = 0; i < 9; i++) {
                        carried[i] = new FloatArray();
                        carried[i].add(deadVal);
                    }
                    res.setGauge(carried);
                    AbstractGrooveGauge g = AbstractGrooveGauge.create(s2, tc[0], res, LunaticRave2);
                    check(g.getType() == tc[1] && g.isFailed() && g.getValue() == 0f,
                            "dead carry " + deadVal + " locks type=" + tc[1] + " at 0f/failed: val=" + g.getValue());
                    g.update(0);
                    check(g.isFailed() && g.getValue() == 0f, "dead carry never revives on PG (type=" + tc[1] + ")");
                    g.setValue(tc[1], 50.0f);
                    check(g.isFailed() && g.getValue() == 0f, "dead carry never revives on setValue (type=" + tc[1] + ")");
                    g.addValue(50.0f);
                    check(g.isFailed() && g.getValue() == 0f, "dead carry never revives on addValue (type=" + tc[1] + ")");
                }
            }
        }
    }

    // =========================================================================
    // Section 2: Auto-Shift Block & MusicResult Stage-Exit Closure at 1.999%
    // =========================================================================

    private static void testSection2AutoShiftAndMusicResultStageClosure() throws Exception {
        // 2a) BMSPlayer.updateGaugeAutoShift NEVER shifts a failed LR2 grade/course down to NORMAL/EASY!
        {
            BMSModel s1 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "1");
            BMSModel s2 = makeDenseModel(Mode.BEAT_7K, 2000, 400.0, "2");
            for (boolean isGrade : new boolean[]{true, false}) {
                CourseData course = makeCourse("NoShiftCourse",
                        isGrade ? new CourseDataConstraint[]{CourseDataConstraint.CLASS} : new CourseDataConstraint[0]);
                int[] startGauges = isGrade ? new int[]{NORMAL, HARD, EXHARD} : new int[]{HARD, EXHARD};
                for (int startG : startGauges) {
                    int expectedType = (isGrade && startG == NORMAL) ? CLASS : startG;
                    for (int autoShift : new int[]{GAUGEAUTOSHIFT_SURVIVAL_TO_GROOVE, GAUGEAUTOSHIFT_BESTCLEAR, GAUGEAUTOSHIFT_SELECT_TO_UNDER}) {
                        PlayerResource res = makeCourseResource(Mode.BEAT_7K, course, new BMSModel[]{s1, s2},
                                new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                                startG, true);
                        res.getPlayerConfig().setGaugeAutoShift(autoShift);
                        AbstractGrooveGauge g = AbstractGrooveGauge.create(s1, startG, res, LunaticRave2);
                        g.setValue(NORMAL, 90f);
                        g.setValue(EASY, 90f);
                        g.setValue(expectedType, 1.999f);
                        check(g.isFailed(), "gauge failed at 1.999%");
                        boolean earlyClose = BMSPlayer.updateGaugeAutoShift(g, res.getPlayerConfig(), g.isFailed());
                        check(!earlyClose && g.getType() == expectedType && g.isFailed(),
                                "autoShift=" + autoShift + " MUST NOT shift course gauge type=" + expectedType
                                        + " (got earlyClose=" + earlyClose + ", type=" + g.getType() + ", failed=" + g.isFailed() + ")");
                    }
                    PlayerResource noneRes = makeCourseResource(Mode.BEAT_7K, course, new BMSModel[]{s1, s2},
                            new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                            startG, true);
                    noneRes.getPlayerConfig().setGaugeAutoShift(PlayerConfig.GAUGEAUTOSHIFT_NONE);
                    AbstractGrooveGauge gNone = AbstractGrooveGauge.create(s1, startG, noneRes, LunaticRave2);
                    gNone.setValue(expectedType, 1.999f);
                    check(BMSPlayer.updateGaugeAutoShift(gNone, noneRes.getPlayerConfig(), gNone.isFailed())
                                    && gNone.getType() == expectedType,
                            "GAUGEAUTOSHIFT_NONE closes failed LR2 course gauge type=" + expectedType);
                }
            }
        }

        // 2b) MusicResult stage exit at 1.999% (isFailed()==true, lastGauge=1.999f > 0f):
        //     treats stage as failed (cscore.clear==Failed), adds stage 2 totalnotes to minbp, NEVER calls nextCourse()!
        Path dir = Files.createTempDirectory("phase7g5-musicresult-");
        PlayDataAccessor pda = null;
        try {
            Path p1Dir = Files.createDirectories(dir.resolve("players").resolve("p1"));
            Config cfg = new Config();
            cfg.setPlayerpath(dir.resolve("players").toString());
            cfg.setPlayername("p1");
            cfg.setAudioConfig(new AudioConfig());
            pda = new PlayDataAccessor(cfg);

            BMSModel s1 = makeDenseModel(Mode.BEAT_7K, 10, 400.0, "a");
            BMSModel s2 = makeDenseModel(Mode.BEAT_7K, 25, 400.0, "b");
            CourseData course = makeCourse("FailAt1999", new CourseDataConstraint[]{CourseDataConstraint.CLASS});
            PlayerResource res = makeCourseResource(Mode.BEAT_7K, course, new BMSModel[]{s1, s2},
                    new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 400.0), new BMSPlayerRule.ChartParameters(2, 400.0)},
                    EXHARD, true);
            res.setPrimaryScoringSelection(new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
            set(res, PlayerResource.class, "config", cfg);
            set(res, PlayerResource.class, "courseindex", 0);
            set(res, PlayerResource.class, "model", s1);
            set(res, PlayerResource.class, "songdata", new SongData(s1, false));

            AbstractGrooveGauge g = AbstractGrooveGauge.create(s1, EXHARD, res, LunaticRave2);
            g.setValue(EXHARD, 1.999f);
            check(g.isFailed(), "stage 1 EXHARD at 1.999% isFailed()==true");
            res.setGrooveGauge(g);

            FloatArray[] stage1History = new FloatArray[g.getGaugeTypeLength()];
            for (int i = 0; i < stage1History.length; i++) {
                stage1History[i] = new FloatArray();
                stage1History[i].add(i == EXHARD ? 1.999f : 100f);
            }
            res.setGauge(stage1History);
            res.addCourseGauge(stage1History);

            ScoreData stage1Score = new ScoreData(Mode.BEAT_7K);
            stage1Score.setSha256(s1.getSHA256());
            stage1Score.setNotes(10);
            stage1Score.setPassnotes(10);
            stage1Score.setEpg(8);
            stage1Score.setMinbp(2);
            stage1Score.setClear(ClearType.Failed.id);
            stage1Score.setRule(LunaticRave2);
            res.setScoreData(stage1Score);

            MainController main = allocate(MainController.class);
            set(main, MainController.class, "playdata", pda);
            set(main, MainController.class, "config", cfg);
            set(main, MainController.class, "player", res.getPlayerConfig());
            set(main, MainController.class, "resource", res);
            set(main, MainController.class, "audio", inertAudio());
            set(main, MainController.class, "input", KeyboardQueueTestSupport.input(res.getPlayerConfig().getPlayConfig(Mode.BEAT_7K).getKeyboardConfig()));
            set(main, MainController.class, "ir", new IRStatus[0]);
            set(main, MainController.class, "ircache", new RankingDataCache());
            set(main, MainController.class, "stateListener", new Array<bms.player.beatoraja.MainStateListener>());

            TimerManager timer = new TimerManager(() -> 10_000_000_000L);
            set(main, MainController.class, "timer", timer);
            MusicResult mr = new MusicResult(main);
            set(main, MainController.class, "current", mr);
            set(mr, MainState.class, "resource", res);
            set(mr, MainState.class, "timer", timer);
            MusicResultSkin skin = allocate(MusicResultSkin.class);
            set(skin, bms.player.beatoraja.skin.Skin.class, "fadeout", 0);
            set(skin, bms.player.beatoraja.skin.Skin.class, "scene", 999_999);
            set(skin, bms.player.beatoraja.skin.Skin.class, "input", 0);
            set(mr, MainState.class, "skin", skin);
            timer.setMainState(mr);

            // updateScoreDatabase() aggregates stage 1 and marks cscore Failed (not promoted at 1.999%).
            Method updateDb = MusicResult.class.getDeclaredMethod("updateScoreDatabase");
            updateDb.setAccessible(true);
            updateDb.invoke(mr);
            Method stageFailed = MusicResult.class.getDeclaredMethod("isCurrentStageCourseFailed");
            stageFailed.setAccessible(true);
            check(Boolean.TRUE.equals(stageFailed.invoke(mr)), "isCurrentStageCourseFailed() == true at 1.999%");
            ScoreData cscore = res.getCourseScoreData();
            check(cscore != null && cscore.getClear() == ClearType.Failed.id,
                    "MusicResult at 1.999% keeps course clear Failed: " + (cscore != null ? cscore.getClear() : null));
            check(cscore.getMinbp() == 2 + 25,
                    "updateScoreDatabase() adds unplayed stage 2 totalnotes (25) to minbp: expected 27, got " + cscore.getMinbp());

            // Trigger TIMER_FADEOUT past skin.getFadeout() -> render() MUST take failed branch (adds totalDuration, NEVER calls nextCourse(), NEVER double-adds minbp)!
            timer.setMicroTimer(SkinProperty.TIMER_FADEOUT, -5_000_000L);
            mr.render();
            check(res.getCourseIndex() == 0, "nextCourse() was NEVER called (courseIndex stays 0)");
            check(cscore.getMinbp() == 2 + 25,
                    "A2: render() MUST NOT double-add unplayed stage 2 notes to minbp: expected 27, got " + cscore.getMinbp());
            check(cscore.getTotalDuration() == 25L * 1_000_000L,
                    "render() took course-failed branch and added unplayed stage 2 totalDuration: " + cscore.getTotalDuration());

            // Also verify real-play re-decoded stage BMSModel (distinct instance from course[0]) still adds unplayed stage 2 notes exactly once!
            BMSModel s1Redecoded = makeDenseModel(Mode.BEAT_7K, 10, 400.0, "a");
            set(res, PlayerResource.class, "model", s1Redecoded);
            res.setCourseScoreData(null);
            updateDb.invoke(mr);
            ScoreData cscore2 = res.getCourseScoreData();
            check(cscore2 != null && cscore2.getMinbp() == 2 + 25,
                    "A2 re-decoded model: updateScoreDatabase() adds unplayed stage 2 notes once (27), got "
                            + (cscore2 != null ? cscore2.getMinbp() : null));
            mr.render();
            check(cscore2.getMinbp() == 2 + 25 && cscore2.getTotalDuration() == 25L * 1_000_000L,
                    "A2 re-decoded model: render() keeps minbp=27 and adds totalDuration=25_000_000");
        } finally {
            if (pda != null) pda.close();
            TestFiles.deleteTree(dir);
        }
    }

    // =========================================================================
    // Section 3: Mixed-Stage / Constraint Fallback & Standard beatoraja Preservation
    // =========================================================================

    private static void testSection3FallbacksLnConstraintAndStandardPreservation() throws Exception {
        Path dir = Files.createTempDirectory("phase7g5-fallbacks-");
        try {
            BMSModel eligible = decodeFromText(dir.resolve("ok.bms"), ELIGIBLE_7K_BMS_A, 0);
            BMSModel cn = decodeFromText(dir.resolve("cn.bms"), CN_7K_BMS, 0);
            BMSModel undefLn = decodeFromText(dir.resolve("undefln.bms"), UNDEFINED_LN_7K_BMS, 0);
            BMSModel bmson = decodeFromText(dir.resolve("chart.bmson"), SIMPLE_BMSON, 0);
            BMSModel popn5k = makeDenseModel(Mode.POPN_5K, 10, 300.0, "5");
            BMSModel key24k = makeDenseModel(Mode.KEYBOARD_24K, 10, 300.0, "k");

            BMSModel hcn = makeHcnModel(Mode.BEAT_7K);

            // 3a) Mixed 2-stage courses fall back to BEATORAJA across ALL stages!
            BMSModel[] badStages = {bmson, cn, hcn, popn5k, key24k};
            for (BMSModel bad : badStages) {
                CourseData course = makeCourse("Mixed_" + bad.getMode(), new CourseDataConstraint[]{CourseDataConstraint.CLASS});
                BMSModel[] models = {eligible, bad};
                SongData[] songs = {toSongData(eligible), toSongData(bad)};
                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(NORMAL);
                check(PrimaryScoringSelection.previewCourse(pc, course, songs, 0).effective() == SecondaryScoringRule.BEATORAJA,
                        "previewCourse(SongData[]) mixed course falls back for " + bad.getMode() + "/" + bad.getPath());
                check(PrimaryScoringSelection.previewCourse(pc, course, models, 0).effective() == SecondaryScoringRule.BEATORAJA,
                        "previewCourse(BMSModel[]) mixed course falls back for " + bad.getMode() + "/" + bad.getPath());

                BMSPlayerRule.ChartParameters[] params = {
                        BMSPlayerRule.ChartParameters.fromBms(eligible),
                        bad == bmson ? null : BMSPlayerRule.ChartParameters.fromBms(bad)
                };
                for (int stIdx = 0; stIdx < 2; stIdx++) {
                    PlayerResource res = makeCourseResource(models[stIdx].getMode(), course, models, params, NORMAL, true);
                    set(res, PlayerResource.class, "chartRuleParameters", params[stIdx]);
                    var sel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, models[stIdx], res, NORMAL);
                    check(sel.effective() == SecondaryScoringRule.BEATORAJA,
                            "resolve mixed course stage " + stIdx + " falls back for bad=" + bad.getMode());
                }
            }

            // 3b) Unsupported course constraints fall back to BEATORAJA.
            for (CourseDataConstraint badConstraint : new CourseDataConstraint[]{
                    CourseDataConstraint.CN, CourseDataConstraint.HCN,
                    CourseDataConstraint.GAUGE_5KEYS, CourseDataConstraint.GAUGE_7KEYS,
                    CourseDataConstraint.GAUGE_9KEYS, CourseDataConstraint.GAUGE_24KEYS}) {
                CourseData course = makeCourse("BadConstraint_" + badConstraint, new CourseDataConstraint[]{badConstraint});
                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(NORMAL);
                check(PrimaryScoringSelection.previewCourse(pc, course, new SongData[]{toSongData(eligible)}, 0)
                                .effective() == SecondaryScoringRule.BEATORAJA,
                        "previewCourse rejects constraint " + badConstraint);
                PlayerResource res = makeCourseResource(Mode.BEAT_7K, course, new BMSModel[]{eligible},
                        new BMSPlayerRule.ChartParameters[]{BMSPlayerRule.ChartParameters.fromBms(eligible)}, NORMAL, true);
                check(PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, eligible, res, NORMAL)
                                .effective() == SecondaryScoringRule.BEATORAJA,
                        "resolve rejects constraint " + badConstraint);
            }

            // 3c) CourseDataConstraint.LN with prior config.getLnmode() != 0 stays LR2-consistent across preview & resolve!
            {
                CourseData lnCourse = makeCourse("LnConstraintCourse", new CourseDataConstraint[]{CourseDataConstraint.LN});
                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(NORMAL);
                pc.setLnmode(1); // CN default in config, overridden by CourseDataConstraint.LN!

                // Decode with lnmode=1 (as setCourseBMSFiles might see if undefined LN type was set to CN before LN constraint)
                BMSModel undefWithCnLnMode = decodeFromText(dir.resolve("undefln-cnmode.bms"), UNDEFINED_LN_7K_BMS, 1);
                check(PrimaryScoringSelection.previewCourse(pc, lnCourse, new SongData[]{toSongData(undefLn)}, 1)
                                .effective() == SecondaryScoringRule.LR2,
                        "previewCourse(SongData[]) keeps LR2 under CourseDataConstraint.LN even when lnmode=1");
                check(PrimaryScoringSelection.previewCourse(pc, lnCourse, new BMSModel[]{undefWithCnLnMode}, 1)
                                .effective() == SecondaryScoringRule.LR2,
                        "previewCourse(BMSModel[]) keeps LR2 under CourseDataConstraint.LN even when lnmode=1");
                PlayerResource res = makeCourseResource(undefWithCnLnMode.getMode(), lnCourse, new BMSModel[]{undefWithCnLnMode},
                        new BMSPlayerRule.ChartParameters[]{BMSPlayerRule.ChartParameters.fromBms(undefWithCnLnMode)}, NORMAL, true);
                res.getPlayerConfig().setLnmode(1);
                check(PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, undefWithCnLnMode, res, NORMAL)
                                .effective() == SecondaryScoringRule.LR2,
                        "resolve keeps LR2 under CourseDataConstraint.LN even when lnmode=1");

                // Explicit #LNMODE 2 (CN) MUST STILL be rejected even with CourseDataConstraint.LN!
                check(PrimaryScoringSelection.previewCourse(pc, lnCourse, new SongData[]{toSongData(cn)}, 1)
                                .effective() == SecondaryScoringRule.BEATORAJA,
                        "explicit CN still rejected under CourseDataConstraint.LN");
            }

            // 3d) ASSISTEASY, AUTOPLAY, PRACTICE, and coursedata == null fall back to BEATORAJA.
            {
                CourseData grade = makeCourse("BasicGrade", new CourseDataConstraint[]{CourseDataConstraint.CLASS});
                BMSPlayerRule.ChartParameters[] params = {BMSPlayerRule.ChartParameters.fromBms(eligible)};

                PlayerResource assistRes = makeCourseResource(Mode.BEAT_7K, grade, new BMSModel[]{eligible}, params, ASSISTEASY, true);
                check(PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, eligible, assistRes, ASSISTEASY)
                                .effective() == SecondaryScoringRule.BEATORAJA,
                        "ASSISTEASY falls back in course");

                for (BMSPlayerMode pm : new BMSPlayerMode[]{BMSPlayerMode.AUTOPLAY, BMSPlayerMode.PRACTICE}) {
                    PlayerResource pmRes = makeCourseResource(Mode.BEAT_7K, grade, new BMSModel[]{eligible}, params, NORMAL, true);
                    pmRes.setPlayMode(pm);
                    check(PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, eligible, pmRes, NORMAL)
                                    .effective() == SecondaryScoringRule.BEATORAJA,
                            pm + " falls back in course");
                }

                PlayerResource nullCourseDataRes = makeCourseResource(Mode.BEAT_7K, null, new BMSModel[]{eligible}, params, NORMAL, true);
                var nullSel = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, eligible, nullCourseDataRes, NORMAL);
                check(nullSel.effective() == SecondaryScoringRule.BEATORAJA && "Single-song play only".equals(nullSel.reason()),
                        "coursedata == null keeps Single-song play only fallback: " + nullSel);
            }

            // 3e) Standard beatoraja GAUGE_LR2 grade course (lr2Mode == false) stays untouched (EXCLASS=7, EXHARDCLASS=8, graph cycle 6->7->8->6)!
            {
                CourseData stdLr2Grade = makeCourse("StdGaugeLr2", new CourseDataConstraint[]{
                        CourseDataConstraint.CLASS, CourseDataConstraint.GAUGE_LR2});
                BMSPlayerRule.ChartParameters[] params = {BMSPlayerRule.ChartParameters.fromBms(eligible)};
                PlayerResource stdRes = makeCourseResource(Mode.BEAT_7K, stdLr2Grade, new BMSModel[]{eligible}, params, HARD, false);
                check(PrimaryScoringSelection.previewCourse(stdRes.getPlayerConfig(), stdLr2Grade, new BMSModel[]{eligible}, 0)
                                .isStandard(),
                        "lr2Mode=false stays standard BEATORAJA");
                // Standard GrooveGauge maps CLASS+HARD -> EXCLASS(7) and CLASS+EXHARD -> EXHARDCLASS(8)
                var stdHard = GrooveGauge.create(eligible, HARD, 1, GaugeProperty.LR2);
                var stdExHard = GrooveGauge.create(eligible, EXHARD, 1, GaugeProperty.LR2);
                var stdNorm = GrooveGauge.create(eligible, NORMAL, 1, GaugeProperty.LR2);
                check(stdNorm.getType() == CLASS && stdHard.getType() == EXCLASS && stdExHard.getType() == EXHARDCLASS,
                        "standard beatoraja GAUGE_LR2 course keeps CLASS/EXCLASS/EXHARDCLASS: "
                                + stdNorm.getType() + "/" + stdHard.getType() + "/" + stdExHard.getType());
            }
        } finally {
            TestFiles.deleteTree(dir);
        }
    }

    // =========================================================================
    // Section 4: DB, Replay, IR, CourseResult Graph Cycle, GradeBar, & Stage 2+
    // =========================================================================

    private static void testSection4DbReplayIrGraphSelectBarAndStage2ReResolution() throws Exception {
        Path dir = Files.createTempDirectory("phase7g5-io-");
        PlayDataAccessor pda = null;
        try {
            Path songsDir = Files.createDirectories(dir.resolve("songs"));
            Path s1Path = songsDir.resolve("stage1.bms");
            Path s2Path = songsDir.resolve("stage2.bms");
            Files.writeString(s1Path, ELIGIBLE_7K_BMS_A, StandardCharsets.UTF_8);
            Files.writeString(s2Path, ELIGIBLE_7K_BMS_B, StandardCharsets.UTF_8);

            BMSModel s1 = ChartDecoder.getDecoder(s1Path).decode(new ChartInformation(s1Path, 0, null));
            BMSModel s2 = ChartDecoder.getDecoder(s2Path).decode(new ChartInformation(s2Path, 0, null));
            BMSModel[] models = {s1, s2};
            String[] hashes = {s1.getSHA256(), s2.getSHA256()};
            SongData song1 = new SongData(s1, false); song1.setPath(s1Path.toString());
            SongData song2 = new SongData(s2, false); song2.setPath(s2Path.toString());

            CourseData lr2Course = makeCourse("Lr2Grade2Stage", new CourseDataConstraint[]{CourseDataConstraint.CLASS});
            lr2Course.setSong(new SongData[]{song1, song2});
            lr2Course.setRelease(true);

            CourseData ineligibleCourse = makeCourse("IneligibleCn2Stage", new CourseDataConstraint[]{CourseDataConstraint.CN});
            ineligibleCourse.setSong(new SongData[]{song1, song2});

            Path playersDir = Files.createDirectories(dir.resolve("players"));
            Path p1Dir = Files.createDirectories(playersDir.resolve("p1"));
            Config cfg = new Config();
            cfg.setPlayerpath(playersDir.toString());
            cfg.setPlayername("p1");
            cfg.setAudioConfig(new AudioConfig());
            pda = new PlayDataAccessor(cfg);

            Path scoreDb = p1Dir.resolve("score.db");
            Path scoreLogDb = p1Dir.resolve("scorelog.db");
            Path scoreDataLogDb = p1Dir.resolve("scoredatalog.db");
            Path scoreLr2Db = p1Dir.resolve("score_lr2.db");
            Path scoreLogLr2Db = p1Dir.resolve("scorelog_lr2.db");
            Path replayDb = p1Dir.resolve("replay.db");
            Path replayLr2Db = p1Dir.resolve("replay_lr2.db");

            // 4a) Read-only course best NEVER creates score_lr2.db!
            check(pda.readRuleCourseBestReadOnly(SecondaryScoringRule.LR2, hashes, false, 0, 0, lr2Course.getConstraint()) == null,
                    "absent LR2 course best returns null");
            check(!Files.exists(scoreLr2Db), "readRuleCourseBestReadOnly MUST NOT create score_lr2.db");

            // 4b) CourseResult (LR2): writes strictly to score_lr2.db + scorelog_lr2.db (0 rows in score.db/scorelog.db/scoredatalog.db),
            //     blocks IR upload & IR ranking fetch, cycles CHANGE_GRAPH strictly in {EASY, NORMAL, HARD, EXHARD, HAZARD, CLASS},
            //     and saveReplayData stamps gauge & primaryScoringRuleId="lr2" in replay_lr2.db!
            {
                PlayerResource res = makeCourseResource(Mode.BEAT_7K, lr2Course, models,
                        new BMSPlayerRule.ChartParameters[]{BMSPlayerRule.ChartParameters.fromBms(s1), BMSPlayerRule.ChartParameters.fromBms(s2)},
                        EXHARD, true);
                res.setPrimaryScoringSelection(new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
                set(res, PlayerResource.class, "config", cfg);
                set(res, PlayerResource.class, "model", s1);
                set(res, PlayerResource.class, "songdata", song1);

                AbstractGrooveGauge g = AbstractGrooveGauge.create(s1, EXHARD, res, LunaticRave2);
                res.setGrooveGauge(g);
                FloatArray[] cg = new FloatArray[9];
                for (int i = 0; i < 9; i++) {
                    cg[i] = new FloatArray();
                    cg[i].add(80f);
                }
                res.addCourseGauge(cg);
                res.addCourseGauge(cg);

                ScoreData courseScore = new ScoreData(Mode.BEAT_7K);
                courseScore.setNotes(7);
                courseScore.setPassnotes(7);
                courseScore.setEpg(6);
                courseScore.setEgr(1);
                courseScore.setMinbp(0);
                courseScore.setClear(ClearType.ExHard.id);
                courseScore.setRule(LunaticRave2);
                res.setCourseScoreData(courseScore);
                res.setMaxcombo(7);

                ReplayData r1 = makeCourseStageReplay("lr2", s1, 100);
                ReplayData r2 = makeCourseStageReplay("lr2", s2, 200);
                res.addCourseReplay(r1);
                res.addCourseReplay(r2);

                // Mock IRStatus with IR_SEND_ALWAYS: MUST NOT enqueue anything on LR2 course!
                IRConfig irCfg = new IRConfig();
                irCfg.setIrsend(IRConfig.IR_SEND_ALWAYS);
                IRConnection irConn = (IRConnection) Proxy.newProxyInstance(IRConnection.class.getClassLoader(),
                        new Class<?>[]{IRConnection.class},
                        (proxy, method, values) -> {
                            throw new AssertionError("IRConnection MUST NOT be called for LR2 course: " + method.getName());
                        });
                IRStatus irStatus = new IRStatus(irCfg, irConn, null);
                RankingDataCache rankingCache = new RankingDataCache();

                MainController main = allocate(MainController.class);
                set(main, MainController.class, "playdata", pda);
                set(main, MainController.class, "config", cfg);
                set(main, MainController.class, "player", res.getPlayerConfig());
                set(main, MainController.class, "resource", res);
                set(main, MainController.class, "ir", new IRStatus[]{irStatus});
                set(main, MainController.class, "ircache", rankingCache);
                set(main, MainController.class, "audio", inertAudio());
                set(main, MainController.class, "sound", new bms.player.beatoraja.SystemSoundManager(main));

                CourseResult cr = new CourseResult(main);
                set(cr, MainState.class, "resource", res);
                set(cr, MainState.class, "timer", new TimerManager());

                // Save score via CourseResult.updateScoreDatabase()
                cr.updateScoreDatabase();
                check(Files.isRegularFile(scoreLr2Db) && Files.isRegularFile(scoreLogLr2Db),
                        "LR2 CourseResult creates score_lr2.db & scorelog_lr2.db");
                check(sqliteCount(scoreDb, "score") == 0 && sqliteCount(scoreLogDb, "scorelog") == 0
                                && sqliteCount(scoreDataLogDb, "scoredatalog") == 0,
                        "LR2 CourseResult writes 0 rows to canonical score.db/scorelog.db/scoredatalog.db");
                ScoreData savedLr2 = pda.readRuleCourseBestReadOnly(SecondaryScoringRule.LR2, hashes, false, 0, 0, lr2Course.getConstraint());
                check(savedLr2 != null && savedLr2.getExscore() == 13 && savedLr2.getClear() == ClearType.ExHard.id,
                        "LR2 course score persisted cleanly in score_lr2.db: " + savedLr2);

                // Verify IR block in CourseResult.prepare()
                cr.prepare();
                Field irSendField = CourseResult.class.getDeclaredField("irSendStatus");
                irSendField.setAccessible(true);
                List<?> irQueue = (List<?>) irSendField.get(cr);
                check(irQueue.isEmpty(), "LR2 CourseResult blocks IR upload queue");
                check(rankingCache.get(lr2Course, 0) == null, "LR2 CourseResult does not populate IR ranking cache");

                // Verify CourseResult.changeGaugeGraph() cycles strictly in {EASY, NORMAL, HARD, EXHARD, HAZARD, CLASS}
                Field gaugeTypeField = AbstractResult.class.getDeclaredField("gaugeType");
                gaugeTypeField.setAccessible(true);
                Method changeGraph = CourseResult.class.getDeclaredMethod("changeGaugeGraph");
                changeGraph.setAccessible(true);
                gaugeTypeField.setInt(cr, EASY);
                List<Integer> lr2Cycle = new ArrayList<>();
                for (int step = 0; step < 6; step++) {
                    changeGraph.invoke(cr);
                    lr2Cycle.add(gaugeTypeField.getInt(cr));
                }
                check(lr2Cycle.equals(List.of(NORMAL, HARD, EXHARD, HAZARD, CLASS, EASY)),
                        "LR2 CourseResult CHANGE_GRAPH cycle expected [2,3,4,5,6,1], got " + lr2Cycle);

                // Verify standard CourseResult.changeGaugeGraph() still cycles {6 -> 7 -> 8 -> 6}!
                res.setPrimaryScoringSelection(PrimaryScoringSelection.standard());
                gaugeTypeField.setInt(cr, CLASS);
                List<Integer> stdCycle = new ArrayList<>();
                for (int step = 0; step < 3; step++) {
                    changeGraph.invoke(cr);
                    stdCycle.add(gaugeTypeField.getInt(cr));
                }
                check(stdCycle.equals(List.of(EXCLASS, EXHARDCLASS, CLASS)),
                        "standard CourseResult CHANGE_GRAPH cycle expected [7,8,6], got " + stdCycle);

                // Restore LR2 selection and test CourseResult.saveReplayData(0)
                res.setPrimaryScoringSelection(new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
                cr.saveReplayData(0);
                check(Files.isRegularFile(replayLr2Db), "LR2 CourseResult.saveReplayData writes replay_lr2.db");
                check(pda.existsReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "LR2 course replay slot 0 exists in replay_lr2.db");
                check(!pda.existsReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.BEATORAJA),
                        "LR2 course replay does not leak to BEATORAJA replay.db");
                ReplayData[] loadedLr2 = pda.readReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.LR2);
                check(loadedLr2 != null && loadedLr2.length == 2
                                && loadedLr2[0].gauge == EXHARD && loadedLr2[1].gauge == EXHARD
                                && SecondaryScoringRule.LR2.id().equals(loadedLr2[0].primaryScoringRuleId)
                                && SecondaryScoringRule.LR2.id().equals(loadedLr2[1].primaryScoringRuleId),
                        "LR2 course replay retains gauge=EXHARD and primaryScoringRuleId=lr2");
            }

            // 4c) Replay isolation: foreign beatoraja payload rejected for LR2; export/delete isolated; legacy .brd works for BEATORAJA only!
            {
                // Foreign BEATORAJA payload rejected when attempting to write to LR2 slot 1
                ReplayData[] foreignStd = {makeCourseStageReplay("beatoraja", s1, 10), makeCourseStageReplay("beatoraja", s2, 20)};
                check(!pda.wrireReplayData(foreignStd, models, 0, 1, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "foreign BEATORAJA course replay payload rejected by LR2 store");
                check(!pda.existsReplayData(models, 0, 1, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "rejected foreign payload leaves LR2 slot 1 absent");

                // Write valid BEATORAJA replay to slot 0 & verify LR2 export + delete isolation
                check(pda.wrireReplayData(foreignStd, models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.BEATORAJA),
                        "BEATORAJA course replay writes to replay.db slot 0");
                Path exportedLr2 = dir.resolve("exported-lr2-course.brd");
                check(pda.exportReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.LR2, exportedLr2),
                        "LR2 course replay export succeeds");
                check(Files.isRegularFile(exportedLr2) && Files.size(exportedLr2) > 0, "exported LR2 .brd non-empty");

                pda.deleteReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.LR2);
                check(!pda.existsReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "deleted LR2 course replay slot 0 is absent");
                check(pda.existsReplayData(models, 0, 0, lr2Course.getConstraint(), SecondaryScoringRule.BEATORAJA),
                        "deleting LR2 course replay leaves BEATORAJA slot 0 intact");

                // Legacy replay/<legacyStem>.brd works under BEATORAJA, NEVER under LR2!
                Method courseSlotKeyMethod = ReplayStore.class.getDeclaredMethod("courseSlotKey",
                        String[].class, boolean.class, int.class, int.class, CourseDataConstraint[].class);
                courseSlotKeyMethod.setAccessible(true);
                Object slot2Obj = courseSlotKeyMethod.invoke(null, hashes, false, 0, 2, lr2Course.getConstraint());
                Method legacyStemMethod = slot2Obj.getClass().getDeclaredMethod("legacyStem");
                legacyStemMethod.setAccessible(true);
                String slot2LegacyStem = (String) legacyStemMethod.invoke(slot2Obj);
                Path legacyDir = Files.createDirectories(p1Dir.resolve("replay"));
                Path legacyBrd = legacyDir.resolve(slot2LegacyStem + ".brd");
                writeLegacyCourseBrd(legacyBrd, new ReplayData[]{
                        makeCourseStageReplay(null, s1, 55),
                        makeCourseStageReplay(null, s2, 66)
                });
                check(pda.existsReplayData(models, 0, 2, lr2Course.getConstraint(), SecondaryScoringRule.BEATORAJA),
                        "legacy .brd course replay visible to BEATORAJA");
                check(!pda.existsReplayData(models, 0, 2, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "LR2 course replay NEVER falls back to legacy .brd");
                var stdInspect = pda.inspectReplayData(models, 0, 2, lr2Course.getConstraint(), SecondaryScoringRule.BEATORAJA);
                var lr2Inspect = pda.inspectReplayData(models, 0, 2, lr2Course.getConstraint(), SecondaryScoringRule.LR2);
                check(stdInspect.status() == PlayDataAccessor.ReplayLoadStatus.OK && stdInspect.data().length == 2,
                        "BEATORAJA reads legacy .brd course replay cleanly");
                check(lr2Inspect.status() == PlayDataAccessor.ReplayLoadStatus.MISSING,
                        "LR2 inspect reports MISSING (no legacy .brd fallback)");
            }

            // 4d) BarManager / MusicSelector GradeBar: LR2 eligible GradeBar reads score_lr2.db & replay_lr2.db (zero DB creation when absent),
            //     while ineligible / standard GradeBar uses score.db & replay.db!
            {
                // Write distinct LR2 slot 1 and canonical score.db course score
                ReplayData[] lr2Slot1 = {makeCourseStageReplay("lr2", s1, 31), makeCourseStageReplay("lr2", s2, 32)};
                check(pda.wrireReplayData(lr2Slot1, models, 0, 1, lr2Course.getConstraint(), SecondaryScoringRule.LR2),
                        "seed LR2 course replay slot 1");
                ScoreData stdCourseScore = new ScoreData(Mode.BEAT_7K);
                stdCourseScore.setNotes(7);
                stdCourseScore.setEpg(2);
                stdCourseScore.setClear(ClearType.Easy.id);
                check(pda.tryWriteScoreData(stdCourseScore, models, 0, 0, lr2Course.getConstraint(), true),
                        "seed canonical score.db course score (EX=4)");
                check(pda.tryWriteScoreData(stdCourseScore, models, 0, 0, ineligibleCourse.getConstraint(), true),
                        "seed canonical score.db ineligible course score (EX=4)");

                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(EXHARD);
                pc.setLnmode(0);

                GradeBar eligibleGb = new GradeBar(lr2Course);
                GradeBar ineligibleGb = new GradeBar(ineligibleCourse);

                Method populate = BarManager.class.getDeclaredMethod(
                        "populateGradeBarScoresAndReplays",
                        GradeBar.class, PlayDataAccessor.class, PlayerConfig.class, int.class);
                populate.setAccessible(true);

                // Under lr2Mode=ON: eligible GradeBar reads LR2 score (EX=13, ExHard) & LR2 replay slot 1 (NOT canonical slot 0)!
                populate.invoke(null, eligibleGb, pda, pc, 0);
                check(eligibleGb.getScore() != null && eligibleGb.getScore().getExscore() == 13
                                && eligibleGb.getScore().getClear() == ClearType.ExHard.id,
                        "LR2 GradeBar loads LR2 course best from score_lr2.db: " + eligibleGb.getScore());
                check(!eligibleGb.existsReplay(0) && eligibleGb.existsReplay(1),
                        "LR2 GradeBar loads LR2 replay flags (slot 0=false, slot 1=true)");

                // Ineligible CN GradeBar reads canonical score.db (EX=4, Easy)!
                populate.invoke(null, ineligibleGb, pda, pc, 0);
                check(ineligibleGb.getScore() != null && ineligibleGb.getScore().getExscore() == 4
                                && ineligibleGb.getScore().getClear() == ClearType.Easy.id,
                        "ineligible CN GradeBar falls back to canonical score.db: " + ineligibleGb.getScore());

                // Under lr2Mode=OFF: eligible GradeBar reads canonical score.db (EX=4, Easy) & canonical replay slot 0!
                pc.setLr2Mode(false);
                populate.invoke(null, eligibleGb, pda, pc, 0);
                check(eligibleGb.getScore() != null && eligibleGb.getScore().getExscore() == 4
                                && eligibleGb.getScore().getClear() == ClearType.Easy.id,
                        "standard lr2Mode=OFF GradeBar loads canonical score.db: " + eligibleGb.getScore());
                check(eligibleGb.existsReplay(0) && !eligibleGb.existsReplay(1),
                        "standard lr2Mode=OFF GradeBar loads canonical replay.db flags (slot 0=true, slot 1=false)");

                // Fresh profile with NO score_lr2.db: GradeBar populate MUST NOT create score_lr2.db!
                Path freshPlayers = Files.createDirectories(dir.resolve("fresh_players"));
                Path freshP1 = Files.createDirectories(freshPlayers.resolve("p1"));
                Config freshCfg = new Config();
                freshCfg.setPlayerpath(freshPlayers.toString());
                freshCfg.setPlayername("p1");
                try (PlayDataAccessor freshPda = new PlayDataAccessor(freshCfg)) {
                    pc.setLr2Mode(true);
                    GradeBar freshGb = new GradeBar(lr2Course);
                    populate.invoke(null, freshGb, freshPda, pc, 0);
                    check(freshGb.getScore() == null && !Files.exists(freshP1.resolve("score_lr2.db")),
                            "GradeBar LR2 read on fresh profile MUST NOT create score_lr2.db");
                }
            }

            // 4e) Stage 2+ nextCourse() / setCourseBMSFiles re-resolution using courseChartRuleParameters!
            {
                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(EXHARD);
                pc.setLnmode(0);

                cfg.setTablepath(dir.resolve("tables").toString());
                PlayerResource res = allocate(PlayerResource.class);
                set(res, PlayerResource.class, "config", cfg);
                set(res, PlayerResource.class, "pconfig", pc);
                set(res, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));
                set(res, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
                set(res, PlayerResource.class, "coursedata", lr2Course);
                set(res, PlayerResource.class, "courseindex", 0);
                set(res, PlayerResource.class, "tablename", "");
                set(res, PlayerResource.class, "tablelevel", "");

                check(res.setCourseBMSFiles(new Path[]{s1Path, s2Path}), "setCourseBMSFiles loads both stages");
                var stageParams = res.getCourseChartRuleParameters();
                check(stageParams != null && stageParams.length == 2 && stageParams[0] != null && stageParams[1] != null,
                        "setCourseBMSFiles captures per-stage ChartParameters");

                // Stage 1 load & resolve
                check(res.setBMSFile(s1Path, BMSPlayerMode.PLAY), "stage 1 setBMSFile");
                var sel1 = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, res.getBMSModel(), res, EXHARD);
                check(sel1.effective() == SecondaryScoringRule.LR2, "stage 1 resolves to LR2: " + sel1);

                // Advance via nextCourse() -> stage 2 resolves identically to LR2 using courseChartRuleParameters!
                check(res.nextCourse(), "nextCourse() advances to stage 2");
                check(res.getCourseIndex() == 1, "courseIndex == 1 after nextCourse()");
                var sel2 = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, res.getBMSModel(), res, EXHARD);
                check(sel2.effective() == SecondaryScoringRule.LR2 && sel2.equals(sel1),
                        "stage 2 after nextCourse() resolves identically to LR2: " + sel2);
            }

            // 4f) A1 (#leads #901 P2): _readCourse(REPLAY) & BarManager under CourseDataConstraint.LN when config.lnmode != 0!
            {
                String ulnBms = "#PLAYER 1\n#TITLE ULNStage\n#BPM 120\n#RANK 2\n#TOTAL 300\n#LNTYPE 1\n#WAV01 a.wav\n"
                        + "#00151:0101\n#00211:01000000\n";
                Path uln1Path = dir.resolve("uln1.bms");
                Path uln2Path = dir.resolve("uln2.bms");
                BMSModel uln1 = decodeFromText(uln1Path, ulnBms, 0);
                BMSModel uln2 = decodeFromText(uln2Path, ulnBms.replace("ULNStage", "ULNStage2"), 0);
                check(uln1.containsUndefinedLongNote() && uln2.containsUndefinedLongNote(), "fixture has undefined LN");

                CourseDataConstraint[] lnConstraint = new CourseDataConstraint[]{
                        CourseDataConstraint.CLASS, CourseDataConstraint.LN};
                CourseData lnCourse = makeCourse("Lr2LnReplayCourse", lnConstraint);
                lnCourse.setSong(new SongData[]{toSongData(uln1), toSongData(uln2)});

                // Save LR2 course score + slot 0 replay under effective lnmode=0 (as PLAY + CourseResult does under LN constraint)
                ScoreData lnSavedScore = new ScoreData(Mode.BEAT_7K);
                lnSavedScore.setNotes(uln1.getTotalNotes() + uln2.getTotalNotes());
                lnSavedScore.setPassnotes(lnSavedScore.getNotes());
                lnSavedScore.setEpg(lnSavedScore.getNotes());
                lnSavedScore.setMinbp(0);
                lnSavedScore.setClear(ClearType.ExHard.id);
                lnSavedScore.setRule(LunaticRave2);
                check(pda.tryWriteRuleCourseScoreData(SecondaryScoringRule.LR2, lnSavedScore,
                        new BMSModel[]{uln1, uln2}, 0, 0, lnConstraint, true),
                        "write LR2 course score under LN constraint (lnmode=0)");
                ReplayData[] lnReplay = new ReplayData[]{
                        makeCourseStageReplay(SecondaryScoringRule.LR2.id(), uln1, 101),
                        makeCourseStageReplay(SecondaryScoringRule.LR2.id(), uln2, 202)
                };
                check(pda.wrireReplayData(lnReplay, new BMSModel[]{uln1, uln2}, 0, 0, lnConstraint, SecondaryScoringRule.LR2),
                        "write LR2 course replay under LN constraint (lnmode=0)");

                // Now select with config.lnmode == 1 (CN) — BarManager & _readCourse(REPLAY_1) must resolve effective lnmode=0!
                PlayerConfig pc = new PlayerConfig();
                pc.setLr2Mode(true);
                pc.setGauge(EXHARD);
                pc.setLnmode(1);

                GradeBar lnGb = new GradeBar(lnCourse);
                Method populate = bms.player.beatoraja.select.BarManager.class.getDeclaredMethod(
                        "populateGradeBarScoresAndReplays", GradeBar.class, PlayDataAccessor.class, PlayerConfig.class, int.class);
                populate.setAccessible(true);
                populate.invoke(null, lnGb, pda, pc, 1);
                check(lnGb.getScore() != null && lnGb.getScore().getClear() == ClearType.ExHard.id,
                        "A1: BarManager resolves LR2 course score under CourseDataConstraint.LN when config.lnmode=1");
                check(lnGb.existsReplay(0) && !lnGb.existsReplay(1),
                        "A1: BarManager resolves LR2 course replay lamp under CourseDataConstraint.LN when config.lnmode=1");

                MainController main = allocate(MainController.class);
                set(main, MainController.class, "playdata", pda);
                set(main, MainController.class, "config", cfg);
                set(main, MainController.class, "player", pc);
                set(main, MainController.class, "ir", new IRStatus[0]);
                set(main, MainController.class, "ircache", new RankingDataCache());
                PlayerResource res = allocate(PlayerResource.class);
                set(res, PlayerResource.class, "config", cfg);
                set(res, PlayerResource.class, "pconfig", pc);
                set(res, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));
                set(res, PlayerResource.class, "courseReplay", new Array<ReplayData>());
                set(res, PlayerResource.class, "coursegauge", new Array<FloatArray[]>());
                set(res, PlayerResource.class, "tablename", "");
                set(res, PlayerResource.class, "tablelevel", "");
                set(main, MainController.class, "resource", res);

                var selector = allocate(bms.player.beatoraja.select.MusicSelector.class);
                set(selector, MainState.class, "main", main);
                set(selector, MainState.class, "resource", res);
                set(selector, bms.player.beatoraja.select.MusicSelector.class, "config", pc);
                Method readCourse = bms.player.beatoraja.select.MusicSelector.class.getDeclaredMethod(
                        "_readCourse", BMSPlayerMode.class, GradeBar.class);
                readCourse.setAccessible(true);
                Object status = readCourse.invoke(selector, BMSPlayerMode.REPLAY_1, lnGb);
                check("STARTED".equals(String.valueOf(status)),
                        "A1: _readCourse(REPLAY_1) under CourseDataConstraint.LN with config.lnmode=1 MUST succeed: " + status);
                check(pc.getLnmode() == 0,
                        "A1: _readCourse(REPLAY_1) applies effective courseLnMode=0 to config for setBMSFile/BMSPlayer");
                check(res.getRequestedReplayRule() == SecondaryScoringRule.LR2,
                        "A1: _readCourse(REPLAY_1) preserves LR2 requestedReplayRule");

                // Rollback check: if setBMSFile fails under REPLAY_1 + CourseDataConstraint.LN, config.lnmode=1 is restored!
                Path failingPath = dir.resolve("uln_vanishing.bms");
                BMSModel vanishingModel = decodeFromText(failingPath, ulnBms.replace("ULNStage", "ULNVanish"), 0);
                CourseData vanishingCourse = new CourseData() {
                    @Override public CourseDataConstraint[] getConstraint() {
                        try { Files.deleteIfExists(failingPath); } catch (Exception e) { throw new AssertionError(e); }
                        return lnConstraint;
                    }
                };
                vanishingCourse.setName("VanishLnReplay");
                vanishingCourse.setSong(new SongData[]{toSongData(vanishingModel), toSongData(uln2)});
                ReplayData[] vanishReplay = new ReplayData[]{
                        makeCourseStageReplay(SecondaryScoringRule.LR2.id(), vanishingModel, 303),
                        makeCourseStageReplay(SecondaryScoringRule.LR2.id(), uln2, 404)
                };
                check(pda.wrireReplayData(vanishReplay, new BMSModel[]{vanishingModel, uln2}, 0, 0, lnConstraint, SecondaryScoringRule.LR2),
                        "write vanishing LR2 replay under lnmode=0");
                pc.setLnmode(1);
                Object failStatus = readCourse.invoke(selector, BMSPlayerMode.REPLAY_1, new GradeBar(vanishingCourse));
                check("FAILED".equals(String.valueOf(failStatus)),
                        "A1 rollback: failed first load returns FAILED: " + failStatus);
                check(pc.getLnmode() == 1,
                        "A1 rollback: failed REPLAY_1 restores original config.lnmode=1, got " + pc.getLnmode());
            }
        } finally {
            if (pda != null) pda.close();
            TestFiles.deleteTree(dir);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static BMSModel makeDenseModel(Mode mode, int noteCount, double total, String shaChar) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(total);
        model.setBpm(120);
        model.setSHA256(shaChar.repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g5-" + mode.name() + ".bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        TimeLine[] tls = new TimeLine[noteCount];
        for (int i = 0; i < noteCount; i++) {
            tls[i] = new TimeLine((i + 1) * 0.5, (i + 1) * 1_000_000L, mode.key);
            tls[i].setNote(0, new NormalNote(1));
        }
        model.setAllTimeLine(tls);
        return model;
    }

    private static BMSModel makeHcnModel(Mode mode) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(300);
        model.setBpm(120);
        model.setSHA256("h".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g5-hcn.bms"),
                BMSModel.LNTYPE_HELLCHARGENOTE, new int[0]));
        TimeLine t1 = new TimeLine(1.0, 2_000_000L, mode.key);
        TimeLine t2 = new TimeLine(1.5, 3_000_000L, mode.key);
        LongNote head = new LongNote(1);
        LongNote tail = new LongNote(1);
        head.setType(LongNote.TYPE_HELLCHARGENOTE);
        tail.setType(LongNote.TYPE_HELLCHARGENOTE);
        t1.setNote(0, head);
        t2.setNote(0, tail);
        head.setPair(tail);
        model.setAllTimeLine(new TimeLine[]{t1, t2});
        return model;
    }

    private static BMSModel decodeFromText(Path path, String text, int lnmode) throws Exception {
        Files.writeString(path, text, StandardCharsets.UTF_8);
        BMSModel model = ChartDecoder.getDecoder(path).decode(new ChartInformation(path, lnmode, new int[0]));
        check(model != null, "decoded " + path.getFileName());
        return model;
    }

    private static SongData toSongData(BMSModel model) {
        SongData sd = new SongData(model, false);
        if (model.getPath() != null) sd.setPath(model.getPath());
        return sd;
    }

    private static CourseData makeCourse(String name, CourseDataConstraint[] constraints) {
        CourseData cd = new CourseData();
        cd.setName(name);
        cd.setConstraint(constraints != null ? constraints : new CourseDataConstraint[0]);
        return cd;
    }

    private static CourseDataConstraint[] constraints(CourseDataConstraint a, CourseDataConstraint b) {
        List<CourseDataConstraint> list = new ArrayList<>();
        if (a != null) list.add(a);
        if (b != null) list.add(b);
        return list.toArray(CourseDataConstraint[]::new);
    }

    private static PlayerResource makeCourseResource(Mode mode, CourseData course, BMSModel[] models,
            BMSPlayerRule.ChartParameters[] stageParams, int gauge, boolean lr2Mode) throws Exception {
        PlayerConfig pc = new PlayerConfig();
        pc.setLr2Mode(lr2Mode);
        pc.setGauge(gauge);
        pc.setLnmode(0);
        PlayerResource res = allocate(PlayerResource.class);
        set(res, PlayerResource.class, "pconfig", pc);
        set(res, PlayerResource.class, "orgmode", mode);
        set(res, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
        set(res, PlayerResource.class, "coursedata", course);
        set(res, PlayerResource.class, "course", models);
        set(res, PlayerResource.class, "courseChartRuleParameters", stageParams);
        set(res, PlayerResource.class, "chartRuleParameters",
                stageParams != null && stageParams.length > 0 ? stageParams[0] : null);
        set(res, PlayerResource.class, "coursegauge", new Array<FloatArray[]>());
        set(res, PlayerResource.class, "courseReplay", new Array<ReplayData>());
        set(res, PlayerResource.class, "updateCourseScore", true);
        set(res, PlayerResource.class, "courseLocalScoreEligible", true);
        set(res, PlayerResource.class, "courseAutoReplayEligible", true);
        set(res, PlayerResource.class, "courseIrUploadEligible", true);
        set(res, PlayerResource.class, "bmsresource", allocate(NoOpBmsResource.class));
        return res;
    }

    private static ReplayData makeCourseStageReplay(String ruleId, BMSModel model, int seed) {
        ReplayData rd = new ReplayData();
        rd.player = "p1";
        rd.sha256 = model.getSHA256();
        rd.mode = 0;
        rd.date = 1_700_000_000L;
        rd.gauge = EXHARD;
        rd.randomoptionseed = seed;
        rd.keylog = new KeyInputLog[]{
                new KeyInputLog(1000, 0, true),
                new KeyInputLog(2000, 0, false)
        };
        rd.primaryScoringRuleId = ruleId;
        rd.requestedPrimaryScoringRuleId = ruleId;
        rd.scoringRuleVersion = 1;
        return rd;
    }

    private static void writeLegacyCourseBrd(Path file, ReplayData[] replays) throws Exception {
        for (ReplayData r : replays) {
            r.shrink();
        }
        Json json = new Json();
        json.setOutputType(JsonWriter.OutputType.json);
        try (var out = new OutputStreamWriter(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(file))),
                StandardCharsets.UTF_8)) {
            out.write(json.toJson(replays));
        }
    }

    private static int sqliteCount(Path dbPath, String table) throws Exception {
        if (!Files.isRegularFile(dbPath)) return 0;
        try (var con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             var stmt = con.createStatement();
             var rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static AudioDriver inertAudio() {
        return (AudioDriver) Proxy.newProxyInstance(AudioDriver.class.getClassLoader(),
                new Class<?>[]{AudioDriver.class},
                (proxy, method, values) -> {
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == float.class) return 1f;
                    return null;
                });
    }

    private static final class NoOpBmsResource extends BMSResource {
        private NoOpBmsResource() { super(null, null, null); }
        @Override public boolean setBMSFile(BMSModel model, bms.player.beatoraja.song.SongResource chartResource, Config config, BMSPlayerMode mode) { return true; }
        @Override public void setBanner(com.badlogic.gdx.graphics.Pixmap banner) { }
        @Override public void setStagefile(com.badlogic.gdx.graphics.Pixmap stagefile) { }
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        return KeyboardQueueTestSupport.allocate(type);
    }

    private static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        KeyboardQueueTestSupport.set(target, owner, name, value);
    }

    private static void checkFloat(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > FEPS) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
