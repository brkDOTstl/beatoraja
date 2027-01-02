package bms.player.beatoraja.result;

import static bms.player.beatoraja.ClearType.*;
import static bms.player.beatoraja.skin.SkinProperty.*;
import static bms.player.beatoraja.SystemSoundManager.SoundType.*;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.logging.Logger;

import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.graphics.Color;

import bms.model.*;
import bms.player.beatoraja.*;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.ir.*;
import bms.player.beatoraja.mod.ModPlayIsolationPolicy;
import bms.player.beatoraja.mod.ModSingleSongIrGate;
import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.GrooveGauge;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.skin.property.EventFactory.EventType;
import bms.player.beatoraja.song.SongData;

/**
 * リザルト
 *
 * @author exch
 */
public class MusicResult extends AbstractResult {

	private ResultKeyProperty property;
	private LevelReviewTarget levelReviewTarget;
	private IRChartData resultChart;
	private List<SecondaryScoreDisplay> alternateScores = List.of();
	private int scoreDisplayIndex;
	private MessageRenderer.Message scoreRuleNotice;
	private final Map<PlayerResource.TimingData, TimingDistribution> scoringDistributions = new IdentityHashMap<>();
	private final TimingDistribution emptyTimingDistribution = emptyTimingDistribution();
	private TimingDistribution emptyTimingDistribution() {
		var distribution = new TimingDistribution(distRange);
		distribution.init();
		return distribution;
	}

	@Override public TimingDistribution getTimingDistribution() {
		var timing = resource.getScoringTiming(currentTimingRuleId());
		if (timing == null) return isShowingSecondaryScore() || !resource.getPrimaryScoringSelection().isStandard()
				? emptyTimingDistribution : super.getTimingDistribution();
		return scoringDistributions.computeIfAbsent(timing, data -> {
			var distribution = new TimingDistribution(distRange);
			distribution.init();
			for (int value : data.timings()) distribution.add(value);
			distribution.statisticValueCalcuate();
			return distribution;
		});
	}
	private String currentTimingRuleId() {
		var display = secondaryDisplay();
		return display != null ? display.result.ruleId() : resource.getPrimaryScoringSelection().effective().id();
	}
	public boolean isDisplayScoreUpdateAllowed() {
		var rule = SecondaryScoringRule.byId(currentTimingRuleId());
		return rule != null ? resource.getScoringEligibility(rule).updateScore() : resource.isUpdateScore();
	}
	public int[] getDisplayTimingJudgeArea() {
		var timing = resource.getScoringTiming(currentTimingRuleId());
		return timing != null ? timing.judgeArea() : bms.player.beatoraja.skin.SkinTimingVisualizer.getJudgeArea(resource);
	}

	private static final class SecondaryScoreDisplay {
		final PlayerResource.AlternateResultScore result;
		final ScoreData previousBest;
		final ScoreDataProperty properties = new ScoreDataProperty();
		int gaugeType;

		SecondaryScoreDisplay(PlayerResource.AlternateResultScore result) {
			this.result = result;
			gaugeType = result.gaugeHistory() != null && result.gaugeHistory().gauge() != null
					? result.gaugeHistory().gauge().getType() : result.score().getGauge();
			previousBest = result.previousBest() != null ? result.previousBest() : new ScoreData();
			properties.setTargetScore(previousBest.getRuleScore(), null, 0, null, result.score().getNotes(), result.score().getRuleMaxScore());
			properties.update(result.score());
		}
	}

	public record LevelReviewTarget(SongData song, int lnmode) {}
	
	/** 前の結果の送信が終わる前に次の結果が加わることがある。 / The next result may be added while the previous one is still being sent. */
	private final List<IRSendStatus> irSendStatus = new CopyOnWriteArrayList<>();
	private RankingData localOfflineRanking;
	private boolean localRankingLoadGate;
	private ModPlayIsolationPolicy resultIsolationPolicy = ModPlayIsolationPolicy.NONE;
	private boolean lastScoreSaved;

	public MusicResult(MainController main) {
		super(main, MainStateType.RESULT);
	}

	/** タイマーと PlayerResource を指定して作る(スキンプレビューのデモ画面用) */
	protected MusicResult(MainController main, TimerManager timer, PlayerResource resource) {
		super(main, MainStateType.RESULT, timer, resource);
	}

	@Override
	public SkinType getActiveSkinType() {
		return SkinType.RESULT;
	}

	@Override
	protected boolean acceptsMenuSkin(Skin candidate) {
		return candidate instanceof MusicResultSkin;
	}

