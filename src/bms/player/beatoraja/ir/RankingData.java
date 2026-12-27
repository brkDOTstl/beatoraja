package bms.player.beatoraja.ir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import bms.player.beatoraja.*;
import bms.player.beatoraja.MainController.IRStatus;
import bms.player.beatoraja.song.SongData;

/**
 * IRのランキングデータ
 *
 * @author exch
 */
public class RankingData {
	/**
	 * 選択されている楽曲の現在のIR順位
	 */
	private int irrank;
	/**
	 * 選択されている楽曲の以前のIR順位
	 */
	private int prevrank;
	/**
	 * 選択されている楽曲のローカルスコアでの想定IR順位
	 */	
	private int localrank;

	/**
	 * IR総プレイ数
	 */
	private int irtotal;
	/**
	 * 各クリアランプ総数
	 */
	private int[] lamps = new int[11];
	/**
	 * 全スコアデータ
	 */
	private IRScoreData[] scores;
	/**
	 * 各スコアデータの順位
	 */
	private int[] scorerankings;
	/**
	 * 各プレイヤーのタイプ
	 */
	private int[] playertypes;
	public static final int PLAYER_NONE = 0;
	public static final int PLAYER_YOU = 1;
	public static final int PLAYER_RIVAL = 2;

	/**
	 * IRアクセス状態
	 */
	private volatile int state = NONE;
	public static final int NONE = 0;
	public static final int ACCESS = 1;
	public static final int FINISH = 2;
	public static final int FAIL = 3;
	
	/**
	 * 最終更新時間
	 */
	private volatile long lastUpdateTime;
	/**
	 * Offline local ranking flag (true only when populated via {@link #updateLocalScores}).
	 */
	private volatile boolean localOnly;

	public static final class LocalRankingEntry {
		public final String id;
		public final String displayName;
		public final int playerType;
		public final ScoreData score;

		public LocalRankingEntry(String id, String displayName, int playerType, ScoreData score) {
			this.id = id;
			this.displayName = displayName;
			this.playerType = playerType;
			this.score = score;
		}
	}

	private record LocalRankedRow(IRScoreData score, int playerType) {
	}
	
	public void load(final MainState mainstate, Object song) {
		load(mainstate, song, mainstate.getScoreDataProperty().getScoreData());
	}

	public void load(final MainState mainstate, Object song, ScoreData localScore) {
		if(!(song instanceof SongData || song instanceof CourseData)) {
			return;
		}
		final IRStatus primary = mainstate != null && mainstate.main != null ? mainstate.main.getPrimaryIRStatus() : null;
		if (primary == null || primary.connection == null) {
			state = FAIL;
			lastUpdateTime = System.currentTimeMillis();
			return;
		}
		state = ACCESS;
		Thread irprocess = new Thread(() -> {
			try {
				loadScores(mainstate, primary, song, localScore);
			} catch (RuntimeException | LinkageError e) {
				// 例外で ACCESS のまま残すと、取得を待つ側が終わらない。 / Staying in ACCESS would keep the waiting side waiting forever.
				Logger.getGlobal().warning("IRからのスコア取得失敗 : " + e);
				state = FAIL;
				lastUpdateTime = System.currentTimeMillis();
			}
		});
		irprocess.start();

	}

	private void loadScores(MainState mainstate, IRStatus primary, Object song, ScoreData localScore) {
		IRResponse<IRScoreData[]> response = null;
		if(song instanceof SongData) {
			response = primary.connection.getPlayData(null, new IRChartData((SongData) song));
		} else if(song instanceof CourseData) {
			response = primary.connection.getCoursePlayData(null, new IRCourseData((CourseData) song, mainstate.main.getPlayerConfig().getLnmode()));
		}
		if(response != null && response.isSucceeded()) {
			updateScore(primary.player, mainstate.main.getRivalDataAccessor(), response.getData(), localScore);
			Logger.getGlobal().fine("IRからのスコア取得成功 : " + response.getMessage());
			state = FINISH;
		} else {
			Logger.getGlobal().warning("IRからのスコア取得失敗 : " + (response != null ? response.getMessage() : "null response"));
			state = FAIL;
		}
		lastUpdateTime = System.currentTimeMillis();
	}
	
