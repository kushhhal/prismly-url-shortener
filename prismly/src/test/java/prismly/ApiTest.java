package prismly;

import java.nio.file.*;
import java.util.*;
import static prismly.Assert.*;

/** End-to-end tests of authentication, CSRF protection and the admin API against a real server. */
public class ApiTest {
    static TestServer ts;
    static TestHttp http;
    static final Map<String, String> JSON = Map.of("Content-Type", "application/json");

    @BeforeAll public static void up() { ts = TestServer.start(); http = ts.http; }
    @AfterAll public static void down() { ts.close(); }

    // ---------------- static UI & headers ----------------

    @Test public void indexIsServedWithStrictSecurityHeaders() {
        TestHttp.Resp r = http.get("/");
        status(200, r);
        contains(r.header("Content-Type"), "text/html");
        contains(r.header("Content-Security-Policy"), "default-src 'none'");
        contains(r.header("Content-Security-Policy"), "frame-ancestors 'none'");
        notContains(r.header("Content-Security-Policy"), "unsafe-inline");
        notContains(r.header("Content-Security-Policy"), "unsafe-eval");
        eq("DENY", r.header("X-Frame-Options"));
        eq("nosniff", r.header("X-Content-Type-Options"));
        eq("no-referrer", r.header("Referrer-Policy"));
        eq("same-origin", r.header("Cross-Origin-Opener-Policy"));
        isNull(r.header("Strict-Transport-Security"));   // plain-http mode
        contains(r.body(), "Prismly");
    }

    @Test public void adminAliasAndAssetsAreServed() {
        status(200, http.get("/admin"));
        contains(http.get("/app.js").header("Content-Type"), "javascript");
        contains(http.get("/style.css").header("Content-Type"), "text/css");
        contains(http.get("/favicon.svg").header("Content-Type"), "image/svg+xml");
        status(404, http.get("/index.html"));
        status(404, http.get("/build.sh"));
    }

    @Test public void healthEndpointWorksAndHeadHasNoBody() {
        eq("ok", http.get("/health").obj().get("status"));
        TestHttp.Resp h = http.send("HEAD", "/", null, null);
        status(200, h); eq("", h.body());
    }

    @Test public void uiSourceHasNoInlineScriptsStylesOrDangerousSinks() throws Exception {
        String html = Files.readString(Path.of("web/index.html")), js = Files.readString(Path.of("web/app.js"));
        isFalse(html.matches("(?s).*<script(?![^>]*\\bsrc=)[^>]*>.*"), "inline <script> found");
        notContains(html, " style=");
        notContains(html, "onclick=");
        for (String sink : new String[]{"innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval(", "new Function", "localStorage", "sessionStorage"})
            notContains(js, sink);
    }

