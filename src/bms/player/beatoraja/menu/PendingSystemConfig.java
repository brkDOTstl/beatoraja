package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.input.controller.ControllerBackend;

/**
 * Holds next-launch overrides for restart-required system settings without mutating the live
 * {@link Config} instance.
 *
 * <p>Keeping restart-required fields isolated from {@code MainController.config} ensures live
 * skin projection, window/mouse coordinate mapping, audio drivers, and input polling remain
 * strictly consistent for the duration of the running process, while {@link #buildConfigForDisk}
 * merges these staged values into a deep-cloned {@link Config} for atomic persistence.
 */
public final class PendingSystemConfig {

	public record Snapshot(
			Config.DisplayMode displaymode,
			Resolution resolution,
			AudioConfig.DriverType audioDriver,
			boolean hasPendingAudioDriverName,
			String audioDriverName,
			Integer sampleRate,
			Integer deviceBufferSize,
			Integer deviceSimultaneousSources,
			ControllerBackend controllerBackend,
			Boolean analogScroll,
			Integer analogTicksPerScroll,
			Integer scrolldurationlow,
			Integer scrolldurationhigh) {
	}

	private Config.DisplayMode displaymode;
	private Resolution resolution;
	private AudioConfig.DriverType audioDriver;
	private boolean hasPendingAudioDriverName;
	private String audioDriverName;
	private Integer sampleRate;
	private Integer deviceBufferSize;
	private Integer deviceSimultaneousSources;
	private ControllerBackend controllerBackend;
	private Boolean analogScroll;
	private Integer analogTicksPerScroll;
	private Integer scrolldurationlow;
	private Integer scrolldurationhigh;

	public Snapshot snapshot() {
		return new Snapshot(
				displaymode,
				resolution,
				audioDriver,
				hasPendingAudioDriverName,
				audioDriverName,
				sampleRate,
				deviceBufferSize,
				deviceSimultaneousSources,
				controllerBackend,
				analogScroll,
				analogTicksPerScroll,
				scrolldurationlow,
				scrolldurationhigh);
	}

	public void restore(Snapshot snap) {
		if (snap == null) {
			clearAll();
			return;
		}
		this.displaymode = snap.displaymode();
		this.resolution = snap.resolution();
		this.audioDriver = snap.audioDriver();
		this.hasPendingAudioDriverName = snap.hasPendingAudioDriverName();
		this.audioDriverName = snap.audioDriverName();
		this.sampleRate = snap.sampleRate();
		this.deviceBufferSize = snap.deviceBufferSize();
		this.deviceSimultaneousSources = snap.deviceSimultaneousSources();
		this.controllerBackend = snap.controllerBackend();
		this.analogScroll = snap.analogScroll();
		this.analogTicksPerScroll = snap.analogTicksPerScroll();
		this.scrolldurationlow = snap.scrolldurationlow();
		this.scrolldurationhigh = snap.scrolldurationhigh();
	}

	public void clearAll() {
		displaymode = null;
		resolution = null;
		audioDriver = null;
		hasPendingAudioDriverName = false;
		audioDriverName = null;
		sampleRate = null;
		deviceBufferSize = null;
		deviceSimultaneousSources = null;
		controllerBackend = null;
		analogScroll = null;
		analogTicksPerScroll = null;
		scrolldurationlow = null;
		scrolldurationhigh = null;
	}

	// ---- Pending setters (clear automatically when returning to live value) --------------------

	public void setDisplaymode(Config.DisplayMode value, Config live) {
		if (value == null || (live != null && value == live.getDisplaymode())) {
			displaymode = null;
		} else {
			displaymode = value;
		}
	}

	public void clearDisplaymode() {
		displaymode = null;
	}

	public void setResolution(Resolution value, Config live) {
		if (value == null || (live != null && value == live.getResolution())) {
			resolution = null;
		} else {
			resolution = value;
		}
	}

	public void setAudioDriver(AudioConfig.DriverType value, Config live) {
		final AudioConfig liveAudio = audioOf(live);
		if (value == null || (liveAudio != null && value == liveAudio.getDriver())) {
			audioDriver = null;
		} else {
			audioDriver = value;
		}
	}

	public void setAudioDriverName(String value, Config live) {
		final String normalized = (value != null && !value.isBlank()) ? value : null;
		final AudioConfig liveAudio = audioOf(live);
		final String liveName = liveAudio != null && liveAudio.getDriverName() != null && !liveAudio.getDriverName().isBlank()
				? liveAudio.getDriverName() : null;
		if (liveAudio != null && Objects.equals(normalized, liveName)) {
			hasPendingAudioDriverName = false;
			audioDriverName = null;
		} else {
			hasPendingAudioDriverName = true;
			audioDriverName = normalized;
		}
	}

