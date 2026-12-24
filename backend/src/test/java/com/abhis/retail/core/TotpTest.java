package com.abhis.retail.core;

import com.abhis.retail.core.security.Totp;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class TotpTest {
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test void matchesTheRfc6238TestVectors() {
        // RFC 6238 appendix B (SHA-1): 8-digit values; the 6-digit code is their last six digits.
        assertEquals("94287082", Totp.code(RFC_SECRET, Totp.stepAt(59), 8));
        assertEquals("07081804", Totp.code(RFC_SECRET, Totp.stepAt(1111111109L), 8));
        assertEquals("89005924", Totp.code(RFC_SECRET, Totp.stepAt(1234567890L), 8));
        assertEquals("69279037", Totp.code(RFC_SECRET, Totp.stepAt(2000000000L), 8));
        assertEquals("287082", Totp.code(RFC_SECRET, Totp.stepAt(59), 6));
    }

    @Test void acceptsAdjacentStepsButNotFarOnes() {
        long t = 1234567890L; String c = Totp.code(RFC_SECRET, Totp.stepAt(t), 6);
        assertEquals(Totp.stepAt(t), Totp.verify(RFC_SECRET, c, t, 1, 0));
        assertEquals(Totp.stepAt(t), Totp.verify(RFC_SECRET, c, t + 30, 1, 0));      // phone clock a step behind
        assertEquals(-1, Totp.verify(RFC_SECRET, c, t + 90, 1, 0));                   // three steps away
    }

    @Test void aCodeCannotBeUsedTwice() {
        long t = 1234567890L; String c = Totp.code(RFC_SECRET, Totp.stepAt(t), 6);
        long step = Totp.verify(RFC_SECRET, c, t, 1, 0);
        assertTrue(step > 0);
        assertEquals(-1, Totp.verify(RFC_SECRET, c, t, 1, step));
    }

    @Test void rejectsMalformedInput() {
        assertEquals(-1, Totp.verify(RFC_SECRET, null, 59, 1, 0));
        assertEquals(-1, Totp.verify(RFC_SECRET, "12345", 59, 1, 0));
        assertEquals(-1, Totp.verify(RFC_SECRET, "abcdef", 59, 1, 0));
        assertEquals(-1, Totp.verify(RFC_SECRET, "28708 2x", 59, 1, 0));
    }

    @Test void base32RoundTripsAndMatchesRfc4648() {
        assertEquals("MZXW6YTBOI", Totp.base32("foobar".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("foobar", new String(Totp.fromBase32("mzxw 6ytb oi"), StandardCharsets.US_ASCII));
        byte[] s = Totp.newSecret(new java.security.SecureRandom());
        assertArrayEquals(s, Totp.fromBase32(Totp.base32(s)));
        assertThrows(IllegalArgumentException.class, () -> Totp.fromBase32("not base32!"));
    }

    @Test void buildsAnOtpauthLinkWithEscaping() {
        String u = Totp.otpauthUri("Abhis Corner", "owner@shop", "ABC234");
        assertEquals("otpauth://totp/Abhis%20Corner:owner%40shop?secret=ABC234&issuer=Abhis%20Corner&algorithm=SHA1&digits=6&period=30", u);
    }
}
