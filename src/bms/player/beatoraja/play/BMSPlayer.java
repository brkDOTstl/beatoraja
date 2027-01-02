package bms.player.beatoraja.play;

import static bms.player.beatoraja.CourseData.CourseDataConstraint.*;
import static bms.player.beatoraja.skin.SkinProperty.*;
import static bms.player.beatoraja.SystemSoundManager.SoundType.*;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.logging.Logger;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;

import bms.model.*;
import bms.player.beatoraja.*;
import bms.player.beatoraja.audio.AbstractAudioDriver;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.AudioConfig.FrequencyType;
import bms.player.beatoraja.input.*;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.menu.ApplyTiming;
import bms.player.beatoraja.menu.PlayHotkeyAction;
import bms.player.beatoraja.menu.PlaySettingKey;
import bms.player.beatoraja.menu.SettingsResolver;
import bms.player.beatoraja.mod.ModLifecycleListener;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.pattern.*;
import bms.player.beatoraja.pattern.LaneShuffleModifier.*;
import bms.player.beatoraja.play.PracticeConfiguration.PracticeProperty;
import bms.player.beatoraja.play.bga.BGAProcessor;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.skin.SkinLoader;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinCatalog;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;

/**
 * BMSプレイヤー本体
 *
 * @author exch
 */
public class BMSPlayer extends MainState {

	private BMSModel model;

	private final PlayerProperty[] players = new PlayerProperty[1];
	/**
	 * BATTLE の 2P のゲージ。判定・レーン描画は 1P と共有する({@link AbstractJudgeManager} が 1P/2P を分けて数える)。
	 * BATTLE でなければ null
	 */
	private BattleGauge battle2P;
	/**
	 * 1P/2P が最後にコンボを切った時間(TIMER_PLAY 基準の ms)。POOR BGA の表示時間の判定(LR2 の OPTION 247/248, 267/268)に使う。
	 * Long.MIN_VALUE はまだ切っていない
	 */
	private final long[] poorLayerTime = { Long.MIN_VALUE, Long.MIN_VALUE };

	/**
	 * BATTLE の 2P のゲージとゲージログ
	 *
	 * @param type 開始時のゲージの種類
	 */
	private record BattleGauge(AbstractGrooveGauge gauge, FloatArray[] gaugelog, int type) {
	}
	/** 打鍵密度などの計算。スキンが読み込み時に登録するので、プレイヤー登録より前から使える / density computations, registered by the skin while it loads, so it exists before the players */
	private final KeyDensityRegistry keyDensity = new KeyDensityRegistry();
	private LaneProperty laneProperty;

	private BGAProcessor bga;


	private int playtime;
	private final PlayTimeTracker playTimeTracker = new PlayTimeTracker();
	private boolean obsPlayEndNotified;

	/**
	 * キー入力用スレッド
	 */
	private KeyInputProccessor keyinput;
	private ControlInputProcessor control;

	private KeySoundProcessor keysound;

	private int assist = 0;

	private ReplayData playinfo = new ReplayData();
	/**
	 * リプレイデータ
	 */
	private ReplayData replay = null;
	private ReplayData chartReplay;
	/** Primary scoring rule id of a replay this build cannot play back; non-null bounces straight back to select. */
	private String unsupportedReplayRule;
	/** Non-null when an explicit replay load failed validation/length checks; bounces straight back to select. */
	private String rejectedReplayReason;

	private volatile int playspeed = 100;

	/**
	 * リプレイHS保存用 STATE READY時に保存
	 */
	private PlayConfig replayConfig;
    private PlayConfig replayConfig2P;
    private PlayConfig restoredHSReplayConfig;
    private PlayConfig restoredBattle2PConfig;
    private SettingsResolver settingsResolver;
    private String activeSkinKey;
    private PlayConfig playSettingsStart;
    private PlayConfig battleSettingsStart;
    private boolean sessionCleared;
    private LaneRenderer battleLaneRenderer;
    private final ModPlayIsolationPolicy playIsolationPolicy;
    private final long playAttemptId;
    private boolean modStartNotified;
    private boolean modCompletionNotified;
    private boolean manuallyAborted;
    private long lastModTelemetryNs;

	static final int TIME_MARGIN = 5000;

	private int state = STATE_PRELOAD;

	public static final int STATE_PRELOAD = 0;
	public static final int STATE_PRACTICE = 1;
	public static final int STATE_PRACTICE_FINISHED = 2;
	public static final int STATE_READY = 3;
	public static final int STATE_PLAY = 4;
	public static final int STATE_FAILED = 5;
	public static final int STATE_FINISHED = 6;

	private long prevtime;

	private PracticeConfiguration practice = new PracticeConfiguration();
	private long starttimeoffset;

	private RhythmTimerProcessor rhythm;
	private boolean preparingSkinPreview;
	private final BMSPlayerRule playRule;
	private long startpressedtime;
	private static final long PREPLAY_RELEASE_US = 1_000_000L;
	private long hotkeyResumeAt;
	private int activeTrainingSpeedPercent = RandomTrainerConfig.SPEED_DEFAULT;
	private int activeTrainingJudgeRank = -1;
	private final int[][] plannedManualOncePattern = new int[2][];
	private final long[] plannedManualOnceVersion = new long[2];
	private boolean manualOnceConsumed;
	/** 判定のキー音・ガイド SE の出力先。null なら本体のオーディオ(スキンプレビューのデモ画面では無音のもの) */
	private AudioDriver keysoundDriver;

	/**
	 * スキンプレビューのデモ画面用。PlayerResource の譜面({@link PlayerResource#getBMSModel()})をそのまま使い、
	 * 譜面オプション・リプレイ・スコアの読み込みは行わない。レーン・判定・ゲージは、スキンを設定した後で
	 * {@link #prepareDemoPlay()} で用意する。
	 *
	 * @param keysound 判定のキー音・ガイド SE の出力先
	 */
	protected BMSPlayer(MainController main, TimerManager timer, PlayerResource resource, AudioDriver keysound) {
		super(main, MainStateType.PLAY, timer, resource);
		this.model = resource.getBMSModel();
		this.keysoundDriver = keysound;
		playtime = model.getLastTime() + TIME_MARGIN;
		playRule = BMSPlayerRule.getBMSPlayerRule(model.getMode());
		playIsolationPolicy = ModPlayIsolationPolicy.NONE;
		playAttemptId = 0L;
	}

	public ModPlayIsolationPolicy getModPlayIsolationPolicy() {
		return playIsolationPolicy != null ? playIsolationPolicy : ModPlayIsolationPolicy.NONE;
	}

	static final String PLAY_PRELOAD_GC_PROPERTY = "beatoraja.playPreloadGc";
	static final String PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY = "beatoraja.playPreloadGcDirectThresholdMB";
	static final long DEFAULT_PRELOAD_GC_DIRECT_THRESHOLD_MB = 32L;

	private static final AtomicBoolean BACKGROUND_RECLAIM_RUNNING = new AtomicBoolean();
	private static final AtomicBoolean BACKGROUND_RECLAIM_PENDING = new AtomicBoolean();

	AudioDriver getKeysoundDriver() {
		return keysoundDriver != null ? keysoundDriver : main.getAudioProcessor();
	}

	public String getPlaySubStateName() {
		return switch (state) {
			case STATE_PRELOAD -> "PRELOAD";
			case STATE_PRACTICE -> "PRACTICE";
			case STATE_PRACTICE_FINISHED -> "PRACTICE_FINISHED";
			case STATE_READY -> "READY";
			case STATE_PLAY -> "PLAY";
			case STATE_FAILED -> "FAILED";
			case STATE_FINISHED -> "FINISHED";
			default -> "UNKNOWN";
		};
	}

	static long preloadGcDirectThresholdBytes() {
		long mb = Long.getLong(PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY, DEFAULT_PRELOAD_GC_DIRECT_THRESHOLD_MB);
		if (mb <= 0L) {
			return 0L;
		}
		return mb > (Long.MAX_VALUE / (1024L * 1024L)) ? Long.MAX_VALUE : mb * 1024L * 1024L;
	}

	static boolean isPlayPreloadGcEnabled(String modeValue) {
		if (modeValue == null || modeValue.isBlank()) {
			return true;
		}
		String m = modeValue.trim().toLowerCase(Locale.ROOT);
		return !"false".equals(m) && !"off".equals(m) && !"0".equals(m);
	}

	static boolean isPlayPreloadGcSyncMode(String modeValue) {
		return modeValue != null && "sync".equalsIgnoreCase(modeValue.trim());
	}

	static boolean shouldRunPreloadGc(boolean enabled, AudioDriver audio) {
		return shouldRunPreloadGc(enabled, audio, preloadGcDirectThresholdBytes());
	}

	static boolean shouldRunPreloadGc(boolean enabled, AudioDriver audio, long directByteThreshold) {
		if (!enabled) {
			return false;
		}
		return !(audio instanceof AbstractAudioDriver<?> driver)
				|| driver.consumePreloadGcIfThresholdReached(directByteThreshold);
	}

	/**
	 * Submits a coalesced, non-blocking off-render-thread reclamation request so invoking
	 * {@code System.gc()} under {@code -XX:+ExplicitGCInvokesConcurrent} never stalls the main
	 * render thread waiting for the G1 concurrent marking cycle to complete.
	 *
	 * @return {@code true} if a new daemon worker was spawned; {@code false} if coalesced into an
	 *         in-flight worker.
	 */
	static boolean requestBackgroundPreloadGc(Runnable gcAction) {
		final Runnable action = gcAction != null ? gcAction : System::gc;
		BACKGROUND_RECLAIM_PENDING.set(true);
		if (!BACKGROUND_RECLAIM_RUNNING.compareAndSet(false, true)) {
			return false;
		}
		final Thread worker = new Thread(() -> runBackgroundPreloadGcLoop(action), "Beatoraja-PreloadDirectReclaim");
		worker.setDaemon(true);
		worker.setPriority(Thread.MIN_PRIORITY);
		worker.start();
		return true;
	}

	private static void runBackgroundPreloadGcLoop(Runnable action) {
		while (true) {
			try {
				while (BACKGROUND_RECLAIM_PENDING.getAndSet(false)) {
					final Object jfrWorker = JfrFrameDiagnostics.beginPhase("BACKGROUND", "preload_gc_worker", "gc");
					try {
						action.run();
					} finally {
						JfrFrameDiagnostics.endPhase(jfrWorker);
					}
				}
			} finally {
				BACKGROUND_RECLAIM_RUNNING.set(false);
			}
			// Re-check pending once after releasing RUNNING so a racing submit is never lost.
			if (!BACKGROUND_RECLAIM_PENDING.get() || !BACKGROUND_RECLAIM_RUNNING.compareAndSet(false, true)) {
				return;
			}
		}
	}

