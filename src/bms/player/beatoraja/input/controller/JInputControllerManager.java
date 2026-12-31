package bms.player.beatoraja.input.controller;

import bms.player.beatoraja.input.BMSPlayerInputProcessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.ControllerListener;
import com.badlogic.gdx.controllers.ControllerManager;
import com.badlogic.gdx.controllers.ControllerMapping;
import com.badlogic.gdx.controllers.ControllerPowerLevel;
import com.badlogic.gdx.controllers.Controllers;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.SharedLibraryLoader;
import net.java.games.input.Component;
import net.java.games.input.ControllerEnvironment;
import net.java.games.input.Event;

/**
 * gdx-controllers 2.x manager reading JInput directly with LWJGL2-compatible IDs.
 * No SDL gamepad remapping is applied. Enumeration is performed at startup.
 */
public final class JInputControllerManager implements ControllerManager, ControllerBackendManager {
    public static final String ASYNC_INIT_PROPERTY = "beatoraja.input.asyncJInputInit";
    static final int DEVICE_EVENT_QUEUE_CAPACITY = 1024;
    private static final AtomicReference<CompletableFuture<Devices>> PRELOADED_DEVICES = new AtomicReference<>();

    public record ControllerInventory(long version, List<Controller> controllers) {
        public ControllerInventory { controllers = List.copyOf(controllers); }
    }

    private volatile Array<Controller> controllers = new Array<>(0);
    private final Array<ControllerListener> listeners = new Array<>();
    private Runnable pollDevices = () -> { };
    private Runnable closeDevices = () -> { };
    private final Consumer<Runnable> dispatch;
    private final Runnable pollRunner = new PollRunner();
    private volatile BooleanSupplier pollingShutdown = () -> true;
    private volatile Controller current;
    private volatile boolean disposed;
    private volatile boolean hasListeners;
    private long inventoryVersion;
    private volatile ControllerInventory controllerInventory = new ControllerInventory(0, List.of());

    public static boolean isAsyncInitEnabled() {
        return Boolean.parseBoolean(System.getProperty(ASYNC_INIT_PROPERTY, "true"));
    }

    /**
     * Begins JInput native extraction and HID enumeration on a background daemon thread so startup
     * overlaps with window/GL/skin/audio initialization instead of stalling the render thread.
     * No-op when {@code -Dbeatoraja.input.asyncJInputInit=false}.
     */
    public static void preloadAsyncIfEnabled() {
        if (!isAsyncInitEnabled()) {
            return;
        }
        if (PRELOADED_DEVICES.get() != null) {
            return;
        }
        CompletableFuture<Devices> candidate = new CompletableFuture<>();
        if (PRELOADED_DEVICES.compareAndSet(null, candidate)) {
            startOpenDevicesThread(candidate);
        }
    }

    private static CompletableFuture<Devices> consumeOrStartAsyncDevices() {
        CompletableFuture<Devices> preloaded = PRELOADED_DEVICES.getAndSet(null);
        if (preloaded != null) {
            return preloaded;
        }
        CompletableFuture<Devices> future = new CompletableFuture<>();
        startOpenDevicesThread(future);
        return future;
    }

    private static void startOpenDevicesThread(CompletableFuture<Devices> target) {
        long startNanos = System.nanoTime();
        Thread initThread = new Thread(() -> {
            try {
                Devices devices = openDevices();
                long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
                Logger.getGlobal().info("Async JInput HID enumeration ready: rawDevices="
                        + devices.controllers().length + ", elapsedMs=" + elapsedMs);
                target.complete(devices);
            } catch (Throwable error) {
                target.completeExceptionally(error);
            }
        }, "JInput-HID-Init");
        initThread.setDaemon(true);
        initThread.start();
    }

    /** Must be selected before the first call to Controllers.getControllers(). */
    public static void configure() {
        Controllers.preferredManager = JInputControllerManager.class.getName();
    }

    /** Used by gdx-controllers' preferredManager factory on the application thread. */
    public JInputControllerManager() {
        this(isAsyncInitEnabled() ? consumeOrStartAsyncDevices() : CompletableFuture.completedFuture(openDevices()),
                Gdx.app::postRunnable, true);
        BMSPlayerInputProcessor.controllerPollRunner = pollRunner;
        Gdx.app.addLifecycleListener(new LifecycleListener() {
            @Override public void pause() { }
            @Override public void resume() { }
            @Override public void dispose() { JInputControllerManager.this.dispose(); }
        });
    }

