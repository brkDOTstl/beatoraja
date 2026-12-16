package bms.player.beatoraja.video;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_MPEG4;
import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_YUV420P;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.utils.GdxNativesLoader;

import bms.player.beatoraja.skin.MockTextureEnvironment;
import bms.player.beatoraja.song.SeekableSongResource;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;
import bms.player.beatoraja.song.archive.SongArchives;

/**
 * Headless native FFmpeg verification for Milestone 2A-1:
 * STORE .bmsz direct subfile:file: decoding (special chars, 0 retained bytes, seek/restart, immediate delete),
 * fresh storedSlice() resolution on reopen after archive offset replacement,
 * and DEFLATED .zip fallback with explicit bounded memory cap.
 */
public final class FFmpegSubfilePackTest {
    private static final String SPECIAL_PACK_NAME = "\u697d\u66f2 pack,1 #hash %20.bmsz";
    private static final String VIDEO_ENTRY = "movie/bg.mp4";

    private FFmpegSubfilePackTest() {
    }

    public static void main(String[] args) throws Exception {
        GdxNativesLoader.load();
        Path root = Files.createTempDirectory("beatoraja-ffmpeg-subfile-").toAbsolutePath().normalize();
        var uploads = new LinkedBlockingQueue<Runnable>();
        var previousApp = Gdx.app;
        var gl = new MockTextureEnvironment();
        try {
            Gdx.app = (Application) Proxy.newProxyInstance(
                    Application.class.getClassLoader(),
                    new Class<?>[] { Application.class },
                    (proxy, method, params) -> {
                        if ("postRunnable".equals(method.getName())) {
                            uploads.add((Runnable) params[0]);
                            return null;
                        }
                        if ("getType".equals(method.getName())) {
                            return Application.ApplicationType.Desktop;
                        }
                        return null;
                    });

            Path mp4File = root.resolve("synthetic.mp4");
            generateTrailingMoovMp4(mp4File);
            byte[] mp4Bytes = Files.readAllBytes(mp4File);
            check(mp4Bytes.length > 1024, "Synthetic MP4 must exceed 1 KiB cap test threshold, got " + mp4Bytes.length);
            assertTrailingMoov(mp4Bytes);

            verifyStoreBmszSubfilePlayback(root, mp4Bytes, uploads);
            verifyReopenAfterOffsetReplacement(root, mp4Bytes, uploads);
            verifyStoreToDeflatedReplacementFallback(root, mp4Bytes, uploads);
            verifyDeflatedFallbackAndMemoryCap(root, mp4Bytes, uploads);
        } finally {
            FFmpegProcessor.resetMaxBufferedArchiveMovieBytesForTest();
            SongArchives.shutdownPackCache();
            gl.close();
            Gdx.app = previousApp;
            deleteTree(root);
        }
        System.out.println("FFmpegSubfilePackTest passed (STORE .bmsz special-char subfile:file:, 0 retained bytes, "
                + "reopen fresh offset after replacement, STORE->DEFLATED fallback + cap, DEFLATED fallback + bounded memory cap)");
    }

