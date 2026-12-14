package bms.player.beatoraja.audio;

/**
 * Supported WASAPI stereo render sample formats, ordered from highest precision to widest
 * hardware compatibility for Exclusive negotiation.
 */
public enum WasapiSampleFormat {
    FLOAT32(32, 32, true, 4),
    PCM24_IN_32(32, 24, false, 4),
    PCM24_PACKED(24, 24, false, 3),
    PCM32(32, 32, false, 4),
    PCM16(16, 16, false, 2);

    public static final WasapiSampleFormat[] EXCLUSIVE_NEGOTIATION_ORDER = {
        FLOAT32, PCM24_IN_32, PCM24_PACKED, PCM32, PCM16
    };

    public final int containerBits;
    public final int validBits;
    public final boolean floatingPoint;
    public final int bytesPerSample;

    WasapiSampleFormat(int containerBits, int validBits, boolean floatingPoint, int bytesPerSample) {
        this.containerBits = containerBits;
        this.validBits = validBits;
        this.floatingPoint = floatingPoint;
        this.bytesPerSample = bytesPerSample;
    }

    public int bytesPerFrame(int channels) {
        return bytesPerSample * channels;
    }
}
