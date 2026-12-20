package prismly;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static prismly.Assert.*;

public class StoreTest {
    static final UserAgents.Client CHROME = new UserAgents.Client("Chrome", "Windows", "Desktop");
    static final long DAY = 86_400_000L;

    static Path tmp() throws Exception { return Files.createTempDirectory("prismly-store"); }
    static Store open(Path d, AtomicLong clock) throws Exception { return new Store(d, 100_000, clock::get); }
    static Store open(Path d) throws Exception { return new Store(d, 100_000); }

    @Test public void generatesRandomSevenCharBase62Codes() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            Link l = s.create("https://example.com", null, 0, 0, "");
            isTrue(l.code.matches("[0-9A-Za-z]{7}"), l.code);
            eq("https://example.com", l.target());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void generatedCodesAreUnique() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < 1500; i++) isTrue(seen.add(s.create("https://example.com/" + i, null, 0, 0, "").code), "collision");
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void customAliasesConflictAndAreCaseSensitive() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            s.create("https://a.example", "Sale", 0, 0, "");
            throwsEx(Store.Conflict.class, () -> s.create("https://b.example", "Sale", 0, 0, ""));
            s.create("https://c.example", "sale", 0, 0, "");
            eq("https://a.example", s.get("Sale").target());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void concurrentAliasClaimsHaveExactlyOneWinner() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            AtomicInteger won = new AtomicInteger(), lost = new AtomicInteger();
            ExecutorService ex = Executors.newFixedThreadPool(32);
            CountDownLatch go = new CountDownLatch(1);
            for (int i = 0; i < 64; i++) {
                int n = i;
                ex.submit(() -> { go.await(); try { s.create("https://x.example/" + n, "race-alias", 0, 0, ""); won.incrementAndGet(); } catch (Store.Conflict e) { lost.incrementAndGet(); } return null; });
            }
            go.countDown(); ex.shutdown();
            isTrue(ex.awaitTermination(60, TimeUnit.SECONDS));
            eq(1, won.get()); eq(63, lost.get()); eq(1, s.size());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void resolveCoversEveryOutcome() throws Exception {
        Path d = tmp();
        AtomicLong clock = new AtomicLong(1_000_000);
        try (Store s = open(d, clock)) {
            eq(Store.Outcome.NOT_FOUND, s.resolve("nope123", true, CHROME, "Direct").outcome());
            Link l = s.create("https://example.com", "live-one", clock.get() + 1000, 0, "");
            eq(Store.Outcome.FOUND, s.resolve("live-one", true, CHROME, "Direct").outcome());
            clock.addAndGet(999);
            eq(Store.Outcome.FOUND, s.resolve("live-one", true, CHROME, "Direct").outcome());
            clock.addAndGet(1);
            eq(Store.Outcome.GONE, s.resolve("live-one", true, CHROME, "Direct").outcome());
            eq(Link.Status.EXPIRED, l.status(clock.get()));
            s.create("https://example.com", "paused", 0, 0, "");
            s.update("paused", Map.of("enabled", false));
            eq(Store.Outcome.NOT_FOUND, s.resolve("paused", true, CHROME, "Direct").outcome());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void maxClicksIsExactUnderHeavyConcurrency() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            s.create("https://example.com", "limited", 0, 250, "");
            AtomicInteger found = new AtomicInteger(), gone = new AtomicInteger();
            ExecutorService ex = Executors.newFixedThreadPool(32);
            CountDownLatch go = new CountDownLatch(1);
            for (int t = 0; t < 32; t++) ex.submit(() -> { go.await(); for (int i = 0; i < 100; i++) {
                if (s.resolve("limited", true, CHROME, "Direct").outcome() == Store.Outcome.FOUND) found.incrementAndGet(); else gone.incrementAndGet(); } return null; });
            go.countDown(); ex.shutdown();
            isTrue(ex.awaitTermination(60, TimeUnit.SECONDS));
            eq(250, found.get()); eq(3200 - 250, gone.get()); eq(250, s.get("limited").clicks());
            eq(Link.Status.EXHAUSTED, s.get("limited").status(s.now()));
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void uncountedResolvesDoNotChangeStats() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            s.create("https://example.com", "headonly", 0, 0, "");
            for (int i = 0; i < 10; i++) eq(Store.Outcome.FOUND, s.resolve("headonly", false, CHROME, "Direct").outcome());
            eq(0, s.get("headonly").clicks());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void updateChangesFieldsAndUnknownCodeFails() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            s.create("https://old.example", "edit-me", 0, 0, "old");
            Link l = s.update("edit-me", Map.of("target", "https://new.example", "title", "new", "maxClicks", 5L, "expiresAt", 123L, "enabled", false));
            eq("https://new.example", l.target()); eq("new", l.title()); eq(5, l.maxClicks()); eq(123, l.expiresAt()); isFalse(l.enabled());
            throwsEx(Store.NotFound.class, () -> s.update("missing", Map.of("title", "x")));
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void searchFiltersSortsAndPaginates() throws Exception {
        Path d = tmp();
        AtomicLong clock = new AtomicLong(1000);
        try (Store s = open(d, clock)) {
            for (int i = 0; i < 25; i++) { clock.incrementAndGet(); s.create("https://example.com/p" + i, "link-" + String.format("%02d", i), 0, 0, i % 5 == 0 ? "promo" : "misc"); }
            Store.Page p = s.search("", 1, 10);
            eq(25, p.total()); eq("link-24", p.items().get(0).code);
            eq(5, s.search("", 3, 10).items().size());
            eq(0, s.search("", 9, 10).items().size());
            eq(5, s.search("PROMO", 1, 50).total());
            eq(1, s.search("link-07", 1, 50).total());
            eq(1, s.search("/p13", 1, 50).total());
            eq(0, s.search("zzz", 1, 50).total());
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void stateAndAnalyticsSurviveRestart() throws Exception {
        Path d = tmp();
        try {
            try (Store s = open(d)) {
                s.create("https://example.com/a", "keep-me", System.currentTimeMillis() + DAY, 99, "Title \"quoted\" <b>");
                s.create("https://example.com/b", "paused-1", 0, 0, "");
                s.update("paused-1", Map.of("enabled", false));
                for (int i = 0; i < 7; i++) s.resolve("keep-me", true, CHROME, "google.com");
                s.resolve("keep-me", true, new UserAgents.Client("Firefox", "Linux", "Desktop"), "Direct");
            }
            try (Store s = open(d)) {
                eq(2, s.size()); eq(0, s.corruptLines());
                Link l = s.get("keep-me");
                eq(8, l.clicks()); eq(99, l.maxClicks()); eq("Title \"quoted\" <b>", l.title());
                eq(7, l.stats.browser.get("Chrome").sum()); eq(1, l.stats.browser.get("Firefox").sum());
                eq(7, l.stats.referrer.get("google.com").sum());
                isFalse(s.get("paused-1").enabled());
            }
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void deleteIsPersistentAndAliasCanBeReused() throws Exception {
        Path d = tmp();
        try {
            try (Store s = open(d)) {
                s.create("https://example.com", "again1", 0, 0, "");
                for (int i = 0; i < 3; i++) s.resolve("again1", true, CHROME, "Direct");
                isTrue(s.delete("again1")); isFalse(s.delete("again1"));
                s.create("https://example.org", "again1", 0, 0, "");
                s.resolve("again1", true, CHROME, "Direct");
            }
            try (Store s = open(d)) {
                eq(1, s.size()); eq(1, s.get("again1").clicks()); eq("https://example.org", s.get("again1").target()); eq(0, s.corruptLines());
            }
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void clicksForDeletedLinksAreIgnoredOnReplay() throws Exception {
        Path d = tmp();
        try {
            try (Store s = open(d)) { s.create("https://example.com", "gone-soon", 0, 0, ""); s.resolve("gone-soon", true, CHROME, "Direct"); s.delete("gone-soon"); }
            try (Store s = open(d)) { eq(0, s.size()); eq(0, s.corruptLines()); }
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void recoversFromCorruptAndTornJournalLines() throws Exception {
        Path d = tmp();
        try {
            try (Store s = open(d)) { s.create("https://example.com/ok", "good-one", 0, 0, "fine"); }
            Path j = d.resolve("journal.log");
            String junk = "this is not json\n{\"op\":\"put\",\"code\":\"x\"}\n{\"op\":\"zzz\",\"code\":\"valid-code\"}\n\n[1,2,3]\n{\"op\":\"put\",\"code\":\"torn-one\",\"target\":\"https://tor";
            Files.write(j, junk.getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
            try (Store s = open(d)) {
                eq(1, s.size()); notNull(s.get("good-one"));
                isTrue(s.corruptLines() >= 4, "corrupt=" + s.corruptLines());
                s.create("https://example.com/after", "after-torn", 0, 0, "");   // must not be glued to the torn line
            }
            try (Store s = open(d)) { eq(2, s.size()); notNull(s.get("after-torn")); notNull(s.get("good-one")); }
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void purgeExpiredRemovesOnlyExpiredAndPersists() throws Exception {
        Path d = tmp();
        AtomicLong clock = new AtomicLong(10_000);
        try {
            try (Store s = open(d, clock)) {
                s.create("https://a.example", "will-expire", clock.get() + 100, 0, "");
                s.create("https://b.example", "lives-on", clock.get() + 1_000_000, 0, "");
                s.create("https://c.example", "never-exp", 0, 0, "");
                clock.addAndGet(500);
                eq(1, s.purgeExpired()); eq(0, s.purgeExpired());
            }
            try (Store s = open(d, clock)) { eq(2, s.size()); isNull(s.get("will-expire")); }
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void enforcesTheLinkLimit() throws Exception {
        Path d = tmp();
        try (Store s = new Store(d, 3)) {
            for (int i = 0; i < 3; i++) s.create("https://example.com/" + i, null, 0, 0, "");
            throwsEx(Store.LimitReached.class, () -> s.create("https://example.com/x", null, 0, 0, ""));
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void hostileReferrersCannotExhaustMemory() throws Exception {
        Path d = tmp();
        try (Store s = open(d)) {
            s.create("https://example.com", "referrers", 0, 0, "");
            for (int i = 0; i < 2000; i++) s.resolve("referrers", true, CHROME, "evil-" + i + ".example");
            Link l = s.get("referrers");
            isTrue(l.stats.referrer.size() <= Stats.MAX_KEYS, "size=" + l.stats.referrer.size());
            long sum = 0; for (var a : l.stats.referrer.values()) sum += a.sum();
            eq(2000, sum);
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void concurrentClicksAreCountedAndDurablyJournaled() throws Exception {
        Path d = tmp();
        try {
            try (Store s = open(d)) {
                s.create("https://example.com", "busy-link", 0, 0, "");
                ExecutorService ex = Executors.newFixedThreadPool(16);
                for (int t = 0; t < 16; t++) ex.submit(() -> { for (int i = 0; i < 500; i++) s.resolve("busy-link", true, CHROME, "Direct"); });
                ex.shutdown();
                isTrue(ex.awaitTermination(60, TimeUnit.SECONDS));
                eq(8000, s.get("busy-link").clicks());
                long days = 0; for (var a : s.get("busy-link").stats.day.values()) days += a.sum();
                eq(8000, days); eq(0, s.droppedClickEvents());
            }
            try (Store s = open(d)) { eq(8000, s.get("busy-link").clicks()); eq(0, s.corruptLines()); }
        } finally { TestServer.deleteTree(d); }
    }
}
