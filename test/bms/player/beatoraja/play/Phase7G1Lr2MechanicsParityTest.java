package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.model.ChartInformation;
import bms.model.LongNote;
import bms.model.MineNote;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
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
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.skin.SkinPropertyMapper;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static bms.player.beatoraja.play.AbstractGrooveGauge.HARD;
import static bms.player.beatoraja.play.AbstractGrooveGauge.NORMAL;
import static bms.player.beatoraja.play.BMSPlayerRule.LunaticRave2;

/**
 * Phase 7G.1 (T760) headless parity tests for LunaticRave2 gameplay mechanics:
 * auto-TOTAL truncation, LN microsecond release/ceil end/layered keysound cut,
 * empty-press keysound, BAD-chaining, independent mine queue + v3 lms bin,
 * same-ms deadline-before-input (#840), LN head auto-judge calibration + timerHold,
 * and LR2 minbp finished vs unfinished.
 */
public final class Phase7G1Lr2MechanicsParityTest {

    public static void main(String[] args) throws Exception {
        testAutoTotalTruncation();
        testLongNoteMicrosecondAndLayeredKeysoundCut();
        testEmptyPressKeysound();
        testBadChaining();
        testIndependentMineQueueAndLmsBin();
        testSameMsDeadlineBeforeInput();
        testLongNoteHeadAutoJudgeAndTimerHold();
        testLr2MinBpFinishedVsUnfinished();
        System.out.println("Phase7G1Lr2MechanicsParityTest passed (8/8 sections)");
    }