    private static void verifyStoreBmszSubfilePlayback(
            Path root, byte[] mp4Bytes, LinkedBlockingQueue<Runnable> uploads) throws Exception {
        uploads.clear();
        Path pack = root.resolve(SPECIAL_PACK_NAME);
        writeZip(pack, Map.of(VIDEO_ENTRY, mp4Bytes), ZipEntry.STORED);

        SongResource videoRes = SongResources.fromPath(SongArchives.virtualPath(pack, VIDEO_ENTRY));
        Optional<SeekableSongResource.StoredSlice> slice = ((SeekableSongResource) videoRes).storedSlice();
        check(slice.isPresent() && slice.get().size() == mp4Bytes.length, "STORE .bmsz must expose StoredSlice");

        FFmpegProcessor processor = new FFmpegProcessor(1);
        processor.create(videoRes);
        final Thread worker = worker(processor);
        try {
            processor.play(0, false);

            await(() -> processor.getFrame(0) != null, uploads, worker);
            check(processor.isUsingDirectSliceForTest(), "STORE .bmsz must decode via direct subfile:file:");
            check(processor.getRetainedMovieBytes() == 0L,
                    "Direct subfile decode must retain 0 heap bytes, got " + processor.getRetainedMovieBytes());

            long decodedAfterStart = number(worker, "framecount");
            processor.getFrame(250);
            await(() -> number(worker, "framecount") > decodedAfterStart, uploads, worker);
            check(processor.isUsingDirectSliceForTest() && processor.getRetainedMovieBytes() == 0L,
                    "Still using direct slice after advancing frames");

            // STOP -> PLAY restart/seek cycle
            processor.stop();
            await(() -> number(worker, "waitMillis") == -1 && worker.getState() == Thread.State.WAITING, uploads, worker);
            long restartsBefore = number(worker, "restartCount");
            processor.play(0, false);
            await(() -> number(worker, "restartCount") > restartsBefore && processor.getFrame(0) != null, uploads, worker);
            check(processor.isUsingDirectSliceForTest() && processor.getRetainedMovieBytes() == 0L,
                    "Restart must stay on direct subfile slice with 0 retained bytes");

            processor.dispose();
            worker.join(5000);
            check(!worker.isAlive(), "Worker must exit promptly after dispose()");
            assertReleasedFields(worker);
        } finally {
            processor.dispose();
            worker.join(5000);
            drain(uploads);
        }

        // Immediate Windows delete verifies zero leaked native FFmpeg / FileChannel handles
        Files.delete(pack);
        check(!Files.exists(pack), "STORE .bmsz deleted immediately on Windows after dispose()");
    }

