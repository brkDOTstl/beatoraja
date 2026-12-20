package bms.player.beatoraja;

import java.sql.*;
import java.util.*;
import java.util.logging.Logger;

import org.apache.commons.dbutils.QueryRunner;
import org.apache.commons.dbutils.ResultSetHandler;
import org.apache.commons.dbutils.handlers.BeanHandler;
import org.apache.commons.dbutils.handlers.BeanListHandler;
import org.apache.commons.dbutils.handlers.ScalarHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import bms.player.beatoraja.song.SongData;

import org.sqlite.SQLiteConfig.SynchronousMode;

/**
 * スコアデータベースアクセサ
 * 
 * @author exch
 */
public class ScoreDatabaseAccessor extends SQLiteDatabaseAccessor implements AutoCloseable {

	private final QueryRunner qr;
	
	private final ResultSetHandler<List<PlayerInformation>> infoHandler = new BeanListHandler<PlayerInformation>(PlayerInformation.class);
	private final ResultSetHandler<List<ScoreData>> scoreHandler = new BeanListHandler<ScoreData>(ScoreData.class);
	private final ResultSetHandler<List<PlayerData>> playerHandler = new BeanListHandler<PlayerData>(PlayerData.class);

	public ScoreDatabaseAccessor(String path) throws ClassNotFoundException {
		super(new Table("info", 
				new Column("id", "TEXT",1,1),
				new Column("name", "TEXT",1,0),
				new Column("rank", "TEXT"),
				new Column("syncRevision", "INTEGER", 0, 0, "-1")
				),
				new Table("player", 
						new Column("date", "INTEGER",0,1),
						new Column("playcount", "INTEGER"),
						new Column("clear", "INTEGER"),
						new Column("epg", "INTEGER"),
						new Column("lpg", "INTEGER"),
						new Column("egr", "INTEGER"),
						new Column("lgr", "INTEGER"),
						new Column("egd", "INTEGER"),
						new Column("lgd", "INTEGER"),
						new Column("ebd", "INTEGER"),
						new Column("lbd", "INTEGER"),
						new Column("epr", "INTEGER"),
						new Column("lpr", "INTEGER"),
						new Column("ems", "INTEGER"),
						new Column("lms", "INTEGER"),
						new Column("playtime", "INTEGER"),
						new Column("maxcombo", "INTEGER")
						),
				// 日毎・レーン毎の打鍵数。side は 1P/2P 側、skin_offset は KEYON タイマーと同じ番号
				// Presses per day and lane: side is the 1P/2P side, skin_offset numbers lanes as the KEYON timers do
				new Table("keypress",
						new Column("date", "INTEGER", 1, 1),
						new Column("side", "INTEGER", 1, 1),
						new Column("skin_offset", "INTEGER", 1, 1),
						new Column("count", "INTEGER", 1, 0, "0")
						),
				new Table("score",
						new Column("sha256", "TEXT", 1, 1),
						new Column("mode", "INTEGER",0,1),
						new Column("clear", "INTEGER"),
						new Column("epg", "INTEGER"),
						new Column("lpg", "INTEGER"),
						new Column("egr", "INTEGER"),
						new Column("lgr", "INTEGER"),
						new Column("egd", "INTEGER"),
						new Column("lgd", "INTEGER"),
						new Column("ebd", "INTEGER"),
						new Column("lbd", "INTEGER"),
						new Column("epr", "INTEGER"),
						new Column("lpr", "INTEGER"),
						new Column("ems", "INTEGER"),
						new Column("lms", "INTEGER"),
						new Column("notes", "INTEGER"),
						new Column("combo", "INTEGER"),
						new Column("minbp", "INTEGER"),
						new Column("avgjudge", "INTEGER", 1, 0, String.valueOf(Integer.MAX_VALUE)),
						new Column("playcount", "INTEGER"),
						new Column("clearcount", "INTEGER"),
						new Column("trophy", "TEXT"),
						new Column("ghost", "TEXT"),
						new Column("option", "INTEGER"),
						new Column("seed", "INTEGER"),
						new Column("random", "INTEGER"),
						new Column("date", "INTEGER"),
						new Column("state", "INTEGER"),
						new Column("scorehash", "TEXT")
						));
		Class.forName("org.sqlite.JDBC");
		SQLiteConfig conf = new SQLiteConfig();
		conf.setSharedCache(true);
		conf.setSynchronous(SynchronousMode.OFF);
		// conf.setJournalMode(JournalMode.MEMORY);
		SQLiteDataSource ds = new SQLiteDataSource(conf);
		ds.setUrl("jdbc:sqlite:" + path);
		qr = new QueryRunner(new PooledSQLiteDataSource(ds));
	}

