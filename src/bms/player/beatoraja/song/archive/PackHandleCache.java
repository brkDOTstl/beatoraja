package bms.player.beatoraja.song.archive;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import bms.player.beatoraja.song.SeekableSongResource.StoredSlice;

/**
 * Two-tier cache for ZIP / {@code .bmsz} song archives:
 * <ol>
 *   <li><b>Tier 1 ({@code PackIndex} LRU, zero OS handles)</b>: parses the central directory once per
 *       {@code (canonicalPath, fileSize, mtimeNanos)} using UTF-8 with single-pass CP932 ({@code MS932})
 *       fallback, building O(1) exact-path, case-folded, and directory-children indexes.</li>
 *   <li><b>Tier 2 (ref-counted {@code FileChannel} pool + scoped {@code Lease})</b>: shares one read-only
 *       positional {@link java.nio.channels.FileChannel} across concurrent entry streams and closes it
 *       immediately when {@code refCount == 0}, guaranteeing zero leaked Windows file locks when idle.</li>
 * </ol>
 */
final class PackHandleCache {

	private static final int MAX_CACHED_INDEXES = 64;
	private static final int MAX_CHANNEL_RECOVERY_RETRIES = 2;
	private static final int LOCAL_FILE_HEADER_SIGNATURE = 0x04034b50;
	private static final int LOCAL_FILE_HEADER_FIXED_BYTES = 30;
	private static final Charset LEGACY_ZIP_CHARSET = Charset.forName("MS932");
	private static final Comparator<EntryMeta> UTF8_BYTE_ORDER = (a, b) ->
			Arrays.compareUnsigned(a.utf8Bytes(), b.utf8Bytes());

