package com.abhis.retail.api;

import com.abhis.retail.core.security.Totp;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MfaIT extends AbstractApiIT {
    static String secret; static List<String> recovery = new ArrayList<>();
    static long lastStepUsed;

    static String codeNow(int stepOffset) { return Totp.code(Totp.fromBase32(secret), Totp.stepAt(System.currentTimeMillis() / 1000) + stepOffset, 6); }
    String login(Client c, String user, String otp) throws Exception {
        c.get("/api/auth/csrf");
        var r = c.post("/api/auth/login", "{\"username\":\"" + user + "\",\"password\":\"" + SHOP_PW + "\"" + (otp == null ? "" : ",\"otp\":\"" + otp + "\"") + "}");
        return r.statusCode() + " " + r.body();
    }

    @Test @Order(0) void createUsers() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + UUID.randomUUID() + "','mfauser','MFA User','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
            s.execute("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + UUID.randomUUID() + "','mfaother','Other','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        }
    }

    @Test @Order(1) void enrolRequiresAFirstValidCode() throws Exception {
        Client c = new Client(); assertTrue(login(c, "mfauser", null).startsWith("200"));
        var setup = c.post("/api/auth/mfa/setup", "{}"); assertEquals(200, setup.statusCode());
        secret = json(setup.body(), "secret"); assertNotNull(secret); assertTrue(setup.body().contains("otpauth://totp/"));
        assertEquals(422, c.post("/api/auth/mfa/enable", "{\"code\":\"000000\"}").statusCode());
        assertFalse(c.get("/api/auth/me").body().contains("\"mfaEnabled\":true"));
        var ok = c.post("/api/auth/mfa/enable", "{\"code\":\"" + codeNow(0) + "\"}"); assertEquals(200, ok.statusCode());
        String codes = ok.body().substring(ok.body().indexOf('[') + 1, ok.body().indexOf(']'));
        for (String x : codes.split(",")) recovery.add(x.replace("\"", "").trim());
        assertEquals(8, recovery.size()); assertTrue(recovery.get(0).matches("[A-Z2-9]{5}-[A-Z2-9]{5}"));
        assertTrue(c.get("/api/auth/me").body().contains("\"mfaEnabled\":true"));
        lastStepUsed = Totp.stepAt(System.currentTimeMillis() / 1000);
    }

    @Test @Order(2) void passwordAloneIsNoLongerEnoughAndNoSessionIsCreated() throws Exception {
        Client c = new Client(); String r = login(c, "mfauser", null);
        assertTrue(r.startsWith("401"), r); assertTrue(r.contains("MFA_REQUIRED"), r);
        assertEquals(401, c.get("/api/auth/me").statusCode());
    }

    @Test @Order(3) void theCodeUsedToEnableCannotBeReplayedAtLogin() throws Exception {
        String r = login(new Client(), "mfauser", codeNow(0));
        assertTrue(r.startsWith("401") && r.contains("MFA_INVALID"), "the enabling code is already spent: " + r);
    }

    @Test @Order(4) void aFreshCodeSignsInOnceOnly() throws Exception {
        String code = codeNow(1);   // next step: inside the ±1 window and newer than the one used to enable
        Client c = new Client(); assertTrue(login(c, "mfauser", code).startsWith("200"));
        assertEquals(200, c.get("/api/auth/me").statusCode());
        String again = login(new Client(), "mfauser", code); assertTrue(again.startsWith("401"), again);
    }

    @Test @Order(5) void aWrongCodeIsRefusedAndTheSecondUserIsUnaffected() throws Exception {
        assertTrue(login(new Client(), "mfauser", "123456").contains("MFA_INVALID"));
        assertTrue(login(new Client(), "mfaother", null).startsWith("200"));
    }

    @Test @Order(6) void recoveryCodesWorkOnceAndCaseInsensitively() throws Exception {
        // wait out the lockout counter by using the DB: earlier wrong code counted as a failure but is below the limit of 3
        String rc = recovery.get(0);
        Client c = new Client(); assertTrue(login(c, "mfauser", rc.toLowerCase()).startsWith("200"));
        String again = login(new Client(), "mfauser", rc); assertTrue(again.startsWith("401"), again);
    }

    @Test @Order(7) void repeatedWrongCodesLockTheAccount() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement()) { s.execute("UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE username = 'mfauser'"); }
        for (int i = 0; i < 3; i++) login(new Client(), "mfauser", "999999");
        String locked = login(new Client(), "mfauser", recovery.get(1));
        assertTrue(locked.startsWith("401") && !locked.contains("MFA_"), "even a valid recovery code is refused while locked: " + locked);
        try (Connection c = db(); Statement s = c.createStatement()) { s.execute("UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE username = 'mfauser'"); }
    }

    @Test @Order(8) void secretIsStoredEncryptedNotInTheClear() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement(); var rs = s.executeQuery("SELECT secret_enc FROM user_mfa")) {
            assertTrue(rs.next()); byte[] raw = rs.getBytes(1);
            assertTrue(raw.length > 12 + 20, "iv + ciphertext + tag");
            assertFalse(new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1).contains(secret));
            assertFalse(java.util.Arrays.equals(raw, Totp.fromBase32(secret)));
        }
        try (Connection c = db(); Statement s = c.createStatement(); var rs = s.executeQuery("SELECT code_hash FROM mfa_recovery_code LIMIT 1")) {
            assertTrue(rs.next()); assertEquals(64, rs.getString(1).length());
        }
    }

    @Test @Order(9) void turningItOffNeedsPasswordAndCode_andAdminCanResetOthers() throws Exception {
        Client c = new Client(); assertTrue(login(c, "mfauser", recovery.get(2)).startsWith("200"));
        assertEquals(422, c.post("/api/auth/mfa/disable", "{\"password\":\"wrong-password-here\",\"code\":\"" + recovery.get(3) + "\"}").statusCode());
        assertEquals(422, c.post("/api/auth/mfa/disable", "{\"password\":\"" + SHOP_PW + "\",\"code\":\"000000\"}").statusCode());
        assertEquals(204, c.post("/api/auth/mfa/disable", "{\"password\":\"" + SHOP_PW + "\",\"code\":\"" + recovery.get(3) + "\"}").statusCode());
        assertTrue(login(new Client(), "mfauser", null).startsWith("200"));
    }

    @Test @Order(10) void resetNeedsTheUserManagementPermission() throws Exception {
        Client other = new Client(); assertTrue(login(other, "mfaother", null).startsWith("200"));
        assertEquals(403, other.post("/api/auth/mfa/reset/" + UUID.randomUUID(), "{}").statusCode());
        Client owner = new Client(); owner.get("/api/auth/csrf");
        assertEquals(200, owner.post("/api/auth/login", "{\"username\":\"owner\",\"password\":\"" + OWNER_PW + "\"}").statusCode());
        assertEquals(204, owner.post("/api/auth/mfa/reset/" + UUID.randomUUID(), "{}").statusCode());
    }
}
