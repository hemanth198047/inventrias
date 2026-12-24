package com.abhis.retail.identity;

import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.Totp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Two-step sign-in with an authenticator app. The shared secret is encrypted with a server-side key; a code can be used once (the last accepted
 * time step only moves forward); recovery codes are single-use and stored only as hashes. Without a configured key nobody can enrol, and anyone
 * already enrolled is refused (fail closed) rather than let in without the second step.
 */
@Service
public class MfaService {
    public record Setup(String secret, String otpauthUri) {}
    private static final SecureRandom RND = new SecureRandom();
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

    private final JdbcClient jdbc; private final Clock clock; private final byte[] key; private final String issuer;

    public MfaService(JdbcClient jdbc, Clock clock, @Value("${retail.security.mfa-key:}") String keyB64, @Value("${retail.security.mfa-issuer:Retail platform}") String issuer) {
        this.jdbc = jdbc; this.clock = clock; this.issuer = issuer;
        byte[] k = null;
        if (keyB64 != null && !keyB64.isBlank()) {
            try { k = Base64.getDecoder().decode(keyB64.trim()); } catch (IllegalArgumentException e) { k = null; }
            if (k == null || k.length != 32) throw new IllegalStateException("MFA_ENCRYPTION_KEY must be 32 random bytes encoded as base64 (openssl rand -base64 32).");
        }
        this.key = k;
    }

    public boolean configured() { return key != null; }

    public boolean enabled(UUID userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM user_mfa WHERE user_id = :u AND enabled)").param("u", userId).query(Boolean.class).single();
    }

    @Transactional
    public Setup begin(UUID userId, String username) {
        if (!configured()) throw new Errors.Invalid("Two-step sign-in is not set up on this server. Ask the administrator to set MFA_ENCRYPTION_KEY.");
        if (enabled(userId)) throw new Errors.Conflict("Two-step sign-in is already on. Turn it off first to enrol a new device.");
        byte[] secret = Totp.newSecret(RND);
        jdbc.sql("""
                INSERT INTO user_mfa(user_id, secret_enc, enabled, last_step) VALUES (:u, :s, false, 0)
                ON CONFLICT (user_id) DO UPDATE SET secret_enc = :s, enabled = false, last_step = 0, created_at = now()""")
                .param("u", userId).param("s", encrypt(secret)).update();
        String b32 = Totp.base32(secret);
        return new Setup(b32, Totp.otpauthUri(issuer, username, b32));
    }

    /** Confirms the first code from the app, switches two-step on, and returns the recovery codes. They are shown once. */
    @Transactional
    public List<String> enable(UUID userId, String code) {
        byte[] secret = secretOf(userId, false).orElseThrow(() -> new Errors.Invalid("Start the setup first."));
        long step = Totp.verify(secret, code, clock.instant().getEpochSecond(), 1, 0);
        if (step < 0) throw new Errors.Invalid("That code is not right. Check the time on your phone and try the next code.");
        jdbc.sql("UPDATE user_mfa SET enabled = true, last_step = :st, enabled_at = now() WHERE user_id = :u").param("st", step).param("u", userId).update();
        jdbc.sql("DELETE FROM mfa_recovery_code WHERE user_id = :u").param("u", userId).update();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < 10; j++) { if (j == 5) sb.append('-'); sb.append(RECOVERY_ALPHABET.charAt(RND.nextInt(RECOVERY_ALPHABET.length()))); }
            codes.add(sb.toString());
            jdbc.sql("INSERT INTO mfa_recovery_code(user_id, code_hash) VALUES (:u, :h)").param("u", userId).param("h", hash(sb.toString())).update();
        }
        return codes;
    }

    /** True if the code is a fresh authenticator code or an unused recovery code. Consumes it. */
    @Transactional
    public boolean verify(UUID userId, String submitted) {
        if (submitted == null || submitted.isBlank()) return false;
        Optional<byte[]> secret = secretOf(userId, true);
        if (secret.isEmpty()) return false;
        String trimmed = submitted.trim();
        if (trimmed.replace(" ", "").matches("[0-9]{6}")) {
            long last = jdbc.sql("SELECT last_step FROM user_mfa WHERE user_id = :u").param("u", userId).query(Long.class).single();
            long step = Totp.verify(secret.get(), trimmed, clock.instant().getEpochSecond(), 1, last);
            if (step < 0) return false;
            return jdbc.sql("UPDATE user_mfa SET last_step = :st WHERE user_id = :u AND last_step < :st").param("st", step).param("u", userId).update() == 1;
        }
        return jdbc.sql("UPDATE mfa_recovery_code SET used_at = now() WHERE user_id = :u AND code_hash = :h AND used_at IS NULL")
                .param("u", userId).param("h", hash(trimmed.toUpperCase())).update() == 1;
    }

    public int recoveryCodesLeft(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM mfa_recovery_code WHERE user_id = :u AND used_at IS NULL").param("u", userId).query(Integer.class).single();
    }

    @Transactional
    public void disable(UUID userId) {
        jdbc.sql("DELETE FROM mfa_recovery_code WHERE user_id = :u").param("u", userId).update();
        jdbc.sql("DELETE FROM user_mfa WHERE user_id = :u").param("u", userId).update();
    }

    private Optional<byte[]> secretOf(UUID userId, boolean mustBeEnabled) {
        List<byte[]> rows = jdbc.sql("SELECT secret_enc FROM user_mfa WHERE user_id = :u" + (mustBeEnabled ? " AND enabled" : "")).param("u", userId).query((rs, n) -> rs.getBytes(1)).list();
        if (rows.isEmpty()) return Optional.empty();
        if (!configured()) throw new Errors.Invalid("Two-step sign-in cannot be checked because the server key is missing. Ask the administrator.");
        return Optional.of(decrypt(rows.get(0)));
    }

    private byte[] encrypt(byte[] plain) {
        try {
            byte[] iv = new byte[12]; RND.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain); byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length); System.arraycopy(ct, 0, out, iv.length, ct.length); return out;
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    private byte[] decrypt(byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, data, 0, 12));
            return c.doFinal(data, 12, data.length - 12);
        } catch (GeneralSecurityException e) { throw new Errors.Invalid("Two-step sign-in cannot be checked: the stored secret does not match the server key."); }
    }
    private static String hash(String code) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8))); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
