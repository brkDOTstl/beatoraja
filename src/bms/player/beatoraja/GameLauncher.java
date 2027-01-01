package bms.player.beatoraja;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.logging.ConsoleHandler;
import java.util.logging.ErrorManager;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import javax.swing.JOptionPane;

import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Input;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import com.badlogic.gdx.graphics.glutils.HdpiMode;

import bms.player.beatoraja.AudioConfig.DriverType;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.ir.IRConnectionManager;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.util.FrameLimiter;
import bms.player.beatoraja.song.SongDatabaseAccessor;
import bms.player.beatoraja.song.SongInformationAccessor;
import bms.player.beatoraja.song.SongLibV2DatabaseAccessor;
import bms.player.beatoraja.song.SongUtils;

/**
 * JavaFX-free game runtime entry point and shared static runtime services.
 * <p>
 * Keeps {@link DesktopLauncher} game launches ({@code --game}, {@code -s}, {@code -a}, {@code -p},
 * {@code -r1..-r4}, or a chart path) completely independent of {@code javafx.*} modules while
 * {@link MainLoader} remains as the ABI-compatible {@code javafx.application.Application} facade
 * for the built-in JavaFX configuration UI.
 */
public final class GameLauncher {

	private static final boolean ALLOWS_32BIT_JAVA = false;
	// Change to BATCHED after comparing songdata.db update performance on target environments.
	private static final SQLiteSongDatabaseAccessor.SongUpdaterType SONG_UPDATER_TYPE = SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED;

	static final String VSYNC_FOREGROUND_CAP_PROPERTY = "beatoraja.vsyncForegroundCap";
	/** ランチャーで中断した楽曲更新をゲームで続ける引数。後ろに SongUpdateTask の rebuildTime が付く。 / Continues an update the launcher stopped; followed by its rebuildTime. */
	public static final String CONTINUE_SONG_UPDATE = "--continue-song-update=";

	private static long continuedSongUpdate = -1;

	private static final Set<String> illegalSongs = new HashSet<>();

	private static Path bmsPath;

	private static DesktopLauncher.ScreenInfo launcherScreenInfo;

	private GameLauncher() {
	}

	record LaunchArgs(BMSPlayerMode mode, Path bmsPath, boolean gameRequested, boolean songUpdated, long continuedSongUpdate) {
		LaunchArgs(BMSPlayerMode mode, Path bmsPath, boolean gameRequested, boolean songUpdated) {
			this(mode, bmsPath, gameRequested, songUpdated, -1L);
		}

		boolean shouldLaunchGame() {
			return shouldLaunchGame(Files.exists(Config.configpath));
		}

		boolean shouldLaunchGame(boolean configExists) {
			return gameRequested || (configExists && (bmsPath != null || mode != null));
		}
	}

	static LaunchArgs parseArgs(String[] args) {
		BMSPlayerMode auto = null;
		Path chartPath = null;
		boolean gameRequested = false;
		boolean songUpdated = false;
		long continuedUpdate = -1L;
		if (args != null) {
			for (String s : args) {
				if ("--game".equals(s)) {
					gameRequested = true;
				} else if ("--song-updated".equals(s)) {
					songUpdated = true;
				}
				if (s.startsWith("-")) {
					if (s.startsWith(CONTINUE_SONG_UPDATE)) {
						try {
							continuedUpdate = Long.parseLong(s.substring(CONTINUE_SONG_UPDATE.length()));
						} catch (NumberFormatException e) {
							continuedUpdate = bms.player.beatoraja.song.SongUpdateTask.DIFFERENTIAL;
						}
					}
					if (s.equals("-a")) {
						auto = BMSPlayerMode.AUTOPLAY;
					}
					if (s.equals("-p")) {
						auto = BMSPlayerMode.PRACTICE;
					}
					if (s.equals("-r") || s.equals("-r1")) {
						auto = BMSPlayerMode.REPLAY_1;
					}
					if (s.equals("-r2")) {
						auto = BMSPlayerMode.REPLAY_2;
					}
					if (s.equals("-r3")) {
						auto = BMSPlayerMode.REPLAY_3;
					}
					if (s.equals("-r4")) {
						auto = BMSPlayerMode.REPLAY_4;
					}
					if (s.equals("-s")) {
						auto = BMSPlayerMode.PLAY;
					}
				} else {
					chartPath = Paths.get(s);
					if (auto == null) {
						auto = BMSPlayerMode.PLAY;
					}
				}
			}
		}
		return new LaunchArgs(auto, chartPath, gameRequested, songUpdated, continuedUpdate);
	}

