package bms.player.beatoraja.menu;

import static bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate;
import static bms.player.beatoraja.input.KeyboardQueueTestSupport.set;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.Config.DisplayMode;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.menu.InGameMenuController.RootAction;
import bms.player.beatoraja.menu.InGameMenuController.RootActionId;
import bms.player.beatoraja.menu.InGameMenuController.View;
import bms.player.beatoraja.menu.SystemSettingsController.RowKind;
import bms.player.beatoraja.menu.SystemSettingsController.SettingId;
import bms.player.beatoraja.menu.SystemSettingsController.SettingRow;
import bms.player.beatoraja.menu.SystemSettingsController.Tab;
import bms.player.beatoraja.menu.SystemSettingsController.Timing;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.preview.PreviewSandbox;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.song.SongData;

/**
 * Headless Wave 4 regression suite for native in-game System Settings covering:
 * <ol>
 *   <li>{@link Config#writeWithResult(Path, Config)} unknown-key preservation (both key orders,
 *       nested objects/arrays, across all 3 write paths) and failure safety (corrupt JSON, non-object
 *       root, &gt; 16 MiB cap, unwritable parent, nonexistent &amp; 0-byte files).</li>
 *   <li>{@link PendingSystemConfig} restart isolation, player-switch interop ({@code SkyA -> SkyB}),
 *       {@code config_player.json} byte immutability, and simulated I/O failure rollback.</li>
 *   <li>{@link PreviewGuard} strict isolation across all {@link SystemSettingsController} &amp;
 *       {@link MainController} mutators with zero post-preview leakage.</li>
 *   <li>Honest timing, live VSync/MaxFPS/DisplayMode apply + rollback + clamping, PortAudio safety,
 *       {@link PerformanceHudMode} cycling + {@code showfps} sync, JVM diagnostic read-only rows,
 *       and {@code OPEN_KEY_CONFIG} screen gating.</li>
 *   <li>Unified ESC menu integration ({@link RootActionId#SYSTEM_SETTINGS} across Select/Play/Result,
 *       {@code LIVE_PLAY_MENU} 0 {@code setOverlayInput(true)} / 0 LN drop, strict 1-layer BACK/ESC,
 *       tab navigation, and {@code consumeDirty()} forwarding).</li>
 *   <li>Phase 7F.1 ({@code #825}) Display-tab UI Language keyboard/controller focus slot 0,
 *       wrapping, {@code DISPLAY_MODE} offset 1, and non-Display tab invariance.</li>
 * </ol>
 */
