package de.jadenk.nexonet.node.auth;

import de.jadenk.nexonet.node.util.Ids;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** RFC 6238 time-based one-time passwords (30 s, 6 digits, SHA-1) for two-factor login. */
public final class Totp {

    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    /** Last accepted time step per user, so a code cannot be replayed. */
    private static final Map<Long, Long> LAST_STEP = new ConcurrentHashMap<>();

    private Totp() {
    }

    public static String newSecret() {
        return base32(Ids.randomBytes(20));
    }

    public static String uri(String issuer, String account, String secret) {
        String label = URLEncoder.encode(issuer + ":" + account, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + label + "?secret=" + secret + "&issuer="
                + URLEncoder.encode(issuer, StandardCharsets.UTF_8).replace("+", "%20")
                + "&algorithm=SHA1&digits=6&period=30";
    }

    public static boolean verify(long userId, String secret, String code) {
        if (secret == null || code == null) {
            return false;
        }
        String clean = code.replaceAll("\\s", "");
        if (!clean.matches("\\d{6}")) {
            return false;
        }
        long step = System.currentTimeMillis() / 1000 / 30;
        byte[] key = decodeBase32(secret);
        for (long offset = -1; offset <= 1; offset++) {
            long candidate = step + offset;
            if (Ids.constantTimeEquals(code(key, candidate), clean)) {
                Long last = LAST_STEP.get(userId);
                if (last != null && last >= candidate) {
                    return false;
                }
                LAST_STEP.put(userId, candidate);
                return true;
            }
        }
        return false;
    }

    /** Verifies a code without replay tracking, used while enabling 2FA. */
    public static boolean verifySetup(String secret, String code) {
        String clean = code == null ? "" : code.replaceAll("\\s", "");
        long step = System.currentTimeMillis() / 1000 / 30;
        byte[] key = decodeBase32(secret);
        for (long offset = -1; offset <= 1; offset++) {
            if (Ids.constantTimeEquals(code(key, step + offset), clean)) {
                return true;
            }
        }
        return false;
    }

    static String code(byte[] key, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 0xf;
            int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
            return String.format(Locale.ROOT, "%06d", binary % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String base32(byte[] data) {
        StringBuilder out = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                out.append(BASE32.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            out.append(BASE32.charAt((buffer << (5 - bits)) & 31));
        }
        return out.toString();
    }

    static byte[] decodeBase32(String value) {
        String clean = value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z2-7]", "");
        ByteBuffer out = ByteBuffer.allocate(clean.length() * 5 / 8);
        int buffer = 0;
        int bits = 0;
        for (char c : clean.toCharArray()) {
            buffer = (buffer << 5) | BASE32.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out.put((byte) ((buffer >> (bits - 8)) & 0xff));
                bits -= 8;
            }
        }
        return out.array();
    }
}
