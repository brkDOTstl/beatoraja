package bms.player.beatoraja.input.keyboard;

import com.badlogic.gdx.Input.Keys;
import org.lwjgl.glfw.GLFW;

/** Fixed aliases for JIS keys missing from GLFW's Windows scancode table. */
public final class WindowsKeyboardMapping {
    public static final int RO = Keys.WORLD_1;
    static final int YEN = Keys.BACKSLASH;
    public static final int NONCONVERT = 244;
    public static final int CONVERT = 245;
    private static final int RO_SCAN = 0x73, YEN_SCAN = 0x7d, NONCONVERT_SCAN = 0x7b, CONVERT_SCAN = 0x79;

    // Private callback codes, never sent to GLFW. They preserve libGDX's usual event queue and held state.
    private static final int NONCONVERT_CALLBACK = -2, CONVERT_CALLBACK = -3;

    private WindowsKeyboardMapping() { }

    public static int resolve(boolean windows, int key, int scancode) {
        if (!windows || key != GLFW.GLFW_KEY_UNKNOWN) return key;
        // Do not mask extended bits: unrelated extended keys must not become JIS keys.
        return switch (scancode) {
            case RO_SCAN -> GLFW.GLFW_KEY_WORLD_1;
            case YEN_SCAN -> GLFW.GLFW_KEY_BACKSLASH;
            case NONCONVERT_SCAN -> NONCONVERT_CALLBACK;
            case CONVERT_SCAN -> CONVERT_CALLBACK;
            default -> key;
        };
    }

