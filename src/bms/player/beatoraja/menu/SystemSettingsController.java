package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import com.portaudio.DeviceInfo;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.AudioConfig.DriverType;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.Config.DisplayMode;
import bms.player.beatoraja.Config.SongPreview;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.audio.PortAudioDriver;
import bms.player.beatoraja.audio.WasapiConfig;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.WindowsRawKeyboard;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.preview.PreviewGuard;

/**
 * Pure-Java, headless-testable controller for the native In-Game System Settings menu
 * ({@code 系统设置}).
 *
 * <p>Strictly writes only {@code config_sys.json} (via {@link MainController#persistSystemConfigWithResult()})
 * and NEVER writes {@code config_player.json}. Restart-required changes are staged into
 * {@link PendingSystemConfig} so the running process's live {@link Config} never desyncs.
 */
public final class SystemSettingsController {

	public enum Tab {
		DISPLAY("sys.tab.display"),
		AUDIO("sys.tab.audio"),
		INPUT("sys.tab.input"),
		PERFORMANCE("sys.tab.performance");

		private final String labelKey;

		Tab(String labelKey) {
			this.labelKey = labelKey;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}
	}

	public enum Timing {
		IMMEDIATE("sys.timing.immediate"),
		NEXT_VOICE("sys.timing.nextVoice"),
		NEXT_SONG("sys.timing.nextSong"),
		NEXT_SCREEN("sys.timing.nextScreen"),
		RESTART_REQUIRED("sys.timing.restart"),
		READ_ONLY("sys.timing.readOnly");

		private final String labelKey;

		Timing(String labelKey) {
			this.labelKey = labelKey;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}
	}

	public enum RowKind {
		TOGGLE,
		CHOICE,
		STEPPER,
		ACTION,
		INFO
	}

	public enum SettingId {
		// Display
		DISPLAY_MODE,
		RESOLUTION,
		VSYNC,
		MAX_FPS,
		// Audio
		SYSTEM_VOLUME,
		KEY_VOLUME,
		BG_VOLUME,
		AUDIO_DRIVER,
		AUDIO_DEVICE,
		AUDIO_SAMPLE_RATE,
		AUDIO_BUFFER_SIZE,
		AUDIO_SIMULTANEOUS_SOURCES,
		// Input & KeyConfig
		OPEN_KEY_CONFIG,
		CONTROLLER_BACKEND,
		ANALOG_SCROLL,
		ANALOG_TICKS_PER_SCROLL,
		SCROLL_DURATION_LOW,
		SCROLL_DURATION_HIGH,
		IME_BRIDGE_ENABLED,
		DIAG_RAW_KEYBOARD,
		DIAG_WASAPI_MODE,
		DIAG_WASAPI_BUFFER,
		DIAG_NOTE_SMOOTHING,
		// Performance & BGA
		PERFORMANCE_HUD_MODE,
		BGA_MODE,
		BGA_EXPAND,
		BGA_FRAMESKIP,
		NOTE_POSITION_SMOOTHING,
		SONG_PREVIEW,
		FOLDER_LAMP,
		MEMORY_DIAGNOSTICS
	}

	public record SettingRow(
			SettingId id,
			Tab tab,
			RowKind kind,
			String label,
			String formattedValue,
			Timing timing,
			boolean enabled,
			boolean pendingRestart,
			String hint) {
	}

	public static final int[] MAX_FPS_PRESETS = { 0, 60, 120, 144, 165, 240, 300, 360, 480, 500, 1000 };
	public static final int[] SAMPLE_RATE_PRESETS = { 0, 44100, 48000, 96000, 192000 };
	public static final int[] BUFFER_SIZE_PRESETS = { 64, 128, 256, 384, 512, 1024, 2048 };
	public static final int[] SIMULTANEOUS_SOURCES_PRESETS = { 64, 128, 256, 512, 1024 };
	public static final float VOLUME_STEP = 0.05f;
	public static final int MAX_FPS_FINE_STEP = 10;
	public static final String AUTO_DEVICE_LABEL = "Default (Auto)";

	public static String autoDeviceLabel() {
		return MenuI18n.t("sys.device.auto");
	}

	private static final String NOTE_SMOOTHING_PROPERTY = "beatoraja.notePositionSmoothing";

	private final MainController main;
	private Tab activeTab = Tab.DISPLAY;
	private String statusMessage = "";
	private boolean statusError;
	private boolean dirty = true;

	// Lazily probed once on demand when PortAudio device list is needed.
	private List<String> cachedPortAudioDevices;
	private boolean portAudioProbeAttempted;
	private String portAudioProbeError;

	public SystemSettingsController(MainController main) {
		this.main = Objects.requireNonNull(main, "main");
	}

	public Tab getActiveTab() {
		return activeTab;
	}

	public void setActiveTab(Tab tab) {
		if (tab != null && tab != activeTab) {
			activeTab = tab;
			clearStatus();
			dirty = true;
		}
	}

	public String getStatusMessage() {
		return statusMessage;
	}

	public boolean isStatusError() {
		return statusError;
	}

	public boolean consumeDirty() {
		final boolean was = dirty;
		dirty = false;
		return was;
	}

	public void markDirty() {
		dirty = true;
	}

	public void onOpened() {
		clearStatus();
		dirty = true;
	}

	public boolean hasPendingRestartSettings() {
		final Config config = main.getConfig();
		return config != null && main.getPendingSystemConfig().hasAnyPending(config);
	}

	public List<String> getPendingRestartSummary() {
		final Config config = main.getConfig();
		if (config == null) {
			return List.of();
		}
		return main.getPendingSystemConfig().describePendingChanges(config);
	}

