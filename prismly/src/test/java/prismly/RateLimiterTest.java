package prismly;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static prismly.Assert.*;

public class RateLimiterTest {
    @Test public void allowsBurstThenBlocks() {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(5, 1, t::get, 1000);
        for (int i = 0; i < 5; i++) isTrue(r.tryAcquire("a"));
        isFalse(r.tryAcquire("a"));
    }

    @Test public void refillsAtTheConfiguredRate() {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(5, 1, t::get, 1000);
        for (int i = 0; i < 5; i++) r.tryAcquire("a");
        t.addAndGet(2_000_000_000L);
        isTrue(r.tryAcquire("a")); isTrue(r.tryAcquire("a")); isFalse(r.tryAcquire("a"));
    }

    @Test public void neverExceedsBurstAfterLongIdle() {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(3, 10, t::get, 1000);
        t.addAndGet(3_600_000_000_000L);
        int ok = 0;
        for (int i = 0; i < 20; i++) if (r.tryAcquire("a")) ok++;
        eq(3, ok);
    }

    @Test public void keysAreIndependent() {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(1, 0.001, t::get, 1000);
        isTrue(r.tryAcquire("a")); isFalse(r.tryAcquire("a")); isTrue(r.tryAcquire("b"));
    }

    @Test public void memoryStaysBoundedUnderKeyFlood() {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(5, 1, t::get, 100);
        for (int i = 0; i < 20_000; i++) r.tryAcquire("ip-" + i);
        isTrue(r.trackedKeys() <= 101, "tracked " + r.trackedKeys());
    }

    @Test public void exactlyBurstAdmittedUnderConcurrency() throws Exception {
        AtomicLong t = new AtomicLong();
        RateLimiter r = new RateLimiter(100, 0.000001, t::get, 1000);
        AtomicInteger ok = new AtomicInteger();
        ExecutorService ex = Executors.newFixedThreadPool(32);
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 64; i++) ex.submit(() -> { go.await(); for (int k = 0; k < 50; k++) if (r.tryAcquire("same")) ok.incrementAndGet(); return null; });
        go.countDown();
        ex.shutdown();
        isTrue(ex.awaitTermination(30, TimeUnit.SECONDS));
        eq(100, ok.get());
    }

    @Test public void rejectsInvalidConfiguration() {
        throwsEx(IllegalArgumentException.class, () -> new RateLimiter(0, 1));
        throwsEx(IllegalArgumentException.class, () -> new RateLimiter(1, 0));
        isTrue(new RateLimiter(1, 0.001).retryAfterSeconds() >= 1);
    }
}
