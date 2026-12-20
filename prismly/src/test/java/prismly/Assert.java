package prismly;

import java.util.Objects;

/** Minimal assertion helpers (JUnit-style names so tests port easily). */
final class Assert {
    private Assert() {}

    interface Thrower { void run() throws Exception; }

    static String abbreviate(String s) {
        if (s == null) return "null";
        s = s.replace("\r", "\\r").replace("\n", "\\n");
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    static void eq(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }

    static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError("expected <" + abbreviate(String.valueOf(expected)) + "> but was <" + abbreviate(String.valueOf(actual)) + ">");
    }

    static void isTrue(boolean c) { if (!c) throw new AssertionError("expected condition to be true"); }
    static void isTrue(boolean c, String msg) { if (!c) throw new AssertionError(msg); }
    static void isFalse(boolean c) { if (c) throw new AssertionError("expected condition to be false"); }
    static void isFalse(boolean c, String msg) { if (c) throw new AssertionError(msg); }
    static void isNull(Object o) { if (o != null) throw new AssertionError("expected null but was <" + abbreviate(String.valueOf(o)) + ">"); }
    static void notNull(Object o) { if (o == null) throw new AssertionError("expected a non-null value"); }

    static void contains(String hay, String needle) {
        if (hay == null || !hay.contains(needle))
            throw new AssertionError("expected to find <" + needle + "> in <" + abbreviate(hay) + ">");
    }

    static void notContains(String hay, String needle) {
        if (hay != null && hay.contains(needle))
            throw new AssertionError("did not expect <" + needle + "> in <" + abbreviate(hay) + ">");
    }

    static <T extends Throwable> T throwsEx(Class<T> type, Thrower r) {
        try { r.run(); }
        catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
    }

    static void status(int expected, TestHttp.Resp r) {
        if (r.status() != expected)
            throw new AssertionError("expected HTTP " + expected + " but got " + r.status() + ": " + abbreviate(r.body()));
    }
}
