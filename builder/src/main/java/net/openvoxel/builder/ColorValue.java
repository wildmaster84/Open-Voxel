package net.openvoxel.builder;

import net.openvoxel.engine.ui.Theme;

/**
 * A color property value: either a reference to a Theme constant ("PANEL")
 * or a literal "#RRGGBB"/"#RRGGBBAA". Theme references stay theme-following
 * in generated code; literals are emitted as floats.
 */
public final class ColorValue {

    public final float r, g, b, a;
    /** Non-null when this value references a Theme constant. */
    public final String themeName;

    private ColorValue(float r, float g, float b, float a, String themeName) {
        this.r = r; this.g = g; this.b = b; this.a = a;
        this.themeName = themeName;
    }

    public static float[] themeByName(String name) {
        if (name == null) return null;
        switch (name.trim().toUpperCase()) {
            case "BG": return Theme.BG;
            case "PANEL": return Theme.PANEL;
            case "SUNKEN": return Theme.SUNKEN;
            case "BORDER": return Theme.BORDER;
            case "HOVER": return Theme.HOVER;
            case "SELECTED": return Theme.SELECTED;
            case "GREEN": return Theme.GREEN;
            case "GREEN_DEEP": return Theme.GREEN_DEEP;
            case "BLUE": return Theme.BLUE;
            case "TEXT": return Theme.TEXT;
            case "TEXT_DIM": return Theme.TEXT_DIM;
            case "RED": return Theme.RED;
            case "OVERLAY": return Theme.OVERLAY;
            default: return null;
        }
    }

    public static ColorValue parse(String s, float[] fallback) {
        if (s != null) {
            // "THEME@alpha": a theme color with an explicit alpha (BORDER@0.4)
            String v = s.trim();
            int at = v.indexOf('@');
            if (at > 0) {
                float[] t = themeByName(v.substring(0, at));
                if (t != null) {
                    try {
                        float a = Float.parseFloat(v.substring(at + 1).trim());
                        return new ColorValue(t[0], t[1], t[2], Math.max(0f, Math.min(1f, a)),
                                v.substring(0, at).trim().toUpperCase());
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        float[] t = themeByName(s);
        if (t != null) return new ColorValue(t[0], t[1], t[2], t[3], s.trim().toUpperCase());
        if (s != null) {
            String hex = s.trim();
            if (hex.startsWith("#")) hex = hex.substring(1);
            try {
                if (hex.length() == 6) hex += "FF";
                if (hex.length() == 8) {
                    long v = Long.parseLong(hex, 16);
                    return new ColorValue(
                            ((v >> 24) & 0xFF) / 255f, ((v >> 16) & 0xFF) / 255f,
                            ((v >> 8) & 0xFF) / 255f, (v & 0xFF) / 255f, null);
                }
            } catch (NumberFormatException ignored) {}
        }
        return new ColorValue(fallback[0], fallback[1], fallback[2], fallback[3], null);
    }

    /** Java source argument list, e.g. "Theme.PANEL[0], ..., Theme.PANEL[3]". */
    public String toJavaArgs() {
        if (themeName != null) {
            if (a < 0.999f) {
                return "Theme." + themeName + "[0], Theme." + themeName + "[1], "
                        + "Theme." + themeName + "[2], " + f(a);
            }
            return "Theme." + themeName + "[0], Theme." + themeName + "[1], "
                    + "Theme." + themeName + "[2], Theme." + themeName + "[3]";
        }
        return f(r) + ", " + f(g) + ", " + f(b) + ", " + f(a);
    }

    static String f(float v) {
        String s = String.format(java.util.Locale.ROOT, "%.4f", v);
        while (s.contains(".") && s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.equals("-0")) s = "0";
        return s + "f";
    }
}
