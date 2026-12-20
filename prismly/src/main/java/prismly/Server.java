package prismly;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/** HTTP front end: static UI, public redirects and the authenticated admin API. */
public final class Server implements AutoCloseable {
    static final int MAX_BODY = 16 * 1024;
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
            + "connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
    private static final Pattern HOST_RE = Pattern.compile(
            "^(?:[A-Za-z0-9.-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}\\])(?::[0-9]{1,5})?$");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final long TEN_YEARS_MS = 3650L * 86_400_000L;

    private record Asset(byte[] bytes, String type) {}

    static final class ApiError extends RuntimeException {
        final int status;
        final String code;
        final Map<String, String> headers = new LinkedHashMap<>();

        ApiError(int status, String code, String message) {
            super(message, null, false, false);
            this.status = status;
            this.code = code;
        }

        ApiError header(String k, String v) { headers.put(k, v); return this; }
    }

    private final Config cfg;
    private final AdminStore admin;
    private final Store store;
    private final Sessions sessions = new Sessions();
    private final LoginGuard guard = new LoginGuard();
    private final RateLimiter redirectLimiter;
    private final Map<String, Asset> assets = new HashMap<>();
    private final ExecutorService pool;
    private final HttpServer http;

    public static Server start(Config cfg) throws IOException { return new Server(cfg); }

