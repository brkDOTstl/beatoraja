package bms.player.beatoraja.select.bar;

import java.util.List;
import java.util.Objects;

import bms.player.beatoraja.TableData;
import bms.player.beatoraja.TableDataAccessor;
import bms.player.beatoraja.TableHashIndex.TableEntry;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.song.SongData;

/**
 * Virtual directory listing every difficulty table folder that contains a selected chart.
 * Preserves {@link bms.player.beatoraja.TableHashIndex#lookupAll} URL priority order.
 */
public final class TableLookupBar extends DirectoryBar {

	private final SongData targetSong;
	private final List<TableEntry> entries;
	private final String title;

	public TableLookupBar(MusicSelector selector, SongData targetSong, List<TableEntry> entries) {
		super(selector);
		this.targetSong = Objects.requireNonNull(targetSong, "targetSong");
		this.entries = entries != null ? List.copyOf(entries) : List.of();
		this.title = "Tables : " + targetSong.getFullTitle();
		setSortable(false);
	}

	public SongData getTargetSong() {
		return targetSong;
	}

	public List<TableEntry> getEntries() {
		return entries;
	}

	@Override
	public String getTitle() {
		return title;
	}

	@Override
	public Bar[] getChildren() {
		Bar[] children = new Bar[entries.size()];
		for (int i = 0; i < entries.size(); i++) {
			children[i] = new TableEntryFolderBar(selector, entries.get(i), targetSong);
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
}
