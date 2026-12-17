package bms.player.beatoraja.audio;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Verifies multi-channel WSOLA {@link TimeStretchProcessor} invariants across PCM formats,
 * invalid/boundary rates, stereo channel isolation, short-sound survival, and low allocation.
 */
public final class Phase4BTimeStretchTest {
    private static final int HZ = 44100;

    public static void main(String[] args) throws Exception {
        var empty = new FloatPCM(2, HZ, 0, 0, new float[0]);
        var subFrame = new FloatPCM(2, HZ, 0, 1, new float[]{0.25f});
        check(TimeStretchProcessor.stretch(null, 1.2f) == null, "null");
        check(TimeStretchProcessor.stretch(empty, .8f) == empty, "empty");
        check(TimeStretchProcessor.stretch(subFrame, .8f) == subFrame, "sub-frame");

        for (int channels : new int[]{1, 2}) {
            float[] samples = signal(HZ * channels + 8, channels);
            var source = new FloatPCM(channels, HZ, 4, samples.length - 8, samples);
            for (float f : new float[]{0, -1, 1, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MIN_VALUE}) {
                check(TimeStretchProcessor.stretch(source, f) == source, "invalid/identity " + f);
            }
            float[] trimmed = Arrays.copyOfRange(samples, 4, samples.length - 4);
            var directSource = new FloatPCM(channels, HZ, 0, trimmed.length, trimmed);
            for (float f : new float[]{.8f, 1.25f, 1.7f}) {
                FloatPCM fromSliced = (FloatPCM) TimeStretchProcessor.stretch(source, f);
                FloatPCM fromZeroStart = (FloatPCM) TimeStretchProcessor.stretch(directSource, f);
                check(fromSliced != source && fromSliced.sampleRate == HZ && fromSliced.channels == channels
                        && fromSliced.start == 0 && fromSliced.len == fromSliced.sample.length
                        && fromSliced.len % channels == 0, "metadata ch=" + channels + " rate=" + f);
                check(Arrays.equals(fromSliced.sample, fromZeroStart.sample),
                        "sliced start offset parity ch=" + channels + " rate=" + f);
                double expectedSeconds = (trimmed.length / (double) channels) / HZ / f;
                double actualSeconds = (fromSliced.len / (double) channels) / HZ;
                check(Math.abs(actualSeconds - expectedSeconds) <= Math.max(0.05, expectedSeconds * 0.05),
                        "duration mismatch ch=" + channels + " rate=" + f + " actual=" + actualSeconds + " expected=" + expectedSeconds);
                if (channels == 2) {
                    // signal() puts tone on L only for stereo: R must stay near zero (no L/R channel bleed).
                    double rmsL = channelRms(fromSliced, 0);
                    double rmsR = channelRms(fromSliced, 1);
                    check(rmsL > 0.2 && rmsR < rmsL * 0.01,
                            "stereo channel bleed at rate=" + f + " L=" + rmsL + " R=" + rmsR);
                }
            }
        }

        // Cross-format PCM conversion parity (ShortPCM, ShortDirectPCM, BytePCM == normalized FloatPCM).
        short[] shorts = new short[22054];
        byte[] bytes = new byte[shorts.length];
        var direct = ByteBuffer.allocateDirect(2 * shorts.length).order(ByteOrder.LITTLE_ENDIAN);
        float[] shortsRef = new float[shorts.length - 4], bytesRef = new float[shorts.length - 4];
        for (int i = 0; i < shorts.length; i++) {
            shorts[i] = (short) (i * 721);
            direct.putShort(i * 2, shorts[i]);
            bytes[i] = (byte) i;
        }
        for (int i = 0; i < shortsRef.length; i++) {
            shortsRef[i] = shorts[i + 2] / (float) Short.MAX_VALUE;
            bytesRef[i] = bytes[i + 2] / 128f;
        }
        compareParity(new ShortPCM(2, HZ, 2, shortsRef.length, shorts),
                new FloatPCM(2, HZ, 0, shortsRef.length, shortsRef), .85f, "ShortPCM");
        compareParity(new ShortDirectPCM(2, HZ, 2, shortsRef.length, direct),
                new FloatPCM(2, HZ, 0, shortsRef.length, shortsRef), .85f, "ShortDirectPCM");
        compareParity(new BytePCM(2, HZ, 2, bytesRef.length, bytes),
                new FloatPCM(2, HZ, 0, bytesRef.length, bytesRef), .85f, "BytePCM");

        measure(args.length == 0 ? 2 : Integer.parseInt(args[0]));
        System.out.println("Phase4BTimeStretchTest passed");
    }

    private static float[] signal(int count, int channels) {
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) {
            if (channels == 2 && (i % 2) == 1) {
                samples[i] = 0f;
            } else {
                samples[i] = (float) (0.5 * Math.sin(i * .031));
            }
        }
        return samples;
    }

    private static void compareParity(PCM<?> input, FloatPCM floatRef, float rate, String label) {
        FloatPCM expected = (FloatPCM) TimeStretchProcessor.stretch(floatRef, rate);
        FloatPCM actual = (FloatPCM) TimeStretchProcessor.stretch(input, rate);
        check(actual != input && actual.sampleRate == HZ && actual.channels == input.channels
                && actual.start == 0 && actual.len == expected.len && actual.sample.length == actual.len,
                label + " metadata");
        for (int i = 0; i < expected.len; i++) {
            if (Float.floatToRawIntBits(expected.sample[i]) != Float.floatToRawIntBits(actual.sample[i])) {
                throw new AssertionError(label + " sample mismatch at " + i + " rate=" + rate);
            }
        }
    }

    private static double channelRms(FloatPCM pcm, int channel) {
        double sum = 0;
        int n = 0;
        for (int i = pcm.start + channel; i < pcm.start + pcm.len; i += pcm.channels, n++) {
            double v = pcm.sample[i];
            check(Double.isFinite(v), "non-finite sample");
            sum += v * v;
        }
        return Math.sqrt(sum / Math.max(1, n));
    }

    private static void measure(int seconds) {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemoryEnabled()) return;
        float[] input = signal(HZ * 2 * seconds, 2);
        FloatPCM source = new FloatPCM(2, HZ, 0, input.length, input);
        long thread = Thread.currentThread().getId();
        long start = bean.getThreadAllocatedBytes(thread);
        var result = (FloatPCM) TimeStretchProcessor.stretch(source, .8f);
        long end = bean.getThreadAllocatedBytes(thread);
        long allocatedBytes = end - start;
        // 2s stereo @ 0.8x = ~2.5s = 220k floats (~0.88 MB). Primitive WSOLA must stay far below boxed (~20+ MB).
        long budgetBytes = Math.max(8L * 1024 * 1024, (long) result.len * 4L * 8L);
        check(allocatedBytes < budgetBytes,
                "WSOLA allocation exceeded budget: " + allocatedBytes + " >= " + budgetBytes);
        System.out.printf("WSOLA %ds samples=%d alloc=%.2f MiB%n",
                seconds, result.len, allocatedBytes / 1048576d);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
