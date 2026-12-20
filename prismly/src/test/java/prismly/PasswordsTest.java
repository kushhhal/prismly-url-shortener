package prismly;

import java.util.*;
import static prismly.Assert.*;

public class PasswordsTest {
    @Test public void hashesAndVerifies() {
        String h = Passwords.hash("correct horse battery".toCharArray());
        isTrue(Passwords.verify("correct horse battery".toCharArray(), h));
        isTrue(h.startsWith("pbkdf2-sha256$"));
        notContains(h, "correct horse");
    }

    @Test public void saltsMakeHashesDiffer() {
        String a = Passwords.hash("same-password-1A!".toCharArray()), b = Passwords.hash("same-password-1A!".toCharArray());
        isFalse(a.equals(b));
        isTrue(Passwords.verify("same-password-1A!".toCharArray(), a));
        isTrue(Passwords.verify("same-password-1A!".toCharArray(), b));
    }

    @Test public void wrongPasswordsFail() {
        String h = Passwords.hash("Secret-Value-123".toCharArray());
        for (String bad : new String[]{"secret-value-123", "Secret-Value-123 ", " Secret-Value-123", "", "Secret-Value-12", "Secret-Value-1234"})
            isFalse(Passwords.verify(bad.toCharArray(), h), bad);
    }

    @Test public void malformedStoredHashesNeverThrow() {
        char[] pw = "whatever-123-ABC".toCharArray();
        for (String bad : new String[]{"", "x", "a$b$c$d", "pbkdf2-sha256$a$b$c", "pbkdf2-sha256$0$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAA",
                "pbkdf2-sha256$999999999$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAA", "pbkdf2-sha256$1000$!!!$???", "pbkdf2-sha256$1000$AA$AA",
                "pbkdf2-sha256$1000$AAAAAAAAAAAAAAAAAAAAAA", "md5$1$a$b"})
            isFalse(Passwords.verify(pw, bad), bad);
        isFalse(Passwords.verify(pw, null));
        isFalse(Passwords.verify(null, Passwords.hash(pw)));
    }

    @Test public void supportsUnicodePasswords() {
        String h = Passwords.hash("pässwörd-密码-🔑-12345".toCharArray());
        isTrue(Passwords.verify("pässwörd-密码-🔑-12345".toCharArray(), h));
        isFalse(Passwords.verify("passwörd-密码-🔑-12345".toCharArray(), h));
    }

    @Test public void hashCarriesItsOwnIterationCount() {
        String old = System.getProperty("prismly.pbkdf2.iterations");
        try {
            System.setProperty("prismly.pbkdf2.iterations", "1500");
            String h = Passwords.hash("Iteration-Test-9!".toCharArray());
            contains(h, "$1500$");
            System.setProperty("prismly.pbkdf2.iterations", "3000");
            isTrue(Passwords.verify("Iteration-Test-9!".toCharArray(), h));
        } finally { System.setProperty("prismly.pbkdf2.iterations", old); }
    }

    @Test public void productionDefaultIsStrong() {
        String old = System.getProperty("prismly.pbkdf2.iterations");
        try {
            System.clearProperty("prismly.pbkdf2.iterations");
            isTrue(Passwords.iterations() >= 210_000, "default iterations too low: " + Passwords.iterations());
        } finally { System.setProperty("prismly.pbkdf2.iterations", old); }
    }

    @Test public void overlongPasswordsAreRejectedWithoutWork() {
        char[] huge = new char[5000];
        Arrays.fill(huge, 'a');
        isFalse(Passwords.verify(huge, Passwords.hash("Short-Password-1".toCharArray())));
    }

    @Test public void policyRejectsWeakPasswords() {
        String[] weak = {"Sh0rt!", "alllowercaseletters", "ALLUPPERCASELETTERS", "123456789012345", "Password12345!", "myQWERTYpass99X", "xxAdminxx-Pass-1", "a".repeat(129) + "A1!"};
        for (String w : weak) isTrue(Passwords.checkPolicy(w, "admin") != null, "should reject: " + w);
        isNull(Passwords.checkPolicy(null == null ? "Tr0ub4dor&3-Horse!" : "", "admin"));
        isTrue(Passwords.checkPolicy(null, "admin") != null);
    }

    @Test public void policyAcceptsStrongPasswords() {
        for (String ok : new String[]{"Tr0ub4dor&3-Horse!", "correct-Horse-battery-staple", "N0t-so-Obvious_pass", "aB3" + "x".repeat(60)})
            isNull(Passwords.checkPolicy(ok, "admin"));
    }

    @Test public void generatedPasswordsAreStrongAndUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String p = Passwords.generate();
            eq(20, p.length());
            isNull(Passwords.checkPolicy(p, "admin"));
            isTrue(seen.add(p), "duplicate generated password");
        }
    }
}