    JInputControllerManager(CompletableFuture<Devices> devicesFuture, Consumer<Runnable> dispatch) {
        this(devicesFuture, dispatch, false);
    }

    private JInputControllerManager(CompletableFuture<Devices> devicesFuture, Consumer<Runnable> dispatch, boolean swallowSyncFailure) {
        this.dispatch = dispatch;
        if (devicesFuture.isDone()) {
            try {
                Devices devices = devicesFuture.join();
                attachDevices(devices, swallowSyncFailure);
            } catch (RuntimeException | LinkageError error) {
                if (swallowSyncFailure) {
                    Logger.getGlobal().log(Level.WARNING, "JInput controller initialization failed; keyboard remains available", error);
                } else {
                    dispose();
                    throw error;
                }
            }
        } else {
            devicesFuture.whenComplete((devices, error) -> {
                if (error != null) {
                    Logger.getGlobal().log(Level.WARNING,
                            "Async JInput controller initialization failed; keyboard remains available", error);
                    return;
                }
                if (devices != null) {
                    attachDevices(devices, true);
                }
            });
        }
    }

    JInputControllerManager(net.java.games.input.Controller[] devices, Runnable poll, Runnable close,
            Consumer<Runnable> dispatch) {
        this.pollDevices = poll;
        this.closeDevices = close;
        this.dispatch = dispatch;
        try {
            publishDevicesLocked(devices);
        } catch (RuntimeException | LinkageError error) {
            dispose();
            throw error;
        }
    }

    private synchronized void attachDevices(Devices devices, boolean swallowFailure) {
        if (disposed) {
            try {
                devices.close().run();
            } catch (RuntimeException | LinkageError error) {
                Logger.getGlobal().log(Level.WARNING, "JInput deferred controller cleanup failed", error);
            }
            return;
        }
        this.pollDevices = devices.poll();
        this.closeDevices = devices.close();
        try {
            publishDevicesLocked(devices.controllers());
        } catch (RuntimeException | LinkageError error) {
            disposeStopped();
            if (swallowFailure) {
                Logger.getGlobal().log(Level.WARNING, "JInput controller attachment failed; keyboard remains available", error);
            } else {
                throw error;
            }
        }
    }

    private void publishDevicesLocked(net.java.games.input.Controller[] devices) {
        var leaves = leafDevices(devices);
        Array<Controller> next = new Array<>(leaves.size());
        List<Controller> snapshot = new ArrayList<>(leaves.size());
        for (int i = 0; i < leaves.size(); i++) {
            RawController raw = new RawController(leaves.get(i), i);
            next.add(raw);
            snapshot.add(raw);
        }
        controllers = next;
        inventoryVersion++;
        controllerInventory = new ControllerInventory(inventoryVersion, snapshot);
        if (current == null && next.notEmpty()) {
            current = next.first();
        }
    }

    public ControllerInventory controllerInventory() {
        return controllerInventory;
    }

    private static Devices openDevices() {
        try {
            prepareNativeLibraries();
            var devices = ControllerEnvironment.getDefaultEnvironment().getControllers();
            // JInput owns native handles until its JVM shutdown hooks run;
            // it exposes no public close/destroy operation for the default environment.
            return new Devices(devices, () -> { }, () -> { });
        } catch (Exception | LinkageError error) {
            Logger.getGlobal().log(Level.WARNING, "JInput controller initialization failed; keyboard remains available", error);
            return new Devices(new net.java.games.input.Controller[0], () -> { }, () -> { });
        }
    }

    private static List<net.java.games.input.Controller> leafDevices(net.java.games.input.Controller[] devices) {
        List<net.java.games.input.Controller> result = new ArrayList<>();
        for (var device : devices) {
            if (device.getType() != net.java.games.input.Controller.Type.KEYBOARD
                    && device.getType() != net.java.games.input.Controller.Type.MOUSE) collectLeaves(device, result);
        }
        return result;
    }

    private static void collectLeaves(net.java.games.input.Controller device, List<net.java.games.input.Controller> result) {
        var children = device.getControllers();
        if (children.length == 0) result.add(device);
        else for (var child : children) collectLeaves(child, result);
    }

