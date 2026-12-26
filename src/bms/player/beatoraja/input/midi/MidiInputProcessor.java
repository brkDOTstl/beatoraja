package bms.player.beatoraja.input.midi;

import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.input.BMSPlayerInputDevice;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;

import javax.sound.midi.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * MIDIデバイス入力処理用クラス
 *
 * @author excln
 */
public final class MidiInputProcessor extends BMSPlayerInputDevice implements AutoCloseable {

	static final int MaxKeys = 128;

	ArrayList<MidiDevice> devices = new ArrayList<>();
	MidiReceiver receiver = new MidiReceiver();
	private final ArrayList<MidiDevice> openedDevices = new ArrayList<>();
	private final ArrayList<Transmitter> transmitters = new ArrayList<>();
	private boolean opened, closed;

	// milliseconds
	long starttime = 0;

	int pitch = 0;

	boolean lastPressedKeyAvailable = false;
	MidiConfig.Input lastPressedKey = new MidiConfig.Input();

	// pitch value: -8192 ~ 8191
	final int pitchThreshold = 8192 / 32;

	// MIDI note number -> game key number
	// NOTE: この方法だと1つのMIDIキーに複数キー割り当てが不可能
	KeyHandler[] keyMap = new KeyHandler[MaxKeys];
	private final boolean[] noteHeld = new boolean[MaxKeys];
	private volatile boolean pitchBendUpHeld;
	private volatile boolean pitchBendDownHeld;

	KeyHandler pitchBendUp, pitchBendDown;

	public MidiInputProcessor(BMSPlayerInputProcessor inputProcessor) {
		this(inputProcessor, discoverDevices());
	}

	MidiInputProcessor(BMSPlayerInputProcessor inputProcessor, List<MidiDevice> devices) {
		super(inputProcessor, Type.MIDI);
		this.devices.addAll(devices);
		clearHandlers();
	}

	private static List<MidiDevice> discoverDevices() {
		var devices = new ArrayList<MidiDevice>();
		MidiDevice.Info[] infos = MidiSystem.getMidiDeviceInfo();
		for (MidiDevice.Info info : infos) {
			try {
				MidiDevice device = MidiSystem.getMidiDevice(info);
				if (isInputCapable(device)) {
					devices.add(device);
				}
			} catch (MidiUnavailableException e) {
			}
		}

		return devices;
	}

	/** Returns whether {@code device} can transmit incoming MIDI messages (excludes output-only devices). */
	static boolean isInputCapable(MidiDevice device) {
		return device != null && device.getMaxTransmitters() != 0;
	}

	public synchronized void open() {
		if (opened || closed) return;
		opened = true;
		try {
			for (MidiDevice device : devices) {
				if (!isInputCapable(device)) {
					continue;
				}
				openedDevices.add(device);
				try {
					device.open();
					Transmitter transmitter = device.getTransmitter();
					transmitters.add(transmitter);
					transmitter.setReceiver(receiver);
				} catch (MidiUnavailableException e) {
					closeResource(device::close);
					openedDevices.remove(openedDevices.size() - 1);
				}
			}
		} catch (RuntimeException | Error e) {
			close();
			throw e;
		}
	}

	public synchronized void close() {
		if (closed) return;
		closed = true;
		// Gate/wait for callbacks first; never hold the receiver monitor while closing a device.
		receiver.close();
		for (Transmitter transmitter : transmitters) closeResource(transmitter::close);
		for (MidiDevice device : openedDevices) closeResource(device::close);
		transmitters.clear(); openedDevices.clear(); devices.clear();
		clearHandlers();
	}

	public synchronized boolean hasOpenedDevices() {
		return !openedDevices.isEmpty();
	}

	public synchronized String getOpenedDeviceSummary() {
		if (openedDevices.isEmpty()) {
			return "";
		}
		final String first = openedDevices.get(0).getDeviceInfo().getName();
		if (openedDevices.size() == 1) {
			return first != null ? first : "";
		}
		return (first != null ? first : "MIDI") + " (+" + (openedDevices.size() - 1) + ")";
	}

	private static void closeResource(Runnable close) {
		try { close.run(); }
		catch (Throwable e) { Logger.getGlobal().log(Level.WARNING, "MIDI input cleanup failed", e); }
	}

	public void setConfig(MidiConfig config) {
		clear();
		clearHandlers();
		if (bmsPlayerInputProcessor != null) {
			bmsPlayerInputProcessor.clearMidiControls();
		}

		MidiConfig.Input[] keys = config.getKeys();
		for (int i=0; i<keys.length; i++) {
			final int key = i;
			setHandler(keys[i], pressed -> {
				bmsPlayerInputProcessor.midiKeyChanged(currentTime(), key, pressed, 0);
				bmsPlayerInputProcessor.setAnalogState(key, false, 0);
			});
		}
		MidiConfig.Input[] secondaryKeys = config.getSecondaryKeys();
		if (secondaryKeys != null) {
			for (int i = 0; i < Math.min(secondaryKeys.length, keys.length); i++) {
				final int key = i;
				setHandler(secondaryKeys[i], pressed -> {
					bmsPlayerInputProcessor.midiKeyChanged(currentTime(), key, pressed, 1);
					bmsPlayerInputProcessor.setAnalogState(key, false, 0);
				});
			}
		}

		setHandler(config.getStart(), pressed -> {
			bmsPlayerInputProcessor.midiStartChanged(pressed, 0);
		});
		setHandler(config.getSecondaryStart(), pressed -> {
			bmsPlayerInputProcessor.midiStartChanged(pressed, 1);
		});
		setHandler(config.getSelect(), pressed -> {
			bmsPlayerInputProcessor.midiSelectChanged(pressed, 0);
		});
		setHandler(config.getSecondarySelect(), pressed -> {
			bmsPlayerInputProcessor.midiSelectChanged(pressed, 1);
		});
		setHandler(config.getFunction(), pressed -> {
			bmsPlayerInputProcessor.midiFunctionChanged(pressed, 0);
		});
		setHandler(config.getSecondaryFunction(), pressed -> {
			bmsPlayerInputProcessor.midiFunctionChanged(pressed, 1);
		});
	}