    @Test public void pathTraversalAttemptsNeverLeakFiles() {
        for (String p : new String[]{"/../../etc/passwd", "/%2e%2e/%2e%2e/etc/passwd", "/..%2f..%2fetc%2fpasswd", "/static/../../src/main/java/prismly/Server.java",
                "/web/app.js/../../pom.xml", "/%00", "/....//....//etc/passwd", "/api/../../etc/passwd"}) {
            String resp = http.raw("GET " + p + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            int st = TestHttp.rawStatus(resp);
            isTrue(st == 404 || st == 400 || st == 401, p + " -> " + st);
            notContains(resp, "root:"); notContains(resp, "package prismly");
        }
    }

    @Test public void unsupportedMethodsAreRejected() {
        status(405, http.send("OPTIONS", "/", null, null));
        status(405, http.send("DELETE", "/", null, null));
        status(405, http.send("PUT", "/api/login", JSON, "{}"));
        status(405, http.send("POST", "/health", null, null));
        TestHttp.Resp r = http.send("TRACE", "/", null, null);
        isTrue(r.status() == 405 || r.status() == 501, "TRACE -> " + r.status());
        isTrue(TestHttp.rawStatus(http.raw("GARBAGE\r\n\r\n")) == 400 || http.raw("GARBAGE\r\n\r\n").isEmpty());
    }

    // ---------------- authentication ----------------

    @Test public void everyAdminEndpointRequiresASession() {
        String[][] eps = {{"GET", "/api/links"}, {"POST", "/api/links"}, {"GET", "/api/overview"}, {"GET", "/api/links/abc1234"}, {"PATCH", "/api/links/abc1234"},
                {"DELETE", "/api/links/abc1234"}, {"GET", "/api/links/abc1234/stats"}, {"GET", "/api/links/export.csv"}, {"POST", "/api/password"},
                {"POST", "/api/logout"}, {"POST", "/api/links/purge-expired"}, {"GET", "/api/unknown"}, {"GET", "/api/"}};
        for (String[] e : eps) {
            TestHttp.Resp r = http.send(e[0], e[1], e[0].equals("GET") ? null : JSON, e[0].equals("GET") ? null : "{}");
            eq(401, r.status());
            eq("unauthorized", r.obj().get("error"));
        }
    }

    @Test public void sessionEndpointReportsAnonymousThenAuthenticated() {
        eq(false, http.get("/api/session").obj().get("authenticated"));
        TestHttp.Sess s = ts.login();
        Map<String, Object> m = http.get("/api/session", s).obj();
        eq(true, m.get("authenticated")); eq("admin", m.get("username")); eq(s.csrf(), m.get("csrfToken"));
    }

    @Test public void loginCookieIsHardened() {
        TestHttp.Resp r = http.loginRaw(TestServer.USER, TestServer.PASS);
        status(200, r);
        String c = r.header("Set-Cookie");
        isTrue(c.startsWith("sid="));
        contains(c, "HttpOnly"); contains(c, "SameSite=Strict"); contains(c, "Path=/"); contains(c, "Max-Age=");
        notContains(c, "Domain");
        eq(43, c.substring(4, c.indexOf(';')).length());
        eq("no-store", r.header("Cache-Control"));
    }

    @Test public void loginRejectsMalformedRequests() {
        eq(415, http.send("POST", "/api/login", Map.of("Content-Type", "text/plain"), "{}").status());
        eq(415, http.send("POST", "/api/login", Map.of("Content-Type", "application/x-www-form-urlencoded"), "username=admin&password=x").status());
        eq(415, http.send("POST", "/api/login", null, "{}").status());
        for (String body : new String[]{"{", "[]", "null", "\"x\"", "{}", "{\"username\":\"admin\"}", "{\"username\":123,\"password\":\"x\"}", "{\"username\":\"a\",\"password\":null}"})
            eq(400, http.send("POST", "/api/login", JSON, body).status());
    }

    @Test public void crossOriginLoginIsBlockedEvenWithCorrectPassword() {
        String body = Json.write(Map.of("username", TestServer.USER, "password", TestServer.PASS));
        eq(403, http.send("POST", "/api/login", Map.of("Content-Type", "application/json", "Origin", "http://evil.example"), body).status());
        eq(403, http.send("POST", "/api/login", Map.of("Content-Type", "application/json", "Origin", "null"), body).status());
        eq(403, http.send("POST", "/api/login", Map.of("Content-Type", "application/json", "Sec-Fetch-Site", "cross-site"), body).status());
        eq(200, http.send("POST", "/api/login", Map.of("Content-Type", "application/json", "Origin", http.base, "Sec-Fetch-Site", "same-origin"), body).status());
    }

    @Test public void eachLoginIssuesAFreshSessionAndRetiresTheOldCookie() {
        TestHttp.Sess a = ts.login();
        String body = Json.write(Map.of("username", TestServer.USER, "password", TestServer.PASS));
        TestHttp.Resp r = http.send("POST", "/api/login", Map.of("Content-Type", "application/json", "Cookie", a.cookie()), body);
        status(200, r);
        TestHttp.Sess b = TestHttp.sessOf(r);
        isFalse(a.cookie().equals(b.cookie()));
        eq(401, http.get("/api/links", a).status());   // fixation defence: presented cookie is retired
        eq(200, http.get("/api/links", b).status());
    }

    @Test public void logoutInvalidatesTheSession() {
        TestHttp.Sess s = ts.login();
        TestHttp.Resp r = http.post("/api/logout", s, "{}");
        status(204, r);
        contains(r.header("Set-Cookie"), "Max-Age=0");
        eq(401, http.get("/api/links", s).status());
    }

    @Test public void forgedOrTamperedCookiesAreRejected() {
        TestHttp.Sess s = ts.login();
        String v = s.cookie();
        char last = v.charAt(v.length() - 1);
        String tampered = v.substring(0, v.length() - 1) + (last == 'A' ? 'B' : 'A');
        for (String c : new String[]{tampered, "sid=" + "A".repeat(43), "sid=", "sid=" + "x".repeat(5000), "sid=zzz; sid=" + v.substring(4), "other=" + v.substring(4), "sid=%00"})
            eq(401, http.get("/api/links", Map.of("Cookie", c)).status());
    }

    // ---------------- CSRF / origin ----------------

    @Test public void mutationsNeedAValidCsrfToken() {
        TestHttp.Sess s = ts.login();
        String body = "{\"url\":\"https://example.com/csrf\"}";
        eq(403, http.send("POST", "/api/links", Map.of("Cookie", s.cookie(), "Content-Type", "application/json"), body).status());
        eq(403, http.send("POST", "/api/links", Map.of("Cookie", s.cookie(), "Content-Type", "application/json", "X-CSRF-Token", "wrong"), body).status());
        eq(403, http.send("POST", "/api/links", Map.of("Cookie", s.cookie(), "Content-Type", "application/json", "X-CSRF-Token", ""), body).status());
        status(201, http.post("/api/links", s, body));
        status(200, http.get("/api/links", s));   // reads need no token
    }

    @Test public void csrfTokenOfAnotherSessionIsRejected() {
        TestHttp.Sess a = ts.login(), b = ts.login();
        isFalse(a.csrf().equals(b.csrf()));
        eq(403, http.send("POST", "/api/links", Map.of("Cookie", a.cookie(), "X-CSRF-Token", b.csrf(), "Content-Type", "application/json"), "{\"url\":\"https://example.com\"}").status());
    }

    @Test public void crossOriginMutationsAreBlockedDespiteValidCredentials() {
        TestHttp.Sess s = ts.login();
        String body = "{\"url\":\"https://example.com/origin\"}";
        Map<String, String> evil = new HashMap<>(s.h()); evil.put("Origin", "http://evil.example");
        eq(403, http.send("POST", "/api/links", evil, body).status());
        Map<String, String> site = new HashMap<>(s.h()); site.put("Sec-Fetch-Site", "same-site");
        eq(403, http.send("POST", "/api/links", site, body).status());
        Map<String, String> good = new HashMap<>(s.h()); good.put("Origin", http.base);
        eq(201, http.send("POST", "/api/links", good, body).status());
    }

    @Test public void mutationsRequireJsonContentType() {
        TestHttp.Sess s = ts.login();
        for (String ct : new String[]{"text/plain", "application/x-www-form-urlencoded", "multipart/form-data; boundary=x"}) {
            Map<String, String> h = new HashMap<>(s.h()); h.put("Content-Type", ct);
            eq(415, http.send("POST", "/api/links", h, "url=https%3A%2F%2Fexample.com").status());
        }
    }

    // ---------------- link CRUD & validation ----------------

    @Test public void createReturnsTheExpectedShape() {
        TestHttp.Sess s = ts.login();
        TestHttp.Resp r = http.post("/api/links", s, "{\"url\":\"https://example.com/shape\",\"title\":\"Shape\"}");
        status(201, r);
        Map<String, Object> l = r.obj();
        isTrue(((String) l.get("code")).matches("[0-9A-Za-z]{7}"));
        eq("/api/links/" + l.get("code"), r.header("Location"));
        eq(http.base + "/" + l.get("code"), l.get("shortUrl"));
        eq("active", l.get("status")); eq(0L, l.get("clicks")); eq(true, l.get("enabled")); isNull(l.get("expiresAt"));
        status(200, http.get("/api/links/" + l.get("code"), s));
    }

    @Test public void duplicateReservedAndInvalidAliasesAreRejected() {
        TestHttp.Sess s = ts.login();
        status(201, http.post("/api/links", s, "{\"url\":\"https://example.com/a\",\"alias\":\"dupe-alias\"}"));
        eq(409, http.post("/api/links", s, "{\"url\":\"https://example.com/b\",\"alias\":\"dupe-alias\"}").status());
        for (String a : new String[]{"admin", "API", "ab", "bad alias", "x/y", "a.b", "..", "<x>", "a".repeat(33)})
            eq(400, http.post("/api/links", s, Json.write(Map.of("url", "https://example.com/c", "alias", a))).status());
    }

    @Test public void dangerousDestinationsAreRejected() {
        TestHttp.Sess s = ts.login();
        for (String u : new String[]{"javascript:alert(1)", "data:text/html,x", "file:///etc/passwd", "http://127.0.0.1/", "http://localhost:8080/", "http://169.254.169.254/latest/meta-data/",
                "http://[::1]/", "http://user:pw@example.com/", "http://" + "127.0.0.1:" + http.port + "/self", "http://example.com/<script>", "http://2130706433/", "ftp://example.com/"})
            eq(400, http.post("/api/links", s, Json.write(Map.of("url", u))).status());
    }

    @Test public void wrongTypesUnknownFieldsAndBadValuesAreRejected() {
        TestHttp.Sess s = ts.login();
        String[] bad = {"{\"url\":123}", "{\"url\":null}", "{}", "{\"url\":\"https://a.example\",\"admin\":true}", "{\"url\":\"https://a.example\",\"maxClicks\":\"5\"}",
                "{\"url\":\"https://a.example\",\"maxClicks\":1.5}", "{\"url\":\"https://a.example\",\"maxClicks\":-1}", "{\"url\":\"https://a.example\",\"maxClicks\":2000000000}",
                "{\"url\":\"https://a.example\",\"expiresAt\":\"2001-01-01T00:00:00Z\"}", "{\"url\":\"https://a.example\",\"expiresAt\":\"tomorrow\"}",
                "{\"url\":\"https://a.example\",\"expiresAt\":\"2999-01-01T00:00:00Z\"}", "{\"url\":\"https://a.example\",\"expiresAt\":5}",
                "{\"url\":\"https://a.example\",\"title\":" + Json.write("x".repeat(201)) + "}", "{\"url\":\"https://a.example\",\"title\":5}", "{\"url\":\"https://a.example\",\"alias\":[1]}"};
        for (String b : bad) eq(400, http.post("/api/links", s, b).status());
    }

    @Test public void malformedJsonNeverProducesServerErrorsOrLeaks() {
        TestHttp.Sess s = ts.login();
        for (String b : new String[]{"{", "[]", "null", "{\"url\":\"https://a.example\"}garbage", "{\"url\":\"https://a.example\",\"url\":\"https://b.example\"}",
                "[".repeat(200), "{\"url\":\"\\ud800\"}", "\u0000", "{\"url\":\"https://a.example\"", ""}) {
            TestHttp.Resp r = http.post("/api/links", s, b);
            eq(400, r.status());
            notContains(r.body(), "Exception"); notContains(r.body(), "\tat "); notContains(r.body(), "prismly.");
        }
    }

    @Test public void oversizedBodiesAreRejected() {
        TestHttp.Sess s = ts.login();
        String big = "{\"url\":\"https://example.com/\",\"title\":\"" + "a".repeat(20_000) + "\"}";
        eq(413, http.post("/api/links", s, big).status());
        eq(413, http.send("POST", "/api/login", JSON, " ".repeat(20_000) + "{}").status());
    }

    @Test public void listingSupportsSearchAndPaginationAndValidatesParameters() {
        try (TestServer t = TestServer.start()) {
            TestHttp h = t.http; TestHttp.Sess s = t.login();
            for (int i = 0; i < 12; i++) h.create(s, "{\"url\":\"https://example.com/p" + i + "\",\"title\":\"tag-" + i + "\"}");
            Map<String, Object> m = h.get("/api/links?size=5&page=3", s).obj();
            eq(12L, m.get("total")); eq(2, ((List<?>) m.get("items")).size());
            eq(1, ((List<?>) h.get("/api/links?q=tag-11", s).obj().get("items")).size());
            eq(12L, h.get("/api/links?q=", s).obj().get("total"));
            for (String q : new String[]{"size=1000", "size=0", "size=-1", "size=abc", "page=0", "page=x", "page=99999999999", "q=" + "a".repeat(101)})
                eq(400, h.get("/api/links?" + q, s).status());
            eq(400, h.raw("GET /api/links?q=%zz HTTP/1.1\r\nHost: x\r\nCookie: " + s.cookie() + "\r\nConnection: close\r\n\r\n").contains(" 400 ") ? 400 : 0);
        }
    }

    @Test public void patchUpdatesAndValidates() {
        TestHttp.Sess s = ts.login();
        String code = (String) http.create(s, "{\"url\":\"https://example.com/patch\",\"alias\":\"patch-me\"}").get("code");
        status(200, http.patch("/api/links/" + code, s, "{\"enabled\":false,\"title\":\"Paused\"}"));
        eq(404, http.get("/" + code).status());
        status(200, http.patch("/api/links/" + code, s, "{\"enabled\":true,\"url\":\"https://example.org/new\"}"));
        eq("https://example.org/new", http.get("/" + code).header("Location"));
        status(200, http.patch("/api/links/" + code, s, "{\"maxClicks\":10,\"expiresAt\":null}"));
        for (String b : new String[]{"{}", "{\"nope\":1}", "{\"enabled\":\"yes\"}", "{\"url\":\"http://127.0.0.1/\"}", "{\"url\":5}", "{\"maxClicks\":-5}", "[]"})
            eq(400, http.patch("/api/links/" + code, s, b).status());
        eq(404, http.patch("/api/links/missing-code", s, "{\"enabled\":true}").status());
    }

    @Test public void deleteRemovesTheLink() {
        TestHttp.Sess s = ts.login();
        String code = (String) http.create(s, "{\"url\":\"https://example.com/del\"}").get("code");
        status(204, http.delete("/api/links/" + code, s));
        eq(404, http.delete("/api/links/" + code, s).status());
        eq(404, http.get("/" + code).status());
        eq(404, http.get("/api/links/" + code, s).status());
    }

    @Test public void malformedCodesInApiPathsAre404() {
        TestHttp.Sess s = ts.login();
        for (String p : new String[]{"/api/links/ab", "/api/links/aaa%20bbb", "/api/links/a%2Fb", "/api/links/abc/stats/x", "/api/links/" + "a".repeat(40), "/api/links//stats"})
            eq(404, http.get(p, s).status());
    }

    @Test public void htmlInTitlesIsNeverEchoedUnescaped() {
        TestHttp.Sess s = ts.login();
        TestHttp.Resp r = http.post("/api/links", s, Json.write(Map.of("url", "https://example.com/xss", "title", "<img src=x onerror=alert(1)>\"'&")));
        status(201, r);
        for (String bad : new String[]{"<img", ">", "'"}) notContains(r.body(), bad);
        contains(r.body(), "\\u003cimg");
        TestHttp.Resp list = http.get("/api/links?q=onerror", s);
        notContains(list.body(), "<");
        eq("<img src=x onerror=alert(1)>\"'&", ((Map<?, ?>) ((List<?>) list.obj().get("items")).get(0)).get("title"));
    }

    @Test public void csvExportNeutralisesSpreadsheetFormulas() {
        try (TestServer t = TestServer.start()) {
            TestHttp h = t.http; TestHttp.Sess s = t.login();
            for (String title : new String[]{"=HYPERLINK(\"http://evil.example\",\"x\")", "@SUM(1+1)", "+1+1", "-2+3", "\tTAB", "normal, with \"quotes\""})
                h.create(s, Json.write(Map.of("url", "https://example.com/csv", "title", title)));
            TestHttp.Resp r = h.get("/api/links/export.csv", s);
            status(200, r);
            contains(r.header("Content-Type"), "text/csv"); contains(r.header("Content-Disposition"), "attachment");
            String csv = r.body();
            eq(7, csv.split("\r\n").length);
            for (String line : csv.split("\r\n")) for (String dangerous : new String[]{",\"=", ",\"@", ",\"+", ",\"-", ",\"\t"}) {
                if (line.startsWith("\"code\"") || line.startsWith("code,")) continue;
                notContains(line, dangerous);
            }
            contains(csv, "\"'=HYPERLINK"); contains(csv, "\"'@SUM"); contains(csv, "\"normal, with \"\"quotes\"\"\"");
        }
    }

    // ---------------- password management ----------------

    @Test public void passwordChangeEnforcesPolicyRotatesSessionsAndPersists() {
        TestServer t = TestServer.start();
        try {
            TestHttp h = t.http;
            TestHttp.Sess other = t.login(), s = t.login();
            eq(403, h.post("/api/password", s, Json.write(Map.of("currentPassword", "wrong-password-1A", "newPassword", "Brand-New-Pass-77"))).status());
            for (String weak : new String[]{"short1A!", "alllowercasepassword", "Password-Admin-12", "admin-Admin-123456", TestServer.PASS})
                eq(400, h.post("/api/password", s, Json.write(Map.of("currentPassword", TestServer.PASS, "newPassword", weak))).status());
            eq(400, h.post("/api/password", s, "{\"currentPassword\":\"x\"}").status());
            TestHttp.Resp ok = h.post("/api/password", s, Json.write(Map.of("currentPassword", TestServer.PASS, "newPassword", "Brand-New-Pass-77")));
            status(200, ok);
            TestHttp.Sess fresh = TestHttp.sessOf(ok);
            eq(401, h.get("/api/links", s).status());       // old session gone
            eq(401, h.get("/api/links", other).status());   // other devices signed out too
            eq(200, h.get("/api/links", fresh).status());
            eq(401, h.loginRaw(TestServer.USER, TestServer.PASS).status());
            eq(200, h.loginRaw(TestServer.USER, "Brand-New-Pass-77").status());
            t.stopKeepingData();
            try (TestServer again = TestServer.start(t.dir, c -> c, false)) {
                eq(200, again.http.loginRaw(TestServer.USER, "Brand-New-Pass-77").status());
            }
        } finally { t.close(); }
    }

    // ---------------- brute force & credential handling ----------------

    @Test public void wrongUserAndWrongPasswordAreIndistinguishable() {
        try (TestServer t = TestServer.start()) {
            TestHttp.Resp a = t.http.loginRaw("admin", "totally-wrong-pass"), b = t.http.loginRaw("nobody", "totally-wrong-pass");
            eq(401, a.status()); eq(401, b.status());
            eq(a.body(), b.body());
            isNull(a.header("Set-Cookie"));
        }
    }

    @Test public void bruteForceTriggersLockoutEvenForTheCorrectPassword() {
        try (TestServer t = TestServer.start()) {
            for (int i = 0; i < 5; i++) eq(401, t.http.loginRaw("admin", "guess-number-" + i).status());
            TestHttp.Resp locked = t.http.loginRaw(TestServer.USER, TestServer.PASS);
            eq(429, locked.status());
            isTrue(Long.parseLong(locked.header("Retry-After")) > 0);
            isNull(locked.header("Set-Cookie"));
            eq(429, t.http.loginRaw("admin", "another-guess").status());
        }
    }

    @Test public void adminFileStoresOnlyAHashWithRestrictedPermissions() throws Exception {
        try (TestServer t = TestServer.start()) {
            Path f = t.dir.resolve("admin.json");
            String content = Files.readString(f);
            notContains(content, TestServer.PASS);
            contains(content, "pbkdf2-sha256$");
            try { eq("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f))); }
            catch (UnsupportedOperationException ignored) { /* non-POSIX file system */ }
        }
    }

    @Test public void overviewReflectsCounts() {
        try (TestServer t = TestServer.start()) {
            TestHttp h = t.http; TestHttp.Sess s = t.login();
            String code = (String) h.create(s, "{\"url\":\"https://example.com/ov\",\"alias\":\"overview-1\"}").get("code");
            h.create(s, "{\"url\":\"https://example.com/ov2\"}");
            for (int i = 0; i < 3; i++) eq(302, h.get("/" + code).status());
            Map<String, Object> o = h.get("/api/overview", s).obj();
            eq(2L, o.get("totalLinks")); eq(2L, o.get("activeLinks")); eq(3L, o.get("totalClicks")); eq(3L, o.get("clicksToday"));
            eq(14, ((List<?>) o.get("daily")).size());
            eq("overview-1", ((Map<?, ?>) ((List<?>) o.get("topLinks")).get(0)).get("code"));
        }
    }
}
