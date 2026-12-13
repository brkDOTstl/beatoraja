package bms.player.beatoraja.input;

import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.ReplayData;

/** Replays retain mutable KeyInputLog references after the next chart starts. */
public final class KeyLoggerLifecycleTest {
    public static void main(String[] args) throws Exception {
        var input = KeyboardQueueTestSupport.input(new KeyboardConfig());
        input.setKeyLogMarginTime(37);
        input.setStartTime(1);
        var pool = poolOf(input);
        var unused = pool[2];
        play(input, 100_000, 0, 2);
        var first = input.getKeyInputLog();
        play(input, 200_000, 1, 2);
        var longer = input.getKeyInputLog();
        check(first.length == 2 && longer.length == 4 && first[0] == longer[0], "Overlapping snapshots");
        check(longer[2] == unused, "Appending after a snapshot should still use the pool");
        input.setStartTime(0);
        check(input.getKeyInputLog().length == 4, "Stopping keeps the replay available");

        var spare = pool[4];
        input.setStartTime(2);
        check(input.getKeyInputLog().length == 0, "New song starts empty");
        check(pool[4] == spare, "New song must not replace unexported slots");
        play(input, 300_000, 2, pool.length + 2);
        var replay = new ReplayData();
        replay.keylog = input.getKeyInputLog();
        check(replay.keylog.length == pool.length + 2, "Overflow must not truncate edges");
        for (int i = 0; i < pool.length; i++) {
            check(replay.keylog[i] == pool[i], "The new song must restart at pool slot zero");
        }

        input.setStartTime(3);
        play(input, 400_000, 3, 2);
        // Only this prefix escapes. Later events should remain reusable.
        var prefix = input.getKeyInputLog();
        var tail = pool[2];
        play(input, 500_000, 4, 2);
        input.setStartTime(4);
        check(pool[2] == tail, "Unexported tail remains reusable");
        var unexported = pool[0];
        play(input, 600_000, 5, 4);
        input.setStartTime(5);
        check(pool[0] == unexported, "An abandoned song needs no replacement logs");
        play(input, 700_000, 6, 4);

        verify(first, 0, 100_000, 0, 2);
        verify(longer, 0, 100_000, 0, 2);
        verify(longer, 2, 200_000, 1, 2);
        verify(prefix, 0, 400_000, 3, 2);
        replay.shrink();
        check(replay.validate() && replay.keylog.length == pool.length + 2, "Older replay must still round-trip");
        verify(replay.keylog, 0, 300_000, 2, pool.length + 2);
        System.out.println("KeyLoggerLifecycleTest passed");
    }

    private static void play(BMSPlayerInputProcessor input, long base, int key, int count) {
        for (int i = 0; i < count; i++) input.keyboardKeyChanged(base + i, key, (i & 1) == 0);
    }

    private static void verify(KeyInputLog[] log, int start, long base, int key, int count) {
        for (int i = 0; i < count; i++) {
            var event = log[start + i];
            check(event.getTime() == base + i - 37_000 && event.getKeycode() == key
                    && event.isPressed() == ((i & 1) == 0), "Retained replay changed");
        }
    }

    private static KeyInputLog[] poolOf(BMSPlayerInputProcessor input) throws Exception {
        var field = BMSPlayerInputProcessor.class.getDeclaredField("keylog");
        field.setAccessible(true);
        var logger = field.get(input);
        var pool = logger.getClass().getDeclaredField("logpool");
        pool.setAccessible(true);
        return (KeyInputLog[]) pool.get(logger);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
