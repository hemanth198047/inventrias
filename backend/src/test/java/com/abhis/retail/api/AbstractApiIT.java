package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end over real HTTP, real session cookies, real CSRF and a real PostgreSQL database created per run. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class AbstractApiIT {
    static final String PG = System.getenv().getOrDefault("TEST_PG_URL", "jdbc:postgresql://localhost:5432/");
    static final String PG_USER = System.getenv().getOrDefault("TEST_PG_USER", "postgres");
    static final String PG_PASS = System.getenv().getOrDefault("TEST_PG_PASSWORD", "postgres");
    static final String DB = "retail_api_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    protected static final String OWNER_PW = "Correct-Horse-9-Battery";
    protected static final String SHOP_PW = "Another-Long-Pass-77";

    private static boolean dbCreated;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        // Called once per distinct Spring context (e.g. a test with a feature flag on); the database is created once per JVM and shared.
        synchronized (AbstractApiIT.class) {
            if (!dbCreated) {
                try (Connection c = DriverManager.getConnection(PG + "postgres", PG_USER, PG_PASS); Statement s = c.createStatement()) { s.execute("CREATE DATABASE " + DB); }
                dbCreated = true;
            }
        }
        r.add("spring.datasource.url", () -> PG + DB);
        r.add("spring.datasource.username", () -> PG_USER);
        r.add("spring.datasource.password", () -> PG_PASS);
        r.add("retail.bootstrap.owner-username", () -> "owner");
        r.add("retail.bootstrap.owner-password", () -> OWNER_PW);
        r.add("retail.login.max-failures", () -> "3");
        r.add("retail.bootstrap.owner-must-change", () -> "false");
        r.add("retail.security.mfa-key", () -> "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=");   // test-only key
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try (Connection c = DriverManager.getConnection(PG + "postgres", PG_USER, PG_PASS); Statement s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
            } catch (Exception ignored) { }
        }));
    }

    @org.springframework.boot.test.web.server.LocalServerPort protected int port;

    protected static Connection db() throws Exception { return DriverManager.getConnection(PG + DB, PG_USER, PG_PASS); }

    /** Minimal browser: cookie jar + CSRF header handling. */
    protected class Client {
        final CookieManager jar = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(jar).build();
        String xsrf() { return jar.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN")).map(c -> c.getValue()).findFirst().orElse(null); }
        HttpResponse<String> send(String method, String path, String body, boolean csrf) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
            if (csrf && xsrf() != null) b.header("X-XSRF-TOKEN", xsrf());
            b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> postCsv(String p, String csv) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + p)).header("Content-Type", "text/csv");
            if (xsrf() != null) b.header("X-XSRF-TOKEN", xsrf());
            return http.send(b.POST(HttpRequest.BodyPublishers.ofString(csv)).build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> get(String p) throws Exception { return send("GET", p, null, false); }
        HttpResponse<String> post(String p, String body) throws Exception { return send("POST", p, body, true); }
        HttpResponse<String> put(String p, String body) throws Exception { return send("PUT", p, body, true); }
        HttpResponse<String> login(String u, String pw) throws Exception {
            get("/api/auth/csrf");
            return post("/api/auth/login", "{\"username\":\"" + u + "\",\"password\":\"" + pw + "\"}");
        }
    }

    protected static String json(String s, String key) {
        int i = s.indexOf("\"" + key + "\":"); if (i < 0) return null;
        int st = i + key.length() + 3; if (s.charAt(st) == '"') { return s.substring(st + 1, s.indexOf('"', st + 1)); }
        int en = st; while (en < s.length() && ",}]".indexOf(s.charAt(en)) < 0) en++; return s.substring(st, en);
    }

}