	@Override
	public void close() {
		if (qr.getDataSource() instanceof PooledSQLiteDataSource pool) pool.close();
	}

	public void createTable() {
		try {
			validate(qr);
			if(this.getPlayerDatas(1).length == 0) {
				this.insert(qr, "player", new PlayerData());
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("スコアデータベース初期化中の例外:" + e.getMessage());
		}
	}
	
	public PlayerInformation getInformation() {
		try {
			List<PlayerInformation> info =  qr.query("SELECT * FROM info", infoHandler);
			if (info.size() > 0) {
				return info.get(0);
			}
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア取得時の例外:" + e.getMessage());
		}
		return null;
	}
	
	public void setInformation(PlayerInformation info) {
		try {
			qr.update("DELETE FROM info");
			insert(qr, "info", info);
//			qr.update("insert into info " + "(id, name, rank) " + "values(?,?,?);", info.getId(), info.getName(), info.getRank());
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア取得時の例外:" + e.getMessage());
		}
	}

	public ScoreData getScoreData(String hash, int mode) {
		try {
			return findScoreData(hash, mode);
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア取得時の例外:" + e.getMessage());
		}
		return null;
	}

	/**
	 * スコアを取得する。読めなかったときは「スコアなし」と区別できるよう例外を投げる。
	 * 読んだ値をもとに書き戻す処理は、必ずこちらを使う(getScoreData だとロック中に自己ベストを空で上書きしてしまう)。
	 *
	 * Reads a score, throwing when it cannot be read so that this is not mistaken for "no score". Anything that writes
	 * back what it read must use this: with getScoreData a locked database replaced the best score with an empty one.
	 */
	public ScoreData findScoreData(String hash, int mode) throws SQLException {
		ScoreData result = null;
		for (ScoreData score : Validatable.removeInvalidElements(
				qr.query("SELECT * FROM score WHERE sha256 = ? AND mode = ?", scoreHandler, hash, mode))) {
			if (result == null || score.getClear() > result.getClear()) {
				result = score;
			}
		}
		return result;
	}

	int getLastPlayedLnMode(String sha256, int fallback) {
		try {
			Number mode = qr.query("""
					SELECT mode FROM score
					WHERE sha256 = ? AND mode BETWEEN 0 AND 2 AND playcount > 0 AND date > 0
					ORDER BY date DESC, (mode = ?) DESC, mode LIMIT 1
					""", new ScalarHandler<>(), sha256, fallback);
			return mode != null ? mode.intValue() : fallback;
		} catch (SQLException e) {
			Logger.getGlobal().warning("Failed to read the last played LN mode: " + e.getMessage());
			return fallback;
		}
	}

	static final int SCORE_QUERY_BATCH_SIZE = 500;
	private static final int MAX_LOG_ERROR_CHARS = 256;
	private static final String FULL_BATCH_SCORE_QUERY = buildSha256InQuery(SCORE_QUERY_BATCH_SIZE);

	/**
	 * プレイヤースコアデータを取得する
	 */
	public void getScoreDatas(ScoreDataCollector collector, SongData[] songs, int mode) {
		getScoreDatas(collector, songs, mode, SCORE_QUERY_BATCH_SIZE);
	}

	void getScoreDatas(ScoreDataCollector collector, SongData[] songs, int mode, int batchSize) {
		if (songs == null || songs.length == 0) {
			return;
		}
		final int effectiveBatchSize = Math.max(1, batchSize);
		getScoreDatas(collector, songs, mode, true, effectiveBatchSize);
		getScoreDatas(collector, songs, 0, false, effectiveBatchSize);
	}

	private void getScoreDatas(ScoreDataCollector collector, SongData[] songs, int mode, boolean hasln, int batchSize) {
		boolean anyMatchingSong = false;
		final Set<String> distinctHashes = new LinkedHashSet<>();
		for (SongData song : songs) {
			if (song != null && song.hasUndefinedLongNote() == hasln) {
				anyMatchingSong = true;
				final String sha256 = song.getSha256();
				if (bms.player.beatoraja.song.SQLiteSongDatabaseAccessor.isHexHash(sha256)) {
					distinctHashes.add(sha256);
				}
			}
		}
		if (!anyMatchingSong) {
			return;
		}
		if (distinctHashes.isEmpty()) {
			for (SongData song : songs) {
				if (song != null && song.hasUndefinedLongNote() == hasln) {
					collector.collect(song, null);
				}
			}
			return;
		}
		try {
			final List<String> hashList = new ArrayList<>(distinctHashes);
			// 以前は曲ごとにスコア一覧を先頭から探していた(曲数 × スコア数)。バッチ分割後もハッシュ重複を排除しているため
			// 各ハッシュは1バッチにしか現れず、最初に見つかったものを使う規則(first-match-wins)は同じ。
			final Map<String, ScoreData> bySha256 = new HashMap<>(Math.min(hashList.size(), 4096));
			try (Connection conn = qr.getDataSource().getConnection()) {
				final int total = hashList.size();
				for (int offset = 0; offset < total; offset += batchSize) {
					final int count = Math.min(batchSize, total - offset);
					final String sql = count == SCORE_QUERY_BATCH_SIZE ? FULL_BATCH_SCORE_QUERY : buildSha256InQuery(count);
					final Object[] params = new Object[count + 1];
					for (int i = 0; i < count; i++) {
						params[i] = hashList.get(offset + i);
					}
					params[count] = mode;
					final List<ScoreData> scores = Validatable.removeInvalidElements(
							qr.query(conn, sql, scoreHandler, params));
					for (ScoreData score : scores) {
						bySha256.putIfAbsent(score.getSha256(), score);
					}
				}
			}
			for (SongData song : songs) {
				if (song != null && song.hasUndefinedLongNote() == hasln) {
					collector.collect(song, bySha256.get(song.getSha256()));
				}
			}
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア取得時の例外 (mode=" + mode
					+ ", distinctHashes=" + distinctHashes.size()
					+ ", batchSize=" + batchSize + "): " + summarizeQueryError(e));
		}
	}

	private static String buildSha256InQuery(int count) {
		final StringBuilder sb = new StringBuilder(56 + count * 2);
		sb.append("SELECT * FROM score WHERE sha256 IN (");
		for (int i = 0; i < count; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append('?');
		}
		sb.append(") AND mode = ?");
		return sb.toString();
	}

	/**
	 * Strips Apache Commons DbUtils' appended {@code " Query: ... Parameters: [...]"} tail and
	 * caps length so SQL failures never dump megabytes of SQL text into {@code beatoraja_log.xml}.
	 */
	static String summarizeQueryError(Throwable error) {
		if (error == null) {
			return "unknown error";
		}
		String raw = error.getMessage();
		if (raw == null || raw.isBlank()) {
			return error.getClass().getSimpleName();
		}
		int cut = raw.indexOf(" Query:");
		int paramCut = raw.indexOf(" Parameters:");
		if (paramCut >= 0 && (cut < 0 || paramCut < cut)) {
			cut = paramCut;
		}
		String concise = (cut >= 0 ? raw.substring(0, cut) : raw).trim();
		if (concise.isEmpty()) {
			concise = error.getClass().getSimpleName();
		}
		if (concise.length() > MAX_LOG_ERROR_CHARS) {
			return concise.substring(0, MAX_LOG_ERROR_CHARS) + "...";
		}
		return concise;
	}

	public List<ScoreData> getScoreDatas(String sql) {
		List<ScoreData> score = null;
		try {
			score = Validatable.removeInvalidElements(qr.query("SELECT * FROM score WHERE " + sql, scoreHandler));
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア取得時の例外:" + e.getMessage());
		}
		return score;

	}

	public void setScoreData(ScoreData score) {
		trySetScoreData(score);
	}

	/** @return 保存できたら true / true if saved */
	public boolean trySetScoreData(ScoreData score) {
		return trySetScoreData(new ScoreData[] { score });
	}

	public void setScoreData(ScoreData[] scores) {
		trySetScoreData(scores);
	}

	/** @return 保存できたら true / true if saved */
	public boolean trySetScoreData(ScoreData[] scores) {
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			for (ScoreData score : scores) {
				setScoreData(con, score);
			}
			con.commit();
			return true;
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア更新時の例外:" + e.getMessage());
			return false;
		}
	}

