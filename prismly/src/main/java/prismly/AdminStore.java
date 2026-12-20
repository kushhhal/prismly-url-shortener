package prismly;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Holds the single admin account. Only a salted PBKDF2 hash is persisted (file mode 600 where supported). */
public final class AdminStore {
    private final Path file;
    private volatile String username;
    private volatile String hash;
    private final String dummyHash = Passwords.hash(Passwords.generate().toCharArray());
    private boolean createdNow;
    private String generatedPassword;

    private AdminStore(Path file) { this.file = file; }

    public static AdminStore open(Config cfg) throws IOException {
        Files.createDirectories(cfg.dataDir());
        AdminStore a = new AdminStore(cfg.dataDir().resolve("admin.json"));
        if (Files.exists(a.file)) {
            Object o = Json.parse(new String(Files.readAllBytes(a.file), StandardCharsets.UTF_8));
            if (!(o instanceof Map<?, ?> m) || !(m.get("username") instanceof String u) || !(m.get("hash") instanceof String h))
                throw new IOException("admin.json is corrupt; delete it to create a new admin account");
            a.username = u;
            a.hash = h;
            return a;
        }
        String pw = cfg.adminPassword();
        if (pw == null) {
            pw = Passwords.generate();
            a.generatedPassword = pw;
        } else {
            String problem = Passwords.checkPolicy(pw, cfg.adminUser());
            if (problem != null) throw new IllegalArgumentException("ADMIN_PASSWORD rejected: " + problem);
        }
        a.username = cfg.adminUser();
        a.hash = Passwords.hash(pw.toCharArray());
        a.persist();
        a.createdNow = true;
        return a;
    }

    public String username() { return username; }
    public boolean wasCreatedNow() { return createdNow; }
    public String generatedPassword() { return generatedPassword; }

    /** Always performs a full PBKDF2 computation so response time does not reveal whether the username exists. */
    public boolean verify(String user, String password) {
        boolean userOk = ctEquals(user == null ? "" : user, username);
        boolean pwOk = Passwords.verify(password == null ? new char[0] : password.toCharArray(), userOk ? hash : dummyHash);
        return userOk & pwOk;
    }

    public synchronized void setPassword(String newPassword) throws IOException {
        this.hash = Passwords.hash(newPassword.toCharArray());
        persist();
    }

    private void persist() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", username);
        m.put("hash", hash);
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), "admin", ".tmp");
        try {
            try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); }
            catch (UnsupportedOperationException ignored) { }
            Files.write(tmp, Json.write(m).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean ctEquals(String a, String b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return MessageDigest.isEqual(md.digest(a.getBytes(StandardCharsets.UTF_8)), md.digest(b.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
