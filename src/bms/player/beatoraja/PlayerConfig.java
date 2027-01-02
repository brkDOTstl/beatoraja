package bms.player.beatoraja;

import bms.player.beatoraja.input.controller.ControllerBackend;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

import bms.player.beatoraja.ir.IRConnectionManager;
import bms.player.beatoraja.pattern.*;
import bms.player.beatoraja.play.GrooveGauge;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.select.BarSorter;
import bms.player.beatoraja.select.DifficultyFilter;
import bms.player.beatoraja.select.ModeFilter;
import bms.player.beatoraja.skin.SkinType;

import bms.model.Mode;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.badlogic.gdx.utils.JsonWriter;
import com.badlogic.gdx.utils.SerializationException;

/**
 * プレイヤー毎の設定項目
 *
 * @author exch
 */
public final class PlayerConfig {
	private transient java.util.concurrent.ConcurrentHashMap<String, bms.player.beatoraja.play.ChartScoringPlan> chartScoringPlans = new java.util.concurrent.ConcurrentHashMap<>();
	public bms.player.beatoraja.play.ChartScoringPlan getChartScoringPlan(String chart) {
		if (chartScoringPlans == null) chartScoringPlans = new java.util.concurrent.ConcurrentHashMap<>();
		return chartScoringPlans.computeIfAbsent(chart, key -> new bms.player.beatoraja.play.ChartScoringPlan());
	}
	public void refreshChartScoringPlan(String chart) { if (chartScoringPlans != null) chartScoringPlans.remove(chart); }
	public static final int MISS_LAYER_DURATION_MIN = 0;
	public static final int MISS_LAYER_DURATION_MAX = 5000;
	public static final int HRAN_THRESHOLD_BPM_MIN = 1;
	public static final int HRAN_THRESHOLD_BPM_MAX = 1000;
	public static final int EXIT_PRESS_DURATION_MIN = 0;
	public static final int EXIT_PRESS_DURATION_MAX = 100000;
	/** ESC short-press menu toggle max duration (ms); always clamped strictly below {@link #getEscAbortPressDuration()}. */
	public static final int ESC_SHORT_PRESS_DURATION_MIN = 50;
	public static final int ESC_SHORT_PRESS_DURATION_MAX = 500;
	public static final int ESC_SHORT_PRESS_DURATION_DEFAULT = 100;
	public static final int ESC_SHORT_TO_ABORT_MIN_GAP_MS = 50;
	/** ESC long-press abort threshold (ms); independent of {@link #getExitPressDuration()}. */
	public static final int ESC_ABORT_PRESS_DURATION_MIN = 200;
	public static final int ESC_ABORT_PRESS_DURATION_MAX = 10000;
	public static final int ESC_ABORT_PRESS_DURATION_DEFAULT = 1000;
	public static final int AUTO_JUDGE_CALIBRATION_OFF = 0;
	public static final int AUTO_JUDGE_CALIBRATION_BEATORAJA = 1;
	/** Compatibility value for the original experimental windowed estimator. */
	public static final int AUTO_JUDGE_CALIBRATION_LR2_IIDX = 2;
	public static final int AUTO_JUDGE_CALIBRATION_IIDX = AUTO_JUDGE_CALIBRATION_LR2_IIDX;
	public static final int AUTO_JUDGE_CALIBRATION_LR2 = 3;
	public static final int EXTRA_NOTE_DEPTH_MIN = 0;
	public static final int EXTRA_NOTE_DEPTH_MAX = 100;
	public static final int MAX_REQUEST_COUNT_MIN = 0;
	public static final int MAX_REQUEST_COUNT_MAX = 100;
	// 書き込む側に上限はない。スキン履歴だけで 1MB を超えうるので、実際の設定が届かない大きさにする。
	// Saving has no limit and the skin histories alone can pass 1 MB, so stay far above any real config.
	private static final long MAX_PLAYER_CONFIG_FILE_SIZE = 16 * 1024 * 1024;
	private static final int MAX_SKIN_HISTORY_ENTRIES = 256;
	private static final int MAX_TARGET_LIST_ENTRIES = 64;
	private static final int MAX_PLAYER_NAME_LENGTH = 64;

	/**
	 * 旧コンフィグパス。そのうち削除
	 */
	static final Path configpath_old = Paths.get("config.json");
	/**
	 * コンフィグパス(UTF-8)
	 */
	static final Path configpath = Paths.get("config_player.json");	

	private String id;
	private Boolean lr2Mode;
	private Boolean syncScoring;
	private String[] secondaryScoringRuleIds = new String[0];
	private HashMap<String, String> primaryScoringRuleIds = new HashMap<>();
	// Keep the existing JSON field and unmodified key codes for older profiles.
	private HashMap<String, Integer> selectShortcuts = new HashMap<>();
    /**
     * プレイヤーネーム
     */
    private String name = "NO NAME";

	/**
	 * ゲージの種類
	 */
	private int gauge = 0;
	/**
	 * BATTLE の 2P のゲージの種類。-1 は 1P と同じ
	 */
	private int gauge2P = -1;
	/**
	 * 譜面オプション
	 */
	private int random;
	/**
	 * 譜面オプション(2P)
	 */
	private int random2;
	/**
	 * DP用オプション
	 */
	private int doubleoption;
	
	private String chartReplicationMode = "RIVALCHART";

	/**
	 * スコアターゲット
	 */
	private String targetid = "MAX";
	
	private String[] targetlist = new String[] {"RATE_A-","RATE_A", "RATE_A+","RATE_AA-","RATE_AA", "RATE_AA+", "RATE_AAA-", "RATE_AAA", "RATE_AAA+", "RATE_MAX-", "MAX"
			,"RANK_NEXT", "IR_NEXT_1", "IR_NEXT_2", "IR_NEXT_3", "IR_NEXT_4", "IR_NEXT_5", "IR_NEXT_10"
			, "IR_RANK_1", "IR_RANK_5", "IR_RANK_10", "IR_RANK_20", "IR_RANK_30", "IR_RANK_40", "IR_RANK_50"
			, "IR_RANKRATE_5", "IR_RANKRATE_10", "IR_RANKRATE_15", "IR_RANKRATE_20", "IR_RANKRATE_25", "IR_RANKRATE_30", "IR_RANKRATE_35", "IR_RANKRATE_40", "IR_RANKRATE_45","IR_RANKRATE_50"
			,"RIVAL_RANK_1","RIVAL_RANK_2","RIVAL_RANK_3","RIVAL_NEXT_1","RIVAL_NEXT_2","RIVAL_NEXT_3"};
	/**
	 * 判定タイミング
	 */
	private int judgetiming = 0;
	
	public static final int JUDGETIMING_MAX = 2000;
	public static final int JUDGETIMING_MIN = -2000;
	
	/**
	 * ディスプレイ表示タイミング自動調整
	 */
	private boolean notesDisplayTimingAutoAdjust = false;
	private int autoJudgeCalibrationMode = AUTO_JUDGE_CALIBRATION_BEATORAJA;

	/** 自動調整の速さ: 約 10 ノーツ分の統計で合わせる / Auto adjust follows about 10 notes */
	public static final int AUTOADJUST_FAST = 0;
	/** 約 30 ノーツ分。以前の自動調整と同じくらい / About 30 notes, close to the earlier auto adjust */
	public static final int AUTOADJUST_STANDARD = 1;
	/** 約 100 ノーツ分 / About 100 notes */
	public static final int AUTOADJUST_SLOW = 2;
	/** 曲の終わりに、1 曲分のずれの中央値でまとめて合わせる / Once per song, by the median of its timing */
	public static final int AUTOADJUST_SONG = 3;
	/**
	 * ディスプレイ表示タイミング自動調整の速さ。{@link #AUTOADJUST_FAST} から {@link #AUTOADJUST_SONG}
	 */
	private int notesDisplayTimingAutoAdjustSpeed = AUTOADJUST_STANDARD;

    /**
     * 選曲時のモードフィルター
     */
	private Mode mode = null;
	private ModeFilter modeFilter = ModeFilter.ALL;
	/**
	 * 選曲時に切り替え可能なMODEフィルター。複合フィルターはデフォルトでは含めない。
	 */
	private ModeFilter[] enabledModeFilters = ModeFilter.defaultFilters();
	/**
	 * 選曲時の難易度フィルター
	 */
	private DifficultyFilter difficultyFilter = DifficultyFilter.ALL;
	/**
	 * 指定がない場合のミスレイヤー表示時間(ms)
	 */
	private int misslayerDuration = 500;

	/**
	 * LNモード
	 */
	private int lnmode = 0;
	/**
	 * スクロール追加/削除モード
	 */
    private int scrollMode = 0;
    private int scrollSection = 4;
    private double scrollRate = 0.5;
	/**
	 * ロングノート追加/削除モード
	 */
    private int longnoteMode = 0;
    private double longnoteRate = 1.0;
	/**
	 * アシストオプション:カスタムジャッジ
	 */
	private boolean customJudge = false;
	private int keyJudgeWindowRatePerfectGreat = 400;
	private int keyJudgeWindowRateGreat = 400;
	private int keyJudgeWindowRateGood = 100;
	private int scratchJudgeWindowRatePerfectGreat = 400;
	private int scratchJudgeWindowRateGreat = 400;
	private int scratchJudgeWindowRateGood = 100;
	private int longnoteMarginRate = 100;

	/**
	 * 地雷モード
	 */
	private int mineMode = 0;
	/**
	 * アシストオプション:BPMガイド
	 */
	private boolean bpmguide = false;

	private int extranoteType = 0;
	private int extranoteDepth = 0;
	private boolean extranoteScratch = false;

	private boolean showjudgearea = false;

	private boolean markprocessednote = false;

	/**
	 * H-RANDOM連打しきい値BPM
	 */
	private int hranThresholdBPM = 120;
	/**
	 * プレイ中のゲージ切替
	 */
	private int gaugeAutoShift = GAUGEAUTOSHIFT_NONE;
	/**
	 * GASで遷移可能なゲージの下限  ASSIST EASY, EASY, NORMALから選択
	 */
	private int bottomShiftableGauge = GrooveGauge.ASSISTEASY;

	public static final int GAUGEAUTOSHIFT_NONE = 0;
	public static final int GAUGEAUTOSHIFT_CONTINUE = 1;
	public static final int GAUGEAUTOSHIFT_SURVIVAL_TO_GROOVE = 2;
	public static final int GAUGEAUTOSHIFT_BESTCLEAR = 3;
	public static final int GAUGEAUTOSHIFT_SELECT_TO_UNDER = 4;

	private int autosavereplay[];

	/**
	 * プレイごとにリプレイ履歴を保存するか
	 */
	private boolean saveReplayLog = false;

	/**
	 * KEY MODE CONVERT 0:OFF 1:7to9 2:DOUBLE MIRROR ({@link KeyModeConvert})。
	 * -1 は旧設定 (未指定)。その間は sevenToNinePattern が 1 以上なら 7to9 とみなす ({@link #getKeyModeConvert()})。
	 * コンストラクタでも validate() が呼ばれるため、ここでは -1 を確定させず、変換を明示的に設定したときに確定する
	 */
	private int keyModeConvert = -1;

