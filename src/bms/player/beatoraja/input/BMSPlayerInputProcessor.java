package bms.player.beatoraja.input;

import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.input.mouse.MouseCoordinates;
import bms.player.beatoraja.input.mouse.SkinMouseInput;

import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.keyboard.KeyboardTimingTrace;

import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.controller.ControllerBackendManager;
import bms.player.beatoraja.input.controller.JInputControllerManager;
import bms.player.beatoraja.input.controller.SdlRawControllerManager;

import bms.player.beatoraja.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.logging.Logger;
import java.util.stream.Stream;

import bms.player.beatoraja.PlayModeConfig.*;
import bms.player.beatoraja.input.BMSPlayerInputDevice.Type;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;

import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.Controllers;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.utils.Array;

/**
 * キーボードやコントローラからの入力を管理するクラス
 *
 * @author exch
 */
public class BMSPlayerInputProcessor {
	
	private volatile boolean enable = true;
	private volatile boolean closing;
	// Guarded by kbinput. A value comparison alone misses focus or clock ABA transitions.
	private long inputBoundaryGeneration;
	private boolean controllerReadInProgress;
	private boolean controllerBaseline;
	private boolean windowInputActive = true;
	private boolean windowFocused = true;
	private volatile boolean overlayInput;
	private volatile boolean liveMenuInput;
	private volatile int[] activeKeyboardLaneKeys = new int[0];
	private volatile int activeKeyboardStartKey = -1;
	private volatile int activeKeyboardSelectKey = -1;
	private volatile int activeKeyboardFunctionKey = -1;
	private volatile boolean replaySpeedKeysActive;
    private boolean replayInput;
    private PollingLwjgl3Input windowInput;
    private final java.util.function.Consumer<Boolean> windowActivityListener = this::windowActivityChanged;
	private InputPollingThread polling;
	private ControllerBackendManager controllerManager;
	private final java.util.concurrent.atomic.AtomicBoolean devicesReleased = new java.util.concurrent.atomic.AtomicBoolean();
	private final KeyboardJudgeQueue keyboardJudgeQueue = new KeyboardJudgeQueue();
	private int[] keyboardReplayKeys = new int[0];
    private int[] controllerReplayKeys = new int[0];
    private int[] mouseScratchReplayKeys = new int[0];
	private boolean keyboardQueueFaultReported;

	private KeyBoardInputProcesseor kbinput;

	private volatile BMControllerInputProcessor[] bminput;
    private ControllerConfig[] currentControllerConfigs;
    private final ControllerConfig[] initialMode7ControllerConfigs;
    private long sdlControllerVersion = -1;
    private long jinputControllerVersion = -1;

	private MidiInputProcessor midiinput;
	
	private KeyLogger keylog = new KeyLogger();

	public BMSPlayerInputProcessor(Config config, PlayerConfig player) {
		this(config, player, Controllers.getControllers(), MidiInputProcessor::new);
	}

	BMSPlayerInputProcessor(Config config, PlayerConfig player, Array<Controller> controllers,
			java.util.function.Function<BMSPlayerInputProcessor, MidiInputProcessor> midiFactory) {
		Resolution resolution = config.getResolution();
		player.selectControllerBackend(config.getControllerBackend());
		ControllerConfig[] mode7Controllers = player.getMode7().getController();
		this.initialMode7ControllerConfigs = mode7Controllers != null ? mode7Controllers.clone() : new ControllerConfig[0];
		kbinput = new KeyBoardInputProcesseor(this, player.getMode14().getKeyboardConfig(), resolution);
		recordActiveKeyboardBindings(player.getMode14().getKeyboardConfig());
		// Gdx.input.setInputProcessor(kbinput);
		Array<BMControllerInputProcessor> bminput = new Array<BMControllerInputProcessor>();
		controllerManager = ControllerBackendManager.ownerOf(controllerPollRunner);
		try {
			for (Controller controller : controllers) {
				Logger.getGlobal().info("コントローラーを検出 : " + controller.getName());
				// FIXME:前回終了時のModeからコントローラ設定を復元
				ControllerConfig controllerConfig = Stream.of(player.getMode7().getController())
					.filter(m -> matchesControllerName(m.getName(), controller.getName())).findFirst()
					.orElse(new ControllerConfig());
				// デバイス名のユニーク化
				int index = 1;
				String name = controller.getName();
				for(BMControllerInputProcessor bm : bminput) {
					if(bm.getName().equals(name)) {
						index++;
						name = controller.getName() + "-" + index;
					}
				}
				BMControllerInputProcessor bm = new BMControllerInputProcessor(this, name, controller, controllerConfig);
				// controller.addListener(bm);
				bminput.add(bm);
			}

			this.bminput = bminput.toArray(BMControllerInputProcessor.class);
			midiinput = midiFactory.apply(this);
			midiinput.open();
			midiinput.setConfig(new MidiConfig());

			devices = new Array<BMSPlayerInputDevice>();
			devices.add(kbinput);
			for (BMControllerInputProcessor bm : bminput) {
				devices.add(bm);
			}
			devices.add(midiinput);

			this.analogScroll = config.isAnalogScroll();
			polling = new InputPollingThread(this::poll, this::releaseDevices);
			if (controllerManager != null) controllerManager.setPollingShutdown(this::stopPolling);
			if (Gdx.input instanceof PollingLwjgl3Input input) {
				windowInput = input;
				input.setActivityListener(windowActivityListener);
				windowActivityChanged(input.isWindowInputActive());
			}
		} catch (RuntimeException | Error e) {
			releaseDevices();
			throw e;
		}
	}

	public  static final int KEYSTATE_SIZE = 256;
	private static final long SOURCE_KEYBOARD = 1L << 0;
	private static final long SOURCE_KEYBOARD_ALT = 1L << 1;
	private static final long SOURCE_MOUSE_SCRATCH = 1L << 2;
	private static final long SOURCE_MIDI = 1L << 3;
	private static final long SOURCE_MIDI_ALT = 1L << 4;
	private static final long SOURCE_SYNTHETIC = 1L << 5;
	private static final int CONTROLLER_BIT_OFFSET = 6;
	private static final long SOURCE_OTHER = 1L << 63;

	/**
	 * 各キーのON/OFF状態
	 * 全モードの入力が収まる大きさにしておく
	 */
	private boolean[] keystate = new boolean[KEYSTATE_SIZE];
	/**
	 * Per-lane bitmask of held input sources so overlapping holds across multiple
	 * bound devices stay held until the last active source releases.
	 * Lazily allocated so {@code Unsafe}-allocated test fixtures stay null-safe.
	 */
	private long[] keySourceMask = new long[KEYSTATE_SIZE];
	private java.util.IdentityHashMap<BMControllerInputProcessor, Long> controllerSourceMasks = new java.util.IdentityHashMap<>();
	private int nextControllerSourceBit = CONTROLLER_BIT_OFFSET;
	/**
	 * 各キーの最終更新時間
	 */
	private long[] time = new long[KEYSTATE_SIZE];

