package bms.player.beatoraja.song;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import bms.player.beatoraja.Validatable;
import bms.player.beatoraja.SQLiteDatabaseAccessor;

import org.apache.commons.dbutils.QueryRunner;
import org.apache.commons.dbutils.ResultSetHandler;
import org.apache.commons.dbutils.handlers.BeanListHandler;
import org.apache.commons.dbutils.handlers.ScalarHandler;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import bms.player.beatoraja.PooledSQLiteDataSource;

import bms.model.BMSModel;

import org.sqlite.SQLiteConfig.SynchronousMode;

/**
 * 楽曲情報データベースへのアクセスクラス
 * 
 * @author exch
 */
public class SongInformationAccessor extends SQLiteDatabaseAccessor implements AutoCloseable {

	private final javax.sql.DataSource ds;

	private final ResultSetHandler<List<SongInformation>> songhandler = new BeanListHandler<SongInformation>(
			SongInformation.class);

	private final QueryRunner qr;

	private Connection conn;

	/**
	 * No-arg constructor for subclasses (such as {@link SongLibV2InformationAccessor})
	 * that back {@link SongInformation} reads and writes with another database without
	 * opening or creating {@code songinfo.db}.
	 */
	protected SongInformationAccessor() {
		super();
		this.ds = null;
		this.qr = null;
	}

	public SongInformationAccessor(String filepath) throws ClassNotFoundException {
		super(new Table("information", 
				new Column("sha256", "TEXT",1,1),
				new Column("n", "INTEGER"),
				new Column("ln", "INTEGER"),
				new Column("s", "INTEGER"),
				new Column("ls", "INTEGER"),
				new Column("total", "REAL"),
				new Column("density", "REAL"),
				new Column("peakdensity", "REAL"),
				new Column("enddensity", "REAL"),
				new Column("mainbpm", "REAL"),
				new Column("distribution", "TEXT"),
				new Column("speedchange", "TEXT"),
				new Column("lanenotes", "TEXT")
				));
		Class.forName("org.sqlite.JDBC");
		SQLiteConfig conf = new SQLiteConfig();
		conf.setBusyTimeout(5000);
		conf.setTempStore(SQLiteConfig.TempStore.MEMORY);
		conf.setSynchronous(SynchronousMode.NORMAL);
		SQLiteDataSource source = new SQLiteDataSource(conf);
		source.setUrl("jdbc:sqlite:" + filepath);
		ds = new PooledSQLiteDataSource(source);
		qr = new QueryRunner(ds);
		try {
			validate(qr);
			enableWalMode();
		} catch (SQLException e) {
			Logger.getGlobal().severe("楽曲データベース初期化中の例外:" + e.getMessage());
		}
	}

	private void enableWalMode() {
		try {
			qr.query("PRAGMA journal_mode=WAL", new ScalarHandler<>());
		} catch (SQLException e) {
			Logger.getGlobal().fine("SQLite WAL mode skipped : " + e.getMessage());
		}
	}

	public void close() {
		if (ds instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (Exception e) {
				Logger.getGlobal().fine("SQLite songinfo database close failed : " + e.getMessage());
			}
		}
	}

	public SongInformation[] getInformations(String sql) {
		try {
			List<SongInformation> m = Validatable.removeInvalidElements(qr.query("SELECT * FROM information WHERE " + sql, songhandler));
			return m.toArray(new SongInformation[m.size()]);
		} catch (SQLException | RuntimeException e) {
			Logger.getGlobal().warning("楽曲情報データベース読み込み失敗 : " + e.getMessage());
		}
		return new SongInformation[0];		
	}

	public SongInformation getInformation(String sha256) {
		try {
			List<SongInformation> m = Validatable.removeInvalidElements(qr.query("SELECT * FROM information WHERE sha256 = ?", songhandler, sha256));
			if(m.size() > 0) {
				return m.get(0);
			}
		} catch (SQLException | RuntimeException e) {
			Logger.getGlobal().warning("楽曲情報データベース読み込み失敗 : " + e.getMessage());
		}
		return null;
	}

	public void getInformation(SongData[] songs) {
		if (songs == null || songs.length == 0) {
			return;
		}
		try {
			StringBuilder str = new StringBuilder(songs.length * 64);
			for (SongData song : songs) {
				if (song != null && song.getSha256() != null && SQLiteSongDatabaseAccessor.isHexHash(song.getSha256())) {
					if (str.length() > 0) {
						str.append(',');
					}
					str.append('\'').append(song.getSha256()).append('\'');
				}
			}
			if (str.length() == 0) {
				return;
			}

			List<SongInformation> infos = Validatable.removeInvalidElements(qr
					.query("SELECT * FROM information WHERE sha256 IN (" + str + ")", songhandler));
			Map<String, SongInformation> bySha256 = new HashMap<>(Math.max(16, infos.size() * 2));
			for (SongInformation info : infos) {
				bySha256.putIfAbsent(info.getSha256(), info);
			}
			for (SongData song : songs) {
				if (song == null || song.getSha256() == null) {
					continue;
				}
				SongInformation info = bySha256.get(song.getSha256());
				if (info != null) {
					song.setInformation(info);
				}
			}
		} catch (SQLException | RuntimeException e) {
			Logger.getGlobal().warning("楽曲情報データベース読み込み失敗 : " + e.getMessage());
		}
	}

	public boolean startUpdate() {
		try {
			conn = ds.getConnection();
			conn.setAutoCommit(false);
			return true;
		} catch (SQLException e) {
			if (conn != null) {
				try {
					conn.close();
				} catch (SQLException e1) {
					e1.printStackTrace();
				}
			}
			conn = null;
			Logger.getGlobal().warning("楽曲情報データベース更新を開始できません : " + e.getMessage());
			return false;
		}
	}

	public void update(BMSModel model) {
		if (conn == null) {
			return;
		}
		try {
			SongInformation info = new SongInformation(model);
			insert(qr, conn, "information", info);
		} catch (SQLException | RuntimeException e) {
			Logger.getGlobal().warning("楽曲情報の更新をスキップしました : " + model.getPath() + " : " + e.getMessage());
		}
	}

	public void endUpdate() {
		Connection current = conn;
		conn = null;
		if (current != null) {
			try {
				current.commit();
			} catch (SQLException e) {
				Logger.getGlobal().warning("楽曲情報データベース更新の確定に失敗しました : " + e.getMessage());
			} finally {
				try {
					current.close();
				} catch (SQLException e) {
					Logger.getGlobal().warning("楽曲情報データベースを閉じられません : " + e.getMessage());
				}
			}
		}
	}

}
