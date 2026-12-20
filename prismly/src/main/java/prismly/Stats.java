package prismly;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Per-link click analytics. Key cardinality is capped so hostile referrers cannot exhaust memory. */
final class Stats {
    static final int MAX_KEYS = 200;
    private static final int MAX_DAYS = 4000;

    final ConcurrentHashMap<String, LongAdder> day = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, LongAdder> browser = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, LongAdder> os = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, LongAdder> device = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, LongAdder> referrer = new ConcurrentHashMap<>();
    volatile long lastClickAt;

    static String dayKey(long ts) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(ts), ZoneOffset.UTC).toString();
    }

    void record(long ts, String b, String o, String d, String r) {
        inc(day, dayKey(ts), MAX_DAYS);
        inc(browser, b, MAX_KEYS);
        inc(os, o, MAX_KEYS);
        inc(device, d, MAX_KEYS);
        inc(referrer, r, MAX_KEYS);
        if (ts > lastClickAt) lastClickAt = ts;
    }

    private static void inc(ConcurrentHashMap<String, LongAdder> m, String k, int cap) {
        LongAdder a = m.get(k);
        if (a == null) {
            if (m.size() >= cap - 1) k = "Other";   // reserve one slot for the overflow bucket
            a = m.computeIfAbsent(k, x -> new LongAdder());
        }
        a.increment();
    }
}