    /**
     * 選曲バーとレーンカバーのアナログスクロール
     */
    private boolean analogScroll = true;
	/**
	 * 選曲バーのアナログスクロール
	 * (各キーのアナログ状態)
	 */
	private boolean[] isAnalog = new boolean[KEYSTATE_SIZE];
	private float[] lastAnalogValue = new float[KEYSTATE_SIZE];
	private float[] currentAnalogValue = new float[KEYSTATE_SIZE];
	private long[] analogLastResetTime = new long[KEYSTATE_SIZE];

	private BMSPlayerInputDevice lastKeyDevice;
	private Array<BMSPlayerInputDevice> devices;

	private volatile long starttime;
	private long microMarginTime;

	int mousex;
	int mousey;
	int mousebutton;
	boolean mousepressed;
	boolean mousedragged;
	private boolean mouseMoved = false;

	float scrollX;
	float scrollY;

	private volatile boolean startPressed;
	private volatile boolean selectPressed;
	private volatile boolean functionPressed;
	private volatile int sharedStartMask;
	private volatile int sharedSelectMask;
	private volatile int sharedFunctionMask;
    private volatile int controllerStartMask;
    private volatile int controllerSelectMask;
    private volatile int controllerFunctionMask;

    /** Side-specific controller controls; keyboard/MIDI controls remain shared. */
    public synchronized void startChanged(int side, boolean pressed) {
        if (controllerBaseline && pressed) return;
        int bit = 1 << (side == 1 ? 1 : 0);
        controllerStartMask = pressed && !overlayInput ? controllerStartMask | bit : controllerStartMask & ~bit;
    }

    public synchronized void setSelectPressed(int side, boolean pressed) {
        if (controllerBaseline && pressed) return;
        int bit = 1 << (side == 1 ? 1 : 0);
        controllerSelectMask = pressed && !overlayInput ? controllerSelectMask | bit : controllerSelectMask & ~bit;
    }

    public synchronized void functionChanged(int side, boolean pressed) {
        if (controllerBaseline && pressed) return;
        int bit = 1 << (side == 1 ? 1 : 0);
        controllerFunctionMask = pressed && !overlayInput ? controllerFunctionMask | bit : controllerFunctionMask & ~bit;
    }

    /** Consume all controls when leaving play, including controller sources. */
    public synchronized void resetStartSelect() {
        sharedStartMask = sharedSelectMask = sharedFunctionMask = 0;
        startPressed = selectPressed = functionPressed = false;
        controllerStartMask = controllerSelectMask = controllerFunctionMask = 0;
    }

    public boolean startPressed(int side) {
        return startPressed || (controllerStartMask & (1 << side)) != 0;
    }

    public boolean isSelectPressed(int side) {
        return selectPressed || (controllerSelectMask & (1 << side)) != 0;
    }

    public boolean isFunctionPressed(int side) {
        return functionPressed || (controllerFunctionMask & (1 << side)) != 0;
    }
	private final SkinMouseInput skinMouseInput = new SkinMouseInput();

	/** Observes mouse presses without consuming events handled by the skin or Stage. */
	public InputProcessor getSkinMouseInput() {
		return skinMouseInput;
	}

	/** Publishes mouse press edges and resets per-frame ESC tap consumption once per render frame. */
	public void beginSkinInputFrame() {
		skinMouseInput.beginFrame();
		if (kbinput != null) {
			kbinput.beginRenderFrame();
		}
	}

	public boolean isSkinMouseJustPressed(int button) {
		return skinMouseInput.isJustPressed(button);
	}

	private Type type = Type.KEYBOARD;

	public void setKeyboardConfig(KeyboardConfig config) {
		kbinput.setConfig(config);
		recordActiveKeyboardBindings(config);
	}

	private void recordActiveKeyboardBindings(KeyboardConfig config) {
		if (config == null) {
			activeKeyboardLaneKeys = new int[0];
			activeKeyboardStartKey = -1;
			activeKeyboardSelectKey = -1;
			activeKeyboardFunctionKey = -1;
			return;
		}
		final int[] assigned = config.getKeyAssign();
		activeKeyboardLaneKeys = assigned != null ? assigned.clone() : new int[0];
		activeKeyboardStartKey = config.getStart();
		activeKeyboardSelectKey = config.getSelect();
		activeKeyboardFunctionKey = config.getFunction();
	}

	private volatile BMControllerInputProcessor[] activeSlotControllers = new BMControllerInputProcessor[0];

	public BMControllerInputProcessor getActiveControllerForSlot(int slotIndex) {
		final BMControllerInputProcessor[] snapshot = activeSlotControllers;
		return snapshot != null && slotIndex >= 0 && slotIndex < snapshot.length ? snapshot[slotIndex] : null;
	}

	public void setControllerConfig(ControllerConfig[] configs) {
		synchronized (kbinput) {
			inputBoundaryGeneration++;
			currentControllerConfigs = configs;
			applyControllerConfigsLocked(configs);
		}
	}

	private void applyControllerConfigsLocked(ControllerConfig[] configs) {
		if (configs == null || configs.length == 0) {
			activeSlotControllers = new BMControllerInputProcessor[0];
			for (BMControllerInputProcessor controller : bminput) {
				controller.setEnable(false);
			}
			return;
		}
		final BMControllerInputProcessor[] slotBindings = new BMControllerInputProcessor[configs.length];
		final boolean[] slotAssigned = new boolean[configs.length];
		final boolean[] controllerAssigned = new boolean[bminput.length];
		for (BMControllerInputProcessor controller : bminput) {
			controller.setEnable(false);
		}

		// Pass 1: exact remembered-name matches FIRST so DP controllers keep their saved
		// 1P/2P side and never jump sides when the other controller is disconnected.
		for (int c = 0; c < bminput.length; c++) {
			final BMControllerInputProcessor controller = bminput[c];
			if (controller == null || !controller.isConnected()) {
				continue;
			}
			for (int i = 0; i < configs.length; i++) {
				if (slotAssigned[i] || configs[i] == null) {
					continue;
				}
				final String savedName = configs[i].getName();
				if (savedName != null && !savedName.isEmpty()
						&& matchesControllerName(savedName, controller.getName())) {
					bindControllerToSlot(controller, configs[i], i, slotBindings, slotAssigned, controllerAssigned, c);
					break;
				}
			}
		}

		// Pass 2: assign remaining connected controllers to blank/uninitialized slots first
		// in deterministic discovery order (1st discovered -> 1P, 2nd discovered -> 2P) and record their names.
		for (int c = 0; c < bminput.length; c++) {
			final BMControllerInputProcessor controller = bminput[c];
			if (controllerAssigned[c] || controller == null || !controller.isConnected()) {
				continue;
			}
			for (int i = 0; i < configs.length; i++) {
				if (slotAssigned[i] || configs[i] == null) {
					continue;
				}
				final String savedName = configs[i].getName();
				if (savedName == null || savedName.isEmpty()) {
					configs[i].setName(controller.getName());
					bindControllerToSlot(controller, configs[i], i, slotBindings, slotAssigned, controllerAssigned, c);
					break;
				}
			}
		}

		// Pass 3: runtime fallback without wiping saved button numbers:
		// - SP (1 controller slot): any connected controller seamlessly takes over slot 0.
		// - DP (2+ controller slots): brand-new unmatched controllers fill remaining open slots
		//   strictly in discovery order (1st -> lowest open slot, 2nd -> next open slot), while
		//   remembered controllers bound in Pass 1 never change sides.
		for (int c = 0; c < bminput.length; c++) {
			final BMControllerInputProcessor controller = bminput[c];
			if (controllerAssigned[c] || controller == null || !controller.isConnected()) {
				continue;
			}
			for (int i = 0; i < configs.length; i++) {
				if (slotAssigned[i] || configs[i] == null) {
					continue;
				}
				bindControllerToSlot(controller, configs[i], i, slotBindings, slotAssigned, controllerAssigned, c);
				break;
			}
		}
		activeSlotControllers = slotBindings;
	}

