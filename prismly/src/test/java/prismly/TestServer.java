package prismly;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** Starts a real Prismly server on an ephemeral port with a throw-away data directory. */
final class TestServer implements AutoCloseable {
    static final String USER = "admin";
    static final String PASS = "Tr0ub4dor&3-Horse!";

    final Server server;
    final Path dir;
    final TestHttp http;
    private final boolean ownsDir;

    private TestServer(Server s, Path dir, boolean own) {
        this.server = s; this.dir = dir; this.ownsDir = own; this.http = new TestHttp(s.port());
    }

    static TestServer start() { return start(c -> c); }

    static TestServer start(UnaryOperator<Config> tweak) {
        try { return start(Files.createTempDirectory("prismly-test"), tweak, true); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static TestServer start(Path dir, UnaryOperator<Config> tweak, boolean own) {
        try {
            Config cfg = tweak.apply(Config.of(dir, Path.of("web")).withPort(0).withAdmin(USER, PASS));
            return new TestServer(Server.start(cfg), dir, own);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    TestHttp.Sess login() { return http.login(USER, PASS); }

    void stopKeepingData() { server.close(); }

    @Override public void close() {
        server.close();
        if (ownsDir) deleteTree(dir);
    }

    static void deleteTree(Path p) {
        try (Stream<Path> s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }
}
