package bms.player.beatoraja.select;

import static bms.player.beatoraja.SystemSoundManager.SoundType.FOLDER_CLOSE;

import java.io.BufferedInputStream;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.stream.Stream;

import bms.player.beatoraja.select.RandomCourseData;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.ObjectMap;
import com.badlogic.gdx.utils.Queue;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import bms.player.beatoraja.*;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.CourseData.TrophyData;
import bms.player.beatoraja.external.BMSSearchAccessor;
import bms.player.beatoraja.ir.IRChartData;
import bms.player.beatoraja.ir.IRCourseData;
import bms.player.beatoraja.ir.IRTableData;
import bms.player.beatoraja.select.bar.*;
import bms.player.beatoraja.select.bar.ExecutableBar.RandomFolder;
import bms.player.beatoraja.skin.property.EventFactory.EventType;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongInformationAccessor;

/**
 * 楽曲バー管理用クラス
 *
 * @author exch
 */
public final class BarManager {
	
	private final MusicSelector select;
	/**
	 * 難易度表バー一覧
	 */
	private TableBar[] tables = new TableBar[0];
	private TableBar localTable;
	private DirectoryBar openLocalTable;
	private final IRTableLoader irTables = new IRTableLoader();
	private boolean disposed;
	private boolean suspended;

	private Bar[] commands;
	
	private TableBar courses;

	private HashBar[] favorites = new HashBar[0];

	/**
	 * 現在のフォルダ階層
	 */
	private final Queue<DirectoryBar> dir = new Queue<>();
	private String dirString = "";
	/**
	 * 現在表示中のバー一覧
	 */
	Bar[] currentsongs;
	/**
	 * 選択中のバーのインデックス
	 */
	int selectedindex;

	/**
	 * 各階層のフォルダを開く元となったバー
	 */
	private final Queue<Bar> sourcebars = new Queue<>();

	// jsonで定義したrandom bar (folder)
	private List<RandomFolder> randomFolderList;

	// システム側で挿入されるルートフォルダ (OrderedMap extends ObjectMap for deterministic order + reflection compat)
	private final com.badlogic.gdx.utils.OrderedMap<String, Bar> appendFolders = new com.badlogic.gdx.utils.OrderedMap<String, Bar>();
	/**
	 * 検索結果バー一覧
	 */
	private final Array<SearchWordBar> search = new Array<SearchWordBar>();
	/**
	 * ランダムコース結果バー一覧
	 */
	private final Array<RandomCourseResult> randomCourseResult = new Array<>();

	static final int MAX_CURSOR_MEMORY_ENTRIES = 256;

	record CursorState(String sha256, String md5, Class<? extends Bar> barClass, String identity, String title) {
	}

	private LinkedHashMap<String, CursorState> cursorMemory = createCursorMemory();

