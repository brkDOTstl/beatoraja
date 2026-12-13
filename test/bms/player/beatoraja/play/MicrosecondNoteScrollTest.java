package bms.player.beatoraja.play;

import java.util.Arrays;

import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Rectangle;

import bms.model.BMSModel;
import bms.model.Lane;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.play.PracticeConfiguration.PracticeProperty;
import bms.player.beatoraja.play.SkinNote.SkinLane;
import bms.player.beatoraja.skin.MockTextureEnvironment;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinObject;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinObjectOffsetCenterTest;
import bms.player.beatoraja.skin.SkinObjectOffsetCenterTest.Draw;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.skin.SkinSource;
import bms.player.beatoraja.skin.SkinSourceImage;

/** Verifies sub-millisecond note scrolling preserves timer 141, Practice, judgetiming, prepare snapshots, and legacy fallback. */
public final class MicrosecondNoteScrollTest {
    public static void main(String[] args) throws Exception {
        try (var gl = new MockTextureEnvironment()) {
            var texture = gl.createTexture();
            try {
                var image = new TextureRegion(texture);
                test120HzUniformNoteStep(image);
                testSubMillisecondOriginAndJudgeTiming(image);
                testTimer141Fallback(image);
                testPracticeModeFreeze(image);
                testPrepareSnapshotNotReReadOnDraw(image);
                testReflectionFallbackWithoutPrepare(image);
            } finally {
                texture.dispose();
            }
        }
        System.out.println("MicrosecondNoteScrollTest passed (120Hz uniform step, sub-ms origin, judgetiming, timer 141, practice, prepare snapshot, legacy fallback)");
    }

    private static void test120HzUniformNoteStep(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        // TIMER_PLAY starts at 10_000_000 us. Note at section=1.0, microtime=2_000_000 us (2s into chart).
        // Lane height = 600 px, hispeed = 1.0, BPM 120 -> 300 px/s = 0.0003 px/us.
        // At 120Hz (8333.33 us/frame -> 100_000, 108_333, 116_667, 125_000 us): expected dY per frame = 2.500 px each!
        f.setTimerMicro(SkinProperty.TIMER_PLAY, 10_000_000L);

        float y0 = f.prepareAndDrawY(10_100_000L);
        float y1 = f.prepareAndDrawY(10_108_333L);
        float y2 = f.prepareAndDrawY(10_116_667L);
        float y3 = f.prepareAndDrawY(10_125_000L);

        float d1 = y0 - y1;
        float d2 = y1 - y2;
        float d3 = y2 - y3;
        near(d1, 2.4999f, 0.01f, "frame 1 step at 8333us");
        near(d2, 2.5002f, 0.01f, "frame 2 step at 8334us");
        near(d3, 2.4999f, 0.01f, "frame 3 step at 8333us");
        // Verify legacy millisecond path exhibits the expected 8ms/8ms/9ms quantization (2.4 / 2.4 / 2.7 px) for contrast.
        float ly0 = f.drawLegacyMsY(10_100L);
        float ly1 = f.drawLegacyMsY(10_108L);
        float ly2 = f.drawLegacyMsY(10_116L);
        float ly3 = f.drawLegacyMsY(10_125L);
        near(ly0 - ly1, 2.4f, 0.01f, "legacy 8ms step");
        near(ly1 - ly2, 2.4f, 0.01f, "legacy 8ms step");
        near(ly2 - ly3, 2.7f, 0.01f, "legacy 9ms sawtooth step");
    }

    private static void testSubMillisecondOriginAndJudgeTiming(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        // Sub-ms origin 10_000_700 us; at 10_100_700 -> 10_101_200 us, true elapsed delta is 500 us (NOT 1000 us!).
        f.setTimerMicro(SkinProperty.TIMER_PLAY, 10_000_700L);
        float yBase = f.prepareAndDrawY(10_100_700L);
        float y500us = f.prepareAndDrawY(10_101_200L);
        near(yBase - y500us, 0.15f, 0.005f, "exact 500us elapsed across ms boundary");

        // Positive judgetiming (+10 ms = +10_000 us -> note closer by 3.0 px).
        f.playerConfig.setJudgetiming(10);
        float yOffset = f.prepareAndDrawY(10_100_700L);
        near(yBase - yOffset, 3.0f, 0.005f, "judgetiming +10ms shifts note by 3.0px");
    }

    private static void testTimer141Fallback(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        // TIMER_PLAY is OFF; timer 141 is ON at 5_000_000 us.
        f.setTimerMicro(SkinProperty.TIMER_PLAY, Long.MIN_VALUE);
        f.setTimerMicro(141, 5_000_000L);
        float y0 = f.prepareAndDrawY(5_100_000L);
        float yHalf = f.prepareAndDrawY(5_104_500L);
        near(y0 - yHalf, 1.35f, 0.005f, "timer 141 fallback uses microsecond precision");
    }

