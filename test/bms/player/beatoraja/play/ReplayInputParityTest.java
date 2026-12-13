package bms.player.beatoraja.play;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.model.BMSDecoder;
import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.ReplayFileTestSupport;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.ir.IRScoreData;
import bms.player.beatoraja.play.KeyboardJudgeCompatibilityTest.Fixture;
import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

/** Compare translated input with .brd playback and frozen 5ab208b6 results, without devices or IR connections. */
public final class ReplayInputParityTest {
    private static final int MARGIN_MS = 37;
    private static final long[] TICKS = {0, 2_008_333, 2_040_000, 3_100_000, 4_050_000,
            4_600_000, 5_050_000, 6_600_000, 8_100_000, 20_000_000};
    private static final String CHART = """
            #PLAYER 1
            #BPM 120
            #RANK 2
            #TOTAL 84
            #WAV01 silent.wav
            #00111:01
            #00112:01
            #00116:0001
            #00251:0101
            #00319:01
            #00412:01
            """;

    // The original compressed payload also catches coordinated changes to the encoder and decoder.
    private static final String FIFO = """
            {"keyboardEventKeys":[0],"controllerEventKeys":[1],"mouseScratchEventKeys":[7],
             "keyinput":"H4sIAAAAAAAA_2P68VmWAQQYYYz_MMY_CSc5MIPj6WpdMOPHjjw9iOKKChuI4h27vMEMpsz9FRBdK75VghkA34uT9FoAAAA="}
            """;

    // Legacy files stored milliseconds, without any of the three FIFO key lists.
    private static final String LEGACY = """
            {"keylog":[
              {"time":1963,"keycode":1,"pressed":true},
              {"time":1963,"keycode":0,"pressed":true},
              {"time":1963,"keycode":0,"pressed":false},
              {"time":1983,"keycode":1,"pressed":false},
              {"time":2993,"keycode":7,"pressed":true},
              {"time":3043,"keycode":7,"pressed":false},
              {"time":3963,"keycode":0,"pressed":true},
              {"time":4963,"keycode":0,"pressed":false},
              {"time":7913,"keycode":1,"pressed":true},
              {"time":7993,"keycode":1,"pressed":false}]}
            """;

    private record Edge(long us, int key, boolean down) { }

    public static void main(String[] args) throws Exception {
        var rows = new ArrayList<String>();
        compare(rows, "legacy", BMSModel.LNTYPE_LONGNOTE, true);
        compare(rows, "ln", BMSModel.LNTYPE_LONGNOTE, false);
        compare(rows, "cn", BMSModel.LNTYPE_CHARGENOTE, false);
        compare(rows, "hcn", BMSModel.LNTYPE_HELLCHARGENOTE, false);
        try (var input = ReplayInputParityTest.class.getResourceAsStream("/play/replay-input-5ab208b6.txt")) {
            check(input != null, "Missing 5ab208b6 reference");
            var reference = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            check(reference.size() == rows.size(), "Reference row count");
            for (int i = 0; i < rows.size(); i++) {
                check(reference.get(i).equals(rows.get(i)), "5ab208b6 row " + (i + 1)
                        + "\nexpected " + reference.get(i) + "\nobserved " + rows.get(i));
            }
        }
        System.out.println("ReplayInputParityTest passed (legacy, LN, CN, HCN and offline IR score fields)");
    }

    private static Fixture fixture(int type, ReplayData layout) throws Exception {
        var model = new BMSDecoder(type).decode(CHART.getBytes(StandardCharsets.US_ASCII),
                "parity.bme", false, new int[0]);
        check(model != null && model.getMode() == Mode.BEAT_7K, "Expected 7-key chart");
        var chart = BMSPlayerRule.ChartParameters.fromBms(model);
        BMSPlayerRule.validate(model);
        var f = new Fixture(model, false, BMSPlayerRule.Beatoraja_7, chart, GrooveGauge.NORMAL);
        new BMSPlayer.PlayerProperty(null, f.judge, f.gauge, null);
        f.judge.init(model, f.resource);
        // Supply logical assignments explicitly, independent of the machine's physical devices.
        f.input.beginInputJudge(layout.keyboardEventKeys, layout.controllerEventKeys, layout.mouseScratchEventKeys, true);
        return f;
    }

