package prismly;

import java.util.*;
import java.util.regex.*;

/** Strict, dependency-free JSON parser/writer. Rejects duplicate keys, trailing data, deep nesting and bad escapes. */
public final class Json {
    private Json() {}

    public static final class JsonException extends RuntimeException {
        public JsonException(String m) { super(m); }
    }

    private static final int MAX_DEPTH = 32;
    private static final Pattern NUM = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    public static Object parse(String s) {
        if (s == null) throw new JsonException("empty body");
        Parser p = new Parser(s);
        p.skip();
        Object v = p.value(0);
        p.skip();
        if (p.i != s.length()) throw new JsonException("unexpected trailing characters");
        return v;
    }

    private static final class Parser {
        final String s;
        int i = 0;

        Parser(String s) { this.s = s; }

        void skip() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++; else break;
            }
        }

        char peek() {
            if (i >= s.length()) throw new JsonException("unexpected end of input");
            return s.charAt(i);
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw new JsonException("nesting too deep");
            switch (peek()) {
                case '{': return object(depth);
                case '[': return array(depth);
                case '"': return string();
                case 't': expect("true"); return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null"); return null;
                default: return number();
            }
        }

        void expect(String lit) {
            if (!s.startsWith(lit, i)) throw new JsonException("invalid literal");
            i += lit.length();
        }

        Map<String, Object> object(int depth) {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            skip();
            if (peek() == '}') { i++; return m; }
            while (true) {
                skip();
                if (peek() != '"') throw new JsonException("expected string key");
                String k = string();
                skip();
                if (peek() != ':') throw new JsonException("expected ':'");
                i++;
                skip();
                Object v = value(depth + 1);
                if (m.containsKey(k)) throw new JsonException("duplicate key");
                m.put(k, v);
                skip();
                char c = peek();
                i++;
                if (c == '}') return m;
                if (c != ',') throw new JsonException("expected ',' or '}'");
            }
        }

        List<Object> array(int depth) {
            i++;
            List<Object> l = new ArrayList<>();
            skip();
            if (peek() == ']') { i++; return l; }
            while (true) {
                skip();
                l.add(value(depth + 1));
                skip();
                char c = peek();
                i++;
                if (c == ']') return l;
                if (c != ',') throw new JsonException("expected ',' or ']'");
            }
        }

        String string() {
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw new JsonException("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') {
                    String out = sb.toString();
                    if (hasLoneSurrogate(out)) throw new JsonException("invalid unicode surrogate");
                    return out;
                }
                if (c < 0x20) throw new JsonException("control character in string");
                if (c != '\\') { sb.append(c); continue; }
                if (i >= s.length()) throw new JsonException("bad escape");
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
                    case 'u': {
                        if (i + 4 > s.length()) throw new JsonException("bad unicode escape");
                        int cp = 0;
                        for (int k = 0; k < 4; k++) {
                            int d = Character.digit(s.charAt(i + k), 16);
                            if (d < 0) throw new JsonException("bad unicode escape");
                            cp = cp * 16 + d;
                        }
                        i += 4;
                        sb.append((char) cp);
                        break;
                    }
                    default: throw new JsonException("bad escape");
                }
            }
        }

        Object number() {
            Matcher m = NUM.matcher(s);
            m.region(i, s.length());
            if (!m.lookingAt()) throw new JsonException("invalid value");
            String t = m.group();
            i = m.end();
            if (m.group(2) == null && m.group(3) == null) {
                try { return Long.parseLong(t); }
                catch (NumberFormatException e) { throw new JsonException("number out of range"); }
            }
            double d = Double.parseDouble(t);
            if (Double.isInfinite(d)) throw new JsonException("number out of range");
            return d;
        }
    }

    static boolean hasLoneSurrogate(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) i++; else return true;
            } else if (Character.isLowSurrogate(c)) return true;
        }
        return false;
    }

    // ---------- writer ----------

    public static String write(Object o) {
        StringBuilder sb = new StringBuilder(128);
        write(sb, o);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object o) {
        if (o == null) sb.append("null");
        else if (o instanceof String s) quote(sb, s);
        else if (o instanceof Boolean b) sb.append(b.booleanValue());
        else if (o instanceof Double || o instanceof Float) {
            double d = ((Number) o).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) sb.append("null");
            else if (d == Math.rint(d) && Math.abs(d) < 1e15) sb.append((long) d);
            else sb.append(d);
        } else if (o instanceof Number n) sb.append(n.longValue());
        else if (o instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                quote(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue());
            }
            sb.append('}');
        } else if (o instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object x : it) {
                if (!first) sb.append(',');
                first = false;
                write(sb, x);
            }
            sb.append(']');
        } else throw new IllegalArgumentException("cannot serialise " + o.getClass());
    }

    /** Escapes quotes, control characters and the HTML-significant characters &lt; &gt; &amp; ' as \\uXXXX. */
    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x7f || c == '<' || c == '>' || c == '&' || c == '\'' || c == '\u2028' || c == '\u2029')
                        sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }
}