	public void setSampleRate(int value, Config live) {
		final int clamped = value <= 0 ? 0 : Math.max(8000, Math.min(384000, value));
		final AudioConfig liveAudio = audioOf(live);
		if (liveAudio != null && clamped == liveAudio.getSampleRate()) {
			sampleRate = null;
		} else {
			sampleRate = clamped;
		}
	}

	public void setDeviceBufferSize(int value, Config live) {
		final int clamped = Math.max(AudioConfig.DEVICE_BUFFER_SIZE_MIN,
				Math.min(AudioConfig.DEVICE_BUFFER_SIZE_MAX, value));
		final AudioConfig liveAudio = audioOf(live);
		if (liveAudio != null && clamped == liveAudio.getDeviceBufferSize()) {
			deviceBufferSize = null;
		} else {
			deviceBufferSize = clamped;
		}
	}

	public void setDeviceSimultaneousSources(int value, Config live) {
		final int clamped = Math.max(AudioConfig.DEVICE_SIMULTANEOUS_SOURCES_MIN,
				Math.min(AudioConfig.DEVICE_SIMULTANEOUS_SOURCES_MAX, value));
		final AudioConfig liveAudio = audioOf(live);
		if (liveAudio != null && clamped == liveAudio.getDeviceSimultaneousSources()) {
			deviceSimultaneousSources = null;
		} else {
			deviceSimultaneousSources = clamped;
		}
	}

	public void setControllerBackend(ControllerBackend value, Config live) {
		if (value == null || (live != null && value == live.getControllerBackend())) {
			controllerBackend = null;
		} else {
			controllerBackend = value;
		}
	}

	public void setAnalogScroll(boolean value, Config live) {
		if (live != null && value == live.isAnalogScroll()) {
			analogScroll = null;
		} else {
			analogScroll = value;
		}
	}

	public void setAnalogTicksPerScroll(int value, Config live) {
		final int clamped = Math.max(Config.ANALOG_TICKS_PER_SCROLL_MIN,
				Math.min(Config.ANALOG_TICKS_PER_SCROLL_MAX, value));
		if (live != null && clamped == live.getAnalogTicksPerScroll()) {
			analogTicksPerScroll = null;
		} else {
			analogTicksPerScroll = clamped;
		}
	}

	public void setScrollDurationLow(int value, Config live) {
		final int clamped = Math.max(Config.SCROLL_DURATION_LOW_MIN,
				Math.min(Config.SCROLL_DURATION_LOW_MAX, value));
		if (live != null && clamped == live.getScrollDurationLow()) {
			scrolldurationlow = null;
		} else {
			scrolldurationlow = clamped;
		}
	}

	public void setScrollDurationHigh(int value, Config live) {
		final int clamped = Math.max(1, Math.min(1000, value));
		if (live != null && clamped == live.getScrollDurationHigh()) {
			scrolldurationhigh = null;
		} else {
			scrolldurationhigh = clamped;
		}
	}

	// ---- Effective values (staged pending or live fallback) ------------------------------------

	public Config.DisplayMode effectiveDisplaymode(Config live) {
		if (displaymode != null) return displaymode;
		return live != null && live.getDisplaymode() != null ? live.getDisplaymode() : Config.DisplayMode.WINDOW;
	}

	public Resolution effectiveResolution(Config live) {
		if (resolution != null) return resolution;
		return live != null && live.getResolution() != null ? live.getResolution() : Resolution.HD;
	}

	public AudioConfig.DriverType effectiveAudioDriver(Config live) {
		if (audioDriver != null) return audioDriver;
		final AudioConfig a = audioOf(live);
		return a != null && a.getDriver() != null ? a.getDriver() : AudioConfig.DriverType.OpenAL;
	}

	public String effectiveAudioDriverName(Config live) {
		if (hasPendingAudioDriverName) return audioDriverName;
		final AudioConfig a = audioOf(live);
		final String name = a != null ? a.getDriverName() : null;
		return name != null && !name.isBlank() ? name : null;
	}

	public int effectiveSampleRate(Config live) {
		if (sampleRate != null) return sampleRate;
		final AudioConfig a = audioOf(live);
		return a != null ? a.getSampleRate() : 0;
	}

	public int effectiveDeviceBufferSize(Config live) {
		if (deviceBufferSize != null) return deviceBufferSize;
		final AudioConfig a = audioOf(live);
		return a != null ? a.getDeviceBufferSize() : 384;
	}

	public int effectiveDeviceSimultaneousSources(Config live) {
		if (deviceSimultaneousSources != null) return deviceSimultaneousSources;
		final AudioConfig a = audioOf(live);
		return a != null ? a.getDeviceSimultaneousSources() : 256;
	}

