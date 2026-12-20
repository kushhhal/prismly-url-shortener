package prismly;

import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Thread-safe token-bucket limiter keyed by string (usually client IP) with bounded memory. */
public final class RateLimiter {
    private static final class Bucket {
        double tokens;
        long last;
        Bucket(double t, long l) { tokens = t; last = l; }
    }

    private final int burst;
    private final double perSec;
    private final LongSupplier nanos;
    private final int maxKeys;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(int burst, double perSec) { this(burst, perSec, System::nanoTime, 50_000); }

    public RateLimiter(int burst, double perSec, LongSupplier nanos, int maxKeys) {
        if (burst < 1 || perSec <= 0) throw new IllegalArgumentException("burst>=1 and perSec>0 required");
        this.burst = burst; this.perSec = perSec; this.nanos = nanos; this.maxKeys = maxKeys;
    }

    public boolean tryAcquire(String key) {
        long now = nanos.getAsLong();
        if (buckets.size() > maxKeys) prune(now);
        Bucket b = buckets.computeIfAbsent(key, k -> new Bucket(burst, now));
        synchronized (b) {
            double elapsed = (now - b.last) / 1e9;
            if (elapsed > 0) {
                b.tokens = Math.min(burst, b.tokens + elapsed * perSec);
                b.last = now;
            }
            if (b.tokens >= 1.0) { b.tokens -= 1.0; return true; }
            return false;
        }
    }

    public long retryAfterSeconds() { return Math.max(1, (long) Math.ceil(1.0 / perSec)); }

    public int trackedKeys() { return buckets.size(); }

    private void prune(long now) {
        double fullAfter = burst / perSec;
        for (Iterator<Bucket> it = buckets.values().iterator(); it.hasNext(); ) {
            Bucket b = it.next();
            synchronized (b) { if ((now - b.last) / 1e9 >= fullAfter) it.remove(); }
        }
        // Still too many active keys: shed arbitrary entries so memory stays bounded.
        int excess = buckets.size() - maxKeys;
        for (Iterator<String> it = buckets.keySet().iterator(); excess > 0 && it.hasNext(); excess--) {
            it.next();
            it.remove();
        }
    }
}
