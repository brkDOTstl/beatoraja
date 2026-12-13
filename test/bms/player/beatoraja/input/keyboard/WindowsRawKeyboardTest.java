package bms.player.beatoraja.input.keyboard;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import bms.model.Mode;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.KeyboardJudgeQueue;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.utils.Json;
import org.lwjgl.glfw.GLFW;

import static bms.player.beatoraja.input.keyboard.WindowsRawKeyTranslator.*;

/**
 * Deterministic headless regression suite for Phase 2C Windows Raw Input keyboard translation,
 * RawKeyboardQueue semantics, chronological multi-lane chord merging, duration chatter collapse,
 * monotonic timestamp clamping, held-digit unblocking, and ReplayData parity.
 */
public final class WindowsRawKeyboardTest {
    public static void main(String[] args) throws Exception {
        testTranslatorScancodesAndQuirks();
        testQueueImmediateVisibilityRepeatHeldAndAliases();
        testCrossClearInFlightBreakNoStuckKey();
        testChronologicalMultiLaneChordDurationAndStartTime();
        testHeldDigitUnblockUnderRawQueue();
        System.out.println("WindowsRawKeyboardTest passed (translator, repeat/held/JIS aliases, cross-clear BREAK reconciliation, chronological/same-ts chords, duration backlog, monotonicity, setStartTime, replay parity, heldDigitsAtEntry, latency percentiles)");
    }

    private static void testTranslatorScancodesAndQuirks() {
        check(normalizeScancode(0x2C, RI_KEY_MAKE, 'Z') == 0x02C, "Normal Z make scancode");
        check(normalizeScancode(0x2C, RI_KEY_BREAK, 'Z') == 0x02C, "Normal Z break scancode");
        check(isDown(RI_KEY_MAKE) && !isDown(RI_KEY_BREAK), "MAKE vs BREAK flag");

        check(normalizeScancode(0x1D, RI_KEY_MAKE, 0x11) == 0x01D, "Left Control scancode");
        check(normalizeScancode(0x1D, RI_KEY_MAKE | RI_KEY_E0, 0x11) == 0x11D, "Right Control E0 scancode");
        check(normalizeScancode(0x4B, RI_KEY_MAKE | RI_KEY_E0, 0x25) == 0x14B, "Left Arrow E0 scancode");
        check(normalizeScancode(0x1C, RI_KEY_MAKE | RI_KEY_E0, 0x0D) == 0x11C, "Numpad Enter E0 scancode");

        check(normalizeScancode(0x2A, RI_KEY_MAKE, 0xFF) == -1, "VKey 0xFF fake shift/overrun ignored");
        check(normalizeScancode(0x00, RI_KEY_MAKE, 0x41) == -1, "Zero makeCode ignored");

        check(normalizeScancode(0x1D, RI_KEY_MAKE | RI_KEY_E1, 0x13) == 0x045, "Pause E1+0x1D normalized to 0x045");
        check(normalizeScancode(0x45, RI_KEY_MAKE | RI_KEY_E1, 0x13) == -1, "Non-0x1D E1 ignored");
        check(normalizeScancode(0x45, RI_KEY_MAKE, 0x90) == 0x145, "NumLock normalized to 0x145");
        check(normalizeScancode(0x45, RI_KEY_BREAK, 0x90) == 0x145, "NumLock break normalized to 0x145");

        // Build scancode->GDX table via synthetic GLFW callbacks and verify JIS overlay
        Map<Integer, Integer> glfwToScan = Map.of(
                GLFW.GLFW_KEY_Z, 0x02C,
                GLFW.GLFW_KEY_S, 0x01F,
                GLFW.GLFW_KEY_BACKSLASH, 0x02B,
                GLFW.GLFW_KEY_ENTER, 0x01C,
                GLFW.GLFW_KEY_KP_ENTER, 0x11C,
                GLFW.GLFW_KEY_RIGHT_CONTROL, 0x11D,
                GLFW.GLFW_KEY_NUM_LOCK, 0x145,
                GLFW.GLFW_KEY_PAUSE, 0x045);
        Map<Integer, Integer> glfwToGdx = Map.of(
                GLFW.GLFW_KEY_Z, Keys.Z,
                GLFW.GLFW_KEY_S, Keys.S,
                GLFW.GLFW_KEY_BACKSLASH, Keys.BACKSLASH,
                GLFW.GLFW_KEY_ENTER, Keys.ENTER,
                GLFW.GLFW_KEY_KP_ENTER, Keys.NUMPAD_ENTER,
                GLFW.GLFW_KEY_RIGHT_CONTROL, Keys.CONTROL_RIGHT,
                GLFW.GLFW_KEY_NUM_LOCK, Keys.NUM_LOCK,
                GLFW.GLFW_KEY_PAUSE, Keys.PAUSE);
        int[] scanToGdx = buildScancodeToGdxKeyTable(
                k -> glfwToScan.getOrDefault(k, -1),
                k -> glfwToGdx.getOrDefault(k, Keys.UNKNOWN));
        check(scanToGdx[0x02C] == Keys.Z && scanToGdx[0x01F] == Keys.S, "Standard GLFW scancodes mapped");
        check(scanToGdx[0x11D] == Keys.CONTROL_RIGHT, "Extended RControl mapped");
        check(scanToGdx[0x145] == Keys.NUM_LOCK && scanToGdx[0x045] == Keys.PAUSE, "NumLock and Pause distinct");
        check(scanToGdx[0x073] == WindowsKeyboardMapping.RO, "JIS Ro overlaid");
        check(scanToGdx[0x07D] == WindowsKeyboardMapping.YEN, "JIS Yen overlaid to Backslash");
        check(scanToGdx[0x07B] == WindowsKeyboardMapping.NONCONVERT, "JIS Muhenkan overlaid");
        check(scanToGdx[0x079] == WindowsKeyboardMapping.CONVERT, "JIS Henkan overlaid");

        // Verify MAPVK_VSC_TO_VK_EX receives 0xE000 prefix for E0 scancodes and drops ambiguous VKs
        Map<Integer, Integer> vscSeen = new HashMap<>();
        int[] scanToVk = buildScancodeToVkTable(scanToGdx, vsc -> {
            vscSeen.put(vsc, vsc);
            if (vsc == 0x2C) return 'Z';
            if (vsc == 0x2B || vsc == 0x7D) return 0xDC; // VK_OEM_5 shared only by same GDX key BACKSLASH
            if (vsc == 0x1C || vsc == 0xE01C) return 0x0D; // VK_RETURN shared by distinct ENTER and NUMPAD_ENTER
            if (vsc == 0xE01D) return 0xA3; // VK_RCONTROL
            return 0;
        });
        check(scanToVk[0x02C] == 'Z', "Normal scancode VK mapped");
        check(scanToVk[0x02B] == 0xDC && scanToVk[0x07D] == 0xDC, "Same-GDX-key alias retains VK");
        check(scanToVk[0x01C] == 0 && scanToVk[0x11C] == 0, "Ambiguous VK_RETURN omitted to avoid twin false suppression");
        check(vscSeen.containsKey(0xE01D) && scanToVk[0x11D] == 0xA3, "E0 scancode passes 0xE000 prefix to MapVirtualKeyW");
        check(scanToVk[0x045] == 0x13 && scanToVk[0x145] == 0x90, "Pause and NumLock fixed VKs");
        check(scanToVk[0x079] == 0x1C && scanToVk[0x07B] == 0x1D, "Convert/NonConvert fixed VKs");
    }

