package bms.player.beatoraja.select;

import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.FolderBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;

import java.util.Comparator;
import java.util.Objects;

/**
 * バーのソートアルゴリズム
 *
 * @author exch
 */
public enum BarSorter {

	/**
	 * 楽曲/タイトル名ソート
	 */
	TITLE((o1, o2) -> {
		if (!(o1 instanceof SongBar || o1 instanceof FolderBar) && !(o2 instanceof SongBar || o2 instanceof FolderBar)) {
			return 0;
		}
		if (!(o1 instanceof SongBar || o1 instanceof FolderBar)) {
			return 1;
		}
		if (!(o2 instanceof SongBar || o2 instanceof FolderBar)) {
			return -1;
		}

		if((o1 instanceof SongBar && o2 instanceof SongBar)){
			//タイトルの比較値を変数で保持
			int title_compare;
			title_compare = ((SongBar)o1).getSongData().getTitle().compareToIgnoreCase(((SongBar)o2).getSongData().getTitle());

			if(title_compare == 0){ //タイトルが一致
				return Integer.compare(((SongBar)o1).getSongData().getDifficulty(), ((SongBar)o2).getSongData().getDifficulty());
			}else{ //タイトルが不一致
				return title_compare;
			}
		}else{
			return o1.getTitle().compareToIgnoreCase(o2.getTitle()) ;
		}
	}),
	/**
	 * アーティスト名ソート
	 */
	ARTIST((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (!((SongBar)o1).existsSong() && !((SongBar)o2).existsSong()) {
			return 0;
		}
		if (!((SongBar)o1).existsSong()) {
			return 1;
		}
		if (!((SongBar)o2).existsSong()) {
			return -1;
		}
		return ((SongBar)o1).getSongData().getArtist().compareToIgnoreCase(((SongBar)o2).getSongData().getArtist());
	}),
	/**
	 * 楽曲のBPMソート
	 */
	BPM((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (!((SongBar)o1).existsSong() && !((SongBar)o2).existsSong()) {
			return 0;
		}
		if (!((SongBar)o1).existsSong()) {
			return 1;
		}
		if (!((SongBar)o2).existsSong()) {
			return -1;
		}
		return Integer.compare(((SongBar) o1).getSongData().getMaxbpm(), ((SongBar) o2).getSongData().getMaxbpm());
	}),
	/**
	 * 楽曲の長さソート
	 */
	LENGTH((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (!((SongBar)o1).existsSong() && !((SongBar)o2).existsSong()) {
			return 0;
		}
		if (!((SongBar)o1).existsSong()) {
			return 1;
		}
		if (!((SongBar)o2).existsSong()) {
			return -1;
		}
		return Integer.compare(((SongBar) o1).getSongData().getLength(), ((SongBar) o2).getSongData().getLength());
	}),
	/**
	 * レベルソート
	 */
	LEVEL((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (!((SongBar)o1).existsSong() && !((SongBar)o2).existsSong()) {
			return 0;
		}
		if (!((SongBar)o1).existsSong()) {
			return 1;
		}
		if (!((SongBar)o2).existsSong()) {
			return -1;
		}

		//levelが同じ場合はDifficultyでソート
		final int levelSort = Integer.compare(((SongBar) o1).getSongData().getLevel(), ((SongBar) o2).getSongData().getLevel());
		if(levelSort == 0){
			return Integer.compare(((SongBar)o1).getSongData().getDifficulty(), ((SongBar)o2).getSongData().getDifficulty());
		}else{
			return levelSort;
		}
	}),
	/**
	 * クリアランプソート
	 */
	CLEAR((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (o1.getScore() == null && o2.getScore() == null) {
			return 0;
		}
		if (o1.getScore() == null) {
			return 1;
		}
		if (o2.getScore() == null) {
			return -1;
		}
		return o1.getScore().getClear() - o2.getScore().getClear();
	}),
	/**
	 * スコアレートソート
	 */
	SCORE((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		final int n1 = o1.getScore() != null ? o1.getScore().getNotes() : 0;
		final int n2 = o2.getScore() != null ? o2.getScore().getNotes() : 0;
		if (n1 == 0 && n2 == 0) {
			return 0;
		}
		if (n1 == 0) {
			return 1;
		}
		if (n2 == 0) {
			return -1;
		}
		return Float.compare(
				o1.getScore().getRuleMaxScore() > 0 ? (float) o1.getScore().getRuleScore() / o1.getScore().getRuleMaxScore() : 0,
				o2.getScore().getRuleMaxScore() > 0 ? (float) o2.getScore().getRuleScore() / o2.getScore().getRuleMaxScore() : 0
		);
	}),
	/**
	 * ミスカウントソート
	 */
	MISSCOUNT((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (o1.getScore() == null && o2.getScore() == null) {
			return 0;
		}
		if (o1.getScore() == null) {
			return 1;
		}
		if (o2.getScore() == null) {
			return -1;
		}
		return Integer.compare(o1.getScore().getMinbp(), o2.getScore().getMinbp());
	}),
	/**
	 * Durationソート
	 */
	DURATION((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		
		final boolean existsDuration1 = (o1.getScore() != null && o1.getScore().getAvgjudge() != Long.MAX_VALUE);
		final boolean existsDuration2 = (o2.getScore() != null && o2.getScore().getAvgjudge() != Long.MAX_VALUE);
		if (!existsDuration1 && !existsDuration2) {
			return 0;
		}
		if (!existsDuration1) {
			return 1;
		}
		if (!existsDuration2) {
			return -1;
		}
		return Long.compare(o1.getScore().getAvgjudge(), o2.getScore().getAvgjudge());
	}),
	/**
	 * 最終更新日時ソート
	 */
	LASTUPDATE((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if (o1.getScore() == null && o2.getScore() == null) {
			return 0;
		}
		if (o1.getScore() == null) {
			return 1;
		}
		if (o2.getScore() == null) {
			return -1;
		}
		return Long.compare(o1.getScore().getDate(), o2.getScore().getDate());
	}),
	/**
	 * 最近プレイ日時降順ソート（未プレイ・日時0以下は末尾）
	 */
	RECENT_PLAYED((o1, o2) -> {
		final int type1 = recentPlayedTypeRank(o1);
		final int type2 = recentPlayedTypeRank(o2);
		if (type1 != type2) {
			return Integer.compare(type1, type2);
		}
		if (type1 == 0) {
			final SongBar s1 = (SongBar) o1;
			final SongBar s2 = (SongBar) o2;
			final long d1 = s1.getScore() != null ? s1.getScore().getDate() : 0L;
			final long d2 = s2.getScore() != null ? s2.getScore().getDate() : 0L;
			final boolean p1 = d1 > 0L;
			final boolean p2 = d2 > 0L;
			if (p1 != p2) {
				return p1 ? -1 : 1;
			}
			if (p1) {
				final int dateCmp = Long.compare(d2, d1);
				if (dateCmp != 0) {
					return dateCmp;
				}
			}
			final SongData sd1 = s1.getSongData();
			final SongData sd2 = s2.getSongData();
			final String t1 = Objects.toString(sd1 != null ? sd1.getTitle() : null, "");
			final String t2 = Objects.toString(sd2 != null ? sd2.getTitle() : null, "");
			final int titleCmp = t1.compareToIgnoreCase(t2);
			if (titleCmp != 0) {
				return titleCmp;
			}
			final int diffCmp = Integer.compare(sd1 != null ? sd1.getDifficulty() : 0, sd2 != null ? sd2.getDifficulty() : 0);
			if (diffCmp != 0) {
				return diffCmp;
			}
			return songTieBreakKey(sd1).compareToIgnoreCase(songTieBreakKey(sd2));
		}
		final String t1 = Objects.toString(o1 != null ? o1.getTitle() : null, "");
		final String t2 = Objects.toString(o2 != null ? o2.getTitle() : null, "");
		return t1.compareToIgnoreCase(t2);
	}),
	RIVALCOMPARE_CLEAR((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		if ((o1.getScore() == null || o1.getRivalScore() == null) && (o2.getScore() == null || o2.getRivalScore() == null)) {
			return 0;
		}
		if (o1.getScore() == null || o1.getRivalScore() == null) {
			return 1;
		}
		if (o2.getScore() == null || o2.getRivalScore() == null) {
			return -1;
		}
		return (o1.getScore().getClear() - o1.getRivalScore().getClear()) - (o2.getScore().getClear() - o2.getRivalScore().getClear());
	}),
	RIVALCOMPARE_SCORE((o1, o2) -> {
		if (!(o1 instanceof SongBar) || !(o2 instanceof SongBar)) {
			return TITLE.sorter.compare(o1, o2);
		}
		final int n1 = o1.getScore() != null ? o1.getScore().getNotes() : 0;
		final int n2 = o2.getScore() != null ? o2.getScore().getNotes() : 0;
		final int r1 = o1.getRivalScore() != null ? o1.getRivalScore().getNotes() : 0;
		final int r2 = o2.getRivalScore() != null ? o2.getRivalScore().getNotes() : 0;
		if ((n1 == 0 || r1 == 0) && (n2 == 0 || r2 == 0)) {
			return 0;
		}
		if (n1 == 0 || r1 == 0) {
			return 1;
		}
		if (n2 == 0 || r2 == 0) {
			return -1;
		}
		return Float.compare(
				(float) o1.getScore().getExscore() / n1 - (float) o1.getRivalScore().getExscore() / r1,
				(float) o2.getScore().getExscore() / n2 - (float) o2.getRivalScore().getExscore() / r2
		);
	}),
	;
	