    /** 1) Auto-TOTAL integer truncation + declared #TOTAL truncation. */
    private static void testAutoTotalTruncation() {
        int[][] cases = {
                {0, 160},
                {399, 223},
                {400, 224},
                {401, 224},
                {500, 256},
                {599, 287},
                {600, 288},
                {601, 288},
                {1000, 352}
        };
        for (int[] c : cases) {
            int notes = c[0];
            int expected = c[1];
            var rules = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 0.0), notes);
            double actualTotal = rules.gaugeChanges(NORMAL, notes)[0] * Math.max(notes, 1);
            check(Math.abs(actualTotal - expected) < 1e-9,
                    "auto-TOTAL(" + notes + ") expected " + expected + ", got " + actualTotal);
        }
        var declared = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 337.99), 500);
        double declaredTotal = declared.gaugeChanges(NORMAL, 500)[0] * 500;
        check(Math.abs(declaredTotal - 337.0) < 1e-9,
                "declared #TOTAL 337.99 truncates to 337, got " + declaredTotal);

        var declaredZeroNotes = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 1.9), 0);
        double declaredZeroTotal = declaredZeroNotes.gaugeChanges(NORMAL, 0)[0];
        check(Math.abs(declaredZeroTotal - 1.0) < 1e-9,
                "declared #TOTAL 1.9 truncates to 1, got " + declaredZeroTotal);

        // Verify gaugeChanges uses the truncated integer auto-TOTAL (224 for 401 notes, not floating 224.2).
        var rules401 = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 0.0), 401);
        double[] normalChanges = rules401.gaugeChanges(NORMAL, 401);
        double expectedPg = 224.0 / 401.0;
        check(Math.abs(normalChanges[0] - expectedPg) < 1e-9,
                "NORMAL PG gain for 401 notes uses truncated auto-TOTAL 224: got " + normalChanges[0]);
    }

    /** 2) LN microsecond early release + ceil(endUs) settle + layered keysound cut across SP, DP, and scratch reversal. */
    private static void testLongNoteMicrosecondAndLayeredKeysoundCut() throws Exception {
        // Direct LunaticRave2Rules microsecond helpers
        check(LunaticRave2Rules.longNoteEndMs(3_000_000L) == 3_000L, "integer ms tail settles at 3000");
        check(LunaticRave2Rules.longNoteEndMs(3_000_001L) == 3_001L, "3000.001ms tail settles at 3001");
        check(LunaticRave2Rules.longNoteEndMs(3_000_300L) == 3_001L, "3000.300ms tail settles at 3001");
        var rules = new LunaticRave2Rules(new BMSPlayerRule.ChartParameters(2, 300.0), 10);
        check(rules.isEarlyLongNoteRelease(3_000_300L, 2_900L), "3_000_300 - 2_900_000 = 100_300 > 100_000 -> early");
        check(!rules.isEarlyLongNoteRelease(3_000_300L, 2_901L), "3_000_300 - 2_901_000 = 99_300 <= 100_000 -> ok");
        check(!rules.isEarlyLongNoteRelease(3_000_000L, 2_900L), "3_000_000 - 2_900_000 = 100_000 <= 100_000 -> ok");

        // SP 7K: lane 0 LN head(wav=1) + layered(wav=2), tail at 3_000_300; unrelated lane 1 note(wav=3) at 2_000_000.
        checkLayeredLnScenario(Mode.BEAT_7K, 0, 0, 1, 1, false);
        // DP 14K: 2P lane 8 (key 9) LN head(wav=1) + layered(wav=2), unrelated 1P lane 0 (key 0) note(wav=3).
        checkLayeredLnScenario(Mode.BEAT_14K, 8, 9, 0, 0, false);
        // SP 7K Scratch reversal: scratch lane 7 (keys 7 and 8), unrelated lane 0 (key 0) note(wav=3).
        checkLayeredLnScenario(Mode.BEAT_7K, 7, 7, 0, 0, true);
    }

    private static void checkLayeredLnScenario(Mode mode, int lnLane, int lnKey, int otherLane, int otherKey,
            boolean scratchReversal) throws Exception {
        String tag = mode + "/lane=" + lnLane + (scratchReversal ? "/scratchRev" : "");

        // Case A: Early release at 2_900_000 -> BAD + cuts head(A=1) and layered(B=2), leaves unrelated(C=3).
        {
            var built = buildLayeredLnModel(mode, lnLane, otherLane, 3_000_300L);
            var f = new TestFixture(built.model, true, HARD, mode);
            f.input.setKeyState(otherKey, true, 2_000_000L);
            f.input.setKeyState(lnKey, true, 2_000_000L);
            if (scratchReversal) {
                // Handoff 7 -> 8 at 2_500_000 must keep holding without cutting audio.
                f.input.setKeyState(lnKey, false, 2_500_000L);
                f.input.setKeyState(lnKey + 1, true, 2_500_000L);
                f.judge.update(2_600_000L);
                check(f.judge.getProcessingLongNote(lnLane) != null && f.stoppedNotes.isEmpty(),
                        tag + ": scratch reversal keeps LN active without stopping audio");
                f.input.setKeyState(lnKey + 1, false, 2_900_000L);
                f.judge.update(2_901_000L);
            } else {
                f.input.setKeyState(lnKey, false, 2_900_000L);
                f.judge.update(3_100_000L);
            }
            check(f.judge.getProcessingLongNote(lnLane) == null && f.judge.getPastNotes() == 2
                            && f.judge.getJudgeCount(0) == 1 && f.judge.getJudgeCount(3) == 1,
                    tag + ": early release grades BAD while unrelated lane grades PG");
            check(f.stoppedNotes.size() == 1 && f.stoppedNotes.get(0) == built.head,
                    tag + ": early release stops only head LN note: " + f.stoppedNotes);
            check(f.stoppedWavIds.contains(1) && f.stoppedWavIds.contains(2) && !f.stoppedWavIds.contains(3),
                    tag + ": early release stops head(1) & layered(2) and leaves unrelated(3): " + f.stoppedWavIds);
        }

        // Case B: Good release at 2_901_000 -> PG, stops nothing.
        {
            var built = buildLayeredLnModel(mode, lnLane, otherLane, 3_000_300L);
            var f = new TestFixture(built.model, true, HARD, mode);
            f.input.setKeyState(otherKey, true, 2_000_000L);
            f.input.setKeyState(lnKey, true, 2_000_000L);
            if (scratchReversal) {
                f.input.setKeyState(lnKey, false, 2_500_000L);
                f.input.setKeyState(lnKey + 1, true, 2_500_000L);
                f.input.setKeyState(lnKey + 1, false, 2_901_000L);
                f.judge.update(2_902_000L);
            } else {
                f.input.setKeyState(lnKey, false, 2_901_000L);
                f.judge.update(3_100_000L);
            }
            check(f.judge.getProcessingLongNote(lnLane) == null && f.judge.getPastNotes() == 2
                            && f.judge.getJudgeCount(0) == 2 && f.judge.getJudgeCount(3) == 0,
                    tag + ": good release at 2_901_000 grades PG");
            check(f.stoppedNotes.isEmpty() && f.stoppedWavIds.isEmpty(),
                    tag + ": good release does not stop keysounds: " + f.stoppedWavIds);
        }

        // Case C: Natural completion of fractional tail 3_000_300 -> holds at 3_000_999, settles at 3_001_000, stops nothing.
        {
            var built = buildLayeredLnModel(mode, lnLane, otherLane, 3_000_300L);
            var f = new TestFixture(built.model, true, HARD, mode);
            f.input.setKeyState(otherKey, true, 2_000_000L);
            f.input.setKeyState(lnKey, true, 2_000_000L);
            f.judge.update(3_000_999L);
            check(f.judge.getProcessingLongNote(lnLane) != null && f.judge.getPastNotes() == 1,
                    tag + ": fractional tail still holding at 3_000_999");
            f.judge.update(3_001_000L);
            check(f.judge.getProcessingLongNote(lnLane) == null && f.judge.getPastNotes() == 2
                            && f.judge.getJudgeCount(0) == 2,
                    tag + ": fractional tail settles at ceil ms 3_001_000");
            check(f.stoppedNotes.isEmpty(), tag + ": natural LN end does not stop keysounds");
        }
    }

    /** 3) Empty-press keysound: first-far-press, next-far-press, empty-queue repeat, intervening mine skipped, 0 BP. */
    private static void testEmptyPressKeysound() throws Exception {
        var model = newModel(Mode.BEAT_7K);
        var tl1 = line(Mode.BEAT_7K, 5_000_000L);
        var note1 = new NormalNote(10);
        tl1.setNote(0, note1);
        var tlMine = line(Mode.BEAT_7K, 5_500_000L);
        var mine = new MineNote(99, 10.0);
        tlMine.setNote(0, mine);
        var tl2 = line(Mode.BEAT_7K, 8_000_000L);
        var note2 = new NormalNote(20);
        tl2.setNote(0, note2);
        model.setAllTimeLine(new TimeLine[]{tl1, tlMine, tl2});

        var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
        f.gauge.setValue(HARD, 80f);

        // First far press (4000ms before note1) -> plays note1(wav=10), 0 BP.
        f.input.setKeyState(0, true, 1_000_000L);
        f.input.setKeyState(0, false, 1_050_000L);
        f.judge.update(1_050_000L);
        check(f.playedWavIds.equals(List.of(10)), "first-far-press plays upcoming note1(10): " + f.playedWavIds);
        check(f.judge.getPastNotes() == 0 && totalBp(f.judge) == 0, "first-far-press records 0 BP");

        // Hit note1 cleanly at 5_000_000.
        f.playedWavIds.clear();
        f.input.setKeyState(0, true, 5_000_000L);
        f.input.setKeyState(0, false, 5_050_000L);
        f.judge.update(5_050_000L);
        check(f.playedWavIds.equals(List.of(10)) && f.judge.getPastNotes() == 1 && f.judge.getJudgeCount(0) == 1,
                "note1 hit cleanly: " + f.playedWavIds);

        // Next far press at 5_100_000 (2900ms before note2, with mine at 5_500_000 in between) -> skips mine, plays note2(20), 0 BP.
        f.playedWavIds.clear();
        float gaugeBeforeFarPress = f.gauge.getValue();
        f.input.setKeyState(0, true, 5_100_000L);
        f.input.setKeyState(0, false, 5_150_000L);
        f.judge.update(5_150_000L);
        check(f.playedWavIds.equals(List.of(20)), "next-far-press skips intervening mine and plays note2(20): " + f.playedWavIds);
        check(f.gauge.getValue() == gaugeBeforeFarPress && totalBp(f.judge) == 0,
                "intervening mine was not hit and 0 BP recorded");

        // Hit note2 cleanly at 8_000_000.
        f.playedWavIds.clear();
        f.input.setKeyState(0, true, 8_000_000L);
        f.input.setKeyState(0, false, 8_050_000L);
        f.judge.update(8_050_000L);
        check(f.playedWavIds.equals(List.of(20)) && f.judge.getPastNotes() == 2 && f.judge.getJudgeCount(0) == 2,
                "note2 hit cleanly");

        // Empty-queue repeat at 9_000_000 -> repeats lastScorableNote(wav=20), 0 BP.
        f.playedWavIds.clear();
        f.input.setKeyState(0, true, 9_000_000L);
        f.input.setKeyState(0, false, 9_050_000L);
        f.judge.update(9_050_000L);
        check(f.playedWavIds.equals(List.of(20)) && f.judge.getPastNotes() == 2 && totalBp(f.judge) == 0,
                "empty-queue press repeats last scorable note(20) with 0 BP: " + f.playedWavIds);
    }

    /** 4) BAD-chaining: direct LN holds; normal BAD -> LN grades immediately with no hold; BAD -> BAD -> normal chains all 3; 201ms does NOT chain. */
    private static void testBadChaining() throws Exception {
        check(LunaticRave2Rules.canChainBad(200L), "canChainBad(200) is true");
        check(LunaticRave2Rules.canChainBad(-200L), "canChainBad(-200) is true");
        check(!LunaticRave2Rules.canChainBad(201L), "canChainBad(201) is false");

        // 4a) Direct early BAD on LN head enters hold and grades on release/tail.
        {
            var model = newModel(Mode.BEAT_7K);
            addLn(model, 0, 2_000_000L, 3_000_000L, 1);
            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.input.setKeyState(0, true, 1_850_000L); // +150ms -> BAD
            f.judge.update(1_850_000L);
            check(f.judge.getProcessingLongNote(0) != null && f.judge.getPastNotes() == 0,
                    "direct BAD on LN head enters hold instead of scoring immediately");
            f.judge.update(3_000_000L);
            check(f.judge.getProcessingLongNote(0) == null && f.judge.getPastNotes() == 1
                            && f.judge.getJudgeCount(3) == 1,
                    "direct BAD LN settles as BAD at tail");
        }

        // 4b) Normal BAD -> LN within 200ms chains and grades LN immediately with NO hold.
        {
            var model = newModel(Mode.BEAT_7K);
            var tl1 = line(Mode.BEAT_7K, 2_000_000L);
            tl1.setNote(0, new NormalNote(1));
            var tlHead = line(Mode.BEAT_7K, 2_050_000L);
            var tlTail = line(Mode.BEAT_7K, 3_000_000L);
            var head = new LongNote(2);
            var tail = new LongNote(2);
            head.setType(LongNote.TYPE_LONGNOTE);
            tail.setType(LongNote.TYPE_LONGNOTE);
            tlHead.setNote(0, head);
            tlTail.setNote(0, tail);
            head.setPair(tail);
            model.setAllTimeLine(new TimeLine[]{tl1, tlHead, tlTail});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.input.setKeyState(0, true, 1_850_000L); // +150ms on normal, +200ms on LN head
            f.judge.update(1_850_000L);
            check(f.judge.getProcessingLongNote(0) == null && f.judge.getPastNotes() == 2
                            && f.judge.getJudgeCount(3) == 2,
                    "normal BAD chains into LN head and grades immediately with NO hold");
        }

        // 4c) BAD -> BAD -> normal chains all 3 notes in one press.
        {
            var model = newModel(Mode.BEAT_7K);
            var tl1 = line(Mode.BEAT_7K, 2_000_000L);
            tl1.setNote(0, new NormalNote(1));
            var tl2 = line(Mode.BEAT_7K, 2_030_000L);
            tl2.setNote(0, new NormalNote(2));
            var tl3 = line(Mode.BEAT_7K, 2_060_000L);
            tl3.setNote(0, new NormalNote(3));
            model.setAllTimeLine(new TimeLine[]{tl1, tl2, tl3});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.input.setKeyState(0, true, 1_860_000L); // +140, +170, +200 ms -> all BAD
            f.judge.update(1_860_000L);
            check(f.judge.getPastNotes() == 3 && f.judge.getJudgeCount(3) == 3,
                    "BAD -> BAD -> normal chains all 3 notes");
        }

        // 4d) 201ms separation does NOT chain into the next note.
        {
            var model = newModel(Mode.BEAT_7K);
            var tl1 = line(Mode.BEAT_7K, 2_000_000L);
            tl1.setNote(0, new NormalNote(1));
            var tl2 = line(Mode.BEAT_7K, 2_061_000L);
            tl2.setNote(0, new NormalNote(2));
            model.setAllTimeLine(new TimeLine[]{tl1, tl2});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.input.setKeyState(0, true, 1_860_000L); // +140ms on note1, +201ms on note2
            f.judge.update(1_860_000L);
            check(f.judge.getPastNotes() == 1 && f.judge.getJudgeCount(3) == 1,
                    "201ms note does NOT chain from preceding BAD");
            f.input.setKeyState(0, false, 1_900_000L);
            f.input.setKeyState(0, true, 2_061_000L);
            f.judge.update(2_061_000L);
            check(f.judge.getPastNotes() == 2 && f.judge.getJudgeCount(0) == 1 && f.judge.getJudgeCount(3) == 1,
                    "unchained 201ms note remains playable and grades PG");
        }
    }

    /** 5) Independent mine queue + v3 late/lms bin + 0-damage mines + multi-mine press + -GR boundary + mine in LN + DP order. */
    private static void testIndependentMineQueueAndLmsBin() throws Exception {
        // 5a) 0-damage mine ignored on both direct press and held crossing.
        for (boolean held : new boolean[]{false, true}) {
            var model = newModel(Mode.BEAT_7K);
            var tlMine = line(Mode.BEAT_7K, 2_000_000L);
            var zeroMine = new MineNote(50, 0.0);
            tlMine.setNote(0, zeroMine);
            var tlNote = line(Mode.BEAT_7K, 4_000_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 50f);
            if (held) {
                f.input.setKeyState(0, true, 1_900_000L);
                f.judge.update(2_100_000L);
            } else {
                f.input.setKeyState(0, true, 2_000_000L);
                f.judge.update(2_000_000L);
            }
            check(f.gauge.getValue() == 50f && f.judge.getJudgeCount(5) == 0 && zeroMine.getState() == 0,
                    "0-damage mine ignored (held=" + held + ")");
        }

        // 5b) Two mines spaced 20ms + note 20ms after: both mines hit + GREAT; then with 1st mine 0-damage -> 1 mine + GREAT.
        for (double firstDamage : new double[]{10.0, 0.0}) {
            var model = newModel(Mode.BEAT_7K);
            var tlM1 = line(Mode.BEAT_7K, 2_000_000L);
            var m1 = new MineNote(51, firstDamage);
            tlM1.setNote(0, m1);
            var tlM2 = line(Mode.BEAT_7K, 2_020_000L);
            var m2 = new MineNote(52, 10.0);
            tlM2.setNote(0, m2);
            var tlNote = line(Mode.BEAT_7K, 2_040_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlM1, tlM2, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 80f);
            f.input.setKeyState(0, true, 2_000_000L);
            f.judge.update(2_000_000L);
            int expectedMines = firstDamage > 0 ? 2 : 1;
            check(f.judge.getJudgeCount(5, false) == expectedMines && f.judge.getJudgeCount(5, true) == 0,
                    "mine press loop records " + expectedMines + " in lms and 0 in ems (firstDamage=" + firstDamage + ")");
            check(f.judge.getJudgeCount(1) == 1 && f.judge.getPastNotes() == 1 && f.judge.getCombo() == 1,
                    "scorable note 40ms later still grades GREAT after mine hits (firstDamage=" + firstDamage + ")");
            check(m1.getState() == (firstDamage > 0 ? 1 : 0) && m2.getState() == 1,
                    "mine state reflects non-zero damage hits only");
        }

        // 5c) -GR boundary at RANK 2 (hitWindows[1]=40ms): -40ms misses, -39ms hits.
        for (long offsetUs : new long[]{-40_000L, -39_000L}) {
            var model = newModel(Mode.BEAT_7K);
            var tlMine = line(Mode.BEAT_7K, 2_000_000L);
            tlMine.setNote(0, new MineNote(53, 10.0));
            var tlNote = line(Mode.BEAT_7K, 4_000_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 50f);
            f.input.setKeyState(0, true, 2_000_000L + offsetUs);
            f.input.setKeyState(0, false, 2_000_000L + offsetUs + 1_000L);
            f.judge.update(2_100_000L);
            int expected = offsetUs == -39_000L ? 1 : 0;
            check(f.judge.getJudgeCount(5, false) == expected && f.judge.getJudgeCount(5, true) == 0,
                    "-GR mine boundary at " + (offsetUs / 1000) + "ms expected " + expected + " lms");
        }

        // 5d) Empty POOR goes to fast/ems (getJudgeCount(5, true)), mines go to late/lms (getJudgeCount(5, false)).
        {
            var model = newModel(Mode.BEAT_7K);
            var tlMine = line(Mode.BEAT_7K, 1_500_000L);
            tlMine.setNote(0, new MineNote(54, 10.0));
            var tlNote = line(Mode.BEAT_7K, 2_500_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 50f);
            // Hit mine at 1_500_000 (1000ms before note -> also outside/on empty POOR? Wait: earlyMs=1000 -> empty POOR! Use 1_400_000 mine instead.)
            // Let's keep mine at 1_500_000 and note at 3_000_000 for clean separation.
        }
        {
            var model = newModel(Mode.BEAT_7K);
            var tlMine = line(Mode.BEAT_7K, 1_500_000L);
            tlMine.setNote(0, new MineNote(54, 10.0));
            var tlNote = line(Mode.BEAT_7K, 3_000_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 50f);
            f.input.setKeyState(0, true, 1_500_000L); // hits mine only (1500ms before note -> far press)
            f.input.setKeyState(0, false, 1_550_000L);
            f.judge.update(1_550_000L);
            check(f.judge.getJudgeCount(5, false) == 1 && f.judge.getJudgeCount(5, true) == 0,
                    "mine hit populates lms=1, ems=0");
            f.input.setKeyState(0, true, 2_500_000L); // +500ms before note -> empty POOR
            f.input.setKeyState(0, false, 2_550_000L);
            f.judge.update(2_550_000L);
            check(f.judge.getJudgeCount(5, false) == 1 && f.judge.getJudgeCount(5, true) == 1
                            && f.judge.getJudgeCount(5) == 2,
                    "empty POOR populates ems=1 while mine remains in lms=1");
        }

        // 5e) Mine while holding an LN triggers mine without breaking LN hold or combo.
        {
            var model = newModel(Mode.BEAT_7K);
            var tlHead = line(Mode.BEAT_7K, 1_000_000L);
            var tlMine = line(Mode.BEAT_7K, 2_000_000L);
            var tlTail = line(Mode.BEAT_7K, 3_000_000L);
            var head = new LongNote(1);
            var tail = new LongNote(1);
            head.setType(LongNote.TYPE_LONGNOTE);
            tail.setType(LongNote.TYPE_LONGNOTE);
            tlHead.setNote(0, head);
            tlMine.setNote(0, new MineNote(55, 10.0));
            tlTail.setNote(0, tail);
            head.setPair(tail);
            model.setAllTimeLine(new TimeLine[]{tlHead, tlMine, tlTail});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.gauge.setValue(HARD, 80f);
            f.input.setKeyState(0, true, 1_000_000L);
            f.judge.update(2_001_000L);
            check(f.judge.getProcessingLongNote(0) != null && f.judge.getJudgeCount(5, false) == 1
                            && f.gauge.getValue() == 70f,
                    "mine during held LN fires at 2001ms while LN stays active");
            f.judge.update(3_000_000L);
            check(f.judge.getProcessingLongNote(0) == null && f.judge.getJudgeCount(0) == 1
                            && f.judge.getCombo() == 1 && f.judge.getPastNotes() == 1,
                    "held LN still completes as PG after crossing a mine");
        }

        // 5f) DP left-to-right mine evaluation order: 1P scratch (offset 0) -> 1P key 1 (offset 1) -> 2P key 7 (offset 7).
        {
            var model = newModel(Mode.BEAT_14K);
            var tlMine = line(Mode.BEAT_14K, 2_000_000L);
            tlMine.setNote(7, new MineNote(10, 10.0));  // 1P scratch -> player 0, offset 0 (leftmost)
            tlMine.setNote(0, new MineNote(11, 10.0));  // 1P key 1 -> player 0, offset 1
            tlMine.setNote(14, new MineNote(22, 10.0)); // 2P key 7 -> player 1, offset 7 (rightmost)
            var tlNote = line(Mode.BEAT_14K, 4_000_000L);
            tlNote.setNote(0, new NormalNote(1));
            model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

            var f = new TestFixture(model, true, HARD, Mode.BEAT_14K);
            f.gauge.setValue(HARD, 80f);
            // Hold in reverse order (2P key 7 = key 15, 1P key 1 = key 0, 1P scratch = key 7).
            f.input.setKeyState(15, true, 1_900_000L);
            f.input.setKeyState(0, true, 1_900_000L);
            f.input.setKeyState(7, true, 1_900_000L);
            f.judge.update(1_950_000L);
            f.playedWavIds.clear();
            f.judge.update(2_001_000L);
            check(f.playedWavIds.equals(List.of(10, 11, 22)),
                    "DP mines fire in strict left-to-right lane order: " + f.playedWavIds);
            check(f.judge.getJudgeCount(5, false) == 3 && f.gauge.getValue() == 50f,
                    "all 3 DP mines applied damage and lms count");
        }
    }

    /** 6) Same-ms deadline-before-input (#840) across SP & DP, FIFO & legacy. */
    private static void testSameMsDeadlineBeforeInput() throws Exception {
        for (Mode mode : new Mode[]{Mode.BEAT_7K, Mode.BEAT_14K}) {
            for (boolean queued : new boolean[]{true, false}) {
                String label = mode + "/" + (queued ? "FIFO" : "legacy");

                // 6a) Mine @ 2000ms, press @ 2001ms -> 0 hits (deadline advances mine before lr2Held is set).
                {
                    var model = newModel(mode);
                    var tlMine = line(mode, 2_000_000L);
                    tlMine.setNote(0, new MineNote(60, 10.0));
                    var tlNote = line(mode, 4_000_000L);
                    tlNote.setNote(0, new NormalNote(1));
                    model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

                    var f = new TestFixture(model, queued, HARD, mode);
                    f.gauge.setValue(HARD, 50f);
                    f.input.setKeyState(0, true, 2_001_000L);
                    f.judge.update(2_001_000L);
                    check(f.judge.getJudgeCount(5) == 0 && f.gauge.getValue() == 50f,
                            label + ": press at 2001ms after 2000ms mine -> 0 hits");
                }

                // 6b) Mine @ 2000ms, held from 1900ms, release @ 2001ms -> 1 hit (deadline fires held mine before release).
                {
                    var model = newModel(mode);
                    var tlMine = line(mode, 2_000_000L);
                    tlMine.setNote(0, new MineNote(61, 10.0));
                    var tlNote = line(mode, 4_000_000L);
                    tlNote.setNote(0, new NormalNote(1));
                    model.setAllTimeLine(new TimeLine[]{tlMine, tlNote});

                    var f = new TestFixture(model, queued, HARD, mode);
                    f.gauge.setValue(HARD, 50f);
                    f.input.setKeyState(0, true, 1_900_000L);
                    if (!queued) f.judge.update(1_900_000L);
                    f.input.setKeyState(0, false, 2_001_000L);
                    f.judge.update(2_001_000L);
                    check(f.judge.getJudgeCount(5, false) == 1 && f.gauge.getValue() == 40f,
                            label + ": held release at 2001ms after 2000ms mine -> 1 hit");
                }

                // 6c) Notes @ 2000ms & 2200ms, press @ 2201ms and @ 2210ms -> MISS + PG (pastNotes == 2).
                for (long pressUs : new long[]{2_201_000L, 2_210_000L}) {
                    var model = newModel(mode);
                    var tl1 = line(mode, 2_000_000L);
                    tl1.setNote(0, new NormalNote(1));
                    var tl2 = line(mode, 2_200_000L);
                    tl2.setNote(0, new NormalNote(2));
                    model.setAllTimeLine(new TimeLine[]{tl1, tl2});

                    var f = new TestFixture(model, queued, NORMAL, mode);
                    f.input.setKeyState(0, true, pressUs);
                    f.judge.update(pressUs);
                    check(f.judge.getPastNotes() == 2 && f.judge.getJudgeCount(4) == 1 && f.judge.getJudgeCount(0) == 1,
                            label + ": press at " + (pressUs / 1000) + "ms auto-misses 2000ms note then PGs 2200ms note");
                }
            }
        }
    }

    /** 7) LN head auto-judge calibration (10th sample at head, not tail; chained BAD -> LN at press) + early BAD skips timerHold. */
    private static void testLongNoteHeadAutoJudgeAndTimerHold() throws Exception {
        var laneProp = new LaneProperty(Mode.BEAT_7K);
        int lane0HoldTimer = SkinPropertyMapper.holdTimerId(
                laneProp.getLanePlayer()[0], laneProp.getLaneSkinOffset()[0]);

        // 7a) 9 normal notes + 1 LN: 10th sample on LN head calibrates immediately at head (not tail).
        {
            var model = newModel(Mode.BEAT_7K);
            List<TimeLine> tls = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                var tl = line(Mode.BEAT_7K, (i + 1) * 1_000_000L);
                tl.setNote(0, new NormalNote(1));
                tls.add(tl);
            }
            var tlHead = line(Mode.BEAT_7K, 10_000_000L);
            var tlTail = line(Mode.BEAT_7K, 12_000_000L);
            var head = new LongNote(2);
            var tail = new LongNote(2);
            head.setType(LongNote.TYPE_LONGNOTE);
            tail.setType(LongNote.TYPE_LONGNOTE);
            tlHead.setNote(0, head);
            tlTail.setNote(0, tail);
            head.setPair(tail);
            tls.add(tlHead);
            tls.add(tlTail);
            model.setAllTimeLine(tls.toArray(TimeLine[]::new));

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.playerConfig.setNotesDisplayTimingAutoAdjust(true);
            f.playerConfig.setAutoJudgeCalibrationMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2);
            f.playerConfig.setJudgetiming(0);
            check(!f.timer.isTimerOn(lane0HoldTimer), "timerHold starts OFF after timer.setMainState");

            for (int i = 0; i < 9; i++) {
                long t = (i + 1) * 1_000_000L - 10_000L; // +10ms early -> PG
                f.advanceFrameAndPress(0, t, true);
                f.advanceFrameAndPress(0, t + 50_000L, false);
            }
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 9 && f.playerConfig.getJudgetiming() == 0,
                    "after 9 normal hits, sampleCount=9 and judgetiming still 0");

            // 10th hit is LN head (+10ms early -> PG): calibrates IMMEDIATELY at head while still holding!
            f.advanceFrameAndPress(0, 9_990_000L, true);
            check(f.judge.getProcessingLongNote(0) != null, "LN is still held after head press");
            check(f.timer.isTimerOn(lane0HoldTimer), "timerHold turns ON for PG LN head");
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 10 && f.playerConfig.getJudgetiming() == -1,
                    "10th sample on LN head calibrates immediately at head: samples="
                            + f.judge.getAutoJudgeCalibrator().getSampleCount()
                            + " timing=" + f.playerConfig.getJudgetiming());

            // Settling at tail (or early release) must NOT re-calibrate.
            f.advanceClock(16_000_000L);
            f.judge.update(12_000_000L);
            check(f.judge.getProcessingLongNote(0) == null && !f.timer.isTimerOn(lane0HoldTimer),
                    "LN settles at tail and turns timerHold OFF");
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 10 && f.playerConfig.getJudgetiming() == -1,
                    "LN tail does not double-count auto-judge calibration");
        }

        // 7b) Early BAD on LN head enters hold but does NOT activate timerHold.
        {
            var model = newModel(Mode.BEAT_7K);
            addLn(model, 0, 2_000_000L, 3_000_000L, 1);
            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.playerConfig.setNotesDisplayTimingAutoAdjust(true);
            f.playerConfig.setAutoJudgeCalibrationMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2);
            check(!f.timer.isTimerOn(lane0HoldTimer), "timerHold starts OFF");

            f.advanceFrameAndPress(0, 1_850_000L, true); // +150ms -> BAD (result == 3)
            check(f.judge.getProcessingLongNote(0) != null, "early BAD LN head enters hold");
            check(!f.timer.isTimerOn(lane0HoldTimer), "early BAD on LN head MUST skip timerHold");
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 1,
                    "early BAD on LN head still records LR2 calibrator sample at head");
        }

        // 7c) Chained BAD -> LN calibrates both hits at press (9th normal + 10th chained LN triggers step at press).
        {
            var model = newModel(Mode.BEAT_7K);
            List<TimeLine> tls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var tl = line(Mode.BEAT_7K, (i + 1) * 1_000_000L);
                tl.setNote(0, new NormalNote(1));
                tls.add(tl);
            }
            var tl9 = line(Mode.BEAT_7K, 10_000_000L);
            tl9.setNote(0, new NormalNote(1));
            var tlHead = line(Mode.BEAT_7K, 10_050_000L);
            var tlTail = line(Mode.BEAT_7K, 12_000_000L);
            var head = new LongNote(2);
            var tail = new LongNote(2);
            head.setType(LongNote.TYPE_LONGNOTE);
            tail.setType(LongNote.TYPE_LONGNOTE);
            tlHead.setNote(0, head);
            tlTail.setNote(0, tail);
            head.setPair(tail);
            tls.add(tl9);
            tls.add(tlHead);
            tls.add(tlTail);
            model.setAllTimeLine(tls.toArray(TimeLine[]::new));

            var f = new TestFixture(model, true, HARD, Mode.BEAT_7K);
            f.playerConfig.setNotesDisplayTimingAutoAdjust(true);
            f.playerConfig.setAutoJudgeCalibrationMode(PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2);
            f.playerConfig.setJudgetiming(0);

            for (int i = 0; i < 8; i++) {
                long t = (i + 1) * 1_000_000L - 10_000L;
                f.advanceFrameAndPress(0, t, true);
                f.advanceFrameAndPress(0, t + 50_000L, false);
            }
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 8 && f.playerConfig.getJudgetiming() == 0,
                    "after 8 normal hits, sampleCount=8");

            // Press at 9_850_000: +150ms BAD on #9, chains into +200ms BAD on LN #10 -> reaches 10 samples at press!
            f.advanceFrameAndPress(0, 9_850_000L, true);
            check(f.judge.getProcessingLongNote(0) == null && f.judge.getPastNotes() == 10
                            && f.judge.getJudgeCount(3) == 2 && !f.timer.isTimerOn(lane0HoldTimer),
                    "chained BAD -> LN grades immediately without hold or timerHold");
            check(f.judge.getAutoJudgeCalibrator().getSampleCount() == 10 && f.playerConfig.getJudgetiming() == -1,
                    "chained BAD -> LN calibrates at press: samples="
                            + f.judge.getAutoJudgeCalibrator().getSampleCount()
                            + " timing=" + f.playerConfig.getJudgetiming());
        }
    }

    /** 8) LR2 minbp finished vs unfinished (direct LunaticRave2Rules.computeMinBp + SecondaryJudging vs standard beatoraja). */
    private static void testLr2MinBpFinishedVsUnfinished() throws Exception {
        // Direct formula checks
        check(LunaticRave2Rules.computeMinBp(2, 3, 1, 100, 100, true) == 6, "finished all passed");
        check(LunaticRave2Rules.computeMinBp(2, 3, 1, 100, 80, true) == 6,
                "finished LR2 minbp is bad + miss + emptyPoor without unpassed penalty");
        check(LunaticRave2Rules.computeMinBp(2, 3, 1, 100, 40, false) == 66,
                "unfinished LR2 minbp includes remaining unpassed notes");
        check(LunaticRave2Rules.computeMinBp(0, 0, 0, 100, 0, false) == 100,
                "unfinished 0 passed equals totalNotes");
        check(LunaticRave2Rules.computeMinBp(1, 0, 2, 100, 100, false) == 3,
                "unfinished with all notes passed has 0 remaining penalty");

        // SecondaryJudging end-to-end: interrupted/unfinished vs finished, comparing LR2 against standard beatoraja.
        var model = newModel(Mode.BEAT_7K);
        var tl1 = line(Mode.BEAT_7K, 1_000_000L);
        tl1.setNote(0, new NormalNote(1));
        var tl2 = line(Mode.BEAT_7K, 2_000_000L);
        tl2.setNote(0, new NormalNote(1));
        var tl3 = line(Mode.BEAT_7K, 3_000_000L);
        tl3.setNote(0, new NormalNote(1));
        var tl4 = line(Mode.BEAT_7K, 4_000_000L);
        tl4.setNote(0, new NormalNote(1));
        model.setAllTimeLine(new TimeLine[]{tl1, tl2, tl3, tl4});

        // 8a) Interrupted after hitting 1 note cleanly (1 passed out of 4 -> 3 unpassed): both LR2 & beatoraja report minbp=3.
        {
            var f = new TestFixture(model, true, NORMAL, Mode.BEAT_7K);
            var lr2Sec = SecondaryJudging.create(f.player, model, f.resource, 5_000_000L);
            var stdSec = SecondaryJudging.createBeatoraja(f.player, model, f.resource, 5_000_000L, NORMAL);
            check(lr2Sec != null, "LR2 secondary judging created");
            var batch = singleKeyBatch(0, 1_000_000L, true);
            lr2Sec.advance(1_500_000L, batch, false);
            stdSec.advance(1_500_000L, batch, false);
            var lr2Res = lr2Sec.finish(false);
            var stdRes = stdSec.finish(false);
            check(lr2Res.outcome() == SecondaryJudgingGroup.Outcome.INTERRUPTED && lr2Res.minbp() == 3,
                    "LR2 unfinished SecondaryJudging minbp includes remaining notes: " + lr2Res.minbp());
            check(stdRes.outcome() == SecondaryJudgingGroup.Outcome.INTERRUPTED && stdRes.minbp() == 3,
                    "standard unfinished SecondaryJudging minbp includes remaining notes: " + stdRes.minbp());
        }

        // 8b) Finished with 1 BAD + 1 MISS + 2 PG: both report minbp=2.
        {
            var f = new TestFixture(model, true, NORMAL, Mode.BEAT_7K);
            var lr2Sec = SecondaryJudging.create(f.player, model, f.resource, 5_000_000L);
            var stdSec = SecondaryJudging.createBeatoraja(f.player, model, f.resource, 5_000_000L, NORMAL);
            var b1 = singleKeyBatch(0, 1_000_000L, true);   // PG
            var b2 = singleKeyBatch(0, 1_820_000L, true);   // +180ms BAD in both LR2 and beatoraja
            var b4 = singleKeyBatch(0, 4_000_000L, true);   // PG (note 3 missed)
            lr2Sec.advance(1_050_000L, b1, false);
            stdSec.advance(1_050_000L, b1, false);
            lr2Sec.advance(1_900_000L, b2, false);
            stdSec.advance(1_900_000L, b2, false);
            lr2Sec.advance(4_050_000L, b4, false);
            stdSec.advance(4_050_000L, b4, false);
            var empty = new JudgeEventQueue.Batch();
            lr2Sec.advance(5_000_000L, empty, false);
            stdSec.advance(5_000_000L, empty, false);
            var lr2Res = lr2Sec.finish(true);
            var stdRes = stdSec.finish(true);
            check(lr2Res.outcome() == SecondaryJudgingGroup.Outcome.FINISHED && lr2Res.minbp() == 2,
                    "LR2 finished SecondaryJudging minbp=2: " + lr2Res.minbp());
            check(stdRes.outcome() == SecondaryJudgingGroup.Outcome.FINISHED && stdRes.minbp() == 2,
                    "standard finished SecondaryJudging minbp=2: " + stdRes.minbp());
        }

        // 8c) Finished when endUs is reached before a final note's miss deadline:
        // LR2 finished minbp omits (notes - passed), while standard beatoraja keeps (notes - passed) unchanged.
        {
            var edgeModel = newModel(Mode.BEAT_7K);
            var tl = line(Mode.BEAT_7K, 2_000_000L);
            tl.setNote(0, new NormalNote(1));
            edgeModel.setAllTimeLine(new TimeLine[]{tl});
            var f = new TestFixture(edgeModel, true, NORMAL, Mode.BEAT_7K);
            var lr2Sec = SecondaryJudging.create(f.player, edgeModel, f.resource, 2_000_000L);
            var stdSec = SecondaryJudging.createBeatoraja(f.player, edgeModel, f.resource, 2_000_000L, NORMAL);
            var empty = new JudgeEventQueue.Batch();
            lr2Sec.advance(2_000_000L, empty, false);
            stdSec.advance(2_000_000L, empty, false);
            var lr2Res = lr2Sec.finish(true);
            var stdRes = stdSec.finish(true);
            check(lr2Res.outcome() == SecondaryJudgingGroup.Outcome.FINISHED && lr2Res.passed() == 0 && lr2Res.minbp() == 0,
                    "LR2 finished uses computeMinBp(..., true) -> 0 without unpassed penalty: " + lr2Res.minbp());
            check(stdRes.outcome() == SecondaryJudgingGroup.Outcome.FINISHED && stdRes.passed() == 0 && stdRes.minbp() == 1,
                    "standard beatoraja keeps original (notes - passed) minbp formula unchanged: " + stdRes.minbp());
        }
    }

    // ---- Helpers ----

    private record LayeredLnModel(BMSModel model, LongNote head, NormalNote layeredB, NormalNote unrelatedC) {}

    private static LayeredLnModel buildLayeredLnModel(Mode mode, int lnLane, int otherLane, long tailUs) {
        var model = newModel(mode);
        var tlStart = line(mode, 2_000_000L);
        var tlEnd = line(mode, tailUs);
        var head = new LongNote(1);
        head.setType(LongNote.TYPE_LONGNOTE);
        var layeredB = new NormalNote(2);
        head.addLayeredNote(layeredB);
        var tail = new LongNote(1);
        tail.setType(LongNote.TYPE_LONGNOTE);
        var unrelatedC = new NormalNote(3);
        tlStart.setNote(lnLane, head);
        tlStart.setNote(otherLane, unrelatedC);
        tlEnd.setNote(lnLane, tail);
        head.setPair(tail);
        model.setAllTimeLine(new TimeLine[]{tlStart, tlEnd});
        return new LayeredLnModel(model, head, layeredB, unrelatedC);
    }

    private static void addLn(BMSModel model, int lane, long startUs, long endUs, int wav) {
        var tlStart = line(model.getMode(), startUs);
        var tlEnd = line(model.getMode(), endUs);
        var head = new LongNote(wav);
        var tail = new LongNote(wav);
        head.setType(LongNote.TYPE_LONGNOTE);
        tail.setType(LongNote.TYPE_LONGNOTE);
        tlStart.setNote(lane, head);
        tlEnd.setNote(lane, tail);
        head.setPair(tail);
        model.setAllTimeLine(new TimeLine[]{tlStart, tlEnd});
    }

    private static BMSModel newModel(Mode mode) {
        var model = new BMSModel();
        model.setMode(mode);
        model.setJudgerank(100);
        model.setTotal(300);
        model.setBpm(120);
        model.setSHA256("a".repeat(64));
        model.setChartInformation(new ChartInformation(Path.of("phase7g1-synthetic.bms"),
                BMSModel.LNTYPE_LONGNOTE, new int[0]));
        return model;
    }

    private static TimeLine line(Mode mode, long timeUs) {
        return new TimeLine(timeUs / 2_000_000.0, timeUs, mode.key);
    }

    private static int totalBp(AbstractJudgeManager judge) {
        return judge.getJudgeCount(3) + judge.getJudgeCount(4) + judge.getJudgeCount(5);
    }

    private static JudgeEventQueue.Batch singleKeyBatch(int key, long timeUs, boolean pressed) {
        var batch = new JudgeEventQueue.Batch();
        batch.keys[0] = key;
        batch.times[0] = timeUs;
        batch.pressed[0] = pressed;
        batch.size = 1;
        return batch;
    }

    private static final class TestFixture {
        final BMSPlayerInputProcessor input;
        final AbstractJudgeManager judge;
        final AbstractGrooveGauge gauge;
        final TestPlayer player;
        final PlayerConfig playerConfig;
        final PlayerResource resource;
        final TimerManager timer;
        final long[] clockNanos = {1_000_000_000L};
        final List<Note> playedNotes = new ArrayList<>();
        final List<Integer> playedWavIds = new ArrayList<>();
        final List<Note> stoppedNotes = new ArrayList<>();
        final List<Integer> stoppedWavIds = new ArrayList<>();

        TestFixture(BMSModel model, boolean queued, int gaugeType, Mode mode) throws Exception {
            var config = new Config();
            config.setAudioConfig(new AudioConfig());
            playerConfig = new PlayerConfig();
            playerConfig.setGauge(gaugeType);
            playerConfig.setGaugeAutoShift(PlayerConfig.GAUGEAUTOSHIFT_NONE);
            playerConfig.setNotesDisplayTimingAutoAdjust(false);
            var lanes = new LaneProperty(mode);
            input = KeyboardQueueTestSupport.input(playerConfig.getPlayConfig(mode).getKeyboardConfig());
            int[] keys = queued ? IntStream.range(0, lanes.getKeyLaneAssign().length).toArray() : null;
            input.beginKeyboardJudge(keys, true);

            var audio = (AudioDriver) Proxy.newProxyInstance(AudioDriver.class.getClassLoader(),
                    new Class<?>[]{AudioDriver.class},
                    (proxy, method, values) -> {
                        if (values != null && values.length > 0 && values[0] instanceof Note note) {
                            if ("play".equals(method.getName())) {
                                playedNotes.add(note);
                                playedWavIds.add(note.getWav());
                                for (Note ln : note.getLayeredNotes()) {
                                    playedWavIds.add(ln.getWav());
                                }
                            } else if ("stop".equals(method.getName())) {
                                stoppedNotes.add(note);
                                stoppedWavIds.add(note.getWav());
                                for (Note ln : note.getLayeredNotes()) {
                                    stoppedWavIds.add(ln.getWav());
                                }
                            }
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == float.class) return 1f;
                        return null;
                    });

            var controller = KeyboardQueueTestSupport.allocate(MainController.class);
            set(controller, MainController.class, "input", input);
            set(controller, MainController.class, "audio", audio);
            set(controller, MainController.class, "config", config);
            set(controller, MainController.class, "player", playerConfig);

            var chart = new BMSPlayerRule.ChartParameters(2, 300.0);
            resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
            set(resource, PlayerResource.class, "config", config);
            set(resource, PlayerResource.class, "pconfig", playerConfig);
            set(resource, PlayerResource.class, "orgmode", mode);
            set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
            set(resource, PlayerResource.class, "chartRuleParameters", chart);

            timer = new TimerManager(() -> clockNanos[0]);
            player = KeyboardQueueTestSupport.allocate(TestPlayer.class);
            set(player, MainState.class, "main", controller);
            set(player, MainState.class, "timer", timer);
            set(player, MainState.class, "resource", resource);
            set(player, MainState.class, "skin", KeyboardQueueTestSupport.allocate(PlaySkin.class));
            timer.setMainState(player);

            player.lanes = lanes;
            player.gauge = gauge = AbstractGrooveGauge.create(model, gaugeType, resource, LunaticRave2);
            player.input = KeyboardQueueTestSupport.allocate(TestKeyInput.class);
            judge = player.judge = AbstractJudgeManager.create(player, LunaticRave2);
            judge.init(model, resource);
        }

        void advanceClock(long deltaNanos) {
            clockNanos[0] += deltaNanos;
            timer.update();
        }

        void advanceFrameAndPress(int key, long timeUs, boolean pressed) {
            advanceClock(16_000_000L);
            input.setKeyState(key, pressed, timeUs);
            judge.update(timeUs);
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

    private static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        KeyboardQueueTestSupport.set(target, owner, name, value);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
