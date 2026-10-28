package net.openvoxel.engine.input;

import java.util.HashMap;
import java.util.Map;

/**
 * Platform-independent key identity. The client produces these from GLFW
 * key codes; the wire carries the raw code (i32) and the server maps it
 * back — plugins only ever see this enum, never LWJGL.
 */
public enum Key {
    UNKNOWN(-1),

    // letters (GLFW 65-90)
    A(65), B(66), C(67), D(68), E(69), F(70), G(71), H(72), I(73), J(74),
    K(75), L(76), M(77), N(78), O(79), P(80), Q(81), R(82), S(83), T(84),
    U(85), V(86), W(87), X(88), Y(89), Z(90),

    // top-row digits (GLFW 48-57)
    DIGIT_0(48), DIGIT_1(49), DIGIT_2(50), DIGIT_3(51), DIGIT_4(52),
    DIGIT_5(53), DIGIT_6(54), DIGIT_7(55), DIGIT_8(56), DIGIT_9(57),

    // function keys (GLFW 290-301)
    F1(290), F2(291), F3(292), F4(293), F5(294), F6(295),
    F7(296), F8(297), F9(298), F10(299), F11(300), F12(301),

    // navigation / editing
    ESCAPE(256), ENTER(257), TAB(258), BACKSPACE(259), INSERT(260),
    DELETE(261), ARROW_RIGHT(262), ARROW_LEFT(263), ARROW_DOWN(264),
    ARROW_UP(265), PAGE_UP(266), PAGE_DOWN(267), HOME(268), END(269),
    CAPS_LOCK(280), SCROLL_LOCK(281), NUM_LOCK(282), PRINT_SCREEN(283),
    PAUSE(284),

    // modifiers
    LEFT_SHIFT(340), LEFT_CONTROL(341), LEFT_ALT(342), LEFT_SUPER(343),
    RIGHT_SHIFT(344), RIGHT_CONTROL(345), RIGHT_ALT(346), RIGHT_SUPER(347),

    // punctuation / misc
    SPACE(32), APOSTROPHE(39), COMMA(44), MINUS(45), PERIOD(46), SLASH(47),
    SEMICOLON(59), EQUALS(61), LEFT_BRACKET(91), BACKSLASH(92),
    RIGHT_BRACKET(93), GRAVE_ACCENT(96),

    // numpad (GLFW 320-336)
    NUMPAD_0(320), NUMPAD_1(321), NUMPAD_2(322), NUMPAD_3(323), NUMPAD_4(324),
    NUMPAD_5(325), NUMPAD_6(326), NUMPAD_7(327), NUMPAD_8(328), NUMPAD_9(329),
    NUMPAD_DECIMAL(330), NUMPAD_DIVIDE(331), NUMPAD_MULTIPLY(332),
    NUMPAD_SUBTRACT(333), NUMPAD_ADD(334), NUMPAD_ENTER(335), NUMPAD_EQUAL(336);

    private final int code;

    Key(int code) { this.code = code; }

    /** The raw wire/GLFW code for this key. */
    public int code() { return code; }

    private static final Map<Integer, Key> BY_CODE = new HashMap<>();
    static {
        for (Key k : values()) BY_CODE.put(k.code, k);
    }

    /** Maps a raw wire code; unmapped codes come back as {@link #UNKNOWN}. */
    public static Key fromCode(int code) {
        return BY_CODE.getOrDefault(code, UNKNOWN);
    }
}