	/**
	 * 7to9 スクラッチ鍵盤位置関係 1:SC1KEY2~8 2:SC1KEY3~9 3:SC2KEY3~9 4:SC8KEY1~7 5:SC9KEY1~7 6:SC9KEY2~8。
	 * 旧設定では 0 が 7to9 OFF を表していた
	 */
	private int sevenToNinePattern = 0;

	/**
	 * DOUBLE MIRROR の皿 0:手動 1:AUTO
	 */
	private int doubleMirrorScratch = 0;

	/**
	 * 7to9 スクラッチ処理タイプ 0:そのまま 1:連打回避 2:交互
	 */
	private int sevenToNineType = 0;

	/**
	 * START+SELECTを押すと終了するまでの時間
	 */
	private int exitPressDuration = 1000;

	/**
	 * ESCを長押ししてプレイを中断するまでの時間(ms) / ESC hold time that aborts a play.
	 * Missing or non-positive values in older profiles resolve to {@link #ESC_ABORT_PRESS_DURATION_DEFAULT}.
	 */
	private int escAbortPressDuration = ESC_ABORT_PRESS_DURATION_DEFAULT;
	/**
	 * ESC短押しでインゲームメニューを開く上限時間(ms) / Max ESC hold time (ms) treated as a menu-toggle short press.
	 * Missing or non-positive values in older profiles resolve to {@link #ESC_SHORT_PRESS_DURATION_DEFAULT}.
	 */
	private int escShortPressDuration = ESC_SHORT_PRESS_DURATION_DEFAULT;

	/**
	 * Hierarchical (Global / Mode / Per-Skin / Session) play settings. Optional in JSON: older profiles load with
	 * an empty structure and then resolve exactly as before.
	 */
	private bms.player.beatoraja.menu.HierarchicalSettingsConfig hierarchicalSettings =
			new bms.player.beatoraja.menu.HierarchicalSettingsConfig();
	private bms.player.beatoraja.menu.PlayHotkeyConfig playHotkeys =
			new bms.player.beatoraja.menu.PlayHotkeyConfig();
	private bms.player.beatoraja.skin.CoreVisualSettings coreVisualSettings =
			new bms.player.beatoraja.skin.CoreVisualSettings();
	private bms.player.beatoraja.pattern.RandomTrainerConfig randomTrainer =
			new bms.player.beatoraja.pattern.RandomTrainerConfig();
	private bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs skinPanelLayout =
			new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();
	private bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs hotkeyPanelLayout =
			new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();

	/**
	 * Guide SE
	 */
	private boolean isGuideSE = false;
	private boolean guideSEAtLNStart;

	/**
	 * Window Hold
	 */
	private boolean isWindowHold = false;
	
	/**
	 * Enable folder random select bar
	 */
	private boolean isRandomSelect = false;

	private SkinConfig[] skin = new SkinConfig[SkinType.getMaxSkinTypeID() + 1];
	private SkinConfig[] skinHistory;
	private boolean independentPlaySides;
	private PlaySide activePlaySide = PlaySide.P1;
	private PlayModeConfig[] rightSideInput;
	private SkinConfig[] rightSideSkin;
	private SkinConfig[] rightSideSkinHistory;

	public static final int MAX_KEY_BINDING_SLOTS = 8;

	public static final class KeyBindingSlotBank {
		private int activeSlot = 0;
		private PlayModeConfig[] slots = new PlayModeConfig[MAX_KEY_BINDING_SLOTS];

		public KeyBindingSlotBank() {
		}

		public int getActiveSlot() {
			return activeSlot;
		}

		public void setActiveSlot(int activeSlot) {
			this.activeSlot = MathUtils.clamp(activeSlot, 0, MAX_KEY_BINDING_SLOTS - 1);
		}

		public PlayModeConfig[] getSlots() {
			return slots;
		}

		public void setSlots(PlayModeConfig[] slots) {
			this.slots = slots;
		}

		void normalize(Mode mode) {
			if (slots == null || slots.length != MAX_KEY_BINDING_SLOTS) {
				slots = slots == null ? new PlayModeConfig[MAX_KEY_BINDING_SLOTS]
						: Arrays.copyOf(slots, MAX_KEY_BINDING_SLOTS);
			}
			activeSlot = MathUtils.clamp(activeSlot, 0, MAX_KEY_BINDING_SLOTS - 1);
			for (int i = 0; i < slots.length; i++) {
				if (slots[i] != null) {
					slots[i].setPlayconfig(null);
					slots[i].validateInputs(mode);
				}
			}
		}

		KeyBindingSlotBank copyDeep() {
			final KeyBindingSlotBank copy = new KeyBindingSlotBank();
			copy.activeSlot = activeSlot;
			copy.slots = new PlayModeConfig[MAX_KEY_BINDING_SLOTS];
			if (slots != null) {
				for (int i = 0; i < Math.min(slots.length, MAX_KEY_BINDING_SLOTS); i++) {
					copy.slots[i] = slots[i] != null ? slots[i].copyInputs() : null;
				}
			}
			return copy;
		}
	}

	private HashMap<String, KeyBindingSlotBank> keyBindingBanks;

	private static final Mode[] SIDE_MODES = {Mode.BEAT_5K, Mode.BEAT_7K, Mode.KEYBOARD_24K};
	private static final SkinType[] SIDE_SKINS = {SkinType.PLAY_5KEYS, SkinType.PLAY_7KEYS, SkinType.PLAY_24KEYS};

	public boolean isIndependentPlaySides() { return independentPlaySides; }

	public void setIndependentPlaySides(boolean enabled) {
		independentPlaySides = enabled;
		if (enabled) ensureRightSideSettings();
	}

	public PlaySide getActivePlaySide() {
		return activePlaySide != null ? activePlaySide : PlaySide.P1;
	}

	public void setActivePlaySide(PlaySide side) {
		activePlaySide = side != null ? side : PlaySide.P1;
		if (activePlaySide == PlaySide.P2) {
			ensureRightSideInputs();
		}
	}

	private void ensureRightSideInputs() {
		if (rightSideInput == null || rightSideInput.length != SIDE_MODES.length)
			rightSideInput = rightSideInput == null ? new PlayModeConfig[SIDE_MODES.length] : Arrays.copyOf(rightSideInput, SIDE_MODES.length);
		for (int i = 0; i < SIDE_MODES.length; i++) {
			if (rightSideInput[i] == null) {
				rightSideInput[i] = getPlayConfig(SIDE_MODES[i]).copyInputs();
				rightSideInput[i].selectControllerBackend(controllerBackend, SIDE_MODES[i]);
			}
		}
	}

	private void ensureRightSideSettings() {
		ensureRightSideInputs();
		if (rightSideSkin == null || rightSideSkin.length != SIDE_SKINS.length)
			rightSideSkin = rightSideSkin == null ? new SkinConfig[SIDE_SKINS.length] : Arrays.copyOf(rightSideSkin, SIDE_SKINS.length);
		for (int i = 0; i < SIDE_SKINS.length; i++) {
			if (rightSideSkin[i] == null || !rightSideSkin[i].validate()) {
				SkinConfig left = getSkin()[SIDE_SKINS[i].getId()];
				var json = new Json();
				rightSideSkin[i] = left == null ? SkinConfig.getDefault(SIDE_SKINS[i].getId())
						: json.fromJson(SkinConfig.class, json.toJson(left));
			}
		}
	}

	public PlayModeConfig getPlayInputConfig(Mode mode, PlaySide side) {
		int index = PlaySide.index(mode);
		if (side != PlaySide.P2 || index < 0) return getPlayConfig(mode);
		ensureRightSideInputs();
		return rightSideInput[index];
	}

	/**
	 * Pure read-only lookup of the play-side input config; never lazily allocates or mutates
	 * {@code rightSideInput}. Falls back to the 1P mode config (matching initial P2 defaults)
	 * when P2 inputs have not been materialized yet.
	 */
	public PlayModeConfig peekPlayInputConfig(Mode mode, PlaySide side) {
		final int index = PlaySide.index(mode);
		if (side != PlaySide.P2 || index < 0) {
			return getPlayConfig(mode);
		}
		if (rightSideInput != null && index < rightSideInput.length && rightSideInput[index] != null) {
			return rightSideInput[index];
		}
		return getPlayConfig(mode);
	}

	public static String keyBindingBankKey(Mode mode, PlaySide side) {
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		if (PlaySide.supports(m)) {
			return m.name() + ":" + (side == PlaySide.P2 ? "P2" : "P1");
		}
		return m.name();
	}

	private static Mode parseModeFromBankKey(String key) {
		if (key == null || key.isEmpty()) return Mode.BEAT_7K;
		final int colon = key.indexOf(':');
		final String modeName = colon > 0 ? key.substring(0, colon) : key;
		try {
			return Mode.valueOf(modeName);
		} catch (IllegalArgumentException ignored) {
			return Mode.BEAT_7K;
		}
	}

	private KeyBindingSlotBank ensureKeyBindingBank(Mode mode, PlaySide side) {
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		if (keyBindingBanks == null) {
			keyBindingBanks = new HashMap<>();
		}
		final String key = keyBindingBankKey(m, s);
		KeyBindingSlotBank bank = keyBindingBanks.get(key);
		if (bank == null) {
			bank = new KeyBindingSlotBank();
			final PlayModeConfig live = getPlayInputConfig(m, s);
			bank.slots[0] = live.copyInputs();
			bank.activeSlot = 0;
			keyBindingBanks.put(key, bank);
		} else {
			bank.normalize(m);
			if (bank.slots[bank.activeSlot] == null) {
				final PlayModeConfig live = getPlayInputConfig(m, s);
				bank.slots[bank.activeSlot] = live.copyInputs();
			}
		}
		for (int i = 0; i < bank.slots.length; i++) {
			if (bank.slots[i] != null) {
				bank.slots[i].selectControllerBackend(controllerBackend, m);
			}
		}
		return bank;
	}

	public int getActiveKeyBindingSlot(Mode mode, PlaySide side) {
		return ensureKeyBindingBank(mode, side).activeSlot;
	}

	public boolean isKeyBindingSlotPopulated(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(mode, side);
		return bank.slots[slotIndex] != null;
	}

	public int getPopulatedKeyBindingSlotCount(Mode mode, PlaySide side) {
		final KeyBindingSlotBank bank = ensureKeyBindingBank(mode, side);
		int count = 0;
		for (PlayModeConfig cfg : bank.slots) {
			if (cfg != null) count++;
		}
		return count;
	}

	public void syncActivePlayInputToSlotBank(Mode mode, PlaySide side) {
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		bank.slots[bank.activeSlot] = getPlayInputConfig(m, s).copyInputs();
	}

	/** Switches to an already populated slot without overwriting or clearing if the target slot is empty. */
	public boolean switchKeyBindingSlot(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		if (bank.slots[slotIndex] == null) {
			return false;
		}
		if (bank.activeSlot == slotIndex) {
			return true;
		}
		final PlayModeConfig live = getPlayInputConfig(m, s);
		bank.slots[bank.activeSlot] = live.copyInputs();
		live.copyInputsFrom(bank.slots[slotIndex], m);
		live.selectControllerBackend(controllerBackend, m);
		bank.activeSlot = slotIndex;
		return true;
	}

