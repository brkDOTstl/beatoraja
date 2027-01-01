package bms.player.beatoraja.audio;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * Headless regression tests for Part A Track 2 audio components:
 * 1) AudioMixer pre-allocated busBuffers: 0 B allocation on first mix() and 336 -> 738 -> 2048 -> 4096 spikes;
 * 2) AudioMixer.replace(): full-mixer reuse, duplicate-channel cleanup, activeHighWater trim, idle-slot pcm==null;
 * 3) Concurrent AudioMixer.mix() vs AudioMixer.replace(): zero silent-sample notch and zero double-voice overlap;
 * 4) AbstractAudioDriver.play(Note) / play(judge, fast) routing to playReplacing() + PortAudioDriver/GdxAudioDeviceDriver overrides;
 * 5) AbstractAudioDriver preloadGcNeeded lifecycle (clean load skip, cache hit reload skip, eviction trigger, consume).
 */
public final class PartAAudioMixerAndDriverTest {

	private static final int RATE = 48_000;

	public static void main(String[] args) throws Exception {
		verifyZeroAllocFirstMixAndBlockSizeSpikes();
		verifyLargeBufferEnsureCapacityOver4096AndPortAudioDriverWiring();
		verifyReplaceInvariants();
		verifyConcurrentReplaceZeroSilentGap();
		verifyAbstractAudioDriverPlayReplacingAndDriverOverrides();
		verifyPreloadGcFlagLifecycleInAbstractAudioDriver();
		System.out.println("PartAAudioMixerAndDriverTest passed");
	}