    /** JInput does not extract its own native JARs; honor explicitly supplied paths. */
    static void prepareNativeLibraries() throws IOException {
        if (System.getProperty("net.java.games.input.librarypath") != null) return;
        List<String> libraries = nativeLibraries(System.getProperty("os.name"));
        var loader = new SharedLibraryLoader();
        Path first = loader.extractFile(libraries.get(0), null).toPath();
        var directory = first.getParent().toFile();
        for (int i = 1; i < libraries.size(); i++) loader.extractFileTo(libraries.get(i), directory);
        if (libraries.get(0).equals("libjinput-osx.jnilib")) {
            // JInput ships a universal .jnilib, while Java 17 maps the name to .dylib.
            Path mapped = first.resolveSibling(System.mapLibraryName("jinput-osx"));
            if (!Files.exists(mapped)) Files.copy(first, mapped);
        }
        System.setProperty("net.java.games.input.librarypath", directory.getAbsolutePath());
    }

    static List<String> nativeLibraries(String os) {
        if (os.startsWith("Windows")) return List.of("jinput-dx8_64.dll", "jinput-raw_64.dll", "jinput-wintab.dll");
        if (os.startsWith("Linux")) return List.of("libjinput-linux64.so");
        if (os.startsWith("Mac")) return List.of("libjinput-osx.jnilib");
        throw new IllegalStateException("Unsupported JInput platform: " + os);
    }

    /** Called at the input polling rate, not the rendering frame rate. */
    public synchronized void poll() {
        if (disposed) return;
        Array<Controller> active = controllers;
        try {
            // The shared backend update can also block. Snapshot all device epochs first.
            for (int i = 0; i < active.size; i++) ((RawController) active.get(i)).beginPoll();
            pollDevices.run();
            for (int i = 0; i < active.size; i++) ((RawController) active.get(i)).poll();
        } catch (RuntimeException | LinkageError error) {
            Logger.getGlobal().log(Level.WARNING, "JInput controller polling failed; controller input disabled", error);
            // The failed native call has returned, and this monitor excludes other controller polls.
            // Keep keyboard/MIDI polling alive when only the controller backend fails.
            disposeStopped();
        }
    }

    @Override public Array<Controller> getControllers() { return controllers; }
    @Override public Controller getCurrentController() { return current; }
    @Override public Array<ControllerListener> getListeners() { return listeners; }

    @Override public void addListener(ControllerListener listener) {
        synchronized (listeners) {
            if (!listeners.contains(listener, true)) listeners.add(listener);
            hasListeners = listeners.notEmpty();
        }
    }

    @Override public void removeListener(ControllerListener listener) {
        synchronized (listeners) {
            listeners.removeValue(listener, true);
            hasListeners = listeners.notEmpty();
        }
    }

    @Override public void clearListeners() {
        synchronized (listeners) {
            listeners.clear();
            hasListeners = false;
        }
    }

    private final class PollRunner implements ControllerBackendManager.PollRunner {
        @Override public void run() { poll(); }
        @Override public JInputControllerManager owner() { return JInputControllerManager.this; }
    }

    static JInputControllerManager ownerOf(Runnable runner) {
        return runner instanceof JInputControllerManager.PollRunner owned ? owned.owner() : null;
    }

    public void setPollingShutdown(BooleanSupplier shutdown) { pollingShutdown = shutdown; }

    @Override public void dispose() {
        // Backend lifecycle listeners run before MainController.dispose(). Join outside poll's monitor.
        if (!pollingShutdown.getAsBoolean()) return;
        synchronized (this) { disposeStopped(); }
    }

    private void disposeStopped() {
        if (disposed) return;
        disposed = true;
        if (BMSPlayerInputProcessor.controllerPollRunner == pollRunner) BMSPlayerInputProcessor.controllerPollRunner = null;
        for (Controller controller : controllers) {
            RawController raw = (RawController) controller;
            raw.releaseEvents();
            if (raw.diagnostics != null) raw.diagnostics.close();
            raw.connected = false;
            raw.device = null;
            Arrays.fill(raw.buttonComponents, null);
            Arrays.fill(raw.axisComponents, null);
            raw.pov = null;
            raw.buttonIndices.clear();
            raw.axisIndices.clear();
            raw.event.set(null, 0, 0);
            synchronized (raw.localListeners) {
                raw.localListeners.clear();
                raw.hasLocalListeners = false;
            }
        }
        current = null;
        clearListeners();
        try {
            closeDevices.run();
        } catch (RuntimeException | LinkageError error) {
            Logger.getGlobal().log(Level.WARNING, "JInput controller cleanup failed", error);
        } finally {
            pollingShutdown = () -> true;
        }
    }

