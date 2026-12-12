package dropper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Secrets of one run. Nothing is stored on disk: a restart invalidates every phone session.
 * <ul>
 *   <li>session token: in the QR code and in the phone's cookie (128 bit);</li>
 *   <li>host key: guards the PC page, which works only from 127.0.0.1 (128 bit);</li>
 *   <li>PIN: 6 digits for phones without a QR scanner. One-time; after
 *       {@value #MAX_PIN_FAILURES} wrong tries it is locked until a new one is issued on the PC.</li>
 * </ul>
 */
public final class Auth {

    public enum PinResult { OK, WRONG, LOCKED }

    public static final int MAX_PIN_FAILURES = 5;

    private final SecureRandom random;
    private final String sessionToken;
    private final String hostKey;

    private String pin;
    private int failures;
    private boolean locked;

    public Auth(SecureRandom random) {
        this.random = random;
        this.sessionToken = randomToken();
        this.hostKey = randomToken();
        newPin();
    }

    private String randomToken() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String sessionToken() {
        return sessionToken;
    }

    public String hostKey() {
        return hostKey;
    }

    public synchronized String pin() {
        return pin;
    }

    public synchronized boolean pinLocked() {
        return locked;
    }

    public synchronized int attemptsLeft() {
        return locked ? 0 : MAX_PIN_FAILURES - failures;
    }

    public synchronized void newPin() {
        pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        failures = 0;
        locked = false;
    }

    public synchronized PinResult tryPin(String candidate) {
        if (locked) return PinResult.LOCKED;
        if (candidate != null && same(candidate.trim(), pin)) {
            newPin(); // one-time: a PIN seen over the shoulder is useless afterwards
            return PinResult.OK;
        }
        failures++;
        if (failures >= MAX_PIN_FAILURES) locked = true;
        return locked ? PinResult.LOCKED : PinResult.WRONG;
    }

    public boolean isSessionToken(String candidate) {
        return same(candidate, sessionToken);
    }

    public boolean isHostKey(String candidate) {
        return same(candidate, hostKey);
    }

    /** Constant-time comparison: response time tells nothing about matching prefixes. */
    static boolean same(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
