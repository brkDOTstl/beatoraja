package bms.player.beatoraja.play;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import bms.model.Mode;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.input.KeyInputLog;
import bms.player.beatoraja.pattern.LR2Random;

/**
 * Native LunaticRave2 {@code .lr2rep} 12-byte little-endian replay codec and isolated
 * {@link ReplayData} conversion bridge, aligned with {@code otoge-core/src/replay/ms3.rs}
 * (LR2 100201 {@code AddReplayData@0x4C0C00} / {@code ReplayDataToInput@0x4C1A00}).
 *
 * <p>Strictly independent from beatoraja's gzip/JSON {@code .brd} format: legacy {@code .brd}
 * replays are never reinterpreted by this codec.
 */
public final class LunaticRave2ReplayCodec {

    /** Engineering cap matching {@code otoge-core/src/replay/ms3.rs::MAX_MS3_BYTES}. */
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    /** Bytes per flat little-endian record: {@code [time_ms, op_word, value]}. */
    public static final int RECORD_BYTES = 12;

    /**
     * 1P scratch side used when un-swapping {@code .lr2rep} stored input {@code op} indices
     * ({@code lr2rep_format.md} §5 / OpenLR2 {@code ReplayDataToInput}). Because {@code .lr2rep}
     * does not encode {@code scratchSide} in-band, callers with unknown side must warn users rather
     * than assuming left scratch for right-scratch recordings.
     */
    public enum ScratchSide {
        /** Standard 1P left turntable ({@code scratchSide == 0}): {@code internalKey = op}. */
        LEFT,
        /** 1P right turntable ({@code scratchSide == 1 || 3}): 7K {@code 1..5 -> 3..7}, {@code 6..7 -> 1..2}. */
        RIGHT
    }

    /** One 12-byte little-endian {@code .lr2rep} record. */
    public record Record(int timeMs, int opWord, int value) {
        /** Low byte of {@code opWord} ({@code op_word & 0xFF}). */
        public int op() {
            return opWord & 0xFF;
        }
    }

    /** Format error raised when decoding invalid or truncated {@code .lr2rep} bytes. */
    public static final class ReplayFormatException extends IOException {
        public ReplayFormatException(String message) {
            super(message);
        }
    }

    /**
     * Decoded {@code .lr2rep} stream preserving file-order records and index classifications
     * matching {@code otoge-core/src/replay/ms3.rs::Ms3Replay}.
     */
    public static final class DecodedReplay {
        private final List<Record> records;
        private final int[] inputs;
        private final int[] header;
        private final int[] gaugeChanges;
        private final int[] lateFx;
        private final int[] judgeTruth;
        private final int[] mineTruth;
        private final int seed;
        private final boolean hasSeed;

        DecodedReplay(List<Record> records, int[] inputs, int[] header, int[] gaugeChanges,
                int[] lateFx, int[] judgeTruth, int[] mineTruth, int seed, boolean hasSeed) {
            this.records = Collections.unmodifiableList(records);
            this.inputs = inputs;
            this.header = header;
            this.gaugeChanges = gaugeChanges;
            this.lateFx = lateFx;
            this.judgeTruth = judgeTruth;
            this.mineTruth = mineTruth;
            this.seed = seed;
            this.hasSeed = hasSeed;
        }

        public List<Record> records() {
            return records;
        }

        public int[] inputIndices() {
            return inputs.clone();
        }

        public int[] headerIndices() {
            return header.clone();
        }

        public int[] gaugeChangeIndices() {
            return gaugeChanges.clone();
        }

        public int[] lateFxIndices() {
            return lateFx.clone();
        }

        public int[] judgeTruth() {
            return judgeTruth.clone();
        }

        public int[] mineTruthIndices() {
            return mineTruth.clone();
        }

        public int seed() {
            return seed;
        }

        public boolean hasSeed() {
            return hasSeed;
        }

        public List<Record> inputRecords() {
            return select(inputs);
        }

        public List<Record> headerRecords() {
            return select(header);
        }

        public List<Record> gaugeChangeRecords() {
            return select(gaugeChanges);
        }

        public List<Record> lateFxRecords() {
            return select(lateFx);
        }

        public List<Record> mineTruthRecords() {
            return select(mineTruth);
        }

        private List<Record> select(int[] indices) {
            List<Record> out = new ArrayList<>(indices.length);
            for (int idx : indices) {
                out.add(records.get(idx));
            }
            return out;
        }
    }