	public BMSPlayer(MainController main, PlayerResource resource) {
		super(main, MainStateType.PLAY);
		this.playIsolationPolicy = main != null ? main.resolvePlayIsolationPolicy() : ModPlayIsolationPolicy.NONE;
		this.playAttemptId = main != null ? main.getCurrentPlayAttemptId() : 0L;
		this.model = resource.getBMSModel();
		BMSPlayerMode autoplay = resource.getPlayMode();
		final PlayerConfig config = resource.getPlayerConfig();

		playinfo.randomoption = config.getRandom();
		playinfo.randomoption2 = config.getRandom2();
		playinfo.doubleoption = config.getDoubleoption();
		// KEY MODE CONVERT。譜面再現・リプレイの指定があれば以下で置き換える
		KeyModeConvert.Setting convertSetting = KeyModeConvert.Setting.of(config);

		ReplayData HSReplay = null;
		boolean replayChartRestored = false;

		if(resource.getChartOption() != null) {
			ReplayData chartOption = resource.getChartOption();
			restoreReplayChart(chartOption);
			replayChartRestored = true;
			// ライバルのオプション再現では変換が記録されていないので、旧 BATTLE 以外はプレイヤー設定のまま
			convertSetting = KeyModeConvert.Setting.fromReplay(chartOption, convertSetting);
			Logger.getGlobal().info("譜面再現 : op1 - " + playinfo.randomoption + " seed1 - " + playinfo.randomoptionseed
					 + " op2 - " + playinfo.randomoption2 + " seed2 - " + playinfo.randomoption2seed + " opdp - "+ playinfo.doubleoption
					 + " random - " + Arrays.toString(playinfo.rand));
		}

		if (autoplay.mode == BMSPlayerMode.Mode.REPLAY) {
			if (resource.getCourseBMSModels() != null) {
				// コースモードのリプレイ読み込み
				if (resource.getCourseReplay().length == 0) {
					// コースモード1曲目の処理
					var replayRule = resource.getRequestedReplayRule() != null
							? resource.getRequestedReplayRule()
							: PrimaryScoringSelection.previewCourse(config, resource.getCourseData(),
									resource.getCourseBMSModels(), config.getLnmode()).effective();
					var loaded = main.getPlayDataAccessor().inspectReplayData(resource.getCourseBMSModels(),
							config.getLnmode(), autoplay.id, resource.getConstraint(), replayRule);
					switch (loaded.status()) {
						case OK -> {
							for (ReplayData rd : loaded.data()) {
								resource.addCourseReplay(rd);
							}
							replay = resource.getCurrentCourseReplay();
						}
						case UNSUPPORTED_RULE -> rejectUnsupportedReplayRule(loaded.unsupportedRule());
						case INVALID -> rejectInvalidReplay();
						case MISSING -> rejectMissingReplay();
					}
				} else {
					// 2曲目以降の処理
					ReplayData[] courseReplays = resource.getCourseReplay();
					if (courseReplays.length != resource.getCourseBMSModels().length) {
						rejectInvalidReplay();
					} else {
						replay = resource.getCurrentCourseReplay();
						if (replay == null) {
							rejectInvalidReplay();
						} else if (!rejectUnsupportedReplay(replay)
								&& (!replay.validate() || isLr2CourseReplayStage(courseReplays[0]) != isLr2CourseReplayStage(replay))) {
							rejectInvalidReplay();
						}
					}
				}
			} else {
				// 1曲モードのリプレイ読み込み
				var replayRule = resource.getRequestedReplayRule() != null
						? resource.getRequestedReplayRule()
						: PrimaryScoringSelection.preview(config, model).effective();
				var loaded = main.getPlayDataAccessor().inspectReplayData(model, config.getLnmode(), autoplay.id, replayRule);
				switch (loaded.status()) {
					case UNSUPPORTED_RULE -> rejectUnsupportedReplayRule(loaded.unsupportedRule());
					case INVALID -> rejectInvalidReplay();
					case MISSING -> rejectMissingReplay();
					case OK -> {
						replay = loaded.data();
						boolean isReplayPatternPlay = false;
						if(main.getInputProcessor().getKeyState(1)) {
							//保存された譜面オプション/Random Seedから譜面再現
							Logger.getGlobal().info("リプレイ再現モード : 譜面");
							restoreReplayChart(replay);
							convertSetting = KeyModeConvert.Setting.fromReplay(replay, KeyModeConvert.Setting.of(config).withoutConvert());
							isReplayPatternPlay = true;
							replayChartRestored = true;
						} else if(main.getInputProcessor().getKeyState(2)) {
							//保存された譜面オプションログから譜面オプション再現
							Logger.getGlobal().info("リプレイ再現モード : オプション");
							playinfo.randomoption = replay.randomoption;
							playinfo.randomoption2 = replay.randomoption2;
							playinfo.doubleoption = KeyModeConvert.normalizeDoubleOption(replay.doubleoption);
							convertSetting = KeyModeConvert.Setting.fromReplay(replay, KeyModeConvert.Setting.of(config).withoutConvert());
							isReplayPatternPlay = true;
							replayChartRestored = true;
						}
						if(main.getInputProcessor().getKeyState(4)) {
							//保存されたHSオプションログからHSオプション再現
							Logger.getGlobal().info("リプレイ再現モード : ハイスピード");
							HSReplay = replay;
							isReplayPatternPlay = true;
						}
						if(isReplayPatternPlay) {
							replay = null;
							autoplay = BMSPlayerMode.PLAY;
							resource.setPlayMode(autoplay);
						}
					}
				}
			}
		}

		boolean score = true;
		boolean manualFixedApplied = false;
		boolean constrainedApplied = false;
		boolean fixedScratchModified = false;
		boolean courseConstraintViolated = false;

		// RANDOM構文処理
		if (model.getRandom() != null && model.getRandom().length > 0) {
			if (autoplay.mode == BMSPlayerMode.Mode.REPLAY) {
				if (replay != null) {
					playinfo.rand = replay.rand;
				}
			} else if (resource.getReplayData().randomoptionseed != -1
					|| resource.getReplayData().fixedLanePattern != null) {
				// この処理はMusicResult、QuickRetry時にのみ通る
				playinfo.rand = resource.getReplayData().rand;
			}

			if(playinfo.rand != null && playinfo.rand.length > 0) {
				final BMSModel selected = resource.loadBMSModel(playinfo.rand);
				if (selected != null) {
					model = selected;
					// 暫定処置
					BMSModelUtils.setStartNoteTime(model, 1000);
					BMSPlayerRule.validate(model);
				}
			}
			playinfo.rand = model.getRandom();
			Logger.getGlobal().info("譜面分岐 : " + Arrays.toString(playinfo.rand));
		}
		// 通常プレイの場合は最後のノーツ、オートプレイの場合はBG/BGAを含めた最後のノーツ
		playtime = (autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY ? model.getLastTime() : model.getLastNoteTime()) + TIME_MARGIN;

		if (autoplay.mode == BMSPlayerMode.Mode.REPLAY) applyChartModifiers(autoplay, config);

		if (autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY) {
			if (config.isBpmguide() && (model.getMinBPM() < model.getMaxBPM())) {
				// BPM変化がなければBPMガイドなし
				assist = Math.max(assist, 1);
				score = false;
			}

			applyChartModifiers(autoplay, config);
			if (assist > 0) score = false;
		}

		Logger.getGlobal().info("譜面オプション設定");
		if (replay != null && replay.pattern != null) {
			// リプレイ譜面再現(PatternModifyLog使用。旧verとの互換性維持用)
			final KeyModeConvert.Setting legacyConvert = KeyModeConvert.Setting.fromReplay(replay, KeyModeConvert.Setting.NONE)
					.effective(model.getMode());
			if(legacyConvert.convert() == KeyModeConvert.SEVEN_TO_NINE) {
				model.setMode(Mode.POPN_9K);
			}
			legacyConvert.writeTo(playinfo);
			PatternModifier.modify(model, Arrays.asList(replay.pattern));
			Logger.getGlobal().info("リプレイデータから譜面再現 : PatternModifyLog");
		} else if (autoplay.mode != BMSPlayerMode.Mode.PRACTICE) {

			// リプレイデータからのoption/seed再現
			ReplayData rd = null;
			if(replay != null) {
				rd = replay;
				Logger.getGlobal().info("リプレイデータから譜面再現 : option/seed");
			} else if(resource.getReplayData().randomoptionseed != -1
					|| resource.getReplayData().fixedLanePattern != null) {
				rd = resource.getReplayData();
				Logger.getGlobal().info("前回プレイ時の譜面再現");
			}
			if (rd != null) {
				playinfo.randomoption = rd.randomoption;
				playinfo.randomoptionseed = rd.randomoptionseed;
				playinfo.randomoption2 = rd.randomoption2;
				playinfo.randomoption2seed = rd.randomoption2seed;
				playinfo.randomAlgorithm = rd.randomAlgorithm;
				playinfo.doubleoption = KeyModeConvert.normalizeDoubleOption(rd.doubleoption);
				playinfo.arrangementMode = rd.arrangementMode;
				playinfo.arrangementModes = ReplayData.copyArrangementModes(rd.arrangementModes);
				playinfo.fixedLanePattern = ReplayData.copyLanePattern(rd.fixedLanePattern);
				playinfo.fixedLaneIncludeScratch = rd.fixedLaneIncludeScratch;
				convertSetting = KeyModeConvert.Setting.fromReplay(rd, KeyModeConvert.Setting.of(config).withoutConvert());
			}

			// KEY MODE CONVERT。譜面オプション(RANDOM)は変換の種類に応じて変換の前か後に掛ける
			final Mode sourceMode = model.getMode();
			final KeyModeConvert.Setting convert = convertSetting.effective(sourceMode);
			final Mode targetMode = convert.target(sourceMode);
			final boolean randomAfterConvert = targetMode != null
					&& convert.convert().randomStage() == KeyModeConvert.RandomStage.AFTER_CONVERT;
			final Mode randomMode = randomAfterConvert ? targetMode : sourceMode;
			final ModeModifier convertModifier = keyModeConvertModifier(convert, config, rd != null ? rd : chartReplay);

			boolean courseHasClass = false;
			boolean courseHasMirror = false;
			if (resource.getCourseBMSModels() != null && resource.getConstraint() != null) {
				for (CourseData.CourseDataConstraint c : resource.getConstraint()) {
					if (c == CourseData.CourseDataConstraint.CLASS) {
						courseHasClass = true;
					} else if (c == CourseData.CourseDataConstraint.MIRROR) {
						courseHasMirror = true;
					}
				}
			}
			final boolean restrictedCourseArrangement = courseHasClass || courseHasMirror;

			final RandomTrainerConfig rtc = config.getRandomTrainer();
			final boolean replayHasFixed = playinfo.fixedLanePattern != null;
			final boolean liveTrainerArrangement = !replayHasFixed && !replayChartRestored && rd == null
					&& !restrictedCourseArrangement
					&& autoplay.mode == BMSPlayerMode.Mode.PLAY && rtc.isArrangementActive();
			final int[][] liveAppliedFixed = liveTrainerArrangement ? new int[randomMode.player][] : null;
			final String[] liveAppliedModes = liveTrainerArrangement ? new String[randomMode.player] : null;
			boolean anyLiveFixedApplied = false;

			final boolean seedRestored = rd != null || playinfo.randomoptionseed != -1 || playinfo.randomoption2seed != -1;
			final PrimaryScoringSelection liveSelectionForRandom = seedRestored ? null
					: PrimaryScoringSelection.resolve(config.getPrimaryScoringRule(resource.getOriginalMode()), model, resource, config.getGauge());
			final boolean useLr2StaticRandom = shouldUseLr2StaticRandom(seedRestored, playinfo.randomAlgorithm, targetMode, liveSelectionForRandom);
			boolean appliedLr2StaticRandom = false;

			Array<PatternModifier> mods = new Array<PatternModifier>();
			if (randomAfterConvert) {
				mods.add(convertModifier);
			}
			// DP譜面オプション
			FixedLaneShuffleModifier fixed2P = null;
			if(randomMode.player == 2) {
				if (playinfo.doubleoption == 1) {
					mods.add(new PlayerFlipModifier());
				}
				Logger.getGlobal().info("譜面オプション(DP) :  " + playinfo.doubleoption);

				if (replayHasFixed) {
					final int expected = FixedLaneShuffleModifier.expectedKeyCount(randomMode, 1, playinfo.fixedLaneIncludeScratch);
					if (playinfo.fixedLanePattern.length > 1
							&& FixedLaneShuffleModifier.isValidPermutation(playinfo.fixedLanePattern[1], expected)) {
						fixed2P = new FixedLaneShuffleModifier(1, playinfo.fixedLaneIncludeScratch, playinfo.fixedLanePattern[1]);
						if (RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM.name().equals(sideArrangementMode(playinfo, 1))) {
							constrainedApplied = true;
						} else {
							manualFixedApplied = true;
						}
						if (playinfo.fixedLaneIncludeScratch) fixedScratchModified = true;
					}
				} else if (liveTrainerArrangement) {
					final boolean incScratch = rtc.isIncludeScratch();
					final int expected = FixedLaneShuffleModifier.expectedKeyCount(randomMode, 1, incScratch);
					final TrainerPermutationResolution resolved = resolveTrainerPermutationDetailed(
							rtc, randomMode, 1, incScratch, expected, playinfo);
					final int[] perm = resolved != null ? resolved.permutation() : null;
					if (perm != null) {
						if (resolved.usesPendingManualOnce()) {
							plannedManualOncePattern[1] = perm.clone();
							plannedManualOnceVersion[1] = resolved.manualOnceVersion();
						}
						fixed2P = new FixedLaneShuffleModifier(1, incScratch, perm);
						liveAppliedFixed[1] = perm.clone();
						final RandomTrainerConfig.ArrangementMode sideMode = rtc.getArrangementMode(1);
						liveAppliedModes[1] = sideMode.name();
						rtc.recordRecentPattern(1, perm);
						anyLiveFixedApplied = true;
						if (sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM) {
							constrainedApplied = true;
						} else {
							manualFixedApplied = true;
						}
						if (incScratch) fixedScratchModified = true;
					}
				}
				if (fixed2P != null) {
					mods.add(fixed2P);
					Logger.getGlobal().info("固定/制約譜面オプション(2P) : " + Arrays.toString(fixed2P.getKeyPermutation()));
				} else {
					PatternModifier pm = PatternModifier.create(playinfo.randomoption2, 1, randomMode, config, useLr2StaticRandom);
					if (pm instanceof LaneRandomShuffleModifier lrm && lrm.isLr2Mt19937()) {
						appliedLr2StaticRandom = true;
					}
					if(playinfo.randomoption2seed != -1) {
						pm.setSeed(playinfo.randomoption2seed);
					} else {
						playinfo.randomoption2seed = pm.getSeed();
					}
					mods.add(pm);
					Logger.getGlobal().info("譜面オプション(2P) :  " + playinfo.randomoption2 + ", Seed : " + playinfo.randomoption2seed);
				}
			}

			// SP譜面オプション
			FixedLaneShuffleModifier fixed1P = null;
			if (replayHasFixed) {
				final int expected = FixedLaneShuffleModifier.expectedKeyCount(randomMode, 0, playinfo.fixedLaneIncludeScratch);
				if (playinfo.fixedLanePattern.length > 0
						&& FixedLaneShuffleModifier.isValidPermutation(playinfo.fixedLanePattern[0], expected)) {
					fixed1P = new FixedLaneShuffleModifier(0, playinfo.fixedLaneIncludeScratch, playinfo.fixedLanePattern[0]);
					if (RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM.name().equals(sideArrangementMode(playinfo, 0))) {
						constrainedApplied = true;
					} else {
						manualFixedApplied = true;
					}
					if (playinfo.fixedLaneIncludeScratch) fixedScratchModified = true;
				}
			} else if (liveTrainerArrangement) {
				final boolean incScratch = rtc.isIncludeScratch();
				final int expected = FixedLaneShuffleModifier.expectedKeyCount(randomMode, 0, incScratch);
				final TrainerPermutationResolution resolved = resolveTrainerPermutationDetailed(
						rtc, randomMode, 0, incScratch, expected, playinfo);
				final int[] perm = resolved != null ? resolved.permutation() : null;
				if (perm != null) {
					if (resolved.usesPendingManualOnce()) {
						plannedManualOncePattern[0] = perm.clone();
						plannedManualOnceVersion[0] = resolved.manualOnceVersion();
					}
					fixed1P = new FixedLaneShuffleModifier(0, incScratch, perm);
					liveAppliedFixed[0] = perm.clone();
					final RandomTrainerConfig.ArrangementMode sideMode = rtc.getArrangementMode(0);
					liveAppliedModes[0] = sideMode.name();
					rtc.recordRecentPattern(0, perm);
					anyLiveFixedApplied = true;
					if (sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM) {
						constrainedApplied = true;
					} else {
						manualFixedApplied = true;
					}
					if (incScratch) fixedScratchModified = true;
				}
			}
			if (fixed1P != null) {
				mods.add(fixed1P);
				Logger.getGlobal().info("固定/制約譜面オプション(1P) : " + Arrays.toString(fixed1P.getKeyPermutation()));
			} else {
				PatternModifier pm = PatternModifier.create(playinfo.randomoption, 0, randomMode, config, useLr2StaticRandom);
				if (pm instanceof LaneRandomShuffleModifier lrm && lrm.isLr2Mt19937()) {
					appliedLr2StaticRandom = true;
				}
				if(playinfo.randomoptionseed != -1) {
					pm.setSeed(playinfo.randomoptionseed);
				} else {
					playinfo.randomoptionseed = pm.getSeed();
				}
				mods.add(pm);
				Logger.getGlobal().info("譜面オプション(1P) :  " + playinfo.randomoption + ", Seed : " + playinfo.randomoptionseed);
			}
			playinfo.randomAlgorithm = appliedLr2StaticRandom ? LR2Random.ALGORITHM_LR2_MT19937 : null;
			if (anyLiveFixedApplied) {
				playinfo.arrangementModes = liveAppliedModes;
				playinfo.arrangementMode = constrainedApplied
						? RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM.name()
						: RandomTrainerConfig.ArrangementMode.MANUAL_FIXED.name();
				playinfo.fixedLaneIncludeScratch = rtc.isIncludeScratch();
				playinfo.fixedLanePattern = liveAppliedFixed;
			}
			if (restrictedCourseArrangement
					&& !isCourseArrangementPermissible(
							courseHasClass, courseHasMirror, randomMode,
							fixed1P, playinfo.randomoption, fixed2P, playinfo.randomoption2, playinfo.doubleoption)) {
				courseConstraintViolated = true;
				score = false;
				Logger.getGlobal().warning("Course arrangement constraint violated ("
						+ (courseHasClass ? "CLASS" : "MIRROR") + "); revoking score/replay/IR eligibility");
			}

			if (convertModifier != null && !randomAfterConvert) {
				mods.add(convertModifier);
			}
			if (convertModifier != null) {
				Logger.getGlobal().info("KEY MODE CONVERT : " + convert.convert() + " (" + sourceMode + " -> " + targetMode + ")");
			}

			int[][] patternArray = new int[randomMode.player][];

			for(PatternModifier mod : mods) {
				mod.modify(model);
				if(mod.getAssistLevel() != PatternModifier.AssistLevel.NONE) {
					Logger.getGlobal().info("アシスト譜面オプションが選択されました");
					assist = Math.max(assist, mod.getAssistLevel() == PatternModifier.AssistLevel.ASSIST ? 2 : 1);
					score = false;
				}

				if (mod instanceof LaneShuffleModifier lmod){
					if(lmod.isToDisplay()){
						patternArray[lmod.player] = lmod.getRandomPattern(model.getMode());
					}
				}
			}
//			playinfo.pattern = pattern.toArray(new PatternModifyLog[pattern.size()]);
			playinfo.laneShufflePattern = patternArray;

		}

		if (autoplay.mode == BMSPlayerMode.Mode.PLAY) {
			final RandomTrainerConfig rtc = config.getRandomTrainer();
			activeTrainingSpeedPercent = rtc.getTrainingSpeedPercent();
			activeTrainingJudgeRank = rtc.getTrainingJudgeRank();
			if (activeTrainingSpeedPercent != RandomTrainerConfig.SPEED_DEFAULT) {
				BMSModelUtils.changeFrequency(model, activeTrainingSpeedPercent / 100f);
				playtime = model.getLastNoteTime() + TIME_MARGIN;
			}
			if (activeTrainingJudgeRank >= 0) {
				model.setJudgerank(activeTrainingJudgeRank);
			}
		}

		if(HSReplay != null && HSReplay.config != null) {
			//保存されたHSオプションログからHSオプション再現（プロフィール本体は上書きしない）
			restoredHSReplayConfig = HSReplay.config.clone();
			restoredHSReplayConfig.normalizeLaneCover(true);
			restoredBattle2PConfig = HSReplay.config2P != null ? HSReplay.config2P.clone() : HSReplay.config.clone();
			restoredBattle2PConfig.normalizeLaneCover(true);
		}

		Logger.getGlobal().info("ゲージ設定");
		if(replay != null) {
			for(int count = (main.getInputProcessor().getKeyState(5) ? 1 : 0) + (main.getInputProcessor().getKeyState(3) ? 2 : 0);count > 0; count--) {
				if (replay.gauge != GrooveGauge.HAZARD && replay.gauge != GrooveGauge.EXHARDCLASS) {
					replay.gauge++;
				}
			}
		}
		if(replay != null && main.getInputProcessor().getKeyState(5)) {
		}
		var selection = replay != null ? PrimaryScoringSelection.resolveReplay(replay, model, resource)
				: PrimaryScoringSelection.resolve(config.getPrimaryScoringRule(resource.getOriginalMode()), model, resource, config.getGauge());
		resource.setPrimaryScoringSelection(selection);
		Logger.getGlobal().info("Primary scoring: " + selection.requested().id() + " -> " + selection.effective().id()
				+ (selection.reason().isEmpty() ? "" : " (" + selection.reason() + ")"));
		playRule = selection.isStandard() ? BMSPlayerRule.getBMSPlayerRule(model.getMode()) : selection.effective().scoreRule();
		prepareScoringSettings(config);
		for (var rule : SecondaryScoringRule.values()) resource.setScoringEligibility(rule,
				ScoringEligibility.resolve(rule, resource.getScoringConfig(), score, assist,
						autoplay.mode != BMSPlayerMode.Mode.PRACTICE));
		var eligibility = resource.getScoringEligibility(selection.effective());
		assist = eligibility.assist();
		score = eligibility.updateScore();
		Logger.getGlobal().info("アシストレベル : " + assist + " - スコア保存 : " + score);

		if (isReplayRejected() || courseConstraintViolated) score = false;
		resource.setUpdateScore(score);
		resource.setUpdateCourseScore(resource.isUpdateCourseScore() && score);
		final PlayProvenance provenance = courseConstraintViolated
				? PlayProvenance.courseConstraintViolation(playinfo.fixedLanePattern)
				: PlayProvenance.resolve(
						config.getRandomTrainer(),
						manualFixedApplied,
						constrainedApplied,
						fixedScratchModified,
						assist,
						activeTrainingSpeedPercent != RandomTrainerConfig.SPEED_DEFAULT,
						activeTrainingJudgeRank >= 0,
						playinfo.fixedLanePattern);
		resource.recordStageProvenance(provenance);
		final int difficulty = resource.getSongdata() != null ? resource.getSongdata().getDifficulty() : 0;
		resource.getSongdata().setBMSModel(model);
		resource.getSongdata().setDifficulty(difficulty);
	}

	/**
	 * Marks a replay recorded with a primary scoring rule this build no longer implements. The player then never
	 * plays it, never records a score and leaves the replay file untouched.
	 */
	private boolean rejectUnsupportedReplay(ReplayData rd) {
		final String unsupported = PrimaryScoringSelection.unsupportedReplayRule(rd);
		if (unsupported == null) return false;
		rejectUnsupportedReplayRule(unsupported);
		return true;
	}

	private static boolean isLr2CourseReplayStage(ReplayData rd) {
		return rd != null && SecondaryScoringRule.LR2.id().equals(rd.primaryScoringRuleId);
	}

