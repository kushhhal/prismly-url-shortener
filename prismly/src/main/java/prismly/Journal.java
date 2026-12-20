package prismly;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Append-only JSON-lines log (the durability layer). Link changes are fsync'd immediately;
 * click events go through a bounded queue and are written in batches by a background thread.
 */
final class Journal implements AutoCloseable {
    private final Path file;
    private final FileOutputStream fos;
    private final Writer out;
    private final Object lock = new Object();
    private final LinkedBlockingQueue<String> clicks = new LinkedBlockingQueue<>(100_000);
    private final Thread drainer;
    private volatile boolean running = true;
    final AtomicLong dropped = new AtomicLong();

    Journal(Path file) throws IOException {
        this.file = file;
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        boolean needsNewline = false;
        if (Files.exists(file) && Files.size(file) > 0) {
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.seek(raf.length() - 1);
                needsNewline = raf.read() != '\n';
            }
        }
        fos = new FileOutputStream(file.toFile(), true);
        out = new BufferedWriter(new OutputStreamWriter(fos, StandardCharsets.UTF_8));
        if (needsNewline) { out.write('\n'); out.flush(); } // a torn last line must not swallow the next record
        drainer = new Thread(this::drainLoop, "journal-writer");
        drainer.setDaemon(true);
        drainer.start();
    }

    List<String> readAll() throws IOException {
        if (!Files.exists(file)) return List.of();
        String all = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        return Arrays.asList(all.split("\n"));
    }

    void append(String line, boolean sync) {
        synchronized (lock) {
            try {
                // Keep journal order faithful: queued click events must precede this link change.
                List<String> pending = new ArrayList<>();
                clicks.drainTo(pending);
                for (String c : pending) { out.write(c); out.write('\n'); }
                out.write(line);
                out.write('\n');
                out.flush();
                if (sync) fos.getFD().sync();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    void queueClick(String line) {
        if (!clicks.offer(line)) dropped.incrementAndGet();
    }

    private void drainLoop() {
        List<String> batch = new ArrayList<>();
        while (true) {
            try {
                String first = clicks.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    if (!running && clicks.isEmpty()) return;
                    continue;
                }
                batch.add(first);
                clicks.drainTo(batch, 999);
                synchronized (lock) {
                    for (String s : batch) { out.write(s); out.write('\n'); }
                    out.flush();
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException e) {
                Log.error("journal write failed", e);
            } finally {
                batch.clear();
            }
        }
    }

    @Override
    public void close() {
        running = false;
        try { drainer.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        synchronized (lock) {
            try { out.flush(); fos.getFD().sync(); out.close(); } catch (IOException ignored) { }
        }
    }
}