	public ControllerBackend effectiveControllerBackend(Config live) {
		if (controllerBackend != null) return controllerBackend;
		return live != null ? live.getControllerBackend() : ControllerBackend.JINPUT;
	}

	public boolean effectiveAnalogScroll(Config live) {
		if (analogScroll != null) return analogScroll;
		return live == null || live.isAnalogScroll();
	}

	public int effectiveAnalogTicksPerScroll(Config live) {
		if (analogTicksPerScroll != null) return analogTicksPerScroll;
		return live != null ? live.getAnalogTicksPerScroll() : 3;
	}

	public int effectiveScrollDurationLow(Config live) {
		if (scrolldurationlow != null) return scrolldurationlow;
		return live != null ? live.getScrollDurationLow() : 300;
	}

	public int effectiveScrollDurationHigh(Config live) {
		if (scrolldurationhigh != null) return scrolldurationhigh;
		return live != null ? live.getScrollDurationHigh() : 50;
	}

	// ---- Pending checks ------------------------------------------------------------------------

	public boolean hasPendingDisplaymode(Config live) {
		return displaymode != null && (live == null || displaymode != live.getDisplaymode());
	}

	public boolean hasPendingResolution(Config live) {
		return resolution != null && (live == null || resolution != live.getResolution());
	}

	public boolean hasPendingAudioDriver(Config live) {
		final AudioConfig a = audioOf(live);
		return audioDriver != null && (a == null || audioDriver != a.getDriver());
	}

	public boolean hasPendingAudioDriverName(Config live) {
		if (!hasPendingAudioDriverName) return false;
		final AudioConfig a = audioOf(live);
		final String liveName = a != null && a.getDriverName() != null && !a.getDriverName().isBlank()
				? a.getDriverName() : null;
		return a == null || !Objects.equals(audioDriverName, liveName);
	}

	public boolean hasPendingSampleRate(Config live) {
		final AudioConfig a = audioOf(live);
		return sampleRate != null && (a == null || sampleRate != a.getSampleRate());
	}

	public boolean hasPendingDeviceBufferSize(Config live) {
		final AudioConfig a = audioOf(live);
		return deviceBufferSize != null && (a == null || deviceBufferSize != a.getDeviceBufferSize());
	}

	public boolean hasPendingDeviceSimultaneousSources(Config live) {
		final AudioConfig a = audioOf(live);
		return deviceSimultaneousSources != null && (a == null || deviceSimultaneousSources != a.getDeviceSimultaneousSources());
	}

	public boolean hasPendingControllerBackend(Config live) {
		return controllerBackend != null && (live == null || controllerBackend != live.getControllerBackend());
	}

	public boolean hasPendingAnalogScroll(Config live) {
		return analogScroll != null && (live == null || analogScroll != live.isAnalogScroll());
	}

	public boolean hasPendingAnalogTicksPerScroll(Config live) {
		return analogTicksPerScroll != null && (live == null || analogTicksPerScroll != live.getAnalogTicksPerScroll());
	}

	public boolean hasPendingScrollDurationLow(Config live) {
		return scrolldurationlow != null && (live == null || scrolldurationlow != live.getScrollDurationLow());
	}

	public boolean hasPendingScrollDurationHigh(Config live) {
		return scrolldurationhigh != null && (live == null || scrolldurationhigh != live.getScrollDurationHigh());
	}

	public boolean hasAnyPending(Config live) {
		return hasPendingDisplaymode(live)
				|| hasPendingResolution(live)
				|| hasPendingAudioDriver(live)
				|| hasPendingAudioDriverName(live)
				|| hasPendingSampleRate(live)
				|| hasPendingDeviceBufferSize(live)
				|| hasPendingDeviceSimultaneousSources(live)
				|| hasPendingControllerBackend(live)
				|| hasPendingAnalogScroll(live)
				|| hasPendingAnalogTicksPerScroll(live)
				|| hasPendingScrollDurationLow(live)
				|| hasPendingScrollDurationHigh(live);
	}

