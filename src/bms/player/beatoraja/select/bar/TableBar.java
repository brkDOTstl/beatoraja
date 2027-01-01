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

    public TableData getTableData() {
        return td;
    }

    /** Immutable staged snapshot of a table's levels, grades, and children ready for atomic publication. */
    public record PreparedTableData(TableData td, HashBar[] levels, GradeBar[] grades, Bar[] children) {
    }

    /**
     * Builds all levels, resolved course {@link GradeBar}s, and children for {@code td} without mutating
     * this {@link TableBar} or {@code td}'s course arrays, so a database error never leaves half-updated state
     * and subsequent {@link TableData#shrink()} during disk serialization cannot strip resolved paths from grades.
     */
    public PreparedTableData prepareTableData(TableData td) {
		Objects.requireNonNull(td, "td");
		final String tableKey = (td.getUrl() != null && !td.getUrl().isEmpty())
				? td.getUrl()
				: (td.getName() != null ? td.getName() : "");
		final TableData.TableFolder[] folders = td.getFolder() != null ? td.getFolder() : TableData.TableFolder.EMPTY;
		final Map<String, Integer> seenLevelNames = new HashMap<>(Math.max(16, folders.length * 2));
		final HashBar[] nextLevels = new HashBar[folders.length];
		for (int i = 0; i < folders.length; i++) {
			TableData.TableFolder folder = folders[i];
			HashBar hb = new HashBar(selector, folder.getName(), folder.getSong());
			String levelName = folder.getName() != null ? folder.getName() : "";
			int dupCount = seenLevelNames.merge(levelName, 1, Integer::sum);
			hb.setNodeKey("hash:" + tableKey + "/" + levelName + (dupCount > 1 ? "#" + dupCount : ""));
			nextLevels[i] = hb;
		}
		final CourseData[] courses = td.getCourse() != null ? td.getCourse() : CourseData.EMPTY;
		final Set<String> hashset = Stream.of(courses).flatMap(course -> Stream.of(course.getSong()))
				.map(song -> song.getSha256().length() > 0 ? song.getSha256() : song.getMd5()).collect(Collectors.toSet());
		final SongData[] songs = hashset.isEmpty()
				? SongData.EMPTY
				: selector.getSongDatabase().getSongDatas(hashset.toArray(new String[hashset.size()]));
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

		final GradeBar[] nextGrades = Stream.of(courses).map(course -> {
			SongData[] rawSongs = course.getSong();
			SongData[] resolvedSongs = new SongData[rawSongs.length];
			for (int j = 0; j < rawSongs.length; j++) {
				final SongData hash = rawSongs[j];
				SongData sd = SongBar.findFirstMatchingSong(songs, md5FirstIndex, shaFirstIndex, hash);
				if (sd != null) {
					sd.merge(hash);
					resolvedSongs[j] = sd;
				} else {
					resolvedSongs[j] = hash;
				}
			}
			CourseData resolvedCourse = new CourseData();
			resolvedCourse.setName(course.getName());
			resolvedCourse.setSong(resolvedSongs);
			resolvedCourse.setConstraint(course.getConstraint());
			resolvedCourse.setTrophy(course.getTrophy());
			resolvedCourse.setRelease(course.isRelease());
			return new GradeBar(resolvedCourse);
		}).toArray(GradeBar[]::new);

		final Bar[] nextChildren = Stream.concat(Stream.of(nextLevels), Stream.of(nextGrades)).toArray(Bar[]::new);
		return new PreparedTableData(td, nextLevels, nextGrades, nextChildren);
    }

    /** Atomically publishes a previously prepared snapshot onto this {@link TableBar}. */
    public void commitTableData(PreparedTableData prepared) {
		Objects.requireNonNull(prepared, "prepared");
		this.td = prepared.td();
		this.levels = prepared.levels();
		this.grades = prepared.grades();
		this.children = prepared.children();
    }

    public void setTableData(TableData td) {
		commitTableData(prepareTableData(td));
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