	/** Deep-copies current active bindings into {@code slotIndex} and switches active slot to it. */
	public boolean copyCurrentToKeyBindingSlot(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		final PlayModeConfig live = getPlayInputConfig(m, s);
		bank.slots[bank.activeSlot] = live.copyInputs();
		bank.slots[slotIndex] = live.copyInputs();
		bank.activeSlot = slotIndex;
		return true;
	}

	/** Creates an empty unbound config in {@code slotIndex} and activates it (preserving previous slot). */
	public boolean createEmptyKeyBindingSlot(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		final PlayModeConfig live = getPlayInputConfig(m, s);
		bank.slots[bank.activeSlot] = live.copyInputs();
		final PlayModeConfig blank = PlayModeConfig.createSlotDefault(m, 3, controllerBackend);
		bank.slots[slotIndex] = blank.copyInputs();
		live.copyInputsFrom(blank, m);
		live.selectControllerBackend(controllerBackend, m);
		bank.activeSlot = slotIndex;
		return true;
	}

	/** Deletes a populated slot if at least one other slot remains populated. */
	public boolean deleteKeyBindingSlot(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		if (bank.slots[slotIndex] == null) return false;
		int fallbackSlot = -1;
		for (int i = 0; i < MAX_KEY_BINDING_SLOTS; i++) {
			if (i != slotIndex && bank.slots[i] != null) {
				fallbackSlot = i;
				break;
			}
		}
		if (fallbackSlot < 0) return false;
		bank.slots[slotIndex] = null;
		if (bank.activeSlot == slotIndex) {
			final PlayModeConfig live = getPlayInputConfig(m, s);
			live.copyInputsFrom(bank.slots[fallbackSlot], m);
			live.selectControllerBackend(controllerBackend, m);
			bank.activeSlot = fallbackSlot;
		}
		return true;
	}

	/** Deep snapshot of the entire 8-slot bank for atomic save-failure rollback. */
	public KeyBindingSlotBank copyKeyBindingSlotBank(Mode mode, PlaySide side) {
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		return ensureKeyBindingBank(m, s).copyDeep();
	}

	/** Restores the entire 8-slot bank (active index, all 8 slots, and live active inputs) atomically. */
	public void restoreKeyBindingSlotBank(Mode mode, PlaySide side, KeyBindingSlotBank snapshot) {
		if (snapshot == null) return;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		if (keyBindingBanks == null) {
			keyBindingBanks = new LinkedHashMap<>();
		}
		final KeyBindingSlotBank restored = snapshot.copyDeep();
		restored.normalize(m);
		keyBindingBanks.put(keyBindingBankKey(m, s), restored);
		final PlayModeConfig activeCopy = restored.slots[restored.activeSlot];
		if (activeCopy != null) {
			final PlayModeConfig live = getPlayInputConfig(m, s);
			live.copyInputsFrom(activeCopy, m);
			live.selectControllerBackend(controllerBackend, m);
		}
	}

	/**
	 * Explicit user Reset Default for the active slot:
	 * Slot 0 (1) = Keyboard default, Slot 1 (2) = Controller default, Slot 2 (3) = MIDI default,
	 * Slots 3..7 (4-8) = Empty unbound.
	 */
	public boolean resetKeyBindingSlotToDefault(Mode mode, PlaySide side, int slotIndex) {
		if (slotIndex < 0 || slotIndex >= MAX_KEY_BINDING_SLOTS) return false;
		final Mode m = mode == Mode.POPN_5K ? Mode.POPN_9K : (mode != null ? mode : Mode.BEAT_7K);
		final PlaySide s = PlaySide.supports(m) && side == PlaySide.P2 ? PlaySide.P2 : PlaySide.P1;
		final KeyBindingSlotBank bank = ensureKeyBindingBank(m, s);
		final PlayModeConfig resetCfg = PlayModeConfig.createSlotDefault(m, slotIndex, controllerBackend);
		bank.slots[slotIndex] = resetCfg.copyInputs();
		if (bank.activeSlot == slotIndex) {
			final PlayModeConfig live = getPlayInputConfig(m, s);
			live.copyInputsFrom(resetCfg, m);
			live.selectControllerBackend(controllerBackend, m);
		}
		return true;
	}

	public PlayModeConfig getMusicSelectInputConfig(PlaySide side) {
		return switch (getMusicselectinput()) {
			case 1 -> getMode9();
			case 2 -> getMode14();
			default -> getPlayInputConfig(Mode.BEAT_7K, side);
		};
	}

	public SkinConfig getSkinConfig(SkinType type, PlaySide side) {
		if (!independentPlaySides || side != PlaySide.P2 || !PlaySide.supports(type)) return getSkin()[type.getId()];
		ensureRightSideSettings();
		return rightSideSkin[PlaySide.index(type.getMode())];
	}

	public void setSkinConfig(SkinType type, PlaySide side, SkinConfig config) {
		if (independentPlaySides && side == PlaySide.P2 && PlaySide.supports(type)) {
			ensureRightSideSettings();
			rightSideSkin[PlaySide.index(type.getMode())] = config;
		} else getSkin()[type.getId()] = config;
	}

	public SkinConfig[] getSkinHistory(PlaySide side) {
		return side == PlaySide.P2 ? (rightSideSkinHistory == null ? new SkinConfig[0] : rightSideSkinHistory) : getSkinHistory();
	}

	public void setSkinHistory(PlaySide side, SkinConfig[] history) {
		if (side == PlaySide.P2) rightSideSkinHistory = history;
		else setSkinHistory(history);
	}

	private PlayModeConfig mode5 = new PlayModeConfig(Mode.BEAT_5K);

	private PlayModeConfig mode7 = new PlayModeConfig(Mode.BEAT_7K);

	private PlayModeConfig mode10 = new PlayModeConfig(Mode.BEAT_10K);

	private PlayModeConfig mode14 = new PlayModeConfig(Mode.BEAT_14K);

	private PlayModeConfig mode9 = new PlayModeConfig(Mode.POPN_9K);

	private PlayModeConfig mode24 = new PlayModeConfig(Mode.KEYBOARD_24K);

	private PlayModeConfig mode24double = new PlayModeConfig(Mode.KEYBOARD_24K_DOUBLE);
	/**
	 * HIDDENノートを表示するかどうか
	 */
	private boolean showhiddennote = false;
	/**
	 * 通過ノートを表示するかどうか
	 */
	private boolean showpastnote = false;
	/**
	 * LN(通常ロングノート)の終端キャップを描画するかどうか
	 */
	private boolean drawLongNoteEnd = true;
	
	/**
	 * チャートプレビューを使用するかどうか
	 */
	private boolean chartPreview = true;
	
	/**
	 * 選択中の選曲時ソート
	 */
	private int sort;
	/**
	 * 選択中の選曲時ソート
	 */
	private String sortid;

	/**
	 * Sort choices in cycling order. Numeric skin IDs remain unchanged.
	 */
	private BarSorter[] enabledBarSorters = BarSorter.defaultSorter.clone();

	/**
	 * 選曲時でのキー入力方式
	 */
	private int musicselectinput = 0;

	private IRConfig[] irconfig;
	
	// -- Stream
	private boolean enableRequest = false;
	private boolean notifyRequest = false;
	private int maxRequestCount = 30;
	public static final int MENU_WIDTH_MODE_AUTO = 0;
	public static final int MENU_WIDTH_MODE_COMPACT = 1;
	public static final int MENU_WIDTH_MODE_STANDARD = 2;
	public static final int MENU_WIDTH_MODE_WIDE = 3;
	public static final int MENU_WIDTH_MODE_FULL = 4;
	public static final int MENU_WIDTH_MODE_MIN = MENU_WIDTH_MODE_AUTO;
	public static final int MENU_WIDTH_MODE_MAX = MENU_WIDTH_MODE_FULL;

	private String menuTheme = "DARK";
	private String menuLanguage = "AUTO";
	private int menuWidthMode = MENU_WIDTH_MODE_AUTO;

	public PlayerConfig() {
		validate();
	}

    private transient ControllerBackend controllerBackend = ControllerBackend.JINPUT;

