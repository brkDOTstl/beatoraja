package bms.player.beatoraja.input;

import bms.player.beatoraja.input.mouse.SkinMouseInput;

import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.input.keyboard.WindowsRawKeyboard;

import java.lang.reflect.Field;
import java.util.Arrays;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.input.midi.MidiInputTestSupport;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.utils.Array;

/** Test-only constructor bypass: never initializes MIDI, IR, user databases or audio devices. */
public final class KeyboardQueueTestSupport {
    private KeyboardQueueTestSupport() {}

    public static BMSPlayerInputProcessor input(Config config, PlayerConfig player, Array<Controller> controllers) {
        return new BMSPlayerInputProcessor(config, player, controllers, MidiInputTestSupport::withoutDevices);
    }

    public static void windowActivityChanged(BMSPlayerInputProcessor input, boolean active) {
        input.windowActivityChanged(active);
    }

    public static boolean matchesControllerName(String configured, String detected) {
        return BMSPlayerInputProcessor.matchesControllerName(configured, detected);
    }

    public static JudgeEventQueue judgeQueue(int capacity) {
        return new JudgeEventQueue(capacity);
    }

    public static KeyboardJudgeQueue keyboardJudgeQueue(int capacity) {
        return new KeyboardJudgeQueue(capacity);
    }

    public static InputDiagnostics inputDiagnostics() { return new InputDiagnostics(false); }

    public static PollingLwjgl3Input windowsKeyboardInput(com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window window) {
        return new PollingLwjgl3Input(window, null, true, true);
    }

    public static void setTestRawKeyboardQueue(PollingLwjgl3Input input, RawKeyboardQueue queue) {
        input.setTestRawKeyboardQueue(queue);
    }

    public static WindowsRawKeyboard getWindowsRawKeyboard(PollingLwjgl3Input input) {
        return input.getWindowsRawKeyboardForTest();
    }

    public static void setOverlayActive(PollingLwjgl3Input input, boolean active) {
        input.setOverlayActive(active);
    }

    public static void windowActivity(PollingLwjgl3Input input, boolean focused, boolean minimized) {
        input.windowActivity(focused, minimized);
    }

    /** Allocates a headless PollingLwjgl3Input stub backed by a synthetic RawKeyboardQueue (no GLFW window). */
    public static PollingLwjgl3Input headlessRawPollingInput(RawKeyboardQueue queue) throws Exception {
        PollingLwjgl3Input input = allocate(PollingLwjgl3Input.class);
        Class<?> type = PollingLwjgl3Input.class;
        set(input, type, "owner", new Thread("fake-glfw-owner"));
        set(input, type, "keys", new java.util.concurrent.atomic.AtomicIntegerArray(256));
        set(input, type, "buttons", new java.util.concurrent.atomic.AtomicIntegerArray(5));
        set(input, type, "scratch", new PollingLwjgl3Input.MouseDeltas());
        set(input, type, "scratchGeometry", new bms.player.beatoraja.input.mouse.MouseScratchGeometry());
        set(input, type, "scratchPosition", new bms.player.beatoraja.input.mouse.MouseScratchPosition());
        set(input, type, "keyboardEvents", new bms.player.beatoraja.input.keyboard.KeyboardEventQueue());
        set(input, type, "assignedKeyboardKeys", new int[0]);
        set(input, type, "windowInputActive", true);
        input.setTestRawKeyboardQueue(queue);
        return input;
    }

    public static void includeJudgeKeys(JudgeEventQueue queue, int[] keys, boolean[] state) {
        queue.include(keys, state);
    }

    public static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field field = unsafeClass.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(unsafeClass.getMethod("allocateInstance", Class.class).invoke(field.get(null), type));
    }

    public static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    public static BMSPlayerInputProcessor input(KeyboardConfig config) throws Exception {
        var input = allocate(BMSPlayerInputProcessor.class);
        Class<?> type = BMSPlayerInputProcessor.class;
        set(input, type, "enable", true);
        set(input, type, "keystate", new boolean[256]);
        long[] times = new long[256];
        Arrays.fill(times, Long.MIN_VALUE);
        set(input, type, "time", times);
        set(input, type, "keyboardJudgeQueue", new KeyboardJudgeQueue());
        set(input, type, "skinMouseInput", new SkinMouseInput());
        set(input, type, "keyboardReplayKeys", new int[0]);
        set(input, type, "isAnalog", new boolean[256]);
        set(input, type, "currentAnalogValue", new float[256]);
        Class<?> logger = Class.forName(type.getName() + "$KeyLogger");
        var constructor = logger.getDeclaredConstructor();
        constructor.setAccessible(true);
        set(input, type, "keylog", constructor.newInstance());
        set(input, type, "bminput", new BMControllerInputProcessor[0]);
        set(input, type, "midiinput", allocate(MidiInputProcessor.class));
        set(input, type, "kbinput", new KeyBoardInputProcesseor(input, config, Resolution.HD));
        set(input, type, "starttime", 1L);
        return input;
    }
}
