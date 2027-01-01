package bms.player.beatoraja.play;

import java.lang.reflect.Field;

import bms.model.BMSDecoder;
import bms.model.Layer;
import bms.model.TimeLine;

/**
 * LunaticRave2 POOR (miss) BGA selection parity helpers aligned with LR2 100201
 * ({@code InitGameplay@0x4AC3E0}, {@code LoadBmsResource@0x4ACC60}, {@code ProcGame@0x42B610})
 * and {@code otoge-core/src/bga_poor.rs}.
 */
public final class LunaticRave2PoorBga {

    private static final Field BMS_DECODER_BM_FIELD;

    static {
        Field field = null;
        try {
            field = BMSDecoder.class.getDeclaredField("bm");
            field.setAccessible(true);
        } catch (Throwable ignored) {
            field = null;
        }
        BMS_DECODER_BM_FIELD = field;
    }

    private LunaticRave2PoorBga() {
    }

    /**
     * Extracts the resolved {@code model.getBgaList()} slot index for {@code #BMP00} directly from
     * the {@link BMSDecoder} instance right after {@code decode(...)} completes, preserving
     * {@code #RANDOM}/{@code #IF}, {@code #BASE 62}, duplicate filenames, and {@code #BMP00} overwrites.
     *
     * @return non-negative {@code bgaList} index if {@code #BMP00} was validly declared, otherwise {@code -1}
     */
    public static int extractBmp00BgaId(BMSDecoder decoder) {
        if (decoder == null || BMS_DECODER_BM_FIELD == null) {
            return -1;
        }
        try {
            Object raw = BMS_DECODER_BM_FIELD.get(decoder);
            if (raw instanceof int[] bm && bm.length > 0 && bm[0] >= 0) {
                return bm[0];
            }
        } catch (Throwable ignored) {
            // Fall through to -1.
        }
        return -1;
    }

    /**
     * Pure LR2 POOR BGA image slot resolver matching {@code otoge-core/src/bga_poor.rs::ms3_bga_poor_image}.
     *
     * <ul>
     *   <li>Scans {@link Layer.EventType#MISS} events with {@code tl.getTime() <= nowMs}; the latest
     *       event time wins, and on equal time the later entry in timeline/event order wins.</li>
     *   <li>Events representing BMS channel 06 {@code 00} (equal to {@code bmp00Id} when
     *       {@code bmp00Id >= 0}, or {@code < 0} when {@code #BMP00} is undeclared) are skipped and
     *       never reset an active POOR image.</li>
     *   <li>When no non-zero ch06 event has been reached: returns {@code bmp00Id} iff
     *       {@code bmp00Id >= 0 && bmp00Loaded && !battle}, else {@code -1} (base + layer remain visible).</li>
     * </ul>
     */
    public static int resolvePoorBgaId(TimeLine[] timelines, long nowMs, int bmp00Id,
            boolean bmp00Loaded, boolean battle) {
        long bestTime = Long.MIN_VALUE;
        int reachedId = Integer.MIN_VALUE;
        boolean hasReached = false;
        if (timelines != null) {
            for (TimeLine tl : timelines) {
                if (tl == null) {
                    continue;
                }
                final long tlTime = tl.getTime();
                if (tlTime > nowMs) {
                    continue;
                }
                final Layer[] eventLayer = tl.getEventlayer();
                if (eventLayer == null || eventLayer.length == 0) {
                    continue;
                }
                for (Layer layer : eventLayer) {
                    if (layer == null || layer.event == null || layer.event.type != Layer.EventType.MISS) {
                        continue;
                    }
                    final int id = firstFrameId(layer);
                    if (isSkippedZeroPoorEvent(id, bmp00Id)) {
                        continue;
                    }
                    if (!hasReached || tlTime >= bestTime) {
                        hasReached = true;
                        bestTime = tlTime;
                        reachedId = Math.max(id, -1);
                    }
                }
            }
        }
        if (hasReached) {
            return reachedId;
        }
        return (bmp00Id >= 0 && bmp00Loaded && !battle) ? bmp00Id : -1;
    }

    /** Returns {@code true} if a decoded BMS ch06 MISS frame id represents a skipped {@code 00} object. */
    public static boolean isSkippedZeroPoorEvent(int frameId, int bmp00Id) {
        if (bmp00Id >= 0) {
            return frameId == bmp00Id;
        }
        return frameId < 0;
    }

    /** Extracts the first sequence frame ID from a {@link Layer}, or {@code -1} if absent. */
    public static int firstFrameId(Layer layer) {
        if (layer == null || layer.sequence == null || layer.sequence.length == 0
                || layer.sequence[0] == null || layer.sequence[0].length == 0) {
            return -1;
        }
        return layer.sequence[0][0].id;
    }
}
