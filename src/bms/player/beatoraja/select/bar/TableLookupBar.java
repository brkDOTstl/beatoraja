package bms.player.beatoraja.select.bar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseDataAccessor;
import bms.player.beatoraja.LocalTableFile;
import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableDataAccessor;
import bms.player.beatoraja.TableHashIndex.CourseEntry;
import bms.player.beatoraja.TableHashIndex.TableEntry;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.song.SongData;

/**
 * Virtual directory listing every difficulty table folder and course that contains a selected chart.
 * Preserves {@link bms.player.beatoraja.TableHashIndex#lookupAll} and
 * {@link bms.player.beatoraja.TableHashIndex#lookupCourses} order.
 */
public final class TableLookupBar extends DirectoryBar {

	private final SongData targetSong;
	private final List<TableEntry> entries;
	private final List<CourseEntry> courseEntries;
	private final String title;

	public TableLookupBar(MusicSelector selector, SongData targetSong, List<TableEntry> entries) {
		this(selector, targetSong, entries, List.of());
	}

	public TableLookupBar(MusicSelector selector, SongData targetSong, List<TableEntry> entries,
			List<CourseEntry> courseEntries) {
		super(selector);
		this.targetSong = Objects.requireNonNull(targetSong, "targetSong");
		this.entries = entries != null ? List.copyOf(entries) : List.of();
		this.courseEntries = courseEntries != null ? List.copyOf(courseEntries) : List.of();
		this.title = "Tables : " + targetSong.getFullTitle();
		setSortable(false);
	}

	public SongData getTargetSong() {
		return targetSong;
	}

	public List<TableEntry> getEntries() {
		return entries;
	}

	public List<CourseEntry> getCourseEntries() {
		return courseEntries;
	}

	@Override
	public String getTitle() {
		return title;
	}

	@Override
	public Bar[] getChildren() {
		Bar[] children = new Bar[entries.size() + courseEntries.size()];
		int idx = 0;
		for (int i = 0; i < entries.size(); i++) {
			children[idx++] = new TableEntryFolderBar(selector, entries.get(i), targetSong);
		}
		for (int i = 0; i < courseEntries.size(); i++) {
			children[idx++] = new CourseEntryBar(selector, courseEntries.get(i));
		}
		return children;
	}

	/** Child bar jumping into a specific {@code (table, folder)} while preserving return navigation. */
	public static final class TableEntryFolderBar extends DirectoryBar {
		private final TableEntry entry;
		private final SongData targetSong;
		private final String title;
		private HashBar resolvedFallback;

		public TableEntryFolderBar(MusicSelector selector, TableEntry entry, SongData targetSong) {
			super(selector);
			this.entry = Objects.requireNonNull(entry, "entry");
			this.targetSong = Objects.requireNonNull(targetSong, "targetSong");
			this.title = entry.tableName() + " / " + entry.folderName();
		}

		public TableEntry getEntry() {
			return entry;
		}

		public String getTableUrl() {
			return entry.tableUrl();
		}

		public String getTableName() {
			return entry.tableName();
		}

		public String getTableLevel() {
			return entry.folderName();
		}

		public SongData getTargetSong() {
			return targetSong;
		}

		@Override
		public String getTitle() {
			return title;
		}

		@Override
		public Bar[] getChildren() {
			HashBar level = resolveLevel();
			return level != null ? level.getChildren() : new Bar[0];
		}

		@Override
		public void updateFolderStatus() {
			HashBar level = resolveLevel();
			if (level != null) {
				level.updateFolderStatus();
				System.arraycopy(level.getLamps(), 0, getLamps(), 0, getLamps().length);
				System.arraycopy(level.getRivalLamps(), 0, getRivalLamps(), 0, getRivalLamps().length);
				System.arraycopy(level.getRanks(), 0, getRanks(), 0, getRanks().length);
			}
		}