    static Devices createDevicesForTest(net.java.games.input.Controller[] controllers, Runnable poll, Runnable close) {
        return new Devices(controllers, poll, close);
    }

    static record Devices(net.java.games.input.Controller[] controllers, Runnable poll, Runnable close) { }

    /** A neutral semantic mapping: only the legacy HAT IDs have known meanings. */
    private static final ControllerMapping RAW_MAPPING = new ControllerMapping(
            -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1,
            BMControllerInputProcessor.BMKeys.HAT1_TOP, BMControllerInputProcessor.BMKeys.HAT1_BOTTOM,
            BMControllerInputProcessor.BMKeys.HAT1_LEFT, BMControllerInputProcessor.BMKeys.HAT1_RIGHT) { };

    final class RawController implements QueuedController {
        final ControllerInputDiagnostics diagnostics;
        final ControllerEventQueue events = new ControllerEventQueue();
        private boolean captureEvents;
        private boolean overflowReported;
        private boolean reconciliationReported;
        private long inputGeneration;
        private long pollGeneration;
        private net.java.games.input.Controller device;
        private final String name;
        private final String id;
        private final boolean[] buttons;
        private final int rawButtonCount;
        private final float[] axes;
        private final Component[] buttonComponents;
        private final Component[] axisComponents;
        private final IdentityHashMap<Component, Integer> buttonIndices = new IdentityHashMap<>();
        private final IdentityHashMap<Component, Integer> axisIndices = new IdentityHashMap<>();
        private final boolean[] rawButtons;
        private final float[] axisValues;
        private final float[] axisMaximum;
        private final boolean[] buttonEvents, axisEvents;
        // Single-producer scratch, protected by the manager's poll/dispose lock.
        // UI resets need only the short RawController publication lock.
        private final boolean[] sampledButtons, sampledAxesPresent;
        private final float[] sampledAxes, sampledMaximum;
        private float sampledPov;
        private int[] eventButtons = new int[DEVICE_EVENT_QUEUE_CAPACITY];
        private float[] eventValues = new float[DEVICE_EVENT_QUEUE_CAPACITY];
        private int digitalEvents;
        private final int deviceQueueCapacity;
        private final Event event = new Event();
        private Component pov;
        private float povValue;
        private final Array<ControllerListener> localListeners = new Array<>();
        private volatile boolean connected = true;
        private volatile boolean initialPollDone;
        private volatile boolean hasLocalListeners;

        RawController(net.java.games.input.Controller device, int index) {
            this.device = device;
            this.name = device.getName();
            this.id = name + ":" + index;
            var previousQueue = device.getEventQueue();
            device.setEventQueueSize(DEVICE_EVENT_QUEUE_CAPACITY);
            // AbstractController swallows native resize IOExceptions and retains the old queue.
            deviceQueueCapacity = device.getEventQueue() != previousQueue ? DEVICE_EVENT_QUEUE_CAPACITY : 0;
            if (deviceQueueCapacity == 0) Logger.getGlobal().warning(
                    "JInput event queue resize was not confirmed: " + name
                    + "; requestedCapacity=" + DEVICE_EVENT_QUEUE_CAPACITY);
            List<Component> buttonList = new ArrayList<>();
            List<Component> axisList = new ArrayList<>();
            for (var component : device.getComponents()) {
                if (component.getIdentifier() instanceof Component.Identifier.Button) buttonList.add(component);
                else if (component.getIdentifier().equals(Component.Identifier.Axis.POV)) {
                    if (pov == null) pov = component;
                } else axisList.add(component);
            }
            buttonComponents = buttonList.toArray(Component[]::new);
            axisComponents = axisList.toArray(Component[]::new);
            this.rawButtonCount = buttonComponents.length;
            this.buttons = new boolean[Math.max(32, rawButtonCount)];
            this.axes = new float[axisComponents.length];
            rawButtons = new boolean[rawButtonCount];
            axisValues = new float[axes.length];
            axisMaximum = new float[axes.length];
            buttonEvents = new boolean[rawButtonCount];
            axisEvents = new boolean[axes.length];
            sampledButtons = new boolean[rawButtonCount];
            sampledAxesPresent = new boolean[axes.length];
            sampledAxes = new float[axes.length];
            sampledMaximum = new float[axes.length];
            Arrays.fill(axisMaximum, 1);
            for (int i = 0; i < rawButtonCount; i++) {
                buttonIndices.put(buttonComponents[i], i);
                rawButtons[i] = buttonComponents[i].getPollData() != 0;
            }
            for (int i = 0; i < axes.length; i++) {
                axisIndices.put(axisComponents[i], i);
                axisValues[i] = axisComponents[i].getPollData();
            }
            if (pov != null) povValue = pov.getPollData();
            diagnostics = Boolean.getBoolean("beatoraja.inputDiagnostics")
                    ? new ControllerInputDiagnostics(Integer.toString(index), rawButtonCount, axes.length, true) : null;
            if (diagnostics != null) {
                for (int i = 0; i < rawButtonCount; i++) diagnostics.seed(i, rawButtons[i] ? 1 : 0);
                for (int i = 0; i < axes.length; i++) diagnostics.seed(rawButtonCount + i, axisValues[i]);
                diagnostics.seed(rawButtonCount + axes.length, povValue);
            }
            Logger.getGlobal().info("Controller backend=JInput direct, name=" + name + ", buttons="
                    + rawButtonCount + ", axes=" + axes.length
                    + ", eventQueueRequested=" + DEVICE_EVENT_QUEUE_CAPACITY
                    + ", eventQueueResizeConfirmed=" + (deviceQueueCapacity != 0)
                    + "; legacy key IDs retained; verify assignments after OIS migration");
        }

