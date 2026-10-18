package net.openvoxel.engine.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JSON parser (no dependencies). Produces Map<String,Object>,
 * List<Object>, String, Double, Boolean, or null. Throws JsonException with
 * a position on malformed input. Used for .bbmodel custom player models —
 * those are validated for shape separately, this only guarantees syntax.
 */
public final class Json {

    public static final class JsonException extends Exception {
        public JsonException(String msg) { super(msg); }
    }

    public static Object parse(String text) throws JsonException {
        Parser p = new Parser(text);
        p.ws();
        Object v = p.value();
        p.ws();
        if (!p.end()) throw p.err("trailing content");
        return v;
    }

    // ---- typed accessors (safe on wrong types) ----
    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }
    public static List<Object> arr(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }
    public static double num(Object o, double def) {
        return o instanceof Number ? ((Number) o).doubleValue() : def;
    }
    public static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }
    public static boolean bool(Object o, boolean def) {
        return o instanceof Boolean ? (Boolean) o : def;
    }

    private static final class Parser {
        private final String s;
        private int i;
        Parser(String s) { this.s = s; }
        boolean end() { return i >= s.length(); }
        JsonException err(String what) { return new JsonException(what + " at offset " + i); }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        Object value() throws JsonException {
            if (end()) throw err("unexpected end");
            char c = s.charAt(i);
            switch (c) {
                case '{': return object();
                case '[': return array();
                case '"': return string();
                case 't': lit("true"); return Boolean.TRUE;
                case 'f': lit("false"); return Boolean.FALSE;
                case 'n': lit("null"); return null;
                default: return number();
            }
        }

        private void lit(String w) throws JsonException {
            if (!s.startsWith(w, i)) throw err("bad literal");
            i += w.length();
        }

        private Map<String, Object> object() throws JsonException {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; ws();
            if (!end() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                if (end() || s.charAt(i) != '"') throw err("expected object key");
                String key = string();
                ws();
                if (end() || s.charAt(i) != ':') throw err("expected ':'");
                i++; ws();
                m.put(key, value());
                ws();
                if (end()) throw err("unterminated object");
                char c = s.charAt(i);
                if (c == ',') { i++; continue; }
                if (c == '}') { i++; return m; }
                throw err("expected ',' or '}'");
            }
        }

        private List<Object> array() throws JsonException {
            List<Object> l = new ArrayList<>();
            i++; ws();
            if (!end() && s.charAt(i) == ']') { i++; return l; }
            while (true) {
                ws();
                l.add(value());
                ws();
                if (end()) throw err("unterminated array");
                char c = s.charAt(i);
                if (c == ',') { i++; continue; }
                if (c == ']') { i++; return l; }
                throw err("expected ',' or ']'");
            }
        }

        private String string() throws JsonException {
            StringBuilder sb = new StringBuilder();
            i++; // opening quote
            while (true) {
                if (end()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (end()) throw err("bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("bad \\u escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: throw err("bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        private double number() throws JsonException {
            int start = i;
            while (!end() && "-+.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw err("expected value");
            try {
                return Double.parseDouble(s.substring(start, i));
            } catch (NumberFormatException e) {
                throw err("bad number");
            }
        }
    }

    private Json() {}
}