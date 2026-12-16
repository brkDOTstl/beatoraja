package bms.player.beatoraja.select.bar;

import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.song.SongData;
import com.badlogic.gdx.graphics.Pixmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 楽曲バー
 *
 * @author exch
 */
public class SongBar extends SelectableBar {
    /**
     * 楽曲データ
     */
    private final SongData song;
    /**
     * バナーデータ
     */
    private Pixmap banner;
    /**
     * ステージファイルデータ
     */
    private Pixmap stagefile;

    public SongBar(SongData song) {
        this.song = song;
    }

    public final SongData getSongData() {
        return song;
    }

    public final boolean existsSong() {
    	return song.getPath() != null;
    }

    public Pixmap getBanner() {
        return banner;
    }

    public void setBanner(Pixmap banner) {
    	this.banner = banner;
    }

    public Pixmap getStagefile() {
        return stagefile;
    }

    public void setStagefile(Pixmap stagefile) {
    	this.stagefile = stagefile;
    }

    @Override
    public final String getTitle() {
        return song.getFullTitle();
    }

    public int getLamp(boolean isPlayer) {
    	final ScoreData score = isPlayer ? getScore() : getRivalScore();
        if (score != null) {
            return score.getClear();
        }
        return 0;
    }

    /**
     * SongData配列をSongBar配列に変換する
     * @param songs SongData配列
     * @return SongBar配列
     */
    public static SongBar[] toSongBarArray(SongData[] songs) {
        // 重複除外
        // remove duplicates by sha256
        ArrayList<SongData> filteredSongs = new ArrayList<>(Arrays.stream(songs).collect(
                Collectors.toMap(SongData::getSha256, p -> p, (p, q) -> p, LinkedHashMap::new)).values());
        // remove null
        filteredSongs.removeAll(Collections.singleton(null));

        int count = filteredSongs.size();
        SongBar[] result = new SongBar[count--];
        for(SongData song : filteredSongs) {
            if(song != null) {
                result[count--] = new SongBar(song);
            }
        }
        return result;
    }

    protected static SongBar[] toSongBarArray(SongData[] songs, SongData[] elements) {
        SongBar[] result = new SongBar[elements.length];
        if (songs == null || songs.length == 0) {
            for (int i = 0; i < elements.length; i++) {
                SongData element = elements[i];
                element.setPath(null);
                result[i] = new SongBar(element);
            }
            return result;
        }
        int capacity = Math.max(16, songs.length * 2);
        Map<String, Integer> md5FirstIndex = new HashMap<>(capacity);
        Map<String, Integer> shaFirstIndex = new HashMap<>(capacity);
        for (int i = 0; i < songs.length; i++) {
            SongData song = songs[i];
            if (song == null) {
                continue;
            }
            String md5 = song.getMd5();
            if (md5 != null && !md5.isEmpty()) {
                md5FirstIndex.putIfAbsent(md5, i);
            }
            String sha = song.getSha256();
            if (sha != null && !sha.isEmpty()) {
                shaFirstIndex.putIfAbsent(sha, i);
            }
        }
        for (int i = 0; i < elements.length; i++) {
            SongData element = elements[i];
            element.setPath(null);

            SongData song = findFirstMatchingSong(songs, md5FirstIndex, shaFirstIndex, element);
            if (song != null) {
                element.setPath(song.getPath());
                song.merge(element);
                result[i] = new SongBar(song);
            } else {
                result[i] = new SongBar(element);
            }
        }
        return result;
    }

    static SongData findFirstMatchingSong(
            SongData[] songs,
            Map<String, Integer> md5FirstIndex,
            Map<String, Integer> shaFirstIndex,
            SongData element) {
        Integer md5Idx = null;
        String md5 = element.getMd5();
        if (md5 != null && !md5.isEmpty()) {
            md5Idx = md5FirstIndex.get(md5);
        }
        Integer shaIdx = null;
        String sha = element.getSha256();
        if (sha != null && !sha.isEmpty()) {
            shaIdx = shaFirstIndex.get(sha);
        }
        int bestIdx;
        if (md5Idx == null) {
            if (shaIdx == null) {
                return null;
            }
            bestIdx = shaIdx;
        } else if (shaIdx == null) {
            bestIdx = md5Idx;
        } else {
            bestIdx = Math.min(md5Idx, shaIdx);
        }
        return songs[bestIdx];
    }
}
