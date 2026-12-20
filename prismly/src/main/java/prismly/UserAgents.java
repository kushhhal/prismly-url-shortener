package prismly;

import java.net.URI;
import java.util.Locale;

/** Small, allocation-light user-agent and referrer classifier for analytics. */
public final class UserAgents {
    private UserAgents() {}

    public record Client(String browser, String os, String device) {}

    public static Client parse(String ua) {
        if (ua == null || ua.isBlank()) return new Client("Unknown", "Unknown", "Unknown");
        if (ua.length() > 512) ua = ua.substring(0, 512);
        String l = ua.toLowerCase(Locale.ROOT);
        boolean bot = l.contains("bot") || l.contains("crawl") || l.contains("spider") || l.contains("slurp")
                || l.contains("headless") || l.contains("python-requests") || l.contains("okhttp") || l.startsWith("java/");
        String browser;
        if (bot) browser = "Bot";
        else if (l.contains("curl/")) browser = "curl";
        else if (l.contains("edg/") || l.contains("edga/") || l.contains("edgios/")) browser = "Edge";
        else if (l.contains("opr/") || l.contains("opera")) browser = "Opera";
        else if (l.contains("firefox/") || l.contains("fxios/")) browser = "Firefox";
        else if (l.contains("samsungbrowser/")) browser = "Samsung Internet";
        else if (l.contains("chrome/") || l.contains("crios/")) browser = "Chrome";
        else if (l.contains("safari/")) browser = "Safari";
        else browser = "Other";

        String os;
        if (l.contains("windows")) os = "Windows";
        else if (l.contains("android")) os = "Android";
        else if (l.contains("iphone") || l.contains("ipad") || l.contains("ipod")) os = "iOS";
        else if (l.contains("mac os x") || l.contains("macintosh")) os = "macOS";
        else if (l.contains("cros")) os = "ChromeOS";
        else if (l.contains("linux") || l.contains("x11")) os = "Linux";
        else os = "Other";

        String device;
        if (bot) device = "Bot";
        else if (l.contains("ipad") || l.contains("tablet") || (l.contains("android") && !l.contains("mobile"))) device = "Tablet";
        else if (l.contains("mobi") || l.contains("iphone") || l.contains("ipod")) device = "Mobile";
        else device = "Desktop";
        return new Client(browser, os, device);
    }

    /** @return the referring host without "www.", or "Direct" when absent or unusable. */
    public static String referrerHost(String ref) {
        if (ref == null || ref.isBlank() || ref.length() > 2048) return "Direct";
        try {
            URI u = new URI(ref.trim());
            String s = u.getScheme();
            String h = u.getHost();
            if (h == null || s == null || !(s.equalsIgnoreCase("http") || s.equalsIgnoreCase("https"))) return "Direct";
            h = h.toLowerCase(Locale.ROOT);
            if (h.startsWith("www.")) h = h.substring(4);
            return h.length() > 100 ? "Other" : h;
        } catch (Exception e) {
            return "Direct";
        }
    }
}
