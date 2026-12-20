package prismly;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** In-memory link index with journal-backed durability and atomic, lock-free click accounting. */
public final class Store implements AutoCloseable {
    public static final class Conflict extends RuntimeException { public Conflict(String m) { super(m); } }
    public static final class NotFound extends RuntimeException { public NotFound(String m) { super(m); } }
    public static final class LimitReached extends RuntimeException { public LimitReached(String m) { super(m); } }

    public enum Outcome { FOUND, NOT_FOUND, GONE }
    public record Resolution(Outcome outcome, String target) {}
    public record Page(List<Link> items, int total) {}

    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RNG = new SecureRandom();

    private final ConcurrentHashMap<String, Link> links = new ConcurrentHashMap<>();
    private final Journal journal;
    private final LongSupplier clock;
    private final int maxLinks;
    private int corrupt;

    public Store(Path dir, int maxLinks) throws IOException { this(dir, maxLinks, System::currentTimeMillis); }

    public Store(Path dir, int maxLinks, LongSupplier clock) throws IOException {
        this.maxLinks = maxLinks;
        this.clock = clock;
        this.journal = new Journal(dir.resolve("journal.log"));
        replay();
    }

    public long now() { return clock.getAsLong(); }
    public int size() { return links.size(); }
    public int corruptLines() { return corrupt; }
    public long droppedClickEvents() { return journal.dropped.get(); }
    public Link get(String code) { return links.get(code); }
    public List<Link> all() { return new ArrayList<>(links.values()); }

    // ---------- writes ----------

    public synchronized Link create(String target, String alias, long expiresAt, long maxClicks, String title) {
        if (links.size() >= maxLinks) throw new LimitReached("link limit reached (" + maxLinks + ")");
        long now = clock.getAsLong();
        Link l = null;
        if (alias != null) {
            l = new Link(alias, now);
            if (links.putIfAbsent(alias, l) != null) throw new Conflict("that alias is already in use");
        } else {
            for (int i = 0; i < 20 && l == null; i++) {
                String c = randomCode(7);
                Link cand = new Link(c, now);
                if (links.putIfAbsent(c, cand) == null) l = cand;
            }
            if (l == null) throw new IllegalStateException("could not allocate a unique code");
        }
        l.target = target; l.title = title; l.expiresAt = expiresAt; l.maxClicks = maxClicks;
        try {
            journal.append(putLine(l), true);
        } catch (UncheckedIOException e) {
            links.remove(l.code);
            throw e;
        }
        return l;
    }

    /** Applies already-validated changes. Keys: target, title, expiresAt (Long), maxClicks (Long), enabled (Boolean). */
    public synchronized Link update(String code, Map<String, Object> ch) {
        Link l = links.get(code);
        if (l == null) throw new NotFound("link not found");
        if (ch.containsKey("target")) l.target = (String) ch.get("target");
        if (ch.containsKey("title")) l.title = (String) ch.get("title");
        if (ch.containsKey("expiresAt")) l.expiresAt = (Long) ch.get("expiresAt");
        if (ch.containsKey("maxClicks")) l.maxClicks = (Long) ch.get("maxClicks");
        if (ch.containsKey("enabled")) l.enabled = (Boolean) ch.get("enabled");
        journal.append(putLine(l), true);
        return l;
    }

    public synchronized boolean delete(String code) {
        Link l = links.remove(code);
        if (l == null) return false;
        journal.append(Json.write(orderedMap("op", "del", "code", code)), true);
        return true;
    }

    public synchronized int purgeExpired() {
        long now = clock.getAsLong();
        int n = 0;
        for (Link l : new ArrayList<>(links.values())) {
            if (l.expiresAt > 0 && now >= l.expiresAt) {
                links.remove(l.code);
                journal.append(Json.write(orderedMap("op", "del", "code", l.code)), true);
                n++;
            }
        }
        return n;
    }

    // ---------- reads ----------