	/**
	 * Executes the shared entry bootstrap without loading {@code javafx.*}.
	 *
	 * @return {@code true} if the game launch path was executed; {@code false} if the caller
	 *         should open the JavaFX configuration UI.
	 */
	static boolean launchFromEntry(String[] args) {
		bms.player.beatoraja.ir.IRProcessSupport.ensureParentClasspath(DesktopLauncher.class.getName(), args);
		DistributionDiagnostics.start(Boolean.getBoolean(DesktopLauncher.GAME_PROCESS) ? "game" : "launcher");

		if (!ALLOWS_32BIT_JAVA && !System.getProperty("os.arch").contains("64")) {
			JOptionPane.showMessageDialog(null, "This Application needs 64bit-Java.", "Error", JOptionPane.ERROR_MESSAGE);
			System.exit(1);
		}

		LaunchArgs parsed = parseArgs(args);
		continuedSongUpdate = parsed.continuedSongUpdate();
		if (parsed.bmsPath() != null) {
			bmsPath = parsed.bmsPath();
		}

		if (parsed.shouldLaunchGame()) {
			if (!Boolean.getBoolean(DesktopLauncher.GAME_PROCESS)) {
				try {
					System.exit(DesktopLauncher.startGame(args).waitFor());
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} catch (IOException e) {
					e.printStackTrace();
				}
				return true;
			}
			configureLogger();
			IRConnectionManager.getAllAvailableIRConnectionName();
			play(bmsPath, parsed.mode() == null ? BMSPlayerMode.PLAY : parsed.mode(), true, null, null,
					bmsPath != null || parsed.songUpdated());
			return true;
		}
		configureLogger();
		return false;
	}

	static void configureLogger() {
		Logger logger = Logger.getGlobal();
		try {
			AsyncLogHandler consoleHandler = new AsyncLogHandler(new ConsoleHandler());
			AsyncLogHandler fileHandler = new AsyncLogHandler(new FileHandler(Boolean.getBoolean(DesktopLauncher.GAME_PROCESS)
					? "beatoraja_log.xml" : "beatoraja_launcher_log.xml"));
			logger.setUseParentHandlers(false);
			logger.addHandler(consoleHandler);
			logger.addHandler(fileHandler);
			Runtime.getRuntime().addShutdownHook(new Thread(() -> closeLogHandlers(logger), "beatoraja-log-shutdown"));
		} catch (Throwable e) {
			e.printStackTrace();
		}
	}

	private static void closeLogHandlers(Logger logger) {
		for (Handler handler : logger.getHandlers()) {
			handler.close();
		}
	}

	public static void play(Path f, BMSPlayerMode auto, boolean forceExit, Config config, PlayerConfig player, boolean songUpdated) {
		if (config == null) {
			config = Config.read();
		}
		if (player == null) {
			player = PlayerConfig.readPlayerConfig(config.getPlayerpath(), config.getPlayername(), config.getControllerBackend());
		}

		SongDatabaseAccessor songdb;
		try {
			songdb = new SongDatabaseAccessorProvider().get(config, player.getId());
		} catch (ClassNotFoundException e) {
			e.printStackTrace();
			Logger.getGlobal().severe("楽曲データベース初期化中の例外:" + e.getMessage());
			return;
		}

		final MainController main;
		try (var irStartup = new IRStartup(player.getIrconfig())) {
			try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.IR_CHART_CHECK)) {
				timing.outcome(detectIllegalSongs(songdb, irStartup));
			}
			if (illegalSongs.size() > 0) {
				irStartup.close();
				closeSongDatabaseQuietly(songdb);
				String message = "This Application detects " + illegalSongs.size()
						+ " illegal BMS songs. Remove them, update song database and restart.";
				Logger.getGlobal().severe(message);
				if (!Boolean.getBoolean(DesktopLauncher.GAME_PROCESS))
					JOptionPane.showMessageDialog(null, message, "Error", JOptionPane.ERROR_MESSAGE);
				System.exit(1);
			}