	public void updateScore(IRPlayerData player, RivalDataAccessor rivals, IRScoreData[] scores, ScoreData localscore) {
		if(scores == null) {
			return;
		}
		boolean firstUpdate = this.scores == null;
		
		List<String> rivalid = IntStream.range(0, rivals.getRivalCount()).mapToObj(index -> rivals.getRivalInformation(index).getId()).collect(Collectors.toList());
		
		Arrays.sort(scores, (s1, s2) -> (s2.getExscore() - s1.getExscore()));
		int[] scorerankings = new int[scores.length];
		int[] playertypes = new int[scores.length];
		for(int i = 0;i < scorerankings.length;i++) {
			scorerankings[i] = (i > 0 && scores[i].getExscore() == scores[i - 1].getExscore()) ? scorerankings[i - 1] : i + 1;
		}
		
		if(!firstUpdate) {
			prevrank = irrank;	
		}
		this.scores = scores;
		this.scorerankings = scorerankings;
		this.playertypes = playertypes;
        irtotal = scores.length;
        Arrays.fill(lamps, 0);
        irrank = 0;
        localrank = 0;
        for(int i = 0;i < scores.length;i++) {
			playertypes[i] = rivalid.contains(scores[i].id) ? PLAYER_RIVAL : PLAYER_NONE;
			if (Objects.equals(player.id, scores[i].id)) {
				irrank = scorerankings[i];
				playertypes[i] = PLAYER_YOU;
			} else if (irrank == 0 && scores[i].player != null && scores[i].player.length() == 0) {
				// TODO 旧方式のため後で削除
				irrank = scorerankings[i];
				playertypes[i] = PLAYER_YOU;
			}
            if(localscore != null && localrank == 0 && scores[i].getExscore() <=  localscore.getExscore()) {
            	localrank = scorerankings[i];
            }
            lamps[scores[i].clear.id]++;
        }
        
        if(firstUpdate && localrank != 0) {
        	prevrank = Math.max(irrank, localrank);
        }
        
        localOnly = false;
		state = FINISH;
        lastUpdateTime = System.currentTimeMillis();
	}

	/**
	 * Populates this ranking strictly from local player + local rival scores without any network IR call.
	 * Never mutates the source {@link ScoreData} objects.
	 */
	public void updateLocalScores(List<LocalRankingEntry> entries, ScoreData previousBest) {
		if (entries == null || entries.isEmpty()) {
			return;
		}
		final List<LocalRankedRow> rows = new ArrayList<>(entries.size());
		int rivalOrdinal = 0;
		for (LocalRankingEntry entry : entries) {
			if (entry == null || entry.score == null) {
				continue;
			}
			final int playerType = entry.playerType == PLAYER_YOU ? PLAYER_YOU : PLAYER_RIVAL;
			final String rowId;
			final String rowName;
			if (playerType == PLAYER_YOU) {
				rowId = "__LOCAL_YOU__";
				rowName = "YOU";
			} else {
				rivalOrdinal++;
				rowId = entry.id != null && !entry.id.isBlank() ? entry.id : ("local-rival-" + rivalOrdinal);
				String sanitized = entry.displayName != null ? entry.displayName.trim() : "";
				if (sanitized.isEmpty()) {
					sanitized = "Rival #" + rivalOrdinal;
				} else if (sanitized.equalsIgnoreCase("YOU")) {
					sanitized = sanitized + " (Rival)";
				}
				rowName = sanitized;
			}
			rows.add(new LocalRankedRow(toLocalIRScoreData(entry.score, rowId, rowName), playerType));
		}
		if (rows.isEmpty()) {
			return;
		}

		// Stable descending EX score sort preserves input order on ties.
		rows.sort((a, b) -> Integer.compare(b.score().getExscore(), a.score().getExscore()));

		final int count = rows.size();
		final IRScoreData[] sortedScores = new IRScoreData[count];
		final int[] sortedRankings = new int[count];
		final int[] sortedTypes = new int[count];
		Arrays.fill(lamps, 0);
		int resolvedYouRank = 0;
		for (int i = 0; i < count; i++) {
			final LocalRankedRow row = rows.get(i);
			sortedScores[i] = row.score();
			sortedTypes[i] = row.playerType();
			sortedRankings[i] = (i > 0 && sortedScores[i].getExscore() == sortedScores[i - 1].getExscore())
					? sortedRankings[i - 1] : i + 1;
			if (resolvedYouRank == 0 && sortedTypes[i] == PLAYER_YOU) {
				resolvedYouRank = sortedRankings[i];
			}
			final int clearId = sortedScores[i].clear != null ? sortedScores[i].clear.id : 0;
			if (clearId >= 0 && clearId < lamps.length) {
				lamps[clearId]++;
			}
		}

		int resolvedPrevRank = 0;
		if (previousBest != null) {
			final int prevEx = previousBest.getExscore();
			int strictlyAheadRivals = 0;
			for (int i = 0; i < count; i++) {
				if (sortedTypes[i] != PLAYER_YOU && sortedScores[i].getExscore() > prevEx) {
					strictlyAheadRivals++;
				}
			}
			resolvedPrevRank = Math.max(resolvedYouRank, strictlyAheadRivals + 1);
		}

		this.scores = sortedScores;
		this.scorerankings = sortedRankings;
		this.playertypes = sortedTypes;
		this.irtotal = count;
		this.irrank = resolvedYouRank;
		this.localrank = resolvedYouRank;
		this.prevrank = resolvedPrevRank;
		this.localOnly = true;
		this.state = FINISH;
		this.lastUpdateTime = System.currentTimeMillis();
	}