	private static void bindControllerToSlot(
			BMControllerInputProcessor controller,
			ControllerConfig config,
			int slotIndex,
			BMControllerInputProcessor[] slotBindings,
			boolean[] slotAssigned,
			boolean[] controllerAssigned,
			int controllerIndex) {
		controller.setControlSide(slotIndex == 0 ? 0 : 1);
		controller.setConfig(config);
		controller.setEnable(true);
		slotBindings[slotIndex] = controller;
		slotAssigned[slotIndex] = true;
		controllerAssigned[controllerIndex] = true;
	}

	public void setMidiConfig(MidiConfig config) {
		midiinput.setConfig(config);
	}

	/** Change menu bindings at a polling boundary; a held button is not a new menu press. */
	public void rebindMusicSelectInputs(PlayModeConfig config) {
		synchronized (kbinput) {
			inputBoundaryGeneration++;
			setKeyboardConfig(config.getKeyboardConfig());
			setControllerConfig(config.getController());
			setMidiConfig(config.getMidiConfig());
			resetAllKeyState();
			sharedStartMask = sharedSelectMask = sharedFunctionMask = 0;
			startPressed = selectPressed = functionPressed = false;
            controllerStartMask = controllerSelectMask = controllerFunctionMask = 0;
			Arrays.fill(isAnalog, false);
			Arrays.fill(currentAnalogValue, 0);
			Arrays.fill(lastAnalogValue, 0);
			if (Gdx.input instanceof PollingLwjgl3Input polling) polling.resetBindingInput();
			kbinput.resetWindowInput();
			if (Gdx.input != null) kbinput.suppressHeldControlKeys();
			for (var controller : bminput) controller.setWindowActive(windowInputActive);
		}
	}

	public void setStartTime(long starttime) {
		synchronized (kbinput) {
			inputBoundaryGeneration++;
			this.starttime = starttime;
			keyboardJudgeQueue.synchronizeHeld(keystate);
			if (starttime != 0) {
				resetAllKeyChangedTime();
				keylog.clear();
				kbinput.clear();
			}
			if (starttime != 0 || controllerReadInProgress) clearControllerEvents();
		}
		midiinput.setStartTime(starttime);
	}
	
	public void setKeyLogMarginTime(long milliMarginTime) {
		microMarginTime = milliMarginTime * 1000;
	}

	public long getStartTime() {
		return starttime;
	}

	/**
	 * 指定のキーIDのキー状態を返す
	 * @param id キーID
	 * @return 押されていればtrue
	 */
	public boolean getKeyState(int id) {
		return id >= 0 && id < keystate.length ? keystate[id] : false;
	}
	
	/**
	 * 指定のキーIDのキー状態を設定する
	 * @param id キーID
	 * @param pressed キー状態
	 * @param time キー状態の変更時間
	 */
	public void setKeyState(int id, boolean pressed, long time) {
		synchronized (keyboardJudgeQueue) {
			if(id >= 0 && id < keystate.length) {
				ensureKeySourceMask()[id] = pressed ? SOURCE_SYNTHETIC : 0L;
				keystate[id] = pressed;
				this.time[id] = time;
				keyboardJudgeQueue.offer(id, pressed, time);
				checkKeyboardQueueOverflow();
			}
		}
	}
	
