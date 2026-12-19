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
		DISPLAY("显示"),
		AUDIO("音频"),
		INPUT("输入与按键"),
		PERFORMANCE("性能与 BGA");

		private final String label;

		Tab(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum Timing {
		IMMEDIATE("即时生效"),
		NEXT_VOICE("后续发声生效"),
		NEXT_SONG("下首生效"),
		NEXT_SCREEN("下个界面生效"),
		RESTART_REQUIRED("需重启生效"),
		READ_ONLY("只读 · 启动参数");

		private final String label;

		Timing(String label) {
			this.label = label;
		}

		public String label() {
			return label;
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
	public static final String AUTO_DEVICE_LABEL = "默认设备 (Auto)";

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
			setStatus("系统配置未就绪", true);
			return false;
		}
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		if (!pending.hasAnyPending(config)) {
			setStatus("当前没有待重启生效的系统改动", false);
			return false;
		}
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.clearAll();
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus("撤销待重启改动失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("已撤销所有待重启的系统设置改动", false);
		dirty = true;
		return true;
	}

	public boolean canOpenKeyConfiguration() {
		return !(main.getCurrentState() instanceof BMSPlayer);
	}

	public boolean openKeyConfiguration() {
		if (blockedByPreview()) return false;
		if (!canOpenKeyConfiguration()) {
			setStatus("游玩中不可进入按键配置，请先退回选曲界面", true);
			dirty = true;
			return false;
		}
		main.getInGameMenuState().close();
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
				? "游玩中修改显示模式将暂存并在重启后生效"
				: (config.getDisplaymode() == DisplayMode.BORDERLESS || effMode == DisplayMode.BORDERLESS
						? "无边框模式需重启生效；窗口/全屏间支持即时切换"
						: "窗口与全屏可即时切换，无边框需重启生效");
		rows.add(new SettingRow(
				SettingId.DISPLAY_MODE, Tab.DISPLAY, RowKind.CHOICE,
				"显示模式", PendingSystemConfig.formatDisplayMode(effMode),
				modeTiming, true, modePending, modeHint));

		final Resolution effRes = pending.effectiveResolution(config);
		rows.add(new SettingRow(
				SettingId.RESOLUTION, Tab.DISPLAY, RowKind.CHOICE,
				"分辨率", effRes.name() + " (" + effRes.width + "x" + effRes.height + ")",
				Timing.RESTART_REQUIRED, true, pending.hasPendingResolution(config),
				"修改后仅写入下次启动配置，不扰动当前画面与鼠标映射"));

		rows.add(new SettingRow(
				SettingId.VSYNC, Tab.DISPLAY, RowKind.TOGGLE,
				"垂直同步 (VSync)", config.isVsync() ? "开" : "关",
				Timing.IMMEDIATE, true, false,
				"即时生效，自动同步前台帧率上限"));

		final int fps = config.getMaxFramePerSecond();
		rows.add(new SettingRow(
				SettingId.MAX_FPS, Tab.DISPLAY, RowKind.STEPPER,
				"最大帧率 (Max FPS)", fps <= 0 ? "无上限 (0)" : fps + " FPS",
				Timing.IMMEDIATE, true, false,
				"←/→ 切换预设档位，微调 ±10 FPS（0 = 无上限）"));
		return rows;
	}

	private List<SettingRow> buildAudioRows(Config config, PendingSystemConfig pending) {
		final List<SettingRow> rows = new ArrayList<>();
		final AudioConfig audio = ensureAudioConfig(config);

		rows.add(new SettingRow(
				SettingId.SYSTEM_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				"系统音效音量", formatPercent(audio.getSystemvolume()),
				Timing.IMMEDIATE, true, false,
				"选曲预览音乐与系统提示音量（非主音量）"));
		rows.add(new SettingRow(
				SettingId.KEY_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				"按键音量", formatPercent(audio.getKeyvolume()),
				Timing.NEXT_VOICE, true, false,
				"游玩按键音音量，后续新触发的按键音立即生效"));
		rows.add(new SettingRow(
				SettingId.BG_VOLUME, Tab.AUDIO, RowKind.STEPPER,
				"背景音量", formatPercent(audio.getBgvolume()),
				Timing.NEXT_VOICE, true, false,
				"谱面 BGM 轨道音量，后续新触发的背景音立即生效"));

		final DriverType effDriver = pending.effectiveAudioDriver(config);
		rows.add(new SettingRow(
				SettingId.AUDIO_DRIVER, Tab.AUDIO, RowKind.CHOICE,
				"音频驱动", effDriver.name(),
				Timing.RESTART_REQUIRED, true, pending.hasPendingAudioDriver(config),
				"OpenAL / PortAudio / AudioDevice（需重启生效）"));

		final boolean portAudioSelected = effDriver == DriverType.PortAudio;
		final boolean livePortAudio = audio.getDriver() == DriverType.PortAudio;
		final String effDevice = pending.effectiveAudioDriverName(config);
		final String deviceText;
		final String deviceHint;
		if (!portAudioSelected) {
			deviceText = "仅 PortAudio 可选";
			deviceHint = "将音频驱动切换为 PortAudio 后可选择输出设备";
		} else if (!livePortAudio) {
			deviceText = effDevice != null ? effDevice : AUTO_DEVICE_LABEL;
			deviceHint = "重启切至 PortAudio 后可选具体设备（当前可重置为默认设备）";
		} else {
			deviceText = effDevice != null ? effDevice : AUTO_DEVICE_LABEL;
			deviceHint = portAudioProbeError != null
					? "设备探测不可用：" + portAudioProbeError
					: "选择 PortAudio 输出设备（需重启生效）";
		}
		rows.add(new SettingRow(
				SettingId.AUDIO_DEVICE, Tab.AUDIO, RowKind.CHOICE,
				"音频输出设备", deviceText,
				Timing.RESTART_REQUIRED, portAudioSelected, pending.hasPendingAudioDriverName(config),
				deviceHint));

		final int effSr = pending.effectiveSampleRate(config);
		rows.add(new SettingRow(
				SettingId.AUDIO_SAMPLE_RATE, Tab.AUDIO, RowKind.CHOICE,
				"采样率", effSr <= 0 ? "自动 (Auto)" : effSr + " Hz",
				Timing.RESTART_REQUIRED, true, pending.hasPendingSampleRate(config),
				"0 = 自动跟随设备采样率（需重启生效）"));

		rows.add(new SettingRow(
				SettingId.AUDIO_BUFFER_SIZE, Tab.AUDIO, RowKind.CHOICE,
				"音频缓冲大小", String.valueOf(pending.effectiveDeviceBufferSize(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingDeviceBufferSize(config),
				"越小延迟越低，过小可能爆音（需重启生效）"));

		rows.add(new SettingRow(
				SettingId.AUDIO_SIMULTANEOUS_SOURCES, Tab.AUDIO, RowKind.CHOICE,
				"同时发声数", String.valueOf(pending.effectiveDeviceSimultaneousSources(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingDeviceSimultaneousSources(config),
				"最大同时混音通道数（需重启生效）"));
		return rows;
	}

	private List<SettingRow> buildInputRows(Config config, PendingSystemConfig pending) {
		final List<SettingRow> rows = new ArrayList<>();
		final boolean canKeyCfg = canOpenKeyConfiguration();
		rows.add(new SettingRow(
				SettingId.OPEN_KEY_CONFIG, Tab.INPUT, RowKind.ACTION,
				"按键配置 (KeyConfig)", canKeyCfg ? "进入配置 >" : "游玩中不可用",
				Timing.IMMEDIATE, canKeyCfg, false,
				canKeyCfg ? "打开原生按键与控制器映射界面" : "请先退回选曲界面再修改按键映射"));

		final ControllerBackend effBackend = pending.effectiveControllerBackend(config);
		rows.add(new SettingRow(
				SettingId.CONTROLLER_BACKEND, Tab.INPUT, RowKind.CHOICE,
				"控制器后端", effBackend.name(),
				Timing.RESTART_REQUIRED, true, pending.hasPendingControllerBackend(config),
				"JINPUT / SDL / SDL_RAW / SDL_RAW_ASYNC / SDL_ASYNC（需重启生效）"));

		rows.add(new SettingRow(
				SettingId.ANALOG_SCROLL, Tab.INPUT, RowKind.TOGGLE,
				"模拟转盘滚动", pending.effectiveAnalogScroll(config) ? "开" : "关",
				Timing.RESTART_REQUIRED, true, pending.hasPendingAnalogScroll(config),
				"选曲与挡板使用模拟转盘连续滚动（需重启生效）"));

		rows.add(new SettingRow(
				SettingId.ANALOG_TICKS_PER_SCROLL, Tab.INPUT, RowKind.STEPPER,
				"模拟滚动步进", String.valueOf(pending.effectiveAnalogTicksPerScroll(config)),
				Timing.RESTART_REQUIRED, true, pending.hasPendingAnalogTicksPerScroll(config),
				"每格滚动所需的模拟刻度数（1..1000，需重启生效）"));

		rows.add(new SettingRow(
				SettingId.SCROLL_DURATION_LOW, Tab.INPUT, RowKind.STEPPER,
				"选曲首段滚动间隔", pending.effectiveScrollDurationLow(config) + " ms",
				Timing.RESTART_REQUIRED, true, pending.hasPendingScrollDurationLow(config),
				"按住方向键开始连发前的延迟（2..1000 ms，需重启生效）"));

		rows.add(new SettingRow(
				SettingId.SCROLL_DURATION_HIGH, Tab.INPUT, RowKind.STEPPER,
				"选曲连续滚动间隔", pending.effectiveScrollDurationHigh(config) + " ms",
				Timing.RESTART_REQUIRED, true, pending.hasPendingScrollDurationHigh(config),
				"连发期间每格滚动的间隔（1..1000 ms，需重启生效）"));

		rows.add(new SettingRow(
				SettingId.IME_BRIDGE_ENABLED, Tab.INPUT, RowKind.TOGGLE,
				"系统输入法桥接 (IME)", config.isImeBridgeEnabled() ? "开" : "关",
				Timing.NEXT_SCREEN, true, false,
				"文本输入框激活时自动桥接系统输入法"));

		// Read-only JVM launch diagnostic properties
		rows.add(new SettingRow(
				SettingId.DIAG_RAW_KEYBOARD, Tab.INPUT, RowKind.INFO,
				"Raw Keyboard (" + WindowsRawKeyboard.ENABLED_PROPERTY + ")",
				formatJvmProp(WindowsRawKeyboard.ENABLED_PROPERTY, "false"),
				Timing.READ_ONLY, false, false, "通过启动参数 -D 控制"));
		rows.add(new SettingRow(
				SettingId.DIAG_WASAPI_MODE, Tab.INPUT, RowKind.INFO,
				"WASAPI 模式 (" + WasapiConfig.MODE_PROPERTY + ")",
				formatJvmProp(WasapiConfig.MODE_PROPERTY, "默认"),
				Timing.READ_ONLY, false, false, "通过启动参数 -D 控制"));
		rows.add(new SettingRow(
				SettingId.DIAG_WASAPI_BUFFER, Tab.INPUT, RowKind.INFO,
				"WASAPI 缓冲 (" + WasapiConfig.BUFFER_FRAMES_PROPERTY + ")",
				formatJvmProp(WasapiConfig.BUFFER_FRAMES_PROPERTY, "默认"),
				Timing.READ_ONLY, false, false, "通过启动参数 -D 控制"));
		rows.add(new SettingRow(
				SettingId.DIAG_NOTE_SMOOTHING, Tab.INPUT, RowKind.INFO,
				"平滑覆盖参数 (" + NOTE_SMOOTHING_PROPERTY + ")",
				formatJvmProp(NOTE_SMOOTHING_PROPERTY, "未设置"),
				Timing.READ_ONLY, false, false, "非空时会覆盖下方音符位置平滑开关"));
		return rows;
	}

	private List<SettingRow> buildPerformanceRows(Config config) {
		final List<SettingRow> rows = new ArrayList<>();
		final PerformanceHudMode hud = main.getPerformanceHudMode();
		rows.add(new SettingRow(
				SettingId.PERFORMANCE_HUD_MODE, Tab.PERFORMANCE, RowKind.CHOICE,
				"性能监控显示", hud.label(),
				Timing.IMMEDIATE, true, false,
				"零分配左上角监控（与 F1 快捷键联动）"));

		rows.add(new SettingRow(
				SettingId.BGA_MODE, Tab.PERFORMANCE, RowKind.CHOICE,
				"BGA 显示", formatBgaMode(config.getBga()),
				Timing.NEXT_SONG, true, false,
				"ON / AUTO / OFF（下次载入谱面生效）"));

		rows.add(new SettingRow(
				SettingId.BGA_EXPAND, Tab.PERFORMANCE, RowKind.CHOICE,
				"BGA 缩放模式", formatBgaExpand(config.getBgaExpand()),
				Timing.NEXT_SCREEN, true, false,
				"全屏拉伸 / 保持比例 / 原始尺寸（下次载入皮肤生效）"));

		rows.add(new SettingRow(
				SettingId.BGA_FRAMESKIP, Tab.PERFORMANCE, RowKind.STEPPER,
				"BGA 视频跳帧", String.valueOf(config.getFrameskip()),
				Timing.NEXT_SONG, true, false,
				"0..10，仅影响视频解码帧步进（下次载入谱面生效）"));

		final String smoothingProp = System.getProperty(NOTE_SMOOTHING_PROPERTY);
		final boolean propOverrides = smoothingProp != null;
		rows.add(new SettingRow(
				SettingId.NOTE_POSITION_SMOOTHING, Tab.PERFORMANCE, RowKind.TOGGLE,
				"音符位置平滑",
				propOverrides
						? (config.isNotePositionSmoothingEnabled() ? "开" : "关") + "（启动参数锁定）"
						: (config.isNotePositionSmoothing() ? "开" : "关"),
				propOverrides ? Timing.READ_ONLY : Timing.NEXT_SONG,
				!propOverrides, false,
				propOverrides
						? "当前已被 -D" + NOTE_SMOOTHING_PROPERTY + "=" + smoothingProp + " 覆盖"
						: "平滑帧间音符滚动抖动（下首谱面生效）"));

		rows.add(new SettingRow(
				SettingId.SONG_PREVIEW, Tab.PERFORMANCE, RowKind.CHOICE,
				"选曲预览音乐", formatSongPreview(config.getSongPreview()),
				Timing.IMMEDIATE, true, false,
				"关闭 / 播放一次 / 循环播放"));

		rows.add(new SettingRow(
				SettingId.FOLDER_LAMP, Tab.PERFORMANCE, RowKind.TOGGLE,
				"文件夹灯柱显示", config.isFolderlamp() ? "开" : "关",
				Timing.IMMEDIATE, true, false,
				"选曲界面文件夹过关分布统计"));

		rows.add(new SettingRow(
				SettingId.MEMORY_DIAGNOSTICS, Tab.PERFORMANCE, RowKind.TOGGLE,
				"内存诊断日志", config.isMemoryDiagnostics() ? "开" : "关",
				Timing.IMMEDIATE, true, false,
				"在界面切换时记录低频资源占用摘要"));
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
			setStatus("系统配置未就绪", true);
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
			setStatus("显示模式已切换为 " + PendingSystemConfig.formatDisplayMode(targetMode), false);
			dirty = true;
			return true;
		}

		// BORDERLESS, during STATE_PLAY, or headless/non-live backend -> stage safely in PendingSystemConfig
		final PendingSystemConfig.Snapshot before = pending.snapshot();
		pending.setDisplaymode(targetMode, config);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			pending.restore(before);
			setStatus("保存显示模式失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus(pending.hasPendingDisplaymode(config)
				? "显示模式已设为 " + PendingSystemConfig.formatDisplayMode(targetMode) + "（重启后生效）"
				: "显示模式保持为 " + PendingSystemConfig.formatDisplayMode(targetMode), false);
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
			setStatus("保存分辨率失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus(pending.hasPendingResolution(config)
				? "分辨率已设为 " + target.name() + " (" + target.width + "x" + target.height + ")（重启后生效）"
				: "分辨率保持为 " + target.name() + " (" + target.width + "x" + target.height + ")", false);
		dirty = true;
		return true;
	}

	public boolean setVsync(boolean enabled) {
		if (blockedByPreview()) return false;
		final String err = main.applyVsyncLive(enabled);
		if (err != null) {
			setStatus("保存垂直同步设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("垂直同步 (VSync) = " + (enabled ? "开" : "关"), false);
		dirty = true;
		return true;
	}

	public boolean setMaxFps(int maxFps) {
		if (blockedByPreview()) return false;
		final int clamped = Math.max(Config.MAX_FPS_MIN, Math.min(Config.MAX_FPS_MAX, maxFps));
		final String err = main.applyMaxFpsLive(clamped);
		if (err != null) {
			setStatus("保存最大帧率失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("最大帧率 = " + (clamped <= 0 ? "无上限 (0)" : clamped + " FPS"), false);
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
			setStatus("保存系统音效音量失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("系统音效音量 = " + formatPercent(clamped), false);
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
			setStatus("保存按键音量失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("按键音量 = " + formatPercent(clamped) + "（后续发声生效）", false);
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
			setStatus("保存背景音量失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("背景音量 = " + formatPercent(clamped) + "（后续发声生效）", false);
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
			setStatus("保存音频驱动失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("音频驱动已设为 " + driver.name()
				+ (pending.hasPendingAudioDriver(config) ? "（重启后生效）" : ""), false);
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
				setStatus("重启切至 PortAudio 后可选具体设备", false);
			} else if (main.isInActivePlay() && !portAudioProbeAttempted) {
				setStatus("游玩中不探测音频设备列表，请返回选曲界面选择", false);
			} else {
				setStatus(portAudioProbeError != null
						? "PortAudio 设备不可用：" + portAudioProbeError
						: "未检测到额外的 PortAudio 输出设备", true);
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
			setStatus("保存音频输出设备失败：" + err, true);
			dirty = true;
			return false;
		}
		final String label = (driverName != null && !driverName.isBlank()) ? driverName : AUTO_DEVICE_LABEL;
		setStatus("音频输出设备已设为 " + label
				+ (pending.hasPendingAudioDriverName(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存采样率失败：" + err, true);
			dirty = true;
			return false;
		}
		final int eff = pending.effectiveSampleRate(config);
		setStatus("采样率已设为 " + (eff <= 0 ? "自动 (Auto)" : eff + " Hz")
				+ (pending.hasPendingSampleRate(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存音频缓冲大小失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("音频缓冲大小已设为 " + pending.effectiveDeviceBufferSize(config)
				+ (pending.hasPendingDeviceBufferSize(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存同时发声数失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("同时发声数已设为 " + pending.effectiveDeviceSimultaneousSources(config)
				+ (pending.hasPendingDeviceSimultaneousSources(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存控制器后端失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("控制器后端已设为 " + backend.name()
				+ (pending.hasPendingControllerBackend(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存模拟转盘滚动失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("模拟转盘滚动 = " + (enabled ? "开" : "关")
				+ (pending.hasPendingAnalogScroll(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存模拟滚动步进失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("模拟滚动步进 = " + pending.effectiveAnalogTicksPerScroll(config)
				+ (pending.hasPendingAnalogTicksPerScroll(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存选曲首段滚动间隔失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("选曲首段滚动间隔 = " + pending.effectiveScrollDurationLow(config) + " ms"
				+ (pending.hasPendingScrollDurationLow(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存选曲连续滚动间隔失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("选曲连续滚动间隔 = " + pending.effectiveScrollDurationHigh(config) + " ms"
				+ (pending.hasPendingScrollDurationHigh(config) ? "（重启后生效）" : ""), false);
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
			setStatus("保存输入法桥接设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("系统输入法桥接 (IME) = " + (enabled ? "开" : "关") + "（下个界面生效）", false);
		dirty = true;
		return true;
	}

	public boolean setPerformanceHudMode(PerformanceHudMode mode) {
		if (blockedByPreview()) return false;
		if (mode == null) return false;
		main.setPerformanceHudMode(mode);
		setStatus("性能监控显示 = " + mode.label(), false);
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
			setStatus("保存 BGA 设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("BGA 显示 = " + formatBgaMode(clamped) + "（下首生效）", false);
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
			setStatus("保存 BGA 缩放模式失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("BGA 缩放模式 = " + formatBgaExpand(clamped) + "（下个界面生效）", false);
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
			setStatus("保存 BGA 跳帧设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("BGA 视频跳帧 = " + clamped + "（下首生效）", false);
		dirty = true;
		return true;
	}

	public boolean setNotePositionSmoothing(boolean enabled) {
		if (blockedByPreview()) return false;
		final Config config = main.getConfig();
		if (config == null) return false;
		if (System.getProperty(NOTE_SMOOTHING_PROPERTY) != null) {
			setStatus("音符位置平滑已由启动参数 -D" + NOTE_SMOOTHING_PROPERTY + " 锁定", true);
			dirty = true;
			return false;
		}
		final boolean prev = config.isNotePositionSmoothing();
		config.setNotePositionSmoothing(enabled);
		final String err = main.persistSystemConfigWithResult();
		if (err != null) {
			config.setNotePositionSmoothing(prev);
			setStatus("保存音符位置平滑失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("音符位置平滑 = " + (enabled ? "开" : "关") + "（下首生效）", false);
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
			setStatus("保存选曲预览设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("选曲预览音乐 = " + formatSongPreview(preview), false);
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
			setStatus("保存文件夹灯柱设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("文件夹灯柱显示 = " + (enabled ? "开" : "关"), false);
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
			setStatus("保存内存诊断设置失败：" + err, true);
			dirty = true;
			return false;
		}
		setStatus("内存诊断日志 = " + (enabled ? "开" : "关"), false);
		dirty = true;
		return true;
	}

	// ---- Helpers -------------------------------------------------------------------------------

	private boolean blockedByPreview() {
		if (PreviewGuard.blocks("system settings")) {
			setStatus("预览模式下禁止修改系统设置", true);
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
			case Config.BGA_ON -> "开启 (ON)";
			case Config.BGA_AUTO -> "仅自动播放 (AUTO)";
			case Config.BGA_OFF -> "关闭 (OFF)";
			default -> String.valueOf(bga);
		};
	}

	private static String formatBgaExpand(int expand) {
		return switch (expand) {
			case Config.BGAEXPAND_FULL -> "全屏拉伸";
			case Config.BGAEXPAND_KEEP_ASPECT_RATIO -> "保持比例";
			case Config.BGAEXPAND_OFF -> "原始尺寸";
			default -> String.valueOf(expand);
		};
	}

	private static String formatSongPreview(SongPreview preview) {
		if (preview == null) return "循环播放";
		return switch (preview) {
			case NONE -> "关闭";
			case ONCE -> "播放一次";
			case LOOP -> "循环播放";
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