	public static final BarSorter[] defaultSorter = {TITLE, ARTIST, BPM, LENGTH, LEVEL, CLEAR, SCORE, MISSCOUNT};

	public static final BarSorter[] allSorter = BarSorter.values();

	/**
	 * Returns {@code true} when sort order depends on player or rival score/lamp/play metadata
	 * (requiring an in-place re-sort after returning from play).
	 */
	public boolean isScoreDependent() {
		return switch (this) {
			case TITLE, ARTIST, BPM, LENGTH, LEVEL -> false;
			case CLEAR, SCORE, MISSCOUNT, DURATION, LASTUPDATE, RECENT_PLAYED, RIVALCOMPARE_CLEAR, RIVALCOMPARE_SCORE -> true;
		};
	}

	private static int recentPlayedTypeRank(Bar bar) {
		if (bar instanceof SongBar) {
			return 0;
		}
		if (bar instanceof FolderBar) {
			return 1;
		}
		return 2;
	}

	private static String songTieBreakKey(SongData sd) {
		if (sd == null) {
			return "";
		}
		if (sd.getSha256() != null && !sd.getSha256().isEmpty()) {
			return sd.getSha256();
		}
		if (sd.getMd5() != null && !sd.getMd5().isEmpty()) {
			return sd.getMd5();
		}
		return Objects.toString(sd.getPath(), "");
	}

	/**
	 * ソート名称
	 */
	public final Comparator<Bar> sorter;

	private BarSorter(Comparator<Bar> sorter) {
		this.sorter = (first, second) -> {
			boolean firstMissing = first instanceof SongBar song && !song.existsSong();
			boolean secondMissing = second instanceof SongBar song && !song.existsSong();
			if (firstMissing && secondMissing) {
				return Objects.toString(first.getTitle(), "").compareToIgnoreCase(Objects.toString(second.getTitle(), ""));
			}
			if (firstMissing != secondMissing) {
				return firstMissing ? 1 : -1;
			}
			return sorter.compare(first, second);
		};
	}
}
