package com.abhis.retail.core.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Length-first password policy (NIST 800-63B style): minimum length + denylist, no composition rules. */
public final class PasswordPolicy {
    public static final int MIN_LENGTH = 10;
    public static final int MAX_LENGTH = 72; // BCrypt limit: reject rather than silently truncate
    private static final Set<String> COMMON = Set.of("password", "password1", "password123", "1234567890", "12345678910",
            "qwertyuiop", "abcdefghij", "iloveyou12", "welcome123", "admin12345", "letmein123", "changeme123");
    private PasswordPolicy() {}
    public static List<String> problems(String password, String username) {
        List<String> out = new ArrayList<>();
        if (password == null || password.length() < MIN_LENGTH) { out.add("Use at least " + MIN_LENGTH + " characters."); return out; }
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_LENGTH) out.add("Use at most " + MAX_LENGTH + " bytes.");
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) out.add("That password is too common.");
        if (username != null && username.length() >= 3 && lower.contains(username.toLowerCase(Locale.ROOT))) out.add("Do not include your username.");
        if (password.chars().distinct().count() < 4) out.add("Use a wider mix of characters.");
        if (password.isBlank()) out.add("Password cannot be blank.");
        return out;
    }
}
