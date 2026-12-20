package prismly;

/** Tiny logger. Every value is sanitised so attacker-controlled text cannot forge log lines. */
final class Log {
    private Log() {}

    static void info(String m) { System.out.println(clean(m)); }

    static void error(String m, Throwable t) {
        System.err.println(clean(m));
        if (t != null) t.printStackTrace();
    }

    static String clean(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(Math.min(s.length(), 200));
        for (int i = 0; i < s.length() && i < 200; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        return sb.toString();
    }
}
