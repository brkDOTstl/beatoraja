package bms.player.beatoraja;

import java.nio.file.Path;
import bms.player.beatoraja.tool.ToolSettings;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Logger;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import org.lwjgl.glfw.GLFW;

import com.badlogic.gdx.*;
import com.badlogic.gdx.graphics.*;
import com.badlogic.gdx.graphics.g2d.*;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.utils.*;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.AudioConfig.DriverType;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.MessageRenderer.Message;
import bms.player.beatoraja.audio.*;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.config.SkinConfiguration;
import bms.player.beatoraja.decide.MusicDecide;
import bms.player.beatoraja.external.*;
import bms.player.beatoraja.external.discord.DiscordListener;
import bms.player.beatoraja.external.discord.DiscordWebhook;
import bms.player.beatoraja.external.obs.ObsController;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import bms.player.beatoraja.ir.*;
import bms.player.beatoraja.menu.EscHoldTracker;
import bms.player.beatoraja.menu.HotkeyMenuController;
import bms.player.beatoraja.menu.HotkeyMenuOverlay;
import bms.player.beatoraja.menu.InGameMenuController;
import bms.player.beatoraja.menu.InGameMenuOverlay;
import bms.player.beatoraja.menu.InGameMenuState;
import bms.player.beatoraja.menu.MenuInputMode;
import bms.player.beatoraja.mod.ModHostContext;
import bms.player.beatoraja.mod.ModJarLoader;
import bms.player.beatoraja.mod.ModLifecycleListener;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.mod.ModRuntime;
import bms.player.beatoraja.mod.ModSelectBarHandler;
import bms.player.beatoraja.mod.ModSingleSongIrGate;
import bms.player.beatoraja.mod.PlaySkinLayoutMetrics;
import bms.player.beatoraja.menu.PendingSystemConfig;
import bms.player.beatoraja.menu.PerformanceHudMode;
import bms.player.beatoraja.menu.PlayerProfileSwitchHelper;
import bms.player.beatoraja.menu.SettingsResolver;
import bms.player.beatoraja.menu.SystemSettingsController;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinAdjustmentOverlay;
import bms.player.beatoraja.play.TargetProperty;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.PreviewMusicProcessor;
import bms.player.beatoraja.select.bar.TableBar;
import bms.player.beatoraja.skin.SkinLoader;
import bms.player.beatoraja.skin.SkinObject.SkinOffset;
import bms.player.beatoraja.skin.SkinProperty;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.skin.SystemFontFactory;
import bms.player.beatoraja.skin.FontRenderRetirement;
import bms.player.beatoraja.skin.property.StringPropertyFactory;
import bms.player.beatoraja.song.*;
import bms.player.beatoraja.stream.StreamController;
import bms.player.beatoraja.download.DownloadRequest;
import bms.player.beatoraja.download.DownloaderManifest;
import bms.player.beatoraja.download.SongDownloadService;

/**
 * アプリケーションのルートクラス
 *
 * @author exch
 */
public final class MainController {

	private static final String CLIENT_NAME = "beatoraja-e";
	private static final String VERSION_NUMBER = "0.9.0";
	private static final String VERSION = "beatoraja " + VERSION_NUMBER;
	private static final String DEFAULT_DISPLAY_VERSION = CLIENT_NAME + " " + VERSION_NUMBER;
	static final String DISPLAY_VERSION_MANIFEST_HEADER = "Beatoraja-Enhanced-Display-Version";
	private static final java.util.regex.Pattern VALID_DISPLAY_VERSION =
			java.util.regex.Pattern.compile("^beatoraja-e " + java.util.regex.Pattern.quote(VERSION_NUMBER) + "(?:_e[0-9]+)?$");
	private static final String DISPLAY_VERSION = resolveDisplayVersion();

	public static final boolean debug = false;
	public static final int debugTextXpos = 10;

	/**
	 * 起動時間
	 */
	private final long boottime = System.currentTimeMillis();
	private final Calendar cl = Calendar.getInstance();
	private long mouseMovedTime;

	private BMSPlayer bmsplayer;
	private SkinAdjustmentOverlay skinAdjustment;
	private InGameMenuState inGameMenuState = new InGameMenuState();
	private InGameMenuController inGameMenuController;
	public record ModPlayOutcomeSummary(
			String attemptKey,
			ModLifecycleListener.PlayOutcome outcome,
			boolean judgeSucceeded,
			boolean completed) {
	}

	private static final java.util.concurrent.atomic.AtomicLong PLAY_ATTEMPT_SEQ = new java.util.concurrent.atomic.AtomicLong(0L);
	private final ModRuntime modRuntime = new ModRuntime();
	private volatile long currentPlayAttemptId = 0L;
	private volatile Thread renderThread;
	private volatile boolean pendingModSongDbUpdate;
	private volatile boolean pendingModTablesReload;
	private volatile ModPlayIsolationPolicy lastPlayIsolationPolicy = ModPlayIsolationPolicy.NONE;
	private volatile ModPlayOutcomeSummary lastPlayOutcomeSummary;
	private PlaySkin cachedMetricsPlaySkin;
	private PlaySkinLayoutMetrics cachedPlaySkinMetrics;
	private InGameMenuOverlay inGameMenuOverlay;
	private HotkeyMenuController hotkeyMenuController;
	private HotkeyMenuOverlay hotkeyMenuOverlay;
	private PendingSystemConfig pendingSystemConfig;
	private SystemSettingsController systemSettingsController;
	private boolean hotkeyMenuOpen;
	private boolean persistentSkinDrawerActive;
	private InputProcessor inGameMenuInputDelegate;
	private Runnable inGameMenuRenderer;
	private Consumer<InGameMenuState.PrePlayNavAction> inGameMenuNavListener;
	private boolean inGameMenuAdjustMode;
	private String pendingPlayerSwitchId;
	private Path systemConfigPathOverride;
	private MusicDecide decide;
	private MusicSelector selector;
	private final PreviewMusicProcessor.GameSession previewSession = new PreviewMusicProcessor.GameSession();

	public PreviewMusicProcessor enterSongPreview() {
		return previewSession.enter(audio, config);
	}
	private MusicResult result;
	private CourseResult gresult;
	private KeyConfiguration keyconfig;
	private SkinConfiguration skinconfig;

	private AudioDriver audio;

	private PlayerResource resource;

	private BitmapFont systemfont;
	private MessageRenderer messageRenderer;

	private MainState current;
	
	private TimerManager timer;

	private Config config;
	private PlayerConfig player;
	private BMSPlayerMode auto;
	private boolean songUpdated;

	private final SongDatabaseAccessor songdb;

	private SongInformationAccessor infodb;

	private IRStatus[] ir;
	private final IRReviewSync reviewSync;
	private final IRFavoriteSync favoriteSync;
	private FavoriteReviewOverlay favoriteOverlay;

	private RivalDataAccessor rivals = new RivalDataAccessor();

	private RankingDataCache ircache = new RankingDataCache();

	private SpriteBatch sprite;
	private WindowModeController windowMode;
	/**
	 * 1曲プレイで指定したBMSファイル
	 */
	private Path bmsfile;

	private BMSPlayerInputProcessor input;
	/**
	 * FPSを描画するかどうか
	 */
	private boolean showfps;
	private PerformanceHudMode performanceHudMode = PerformanceHudMode.OFF;
	private float perfFrameEmaMs;
	private float perfWorstFrameMs;
	private float perfWindowWorstMs;
	private long perfWindowStartNanos;
	/**
	 * プレイデータアクセサ
	 */
	private PlayDataAccessor playdata;

	private SystemSoundManager sound;

	private Thread screenshot;

	/** 外部楽曲ダウンローダー。設定で有効にしていなければ null */
	private SongDownloadService download;
	/** 楽曲データベースへの書き込みを控える画面(決定、プレイ)かどうか。更新スレッドから読む。 / True on screens where song database writes are held; read by the updating thread. */
	private volatile boolean songWritesHeld;
	/** ダウンロード後に楽曲データベースへ登録するフォルダ（メインスレッドのみ） */
	private final Deque<String> downloadedFolders = new ArrayDeque<>();
	private MessageRenderer.Message downloadMessage;
	private String downloadMessageText;
	private long downloadMessageTime;
	
	private StreamController streamController;

	private final MemoryDiagnostics memoryDiagnostics = new MemoryDiagnostics();

	public static final int offsetCount = SkinProperty.OFFSET_MAX + 1;
	private final SkinOffset[] offset = new SkinOffset[offsetCount];

	private final Array<MainStateListener> stateListener = new Array<MainStateListener>();
	private ObsController obs;

	public MainController(Path f, Config config, PlayerConfig player, BMSPlayerMode auto, boolean songUpdated,
			SongDatabaseAccessor songdb) {
		this(f, config, player, auto, songUpdated, songdb, null);
	}

	MainController(Path f, Config config, PlayerConfig player, BMSPlayerMode auto, boolean songUpdated,
			SongDatabaseAccessor songdb, IRStartup externalStartup) {
		this.auto = auto;
		this.config = config;
		this.songUpdated = songUpdated;
		this.songdb = songdb;

		for(int i = 0;i < offset.length;i++) {
			offset[i] = new SkinOffset();
		}

		if (externalStartup != null && player == null) {
			throw new IllegalArgumentException("player must not be null when externalStartup is provided");
		}
		if(player == null) {
			player = PlayerConfig.readPlayerConfig(config.getPlayerpath(), config.getPlayername(), config.getControllerBackend());
		}
		player.selectControllerBackend(config.getControllerBackend());
		this.player = player;
		this.inGameMenuState.setModeChangeListener(this::onInGameMenuModeChanged);

		this.bmsfile = f;

		if (config.isEnableIpfs()) {
			Path ipfspath = Paths.get("ipfs").toAbsolutePath();
			if (!ipfspath.toFile().exists())
				ipfspath.toFile().mkdirs();
			List<String> roots = new ArrayList<>(Arrays.asList(getConfig().getBmsroot()));
			if (ipfspath.toFile().exists() && !roots.contains(ipfspath.toString())) {
				roots.add(ipfspath.toString());
				getConfig().setBmsroot(roots.toArray(new String[roots.size()]));
			}
		}
		try {
			Class.forName("org.sqlite.JDBC");
			infodb = GameLauncher.openSongInformationAccessor(config, songdb);
		} catch (ClassNotFoundException e) {
			e.printStackTrace();
		}

		playdata = new PlayDataAccessor(config);

		if (externalStartup != null) {
			ir = externalStartup.login();
		} else {
			try (var irStartup = new IRStartup(player.getIrconfig())) {
				ir = irStartup.login();
			}
		}

		IRReviewSync createdReviewSync = null;
		IRFavoriteSync createdFavoriteSync = null;
		boolean constructed = false;
		try {
			createdReviewSync = IRReviewSync.forPrimary(player.getIrconfig(), ir);
			createdFavoriteSync = IRFavoriteSync.forPrimary(player.getIrconfig(), ir, songdb);

			rivals.update(this);

			switch(config.getAudioConfig().getDriver()) {
			case PortAudio:
					try {
						audio = new PortAudioDriver(config);
					} catch(Throwable e) {
						e.printStackTrace();
						Logger.getGlobal().severe("PortAudioの初期化に失敗しました : " + PortAudioDriver.getUnavailableMessage(e));
						config.getAudioConfig().setDriver(DriverType.OpenAL);
					}
				break;
			}

			timer = new TimerManager();
			sound = new SystemSoundManager(this);

			if(config.isUseDiscordRPC()) {
				stateListener.add(new DiscordListener());
			}
			if (config.isUseObsWs()) {
				try {
					obs = new ObsController(config);
					stateListener.add(obs);
					obs.start();
				} catch (RuntimeException unavailable) {
					Logger.getGlobal().warning("OBS: could not initialize connection");
				}
			}
			constructed = true;
		} finally {
			if (!constructed) {
				if (createdReviewSync != null) createdReviewSync.close();
				if (createdFavoriteSync != null) createdFavoriteSync.close();
				rivals.close();
				closeIRConnections();
				if (infodb != null) infodb.close();
			}
		}
		reviewSync = createdReviewSync;
		favoriteSync = createdFavoriteSync;
	}

	public SkinOffset getOffset(int index) {
		return offset[index];
	}

	public SongDatabaseAccessor getSongDatabase() {
		return songdb;
	}

	public SongInformationAccessor getInfoDatabase() {
		return infodb;
	}

	public PlayDataAccessor getPlayDataAccessor() {
		return playdata;
	}
	
	public RivalDataAccessor getRivalDataAccessor() {
		return rivals;
	}
	
	public RankingDataCache getRankingDataCache() {
		return ircache;
	}

	public SpriteBatch getSpriteBatch() {
		return sprite;
	}

	public PlayerResource getPlayerResource() {
		return resource;
	}

	public Config getConfig() {
		return config;
	}

	public boolean isShowfps() {
		return showfps || getPerformanceHudMode().isVisible();
	}

