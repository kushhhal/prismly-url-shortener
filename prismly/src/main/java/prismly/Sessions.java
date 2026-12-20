package prismly;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Server-side sessions. Tokens are 256-bit random values; only their SHA-256 digest is kept in memory. */
public final class Sessions {
    public static final class Session {
        public final String username;
        public final String csrf;
        final String key;
        final long createdAt;
        volatile long lastSeen;

        Session(String username, String csrf, String key, long now) {
            this.username = username; this.csrf = csrf; this.key = key; this.createdAt = now; this.lastSeen = now;
        }
    }

    public record Issued(String token, Session session) {}

    private static final SecureRandom RNG = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private final ConcurrentHashMap<String, Session> map = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private final long idleMs, absoluteMs;
    private final int max;

    public Sessions() { this(System::currentTimeMillis, 30 * 60_000L, 8 * 3_600_000L, 50); }

    public Sessions(LongSupplier clock, long idleMs, long absoluteMs, int max) {
        this.clock = clock; this.idleMs = idleMs; this.absoluteMs = absoluteMs; this.max = max;
    }

    public long maxAgeSeconds() { return absoluteMs / 1000; }

    public synchronized Issued create(String username) {
        long now = clock.getAsLong();
        map.values().removeIf(s -> expired(s, now));
        while (map.size() >= max) {
            map.values().stream().min(Comparator.comparingLong(s -> s.createdAt)).ifPresent(s -> map.remove(s.key));
        }
        String token = random(32);
        String key = digest(token);
        Session s = new Session(username, random(24), key, now);
        map.put(key, s);
        return new Issued(token, s);
    }

    public Session get(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) return null;
        String key = digest(token);
        Session s = map.get(key);
        if (s == null) return null;
        long now = clock.getAsLong();
        if (expired(s, now)) { map.remove(key); return null; }
        s.lastSeen = now;
        return s;
    }

    public void invalidate(String token) {
        if (token != null && TOKEN.matcher(token).matches()) map.remove(digest(token));
    }

    public void invalidateAll() { map.clear(); }

    public int count() { return map.size(); }

    private boolean expired(Session s, long now) {
        return now - s.createdAt >= absoluteMs || now - s.lastSeen >= idleMs;
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String digest(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