	@Override
	protected boolean applyInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft,
			BiFunction<SkinType, SkinConfig, Skin> loader) {
		if (loader == null || !hasLocalOfflineRanking()) {
			return super.applyInGameMenuSkinChange(target, draft, loader);
		}
		return super.applyInGameMenuSkinChange(target, draft, (type, candidateConfig) -> {
			localRankingLoadGate = true;
			try {
				return loader.apply(type, candidateConfig);
			} finally {
				localRankingLoadGate = false;
			}
		});
	}

	@Override
	protected boolean previewInGameMenuSkinChange(SkinHeader target, SkinConfig.Property draft,
			BiFunction<SkinType, SkinConfig, Skin> loader) {
		if (loader == null || !hasLocalOfflineRanking()) {
			return super.previewInGameMenuSkinChange(target, draft, loader);
		}
		return super.previewInGameMenuSkinChange(target, draft, (type, candidateConfig) -> {
			localRankingLoadGate = true;
			try {
				return loader.apply(type, candidateConfig);
			} finally {
				localRankingLoadGate = false;
			}
		});
	}

	public boolean hasLocalOfflineRanking() {
		return localOfflineRanking != null
				&& localOfflineRanking.isLocalOnly()
				&& localOfflineRanking.getTotalPlayer() > 1;
	}

	public boolean isLocalRankingLoadGateActive() {
		return localRankingLoadGate && hasLocalOfflineRanking();
	}

	public ModPlayIsolationPolicy getModPlayIsolationPolicy() {
		return resultIsolationPolicy != null ? resultIsolationPolicy : ModPlayIsolationPolicy.NONE;
	}

	public void create() {
		resultIsolationPolicy = main != null ? main.getLastPlayIsolationPolicy() : ModPlayIsolationPolicy.NONE;
		prepareScoreDisplay();
		final var effectiveRule = resource.getPrimaryScoringSelection().effective();
		for(int i = 0;i < REPLAY_SIZE;i++) {
			saveReplay[i] = main.getPlayDataAccessor().existsReplayData(resource.getBMSModel(),
					resource.getPlayerConfig().getLnmode(), i, effectiveRule) ? ReplayStatus.EXIST : ReplayStatus.NOT_EXIST ;
		}

		property = ResultKeyProperty.get(resource.getBMSModel().getMode());
		if (property == null) {
			property = ResultKeyProperty.BEAT_7K;
		}

		saveReplayLog();
		updateScoreDatabase();
		notifyModResultSnapshotOnce();
		// リプレイの自動保存。BATTLE は自己ベストと比べる条件が意味を持たず、通常のリプレイを上書きしうるので自動保存しない
		// 自己ベストを読めなかったときも、良いリプレイを上書きしうるので自動保存しない
		if (!getModPlayIsolationPolicy().isolatesReplayPersistence()
				&& resource.getScoreData() != null && resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY && !isBattleResult()
				&& previousBestKnown && resource.getPlayProvenance().autoReplayEligible()) {
			for (int i = 0; i < REPLAY_SIZE; i++) {
				if (ReplayAutoSaveConstraint.get(resource.getPlayerConfig().getAutoSaveReplay()[i]).isQualified(oldscore,
						resource.getScoreData())) {
					saveReplayData(i);
				}
			}
		}
		// コースモードの場合はリプレイデータをストックする
		if (resource.getCourseBMSModels() != null) {
			if (resource.getPlayMode().mode != BMSPlayerMode.Mode.REPLAY) {
				// 再生中のコースリプレイに足すと、以降の曲が別の曲のリプレイを引く。 / Appending while replaying would shift later songs.
				resource.addCourseReplay(resource.getReplayData());
			}
			resource.addCourseGauge(resource.getGauge());
		}
		
		gaugeType = resource.getGrooveGauge().getType();

		resultChart = createResultChart(resource.getSongdata(), resource.getBMSModel());
		prepareLevelReview();
		prepareLocalOfflineRanking();
		localRankingLoadGate = hasLocalOfflineRanking();
		try {
			loadSkin(SkinType.RESULT);
		} finally {
			localRankingLoadGate = false;
		}
		updateScoreRuleNotice();
	}

	private void prepareLocalOfflineRanking() {
		localOfflineRanking = null;
		if (main == null || resource == null) {
			return;
		}
		final IRStatus[] ir = main.getIRStatus();
		if (ir != null && ir.length > 0) {
			return;
		}
		if (resource.getCourseBMSModels() != null || isBattleResult()) {
			return;
		}
		final SongData song = resource.getSongdata();
		if (song == null || song.getSha256() == null || song.getSha256().isEmpty()) {
			return;
		}
		final RivalDataAccessor rivals = main.getRivalDataAccessor();
		if (rivals == null) {
			return;
		}
		final PlayerConfig playerConfig = resource.getPlayerConfig();
		final int lnmode = playerConfig != null ? playerConfig.getLnmode() : 0;
		final BMSPlayerMode.Mode playMode = resource.getPlayMode() != null ? resource.getPlayMode().mode : null;

		final var primarySelection = resource.getPrimaryScoringSelection();
		final ScoreData currentScore = getNewScore();
		final boolean currentRunOfficial = playMode == BMSPlayerMode.Mode.PLAY
				&& resource.getPlayProvenance() != null
				&& resource.getPlayProvenance().localScoreEligible()
				&& resource.isUpdateScore()
				&& (primarySelection == null
						|| resource.getScoringEligibility(primarySelection.effective()).updateScore())
				&& (primarySelection == null || !primarySelection.isStandard()
						|| (currentScore != null && currentScore.getRule() != BMSPlayerRule.LunaticRave2));

		final ScoreData playerScore;
		final ScoreData previousBest;
		if (currentRunOfficial) {
			final ScoreData prior = previousBestKnown && hasRealScoreRecord(oldscore) ? oldscore : null;
			if (currentScore == null && prior == null) {
				return;
			}
			if (currentScore == null) {
				playerScore = prior;
			} else if (prior == null) {
				playerScore = currentScore;
			} else {
				playerScore = currentScore.getExscore() >= prior.getExscore() ? currentScore : prior;
			}
			previousBest = prior;
		} else {
			playerScore = readLocalBestScore(song, lnmode);
			if (playerScore == null) {
				return;
			}
			previousBest = null;
		}

		final String playerName = playerConfig != null && playerConfig.getName() != null
				? playerConfig.getName().trim() : "";
		final List<RankingData.LocalRankingEntry> entries = new ArrayList<>();
		entries.add(new RankingData.LocalRankingEntry("__LOCAL_YOU__", "YOU", RankingData.PLAYER_YOU, playerScore));

		int rivalCount = 0;
		final int registeredCount = rivals.getRivalCount();
		for (int i = 0; i < registeredCount; i++) {
			final ScoreData rivalScore = rivals.readRivalScoreData(i, song, lnmode);
			if (rivalScore == null) {
				continue;
			}
			final PlayerInformation info = rivals.getRivalInformation(i);
			final String rivalId = info != null && info.getId() != null && !info.getId().isBlank()
					? info.getId() : ("local-rival-" + (i + 1));
			String displayName = info != null && info.getName() != null ? info.getName().trim() : "";
			if (displayName.isEmpty()) {
				displayName = "Rival #" + (i + 1);
			} else if (displayName.equalsIgnoreCase("YOU")
					|| (!playerName.isEmpty() && displayName.equalsIgnoreCase(playerName))) {
				displayName = displayName + " (Rival)";
			}
			entries.add(new RankingData.LocalRankingEntry(rivalId, displayName, RankingData.PLAYER_RIVAL, rivalScore));
			rivalCount++;
		}

		if (playerConfig != null && playerConfig.isSyncScoring()) {
			final ScoreData oppositeScore = rivals.readLocalOppositeRuleRivalScore(song, lnmode);
			if (oppositeScore != null) {
				String label = rivals.getLocalOppositeRuleRivalLabel(song, lnmode);
				if (label == null || label.isBlank()) {
					label = "LOCAL";
				}
				entries.add(new RankingData.LocalRankingEntry(
						RivalDataAccessor.LOCAL_OPPOSITE_RULE_RIVAL_ID,
						label,
						RankingData.PLAYER_RIVAL,
						oppositeScore));
				rivalCount++;
			}
		}

		if (rivalCount < 1) {
			return;
		}

		final RankingData local = new RankingData();
		local.updateLocalScores(entries, previousBest);
		if (local.getTotalPlayer() > 1) {
			localOfflineRanking = local;
			ranking = local;
			rankingOffset = local.getRank() > 10 ? local.getRank() - 5 : 0;
		}
	}

	private ScoreData readLocalBestScore(SongData song, int lnmode) {
		if (previousBestKnown) {
			if (hasRealScoreRecord(oldscore)) {
				return oldscore;
			}
			if (resource.getScoreData() != null) {
				return null;
			}
		}
		final PlayDataAccessor data = main != null ? main.getPlayDataAccessor() : null;
		if (data == null || song == null) {
			return null;
		}
		try {
			final ScoreData best;
			if (!resource.getPrimaryScoringSelection().isStandard()) {
				final int mode = song.hasUndefinedLongNote() ? lnmode : 0;
				best = data.findRuleBestReadOnly(
						resource.getPrimaryScoringSelection().effective(), song.getSha256(), mode);
			} else if (resource.getBMSModel() != null) {
				best = data.findScoreData(resource.getBMSModel(), lnmode);
			} else {
				best = null;
			}
			return hasRealScoreRecord(best) ? best : null;
		} catch (java.sql.SQLException e) {
			Logger.getGlobal().warning("Local best score read failed for offline ranking: " + e.getMessage());
			return null;
		}
	}

	private static boolean hasRealScoreRecord(ScoreData score) {
		return score != null
				&& (score.getClear() > NoPlay.id || score.getExscore() > 0
						|| score.getPlaycount() > 0 || score.getDate() > 0);
	}

	void prepareScoreDisplay() {
		scoringDistributions.clear();
		scoreDisplayIndex = 0;
		alternateScores = List.of();
		var model = resource.getBMSModel();
		if (model == null || resource.getScoreData() == null
				|| resource.getPlayMode() == null || resource.getPlayMode().mode != BMSPlayerMode.Mode.PLAY
				|| resource.getCourseBMSModels() != null) {
			return;
		}
		alternateScores = resource.getAlternateResultScores().stream()
				.filter(candidate -> Objects.equals(candidate.score().getSha256(), model.getSHA256()))
				.filter(candidate -> !candidate.ruleId().equals(resource.getPrimaryScoringSelection().effective().id()))
				.map(SecondaryScoreDisplay::new).toList();
	}

	public boolean canSwitchScoreDisplay() {
		return !alternateScores.isEmpty();
	}

	public void changeScoreDisplay(int direction) {
		if (!canSwitchScoreDisplay() || getSkin() == null || getSkin().isTextInputActive()
				|| timer.isTimerOn(TIMER_FADEOUT) || !timer.isTimerOn(TIMER_STARTINPUT)
				|| timer.getNowTime() <= getSkin().getInput()) return;
		scoreDisplayIndex = Math.floorMod(scoreDisplayIndex + (direction >= 0 ? 1 : -1), alternateScores.size() + 1);
		updateScoreRuleNotice();
	}

	public boolean isShowingSecondaryScore() {
		return scoreDisplayIndex != 0;
	}

	public boolean isShowingLr2Score() {
		var display = secondaryDisplay();
		return display != null ? SecondaryScoringRule.LR2.id().equals(display.result.ruleId())
				: resource.getPrimaryScoringSelection().effective() == SecondaryScoringRule.LR2;
	}

	public String getDisplayScoringRuleName() {
		var display = secondaryDisplay();
		return display != null ? display.result.ruleName() : resource.getPrimaryScoringSelection().effective().displayName();
	}

	public String getPrimaryScoringDetails() {
		var selection = resource.getPrimaryScoringSelection();
		return selection.requested().displayName() + " → " + selection.effective().displayName()
				+ (selection.reason().isEmpty() ? "" : " (" + selection.reason() + ")");
	}

	public String getDisplayScoringSummary() {
		String[] gauges = {"ASSIST EASY", "EASY", "NORMAL", "HARD", "EX-HARD", "HAZARD", "CLASS", "EX-CLASS", "EX-HARD CLASS"};
		int gauge = getGaugeType();
		String gaugeName = gauge >= 0 && gauge < gauges.length ? gauges[gauge] : "GAUGE";
		String notice = (isShowingSecondaryScore() ? "Secondary: " : "Primary: ") + getDisplayScoringRuleName() + " / " + gaugeName;
		var score = getDisplayScore();
		if (score != null && score.getNativeScore() >= 0) notice += " / SCORE " + score.getNativeScore() + " / " + score.getNativeMaxScore();
		return notice;
	}

	private void updateScoreRuleNotice() {
		var renderer = main.getMessageRenderer();
		if (renderer == null) return;
		clearScoreRuleNotice();
		scoreRuleNotice = renderer.addMessage(getDisplayScoringSummary(), Color.CYAN, 1);
	}

	private SecondaryScoreDisplay secondaryDisplay() {
		return isShowingSecondaryScore() ? alternateScores.get(scoreDisplayIndex - 1) : null;
	}

	public PlayerResource.GaugeHistory getDisplayGaugeHistory() {
		var display = secondaryDisplay();
		return display != null ? display.result.gaugeHistory() : null;
	}
	@Override public bms.player.beatoraja.play.AbstractGrooveGauge getDisplayGauge() {
		var history = getDisplayGaugeHistory();
		return history != null ? history.gauge() : super.getDisplayGauge();
	}
	@Override public FloatArray[] getDisplayGaugeSamples() {
		var history = getDisplayGaugeHistory();
		return history != null ? history.values() : super.getDisplayGaugeSamples();
	}

	@Override
	public int getGaugeType() {
		var display = secondaryDisplay();
		return display != null && display.result.gaugeHistory() != null ? display.gaugeType : super.getGaugeType();
	}

	@Override
	public float getDisplayGaugeValue() {
		var history = getDisplayGaugeHistory();
		if (history == null) return super.getDisplayGaugeValue();
		return getGaugeHistoryValue(history.values(), getGaugeType());
	}

	private void changeGaugeGraph() {
		var rule = SecondaryScoringRule.byId(currentTimingRuleId());
		int type = getGaugeType();
		int next = type;
		int length = getDisplayGaugeSamples().length;
		for (int i = 0; i < 6; i++) {
			next = next >= GrooveGauge.ASSISTEASY && next <= GrooveGauge.HAZARD
					? (next + 1) % 6 : (next - 5) % 3 + 6;
			if (next < length && (rule == null || rule.supportsGaugeGraph(next))) break;
		}
		if (next >= length || rule != null && !rule.supportsGaugeGraph(next)) return;
		var display = secondaryDisplay();
		if (display != null) {
			var history = display.result.gaugeHistory();
			if (history != null) display.gaugeType = next < history.values().length ? next : 0;
		} else {
			gaugeType = next < getDisplayGaugeSamples().length ? next : 0;
		}
		updateScoreRuleNotice();
	}

	public ScoreDataProperty getPrimaryScoreDataProperty() {
		return super.getScoreDataProperty();
	}

	@Override
	public ScoreDataProperty getScoreDataProperty() {
		var display = secondaryDisplay();
		return display != null ? display.properties : getPrimaryScoreDataProperty();
	}

	@Override
	public ScoreData getDisplayScore() {
		var display = secondaryDisplay();
		return display != null ? display.result.score() : getNewScore();
	}

	@Override public long getAverageDuration() {
		var score = getDisplayScore();
		return score != null ? score.getAvgjudge() : Long.MAX_VALUE;
	}

	@Override
	public ScoreData getDisplayOldScore() {
		var display = secondaryDisplay();
		return display != null ? display.previousBest : getOldScore();
	}

	void prepareLevelReview() {
		levelReviewTarget = null;
		if (resource.getPlayMode() == null || resource.getPlayMode().mode != BMSPlayerMode.Mode.PLAY
				|| resource.getCourseBMSModels() != null || resource.getScoreData() == null
				|| resource.getScoreData().getRule() == BMSPlayerRule.LunaticRave2) {
			return;
		}
		var song = resource.getSongdata();
		var model = resource.getBMSModel();
		var database = main.getSongDatabase();
		if (song == null || model == null || database == null || song.getSha256().isEmpty()
				|| !song.getSha256().equals(model.getSHA256())) {
			return;
		}
		IRChartData chart = resultChart != null && song.getSha256().equals(resultChart.sha256)
				? resultChart : createResultChart(song, model);
		int lnmode = chart.hasUndefinedLN ? chart.lntype : 0;
		if (lnmode < 0 || lnmode > 2) return;
		song.setSongReview(database.getSongReview(song.getSha256()));
		levelReviewTarget = new LevelReviewTarget(song, lnmode);
	}

	static IRChartData createResultChart(SongData song, BMSModel model) {
		if (song == null) return null;
		// A random branch can replace the model in SongData for this play.
		BMSModel played = song.getBMSModel() != null ? song.getBMSModel() : model;
		return new IRChartData(song, played != null ? played.getLntype() : 0);
	}

	public LevelReviewTarget getEditableLevelReview() {
		return state != STATE_IR_PROCESSING && !timer.isTimerOn(TIMER_FADEOUT) ? levelReviewTarget : null;
	}

	/** IR always uses the independently judged beatoraja result and its own previous best. */
	record IRScoreSelection(ScoreData score, ScoreData previousBest, boolean completed) {
		boolean shouldSend(int policy) {
			return switch (policy) {
				case IRConfig.IR_SEND_COMPLETE_SONG -> completed;
				case IRConfig.IR_SEND_UPDATE_SCORE -> score.getExscore() > previousBest.getExscore()
						|| score.getClear() > previousBest.getClear() || score.getCombo() > previousBest.getCombo()
						|| score.getMinbp() < previousBest.getMinbp();
				default -> true;
			};
		}
	}

	record RuleIRScoreSelection(SecondaryScoringRule rule, IRScoreSelection selection) {}

	private static boolean safeSupportsMultiRule(IRConnection connection) {
		if (connection == null) {
			return false;
		}
		try {
			return connection.supportsMultiRulePlayData();
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static boolean isCompletedSelection(boolean baseCompleted, FloatArray[] gauges, int gauge) {
		FloatArray history = gauges != null && gauge >= 0 && gauge < gauges.length ? gauges[gauge] : null;
		return baseCompleted && history != null && history.size > 0 && history.peek() > 0;
	}

	private static boolean matchesRule(SecondaryScoringRule rule, ScoreData score) {
		if (rule == null || score == null) {
			return false;
		}
		return switch (rule) {
			case LR2 -> score.getRule() == BMSPlayerRule.LunaticRave2;
			case BEATORAJA -> score.getRule() != BMSPlayerRule.LunaticRave2;
		};
	}

	boolean shouldSendIRScore(IRScoreSelection score, int policy) {
		return shouldSendIRScoreForRule(SecondaryScoringRule.BEATORAJA, score, policy);
	}

	boolean shouldSendIRScoreForRule(SecondaryScoringRule rule, IRScoreSelection score, int policy) {
		return rule != null && score != null
				&& resource.getScoringEligibility(rule).updateScore()
				&& resource.getPlayProvenance().irUploadEligible()
				&& (resource.getCourseBMSModels() == null || resource.isCourseIrUploadEligible())
				&& score.shouldSend(policy);
	}

	IRScoreSelection selectIRScore() {
		ScoreData score = getNewScore();
		ScoreData previous = oldscore;
		FloatArray[] gauges = resource.getGauge();
		int gauge = resource.getGrooveGauge() != null
				? resource.getGrooveGauge().getType()
				: (score != null ? score.getGauge() : -1);
		boolean completed = true;
		if (!resource.getPrimaryScoringSelection().isStandard()) {
			var standard = resource.getAlternateResultScores().stream()
					.filter(candidate -> SecondaryScoringRule.BEATORAJA.id().equals(candidate.ruleId()))
					.filter(candidate -> candidate.score() != null && Objects.equals(candidate.score().getSha256(), resource.getBMSModel().getSHA256()))
					.findFirst().orElse(null);
			if (standard == null) return null;
			score = standard.score();
			previous = standard.previousBest();
			gauges = standard.gaugeHistory() != null ? standard.gaugeHistory().values() : null;
			gauge = standard.gaugeHistory() != null && standard.gaugeHistory().gauge() != null
					? standard.gaugeHistory().gauge().getType() : score.getGauge();
			completed = standard.completed();
		}
		if (score == null || isBattleResult()) return null;
		return new IRScoreSelection(score, previous != null ? previous : new ScoreData(),
				isCompletedSelection(completed, gauges, gauge));
	}

	/**
	 * Collects up to one real, chart-verified score per scoring rule for opt-in multi-rule IR connections.
	 * Never fabricates or infers one rule's score from another.
	 */
	List<RuleIRScoreSelection> selectMultiRuleIRScores() {
		if (resource == null || isBattleResult()) {
			return List.of();
		}
		final BMSModel model = resource.getBMSModel();
		final String modelSha = model != null ? model.getSHA256() : null;
		if (modelSha == null || modelSha.isEmpty()) {
			return List.of();
		}

		final Map<SecondaryScoringRule, IRScoreSelection> selected = new LinkedHashMap<>();

		final ScoreData primaryScore = getNewScore();
		final SecondaryScoringRule primaryRule = resource.getPrimaryScoringSelection().effective();
		if (primaryScore != null
				&& primaryRule != null
				&& Objects.equals(primaryScore.getSha256(), modelSha)
				&& matchesRule(primaryRule, primaryScore)) {
			final ScoreData previous = oldscore != null ? oldscore : new ScoreData();
			final FloatArray[] gauges = resource.getGauge();
			final int gauge = resource.getGrooveGauge() != null
					? resource.getGrooveGauge().getType() : primaryScore.getGauge();
			selected.put(primaryRule, new IRScoreSelection(
					primaryScore, previous, isCompletedSelection(true, gauges, gauge)));
		}

		for (var candidate : resource.getAlternateResultScores()) {
			if (candidate == null || candidate.score() == null) {
				continue;
			}
			final SecondaryScoringRule rule = SecondaryScoringRule.byId(candidate.ruleId());
			if (rule == null || selected.containsKey(rule)) {
				continue;
			}
			final ScoreData score = candidate.score();
			if (!Objects.equals(score.getSha256(), modelSha) || !matchesRule(rule, score)) {
				continue;
			}
			final ScoreData previous = candidate.previousBest() != null ? candidate.previousBest() : new ScoreData();
			final FloatArray[] gauges = candidate.gaugeHistory() != null ? candidate.gaugeHistory().values() : null;
			final int gauge = candidate.gaugeHistory() != null && candidate.gaugeHistory().gauge() != null
					? candidate.gaugeHistory().gauge().getType() : score.getGauge();
			selected.put(rule, new IRScoreSelection(
					score, previous, isCompletedSelection(candidate.completed(), gauges, gauge)));
		}

		if (selected.isEmpty()) {
			return List.of();
		}
		final List<RuleIRScoreSelection> results = new ArrayList<>(selected.size());
		for (var entry : selected.entrySet()) {
			results.add(new RuleIRScoreSelection(entry.getKey(), entry.getValue()));
		}
		return List.copyOf(results);
	}
	
	public void prepare() {
		state = STATE_OFFLINE;
		final ScoreData newscore = getNewScore();
		final IRScoreSelection irScore = selectIRScore();
		final List<RuleIRScoreSelection> multiRuleScores = selectMultiRuleIRScores();

		final IRStatus[] ir = main.getIRStatus();
		if ((ir == null || ir.length == 0) && hasLocalOfflineRanking()) {
			ranking = localOfflineRanking;
			rankingOffset = ranking.getRank() > 10 ? ranking.getRank() - 5 : 0;
			state = STATE_IR_FINISHED;
		} else {
			ranking = resource.getRankingData() != null
					&& resource.getCourseBMSModels() == null ? resource.getRankingData() : new RankingData();
			rankingOffset = 0;
		}
		// TODO スコアハッシュがあり、有効期限が切れていないものを送信する？
		final ModPlayIsolationPolicy activeIso = getModPlayIsolationPolicy();
		final boolean playModeEligible = resource.getPlayMode() != null
				&& resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY;
		final boolean canEnqueueIr = playModeEligible
				&& (irScore != null || !multiRuleScores.isEmpty())
				&& (!activeIso.active() || activeIso.allowsEligibleHumanIrUpload());
		if (ir != null && ir.length > 0 && (canEnqueueIr || !irSendStatus.isEmpty())) {
			state = STATE_IR_PROCESSING;
			
			if (canEnqueueIr) {
				if (activeIso.active() && main.getModRuntime() != null) {
					final ModSingleSongIrGate gate = main.getModRuntime().getSingleSongIrGate();
					final String modelSha = resource.getBMSModel() != null ? resource.getBMSModel().getSHA256() : "";
					final String modelMd5 = resource.getBMSModel() != null ? resource.getBMSModel().getMD5() : "";
					final MainController.ModPlayOutcomeSummary playSummary = main.getLastPlayOutcomeSummary();
					final boolean attemptSummaryMatches = playSummary != null
							&& !activeIso.attemptKey().isEmpty()
							&& activeIso.attemptKey().equals(playSummary.attemptKey());
					final boolean exitedEarly = !attemptSummaryMatches
							|| playSummary.outcome() != bms.player.beatoraja.mod.ModLifecycleListener.PlayOutcome.FINISHED
							|| !playSummary.completed();
					final boolean judgeSucceeded = attemptSummaryMatches && playSummary.judgeSucceeded();
					final boolean localHuman = activeIso.localHumanSeated();
					final String activeAttemptKey = main.getModRuntime().isModEnabled(activeIso.ownerModId())
							? main.getLastPlayIsolationPolicy().attemptKey()
							: "";
					final boolean courseIrEligible = resource.getCourseBMSModels() == null || resource.isCourseIrUploadEligible();
					for (int i = 0; i < ir.length; i++) {
						final IRStatus irc = ir[i];
						if (irc == null) {
							continue;
						}
						final String destId = (irc.config != null && irc.config.getIrname() != null && !irc.config.getIrname().isBlank())
								? irc.config.getIrname() : ("ir_" + i);
						final boolean enabled = irc.connection != null && irc.config != null;
						final ModSingleSongIrGate.DestinationSpec spec = new ModSingleSongIrGate.DestinationSpec(
								destId, enabled, irc.config != null ? irc.config.getIrsend() : -1);
						final List<RuleIRScoreSelection> targets = safeSupportsMultiRule(irc.connection)
								? multiRuleScores
								: (irScore != null
										? List.of(new RuleIRScoreSelection(SecondaryScoringRule.BEATORAJA, irScore))
										: List.of());
						for (RuleIRScoreSelection entry : targets) {
							final ModSingleSongIrGate.SubmissionRequest req = new ModSingleSongIrGate.SubmissionRequest(
									activeIso.ownerModId(),
									activeIso.attemptKey(),
									activeAttemptKey,
									localHuman,
									!localHuman,
									false,
									resource.getPlayMode().mode,
									exitedEarly,
									judgeSucceeded,
									courseIrEligible && resource.getScoringEligibility(entry.rule()).updateScore(),
									resource.getPlayProvenance(),
									activeIso.expectedChartKey(),
									modelSha,
									modelMd5,
									entry.rule().id(),
									entry.selection().score(),
									entry.selection().previousBest(),
									entry.selection().completed(),
									activeIso.allowsEligibleHumanIrUpload());
							final ModSingleSongIrGate.SubmissionOutcome reserved = gate.reserveForAsyncSend(req, spec);
							if (reserved.status() == ModSingleSongIrGate.UploadStatus.PENDING && irc.connection != null) {
								irSendStatus.add(new IRSendStatus(
										irc.connection,
										resultChart,
										entry.selection().score().copy(),
										() -> gate.markAsyncAcknowledged(req, destId),
										unknown -> gate.markAsyncFailed(req, destId, unknown)));
							}
						}
					}
				} else {
					for (IRStatus irc : ir) {
						if (irc == null || irc.connection == null || irc.config == null) {
							continue;
						}
						if (safeSupportsMultiRule(irc.connection)) {
							for (RuleIRScoreSelection entry : multiRuleScores) {
								if (shouldSendIRScoreForRule(entry.rule(), entry.selection(), irc.config.getIrsend())) {
									irSendStatus.add(new IRSendStatus(irc.connection, resultChart, entry.selection().score().copy()));
								}
							}
						} else if (shouldSendIRScore(irScore, irc.config.getIrsend())) {
							irSendStatus.add(new IRSendStatus(irc.connection, resultChart, irScore.score().copy()));
						}
					}
				}
			}
			
			Thread irprocess = new Thread(() -> {
				try {
					int irsend = 0;
					boolean succeed = true;
					List<IRSendStatus> removeIrSendStatus = new ArrayList<>();

					for (IRSendStatus irc : irSendStatus) {
						try {
							if (irsend == 0) {
								timer.switchTimer(TIMER_IR_CONNECT_BEGIN, true);
							}
							irsend++;
							succeed &= irc.send();
							if (irc.retry < 0 || irc.retry > main.getConfig().getIrSendCount()) {
								if (irc.retry != -255) {
									irc.notifyTerminalFailure(irc.retry == -1);
								}
								removeIrSendStatus.add(irc);
							}
						} catch (Exception | LinkageError e) {
							Logger.getGlobal().warning("IR送信時の例外:" + e.getMessage());
							e.printStackTrace();
							// remove from queue
							irc.notifyTerminalFailure(false);
							removeIrSendStatus.add(irc);
						}
					}
					irSendStatus.removeAll(removeIrSendStatus);

					if (irsend > 0) {
						timer.switchTimer(succeed ? TIMER_IR_CONNECT_SUCCESS : TIMER_IR_CONNECT_FAIL, true);
						final IRStatus primaryIr = main.getPrimaryIRStatus();
						if (primaryIr != null && primaryIr.connection != null) {
							try {
								IRResponse<bms.player.beatoraja.ir.IRScoreData[]> response = primaryIr.connection.getPlayData(null, resultChart);
								if (response != null && response.isSucceeded()) {
									final ScoreData rankingLocalScore = irScore != null
											? (irScore.score().getExscore() > irScore.previousBest().getExscore()
													? irScore.score() : irScore.previousBest())
											: null;
									ranking.updateScore(primaryIr.player, main.getRivalDataAccessor(), response.getData(), rankingLocalScore);
									rankingOffset = ranking.getRank() > 10 ? ranking.getRank() - 5 : 0;
									Logger.getGlobal().info("IRからのスコア取得成功 : " + response.getMessage());
								} else {
									Logger.getGlobal().warning("IRからのスコア取得失敗 : " + (response != null ? response.getMessage() : "null response"));
								}
							} catch (Exception | LinkageError e) {
								Logger.getGlobal().warning("IRからのスコア取得時例外:" + e.getMessage());
								e.printStackTrace();
							}
						}
					}
				} finally {
					// PROCESSING のまま残すと、リザルト画面を閉じられない。 / The screen cannot be closed while PROCESSING.
					state = STATE_IR_FINISHED;
				}
            });
			irprocess.start();
		}

		final ScoreData cscore = resource.getCourseScoreData();
		if (newscore != null) play(newscore.getClear() != Failed.id && (cscore == null || cscore.getClear() != Failed.id) ? RESULT_CLEAR : RESULT_FAIL
				,resource.getConfig().getAudioConfig().isLoopResultSound());
	}

	public void shutdown() {
		stop(RESULT_CLEAR);
		stop(RESULT_FAIL);
		stop(RESULT_CLOSE);
		scoreDisplayIndex = 0;
		alternateScores = List.of();
		resource.setAlternateResultScores(List.of());
		localOfflineRanking = null;
		localRankingLoadGate = false;
		clearScoreRuleNotice();
	}

	public void render() {
		long time = timer.getNowTime();
		timer.switchTimer(TIMER_RESULTGRAPH_BEGIN, true);
		timer.switchTimer(TIMER_RESULTGRAPH_END, true);

		if (((MusicResultSkin) getSkin()).getRankTime() == 0) {
			timer.switchTimer(TIMER_RESULT_UPDATESCORE, true);
		}
		if (time > getSkin().getInput()) {
			timer.switchTimer(TIMER_STARTINPUT, true);
		}

		if (timer.isTimerOn(TIMER_FADEOUT)) {
			if (timer.getNowTime(TIMER_FADEOUT) > getSkin().getFadeout()) {
				main.getAudioProcessor().stop((Note) null);

				final BMSPlayerInputProcessor input = main.getInputProcessor();
				main.getInputProcessor().resetAllKeyChangedTime();

				if (resource.getCourseBMSModels() != null) {
					final boolean standardCourse = resource.getPrimaryScoringSelection().isStandard();
					if (isCurrentStageCourseFailed()) {
						if (resource.getCourseScoreData() != null) {
							// 未達曲のノーツをPOORとして加算（updateScoreDatabase で加算済みなら minbp は重複加算しない）
							final Array<FloatArray[]> coursegauge = resource.getCourseGauge();
							final int cg = resource.getCourseBMSModels().length;
							for (int i = 0; i < cg; i++) {
								if (coursegauge.size <= i) {
									if (!unplayedCourseMinbpAdded) {
										resource.getCourseScoreData().setMinbp(resource.getCourseScoreData().getMinbp()
												+ resource.getCourseBMSModels()[i].getTotalNotes());
									}
									resource.getCourseScoreData().setTotalDuration(resource.getCourseScoreData().getTotalDuration()
											+ 1000000L * resource.getCourseBMSModels()[i].getTotalNotes());
								}
							}
							unplayedCourseMinbpAdded = true;
							// 不合格リザルト
							main.changeState(MainStateType.COURSERESULT);
						} else {
							// コーススコアがない場合は選曲画面へ
							main.changeState(MainStateType.MUSICSELECT);
						}
					} else if (resource.nextCourse()) {
						if (standardCourse) {
							RankingData songrank = main.getRankingDataCache().get(resource.getSongdata(), main.getPlayerConfig().getLnmode());
							if(main.getPrimaryIRStatus() != null && songrank == null) {
								songrank = new RankingData();
								main.getRankingDataCache().put(resource.getSongdata(), main.getPlayerConfig().getLnmode(), songrank);
							}
							resource.setRankingData(songrank);
						} else {
							resource.setRankingData(null);
						}

						main.changeState(MainStateType.PLAY);
					} else {
						// 合格リザルト
						main.changeState(MainStateType.COURSERESULT);
					}
				} else {
					resource.getPlayerConfig().setGauge(resource.getOrgGaugeOption());
					ResultKeyProperty.ResultKey key = null;
					for (int i = 0; i < property.getAssignLength(); i++) {
						if (property.getAssign(i) == ResultKeyProperty.ResultKey.REPLAY_DIFFERENT && input.getKeyState(i)) {
							key = ResultKeyProperty.ResultKey.REPLAY_DIFFERENT;
							break;
						}
						if (property.getAssign(i) == ResultKeyProperty.ResultKey.REPLAY_SAME && input.getKeyState(i)) {
							key = ResultKeyProperty.ResultKey.REPLAY_SAME;
							break;
						}
					}
					final boolean allowResultReplay = !getModPlayIsolationPolicy().disablesQuickRestart();
					if (allowResultReplay && resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY
							&& key == ResultKeyProperty.ResultKey.REPLAY_DIFFERENT) {
						Logger.getGlobal().info("オプションを変更せずリプレイ");
						// オプションを変更せず同じ譜面でリプレイ
						resource.getReplayData().randomoptionseed = -1;
						resource.getReplayData().randomoption2seed = -1;
						resource.getReplayData().randomAlgorithm = null;
						resource.getReplayData().fixedLanePattern = null;
						resource.getReplayData().arrangementMode = null;
						resource.getReplayData().arrangementModes = null;
						resource.getReplayData().fixedLaneIncludeScratch = false;
						resource.reloadBMSFile();
						main.changeState(MainStateType.PLAY);
					} else if (allowResultReplay && resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY
							&& key == ResultKeyProperty.ResultKey.REPLAY_SAME) {
						// 同じ譜面でリプレイ。BATTLE はスコアを保存しないので、アシスト扱いでも同じ譜面でリプレイできる
						if (resource.isUpdateScore() || isBattleResult()
								|| !resource.getPlayProvenance().localScoreEligible()) {
							Logger.getGlobal().info("同じ譜面でリプレイ");
						} else {
							Logger.getGlobal().info("アシストモード時は同じ譜面でリプレイできません");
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
					} else {
						main.changeState(MainStateType.MUSICSELECT);
					}
				}
			}
		} else {
			final boolean modHoldResult = main != null && main.getModRuntime() != null
					&& main.getModRuntime().shouldHoldResultScreen(this, time);
			if (!modHoldResult && time > getSkin().getScene()) {
				timer.switchTimer(TIMER_FADEOUT, true);
				if (getSound(RESULT_CLOSE) != null) {
					stop(RESULT_CLEAR);
					stop(RESULT_FAIL);
					play(RESULT_CLOSE);
				}
			}
		}

	}

	public void input() {
		final BMSPlayerInputProcessor inputProcessor = main.getInputProcessor();
		final boolean switchPressed = canSwitchScoreDisplay() && inputProcessor.isActivated(KeyboardShortcut.SWITCH_RESULT_SCORE);
		if (getSkin() != null && getSkin().isTextInputActive()) return;
		super.input();
		long time = timer.getNowTime();

		if (!timer.isTimerOn(TIMER_FADEOUT) && timer.isTimerOn(TIMER_STARTINPUT)) {
			if (time > getSkin().getInput()) {
				if (switchPressed) {
					changeScoreDisplay(1);
				}
				boolean ok = false;
				for (int i = 0; i < property.getAssignLength(); i++) {
					if (property.getAssign(i) == ResultKeyProperty.ResultKey.CHANGE_GRAPH && inputProcessor.getKeyState(i) && inputProcessor.resetKeyChangedTime(i)) {
						changeGaugeGraph();
					} else if (property.getAssign(i) != null && inputProcessor.getKeyState(i) && inputProcessor.resetKeyChangedTime(i)) {
						ok = true;
					}
				}

				boolean escPressed = false;
				if (inputProcessor.isControlKeyPressed(ControlKeys.ENTER)) {
					ok = true;
				}
				if (inputProcessor.isControlKeyPressed(ControlKeys.ESCAPE)) {
					escPressed = true;
				}
				if ((ok || escPressed) && main != null && main.getModRuntime() != null
						&& main.getModRuntime().dispatchResultInput(this, ok, escPressed)) {
					return;
				}
				if (escPressed) {
					main.toggleInGameMenu();
				}

				final boolean modHoldResult = main != null && main.getModRuntime() != null
						&& main.getModRuntime().shouldHoldResultScreen(this, time);
				if (!modHoldResult && (resource.getScoreData() == null || ok)) {
					if (((MusicResultSkin) getSkin()).getRankTime() != 0
							&& !timer.isTimerOn(TIMER_RESULT_UPDATESCORE)) {
						timer.switchTimer(TIMER_RESULT_UPDATESCORE, true);
					} else if (state == STATE_OFFLINE || state == STATE_IR_FINISHED) {
						timer.switchTimer(TIMER_FADEOUT, true);
						if (getSound(RESULT_CLOSE) != null) {
							stop(RESULT_CLEAR);
							stop(RESULT_FAIL);
							play(RESULT_CLOSE);
						}
					}
				}

				if(inputProcessor.isControlKeyPressed(ControlKeys.NUM1)) {
					saveReplayData(0);				
				} else if(inputProcessor.isControlKeyPressed(ControlKeys.NUM2)) {
					saveReplayData(1);				
				} else if(inputProcessor.isControlKeyPressed(ControlKeys.NUM3)) {
					saveReplayData(2);				
				} else if(inputProcessor.isControlKeyPressed(ControlKeys.NUM4)) {
					saveReplayData(3);				
				}

				if(inputProcessor.isActivated(KeyboardShortcut.OPEN_IR)) {
					this.executeEvent(EventType.open_ir);
				}
			}
		}
	}

	private boolean isCurrentStageCourseFailed() {
		var grooveGauge = resource.getGrooveGauge();
		if (grooveGauge == null) {
			return true;
		}
		if (grooveGauge.isFailed()) {
			return true;
		}
		FloatArray[] logs = resource.getGauge();
		int type = grooveGauge.getType();
		if (logs == null || type < 0 || type >= logs.length || logs[type] == null || logs[type].size == 0) {
			return grooveGauge.getValue() <= 0f;
		}
		return logs[type].get(logs[type].size - 1) <= 0f;
	}

	/**
	 * BATTLE(KEY MODE CONVERT)のプレイの結果か。BATTLE のスコアは保存・IR 送信せず、リプレイは手動でだけ保存する
	 */
	boolean isBattleResult() {
		return KeyModeConvert.isBattle(resource.getReplayData());
	}

	public void saveReplayData(int index) {
		if (getModPlayIsolationPolicy().isolatesReplayPersistence()) {
			return;
		}
		if (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY && resource.getCourseBMSModels() == null
				&& resource.getScoreData() != null) {
			// BATTLE はアシスト扱いだがスコアを残さないので、リプレイだけは保存できる
			if (saveReplay[index] != ReplayStatus.SAVED
					&& ((resource.isUpdateScore() && resource.getPlayProvenance().localScoreEligible()) || isBattleResult())) {
				ReplayData rd = resource.getReplayData();
				if (main.getPlayDataAccessor().wrireReplayData(rd, resource.getBMSModel(),
						resource.getPlayerConfig().getLnmode(), index, resource.getPrimaryScoringSelection().effective())) {
					saveReplay[index] = ReplayStatus.SAVED;
					main.obsReplaySaved();
				}
			}
		}
	}

	private boolean unplayedCourseMinbpAdded;

	void saveReplayLog() {
		if (getModPlayIsolationPolicy().isolatesReplayPersistence()) {
			return;
		}
		ScoreData score = resource.getScoreData();
		if (score == null || resource.getPlayMode() == null || resource.getPlayMode().mode != BMSPlayerMode.Mode.PLAY
				|| isBattleResult() || !resource.getPlayerConfig().isSaveReplayLog()) {
			return;
		}
		String replayFile = main.getPlayDataAccessor().writeReplayLog(resource.getReplayData());
		score.setReplayFile(replayFile);
	}

	private void updateScoreDatabase() {
		unplayedCourseMinbpAdded = false;
		lastScoreSaved = false;
		resetResultScore();
		ScoreData newscore = resource.getScoreData();
		if (newscore == null) {
			scoreDisplayIndex = 0;
			alternateScores = List.of();
			if (resource.getCourseScoreData() != null) {
				resource.getCourseScoreData()
						.setMinbp(resource.getCourseScoreData().getMinbp() + resource.getBMSModel().getTotalNotes());
				resource.getCourseScoreData().setClear(Failed.id);
			}
			return;
		}
		if (!resource.getPrimaryScoringSelection().isStandard() && resource.getCourseBMSModels() == null) {
			var data = main.getPlayDataAccessor();
			var model = resource.getBMSModel();
			int mode = model.containsUndefinedLongNote() ? model.getLntype() : 0;
			var rule = resource.getPrimaryScoringSelection().effective();
			oldscore = readPreviousBest(() -> data.findRuleBest(rule, model.getSHA256(), mode));
			getPrimaryScoreDataProperty().setTargetScore(oldscore.getRuleScore(), null,
					resource.getTargetScoreData() != null ? resource.getTargetScoreData().getRuleScore() : 0, null,
					newscore.getNotes(), newscore.getRuleMaxScore());
			getPrimaryScoreDataProperty().update(newscore);
			if (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY) {
				if (getModPlayIsolationPolicy().isolatesLocalScoreDb()) {
					Logger.getGlobal().info("Isolated mod play active; local rule score database update skipped");
				} else if (!resource.getPlayProvenance().localScoreEligible()) {
					Logger.getGlobal().info("Training mode active; formal score database update skipped");
				} else {
					newscore.setTrophy(ScoreTrophies.merge(null, resource.isUpdateScore() ? ScoreTrophies.forAttempt(newscore) : Set.of()));
					var counts = new ArrayList<Integer>(12);
					for (int i = 0; i < 6; i++) { counts.add(newscore.getJudgeCount(i, true)); counts.add(newscore.getJudgeCount(i, false)); }
					boolean saved = data.tryWriteRuleAttempt(rule, new PlayDataAccessor.ScoreAttempt(model.getSHA256(), mode,
							newscore.getClear() == Failed.id ? PlayDataAccessor.ScoreOutcome.FAILED : PlayDataAccessor.ScoreOutcome.FINISHED,
							newscore.getNotes(), newscore.getPassnotes(), newscore.getCombo(), newscore.getMinbp(),
							ClearType.getClearTypeByID(newscore.getClear()), newscore.getGauge(),
							resource.getGrooveGauge().getValue(), counts, newscore.getNativeScore(), newscore.getNativeMaxScore()).withMetadata(newscore), resource.isUpdateScore());
					for (var alternate : resource.getAlternateResultScores()) {
						if (alternate.ruleId().equals(SecondaryScoringRule.BEATORAJA.id())) {
							alternate.score().setPlaytime(newscore.getPlaytime());
							alternate.score().setOption(newscore.getOption());
							alternate.score().setSeed(newscore.getSeed());
							alternate.score().setDeviceType(newscore.getDeviceType());
							alternate.score().setSkin(newscore.getSkin());
							alternate.score().setArrangementSource(newscore.getArrangementSource());
							alternate.score().setArrangementPattern(newscore.getArrangementPattern());
							alternate.score().setReplayFile(newscore.getReplayFile());
							var eligibility = resource.getScoringEligibility(SecondaryScoringRule.BEATORAJA);
							alternate.score().setAssist(eligibility.assist());
							if (alternate.score().getJudgeAlgorithm() == null)
								alternate.score().setJudgeAlgorithm(resource.getScoringJudgeAlgorithm());
							if (alternate.score().getClear() != Failed.id && eligibility.assist() > 0) {
								alternate.score().setClear(eligibility.assist() == 1 ? LightAssistEasy.id : AssistEasy.id);
							}
							saved &= data.tryWriteScoreData(alternate.score(), model, resource.getPlayerConfig().getLnmode(), eligibility.updateScore());
						}
					}
					if (!saved) noticeScoreNotSaved();
					lastScoreSaved = saved;
				}
			}
			return;
		}
		oldscore = readPreviousBest(() -> {
			if (resource.getCourseBMSModels() != null && !resource.getPrimaryScoringSelection().isStandard()) {
				var stageModel = resource.getBMSModel();
				int mode = stageModel.containsUndefinedLongNote() ? stageModel.getLntype() : 0;
				return main.getPlayDataAccessor().findRuleBest(
						resource.getPrimaryScoringSelection().effective(), stageModel.getSHA256(), mode);
			}
			return main.getPlayDataAccessor().findScoreData(resource.getBMSModel(),
					resource.getPlayerConfig().getLnmode());
		});

		// BATTLE のターゲットは 2P。ノーツ数は片側の数
		getScoreDataProperty().setTargetScore(oldscore.getExscore(), resource.getTargetScoreData() != null ? resource.getTargetScoreData().getExscore() : 0,
				isBattleResult() ? newscore.getNotes() : resource.getBMSModel().getTotalNotes());
		getScoreDataProperty().update(newscore);
		// duration average
		int count = 0;
		avgduration = newscore.getAvgjudge();
		timingDistribution.init();
		BMSModel model = resource.getBMSModel();
		final int lanes = model.getMode().key;
		for (TimeLine tl : model.getAllTimeLines()) {
			for (int i = 0; i < lanes; i++) {
				Note n = tl.getNote(i);
				if (n != null && !((model.getLnmode() == 1 || (model.getLnmode() == 0 && model.getLntype() == BMSModel.LNTYPE_LONGNOTE))
						&& n instanceof LongNote && ((LongNote) n).isEnd())) {
					int state = n.getState();
					int time = n.getPlayTime();
					if (state >= 1) {
						count++;
						timingDistribution.add(time);
					}
				}
			}
		}
		timingDistribution.statisticValueCalcuate();

		// コースモードの場合はコーススコアに加算・累積する
		if (resource.getCourseBMSModels() != null) {
			resource.setCourseTimingDistribution(timingDistribution.getTimingDistribution());
			if (resource.getScoreData().getClear() == Failed.id) {
				resource.getScoreData().setClear(NoPlay.id);
			}
			ScoreData cscore = resource.getCourseScoreData();
			if (cscore == null) {
				cscore = new ScoreData();
				cscore.setMinbp(0);
				cscore.setPlaytime(0);
				int notes = 0;
				for (BMSModel mo : resource.getCourseBMSModels()) {
					notes += mo.getTotalNotes();
				}
				cscore.setNotes(notes);
				cscore.setDeviceType(newscore.getDeviceType());
				cscore.setOption(newscore.getOption());
				cscore.setJudgeAlgorithm(newscore.getJudgeAlgorithm());
				cscore.setRule(newscore.getRule());
				cscore.setArrangementSource(newscore.getArrangementSource());
				resource.setCourseScoreData(cscore);
			}
			cscore.setArrangementSource(mergeCourseArrangementSource(cscore.getArrangementSource(), newscore.getArrangementSource()));
			cscore.setPassnotes(cscore.getPassnotes() + newscore.getPassnotes());
			cscore.setEpg(cscore.getEpg() + newscore.getEpg());
			cscore.setLpg(cscore.getLpg() + newscore.getLpg());
			cscore.setEgr(cscore.getEgr() + newscore.getEgr());
			cscore.setLgr(cscore.getLgr() + newscore.getLgr());
			cscore.setEgd(cscore.getEgd() + newscore.getEgd());
			cscore.setLgd(cscore.getLgd() + newscore.getLgd());
			cscore.setEbd(cscore.getEbd() + newscore.getEbd());
			cscore.setLbd(cscore.getLbd() + newscore.getLbd());
			cscore.setEpr(cscore.getEpr() + newscore.getEpr());
			cscore.setLpr(cscore.getLpr() + newscore.getLpr());
			cscore.setEms(cscore.getEms() + newscore.getEms());
			cscore.setLms(cscore.getLms() + newscore.getLms());
			cscore.setMinbp(cscore.getMinbp() + newscore.getMinbp());
			cscore.setTotalDuration(cscore.getTotalDuration() + newscore.getTotalDuration());
			cscore.addPlaytime(newscore.getPlaytime());
			if (!isCurrentStageCourseFailed()) {
				if (resource.getAssist() > 0) {
					if(resource.getAssist() == 1 && cscore.getClear() != ClearType.AssistEasy.id) cscore.setClear(ClearType.LightAssistEasy.id);
					else cscore.setClear(ClearType.AssistEasy.id);
				} else if(!(cscore.getClear() == ClearType.LightAssistEasy.id || cscore.getClear() == ClearType.AssistEasy.id)) {
					if(resource.getCourseIndex() == resource.getCourseBMSModels().length - 1) {
						int courseTotalNotes = 0;
						for(int i = 0; i < resource.getCourseBMSModels().length; i++) {
							courseTotalNotes += resource.getCourseBMSModels()[i].getTotalNotes();
						}
						if (courseTotalNotes == resource.getMaxcombo()) {
							if (cscore.getJudgeCount(2) == 0) {
								if (cscore.getJudgeCount(1) == 0) {
									cscore.setClear(ClearType.Max.id);
								} else {
									cscore.setClear(ClearType.Perfect.id);
								}
							} else {
								cscore.setClear(ClearType.FullCombo.id);
							}
						} else {
							cscore.setClear(resource.getGrooveGauge().getClearType().id);
						}
					}
				}
			} else {
				cscore.setClear(Failed.id);

				// 残りの曲がある場合はtotalnotesをBPに加算する（1回のみ）
				final BMSModel[] courseModels = resource.getCourseBMSModels();
				final int currentStage = resource.getCourseIndex();
				for (int i = currentStage + 1; i < courseModels.length; i++) {
					cscore.setMinbp(cscore.getMinbp() + courseModels[i].getTotalNotes());
				}
				unplayedCourseMinbpAdded = true;
			}
			newscore = cscore;
		}

		if (getModPlayIsolationPolicy().isolatesLocalScoreDb()) {
			Logger.getGlobal().info("Isolated mod play active; local score database update skipped");
		} else if (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY && isBattleResult()) {
			// BATTLE は 1P/2P の対戦なので、SP 譜面のスコア(ランプ・プレイ回数を含む)には残さない
			Logger.getGlobal().info("BATTLE のため、スコア登録はされません");
		} else if (resource.getPlayMode().mode == BMSPlayerMode.Mode.PLAY
				&& resource.getPrimaryScoringSelection().isStandard()
				&& newscore.getRule() != BMSPlayerRule.LunaticRave2) {
			if (!resource.getPlayProvenance().localScoreEligible()) {
				Logger.getGlobal().info("Training mode active; formal score database update skipped");
			} else if (!main.getPlayDataAccessor().tryWriteScoreData(resource.getScoreData(), resource.getBMSModel(),
					resource.getPlayerConfig().getLnmode(), resource.isUpdateScore())) {
				noticeScoreNotSaved();
			} else {
				lastScoreSaved = true;
			}
		} else if (resource.getPlayMode().mode != BMSPlayerMode.Mode.PLAY) {
			Logger.getGlobal().info("プレイモードが" + resource.getPlayMode().mode.name() + "のため、スコア登録はされません");
		}

	}

	private void notifyModResultSnapshotOnce() {
		if (main == null || main.getModRuntime() == null || resource == null) {
			return;
		}
		final long playId = main.getCurrentPlayAttemptId();
		if (playId <= 0L) {
			return;
		}
		final ModPlayIsolationPolicy activeIso = getModPlayIsolationPolicy();
		final ScoreData primaryNew = getNewScore();
		final ScoreData primaryOld = getOldScore();
		final boolean hasScore = primaryNew != null;
		final boolean hasOldScore = previousBestKnown && hasRealScoreRecord(primaryOld);
		final SongData song = resource.getSongdata();
		final BMSModel model = resource.getBMSModel();
		final String sha256 = (song != null && song.getSha256() != null && !song.getSha256().isEmpty())
				? song.getSha256() : (model != null && model.getSHA256() != null ? model.getSHA256() : "");
		final String md5 = (song != null && song.getMd5() != null && !song.getMd5().isEmpty())
				? song.getMd5() : (model != null && model.getMD5() != null ? model.getMD5() : "");
		final String title = song != null && song.getTitle() != null
				? song.getTitle() : (model != null && model.getTitle() != null ? model.getTitle() : "");
		final String subtitle = song != null && song.getSubtitle() != null
				? song.getSubtitle() : (model != null && model.getSubTitle() != null ? model.getSubTitle() : "");
		final String artist = song != null && song.getArtist() != null
				? song.getArtist() : (model != null && model.getArtist() != null ? model.getArtist() : "");
		final String subartist = song != null && song.getSubartist() != null
				? song.getSubartist() : (model != null && model.getSubArtist() != null ? model.getSubArtist() : "");
		final String fullTitle = song != null && song.getFullTitle() != null
				? song.getFullTitle() : (model != null && model.getFullTitle() != null ? model.getFullTitle() : title);
		final String fullArtist = song != null && song.getFullArtist() != null
				? song.getFullArtist() : (model != null && model.getFullArtist() != null ? model.getFullArtist() : artist);
		final String ruleId = resource.getPrimaryScoringSelection() != null
				&& resource.getPrimaryScoringSelection().effective() != null
				? resource.getPrimaryScoringSelection().effective().id() : "";
		final BMSPlayerMode.Mode playMode = resource.getPlayMode() != null ? resource.getPlayMode().mode : null;
		final int notes = hasScore && primaryNew.getNotes() > 0
				? primaryNew.getNotes()
				: (model != null ? model.getTotalNotes() : 0);
		final bms.player.beatoraja.mod.ModLifecycleListener.ResultSnapshotEvent event =
				new bms.player.beatoraja.mod.ModLifecycleListener.ResultSnapshotEvent(
						playId,
						sha256,
						md5,
						fullTitle,
						fullArtist,
						title,
						subtitle,
						artist,
						subartist,
						hasScore,
						hasOldScore,
						previousBestKnown,
						hasScore ? primaryNew.getClear() : 0,
						hasOldScore ? primaryOld.getClear() : 0,
						hasScore ? primaryNew.getMinbp() : -1,
						hasOldScore ? primaryOld.getMinbp() : -1,
						hasScore ? primaryNew.getExscore() : 0,
						hasOldScore ? primaryOld.getExscore() : 0,
						notes,
						hasScore ? primaryNew.getCombo() : 0,
						ruleId,
						playMode,
						resource.getCourseBMSModels() != null,
						activeIso.active(),
						activeIso.ownerModId(),
						isBattleResult(),
						lastScoreSaved);
		main.getModRuntime().dispatchResultSnapshot(this, event);
	}

	public int getJudgeCount(int judge, boolean fast) {
		final ScoreData score = getDisplayScore();
		return score != null ? score.getJudgeCount(judge, fast) : 0;
	}

	@Override
	public void dispose() {
		clearScoreRuleNotice();
		super.dispose();
	}

	private void clearScoreRuleNotice() {
		if (scoreRuleNotice != null) {
			scoreRuleNotice.stop();
			scoreRuleNotice = null;
		}
	}

	public int getTotalNotes() {
		var score = getDisplayScore();
		if (score != null) return score.getNotes();
		var model = resource.getBMSModel();
		return model != null ? model.getTotalNotes() : Integer.MIN_VALUE;
	}

	public static String mergeCourseArrangementSource(String current, String stage) {
		if (stage == null || stage.isBlank()) {
			return current;
		}
		if (current == null || current.isBlank()) {
			return stage;
		}
		return arrangementSourcePriority(stage) > arrangementSourcePriority(current) ? stage : current;
	}

	private static int arrangementSourcePriority(String source) {
		if ("CONSTRAINED".equals(source)) {
			return 4;
		}
		if ("MANUAL".equals(source)) {
			return 3;
		}
		if ("ASSIST".equals(source)) {
			return 2;
		}
		if ("STANDARD".equals(source)) {
			return 1;
		}
		return 0;
	}

	public ScoreData getNewScore() {
		return resource.getScoreData();
	}

	static class IRSendStatus {
		public final IRConnection ir;
		public final IRChartData chart;
		public final ScoreData score;
		private final Runnable onAck;
		private final java.util.function.Consumer<Boolean> onFail;
		private boolean callbackFired;
		public int retry = 0;
		
		public IRSendStatus(IRConnection ir, IRChartData chart, ScoreData score) {
			this(ir, chart, score, null, null);
		}

		public IRSendStatus(
				IRConnection ir,
				IRChartData chart,
				ScoreData score,
				Runnable onAck,
				java.util.function.Consumer<Boolean> onFail) {
			this.ir = ir;
			this.chart = chart;
			this.score = score;
			this.onAck = onAck;
			this.onFail = onFail;
		}
		
		public synchronized boolean send() {
			if (retry < 0) return retry == -255;
			Logger.getGlobal().info("IRへスコア送信中 : " + chart.title);
            IRResponse<Object> send1 = ir.sendPlayData(chart, new bms.player.beatoraja.ir.IRScoreData(score));
            if(send1.isSucceeded()) {
                Logger.getGlobal().info("IRスコア送信完了 : " + chart.title);
                retry = -255;
                if (!callbackFired && onAck != null) {
                    callbackFired = true;
                    onAck.run();
                }
                return true;
            } else {
                Logger.getGlobal().warning("IRスコア送信失敗 : " + send1.getMessage());
                retry = IRSubmissionResponse.isOutcomeUnknown(send1) ? -1 : retry + 1;
                if (retry == -1) Logger.getGlobal().warning("IR送信結果が不明なため自動再送を中止します");
                return false;
            }
		}

		public synchronized void notifyTerminalFailure(boolean outcomeUnknown) {
			if (!callbackFired && onFail != null) {
				callbackFired = true;
				onFail.accept(outcomeUnknown);
			}
		}
	}
}
