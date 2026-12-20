package prismly;

import static prismly.Assert.*;

public class UserAgentsTest {
    static void check(String ua, String b, String o, String d) {
        UserAgents.Client c = UserAgents.parse(ua);
        eq(b + "/" + o + "/" + d, c.browser() + "/" + c.os() + "/" + c.device());
    }

    @Test public void chromeOnWindows() { check(TestHttp.CHROME, "Chrome", "Windows", "Desktop"); }
    @Test public void safariOnIphone() { check("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1", "Safari", "iOS", "Mobile"); }
    @Test public void safariOnIpadIsTablet() { check("Mozilla/5.0 (iPad; CPU OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1", "Safari", "iOS", "Tablet"); }
    @Test public void edgeIsNotChrome() { check(TestHttp.CHROME + " Edg/120.0.0.0", "Edge", "Windows", "Desktop"); }
    @Test public void firefoxOnLinux() { check("Mozilla/5.0 (X11; Linux x86_64; rv:121.0) Gecko/20100101 Firefox/121.0", "Firefox", "Linux", "Desktop"); }
    @Test public void macSafari() { check("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15", "Safari", "macOS", "Desktop"); }
    @Test public void androidPhoneAndTablet() {
        check("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36", "Chrome", "Android", "Mobile");
        check("Mozilla/5.0 (Linux; Android 12; SM-X700) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36", "Chrome", "Android", "Tablet");
    }
    @Test public void botsAreDetectedBeforeBrowserTokens() {
        check("Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)", "Bot", "Other", "Bot");
        check("Mozilla/5.0 AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 (compatible; bingbot/2.0)", "Bot", "Other", "Bot");
    }
    @Test public void curlAndMissingUserAgent() {
        check("curl/8.4.0", "curl", "Other", "Desktop");
        check(null, "Unknown", "Unknown", "Unknown");
        check("   ", "Unknown", "Unknown", "Unknown");
    }
    @Test public void hugeUserAgentsAreHandled() {
        UserAgents.Client c = UserAgents.parse("A".repeat(1_000_000));
        eq("Other", c.browser());
    }

    @Test public void referrerHostIsExtractedAndNormalised() {
        eq("google.com", UserAgents.referrerHost("https://www.Google.com/search?q=x"));
        eq("news.example.org", UserAgents.referrerHost("http://news.example.org:8080/a"));
    }

    @Test public void referrerFallsBackToDirect() {
        for (String r : new String[]{null, "", "  ", "javascript:alert(1)", "ftp://x.example/", "not a url", "https:///nohost", "x".repeat(5000)})
            eq("Direct", UserAgents.referrerHost(r));
    }
}