        public synchronized void resetEvents(boolean active) {
            captureEvents = active;
            events.reset(active, buttons);
            inputGeneration++;
        }

        synchronized void releaseEvents() {
            Arrays.fill(buttons, false);
            Arrays.fill(axes, 0);
            connected = false;
            resetEvents(captureEvents);
        }

        public synchronized long inputGeneration() { return inputGeneration; }
        @Override public boolean windowBaselineReady() { return initialPollDone; }
        public ControllerEventQueue events() { return events; }
        public ControllerInputDiagnostics diagnostics() { return diagnostics; }

        private boolean buttonPressed(int i) {
            return (i < rawButtonCount && rawButtons[i]) || switch (i) {
                case BMControllerInputProcessor.BMKeys.HAT1_LEFT -> povValue == Component.POV.LEFT
                        || povValue == Component.POV.UP_LEFT || povValue == Component.POV.DOWN_LEFT;
                case BMControllerInputProcessor.BMKeys.HAT1_TOP -> povValue == Component.POV.UP
                        || povValue == Component.POV.UP_LEFT || povValue == Component.POV.UP_RIGHT;
                case BMControllerInputProcessor.BMKeys.HAT1_RIGHT -> povValue == Component.POV.RIGHT
                        || povValue == Component.POV.UP_RIGHT || povValue == Component.POV.DOWN_RIGHT;
                case BMControllerInputProcessor.BMKeys.HAT1_BOTTOM -> povValue == Component.POV.DOWN
                        || povValue == Component.POV.DOWN_LEFT || povValue == Component.POV.DOWN_RIGHT;
                default -> false;
            };
        }

        private synchronized void beginPoll() { pollGeneration = inputGeneration; }

        void poll() {
            var source = device;
            if (source == null) return;
            if (diagnostics != null) diagnostics.beginPoll(System.nanoTime());
            boolean present = source.poll();
            boolean povEvent = present && sample(source);
            publish(source, present, povEvent);
        }

        private void stageDigital(int button, float value) {
            if (digitalEvents == eventButtons.length) {
                // Some devices decline setEventQueueSize and retain a larger queue.
                eventButtons = Arrays.copyOf(eventButtons, digitalEvents * 2);
                eventValues = Arrays.copyOf(eventValues, digitalEvents * 2);
            }
            eventButtons[digitalEvents] = button;
            eventValues[digitalEvents++] = value;
        }