	/**
	 * 指定のキーIDのキー状態変更時間を返す
	 * @param id キーID
	 * @return キー状態の変更時間。変更されていない場合はLong.MIN_VALUE
	 */
	public long getKeyChangedTime(int id) {
		long result = id >= 0 && id < time.length ? time[id] : Long.MIN_VALUE;
		if (result != Long.MIN_VALUE && Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
			input.getDiagnostics().gameRead(id, System.nanoTime());
		return result;
	}

	/**
	 * 指定のキーIDのキー状態変更時間をリセットする
	 * @param id キーID
	 * @return キー状態の変更時間が設定されていればtrue
	 */
	public boolean resetKeyChangedTime(int id) {
		if(id >= 0 && id < time.length) {
			boolean result = time[id] != Long.MIN_VALUE;
			if (Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
				input.getDiagnostics().gameReset(id);
			time[id] = Long.MIN_VALUE;
			return result;
		}
		return false;
	}
	
	/**
	 * 全てのキー状態をリセットする
	 */
	public void resetAllKeyState() {
		synchronized (keyboardJudgeQueue) {
			if (keySourceMask != null) Arrays.fill(keySourceMask, 0L);
			Arrays.fill(keystate, false);
			Arrays.fill(time, Long.MIN_VALUE);
			keyboardJudgeQueue.clear();
		}
		if (Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
			input.getDiagnostics().clearGameSlots();
	}

	/**
	 * 全てのキー状態変更時間をリセットする
	 */
	public void resetAllKeyChangedTime() {
		Arrays.fill(time, Long.MIN_VALUE);
		if (Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
			input.getDiagnostics().clearGameSlots();
	}

	public BMSPlayerInputDevice getLastKeyChangedDevice() {
		return lastKeyDevice;
	}

	public int getNumberOfDevice() {
		return bminput.length + 1;
	}

	public void setPlayConfig(PlayModeConfig playconfig) {
		int[] kbkeys = playconfig.getKeyboardConfig().getKeyAssign();
		final long releaseTime = starttime != 0 ? (System.nanoTime() / 1000L - starttime) : Long.MIN_VALUE;
		synchronized (keyboardJudgeQueue) {
			long[] masks = keySourceMask;
			for (int i = 0; i < keystate.length; i++) {
				if (keystate[i] || (masks != null && i < masks.length && masks[i] != 0L)) {
					if (i < kbkeys.length) {
						forceReleaseLaneLocked(lastKeyDevice, releaseTime, i);
					} else {
						if (masks != null && i < masks.length) masks[i] = 0L;
						keystate[i] = false;
						time[i] = Long.MIN_VALUE;
					}
				}
			}
		}
		
		int kbcount = countAssignedKeys(kbkeys)
				+ countAssignedKeys(playconfig.getKeyboardConfig().getSecondaryKeyAssign());
		
		int cocount = 0;
		for (ControllerConfig cc : playconfig.getController()) {
			if (cc != null) {
				cocount += countAssignedKeys(cc.getKeyAssign())
						+ countAssignedKeys(cc.getSecondaryKeyAssign());
			}
		}
				
		MidiConfig.Input[] mikeys = playconfig.getMidiConfig().getKeys();
		MidiConfig.Input[] miSecKeys = playconfig.getMidiConfig().getSecondaryKeys();
		int micount = 0;
		for(int i = 0;i < mikeys.length;i++) {
			if(mikeys[i] != null) {
				micount++;
			}
		}
		if (miSecKeys != null) {
			for (int i = 0; i < miSecKeys.length; i++) {
				if (miSecKeys[i] != null) {
					micount++;
				}
			}
		}
		
		// 各デバイスにキーコンフィグをセット
		kbinput.setConfig(playconfig.getKeyboardConfig());
		recordActiveKeyboardBindings(playconfig.getKeyboardConfig());
		setControllerConfig(playconfig.getController());
		midiinput.setConfig(playconfig.getMidiConfig());
		
		if(kbcount >= cocount && kbcount >= micount) {
			type = Type.KEYBOARD;
		} else if(cocount >= kbcount && cocount >= micount) {
			type = Type.BM_CONTROLLER;
		} else {
			type = Type.MIDI;			
		}
	}
	
	public BMSPlayerInputDevice.Type getDeviceType() {
		return type;
	}
	
	private static int countAssignedKeys(int[] keys) {
		int count = 0;
		if (keys != null) {
			for (int key : keys) {
				if (key != -1) {
					count++;
				}
			}
		}
		return count;
	}
	
	public void setEnable(boolean enable) {
		synchronized (kbinput) {
			inputBoundaryGeneration++;
			this.enable = enable;
			if(!enable) {
				resetAllKeyState();
				for (BMSPlayerInputDevice device : devices) {
					device.clear();
				}
			} else if (controllerReadInProgress) {
				clearControllerEvents();
			}
		}
	}

	public void beginKeyboardJudge(int[] replayKeys, boolean replay) {
        beginInputJudge(replayKeys, null, replay);
    }

    public void beginInputJudge(int[] keyboardKeys, int[] controllerKeys, boolean replay) {
        beginInputJudge(keyboardKeys, controllerKeys, null, replay);
    }

    public void beginInputJudge(int[] keyboardKeys, int[] controllerKeys, int[] mouseScratchKeys, boolean replay) {
        synchronized (kbinput) {
            inputBoundaryGeneration++;
            if (controllerReadInProgress) clearControllerEvents();
            beginJudgeLocked(keyboardKeys, controllerKeys, mouseScratchKeys, replay);
        }
    }

    private void beginJudgeLocked(int[] keyboardKeys, int[] controllerKeys, int[] mouseScratchKeys, boolean replay) {
        replayInput = replay;
        int[] assignedKeyboard = replay ? keyboardKeys : enable ? kbinput.getQueuedGameKeys() : new int[0];
        int[] assignedController = replay ? controllerKeys : enable
                ? Arrays.stream(bminput).flatMapToInt(c -> Arrays.stream(c.getQueuedGameKeys())).toArray() : new int[0];
        int[] assignedMouse = replay ? mouseScratchKeys : enable ? kbinput.getQueuedMouseScratchGameKeys() : new int[0];
        int[] assigned = mergeEventKeys(mergeEventKeys(assignedKeyboard, assignedController), assignedMouse);
		synchronized (keyboardJudgeQueue) {
			boolean[] initial = keystate.clone();
			if (!replay && assigned != null)
				for (int key : assigned) if (time[key] != Long.MIN_VALUE) initial[key] = !keystate[key];
			keyboardJudgeQueue.begin(assigned, initial);
            keyboardReplayKeys = mergeEventKeys(assignedKeyboard, null);
            controllerReplayKeys = mergeEventKeys(assignedController, null);
            mouseScratchReplayKeys = mergeEventKeys(assignedMouse, null);
			if (!replay)
				for (int key : assigned) if (time[key] != Long.MIN_VALUE)
					keyboardJudgeQueue.offer(key, keystate[key], time[key]);
		}
	}

    private static int[] mergeEventKeys(int[] first, int[] second) {
        return java.util.stream.IntStream.concat(first == null ? java.util.stream.IntStream.empty() : Arrays.stream(first),
                second == null ? java.util.stream.IntStream.empty() : Arrays.stream(second))
                .filter(key -> key >= 0 && key < 256).distinct().sorted().toArray();
    }

	public void endKeyboardJudge() { endInputJudge(); }
    public void endInputJudge() {
        synchronized (kbinput) {
            inputBoundaryGeneration++;
            if (controllerReadInProgress) clearControllerEvents();
            keyboardJudgeQueue.end();
            replayInput = false;
        }
    }
	public KeyboardJudgeQueue getKeyboardJudgeQueue() { return keyboardJudgeQueue; }
    public JudgeEventQueue getJudgeEventQueue() { return keyboardJudgeQueue; }
	public int[] getKeyboardReplayKeys() { return keyboardReplayKeys.clone(); }
    public int[] getControllerReplayKeys() { return controllerReplayKeys.clone(); }
    public int[] getMouseScratchReplayKeys() { return mouseScratchReplayKeys.clone(); }

	public boolean getJudgeKeyState(int key) {
		return keyboardJudgeQueue.isQueued(key) ? keyboardJudgeQueue.held(key) : getKeyState(key);
	}

	public void keyboardKeyChanged(long presstime, int key, boolean pressed) {
        keyboardKeyChanged(presstime, key, pressed, null, 0);
    }

    public void keyboardKeyChanged(long presstime, int key, boolean pressed,
            KeyboardTimingTrace.Accepted trace) {
        keyboardKeyChanged(presstime, key, pressed, trace, 0);
    }

    public void keyboardKeyChanged(long presstime, int key, boolean pressed,
            KeyboardTimingTrace.Accepted trace, int bindingColumn) {
        synchronized (keyboardJudgeQueue) {
            final long sourceBit = bindingColumn == 1 ? SOURCE_KEYBOARD_ALT : SOURCE_KEYBOARD;
            applySourceEdge(kbinput, sourceBit, presstime, key, pressed, true, trace);
        }
    }

    /** Accepts a translated controller edge on the input polling thread. */
    public void controllerKeyChanged(BMControllerInputProcessor device, long presstime, int key, boolean pressed) {
        controllerKeyChanged(device, presstime, key, pressed, 0);
    }

    public void controllerKeyChanged(BMControllerInputProcessor device, long presstime, int key, boolean pressed,
            int bindingColumn) {
        if (controllerBaseline && (pressed || replayInput)) return;
        synchronized (keyboardJudgeQueue) {
            final long sourceBit = device != null ? sourceMaskFor(device, false, bindingColumn) : SOURCE_OTHER;
            applySourceEdge(device, sourceBit, presstime, key, pressed, true, null);
        }
    }

    public void midiKeyChanged(long presstime, int key, boolean pressed, int bindingColumn) {
        synchronized (keyboardJudgeQueue) {
            final long sourceBit = bindingColumn == 1 ? SOURCE_MIDI_ALT : SOURCE_MIDI;
            applySourceEdge(midiinput, sourceBit, presstime, key, pressed, false, null);
        }
    }

    public void mouseScratchKeyChanged(KeyBoardInputProcesseor device, long presstime, int key, boolean pressed) {
        synchronized (keyboardJudgeQueue) {
            applySourceEdge(device, SOURCE_MOUSE_SCRATCH, presstime, key, pressed, true, null);
        }
    }

    private long[] ensureKeySourceMask() {
        long[] mask = keySourceMask;
        if (mask == null || mask.length < keystate.length) {
            mask = new long[Math.max(KEYSTATE_SIZE, keystate.length)];
            keySourceMask = mask;
        }
        return mask;
    }

    private long sourceMaskFor(BMSPlayerInputDevice device, boolean mouseScratch) {
        return sourceMaskFor(device, mouseScratch, 0);
    }

    private long sourceMaskFor(BMSPlayerInputDevice device, boolean mouseScratch, int bindingColumn) {
        if (mouseScratch) {
            return SOURCE_MOUSE_SCRATCH;
        }
        if (device == null) {
            return SOURCE_SYNTHETIC;
        }
        if (device == kbinput || device.type == Type.KEYBOARD) {
            return bindingColumn == 1 ? SOURCE_KEYBOARD_ALT : SOURCE_KEYBOARD;
        }
        if (device instanceof BMControllerInputProcessor controller) {
            java.util.IdentityHashMap<BMControllerInputProcessor, Long> map = controllerSourceMasks;
            if (map == null) {
                map = new java.util.IdentityHashMap<>();
                controllerSourceMasks = map;
            }
            Long existing = map.get(controller);
            long baseMask;
            if (existing != null) {
                baseMask = existing;
            } else {
                if (nextControllerSourceBit < CONTROLLER_BIT_OFFSET) {
                    nextControllerSourceBit = CONTROLLER_BIT_OFFSET;
                }
                baseMask = nextControllerSourceBit + 1 < 63 ? (1L << nextControllerSourceBit) : SOURCE_OTHER;
                if (nextControllerSourceBit + 1 < 63) {
                    nextControllerSourceBit += 2;
                }
                map.put(controller, baseMask);
            }
            if (baseMask == SOURCE_OTHER) {
                return SOURCE_OTHER;
            }
            return bindingColumn == 1 ? (baseMask << 1) : baseMask;
        }
        if (device == midiinput || device.type == Type.MIDI) {
            return bindingColumn == 1 ? SOURCE_MIDI_ALT : SOURCE_MIDI;
        }
        return SOURCE_OTHER;
    }

    private void applySourceEdge(BMSPlayerInputDevice device, long sourceBit, long presstime, int key,
            boolean pressed, boolean offerToQueue, KeyboardTimingTrace.Accepted trace) {
        if (key < 0 || key >= keystate.length || !enable || (overlayInput && pressed)) {
            return;
        }
        final long[] masks = ensureKeySourceMask();
        final long beforeMask = masks[key];
        final long afterMask = pressed ? (beforeMask | sourceBit) : (beforeMask & ~sourceBit);
        masks[key] = afterMask;
        final boolean nextState = pressed ? true : (beforeMask == 0L ? false : afterMask != 0L);
        if (keystate[key] != nextState) {
            if (device instanceof BMControllerInputProcessor controller)
                controller.recordGameWrite(time[key] != Long.MIN_VALUE);
            if (device == kbinput && Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
                input.getDiagnostics().gameWrite(key, time[key] != Long.MIN_VALUE, System.nanoTime());
            keystate[key] = nextState;
            time[key] = presstime;
            lastKeyDevice = device;
            if (starttime != 0) {
                if (device != null && device.type != null) {
                    this.type = device.type;
                }
                keylog.add(presstime - microMarginTime, key, nextState);
            }
            if (offerToQueue || keyboardJudgeQueue.isQueued(key)) {
                keyboardJudgeQueue.offer(key, nextState, presstime, replayInput ? null : trace);
                checkKeyboardQueueOverflow();
            }
        }
    }

    private void forceReleaseLaneLocked(BMSPlayerInputDevice device, long presstime, int key) {
        final long[] masks = keySourceMask;
        if (masks != null && key < masks.length) {
            masks[key] = 0L;
        }
        if (!enable || !keystate[key]) {
            return;
        }
        if (device == kbinput && Gdx.input instanceof PollingLwjgl3Input input && input.getDiagnostics() != null)
            input.getDiagnostics().gameWrite(key, time[key] != Long.MIN_VALUE, System.nanoTime());
        keystate[key] = false;
        time[key] = presstime;
        lastKeyDevice = device;
        if (starttime != 0) {
            keylog.add(presstime - microMarginTime, key, false);
        }
        keyboardJudgeQueue.offer(key, false, presstime, null);
        checkKeyboardQueueOverflow();
    }

	private void checkKeyboardQueueOverflow() {
		if (keyboardJudgeQueue.isOverflowed() && !keyboardQueueFaultReported) {
			keyboardQueueFaultReported = true;
			Logger.getGlobal().severe("Input judgment queue overflow; stopping to avoid invalid scores");
			if (Gdx.app != null) Gdx.app.exit();
		}
	}

	public void clearQueuedKeyboardTime(int key, long eventTime, boolean pressed) {
        clearQueuedInputTime(key, eventTime, pressed);
    }

    public void clearQueuedInputTime(int key, long eventTime, boolean pressed) {
		synchronized (keyboardJudgeQueue) {
			if (time[key] == eventTime && keystate[key] == pressed) resetKeyChangedTime(key);
		}
	}
	
	/** Read a short UI control tap without modifying the keyboard / judge queues. */
	public boolean isPlayControlTap(ControlKeys key) {
		return kbinput != null && kbinput.isPlayControlTap(key);
	}

	/** Consume a single ESC press for non-PLAY menus/panels, including ultra-short inter-poll taps. */
	public boolean consumeMenuEscape() {
		return kbinput != null && kbinput.consumeMenuEscape();
	}

	/** Mark any same-frame ESC tap as consumed after a modal or text overlay closes. */
	public void consumeEscapeTapThisFrame() {
		if (kbinput != null) {
			kbinput.consumeEscapeTapThisFrame();
		}
	}

	public boolean getControlKeyState(ControlKeys key) {
		return kbinput.getKeyState(key.keycode);
	}

	public boolean isControlKeyPressed(ControlKeys key) {
		return kbinput.isKeyPressed(key.keycode);
	}

	public boolean isControlKeyPressed(ControlKeys key, int heldModifiers, int... notHeldModifiers) {
		return kbinput.isKeyPressed(key.keycode, heldModifiers, notHeldModifiers);
	}
	
	protected void keyChanged(BMSPlayerInputDevice device, long presstime, int i, boolean pressed) {
		synchronized (keyboardJudgeQueue) {
			applySourceEdge(device, sourceMaskFor(device, false), presstime, i, pressed, false, null);
		}
	}

	public void setAnalogState(int i, boolean _isAnalog, float _analogValue) {
		if (!enable) {
			return;
		}
		if (analogScroll) {
			isAnalog[i] = _isAnalog;
			currentAnalogValue[i] = _analogValue;
		} else {
			isAnalog[i] = false;
			currentAnalogValue[i] = 0;
		}
	}

	public void resetAnalogInput(int i) {
		lastAnalogValue[i] = currentAnalogValue[i];
		analogLastResetTime[i] = System.currentTimeMillis();
	}

	public long getTimeSinceLastAnalogReset(int i) {
		return System.currentTimeMillis() - analogLastResetTime[i];
	}

	public int getAnalogDiff(int i) {
		return BMControllerInputProcessor.computeAnalogDiff(lastAnalogValue[i], currentAnalogValue[i]);
	}

	public boolean isAnalogInput(int i) {
		return isAnalog[i];
	}

	public int getAnalogDiffAndReset(int i, int msTolerance) {
		int dTicks = 0;
        if (getTimeSinceLastAnalogReset(i) <= msTolerance) {
            dTicks = Math.max(0,getAnalogDiff(i));
        }
        resetAnalogInput(i);
        return dTicks;
	}

	public KeyInputLog[] getKeyInputLog() {
		return keylog.toArray();
	}

	public void startChanged(boolean pressed) {
		updateSharedStart(1 << 0, pressed);
	}

	public void midiStartChanged(boolean pressed, int bindingColumn) {
		updateSharedStart(bindingColumn == 1 ? (1 << 2) : (1 << 1), pressed);
	}

	private synchronized void updateSharedStart(int bit, boolean pressed) {
		sharedStartMask = (pressed && !overlayInput) ? (sharedStartMask | bit) : (sharedStartMask & ~bit);
		startPressed = sharedStartMask != 0;
	}

	public boolean startPressed() {
		return startPressed || controllerStartMask != 0;
	}

	public boolean isActivated(KeyboardShortcut action) {
		return kbinput.consumeShortcut(action);
	}
	
	public boolean isSelectPressed() {
		return selectPressed || controllerSelectMask != 0;
	}

	public void setSelectPressed(boolean selectPressed) {
		updateSharedSelect(1 << 0, selectPressed);
	}

	public void midiSelectChanged(boolean pressed, int bindingColumn) {
		updateSharedSelect(bindingColumn == 1 ? (1 << 2) : (1 << 1), pressed);
	}

	private synchronized void updateSharedSelect(int bit, boolean pressed) {
		sharedSelectMask = (pressed && !overlayInput) ? (sharedSelectMask | bit) : (sharedSelectMask & ~bit);
		this.selectPressed = sharedSelectMask != 0;
	}

	public void functionChanged(boolean pressed) {
		updateSharedFunction(1 << 0, pressed);
	}

	public void midiFunctionChanged(boolean pressed, int bindingColumn) {
		updateSharedFunction(bindingColumn == 1 ? (1 << 2) : (1 << 1), pressed);
	}

	private synchronized void updateSharedFunction(int bit, boolean pressed) {
		sharedFunctionMask = (pressed && !overlayInput) ? (sharedFunctionMask | bit) : (sharedFunctionMask & ~bit);
		this.functionPressed = sharedFunctionMask != 0;
	}

	public synchronized void clearMidiControls() {
		final int midiBits = (1 << 1) | (1 << 2);
		sharedStartMask &= ~midiBits;
		sharedSelectMask &= ~midiBits;
		sharedFunctionMask &= ~midiBits;
		startPressed = sharedStartMask != 0;
		selectPressed = sharedSelectMask != 0;
		functionPressed = sharedFunctionMask != 0;
	}

	public boolean isFunctionPressed() {
		return functionPressed || controllerFunctionMask != 0;
	}

	public KeyBoardInputProcesseor getKeyBoardInputProcesseor() {
		return kbinput;
	}

	public BMControllerInputProcessor[] getBMInputProcessor() {
		return bminput;
	}

	public MidiInputProcessor getMidiInputProcessor() {
		return midiinput;
	}

	public int getMouseX() {
		return mousex;
	}

	public int getMouseY() {
		return mousey;
	}

	public int getMouseButton() {
		return mousebutton;
	}

	public boolean isMousePressed() {
		return mousepressed;
	}

	public void setMousePressed() {
		mousepressed = false;
	}

	public boolean isMouseDragged() {
		return mousedragged;
	}

	public void setMouseDragged() {
		mousedragged = false;
	}

	public boolean isMouseMoved() {
		return mouseMoved;
	}

	public void setMouseMoved(boolean mouseMoved) {
		this.mouseMoved = mouseMoved;
	}

	public int getScroll() {
		return (int) -scrollY;
	}

	public void mouseMoved(int x, int y, Resolution resolution) {
		if (Gdx.graphics.getWidth() <= 0 || Gdx.graphics.getHeight() <= 0) return;
		setMouseMoved(true);
		updateMousePosition(x, y, resolution);
	}

	public void mousePressed(int x, int y, int button, Resolution resolution) {
		if (Gdx.graphics.getWidth() <= 0 || Gdx.graphics.getHeight() <= 0) return;
		mousebutton = button;
		updateMousePosition(x, y, resolution);
		mousepressed = true;
	}

	public void mouseDragged(int x, int y, Resolution resolution) {
		if (Gdx.graphics.getWidth() <= 0 || Gdx.graphics.getHeight() <= 0) return;
		updateMousePosition(x, y, resolution);
		mousedragged = true;
	}

	private void updateMousePosition(int x, int y, Resolution resolution) {
		mousex = MouseCoordinates.skinX(x, resolution.width, Gdx.graphics.getWidth());
		mousey = MouseCoordinates.skinY(y, resolution.height, Gdx.graphics.getHeight());
	}

	public void addScroll(float amountX, float amountY) {
		scrollX += amountX;
		scrollY += amountY;
	}

	public float getScrollX() {
		return scrollX;
	}

	public float getScrollY() {
		return scrollY;
	}

	public void resetScroll() {
		scrollX = scrollY = 0;
	}

	static public volatile Runnable controllerPollRunner = null;

	private void clearControllerEvents() {
		for (BMControllerInputProcessor controller : bminput) controller.clear();
	}

	public void poll() {
		final Runnable controllerPoll;
		final long boundary, now;
		synchronized (kbinput) {
			if (closing || controllerReadInProgress) return;
			if (Gdx.input instanceof PollingLwjgl3Input input) {
				if (input.getDiagnostics() != null) input.getDiagnostics().poll(System.nanoTime());
				if (input.getFrameDiagnostics() != null) input.getFrameDiagnostics().workerPoll(System.nanoTime());
			}
			final long origin = starttime;
			now = System.nanoTime() / 1000 - origin;
			if (windowInputActive) kbinput.poll(now, origin);
			controllerPoll = controllerPollRunner;
			boundary = inputBoundaryGeneration;
			controllerReadInProgress = true;
		}

		// Native polling can block or re-enter window callbacks. Keep it outside
		// the keyboard monitor, but retain the original poll timestamp for replay.
		try {
			if (controllerPoll != null) controllerPoll.run();
		} catch (RuntimeException | Error failure) {
			synchronized (kbinput) { controllerReadInProgress = false; }
			throw failure;
		}

		synchronized (kbinput) {
			controllerReadInProgress = false;
			if (closing) return;
			if (controllerPoll != controllerPollRunner || boundary != inputBoundaryGeneration) {
				// A backend can finish publishing just before this lock is reacquired.
				// Drop its FIFO and consume the next snapshot as a held-key baseline.
				// Still forward releases of previously accepted holds across clock changes.
				clearControllerEvents();
				controllerBaseline = true;
				return;
			}
			if (controllerManager instanceof SdlRawControllerManager sdl) registerSdlControllers(sdl);
			if (controllerManager instanceof JInputControllerManager jinput) registerJInputControllers(jinput);
			if (!windowInputActive) return;
			for (BMControllerInputProcessor controller : bminput) controller.poll(now);
			controllerBaseline = false;
		}
	}

    private void registerSdlControllers(SdlRawControllerManager manager) {
        var inventory = manager.controllerInventory();
        if (sdlControllerVersion == inventory.version()) return;
        for (Controller controller : inventory.controllers()) {
            boolean known = false;
            for (var existing : bminput) if (existing.getController() == controller) { known = true; break; }
            if (known) continue;
            String name = controller.getName();
            int suffix = 1;
            for (var existing : bminput) if (existing.getName().equals(name)) name = controller.getName() + "-" + ++suffix;
            var settings = new ControllerConfig();
            var added = new BMControllerInputProcessor(this, name, controller, settings);
            var updated = Arrays.copyOf(bminput, bminput.length + 1);
            updated[bminput.length] = added;
            bminput = updated;
            devices.add(added);
            if (!windowInputActive) added.setWindowActive(false);
            if (currentControllerConfigs != null) applyNewControllerConfig(added);
            if (!replayInput) {
                int[] keys = added.getQueuedGameKeys();
                synchronized (keyboardJudgeQueue) {
                    keyboardJudgeQueue.include(keys, keystate);
                    controllerReplayKeys = mergeEventKeys(controllerReplayKeys, keys);
                }
            }
            Logger.getGlobal().info("SDL3 controller attached: " + name);
        }
        sdlControllerVersion = inventory.version();
    }

    private void registerJInputControllers(JInputControllerManager manager) {
        var inventory = manager.controllerInventory();
        if (jinputControllerVersion == inventory.version()) return;
        java.util.List<BMControllerInputProcessor> newlyAdded = new java.util.ArrayList<>();
        for (Controller controller : inventory.controllers()) {
            boolean known = false;
            for (var existing : bminput) if (existing.getController() == controller) { known = true; break; }
            if (known) continue;
            Logger.getGlobal().info("コントローラーを検出 : " + controller.getName());
            String name = controller.getName();
            int suffix = 1;
            for (var existing : bminput) if (existing.getName().equals(name)) name = controller.getName() + "-" + ++suffix;
            ControllerConfig initialSettings = Stream.of(initialMode7ControllerConfigs)
                    .filter(m -> m != null && matchesControllerName(m.getName(), controller.getName()))
                    .findFirst()
                    .orElse(new ControllerConfig());
            var added = new BMControllerInputProcessor(this, name, controller, initialSettings);
            var updated = Arrays.copyOf(bminput, bminput.length + 1);
            updated[bminput.length] = added;
            bminput = updated;
            devices.add(added);
            if (!windowInputActive) added.setWindowActive(false);
            newlyAdded.add(added);
            Logger.getGlobal().info("Async JInput controller attached: " + name);
        }
        if (!newlyAdded.isEmpty()) {
            if (currentControllerConfigs != null) {
                if (bminput.length == newlyAdded.size()) {
                    applyControllerConfigsLocked(currentControllerConfigs);
                } else {
                    for (BMControllerInputProcessor added : newlyAdded) {
                        applyNewControllerConfig(added);
                    }
                }
            }
            for (BMControllerInputProcessor added : newlyAdded) {
                added.requireInitialBaseline();
            }
            if (!replayInput) {
                for (BMControllerInputProcessor added : newlyAdded) {
                    int[] keys = added.getQueuedGameKeys();
                    synchronized (keyboardJudgeQueue) {
                        keyboardJudgeQueue.include(keys, keystate);
                        controllerReplayKeys = mergeEventKeys(controllerReplayKeys, keys);
                    }
                }
            }
        }
        jinputControllerVersion = inventory.version();
    }

    private void applyNewControllerConfig(BMControllerInputProcessor added) {
        if (added == null || currentControllerConfigs == null || currentControllerConfigs.length == 0) {
            return;
        }
        final int n = currentControllerConfigs.length;
        BMControllerInputProcessor[] slots = activeSlotControllers;
        if (slots == null || slots.length != n) {
            slots = new BMControllerInputProcessor[n];
        } else {
            slots = slots.clone();
        }
        // Clear any stale disconnected slot reference before matching.
        for (int i = 0; i < n; i++) {
            if (slots[i] != null && !slots[i].isConnected()) {
                slots[i] = null;
            }
        }
        // Pass 1: exact remembered-name match into an open slot (or replacing a runtime fallback on its remembered slot).
        for (int i = 0; i < n; i++) {
            final ControllerConfig settings = currentControllerConfigs[i];
            if (settings == null) continue;
            final String saved = settings.getName();
            if (saved != null && !saved.isEmpty() && matchesControllerName(saved, added.getName())) {
                if (slots[i] == null || !matchesControllerName(saved, slots[i].getName())) {
                    if (slots[i] != null) {
                        slots[i].setEnable(false);
                    }
                    added.setControlSide(i == 0 ? 0 : 1);
                    added.setConfig(settings);
                    added.setEnable(true);
                    slots[i] = added;
                    activeSlotControllers = slots;
                    return;
                }
            }
        }
        // Pass 2: blank/uninitialized slot gets the newly attached device and remembers its name.
        for (int i = 0; i < n; i++) {
            final ControllerConfig settings = currentControllerConfigs[i];
            if (settings == null || slots[i] != null) continue;
            if (settings.getName() == null || settings.getName().isEmpty()) {
                settings.setName(added.getName());
                added.setControlSide(i == 0 ? 0 : 1);
                added.setConfig(settings);
                added.setEnable(true);
                slots[i] = added;
                activeSlotControllers = slots;
                return;
            }
        }
        // Pass 3: open slot fallback (SP auto-takeover / DP open-slot deterministic assignment) without wiping saved names.
        for (int i = 0; i < n; i++) {
            final ControllerConfig settings = currentControllerConfigs[i];
            if (settings == null || slots[i] != null) continue;
            added.setControlSide(i == 0 ? 0 : 1);
            added.setConfig(settings);
            added.setEnable(true);
            slots[i] = added;
            activeSlotControllers = slots;
            return;
        }
    }

	/** Serialize boundaries with polling; accepted judgment/replay events retain their order and clocks. */
	void windowActivityChanged(boolean active) {
		synchronized (kbinput) {
            if (windowFocused == active) return;
            inputBoundaryGeneration++;
			windowFocused = active;
			updateInputActivity();
		}
	}

	public void setOverlayInput(boolean overlay) {
		synchronized (kbinput) {
			if (overlay == overlayInput) return;
            inputBoundaryGeneration++;
			overlayInput = overlay;
			if (Gdx.input instanceof PollingLwjgl3Input polling) polling.setOverlayActive(overlay);
			updateInputActivity();
			if (!overlay && windowInputActive) kbinput.suppressHeldControlKeys();
		}
	}

	public boolean isOverlayInput() { return overlayInput; }

	/**
	 * Enables or disables non-disruptive live-play menu mode ({@code LIVE_PLAY_MENU}).
	 *
	 * <p>Unlike {@link #setOverlayInput(boolean)}, this NEVER calls {@code updateInputActivity()},
	 * NEVER increments {@code inputBoundaryGeneration}, NEVER injects synthetic key-up events,
	 * NEVER clears {@code keystate[]}, and NEVER disrupts raw keyboard, controller, MIDI polling,
	 * or {@code JudgeEventQueue}.
	 */
	public void setLiveMenuInput(boolean active) {
		if (liveMenuInput == active) return;
		liveMenuInput = active;
		if (Gdx.input instanceof PollingLwjgl3Input polling) {
			polling.setLiveMenuActive(active);
		}
	}

	public boolean isLiveMenuInput() {
		return liveMenuInput;
	}

	public void setReplaySpeedKeysActive(boolean active) {
		replaySpeedKeysActive = active;
	}

	public boolean isReplaySpeedKeysActive() {
		return replaySpeedKeysActive;
	}

	/**
	 * Returns true if {@code libgdxKeycode} is bound to an active gameplay lane key, START, SELECT,
	 * or (when {@link #isReplaySpeedKeysActive()} is true) replay/autoplay speed keys 1-4.
	 */
	public boolean isActivePlayKey(int libgdxKeycode) {
		return isActivePlayKey(libgdxKeycode, replaySpeedKeysActive);
	}

	/**
	 * Returns true if {@code libgdxKeycode} is bound to an active gameplay lane key, START, SELECT,
	 * or (when {@code replayOrAutoplay} is true) replay/autoplay speed keys 1-4.
	 * Live-play menus and hotkeys MUST NOT consume or double-trigger these keys.
	 */
	public boolean isActivePlayKey(int libgdxKeycode, boolean replayOrAutoplay) {
		if (libgdxKeycode < 0) {
			return false;
		}
		if ((activeKeyboardStartKey >= 0 && libgdxKeycode == activeKeyboardStartKey)
				|| (activeKeyboardSelectKey >= 0 && libgdxKeycode == activeKeyboardSelectKey)
				|| (activeKeyboardFunctionKey >= 0 && libgdxKeycode == activeKeyboardFunctionKey)) {
			return true;
		}
		final int[] laneKeys = activeKeyboardLaneKeys;
		if (laneKeys != null) {
			for (int key : laneKeys) {
				if (key == libgdxKeycode) {
					return true;
				}
			}
		}
		if (replayOrAutoplay && (libgdxKeycode == com.badlogic.gdx.Input.Keys.NUM_1
				|| libgdxKeycode == com.badlogic.gdx.Input.Keys.NUM_2
				|| libgdxKeycode == com.badlogic.gdx.Input.Keys.NUM_3
				|| libgdxKeycode == com.badlogic.gdx.Input.Keys.NUM_4)) {
			return true;
		}
		return false;
	}

	long getInputBoundaryGenerationForTest() {
		return inputBoundaryGeneration;
	}

	private void updateInputActivity() {
		boolean active = windowFocused && !overlayInput;
		if (closing || active == windowInputActive) return;
		windowInputActive = active;
		if (!active && !replayInput) {
			long now = System.nanoTime() / 1000 - starttime;
			synchronized (keyboardJudgeQueue) {
				long[] masks = keySourceMask;
				for (int key = 0; key < keystate.length; key++)
					if (keystate[key] || (masks != null && key < masks.length && masks[key] != 0L))
						forceReleaseLaneLocked(kbinput, now, key);
			}
			sharedStartMask = sharedSelectMask = sharedFunctionMask = 0;
			startPressed = selectPressed = functionPressed = mousepressed = mousedragged = false;
            controllerStartMask = controllerSelectMask = controllerFunctionMask = 0;
			mouseMoved = false;
			scrollX = scrollY = 0;
			Arrays.fill(isAnalog, false);
			Arrays.fill(currentAnalogValue, 0);
			Arrays.fill(lastAnalogValue, 0);
		}
		kbinput.resetWindowInput();
		for (BMControllerInputProcessor controller : bminput) controller.setWindowActive(active);
	}

	public void startPolling() { polling.start(); }

	private boolean stopPolling() {
		closing = true;
		return polling == null || polling.stopAndJoin();
	}

	public void dispose() {
		closing = true;
		if (polling != null) polling.close();
		else releaseDevices();
	}

	private void releaseDevices() {
		if (!devicesReleased.compareAndSet(false, true)) return;
		closing = true;
		if (windowInput != null) windowInput.clearActivityListener(windowActivityListener);
		try {
			if (midiinput != null) midiinput.close();
		} finally {
			try {
				synchronized (kbinput) {
					inputBoundaryGeneration++;
					enable = false;
					if (bminput != null) for (BMControllerInputProcessor controller : bminput) controller.setEnable(false);
					synchronized (keyboardJudgeQueue) {
						if (keySourceMask != null) Arrays.fill(keySourceMask, 0L);
						Arrays.fill(keystate, false);
						Arrays.fill(time, Long.MIN_VALUE);
						keyboardJudgeQueue.end();
					}
				}
			} finally {
				if (controllerManager != null) controllerManager.dispose();
			}
		}
	}

	static boolean matchesControllerName(String configured, String detected) {
		if (configured == null || detected == null) return false;
		return configured.equals(detected) || configured.equals(new String(
				detected.getBytes(java.nio.charset.Charset.forName("EUC_JP")), StandardCharsets.UTF_8));
	}
	
	/**
	 * キーロガー
	 * 
	 * @author exch
	 */
	private static class KeyLogger {
		
		public static final int INITIAL_LOG_COUNT = 10000;
		
		private final Array<KeyInputLog> keylog;
		
		private final KeyInputLog[] logpool;
		private int exportedSlots;

		public KeyLogger() {
			keylog = new Array<KeyInputLog>(INITIAL_LOG_COUNT);
			logpool = new KeyInputLog[INITIAL_LOG_COUNT];
			refill(logpool.length);
		}

		private void refill(int count) {
			for (int i = 0; i < count; i++) logpool[i] = new KeyInputLog();
		}
		
		/**
		 * キー入力ログを追加する
		 * 
		 * @param presstime キー入力時間(us)
		 * @param keycode キーコード
		 * @param pressed 押されたかどうか
		 */
		public synchronized void add(long presstime, int keycode, boolean pressed) {
			final KeyInputLog log = keylog.size < logpool.length ? logpool[keylog.size] : new KeyInputLog();
			log.setData(presstime, keycode, pressed);
			keylog.add(log);
		}
		
		/**
		 * キーログをクリアする
		 */
		public synchronized void clear() {
			keylog.clear();
			// Replay arrays retain the original entries. Replace only the prefix they can still reference.
			refill(exportedSlots);
			exportedSlots = 0;
		}
		
		/**
		 * 
		 * @return
		 */
		public synchronized KeyInputLog[] toArray() {
			// The log only grows between clears, so the latest snapshot covers every earlier one.
			exportedSlots = Math.min(keylog.size, logpool.length);
			return keylog.toArray(KeyInputLog.class);
		}
	}
}
