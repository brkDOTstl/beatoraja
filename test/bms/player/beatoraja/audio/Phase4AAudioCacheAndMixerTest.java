package bms.player.beatoraja.audio;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * Verifies Phase 4A cacheKey invalidation boundaries (same-path replacement, delete+restore,
 * archive entry invalidation, AudioKey snapshot & slice/stretch isolation) and AudioMixer
 * idle-slot PCM reference release (stop, natural finish, loop, multi-voice same PCM).
 */
public final class Phase4AAudioCacheAndMixerTest {

	private Phase4AAudioCacheAndMixerTest() {
	}

	public static void main(String[] args) throws Exception {
		Path dir = Files.createTempDirectory("phase4a-audio-cache-");
		try {
			verifyLocalCacheKeyInvalidationAndAudioKeySnapshot(dir);
			verifyArchiveCacheKeyInvalidation(dir);
			verifyAudioMixerIdleSlotRelease();
		} finally {
			deleteRecursively(dir);
		}
		System.out.println("Phase4AAudioCacheAndMixerTest passed");
	}

	private static void verifyLocalCacheKeyInvalidationAndAudioKeySnapshot(Path dir) throws Exception {
		Path wav = dir.resolve("kick.wav");
		Files.write(wav, new byte[] { 1, 2, 3, 4 });
		Files.setLastModifiedTime(wav, FileTime.from(Instant.ofEpochSecond(1_700_000_000L)));

		SongResource res1 = SongResources.local(wav);
		String key1 = res1.cacheKey();
		check(key1.startsWith(wav.toAbsolutePath().toString() + ":4:"), "format includes absPath:size:mtime: " + key1);

		// Snapshot inside AudioKey
		AbstractAudioDriver.AudioKey ak1 = new AbstractAudioDriver.AudioKey(res1, 0L, 0L, 1.0f);
		AbstractAudioDriver.AudioKey ak1Same = new AbstractAudioDriver.AudioKey(SongResources.local(wav), 0L, 0L, 1.0f);
		AbstractAudioDriver.AudioKey akSlice = new AbstractAudioDriver.AudioKey(res1, 10_000L, 50_000L, 1.0f);
		AbstractAudioDriver.AudioKey akStretch = new AbstractAudioDriver.AudioKey(res1, 0L, 0L, 1.25f);

		check(ak1.equals(ak1Same) && ak1.hashCode() == ak1Same.hashCode(), "identical resource/slice/stretch keys match");
		check(!ak1.equals(akSlice), "slice start/duration isolates AudioKey");
		check(!ak1.equals(akStretch), "stretchRate isolates AudioKey");

		Map<AbstractAudioDriver.AudioKey, String> map = new HashMap<>();
		map.put(ak1, "v1");

		// Replace file at SAME path with new size & mtime
		Files.write(wav, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
		Files.setLastModifiedTime(wav, FileTime.from(Instant.ofEpochSecond(1_700_000_123L)));

		// Existing AudioKey keeps its snapshotted key (HashMap contract preserved, zero re-stat!)
		check("v1".equals(map.get(ak1)), "existing AudioKey remains stable in HashMap after disk mutation");
		check(ak1.equals(ak1Same), "existing snapshotted keys remain equal");

		// Next reload constructs a fresh AudioKey -> observes replaced file and invalidates cache entry!
		String key2 = SongResources.local(wav).cacheKey();
		check(!key1.equals(key2), "same-path replacement must change cacheKey");
		AbstractAudioDriver.AudioKey akReload = new AbstractAudioDriver.AudioKey(SongResources.local(wav), 0L, 0L, 1.0f);
		check(!ak1.equals(akReload) && map.get(akReload) == null, "reload AudioKey must not hit stale replaced asset");

		// Delete -> fallback to absolute path -> restore with new content
		Files.delete(wav);
		String deletedKey = SongResources.local(wav).cacheKey();
		check(deletedKey.equals(wav.toAbsolutePath().toString()), "missing file falls back cleanly to absPath");

		Files.write(wav, new byte[] { 9, 8, 7 });
		Files.setLastModifiedTime(wav, FileTime.from(Instant.ofEpochSecond(1_700_000_999L)));
		String restoredKey = SongResources.local(wav).cacheKey();
		check(!restoredKey.equals(deletedKey) && !restoredKey.equals(key2) && !restoredKey.equals(key1),
				"delete+restore produces fresh cacheKey");
	}

	private static void verifyArchiveCacheKeyInvalidation(Path dir) throws Exception {
		Path zipPath = dir.resolve("pack.zip");
		writeSingleEntryZip(zipPath, "pack/snare.wav", new byte[] { 10, 20, 30 });
		Files.setLastModifiedTime(zipPath, FileTime.from(Instant.ofEpochSecond(1_700_100_000L)));

		Path virtualPath = Path.of(zipPath.toString() + "!/pack/snare.wav");
		SongResource ar1 = SongResources.fromPath(virtualPath);
		String k1 = ar1.cacheKey();
		check(k1.contains("!pack/snare.wav"), "archive cacheKey includes entry name: " + k1);

		// Replace archive with different entry bytes & mtime
		writeSingleEntryZip(zipPath, "pack/snare.wav", new byte[] { 10, 20, 30, 40, 50, 60 });
		Files.setLastModifiedTime(zipPath, FileTime.from(Instant.ofEpochSecond(1_700_100_500L)));

		SongResource ar2 = SongResources.fromPath(virtualPath);
		String k2 = ar2.cacheKey();
		check(!k1.equals(k2), "archive modification must invalidate archive entry cacheKey");
	}

	private static void verifyAudioMixerIdleSlotRelease() throws Exception {
		AudioMixer mixer = new AudioMixer(8, 2);

		// Create a backing ShortDirectPCM and a short slice sharing the same DirectByteBuffer
		ByteBuffer direct = ByteBuffer.allocateDirect(64 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < 64 * 2; i++) {
			direct.putShort(i * 2, (short) 4000);
		}
		ShortDirectPCM backing = new ShortDirectPCM(2, 48000, 0, 64 * 2, direct);
		ShortDirectPCM shortSlice = new ShortDirectPCM(2, 48000, 0, 8 * 2, direct);

		// 1. Natural finish clears slot PCM reference
		long id1 = mixer.put(shortSlice, 1, 1.0f, 1.0f, false, AudioBus.KEY);
		check(id1 >= 0 && mixer.isPlaying(shortSlice), "shortSlice active before mix");
		float[] out = new float[32 * 2];
		mixer.mix(out, 32, 1.0f, 48000);
		check(!mixer.isPlaying(shortSlice), "shortSlice finished after 32-frame mix");
		check(countIdleRetainedPcmSlots(mixer) == 0, "natural finish must clear idle slot pcm reference");

		// 2. Explicit stop(PCM) clears slot PCM reference
		mixer.put(backing, 2, 1.0f, 1.0f, false, AudioBus.BG);
		check(mixer.isPlaying(backing), "backing active");
		mixer.stop(backing);
		check(!mixer.isPlaying(backing), "backing stopped");
		check(countIdleRetainedPcmSlots(mixer) == 0, "stop(PCM) must clear idle slot pcm reference");

		// 3. Looping voice remains retained while active, cleared upon stop
		mixer.put(shortSlice, 3, 1.0f, 1.0f, true, AudioBus.BG);
		mixer.mix(out, 32, 1.0f, 48000);
		check(mixer.isPlaying(shortSlice), "looping voice stays active across buffer wrap");
		check(countIdleRetainedPcmSlots(mixer) == 0, "no idle slot holds pcm during loop");
		mixer.stop(shortSlice, 3);
		check(!mixer.isPlaying(shortSlice), "looping voice stopped by channel");
		check(countIdleRetainedPcmSlots(mixer) == 0, "stop(PCM, channel) clears idle slot pcm reference");

		// 4. Multi-voice same PCM: stopping channel 1 keeps channel 2 playing & isPlaying(pcm) == true!
		mixer.put(backing, 10, 1.0f, 1.0f, false, AudioBus.KEY);
		mixer.put(backing, 11, 1.0f, 1.0f, false, AudioBus.KEY);
		mixer.stop(backing, 10);
		check(mixer.isPlaying(backing), "isPlaying(pcm) must stay true when second voice on another channel is still active");
		check(countIdleRetainedPcmSlots(mixer) == 0, "stopped first voice slot must not retain pcm");
		mixer.stop(backing, 11);
		check(!mixer.isPlaying(backing), "isPlaying(pcm) false once all voices stopped");
		check(countIdleRetainedPcmSlots(mixer) == 0, "all idle slots clear after stopping all voices");
	}

	private static int countIdleRetainedPcmSlots(AudioMixer mixer) throws Exception {
		Field inputsField = AudioMixer.class.getDeclaredField("inputs");
		inputsField.setAccessible(true);
		Object[] inputs = (Object[]) inputsField.get(mixer);
		int retained = 0;
		for (Object slot : inputs) {
			Field posField = slot.getClass().getDeclaredField("pos");
			Field pcmField = slot.getClass().getDeclaredField("pcm");
			posField.setAccessible(true);
			pcmField.setAccessible(true);
			int pos = posField.getInt(slot);
			Object pcm = pcmField.get(slot);
			if (pos == -1 && pcm != null) {
				retained++;
			}
		}
		return retained;
	}

	private static void writeSingleEntryZip(Path zipPath, String entryName, byte[] content) throws IOException {
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
			zos.putNextEntry(new ZipEntry(entryName));
			zos.write(content);
			zos.closeEntry();
		}
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			List<Path> paths = stream.sorted((a, b) -> b.compareTo(a)).toList();
			for (Path p : paths) {
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
