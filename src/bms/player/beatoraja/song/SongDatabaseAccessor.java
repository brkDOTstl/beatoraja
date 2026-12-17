package bms.player.beatoraja.song;

/**
 * 楽曲データベースへのアクセスインターフェイス
 * 
 * @author exch
 */
public interface SongDatabaseAccessor {
	default SongData[] getAllSongDatas() { return getSongDatasByText(""); }

	/**
	 * 楽曲を取得する
	 * 
	 * @param key
	 *            属性
	 * @param value
	 *            属性値
	 * @return 検索結果
	 */
	public SongData[] getSongDatas(String key, String value);

	/**
	 * MD5/SHA256で指定した楽曲をまとめて取得する
	 * 
	 * @param hashes
	 *            楽曲のハッシュ
	 * @return
	 */
	public SongData[] getSongDatas(String[] hashes);

	/**
	 * スコアデータベース、スコアログデータベース、譜面情報データベースを跨いでSQLで問い合わせを行う
	 * 
	 * @param sql
	 *            SQL
	 * @param score
	 *            スコアデータベースのパス
	 * @param scorelog
	 *            スコアログデータベースのパス
	 * @param info
	 *            譜面情報データベースのパス
	 * @return
	 */
	public SongData[] getSongDatas(String sql, String score, String scorelog, String info);
	default SongData[] getSongDatasForScoring(String sql, String score, String scorelog, String info, int lnmode) {
		return getSongDatas(sql, score, scorelog, info);
	}
	record ScoringSource(String rule, String score, String scorelog) {}
	record ScoringRuleAssignment(String rule, Integer mode) {}
	default SongData[] getSongDatasForScoring(String sql, java.util.List<ScoringSource> sources,
			java.util.function.Function<SongData, ScoringRuleAssignment> resolver, String info, int lnmode) {
		if (sources == null || sources.isEmpty()) {
			return SongData.EMPTY;
		}
		var rules = new java.util.HashMap<String, String>();
		var modes = new java.util.HashMap<String, Integer>();
		for (var song : getAllSongDatas()) {
			var assignment = resolver != null ? resolver.apply(song) : null;
			if (assignment != null && assignment.rule() != null) {
				rules.put(song.getSha256(), assignment.rule());
				modes.put(song.getSha256(), assignment.mode());
			}
		}
		return getSongDatasForScoring(sql, sources, rules, modes, info, lnmode);
	}
	default SongData[] getSongDatasForScoring(String sql, java.util.List<ScoringSource> sources,
			java.util.Map<String, String> rules, java.util.Map<String, Integer> modes, String info, int lnmode) {
		return getSongDatasForScoring(sql, sources, rules, info, lnmode);
	}
	default SongData[] getSongDatasForScoring(String sql, java.util.List<ScoringSource> sources,
			java.util.Map<String, String> rules, String info, int lnmode) {
		var results = new java.util.LinkedHashMap<String, SongData>();
		for (var source : sources) for (var song : getSongDatasForScoring(sql, source.score(), source.scorelog(), info, lnmode)) {
			if (source.rule().equals(rules.get(song.getSha256()))) results.put(song.getSha256() + song.getPath(), song);
		}
		return results.values().toArray(SongData[]::new);
	}

	public void setSongDatas(SongData[] songs);

	public default void setSongReviews(SongData[] songs) {
		setSongDatas(songs);
	}

	/** Updates the current player's review level without modifying song metadata. */
	default boolean setSongReviewLevel(SongData song, double level) {
		return false;
	}

	default bms.player.beatoraja.ir.IRReviewState getIRReview(String account, String sha256, int lnmode) { return null; }

	default void setIRReview(String account, bms.player.beatoraja.ir.IRReviewState state) { }

	default SongReview getSongReview(String sha256) {
		return null;
	}

	public SongData[] getSongDatasByText(String text);

	/**
	 * 楽曲を取得する
	 * 
	 * @param key
	 *            属性
	 * @param value
	 *            属性値
	 * @return 検索結果
	 */
	public FolderData[] getFolderDatas(String key, String value);

