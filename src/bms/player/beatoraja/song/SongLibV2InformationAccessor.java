package bms.player.beatoraja.song;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import bms.model.BMSModel;
import bms.player.beatoraja.PooledSQLiteDataSource;
import bms.player.beatoraja.Validatable;
import bms.player.beatoraja.preview.PreviewGuard;

/**
 * {@link SongInformationAccessor} backed by {@code songlib_v2.db} ({@code chart} scalar columns +
 * lazy-loaded compressed {@code chart_graph} BLOBs).
 *
 * <p>Uses {@link SongInformationAccessor}'s no-arg constructor so it NEVER opens or creates
 * {@code songinfo.db}. Folder-open batched lookups read ONLY scalar columns from {@code chart}
 * and attach a thread-safe lazy {@code chart_graph} loader to each {@link SongInformation}.
 */
public class SongLibV2InformationAccessor extends SongInformationAccessor {

	private static final String SCALAR_SELECT =
			"SELECT chart_id, sha256, n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm "
					+ "FROM chart WHERE has_info = 1";

	private final PooledSQLiteDataSource ds;
	private final Path dbPath;
	private final boolean ownsPool;
	private final SongLibV2DatabaseAccessor owner;
	private final AtomicLong graphBlobLoadCount;
	private final AtomicLong scalarInfoBatchCount;
	private final AtomicBoolean closed = new AtomicBoolean();

	private Connection updateConn;

	/** Shared-pool constructor called by {@link SongLibV2DatabaseAccessor#createInformationAccessor()}. */
	SongLibV2InformationAccessor(SongLibV2DatabaseAccessor owner) {
		super();
		this.owner = owner;
		this.ds = owner.sharedDataSource();
		this.dbPath = owner.dbPath();
		this.ownsPool = false;
		this.graphBlobLoadCount = owner.graphBlobLoadCounter();
		this.scalarInfoBatchCount = owner.scalarInfoBatchCounter();
	}

	/**
	 * Standalone constructor opening an existing valid {@code songlib_v2.db} directly.
	 * Fails closed if the file exists and is invalid/corrupt (never truncates or mutates it).
	 */
	public SongLibV2InformationAccessor(String filepath) throws ClassNotFoundException {
		super();
		Class.forName("org.sqlite.JDBC");
		this.owner = null;
		this.ownsPool = true;
		this.graphBlobLoadCount = new AtomicLong();
		this.scalarInfoBatchCount = new AtomicLong();
		this.dbPath = filepath != null && !filepath.isEmpty() && !":memory:".equals(filepath)
				? Paths.get(filepath) : null;

		if (this.dbPath != null && Files.exists(this.dbPath)) {
			if (!SongLibV2Schema.isValidExistingDb(this.dbPath)) {
				throw new IllegalStateException("Invalid or corrupt existing songlib_v2.db: " + this.dbPath);
			}
		} else if (this.dbPath != null && PreviewGuard.blocks("songdb write")) {
			throw new IllegalStateException("Blocked creating songlib_v2.db during preview: " + this.dbPath);
		}

		this.ds = new PooledSQLiteDataSource(SongLibV2Schema.createDataSource(filepath));
		if (this.dbPath == null || !Files.exists(this.dbPath) || !SongLibV2Schema.isValidExistingDb(this.dbPath)) {
			try (Connection conn = ds.getConnection()) {
				try (Statement stmt = conn.createStatement()) {
					stmt.execute("PRAGMA journal_mode=WAL");
				}
				conn.setAutoCommit(false);
				try {
					SongLibV2Schema.createCoreSchema(conn);
					SongLibV2Schema.createFtsAndTriggers(conn);
					SongLibV2Schema.writeSchemaVersionMeta(conn);
					conn.commit();
				} catch (SQLException e) {
					conn.rollback();
					throw e;
				}
			} catch (SQLException e) {
				ds.close();
				throw new IllegalStateException("Failed to initialize songlib_v2.db: " + e.getMessage(), e);
			}
			checkpointWal();
		}
	}

	public long graphBlobLoadCount() {
		return graphBlobLoadCount.get();
	}

	public long scalarInfoBatchCount() {
		return scalarInfoBatchCount.get();
	}