		public HashBar resolveLevel() {
			HashBar live = selector.getBarManager().findTableLevel(
					entry.tableUrl(), entry.tableName(), entry.folderName());
			if (live != null) {
				return live;
			}
			if (resolvedFallback != null) {
				return resolvedFallback;
			}
			if (selector.resource == null || selector.resource.getConfig() == null) {
				return null;
			}
			TableDataAccessor accessor = new TableDataAccessor(selector.resource.getConfig().getTablepath());
			TableData cached = entry.tableUrl() != null ? accessor.readCache(entry.tableUrl()) : null;
			if (cached != null && cached.getFolder() != null) {
				for (TableData.TableFolder tf : cached.getFolder()) {
					if (tf != null && Objects.equals(tf.getName(), entry.folderName())) {
						resolvedFallback = new HashBar(selector, tf.getName(), tf.getSong());
						String tableKey = (entry.tableUrl() != null && !entry.tableUrl().isEmpty())
								? entry.tableUrl()
								: (entry.tableName() != null ? entry.tableName() : "");
						resolvedFallback.setNodeKey("hash:" + tableKey + "/" + (tf.getName() != null ? tf.getName() : ""));
						return resolvedFallback;
					}
				}
			}
			return null;
		}
	}

	/** Child bar opening the stage chart list of a matched course entry. */
	public static final class CourseEntryBar extends DirectoryBar {
		private final CourseEntry entry;
		private final String title;

		public CourseEntryBar(MusicSelector selector, CourseEntry entry) {
			super(selector);
			this.entry = Objects.requireNonNull(entry, "entry");
			this.title = entry.tableName() + " / " + entry.courseName()
					+ " (#" + entry.stageIndex() + "/" + entry.totalStages() + ")";
			setSortable(false);
		}

		public CourseEntry getEntry() {
			return entry;
		}

		public String getTableUrl() {
			return entry.tableUrl();
		}

		public String getTableName() {
			return entry.tableName();
		}

		public String getCourseName() {
			return entry.courseName();
		}

		public int getStageIndex() {
			return entry.stageIndex();
		}

		public int getTotalStages() {
			return entry.totalStages();
		}

		@Override
		public String getTitle() {
			return title;
		}

		@Override
		public Bar[] getChildren() {
			SongData[] songs = resolveCourseSongs();
			if (songs == null || songs.length == 0) {
				return new Bar[0];
			}
			List<Bar> result = new ArrayList<>(songs.length);
			for (SongData sd : songs) {
				if (sd != null) {
					result.add(new SongBar(sd));
				}
			}
			return result.toArray(Bar[]::new);
		}

		private SongData[] resolveCourseSongs() {
			if (selector != null && selector.getBarManager() != null
					&& entry.source() != bms.player.beatoraja.TableHashIndex.CourseSource.LOCAL_COURSE) {
				GradeBar live = selector.getBarManager().findTableCourse(entry);
				if (live != null && live.getSongDatas() != null && live.getSongDatas().length > 0) {
					return live.getSongDatas();
				}
			}
			CourseData resolved = resolveCourseDataFallback();
			if (resolved == null || resolved.getSong() == null || resolved.getSong().length == 0) {
				return new SongData[0];
			}
			SongData[] raw = resolved.getSong();
			if (selector == null || selector.getSongDatabase() == null) {
				return raw;
			}
			Set<String> hashes = new LinkedHashSet<>();
			for (SongData s : raw) {
				if (s == null) continue;
				if (s.getSha256() != null && !s.getSha256().isEmpty()) {
					hashes.add(s.getSha256());
				} else if (s.getMd5() != null && !s.getMd5().isEmpty()) {
					hashes.add(s.getMd5());
				}
			}
			if (hashes.isEmpty()) {
				return raw;
			}
			SongData[] dbSongs = selector.getSongDatabase().getSongDatas(hashes.toArray(String[]::new));
			int capacity = Math.max(16, dbSongs.length * 2);
			Map<String, Integer> md5Index = new HashMap<>(capacity);
			Map<String, Integer> shaIndex = new HashMap<>(capacity);
			for (int i = 0; i < dbSongs.length; i++) {
				SongData sd = dbSongs[i];
				if (sd == null) continue;
				if (sd.getMd5() != null && !sd.getMd5().isEmpty()) md5Index.putIfAbsent(sd.getMd5(), i);
				if (sd.getSha256() != null && !sd.getSha256().isEmpty()) shaIndex.putIfAbsent(sd.getSha256(), i);
			}
			SongData[] resolvedSongs = new SongData[raw.length];
			for (int i = 0; i < raw.length; i++) {
				SongData stage = raw[i];
				if (stage == null) continue;
				SongData match = SongBar.findFirstMatchingSong(dbSongs, md5Index, shaIndex, stage);
				if (match != null) {
					match.merge(stage);
					resolvedSongs[i] = match;
				} else {
					resolvedSongs[i] = stage;
				}
			}
			return resolvedSongs;
		}

