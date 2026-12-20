package prismly;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static prismly.Assert.*;

public class LoginGuardTest {
    static final long MIN = 60_000L;

    static LoginGuard guard(AtomicLong clock) { return new LoginGuard(clock::get, 5, 20, 15 * MIN, 15 * MIN); }

    @Test public void locksAfterFiveFailuresFromOneIp() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 4; i++) { g.failure("1.1.1.1", "admin"); eq(0, g.lockedForSeconds("1.1.1.1", "admin")); }
        g.failure("1.1.1.1", "admin");
        isTrue(g.lockedForSeconds("1.1.1.1", "admin") > 0);
    }

    @Test public void lockoutReportsRemainingTimeAndExpires() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 5; i++) g.failure("1.1.1.1", "admin");
        long s = g.lockedForSeconds("1.1.1.1", "admin");
        isTrue(s > 890 && s <= 900, "seconds=" + s);
        c.addAndGet(14 * MIN);
        isTrue(g.lockedForSeconds("1.1.1.1", "admin") > 0);
        c.addAndGet(MIN + 1);
        eq(0, g.lockedForSeconds("1.1.1.1", "admin"));
    }

    @Test public void countersRestartAfterALockoutEnds() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 5; i++) g.failure("1.1.1.1", "admin");
        c.addAndGet(16 * MIN);
        for (int i = 0; i < 4; i++) g.failure("1.1.1.1", "admin");
        eq(0, g.lockedForSeconds("1.1.1.1", "admin"));
        g.failure("1.1.1.1", "admin");
        isTrue(g.lockedForSeconds("1.1.1.1", "admin") > 0);
    }

    @Test public void successResetsTheCounters() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 4; i++) g.failure("1.1.1.1", "admin");
        g.success("1.1.1.1", "admin");
        for (int i = 0; i < 4; i++) g.failure("1.1.1.1", "admin");
        eq(0, g.lockedForSeconds("1.1.1.1", "admin"));
    }

    @Test public void failuresOutsideTheWindowDoNotAccumulate() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 4; i++) g.failure("1.1.1.1", "admin");
        c.addAndGet(15 * MIN + 1);
        for (int i = 0; i < 4; i++) g.failure("1.1.1.1", "admin");
        eq(0, g.lockedForSeconds("1.1.1.1", "admin"));
    }

    @Test public void otherClientsAreNotLockedByOneAttacker() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 5; i++) g.failure("6.6.6.6", "admin");
        isTrue(g.lockedForSeconds("6.6.6.6", "admin") > 0);
        eq(0, g.lockedForSeconds("2.2.2.2", "admin"));
    }

    @Test public void distributedAttackOnOneUsernameLocksThatUsername() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 20; i++) g.failure("10.0.0." + i, "admin");
        isTrue(g.lockedForSeconds("200.200.200.200", "admin") > 0);
        eq(0, g.lockedForSeconds("200.200.200.200", "someone-else"));
    }

    @Test public void usernamesAreCaseInsensitive() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 20; i++) g.failure("10.0.0." + i, i % 2 == 0 ? "ADMIN" : "admin");
        isTrue(g.lockedForSeconds("9.9.9.9", "AdMiN") > 0);
    }

    @Test public void survivesAFloodOfDistinctClients() {
        AtomicLong c = new AtomicLong(1000);
        LoginGuard g = guard(c);
        for (int i = 0; i < 30_000; i++) g.failure("ip" + i, "user" + i);
        for (int i = 0; i < 5; i++) g.failure("attacker", "x");
        isTrue(g.lockedForSeconds("attacker", "x") > 0);
    }

    @Test public void concurrentFailuresStillTriggerLockout() throws Exception {
        LoginGuard g = new LoginGuard();
        ExecutorService ex = Executors.newFixedThreadPool(16);
        for (int i = 0; i < 16; i++) ex.submit(() -> { for (int k = 0; k < 10; k++) g.failure("3.3.3.3", "admin"); });
        ex.shutdown();
        isTrue(ex.awaitTermination(10, TimeUnit.SECONDS));
        isTrue(g.lockedForSeconds("3.3.3.3", "admin") > 0);
    }
}