    private static void testQueueImmediateVisibilityRepeatHeldAndAliases() {
        var queue = new RawKeyboardQueue(4);
        long[] outNanos = new long[1];

        // Configure Z and BACKSLASH
        check(queue.configure(new int[]{Keys.Z, Keys.BACKSLASH}, 1000L), "At least one key enabled");
        // Drain initial logical baseline (false)
        check(queue.pollReady(Keys.Z, false, 10L, Long.MIN_VALUE, 0, outNanos) == -1, "Initial false matches current=false");

        long ep = queue.currentEpoch();
        // Immediate visibility without any render-frame publish()
        queue.offerRawScancode(0x02C, Keys.Z, true, 50_000L, ep);
        // Repeat MAKE on same scancode must be suppressed
        queue.offerRawScancode(0x02C, Keys.Z, true, 60_000L, ep);
        queue.offerRawScancode(0x02C, Keys.Z, true, 70_000L, ep);
        check(queue.pollReady(Keys.Z, false, 100L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 50_000L,
                "First MAKE immediately visible with arrivalNanos");
        check(queue.pollReady(Keys.Z, true, 100L, 50L, 0, outNanos) == -1, "Repeats suppressed");
        check(queue.statsSnapshot().eventsSuppressedRepeat() == 2, "Repeat count tracked");

        // Stale epoch must be dropped
        queue.offerRawScancode(0x02C, Keys.Z, false, 80_000L, ep - 1);
        check(queue.pollReady(Keys.Z, true, 100L, 50L, 0, outNanos) == -1, "Stale epoch dropped");
        check(queue.statsSnapshot().eventsDroppedEpoch() == 1, "Epoch drop tracked");

        // Physical BREAK works with current epoch
        queue.offerRawScancode(0x02C, Keys.Z, false, 90_000L, ep);
        check(queue.pollReady(Keys.Z, true, 100L, 50L, 0, outNanos) == 0 && outNanos[0] == 90_000L, "Release delivered");

        // Dual-scancode JIS Backslash (0x2B) + Yen (0x7D) OR-release semantics
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 110_000L, ep);
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 120_000L, ep);
        check(queue.pollReady(Keys.BACKSLASH, false, 200L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 110_000L,
                "First physical alias presses BACKSLASH");
        check(queue.pollReady(Keys.BACKSLASH, true, 200L, 110L, 0, outNanos) == -1,
                "Second physical alias does not duplicate press");
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 130_000L, ep);
        check(queue.pollReady(Keys.BACKSLASH, true, 200L, 110L, 0, outNanos) == -1,
                "Releasing Backslash while Yen still held must NOT release BACKSLASH");
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, false, 140_000L, ep);
        check(queue.pollReady(Keys.BACKSLASH, true, 200L, 110L, 0, outNanos) == 0 && outNanos[0] == 140_000L,
                "Releasing second physical alias releases BACKSLASH");

        // Held-key suppression on activation (Alt-Tab / overlay / IME exit), including dual-scancode VK
        boolean[] osHeld = new boolean[SCANCODE_TABLE_SIZE];
        int[] scanToGdx = new int[SCANCODE_TABLE_SIZE];
        osHeld[0x02C] = true;
        scanToGdx[0x02C] = Keys.Z;
        osHeld[0x02B] = true;
        osHeld[0x07D] = true; // Both Backslash and Yen report held for same VK_OEM_5
        scanToGdx[0x02B] = Keys.BACKSLASH;
        scanToGdx[0x07D] = Keys.BACKSLASH;
        long ep2 = queue.bumpEpochAndResetSuppressHeld(osHeld, scanToGdx, null);
        // Repeat MAKE while held must NOT emit press
        queue.offerRawScancode(0x02C, Keys.Z, true, 200_000L, ep2);
        queue.offerRawScancode(0x02C, Keys.Z, true, 205_000L, ep2);
        check(queue.pollReady(Keys.Z, false, 300L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Suppressed held key emits no phantom press");
        // Physical BREAK clears suppression and enqueues UP (matching current=false -> no-op, or unblocking current=true)
        queue.offerRawScancode(0x02C, Keys.Z, false, 210_000L, ep2);
        check(queue.pollReady(Keys.Z, true, 300L, Long.MIN_VALUE, 0, outNanos) == 0 && outNanos[0] == 210_000L,
                "Physical BREAK clears suppression and delivers UP for held-state unblock");
        // Next fresh tap is accepted
        queue.offerRawScancode(0x02C, Keys.Z, true, 220_000L, ep2);
        check(queue.pollReady(Keys.Z, false, 300L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 220_000L,
                "Fresh tap after physical release accepted");
        // Releasing single Backslash after shared-VK activation must NOT stay stuck held!
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 230_000L, ep2);
        queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos);
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 240_000L, ep2);
        check(queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 240_000L,
                "Shared-VK Backslash/Yen does not stick after single physical release");

        // Exact Codex #68 regression: BOTH 0x2B and 0x7D held at activation, NO prior MAKE on either ->
        // releasing 0x2B MUST NOT prematurely unsuppress still-held 0x7D when 0x7D sends repeat MAKE!
        boolean[] bothHeld = new boolean[SCANCODE_TABLE_SIZE];
        bothHeld[0x02B] = true;
        bothHeld[0x07D] = true;
        long epNoMake = queue.bumpEpochAndResetSuppressHeld(bothHeld, scanToGdx, null);
        // Release 0x2B with ZERO prior MAKE observed in this session
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 260_000L, epNoMake);
        check(queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Releasing 0x2B while current=false emits no event");
        // Still-held 0x7D now sends OS repeat MAKE -> MUST remain suppressed (no phantom DOWN!)
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 270_000L, epNoMake);
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 275_000L, epNoMake);
        check(queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Codex #68: still-held alias 0x7D repeat MAKE remains suppressed after 0x2B BREAK (no phantom DOWN)");
        // clearPending while 0x7D is still held ONLY under suppression must NOT seed phantom DOWN!
        queue.clearPending(280_000L);
        check(queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos) == -1,
                "clearPending does not seed logical DOWN for a suppressed-held alias");
        // Physical release of 0x7D finally clears its suppression; fresh MAKE on 0x7D succeeds
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, false, 285_000L, epNoMake);
        queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos);
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 290_000L, epNoMake);
        check(queue.pollReady(Keys.BACKSLASH, false, 300L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 290_000L,
                "Fresh 0x7D press succeeds after physical 0x7D release");

        // Suppressed release must also respect dual-scancode refcount when BOTH aliases sent MAKE
        long ep3 = queue.bumpEpochAndResetSuppressHeld(bothHeld, scanToGdx, null);
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 300_000L, ep3);
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 305_000L, ep3);
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Suppressed dual aliases emit no DOWN");
        // Releasing only 0x02B leaves 0x07D held -> must NOT release BACKSLASH or emit UP!
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 310_000L, ep3);
        check(queue.pollReady(Keys.BACKSLASH, true, 400L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Releasing first physical alias under suppression must NOT bypass refcount while second alias is held");
        // Releasing 0x07D drops refcount to 0 -> now clears suppression and emits UP!
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, false, 320_000L, ep3);
        check(queue.pollReady(Keys.BACKSLASH, true, 400L, Long.MIN_VALUE, 0, outNanos) == 0 && outNanos[0] == 320_000L,
                "Releasing final physical alias under suppression cleanly emits UP");

        // Mixed active + suppressed alias: BOTH release orders (suppressed-first AND active-first / Codex #70)
        boolean[] onlyBackslashHeld = new boolean[SCANCODE_TABLE_SIZE];
        onlyBackslashHeld[0x02B] = true;
        // Order A: release suppressed 0x2B first while active 0x7D stays held -> 0x7D must NOT release early
        long ep4 = queue.bumpEpochAndResetSuppressHeld(onlyBackslashHeld, scanToGdx, null);
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 328_000L, ep4); // suppressed repeat MAKE
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 330_000L, ep4); // active fresh DOWN
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 330_000L,
                "Unsuppressed alias 0x7D presses BACKSLASH while 0x2B is suppressed");
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 335_000L, ep4);
        check(queue.pollReady(Keys.BACKSLASH, true, 400L, 330L, 0, outNanos) == -1,
                "Releasing suppressed 0x2B does not release active unsuppressed 0x7D");
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, false, 340_000L, ep4);
        check(queue.pollReady(Keys.BACKSLASH, true, 400L, 330L, 0, outNanos) == 0 && outNanos[0] == 340_000L,
                "Releasing unsuppressed 0x7D cleanly emits UP");

        // Order B (exact Codex #70 repro): release active 0x7D FIRST while suppressed 0x2B remains held ->
        // active release MUST emit UP immediately (suppressed 0x2B must never extend active logical hold!)
        long ep5 = queue.bumpEpochAndResetSuppressHeld(onlyBackslashHeld, scanToGdx, null);
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 350_000L, ep5); // suppressed repeat MAKE
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Suppressed 0x2B repeat MAKE emits no DOWN");
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, true, 355_000L, ep5); // active fresh DOWN
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 355_000L,
                "Active 0x7D emits DOWN while suppressed 0x2B is held");
        queue.offerRawScancode(0x07D, Keys.BACKSLASH, false, 360_000L, ep5); // active release BEFORE suppressed release
        check(queue.pollReady(Keys.BACKSLASH, true, 400L, 355L, 0, outNanos) == 0 && outNanos[0] == 360_000L,
                "Codex #70: releasing active 0x7D emits UP immediately even while suppressed 0x2B stays held");
        // Consistent with clearPending(): logical state is already UP (no extra UP or phantom DOWN)
        queue.clearPending(365_000L);
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, 360L, 0, outNanos) == -1,
                "clearPending agrees logical state is already UP while suppressed 0x2B remains held");
        // Further repeats on still-held suppressed 0x2B stay suppressed; releasing 0x2B unlocks fresh press
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 370_000L, ep5);
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, 360L, 0, outNanos) == -1,
                "Still-held suppressed 0x2B emits no phantom DOWN after active 0x7D released");
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, false, 375_000L, ep5);
        queue.pollReady(Keys.BACKSLASH, false, 400L, 360L, 0, outNanos);
        queue.offerRawScancode(0x02B, Keys.BACKSLASH, true, 380_000L, ep5);
        check(queue.pollReady(Keys.BACKSLASH, false, 400L, 360L, 0, outNanos) == 1 && outNanos[0] == 380_000L,
                "Fresh 0x2B press works after physical 0x2B release");

        // Overflow protection (capacity = 4)
        var tiny = new RawKeyboardQueue(2);
        tiny.configure(new int[]{Keys.Z}, 0L);
        long tep = tiny.currentEpoch();
        // clear baseline slot first
        tiny.pollReady(Keys.Z, false, 10L, Long.MIN_VALUE, 0, outNanos);
        tiny.offerRawScancode(0x02C, Keys.Z, true, 10_000L, tep);
        tiny.offerRawScancode(0x02C, Keys.Z, false, 20_000L, tep);
        check(!tiny.isOverflowed(), "2 edges fit in capacity=2");
        tiny.offerRawScancode(0x02C, Keys.Z, true, 30_000L, tep);
        check(tiny.isOverflowed(), "3rd edge overflows capacity=2");
        check(tiny.pollReady(Keys.Z, false, 50L, Long.MIN_VALUE, 0, outNanos) == -1, "Overflowed queue halts reads");
    }

    /**
     * Exact regression for Codex P1 #3:
     * An in-flight physical BREAK that read sessionEpoch before clearPending() (setStartTime)
     * must update physicalHeld and reconcile the release cleanly so the key never sticks down
     * and the next real DOWN is never discarded as suppressedRepeat.
     */
    private static void testCrossClearInFlightBreakNoStuckKey() {
        var queue = new RawKeyboardQueue();
        long[] outNanos = new long[1];

        queue.configure(new int[]{Keys.Z, Keys.S}, 10_000L);
        queue.pollReady(Keys.Z, false, 20L, Long.MIN_VALUE, 0, outNanos);
        queue.pollReady(Keys.S, false, 20L, Long.MIN_VALUE, 0, outNanos);

        long sessionEp = queue.currentSessionEpoch();
        // 1) Initial DOWN on Z before setStartTime(), consumed by polling (keystate[Z] == true)
        queue.offerRawScancode(0x02C, Keys.Z, true, 100_000L, sessionEp);
        check(queue.pollReady(Keys.Z, false, 150L, Long.MIN_VALUE, 0, outNanos) == 1, "Initial Z DOWN accepted");

        // 2) Simultaneously, S gets a pre-song MAKE that has NOT yet been polled (keystate[S] == false)
        queue.offerRawScancode(0x01F, Keys.S, true, 180_000L, sessionEp);

        // 3) setStartTime() calls clearPending() at 200_000ns (sessionEpoch unchanged, watermark = 200_000ns)
        long epAfterClear = queue.clearPending(200_000L);
        check(epAfterClear == sessionEp, "clearPending preserves sessionEpoch for in-flight physical reconciliation");

        // 4) In-flight BREAK for Z (arrivalNanos=195_000 < 200_000) arrives AFTER clearPending!
        queue.offerRawScancode(0x02C, Keys.Z, false, 195_000L, sessionEp);
        // 5) In-flight BREAK for S (arrivalNanos=198_000 < 200_000) arrives AFTER clearPending (completing pre-song tap)!
        queue.offerRawScancode(0x01F, Keys.S, false, 198_000L, sessionEp);

        // Z (which WAS held -> current=true) MUST receive UP at watermark 200_000ns (never stuck down!)
        check(queue.pollReady(Keys.Z, true, 250L, Long.MIN_VALUE, 0, outNanos) == 0 && outNanos[0] == 200_000L,
                "In-flight cross-clear BREAK releases held Z cleanly at clear watermark");

        // S (pre-song unpolled tap -> current=false) MUST NOT leak a phantom DOWN/UP into song!
        check(queue.pollReady(Keys.S, false, 250L, Long.MIN_VALUE, 0, outNanos) == -1,
                "Pre-song unpolled tap reconciled without phantom song press");

        // 6) Next real post-clear DOWN on BOTH Z and S must be accepted (0 suppressedRepeat!)
        long repeatsBefore = queue.statsSnapshot().eventsSuppressedRepeat();
        queue.offerRawScancode(0x02C, Keys.Z, true, 300_000L, sessionEp);
        queue.offerRawScancode(0x01F, Keys.S, true, 310_000L, sessionEp);
        check(queue.pollReady(Keys.Z, false, 350L, 200L, 0, outNanos) == 1 && outNanos[0] == 300_000L,
                "Next real Z DOWN accepted after cross-clear BREAK");
        check(queue.pollReady(Keys.S, false, 350L, Long.MIN_VALUE, 0, outNanos) == 1 && outNanos[0] == 310_000L,
                "Next real S DOWN accepted after pre-song tap");
        check(queue.statsSnapshot().eventsSuppressedRepeat() == repeatsBefore,
                "Zero false suppressedRepeat after cross-clear BREAK");
        check(queue.statsSnapshot().eventsReconciledPreClearBreak() == 2,
                "Pre-clear BREAK reconciliations tracked");

        // 7) Pre-clear in-flight MAKE (arrivalNanos < watermark) updates physicalHeld without leaking press
        queue.offerRawScancode(0x02D, Keys.X, true, 150_000L, sessionEp);
        check(queue.statsSnapshot().eventsDroppedPreClear() == 1, "Pre-clear MAKE dropped after physical update");

        // 8) Hard focus deactivation bumps sessionEpoch -> stale session BREAK is dropped completely
        long nextSessionEp = queue.bumpEpochAndResetSuppressHeld(null, null, null);
        check(nextSessionEp == sessionEp + 1, "Hard deactivation bumps sessionEpoch");
        long epochDropsBefore = queue.statsSnapshot().eventsDroppedEpoch();
        queue.offerRawScancode(0x02C, Keys.Z, false, 400_000L, sessionEp);
        check(queue.statsSnapshot().eventsDroppedEpoch() == epochDropsBefore + 1,
                "Dead sessionEpoch event completely ignored");
    }

    private static void testChronologicalMultiLaneChordDurationAndStartTime() throws Exception {
        Input previousInput = Gdx.input;
        try {
            long origin = 1_000_000L; // 1.0s in micros
            long[] fakeClockNanos = { origin * 1000L };
            var rawQueue = new RawKeyboardQueue(RawKeyboardQueue.DEFAULT_CAPACITY, () -> fakeClockNanos[0]);
            PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
            Gdx.input = polling;

            var config = new KeyboardConfig(Mode.BEAT_7K, true);
            Arrays.fill(config.getKeyAssign(), -1);
            config.getKeyAssign()[0] = Keys.Z; // scan 0x2C
            config.getKeyAssign()[1] = Keys.S; // scan 0x1F
            config.getKeyAssign()[2] = Keys.X; // scan 0x2D
            config.getKeyAssign()[3] = Keys.D; // scan 0x20
            config.setDuration(0);
            config.getMouseScratchConfig().setMouseScratchEnabled(false);

            BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(config);
            KeyBoardInputProcesseor keyboard = input.getKeyBoardInputProcesseor();

            fakeClockNanos[0] = origin * 1000L;
            input.setStartTime(origin);
            input.beginKeyboardJudge(null, false);
            long ep = rawQueue.currentEpoch();

            // Push multi-lane chord arriving out of lane-index order within one 1ms poll window
            rawQueue.offerRawScancode(0x20, Keys.D, true,  (origin + 100L) * 1000L, ep); // lane 3 @ 100us
            rawQueue.offerRawScancode(0x2C, Keys.Z, true,  (origin + 250L) * 1000L, ep); // lane 0 @ 250us
            rawQueue.offerRawScancode(0x2D, Keys.X, true,  (origin + 400L) * 1000L, ep); // lane 2 @ 400us
            rawQueue.offerRawScancode(0x20, Keys.D, false, (origin + 600L) * 1000L, ep); // lane 3 UP @ 600us
            rawQueue.offerRawScancode(0x1F, Keys.S, true,  (origin + 750L) * 1000L, ep); // lane 1 @ 750us

            keyboard.poll(1_000L, origin);

            var batch = new KeyboardJudgeQueue.Batch();
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 5, "All 5 chord edges drained in one poll, got " + batch.size);
            int[] expectedLanes = {3, 0, 2, 3, 1};
            boolean[] expectedPressed = {true, true, true, false, true};
            long[] expectedTimes = {100L, 250L, 400L, 600L, 750L};
            for (int i = 0; i < 5; i++) {
                check(batch.keys[i] == expectedLanes[i]
                        && batch.pressed[i] == expectedPressed[i]
                        && batch.times[i] == expectedTimes[i],
                        "Chronological chord mismatch at " + i + ": lane=" + batch.keys[i]
                                + " pressed=" + batch.pressed[i] + " time=" + batch.times[i]);
            }

            // ReplayData .brd compression & restore parity check
            var replay = new ReplayData();
            replay.keyboardEventKeys = input.getKeyboardReplayKeys();
            replay.keylog = input.getKeyInputLog();
            check(replay.keylog.length == 5, "KeyInputLog captured all 5 chronological edges");
            replay.shrink();
            var json = new Json();
            var restored = json.fromJson(ReplayData.class, json.toJson(replay));
            check(restored.validate() && restored.keylog.length == 5, "Compressed replay valid with 5 edges");
            for (int i = 0; i < 5; i++) {
                check(restored.keylog[i].getKeycode() == expectedLanes[i]
                        && restored.keylog[i].isPressed() == expectedPressed[i]
                        && restored.keylog[i].getTime() == expectedTimes[i],
                        "Replay parity at index " + i);
            }

            // Preemption lower-bound monotonic clamp + future upper-bound clamp
            rawQueue.offerRawScancode(0x2C, Keys.Z, false, (origin + 700L) * 1000L, ep); // earlier than 750us!
            rawQueue.offerRawScancode(0x1F, Keys.S, false, (origin + 2_500L) * 1000L, ep); // ahead of microtime=2000us!
            keyboard.poll(2_000L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 2, "Clamped edges delivered");
            check(batch.keys[0] == 0 && !batch.pressed[0] && batch.times[0] == 750L,
                    "Late arrival clamped up to lastDispatchedMicro=750, got " + batch.times[0]);
            check(batch.keys[1] == 1 && !batch.pressed[1] && batch.times[1] == 2_000L,
                    "Future arrival clamped down to microtime=2000, got " + batch.times[1]);

            // Release X so all keys are up
            rawQueue.offerRawScancode(0x2D, Keys.X, false, (origin + 2_100L) * 1000L, ep);
            keyboard.poll(2_500L, origin);
            input.getKeyboardJudgeQueue().drain(batch);

            // Duration chatter collapse + deferred release ordering (no regression!)
            config.setDuration(10); // 10ms = 10_000us
            keyboard.setConfig(config);
            input.setStartTime(origin);
            input.beginKeyboardJudge(null, false);
            ep = rawQueue.currentEpoch();

            rawQueue.offerRawScancode(0x2C, Keys.Z, true,  (origin + 10_000L) * 1000L, ep);
            rawQueue.offerRawScancode(0x2C, Keys.Z, false, (origin + 12_000L) * 1000L, ep);
            rawQueue.offerRawScancode(0x2C, Keys.Z, true,  (origin + 13_000L) * 1000L, ep);
            rawQueue.offerRawScancode(0x2C, Keys.Z, false, (origin + 14_000L) * 1000L, ep);
            keyboard.poll(15_000L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 1 && batch.keys[0] == 0 && batch.pressed[0] && batch.times[0] == 10_000L,
                    "Duration accepts initial DOWN and defers chatter bounce");

            // Another lane presses at 16_000us while lane 0 is deferred until 20_000us
            rawQueue.offerRawScancode(0x1F, Keys.S, true, (origin + 16_000L) * 1000L, ep);
            keyboard.poll(17_000L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 1 && batch.keys[0] == 1 && batch.pressed[0] && batch.times[0] == 16_000L,
                    "Unaffected lane fires normally during another lane's duration window");

            // At 20_500us duration expires (eligible at 20_000us): collapsed UP fires at 20_000us (NOT 14_000us!)
            keyboard.poll(20_500L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 1 && batch.keys[0] == 0 && !batch.pressed[0] && batch.times[0] == 20_000L,
                    "Deferred release fires at eligibleMicro=20_000us without regressing below 16_000us, got "
                            + (batch.size > 0 ? batch.times[0] : -1));

            // setStartTime() origin jump discards pre-song queued events and preserves held key release
            config.setDuration(0);
            keyboard.setConfig(config);
            input.setStartTime(origin);
            input.beginKeyboardJudge(null, false);
            ep = rawQueue.currentEpoch();
            // Press and hold lane 0 (Z) before song start
            rawQueue.offerRawScancode(0x2C, Keys.Z, true, (origin + 30_000L) * 1000L, ep);
            keyboard.poll(31_000L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 1 && input.getKeyState(0), "Lane 0 held before song start");
            // Queue a pre-song press on lane 2 (X) that has NOT been polled yet
            rawQueue.offerRawScancode(0x2D, Keys.X, true, (origin + 31_500L) * 1000L, ep);
            // Song starts with new origin!
            long songOrigin = 5_000_000L;
            fakeClockNanos[0] = songOrigin * 1000L;
            input.setStartTime(songOrigin);
            input.beginKeyboardJudge(null, false);
            long songEp = rawQueue.currentEpoch();
            // Poll right after song start: pre-song D dropped (arrival < clearWatermark), held Z releases cleanly at 500us
            rawQueue.offerRawScancode(0x20, Keys.D, true, (origin + 31_800L) * 1000L, ep); // pre-clear MAKE -> dropped!
            rawQueue.offerRawScancode(0x2C, Keys.Z, false, (songOrigin + 500L) * 1000L, songEp);
            keyboard.poll(1_000L, songOrigin);
            input.getKeyboardJudgeQueue().drain(batch);
            boolean sawLane3 = false;
            boolean sawLane0Up = false;
            for (int i = 0; i < batch.size; i++) {
                if (batch.keys[i] == 3) sawLane3 = true;
                if (batch.keys[i] == 0 && !batch.pressed[i] && batch.times[i] == 500L) sawLane0Up = true;
            }
            check(!sawLane3, "Stale pre-song event dropped after setStartTime");
            check(sawLane0Up, "Held key from before setStartTime releases cleanly at 500us");

            // Same-timestamp simultaneous chord (equal timestamps allowed, non-decreasing) + percentile stats
            fakeClockNanos[0] = (songOrigin + 1_500L) * 1000L;
            rawQueue.bumpEpochAndResetSuppressHeld(null, null, null);
            rawQueue.configure(config.getKeyAssign(), fakeClockNanos[0]);
            keyboard.resetWindowInput();
            input.resetAllKeyState();
            input.setStartTime(songOrigin);
            input.beginKeyboardJudge(null, false);
            long eqEp = rawQueue.currentSessionEpoch();
            long chordNanos = (songOrigin + 2_000L) * 1000L;
            rawQueue.offerRawScancode(0x2C, Keys.Z, true, chordNanos, eqEp);
            rawQueue.offerRawScancode(0x1F, Keys.S, true, chordNanos, eqEp);
            rawQueue.offerRawScancode(0x20, Keys.D, true, chordNanos, eqEp);
            keyboard.poll(2_500L, songOrigin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 3 && batch.times[0] == 2_000L && batch.times[1] == 2_000L && batch.times[2] == 2_000L,
                    "Simultaneous chord preserves equal non-decreasing timestamps, got size=" + batch.size);

            // Cross-key duration backlog: eligibleMicro > microtime must stay queued, NEVER dispatched early!
            fakeClockNanos[0] = (songOrigin + 5_000L) * 1000L;
            config.setDuration(10); // 10ms = 10_000us
            keyboard.setConfig(config);
            input.setStartTime(songOrigin);
            input.beginKeyboardJudge(null, false);
            // Release previously held keys first via fresh clear
            rawQueue.bumpEpochAndResetSuppressHeld(null, null, null);
            rawQueue.configure(config.getKeyAssign(), (songOrigin + 5_000L) * 1000L);
            keyboard.resetWindowInput();
            input.resetAllKeyState();
            input.beginKeyboardJudge(null, false);
            long durEp = rawQueue.currentSessionEpoch();
            rawQueue.offerRawScancode(0x2C, Keys.Z, true,  (songOrigin + 10_000L) * 1000L, durEp);
            rawQueue.offerRawScancode(0x2C, Keys.Z, false, (songOrigin + 11_000L) * 1000L, durEp);
            rawQueue.offerRawScancode(0x1F, Keys.S, true,  (songOrigin + 12_000L) * 1000L, durEp);
            // Poll at 15_000us (< 20_000us eligibleMicro for Z release): Z UP must stay queued, S DOWN dispatches!
            keyboard.poll(15_000L, songOrigin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 2 && batch.keys[0] == 0 && batch.pressed[0] && batch.times[0] == 10_000L
                    && batch.keys[1] == 1 && batch.pressed[1] && batch.times[1] == 12_000L,
                    "Duration-deferred Z UP stays queued when eligibleMicro > microtime while S DOWN dispatches");
            // Poll at 19_999us: STILL < 20_000us -> must NOT dispatch early!
            keyboard.poll(19_999L, songOrigin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 0, "Deferred edge must never dispatch early at eligibleMicro - 1");
            // Poll at 20_000us: NOW eligible -> dispatches cleanly at 20_000us!
            keyboard.poll(20_000L, songOrigin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 1 && batch.keys[0] == 0 && !batch.pressed[0] && batch.times[0] == 20_000L,
                    "Deferred edge dispatches at exact eligibleMicro boundary");

            // Verify raw->poll latency percentile histogram tracks samples monotonically
            var stats = rawQueue.statsSnapshot();
            check(stats.pollDelayCount() > 0 && stats.pollDelayP50UpperUs() <= stats.pollDelayP95UpperUs()
                    && stats.pollDelayP95UpperUs() <= stats.pollDelayP99UpperUs(),
                    "Raw-to-poll latency percentile buckets monotonic and non-empty");
        } finally {
            Gdx.input = previousInput;
        }
    }

    private static void testHeldDigitUnblockUnderRawQueue() throws Exception {
        Input previousInput = Gdx.input;
        try {
            long origin = 2_000_000L;
            long[] fakeClockNanos = { origin * 1000L };
            var rawQueue = new RawKeyboardQueue(RawKeyboardQueue.DEFAULT_CAPACITY, () -> fakeClockNanos[0]);
            PollingLwjgl3Input polling = KeyboardQueueTestSupport.headlessRawPollingInput(rawQueue);
            Gdx.input = polling;

            var config = new KeyboardConfig(Mode.BEAT_7K, true);
            Arrays.fill(config.getKeyAssign(), -1);
            config.getKeyAssign()[0] = Keys.NUM_1; // scan 0x02
            config.setDuration(0);
            config.getMouseScratchConfig().setMouseScratchEnabled(false);

            BMSPlayerInputProcessor input = KeyboardQueueTestSupport.input(config);
            KeyBoardInputProcesseor keyboard = input.getKeyBoardInputProcesseor();

            // Simulate NUM_1 physically held in GLFW snapshot when entering livePlay
            var keysField = PollingLwjgl3Input.class.getDeclaredField("keys");
            keysField.setAccessible(true);
            var publishedKeys = (java.util.concurrent.atomic.AtomicIntegerArray) keysField.get(polling);
            publishedKeys.set(Keys.NUM_1, 1);

            keyboard.setShortcutContext(new PlayerConfig(), MainStateType.PLAY, true);
            input.setStartTime(2_000_000L);
            input.beginKeyboardJudge(null, false);

            // Also simulate RawKeyboardQueue suppressing held NUM_1 on activation
            boolean[] osHeld = new boolean[SCANCODE_TABLE_SIZE];
            int[] scanToGdx = new int[SCANCODE_TABLE_SIZE];
            osHeld[0x002] = true;
            scanToGdx[0x002] = Keys.NUM_1;
            long ep = rawQueue.bumpEpochAndResetSuppressHeld(osHeld, scanToGdx, null);

            // Repeat MAKE while held must not trigger note
            rawQueue.offerRawScancode(0x002, Keys.NUM_1, true, (origin + 100L) * 1000L, ep);
            keyboard.poll(200L, origin);
            var batch = new KeyboardJudgeQueue.Batch();
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 0, "Held digit at entry produces zero notes");

            // Physical BREAK unblocks heldDigitsAtEntry AND fresh tap in same FIFO succeeds
            publishedKeys.set(Keys.NUM_1, 0);
            rawQueue.offerRawScancode(0x002, Keys.NUM_1, false, (origin + 300L) * 1000L, ep);
            rawQueue.offerRawScancode(0x002, Keys.NUM_1, true,  (origin + 450L) * 1000L, ep);
            rawQueue.offerRawScancode(0x002, Keys.NUM_1, false, (origin + 600L) * 1000L, ep);
            keyboard.poll(800L, origin);
            input.getKeyboardJudgeQueue().drain(batch);
            check(batch.size == 2 && batch.keys[0] == 0 && batch.pressed[0] && batch.times[0] == 450L
                    && batch.keys[1] == 0 && !batch.pressed[1] && batch.times[1] == 600L,
                    "Physical release unblocks heldDigitsAtEntry and accepts fresh tap, got size=" + batch.size);
        } finally {
            Gdx.input = previousInput;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
