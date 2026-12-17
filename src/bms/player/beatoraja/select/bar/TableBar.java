package bms.player.beatoraja.select.bar;

import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableDataAccessor;
import bms.player.beatoraja.select.*;
import bms.player.beatoraja.song.SongData;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * 難易度表バー
 *
 * @author exch
 */
public class TableBar extends DirectoryBar {
	/**
	 * 難易度表データ
	 */
	private TableData td;
	/**
	 * 難易度表レベルバー
	 */
    private HashBar[] levels;
    /**
     * 難易度表コースバー
     */
    private GradeBar[] grades;
    /**
     * レベルバー+コースバー
     */
    private Bar[] children;
    private final TableDataAccessor.TableAccessor tr;

    public TableBar(MusicSelector selector, TableData td, TableDataAccessor.TableAccessor tr) {
    	super(selector);
        this.tr = tr;
        setTableData(td);
    }

    @Override
    public final String getTitle() {
        return td.getName();
    }

	public String getUrl() {
		return td.getUrl();
	}

    public TableDataAccessor.TableAccessor getAccessor() {
    	return tr;
    }

    public void setTableData(TableData td) {
    	this.td = td;
		final String tableKey = (td.getUrl() != null && !td.getUrl().isEmpty())
				? td.getUrl()
				: (td.getName() != null ? td.getName() : "");
		final TableData.TableFolder[] folders = td.getFolder();
		final Map<String, Integer> seenLevelNames = new HashMap<>(Math.max(16, folders.length * 2));
		levels = new HashBar[folders.length];
		for (int i = 0; i < folders.length; i++) {
			TableData.TableFolder folder = folders[i];
			HashBar hb = new HashBar(selector, folder.getName(), folder.getSong());
			String levelName = folder.getName() != null ? folder.getName() : "";
			int dupCount = seenLevelNames.merge(levelName, 1, Integer::sum);
			hb.setNodeKey("hash:" + tableKey + "/" + levelName + (dupCount > 1 ? "#" + dupCount : ""));
			levels[i] = hb;
		}
		final CourseData[] courses = td.getCourse();
		Set<String> hashset = Stream.of(courses).flatMap(course -> Stream.of(course.getSong()))
				.map(song -> song.getSha256().length() > 0 ? song.getSha256() : song.getMd5()).collect(Collectors.toSet());
		final SongData[] songs = selector.getSongDatabase().getSongDatas(hashset.toArray(new String[hashset.size()]));
		int capacity = Math.max(16, songs.length * 2);
		Map<String, Integer> md5FirstIndex = new HashMap<>(capacity);
		Map<String, Integer> shaFirstIndex = new HashMap<>(capacity);
		for (int i = 0; i < songs.length; i++) {
			SongData sd = songs[i];
			if (sd == null) {
				continue;
			}
			String md5 = sd.getMd5();
			if (md5 != null && !md5.isEmpty()) {
				md5FirstIndex.putIfAbsent(md5, i);
			}
			String sha = sd.getSha256();
			if (sha != null && !sha.isEmpty()) {
				shaFirstIndex.putIfAbsent(sha, i);
			}
		}

		grades = Stream.of(courses).map(course -> {
			SongData[] songlist = course.getSong();
			for (int j = 0;j < songlist.length;j++) {
				final SongData hash = songlist[j];
				SongData sd = SongBar.findFirstMatchingSong(songs, md5FirstIndex, shaFirstIndex, hash);
				if (sd != null) {
					sd.merge(hash);
					songlist[j] = sd;
				}
			}
			return new GradeBar(course);
		}).toArray(GradeBar[]::new);

		children = Stream.concat(Stream.of(levels), Stream.of(grades)).toArray(Bar[]::new);
    }

    public HashBar[] getLevels() {
        return levels;
    }

    public GradeBar[] getGrades() {
        return grades;
    }

    @Override
    public Bar[] getChildren() {
    	return children;
    }
}