	void setScoreData(Connection connection, ScoreData score) throws SQLException {
		insert(qr, connection, "score", score);
	}

	ScoreData getScoreData(Connection connection, String hash, int mode) throws SQLException {
		return qr.query(connection, "SELECT * FROM main.score WHERE sha256 = ? AND mode = ?",
				new BeanHandler<>(ScoreData.class), hash, mode);
	}

	boolean trySetScoreDataWithProvenance(ScoreData score, String attemptSource,
			boolean clearImproved, boolean exImproved, boolean minbpImproved, boolean comboImproved) {
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			try {
				setScoreData(con, score);
				ScoreProvenanceStore.updateBestSources(con, "main", score.getSha256(), score.getMode(),
						attemptSource, clearImproved, exImproved, minbpImproved, comboImproved);
				con.commit();
				return true;
			} catch (Exception e) {
				try {
					con.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				Logger.getGlobal().severe("スコア更新時の例外:" + summarizeQueryError(e));
				return false;
			}
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア更新時の例外:" + summarizeQueryError(e));
			return false;
		}
	}

	void updateBestProvenance(String sha256, int mode, String attemptSource,
			boolean clearImproved, boolean exImproved, boolean minbpImproved, boolean comboImproved) {
		if (sha256 == null || sha256.isEmpty()
				|| !(clearImproved || exImproved || minbpImproved || comboImproved)) {
			return;
		}
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			try {
				ScoreProvenanceStore.updateBestSources(con, "main", sha256, mode, attemptSource,
						clearImproved, exImproved, minbpImproved, comboImproved);
				con.commit();
			} catch (SQLException | RuntimeException e) {
				try {
					con.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				throw e;
			}
		} catch (Exception e) {
			Logger.getGlobal().warning("スコア由来情報の更新失敗:" + summarizeQueryError(e));
		}
	}

