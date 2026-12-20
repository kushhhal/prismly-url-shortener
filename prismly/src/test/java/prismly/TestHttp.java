package prismly;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** HTTP helpers for integration tests (no redirect following, manual cookies, raw-socket access). */
final class TestHttp {
    record Resp(int status, HttpHeaders headers, String body) {
        String header(String n) { return headers.firstValue(n).orElse(null); }
        List<String> all(String n) { return headers.allValues(n); }
        @SuppressWarnings("unchecked") Map<String, Object> obj() { return (Map<String, Object>) Json.parse(body); }
        @SuppressWarnings("unchecked") List<Object> list() { return (List<Object>) Json.parse(body); }
    }

    record Sess(String cookie, String csrf) {
        Map<String, String> h() { return Map.of("Cookie", cookie, "X-CSRF-Token", csrf, "Content-Type", "application/json"); }
        Map<String, String> cookieOnly() { return Map.of("Cookie", cookie); }
    }

    static final String CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    final int port;
    final String base;

    TestHttp(int port) { this.port = port; this.base = "http://127.0.0.1:" + port; }

    Resp send(String method, String path, Map<String, String> headers, String body) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (headers != null) headers.forEach(b::header);
            HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Resp(r.statusCode(), r.headers(), r.body());
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(method + " " + path + " failed: " + e, e);
        }
    }

    Resp get(String path) { return send("GET", path, null, null); }
    Resp get(String path, Sess s) { return send("GET", path, s.cookieOnly(), null); }
    Resp get(String path, Map<String, String> h) { return send("GET", path, h, null); }
    Resp post(String path, Sess s, String json) { return send("POST", path, s.h(), json); }
    Resp patch(String path, Sess s, String json) { return send("PATCH", path, s.h(), json); }
    Resp delete(String path, Sess s) { return send("DELETE", path, s.h(), null); }

    Resp loginRaw(String user, String pw) {
        return send("POST", "/api/login", Map.of("Content-Type", "application/json"),
                Json.write(Map.of("username", user, "password", pw)));
    }

    Sess login(String user, String pw) {
        Resp r = loginRaw(user, pw);
        Assert.status(200, r);
        return sessOf(r);
    }

    static Sess sessOf(Resp r) {
        String sc = r.header("Set-Cookie");
        return new Sess(sc.substring(0, sc.indexOf(';')), (String) r.obj().get("csrfToken"));
    }

    Map<String, Object> create(Sess s, String json) {
        Resp r = post("/api/links", s, json);
        Assert.status(201, r);
        return r.obj();
    }

    /** Sends raw bytes to the server and returns everything it answers (for malformed-request tests). */
    String raw(String request) {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(3000);
            s.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            } catch (SocketTimeoutException ignored) { }
            return bo.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    static int rawStatus(String resp) {
        if (!resp.startsWith("HTTP/1.")) return -1;
        try { return Integer.parseInt(resp.substring(9, 12)); } catch (RuntimeException e) { return -1; }
    }
}
