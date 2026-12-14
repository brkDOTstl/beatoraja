package bms.player.beatoraja.input;

import java.lang.reflect.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.*;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.audio.*;
import bms.player.beatoraja.input.controller.*;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.play.*;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.controllers.ControllerManager;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;
import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

/** Real input adapters and judgment, with fake devices, controlled clocks and a software-only audio sink. */
public final class Phase4CInputLockAndPipelineTest {
    public static void main(String[] args) throws Exception {
        Input previous = Gdx.input;
        Runnable runner = BMSPlayerInputProcessor.controllerPollRunner;
        try {
            Gdx.input = (Input) Proxy.newProxyInstance(Input.class.getClassLoader(), new Class<?>[]{Input.class},
                    (proxy, method, arguments) -> method.getReturnType() == boolean.class ? false
                            : method.getReturnType() == int.class ? 0 : null);
            for (boolean sdl : new boolean[]{false, true}) {
                nativeBoundaries(sdl);
                unplugAndClose(sdl);
            }
            BMSPlayerInputProcessor.controllerPollRunner = null;
            PulseMixer sink = new PulseMixer();
            pipeline(sink, false, 1);
            pipeline(sink, true, 2);
            System.out.println("Phase4CInputLockAndPipelineTest passed (hardwareLatencyMeasured=false)");
        } finally {
            BMSPlayerInputProcessor.controllerPollRunner = runner;
            Gdx.input = previous;
        }
    }

    private static void nativeBoundaries(boolean sdl) throws Exception {
        try (var f = new Fixture(sdl)) {
            var input = f.input;
            var keyboard = input.getKeyBoardInputProcesseor();
            f.press(true);
            long before = System.nanoTime() / 1000 - input.getStartTime();
            long entered = f.blockedPoll(() -> {
                keyboard.isOverlayTogglePressed();
                keyboard.consumeShortcut(KeyboardShortcut.ADJUST_SKIN);
            });
            var first = f.drain();
            check(first.size == 1 && first.pressed[0] && first.keys[0] == 1, "fresh edge");
            check(first.times[0] >= before && first.times[0] <= entered / 1000 - input.getStartTime(),
                    "controller used end of native read as input time");
            // A release during a clock ABA must not leave an accepted LN down.
            f.press(false);
            f.blockedPoll(() -> { input.setStartTime(1234); input.setStartTime(1); });
            check(f.drain().size == 0, "stale clock edge");
            input.poll();
            check(!input.getKeyState(1) && f.drain().size == 1, "held-key release after clock boundary");

            Runnable[] changes = {
                    () -> { input.windowActivityChanged(false); input.windowActivityChanged(true); },
                    () -> { input.setOverlayInput(true); input.setOverlayInput(false); },
                    () -> { input.setStartTime(2222); input.setStartTime(1); },
                    () -> input.setControllerConfig(new ControllerConfig[]{f.binding}),
                    () -> input.rebindMusicSelectInputs(f.player.getMode7()),
                    () -> { input.setEnable(false); input.setEnable(true); },
                    () -> { input.endInputJudge(); input.beginInputJudge(null, new int[]{1}, true);
                            input.endInputJudge(); input.beginInputJudge(null, null, false); },
                    () -> BMSPlayerInputProcessor.controllerPollRunner = () -> f.runner.run()
            };
            for (int i = 0; i < changes.length; i++) {
                f.press(true);
                f.blockedPoll(changes[i]);
                check(f.drain().size == 0 && !input.getKeyState(1), "old edge escaped boundary " + i);
                input.poll();
                input.poll();
                check(f.drain().size == 0 && !input.getKeyState(1), "held button became a press " + i);
                f.press(false);
                input.poll();
                check(f.drain().size == 0, "unpaired release " + i);
                f.press(true);
                input.poll();
                var fresh = f.drain();
                check(fresh.size == 1 && fresh.keys[0] == 1 && fresh.pressed[0], "new press lost " + i);
                f.press(false);
                input.poll();
                var up = f.drain();
                check(up.size == 1 && !up.pressed[0] && !input.getKeyState(1), "new release lost " + i);
                input.resetKeyChangedTime(1);
            }
        }
    }

