package com.abhis.retail.core;

import com.abhis.retail.core.security.PasswordPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordPolicyTest {
    @Test void rejectsShortCommonAndUsernameContaining() {
        assertFalse(PasswordPolicy.problems("short", "owner").isEmpty());
        assertFalse(PasswordPolicy.problems("password123", "owner").isEmpty());
        assertFalse(PasswordPolicy.problems("my-owner-secret-1", "owner").isEmpty());
        assertFalse(PasswordPolicy.problems("aaaaaaaaaaaa", "x1").isEmpty());
        assertFalse(PasswordPolicy.problems(null, "owner").isEmpty());
        assertFalse(PasswordPolicy.problems("          ", "owner").isEmpty());
    }
    @Test void acceptsLongPassphraseWithoutCompositionRules() {
        assertTrue(PasswordPolicy.problems("correct horse battery staple", "owner").isEmpty());
        assertTrue(PasswordPolicy.problems("tulips-open-at-dawn", "cashier1").isEmpty());
    }
    @Test void rejectsPasswordsBcryptWouldTruncate() { assertFalse(PasswordPolicy.problems("a1b2".repeat(30), "x").isEmpty()); }
}