	public boolean revertPendingRestartSettings() {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) {
			setStatus(MenuI18n.t("sys.status.notReady"), true);
			return false;
		}
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		if (!pending.hasAnyPending(config)) {
			setStatus(MenuI18n.t("sys.status.noPending"), false);
			return false;
		}
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.clearAll();
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.revertFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.t("sys.status.reverted"), false);
		dirty = true;
		return true;
	}

	public boolean canOpenKeyConfiguration() {
		return !(main.getCurrentState() instanceof BMSPlayer);
	}

	public boolean openKeyConfiguration() {
		if (blockedByPreview()) return false;
		if (!canOpenKeyConfiguration()) {
			setStatus(MenuI18n.t("sys.status.keyConfigInPlay"), true);
			dirty = true;
			return false;
		}
		final InGameMenuState menuState = main.getInGameMenuState();
		final InGameMenuController menuController = main.getInGameMenuController();
		if (menuState != null && menuState.isOpen() && menuController != null) {
			menuController.openView(InGameMenuController.View.KEY_CONFIG);
			return true;
		}
		if (menuState != null) {
			menuState.close();
		}
		main.changeState(MainStateType.CONFIG);
		return true;
	}

	// ---- Row Building --------------------------------------------------------------------------

	public List<SettingRow> getActiveRows() {
		return getRows(activeTab);
	}

	public List<SettingRow> getRows(Tab tab) {
		final Tab target = tab != null ? tab : Tab.DISPLAY;
		final Config config = main.getConfig();
		if (config == null) {
			return List.of();
		}
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		return switch (target) {
			case DISPLAY -> buildDisplayRows(config, pending);
			case AUDIO -> buildAudioRows(config, pending);
			case INPUT -> buildInputRows(config, pending);
			case PERFORMANCE -> buildPerformanceRows(config);
		};
	}

	private List<SettingRow> buildDisplayRows(Config config, PendingSystemConfig pending) {
		final List<SettingRow> rows = new ArrayList<>();
		final boolean inPlay = main.isInActivePlay();
		final DisplayMode effMode = pending.effectiveDisplaymode(config);
		final boolean modePending = pending.hasPendingDisplaymode(config);
		final boolean canLiveToggle = !inPlay
				&& config.getDisplaymode() != DisplayMode.BORDERLESS
				&& effMode != DisplayMode.BORDERLESS;
		final Timing modeTiming = (modePending || !canLiveToggle) ? Timing.RESTART_REQUIRED : Timing.IMMEDIATE;
		final String modeHint = inPlay
				? MenuI18n.t("sys.row.displayModeHintPlay")
				: (config.getDisplaymode() == DisplayMode.BORDERLESS || effMode == DisplayMode.BORDERLESS
						? MenuI18n.t("sys.row.displayModeHintBorderless")
						: MenuI18n.t("sys.row.displayModeHintLive"));
		rows.add(new SettingRow(
				SettingId.DISPLAY_MODE, Tab.DISPLAY, RowKind.CHOICE,
				MenuI18n.t("sys.row.displayMode"), PendingSystemConfig.formatDisplayMode(effMode),
				modeTiming, true, modePending, modeHint));

		final Resolution effRes = pending.effectiveResolution(config);
		rows.add(new SettingRow(
				SettingId.RESOLUTION, Tab.DISPLAY, RowKind.CHOICE,
				MenuI18n.t("sys.row.resolution"), PendingSystemConfig.formatResolution(effRes),
				Timing.RESTART_REQUIRED, true, pending.hasPendingResolution(config),
				MenuI18n.t("sys.row.resolutionHint")));

		rows.add(new SettingRow(
				SettingId.VSYNC, Tab.DISPLAY, RowKind.TOGGLE,
				MenuI18n.t("sys.row.vsync"), MenuI18n.t(config.isVsync() ? "common.on" : "common.off"),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.vsyncHint")));

		final int fps = config.getMaxFramePerSecond();
		rows.add(new SettingRow(
				SettingId.MAX_FPS, Tab.DISPLAY, RowKind.STEPPER,
				MenuI18n.t("sys.row.maxFps"), fps <= 0 ? MenuI18n.t("sys.fps.unlimited") : fps + " FPS",
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.maxFpsHint")));
		return rows;
	}

	private List<SettingRow> buildAudioRows(Config config, PendingSystemConfig pending) {
		final List<SettingRow> rows = new ArrayList<>();
		final AudioConfig audio = ensureAudioConfig(config);

		rows.add(new SettingRow(
				SettingId.SYSTEM_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				MenuI18n.t("sys.row.sysVol"), formatPercent(audio.getSystemvolume()),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.sysVolHint")));
		rows.add(new SettingRow(
				SettingId.KEY_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				MenuI18n.t("sys.row.keyVol"), formatPercent(audio.getKeyvolume()),
				Timing.NEXT_VOICE, true, false,
				MenuI18n.t("sys.row.keyVolHint")));
		rows.add(new SettingRow(
				SettingId.BG_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				MenuI18n.t("sys.row.bgVol"), formatPercent(audio.getBgvolume()),
				Timing.NEXT_VOICE, true, false,
				MenuI18n.t("sys.row.bgVolHint")));

		final DriverType effDriver = pending.effectiveAudioDriver(config);
		rows.add(new SettingRow(
				SettingId.AUDIO_DRIVER, Tab.AUDIO, RowKind.CHOICE,
				MenuI18n.t("sys.row.audioDriver"), effDriver.name(),
				Timing.RESTART_REQUIRED, true, pending.hasPendingAudioDriver(config),
				MenuI18n.t("sys.row.audioDriverHint")));

		final boolean portAudioSelected = effDriver == DriverType.PortAudio;
		final boolean livePortAudio = audio.getDriver() == DriverType.PortAudio;
		final String effDevice = pending.effectiveAudioDriverName(config);
		final String deviceText;
		final String deviceHint;
		if (!portAudioSelected) {
			deviceText = MenuI18n.t("sys.row.audioDeviceOnlyPa");
			deviceHint = MenuI18n.t("sys.row.audioDeviceOnlyPaHint");
		} else if (!livePortAudio) {
			deviceText = effDevice != null ? effDevice : autoDeviceLabel();
			deviceHint = MenuI18n.t("sys.row.audioDeviceRestartHint");
		} else {
			deviceText = effDevice != null ? effDevice : autoDeviceLabel();
			deviceHint = portAudioProbeError != null
					? MenuI18n.tf("sys.row.audioDeviceProbeErr", portAudioProbeError)
					: MenuI18n.t("sys.row.audioDeviceHint");
		}
		rows.add(new SettingRow(
				SettingId.AUDIO_DEVICE, Tab.AUDIO, RowKind.CHOICE,
				MenuI18n.t("sys.row.audioDevice"), deviceText,
				Timing.RESTART_REQUIRED, portAudioSelected, pending.hasPendingAudioDriverName(config),
				deviceHint));

		final int effSr = pending.effectiveSampleRate(config);
		rows.add(new SettingRow(
				SettingId.AUDIO_SAMPLE_RATE, Tab.AUDIO, RowKind.CHOICE,
				MenuI18n.t("sys.row.sampleRate"), effSr <= 0 ? MenuI18n.t("sys.sr.auto") : effSr + " Hz",
				Timing.RESTART_REQUIRED, true, pending.hasPendingSampleRate(config),
				MenuI18n.t("sys.row.sampleRateHint")));

		rows.add(new SettingRow(
				SettingId.AUDIO_BUFFER_SIZE, Tab.AUDIO, RowKind.CHOICE,
				MenuI18n.t("sys.row.bufferSize"), String.valueOf(pending.effectiveDeviceBufferSize(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingDeviceBufferSize(config),
				MenuI18n.t("sys.row.bufferSizeHint")));

		rows.add(new SettingRow(
				SettingId.AUDIO_SIMULTANEOUS_SOURCES, Tab.AUDIO, RowKind.CHOICE,
				MenuI18n.t("sys.row.sources"), String.valueOf(pending.effectiveDeviceSimultaneousSources(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingDeviceSimultaneousSources(config),
				MenuI18n.t("sys.row.sourcesHint")));
		return rows;
	}

	private List<SettingRow> buildInputRows(Config config, PendingSystemConfig pending) {
		final List<SettingRow> rows = new ArrayList<>();
		final boolean canKeyCfg = canOpenKeyConfiguration();
		rows.add(new SettingRow(
				SettingId.OPEN_KEY_CONFIG, Tab.INPUT, RowKind.ACTION,
				MenuI18n.t("sys.row.keyConfig"),
				MenuI18n.t(canKeyCfg ? "sys.row.keyConfigOpen" : "sys.row.keyConfigInPlay"),
				Timing.IMMEDIATE, canKeyCfg, false,
				MenuI18n.t(canKeyCfg ? "sys.row.keyConfigHint" : "sys.row.keyConfigInPlayHint")));

		final ControllerBackend effBackend = pending.effectiveControllerBackend(config);
		rows.add(new SettingRow(
				SettingId.CONTROLLER_BACKEND, Tab.INPUT, RowKind.CHOICE,
				MenuI18n.t("sys.row.controller"), effBackend.name(),
				Timing.RESTART_REQUIRED, true, pending.hasPendingControllerBackend(config),
				MenuI18n.t("sys.row.controllerHint")));

		rows.add(new SettingRow(
				SettingId.ANALOG_SCROLL, Tab.INPUT, RowKind.TOGGLE,
				MenuI18n.t("sys.row.analogScroll"),
				MenuI18n.t(pending.effectiveAnalogScroll(config) ? "common.on" : "common.off"),
				Timing.RESTART_REQUIRED, true, pending.hasPendingAnalogScroll(config),
				MenuI18n.t("sys.row.analogScrollHint")));

		rows.add(new SettingRow(
				SettingId.ANALOG_TICKS_PER_SCROLL, Tab.INPUT, RowKind.STEPPER,
				MenuI18n.t("sys.row.analogTicks"), String.valueOf(pending.effectiveAnalogTicksPerScroll(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingAnalogTicksPerScroll(config),
				MenuI18n.t("sys.row.analogTicksHint")));

		rows.add(new SettingRow(
				SettingId.SCROLL_DURATION_LOW, Tab.INPUT, RowKind.STEPPER,
				MenuI18n.t("sys.row.scrollLow"), pending.effectiveScrollDurationLow(config) + " ms",
				Timing.RESTART_REQUIRED, true, pending.hasPendingScrollDurationLow(config),
				MenuI18n.t("sys.row.scrollLowHint")));

		rows.add(new SettingRow(
				SettingId.SCROLL_DURATION_HIGH, Tab.INPUT, RowKind.STEPPER,
				MenuI18n.t("sys.row.scrollHigh"), pending.effectiveScrollDurationHigh(config) + " ms",
				Timing.RESTART_REQUIRED, true, pending.hasPendingScrollDurationHigh(config),
				MenuI18n.t("sys.row.scrollHighHint")));

		rows.add(new SettingRow(
				SettingId.IME_BRIDGE_ENABLED, Tab.INPUT, RowKind.TOGGLE,
				MenuI18n.t("sys.row.ime"), MenuI18n.t(config.isImeBridgeEnabled() ? "common.on" : "common.off"),
				Timing.NEXT_SCREEN, true, false,
				MenuI18n.t("sys.row.imeHint")));

		// Read-only JVM launch diagnostic properties
		rows.add(new SettingRow(
				SettingId.DIAG_RAW_KEYBOARD, Tab.INPUT, RowKind.INFO,
				MenuI18n.t("sys.row.diagRawKeyboard"),
				formatJvmProp(WindowsRawKeyboard.ENABLED_PROPERTY, "false"),
				Timing.READ_ONLY, false, false, MenuI18n.t("sys.row.diagJvmHint")));
		rows.add(new SettingRow(
				SettingId.DIAG_WASAPI_MODE, Tab.INPUT, RowKind.INFO,
				MenuI18n.t("sys.row.diagWasapiMode"),
				formatJvmProp(WasapiConfig.MODE_PROPERTY, MenuI18n.t("common.default")),
				Timing.READ_ONLY, false, false, MenuI18n.t("sys.row.diagJvmHint")));
		rows.add(new SettingRow(
				SettingId.DIAG_WASAPI_BUFFER, Tab.INPUT, RowKind.INFO,
				MenuI18n.t("sys.row.diagWasapiBuf"),
				formatJvmProp(WasapiConfig.BUFFER_FRAMES_PROPERTY, MenuI18n.t("common.default")),
				Timing.READ_ONLY, false, false, MenuI18n.t("sys.row.diagJvmHint")));
		rows.add(new SettingRow(
				SettingId.DIAG_NOTE_SMOOTHING, Tab.INPUT, RowKind.INFO,
				MenuI18n.t("sys.row.diagSmooth"),
				formatJvmProp(NOTE_SMOOTHING_PROPERTY, MenuI18n.t("common.notSet")),
				Timing.READ_ONLY, false, false, MenuI18n.t("sys.row.diagSmoothHint")));
		return rows;
	}

	private List<SettingRow> buildPerformanceRows(Config config) {
		final List<SettingRow> rows = new ArrayList<>();
		final PerformanceHudMode hud = main.getPerformanceHudMode();
		rows.add(new SettingRow(
				SettingId.PERFORMANCE_HUD_MODE, Tab.PERFORMANCE, RowKind.CHOICE,
				MenuI18n.t("sys.row.perfHud"), hud.label(),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.perfHudHint")));

		rows.add(new SettingRow(
				SettingId.BGA_MODE, Tab.PERFORMANCE, RowKind.CHOICE,
				MenuI18n.t("sys.row.bgaMode"), formatBgaMode(config.getBga()),
				Timing.NEXT_SONG, true, false,
				MenuI18n.t("sys.row.bgaModeHint")));

		rows.add(new SettingRow(
				SettingId.BGA_EXPAND, Tab.PERFORMANCE, RowKind.CHOICE,
				MenuI18n.t("sys.row.bgaExpand"), formatBgaExpand(config.getBgaExpand()),
				Timing.NEXT_SCREEN, true, false,
				MenuI18n.t("sys.row.bgaExpandHint")));

		rows.add(new SettingRow(
				SettingId.BGA_FRAMESKIP, Tab.PERFORMANCE, RowKind.STEPPER,
				MenuI18n.t("sys.row.bgaFrameskip"), String.valueOf(config.getFrameskip()),
				Timing.NEXT_SONG, true, false,
				MenuI18n.t("sys.row.bgaFrameskipHint")));

		final String smoothingProp = System.getProperty(NOTE_SMOOTHING_PROPERTY);
		final boolean propOverrides = smoothingProp != null;
		rows.add(new SettingRow(
				SettingId.NOTE_POSITION_SMOOTHING, Tab.PERFORMANCE, RowKind.TOGGLE,
				MenuI18n.t("sys.row.noteSmoothing"),
				propOverrides
						? MenuI18n.tf("sys.row.noteSmoothingLocked",
								MenuI18n.t(config.isNotePositionSmoothingEnabled() ? "common.on" : "common.off"))
						: MenuI18n.t(config.isNotePositionSmoothing() ? "common.on" : "common.off"),
				propOverrides ? Timing.READ_ONLY : Timing.NEXT_SONG,
				!propOverrides, false,
				propOverrides
						? MenuI18n.tf("sys.row.noteSmoothingLockedHint", NOTE_SMOOTHING_PROPERTY, smoothingProp)
						: MenuI18n.t("sys.row.noteSmoothingHint")));

		rows.add(new SettingRow(
				SettingId.SONG_PREVIEW, Tab.PERFORMANCE, RowKind.CHOICE,
				MenuI18n.t("sys.row.songPreview"), formatSongPreview(config.getSongPreview()),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.songPreviewHint")));

		rows.add(new SettingRow(
				SettingId.FOLDER_LAMP, Tab.PERFORMANCE, RowKind.TOGGLE,
				MenuI18n.t("sys.row.folderLamp"), MenuI18n.t(config.isFolderlamp() ? "common.on" : "common.off"),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.folderLampHint")));

		rows.add(new SettingRow(
				SettingId.MEMORY_DIAGNOSTICS, Tab.PERFORMANCE, RowKind.TOGGLE,
				MenuI18n.t("sys.row.memDiag"), MenuI18n.t(config.isMemoryDiagnostics() ? "common.on" : "common.off"),
				Timing.IMMEDIATE, true, false,
				MenuI18n.t("sys.row.memDiagHint")));
		return rows;
	}

	// ---- Generic Row Interaction ---------------------------------------------------------------

	public boolean activate(SettingId id) {
		if (id == null) return false;
		if (blockedByPreview()) return false;
		if (id == SettingId.OPEN_KEY_CONFIG) {
			return openKeyConfiguration();
		}
		return step(id, 1);
	}

	public boolean step(SettingId id, int delta) {
		if (id == null || delta == 0) return false;
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) {
			setStatus(MenuI18n.t("sys.status.notReady"), true);
			return false;
		}
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final int dir = delta > 0 ? 1 : -1;
		return switch (id) {
			case DISPLAY_MODE -> {
				final DisplayMode[] values = DisplayMode.values();
				final DisplayMode cur = pending.effectiveDisplaymode(config);
				yield setDisplayMode(values[Math.floorMod(cur.ordinal() + dir, values.length)]);
			}
			case RESOLUTION -> {
				final Resolution[] values = Resolution.values();
				final Resolution cur = pending.effectiveResolution(config);
				yield setResolution(values[Math.floorMod(cur.ordinal() + dir, values.length)]);
			}
			case VSYNC -> setVsync(!config.isVsync());
			case MAX_FPS -> setMaxFps(stepPreset(MAX_FPS_PRESETS, config.getMaxFramePerSecond(), dir));
			case SYSTEM_VOLUME -> setSystemVolume(round2(ensureAudioConfig(config).getSystemvolume() + dir * VOLUME_STEP));
			case KEY_VOLUME -> setKeyVolume(round2(ensureAudioConfig(config).getKeyvolume() + dir * VOLUME_STEP));
			case BG_VOLUME -> setBgVolume(round2(ensureAudioConfig(config).getBgvolume() + dir * VOLUME_STEP));
			case AUDIO_DRIVER -> {
				final DriverType[] values = DriverType.values();
				final DriverType cur = pending.effectiveAudioDriver(config);
				yield setAudioDriver(values[Math.floorMod(cur.ordinal() + dir, values.length)]);
			}
			case AUDIO_DEVICE -> stepAudioDevice(config, pending, dir);
			case AUDIO_SAMPLE_RATE -> setSampleRate(stepPreset(SAMPLE_RATE_PRESETS, pending.effectiveSampleRate(config), dir));
			case AUDIO_BUFFER_SIZE -> setDeviceBufferSize(stepPreset(BUFFER_SIZE_PRESETS, pending.effectiveDeviceBufferSize(config), dir));
			case AUDIO_SIMULTANEOUS_SOURCES -> setDeviceSimultaneousSources(
					stepPreset(SIMULTANEOUS_SOURCES_PRESETS, pending.effectiveDeviceSimultaneousSources(config), dir));
			case OPEN_KEY_CONFIG -> openKeyConfiguration();
			case CONTROLLER_BACKEND -> {
				final ControllerBackend[] values = ControllerBackend.values();
				final ControllerBackend cur = pending.effectiveControllerBackend(config);
				yield setControllerBackend(values[Math.floorMod(cur.ordinal() + dir, values.length)]);
			}
			case ANALOG_SCROLL -> setAnalogScroll(!pending.effectiveAnalogScroll(config));
			case ANALOG_TICKS_PER_SCROLL -> setAnalogTicksPerScroll(pending.effectiveAnalogTicksPerScroll(config) + delta);
			case SCROLL_DURATION_LOW -> setScrollDurationLow(pending.effectiveScrollDurationLow(config) + dir * 20);
			case SCROLL_DURATION_HIGH -> setScrollDurationHigh(pending.effectiveScrollDurationHigh(config) + dir * 10);
			case IME_BRIDGE_ENABLED -> setImeBridgeEnabled(!config.isImeBridgeEnabled());
			case PERFORMANCE_HUD_MODE -> {
				final PerformanceHudMode cur = main.getPerformanceHudMode();
				yield setPerformanceHudMode(dir > 0 ? cur.next() : cur.previous());
			}
			case BGA_MODE -> setBga(Math.floorMod(config.getBga() + dir, 3));
			case BGA_EXPAND -> setBgaExpand(Math.floorMod(config.getBgaExpand() + dir, 3));
			case BGA_FRAMESKIP -> setFrameskip(config.getFrameskip() + dir);
			case NOTE_POSITION_SMOOTHING -> setNotePositionSmoothing(!config.isNotePositionSmoothing());
			case SONG_PREVIEW -> {
				final SongPreview[] values = SongPreview.values();
				final SongPreview cur = config.getSongPreview() != null ? config.getSongPreview() : SongPreview.LOOP;
				yield setSongPreview(values[Math.floorMod(cur.ordinal() + dir, values.length)]);
			}
			case FOLDER_LAMP -> setFolderlamp(!config.isFolderlamp());
			case MEMORY_DIAGNOSTICS -> setMemoryDiagnostics(!config.isMemoryDiagnostics());
			case DIAG_RAW_KEYBOARD, DIAG_WASAPI_MODE, DIAG_WASAPI_BUFFER, DIAG_NOTE_SMOOTHING -> false;
		};
	}

	/** Fine step for stepper rows (±10 FPS for MAX_FPS, ±10ms for scroll durations). */
	public boolean stepFine(SettingId id, int delta) {
		if (id == null || delta == 0) return false;
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		return switch (id) {
			case MAX_FPS -> setMaxFps(config.getMaxFramePerSecond() + delta * MAX_FPS_FINE_STEP);
			case SCROLL_DURATION_LOW -> setScrollDurationLow(pending.effectiveScrollDurationLow(config) + delta * 10);
			case SCROLL_DURATION_HIGH -> setScrollDurationHigh(pending.effectiveScrollDurationHigh(config) + delta * 5);
			default -> step(id, delta);
		};
	}

	// ---- Direct Mutators (with rollback on disk failure) ---------------------------------------

	public boolean setDisplayMode(DisplayMode targetMode) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null || targetMode == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final boolean inPlay = main.isInActivePlay();
		final boolean liveWindowFullscreenPair = !inPlay
				&& config.getDisplaymode() != DisplayMode.BORDERLESS
				&& targetMode != DisplayMode.BORDERLESS
				&& main.canApplyLiveDisplayModeToggle();

		if (liveWindowFullscreenPair) {
			final PendingSystemConfig.Snapshot beforePending = pending.snapshot();
			pending.clearDisplaymode();
			final String err = main.applyLiveDisplayModeToggle(targetMode);
			if (err != null) {
				pending.restore(beforePending);
				setStatus(err, true);
				dirty = true;
				return false;
			}
			setStatus(MenuI18n.tf("sys.status.displaySwitched", PendingSystemConfig.formatDisplayMode(targetMode)), false);
			dirty = true;
			return true;
		}

		// BORDERLESS, during STATE_PLAY, or headless/non-live backend -> stage safely in PendingSystemConfig
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setDisplaymode(targetMode, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveDisplayFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(pending.hasPendingDisplaymode(config)
				? MenuI18n.tf("sys.status.displayStaged", PendingSystemConfig.formatDisplayMode(targetMode))
				: MenuI18n.tf("sys.status.displayKept", PendingSystemConfig.formatDisplayMode(targetMode)), false);
		dirty = true;
		return true;
	}

	public boolean setResolution(Resolution target) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null || target == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setResolution(target, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveResFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(pending.hasPendingResolution(config)
				? MenuI18n.tf("sys.status.resStaged", PendingSystemConfig.formatResolution(target))
				: MenuI18n.tf("sys.status.resKept", PendingSystemConfig.formatResolution(target)), false);
		dirty = true;
		return true;
	}

	public boolean setVsync(boolean enabled) {
		if (blockedByPreview()) return false;
		final String err = main.applyVsyncLive(enabled);
		if (err != null) {
			setStatus(MenuI18n.tf("sys.status.saveVsyncFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.vsyncSet", MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean setMaxFps(int maxFps) {
		if (blockedByPreview()) return false;
		final int clamped = Math.max(Config.MAX_FPS_MIN, Math.min(Config.MAX_FPS_MAX, maxFps));
		final String err = main.applyMaxFpsLive(clamped);
		if (err != null) {
			setStatus(MenuI18n.tf("sys.status.saveFpsFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.fpsSet", clamped <= 0 ? MenuI18n.t("sys.fps.unlimited") : clamped + " FPS"), false);
		dirty = true;
		return true;
	}

	public boolean setSystemVolume(float volume) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final AudioConfig audio = ensureAudioConfig(config);
		final float prev = audio.getSystemvolume();
		final float clamped = clampVolume(volume);
		audio.setSystemvolume(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			audio.setSystemvolume(prev);
			setStatus(MenuI18n.tf("sys.status.saveSysVolFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.sysVolSet", formatPercent(clamped)), false);
		dirty = true;
		return true;
	}

	public boolean setKeyVolume(float volume) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final AudioConfig audio = ensureAudioConfig(config);
		final float prev = audio.getKeyvolume();
		final float clamped = clampVolume(volume);
		audio.setKeyvolume(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			audio.setKeyvolume(prev);
			setStatus(MenuI18n.tf("sys.status.saveKeyVolFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.keyVolSet", formatPercent(clamped)), false);
		dirty = true;
		return true;
	}

	public boolean setBgVolume(float volume) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final AudioConfig audio = ensureAudioConfig(config);
		final float prev = audio.getBgvolume();
		final float clamped = clampVolume(volume);
		audio.setBgvolume(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			audio.setBgvolume(prev);
			setStatus(MenuI18n.tf("sys.status.saveBgVolFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.bgVolSet", formatPercent(clamped)), false);
		dirty = true;
		return true;
	}

	public boolean setAudioDriver(DriverType driver) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null || driver == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setAudioDriver(driver, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveDriverFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingAudioDriver(config) ? "sys.status.driverStaged" : "sys.status.driverSet",
				driver.name()), false);
		dirty = true;
		return true;
	}

	/**
	 * Returns PortAudio output devices ONLY when the live running driver is already
	 * {@link DriverType#PortAudio} and the game is not in active play ({@link MainController#isInActivePlay()}).
	 * Never calls native {@code PortAudio.initialize()} while OpenAL/AudioDevice is running or during gameplay.
	 */
	public List<String> getAvailablePortAudioDevices() {
		final Config config = main.getConfig();
		final AudioConfig liveAudio = config != null ? config.getAudioConfig() : null;
		final boolean livePortAudio = liveAudio != null && liveAudio.getDriver() == DriverType.PortAudio;
		if (!livePortAudio) {
			return List.of();
		}
		if (portAudioProbeAttempted) {
			return cachedPortAudioDevices != null ? cachedPortAudioDevices : List.of();
		}
		if (main.isInActivePlay()) {
			return List.of();
		}
		portAudioProbeAttempted = true;
		try {
			final DeviceInfo[] devices = PortAudioDriver.getDevices();
			final List<String> names = new ArrayList<>();
			if (devices != null) {
				for (DeviceInfo info : devices) {
					if (info != null && info.maxOutputChannels > 0) {
						names.add(PortAudioDriver.getDeviceDisplayName(info));
					}
				}
			}
			cachedPortAudioDevices = Collections.unmodifiableList(names);
			portAudioProbeError = null;
		} catch (Throwable t) {
			cachedPortAudioDevices = List.of();
			portAudioProbeError = PortAudioDriver.getUnavailableMessage(t);
		}
		return cachedPortAudioDevices;
	}

	private boolean stepAudioDevice(Config config, PendingSystemConfig pending, int dir) {
		if (pending.effectiveAudioDriver(config) != DriverType.PortAudio) {
			return false;
		}
		final AudioConfig liveAudio = ensureAudioConfig(config);
		final boolean livePortAudio = liveAudio.getDriver() == DriverType.PortAudio;
		final List<String> choices = new ArrayList<>();
		choices.add(null); // Auto / default device
		if (livePortAudio) {
			choices.addAll(getAvailablePortAudioDevices());
		}
		final String liveConfigured = liveAudio.getDriverName();
		if (liveConfigured != null && !liveConfigured.isBlank() && !choices.contains(liveConfigured)) {
			choices.add(liveConfigured);
		}
		final String cur = pending.effectiveAudioDriverName(config);
		if (cur != null && !choices.contains(cur)) {
			choices.add(cur);
		}
		if (choices.size() <= 1) {
			if (!livePortAudio) {
				setStatus(MenuI18n.t("sys.status.portAudioRestart"), false);
			} else if (main.isInActivePlay() && !portAudioProbeAttempted) {
				setStatus(MenuI18n.t("sys.status.portAudioInPlay"), false);
			} else {
				setStatus(portAudioProbeError != null
						? MenuI18n.tf("sys.status.portAudioError", portAudioProbeError)
						: MenuI18n.t("sys.status.portAudioNone"), true);
			}
			dirty = true;
			return false;
		}
		final int idx = Math.max(0, choices.indexOf(cur));
		final String next = choices.get(Math.floorMod(idx + dir, choices.size()));
		return setAudioDriverName(next);
	}

	public boolean setAudioDriverName(String driverName) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setAudioDriverName(driverName, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveDeviceFailed", err), true);
			dirty = true;
			return false;
		}
		final String label = (driverName != null && !driverName.isBlank()) ? driverName : autoDeviceLabel();
		setStatus(MenuI18n.tf(
				pending.hasPendingAudioDriverName(config) ? "sys.status.deviceStaged" : "sys.status.deviceSet",
				label), false);
		dirty = true;
		return true;
	}

	public boolean setSampleRate(int sampleRate) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setSampleRate(sampleRate, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveSrFailed", err), true);
			dirty = true;
			return false;
		}
		final int eff = pending.effectiveSampleRate(config);
		setStatus(MenuI18n.tf(
				pending.hasPendingSampleRate(config) ? "sys.status.srStaged" : "sys.status.srSet",
				eff <= 0 ? MenuI18n.t("sys.sr.auto") : eff + " Hz"), false);
		dirty = true;
		return true;
	}

	public boolean setDeviceBufferSize(int bufferSize) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setDeviceBufferSize(bufferSize, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveBufFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingDeviceBufferSize(config) ? "sys.status.bufStaged" : "sys.status.bufSet",
				pending.effectiveDeviceBufferSize(config)), false);
		dirty = true;
		return true;
	}

	public boolean setDeviceSimultaneousSources(int sources) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setDeviceSimultaneousSources(sources, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveSrcFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingDeviceSimultaneousSources(config) ? "sys.status.srcStaged" : "sys.status.srcSet",
				pending.effectiveDeviceSimultaneousSources(config)), false);
		dirty = true;
		return true;
	}

	public boolean setControllerBackend(ControllerBackend backend) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null || backend == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setControllerBackend(backend, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveCtrlFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingControllerBackend(config) ? "sys.status.ctrlStaged" : "sys.status.ctrlSet",
				backend.name()), false);
		dirty = true;
		return true;
	}

	public boolean setAnalogScroll(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setAnalogScroll(enabled, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveAnalogFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingAnalogScroll(config) ? "sys.status.analogStaged" : "sys.status.analogSet",
				MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean setAnalogTicksPerScroll(int ticks) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setAnalogTicksPerScroll(ticks, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveTicksFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingAnalogTicksPerScroll(config) ? "sys.status.ticksStaged" : "sys.status.ticksSet",
				pending.effectiveAnalogTicksPerScroll(config)), false);
		dirty = true;
		return true;
	}

	public boolean setScrollDurationLow(int durationMs) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setScrollDurationLow(durationMs, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveScrollLowFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingScrollDurationLow(config) ? "sys.status.scrollLowStaged" : "sys.status.scrollLowSet",
				pending.effectiveScrollDurationLow(config)), false);
		dirty = true;
		return true;
	}

	public boolean setScrollDurationHigh(int durationMs) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setScrollDurationHigh(durationMs, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus(MenuI18n.tf("sys.status.saveScrollHighFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf(
				pending.hasPendingScrollDurationHigh(config) ? "sys.status.scrollHighStaged" : "sys.status.scrollHighSet",
				pending.effectiveScrollDurationHigh(config)), false);
		dirty = true;
		return true;
	}

	public boolean setImeBridgeEnabled(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final boolean prev = config.isImeBridgeEnabled();
		config.setImeBridgeEnabled(enabled);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setImeBridgeEnabled(prev);
			setStatus(MenuI18n.tf("sys.status.saveImeFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.imeSet", MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean setPerformanceHudMode(PerformanceHudMode mode) {
		if (blockedByPreview()) return false;
		if (mode == null) return false;
		main.setPerformanceHudMode(mode);
		setStatus(MenuI18n.tf("sys.status.hudSet", mode.label()), false);
		dirty = true;
		return true;
	}

	public boolean setBga(int bga) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final int prev = config.getBga();
		final int clamped = Math.max(Config.BGA_ON, Math.min(Config.BGA_OFF, bga));
		config.setBga(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setBga(prev);
			setStatus(MenuI18n.tf("sys.status.saveBgaFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.bgaSet", formatBgaMode(clamped)), false);
		dirty = true;
		return true;
	}

	public boolean setBgaExpand(int expand) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final int prev = config.getBgaExpand();
		final int clamped = Math.max(Config.BGAEXPAND_FULL, Math.min(Config.BGAEXPAND_OFF, expand));
		config.setBgaExpand(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setBgaExpand(prev);
			setStatus(MenuI18n.tf("sys.status.saveBgaExpFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.bgaExpSet", formatBgaExpand(clamped)), false);
		dirty = true;
		return true;
	}

	public boolean setFrameskip(int frameskip) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final int prev = config.getFrameskip();
		final int clamped = Math.max(0, Math.min(10, frameskip));
		config.setFrameskip(clamped);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setFrameskip(prev);
			setStatus(MenuI18n.tf("sys.status.saveFrameskipFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.frameskipSet", clamped), false);
		dirty = true;
		return true;
	}

	public boolean setNotePositionSmoothing(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		if (System.getProperty(NOTE_SMOOTHING_PROPERTY) != null) {
			setStatus(MenuI18n.tf("sys.status.smoothLocked", NOTE_SMOOTHING_PROPERTY), true);
			dirty = true;
			return false;
		}
		final boolean prev = config.isNotePositionSmoothing();
		config.setNotePositionSmoothing(enabled);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setNotePositionSmoothing(prev);
			setStatus(MenuI18n.tf("sys.status.saveSmoothFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.smoothSet", MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean setSongPreview(SongPreview preview) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null || preview == null) return false;
		final SongPreview prev = config.getSongPreview();
		config.setSongPreview(preview);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setSongPreview(prev);
			setStatus(MenuI18n.tf("sys.status.savePreviewFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.previewSet", formatSongPreview(preview)), false);
		dirty = true;
		return true;
	}

	public boolean setFolderlamp(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final boolean prev = config.isFolderlamp();
		config.setFolderlamp(enabled);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setFolderlamp(prev);
			setStatus(MenuI18n.tf("sys.status.saveLampFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.lampSet", MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean setMemoryDiagnostics(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		final boolean prev = config.isMemoryDiagnostics();
		config.setMemoryDiagnostics(enabled);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setMemoryDiagnostics(prev);
			setStatus(MenuI18n.tf("sys.status.saveMemDiagFailed", err), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("sys.status.memDiagSet", MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	// ---- Helpers -------------------------------------------------------------------------------

	private boolean blockedByPreview() {
		if (PreviewGuard.blocks("system settings")) {
			setStatus(MenuI18n.t("sys.status.previewBlocked"), true);
			dirty = true;
			return true;
		}
		return false;
	}

	private static AudioConfig ensureAudioConfig(Config config) {
		AudioConfig audio = config.getAudioConfig();
		if (audio == null) {
			audio = new AudioConfig();
			config.setAudioConfig(audio);
		}
		return audio;
	}

	private static float clampVolume(float value) {
		return Float.isFinite(value) ? Math.max(0f, Math.min(1f, value)) : 0.5f;
	}

	private static float round2(float value) {
		return Math.round(value * 100f) / 100f;
	}

	private static String formatPercent(float value) {
		return Math.round(clampVolume(value) * 100f) + "%";
	}

	private static String formatBgaMode(int bga) {
		return switch (bga) {
			case Config.BGA_ON -> MenuI18n.t("sys.bga.on");
			case Config.BGA_AUTO -> MenuI18n.t("sys.bga.auto");
			case Config.BGA_OFF -> MenuI18n.t("sys.bga.off");
			default -> String.valueOf(bga);
		};
	}

	private static String formatBgaExpand(int expand) {
		return switch (expand) {
			case Config.BGAEXPAND_FULL -> MenuI18n.t("sys.bgaExpand.full");
			case Config.BGAEXPAND_KEEP_ASPECT_RATIO -> MenuI18n.t("sys.bgaExpand.keep");
			case Config.BGAEXPAND_OFF -> MenuI18n.t("sys.bgaExpand.off");
			default -> String.valueOf(expand);
		};
	}

	private static String formatSongPreview(SongPreview preview) {
		if (preview == null) return MenuI18n.t("sys.preview.loop");
		return switch (preview) {
			case NONE -> MenuI18n.t("sys.preview.none");
			case ONCE -> MenuI18n.t("sys.preview.once");
			case LOOP -> MenuI18n.t("sys.preview.loop");
		};
	}

	private static String formatJvmProp(String key, String fallback) {
		final String raw = System.getProperty(key);
		return (raw != null && !raw.isBlank()) ? raw : fallback;
	}

	static int stepPreset(int[] presets, int current, int dir) {
		for (int i = 0; i < presets.length; i++) {
			if (presets[i] == current) {
				return presets[Math.floorMod(i + dir, presets.length)];
			}
		}
		if (dir > 0) {
			for (int preset : presets) {
				if (preset > current) return preset;
			}
			return presets[0];
		}
		for (int i = presets.length - 1; i >= 0; i--) {
			if (presets[i] < current) return presets[i];
		}
		return presets[presets.length - 1];
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}

	private void clearStatus() {
		this.statusMessage = "";
		this.statusError = false;
	}
}
