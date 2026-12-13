package bms.player.beatoraja.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Zero-allocation stereo float[] -> WASAPI render buffer sample converter and WAVEFORMATEX /
 * WAVEFORMATEXTENSIBLE descriptor helpers.
 */
public final class WasapiSampleConverter {
    public static final int WAVE_FORMAT_PCM = 0x0001;
    public static final int WAVE_FORMAT_IEEE_FLOAT = 0x0003;
    public static final int WAVE_FORMAT_EXTENSIBLE = 0xFFFE;
    public static final int SPEAKER_STEREO_MASK = 0x00000003; // SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT
    public static final int WAVEFORMATEXTENSIBLE_SIZE = 40;

    // KSDATAFORMAT_SUBTYPE_PCM = {00000001-0000-0010-8000-00aa00389b71}
    static final byte[] SUBTYPE_PCM = {
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        (byte) 0x80, 0x00, 0x00, (byte) 0xAA, 0x00, 0x38, (byte) 0x9B, 0x71
    };

    // KSDATAFORMAT_SUBTYPE_IEEE_FLOAT = {00000003-0000-0010-8000-00aa00389b71}
    static final byte[] SUBTYPE_IEEE_FLOAT = {
        0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        (byte) 0x80, 0x00, 0x00, (byte) 0xAA, 0x00, 0x38, (byte) 0x9B, 0x71
    };

    public record ParsedFormat(int channels, int sampleRate, int channelMask, WasapiSampleFormat sampleFormat) { }

    private WasapiSampleConverter() { }

    /**
     * Sanitizes a mixed float sample for output: NaN becomes 0, +Infinity / >1 clamps to +1,
     * -Infinity / <-1 clamps to -1, preventing integer wraparound pops.
     */
    public static float sanitizeSample(float sample) {
        if (Float.isNaN(sample)) return 0f;
        if (sample > 1f) return 1f;
        if (sample < -1f) return -1f;
        return sample;
    }

    /**
     * Converts interleaved stereo float samples into a WASAPI render ByteBuffer (little-endian)
     * without allocating. Validates source and destination bounds before writing.
     */
    public static void convertStereo(float[] interleavedStereo, int frames,
            WasapiSampleFormat format, ByteBuffer dst) {
        if (frames < 0) throw new IllegalArgumentException("Negative frames: " + frames);
        if (format == null) throw new IllegalArgumentException("format");
        if (frames == 0) return;

        int samples = frames * 2;
        if (interleavedStereo == null || interleavedStereo.length < samples) {
            throw new IllegalArgumentException("Source buffer too small: need " + samples);
        }
        int requiredBytes = frames * format.bytesPerFrame(2);
        if (dst == null || dst.remaining() < requiredBytes) {
            throw new IllegalArgumentException("Destination buffer too small: need " + requiredBytes
                    + ", remaining=" + (dst == null ? 0 : dst.remaining()));
        }

        dst.order(ByteOrder.LITTLE_ENDIAN);
        int pos = dst.position();
        switch (format) {
            case FLOAT32 -> {
                for (int i = 0; i < samples; i++) {
                    dst.putFloat(pos, sanitizeSample(interleavedStereo[i]));
                    pos += 4;
                }
            }
            case PCM16 -> {
                for (int i = 0; i < samples; i++) {
                    dst.putShort(pos, toSigned16(sanitizeSample(interleavedStereo[i])));
                    pos += 2;
                }
            }
            case PCM24_PACKED -> {
                for (int i = 0; i < samples; i++) {
                    int v = toSigned24(sanitizeSample(interleavedStereo[i]));
                    dst.put(pos, (byte) v);
                    dst.put(pos + 1, (byte) (v >>> 8));
                    dst.put(pos + 2, (byte) (v >>> 16));
                    pos += 3;
                }
            }
            case PCM24_IN_32 -> {
                for (int i = 0; i < samples; i++) {
                    int v = toSigned24(sanitizeSample(interleavedStereo[i]));
                    // Windows WAVEFORMATEXTENSIBLE (32-bit container, 24 valid bits) is MSB-aligned:
                    // valid 24-bit signed sample occupies bits [31..8], LSB [7..0] is 0.
                    dst.putInt(pos, v << 8);
                    pos += 4;
                }
            }
            case PCM32 -> {
                for (int i = 0; i < samples; i++) {
                    dst.putInt(pos, toSigned32(sanitizeSample(interleavedStereo[i])));
                    pos += 4;
                }
            }
        }
        dst.position(pos);
    }

    static short toSigned16(float clamped) {
        int v = clamped < 0f ? (int) Math.round(clamped * 32768.0) : (int) Math.round(clamped * 32767.0);
        if (v > 32767) return 32767;
        if (v < -32768) return -32768;
        return (short) v;
    }

    static int toSigned24(float clamped) {
        int v = clamped < 0f ? (int) Math.round(clamped * 8388608.0) : (int) Math.round(clamped * 8388607.0);
        if (v > 8388607) return 8388607;
        if (v < -8388608) return -8388608;
        return v;
    }