	private static final Object INDEX_LOCK = new Object();
	private static final Map<Path, PackIndex> INDEX_CACHE = new LinkedHashMap<>(MAX_CACHED_INDEXES + 1, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Path, PackIndex> eldest) {
			return size() > MAX_CACHED_INDEXES;
		}
	};

	private static final Object CHANNEL_LOCK = new Object();
	private static final Map<ChannelKey, SharedChannel> OPEN_CHANNELS = new HashMap<>();

	private static final AtomicLong PARSE_COUNT = new AtomicLong();
	private static final AtomicLong AMBIGUITY_WARNING_COUNT = new AtomicLong();

	static {
		Runtime.getRuntime().addShutdownHook(new Thread(PackHandleCache::closeAllChannels, "pack-handle-cleanup"));
	}

	private PackHandleCache() {
	}

	private static final SongArchives.Lease NOOP_LEASE = () -> { };

	static SongArchives.Lease openLease(Path archive) {
		if (archive == null) {
			return NOOP_LEASE;
		}
		Path key = canonical(archive);
		try {
			FileStamp stamp = readFileStamp(key);
			SharedChannel shared = acquireChannel(new ChannelKey(key, stamp));
			AtomicBoolean closed = new AtomicBoolean();
			return () -> {
				if (closed.compareAndSet(false, true)) {
					try {
						releaseChannel(shared);
					} catch (IOException ignored) {
					}
				}
			};
		} catch (IOException e) {
			return NOOP_LEASE;
		}
	}

	static PackIndex getIndex(Path archive) throws IOException {
		Path key = canonical(archive);
		BasicFileAttributes attrs = Files.readAttributes(key, BasicFileAttributes.class);
		if (!attrs.isRegularFile()) {
			throw new IOException("ZIP archive is not a regular file: " + archive);
		}
		FileStamp fileStamp = new FileStamp(attrs.size(), toNanos(attrs), attrs.fileKey());
		String stamp = key + ":" + fileStamp.size() + ":" + attrs.lastModifiedTime();

		synchronized (INDEX_LOCK) {
			PackIndex cached = INDEX_CACHE.get(key);
			if (cached != null && cached.fileStamp.equals(fileStamp)) {
				return cached;
			}
		}

		PackIndex built = buildIndex(key, fileStamp, stamp);
		synchronized (INDEX_LOCK) {
			PackIndex existing = INDEX_CACHE.get(key);
			if (existing != null && existing.fileStamp.equals(fileStamp)) {
				return existing;
			}
			INDEX_CACHE.put(key, built);
		}
		return built;
	}

	static String cacheStamp(Path archive) {
		try {
			return getIndex(archive).stamp;
		} catch (IOException e) {
			Path key = canonical(archive);
			try {
				BasicFileAttributes attrs = Files.readAttributes(key, BasicFileAttributes.class);
				return key + ":" + attrs.size() + ":" + attrs.lastModifiedTime();
			} catch (IOException ignored) {
				return key.toString();
			}
		}
	}

	static InputStream openEntry(Path archive, String entryName) throws IOException {
		PackIndex index = getIndex(archive);
		EntryMeta entry = index.resolveRequired(entryName);
		return openEntryStream(index, entry);
	}

	static long entrySize(Path archive, String entryName) throws IOException {
		PackIndex index = getIndex(archive);
		return index.resolveRequired(entryName).uncompressedSize();
	}

	static boolean hasEntry(Path archive, String entryName) throws IOException {
		return getIndex(archive).resolve(entryName) != null;
	}

	static boolean hasDirectory(Path archive, String dirName) throws IOException {
		return getIndex(archive).hasDirectory(dirName);
	}

	static List<ChildEntry> listDirectChildren(Path archive, String dirName) throws IOException {
		return getIndex(archive).listDirectChildren(dirName);
	}

	static Optional<StoredSlice> storedSlice(Path archive, String entryName) throws IOException {
		PackIndex index = getIndex(archive);
		EntryMeta entry = index.resolve(entryName);
		if (entry == null || entry.method() != ZipEntry.STORED) {
			return Optional.empty();
		}
		if (entry.compressedSize() != entry.uncompressedSize()) {
			throw new IOException("Corrupt STORED ZIP entry sizes: " + entry.name());
		}
		long dataOffset = entry.cachedDataOffset.get();
		if (dataOffset < 0) {
			SharedChannel[] holder = { acquireChannel(index.channelKey) };
			try {
				dataOffset = entry.resolveDataOffset(holder, index.channelKey);
			} finally {
				releaseChannel(holder[0]);
			}
		}
		return Optional.of(new StoredSlice(index.path, dataOffset, entry.uncompressedSize()));
	}

	static void invalidate(Path archive) {
		if (archive == null) {
			return;
		}
		Path key = canonical(archive);
		synchronized (INDEX_LOCK) {
			INDEX_CACHE.remove(key);
		}
	}

	static void clearCacheForTest() {
		synchronized (INDEX_LOCK) {
			INDEX_CACHE.clear();
		}
		PARSE_COUNT.set(0);
		AMBIGUITY_WARNING_COUNT.set(0);
	}

	static long getParseCountForTest() {
		return PARSE_COUNT.get();
	}

	static long getAmbiguityWarningCountForTest() {
		return AMBIGUITY_WARNING_COUNT.get();
	}

	static int getOpenChannelCountForTest() {
		synchronized (CHANNEL_LOCK) {
			return OPEN_CHANNELS.size();
		}
	}

	static void closeAllChannels() {
		List<java.nio.channels.FileChannel> channels;
		synchronized (CHANNEL_LOCK) {
			channels = new ArrayList<>(OPEN_CHANNELS.size());
			for (SharedChannel sc : OPEN_CHANNELS.values()) {
				sc.refCount = 0;
				channels.add(sc.channel);
			}
			OPEN_CHANNELS.clear();
		}
		for (java.nio.channels.FileChannel ch : channels) {
			try {
				ch.close();
			} catch (IOException ignored) {
			}
		}
		synchronized (INDEX_LOCK) {
			INDEX_CACHE.clear();
		}
	}

	private static InputStream openEntryStream(PackIndex index, EntryMeta entry) throws IOException {
		int method = entry.method();
		if (method == ZipEntry.STORED || method == ZipEntry.DEFLATED) {
			SharedChannel[] holder = { acquireChannel(index.channelKey) };
			try {
				long dataOffset = entry.resolveDataOffset(holder, index.channelKey);
				if (method == ZipEntry.STORED) {
					if (entry.compressedSize() != entry.uncompressedSize()) {
						throw new IOException("Corrupt STORED ZIP entry sizes: " + entry.name());
					}
					return new FileChannelSliceInputStream(holder[0], index.channelKey, dataOffset, entry.uncompressedSize());
				}
				FileChannelSliceInputStream raw = new FileChannelSliceInputStream(
						holder[0], index.channelKey, dataOffset, entry.compressedSize());
				return new DeflatedSliceInputStream(raw);
			} catch (IOException | RuntimeException e) {
				releaseChannel(holder[0]);
				throw e;
			}
		}

		// Fallback for uncommon ZIP compression methods (e.g. Deflate64 / BZip2).
		ZipFile zip = ZipFile.builder()
				.setPath(index.path)
				.setCharset(index.charset)
				.setUseUnicodeExtraFields(true)
				.get();
		try {
			ZipArchiveEntry ze = zip.getEntry(entry.rawArchiveName());
			if (ze == null || ze.isDirectory()) {
				throw new IOException("ZIP entry does not exist: " + entry.name());
			}
			return new CloseArchiveInputStream(zip.getInputStream(ze), zip);
		} catch (IOException | RuntimeException e) {
			zip.close();
			throw e;
		}
	}

	private static PackIndex buildIndex(Path key, FileStamp fileStamp, String stamp) throws IOException {
		PARSE_COUNT.incrementAndGet();
		List<RawEntry> rawEntries = new ArrayList<>();
		boolean needsLegacyCharset = false;

		try (ZipFile zip = ZipFile.builder()
				.setPath(key)
				.setCharset(StandardCharsets.UTF_8)
				.setUseUnicodeExtraFields(true)
				.setIgnoreLocalFileHeader(true)
				.get()) {
			Enumeration<ZipArchiveEntry> entries = zip.getEntries();
			int count = 0;
			while (entries.hasMoreElements()) {
				if (++count > SongArchive.MAX_ENTRY_COUNT) {
					throw new IOException("ZIP contains too many entries: " + key);
				}
				ZipArchiveEntry ze = entries.nextElement();
				if (ze.isDirectory()) {
					continue;
				}
				boolean utf8Flag = ze.getGeneralPurposeBit() != null && ze.getGeneralPurposeBit().usesUTF8ForNames();
				byte[] rawNameBytes = ze.getRawName();
				String utf8Name;
				if (utf8Flag) {
					utf8Name = ze.getName();
				} else {
					utf8Name = decodeStrictUtf8OrNull(rawNameBytes);
					if (utf8Name == null) {
						needsLegacyCharset = true;
					}
				}
				rawEntries.add(new RawEntry(
						ze.getName(),
						utf8Name,
						rawNameBytes,
						utf8Flag,
						ze.getLocalHeaderOffset(),
						ze.getCompressedSize(),
						ze.getSize(),
						ze.getMethod(),
						ze.getCrc()));
			}
		}

		Charset resolvedCharset = needsLegacyCharset ? LEGACY_ZIP_CHARSET : StandardCharsets.UTF_8;
		List<String> orderedEntries = new ArrayList<>(rawEntries.size());
		Map<String, EntryMeta> exactIndex = new HashMap<>(Math.max(16, rawEntries.size() * 2));
		Map<String, List<EntryMeta>> lowerMutable = new HashMap<>(Math.max(16, rawEntries.size() * 2));
		Set<String> directories = new HashSet<>();
		Map<String, LinkedHashMap<String, ChildEntry>> childrenByDir = new HashMap<>();

		if (!rawEntries.isEmpty()) {
			directories.add("");
		}

		for (RawEntry raw : rawEntries) {
			String decodedName;
			if (raw.utf8Flag || !needsLegacyCharset) {
				decodedName = raw.strictUtf8Name != null ? raw.strictUtf8Name : raw.commonsName;
			} else {
				decodedName = new String(raw.rawNameBytes, LEGACY_ZIP_CHARSET);
			}
			String normalized = SongArchive.normalizeEntryNameOrNull(decodedName);
			if (normalized == null || exactIndex.containsKey(normalized)) {
				throw new IOException("Unsafe ZIP entry: " + decodedName);
			}
			byte[] utf8Bytes = normalized.getBytes(StandardCharsets.UTF_8);
			EntryMeta meta = new EntryMeta(
					normalized,
					decodedName,
					utf8Bytes,
					raw.localHeaderOffset,
					raw.compressedSize,
					raw.uncompressedSize,
					raw.method,
					raw.crc32);
			orderedEntries.add(normalized);
			exactIndex.put(normalized, meta);
			String lower = normalized.toLowerCase(Locale.ROOT);
			lowerMutable.computeIfAbsent(lower, k -> new ArrayList<>(1)).add(meta);

			// Index ancestor directories and direct children in O(depth).
			int slash = normalized.indexOf('/');
			if (slash < 0) {
				childrenByDir.computeIfAbsent("", k -> new LinkedHashMap<>())
						.putIfAbsent(normalized, new ChildEntry(normalized, false));
			} else {
				String topDir = normalized.substring(0, slash);
				childrenByDir.computeIfAbsent("", k -> new LinkedHashMap<>())
						.putIfAbsent(topDir, new ChildEntry(topDir, true));
				directories.add(topDir);
				int pos = slash;
				while (true) {
					String parentDir = normalized.substring(0, pos);
					int nextSlash = normalized.indexOf('/', pos + 1);
					if (nextSlash < 0) {
						childrenByDir.computeIfAbsent(parentDir, k -> new LinkedHashMap<>())
								.putIfAbsent(normalized, new ChildEntry(normalized, false));
						break;
					} else {
						String childDir = normalized.substring(0, nextSlash);
						directories.add(childDir);
						childrenByDir.computeIfAbsent(parentDir, k -> new LinkedHashMap<>())
								.putIfAbsent(childDir, new ChildEntry(childDir, true));
						pos = nextSlash;
					}
				}
			}
		}

		Map<String, List<EntryMeta>> lowerIndex = new HashMap<>(lowerMutable.size() * 2);
		for (Map.Entry<String, List<EntryMeta>> e : lowerMutable.entrySet()) {
			List<EntryMeta> list = e.getValue();
			if (list.size() > 1) {
				list.sort(UTF8_BYTE_ORDER);
			}
			lowerIndex.put(e.getKey(), List.copyOf(list));
		}

		Map<String, List<String>> lowerDirIndex = new HashMap<>(Math.max(16, directories.size() * 2));
		for (String dir : directories) {
			lowerDirIndex.computeIfAbsent(dir.toLowerCase(Locale.ROOT), k -> new ArrayList<>(1)).add(dir);
		}
		for (List<String> list : lowerDirIndex.values()) {
			if (list.size() > 1) {
				list.sort((a, b) -> Arrays.compareUnsigned(
						a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));
			}
		}

		Map<String, List<ChildEntry>> directChildren = new HashMap<>(Math.max(16, childrenByDir.size() * 2));
		for (Map.Entry<String, LinkedHashMap<String, ChildEntry>> e : childrenByDir.entrySet()) {
			directChildren.put(e.getKey(), List.copyOf(e.getValue().values()));
		}

		return new PackIndex(
				key,
				fileStamp,
				stamp,
				resolvedCharset,
				List.copyOf(orderedEntries),
				Collections.unmodifiableMap(exactIndex),
				Collections.unmodifiableMap(lowerIndex),
				Collections.unmodifiableSet(directories),
				Collections.unmodifiableMap(lowerDirIndex),
				Collections.unmodifiableMap(directChildren));
	}

	private static String decodeStrictUtf8OrNull(byte[] raw) {
		if (raw == null) {
			return null;
		}
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(raw))
					.toString();
		} catch (CharacterCodingException e) {
			return null;
		}
	}

	private static SharedChannel acquireChannel(ChannelKey key) throws IOException {
		synchronized (CHANNEL_LOCK) {
			SharedChannel existing = OPEN_CHANNELS.get(key);
			if (existing != null) {
				if (existing.refCount > 0 && existing.isOpen()) {
					existing.refCount++;
					return existing;
				}
				OPEN_CHANNELS.remove(key, existing);
			}
		}
		FileChannel opened = FileChannel.open(key.canonicalPath(), StandardOpenOption.READ);
		SharedChannel winner = null;
		boolean closeOpened = false;
		synchronized (CHANNEL_LOCK) {
			SharedChannel existing = OPEN_CHANNELS.get(key);
			if (existing != null && existing.refCount > 0 && existing.isOpen()) {
				existing.refCount++;
				winner = existing;
				closeOpened = true;
			} else {
				winner = new SharedChannel(key, opened);
				OPEN_CHANNELS.put(key, winner);
			}
		}
		if (closeOpened) {
			try {
				opened.close();
			} catch (IOException ignored) {
			}
		}
		return winner;
	}

	private static void evictIfClosed(SharedChannel shared) {
		if (shared == null || shared.isOpen()) {
			return;
		}
		synchronized (CHANNEL_LOCK) {
			if (OPEN_CHANNELS.get(shared.key) == shared) {
				OPEN_CHANNELS.remove(shared.key);
			}
		}
	}

	private static SharedChannel reopenSameGeneration(SharedChannel dead, ChannelKey expectedKey) throws IOException {
		evictIfClosed(dead);
		FileStamp currentStamp = readFileStamp(expectedKey.canonicalPath());
		if (!expectedKey.stamp().equals(currentStamp)) {
			throw new IOException("Archive changed on disk during read: " + expectedKey.canonicalPath());
		}
		return acquireChannel(expectedKey);
	}

	private static void releaseChannel(SharedChannel shared) throws IOException {
		FileChannel toClose = null;
		synchronized (CHANNEL_LOCK) {
			if (shared.refCount > 0 && --shared.refCount == 0) {
				if (OPEN_CHANNELS.get(shared.key) == shared) {
					OPEN_CHANNELS.remove(shared.key);
				}
				toClose = shared.channel;
			}
		}
		if (toClose != null && toClose.isOpen()) {
			toClose.close();
		}
	}

	private static FileStamp readFileStamp(Path canonical) throws IOException {
		BasicFileAttributes attrs = Files.readAttributes(canonical, BasicFileAttributes.class);
		if (!attrs.isRegularFile()) {
			throw new IOException("ZIP archive is not a regular file: " + canonical);
		}
		return new FileStamp(attrs.size(), toNanos(attrs), attrs.fileKey());
	}

	private static Path canonical(Path archive) {
		return archive.toAbsolutePath().normalize();
	}

	private static long toNanos(BasicFileAttributes attrs) {
		var instant = attrs.lastModifiedTime().toInstant();
		return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
	}

	record FileStamp(long size, long mtimeNanos, Object fileKey) {
	}

	record ChannelKey(Path canonicalPath, FileStamp stamp) {
	}

	private record RawEntry(
			String commonsName,
			String strictUtf8Name,
			byte[] rawNameBytes,
			boolean utf8Flag,
			long localHeaderOffset,
			long compressedSize,
			long uncompressedSize,
			int method,
			long crc32) {
	}

	record ChildEntry(String entryName, boolean directory) {
	}

	static final class PackIndex {
		final Path path;
		final FileStamp fileStamp;
		final ChannelKey channelKey;
		final long fileSize;
		final long mtimeNanos;
		final String stamp;
		final Charset charset;
		final List<String> orderedEntries;
		private final Map<String, EntryMeta> exactIndex;
		private final Map<String, List<EntryMeta>> lowerIndex;
		private final Set<String> directories;
		private final Map<String, List<String>> lowerDirIndex;
		private final Map<String, List<ChildEntry>> directChildren;
		private final Set<String> loggedAmbiguities = ConcurrentHashMap.newKeySet();

		PackIndex(
				Path path,
				FileStamp fileStamp,
				String stamp,
				Charset charset,
				List<String> orderedEntries,
				Map<String, EntryMeta> exactIndex,
				Map<String, List<EntryMeta>> lowerIndex,
				Set<String> directories,
				Map<String, List<String>> lowerDirIndex,
				Map<String, List<ChildEntry>> directChildren) {
			this.path = path;
			this.fileStamp = fileStamp;
			this.channelKey = new ChannelKey(path, fileStamp);
			this.fileSize = fileStamp.size();
			this.mtimeNanos = fileStamp.mtimeNanos();
			this.stamp = stamp;
			this.charset = charset;
			this.orderedEntries = orderedEntries;
			this.exactIndex = exactIndex;
			this.lowerIndex = lowerIndex;
			this.directories = directories;
			this.lowerDirIndex = lowerDirIndex;
			this.directChildren = directChildren;
		}

		EntryMeta resolve(String entryName) {
			String norm = SongArchive.normalizeEntryNameOrNull(entryName);
			if (norm == null) {
				return null;
			}
			EntryMeta exact = exactIndex.get(norm);
			if (exact != null) {
				return exact;
			}
			String lower = norm.toLowerCase(Locale.ROOT);
			List<EntryMeta> candidates = lowerIndex.get(lower);
			if (candidates == null || candidates.isEmpty()) {
				return null;
			}
			if (candidates.size() == 1) {
				return candidates.get(0);
			}
			EntryMeta chosen = candidates.get(0);
			if (loggedAmbiguities.size() < 256 && loggedAmbiguities.add(lower)) {
				AMBIGUITY_WARNING_COUNT.incrementAndGet();
				String colliding = candidates.stream().map(EntryMeta::name).collect(Collectors.joining(", "));
				Logger.getGlobal().warning("Ambiguous case-folded archive entry in " + path + " for '" + norm
						+ "': candidates=[" + colliding + "]; selected deterministic UTF-8 tie-break '" + chosen.name() + "'");
			}
			return chosen;
		}

		EntryMeta resolveRequired(String entryName) throws IOException {
			EntryMeta entry = resolve(entryName);
			if (entry == null) {
				throw new IOException("ZIP entry does not exist: " + entryName);
			}
			return entry;
		}

		boolean hasDirectory(String dirName) {
			if (dirName == null || dirName.isEmpty()) {
				return directories.contains("");
			}
			String norm = SongArchive.normalizeEntryNameOrNull(dirName);
			if (norm == null) {
				return false;
			}
			return directories.contains(norm) || lowerDirIndex.containsKey(norm.toLowerCase(Locale.ROOT));
		}

		List<ChildEntry> listDirectChildren(String dirName) {
			if (dirName == null || dirName.isEmpty()) {
				return directChildren.getOrDefault("", List.of());
			}
			String norm = SongArchive.normalizeEntryNameOrNull(dirName);
			if (norm == null) {
				return List.of();
			}
			List<ChildEntry> exact = directChildren.get(norm);
			if (exact != null) {
				return exact;
			}
			List<String> folded = lowerDirIndex.get(norm.toLowerCase(Locale.ROOT));
			if (folded == null || folded.isEmpty()) {
				return List.of();
			}
			return directChildren.getOrDefault(folded.get(0), List.of());
		}
	}

	static final class EntryMeta {
		private final String name;
		private final String rawArchiveName;
		private final byte[] utf8Bytes;
		private final long localHeaderOffset;
		private final long compressedSize;
		private final long uncompressedSize;
		private final int method;
		private final long crc32;
		final AtomicLong cachedDataOffset = new AtomicLong(-1L);

		EntryMeta(
				String name,
				String rawArchiveName,
				byte[] utf8Bytes,
				long localHeaderOffset,
				long compressedSize,
				long uncompressedSize,
				int method,
				long crc32) {
			this.name = name;
			this.rawArchiveName = rawArchiveName;
			this.utf8Bytes = utf8Bytes;
			this.localHeaderOffset = localHeaderOffset;
			this.compressedSize = compressedSize;
			this.uncompressedSize = uncompressedSize;
			this.method = method;
			this.crc32 = crc32;
		}

		String name() {
			return name;
		}

		String rawArchiveName() {
			return rawArchiveName;
		}

		byte[] utf8Bytes() {
			return utf8Bytes;
		}

		long compressedSize() {
			return compressedSize;
		}

		long uncompressedSize() {
			return uncompressedSize;
		}

		int method() {
			return method;
		}

		long crc32() {
			return crc32;
		}

		long resolveDataOffset(SharedChannel[] holder, ChannelKey channelKey) throws IOException {
			long existing = cachedDataOffset.get();
			if (existing >= 0) {
				return existing;
			}
			long fileSize = channelKey.stamp().size();
			if (localHeaderOffset < 0 || fileSize < LOCAL_FILE_HEADER_FIXED_BYTES
					|| localHeaderOffset > fileSize - LOCAL_FILE_HEADER_FIXED_BYTES) {
				throw new IOException("Corrupt ZIP local file header offset for " + name + ": " + localHeaderOffset);
			}
			if (compressedSize < 0 || uncompressedSize < 0) {
				throw new IOException("Negative ZIP entry size for " + name);
			}
			ByteBuffer header = ByteBuffer.allocate(LOCAL_FILE_HEADER_FIXED_BYTES).order(ByteOrder.LITTLE_ENDIAN);
			for (int attempt = 0; ; attempt++) {
				header.clear();
				long readPos = localHeaderOffset;
				SharedChannel current = holder[0];
				try {
					while (header.hasRemaining()) {
						int read = current.channel.read(header, readPos);
						if (read < 0) {
							throw new EOFException("Truncated ZIP local file header for " + name);
						}
						readPos += read;
					}
					break;
				} catch (ClosedByInterruptException e) {
					evictIfClosed(current);
					throw e;
				} catch (ClosedChannelException e) {
					evictIfClosed(current);
					if (Thread.currentThread().isInterrupted() || attempt >= MAX_CHANNEL_RECOVERY_RETRIES) {
						throw e;
					}
					SharedChannel replacement = reopenSameGeneration(current, channelKey);
					holder[0] = replacement;
					try {
						releaseChannel(current);
					} catch (IOException ignored) {
					}
				}
			}
			header.flip();
			int signature = header.getInt(0);
			if (signature != LOCAL_FILE_HEADER_SIGNATURE) {
				throw new IOException("Invalid ZIP local file header signature for " + name);
			}
			int nameLen = Short.toUnsignedInt(header.getShort(26));
			int extraLen = Short.toUnsignedInt(header.getShort(28));
			long headerBytes = (long) LOCAL_FILE_HEADER_FIXED_BYTES + nameLen + extraLen;
			if (localHeaderOffset > Long.MAX_VALUE - headerBytes) {
				throw new IOException("Overflowing ZIP local file header size for " + name);
			}
			long dataOffset = localHeaderOffset + headerBytes;
			if (dataOffset < 0 || dataOffset > fileSize || compressedSize > fileSize - dataOffset) {
				throw new IOException("ZIP entry payload exceeds archive bounds for " + name
						+ " (offset=" + dataOffset + ", comp=" + compressedSize + ", fileSize=" + fileSize + ")");
			}
			cachedDataOffset.compareAndSet(-1L, dataOffset);
			return cachedDataOffset.get();
		}
	}

	private static final class SharedChannel {
		final ChannelKey key;
		final FileChannel channel;
		int refCount = 1;

		SharedChannel(ChannelKey key, FileChannel channel) {
			this.key = key;
			this.channel = channel;
		}

		boolean isOpen() {
			return channel.isOpen();
		}
	}

	/**
	 * Thread-safe positional byte-range stream over a shared {@link FileChannel}.
	 * Supports O(1) {@code mark/reset/skip} without buffering, transparent same-generation recovery
	 * for uninterrupted readers if another thread's interrupt closes the shared {@link FileChannel},
	 * and immediate channel release on close.
	 */
	private static final class FileChannelSliceInputStream extends InputStream {
		private final Object streamLock = new Object();
		private final ChannelKey channelKey;
		private final long dataOffset;
		private final long length;
		private SharedChannel shared;
		private boolean closed;
		private long pos;
		private long markPos;

		FileChannelSliceInputStream(SharedChannel shared, ChannelKey channelKey, long dataOffset, long length) {
			this.shared = shared;
			this.channelKey = channelKey;
			this.dataOffset = dataOffset;
			this.length = length;
		}

		@Override
		public int read() throws IOException {
			byte[] single = new byte[1];
			int read = read(single, 0, 1);
			return read < 0 ? -1 : (single[0] & 0xFF);
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			Objects.checkFromIndexSize(off, len, b.length);
			if (len == 0) {
				synchronized (streamLock) {
					if (closed) {
						throw new IOException("Stream closed");
					}
				}
				return 0;
			}
			for (int attempt = 0; ; attempt++) {
				SharedChannel current;
				long readOffset;
				int toRead;
				synchronized (streamLock) {
					if (closed) {
						throw new IOException("Stream closed");
					}
					long remaining = length - pos;
					if (remaining <= 0) {
						return -1;
					}
					toRead = (int) Math.min(len, remaining);
					readOffset = dataOffset + pos;
					current = shared;
				}
				ByteBuffer dst = ByteBuffer.wrap(b, off, toRead);
				try {
					int read = current.channel.read(dst, readOffset);
					if (read < 0) {
						return -1;
					}
					synchronized (streamLock) {
						pos += read;
					}
					return read;
				} catch (ClosedByInterruptException e) {
					evictIfClosed(current);
					throw e;
				} catch (ClosedChannelException e) {
					evictIfClosed(current);
					if (Thread.currentThread().isInterrupted() || attempt >= MAX_CHANNEL_RECOVERY_RETRIES) {
						throw e;
					}
					synchronized (streamLock) {
						if (closed) {
							throw new IOException("Stream closed", e);
						}
					}
					SharedChannel replacement = reopenSameGeneration(current, channelKey);
					SharedChannel toRelease = null;
					boolean releaseReplacement = false;
					synchronized (streamLock) {
						if (closed) {
							releaseReplacement = true;
						} else if (shared == current) {
							toRelease = shared;
							shared = replacement;
						} else {
							releaseReplacement = true;
						}
					}
					if (releaseReplacement) {
						try {
							releaseChannel(replacement);
						} catch (IOException ignored) {
						}
						synchronized (streamLock) {
							if (closed) {
								throw new IOException("Stream closed", e);
							}
						}
					} else if (toRelease != null) {
						try {
							releaseChannel(toRelease);
						} catch (IOException ignored) {
						}
					}
				}
			}
		}

		@Override
		public long skip(long n) throws IOException {
			synchronized (streamLock) {
				if (closed) {
					throw new IOException("Stream closed");
				}
				if (n <= 0) {
					return 0;
				}
				long remaining = length - pos;
				long skipped = Math.min(n, remaining);
				pos += skipped;
				return skipped;
			}
		}

		@Override
		public int available() {
			synchronized (streamLock) {
				if (closed) {
					return 0;
				}
				return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, length - pos));
			}
		}

		@Override
		public boolean markSupported() {
			return true;
		}

		@Override
		public void mark(int readlimit) {
			synchronized (streamLock) {
				markPos = pos;
			}
		}

		@Override
		public void reset() throws IOException {
			synchronized (streamLock) {
				if (closed) {
					throw new IOException("Stream closed");
				}
				pos = markPos;
			}
		}

		@Override
		public void close() throws IOException {
			SharedChannel toRelease = null;
			synchronized (streamLock) {
				if (!closed) {
					closed = true;
					toRelease = shared;
					shared = null;
				}
			}
			if (toRelease != null) {
				releaseChannel(toRelease);
			}
		}
	}

	/**
	 * Raw DEFLATE stream over a {@link FileChannelSliceInputStream}, supplying the extra dummy byte
	 * required by {@code Inflater(true)} and always ending the native {@link Inflater} on close.
	 */
	private static final class DeflatedSliceInputStream extends InflaterInputStream {
		private final AtomicBoolean closed = new AtomicBoolean();
		private boolean dummySent;

		DeflatedSliceInputStream(FileChannelSliceInputStream raw) {
			super(raw, new Inflater(true), 8192);
		}

		@Override
		protected void fill() throws IOException {
			if (dummySent) {
				throw new EOFException("Unexpected end of ZLIB input stream");
			}
			len = in.read(buf, 0, buf.length);
			if (len == -1) {
				buf[0] = 0;
				len = 1;
				dummySent = true;
			}
			inf.setInput(buf, 0, len);
		}

		@Override
		public void close() throws IOException {
			if (closed.compareAndSet(false, true)) {
				try {
					super.close();
				} finally {
					inf.end();
				}
			}
		}
	}

	private static final class CloseArchiveInputStream extends java.io.FilterInputStream {
		private final AutoCloseable archive;
		private final AtomicBoolean closed = new AtomicBoolean();

		CloseArchiveInputStream(InputStream in, AutoCloseable archive) {
			super(in);
			this.archive = archive;
		}

		@Override
		public void close() throws IOException {
			if (closed.compareAndSet(false, true)) {
				try {
					super.close();
				} finally {
					try {
						archive.close();
					} catch (IOException e) {
						throw e;
					} catch (Exception e) {
						throw new IOException(e);
					}
				}
			}
		}
	}
}
