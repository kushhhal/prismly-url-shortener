package prismly;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Brute-force protection: temporary lockouts per client IP and, with a higher threshold, per username. */
public final class LoginGuard {
    private static final class State {
        int fails;
        long windowStart;
        long lockedUntil;
    }

    private final LongSupplier clock;
    private final int ipMax, userMax;
    private final long windowMs, lockMs;
    private final ConcurrentHashMap<String, State> ips = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, State> users = new ConcurrentHashMap<>();
    private static final int MAX_TRACKED = 10_000;

    public LoginGuard() { this(System::currentTimeMillis, 5, 20, 15 * 60_000L, 15 * 60_000L); }

    public LoginGuard(LongSupplier clock, int ipMax, int userMax, long windowMs, long lockMs) {
        this.clock = clock; this.ipMax = ipMax; this.userMax = userMax; this.windowMs = windowMs; this.lockMs = lockMs;
    }

    /** @return seconds the caller must wait, or 0 if sign-in attempts are allowed. */
    public long lockedForSeconds(String ip, String user) {
        long now = clock.getAsLong();
        long ms = Math.max(remaining(ips.get(ip), now), remaining(users.get(norm(user)), now));
        return ms <= 0 ? 0 : (ms + 999) / 1000;
    }

    public void failure(String ip, String user) {
        long now = clock.getAsLong();
        bump(ips, ip, ipMax, now);
        bump(users, norm(user), userMax, now);
    }

    public void success(String ip, String user) {
        ips.remove(ip);
        users.remove(norm(user));
    }

    private static String norm(String u) {
        String s = u == null ? "" : u.toLowerCase(Locale.ROOT);
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    private static long remaining(State s, long now) {
        if (s == null) return 0;
        synchronized (s) { return s.lockedUntil - now; }
    }

    private void bump(ConcurrentHashMap<String, State> map, String key, int max, long now) {
        if (map.size() > MAX_TRACKED) prune(map, now);
        State s = map.computeIfAbsent(key, k -> new State());
        synchronized (s) {
            if (s.windowStart == 0 || now - s.windowStart > windowMs) { s.windowStart = now; s.fails = 0; }
            s.fails++;
            if (s.fails >= max) {
                s.lockedUntil = now + lockMs;
                s.fails = 0;
                s.windowStart = 0;
            }
        }
    }

    private void prune(ConcurrentHashMap<String, State> map, long now) {
        map.entrySet().removeIf(e -> {
            State s = e.getValue();
            synchronized (s) { return s.lockedUntil < now && (s.windowStart == 0 || now - s.windowStart > windowMs); }
        });
        if (map.size() > MAX_TRACKED) map.clear();
    }
}