        private boolean sample(net.java.games.input.Controller source) {
            var queue = source.getEventQueue();
            digitalEvents = 0;
            Arrays.fill(buttonEvents, false);
            Arrays.fill(axisEvents, false);
            System.arraycopy(axisMaximum, 0, sampledMaximum, 0, axes.length);
            boolean povEvent = false;
            int eventCount = 0;
            while (queue.getNextEvent(event)) {
                eventCount++;
                Component component = event.getComponent();
                Integer button = buttonIndices.get(component);
                if (button != null) {
                    buttonEvents[button] = true;
                    if (diagnostics != null) diagnostics.trace("button", button, event.getValue(), "received");
                    if (diagnostics != null) diagnostics.event(button, event.getValue() != 0 ? 1 : 0);
                    stageDigital(button, event.getValue());
                } else if (component == pov) {
                    povEvent = true;
                    if (diagnostics != null) diagnostics.trace("pov", 0, event.getValue(), "received");
                    if (diagnostics != null) diagnostics.event(rawButtonCount + axes.length, event.getValue());
                    stageDigital(-1, event.getValue());
                }
                else {
                    Integer axis = axisIndices.get(component);
                    if (axis != null) {
                        axisEvents[axis] = true;
                        if (diagnostics != null) diagnostics.trace("axis", axis, event.getValue(), "received");
                        if (diagnostics != null) diagnostics.event(rawButtonCount + axis, event.getValue());
                        sampledAxes[axis] = normalizedAxis(axis);
                    }
                }
            }
            if (diagnostics != null) diagnostics.jinputQueue(eventCount, deviceQueueCapacity);
            for (int i = 0; i < rawButtonCount; i++) sampledButtons[i] = buttonComponents[i].getPollData() != 0;
            if (pov != null) sampledPov = pov.getPollData();
            for (int i = 0; i < axes.length; i++) {
                sampledAxesPresent[i] = axisEvents[i] || !axisComponents[i].isRelative();
                if (sampledAxesPresent[i] && !axisEvents[i]) sampledAxes[i] = normalizedAxis(i);
            }
            return povEvent;
        }

        private synchronized void publish(net.java.games.input.Controller source, boolean present, boolean povEvent) {
            if (disposed || device != source || inputGeneration != pollGeneration) {
                if (diagnostics != null) diagnostics.endPoll(System.nanoTime(), false);
                return;
            }
            if (!present) {
                if (diagnostics != null) diagnostics.endPoll(System.nanoTime(), false);
                boolean wasConnected = connected;
                connected = false;
                Arrays.fill(buttons, false);
                Arrays.fill(axes, 0);
                if (wasConnected) resetEvents(captureEvents);
                if (current == this) current = null;
                if (wasConnected) Logger.getGlobal().warning("JInput controller polling failed; retrying: " + name);
                return;
            }
            boolean continuous = connected;
            for (int j = 0; j < digitalEvents; j++) {
                int button = eventButtons[j];
                if (button >= 0) {
                    rawButtons[button] = eventValues[j] != 0;
                    if (continuous && button < 32) events.offer(button, buttonPressed(button));
                } else {
                    povValue = eventValues[j];
                    if (continuous) for (int i = 28; i < 32; i++) events.offer(i, buttonPressed(i));
                }
            }
            // DirectInput captures its snapshot before collecting events. Do not undo a newer
            // event with that older snapshot; reconcile that channel on an event-free poll.
            for (int i = 0; i < rawButtonCount; i++) {
                boolean pressed = sampledButtons[i];
                if (rawButtons[i] != pressed) {
                    if (continuous) mismatch(i, pressed ? 1 : 0, buttonEvents[i]);
                    if (!continuous || !buttonEvents[i]) rawButtons[i] = pressed;
                }
            }
            if (pov != null) {
                float value = sampledPov;
                if (Float.compare(povValue, value) != 0) {
                    if (continuous) mismatch(rawButtonCount + axes.length, value, povEvent);
                    if (!continuous || !povEvent) povValue = value;
                }
            }
            for (int i = 0; i < axes.length; i++) {
                // Relative-axis deltas reset each JInput poll; retain legacy event-driven handling.
                if (sampledAxesPresent[i]) {
                    float value = sampledAxes[i];
                    if (continuous && !axisEvents[i] && Float.compare(axisValues[i], value) != 0)
                        mismatch(rawButtonCount + i, value, false);
                    axisValues[i] = value;
                    axisMaximum[i] = sampledMaximum[i];
                }
            }
            for (int i = 0; i < axes.length; i++) {
                float value = axisValues[i];
                value = Float.isFinite(value) ? Math.max(-1, Math.min(1, value)) : 0;
                if (axes[i] != value) {
                    axes[i] = value;
                    current = this;
                    notifyChange(i, false, false, value);
                }
            }
            for (int i = 0; i < buttons.length; i++) {
                boolean pressed = buttonPressed(i);
                if (continuous && i < 32) events.offer(i, pressed);
                if (buttons[i] != pressed) {
                    buttons[i] = pressed;
                    current = this;
                    notifyChange(i, true, pressed, 0);
                }
            }
            if (!continuous) resetEvents(captureEvents);
            initialPollDone = true;
            connected = true; // Publish the updated polling snapshot to rendering/Lua readers.
            if (diagnostics != null) diagnostics.endPoll(System.nanoTime(), true);
            if (events.isOverflowed() && !overflowReported) {
                overflowReported = true;
                Logger.getGlobal().severe("Controller input queue overflow; stopping to avoid invalid scores");
                if (Gdx.app != null) Gdx.app.exit();
            }
        }

