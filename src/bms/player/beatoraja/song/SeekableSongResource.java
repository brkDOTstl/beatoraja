package bms.player.beatoraja.song;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Optional extension of {@link SongResource} for resources backed by a contiguous
 * uncompressed byte range inside a local container (such as a STORE-mode ZIP64 / {@code .bmsz} pack).
 * <p>
 * Exposed as a separate sub-interface (rather than adding methods called on every {@link SongResource})
 * so existing {@link SongResource} implementations and dynamic test proxies remain 100% unaffected.
 */
public interface SeekableSongResource extends SongResource {

	/** Contiguous byte range {@code [dataOffset, dataOffset + size)} inside a local file. */
	record StoredSlice(Path archive, long dataOffset, long size) {
		public StoredSlice {
			if (archive == null) {
				throw new IllegalArgumentException("archive must not be null");
			}
			if (dataOffset < 0 || size < 0) {
				throw new IllegalArgumentException("Invalid stored slice range: offset=" + dataOffset + ", size=" + size);
			}
		}
	}

	/**
	 * Returns the backing byte range when this resource is stored uncompressed in a local pack,
	 * or {@link Optional#empty()} for directories, compressed entries, or non-seekable archives.
	 */
	Optional<StoredSlice> storedSlice() throws IOException;
}