		private CourseData resolveCourseDataFallback() {
			final String tablePath = (selector != null && selector.resource != null && selector.resource.getConfig() != null)
					? selector.resource.getConfig().getTablepath() : null;
			final String sourceFile = entry.sourceFile();
			if (entry.source() == bms.player.beatoraja.TableHashIndex.CourseSource.LOCAL_COURSE) {
				if (sourceFile != null && !sourceFile.isEmpty()) {
					Path p = Paths.get(sourceFile);
					if (Files.isRegularFile(p)) {
						CourseData[] courses = readCourseFileReadOnly(p);
						CourseData matched = findCourse(courses, entry);
						if (matched != null) {
							return matched;
						}
					}
					// Explicit sourceFile was recorded; never fall back to a different JSON file!
					return null;
				}
				if (Files.isDirectory(Paths.get("course"))) {
					CourseData[] courses = new CourseDataAccessor("course").readAll();
					return findCourse(courses, entry);
				}
				return null;
			}
			if (sourceFile != null && !sourceFile.isEmpty()) {
				Path p = Paths.get(sourceFile);
				if (Files.isRegularFile(p)) {
					TableData cached = TableData.read(p);
					CourseData matched = findCourse(cached != null ? cached.getCourse() : null, entry);
					if (matched != null) {
						return matched;
					}
				}
			}
			if (entry.source() == bms.player.beatoraja.TableHashIndex.CourseSource.TABLE) {
				if (tablePath != null && entry.tableUrl() != null && !entry.tableUrl().isEmpty()) {
					TableData cached = new TableDataAccessor(tablePath).readCache(entry.tableUrl());
					return findCourse(cached != null ? cached.getCourse() : null, entry);
				}
				return null;
			}
			if (tablePath != null) {
				TableData local = new TableDataAccessor(tablePath).read(LocalTableFile.FILE_NAME);
				return findCourse(local != null ? local.getCourse() : null, entry);
			}
			return null;
		}

		private static CourseData[] readCourseFileReadOnly(Path p) {
			try {
				com.badlogic.gdx.utils.Json json = new com.badlogic.gdx.utils.Json();
				json.setIgnoreUnknownFields(true);
				try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(p))) {
					CourseData[] arr = json.fromJson(CourseData[].class, in);
					if (arr != null) {
						List<CourseData> valid = new ArrayList<>(arr.length);
						for (CourseData cd : arr) {
							if (cd != null && cd.validate()) {
								valid.add(cd);
							}
						}
						return valid.toArray(CourseData[]::new);
					}
				} catch (java.io.IOException | RuntimeException ignored) {
				}
				try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(p))) {
					CourseData single = json.fromJson(CourseData.class, in);
					if (single != null && single.validate()) {
						return new CourseData[] { single };
					}
				} catch (java.io.IOException | RuntimeException ignored) {
				}
			} catch (RuntimeException ignored) {
			}
			return new CourseData[0];
		}

		private static CourseData findCourse(CourseData[] courses, CourseEntry entry) {
			if (courses == null || courses.length == 0 || entry == null) {
				return null;
			}
			int idx = entry.courseIndex();
			if (idx >= 0 && idx < courses.length && entry.matchesCourse(courses[idx])) {
				return courses[idx];
			}
			for (CourseData cd : courses) {
				if (entry.matchesCourse(cd)) {
					return cd;
				}
			}
			return null;
		}
	}
}