    private LunaticRave2ReplayCodec() {
    }

    /**
     * Decodes and validates a {@code .lr2rep} byte array using the exact rules of
     * {@code otoge-core/src/replay/ms3.rs::decode_lr2rep}.
     */
    public static DecodedReplay decode(byte[] bytes) throws ReplayFormatException {
        if (bytes == null) {
            throw new ReplayFormatException("lr2rep: null input");
        }
        if (bytes.length > MAX_BYTES) {
            throw new ReplayFormatException("lr2rep: input exceeds " + MAX_BYTES + " bytes");
        }
        if (bytes.length % RECORD_BYTES != 0) {
            throw new ReplayFormatException("lr2rep: length not a multiple of 12");
        }

        final int count = bytes.length / RECORD_BYTES;
        final List<Record> records = new ArrayList<>(count);
        final IntList inputs = new IntList();
        final IntList header = new IntList();
        final IntList gaugeChanges = new IntList();
        final IntList lateFx = new IntList();
        final IntList judgeTruth = new IntList();
        final IntList mineTruth = new IntList();

        int seed = 0;
        boolean hasSeed = false;
        int previousTime = 0;
        boolean bodyStarted = false;

        final ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            final int timeMs = buf.getInt();
            final int opWord = buf.getInt();
            final int value = buf.getInt();
            final Record rec = new Record(timeMs, opWord, value);
            final int op = rec.op();

            if (timeMs < 0) {
                throw new ReplayFormatException("lr2rep: negative timestamp");
            }
            if (i > 0 && timeMs < previousTime) {
                throw new ReplayFormatException("lr2rep: timestamps decrease");
            }

            final boolean late = timeMs != 0 || bodyStarted;
            final boolean setup = op >= 40 && op <= 209;
            if (!setup) {
                bodyStarted = true;
            } else if (late) {
                if (op == 101 || op == 151) {
                    if (value < 0 || value > 5) {
                        throw new ReplayFormatException("lr2rep: late gauge type out of range");
                    }
                } else if (op >= 40 && op <= 92) {
                    // Allowed mid-play effector / EQ / pitch rows.
                } else if (timeMs != 0) {
                    throw new ReplayFormatException("lr2rep: setup record not at t=0");
                } else {
                    throw new ReplayFormatException("lr2rep: setup record after body");
                }
            }

            previousTime = timeMs;
            final int idx = records.size();
            records.add(rec);

            if (op < 40) {
                inputs.add(idx);
            } else if (setup && late) {
                if (op == 101 || op == 151) {
                    gaugeChanges.add(idx);
                } else {
                    lateFx.add(idx);
                }
            } else if (op == 200) {
                if (hasSeed) {
                    throw new ReplayFormatException("lr2rep: duplicate RANDOMSEED");
                }
                seed = value;
                hasSeed = true;
            } else if (op >= 210 && op <= 213) {
                if (value < 0 || value > 5) {
                    throw new ReplayFormatException("lr2rep: judge grade out of range");
                }
                judgeTruth.add(value);
            } else if (op >= 214 && op <= 217) {
                if (value < 0) {
                    throw new ReplayFormatException("lr2rep: negative mine damage");
                }
                mineTruth.add(idx);
            } else {
                header.add(idx);
            }
        }

