package bms.player.beatoraja.select;

import static bms.player.beatoraja.skin.SkinProperty.*;
import static bms.player.beatoraja.SystemSoundManager.SoundType.*;
import static bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.MASK_CTRL;

import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.*;

import bms.player.beatoraja.pattern.KeyModeConvert;
import bms.player.beatoraja.*;
import bms.player.beatoraja.ScoreDatabaseAccessor.ScoreDataCollector;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;

import bms.player.beatoraja.input.text.TextInputDiagnostics;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.ir.*;
import bms.player.beatoraja.select.bar.*;
import bms.player.beatoraja.skin.Skin;
import bms.player.beatoraja.skin.SkinType;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongDatabaseAccessor;

/**
 * 選曲部分。 楽曲一覧とカーソルが指す楽曲のステータスを表示し、選択した楽曲を 曲決定部分に渡す。
 *
 * @author exch
 */
public class MusicSelector extends MainState {
	private PlaySide selectedPlaySide = PlaySide.P1;

	public PlaySide getSelectedPlaySide() {
		if (selectedPlaySide != null) {
			return selectedPlaySide;
		}
		return config != null ? config.getActivePlaySide() : PlaySide.P1;
	}

	public void setSelectedPlaySide(PlaySide side) {
		final PlaySide next = side != null ? side : PlaySide.P1;
		selectedPlaySide = next;
		if (config != null) {
			config.setActivePlaySide(next);
		}
	}

	@Override
	public SkinType getActiveSkinType() {
		return SkinType.MUSIC_SELECT;
	}

	@Override
	public PlaySide getActiveSkinPlaySide() {
		return config != null ? getSelectedPlaySide() : PlaySide.P1;
	}

	@Override
	protected boolean acceptsMenuSkin(Skin candidate) {
		return candidate instanceof MusicSelectSkin;
	}

	// TODO　ミラーランダム段位のスコア表示

	private int selectedreplay;

	/**
	 * 楽曲DBアクセサ
	 */
	private SongDatabaseAccessor songdb;

	public static final ModeFilter[] MODE = ModeFilter.values();
	public static final DifficultyFilter[] DIFFICULTY = DifficultyFilter.values();

	/**
	 * 保存可能な最大リプレイ数
	 */
	public static final int REPLAY = 4;

	private PlayerConfig config;

	/**
	 * 楽曲プレビュー処理
	 */
	private PreviewMusicProcessor preview;

	/**
	 * 楽曲バー描画用
	 */
	private BarRenderer bar;
	
	private final BarManager manager = new BarManager(this);
	
	private MusicSelectInputProcessor musicinput;

	/**
	 * 楽曲が選択されてからbmsを読み込むまでの時間(ms)
	 */
	private final int notesGraphDuration = 350;
	
	private final int rankingDuration = 5000;
	private final int rankingReloadDuration = 10 * 60 * 1000;
	
	private long currentRankingDuration = -1;

	private SelectionGraphLoader graphLoader;
	private boolean showNoteGraph = false;

	private ScoreDataCache scorecache;
	private int scoringContext;
	private boolean lastObservedSyncScoring;
	private boolean userClearedVirtualRival;
	private MessageRenderer.Message scoringRuleNotice;
	private ScoreDataCache rivalcache;
	private FolderLampIndex folderLampIndex = new FolderLampIndex();
	
	protected RankingData currentir;
	/**
	 * ランキング表示位置
	 */
	protected int rankingOffset = 0;

	private PlayerInformation rival;
	
	private int panelstate;
	private int clickPanel;

	private BMSPlayerMode play = null;

	private SongData playedsong = null;
	private CourseData playedcourse = null;

	private PixmapResourcePool banners;

	private PixmapResourcePool stagefiles;
	private SelectionImages images;
	private Bar[] imageBars;
	private int imageIndex;
	private boolean firstCreation = true;