	private static LinkedHashMap<String, CursorState> createCursorMemory() {
		return new LinkedHashMap<>(128, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, CursorState> eldest) {
				return size() > MAX_CURSOR_MEMORY_ENTRIES;
			}
		};
	}

	private LinkedHashMap<String, CursorState> cursorMemory() {
		LinkedHashMap<String, CursorState> map = this.cursorMemory;
		if (map == null) {
			map = createCursorMemory();
			this.cursorMemory = map;
		}
		return map;
	}

	private boolean structureDirty = true;
	private long lastSongMetadataRevision = -1L;
	private boolean currentDirIsSortable = true;
	private int leadingExecutableCount = 0;
	private boolean hasScoreFilteredRandomFolder = false;
	private volatile bms.player.beatoraja.mod.ModSelectFilter modSelectFilter;

	public void setModSelectFilter(bms.player.beatoraja.mod.ModSelectFilter filter) {
		this.modSelectFilter = filter;
	}

	public bms.player.beatoraja.mod.ModSelectFilter getModSelectFilter() {
		return modSelectFilter;
	}

	BarContentsLoaderThread loader;
	private BarContentsLoaderThread initialLoader;

	public BarManager(MusicSelector select) {
		this.select = select;
	}
	
	void init() {
		TableDataAccessor tdaccessor = new TableDataAccessor(select.resource.getConfig().getTablepath());

		TableData[] unsortedtables = tdaccessor.readAllExcept(LocalTableFile.FILE_NAME);
		final List<TableData> sortedtables = new ArrayList<TableData>(unsortedtables.length);
		
		for(String url : select.resource.getConfig().getTableURL()) {
			for(int i = 0;i < unsortedtables.length;i++) {
				final TableData td = unsortedtables[i];
				if(td != null && url.equals(td.getUrl())) {
					sortedtables.add(td);
					unsortedtables[i] = null;
					break;
				}
			}
		}

		Arrays.stream(unsortedtables).filter(Objects::nonNull).forEach(td -> sortedtables.add(td));

		BMSSearchAccessor bmssearcha = new BMSSearchAccessor(select.resource.getConfig().getTablepath());

		Array<TableBar> table = new Array<TableBar>();

		sortedtables.stream().map(td -> {
			if (td.getName().equals("BMS Search")) {
				return new TableBar(select, td, bmssearcha);
			} else {
				return new TableBar(select, td,
						new TableDataAccessor.DifficultyTableAccessor(select.resource.getConfig().getTablepath(), td.getUrl()));
			}			
		}).forEach(table::add);;

		new Thread(() -> {
			TableData td = bmssearcha.read();
			if (td != null) {
				tdaccessor.write(td);
			}
		}).start();

		var local = tdaccessor.read(LocalTableFile.FILE_NAME);
		if (local != null) {
			localTable = createLocalTable(local);
			table.add(localTable);
		}
		this.tables = table.toArray(TableBar.class);


		TableDataAccessor.TableAccessor courseReader = new TableDataAccessor.TableAccessor("course") {
			@Override
			public TableData read() {
				TableData td = new TableData();
				td.setName("COURSE");
				td.setCourse(new CourseDataAccessor("course").readAll());
				return td;
			}

			@Override
			public void write(TableData td) {
			}
		};
		courses = new TableBar(select, courseReader.read(), courseReader);

		CourseData[] cds = new CourseDataAccessor("favorite").readAll();
//		if(cds.length == 0) {
//			cds = new CourseData[1];
//			cds[0] = new CourseData();
//			cds[0].setName("FAVORITE");
//		}
		
		favorites = Stream.of(cds).map(cd -> new HashBar(select, cd.getName(), cd.getSong())).toArray(HashBar[]::new);

		Array<Bar> l = new Array<Bar>();

		Array<Bar> lampupdate = new Array<Bar>();
		Array<Bar> scoreupdate = new Array<Bar>();
		for(int i = 0;i < 30;i++) {
			String s = i == 0 ? "TODAY" : i + "DAYS AGO";
			long t = ((System.currentTimeMillis() / 86400000) - i) * 86400;
			lampupdate.add(new CommandBar(select,  s, "scorelog.clear > scorelog.oldclear AND scorelog.date >= "  + t + " AND scorelog.date < " + (t + 86400)));
			scoreupdate.add(new CommandBar(select,  s,  "scorelog.score > scorelog.oldscore AND scorelog.date >= "  + t + " AND scorelog.date < " + (t + 86400)));
		}
		l.add(new ContainerBar("LAMP UPDATE", lampupdate.toArray(Bar.class)));
		l.add(new ContainerBar("SCORE UPDATE", scoreupdate.toArray(Bar.class)));
		try {
			Json json = new Json();
			CommandFolder[] cf = json.fromJson(CommandFolder[].class,
					new BufferedInputStream(Files.newInputStream(Paths.get("folder/default.json"))));
			Stream.of(cf).forEach(folder -> l.add(createCommandBar(select, folder)));
		} catch (Throwable e) {
			e.printStackTrace();
		}
		
		try {
			ObjectMapper objectMapper = new ObjectMapper();
			randomFolderList = objectMapper.readValue(
					new BufferedInputStream(Files.newInputStream(Paths.get("random/default.json"))),
					new TypeReference<List<RandomFolder>>() {
					});
		} catch (Throwable e) {
			randomFolderList = new ArrayList<RandomFolder>();
			RandomFolder randomFolder = new RandomFolder();
			randomFolder.setName("RANDOM SELECT");
			randomFolderList.add(randomFolder);
			e.printStackTrace();
		}

		commands = l.toArray(Bar.class);
		var primaryIr = select.main.getPrimaryIRStatus();
		if (primaryIr != null && primaryIr.connection != null) irTables.start(primaryIr.connection);
	}

	private TableBar createLocalTable(TableData data) {
		return new TableBar(select, data, new TableDataAccessor.DifficultyTableAccessor(
				select.resource.getConfig().getTablepath(), data.getUrl()));
	}

	/** Reloads only the editable local table, leaving IR and downloaded tables untouched. */
	private boolean reloadLocalTable() {
		var previous = tables;
		try {
			var accessor = new TableDataAccessor(select.resource.getConfig().getTablepath());
			var data = accessor.read(LocalTableFile.FILE_NAME);
			if (data == null) return false;
			var replacement = createLocalTable(data);
			int index = Arrays.asList(previous).indexOf(localTable);
			var updated = Arrays.copyOf(previous, index < 0 ? previous.length + 1 : previous.length);
			updated[index < 0 ? previous.length : index] = replacement;
			tables = updated;
			structureDirty = true;
			if (dir.size == 0 && !updateBar()) {
				tables = previous;
				return false;
			}
			localTable = replacement;
			return true;
		} catch (RuntimeException e) {
			tables = previous;
			Logger.getGlobal().warning("Local table reload failed: " + e.getClass().getSimpleName());
			return false;
		}
	}

	private enum EnclosingScopeKind {
		NONE,
		LOCAL_TABLE,
		REMOTE_TABLE
	}

	private record EnclosingTableScope(EnclosingScopeKind kind, TableBar remoteTable) {
		static final EnclosingTableScope NONE = new EnclosingTableScope(EnclosingScopeKind.NONE, null);
		static final EnclosingTableScope LOCAL = new EnclosingTableScope(EnclosingScopeKind.LOCAL_TABLE, null);
	}

	/**
	 * Single top-of-stack ownership rule shared by {@link #isBrowsingLocalTable()} and {@link #findEnclosingTableBar(Bar)}.
	 * Stops at the innermost table/lookup/course/folder boundary so cross-table jumps never fall through to a stale outer table.
	 */
	private EnclosingTableScope resolveInnermostTableScope() {
		for (int i = dir.size - 1; i >= 0; i--) {
			DirectoryBar d = dir.get(i);
			if (d instanceof TableLookupBar.CourseEntryBar ceb) {
				TableHashIndex.CourseSource src = ceb.getEntry().source();
				if (src == TableHashIndex.CourseSource.LOCAL_TABLE) {
					return EnclosingTableScope.LOCAL;
				}
				if (src == TableHashIndex.CourseSource.TABLE
						&& ceb.getTableUrl() != null && !ceb.getTableUrl().isEmpty()) {
					TableBar resolved = findTableBar(ceb.getTableUrl(), null);
					return resolved != null
							? new EnclosingTableScope(EnclosingScopeKind.REMOTE_TABLE, resolved)
							: EnclosingTableScope.NONE;
				}
				// LOCAL_COURSE or stale/unloaded remote source: truncate here (never fall through to outer table).
				return EnclosingTableScope.NONE;
			}
			if (d instanceof TableLookupBar.TableEntryFolderBar tefb) {
				if (tefb.getTableUrl() != null && !tefb.getTableUrl().isEmpty()) {
					TableBar resolved = findTableBar(tefb.getTableUrl(), null);
					return resolved != null
							? new EnclosingTableScope(EnclosingScopeKind.REMOTE_TABLE, resolved)
							: EnclosingTableScope.NONE;
				}
				if (localTable != null && Objects.equals(localTable.getTitle(), tefb.getTableName())) {
					return EnclosingTableScope.LOCAL;
				}
				return EnclosingTableScope.NONE;
			}
			if (d instanceof TableLookupBar || d instanceof SameFolderBar || d instanceof FolderBar || d instanceof SearchWordBar) {
				return EnclosingTableScope.NONE;
			}
			if (d instanceof TableBar tb) {
				if (tb == localTable || tb == openLocalTable) {
					return EnclosingTableScope.LOCAL;
				}
				return tb.getAccessor() != null
						? new EnclosingTableScope(EnclosingScopeKind.REMOTE_TABLE, tb)
						: EnclosingTableScope.NONE;
			}
		}
		return EnclosingTableScope.NONE;
	}

	private boolean isBrowsingLocalTable() {
		return resolveInnermostTableScope().kind() == EnclosingScopeKind.LOCAL_TABLE;
	}

	public boolean canHandleLocalTableUpdate(Bar selected) {
		boolean browsingLocal = isBrowsingLocalTable();
		boolean firstLoad = localTable == null && dir.size == 0 && selected == courses
				&& select != null && select.resource != null && select.resource.getConfig() != null
				&& Files.isRegularFile(Paths.get(select.resource.getConfig().getTablepath(), LocalTableFile.FILE_NAME));
		return browsingLocal || firstLoad || (localTable != null && selected == localTable);
	}

	public boolean handleLocalTableUpdate(Bar selected) {
		boolean browsingLocal = isBrowsingLocalTable();
		boolean firstLoad = localTable == null && dir.size == 0 && selected == courses
				&& Files.isRegularFile(Paths.get(select.resource.getConfig().getTablepath(), LocalTableFile.FILE_NAME));
		if (!browsingLocal && !firstLoad && (localTable == null || selected != localTable)) return false;
		var currentRoot = (dir.size > 0 && (dir.first() == localTable || dir.first() == openLocalTable))
				? dir.first() : null;
		boolean reloaded = reloadLocalTable();
		if (reloaded && currentRoot != null) openLocalTable = currentRoot;
		select.main.getMessageRenderer().addMessage(
				reloaded ? (browsingLocal ? "Local table reloaded. Return to the root and reopen it." : "Local table reloaded")
						: "Local table reload failed. Previous table kept.",
				3000, reloaded ? com.badlogic.gdx.graphics.Color.GREEN : com.badlogic.gdx.graphics.Color.RED, 1);
		return true;
	}

	/** Applies completed metadata on the selection/render thread only. */
	void updateIRTables() {
		if (disposed) return;
		IRTableData[] received = irTables.take();
		if (received == null) return;
		List<TableBar> combined = new ArrayList<>(Arrays.asList(tables));
		for (IRTableData entry : received) {
			try {
				TableData data = toTableData(entry);
				if (data.validate()) combined.add(new TableBar(select, data,
						new TableDataAccessor.DifficultyTableAccessor(select.resource.getConfig().getTablepath(), data.getUrl())));
			} catch (RuntimeException e) {
				Logger.getGlobal().warning("IRテーブルを無視します : " + e.getClass().getSimpleName());
			}
		}
		if (combined.size() == tables.length) return;
		tables = combined.toArray(TableBar[]::new);
		structureDirty = true;
		// Do not navigate out of a folder or rebuild its contents when metadata arrives.
		if (dir.size == 0) updateBar();
	}

	/**
	 * Finds a live {@link HashBar} for {@code (tableUrl, tableName, folderName)} across loaded tables.
	 */
	public HashBar findTableLevel(String tableUrl, String tableName, String folderName) {
		if (folderName == null || tables == null) {
			return null;
		}
		if (tableUrl != null && !tableUrl.isEmpty()) {
			for (TableBar tb : tables) {
				if (tb != null && tableUrl.equals(tb.getUrl())) {
					HashBar level = findLevelInTable(tb, folderName);
					if (level != null) {
						return level;
					}
				}
			}
			// Explicit tableUrl did not match any loaded TableBar; never fall back to a different
			// table that merely shares the same display name.
			return null;
		}
		if (tableName != null && !tableName.isEmpty()) {
			for (TableBar tb : tables) {
				if (tb != null && (tb.getUrl() == null || tb.getUrl().isEmpty())
						&& tableName.equals(tb.getTitle())) {
					HashBar level = findLevelInTable(tb, folderName);
					if (level != null) {
						return level;
					}
				}
			}
			for (TableBar tb : tables) {
				if (tb != null && tableName.equals(tb.getTitle())) {
					HashBar level = findLevelInTable(tb, folderName);
					if (level != null) {
						return level;
					}
				}
			}
		}
		return null;
	}

	private static HashBar findLevelInTable(TableBar table, String folderName) {
		HashBar[] levels = table.getLevels();
		if (levels == null) {
			return null;
		}
		for (HashBar level : levels) {
			if (level != null && folderName.equals(level.getTitle())) {
				return level;
			}
		}
		return null;
	}

	public TableBar findTableBar(String tableUrl, String tableName) {
		if (tables == null) {
			return null;
		}
		if (tableUrl != null && !tableUrl.isEmpty()) {
			for (TableBar tb : tables) {
				if (tb != null && tb != localTable && tb != openLocalTable && tb.getAccessor() != null
						&& tableUrl.equals(tb.getUrl())) {
					return tb;
				}
			}
			return null;
		}
		// Never match a remote URL-backed TableBar merely by display title when tableUrl is empty.
		if (tableName != null && !tableName.isEmpty()) {
			for (TableBar tb : tables) {
				if (tb != null && tb != localTable && tb != openLocalTable && tb.getAccessor() != null
						&& (tb.getUrl() == null || tb.getUrl().isEmpty())
						&& tableName.equals(tb.getTitle())) {
					return tb;
				}
			}
		}
		return null;
	}

	public TableBar findEnclosingTableBar(Bar selected) {
		if (selected instanceof TableBar tb) {
			if (tb == localTable || tb == openLocalTable || tb.getAccessor() == null) {
				return null;
			}
			return tb;
		}
		EnclosingTableScope scope = resolveInnermostTableScope();
		return scope.kind() == EnclosingScopeKind.REMOTE_TABLE ? scope.remoteTable() : null;
	}

	public GradeBar findTableCourse(TableHashIndex.CourseEntry entry) {
		if (entry == null) {
			return null;
		}
		if (entry.source() == TableHashIndex.CourseSource.TABLE) {
			String tableUrl = entry.tableUrl();
			if (tableUrl == null || tableUrl.isEmpty() || tables == null) {
				return null;
			}
			for (TableBar tb : tables) {
				if (tb != null && tb != localTable && tb != openLocalTable && tableUrl.equals(tb.getUrl())) {
					GradeBar grade = findCourseInTable(tb, entry);
					if (grade != null) {
						return grade;
					}
				}
			}
			return null;
		}
		if (entry.source() == TableHashIndex.CourseSource.LOCAL_TABLE) {
			if (localTable != null) {
				GradeBar grade = findCourseInTable(localTable, entry);
				if (grade != null) {
					return grade;
				}
			}
			if (tables != null) {
				for (TableBar tb : tables) {
					if (tb != null && (tb == localTable || tb == openLocalTable
							|| ((tb.getUrl() == null || tb.getUrl().isEmpty()) && entry.tableName().equals(tb.getTitle())))) {
						GradeBar grade = findCourseInTable(tb, entry);
						if (grade != null) {
							return grade;
						}
					}
				}
			}
			return null;
		}
		// LOCAL_COURSE entries resolve from their exact sourceFile JSON (never ambiguous across files).
		return null;
	}

	public GradeBar findTableCourse(String tableUrl, String tableName, String courseName) {
		if (courseName == null) {
			return null;
		}
		if (tableUrl != null && !tableUrl.isEmpty()) {
			if (tables != null) {
				for (TableBar tb : tables) {
					if (tb != null && tableUrl.equals(tb.getUrl())) {
						GradeBar grade = findCourseInTable(tb, courseName);
						if (grade != null) {
							return grade;
						}
					}
				}
			}
			return null;
		}
		if (tableName != null && !tableName.isEmpty() && tables != null) {
			for (TableBar tb : tables) {
				if (tb != null && (tb.getUrl() == null || tb.getUrl().isEmpty())
						&& tableName.equals(tb.getTitle())) {
					GradeBar grade = findCourseInTable(tb, courseName);
					if (grade != null) {
						return grade;
					}
				}
			}
		}
		if (courses != null) {
			return findCourseInTable(courses, courseName);
		}
		return null;
	}

	private static GradeBar findCourseInTable(TableBar table, TableHashIndex.CourseEntry entry) {
		GradeBar[] grades = table.getGrades();
		if (grades == null || grades.length == 0) {
			return null;
		}
		int idx = entry.courseIndex();
		if (idx >= 0 && idx < grades.length && grades[idx] != null
				&& entry.matchesSongs(grades[idx].getSongDatas(), grades[idx].getTitle())) {
			return grades[idx];
		}
		for (GradeBar grade : grades) {
			if (grade != null && entry.matchesSongs(grade.getSongDatas(), grade.getTitle())) {
				return grade;
			}
		}
		return null;
	}

	private static GradeBar findCourseInTable(TableBar table, String courseName) {
		GradeBar[] grades = table.getGrades();
		if (grades == null) {
			return null;
		}
		for (GradeBar grade : grades) {
			if (grade != null && courseName.equals(grade.getTitle())) {
				return grade;
			}
		}
		return null;
	}

	public void markStructureDirty() {
		structureDirty = true;
	}

	int getCursorMemorySizeForTest() {
		return cursorMemory().size();
	}

	CursorState getCursorStateForTest(String directoryKey) {
		return cursorMemory().get(directoryKey);
	}

	String getCurrentDirectoryKeyForTest() {
		return directoryKey(dir);
	}

	void clearCursorMemoryForTest() {
		cursorMemory().clear();
	}

	void setTablesForTest(TableBar[] tables) {
		this.tables = tables != null ? tables : new TableBar[0];
	}

	/** Stops any active background bar-contents loader without blocking the render thread. */
	public void stopLoader() {
		if (loader != null) {
			loader.stopRunning();
			loader = null;
		}
	}

	void suspendLoading() {
		suspended = true;
		stopLoader();
	}

	void resumeLoading() {
		suspended = false;
	}

	public void dispose() { disposed = true; stopLoader(); initialLoader = null; irTables.close(); }

	static TableData toTableData(IRTableData entry) {
		Objects.requireNonNull(entry);
		TableData data = new TableData(); data.setName(entry.name);
		data.setFolder(Arrays.stream(entry.folders != null ? entry.folders : new IRTableData.IRTableFolder[0])
				.filter(Objects::nonNull).map(folder -> {
					TableData.TableFolder result = new TableData.TableFolder(); result.setName(folder.name);
					result.setSong(Arrays.stream(folder.charts != null ? folder.charts : new IRChartData[0])
							.filter(Objects::nonNull).map(BarManager::toSongData).toArray(SongData[]::new));
					return result;
				}).toArray(TableData.TableFolder[]::new));
		data.setCourse(Arrays.stream(entry.courses != null ? entry.courses : new IRCourseData[0])
				.filter(Objects::nonNull).map(course -> {
					CourseData result = new CourseData(); result.setName(course.name);
					result.setSong(Arrays.stream(course.charts).filter(Objects::nonNull).map(BarManager::toSongData).toArray(SongData[]::new));
					result.setConstraint(course.constraint);
					result.setTrophy(Arrays.stream(course.trophy).filter(Objects::nonNull).map(trophy -> {
						TrophyData item = new TrophyData(); item.setName(trophy.name);
						item.setMissrate(trophy.smissrate); item.setScorerate(trophy.scorerate); return item;
					}).toArray(TrophyData[]::new));
					result.setRelease(true); return result;
				}).toArray(CourseData[]::new));
		return data;
	}

	private static SongData toSongData(IRChartData chart) {
		SongData song = new SongData(); song.setSha256(chart.sha256); song.setMd5(chart.md5);
		song.setTitle(chart.title); song.setArtist(chart.artist); song.setGenre(chart.genre);
		song.setUrl(chart.url); song.setAppendurl(chart.appendurl);
		if (chart.mode != null) song.setMode(chart.mode.id);
		return song;
	}
	
	public boolean updateBar() {
		if (dir.size > 0) {
			return updateBar(dir.last());
		}
		return updateBar(null);
	}

	public boolean updateBar(DirectoryBar bar) {
		stopLoader();
		Bar prevbar = currentsongs != null && selectedindex >= 0 && selectedindex < currentsongs.length
				? currentsongs[selectedindex] : null;
		final String prevDirKey = currentsongs != null ? directoryKey(dir) : null;
		if (prevDirKey != null && prevbar != null) {
			saveCursorState(prevDirKey, prevbar);
		}
		final DirectoryBar prevDirTop = dir.size > 0 ? dir.last() : null;
		final boolean sameDirectoryRefresh = (bar == null && prevDirTop == null && currentsongs != null)
				|| (bar != null && bar == prevDirTop);
		int prevdirsize = dir.size;
		Bar sourcebar = null;
		Array<Bar> l = new Array<Bar>();
		boolean showInvisibleCharts = false;
		boolean isSortable = true;

		// 起動後に削除・非表示にされて 1 曲も出せないときは、通常の一覧を出す。 / Shows the normal list when none of them can be shown any more.
		final SongData[] illegalSongs = GameLauncher.getIllegalSongCount() > 0
				? Stream.of(select.getSongDatabase().getSongDatas(GameLauncher.getIllegalSongs()))
						.filter(song -> song != null && song.getPath() != null && (song.getSongReview().getFavorite()
								& (SongData.INVISIBLE_SONG | SongData.INVISIBLE_CHART)) == 0).toArray(SongData[]::new)
				: new SongData[0];

		if (illegalSongs.length > 0) {
			l.addAll(SongBar.toSongBarArray(illegalSongs));
		} else if (bar == null) {
			// root bar
			if (dir.size > 0) {
				prevbar = dir.first();
				sourcebar = sourcebars.size > 0 && sourcebars.first() != null ? sourcebars.first() : dir.first();
			}
			dir.clear();
			sourcebars.clear();
			l.addAll(new FolderBar(select, null, "e2977170").getChildren());
			l.add(courses);
			l.addAll(favorites);
			final List<Bar> appendedSnapshot;
			synchronized (this) {
				appendedSnapshot = new ArrayList<>(appendFolders.size);
				for (Bar value : appendFolders.values()) {
					if (value != null) {
						appendedSnapshot.add(value);
					}
				}
			}
			for (Bar appended : appendedSnapshot) {
				l.add(appended);
			}
			l.addAll(tables);
			l.addAll(commands);
			l.addAll(search);
		} else {
			showInvisibleCharts = bar.isShowInvisibleChart();
			if(dir.indexOf(bar, true) != -1) {
				while(dir.last() != bar) {
					prevbar = dir.removeLast();
					sourcebar = sourcebars.removeLast();
				}
				dir.removeLast();
			}
			l.addAll(bar.getChildren());
			isSortable = bar.isSortable();

			if (bar instanceof ContainerBar && randomCourseResult.size > 0) {
				StringBuilder str = new StringBuilder();
				for (Bar b : dir) {
					str.append(b.getTitle()).append(" > ");
				}
				str.append(bar.getTitle()).append(" > ");
				final String ds = str.toString();
				for (RandomCourseResult r : randomCourseResult) {
					if (r.dirString.equals(ds)) {
						l.add(r.course);
					}
				}
			}
		}

		if(!select.resource.getConfig().isShowNoSongExistingBar()) {
			Array<Bar> remove = new Array<Bar>();
			for (Bar b : l) {
				if ((b instanceof SongBar sb && !sb.existsSong()) || (b instanceof GradeBar gb && !gb.existsAllSongs())) {
					remove.add(b);
				}
			}
			l.removeAll(remove, true);
		}

		// Visibility is unconditional; MODE/difficulty fallback must never restore hidden charts.
		if (!showInvisibleCharts) {
			for (int i = l.size - 1; i >= 0; i--) {
				if (l.get(i) instanceof SongBar song && song.getSongData() != null && (song.getSongData().getSongReview().getFavorite()
						& (SongData.INVISIBLE_SONG | SongData.INVISIBLE_CHART)) != 0) l.removeIndex(i);
			}
		}

		// Temporary mod directory-tree filter (#general #1259): unconditionally excludes missing/ghost
		// charts (never triggering download) and filters every folder/table level via ModSelectFilter.
		final bms.player.beatoraja.mod.ModSelectFilter activeModFilter = this.modSelectFilter;
		if (activeModFilter != null) {
			for (int i = l.size - 1; i >= 0; i--) {
				final Bar candidate = l.get(i);
				if (candidate == null) {
					l.removeIndex(i);
					continue;
				}
				if (candidate instanceof SongBar sb) {
					if (!sb.existsSong() || sb.getSongData() == null || !activeModFilter.acceptSong(sb.getSongData())) {
						l.removeIndex(i);
					}
				} else if (!activeModFilter.acceptBar(candidate)) {
					l.removeIndex(i);
				}
			}
			if (l.size == 0) {
				final String emptyMsg = activeModFilter.emptyFolderLabel();
				l.add(bms.player.beatoraja.mod.ModSelectBarHandler.ModActionBar.action(
						"__mod_filter_empty",
						(emptyMsg == null || emptyMsg.isBlank()) ? "[ No eligible charts in this folder ]" : emptyMsg,
						""));
			}
		}

		if (l.size > 0) {
			final PlayerConfig config = select.resource.getPlayerConfig();
			int modeIndex = 0;
			for(;modeIndex < MusicSelector.MODE.length && MusicSelector.MODE[modeIndex] != config.getModeFilter();modeIndex++);
			int difficultyIndex = 0;
			for(;difficultyIndex < MusicSelector.DIFFICULTY.length && MusicSelector.DIFFICULTY[difficultyIndex] != config.getDifficultyFilter();difficultyIndex++);
			boolean filtered = false;
			boolean songInformationLoaded = false;
			for(int difficultyTrialCount = 0; difficultyTrialCount < MusicSelector.DIFFICULTY.length && !filtered; difficultyTrialCount++, difficultyIndex++) {
				final DifficultyFilter difficulty = MusicSelector.DIFFICULTY[difficultyIndex % MusicSelector.DIFFICULTY.length];
				if (difficulty.requiresSongInformation() && !songInformationLoaded) {
					loadSongInformation(l);
					songInformationLoaded = true;
				}
				for(int modeTrialCount = 0, trialModeIndex = modeIndex; modeTrialCount < MusicSelector.MODE.length; modeTrialCount++, trialModeIndex++) {
					final ModeFilter mode = MusicSelector.MODE[trialModeIndex % MusicSelector.MODE.length];
					if (!mode.isEnabled(config)) {
						continue;
					}
					Array<Bar> remove = new Array<Bar>();
					for (Bar b : l) {
						if(b instanceof SongBar sb && sb.getSongData() != null) {
							final SongData song = sb.getSongData();
							if(!mode.matches(song.getMode())
									|| !difficulty.matches(song)) {
								remove.add(b);
							}
						}
					}
					if(l.size != remove.size) {
						if (activeModFilter == null) {
							config.setModeFilter(mode);
							config.setDifficultyFilter(difficulty);
						}
						l.removeAll(remove, true);
						filtered = true;
						break;
					}
				}
			}

			if (bar != null) {
				dir.addLast(bar);
				if (dir.size > prevdirsize) {
					sourcebars.addLast(prevbar);
				}
			}

			stopLoader();

			Bar[] newcurrentsongs = l.toArray(Bar.class);
			final ScoreDataCache scoreCache = select.getScoreDataCache();
			final ScoreDataCache rivalCache = select.getRivalScoreDataCache();
			final boolean virtualRivalActive = select.isVirtualOppositeRuleRivalActive();
			final String rivalName = rivalCache != null && select.getRival() != null ? select.getRival().getName() : null;
			for (Bar b : newcurrentsongs) {
				if (b instanceof SongBar sb) {
					SongData sd = sb.getSongData();
					if (sd != null && scoreCache != null && scoreCache.existsScoreDataCache(sd, config.getLnmode())) {
						sb.setScore(scoreCache.readScoreData(sd, config.getLnmode()));
					} else {
						sb.setScore(null);
					}
					if (sd != null && rivalCache != null && select.canCompareRival(sb)
							&& rivalCache.existsScoreDataCache(sd, config.getLnmode())) {
						ScoreData rivalScore = rivalCache.readScoreData(sd, config.getLnmode());
						if (rivalScore != null && (!virtualRivalActive
								|| rivalScore.getPlayer() == null || rivalScore.getPlayer().isEmpty())) {
							rivalScore.setPlayer(rivalName);
						}
						sb.setRivalScore(rivalScore);
					} else {
						sb.setRivalScore(null);
					}
				}
			}

			final BarSorter sorter = isSortable ? BarSorter.valueOf(config.getSortid()) : null;
			if (sorter != null) sort(newcurrentsongs, sorter);

			Array<Bar> bars = new Array<Bar>();
			boolean scoreFilteredRandom = false;
			if (activeModFilter == null
					&& !(bar instanceof bms.player.beatoraja.mod.ModOrderedSongFolderBar)
					&& select.main.getPlayerConfig().isRandomSelect()) {
				try {
					SongData[] baseTargets = Stream.of(newcurrentsongs)
							.filter(songBar -> songBar instanceof SongBar sb && sb.getSongData() != null && sb.getSongData().getPath() != null)
							.map(songBar -> ((SongBar) songBar).getSongData()).toArray(SongData[]::new);
					boolean scoresWarmed = false;
					for (RandomFolder randomFolder : randomFolderList) {
						SongData[] randomTargets = baseTargets;
						if (randomFolder.getFilter() != null) {
							scoreFilteredRandom = true;
							if (!scoresWarmed && baseTargets.length > 0) {
								select.getScoreDataCache().readScoreDatas((s, sc) -> {}, baseTargets, config.getLnmode());
								scoresWarmed = true;
							}
							randomTargets = Stream.of(baseTargets).
									filter(r -> randomFolder.filter(select.getScoreDataCache().readScoreData(r, config.getLnmode()))).toArray(SongData[]::new);
						}
						if ((randomFolder.getFilter() != null && randomTargets.length >= 1)
								|| (randomFolder.getFilter() == null && randomTargets.length >= 2)) {
							Bar randomBar = new ExecutableBar(randomTargets, select.main.getCurrentState(),
									randomFolder.getName());
							bars.add(randomBar);
						}
					}
				} catch (Throwable e) {
					e.printStackTrace();
				}
			}

			leadingExecutableCount = bars.size;
			currentDirIsSortable = isSortable;
			hasScoreFilteredRandomFolder = scoreFilteredRandom;
			structureDirty = false;
			lastSongMetadataRevision = currentSongMetadataRevision();

			bars.addAll(newcurrentsongs);

			currentsongs = bars.toArray(Bar.class);
			
			select.getBarRender().updateBarText();

			selectedindex = 0;

			// Cursor restore precedence (upstream beatoraja folder-entry parity):
			// 1) sourcebar (exiting child/top-level folder -> land on exited folder bar)
			// 2) TableEntryFolderBar target song (cross-table jump -> focus directly on jumped chart)
			// 3) prevbar on same-directory in-place refresh (keep cursor on current bar)
			// 4) Otherwise (entering / re-entering a folder): always start at index 0
			final String targetDirKey = directoryKey(dir);
			if (sourcebar != null) {
				selectedindex = findBarIndex(currentsongs, toCursorState(sourcebar));
			} else if (bar instanceof TableLookupBar.TableEntryFolderBar tefb) {
				int idx = findSongIndex(currentsongs, tefb.getTargetSong());
				selectedindex = idx >= 0 ? idx : 0;
			} else if (sameDirectoryRefresh && prevbar != null) {
				selectedindex = findBarIndex(currentsongs, toCursorState(prevbar));
			}
			saveCursorState(targetDirKey, currentsongs[selectedindex]);

			if (!disposed && !suspended) {
				loader = new BarContentsLoaderThread(select, currentsongs, false, sorter, leadingExecutableCount);
				initialLoader = loader;
				loader.start();
			}
			select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
					currentsongs[selectedindex].getRivalScore());

			StringBuilder str = new StringBuilder();
			for (Bar b : dir) {
				str.append(b.getTitle()).append(" > ");
			}
			dirString = str.toString();

			select.selectedBarMoved();

			return true;
		}

		if (dir.size > 0) {
			updateBar(dir.last());
		} else {
			updateBar(null);
		}
		Logger.getGlobal().warning("楽曲がありません");
		return false;
	}

	/** The worker may publish the order after MusicSelector.render but before the bar draw. */
	boolean consumeFinishedLoader() {
		var finished = loader;
		if (finished == null || finished.getState() != Thread.State.TERMINATED) return false;
		applyLoadedScoreOrder();
		if (loader == finished) loader = null;
		return true;
	}

	/** Apply a completed cold-cache sort once, on the selection thread, without moving the cursor to a different chart. */
	void applyLoadedScoreOrder() {
		BarContentsLoaderThread active = loader;
		if (active == null) return;
		Bar[] sorted = active.scoreOrder;
		if (sorted == null) return;
		active.scoreOrder = null;
		if (active != initialLoader || active.stop || disposed || structureDirty
				|| !currentDirIsSortable || active.bars != currentsongs
				|| active.rival != select.getRivalScoreDataCache()
				|| active.isContextStale()) return;
		PlayerConfig player = select.resource.getPlayerConfig();
		if (!active.sorter.name().equals(player.getSortid()) || active.loadedLnMode != player.getLnmode()) return;
		Bar selected = getSelected();
		if (selected == null) return;
		for (int i = 0; i < sorted.length; i++) {
			if (sorted[i] != selected) continue;
			currentsongs = sorted;
			selectedindex = i;
			select.getBarRender().updateBarText();
			return;
		}
	}

	static void sort(Bar[] bars, BarSorter sorter) {
		sort(bars, sorter.sorter);
	}

	/**
	 * 並べ替える。読み込みスレッドがスコアを途中で入れると順序が矛盾し、例外になることがある。そのときは元の順のままにする。
	 * The loader thread may publish scores during the sort, which makes the order inconsistent; the bars then keep their order.
	 */
	static void sort(Bar[] bars, Comparator<? super Bar> comparator) {
		final Bar[] sorted = bars.clone();
		try {
			Arrays.sort(sorted, comparator);
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("選曲バーを並べ替えられませんでした : " + e);
			return;
		}
		System.arraycopy(sorted, 0, bars, 0, bars.length);
	}

	/**
	 * Immutable snapshot of the player's current bar navigation stack, filter settings, and focus
	 * so temporary mod sessions can restore exact pre-session state (#delivery #1493).
	 */
	public record SavedBarContext(
			List<DirectoryBar> dirStack,
			List<Bar> sourceBars,
			String dirString,
			Bar[] currentSongs,
			int selectedIndex,
			boolean structureDirty,
			ModeFilter savedModeFilter,
			DifficultyFilter savedDifficultyFilter) {

		public SavedBarContext(
				List<DirectoryBar> dirStack,
				List<Bar> sourceBars,
				String dirString,
				Bar[] currentSongs,
				int selectedIndex,
				boolean structureDirty) {
			this(dirStack, sourceBars, dirString, currentSongs, selectedIndex, structureDirty, null, null);
		}
	}

	public SavedBarContext captureBarContext() {
		final List<DirectoryBar> dirs = new ArrayList<>(dir.size);
		for (DirectoryBar d : dir) {
			dirs.add(d);
		}
		final List<Bar> sources = new ArrayList<>(sourcebars.size);
		for (Bar b : sourcebars) {
			sources.add(b);
		}
		final Bar[] songsCopy = currentsongs != null ? currentsongs.clone() : new Bar[0];
		final PlayerConfig pc = select != null && select.resource != null ? select.resource.getPlayerConfig() : null;
		return new SavedBarContext(
				java.util.Collections.unmodifiableList(dirs),
				java.util.Collections.unmodifiableList(sources),
				dirString != null ? dirString : "",
				songsCopy,
				selectedindex,
				structureDirty,
				pc != null ? pc.getModeFilter() : null,
				pc != null ? pc.getDifficultyFilter() : null);
	}

	public TableData[] getTableDataList() {
		if (tables == null || tables.length == 0) {
			return new TableData[0];
		}
		final List<TableData> list = new ArrayList<>(tables.length);
		for (TableBar tb : tables) {
			if (tb != null && tb.getTableData() != null) {
				list.add(tb.getTableData());
			}
		}
		return list.toArray(new TableData[0]);
	}

	public void restoreBarContext(SavedBarContext ctx) {
		stopLoader();
		if (ctx == null) {
			updateBar();
			return;
		}
		dir.clear();
		for (DirectoryBar d : ctx.dirStack()) {
			dir.addLast(d);
		}
		sourcebars.clear();
		for (Bar b : ctx.sourceBars()) {
			sourcebars.addLast(b);
		}
		dirString = ctx.dirString() != null ? ctx.dirString() : "";
		if (select != null && select.resource != null && select.resource.getPlayerConfig() != null) {
			final PlayerConfig pc = select.resource.getPlayerConfig();
			if (ctx.savedModeFilter() != null) {
				pc.setModeFilter(ctx.savedModeFilter());
			}
			if (ctx.savedDifficultyFilter() != null) {
				pc.setDifficultyFilter(ctx.savedDifficultyFilter());
			}
		}
		if (ctx.currentSongs() != null && ctx.currentSongs().length > 0) {
			currentsongs = ctx.currentSongs().clone();
			selectedindex = Math.max(0, Math.min(ctx.selectedIndex(), currentsongs.length - 1));
			structureDirty = ctx.structureDirty();
			if (select.getBarRender() != null) {
				select.getBarRender().updateBarText();
			}
			if (select.getScoreDataProperty() != null) {
				select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
						currentsongs[selectedindex].getRivalScore());
			}
			if (select.timer != null) {
				select.timer.setTimerOn(bms.player.beatoraja.skin.SkinProperty.TIMER_SONGBAR_CHANGE);
			}
		} else {
			updateBar();
		}
	}

	/**
	 * 表示するバーを直接設定する(スキンプレビューのデモ画面および拡張 Mod の仮想バー用)。楽曲 DB・スコアは読まない
	 *
	 * @param parent 開いているフォルダ(null ならルート)
	 * @param bars 表示するバー (空不可)
	 * @param selected 選択中のバーのインデックス
	 */
	public void setBars(DirectoryBar parent, Bar[] bars, int selected) {
		if (bars == null || bars.length == 0) {
			throw new IllegalArgumentException("setBars requires at least one bar");
		}
		stopLoader();
		initialLoader = null;
		dir.clear();
		sourcebars.clear();
		if (parent != null) {
			dir.addLast(parent);
		}
		dirString = parent != null ? parent.getTitle() + " > " : "";
		currentsongs = bars;
		selectedindex = Math.max(0, Math.min(selected, bars.length - 1));
		structureDirty = true;
		if (select.getBarRender() != null) {
			select.getBarRender().updateBarText();
		}
		if (select.getScoreDataProperty() != null) {
			select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
					currentsongs[selectedindex].getRivalScore());
		}
		if (select.timer != null) {
			select.timer.setTimerOn(bms.player.beatoraja.skin.SkinProperty.TIMER_SONGBAR_CHANGE);
		}
	}

	private long currentSongMetadataRevision() {
		final bms.player.beatoraja.song.SongDatabaseAccessor db = select != null ? select.getSongDatabase() : null;
		return db != null ? db.getSongMetadataRevision() : -1L;
	}

	/**
	 * Incremental fast return from {@code MusicResult} / {@code CourseResult} / {@code Play}
	 * without rebuilding the folder via {@code bar.getChildren()} or re-querying {@code songinfo.db}.
	 * Falls back cleanly (returning {@code false}) whenever folder membership could have changed.
	 */
	public boolean refreshAfterResult(SongData playedSong, CourseData playedCourse) {
		if (currentsongs == null || currentsongs.length == 0
				|| GameLauncher.getIllegalSongCount() > 0
				|| structureDirty
				|| hasScoreFilteredRandomFolder
				|| currentSongMetadataRevision() != lastSongMetadataRevision
				|| initialLoader == null
				|| !initialLoader.isNonPixmapPhaseCompleted()) {
			return false;
		}
		if (dir.size > 0 && (dir.last() instanceof CommandBar
				|| dir.last() instanceof bms.player.beatoraja.mod.ModOrderedSongFolderBar)) {
			return false;
		}

		final PlayerConfig config = select.resource.getPlayerConfig();
		final int lnmode = config.getLnmode();
		final ScoreDataCache scoreCache = select.getScoreDataCache();
		final ScoreDataCache rivalCache = select.getRivalScoreDataCache();
		final boolean virtualRivalActive = select.isVirtualOppositeRuleRivalActive();
		final String rivalName = rivalCache != null && select.getRival() != null ? select.getRival().getName() : null;
		final PlayDataAccessor pda = select.main != null ? select.main.getPlayDataAccessor() : null;

		stopLoader();

		final Bar previouslySelected = getSelected();
		final CursorState previousCursor = previouslySelected != null ? toCursorState(previouslySelected) : null;

		Set<String> updatedSha256 = null;
		if (playedSong != null && playedSong.getSha256() != null && !playedSong.getSha256().isEmpty()) {
			updatedSha256 = new HashSet<>(2);
			updatedSha256.add(playedSong.getSha256());
		}
		if (playedCourse != null && playedCourse.getSong() != null) {
			if (updatedSha256 == null) {
				updatedSha256 = new HashSet<>(Math.max(4, playedCourse.getSong().length * 2));
			}
			for (SongData sd : playedCourse.getSong()) {
				if (sd != null && sd.getSha256() != null && !sd.getSha256().isEmpty()) {
					updatedSha256.add(sd.getSha256());
				}
			}
		}

		boolean anySongUpdated = false;
		for (Bar b : currentsongs) {
			if (b instanceof SongBar sb && sb.existsSong()) {
				// D2 #leads #211: MusicSelector.shutdown() calls banners/stagefiles.disposeOld();
				// clear any disposed Pixmap references before loadSelectedSongImages() touches them.
				if (sb.getBanner() != null && sb.getBanner().isDisposed()) {
					sb.setBanner(null);
				}
				if (sb.getStagefile() != null && sb.getStagefile().isDisposed()) {
					sb.setStagefile(null);
				}
				SongData sd = sb.getSongData();
				if (updatedSha256 != null && sd != null && updatedSha256.contains(sd.getSha256())) {
					sb.setScore(scoreCache.readScoreData(sd, lnmode));
					boolean compatible = select.canCompareRival(sb);
					if (!compatible || rivalCache == null) {
						sb.setRivalScore(null);
					} else if (sb.getRivalScore() == null || virtualRivalActive) {
						ScoreData rivalScore = rivalCache.readScoreData(sd, lnmode);
						if (rivalScore != null && (!virtualRivalActive
								|| rivalScore.getPlayer() == null || rivalScore.getPlayer().isEmpty())) {
							rivalScore.setPlayer(rivalName);
						}
						sb.setRivalScore(rivalScore);
					}
					if (pda != null) {
						var effectiveRule = scoreCache instanceof PrimaryScoreDataCache cache
								? cache.effectiveRule(sd, lnmode) : bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA;
						for (int i = 0; i < MusicSelector.REPLAY; i++) {
							sb.setExistsReplay(i, pda.existsReplayData(sd.getSha256(), sd.hasUndefinedLongNote(), lnmode, i, effectiveRule));
						}
					}
					anySongUpdated = true;
				}
			} else if (playedCourse != null && b instanceof GradeBar gb && gb.existsAllSongs() && pda != null) {
				if (matchesCourse(gb.getCourseData(), playedCourse)) {
					populateGradeBarScoresAndReplays(gb, pda, config, lnmode);
				}
			}
		}

		if (select != null && select.getFolderLampIndex() != null) {
			select.getFolderLampIndex().applyToLiveBars(select, currentsongs);
			if (tables != null) {
				for (TableBar tb : tables) {
					if (tb != null && tb.getLevels() != null) {
						select.getFolderLampIndex().applyToLiveBars(select, tb.getLevels());
					}
				}
			}
		}

		final String sortId = select.main != null && select.main.getPlayerConfig() != null
				? select.main.getPlayerConfig().getSortid() : config.getSortid();
		final BarSorter activeSorter = sortId != null ? BarSorter.valueOf(sortId) : null;
		final BarSorter effectiveSorter = activeSorter != null ? activeSorter : BarSorter.TITLE;
		if (anySongUpdated && currentDirIsSortable && effectiveSorter.isScoreDependent()) {
			int start = Math.min(Math.max(leadingExecutableCount, 0), currentsongs.length);
			if (start < currentsongs.length) {
				Arrays.sort(currentsongs, start, currentsongs.length, effectiveSorter.sorter);
			}
			if (previousCursor != null) {
				selectedindex = findBarIndex(currentsongs, previousCursor);
			}
			select.getBarRender().updateBarText();
		} else if (selectedindex < 0 || selectedindex >= currentsongs.length) {
			selectedindex = 0;
		}

		saveCursorState(directoryKey(dir), currentsongs[selectedindex]);
		select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
				currentsongs[selectedindex].getRivalScore());

		// SelectionImages handles bounded banner/stagefile loading on its own worker thread.
		select.selectedBarMoved();
		return true;
	}

	private static void populateGradeBarScoresAndReplays(GradeBar gb, PlayDataAccessor pda, PlayerConfig config, int lnmode) {
		SongData[] courseSongs = gb.getSongDatas();
		String[] hash = new String[courseSongs.length];
		boolean ln = false;
		for (int j = 0; j < courseSongs.length; j++) {
			hash[j] = courseSongs[j].getSha256();
			ln |= courseSongs[j].hasUndefinedLongNote();
		}
		CourseDataConstraint[] constraint = gb.getCourseData().getConstraint();
		int effectiveLnMode = MusicSelector.effectiveCourseLnMode(constraint, lnmode);
		var selection = bms.player.beatoraja.play.PrimaryScoringSelection.previewCourse(
				config, gb.getCourseData(), courseSongs, effectiveLnMode);
		if (!selection.isStandard()) {
			var rule = selection.effective();
			gb.setScore(pda.readRuleCourseBestReadOnly(rule, hash, ln, effectiveLnMode, 0, constraint));
			gb.setMirrorScore(pda.readRuleCourseBestReadOnly(rule, hash, ln, effectiveLnMode, 1, constraint));
			gb.setRandomScore(pda.readRuleCourseBestReadOnly(rule, hash, ln, effectiveLnMode, 2, constraint));
			for (int i = 0; i < MusicSelector.REPLAY; i++) {
				gb.setExistsReplay(i, pda.existsReplayData(hash, ln, effectiveLnMode, i, constraint, rule));
			}
		} else {
			gb.setScore(pda.readScoreData(hash, ln, effectiveLnMode, 0, constraint));
			gb.setMirrorScore(pda.readScoreData(hash, ln, effectiveLnMode, 1, constraint));
			gb.setRandomScore(pda.readScoreData(hash, ln, effectiveLnMode, 2, constraint));
			for (int i = 0; i < MusicSelector.REPLAY; i++) {
				gb.setExistsReplay(i, pda.existsReplayData(hash, ln, effectiveLnMode, i, constraint));
			}
		}
	}

	private static boolean matchesCourse(CourseData candidate, CourseData played) {
		if (candidate == played) {
			return true;
		}
		if (candidate == null || played == null) {
			return false;
		}
		return Objects.equals(candidate.getName(), played.getName());
	}

	private void saveCursorState(String dirKey, Bar bar) {
		if (dirKey == null || bar == null) {
			return;
		}
		cursorMemory().put(dirKey, toCursorState(bar));
	}

	private static CursorState toCursorState(Bar bar) {
		if (bar instanceof SongBar sb && sb.getSongData() != null) {
			SongData sd = sb.getSongData();
			return new CursorState(sd.getSha256(), sd.getMd5(), bar.getClass(), null, bar.getTitle());
		}
		return new CursorState(null, null, bar.getClass(), barIdentity(bar), bar.getTitle());
	}

	private static String barIdentity(Bar bar) {
		if (bar instanceof TableLookupBar.TableEntryFolderBar tefb) {
			return "tefb:" + Objects.toString(tefb.getTableUrl(), "") + '\0'
					+ Objects.toString(tefb.getTableName(), "") + '\0'
					+ Objects.toString(tefb.getTableLevel(), "");
		}
		if (bar instanceof TableBar tb) {
			return "table:" + Objects.toString(tb.getUrl(), "") + '\0' + Objects.toString(tb.getTitle(), "");
		}
		if (bar instanceof FolderBar fb) {
			return "folder:" + Objects.toString(fb.getCRC(), "");
		}
		if (bar instanceof SameFolderBar sfb) {
			return "same:" + Objects.toString(sfb.getCRC(), "");
		}
		if (bar instanceof CommandBar cb) {
			return "cmd:" + Objects.toString(cb.getTitle(), "") + '\0' + Objects.toString(cb.getSql(), "");
		}
		return null;
	}

	private static int findSongIndex(Bar[] bars, SongData target) {
		if (bars == null || target == null) {
			return -1;
		}
		String sha = target.getSha256();
		if (sha != null && !sha.isEmpty()) {
			for (int i = 0; i < bars.length; i++) {
				if (bars[i] instanceof SongBar sb && sb.getSongData() != null
						&& sha.equals(sb.getSongData().getSha256())) {
					return i;
				}
			}
		}
		String md5 = target.getMd5();
		if (md5 != null && !md5.isEmpty()) {
			for (int i = 0; i < bars.length; i++) {
				if (bars[i] instanceof SongBar sb && sb.getSongData() != null
						&& md5.equals(sb.getSongData().getMd5())) {
					return i;
				}
			}
		}
		return -1;
	}

	private static int findBarIndex(Bar[] bars, CursorState state) {
		if (bars == null || bars.length == 0 || state == null) {
			return 0;
		}
		if (state.sha256() != null && !state.sha256().isEmpty()) {
			for (int i = 0; i < bars.length; i++) {
				if (bars[i] instanceof SongBar sb && sb.getSongData() != null
						&& state.sha256().equals(sb.getSongData().getSha256())) {
					return i;
				}
			}
		}
		if (state.md5() != null && !state.md5().isEmpty()) {
			for (int i = 0; i < bars.length; i++) {
				if (bars[i] instanceof SongBar sb && sb.getSongData() != null
						&& state.md5().equals(sb.getSongData().getMd5())) {
					return i;
				}
			}
		}
		if (state.identity() != null) {
			for (int i = 0; i < bars.length; i++) {
				if (bars[i].getClass() == state.barClass() && state.identity().equals(barIdentity(bars[i]))) {
					return i;
				}
			}
			return 0;
		}
		for (int i = 0; i < bars.length; i++) {
			if (bars[i].getClass() == state.barClass() && Objects.equals(bars[i].getTitle(), state.title())) {
				return i;
			}
		}
		return 0;
	}

	private static String tableKey(String url, String name) {
		return url != null && !url.isEmpty() ? url : Objects.toString(name, "");
	}

	static String directoryKey(Queue<DirectoryBar> stack) {
		if (stack == null || stack.size == 0) {
			return "root";
		}
		DirectoryBar top = stack.last();
		if (top instanceof FolderBar fb) {
			return "folder:" + fb.getCRC();
		}
		if (top instanceof TableBar tb) {
			return "table:" + tableKey(tb.getUrl(), tb.getTitle());
		}
		if (top instanceof HashBar hb) {
			String parentTableKey = null;
			for (int i = stack.size - 2; i >= 0; i--) {
				DirectoryBar ancestor = stack.get(i);
				if (ancestor instanceof TableBar tb) {
					parentTableKey = tableKey(tb.getUrl(), tb.getTitle());
					break;
				}
			}
			if (parentTableKey != null) {
				return "hash:" + parentTableKey + "/" + hb.getTitle();
			}
			StringBuilder sb = new StringBuilder("hash:");
			for (int i = 0; i < stack.size; i++) {
				if (i > 0) sb.append('\0');
				DirectoryBar seg = stack.get(i);
				sb.append(seg.getClass().getSimpleName()).append(':').append(Objects.toString(seg.getTitle(), ""));
			}
			return sb.toString();
		}
		if (top instanceof TableLookupBar tlb) {
			SongData target = tlb.getTargetSong();
			String id = target.getSha256() != null && !target.getSha256().isEmpty()
					? target.getSha256() : Objects.toString(target.getMd5(), target.getFullTitle());
			return "tablelookup:" + id;
		}
		if (top instanceof TableLookupBar.TableEntryFolderBar tefb) {
			return "hash:" + tableKey(tefb.getTableUrl(), tefb.getTableName()) + "/" + tefb.getTableLevel();
		}
		if (top instanceof CommandBar cb) {
			StringBuilder sb = new StringBuilder("cmd:");
			for (int i = 0; i < stack.size; i++) {
				if (i > 0) sb.append('\0');
				DirectoryBar seg = stack.get(i);
				sb.append(seg.getClass().getSimpleName()).append(':').append(Objects.toString(seg.getTitle(), ""));
			}
			sb.append('\0').append(Objects.toString(cb.getSql(), ""));
			return sb.toString();
		}
		if (top instanceof SearchWordBar swb) {
			return "search:" + swb.getTitle();
		}
		if (top instanceof SameFolderBar sfb) {
			String crc = sfb.getCRC();
			return "same:" + (crc != null && !crc.isEmpty() ? crc : Objects.toString(sfb.getTitle(), ""));
		}
		StringBuilder sb = new StringBuilder("dir:").append(top.getClass().getSimpleName()).append(':');
		for (int i = 0; i < stack.size; i++) {
			if (i > 0) sb.append('/');
			sb.append(stack.get(i).getTitle());
		}
		return sb.toString();
	}

	private void loadSongInformation(Array<Bar> bars) {
		SongInformationAccessor informationAccessor = select.main.getInfoDatabase();
		if (informationAccessor == null) {
			return;
		}
		SongData[] songs = Stream.of(bars.toArray(Bar.class))
				.filter(bar -> bar instanceof SongBar)
				.map(bar -> ((SongBar) bar).getSongData())
				.filter(Objects::nonNull)
				.toArray(SongData[]::new);
		informationAccessor.getInformation(songs);
	}

	public void close() {
		if(dir.size == 0) {
			select.executeEvent(EventType.sort);
			return;
		}

		final DirectoryBar current = dir.removeLast();
		final DirectoryBar parent = dir.size > 0 ? dir.last() : null;
		dir.addLast(current);
		updateBar(parent);
		select.play(FOLDER_CLOSE);
	}

	public Queue<DirectoryBar> getDirectory() {
		return dir;
	}

	public String getDirectoryString() {
		return dirString;
	}

	public Bar getSelected() {
		return currentsongs != null && selectedindex >= 0 && selectedindex < currentsongs.length
				? currentsongs[selectedindex] : null;
	}

	public void setSelected(Bar bar) {
		for (int i = 0; i < currentsongs.length; i++) {
			if (currentsongs[i].getTitle().equals(bar.getTitle())) {
				selectedindex = i;
				saveCursorState(directoryKey(dir), currentsongs[selectedindex]);
				select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
						currentsongs[selectedindex].getRivalScore());
				break;
			}
		}
	}

	public float getSelectedPosition() {
		return currentsongs != null && currentsongs.length > 0 ? ((float) selectedindex) / currentsongs.length : 0;
	}

	public void setSelectedPosition(float value) {
		if (value >= 0 && value < 1) {
			selectedindex = (int) (currentsongs.length * value);
		}
		saveCursorState(directoryKey(dir), currentsongs[selectedindex]);
		select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
				currentsongs[selectedindex].getRivalScore());
	}

	public void move(boolean inclease) {
		if (inclease) {
			selectedindex++;
		} else {
			selectedindex += currentsongs.length - 1;
		}
		selectedindex = selectedindex % currentsongs.length;
		saveCursorState(directoryKey(dir), currentsongs[selectedindex]);
		select.getScoreDataProperty().update(currentsongs[selectedindex].getScore(),
				currentsongs[selectedindex].getRivalScore());
	}

	private Bar createCommandBar(MusicSelector select, CommandFolder folder) {
		return (folder.getFolder() != null && folder.getFolder().length > 0 || folder.getRandomCourse() != null && folder.getRandomCourse().length > 0) ?
			new ContainerBar(folder.getName(), Stream.concat(
					Stream.of(folder.getFolder()).map(child -> createCommandBar(select, child))
					,Stream.of(folder.getRandomCourse()).map(RandomCourseBar::new)).toArray(Bar[]::new)) : 
			new CommandBar(select, folder.getName(), folder.getSql(), folder.isShowall());
	}

	public void addSearch(SearchWordBar bar) {
		for (SearchWordBar s : search) {
			if (s.getTitle().equals(bar.getTitle())) {
				search.removeValue(s, true);
				break;
			}
		}
		if (search.size >= select.resource.getConfig().getMaxSearchBarCount()) {
			search.removeIndex(0);
		}
		search.add(bar);
		structureDirty = true;
	}

	public void addRandomCourse(GradeBar bar, String dirString) {
		if (randomCourseResult.size >= 100) {
			randomCourseResult.removeIndex(0);
		}
		randomCourseResult.add(new RandomCourseResult(bar, dirString));
		structureDirty = true;
	}

	synchronized public void setAppendDirectoryBar(String key, Bar bar) {
		if (key == null) {
			return;
		}
		if (bar == null) {
			this.appendFolders.remove(key);
		} else {
			this.appendFolders.put(key, bar);
		}
		structureDirty = true;
	}

	synchronized public Bar removeAppendDirectoryBar(String key) {
		if (key == null) {
			return null;
		}
		final Bar removed = this.appendFolders.remove(key);
		if (removed != null) {
			structureDirty = true;
		}
		return removed;
	}

	synchronized public Bar getAppendDirectoryBar(String key) {
		return key == null ? null : this.appendFolders.get(key);
	}

	public boolean isAtRootDirectory() {
		return dir.size == 0;
	}

	public boolean isViewingDirectory(DirectoryBar target) {
		return target != null && dir.size > 0 && dir.last() == target;
	}

	public boolean isInDirectorySubtree(DirectoryBar target) {
		return target != null && dir.indexOf(target, true) != -1;
	}

	/**
	 * Removes every stale reference to a deleted dynamic directory bar from {@code dir} and {@code sourcebars}.
	 * Returns {@code true} if the currently open directory stack contained {@code removedBar} and was truncated.
	 */
	public boolean evictRemovedDirectoryBar(Bar removedBar) {
		if (removedBar == null) {
			return false;
		}
		boolean evictedFromActiveDir = false;
		if (removedBar instanceof DirectoryBar removedDir) {
			final int idx = dir.indexOf(removedDir, true);
			if (idx != -1) {
				evictedFromActiveDir = true;
				while (dir.size > idx) {
					dir.removeLast();
					if (sourcebars.size > dir.size) {
						sourcebars.removeLast();
					}
				}
				while (sourcebars.size > dir.size) {
					sourcebars.removeLast();
				}
				structureDirty = true;
			}
		}
		final int sourceCount = sourcebars.size;
		for (int i = 0; i < sourceCount; i++) {
			final Bar entry = sourcebars.removeFirst();
			if (entry == removedBar) {
				sourcebars.addLast(null);
				structureDirty = true;
			} else {
				sourcebars.addLast(entry);
			}
		}
		return evictedFromActiveDir;
	}

	public static final class CommandFolder {

		private String name;
		private CommandFolder[] folder = new CommandFolder[0];
		private String sql;
		private RandomCourseData[] rcourse = RandomCourseData.EMPTY;
		private boolean showall = false;

		public String getName() {
			return name;
		}

		public void setName(String name) {
			this.name = name;
		}

		public CommandFolder[] getFolder() {
			return folder;
		}

		public void setFolder(CommandFolder[] songs) {
			this.folder = songs;
		}

		public String getSql() {
			return sql;
		}

		public void setSql(String sql) {
			this.sql = sql;
		}

		public RandomCourseData[] getRandomCourse() { return rcourse; }

		public void setRandomCourse(RandomCourseData[] course) { this.rcourse = course; }

		public boolean isShowall() {
			return showall;
		}

		public void setShowall(boolean showall) {
			this.showall = showall;
		}
	}

	private record RandomCourseResult(GradeBar course, String dirString) {
	}

	/**
	 * 選曲バー内のスコアデータ等を読み込むためのスレッド
	 */
	static final class BarContentsLoaderThread extends Thread {

		private final MusicSelector select;
		/**
		 * データ読み込み対象の選曲バー
		 */
		private final Bar[] bars;
		private final BarSorter sorter;
		private final int pinned;
		private int loadedLnMode;
		private volatile Bar[] scoreOrder;
		/**
		 * 読み込み終了フラグ
		 */
		private volatile boolean stop = false;
		private volatile boolean nonPixmapPhaseCompleted = false;
		/** 読み込み中にライバルを変えられても、名前とスコアの組を保つ。 / Taken together: the rival may change while loading. */
		private final ScoreDataCache rival;
		private final boolean virtualRivalActive;
		private final String rivalName;
		private final int loadedScoringContext;
		private final boolean loadedSyncScoring;

		public BarContentsLoaderThread(MusicSelector select, Bar[] bar) {
			this(select, bar, null, 0);
		}

		BarContentsLoaderThread(MusicSelector select, Bar[] bar, boolean ignoredPixmapsOnly) {
			this(select, bar, null, 0);
		}

		BarContentsLoaderThread(MusicSelector select, Bar[] bar, boolean ignoredPixmapsOnly, BarSorter sorter, int pinned) {
			this(select, bar, sorter, pinned);
		}

		private BarContentsLoaderThread(MusicSelector select, Bar[] bar, BarSorter sorter, int pinned) {
			super("selection-bar-loader");
			this.sorter = sorter;
			this.pinned = pinned;
			this.select = select;
			this.bars = bar;
			this.rival = select.getRivalScoreDataCache();
			this.virtualRivalActive = select.isVirtualOppositeRuleRivalActive();
			this.rivalName = rival != null && select.getRival() != null ? select.getRival().getName() : null;
			final ScoreDataCache sc = select.getScoreDataCache();
			this.loadedScoringContext = sc instanceof PrimaryScoreDataCache cache ? cache.selectionContext() : 0;
			final PlayerConfig cfg = select.resource != null ? select.resource.getPlayerConfig() : null;
			this.loadedSyncScoring = cfg != null && cfg.isSyncScoring();
		}

		boolean isContextStale() {
			if (stop || rival != select.getRivalScoreDataCache()) {
				return true;
			}
			final PlayerConfig cfg = select.resource != null ? select.resource.getPlayerConfig() : null;
			if (cfg != null && cfg.isSyncScoring() != loadedSyncScoring) {
				return true;
			}
			final ScoreDataCache sc = select.getScoreDataCache();
			return sc instanceof PrimaryScoreDataCache cache && cache.selectionContext() != loadedScoringContext;
		}

		@Override
		public void run() {
			if (stop) {
				return;
			}
			final MainController main = select.main;
			boolean nonPixmapFailed = false;
			boolean fetched = false;
			final PlayerConfig config = select.resource.getPlayerConfig();
			final int lnmode = config.getLnmode();
			final ScoreDataCache scoreCache = select.getScoreDataCache();

			final SongData[] songs = Stream.of(bars).filter(bar -> bar instanceof SongBar && ((SongBar) bar).existsSong())
					.map(bar -> ((SongBar) bar).getSongData()).toArray(SongData[]::new);

			// Batched score prefetch for all SongBars (refreshes reused ContainerBar SongBars across rule switches).
			if (!isContextStale() && scoreCache != null) {
				try {
					final List<SongData> pendingSongs = new ArrayList<>();
					final Map<SongData, List<SongBar>> barsBySong = new IdentityHashMap<>();
					for (Bar bar : bars) {
						if (isContextStale()) {
							break;
						}
						if (bar instanceof SongBar sb && sb.existsSong()) {
							SongData sd = sb.getSongData();
							if (barsBySong.putIfAbsent(sd, new ArrayList<>(1)) == null) {
								pendingSongs.add(sd);
							}
							barsBySong.get(sd).add(sb);
						}
					}
					if (!pendingSongs.isEmpty() && !isContextStale()) {
						for (List<SongBar> targetBars : barsBySong.values()) {
							for (SongBar sb : targetBars) {
								if (sb.getScore() != null && !scoreCache.existsScoreDataCache(sb.getSongData(), lnmode)) {
									sb.setScore(null);
								}
							}
						}
						fetched = true;
						scoreCache.readScoreDatas((sd, score) -> {
							if (isContextStale()) {
								return;
							}
							List<SongBar> targetBars = barsBySong.get(sd);
							if (targetBars != null) {
								for (SongBar sb : targetBars) {
									sb.setScore(score);
								}
							}
						}, pendingSongs.toArray(SongData[]::new), lnmode);
					}
				} catch (RuntimeException e) {
					nonPixmapFailed = true;
					Logger.getGlobal().warning("選曲バーのスコアを読み込めませんでした : " + e);
				}
			}

			// Batched rival score prefetch for compatible SongBars (clears/refreshes reused ContainerBar SongBars).
			if (!isContextStale()) {
				try {
					final List<SongData> pendingRivalSongs = rival != null ? new ArrayList<>() : null;
					final Map<SongData, List<SongBar>> rivalBarsBySong = rival != null ? new IdentityHashMap<>() : null;
					for (Bar bar : bars) {
						if (isContextStale()) {
							break;
						}
						if (bar instanceof SongBar sb && sb.existsSong()) {
							SongData sd = sb.getSongData();
							boolean compatible = rival != null && select.canCompareRival(sb);
							if (!compatible) {
								sb.setRivalScore(null);
							} else {
								if (rivalBarsBySong.putIfAbsent(sd, new ArrayList<>(1)) == null) {
									pendingRivalSongs.add(sd);
								}
								rivalBarsBySong.get(sd).add(sb);
							}
						}
					}
					if (pendingRivalSongs != null && !pendingRivalSongs.isEmpty() && !isContextStale()) {
						for (List<SongBar> targetBars : rivalBarsBySong.values()) {
							for (SongBar sb : targetBars) {
								if (sb.getRivalScore() != null && !rival.existsScoreDataCache(sb.getSongData(), lnmode)) {
									sb.setRivalScore(null);
								}
							}
						}
						fetched = true;
						rival.readScoreDatas((sd, rivalScore) -> {
							if (isContextStale()) {
								return;
							}
							if (rivalScore != null && (!virtualRivalActive
									|| rivalScore.getPlayer() == null || rivalScore.getPlayer().isEmpty())) {
								rivalScore.setPlayer(rivalName);
							}
							List<SongBar> targetBars = rivalBarsBySong.get(sd);
							if (targetBars != null) {
								for (SongBar sb : targetBars) {
									sb.setRivalScore(rivalScore);
								}
							}
						}, pendingRivalSongs.toArray(SongData[]::new), lnmode);
					}
				} catch (RuntimeException e) {
					nonPixmapFailed = true;
					Logger.getGlobal().warning("選曲バーのライバルスコアを読み込めませんでした : " + e);
				}
			}

			// Publish only after both batches. Keep the original array stable for the rest of
			// this loader (replays, folder lamps), and keep random actions pinned.
			if (fetched && !isContextStale() && sorter != null && sorter.isScoreDependent() && bars.length - pinned > 1) {
				Bar[] ordered = bars.clone();
				try {
					Arrays.sort(ordered, pinned, ordered.length, sorter.sorter);
					if (!isContextStale() && !Arrays.equals(bars, ordered)) {
						loadedLnMode = lnmode;
						scoreOrder = ordered;
					}
				} catch (RuntimeException failure) {
					Logger.getGlobal().warning("Could not sort newly loaded song scores: " + failure);
				}
			}

			// Per-bar replay lamps (SongBars & GradeBars only) and course scores.
			for (Bar bar : bars) {
				if (stop) {
					return;
				}
				try {
					if (bar instanceof SongBar sb && sb.existsSong()) {
						SongData sd = sb.getSongData();
						var effectiveRule = scoreCache instanceof PrimaryScoreDataCache cache
								? cache.effectiveRule(sd, lnmode) : bms.player.beatoraja.play.SecondaryScoringRule.BEATORAJA;
						for (int i = 0; !stop && i < MusicSelector.REPLAY; i++) {
							sb.setExistsReplay(i, main.getPlayDataAccessor().existsReplayData(sd.getSha256(), sd.hasUndefinedLongNote(), lnmode, i, effectiveRule));
						}
					} else if (bar instanceof GradeBar gb && gb.existsAllSongs()) {
						populateGradeBarScoresAndReplays(gb, main.getPlayDataAccessor(), config, lnmode);
					}
				} catch (RuntimeException e) {
					nonPixmapFailed = true;
					// 1 つのバーの失敗で、残りのスコアやバナーを読まないままにしない。 / One bar must not keep the others from loading.
					Logger.getGlobal().warning("選曲バーの情報を読み込めませんでした : " + e);
				}
			}
			if (stop) {
				return;
			}

			// Batched materialized folder-lamp rollups for all DirectoryBars (warm hit or single-batch cold build).
			if (!stop && select.resource.getConfig().isFolderlamp()) {
				select.getFolderLampIndex().updateDirectoryBars(select, bars, () -> stop);
			}
			if (stop) {
				return;
			}

			// loading song information in bounded chunks so stop takes effect promptly
			final SongInformationAccessor info = main.getInfoDatabase();
			if (info != null && songs.length > 0) {
				for (int start = 0; !stop && start < songs.length; start += 512) {
					int end = Math.min(start + 512, songs.length);
					info.getInformation(start == 0 && end == songs.length ? songs : Arrays.copyOfRange(songs, start, end));
				}
			}
			if (!isContextStale() && !nonPixmapFailed) {
				nonPixmapPhaseCompleted = true;
			}
		}

		boolean isNonPixmapPhaseCompleted() {
			return nonPixmapPhaseCompleted;
		}

		/**
		 * データ読み込みを中断する
		 */
		public void stopRunning() {
			stop = true;
			interrupt();
		}
	}
}
