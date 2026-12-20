package prismly;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static prismly.Assert.*;

/** Public redirect behaviour, analytics and exactness under concurrent load. */
public class RedirectTest {
    static TestServer ts;
    static TestHttp http;
    static TestHttp.Sess admin;

    @BeforeAll public static void up() {
        ts = TestServer.start(c -> c.withRedirectLimit(1_000_000, 1_000_000));
        http = ts.http;
        admin = ts.login();
    }
    @AfterAll public static void down() { ts.close(); }

    static String make(String json) { return (String) http.create(admin, json).get("code"); }

    @Test public void redirectIs302WithExactLocationAndSecurityHeaders() {
        String code = make("{\"url\":\"https://example.com/a/b?c=d#e\"}");
        TestHttp.Resp r = http.get("/" + code);
        eq(302, r.status());
        eq("https://example.com/a/b?c=d#e", r.header("Location"));
        eq("no-store", r.header("Cache-Control"));
        eq("nosniff", r.header("X-Content-Type-Options"));
        eq("", r.body());
    }

    @Test public void queryStringsAndPathTricksCannotChangeTheDestination() {
        String code = make("{\"url\":\"https://example.com/safe\"}");
        eq("https://example.com/safe", http.get("/" + code + "?next=//evil.example&url=http://evil.example").header("Location"));
        eq(404, http.get("/" + code + "/").status());
        eq(404, http.get("/" + code + "/extra").status());
        eq(404, http.get("/" + code + "%2F").status());
        int dbl = http.get("//" + code).status();
        isTrue(dbl == 404 || dbl == 400, "double slash -> " + dbl);
    }

    @Test public void unknownCodesReturnAnInertHtmlPage() {
        TestHttp.Resp r = http.get("/zzzzzz9");
        eq(404, r.status());
        contains(r.header("Content-Type"), "text/html");
        notContains(r.body(), "zzzzzz9");
        String raw = http.raw("GET /%3Cscript%3Ealert(1)%3C HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        eq(404, TestHttp.rawStatus(raw));
        notContains(raw, "alert(1)");
    }

    @Test public void clicksAreCountedAndAnalyticsAreClassified() {
        String code = make("{\"url\":\"https://example.com/stats\"}");
        for (int i = 0; i < 3; i++) eq(302, http.get("/" + code, Map.of("User-Agent", TestHttp.CHROME, "Referer", "https://www.google.com/search?q=x")).status());
        eq(302, http.get("/" + code, Map.of("User-Agent", "Mozilla/5.0 (X11; Linux x86_64; rv:121.0) Gecko/20100101 Firefox/121.0")).status());
        Map<String, Object> st = http.get("/api/links/" + code + "/stats", admin).obj();
        eq(4L, st.get("clicks"));
        Map<?, ?> top = (Map<?, ?>) ((List<?>) st.get("browsers")).get(0);
        eq("Chrome", top.get("name")); eq(3L, top.get("count"));
        eq("Windows", ((Map<?, ?>) ((List<?>) st.get("os")).get(0)).get("name"));
        eq("google.com", ((Map<?, ?>) ((List<?>) st.get("referrers")).get(0)).get("name"));
        eq(30, ((List<?>) st.get("daily")).size());
        eq(4L, ((Map<?, ?>) ((List<?>) st.get("daily")).get(29)).get("count"));
        eq(4L, http.get("/api/links/" + code, admin).obj().get("clicks"));
    }

    @Test public void headRequestsDoNotCountAsClicks() {
        String code = make("{\"url\":\"https://example.com/head\"}");
        TestHttp.Resp r = http.send("HEAD", "/" + code, null, null);
        eq(302, r.status()); eq("https://example.com/head", r.header("Location"));
        eq(0L, http.get("/api/links/" + code, admin).obj().get("clicks"));
    }

    @Test public void disabledLinksLookNonexistent() {
        String code = make("{\"url\":\"https://example.com/off\"}");
        http.patch("/api/links/" + code, admin, "{\"enabled\":false}");
        eq(404, http.get("/" + code).status());
        eq("disabled", http.get("/api/links/" + code, admin).obj().get("status"));
    }

    @Test public void expiredLinksReturn410() throws Exception {
        String exp = java.time.Instant.now().plusMillis(1500).toString();
        String code = make("{\"url\":\"https://example.com/exp\",\"expiresAt\":\"" + exp + "\"}");
        eq(302, http.get("/" + code).status());
        Thread.sleep(2000);
        eq(410, http.get("/" + code).status());
        eq("expired", http.get("/api/links/" + code, admin).obj().get("status"));
        eq(1L, http.send("POST", "/api/links/purge-expired", admin.h(), "{}").obj().get("removed"));
        eq(404, http.get("/" + code).status());
    }

    @Test public void clickLimitIsEnforced() {
        String code = make("{\"url\":\"https://example.com/limit\",\"maxClicks\":3}");
        for (int i = 0; i < 3; i++) eq(302, http.get("/" + code).status());
        eq(410, http.get("/" + code).status());
        eq(410, http.get("/" + code).status());
        TestHttp.Resp l = http.get("/api/links/" + code, admin);
        eq("exhausted", l.obj().get("status")); eq(3L, l.obj().get("clicks"));
        http.patch("/api/links/" + code, admin, "{\"maxClicks\":0}");          // lifting the limit revives it
        eq(302, http.get("/" + code).status());
    }

    @Test public void redirectsStayExactUnderConcurrentLoad() throws Exception {
        String code = make("{\"url\":\"https://example.com/load\",\"alias\":\"load-test\"}");
        String limited = make("{\"url\":\"https://example.com/load2\",\"alias\":\"load-limited\",\"maxClicks\":500}");
        AtomicInteger ok = new AtomicInteger(), okLimited = new AtomicInteger(), goneLimited = new AtomicInteger(), bad = new AtomicInteger();
        ExecutorService ex = Executors.newFixedThreadPool(24);
        CountDownLatch go = new CountDownLatch(1);
        for (int t = 0; t < 24; t++) ex.submit(() -> {
            go.await();
            for (int i = 0; i < 60; i++) {
                int a = http.get("/" + code).status(); if (a == 302) ok.incrementAndGet(); else bad.incrementAndGet();
                int b = http.get("/" + limited).status(); if (b == 302) okLimited.incrementAndGet(); else if (b == 410) goneLimited.incrementAndGet(); else bad.incrementAndGet();
            }
            return null;
        });
        go.countDown(); ex.shutdown();
        isTrue(ex.awaitTermination(120, TimeUnit.SECONDS));
        eq(0, bad.get());
        eq(1440, ok.get());
        eq(500, okLimited.get()); eq(1440 - 500, goneLimited.get());
        eq(1440L, http.get("/api/links/" + code, admin).obj().get("clicks"));
        eq(500L, http.get("/api/links/" + limited, admin).obj().get("clicks"));
    }
}