        private float normalizedAxis(int axis) {
            Component component = axisComponents[axis];
            float value = component.getPollData();
            if (!Float.isFinite(value)) value = 0;
            if (Math.abs(value) < component.getDeadZone()) value = 0;
            sampledMaximum[axis] = Math.max(sampledMaximum[axis], Math.abs(value));
            return value / sampledMaximum[axis];
        }

        private void mismatch(int channel, float value, boolean deferred) {
            if (diagnostics != null) diagnostics.snapshotMismatch(channel, value, deferred);
            if (!deferred && !reconciliationReported) {
                reconciliationReported = true;
                Logger.getGlobal().warning("JInput snapshot reconciliation: device=" + id
                        + ", channel=" + channel + ", snapshot=" + value
                        + "; event/snapshot mismatch is not proof of native overflow;"
                        + " enable -Dbeatoraja.inputDiagnostics=true for cumulative counts");
            }
        }

        private void notifyChange(int index, boolean button, boolean pressed, float value) {
            if (!hasListeners && !hasLocalListeners) return;
            dispatch.accept(() -> {
                if (!connected || disposed) return;
                notifyList(listeners, index, button, pressed, value);
                notifyList(localListeners, index, button, pressed, value);
            });
        }

        private void notifyList(Array<ControllerListener> list, int index, boolean button, boolean pressed, float value) {
            synchronized (list) {
                for (int i = 0; i < list.size; i++) {
                    ControllerListener listener = list.get(i);
                    boolean handled = button ? (pressed ? listener.buttonDown(this, index) : listener.buttonUp(this, index))
                            : listener.axisMoved(this, index, value);
                    if (handled) break;
                }
            }
        }

        @Override public synchronized void readSelectionButtons(boolean[] state) {
            if (connected) System.arraycopy(rawButtons, 0, state, 0, Math.min(state.length, rawButtons.length));
        }
        @Override public boolean getButton(int index) { return connected && index >= 0 && index < buttons.length && buttons[index]; }
        @Override public float getAxis(int index) { return connected && index >= 0 && index < axes.length ? axes[index] : 0; }
        @Override public int getMinButtonIndex() { return 0; }
        @Override public int getMaxButtonIndex() { return buttons.length - 1; }
        @Override public int getAxisCount() { return axes.length; }
        @Override public String getName() { return name; }
        @Override public String getUniqueId() { return id; }
        @Override public boolean isConnected() { return connected; }
        @Override public ControllerMapping getMapping() { return RAW_MAPPING; }
        @Override public ControllerPowerLevel getPowerLevel() { return ControllerPowerLevel.POWER_UNKNOWN; }
        @Override public boolean canVibrate() { return false; }
        @Override public boolean isVibrating() { return false; }
        @Override public void startVibration(int duration, float strength) { }
        @Override public void cancelVibration() { }
        @Override public boolean supportsPlayerIndex() { return false; }
        @Override public int getPlayerIndex() { return PLAYER_IDX_UNSET; }
        @Override public void setPlayerIndex(int index) { }
        @Override public void addListener(ControllerListener listener) {
            synchronized (localListeners) {
                if (!localListeners.contains(listener, true)) localListeners.add(listener);
                hasLocalListeners = localListeners.notEmpty();
            }
        }
        @Override public void removeListener(ControllerListener listener) {
            synchronized (localListeners) {
                localListeners.removeValue(listener, true);
                hasLocalListeners = localListeners.notEmpty();
            }
        }
    }
}
