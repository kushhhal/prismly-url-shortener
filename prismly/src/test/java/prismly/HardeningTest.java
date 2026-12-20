package prismly;

import java.nio.file.*;
import java.util.*;
import static prismly.Assert.*;

/** Rate limiting, proxy handling, TLS-mode cookies, host-header abuse and restart durability. */
public class HardeningTest {
    @Test public void redirectRateLimitingReturns429WithRetryAfter() {
        try (TestServer t = TestServer.start(c -> c.withRedirectLimit(5, 0.001))) {
            TestHttp.Sess s = t.login();
            String code = (String) t.http.create(s, "{\"url\":\"https://example.com/rl\"}").get("code");
            for (int i = 0; i < 5; i++) eq(302, t.http.get("/" + code).status());
            TestHttp.Resp r = t.http.get("/" + code);
            eq(429, r.status());
            isTrue(Long.parseLong(r.header("Retry-After")) >= 1);
            eq(429, t.http.get("/unknown1").status());          // unknown codes are limited too (no free enumeration)
            eq(200, t.http.get("/health").status());            // other endpoints unaffected
            eq(200, t.http.get("/api/links", s).status());
            eq(5L, t.http.get("/api/links/" + code, s).obj().get("clicks"));   // throttled hits are not counted
        }
    }

    @Test public void forwardedHeadersAreIgnoredUnlessTheProxyIsTrusted() {
        try (TestServer t = TestServer.start(c -> c.withRedirectLimit(2, 0.001))) {
            TestHttp.Sess s = t.login();
            String code = (String) t.http.create(s, "{\"url\":\"https://example.com/xff\"}").get("code");
            for (int i = 0; i < 2; i++) eq(302, t.http.get("/" + code, Map.of("X-Forwarded-For", "10.9.9." + i)).status());
            eq(429, t.http.get("/" + code, Map.of("X-Forwarded-For", "10.9.9.99")).status());   // spoofing does not evade the limit
        }
    }

    @Test public void trustedProxyUsesTheLastForwardedAddress() {
        try (TestServer t = TestServer.start(c -> c.withRedirectLimit(2, 0.001).withTrustProxy(true))) {
            TestHttp.Sess s = t.login();
            String code = (String) t.http.create(s, "{\"url\":\"https://example.com/xff2\"}").get("code");
            for (int i = 0; i < 2; i++) eq(302, t.http.get("/" + code, Map.of("X-Forwarded-For", "9.9.9." + i + ", 1.1.1.1")).status());
            eq(429, t.http.get("/" + code, Map.of("X-Forwarded-For", "spoofed-" + 5 + ", 1.1.1.1")).status());   // client-supplied prefix is irrelevant
            eq(302, t.http.get("/" + code, Map.of("X-Forwarded-For", "2.2.2.2")).status());                       // a different real client
            eq(302, t.http.get("/" + code, Map.of("X-Forwarded-For", "not an ip <script>")).status());            // garbage falls back to socket address
        }
    }

    @Test public void tlsModeUsesHostPrefixedSecureCookieAndHsts() {
        try (TestServer t = TestServer.start(c -> c.withSecureCookies(true))) {
            TestHttp.Resp r = t.http.loginRaw(TestServer.USER, TestServer.PASS);
            status(200, r);
            String c = r.header("Set-Cookie");
            isTrue(c.startsWith("__Host-sid="), c);
            contains(c, "Secure"); contains(c, "HttpOnly"); contains(c, "SameSite=Strict"); notContains(c, "Domain");
            contains(r.header("Strict-Transport-Security"), "max-age=31536000");
            TestHttp.Sess s = TestHttp.sessOf(r);
            eq(200, t.http.get("/api/links", s).status());
            eq(401, t.http.get("/api/links", Map.of("Cookie", "sid=" + s.cookie().substring(s.cookie().indexOf('=') + 1))).status());   // wrong cookie name is not accepted
        }
    }

    @Test public void hostHeaderCannotInjectIntoGeneratedLinks() {
        try (TestServer t = TestServer.start()) {
            TestHttp.Sess s = t.login();
            t.http.create(s, "{\"url\":\"https://example.com/host\"}");
            String resp = t.http.raw("GET /api/links HTTP/1.1\r\nHost: evil.example/\"><script>alert(1)</script>\r\nCookie: " + s.cookie() + "\r\nConnection: close\r\n\r\n");
            eq(200, TestHttp.rawStatus(resp));
            notContains(resp, "<script>"); notContains(resp, "evil.example");
            contains(resp, "http://localhost/");
        }
    }

