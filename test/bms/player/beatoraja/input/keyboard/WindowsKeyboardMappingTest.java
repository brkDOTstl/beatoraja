package bms.player.beatoraja.input.keyboard;

import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.utils.Json;
import bms.model.Mode;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import org.lwjgl.glfw.GLFW;

/** Platform-gated fixed aliases, without a window or Windows DLLs. */
public final class WindowsKeyboardMappingTest {
    public static void main(String[] args) throws Exception {
        check(WindowsConversionKeyDiagnostics.isRelevant(0x79, Keys.UNKNOWN)
                && WindowsConversionKeyDiagnostics.isRelevant(0x7b, Keys.UNKNOWN)
                && WindowsConversionKeyDiagnostics.isRelevant(0, WindowsKeyboardMapping.CONVERT)
                && !WindowsConversionKeyDiagnostics.isRelevant(0x179, Keys.UNKNOWN)
                && !WindowsConversionKeyDiagnostics.isRelevant(0x1e, Keys.A),
                "Diagnose conversion scancodes even if mapping failed, without tracking normal typing");
        check(WindowsConversionKeyDiagnostics.callbackDetails(-1, 0x79, 245, 1, 0).equals(
                "glfwKey=-1, scan=0x79, logicalKey=245, action=1, mods=0"),
                "Diagnostic payload contains numeric routing metadata only");
        var input = KeyboardQueueTestSupport.allocate(PollingLwjgl3Input.class);
        KeyboardQueueTestSupport.set(input, PollingLwjgl3Input.class, "windowsKeyboard", true);
        check(WindowsKeyboardMapping.RO == 240 && WindowsKeyboardMapping.YEN == 73, "Stable IDs; keep legacy Backslash");
        int ro = WindowsKeyboardMapping.resolve(true, GLFW.GLFW_KEY_UNKNOWN, 0x73);
        int yen = WindowsKeyboardMapping.resolve(true, GLFW.GLFW_KEY_UNKNOWN, 0x7d);
        check(input.getGdxKeyCode(ro) == WindowsKeyboardMapping.RO
                && input.getGdxKeyCode(yen) == WindowsKeyboardMapping.YEN, "Same aliases for libGDX and FIFO");
        check(ro != yen && ro != GLFW.GLFW_KEY_WORLD_2, "Ro, Yen and existing ISO World 2 are distinct");
        for (int key = GLFW.GLFW_KEY_SPACE; key <= GLFW.GLFW_KEY_LAST; key++) {
            check(WindowsKeyboardMapping.resolve(true, key, 0x73) == key
                    && WindowsKeyboardMapping.resolve(true, key, 0x7d) == key
                    && WindowsKeyboardMapping.resolve(true, key, 0x7b) == key
                    && WindowsKeyboardMapping.resolve(true, key, 0x79) == key, "Never replace a known GLFW key");
        }
        for (int scan : new int[]{0x73, 0x7d, 0x7b, 0x79}) check(
                WindowsKeyboardMapping.resolve(false, GLFW.GLFW_KEY_UNKNOWN, scan) == GLFW.GLFW_KEY_UNKNOWN,
                "Other platforms keep their existing key mapping");
        for (int scan : new int[]{-1, 0, 0x3a, 0x56, 0x173, 0x17d, 0x17b, 0x179, 0x10073, Integer.MAX_VALUE}) check(
                WindowsKeyboardMapping.resolve(true, GLFW.GLFW_KEY_UNKNOWN, scan) == GLFW.GLFW_KEY_UNKNOWN,
                "Do not alias arbitrary/extended/invalid scancodes");
        check(WindowsKeyboardMapping.keyName(true, 240).equals("JIS Ro")
                && WindowsKeyboardMapping.keyName(true, 73).equals("Yen/\\"), "Distinct compact labels");
        check(java.util.Objects.equals(WindowsKeyboardMapping.keyName(false, 240), Keys.toString(240))
                && java.util.Objects.equals(WindowsKeyboardMapping.keyName(false, 73), Keys.toString(73)), "Other OS labels unchanged");
        var config = new KeyboardConfig(Mode.BEAT_7K, true);
        config.getKeyAssign()[0] = WindowsKeyboardMapping.RO;
        config.getKeyAssign()[1] = WindowsKeyboardMapping.YEN;
        config.getKeyAssign()[2] = Keys.Z;
        int nonconvert = input.getGdxKeyCode(WindowsKeyboardMapping.resolve(true, GLFW.GLFW_KEY_UNKNOWN, 0x7b));
        int convert = input.getGdxKeyCode(WindowsKeyboardMapping.resolve(true, GLFW.GLFW_KEY_UNKNOWN, 0x79));
        check(nonconvert == WindowsKeyboardMapping.NONCONVERT && convert == WindowsKeyboardMapping.CONVERT
                && nonconvert != convert && Keys.toString(nonconvert) == null && Keys.toString(convert) == null,
                "Conversion keys have stable IDs outside the existing libGDX names");
        check(input.getGdxKeyCode(GLFW.GLFW_KEY_CAPS_LOCK) == Keys.CAPS_LOCK, "Caps Lock remains native");
        config.getKeyAssign()[3] = nonconvert;
        config.getKeyAssign()[4] = convert;
        config.setStart(240);
        config.setSelect(73);
        var json = new Json();
        var loaded = json.fromJson(KeyboardConfig.class, json.toJson(config));
        check(java.util.Arrays.equals(config.getKeyAssign(), loaded.getKeyAssign())
                && loaded.getStart() == 240 && loaded.getSelect() == 73, "Config keeps numeric IDs without migration");
        var player = new PlayerConfig();
        check(player.setShortcutBinding(KeyboardShortcut.SEARCH, nonconvert)
                && player.setShortcutBinding(KeyboardShortcut.SORT, convert), "Both IDs are valid Shortcut Keys");
        var restored = json.fromJson(PlayerConfig.class, json.toJson(player));
        restored.validate();
        check(restored.getShortcutBinding(KeyboardShortcut.SEARCH) == nonconvert
                && restored.getShortcutBinding(KeyboardShortcut.SORT) == convert, "Shortcut config round trip");

        // Phase 7F.6: resolveImeFallback (Windows PS/2 Set-1 physical scancodes when IME sends GLFW_KEY_UNKNOWN)
        int[][] imeScancodes = {
                // Letters A-Z
                {0x1E, GLFW.GLFW_KEY_A}, {0x30, GLFW.GLFW_KEY_B}, {0x2E, GLFW.GLFW_KEY_C}, {0x20, GLFW.GLFW_KEY_D},
                {0x12, GLFW.GLFW_KEY_E}, {0x21, GLFW.GLFW_KEY_F}, {0x22, GLFW.GLFW_KEY_G}, {0x23, GLFW.GLFW_KEY_H},
                {0x17, GLFW.GLFW_KEY_I}, {0x24, GLFW.GLFW_KEY_J}, {0x25, GLFW.GLFW_KEY_K}, {0x26, GLFW.GLFW_KEY_L},
                {0x32, GLFW.GLFW_KEY_M}, {0x31, GLFW.GLFW_KEY_N}, {0x18, GLFW.GLFW_KEY_O}, {0x19, GLFW.GLFW_KEY_P},
                {0x10, GLFW.GLFW_KEY_Q}, {0x13, GLFW.GLFW_KEY_R}, {0x1F, GLFW.GLFW_KEY_S}, {0x14, GLFW.GLFW_KEY_T},
                {0x16, GLFW.GLFW_KEY_U}, {0x2F, GLFW.GLFW_KEY_V}, {0x11, GLFW.GLFW_KEY_W}, {0x2D, GLFW.GLFW_KEY_X},
                {0x15, GLFW.GLFW_KEY_Y}, {0x2C, GLFW.GLFW_KEY_Z},
                // Digits 0-9
                {0x0B, GLFW.GLFW_KEY_0}, {0x02, GLFW.GLFW_KEY_1}, {0x03, GLFW.GLFW_KEY_2}, {0x04, GLFW.GLFW_KEY_3},
                {0x05, GLFW.GLFW_KEY_4}, {0x06, GLFW.GLFW_KEY_5}, {0x07, GLFW.GLFW_KEY_6}, {0x08, GLFW.GLFW_KEY_7},
                {0x09, GLFW.GLFW_KEY_8}, {0x0A, GLFW.GLFW_KEY_9},
                // Space & punctuation
                {0x39, GLFW.GLFW_KEY_SPACE}, {0x0C, GLFW.GLFW_KEY_MINUS}, {0x0D, GLFW.GLFW_KEY_EQUAL},
                {0x1A, GLFW.GLFW_KEY_LEFT_BRACKET}, {0x1B, GLFW.GLFW_KEY_RIGHT_BRACKET},
                {0x27, GLFW.GLFW_KEY_SEMICOLON}, {0x28, GLFW.GLFW_KEY_APOSTROPHE},
                {0x29, GLFW.GLFW_KEY_GRAVE_ACCENT}, {0x2B, GLFW.GLFW_KEY_BACKSLASH},
                {0x33, GLFW.GLFW_KEY_COMMA}, {0x34, GLFW.GLFW_KEY_PERIOD}, {0x35, GLFW.GLFW_KEY_SLASH},
                // Modifiers
                {0x2A, GLFW.GLFW_KEY_LEFT_SHIFT}, {0x36, GLFW.GLFW_KEY_RIGHT_SHIFT},
                {0x1D, GLFW.GLFW_KEY_LEFT_CONTROL}, {0x11D, GLFW.GLFW_KEY_RIGHT_CONTROL},
                {0x38, GLFW.GLFW_KEY_LEFT_ALT}, {0x138, GLFW.GLFW_KEY_RIGHT_ALT},
                // Function keys F1-F12
                {0x3B, GLFW.GLFW_KEY_F1}, {0x3C, GLFW.GLFW_KEY_F2}, {0x3D, GLFW.GLFW_KEY_F3}, {0x3E, GLFW.GLFW_KEY_F4},
                {0x3F, GLFW.GLFW_KEY_F5}, {0x40, GLFW.GLFW_KEY_F6}, {0x41, GLFW.GLFW_KEY_F7}, {0x42, GLFW.GLFW_KEY_F8},
                {0x43, GLFW.GLFW_KEY_F9}, {0x44, GLFW.GLFW_KEY_F10}, {0x57, GLFW.GLFW_KEY_F11}, {0x58, GLFW.GLFW_KEY_F12},
                // Numpad
                {0x52, GLFW.GLFW_KEY_KP_0}, {0x4F, GLFW.GLFW_KEY_KP_1}, {0x50, GLFW.GLFW_KEY_KP_2},
                {0x51, GLFW.GLFW_KEY_KP_3}, {0x4B, GLFW.GLFW_KEY_KP_4}, {0x4C, GLFW.GLFW_KEY_KP_5},
                {0x4D, GLFW.GLFW_KEY_KP_6}, {0x47, GLFW.GLFW_KEY_KP_7}, {0x48, GLFW.GLFW_KEY_KP_8},
                {0x49, GLFW.GLFW_KEY_KP_9}, {0x53, GLFW.GLFW_KEY_KP_DECIMAL}, {0x4A, GLFW.GLFW_KEY_KP_SUBTRACT},
                {0x4E, GLFW.GLFW_KEY_KP_ADD}, {0x37, GLFW.GLFW_KEY_KP_MULTIPLY}, {0x135, GLFW.GLFW_KEY_KP_DIVIDE}
        };
        for (int[] pair : imeScancodes) {
            int scan = pair[0];
            int expectedGlfw = pair[1];
            check(WindowsKeyboardMapping.resolveImeFallback(true, GLFW.GLFW_KEY_UNKNOWN, scan) == expectedGlfw,
                    "IME fallback Windows scan 0x" + Integer.toHexString(scan) + " -> " + expectedGlfw);
            check(WindowsKeyboardMapping.resolveImeFallback(false, GLFW.GLFW_KEY_UNKNOWN, scan) == GLFW.GLFW_KEY_UNKNOWN,
                    "IME fallback non-Windows must passthrough UNKNOWN for scan 0x" + Integer.toHexString(scan));
            check(WindowsKeyboardMapping.resolveImeFallback(true, GLFW.GLFW_KEY_Z, scan) == GLFW.GLFW_KEY_Z,
                    "IME fallback must never override known GLFW key for scan 0x" + Integer.toHexString(scan));
        }
        // Excluded scancodes: CapsLock (0x3A), OEM_102 (0x56), Enter (0x1C), Backspace (0x0E), Escape (0x01), Tab (0x0F), arrows, Delete, invalid
        for (int excluded : new int[]{ -1, 0, 0x3A, 0x56, 0x1C, 0x0E, 0x01, 0x0F, 0x148, 0x150, 0x14B, 0x14D, 0x153, 0x11E }) {
            int resolved = WindowsKeyboardMapping.resolveImeFallback(true, GLFW.GLFW_KEY_UNKNOWN, excluded);
            check(resolved == GLFW.GLFW_KEY_UNKNOWN && input.getGdxKeyCode(resolved) == Keys.UNKNOWN,
                    "IME fallback must keep excluded scan 0x" + Integer.toHexString(excluded) + " as UNKNOWN");
        }
        System.out.println("WindowsKeyboardMappingTest passed (fixed aliases, known-key/other-OS isolation, names, config, and 7F.6 IME scancode fallback)");
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
