package bms.player.beatoraja.play;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.ChartInformation;
import bms.model.LongNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlayDataAccessor.ScoreAttempt;
import bms.player.beatoraja.PlayDataAccessor.ScoreOutcome;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.TestFiles;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.select.PrimaryScoreDataCache;
import bms.player.beatoraja.song.SongData;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static bms.player.beatoraja.PlayerConfig.GAUGEAUTOSHIFT_BESTCLEAR;
import static bms.player.beatoraja.PlayerConfig.GAUGEAUTOSHIFT_NONE;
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
import static bms.player.beatoraja.play.BMSPlayerRule.Beatoraja_7;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.4 (T809) headless parity tests for single-song LR2 EXHARD gauge across all 5 LR2 modes:
 * 1) Gauge math (2x HARD drains, identical recovery, no <32% guts, strict <2% floor, raw mines, isolation);
 * 2) Eligibility across 5K/7K/9K/10K/14K, POPN_9K vs POPN_5K disambiguation, auto-shift, dual sync, & gauge graph;
 * 3) score_lr2.db persistence (ClearType.ExHard + SongTrophy.EXHARD) & replay compatibility.
 */
public final class Phase7G4Lr2ExHardGaugeTest {

    private static final double EPS = 1e-6;
    private static final float FEPS = 1e-4f;

    public static void main(String[] args) throws Exception {
        testSection1GaugeMathNoGutsFloorMinesAndIsolation();
        testSection2EligibilityPopnDisambiguationAutoShiftDualSyncAndGraph();
        testSection3PersistenceAndReplayCompatibility();
        System.out.println("Phase7G4Lr2ExHardGaugeTest passed (3/3 sections)");
    }

    // =========================================================================
    // Section 1: Gauge Math, No Guts, <2% Floor, Raw Mines, Isolation
    // =========================================================================