	/**
	 * データベースを更新する
	 * 
	 * @param updatepath
	 *            更新するフォルダのパス。全更新する場合はnull
	 * @param updateAll
	 *            更新の必要がないものも更新するかどうか
	 */
	public void updateSongDatas(String updatepath, String[] bmsroot, boolean updateAll, SongInformationAccessor info);

	/**
	 * 進捗の確認、中断、書き込みの保留ができる更新。呼び出したスレッドで行う。
	 *
	 * Updates on the calling thread; {@code task} reports progress, cancels, and holds writes back.
	 *
	 * @return 最後まで更新したら true。中断、失敗なら false / true when completed, false when cancelled or failed
	 */
	default boolean updateSongDatas(SongUpdateTask task, SongInformationAccessor info) {
		try {
			updateSongDatas(task.path(), task.bmsroot(), task.isRebuild(), info);
			return true;
		} finally {
			task.phase(SongUpdateTask.Phase.ENDED);
		}
	}

	/**
	 * Missing-resource details of a chart, or null when nothing is missing,
	 * the chart is unchecked, or this database does not record them.
	 */
	default ResourceCheck getResourceCheck(String path) {
		return null;
	}

	/** Stores a check result and the matching song.content flags. */
	default void setResourceCheck(String path, ResourceCheck check) {
	}

	/** Paths of charts whose resources have not been checked yet. */
	default java.util.List<String> getResourceUncheckedPaths(int limit) {
		return java.util.Collections.emptyList();
	}

	/**
	 * Checks up to {@code limit} charts not yet checked (rows of databases
	 * created before the check existed). Returns how many were processed; 0
	 * when none are left.
	 */
	default int checkUncheckedResources(int limit) {
		return 0;
	}

	/** As above, but pauses, also between checking and writing, while {@code held} is true. */
	default int checkUncheckedResources(int limit, java.util.function.BooleanSupplier held) {
		return checkUncheckedResources(limit);
	}

	/** Number of charts whose resources have not been checked yet. */
	default int countUncheckedResourceSongs() {
		return 0;
	}

	/**
	 * Monotonically incremented whenever song metadata or per-player song review flags
	 * (visibility, favorites, review levels, folder rescans) are persisted through this accessor.
	 * Used by {@code BarManager.refreshAfterResult} to detect mutations made outside the song select screen.
	 */
	default long getSongMetadataRevision() {
		return 0L;
	}

	/**
	 * Batch equivalent of {@code getSongDatas("parent", p)} across multiple parent CRCs.
	 */
	default SongData[] getSongDatasByParents(String[] parents) {
		if (parents == null || parents.length == 0) {
			return SongData.EMPTY;
		}
		var results = new java.util.ArrayList<SongData>();
		for (String parent : parents) {
			if (parent == null || parent.isEmpty()) {
				continue;
			}
			java.util.Collections.addAll(results, getSongDatas("parent", parent));
		}
		return results.toArray(SongData[]::new);
	}

	/**
	 * Batch equivalent of {@code getSongDatas("folder", f)} across multiple folder CRCs.
	 */
	default SongData[] getSongDatasByFolders(String[] folders) {
		if (folders == null || folders.length == 0) {
			return SongData.EMPTY;
		}
		var results = new java.util.ArrayList<SongData>();
		for (String folder : folders) {
			if (folder == null || folder.isEmpty()) {
				continue;
			}
			java.util.Collections.addAll(results, getSongDatas("folder", folder));
		}
		return results.toArray(SongData[]::new);
	}

	/**
	 * Stable fingerprint of the persistent song database used to validate the on-disk folder-lamp cache.
	 * Returns {@code null} when the database is non-persistent, unreadable, or has an uncheckpointed non-empty
	 * {@code -wal} file.
	 */
	default String getFolderLampFingerprint() {
		return null;
	}

	/**
	 * Zero-SQL file/header stamp of the persistent song database used to detect drift without running SQL.
	 * Returns {@code null} when non-persistent, unreadable, or a non-empty {@code -wal} file exists.
	 */
	default String getFolderLampQuickStamp() {
		return null;
	}

	/** Number of charts with a missing #WAV or #BMP file. */
	default int countMissingResourceSongs() {
		return 0;
	}
}