    private static void verifyReopenAfterOffsetReplacement(
            Path root, byte[] mp4Bytes, LinkedBlockingQueue<Runnable> uploads) throws Exception {
        uploads.clear();
        Path pack = root.resolve("replaceable.bmsz");
        writeZip(pack, Map.of(VIDEO_ENTRY, mp4Bytes), ZipEntry.STORED);

        SongResource videoRes = SongResources.fromPath(SongArchives.virtualPath(pack, VIDEO_ENTRY));
        long offset1 = ((SeekableSongResource) videoRes).storedSlice().orElseThrow().dataOffset();

        FFmpegProcessor processor = new FFmpegProcessor(1);
        processor.create(videoRes);
        final Thread worker = worker(processor);
        try {
            processor.play(0, false);

            await(() -> processor.getFrame(0) != null, uploads, worker);
            check(processor.isUsingDirectSliceForTest() && processor.getRetainedMovieBytes() == 0L,
                    "Initial V1 open must use direct slice");

            // Park worker in command-wait so grabber is idle, then release its OS handle to allow Windows overwrite
            processor.stop();
            await(() -> number(worker, "waitMillis") == -1 && worker.getState() == Thread.State.WAITING, uploads, worker);
            var closeGrabber = worker.getClass().getDeclaredMethod("closeGrabber");
            closeGrabber.setAccessible(true);
            closeGrabber.invoke(worker);

            // Rewrite replaceable.bmsz with 64 KiB of non-MP4 garbage padding prepended before movie/bg.mp4,
            // guaranteeing offset1 now points inside garbage while offset2 > offset1 + 65536 holds the real MP4.
            byte[] garbagePadding = new byte[64 * 1024];
            new Random(2026).nextBytes(garbagePadding);
            Map<String, byte[]> v2Entries = new LinkedHashMap<>();
            v2Entries.put("aaa_pad.bin", garbagePadding);
            v2Entries.put(VIDEO_ENTRY, mp4Bytes);
            writeZip(pack, v2Entries, ZipEntry.STORED);
            Files.setLastModifiedTime(pack, FileTime.from(Instant.now().plusSeconds(10)));

            long offset2 = ((SeekableSongResource) videoRes).storedSlice().orElseThrow().dataOffset();
            check(offset2 > offset1 + garbagePadding.length,
                    "Replacement archive must shift MP4 dataOffset: offset1=" + offset1 + " offset2=" + offset2);

            // Invoke reopenGrabber() (the reopen path used on seek/restart failure) and verify openGrabber()
            // re-resolves storedSlice() fresh at offset2 rather than reusing stale offset1!
            var reopenGrabber = worker.getClass().getDeclaredMethod("reopenGrabber");
            reopenGrabber.setAccessible(true);
            reopenGrabber.invoke(worker);
            FFmpegFrameGrabber reopened = (FFmpegFrameGrabber) field(worker, "grabber");
            check(reopened != null, "reopenGrabber() must create a live grabber");
            check(Long.toString(offset2).equals(reopened.getOption("start")),
                    "Reopened grabber must use fresh offset2=" + offset2 + ", got start=" + reopened.getOption("start"));
            check(Long.toString(offset2 + mp4Bytes.length).equals(reopened.getOption("end")),
                    "Reopened grabber must use fresh end=" + (offset2 + mp4Bytes.length) + ", got end=" + reopened.getOption("end"));

            long restartsBefore = number(worker, "restartCount");
            long uploadsBefore = number(worker, "uploadCount");
            processor.play(0, false);
            await(() -> number(worker, "restartCount") > restartsBefore
                    && number(worker, "uploadCount") > uploadsBefore
                    && processor.getFrame(0) != null, uploads, worker);

            check(processor.isUsingDirectSliceForTest(),
                    "Reopen after replacement must re-resolve fresh direct slice at offset2 (not stale offset1 or memory fallback)");
            check(processor.getRetainedMovieBytes() == 0L,
                    "Reopened direct slice must retain 0 heap bytes, got " + processor.getRetainedMovieBytes());

            long decodedAfterReopen = number(worker, "framecount");
            processor.getFrame(250);
            await(() -> number(worker, "framecount") > decodedAfterReopen, uploads, worker);

            processor.dispose();
            worker.join(5000);
            check(!worker.isAlive(), "Worker exited cleanly after offset-replacement reopen test");
            assertReleasedFields(worker);
        } finally {
            processor.dispose();
            worker.join(5000);
            drain(uploads);
        }

        Files.delete(pack);
        check(!Files.exists(pack), "Replaced .bmsz deleted immediately on Windows after dispose()");
    }