	public void setShowfps(boolean enabled) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("performance hud")) return;
		if (enabled) {
			final PerformanceHudMode cur = getPerformanceHudMode();
			setPerformanceHudMode(cur == PerformanceHudMode.OFF ? PerformanceHudMode.FPS : cur);
		} else {
			setPerformanceHudMode(PerformanceHudMode.OFF);
		}
	}

	public PerformanceHudMode getPerformanceHudMode() {
		if (performanceHudMode == null) {
			return showfps ? PerformanceHudMode.FPS : PerformanceHudMode.OFF;
		}
		if (showfps && performanceHudMode == PerformanceHudMode.OFF) {
			return PerformanceHudMode.FPS;
		}
		return performanceHudMode;
	}

	public void setPerformanceHudMode(PerformanceHudMode mode) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("performance hud")) return;
		final PerformanceHudMode next = mode != null ? mode : PerformanceHudMode.OFF;
		this.performanceHudMode = next;
		this.showfps = next.isVisible();
		if (next != PerformanceHudMode.DETAILED) {
			this.perfFrameEmaMs = 0f;
			this.perfWorstFrameMs = 0f;
			this.perfWindowWorstMs = 0f;
			this.perfWindowStartNanos = 0L;
		}
	}

	public boolean isInActivePlay() {
		return current instanceof BMSPlayer bp && bp.getState() == BMSPlayer.STATE_PLAY;
	}

	public boolean canApplyLiveDisplayModeToggle() {
		return Gdx.graphics != null && windowMode != null;
	}

	public String applyVsyncLive(boolean enabled) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("vsync change")) {
			return "预览模式下禁止修改系统设置";
		}
		if (config == null) {
			return "系统配置未就绪";
		}
		final boolean prev = config.isVsync();
		config.setVsync(enabled);
		if (Gdx.graphics != null) {
			Gdx.graphics.setVSync(enabled);
			GameLauncher.applyRuntimeVsyncForegroundFps(config);
		}
		final String err = persistSystemConfigWithResult();
		if (err != null) {
			config.setVsync(prev);
			if (Gdx.graphics != null) {
				Gdx.graphics.setVSync(prev);
				GameLauncher.applyRuntimeVsyncForegroundFps(config);
			}
		}
		return err;
	}

	public String applyMaxFpsLive(int maxFps) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("max fps change")) {
			return "预览模式下禁止修改系统设置";
		}
		if (config == null) {
			return "系统配置未就绪";
		}
		final int prev = config.getMaxFramePerSecond();
		final int clamped = Math.max(Config.MAX_FPS_MIN, Math.min(Config.MAX_FPS_MAX, maxFps));
		config.setMaxFramePerSecond(clamped);
		GameLauncher.applyRuntimeVsyncForegroundFps(config);
		final String err = persistSystemConfigWithResult();
		if (err != null) {
			config.setMaxFramePerSecond(prev);
			GameLauncher.applyRuntimeVsyncForegroundFps(config);
		}
		return err;
	}

	/**
	 * Safely toggles between {@link Config.DisplayMode#WINDOW} and {@link Config.DisplayMode#FULLSCREEN}
	 * outside active play, verifying the resulting GLFW fullscreen state before mutating or saving {@link #config}.
	 */
	public String applyLiveDisplayModeToggle(Config.DisplayMode targetMode) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("display mode change")) {
			return "预览模式下禁止修改系统设置";
		}
		if (config == null) {
			return "系统配置未就绪";
		}
		if (targetMode != Config.DisplayMode.WINDOW && targetMode != Config.DisplayMode.FULLSCREEN) {
			return "仅支持窗口与全屏之间的即时切换";
		}
		if (config.getDisplaymode() == Config.DisplayMode.BORDERLESS) {
			return "无边框模式不支持即时切换，请重启生效";
		}
		if (isInActivePlay()) {
			return "游玩中不可即时切换显示模式";
		}
		if (Gdx.graphics == null || windowMode == null) {
			return "图形窗口尚未就绪";
		}
		final boolean wantFullscreen = (targetMode == Config.DisplayMode.FULLSCREEN);
		final Config.DisplayMode prevMode = config.getDisplaymode();
		if (Gdx.graphics.isFullscreen() == wantFullscreen) {
			config.setDisplaymode(targetMode);
			final String err = persistSystemConfigWithResult();
			if (err != null) {
				config.setDisplaymode(prevMode);
			}
			return err;
		}
		windowMode.toggle();
		if (Gdx.graphics.isFullscreen() != wantFullscreen) {
			return "切换显示模式失败，已保持当前窗口状态";
		}
		config.setDisplaymode(targetMode);
		GameLauncher.applyRuntimeVsyncForegroundFps(config);
		final String err = persistSystemConfigWithResult();
		if (err != null) {
			windowMode.toggle();
			final Config.DisplayMode actual = Gdx.graphics.isFullscreen()
					? Config.DisplayMode.FULLSCREEN : Config.DisplayMode.WINDOW;
			config.setDisplaymode(actual);
			GameLauncher.applyRuntimeVsyncForegroundFps(config);
		}
		return err;
	}

	public void toggleScreenMode() {
		if (windowMode != null && windowMode.toggle()) {
			final Config.DisplayMode actual = Gdx.graphics.isFullscreen()
					? Config.DisplayMode.FULLSCREEN : Config.DisplayMode.WINDOW;
			config.setDisplaymode(actual);
			GameLauncher.applyRuntimeVsyncForegroundFps(config);
		}
	}

	public void toggleVsync() {
		if (Gdx.graphics == null) return;
		boolean enabled = !config.isVsync();
		Gdx.graphics.setVSync(enabled);
		config.setVsync(enabled);
		GameLauncher.applyRuntimeVsyncForegroundFps(config);
	}

	public PlayerConfig getPlayerConfig() {
		return player;
	}

	public ModRuntime getModRuntime() {
		return modRuntime;
	}

	public long beginNewPlayAttempt() {
		final long next = PLAY_ATTEMPT_SEQ.incrementAndGet();
		currentPlayAttemptId = next;
		return next;
	}

	public long getCurrentPlayAttemptId() {
		return currentPlayAttemptId;
	}

	public ModPlayIsolationPolicy resolvePlayIsolationPolicy() {
		beginNewPlayAttempt();
		final ModPlayIsolationPolicy policy = modRuntime != null
				? modRuntime.getActivePlayIsolationPolicy()
				: ModPlayIsolationPolicy.NONE;
		lastPlayIsolationPolicy = policy;
		lastPlayOutcomeSummary = null;
		return policy;
	}

	public ModPlayIsolationPolicy getLastPlayIsolationPolicy() {
		final ModPlayIsolationPolicy p = lastPlayIsolationPolicy;
		return p != null ? p : ModPlayIsolationPolicy.NONE;
	}

	public void recordPlayOutcomeSummary(ModPlayOutcomeSummary summary) {
		this.lastPlayOutcomeSummary = summary;
	}

	public ModPlayOutcomeSummary getLastPlayOutcomeSummary() {
		return lastPlayOutcomeSummary;
	}

	public boolean isConfigWritebackIsolated() {
		if (modRuntime != null && modRuntime.isConfigWritebackIsolated()) {
			return true;
		}
		if (current instanceof BMSPlayer play && play.getModPlayIsolationPolicy().isolatesConfigWriteback()) {
			return true;
		}
		return current instanceof MusicResult res && res.getModPlayIsolationPolicy().isolatesConfigWriteback();
	}

	public void changeState(MainStateType state) {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("state change")) return;
		final long transitionStart = config.isMemoryDiagnostics() ? System.nanoTime() : 0;
		final MainStateType previousType = current != null ? current.type : null;
		final MainStateType requestedState = state;
		state = playableState(state, resource);
		if (requestedState == MainStateType.PLAY && state != MainStateType.PLAY && modRuntime != null) {
			modRuntime.notifyChartLoadFailed("CHART_UNPLAYABLE");
		}
		// プレイ画面の読み込みが始まる前に止める。 / Held before the play screen starts loading.
		songWritesHeld = state == MainStateType.DECIDE || state == MainStateType.PLAY;
		final MainState newState = switch (state) {
			case MUSICSELECT -> {
				if (this.bmsfile != null) {
					exit();
				}
				yield selector;
			}
			case DECIDE -> decide;
			case PLAY -> {
				if (bmsplayer != null) {
					bmsplayer.dispose();
				}
				bmsplayer = new BMSPlayer(this, resource);
				yield bmsplayer;
			}
			case RESULT -> result;
			case COURSERESULT  -> gresult;
			case CONFIG -> keyconfig;
			case SKINCONFIG -> skinconfig;
		};

		final boolean stateChanged = newState != null && current != newState;
		if (stateChanged) {
			final Object jfrTransition = JfrFrameDiagnostics.beginPhase(
					previousType != null ? previousType.name() : "STARTUP",
					"state_transition",
					state.name());
			try {
				if (modRuntime != null) {
					modRuntime.cancelShortTextInput(null);
				}
				if (state == MainStateType.MUSICSELECT) {
					lastPlayIsolationPolicy = ModPlayIsolationPolicy.NONE;
					lastPlayOutcomeSummary = null;
				}
				bms.player.beatoraja.skin.lua.LuaCallDiagnostics.stateChanging();
				finishSkinAdjustment(false);
				hotkeyMenuOpen = false;
				if (hotkeyMenuController != null) hotkeyMenuController.clearHint();
				if (inGameMenuState != null) {
					inGameMenuState.onStateChanged();
				}
				if (input != null) {
					input.setLiveMenuInput(false);
					input.setReplaySpeedKeysActive(false);
				}
				if(current != null) {
					current.shutdown();
					current.setSkin(null);
				}
				var keyboard = input.getKeyBoardInputProcesseor();
				keyboard.setShortcutContext(player, state, false);
				newState.create();
				if (state == MainStateType.PLAY) {
					var mode = resource.getPlayMode().mode;
					if (mode == BMSPlayerMode.Mode.PLAY || mode == BMSPlayerMode.Mode.PRACTICE)
						keyboard.setShortcutContext(player, state, true);
				}
				if(newState.getSkin() != null) {
					newState.getSkin().prepare(newState);
				}
				current = newState;
				timer.setMainState(newState);
				current.prepare();
				updateMainStateListener(0);
				if (persistentSkinDrawerActive && inGameMenuOverlay != null) {
					inGameMenuOverlay.onPersistentSkinStageChanged();
				}
				if (modRuntime != null) {
					modRuntime.notifyStateChanged(previousType, current.type, current);
				}
			} finally {
				JfrFrameDiagnostics.endPhase(jfrTransition);
			}
		}
		updateInputProcessor();
		if (stateChanged) memoryDiagnostics.transitionComplete(this, current.type.name(), transitionStart);
	}

	/**
	 * 譜面を読み直せなかったとき(プレイ中にファイルが消えた・移動した)は、プレイ画面ではなく選曲画面へ行く。
	 * Goes to music selection when the chart could not be reloaded, e.g. its file was removed or moved during play.
	 */
	MainStateType playableState(MainStateType state, PlayerResource resource) {
		if (state != MainStateType.PLAY) return state;
		final String problem = unplayableReason(resource);
		if (problem == null) return state;
		Logger.getGlobal().warning("選曲画面に戻ります : " + problem);
		if (messageRenderer != null) {
			messageRenderer.addMessage(problem, 5000, Color.RED, 0);
		}
		resource.getPlayerConfig().setGauge(resource.getOrgGaugeOption());
		return MainStateType.MUSICSELECT;
	}

	private static String unplayableReason(PlayerResource resource) {
		final BMSModel model = resource.getBMSModel();
		if (model == null) return "譜面ファイルを読み込めませんでした";
		// bmson の popn-5k など、プレイスキンの種類が無いモード。 / Modes without any play skin type, e.g. bmson popn-5k.
		if (SkinType.getPlaySkinType(model.getMode(), false) == null) {
			return "この譜面のキーモードには対応していません : " + model.getMode();
		}
		// 途中で終わったコースのリプレイには、残りの曲の分が無い。 / A replay of a failed course has nothing for its remaining songs.
		if (resource.getPlayMode() != null && resource.getPlayMode().mode == BMSPlayerMode.Mode.REPLAY
				&& resource.getCourseBMSModels() != null && resource.getCourseReplay().length > 0
				&& resource.getCurrentCourseReplay() == null) {
			return "コースリプレイはここまでです";
		}
		return null;
	}

	private void updateInputProcessor() {
		if (Gdx.input == null) {
			return;
		}
		if (modRuntime != null && modRuntime.isShortTextInputActive()) {
			Gdx.input.setInputProcessor(modRuntime.getShortTextInputProcessor());
		} else if (favoriteOverlay != null) {
			Gdx.input.setInputProcessor(favoriteOverlay.stage());
		} else if (skinAdjustment != null) {
			Gdx.input.setInputProcessor(skinAdjustment.stage());
		} else if (inGameMenuState != null && inGameMenuState.isLivePlayMenu() && inGameMenuInputDelegate != null && input != null) {
			final InGameMenuState menuState = inGameMenuState;
			final InputProcessor liveFilter = new InGameMenuState.LivePlayMenuInputFilter(
					inGameMenuInputDelegate,
					input,
					menuState::isLivePlayMenu,
					input::isReplaySpeedKeysActive);
			if (current != null && current.getStage() != null) {
				Gdx.input.setInputProcessor(new InputMultiplexer(liveFilter, input.getSkinMouseInput(), current.getStage(), input.getKeyBoardInputProcesseor()));
			} else {
				Gdx.input.setInputProcessor(new InputMultiplexer(liveFilter, input.getSkinMouseInput(), input.getKeyBoardInputProcesseor()));
			}
		} else if (inGameMenuState != null && inGameMenuState.isModalMenu() && inGameMenuInputDelegate != null && input != null) {
			Gdx.input.setInputProcessor(new InputMultiplexer(inGameMenuInputDelegate, input.getKeyBoardInputProcesseor()));
		} else if (hotkeyMenuOpen && hotkeyMenuOverlay != null && input != null) {
			if (isHotkeyMenuLivePlay()) {
				final InputProcessor liveFilter = new InGameMenuState.LivePlayMenuInputFilter(
						hotkeyMenuOverlay.stage(),
						input,
						this::isHotkeyMenuLivePlay,
						input::isReplaySpeedKeysActive);
				if (current != null && current.getStage() != null) {
					Gdx.input.setInputProcessor(new InputMultiplexer(liveFilter, input.getSkinMouseInput(), current.getStage(), input.getKeyBoardInputProcesseor()));
				} else {
					Gdx.input.setInputProcessor(new InputMultiplexer(liveFilter, input.getSkinMouseInput(), input.getKeyBoardInputProcesseor()));
				}
			} else {
				Gdx.input.setInputProcessor(new InputMultiplexer(hotkeyMenuOverlay.stage(), input.getKeyBoardInputProcesseor()));
			}
		} else if (persistentSkinDrawerActive && inGameMenuOverlay != null && input != null) {
			final InputProcessor drawerFilter = inGameMenuOverlay.createPersistentSkinDrawerInputFilter(
					input,
					this::isPersistentSkinDrawerVisibleOnCurrentState,
					() -> current instanceof BMSPlayer play && play.getState() == BMSPlayer.STATE_PLAY,
					input::isReplaySpeedKeysActive,
					this::consumeEscAfterModalClose);
			if (current != null && current.getStage() != null) {
				Gdx.input.setInputProcessor(new InputMultiplexer(drawerFilter, input.getSkinMouseInput(), current.getStage(), input.getKeyBoardInputProcesseor()));
			} else {
				Gdx.input.setInputProcessor(new InputMultiplexer(drawerFilter, input.getSkinMouseInput(), input.getKeyBoardInputProcesseor()));
			}
		} else if (current != null && current.getStage() != null) {
			Gdx.input.setInputProcessor(new InputMultiplexer(input.getSkinMouseInput(), current.getStage(), input.getKeyBoardInputProcesseor()));
		} else if (input != null) {
			Gdx.input.setInputProcessor(new InputMultiplexer(input.getSkinMouseInput(), input.getKeyBoardInputProcesseor()));
		}
	}

	private void onInGameMenuModeChanged(MenuInputMode nextMode) {
		if (nextMode != null && nextMode.isOpen() && hotkeyMenuOpen) {
			hotkeyMenuOpen = false;
		}
		if (input != null) {
			if (nextMode == MenuInputMode.LIVE_PLAY_MENU || isHotkeyMenuLivePlay()) {
				// Non-disruptive live-play mode: NEVER call input.setOverlayInput(true) here.
				input.setLiveMenuInput(true);
			} else {
				input.setLiveMenuInput(false);
			}
		}
		if (nextMode.isOpen()) {
			if (Gdx.input != null && Gdx.input.isCursorCatched()) {
				Gdx.input.setCursorCatched(false);
			}
		} else {
			mouseMovedTime = System.currentTimeMillis();
			if (current instanceof BMSPlayer play) {
				play.onInGameMenuClosed();
			}
		}
		if (inGameMenuController != null) {
			inGameMenuController.onMenuModeChanged(nextMode);
		}
		updateInputProcessor();
	}

	private void consumeEscAfterModalClose() {
		if (input != null) {
			input.consumeEscapeTapThisFrame();
			input.isControlKeyPressed(ControlKeys.ESCAPE);
		}
		if (current instanceof BMSPlayer play) {
			play.suppressInGameMenuEscHold();
		}
	}

	private boolean isAnyTextInputActive() {
		if (modRuntime != null && modRuntime.isShortTextInputActive()) {
			return true;
		}
		if (inGameMenuState != null && inGameMenuState.isTextInputActive()) {
			return true;
		}
		if (isPersistentSkinDrawerNumericEditingActive()) {
			return true;
		}
		if (current != null && current.getSkin() != null && current.getSkin().isTextInputActive()) {
			return true;
		}
		return current != null && current.getStage() != null && current.getStage().getKeyboardFocus() != null;
	}

	private Mode activeInGameMenuMode() {
		if (current instanceof BMSPlayer play && play.getMode() != null) {
			return play.getMode();
		}
		if (resource != null && resource.getBMSModel() != null && resource.getBMSModel().getMode() != null) {
			return resource.getBMSModel().getMode();
		}
		return Mode.BEAT_7K;
	}

	private InGameMenuState.EscLayerResult resolveInGameMenuEsc(Runnable openAction) {
		final boolean hasSelectClickPanel = current instanceof MusicSelector select && select.getClickPanel() != 0;
		if (!isAnyTextInputActive()
				&& favoriteOverlay == null
				&& skinAdjustment == null
				&& !hasSelectClickPanel
				&& hotkeyMenuOpen) {
			closeHotkeyMenu();
			return InGameMenuState.EscLayerResult.CLOSED_MENU;
		}
		if (!isAnyTextInputActive()
				&& favoriteOverlay == null
				&& skinAdjustment == null
				&& !hasSelectClickPanel
				&& inGameMenuState != null
				&& inGameMenuState.isOpen()
				&& inGameMenuOverlay != null
				&& inGameMenuOverlay.consumeTransientEscape()) {
			return InGameMenuState.EscLayerResult.NONE;
		}
		if (!isAnyTextInputActive()
				&& favoriteOverlay == null
				&& skinAdjustment == null
				&& !hasSelectClickPanel
				&& inGameMenuState != null
				&& inGameMenuState.isOpen()
				&& inGameMenuAdjustMode
				&& inGameMenuNavListener != null) {
			inGameMenuNavListener.accept(InGameMenuState.PrePlayNavAction.BACK);
			return InGameMenuState.EscLayerResult.NONE;
		}
		if (!isAnyTextInputActive()
				&& favoriteOverlay == null
				&& skinAdjustment == null
				&& !hasSelectClickPanel
				&& isPersistentSkinDrawerVisibleOnCurrentState()
				&& inGameMenuOverlay != null
				&& inGameMenuOverlay.consumePersistentSkinDrawerEscape()) {
			consumeEscAfterModalClose();
			return InGameMenuState.EscLayerResult.NONE;
		}
		return getInGameMenuState().resolveEscPress(
				isAnyTextInputActive(),
				favoriteOverlay != null,
				skinAdjustment != null,
				hasSelectClickPanel,
				this::closeFavoriteReview,
				() -> finishSkinAdjustment(false),
				() -> {
					if (current instanceof MusicSelector select) {
						select.closePanel();
					}
				},
				openAction);
	}

	public InGameMenuState getInGameMenuState() {
		if (inGameMenuState == null) {
			inGameMenuState = new InGameMenuState();
			inGameMenuState.setModeChangeListener(this::onInGameMenuModeChanged);
		}
		return inGameMenuState;
	}

	public InGameMenuController getInGameMenuController() {
		if (inGameMenuController == null) {
			inGameMenuController = new InGameMenuController(this);
		}
		return inGameMenuController;
	}

	public HotkeyMenuController getHotkeyMenuController() {
		if (hotkeyMenuController == null) {
			hotkeyMenuController = new HotkeyMenuController(this);
		}
		return hotkeyMenuController;
	}

	public PendingSystemConfig getPendingSystemConfig() {
		if (pendingSystemConfig == null) {
			pendingSystemConfig = new PendingSystemConfig();
		}
		return pendingSystemConfig;
	}

	public SystemSettingsController getSystemSettingsController() {
		if (systemSettingsController == null) {
			systemSettingsController = new SystemSettingsController(this);
		}
		return systemSettingsController;
	}

	public boolean isHotkeyMenuOpen() {
		return hotkeyMenuOpen;
	}

	/**
	 * Attaches the {@link InGameMenuOverlay} host used to render standalone persistent overlays
	 * (such as the cross-stage skin edit drawer) when the modal/live ESC menu is closed.
	 */
	public void attachInGameMenuOverlay(InGameMenuOverlay overlay) {
		this.inGameMenuOverlay = overlay;
	}

	public boolean hasPersistentSkinDrawerHost() {
		return inGameMenuOverlay != null;
	}

	public boolean isPersistentSkinDrawerActive() {
		return persistentSkinDrawerActive;
	}

	public boolean isPersistentSkinDrawerVisibleOnCurrentState() {
		return persistentSkinDrawerActive
				&& current != null
				&& current.canSwitchSkinFromMenu()
				&& favoriteOverlay == null
				&& skinAdjustment == null
				&& (modRuntime == null || !modRuntime.isShortTextInputActive())
				&& !hotkeyMenuOpen
				&& (inGameMenuState == null || !inGameMenuState.isOpen());
	}

	/**
	 * True strictly while the standalone persistent skin edit drawer is visible on the active screen
	 * AND a drawer numeric input field is currently capturing digits.
	 */
	public boolean isPersistentSkinDrawerNumericEditingActive() {
		return isPersistentSkinDrawerVisibleOnCurrentState()
				&& inGameMenuOverlay != null
				&& inGameMenuOverlay.isPersistentSkinDrawerNumericEditing();
	}

	public void setPersistentSkinDrawerActive(boolean active) {
		if (active) {
			final boolean alreadyActive = persistentSkinDrawerActive;
			// Set before closing ESC menu so InGameMenuController keeps live skin drafts intact.
			persistentSkinDrawerActive = true;
			if (hotkeyMenuOpen) {
				closeHotkeyMenu();
			}
			if (inGameMenuState != null && inGameMenuState.isOpen()) {
				inGameMenuState.close();
			}
			if (inGameMenuOverlay != null) {
				inGameMenuOverlay.onPersistentSkinDrawerActivated(alreadyActive);
			}
			if (Gdx.input != null && Gdx.input.isCursorCatched()) {
				Gdx.input.setCursorCatched(false);
			}
			updateInputProcessor();
			return;
		}
		if (!persistentSkinDrawerActive) {
			return;
		}
		persistentSkinDrawerActive = false;
		if (inGameMenuOverlay != null) {
			inGameMenuOverlay.onPersistentSkinDrawerDeactivated();
		}
		if (input != null && !isHotkeyMenuLivePlay()
				&& (inGameMenuState == null || !inGameMenuState.isLivePlayMenu())) {
			input.setLiveMenuInput(false);
		}
		mouseMovedTime = System.currentTimeMillis();
		updateInputProcessor();
	}

	public void togglePersistentSkinDrawer() {
		setPersistentSkinDrawerActive(!persistentSkinDrawerActive);
	}

	private boolean isHotkeyMenuLivePlay() {
		return hotkeyMenuOpen && current instanceof BMSPlayer play && play.getState() == BMSPlayer.STATE_PLAY;
	}

	public void toggleHotkeyMenu() {
		if (hotkeyMenuOpen) {
			closeHotkeyMenu();
			return;
		}
		if (inGameMenuState != null && inGameMenuState.isOpen()) {
			inGameMenuState.close();
		}
		hotkeyMenuOpen = true;
		getHotkeyMenuController().onOpened();
		if (input != null && isHotkeyMenuLivePlay()) {
			// Non-disruptive live-play mode: NEVER call input.setOverlayInput(true) here.
			input.setLiveMenuInput(true);
		}
		if (Gdx.input != null && Gdx.input.isCursorCatched()) {
			Gdx.input.setCursorCatched(false);
		}
		updateInputProcessor();
	}

	public void closeHotkeyMenu() {
		if (!hotkeyMenuOpen) {
			return;
		}
		hotkeyMenuOpen = false;
		if (input != null && (inGameMenuState == null || !inGameMenuState.isLivePlayMenu())) {
			input.setLiveMenuInput(false);
		}
		mouseMovedTime = System.currentTimeMillis();
		updateInputProcessor();
	}

	public boolean isPrePlayMenuHoldActive() {
		return hotkeyMenuOpen || (inGameMenuState != null && inGameMenuState.isPrePlayHoldActive());
	}

	public void setInGameMenuHooks(
			InputProcessor inputDelegate,
			Runnable renderer,
			Consumer<InGameMenuState.PrePlayNavAction> navListener) {
		this.inGameMenuInputDelegate = inputDelegate;
		this.inGameMenuRenderer = renderer;
		this.inGameMenuNavListener = navListener;
		if (inGameMenuState != null && inGameMenuState.isOpen()) {
			updateInputProcessor();
		}
	}

	public void setInGameMenuAdjustMode(boolean adjustMode) {
		this.inGameMenuAdjustMode = adjustMode;
	}

	/**
	 * Unified ESC toggle entry point for Select / Result / general screens.
	 * Strictly closes one higher-priority layer per press before toggling the unified menu.
	 */
	public void toggleInGameMenu() {
		if (current instanceof BMSPlayer play) {
			play.toggleInGameMenu();
			return;
		}
		resolveInGameMenuEsc(() -> getInGameMenuState().openModal(false));
	}

	/**
	 * Unified ESC toggle entry point for {@link BMSPlayer}.
	 * Opens non-disruptive {@link MenuInputMode#LIVE_PLAY_MENU} in {@code STATE_PLAY} or
	 * {@link MenuInputMode#MODAL} (with optional pre-play hold) prior to play start.
	 */
	public void togglePlayInGameMenu(BMSPlayer play, boolean modal, boolean prePlayHold) {
		resolveInGameMenuEsc(() -> {
			final InGameMenuState menuState = getInGameMenuState();
			if (modal) {
				if (input != null && play != null && play.getMode() != null) {
					menuState.captureHeldKeysAsSuppressed(input, play.getMode());
				}
				menuState.openModal(prePlayHold);
			} else {
				menuState.openLivePlayMenu(false);
			}
		});
	}

	public void closeInGameMenuOnPlayExit() {
		closeHotkeyMenu();
		if (inGameMenuState != null && inGameMenuState.isOpen()) {
			inGameMenuState.close();
		}
	}

	/**
	 * Explicit quit action invoked only from inside the unified in-game menu.
	 */
	public void requestExitFromInGameMenu() {
		persistentSkinDrawerActive = false;
		closeHotkeyMenu();
		if (inGameMenuState != null) {
			inGameMenuState.close();
		}
		exit();
	}

	public SettingsResolver createSettingsResolver() {
		return new SettingsResolver(player);
	}

	private Path effectiveSystemConfigPath() {
		return systemConfigPathOverride != null ? systemConfigPathOverride : PlayerProfileSwitchHelper.DEFAULT_SYSTEM_CONFIG_PATH;
	}

	/** Package-private test hook so tests write system config into an isolated temp path, never repo root. */
	void setSystemConfigPathForTest(Path path) {
		this.systemConfigPathOverride = path;
	}

	public String getPendingPlayerSwitchId() {
		return pendingPlayerSwitchId;
	}

	public PlayerProfileSwitchHelper.SwitchResult preparePlayerProfileSwitch(String targetPlayerId) {
		return PlayerProfileSwitchHelper.prepare(config, player, targetPlayerId);
	}

	/**
	 * Stages a validated profile switch for the next process launch.
	 * <p>
	 * Because {@code MainController} holds final per-player services (IR/review/favorite sync, score DB,
	 * selector caches), this keeps the live process 100% consistent on the current player ({@code config},
	 * {@code getPlayerConfig()}, and {@code createSettingsResolver()} all remain on the current player) and
	 * returns {@link PlayerProfileSwitchHelper.CommitStatus#PENDING_RESTART} once {@code config_sys.json} is
	 * atomically updated on disk. On any write/validation failure it returns {@code FAILED} without modifying
	 * {@code config}, {@code pendingPlayerSwitchId}, or the active player's in-memory SESSION draft.
	 */
	public PlayerProfileSwitchHelper.CommitResult requestPlayerProfileSwitch(PlayerProfileSwitchHelper.SwitchResult prepared) {
		return requestPlayerProfileSwitch(prepared, true);
	}

	/**
	 * Stages a validated profile switch for the next process launch with explicit control over
	 * whether the unified in-game menu closes after staging (Wave 2 Player Profile UI passes
	 * {@code closeMenu = false} to immediately display the「重启生效」banner and Cancel button).
	 */
	public PlayerProfileSwitchHelper.CommitResult requestPlayerProfileSwitch(
			PlayerProfileSwitchHelper.SwitchResult prepared, boolean closeMenu) {
		final String activeId = player != null ? player.getId() : (config != null ? config.getPlayername() : null);
		if (config == null || player == null || prepared == null || !prepared.ok()) {
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED,
					activeId,
					pendingPlayerSwitchId,
					List.of("invalid or failed prepared profile switch"));
		}
		if (prepared.fromId() != null && !prepared.fromId().equals(player.getId())) {
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED,
					activeId,
					pendingPlayerSwitchId,
					List.of("active player changed since prepare: expected " + prepared.fromId() + ", actual " + player.getId()));
		}
		final PlayerProfileSwitchHelper.CommitResult staged = PlayerProfileSwitchHelper.stageForNextLaunch(
				config, getPendingSystemConfig(), prepared, effectiveSystemConfigPath());
		if (!staged.isSuccess()) {
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED,
					activeId,
					pendingPlayerSwitchId,
					staged.problems());
		}
		pendingPlayerSwitchId = prepared.toId();
		if (closeMenu && inGameMenuState != null) {
			inGameMenuState.close();
		}
		return new PlayerProfileSwitchHelper.CommitResult(
				PlayerProfileSwitchHelper.CommitStatus.PENDING_RESTART,
				activeId,
				pendingPlayerSwitchId,
				List.of());
	}

	/**
	 * Convenience boolean wrapper over {@link #requestPlayerProfileSwitch}.
	 * Returns {@code true} only when the next-launch switch was durably staged on disk; live in-process
	 * state remains consistently bound to the current player until restart (check {@link #getPendingPlayerSwitchId()}).
	 */
	public boolean commitPlayerProfileSwitch(PlayerProfileSwitchHelper.SwitchResult prepared) {
		return requestPlayerProfileSwitch(prepared).isSuccess();
	}

	/** Cancels a staged pending switch and restores {@code config_sys.json} to the active player. */
	public boolean cancelPendingPlayerProfileSwitch() {
		if (pendingPlayerSwitchId == null) {
			return true;
		}
		final String activeId = player != null ? player.getId() : (config != null ? config.getPlayername() : null);
		if (!PlayerProfileSwitchHelper.writeConfigWithPlayerName(
				config, activeId, getPendingSystemConfig(), effectiveSystemConfigPath(), null)) {
			return false;
		}
		pendingPlayerSwitchId = null;
		return true;
	}

	private void finishSkinAdjustment(boolean save) {
		if (skinAdjustment == null) return;
		var overlay = skinAdjustment;
		skinAdjustment = null;
		try {
			overlay.finish(save);
			if (save && !isConfigWritebackIsolated()) {
				PlayerConfig.write(config.getPlayerpath(), player);
			}
		} finally {
			releaseSkinAdjustment(overlay);
		}
	}

	private void releaseSkinAdjustment(SkinAdjustmentOverlay overlay) {
		input.setOverlayInput(false);
		updateInputProcessor();
		mouseMovedTime = System.currentTimeMillis();
		overlay.dispose();
	}

	private void applySkinAdjustmentPreview() {
		var overlay = skinAdjustment;
		var target = overlay.previewSkin();
		if (!(current instanceof BMSPlayer play) || !play.canPreviewSkin()
				|| !play.applySkinPreview(target, target == null ? overlay.previewProperties() : null)) {
			overlay.previewFailed();
			return;
		}
		skinAdjustment = null;
		try {
			if (!isConfigWritebackIsolated()) {
				PlayerConfig.write(config.getPlayerpath(), player);
			}
		} finally {
			releaseSkinAdjustment(overlay);
		}
	}

	public MainState getCurrentState() {
		return current;
	}

	public void setPlayMode(BMSPlayerMode auto) {
		this.auto = auto;

	}

	public void create() {
		final long t = System.currentTimeMillis();
		sprite = DrawDiagnostics.createBatch();
		windowMode = WindowModeController.create((Lwjgl3Graphics) Gdx.graphics, config.getResolution(), config.getStartupMonitor());
		sprite.setProjectionMatrix(skinProjection(config.getResolution().width, config.getResolution().height));
		bms.player.beatoraja.input.WindowDiagnostics.describeSkinProjection(sprite,
				config.getResolution().width, config.getResolution().height);
		SkinLoader.initPixmapResourcePool(config.getSkinPixmapGen());
		bms.player.beatoraja.skin.SkinTextureCache.configureDefaultLimitMB(
				bms.player.beatoraja.skin.SkinTextureCache.DEFAULT_GAME_LIMIT_MB);
		bms.player.beatoraja.skin.SkinPreloader.open(java.nio.file.Path.of("cache", "skin-files.txt"));
		// ビットマップフォントも画像と同じ世代数だけ残す(既定の 0 はテスト等で従来どおりすぐ解放)。 / Bitmap fonts are kept for the same generations as images (the default 0 frees at once, e.g. in tests).
		bms.player.beatoraja.skin.BitmapFontCache.setMaxIdleGenerations(config.getSkinPixmapGen());
		// 初めて動画付きのスキンを読み込むときに描画スレッドで行っていた FFmpeg のクラス読み込みを、先に別スレッドで済ませる。
		// Load the FFmpeg classes in the background instead of on the render thread during the first skin with a movie.
		bms.player.beatoraja.video.VideoClassWarmup.startInBackground();

		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.SYSTEM_FONT)) {
			FreeTypeFontParameter parameter = new FreeTypeFontParameter();
			parameter.size = 24;
			systemfont = SystemFontFactory.createFont(Gdx.files.internal(config.getSystemfontpath()), parameter);
			timing.outcome(StartupDiagnostics.Outcome.OK);
		} catch (GdxRuntimeException e) {
			Logger.getGlobal().severe("System Font読み込み失敗");
		}
		messageRenderer = new MessageRenderer(config.getMessagefontpath());

		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.INPUT_DEVICES)) {
			input = new BMSPlayerInputProcessor(config, player);
			timing.outcome(StartupDiagnostics.Outcome.OK);
		}
		bms.player.beatoraja.input.text.ime.WindowsGameplayIme.install();
		switch(config.getAudioConfig().getDriver()) {
		case OpenAL:
			audio = new GdxSoundDriver(config);
			break;
		case AudioDevice:
			audio = new GdxAudioDeviceDriver(config);
			break;
		case PortAudio:
			// Already initialized before the backend starts, so OpenAL fallback remains possible.
			break;
		}

		resource = new PlayerResource(audio, config, player);
		resource.setSongDatabase(getSongDatabase());
		selector = new MusicSelector(this, songUpdated);
		if (continuedSongUpdate >= 0) {
			requestSongUpdate(null, continuedSongUpdate);
		}
		startResourceBackfill();
		if(player.getRequestEnable()) {
		    streamController = new StreamController(selector, (player.getRequestNotify() ? messageRenderer : null));
	        streamController.run();
		}
		decide = new MusicDecide(this);
		result = new MusicResult(this);
		gresult = new CourseResult(this);
		keyconfig = new KeyConfiguration(this);
		skinconfig = new SkinConfiguration(this, player);
		inGameMenuController = getInGameMenuController();
		hotkeyMenuController = getHotkeyMenuController();
		modRuntime.attachHost(createModHostContext());
		modRuntime.attachSelector(selector);
		renderThread = Thread.currentThread();
		modRuntime.setTextPromptVisibilityListener(() -> {
			if (input != null) {
				input.setOverlayInput(modRuntime.isShortTextInputActive());
			}
			updateInputProcessor();
		});
		modRuntime.loadFromDirectory(ModJarLoader.resolveModsDirectory());
		if (Gdx.graphics != null) {
			attachInGameMenuOverlay(new InGameMenuOverlay(this, inGameMenuController));
			setInGameMenuHooks(inGameMenuOverlay.stage(), inGameMenuOverlay::draw, inGameMenuController::handleNavAction);
			hotkeyMenuOverlay = new HotkeyMenuOverlay(this, hotkeyMenuController, inGameMenuOverlay);
		}
		if (bmsfile != null) {
			if(resource.setBMSFile(bmsfile, auto)) {
				changeState(MainStateType.PLAY);
			} else {
				// ダミーステートに移行してすぐexitする
				changeState(MainStateType.CONFIG);
				exit();
			}
		} else {
			changeState(MainStateType.MUSICSELECT);
		}

		Logger.getGlobal().info("初期化時間(ms) : " + (System.currentTimeMillis() - t));

		input.startPolling();

		refreshTargetList();

		Gdx.gl.glClearColor(0, 0, 0, 1);

		if (config.getPreviewMode() == bms.player.beatoraja.tool.ExternalToolManager.PreviewSetting.ON
				&& config.getSongPreview() != Config.SongPreview.NONE) {
			ToolSettings.warnIfUnavailable(Path.of("."), config);
		}
		if (!config.getDownloader().isEmpty()) {
			Optional<DownloaderManifest> manifest = ToolSettings.download(Path.of("."), config).map(DownloaderManifest::new);
			if (manifest.isPresent()) {
				download = new SongDownloadService(manifest.get(), config::getBmsroot, VERSION.replaceFirst("^beatoraja ", ""));
				download.start();
			} else {
				Logger.getGlobal().warning("ダウンローダーが利用できません: " + config.getDownloader());
			}
		}

		if(ir.length > 0) {
			messageRenderer.addMessage(ir.length + " IR Connection Succeed" ,5000, Color.GREEN, 1);
		}
	}

	/**
	 * Rebuilds the active {@link TargetProperty} target list from {@code player.getTargetlist()},
	 * configured real rivals ({@code RIVAL_1..N}), and {@link TargetProperty#LOCAL_OPPOSITE_RULE_TARGET_ID}
	 * when {@code syncScoring} is enabled. Resets {@code targetid} to {@code "MAX"} if {@code syncScoring}
	 * was disabled while targeting the local opposite rule.
	 */
	public void refreshTargetList() {
		if (player == null) {
			return;
		}
		Array<String> targetlist = new Array<String>(player.getTargetlist());
		if (rivals != null) {
			for (int i = 0; i < rivals.getRivalCount(); i++) {
				targetlist.add("RIVAL_" + (i + 1));
			}
		}
		if (player.isSyncScoring()) {
			if (!targetlist.contains(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID, false)) {
				targetlist.add(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID);
			}
		} else if (TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID.equals(player.getTargetid())) {
			player.setTargetid("MAX");
		}
		TargetProperty.setTargets(targetlist.toArray(String.class), this);
	}

	private long prevtime;

	private final StringBuilder message = new StringBuilder();

	/** Keeps the skin's configured coordinate system independent of the actual window and framebuffer. */
	static com.badlogic.gdx.math.Matrix4 skinProjection(int width, int height) {
		return new com.badlogic.gdx.math.Matrix4().setToOrtho2D(0, 0, width, height);
	}

	public void render() {
		if (favoriteOverlay != null && favoriteOverlay.owner() != current) closeFavoriteReview();
		if (windowMode != null && windowMode.isSwitching()) return;
		final boolean toggleAdjustment = current instanceof BMSPlayer
				&& input.getKeyBoardInputProcesseor().isOverlayTogglePressed();
		final boolean adjustmentWasOpen = skinAdjustment != null;
		if (!adjustmentWasOpen && toggleAdjustment && current instanceof BMSPlayer play && play.canAdjustSkin()
				&& (play.getStage() == null || play.getStage().getKeyboardFocus() == null)) {
			skinAdjustment = new SkinAdjustmentOverlay((PlaySkin) play.getSkin(), this::getOffset, config.getSystemfontpath(),
					play.canPreviewSkin(), play::previewSkinChoices);
			input.setOverlayInput(true);
			updateInputProcessor();
			if (Gdx.input.isCursorCatched()) Gdx.input.setCursorCatched(false);
		}
//		input.poll();
		input.beginSkinInputFrame();
		timer.update();

		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);

		final String jfrStateName = JfrFrameDiagnostics.isEnabled() && current != null ? current.type.name() : null;
		final Object jfrStateRender = jfrStateName != null
				? JfrFrameDiagnostics.beginPhase(jfrStateName, "state_render", "") : null;
		try {
			current.render();
		} finally {
			JfrFrameDiagnostics.endPhase(jfrStateRender);
		}
		final MainState drawnState = current;
		final Object jfrSkinDraw = jfrStateName != null
				? JfrFrameDiagnostics.beginPhase(current.type.name(), "skin_draw", "") : null;
		try {
			sprite.begin();
			if (current.getSkin() != null && (current != keyconfig || keyconfig.drawsSkin())) {
				current.getSkin().updateCustomObjects(current);
				current.getSkin().drawAllObjects(sprite, current);
			}
			sprite.end();
		} finally {
			JfrFrameDiagnostics.endPhase(jfrSkinDraw);
		}

		final Stage stage = current.getStage();
		if (stage != null) {
			final Object jfrStageDraw = jfrStateName != null
					? JfrFrameDiagnostics.beginPhase(current.type.name(), "stage_draw", "") : null;
			try {
				current.updateStageViewport(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
				stage.getViewport().apply();
				stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1 / 30f));
				stage.draw();
			} finally {
				JfrFrameDiagnostics.endPhase(jfrStageDraw);
			}
		}
		if (current == drawnState) memoryDiagnostics.frameRendered(this, current.type.name());
		if (current == drawnState) bms.player.beatoraja.skin.lua.LuaCallDiagnostics.frameRendered(current.type.name());

		// show fps / zero-alloc performance HUD
		final PerformanceHudMode hudMode = getPerformanceHudMode();
		if (hudMode != PerformanceHudMode.OFF && systemfont != null) {
			if (hudMode == PerformanceHudMode.DETAILED) {
				final float rawDtMs = Gdx.graphics != null ? Gdx.graphics.getDeltaTime() * 1000f : 0f;
				final float dtMs = rawDtMs > 0f && rawDtMs < 1000f ? rawDtMs : 0f;
				perfFrameEmaMs = perfFrameEmaMs <= 0f ? dtMs : perfFrameEmaMs * 0.9f + dtMs * 0.1f;
				final long nowNanos = System.nanoTime();
				if (perfWindowStartNanos == 0L) {
					perfWindowStartNanos = nowNanos;
					perfWindowWorstMs = dtMs;
					perfWorstFrameMs = dtMs;
				} else {
					if (dtMs > perfWindowWorstMs) {
						perfWindowWorstMs = dtMs;
					}
					if (nowNanos - perfWindowStartNanos >= 1_000_000_000L) {
						perfWorstFrameMs = perfWindowWorstMs;
						perfWindowWorstMs = dtMs;
						perfWindowStartNanos = nowNanos;
					}
				}
			}
			sprite.begin();
			systemfont.setColor(Color.CYAN);
			message.setLength(0);
			message.append("FPS ").append(Gdx.graphics.getFramesPerSecond());
			if (hudMode == PerformanceHudMode.DETAILED) {
				final int emaTenths = Math.round(perfFrameEmaMs * 10f);
				final int maxTenths = Math.round(Math.max(perfWorstFrameMs, perfWindowWorstMs) * 10f);
				final Runtime rt = Runtime.getRuntime();
				final long totalMb = rt.totalMemory() >>> 20;
				final long usedMb = (rt.totalMemory() - rt.freeMemory()) >>> 20;
				message.append("  ")
						.append(emaTenths / 10).append('.').append(emaTenths % 10)
						.append("ms (max ")
						.append(maxTenths / 10).append('.').append(maxTenths % 10)
						.append("ms)  Heap ")
						.append(usedMb).append('/').append(totalMb).append("MB");
			}
			systemfont.draw(sprite, message, debugTextXpos,
					config.getResolution().height - 2);
					if(debug) {
				message.setLength(0);
				systemfont.draw(sprite, message.append("Skin Pixmap Images ").append(SkinLoader.getResource().size()), debugTextXpos,
						config.getResolution().height - 26);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Total Memory Used(MB) ").append(Runtime.getRuntime().totalMemory() / (1024 * 1024)), debugTextXpos,
						config.getResolution().height - 50);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Total Free Memory(MB) ").append(Runtime.getRuntime().freeMemory() / (1024 * 1024)), debugTextXpos,
						config.getResolution().height - 74);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Max Sprite In Batch ").append(sprite.maxSpritesInBatch), debugTextXpos,
						config.getResolution().height - 98);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Skin Pixmap Resource Size ").append(SkinLoader.getResource().size()), debugTextXpos,
						config.getResolution().height - 122);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Stagefile Pixmap Resource Size ").append(selector.getStagefileResource().size()), debugTextXpos,
						config.getResolution().height - 146);
				message.setLength(0);
				systemfont.draw(sprite, message.append("Sort ID ").append(StringPropertyFactory.getStringProperty(61).get(current)), debugTextXpos,
						config.getResolution().height - 170);
						if (current.getSkin() != null) {
					message.setLength(0);
					systemfont.draw(sprite, message.append("Skin Prepare Time ").append(current.getSkin().pcntPrepare), debugTextXpos,
							config.getResolution().height - 194);
					message.setLength(0);
					systemfont.draw(sprite, message.append("Skin Draw Time ").append(current.getSkin().pcntDraw), debugTextXpos,
							config.getResolution().height - 218);
					var i = 0;
					var l = current.getSkin().pcntmap.keySet().stream().mapToInt(c->c.getSimpleName().length()).max().orElse(1);
					var f = "%" + l + "s";
					message.setLength(0);
					message.append(String.format(f,"SkinObject")).append(" num // prepare cur/avg/max // draw cur/avg/max");
					systemfont.draw(sprite, message, debugTextXpos, config.getResolution().height - 242);
					var entrys = current.getSkin().pcntmap.entrySet().stream()
						.sorted((e1,e2) -> e1.getKey().getSimpleName().compareTo(e2.getKey().getSimpleName()))
						.toList();
					for (Map.Entry<Class, long[]> e : entrys) {
						message.setLength(0);
						message.append(String.format(f,e.getKey().getSimpleName())).append(" ")
						.append(e.getValue()[0]).append(" // ")
						.append(e.getValue()[1]/100).append(" / ")
						.append(e.getValue()[2]/100000).append(" / ")
						.append(e.getValue()[3]/100).append(" // ")
						.append(e.getValue()[4]/100).append(" / ")
						.append(e.getValue()[5]/100000).append(" / ")
						.append(e.getValue()[6]/100);
						systemfont.draw(sprite, message, debugTextXpos, config.getResolution().height - (266 + i * 24));
						i++;
					}
				}
			}

			sprite.end();
		}

		// show message
		sprite.begin();
		messageRenderer.render(current, sprite, 100, config.getResolution().height - 2);
		if (systemfont != null) {
			PlaySide side = current instanceof MusicSelector select ? select.getSelectedPlaySide()
					: current instanceof SkinConfiguration skin && PlaySide.supports(skin.getSkinType()) ? skin.getPlaySide() : null;
			if (side != null && (side == PlaySide.P2 || player.isIndependentPlaySides())) {
				systemfont.setColor(Color.WHITE);
				systemfont.draw(sprite, side == PlaySide.P2 ? "SP SIDE: 2P" : "SP SIDE: 1P",
						Math.max(0, config.getResolution().width - 245), config.getResolution().height - 5);
			}
		}
		sprite.end();
		if (modRuntime != null && modRuntime.hasEnabledMods()) {
			modRuntime.notifyHostTick();
			final float rw = config.getResolution().width;
			final float rh = config.getResolution().height;
			if (current instanceof MusicSelector sel) {
				modRuntime.dispatchSelectRenderOverlay(sel, sprite, rw, rh);
			} else if (current instanceof MusicDecide dec) {
				modRuntime.dispatchDecideRenderOverlay(dec, sprite, rw, rh);
			} else if (current instanceof BMSPlayer play && play.getSkin() instanceof PlaySkin playSkin) {
				if (cachedMetricsPlaySkin != playSkin) {
					cachedMetricsPlaySkin = playSkin;
					cachedPlaySkinMetrics = PlaySkinLayoutMetrics.inspect(playSkin);
				}
				modRuntime.dispatchPlayRenderOverlay(play, playSkin, cachedPlaySkinMetrics, sprite, rw, rh);
			} else if (current instanceof MusicResult res) {
				modRuntime.dispatchResultRenderOverlay(res, sprite, rw, rh);
			}
		}
		if (current == drawnState) DrawDiagnostics.frameRendered(current.type.name());

		if (current == drawnState && current instanceof MusicSelector && current.getSkin() != null && StartupDiagnostics.enabled()) {
			StartupDiagnostics.selectionFrame(timer.isTimerOn(bms.player.beatoraja.skin.SkinProperty.TIMER_STARTINPUT));
		}

		if (download != null) {
			processDownloadEvents();
		}

		if (modRuntime != null && modRuntime.isShortTextInputActive()) {
			final boolean escClose = Gdx.input != null && Gdx.input.isKeyJustPressed(Input.Keys.ESCAPE);
			if (escClose) {
				modRuntime.cancelShortTextInput(null);
				consumeEscAfterModalClose();
			} else {
				modRuntime.renderShortTextPrompt(
						sprite, systemfont, config.getResolution().width, config.getResolution().height);
			}
			return;
		}

		if (favoriteOverlay != null) {
			final boolean escClose = Gdx.input.isKeyJustPressed(Input.Keys.ESCAPE);
			if (favoriteOverlay.owner() != current || favoriteOverlay.closeRequested() || escClose) {
				closeFavoriteReview();
				if (escClose) consumeEscAfterModalClose();
			} else favoriteOverlay.draw();
			return;
		}
		if (input.isActivated(KeyboardShortcut.OPEN_REVIEW_REACTIONS)
				&& (current.getStage() == null || current.getStage().getKeyboardFocus() == null)) {
			openFavoriteReview();
			if (favoriteOverlay != null) return;
		}
		if (skinAdjustment != null) {
			Boolean save = skinAdjustment.saveRequested();
			final boolean escClose = Gdx.input.isKeyJustPressed(Input.Keys.ESCAPE);
			if (save != null || (adjustmentWasOpen && toggleAdjustment) || escClose) {
				finishSkinAdjustment(Boolean.TRUE.equals(save));
				if (escClose) consumeEscAfterModalClose();
			} else {
				if (skinAdjustment.takePreviewRequest()) applySkinAdjustmentPreview();
				if (skinAdjustment != null) skinAdjustment.draw();
			}
			return;
		}
		if (adjustmentWasOpen) return;
		final boolean menuOpen = inGameMenuState != null && inGameMenuState.isOpen();
		if (menuOpen && inGameMenuRenderer != null) {
			inGameMenuRenderer.run();
		}
		if (hotkeyMenuOpen && hotkeyMenuOverlay != null) {
			hotkeyMenuOverlay.draw();
			if (!isHotkeyMenuLivePlay()) {
				if (input.consumeMenuEscape()) {
					closeHotkeyMenu();
					consumeEscAfterModalClose();
				}
				return;
			}
		}
		if (isPersistentSkinDrawerVisibleOnCurrentState() && inGameMenuOverlay != null) {
			inGameMenuOverlay.drawPersistentSkinDrawer();
		}
		if (!hotkeyMenuOpen && !menuOpen && hotkeyMenuOverlay != null
				&& current instanceof BMSPlayer playing
				&& playing.acceptsPlayHotkeys()
				&& !playing.isEscAbortRingVisible()) {
			hotkeyMenuOverlay.drawHint(System.nanoTime());
		}
		if (inGameMenuOverlay != null) {
			final boolean abortTriggered = current instanceof BMSPlayer play && play.consumeEscAbortTriggered();
			final boolean ringVisible = current instanceof BMSPlayer play && play.isEscAbortRingVisible();
			final float abortProgress = current instanceof BMSPlayer play ? play.getEscAbortHoldProgress() : 0f;
			if (abortTriggered || ringVisible || inGameMenuOverlay.isEscAbortFlashActive()) {
				final long abortMs = EscHoldTracker.normalizeAbortDurationMs(
						player != null ? player.getEscAbortPressDuration() : EscHoldTracker.DEFAULT_ABORT_DURATION_MS);
				inGameMenuOverlay.drawEscAbortProgress(abortTriggered ? 1.0f : abortProgress, abortMs, abortTriggered);
			}
		}
		if (inGameMenuState != null && inGameMenuState.isModalMenu()) {
			if (!inGameMenuState.isTextInputActive() && input.consumeMenuEscape()) {
				if (inGameMenuAdjustMode && inGameMenuNavListener != null) {
					inGameMenuNavListener.accept(InGameMenuState.PrePlayNavAction.BACK);
				} else {
					resolveInGameMenuEsc(null);
				}
			}
			if (inGameMenuState.isModalMenu()) {
				final boolean suppressPlayKeyNav = inGameMenuController != null
						&& inGameMenuController.getCurrentView() == InGameMenuController.View.KEY_CONFIG
						&& inGameMenuController.getKeyConfigMenuController() != null
						&& inGameMenuController.getKeyConfigMenuController().getActiveTab() == bms.player.beatoraja.menu.KeyConfigMenuController.Tab.PLAY_KEYS;
				final InGameMenuState.PrePlayNavAction nav = suppressPlayKeyNav
						? InGameMenuState.PrePlayNavAction.NONE
						: inGameMenuState.pollPrePlayNavigation(
								input, activeInGameMenuMode(), inGameMenuAdjustMode, System.currentTimeMillis());
				if (nav != InGameMenuState.PrePlayNavAction.NONE) {
					if (inGameMenuNavListener != null) {
						inGameMenuNavListener.accept(nav);
					} else if (nav == InGameMenuState.PrePlayNavAction.BACK) {
						inGameMenuState.handleBack();
					}
				}
			}
			if (Gdx.input != null && Gdx.input.isCursorCatched()) {
				Gdx.input.setCursorCatched(false);
			}
			return;
		}
		final long time = System.currentTimeMillis();
		if(time > prevtime) {
		    prevtime = time;
            current.input();
            final boolean menuStillOpen = hotkeyMenuOpen || (inGameMenuState != null && inGameMenuState.isOpen());
            // event - move pressed
            if (input.isMousePressed()) {
                input.setMousePressed();
                if (!menuStillOpen && current.getSkin() != null && (current != keyconfig || keyconfig.drawsSkin()))
                    current.getSkin().mousePressed(current, input.getMouseButton(), input.getMouseX(), input.getMouseY());
            }
            // event - move dragged
            if (input.isMouseDragged()) {
                input.setMouseDragged();
                if (!menuStillOpen && current.getSkin() != null && (current != keyconfig || keyconfig.drawsSkin()))
                    current.getSkin().mouseDragged(current, input.getMouseButton(), input.getMouseX(), input.getMouseY());
            }

            // マウスカーソル表示判定
            if(input.isMouseMoved()) {
            	input.setMouseMoved(false);
            	mouseMovedTime = time;
			}
			var window = ((Lwjgl3Graphics) Gdx.graphics).getWindow();
			boolean scratchCapture = Gdx.input instanceof PollingLwjgl3Input polling && polling.requiresMouseScratchCapture();
			final boolean keepCursorVisible = menuStillOpen || isPersistentSkinDrawerVisibleOnCurrentState();
			boolean catchCursor = current == bmsplayer && !keepCursorVisible && (scratchCapture || time > mouseMovedTime + 5000) && window.isFocused()
					&& (Gdx.input.isCursorCatched() || GLFW.glfwGetWindowAttrib(window.getWindowHandle(), GLFW.GLFW_HOVERED) == GLFW.GLFW_TRUE);
			if (Gdx.input.isCursorCatched() != catchCursor) Gdx.input.setCursorCatched(catchCursor);

			// FPS表示切替
            if (input.isActivated(KeyboardShortcut.SHOW_FPS)) {
                setPerformanceHudMode(getPerformanceHudMode() == PerformanceHudMode.OFF
                        ? PerformanceHudMode.FPS : PerformanceHudMode.OFF);
            }
            // fullscrees - windowed
            if (input.isActivated(KeyboardShortcut.SWITCH_SCREEN_MODE)) {
                toggleScreenMode();
            }

            // if (input.getFunctionstate()[4] && input.getFunctiontime()[4] != 0) {
            // int resolution = config.getResolution();
            // resolution = (resolution + 1) % RESOLUTION.length;
            // if (config.isFullscreen()) {
            // Gdx.graphics.setWindowedMode((int) RESOLUTION[resolution].width,
            // (int) RESOLUTION[resolution].height);
            // Graphics.DisplayMode currentMode = Gdx.graphics.getDisplayMode();
            // Gdx.graphics.setFullscreenMode(currentMode);
            // }
            // else {
            // Gdx.graphics.setWindowedMode((int) RESOLUTION[resolution].width,
            // (int) RESOLUTION[resolution].height);
            // }
            // config.setResolution(resolution);
            // input.getFunctiontime()[4] = 0;
            // }

            // screen shot
            if (input.isActivated(KeyboardShortcut.SAVE_SCREENSHOT)) {
                if (screenshot == null || !screenshot.isAlive()) {
            		final byte[] pixels = ScreenUtils.getFrameBufferPixels(0, 0, Gdx.graphics.getBackBufferWidth(),Gdx.graphics.getBackBufferHeight(), true);
                    final MainState screenshotState = current;
                    final DiscordWebhook.Post webhook = DiscordWebhook.capture(screenshotState);
                    if (obs != null) obs.keepRecording(true);
                    screenshot = new Thread(() -> {
                		// 全ピクセルのアルファ値を255にする(=透明色を無くす)
                		for(int i = 3;i < pixels.length;i+=4) {
                			pixels[i] = (byte) 0xff;
                		}
                        new ScreenShotFileExporter().send(screenshotState, pixels, webhook);
                    });
                    screenshot.start();
                }
            }

			renderThread = Thread.currentThread();
			if (updateTable != null && !updateTable.isAlive()) {
				updateTable = null;
				barsOutdated = true;
				pendingModTablesReload = true;
			}
			// 選曲バーの作り直しは時間がかかるので、選曲画面に戻るまで待つ。 / Rebuilding the bars is slow; not during play.
			if (barsOutdated && current == selector) {
				barsOutdated = false;
				selector.getBarManager().updateBar();
				if (pendingModTablesReload) {
					pendingModTablesReload = false;
					if (modRuntime != null) {
						modRuntime.dispatchTablesReloaded(selector.getBarManager().getTableDataList());
					}
				}
			}
			if (pendingModSongDbUpdate && !disposing) {
				pendingModSongDbUpdate = false;
				if (modRuntime != null) {
					modRuntime.dispatchSongDatabaseUpdated();
				}
			}
			if (current == selector && modRuntime != null && !selector.isAnyModSelectModeActive()) {
				modRuntime.flushPendingRootFolderChanges(selector, true);
			}
			updateSongMessage();
			updateResourceMessage();
			while (!downloadedFolders.isEmpty()) {
				this.updateSong(downloadedFolders.poll());
			}
        }
	}

	public void dispose() {
		disposing = true;
		previewSession.close();
		if (resourceBackfill != null) {
			resourceBackfill.shutdown();
		}
		// 解析済みの分を書き終えるのを待つ。残りは次の更新で続ける。 / Let decoded charts be written; the next update does the rest.
		songWritesHeld = false;
		songUpdates.cancelAll();
		bms.player.beatoraja.skin.lua.LuaCallDiagnostics.shutdown();
		DrawDiagnostics.shutdown();
		closeFavoriteReview();
		if (favoriteSync != null) favoriteSync.close();
		finishSkinAdjustment(false);
		persistentSkinDrawerActive = false;
		closeHotkeyMenu();
		if (inGameMenuState != null) {
			inGameMenuState.close();
		}
		if (inGameMenuOverlay != null) {
			inGameMenuOverlay.dispose();
			inGameMenuOverlay = null;
		}
		if (hotkeyMenuOverlay != null) {
			hotkeyMenuOverlay.dispose();
			hotkeyMenuOverlay = null;
		}
		disposeInput();
		if (obs != null) obs.close();
		if (reviewSync != null) reviewSync.close();
		if (!isConfigWritebackIsolated()) {
			saveConfig();
		}
		if (modRuntime != null) {
			modRuntime.close();
		}
		rivals.close();

		Optional.ofNullable(bmsplayer).ifPresent(MainState::dispose);
		Optional.ofNullable(selector).ifPresent(MainState::dispose);
		Optional.ofNullable(streamController).ifPresent(StreamController::dispose);
		Optional.ofNullable(decide).ifPresent(MainState::dispose);
		Optional.ofNullable(result).ifPresent(MainState::dispose);
		Optional.ofNullable(gresult).ifPresent(MainState::dispose);
		Optional.ofNullable(keyconfig).ifPresent(MainState::dispose);
		Optional.ofNullable(skinconfig).ifPresent(MainState::dispose);
		closeIRConnections();
		resource.dispose();
		bms.player.beatoraja.skin.SkinTextureCache.disposeIdle();
		SkinLoader.getResource().dispose();
		ShaderManager.dispose();
		Optional.ofNullable(download).ifPresent(SongDownloadService::close);
		try {
			if (!songUpdates.awaitIdle(10000)) {
				Logger.getGlobal().warning("楽曲更新の中断を待たずに終了します");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		shutdownDatabases(2000L);
		bms.player.beatoraja.song.archive.SongArchives.shutdownPackCache();
		Optional.ofNullable(systemfont).ifPresent(BitmapFont::dispose);
		systemfont = null;
		Optional.ofNullable(messageRenderer).ifPresent(MessageRenderer::dispose);
		messageRenderer = null;
		// 終了処理では次の postRunnable が実行されないことがある。共有アトラスと共通代替フォントを手放し、ネイティブのフォント資源をここで解放する。
		// Shutdown may never run another postRunnable: release the shared atlases and global fallbacks, then native font resources.
		FontRenderRetirement.drainAtShutdown(sprite);
		bms.player.beatoraja.input.text.ime.WindowsGameplayIme.uninstall();

		Logger.getGlobal().info("全リソース破棄完了");
	}

	void closeIRConnections() {
		if (ir != null) {
			for (IRStatus status : ir) {
				if (status != null) {
					status.close();
				}
			}
		}
	}

	void disposeInput() {
		if (input != null) input.dispose();
	}

	public void pause() {
		current.pause();
	}

	public void resize(int width, int height) {
		current.resize(width, height);
		if (inGameMenuOverlay != null) {
			inGameMenuOverlay.resize(width, height);
		}
		if (hotkeyMenuOverlay != null) {
			hotkeyMenuOverlay.resize(width, height);
		}
	}
	public void resume() {
		current.resume();
	}

	/**
	 * Persists system settings to {@code config_sys.json} (or the active test override path),
	 * preserving both {@link PendingSystemConfig} restart fields, {@link #pendingPlayerSwitchId},
	 * and unknown external JSON keys.
	 *
	 * @return {@code null} on success, or an error description on failure
	 */
	public String persistSystemConfigWithResult() {
		if (bms.player.beatoraja.preview.PreviewGuard.blocks("system config write")) {
			return "预览模式下禁止保存系统设置";
		}
		if (config == null) {
			return "系统配置未就绪";
		}
		final Config diskConfig;
		try {
			diskConfig = getPendingSystemConfig().buildConfigForDisk(config, pendingPlayerSwitchId);
		} catch (RuntimeException e) {
			final String detail = e.getMessage() != null && !e.getMessage().isBlank()
					? e.getMessage() : e.getClass().getSimpleName();
			if (messageRenderer != null) {
				messageRenderer.addMessage("系统设置保存失败: " + detail, 3500, Color.ORANGE, 0);
			}
			return detail;
		}
		final String error = Config.writeWithResult(effectiveSystemConfigPath(), diskConfig);
		if (error != null && messageRenderer != null) {
			messageRenderer.addMessage("系统设置保存失败: " + error, 3500, Color.ORANGE, 0);
		}
		return error;
	}

	public void saveConfig(){
		saveConfigAndReportPlayerResult();
	}

	public boolean saveConfigAndReportPlayerResult() {
		persistSystemConfigWithResult();
		boolean saved = PlayerConfig.writeWithResult(config.getPlayerpath(), player);
		if (saved) Logger.getGlobal().info("設定情報を保存");
		return saved;
	}

	public void exit() {
		Gdx.app.exit();
	}

	public BMSPlayerInputProcessor getInputProcessor() {
		return input;
	}

	public AudioDriver getAudioProcessor() {
		return audio;
	}

	public ReentrantLock getBgmPlayGate() {
		return bgmPlayGate;
	}

	public IRStatus[] getIRStatus() {
		return ir;
	}

	/**
	 * Returns the logged-in {@link IRStatus} for the configured primary IR ({@code player.getIrconfig()[0]}),
	 * or {@code null} if no primary IR is configured, its plugin is unloaded, or login failed.
	 * Never promotes a secondary IR entry into the primary slot.
	 */
	public IRStatus getPrimaryIRStatus() {
		return findPrimaryIRStatus(player != null ? player.getIrconfig() : null, ir);
	}

	static IRStatus findPrimaryIRStatus(IRConfig[] configured, IRStatus[] loggedIn) {
		if (configured == null || configured.length == 0 || configured[0] == null
				|| loggedIn == null || loggedIn.length == 0) {
			return null;
		}
		final IRConfig primary = configured[0];
		final String primaryName = primary.getIrname();
		for (IRStatus status : loggedIn) {
			if (status == null || status.config == null) {
				continue;
			}
			if (status.config == primary
					|| (primaryName != null && !primaryName.isEmpty() && primaryName.equals(status.config.getIrname()))) {
				return status;
			}
		}
		return null;
	}

	public void openFavoriteReview() {
		if (favoriteOverlay != null || skinAdjustment != null) return;
		SongData song = null; int lnmode = 0;
		if (current instanceof MusicSelector select && select.getSelectedBar() instanceof bms.player.beatoraja.select.bar.SongBar bar
				&& bar.existsSong()) {
			song = bar.getSongData(); lnmode = getReviewLnMode(song);
		} else if (current instanceof MusicResult result) {
			var target = result.getEditableLevelReview();
			if (target != null) { song = target.song(); lnmode = target.lnmode(); }
		}
		if (song == null || song.getSha256() == null || song.getSha256().isEmpty()) return;
		favoriteOverlay = new FavoriteReviewOverlay(current, song, lnmode, favoriteSync, config.getSystemfontpath());
		input.setOverlayInput(true); updateInputProcessor();
		if (Gdx.input.isCursorCatched()) Gdx.input.setCursorCatched(false);
	}

	private void closeFavoriteReview() {
		if (favoriteOverlay == null) return;
		favoriteOverlay.close(); favoriteOverlay = null;
		input.setOverlayInput(false); updateInputProcessor();
	}

	public void syncReviewLevel(String sha256, double level, int lnmode) {
		if (reviewSync != null) reviewSync.offerLevel(sha256, level, lnmode);
	}

	public int getReviewLnMode(SongData song) {
		if (!song.hasUndefinedLongNote()) return 0;
		int fallback = player.getLnmode();
		return playdata != null ? playdata.getLastPlayedLnMode(song.getSha256(), fallback) : fallback;
	}

	public SystemSoundManager getSoundManager() {
		return sound;
	}

	/** 外部楽曲ダウンローダー。有効でなければ null */
	public SongDownloadService getSongDownloadService() {
		return download;
	}

	/**
	 * 楽曲のダウンロードを要求する。
	 *
	 * @param tableUrl 楽曲を選んだ難易度表のURL。なければ null
	 * @return 要求を送った、または既に処理中なら true。ダウンローダーを使えなければ false
	 */
	public boolean requestSongDownload(SongData song, String tableUrl) {
		if (download == null) {
			return false;
		}
		DownloadRequest request = DownloadRequest.of(song, tableUrl);
		if (request == null) {
			return false;
		}
		return switch (download.submit(request)) {
		case QUEUED -> {
			messageRenderer.addMessage("download requested: " + request.displayName(), 3000, Color.LIME, 1);
			yield true;
		}
		case ALREADY_QUEUED -> true;
		case UNAVAILABLE -> false;
		};
	}

	/** ダウンローダーの結果を反映し、進捗を表示する（メインスレッド） */
	private void processDownloadEvents() {
		for (SongDownloadService.Event event : download.drainEvents()) {
			if (event instanceof SongDownloadService.Completed completed) {
				for (String folder : completed.folders()) {
					if (!downloadedFolders.contains(folder)) {
						downloadedFolders.add(folder);
					}
				}
				messageRenderer.addMessage("download completed: " + completed.request().displayName(), 5000, Color.LIME, 1);
			} else if (event instanceof SongDownloadService.LibraryAdded added) {
				for (String folder : added.folders()) {
					if (!downloadedFolders.contains(folder)) {
						downloadedFolders.add(folder);
					}
				}
				messageRenderer.addMessage("songs added by downloader: " + added.folders().size() + " folder(s)", 5000, Color.LIME, 1);
			} else if (event instanceof SongDownloadService.Failed failed) {
				messageRenderer.addMessage("download failed: " + failed.request().displayName() + " : "
						+ failed.error().getMessage(), 8000, Color.RED, 1);
			} else if (event instanceof SongDownloadService.Notice notice) {
				messageRenderer.addMessage(notice.message(), 8000, notice.error() ? Color.RED : Color.LIME, 1);
			}
		}
		// メッセージのフォントは作成時の文字だけを持つため、文言が変わったら作り直す（1秒に1回まで）
		String status = download.getStatusText();
		long now = System.currentTimeMillis();
		if (status == null) {
			if (downloadMessage != null) {
				downloadMessage.stop();
				downloadMessage = null;
				downloadMessageText = null;
			}
		} else if (!status.equals(downloadMessageText) && now - downloadMessageTime >= 1000) {
			if (downloadMessage != null) {
				downloadMessage.stop();
			}
			downloadMessage = messageRenderer.addMessage(status, Color.LIME, 1);
			downloadMessageText = status;
			downloadMessageTime = now;
		}
	}

	public MusicSelector getMusicSelector() {
		return selector;
	}

	public MemoryDiagnostics getMemoryDiagnostics() {
		return memoryDiagnostics;
	}

	public MessageRenderer getMessageRenderer() {
		return messageRenderer;
	}
	
	public void updateMainStateListener(int status) {
		for(MainStateListener listener : stateListener) {
			listener.update(current, status);
		}
	}

	public void obsPlayEnded() { if (obs != null) obs.playEnded(); }
	public void obsReplaySaved() { if (obs != null) obs.keepRecording(false); }

	public long getPlayTime() {
		return System.currentTimeMillis() - boottime;
	}

	public Calendar getCurrnetTime() {
		cl.setTimeInMillis(System.currentTimeMillis());
		return cl;
	}

	public TimerManager getTimer() {
		return timer;
	}

	public long getStartTime() {
		return timer.getStartTime();
	}

	public long getStartMicroTime() {
		return timer.getStartMicroTime();
	}

	public long getNowTime() {
		return timer.getNowTime();
	}

	public long getNowTime(int id) {
		return timer.getNowTime(id);
	}

	public long getNowMicroTime() {
		return timer.getNowMicroTime();
	}

	public long getNowMicroTime(int id) {
		return timer.getNowMicroTime(id);
	}

	public long getTimer(int id) {
		return getMicroTimer(id) / 1000;
	}

	public long getMicroTimer(int id) {
		return timer.getMicroTimer(id);
	}

	public boolean isTimerOn(int id) {
		return getMicroTimer(id) != Long.MIN_VALUE;
	}

	public void setTimerOn(int id) {
		timer.setTimerOn(id);
	}

	public void setTimerOff(int id) {
		setMicroTimer(id, Long.MIN_VALUE);
	}

	public void setMicroTimer(int id, long microtime) {
		timer.setMicroTimer(id, microtime);
	}

	public void switchTimer(int id, boolean on) {
		timer.switchTimer(id, on);
	}

	private final SongUpdateQueue songUpdates = new SongUpdateQueue(this::songUpdateFinished);
	private UpdateThread updateTable;
	/** 楽曲か難易度表が更新され、選曲バーの作り直しが必要 */
	private volatile boolean barsOutdated;
	private volatile boolean disposing;
	private long continuedSongUpdate = -1;

	private Message songMessage;
	private SongUpdateTask songMessageTask;
	private long songMessageTime;

	private final ReentrantLock bgmPlayGate = new ReentrantLock();

	private final DatabaseShutdownCoordinator dbShutdown = new DatabaseShutdownCoordinator(this::closeDatabases);

	private volatile ResourceBackfill resourceBackfill;
	private Message resourceMessage;
	private long resourceMessageTime;

	/**
	 * Coordinates shutdown of {@link #infodb} and {@link #songdb} against asynchronous DB workers
	 * ({@link #songUpdates}, {@link ResourceBackfill}, and {@link TableUpdateThread} DB-apply phase)
	 * so shutdown never races with an in-flight update, allows late remote table fetches to be discarded
	 * without stalling shutdown, and waits until {@link #closeDatabases()} has actually completed before
	 * returning to {@code System.exit}.
	 */
	static final class DatabaseShutdownCoordinator {
		private final Object lock = new Object();
		private final Runnable closeAction;
		private boolean disposing;
		private boolean closeStarted;
		private boolean closeCompleted;
		private boolean exitRegistered;
		private int activeWorkers;

		DatabaseShutdownCoordinator(Runnable closeAction) {
			this.closeAction = closeAction;
		}

		boolean tryAcquireWorker() {
			synchronized (lock) {
				if (disposing) {
					return false;
				}
				activeWorkers++;
				return true;
			}
		}

		void releaseWorker() {
			boolean shouldClose = false;
			synchronized (lock) {
				if (activeWorkers > 0) {
					activeWorkers--;
				}
				if (disposing && activeWorkers == 0 && !closeStarted) {
					closeStarted = true;
					shouldClose = true;
				}
			}
			if (shouldClose) {
				runCloseAndNotify();
			}
		}

		boolean isDisposing() {
			synchronized (lock) {
				return disposing;
			}
		}

		boolean isCloseCompleted() {
			synchronized (lock) {
				return closeCompleted;
			}
		}

		void beginShutdown() {
			synchronized (lock) {
				disposing = true;
			}
		}

		void closeIfIdle() {
			boolean shouldClose = false;
			synchronized (lock) {
				if (disposing && activeWorkers == 0 && !closeStarted) {
					closeStarted = true;
					shouldClose = true;
				}
			}
			if (shouldClose) {
				runCloseAndNotify();
			}
		}

		boolean awaitCloseCompleted(long timeoutMs) {
			long deadline = System.nanoTime() + Math.max(0L, timeoutMs) * 1_000_000L;
			synchronized (lock) {
				while (!closeCompleted) {
					long remainingNanos = deadline - System.nanoTime();
					if (remainingNanos <= 0L) {
						return false;
					}
					long waitMs = remainingNanos / 1_000_000L;
					int waitNanos = (int) (remainingNanos % 1_000_000L);
					try {
						lock.wait(waitMs, waitNanos);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return closeCompleted;
					}
				}
				return true;
			}
		}

		Thread runWhenClosed(Runnable action) {
			if (action == null) {
				return null;
			}
			boolean runNow;
			synchronized (lock) {
				if (exitRegistered) {
					return null;
				}
				exitRegistered = true;
				runNow = closeCompleted;
			}
			if (runNow) {
				action.run();
				return null;
			}
			Thread waiter = new Thread(() -> {
				boolean interrupted = false;
				synchronized (lock) {
					while (!closeCompleted) {
						try {
							lock.wait();
						} catch (InterruptedException e) {
							interrupted = true;
						}
					}
				}
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
				action.run();
			}, "beatoraja-db-shutdown-exit");
			waiter.setDaemon(false);
			waiter.start();
			return waiter;
		}

		private void runCloseAndNotify() {
			try {
				closeAction.run();
			} finally {
				synchronized (lock) {
					closeCompleted = true;
					lock.notifyAll();
				}
			}
		}
	}

	static boolean applyTableUpdate(DatabaseShutdownCoordinator coordinator, TableData td, Runnable applyAction) {
		if (td == null || !coordinator.tryAcquireWorker()) {
			return false;
		}
		try {
			applyAction.run();
			return true;
		} finally {
			coordinator.releaseWorker();
		}
	}

	boolean shutdownDatabases(long joinTimeoutMs) {
		dbShutdown.beginShutdown();
		final ResourceBackfill backfill;
		synchronized (dbShutdown.lock) {
			backfill = resourceBackfill;
		}
		if (backfill != null) {
			backfill.shutdown();
		}
		dbShutdown.closeIfIdle();
		boolean completed = dbShutdown.awaitCloseCompleted(joinTimeoutMs);
		if (!completed) {
			Logger.getGlobal().warning(
					"Database shutdown pending after " + joinTimeoutMs
							+ " ms (timeout or interrupt); deferring final exit until active DB worker completes close "
							+ "(a non-daemon waiter thread keeps the JVM alive while DB close is in flight).");
		}
		return completed;
	}

	DatabaseShutdownCoordinator getDatabaseShutdownCoordinator() {
		return dbShutdown;
	}

	private void closeDatabases() {
		if (infodb != null) {
			try {
				infodb.close();
			} catch (Exception e) {
				Logger.getGlobal().warning("Failed to close SongInformationAccessor: " + e.getMessage());
			}
		}
		GameLauncher.closeSongDatabaseQuietly(songdb);
	}

	/**
	 * Checks charts registered before the resource check existed; idles during play and song updates.
	 * It reads every such chart, so it only runs when background song updates are enabled. Each chart is
	 * checked when played anyway.
	 */
	private void startResourceBackfill() {
		if (!config.isUpdatesong()) {
			return;
		}
		synchronized (dbShutdown.lock) {
			if (disposing || dbShutdown.isDisposing() || getSongDatabase() == null
					|| (resourceBackfill != null && resourceBackfill.isAlive())) {
				return;
			}
			if (!dbShutdown.tryAcquireWorker()) {
				return;
			}
			ResourceBackfill started = new ResourceBackfill(getSongDatabase(),
					() -> songWritesHeld || songUpdates.current() != null,
					text -> messageRenderer.addMessage(text, 5000, Color.CYAN, 1),
					dbShutdown::releaseWorker);
			resourceBackfill = started;
			try {
				started.start();
			} catch (RuntimeException | Error e) {
				resourceBackfill = null;
				dbShutdown.releaseWorker();
				throw e;
			}
		}
	}

	/** 楽曲更新を依頼する。更新中なら、終わってから行う */
	public void updateSong(String path) {
		requestSongUpdate(path, SongUpdateTask.DIFFERENTIAL);
	}

	/** ランチャーで中断した楽曲更新を {@link #create} で続ける。負の値なら続けない。 / Continues an update the launcher stopped; negative for none. */
	void continueSongUpdate(long rebuildTime) {
		continuedSongUpdate = rebuildTime;
	}

	private void requestSongUpdate(String path, long rebuildTime) {
		if (disposing || dbShutdown.isDisposing()) {
			return;
		}
		songUpdates.request(new SongUpdateTask(path, config.getBmsroot(), rebuildTime, () -> songWritesHeld,
				config.isListUnchangedSongFolders()), task -> {
			if (!dbShutdown.tryAcquireWorker()) {
				task.cancel();
				return false;
			}
			try {
				return getSongDatabase().updateSongDatas(task, getInfoDatabase());
			} finally {
				dbShutdown.releaseWorker();
			}
		});
	}

	/** 更新スレッドから呼ばれる */
	private void songUpdateFinished(SongUpdateTask task, boolean completed) {
		barsOutdated = true;
		pendingModSongDbUpdate = true;
		if (completed && !disposing && !dbShutdown.isDisposing()) {
			startResourceBackfill();
		}
	}

	/** 楽曲更新の進捗を選曲画面に表示する(メインスレッド) */
	private void updateSongMessage() {
		final SongUpdateTask task = songUpdates.current();
		if (songMessage != null && task != songMessageTask) {
			songMessage.stop();
			songMessage = null;
		}
		// フォントを作るので、プレイ中は新しく出さない。 / Creating one builds a font; never during play.
		if (task == null || current != selector) {
			return;
		}
		final long now = System.currentTimeMillis();
		if (songMessage == null) {
			final String text = songUpdateText(task);
			songMessage = messageRenderer.addMessage(text, text + "0123456789/()% abcdefghijklmnopqrstuvwxyz", Color.CYAN, 1);
			songMessageTask = task;
			songMessageTime = now;
		} else if (now - songMessageTime >= 200) {
			songMessage.setText(songUpdateText(task));
			songMessageTime = now;
		}
	}

	/** 既存譜面のリソースチェックの進捗を選曲画面に表示する(メインスレッド) */
	private void updateResourceMessage() {
		final ResourceBackfill backfill = resourceBackfill;
		// 楽曲更新中はチェックが止まるので、更新の進捗だけを出す。 / The check waits for song updates, which show their own progress.
		final ResourceBackfill.Progress progress = backfill != null && songUpdates.current() == null ? backfill.progress() : null;
		if (progress == null) {
			if (resourceMessage != null) {
				resourceMessage.stop();
				resourceMessage = null;
			}
			return;
		}
		if (current != selector) {
			return;
		}
		final long now = System.currentTimeMillis();
		if (resourceMessage != null && now - resourceMessageTime < 200) {
			return;
		}
		final String text = "checking song files : " + progress.processed() + " / " + progress.total()
				+ " (" + (int) (progress.processed() * 100L / progress.total()) + "%)";
		if (resourceMessage == null) {
			resourceMessage = messageRenderer.addMessage(text, text + "0123456789", Color.CYAN, 1);
		} else {
			resourceMessage.setText(text);
		}
		resourceMessageTime = now;
	}

	private static String songUpdateText(SongUpdateTask task) {
		final SongUpdateTask.Progress progress = task.progress();
		return "updating folder : " + (task.path() == null ? "ALL" : task.path()) + switch (progress.phase()) {
			case QUEUED, SCANNING -> "  scanning " + progress.found();
			case UPDATING, WAITING -> "  " + progress.processed() + " / " + progress.total()
					+ " (" + (int) (Math.max(0, progress.ratio()) * 100) + "%)";
			case FINISHING, ENDED -> "  finishing";
		};
	}

	public void updateTable(TableBar reader) {
		if (reader == null || reader.getAccessor() == null) {
			return;
		}
		synchronized (dbShutdown.lock) {
			if (disposing || dbShutdown.isDisposing()) {
				return;
			}
			if (updateTable == null || !updateTable.isAlive()) {
				TableUpdateThread started = new TableUpdateThread(reader);
				updateTable = started;
				try {
					started.start();
				} catch (RuntimeException | Error e) {
					updateTable = null;
					throw e;
				}
			} else {
				Logger.getGlobal().warning("難易度表更新中のため、更新要求は取り消されました");
				if (messageRenderer != null) {
					messageRenderer.addMessage("Table update already in progress", 2000, Color.ORANGE, 1);
				}
			}
		}
	}

	static boolean executeTableUpdate(DatabaseShutdownCoordinator shutdown, TableBar bar, MessageRenderer renderer) {
		if (bar == null || bar.getAccessor() == null) {
			return false;
		}
		final String barTitle = bar.getTitle();
		final String tableName = (barTitle != null && !barTitle.isBlank()) ? barTitle : bar.getAccessor().name;
		final Message updating = renderer != null
				? renderer.addMessage("updating table : " + tableName, Color.CYAN, 1)
				: null;
		try {
			final TableData td = bar.getAccessor().read();
			if (td == null || !td.validate()) {
				if (renderer != null) {
					renderer.addMessage("Table update failed : " + tableName, 3000, Color.ORANGE, 1);
				}
				return false;
			}
			final java.util.concurrent.atomic.AtomicBoolean written = new java.util.concurrent.atomic.AtomicBoolean(false);
			final boolean applied = applyTableUpdate(shutdown, td, () -> {
				final TableBar.PreparedTableData prepared = bar.prepareTableData(td);
				if (bar.getAccessor().writeWithResult(td)) {
					bar.commitTableData(prepared);
					written.set(true);
				}
			});
			if (applied && written.get()) {
				if (renderer != null) {
					renderer.addMessage("Table updated : " + tableName, 2500, Color.LIME, 1);
				}
				return true;
			}
			if (shutdown == null || !shutdown.isDisposing()) {
				if (renderer != null) {
					renderer.addMessage("Table update failed : " + tableName, 3000, Color.ORANGE, 1);
				}
			}
			return false;
		} catch (RuntimeException e) {
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "難易度表更新失敗", e);
			if (renderer != null) {
				renderer.addMessage("Table update failed : " + tableName, 3000, Color.ORANGE, 1);
			}
			return false;
		} finally {
			if (updating != null) {
				updating.stop();
			}
		}
	}

	public static String getClientName() {
		return CLIENT_NAME;
	}

	public static String getDisplayVersion() {
		return DISPLAY_VERSION;
	}

	public static String getVersion() {
		return VERSION;
	}

	private static String resolveDisplayVersion() {
		try {
			final java.security.CodeSource source = MainController.class.getProtectionDomain().getCodeSource();
			if (source == null || source.getLocation() == null) {
				return DEFAULT_DISPLAY_VERSION;
			}
			final Path location = Paths.get(source.getLocation().toURI());
			return readManifestDisplayVersion(location);
		} catch (Exception | LinkageError ignored) {
			return DEFAULT_DISPLAY_VERSION;
		}
	}

	static String readManifestDisplayVersion(Path codeLocation) {
		if (codeLocation == null || !java.nio.file.Files.isRegularFile(codeLocation)) {
			return DEFAULT_DISPLAY_VERSION;
		}
		try (java.util.jar.JarFile jar = new java.util.jar.JarFile(codeLocation.toFile())) {
			final java.util.jar.Manifest manifest = jar.getManifest();
			if (manifest == null || manifest.getMainAttributes() == null) {
				return DEFAULT_DISPLAY_VERSION;
			}
			return resolveDisplayVersion(manifest.getMainAttributes().getValue(DISPLAY_VERSION_MANIFEST_HEADER));
		} catch (Exception ignored) {
			return DEFAULT_DISPLAY_VERSION;
		}
	}

	static String resolveDisplayVersion(String manifestValue) {
		if (manifestValue == null) {
			return DEFAULT_DISPLAY_VERSION;
		}
		final String trimmed = manifestValue.trim();
		if (VALID_DISPLAY_VERSION.matcher(trimmed).matches()) {
			return trimmed;
		}
		return DEFAULT_DISPLAY_VERSION;
	}

	abstract class UpdateThread extends Thread {

		protected String message;

		public UpdateThread(String message) {
			this.message = message;
		}
	}

	/**
	 * 難易度表更新用スレッド
	 *
	 * @author exch
	 */
	class TableUpdateThread extends UpdateThread {

		private final TableBar accessor;

		public TableUpdateThread(TableBar bar) {
			super("updating table : " + bar.getAccessor().name);
			accessor = bar;
		}

		public void run() {
			if (executeTableUpdate(dbShutdown, accessor, messageRenderer)) {
				barsOutdated = true;
			}
		}
	}

	public ModHostContext createModHostContext() {
		return new ModHostContext() {
			@Override
			public bms.player.beatoraja.menu.ModMenuRegistry getModMenuRegistry() {
				return getInGameMenuController().getModMenuRegistry();
			}

			@Override
			public MainStateType getCurrentStateType() {
				return current != null ? current.type : null;
			}

			@Override
			public MainState getCurrentState() {
				return current;
			}

			@Override
			public PlayerConfig getPlayerConfig() {
				return player;
			}

			@Override
			public SongDatabaseAccessor getSongDatabase() {
				return MainController.this.getSongDatabase();
			}

			@Override
			public PlayDataAccessor getPlayDataAccessor() {
				return MainController.this.getPlayDataAccessor();
			}

			@Override
			public TableData[] getLoadedTables() {
				return selector != null && selector.getBarManager() != null
						? selector.getBarManager().getTableDataList() : new TableData[0];
			}

			@Override
			public IRStatus[] getIrStatuses() {
				return getIRStatus();
			}

			@Override
			public ModSingleSongIrGate getSingleSongIrGate() {
				return modRuntime.getSingleSongIrGate();
			}

			@Override
			public void closeInGameMenu() {
				closeInGameMenuOnPlayExit();
			}

			@Override
			public void requestStateChange(MainStateType target) {
				if (target != null) {
					changeState(target);
				}
			}

			@Override
			public void showMessage(String text, Color color, int durationMs) {
				if (messageRenderer != null && text != null) {
					messageRenderer.addMessage(text, Math.max(500, durationMs), color != null ? color : Color.WHITE, 0);
				}
			}

			@Override
			public boolean enterSelectBarSession(
					String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars,
					int selectedIndex, ModSelectBarHandler handler) {
				if (selector == null) {
					return false;
				}
				if (current != selector) {
					changeState(MainStateType.MUSICSELECT);
				}
				return modRuntime.enterSelectBarSession(modId, selector, parentTitle, bars, selectedIndex, handler);
			}

			@Override
			public boolean updateSelectBars(
					String modId, String parentTitle, bms.player.beatoraja.select.bar.Bar[] bars, int selectedIndex) {
				return selector != null && modRuntime.updateSelectBars(modId, selector, parentTitle, bars, selectedIndex);
			}

			@Override
			public boolean exitSelectBarSession(String modId) {
				return modRuntime.exitSelectBarSession(modId, selector);
			}

			@Override
			public boolean isSelectBarSessionActive(String modId) {
				return modRuntime.isSelectBarSessionActive(modId);
			}

			@Override
			public boolean enterSelectFilterSession(String modId, bms.player.beatoraja.mod.ModSelectFilter filter) {
				if (selector == null) {
					return false;
				}
				if (current != selector) {
					changeState(MainStateType.MUSICSELECT);
				}
				return modRuntime.enterSelectFilterSession(modId, selector, filter);
			}

			@Override
			public boolean refreshSelectFilter(String modId) {
				return selector != null && modRuntime.refreshSelectFilter(modId, selector);
			}

			@Override
			public boolean exitSelectFilterSession(String modId) {
				return modRuntime.exitSelectFilterSession(modId, selector);
			}

			@Override
			public boolean isSelectFilterSessionActive(String modId) {
				return modRuntime.isSelectFilterSessionActive(modId);
			}

			@Override
			public boolean launchIsolatedPlay(SongData song, ModPlayIsolationPolicy policy, boolean showDecide) {
				if (song == null || song.getPath() == null || song.getPath().isBlank() || resource == null) {
					return false;
				}
				modRuntime.setActivePlayIsolationPolicy(policy);
				// Reuse the already-loaded BMSModel when advancing DECIDE -> PLAY for the exact same chart
				// so WAIT + onStartPlay never re-parses setBMSFile twice (#delivery #1486).
				final SongData loaded = resource.getSongdata();
				final boolean alreadyLoadedSameChart = !showDecide
						&& current == decide
						&& resource.getBMSModel() != null
						&& loaded != null
						&& java.util.Objects.equals(loaded.getPath(), song.getPath())
						&& (song.getSha256() == null || song.getSha256().isBlank()
								|| song.getSha256().equalsIgnoreCase(loaded.getSha256()));
				if (!alreadyLoadedSameChart) {
					resource.clear();
					resource.setSongdata(song);
					if (selector != null) {
						resource.setPlaySide(selector.getSelectedPlaySide());
					}
					if (!resource.setBMSFile(Paths.get(song.getPath()), BMSPlayerMode.PLAY)) {
						modRuntime.notifyChartLoadFailed("BMS_LOAD_FAILED");
						return false;
					}
				}
				changeState(showDecide ? MainStateType.DECIDE : MainStateType.PLAY);
				return true;
			}

			@Override
			public void setActivePlayIsolationPolicy(ModPlayIsolationPolicy policy) {
				modRuntime.setActivePlayIsolationPolicy(policy);
			}

			@Override
			public void clearPlayIsolationPolicy(String ownerModId) {
				modRuntime.clearPlayIsolationPolicy(ownerModId);
			}

			@Override
			public void addLifecycleListener(String modId, ModLifecycleListener listener) {
				modRuntime.addLifecycleListener(modId, listener);
			}

			@Override
			public void removeLifecycleListener(String modId) {
				modRuntime.removeLifecycleListener(modId);
			}

			@Override
			public void postToRenderThread(String modId, Runnable task) {
				modRuntime.postToRenderThread(modId, task);
			}

			@Override
			public boolean requestShortTextInput(
					String modId, String title, String hint, String initialValue, int maxLength,
					Consumer<String> onConfirm, Runnable onCancel) {
				final boolean opened = modRuntime.requestShortTextInput(
						modId, title, hint, initialValue, maxLength, onConfirm, onCancel);
				if (opened && Gdx.input != null && Gdx.input.isCursorCatched()) {
					Gdx.input.setCursorCatched(false);
				}
				return opened;
			}

			@Override
			public boolean isShortTextInputActive() {
				return modRuntime.isShortTextInputActive();
			}

			@Override
			public void cancelShortTextInput(String modId) {
				modRuntime.cancelShortTextInput(modId);
			}

			@Override
			public String getModApiVersion() {
				return bms.player.beatoraja.mod.ModApiVersion.CURRENT;
			}

			@Override
			public java.util.Set<String> getHostCapabilities() {
				return bms.player.beatoraja.mod.ModApiVersion.HOST_CAPABILITIES;
			}

			@Override
			public bms.player.beatoraja.mod.ModHostInfo getHostInfo() {
				final String[] rootsArr = config != null ? config.getBmsroot() : null;
				final java.util.List<String> roots = rootsArr != null
						? java.util.Arrays.stream(rootsArr).filter(java.util.Objects::nonNull).toList()
						: java.util.List.of();
				return new bms.player.beatoraja.mod.ModHostInfo(
						bms.player.beatoraja.mod.ModApiVersion.CURRENT,
						bms.player.beatoraja.mod.ModApiVersion.HOST_CAPABILITIES,
						"beatoraja-e",
						config != null ? config.getPlayername() : "",
						config != null ? config.getSongpath() : "",
						config != null ? config.getTablepath() : "",
						config != null ? config.getSkinpath() : "",
						roots,
						ModJarLoader.resolveModsDirectory());
			}

			@Override
			public boolean isModEnabled(String modId) {
				return modRuntime.isModEnabled(modId);
			}

			@Override
			public long getModEnableGeneration(String modId) {
				return modRuntime.getModEnableGeneration(modId);
			}

			@Override
			public void postToRenderThread(String modId, long expectedGeneration, Runnable task) {
				modRuntime.postToRenderThread(modId, expectedGeneration, task);
			}

			@Override
			public boolean putRootSongFolder(String modId, String folderKey, String title, java.util.List<SongData> orderedSongs) {
				if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()
						|| !modRuntime.isModEnabled(modId)) {
					return false;
				}
				final java.util.List<SongData> snapshot = orderedSongs == null ? java.util.List.of() : java.util.List.copyOf(orderedSongs);
				final Thread rt = renderThread;
				if (rt != null && Thread.currentThread() != rt) {
					final long gen = modRuntime.getModEnableGeneration(modId);
					if (gen <= 0L) {
						return false;
					}
					modRuntime.postToRenderThread(modId, gen, () -> modRuntime.putRootSongFolder(
							modId, folderKey, selector, current == selector, title, snapshot));
					return true;
				}
				return modRuntime.putRootSongFolder(modId, folderKey, selector, current == selector, title, snapshot);
			}

			@Override
			public boolean putRootDirectoryBar(String modId, String folderKey, bms.player.beatoraja.select.bar.Bar bar) {
				if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()
						|| !modRuntime.isModEnabled(modId)) {
					return false;
				}
				final Thread rt = renderThread;
				if (rt != null && Thread.currentThread() != rt) {
					final long gen = modRuntime.getModEnableGeneration(modId);
					if (gen <= 0L) {
						return false;
					}
					modRuntime.postToRenderThread(modId, gen, () -> modRuntime.putRootDirectoryBar(
							modId, folderKey, selector, current == selector, bar));
					return true;
				}
				return modRuntime.putRootDirectoryBar(modId, folderKey, selector, current == selector, bar);
			}

			@Override
			public boolean removeRootDirectoryBar(String modId, String folderKey) {
				if (modId == null || modId.isBlank() || folderKey == null || folderKey.isBlank()) {
					return false;
				}
				final Thread rt = renderThread;
				if (rt != null && Thread.currentThread() != rt) {
					final long gen = modRuntime.getModEnableGeneration(modId);
					if (gen <= 0L) {
						return false;
					}
					modRuntime.postToRenderThread(modId, gen, () -> modRuntime.removeRootDirectoryBar(
							modId, folderKey, selector, current == selector));
					return true;
				}
				return modRuntime.removeRootDirectoryBar(modId, folderKey, selector, current == selector);
			}

			@Override
			public int clearRootDirectoryBars(String modId) {
				if (modId == null || modId.isBlank()) {
					return 0;
				}
				final Thread rt = renderThread;
				if (rt != null && Thread.currentThread() != rt) {
					final long gen = modRuntime.getModEnableGeneration(modId);
					if (gen <= 0L) {
						return 0;
					}
					modRuntime.postToRenderThread(modId, gen, () -> modRuntime.clearRootDirectoryBars(
							modId, selector, current == selector));
					return 1;
				}
				return modRuntime.clearRootDirectoryBars(modId, selector, current == selector);
			}

			@Override
			public java.util.List<SongData> findSongsByHashes(java.util.List<String> hashes) {
				return ModRuntime.findSongsByHashes(MainController.this.getSongDatabase(), hashes);
			}

			@Override
			public bms.player.beatoraja.select.bar.Bar getSelectedBar() {
				return selector != null ? selector.getSelectedBar() : null;
			}

			@Override
			public SongData getSelectedSong() {
				final bms.player.beatoraja.select.bar.Bar selected = selector != null ? selector.getSelectedBar() : null;
				return selected instanceof bms.player.beatoraja.select.bar.SongBar sb ? sb.getSongData() : null;
			}

			@Override
			public SongData getActivePlaySong() {
				return resource != null ? resource.getSongdata() : null;
			}

			@Override
			public Path getModDataDirectory(String modId) {
				return ModRuntime.resolveModDataDirectory(ModJarLoader.resolveModsDirectory(), modId);
			}

			@Override
			public java.util.List<String> getJvmJavaAgentJarNames() {
				return modRuntime.getConfiguredJvmJavaAgentJarNames();
			}

			@Override
			public boolean hasJvmJavaAgentMatching(String token) {
				return modRuntime.hasConfiguredJvmJavaAgentMatching(token);
			}

			@Override
			public java.util.Set<String> getNativeOverrideModIds() {
				return bms.player.beatoraja.mod.ModApiVersion.parseNativeOverrideModIds(
						System.getProperty(bms.player.beatoraja.mod.ModApiVersion.NATIVE_MODS_PROPERTY));
			}
		};
	}

	public static class IRStatus {

		public final IRConfig config;
		public final IRConnection connection;
		public final IRPlayerData player;

		public IRStatus(IRConfig config, IRConnection connection, IRPlayerData player) {
			this.config = config;
			this.connection = connection;
			this.player = player;
		}

		void close() {
			IRConnectionManager.close(connection);
		}
	}
}