	public boolean isLocalOnly() {
		return localOnly;
	}

	private static IRScoreData toLocalIRScoreData(ScoreData score, String id, String player) {
		return new IRScoreData(
				score.getSha256(),
				score.getMode(),
				id,
				player,
				ClearType.getClearTypeByID(score.getClear()),
				score.getDate(),
				score.getEpg(),
				score.getLpg(),
				score.getEgr(),
				score.getLgr(),
				score.getEgd(),
				score.getLgd(),
				score.getEbd(),
				score.getLbd(),
				score.getEpr(),
				score.getLpr(),
				score.getEms(),
				score.getLms(),
				score.getAvgjudge(),
				score.getCombo(),
				score.getNotes(),
				score.getPassnotes(),
				score.getMinbp(),
				score.getOption(),
				score.getSeed(),
				score.getAssist(),
				score.getGauge(),
				score.getDeviceType(),
				score.getJudgeAlgorithm(),
				score.getRule(),
				score.getSkin(),
				score.getPlaytime());
	}
	
	/**
	 * 選択されている楽曲の現在のIR順位を返す
	 * 
	 * @return 現在のIR順位
	 */
	public int getRank() {
		return irrank;
	}

	/**
	 * 選択されている楽曲の以前のIR順位を返す
	 * 
	 * @return 以前のIR順位
	 */
	public int getPreviousRank() {
		return prevrank;
	}
	
	/**
	 * 選択されている楽曲のローカルスコアでの想定IR順位を返す
	 * 
	 * @return ローカルスコアでの想定IR順位
	 */
	public int getLocalRank() {
		return localrank;
	}
	
	/**
	 * IR上の総プレイ人数を返す
	 * 
	 * @return 総プレイ人数
	 */
	public int getTotalPlayer() {
		return irtotal;
	}

	/**
	 * IR上のindexに対応したプレイヤーのスコアデータを返す

	 * @param index インデックス
	 * @return 対応するスコアデータ。indexに対応したスコアデータが存在しない場合はnull
	 */
	public IRScoreData getScore(int index) {
		if(scores != null && index >= 0 && index < scores.length) {
			return scores[index];			
		}
		return null;
	}
	
	/**
	 * IR上のindexに対応したプレイヤーの順位を返す

	 * @param index インデックス
	 * @return 対応するスコアデータの順位。indexに対応したスコアデータが存在しない場合はInteger.MIN_VALUEl
	 */
	public int getScoreRanking(int index) {
		if(scorerankings != null && index >= 0 && index < scorerankings.length) {
			return scorerankings[index];			
		}
		return Integer.MIN_VALUE;
	}
	
	public int getPlayerType(int index) {
		if(playertypes != null && index >= 0 && index < playertypes.length) {
			return playertypes[index];			
		}
		return Integer.MIN_VALUE;
	}
	
	public int getClearCount(int clearType) {
		return lamps[clearType];
	}
	
	public int getState() {
		return state;
	}
	
	/**
	 * RankingDataの最終更新時間を返す
	 * 
	 * @return RankingDataの最終更新時間(ms)
	 */
	public long getLastUpdateTime() {
		return lastUpdateTime;
	}
}