    private Server(Config cfg) throws IOException {
        this.cfg = cfg;
        System.setProperty("sun.net.httpserver.maxReqTime", "20");
        System.setProperty("sun.net.httpserver.maxRspTime", "60");
        System.setProperty("sun.net.httpserver.maxReqHeaders", "64");
        this.admin = AdminStore.open(cfg);
        this.store = new Store(cfg.dataDir(), cfg.maxLinks());
        this.redirectLimiter = new RateLimiter(cfg.redirectBurst(), cfg.redirectPerSec());
        loadAsset("index.html", "text/html; charset=utf-8");
        loadAsset("app.js", "text/javascript; charset=utf-8");
        loadAsset("style.css", "text/css; charset=utf-8");
        loadAsset("favicon.svg", "image/svg+xml");
        this.pool = Executors.newFixedThreadPool(32, r -> {
            Thread t = new Thread(r, "http-worker");
            t.setDaemon(true);
            return t;
        });
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getByName(cfg.bind()), cfg.port()), 256);
        this.http.createContext("/", this::handle);
        this.http.setExecutor(pool);
        this.http.start();
    }

    public int port() { return http.getAddress().getPort(); }
    public AdminStore admin() { return admin; }
    public Store store() { return store; }

    @Override
    public void close() {
        http.stop(0);
        pool.shutdownNow();
        store.close();
    }

    private void loadAsset(String name, String type) throws IOException {
        try {
            assets.put(name, new Asset(Files.readAllBytes(cfg.webDir().resolve(name)), type));
        } catch (NoSuchFileException e) {
            throw new IOException("Missing UI file " + cfg.webDir().resolve(name) + " (set WEB_DIR or run from the project folder)");
        }
    }

    // ===================================================================== request plumbing

    private final class Ctx {
        final HttpExchange ex;
        final String method;
        final String path;
        final String ip;
        private Map<String, String> query;

        Ctx(HttpExchange ex) {
            this.ex = ex;
            this.method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            String p = ex.getRequestURI().getRawPath();
            this.path = (p == null || p.isEmpty()) ? "/" : p;
            this.ip = clientIp(ex);
        }

        String header(String n) { return ex.getRequestHeaders().getFirst(n); }

        String cookie(String name) {
            List<String> hs = ex.getRequestHeaders().get("Cookie");
            if (hs == null) return null;
            for (String h : hs)
                for (String part : h.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq > 0 && part.substring(0, eq).trim().equals(name)) return part.substring(eq + 1).trim();
                }
            return null;
        }

        Map<String, String> query() {
            if (query != null) return query;
            Map<String, String> m = new HashMap<>();
            String raw = ex.getRequestURI().getRawQuery();
            if (raw != null) {
                if (raw.length() > 512) throw new ApiError(414, "uri_too_long", "Query string is too long.");
                for (String kv : raw.split("&")) {
                    if (kv.isEmpty()) continue;
                    int eq = kv.indexOf('=');
                    try {
                        String k = URLDecoder.decode(eq < 0 ? kv : kv.substring(0, eq), StandardCharsets.UTF_8);
                        String v = eq < 0 ? "" : URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
                        m.putIfAbsent(k, v);
                    } catch (IllegalArgumentException e) {
                        throw new ApiError(400, "invalid_request", "Query string is not valid.");
                    }
                }
            }
            return query = m;
        }

        Map<String, Object> jsonBody() throws IOException {
            String ct = header("Content-Type");
            if (ct == null || !ct.toLowerCase(Locale.ROOT).startsWith("application/json"))
                throw new ApiError(415, "unsupported_media_type", "Content-Type must be application/json.");
            String cl = header("Content-Length");
            if (cl != null) {
                long n;
                try { n = Long.parseLong(cl.trim()); }
                catch (NumberFormatException e) { throw new ApiError(400, "invalid_request", "Bad Content-Length."); }
                if (n > MAX_BODY) throw new ApiError(413, "payload_too_large", "Request body is too large.");
            }
            byte[] data = readLimited(ex.getRequestBody(), MAX_BODY);
            String s;
            try {
                s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException e) {
                throw new ApiError(400, "invalid_request", "Request body must be valid UTF-8.");
            }
            Object o = Json.parse(s);
            if (!(o instanceof Map)) throw new ApiError(400, "invalid_request", "A JSON object is required.");
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
            return m;
        }
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new ApiError(413, "payload_too_large", "Request body is too large.");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    private String clientIp(HttpExchange ex) {
        String remote = ex.getRemoteAddress().getAddress().getHostAddress();
        if (!cfg.trustProxy()) return remote;
        String xff = ex.getRequestHeaders().getFirst("X-Forwarded-For");
        if (xff == null) return remote;
        String[] parts = xff.split(",");
        String last = parts[parts.length - 1].trim();   // the entry appended by our own proxy
        return (last.length() <= 45 && last.matches("[0-9A-Fa-f:.]+")) ? last : remote;
    }

    private void handle(HttpExchange ex) {
        try {
            route(new Ctx(ex));
        } catch (ApiError e) {
            fail(ex, e.status, e.code, e.getMessage(), e.headers);
        } catch (Validators.ValidationException e) {
            fail(ex, 400, "invalid_request", e.getMessage(), Map.of());
        } catch (Json.JsonException e) {
            fail(ex, 400, "invalid_json", "Request body is not valid JSON (" + e.getMessage() + ").", Map.of());
        } catch (Store.Conflict e) {
            fail(ex, 409, "conflict", e.getMessage(), Map.of());
        } catch (Store.LimitReached e) {
            fail(ex, 409, "limit_reached", e.getMessage(), Map.of());
        } catch (Store.NotFound e) {
            fail(ex, 404, "not_found", e.getMessage(), Map.of());
        } catch (IOException e) {
            // client disconnected or timed out mid-response; nothing useful to send or log loudly
        } catch (Throwable t) {
            Log.error("unhandled error", t);
            fail(ex, 500, "server_error", "Something went wrong on the server.", Map.of());
        } finally {
            ex.close();
        }
    }

    private void fail(HttpExchange ex, int status, String code, String message, Map<String, String> extra) {
        if (ex.getResponseCode() != -1) return;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", code);
            body.put("message", message);
            send(ex, status, "application/json; charset=utf-8", Json.write(body).getBytes(StandardCharsets.UTF_8), extra);
        } catch (IOException ignored) { }
    }

    private void send(HttpExchange ex, int status, String type, byte[] body, Map<String, String> extra) throws IOException {
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=()");
        h.set("Cross-Origin-Opener-Policy", "same-origin");
        h.set("Cross-Origin-Resource-Policy", "same-origin");
        h.set("Content-Security-Policy", CSP);
        if (cfg.secureCookies()) h.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        if (extra != null) extra.forEach(h::set);
        boolean head = ex.getRequestMethod().equalsIgnoreCase("HEAD");
        long len = (head || body.length == 0) ? -1 : body.length;
        ex.sendResponseHeaders(status, len);
        if (len > 0) try (OutputStream os = ex.getResponseBody()) { os.write(body); }
    }

    private void json(Ctx c, int status, Object body) throws IOException {
        send(c.ex, status, "application/json; charset=utf-8", Json.write(body).getBytes(StandardCharsets.UTF_8), null);
    }

    private static void allow(Ctx c, String... methods) {
        for (String m : methods) if (m.equals(c.method)) return;
        throw new ApiError(405, "method_not_allowed", "Method not allowed.").header("Allow", String.join(", ", methods));
    }

    private static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    // ===================================================================== routing

    private void route(Ctx c) throws IOException {
        String p = c.path;
        if (p.equals("/") || p.equals("/admin")) { serveAsset(c, "index.html"); return; }
        if (p.equals("/app.js") || p.equals("/style.css") || p.equals("/favicon.svg")) { serveAsset(c, p.substring(1)); return; }
        if (p.equals("/health")) { allow(c, "GET", "HEAD"); json(c, 200, obj("status", "ok")); return; }
        if (p.startsWith("/api/")) { api(c); return; }
        if (p.length() > 1 && p.indexOf('/', 1) < 0) { redirect(c, p.substring(1)); return; }
        page(c, 404, "Link not found", "This short link does not exist.");
    }

    private void serveAsset(Ctx c, String name) throws IOException {
        allow(c, "GET", "HEAD");
        Asset a = assets.get(name);
        send(c.ex, 200, a.type(), a.bytes(), Map.of("Cache-Control", "no-cache"));
    }

    private void page(Ctx c, int status, String title, String text) throws IOException {
        page(c, status, title, text, null);
    }

    private void page(Ctx c, int status, String title, String text, Map<String, String> extra) throws IOException {
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>" + title + "</title>"
                + "<link rel=\"icon\" href=\"/favicon.svg\" type=\"image/svg+xml\"><link rel=\"stylesheet\" href=\"/style.css\"></head>"
                + "<body class=\"plain\"><div class=\"aurora\" aria-hidden=\"true\"><i></i><i></i><i></i></div>"
                + "<main class=\"glass notice\"><h1>" + title + "</h1><p>" + text + "</p></main></body></html>";
        send(c.ex, status, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8), extra);
    }

    // ===================================================================== public redirect

    private void redirect(Ctx c, String code) throws IOException {
        allow(c, "GET", "HEAD");
        if (!Validators.isCode(code)) { page(c, 404, "Link not found", "This short link does not exist."); return; }
        if (!redirectLimiter.tryAcquire(c.ip)) {
            page(c, 429, "Slow down", "Too many requests. Please try again in a moment.",
                    Map.of("Retry-After", String.valueOf(redirectLimiter.retryAfterSeconds())));
            return;
        }
        UserAgents.Client cl = UserAgents.parse(c.header("User-Agent"));
        String ref = UserAgents.referrerHost(c.header("Referer"));
        Store.Resolution r = store.resolve(code, c.method.equals("GET"), cl, ref);
        switch (r.outcome()) {
            case FOUND -> send(c.ex, 302, "text/plain; charset=utf-8", new byte[0], Map.of("Location", r.target()));
            case GONE -> page(c, 410, "Link no longer available", "This link has expired or reached its click limit.");
            default -> page(c, 404, "Link not found", "This short link does not exist.");
        }
    }

    // ===================================================================== security helpers

    private String cookieName() { return cfg.secureCookies() ? "__Host-sid" : "sid"; }

    private void setSessionCookie(Ctx c, String token, long maxAgeSec) {
        StringBuilder sb = new StringBuilder(cookieName()).append('=').append(token)
                .append("; Path=/; HttpOnly; SameSite=Strict; Max-Age=").append(maxAgeSec);
        if (cfg.secureCookies()) sb.append("; Secure");
        c.ex.getResponseHeaders().add("Set-Cookie", sb.toString());
    }

    private void checkOrigin(Ctx c) {
        String sfs = c.header("Sec-Fetch-Site");
        if (sfs != null && !sfs.equals("same-origin") && !sfs.equals("none"))
            throw new ApiError(403, "cross_site", "Cross-site requests are not allowed.");
        String origin = c.header("Origin");
        if (origin == null) return;
        String host = c.header("Host");
        String expected = host == null ? null : (cfg.secureCookies() ? "https://" : "http://") + host;
        boolean ok = (expected != null && origin.equalsIgnoreCase(expected))
                || (cfg.baseUrl() != null && origin.equalsIgnoreCase(cfg.baseUrl()));
        if (!ok) throw new ApiError(403, "cross_origin", "Cross-origin requests are not allowed.");
    }

    private Sessions.Session authenticate(Ctx c) {
        Sessions.Session s = sessions.get(c.cookie(cookieName()));
        if (s == null) throw new ApiError(401, "unauthorized", "Sign in required.");
        return s;
    }

    private void csrf(Ctx c, Sessions.Session s) {
        checkOrigin(c);
        String t = c.header("X-CSRF-Token");
        if (t == null || !MessageDigest.isEqual(t.getBytes(StandardCharsets.UTF_8), s.csrf.getBytes(StandardCharsets.UTF_8)))
            throw new ApiError(403, "csrf", "Missing or invalid CSRF token. Reload the page and try again.");
    }

    private static String str(Map<String, Object> b, String k, boolean required) {
        Object v = b.get(k);
        if (v == null) {
            if (required) throw new Validators.ValidationException(k + " is required");
            return null;
        }
        if (!(v instanceof String s)) throw new Validators.ValidationException(k + " must be a string");
        return s;
    }

    private static void onlyKeys(Map<String, Object> b, Set<String> allowed) {
        for (String k : b.keySet())
            if (!allowed.contains(k)) throw new Validators.ValidationException("unknown field: " + Log.clean(k));
    }

    // ===================================================================== API

    private void api(Ctx c) throws IOException {
        String p = c.path;
        if (p.equals("/api/session")) { allow(c, "GET"); sessionInfo(c); return; }
        if (p.equals("/api/login")) { allow(c, "POST"); login(c); return; }

        Sessions.Session s = authenticate(c);
        if (WRITE_METHODS.contains(c.method)) csrf(c, s);

        switch (p) {
            case "/api/logout" -> { allow(c, "POST"); logout(c); }
            case "/api/password" -> { allow(c, "POST"); changePassword(c, s); }
            case "/api/overview" -> { allow(c, "GET"); overview(c); }
            case "/api/links" -> {
                allow(c, "GET", "POST");
                if (c.method.equals("GET")) listLinks(c); else createLink(c);
            }
            case "/api/links/export.csv" -> { allow(c, "GET"); exportCsv(c); }
            case "/api/links/purge-expired" -> { allow(c, "POST"); json(c, 200, obj("removed", store.purgeExpired())); }
            default -> {
                if (!p.startsWith("/api/links/")) throw new ApiError(404, "not_found", "Unknown endpoint.");
                String rest = p.substring("/api/links/".length());
                boolean stats = rest.endsWith("/stats");
                String code = stats ? rest.substring(0, rest.length() - "/stats".length()) : rest;
                if (!Validators.isCode(code)) throw new ApiError(404, "not_found", "Link not found.");
                if (stats) { allow(c, "GET"); linkStats(c, code); }
                else {
                    allow(c, "GET", "PATCH", "DELETE");
                    switch (c.method) {
                        case "GET" -> json(c, 200, linkJson(c, requireLink(code)));
                        case "PATCH" -> patchLink(c, code);
                        default -> {
                            if (!store.delete(code)) throw new ApiError(404, "not_found", "Link not found.");
                            send(c.ex, 204, "text/plain", new byte[0], null);
                        }
                    }
                }
            }
        }
    }

    private Link requireLink(String code) {
        Link l = store.get(code);
        if (l == null) throw new ApiError(404, "not_found", "Link not found.");
        return l;
    }

    // ---- session / auth

    private void sessionInfo(Ctx c) throws IOException {
        Sessions.Session s = sessions.get(c.cookie(cookieName()));
        if (s == null) json(c, 200, obj("authenticated", false));
        else json(c, 200, obj("authenticated", true, "username", s.username, "csrfToken", s.csrf));
    }

    private void login(Ctx c) throws IOException {
        checkOrigin(c);
        Map<String, Object> b = c.jsonBody();
        String user = str(b, "username", true), pw = str(b, "password", true);
        if (user.length() > 128 || pw.length() > 1024) throw new ApiError(401, "invalid_credentials", "Invalid username or password.");
        long wait = guard.lockedForSeconds(c.ip, user);
        if (wait > 0)
            throw new ApiError(429, "locked", "Too many failed sign-in attempts. Try again in " + wait + " seconds.")
                    .header("Retry-After", String.valueOf(wait));
        if (!admin.verify(user, pw)) {
            guard.failure(c.ip, user);
            Log.info("failed sign-in ip=" + c.ip + " user=" + user);
            throw new ApiError(401, "invalid_credentials", "Invalid username or password.");
        }
        guard.success(c.ip, user);
        sessions.invalidate(c.cookie(cookieName()));                // prevent session fixation
        Sessions.Issued is = sessions.create(admin.username());
        setSessionCookie(c, is.token(), sessions.maxAgeSeconds());
        json(c, 200, obj("authenticated", true, "username", is.session().username, "csrfToken", is.session().csrf));
    }

    private void logout(Ctx c) throws IOException {
        sessions.invalidate(c.cookie(cookieName()));
        setSessionCookie(c, "", 0);
        send(c.ex, 204, "text/plain", new byte[0], null);
    }

    private void changePassword(Ctx c, Sessions.Session s) throws IOException {
        Map<String, Object> b = c.jsonBody();
        onlyKeys(b, Set.of("currentPassword", "newPassword"));
        String cur = str(b, "currentPassword", true), nw = str(b, "newPassword", true);
        long wait = guard.lockedForSeconds(c.ip, s.username);
        if (wait > 0) throw new ApiError(429, "locked", "Too many failed attempts. Try again in " + wait + " seconds.")
                .header("Retry-After", String.valueOf(wait));
        if (!admin.verify(s.username, cur)) {
            guard.failure(c.ip, s.username);
            throw new ApiError(403, "wrong_password", "Current password is incorrect.");
        }
        String problem = Passwords.checkPolicy(nw, s.username);
        if (problem != null) throw new Validators.ValidationException(problem);
        if (nw.equals(cur)) throw new Validators.ValidationException("New password must differ from the current one.");
        admin.setPassword(nw);
        sessions.invalidateAll();                                   // sign out everywhere, then re-issue for this browser
        Sessions.Issued is = sessions.create(admin.username());
        setSessionCookie(c, is.token(), sessions.maxAgeSeconds());
        json(c, 200, obj("csrfToken", is.session().csrf));
    }

    // ---- links

    private void listLinks(Ctx c) throws IOException {
        String q = c.query().getOrDefault("q", "");
        if (q.length() > 100) throw new Validators.ValidationException("q is too long (max 100 characters)");
        int page = intParam(c, "page", 1, 1, 1_000_000), size = intParam(c, "size", 20, 1, 100);
        Store.Page pg = store.search(q, page, size);
        long now = store.now();
        List<Object> items = new ArrayList<>();
        for (Link l : pg.items()) items.add(linkJson(c, l, now));
        json(c, 200, obj("items", items, "total", pg.total(), "page", page, "size", size));
    }

    private static int intParam(Ctx c, String name, int def, int min, int max) {
        String v = c.query().get(name);
        if (v == null) return def;
        try {
            int n = Integer.parseInt(v);
            if (n >= min && n <= max) return n;
        } catch (NumberFormatException ignored) { }
        throw new Validators.ValidationException(name + " must be a whole number between " + min + " and " + max);
    }

    private void createLink(Ctx c) throws IOException {
        Map<String, Object> b = c.jsonBody();
        onlyKeys(b, Set.of("url", "alias", "title", "expiresAt", "maxClicks"));
        long now = store.now();
        String url = Validators.normalizeUrl(str(b, "url", true), ownHosts(c));
        String alias = Validators.validateAlias(str(b, "alias", false));
        String title = Validators.cleanTitle(str(b, "title", false));
        long exp = parseExpiry(b.get("expiresAt"), now), max = parseMax(b.get("maxClicks"));
        Link l = store.create(url, alias, exp, max, title);
        send(c.ex, 201, "application/json; charset=utf-8", Json.write(linkJson(c, l, now)).getBytes(StandardCharsets.UTF_8),
                Map.of("Location", "/api/links/" + l.code));
    }

    private void patchLink(Ctx c, String code) throws IOException {
        requireLink(code);
        Map<String, Object> b = c.jsonBody();
        onlyKeys(b, Set.of("url", "title", "enabled", "expiresAt", "maxClicks"));
        if (b.isEmpty()) throw new Validators.ValidationException("no fields to update");
        long now = store.now();
        Map<String, Object> ch = new HashMap<>();
        if (b.containsKey("url")) ch.put("target", Validators.normalizeUrl(str(b, "url", true), ownHosts(c)));
        if (b.containsKey("title")) ch.put("title", Validators.cleanTitle(str(b, "title", false)));
        if (b.containsKey("enabled")) {
            if (!(b.get("enabled") instanceof Boolean)) throw new Validators.ValidationException("enabled must be true or false");
            ch.put("enabled", b.get("enabled"));
        }
        if (b.containsKey("expiresAt")) ch.put("expiresAt", parseExpiry(b.get("expiresAt"), now));
        if (b.containsKey("maxClicks")) ch.put("maxClicks", parseMax(b.get("maxClicks")));
        json(c, 200, linkJson(c, store.update(code, ch), now));
    }

    private static long parseExpiry(Object v, long now) {
        if (v == null) return 0;
        if (!(v instanceof String s)) throw new Validators.ValidationException("expiresAt must be an ISO-8601 date-time string or null");
        if (s.isBlank()) return 0;
        long t;
        try { t = OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli(); }
        catch (DateTimeParseException e) { throw new Validators.ValidationException("expiresAt must look like 2030-01-31T12:00:00Z"); }
        if (t <= now) throw new Validators.ValidationException("expiresAt must be in the future");
        if (t > now + TEN_YEARS_MS) throw new Validators.ValidationException("expiresAt must be within 10 years");
        return t;
    }

    private static long parseMax(Object v) {
        if (v == null) return 0;
        if (v instanceof Long l && l >= 0 && l <= 1_000_000_000L) return l;
        throw new Validators.ValidationException("maxClicks must be a whole number between 0 and 1000000000");
    }

    private Set<String> ownHosts(Ctx c) {
        Set<String> hosts = new HashSet<>();
        String h = c.header("Host");
        if (h != null && HOST_RE.matcher(h).matches()) {
            int colon = h.startsWith("[") ? h.indexOf("]:") + 1 : h.lastIndexOf(':');
            String bare = colon > 0 ? h.substring(0, colon) : h;
            if (h.startsWith("[") && colon <= 0) bare = h;
            hosts.add(bare.toLowerCase(Locale.ROOT));
        }
        if (cfg.baseUrl() != null) {
            try {
                String bh = new URI(cfg.baseUrl()).getHost();
                if (bh != null) hosts.add(bh.toLowerCase(Locale.ROOT));
            } catch (Exception ignored) { }
        }
        return hosts;
    }

    private String base(Ctx c) {
        if (cfg.baseUrl() != null) return cfg.baseUrl();
        String h = c.header("Host");
        return (cfg.secureCookies() ? "https://" : "http://") + (h != null && HOST_RE.matcher(h).matches() ? h : "localhost");
    }

    private Map<String, Object> linkJson(Ctx c, Link l) { return linkJson(c, l, store.now()); }

    private Map<String, Object> linkJson(Ctx c, Link l, long now) {
        return obj("code", l.code, "shortUrl", base(c) + "/" + l.code, "target", l.target, "title", l.title,
                "createdAt", Instant.ofEpochMilli(l.createdAt).toString(),
                "expiresAt", l.expiresAt > 0 ? Instant.ofEpochMilli(l.expiresAt).toString() : null,
                "maxClicks", l.maxClicks, "clicks", l.clicks.get(), "enabled", l.enabled,
                "status", l.status(now).name().toLowerCase(Locale.ROOT),
                "lastClickAt", l.stats.lastClickAt > 0 ? Instant.ofEpochMilli(l.stats.lastClickAt).toString() : null);
    }

    // ---- analytics

    private static List<Object> top(Map<String, LongAdder> m) {
        List<Map.Entry<String, LongAdder>> es = new ArrayList<>(m.entrySet());
        es.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, LongAdder> e : es) out.add(obj("name", e.getKey(), "count", e.getValue().sum()));
        return out;
    }

    private static List<Object> daily(Collection<Link> links, int days, long now) {
        LocalDate today = LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneOffset.UTC);
        List<Object> out = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            String d = today.minusDays(i).toString();
            long sum = 0;
            for (Link l : links) {
                LongAdder a = l.stats.day.get(d);
                if (a != null) sum += a.sum();
            }
            out.add(obj("date", d, "count", sum));
        }
        return out;
    }

    private void linkStats(Ctx c, String code) throws IOException {
        Link l = requireLink(code);
        long now = store.now();
        json(c, 200, obj("code", code, "clicks", l.clicks.get(), "daily", daily(List.of(l), 30, now),
                "browsers", top(l.stats.browser), "os", top(l.stats.os), "devices", top(l.stats.device),
                "referrers", top(l.stats.referrer)));
    }

    private void overview(Ctx c) throws IOException {
        List<Link> all = store.all();
        long now = store.now(), clicks = 0;
        int active = 0;
        for (Link l : all) {
            clicks += l.clicks.get();
            if (l.status(now) == Link.Status.ACTIVE) active++;
        }
        List<Object> d = daily(all, 14, now);
        long today = (Long) ((Map<?, ?>) d.get(d.size() - 1)).get("count");
        all.sort((a, b) -> Long.compare(b.clicks.get(), a.clicks.get()));
        List<Object> topLinks = new ArrayList<>();
        for (int i = 0; i < Math.min(5, all.size()); i++) {
            Link l = all.get(i);
            topLinks.add(obj("code", l.code, "title", l.title, "target", l.target, "clicks", l.clicks.get()));
        }
        json(c, 200, obj("totalLinks", all.size(), "activeLinks", active, "totalClicks", clicks,
                "clicksToday", today, "daily", d, "topLinks", topLinks));
    }

    private void exportCsv(Ctx c) throws IOException {
        long now = store.now();
        StringBuilder sb = new StringBuilder("code,short_url,target,title,created_at,expires_at,max_clicks,clicks,status,enabled\r\n");
        for (Link l : store.search("", 1, Integer.MAX_VALUE).items()) {
            sb.append(csv(l.code)).append(',').append(csv(base(c) + "/" + l.code)).append(',').append(csv(l.target)).append(',')
              .append(csv(l.title)).append(',').append(csv(Instant.ofEpochMilli(l.createdAt).toString())).append(',')
              .append(csv(l.expiresAt > 0 ? Instant.ofEpochMilli(l.expiresAt).toString() : "")).append(',')
              .append(csv(String.valueOf(l.maxClicks))).append(',').append(csv(String.valueOf(l.clicks.get()))).append(',')
              .append(csv(l.status(now).name().toLowerCase(Locale.ROOT))).append(',').append(csv(String.valueOf(l.enabled))).append("\r\n");
        }
        send(c.ex, 200, "text/csv; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8),
                Map.of("Content-Disposition", "attachment; filename=\"prismly-links.csv\""));
    }

    /** Quotes a CSV cell and neutralises spreadsheet formula injection (=, +, -, @, tab, CR prefixes). */
    static String csv(String s) {
        if (!s.isEmpty()) {
            char f = s.charAt(0);
            if (f == '=' || f == '+' || f == '-' || f == '@' || f == '\t' || f == '\r') s = "'" + s;
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
