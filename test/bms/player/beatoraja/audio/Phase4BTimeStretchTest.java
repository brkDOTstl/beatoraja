package bms.player.beatoraja.audio;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import be.tarsos.dsp.AudioEvent;
import be.tarsos.dsp.AudioProcessor;
import be.tarsos.dsp.WaveformSimilarityBasedOverlapAdd;
import be.tarsos.dsp.io.jvm.AudioDispatcherFactory;

/** The previous boxed collector is an independent oracle for the new bulk-copy path. */
public final class Phase4BTimeStretchTest {
    private static final int HZ = 44100;

    public static void main(String[] args) throws Exception {
        var empty = new FloatPCM(2, HZ, 0, 0, new float[0]);
        check(TimeStretchProcessor.stretch(null, 1.2f) == null, "null");
        check(TimeStretchProcessor.stretch(empty, .8f) == empty, "empty");
        for (int channels : new int[]{1, 2}) {
            float[] samples = signal(HZ * channels + 8);
            var source = new FloatPCM(channels, HZ, 4, samples.length - 8, samples);
            for (float f : new float[]{0, -1, 1, Float.NaN, Float.POSITIVE_INFINITY, Float.MIN_VALUE}) {
                check(TimeStretchProcessor.stretch(source, f) == source, "invalid/identity " + f);
            }
            for (float f : new float[]{.8f, 1.25f, 1.7f}) {
                compare(source, Arrays.copyOfRange(samples, 4, samples.length - 4), f);
            }
        }

        short[] shorts = new short[22054];
        byte[] bytes = new byte[shorts.length];
        var direct = ByteBuffer.allocateDirect(2 * shorts.length).order(ByteOrder.LITTLE_ENDIAN);
        float[] shortsRef = new float[shorts.length-4], bytesRef = new float[shorts.length-4];
        for (int i = 0; i < shorts.length; i++) {
            shorts[i] = (short)(i * 721);
            direct.putShort(i * 2, shorts[i]);
            bytes[i] = (byte) i;
        }
        for (int i = 0; i < shortsRef.length; i++) {
            shortsRef[i] = shorts[i+2] / (float)Short.MAX_VALUE;
            bytesRef[i] = bytes[i+2] / 128f;
        }
        compare(new ShortPCM(2, HZ, 2, shortsRef.length, shorts), shortsRef, .85f);
        compare(new ShortDirectPCM(2, HZ, 2, shortsRef.length, direct), shortsRef, .85f);
        compare(new BytePCM(2, HZ, 2, bytesRef.length, bytes), bytesRef, .85f);
        measure(args.length == 0 ? 2 : Integer.parseInt(args[0]));
        System.out.println("Phase4BTimeStretchTest passed");
    }

    private static float[] signal(int count) {
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) samples[i] = (float)Math.sin(i * .031);
        return samples;
    }

    private static void compare(PCM<?> input, float[] samples, float rate) throws Exception {
        float[] oracle = reference(samples, input.channels, rate);
        FloatPCM actual = (FloatPCM) TimeStretchProcessor.stretch(input, rate);
        check(actual != input && actual.sampleRate == HZ && actual.channels == input.channels
                && actual.start == 0 && actual.len == oracle.length && actual.sample.length == actual.len, "metadata");
        for (int i = 0; i < oracle.length; i++) {
            if (Float.floatToRawIntBits(oracle[i]) != Float.floatToRawIntBits(actual.sample[i])) {
                throw new AssertionError("sample mismatch at " + i + " rate=" + rate);
            }
        }
    }

    private static float[] reference(float[] input, int channels, float rate) throws Exception {
        float[] samples = input.clone();
        var wsola = new WaveformSimilarityBasedOverlapAdd(
                WaveformSimilarityBasedOverlapAdd.Parameters.musicDefaults(rate, HZ));
        var dispatcher = AudioDispatcherFactory.fromFloatArray(samples, HZ, wsola.getInputBufferSize(), wsola.getOverlap());
        dispatcher.addAudioProcessor(wsola);
        var boxed = new ArrayList<Float>((int)(samples.length / rate) + 1024);
        dispatcher.addAudioProcessor(new AudioProcessor() {
            public boolean process(AudioEvent e) {
                for (float v : e.getFloatBuffer()) boxed.add(v);
                return true;
            }
            public void processingFinished() {}
        });
        dispatcher.run();
        float[] result = new float[boxed.size()];
        for (int i = 0; i < result.length; i++) result[i] = boxed.get(i);
        return Arrays.copyOf(result, result.length / channels * channels);
    }

    private static void measure(int seconds) throws Exception {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemoryEnabled()) return;
        float[] input = signal(HZ * 2 * seconds);
        FloatPCM source = new FloatPCM(2, HZ, 0, input.length, input);
        long thread = Thread.currentThread().getId();
        long start = bean.getThreadAllocatedBytes(thread);
        float[] old = reference(input, 2, .8f);
        long middle = bean.getThreadAllocatedBytes(thread);
        var result = (FloatPCM)TimeStretchProcessor.stretch(source, .8f);
        long end = bean.getThreadAllocatedBytes(thread);
        check(Arrays.equals(old, result.sample), "benchmark output");
        check(end - middle < middle - start, "primitive collector did not reduce allocation");
        System.out.printf("WSOLA %ds samples=%d boxed=%.2f MiB bulk=%.2f MiB%n",
                seconds, result.len, (middle - start) / 1048576d, (end - middle) / 1048576d);
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