    public Page search(String q, int page, int size) {
        String needle = q == null ? "" : q.toLowerCase(Locale.ROOT).trim();
        List<Link> hits = new ArrayList<>();
        for (Link l : links.values()) {
            if (needle.isEmpty() || l.code.toLowerCase(Locale.ROOT).contains(needle)
                    || l.title.toLowerCase(Locale.ROOT).contains(needle)
                    || l.target.toLowerCase(Locale.ROOT).contains(needle)) hits.add(l);
        }
        hits.sort(Comparator.comparingLong((Link l) -> l.createdAt).reversed().thenComparing(l -> l.code));
        int from = (int) Math.min((long) (page - 1) * size, hits.size());
        int to = Math.min(from + size, hits.size());
        return new Page(new ArrayList<>(hits.subList(from, to)), hits.size());
    }

    /** Resolves a short code. When {@code count} is true the click is recorded atomically (honouring maxClicks). */
    public Resolution resolve(String code, boolean count, UserAgents.Client c, String refHost) {
        Link l = links.get(code);
        if (l == null) return new Resolution(Outcome.NOT_FOUND, null);
        long now = clock.getAsLong();
        switch (l.status(now)) {
            case DISABLED: return new Resolution(Outcome.NOT_FOUND, null);
            case EXPIRED:
            case EXHAUSTED: return new Resolution(Outcome.GONE, null);
            default: break;
        }
        String target = l.target;
        if (!count) return new Resolution(Outcome.FOUND, target);
        long max = l.maxClicks;
        while (true) {
            long cur = l.clicks.get();
            if (max > 0 && cur >= max) return new Resolution(Outcome.GONE, null);
            if (l.clicks.compareAndSet(cur, cur + 1)) break;
        }
        l.stats.record(now, c.browser(), c.os(), c.device(), refHost);
        journal.queueClick(Json.write(orderedMap("op", "click", "code", code, "ts", now,
                "b", c.browser(), "o", c.os(), "d", c.device(), "r", refHost, "lc", l.createdAt)));
        return new Resolution(Outcome.FOUND, target);
    }

    @Override public void close() { journal.close(); }

    // ---------- internals ----------

    private static String randomCode(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(BASE62.charAt(RNG.nextInt(62)));
        return sb.toString();
    }

    private static Map<String, Object> orderedMap(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static String putLine(Link l) {
        return Json.write(orderedMap("op", "put", "code", l.code, "target", l.target, "title", l.title,
                "createdAt", l.createdAt, "expiresAt", l.expiresAt, "maxClicks", l.maxClicks, "enabled", l.enabled));
    }

    private void replay() throws IOException {
        for (String line : journal.readAll()) {
            if (line.isBlank()) continue;
            try {
                Object o = Json.parse(line);
                if (!(o instanceof Map<?, ?> m)) throw new IllegalArgumentException("not an object");
                String op = (String) m.get("op");
                String code = (String) m.get("code");
                if (!Validators.isCode(code)) throw new IllegalArgumentException("bad code");
                switch (op) {
                    case "put": {
                        Link l = links.get(code);
                        if (l == null) { l = new Link(code, ((Number) m.get("createdAt")).longValue()); }
                        l.target = (String) m.get("target");
                        l.title = (String) m.get("title");
                        l.expiresAt = ((Number) m.get("expiresAt")).longValue();
                        l.maxClicks = ((Number) m.get("maxClicks")).longValue();
                        l.enabled = (Boolean) m.get("enabled");
                        links.put(code, l);
                        break;
                    }
                    case "del": links.remove(code); break;
                    case "click": {
                        Link l = links.get(code);
                        if (l == null) break;
                        Object lc = m.get("lc");   // click belongs to an earlier incarnation of this alias
                        if (lc instanceof Number n && n.longValue() != l.createdAt) break;
                        l.clicks.incrementAndGet();
                        l.stats.record(((Number) m.get("ts")).longValue(), (String) m.get("b"), (String) m.get("o"),
                                (String) m.get("d"), (String) m.get("r"));
                        break;
                    }
                    default: throw new IllegalArgumentException("unknown op");
                }
            } catch (RuntimeException e) {
                corrupt++;
            }
        }
    }
}