	public MusicSelector(MainController main, boolean songUpdated) {
		super(main, MainStateType.MUSICSELECT);
		this.config = main.getPlayerResource().getPlayerConfig();

		songdb = main.getSongDatabase();

		final PlayDataAccessor pda = main.getPlayDataAccessor();

		final PrimaryScoreDataCache primaryCache = new PrimaryScoreDataCache(pda, main.getPlayerConfig());
		scorecache = primaryCache;
		scoringContext = primaryCache.selectionContext();
		final RivalDataAccessor rivals = main.getRivalDataAccessor();
		if (rivals != null) {
			rivals.bindLocalOppositeRuleRival(
					this.config, new VirtualOppositeRuleScoreCache(pda, this.config, primaryCache));
		}
		lastObservedSyncScoring = this.config != null && this.config.isSyncScoring();
		if (lastObservedSyncScoring && this.rival == null && rivals != null) {
			final PlayerInformation virtualInfo = rivals.getLocalOppositeRuleRivalInformation();
			final ScoreDataCache virtualCache = rivals.getLocalOppositeRuleRivalScoreCache();
			if (virtualInfo != null && virtualCache != null) {
				this.rival = virtualInfo;
				this.rivalcache = virtualCache;
			}
		}
		
		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.SELECT_BAR_INIT)) {
			bar = new BarRenderer(this, manager);
			manager.init();
			timing.outcome(StartupDiagnostics.Outcome.OK);
		}
		banners = new PixmapResourcePool(resource.getConfig().getBannerPixmapGen());
		stagefiles = new PixmapResourcePool(resource.getConfig().getStagefilePixmapGen());
		musicinput = new MusicSelectInputProcessor(this);

		if (!songUpdated && main.getPlayerResource().getConfig().isUpdatesong()) {
			main.updateSong(null);
		}
	}

	/**
	 * 本体と共有しないタイマー・PlayerResource で作る(スキンプレビューのデモ画面用)。
	 * 楽曲 DB・スコア DB・難易度表・IR は使わない。表示するバーは {@link BarManager#setBars} で渡す
	 */
	protected MusicSelector(MainController main, TimerManager timer, PlayerResource resource) {
		super(main, MainStateType.MUSICSELECT, timer, resource);
		this.config = resource.getPlayerConfig();
		scorecache = new ScoreDataCache() {
			@Override
			protected ScoreData readScoreDatasFromSource(SongData song, int lnmode) {
				return null;
			}

			@Override
			protected void readScoreDatasFromSource(ScoreDataCollector collector, SongData[] songs, int lnmode) {
			}
		};
		bar = new BarRenderer(this, manager);
		banners = new PixmapResourcePool(resource.getConfig().getBannerPixmapGen());
		stagefiles = new PixmapResourcePool(resource.getConfig().getStagefilePixmapGen());
		musicinput = new MusicSelectInputProcessor(this);
	}
	
	public void setRival(PlayerInformation rival) {
		final RivalDataAccessor rivals = main != null ? main.getRivalDataAccessor() : null;
		if (rivals == null || rival == null) {
			this.rival = null;
			this.rivalcache = null;
		} else {
			final int index = IntStream.range(0, rivals.getRivalCount())
					.filter(i -> rival == rivals.getRivalInformation(i)).findFirst().orElse(-1);
			if (index != -1) {
				this.rival = rivals.getRivalInformation(index);
				this.rivalcache = rivals.getRivalScoreDataCache(index);
			} else if (rivals.isBoundLocalOppositeRuleRival(rival)) {
				final PlayerInformation virtualInfo = config != null && config.isSyncScoring()
						? rivals.getLocalOppositeRuleRivalInformation() : null;
				final ScoreDataCache virtualCache = virtualInfo != null
						? rivals.getLocalOppositeRuleRivalScoreCache() : null;
				this.rival = virtualCache != null ? virtualInfo : null;
				this.rivalcache = virtualCache;
			} else {
				this.rival = null;
				this.rivalcache = null;
			}
		}
		if (rival == null && config != null && config.isSyncScoring()) {
			userClearedVirtualRival = true;
		} else if (rival != null) {
			userClearedVirtualRival = false;
		}
		if (this.rival == null && resource != null) {
			resource.setRivalScoreData(null);
		}
		if (manager != null) {
			manager.markStructureDirty();
			manager.updateBar();
		}
		Logger.getGlobal().info("Rival変更:" + (this.rival != null ? this.rival.getName() : "なし"));
	}

	public PlayerInformation getRival() {
		return rival;
	}

	public boolean hasLocalRivalAvailable() {
		if (this.rival != null) {
			return true;
		}
		final RivalDataAccessor rivals = main != null ? main.getRivalDataAccessor() : null;
		return rivals != null && rivals.hasAnyLocalRivalAvailable();
	}

	public boolean isVirtualOppositeRuleRivalActive() {
		final RivalDataAccessor rivals = main != null ? main.getRivalDataAccessor() : null;
		if (rivals != null) {
			return rivals.isBoundLocalOppositeRuleRival(rival)
					&& rivals.isBoundLocalOppositeRuleRivalCache(rivalcache);
		}
		return rivalcache instanceof VirtualOppositeRuleScoreCache && rival != null;
	}

	private VirtualOppositeRuleScoreCache getBoundVirtualRivalCache() {
		if (rivalcache instanceof VirtualOppositeRuleScoreCache virtualCache) {
			return virtualCache;
		}
		final RivalDataAccessor rivals = main != null ? main.getRivalDataAccessor() : null;
		return rivals != null ? rivals.getBoundLocalOppositeRuleScoreCache() : null;
	}

	private boolean reconcileVirtualRivalOnContextChange() {
		final VirtualOppositeRuleScoreCache virtualCache = getBoundVirtualRivalCache();
		if (virtualCache != null) {
			virtualCache.onScoringContextChanged();
		}
		final boolean syncNow = config != null && config.isSyncScoring();
		if (!syncNow) {
			userClearedVirtualRival = false;
			lastObservedSyncScoring = false;
			if (isVirtualOppositeRuleRivalActive()) {
				this.rival = null;
				this.rivalcache = null;
				if (resource != null) {
					resource.setRivalScoreData(null);
				}
				return true;
			}
			return false;
		}
		if (!lastObservedSyncScoring) {
			userClearedVirtualRival = false;
		}
		lastObservedSyncScoring = true;
		if (isVirtualOppositeRuleRivalActive()) {
			if (virtualCache != null) {
				this.rival.setName(virtualCache.activeRivalName());
			}
			return false;
		}
		if (this.rival == null && !userClearedVirtualRival) {
			final RivalDataAccessor rivals = main != null ? main.getRivalDataAccessor() : null;
			final PlayerInformation virtualInfo = rivals != null ? rivals.getLocalOppositeRuleRivalInformation() : null;
			final ScoreDataCache boundCache = rivals != null ? rivals.getLocalOppositeRuleRivalScoreCache() : null;
			if (virtualInfo != null && boundCache != null) {
				this.rival = virtualInfo;
				this.rivalcache = boundCache;
				return true;
			}
		}
		return false;
	}

	/**
	 * Live refresh hook invoked when {@code lr2Mode} or {@code syncScoring} is toggled from the
	 * in-game ESC menu while {@link MusicSelector} is active.
	 */
	public boolean onScoringRuleConfigChanged() {
		if (scorecache instanceof PrimaryScoreDataCache cache) {
			scoringContext = cache.selectionContext();
		}
		reconcileVirtualRivalOnContextChange();
		if (manager != null) {
			manager.markStructureDirty();
			manager.updateBar();
		}
		updateScoringRuleNotice();
		return true;
	}

	@Override
	public ScoreDataProperty getScoreDataProperty() {
		final ScoreDataProperty properties = super.getScoreDataProperty();
		final Bar selected = manager != null ? manager.getSelected() : null;
		final ScoreData score = selected != null ? selected.getScore() : null;
		final ScoreData rival = selected != null ? selected.getRivalScore() : null;
		// Background loading publishes scores on the bar; update derived values on the reading thread.
		if (properties.getScoreData() != score || properties.getRivalScoreData() != rival) {
			properties.update(score, rival);
		}
		return properties;
	}

	public ScoreDataCache getScoreDataCache() {
		return scorecache;
	}

	public ScoreDataCache getRivalScoreDataCache() {
		return rivalcache;
	}

	public FolderLampIndex getFolderLampIndex() {
		if (folderLampIndex == null) {
			folderLampIndex = new FolderLampIndex();
		}
		return folderLampIndex;
	}
	public boolean canCompareRealRival() {
		return canCompareRealRival(getSelectedBar());
	}
	public boolean canCompareRealRival(Bar bar) {
		return !(bar instanceof SongBar song) || !(scorecache instanceof PrimaryScoreDataCache cache)
				|| cache.usesStandardRule(song.getSongData(), config.getLnmode());
	}
	public boolean canCompareRival() {
		return canCompareRival(getSelectedBar());
	}
	public boolean canCompareRival(Bar bar) {
		if (isVirtualOppositeRuleRivalActive()) {
			if (config == null || !config.isSyncScoring() || !(bar instanceof SongBar song) || !song.existsSong()) {
				return false;
			}
			final VirtualOppositeRuleScoreCache virtualCache = getBoundVirtualRivalCache();
			return virtualCache != null && virtualCache.canCompare(song.getSongData(), config.getLnmode());
		}
		return canCompareRealRival(bar);
	}
	/**
	 * Whether the given bar has a displayable rival comparison for skin numbers/options.
	 * Separate from {@link #canCompareRival(Bar)} (which controls whether rival loading/refresh may run)
	 * so an unplayed opposite-rule virtual rival ({@code rawRival == null}) never renders fake 0 / +diff / active
	 * comparison state, while preserving real 0-point scores ({@code rawRival != null}) and upstream real-rival behavior.
	 */
	public boolean hasDisplayableRivalScore() {
		return hasDisplayableRivalScore(getSelectedBar());
	}
	public boolean hasDisplayableRivalScore(Bar bar) {
		if (rival == null || !canCompareRival(bar)) {
			return false;
		}
		if (isVirtualOppositeRuleRivalActive()) {
			return bar != null && bar.getRivalScore() != null;
		}
		return true;
	}
	public String getRivalDisplayName() {
		if (rival == null) {
			return "";
		}
		if (isVirtualOppositeRuleRivalActive()) {
			if (config == null || !config.isSyncScoring()) {
				return "";
			}
			final VirtualOppositeRuleScoreCache virtualCache = getBoundVirtualRivalCache();
			final Bar selected = getSelectedBar();
			if (selected instanceof SongBar song && song.existsSong()) {
				if (virtualCache == null || !virtualCache.canCompare(song.getSongData(), config.getLnmode())) {
					return "";
				}
				final String label = virtualCache.oppositeRuleLabel(song.getSongData(), config.getLnmode());
				return (label != null && !label.isEmpty()) ? label : virtualCache.activeRivalName();
			}
			if (selected instanceof GradeBar || selected instanceof RandomCourseBar) {
				return "";
			}
			return virtualCache != null ? virtualCache.activeRivalName()
					: (rival.getName() != null ? rival.getName() : "");
		}
		if (!canCompareRival()) {
			return "";
		}
		return rival.getName() != null ? rival.getName() : "";
	}
	public bms.player.beatoraja.play.PrimaryScoringSelection.ScoringInfo getSelectedScoringInfo() {
		return getSelectedBar() instanceof SongBar song && scorecache instanceof PrimaryScoreDataCache cache
				? cache.scoringInfo(song.getSongData(), config.getLnmode()) : null;
	}
	/** Effective primary scoring selection (including fallback reason) for the selected song or course, or null. */
	public bms.player.beatoraja.play.PrimaryScoringSelection getSelectedPrimaryScoringSelection() {
		var selected = getSelectedBar();
		if (selected instanceof SongBar song && song.existsSong()) {
			if (scorecache instanceof PrimaryScoreDataCache cache) {
				return cache.selectionFor(song.getSongData(), config.getLnmode());
			}
			return config != null && config.isLr2Mode()
					? new bms.player.beatoraja.play.PrimaryScoringSelection(
							bms.player.beatoraja.play.SecondaryScoringRule.LR2,
							bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA, "")
					: bms.player.beatoraja.play.PrimaryScoringSelection.standard();
		}
		if (selected instanceof GradeBar gb) {
			if (gb.existsAllSongs()) {
				return bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
						config, gb.getCourseData(), gb.getSongDatas(), config.getLnmode());
			}
			if (config != null && config.isLr2Mode()) {
				return new bms.player.beatoraja.play.PrimaryScoringSelection(
						bms.player.beatoraja.play.SecondaryScoringRule.LR2,
						bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA, "Unsupported chart");
			}
			return bms.player.beatoraja.play.PrimaryScoringSelection.standard();
		}
		if (selected instanceof RandomCourseBar) {
			if (config != null && config.isLr2Mode()) {
				return new bms.player.beatoraja.play.PrimaryScoringSelection(
						bms.player.beatoraja.play.SecondaryScoringRule.LR2,
						bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA, "Single-song play only");
			}
			return bms.player.beatoraja.play.PrimaryScoringSelection.standard();
		}
		return null;
	}

	public String getSelectedPrimaryScoringDetails() {
		var selection = getSelectedPrimaryScoringSelection();
		if (selection == null) return "";
		if (selection.requested() != selection.effective()) {
			return selection.requested().displayName() + " → " + selection.effective().displayName()
					+ (selection.reason().isEmpty() ? "" : " (" + selection.reason() + ")");
		}
		return selection.effective().displayName();
	}

	public String getSelectedScoringRuleSummary() {
		var selection = getSelectedPrimaryScoringSelection();
		if (selection == null) return "";
		if (selection.requested() != selection.effective()) {
			return selection.requested().displayName() + " → " + selection.effective().displayName()
					+ (selection.reason().isEmpty() ? "" : " (" + selection.reason() + ")");
		}
		boolean syncActive = false;
		if (config != null && config.isSyncScoring()
				&& getSelectedBar() instanceof SongBar song && song.existsSong()) {
			if (selection.effective() == bms.player.beatoraja.play.SecondaryScoringRule.LR2) {
				syncActive = true;
			} else if (scorecache instanceof PrimaryScoreDataCache cache) {
				syncActive = cache.isLr2EligibleForSync(song.getSongData(), config.getLnmode());
			}
		}
		return syncActive ? selection.effective().displayName() + " (+ Sync)" : selection.effective().displayName();
	}

	private void clearScoringRuleNotice() {
		if (scoringRuleNotice != null) {
			scoringRuleNotice.stop();
			scoringRuleNotice = null;
		}
	}

	void updateScoringRuleNotice() {
		clearScoringRuleNotice();
		if (main == null || config == null || !config.isLr2Mode()) return;
		var renderer = main.getMessageRenderer();
		if (renderer == null) return;
		var selection = getSelectedPrimaryScoringSelection();
		if (selection != null && selection.requested() != selection.effective()) {
			String text = "LR2 → beatoraja" + (selection.reason().isEmpty() ? "" : ": " + selection.reason());
			scoringRuleNotice = renderer.addMessage(text, Color.CYAN, 1);
		}
	}

	/** Non-playable selections have no scoring rule. */
	public bms.player.beatoraja.play.SecondaryScoringRule getSelectedPrimaryScoringRule(boolean configured) {
		var selected = getSelectedBar();
		if (selected instanceof SongBar song && song.existsSong()) {
			if (!configured && scorecache instanceof PrimaryScoreDataCache cache)
				return cache.effectiveRule(song.getSongData(), config.getLnmode());
			if (configured) {
				var mode = java.util.Arrays.stream(bms.model.Mode.values())
						.filter(value -> value.id == song.getSongData().getMode()).findFirst().orElse(null);
				return config.getPrimaryScoringRule(mode);
			}
			return bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA;
		}
		if (selected instanceof GradeBar gb) {
			if (gb.existsAllSongs()) {
				var selection = bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
						config, gb.getCourseData(), gb.getSongDatas(), config.getLnmode());
				return configured ? selection.requested() : selection.effective();
			}
			return configured && config != null && config.isLr2Mode()
					? bms.player.beatoraja.play.SecondaryScoringRule.LR2
					: bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA;
		}
		return selected instanceof RandomCourseBar
				? bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA : null;
	}

	public void create() {
		if (config != null) {
			selectedPlaySide = config.getActivePlaySide();
		}
		manager.resumeLoading();
		images = new SelectionImages(banners, stagefiles);
		images.start();
		boolean initial = firstCreation;
		firstCreation = false;
		main.getSoundManager().shuffle();

		play = null;
		showNoteGraph = false;
		// 読めなかったときは前の値を残す。スキンは null を想定していない。 / Keep the old value if unreadable; skins expect non-null.
		final PlayerData playerdata = main.getPlayDataAccessor().readPlayerData();
		if (playerdata != null) {
			resource.setPlayerData(playerdata);
		}
		final SongData returnedSong = playedsong;
		final CourseData returnedCourse = playedcourse;
		final VirtualOppositeRuleScoreCache virtualCache = getBoundVirtualRivalCache();
		final boolean virtualActive = isVirtualOppositeRuleRivalActive();
		if (playedsong != null) {
			config.refreshChartScoringPlan(playedsong.getSha256());
			scorecache.update(playedsong, config.getLnmode());
			if (virtualCache != null) {
				if (virtualActive) {
					virtualCache.update(playedsong, config.getLnmode());
				} else {
					virtualCache.clear();
				}
			}
			getFolderLampIndex().onChartScoreChanged(this, playedsong, scorecache.readScoreData(playedsong, config.getLnmode()));
			playedsong = null;
		}
		if (playedcourse != null) {
			SongData[] courseSongs = playedcourse.getSong();
			List<SongData> updatedSongs = new ArrayList<>(courseSongs.length);
			List<ScoreData> updatedScores = new ArrayList<>(courseSongs.length);
			for (SongData sd : courseSongs) {
				config.refreshChartScoringPlan(sd.getSha256());
				scorecache.update(sd, config.getLnmode());
				if (virtualCache != null && virtualActive) {
					virtualCache.update(sd, config.getLnmode());
				}
				updatedSongs.add(sd);
				updatedScores.add(scorecache.readScoreData(sd, config.getLnmode()));
			}
			if (virtualCache != null && !virtualActive) {
				virtualCache.clear();
			}
			getFolderLampIndex().onChartsScoreChanged(this, updatedSongs, updatedScores);
			playedcourse = null;
		}
		boolean contextOrDriftChanged = false;
		if (scorecache instanceof PrimaryScoreDataCache cache) {
			int context = cache.selectionContext();
			if (context != scoringContext) {
				scoringContext = context;
				reconcileVirtualRivalOnContextChange();
				contextOrDriftChanged = true;
			}
			final PlayDataAccessor pda = main != null ? main.getPlayDataAccessor() : null;
			if (pda != null && pda.getPlayerDirectoryPath() != null) {
				final PlayDataAccessor.ScoreHeaderPair liveHdr = pda.captureScoreHeaderPair();
				if (cache.invalidateIfExternallyDrifted(liveHdr)) {
					contextOrDriftChanged = true;
				}
				if (virtualCache != null && virtualCache.invalidateIfExternallyDrifted(liveHdr) && virtualActive) {
					contextOrDriftChanged = true;
				}
			}
		} else if (virtualActive && (config == null || !config.isSyncScoring())) {
			reconcileVirtualRivalOnContextChange();
			contextOrDriftChanged = true;
		}
		if (contextOrDriftChanged) {
			manager.markStructureDirty();
		}

		// Building the initial bars may fire callbacks before the screen is ready.
		preview = null;

		final BMSPlayerInputProcessor input = main.getInputProcessor();
		var bindings = config.getMusicSelectInputConfig(getSelectedPlaySide());
		if (usesSideSelectionInput()) {
			input.rebindMusicSelectInputs(bindings);
			bar.resetSideInput();
		} else {
			input.setKeyboardConfig(bindings.getKeyboardConfig());
			input.setControllerConfig(bindings.getController());
			input.setMidiConfig(bindings.getMidiConfig());
		}
		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.SELECT_BAR_BUILD, initial)) {
			boolean built = (!initial && manager.refreshAfterResult(returnedSong, returnedCourse))
					|| manager.updateBar();
			timing.outcome(built ? StartupDiagnostics.Outcome.OK : StartupDiagnostics.Outcome.FAILED);
		}

		try (var timing = StartupDiagnostics.measure(StartupDiagnostics.Step.SELECT_SKIN_LOAD, initial)) {
			loadSkin(SkinType.MUSIC_SELECT);
			timing.outcome(getSkin() != null ? StartupDiagnostics.Outcome.OK : StartupDiagnostics.Outcome.FAILED);
		}
		updateScoringRuleNotice();
	}

	public void prepare() {
		preview = main.enterSongPreview();
		preview.setDefault(getSound(SELECT));
		preview.start(null);
	}

	public void render() {
		if (scorecache instanceof PrimaryScoreDataCache cache) {
			int context = cache.selectionContext();
			if (context != scoringContext) {
				scoringContext = context;
				reconcileVirtualRivalOnContextChange();
				manager.markStructureDirty();
				manager.updateBar();
				updateScoringRuleNotice();
			}
		} else if (isVirtualOppositeRuleRivalActive() && (config == null || !config.isSyncScoring())) {
			reconcileVirtualRivalOnContextChange();
			manager.markStructureDirty();
			manager.updateBar();
			updateScoringRuleNotice();
		}
		manager.updateIRTables();
		manager.applyLoadedScoreOrder();
		if (images != null && manager.currentsongs != null) {
			if (imageBars != manager.currentsongs || imageIndex != manager.selectedindex) {
				imageBars = manager.currentsongs;
				imageIndex = manager.selectedindex;
				images.request(imageBars, imageIndex);
			}
			if (images.takeChange()) loadSelectedSongImages();
		}
		final Bar current = manager.getSelected();
        if(timer.getNowTime() > getSkin().getInput()){
        	timer.switchTimer(TIMER_STARTINPUT, true);
        }
		if(timer.getNowTime(TIMER_SONGBAR_CHANGE) < 0) {
			timer.setTimerOn(TIMER_SONGBAR_CHANGE);
		}
		// draw song information
		resource.setSongdata(current instanceof SongBar ? ((SongBar) current).getSongData() : null);
		resource.setCourseData(current instanceof GradeBar ? ((GradeBar) current).getCourseData() : null);

		preview.selectionChanged(play == null ? resource.getSongdata() : null);

		if (graphLoader != null && (play != null || graphLoader.song != resource.getSongdata())) {
			stopGraphLoader();
			showNoteGraph = false;
		}
		// read bms information
		if (timer.getNowTime() > timer.getTimer(TIMER_SONGBAR_CHANGE) + notesGraphDuration && !showNoteGraph && play == null) {
			if (current instanceof SongBar && ((SongBar) current).existsSong()) {
				graphLoader = new SelectionGraphLoader(resource.getSongdata(), resource, config.getLnmode());
				graphLoader.start();
			}
			showNoteGraph = true;
		}
		// get ir ranking
		if (currentRankingDuration != -1 && timer.getNowTime() > timer.getTimer(TIMER_SONGBAR_CHANGE) + currentRankingDuration) {
			currentRankingDuration = -1;
			if (current instanceof SongBar && ((SongBar) current).existsSong() && play == null) {
				SongData song = ((SongBar) current).getSongData();
				RankingData irc = main.getRankingDataCache().get(song, config.getLnmode());
				if(irc == null) {
					irc = new RankingData();
					main.getRankingDataCache().put(song, config.getLnmode(), irc);
				}
				irc.load(this, song);
	            currentir = irc;
			}				
			if (current instanceof GradeBar gb && gb.existsAllSongs() && play == null) {
				if (bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
						config, gb.getCourseData(), gb.getSongDatas(), config.getLnmode()).isStandard()) {
					CourseData course = gb.getCourseData();
					RankingData irc = main.getRankingDataCache().get(course, config.getLnmode());
					if(irc == null) {
						irc = new RankingData();
						main.getRankingDataCache().put(course, config.getLnmode(), irc);
					}
					irc.load(this, course);
					currentir = irc;
				} else {
					currentir = null;
				}
			}				
		}
		final int irstate = currentir != null ? currentir.getState() : -1;
		timer.switchTimer(TIMER_IR_CONNECT_BEGIN, irstate == RankingData.ACCESS);
		timer.switchTimer(TIMER_IR_CONNECT_SUCCESS, irstate == RankingData.FINISH);
		timer.switchTimer(TIMER_IR_CONNECT_FAIL, irstate == RankingData.FAIL);

		if (play != null) {
			if (isAnyModSelectModeActive()) {
				// Defense-in-depth (#delivery #1490): never fall through to readChart / DOWNLOAD_SONG /
				// readCourse / AUTOPLAY folder while a mod select or filtered-browse session owns selection.
				play = null;
			} else if (current instanceof SongBar) {
				SongData song = ((SongBar) current).getSongData();
				if (((SongBar) current).existsSong()) {
					readChart(song, current);					
				} else {
					execute(MusicSelectCommand.DOWNLOAD_SONG);
				}
			} else if (current instanceof ExecutableBar) {
				readChart(((ExecutableBar) current).getSongData(), current);					
			}else if (current instanceof GradeBar) {
				if (play.mode == BMSPlayerMode.Mode.PRACTICE) {
					play = BMSPlayerMode.PLAY;
				}
				readCourse(play);
			} else if (current instanceof RandomCourseBar) {
				if (play.mode == BMSPlayerMode.Mode.PRACTICE) {
					play = BMSPlayerMode.PLAY;
				}
				readRandomCourse(play);
			} else if (current instanceof DirectoryBar) {
				if(play.mode == BMSPlayerMode.Mode.AUTOPLAY) {
					final Path[] paths = Stream.of(((DirectoryBar) current).getChildren())
						.filter(bar -> (bar instanceof SongBar && ((SongBar) bar).getSongData() != null && ((SongBar) bar).getSongData().getPath() != null))
						.map(bar -> Paths.get(((SongBar) bar).getSongData().getPath())).toArray(Path[]::new);
					if(paths.length > 0) {
						resource.clear();
						resource.setPlaySide(getSelectedPlaySide());
						resource.setAutoPlaySongs(paths, false);
						if(resource.nextSong()) {
							main.changeState(MainStateType.DECIDE);
						}
					}
				}
			}
			play = null;
		}
	}

	public void input() {
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (!getSkin().isTextInputActive()
				&& input.isActivated(KeyboardShortcut.SWITCH_PLAY_SIDE)) {
			setSelectedPlaySide(getSelectedPlaySide().other());
			if (usesSideSelectionInput()) {
				input.rebindMusicSelectInputs(config.getMusicSelectInputConfig(getSelectedPlaySide()));
				bar.resetSideInput();
				return;
			}
		}

		if (!getSkin().isTextInputActive() && (input.getKeyBoardInputProcesseor().consumeShortcut(KeyboardShortcut.KEY_CONFIG)
				|| input.isControlKeyPressed(ControlKeys.NUM6, MASK_CTRL))) {
			main.changeState(MainStateType.CONFIG);
			return;
		} else if (input.isActivated(KeyboardShortcut.OPEN_SKIN_CONFIGURATION)) {
			main.changeState(MainStateType.SKINCONFIG);
			return;
		}

		musicinput.input();
	}

	private boolean usesSideSelectionInput() {
		return config != null && config.getMusicselectinput() == 0;
	}

	public void shutdown() {
		if (preview != null) {
			preview.leave();
		}
		stopLoading(true);
		clearScoringRuleNotice();
		if (folderLampIndex != null) {
			folderLampIndex.persist(this);
		}
	}

	private void stopLoading(boolean recreatePools) {
		if (manager != null) {
			manager.suspendLoading();
		}
		stopGraphLoader();
		if (images != null) {
			images.closeWindow();
			images = null;
			imageBars = null;
			if (recreatePools) {
				banners = new PixmapResourcePool(resource.getConfig().getBannerPixmapGen());
				stagefiles = new PixmapResourcePool(resource.getConfig().getStagefilePixmapGen());
			} else {
				// SelectionImages.run() finally block owns disposal of the active pools on closeWindow().
				banners = null;
				stagefiles = null;
			}
		}
	}

	public void search(String text) {
		TextInputDiagnostics.search("search-received", text, -1, false);
		if (text == null || text.isBlank()) {
			TextInputDiagnostics.search("search-skipped-blank", text, 0, false);
			return;
		}
		SearchWordBar swb = new SearchWordBar(this, text);
		int matches = swb.getChildren().length;
		TextInputDiagnostics.search("search-results", text, matches, false);
		if (matches > 0) {
			manager.addSearch(swb);
			TextInputDiagnostics.search("search-bar-added", text, matches, false);
			manager.updateBar(null);
			manager.setSelected(swb);
			if (TextInputDiagnostics.isEnabled()) TextInputDiagnostics.search("search-bar-selected", text, matches, manager.getSelected() == swb);
		}
	}
	
	public boolean isModSelectBarSessionActive() {
		return main != null && main.getModRuntime() != null && main.getModRuntime().isSelectBarSessionActive();
	}

	public boolean isModSelectFilterSessionActive() {
		return main != null && main.getModRuntime() != null && main.getModRuntime().isSelectFilterSessionActive();
	}

	public boolean isAnyModSelectModeActive() {
		return isModSelectBarSessionActive() || isModSelectFilterSessionActive();
	}

	boolean dispatchModSelectConfirm(Bar bar) {
		if (isModSelectBarSessionActive()) {
			return main.getModRuntime().dispatchSelectConfirm(bar);
		}
		if (isModSelectFilterSessionActive()) {
			final bms.player.beatoraja.mod.ModSelectFilter filter = main.getModRuntime().getActiveSelectFilter();
			if (filter == null) {
				return false;
			}
			if (bar instanceof bms.player.beatoraja.mod.ModSelectBarHandler.ModActionBar) {
				return true;
			}
			if (bar instanceof DirectoryBar) {
				return false; // Let MusicSelector open the directory normally so BarManager filters its children!
			}
			if (bar instanceof SongBar sb) {
				if (sb.existsSong() && sb.getSongData() != null && filter.acceptSong(sb.getSongData())) {
					filter.onPickSong(sb.getSongData());
				} else if (main.getMessageRenderer() != null) {
					main.getMessageRenderer().addMessage("This chart is not eligible in the current session", 2500, Color.ORANGE, 0);
				}
				return true;
			}
			return true; // Never start normal play or download on non-directory bars while filtering.
		}
		return false;
	}

	boolean dispatchModSelectSecondary(Bar bar, BMSPlayerMode mode) {
		if (isModSelectBarSessionActive()) {
			return main.getModRuntime().dispatchSelectSecondary(bar, mode);
		}
		if (isModSelectFilterSessionActive()) {
			final bms.player.beatoraja.mod.ModSelectFilter filter = main.getModRuntime().getActiveSelectFilter();
			return filter == null || filter.onSecondaryAction(bar, mode);
		}
		return false;
	}

	boolean dispatchModSelectBack() {
		if (isModSelectBarSessionActive()) {
			return main.getModRuntime().dispatchSelectBack();
		}
		if (isModSelectFilterSessionActive()) {
			if (manager != null && manager.getDirectory().size > 0) {
				return false; // Let MusicSelector / BarManager walk up the real directory tree!
			}
			final bms.player.beatoraja.mod.ModSelectFilter filter = main.getModRuntime().getActiveSelectFilter();
			return filter != null && filter.onBackAtRoot();
		}
		return false;
	}

	boolean dispatchModSelectEscape() {
		return isAnyModSelectModeActive() && main.getModRuntime().dispatchSelectEscape();
	}

	void notifyModSelectCursorMoved(Bar bar) {
		if (isModSelectBarSessionActive()) {
			main.getModRuntime().dispatchSelectSelectionChanged(bar);
		}
	}

	public void select(Bar current) {
		if (dispatchModSelectConfirm(current)) {
			play = null;
			return;
		}
		if (current instanceof DirectoryBar dirbar) {
			if (manager.updateBar(dirbar)) {
				play(FOLDER_OPEN);
			}
			execute(MusicSelectCommand.RESET_REPLAY);
		} else {
			play = BMSPlayerMode.PLAY;
		}
	}

	public int getSelectedReplay() {
		return  selectedreplay;
	}

	public void setSelectedReplay(int index) {
		selectedreplay = index;
	}

	public void execute(MusicSelectCommand command) {
		command.function.accept(this);
	}

	private void readChart(SongData song, Bar current) {
		resource.clear();
		resource.setPlaySide(getSelectedPlaySide());
		if (resource.setBMSFile(Paths.get(song.getPath()), play)) {
			// TODO 表名、フォルダ名をPlayerResource上でも重複実施している
			final Queue<DirectoryBar> dir = manager.getDirectory();
			if(dir.size > 0 && !(dir.last() instanceof SameFolderBar)) {
				if (dir.last() instanceof TableLookupBar.TableEntryFolderBar tefb) {
					resource.setTablename(tefb.getTableName());
					resource.setTablelevel(tefb.getTableLevel());
				} else {
					Array<String> urls = new Array<String>(resource.getConfig().getTableURL());

					boolean isdtable = false;
					for (DirectoryBar bar : dir) {
						if (bar instanceof TableBar) {
							String currenturl = ((TableBar) bar).getUrl();
							if (currenturl != null && urls.contains(currenturl, false)) {
								isdtable = true;
								resource.setTablename(bar.getTitle());
							}
						}
						if (bar instanceof HashBar && isdtable) {
							resource.setTablelevel(bar.getTitle());
							break;
						}
					}
				}
			}
			
			if(main.getPrimaryIRStatus() != null && currentir == null) {
				currentir = new RankingData();
				main.getRankingDataCache().put(song, config.getLnmode(), currentir);
			}
			resource.setRankingData(currentir);
			ScoreData rival = isVirtualOppositeRuleRivalActive() ? null : current.getRivalScore();
			resource.setRivalScoreData(rival);
			final var effectiveRule = scorecache instanceof PrimaryScoreDataCache cache
					? cache.effectiveRule(song, config.getLnmode())
					: bms.player.beatoraja.play.PrimaryScoringSelection.preview(config, resource.getBMSModel()).effective();
			if (play.mode == BMSPlayerMode.Mode.REPLAY) {
				resource.setRequestedReplayRule(effectiveRule);
				// Missing, removed-rule, or corrupt/empty replays are rejected before DECIDE so they never
				// fall through into PLAY or write scores.
				final var loaded = main.getPlayDataAccessor().inspectReplayData(
						resource.getBMSModel(), config.getLnmode(), play.id, effectiveRule);
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.unsupportedReplayMessage(loaded.unsupportedRule());
					Logger.getGlobal().warning(message + " : " + song.getPath());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return;
				}
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.INVALID) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.invalidReplayMessage();
					Logger.getGlobal().warning(message + " : " + song.getPath());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return;
				}
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.MISSING) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.missingReplayMessage();
					Logger.getGlobal().warning(message + " : " + song.getPath());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return;
				}
			}
			ReplayData chartOption = null;
			ReplayData replay;
			switch(ChartReplicationMode.get(config.getChartReplicationMode())) {
			// TODO 通常オプションもここに入れて渡す？
				case NONE -> {}
				case RIVALCHART -> {
					if(rival != null) {
						chartOption = new ReplayData();
						chartOption.randomoption = rival.getOption() % 10;
						chartOption.randomoption2 = (rival.getOption() / 10) % 10;
						chartOption.doubleoption = rival.getOption() / 100;
						chartOption.randomoptionseed = rival.getSeed() % (65536 * 256);
						chartOption.randomoption2seed = rival.getSeed() / (65536 * 256);
	//					chartOption.rand = rival.getRandom();
					}
				}
				case RIVALOPTION -> {
					if(rival != null) {
						chartOption = new ReplayData();
						chartOption.randomoption = rival.getOption() % 10;
						chartOption.randomoption2 = (rival.getOption() / 10) % 10;
						chartOption.doubleoption = rival.getOption() / 100;
					}
				}
				case REPLAYCHART -> {
					replay = main.getPlayDataAccessor().readReplayData(resource.getBMSModel(), config.getLnmode(), play.id, effectiveRule);
					if (replay != null) {
						chartOption = new ReplayData();
						chartOption.randomoption = replay.randomoption;
						chartOption.randomoptionseed = replay.randomoptionseed;
						chartOption.randomoption2 = replay.randomoption2;
						chartOption.randomoption2seed = replay.randomoption2seed;
						chartOption.randomAlgorithm = replay.randomAlgorithm;
						chartOption.doubleoption = replay.doubleoption;
						KeyModeConvert.Setting.fromReplay(replay, KeyModeConvert.Setting.NONE).writeTo(chartOption);
						chartOption.rand = replay.rand;
						chartOption.arrangementMode = replay.arrangementMode;
						chartOption.arrangementModes = ReplayData.copyArrangementModes(replay.arrangementModes);
						chartOption.fixedLanePattern = ReplayData.copyLanePattern(replay.fixedLanePattern);
						chartOption.fixedLaneIncludeScratch = replay.fixedLaneIncludeScratch;
					}
				}
				case REPLAYOPTION -> {
					replay = main.getPlayDataAccessor().readReplayData(resource.getBMSModel(), config.getLnmode(), play.id, effectiveRule);
					if (replay != null) {
						chartOption = new ReplayData();
						chartOption.randomoption = replay.randomoption;
						chartOption.randomoption2 = replay.randomoption2;
						chartOption.doubleoption = replay.doubleoption;
						KeyModeConvert.Setting.fromReplay(replay, KeyModeConvert.Setting.NONE).writeTo(chartOption);
					}
				}
			}
			resource.setChartOption(chartOption);
			
			playedsong = song;
			if (manager != null) {
				manager.stopLoader();
			}
			clearScoringRuleNotice();
			main.changeState(MainStateType.DECIDE);
		} else {
			main.getMessageRenderer().addMessage("Failed to loading BMS : Song not found, or Song has error", 1200, Color.RED, 1);
		}
	}
	
	private void readCourse(BMSPlayerMode mode) {
		final GradeBar gradeBar = (GradeBar) manager.getSelected();
		if (!gradeBar.existsAllSongs()) {
			Logger.getGlobal().info("段位の楽曲が揃っていません");
			return;
		}

		final CourseLoadStatus status = _readCourse(mode, gradeBar);
		if (status == CourseLoadStatus.FAILED) {
			main.getMessageRenderer().addMessage("Failed to loading Course : Some of songs not found", 1200, Color.RED, 1);
			Logger.getGlobal().info("段位の楽曲が揃っていません");
		}
	}

	private enum CourseLoadStatus {
		STARTED,
		REJECTED_REPLAY,
		FAILED
	}

	private void readRandomCourse(BMSPlayerMode mode) {
		final RandomCourseBar randomCourseBar = (RandomCourseBar) manager.getSelected();
		if (!randomCourseBar.existsAllSongs()) {
			Logger.getGlobal().info("ランダムコースの楽曲が揃っていません");
			return;
		}

		randomCourseBar.getCourseData().lotterySongDatas(main);
		final GradeBar gradeBar = new GradeBar(randomCourseBar.getCourseData().createCourseData());
		if (!gradeBar.existsAllSongs()) {
			main.getMessageRenderer().addMessage("Failed to loading Random Course : Some of songs not found", 1200, Color.RED, 1);
			Logger.getGlobal().info("ランダムコースの楽曲が揃っていません");
			return;
		}

		final CourseLoadStatus status = _readCourse(mode, gradeBar);
		if (status == CourseLoadStatus.STARTED) {
			manager.addRandomCourse(gradeBar, manager.getDirectoryString());
			manager.updateBar();
			manager.setSelected(gradeBar);
		} else if (status == CourseLoadStatus.FAILED) {
			main.getMessageRenderer().addMessage("Failed to loading Random Course : Some of songs not found", 1200, Color.RED, 1);
			Logger.getGlobal().info("ランダムコースの楽曲が揃っていません");
		}
	}

	static int effectiveCourseLnMode(CourseData.CourseDataConstraint[] constraints, int fallbackLnMode) {
		int lnmode = fallbackLnMode;
		if (constraints != null) {
			for (CourseData.CourseDataConstraint c : constraints) {
				if (c == null) continue;
				switch (c) {
					case LN -> lnmode = 0;
					case CN -> lnmode = 1;
					case HCN -> lnmode = 2;
					default -> {}
				}
			}
		}
		return lnmode;
	}

	private CourseLoadStatus _readCourse(BMSPlayerMode mode, GradeBar gradeBar) {
		resource.clear();
		resource.setPlaySide(getSelectedPlaySide());
		final SongData[] songs = gradeBar.getSongDatas();
		final Path[] files = Stream.of(songs).map(song -> Paths.get(song.getPath())).toArray(Path[]::new);
		if (resource.setCourseBMSFiles(files)) {
			int random = config.getRandom(), random2 = config.getRandom2();
			int doubleOption = config.getDoubleoption(), lnmode = config.getLnmode();
			final CourseData.CourseDataConstraint[] constraints = gradeBar.getCourseData().getConstraint();
			final int courseLnMode = effectiveCourseLnMode(constraints, lnmode);
			final var courseRule = bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
					config, gradeBar.getCourseData(), resource.getCourseBMSModels(), courseLnMode).effective();
			if (mode.mode == BMSPlayerMode.Mode.REPLAY) {
				final var loaded = main.getPlayDataAccessor().inspectReplayData(
						resource.getCourseBMSModels(), courseLnMode, mode.id,
						constraints, courseRule);
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.UNSUPPORTED_RULE) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.unsupportedReplayMessage(loaded.unsupportedRule());
					Logger.getGlobal().warning(message + " : course " + gradeBar.getTitle());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return CourseLoadStatus.REJECTED_REPLAY;
				}
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.INVALID) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.invalidReplayMessage();
					Logger.getGlobal().warning(message + " : course " + gradeBar.getTitle());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return CourseLoadStatus.REJECTED_REPLAY;
				}
				if (loaded.status() == PlayDataAccessor.ReplayLoadStatus.MISSING) {
					final String message = bms.player.beatoraja.play.PrimaryScoringSelection.missingReplayMessage();
					Logger.getGlobal().warning(message + " : course " + gradeBar.getTitle());
					if (main.getMessageRenderer() != null) {
						main.getMessageRenderer().addMessage(message, 3000, Color.ORANGE, 1);
					}
					return CourseLoadStatus.REJECTED_REPLAY;
				}
				config.setLnmode(courseLnMode);
			}
			if (mode.mode == BMSPlayerMode.Mode.PLAY || mode.mode == BMSPlayerMode.Mode.AUTOPLAY) {
				for (CourseData.CourseDataConstraint constraint : constraints) {
					switch (constraint) {
						case CLASS -> {
							config.setRandom(0);
							config.setRandom2(0);
							config.setDoubleoption(0);
						}
						case MIRROR -> {
							if (config.getRandom() == 1) {
								config.setRandom2(1);
								config.setDoubleoption(1);
							} else {
								config.setRandom(0);
								config.setRandom2(0);
								config.setDoubleoption(0);
							}
						}
						case RANDOM -> {
							if (config.getRandom() > 5) {
								config.setRandom(0);
							}
							if (config.getRandom2() > 5) {
								config.setRandom2(0);
							}
						}
						case LN -> config.setLnmode(0);
						case CN -> config.setLnmode(1);
						case HCN -> config.setLnmode(2);
						default -> {}
					}
				}
			}
			// The first chart is decoded again with the course options. It may no longer be readable.
			if (!resource.setBMSFile(files[0], mode)) {
				config.setRandom(random);
				config.setRandom2(random2);
				config.setDoubleoption(doubleOption);
				config.setLnmode(lnmode);
				resource.clear();
				return CourseLoadStatus.FAILED;
			}
			gradeBar.getCourseData().setSong(resource.getCourseBMSModels());
			resource.setCourseData(gradeBar.getCourseData());
			resource.setRequestedReplayRule(courseRule);
			playedcourse = gradeBar.getCourseData();

			if (courseRule == bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA) {
				if (main.getPrimaryIRStatus() != null && currentir == null) {
					currentir = new RankingData();
					main.getRankingDataCache().put(gradeBar.getCourseData(), config.getLnmode(), currentir);
				}

				RankingData songrank = main.getRankingDataCache().get(songs[0], config.getLnmode());
				if (main.getPrimaryIRStatus() != null && songrank == null) {
					songrank = new RankingData();
					main.getRankingDataCache().put(songs[0], config.getLnmode(), songrank);
				}
				resource.setRankingData(songrank);
			} else {
				currentir = null;
				resource.setRankingData(null);
			}
			resource.setRivalScoreData(null);
			resource.setChartOption(null);

			if (manager != null) {
				manager.stopLoader();
			}
			clearScoringRuleNotice();
			main.changeState(MainStateType.DECIDE);
			return CourseLoadStatus.STARTED;
		}
		return CourseLoadStatus.FAILED;
	}

	public int getSort() {
		return config.getSort();
	}

	public void setSort(int sort) {
		config.setSort(sort);
		config.setSortid(BarSorter.defaultSorter[sort].name());
	}

	public void dispose() {
		if (preview != null) {
			preview.leave();
		}
		stopLoading(false);
		clearScoringRuleNotice();
		if (folderLampIndex != null) {
			folderLampIndex.persist(this);
		}
		manager.dispose();
		super.dispose();
		bar.dispose();
		if (banners != null) {
			banners.dispose();
		}
		if (stagefiles != null) {
			stagefiles.dispose();
		}
	}

	/** LR2スキンのパネル数(1 - 7) */
	public static final int PANEL_COUNT = 7;

	@Override
	public int getPanelState() {
		return panelstate;
	}

	/**
	 * クリック(LR2スキンの BUTTON 1 - 7)で開いたパネル。0 なら開いていない。
	 * キー操作で開くパネルと違い、閉じる操作をするまで開いたままになる。
	 */
	public int getClickPanel() {
		return clickPanel;
	}

	/**
	 * パネルをクリック操作で開く。別のパネルが開いていれば切り替える
	 */
	public void openPanel(int panel) {
		if (panel < 1 || panel > PANEL_COUNT || clickPanel == panel) {
			return;
		}
		clickPanel = panel;
		setPanelState(panel);
		play(OPTION_OPEN);
	}

	/**
	 * クリック操作で開いたパネルを閉じる
	 */
	public void closePanel() {
		if (clickPanel == 0) {
			return;
		}
		clickPanel = 0;
		setPanelState(0);
		play(OPTION_CLOSE);
	}

	/**
	 * キー操作でパネルを開くとき、クリックで開いたパネルを音を鳴らさずに解除する
	 */
	void releaseClickPanel() {
		clickPanel = 0;
	}

	/**
	 * パネルの外をクリックしたら閉じる。パネル内の画像(パネルの表示タイマーで描画中のもの)の上なら閉じない
	 */
	@Override
	public void mousePressedOutside(int button, int x, int y) {
		if (clickPanel == 0) {
			return;
		}
		final var skin = getSkin();
		if (button == 0 && skin != null && skin.containsObjectWithTimer(TIMER_PANEL1_ON + clickPanel - 1, x, y)) {
			return;
		}
		closePanel();
	}

	public void setPanelState(int panelstate) {
		if (this.panelstate != panelstate) {
			if (this.panelstate != 0) {
				timer.setTimerOn(TIMER_PANEL1_OFF + this.panelstate - 1);
				timer.setTimerOff(TIMER_PANEL1_ON + this.panelstate - 1);
			}
			if (panelstate != 0) {
				timer.setTimerOn(TIMER_PANEL1_ON + panelstate - 1);
				timer.setTimerOff(TIMER_PANEL1_OFF + panelstate - 1);
			}
		}
		this.panelstate = panelstate;
	}

	public SongDatabaseAccessor getSongDatabase() {
		return songdb;
	}

	public boolean existsConstraint(CourseData.CourseDataConstraint constraint) {
		CourseData.CourseDataConstraint[] cons;
		if ((manager.getSelected() instanceof GradeBar)) {
			cons = ((GradeBar) manager.getSelected()).getCourseData().getConstraint();
		} else if (manager.getSelected() instanceof RandomCourseBar) {
			cons = ((RandomCourseBar) manager.getSelected()).getCourseData().getConstraint();
		} else {
			return false;
		}

		for (CourseData.CourseDataConstraint con : cons) {
			if(con == constraint) {
				return true;
			}
		}
		return false;
	}

	public Bar getSelectedBar() {
		return manager.getSelected();
	}

	public BarRenderer getBarRender() {
		return bar;
	}

	public BarManager getBarManager() {
		return manager;
	}

	public PixmapResourcePool getBannerResource() {
		return banners;
	}
	public PixmapResourcePool getStagefileResource() {
		return stagefiles;
	}

	private void stopGraphLoader() {
		if (graphLoader != null) {
			graphLoader.cancelLoad();
			graphLoader = null;
		}
	}

	public void selectedBarMoved() {
		stopGraphLoader();
		execute(MusicSelectCommand.RESET_REPLAY);
		loadSelectedSongImages();
		updateScoringRuleNotice();

		timer.setTimerOn(TIMER_SONGBAR_CHANGE);
		if (preview != null) {
			preview.selectionChanged(play == null && manager.getSelected() instanceof SongBar song
					? song.getSongData() : null);
		}
		showNoteGraph = false;

		final Bar current = manager.getSelected();
		if (main != null && main.getModRuntime() != null && main.getModRuntime().hasEnabledMods()) {
			main.getModRuntime().dispatchSelectBarChanged(
					current, current instanceof SongBar sb ? sb.getSongData() : null);
		}
		if(main.getPrimaryIRStatus() != null) {
			if(current instanceof SongBar && ((SongBar) current).existsSong()) {
				currentir = main.getRankingDataCache().get(((SongBar) current).getSongData(), config.getLnmode());
				currentRankingDuration = (currentir != null ? Math.max(rankingReloadDuration - (System.currentTimeMillis() - currentir.getLastUpdateTime()) ,0) : 0) + rankingDuration;
			} else if(current instanceof GradeBar gb && gb.existsAllSongs()
					&& bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
							config, gb.getCourseData(), gb.getSongDatas(), config.getLnmode()).isStandard()) {
				currentir = main.getRankingDataCache().get(gb.getCourseData(), config.getLnmode());
				currentRankingDuration = (currentir != null ? Math.max(rankingReloadDuration - (System.currentTimeMillis() - currentir.getLastUpdateTime()) ,0) : 0) + rankingDuration;
			} else {
				currentir = null;
				currentRankingDuration = -1;			
			}
		} else {
			currentir = null;
			currentRankingDuration = -1;			
		}
	}

	public void loadSelectedSongImages() {
		if (images == null) return;
		synchronized (images) {
			uploadSelectedImages();
		}
	}

	private void uploadSelectedImages() {
		final Bar current = manager.getSelected();
		com.badlogic.gdx.graphics.Pixmap banner = current instanceof SongBar sb ? sb.getBanner() : null;
		com.badlogic.gdx.graphics.Pixmap stagefile = current instanceof SongBar sb ? sb.getStagefile() : null;
		resource.getBMSResource().setBanner(banner != null && !banner.isDisposed() ? banner : null);
		resource.getBMSResource().setStagefile(stagefile != null && !stagefile.isDisposed() ? stagefile : null);
	}

	public void selectSong(BMSPlayerMode mode) {
		if (isAnyModSelectModeActive()) {
			final Bar current = manager != null ? manager.getSelected() : null;
			if (mode == BMSPlayerMode.PLAY) {
				if (!dispatchModSelectConfirm(current) && current instanceof DirectoryBar dirbar) {
					if (manager != null && manager.updateBar(dirbar)) {
						play(FOLDER_OPEN);
					}
					execute(MusicSelectCommand.RESET_REPLAY);
				}
			} else {
				dispatchModSelectSecondary(current, mode);
			}
			// Never queue normal play/download while a mod select or filtered-browse session is active (#1494).
			play = null;
			return;
		}
		play = mode;
		if (mode != null && preview != null) preview.selectionChanged(null);
	}

    public PlayConfig getSelectedBarPlayConfig() {
        return getSelectedBarPlayConfig(0);
    }

    public PlayConfig getSelectedBarPlayConfig(int side) {
		Bar current = manager.getSelected();
		PlayConfig pc = null;
		if (current instanceof SongBar song && song.existsSong()) {
			pc = selectedDisplayConfig(song.getSongData().getMode(), side);
		} else if(current instanceof GradeBar grade && grade.existsAllSongs()) {
			for(SongData song : grade.getSongDatas()) {
				PlayConfig pc2 = selectedDisplayConfig(song.getMode(), side);
				if(pc == null) {
					pc = pc2;
				}
				if(pc != pc2) {
					pc = null;
					break;
				}
			}
		} else {
			pc = selectedDisplayConfig(config.getMode() != null ? config.getMode().id : bms.model.Mode.BEAT_7K.id, side);
		}
		return pc;
	}
	
    private PlayConfig selectedDisplayConfig(int modeId, int side) {
        var profile = main.getPlayerConfig();
        if (KeyModeConvert.get(profile.getKeyModeConvert())
                == KeyModeConvert.BATTLE) {
            for (bms.model.Mode source : bms.model.Mode.values()) {
                if (source.id != modeId) continue;
                var target = KeyModeConvert.BATTLE.target(source);
                if (target != null) {
                    var config = profile.getPlayConfig(target);
                    return side == 1 ? config.getBattle2PPlayconfig() : config.getPlayconfig();
                }
            }
        }
        return profile.getPlayConfig(modeId).getPlayconfig();
    }

	public RankingData getCurrentRankingData() {
		return currentir;
	}
	
	public long getCurrentRankingDuration() {
		return currentRankingDuration;
	}
	
	public int getRankingOffset() {
		return rankingOffset;
	}
	
	public float getRankingPosition() {
		final int rankingMax = currentir != null ? Math.max(1, currentir.getTotalPlayer()) : 1;
		return (float)rankingOffset / rankingMax;		
	}
	
	public void setRankingPosition(float value) {
		if (value >= 0 && value < 1) {
			final int rankingMax = currentir != null ? Math.max(1, currentir.getTotalPlayer()) : 1;
			rankingOffset = (int) (rankingMax * value);
		}
	}

	public enum ChartReplicationMode {
		NONE, RIVALCHART, RIVALOPTION, REPLAYCHART, REPLAYOPTION;
		
		public static final ChartReplicationMode[] allMode = {NONE, RIVALCHART, RIVALOPTION};
		
		public static ChartReplicationMode get(String name) {
			for(ChartReplicationMode mode : allMode) {
				if(mode.name().equals(name)) {
					return mode;
				}
			}
			return NONE;
		}
		
	}
}