    private static void verifyStoreToDeflatedReplacementFallback(
            Path root, byte[] mp4Bytes, LinkedBlockingQueue<Runnable> uploads) throws Exception {
        uploads.clear();
        Path pack = root.resolve("store-to-deflated.bmsz");
        writeZip(pack, Map.of(VIDEO_ENTRY, mp4Bytes), ZipEntry.STORED);

        SongResource videoRes = SongResources.fromPath(SongArchives.virtualPath(pack, VIDEO_ENTRY));
        check(((SeekableSongResource) videoRes).storedSlice().isPresent(), "Initial pack must be STORE");

        FFmpegProcessor processor = new FFmpegProcessor(1);
        processor.create(videoRes);
        final Thread worker = worker(processor);
        try {
            processor.play(0, false);
            await(() -> processor.getFrame(0) != null, uploads, worker);
            check(processor.isUsingDirectSliceForTest() && processor.getRetainedMovieBytes() == 0L,
                    "Initial STORE .bmsz must use direct subfile:file: with 0 retained bytes");

            // Park worker and release grabber OS handle so Windows allows in-place replacement
            processor.stop();
            await(() -> number(worker, "waitMillis") == -1 && worker.getState() == Thread.State.WAITING, uploads, worker);
            var closeGrabber = worker.getClass().getDeclaredMethod("closeGrabber");
            closeGrabber.setAccessible(true);
            closeGrabber.invoke(worker);

            // Replace same-path .bmsz with a DEFLATED archive containing the MP4
            writeZip(pack, Map.of(VIDEO_ENTRY, mp4Bytes), ZipEntry.DEFLATED);
            Files.setLastModifiedTime(pack, FileTime.from(Instant.now().plusSeconds(20)));
            check(((SeekableSongResource) videoRes).storedSlice().isEmpty(),
                    "Replaced DEFLATED .bmsz must return Optional.empty() for storedSlice()");

            // 1) Verify refreshDirectSliceOptions returns false when slice disappeared
            var refreshDirect = worker.getClass().getDeclaredMethod("refreshDirectSliceOptions", FFmpegFrameGrabber.class);
            refreshDirect.setAccessible(true);
            check(!(boolean) refreshDirect.invoke(worker, new Object[] { null }),
                    "refreshDirectSliceOptions must return false after STORE -> DEFLATED replacement");

            // 2) Reopen (mirroring restart/seek fallback when refreshDirectSliceOptions returns false)
            //    must abandon subfile:file:, switch to bounded memory stream, and decode live frames cleanly!
            var reopenGrabber = worker.getClass().getDeclaredMethod("reopenGrabber");
            reopenGrabber.setAccessible(true);
            reopenGrabber.invoke(worker);
            check(!processor.isUsingDirectSliceForTest(),
                    "STORE -> DEFLATED reopen must abandon subfile:file: direct slice");
            check(processor.getRetainedMovieBytes() == mp4Bytes.length,
                    "STORE -> DEFLATED reopen must buffer DEFLATED stream (" + mp4Bytes.length + " B), got "
                            + processor.getRetainedMovieBytes());

            long restartsBefore = number(worker, "restartCount");
            long uploadsBefore = number(worker, "uploadCount");
            processor.play(0, false);
            await(() -> number(worker, "restartCount") > restartsBefore
                    && number(worker, "uploadCount") > uploadsBefore
                    && processor.getFrame(0) != null, uploads, worker);

            long decoded = number(worker, "framecount");
            processor.getFrame(250);
            await(() -> number(worker, "framecount") > decoded, uploads, worker);

            // 3) Verify cap enforcement also holds during STORE -> DEFLATED reopen fallback
            processor.stop();
            await(() -> number(worker, "waitMillis") == -1 && worker.getState() == Thread.State.WAITING, uploads, worker);
            FFmpegProcessor.setMaxBufferedArchiveMovieBytesForTest(1024L);
            try {
                boolean capRejected = false;
                try {
                    reopenGrabber.invoke(worker);
                } catch (java.lang.reflect.InvocationTargetException expected) {
                    Throwable cause = expected.getCause();
                    capRejected = cause != null && cause.getCause() != null
                            && cause.getCause().getMessage() != null
                            && cause.getCause().getMessage().contains("memory buffer limit");
                }
                check(capRejected, "STORE -> DEFLATED reopen must still enforce MAX_BUFFERED_ARCHIVE_MOVIE_BYTES");
                check(!processor.isUsingDirectSliceForTest() && processor.getRetainedMovieBytes() == 0L,
                        "Cap-rejected reopen must leave 0 retained bytes and no stale subfile grabber");
            } finally {
                FFmpegProcessor.resetMaxBufferedArchiveMovieBytesForTest();
            }

            processor.dispose();
            worker.join(5000);
            check(!worker.isAlive(), "Worker exited cleanly after STORE -> DEFLATED replacement test");
            assertReleasedFields(worker);
        } finally {
            FFmpegProcessor.resetMaxBufferedArchiveMovieBytesForTest();
            processor.dispose();
            worker.join(5000);
            drain(uploads);
        }

        Files.delete(pack);
        check(!Files.exists(pack), "store-to-deflated.bmsz deleted immediately on Windows after dispose()");
    }

