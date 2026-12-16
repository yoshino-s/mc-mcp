package dev.mcmcp.mc;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Standard GLFW key code mapping so key presses work identically across all MC/LWJGL versions.
 */
public final class GlfwKeys {
    private static final Map<String, Integer> NAME_TO_CODE = new HashMap<>();

    static {
        NAME_TO_CODE.put("SPACE", 32);
        NAME_TO_CODE.put("APOSTROPHE", 39);
        NAME_TO_CODE.put("COMMA", 44);
        NAME_TO_CODE.put("MINUS", 45);
        NAME_TO_CODE.put("PERIOD", 46);
        NAME_TO_CODE.put("SLASH", 47);
        for (int i = 0; i <= 9; i++) NAME_TO_CODE.put(String.valueOf(i), 48 + i);
        NAME_TO_CODE.put("SEMICOLON", 59);
        NAME_TO_CODE.put("EQUAL", 61);
        for (char c = 'A'; c <= 'Z'; c++) NAME_TO_CODE.put(String.valueOf(c), (int) c);
        NAME_TO_CODE.put("LEFT_BRACKET", 91);
        NAME_TO_CODE.put("BACKSLASH", 92);
        NAME_TO_CODE.put("RIGHT_BRACKET", 93);
        NAME_TO_CODE.put("GRAVE_ACCENT", 96);

        NAME_TO_CODE.put("ESCAPE", 256);
        NAME_TO_CODE.put("ESC", 256);
        NAME_TO_CODE.put("ENTER", 257);
        NAME_TO_CODE.put("RETURN", 257);
        NAME_TO_CODE.put("TAB", 258);
        NAME_TO_CODE.put("BACKSPACE", 259);
        NAME_TO_CODE.put("INSERT", 260);
        NAME_TO_CODE.put("DELETE", 261);
        NAME_TO_CODE.put("RIGHT", 262);
        NAME_TO_CODE.put("LEFT", 263);
        NAME_TO_CODE.put("DOWN", 264);
        NAME_TO_CODE.put("UP", 265);
        NAME_TO_CODE.put("PAGE_UP", 266);
        NAME_TO_CODE.put("PAGE_DOWN", 267);
        NAME_TO_CODE.put("HOME", 268);
        NAME_TO_CODE.put("END", 269);
        NAME_TO_CODE.put("CAPS_LOCK", 280);
        for (int i = 1; i <= 12; i++) NAME_TO_CODE.put("F" + i, 289 + i);
        NAME_TO_CODE.put("KP_ENTER", 335);
    }

    private GlfwKeys() {}

    public static int resolve(String name, Integer explicitCode) {
        if (explicitCode != null) return explicitCode;
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Either 'key' or 'key_code' must be provided.");
        }
        String norm = name.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        Integer code = NAME_TO_CODE.get(norm);
        if (code != null) return code;
        if (norm.length() == 1) return norm.charAt(0);
        try {
            return Integer.parseInt(norm);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Unknown key name: " + name);
        }
    }

    public static int modifiers(boolean shift, boolean ctrl, boolean alt) {
        int mods = 0;
        if (shift) mods |= 1;
        if (ctrl) mods |= 2;
        if (alt) mods |= 4;
        return mods;
    }
}