    public void selectControllerBackend(ControllerBackend backend) {
        controllerBackend = backend != null ? backend : ControllerBackend.JINPUT;
        if (mode5 != null) mode5.selectControllerBackend(controllerBackend, Mode.BEAT_5K);
        if (mode7 != null) mode7.selectControllerBackend(controllerBackend, Mode.BEAT_7K);
        if (mode10 != null) mode10.selectControllerBackend(controllerBackend, Mode.BEAT_10K);
        if (mode14 != null) mode14.selectControllerBackend(controllerBackend, Mode.BEAT_14K);
        if (mode9 != null) mode9.selectControllerBackend(controllerBackend, Mode.POPN_9K);
        if (mode24 != null) mode24.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K);
        if (mode24double != null) mode24double.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K_DOUBLE);
		if (rightSideInput != null) {
			for (int i = 0; i < Math.min(rightSideInput.length, SIDE_MODES.length); i++)
				if (rightSideInput[i] != null) rightSideInput[i].selectControllerBackend(controllerBackend, SIDE_MODES[i]);
		}
		if (keyBindingBanks != null) {
			for (Map.Entry<String, KeyBindingSlotBank> entry : keyBindingBanks.entrySet()) {
				final KeyBindingSlotBank bank = entry.getValue();
				if (bank == null || bank.slots == null) continue;
				final Mode bankMode = parseModeFromBankKey(entry.getKey());
				for (PlayModeConfig slotCfg : bank.slots) {
					if (slotCfg != null) {
						slotCfg.selectControllerBackend(controllerBackend, bankMode);
					}
				}
			}
		}
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

	public int getGauge() {
		return gauge;
	}

	public void setGauge(int gauge) {
		this.gauge = gauge;
	}

	/**
	 * BATTLE の 2P のゲージの種類。未設定なら 1P と同じ
	 */
	public int getGauge2P() {
		return gauge2P >= 0 ? gauge2P : gauge;
	}

	public void setGauge2P(int gauge2P) {
		this.gauge2P = MathUtils.clamp(gauge2P, 0, 5);
	}

	public int getRandom() {
		return random;
	}

	public void setRandom(int random) {
		this.random = random;
	}

	public int getJudgetiming() {
		return judgetiming;
	}

	public void setJudgetiming(int judgetiming) {
		this.judgetiming = judgetiming;
	}

	public boolean isNotesDisplayTimingAutoAdjust() {
		return notesDisplayTimingAutoAdjust;
	}

	public void setNotesDisplayTimingAutoAdjust(boolean notesDisplayTimingAutoAdjust) {
		this.notesDisplayTimingAutoAdjust = notesDisplayTimingAutoAdjust;
	}

	public int getNotesDisplayTimingAutoAdjustSpeed() {
		return notesDisplayTimingAutoAdjustSpeed;
	}

	public void setNotesDisplayTimingAutoAdjustSpeed(int speed) {
		this.notesDisplayTimingAutoAdjustSpeed = MathUtils.clamp(speed, AUTOADJUST_FAST, AUTOADJUST_SONG);
	}

	/**
	 * 自動調整の設定を 1 つの値で返す。0 は OFF、1 から 4 は速い・標準・ゆっくり・曲の終わりにまとめて。
	 * The auto adjust setting as one value: 0 is off, 1 to 4 are fast, standard, slow and once per song.
	 */
	public int getNotesDisplayTimingAutoAdjustMode() {
		return notesDisplayTimingAutoAdjust ? notesDisplayTimingAutoAdjustSpeed + 1 : 0;
	}

	/** @see #getNotesDisplayTimingAutoAdjustMode() */
	public void setNotesDisplayTimingAutoAdjustMode(int mode) {
		notesDisplayTimingAutoAdjust = mode > 0;
		if (mode > 0) {
			setNotesDisplayTimingAutoAdjustSpeed(mode - 1);
		}
	}

	public boolean isBpmguide() {
		return bpmguide;
	}

	public void setBpmguide(boolean bpmguide) {
		this.bpmguide = bpmguide;
	}

	public int getGaugeAutoShift() {
		return gaugeAutoShift;
	}

	public void setGaugeAutoShift(int gaugeAutoShift) {
		this.gaugeAutoShift = gaugeAutoShift;
	}

	public int getBottomShiftableGauge() {
		return bottomShiftableGauge;
	}

	public void setBottomShiftableGauge(int bottomShiftableGauge) {
		this.bottomShiftableGauge = bottomShiftableGauge;
	}

	public int getLnmode() {
		return lnmode;
	}

	public void setLnmode(int lnmode) {
		this.lnmode = lnmode;
	}

	public int getRandom2() {
		return random2;
	}

	public void setRandom2(int random2) {
		this.random2 = random2;
	}

	public int getDoubleoption() {
		return doubleoption;
	}

	/**
	 * DP オプション 0:OFF 1:FLIP を設定する。
	 * 旧設定の 2(BATTLE)/3(BATTLE AS) は KEY MODE CONVERT の DOUBLE MIRROR (手動/AUTO) として設定する
	 */
	public void setDoubleoption(int doubleoption) {
		resolveKeyModeConvert();
		if (doubleoption >= 2) {
			keyModeConvert = KeyModeConvert.DOUBLE_MIRROR.id();
			doubleMirrorScratch = doubleoption == 3 ? 1 : 0;
			this.doubleoption = 0;
		} else {
			this.doubleoption = KeyModeConvert.normalizeDoubleOption(doubleoption);
		}
	}

	/**
	 * KEY MODE CONVERT の ID ({@link KeyModeConvert#id()})
	 */
	public int getKeyModeConvert() {
		if (keyModeConvert >= 0) {
			return keyModeConvert;
		}
		return sevenToNinePattern > 0 ? KeyModeConvert.SEVEN_TO_NINE.id() : KeyModeConvert.OFF.id();
	}

	public void setKeyModeConvert(int keyModeConvert) {
		this.keyModeConvert = KeyModeConvert.get(keyModeConvert).id();
	}

	public int getDoubleMirrorScratch() {
		return doubleMirrorScratch;
	}

	public void setDoubleMirrorScratch(int doubleMirrorScratch) {
		this.doubleMirrorScratch = MathUtils.clamp(doubleMirrorScratch, 0, 1);
	}

	public int getExtranoteDepth() {
		return extranoteDepth;
	}

	public void setExtranoteDepth(int extranoteDepth) {
		this.extranoteDepth = extranoteDepth;
	}

	public int getExtranoteType() {
		return extranoteType;
	}

	public void setExtranoteType(int extranoteType) {
		this.extranoteType = extranoteType;
	}

	public boolean isExtranoteScratch() {
		return extranoteScratch;
	}

	public void setExtranoteScratch(boolean extranoteScratch) {
		this.extranoteScratch = extranoteScratch;
	}

	public boolean isShowjudgearea() {
		return showjudgearea;
	}

	public void setShowjudgearea(boolean showjudgearea) {
		this.showjudgearea = showjudgearea;
	}

	public boolean isMarkprocessednote() {
		return markprocessednote;
	}

	public void setMarkprocessednote(boolean markprocessednote) {
		this.markprocessednote = markprocessednote;
	}

	public PlayModeConfig getPlayConfig(Mode modeId) {
		switch (modeId != null ? modeId : Mode.BEAT_7K) {
		case BEAT_5K:
			return getMode5();
		case BEAT_7K:
			return getMode7();
		case BEAT_10K:
			return getMode10();
		case BEAT_14K:
			return getMode14();
		case POPN_9K:
			return getMode9();
		case KEYBOARD_24K:
			return getMode24();
		case KEYBOARD_24K_DOUBLE:
			return getMode24double();
		default:
			return getMode7();
		}
	}

	public PlayModeConfig getPlayConfig(int modeId) {
		switch (modeId) {
		case 7:
			return getMode7();
		case 5:
			return getMode5();
		case 14:
			return getMode14();
		case 10:
			return getMode10();
		case 9:
			return getMode9();
		case 25:
			return getMode24();
		case 50:
			return getMode24double();
		default:
			return getMode7();
		}
	}

	public PlayModeConfig getMode5() {
		if (mode5 == null) {
			mode5 = new PlayModeConfig(Mode.BEAT_5K);
			mode5.selectControllerBackend(controllerBackend, Mode.BEAT_5K);
		}
		return mode5;
	}

	public void setMode5(PlayModeConfig mode5) {
		this.mode5 = mode5;
		if (mode5 != null) mode5.selectControllerBackend(controllerBackend, Mode.BEAT_5K);
	}

	public PlayModeConfig getMode7() {
		if (mode7 == null) {
			mode7 = new PlayModeConfig(Mode.BEAT_7K);
			mode7.selectControllerBackend(controllerBackend, Mode.BEAT_7K);
		}
		return mode7;
	}

	public void setMode7(PlayModeConfig mode7) {
		this.mode7 = mode7;
		if (mode7 != null) mode7.selectControllerBackend(controllerBackend, Mode.BEAT_7K);
	}

	public PlayModeConfig getMode10() {
		if(mode10 == null || mode10.getController() == null || mode10.getController().length < 2) {
			mode10 = new PlayModeConfig(Mode.BEAT_10K);
			mode10.selectControllerBackend(controllerBackend, Mode.BEAT_10K);
			Logger.getGlobal().warning("mode10のPlayConfigを再構成");
		}
		return mode10;
	}

	public void setMode10(PlayModeConfig mode10) {
		this.mode10 = mode10;
		if (mode10 != null) mode10.selectControllerBackend(controllerBackend, Mode.BEAT_10K);
	}

	public PlayModeConfig getMode14() {
		if(mode14 == null || mode14.getController() == null || mode14.getController().length < 2) {
			mode14 = new PlayModeConfig(Mode.BEAT_14K);
			mode14.selectControllerBackend(controllerBackend, Mode.BEAT_14K);
			Logger.getGlobal().warning("mode14のPlayConfigを再構成");
		}
		return mode14;
	}

	public void setMode14(PlayModeConfig mode14) {
		this.mode14 = mode14;
		if (mode14 != null) mode14.selectControllerBackend(controllerBackend, Mode.BEAT_14K);
	}

	public PlayModeConfig getMode9() {
		if (mode9 == null) {
			mode9 = new PlayModeConfig(Mode.POPN_9K);
			mode9.selectControllerBackend(controllerBackend, Mode.POPN_9K);
		}
		return mode9;
	}

	public void setMode9(PlayModeConfig mode9) {
		this.mode9 = mode9;
		if (mode9 != null) mode9.selectControllerBackend(controllerBackend, Mode.POPN_9K);
	}

	public PlayModeConfig getMode24() {
		if (mode24 == null) {
			mode24 = new PlayModeConfig(Mode.KEYBOARD_24K);
			mode24.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K);
		}
		return mode24;
	}

	public void setMode24(PlayModeConfig mode24) {
		this.mode24 = mode24;
		if (mode24 != null) mode24.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K);
	}

	public PlayModeConfig getMode24double() {
		if(mode24double == null || mode24double.getController() == null || mode24double.getController().length < 2) {
			mode24double = new PlayModeConfig(Mode.KEYBOARD_24K_DOUBLE);
			mode24double.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K_DOUBLE);
			Logger.getGlobal().warning("mode24doubleのPlayConfigを再構成");
		}
		return mode24double;
	}

	public void setMode24double(PlayModeConfig mode24double) {
		this.mode24double = mode24double;
		if (mode24double != null) mode24double.selectControllerBackend(controllerBackend, Mode.KEYBOARD_24K_DOUBLE);
	}

	public void setMode(Mode m)  {
		setModeFilter(ModeFilter.fromMode(m));
	}

	public Mode getMode()  {
		return getModeFilter().getPrimaryMode();
	}

	public void setModeFilter(ModeFilter modeFilter) {
		this.modeFilter = modeFilter != null ? modeFilter : ModeFilter.ALL;
		this.mode = this.modeFilter.getPrimaryMode();
	}

	public ModeFilter getModeFilter() {
		if (modeFilter == null) {
			modeFilter = ModeFilter.fromMode(mode);
		}
		return modeFilter;
	}

	public ModeFilter[] getEnabledModeFilters() {
		return enabledModeFilters.clone();
	}

	public void setEnabledModeFilters(ModeFilter[] enabledModeFilters) {
		this.enabledModeFilters = sanitizeModeFilters(enabledModeFilters);
	}

	public boolean isModeFilterEnabled(ModeFilter filter) {
		for (ModeFilter enabledFilter : enabledModeFilters) {
			if (enabledFilter == filter) {
				return true;
			}
		}
		return false;
	}

	public void setDifficultyFilter(DifficultyFilter difficultyFilter) {
		this.difficultyFilter = difficultyFilter != null ? difficultyFilter : DifficultyFilter.ALL;
	}

	public DifficultyFilter getDifficultyFilter() {
		if (difficultyFilter == null) {
			difficultyFilter = DifficultyFilter.ALL;
		}
		return difficultyFilter;
	}
	
	public int getSort() {
		return this.sort ;
	}

	public void setSort(int sort) {
		this.sort = sort;
	}

	public String getSortid() {
		return sortid;
	}

	public void setSortid(String sortid) {
		this.sortid = sortid;
	}

	public BarSorter[] getEnabledBarSorters() {
		return enabledBarSorters.clone();
	}

	public void setEnabledBarSorters(BarSorter[] sorters) {
		enabledBarSorters = sanitizeBarSorters(sorters);
	}

	public void cycleBarSorter(int direction) {
		int index = -1;
		for (int i = 0; i < enabledBarSorters.length; i++) {
			if (enabledBarSorters[i].name().equals(sortid)) {
				index = i;
				break;
			}
		}
		int next = index < 0 ? (direction >= 0 ? 0 : enabledBarSorters.length - 1)
				: Math.floorMod(index + (direction >= 0 ? 1 : -1), enabledBarSorters.length);
		BarSorter selected = enabledBarSorters[next];
		sortid = selected.name();
		// Keep the legacy eight-choice numeric property independent of array order.
		for (int i = 0; i < BarSorter.defaultSorter.length; i++) {
			if (BarSorter.defaultSorter[i] == selected) {
				sort = i;
				break;
			}
		}
	}


	public int getMusicselectinput() {
		return musicselectinput;
	}

	public void setMusicselectinput(int musicselectinput) {
		this.musicselectinput = musicselectinput;
	}

	public SkinConfig[] getSkin() {
		if(skin == null || skin.length != SkinType.getMaxSkinTypeID() + 1) {
			if (skin == null) {
				skin = new SkinConfig[SkinType.getMaxSkinTypeID() + 1];
			} else {
			skin = Arrays.copyOf(skin, SkinType.getMaxSkinTypeID() + 1);
			}
			for (int i = 0; i < skin.length; i++) {
				if (skin[i] == null || !skin[i].validate()) {
					skin[i] = getDefaultSkinConfig(i);
				}
			}
			Logger.getGlobal().warning("skinを再構成");
		}
		return skin;
	}

	public void setSkin(SkinConfig[] skin) {
		this.skin = skin;
	}

	public SkinConfig[] getSkinHistory() {
		return skinHistory;
	}

	public void setSkinHistory(SkinConfig[] skinHistory) {
		this.skinHistory = skinHistory;
	}

	public IRConfig[] getIrconfig() {
		return irconfig;
	}

	public void setIrconfig(IRConfig[] irconfig) {
		this.irconfig = irconfig;
	}

	public String getTargetid() {
		return targetid;
	}

	public void setTargetid(String targetid) {
		this.targetid = targetid;
	}

	public String[] getTargetlist() {
		return targetlist;
	}

	public void setTargetlist(String[] targetlist) {
		this.targetlist = targetlist;
	}

	public int getMisslayerDuration() {
		if(misslayerDuration < 0) {
			misslayerDuration = 0;
		}
		return misslayerDuration;
	}

	public void setMisslayerDuration(int misslayerTime) {
		this.misslayerDuration = misslayerTime;
	}

	public boolean isCustomJudge() {
		return customJudge;
	}

	public void setCustomJudge(boolean customJudge) {
		this.customJudge = customJudge;
	}

	public int getKeyJudgeWindowRatePerfectGreat() {
		return keyJudgeWindowRatePerfectGreat;
	}

	public void setKeyJudgeWindowRatePerfectGreat(int judgeWindowRatePerfectGreat) {
		this.keyJudgeWindowRatePerfectGreat = judgeWindowRatePerfectGreat;
	}

	public int getKeyJudgeWindowRateGreat() {
		return keyJudgeWindowRateGreat;
	}

	public void setKeyJudgeWindowRateGreat(int judgeWindowRateGreat) {
		this.keyJudgeWindowRateGreat = judgeWindowRateGreat;
	}

	public int getKeyJudgeWindowRateGood() {
		return keyJudgeWindowRateGood;
	}

	public void setKeyJudgeWindowRateGood(int judgeWindowRateGood) {
		this.keyJudgeWindowRateGood = judgeWindowRateGood;
	}

	public int getScratchJudgeWindowRatePerfectGreat() {
		return scratchJudgeWindowRatePerfectGreat;
	}

	public void setScratchJudgeWindowRatePerfectGreat(int judgeWindowRatePerfectGreat) {
		this.scratchJudgeWindowRatePerfectGreat = judgeWindowRatePerfectGreat;
	}

	public int getScratchJudgeWindowRateGreat() {
		return scratchJudgeWindowRateGreat;
	}

	public void setScratchJudgeWindowRateGreat(int judgeWindowRateGreat) {
		this.scratchJudgeWindowRateGreat = judgeWindowRateGreat;
	}

	public int getScratchJudgeWindowRateGood() {
		return scratchJudgeWindowRateGood;
	}

	public void setScratchJudgeWindowRateGood(int judgeWindowRateGood) {
		this.scratchJudgeWindowRateGood = judgeWindowRateGood;
	}

	public int getLongnoteMarginRate() {
		return longnoteMarginRate;
	}

	public void setLongnoteMarginRate(int longnoteMarginRate) {
		this.longnoteMarginRate = longnoteMarginRate;
	}

	public int getHranThresholdBPM() {
		return hranThresholdBPM;
	}

	public void setHranThresholdBPM(int hranThresholdBPM) {
		this.hranThresholdBPM = hranThresholdBPM;
	}

	/**
	 * 7to9 の皿位置 1〜6。旧設定の 0(OFF) は既定値 (SC2KEY3~9) を返す
	 */
	public int getSevenToNinePattern() {
		return sevenToNinePattern >= 1 && sevenToNinePattern <= 6 ? sevenToNinePattern
				: KeyModeConvert.Setting.DEFAULT_SEVEN_TO_NINE_PATTERN;
	}

	/**
	 * 7to9 の皿位置 1〜6 を設定する。変換の種類は変えない
	 */
	public void setSevenToNinePattern(int sevenToNinePattern) {
		resolveKeyModeConvert();
		this.sevenToNinePattern = MathUtils.clamp(sevenToNinePattern, 1, 6);
	}

	public int getSevenToNineType() {
		return sevenToNineType;
	}

	public void setSevenToNineType(int sevenToNineType) {
		this.sevenToNineType = sevenToNineType;
	}

	public int getExitPressDuration() {
		return exitPressDuration;
	}

	public void setExitPressDuration(int exitPressDuration) {
		this.exitPressDuration = MathUtils.clamp(exitPressDuration, EXIT_PRESS_DURATION_MIN, EXIT_PRESS_DURATION_MAX);
	}

	public int getEscAbortPressDuration() {
		return escAbortPressDuration > 0 ? escAbortPressDuration : ESC_ABORT_PRESS_DURATION_DEFAULT;
	}

	public void setEscAbortPressDuration(int escAbortPressDuration) {
		this.escAbortPressDuration = sanitizeEscAbortPressDuration(escAbortPressDuration);
		this.escShortPressDuration = sanitizeEscShortPressDuration(this.escShortPressDuration, this.escAbortPressDuration);
	}

	public int getEscShortPressDuration() {
		return sanitizeEscShortPressDuration(escShortPressDuration, getEscAbortPressDuration());
	}

	public void setEscShortPressDuration(int escShortPressDuration) {
		this.escShortPressDuration = sanitizeEscShortPressDuration(escShortPressDuration, getEscAbortPressDuration());
	}

	private static int sanitizeEscAbortPressDuration(int value) {
		return value <= 0 ? ESC_ABORT_PRESS_DURATION_DEFAULT
				: MathUtils.clamp(value, ESC_ABORT_PRESS_DURATION_MIN, ESC_ABORT_PRESS_DURATION_MAX);
	}

	private static int sanitizeEscShortPressDuration(int value, int abortDurationMs) {
		final int effectiveAbort = sanitizeEscAbortPressDuration(abortDurationMs);
		final int raw = value <= 0 ? ESC_SHORT_PRESS_DURATION_DEFAULT
				: MathUtils.clamp(value, ESC_SHORT_PRESS_DURATION_MIN, ESC_SHORT_PRESS_DURATION_MAX);
		final int maxAllowed = Math.max(ESC_SHORT_PRESS_DURATION_MIN, effectiveAbort - ESC_SHORT_TO_ABORT_MIN_GAP_MS);
		return Math.min(raw, maxAllowed);
	}

	/** Hierarchical play settings of this profile (never {@code null}). */
	public bms.player.beatoraja.menu.HierarchicalSettingsConfig getHierarchicalSettings() {
		if (hierarchicalSettings == null) {
			hierarchicalSettings = new bms.player.beatoraja.menu.HierarchicalSettingsConfig();
		}
		return hierarchicalSettings;
	}

	public void setHierarchicalSettings(bms.player.beatoraja.menu.HierarchicalSettingsConfig hierarchicalSettings) {
		this.hierarchicalSettings = hierarchicalSettings;
		getHierarchicalSettings().validate();
	}

	public int getAutoJudgeCalibrationMode() {
		return autoJudgeCalibrationMode;
	}

	public void setAutoJudgeCalibrationMode(int autoJudgeCalibrationMode) {
		this.autoJudgeCalibrationMode = MathUtils.clamp(
				autoJudgeCalibrationMode, AUTO_JUDGE_CALIBRATION_OFF, AUTO_JUDGE_CALIBRATION_LR2);
	}

	public bms.player.beatoraja.menu.PlayHotkeyConfig getPlayHotkeys() {
		if (playHotkeys == null) {
			playHotkeys = new bms.player.beatoraja.menu.PlayHotkeyConfig();
		}
		return playHotkeys;
	}

	public void setPlayHotkeys(bms.player.beatoraja.menu.PlayHotkeyConfig playHotkeys) {
		this.playHotkeys = playHotkeys != null ? playHotkeys : new bms.player.beatoraja.menu.PlayHotkeyConfig();
		this.playHotkeys.validate();
	}

	public bms.player.beatoraja.skin.CoreVisualSettings getCoreVisualSettings() {
		if (coreVisualSettings == null) {
			coreVisualSettings = new bms.player.beatoraja.skin.CoreVisualSettings();
		}
		return coreVisualSettings;
	}

	public void setCoreVisualSettings(bms.player.beatoraja.skin.CoreVisualSettings coreVisualSettings) {
		this.coreVisualSettings = coreVisualSettings != null ? coreVisualSettings
				: new bms.player.beatoraja.skin.CoreVisualSettings();
		this.coreVisualSettings.validate();
	}

	public bms.player.beatoraja.pattern.RandomTrainerConfig getRandomTrainer() {
		if (randomTrainer == null) {
			randomTrainer = new bms.player.beatoraja.pattern.RandomTrainerConfig();
		}
		return randomTrainer;
	}

	public void setRandomTrainer(bms.player.beatoraja.pattern.RandomTrainerConfig randomTrainer) {
		this.randomTrainer = randomTrainer != null ? randomTrainer
				: new bms.player.beatoraja.pattern.RandomTrainerConfig();
		this.randomTrainer.validate();
	}

	public bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs getSkinPanelLayout() {
		if (skinPanelLayout == null) {
			skinPanelLayout = new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();
		}
		return skinPanelLayout;
	}

	public void setSkinPanelLayout(bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs skinPanelLayout) {
		this.skinPanelLayout = skinPanelLayout != null ? skinPanelLayout
				: new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();
		this.skinPanelLayout.validate();
	}

	public bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs getHotkeyPanelLayout() {
		if (hotkeyPanelLayout == null) {
			hotkeyPanelLayout = new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();
		}
		return hotkeyPanelLayout;
	}

	public void setHotkeyPanelLayout(bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs hotkeyPanelLayout) {
		this.hotkeyPanelLayout = hotkeyPanelLayout != null ? hotkeyPanelLayout
				: new bms.player.beatoraja.menu.FloatingPanelLayout.FloatingPanelPrefs();
		this.hotkeyPanelLayout.validate();
	}

	public String getMenuTheme() {
		return normalizeMenuTheme(menuTheme);
	}

	public void setMenuTheme(String menuTheme) {
		this.menuTheme = normalizeMenuTheme(menuTheme);
	}

	public boolean isLightMenuTheme() {
		return "LIGHT".equals(getMenuTheme());
	}

	private static String normalizeMenuTheme(String value) {
		return "LIGHT".equalsIgnoreCase(value) ? "LIGHT" : "DARK";
	}

	public String getMenuLanguage() {
		return normalizeMenuLanguage(menuLanguage);
	}

	public void setMenuLanguage(String menuLanguage) {
		this.menuLanguage = normalizeMenuLanguage(menuLanguage);
	}

	private static String normalizeMenuLanguage(String value) {
		if (value != null) {
			final String trimmed = value.trim();
			if ("ZH".equalsIgnoreCase(trimmed)) {
				return "ZH";
			}
			if ("JA".equalsIgnoreCase(trimmed)) {
				return "JA";
			}
			if ("EN".equalsIgnoreCase(trimmed)) {
				return "EN";
			}
		}
		return "AUTO";
	}

	public int getMenuWidthMode() {
		return normalizeMenuWidthMode(menuWidthMode);
	}

	public void setMenuWidthMode(int menuWidthMode) {
		this.menuWidthMode = normalizeMenuWidthMode(menuWidthMode);
	}

	public static int normalizeMenuWidthMode(int value) {
		return MathUtils.clamp(value, MENU_WIDTH_MODE_MIN, MENU_WIDTH_MODE_MAX);
	}

	public boolean isGuideSE() {
		return isGuideSE;
	}

	public void setGuideSE(boolean isGuideSE) {
		this.isGuideSE = isGuideSE;
	}

	public boolean isGuideSEAtLNStart() {
		return guideSEAtLNStart;
	}

	public void setGuideSEAtLNStart(boolean guideSEAtLNStart) {
		this.guideSEAtLNStart = guideSEAtLNStart;
	}

	public boolean isWindowHold() {
		return isWindowHold;
	}

	public void setWindowHold(boolean isWindowHold) {
		this.isWindowHold = isWindowHold;
	}
	
	public boolean isRandomSelect() {
		return isRandomSelect;
	}
	
	public void setRandomSelect(boolean isRandomSelect) {
		this.isRandomSelect = isRandomSelect;
	}

	public boolean isChartPreview() {
		return chartPreview;
	}

	public void setChartPreview(boolean chartPreview) {
		this.chartPreview = chartPreview;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public void setAutoSaveReplay(int autoSaveReplay[]){
		this.autosavereplay = autoSaveReplay;
	}

	public int[] getAutoSaveReplay(){
		return autosavereplay;
	}

	public boolean isSaveReplayLog() {
		return saveReplayLog;
	}

	public void setSaveReplayLog(boolean saveReplayLog) {
		this.saveReplayLog = saveReplayLog;
	}

	public boolean isShowhiddennote() {
		return showhiddennote;
	}

	public void setShowhiddennote(boolean showhiddennote) {
		this.showhiddennote = showhiddennote;
	}

	public boolean isShowpastnote() {
		return showpastnote;
	}

	public void setShowpastnote(boolean showpastnote) {
		this.showpastnote = showpastnote;
	}

	public boolean isDrawLongNoteEnd() {
		return drawLongNoteEnd;
	}

	public void setDrawLongNoteEnd(boolean drawLongNoteEnd) {
		this.drawLongNoteEnd = drawLongNoteEnd;
	}

	
	// --Stream
	public boolean getRequestEnable() {
        return enableRequest;
    }

	public boolean getRequestNotify() {
        return notifyRequest;
    }

    public void setRequestEnable(boolean requestEnable) {
        this.enableRequest = requestEnable;
    }

    public void setRequestNotify(boolean notifyEnable) {
        this.notifyRequest = notifyEnable;
    }

    public int getMaxRequestCount() {
        return maxRequestCount;
    }

    public void setMaxRequestCount(int maxRequestCount) {
        this.maxRequestCount = maxRequestCount;
    }

	public int getShortcutBinding(KeyboardShortcut action) {
		return selectShortcuts.getOrDefault(action.name(), action.defaultBinding());
	}

	public KeyboardShortcut getShortcutConflict(KeyboardShortcut action, int binding) {
		if (binding != KeyboardShortcut.DISABLED) for (var other : KeyboardShortcut.values())
			if (other != action && action.overlaps(other) && getShortcutBinding(other) == binding) return other;
		return null;
	}

	public boolean setShortcutBinding(KeyboardShortcut action, int key) {
		if (!action.isAssignable(key) || getShortcutConflict(action, key) != null) return false;
		if (key == action.defaultBinding()) selectShortcuts.remove(action.name());
		else selectShortcuts.put(action.name(), key);
		return true;
	}

	public void resetShortcuts() {
		selectShortcuts.clear();
	}

	private void validateShortcuts() {
		var overrides = new HashMap<String, Integer>();
		if (selectShortcuts != null) for (var action : KeyboardShortcut.values()) {
			Integer key = selectShortcuts.get(action.name());
			if (key != null && key != action.defaultBinding() && action.isAssignable(key))
				overrides.put(action.name(), key);
		}
		selectShortcuts = overrides;
		// Restore invalid collisions without rejecting intentional swaps of defaults.
		while (true) {
			var collisions = EnumSet.noneOf(KeyboardShortcut.class);
			for (var action : KeyboardShortcut.values())
				if (overrides.containsKey(action.name())
						&& getShortcutConflict(action, getShortcutBinding(action)) != null)
					collisions.add(action);
			if (collisions.isEmpty()) break;
			for (var action : collisions) overrides.remove(action.name());
		}
	}

	/**
	 * Whether LR2 mode is globally enabled. When unset on a legacy profile, derives deterministically from
	 * {@link #primaryScoringRuleIds}: {@code BEAT_7K} wins if it holds a valid rule id, otherwise any valid
	 * {@code "lr2"} entry enables LR2 mode.
	 */
	public boolean isLr2Mode() {
		return lr2Mode != null ? lr2Mode : deriveLegacyLr2Mode();
	}

	/**
	 * Whether simultaneous dual-rule scoring is globally enabled. When unset on a legacy profile, derives
	 * {@code true} if {@link #secondaryScoringRuleIds} contains {@code "lr2"} or legacy LR2 mode is active
	 * (upstream 0.9.0 always ran independent beatoraja alongside LR2 primary).
	 */
	public boolean isSyncScoring() {
		return syncScoring != null ? syncScoring : deriveLegacySyncScoring();
	}

	public void setLr2Mode(boolean enabled) {
		if (this.syncScoring == null) {
			this.syncScoring = isSyncScoring();
		}
		this.lr2Mode = enabled;
	}

	public void setSyncScoring(boolean enabled) {
		if (this.lr2Mode == null) {
			this.lr2Mode = isLr2Mode();
		}
		this.syncScoring = enabled;
	}

	/**
	 * Materializes {@link #lr2Mode} and {@link #syncScoring} from legacy maps once so explicit booleans are
	 * persisted and legacy maps are never re-imported on future restarts, while keeping legacy maps untouched
	 * for downgrade safety.
	 */
	public void resolveScoringSwitches() {
		boolean resolvedLr2 = this.lr2Mode != null ? this.lr2Mode : deriveLegacyLr2Mode();
		boolean resolvedSync = this.syncScoring != null ? this.syncScoring : deriveLegacySyncScoring();
		this.lr2Mode = resolvedLr2;
		this.syncScoring = resolvedSync;
	}

	private boolean deriveLegacyLr2Mode() {
		if (primaryScoringRuleIds == null || primaryScoringRuleIds.isEmpty()) {
			return false;
		}
		String beat7k = primaryScoringRuleIds.get(Mode.BEAT_7K.name());
		if (SecondaryScoringRule.byId(beat7k) != null) {
			return SecondaryScoringRule.LR2.id().equals(beat7k);
		}
		for (String value : primaryScoringRuleIds.values()) {
			if (SecondaryScoringRule.LR2.id().equals(value)) {
				return true;
			}
		}
		return false;
	}

	private boolean deriveLegacySyncScoring() {
		if (lr2Mode == null && deriveLegacyLr2Mode()) {
			return true;
		}
		if (secondaryScoringRuleIds != null) {
			for (String id : secondaryScoringRuleIds) {
				if (SecondaryScoringRule.LR2.id().equals(id)) {
					return true;
				}
			}
		}
		return false;
	}

	private void pruneSecondaryScoringRuleIds() {
		var rules = new LinkedHashSet<String>();
		if (secondaryScoringRuleIds != null) for (String id : secondaryScoringRuleIds) {
			var rule = SecondaryScoringRule.byId(id);
			if (rule != null && rule != SecondaryScoringRule.BEATORAJA) rules.add(rule.id());
		}
		secondaryScoringRuleIds = rules.toArray(String[]::new);
	}

	public String[] getSecondaryScoringRuleIds() {
		return secondaryScoringRuleIds.clone();
	}

	public SecondaryScoringRule getPrimaryScoringRule(Mode mode) {
		return isLr2Mode() ? SecondaryScoringRule.LR2 : SecondaryScoringRule.BEATORAJA;
	}

	public void setPrimaryScoringRule(Mode mode, SecondaryScoringRule rule) {
		setLr2Mode(rule == SecondaryScoringRule.LR2);
	}

	public void setSecondaryScoringRuleIds(String[] ids) {
		secondaryScoringRuleIds = ids != null ? ids.clone() : new String[0];
		pruneSecondaryScoringRuleIds();
		boolean hasLr2 = false;
		for (String id : secondaryScoringRuleIds) {
			if (SecondaryScoringRule.LR2.id().equals(id)) {
				hasLr2 = true;
				break;
			}
		}
		setSyncScoring(hasLr2);
	}

	/**
	 * 旧設定の 7to9 (sevenToNinePattern 1〜6) と DP オプションの BATTLE (doubleoption 2/3) を
	 * KEY MODE CONVERT に移す。両方有効だった場合は、7KEYS で実際に効いていた BATTLE を優先する
	 */
	private void migrateKeyModeConvert() {
		if (doubleoption >= 2) {
			keyModeConvert = KeyModeConvert.DOUBLE_MIRROR.id();
			doubleMirrorScratch = doubleoption == 3 ? 1 : 0;
		}
		doubleoption = KeyModeConvert.normalizeDoubleOption(doubleoption);
		if (keyModeConvert >= 0) {
			keyModeConvert = KeyModeConvert.get(keyModeConvert).id();
		}
		doubleMirrorScratch = MathUtils.clamp(doubleMirrorScratch, 0, 1);
		sevenToNinePattern = MathUtils.clamp(sevenToNinePattern, 0, 6);
	}

	/**
	 * 未指定 (旧設定) の KEY MODE CONVERT を、旧設定から読み取った値で確定する
	 */
	private void resolveKeyModeConvert() {
		if (keyModeConvert < 0) {
			keyModeConvert = getKeyModeConvert();
		}
	}

	public void validate() {
		pruneSecondaryScoringRuleIds();
		// Rules removed from this build (or otherwise unknown) fall back to beatoraja.
		if (primaryScoringRuleIds == null) primaryScoringRuleIds = new HashMap<>();
		primaryScoringRuleIds.entrySet().removeIf(e -> e.getKey() == null || SecondaryScoringRule.byId(e.getValue()) == null);
		validateShortcuts();
		if(skin == null) {
			skin = new SkinConfig[SkinType.getMaxSkinTypeID() + 1];
		}
		if(skinHistory == null) {
			skinHistory = new SkinConfig[0];
		}
		if(skin.length != SkinType.getMaxSkinTypeID() + 1) {
			skin = Arrays.copyOf(skin, SkinType.getMaxSkinTypeID() + 1);
		}
		for(int i = 0;i < skin.length;i++) {
			if(skin[i] == null || !skin[i].validate()) {
				skin[i] = getDefaultSkinConfig(i);
			}
		}
		if (skinHistory.length > MAX_SKIN_HISTORY_ENTRIES) {
			skinHistory = Arrays.copyOf(skinHistory, MAX_SKIN_HISTORY_ENTRIES);
		}
		skinHistory = Validatable.removeInvalidElements(skinHistory);

		if(mode5 == null) {
			mode5 = new PlayModeConfig(Mode.BEAT_5K);
		}

		if(mode7 == null) {
			mode7 = new PlayModeConfig(Mode.BEAT_7K);
		}
		if(mode14 == null) {
			mode14 = new PlayModeConfig(Mode.BEAT_14K);
		}
		if(mode10 == null) {
			mode10 = new PlayModeConfig(Mode.BEAT_10K);
		}
		if(mode9 == null) {
			mode9 = new PlayModeConfig(Mode.POPN_9K);
		}
		if(mode24 == null) {
			mode24 = new PlayModeConfig(Mode.KEYBOARD_24K);
		}
		if(mode24double == null) {
			mode24double = new PlayModeConfig(Mode.KEYBOARD_24K_DOUBLE);
		}
		selectControllerBackend(controllerBackend);
		mode5.validate(Mode.BEAT_5K);
		mode7.validate(Mode.BEAT_7K);
		mode10.validate(Mode.BEAT_10K);
		mode14.validate(Mode.BEAT_14K);
		mode9.validate(Mode.POPN_9K);
		mode24.validate(Mode.KEYBOARD_24K);
		mode24double.validate(Mode.KEYBOARD_24K_DOUBLE);
		if (rightSideInput != null) {
			for (int i = 0; i < Math.min(SIDE_MODES.length, rightSideInput.length); i++) {
				if (rightSideInput[i] != null) {
					rightSideInput[i].setPlayconfig(null);
					rightSideInput[i].validateInputs(SIDE_MODES[i]);
				}
			}
		}
		if (independentPlaySides || rightSideSkin != null) {
			ensureRightSideSettings();
		}
		if (activePlaySide == null) {
			activePlaySide = PlaySide.P1;
		}
		if (keyBindingBanks != null) {
			for (var entry : keyBindingBanks.entrySet()) {
				final KeyBindingSlotBank bank = entry.getValue();
				if (bank == null) continue;
				final Mode bankMode = parseModeFromBankKey(entry.getKey());
				bank.normalize(bankMode);
			}
		}
		if (rightSideSkinHistory != null) {
			if (rightSideSkinHistory.length > MAX_SKIN_HISTORY_ENTRIES)
				rightSideSkinHistory = Arrays.copyOf(rightSideSkinHistory, MAX_SKIN_HISTORY_ENTRIES);
			rightSideSkinHistory = Validatable.removeInvalidElements(rightSideSkinHistory);
		}

		sort = MathUtils.clamp(sort, 0 , BarSorter.defaultSorter.length - 1);
		enabledBarSorters = sanitizeBarSorters(enabledBarSorters);
		if(!isKnownBarSorter(sortid)) {
			sortid = BarSorter.defaultSorter[sort].name();
		}

		gauge = MathUtils.clamp(gauge, 0, 5);
		gauge2P = gauge2P < 0 ? -1 : MathUtils.clamp(gauge2P, 0, 5);
		gaugeAutoShift = MathUtils.clamp(gaugeAutoShift, GAUGEAUTOSHIFT_NONE, GAUGEAUTOSHIFT_SELECT_TO_UNDER);
		bottomShiftableGauge = MathUtils.clamp(bottomShiftableGauge, GrooveGauge.ASSISTEASY, GrooveGauge.NORMAL);
		random = MathUtils.clamp(random, 0, 9);
		random2 = MathUtils.clamp(random2, 0, 9);
		migrateKeyModeConvert();
		name = sanitizePlayerName(name);
		chartReplicationMode = chartReplicationMode != null && !chartReplicationMode.isBlank() ? chartReplicationMode : "NONE";
		targetid = targetid != null && !targetid.isBlank() ? targetid : "MAX";
		targetlist = sanitizeTargetList(targetlist);
		judgetiming = MathUtils.clamp(judgetiming, JUDGETIMING_MIN, JUDGETIMING_MAX);
		notesDisplayTimingAutoAdjustSpeed = MathUtils.clamp(notesDisplayTimingAutoAdjustSpeed, AUTOADJUST_FAST, AUTOADJUST_SONG);
		misslayerDuration = MathUtils.clamp(misslayerDuration, MISS_LAYER_DURATION_MIN, MISS_LAYER_DURATION_MAX);
		if (modeFilter == null || (mode != null && modeFilter == ModeFilter.ALL)) {
			setModeFilter(ModeFilter.fromMode(mode));
		} else {
			setModeFilter(modeFilter);
		}
		enabledModeFilters = sanitizeModeFilters(enabledModeFilters);
		setDifficultyFilter(difficultyFilter);
		musicselectinput = MathUtils.clamp(musicselectinput, 0, 2);
		lnmode = MathUtils.clamp(lnmode, 0, 2);
		keyJudgeWindowRatePerfectGreat = MathUtils.clamp(keyJudgeWindowRatePerfectGreat, 25, 400);
		keyJudgeWindowRateGreat = MathUtils.clamp(keyJudgeWindowRateGreat, 0, 400);
		keyJudgeWindowRateGood = MathUtils.clamp(keyJudgeWindowRateGood, 0, 400);
		scratchJudgeWindowRatePerfectGreat = MathUtils.clamp(scratchJudgeWindowRatePerfectGreat, 25, 400);
		scratchJudgeWindowRateGreat = MathUtils.clamp(scratchJudgeWindowRateGreat, 0, 400);
		scratchJudgeWindowRateGood = MathUtils.clamp(scratchJudgeWindowRateGood, 0, 400);
		longnoteMarginRate = MathUtils.clamp(longnoteMarginRate, 0, 400);
		hranThresholdBPM = MathUtils.clamp(hranThresholdBPM, HRAN_THRESHOLD_BPM_MIN, HRAN_THRESHOLD_BPM_MAX);
		
		if(autosavereplay == null) {
			autosavereplay = new int[4];
		}
		if(autosavereplay.length != 4) {
			autosavereplay = Arrays.copyOf(autosavereplay, 4);
		}
		sevenToNineType = MathUtils.clamp(sevenToNineType, 0, 2);
		exitPressDuration = MathUtils.clamp(exitPressDuration, EXIT_PRESS_DURATION_MIN, EXIT_PRESS_DURATION_MAX);

		scrollMode = MathUtils.clamp(scrollMode, 0, ScrollSpeedModifier.Mode.values().length);
		scrollSection = MathUtils.clamp(scrollSection, 1, 1024);
		scrollRate = clampFinite(scrollRate, 0, 1.0, 0.5);
		longnoteMode = MathUtils.clamp(longnoteMode, 0, LongNoteModifier.Mode.values().length);
		longnoteRate = clampFinite(longnoteRate, 0.0, 1.0, 1.0);
		mineMode = MathUtils.clamp(mineMode, 0, MineNoteModifier.Mode.values().length);
		extranoteDepth = MathUtils.clamp(extranoteDepth, EXTRA_NOTE_DEPTH_MIN, EXTRA_NOTE_DEPTH_MAX);

		if(irconfig == null || irconfig.length == 0) {
			String[] irnames = IRConnectionManager.getAllAvailableIRConnectionName();
			irconfig = new IRConfig[irnames.length];
			for(int i = 0;i < irnames.length;i++) {
				irconfig[i] = new IRConfig();
				irconfig[i].setIrname(irnames[i]);
			}
		}
		
		for(int i = 0;i < irconfig.length;i++) {
			if(irconfig[i] == null || irconfig[i].getIrname() == null) {
				continue;
			}
			for(int j = i + 1;j < irconfig.length;j++) {
				if(irconfig[j] != null && irconfig[i].getIrname().equals(irconfig[j].getIrname())) {
					irconfig[j].setIrname(null);
				}				
			}
		}
		irconfig = Validatable.removeInvalidElements(irconfig);

		// --Stream
		maxRequestCount = MathUtils.clamp(maxRequestCount, MAX_REQUEST_COUNT_MIN, MAX_REQUEST_COUNT_MAX);

		escAbortPressDuration = sanitizeEscAbortPressDuration(escAbortPressDuration);
		escShortPressDuration = sanitizeEscShortPressDuration(escShortPressDuration, escAbortPressDuration);
		autoJudgeCalibrationMode = MathUtils.clamp(
				autoJudgeCalibrationMode, AUTO_JUDGE_CALIBRATION_OFF, AUTO_JUDGE_CALIBRATION_LR2);
		getPlayHotkeys().validate();
		getCoreVisualSettings().validate();
		getRandomTrainer().validate();
		getSkinPanelLayout().validate();
		getHotkeyPanelLayout().validate();
		menuTheme = normalizeMenuTheme(menuTheme);
		menuLanguage = normalizeMenuLanguage(menuLanguage);
		menuWidthMode = normalizeMenuWidthMode(menuWidthMode);
		final bms.player.beatoraja.menu.HierarchicalSettingsConfig hs = getHierarchicalSettings();
		hs.validate();
		final boolean legacy = hs.getSchemaVersion() == 1;
		final var resolver = new bms.player.beatoraja.menu.SettingsResolver(this);
		if (legacy) resolver.migrateRelativeCoverLayers();
		if (legacy || hs.getSchemaVersion() == bms.player.beatoraja.menu.HierarchicalSettingsConfig.CURRENT_SCHEMA_VERSION) {
			for (PlayModeConfig pmc : new PlayModeConfig[] { mode5, mode7, mode10, mode14, mode9, mode24, mode24double }) {
				if (pmc == null) continue;
				pmc.getPlayconfig().normalizeLaneCover(legacy);
				PlayConfig second = pmc.existingBattle2PPlayconfig();
				if (second != null) second.normalizeLaneCover(legacy);
			}
			if (legacy) hs.setSchemaVersion(bms.player.beatoraja.menu.HierarchicalSettingsConfig.CURRENT_SCHEMA_VERSION);
		}
		resolver.materializeModesFollowingGlobal();
	}

	private static BarSorter[] sanitizeBarSorters(BarSorter[] sorters) {
		if (sorters == null || sorters.length == 0) {
			return BarSorter.defaultSorter.clone();
		}
		Set<BarSorter> uniqueSorters = new LinkedHashSet<>();
		for (BarSorter sorter : sorters) {
			if (sorter != null) {
				uniqueSorters.add(sorter);
			}
		}
		return uniqueSorters.isEmpty() ? BarSorter.defaultSorter.clone() : uniqueSorters.toArray(BarSorter[]::new);
	}

	private static boolean isKnownBarSorter(String sorterName) {
		if (sorterName == null) {
			return false;
		}
		for (BarSorter sorter : BarSorter.allSorter) {
			if (sorter.name().equals(sorterName)) {
				return true;
			}
		}
		return false;
	}

	private static String sanitizePlayerName(String value) {
		if (value == null || value.isBlank()) {
			return "NO NAME";
		}
		return value.substring(0, Math.min(value.length(), MAX_PLAYER_NAME_LENGTH));
	}

	private static SkinConfig getDefaultSkinConfig(int skinTypeId) {
		SkinConfig defaultConfig = SkinConfig.getDefault(skinTypeId);
		return defaultConfig.validate() ? defaultConfig : null;
	}

	private static String[] sanitizeTargetList(String[] values) {
		if (values == null) {
			return new String[0];
		}
		return Arrays.stream(values)
				.limit(MAX_TARGET_LIST_ENTRIES)
				.filter(value -> value != null && !value.isBlank() && value.length() <= 128)
				.toArray(String[]::new);
	}

	private static ModeFilter[] sanitizeModeFilters(ModeFilter[] filters) {
		if (filters == null || filters.length == 0) {
			return ModeFilter.defaultFilters();
		}
		EnumSet<ModeFilter> uniqueFilters = EnumSet.noneOf(ModeFilter.class);
		for (ModeFilter filter : filters) {
			if (filter != null) {
				uniqueFilters.add(filter);
			}
		}
		return uniqueFilters.isEmpty() ? ModeFilter.defaultFilters() : uniqueFilters.toArray(ModeFilter[]::new);
	}

	private static double clampFinite(double value, double min, double max, double defaultValue) {
		return Double.isFinite(value) ? MathUtils.clamp(value, min, max) : defaultValue;
	}

	public static boolean isValidPlayerId(String playerId) {
		if (playerId == null || playerId.isBlank() || playerId.length() > MAX_PLAYER_NAME_LENGTH
				|| playerId.equals(".") || playerId.equals("..")) {
			return false;
		}
		return playerId.codePoints().noneMatch(codePoint -> codePoint == '/' || codePoint == '\\'
				|| Character.isISOControl(codePoint));
	}

	private static Path getPlayerDirectory(String playerpath, String playerid) {
		if (!Config.isUsablePath(playerpath) || !isValidPlayerId(playerid)) {
			return null;
		}
		try {
			Path root = Paths.get(playerpath).toAbsolutePath().normalize();
			Path directory = root.resolve(playerid).normalize();
			return directory.getParent().equals(root) ? directory : null;
		} catch (InvalidPathException e) {
			return null;
		}
	}

	public static void init(Config config) {
		// TODO プレイヤーアカウント検証
		try {
			if (!Config.isUsablePath(config.getPlayerpath())) {
				Logger.getGlobal().warning("Invalid player directory in system config");
				return;
			}
			Files.createDirectories(Paths.get(config.getPlayerpath()));
			if(readAllPlayerID(config.getPlayerpath()).length == 0 || readPlayerConfig(config.getPlayerpath(), config.getPlayername()) == null) {
				PlayerConfig pc = new PlayerConfig();
				create(config.getPlayerpath(), "player1");
				// スコアデータコピー
				if(Files.exists(Paths.get("playerscore.db"))) {
					Files.copy(Paths.get("playerscore.db"), Paths.get(config.getPlayerpath() + "/player1/score.db"));
				}
				// リプレイデータコピー
				Files.createDirectory(Paths.get(config.getPlayerpath() + "/player1/replay"));
				if(Files.exists(Paths.get("replay"))) {
					try (DirectoryStream<Path> paths = Files.newDirectoryStream(Paths.get("replay"))) {
						for (Path p : paths) {
							Files.copy(p, Paths.get(config.getPlayerpath() + "/player1/replay").resolve(p.getFileName()));
						}
					} catch(Throwable e) {
						e.printStackTrace();
					}
				}

				config.setPlayername("player1");
			}
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	public static void create(String playerpath, String playerid) {
		try {
			Path p = getPlayerDirectory(playerpath, playerid);
			if (p == null) {
				Logger.getGlobal().warning("Refusing to create player with an invalid id");
				return;
			}
			if(Files.exists(p)) {
				return;
			}
			Files.createDirectories(p);
			PlayerConfig player = new PlayerConfig();
			player.setId(playerid);
			write(playerpath, player);
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	public static String[] readAllPlayerID(String playerpath) {
		List<String> l = new ArrayList<>();
		try (DirectoryStream<Path> paths = Files.newDirectoryStream(Paths.get(playerpath))) {
			for (Path p : paths) {
				if(Files.isDirectory(p) && isValidPlayerId(p.getFileName().toString())) {
					l.add(p.getFileName().toString());
				}
			}
		} catch(Throwable e) {
			e.printStackTrace();
		}
		return l.toArray(new String[l.size()]);
	}

	private static PlayerConfig decodePlayerConfig(JsonValue root) {
		Json json = new Json();
		json.setIgnoreUnknownFields(true);
		PlayerConfig loaded = json.readValue(PlayerConfig.class, root);
		if (loaded != null && root != null) {
			JsonValue layers = root.get("hierarchicalSettings");
			if (layers == null || !layers.has("schemaVersion")) {
				// Stock profiles predate the settings hierarchy and use relative cover values.
				loaded.getHierarchicalSettings().setSchemaVersion(1);
			}
		}
		return loaded;
	}

	public static PlayerConfig readPlayerConfig(String playerpath, String playerid) {
        return readPlayerConfig(playerpath, playerid, ControllerBackend.JINPUT);
    }

    public static PlayerConfig readPlayerConfig(String playerpath, String playerid, ControllerBackend backend) {
		Path directory = getPlayerDirectory(playerpath, playerid);
		if (directory == null) {
			Logger.getGlobal().warning("Refusing to load player config with an invalid path or id");
			return null;
		}
		PlayerConfig player = new PlayerConfig();
		final Path path = directory.resolve(configpath);
		final Path path_old = directory.resolve(configpath_old);
		if (Files.exists(path)) {
			try {
				if (!Files.isRegularFile(path) || Files.size(path) > MAX_PLAYER_CONFIG_FILE_SIZE) {
					throw new SerializationException("file is not regular or exceeds " + MAX_PLAYER_CONFIG_FILE_SIZE + " bytes");
				}
				try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				PlayerConfig loaded = decodePlayerConfig(new JsonReader().parse(reader));
				if (loaded == null) {
					throw new SerializationException("root value is null");
				}
				player = loaded;
				}
			} catch (IOException | RuntimeException e) {
				Logger.getGlobal().warning("PlayerConfigの読み込み失敗 - Path : " + path.toString() + " , Log : " + e.getMessage());
				SafeFiles.keepCopy(path, "config_backup");
			}
		} else if(Files.exists(path_old)) {
			// 旧コンフィグ読み込み。そのうち削除
			try {
				if (!Files.isRegularFile(path_old) || Files.size(path_old) > MAX_PLAYER_CONFIG_FILE_SIZE) {
					throw new SerializationException("file is not regular or exceeds " + MAX_PLAYER_CONFIG_FILE_SIZE + " bytes");
				}
				try (Reader reader = Files.newBufferedReader(path_old, StandardCharsets.UTF_8)) {
				PlayerConfig loaded = decodePlayerConfig(new JsonReader().parse(reader));
				if (loaded == null) {
					throw new SerializationException("root value is null");
				}
				player = loaded;
				}
			} catch(Throwable e) {
				e.printStackTrace();
			}
		}
		player.setId(playerid);
		player.selectControllerBackend(backend);
		player.validate();
		player.resolveScoringSwitches();
		return player;
	}

	/** Result of a strict, side-effect-free profile load used by player switching. */
	public record StrictLoadResult(PlayerConfig player, String error) {
		public boolean isOk() {
			return player != null && error == null;
		}
	}

	/**
	 * Strictly loads an existing player profile without falling back to defaults or creating backup files.
	 * Supports both {@code config_player.json} and legacy {@code config.json}. Leaves regular startup
	 * {@link #readPlayerConfig(String, String, ControllerBackend)} fallback behaviour completely unchanged.
	 */
	public static StrictLoadResult readPlayerConfigStrict(String playerpath, String playerid, ControllerBackend backend) {
		Path directory = getPlayerDirectory(playerpath, playerid);
		if (directory == null || !Files.isDirectory(directory)) {
			return new StrictLoadResult(null, "invalid or missing player directory for " + playerid);
		}
		final Path path = directory.resolve(configpath);
		final Path pathOld = directory.resolve(configpath_old);
		final Path source;
		if (Files.exists(path)) {
			source = path;
		} else if (Files.exists(pathOld)) {
			source = pathOld;
		} else {
			return new StrictLoadResult(null, "missing player config file in " + directory);
		}
		try {
			if (!Files.isRegularFile(source) || Files.size(source) > MAX_PLAYER_CONFIG_FILE_SIZE) {
				return new StrictLoadResult(null, "player config is not a regular file or exceeds limit: " + source.getFileName());
			}
			final String raw = Files.readString(source, StandardCharsets.UTF_8);
			final JsonValue root = new JsonReader().parse(raw);
			if (root == null || !root.isObject()) {
				return new StrictLoadResult(null, "player config root must be a JSON object: " + source.getFileName());
			}
			final PlayerConfig loaded = decodePlayerConfig(root);
			if (loaded == null) {
				return new StrictLoadResult(null, "deserialized null player config: " + source.getFileName());
			}
			loaded.setId(playerid);
			loaded.selectControllerBackend(backend);
			loaded.validate();
			loaded.resolveScoringSwitches();
			return new StrictLoadResult(loaded, null);
		} catch (IOException | RuntimeException e) {
			return new StrictLoadResult(null, "failed to parse " + source.getFileName() + ": " + e.getMessage());
		}
	}

	public static void write(String playerpath, PlayerConfig player) {
		writeWithResult(playerpath, player);
	}

	public static boolean writeWithResult(String playerpath, PlayerConfig player) {
		if (player == null || bms.player.beatoraja.preview.PreviewGuard.blocks("player config write")) {
			return false;
		}
		Path directory = getPlayerDirectory(playerpath, player.getId());
		if (directory == null) {
			Logger.getGlobal().warning("Refusing to write player config with an invalid path or id");
			return false;
		}
		player.validate();
		player.resolveScoringSwitches();
		try {
			Json json = new Json();
			json.setOutputType(JsonWriter.OutputType.json);
			json.setUsePrototypes(false);
			SafeFiles.write(directory.resolve(configpath), json.prettyPrint(player).getBytes(StandardCharsets.UTF_8));
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().severe("プレイヤー設定の保存失敗 : " + e);
			e.printStackTrace();
			return false;
		}
		return true;
	}

	public int getMineMode() {
		return mineMode;
	}

	public void setMineMode(int mineMode) {
		this.mineMode = mineMode;
	}

    public int getScrollMode() {
        return scrollMode;
    }

    public void setScrollMode(int scrollMode) {
        this.scrollMode = scrollMode;
    }
    
	public int getScrollSection() {
		return scrollSection;
	}

	public void setScrollSection(int scrollSection) {
		this.scrollSection = scrollSection;
	}

	public double getScrollRate() {
		return scrollRate;
	}

	public void setScrollRate(double scrollRate) {
		this.scrollRate = scrollRate;
	}

    public int getLongnoteMode() {
        return longnoteMode;
    }

    public void setLongnoteMode(int longnoteMode) {
        this.longnoteMode = longnoteMode;
    }

    public double getLongnoteRate() {
        return longnoteRate;
    }

    public void setLongnoteRate(double longnoteRate) {
        this.longnoteRate = longnoteRate;
    }

    private boolean eventMode = false;

	public boolean isEventMode() {
		return eventMode;
	}

	public void setEventMode(boolean eventMode) {
		this.eventMode = eventMode;
	}

	public String getChartReplicationMode() {
		return chartReplicationMode;
	}

	public void setChartReplicationMode(String chartReplicationMode) {
		this.chartReplicationMode = chartReplicationMode;
	}
}