    /**
     * Resolves Windows PS/2 Set-1 physical scancodes when a CJK IME emits {@code VK_PROCESSKEY}
     * ({@code GLFW_KEY_UNKNOWN}), while preserving {@link #resolve(boolean, int, int)} behavior and
     * leaving CapsLock, OEM_102, and IME composition/navigation keys untouched.
     */
    public static int resolveImeFallback(boolean windows, int key, int scancode) {
        int resolved = resolve(windows, key, scancode);
        if (resolved != GLFW.GLFW_KEY_UNKNOWN || !windows || scancode <= 0) return resolved;
        return switch (scancode) {
            // Letters A-Z
            case 0x1E -> GLFW.GLFW_KEY_A;
            case 0x30 -> GLFW.GLFW_KEY_B;
            case 0x2E -> GLFW.GLFW_KEY_C;
            case 0x20 -> GLFW.GLFW_KEY_D;
            case 0x12 -> GLFW.GLFW_KEY_E;
            case 0x21 -> GLFW.GLFW_KEY_F;
            case 0x22 -> GLFW.GLFW_KEY_G;
            case 0x23 -> GLFW.GLFW_KEY_H;
            case 0x17 -> GLFW.GLFW_KEY_I;
            case 0x24 -> GLFW.GLFW_KEY_J;
            case 0x25 -> GLFW.GLFW_KEY_K;
            case 0x26 -> GLFW.GLFW_KEY_L;
            case 0x32 -> GLFW.GLFW_KEY_M;
            case 0x31 -> GLFW.GLFW_KEY_N;
            case 0x18 -> GLFW.GLFW_KEY_O;
            case 0x19 -> GLFW.GLFW_KEY_P;
            case 0x10 -> GLFW.GLFW_KEY_Q;
            case 0x13 -> GLFW.GLFW_KEY_R;
            case 0x1F -> GLFW.GLFW_KEY_S;
            case 0x14 -> GLFW.GLFW_KEY_T;
            case 0x16 -> GLFW.GLFW_KEY_U;
            case 0x2F -> GLFW.GLFW_KEY_V;
            case 0x11 -> GLFW.GLFW_KEY_W;
            case 0x2D -> GLFW.GLFW_KEY_X;
            case 0x15 -> GLFW.GLFW_KEY_Y;
            case 0x2C -> GLFW.GLFW_KEY_Z;
            // Digits 0-9
            case 0x0B -> GLFW.GLFW_KEY_0;
            case 0x02 -> GLFW.GLFW_KEY_1;
            case 0x03 -> GLFW.GLFW_KEY_2;
            case 0x04 -> GLFW.GLFW_KEY_3;
            case 0x05 -> GLFW.GLFW_KEY_4;
            case 0x06 -> GLFW.GLFW_KEY_5;
            case 0x07 -> GLFW.GLFW_KEY_6;
            case 0x08 -> GLFW.GLFW_KEY_7;
            case 0x09 -> GLFW.GLFW_KEY_8;
            case 0x0A -> GLFW.GLFW_KEY_9;
            // Space & Punctuation
            case 0x39 -> GLFW.GLFW_KEY_SPACE;
            case 0x0C -> GLFW.GLFW_KEY_MINUS;
            case 0x0D -> GLFW.GLFW_KEY_EQUAL;
            case 0x1A -> GLFW.GLFW_KEY_LEFT_BRACKET;
            case 0x1B -> GLFW.GLFW_KEY_RIGHT_BRACKET;
            case 0x27 -> GLFW.GLFW_KEY_SEMICOLON;
            case 0x28 -> GLFW.GLFW_KEY_APOSTROPHE;
            case 0x29 -> GLFW.GLFW_KEY_GRAVE_ACCENT;
            case 0x2B -> GLFW.GLFW_KEY_BACKSLASH;
            case 0x33 -> GLFW.GLFW_KEY_COMMA;
            case 0x34 -> GLFW.GLFW_KEY_PERIOD;
            case 0x35 -> GLFW.GLFW_KEY_SLASH;
            // Modifiers
            case 0x2A -> GLFW.GLFW_KEY_LEFT_SHIFT;
            case 0x36 -> GLFW.GLFW_KEY_RIGHT_SHIFT;
            case 0x1D -> GLFW.GLFW_KEY_LEFT_CONTROL;
            case 0x11D -> GLFW.GLFW_KEY_RIGHT_CONTROL;
            case 0x38 -> GLFW.GLFW_KEY_LEFT_ALT;
            case 0x138 -> GLFW.GLFW_KEY_RIGHT_ALT;
            // Function keys F1-F12
            case 0x3B -> GLFW.GLFW_KEY_F1;
            case 0x3C -> GLFW.GLFW_KEY_F2;
            case 0x3D -> GLFW.GLFW_KEY_F3;
            case 0x3E -> GLFW.GLFW_KEY_F4;
            case 0x3F -> GLFW.GLFW_KEY_F5;
            case 0x40 -> GLFW.GLFW_KEY_F6;
            case 0x41 -> GLFW.GLFW_KEY_F7;
            case 0x42 -> GLFW.GLFW_KEY_F8;
            case 0x43 -> GLFW.GLFW_KEY_F9;
            case 0x44 -> GLFW.GLFW_KEY_F10;
            case 0x57 -> GLFW.GLFW_KEY_F11;
            case 0x58 -> GLFW.GLFW_KEY_F12;
            // Numpad
            case 0x52 -> GLFW.GLFW_KEY_KP_0;
            case 0x4F -> GLFW.GLFW_KEY_KP_1;
            case 0x50 -> GLFW.GLFW_KEY_KP_2;
            case 0x51 -> GLFW.GLFW_KEY_KP_3;
            case 0x4B -> GLFW.GLFW_KEY_KP_4;
            case 0x4C -> GLFW.GLFW_KEY_KP_5;
            case 0x4D -> GLFW.GLFW_KEY_KP_6;
            case 0x47 -> GLFW.GLFW_KEY_KP_7;
            case 0x48 -> GLFW.GLFW_KEY_KP_8;
            case 0x49 -> GLFW.GLFW_KEY_KP_9;
            case 0x53 -> GLFW.GLFW_KEY_KP_DECIMAL;
            case 0x4A -> GLFW.GLFW_KEY_KP_SUBTRACT;
            case 0x4E -> GLFW.GLFW_KEY_KP_ADD;
            case 0x37 -> GLFW.GLFW_KEY_KP_MULTIPLY;
            case 0x135 -> GLFW.GLFW_KEY_KP_DIVIDE;
            default -> key;
        };
    }

    public static int conversionKey(int callbackCode) {
        return switch (callbackCode) {
            case NONCONVERT_CALLBACK -> NONCONVERT;
            case CONVERT_CALLBACK -> CONVERT;
            default -> Keys.UNKNOWN;
        };
    }

    public static boolean isConversionKey(int key) {
        return key == NONCONVERT || key == CONVERT;
    }

    public static int aliasBit(boolean windows, int key) {
        if (!windows) return 0;
        return switch (key) {
            case RO -> 1;
            case YEN -> 2;
            case NONCONVERT -> 4;
            case CONVERT -> 8;
            default -> 0;
        };
    }

    public static int aliasScancode(int bit) {
        return switch (bit) {
            case 1 -> RO_SCAN;
            case 2 -> YEN_SCAN;
            case 4 -> NONCONVERT_SCAN;
            case 8 -> CONVERT_SCAN;
            default -> throw new IllegalArgumentException("Invalid keyboard alias bit: " + bit);
        };
    }

    public static String keyName(boolean windows, int key) {
        if (key == NONCONVERT) return "Muhenkan";
        if (key == CONVERT) return "Henkan";
        if (windows) {
            if (key == RO) return "JIS Ro";
            if (key == YEN) return "Yen/\\";
        }
        return Keys.toString(key);
    }
}