    @Test public void configuredBaseUrlIsUsedForShortLinksAndLoopProtection() {
        try (TestServer t = TestServer.start(c -> new Config(c.port(), c.bind(), c.dataDir(), c.webDir(), c.adminUser(), c.adminPassword(), false, false,
                "https://sho.rt", c.redirectBurst(), c.redirectPerSec(), c.maxLinks()))) {
            TestHttp.Sess s = t.login();
            String url = (String) t.http.create(s, "{\"url\":\"https://example.com/base\",\"alias\":\"based\"}").get("shortUrl");
            eq("https://sho.rt/based", url);
            eq(400, t.http.post("/api/links", s, "{\"url\":\"https://sho.rt/based\"}").status());
        }
    }

    @Test public void dataSurvivesARestartIncludingTrickyText() throws Exception {
        TestServer first = TestServer.start();
        try {
            TestHttp.Sess s = first.login();
            String title = "line1\nline2 \"quoted\" \\ back\\slash <b>&</b> \u00e9\u4e2d\uD83D\uDE00";
            first.http.create(s, Json.write(Map.of("url", "https://example.com/persist?x=1&y=%22", "alias", "persist-1", "title", title)));
            for (int i = 0; i < 5; i++) first.http.get("/persist-1", Map.of("User-Agent", TestHttp.CHROME));
            first.http.patch("/api/links/persist-1", s, "{\"maxClicks\":50}");
            first.stopKeepingData();
            String adminJson = Files.readString(first.dir.resolve("admin.json"));
            try (TestServer second = TestServer.start(first.dir, c -> c, false)) {
                eq(adminJson, Files.readString(first.dir.resolve("admin.json")));              // existing admin is never regenerated
                TestHttp.Sess s2 = second.login();
                eq(302, second.http.get("/persist-1").status());
                Map<String, Object> l = second.http.get("/api/links/persist-1", s2).obj();
                eq(6L, l.get("clicks")); eq(50L, l.get("maxClicks"));
                eq("line1line2 \"quoted\" \\ back\\slash <b>&</b> \u00e9\u4e2d\uD83D\uDE00", l.get("title"));   // control characters stripped, rest intact
                eq("https://example.com/persist?x=1&y=%22", l.get("target"));
                eq(0, second.server.store().corruptLines());
                eq("Chrome", ((Map<?, ?>) ((List<?>) second.http.get("/api/links/persist-1/stats", s2).obj().get("browsers")).get(0)).get("name"));
            }
        } finally { TestServer.deleteTree(first.dir); }
    }

    @Test public void weakConfiguredAdminPasswordRefusesToStart() {
        Path d = null;
        try {
            d = Files.createTempDirectory("prismly-weak");
            Path dir = d;
            throwsEx(IllegalArgumentException.class, () -> Server.start(Config.of(dir, Path.of("web")).withPort(0).withAdmin("admin", "password123")));
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
        finally { if (d != null) TestServer.deleteTree(d); }
    }

    @Test public void missingUiFilesFailFastWithAHelpfulMessage() throws Exception {
        Path d = Files.createTempDirectory("prismly-noweb");
        try {
            Exception e = throwsEx(java.io.IOException.class, () -> Server.start(Config.of(d, d.resolve("nowhere")).withPort(0).withAdmin("admin", TestServer.PASS)));
            contains(e.getMessage(), "Missing UI file");
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void generatedAdminPasswordIsCreatedOnFirstRunOnly() throws Exception {
        Path d = Files.createTempDirectory("prismly-gen");
        try {
            Server a = Server.start(Config.of(d, Path.of("web")).withPort(0));
            String pw = a.admin().generatedPassword();
            notNull(pw); isTrue(a.admin().wasCreatedNow());
            isNull(Passwords.checkPolicy(pw, "admin"));
            a.close();
            Server b = Server.start(Config.of(d, Path.of("web")).withPort(0));
            isFalse(b.admin().wasCreatedNow()); isNull(b.admin().generatedPassword());
            TestHttp h = new TestHttp(b.port());
            eq(200, h.loginRaw("admin", pw).status());
            b.close();
        } finally { TestServer.deleteTree(d); }
    }

    @Test public void slowAndAbusiveClientsDoNotBlockOtherRequests() throws Exception {
        try (TestServer t = TestServer.start()) {
            List<java.net.Socket> hung = new ArrayList<>();
            try {
                for (int i = 0; i < 20; i++) {                       // 20 half-open requests that never finish
                    java.net.Socket s = new java.net.Socket("127.0.0.1", t.http.port);
                    s.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n".getBytes());
                    s.getOutputStream().flush();
                    hung.add(s);
                }
                long t0 = System.currentTimeMillis();
                eq(200, t.http.get("/health").status());
                isTrue(System.currentTimeMillis() - t0 < 3000, "server stalled behind slow clients");
            } finally { for (java.net.Socket s : hung) s.close(); }
        }
    }
}
