package bms.player.beatoraja.mod;

import java.util.ArrayList;
import java.util.List;

import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.DirectoryBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;

/**
 * Non-sortable dynamic root folder bar owned by an external {@link BeatorajaMod}.
 * <p>
 * Preserves the exact caller-specified chart ordering AND duplicate entries (e.g. {@code [A, B, A]})
 * without deduplication or user sort-order scrambling, while remaining completely independent of
 * exclusive select-bar/filter sessions.
 */
public final class ModOrderedSongFolderBar extends DirectoryBar {

	private final String modId;
	private final String folderKey;
	private volatile String title;
	private volatile List<SongData> orderedSongs;

	public ModOrderedSongFolderBar(
			MusicSelector selector,
			String modId,
			String folderKey,
			String title,
			List<SongData> songs) {
		super(selector);
		setSortable(false);
		this.modId = modId == null ? "" : modId;
		this.folderKey = folderKey == null ? "" : folderKey;
		this.title = sanitizeTitle(title, folderKey);
		this.orderedSongs = copyNonNullSongs(songs);
	}

	public String getModId() {
		return modId;
	}

	public String getFolderKey() {
		return folderKey;
	}

	public List<SongData> getOrderedSongs() {
		return orderedSongs;
	}

	public void updateContents(String title, List<SongData> songs) {
		this.title = sanitizeTitle(title, folderKey);
		this.orderedSongs = copyNonNullSongs(songs);
	}

	@Override
	public String getTitle() {
		return title;
	}

	@Override
	public boolean isSortable() {
		return false;
	}

	@Override
	public Bar[] getChildren() {
		final List<SongData> snapshot = orderedSongs;
		final Bar[] children = new Bar[snapshot.size()];
		for (int i = 0; i < snapshot.size(); i++) {
			children[i] = new SongBar(snapshot.get(i));
		}
		return children;
	}

	@Override
	public void updateFolderStatus() {
		if (selector == null || selector.main == null || selector.getScoreDataCache() == null) {
			return;
		}
		final List<SongData> snapshot = orderedSongs;
		if (snapshot.isEmpty()) {
			clear();
			return;
		}
		super.updateFolderStatus(snapshot.toArray(SongData[]::new));
	}

	private static String sanitizeTitle(String title, String fallback) {
		if (title != null && !title.isBlank()) {
			return title;
		}
		return fallback != null && !fallback.isBlank() ? fallback : "[MOD]";
	}

	private static List<SongData> copyNonNullSongs(List<SongData> songs) {
		if (songs == null || songs.isEmpty()) {
			return List.of();
		}
		final List<SongData> copy = new ArrayList<>(songs.size());
		for (SongData s : songs) {
			if (s != null) {
				copy.add(s);
			}
		}
		return List.copyOf(copy);
	}
}