    private static void testSection1GaugeMathNoGutsFloorMinesAndIsolation() throws Exception {
        // 1a) High-density charts (N=2000, TOTAL=300..600 -> b=1): +0.10/+0.10/+0.05, -12/-20/-4.
        for (double total : new double[]{300, 400, 500, 600}) {
            var rules = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, total), 2000);
            double[] hard = rules.gaugeChanges(HARD, 2000);
            double[] ex = rules.gaugeChanges(EXHARD, 2000);
            checkDouble(0.1, ex[0], "EXHARD PG recovery");
            checkDouble(0.1, ex[1], "EXHARD GR recovery");
            checkDouble(0.05, ex[2], "EXHARD GD recovery");
            checkDouble(-12.0, ex[3], "EXHARD BAD drain (b=1, TOTAL=" + total + ")");
            checkDouble(-20.0, ex[4], "EXHARD MISS drain (b=1, TOTAL=" + total + ")");
            checkDouble(-4.0, ex[5], "EXHARD EMPTY drain (b=1, TOTAL=" + total + ")");
            checkDouble(hard[3] * 2.0, ex[3], "EXHARD BAD == 2x HARD");
            checkDouble(hard[4] * 2.0, ex[4], "EXHARD MISS == 2x HARD");
            checkDouble(hard[5] * 2.0, ex[5], "EXHARD EMPTY == 2x HARD");
        }

        // 1b) Short charts & low/missing TOTAL: exact 2x HARD drains and identical recovery across every breakpoint.
        int[] noteCounts = {10, 20, 25, 30, 45, 60, 125, 250, 500, 999, 1000};
        double[] totals = {0, 100, 160, 200, 240, 350};
        for (double total : totals) {
            for (int notes : noteCounts) {
                var rules = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, total), notes);
                double[] hard = rules.gaugeChanges(HARD, notes);
                double[] ex = rules.gaugeChanges(EXHARD, notes);
                checkDouble(0.1, ex[0], "EXHARD PG N=" + notes + " T=" + total);
                checkDouble(0.1, ex[1], "EXHARD GR N=" + notes + " T=" + total);
                checkDouble(0.05, ex[2], "EXHARD GD N=" + notes + " T=" + total);
                checkDouble(hard[3] * 2.0, ex[3], "EXHARD BAD == 2x HARD (N=" + notes + ", T=" + total + ")");
                checkDouble(hard[4] * 2.0, ex[4], "EXHARD MISS == 2x HARD (N=" + notes + ", T=" + total + ")");
                checkDouble(hard[5] * 2.0, ex[5], "EXHARD EMPTY == 2x HARD (N=" + notes + ", T=" + total + ")");
            }
        }

        // 1c) NO <32% x0.6 guts on EXHARD at 32.0, 31.999, 31.5, 28.0, 20.0, 10.0; HARD keeps <32% x0.6!
        BMSModel denseModel = makeSimpleModel(Mode.BEAT_7K, 2000, 400);
        var denseRes = makeResource(Mode.BEAT_7K, 400.0);
        double[] startHps = {32.0, 31.999, 31.5, 28.0, 20.0, 10.0};
        int[] drainJudges = {3, 4, 5}; // BAD, MISS, EMPTY
        double[] exDrains = {12.0, 20.0, 4.0};
        double[] hardDrains = {6.0, 10.0, 2.0};
        for (double hp : startHps) {
            for (int idx = 0; idx < drainJudges.length; idx++) {
                int j = drainJudges[idx];
                var exGauge = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
                exGauge.setValue(EXHARD, (float) hp);
                exGauge.update(j);
                double expEx = Math.max(0.0, hp - exDrains[idx]);
                checkFloat((float) expEx, exGauge.getValue(),
                        "EXHARD has NO <32% guts at hp=" + hp + " judge=" + j);

                var hardGauge = AbstractGrooveGauge.create(denseModel, HARD, denseRes, LunaticRave2);
                hardGauge.setValue(HARD, (float) hp);
                hardGauge.update(j);
                double factor = hp < 32.0 ? 0.6 : 1.0;
                double expHard = Math.max(0.0, hp - hardDrains[idx] * factor);
                checkFloat((float) expHard, hardGauge.getValue(),
                        "HARD keeps <32% x0.6 guts at hp=" + hp + " judge=" + j);
            }
        }

        // 1d) Strict <2% death floor & recovery at 2.0 vs death at 1.999; 5 misses vs 12 on HARD.
        {
            for (int[] rec : new int[][]{{0, 210}, {1, 210}, {2, 205}}) {
                var g = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
                g.setValue(EXHARD, 2.0f);
                check(!g.isFailed() && g.isQualified(), "EXHARD at 2.0 is alive and qualified");
                g.update(rec[0]);
                checkFloat(rec[1] / 100f, g.getValue(), "EXHARD recovers from 2.0 on judge=" + rec[0]);
                check(!g.isFailed(), "EXHARD stays alive after recovery from 2.0");
            }
            var dead = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            dead.setValue(EXHARD, 1.999f);
            check(dead.isFailed() && !dead.isQualified(), "EXHARD at 1.999 is dead and not qualified");
            dead.update(0); // PG after death latches to 0.0
            checkFloat(0.0f, dead.getValue(), "EXHARD PG at 1.999 clamps to 0.0");

            var aliveMiss = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            aliveMiss.setValue(EXHARD, 22.0f);
            aliveMiss.update(4);
            checkFloat(2.0f, aliveMiss.getValue(), "EXHARD 22.0 - 20.0 == 2.0");
            check(!aliveMiss.isFailed(), "EXHARD 22.0 - 20.0 == 2.0 stays alive");

            var deadMiss = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            deadMiss.setValue(EXHARD, 21.999f);
            deadMiss.update(4);
            check(deadMiss.isFailed(), "EXHARD 21.999 - 20.0 == 1.999 is dead");

            // Consecutive misses from 100%: 5 on EXHARD vs 12 on HARD!
            var ex5 = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            int exMisses = 0;
            while (!ex5.isFailed() && exMisses < 20) {
                ex5.update(4);
                exMisses++;
            }
            check(exMisses == 5, "EXHARD fails on 5 consecutive misses from 100%, got " + exMisses);

            var hard12 = AbstractGrooveGauge.create(denseModel, HARD, denseRes, LunaticRave2);
            int hardMisses = 0;
            while (!hard12.isFailed() && hardMisses < 20) {
                hard12.update(4);
                hardMisses++;
            }
            check(hardMisses == 12, "HARD fails on 12 consecutive misses from 100%, got " + hardMisses);
        }

        // 1e) Raw mine damage: 12.0 - 10.0 = 2.0 alive vs 11.999 - 10.0 = 1.999 dead (PG -> 0.0).
        {
            var mineAlive = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            mineAlive.setValue(EXHARD, 12.0f);
            mineAlive.applyMine(10.0);
            checkFloat(2.0f, mineAlive.getValue(), "EXHARD mine 12.0 - 10.0 == 2.0");
            check(!mineAlive.isFailed(), "EXHARD mine landing at 2.0 stays alive");

            var mineDead = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, LunaticRave2);
            mineDead.setValue(EXHARD, 11.999f);
            mineDead.applyMine(10.0);
            check(mineDead.isFailed(), "EXHARD mine landing at 1.999 is dead");
            mineDead.update(0);
            checkFloat(0.0f, mineDead.getValue(), "EXHARD dead after mine latches to 0.0 on PG");
        }

        // 1f) Isolation: Beatoraja_7 EXHARD, GaugeProperty.EXHARD_LR2 / EXHARDCLASS_LR2, and LR2 NORMAL/EASY/HARD/HAZARD unchanged.
        {
            var stdEx = AbstractGrooveGauge.create(denseModel, EXHARD, denseRes, Beatoraja_7);
            stdEx.setValue(EXHARD, 50.0f);
            stdEx.update(4); // Beatoraja_7 EXHARD MISS = -16.0 (not -20.0)
            checkFloat(34.0f, stdEx.getValue(), "Beatoraja_7 EXHARD MISS remains -16.0");

            check(Arrays.equals(GaugeProperty.GaugeElementProperty.EXHARD_LR2.value,
                    new float[]{0.1f, 0.1f, 0.05f, -12.0f, -20.0f, -2.0f}),
                    "GaugeProperty.EXHARD_LR2 remains unchanged");
            check(Arrays.equals(GaugeProperty.GaugeElementProperty.EXHARDCLASS_LR2.value,
                    new float[]{0.10f, 0.10f, 0.05f, -12.0f, -20.0f, -2.0f}),
                    "GaugeProperty.EXHARDCLASS_LR2 remains unchanged");

            var rules = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 400), 2000);
            checkDouble(0.2, rules.gaugeChanges(NORMAL, 2000)[0], "LR2 NORMAL unchanged");
            checkDouble(0.24, rules.gaugeChanges(EASY, 2000)[0], "LR2 EASY unchanged");
            checkDouble(-10.0, rules.gaugeChanges(HARD, 2000)[4], "LR2 HARD unchanged");
            check(Arrays.equals(rules.gaugeChanges(HAZARD, 2000), new double[]{0, 0, 0, -100, -100, 0}),
                    "LR2 HAZARD uses OpenLR2 hazard gauge");
            check(rules.gaugeChanges(ASSISTEASY, 2000) == null, "LR2 ASSISTEASY remains standardGauge");
        }
    }

    // =========================================================================
    // Section 2: Eligibility, POPN_9K/POPN_5K Disambiguation, Auto-Shift, Dual Sync, Gauge Graph
    // =========================================================================

    private static void testSection2EligibilityPopnDisambiguationAutoShiftDualSyncAndGraph() throws Exception {
        // 2a) All 5 LR2 modes eligible on EXHARD; non-LR2 modes, ASSISTEASY, CN/HCN, .bmson, course, practice, KeyModeConvert fall back.
        for (Mode m : new Mode[]{Mode.BEAT_5K, Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_10K, Mode.BEAT_14K}) {
            BMSModel model = makeSimpleModel(m, 10, 300);
            var params = new BMSPlayerRule.ChartParameters(2, 300.0);
            check(BMSPlayerRule.select(LunaticRave2, model, m, BMSPlayerMode.PLAY, false, EXHARD, params) == LunaticRave2,
                    m + " eligible for LR2 EXHARD");
            check(BMSPlayerRule.select(LunaticRave2, model, m, BMSPlayerMode.PLAY, false, ASSISTEASY, params) != LunaticRave2,
                    m + " ASSISTEASY falls back");
        }
        for (Mode unsupported : new Mode[]{Mode.POPN_5K, Mode.KEYBOARD_24K, Mode.KEYBOARD_24K_DOUBLE}) {
            BMSModel model = makeSimpleModel(unsupported, 10, 300);
            var params = new BMSPlayerRule.ChartParameters(2, 300.0);
            check(BMSPlayerRule.select(LunaticRave2, model, unsupported, BMSPlayerMode.PLAY, false, EXHARD, params) != LunaticRave2,
                    unsupported + " falls back on EXHARD");
        }
        {
            BMSModel cn = makeCnModel(Mode.BEAT_7K);
            var params = new BMSPlayerRule.ChartParameters(2, 300.0);
            check(BMSPlayerRule.select(LunaticRave2, cn, Mode.BEAT_7K, BMSPlayerMode.PLAY, false, EXHARD, params) != LunaticRave2,
                    "CN chart falls back on EXHARD");
            BMSModel ok = makeSimpleModel(Mode.BEAT_7K, 10, 300);
            check(BMSPlayerRule.select(LunaticRave2, ok, Mode.BEAT_7K, BMSPlayerMode.PLAY, false, EXHARD, null) != LunaticRave2,
                    ".bmson (null ChartParameters) falls back on EXHARD");
            check(BMSPlayerRule.select(LunaticRave2, ok, Mode.BEAT_7K, BMSPlayerMode.PLAY, true, EXHARD, params) != LunaticRave2,
                    "course falls back on EXHARD");
            check(BMSPlayerRule.select(LunaticRave2, ok, Mode.BEAT_7K, BMSPlayerMode.PRACTICE, false, EXHARD, params) != LunaticRave2,
                    "practice falls back on EXHARD");
            var res = makeResource(Mode.BEAT_7K, 300.0);
            res.getPlayerConfig().setLr2Mode(true);
            res.getPlayerConfig().setGauge(EXHARD);
            res.getPlayerConfig().setKeyModeConvert(KeyModeConvert.SEVEN_TO_NINE.id());
            res.getPlayerConfig().setSevenToNinePattern(1);
            var kmcPreview = PrimaryScoringSelection.preview(res.getPlayerConfig(), ok);
            check(kmcPreview.effective() == SecondaryScoringRule.BEATORAJA, "KeyModeConvert preview falls back on EXHARD: " + kmcPreview);
            BMSModel converted = makeSimpleModel(Mode.POPN_9K, 10, 300);
            var kmcResolve = PrimaryScoringSelection.resolve(SecondaryScoringRule.LR2, converted, res, EXHARD);
            check(kmcResolve.effective() == SecondaryScoringRule.BEATORAJA, "KeyModeConvert resolve falls back on EXHARD: " + kmcResolve);
        }

        // 2b) PrimaryScoreDataCache.selectionFor: real 9key.pms AND indexed mode=9 -> LR2 for EASY/NORMAL/HARD/EXHARD/HAZARD,
        //     ASSISTEASY fallback; decoded POPN_5K AND .bmson mode=9 -> BEATORAJA fallback!
        Path tempDir = Files.createTempDirectory("phase7g4-cache-");
        PlayDataAccessor pda = null;
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(tempDir.toString());
            cfg.setPlayername("p1");
            Files.createDirectories(tempDir.resolve("p1"));
            pda = new PlayDataAccessor(cfg);
            PlayerConfig pc = new PlayerConfig();
            pc.setLr2Mode(true);
            var cache = new PrimaryScoreDataCache(pda, pc);

            // Real 9key.pms fixture
            Path pmsFile = tempDir.resolve("9key.pms");
            try (var in = Objects.requireNonNull(Phase7G4Lr2ExHardGaugeTest.class
                    .getResourceAsStream("/play/lunatic-rave2/9key.pms"))) {
                Files.write(pmsFile, in.readAllBytes());
            }
            BMSModel pms9Model = bms.model.ChartDecoder.getDecoder(pmsFile)
                    .decode(new ChartInformation(pmsFile, 0, new int[0]));
            check(pms9Model != null && pms9Model.getMode() == Mode.POPN_9K, "9key.pms decodes as POPN_9K");
            SongData real9kSong = new SongData(pms9Model, false);

            // Indexed SongData (mode=9, bmsModel=null, path="mock.pms")
            SongData indexed9kSong = new SongData();
            indexed9kSong.setSha256("9".repeat(64));
            indexed9kSong.setMode(Mode.POPN_9K.id); // 9 (shared id with POPN_5K!)
            indexed9kSong.setPath("mock.pms");

            for (SongData s : new SongData[]{real9kSong, indexed9kSong}) {
                String tag = s == real9kSong ? "real 9key.pms" : "indexed mode=9 mock.pms";
                for (int g : new int[]{EASY, NORMAL, HARD, EXHARD, HAZARD}) {
                    pc.setGauge(g);
                    cache.clear();
                    var sel = cache.selectionFor(s, 0);
                    check(sel.effective() == SecondaryScoringRule.LR2, tag + " gauge=" + g + " selects LR2: " + sel);
                }
                pc.setGauge(ASSISTEASY);
                cache.clear();
                var assistSel = cache.selectionFor(s, 0);
                check(assistSel.effective() == SecondaryScoringRule.BEATORAJA,
                        tag + " ASSISTEASY falls back: " + assistSel);
            }

            // Decoded POPN_5K SongData (bmsModel with Mode.POPN_5K) MUST fall back!
            BMSModel popn5kModel = makeSimpleModel(Mode.POPN_5K, 10, 300);
            SongData popn5kSong = new SongData(popn5kModel, false);
            pc.setGauge(EXHARD);
            cache.clear();
            check(cache.selectionFor(popn5kSong, 0).effective() == SecondaryScoringRule.BEATORAJA,
                    "decoded POPN_5K SongData falls back to BEATORAJA");

            // .bmson with mode=9 MUST fall back!
            SongData bmson9k = new SongData();
            bmson9k.setSha256("8".repeat(64));
            bmson9k.setMode(9);
            bmson9k.setPath("mock9k.bmson");
            cache.clear();
            check(cache.selectionFor(bmson9k, 0).effective() == SecondaryScoringRule.BEATORAJA,
                    ".bmson with mode=9 falls back to BEATORAJA");

            // Explicit non-9 song.getMode() (e.g., KEYBOARD_24K) MUST NOT be overridden by an attached BEAT_7K model!
            BMSModel model7k = makeSimpleModel(Mode.BEAT_7K, 10, 300);
            SongData override24k = new SongData(model7k, false);
            override24k.setMode(Mode.KEYBOARD_24K.id);
            cache.clear();
            check(cache.selectionFor(override24k, 0).effective() == SecondaryScoringRule.BEATORAJA,
                    "explicit KEYBOARD_24K song.getMode() must not be overridden by attached BEAT_7K model");
        } finally {
            if (pda != null) pda.close();
            TestFiles.deleteTree(tempDir);
        }

        // 2c) mapBeatorajaGauge: EXHARD -> EXHARD, ASSISTEASY -> EASY, others unchanged.
        check(LunaticRave2GrooveGauge.mapBeatorajaGauge(EXHARD) == EXHARD, "mapBeatorajaGauge(EXHARD) == EXHARD");
        check(LunaticRave2GrooveGauge.mapBeatorajaGauge(ASSISTEASY) == EASY, "mapBeatorajaGauge(ASSISTEASY) == EASY");
        for (int g : new int[]{EASY, NORMAL, HARD, HAZARD}) {
            check(LunaticRave2GrooveGauge.mapBeatorajaGauge(g) == g, "mapBeatorajaGauge(" + g + ") unchanged");
        }

        // 2d) Auto-shift (BESTCLEAR, SELECT_TO_UNDER, SURVIVAL_TO_GROOVE, NONE), 2.0 alive vs 1.99 shift, HARD start never shifts up to EXHARD.
        {
            BMSModel model = makeSimpleModel(Mode.BEAT_7K, 2000, 400);
            var res = makeResource(Mode.BEAT_7K, 400.0);

            // BESTCLEAR: HAZARD -> EXHARD (2.0 stays, 1.99 shifts) -> HARD -> NORMAL -> EASY
            PlayerConfig bestCfg = new PlayerConfig();
            bestCfg.setGauge(EXHARD);
            bestCfg.setGaugeAutoShift(GAUGEAUTOSHIFT_BESTCLEAR);
            bestCfg.setBottomShiftableGauge(ASSISTEASY);
            var gBest = AbstractGrooveGauge.create(model, EXHARD, res, LunaticRave2);
            gBest.setValue(HAZARD, 0f);
            gBest.setValue(EXHARD, 2.0f);
            check(!BMSPlayer.updateGaugeAutoShift(gBest, bestCfg, gBest.isFailed()) && gBest.getType() == EXHARD,
                    "BESTCLEAR keeps EXHARD at 2.0");
            gBest.setValue(EXHARD, 1.99f);
            check(!BMSPlayer.updateGaugeAutoShift(gBest, bestCfg, gBest.isFailed()) && gBest.getType() == HARD,
                    "BESTCLEAR shifts EXHARD(1.99) -> HARD");

            // SELECT_TO_UNDER from EXHARD: drops EXHARD -> HARD -> NORMAL -> EASY (never ASSISTEASY)
            PlayerConfig underCfg = new PlayerConfig();
            underCfg.setGauge(EXHARD);
            underCfg.setGaugeAutoShift(GAUGEAUTOSHIFT_SELECT_TO_UNDER);
            underCfg.setBottomShiftableGauge(ASSISTEASY);
            var gUnder = AbstractGrooveGauge.create(model, EXHARD, res, LunaticRave2);
            gUnder.setValue(EXHARD, 1.99f);
            check(!BMSPlayer.updateGaugeAutoShift(gUnder, underCfg, gUnder.isFailed()) && gUnder.getType() == HARD,
                    "SELECT_TO_UNDER from EXHARD shifts to HARD");

            // SELECT_TO_UNDER from HARD: NEVER shifts up to EXHARD even if EXHARD == 100!
            PlayerConfig hardStartCfg = new PlayerConfig();
            hardStartCfg.setGauge(HARD);
            hardStartCfg.setGaugeAutoShift(GAUGEAUTOSHIFT_SELECT_TO_UNDER);
            hardStartCfg.setBottomShiftableGauge(EASY);
            var gHardStart = AbstractGrooveGauge.create(model, HARD, res, LunaticRave2);
            gHardStart.setValue(EXHARD, 100f);
            gHardStart.setValue(HARD, 50f);
            check(!BMSPlayer.updateGaugeAutoShift(gHardStart, hardStartCfg, gHardStart.isFailed()) && gHardStart.getType() == HARD,
                    "HARD start never shifts up to EXHARD");

            // SURVIVAL_TO_GROOVE from EXHARD: shifts directly to NORMAL on failure
            PlayerConfig survCfg = new PlayerConfig();
            survCfg.setGauge(EXHARD);
            survCfg.setGaugeAutoShift(GAUGEAUTOSHIFT_SURVIVAL_TO_GROOVE);
            var gSurv = AbstractGrooveGauge.create(model, EXHARD, res, LunaticRave2);
            gSurv.setValue(EXHARD, 1.99f);
            check(!BMSPlayer.updateGaugeAutoShift(gSurv, survCfg, gSurv.isFailed()) && gSurv.getType() == NORMAL,
                    "SURVIVAL_TO_GROOVE from EXHARD shifts to NORMAL");

            // NONE from EXHARD: terminal failure at < 2%
            PlayerConfig noneCfg = new PlayerConfig();
            noneCfg.setGauge(EXHARD);
            noneCfg.setGaugeAutoShift(GAUGEAUTOSHIFT_NONE);
            var gNone = AbstractGrooveGauge.create(model, EXHARD, res, LunaticRave2);
            gNone.setValue(EXHARD, 1.99f);
            check(BMSPlayer.updateGaugeAutoShift(gNone, noneCfg, gNone.isFailed()),
                    "NONE on failed EXHARD returns terminal fail=true");
        }

        // 2e) Bidirectional SecondaryJudging (7K & 14K):
        //     Beatoraja EXHARD + sync -> LR2 EXHARD; LR2 EXHARD + sync -> Beatoraja EXHARD.
        for (Mode m : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
            BMSModel model = makeSimpleModel(m, 10, 300);
            var params = new BMSPlayerRule.ChartParameters(2, 300.0);

            // Beatoraja primary EXHARD + sync -> LR2 secondary EXHARD
            var stdFix = new KeyboardJudgeCompatibilityTest.Fixture(model, true, BMSPlayerRule.getBMSPlayerRule(m), params, EXHARD);
            stdFix.playerConfig.setLr2Mode(false);
            stdFix.playerConfig.setSyncScoring(true);
            stdFix.playerConfig.setGauge(EXHARD);
            stdFix.resource.setPrimaryScoringSelection(PrimaryScoringSelection.standard());
            var lr2Sec = SecondaryJudging.create(stdFix.player, model, stdFix.resource, 12_000_000L);
            check(lr2Sec != null && lr2Sec.gauge().getType() == EXHARD && lr2Sec.gauge() instanceof LunaticRave2GrooveGauge,
                    m + " Beatoraja EXHARD + sync spawns LR2 EXHARD secondary");

            // LR2 primary EXHARD + sync -> Beatoraja secondary EXHARD
            var lr2Fix = new KeyboardJudgeCompatibilityTest.Fixture(model, true, LunaticRave2, params, EXHARD);
            lr2Fix.playerConfig.setLr2Mode(true);
            lr2Fix.playerConfig.setSyncScoring(true);
            lr2Fix.playerConfig.setGauge(EXHARD);
            lr2Fix.resource.setPrimaryScoringSelection(new PrimaryScoringSelection(SecondaryScoringRule.LR2, SecondaryScoringRule.LR2, ""));
            var group = SecondaryJudgingGroup.create(lr2Fix.player, model, lr2Fix.resource, 12_000_000L, EXHARD);
            check(group != null, m + " LR2 EXHARD + sync spawns SecondaryJudgingGroup");
            var results = group.finish(false);
            check(results.size() == 1 && results.get(0).rule() == SecondaryScoringRule.BEATORAJA
                            && results.get(0).judgment().gaugeType() == EXHARD,
                    m + " LR2 EXHARD + sync produces Beatoraja EXHARD secondary: " + results);
        }

        // 2f) SecondaryScoringRule.LR2.supportsGaugeGraph (CLASS added in Phase 7G.5 for LR2 grade courses)
        for (int supported : new int[]{EASY, NORMAL, HARD, EXHARD, HAZARD, CLASS}) {
            check(SecondaryScoringRule.LR2.supportsGaugeGraph(supported), "LR2 supportsGaugeGraph(" + supported + ") == true");
        }
        for (int unsupported : new int[]{ASSISTEASY, EXCLASS, EXHARDCLASS}) {
            check(!SecondaryScoringRule.LR2.supportsGaugeGraph(unsupported), "LR2 supportsGaugeGraph(" + unsupported + ") == false");
        }
    }

    // =========================================================================
    // Section 3: Persistence & Replay Compatibility
    // =========================================================================

    private static void testSection3PersistenceAndReplayCompatibility() throws Exception {
        // 3a) score_lr2.db persists ClearType.ExHard (clear=7) + SongTrophy.EXHARD ('H') isolated from canonical score.db.
        Path tempDir = Files.createTempDirectory("phase7g4-db-");
        PlayDataAccessor pda = null;
        PlayDataAccessor reopened = null;
        try {
            Config cfg = new Config();
            cfg.setPlayerpath(tempDir.toString());
            cfg.setPlayername("p1");
            Files.createDirectories(tempDir.resolve("p1"));
            pda = new PlayDataAccessor(cfg);

            String sha = "7".repeat(64);
            BMSModel model = makeSimpleModel(Mode.BEAT_7K, 100, 300);
            model.setSHA256(sha);

            // Canonical score.db has Easy clear only
            ScoreData canonical = new ScoreData(Mode.BEAT_7K);
            canonical.setSha256(sha);
            canonical.setNotes(100);
            canonical.setPassnotes(100);
            canonical.setEpg(50);
            canonical.setClear(ClearType.Easy.id);
            canonical.setGauge(EASY);
            pda.writeScoreData(canonical, model, 0, true);

            // LR2 score_lr2.db receives ExHard clear (clear=7, gauge=EXHARD)
            ScoreAttempt lr2ExHard = new ScoreAttempt(
                    sha, 0, ScoreOutcome.FINISHED, 100, 100, 100, 0, ClearType.ExHard, EXHARD, 84.5f,
                    List.of(90, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0));
            pda.writeLunaticRave2Attempt(lr2ExHard, true);

            reopened = new PlayDataAccessor(cfg);
            ScoreData lr2Best = reopened.readLunaticRave2Best(sha, 0);
            check(lr2Best != null && lr2Best.getClear() == ClearType.ExHard.id && ClearType.ExHard.id == 7,
                    "score_lr2.db persists ClearType.ExHard (clear=7): " + (lr2Best != null ? lr2Best.getClear() : null));
            check(lr2Best.getTrophy() != null && lr2Best.getTrophy().indexOf(ScoreData.SongTrophy.EXHARD.character) >= 0,
                    "score_lr2.db persists SongTrophy.EXHARD ('H'): " + lr2Best.getTrophy());
            ScoreData canonicalAfter = reopened.readScoreData(model, 0);
            check(canonicalAfter != null && canonicalAfter.getClear() == ClearType.Easy.id
                            && (canonicalAfter.getTrophy() == null
                            || canonicalAfter.getTrophy().indexOf(ScoreData.SongTrophy.EXHARD.character) < 0),
                    "canonical score.db stays isolated from LR2 EXHARD clear/trophy");
        } finally {
            if (reopened != null) reopened.close();
            if (pda != null) pda.close();
            TestFiles.deleteTree(tempDir);
        }

        // 3b) Replay resolution:
        //     - primaryScoringRuleId="lr2", gauge=EXHARD -> LR2
        //     - legacy null -> BEATORAJA
        //     - prior fallback primaryScoringRuleId="beatoraja", requestedPrimaryScoringRuleId="lr2", gauge=EXHARD -> BEATORAJA
        {
            BMSModel model = makeSimpleModel(Mode.BEAT_7K, 10, 300);
            var res = makeResource(Mode.BEAT_7K, 300.0);

            ReplayData lr2Replay = new ReplayData();
            lr2Replay.primaryScoringRuleId = SecondaryScoringRule.LR2.id();
            lr2Replay.requestedPrimaryScoringRuleId = SecondaryScoringRule.LR2.id();
            lr2Replay.gauge = EXHARD;
            var lr2Sel = PrimaryScoringSelection.resolveReplay(lr2Replay, model, res);
            check(lr2Sel.effective() == SecondaryScoringRule.LR2 && lr2Sel.requested() == SecondaryScoringRule.LR2,
                    "LR2 EXHARD replay resolves to LR2: " + lr2Sel);

            ReplayData legacyReplay = new ReplayData();
            legacyReplay.primaryScoringRuleId = null;
            legacyReplay.gauge = EXHARD;
            var legacySel = PrimaryScoringSelection.resolveReplay(legacyReplay, model, res);
            check(legacySel.effective() == SecondaryScoringRule.BEATORAJA,
                    "legacy null-rule EXHARD replay stays BEATORAJA: " + legacySel);

            ReplayData priorFallback = new ReplayData();
            priorFallback.primaryScoringRuleId = SecondaryScoringRule.BEATORAJA.id();
            priorFallback.requestedPrimaryScoringRuleId = SecondaryScoringRule.LR2.id();
            priorFallback.gauge = EXHARD;
            var fallbackSel = PrimaryScoringSelection.resolveReplay(priorFallback, model, res);
            check(fallbackSel.effective() == SecondaryScoringRule.BEATORAJA,
                    "prior fallback EXHARD replay stays BEATORAJA: " + fallbackSel);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static BMSModel makeSimpleModel(Mode mode, int noteCount, double total) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(total);
        model.setBpm(120);
        model.setSHA256("6".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g4-exhard.bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        TimeLine[] tls = new TimeLine[noteCount];
        for (int i = 0; i < noteCount; i++) {
            tls[i] = new TimeLine((i + 1) * 0.5, (i + 1) * 1_000_000L, mode.key);
            tls[i].setNote(0, new NormalNote(1));
        }
        model.setAllTimeLine(tls);
        return model;
    }

    private static BMSModel makeCnModel(Mode mode) {
        BMSModel model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(300);
        model.setBpm(120);
        model.setSHA256("5".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g4-cn.bms"),
                BMSModel.LNTYPE_CHARGENOTE, new int[0]));
        TimeLine t1 = new TimeLine(1.0, 2_000_000L, mode.key);
        TimeLine t2 = new TimeLine(1.5, 3_000_000L, mode.key);
        LongNote head = new LongNote(1);
        LongNote tail = new LongNote(1);
        head.setType(LongNote.TYPE_CHARGENOTE);
        tail.setType(LongNote.TYPE_CHARGENOTE);
        t1.setNote(0, head);
        t2.setNote(0, tail);
        head.setPair(tail);
        model.setAllTimeLine(new TimeLine[]{t1, t2});
        return model;
    }

    private static PlayerResource makeResource(Mode mode, double total) throws Exception {
        PlayerConfig pc = new PlayerConfig();
        PlayerResource resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "pconfig", pc);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "orgmode", mode);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
        KeyboardQueueTestSupport.set(resource, PlayerResource.class, "chartRuleParameters",
                new BMSPlayerRule.ChartParameters(2, total));
        return resource;
    }

    private static void checkDouble(double expected, double actual, String message) {
        if (Math.abs(expected - actual) > EPS) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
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