	public void setStartTime(long starttime) {
		this.starttime = starttime;
	}

	public void clear() {
		lastPressedKeyAvailable = false;
		Arrays.fill(noteHeld, false);
		pitchBendUpHeld = false;
		pitchBendDownHeld = false;
	}

	/** Read-only live physical MIDI state for KeyConfig non-capturing test feedback. */
	public boolean isInputPhysicallyPressed(MidiConfig.Input input) {
		if (input == null || closed || !hasOpenedDevices()) {
			return false;
		}
		return switch (input.type) {
			case NOTE -> input.value >= 0 && input.value < MaxKeys && noteHeld[input.value];
			case PITCH_BEND -> input.value > 0 ? pitchBendUpHeld : (input.value < 0 && pitchBendDownHeld);
			case CONTROL_CHANGE -> false;
		};
	}

	public void clearHandlers() {
		Arrays.fill(keyMap, null);
		pitchBendUp = null;
		pitchBendDown = null;
	}

	void setHandler(MidiConfig.Input input, KeyHandler handler) {
		if (input == null)
			return;
		switch (input.type) {
			case NOTE:
				if (input.value >= 0 && input.value < MaxKeys && keyMap[input.value] == null) {
					keyMap[input.value] = handler;
				}
				break;
			case PITCH_BEND:
				if (input.value > 0 && pitchBendUp == null) {
					pitchBendUp = handler;
				} else if (input.value < 0 && pitchBendDown == null) {
					pitchBendDown = handler;
				}
				break;
			case CONTROL_CHANGE:
				break;
		}
	}

	void noteOff(int num) {
		if (num >= 0 && num < MaxKeys) {
			noteHeld[num] = false;
		}
		if (keyMap[num] != null) {
			keyMap[num].accept(false);
		}
	}

	void noteOn(int num) {
		if (num >= 0 && num < MaxKeys) {
			noteHeld[num] = true;
		}
		lastPressedKeyAvailable = true;
		lastPressedKey.type = MidiConfig.Input.Type.NOTE;
		lastPressedKey.value = num;
		if (keyMap[num] != null) {
			keyMap[num].accept(true);
		}
	}

	void onPitchBendUp(boolean pressed) {
		pitchBendUpHeld = pressed;
		if (pressed) {
			lastPressedKeyAvailable = true;
			lastPressedKey.type = MidiConfig.Input.Type.PITCH_BEND;
			lastPressedKey.value = 1;
		}
		if (pitchBendUp != null) {
			pitchBendUp.accept(pressed);
		}
	}

	void onPitchBendDown(boolean pressed) {
		pitchBendDownHeld = pressed;
		if (pressed) {
			lastPressedKeyAvailable = true;
			lastPressedKey.type = MidiConfig.Input.Type.PITCH_BEND;
			lastPressedKey.value = -1;
		}
		if (pitchBendDown != null) {
			pitchBendDown.accept(pressed);
		}
	}

	long currentTime() {
		return System.nanoTime() / 1000 - starttime;
	}

	public boolean hasLastPressedKey() {
		return lastPressedKeyAvailable;
	}

	public MidiConfig.Input getLastPressedKey() {
		return lastPressedKeyAvailable ? new MidiConfig.Input(lastPressedKey) : null;
	}

	public void clearLastPressedKey() {
		lastPressedKeyAvailable = false;
	}

	private final class MidiReceiver implements Receiver {
		private boolean closed;

		public synchronized void send(MidiMessage message, long timeStamp) {
			if (closed) return;
			if (message instanceof ShortMessage) {
				ShortMessage sm = (ShortMessage)message;
				switch (sm.getCommand()) {
					case ShortMessage.NOTE_OFF:
						noteOff(sm.getData1());
						break;
					case ShortMessage.NOTE_ON:
						if (sm.getData2() == 0) {
							noteOff(sm.getData1());
						} else {
							noteOn(sm.getData1());
						}
						break;
					case ShortMessage.PITCH_BEND: {
						int newPitch = (int)(short)((sm.getData1() & 0x7f) | ((sm.getData2() & 0x7f) << 7)) - 0x2000;
						if (newPitch > pitchThreshold) {
							if (pitch < -pitchThreshold) {
								onPitchBendDown(false);
							}
							if (pitch <= pitchThreshold) {
								onPitchBendUp(true);
							}
						} else if (newPitch < -pitchThreshold) {
							if (pitch > pitchThreshold) {
								onPitchBendUp(false);
							}
							if (pitch >= -pitchThreshold) {
								onPitchBendDown(true);
							}
						} else {
							if (pitch > pitchThreshold) {
								onPitchBendUp(false);
							}
							if (pitch < -pitchThreshold) {
								onPitchBendDown(false);
							}
						}
						pitch = newPitch;
						break;
					}
				}
			}
		}

		public synchronized void close(){ closed = true; }
	}
	
	private interface KeyHandler {
		
		public void accept(boolean pressed);
	}
}