	private static void verifyZeroAllocFirstMixAndBlockSizeSpikes() throws Exception {
		check(AudioMixer.DEFAULT_INITIAL_BUFFER_FRAMES == 4096,
				"DEFAULT_INITIAL_BUFFER_FRAMES expected 4096, got " + AudioMixer.DEFAULT_INITIAL_BUFFER_FRAMES);

		FloatPCM keyPcm = constantStereoPcm(4096, 0.25f);
		FloatPCM bgPcm = constantStereoPcm(4096, 0.125f);
		FloatPCM sysPcm = constantStereoPcm(4096, 0.0625f);
		float[] out = new float[4096 * 2];

		// Warm up JIT on throwaway mixers (both 3-bus and 1-bus sumPair paths) so first-call profiling
		// measures AudioMixer allocations rather than one-time JVM class/method init
		AudioMixer warmup = new AudioMixer(16, 2);
		warmup.put(keyPcm, 0, 1f, 1f, true, AudioBus.KEY);
		for (int i = 0; i < 200; i++) {
			warmup.mix(out, 512, 1f, RATE);
		}
		warmup.put(bgPcm, 1, 1f, 1f, true, AudioBus.BG);
		warmup.put(sysPcm, 2, 1f, 1f, true, AudioBus.SYSTEM);
		for (int i = 0; i < 200; i++) {
			warmup.mix(out, 336, 1f, RATE);
			warmup.mix(out, 738, 1f, RATE);
			warmup.mix(out, 2048, 1f, RATE);
			warmup.mix(out, 4096, 1f, RATE);
		}
		warmup.close();

		// Brand-new mixer: busBuffers must already hold 4096 stereo frames BEFORE first mix()
		AudioMixer fresh = new AudioMixer(16, 2);
		float[][] initialBuffers = cloneBusBufferRefs(fresh);
		for (int b = 0; b < initialBuffers.length; b++) {
			check(initialBuffers[b] != null && initialBuffers[b].length >= 4096 * 2,
					"busBuffer[" + b + "] must be pre-allocated to >= 4096 stereo frames");
		}
		fresh.put(keyPcm, 0, 1f, 1f, true, AudioBus.KEY);
		fresh.put(bgPcm, 1, 1f, 1f, true, AudioBus.BG);
		fresh.put(sysPcm, 2, 1f, 1f, true, AudioBus.SYSTEM);

		com.sun.management.ThreadMXBean allocBean = threadAllocBean();
		long tid = Thread.currentThread().getId();
		if (allocBean != null) {
			allocBean.getThreadAllocatedBytes(tid); // prime MXBean path before measurement bracket
		}
		// Pre-allocate spike sequence and keep zero string concatenation inside allocation bracket.
		int[] spikeSequence = { 336, 738, 2048, 4096, 128, 738, 4096 };
		boolean samplesOk = true;
		long allocBefore = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;

		// First mix() + abrupt WASAPI/PortAudio block-size spikes up to 4096 frames
		for (int i = 0; i < spikeSequence.length; i++) {
			int frames = spikeSequence[i];
			fresh.mix(out, frames, 1f, RATE);
			if (out[0] != 0.4375f || out[frames * 2 - 1] != 0.4375f) {
				samplesOk = false;
			}
		}

		long allocAfter = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;
		check(samplesOk, "unexpected mixed sample during block-size spike");
		if (allocBean != null) {
			check(allocAfter - allocBefore == 0L,
					"fresh AudioMixer first mix + 336->738->2048->4096 spike must allocate 0 B, allocated "
							+ (allocAfter - allocBefore));
		}
		float[][] afterBuffers = cloneBusBufferRefs(fresh);
		for (int b = 0; b < initialBuffers.length; b++) {
			check(afterBuffers[b] == initialBuffers[b],
					"busBuffer[" + b + "] must not reallocate during <=4096-frame spike");
		}
		fresh.close();

		// Custom small initialBufferFrames + explicit ensureBusCapacity() off-RT thread
		AudioMixer custom = new AudioMixer(8, 2, 128);
		custom.ensureBusCapacity(512);
		custom.put(keyPcm, 0, 1f, 1f, true, AudioBus.KEY);
		float[][] customRefsBefore = cloneBusBufferRefs(custom);
		long customBefore = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;
		custom.mix(out, 512, 1f, RATE);
		long customAfter = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;
		if (allocBean != null) {
			check(customAfter - customBefore == 0L,
					"ensureBusCapacity(512) mixer allocated " + (customAfter - customBefore) + " B");
		}
		float[][] customRefsAfter = cloneBusBufferRefs(custom);
		for (int b = 0; b < customRefsBefore.length; b++) {
			check(customRefsAfter[b] == customRefsBefore[b], "ensureBusCapacity buffer must stay stable");
		}
		custom.close();
	}