	private void rejectUnsupportedReplayRule(String ruleId) {
		if (ruleId == null) return;
		if (unsupportedReplayRule == null) {
			unsupportedReplayRule = ruleId;
			final String message = PrimaryScoringSelection.unsupportedReplayMessage(ruleId);
			rejectedReplayReason = message;
			Logger.getGlobal().warning(message);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(message, 3000, com.badlogic.gdx.graphics.Color.ORANGE, 1);
			}
		}
	}

	private void rejectInvalidReplay() {
		if (rejectedReplayReason == null) {
			final String message = PrimaryScoringSelection.invalidReplayMessage();
			rejectedReplayReason = message;
			Logger.getGlobal().warning(message);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(message, 3000, com.badlogic.gdx.graphics.Color.ORANGE, 1);
			}
		}
	}

	private void rejectMissingReplay() {
		if (rejectedReplayReason == null) {
			final String message = PrimaryScoringSelection.missingReplayMessage();
			rejectedReplayReason = message;
			Logger.getGlobal().warning(message);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(message, 3000, com.badlogic.gdx.graphics.Color.ORANGE, 1);
			}
		}
	}

	private boolean isReplayRejected() {
		return unsupportedReplayRule != null || rejectedReplayReason != null;
	}

	/** Primary scoring rule id of the rejected replay, or {@code null} when the replay (if any) is playable. */
	String unsupportedReplayRule() {
		return unsupportedReplayRule;
	}

	/** Rejection message for an unsupported or invalid replay, or {@code null} when playable. */
	String rejectedReplayReason() {
		return rejectedReplayReason;
	}

	record TrainerPermutationResolution(int[] permutation, boolean usesPendingManualOnce, long manualOnceVersion) {
	}

	static int[] resolveTrainerPermutation(
			RandomTrainerConfig rtc, Mode randomMode, int side, boolean incScratch, int expected, ReplayData playinfo) {
		final TrainerPermutationResolution resolved = resolveTrainerPermutationDetailed(
				rtc, randomMode, side, incScratch, expected, playinfo);
		return resolved != null ? resolved.permutation() : null;
	}

	static TrainerPermutationResolution resolveTrainerPermutationDetailed(
			RandomTrainerConfig rtc, Mode randomMode, int side, boolean incScratch, int expected, ReplayData playinfo) {
		if (rtc == null || expected <= 0) {
			return null;
		}
		final RandomTrainerConfig.ArrangementMode sideMode = rtc.getArrangementMode(side);
		if (sideMode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED) {
			final int[] candidate = rtc.getFixedLanes(side);
			if (FixedLaneShuffleModifier.isValidPermutation(candidate, expected)) {
				return new TrainerPermutationResolution(candidate, false, 0L);
			}
			Logger.getGlobal().warning("Manual fixed lane arrangement invalid for side " + (side + 1)
					+ "P (expected " + expected + " lanes); falling back to standard option");
			return null;
		}
		if (sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM) {
			final boolean toolboxRandomPolicy = rtc.isLockRandom(side) || rtc.isGroupColor(side);
			if (toolboxRandomPolicy) {
				final int rawOption = playinfo != null
						? (side == 1 ? playinfo.randomoption2 : playinfo.randomoption) : 0;
				final boolean sideIsRandom = randomMode != null
						&& bms.player.beatoraja.pattern.Random.getRandom(rawOption, randomMode)
								== bms.player.beatoraja.pattern.Random.RANDOM;
				if (!sideIsRandom) {
					return null;
				}
				// Pure planning only: consumption of pendingManualOnce is deferred to STATE_PLAY
				// via consumePlannedManualOnce() so cancelling during preload/READY preserves it.
				if (rtc.isLockRandom(side) && rtc.isPendingManualOnce(side)) {
					final int[] fixed = rtc.getFixedLanes(side);
					if (FixedLaneShuffleModifier.isValidPermutation(fixed, expected)
							&& honorsLockedPositions(fixed, rtc.getLockedPositions(side))) {
						return new TrainerPermutationResolution(fixed, true, rtc.getManualOnceVersion(side));
					}
				}
			}
			long seed = playinfo != null ? (side == 0 ? playinfo.randomoptionseed : playinfo.randomoption2seed) : -1L;
			if (seed == -1) {
				seed = (long) (Math.random() * 65536 * 256);
				if (playinfo != null) {
					if (side == 0) {
						playinfo.randomoptionseed = seed;
					} else {
						playinfo.randomoption2seed = seed;
					}
				}
			}
			if (rtc.isGroupColor(side)) {
				int[] base = rtc.getFixedLanes(side);
				if (!FixedLaneShuffleModifier.isValidPermutation(base, expected)) {
					base = new int[expected];
					for (int i = 0; i < expected; i++) {
						base[i] = i;
					}
				}
				final int[] keyColors = RandomTrainerConfig.keyColorGroups(randomMode, side, incScratch);
				final int[] candidate = RandomTrainerConfig.generateGroupPermutation(
						base, rtc.getLockedPositions(side), keyColors, seed);
				if (FixedLaneShuffleModifier.isValidPermutation(candidate, expected)) {
					return new TrainerPermutationResolution(candidate, false, 0L);
				}
				Logger.getGlobal().warning("Group constrained random arrangement unsatisfiable for side " + (side + 1)
						+ "P (expected " + expected + " lanes); falling back to standard option");
				return null;
			}
			final int[] colorGroups = rtc.isSameColor(side)
					? RandomTrainerConfig.keyColorGroups(randomMode, side, incScratch)
					: null;
			final int[] candidate = RandomTrainerConfig.generateConstrainedPermutation(
					expected, rtc.getLockedPositions(side), rtc.getMaxOriginalPositions(), colorGroups, seed);
			if (FixedLaneShuffleModifier.isValidPermutation(candidate, expected)) {
				return new TrainerPermutationResolution(candidate, false, 0L);
			}
			Logger.getGlobal().warning("Constrained random arrangement unsatisfiable for side " + (side + 1)
					+ "P (expected " + expected + " lanes); falling back to standard option");
			return null;
		}
		return null;
	}

	/**
	 * Consumes any one-shot {@code pendingManualOnce} arrangement planned during construction once
	 * this stage actually enters {@link #STATE_PLAY}. Cancelling during preload/READY skips this
	 * call so the arrangement stays armed for the next play; editing a new arrangement during
	 * preload/READY mismatches the planned pattern/version and is likewise preserved.
	 */
	boolean consumePlannedManualOnce() {
		if (manualOnceConsumed) {
			return false;
		}
		manualOnceConsumed = true;
		final PlayerConfig config = resource != null ? resource.getPlayerConfig() : null;
		final RandomTrainerConfig rtc = config != null ? config.getRandomTrainer() : null;
		if (rtc == null || plannedManualOncePattern == null || plannedManualOnceVersion == null) {
			return false;
		}
		boolean consumedAny = false;
		final int limit = Math.min(plannedManualOncePattern.length, plannedManualOnceVersion.length);
		for (int side = 0; side < limit; side++) {
			final int[] planned = plannedManualOncePattern[side];
			if (planned == null) {
				continue;
			}
			if (consumePlannedManualOnceForSide(rtc, side, planned, plannedManualOnceVersion[side])) {
				consumedAny = true;
			}
		}
		return consumedAny;
	}

	boolean hasPlannedManualOnce(int side) {
		return plannedManualOncePattern != null
				&& side >= 0 && side < plannedManualOncePattern.length
				&& plannedManualOncePattern[side] != null;
	}

	static boolean consumePlannedManualOnceForSide(
			RandomTrainerConfig rtc, int side, int[] plannedPattern, long plannedVersion) {
		if (rtc == null || plannedPattern == null) {
			return false;
		}
		if (!rtc.isLockRandom(side) || !rtc.isPendingManualOnce(side)) {
			return false;
		}
		if (rtc.getManualOnceVersion(side) != plannedVersion) {
			return false;
		}
		if (!Arrays.equals(rtc.getFixedLanes(side), plannedPattern)) {
			return false;
		}
		rtc.setPendingManualOnce(side, false);
		return true;
	}

	private static boolean honorsLockedPositions(int[] perm, int[] locks) {
		if (locks == null) {
			return true;
		}
		for (int i = 0; i < locks.length; i++) {
			if (locks[i] >= 0 && (i >= perm.length || perm[i] != locks[i])) {
				return false;
			}
		}
		return true;
	}

	private static final int LAYOUT_NORMAL = 0;
	private static final int LAYOUT_MIRROR = 1;
	private static final int LAYOUT_OTHER = 2;

	static boolean isIdentityPermutation(int[] perm) {
		if (perm == null || perm.length == 0) {
			return false;
		}
		for (int i = 0; i < perm.length; i++) {
			if (perm[i] != i) {
				return false;
			}
		}
		return true;
	}

	static boolean isMirrorPermutation(int[] perm) {
		if (perm == null || perm.length == 0) {
			return false;
		}
		for (int i = 0; i < perm.length; i++) {
			if (perm[i] != perm.length - 1 - i) {
				return false;
			}
		}
		return true;
	}

	private static int classifyEffectiveSideLayout(FixedLaneShuffleModifier fixed, int rawOption, Mode randomMode) {
		if (fixed == null) {
			final bms.player.beatoraja.pattern.Random opt = bms.player.beatoraja.pattern.Random.getRandom(rawOption, randomMode);
			if (opt == bms.player.beatoraja.pattern.Random.IDENTITY) {
				return LAYOUT_NORMAL;
			}
			if (opt == bms.player.beatoraja.pattern.Random.MIRROR) {
				return LAYOUT_MIRROR;
			}
			return LAYOUT_OTHER;
		}
		if (fixed.isScratchLaneModify) {
			return LAYOUT_OTHER;
		}
		final int[] perm = fixed.getKeyPermutation();
		if (isIdentityPermutation(perm)) {
			return LAYOUT_NORMAL;
		}
		if (isMirrorPermutation(perm)) {
			return LAYOUT_MIRROR;
		}
		return LAYOUT_OTHER;
	}

	static boolean isCourseArrangementPermissible(
			boolean courseHasClass,
			boolean courseHasMirror,
			Mode randomMode,
			FixedLaneShuffleModifier fixed1P,
			int randomOption1P,
			FixedLaneShuffleModifier fixed2P,
			int randomOption2P,
			int doubleOption) {
		if (!courseHasClass && !courseHasMirror) {
			return true;
		}
		final int side0 = classifyEffectiveSideLayout(fixed1P, randomOption1P, randomMode);
		if (randomMode != null && randomMode.player == 2) {
			final int side1 = classifyEffectiveSideLayout(fixed2P, randomOption2P, randomMode);
			if (courseHasClass) {
				return side0 == LAYOUT_NORMAL && side1 == LAYOUT_NORMAL && doubleOption == 0;
			}
			return (side0 == LAYOUT_NORMAL && side1 == LAYOUT_NORMAL && doubleOption == 0)
					|| (side0 == LAYOUT_MIRROR && side1 == LAYOUT_MIRROR && doubleOption == 1);
		}
		if (courseHasClass) {
			return side0 == LAYOUT_NORMAL;
		}
		return side0 == LAYOUT_NORMAL || side0 == LAYOUT_MIRROR;
	}

	private static String sideArrangementMode(ReplayData rd, int side) {
		if (rd == null) {
			return null;
		}
		return (rd.arrangementModes != null && side >= 0 && side < rd.arrangementModes.length && rd.arrangementModes[side] != null)
				? rd.arrangementModes[side]
				: rd.arrangementMode;
	}

	static long packScoreSeed(int playerCount, long seed1, long seed2) {
		if (playerCount == 2) {
			if (seed1 < 0 && seed2 < 0) {
				return seed2 * LR2Random.SEED_PACK_MODULUS + seed1;
			}
			return Math.max(0L, seed2) * LR2Random.SEED_PACK_MODULUS + Math.max(0L, seed1);
		}
		return seed1;
	}

	static boolean shouldUseLr2StaticRandom(boolean seedRestored, String restoredAlgorithm, Mode targetMode,
			PrimaryScoringSelection liveSelection) {
		if (seedRestored) {
			return LR2Random.isLr2Algorithm(restoredAlgorithm);
		}
		return targetMode == null && liveSelection != null && liveSelection.effective() == SecondaryScoringRule.LR2;
	}

	/** Replay modifiers are restored without changing the user's current configuration. */
	private void restoreReplayChart(ReplayData source) {
		chartReplay = source;
		playinfo.randomoption = source.randomoption;
		playinfo.randomoptionseed = source.randomoptionseed;
		playinfo.randomoption2 = source.randomoption2;
		playinfo.randomoption2seed = source.randomoption2seed;
		playinfo.randomAlgorithm = source.randomAlgorithm;
		playinfo.doubleoption = KeyModeConvert.normalizeDoubleOption(source.doubleoption);
		playinfo.rand = source.rand;
		playinfo.chartModifiers = source.chartModifiers;
		playinfo.arrangementMode = source.arrangementMode;
		playinfo.arrangementModes = ReplayData.copyArrangementModes(source.arrangementModes);
		playinfo.fixedLanePattern = ReplayData.copyLanePattern(source.fixedLanePattern);
		playinfo.fixedLaneIncludeScratch = source.fixedLaneIncludeScratch;
	}

	private void prepareScoringSettings(PlayerConfig config) {
		String algorithm = config.getPlayConfig(resource.getOriginalMode()).getPlayconfig().getJudgetype();
		if (replay != null) {
			if (JudgeAlgorithm.isKnown(replay.judgeAlgorithm)) algorithm = replay.judgeAlgorithm;
			else if (replay.config != null && JudgeAlgorithm.isKnown(replay.config.getJudgetype())) algorithm = replay.config.getJudgetype();
		}
		playinfo.judgeAlgorithm = algorithm;
		resource.setScoringJudgeAlgorithm(resource.getPlayMode().mode == BMSPlayerMode.Mode.PRACTICE
				? null : JudgeAlgorithm.valueOf(algorithm));
		playinfo.scoringSettings = replay != null && replay.scoringSettings != null
				? replay.scoringSettings : ReplayData.ScoringSettings.capture(config);
		resource.setScoringSettings(resource.getPlayMode().mode == BMSPlayerMode.Mode.PRACTICE ? null : playinfo.scoringSettings,
				replay != null ? replay.gauge : config.getGauge());
	}

	/**
	 * KEY MODE CONVERT の設定を playinfo に記録し、変換を掛ける場合はその modifier を返す。
	 * 変換は元のキーモードでのレーンオプションの後に掛ける(RandomStage による)。
	 * 7to9 連打回避のしきい値は保存された値があればそれを使い、プレイヤー設定は変更しない
	 *
	 * @param setting 掛ける変換。譜面のモードで掛けられない場合は OFF にする
	 * @param saved 再現元のリプレイ。なければ null
	 */
	private ModeModifier keyModeConvertModifier(KeyModeConvert.Setting setting, PlayerConfig config, ReplayData saved) {
		final KeyModeConvert.Setting effective = setting.effective(model.getMode());
		effective.writeTo(playinfo);
		playinfo.sevenToNineHranThresholdBPM = saved != null && saved.sevenToNineHranThresholdBPM != null
				? saved.sevenToNineHranThresholdBPM : config.getHranThresholdBPM();
		return effective.target(model.getMode()) != null
				? new ModeModifier(effective, playinfo.sevenToNineHranThresholdBPM) : null;
	}

	private void applyChartModifiers(BMSPlayerMode mode, PlayerConfig config) {
		if (mode.mode == BMSPlayerMode.Mode.PRACTICE) return;
		playinfo.chartModifiers = replay != null ? replay.chartModifiers : playinfo.chartModifiers != null
				? playinfo.chartModifiers : config.getChartScoringPlan(model.getSHA256()).snapshot(config);
		for (var modifier : ChartScoringPlan.modifiers(playinfo.chartModifiers)) {
			modifier.modify(model);
			if (modifier.getAssistLevel() != PatternModifier.AssistLevel.NONE)
				assist = Math.max(assist, modifier.getAssistLevel() == PatternModifier.AssistLevel.ASSIST ? 2 : 1);
		}
	}

	/**
	 * プレイのゲージを作る。BATTLE では片側(SP 譜面 1 つ分)のノーツ数で増減を決める
	 *
	 * @param player 0:1P 1:2P
	 */
	private AbstractGrooveGauge createPlayGauge(int player, int type) {
		return isBattlePlay()
				? AbstractGrooveGauge.create(BattleSides.gaugeModel(model, player, resource.getOriginalMode()), type, resource, playRule)
				: AbstractGrooveGauge.create(model, type, resource, playRule);
	}

	private FloatArray[] createGaugeLog(AbstractGrooveGauge gauge) {
		final FloatArray[] gaugelog = new FloatArray[gauge.getGaugeTypeLength()];
		for (int i = 0; i < gaugelog.length; i++) {
			gaugelog[i] = new FloatArray(playtime / 500 + 2);
		}
		return gaugelog;
	}

	/**
	 * BATTLE なら 2P のゲージを作る。BATTLE でなければ 2P のゲージは無し
	 */
	private void createBattleGauge(int type) {
		poorLayerTime[0] = poorLayerTime[1] = Long.MIN_VALUE;
		if (isBattlePlay()) {
			final AbstractGrooveGauge gauge = createPlayGauge(1, type);
			battle2P = new BattleGauge(gauge, createGaugeLog(gauge), type);
		} else {
			battle2P = null;
		}
	}

	/**
	 * BATTLE でスキンが #FLIPSIDE を指定していれば、1P と 2P の入力を入れ替える。
	 * 判定の初期化({@link AbstractJudgeManager#init})より前に呼ぶ
	 */
	private void applyFlipSide() {
		if (isBattlePlay() && getSkin() instanceof PlaySkin skin && skin.isFlipSide()) {
			laneProperty.swapPlayerSides();
		}
	}

	/**
	 * BATTLE で 1P/2P を分けてプレイするか(譜面が左右に複製されている)
	 */
	private boolean isBattlePlay() {
		return isBattle() && model.getMode().player == 2;
	}

	public SkinType getSkinType() {
		return SkinType.getPlaySkinType(model.getMode(), isBattle());
	}

	/**
	 * KEY MODE CONVERT の BATTLE でプレイしているか(1P/2P 対戦。BATTLE スキンを使う)
	 */
	public boolean isBattle() {
		return KeyModeConvert.isBattle(playinfo);
	}

	public void create() {
		getScoreDataProperty().clearChartRecords();
		resource.setAlternateResultScores(List.of());
		final BMSPlayerMode autoplay = resource.getPlayMode();
		final PlayerConfig config = resource.getPlayerConfig();
		laneProperty = new LaneProperty(model.getMode());
		keysound = new KeySoundProcessor(this);
		// プレイゲージ、初期値設定
		final AbstractGrooveGauge gauge = createPlayGauge(0, replay != null ? replay.gauge : config.getGauge());
		// ゲージログ初期化
		final FloatArray[] gaugelog = createGaugeLog(gauge);
		createBattleGauge(replay != null ? (replay.gauge2P >= 0 ? replay.gauge2P : replay.gauge) : config.getGauge2P());

		final AbstractJudgeManager judge = AbstractJudgeManager.create(this, playRule);
		initPlaySettingsContext();
		control = new ControlInputProcessor(this, autoplay);
		keyinput = new KeyInputProccessor(this, laneProperty);

		loadSkin(getSkinType());
		applyFlipSide();

		final SystemSoundManager.SoundType[] guideses = {GUIDESE_PG,GUIDESE_GR,GUIDESE_GD,GUIDESE_BD,GUIDESE_PR,GUIDESE_MS};
		for(int i = 0;i < 6;i++) {
			if(config.isGuideSE()) {
				Path[] paths = main.getSoundManager().getSoundPaths(guideses[i]);
				if(paths.length > 0) {
					main.getAudioProcessor().setAdditionalKeySound(i, true, paths[0].toString());
					main.getAudioProcessor().setAdditionalKeySound(i, false, paths[0].toString());
				}
			} else {
				main.getAudioProcessor().setAdditionalKeySound(i, true, null);
				main.getAudioProcessor().setAdditionalKeySound(i, false, null);
			}
		}

		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if(autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE) {
			input.setPlayConfig(config.getPlayInputConfig(model.getMode(), resource.getPlaySide()));
		} else if (autoplay.mode == BMSPlayerMode.Mode.AUTOPLAY || autoplay.mode == BMSPlayerMode.Mode.REPLAY) {
			input.setEnable(false);
		}
		final LaneRenderer lanerender = new LaneRenderer(this, model);
        initBattleLaneRenderer();
		for (CourseData.CourseDataConstraint i : resource.getConstraint()) {
			if (i == NO_SPEED) {
				control.setEnableControl(false);
				break;
			}
		}
		
		players[0] = new PlayerProperty(lanerender, judge, gauge, gaugelog);
		// 手で入力するプレイだけ打鍵数を数える / only plays input by hand count key presses
		// LR2-only runs record key presses exclusively in score_lr2.db so score.db sees zero writes.
		final SecondaryScoringRule keyPressTarget = resource.getPrimaryScoringSelection().effective() == SecondaryScoringRule.LR2
				&& !config.isSyncScoring()
				? SecondaryScoringRule.LR2 : SecondaryScoringRule.BEATORAJA;
		players[0].keyPressStats.load(main.getPlayDataAccessor(),
				autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.PRACTICE,
				keyPressTarget);

		judge.init(model, resource);
		// BATTLE は 1P/2P を分けて数えるので、全レーンを 1 人分として数える副判定は行わない
		keyinput.setSecondaryJudging(battle2P != null ? null : SecondaryJudgingGroup.create(this, model, resource, playtime * 1_000L,
				replay != null ? replay.gauge : config.getGauge()));

		rhythm = new RhythmTimerProcessor(model,
				(getSkin() instanceof PlaySkin) ? ((PlaySkin) getSkin()).getNoteExpansionRate()[0] != 100 || ((PlaySkin) getSkin()).getNoteExpansionRate()[1] != 100 : false);

		bga = resource.getBGAManager();

		ScoreData score = resource.getPrimaryScoringSelection().isStandard()
				? main.getPlayDataAccessor().readScoreData(model, config.getLnmode())
				: main.getPlayDataAccessor().readRuleBest(resource.getPrimaryScoringSelection().effective(), model.getSHA256(),
						model.containsUndefinedLongNote() ? model.getLntype() : 0);
		Logger.getGlobal().info("スコアデータベースからスコア取得");
		getScoreDataProperty().setChartRecords(score);
		if (score == null) {
			score = new ScoreData();
		}

		if (autoplay.mode == BMSPlayerMode.Mode.PRACTICE) {
			getScoreDataProperty().setTargetScore(0, null, 0, null, model.getTotalNotes());
			practice.create(model, main.getConfig());
			state = STATE_PRACTICE;
		} else {
			LunaticRave2ScorePace targetPace = null;
			if(resource.getRivalScoreData() == null || resource.getCourseBMSModels() != null || !resource.getPrimaryScoringSelection().isStandard()) {
				TargetProperty targetProperty = TargetProperty.getTargetProperty(config.getTargetid());
				ScoreData targetScore = targetProperty.getTarget(main, judge.getScoreData());
				resource.setTargetScoreData(targetScore);
				if (resource.getCourseBMSModels() == null && battle2P == null) {
					targetPace = targetProperty.getTargetPace();
				}
			} else {
				resource.setTargetScoreData(resource.getRivalScoreData());
			}
			if (battle2P != null) {
				// BATTLE: ターゲットは 2P。スキンのターゲットの値に 2P の現在のスコアを出す
				resource.setTargetScoreData(judge.getScoreData(1));
			}
			getScoreDataProperty().setTargetScore(score.getRuleScore(), score.decodeGhost(),
					resource.getTargetScoreData() != null ? resource.getTargetScoreData().getRuleScore() : 0, null,
					judge.getScoreData().getNotes(), judge.getScoreData().getRuleMaxScore());
			if (targetPace != null) {
				getScoreDataProperty().setTargetPace(targetPace);
			}
			if (battle2P != null) {
				getScoreDataProperty().updateLiveRivalScore(0);
			}
		}
		notifyModPlayStartedOnce();
	}

	private void notifyModPlayStartedOnce() {
		if (modStartNotified || main == null || main.getModRuntime() == null || !main.getModRuntime().hasEnabledMods()) {
			return;
		}
		modStartNotified = true;
		final ModPlayIsolationPolicy activeIso = getModPlayIsolationPolicy();
		final bms.player.beatoraja.song.SongData song = resource != null ? resource.getSongdata() : null;
		final String sha256 = (song != null && song.getSha256() != null && !song.getSha256().isEmpty())
				? song.getSha256() : (model != null && model.getSHA256() != null ? model.getSHA256() : "");
		final String md5 = (song != null && song.getMd5() != null && !song.getMd5().isEmpty())
				? song.getMd5() : (model != null && model.getMD5() != null ? model.getMD5() : "");
		final String fullTitle = song != null && song.getFullTitle() != null
				? song.getFullTitle() : (model != null && model.getFullTitle() != null ? model.getFullTitle() : "");
		final String fullArtist = song != null && song.getFullArtist() != null
				? song.getFullArtist() : (model != null && model.getFullArtist() != null ? model.getFullArtist() : "");
		final BMSPlayerMode.Mode mode = resource != null && resource.getPlayMode() != null
				? resource.getPlayMode().mode : null;
		final String ruleId = resource != null && resource.getPrimaryScoringSelection() != null
				&& resource.getPrimaryScoringSelection().effective() != null
				? resource.getPrimaryScoringSelection().effective().id() : "";
		final boolean isCourse = resource != null && resource.getCourseBMSModels() != null;
		main.getModRuntime().dispatchPlayStarted(this, new ModLifecycleListener.PlayStartEvent(
				playAttemptId,
				sha256,
				md5,
				fullTitle,
				fullArtist,
				mode,
				ruleId,
				isCourse,
				activeIso.active(),
				activeIso.ownerModId(),
				battle2P != null));
	}

	@Override
	public void render() {
		final PlaySkin skin = (PlaySkin) getSkin();
		if(skin == null || isReplayRejected()) {
			if (notifyModPlayCompletionOnce(ModLifecycleListener.PlayOutcome.NO_SCORE, null, false, false)) {
				return;
			}
			main.changeState(MainStateType.MUSICSELECT);
			return;
		}
		final BMSPlayerMode autoplay = resource.getPlayMode();
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		final PlayerConfig config = resource.getPlayerConfig();

		final long micronow = timer.getNowMicroTime();
		drainKeyPressLogs();

		if(micronow > skin.getInput() * 1000){
			timer.switchTimer(TIMER_STARTINPUT, true);
		}
		if(input.startPressed() || input.isSelectPressed()){
			startpressedtime = micronow;
		}
		// The start gates run before this frame's input(). Observe the keys without
		// consuming them; startpressedtime also controls chart preview (timer 141).
		boolean hotkeyDown = (state == STATE_PRELOAD || state == STATE_READY)
				&& control != null && control.holdsPlayStart(input);
		if (hotkeyDown) hotkeyResumeAt = micronow + PREPLAY_RELEASE_US;
		

		switch (state) {
		// 楽曲ロード
			case STATE_PRELOAD -> {
				if(config.isChartPreview()) {
					if(timer.isTimerOn(141) && micronow > startpressedtime) {
						timer.setTimerOff(141);
						for(PlayerProperty p : players) {
							p.lanerender.init(model);							
						}
					} else if(!timer.isTimerOn(141) && micronow == startpressedtime){
						long  starttime = 0;
						for(TimeLine tl : model.getAllTimeLines()) {
							if(tl.existNote()) {
								starttime = tl.getMicroTime();
								break;
							}
						}
						timer.setMicroTimer(141, micronow - starttime + 1000000);				
					}				
				}
				
				if (resource.mediaLoadFinished() && micronow > (skin.getLoadstart() + skin.getLoadend()) * 1000
						&& micronow - startpressedtime > PREPLAY_RELEASE_US
						&& micronow >= hotkeyResumeAt
						&& (main == null || !main.isPrePlayMenuHoldActive())) {
					if(config.isChartPreview()) {
						timer.setTimerOff(141);
						for(PlayerProperty p : players) {
							p.lanerender.init(model);							
						}
					}
					bga.configureLr2PoorBga(playRule == BMSPlayerRule.LunaticRave2, resource.getLr2Bmp00BgaId(), isBattle());
					final Object jfrBgaPrep = JfrFrameDiagnostics.beginPhase("PLAY", "preload_bga_prepare", "");
					try {
						bga.prepare(this);
					} finally {
						JfrFrameDiagnostics.endPhase(jfrBgaPrep);
					}
					if (autoplay.mode != BMSPlayerMode.Mode.PRACTICE && main != null && main.getAudioProcessor() != null) {
						final Object jfrStretch = JfrFrameDiagnostics.beginPhase("PLAY", "preload_audio_stretch", "");
						try {
							final AudioDriver audio = main.getAudioProcessor();
							if (activeTrainingSpeedPercent != RandomTrainerConfig.SPEED_DEFAULT) {
								final float freqRate = activeTrainingSpeedPercent / 100f;
								final FrequencyType freqOption = main.getConfig() != null && main.getConfig().getAudioConfig() != null
										? main.getConfig().getAudioConfig().getFreqOption() : FrequencyType.UNPROCESSED;
								if (freqOption == FrequencyType.SPEED) {
									audio.setGlobalPitch(1f);
									audio.setModel(model, freqRate);
									resource.setTrainingAudioStretched(true);
								} else if (freqOption == FrequencyType.FREQUENCY) {
									if (resource.isTrainingAudioStretched()) {
										audio.setModel(model, 1f);
										resource.setTrainingAudioStretched(false);
									}
									audio.setGlobalPitch(freqRate);
								} else {
									audio.setGlobalPitch(1f);
									if (resource.isTrainingAudioStretched()) {
										audio.setModel(model, 1f);
										resource.setTrainingAudioStretched(false);
									}
								}
							} else {
								audio.setGlobalPitch(1f);
								if (resource.isTrainingAudioStretched()) {
									audio.setModel(model, 1f);
									resource.setTrainingAudioStretched(false);
								}
							}
						} finally {
							JfrFrameDiagnostics.endPhase(jfrStretch);
						}
					}
					// Pressure-gated off-render-thread DirectByteBuffer reclamation:
					// - Fresh song loads with 0 evictions/orphans and same-song retries skip GC entirely
					//   (eliminating the 13-23 ms blocking Full System.gc() pause).
					// - Evictions accumulate until evicted/excess off-heap DirectByteBuffer bytes reach
					//   beatoraja.playPreloadGcDirectThresholdMB (default 32 MiB), then submit a coalesced
					//   background GC request (paired with -XX:+ExplicitGCInvokesConcurrent) so the render
					//   thread never waits for the concurrent cycle while active mixer voices, shared slices,
					//   resume tails, and external PCM.sample holders stay 100% JVM-GC-safe.
					final String playPreloadGcMode = System.getProperty(PLAY_PRELOAD_GC_PROPERTY, "true");
					final boolean playPreloadGcEnabled = isPlayPreloadGcEnabled(playPreloadGcMode);
					final AudioDriver preloadAudio = main != null ? main.getAudioProcessor() : null;
					if (shouldRunPreloadGc(playPreloadGcEnabled, preloadAudio)) {
						if (isPlayPreloadGcSyncMode(playPreloadGcMode)) {
							final Object jfrGc = JfrFrameDiagnostics.beginPhase("PLAY", "preload_gc", "sync");
							try {
								final long mem = Runtime.getRuntime().freeMemory();
								System.gc();
								final long cmem = Runtime.getRuntime().freeMemory();
								Logger.getGlobal().info("current free memory : " + (cmem / (1024 * 1024)) + "MB , disposed : "
										+ ((cmem - mem) / (1024 * 1024)) + "MB");
							} finally {
								JfrFrameDiagnostics.endPhase(jfrGc);
							}
						} else {
							final Object jfrGc = JfrFrameDiagnostics.beginPhase("PLAY", "preload_gc", "async_submit");
							try {
								requestBackgroundPreloadGc(System::gc);
							} finally {
								JfrFrameDiagnostics.endPhase(jfrGc);
							}
							final long freeMb = Runtime.getRuntime().freeMemory() / (1024 * 1024);
							Logger.getGlobal().info("current free memory : " + freeMb
									+ "MB (preload off-heap reclaim scheduled asynchronously)");
						}
					} else {
						final Object jfrGc = JfrFrameDiagnostics.beginPhase("PLAY", "preload_gc", "skipped");
						JfrFrameDiagnostics.endPhase(jfrGc);
						final long freeMb = Runtime.getRuntime().freeMemory() / (1024 * 1024);
						final String reason = !playPreloadGcEnabled
								? "preload System.gc skipped"
								: "preload System.gc skipped: below off-heap eviction threshold";
						Logger.getGlobal().info("current free memory : " + freeMb + "MB (" + reason + ")");
					}
					state = STATE_READY;
					timer.update();
					timer.setTimerOn(TIMER_READY);
					play(PLAY_READY);
					Logger.getGlobal().info("STATE_READYに移行");
				}
				if(!timer.isTimerOn(TIMER_PM_CHARA_1P_NEUTRAL) || !timer.isTimerOn(TIMER_PM_CHARA_2P_NEUTRAL)){
					timer.setTimerOn(TIMER_PM_CHARA_1P_NEUTRAL);
					timer.setTimerOn(TIMER_PM_CHARA_2P_NEUTRAL);
				}
			}
			// practice mode
			case STATE_PRACTICE -> {
				if (timer.isTimerOn(TIMER_PLAY)) {
					resource.reloadBMSFile();
					if (resource.getBMSModel() == null) {
						// プレイ中に譜面ファイルがなくなった。PLAY への遷移は選曲画面に置き換わる。 / The chart file is gone; this leads to selection.
						main.changeState(MainStateType.PLAY);
						return;
					}
					model = resource.getBMSModel();
					resource.getSongdata().setBMSModel(model);
					for(PlayerProperty p : players) {
						p.lanerender.init(model);							
					}
					keyinput.setKeyBeamStop(false);
					timer.setTimerOff(TIMER_PLAY);
					timer.setTimerOff(TIMER_RHYTHM);
					timer.setTimerOff(TIMER_FAILED);
					timer.setTimerOff(TIMER_FADEOUT);
					timer.setTimerOff(TIMER_ENDOFNOTE_1P);

					for(int i = TIMER_PM_CHARA_1P_NEUTRAL; i <= TIMER_PM_CHARA_DANCE; i++) timer.setTimerOff(i);
				}
				if(!timer.isTimerOn(TIMER_PM_CHARA_1P_NEUTRAL) || !timer.isTimerOn(TIMER_PM_CHARA_2P_NEUTRAL)){
					timer.setTimerOn(TIMER_PM_CHARA_1P_NEUTRAL);
					timer.setTimerOn(TIMER_PM_CHARA_2P_NEUTRAL);
				}
				control.setEnableControl(false);
				control.setEnableCursor(false);
				practice.processInput(input);

				if (input.getKeyState(0)
						&& (main == null || !main.getInGameMenuState().isKeySuppressedAfterPrePlayClose(input, 0))
						&& resource.mediaLoadFinished() &&  micronow > (skin.getLoadstart() + skin.getLoadend()) * 1000
						&& micronow - startpressedtime > 1000000) {
					PracticeProperty property = practice.getPracticeProperty();
					control.setEnableControl(true);
					control.setEnableCursor(true);
					final FrequencyType freqOption = main.getConfig().getAudioConfig().getFreqOption();
					final AudioDriver audio = main.getAudioProcessor();
					final float freqRate = property.freq / 100f;
					if (property.freq != 100) {
						BMSModelUtils.changeFrequency(model, freqRate);
					}
					if (freqOption == FrequencyType.SPEED) {
						audio.setGlobalPitch(1f);
						audio.setModel(model, freqRate);
					} else if (freqOption == FrequencyType.FREQUENCY) {
						audio.setGlobalPitch(freqRate);
					}
					model.setTotal(property.total);
					PracticeModifier pm = new PracticeModifier(property.starttime * 100 / property.freq,
							property.endtime * 100 / property.freq, property.gaugetype);
					pm.modify(model);
					if (model.getMode().player == 2) {
						if (property.doubleop == 1) {
							new PlayerFlipModifier().modify(model);
						}
						PatternModifier.create(property.random2, 1, model.getMode(), config).modify(model);
					}
					PatternModifier.create(property.random, 0, model.getMode(), config).modify(model);

					preparePracticePlayers(property);
					skin.pomyu.init();
					starttimeoffset = (property.starttime > 1000 ? property.starttime - 1000 : 0) * 100 / property.freq;
					playtime = (property.endtime + 1000) * 100 / property.freq + TIME_MARGIN;
					bga.configureLr2PoorBga(playRule == BMSPlayerRule.LunaticRave2, resource.getLr2Bmp00BgaId(), isBattle());
					bga.prepare(this);
					state = STATE_READY;
					// setModel等の同期処理で時間が経過しているため、タイマーを更新してからREADYタイマーを設定
					timer.update();
					timer.setTimerOn(TIMER_READY);
					play(PLAY_READY);
					Logger.getGlobal().info("STATE_READYに移行");
				}
			}
			// practice終了
			case STATE_PRACTICE_FINISHED -> {
				if (timer.getNowTime(TIMER_FADEOUT) > skin.getFadeout()) {
					input.setEnable(true);
					input.setStartTime(0);
					if (!notifyModPlayCompletionOnce(ModLifecycleListener.PlayOutcome.ABORTED, null, false, false)) {
						main.changeState(MainStateType.MUSICSELECT);
					}
				}
			}
			// GET READY
			case STATE_READY -> {
				if (hotkeyDown || (main != null && main.isPrePlayMenuHoldActive())) {
					timer.setMicroTimer(TIMER_READY, micronow);
				} else if (micronow >= hotkeyResumeAt && timer.getNowTime(TIMER_READY) > skin.getPlaystart()) {
					replayConfig = players[0].lanerender.getPlayConfig().clone();
                    replayConfig2P = battleLaneRenderer != null ? battleLaneRenderer.getPlayConfig().clone() : null;
					state = STATE_PLAY;
					consumePlannedManualOnce();
					obsPlayEndNotified = false;
					timer.setMicroTimer(TIMER_PLAY, micronow - starttimeoffset * 1000);
					timer.startPlayClock(micronow, starttimeoffset * 1000L, playspeed);
					playTimeTracker.start(micronow, starttimeoffset * 1000, (long) (playtime - TIME_MARGIN) * 1000);
					timer.setMicroTimer(TIMER_RHYTHM, micronow - starttimeoffset * 1000);

					// Change the clock origin and start the stream before another device poll can run.
					synchronized (input.getKeyBoardInputProcesseor()) {
						input.setStartTime(micronow + timer.getStartMicroTime() - starttimeoffset * 1000);
						input.setKeyLogMarginTime(resource.getMarginTime());
						keyinput.startJudge(model, replay != null ? replay.keylog : null, resource.getMarginTime(),
								replay != null ? replay.keyboardEventKeys : null,
                                replay != null ? replay.controllerEventKeys : null,
                                replay != null ? replay.mouseScratchEventKeys : null);
					}
					keysound.startBGPlay(model, starttimeoffset * 1000);
					Logger.getGlobal().info("STATE_PLAYに移行");
				}
			}
			// プレイ
			case STATE_PLAY -> {
				final long deltatime = micronow - prevtime;
				final long deltaplay = deltatime * (100 - playspeed) / 100;
				PracticeProperty property = practice.getPracticeProperty();
				timer.setMicroTimer(TIMER_PLAY, timer.getMicroTimer(TIMER_PLAY) + deltaplay);
				emitModPlayTelemetryIfDue();
				final long ptime = timer.getNowTime(TIMER_PLAY);
				playTimeTracker.update(micronow, timer.getNowMicroTime(TIMER_PLAY));
				final var judgeEnd = players[0].judge.playEnd(ptime, playtime);
				final boolean judgementSettlesEnd = judgeEnd != AbstractJudgeManager.PlayEnd.UNSYNCHRONIZED;

				for(PlayerProperty p : players) {
					final int rhythmFreq = autoplay.mode == BMSPlayerMode.Mode.PRACTICE
							? property.freq : activeTrainingSpeedPercent;
					rhythm.update(this, deltatime, p.lanerender.getNowBPM(), rhythmFreq);

					final boolean gaugeFailed = judgementSettlesEnd ? judgeEnd == AbstractJudgeManager.PlayEnd.FAILED
							: p.gauge.isFailed();
					for(int i = 0; i < p.gaugelog.length; i++) {
						if (p.gaugelog[i].size <= ptime / 500) {
							p.gaugelog[i].add(p.gauge.getValue(i));
						}
					}
					timer.switchTimer(TIMER_GAUGE_MAX_1P, p.gauge.getGauge().isMax());
					
					// BATTLE は 1P と 2P の両方が落ちたら閉店する。片方だけ落ちたらそのまま続ける
					final boolean battleFailed = updateBattleGauge(ptime);
					if (updateGaugeAutoShift(p.gauge, resource.getScoringConfig(), gaugeFailed) && battleFailed) {
						state = STATE_FAILED;
						playTimeTracker.stop(micronow, timer.getNowMicroTime(TIMER_PLAY));
						timer.setTimerOn(TIMER_FAILED);
						if (resource.mediaLoadFinished()) {
							main.getAudioProcessor().stop((Note) null);
						}
						play(PLAY_STOP);
						Logger.getGlobal().info("STATE_FAILEDに移行");
					}

				}

				skin.pomyu.updateTimer(this);

				// 判定が壊れたときは、判定側の終了を待たずに曲の時間で終える / A broken judge never reports its end; finish by time
				if (shouldFinishSong(state, judgingFailed && judgeEnd == AbstractJudgeManager.PlayEnd.PLAYING
						? AbstractJudgeManager.PlayEnd.UNSYNCHRONIZED : judgeEnd, ptime, playtime)) {
					state = STATE_FINISHED;
					playTimeTracker.stop(micronow, timer.getNowMicroTime(TIMER_PLAY));
					timer.setTimerOn(TIMER_MUSIC_END);
					for(int i = TIMER_PM_CHARA_1P_NEUTRAL; i <= TIMER_PM_CHARA_2P_BAD; i++) {
						timer.setTimerOff(i);
					}
					timer.setTimerOff(TIMER_PM_CHARA_DANCE);

					Logger.getGlobal().info("STATE_FINISHEDに移行");
				} else if(playtime - TIME_MARGIN < ptime) {
					timer.switchTimer(TIMER_ENDOFNOTE_1P, true);
				}
			}
			// 閉店処理
			case STATE_FAILED -> {
				notifyObsPlayEnd();
				stopJudging();
				keysound.stopBGPlay();
				if (!getModPlayIsolationPolicy().disablesQuickRestart()
						&& (input.startPressed() ^ input.isSelectPressed()) && resource.getCourseBMSModels() == null
						&& autoplay.mode == BMSPlayerMode.Mode.PLAY) {
					if (main != null && main.getAudioProcessor() != null) {
						main.getAudioProcessor().setGlobalPitch(1f);
					}
					// BATTLE はスコアを保存しないので、アシスト扱いでも同じ譜面でリプレイできる
					if (!resource.isUpdateScore() && !isBattle() && !resource.getPlayProvenance().isManualMarked()) {
						resource.getReplayData().randomoptionseed = -1;
						resource.getReplayData().randomoption2seed = -1;
						resource.getReplayData().randomAlgorithm = null;
						resource.getReplayData().fixedLanePattern = null;
						resource.getReplayData().arrangementMode = null;
						resource.getReplayData().arrangementModes = null;
						resource.getReplayData().fixedLaneIncludeScratch = false;
						Logger.getGlobal().info("アシストモード時は同じ譜面でリプレイできません");
					} else if (input.startPressed()) {
						resource.getReplayData().randomoptionseed = -1;
						resource.getReplayData().randomoption2seed = -1;
						resource.getReplayData().randomAlgorithm = null;
						resource.getReplayData().fixedLanePattern = null;
						resource.getReplayData().arrangementMode = null;
						resource.getReplayData().arrangementModes = null;
						resource.getReplayData().fixedLaneIncludeScratch = false;
						Logger.getGlobal().info("オプションを変更せずリプレイ");
					} else {
						resource.setScoreData(createScoreData());
						Logger.getGlobal().info("同じ譜面でリプレイ");
					}
					saveConfig();
					resource.reloadBMSFile();
					main.changeState(MainStateType.PLAY);
				} else if (timer.getNowTime(TIMER_FAILED) > skin.getClose()) {
					main.getAudioProcessor().setGlobalPitch(1f);
					if (resource.mediaLoadFinished()) {
						resource.getBGAManager().stop();
					}
					if (autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.REPLAY) {
						resource.setScoreData(createScoreData());
					}
					final PlayerProperty player = players[0];
					resource.setCombo(player.judge.getCourseCombo());
					resource.setMaxcombo(player.judge.getCourseMaxcombo());
					saveConfig();
					if (timer.isTimerOn(TIMER_PLAY)) {
						for (long l = timer.getTimer(TIMER_FAILED) - timer.getTimer(TIMER_PLAY); l < playtime + 500; l += 500) {
							for(int i = 0; i < player.gaugelog.length; i++) {
								player.gaugelog[i].add(0f);
							}
							if (battle2P != null) {
								for (FloatArray log : battle2P.gaugelog) {
									log.add(0f);
								}
							}
						}
					}
					resource.setGauge(player.gaugelog);
					resource.setGrooveGauge(player.gauge);
					setBattleGaugeResult();
					resource.setAssist(assist);
					input.setEnable(true);
					input.setStartTime(0);
					if (autoplay.mode == BMSPlayerMode.Mode.PRACTICE) {
						state = STATE_PRACTICE;
					} else {
						if (manuallyAborted && input != null) {
							input.consumeEscapeTapThisFrame();
							input.isControlKeyPressed(ControlKeys.ESCAPE);
						}
						final ModLifecycleListener.PlayOutcome failOutcome = manuallyAborted
								? ModLifecycleListener.PlayOutcome.ABORTED
								: (resource.getScoreData() != null
										? ModLifecycleListener.PlayOutcome.FAILED
										: ModLifecycleListener.PlayOutcome.NO_SCORE);
						if (notifyModPlayCompletionOnce(failOutcome, resource.getScoreData(), false, false)) {
							// Mod handled post-play transition.
						} else if (resource.getScoreData() != null) {
							main.changeState(MainStateType.RESULT);
						} else {
							main.changeState(MainStateType.MUSICSELECT);
						}
					}
				}
			}
			// 完奏処理
			case STATE_FINISHED -> {
				notifyObsPlayEnd();
				stopJudging();
				keysound.stopBGPlay();
				if (timer.getNowTime(TIMER_MUSIC_END) > skin.getFinishMargin()) {
					timer.switchTimer(TIMER_FADEOUT, true);
				}
				if (timer.getNowTime(TIMER_FADEOUT) > skin.getFadeout()) {
					main.getAudioProcessor().setGlobalPitch(1f);
					resource.getBGAManager().stop();

					if (autoplay.mode == BMSPlayerMode.Mode.PLAY || autoplay.mode == BMSPlayerMode.Mode.REPLAY) {
						resource.setScoreData(createScoreData());
					}
					final PlayerProperty player = players[0];
					resource.setCombo(player.judge.getCourseCombo());
					resource.setMaxcombo(player.judge.getCourseMaxcombo());
					saveConfig();
					resource.setGauge(player.gaugelog);
					resource.setGrooveGauge(player.gauge);
					setBattleGaugeResult();
					resource.setAssist(assist);
					input.setEnable(true);
					input.setStartTime(0);
					if (autoplay.mode == BMSPlayerMode.Mode.PRACTICE) {
						state = STATE_PRACTICE;
					} else if (notifyModPlayCompletionOnce(
							resource.getScoreData() != null
									? ModLifecycleListener.PlayOutcome.FINISHED
									: ModLifecycleListener.PlayOutcome.NO_SCORE,
							resource.getScoreData(),
							players[0].gauge != null && !players[0].gauge.isFailed(),
							true)) {
						// Mod handled post-play transition.
					} else if (resource.getScoreData() != null) {
						Logger.getGlobal().info("\"score\": " + resource.getScoreData());
						main.changeState(MainStateType.RESULT);
					} else {
						if (resource.mediaLoadFinished()) {
							main.getAudioProcessor().stop((Note) null);
						}
						if (resource.getCourseBMSModels() != null && resource.nextCourse()) {
							main.changeState(MainStateType.PLAY);
						} else if(resource.nextSong()){
							main.changeState(MainStateType.DECIDE);
						} else {
							main.changeState(MainStateType.MUSICSELECT);
						}
					}
				}
			}
		}

		prevtime = micronow;
	}

	/**
	 * スキンプレビューのデモ画面用。譜面の最初から、レーン・判定・ゲージを用意し直す(オートプレイ)。
	 * 入力・音・BGA・スコアの読み込みは行わない。2回目以降はノーツの判定を消してやり直す
	 *
	 * @param gaugeType ゲージの種類
	 */
	protected final void prepareDemoPlay(int gaugeType) {
		for (TimeLine tl : model.getAllTimeLines()) {
			for (int lane = 0; lane < model.getMode().key; lane++) {
				for (Note note : new Note[] { tl.getNote(lane), tl.getHiddenNote(lane) }) {
					if (note != null) {
						note.setState(0);
						note.setMicroPlayTime(0);
					}
				}
			}
		}
		laneProperty = new LaneProperty(model.getMode());
		applyFlipSide();
		final AbstractGrooveGauge gauge = createPlayGauge(0, gaugeType);
		final FloatArray[] gaugelog = createGaugeLog(gauge);
		createBattleGauge(gaugeType);
		final AbstractJudgeManager judge = AbstractJudgeManager.create(this, playRule);
		keyinput = new KeyInputProccessor(this, laneProperty);
		final LaneRenderer lanerender;
		if (players[0] != null) {
			lanerender = players[0].lanerender;
			lanerender.init(model);
		} else {
			lanerender = new LaneRenderer(this, model);
		}
		players[0] = new PlayerProperty(lanerender, judge, gauge, gaugelog);
        initBattleLaneRenderer();
		judge.init(model, resource);
		rhythm = new RhythmTimerProcessor(model, getSkin() instanceof PlaySkin skin
				&& (skin.getNoteExpansionRate()[0] != 100 || skin.getNoteExpansionRate()[1] != 100));
		bga = resource.getBGAManager();
		if (getSkin() instanceof PlaySkin skin) {
			skin.pomyu.init();
		}
		state = STATE_PRELOAD;
		prevtime = 0;
	}

	/**
	 * オートプレイで、このノーツを押すか。スキンプレビューのデモ画面が、ミスや閉店を見せるときに false を返す
	 * (押さなかったノーツは、本物と同じように見逃し POOR になる)
	 */
	protected boolean autoplayPresses(Note note) {
		return true;
	}

	/**
	 * スキンプレビューのデモ画面用。本物のオートプレイと同じ順(ロード → READY → プレイ → 完奏 → フェードアウト)に
	 * 1フレーム進める。ゲージが尽きたら閉店(FAILED)して、スキンの close 時間の後に終わる。
	 * 判定はこのスレッドで行い、入力・音・BGA・スコアの保存・画面遷移は行わない。
	 *
	 * @return フェードアウト(閉店なら close 時間)が終わったら true
	 */
	protected final boolean advanceDemoPlay() {
		final PlaySkin skin = (PlaySkin) getSkin();
		final long micronow = timer.getNowMicroTime();
		if (micronow > skin.getInput() * 1000L) {
			timer.switchTimer(TIMER_STARTINPUT, true);
		}
		final PlayerProperty p = players[0];
		boolean finished = false;
		switch (state) {
			case STATE_PRELOAD -> {
				if (micronow > (skin.getLoadstart() + skin.getLoadend()) * 1000L) {
					state = STATE_READY;
					timer.setTimerOn(TIMER_READY);
				}
				if (!timer.isTimerOn(TIMER_PM_CHARA_1P_NEUTRAL) || !timer.isTimerOn(TIMER_PM_CHARA_2P_NEUTRAL)) {
					timer.setTimerOn(TIMER_PM_CHARA_1P_NEUTRAL);
					timer.setTimerOn(TIMER_PM_CHARA_2P_NEUTRAL);
				}
			}
			case STATE_READY -> {
				if (timer.getNowTime(TIMER_READY) > skin.getPlaystart()) {
					state = STATE_PLAY;
					timer.setMicroTimer(TIMER_PLAY, micronow);
					timer.startPlayClock(micronow, 0L, playspeed);
					timer.setMicroTimer(TIMER_RHYTHM, micronow);
				}
			}
			case STATE_PLAY -> {
				final long ptime = timer.getNowTime(TIMER_PLAY);
				p.judge.updateAutoplay(timer.getNowMicroTime(TIMER_PLAY));
				rhythm.update(this, micronow - prevtime, p.lanerender.getNowBPM(), practice.getPracticeProperty().freq);
				for (int i = 0; i < p.gaugelog.length; i++) {
					if (p.gaugelog[i].size <= ptime / 500) {
						p.gaugelog[i].add(p.gauge.getValue(i));
					}
				}
				timer.switchTimer(TIMER_GAUGE_MAX_1P, p.gauge.getGauge().isMax());
				skin.pomyu.updateTimer(this);
				final boolean battleFailed = updateBattleGauge(ptime);
				if (p.gauge.isFailed() && battleFailed) {
					state = STATE_FAILED;
					timer.setTimerOn(TIMER_FAILED);
				} else if (ptime > playtime) {
					state = STATE_FINISHED;
					timer.setTimerOn(TIMER_MUSIC_END);
					for (int i = TIMER_PM_CHARA_1P_NEUTRAL; i <= TIMER_PM_CHARA_2P_BAD; i++) {
						timer.setTimerOff(i);
					}
					timer.setTimerOff(TIMER_PM_CHARA_DANCE);
				} else if (playtime - TIME_MARGIN < ptime) {
					timer.switchTimer(TIMER_ENDOFNOTE_1P, true);
				}
			}
			case STATE_FINISHED -> {
				if (timer.getNowTime(TIMER_MUSIC_END) > skin.getFinishMargin()) {
					timer.switchTimer(TIMER_FADEOUT, true);
				}
				finished = timer.getNowTime(TIMER_FADEOUT) > skin.getFadeout();
			}
			case STATE_FAILED -> finished = timer.getNowTime(TIMER_FAILED) > skin.getClose();
			default -> {
			}
		}
		keyinput.input();
		prevtime = micronow;
		return finished;
	}

	public void setPlaySpeed(int playspeed) {
		this.playspeed = playspeed;
		timer.updatePlayClockRate(playspeed);
		if (keysound != null) {
			keysound.notifyPlayClockChanged();
		}
		if (main.getConfig().getAudioConfig().getFastForward() == FrequencyType.FREQUENCY) {
			main.getAudioProcessor().setGlobalPitch(playspeed / 100f);
		}
	}

	public int getPlaySpeed() {
		return playspeed;
	}

	public void input() {
		control.input();
		keyinput.input();
	}

	public boolean canAdjustSkin() {
		return SkinAdjustmentOverlay.allows(resource.getPlayMode().mode)
				&& getSkin() instanceof PlaySkin skin && skin.getEditableNoteProperties() != null;
	}

	static boolean allowsSkinPreview(BMSPlayerMode.Mode mode, int state, boolean playTimerOn) {
		return mode == BMSPlayerMode.Mode.PRACTICE && state == STATE_PRACTICE && !playTimerOn;
	}

	public boolean canPreviewSkin() {
		return allowsSkinPreview(resource.getPlayMode().mode, state, timer.isTimerOn(TIMER_PLAY))
				&& canAdjustSkin() && !getSkin().isTextInputActive();
	}

	public List<SkinHeader> previewSkinChoices() {
		if (!canPreviewSkin()) return List.of();
		return SkinCatalog.discover(resource.getConfig(), Path.of(resource.getConfig().getSkinpath()), getSkinType());
	}

	public boolean applySkinPreview(SkinHeader target, SkinConfig.Property draft) {
		return applySkinPreview(target, draft, (type, candidate) -> SkinLoader.loadPracticePreview(this, type, candidate));
	}

	boolean applySkinPreview(SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		return applySkinPreview(null, draft, loader);
	}

	boolean applySkinPreview(SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		if (preparingSkinPreview || !canPreviewSkin()) return false;
		preparingSkinPreview = true;
		try {
			return replacePracticeSkin(target, draft, loader);
		} finally {
			preparingSkinPreview = false;
		}
	}

	public boolean isPreparingSkinPreview() { return preparingSkinPreview; }

	@Override
	public SkinType getActiveSkinType() {
		return model != null ? getSkinType() : null;
	}

	@Override
	public PlaySide getActiveSkinPlaySide() {
		return resource != null ? resource.getPlaySide() : PlaySide.P1;
	}

	@Override
	public boolean canSwitchSkinFromMenu() {
		return !preparingSkinPreview
				&& model != null
				&& resource != null
				&& resource.getPlayerConfig() != null
				&& getSkinType() != null
				&& getSkin() instanceof PlaySkin
				&& !getSkin().isTextInputActive()
				&& (state == STATE_PRELOAD || state == STATE_READY || state == STATE_PLAY || state == STATE_PRACTICE);
	}

	@Override
	public boolean previewInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
		final boolean replaced = previewInGameMenuSkinChange(target, draft,
				(type, candidate) -> SkinLoader.loadLiveReload(this, type, candidate));
		if (replaced) {
			SkinLoader.ageLiveReloadCaches();
		}
		return replaced;
	}

	@Override
	protected boolean previewInGameMenuSkinChange(
			SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		setLastMenuSkinPersistFailed(false);
		setLastMenuSkinTimingMs(0L, 0L, 0L);
		if (preparingSkinPreview || !canSwitchSkinFromMenu() || loader == null) {
			return false;
		}
		preparingSkinPreview = true;
		try {
			return previewPlaySkinFromMenu(target, draft, loader);
		} finally {
			preparingSkinPreview = false;
		}
	}

	private boolean previewPlaySkinFromMenu(
			SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		final PlaySkin previous = (PlaySkin) getSkin();
		final SkinType type = getSkinType();
		if (type == null) {
			return false;
		}
		final PlayerConfig profile = resource.getPlayerConfig();
		final PlaySide side = resource.getPlaySide();
		final SkinConfig configured = profile.getSkinConfig(type, side);
		if (target != null && (!SkinCatalog.supports(target, type) || target.getPath() == null)) {
			return false;
		}
		final String displayedPath = getCurrentDisplayedMenuSkinPath();
		final String path = target != null ? target.getPath().toString() : displayedPath;
		if (path == null || path.isBlank()) {
			return false;
		}
		final boolean switchingFromDisplayed = displayedPath == null || !SkinCatalog.samePath(path, displayedPath);
		final SkinConfig.Property candidateProps = resolvePreviewMenuSkinProperties(profile, side, configured, path, draft);
		final SkinConfig candidateConfig = new SkinConfig(path);
		candidateConfig.setProperties(candidateProps);
		final long loadStartNs = System.nanoTime();
		final Skin loaded;
		try {
			loaded = loader.apply(type, candidateConfig);
		} catch (RuntimeException | LinkageError failure) {
			final long loadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
			setLastMenuSkinTimingMs(loadMs, 0L, 0L);
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu play skin preview load failed: " + path, failure);
			return false;
		}
		final long loadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
		if (!(loaded instanceof PlaySkin candidate) || (switchingFromDisplayed && !SkinCatalog.supports(candidate.header, type))) {
			setLastMenuSkinTimingMs(loadMs, 0L, 0L);
			disposeMenuCandidate(loaded);
			Logger.getGlobal().warning("In-game menu play skin preview could not load: " + path);
			return false;
		}
		final RhythmTimerProcessor nextRhythm;
		try {
			final int[] expansion = candidate.getNoteExpansionRate();
			nextRhythm = new RhythmTimerProcessor(model, expansion[0] != 100 || expansion[1] != 100);
		} catch (RuntimeException failure) {
			setLastMenuSkinTimingMs(loadMs, 0L, 0L);
			disposeMenuCandidate(candidate);
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu play skin preview rhythm preparation failed", failure);
			return false;
		}
		final long replaceStartNs = System.nanoTime();
		final boolean replaced = tryReplaceSkin(candidate);
		final long replaceMs = Math.max(0L, (System.nanoTime() - replaceStartNs) / 1_000_000L);
		if (!replaced) {
			setLastMenuSkinTimingMs(loadMs, replaceMs, 0L);
			return false;
		}

		rhythm = nextRhythm;
		if (isBattlePlay() && laneProperty != null && previous.isFlipSide() != candidate.isFlipSide()) {
			laneProperty.swapPlayerSides();
		}
		// Keep a detached property copy on the preview PlaySkin so PlayerConfig remains 100% untouched.
		candidate.setEditableNoteProperties(deepCopyMenuSkinProperty(candidateProps));
		setLastMenuSkinTimingMs(loadMs, replaceMs, 0L);
		return true;
	}

	@Override
	protected boolean persistMenuSkinProfile(PlayerConfig profile) {
		if (getModPlayIsolationPolicy().isolatesConfigWriteback()) {
			return true;
		}
		return super.persistMenuSkinProfile(profile);
	}

	@Override
	protected void onMenuSkinPreviewCommitted(
			SkinType type, PlaySide side, boolean switching, SkinConfig.Property storedProps) {
		final boolean shouldFlushPlayDiffs = switching
				&& restoredHSReplayConfig == null
				&& resource != null
				&& resource.getPlayMode() != null
				&& (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY
					|| resource.getPlayMode().mode == BMSPlayerMode.Mode.PRACTICE);
		if (shouldFlushPlayDiffs) {
			saveConfig(0);
		}
		if (getSkin() instanceof PlaySkin candidate && storedProps != null) {
			candidate.setEditableNoteProperties(storedProps);
		}
		if (resource != null && resource.getPlayerConfig() != null && type != null) {
			activeSkinKey = SettingsResolver.skinPathFor(resource.getPlayerConfig(), type, side);
		}
		if (switching && restoredHSReplayConfig == null) {
			refreshAllLivePlaySettingsFromMenu();
		}
	}

	@Override
	public boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft) {
		final boolean replaced = applyInGameMenuSkinChange(target, draft,
				(type, candidate) -> SkinLoader.loadLiveReload(this, type, candidate));
		if (replaced) {
			SkinLoader.ageLiveReloadCaches();
		}
		return replaced;
	}

	@Override
	protected boolean applyInGameMenuSkinChange(
			SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		setLastMenuSkinPersistFailed(false);
		setLastMenuSkinTimingMs(0L, 0L, 0L);
		if (preparingSkinPreview || !canSwitchSkinFromMenu() || loader == null) {
			return false;
		}
		preparingSkinPreview = true;
		try {
			return replacePlaySkinFromMenu(target, draft, loader);
		} finally {
			preparingSkinPreview = false;
		}
	}

	private boolean replacePlaySkinFromMenu(
			SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		final PlaySkin previous = (PlaySkin) getSkin();
		final SkinType type = getSkinType();
		if (type == null) {
			return false;
		}
		final PlayerConfig profile = resource.getPlayerConfig();
		final PlaySide side = resource.getPlaySide();
		final SkinConfig configured = profile.getSkinConfig(type, side);
		if (target != null && (!SkinCatalog.supports(target, type) || target.getPath() == null)) {
			return false;
		}
		final String currentPath = currentMenuSkinPath(configured, type);
		final String path = target != null ? target.getPath().toString() : currentPath;
		if (path == null || path.isEmpty()) {
			return false;
		}
		final boolean switching = currentPath == null || !SkinCatalog.samePath(path, currentPath);
		final SkinConfig.Property saved = configured != null ? configured.getProperties() : null;
		final SkinConfig.Property candidateProps = menuCandidateProperties(profile, side, path, switching, saved, draft);
		final SkinConfig candidateConfig = new SkinConfig(path);
		candidateConfig.setProperties(candidateProps);
		final long loadStartNs = System.nanoTime();
		final Skin loaded = loader.apply(type, candidateConfig);
		final long loadMs = Math.max(0L, (System.nanoTime() - loadStartNs) / 1_000_000L);
		if (!(loaded instanceof PlaySkin candidate) || (switching && !SkinCatalog.supports(candidate.header, type))) {
			setLastMenuSkinTimingMs(loadMs, 0L, 0L);
			disposeMenuCandidate(loaded);
			Logger.getGlobal().warning("In-game menu play skin switch could not load: " + path);
			return false;
		}
		final RhythmTimerProcessor nextRhythm;
		try {
			final int[] expansion = candidate.getNoteExpansionRate();
			nextRhythm = new RhythmTimerProcessor(model, expansion[0] != 100 || expansion[1] != 100);
		} catch (RuntimeException failure) {
			setLastMenuSkinTimingMs(loadMs, 0L, 0L);
			disposeMenuCandidate(candidate);
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "In-game menu play skin rhythm preparation failed", failure);
			return false;
		}
		final long replaceStartNs = System.nanoTime();
		final boolean replaced = tryReplaceSkin(candidate);
		final long replaceMs = Math.max(0L, (System.nanoTime() - replaceStartNs) / 1_000_000L);
		if (!replaced) {
			setLastMenuSkinTimingMs(loadMs, replaceMs, 0L);
			return false;
		}

		rhythm = nextRhythm;
		if (isBattlePlay() && laneProperty != null && previous.isFlipSide() != candidate.isFlipSide()) {
			laneProperty.swapPlayerSides();
		}
		final boolean shouldFlushPlayDiffs = switching
				&& restoredHSReplayConfig == null
				&& resource.getPlayMode() != null
				&& (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY
					|| resource.getPlayMode().mode == BMSPlayerMode.Mode.PRACTICE);
		if (shouldFlushPlayDiffs) {
			saveConfig(0);
		}
		final SkinConfig.Property storedProps = storeMenuSkinSelection(
				profile, type, side, configured, path, switching, saved, candidateProps);
		candidate.setEditableNoteProperties(storedProps);
		activeSkinKey = SettingsResolver.skinPathFor(profile, type, side);
		long persistMs = 0L;
		if (!getModPlayIsolationPolicy().isolatesConfigWriteback()
				&& resource.getConfig() != null && !PreviewGuard.blocks("player config write")) {
			final long persistStartNs = System.nanoTime();
			final boolean persisted = PlayerConfig.writeWithResult(resource.getConfig().getPlayerpath(), profile);
			persistMs = Math.max(0L, (System.nanoTime() - persistStartNs) / 1_000_000L);
			setLastMenuSkinPersistFailed(!persisted);
		}
		setLastMenuSkinTimingMs(loadMs, replaceMs, persistMs);
		if (switching && restoredHSReplayConfig == null) {
			refreshAllLivePlaySettingsFromMenu();
		}
		return true;
	}

	private boolean replacePracticeSkin(SkinHeader target, SkinConfig.Property draft, BiFunction<SkinType, SkinConfig, Skin> loader) {
		var previous = (PlaySkin) getSkin();
		var saved = previous.getEditableNoteProperties();
		var type = getSkinType();
		if (type == null) return false;
		var profile = resource.getPlayerConfig();
		var side = resource.getPlaySide();
		var configured = profile.getSkinConfig(type, side);
		if (configured == null || configured.getProperties() != saved) return false;
		if (target != null && (!SkinCatalog.supports(target, type) || target.getPath() == null)) return false;
		String path = target == null ? configured.getPath() : target.getPath().toString();
		boolean switching = !SkinCatalog.samePath(path, configured.getPath());
		if (switching) {
			var settings = historicalSkinProperties(profile, side, path);
			draft = settings.candidateFor(settings.getPendingSelection());
		}
		var candidateConfig = new SkinConfig(path);
		candidateConfig.setProperties(draft);
		var loaded = loader.apply(type, candidateConfig);
		if (!(loaded instanceof PlaySkin candidate) || (switching && !SkinCatalog.supports(candidate.header, type))) {
			if (loaded != null) loaded.dispose();
			Logger.getGlobal().warning("Practice skin preview could not load: " + path);
			return false;
		}
		RhythmTimerProcessor nextRhythm;
		try {
			var expansion = candidate.getNoteExpansionRate();
			nextRhythm = new RhythmTimerProcessor(model, expansion[0] != 100 || expansion[1] != 100);
		} catch (RuntimeException failure) {
			candidate.dispose();
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "Practice skin preview rhythm preparation failed", failure);
			return false;
		}
		if (!tryReplaceSkin(candidate)) return false;

		rhythm = nextRhythm;
		if (switching) {
			var selected = new SkinConfig(path);
			selected.setProperties(draft.candidateFor(null));
			rememberPracticeSkins(profile, side, configured, selected);
			profile.setSkinConfig(type, side, selected);
			activeSkinKey = SettingsResolver.skinPathFor(profile, type, side);
			candidate.setEditableNoteProperties(selected.getProperties());
			return true;
		}
		saved.setOption(draft.getOption());
		saved.setFile(draft.getFile());
		saved.setOffset(draft.getOffset());
		saved.setNumber(draft.getNumber());
		saved.setPendingSelection(null);
		candidate.setEditableNoteProperties(saved);
		return true;
	}

	private static SkinConfig.Property historicalSkinProperties(PlayerConfig profile, PlaySide side, String path) {
		var history = profile.getSkinHistory(side);
		if (history != null) {
			for (var skin : history)
				if (skin != null && skin.getProperties() != null && SkinCatalog.samePath(skin.getPath(), path))
					return skin.getProperties();
		}
		return new SkinConfig.Property();
	}

	private static void rememberPracticeSkins(PlayerConfig profile, PlaySide side, SkinConfig previous, SkinConfig selected) {
		var history = new ArrayList<SkinConfig>();
		history.add(selected);
		history.add(previous);
		if (profile.getSkinHistory(side) != null) {
			for (var item : profile.getSkinHistory(side))
				if (item != null && !SkinCatalog.samePath(item.getPath(), previous.getPath())
						&& !SkinCatalog.samePath(item.getPath(), selected.getPath())) history.add(item);
		}
		profile.setSkinHistory(side, history.toArray(SkinConfig[]::new));
	}

	public KeyInputProccessor getKeyinput() {
		return keyinput;
	}

	public int getState() {
		return state;
	}

	public LaneRenderer getLanerender() {
		return getLanerender(0);
	}

    public LaneRenderer getLanerender(int player) {
        if (player == 1 && battleLaneRenderer != null) return battleLaneRenderer;
        if (players == null || players.length == 0) return null;
        final int index = player >= 0 && player < players.length ? player : 0;
        return players[index] != null ? players[index].lanerender : null;
    }

    private void initBattleLaneRenderer() {
        if (!isBattlePlay()) return;
        if (battleLaneRenderer == null) battleLaneRenderer = new LaneRenderer(this, model, 1);
        else battleLaneRenderer.init(model);
    }

    PlayConfig battle2PDisplayConfig() {
        final PlayModeConfig mode = resource.getPlayerConfig().getPlayConfig(model.getMode());
        final PlayConfig base = mode.getPlayconfig().clone();
        final PlayConfig saved = restoredBattle2PConfig != null ? restoredBattle2PConfig : mode.getBattle2PPlayconfig();
        // HS-FIX and other modifiers remain common.
        base.setHispeed(saved.getHispeed());
        base.setDuration(saved.getDuration());
        base.setLanecover(saved.getLanecover());
        base.setEnablelanecover(saved.isEnablelanecover());
        base.setNoteVisibility(saved.getNoteVisibility());
        return base;
    }

	public LaneProperty getLaneProperty() {
		return laneProperty;
	}

	private void initPlaySettingsContext() {
		final PlayerConfig config = resource != null ? resource.getPlayerConfig() : null;
		if (config != null) {
			settingsResolver = new SettingsResolver(config);
			activeSkinKey = SettingsResolver.skinPathFor(config, getSkinType(), resource.getPlaySide());
		}
	}

	PlayConfig resolvePlayConfig(int side) {
		if (side == 1) {
			final PlayConfig resolved = battle2PDisplayConfig();
			battleSettingsStart = resolved.clone();
			return resolved;
		}
		if (settingsResolver == null) {
			initPlaySettingsContext();
		}
		final PlayConfig resolved;
		if (restoredHSReplayConfig != null) {
			resolved = restoredHSReplayConfig.clone();
		} else if (settingsResolver != null) {
			resolved = settingsResolver.resolvePlayConfig(model.getMode(), activeSkinKey);
		} else {
			resolved = resource.getPlayerConfig().getPlayConfig(model.getMode()).getPlayconfig().clone();
		}
		playSettingsStart = resolved.clone();
		return resolved;
	}

	PlayConfig getResolvedPlayConfig(int side) {
		if (side == 1) {
			if (battleLaneRenderer != null) return battleLaneRenderer.getPlayConfig();
			return battleSettingsStart != null ? battleSettingsStart : battle2PDisplayConfig();
		}
		if (players[0] != null && players[0].lanerender != null) {
			return players[0].lanerender.getPlayConfig();
		}
		if (playSettingsStart != null) {
			return playSettingsStart;
		}
		return resolvePlayConfig(0);
	}

	public SettingsResolver getSettingsResolver() {
		if (settingsResolver == null) {
			initPlaySettingsContext();
		}
		return settingsResolver;
	}

	public String getActiveSkinKey() {
		return activeSkinKey;
	}

	public AutoJudgeCalibrator getAutoJudgeCalibrator() {
		return players != null && players.length > 0 && players[0] != null && players[0].judge != null
				? players[0].judge.getAutoJudgeCalibrator()
				: null;
	}

	public boolean toggleHotkeyMenu() {
		if (main == null || state == STATE_FAILED || state == STATE_FINISHED || state == STATE_PRACTICE_FINISHED) {
			return false;
		}
		main.toggleHotkeyMenu();
		return true;
	}

	/** The play screen accepts number-row controls before the chart clock starts. */
	public boolean acceptsPlayHotkeys() {
		return (state == STATE_PRELOAD || state == STATE_READY || state == STATE_PLAY)
				&& (main == null || !main.isPersistentSkinDrawerNumericEditingActive());
	}

	public boolean executePlayHotkey(PlayHotkeyAction action) {
		return executePlayHotkey(action, System.nanoTime());
	}

	boolean executePlayHotkey(PlayHotkeyAction action, long now) {
		if (action == null || action == PlayHotkeyAction.NONE) {
			return false;
		}
		if (action.isAdjustment()) {
			if (main == null || !acceptsPlayHotkeys()) return false;
			main.getHotkeyMenuController().selectAdjustment(action, now);
			return true;
		}
		if (action == PlayHotkeyAction.TOGGLE_HOTKEY_MENU) {
			return toggleHotkeyMenu();
		}
		if (!applySingleHotkey(action)) return false;
		// Lane changes use the normal per-mode / skin / session write-back path.
		switch (action) {
			case TOGGLE_LANECOVER, TOGGLE_LIFT, TOGGLE_HIDDEN, LANECOVER_DOWN, LANECOVER_UP,
					LIFT_DOWN, LIFT_UP, HIDDEN_DOWN, HIDDEN_UP -> {
				if (settingsResolver == null || playSettingsStart == null || restoredHSReplayConfig != null
						|| resource.getPlayMode() == null || (resource.getPlayMode().mode != BMSPlayerMode.Mode.PLAY
						&& resource.getPlayMode().mode != BMSPlayerMode.Mode.PRACTICE)) return true;
				saveConfig(0);
			}
			default -> { }
		}
		if (main != null && !getModPlayIsolationPolicy().isolatesConfigWriteback()) {
			main.getHotkeyMenuController().saveHotkeyChange();
		}
		return true;
	}

	private boolean applySingleHotkey(PlayHotkeyAction action) {
		final PlayerConfig pconfig = resource != null ? resource.getPlayerConfig() : null;
		final LaneRenderer lanerender = getLanerender(0);
		final boolean noSpeed = hasNoSpeedConstraint();
		switch (action) {
			case TOGGLE_LANECOVER -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setEnableLanecover(!lanerender.isEnableLanecover());
				return true;
			}
			case TOGGLE_LIFT -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setEnableLift(!lanerender.isEnableLift());
				return true;
			}
			case TOGGLE_HIDDEN -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setEnableHidden(!lanerender.isEnableHidden());
				return true;
			}
			case LANECOVER_DOWN -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setLanecover(lanerender.getLanecover() - 0.01f);
				return true;
			}
			case LANECOVER_UP -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setLanecover(lanerender.getLanecover() + 0.01f);
				return true;
			}
			case LIFT_DOWN -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setLiftRegion(lanerender.getLiftRegion() - 0.01f);
				return true;
			}
			case LIFT_UP -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setLiftRegion(lanerender.getLiftRegion() + 0.01f);
				return true;
			}
			case HIDDEN_DOWN -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setHiddenCover(lanerender.getHiddenCover() - 0.01f);
				return true;
			}
			case HIDDEN_UP -> {
				if (lanerender == null || noSpeed) return false;
				lanerender.setHiddenCover(lanerender.getHiddenCover() + 0.01f);
				return true;
			}
			case TOGGLE_AUTO_JUDGE_CALIBRATION -> {
				if (pconfig == null) return false;
				pconfig.setNotesDisplayTimingAutoAdjust(!pconfig.isNotesDisplayTimingAutoAdjust());
				if (getAutoJudgeCalibrator() != null) getAutoJudgeCalibrator().reset();
				return true;
			}
			case JUDGE_TIMING_MINUS -> {
				if (pconfig == null) return false;
				pconfig.setJudgetiming(Math.max(PlayerConfig.JUDGETIMING_MIN, pconfig.getJudgetiming() - 1));
				return true;
			}
			case JUDGE_TIMING_PLUS -> {
				if (pconfig == null) return false;
				pconfig.setJudgetiming(Math.min(PlayerConfig.JUDGETIMING_MAX, pconfig.getJudgetiming() + 1));
				return true;
			}
			case CYCLE_TRANSLUCENT_LANECOVER -> {
				if (pconfig == null) return false;
				final var visual = pconfig.getCoreVisualSettings();
				final float alpha = visual.getLaneCoverAlpha();
				if (alpha > 0.75f) {
					visual.setLaneCoverAlpha(0.5f);
				} else if (alpha > 0.35f) {
					visual.setLaneCoverAlpha(0.25f);
				} else {
					visual.setLaneCoverAlpha(1.0f);
				}
				return true;
			}
			case TOGGLE_NO_BLINK -> {
				if (pconfig == null) return false;
				final var visual = pconfig.getCoreVisualSettings();
				visual.setNoBlink(!visual.isNoBlink());
				return true;
			}
			case TOGGLE_PGREAT_FIX -> {
				if (pconfig == null) return false;
				final var visual = pconfig.getCoreVisualSettings();
				visual.setPgreatFix(!visual.isPgreatFix());
				return true;
			}
			default -> {
				return false;
			}
		}
	}

	public void toggleInGameMenu() {
		if (main == null) return;
		if (state == STATE_FAILED || state == STATE_FINISHED || state == STATE_PRACTICE_FINISHED) {
			return;
		}
		if (state == STATE_PLAY) {
			main.togglePlayInGameMenu(this, false, false);
		} else {
			final boolean prePlayHold = state == STATE_PRELOAD || state == STATE_READY;
			main.togglePlayInGameMenu(this, true, prePlayHold);
		}
	}

	public void onInGameMenuClosed() {
		if (main == null || main.getInputProcessor() == null) return;
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (control != null) {
			control.resetEscHold(input.getControlKeyState(ControlKeys.ESCAPE));
		}
		if (state != STATE_PLAY && model != null) {
			main.getInGameMenuState().captureHeldKeysAsSuppressed(input, model.getMode());
		}
	}

	public void suppressInGameMenuEscHold() {
		if (control != null) {
			control.getEscHoldTracker().suppressCurrentHold();
		}
	}

	boolean isInTerminalPlayState() {
		return state == STATE_FAILED || state == STATE_FINISHED || state == STATE_PRACTICE_FINISHED;
	}

	public boolean isEscAbortHolding() {
		if (control == null || isInTerminalPlayState()) {
			return false;
		}
		if (main != null && main.getInGameMenuState() != null && main.getInGameMenuState().isModalMenu()) {
			return false;
		}
		return control.isEscAbortHolding();
	}

	public boolean isEscAbortRingVisible() {
		if (!isEscAbortHolding()) {
			return false;
		}
		return control.isEscAbortRingVisible();
	}

	/**
	 * One-shot edge indicating ESC long-hold abort triggered; survives {@link #stopPlay()},
	 * {@link #suppressInGameMenuEscHold()}, and terminal states ({@code STATE_FAILED} /
	 * {@code STATE_PRACTICE_FINISHED} / {@code STATE_FINISHED}) for same-frame HUD flash.
	 */
	public boolean consumeEscAbortTriggered() {
		return control != null && control.consumeEscAbortTriggered();
	}

	/**
	 * Monotonic timestamp (nanos) of the latest ESC long-hold abort in this play session,
	 * surviving {@link #stopPlay()} and terminal states until restart or new play instance.
	 */
	public long getEscAbortTriggeredNanos() {
		return control != null ? control.getEscAbortTriggeredNanos() : 0L;
	}

	public float getEscAbortHoldProgress() {
		if (!isEscAbortHolding()) {
			return 0f;
		}
		return control.getEscAbortHoldProgress();
	}

	public boolean canRestartFromInGameMenu() {
		if (getModPlayIsolationPolicy().disablesQuickRestart()) {
			return false;
		}
		if (resource == null || resource.getCourseBMSModels() != null || resource.getPlayMode() == null) {
			return false;
		}
		if (state == STATE_FAILED || state == STATE_FINISHED || state == STATE_PRACTICE_FINISHED) {
			return false;
		}
		final BMSPlayerMode.Mode mode = resource.getPlayMode().mode;
		return mode == BMSPlayerMode.Mode.PLAY
				|| mode == BMSPlayerMode.Mode.PRACTICE
				|| mode == BMSPlayerMode.Mode.AUTOPLAY;
	}

	public boolean restartFromInGameMenu() {
		if (!canRestartFromInGameMenu() || main == null) {
			return false;
		}
		if (control != null) {
			control.clearEscAbortTriggered();
		}
		main.closeInGameMenuOnPlayExit();
		notifyObsPlayEnd();
		stopJudging();
		if (keysound != null) {
			keysound.stopBGPlay();
		}
		if (main.getAudioProcessor() != null) {
			main.getAudioProcessor().setGlobalPitch(1f);
			if (resource.mediaLoadFinished()) {
				main.getAudioProcessor().stop((Note) null);
			}
		}
		if (resource.mediaLoadFinished() && resource.getBGAManager() != null) {
			resource.getBGAManager().stop();
		}
		saveConfig();
		if (main.getInputProcessor() != null) {
			main.getInputProcessor().setEnable(true);
			main.getInputProcessor().setStartTime(0);
		}
		if (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY && resource.getReplayData() != null) {
			resource.getReplayData().randomoptionseed = -1;
			resource.getReplayData().randomoption2seed = -1;
			resource.getReplayData().randomAlgorithm = null;
			resource.getReplayData().fixedLanePattern = null;
			resource.getReplayData().arrangementMode = null;
			resource.getReplayData().arrangementModes = null;
			resource.getReplayData().fixedLaneIncludeScratch = false;
		}
		resource.reloadBMSFile();
		main.changeState(MainStateType.PLAY);
		return true;
	}

	public void applyLivePlaySettingFromMenu(PlaySettingKey key) {
		if (key == null || key.applyTiming() != ApplyTiming.IMMEDIATE || !key.isPlayConfigKey()) {
			return;
		}
		final LaneRenderer lanerender = getLanerender(0);
		final SettingsResolver resolver = getSettingsResolver();
		if (lanerender == null || resolver == null || model == null || model.getMode() == null) {
			return;
		}
		if (hasNoSpeedConstraint() && isNoSpeedConstrainedKey(key)) {
			return;
		}
		final Object value = resolver.resolve(key, model.getMode(), activeSkinKey).effectiveValue();
		lanerender.syncLivePlayConfigKey(key, value);
		if (key == PlaySettingKey.LIFT || key == PlaySettingKey.ENABLE_LIFT) {
			lanerender.syncLivePlayConfigKey(PlaySettingKey.LANECOVER,
					resolver.effectiveValue(PlaySettingKey.LANECOVER, model.getMode(), activeSkinKey));
		}
		if (control != null) {
			control.syncLiveControlConfig(lanerender.getPlayConfig());
		}
		if (playSettingsStart != null) {
			key.write(playSettingsStart, key.read(lanerender.getPlayConfig()));
			if (key == PlaySettingKey.LIFT || key == PlaySettingKey.ENABLE_LIFT
					|| key == PlaySettingKey.ENABLE_LANECOVER) {
				playSettingsStart.setLanecover(lanerender.getLanecover());
				playSettingsStart.setHispeed(lanerender.getHispeed());
			} else if (key == PlaySettingKey.DURATION || key == PlaySettingKey.LANECOVER) {
				playSettingsStart.setHispeed(lanerender.getHispeed());
			}
		}
	}

	public void refreshAllLivePlaySettingsFromMenu() {
		final LaneRenderer lanerender = getLanerender(0);
		final SettingsResolver resolver = getSettingsResolver();
		if (lanerender == null || resolver == null || model == null || model.getMode() == null) {
			return;
		}
		final boolean noSpeed = hasNoSpeedConstraint();
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (!key.isPlayConfigKey() || key.applyTiming() != ApplyTiming.IMMEDIATE || key == PlaySettingKey.LANECOVER) {
				continue;
			}
			if (noSpeed && isNoSpeedConstrainedKey(key)) {
				continue;
			}
			final Object value = resolver.resolve(key, model.getMode(), activeSkinKey).effectiveValue();
			lanerender.syncLivePlayConfigKey(key, value);
			if (playSettingsStart != null) {
				key.write(playSettingsStart, key.read(lanerender.getPlayConfig()));
			}
		}
		if (!noSpeed) {
			// Loading a complete profile must not apply the interactive LIFT delta twice.
			lanerender.syncLivePlayConfigKey(PlaySettingKey.LANECOVER,
					resolver.effectiveValue(PlaySettingKey.LANECOVER, model.getMode(), activeSkinKey));
			if (playSettingsStart != null) {
				playSettingsStart.setLanecover(lanerender.getLanecover());
				playSettingsStart.setHispeed(lanerender.getHispeed());
			}
		}
		if (control != null) {
			control.syncLiveControlConfig(lanerender.getPlayConfig());
		}
	}

	private boolean hasNoSpeedConstraint() {
		if (resource == null || resource.getConstraint() == null) {
			return false;
		}
		for (CourseData.CourseDataConstraint c : resource.getConstraint()) {
			if (c == NO_SPEED) {
				return true;
			}
		}
		return false;
	}

	private static boolean isNoSpeedConstrainedKey(PlaySettingKey key) {
		return switch (key) {
			case HISPEED, DURATION, LANECOVER, ENABLE_LANECOVER, LIFT, ENABLE_LIFT, HIDDEN, ENABLE_HIDDEN -> true;
			default -> false;
		};
	}

	private void saveConfig() {
		if (getModPlayIsolationPolicy().isolatesConfigWriteback()) {
			return;
		}
		// 曲の終わり(完奏・途中終了・リトライ・練習)はすべてここを通る / Every end of a song comes here
		players[0].judge.finishTimingAutoAdjust();
		saveConfig(0);
        if (battleLaneRenderer != null) saveConfig(1);
	}

	void saveConfig(int player) {
		if (getModPlayIsolationPolicy().isolatesConfigWriteback()) {
			return;
		}
		final LaneRenderer lanerender = getLanerender(player);
		if (lanerender == null) {
			return;
		}
		for (CourseData.CourseDataConstraint c : resource.getConstraint()) {
			if (c == NO_SPEED) {
				return;
			}
		}
		if (player == 0 && settingsResolver != null && playSettingsStart != null) {
			settingsResolver.writeBackFromPlay(model.getMode(), activeSkinKey, playSettingsStart, lanerender.getPlayConfig());
			playSettingsStart = lanerender.getPlayConfig().clone();
			return;
		}
		final PlayModeConfig mode = resource.getPlayerConfig().getPlayConfig(model.getMode());
		if (player == 1 && battleSettingsStart != null) {
			SettingsResolver.writeBackChanged(mode.getBattle2PPlayconfig(), battleSettingsStart, lanerender.getPlayConfig());
			battleSettingsStart = lanerender.getPlayConfig().clone();
			return;
		}
		PlayConfig pc = player == 1 ? mode.getBattle2PPlayconfig() : mode.getPlayconfig();
		if (lanerender.getPlayConfig().getFixhispeed() != PlayConfig.FIX_HISPEED_OFF) {
			pc.setDuration(lanerender.getDuration());
		} else {
			pc.setHispeed(lanerender.getHispeed());
		}
		pc.setLanecover(lanerender.getLanecover());
		if (isBattle()) pc.setEnablelanecover(lanerender.isEnableLanecover());
		pc.setLift(lanerender.getLiftRegion());
		pc.setHidden(lanerender.getHiddenCover());
		pc.setNoteVisibility(lanerender.getPlayConfig().getNoteVisibility());
	}

	public ScoreData createScoreData() {
		return createScoreData(0);
	}
	private static boolean hasJudgedNotes(ScoreData score) {
		return score != null && score.getJudgeCount(0) + score.getJudgeCount(1)
				+ score.getJudgeCount(2) + score.getJudgeCount(3) > 0;
	}
	private boolean hasIndependentBeatorajaJudgments() {
		return !resource.getPrimaryScoringSelection().isStandard() && resource.getAlternateResultScores().stream()
				.anyMatch(result -> result.ruleId().equals(SecondaryScoringRule.BEATORAJA.id())
						&& result.score() != null && Objects.equals(result.score().getSha256(), model.getSHA256()) && hasJudgedNotes(result.score()));
	}

	public ScoreData createScoreData(int player) {
		final AbstractJudgeManager judge = players[player].judge;
		final AbstractGrooveGauge gauge = players[player].gauge;
		final PlayerConfig config = resource.getPlayerConfig();
		ScoreData score = judge.getScoreData();
		resource.setScoringTiming(resource.getPrimaryScoringSelection().effective().id(), judge.getTimingData());
		score.setPlaytime(playTimeTracker.getPlaytime());
		if (resource.getCourseBMSModels() == null
				&& !hasJudgedNotes(score) && !hasIndependentBeatorajaJudgments()) {
			return null;
		}

		ClearType comboClear = state == STATE_FINISHED && assist == 0 && resource.getCourseBMSModels() == null
				? judge.getCompletedComboClear() : null;
		ClearType clear = comboClear != null ? comboClear : ClearType.Failed;
		if (comboClear == null && state != STATE_FAILED && gauge.isQualified()) {
			if (assist > 0) {
				if(resource.getCourseBMSModels() == null) clear = assist == 1 ? ClearType.LightAssistEasy : ClearType.AssistEasy;
			} else {
				if (judge.getPastNotes() == judge.getCombo()) {
					if (judge.getJudgeCount(2) == 0) {
						if (judge.getJudgeCount(1) == 0) {
							clear = ClearType.Max;
						} else {
							clear = ClearType.Perfect;
						}
					} else {
						clear = ClearType.FullCombo;
					}
				} else if (resource.getCourseBMSModels() == null) {
					clear = gauge.getClearType();
				}
			}
		}
		score.setClear(clear.id);
		score.setGauge(gauge.isTypeChanged() ? -1 : gauge.getType());
		score.setOption(playinfo.randomoption + (model.getMode().player == 2
				? (playinfo.randomoption2 * 10 + playinfo.doubleoption * 100) : 0));
		score.setSeed(packScoreSeed(model.getMode().player, playinfo.randomoptionseed, playinfo.randomoption2seed));
		score.encodeGhost(judge.getGhost());
		// リプレイデータ保存。スコア保存されない場合はリプレイ保存しない
		final ReplayData replay = resource.getReplayData();
		replay.player = main.getPlayerConfig().getName();
		replay.sha256 = model.getSHA256();
		replay.mode = config.getLnmode();
		replay.date = Calendar.getInstance().getTimeInMillis() / 1000;
		replay.keylog = main.getInputProcessor().getKeyInputLog();
		replay.keyinput = null;
		replay.keyboardEventKeys = main.getInputProcessor().getKeyboardReplayKeys();
        replay.controllerEventKeys = main.getInputProcessor().getControllerReplayKeys();
        replay.mouseScratchEventKeys = main.getInputProcessor().getMouseScratchReplayKeys();
//		replay.pattern = playinfo.pattern;
		replay.laneShufflePattern = playinfo.laneShufflePattern;
		replay.rand = playinfo.rand;
		replay.gauge = config.getGauge();
		replay.gauge2P = battle2P != null ? battle2P.type : -1;
		replay.primaryScoringRuleId = resource.getPrimaryScoringSelection().effective().id();
		replay.requestedPrimaryScoringRuleId = resource.getPrimaryScoringSelection().requested().id();
		replay.primaryScoringFallbackReason = resource.getPrimaryScoringSelection().reason();
		replay.scoringFrameUs = 0;
		replay.chartModifiers = playinfo.chartModifiers;
		replay.scoringSettings = playinfo.scoringSettings;
		replay.judgeAlgorithm = playinfo.judgeAlgorithm;
		replay.sevenToNineHranThresholdBPM = playinfo.sevenToNineHranThresholdBPM;
		replay.randomoption = playinfo.randomoption;
		replay.randomoptionseed = playinfo.randomoptionseed;
		replay.randomoption2 = playinfo.randomoption2;
		replay.randomoption2seed = playinfo.randomoption2seed;
		replay.randomAlgorithm = playinfo.randomAlgorithm;
		replay.doubleoption = playinfo.doubleoption;
		replay.arrangementMode = playinfo.arrangementMode;
		replay.arrangementModes = ReplayData.copyArrangementModes(playinfo.arrangementModes);
		replay.fixedLanePattern = ReplayData.copyLanePattern(playinfo.fixedLanePattern);
		replay.fixedLaneIncludeScratch = playinfo.fixedLaneIncludeScratch;
		KeyModeConvert.Setting.fromReplay(playinfo, KeyModeConvert.Setting.NONE).writeTo(replay);
		replay.config = replayConfig;
        replay.config2P = replayConfig2P;

		score.setPassnotes(judge.getPastNotes());
		if (judge instanceof LunaticRave2JudgeManager) {
			score.setMinbp(LunaticRave2Rules.computeMinBp(
					score.getEbd() + score.getLbd(),
					score.getEpr() + score.getLpr(),
					score.getEms() + score.getLms(),
					score.getNotes(),
					judge.getPastNotes(),
					state == STATE_FINISHED));
		} else {
			score.setMinbp(score.getEbd() + score.getLbd() + score.getEpr() + score.getLpr() + score.getEms() + score.getLms() + score.getNotes() - judge.getPastNotes());
		}
		
		judge.completeScoreStatistics();

		fillSharedScoreMetadata(score);
		return score;
	}

	private void fillSharedScoreMetadata(ScoreData score) {
		fillSharedScoreMetadata(score, assist);
	}
	private void fillSharedScoreMetadata(ScoreData score, int scoringAssist) {
		score.setPlaytime(playTimeTracker.getPlaytime());
		score.setOption(playinfo.randomoption + (model.getMode().player == 2
				? playinfo.randomoption2 * 10 + playinfo.doubleoption * 100 : 0));
		score.setSeed(packScoreSeed(model.getMode().player, playinfo.randomoptionseed, playinfo.randomoption2seed));
		score.setAssist(scoringAssist);
		score.setDeviceType(main.getInputProcessor().getDeviceType());
		score.setSkin(getSkin().header.getName());
		if (score.getClear() != ClearType.Failed.id && scoringAssist > 0)
			score.setClear(scoringAssist == 1 ? ClearType.LightAssistEasy.id : ClearType.AssistEasy.id);
		final PlayProvenance provenance = resource != null ? resource.getPlayProvenance() : PlayProvenance.standard();
		score.setArrangementSource(provenance.dbTag());
		score.setArrangementPattern(playinfo.fixedLanePattern);
	}

	private volatile boolean judgingFailed;

	/**
	 * 判定スレッドで例外が起きたときに呼ぶ。プレイは続けるが、正しくないスコアは保存しない。
	 * Called from the judge thread after an exception. Play goes on, but the unreliable score is not saved.
	 */
	void judgingFailed() {
		judgingFailed = true;
		resource.setUpdateScore(false);
		resource.setUpdateCourseScore(false);
		for (var rule : SecondaryScoringRule.values()) {
			final var eligibility = resource.getScoringEligibility(rule);
			if (eligibility != null) resource.setScoringEligibility(rule, new ScoringEligibility(false, eligibility.assist()));
		}
		final var messages = main.getMessageRenderer();
		if (messages != null) {
			messages.addMessage("判定処理でエラーが発生したため、このスコアは保存されません", 10000, com.badlogic.gdx.graphics.Color.RED, 0);
		}
	}

	private void notifyObsPlayEnd() {
		if (!obsPlayEndNotified) {
			obsPlayEndNotified = true;
			main.obsPlayEnded();
		}
	}

	private void stopJudging() {
		if (keyinput == null) return;
		var results = keyinput.stopJudge(state == STATE_FINISHED);
		if (!getModPlayIsolationPolicy().isolatesKeyPressStats()) {
			saveKeyPressStats();
		}
		if (results.isEmpty()) return;
		var display = new ArrayList<PlayerResource.AlternateResultScore>(results.size());
		for (var result : results) {
			var rule = result.rule();
			var secondary = result.judgment();
			Logger.getGlobal().info(rule.displayName() + " secondary result: " + secondary.outcome());
			try {
				var data = main.getPlayDataAccessor();
				var attempt = secondary.toLocalAttempt(model);
				var score = attempt.toScoreData(model.getMode());
				var eligibility = resource.getScoringEligibility(rule);
				fillSharedScoreMetadata(score, eligibility.assist());
				score.setTrophy(ScoreTrophies.merge(null, eligibility.updateScore()
						&& (secondary.outcome() == SecondaryJudgingGroup.Outcome.FINISHED || secondary.outcome() == SecondaryJudgingGroup.Outcome.FAILED)
						? ScoreTrophies.forAttempt(score) : Set.of()));
				attempt = attempt.withMetadata(score);
				if (secondary.outcome() != SecondaryJudgingGroup.Outcome.ERROR
						&& secondary.outcome() != SecondaryJudgingGroup.Outcome.INPUT_LOST) {
					var previous = rule == SecondaryScoringRule.BEATORAJA ? data.readScoreData(model, resource.getPlayerConfig().getLnmode())
							: data.readRuleBest(rule, attempt.sha256(), attempt.mode());
					score.setRule(rule == SecondaryScoringRule.BEATORAJA
							? BMSPlayerRule.getBMSPlayerRule(resource.getOriginalMode()) : rule.scoreRule());
					display.add(new PlayerResource.AlternateResultScore(rule.id(), rule.displayName(),
							score, previous, secondary.gaugeHistory(), secondary.outcome() == SecondaryJudgingGroup.Outcome.FINISHED));
				}
				if (!getModPlayIsolationPolicy().isolatesLocalScoreDb()
						&& rule != SecondaryScoringRule.BEATORAJA && resource.getPlayProvenance().localScoreEligible()) {
					data.writeRuleAttempt(rule, attempt, eligibility.updateScore());
				}
			} catch (RuntimeException e) {
				// ここで落ちると、主スコアの保存まで届かない。 / Crashing here would lose the primary score too.
				Logger.getGlobal().warning("Could not save the local " + rule.displayName() + " score: " + e);
			}
		}
		resource.setAlternateResultScores(display);
	}

	private void emitModPlayTelemetryIfDue() {
		if (main == null || main.getModRuntime() == null || !main.getModRuntime().hasEnabledMods()
				|| players == null || players.length == 0 || players[0] == null || players[0].judge == null) {
			return;
		}
		final long nowNs = System.nanoTime();
		if (nowNs - lastModTelemetryNs < 100_000_000L) {
			return;
		}
		lastModTelemetryNs = nowNs;
		final AbstractJudgeManager jm = players[0].judge;
		final int pg = jm.getJudgeCount(0);
		final int gr = jm.getJudgeCount(1);
		final int gd = jm.getJudgeCount(2);
		final int bd = jm.getJudgeCount(3);
		final int pr = jm.getJudgeCount(4);
		final int ex = pg * 2 + gr;
		final int judged = pg + gr + gd + bd + pr;
		final int bp = bd + pr + jm.getJudgeCount(5);
		final int totalNotes = model != null ? model.getTotalNotes() : 0;
		final AbstractGrooveGauge gg = players[0].gauge;
		final float gaugePct = gg != null ? gg.getValue() : 100f;
		final boolean alive = gg == null || !gg.isFailed();
		final String gaugeType = resolveGaugeLabel(gg, alive);
		main.getModRuntime().dispatchPlayTelemetry(this, new ModLifecycleListener.PlayTelemetrySnapshot(
				getModPlayIsolationPolicy().attemptKey(),
				ex, judged, totalNotes, bp, jm.getCombo(), gaugeType, gaugePct, alive, false));
	}

	private boolean notifyModPlayCompletionOnce(
			ModLifecycleListener.PlayOutcome outcome,
			ScoreData scoreData,
			boolean alive,
			boolean completed) {
		if (modCompletionNotified) {
			return false;
		}
		modCompletionNotified = true;
		final ModPlayIsolationPolicy activeIso = getModPlayIsolationPolicy();
		if (main != null) {
			main.recordPlayOutcomeSummary(new MainController.ModPlayOutcomeSummary(
					activeIso.attemptKey(), outcome, !judgingFailed, completed));
		}
		if (main == null || main.getModRuntime() == null || !main.getModRuntime().hasEnabledMods()) {
			return false;
		}
		int ex = 0;
		int bp = 0;
		String gaugeType = alive ? "NORMAL" : "DEAD";
		if (scoreData != null) {
			ex = scoreData.getExscore();
			bp = scoreData.getMinbp();
		} else if (players != null && players.length > 0 && players[0] != null && players[0].judge != null) {
			final AbstractJudgeManager jm = players[0].judge;
			ex = jm.getJudgeCount(0) * 2 + jm.getJudgeCount(1);
			bp = jm.getJudgeCount(3) + jm.getJudgeCount(4) + jm.getJudgeCount(5);
		}
		if (players != null && players.length > 0 && players[0] != null && players[0].gauge != null) {
			gaugeType = resolveGaugeLabel(players[0].gauge, alive);
		}
		final int totalNotes = model != null ? model.getTotalNotes() : 0;
		return main.getModRuntime().dispatchPlayCompleted(this, new ModLifecycleListener.PlayCompletionEvent(
				activeIso, outcome, scoreData, ex, bp, totalNotes, gaugeType, alive, completed));
	}

	private static String resolveGaugeLabel(AbstractGrooveGauge gg, boolean alive) {
		if (!alive) return "DEAD";
		if (gg == null) return "NORMAL";
		return switch (gg.getType()) {
			case GrooveGauge.HAZARD -> "HAZARD";
			case GrooveGauge.EXHARD -> "EX-HARD";
			case GrooveGauge.HARD -> "HARD";
			default -> "NORMAL";
		};
	}

	static boolean shouldFinishSong(int state, AbstractJudgeManager.PlayEnd judgeEnd, long playMs, long endMs) {
		return state == STATE_PLAY && switch (judgeEnd) {
			case UNSYNCHRONIZED -> playMs > endMs;
			case FINISHED -> true;
			case PLAYING, FAILED -> false;
		};
	}

	/**
	 * BATTLE の 2P のゲージログとタイマーを更新する
	 *
	 * @return 2P が閉店しているか。BATTLE でなければ常に true(1P だけで閉店を決める)
	 */
	private boolean updateBattleGauge(long ptime) {
		if (battle2P == null) {
			return true;
		}
		for (int i = 0; i < battle2P.gaugelog.length; i++) {
			if (battle2P.gaugelog[i].size <= ptime / 500) {
				battle2P.gaugelog[i].add(battle2P.gauge.getValue(i));
			}
		}
		timer.switchTimer(TIMER_GAUGE_MAX_2P, battle2P.gauge.getGauge().isMax());
		return battle2P.gauge.isFailed();
	}

	static boolean updateGaugeAutoShift(AbstractGrooveGauge gauge, PlayerConfig config, boolean failureForClosure) {
		final int autoShift = config.getGaugeAutoShift();
		switch (autoShift) {
			case PlayerConfig.GAUGEAUTOSHIFT_NONE:
				return failureForClosure;
			case PlayerConfig.GAUGEAUTOSHIFT_SURVIVAL_TO_GROOVE:
				if (!gauge.isCourseGauge() && gauge.isFailed()) {
					gauge.setType(GrooveGauge.NORMAL);
				}
				break;
			case PlayerConfig.GAUGEAUTOSHIFT_BESTCLEAR:
			case PlayerConfig.GAUGEAUTOSHIFT_SELECT_TO_UNDER:
				gauge.selectAutoShiftGauge(config, autoShift == PlayerConfig.GAUGEAUTOSHIFT_BESTCLEAR);
				break;
			default:
				break;
		}
		return false;
	}

	public void stopPlay() {
		if (main != null) {
			main.closeInGameMenuOnPlayExit();
			if (main.getInputProcessor() != null) {
				main.getInputProcessor().consumeEscapeTapThisFrame();
				main.getInputProcessor().isControlKeyPressed(ControlKeys.ESCAPE);
			}
		}
		suppressInGameMenuEscHold();
		if (state == STATE_PRACTICE) {
			practice.saveProperty();
			timer.setTimerOn(TIMER_FADEOUT);
			state = STATE_PRACTICE_FINISHED;
			return;
		}
		if (state == STATE_PRELOAD || state == STATE_READY) {
			manuallyAborted = true;
			timer.setTimerOn(TIMER_FADEOUT);
			state = STATE_PRACTICE_FINISHED;
			return;
		}
		if (timer.isTimerOn(TIMER_FAILED) || timer.isTimerOn(TIMER_FADEOUT)) {
			return;
		}
		playTimeTracker.stop(timer.getNowMicroTime(), timer.getNowMicroTime(TIMER_PLAY));
		if (state != STATE_FINISHED && 
				(isNoteEnd()
				|| resource.getPlayMode().mode == BMSPlayerMode.Mode.AUTOPLAY)) {
			state = STATE_FINISHED;
			timer.setTimerOn(TIMER_FADEOUT);
			Logger.getGlobal().info("STATE_FINISHEDに移行");
		} else if(state == STATE_FINISHED && !timer.isTimerOn(TIMER_FADEOUT)) {
			timer.setTimerOn(TIMER_FADEOUT);
		} else if(state != STATE_FINISHED) {
			manuallyAborted = true;
			state = STATE_FAILED;
			timer.setTimerOn(TIMER_FAILED);
			if (resource.mediaLoadFinished()) {
				main.getAudioProcessor().stop((Note) null);
			}
			play(PLAY_STOP);
			Logger.getGlobal().info("STATE_FAILEDに移行");
		}
	}

	private void clearPlaySessionOnce() {
		if (sessionCleared) {
			return;
		}
		sessionCleared = true;
		final PlayerConfig config = resource != null ? resource.getPlayerConfig() : null;
		final BMSModel effectiveModel = model != null ? model : (resource != null ? resource.getBMSModel() : null);
		if (config != null && effectiveModel != null && effectiveModel.getMode() != null) {
			final SettingsResolver resolver = settingsResolver != null ? settingsResolver : new SettingsResolver(config);
			resolver.undoSession(effectiveModel.getMode());
		}
	}

	@Override
	public void shutdown() {
		if (main != null && main.getAudioProcessor() != null) {
			main.getAudioProcessor().setGlobalPitch(1f);
		}
		clearPlaySessionOnce();
		super.shutdown();
	}

	@Override
	public void dispose() {
		if (main != null && main.getAudioProcessor() != null) {
			main.getAudioProcessor().setGlobalPitch(1f);
		}
		clearPlaySessionOnce();
		if (main != null) {
			main.closeInGameMenuOnPlayExit();
		}
        if (battleLaneRenderer != null) battleLaneRenderer.dispose();
		stopJudging();
		if (keysound != null) {
			keysound.stopBGPlay();
		}
		super.dispose();
		for(PlayerProperty p : players) {
			if (p != null) {
				p.lanerender.dispose();
			}
		}
		Logger.getGlobal().info("システム描画のリソース解放");
	}

	public PracticeConfiguration getPracticeConfiguration() {
		return practice;
	}

	@Override
	public void executeEvent(int id, int arg1, int arg2) {
		super.executeEvent(id, arg1, arg2);
		if (state == STATE_PRACTICE && id >= BUTTON_PRACTICE_ITEM1 && id <= BUTTON_PRACTICE_ITEM16) {
			practice.changeVisibleItem(id - BUTTON_PRACTICE_ITEM1, arg1 >= 0);
		}
	}

	// TODO 廃止予定
	public int getJudgeCount(int judge, boolean fast) {
		return getJudgeCount(0, judge, fast);
	}

	public int getJudgeCount(int player, int judge, boolean fast) {
		final AbstractJudgeManager manager = getJudgeManager(player);
		return manager != null ? manager.getJudgeCount(judge, fast) : 0;
	}

	/**
	 * プレイヤーの判定・ゲージ・レーン描画が使えるかどうか。スキン読み込み中(create() で players が登録される前)は false。
	 * Whether the player's judge, gauge and lane renderer are available; false while the skin loads, before create() registers them.
	 */
	/**
	 * 判定スレッドが記録した打鍵を、スキンの描画前に表示状態へ取り込む。
	 * Takes the presses the judge thread recorded into the skin-facing state before the skin draws.
	 */
	private void drainKeyPressLogs() {
		final long playTimer = timer.getMicroTimer(TIMER_PLAY);
		if (playTimer == Long.MIN_VALUE) {
			return;
		}
		for (PlayerProperty player : players) {
			if (player != null) {
				player.keyPressLog.drain(playTimer);
			}
		}
		if (players[0] != null) {
			keyDensity.update(players[0].keyPressLog, timer.getNowMicroTime());
		}
	}

	/** 打鍵密度などの計算(1P)。スキンの読み込み中から使える / density computations (1P), usable while the skin loads */
	public KeyDensityRegistry getKeyDensity() {
		return keyDensity;
	}

	/** 判定スレッドを止めた後、このプレイの打鍵数を保存する / Saves this play's key presses after the judge thread stops */
	private void saveKeyPressStats() {
		for (PlayerProperty player : players) {
			if (player != null) {
				player.keyPressStats.save(player.keyPressLog, timer.getMicroTimer(TIMER_PLAY));
			}
		}
	}

	/** 打鍵数の累計と今日の分。プレイヤー登録前は null / Total and today's key presses, or null before the player is registered */
	public KeyPressStats getKeyPressStats(int player) {
		return isPlayerReady(player) ? players[player].keyPressStats : null;
	}

	/** 打鍵ログ。プレイヤー登録前は null / Key press log, or null before the player is registered */
	public KeyPressLog getKeyPressLog(int player) {
		return isPlayerReady(player) ? players[player].keyPressLog : null;
	}

	public boolean isPlayerReady(int player) {
		return player >= 0 && player < players.length && players[player] != null;
	}

	public boolean isPlayerReady() {
		return isPlayerReady(0);
	}

	// TODO 廃止予定
	public AbstractJudgeManager getJudgeManager() {
		return getJudgeManager(0);
	}
	
	public AbstractJudgeManager getJudgeManager(int player) {
		return players[player] != null ? players[player].judge : null;
	}

	public JudgeAlgorithm getJudgeAlgorithm() {
		final AbstractJudgeManager judge = players[0] != null ? players[0].judge : null;
		if (judge != null && judge.getScoreData() != null && judge.getScoreData().getJudgeAlgorithm() != null) {
			return judge.getScoreData().getJudgeAlgorithm();
		}
		if (playRule == BMSPlayerRule.LunaticRave2) {
			return JudgeAlgorithm.Lowest;
		}
		final Mode originalMode = resource.getOriginalMode() != null ? resource.getOriginalMode() : getMode();
		return JudgeAlgorithm.valueOf(resource.getPlayerConfig().getPlayConfig(originalMode).getPlayconfig().getJudgetype());
	}
	
	public ReplayData getOptionInformation() {
		return playinfo;
	}

	public void update(int judge, long time) {
		update(0, judge, time);
	}

	public void update(int player, int judge, long time) {
		final AbstractJudgeManager judgem = players[player].judge;
		if (judgem.getCombo() == 0) {
			bga.setMisslayerTme(time);
			if (player == 0) {
				poorLayerTime[0] = time;
			}
		}
		players[player].gauge.updateJudgment(judge, judgem.lastJudgmentDelta());
		// System.out.println("Now count : " + notes + " - " + totalnotes);

		//フルコン判定
		timer.switchTimer(TIMER_FULLCOMBO_1P, judgem.getPastNotes() == judgem.getScoreData().getNotes()
				&& judgem.getPastNotes() == judgem.getCombo());

		getScoreDataProperty().update(judgem.getScoreData(), judgem.getPastNotes());

		timer.switchTimer(TIMER_SCORE_A, getScoreDataProperty().qualifyRank(18));
		timer.switchTimer(TIMER_SCORE_AA, getScoreDataProperty().qualifyRank(21));
		timer.switchTimer(TIMER_SCORE_AAA, getScoreDataProperty().qualifyRank(24));
		timer.switchTimer(TIMER_SCORE_BEST, judgem.getScoreData().getRuleScore() >= getScoreDataProperty().getBestScore());
		timer.switchTimer(TIMER_SCORE_TARGET, resource.getTargetScoreData() != null
				&& judgem.getScoreData().getRuleScore() >= getScoreDataProperty().getRivalScore());

		((PlaySkin)getSkin()).pomyu.PMcharaJudge = judge + 1;
	}

	public AbstractGrooveGauge getGauge() {
		return getGauge(0);
	}

	/**
	 * 指定プレイヤー側のゲージ。BATTLE の 2P は 2P のゲージ、それ以外の 2P 以降は 1P のゲージ(左右で共有)
	 *
	 * @param player 0:1P 1:2P
	 */
	public AbstractGrooveGauge getGauge(int player) {
		if (player == 1 && battle2P != null) {
			return battle2P.gauge;
		}
		final int index = player >= 0 && player < players.length ? player : 0;
		return players[index] != null ? players[index].gauge : null;
	}

	/**
	 * リザルトに渡す BATTLE の 2P のゲージ。BATTLE でなければ null にする
	 */
	private void setBattleGaugeResult() {
		resource.setBattleGauge(battle2P != null ? battle2P.gauge : null, battle2P != null ? battle2P.gaugelog : null);
	}

	/**
	 * BATTLE の 2P のゲージログ。BATTLE でなければ null
	 */
	public FloatArray[] getBattleGaugeLog() {
		return battle2P != null ? battle2P.gaugelog : null;
	}

	/**
	 * BATTLE の 2P の判定を反映する(ゲージ・フルコンボ・ライバル(ターゲット)としての 2P のスコア)
	 */
	void updateBattle2P(int judge, long time) {
		final AbstractJudgeManager judgem = players[0].judge;
		battle2P.gauge.updateJudgment(judge, judgem.lastJudgmentDelta());
		final ScoreData score = judgem.getScoreData(1);
		timer.switchTimer(TIMER_FULLCOMBO_2P, judgem.getPastNotes(1) == score.getNotes()
				&& judgem.getPastNotes(1) == judgem.getCombo(1));
		getScoreDataProperty().updateLiveRivalScore(score.getRuleScore());
		if (judgem.getCombo(1) == 0) {
			poorLayerTime[1] = time;
		}
	}

	/**
	 * POOR BGA の表示時間中か(LR2 の OPTION 248/268)。コンボを切ってから POOR BGA の表示時間
	 * ({@link PlayerConfig#getMisslayerDuration()})の間を表示時間中とする。POOR BGA の画像の有無は問わない
	 *
	 * @param player 0:1P 1:2P(BATTLE のみ)
	 */
	public boolean isPoorLayerShowing(int player) {
		if (player < 0 || player >= poorLayerTime.length || (player == 1 && battle2P == null)) {
			return false;
		}
		final long start = poorLayerTime[player];
		if (start == Long.MIN_VALUE || !timer.isTimerOn(TIMER_PLAY)) {
			return false;
		}
		final long now = timer.getNowTime(TIMER_PLAY);
		return now >= start && now < start + resource.getPlayerConfig().getMisslayerDuration();
	}

	public boolean isNoteEnd() {
		return isNoteEnd(0);
	}

	public boolean isNoteEnd(int player) {
		var judge = players[player].judge;
		if (judge.isBattle()) {
			return judge.getPastNotes(0) == judge.getScoreData(0).getNotes()
					&& judge.getPastNotes(1) == judge.getScoreData(1).getNotes();
		}
		return judge.getPastNotes() == judge.getScoreData().getNotes();
	}

	public int getPastNotes() {
		return getPastNotes(0);
	}

	public int getPastNotes(int player) {
		return players[player].judge.getPastNotes();
	}

	public int getPlaytime() {
		return playtime;
	}

	public Mode getMode() {
		return model.getMode();
	}

	public long getNowQuarterNoteTime() {
		return rhythm != null ? rhythm.getNowQuarterNoteTime() : 0;
	}
	
	/** Measures real elapsed microseconds, independently of the speed-adjusted chart timer. */
	static final class PlayTimeTracker {
		private long startedAt = -1;
		private long previousTime;
		private long previousChartTime;
		private long chartEnd;
		private long elapsed = -1;

		void start(long now, long chartTime, long chartEnd) {
			startedAt = now;
			previousTime = now;
			previousChartTime = chartTime;
			this.chartEnd = chartEnd;
			elapsed = chartTime >= chartEnd ? 0 : -1;
		}

		void update(long now, long chartTime) {
			if (startedAt < 0 || elapsed >= 0) return;
			if (chartTime >= chartEnd) {
				// Interpolate a frame crossing the final note; do not charge its margin portion.
				double fraction = chartTime > previousChartTime
						? (double) (chartEnd - previousChartTime) / (chartTime - previousChartTime) : 0;
				long endedAt = previousTime + (long) ((now - previousTime) * Math.max(0, Math.min(1, fraction)));
				elapsed = Math.max(0, endedAt - startedAt);
			}
			previousTime = now;
			previousChartTime = chartTime;
		}

		void stop(long now, long chartTime) {
			update(now, chartTime);
			if (startedAt >= 0 && elapsed < 0) elapsed = Math.max(0, now - startedAt);
		}

		/** Milliseconds; -1 means playback has not started. */
		long getPlaytime() {
			return startedAt < 0 ? -1 : (elapsed >= 0 ? elapsed : Math.max(0, previousTime - startedAt)) / 1000;
		}
	}

	/**
	 * 練習の設定で各プレイヤーのゲージ・レーン・判定を作り直す。
	 * Rebuilds each player's gauge, lane and judge with the practice settings.
	 */
	void preparePracticePlayers(PracticeProperty property) {
		// 判定幅は judge.init が譜面の判定ランクから作るので、その前に設定する。
		// The judge builds its windows from the chart's rank in init, so the practice rank goes in first.
		model.setJudgerank(property.judgerank);
		for(PlayerProperty player : players) {
			player.gauge = practice.getGauge(model);
			player.lanerender.init(model);
			player.judge.init(model, resource);
		}
	}

	public static class PlayerProperty {
		
		public final  LaneRenderer lanerender;
		public final  AbstractJudgeManager judge;
		public AbstractGrooveGauge gauge;
		public final FloatArray[] gaugelog;
		/** 打鍵ログ。判定が記録し、描画スレッドが毎フレーム取り込む / Key press log: the judge records it and the render thread takes it in each frame */
		public final KeyPressLog keyPressLog = new KeyPressLog();
		/** 打鍵数の累計と今日の分 / Total and today's key presses */
		public final KeyPressStats keyPressStats = new KeyPressStats();
		
		public PlayerProperty(LaneRenderer lanerender, AbstractJudgeManager judge, AbstractGrooveGauge gauge, FloatArray[] gaugelog) {
			this.lanerender = lanerender;
			this.judge = judge;
			this.gauge = gauge;
			this.gaugelog = gaugelog;
			if (judge != null) {
				judge.setKeyPressLog(keyPressLog);
			}
		}
	}
}
