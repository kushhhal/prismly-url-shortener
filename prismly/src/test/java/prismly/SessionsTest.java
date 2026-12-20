package prismly;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static prismly.Assert.*;

public class SessionsTest {
    static final long MIN = 60_000L;

    @Test public void createsAndLooksUpSessions() {
        Sessions s = new Sessions();
        Sessions.Issued i = s.create("admin");
        eq("admin", s.get(i.token()).username);
        eq(i.session().csrf, s.get(i.token()).csrf);
    }

    @Test public void tokensAreUniqueAndHighEntropy() {
        Sessions s = new Sessions(System::currentTimeMillis, 30 * MIN, 480 * MIN, 5000);
        Set<String> tokens = new HashSet<>(), csrfs = new HashSet<>();
        for (int n = 0; n < 2000; n++) {
            Sessions.Issued i = s.create("admin");
            eq(43, i.token().length());
            isTrue(i.token().matches("[A-Za-z0-9_-]{43}"));
            isTrue(tokens.add(i.token()), "duplicate token");
            isTrue(csrfs.add(i.session().csrf), "duplicate csrf");
            isFalse(i.token().equals(i.session().csrf));
        }
    }

    @Test public void rejectsUnknownAndMalformedTokens() {
        Sessions s = new Sessions();
        s.create("admin");
        for (String t : new String[]{null, "", "abc", "A".repeat(43), "A".repeat(44), "=".repeat(43), "../".repeat(15), "a b".repeat(15)})
            isNull(s.get(t));
    }

    @Test public void idleTimeoutExpiresSessionsButActivityExtendsThem() {
        AtomicLong c = new AtomicLong(0);
        Sessions s = new Sessions(c::get, 30 * MIN, 480 * MIN, 10);
        String t = s.create("admin").token();
        c.set(29 * MIN); notNull(s.get(t));
        c.set(58 * MIN); notNull(s.get(t));
        c.set(58 * MIN + 30 * MIN); isNull(s.get(t));
    }

    @Test public void absoluteTimeoutAppliesEvenWithContinuousActivity() {
        AtomicLong c = new AtomicLong(0);
        Sessions s = new Sessions(c::get, 30 * MIN, 120 * MIN, 10);
        String t = s.create("admin").token();
        for (long m = 10; m < 120; m += 10) { c.set(m * MIN); notNull(s.get(t)); }
        c.set(120 * MIN);
        isNull(s.get(t));
    }

    @Test public void invalidateRemovesOnlyThatSession() {
        Sessions s = new Sessions();
        Sessions.Issued a = s.create("admin"), b = s.create("admin");
        s.invalidate(a.token());
        isNull(s.get(a.token())); notNull(s.get(b.token()));
        s.invalidate("garbage"); s.invalidate(null);
    }

    @Test public void invalidateAllSignsEveryoneOut() {
        Sessions s = new Sessions();
        Sessions.Issued a = s.create("admin"), b = s.create("admin");
        s.invalidateAll();
        isNull(s.get(a.token())); isNull(s.get(b.token()));
        eq(0, s.count());
    }

    @Test public void capEvictsTheOldestSessions() {
        AtomicLong c = new AtomicLong(0);
        Sessions s = new Sessions(c::get, 30 * MIN, 480 * MIN, 3);
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 5; i++) { c.addAndGet(10); tokens.add(s.create("admin").token()); }
        eq(3, s.count());
        isNull(s.get(tokens.get(0))); isNull(s.get(tokens.get(1)));
        notNull(s.get(tokens.get(4)));
    }

    @Test public void expiredSessionsArePurgedOnCreate() {
        AtomicLong c = new AtomicLong(0);
        Sessions s = new Sessions(c::get, 10 * MIN, 480 * MIN, 50);
        for (int i = 0; i < 10; i++) s.create("admin");
        c.set(11 * MIN);
        s.create("admin");
        eq(1, s.count());
    }
}