    private static void testPracticeModeFreeze(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        f.setTimerMicro(SkinProperty.TIMER_PLAY, 10_000_000L);
        f.player.state = BMSPlayer.STATE_PRACTICE;
        f.practiceProp.starttime = 500; // 500ms = 500_000us -> note at 2s is 1.5s away -> y = 100 + 450 = 550
        float yA = f.prepareAndDrawY(10_000_000L);
        float yB = f.prepareAndDrawY(10_500_750L);
        near(yA, 550.0f, 0.01f, "practice starttime positions note at 500ms");
        near(yA, yB, 0.0001f, "practice mode ignores live play timer advance");
    }

    private static void testPrepareSnapshotNotReReadOnDraw(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        f.setTimerMicro(SkinProperty.TIMER_PLAY, 10_000_000L);
        // Simulate prepareFramePerSecond > 0: prepare() runs at 10_008_333 us,
        // then timer advances to 10_016_667 us before draw() is called without another prepare().
        f.setNowMicro(10_008_333L);
        f.note.prepare(10_008L, f.player);
        f.setNowMicro(10_016_667L);
        float yDraw1 = f.drawCurrentNoteY();
        float yExpected = f.prepareAndDrawY(10_008_333L);
        near(yDraw1, yExpected, 0.0001f, "draw() uses the microsecond snapshot from prepare(), not a newer timer");
    }

    private static void testReflectionFallbackWithoutPrepare(TextureRegion image) throws Exception {
        var f = new Fixture(image);
        f.setTimerMicro(SkinProperty.TIMER_PLAY, 10_000_000L);
        // Directly set SkinNote.time without calling prepare() (mirroring NoteOffsetCenterTest).
        KeyboardQueueTestSupport.set(f.note, SkinNote.class, "time", 10_008L);
        float yReflected = f.drawCurrentNoteY();
        float yLegacy = f.drawLegacyMsY(10_008L);
        near(yReflected, yLegacy, 0.0001f, "unprepared SkinNote falls back to legacy ms drawLane");
    }