    static int toSigned32(float clamped) {
        long v = clamped < 0f ? Math.round(clamped * 2147483648.0) : Math.round(clamped * 2147483647.0);
        if (v > 2147483647L) return 2147483647;
        if (v < -2147483648L) return -2147483648;
        return (int) v;
    }

    /** Writes a 40-byte stereo WAVEFORMATEXTENSIBLE struct into dst (starting at offset 0). */
    public static void writeWaveFormatExtensible(ByteBuffer dst, int sampleRate, int channels,
            WasapiSampleFormat format) {
        if (dst.capacity() < WAVEFORMATEXTENSIBLE_SIZE) {
            throw new IllegalArgumentException("Buffer too small for WAVEFORMATEXTENSIBLE");
        }
        dst.order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < WAVEFORMATEXTENSIBLE_SIZE; i++) dst.put(i, (byte) 0);
        int blockAlign = channels * format.bytesPerSample;
        int avgBytesPerSec = sampleRate * blockAlign;
        int channelMask = channels == 2 ? SPEAKER_STEREO_MASK : (channels == 1 ? 0x4 : 0);

        dst.putShort(0, (short) WAVE_FORMAT_EXTENSIBLE);
        dst.putShort(2, (short) channels);
        dst.putInt(4, sampleRate);
        dst.putInt(8, avgBytesPerSec);
        dst.putShort(12, (short) blockAlign);
        dst.putShort(14, (short) format.containerBits);
        dst.putShort(16, (short) 22); // cbSize
        dst.putShort(18, (short) format.validBits);
        dst.putInt(20, channelMask);
        byte[] subtype = format.floatingPoint ? SUBTYPE_IEEE_FLOAT : SUBTYPE_PCM;
        for (int i = 0; i < 16; i++) {
            dst.put(24 + i, subtype[i]);
        }
    }

    /**
     * Parses and validates a Windows WAVEFORMATEX / WAVEFORMATEXTENSIBLE returned by
     * IAudioClient::GetMixFormat(). Accepts ONLY stereo (2-channel) layouts compatible with
     * beatoraja's stereo AudioMixer (channel mask 0 or SPEAKER_STEREO_MASK) and one of the 5
     * supported WasapiSampleFormat representations; returns null otherwise so caller falls back.
     */
    public static ParsedFormat parseStereoWaveFormat(ByteBuffer wfx) {
        if (wfx == null || wfx.capacity() < 18) return null;
        wfx.order(ByteOrder.LITTLE_ENDIAN);
        int formatTag = wfx.getShort(0) & 0xFFFF;
        int channels = wfx.getShort(2) & 0xFFFF;
        int sampleRate = wfx.getInt(4);
        int blockAlign = wfx.getShort(12) & 0xFFFF;
        int bitsPerSample = wfx.getShort(14) & 0xFFFF;
        if (channels != 2 || sampleRate <= 0) return null;

        boolean isFloat;
        int validBits = bitsPerSample;
        int channelMask = SPEAKER_STEREO_MASK;

        if (formatTag == WAVE_FORMAT_IEEE_FLOAT) {
            isFloat = true;
        } else if (formatTag == WAVE_FORMAT_PCM) {
            isFloat = false;
        } else if (formatTag == WAVE_FORMAT_EXTENSIBLE) {
            int cbSize = wfx.getShort(16) & 0xFFFF;
            if (cbSize < 22 || wfx.capacity() < WAVEFORMATEXTENSIBLE_SIZE) return null;
            validBits = wfx.getShort(18) & 0xFFFF;
            channelMask = wfx.getInt(20);
            // Reject non-stereo speaker layouts rather than silently misrouting channels.
            if (channelMask != 0 && channelMask != SPEAKER_STEREO_MASK) return null;
            byte[] subtype = new byte[16];
            for (int i = 0; i < 16; i++) subtype[i] = wfx.get(24 + i);
            if (Arrays.equals(subtype, SUBTYPE_IEEE_FLOAT)) {
                isFloat = true;
            } else if (Arrays.equals(subtype, SUBTYPE_PCM)) {
                isFloat = false;
            } else {
                return null;
            }
        } else {
            return null;
        }

        WasapiSampleFormat resolved = matchSampleFormat(bitsPerSample, validBits, isFloat);
        if (resolved == null || blockAlign != resolved.bytesPerFrame(channels)) {
            return null;
        }
        return new ParsedFormat(channels, sampleRate, channelMask, resolved);
    }

    private static WasapiSampleFormat matchSampleFormat(int containerBits, int validBits, boolean isFloat) {
        if (isFloat) {
            return containerBits == 32 && validBits == 32 ? WasapiSampleFormat.FLOAT32 : null;
        }
        if (containerBits == 16 && validBits == 16) return WasapiSampleFormat.PCM16;
        if (containerBits == 24 && validBits == 24) return WasapiSampleFormat.PCM24_PACKED;
        if (containerBits == 32 && validBits == 24) return WasapiSampleFormat.PCM24_IN_32;
        if (containerBits == 32 && validBits == 32) return WasapiSampleFormat.PCM32;
        return null;
    }
}
