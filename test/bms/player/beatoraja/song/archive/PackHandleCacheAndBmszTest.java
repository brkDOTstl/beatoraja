package bms.player.beatoraja.song.archive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.utils.GdxNativesLoader;

import bms.player.beatoraja.PixmapResourcePool;
import bms.player.beatoraja.song.SQLiteSongDatabaseAccessor;
import bms.player.beatoraja.song.SeekableSongResource;
import bms.player.beatoraja.song.SongData;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * Comprehensive headless regression suite for Milestone 2A-1:
 * PackHandleCache single-parse caching, concurrent positional FileChannel reads,
 * Tier-1 LRU eviction safety, exact-first & case-folded ambiguity handling,
 * deep .bmsz round-trip & DB isolation, real sparse ZIP64 >4 GiB direct-read,
 * and zero-temp-file .cim/.tga decoding.
 */
public final class PackHandleCacheAndBmszTest {
    private static final long ZIP64_OFFSET = 4_300_000_000L;

    private PackHandleCacheAndBmszTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("beatoraja-pack-cache-test-").toAbsolutePath().normalize();
        try {
            verifySingleParseAndInvalidation(Files.createDirectory(root.resolve("single-parse")));
            verifyInterleavedAndConcurrentReads(Files.createDirectory(root.resolve("concurrent")));
            verifyLruEvictionSafety(Files.createDirectory(root.resolve("lru-eviction")));
            verifyCaseResolutionAndAmbiguity(Files.createDirectory(root.resolve("case-ambiguity")));
            verifyDeepBmszRoundTripAndDbIsolation(Files.createDirectory(root.resolve("deep-bmsz")));
            verifyZip64Over4GiBDirectRead(Files.createDirectory(root.resolve("zip64-4gib")));
            verifyZeroTempCimAndTgaDecode(Files.createDirectory(root.resolve("cim-tga")));
            verifyInterruptRecoveryWithLeaseAndIndependentStreams(Files.createDirectory(root.resolve("interrupt-recovery")));
            verifyCrossGenerationLeaseIsolationAndRejectedRecovery(Files.createDirectory(root.resolve("cross-gen")));
        } finally {
            SongArchives.shutdownPackCache();
            deleteTree(root);
        }
        System.out.println("PackHandleCacheAndBmszTest passed (single-parse, 16-thread/interleaved reads, LRU eviction, "
                + "case-ambiguity UTF-8 tie-break, deep .bmsz round-trip/DB isolation, sparse ZIP64 >4GiB, zero-temp .cim/.tga, "
                + "interrupt recovery with lease, cross-generation isolation)");
    }

    private static void verifySingleParseAndInvalidation(Path dir) throws Exception {
        // 1) STORE .bmsz
        verifySingleParseForFlavor(dir.resolve("store.bmsz"), ZipEntry.STORED, StandardCharsets.UTF_8,
                "song/chart.bms", "song/hit.wav");
        // 2) DEFLATED .zip
        verifySingleParseForFlavor(dir.resolve("deflated.zip"), ZipEntry.DEFLATED, StandardCharsets.UTF_8,
                "song/chart.bms", "song/hit.wav");
        // 3) CP932 (MS932) Japanese .zip
        verifySingleParseForFlavor(dir.resolve("cp932.zip"), ZipEntry.DEFLATED, Charset.forName("MS932"),
                "\u697d\u66f2/\u8b5c\u9762.bms", "\u697d\u66f2/\u97f3\u6e90.wav");
    }

    private static void verifySingleParseForFlavor(
            Path archive, int method, Charset charset, String chartEntry, String wavEntry) throws Exception {
        PackHandleCache.clearCacheForTest();
        byte[] chartBytes = "#TITLE Single Parse\n#BPM 120\n".getBytes(StandardCharsets.UTF_8);
        byte[] wavV1 = patternBytes(4096, 101);
        Map<String, byte[]> v1 = new LinkedHashMap<>();
        v1.put(chartEntry, chartBytes);
        v1.put(wavEntry, wavV1);
        writeZip(archive, v1, method, charset);

        SongResource rootRes = SongResources.fromPath(SongArchives.virtualRoot(archive));
        SongResource chartRes = SongResources.fromPath(SongArchives.virtualPath(archive, chartEntry));
        SongResource wavRes = SongResources.fromPath(SongArchives.virtualPath(archive, wavEntry));

        check(PackHandleCache.getParseCountForTest() == 0, "Initial parse count must be 0");
        check(chartRes.exists() && !chartRes.isDirectory(), "Chart exists");
        check(chartRes.parent().exists() && chartRes.parent().isDirectory(), "Parent dir exists");
        check(!rootRes.list().isEmpty(), "Root list non-empty");
        check(chartRes.parent().list().size() == 2, "Song dir has 2 children");
        check(wavRes.size() == wavV1.length, "Entry size matches");
        try (InputStream in = wavRes.openStream()) {
            check(Arrays.equals(in.readAllBytes(), wavV1), "First stream read matches");
        }
        try (InputStream in = chartRes.openStream()) {
            check(Arrays.equals(in.readAllBytes(), chartBytes), "Second stream read matches");
        }
        if (method == ZipEntry.STORED) {
            Optional<SeekableSongResource.StoredSlice> slice = ((SeekableSongResource) wavRes).storedSlice();
            check(slice.isPresent() && slice.get().size() == wavV1.length, "STORE entry exposes StoredSlice");
        } else {
            Optional<SeekableSongResource.StoredSlice> slice = ((SeekableSongResource) wavRes).storedSlice();
            check(slice.isEmpty(), "DEFLATED entry does not expose StoredSlice");
        }
        check(PackHandleCache.getParseCountForTest() == 1,
                "Expected exactly 1 CD parse for " + archive.getFileName() + ", got " + PackHandleCache.getParseCountForTest());
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "Zero open channels expected after closing streams for " + archive.getFileName());

        // Modify archive (size + mtime) -> must invalidate and re-parse cleanly
        byte[] wavV2 = patternBytes(6144, 202);
        Map<String, byte[]> v2 = new LinkedHashMap<>();
        v2.put(chartEntry, chartBytes);
        v2.put(wavEntry, wavV2);
        writeZip(archive, v2, method, charset);
        Files.setLastModifiedTime(archive, FileTime.from(Instant.now().plusSeconds(10)));

        check(wavRes.size() == wavV2.length, "Updated size detected after archive change");
        try (InputStream in = wavRes.openStream()) {
            check(Arrays.equals(in.readAllBytes(), wavV2), "Updated payload read after archive change");
        }
        check(PackHandleCache.getParseCountForTest() == 2,
                "Expected re-parse after mtime/size change, got " + PackHandleCache.getParseCountForTest());

        // Explicit invalidate -> forces re-parse
        PackHandleCache.invalidate(archive);
        check(wavRes.exists(), "Exists after explicit invalidate");
        check(PackHandleCache.getParseCountForTest() == 3,
                "Expected re-parse after invalidate(), got " + PackHandleCache.getParseCountForTest());
        check(PackHandleCache.getOpenChannelCountForTest() == 0, "Zero open channels after flavor check");
    }

    private static void verifyInterleavedAndConcurrentReads(Path dir) throws Exception {
        PackHandleCache.clearCacheForTest();
        Path pack = dir.resolve("concurrent.bmsz");
        byte[] dataA = patternBytes(128 * 1024, 1);
        byte[] dataB = patternBytes(128 * 1024, 2);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack/entryA.bin", dataA);
        entries.put("pack/entryB.bin", dataB);
        byte[][] threadPayloads = new byte[16][];
        for (int i = 0; i < 16; i++) {
            threadPayloads[i] = patternBytes(32 * 1024 + i * 257, 100 + i);
            entries.put("pack/t" + i + ".bin", threadPayloads[i]);
        }
        writeZip(pack, entries, ZipEntry.STORED, StandardCharsets.UTF_8);

        SongResource resA = SongResources.fromPath(SongArchives.virtualPath(pack, "pack/entryA.bin"));
        SongResource resB = SongResources.fromPath(SongArchives.virtualPath(pack, "pack/entryB.bin"));

        // Interleaved dual-stream positional read with skip/mark/reset + independent close
        InputStream streamA = resA.openStream();
        InputStream streamB = resB.openStream();
        try {
            check(PackHandleCache.getOpenChannelCountForTest() == 1,
                    "Two streams on same archive must share 1 FileChannel");
            check(streamA.markSupported() && streamB.markSupported(), "STORE slice stream must support mark/reset");

            byte[] aHead = readExact(streamA, 1000);
            check(Arrays.equals(aHead, Arrays.copyOfRange(dataA, 0, 1000)), "A head 1000B mismatch");

            byte[] bHead = readExact(streamB, 1500);
            check(Arrays.equals(bHead, Arrays.copyOfRange(dataB, 0, 1500)), "B head 1500B mismatch");

            streamA.mark(8192);
            byte[] aMark1 = readExact(streamA, 2000);
            check(Arrays.equals(aMark1, Arrays.copyOfRange(dataA, 1000, 3000)), "A mark read 1 mismatch");

            byte[] bMid = readExact(streamB, 3000);
            check(Arrays.equals(bMid, Arrays.copyOfRange(dataB, 1500, 4500)), "B mid 3000B mismatch");

            streamA.reset();
            byte[] aMark2 = readExact(streamA, 2000);
            check(Arrays.equals(aMark2, aMark1), "A reset re-read mismatch");

            long skipped = streamA.skip(4096);
            check(skipped == 4096L, "A skip returned " + skipped);
            byte[] aRest = streamA.readAllBytes();
            check(Arrays.equals(aRest, Arrays.copyOfRange(dataA, 3000 + 4096, dataA.length)), "A tail after skip mismatch");

            // Close A first; B must stay alive and keep the shared FileChannel open
            streamA.close();
            streamA = null;
            check(PackHandleCache.getOpenChannelCountForTest() == 1,
                    "Channel must stay open while stream B is still active");

            byte[] bRest = streamB.readAllBytes();
            check(Arrays.equals(bRest, Arrays.copyOfRange(dataB, 4500, dataB.length)), "B tail after A close mismatch");
        } finally {
            if (streamA != null) streamA.close();
            if (streamB != null) streamB.close();
        }
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "Channel must close immediately after both streams close");

        // 16-thread concurrent positional reads under a shared SongArchives.openLease(...)
        long parsesBeforeThreads = PackHandleCache.getParseCountForTest();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try (SongArchives.Lease lease = SongArchives.openLease(SongResources.fromPath(SongArchives.virtualRoot(pack)))) {
            check(PackHandleCache.getOpenChannelCountForTest() == 1, "Lease pins 1 shared FileChannel open");
            CyclicBarrier barrier = new CyclicBarrier(16);
            List<Future<?>> futures = new ArrayList<>(16);
            for (int t = 0; t < 16; t++) {
                final int threadId = t;
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int pass = 0; pass < 4; pass++) {
                        int idx = (threadId + pass * 3) & 15;
                        SongResource res = SongResources.fromPath(SongArchives.virtualPath(pack, "pack/t" + idx + ".bin"));
                        byte[] expected = threadPayloads[idx];
                        try (InputStream in = res.openStream()) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream(expected.length);
                            byte[] buf = new byte[512 + ((threadId + pass) % 7) * 193];
                            int n;
                            while ((n = in.read(buf)) >= 0) {
                                out.write(buf, 0, n);
                            }
                            if (!Arrays.equals(out.toByteArray(), expected)) {
                                throw new AssertionError("Concurrent read mismatch on thread " + threadId + " entry t" + idx);
                            }
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
            check(PackHandleCache.getOpenChannelCountForTest() == 1, "Lease still holds 1 channel before closing");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(PackHandleCache.getParseCountForTest() == parsesBeforeThreads,
                "Zero extra CD parses during 16-thread leased reads");
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "Open channels must drop to 0 immediately after closing streams + lease");

        // Immediate Windows move + delete must succeed without file lock
        Path moved = Files.move(pack, dir.resolve("concurrent-moved.bmsz"));
        Files.delete(moved);
        check(!Files.exists(moved), "Moved archive deleted cleanly on Windows");
    }

    private static void verifyLruEvictionSafety(Path dir) throws Exception {
        PackHandleCache.clearCacheForTest();
        Path pack0 = dir.resolve("lru-0.bmsz");
        byte[] payload0 = patternBytes(64 * 1024, 777);
        writeZip(pack0, Map.of("song/payload.bin", payload0), ZipEntry.STORED, StandardCharsets.UTF_8);

        SongResource res0 = SongResources.fromPath(SongArchives.virtualPath(pack0, "song/payload.bin"));
        try (InputStream activeStream = res0.openStream()) {
            byte[] prefix = readExact(activeStream, 4096);
            check(Arrays.equals(prefix, Arrays.copyOfRange(payload0, 0, 4096)), "LRU pack0 prefix mismatch");
            check(PackHandleCache.getOpenChannelCountForTest() == 1, "Active stream pins pack0 channel");

            // Touch 70 other archives (> 64 Tier-1 LRU capacity) to evict pack0 from INDEX_CACHE
            for (int i = 1; i <= 70; i++) {
                Path other = dir.resolve("lru-" + i + ".bmsz");
                writeZip(other, Map.of("x.txt", ("archive-" + i).getBytes(StandardCharsets.UTF_8)),
                        ZipEntry.STORED, StandardCharsets.UTF_8);
                check(SongArchives.hasEntry(other, "x.txt"), "Other archive " + i + " indexed");
            }
            check(PackHandleCache.getOpenChannelCountForTest() == 1,
                    "LRU eviction must not close pack0's active channel (or leak other channels)");

            // Active stream on evicted pack0 MUST finish reading cleanly without ClosedChannelException
            byte[] remainder = activeStream.readAllBytes();
            check(Arrays.equals(remainder, Arrays.copyOfRange(payload0, 4096, payload0.length)),
                    "Evicted pack0 active stream tail mismatch");
        }
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "Closing evicted pack0 stream releases its channel immediately");

        Path moved0 = Files.move(pack0, dir.resolve("lru-0-moved.bmsz"));
        Files.delete(moved0);
        check(!Files.exists(moved0), "Evicted pack0 moved & deleted cleanly on Windows");
    }

    private static void verifyCaseResolutionAndAmbiguity(Path dir) throws Exception {
        PackHandleCache.clearCacheForTest();

        // 1) Exact match wins with 0 ambiguity warnings even when another case-variant exists,
        //    and unique case-folded match succeeds with 0 warnings.
        Path exactPack = dir.resolve("exact-and-unique.bmsz");
        Map<String, byte[]> exactEntries = new LinkedHashMap<>();
        exactEntries.put("Audio.WAV", "EXACT_MIXED".getBytes(StandardCharsets.UTF_8));
        exactEntries.put("audio.wav", "EXACT_LOWER".getBytes(StandardCharsets.UTF_8));
        exactEntries.put("unique_Lower.wav", "UNIQUE_MATCH".getBytes(StandardCharsets.UTF_8));
        writeZip(exactPack, exactEntries, ZipEntry.STORED, StandardCharsets.UTF_8);

        check(Arrays.equals(readResource(exactPack, "Audio.WAV"), "EXACT_MIXED".getBytes(StandardCharsets.UTF_8)),
                "Exact match Audio.WAV");
        check(Arrays.equals(readResource(exactPack, "audio.wav"), "EXACT_LOWER".getBytes(StandardCharsets.UTF_8)),
                "Exact match audio.wav");
        check(Arrays.equals(readResource(exactPack, "UNIQUE_LOWER.WAV"), "UNIQUE_MATCH".getBytes(StandardCharsets.UTF_8)),
                "Unique case-folded match");
        check(PackHandleCache.getAmbiguityWarningCountForTest() == 0,
                "Exact and unique case-folded lookups must emit 0 ambiguity warnings");

        // 2) Ambiguous case-folded match: Audio.wav + AUDIO.WAV present (insertion order Audio.wav first),
        //    query audio.wav -> increments ambiguity counter AND returns deterministic unsigned UTF-8 tie-break AUDIO.WAV
        Path ambPack = dir.resolve("ambiguous.bmsz");
        Map<String, byte[]> ambEntries = new LinkedHashMap<>();
        ambEntries.put("Audio.wav", "MIXED_CASE".getBytes(StandardCharsets.UTF_8));
        ambEntries.put("AUDIO.WAV", "UPPER_CASE".getBytes(StandardCharsets.UTF_8));
        writeZip(ambPack, ambEntries, ZipEntry.STORED, StandardCharsets.UTF_8);

        long warnBefore = PackHandleCache.getAmbiguityWarningCountForTest();
        byte[] resolved = readResource(ambPack, "audio.wav");
        check(Arrays.equals(resolved, "UPPER_CASE".getBytes(StandardCharsets.UTF_8)),
                "Ambiguous case-folded lookup must select deterministic UTF-8 tie-break AUDIO.WAV");
        check(PackHandleCache.getAmbiguityWarningCountForTest() == warnBefore + 1,
                "Ambiguous case-folded lookup must increment ambiguity warning count");
    }

    private static void verifyDeepBmszRoundTripAndDbIsolation(Path dir) throws Exception {
        PackHandleCache.clearCacheForTest();
        Path songs = Files.createDirectory(dir.resolve("songs"));
        Path pack = songs.resolve("multi_pack.bmsz");

        check(!SongArchives.isChartEntry("pack/songA/chartA.bms"),
                "Legacy 1-arg isChartEntry must still reject depth 2");
        check(SongArchives.isChartEntry("pack/songA/chartA.bms", true),
                "Multi-song isChartEntry(entry, true) must accept depth 2");

        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack/songA/chartA.bms",
                ("#PLAYER 1\n#TITLE Song A\n#ARTIST Artist A\n#BPM 140\n#PLAYLEVEL 7\n#TOTAL 200\n"
                        + "#WAV01 hit.wav\n#00111:01\n").getBytes(StandardCharsets.UTF_8));
        entries.put("pack/songA/hit.wav", "AAA".getBytes(StandardCharsets.UTF_8));
        entries.put("pack/songA/preview_a.ogg", "PREVIEW_A".getBytes(StandardCharsets.UTF_8));
        entries.put("pack/songB/chartB.bms",
                ("#PLAYER 1\n#TITLE Song B\n#ARTIST Artist B\n#BPM 180\n#PLAYLEVEL 11\n#TOTAL 300\n"
                        + "#WAV01 hit.wav\n#00111:01\n").getBytes(StandardCharsets.UTF_8));
        entries.put("pack/songB/hit.wav", "BBB".getBytes(StandardCharsets.UTF_8));
        entries.put("pack/songB/preview_b.ogg", "PREVIEW_B".getBytes(StandardCharsets.UTF_8));
        writeZip(pack, entries, ZipEntry.STORED, StandardCharsets.UTF_8);

        // Scan into temporary songdata.db
        Path dbFile = dir.resolve("songdata.db");
        String[] roots = {songs.toString()};
        SongData songA;
        SongData songB;
        try (var db = new SQLiteSongDatabaseAccessor(dbFile.toString(), roots, null,
                SQLiteSongDatabaseAccessor.SongUpdaterType.BATCHED, true)) {
            db.updateSongDatas(null, roots, true, null);
            SongData[] foundA = db.getSongDatas("title", "Song A");
            SongData[] foundB = db.getSongDatas("title", "Song B");
            check(foundA.length == 1, "Expected 1 row for Song A, got " + foundA.length);
            check(foundB.length == 1, "Expected 1 row for Song B, got " + foundB.length);
            songA = foundA[0];
            songB = foundB[0];
        }

        // Distinct folder CRC32 buckets and isolated previewpath
        check(songA.getFolder() != null && !songA.getFolder().isEmpty(), "Song A folder CRC32 present");
        check(songB.getFolder() != null && !songB.getFolder().isEmpty(), "Song B folder CRC32 present");
        check(!songA.getFolder().equals(songB.getFolder()),
                "songA and songB inside .bmsz must have distinct folder CRC32s: " + songA.getFolder());
        check("preview_a.ogg".equals(songA.getPreview()), "Song A preview isolated: " + songA.getPreview());
        check("preview_b.ogg".equals(songB.getPreview()), "Song B preview isolated: " + songB.getPreview());

        // Deep .bmsz displayPath -> SongResources.fromPath -> parent -> resolve("hit.wav") round-trip
        SongResource resA = SongResources.fromPath(Path.of(songA.getPath()));
        SongResource resB = SongResources.fromPath(Path.of(songB.getPath()));
        SongResource roundTripA = SongResources.fromPath(Path.of(resA.displayPath()));
        SongResource roundTripB = SongResources.fromPath(Path.of(resB.displayPath()));

        byte[] hitA;
        try (InputStream in = roundTripA.parent().resolve("hit.wav").openStream()) {
            hitA = in.readAllBytes();
        }
        byte[] hitB;
        try (InputStream in = roundTripB.parent().resolve("hit.wav").openStream()) {
            hitB = in.readAllBytes();
        }
        check(Arrays.equals(hitA, "AAA".getBytes(StandardCharsets.UTF_8)), "Song A hit.wav isolated payload");
        check(Arrays.equals(hitB, "BBB".getBytes(StandardCharsets.UTF_8)), "Song B hit.wav isolated payload");

        Set<String> childrenA = roundTripA.parent().list().stream().map(SongResource::name).collect(Collectors.toSet());
        Set<String> childrenB = roundTripB.parent().list().stream().map(SongResource::name).collect(Collectors.toSet());
        check(childrenA.equals(Set.of("chartA.bms", "hit.wav", "preview_a.ogg")), "Song A parent().list() isolated: " + childrenA);
        check(childrenB.equals(Set.of("chartB.bms", "hit.wav", "preview_b.ogg")), "Song B parent().list() isolated: " + childrenB);

        // SongArchives.expandToSongDirectory MUST refuse to unpack .bmsz and leave it untouched
        try {
            SongArchives.expandToSongDirectory(pack);
            throw new AssertionError("expandToSongDirectory must refuse .bmsz packs");
        } catch (IOException expected) {
            check(expected.getMessage() != null && expected.getMessage().contains(".bmsz"),
                    "Expected .bmsz rejection message, got: " + expected.getMessage());
        }
        check(Files.exists(pack) && !Files.exists(songs.resolve(".beatoraja-archives")),
                "Refused .bmsz pack must remain untouched");
    }

    private static void verifyZip64Over4GiBDirectRead(Path dir) throws Exception {
        PackHandleCache.clearCacheForTest();
        Path zip64Pack = dir.resolve("sparse-over-4gib.bmsz");
        String entryName = "zip64/deep64.bin";
        byte[] payload = patternBytes(8192, 6464);

        long expectedDataOffset = writeSparseZip64StorePack(zip64Pack, ZIP64_OFFSET, entryName, payload);
        check(Files.size(zip64Pack) > ZIP64_OFFSET, "Sparse ZIP64 logical file size must exceed 4 GiB");
        check(expectedDataOffset > 0xFFFFFFFFL && expectedDataOffset > ZIP64_OFFSET,
                "Expected dataOffset must exceed 32-bit unsigned max");

        SongResource res = SongResources.fromPath(SongArchives.virtualPath(zip64Pack, entryName));
        check(res.exists() && !res.isDirectory(), "ZIP64 >4GiB entry exists");
        check(res.size() == payload.length, "ZIP64 >4GiB entry size matches");

        Optional<SeekableSongResource.StoredSlice> sliceOpt = ((SeekableSongResource) res).storedSlice();
        check(sliceOpt.isPresent(), "ZIP64 >4GiB STORE entry must return StoredSlice");
        SeekableSongResource.StoredSlice slice = sliceOpt.get();
        check(slice.dataOffset() == expectedDataOffset,
                "ZIP64 dataOffset mismatch: got=" + slice.dataOffset() + " expected=" + expectedDataOffset);
        check(slice.dataOffset() > 0xFFFFFFFFL && slice.dataOffset() > ZIP64_OFFSET,
                "StoredSlice dataOffset must preserve full 64-bit offset > 4 GiB");
        check(slice.size() == payload.length, "StoredSlice size mismatch");

        byte[] actual;
        try (InputStream in = res.openStream()) {
            actual = in.readAllBytes();
        }
        check(Arrays.equals(actual, payload), "ZIP64 >4GiB direct-read bytes mismatch");
        check(PackHandleCache.getOpenChannelCountForTest() == 0, "ZIP64 channel released after read");
        Files.delete(zip64Pack);
    }

    /**
     * Writes a spec-compliant ZIP64 STORE archive into a sparse NTFS file with the local file header
     * placed at {@code lfhOffset} (&gt; 4 GiB) while allocating only a tiny physical footprint (&lt; 1 MiB).
     */
    private static long writeSparseZip64StorePack(Path target, long lfhOffset, String entryName, byte[] payload)
            throws IOException {
        byte[] nameBytes = entryName.getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        crc.update(payload);
        int crc32 = (int) crc.getValue();
        int payloadLen = payload.length;

        // 1) Local File Header (30 + nameBytes.length)
        ByteBuffer lfh = ByteBuffer.allocate(30 + nameBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        lfh.putInt(0x04034b50);            // signature
        lfh.putShort((short) 45);          // version needed (4.5 for ZIP64)
        lfh.putShort((short) 0x0800);      // UTF-8 filename flag
        lfh.putShort((short) 0);           // method = STORED
        lfh.putShort((short) 0);           // mod time
        lfh.putShort((short) 0);           // mod date
        lfh.putInt(crc32);
        lfh.putInt(payloadLen);            // compressed size
        lfh.putInt(payloadLen);            // uncompressed size
        lfh.putShort((short) nameBytes.length);
        lfh.putShort((short) 0);           // extra len
        lfh.put(nameBytes);
        lfh.flip();

        long dataOffset = lfhOffset + lfh.remaining();
        long cdOffset = dataOffset + payloadLen;

        // 2) Central Directory File Header (46 + nameBytes.length + 12-byte ZIP64 extra for relative offset)
        ByteBuffer cd = ByteBuffer.allocate(46 + nameBytes.length + 12).order(ByteOrder.LITTLE_ENDIAN);
        cd.putInt(0x02014b50);             // signature
        cd.putShort((short) 45);           // version made by
        cd.putShort((short) 45);           // version needed
        cd.putShort((short) 0x0800);       // UTF-8 flag
        cd.putShort((short) 0);            // method = STORED
        cd.putShort((short) 0);            // mod time
        cd.putShort((short) 0);            // mod date
        cd.putInt(crc32);
        cd.putInt(payloadLen);
        cd.putInt(payloadLen);
        cd.putShort((short) nameBytes.length);
        cd.putShort((short) 12);           // ZIP64 extra field length
        cd.putShort((short) 0);            // comment len
        cd.putShort((short) 0);            // disk number start
        cd.putShort((short) 0);            // internal attrs
        cd.putInt(0);                      // external attrs
        cd.putInt(0xFFFFFFFF);             // sentinel: real 64-bit local header offset is in ZIP64 extra
        cd.put(nameBytes);
        cd.putShort((short) 0x0001);       // ZIP64 Extended Information Extra Field tag
        cd.putShort((short) 8);            // data size = 8 bytes (relative header offset only)
        cd.putLong(lfhOffset);             // 64-bit local header offset
        cd.flip();
        int cdSize = cd.remaining();

        long zip64EocdOffset = cdOffset + cdSize;

        // 3) ZIP64 End of Central Directory Record (56 bytes)
        ByteBuffer zip64Eocd = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
        zip64Eocd.putInt(0x06064b50);      // signature
        zip64Eocd.putLong(44L);            // size of remaining record
        zip64Eocd.putShort((short) 45);    // version made by
        zip64Eocd.putShort((short) 45);    // version needed
        zip64Eocd.putInt(0);               // disk number
        zip64Eocd.putInt(0);               // disk with CD start
        zip64Eocd.putLong(1L);             // entries on this disk
        zip64Eocd.putLong(1L);             // total entries
        zip64Eocd.putLong(cdSize);         // size of CD
        zip64Eocd.putLong(cdOffset);       // 64-bit offset of CD
        zip64Eocd.flip();

        // 4) ZIP64 End of Central Directory Locator (20 bytes)
        ByteBuffer zip64Locator = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        zip64Locator.putInt(0x07064b50);   // signature
        zip64Locator.putInt(0);            // disk with ZIP64 EOCD
        zip64Locator.putLong(zip64EocdOffset);
        zip64Locator.putInt(1);            // total disks
        zip64Locator.flip();

        // 5) Standard EOCD (22 bytes, CD offset set to 0xFFFFFFFF sentinel)
        ByteBuffer eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
        eocd.putInt(0x06054b50);           // signature
        eocd.putShort((short) 0);          // disk number
        eocd.putShort((short) 0);          // disk with CD start
        eocd.putShort((short) 1);          // entries on disk
        eocd.putShort((short) 1);          // total entries
        eocd.putInt(cdSize);               // CD size
        eocd.putInt(0xFFFFFFFF);           // sentinel -> triggers ZIP64 locator
        eocd.putShort((short) 0);          // comment len
        eocd.flip();

        try (FileChannel ch = FileChannel.open(target,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
            ch.position(lfhOffset);
            writeFully(ch, lfh);
            writeFully(ch, ByteBuffer.wrap(payload));
            writeFully(ch, cd);
            writeFully(ch, zip64Eocd);
            writeFully(ch, zip64Locator);
            writeFully(ch, eocd);
        }
        return dataOffset;
    }

    private static void verifyZeroTempCimAndTgaDecode(Path dir) throws Exception {
        GdxNativesLoader.load();

        int w = 19;
        int h = 13;
        Pixmap expectedCim = new Pixmap(w, h, Pixmap.Format.RGBA8888);
        expectedCim.setBlending(Pixmap.Blending.None);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (x * 13 + y * 5) & 0xFF;
                int g = (y * 19 + 40) & 0xFF;
                int b = ((x ^ y) * 17) & 0xFF;
                int a = (x == 0 && y == 0) ? 0x00 : ((x + y) % 3 == 0 ? 0x80 : 0xFF);
                expectedCim.drawPixel(x, y, (r << 24) | (g << 16) | (b << 8) | a);
            }
        }
        byte[] cimBytes;
        Path tempCim = dir.resolve("expected.cim");
        try {
            PixmapIO.writeCIM(new FileHandle(tempCim.toFile()), expectedCim);
            cimBytes = Files.readAllBytes(tempCim);
        } finally {
            Files.deleteIfExists(tempCim);
        }

        byte[] tga32Bytes = buildUncompressedTga(w, h, true);
        byte[] tga24Bytes = buildUncompressedTga(w, h, false);
        Pixmap expectedTga32 = new Pixmap(tga32Bytes, 0, tga32Bytes.length);
        Pixmap expectedTga24 = new Pixmap(tga24Bytes, 0, tga24Bytes.length);

        Path pack = dir.resolve("images.bmsz");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("img/test.cim", cimBytes);
        entries.put("img/test32.tga", tga32Bytes);
        entries.put("img/test24.tga", tga24Bytes);
        writeZip(pack, entries, ZipEntry.STORED, StandardCharsets.UTF_8);

        long materializedBefore = SongResources.getMaterializedStatistics().fileCount();
        PixmapResourcePool.PixmapResource actualCim = null;
        PixmapResourcePool.PixmapResource actualTga32 = null;
        PixmapResourcePool.PixmapResource actualTga24 = null;
        try {
            actualCim = PixmapResourcePool.loadPictureResource(
                    SongResources.fromPath(SongArchives.virtualPath(pack, "img/test.cim")));
            actualTga32 = PixmapResourcePool.loadPictureResource(
                    SongResources.fromPath(SongArchives.virtualPath(pack, "img/test32.tga")));
            actualTga24 = PixmapResourcePool.loadPictureResource(
                    SongResources.fromPath(SongArchives.virtualPath(pack, "img/test24.tga")));

            check(actualCim != null, "Archived .cim must decode");
            check(actualTga32 != null, "Archived 32-bit .tga must decode");
            check(actualTga24 != null, "Archived 24-bit .tga must decode");

            assertPixmapRgbaParity(".cim", expectedCim, actualCim.getPixmap());
            assertPixmapRgbaParity("32-bit .tga", expectedTga32, actualTga32.getPixmap());
            assertPixmapRgbaParity("24-bit .tga", expectedTga24, actualTga24.getPixmap());

            long materializedAfter = SongResources.getMaterializedStatistics().fileCount();
            check(materializedAfter == materializedBefore,
                    "Zero temp-file materializations expected for .cim/.tga, delta=" + (materializedAfter - materializedBefore));
        } finally {
            expectedCim.dispose();
            expectedTga32.dispose();
            expectedTga24.dispose();
            if (actualCim != null) actualCim.dispose();
            if (actualTga32 != null) actualTga32.dispose();
            if (actualTga24 != null) actualTga24.dispose();
        }
    }

    private static byte[] buildUncompressedTga(int width, int height, boolean withAlpha) {
        int bpp = withAlpha ? 32 : 24;
        int bytesPerPixel = bpp / 8;
        ByteBuffer buf = ByteBuffer.allocate(18 + width * height * bytesPerPixel).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 0);                         // ID length
        buf.put((byte) 0);                         // color map type
        buf.put((byte) 2);                         // uncompressed true-color
        buf.put(new byte[5]);                      // color map spec
        buf.putShort((short) 0);                   // x origin
        buf.putShort((short) 0);                   // y origin
        buf.putShort((short) width);
        buf.putShort((short) height);
        buf.put((byte) bpp);
        buf.put((byte) (withAlpha ? 0x28 : 0x20)); // top-left origin + alpha bits
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                byte r = (byte) ((x * 11 + y * 3) & 0xFF);
                byte g = (byte) ((x * 5 + y * 17) & 0xFF);
                byte b = (byte) ((255 - x * 7) & 0xFF);
                buf.put(b).put(g).put(r);
                if (withAlpha) {
                    byte a = (byte) ((x == 0 && y == 0) ? 0x00 : ((x + y) % 2 == 0 ? 0xFF : 0x7F));
                    buf.put(a);
                }
            }
        }
        return buf.array();
    }

    private static void assertPixmapRgbaParity(String label, Pixmap expected, Pixmap actual) {
        check(expected.getWidth() == actual.getWidth() && expected.getHeight() == actual.getHeight(),
                label + " dimensions mismatch");
        for (int y = 0; y < expected.getHeight(); y++) {
            for (int x = 0; x < expected.getWidth(); x++) {
                int ep = expected.getPixel(x, y);
                int ap = actual.getPixel(x, y);
                check(ep == ap, String.format("%s pixel mismatch at (%d,%d): expected=0x%08x actual=0x%08x",
                        label, x, y, ep, ap));
            }
        }
    }

    private static byte[] readResource(Path archive, String entryName) throws IOException {
        try (InputStream in = SongResources.fromPath(SongArchives.virtualPath(archive, entryName)).openStream()) {
            return in.readAllBytes();
        }
    }

    private static void writeZip(Path archive, Map<String, byte[]> entries, int method, Charset charset) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive), charset)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                byte[] data = e.getValue();
                ze.setMethod(method);
                if (method == ZipEntry.STORED) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    ze.setSize(data.length);
                    ze.setCompressedSize(data.length);
                    ze.setCrc(crc.getValue());
                }
                zos.putNextEntry(ze);
                zos.write(data);
                zos.closeEntry();
            }
        }
    }

    private static void writeFully(FileChannel ch, ByteBuffer src) throws IOException {
        while (src.hasRemaining()) {
            ch.write(src);
        }
    }

    private static byte[] readExact(InputStream in, int count) throws IOException {
        byte[] buf = new byte[count];
        int off = 0;
        while (off < count) {
            int n = in.read(buf, off, count - off);
            if (n < 0) throw new IOException("Unexpected EOF at " + off + "/" + count);
            off += n;
        }
        return buf;
    }

    private static byte[] patternBytes(int length, long seed) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static void verifyInterruptRecoveryWithLeaseAndIndependentStreams(Path dir) throws Exception {
        verifyInterruptRecoveryFlavor(dir.resolve("interrupt-store.bmsz"), ZipEntry.STORED);
        verifyInterruptRecoveryFlavor(dir.resolve("interrupt-deflated.zip"), ZipEntry.DEFLATED);
    }

    private static void verifyInterruptRecoveryFlavor(Path archive, int method) throws Exception {
        PackHandleCache.clearCacheForTest();
        byte[] payloadA = patternBytes(64 * 1024, 3001 + method);
        byte[] payloadB = patternBytes(64 * 1024, 4001 + method);
        byte[] payloadC = patternBytes(32 * 1024, 5001 + method);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("song/a.bin", payloadA);
        entries.put("song/b.bin", payloadB);
        entries.put("song/c.bin", payloadC);
        writeZip(archive, entries, method, StandardCharsets.UTF_8);

        SongResource rootRes = SongResources.fromPath(SongArchives.virtualRoot(archive));
        SongResource resA = SongResources.fromPath(SongArchives.virtualPath(archive, "song/a.bin"));
        SongResource resB = SongResources.fromPath(SongArchives.virtualPath(archive, "song/b.bin"));
        SongResource resC = SongResources.fromPath(SongArchives.virtualPath(archive, "song/c.bin"));

        try (SongArchives.Lease lease = SongArchives.openLease(rootRes);
                InputStream streamA = resA.openStream();
                InputStream streamB = resB.openStream()) {
            check(PackHandleCache.getOpenChannelCountForTest() == 1,
                    "Lease + streams A/B must share 1 FileChannel (" + archive.getFileName() + ")");

            byte[] aHead = readExact(streamA, 10);
            byte[] bHead = readExact(streamB, 10);
            check(Arrays.equals(aHead, Arrays.copyOfRange(payloadA, 0, 10)), "A head 10B mismatch");
            check(Arrays.equals(bHead, Arrays.copyOfRange(payloadB, 0, 10)), "B head 10B mismatch");

            // For DEFLATED streams, InflaterInputStream buffers 8 KiB in memory; drain past the buffer on the
            // interrupted worker thread so it hits FileChannel.read with the interrupt flag set.
            Throwable[] workerError = new Throwable[1];
            boolean[] interruptPreserved = new boolean[1];
            Thread interruptedWorker = new Thread(() -> {
                Thread.currentThread().interrupt();
                try {
                    if (method == ZipEntry.STORED) {
                        streamA.read();
                    } else {
                        byte[] drain = new byte[16 * 1024];
                        while (streamA.read(drain) >= 0) {
                            // keep reading until InflaterInputStream refills from FileChannel
                        }
                    }
                } catch (Throwable t) {
                    workerError[0] = t;
                    interruptPreserved[0] = Thread.currentThread().isInterrupted();
                }
            }, "interrupt-repro-" + method);
            interruptedWorker.start();
            interruptedWorker.join(5000);
            check(!interruptedWorker.isAlive(), "Interrupted worker must finish promptly");
            check(workerError[0] instanceof ClosedByInterruptException,
                    "Interrupted stream A must throw ClosedByInterruptException, got: " + workerError[0]);
            check(interruptPreserved[0],
                    "Interrupted stream A must preserve Thread.currentThread().isInterrupted() == true");

            // Uninterrupted stream B MUST recover transparently on the exact same generation and read to EOF
            byte[] bTail = streamB.readAllBytes();
            check(Arrays.equals(bTail, Arrays.copyOfRange(payloadB, 10, payloadB.length)),
                    "Uninterrupted stream B must recover and read exact remaining bytes (" + archive.getFileName() + ")");

            // Brand-new stream C opened while Lease, A, and B are STILL open MUST also succeed cleanly
            try (InputStream streamC = resC.openStream()) {
                byte[] cAll = streamC.readAllBytes();
                check(Arrays.equals(cAll, payloadC),
                        "Fresh stream C must read exact full payload while lease+A+B remain open (" + archive.getFileName() + ")");
            }
        }

        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "All channels must close immediately after closing A, B, C, and Lease (" + archive.getFileName() + ")");
        Path moved = Files.move(archive, archive.resolveSibling(archive.getFileName() + ".moved"));
        Files.delete(moved);
        check(!Files.exists(moved), "Archive moved & deleted immediately on Windows after interrupt recovery");
    }

    private static void verifyCrossGenerationLeaseIsolationAndRejectedRecovery(Path dir) throws Exception {
        // (a) Active Lease + mtime change on open NTFS read-only file -> new PackIndex + distinct ChannelKey
        PackHandleCache.clearCacheForTest();
        Path genPack = dir.resolve("gen-isolation.bmsz");
        byte[] payload = patternBytes(32 * 1024, 9191);
        writeZip(genPack, Map.of("song/data.bin", payload), ZipEntry.STORED, StandardCharsets.UTF_8);

        SongResource rootRes = SongResources.fromPath(SongArchives.virtualRoot(genPack));
        SongResource dataRes = SongResources.fromPath(SongArchives.virtualPath(genPack, "song/data.bin"));

        try (SongArchives.Lease oldLease = SongArchives.openLease(rootRes);
                InputStream s1 = dataRes.openStream()) {
            check(Arrays.equals(readExact(s1, 16), Arrays.copyOfRange(payload, 0, 16)), "S1 head mismatch");
            check(PackHandleCache.getOpenChannelCountForTest() == 1, "Old lease + S1 share 1 channel");

            // Bump mtime while oldLease + S1 hold generation-1 channel open (permitted on NTFS read-only handle)
            FileTime bumped = FileTime.from(Files.getLastModifiedTime(genPack).toInstant().plusSeconds(30));
            Files.setLastModifiedTime(genPack, bumped);

            long parsesBefore = PackHandleCache.getParseCountForTest();
            try (InputStream s2 = dataRes.openStream()) {
                check(PackHandleCache.getParseCountForTest() == parsesBefore + 1,
                        "Changed mtime must trigger new PackIndex build");
                check(PackHandleCache.getOpenChannelCountForTest() == 2,
                        "New generation stream S2 must acquire distinct ChannelKey instead of reusing oldLease's channel");
                check(Arrays.equals(s2.readAllBytes(), payload), "S2 full payload mismatch");
            }
            check(PackHandleCache.getOpenChannelCountForTest() == 1,
                    "Closing S2 releases generation-2 channel while oldLease+S1 still hold generation-1 channel");
            check(Arrays.equals(s1.readAllBytes(), Arrays.copyOfRange(payload, 16, payload.length)),
                    "S1 finishes cleanly on generation-1 channel");
        }
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "Closing all streams & oldLease leaves 0 open channels");
        Path movedGen = Files.move(genPack, dir.resolve("gen-isolation-moved.bmsz"));
        Files.delete(movedGen);
        check(!Files.exists(movedGen), "Generation-isolation archive moved & deleted cleanly on Windows");

        // (b) Cross-generation recovery rejection: if disk FileStamp changed before uninterrupted stream B
        //     recovers from another thread's interrupt, recovery MUST fail with IOException rather than
        //     silently reading from a different generation!
        PackHandleCache.clearCacheForTest();
        Path rejectPack = dir.resolve("gen-reject.bmsz");
        byte[] payloadReject = patternBytes(32 * 1024, 9292);
        writeZip(rejectPack, Map.of("song/a.bin", payloadReject, "song/b.bin", payloadReject),
                ZipEntry.STORED, StandardCharsets.UTF_8);

        SongResource rejectRoot = SongResources.fromPath(SongArchives.virtualRoot(rejectPack));
        SongResource rejectA = SongResources.fromPath(SongArchives.virtualPath(rejectPack, "song/a.bin"));
        SongResource rejectB = SongResources.fromPath(SongArchives.virtualPath(rejectPack, "song/b.bin"));

        try (SongArchives.Lease lease = SongArchives.openLease(rejectRoot);
                InputStream streamA = rejectA.openStream();
                InputStream streamB = rejectB.openStream()) {
            check(Arrays.equals(readExact(streamB, 16), Arrays.copyOfRange(payloadReject, 0, 16)), "Reject B head");

            // Change on-disk FileStamp (mtime) before interrupting the shared channel
            FileTime bumped = FileTime.from(Files.getLastModifiedTime(rejectPack).toInstant().plusSeconds(45));
            Files.setLastModifiedTime(rejectPack, bumped);

            Throwable[] workerError = new Throwable[1];
            Thread worker = new Thread(() -> {
                Thread.currentThread().interrupt();
                try {
                    streamA.read();
                } catch (Throwable t) {
                    workerError[0] = t;
                }
            }, "interrupt-cross-gen");
            worker.start();
            worker.join(5000);
            check(workerError[0] instanceof ClosedByInterruptException,
                    "Expected ClosedByInterruptException on streamA, got: " + workerError[0]);

            // Uninterrupted streamB MUST refuse cross-generation reopen because FileStamp changed on disk
            boolean rejected = false;
            try {
                streamB.readAllBytes();
            } catch (IOException expected) {
                rejected = expected.getMessage() != null && expected.getMessage().contains("changed on disk");
            }
            check(rejected, "Uninterrupted stream B must reject cross-generation recovery when disk FileStamp changed");
        }
        check(PackHandleCache.getOpenChannelCountForTest() == 0,
                "All channels released after cross-generation rejection");
        Files.delete(rejectPack);
        check(!Files.exists(rejectPack), "Cross-generation reject archive deleted cleanly on Windows");
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