    private static void near(float actual, float expected, float eps, String label) {
        if (!Float.isFinite(actual) || !Float.isFinite(expected) || Math.abs(actual - expected) > eps) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static final class Fixture {
        final PlayerConfig playerConfig = new PlayerConfig();
        final PlayConfig playConfig = new PlayConfig();
        final TextureRegion noteTex;
        final SkinLane lane;
        final SkinNote note;
        final LaneRenderer renderer;
        final TestPlayer player;
        final PlaySkin skin;
        final BMSModel model = new BMSModel();
        final TimerManager timer = new TimerManager();
        final PracticeProperty practiceProp = new PracticeProperty();
        final SkinObjectOffsetCenterTest.RecordingBatch batch = SkinObjectOffsetCenterTest.recordingBatch();
        final Skin.SkinObjectRenderer sprite = SkinObjectOffsetCenterTest.renderer(batch);

        Fixture(TextureRegion image) throws Exception {
            this.noteTex = image;
            playerConfig.setJudgetiming(0);
            playerConfig.setShowpastnote(false);
            playConfig.setHispeed(1.0f);
            playConfig.setEnablelift(false);
            playConfig.setEnablelanecover(false);
            playConfig.setEnableConstant(false);
            playConfig.setNoteVisibility(0);

            var header = new SkinHeader();
            header.setSourceResolution(Resolution.HD);
            header.setDestinationResolution(Resolution.HD);
            skin = new PlaySkin(header);
            skin.setLaneGroupRegion(new Rectangle[0]);

            var controller = KeyboardQueueTestSupport.allocate(MainController.class);
            var offsets = new SkinOffset[SkinProperty.OFFSET_MAX + 1];
            Arrays.setAll(offsets, i -> new SkinOffset());
            KeyboardQueueTestSupport.set(controller, MainController.class, "offset", offsets);

            var practice = KeyboardQueueTestSupport.allocate(PracticeConfiguration.class);
            KeyboardQueueTestSupport.set(practice, PracticeConfiguration.class, "property", practiceProp);

            player = KeyboardQueueTestSupport.allocate(TestPlayer.class);
            player.practiceConfig = practice;
            player.state = BMSPlayer.STATE_PLAY;
            KeyboardQueueTestSupport.set(player, MainState.class, "main", controller);
            KeyboardQueueTestSupport.set(player, MainState.class, "timer", timer);
            KeyboardQueueTestSupport.set(player, MainState.class, "skin", skin);

            var judge = KeyboardQueueTestSupport.allocate(JudgeManager.class);
            player.judge = judge;
            KeyboardQueueTestSupport.set(judge, AbstractJudgeManager.class, "states",
                    judge.initLanes(new LaneProperty(Mode.BEAT_7K), new Lane[1]));
            KeyboardQueueTestSupport.set(judge, AbstractJudgeManager.class, "window",
                    new JudgeProperty.JudgeWindow(JudgeProperty.SEVENKEYS, 100, new int[] {100, 100, 100}));

            renderer = KeyboardQueueTestSupport.allocate(LaneRenderer.class);
            player.laneRenderer = renderer;
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "main", player);
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "config", playerConfig);
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "playconfig", playConfig);
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "model", model);

            model.setMode(Mode.BEAT_7K);
            model.setBpm(120);
            var tl0 = new TimeLine(0.0, 0L, Mode.BEAT_7K.key);
            tl0.setBPM(120);
            tl0.setScroll(1.0);
            var tl1 = new TimeLine(1.0, 2_000_000L, Mode.BEAT_7K.key);
            tl1.setBPM(120);
            tl1.setScroll(1.0);
            tl1.setNote(0, new NormalNote(1));
            var tls = new TimeLine[] {tl0, tl1};
            model.setAllTimeLine(tls);
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "timelines", tls);
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "pos", 0);

            var noteSrc = new SkinSourceImage(noteTex);
            var lnSrcs = new SkinSource[10];
            Arrays.fill(lnSrcs, noteSrc);
            note = new SkinNote(new SkinSource[0], new SkinSource[0][], new SkinSource[0]);
            lane = new SkinLane(noteSrc, lnSrcs, noteSrc, noteSrc, noteSrc);
            lane.setDestination(0, 100, 100, 40, 600, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            lane.region = new Rectangle(100, 100, 40, 600);
            lane.scale = 8;
            lane.dstnote2 = Integer.MIN_VALUE;
            lane.noteImage = noteTex;
            lane.mineImage = new TextureRegion(noteTex);
            lane.hiddenImage = new TextureRegion(noteTex);
            lane.processedImage = new TextureRegion(noteTex);
            lane.longImage = new TextureRegion[10];
            Arrays.fill(lane.longImage, new TextureRegion(noteTex));
            KeyboardQueueTestSupport.set(note, SkinNote.class, "lanes", new SkinLane[] {lane});
            KeyboardQueueTestSupport.set(note, SkinNote.class, "renderer", renderer);
            KeyboardQueueTestSupport.set(note, SkinObject.class, "off", new SkinOffset[0]);
        }

        void setTimerMicro(int id, long us) throws Exception {
            timer.setMicroTimer(id, us);
        }

        void setNowMicro(long us) throws Exception {
            KeyboardQueueTestSupport.set(timer, TimerManager.class, "nowmicrotime", us);
        }

        float prepareAndDrawY(long nowUs) throws Exception {
            setNowMicro(nowUs);
            note.prepare(nowUs / 1000L, player);
            return drawCurrentNoteY();
        }

        float drawCurrentNoteY() throws Exception {
            batch.draws.clear();
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "pos", 0);
            note.draw(sprite);
            Draw d = batch.draws.stream().filter(draw -> draw.image() == noteTex).reduce((a, b) -> b)
                    .orElseThrow(() -> new AssertionError("Expected note draw"));
            return d.y();
        }

        float drawLegacyMsY(long nowMs) throws Exception {
            batch.draws.clear();
            KeyboardQueueTestSupport.set(renderer, LaneRenderer.class, "pos", 0);
            renderer.drawLane(sprite, nowMs, new SkinLane[] {lane}, new SkinOffset[0], 0);
            Draw d = batch.draws.stream().filter(draw -> draw.image() == noteTex).reduce((a, b) -> b)
                    .orElseThrow(() -> new AssertionError("Expected legacy note draw"));
            return d.y();
        }

        private static Object get(Object target, Class<?> owner, String field) throws Exception {
            var f = owner.getDeclaredField(field);
            f.setAccessible(true);
            return f.get(target);
        }
    }

    private static final class TestPlayer extends BMSPlayer {
        JudgeManager judge;
        LaneRenderer laneRenderer;
        PracticeConfiguration practiceConfig;
        int state;

        TestPlayer() { super(null, null); }

        @Override public int getState() { return state; }
        @Override public JudgeManager getJudgeManager() { return judge; }
        @Override public LaneRenderer getLanerender() { return laneRenderer; }
        @Override public PracticeConfiguration getPracticeConfiguration() { return practiceConfig; }
        @Override public boolean isBattle() { return false; }
    }
}