	boolean sharesDatabaseWith(SongLibV2DatabaseAccessor candidate) {
		if (candidate == null) {
			return false;
		}
		if (this.owner == candidate) {
			return true;
		}
		if (this.dbPath != null && candidate.dbPath() != null) {
			return this.dbPath.toAbsolutePath().normalize()
					.equals(candidate.dbPath().toAbsolutePath().normalize());
		}
		return false;
	}

	private boolean isClosed() {
		return closed.get() || (owner != null && owner.isClosed());
	}

	@Override
	public SongInformation[] getInformations(String sql) {
		if (isClosed()) {
			return new SongInformation[0];
		}
		String where = (sql != null && !sql.isBlank()) ? (" WHERE " + sql) : "";
		String query = "SELECT chart_id, sha256, n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm "
				+ "FROM (SELECT chart_id, "
				+ "CASE typeof(sha256) WHEN 'blob' THEN lower(hex(sha256)) ELSE sha256 END AS sha256, "
				+ "n, ln, s, ls, total, density, peakdensity, enddensity, mainbpm "
				+ "FROM chart WHERE has_info = 1)" + where;
		try (Connection conn = ds.getConnection();
			 Statement stmt = conn.createStatement();
			 ResultSet rs = stmt.executeQuery(query)) {
			List<SongInformation> list = new ArrayList<>();
			while (rs.next()) {
				list.add(mapScalarRow(rs));
			}
			List<SongInformation> valid = Validatable.removeInvalidElements(list);
			return valid.toArray(new SongInformation[valid.size()]);
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information query failed: " + e.getMessage());
			return new SongInformation[0];
		}
	}

