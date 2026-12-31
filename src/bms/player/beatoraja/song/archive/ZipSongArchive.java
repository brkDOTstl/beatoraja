package bms.player.beatoraja.song.archive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import bms.player.beatoraja.song.SeekableSongResource.StoredSlice;

/**
 * ZIP and {@code .bmsz} multi-song pack implementation backed by {@link PackHandleCache},
 * including single-pass CP932 ({@code MS932}) fallback for legacy Japanese archives.
 */
public final class ZipSongArchive extends SongArchive {

	public ZipSongArchive() {
		super(".zip", ".bmsz");
	}

	@Override
	public List<String> listEntries(Path archive) throws IOException {
		return PackHandleCache.getIndex(archive).orderedEntries;
	}

	@Override
	public long entrySize(Path archive, String entryName) throws IOException {
		return PackHandleCache.entrySize(archive, entryName);
	}

	@Override
	public InputStream openEntry(Path archive, String entryName) throws IOException {
		return PackHandleCache.openEntry(archive, entryName);
	}

	@Override
	public byte[] readEntry(Path archive, String entryName) throws IOException {
		long size = PackHandleCache.entrySize(archive, entryName);
		if (size > MAX_CHART_SIZE) {
			throw new IOException("ZIP chart is too large: " + entryName);
		}
		try (InputStream input = PackHandleCache.openEntry(archive, entryName);
				ByteArrayOutputStream output = new ByteArrayOutputStream((int) Math.min(Math.max(size, 0L), MAX_CHART_SIZE))) {
			return readLimited(input, output, MAX_CHART_SIZE, "ZIP chart is too large: " + entryName);
		}
	}

	@Override
	public boolean hasEntry(Path archive, String entryName) throws IOException {
		return PackHandleCache.hasEntry(archive, entryName);
	}

	@Override
	public boolean hasDirectory(Path archive, String dirName) throws IOException {
		return PackHandleCache.hasDirectory(archive, dirName);
	}

	@Override
	public Optional<StoredSlice> storedSlice(Path archive, String entryName) throws IOException {
		return PackHandleCache.storedSlice(archive, entryName);
	}

	@Override
	public String cacheKey(Path archive) {
		return PackHandleCache.cacheStamp(archive);
	}

	@Override
	SongArchives.Lease openLease(Path archive) {
		return PackHandleCache.openLease(archive);
	}

	@Override
	void invalidateCache(Path archive) {
		PackHandleCache.invalidate(archive);
	}

	@Override
	List<PackHandleCache.ChildEntry> listDirectChildren(Path archive, String dirName) throws IOException {
		return PackHandleCache.listDirectChildren(archive, dirName);
	}

	@Override
	public void extract(Path archive, Path root, Predicate<String> filter, long maxSize, BooleanSupplier active)
			throws IOException {
		PackHandleCache.PackIndex index = PackHandleCache.getIndex(archive);
		long extractedSize = 0;
		Set<String> names = new HashSet<>();
		byte[] buffer = new byte[8192];
		try (SongArchives.Lease ignored = PackHandleCache.openLease(archive)) {
			for (String entryName : index.orderedEntries) {
				requireActive(active);
				String name = checkedEntryName(names, entryName);
				if (!filter.test(name)) {
					continue;
				}
				try (InputStream input = PackHandleCache.openEntry(archive, name)) {
					extractedSize = extractEntry(input, root, name, buffer, extractedSize, archive, maxSize, active);
				}
			}
		}
	}

	private String checkedEntryName(Set<String> names, String entryName) throws IOException {
		String name = normalizeEntryNameOrNull(entryName);
		if (name == null || !names.add(name)) {
			throw new IOException("Unsafe ZIP entry: " + entryName);
		}
		return name;
	}

	private long extractEntry(InputStream input, Path root, String entryName, byte[] buffer, long extractedSize,
			Path archive, long maxSize, BooleanSupplier active) throws IOException {
		requireActive(active);
		Path target = extractionTarget(root, entryName, "ZIP entry");
		Files.createDirectories(target.getParent());
		try (OutputStream output = Files.newOutputStream(target)) {
			int read;
			while ((read = input.read(buffer)) >= 0) {
				requireActive(active);
				extractedSize += read;
				if (extractedSize > maxSize) {
					throw new IOException("ZIP is too large after extraction: " + archive);
				}
				output.write(buffer, 0, read);
			}
		}
		return extractedSize;
	}
}