    private static void compare(List<String> rows, String name, int type, boolean legacy) throws Exception {
        var layout = new ReplayData();
        if (!legacy) {
            layout.keyboardEventKeys = new int[] {0};
            layout.controllerEventKeys = new int[] {1};
            layout.mouseScratchEventKeys = new int[] {7};
        }
        var live = fixture(type, layout);
        live.input.setKeyLogMarginTime(MARGIN_MS);
        var events = List.of(new Edge(2_000_000, 1, true), new Edge(2_000_000, 0, true),
                new Edge(2_000_000, 0, false), new Edge(2_020_000, 1, false),
                new Edge(legacy ? 3_030_000 : 3_030_125, 7, true), new Edge(3_080_000, 7, false),
                new Edge(4_000_000, 0, true), new Edge(5_000_000, 0, false),
                new Edge(legacy ? 7_950_000 : 7_950_321, 1, true), new Edge(8_030_000, 1, false));
        int next = 0;
        var expected = new ArrayList<String>();
        for (long time : TICKS) {
            while (next < events.size() && events.get(next).us <= time) {
                var e = events.get(next++);
                switch (e.key) {
                    case 0 -> live.input.keyboardKeyChanged(e.us, e.key, e.down);
                    case 1 -> live.input.controllerKeyChanged(null, e.us, e.key, e.down);
                    case 7 -> live.input.mouseScratchKeyChanged(live.input.getKeyBoardInputProcesseor(), e.us, e.key, e.down);
                    default -> throw new AssertionError(e);
                }
            }
            live.judge.update(time);
            expected.add(checkpoint(live));
        }
        expected.add(result(live));
        layout.keylog = live.input.getKeyInputLog();
        checkEdges(layout, events);
        if (!legacy) {
            layout.shrink();
            check(layout.keyinput != null && layout.keylog.length == 0, "Use compressed replay edges");
            var writer = new Json();
            writer.setOutputType(OutputType.json);
            var encoded = ReplayFileTestSupport.read(writer.prettyPrint(layout));
            checkEdges(encoded, events);
            checkLayout(name, layout, encoded);
        }
        var saved = ReplayFileTestSupport.read(legacy ? LEGACY : FIFO);
        checkEdges(saved, events);
        checkLayout(name, layout, saved);
        var replay = fixture(type, saved);
        var actual = new ArrayList<String>();
        // Run the production replay loop synchronously. Each clock read starts a new judgment step.
        var clock = new TimerManager() {
            int tick;
            @Override public long getNowMicroTime(int id) {
                if (id != TIMER_PLAY) return super.getNowMicroTime(id);
                if (tick > 0) actual.add(checkpoint(replay));
                return TICKS[tick++];
            }
        };
        KeyboardQueueTestSupport.set(replay.player, MainState.class, "timer", clock);
        var processor = new KeyInputProccessor(replay.player, new LaneProperty(replay.model.getMode()));
        processor.new JudgeThread(replay.model.getAllTimeLines(), saved.keylog, MARGIN_MS).run();
        actual.add(checkpoint(replay));
        actual.add(result(replay));
        check(actual.size() == expected.size(), name + " replay checkpoint count");
        for (int i = 0; i < expected.size(); i++) {
            check(expected.get(i).equals(actual.get(i)), name + " checkpoint " + i
                    + " live " + expected.get(i) + " replay " + actual.get(i));
        }
        rows.add(name + " steps " + String.join(" ", actual.subList(0, TICKS.length)));
        rows.add(name + " result " + actual.get(TICKS.length));
    }

    private static void checkLayout(String name, ReplayData layout, ReplayData saved) {
        check(Arrays.equals(layout.keyboardEventKeys, saved.keyboardEventKeys)
                && Arrays.equals(layout.controllerEventKeys, saved.controllerEventKeys)
                && Arrays.equals(layout.mouseScratchEventKeys, saved.mouseScratchEventKeys), name + " input routing");
    }

    private static void checkEdges(ReplayData replay, List<Edge> events) {
        check(replay.keylog.length == events.size(), "Lost or duplicate edges");
        for (int i = 0; i < events.size(); i++) {
            var key = replay.keylog[i];
            var observed = new Edge(key.getTime() + MARGIN_MS * 1000L, key.getKeycode(), key.isPressed());
            check(events.get(i).equals(observed), "Edge " + i + " changed to " + observed);
        }
    }

    private static String checkpoint(Fixture f) {
        var queue = f.input.getJudgeEventQueue();
        check(!queue.isOverflowed() && queue.available() == 0, "Undrained or overflowing judge queue");
        return f.judge.getPastNotes() + "/" + f.judge.getCombo() + "/" + f.gauge.getValue();
    }

    private static String result(Fixture f) {
        var log = f.judge.getKeyPressLog();
        log.drain(0);
        check(log.getDroppedEvents() == 0, "Dropped press log events");
        var presses = new ArrayList<String>();
        for (int lane = 0; lane < log.getLaneCount(); lane++) {
            check(log.getPressCount(lane) <= KeyPressLog.SLOTS, "Fixture exceeds press history");
            for (int slot = 0; slot < log.getPressCount(lane); slot++) {
                presses.add(lane + ":" + log.getPressTime(lane, slot) + "/" + log.getReleaseTime(lane, slot)
                        + "/" + log.getJudge(lane, slot) + "/" + log.getFastMicro(lane, slot));
            }
        }
        f.judge.completeScoreStatistics();
        var ir = new IRScoreData(f.judge.getScoreData());
        check(ir.passnotes == ir.notes && ir.notes > 0, "Unsettled result");
        return "presses=" + presses + " ghost=" + Arrays.toString(f.judge.getGhost())
                + " EX=" + ir.getExscore() + " maxCombo=" + ir.maxcombo + " notes=" + ir.notes
                + " avgJudge=" + ir.avgjudge + " early/late=" + List.of(ir.epg, ir.lpg, ir.egr, ir.lgr,
                        ir.egd, ir.lgd, ir.ebd, ir.lbd, ir.epr, ir.lpr, ir.ems, ir.lms);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