    private static void unplugAndClose(boolean sdl) throws Exception {
        try (var f = new Fixture(sdl)) {
            f.press(true);
            f.input.poll();
            check(f.drain().size == 1 && f.input.getKeyState(1), "held before disconnect");
            f.blockedPoll(() -> f.connected = false);
            check(!f.input.getKeyState(1) && f.drain().size == 1, "disconnect must release");
            f.press(false);
            f.connected = true;
            f.input.poll();
            check(f.drain().size == 0, "unexpected reconnect edge");
            f.gate = new Gate();
            f.input.startPolling();
            check(f.gate.entered.await(2, TimeUnit.SECONDS), "poll worker did not enter device");
            FutureTask<Void> shutdown = thread(f.input::dispose);
            try {
                check(f.gate.interrupted.await(2, TimeUnit.SECONDS), "shutdown must request worker stop");
                check(f.closes.get() == 0, "device closed in flight");
            } finally {
                f.gate.release.countDown();
            }
            shutdown.get(3, TimeUnit.SECONDS);
            f.drainOwner();
            check(f.closes.get() == 1, "native cleanup once after polling");
        }
    }

    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        volatile long time;
        void await() {
            time = System.nanoTime();
            entered.countDown();
            while (true) {
                try {
                    check(release.await(5, TimeUnit.SECONDS), "device gate exceeded deadline");
                    return;
                } catch (InterruptedException ignored) {
                    interrupted.countDown(); // simulate a native read that cannot be interrupted
                }
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        final PlayerConfig player = new PlayerConfig();
        final ControllerConfig binding = player.getMode7().getController()[0];
        final AtomicInteger closes = new AtomicInteger();
        final ConcurrentLinkedQueue<Runnable> posted = new ConcurrentLinkedQueue<>();
        final Runnable previous = BMSPlayerInputProcessor.controllerPollRunner;
        final Runnable runner;
        final BMSPlayerInputProcessor input;
        final JInputControllerCompatibilityTest.FakeDevice jinput;
        final Object sdlSource;
        volatile boolean connected = true;
        volatile Gate gate;

        Fixture(boolean sdl) throws Exception {
            ControllerManager manager;
            if (sdl) {
                jinput = null;
                Class<?> sourceType = Class.forName("bms.player.beatoraja.input.controller.SdlRawSource");
                Class<?> fake = Class.forName(SdlRawControllerTest.class.getName() + "$Fake");
                sdlSource = construct(fake, new Class<?>[]{boolean.class}, true);
                Object proxy = Proxy.newProxyInstance(sourceType.getClassLoader(), new Class<?>[]{sourceType},
                        (o, method, args) -> {
                            if (method.getName().equals("update")) awaitDevice();
                            if (method.getName().equals("connected")) return connected;
                            if (method.getName().equals("close")) closes.incrementAndGet();
                            method.setAccessible(true);
                            return method.invoke(sdlSource, args);
                        });
                manager = (ControllerManager) construct(SdlRawControllerManager.class,
                        new Class<?>[]{sourceType, Consumer.class, boolean.class}, proxy,
                        (Consumer<Runnable>) posted::add, true);
            } else {
                sdlSource = null;
                jinput = new JInputControllerCompatibilityTest.FakeDevice(2, 2);
                var type = net.java.games.input.Controller.class;
                var proxy = (net.java.games.input.Controller) Proxy.newProxyInstance(type.getClassLoader(),
                        new Class<?>[]{type}, (o, method, args) -> {
                            if (method.getName().equals("poll")) {
                                awaitDevice();
                                if (!connected) return false;
                            }
                            return method.invoke(jinput.device, args);
                        });
                manager = JInputControllerCompatibilityTest.createManager(new net.java.games.input.Controller[]{proxy},
                        () -> {}, closes::incrementAndGet, posted::add);
            }
            runner = (Runnable) field(manager, "pollRunner");
            BMSPlayerInputProcessor.controllerPollRunner = runner;
            Arrays.fill(player.getMode14().getKeyboardConfig().getKeyAssign(), -1);
            binding.setName("Raw device");
            binding.setDuration(0);
            Arrays.fill(binding.getKeyAssign(), -1);
            binding.getKeyAssign()[1] = 0;
            input = KeyboardQueueTestSupport.input(new Config(), player, manager.getControllers());
            input.setControllerConfig(new ControllerConfig[]{binding});
            input.setStartTime(1);
            input.beginInputJudge(null, null, false);
            input.poll();
            drain();
        }

        private void awaitDevice() {
            Gate block = gate;
            if (block != null) block.await();
            check(closes.get() == 0, "read after native close");
        }

        void press(boolean down) throws Exception {
            if (jinput != null) jinput.buttons[0] = down;
            else {
                Method press = sdlSource.getClass().getDeclaredMethod("press", int.class, boolean.class);
                press.setAccessible(true);
                press.invoke(sdlSource, 0, down);
            }
        }

        long blockedPoll(Runnable action) throws Exception {
            Gate block = gate = new Gate();
            FutureTask<Void> poll = thread(input::poll);
            try {
                check(block.entered.await(2, TimeUnit.SECONDS), "controller did not start");
                thread(action).get(1, TimeUnit.SECONDS);
                check(!poll.isDone(), "poll must still be blocked");
            } finally {
                block.release.countDown();
                poll.get(3, TimeUnit.SECONDS);
                gate = null;
            }
            return block.time;
        }

        JudgeEventQueue.Batch drain() {
            var batch = new JudgeEventQueue.Batch();
            var q = input.getJudgeEventQueue();
            q.drain(batch);
            for (int i = 0; i < batch.size; i++) q.apply(batch.keys[i], batch.pressed[i]);
            return batch;
        }

        void drainOwner() {
            Runnable task;
            while ((task = posted.poll()) != null) task.run();
        }

        @Override public void close() {
            if (gate != null) gate.release.countDown();
            input.dispose();
            drainOwner();
            BMSPlayerInputProcessor.controllerPollRunner = previous;
            check(closes.get() == 1, "duplicate close or leaked device");
        }
    }

    private static FutureTask<Void> thread(Runnable action) {
        var task = new FutureTask<Void>(action, null);
        Thread worker = new Thread(task);
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    private static Object field(Object instance, String name) throws Exception {
        Field f = instance.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(instance);
    }

    private static Object construct(Class<?> type, Class<?>[] params, Object... args) throws Exception {
        Constructor<?> ctor = type.getDeclaredConstructor(params);
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    // Use the existing synthetic one-note chart and its actual judge thread. The
    // only replacement is the AudioDriver sink: each note has a distinct impulse.
    private static void pipeline(PulseMixer sink, boolean rawMode, int eventId) throws Exception {
        var raw = rawMode ? new RawKeyboardQueue() : null;
        var polling = KeyboardQueueTestSupport.headlessRawPollingInput(raw);
        Gdx.input = polling;
        Method fixture = KeyboardJudgeCompatibilityTest.class.getDeclaredMethod("normal", boolean.class);
        fixture.setAccessible(true);
        Object game = fixture.invoke(null, true);
        var player = (BMSPlayer) field(game, "player");
        var model = (BMSModel) field(game, "model");
        var input = (BMSPlayerInputProcessor) field(game, "input");
        var judge = (AbstractJudgeManager) field(game, "judge");
        var config = new KeyboardConfig(Mode.BEAT_7K, true);
        Arrays.fill(config.getKeyAssign(), -1);
        config.getKeyAssign()[0] = Input.Keys.Z;
        config.setDuration(0);
        config.getMouseScratchConfig().setMouseScratchEnabled(false);
        input.setKeyboardConfig(config);
        long origin = System.nanoTime() / 1000 - 1_000_000L;
        input.setStartTime(origin);
        input.beginInputJudge(null, null, false);
        new BMSPlayer.PlayerProperty(null, judge, player.getGauge(), null);
        var clock = new AtomicLong(10_000_000_000L);
        var timer = new TimerManager(clock::get);
        timer.setMainState(null);
        timer.update();
        timer.setMicroTimer(TIMER_PLAY, 0);
        timer.startPlayClock(0, 0, 100);
        set(player, MainState.class, "timer", timer);
        var pulse = new Pulse(eventId, rawMode, model.getAllTimeLines()[0].getNote(0));
        set(judge, AbstractJudgeManager.class, "keysound", sink.driver(pulse));
        Class<?> processor = Class.forName("bms.player.beatoraja.play.KeyInputProccessor");
        Object instance = construct(processor, new Class<?>[]{BMSPlayer.class, LaneProperty.class},
                player, player.getLaneProperty());
        Thread worker = (Thread) construct(Class.forName(processor.getName() + "$JudgeThread"),
                new Class<?>[]{processor, TimeLine[].class, KeyInputLog[].class, long.class},
                instance, model.getAllTimeLines(), null, 0L);
        worker.setDaemon(true);
        var failure = new AtomicReference<Throwable>();
        worker.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
        var keys = new AtomicIntegerArray(256);
        var keyboard = input.getKeyBoardInputProcesseor();
        var legacy = polling.getKeyboardEvents();
        legacy.publish(true, keys);
        keyboard.poll(999_999, origin);
        check(input.getJudgeEventQueue().available() == 0, "neutral input");
        pulse.edge = System.nanoTime();
        if (rawMode) {
            raw.offerRawScancode(0x2c, Input.Keys.Z, true, pulse.edge, raw.currentSessionEpoch());
        } else {
            legacy.offer(Input.Keys.Z, true, pulse.edge);
            keyboard.poll(1_000_000, origin);
            check(input.getJudgeEventQueue().available() == 0, "legacy snapshot boundary");
            keys.set(Input.Keys.Z, 1);
            legacy.publish(true, keys);
        }
        long now = System.nanoTime() / 1000 - origin;
        keyboard.poll(now, origin);
        check(input.getJudgeEventQueue().available() == 1, "one edge for this note");
        clock.addAndGet(now * 1000L);
        worker.start();
        try {
            check(pulse.submitted.await(2, TimeUnit.SECONDS), "missing judge hit: " + failure.get());
            check(pulse.caller == worker && pulse.id == eventId - 1, "voice ID or judgment thread mismatch");
            if (!pulse.inFlight) sink.mix(pulse);
            pulse.blockDone.get(2, TimeUnit.SECONDS);
            check(pulse.output[0] == pulse.amplitude && pulse.output[1] == pulse.amplitude, "wrong first audible block");
            for (int i = 2; i < pulse.output.length; i++) check(pulse.output[i] == 0f, "unexpected sample");
            check(pulse.edge <= pulse.judged && pulse.judged <= pulse.put && pulse.put <= pulse.end,
                    "invalid software event ordering");
            check((pulse.start < pulse.put) == pulse.inFlight, "block attribution");
            System.out.printf("synthetic event=%d raw=%s voiceId=%d inFlight=%s edgeToJudgeCallbackUs=%d putToMixEndUs=%d hardwareLatencyMeasured=false%n",
                    eventId, rawMode, pulse.id, pulse.inFlight, (pulse.judged - pulse.edge) / 1000, (pulse.end - pulse.put) / 1000);
        } finally {
            clock.addAndGet(30_000_000_000L);
            worker.join(2000);
            check(!worker.isAlive() && failure.get() == null, "judge shutdown: " + failure.get());
        }
    }

    private static final class Pulse {
        final Note note;
        final boolean inFlight;
        final float amplitude;
        final float[] output = new float[256];
        final CountDownLatch submitted = new CountDownLatch(1);
        final CompletableFuture<Void> blockDone = new CompletableFuture<>();
        long edge, start, judged, put, end, id = -1;
        Thread caller;

        Pulse(int event, boolean inFlight, Note note) {
            this.note = note;
            this.inFlight = inFlight;
            amplitude = event * .125f;
        }
    }

    private static final class PulseMixer {
        final Object mixer, slots;
        final Method put, mix;

        PulseMixer() throws Exception {
            Class<?> type = Class.forName("bms.player.beatoraja.audio.AudioMixer");
            mixer = construct(type, new Class<?>[]{int.class, int.class}, 4, 2);
            slots = field(mixer, "inputs");
            put = type.getDeclaredMethod("put", PCM.class, int.class, float.class, float.class, boolean.class, AudioBus.class);
            mix = type.getDeclaredMethod("mix", float[].class, int.class, float.class, int.class);
            put.setAccessible(true);
            mix.setAccessible(true);
            mix.invoke(mixer, new float[256], 128, 1f, 48000);
        }

        AudioDriver driver(Pulse pulse) throws Exception {
            var pcm = construct(FloatPCM.class, new Class<?>[]{int.class, int.class, int.class, int.class, float[].class},
                    1, 48000, 0, 1, new float[]{pulse.amplitude});
            return (AudioDriver) Proxy.newProxyInstance(AudioDriver.class.getClassLoader(), new Class<?>[]{AudioDriver.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("play") && args[0] == pulse.note) {
                            pulse.caller = Thread.currentThread();
                            pulse.judged = System.nanoTime();
                            synchronized (slots) {
                                if (pulse.inFlight) {
                                    // Force the mix block to start before put, but acquire the voice lock afterwards.
                                    var block = new Thread(() -> mix(pulse), "synthetic audio block");
                                    block.setDaemon(true);
                                    block.start();
                                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                                    while (block.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline)
                                        Thread.onSpinWait();
                                    check(block.getState() == Thread.State.BLOCKED, "block did not attempt voice lock");
                                }
                                check(pulse.id == -1, "duplicate hit");
                                pulse.id = (long)put.invoke(mixer, pcm, 0, 1f, 1f, false, AudioBus.KEY);
                                pulse.put = System.nanoTime();
                            }
                            pulse.submitted.countDown();
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == float.class) return 1f;
                        return null;
                    });
        }

        void mix(Pulse pulse) {
            try {
                pulse.start = System.nanoTime();
                mix.invoke(mixer, pulse.output, 128, 1f, 48000);
                pulse.end = System.nanoTime();
                pulse.blockDone.complete(null);
            } catch (Throwable e) {
                pulse.blockDone.completeExceptionally(e);
            }
        }
    }
}
