package bms.player.beatoraja.audio;

import bms.model.Note;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Package-local test support for Phase 7G.6 (T779) practice mid-chart BGM &amp; slice resume tests.
 * Exposes package-private {@link PCM} constructors, {@link AudioMixer}, and memory-backed
 * {@link AbstractAudioDriver} subclasses without touching production visibility.
 */
public final class PracticeBgmResumeAudioTestSupport {

    private static final Field WAVMAP_FIELD = field("wavmap");
    private static final Field SLICESOUND_FIELD = field("slicesound");
    private static final Field VOLUME_FIELD = field("volume");
    private static final Field STRETCH_RATE_FIELD = field("timeStretchRate");
    private static final Field RESUMED_VOICES_FIELD = field("resumedVoices");

    private PracticeBgmResumeAudioTestSupport() {}

    private static Field field(String name) {
        try {
            Field f = AbstractAudioDriver.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static BytePCM bytePcm(int channels, int sampleRate, int start, int len, byte[] sample) {
        return new BytePCM(channels, sampleRate, start, len, sample);
    }

    public static ShortPCM shortPcm(int channels, int sampleRate, int start, int len, short[] sample) {
        return new ShortPCM(channels, sampleRate, start, len, sample);
    }

    public static ShortDirectPCM shortDirectPcm(int channels, int sampleRate, int start, int len, ByteBuffer sample) {
        return new ShortDirectPCM(channels, sampleRate, start, len, sample);
    }

    public static FloatPCM floatPcm(int channels, int sampleRate, int start, int len, float[] sample) {
        return new FloatPCM(channels, sampleRate, start, len, sample);
    }

    public static MixerHandle newMixer(int sources, int channels) {
        return new MixerHandle(new AudioMixer(sources, channels));
    }

    public static final class MixerHandle implements AutoCloseable {
        private final AudioMixer mixer;

        private MixerHandle(AudioMixer mixer) {
            this.mixer = mixer;
        }

        public long put(PCM<?> pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) {
            return mixer.put(pcm, channel, volume, pitch, loop, bus);
        }

        public long replace(PCM<?> pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) {
            return mixer.replace(pcm, channel, volume, pitch, loop, bus);
        }

        public void mix(float[] out, int frames, float globalPitch, int sampleRate) {
            mixer.mix(out, frames, globalPitch, sampleRate);
        }

        public boolean isPlaying(PCM<?> pcm) {
            return mixer.isPlaying(pcm);
        }

        public void stop(PCM<?> pcm) {
            mixer.stop(pcm);
        }

        public void stop(PCM<?> pcm, int channel) {
            mixer.stop(pcm, channel);
        }

        public void setVolume(PCM<?> pcm, int channel, float volume) {
            mixer.setVolume(pcm, channel, volume);
        }

        @Override
        public void close() {
            mixer.close();
        }
    }

    public record SliceEntry(Note keyNote, PCM<?> pcm) {}

    public record MixerDispatch(int channel, int start, int len, float volume, float pitch, AudioBus bus, PCM<?> pcm) {}

    public record NormalPlayCall(int wav, long noteStart, long noteDur, float volume, int pitch, AudioBus bus) {}

    public record ResumedPlayCall(int wav, long noteStart, long noteDur, long elapsedMicros,
                                  float volume, int pitch, AudioBus bus, boolean dispatched) {}

    public static final class MemPcmDriver extends AbstractAudioDriver<PCM<?>> implements AutoCloseable {
        private final AudioMixer mix;
        private final int sampleRate;
        public final List<MixerDispatch> mixerDispatches = new CopyOnWriteArrayList<>();
        public final List<NormalPlayCall> normalPlayCalls = new CopyOnWriteArrayList<>();
        public final List<ResumedPlayCall> resumedPlayCalls = new CopyOnWriteArrayList<>();
        public final AtomicInteger durationQueries = new AtomicInteger();
        public volatile Runnable onBeforePlayResumed;
        public volatile boolean failPlayReplacing;

        public MemPcmDriver(int sampleRate, int mixerSources, int channels) {
            super(1);
            this.sampleRate = sampleRate;
            this.channels = channels;
            setSampleRate(sampleRate);
            this.mix = new AudioMixer(mixerSources, channels);
        }

        public void installAssets(PCM<?>[] wavs, SliceEntry[][] slices, float stretchRate) throws Exception {
            @SuppressWarnings("unchecked")
            SliceWav<PCM<?>>[][] table = new SliceWav[slices.length][];
            for (int i = 0; i < slices.length; i++) {
                if (slices[i] == null) {
                    table[i] = new SliceWav[0];
                } else {
                    @SuppressWarnings("unchecked")
                    SliceWav<PCM<?>>[] row = new SliceWav[slices[i].length];
                    for (int j = 0; j < slices[i].length; j++) {
                        row[j] = new SliceWav<>(slices[i][j].keyNote(), slices[i][j].pcm());
                    }
                    table[i] = row;
                }
            }
            WAVMAP_FIELD.set(this, wavs);
            SLICESOUND_FIELD.set(this, table);
            STRETCH_RATE_FIELD.set(this, stretchRate);
        }

        public void setDriverVolume(float volume) throws Exception {
            VOLUME_FIELD.setFloat(this, volume);
        }

        @SuppressWarnings("unchecked")
        public Map<Integer, PCM<?>> resumedVoicesView() throws Exception {
            return (Map<Integer, PCM<?>>) RESUMED_VOICES_FIELD.get(this);
        }

        public void clearLogs() {
            mixerDispatches.clear();
            normalPlayCalls.clear();
            resumedPlayCalls.clear();
            durationQueries.set(0);
        }

        public long playSystemSound(PCM<?> pcm, float volume) {
            return mix.put(pcm, -1, volume, 1f, false, AudioBus.SYSTEM);
        }

        public boolean isMixerPlaying(PCM<?> pcm) {
            return mix.isPlaying(pcm);
        }

        public void mixBlock(float[] out, int frames, float globalPitch) {
            mix.mix(out, frames, globalPitch, sampleRate);
        }

        public float mixFirstSample(float globalPitch) {
            float[] buf = new float[Math.max(4, channels)];
            mix.mix(buf, buf.length / channels, globalPitch, sampleRate);
            return buf[0];
        }

        @Override
        public long getNoteDurationMicros(Note n) {
            durationQueries.incrementAndGet();
            return super.getNoteDurationMicros(n);
        }

        @Override
        public void play(Note n, float volume, int pitch, AudioBus bus) {
            if (n != null) {
                normalPlayCalls.add(new NormalPlayCall(
                        n.getWav(), n.getMicroStarttime(), n.getMicroDuration(), volume, pitch, bus));
            }
            super.play(n, volume, pitch, bus);
        }

        @Override
        public boolean playResumed(Note n, float volume, int pitch, AudioBus bus, long elapsedMicros) {
            Runnable hook = onBeforePlayResumed;
            if (hook != null) {
                hook.run();
            }
            boolean ok = super.playResumed(n, volume, pitch, bus, elapsedMicros);
            if (n != null) {
                resumedPlayCalls.add(new ResumedPlayCall(
                        n.getWav(), n.getMicroStarttime(), n.getMicroDuration(), elapsedMicros, volume, pitch, bus, ok));
            }
            return ok;
        }

        @Override
        protected PCM<?> getKeySound(Path p) {
            throw new AssertionError("No disk/device reads expected in headless test: " + p);
        }

        @Override
        protected PCM<?> getKeySound(PCM pcm) {
            return pcm;
        }

        @Override
        protected void disposeKeySound(PCM<?> pcm) {}

        @Override
        protected void play(PCM<?> wav, int channel, float volume, float pitch, AudioBus bus) {
            playReplacing(wav, channel, volume, pitch, bus);
        }

        @Override
        protected void playReplacing(PCM<?> wav, int channel, float volume, float pitch, AudioBus bus) {
            if (failPlayReplacing) {
                throw new IllegalStateException("Simulated playReplacing failure on channel=" + channel);
            }
            mixerDispatches.add(new MixerDispatch(channel, wav.start, wav.len, volume, pitch, bus, wav));
            if (mix.replace(wav, channel, volume, pitch, false, bus) < 0) {
                throw new AssertionError("AudioMixer out of slots for channel=" + channel);
            }
        }

        @Override
        protected void play(AudioElement<PCM<?>> id, float volume, boolean loop) {}

        @Override
        protected void setVolume(AudioElement<PCM<?>> id, float volume) {}

        @Override
        protected boolean isPlaying(PCM<?> id) {
            return mix.isPlaying(id);
        }

        @Override
        protected void stop(PCM<?> id) {
            mix.stop(id);
        }

        @Override
        protected void stop(PCM<?> id, int channel) {
            mix.stop(id, channel);
        }

        @Override
        protected void setVolume(PCM<?> id, int channel, float volume) {
            mix.setVolume(id, channel, volume);
        }

        @Override
        public void close() {
            dispose();
            mix.close();
        }
    }

    public static final class NonPcmDriver extends AbstractAudioDriver<Object> {
        public final AtomicInteger playReplacingCalls = new AtomicInteger();

        public NonPcmDriver() {
            super(1);
        }

        public void installOpaqueAssets(Object[] wavs, Note sliceKey, Object sliceAsset, int sliceWavId) throws Exception {
            @SuppressWarnings("unchecked")
            SliceWav<Object>[][] table = new SliceWav[wavs.length][];
            for (int i = 0; i < table.length; i++) {
                table[i] = new SliceWav[0];
            }
            if (sliceKey != null && sliceWavId >= 0 && sliceWavId < table.length) {
                @SuppressWarnings("unchecked")
                SliceWav<Object>[] row = new SliceWav[]{new SliceWav<>(sliceKey, sliceAsset)};
                table[sliceWavId] = row;
            }
            WAVMAP_FIELD.set(this, wavs);
            SLICESOUND_FIELD.set(this, table);
        }

        @Override
        protected Object getKeySound(Path p) { return null; }

        @Override
        protected Object getKeySound(PCM pcm) { return new Object(); }

        @Override
        protected void disposeKeySound(Object pcm) {}

        @Override
        protected void play(Object wav, int channel, float volume, float pitch, AudioBus bus) {
            playReplacingCalls.incrementAndGet();
        }

        @Override
        protected void playReplacing(Object wav, int channel, float volume, float pitch, AudioBus bus) {
            playReplacingCalls.incrementAndGet();
        }

        @Override
        protected void play(AudioElement<Object> id, float volume, boolean loop) {}

        @Override
        protected void setVolume(AudioElement<Object> id, float volume) {}

        @Override
        protected boolean isPlaying(Object id) { return false; }

        @Override
        protected void stop(Object id) {}

        @Override
        protected void stop(Object id, int channel) {}

        @Override
        protected void setVolume(Object id, int channel, float volume) {}
    }
}
