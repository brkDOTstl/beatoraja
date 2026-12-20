package bms.player.beatoraja;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.player.beatoraja.song.SongData;

/**
 * 難易度表データ
 *
 * @author exch
 */
public class TableData implements Validatable {
	
	/**
	 * 難易度表URL
	 */
	private String url = "";
	/**
	 * 難易度表名
	 */
	private String name = "";
	private String tag = "";
	
	private TableFolder[] folder = TableFolder.EMPTY;
	
	private CourseData[] course = CourseData.EMPTY;
	
	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public TableFolder[] getFolder() {
		return folder;
	}

	public void setFolder(TableFolder[] folder) {
		this.folder = folder;
	}

	public CourseData[] getCourse() {
		return course;
	}

	public void setCourse(CourseData[] grade) {
		this.course = grade;
	}

	public String getUrl() {
		return url;
	}

	public void setUrl(String url) {
		this.url = url;
	}

	public String getTag() {
		return tag;
	}

	public void setTag(String tag) {
		this.tag = tag;
	}
	
	public void shrink() {
		for(CourseData c : course) {
			c.shrink();
		}
		for(TableFolder tf : folder) {
			tf.shrink();
		}
	}

	public boolean validate() {
		if(name == null || name.length() == 0) {
			return false;
		}
		folder = folder != null ? Validatable.removeInvalidElements(folder) : TableFolder.EMPTY;
		course = course != null ? Validatable.removeInvalidElements(course) : CourseData.EMPTY;;
		return folder.length + course.length > 0;
	}
	
	public static TableData read(Path p) {
		if (p == null) {
			return null;
		}
		final String lower = p.toString().toLowerCase(Locale.ROOT);
		final boolean isBmt = lower.endsWith(".bmt");
		final boolean isJson = lower.endsWith(".json");
		if (!isBmt && !isJson) {
			return null;
		}
		try (InputStream raw = Files.newInputStream(p);
				InputStream decompressed = isBmt ? new GZIPInputStream(raw) : null;
				BufferedInputStream bis = new BufferedInputStream(decompressed != null ? decompressed : raw)) {
			Json json = new Json();
			json.setIgnoreUnknownFields(true);
			TableData td = json.fromJson(TableData.class, bis);
			if (td == null || !td.validate()) {
				td = null;
			}
			return td;
		} catch (Throwable e) {
			return null;
		}
	}

	public static void write(Path p, TableData td) {
		writeWithResult(p, td);
	}

	/**
	 * Writes {@code td} to {@code p} ({@code .bmt} or {@code .json}) and returns {@code true} only
	 * when {@code td} validates and atomic persistence completes cleanly.
	 */
	public static boolean writeWithResult(Path p, TableData td) {
		if (p == null || td == null || !td.validate()) {
			return false;
		}
		final String pathStr = p.toString().toLowerCase(Locale.ROOT);
		final boolean isBmt = pathStr.endsWith(".bmt");
		final boolean isJson = pathStr.endsWith(".json");
		if (!isBmt && !isJson) {
			Logger.getGlobal().warning("Unsupported table file extension: " + p);
			return false;
		}
		try {
			td.shrink();
			byte[] json = toJson(td).getBytes(java.nio.charset.StandardCharsets.UTF_8);
			if (isBmt) {
				var compressed = new java.io.ByteArrayOutputStream();
				try (var gzip = new GZIPOutputStream(compressed)) {
					gzip.write(json);
				}
				SafeFiles.write(p, compressed.toByteArray());
			} else {
				SafeFiles.write(p, json);
			}
			return true;
		} catch (IOException | RuntimeException e) {
			Logger.getGlobal().warning("Failed to write table data to " + p + " : " + e.getMessage());
			return false;
		}
	}

	static String toJson(TableData td) {
		Json json = new Json();
		json.setElementType(TableData.class, "folder", ArrayList.class);
		json.setElementType(TableData.TableFolder.class, "songs", ArrayList.class);
		json.setElementType(TableData.class, "course", ArrayList.class);
		json.setElementType(CourseData.class, "trophy", ArrayList.class);
		json.setOutputType(OutputType.json);
		return json.prettyPrint(td);
	}

	public static class TableFolder implements Validatable {

		public static final TableFolder[] EMPTY = new TableFolder[0];
		
		private String name;
		private SongData[] songs = new SongData[0];

		public String getName() {
			return name;
		}

		public void setName(String name) {
			this.name = name;
		}

		public SongData[] getSong() {
			return songs;
		}

		public void setSong(SongData[] songs) {
			this.songs = songs;
		}
		
		public void shrink() {
			for(SongData song : songs) {
				song.shrink();
			}
		}

		@Override
		public boolean validate() {
			songs = Validatable.removeInvalidElements(songs);
			return name != null && name.length() > 0 && songs.length > 0;
		}
	}

}