public final class InGameMenuWave4SystemSettingsTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1ConfigWriteUnknownKeyPreservationAndSafety();
		testSection2PendingRestartIsolationPlayerSwitchInteropAndIoRollback();
		testSection3PreviewGuardStrictIsolation();
		testSection4HonestTimingLiveApplyClampingPortAudioHudAndKeyConfig();
		testSection5EscMenuIntegrationLivePlayZeroLnDropAndDirtyForwarding();
		testSection6DisplayTabMenuLanguageKeyboardNavAndIsolation();
		System.out.println("InGameMenuWave4SystemSettingsTest PASSED (" + passedSections
				+ "/6 sections: Config.writeWithResult unknown-key preservation & safety, "
				+ "PendingSystemConfig isolation & SkyA->SkyB interop & I/O rollback, "
				+ "PreviewGuard strict isolation, honest timing/live apply/PortAudio/HUD/KeyConfig, "
				+ "ESC menu integration + LIVE_PLAY_MENU 0-LN-drop + consumeDirty forwarding, "
				+ "7F.1 #825 Display-tab UI Language keyboard/controller nav & focus slot 0)");
	}

	// ---- Section 1 -----------------------------------------------------------------------------

	private static void testSection1ConfigWriteUnknownKeyPreservationAndSafety() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec1-");
		try {
			// A. Unknown-key preservation in BOTH key orders across ALL 3 write paths
			String orderAudioFirst = """
					{
					  "playername": "SkyA",
					  "audio": {
					    "driver": "OpenAL",
					    "normalizeVolume": true,
					    "futureAudio": {
					      "gain": 0.75,
					      "tags": ["wasapi", "custom"]
					    }
					  },
					  "futureLauncher": {
					    "flag": true,
					    "list": [1, 2, 3]
					  },
					  "customTop": "alpha"
					}
					""";
			String orderUnknownFirst = """
					{
					  "customTop": "alpha",
					  "futureLauncher": {
					    "flag": true,
					    "list": [1, 2, 3]
					  },
					  "audio": {
					    "futureAudio": {
					      "gain": 0.75,
					      "tags": ["wasapi", "custom"]
					    },
					    "driver": "OpenAL",
					    "normalizeVolume": true
					  },
					  "playername": "SkyA"
					}
					""";

			Path playersDir = Files.createDirectories(tempDir.resolve("players"));
			writePlayerProfile(playersDir, "SkyA");
			writePlayerProfile(playersDir, "SkyB");

			String[] orders = new String[] { orderAudioFirst, orderUnknownFirst };
			String[] orderNames = new String[] { "audio-first", "unknown-first" };
			for (int oi = 0; oi < orders.length; oi++) {
				String orderLabel = orderNames[oi];

				// Write path 1: Config.writeWithResult
				Path p1 = tempDir.resolve("sys-" + orderLabel + "-direct.json");
				Files.writeString(p1, orders[oi], StandardCharsets.UTF_8);
				Config cfg1 = new Config();
				cfg1.setPlayerpath(playersDir.toString());
				cfg1.setPlayername("SkyA");
				cfg1.setMaxFramePerSecond(240);
				String err1 = Config.writeWithResult(p1, cfg1);
				check(err1 == null, orderLabel + " Config.writeWithResult succeeded: " + err1);
				assertUnknownKeysPreserved(p1, orderLabel + " Config.writeWithResult");
				Config read1 = readConfig(p1);
				checkEq(240, read1.getMaxFramePerSecond(), orderLabel + " known field updated");

				// Write path 2: PlayerProfileSwitchHelper.stageForNextLaunch
				Path p2 = tempDir.resolve("sys-" + orderLabel + "-stage.json");
				Files.writeString(p2, orders[oi], StandardCharsets.UTF_8);
				Config cfg2 = new Config();
				cfg2.setPlayerpath(playersDir.toString());
				cfg2.setPlayername("SkyA");
				PlayerConfig activePlayer = PlayerConfig.readPlayerConfig(playersDir.toString(), "SkyA", ControllerBackend.JINPUT);
				PlayerProfileSwitchHelper.SwitchResult prepared = PlayerProfileSwitchHelper.prepare(cfg2, activePlayer, "SkyB");
				check(prepared.ok(), orderLabel + " prepare SkyA->SkyB ok");
				PendingSystemConfig pending2 = new PendingSystemConfig();
				pending2.setResolution(Resolution.FULLHD, cfg2);
				PlayerProfileSwitchHelper.CommitResult commit2 = PlayerProfileSwitchHelper.stageForNextLaunch(
						cfg2, pending2, prepared, p2);
				check(commit2.isSuccess(), orderLabel + " stageForNextLaunch succeeded");
				assertUnknownKeysPreserved(p2, orderLabel + " stageForNextLaunch");
				Config read2 = readConfig(p2);
				checkEq("SkyB", read2.getPlayername(), orderLabel + " stageForNextLaunch wrote SkyB");
				checkEq(Resolution.FULLHD, read2.getResolution(), orderLabel + " stageForNextLaunch kept pending resolution");

				// Write path 3: PlayerProfileSwitchHelper.writeConfigWithPlayerName
				Path p3 = tempDir.resolve("sys-" + orderLabel + "-writeName.json");
				Files.writeString(p3, orders[oi], StandardCharsets.UTF_8);
				List<String> problems = new ArrayList<>();
				boolean ok3 = PlayerProfileSwitchHelper.writeConfigWithPlayerName(cfg2, "SkyA", pending2, p3, problems);
				check(ok3 && problems.isEmpty(), orderLabel + " writeConfigWithPlayerName succeeded: " + problems);
				assertUnknownKeysPreserved(p3, orderLabel + " writeConfigWithPlayerName");
				Config read3 = readConfig(p3);
				checkEq("SkyA", read3.getPlayername(), orderLabel + " writeConfigWithPlayerName restored SkyA");
				checkEq(Resolution.FULLHD, read3.getResolution(), orderLabel + " writeConfigWithPlayerName kept pending resolution");
			}

			// B. Corrupt JSON -> concise error WITHOUT raw JSON secret & existing bytes preserved
			Path corruptPath = tempDir.resolve("corrupt.json");
			String secretToken = "SECRET_WEBHOOK_TOKEN_WAVE4_999";
			byte[] corruptBytes = ("{ \"webhook\": \"" + secretToken + "\", broken ").getBytes(StandardCharsets.UTF_8);
			Files.write(corruptPath, corruptBytes);
			String corruptErr = Config.writeWithResult(corruptPath, new Config());
			check(corruptErr != null && !corruptErr.isBlank(), "corrupt JSON returns non-null error");
			check(!corruptErr.contains(secretToken), "corrupt JSON error must not leak raw JSON content: " + corruptErr);
			check(Arrays.equals(corruptBytes, Files.readAllBytes(corruptPath)), "corrupt JSON file bytes preserved");

			// C. Non-object JSON root [1, 2] -> error & existing bytes preserved
			Path arrayPath = tempDir.resolve("array-root.json");
			byte[] arrayBytes = "[1, 2, 3]".getBytes(StandardCharsets.UTF_8);
			Files.write(arrayPath, arrayBytes);
			String arrayErr = Config.writeWithResult(arrayPath, new Config());
			check(arrayErr != null && !arrayErr.isBlank(), "JSON array root returns non-null error");
			check(!arrayErr.contains("[1, 2, 3]"), "array root error does not echo raw JSON");
			check(Arrays.equals(arrayBytes, Files.readAllBytes(arrayPath)), "array root file bytes preserved");

			// D. Existing file > 16 MiB -> refused & existing size preserved (cleaned immediately)
			Path oversizedPath = tempDir.resolve("oversized.json");
			try {
				long overLimit = (16L * 1024L * 1024L) + 64L;
				byte[] chunk = new byte[64 * 1024];
				Arrays.fill(chunk, (byte) ' ');
				try (var out = Files.newOutputStream(oversizedPath)) {
					long remaining = overLimit;
					while (remaining > 0) {
						int n = (int) Math.min(chunk.length, remaining);
						out.write(chunk, 0, n);
						remaining -= n;
					}
				}
				String bigErr = Config.writeWithResult(oversizedPath, new Config());
				check(bigErr != null && !bigErr.isBlank(), ">16 MiB file returns non-null error");
				checkEq(overLimit, Files.size(oversizedPath), ">16 MiB existing file untouched");
			} finally {
				Files.deleteIfExists(oversizedPath);
			}

			// E. Unwritable parent path (regular file used as parent directory) -> error
			Path regularParent = tempDir.resolve("not-a-directory");
			Files.writeString(regularParent, "blocker", StandardCharsets.UTF_8);
			Path impossiblePath = regularParent.resolve("config_sys.json");
			String unwritableErr = Config.writeWithResult(impossiblePath, new Config());
			check(unwritableErr != null && !unwritableErr.isBlank(), "unwritable parent path returns non-null error");
			check(!unwritableErr.contains("\"displaymode\""), "unwritable error does not dump raw JSON");
			checkEq("blocker", Files.readString(regularParent, StandardCharsets.UTF_8), "blocker file untouched");

			// F. Nonexistent file -> writes cleanly
			Path nonexistentPath = tempDir.resolve("nested-new").resolve("config_sys.json");
			Config freshCfg = new Config();
			freshCfg.setMaxFramePerSecond(165);
			String freshErr = Config.writeWithResult(nonexistentPath, freshCfg);
			check(freshErr == null, "nonexistent target writes cleanly: " + freshErr);
			check(Files.exists(nonexistentPath), "nonexistent target created");
			checkEq(165, readConfig(nonexistentPath).getMaxFramePerSecond(), "nonexistent target content valid");

			// G. 0-byte empty file -> writes cleanly
			Path emptyPath = tempDir.resolve("empty.json");
			Files.write(emptyPath, new byte[0]);
			checkEq(0L, Files.size(emptyPath), "empty file is 0 bytes");
			Config emptyCfg = new Config();
			emptyCfg.setMaxFramePerSecond(180);
			String emptyErr = Config.writeWithResult(emptyPath, emptyCfg);
			check(emptyErr == null, "0-byte target writes cleanly: " + emptyErr);
			checkEq(180, readConfig(emptyPath).getMaxFramePerSecond(), "0-byte target content valid");

			passedSections++;
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 2 -----------------------------------------------------------------------------

	private static void testSection2PendingRestartIsolationPlayerSwitchInteropAndIoRollback() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec2-");
		try {
			Wave4Fixture fx = new Wave4Fixture(tempDir, "SkyA", "SkyB");
			// Seed existing config_sys.json with unknown external key to verify preservation across controller saves
			Files.writeString(fx.sysConfigPath, """
					{
					  "externalTool": {"kept": true},
					  "playername": "SkyA",
					  "audio": {"driver": "OpenAL", "normalizeVolume": true}
					}
					""", StandardCharsets.UTF_8);

			Path skyAPlayerJson = fx.playersDir.resolve("SkyA").resolve("config_player.json");
			byte[] beforePlayerBytes = Files.readAllBytes(skyAPlayerJson);

			// Live baseline values
			fx.config.setDisplaymode(DisplayMode.WINDOW);
			fx.config.setResolution(Resolution.HD);
			fx.config.setControllerBackend(ControllerBackend.JINPUT);
			fx.config.setAnalogScroll(true);
			fx.config.setAnalogTicksPerScroll(3);
			fx.config.setScrollDutationLow(300);
			fx.config.setScrollDutationHigh(50);
			AudioConfig liveAudio = fx.config.getAudioConfig();
			liveAudio.setDriver(AudioConfig.DriverType.OpenAL);
			liveAudio.setDriverName(null);
			liveAudio.setSampleRate(44100);
			liveAudio.setDeviceBufferSize(384);
			liveAudio.setDeviceSimultaneousSources(128);

			SystemSettingsController sys = fx.sys;

			// Stage ALL restart-required settings
			check(sys.setResolution(Resolution.FULLHD), "stage RESOLUTION");
			check(sys.setDisplayMode(DisplayMode.BORDERLESS), "stage BORDERLESS");
			check(sys.setAudioDriver(AudioConfig.DriverType.PortAudio), "stage AUDIO_DRIVER");
			check(sys.setAudioDriverName("WASAPI Exclusive Lab"), "stage AUDIO_DEVICE");
			check(sys.setSampleRate(48000), "stage AUDIO_SAMPLE_RATE");
			check(sys.setDeviceBufferSize(512), "stage AUDIO_BUFFER_SIZE");
			check(sys.setDeviceSimultaneousSources(256), "stage AUDIO_SIMULTANEOUS_SOURCES");
			check(sys.setControllerBackend(ControllerBackend.SDL), "stage CONTROLLER_BACKEND");
			check(sys.setAnalogScroll(false), "stage ANALOG_SCROLL");
			check(sys.setAnalogTicksPerScroll(6), "stage ANALOG_TICKS_PER_SCROLL");
			check(sys.setScrollDurationLow(220), "stage SCROLL_DURATION_LOW");
			check(sys.setScrollDurationHigh(30), "stage SCROLL_DURATION_HIGH");

			// Live MainController.config MUST remain 100% untouched!
			checkEq(Resolution.HD, fx.config.getResolution(), "live resolution untouched");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "live displaymode untouched");
			checkEq(AudioConfig.DriverType.OpenAL, fx.config.getAudioConfig().getDriver(), "live audio driver untouched");
			check(fx.config.getAudioConfig().getDriverName() == null, "live audio device untouched");
			checkEq(44100, fx.config.getAudioConfig().getSampleRate(), "live sampleRate untouched");
			checkEq(384, fx.config.getAudioConfig().getDeviceBufferSize(), "live bufferSize untouched");
			checkEq(128, fx.config.getAudioConfig().getDeviceSimultaneousSources(), "live simultaneousSources untouched");
			checkEq(ControllerBackend.JINPUT, fx.config.getControllerBackend(), "live controllerBackend untouched");
			checkEq(true, fx.config.isAnalogScroll(), "live analogScroll untouched");
			checkEq(3, fx.config.getAnalogTicksPerScroll(), "live analogTicksPerScroll untouched");
			checkEq(300, fx.config.getScrollDurationLow(), "live scrollDurationLow untouched");
			checkEq(50, fx.config.getScrollDurationHigh(), "live scrollDurationHigh untouched");

			check(sys.hasPendingRestartSettings(), "hasPendingRestartSettings == true");
			check(sys.getPendingRestartSummary().size() >= 9, "pending summary reports all staged fields");

			// Disk config_sys.json MUST reflect ALL pending values AND keep unknown keys
			Config disk = readConfig(fx.sysConfigPath);
			checkEq(Resolution.FULLHD, disk.getResolution(), "disk resolution == FULLHD");
			checkEq(DisplayMode.BORDERLESS, disk.getDisplaymode(), "disk displaymode == BORDERLESS");
			checkEq(AudioConfig.DriverType.PortAudio, disk.getAudioConfig().getDriver(), "disk audio driver == PortAudio");
			checkEq("WASAPI Exclusive Lab", disk.getAudioConfig().getDriverName(), "disk audio device preserved");
			checkEq(48000, disk.getAudioConfig().getSampleRate(), "disk sampleRate == 48000");
			checkEq(512, disk.getAudioConfig().getDeviceBufferSize(), "disk bufferSize == 512");
			checkEq(256, disk.getAudioConfig().getDeviceSimultaneousSources(), "disk simultaneousSources == 256");
			checkEq(ControllerBackend.SDL, disk.getControllerBackend(), "disk controllerBackend == SDL");
			checkEq(false, disk.isAnalogScroll(), "disk analogScroll == false");
			checkEq(6, disk.getAnalogTicksPerScroll(), "disk analogTicksPerScroll == 6");
			checkEq(220, disk.getScrollDurationLow(), "disk scrollDurationLow == 220");
			checkEq(30, disk.getScrollDurationHigh(), "disk scrollDurationHigh == 30");
			JsonValue rawDisk = new JsonReader().parse(Files.readString(fx.sysConfigPath, StandardCharsets.UTF_8));
			check(rawDisk.get("externalTool") != null && rawDisk.get("externalTool").getBoolean("kept"),
					"unknown externalTool preserved on controller write");
			check(rawDisk.get("audio") != null && rawDisk.get("audio").getBoolean("normalizeVolume"),
					"unknown audio.normalizeVolume preserved on controller write");

			// config_player.json exact bytes untouched by pure SystemSettingsController mutations
			check(Arrays.equals(beforePlayerBytes, Files.readAllBytes(skyAPlayerJson)),
					"config_player.json exact bytes untouched by SystemSettingsController edits");

			// Interop: player switch SkyA -> SkyB preserves pending system settings
			PlayerProfileSwitchHelper.SwitchResult prepared = fx.main.preparePlayerProfileSwitch("SkyB");
			check(prepared.ok(), "prepare SkyA->SkyB ok");
			PlayerProfileSwitchHelper.CommitResult staged = fx.main.requestPlayerProfileSwitch(prepared, false);
			checkEq(PlayerProfileSwitchHelper.CommitStatus.PENDING_RESTART, staged.status(), "player switch PENDING_RESTART");
			checkEq("SkyB", fx.main.getPendingPlayerSwitchId(), "pendingPlayerSwitchId == SkyB");
			checkEq("SkyA", fx.config.getPlayername(), "live config playername stays SkyA");

			Config afterSwitch = readConfig(fx.sysConfigPath);
			checkEq("SkyB", afterSwitch.getPlayername(), "disk playername == SkyB");
			checkEq(Resolution.FULLHD, afterSwitch.getResolution(), "disk keeps pending resolution after player switch");
			checkEq(AudioConfig.DriverType.PortAudio, afterSwitch.getAudioConfig().getDriver(),
					"disk keeps pending audio driver after player switch");

			// persistSystemConfigWithResult() & saveConfigAndReportPlayerResult() preserve BOTH pending player & pending sys
			check(fx.main.persistSystemConfigWithResult() == null, "persistSystemConfigWithResult ok");
			Config afterPersist = readConfig(fx.sysConfigPath);
			checkEq("SkyB", afterPersist.getPlayername(), "persistSystemConfigWithResult preserves SkyB");
			checkEq(Resolution.FULLHD, afterPersist.getResolution(), "persistSystemConfigWithResult preserves FULLHD");

			check(fx.main.saveConfigAndReportPlayerResult(), "saveConfigAndReportPlayerResult ok");
			Config afterSaveAll = readConfig(fx.sysConfigPath);
			checkEq("SkyB", afterSaveAll.getPlayername(), "saveConfigAndReportPlayerResult preserves SkyB");
			checkEq(Resolution.FULLHD, afterSaveAll.getResolution(), "saveConfigAndReportPlayerResult preserves FULLHD");
			checkEq(ControllerBackend.SDL, afterSaveAll.getControllerBackend(),
					"saveConfigAndReportPlayerResult preserves pending SDL");

			// revertPendingRestartSettings() clears pending system settings while PRESERVING pendingPlayerSwitchId
			check(sys.revertPendingRestartSettings(), "revertPendingRestartSettings succeeds");
			check(!sys.hasPendingRestartSettings(), "no pending system settings after revert");
			checkEq("SkyB", fx.main.getPendingPlayerSwitchId(), "revert preserves pendingPlayerSwitchId SkyB");
			Config afterRevert = readConfig(fx.sysConfigPath);
			checkEq("SkyB", afterRevert.getPlayername(), "disk still has SkyB after revertPendingRestartSettings");
			checkEq(Resolution.HD, afterRevert.getResolution(), "disk reverted resolution to live HD");
			checkEq(DisplayMode.WINDOW, afterRevert.getDisplaymode(), "disk reverted displaymode to live WINDOW");
			checkEq(AudioConfig.DriverType.OpenAL, afterRevert.getAudioConfig().getDriver(), "disk reverted audio driver");

			// Re-stage a pending system setting (QUADVGA), verify width-first formatting, then cancel player switch -> preserves pending!
			checkEq("1280x960 (QUADVGA)", PendingSystemConfig.formatResolution(Resolution.QUADVGA),
					"formatResolution formats QUADVGA width-first");
			check(sys.setResolution(Resolution.QUADVGA), "re-stage QUADVGA");
			SettingRow resRowQuad = findRow(sys.getRows(Tab.DISPLAY), SettingId.RESOLUTION);
			checkEq("1280x960 (QUADVGA)", resRowQuad.formattedValue(),
					"DISPLAY tab RESOLUTION row formats QUADVGA width-first");
			check(sys.getPendingRestartSummary().contains(MenuI18n.tf("sys.pending.resolution", "1280x960 (QUADVGA)")),
					"PendingSystemConfig.describePendingChanges formats QUADVGA width-first: " + sys.getPendingRestartSummary());
			check(sys.getStatusMessage() != null && sys.getStatusMessage().contains("1280x960 (QUADVGA)"),
					"setResolution status message formats QUADVGA width-first: " + sys.getStatusMessage());

			check(sys.setResolution(Resolution.WQHD), "re-stage WQHD");
			check(fx.main.cancelPendingPlayerProfileSwitch(), "cancelPendingPlayerProfileSwitch succeeds");
			check(fx.main.getPendingPlayerSwitchId() == null, "pendingPlayerSwitchId cleared");
			Config afterCancel = readConfig(fx.sysConfigPath);
			checkEq("SkyA", afterCancel.getPlayername(), "disk playername restored to SkyA");
			checkEq(Resolution.WQHD, afterCancel.getResolution(), "cancel player switch preserves pending WQHD");

			// Simulated I/O failure rolls back BOTH live & pending state with isStatusError() == true
			Path regularBlocker = tempDir.resolve("io-blocker-file");
			Files.writeString(regularBlocker, "not-a-dir", StandardCharsets.UTF_8);
			Path badSysPath = regularBlocker.resolve("config_sys.json");
			setSystemConfigPath(fx.main, badSysPath);

			// 1. Immediate live mutation failure rollback (maxFps, keyVolume)
			int prevFps = fx.config.getMaxFramePerSecond();
			check(!sys.setMaxFps(333), "setMaxFps fails on I/O error");
			check(sys.isStatusError(), "setMaxFps sets isStatusError=true");
			checkEq(prevFps, fx.config.getMaxFramePerSecond(), "live maxFramePerSecond rolled back");

			float prevKeyVol = fx.config.getAudioConfig().getKeyvolume();
			check(!sys.setKeyVolume(0.25f), "setKeyVolume fails on I/O error");
			check(sys.isStatusError(), "setKeyVolume sets isStatusError=true");
			checkEq(prevKeyVol, fx.config.getAudioConfig().getKeyvolume(), "live keyVolume rolled back");

			// 2. Pending mutation failure rollback (resolution, audio driver)
			check(!sys.setResolution(Resolution.ULTRAHD), "setResolution fails on I/O error");
			check(sys.isStatusError(), "setResolution sets isStatusError=true");
			checkEq(Resolution.WQHD, fx.main.getPendingSystemConfig().effectiveResolution(fx.config),
					"pending resolution rolled back to WQHD");

			check(!sys.setAudioDriver(AudioConfig.DriverType.PortAudio), "setAudioDriver fails on I/O error");
			check(sys.isStatusError(), "setAudioDriver sets isStatusError=true");
			checkEq(AudioConfig.DriverType.OpenAL, fx.main.getPendingSystemConfig().effectiveAudioDriver(fx.config),
					"pending audio driver rolled back to OpenAL");

			// 3. Revert failure rollback
			check(!sys.revertPendingRestartSettings(), "revert fails on I/O error");
			check(sys.isStatusError(), "revert sets isStatusError=true");
			checkEq(Resolution.WQHD, fx.main.getPendingSystemConfig().effectiveResolution(fx.config),
					"revert failure restored pending WQHD");

			passedSections++;
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 3 -----------------------------------------------------------------------------

	private static void testSection3PreviewGuardStrictIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec3-");
		try {
			Wave4Fixture fx = new Wave4Fixture(tempDir, "PreviewUser");
			fx.config.setResolution(Resolution.HD);
			fx.config.setDisplaymode(DisplayMode.WINDOW);
			fx.config.setVsync(false);
			fx.config.setMaxFramePerSecond(120);
			fx.config.getAudioConfig().setKeyvolume(0.8f);
			fx.main.setPerformanceHudMode(PerformanceHudMode.FPS);
			// Pre-stage one pending setting so we can verify revertPendingRestartSettings is also blocked!
			check(fx.sys.setSampleRate(48000), "pre-stage sampleRate=48000 before preview");
			byte[] diskBefore = Files.readAllBytes(fx.sysConfigPath);

			PreviewSandbox sandbox = new PreviewSandbox();
			PreviewGuard.run(sandbox, () -> {
				check(!fx.sys.setResolution(Resolution.ULTRAHD), "preview blocks setResolution");
				check(fx.sys.isStatusError(), "preview setResolution flags statusError");
				check(!fx.sys.setKeyVolume(0.1f), "preview blocks setKeyVolume");
				check(!fx.sys.setMaxFps(500), "preview blocks setMaxFps");
				check(!fx.sys.setVsync(true), "preview blocks setVsync");
				check(!fx.sys.setPerformanceHudMode(PerformanceHudMode.DETAILED), "preview blocks setPerformanceHudMode");
				check(!fx.sys.setDisplayMode(DisplayMode.BORDERLESS), "preview blocks setDisplayMode");
				check(!fx.sys.revertPendingRestartSettings(), "preview blocks revertPendingRestartSettings");
				check(!fx.sys.openKeyConfiguration(), "preview blocks openKeyConfiguration");

				// Direct MainController guards during preview
				fx.main.setPerformanceHudMode(PerformanceHudMode.OFF);
				fx.main.setShowfps(false);
				check(fx.main.applyVsyncLive(true) != null, "preview blocks applyVsyncLive");
				check(fx.main.applyMaxFpsLive(999) != null, "preview blocks applyMaxFpsLive");
				check(fx.main.persistSystemConfigWithResult() != null, "preview blocks persistSystemConfigWithResult");
			});

			check(sandbox.blockedCount(null) >= 10, "PreviewSandbox recorded blocked system-setting actions");

			// Verify ZERO mutations to live Config, PendingSystemConfig, PerformanceHudMode, or disk
			checkEq(Resolution.HD, fx.config.getResolution(), "preview left live resolution untouched");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "preview left live displaymode untouched");
			checkEq(false, fx.config.isVsync(), "preview left vsync untouched");
			checkEq(120, fx.config.getMaxFramePerSecond(), "preview left maxFps untouched");
			checkFloat(0.8f, fx.config.getAudioConfig().getKeyvolume(), "preview left keyVolume untouched");
			checkEq(PerformanceHudMode.FPS, fx.main.getPerformanceHudMode(), "preview left HUD mode untouched");
			check(fx.main.isShowfps(), "preview left showfps untouched");
			checkEq(Resolution.HD, fx.main.getPendingSystemConfig().effectiveResolution(fx.config),
					"preview did not stage pending resolution");
			checkEq(DisplayMode.WINDOW, fx.main.getPendingSystemConfig().effectiveDisplaymode(fx.config),
					"preview did not stage pending displaymode");
			checkEq(48000, fx.main.getPendingSystemConfig().effectiveSampleRate(fx.config),
					"preview did not clear pre-staged pending sampleRate");
			check(Arrays.equals(diskBefore, Files.readAllBytes(fx.sysConfigPath)),
					"preview wrote ZERO bytes to config_sys.json");

			// After exiting preview, setMaxFps(137) writes ONLY maxFramePerSecond=137 with ZERO leaked preview mutations
			check(fx.sys.setMaxFps(137), "post-preview setMaxFps(137) succeeds");
			Config afterDisk = readConfig(fx.sysConfigPath);
			checkEq(137, afterDisk.getMaxFramePerSecond(), "post-preview disk maxFramePerSecond == 137");
			checkEq(Resolution.HD, afterDisk.getResolution(), "post-preview disk resolution has zero leaked preview edit");
			checkEq(DisplayMode.WINDOW, afterDisk.getDisplaymode(), "post-preview disk displaymode has zero leaked preview edit");
			checkEq(false, afterDisk.isVsync(), "post-preview disk vsync has zero leaked preview edit");
			checkFloat(0.8f, afterDisk.getAudioConfig().getKeyvolume(), "post-preview disk keyVolume has zero leaked preview edit");
			checkEq(48000, afterDisk.getAudioConfig().getSampleRate(), "post-preview disk preserved legitimate pre-preview sampleRate");

			passedSections++;
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 4 -----------------------------------------------------------------------------

	private static void testSection4HonestTimingLiveApplyClampingPortAudioHudAndKeyConfig() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec4-");
		Graphics previousGraphics = Gdx.graphics;
		try {
			Wave4Fixture fx = new Wave4Fixture(tempDir, "TimingUser");
			fx.config.setDisplaymode(DisplayMode.WINDOW);
			fx.config.setVsync(false);
			fx.config.setMaxFramePerSecond(240);
			fx.config.getAudioConfig().setDriver(AudioConfig.DriverType.OpenAL);

			AtomicBoolean fakeFullscreen = new AtomicBoolean(false);
			AtomicBoolean failToggle = new AtomicBoolean(false);
			AtomicInteger toggleCalls = new AtomicInteger(0);
			AtomicReference<Boolean> lastVsyncCall = new AtomicReference<>(null);

			Graphics stubGraphics = createStubGraphics(fakeFullscreen, lastVsyncCall);
			Gdx.graphics = stubGraphics;
			Object stubWindowMode = createStubWindowModeController(fakeFullscreen, failToggle, toggleCalls);
			set(fx.main, MainController.class, "windowMode", stubWindowMode);

			SystemSettingsController sys = fx.sys;

			// A. VSync & MaxFPS: IMMEDIATE timing, live apply, persistence & [0..50000] clamping
			SettingRow vsyncRow = findRow(sys.getRows(Tab.DISPLAY), SettingId.VSYNC);
			SettingRow maxFpsRow = findRow(sys.getRows(Tab.DISPLAY), SettingId.MAX_FPS);
			checkEq(Timing.IMMEDIATE, vsyncRow.timing(), "VSYNC is IMMEDIATE");
			checkEq(Timing.IMMEDIATE, maxFpsRow.timing(), "MAX_FPS is IMMEDIATE");

			check(sys.setVsync(true), "setVsync(true) succeeds");
			checkEq(Boolean.TRUE, lastVsyncCall.get(), "Gdx.graphics.setVSync(true) called");
			check(fx.config.isVsync(), "live config vsync == true");
			check(readConfig(fx.sysConfigPath).isVsync(), "disk vsync == true");

			check(sys.setMaxFps(-50), "setMaxFps(-50) clamps");
			checkEq(Config.MAX_FPS_MIN, fx.config.getMaxFramePerSecond(), "maxFps clamped to MAX_FPS_MIN (0)");
			checkEq(Config.MAX_FPS_MIN, readConfig(fx.sysConfigPath).getMaxFramePerSecond(), "disk maxFps == 0");

			check(sys.setMaxFps(999_999), "setMaxFps(999999) clamps");
			checkEq(Config.MAX_FPS_MAX, fx.config.getMaxFramePerSecond(), "maxFps clamped to MAX_FPS_MAX (50000)");
			checkEq(Config.MAX_FPS_MAX, readConfig(fx.sysConfigPath).getMaxFramePerSecond(), "disk maxFps == 50000");

			check(sys.setMaxFps(360), "setMaxFps(360) succeeds");
			checkEq(360, readConfig(fx.sysConfigPath).getMaxFramePerSecond(), "disk maxFps == 360");

			// B. DISPLAY_MODE: live WINDOW <-> FULLSCREEN outside play, failure rollback, BORDERLESS always restart, deferred in STATE_PLAY
			SettingRow dmRowSelect = findRow(sys.getRows(Tab.DISPLAY), SettingId.DISPLAY_MODE);
			checkEq(Timing.IMMEDIATE, dmRowSelect.timing(), "WINDOW outside play with windowMode reports IMMEDIATE");

			check(sys.setDisplayMode(DisplayMode.FULLSCREEN), "live WINDOW -> FULLSCREEN succeeds");
			checkEq(DisplayMode.FULLSCREEN, fx.config.getDisplaymode(), "live displaymode updated to FULLSCREEN");
			check(fakeFullscreen.get(), "GLFW fullscreen state toggled on");
			check(!sys.hasPendingRestartSettings(), "live toggle leaves zero pending restart settings");
			checkEq(DisplayMode.FULLSCREEN, readConfig(fx.sysConfigPath).getDisplaymode(), "disk displaymode == FULLSCREEN");

			check(sys.setDisplayMode(DisplayMode.WINDOW), "live FULLSCREEN -> WINDOW succeeds");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "live displaymode updated to WINDOW");
			check(!fakeFullscreen.get(), "GLFW fullscreen state toggled off");

			// Live toggle failure (isFullscreen stays false): retains old displaymode and reports error
			failToggle.set(true);
			check(!sys.setDisplayMode(DisplayMode.FULLSCREEN), "failed live toggle returns false");
			check(sys.isStatusError(), "failed live toggle reports error");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "failed live toggle retains WINDOW");
			check(!fx.main.getPendingSystemConfig().hasPendingDisplaymode(fx.config),
					"failed live toggle does not leave stray pending displaymode");
			failToggle.set(false);

			// BORDERLESS is ALWAYS RESTART_REQUIRED even outside play
			check(sys.setDisplayMode(DisplayMode.BORDERLESS), "BORDERLESS stages as pending restart");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "BORDERLESS does not mutate live WINDOW");
			check(fx.main.getPendingSystemConfig().hasPendingDisplaymode(fx.config), "BORDERLESS marked pending");
			checkEq(Timing.RESTART_REQUIRED, findRow(sys.getRows(Tab.DISPLAY), SettingId.DISPLAY_MODE).timing(),
					"pending BORDERLESS row timing is RESTART_REQUIRED");
			check(sys.revertPendingRestartSettings(), "revert BORDERLESS pending");

			// During active play (BMSPlayer STATE_PLAY), WINDOW -> FULLSCREEN is deferred (no live toggle!)
			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			check(fx.main.isInActivePlay(), "isInActivePlay == true in BMSPlayer STATE_PLAY");
			checkEq(Timing.RESTART_REQUIRED, findRow(sys.getRows(Tab.DISPLAY), SettingId.DISPLAY_MODE).timing(),
					"DISPLAY_MODE in STATE_PLAY reports RESTART_REQUIRED");
			int callsBeforePlayToggle = toggleCalls.get();
			check(sys.setDisplayMode(DisplayMode.FULLSCREEN), "STATE_PLAY WINDOW -> FULLSCREEN defers cleanly");
			checkEq(callsBeforePlayToggle, toggleCalls.get(), "windowMode.toggle() NOT called during STATE_PLAY");
			checkEq(DisplayMode.WINDOW, fx.config.getDisplaymode(), "live displaymode stays WINDOW during STATE_PLAY");
			checkEq(DisplayMode.FULLSCREEN, fx.main.getPendingSystemConfig().effectiveDisplaymode(fx.config),
					"pending displaymode == FULLSCREEN during STATE_PLAY");
			check(sys.revertPendingRestartSettings(), "cleanup pending displaymode");

			// C. Volumes: SYSTEM_VOLUME localized label + IMMEDIATE; KEY_VOLUME / BG_VOLUME NEXT_VOICE; [0..1] clamp
			List<SettingRow> audioRows = sys.getRows(Tab.AUDIO);
			SettingRow sysVolRow = findRow(audioRows, SettingId.SYSTEM_VOLUME);
			SettingRow keyVolRow = findRow(audioRows, SettingId.KEY_VOLUME);
			SettingRow bgVolRow = findRow(audioRows, SettingId.BG_VOLUME);
			checkEq(MenuI18n.t("sys.row.sysVol"), sysVolRow.label(), "SYSTEM_VOLUME label matches MenuI18n sys.row.sysVol");
			checkEq(Timing.IMMEDIATE, sysVolRow.timing(), "SYSTEM_VOLUME is IMMEDIATE");
			checkEq(Timing.NEXT_VOICE, keyVolRow.timing(), "KEY_VOLUME is NEXT_VOICE");
			checkEq(Timing.NEXT_VOICE, bgVolRow.timing(), "BG_VOLUME is NEXT_VOICE");

			check(sys.setSystemVolume(-0.4f), "setSystemVolume(-0.4)");
			checkFloat(0.0f, fx.config.getAudioConfig().getSystemvolume(), "systemVolume clamped to 0");
			check(sys.setSystemVolume(1.8f), "setSystemVolume(1.8)");
			checkFloat(1.0f, fx.config.getAudioConfig().getSystemvolume(), "systemVolume clamped to 1");
			check(sys.setKeyVolume(-0.2f), "setKeyVolume(-0.2)");
			checkFloat(0.0f, fx.config.getAudioConfig().getKeyvolume(), "keyVolume clamped to 0");
			check(sys.setKeyVolume(2.5f), "setKeyVolume(2.5)");
			checkFloat(1.0f, fx.config.getAudioConfig().getKeyvolume(), "keyVolume clamped to 1");
			check(sys.setBgVolume(-1.0f), "setBgVolume(-1.0)");
			checkFloat(0.0f, fx.config.getAudioConfig().getBgvolume(), "bgVolume clamped to 0");
			check(sys.setBgVolume(0.65f), "setBgVolume(0.65)");
			checkFloat(0.65f, fx.config.getAudioConfig().getBgvolume(), "bgVolume == 0.65");
			checkFloat(0.65f, readConfig(fx.sysConfigPath).getAudioConfig().getBgvolume(), "disk bgVolume == 0.65");

			// D. AUDIO_DEVICE PortAudio safety: never probes native PortAudio when live driver is OpenAL OR in STATE_PLAY
			set(fx.main, MainController.class, "current", fx.selector);
			fx.config.getAudioConfig().setDriver(AudioConfig.DriverType.OpenAL);
			check(sys.getAvailablePortAudioDevices().isEmpty(), "OpenAL live driver returns empty PortAudio device list");
			SettingRow audioDevOpenAl = findRow(sys.getRows(Tab.AUDIO), SettingId.AUDIO_DEVICE);
			check(!audioDevOpenAl.enabled(), "AUDIO_DEVICE disabled when live driver is OpenAL");

			// Even when live driver IS PortAudio, active play (STATE_PLAY) must NOT probe PortAudio native devices
			fx.config.getAudioConfig().setDriver(AudioConfig.DriverType.PortAudio);
			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			check(sys.getAvailablePortAudioDevices().isEmpty(), "STATE_PLAY skips PortAudio native enumeration");
			SettingRow audioDevPlay = findRow(sys.getRows(Tab.AUDIO), SettingId.AUDIO_DEVICE);
			checkEq(Timing.RESTART_REQUIRED, audioDevPlay.timing(), "AUDIO_DEVICE remains RESTART_REQUIRED during active play");
			// Stepping AUDIO_DEVICE during active play must remain crash-free without invoking PortAudioDriver.getDevices()
			sys.step(SettingId.AUDIO_DEVICE, 1);
			fx.config.getAudioConfig().setDriver(AudioConfig.DriverType.OpenAL);

			// E. PerformanceHudMode cycling OFF -> FPS -> DETAILED -> OFF synced with isShowfps()/setShowfps()
			set(fx.main, MainController.class, "current", fx.selector);
			fx.main.setPerformanceHudMode(PerformanceHudMode.OFF);
			check(!fx.main.isShowfps(), "HUD OFF -> isShowfps false");
			check(sys.step(SettingId.PERFORMANCE_HUD_MODE, 1), "step HUD OFF -> FPS");
			checkEq(PerformanceHudMode.FPS, fx.main.getPerformanceHudMode(), "HUD == FPS");
			check(fx.main.isShowfps(), "HUD FPS -> isShowfps true");
			check(sys.step(SettingId.PERFORMANCE_HUD_MODE, 1), "step HUD FPS -> DETAILED");
			checkEq(PerformanceHudMode.DETAILED, fx.main.getPerformanceHudMode(), "HUD == DETAILED");
			check(fx.main.isShowfps(), "HUD DETAILED -> isShowfps true");
			check(sys.step(SettingId.PERFORMANCE_HUD_MODE, 1), "step HUD DETAILED -> OFF");
			checkEq(PerformanceHudMode.OFF, fx.main.getPerformanceHudMode(), "HUD == OFF");
			check(!fx.main.isShowfps(), "HUD OFF -> isShowfps false");

			fx.main.setShowfps(true);
			checkEq(PerformanceHudMode.FPS, fx.main.getPerformanceHudMode(), "setShowfps(true) -> FPS");
			fx.main.setPerformanceHudMode(PerformanceHudMode.DETAILED);
			fx.main.setShowfps(true);
			checkEq(PerformanceHudMode.DETAILED, fx.main.getPerformanceHudMode(), "setShowfps(true) preserves DETAILED");
			fx.main.setShowfps(false);
			checkEq(PerformanceHudMode.OFF, fx.main.getPerformanceHudMode(), "setShowfps(false) -> OFF");

			// F. JVM diagnostic rows are RowKind.INFO / Timing.READ_ONLY and non-mutating
			List<SettingRow> inputRows = sys.getRows(Tab.INPUT);
			for (SettingId diagId : new SettingId[] {
					SettingId.DIAG_RAW_KEYBOARD,
					SettingId.DIAG_WASAPI_MODE,
					SettingId.DIAG_WASAPI_BUFFER,
					SettingId.DIAG_NOTE_SMOOTHING }) {
				SettingRow row = findRow(inputRows, diagId);
				checkEq(RowKind.INFO, row.kind(), diagId + " kind == INFO");
				checkEq(Timing.READ_ONLY, row.timing(), diagId + " timing == READ_ONLY");
				check(!row.enabled(), diagId + " enabled == false");
				check(!sys.step(diagId, 1), diagId + " step returns false");
				check(!sys.activate(diagId), diagId + " activate returns false");
			}

			// G. OPEN_KEY_CONFIG disabled in BMSPlayer, enabled in MusicSelector
			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			check(!sys.canOpenKeyConfiguration(), "canOpenKeyConfiguration false in BMSPlayer");
			check(!findRow(sys.getRows(Tab.INPUT), SettingId.OPEN_KEY_CONFIG).enabled(),
					"OPEN_KEY_CONFIG row disabled in BMSPlayer");
			check(!sys.openKeyConfiguration(), "openKeyConfiguration() returns false in BMSPlayer");
			check(sys.isStatusError(), "openKeyConfiguration() in BMSPlayer sets statusError");

			set(fx.main, MainController.class, "current", fx.selector);
			check(sys.canOpenKeyConfiguration(), "canOpenKeyConfiguration true in MusicSelector");
			check(findRow(sys.getRows(Tab.INPUT), SettingId.OPEN_KEY_CONFIG).enabled(),
					"OPEN_KEY_CONFIG row enabled in MusicSelector");

			passedSections++;
		} finally {
			Gdx.graphics = previousGraphics;
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 5 -----------------------------------------------------------------------------

	private static void testSection5EscMenuIntegrationLivePlayZeroLnDropAndDirtyForwarding() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec5-");
		Input previousGdxInput = Gdx.input;
		BMSPlayerInputProcessor realInput = null;
		try {
			Wave4Fixture fx = new Wave4Fixture(tempDir, "EscUser");

			// A. RootActionId.SYSTEM_SETTINGS present & enabled across MusicSelector, BMSPlayer, MusicResult
			set(fx.main, MainController.class, "current", fx.selector);
			RootAction selectSys = findRootAction(fx.menuController.getRootActions(), RootActionId.SYSTEM_SETTINGS);
			check(selectSys != null && selectSys.enabled(), "MusicSelector has enabled SYSTEM_SETTINGS root action");

			set(fx.main, MainController.class, "current", fx.result);
			RootAction resultSys = findRootAction(fx.menuController.getRootActions(), RootActionId.SYSTEM_SETTINGS);
			check(resultSys != null && resultSys.enabled(), "MusicResult has enabled SYSTEM_SETTINGS root action");

			set(fx.main, MainController.class, "current", fx.player);
			set(fx.player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);
			RootAction playSys = findRootAction(fx.menuController.getRootActions(), RootActionId.SYSTEM_SETTINGS);
			check(playSys != null && playSys.enabled(), "BMSPlayer has enabled SYSTEM_SETTINGS root action");

			// B. Live-play BMSPlayer with held play key (LN): 0 setOverlayInput(true) and 0 LN drops!
			RawKeyboardQueue rawQueue = new RawKeyboardQueue();
			PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
			set(polling, PollingLwjgl3Input.class, "suppressedKeys", new boolean[256]);
			set(polling, com.badlogic.gdx.AbstractInput.class, "pressedKeys", new boolean[Input.Keys.MAX_KEYCODE + 1]);
			Gdx.input = polling;

			PlayModeConfig.KeyboardConfig kb = fx.playerConfig.getMode7().getKeyboardConfig();
			kb.setKeyAssign(new int[] {
					Keys.Z, Keys.S, Keys.X, Keys.D, Keys.C, Keys.F, Keys.V, Keys.SHIFT_LEFT, Keys.CONTROL_LEFT
			});
			kb.setStart(Keys.Q);
			kb.setSelect(Keys.W);

			realInput = KeyboardQueueTestSupport.input(fx.config, fx.playerConfig, new Array<>());
			realInput.setKeyboardConfig(kb);
			realInput.resetAllKeyState();
			realInput.beginInputJudge(null, null, null, false);
			set(fx.main, MainController.class, "input", realInput);

			final BMSPlayerInputProcessor inputRef = realInput;
			AtomicInteger overlayInputTrueCalls = new AtomicInteger(0);
			fx.menuState.setModeChangeListener(mode -> {
				if (mode == MenuInputMode.MODAL) {
					overlayInputTrueCalls.incrementAndGet();
					inputRef.setOverlayInput(true);
				} else {
					inputRef.setOverlayInput(false);
				}
				inputRef.setLiveMenuInput(mode == MenuInputMode.LIVE_PLAY_MENU);
				fx.menuController.onMenuModeChanged(mode);
			});

			// Hold key 0 (Z -> lane 0 LN) BEFORE opening live-play menu
			realInput.keyboardKeyChanged(10_000L, 0, true);
			long boundaryBefore = getInputBoundaryGeneration(realInput);
			check(realInput.getKeyState(0) && realInput.getJudgeEventQueue().available() == 1,
					"LN key 0 is held before opening ESC menu");

			// Open LIVE_PLAY_MENU -> execute SYSTEM_SETTINGS
			fx.menuState.openLivePlayMenu(false);
			checkEq(MenuInputMode.LIVE_PLAY_MENU, fx.menuState.getInputMode(), "opened LIVE_PLAY_MENU");
			checkEq(0, overlayInputTrueCalls.get(), "LIVE_PLAY_MENU made 0 setOverlayInput(true) calls");
			checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 input boundary invalidations on open");
			check(realInput.getKeyState(0), "LN key 0 still held after opening LIVE_PLAY_MENU");

			check(fx.menuController.executeRootAction(RootActionId.SYSTEM_SETTINGS), "execute SYSTEM_SETTINGS");
			checkEq(View.SYSTEM_SETTINGS, fx.menuController.getCurrentView(), "view == SYSTEM_SETTINGS");
			checkEq(InGameMenuState.SUBLAYER_SYSTEM_SETTINGS, fx.menuState.getTopSubLayer(),
					"top sublayer == system-settings");
			check(!fx.menuState.isDraggablePanelActive(), "SYSTEM_SETTINGS is centered (not draggable)");
			checkEq(0, overlayInputTrueCalls.get(), "SYSTEM_SETTINGS in LIVE_PLAY_MENU made 0 setOverlayInput(true) calls");
			checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 input boundary invalidations on SYSTEM_SETTINGS");
			check(realInput.getKeyState(0), "LN key 0 NEVER dropped when entering SYSTEM_SETTINGS");

			// Navigate tabs and change a setting during LIVE_PLAY_MENU -> still 0 LN drop!
			fx.menuController.selectSystemSettingsTab(Tab.PERFORMANCE);
			checkEq(Tab.PERFORMANCE, fx.sys.getActiveTab(), "switched to PERFORMANCE tab");
			check(fx.sys.setFolderlamp(!fx.config.isFolderlamp()), "mutated live setting in SYSTEM_SETTINGS");
			check(realInput.getKeyState(0), "LN key 0 NEVER dropped during tab switch + edit");

			// C. consumeDirty() forwarding from SystemSettingsController through InGameMenuController
			fx.menuController.consumeDirty(); // clear both
			check(!fx.menuController.consumeDirty(), "dirty cleared");
			fx.sys.markDirty();
			check(fx.menuController.consumeDirty(), "InGameMenuController.consumeDirty() forwards SystemSettingsController dirty");
			check(!fx.menuController.consumeDirty(), "consumeDirty() clears SystemSettingsController dirty");

			// D. Modal/PrePlay nav tab & row stepping + strict 1-layer BACK & ESC pop
			fx.menuController.selectSystemSettingsTab(Tab.DISPLAY);
			fx.menuController.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			checkEq(1, fx.menuController.getFocusedIndex(), "DOWN advances focusedIndex in SYSTEM_SETTINGS");

			// BACK pops strictly 1 layer: SYSTEM_SETTINGS -> ROOT
			InGameMenuState.EscLayerResult backRes = fx.menuController.handleBackAction();
			checkEq(InGameMenuState.EscLayerResult.POPPED_MENU_SUBLAYER, backRes, "BACK pops system-settings sublayer");
			checkEq(View.ROOT, fx.menuController.getCurrentView(), "returned to ROOT");
			check(fx.menuState.isOpen(), "menu remains open at ROOT");
			check(realInput.getKeyState(0), "LN key 0 still held after BACK to ROOT");

			// Re-enter SYSTEM_SETTINGS and verify resolveEscPress pops strictly 1 layer, then 2nd ESC closes menu
			check(fx.menuController.executeRootAction(RootActionId.SYSTEM_SETTINGS), "re-enter SYSTEM_SETTINGS");
			checkEq(View.SYSTEM_SETTINGS, fx.menuController.getCurrentView(), "back in SYSTEM_SETTINGS");

			InGameMenuState.EscLayerResult esc1 = fx.menuState.resolveEscPress(
					false, false, false, false, null, null, null, () -> {});
			checkEq(InGameMenuState.EscLayerResult.POPPED_MENU_SUBLAYER, esc1, "ESC #1 pops system-settings");
			checkEq(View.ROOT, fx.menuController.getCurrentView(), "ESC #1 returned to ROOT");
			check(fx.menuState.isOpen(), "menu still open after ESC #1");

			InGameMenuState.EscLayerResult esc2 = fx.menuState.resolveEscPress(
					false, false, false, false, null, null, null, () -> {});
			checkEq(InGameMenuState.EscLayerResult.CLOSED_MENU, esc2, "ESC #2 closes menu");
			check(!fx.menuState.isOpen(), "menu closed after ESC #2");
			checkEq(0, overlayInputTrueCalls.get(), "entire LIVE_PLAY_MENU lifecycle had 0 setOverlayInput(true) calls");
			checkEq(boundaryBefore, getInputBoundaryGeneration(realInput), "0 input boundary invalidations across entire lifecycle");
			check(realInput.getKeyState(0), "LN key 0 STILL held continuously across entire lifecycle");

			passedSections++;
		} finally {
			if (realInput != null) {
				realInput.dispose();
			}
			Gdx.input = previousGdxInput;
			deleteRecursively(tempDir);
		}
	}

	// ---- Section 6 (#825 Display-tab UI Language keyboard/controller nav) ----------------------

	private static void testSection6DisplayTabMenuLanguageKeyboardNavAndIsolation() throws Exception {
		Path tempDir = Files.createTempDirectory("wave4-sec6-langnav-");
		try {
			Wave4Fixture fx = new Wave4Fixture(tempDir, "LangNavUser");
			InGameMenuController menu = fx.menuController;
			SystemSettingsController sys = fx.sys;

			set(fx.main, MainController.class, "current", fx.selector);
			fx.menuState.openModal(false);
			check(menu.executeRootAction(RootActionId.SYSTEM_SETTINGS), "open SYSTEM_SETTINGS");
			checkEq(Tab.DISPLAY, sys.getActiveTab(), "SYSTEM_SETTINGS opens on Tab.DISPLAY");
			checkEq(0, menu.getFocusedIndex(), "#825: Tab.DISPLAY starts at focusedIndex == 0 (UI Language row)");
			checkEq("AUTO", menu.getMenuLanguage(), "initial menuLanguage == AUTO");

			check(Config.writeWithResult(fx.sysConfigPath, fx.config) == null, "seed config_sys.json");
			byte[] sysBytesBefore = Files.readAllBytes(fx.sysConfigPath);

			// RIGHT cycles AUTO -> ZH -> JA -> EN -> AUTO; focusedIndex STAYS 0 after every language change!
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			checkEq("ZH", menu.getMenuLanguage(), "#825 RIGHT #1: AUTO -> ZH");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after AUTO -> ZH");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			checkEq("JA", menu.getMenuLanguage(), "#825 RIGHT #2: ZH -> JA");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after ZH -> JA");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			checkEq("EN", menu.getMenuLanguage(), "#825 RIGHT #3: JA -> EN");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after JA -> EN");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			checkEq("AUTO", menu.getMenuLanguage(), "#825 RIGHT #4: EN -> AUTO");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after EN -> AUTO");

			// LEFT reverses AUTO -> EN -> JA -> ZH; focusedIndex STAYS 0!
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.LEFT);
			checkEq("EN", menu.getMenuLanguage(), "#825 LEFT #1: AUTO -> EN");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after AUTO -> EN");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.LEFT);
			checkEq("JA", menu.getMenuLanguage(), "#825 LEFT #2: EN -> JA");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after EN -> JA");

			menu.handleNavAction(InGameMenuState.PrePlayNavAction.LEFT);
			checkEq("ZH", menu.getMenuLanguage(), "#825 LEFT #3: JA -> ZH");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after JA -> ZH");

			// CONFIRM cycles via cycleMenuLanguage() (ZH -> JA -> EN -> AUTO) keeping focusedIndex == 0!
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq("JA", menu.getMenuLanguage(), "#825 CONFIRM #1: ZH -> JA");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after CONFIRM #1");
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq("EN", menu.getMenuLanguage(), "#825 CONFIRM #2: JA -> EN");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after CONFIRM #2");
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.CONFIRM);
			checkEq("AUTO", menu.getMenuLanguage(), "#825 CONFIRM #3: EN -> AUTO");
			checkEq(0, menu.getFocusedIndex(), "#825 focusedIndex stays 0 after CONFIRM #3");

			// Zero bytes changed on config_sys.json!
			check(Arrays.equals(sysBytesBefore, Files.readAllBytes(fx.sysConfigPath)),
					"#825: UI Language cycling NEVER modifies config_sys.json");

			// UP from 0 wraps to last row (rows.size()), DOWN wraps back to 0
			List<SettingRow> displayRows = sys.getActiveRows();
			check(!displayRows.isEmpty() && displayRows.get(0).id() == SettingId.DISPLAY_MODE,
					"Display tab row 0 is DISPLAY_MODE");
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
			checkEq(displayRows.size(), menu.getFocusedIndex(), "#825 UP from 0 wraps to rows.size()");
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			checkEq(0, menu.getFocusedIndex(), "#825 DOWN from rows.size() wraps back to 0");

			// DOWN from 0 advances to focusedIndex == 1 (DISPLAY_MODE), RIGHT steps DISPLAY_MODE, UP returns to 0!
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
			checkEq(1, menu.getFocusedIndex(), "#825 DOWN from 0 -> focusedIndex == 1 (DISPLAY_MODE)");
			DisplayMode dmBefore = fx.main.getPendingSystemConfig().effectiveDisplaymode(fx.config);
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			DisplayMode dmAfter = fx.main.getPendingSystemConfig().effectiveDisplaymode(fx.config);
			check(dmAfter != dmBefore, "#825 RIGHT at focusedIndex 1 steps DISPLAY_MODE (" + dmBefore + " -> " + dmAfter + ")");
			checkEq("AUTO", menu.getMenuLanguage(), "stepping DISPLAY_MODE does not alter menuLanguage");
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
			checkEq(0, menu.getFocusedIndex(), "#825 UP from 1 returns to focusedIndex == 0");

			// Switching to AUDIO / INPUT / PERFORMANCE keeps focusedIndex == 0 mapped to sys.getActiveRows().get(0)!
			for (Tab otherTab : new Tab[] { Tab.AUDIO, Tab.INPUT, Tab.PERFORMANCE }) {
				menu.selectSystemSettingsTab(otherTab);
				checkEq(0, menu.getFocusedIndex(), otherTab + " starts at focusedIndex == 0");
				List<SettingRow> tabRows = sys.getActiveRows();
				check(!tabRows.isEmpty(), otherTab + " has active rows");
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.UP);
				checkEq(tabRows.size() - 1, menu.getFocusedIndex(),
						"#825 " + otherTab + " has offset 0 (UP from 0 wraps to rows.size() - 1)");
				menu.handleNavAction(InGameMenuState.PrePlayNavAction.DOWN);
				checkEq(0, menu.getFocusedIndex(), otherTab + " wraps back to 0");
			}
			// Verify AUDIO tab focusedIndex 0 steps SYSTEM_VOLUME (sys.getActiveRows().get(0)), NOT menuLanguage!
			menu.selectSystemSettingsTab(Tab.AUDIO);
			checkEq(SettingId.SYSTEM_VOLUME, sys.getActiveRows().get(0).id(), "AUDIO row 0 is SYSTEM_VOLUME");
			float volBefore = fx.config.getAudioConfig().getSystemvolume();
			menu.handleNavAction(InGameMenuState.PrePlayNavAction.RIGHT);
			float volAfter = fx.config.getAudioConfig().getSystemvolume();
			check(Math.abs(volAfter - volBefore) > 0.001f, "#825 AUDIO focusedIndex 0 steps SYSTEM_VOLUME");
			checkEq("AUTO", menu.getMenuLanguage(), "AUDIO tab never mutates menuLanguage");

			passedSections++;
		} finally {
			deleteRecursively(tempDir);
		}
	}

	// ---- Fixtures & Helpers --------------------------------------------------------------------

	private static final class Wave4Fixture {
		final Path playersDir;
		final Path sysConfigPath;
		final Config config;
		final PlayerConfig playerConfig;
		final MainController main;
		final InGameMenuState menuState;
		final SystemSettingsController sys;
		final InGameMenuController menuController;
		final MusicSelector selector;
		final MusicResult result;
		final BMSPlayer player;
		final PlayerResource resource;

		Wave4Fixture(Path tempDir, String activePlayerId, String... extraPlayerIds) throws Exception {
			this.playersDir = Files.createDirectories(tempDir.resolve("players"));
			this.sysConfigPath = tempDir.resolve("config_sys.json");

			writePlayerProfile(playersDir, activePlayerId);
			for (String extra : extraPlayerIds) {
				writePlayerProfile(playersDir, extra);
			}

			this.config = new Config();
			this.config.setAudioConfig(new AudioConfig());
			this.config.setPlayerpath(playersDir.toString());
			this.config.setPlayername(activePlayerId);
			this.config.setDisplaymode(DisplayMode.WINDOW);
			this.config.setResolution(Resolution.HD);
			this.config.setMaxFramePerSecond(240);
			this.config.getAudioConfig().setDriver(AudioConfig.DriverType.OpenAL);

			this.playerConfig = PlayerConfig.readPlayerConfig(playersDir.toString(), activePlayerId, ControllerBackend.JINPUT);
			check(this.playerConfig != null, "fixture loaded activePlayer " + activePlayerId);

			this.main = allocate(MainController.class);
			this.menuState = new InGameMenuState();
			set(main, MainController.class, "config", config);
			set(main, MainController.class, "player", playerConfig);
			set(main, MainController.class, "inGameMenuState", menuState);
			set(main, MainController.class, "timer", new TimerManager());
			setSystemConfigPath(main, sysConfigPath);

			this.resource = allocate(PlayerResource.class);
			BMSModel model = new BMSModel();
			model.setMode(Mode.BEAT_7K);
			model.setAllTimeLine(new TimeLine[] { new TimeLine(0, 0, 8) });
			SongData song = new SongData();
			song.setSha256("wave4testsha256");
			song.setTitle("Wave 4 Test Song");
			set(resource, PlayerResource.class, "model", model);
			set(resource, PlayerResource.class, "songdata", song);
			set(resource, PlayerResource.class, "orgmode", Mode.BEAT_7K);
			set(resource, PlayerResource.class, "mode", BMSPlayerMode.PLAY);
			set(resource, PlayerResource.class, "config", config);
			set(resource, PlayerResource.class, "pconfig", playerConfig);
			set(main, MainController.class, "resource", resource);

			this.selector = allocate(MusicSelector.class);
			set(selector, MainState.class, "main", main);
			set(selector, MainState.class, "resource", resource);
			set(selector, MainState.class, "timer", new TimerManager());

			this.result = allocate(MusicResult.class);
			set(result, MainState.class, "main", main);
			set(result, MainState.class, "resource", resource);
			set(result, MainState.class, "timer", new TimerManager());

			this.player = allocate(BMSPlayer.class);
			set(player, MainState.class, "main", main);
			set(player, MainState.class, "resource", resource);
			set(player, MainState.class, "timer", new TimerManager());
			set(player, BMSPlayer.class, "model", model);
			set(player, BMSPlayer.class, "state", BMSPlayer.STATE_PLAY);

			set(main, MainController.class, "current", selector);

			this.sys = main.getSystemSettingsController();
			SkinHeader header = new SkinHeader();
			header.setPath(Path.of("skin/wave4-test.json"));
			header.setName("Wave4 Test Skin");
			header.setSkinType(SkinType.MUSIC_SELECT);
			SkinSettingsController skins = new SkinSettingsController(main, () -> List.of(header), i -> null);
			this.menuController = new InGameMenuController(main, skins);
			this.menuState.setModeChangeListener(menuController::onMenuModeChanged);
		}
	}

	private static long getInputBoundaryGeneration(BMSPlayerInputProcessor input) throws Exception {
		Method m = BMSPlayerInputProcessor.class.getDeclaredMethod("getInputBoundaryGenerationForTest");
		m.setAccessible(true);
		return (Long) m.invoke(input);
	}

	private static Graphics createStubGraphics(AtomicBoolean fullscreen, AtomicReference<Boolean> lastVsync) {
		return (Graphics) Proxy.newProxyInstance(
				Graphics.class.getClassLoader(),
				new Class<?>[] { Graphics.class },
				(proxy, method, args) -> {
					String name = method.getName();
					if ("isFullscreen".equals(name)) {
						return fullscreen.get();
					}
					if ("setVSync".equals(name) && args != null && args.length == 1) {
						lastVsync.set((Boolean) args[0]);
						return null;
					}
					if ("getWidth".equals(name)) return 1280;
					if ("getHeight".equals(name)) return 720;
					if ("getDeltaTime".equals(name)) return 1f / 60f;
					return defaultValue(method.getReturnType());
				});
	}

	private static Object createStubWindowModeController(
			AtomicBoolean fullscreen, AtomicBoolean failToggle, AtomicInteger toggleCalls) throws Exception {
		Class<?> controllerClass = Class.forName("bms.player.beatoraja.WindowModeController");
		Class<?> backendClass = Class.forName("bms.player.beatoraja.WindowModeController$Backend");
		Class<?> boundsClass = Class.forName("bms.player.beatoraja.WindowModeController$Bounds");
		Class<?> areaClass = Class.forName("bms.player.beatoraja.WindowModeController$Area");
		Class<?> insetsClass = Class.forName("bms.player.beatoraja.WindowModeController$Insets");

		Constructor<?> boundsCtor = boundsClass.getDeclaredConstructor(int.class, int.class, int.class, int.class);
		boundsCtor.setAccessible(true);
		Object defaultBounds = boundsCtor.newInstance(100, 100, 1280, 720);

		Constructor<?> insetsCtor = insetsClass.getDeclaredConstructor(int.class, int.class, int.class, int.class);
		insetsCtor.setAccessible(true);
		Object zeroInsets = insetsCtor.newInstance(0, 0, 0, 0);
		Object emptyAreas = java.lang.reflect.Array.newInstance(areaClass, 0);

		Object backendProxy = Proxy.newProxyInstance(
				backendClass.getClassLoader(),
				new Class<?>[] { backendClass },
				(proxy, method, args) -> switch (method.getName()) {
					case "fullscreen" -> fullscreen.get();
					case "bounds" -> defaultBounds;
					case "enterFullscreen" -> {
						toggleCalls.incrementAndGet();
						if (failToggle.get()) {
							yield false;
						}
						fullscreen.set(true);
						yield true;
					}
					case "windowed" -> {
						toggleCalls.incrementAndGet();
						if (failToggle.get()) {
							yield false;
						}
						fullscreen.set(false);
						yield true;
					}
					case "workAreas" -> emptyAreas;
					case "insets" -> zeroInsets;
					case "position" -> null;
					case "hasWindowPosition" -> false;
					default -> defaultValue(method.getReturnType());
				});

		Constructor<?> ctor = controllerClass.getDeclaredConstructor(backendClass, int.class, int.class);
		ctor.setAccessible(true);
		return ctor.newInstance(backendProxy, 1280, 720);
	}

	private static Object defaultValue(Class<?> type) {
		if (!type.isPrimitive()) return null;
		if (type == boolean.class) return false;
		if (type == byte.class) return (byte) 0;
		if (type == short.class) return (short) 0;
		if (type == char.class) return (char) 0;
		if (type == int.class) return 0;
		if (type == long.class) return 0L;
		if (type == float.class) return 0f;
		if (type == double.class) return 0d;
		return null;
	}

	private static Config readConfig(Path path) throws Exception {
		Method m = Config.class.getDeclaredMethod("read", Path.class, Charset.class);
		m.setAccessible(true);
		Config cfg = (Config) m.invoke(null, path, StandardCharsets.UTF_8);
		check(cfg != null, "Config.read(" + path + ") returned non-null");
		return cfg;
	}

	private static void setSystemConfigPath(MainController main, Path path) throws Exception {
		Method m = MainController.class.getDeclaredMethod("setSystemConfigPathForTest", Path.class);
		m.setAccessible(true);
		m.invoke(main, path);
	}

	private static void writePlayerProfile(Path playersDir, String id) throws IOException {
		Path dir = Files.createDirectories(playersDir.resolve(id));
		PlayerConfig pc = new PlayerConfig();
		pc.setId(id);
		pc.setName(id);
		boolean ok = PlayerConfig.writeWithResult(playersDir.toString(), pc);
		check(ok && Files.exists(dir.resolve("config_player.json")), "wrote player profile " + id);
	}

	private static void assertUnknownKeysPreserved(Path path, String ctx) throws IOException {
		String text = Files.readString(path, StandardCharsets.UTF_8);
		JsonValue root = new JsonReader().parse(text);
		check(root != null && root.isObject(), ctx + ": root is JSON object");
		checkEq("alpha", root.getString("customTop", null), ctx + ": customTop preserved");

		JsonValue fl = root.get("futureLauncher");
		check(fl != null && fl.isObject(), ctx + ": futureLauncher object preserved");
		checkEq(true, fl.getBoolean("flag", false), ctx + ": futureLauncher.flag preserved");
		JsonValue list = fl.get("list");
		check(list != null && list.isArray() && list.size == 3
				&& list.getInt(0) == 1 && list.getInt(1) == 2 && list.getInt(2) == 3,
				ctx + ": futureLauncher.list preserved");

		JsonValue audio = root.get("audio");
		check(audio != null && audio.isObject(), ctx + ": audio object preserved");
		checkEq(true, audio.getBoolean("normalizeVolume", false), ctx + ": audio.normalizeVolume preserved");
		JsonValue fa = audio.get("futureAudio");
		check(fa != null && fa.isObject(), ctx + ": audio.futureAudio preserved");
		check(Math.abs(fa.getDouble("gain", 0.0) - 0.75) < 1e-6, ctx + ": audio.futureAudio.gain preserved");
		JsonValue tags = fa.get("tags");
		check(tags != null && tags.isArray() && tags.size == 2
				&& "wasapi".equals(tags.getString(0)) && "custom".equals(tags.getString(1)),
				ctx + ": audio.futureAudio.tags preserved");
	}

	private static SettingRow findRow(List<SettingRow> rows, SettingId id) {
		for (SettingRow row : rows) {
			if (row.id() == id) {
				return row;
			}
		}
		throw new AssertionError("Missing SettingRow for " + id);
	}

	private static RootAction findRootAction(List<RootAction> actions, RootActionId id) {
		for (RootAction a : actions) {
			if (a.id() == id) {
				return a;
			}
		}
		return null;
	}

	private static void deleteRecursively(Path root) throws IOException {
		if (root == null || !Files.exists(root)) return;
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static void check(boolean condition, String msg) {
		if (!condition) {
			throw new AssertionError("Assertion failed: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError("Assertion failed: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}

	private static void checkFloat(float expected, float actual, String msg) {
		if (Math.abs(expected - actual) > 1e-4f) {
			throw new AssertionError("Assertion failed: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