	private static void verifyLargeBufferEnsureCapacityOver4096AndPortAudioDriverWiring() throws Exception {
		final int exoticFrames = 6144; // > DEFAULT_INITIAL_BUFFER_FRAMES (4096)
		FloatPCM tone = constantStereoPcm(exoticFrames, 0.25f);
		float[] out = new float[exoticFrames * 2];

		// Warm up JIT on throwaway mixer at 6144 frames so allocation check measures AudioMixer only
		AudioMixer warmup = new AudioMixer(8, 2);
		warmup.ensureBusCapacity(exoticFrames);
		warmup.put(tone, 0, 1f, 1f, true, AudioBus.KEY);
		for (int i = 0; i < 100; i++) {
			warmup.mix(out, exoticFrames, 1f, RATE);
		}
		warmup.close();

		// 1) AudioMixer.ensureBusCapacity(6144) allocates 0 B on very first 6144-frame mix()
		AudioMixer mixer = new AudioMixer(8, 2);
		mixer.ensureBusCapacity(exoticFrames);
		float[][] refsBefore = cloneBusBufferRefs(mixer);
		for (int b = 0; b < refsBefore.length; b++) {
			check(refsBefore[b] != null && refsBefore[b].length >= exoticFrames * 2,
					"ensureBusCapacity(6144) must grow busBuffer[" + b + "] to >= 12288");
		}
		mixer.put(tone, 0, 1f, 1f, true, AudioBus.KEY);

		com.sun.management.ThreadMXBean allocBean = threadAllocBean();
		long tid = Thread.currentThread().getId();
		if (allocBean != null) {
			allocBean.getThreadAllocatedBytes(tid);
		}
		long before = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;
		mixer.mix(out, exoticFrames, 1f, RATE);
		long after = allocBean != null ? allocBean.getThreadAllocatedBytes(tid) : 0L;
		if (allocBean != null) {
			check(after - before == 0L,
					"ensureBusCapacity(6144) first mix() must allocate 0 B, allocated " + (after - before));
		}
		float[][] refsAfter = cloneBusBufferRefs(mixer);
		for (int b = 0; b < refsBefore.length; b++) {
			check(refsAfter[b] == refsBefore[b], "6144-frame first mix() must not reallocate busBuffer[" + b + "]");
		}
		check(out[0] == 0.25f && out[exoticFrames * 2 - 1] == 0.25f, "6144-frame mixed output exact");
		mixer.close();

		// 2) PortAudioDriver.tryStartWasapi calls inputs.ensureBusCapacity(info.actualBufferFrames())
		//    strictly BEFORE engine.start() releases startGate (verified with 0 wakes & then 1st 6144-frame wake).
		ExoticBufferWasapiBackend backend = new ExoticBufferWasapiBackend(exoticFrames);
		Config config = new Config();
		AudioConfig audioConfig = new AudioConfig();
		audioConfig.setDriverName("");
		audioConfig.setSampleRate(RATE);
		audioConfig.setDeviceSimultaneousSources(16);
		config.setAudioConfig(audioConfig);

		PortAudioDriver driver = new PortAudioDriver(
				config, new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336), backend);
		try {
			check(driver.getWasapiOpenInfo() != null
					&& driver.getWasapiOpenInfo().actualBufferFrames() == exoticFrames,
					"PortAudioDriver opened exotic 6144-frame WASAPI stream");
			Field inputsField = PortAudioDriver.class.getDeclaredField("inputs");
			inputsField.setAccessible(true);
			AudioMixer driverMixer = (AudioMixer) inputsField.get(driver);

			// ZERO AUDIO_READY wakes have been queued yet (mix() has never run!), yet busBuffers MUST already be >= 6144*2!
			check(backend.releaseCount.get() == 0, "no runtime mix has executed before first wake");
			float[][] preWakeRefs = cloneBusBufferRefs(driverMixer);
			for (int b = 0; b < preWakeRefs.length; b++) {
				check(preWakeRefs[b] != null && preWakeRefs[b].length >= exoticFrames * 2,
						"PortAudioDriver must call inputs.ensureBusCapacity(6144) before engine.start(): len="
								+ (preWakeRefs[b] != null ? preWakeRefs[b].length : -1));
			}

			// Now deliver a full 6144-frame wake (padding=0 -> framesToWrite=6144) and confirm zero reallocation
			driver.play(tone, 0, 1.0f, 1.0f, AudioBus.KEY);
			backend.enqueueAudioReady();
			check(backend.firstReleaseLatch.await(5, TimeUnit.SECONDS), "6144-frame WASAPI wake rendered");
			check(backend.lastReleasedFrames.get() == exoticFrames,
					"expected 6144 frames written on first wake, got " + backend.lastReleasedFrames.get());
			float[][] postWakeRefs = cloneBusBufferRefs(driverMixer);
			for (int b = 0; b < preWakeRefs.length; b++) {
				check(postWakeRefs[b] == preWakeRefs[b],
						"first 6144-frame WASAPI mix must reuse pre-allocated busBuffer[" + b + "]");
			}
		} finally {
			driver.dispose();
		}
	}

	private static final class ExoticBufferWasapiBackend implements WasapiBackend {
		final int bufferFrames;
		final Object waitLock = new Object();
		final java.util.Deque<WaitOutcome> waitQueue = new java.util.ArrayDeque<>();
		final java.util.concurrent.atomic.AtomicInteger releaseCount = new java.util.concurrent.atomic.AtomicInteger();
		final java.util.concurrent.atomic.AtomicInteger lastReleasedFrames = new java.util.concurrent.atomic.AtomicInteger();
		final CountDownLatch firstReleaseLatch = new CountDownLatch(1);
		volatile boolean stopped;

		ExoticBufferWasapiBackend(int bufferFrames) {
			this.bufferFrames = bufferFrames;
		}

		void enqueueAudioReady() {
			synchronized (waitLock) {
				waitQueue.add(WaitOutcome.AUDIO_READY);
				waitLock.notifyAll();
			}
		}

		@Override
		public SessionContext beginThreadSession() {
			return new SessionContext() {
				@Override public boolean isMmcssProAudioActive() { return true; }
				@Override public void signalStop() {
					synchronized (waitLock) {
						stopped = true;
						waitLock.notifyAll();
					}
				}
				@Override public WaitOutcome waitNext(long timeoutMs) {
					synchronized (waitLock) {
						while (waitQueue.isEmpty() && !stopped) {
							try { waitLock.wait(50L); } catch (InterruptedException e) {
								Thread.currentThread().interrupt();
								return WaitOutcome.STOP_REQUESTED;
							}
						}
						return !waitQueue.isEmpty() ? waitQueue.removeFirst() : WaitOutcome.STOP_REQUESTED;
					}
				}
				@Override public void close() { }
			};
		}

		@Override
		public List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext session) {
			return List.of(new WasapiConfig.EndpointInfo("{ep-exotic}", "Exotic 6144 DAC", true));
		}

		@Override
		public ClientHandle activateAudioClient(SessionContext session, String endpointId) {
			return new ClientHandle() {
				@Override public DevicePeriods getDevicePeriods() { return new DevicePeriods(100_000L, 30_000L); }
				@Override public SharedPeriodInfo querySharedEnginePeriod() {
					return new SharedPeriodInfo(RATE, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK,
							WasapiSampleFormat.FLOAT32, 480, 48, 336, 480);
				}
				@Override public boolean isExclusiveFormatSupported(int r, int c, WasapiSampleFormat f) { return false; }
				@Override public int initializeExclusive(int r, int c, WasapiSampleFormat f, long b, long p) { return -1; }
				@Override public int initializeSharedLowLatency(int periodFrames) { return S_OK; }
				@Override public int getBufferSize() { return bufferFrames; }
				@Override public long getStreamLatencyHns() { return 30_000L; }
				@Override public int setEventHandle(SessionContext s) { return S_OK; }
				@Override public int getCurrentPadding() { return 0; } // full 6144-frame write
				@Override public RenderClientHandle getRenderClient() {
					return new RenderClientHandle() {
						boolean primed;
						java.nio.ByteBuffer buf;
						@Override public int acquireBuffer(int frames) {
							buf = java.nio.ByteBuffer.allocate(frames * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
							return S_OK;
						}
						@Override public void writeAcquiredStereo(float[] pcm, int frames, WasapiSampleFormat fmt) {
							WasapiSampleConverter.convertStereo(pcm, frames, fmt, buf);
						}
						@Override public int releaseBuffer(int frames, int flags) {
							if (!primed) {
								primed = true;
								return S_OK;
							}
							lastReleasedFrames.set(frames);
							releaseCount.incrementAndGet();
							firstReleaseLatch.countDown();
							return S_OK;
						}
						@Override public void close() { }
					};
				}
				@Override public int start() { return S_OK; }
				@Override public int stop() { return S_OK; }
				@Override public int reset() { return S_OK; }
				@Override public void close() { }
			};
		}
	}

	private static void verifyReplaceInvariants() throws Exception {
		FloatPCM pcmA = rampMonoPcm(32, 1.0f);
		FloatPCM pcmB = constantStereoPcm(32, 0.5f);
		FloatPCM pcmC = constantStereoPcm(32, 0.25f);
		float[] out = new float[8 * 2];

		// 1) Full-mixer atomic reuse on matching (pcm, channel)
		AudioMixer full = new AudioMixer(3, 2);
		long idA = full.put(pcmA, 1, 1.0f, 1.0f, false, AudioBus.KEY);
		long idB = full.put(pcmB, 2, 1.0f, 1.0f, false, AudioBus.KEY);
		long idC = full.put(pcmC, 3, 1.0f, 1.0f, false, AudioBus.KEY);
		check(idA >= 0 && idB >= 0 && idC >= 0, "all 3 slots filled");
		check(full.put(pcmA, 1, 1.0f, 1.0f, false, AudioBus.KEY) == -1L, "put must fail when mixer is full");
		check(getActiveHighWater(full) == 3, "activeHighWater==3 when full");

		// Advance pcmA by 4 frames so we can prove replace resets pos back to 0
		full.mix(out, 4, 1.0f, RATE);
		long replacedId = full.replace(pcmA, 1, 0.5f, 1.0f, false, AudioBus.KEY);
		check(replacedId > idC, "replace must succeed even on a full mixer by reusing matching slot");
		check(getActiveHighWater(full) == 3, "activeHighWater stays 3");
		check(countIdleRetainedPcmSlots(full) == 0, "no idle slot holds pcm after full-mixer replace");

		// First frame of rampMonoPcm is sample 0 = 1.0f * volume(0.5) = 0.5f, plus pcmB(0.5) + pcmC(0.25) = 1.25f
		full.mix(out, 1, 1.0f, RATE);
		check(Math.abs(out[0] - 1.25f) < 1e-6f,
				"replaced full-mixer voice must restart from frame 0 at new volume, got " + out[0]);
		full.close();

		// 2) Duplicate-channel cleanup, lowest-slot reuse, activeHighWater trim, and idle-slot pcm==null
		AudioMixer dup = new AudioMixer(6, 2);
		dup.put(pcmB, 7, 1.0f, 1.0f, true, AudioBus.KEY); // slot 0
		dup.put(pcmC, 9, 1.0f, 1.0f, true, AudioBus.BG);  // slot 1
		dup.put(pcmB, 7, 1.0f, 1.0f, true, AudioBus.KEY); // slot 2 (duplicate pcmB on ch 7)
		dup.put(pcmB, 7, 1.0f, 1.0f, true, AudioBus.KEY); // slot 3 (duplicate pcmB on ch 7)
		check(getActiveHighWater(dup) == 4, "activeHighWater==4 with duplicates");

		long dedupId = dup.replace(pcmB, 7, 0.25f, 1.0f, true, AudioBus.KEY);
		check(dedupId >= 0, "replace duplicate channel succeeds");
		check(getActiveHighWater(dup) == 2,
				"replace must trim activeHighWater after clearing tail duplicates, got " + getActiveHighWater(dup));
		check(countIdleRetainedPcmSlots(dup) == 0,
				"all cleared duplicate idle slots must have pcm==null");
		// Output should equal single pcmB (0.5 * 0.25 = 0.125) + pcmC (0.25) = 0.375
		dup.mix(out, 2, 1.0f, RATE);
		check(Math.abs(out[0] - 0.375f) < 1e-6f,
				"duplicate cleanup must leave exactly one voice active, got " + out[0]);

		// 3) Null and closed handling
		check(dup.replace(null, 7, 1.0f, 1.0f, false, AudioBus.KEY) == -1L, "replace(null) returns -1");
		dup.close();
		check(dup.replace(pcmB, 7, 1.0f, 1.0f, false, AudioBus.KEY) == -1L, "replace after close returns -1");
		check(getActiveHighWater(dup) == 0 && countIdleRetainedPcmSlots(dup) == 0,
				"close clears activeHighWater and all pcm refs");
	}

	private static void verifyConcurrentReplaceZeroSilentGap() throws Exception {
		AudioMixer mixer = new AudioMixer(16, 2);
		FloatPCM tone = constantStereoPcm(4800, 0.5f);
		check(mixer.replace(tone, 5, 1.0f, 1.0f, true, AudioBus.KEY) >= 0, "initial replace succeeds");

		AtomicBoolean running = new AtomicBoolean(true);
		CountDownLatch started = new CountDownLatch(1);
		AtomicReference<Throwable> workerErr = new AtomicReference<>();
		Thread retrigger = new Thread(() -> {
			started.countDown();
			try {
				while (running.get()) {
					long id = mixer.replace(tone, 5, 1.0f, 1.0f, true, AudioBus.KEY);
					if (id < 0) {
						throw new AssertionError("replace returned -1 during concurrent retrigger");
					}
				}
			} catch (Throwable t) {
				workerErr.set(t);
			}
		}, "AudioMixer-replace-stress");
		retrigger.start();
		check(started.await(2, TimeUnit.SECONDS), "retrigger thread started");

		float[] out = new float[128 * 2];
		long silentSamples = 0L;
		long overlapSamples = 0L;
		try {
			for (int block = 0; block < 4000; block++) {
				mixer.mix(out, 128, 1.0f, RATE);
				for (float s : out) {
					if (s == 0.0f) {
						silentSamples++;
					} else if (Math.abs(s - 0.5f) > 1e-6f) {
						overlapSamples++;
					}
				}
			}
		} finally {
			running.set(false);
			retrigger.join(2000);
			mixer.close();
		}
		check(!retrigger.isAlive(), "retrigger thread exited cleanly");
		check(workerErr.get() == null, "retrigger thread failed: " + workerErr.get());
		check(silentSamples == 0L,
				"atomic replace must produce 0 silent samples across concurrent retriggers, got " + silentSamples);
		check(overlapSamples == 0L,
				"atomic replace must produce 0 doubled/corrupt samples across concurrent retriggers, got " + overlapSamples);
	}

	private static void verifyAbstractAudioDriverPlayReplacingAndDriverOverrides() throws Exception {
		// Verify both software-mixer drivers explicitly override playReplacing
		Method paMethod = PortAudioDriver.class.getDeclaredMethod(
				"playReplacing", PCM.class, int.class, float.class, float.class, AudioBus.class);
		Method gdxMethod = GdxAudioDeviceDriver.class.getDeclaredMethod(
				"playReplacing", PCM.class, int.class, float.class, float.class, AudioBus.class);
		check(paMethod != null && gdxMethod != null,
				"PortAudioDriver and GdxAudioDeviceDriver must override playReplacing");

		// Exercise AbstractAudioDriver.play(Note) (full + layered + sliced) and play(judge, fast)
		Path dir = Files.createTempDirectory("parta-play-replacing-");
		try {
			Path chart = dir.resolve("test.bms");
			Files.writeString(chart, "#PLAYER 1\n");
			Path fullWav = dir.resolve("a.wav");
			Path layerWav = dir.resolve("b.wav");
			Path judgeWav = dir.resolve("judge.wav");
			Files.write(fullWav, new byte[] { 1, 2, 3, 4 });
			Files.write(layerWav, new byte[] { 5, 6, 7, 8 });
			Files.write(judgeWav, new byte[] { 9, 10, 11, 12 });

			List<String> events = Collections.synchronizedList(new ArrayList<>());
			RecordingAudioDriver driver = new RecordingAudioDriver(2, events);

			BMSModel model = new BMSModel();
			model.setMode(Mode.BEAT_7K);
			model.setWavList(new String[] { "a.wav", "b.wav" });
			NormalNote mainNote = new NormalNote(0);
			NormalNote layered = new NormalNote(1);
			mainNote.addLayeredNote(layered);
			TimeLine tl = new TimeLine(0.0, 100_000L, 8);
			tl.setNote(0, mainNote);
			model.setAllTimeLine(new TimeLine[] { tl });

			driver.setModel(model, SongResources.local(chart));
			driver.setAdditionalKeySound(0, true, judgeWav.toString());

			events.clear();
			driver.play(mainNote, 0.8f, 0, AudioBus.KEY);
			check(events.equals(List.of(
					"playReplacing:a.wav:128:KEY",
					"stop:a.wav:128",
					"play:a.wav:128:KEY",
					"playReplacing:b.wav:384:KEY",
					"stop:b.wav:384",
					"play:b.wav:384:KEY")),
					"play(Note) with layered note must route through playReplacing: " + events);

			events.clear();
			driver.play(0, true);
			int expectedJudgeChannel = (65536 + 0) * 256;
			check(events.equals(List.of(
					"playReplacing:judge.wav:" + expectedJudgeChannel + ":KEY",
					"stop:judge.wav:" + expectedJudgeChannel,
					"play:judge.wav:" + expectedJudgeChannel + ":KEY")),
					"play(judge, fast) must route through playReplacing: " + events);

			driver.dispose();
		} finally {
			deleteRecursively(dir);
		}
	}

	private static void verifyPreloadGcFlagLifecycleInAbstractAudioDriver() throws Exception {
		Path dir = Files.createTempDirectory("parta-preload-gc-");
		try {
			Path chartA = dir.resolve("songA.bms");
			Path chartB = dir.resolve("songB.bms");
			Files.writeString(chartA, "#PLAYER 1\n");
			Files.writeString(chartB, "#PLAYER 1\n");
			Files.write(dir.resolve("a.wav"), new byte[] { 1, 2, 3, 4 });
			Files.write(dir.resolve("b.wav"), new byte[] { 5, 6, 7, 8 });

			BMSModel modelA = singleWavModel("a.wav");
			BMSModel modelB = singleWavModel("b.wav");

			// maxgen=1 -> items unused across 1 disposeOld cycle get evicted on the next disposeOld()
			RecordingAudioDriver driver = new RecordingAudioDriver(1, new ArrayList<>());
			check(!driver.isPreloadGcNeeded() && !driver.consumePreloadGcNeeded(),
					"fresh driver starts with preloadGcNeeded=false");

			// 1) Initial clean load of song A (0 evictions, 0 orphaned direct buffers) keeps preloadGcNeeded=false
			driver.setModel(modelA, SongResources.local(chartA));
			check(!driver.isPreloadGcNeeded() && !driver.consumePreloadGcNeeded(),
					"clean fresh song decode with 0 evictions must keep preloadGcNeeded=false");

			// 2) Reloading SAME song A (100% cache hit, 0 evictions) leaves preloadGcNeeded=false
			driver.setModel(modelA, SongResources.local(chartA));
			check(!driver.isPreloadGcNeeded() && !driver.consumePreloadGcNeeded(),
					"100% cache-hit reload with 0 evictions must keep preloadGcNeeded=false");

			// 3) Loading song B with maxgen=1 evicts aged a.wav -> sets preloadGcNeeded=true
			driver.setModel(modelB, SongResources.local(chartB));
			check(driver.isPreloadGcNeeded(), "evicting song A on switch to song B must set preloadGcNeeded=true");
			check(driver.consumePreloadGcNeeded(), "consumePreloadGcNeeded returns true once after eviction");
			check(!driver.isPreloadGcNeeded() && !driver.consumePreloadGcNeeded(),
					"cleared after song B eviction consume");

			// 4) Cache eviction ONLY (via disposeOld(), zero new decodes, evicting b.wav) sets preloadGcNeeded=true
			driver.disposeOld();
			check(driver.isPreloadGcNeeded() && driver.consumePreloadGcNeeded(),
					"cache eviction alone must set preloadGcNeeded=true");
			check(!driver.isPreloadGcNeeded(), "flag cleared after eviction consume");

			// 5) Further disposeOld() with nothing left to evict leaves flag false
			driver.disposeOld();
			driver.disposeOld();
			check(!driver.isPreloadGcNeeded(), "no-op disposeOld must keep preloadGcNeeded=false");
			driver.dispose();
		} finally {
			deleteRecursively(dir);
		}
	}

	private static BMSModel singleWavModel(String wavFile) {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		model.setWavList(new String[] { wavFile });
		TimeLine tl = new TimeLine(0.0, 100_000L, 8);
		tl.setNote(0, new NormalNote(0));
		model.setAllTimeLine(new TimeLine[] { tl });
		return model;
	}

	/** Package-bridging factory for play-package tests exercising BMSPlayer.shouldRunPreloadGc. */
	public static AbstractAudioDriver<?> createHeadlessTestDriver(int maxgen) {
		return new RecordingAudioDriver(maxgen, new ArrayList<>());
	}

	private record FakeSound(String name) { }

	private static final class RecordingAudioDriver extends AbstractAudioDriver<FakeSound> {
		private final List<String> events;

		RecordingAudioDriver(int maxgen, List<String> events) {
			super(maxgen);
			this.events = events;
		}

		@Override protected FakeSound getKeySound(Path p) { return new FakeSound(p.getFileName().toString()); }
		@Override protected FakeSound getKeySound(PCM pcm) { return new FakeSound("pcm"); }
		@Override protected void disposeKeySound(FakeSound pcm) { }
		@Override protected void play(FakeSound wav, int channel, float volume, float pitch, AudioBus bus) {
			events.add("play:" + wav.name() + ":" + channel + ":" + bus);
		}
		@Override protected void playReplacing(FakeSound wav, int channel, float volume, float pitch, AudioBus bus) {
			events.add("playReplacing:" + wav.name() + ":" + channel + ":" + bus);
			super.playReplacing(wav, channel, volume, pitch, bus);
		}
		@Override protected void play(AudioElement<FakeSound> id, float volume, boolean loop) { }
		@Override protected void setVolume(AudioElement<FakeSound> id, float volume) { }
		@Override protected boolean isPlaying(FakeSound id) { return false; }
		@Override protected void stop(FakeSound id) { }
		@Override protected void stop(FakeSound id, int channel) {
			events.add("stop:" + id.name() + ":" + channel);
		}
		@Override protected void setVolume(FakeSound id, int channel, float volume) { }
	}

	private static FloatPCM constantStereoPcm(int frames, float value) {
		float[] data = new float[frames * 2];
		Arrays.fill(data, value);
		return new FloatPCM(2, RATE, 0, data.length, data);
	}

	private static FloatPCM rampMonoPcm(int frames, float start) {
		float[] data = new float[frames];
		for (int i = 0; i < frames; i++) {
			data[i] = start + i * 0.1f;
		}
		return new FloatPCM(1, RATE, 0, data.length, data);
	}

	private static float[][] cloneBusBufferRefs(AudioMixer mixer) throws Exception {
		Field f = AudioMixer.class.getDeclaredField("busBuffers");
		f.setAccessible(true);
		float[][] bufs = (float[][]) f.get(mixer);
		return bufs.clone();
	}

	private static int getActiveHighWater(AudioMixer mixer) throws Exception {
		Field f = AudioMixer.class.getDeclaredField("activeHighWater");
		f.setAccessible(true);
		return f.getInt(mixer);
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
			if (posField.getInt(slot) == -1 && pcmField.get(slot) != null) {
				retained++;
			}
		}
		return retained;
	}

	private static com.sun.management.ThreadMXBean threadAllocBean() {
		if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
				&& bean.isThreadAllocatedMemorySupported()
				&& bean.isThreadAllocatedMemoryEnabled()) {
			return bean;
		}
		return null;
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			for (Path p : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
	}
}
