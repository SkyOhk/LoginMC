package dev.loginmc;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * New passwords: $PBKDF2$iterations$salt$hash
 * AuthMe (imported) passwords: $SHA$salt$sha256(sha256(password) + salt)  (verified, then upgraded on login)
 */
final class PasswordHasher {

    private static final SecureRandom RNG = new SecureRandom();
    private static final int ITERATIONS = 120_000;

    private PasswordHasher() {}

    static String hash(String password) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] h = pbkdf2(password, salt, ITERATIONS);
        return "$PBKDF2$" + ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(h);
    }

    static boolean verify(String password, String stored) {
        if (stored == null || password == null) return false;
        String[] p = stored.split("\\$");
        try {
            if (stored.startsWith("$SHA$") && p.length == 4) {
                String calc = sha256Hex(sha256Hex(password) + p[2]);
                return MessageDigest.isEqual(
                        calc.getBytes(StandardCharsets.US_ASCII),
                        p[3].toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
            }
            if (stored.startsWith("$PBKDF2$") && p.length == 5) {
                int it = Integer.parseInt(p[2]);
                byte[] salt = Base64.getDecoder().decode(p[3]);
                byte[] expected = Base64.getDecoder().decode(p[4]);
                return MessageDigest.isEqual(pbkdf2(password, salt, it), expected);
            }
        } catch (RuntimeException ignored) {
            // malformed hash -> fail
        }
        return false;
    }

    /** True for imported AuthMe hashes that should be re-hashed with the new algorithm after a good login. */
    static boolean isLegacy(String stored) {
        return stored != null && stored.startsWith("$SHA$");
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
