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
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.play.*;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.ControllerManager;
import com.badlogic.gdx.utils.Array;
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
            multiDeviceOverlapAndBoundaryGuards();
            System.out.println("Phase4CInputLockAndPipelineTest passed (hardwareLatencyMeasured=false, 7F.6.1 multi-device overlap=OK)");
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

    // -------------------------------------------------------------------------
    // Phase 7F.6.1 (T819): Multi-device overlapping LN holds & boundary guards
    // -------------------------------------------------------------------------
    private static void multiDeviceOverlapAndBoundaryGuards() throws Exception {
        final long T_PRESS_A = 2_000_000L;
        final long T_PRESS_B = 2_100_000L;
        final long T_PRESS_C = 2_200_000L;
        final long T_REL_A = 2_300_000L;
        final long T_REL_B = 2_600_000L;
        final long T_REL_FINAL = 3_010_000L;

        Input previousInput = Gdx.input;
        PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(new RawKeyboardQueue());
        set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
        set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
        Gdx.input = polling;

        PlayerConfig player = new PlayerConfig();
        PlayModeConfig mode7 = player.getMode7();
        Arrays.fill(mode7.getKeyboardConfig().getKeyAssign(), -1);
        mode7.getKeyboardConfig().getKeyAssign()[0] = Input.Keys.Z;
        mode7.getKeyboardConfig().getKeyAssign()[1] = Input.Keys.S;
        mode7.getKeyboardConfig().setDuration(0);
        mode7.getKeyboardConfig().getMouseScratchConfig().setMouseScratchEnabled(false);

        BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(new Config(), player, new Array<Controller>());
        try {
            ControllerConfig c1Cfg = new ControllerConfig(new int[] { 0, 1, -1, -1, -1, -1, -1, -1, -1 }, -1, -1);
            c1Cfg.setName("OverlapCtrl1");
            c1Cfg.setDuration(0);
            ControllerConfig c2Cfg = new ControllerConfig(new int[] { 0, 1, -1, -1, -1, -1, -1, -1, -1 }, -1, -1);
            c2Cfg.setName("OverlapCtrl2");
            c2Cfg.setDuration(0);

            BMControllerInputProcessor ctrl1 = new BMControllerInputProcessor(input, "OverlapCtrl1", null, c1Cfg);
            BMControllerInputProcessor ctrl2 = new BMControllerInputProcessor(input, "OverlapCtrl2", null, c2Cfg);
            ctrl1.setEnable(true);
            ctrl2.setEnable(true);
            set(input, BMSPlayerInputProcessor.class, "bminput", new BMControllerInputProcessor[] { ctrl1, ctrl2 });

            KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
            kb.setConfig(mode7.getKeyboardConfig());
            MidiInputProcessor midi = (MidiInputProcessor) field(input, "midiinput");

            // Local emitter interface for clean parameterized single & multi-source overlap checks.
            @FunctionalInterface
            interface EdgeEmitter {
                void emit(int lane, long time, boolean pressed);
            }
            EdgeEmitter emitKb = (lane, t, p) -> input.keyboardKeyChanged(t, lane, p);
            EdgeEmitter emitC1 = (lane, t, p) -> input.controllerKeyChanged(ctrl1, t, lane, p);
            EdgeEmitter emitC2 = (lane, t, p) -> input.controllerKeyChanged(ctrl2, t, lane, p);
            EdgeEmitter emitMs = (lane, t, p) -> input.mouseScratchKeyChanged(kb, t, lane, p);
            EdgeEmitter emitMidi = (lane, t, p) -> input.keyChanged(midi, t, lane, p);

            // Helper: reset clean armed judge window for lane 0 & 1
            Runnable resetArmed = () -> {
                input.setOverlayInput(false);
                input.setEnable(true);
                input.resetAllKeyState();
                input.setStartTime(1_000_000L);
                input.beginInputJudge(new int[] { 0, 1 }, new int[] { 0, 1 }, new int[] { 0, 1 }, false);
                drainAndApply(input);
            };

            // 1) Single-device baselines: Keyboard, Controller 1, Controller 2, MIDI
            String[] singleNames = { "Keyboard", "Controller1", "Controller2", "MIDI" };
            EdgeEmitter[] singleEmitters = { emitKb, emitC1, emitC2, emitMidi };
            for (int s = 0; s < singleNames.length; s++) {
                resetArmed.run();
                singleEmitters[s].emit(0, T_PRESS_A, true);
                check(input.getKeyState(0), singleNames[s] + " baseline press sets keystate=true");
                var pressBatch = drainAndApply(input);
                check(pressBatch.size == 1 && pressBatch.keys[0] == 0 && pressBatch.pressed[0]
                                && pressBatch.times[0] == T_PRESS_A,
                        singleNames[s] + " baseline press queued once at T_PRESS_A");
                check(input.getJudgeEventQueue().held(0), singleNames[s] + " baseline queue held(0)=true");

                singleEmitters[s].emit(0, T_REL_FINAL, false);
                check(!input.getKeyState(0), singleNames[s] + " baseline release sets keystate=false");
                var relBatch = drainAndApply(input);
                check(relBatch.size == 1 && relBatch.keys[0] == 0 && !relBatch.pressed[0]
                                && relBatch.times[0] == T_REL_FINAL,
                        singleNames[s] + " baseline release queued once at T_REL_FINAL");
                check(!input.getJudgeEventQueue().held(0), singleNames[s] + " baseline queue held(0)=false");

                KeyInputLog[] log = input.getKeyInputLog();
                check(log.length == 2
                                && log[0].isPressed() && log[0].getTime() == T_PRESS_A && log[0].getKeycode() == 0
                                && !log[1].isPressed() && log[1].getTime() == T_REL_FINAL && log[1].getKeycode() == 0,
                        singleNames[s] + " baseline keylog must have exact [+2000ms, -3010ms]");
            }

            // 2) Two-source overlapping holds across ALL device pairs & orders:
            //    Press A @ 2000ms, Press B @ 2100ms, Release A @ 2300ms (MUST stay held, 0 release),
            //    Release B @ 3010ms (MUST emit single release @ 3010ms & held(0)=false)
            Object[][] pairs = {
                    { "KB+C1", emitKb, emitC1 },
                    { "C1+KB", emitC1, emitKb },
                    { "C1+C2", emitC1, emitC2 },
                    { "C2+C1", emitC2, emitC1 },
                    { "KB+MouseScratch", emitKb, emitMs },
                    { "MouseScratch+KB", emitMs, emitKb },
                    { "KB+MIDI", emitKb, emitMidi },
                    { "MIDI+KB", emitMidi, emitKb }
            };
            for (Object[] pair : pairs) {
                String label = (String) pair[0];
                EdgeEmitter first = (EdgeEmitter) pair[1];
                EdgeEmitter second = (EdgeEmitter) pair[2];

                resetArmed.run();
                first.emit(0, T_PRESS_A, true);
                check(input.getKeyState(0), label + ": press A -> keystate=true");
                var b1 = drainAndApply(input);
                check(b1.size == 1 && b1.pressed[0] && b1.times[0] == T_PRESS_A, label + ": press A queued");
                check(input.getJudgeEventQueue().held(0), label + ": held(0)=true after A press");

                second.emit(0, T_PRESS_B, true);
                check(input.getKeyState(0), label + ": press B -> keystate remains true");
                var b2 = drainAndApply(input);
                check(b2.size == 0, label + ": overlapping press B emits 0 duplicate queue edges");
                check(input.getKeyInputLog().length == 1, label + ": overlapping press B emits 0 duplicate keylog edges");

                first.emit(0, T_REL_A, false);
                check(input.getKeyState(0), label + ": release A while B held MUST keep keystate=true");
                var b3 = drainAndApply(input);
                check(b3.size == 0, label + ": release A while B held MUST emit 0 queue release edges");
                check(input.getJudgeEventQueue().held(0), label + ": held(0) MUST remain true after A release");
                check(input.getKeyInputLog().length == 1, label + ": release A while B held MUST emit 0 keylog release");

                second.emit(0, T_REL_FINAL, false);
                check(!input.getKeyState(0), label + ": release B (last source) MUST flip keystate=false");
                var b4 = drainAndApply(input);
                check(b4.size == 1 && b4.keys[0] == 0 && !b4.pressed[0] && b4.times[0] == T_REL_FINAL,
                        label + ": final release MUST emit single queue release at T_REL_FINAL");
                check(!input.getJudgeEventQueue().held(0), label + ": held(0) MUST become false after final release");

                KeyInputLog[] log = input.getKeyInputLog();
                check(log.length == 2
                                && log[0].isPressed() && log[0].getTime() == T_PRESS_A
                                && !log[1].isPressed() && log[1].getTime() == T_REL_FINAL,
                        label + ": keylog must contain exactly [+2000ms, -3010ms]");
            }

            // Also verify MIDI-only lane (lane 5, NOT assigned on KB/Controller -> non-queued in JudgeEventQueue)
            // stays non-queued without breaking keystate/keylog
            resetArmed.run();
            check(!input.getJudgeEventQueue().isQueued(5), "lane 5 must not be queued in JudgeEventQueue");
            emitMidi.emit(5, T_PRESS_A, true);
            check(input.getKeyState(5), "MIDI-only non-queued lane press sets keystate=true");
            emitMidi.emit(5, T_REL_FINAL, false);
            check(!input.getKeyState(5) && drainAndApply(input).size == 0 && input.getKeyInputLog().length == 2,
                    "MIDI-only non-queued lane updates keystate & keylog without queueing");

            // 3) 3-source overlap: Keyboard + Controller 1 + MIDI
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            check(drainAndApply(input).size == 1 && input.getKeyState(0), "3-src: KB press");
            emitC1.emit(0, T_PRESS_B, true);
            emitMidi.emit(0, T_PRESS_C, true);
            check(drainAndApply(input).size == 0 && input.getKeyInputLog().length == 1, "3-src: C1+MIDI overlap quiet");
            emitKb.emit(0, T_REL_A, false);
            check(input.getKeyState(0) && drainAndApply(input).size == 0 && input.getKeyInputLog().length == 1,
                    "3-src: KB release keeps lane held (C1+MIDI still held)");
            emitC1.emit(0, T_REL_B, false);
            check(input.getKeyState(0) && drainAndApply(input).size == 0 && input.getKeyInputLog().length == 1,
                    "3-src: C1 release keeps lane held (MIDI still held)");
            emitMidi.emit(0, T_REL_FINAL, false);
            var b3Final = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && b3Final.size == 1 && !b3Final.pressed[0] && b3Final.times[0] == T_REL_FINAL,
                    "3-src: final MIDI release delivers single release at T_REL_FINAL and clears queue held(0)");
            check(input.getKeyInputLog().length == 2 && input.getKeyInputLog()[1].getTime() == T_REL_FINAL,
                    "3-src: keylog has exact 2 edges [+2000ms, -3010ms]");

            // 4) Boundary: Window focus loss (!active) while Controller 1 + Keyboard BOTH hold lane 0
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            emitC1.emit(0, T_PRESS_B, true);
            check(drainAndApply(input).size == 1 && input.getKeyState(0), "focus-loss setup: KB+C1 held");
            input.windowActivityChanged(false);
            var focusRel = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0),
                    "focus-loss clears keystate & queue held(0)");
            check(focusRel.size == 1 && focusRel.keys[0] == 0 && !focusRel.pressed[0],
                    "focus-loss emits single clean release for dual-held lane");
            check(input.getKeyInputLog().length == 2 && !input.getKeyInputLog()[1].isPressed(),
                    "focus-loss appends single release to keylog");
            // Restore focus -> fresh single-source KB press + release must NOT be stuck by old C1 bit!
            input.windowActivityChanged(true);
            emitKb.emit(0, 4_000_000L, true);
            check(input.getKeyState(0) && drainAndApply(input).size == 1, "post-focus-restore fresh KB press");
            emitKb.emit(0, 4_100_000L, false);
            var postFocusRel = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && postFocusRel.size == 1 && !postFocusRel.pressed[0],
                    "post-focus-restore single KB release succeeds with zero stuck controller bit");

            // 5) Boundary: overlayInput == true
            // 5a) Public setOverlayInput(true) releases dual-held lane cleanly via updateInputActivity() and ignores new presses
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            emitC1.emit(0, T_PRESS_B, true);
            check(drainAndApply(input).size == 1 && input.getKeyState(0), "overlay public setup: KB+C1 held");
            input.setOverlayInput(true);
            var overlayAutoRel = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && overlayAutoRel.size == 1 && overlayAutoRel.keys[0] == 0 && !overlayAutoRel.pressed[0],
                    "setOverlayInput(true) releases dual-held lane cleanly once");
            emitC2.emit(0, 2_250_000L, true);
            emitKb.emit(1, 2_250_000L, true);
            check(!input.getKeyState(0) && !input.getKeyState(1) && drainAndApply(input).size == 0,
                    "setOverlayInput(true) ignores new presses on lane 0 and lane 1");
            input.setOverlayInput(false);
            // Fresh single KB press+release after overlay closes has zero stuck bits
            emitKb.emit(0, 4_500_000L, true);
            emitKb.emit(0, 4_600_000L, false);
            var afterOverlay = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && afterOverlay.size == 2 && afterOverlay.pressed[0] && !afterOverlay.pressed[1],
                    "post-setOverlayInput(false) single KB press+release has zero stuck bits");

            // 5b) Direct overlayInput flag guard in applySourceEdge: ignores new presses (no source bit set)
            //     while releases still clear source bits and release cleanly when last source releases
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            emitC1.emit(0, T_PRESS_B, true);
            check(drainAndApply(input).size == 1 && input.getKeyState(0), "overlay guard setup: KB+C1 held");
            set(input, BMSPlayerInputProcessor.class, "overlayInput", true);
            emitC2.emit(0, 2_250_000L, true);
            emitKb.emit(1, 2_250_000L, true);
            check(!input.getKeyState(1) && drainAndApply(input).size == 0,
                    "overlayInput ignores new presses on unheld lane 1");
            emitKb.emit(0, T_REL_A, false);
            check(input.getKeyState(0) && drainAndApply(input).size == 0,
                    "overlayInput allows KB release without prematurely dropping C1 hold");
            emitC1.emit(0, T_REL_FINAL, false);
            var overlayRel = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && overlayRel.size == 1 && !overlayRel.pressed[0] && overlayRel.times[0] == T_REL_FINAL,
                    "overlayInput releases lane cleanly when last pre-overlay source releases (no stuck C2 bit)");
            set(input, BMSPlayerInputProcessor.class, "overlayInput", false);

            // 6) Boundary: resetAllKeyState() clears all source bits cleanly
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            emitC1.emit(0, T_PRESS_B, true);
            input.resetAllKeyState();
            check(!input.getKeyState(0), "resetAllKeyState clears keystate");
            input.beginInputJudge(new int[] { 0 }, new int[] { 0 }, false);
            emitKb.emit(0, 5_000_000L, true);
            emitKb.emit(0, 5_100_000L, false);
            var afterReset = drainAndApply(input);
            check(!input.getKeyState(0) && !input.getJudgeEventQueue().held(0)
                            && afterReset.size == 2 && afterReset.pressed[0] && !afterReset.pressed[1],
                    "post-resetAllKeyState single KB press+release has zero stuck C1 bit");

            // 7) Boundary: setPlayConfig(...) clears trailing lanes (i >= kbkeys.length) including source masks
            resetArmed.run();
            int trailingLane = 20;
            check(trailingLane >= mode7.getKeyboardConfig().getKeyAssign().length, "lane 20 is trailing for 7K");
            emitKb.emit(trailingLane, T_PRESS_A, true);
            emitC1.emit(trailingLane, T_PRESS_B, true);
            check(input.getKeyState(trailingLane), "trailing lane 20 dual-held before setPlayConfig");
            input.setPlayConfig(mode7);
            check(!input.getKeyState(trailingLane), "setPlayConfig clears trailing lane 20 keystate");
            emitKb.emit(trailingLane, 6_000_000L, true);
            emitKb.emit(trailingLane, 6_100_000L, false);
            check(!input.getKeyState(trailingLane),
                    "trailing lane 20 single KB release succeeds after setPlayConfig (no stuck C1 bit)");

            // 8) Boundary: replayInput / setKeyState(...) parity (including overriding prior live source bits)
            resetArmed.run();
            emitKb.emit(0, T_PRESS_A, true);
            emitC1.emit(0, T_PRESS_B, true);
            input.resetAllKeyState();
            input.setStartTime(1_000_000L);
            input.beginInputJudge(new int[] { 0 }, null, true);
            drainAndApply(input);
            input.setKeyState(0, true, T_PRESS_A);
            check(input.getKeyState(0), "replay setKeyState(true) sets keystate=true");
            var repPress = drainAndApply(input);
            check(repPress.size == 1 && repPress.pressed[0] && repPress.times[0] == T_PRESS_A
                            && input.getJudgeEventQueue().held(0),
                    "replay setKeyState(true) queues press cleanly");
            input.setKeyState(0, false, T_REL_FINAL);
            check(!input.getKeyState(0), "replay setKeyState(false) sets keystate=false");
            var repRel = drainAndApply(input);
            check(repRel.size == 1 && !repRel.pressed[0] && repRel.times[0] == T_REL_FINAL
                            && !input.getJudgeEventQueue().held(0),
                    "replay setKeyState(false) queues release cleanly");
        } finally {
            input.dispose();
            Gdx.input = previousInput;
        }
    }

    private static JudgeEventQueue.Batch drainAndApply(BMSPlayerInputProcessor input) {
        var batch = new JudgeEventQueue.Batch();
        var q = input.getJudgeEventQueue();
        q.drain(batch);
        for (int i = 0; i < batch.size; i++) {
            q.apply(batch.keys[i], batch.pressed[i]);
        }
        return batch;
    }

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