	ScoreProvenanceStore.BestMetricSources readBestProvenance(String sha256, int mode) {
		if (sha256 == null || sha256.isEmpty()) {
			return null;
		}
		try (Connection con = qr.getDataSource().getConnection()) {
			return ScoreProvenanceStore.readBestSourcesReadOnly(con, "main", sha256, mode);
		} catch (Exception e) {
			Logger.getGlobal().warning("スコア由来情報の取得失敗:" + summarizeQueryError(e));
			return null;
		}
	}

	public void setScoreData(Map<String, Map<String, Object>> map) {
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			for (String hash : map.keySet()) {
				Map<String, Object> values = map.get(hash);
				String vs = "";
				for (String key : values.keySet()) {
					vs += key + " = " + values.get(key) + ",";
				}
				if (vs.length() > 0) {
					vs = vs.substring(0, vs.length() - 1) + " ";
					qr.update(con, "UPDATE score SET " + vs + "WHERE sha256 = '" + hash + "'");
				}
			}
			con.commit();
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア更新時の例外:" + e.getMessage());
		}
	}

	public void deleteScoreData(String sha256, int mode) {
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			try {
				qr.update(con, "DELETE FROM score WHERE sha256 = ? and mode = ?", sha256, mode);
				if (ScoreProvenanceStore.tableExists(con, "main", "score_provenance")) {
					qr.update(con, "DELETE FROM main.score_provenance WHERE sha256 = ? AND mode = ?", sha256, mode);
				}
				con.commit();
			} catch (Exception e) {
				try {
					con.rollback();
				} catch (SQLException rollback) {
					e.addSuppressed(rollback);
				}
				throw e;
			}
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア削除時の例外:" + summarizeQueryError(e));
		}
	}

	/**
	 * プレイヤーデータを取得する
	 * 
	 * @return プレイヤーデータ
	 */
	public PlayerData getPlayerData() {
		PlayerData[] pd = getPlayerDatas(1);
		if (pd.length > 0) {
			return pd[0];
		}
		return null;
	}

	public PlayerData[] getPlayerDatas(int count) {
		PlayerData[] result = null;
		try {
			List<PlayerData> pd = qr
					.query("SELECT * FROM player ORDER BY date DESC" + (count > 0 ? " limit " + count : ""), playerHandler);
			result = pd.toArray(new PlayerData[0]);
		} catch (Exception e) {
			Logger.getGlobal().severe("プレイヤーデータ取得時の例外:" + e.getMessage());
		}
		return result != null ? result : new PlayerData[0];
	}

	/** 打鍵数の1件。 One key press count: a lane (side, skin offset) and its presses. */
	public record KeyPressCount(int side, int offset, long count) {}

	/**
	 * 今日の日付(ローカル時刻の0時、unix秒)。player テーブルと同じ区切り。
	 * Today's date (local midnight in unix seconds), the same boundary the player table uses.
	 */
	public static long today() {
		Calendar cal = Calendar.getInstance(TimeZone.getDefault());
		cal.set(Calendar.HOUR_OF_DAY, 0);
		cal.set(Calendar.MINUTE, 0);
		cal.set(Calendar.SECOND, 0);
		cal.set(Calendar.MILLISECOND, 0);
		return cal.getTimeInMillis() / 1000L;
	}

	/**
	 * レーン毎の打鍵数を返す。 Returns the presses per lane.
	 *
	 * @param date この日だけを数える日付(unix秒)。負なら全期間 / The only day to count (unix seconds), or negative for all time
	 */
	public List<KeyPressCount> getKeyPressCounts(long date) {
		try {
			final String where = date >= 0 ? " WHERE date = ?" : "";
			final Object[] params = date >= 0 ? new Object[]{date} : new Object[0];
			return qr.query("SELECT side, skin_offset, SUM([count]) FROM keypress" + where + " GROUP BY side, skin_offset",
					rs -> {
						List<KeyPressCount> result = new ArrayList<>();
						while (rs.next()) {
							result.add(new KeyPressCount(rs.getInt(1), rs.getInt(2), rs.getLong(3)));
						}
						return result;
					}, params);
		} catch (Exception e) {
			Logger.getGlobal().severe("打鍵数取得時の例外:" + e.getMessage());
			return List.of();
		}
	}

	/**
	 * 指定日の打鍵数に加算する。 Adds presses to the given day's counts.
	 *
	 * @param date 日付(unix秒) / date (unix seconds)
	 */
	public void addKeyPressCounts(long date, List<KeyPressCount> counts) {
		if (counts.isEmpty()) {
			return;
		}
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			final Object[][] params = new Object[counts.size()][];
			for (int i = 0; i < params.length; i++) {
				final KeyPressCount c = counts.get(i);
				params[i] = new Object[]{date, c.side(), c.offset(), c.count()};
			}
			qr.batch(con, "INSERT INTO keypress (date, side, skin_offset, [count]) VALUES (?, ?, ?, ?)"
					+ " ON CONFLICT(date, side, skin_offset) DO UPDATE SET [count] = [count] + excluded.[count]", params);
			con.commit();
		} catch (Exception e) {
			Logger.getGlobal().severe("打鍵数更新時の例外:" + e.getMessage());
		}
	}

	/**
	 * プレイヤーデータを設定する
	 * 
	 * @param pd プレイヤーデータ
	 */
	public void setPlayerData(PlayerData pd) {
		try (Connection con = qr.getDataSource().getConnection()) {
			con.setAutoCommit(false);
			Calendar cal = Calendar.getInstance(TimeZone.getDefault());
			cal.set(Calendar.HOUR_OF_DAY, 0);
			cal.set(Calendar.MINUTE, 0);
			cal.set(Calendar.SECOND, 0);
			cal.set(Calendar.MILLISECOND, 0);
			long unixtime = cal.getTimeInMillis() / 1000L;
			pd.setDate(unixtime);
			this.insert(qr, con, "player", pd);
			con.commit();
		} catch (Exception e) {
			Logger.getGlobal().severe("スコア更新時の例外:" + e.getMessage());
		}
	}
	
	public interface ScoreDataCollector {
		
		public void collect(SongData hash, ScoreData score);
	}
}
