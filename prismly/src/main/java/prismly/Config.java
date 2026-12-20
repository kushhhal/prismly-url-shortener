package prismly;

import java.nio.file.Path;
import java.util.regex.Pattern;

/** Immutable runtime configuration. Production values come from environment variables. */
public record Config(int port, String bind, Path dataDir, Path webDir, String adminUser, String adminPassword,
                     boolean secureCookies, boolean trustProxy, String baseUrl,
                     int redirectBurst, double redirectPerSec, int maxLinks) {

    private static final Pattern USER = Pattern.compile("^[A-Za-z0-9_.-]{3,32}$");

    public Config {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("PORT must be 0-65535");
        if (!USER.matcher(adminUser).matches())
            throw new IllegalArgumentException("ADMIN_USER must be 3-32 characters: letters, digits, . _ -");
    }

    public static Config of(Path dataDir, Path webDir) {
        return new Config(8080, "127.0.0.1", dataDir, webDir, "admin", null, false, false, null, 240, 60.0, 100_000);
    }

    public static Config fromEnv() {
        String base = env("BASE_URL", null);
        if (base != null) while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return new Config(intEnv("PORT", 8080), env("BIND", "127.0.0.1"),
                Path.of(env("DATA_DIR", "data")), Path.of(env("WEB_DIR", "web")),
                env("ADMIN_USER", "admin"), env("ADMIN_PASSWORD", null),
                bool("COOKIE_SECURE"), bool("TRUST_PROXY"), base,
                intEnv("REDIRECT_BURST", 240), intEnv("REDIRECT_PER_SEC", 60), intEnv("MAX_LINKS", 100_000));
    }

    public Config withPort(int v) { return new Config(v, bind, dataDir, webDir, adminUser, adminPassword, secureCookies, trustProxy, baseUrl, redirectBurst, redirectPerSec, maxLinks); }
    public Config withAdmin(String u, String p) { return new Config(port, bind, dataDir, webDir, u, p, secureCookies, trustProxy, baseUrl, redirectBurst, redirectPerSec, maxLinks); }
    public Config withSecureCookies(boolean v) { return new Config(port, bind, dataDir, webDir, adminUser, adminPassword, v, trustProxy, baseUrl, redirectBurst, redirectPerSec, maxLinks); }
    public Config withTrustProxy(boolean v) { return new Config(port, bind, dataDir, webDir, adminUser, adminPassword, secureCookies, v, baseUrl, redirectBurst, redirectPerSec, maxLinks); }
    public Config withRedirectLimit(int burst, double perSec) { return new Config(port, bind, dataDir, webDir, adminUser, adminPassword, secureCookies, trustProxy, baseUrl, burst, perSec, maxLinks); }
    public Config withMaxLinks(int v) { return new Config(port, bind, dataDir, webDir, adminUser, adminPassword, secureCookies, trustProxy, baseUrl, redirectBurst, redirectPerSec, v); }

    private static String env(String k, String d) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? d : v.trim();
    }

    private static int intEnv(String k, int d) {
        String v = env(k, null);
        if (v == null) return d;
        try { return Integer.parseInt(v); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(k + " must be a number"); }
    }

    private static boolean bool(String k) { return "true".equalsIgnoreCase(env(k, "false")); }
}