	public List<String> describePendingChanges(Config live) {
		final List<String> list = new ArrayList<>();
		if (hasPendingDisplaymode(live)) {
			list.add(MenuI18n.tf("sys.pending.displayMode", formatDisplayMode(displaymode)));
		}
		if (hasPendingResolution(live)) {
			list.add(MenuI18n.tf("sys.pending.resolution", formatResolution(resolution)));
		}
		if (hasPendingAudioDriver(live)) {
			list.add(MenuI18n.tf("sys.pending.audioDriver", audioDriver.name()));
		}
		if (hasPendingAudioDriverName(live)) {
			list.add(MenuI18n.tf("sys.pending.audioDevice",
					audioDriverName != null ? audioDriverName : MenuI18n.t("sys.device.auto")));
		}
		if (hasPendingSampleRate(live)) {
			list.add(MenuI18n.tf("sys.pending.sampleRate",
					sampleRate == 0 ? MenuI18n.t("sys.sr.auto") : sampleRate + " Hz"));
		}
		if (hasPendingDeviceBufferSize(live)) {
			list.add(MenuI18n.tf("sys.pending.bufferSize", deviceBufferSize));
		}
		if (hasPendingDeviceSimultaneousSources(live)) {
			list.add(MenuI18n.tf("sys.pending.sources", deviceSimultaneousSources));
		}
		if (hasPendingControllerBackend(live)) {
			list.add(MenuI18n.tf("sys.pending.controller", controllerBackend.name()));
		}
		if (hasPendingAnalogScroll(live)) {
			list.add(MenuI18n.tf("sys.pending.analogScroll",
					MenuI18n.t(analogScroll ? "common.on" : "common.off")));
		}
		if (hasPendingAnalogTicksPerScroll(live)) {
			list.add(MenuI18n.tf("sys.pending.analogTicks", analogTicksPerScroll));
		}
		if (hasPendingScrollDurationLow(live)) {
			list.add(MenuI18n.tf("sys.pending.scrollLow", scrolldurationlow));
		}
		if (hasPendingScrollDurationHigh(live)) {
			list.add(MenuI18n.tf("sys.pending.scrollHigh", scrolldurationhigh));
		}
		return list;
	}

	/**
	 * Deep-copies {@code live} via LibGDX JSON round-trip, overlays {@code playerNameOverride}
	 * (if non-null) and every pending restart-required field, validates, and returns the disk-ready
	 * {@link Config} WITHOUT mutating {@code live}.
	 */
	public Config buildConfigForDisk(Config live, String playerNameOverride) {
		Objects.requireNonNull(live, "live");
		final Json json = new Json();
		json.setUsePrototypes(false);
		json.setOutputType(OutputType.json);
		json.setIgnoreUnknownFields(true);
		final Config copy = json.fromJson(Config.class, json.toJson(live));
		if (copy == null) {
			throw new IllegalStateException("failed to clone system config");
		}
		if (playerNameOverride != null && PlayerConfig.isValidPlayerId(playerNameOverride)) {
			copy.setPlayername(playerNameOverride);
		}
		if (displaymode != null) {
			copy.setDisplaymode(displaymode);
		}
		if (resolution != null) {
			copy.setResolution(resolution);
		}
		AudioConfig copyAudio = copy.getAudioConfig();
		if (copyAudio == null) {
			copyAudio = new AudioConfig();
			copy.setAudioConfig(copyAudio);
		}
		if (audioDriver != null) {
			copyAudio.setDriver(audioDriver);
		}
		if (hasPendingAudioDriverName) {
			copyAudio.setDriverName(audioDriverName);
		}
		if (sampleRate != null) {
			copyAudio.setSampleRate(sampleRate);
		}
		if (deviceBufferSize != null) {
			copyAudio.setDeviceBufferSize(deviceBufferSize);
		}
		if (deviceSimultaneousSources != null) {
			copyAudio.setDeviceSimultaneousSources(deviceSimultaneousSources);
		}
		if (controllerBackend != null) {
			copy.setControllerBackend(controllerBackend);
		}
		if (analogScroll != null) {
			copy.setAnalogScroll(analogScroll);
		}
		if (analogTicksPerScroll != null) {
			copy.setAnalogTicksPerScroll(analogTicksPerScroll);
		}
		if (scrolldurationlow != null) {
			copy.setScrollDutationLow(scrolldurationlow);
		}
		if (scrolldurationhigh != null) {
			copy.setScrollDutationHigh(scrolldurationhigh);
		}
		copy.validate();
		return copy;
	}

	private static AudioConfig audioOf(Config live) {
		return live != null ? live.getAudioConfig() : null;
	}

	static String formatResolution(Resolution res) {
		if (res == null) return MenuI18n.t("common.notSet");
		return res.width + "x" + res.height + " (" + res.name() + ")";
	}

	static String formatDisplayMode(Config.DisplayMode mode) {
		if (mode == null) return MenuI18n.t("sys.display.window");
		return switch (mode) {
			case WINDOW -> MenuI18n.t("sys.display.windowFull");
			case FULLSCREEN -> MenuI18n.t("sys.display.fullscreen");
			case BORDERLESS -> MenuI18n.t("sys.display.borderless");
		};
	}
}
