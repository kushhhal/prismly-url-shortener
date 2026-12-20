package prismly;

import java.net.*;
import java.util.*;
import java.util.regex.Pattern;

/** Input validation: destination URLs (SSRF / open-redirect hardening), aliases and titles. */
public final class Validators {
    private Validators() {}

    public static final class ValidationException extends RuntimeException {
        public ValidationException(String m) { super(m); }
    }

    private static ValidationException bad(String m) { return new ValidationException(m); }

    public static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]{3,32}$");
    private static final Pattern LABEL = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern V6_CHARS = Pattern.compile("^[0-9a-f:.]+$");
    private static final Pattern OCTET = Pattern.compile("^(0|[1-9][0-9]{0,2})$");
    private static final Set<String> RESERVED = Set.of("admin", "api", "login", "logout", "static", "assets", "health",
            "robots", "index", "favicon", "app", "style", "console", "dashboard", "www", "null", "undefined");
    private static final String[] BLOCKED_SUFFIXES = {".localhost", ".local", ".internal", ".localdomain", ".lan",
            ".home.arpa", ".intranet", ".corp"};

    public static boolean isCode(String s) { return s != null && CODE.matcher(s).matches(); }

    /** Validates and normalises a destination URL. {@code ownHosts} are lowercase hosts of this service (loop guard). */
    public static String normalizeUrl(String raw, Set<String> ownHosts) {
        if (raw == null) throw bad("url is required");
        String s = raw.trim();
        if (s.isEmpty()) throw bad("url is required");
        if (s.length() > 2048) throw bad("url is too long (max 2048 characters)");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7f)
                throw bad("url must be plain ASCII without spaces or control characters; percent-encode special characters");
        }
        URI u;
        try { u = new URI(s); } catch (URISyntaxException e) { throw bad("url is not valid"); }
        String scheme = u.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")))
            throw bad("only http and https URLs are allowed");
        if (u.getRawUserInfo() != null) throw bad("URLs containing credentials are not allowed");
        String host = u.getHost();
        if (host == null || host.isEmpty()) throw bad("url must contain a valid host name");
        int port = u.getPort();
        if (port == 0 || port > 65535) throw bad("url port is out of range");
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        checkHost(h);
        if (ownHosts != null && ownHosts.contains(h)) throw bad("a short link cannot point back to this service");
        return scheme.toLowerCase(Locale.ROOT) + s.substring(scheme.length());
    }

    private static void checkHost(String h) {
        if (h.startsWith("[")) { checkIpv6(h); return; }
        if (h.isEmpty() || h.length() > 253) throw bad("url host is not valid");
        if (h.equals("localhost")) throw bad("target address is private or reserved");
        for (String suf : BLOCKED_SUFFIXES) if (h.endsWith(suf)) throw bad("target address is private or reserved");
        String[] labels = h.split("\\.", -1);
        String last = labels[labels.length - 1];
        if (last.matches("[0-9]+") || last.matches("0[xX][0-9a-fA-F]*")) {
            int[] q = strictIpv4(h);
            if (q == null) throw bad("ambiguous IP address; use standard dotted notation like 8.8.8.8");
            if (privateV4(q[0], q[1], q[2])) throw bad("target address is private or reserved");
            return;
        }
        if (labels.length < 2) throw bad("url host must be a public domain name");
        for (String l : labels) if (!LABEL.matcher(l).matches()) throw bad("url host is not valid");
    }

    private static int[] strictIpv4(String h) {
        String[] p = h.split("\\.", -1);
        if (p.length != 4) return null;
        int[] q = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!OCTET.matcher(p[i]).matches()) return null;
            q[i] = Integer.parseInt(p[i]);
            if (q[i] > 255) return null;
        }
        return q;
    }

    private static boolean privateV4(int a, int b, int c) {
        return a == 0 || a == 10 || a == 127 || a >= 224
                || (a == 100 && b >= 64 && b <= 127)
                || (a == 169 && b == 254)
                || (a == 172 && b >= 16 && b <= 31)
                || (a == 192 && b == 0 && c == 0)
                || (a == 192 && b == 168)
                || (a == 198 && (b == 18 || b == 19));
    }

    private static void checkIpv6(String h) {
        if (!h.endsWith("]")) throw bad("url host is not valid");
        String inner = h.substring(1, h.length() - 1);
        if (!inner.contains(":") || !V6_CHARS.matcher(inner).matches()) throw bad("url host is not valid");
        byte[] b;
        try { b = InetAddress.getByName(inner).getAddress(); }
        catch (UnknownHostException e) { throw bad("url host is not valid"); }
        if (b.length == 4) {
            if (privateV4(b[0] & 255, b[1] & 255, b[2] & 255)) throw bad("target address is private or reserved");
            return;
        }
        boolean zero12 = true;
        for (int i = 0; i < 12; i++) if (b[i] != 0) { zero12 = false; break; }
        boolean mapped = true;
        for (int i = 0; i < 10; i++) if (b[i] != 0) { mapped = false; break; }
        mapped = mapped && b[10] == (byte) 0xff && b[11] == (byte) 0xff;
        if (zero12 || mapped) {
            if (privateV4(b[12] & 255, b[13] & 255, b[14] & 255) || zero12)
                throw bad("target address is private or reserved");
            return;
        }
        if ((b[0] & 0xFE) == 0xFC || (b[0] & 0xFF) == 0xFE || (b[0] & 0xFF) == 0xFF
                || (b[0] == 0 && b[1] == 0x64 && b[2] == (byte) 0xff && b[3] == (byte) 0x9b))
            throw bad("target address is private or reserved");
    }

    /** @return the alias, or null when blank (a random code will be generated). */
    public static String validateAlias(String a) {
        if (a == null) return null;
        String s = a.trim();
        if (s.isEmpty()) return null;
        if (!CODE.matcher(s).matches())
            throw bad("alias must be 3-32 characters: letters, digits, '-' and '_'");
        if (RESERVED.contains(s.toLowerCase(Locale.ROOT))) throw bad("that alias is reserved");
        return s;
    }

    public static String cleanTitle(String t) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean bidi = (c >= '\u202a' && c <= '\u202e') || (c >= '\u2066' && c <= '\u2069') || c == '\u200e' || c == '\u200f';
            if (Character.isISOControl(c) || bidi) continue;
            sb.append(c);
        }
        String out = sb.toString().trim();
        if (out.length() > 200) throw bad("title is too long (max 200 characters)");
        return out;
    }
}