    private static void verifyDeflatedFallbackAndMemoryCap(
            Path root, byte[] mp4Bytes, LinkedBlockingQueue<Runnable> uploads) throws Exception {
        uploads.clear();
        Path compressedZip = root.resolve("compressed.zip");
        writeZip(compressedZip, Map.of(VIDEO_ENTRY, mp4Bytes), ZipEntry.DEFLATED);

        SongResource deflatedRes = SongResources.fromPath(SongArchives.virtualPath(compressedZip, VIDEO_ENTRY));
        check(((SeekableSongResource) deflatedRes).storedSlice().isEmpty(),
                "DEFLATED .zip entry must not expose StoredSlice");

        // 1) Within default cap: DEFLATED .zip falls back to bounded memory stream and decodes frames cleanly
        FFmpegProcessor okProc = new FFmpegProcessor(1);
        okProc.create(deflatedRes);
        final Thread okWorker = worker(okProc);
        try {
            okProc.play(0, false);

            await(() -> okProc.getFrame(0) != null, uploads, okWorker);
            check(!okProc.isUsingDirectSliceForTest(), "DEFLATED .zip must use buffered fallback, not direct slice");
            check(okProc.getRetainedMovieBytes() == mp4Bytes.length,
                    "Expected retained movie bytes == " + mp4Bytes.length + ", got " + okProc.getRetainedMovieBytes());

            long decoded = number(okWorker, "framecount");
            okProc.getFrame(250);
            await(() -> number(okWorker, "framecount") > decoded, uploads, okWorker);

            okProc.dispose();
            okWorker.join(5000);
            check(!okWorker.isAlive(), "DEFLATED fallback worker exited cleanly");
            assertReleasedFields(okWorker);
            check(okProc.getRetainedMovieBytes() == 0L, "Retained movie bytes cleared on dispose()");
        } finally {
            okProc.dispose();
            okWorker.join(5000);
            drain(uploads);
        }

        // 2) Cap exceeded (upfront size() guard + streaming guard with unknown size)
        FFmpegProcessor.setMaxBufferedArchiveMovieBytesForTest(1024L);
        try {
            // 2a) Real DEFLATED .zip exceeding 1024-byte cap
            uploads.clear();
            FFmpegProcessor cappedZipProc = new FFmpegProcessor(1);
            Thread cappedZipWorker = null;
            try {
                cappedZipProc.create(deflatedRes);
                cappedZipWorker = worker(cappedZipProc);
                cappedZipWorker.join(5000);
                check(!cappedZipWorker.isAlive(), "Capped DEFLATED worker must reject and exit promptly");
                check(!cappedZipProc.isUsingDirectSliceForTest(), "Capped DEFLATED must not report direct slice");
                check(cappedZipProc.getRetainedMovieBytes() == 0L,
                        "Capped DEFLATED must retain 0 bytes, got " + cappedZipProc.getRetainedMovieBytes());
                check(cappedZipProc.getFrame(0) == null, "Capped DEFLATED must produce no frame");
                assertReleasedFields(cappedZipWorker);
            } finally {
                cappedZipProc.dispose();
                if (cappedZipWorker != null) cappedZipWorker.join(5000);
                drain(uploads);
            }

            // 2b) Unknown/lying-size proxy (size() throws UnsupportedOperationException) must still abort during streaming
            uploads.clear();
            SongResource unknownSizeProxy = (SongResource) Proxy.newProxyInstance(
                    SongResource.class.getClassLoader(),
                    new Class<?>[] { SongResource.class },
                    (proxy, method, params) -> switch (method.getName()) {
                        case "localPath" -> Optional.empty();
                        case "openStream" -> new ByteArrayInputStream(mp4Bytes);
                        case "size" -> throw new UnsupportedOperationException("unknown size");
                        case "displayPath", "name", "cacheKey" -> "unknown-size-stream.mp4";
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            FFmpegProcessor cappedStreamProc = new FFmpegProcessor(1);
            Thread cappedStreamWorker = null;
            try {
                cappedStreamProc.create(unknownSizeProxy);
                cappedStreamWorker = worker(cappedStreamProc);
                cappedStreamWorker.join(5000);
                check(!cappedStreamWorker.isAlive(), "Unknown-size streaming cap worker must abort promptly");
                check(cappedStreamProc.getRetainedMovieBytes() == 0L,
                        "Unknown-size streaming cap must retain 0 bytes");
                assertReleasedFields(cappedStreamWorker);
            } finally {
                cappedStreamProc.dispose();
                if (cappedStreamWorker != null) cappedStreamWorker.join(5000);
                drain(uploads);
            }
        } finally {
            FFmpegProcessor.resetMaxBufferedArchiveMovieBytesForTest();
        }

        Files.delete(compressedZip);
        check(!Files.exists(compressedZip), "compressed.zip deleted immediately on Windows");
    }

    private static void generateTrailingMoovMp4(Path path) throws Exception {
        int width = 80;
        int height = 48;
        FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(path.toFile(), width, height);
        recorder.setFormat("mp4");
        recorder.setVideoCodec(AV_CODEC_ID_MPEG4);
        recorder.setPixelFormat(AV_PIX_FMT_YUV420P);
        recorder.setFrameRate(20);
        recorder.setVideoBitrate(400_000);
        try {
            recorder.start();
            Frame frame = new Frame(width, height, Frame.DEPTH_UBYTE, 3);
            ByteBuffer pixels = (ByteBuffer) frame.image[0];
            for (int index = 0; index < 16; index++) {
                int channel = index < 6 ? 2 : index < 11 ? 1 : 0; // BGR red -> green -> blue
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int p = y * frame.imageStride + x * 3;
                        for (int c = 0; c < 3; c++) {
                            pixels.put(p + c, (byte) (c == channel ? 225 : 20));
                        }
                    }
                }
                recorder.record(frame);
            }
            recorder.stop();
        } finally {
            recorder.release();
        }
    }

