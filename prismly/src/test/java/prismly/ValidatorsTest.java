package prismly;

import java.util.Set;
import static prismly.Assert.*;

public class ValidatorsTest {
    static final Set<String> OWN = Set.of("short.example");

    static String ok(String u) { return Validators.normalizeUrl(u, OWN); }
    static void bad(String u) {
        throwsEx(Validators.ValidationException.class, () -> Validators.normalizeUrl(u, OWN));
    }
    static void all(String... urls) { for (String u : urls) { try { bad(u); } catch (AssertionError e) { throw new AssertionError("should have been rejected: " + abbreviate(u), e); } } }

    @Test public void acceptsOrdinaryPublicUrls() {
        for (String u : new String[]{"https://example.com", "http://example.com/path?q=1&r=2#frag", "https://sub.domain.example.co.uk:8443/a/b",
                "http://8.8.8.8/", "http://172.32.0.1/", "http://172.15.255.255/", "https://[2606:4700:4700::1111]/", "https://xn--bcher-kva.example/",
                "https://example.com/%E2%9C%93", "https://example.com/a(b)c;d=e", "https://1password.com/", "https://a.be/"})
            eq(u, ok(u));
    }

    @Test public void normalisesSchemeCaseAndTrimsWhitespace() {
        eq("https://Example.COM/x", ok("HTTPS://Example.COM/x"));
        eq("https://example.com", ok("  https://example.com  "));
    }

    @Test public void rejectsNonWebSchemes() {
        all("javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html;base64,PHNjcmlwdD4=", "file:///etc/passwd", "ftp://example.com/x",
                "mailto:a@b.com", "//example.com", "example.com", "http:example.com", "gopher://example.com", "vbscript:x", "ws://example.com");
    }

    @Test public void rejectsCredentialsInUrls() { all("http://user:pw@example.com", "https://google.com@evil.com/", "https://a@b.com"); }

    @Test public void rejectsLocalAndInternalNames() {
        all("http://localhost", "http://LOCALHOST:8080/", "http://localhost./", "http://foo.localhost", "http://printer.local", "http://svc.internal",
                "http://nas.lan/", "http://x.home.arpa/", "http://host.localdomain/");
    }

    @Test public void rejectsPrivateAndReservedIpv4() {
        all("http://127.0.0.1", "http://127.1.2.3/", "http://10.0.0.1", "http://10.255.255.255", "http://172.16.0.1", "http://172.31.255.255",
                "http://192.168.1.1", "http://169.254.169.254/latest/meta-data/", "http://0.0.0.0", "http://100.64.0.1", "http://100.127.255.255",
                "http://224.0.0.1", "http://255.255.255.255", "http://198.18.0.1", "http://192.0.0.1");
    }

    @Test public void rejectsObfuscatedIpv4Forms() {
        all("http://2130706433/", "http://0x7f.0.0.1/", "http://0177.0.0.1/", "http://127.1/", "http://1.2.3/", "http://0x7f000001", "http://0300.0250.0.1/",
                "http://127.0.0.1.", "http://999.1.1.1/", "http://1.2.3.4.5/");
    }

    @Test public void rejectsPrivateAndReservedIpv6() {
        all("http://[::1]/", "http://[::]/", "http://[fe80::1]/", "http://[fc00::1]/", "http://[fd12:3456::1]/", "http://[::ffff:127.0.0.1]/",
                "http://[::ffff:7f00:1]/", "http://[::127.0.0.1]/", "http://[64:ff9b::7f00:1]/", "http://[ff02::1]/", "http://[::ffff:10.0.0.1]/");
    }

    @Test public void rejectsWhitespaceAndControlCharacters() {
        all("http://exa mple.com", "http://example.com/\r\nSet-Cookie: a=b", "http://example.com/a\u0000b", "http://example.com/a\tb", "", "   ", "http://example.com/\u007f");
        throwsEx(Validators.ValidationException.class, () -> Validators.normalizeUrl(null, OWN));
    }

    @Test public void rejectsNonAsciiAndUnsafeSyntax() {
        all("http://exämple.com", "http://example.com/日本", "http://example.com/<script>", "http://example.com/\"onload=x", "http://example.com\\@evil.com",
                "http://my_host.example.com", "http://-bad.example.com", "http://exa..mple.com");
    }

    @Test public void rejectsOverlongUrls() {
        all("http://example.com/" + "a".repeat(2100));
        ok("http://example.com/" + "a".repeat(2000));
    }

    @Test public void rejectsSingleLabelHostsAndBadPorts() {
        all("http://intranet/", "http://example/", "http://example.com:0/", "http://example.com:99999/");
    }

    @Test public void rejectsLinksBackToThisService() {
        all("https://short.example/x", "https://SHORT.example./x", "http://short.example:8080/");
        ok("https://other.example/x");
    }

    @Test public void validatesAliases() {
        eq("abc", Validators.validateAlias("abc"));
        eq("My_Link-1", Validators.validateAlias("  My_Link-1 "));
        eq("a".repeat(32), Validators.validateAlias("a".repeat(32)));
        isNull(Validators.validateAlias(null));
        isNull(Validators.validateAlias("   "));
        for (String bad : new String[]{"ab", "a".repeat(33), "has space", "a/b", "ünï", "a.b", "../x", "a?b", "a#b", "<x>", "admin", "ADMIN", "Api", "login", "health", "static"})
            throwsEx(Validators.ValidationException.class, () -> Validators.validateAlias(bad));
    }

    @Test public void cleansTitles() {
        eq("", Validators.cleanTitle(null));
        eq("hello world", Validators.cleanTitle("  hello \u0000wo\nrld\u202e  "));
        eq("<b>kept as text</b>", Validators.cleanTitle("<b>kept as text</b>"));
        eq(200, Validators.cleanTitle("x".repeat(200)).length());
        throwsEx(Validators.ValidationException.class, () -> Validators.cleanTitle("x".repeat(201)));
    }

    @Test public void codePatternMatchesOnlySafeCodes() {
        isTrue(Validators.isCode("abc")); isTrue(Validators.isCode("A-b_9"));
        for (String s : new String[]{null, "", "ab", "a b", "a/b", "../..", "a%2fb", "a".repeat(33), "ab\n"}) isFalse(Validators.isCode(s), String.valueOf(s));
    }
}