			config.getControllerBackend().configure();
			if (config.getControllerBackend() == bms.player.beatoraja.input.controller.ControllerBackend.JINPUT) {
				bms.player.beatoraja.input.controller.JInputControllerManager.preloadAsyncIfEnabled();
			}
			player.selectControllerBackend(config.getControllerBackend());
			try {
				main = new MainController(f, config, player, auto, songUpdated, songdb, irStartup);
				main.continueSongUpdate(continuedSongUpdate);
			} catch (RuntimeException | Error e) {
				closeSongDatabaseQuietly(songdb);
				throw e;
			}
		}

		final boolean[] listenerDisposed = { false };
		try {
			Lwjgl3ApplicationConfiguration cfg = createApplicationConfiguration(config);
			FramePacingDiagnostics frames = FramePacingDiagnostics.createIfEnabled(config);
			Supplier<String> stateSupplier = () -> main.getCurrentState() != null ? main.getCurrentState().type.name() : "STARTUP";
			RenderHangWatchdog watchdog = RenderHangWatchdog.createIfEnabled(stateSupplier);
			try {
				ApplicationListener listener = new ApplicationListener() {

					public void resume() {
						main.resume();
					}

					public void resize(int width, int height) {
						main.resize(width, height);
					}

					public void render() {
						main.render();
					}

					public void pause() {
						main.pause();
					}

					public void dispose() {
						try {
							main.dispose();
						} finally {
							FrameLimiter.disposeAll();
						}
						listenerDisposed[0] = true;
						DistributionDiagnostics.event("game-dispose-complete");
					}

					public void create() {
						main.create();
						applyRuntimeVsyncForegroundFps(main.getConfig());
						DistributionDiagnostics.event("game-create-complete");
					}
				};
				Supplier<String> subStateSupplier = () -> main.getCurrentState() instanceof bms.player.beatoraja.play.BMSPlayer play
						? play.getPlaySubStateName() : "";
				listener = JfrFrameDiagnostics.wrap(listener, stateSupplier, subStateSupplier);
				listener = FramePacingDiagnostics.wrap(listener, frames, stateSupplier);
				listener = RenderHangWatchdog.wrap(listener, watchdog);
				new Lwjgl3GameApplication(listener, cfg) {
					@Override public Lwjgl3Input createInput(Lwjgl3Window window) { return new PollingLwjgl3Input(window, frames); }
				};
			} finally {
				FrameLimiter.disposeAll();
				if (watchdog != null) {
					watchdog.close();
				}
				main.disposeInput();
			}
			if (!listenerDisposed[0]) {
				main.closeIRConnections();
				main.shutdownDatabases(2000L);
			}
			if (forceExit) exitAfterDatabaseShutdown(main, 0, System::exit);
		} catch (Throwable e) {
			if (!listenerDisposed[0]) {
				main.closeIRConnections();
				main.shutdownDatabases(2000L);
			}
			e.printStackTrace();
			Logger.getGlobal().severe(e.getClass().getName() + " : " + e.getMessage());
			if (forceExit) exitAfterDatabaseShutdown(main, 1, System::exit);
		}
	}

	static Thread exitAfterDatabaseShutdown(MainController main, int exitCode, IntConsumer exitAction) {
		return exitAfterDatabaseShutdown(main.getDatabaseShutdownCoordinator(), exitCode, exitAction);
	}

	static Thread exitAfterDatabaseShutdown(MainController.DatabaseShutdownCoordinator coordinator, int exitCode,
			IntConsumer exitAction) {
		return coordinator.runWhenClosed(() -> exitAction.accept(exitCode));
	}

	static int effectiveForegroundFps(boolean vsync, int maxFramePerSecond, int refreshHz) {
		if ("legacy".equalsIgnoreCase(System.getProperty(VSYNC_FOREGROUND_CAP_PROPERTY))) {
			return maxFramePerSecond;
		}
		if (!vsync || maxFramePerSecond <= 0 || refreshHz <= 0) {
			return maxFramePerSecond;
		}
		return maxFramePerSecond < refreshHz ? maxFramePerSecond : 0;
	}

	static void applyRuntimeVsyncForegroundFps(Config config) {
		if (Gdx.graphics instanceof com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics graphics) {
			int refreshHz = GlfwWindowSupport.refreshRate(graphics);
			FrameLimiter.applyRuntimeFps(graphics,
					effectiveForegroundFps(config.isVsync(), config.getMaxFramePerSecond(), refreshHz));
		}
	}

	static Lwjgl3ApplicationConfiguration createApplicationConfiguration(Config config) {
		return createApplicationConfiguration(config, 0);
	}

	static Lwjgl3ApplicationConfiguration createApplicationConfiguration(Config config, int knownRefreshHz) {
		var cfg = new Lwjgl3ApplicationConfiguration();
		int width = config.getResolution().width;
		int height = config.getResolution().height;
		cfg.setWindowedMode(width, height);
		cfg.setDecorated(config.getDisplaymode() != Config.DisplayMode.BORDERLESS);
		int monitorRefreshHz = StartupMonitor.configure(cfg, config);
		int targetRefreshHz = monitorRefreshHz > 0 ? monitorRefreshHz : knownRefreshHz;
		cfg.useVsync(config.isVsync());
		FrameLimiter.configure(cfg, effectiveForegroundFps(config.isVsync(), config.getMaxFramePerSecond(), targetRefreshHz));
		cfg.setIdleFPS(Math.max(1, config.getMaxFramePerSecond()));
		cfg.setPauseWhenMinimized(false);
		cfg.setHdpiMode(HdpiMode.Logical);
		cfg.setTitle(MainController.getDisplayVersion());
		AudioConfig audio = config.getAudioConfig();
		int buffer = audio.getDriver() == DriverType.AudioDevice
				? Math.max(audio.getDeviceBufferSize() * 4, 4096) : audio.getDeviceBufferSize();
		cfg.setAudioConfig(audio.getDeviceSimultaneousSources(), buffer, 9);
		cfg.disableAudio(audio.getDriver() == DriverType.PortAudio);
		return cfg;
	}

	static Graphics.DisplayMode selectDisplayMode(Graphics.DisplayMode[] modes, int width, int height) {
		return Arrays.stream(modes).filter(m -> m.width == width && m.height == height)
				.max(Comparator.comparingInt((Graphics.DisplayMode m) -> m.refreshRate).thenComparingInt(m -> m.bitsPerPixel))
				.orElse(null);
	}

	public static Graphics.DisplayMode[] getAvailableDisplayMode() {
		return Arrays.stream(getLauncherScreenInfo().available).map(DesktopLauncher.ModeData::toDisplayMode)
				.toArray(Graphics.DisplayMode[]::new);
	}

	public static Graphics.DisplayMode getDesktopDisplayMode() {
		return getLauncherScreenInfo().desktop.toDisplayMode();
	}

	public static synchronized DesktopLauncher.ScreenInfo getLauncherScreenInfo() {
		if (launcherScreenInfo == null) {
			if (Boolean.getBoolean("java.awt.headless")) return launcherScreenInfo = fallbackScreenInfo();
			try {
				launcherScreenInfo = DesktopLauncher.queryScreenInfo();
				if (launcherScreenInfo == null || launcherScreenInfo.desktop == null || launcherScreenInfo.available == null
						|| launcherScreenInfo.available.length == 0) throw new IOException("Empty display-mode probe result");
			} catch (IOException | RuntimeException | InterruptedException error) {
				if (error instanceof InterruptedException) Thread.currentThread().interrupt();
				Logger.getGlobal().log(Level.WARNING, "Display-mode probe failed; using fallback resolution", error);
				launcherScreenInfo = fallbackScreenInfo();
			}
		}
		return launcherScreenInfo;
	}

	private static DesktopLauncher.ScreenInfo fallbackScreenInfo() {
		var info = new DesktopLauncher.ScreenInfo();
		info.desktop = new DesktopLauncher.ModeData(fallbackDisplayMode());
		info.available = new DesktopLauncher.ModeData[] { info.desktop };
		return info;
	}

	private static Graphics.DisplayMode fallbackDisplayMode() {
		return new Graphics.DisplayMode(1280, 720, 60, 32) { };
	}

	public static Path getBMSPath() {
		return bmsPath;
	}

	public static void putIllegalSong(String hash) {
		illegalSongs.add(hash);
	}

	public static String[] getIllegalSongs() {
		return illegalSongs.toArray(new String[illegalSongs.size()]);
	}

	public static int getIllegalSongCount() {
		return illegalSongs.size();
	}

	static void clearIllegalSongsForTest() {
		illegalSongs.clear();
	}

	private static StartupDiagnostics.Outcome detectIllegalSongs(SongDatabaseAccessor songdb, IRStartup irStartup) {
		illegalSongs.clear();

		Set<String> hashes = new LinkedHashSet<>();
		addIllegalSongHashes(hashes, SongUtils.illegalsongs);
		boolean failed = irStartup.collectIllegalSongs(candidates -> addIllegalSongHashes(hashes, candidates));

		if (hashes.isEmpty()) {
			return failed ? StartupDiagnostics.Outcome.FAILED : StartupDiagnostics.Outcome.OK;
		}
		SongData[] matches;
		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.IR_CHART_DB_LOOKUP)) {
			matches = songdb.getSongDatas(hashes.toArray(String[]::new));
			timing.outcome(StartupDiagnostics.Outcome.OK);
		}
		for (SongData song : matches) {
			if (song != null && song.getSha256() != null && song.getSha256().length() > 0) {
				putIllegalSong(song.getSha256());
			}
		}
		return failed ? StartupDiagnostics.Outcome.FAILED : StartupDiagnostics.Outcome.OK;
	}

	private static void addIllegalSongHashes(Set<String> hashes, String[] candidates) {
		if (candidates == null) {
			return;
		}
		for (String candidate : candidates) {
			if (candidate != null && candidate.length() == 64) {
				hashes.add(candidate);
			}
		}
	}

	/**
	 * Opens the appropriate {@link SongInformationAccessor} for {@code config} and {@code songdb}.
	 * When {@code songdb} is a {@link SongLibV2DatabaseAccessor}, returns a V2 accessor sharing its
	 * connection pool so {@code songinfo.db} is never opened or created.
	 */
	public static SongInformationAccessor openSongInformationAccessor(Config config, SongDatabaseAccessor songdb)
			throws ClassNotFoundException {
		if (config == null || !config.isUseSongInfo()) {
			return null;
		}
		if (songdb instanceof SongLibV2DatabaseAccessor v2) {
			return v2.createInformationAccessor();
		}
		return new SongInformationAccessor(config.getSonginfopath());
	}

	static class SongDatabaseAccessorProvider {

		private SongDatabaseAccessor songdb;

		private String songpath;

		private String reviewpath;

		private boolean scanSongArchives;

		private Config.SongArchiveExtractMode songArchiveExtractMode;

		private boolean useSongLibV2;

		private String songlibv2path;

		private boolean activeSongLibV2;

		public synchronized SongDatabaseAccessor get(Config config) throws ClassNotFoundException {
			return get(config, config.getPlayername());
		}

		public synchronized SongDatabaseAccessor get(Config config, String playername) throws ClassNotFoundException {
			String nextSongpath = config.getSongpath();
			String nextReviewpath = getSongReviewPath(config, playername);
			boolean nextUseV2 = config.isUseSongLibV2();
			String nextV2Path = config.getSonglibv2path();
			boolean nextV2Valid = nextUseV2 && SongLibV2DatabaseAccessor.isValidExistingDb(nextV2Path);
			if (songdb == null || !nextSongpath.equals(songpath) || !nextReviewpath.equals(reviewpath)
					|| config.isScanSongArchives() != scanSongArchives
					|| config.getSongArchiveExtractMode() != songArchiveExtractMode
					|| nextUseV2 != useSongLibV2
					|| !java.util.Objects.equals(nextV2Path, songlibv2path)
					|| nextV2Valid != activeSongLibV2) {
				Class.forName("org.sqlite.JDBC");
				SongDatabaseAccessor previous = songdb;
				SongDatabaseAccessor created;
				if (nextV2Valid) {
					created = new SongLibV2DatabaseAccessor(nextV2Path, config.getBmsroot(), nextReviewpath,
							config.isScanSongArchives(), config.getSongArchiveExtractMode());
				} else {
					if (nextUseV2 && nextV2Path != null && !nextV2Path.isBlank()) {
						Path candidate = null;
						try {
							candidate = Paths.get(nextV2Path);
						} catch (java.nio.file.InvalidPathException ignored) {
						}
						if (candidate != null && Files.exists(candidate)) {
							Logger.getGlobal().severe(
									"Configured songlib_v2.db is invalid or corrupt (preserving untouched; falling back to legacy songdata.db): "
											+ nextV2Path);
						} else {
							Logger.getGlobal().info(
									"Configured songlib_v2.db does not exist yet; falling back to legacy songdata.db: "
											+ nextV2Path);
						}
					}
					created = new SQLiteSongDatabaseAccessor(nextSongpath, config.getBmsroot(), nextReviewpath,
							SONG_UPDATER_TYPE, config.isScanSongArchives(), config.getSongArchiveExtractMode());
				}
				songdb = created;
				songpath = nextSongpath;
				reviewpath = nextReviewpath;
				scanSongArchives = config.isScanSongArchives();
				songArchiveExtractMode = config.getSongArchiveExtractMode();
				useSongLibV2 = nextUseV2;
				songlibv2path = nextV2Path;
				activeSongLibV2 = nextV2Valid;
				closeSongDatabaseQuietly(previous);
			}
			return songdb;
		}

		public synchronized void close() {
			SongDatabaseAccessor previous = songdb;
			songdb = null;
			songpath = null;
			reviewpath = null;
			useSongLibV2 = false;
			songlibv2path = null;
			activeSongLibV2 = false;
			closeSongDatabaseQuietly(previous);
		}

		private String getSongReviewPath(Config config, String playername) {
			return config.getPlayerpath() + File.separatorChar + playername + File.separatorChar + "songreview.db";
		}
	}

	static void closeSongDatabaseQuietly(SongDatabaseAccessor db) {
		if (db instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (Exception e) {
				Logger.getGlobal().warning("Failed to close SongDatabaseAccessor: " + e.getMessage());
			}
		}
	}

	/**
	 * Delegates log output to a background thread so caller threads do not wait for
	 * console or file I/O.
	 */
	private static final class AsyncLogHandler extends Handler {

		private static final int DEFAULT_CAPACITY = 8192;
		private static final long CLOSE_TIMEOUT_MILLIS = 5000;

		private final Handler delegate;
		private final BlockingQueue<LogRecord> queue;
		private final AtomicBoolean closed = new AtomicBoolean();
		private final AtomicLong droppedRecords = new AtomicLong();
		private final Thread worker;

		private volatile boolean running = true;

		private AsyncLogHandler(Handler delegate) {
			this(delegate, Integer.getInteger("beatoraja.log.async.queue.size", DEFAULT_CAPACITY));
		}

		private AsyncLogHandler(Handler delegate, int capacity) {
			this.delegate = delegate;
			queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
			setLevel(delegate.getLevel());
			setFilter(delegate.getFilter());
			worker = new Thread(this::processQueue, "beatoraja-async-log");
			worker.setDaemon(true);
			worker.start();
		}

		@Override
		public void publish(LogRecord record) {
			if (closed.get() || !isLoggable(record)) {
				return;
			}

			if (record instanceof Lwjgl3GameApplication.BeforeCleanupLogRecord) {
				publishToDelegate(record);
				delegate.flush();
				return;
			}

			if (queue.offer(record)) {
				return;
			}

			droppedRecords.incrementAndGet();
			if (record.getLevel().intValue() >= Level.SEVERE.intValue()) {
				queue.poll();
				queue.offer(record);
			}
		}

		@Override
		public void flush() {
			delegate.flush();
		}

		@Override
		public void close() {
			if (!closed.compareAndSet(false, true)) {
				return;
			}

			running = false;
			worker.interrupt();
			try {
				worker.join(CLOSE_TIMEOUT_MILLIS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}

			drainQueue();
			publishDroppedRecords();
			delegate.flush();
			delegate.close();
		}

		private void processQueue() {
			while (running || !queue.isEmpty()) {
				try {
					LogRecord record = queue.poll(1, TimeUnit.SECONDS);
					if (record != null) {
						publishToDelegate(record);
					}
				} catch (InterruptedException e) {
					if (!running) {
						break;
					}
				}
			}
			drainQueue();
		}

		private void drainQueue() {
			LogRecord record;
			while ((record = queue.poll()) != null) {
				publishToDelegate(record);
			}
		}

		private void publishToDelegate(LogRecord record) {
			try {
				delegate.publish(record);
			} catch (RuntimeException e) {
				reportError(e.getMessage(), e, ErrorManager.WRITE_FAILURE);
			}
		}

		private void publishDroppedRecords() {
			long dropped = droppedRecords.get();
			if (dropped == 0) {
				return;
			}

			LogRecord record = new LogRecord(Level.WARNING, "Async logger dropped " + dropped + " log records.");
			record.setLoggerName("global");
			publishToDelegate(record);
		}
	}
}
