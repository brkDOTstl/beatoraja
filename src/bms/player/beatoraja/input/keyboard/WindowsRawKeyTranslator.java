package bms.player.beatoraja.input.keyboard;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

import com.badlogic.gdx.Input.Keys;
import org.lwjgl.glfw.GLFW;

/**
 * Pure translation helpers from Win32 RAWKEYBOARD fields to normalized scancodes,
 * libGDX Input.Keys codes, and Win32 virtual keys.
 */
public final class WindowsRawKeyTranslator {
    public static final int SCANCODE_TABLE_SIZE = 512;
    public static final int GDX_KEY_COUNT = 256;

    // RAWKEYBOARD.Flags bits
    public static final int RI_KEY_MAKE = 0x0000;
    public static final int RI_KEY_BREAK = 0x0001;
    public static final int RI_KEY_E0 = 0x0002;
    public static final int RI_KEY_E1 = 0x0004;

    // Win32 virtual key constants used in RAWKEYBOARD disambiguation and GetAsyncKeyState seeding
    static final int VK_PAUSE = 0x13;
    static final int VK_CONVERT = 0x1C;
    static final int VK_NONCONVERT = 0x1D;
    static final int VK_SNAPSHOT = 0x2C;
    static final int VK_NUMLOCK = 0x90;
    static final int VK_OVERRUN = 0xFF;

    // Normalized GLFW-compatible Windows scancodes (bit 8 == E0 extended)
    static final int PAUSE_SCANCODE = 0x045;
    static final int NUMLOCK_SCANCODE = 0x145;
    static final int PRINTSCR_SCANCODE = 0x137;
    static final int JIS_RO_SCANCODE = 0x073;
    static final int JIS_YEN_SCANCODE = 0x07D;
    static final int JIS_NONCONVERT_SCANCODE = 0x07B;
    static final int JIS_CONVERT_SCANCODE = 0x079;

    private WindowsRawKeyTranslator() { }

    /**
     * Normalizes Win32 RAWKEYBOARD (MakeCode, Flags, VKey) into GLFW's 9-bit Windows scancode
     * space (0x001..0x1FF, bit 8 = E0). Returns -1 for synthetic/overrun/ignored packets.
     */
    public static int normalizeScancode(int makeCode, int flags, int vKey) {
        if (vKey == VK_OVERRUN) return -1;
        int base = makeCode & 0xFF;
        if ((flags & RI_KEY_E1) != 0) {
            // Pause emits E1 + 0x1D followed by 0x45 (with VKey == 0xFF on the companion packet).
            return base == 0x1D ? PAUSE_SCANCODE : -1;
        }
        if (base == 0) return -1;
        if (vKey == VK_NUMLOCK && base == 0x45 && (flags & RI_KEY_E0) == 0) {
            return NUMLOCK_SCANCODE;
        }
        return base | ((flags & RI_KEY_E0) != 0 ? 0x100 : 0);
    }

    public static boolean isDown(int flags) {
        return (flags & RI_KEY_BREAK) == 0;
    }

    /**
     * Builds a 512-entry scancode -> libGDX Input.Keys table from GLFW's active Windows scancode
     * mapping plus beatoraja's JIS aliases from WindowsKeyboardMapping.
     */
    public static int[] buildScancodeToGdxKeyTable(IntUnaryOperator glfwKeyToScancode,
            IntUnaryOperator glfwKeyToGdxKey) {
        int[] table = new int[SCANCODE_TABLE_SIZE];
        Arrays.fill(table, Keys.UNKNOWN);
        for (int glfwKey = GLFW.GLFW_KEY_SPACE; glfwKey <= GLFW.GLFW_KEY_LAST; glfwKey++) {
            int scan = glfwKeyToScancode.applyAsInt(glfwKey);
            if (scan <= 0 || scan >= SCANCODE_TABLE_SIZE) continue;
            int gdxKey = glfwKeyToGdxKey.applyAsInt(glfwKey);
            if (gdxKey > Keys.UNKNOWN && gdxKey < GDX_KEY_COUNT && table[scan] == Keys.UNKNOWN) {
                table[scan] = gdxKey;
            }
        }
        overlayJisAlias(table, JIS_RO_SCANCODE, WindowsKeyboardMapping.RO);
        overlayJisAlias(table, JIS_YEN_SCANCODE, WindowsKeyboardMapping.YEN);
        overlayJisAlias(table, JIS_NONCONVERT_SCANCODE, WindowsKeyboardMapping.NONCONVERT);
        overlayJisAlias(table, JIS_CONVERT_SCANCODE, WindowsKeyboardMapping.CONVERT);
        return table;
    }

    private static void overlayJisAlias(int[] table, int scancode, int gdxKey) {
        if (table[scancode] == Keys.UNKNOWN) {
            table[scancode] = gdxKey;
        }
    }

    /**
     * Builds a 512-entry scancode -> Win32 VK table (for one-shot GetAsyncKeyState held seeding
     * on activation transitions). Uses MAPVK_VSC_TO_VK_EX conventions (0xE000 | low for E0 keys),
     * and omits ambiguous VKs shared by multiple distinct libGDX keys (e.g. VK_RETURN shared by
     * ENTER and NUMPAD_ENTER) so holding one key cannot falsely suppress its twin.
     */
    public static int[] buildScancodeToVkTable(int[] scancodeToGdxKey, IntUnaryOperator mapVscToVkEx) {
        int[] table = new int[SCANCODE_TABLE_SIZE];
        int[] vkFirstGdxKey = new int[256];
        boolean[] vkAmbiguous = new boolean[256];
        for (int scan = 1; scan < SCANCODE_TABLE_SIZE; scan++) {
            int gdxKey = scancodeToGdxKey[scan];
            if (gdxKey <= Keys.UNKNOWN) continue;
            int vk = switch (scan) {
                case PAUSE_SCANCODE -> VK_PAUSE;
                case NUMLOCK_SCANCODE -> VK_NUMLOCK;
                case PRINTSCR_SCANCODE -> VK_SNAPSHOT;
                case JIS_CONVERT_SCANCODE -> VK_CONVERT;
                case JIS_NONCONVERT_SCANCODE -> VK_NONCONVERT;
                default -> {
                    int vsc = (scan & 0x100) != 0 ? (0xE000 | (scan & 0xFF)) : (scan & 0xFF);
                    yield mapVscToVkEx.applyAsInt(vsc);
                }
            };
            if (vk > 0 && vk < 256) {
                table[scan] = vk;
                if (vkFirstGdxKey[vk] == 0) {
                    vkFirstGdxKey[vk] = gdxKey;
                } else if (vkFirstGdxKey[vk] != gdxKey) {
                    vkAmbiguous[vk] = true;
                }
            }
        }
        for (int scan = 1; scan < SCANCODE_TABLE_SIZE; scan++) {
            int vk = table[scan];
            if (vk > 0 && vkAmbiguous[vk]) {
                table[scan] = 0;
            }
        }
        return table;
    }
}
