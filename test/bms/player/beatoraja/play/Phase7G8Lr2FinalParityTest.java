package bms.player.beatoraja.play;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.ChartInformation;
import bms.model.Layer;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.pattern.LR2Random;
import bms.player.beatoraja.play.bga.BGImageProcessor;
import bms.player.beatoraja.play.bga.BGAProcessor;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static bms.player.beatoraja.play.AbstractGrooveGauge.CLASS;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EASY;
import static bms.player.beatoraja.play.AbstractGrooveGauge.EXHARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.HARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.HAZARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.NORMAL;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.8 final LR2 parity regression suite aligned with {@code otoge-core} commit
 * {@code c5d0f53a936aa895a6a43b515d1be0f6ef35a599}:
 * <ol>
 *   <li>LR2 Course Gauge Table A (GRADE: GOOD +0.04 across CLASS/HARD/EXHARD), Table B
 *       (EXPERT/NONSTOP: NORMAL/EASY survival tables, init 100%, <2% dead, <32% 0.6x softening),
 *       and NONSTOP single {@code base} from summed notes + last stage TOTAL (explicit or auto);</li>
 *   <li>LR2 POOR BGA ({@code #BMP00} loaded non-battle default, ch06 {@code 00} skip, battle and
 *       unloaded {@code #BMP00} no-default, duplicate filenames / late {@code #BMP00} / overwrites,
 *       t=0 ch06 events, equal-time tie-breaking, and standard beatoraja rule preservation);</li>
 *   <li>Native {@code .lr2rep} 12-byte LE codec ({@code decode}/{@code encode} round-trip, op class
 *       routing, late {@code 101/151} GAS gauge shifts, late {@code 40..92} FX, all malformed rejections,
 *       isolated {@code ReplayData} bridge, and legacy {@code .brd} non-interference).</li>
 * </ol>
 */
public final class Phase7G8Lr2FinalParityTest {

    private static final float FEPS = 1e-4f;
    private static final double DEPS = 1e-9;

    public static void main(String[] args) throws Exception {
        testSection1CourseGaugeTablesAndNonstopBase();
        testSection2Lr2PoorBgaParityAndStandardPreservation();
        testSection3NativeLr2RepCodecAndBridge();
        System.out.println("Phase7G8Lr2FinalParityTest passed (3/3 sections)");
    }

    // =========================================================================
    // Section 1: LR2 Course Gauge Table A (GRADE), Table B (EXPERT/NONSTOP), & NONSTOP base
    // =========================================================================
    private static void testSection1CourseGaugeTablesAndNonstopBase() throws Exception {
        // 1a) Direct LunaticRave2Rules vector checks against otoge-core/src/gauge/mod.rs:326-379.
        var params400 = new BMSPlayerRule.ChartParameters(2, 400.0);
        var rules2000 = new LunaticRave2Rules(params400, 2000); // b = 1.0

        // GRADE (Table A): CLASS/NORMAL/EASY -> [0.1, 0.1, 0.04, -2, -3, -2], HARD/EXHARD GOOD = +0.04.
        checkVec(new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0},
                rules2000.gaugeChanges(CLASS, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE CLASS");
        checkVec(new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0},
                rules2000.gaugeChanges(NORMAL, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE NORMAL");
        checkVec(new double[]{0.1, 0.1, 0.04, -2.0, -3.0, -2.0},
                rules2000.gaugeChanges(EASY, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE EASY");
        checkVec(new double[]{0.1, 0.1, 0.04, -6.0, -10.0, -2.0},
                rules2000.gaugeChanges(HARD, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE HARD b=1");
        checkVec(new double[]{0.1, 0.1, 0.04, -12.0, -20.0, -4.0},
                rules2000.gaugeChanges(EXHARD, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE EXHARD b=1");
        checkVec(new double[]{0.0, 0.0, 0.0, -100.0, -100.0, 0.0},
                rules2000.gaugeChanges(HAZARD, LunaticRave2Rules.CourseTable.GRADE, 2000), "GRADE HAZARD preserved");

        // Non-GRADE (Table B — EXPERT/NONSTOP): NORMAL/EASY survival constants, HARD/EXHARD GOOD = +0.05.
        checkVec(new double[]{0.1, 0.1, 0.04, -1.5, -2.0, -1.5},
                rules2000.gaugeChanges(NORMAL, LunaticRave2Rules.CourseTable.NON_GRADE, 2000), "NON_GRADE NORMAL");
        checkVec(new double[]{0.12, 0.12, 0.048, -1.2, -1.6, -1.2},
                rules2000.gaugeChanges(EASY, LunaticRave2Rules.CourseTable.NON_GRADE, 2000), "NON_GRADE EASY");
        checkVec(new double[]{0.1, 0.1, 0.05, -6.0, -10.0, -2.0},
                rules2000.gaugeChanges(HARD, LunaticRave2Rules.CourseTable.NON_GRADE, 2000), "NON_GRADE HARD b=1");
        checkVec(new double[]{0.1, 0.1, 0.05, -12.0, -20.0, -4.0},
                rules2000.gaugeChanges(EXHARD, LunaticRave2Rules.CourseTable.NON_GRADE, 2000), "NON_GRADE EXHARD b=1");

        // SINGLE play remains untouched (NORMAL/EASY still T/N groove, HARD/EXHARD GOOD = +0.05).
        checkVec(new double[]{0.2, 0.2, 0.1, -4.0, -6.0, -2.0},
                rules2000.gaugeChanges(NORMAL, LunaticRave2Rules.CourseTable.SINGLE, 2000), "SINGLE NORMAL");
        checkVec(new double[]{0.1, 0.1, 0.05, -6.0, -10.0, -2.0},
                rules2000.gaugeChanges(HARD, LunaticRave2Rules.CourseTable.SINGLE, 2000), "SINGLE HARD");

        // 1b) Live LunaticRave2GrooveGauge in non-GRADE EXPERT course: NORMAL & EASY survival physics.
        BMSModel s1 = makeDenseModel(Mode.BEAT_7K, 200, 300.0, "exp1");
        BMSModel s2 = makeDenseModel(Mode.BEAT_7K, 200, 300.0, "exp2");
        CourseData expert = makeCourse("ExpertCourse", new CourseDataConstraint[0]);

        // EXPERT NORMAL
        {
            PlayerResource res = makeCourseResource(Mode.BEAT_7K, expert, new BMSModel[]{s1, s2},
                    new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 300.0), new BMSPlayerRule.ChartParameters(2, 300.0)},
                    NORMAL, false);
            AbstractGrooveGauge g = AbstractGrooveGauge.create(s1, NORMAL, res, LunaticRave2);
            check(g instanceof LunaticRave2GrooveGauge && g.isCourseGauge(), "EXPERT NORMAL uses LR2 course gauge");
            check(g.getType() == NORMAL && g.getClearType() == ClearType.Normal, "EXPERT NORMAL keeps ClearType.Normal");
            checkFloat(100.0f, g.getValue(), "EXPERT NORMAL starts at 100%");
            g.setValue(NORMAL, 50.0f);
            g.update(0); checkFloat(50.10f, g.getValue(), "EXPERT NORMAL PG +0.10");
            g.update(1); checkFloat(50.20f, g.getValue(), "EXPERT NORMAL GR +0.10");
            g.update(2); checkFloat(50.24f, g.getValue(), "EXPERT NORMAL GD +0.04");
            g.setValue(NORMAL, 50.0f);
            g.update(3); checkFloat(48.50f, g.getValue(), "EXPERT NORMAL BAD -1.5");
            g.update(4); checkFloat(46.50f, g.getValue(), "EXPERT NORMAL MISS -2.0");
            g.update(5); checkFloat(45.00f, g.getValue(), "EXPERT NORMAL EMPTY -1.5");
            // Low-health 0.6x softening at <32%
            g.setValue(NORMAL, 28.0f);
            g.update(4); checkFloat(26.80f, g.getValue(), "EXPERT NORMAL MISS@28 -1.2 (0.6x)");
            // Survival fail below 2%, no 2% groove floor, dead latch
            g.setValue(NORMAL, 2.5f);
            g.update(4); // 2.5 - 1.2 = 1.3 < 2.0 -> failed!
            check(g.isFailed() && !g.isQualified(), "EXPERT NORMAL fails below 2%");
            g.update(0); // dead latch -> 0.0, no revive!
            checkFloat(0.0f, g.getValue(), "EXPERT NORMAL dead latches to 0");
            check(g.isFailed(), "EXPERT NORMAL remains failed");
        }

        // EXPERT EASY
        {
            PlayerResource res = makeCourseResource(Mode.BEAT_7K, expert, new BMSModel[]{s1, s2},
                    new BMSPlayerRule.ChartParameters[]{new BMSPlayerRule.ChartParameters(2, 300.0), new BMSPlayerRule.ChartParameters(2, 300.0)},
                    EASY, false);
            AbstractGrooveGauge g = AbstractGrooveGauge.create(s1, EASY, res, LunaticRave2);
            check(g.getType() == EASY && g.getClearType() == ClearType.Easy, "EXPERT EASY keeps ClearType.Easy");
            checkFloat(100.0f, g.getValue(), "EXPERT EASY starts at 100%");
            g.setValue(EASY, 50.0f);
            g.update(0); checkFloat(50.12f, g.getValue(), "EXPERT EASY PG +0.12");
            g.update(1); checkFloat(50.24f, g.getValue(), "EXPERT EASY GR +0.12");
            g.update(2); checkFloat(50.288f, g.getValue(), "EXPERT EASY GD +0.048");
            g.setValue(EASY, 50.0f);
            g.update(3); checkFloat(48.80f, g.getValue(), "EXPERT EASY BAD -1.2");
            g.update(4); checkFloat(47.20f, g.getValue(), "EXPERT EASY MISS -1.6");
            g.update(5); checkFloat(46.00f, g.getValue(), "EXPERT EASY EMPTY -1.2");
            // Low-health 0.6x softening at <32%
            g.setValue(EASY, 28.0f);
            g.update(4); checkFloat(27.04f, g.getValue(), "EXPERT EASY MISS@28 -0.96 (0.6x)");
            // Dead carry < 2% locks to 0 across stage 1 -> stage 2
            FloatArray[] carried = new FloatArray[9];
            for (int i = 0; i < 9; i++) {
                carried[i] = new FloatArray();
                carried[i].add(1.99f);
            }
            res.setGauge(carried);
            AbstractGrooveGauge g2 = AbstractGrooveGauge.create(s2, EASY, res, LunaticRave2);
            check(g2.isFailed() && g2.getValue() == 0.0f, "EXPERT EASY dead carry locks to 0");
            g2.update(0);
            check(g2.isFailed() && g2.getValue() == 0.0f, "EXPERT EASY dead carry never revives");
        }

        // 1c) NONSTOP course base: summed notes across ALL stages + LAST stage #TOTAL (explicit & auto).
        // Case A: Explicit last-stage TOTAL = 160 -> G = trunc((160-80)/16) = 5 -> 100/5 = 20 -> 2.0.
        // Stage 1 has 50 notes (per-stage ramp would be ~5.33!), Stage 2 has 950 notes (sum = 1000 -> ramp = 1.0).
        // NONSTOP base MUST be max(2.0, 1.0) = 2.0 even while playing Stage 1!
        {
            BMSModel ns1 = makeDenseModel(Mode.BEAT_7K, 50, 400.0, "ns1");
            BMSModel ns2 = makeDenseModel(Mode.BEAT_7K, 950, 160.0, "ns2");
            PlayerResource res = makeCourseResource(Mode.BEAT_7K, expert, new BMSModel[]{ns1, ns2},
                    new BMSPlayerRule.ChartParameters[]{
                            new BMSPlayerRule.ChartParameters(2, 400.0),
                            new BMSPlayerRule.ChartParameters(2, 160.0)},
                    HARD, true);
            AbstractGrooveGauge gNonstop = AbstractGrooveGauge.create(ns1, HARD, res, LunaticRave2);
            gNonstop.setValue(HARD, 80.0f);
            gNonstop.update(4); // MISS = -10 * b = -10 * 2.0 = -20.0 -> 60.0!
            checkFloat(60.0f, gNonstop.getValue(), "NONSTOP HARD uses summed notes (1000) + last TOTAL (160) -> b=2.0");

            // Compare with EXPERT (non-NONSTOP) on same ns1: per-stage 50 notes + TOTAL 400 -> ramp = 6 - (50-45)/15 = 5.6667!
            res.setLr2NonstopCourse(false);
            AbstractGrooveGauge gExpert = AbstractGrooveGauge.create(ns1, HARD, res, LunaticRave2);
            gExpert.setValue(HARD, 80.0f);
            gExpert.update(4);
            double expectedExpertDrain = 10.0 * (6.0 - 5.0 / 15.0); // 56.6667 -> 23.3333
            checkFloat((float) (80.0 - expectedExpertDrain), gExpert.getValue(),
                    "EXPERT HARD uses per-stage notes (50) + stage TOTAL (400)");
        }

        // Case B: NONSTOP with missing last-stage TOTAL (0.0) -> auto-TOTAL from SUMMED notes (not per-stage!).
        // Stage 1: 100 notes, Stage 2: 100 notes -> sum = 200 -> defaultTotal(200) = trunc(0.8*(200+40)) = 192
        // -> G = trunc((192-80)/16) = 7 -> 100/7 = 14.2857 -> 1.42857; ramp(200) = 4 - (200-125)/125 = 3.4.
        // base = max(1.42857, 3.4) = 3.4! (Per-stage 100 notes would give ramp(100) = 5 - 40/65 = 4.3846!)
        {
            BMSModel ns1 = makeDenseModel(Mode.BEAT_7K, 100, 400.0, "nsA");
            BMSModel ns2 = makeDenseModel(Mode.BEAT_7K, 100, 0.0, "nsB");
            PlayerResource res = makeCourseResource(Mode.BEAT_7K, expert, new BMSModel[]{ns1, ns2},
                    new BMSPlayerRule.ChartParameters[]{
                            new BMSPlayerRule.ChartParameters(2, 400.0),
                            new BMSPlayerRule.ChartParameters(2, 0.0)},
                    EXHARD, true);
            AbstractGrooveGauge g = AbstractGrooveGauge.create(ns1, EXHARD, res, LunaticRave2);
            g.setValue(EXHARD, 90.0f);
            g.update(4); // EXHARD MISS = -20 * 3.4 = -68.0 -> 22.0
            checkFloat(22.0f, g.getValue(), "NONSTOP EXHARD missing last TOTAL uses auto-TOTAL(sum=200) -> b=3.4");
            // Non-GRADE NONSTOP EXHARD GOOD is +0.05
            g.setValue(EXHARD, 50.0f);
            g.update(2);
            checkFloat(50.05f, g.getValue(), "NONSTOP EXHARD GOOD +0.05");
        }
    }

    // =========================================================================
    // Section 2: LR2 POOR BGA (#BMP00 default, ch06 00 skip, battle, standard isolation)
    // =========================================================================
    private static void testSection2Lr2PoorBgaParityAndStandardPreservation() throws Exception {
        // 2a) BMSDecoder #BMP00 extraction across all edge cases.
        check(decodeAndExtractBmp00("#BPM 120\n#BMP00 poor.bmp\n#BMP01 base.bmp\n#00104:01\n") == 0,
                "CHART_A bmp00Id == 0");
        check(decodeAndExtractBmp00("#BPM 120\n#BMP01 base.bmp\n#00104:01\n") == -1,
                "CHART_C_NO_BMP00 bmp00Id == -1");
        check(decodeAndExtractBmp00("#BPM 120\n#BMP01 base.bmp\n#BMP00 poor.bmp\n#00104:01\n") == 1,
                "CHART_D_BMP00_LATE bmp00Id == 1");
        check(decodeAndExtractBmp00("#BPM 120\n#BMP01 same.bmp\n#BMP00 same.bmp\n#BMP02 same.bmp\n") == 1,
                "DUP_SAME_FILE bmp00Id == 1");
        check(decodeAndExtractBmp00("#BPM 120\n#BMP00 first.bmp\n#BMP01 base.bmp\n#BMP00 second.bmp\n") == 2,
                "OVERWRITE_BMP00 bmp00Id == 2");
        check(decodeAndExtractBmp00("#BPM 120\n#BMP00 \n#BMP01 base.bmp\n") == -1,
                "BMP00_EMPTY bmp00Id == -1");

        // 2b) Pure LunaticRave2PoorBga.resolvePoorBgaId matching otoge-core/src/bga_poor.rs tests A/B/C/battle/tie.
        final String chartA = "#BPM 120\n#BMP00 poor.bmp\n#BMP01 base.bmp\n#00104:01\n";
        final String chartB = "#BPM 120\n#BMP00 poor.bmp\n#BMP01 base.bmp\n#BMP02 other.bmp\n#00104:01\n#00406:02\n#00606:00\n";
        {
            BMSDecoder decA = new BMSDecoder();
            BMSModel mA = decA.decode(chartA.getBytes(StandardCharsets.UTF_8), false, null);
            int bmp00A = LunaticRave2PoorBga.extractBmp00BgaId(decA);
            check(bmp00A == 0, "chartA bmp00=0");
            for (long now : new long[]{-1, 0, 2000, 100_000}) {
                check(LunaticRave2PoorBga.resolvePoorBgaId(mA.getAllTimeLines(), now, bmp00A, true, false) == 0,
                        "chartA loaded non-battle -> 0 at " + now);
                check(LunaticRave2PoorBga.resolvePoorBgaId(mA.getAllTimeLines(), now, bmp00A, false, false) == -1,
                        "chartA unloaded -> -1 at " + now);
                check(LunaticRave2PoorBga.resolvePoorBgaId(mA.getAllTimeLines(), now, bmp00A, true, true) == -1,
                        "chartA battle -> -1 at " + now);
            }

            BMSDecoder decB = new BMSDecoder();
            BMSModel mB = decB.decode(chartB.getBytes(StandardCharsets.UTF_8), false, null);
            int bmp00B = LunaticRave2PoorBga.extractBmp00BgaId(decB);
            check(bmp00B == 0, "chartB bmp00=0");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 0, bmp00B, true, false) == 0, "chartB t=0 -> 0");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 7999, bmp00B, true, false) == 0, "chartB t=7999 -> 0");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 8000, bmp00B, true, false) == 2, "chartB t=8000 -> 2");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 12000, bmp00B, true, false) == 2, "chartB t=12000 (00) stays 2");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 50000, bmp00B, true, false) == 2, "chartB t=50000 stays 2");
            // Unloaded #BMP00 and Battle both yield -1 before 8000 and 2 from 8000 onward (including after 12000 00).
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 7999, bmp00B, false, false) == -1, "chartB unloaded t=7999 -> -1");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 12000, bmp00B, false, false) == 2, "chartB unloaded t=12000 -> 2");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 7999, bmp00B, true, true) == -1, "chartB battle t=7999 -> -1");
            check(LunaticRave2PoorBga.resolvePoorBgaId(mB.getAllTimeLines(), 12000, bmp00B, true, true) == 2, "chartB battle t=12000 -> 2");

            // Equal-time later entry wins (otoge-core [INFERENCE] tie rule).
            TimeLine tlTie = new TimeLine(0, 20_000L, 8);
            tlTie.setEventlayer(new Layer[]{
                    new Layer(new Layer.Event(Layer.EventType.MISS, 1),
                            new Layer.Sequence[][]{{new Layer.Sequence(0, 7), new Layer.Sequence(0, Integer.MIN_VALUE)}}),
                    new Layer(new Layer.Event(Layer.EventType.MISS, 1),
                            new Layer.Sequence[][]{{new Layer.Sequence(0, 8), new Layer.Sequence(0, Integer.MIN_VALUE)}}),
            });
            TimeLine tlZero = new TimeLine(0, 40_000L, 8);
            tlZero.setEventlayer(new Layer[]{
                    new Layer(new Layer.Event(Layer.EventType.MISS, 1),
                            new Layer.Sequence[][]{{new Layer.Sequence(0, 0), new Layer.Sequence(0, Integer.MIN_VALUE)}}),
            });
            TimeLine[] tieTls = new TimeLine[]{tlTie, tlZero};
            check(LunaticRave2PoorBga.resolvePoorBgaId(tieTls, 19, 0, true, false) == 0, "before tie -> bmp00");
            check(LunaticRave2PoorBga.resolvePoorBgaId(tieTls, 20, 0, true, false) == 8, "equal-time later entry wins -> 8");
            check(LunaticRave2PoorBga.resolvePoorBgaId(tieTls, 45, 0, true, false) == 8, "later 00 skipped -> stays 8");
        }

        // 2c) Real BGAProcessor runtime verification (headless via Unsafe/field setup, zero GL textures needed).
        {
            BMSDecoder decB = new BMSDecoder();
            BMSModel mB = decB.decode(chartB.getBytes(StandardCharsets.UTF_8), false, null);
            int bmp00B = LunaticRave2PoorBga.extractBmp00BgaId(decB);

            // Standard beatoraja rule (lr2PoorBgaEnabled=false): NO #BMP00 default before 8000, and 12000 resets to 0!
            BGAProcessor std = makeHeadlessBgaProcessor(mB, new int[]{0, 1, 2});
            std.configureLr2PoorBga(false, bmp00B, false);
            std.prepare(null);
            check(std.getActiveMissLayerId() == -1, "Standard rule has no #BMP00 default at init");
            std.prepareBGA(2000);
            check(std.getActiveMissLayerId() == -1, "Standard rule stays -1 at t=2000");
            std.prepareBGA(8000);
            check(std.getActiveMissLayerId() == 2, "Standard rule sets 2 at t=8000");
            std.prepareBGA(12000);
            check(std.getActiveMissLayerId() == 0, "Standard rule legacy behavior resets to 0 at t=12000");

            // LR2 rule, #BMP00 loaded, non-battle: default 0 -> 2 at t=8000 -> stays 2 at t=12000!
            BGAProcessor lr2Loaded = makeHeadlessBgaProcessor(mB, new int[]{0, 1, 2});
            lr2Loaded.configureLr2PoorBga(true, bmp00B, false);
            lr2Loaded.prepare(null);
            check(lr2Loaded.getActiveMissLayerId() == 0, "LR2 loaded non-battle defaults to #BMP00 (0)");
            lr2Loaded.prepareBGA(2000);
            check(lr2Loaded.getActiveMissLayerId() == 0, "LR2 loaded non-battle keeps 0 at t=2000");
            lr2Loaded.prepareBGA(8000);
            check(lr2Loaded.getActiveMissLayerId() == 2, "LR2 switches to 2 at t=8000");
            lr2Loaded.prepareBGA(12000);
            check(lr2Loaded.getActiveMissLayerId() == 2, "LR2 skips ch06 00 at t=12000 (stays 2)");

            // LR2 rule, #BMP00 NOT loaded (slot 0 absent from cache/movies): -1 -> 2 -> stays 2!
            BGAProcessor lr2Unloaded = makeHeadlessBgaProcessor(mB, new int[]{1, 2});
            lr2Unloaded.configureLr2PoorBga(true, bmp00B, false);
            lr2Unloaded.prepare(null);
            check(lr2Unloaded.getActiveMissLayerId() == -1, "LR2 unloaded #BMP00 starts at -1");
            lr2Unloaded.prepareBGA(2000);
            check(lr2Unloaded.getActiveMissLayerId() == -1, "LR2 unloaded stays -1 at t=2000");
            lr2Unloaded.prepareBGA(8000);
            check(lr2Unloaded.getActiveMissLayerId() == 2, "LR2 unloaded switches to 2 at t=8000");
            lr2Unloaded.prepareBGA(12000);
            check(lr2Unloaded.getActiveMissLayerId() == 2, "LR2 unloaded skips ch06 00 at t=12000");

            // LR2 rule, Battle mode (#BMP00 loaded): NO default (-1) -> 2 -> stays 2!
            BGAProcessor lr2Battle = makeHeadlessBgaProcessor(mB, new int[]{0, 1, 2});
            lr2Battle.configureLr2PoorBga(true, bmp00B, true);
            lr2Battle.prepare(null);
            check(lr2Battle.getActiveMissLayerId() == -1, "LR2 battle has NO #BMP00 default");
            lr2Battle.prepareBGA(8000);
            check(lr2Battle.getActiveMissLayerId() == 2, "LR2 battle switches to 2 at t=8000");
            lr2Battle.prepareBGA(12000);
            check(lr2Battle.getActiveMissLayerId() == 2, "LR2 battle skips ch06 00 at t=12000");

            // LR2 rule, ch06 event at t=0 (#00006:02) triggers immediately at prepareBGA(0)!
            BMSDecoder decZero = new BMSDecoder();
            BMSModel mZero = decZero.decode("#BPM 120\n#BMP00 poor.bmp\n#BMP01 base.bmp\n#BMP02 zero.bmp\n#00006:02\n"
                    .getBytes(StandardCharsets.UTF_8), false, null);
            BGAProcessor lr2Zero = makeHeadlessBgaProcessor(mZero, new int[]{0, 1, 2});
            lr2Zero.configureLr2PoorBga(true, LunaticRave2PoorBga.extractBmp00BgaId(decZero), false);
            lr2Zero.prepare(null);
            lr2Zero.prepareBGA(0);
            check(lr2Zero.getActiveMissLayerId() == 2, "LR2 t=0 ch06 event triggers at prepareBGA(0)");

            // PlayerResource.loadBMSModel captures lr2Bmp00BgaId when forPlay=true.
            Path tmpDir = Files.createTempDirectory("phase7g8-bmp00-");
            try {
                Path bmsPath = tmpDir.resolve("late_bmp00.bms");
                Files.writeString(bmsPath, "#PLAYER 1\n#BPM 120\n#BMP01 base.bmp\n#BMP00 poor.bmp\n#00111:01\n#00104:01\n",
                        StandardCharsets.UTF_8);
                PlayerResource pr = allocate(PlayerResource.class);
                set(pr, PlayerResource.class, "pconfig", new PlayerConfig());
                set(pr, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
                var loadMethod = PlayerResource.class.getDeclaredMethod("loadBMSModel", ChartInformation.class, boolean.class);
                loadMethod.setAccessible(true);
                loadMethod.invoke(pr, new ChartInformation(bmsPath, 0, null), true);
                check(pr.getLr2Bmp00BgaId() == 1, "PlayerResource captures late #BMP00 slot index 1");
            } finally {
                Files.walk(tmpDir).sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    // =========================================================================
    // Section 3: Native .lr2rep 12-byte LE Codec & Isolated ReplayData Bridge
    // =========================================================================
    private static void testSection3NativeLr2RepCodecAndBridge() throws Exception {
        // 3a) Basic round-trip & op classification (mirrors otoge-core/src/replay/tests.rs::ms3_roundtrip_and_classes).
        {
            List<LunaticRave2ReplayCodec.Record> recs = List.of(
                    rec(0, 103, 2),     // t=0 header: arrange
                    rec(0, 200, 15547), // seed
                    rec(100, 1, 1),     // input press
                    rec(250, 1, 0),     // input release
                    rec(250, 210, 5),   // judge PG
                    rec(300, 214, 12)   // mine damage
            );
            byte[] bytes = LunaticRave2ReplayCodec.encode(recs);
            check(bytes.length == 72, "6 records = 72 bytes");
            var decoded = LunaticRave2ReplayCodec.decode(bytes);
            check(decoded.records().equals(recs), "records round-trip equal");
            check(Arrays.equals(decoded.inputIndices(), new int[]{2, 3}), "inputs=[2,3]");
            check(Arrays.equals(decoded.headerIndices(), new int[]{0}), "header=[0]");
            check(Arrays.equals(decoded.judgeTruth(), new int[]{5}), "judgeTruth=[5]");
            check(Arrays.equals(decoded.mineTruthIndices(), new int[]{5}), "mineTruth=[5]");
            check(decoded.hasSeed() && decoded.seed() == 15547, "seed=15547");
            check(Arrays.equals(LunaticRave2ReplayCodec.encode(decoded.records()), bytes), "byte-identical re-encode");
        }

        // 3b) Unclassified body-position ops 218..255 land in header; seed excluded from header.
        {
            List<LunaticRave2ReplayCodec.Record> recs = List.of(
                    rec(0, 103, 2),
                    rec(0, 200, 7),
                    rec(0, 104, 1),
                    rec(10, 3, 1),
                    rec(20, 230, 9),
                    rec(20, 211, 3),
                    rec(25, 216, 4),
                    rec(30, 231, 1),
                    rec(40, 3, 0)
            );
            var decoded = LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(recs));
            check(Arrays.equals(decoded.inputIndices(), new int[]{3, 8}), "inputs=[3,8]");
            check(Arrays.equals(decoded.headerIndices(), new int[]{0, 2, 4, 7}), "header=[0,2,4,7]");
            check(Arrays.equals(decoded.mineTruthIndices(), new int[]{6}), "mineTruth=[6]");
            check(Arrays.equals(decoded.judgeTruth(), new int[]{3}), "judgeTruth=[3]");
            check(decoded.hasSeed() && decoded.seed() == 7, "seed=7");
        }

        // 3c) Late GAS op 101 / 151 gauge changes & late 40..92 effector FX rows.
        {
            List<LunaticRave2ReplayCodec.Record> recs = List.of(
                    rec(0, 101, 1),    // 0 t=0 HARD
                    rec(0, 151, 0),    // 1 t=0 2P NORMAL
                    rec(0, 41, 2),     // 2 t=0 FX
                    rec(0, 200, 99),   // 3 seed
                    rec(500, 3, 1),    // 4 input
                    rec(500, 101, 3),  // 5 late GAS -> EASY
                    rec(500, 210, 1),  // 6 judge
                    rec(700, 41, 4),   // 7 late FX
                    rec(700, 92, 0),   // 8 late FX upper bound
                    rec(900, 151, 5),  // 9 late 2P gauge upper bound
                    rec(900, 212, 4)   // 10 judge
            );
            byte[] bytes = LunaticRave2ReplayCodec.encode(recs);
            var decoded = LunaticRave2ReplayCodec.decode(bytes);
            check(Arrays.equals(decoded.headerIndices(), new int[]{0, 1, 2}), "t=0 header=[0,1,2]");
            check(Arrays.equals(decoded.gaugeChangeIndices(), new int[]{5, 9}), "gaugeChanges=[5,9]");
            check(Arrays.equals(decoded.lateFxIndices(), new int[]{7, 8}), "lateFx=[7,8]");
            check(Arrays.equals(decoded.inputIndices(), new int[]{4}), "inputs=[4]");
            check(Arrays.equals(decoded.judgeTruth(), new int[]{1, 4}), "judgeTruth=[1,4]");
            check(Arrays.equals(LunaticRave2ReplayCodec.encode(decoded.records()), bytes), "exact re-encode");

            // op 101 after body at t=0 is also late (lands in gaugeChanges, not header).
            var lateAtZero = LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(
                    List.of(rec(0, 101, 1), rec(0, 3, 1), rec(0, 101, 3))));
            check(Arrays.equals(lateAtZero.headerIndices(), new int[]{0}), "t=0 pre-body in header");
            check(Arrays.equals(lateAtZero.gaugeChangeIndices(), new int[]{2}), "t=0 post-body in gaugeChanges");
        }

        // 3d) Empty file is valid (0 records).
        check(LunaticRave2ReplayCodec.decode(new byte[0]).records().isEmpty(), "empty .lr2rep valid");

        // 3e) Every malformed/hostile input rejection matches otoge-core/src/replay/ms3.rs.
        expectReject(null, "null bytes");
        expectReject(new byte[13], "non-multiple-of-12");
        expectReject(new byte[LunaticRave2ReplayCodec.MAX_BYTES + 12], "exceeds 16 MiB cap");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(-1, 1, 1))), "negative timestamp");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(10, 1, 1), rec(5, 1, 0))), "decreasing timestamp");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 200, 1), rec(0, 200, 2))), "duplicate seed at t=0");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 200, 1), rec(10, 200, 2))), "late seed at t>0");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 210, 6))), "judge grade > 5");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 210, -1))), "judge grade < 0");
        expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 214, -1))), "negative mine damage");
        for (int[] badGauge : new int[][]{{101, 6}, {101, -1}, {151, 6}, {101, Integer.MAX_VALUE}}) {
            expectReject(LunaticRave2ReplayCodec.encode(List.of(
                    rec(0, badGauge[0], 1), rec(10, 3, 1), rec(10, badGauge[0], badGauge[1]))),
                    "out-of-range late gauge " + badGauge[0] + "=" + badGauge[1]);
        }
        int[] refusedLateOps = {93, 99, 100, 102, 103, 104, 105, 106, 107, 108, 120, 149,
                150, 152, 153, 154, 155, 156, 157, 158, 199, 200, 201, 205, 209};
        for (int op : refusedLateOps) {
            expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 3, 1), rec(10, op, 1))),
                    "refused late op " + op + " at t>0");
            expectReject(LunaticRave2ReplayCodec.encode(List.of(rec(0, 3, 1), rec(0, op, 1))),
                    "refused late op " + op + " after body at t=0");
            if (op != 200) {
                LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(List.of(rec(0, op, 1), rec(5, 3, 1))));
            }
        }
        // High bits in opWord are masked via & 0xFF (op() == opWord & 0xFF).
        var highBits = LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(
                List.of(rec(0, 0x1000 | 200, 12345), rec(50, 0x0500 | 2, 1))));
        check(highBits.hasSeed() && highBits.seed() == 12345 && highBits.inputRecords().size() == 1
                && highBits.inputRecords().get(0).op() == 2, "opWord low-byte masking");

        // 3f) Isolated ReplayData bridge: ReplayData.mode == lnmode (0/1/2), verified op<40 -> LaneProperty keycodes,
        //     and unmapped/2P/DP slots dropped from playable keylog while retained in decoded.inputRecords().
        {
            List<LunaticRave2ReplayCodec.Record> recs = List.of(
                    rec(0, 101, 1),           // HARD
                    rec(0, 151, 3),           // 2P EASY
                    rec(0, 103, 2),           // RANDOM
                    rec(0, 200, -1),          // unsigned 0xFFFFFFFF (4294967295)
                    rec(125, 1, 1),           // 7K key 1 -> keycode 0
                    rec(150, 0, 1),           // 7K scratch CW -> keycode 7
                    rec(175, 10, 1),          // 7K scratch CCW -> keycode 8
                    rec(200, 21, 1),          // 2P op -> unmapped for 7K (kept in raw inputRecords, omitted from keylog)
                    rec(240, 1, 0)            // release key 1 -> keycode 0
            );
            var decoded = LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(recs));
            check(decoded.inputRecords().size() == 5, "raw decoded preserves all 5 op<40 records");
            check(LunaticRave2ReplayCodec.countUnmappedInputs(decoded, Mode.BEAT_7K) == 1, "1 unmapped 2P op for BEAT_7K");
            check(LunaticRave2ReplayCodec.countUnmappedInputs(decoded, Mode.BEAT_14K) == 5, "DP unverified ops not fabricated");

            ReplayData rd = LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K);
            check(rd.mode == bms.model.BMSModel.LNTYPE_LONGNOTE, "2-arg toReplayData defaults ReplayData.mode (lnmode) to 0");
            check(SecondaryScoringRule.LR2.id().equals(rd.primaryScoringRuleId), "ReplayData primaryScoringRuleId=lr2");
            check(rd.scoringRuleVersion == 1, "ReplayData scoringRuleVersion=1");
            check(LR2Random.ALGORITHM_LR2_MT19937.equals(rd.randomAlgorithm), "ReplayData randomAlgorithm=lr2_mt19937");
            check(rd.gauge == HARD && rd.gauge2P == EASY, "ReplayData gauge=HARD, gauge2P=EASY");
            check(rd.randomoption == 2, "ReplayData randomoption=2");
            check(rd.randomoptionseed == 4_294_967_295L, "ReplayData unsigned 32-bit seed preserved");
            check(rd.keylog.length == 4
                            && rd.keylog[0].getTime() == 125_000L && rd.keylog[0].getKeycode() == 0 && rd.keylog[0].isPressed()
                            && rd.keylog[1].getTime() == 150_000L && rd.keylog[1].getKeycode() == 7 && rd.keylog[1].isPressed()
                            && rd.keylog[2].getTime() == 175_000L && rd.keylog[2].getKeycode() == 8 && rd.keylog[2].isPressed()
                            && rd.keylog[3].getTime() == 240_000L && rd.keylog[3].getKeycode() == 0 && !rd.keylog[3].isPressed(),
                    "ReplayData 7K keycode mapping (1->0, 0->7, 10->8, 21 omitted)");
            check(rd.validate(), "Converted ReplayData passes validate()");
            check(PrimaryScoringSelection.isReplaySupported(rd), "Converted ReplayData is supported");

            // Explicit lnmode overload (0/1/2) & invalid fallback to 0.
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K, 1).mode == 1, "explicit lnmode=1");
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K, 2).mode == 2, "explicit lnmode=2");
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K, 7).mode == 0, "out-of-range lnmode defaults to 0");

            // Explicit ScratchSide.RIGHT un-swapping for 7K (lr2rep_format.md §5: 1..5 -> 3..7, 6..7 -> 1..2; 0->7, 10->8)
            // and unknown (null) scratchSide refusal so right-scratch files are never silently misplayed as left-scratch.
            check(LunaticRave2ReplayCodec.mapInputOpToKeycode(1, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 2
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(5, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 6
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(6, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 0
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(7, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 1
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(0, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 7
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(10, Mode.BEAT_7K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == 8,
                    "BEAT_7K RIGHT scratchSide un-swap");
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K, 0, LunaticRave2ReplayCodec.ScratchSide.RIGHT)
                    .keylog[0].getKeycode() == 2, "toReplayData RIGHT maps op=1 -> keycode 2");
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_7K, 0, null).keylog.length == 0
                    && LunaticRave2ReplayCodec.countUnmappedInputs(decoded, Mode.BEAT_7K, null) == 5,
                    "unknown (null) scratchSide omits 7K inputs instead of guessing");

            // 5K & 9K verified keycode boundaries (5K RIGHT unverified -> -1; 9K has no turntable).
            check(LunaticRave2ReplayCodec.mapInputOpToKeycode(0, Mode.BEAT_5K) == 5
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(10, Mode.BEAT_5K) == 6
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(5, Mode.BEAT_5K) == 4
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(6, Mode.BEAT_5K) == -1
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(1, Mode.BEAT_5K, LunaticRave2ReplayCodec.ScratchSide.RIGHT) == -1,
                    "BEAT_5K keycode mapping");
            check(LunaticRave2ReplayCodec.mapInputOpToKeycode(1, Mode.POPN_9K) == 0
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(9, Mode.POPN_9K) == 8
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(0, Mode.POPN_9K) == -1
                    && LunaticRave2ReplayCodec.mapInputOpToKeycode(10, Mode.POPN_9K) == -1, "POPN_9K keycode mapping");
            check(LunaticRave2ReplayCodec.toReplayData(decoded, Mode.BEAT_14K).keylog.length == 0,
                    "BEAT_14K omits unverified ops instead of fabricating keylog");

            // Press semantics strictly value == 1 (value 0 and non-1 values are not presses).
            var nonOne = LunaticRave2ReplayCodec.decode(LunaticRave2ReplayCodec.encode(
                    List.of(rec(10, 1, 1), rec(20, 1, 0), rec(30, 1, 2))));
            ReplayData rdNonOne = LunaticRave2ReplayCodec.toReplayData(nonOne, Mode.BEAT_7K);
            check(rdNonOne.keylog[0].isPressed() && !rdNonOne.keylog[1].isPressed() && !rdNonOne.keylog[2].isPressed(),
                    "press strictly requires value == 1");
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static LunaticRave2ReplayCodec.Record rec(int timeMs, int opWord, int value) {
        return new LunaticRave2ReplayCodec.Record(timeMs, opWord, value);
    }

    private static void expectReject(byte[] bytes, String label) {
        try {
            LunaticRave2ReplayCodec.decode(bytes);
            throw new AssertionError("Expected ReplayFormatException for " + label);
        } catch (LunaticRave2ReplayCodec.ReplayFormatException expected) {
            // Expected.
        }
    }

    private static int decodeAndExtractBmp00(String bmsText) {
        BMSDecoder dec = new BMSDecoder();
        dec.decode(bmsText.getBytes(StandardCharsets.UTF_8), false, null);
        return LunaticRave2PoorBga.extractBmp00BgaId(dec);
    }

    private static final class HeadlessBGImageProcessor extends BGImageProcessor {
        HeadlessBGImageProcessor() {
            super(8, 1);
        }

        @Override
        public void prepare(TimeLine[] timelines) {
            // Headless test stub: skip OpenGL Texture allocation while preserving real bgamap/hasImage checks.
        }
    }

    private static BGAProcessor makeHeadlessBgaProcessor(BMSModel model, int[] loadedImageSlots) throws Exception {
        BGAProcessor bga = allocate(BGAProcessor.class);
        BGImageProcessor imgProc = allocate(HeadlessBGImageProcessor.class);
        Pixmap[] bgamap = new Pixmap[Math.max(16, model.getBgaList().length + 1)];
        Pixmap dummy = allocate(Pixmap.class);
        for (int slot : loadedImageSlots) {
            bgamap[slot] = dummy;
        }
        set(imgProc, BGImageProcessor.class, "bgamap", bgamap);
        set(imgProc, BGImageProcessor.class, "bgacache", new com.badlogic.gdx.graphics.Texture[8]);
        set(imgProc, BGImageProcessor.class, "bgacacheid", new int[8]);
        set(bga, BGAProcessor.class, "cache", imgProc);
        set(bga, BGAProcessor.class, "movies", new bms.player.beatoraja.video.VideoProcessor[Math.max(16, model.getBgaList().length + 1)]);
        set(bga, BGAProcessor.class, "progress", 1.0f);

        Array<TimeLine> tls = new Array<>();
        for (TimeLine tl : model.getAllTimeLines()) {
            if (tl.getBGA() != -1 || tl.getLayer() != -1 || tl.getEventlayer().length > 0) {
                tls.add(tl);
            }
        }
        set(bga, BGAProcessor.class, "timelines", tls.toArray(TimeLine.class));
        return bga;
    }

    private static BMSModel makeDenseModel(Mode mode, int notes, double total, String tag) {
        BMSModel m = new BMSModel();
        m.setMode(mode);
        m.setTitle("Course_" + tag);
        m.setSHA256(String.format("%064x", tag.hashCode() & 0x7FFFFFFFL));
        m.setTotal(total);
        m.setTotalType(BMSModel.TotalType.BMS);
        m.setJudgerank(2);
        m.setJudgerankType(BMSModel.JudgeRankType.BMS_RANK);
        TimeLine[] tls = new TimeLine[notes];
        for (int i = 0; i < notes; i++) {
            tls[i] = new TimeLine(i * 0.25, (i + 1) * 100_000L, mode.key);
            tls[i].setNote(0, new NormalNote(1));
        }
        m.setAllTimeLine(tls);
        return m;
    }

    private static CourseData makeCourse(String name, CourseDataConstraint[] constraints) {
        CourseData cd = new CourseData();
        cd.setName(name);
        cd.setConstraint(constraints);
        return cd;
    }

    private static PlayerResource makeCourseResource(Mode mode, CourseData course, BMSModel[] models,
            BMSPlayerRule.ChartParameters[] stageParams, int gauge, boolean nonstop) throws Exception {
        PlayerConfig pc = new PlayerConfig();
        pc.setLr2Mode(true);
        pc.setGauge(gauge);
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
        res.setLr2NonstopCourse(nonstop);
        return res;
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        return (T) ((sun.misc.Unsafe) unsafeField.get(null)).allocateInstance(type);
    }

    private static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void check(boolean condition, String msg) {
        if (!condition) {
            throw new AssertionError(msg);
        }
    }

    private static void checkFloat(float expected, float actual, String msg) {
        if (Math.abs(expected - actual) > FEPS) {
            throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
        }
    }

    private static void checkVec(double[] expected, double[] actual, String msg) {
        if (actual == null || actual.length != expected.length) {
            throw new AssertionError(msg + ": expected " + Arrays.toString(expected) + ", got " + Arrays.toString(actual));
        }
        for (int i = 0; i < expected.length; i++) {
            if (Math.abs(expected[i] - actual[i]) > DEPS) {
                throw new AssertionError(msg + " [" + i + "]: expected " + expected[i] + ", got " + actual[i]
                        + " (full=" + Arrays.toString(actual) + ")");
            }
        }
    }
}
