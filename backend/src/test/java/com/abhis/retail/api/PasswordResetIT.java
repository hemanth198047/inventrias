package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Forgotten-password reset by email. Mail goes to a throwaway SMTP listener inside this test (localhost only), so nothing reaches a real mailbox.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PasswordResetIT extends AbstractApiIT {
    static final List<String> inbox = new CopyOnWriteArrayList<>();
    static ServerSocket smtp;
    static {
        try {
            smtp = new ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> { while (!smtp.isClosed()) { try (Socket s = smtp.accept()) { serve(s); } catch (IOException ignored) { } } }, "test-smtp");
            t.setDaemon(true); t.start();
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    static void serve(Socket s) throws IOException {
        var in = new BufferedReader(new InputStreamReader(s.getInputStream())); var out = new PrintWriter(new OutputStreamWriter(s.getOutputStream()), true);
        out.print("220 test\r\n"); out.flush(); String line;
        while ((line = in.readLine()) != null) {
            String u = line.toUpperCase(Locale.ROOT);
            if (u.startsWith("EHLO") || u.startsWith("HELO")) { out.print("250 test\r\n"); }
            else if (u.startsWith("DATA")) {
                out.print("354 go\r\n"); out.flush(); StringBuilder sb = new StringBuilder(); String l;
                while ((l = in.readLine()) != null && !l.equals(".")) sb.append(l).append('\n');
                inbox.add(sb.toString()); out.print("250 ok\r\n");
            } else if (u.startsWith("QUIT")) { out.print("221 bye\r\n"); out.flush(); return; }
            else out.print("250 ok\r\n");
            out.flush();
        }
    }
    @DynamicPropertySource static void mail(DynamicPropertyRegistry r) {
        r.add("retail.mail.enabled", () -> "true"); r.add("retail.mail.from", () -> "shop@example.test"); r.add("retail.mail.public-url", () -> "http://shop.example.test");
        r.add("spring.mail.host", () -> "127.0.0.1"); r.add("spring.mail.port", () -> smtp.getLocalPort());
        r.add("spring.mail.properties.mail.smtp.auth", () -> "false"); r.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
    }

    Client pub() throws Exception { Client c = new Client(); c.get("/api/auth/csrf"); return c; }
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    static final String OLD = "Old-Pass-Phrase-4821x", NEW = "Fresh-Lantern-Orbit-7710";
    static String tokenFrom(String mail) { Matcher m = Pattern.compile("reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail); assertTrue(m.find(), mail); return m.group(1); }

    @Test @Order(0) void setup() throws Exception {
        String h = new BCryptPasswordEncoder(4).encode(OLD);
        x("INSERT INTO app_user(username, display_name, email, password_hash, must_change_password) VALUES ('resetuser','Reset User','reset.user@example.test','" + h + "', false)");
        x("INSERT INTO app_user(username, display_name, password_hash, must_change_password) VALUES ('noemail','No Email','" + h + "', false)");
    }

    @Test @Order(1) void featureReportsItselfAvailable() throws Exception {
        assertTrue(pub().get("/api/auth/options").body().contains("\"passwordResetByEmail\":true"));
    }

    @Test @Order(2) void unknownAndEmaillessAccountsGetTheSameAnswerAndNoMail() throws Exception {
        Client c = pub();
        var known = c.post("/api/auth/forgot-password", "{\"identifier\":\"resetuser\"}");
        var unknown = c.post("/api/auth/forgot-password", "{\"identifier\":\"nobody-here\"}");
        var noMail = c.post("/api/auth/forgot-password", "{\"identifier\":\"noemail\"}");
        assertEquals(202, known.statusCode(), known.body());
        assertEquals(known.body(), unknown.body()); assertEquals(known.body(), noMail.body());
        assertEquals(1, inbox.size(), "only the real account with an email got a message");
        assertTrue(inbox.get(0).contains("reset.user@example.test"));
    }

    @Test @Order(3) void linkResetsThePasswordOnceAndOldPasswordStopsWorking() throws Exception {
        String token = tokenFrom(inbox.get(0));
        assertEquals("1", q("SELECT count(*) FROM password_reset_token WHERE token_hash <> '" + token + "'"), "only a hash is stored, never the token");
        Client c = pub();
        assertEquals(422, c.post("/api/auth/reset-password", "{\"token\":\"" + token + "\",\"newPassword\":\"short\"}").statusCode(), "weak password refused and token not consumed");
        assertEquals(204, c.post("/api/auth/reset-password", "{\"token\":\"" + token + "\",\"newPassword\":\"" + NEW + "\"}").statusCode());
        assertEquals(422, c.post("/api/auth/reset-password", "{\"token\":\"" + token + "\",\"newPassword\":\"" + NEW + "x1\"}").statusCode(), "a link works once");
        assertEquals(401, new Client().login("resetuser", OLD).statusCode());
        assertEquals(200, new Client().login("resetuser", NEW).statusCode());
        assertEquals("1", q("SELECT count(*) FROM audit_log WHERE action='PASSWORD_RESET_DONE' AND actor_username='resetuser'"));
    }

    @Test @Order(4) void expiredAndInventedLinksAreRefused() throws Exception {
        pub().post("/api/auth/forgot-password", "{\"identifier\":\"reset.user@example.test\"}");
        assertEquals(2, inbox.size(), "an email address works as the identifier too");
        String token = tokenFrom(inbox.get(1));
        x("UPDATE password_reset_token SET expires_at = now() - interval '1 minute'");
        assertEquals(422, pub().post("/api/auth/reset-password", "{\"token\":\"" + token + "\",\"newPassword\":\"" + NEW + "-2\"}").statusCode());
        assertEquals(422, pub().post("/api/auth/reset-password", "{\"token\":\"made-up-token\",\"newPassword\":\"" + NEW + "-2\"}").statusCode());
    }

    @Test @Order(5) void requestsAreThrottledPerAccount() throws Exception {
        Client c = pub();
        for (int i = 0; i < 5; i++) assertEquals(202, c.post("/api/auth/forgot-password", "{\"identifier\":\"resetuser\"}").statusCode());
        assertEquals(3, inbox.size(), "no more than three emails an hour per account (two sent earlier plus one more)");
    }
}
