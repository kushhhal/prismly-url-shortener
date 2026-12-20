package prismly;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/** PBKDF2-HMAC-SHA256 password hashing with per-password salts and constant-time verification. */
public final class Passwords {
    private Passwords() {}

    private static final SecureRandom RNG = new SecureRandom();
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789!@#%^&*-_=+";
    private static final String[] WEAK_PARTS = {"password", "qwerty", "123456", "letmein", "admin123", "iloveyou"};

    static int iterations() { return Integer.getInteger("prismly.pbkdf2.iterations", 210_000); }

    public static String hash(char[] pw) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        int it = iterations();
        byte[] h = pbkdf2(pw, salt, it, 256);
        return "pbkdf2-sha256$" + it + "$" + b64(salt) + "$" + b64(h);
    }

    /** Never throws: malformed stored hashes simply fail verification. */
    public static boolean verify(char[] pw, String stored) {
        try {
            if (pw == null || stored == null || pw.length > 1024) return false;
            String[] p = stored.split("\\$");
            if (p.length != 4 || !p[0].equals("pbkdf2-sha256")) return false;
            int it = Integer.parseInt(p[1]);
            if (it < 1 || it > 5_000_000) return false;
            byte[] salt = Base64.getUrlDecoder().decode(p[2]);
            byte[] expected = Base64.getUrlDecoder().decode(p[3]);
            if (salt.length < 8 || expected.length < 16) return false;
            byte[] actual = pbkdf2(pw, salt, it, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** @return null when the password is acceptable, otherwise a human readable reason. */
    public static String checkPolicy(String pw, String username) {
        if (pw == null || pw.length() < 12) return "Password must be at least 12 characters.";
        if (pw.length() > 128) return "Password must be at most 128 characters.";
        boolean lo = false, up = false, di = false, sy = false;
        for (char c : pw.toCharArray()) {
            if (Character.isLowerCase(c)) lo = true;
            else if (Character.isUpperCase(c)) up = true;
            else if (Character.isDigit(c)) di = true;
            else sy = true;
        }
        int classes = (lo ? 1 : 0) + (up ? 1 : 0) + (di ? 1 : 0) + (sy ? 1 : 0);
        if (classes < 3) return "Use at least three of: lowercase, uppercase, digits, symbols.";
        String lower = pw.toLowerCase(Locale.ROOT);
        if (username != null && username.length() >= 3 && lower.contains(username.toLowerCase(Locale.ROOT)))
            return "Password must not contain the username.";
        for (String w : WEAK_PARTS) if (lower.contains(w)) return "Password is too easy to guess.";
        return null;
    }

    public static String generate() {
        while (true) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 20; i++) sb.append(ALPHABET.charAt(RNG.nextInt(ALPHABET.length())));
            if (checkPolicy(sb.toString(), "") == null) return sb.toString();
        }
    }

    private static byte[] pbkdf2(char[] pw, byte[] salt, int iterations, int bits) {
        PBEKeySpec spec = new PBEKeySpec(pw, salt, iterations, bits);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }

    private static String b64(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
}
