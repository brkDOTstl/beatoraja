package bms.player.beatoraja.audio;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.player.beatoraja.audio.PortAudioAsioDiagnostics.BufferSizes;

/** No audio devices. Compare against a scalar voice clock, including exact float operation order. */
public final class Phase3BAudioMixerAndAsioTest {
    private static final int RATE = 48000;

    public static void main(String[] args) throws Exception {
        for (int format = 0; format < 4; format++) {
            for (int src : new int[]{1, 2, 4}) for (int dst : new int[]{1, 2}) {
                checkVoice(pcm(format, src, 384 * src), dst, false);
                checkVoice(pcm(format, src, 7 * src + src - 1), dst, true);
                checkVoice(pcm(format, src, 2501 * src), dst, false);
                if (src > 1) checkVoice(pcm(format, src, src - 1), dst, false);
            }
        }
        unknownPcm();
        busTransitions();
        slotOrderAndRelease();
        effectTail();
        asio();
        allocations();
        System.out.println("Phase3BAudioMixerAndAsioTest passed");
    }

    private static PCM<?> pcm(int format, int channels, int length) {
        int start = 3 * channels;
        int size = start + length + 8;
        float[] f = new float[size];
        short[] s = new short[size];
        byte[] b = new byte[size];
        ByteBuffer direct = ByteBuffer.allocateDirect(2 * size).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < size; i++) {
            s[i] = (short) (i * 6593 - 32768);
            f[i] = s[i] / 31234f;
            b[i] = (byte)(i * 103);
            direct.putShort(2 * i, s[i]);
        }
        return switch (format) {
            case 0 -> new ShortDirectPCM(channels, RATE, start, length, direct);
            case 1 -> new ShortPCM(channels, RATE, start, length, s);
            case 2 -> new FloatPCM(channels, RATE, start, length, f);
            default -> new BytePCM(channels, RATE, start, length, b);
        };
    }

    private static float sample(PCM<?> p, int i, float volume) {
        int k = p.start + i;
        if (p instanceof FloatPCM f) return f.sample[k] * volume;
        if (p instanceof BytePCM b) return ((float)b.sample[k]) * volume / 128f;
        if (p instanceof ShortPCM s) return ((float)s.sample[k]) * volume / Short.MAX_VALUE;
        if (p instanceof ShortDirectPCM d) return ((float)d.sample.getShort(2*k)) * volume / Short.MAX_VALUE;
        return 0;
    }

    private static void checkVoice(PCM<?> pcm, int channels, boolean loop) {
        var mixer = new AudioMixer(3, channels);
        float volume = 0.673221f;
        check(mixer.put(pcm, 13, volume, 1f, loop, AudioBus.KEY) == 0, "voice");
        int position = 0;
        float phase = 0;
        int[] sizes = {384, 127, 384, 1, 63, 512, 384, 384, 384, 128, 384, 128, 384};
        float[] pitches = {1f, 1.15f, 1f, .5f, 1f, 1.25f, 1f, 1f, 1f, Math.nextDown(1f), .85f, 0f, 1f};
        for (int block = 0; block < sizes.length; block++) {
            int frames = sizes[block];
            float[] out = new float[frames * channels + 1];
            Arrays.fill(out, 7f);
            mixer.mix(out, frames, pitches[block], RATE);
            for (int frame = 0; frame < frames; frame++) {
                for (int c = 0; c < channels; c++) {
                    float expected = 0f;
                    if (position != -1) expected += sample(pcm, position + (pcm.channels > 1 ? c : 0), volume);
                    same(out[frame * channels + c], expected);
                }
                if (position != -1) {
                    phase += pitches[block];
                    int inc = (int)phase;
                    if (inc > 0) {
                        position += pcm.channels * inc;
                        phase -= (float)inc;
                    }
                    if (position + pcm.channels - 1 >= pcm.len) position = loop ? 0 : -1;
                }
            }
            same(out[frames * channels], 7f);
            check(mixer.isPlaying(pcm) == (position != -1), "tail and recycling");
        }
        mixer.close();
    }

    private static void unknownPcm() {
        PCM<Object> silent = new PCM<>(1, RATE, 0, 3, new Object()) {
            public PCM<Object> changeSampleRate(int value) { return this; }
            public PCM<Object> changeFrequency(float value) { return this; }
            public PCM<Object> changeChannels(int value) { return this; }
            public PCM<Object> slice(long a, long b) { return this; }
            public boolean validate() { return true; }
        };
        checkVoice(silent, 2, false);
        checkVoice(silent, 1, true);
    }

    private static void busTransitions() {
        var mixer = new AudioMixer(8, 2);
        float[] values = {1e8f, -1e8f, .125f};
        float[] out = new float[768];
        var pcm = new FloatPCM(1, RATE, 0, 1, new float[]{1f});
        for (int mask : new int[]{7, 0, 4, 3, 0, 2, 1, 6, 5, 7, 0}) {
            mixer.stop(pcm);
            float expected = 0f;
            for (int bus = 0; bus < 3; bus++) if ((mask & (1 << bus)) != 0) {
                mixer.put(pcm, bus, values[bus], 1f, true, AudioBus.VALUES[bus]);
                expected += values[bus];
            }
            int frames = mask == 0 ? 128 : 384;
            Arrays.fill(out, 3f);
            mixer.mix(out, frames, 1f, RATE);
            for (int i = 0; i < out.length; i++) same(out[i], i < frames * 2 ? expected : 3f);
        }
    }

    private static void slotOrderAndRelease() throws Exception {
        var high = AudioMixer.class.getDeclaredField("activeHighWater");
        high.setAccessible(true);
        var m = new AudioMixer(3, 1);
        var one = new FloatPCM(1, RATE, 0, 1, new float[]{1f});
        float[] out = new float[1];
        m.put(one, 0, 1e8f, 1f, true, null);
        long previous = m.put(one, 1, 2f, 1f, true, null);
        m.put(one, 2, .125f, 1f, true, null);
        check(high.getInt(m) == 3 && m.put(one, 3, 2f, 1f, true, null) == -1, "full");
        m.stop(one, 1);
        check(high.getInt(m) == 3, "middle hole");
        m.put(one, 1, -1e8f, 1f, true, null);
        m.setVolume(previous, 0f);
        m.mix(out, 1, 1f);
        same(out[0], .125f);
        m.stop(one, 2);
        check(high.getInt(m) == 2, "trim stopped tail");
        m.setVolume(one, 1, 0f);
        m.mix(out, 1, 1f);
        same(out[0], 1e8f);
        m.stop(one);
        check(high.getInt(m) == 0, "stop all");
        m.put(one, 0, 1f, 1f, false, AudioBus.BG);
        m.mix(out, 1, 1f);
        check(high.getInt(m) == 0, "natural release");
        m.put(one, 1, 1f, 1f, true, AudioBus.BG);
        m.close();
        check(high.getInt(m) == 0 && m.put(one, 2, 1f, 1f, true, null) == -1, "closed");
    }

    private static void effectTail() {
        var idle = new EffectSlot(2);
        idle.update(EffectSettings.of(null, null, new int[]{EffectTarget.BGM.ordinal()}, null), 0, RATE);
        idle.update(EffectSettings.NONE, 0, RATE);
        check(idle.getTarget() == EffectTarget.MASTER, "disabled target reset");
        var mixer = new AudioMixer(2, 2);
        mixer.setEffects(EffectSettings.of(new boolean[]{true}, new int[]{EffectType.DELAY.ordinal()},
                new int[]{EffectTarget.BGM.ordinal()}, new int[]{0, 0}));
        float[] out = new float[768];
        for (int n = 0; n < 4; n++) mixer.mix(out, 384, 1f, RATE);
        var impulse = new FloatPCM(1, RATE, 0, 1, new float[]{.25f});
        mixer.put(impulse, 0, 1f, 1f, false, AudioBus.BG);
        mixer.mix(out, 384, 1f, RATE);
        check(!mixer.isPlaying(impulse), "dry voice finished");
        mixer.mix(out, 128, 1f, RATE);
        check(out[(480-384)*2] > 0, "10ms echo must survive a silent bus");
        mixer.mix(out, 384, 1f, RATE);
        for (float value : out) same(value, 0f);
        mixer.setEffects(EffectSettings.NONE);
        for (int i = 0; i < 5; i++) mixer.mix(out, 384, 1f, 44100);
        for (float value : out) same(value, 0f);
    }

    private static void asio() {
        var messages = new ArrayList<String>();
        var handler = new Handler() {
            public void publish(LogRecord r) { messages.add(r.getMessage()); }
            public void flush() {}
            public void close() {}
        };
        Logger.getGlobal().addHandler(handler);
        try {
            adjust(null, 384, 384, messages);
            adjust(new BufferSizes(0, 256, 64, -1), 384, 384, messages);
            adjust(new BufferSizes(-7, 256, 64, 0), 384, 384, messages);
            adjust(new BufferSizes(64, 1024, 192, 0), 384, 192, messages);
            adjust(new BufferSizes(128, 128, 0, 0), 500, 128, messages);
            adjust(new BufferSizes(64, 1024, 2048, 0), 384, 384, messages);
            adjust(new BufferSizes(64, 32, 0, 16), 384, 384, messages);
            var steps = new BufferSizes(64, 490, 128, 48);
            adjust(steps, 23, 64, messages);
            adjust(steps, 65, 112, messages);
            adjust(steps, 208, 208, messages);
            adjust(steps, 480, 448, messages);
            adjust(steps, 1000, 448, messages);
            var powers = new BufferSizes(64, 1000, 256, -1);
            adjust(powers, 384, 512, messages);
            adjust(powers, 128, 128, messages);
            adjust(powers, 991, 512, messages);
            adjust(powers, 1024, 512, messages);
            adjust(new BufferSizes(96, 512, 192, -1), 200, 384, messages);
            adjust(new BufferSizes(64, 0, 0, -1), Integer.MAX_VALUE, 1 << 30, messages);
            adjust(new BufferSizes(65, Integer.MAX_VALUE, 0, Integer.MAX_VALUE), 100, 65, messages);
        } finally {
            Logger.getGlobal().removeHandler(handler);
        }
    }

    private static void adjust(BufferSizes sizes, int request, int expected, List<String> log) {
        log.clear();
        int actual = PortAudioDriver.adjustAsioBufferSize(3, request, sizes);
        check(actual == expected, "ASIO " + sizes + " request " + request + " got " + actual);
        if (actual == request) check(log.isEmpty(), "unchanged frame count logged");
        else check(log.size() == 1 && log.get(0).contains("requestedFrames=" + request)
                && log.get(0).contains("effectiveFrames=" + actual) && log.get(0).contains("reason="), "adjustment log");
    }

    private static void allocations() {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemoryEnabled()) return;
        var mixer = new AudioMixer(128, 2);
        for (int i = 0; i < 8; i++) mixer.put(pcm(i % 4, 2, 3072), i, .125f, 1f, true, AudioBus.VALUES[i % 3]);
        float[] out = new float[768];
        long id = Thread.currentThread().getId();
        for (int i = 0; i < 3000; i++) mixer.mix(out, 384, (i & 1) == 0 ? 1f : .8f, RATE);
        long start = bean.getThreadAllocatedBytes(id);
        for (int i = 0; i < 3000; i++) mixer.mix(out, 384, (i & 1) == 0 ? 1f : .8f, RATE);
        long bytes = bean.getThreadAllocatedBytes(id) - start;
        check(bytes == 0, "steady mixer allocated " + bytes);
        System.out.println("steady mix: 3000 blocks allocated " + bytes + " B");
    }

    private static void same(float actual, float expected) {
        if (Float.floatToRawIntBits(actual) != Float.floatToRawIntBits(expected))
            throw new AssertionError(actual + " != " + expected);
    }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