    private static void assertTrailingMoov(byte[] mp4Bytes) {
        int mdatPos = indexOfAscii(mp4Bytes, "mdat");
        int moovPos = indexOfAscii(mp4Bytes, "moov");
        check(mdatPos > 0 && moovPos > mdatPos,
                "Expected synthetic MP4 with trailing moov atom after mdat (mdat=" + mdatPos + ", moov=" + moovPos + ")");
    }

    private static int indexOfAscii(byte[] haystack, String needle) {
        byte[] target = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= haystack.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (haystack[i + j] != target[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static void writeZip(Path archive, Map<String, byte[]> entries, int method) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive), StandardCharsets.UTF_8)) {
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

    private static Thread worker(FFmpegProcessor processor) throws Exception {
        Field f = FFmpegProcessor.class.getDeclaredField("movieseek");
        f.setAccessible(true);
        return (Thread) f.get(processor);
    }

    private static Object field(Thread worker, String name) throws Exception {
        Field f = worker.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(worker);
    }

    private static long number(Thread worker, String name) {
        try {
            return (long) field(worker, name);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static void assertReleasedFields(Thread worker) throws Exception {
        for (String name : new String[] { "grabber", "pixmap", "converter", "movieBytes" }) {
            check(field(worker, name) == null, "Expected released field " + name);
        }
    }

    private static void await(BooleanSupplier ready, LinkedBlockingQueue<Runnable> uploads, Thread worker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!ready.getAsBoolean()) {
            check(worker.isAlive(), "Decoder worker exited unexpectedly (phase=" + field(worker, "phase") + ")");
            check(System.nanoTime() < deadline, "Timed out waiting for decoder (phase=" + field(worker, "phase") + ")");
            Runnable r = uploads.poll(5, TimeUnit.MILLISECONDS);
            if (r != null) r.run();
        }
    }

    private static void drain(LinkedBlockingQueue<Runnable> uploads) {
        Runnable r;
        while ((r = uploads.poll()) != null) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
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
