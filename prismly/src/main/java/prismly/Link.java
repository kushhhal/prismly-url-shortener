package prismly;

import java.util.concurrent.atomic.AtomicLong;

/** A short link. Mutable fields are volatile; the click counter is atomic so max-click limits are exact. */
public final class Link {
    public enum Status { ACTIVE, DISABLED, EXPIRED, EXHAUSTED }

    public final String code;
    public final long createdAt;
    volatile String target = "";
    volatile String title = "";
    volatile long expiresAt;   // epoch millis, 0 = never
    volatile long maxClicks;   // 0 = unlimited
    volatile boolean enabled = true;
    final AtomicLong clicks = new AtomicLong();
    final Stats stats = new Stats();

    Link(String code, long createdAt) { this.code = code; this.createdAt = createdAt; }

    public String target() { return target; }
    public String title() { return title; }
    public long expiresAt() { return expiresAt; }
    public long maxClicks() { return maxClicks; }
    public boolean enabled() { return enabled; }
    public long clicks() { return clicks.get(); }

    public Status status(long now) {
        if (!enabled) return Status.DISABLED;
        if (expiresAt > 0 && now >= expiresAt) return Status.EXPIRED;
        if (maxClicks > 0 && clicks.get() >= maxClicks) return Status.EXHAUSTED;
        return Status.ACTIVE;
    }
}