        return new DecodedReplay(
                records,
                inputs.toArray(),
                header.toArray(),
                gaugeChanges.toArray(),
                lateFx.toArray(),
                judgeTruth.toArray(),
                mineTruth.toArray(),
                seed,
                hasSeed);
    }

    /**
     * Encodes records verbatim as flat 12-byte little-endian rows matching
     * {@code otoge-core/src/replay/ms3.rs::encode_lr2rep}.
     */
    public static byte[] encode(List<Record> records) {
        Objects.requireNonNull(records, "records");
        final ByteBuffer buf = ByteBuffer.allocate(records.size() * RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (Record r : records) {
            Objects.requireNonNull(r, "record");
            buf.putInt(r.timeMs());
            buf.putInt(r.opWord());
            buf.putInt(r.value());
        }
        return buf.array();
    }

    /**
     * Maps a native LR2 gauge type code ({@code op 101 / 151} value {@code 0..5}) to the closest
     * beatoraja {@link AbstractGrooveGauge} type constant, or {@code -1} if unmapped (e.g. P/G-ATTACK).
     */
    public static int mapLr2GaugeType(int lr2Gauge) {
        return switch (lr2Gauge) {
            case 0 -> AbstractGrooveGauge.NORMAL; // RE_MS3_GROOVE
            case 1 -> AbstractGrooveGauge.HARD;   // RE_MS3_SURVIVAL
            case 2 -> AbstractGrooveGauge.HAZARD; // RE_MS3_DEATH
            case 3 -> AbstractGrooveGauge.EASY;   // RE_MS3_EASY
            default -> -1;                        // 4=P-ATTACK, 5=G-ATTACK or unknown
        };
    }

    /**
     * Convenience overload assuming standard 1P left turntable ({@link ScratchSide#LEFT}).
     * Do NOT use this for 1P right-turntable recordings — pass {@link ScratchSide#RIGHT} explicitly.
     */
    public static int mapInputOpToKeycode(int op, Mode mode) {
        return mapInputOpToKeycode(op, mode, ScratchSide.LEFT);
    }

    /**
     * Maps a native LR2 {@code .lr2rep} input {@code op} ({@code 0..39}) into a beatoraja
     * {@link bms.player.beatoraja.play.LaneProperty} keycode using explicit {@link ScratchSide}.
     *
     * <ul>
     *   <li>{@code BEAT_7K} ({@link ScratchSide#LEFT}): {@code op 1..7 -> 0..6}, {@code op 0 -> 7}, {@code op 10 -> 8}.</li>
     *   <li>{@code BEAT_7K} ({@link ScratchSide#RIGHT}): {@code op 1..5 -> 2..6} ({@code op + 2}),
     *       {@code op 6..7 -> 0..1} ({@code op - 5}), {@code op 0 -> 7}, {@code op 10 -> 8}.</li>
     *   <li>{@code BEAT_5K} ({@link ScratchSide#LEFT} only): {@code op 1..5 -> 0..4}, {@code op 0 -> 5}, {@code op 10 -> 6}.</li>
     *   <li>{@code POPN_9K} (no turntable): {@code op 1..9 -> 0..8}.</li>
     * </ul>
     *
     * <p>Passing {@code null} {@code scratchSide} (unknown side), unverified 5K right-scratch, or
     * unverified 2P/DP slots ({@code op 20..39}, {@code BEAT_10K}/{@code BEAT_14K}) returns {@code -1}
     * so {@link #toReplayData} never fabricates bogus playable keycodes; all raw {@code op < 40}
     * records remain intact in {@link DecodedReplay#inputRecords()}.
     */
    public static int mapInputOpToKeycode(int op, Mode mode, ScratchSide scratchSide) {
        if (mode == null || op < 0 || op >= 40) {
            return -1;
        }
        if (mode == Mode.POPN_9K) {
            return (op >= 1 && op <= 9) ? op - 1 : -1;
        }
        if (scratchSide == null) {
            return -1;
        }
        return switch (mode) {
            case BEAT_7K -> {
                if (op == 0) yield 7;
                if (op == 10) yield 8;
                if (op >= 1 && op <= 7) {
                    int internalKey = scratchSide == ScratchSide.RIGHT
                            ? (op <= 5 ? op + 2 : op - 5)
                            : op;
                    yield internalKey - 1;
                }
                yield -1;
            }
            case BEAT_5K -> {
                if (scratchSide != ScratchSide.LEFT) yield -1;
                if (op >= 1 && op <= 5) yield op - 1;
                if (op == 0) yield 5;
                if (op == 10) yield 6;
                yield -1;
            }
            default -> -1;
        };
    }

    /** Counts how many {@code op < 40} input records cannot map to {@code mode} with {@link ScratchSide#LEFT}. */
    public static int countUnmappedInputs(DecodedReplay decoded, Mode mode) {
        return countUnmappedInputs(decoded, mode, ScratchSide.LEFT);
    }

    /** Counts how many {@code op < 40} input records in {@code decoded} cannot map to {@code mode}/{@code scratchSide}. */
    public static int countUnmappedInputs(DecodedReplay decoded, Mode mode, ScratchSide scratchSide) {
        Objects.requireNonNull(decoded, "decoded");
        int unmapped = 0;
        for (Record r : decoded.inputRecords()) {
            if (mapInputOpToKeycode(r.op(), mode, scratchSide) < 0) {
                unmapped++;
            }
        }
        return unmapped;
    }

    /**
     * Converts a decoded native {@code .lr2rep} into an isolated {@link ReplayData} assuming
     * ordinary LN ({@code lnmode = 0}) and standard 1P left turntable ({@link ScratchSide#LEFT}).
     */
    public static ReplayData toReplayData(DecodedReplay decoded, Mode mode) {
        return toReplayData(decoded, mode, bms.model.BMSModel.LNTYPE_LONGNOTE, ScratchSide.LEFT);
    }

    /**
     * Converts a decoded native {@code .lr2rep} into an isolated {@link ReplayData} with explicit
     * {@code lnmode} ({@code 0=LN, 1=CN, 2=HCN}) assuming standard 1P left turntable ({@link ScratchSide#LEFT}).
     */
    public static ReplayData toReplayData(DecodedReplay decoded, Mode mode, int lnmode) {
        return toReplayData(decoded, mode, lnmode, ScratchSide.LEFT);
    }

    /**
     * Converts a decoded native {@code .lr2rep} into an isolated {@link ReplayData} tagged for the
     * {@code lr2} primary scoring rule and {@link LR2Random#ALGORITHM_LR2_MT19937}.
     *
     * <p>{@link ReplayData#mode} stores the beatoraja LN mode ({@code 0=LN, 1=CN, 2=HCN}; values
     * outside {@code 0..2} default to {@code 0}). Only input records ({@code op < 40}) with a
     * verified {@link #mapInputOpToKeycode(int, Mode, ScratchSide)} mapping are emitted into
     * {@link ReplayData#keylog} ({@code value == 1} press, {@code 0} release); unmapped or
     * unknown-side slots are skipped rather than treated as playable keys (all raw records remain
     * in {@link DecodedReplay#inputRecords()}). Legacy {@code .brd} files are never reinterpreted.
     */
    public static ReplayData toReplayData(DecodedReplay decoded, Mode mode, int lnmode, ScratchSide scratchSide) {
        Objects.requireNonNull(decoded, "decoded");
        final ReplayData rd = new ReplayData();
        rd.mode = (lnmode >= 0 && lnmode <= 2) ? lnmode : bms.model.BMSModel.LNTYPE_LONGNOTE;
        rd.primaryScoringRuleId = SecondaryScoringRule.LR2.id();
        rd.requestedPrimaryScoringRuleId = SecondaryScoringRule.LR2.id();
        rd.scoringRuleVersion = 1;
        rd.randomAlgorithm = LR2Random.ALGORITHM_LR2_MT19937;
        rd.gauge = AbstractGrooveGauge.NORMAL;

        if (decoded.hasSeed()) {
            rd.randomoptionseed = Integer.toUnsignedLong(decoded.seed());
        }

        for (Record h : decoded.headerRecords()) {
            if (h.timeMs() != 0) {
                continue;
            }
            switch (h.op()) {
                case 101 -> {
                    int mapped = mapLr2GaugeType(h.value());
                    if (mapped >= 0) {
                        rd.gauge = mapped;
                    }
                }
                case 151 -> {
                    int mapped = mapLr2GaugeType(h.value());
                    if (mapped >= 0) {
                        rd.gauge2P = mapped;
                    }
                }
                case 103 -> {
                    if (h.value() >= 0) {
                        rd.randomoption = h.value();
                    }
                }
                case 153 -> {
                    if (h.value() >= 0) {
                        rd.randomoption2 = h.value();
                    }
                }
                case 206 -> {
                    if (h.value() == 0 || h.value() == 1) {
                        rd.doubleoption = h.value();
                    }
                }
                default -> {
                    // Other t=0 setup ops remain accessible via decoded.headerRecords().
                }
            }
        }

        final List<Record> in = decoded.inputRecords();
        final List<KeyInputLog> logs = new ArrayList<>(in.size());
        for (Record r : in) {
            final int keycode = mapInputOpToKeycode(r.op(), mode, scratchSide);
            if (keycode >= 0) {
                logs.add(new KeyInputLog(r.timeMs() * 1_000L, keycode, r.value() == 1));
            }
        }
        rd.keylog = logs.toArray(KeyInputLog.EMPTYARRAY);
        return rd;
    }

    private static final class IntList {
        private int[] data = new int[16];
        private int size;

        void add(int value) {
            if (size == data.length) {
                data = java.util.Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = value;
        }

        int[] toArray() {
            return java.util.Arrays.copyOf(data, size);
        }
    }
}