	@Override
	public SongInformation getInformation(String sha256) {
		if (isClosed() || sha256 == null || sha256.isEmpty()) {
			return null;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(SCALAR_SELECT + " AND sha256 = ?")) {
			SongLibV2Schema.bindHash(ps, 1, sha256, 64);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					SongInformation info = mapScalarRow(rs);
					return info.validate() ? info : null;
				}
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information lookup failed: " + e.getMessage());
		}
		return null;
	}

	@Override
	public void getInformation(SongData[] songs) {
		if (isClosed() || songs == null || songs.length == 0) {
			return;
		}
		Set<String> distinct = new LinkedHashSet<>();
		for (SongData song : songs) {
			if (song != null && song.getSha256() != null && !song.getSha256().isEmpty()) {
				distinct.add(song.getSha256());
			}
		}
		if (distinct.isEmpty()) {
			return;
		}

		List<String> hashes = new ArrayList<>(distinct);
		Map<String, SongInformation> bySha = new HashMap<>(hashes.size() * 2);
		try (Connection conn = ds.getConnection()) {
			for (int offset = 0; offset < hashes.size(); offset += SongLibV2Schema.QUERY_BATCH_SIZE) {
				int count = Math.min(SongLibV2Schema.QUERY_BATCH_SIZE, hashes.size() - offset);
				StringBuilder sb = new StringBuilder(SCALAR_SELECT.length() + 20 + count * 2);
				sb.append(SCALAR_SELECT).append(" AND sha256 IN (");
				for (int i = 0; i < count; i++) {
					if (i > 0) sb.append(',');
					sb.append('?');
				}
				sb.append(')');
				scalarInfoBatchCount.incrementAndGet();
				try (PreparedStatement ps = conn.prepareStatement(sb.toString())) {
					for (int i = 0; i < count; i++) {
						SongLibV2Schema.bindHash(ps, i + 1, hashes.get(offset + i), 64);
					}
					try (ResultSet rs = ps.executeQuery()) {
						while (rs.next()) {
							SongInformation info = mapScalarRow(rs);
							if (info.validate()) {
								bySha.put(info.getSha256(), info);
							}
						}
					}
				}
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 batched information lookup failed: " + e.getMessage());
			return;
		}

		for (SongData song : songs) {
			if (song == null || song.getSha256() == null) {
				continue;
			}
			SongInformation info = bySha.get(song.getSha256());
			if (info != null) {
				song.setInformation(info);
			}
		}
	}

	private SongInformation mapScalarRow(ResultSet rs) throws SQLException {
		final String sha256 = SongLibV2Schema.readHashNonNull(rs, 2);
		SongInformation info = new SongInformation();
		info.setSha256(sha256);
		info.setN(rs.getInt(3));
		info.setLn(rs.getInt(4));
		info.setS(rs.getInt(5));
		info.setLs(rs.getInt(6));
		info.setTotal(rs.getDouble(7));
		info.setDensity(rs.getDouble(8));
		info.setPeakdensity(rs.getDouble(9));
		info.setEnddensity(rs.getDouble(10));
		info.setMainbpm(rs.getDouble(11));
		info.attachLazyGraphLoader(() -> loadGraphBlob(sha256));
		return info;
	}

	private ChartGraphCodec.DecodedGraph loadGraphBlob(String sha256) {
		graphBlobLoadCount.incrementAndGet();
		if (sha256 == null || sha256.isEmpty()) {
			return ChartGraphCodec.DecodedGraph.EMPTY;
		}
		if (isClosed()) {
			Logger.getGlobal().warning("chart_graph lazy load skipped: songlib_v2 accessor is closed (sha256=" + sha256 + ")");
			return ChartGraphCodec.DecodedGraph.EMPTY;
		}
		try (Connection conn = ds.getConnection();
			 PreparedStatement ps = conn.prepareStatement(
					 "SELECT g.graph_blob FROM chart c JOIN chart_graph g ON g.chart_id = c.chart_id "
							 + "WHERE c.sha256 = ? AND c.has_info = 1")) {
			SongLibV2Schema.bindHash(ps, 1, sha256, 64);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return ChartGraphCodec.DecodedGraph.EMPTY;
				}
				byte[] blob = rs.getBytes(1);
				if (blob == null || blob.length == 0) {
					return ChartGraphCodec.DecodedGraph.EMPTY;
				}
				return ChartGraphCodec.decode(blob);
			}
		} catch (SQLException | RuntimeException e) {
			Logger.getGlobal().warning("chart_graph lazy load failed (sha256=" + sha256 + "): " + e.getMessage());
			return ChartGraphCodec.DecodedGraph.EMPTY;
		}
	}

	@Override
	public synchronized boolean startUpdate() {
		if (isClosed() || PreviewGuard.blocks("songdb write")) {
			return false;
		}
		if (updateConn != null) {
			return true;
		}
		try {
			updateConn = ds.getConnection();
			updateConn.setAutoCommit(false);
			return true;
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information startUpdate failed: " + e.getMessage());
			closeUpdateConnQuietly();
			return false;
		}
	}

	@Override
	public synchronized void update(SongInformation info) {
		if (isClosed() || info == null || PreviewGuard.blocks("songdb write")) {
			return;
		}
		if (updateConn != null) {
			try {
				upsertInformationOnConnection(updateConn, info);
			} catch (SQLException e) {
				Logger.getGlobal().severe("songlib_v2 information update failed: " + e.getMessage());
			}
			return;
		}
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try {
				upsertInformationOnConnection(conn, info);
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information update failed: " + e.getMessage());
		}
		checkpointWal();
	}

	@Override
	public synchronized void update(BMSModel model) {
		if (isClosed() || model == null || PreviewGuard.blocks("songdb write")) {
			return;
		}
		if (updateConn != null) {
			try {
				updateOnConnection(updateConn, model);
			} catch (SQLException e) {
				Logger.getGlobal().severe("songlib_v2 information update failed: " + e.getMessage());
			}
			return;
		}
		try (Connection conn = ds.getConnection()) {
			conn.setAutoCommit(false);
			try {
				updateOnConnection(conn, model);
				conn.commit();
			} catch (SQLException e) {
				conn.rollback();
				throw e;
			}
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information update failed: " + e.getMessage());
		}
		checkpointWal();
	}

	/**
	 * Persists {@link SongInformation} scalar fields and compressed {@code chart_graph} BLOB on an
	 * existing transaction connection. Used directly by {@link SongLibV2DatabaseAccessor#updateSongDatas}
	 * to stay inside a single SQLite write transaction without lock contention.
	 */
	void updateOnConnection(Connection conn, BMSModel model) throws SQLException {
		if (model == null || !SongInformation.isAnalyzable(model)) {
			return;
		}
		SongInformation info = new SongInformation(model);
		upsertInformationOnConnection(conn, info);
	}

	static void upsertInformationOnConnection(Connection conn, SongInformation info) throws SQLException {
		if (info == null || info.getSha256() == null || info.getSha256().isEmpty()) {
			return;
		}
		String sha = info.getSha256();
		long chartId = -1L;
		try (PreparedStatement updateChart = conn.prepareStatement(
				"UPDATE chart SET has_info = 1, n = ?, ln = ?, s = ?, ls = ?, total = ?, "
						+ "density = ?, peakdensity = ?, enddensity = ?, mainbpm = ? WHERE sha256 = ?")) {
			updateChart.setInt(1, info.getN());
			updateChart.setInt(2, info.getLn());
			updateChart.setInt(3, info.getS());
			updateChart.setInt(4, info.getLs());
			updateChart.setDouble(5, info.getTotal());
			updateChart.setDouble(6, info.getDensity());
			updateChart.setDouble(7, info.getPeakdensity());
			updateChart.setDouble(8, info.getEnddensity());
			updateChart.setDouble(9, info.getMainbpm());
			SongLibV2Schema.bindHash(updateChart, 10, sha, 64);
			int updated = updateChart.executeUpdate();
			if (updated == 0) {
				try (PreparedStatement insertChart = conn.prepareStatement(
						"INSERT OR IGNORE INTO chart (sha256, has_info, n, ln, s, ls, total, "
								+ "density, peakdensity, enddensity, mainbpm) VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
					SongLibV2Schema.bindHash(insertChart, 1, sha, 64);
					insertChart.setInt(2, info.getN());
					insertChart.setInt(3, info.getLn());
					insertChart.setInt(4, info.getS());
					insertChart.setInt(5, info.getLs());
					insertChart.setDouble(6, info.getTotal());
					insertChart.setDouble(7, info.getDensity());
					insertChart.setDouble(8, info.getPeakdensity());
					insertChart.setDouble(9, info.getEnddensity());
					insertChart.setDouble(10, info.getMainbpm());
					insertChart.executeUpdate();
				}
			}
		}

		try (PreparedStatement lookup = conn.prepareStatement("SELECT chart_id FROM chart WHERE sha256 = ?")) {
			SongLibV2Schema.bindHash(lookup, 1, sha, 64);
			try (ResultSet rs = lookup.executeQuery()) {
				if (rs.next()) {
					chartId = rs.getLong(1);
				}
			}
		}
		if (chartId <= 0L) {
			return;
		}
		byte[] blob = ChartGraphCodec.encode(info);
		try (PreparedStatement upsertGraph = conn.prepareStatement(
				"INSERT OR REPLACE INTO chart_graph (chart_id, fmt, graph_blob) VALUES (?, ?, ?)")) {
			upsertGraph.setLong(1, chartId);
			upsertGraph.setInt(2, ChartGraphCodec.FORMAT_VERSION);
			upsertGraph.setBytes(3, blob);
			upsertGraph.executeUpdate();
		}
	}

	@Override
	public synchronized void endUpdate() {
		if (updateConn == null) {
			return;
		}
		try {
			updateConn.commit();
		} catch (SQLException e) {
			Logger.getGlobal().severe("songlib_v2 information endUpdate commit failed: " + e.getMessage());
			try {
				updateConn.rollback();
			} catch (SQLException ignored) {
			}
		} finally {
			closeUpdateConnQuietly();
		}
		checkpointWal();
	}

	private void closeUpdateConnQuietly() {
		if (updateConn != null) {
			try {
				updateConn.close();
			} catch (SQLException ignored) {
			}
			updateConn = null;
		}
	}

	private void checkpointWal() {
		if (owner != null) {
			owner.checkpointWal();
			return;
		}
		if (dbPath == null || closed.get()) {
			return;
		}
		try (Connection conn = ds.getConnection();
			 Statement stmt = conn.createStatement();
			 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
			if (rs.next()) {
				rs.getInt(1);
			}
		} catch (SQLException e) {
			Logger.getGlobal().fine("songlib_v2 WAL checkpoint skipped: " + e.getMessage());
		}
	}

	@Override
	public synchronized void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		closeUpdateConnQuietly();
		if (ownsPool) {
			if (dbPath != null) {
				try (Connection conn = ds.getConnection();
					 Statement stmt = conn.createStatement();
					 ResultSet rs = stmt.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
					if (rs.next()) {
						rs.getInt(1);
					}
				} catch (SQLException e) {
					Logger.getGlobal().fine("songlib_v2 WAL checkpoint skipped on close: " + e.getMessage());
				}
			}
			ds.close();
		}
	}
}
