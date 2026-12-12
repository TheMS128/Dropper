package dropper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class AuthTest {

    private final Auth auth = new Auth(new SecureRandom());

    @Test
    void tokensAreLongAndDistinct() {
        assertEquals(22, auth.sessionToken().length()); // 16 bytes, base64url without padding
        assertNotEquals(auth.sessionToken(), auth.hostKey());
        assertNotEquals(auth.sessionToken(), new Auth(new SecureRandom()).sessionToken());
    }

    @Test
    void pinHasSixDigits() {
        assertTrue(auth.pin().matches("\\d{6}"));
    }

    @Test
    void correctPinIsOneTime() {
        String pin = auth.pin();
        assertEquals(Auth.PinResult.OK, auth.tryPin(" " + pin + " "));
        assertNotEquals(pin, auth.pin(), "a used PIN must be replaced");
    }

    @Test
    void wrongPinThenRightPinSignsIn() {
        String pin = auth.pin();
        assertEquals(Auth.PinResult.WRONG, auth.tryPin(pin.equals("000000") ? "111111" : "000000"));
        assertEquals(pin, auth.pin(), "a wrong attempt must not change the PIN");
        assertEquals(Auth.PinResult.OK, auth.tryPin(pin));
    }

    @Test
    void locksAfterFiveFailuresEvenForTheRightPin() {
        String pin = auth.pin();
        String wrong = pin.equals("000000") ? "111111" : "000000";
        for (int i = 1; i < Auth.MAX_PIN_FAILURES; i++) {
            assertEquals(Auth.PinResult.WRONG, auth.tryPin(wrong));
            assertEquals(Auth.MAX_PIN_FAILURES - i, auth.attemptsLeft());
        }
        assertEquals(Auth.PinResult.LOCKED, auth.tryPin(wrong));
        assertEquals(Auth.PinResult.LOCKED, auth.tryPin(pin));
        assertTrue(auth.pinLocked());

        auth.newPin();
        assertFalse(auth.pinLocked());
        assertEquals(Auth.PinResult.OK, auth.tryPin(auth.pin()));
    }

    @Test
    void nullAndEmptyNeverMatch() {
        assertFalse(auth.isSessionToken(null));
        assertFalse(auth.isSessionToken(""));
        assertFalse(auth.isHostKey(auth.sessionToken()));
        assertEquals(Auth.PinResult.WRONG, auth.tryPin(null));
    }
}
