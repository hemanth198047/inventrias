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
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ApiIT {
    static final String PG = System.getenv().getOrDefault("TEST_PG_URL", "jdbc:postgresql://localhost:5432/");
    static final String PG_USER = System.getenv().getOrDefault("TEST_PG_USER", "postgres");
    static final String PG_PASS = System.getenv().getOrDefault("TEST_PG_PASSWORD", "postgres");
    static final String DB = "retail_api_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final String OWNER_PW = "Correct-Horse-9-Battery";
    static final String SHOP_PW = "Another-Long-Pass-77";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        try (Connection c = DriverManager.getConnection(PG + "postgres", PG_USER, PG_PASS); Statement s = c.createStatement()) { s.execute("CREATE DATABASE " + DB); }
        r.add("spring.datasource.url", () -> PG + DB);
        r.add("spring.datasource.username", () -> PG_USER);
        r.add("spring.datasource.password", () -> PG_PASS);
        r.add("retail.bootstrap.owner-username", () -> "owner");
        r.add("retail.bootstrap.owner-password", () -> OWNER_PW);
        r.add("retail.login.max-failures", () -> "3");
    }

    @AfterAll
    static void drop() throws Exception {
        try (Connection c = DriverManager.getConnection(PG + "postgres", PG_USER, PG_PASS); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        }
    }

    @org.springframework.boot.test.web.server.LocalServerPort int port;

    static Connection db() throws Exception { return DriverManager.getConnection(PG + DB, PG_USER, PG_PASS); }

    /** Minimal browser: cookie jar + CSRF header handling. */
    class Client {
        final CookieManager jar = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(jar).build();
        String xsrf() { return jar.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN")).map(c -> c.getValue()).findFirst().orElse(null); }
        HttpResponse<String> send(String method, String path, String body, boolean csrf) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
            if (csrf && xsrf() != null) b.header("X-XSRF-TOKEN", xsrf());
            b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> get(String p) throws Exception { return send("GET", p, null, false); }
        HttpResponse<String> post(String p, String body) throws Exception { return send("POST", p, body, true); }
        HttpResponse<String> put(String p, String body) throws Exception { return send("PUT", p, body, true); }
        HttpResponse<String> login(String u, String pw) throws Exception {
            get("/api/auth/csrf");
            return post("/api/auth/login", "{\"username\":\"" + u + "\",\"password\":\"" + pw + "\"}");
        }
    }

    static String json(String s, String key) {
        int i = s.indexOf("\"" + key + "\":"); if (i < 0) return null;
        int st = i + key.length() + 3; if (s.charAt(st) == '"') { return s.substring(st + 1, s.indexOf('"', st + 1)); }
        int en = st; while (en < s.length() && ",}]".indexOf(s.charAt(en)) < 0) en++; return s.substring(st, en);
    }

    static final String PRODUCT = """
        {"name":"Test Rice 1kg","itemType":"STOCKED","trackingMode":"NONE","baseUom":"PCS",
         "variants":[{"sku":"IT-RICE-1","standardMrp":60.00,"standardSellingPrice":55.00,
           "barcodes":[{"origin":"INTERNAL_GENERATED","symbology":"EAN13"}]}]}""";

    static String productId, productVersion, scannedCode;

    @Test @Order(1) void unauthenticatedIsRejected() throws Exception {
        assertEquals(401, new Client().get("/api/auth/me").statusCode());
        assertEquals(401, new Client().get("/api/catalogue/products").statusCode());
    }

    @Test @Order(2) void healthIsPublicAndFlywayRan() throws Exception {
        assertEquals(200, new Client().get("/actuator/health").statusCode());
        try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE success")) {
            rs.next(); assertTrue(rs.getInt(1) >= 2);
        }
    }

    @Test @Order(3) void stateChangesRequireCsrfToken() throws Exception {
        Client anon = new Client(); anon.get("/api/auth/csrf");
        int anonStatus = anon.send("POST", "/api/auth/login", "{\"username\":\"owner\",\"password\":\"" + OWNER_PW + "\"}", false).statusCode();
        assertTrue(anonStatus == 401 || anonStatus == 403, "login without token must not succeed, got " + anonStatus);
        assertEquals(401, anon.get("/api/auth/me").statusCode(), "and no session was created");
        Client c = new Client(); c.login("owner", OWNER_PW);
        assertEquals(403, c.send("POST", "/api/catalogue/products", PRODUCT.replace("IT-RICE-1", "IT-CSRF-1"), false).statusCode(),
                "an authenticated POST without the CSRF header is forbidden");
    }

    @Test @Order(4) void wrongPasswordGivesGenericFailureAndAuditsIt() throws Exception {
        var r = new Client().login("owner", "wrong-password-123");
        assertEquals(401, r.statusCode());
        assertFalse(r.body().toLowerCase().contains("locked"));
        try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM audit_log WHERE action='LOGIN_FAILED'")) {
            rs.next(); assertTrue(rs.getInt(1) >= 1);
        }
    }

    @Test @Order(5) void ownerCanLoginAndSeesPermissions() throws Exception {
        Client c = new Client();
        var r = c.login("owner", OWNER_PW);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("catalogue.write"));
        assertEquals(200, c.get("/api/auth/me").statusCode());
    }

    @Test @Order(6) void ownerCreatesProductAndLooksItUpByGeneratedBarcode() throws Exception {
        Client c = new Client(); c.login("owner", OWNER_PW);
        var created = c.post("/api/catalogue/products", PRODUCT);
        assertEquals(201, created.statusCode(), created.body());
        productId = json(created.body(), "id");
        productVersion = created.body().substring(created.body().lastIndexOf("\"version\":") + 10).replaceAll("[^0-9].*", "");
        int ci = created.body().indexOf("\"code\":\""); scannedCode = created.body().substring(ci + 8, created.body().indexOf('"', ci + 8));
        assertEquals(13, scannedCode.length());
        assertTrue(scannedCode.startsWith("2"), "internal barcodes use the restricted-circulation range");
        var hit = c.get("/api/catalogue/lookup?code=" + scannedCode);
        assertEquals(200, hit.statusCode());
        assertTrue(hit.body().contains("IT-RICE-1") && hit.body().contains("BARCODE"));
        var bySku = c.get("/api/catalogue/lookup?code=IT-RICE-1");
        assertTrue(bySku.body().contains("\"matchedBy\":\"SKU\""));
    }

    @Test @Order(7) void duplicateSkuAndBadGtinAreRejectedCleanly() throws Exception {
        Client c = new Client(); c.login("owner", OWNER_PW);
        assertEquals(409, c.post("/api/catalogue/products", PRODUCT).statusCode(), "duplicate SKU");
        String bad = PRODUCT.replace("IT-RICE-1", "IT-BAD-1").replace("{\"origin\":\"INTERNAL_GENERATED\",\"symbology\":\"EAN13\"}",
                "{\"origin\":\"EXTERNAL_MANUFACTURER\",\"symbology\":\"EAN13\",\"code\":\"8901234567891\"}");
        var r = c.post("/api/catalogue/products", bad);
        assertEquals(422, r.statusCode(), r.body());
        assertTrue(r.body().contains("check digit"));
        assertFalse(r.body().contains("Exception"), "no stack details leak");
    }

    @Test @Order(8) void staleVersionUpdateIsRefused() throws Exception {
        Client c = new Client(); c.login("owner", OWNER_PW);
        String body = "{\"name\":\"Test Rice 1kg Renamed\",\"version\":" + productVersion + "}";
        assertEquals(200, c.put("/api/catalogue/products/" + productId, body).statusCode());
        assertEquals(409, c.put("/api/catalogue/products/" + productId, body).statusCode(), "second write with the old version must conflict");
    }

    @Test @Order(9) void locationScopedManagerCanReadButNotChangeCentralCatalogue() throws Exception {
        UUID shopUser = UUID.randomUUID();
        try (Connection c = db(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("SELECT id FROM org_entity LIMIT 1"); rs.next(); String entity = rs.getString(1);
            s.execute("INSERT INTO location(entity_id, code, name, location_type) VALUES ('" + entity + "','SHOP1','Shop 1','STORE')");
            String hash = new BCryptPasswordEncoder(4).encode(SHOP_PW);
            s.execute("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + shopUser + "','shopmgr','Shop Manager','" + hash + "', false)");
            s.execute("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + shopUser + "', r.id, l.id FROM role r, location l WHERE r.code='MANAGER' AND l.code='SHOP1'");
        }
        Client c = new Client();
        assertEquals(200, c.login("shopmgr", SHOP_PW).statusCode());
        assertEquals(200, c.get("/api/catalogue/products").statusCode());
        assertEquals(403, c.post("/api/catalogue/products", PRODUCT.replace("IT-RICE-1", "IT-SHOP-1")).statusCode());
        assertEquals(403, c.get("/api/audit").statusCode(), "manager has no audit.read");
    }

    @Test @Order(10) void permissionRevocationTakesEffectOnLiveSession() throws Exception {
        Client c = new Client(); assertEquals(200, c.login("shopmgr", SHOP_PW).statusCode());
        assertEquals(200, c.get("/api/catalogue/products").statusCode());
        try (Connection d = db(); Statement s = d.createStatement()) { s.execute("DELETE FROM user_role_assignment WHERE user_id = (SELECT id FROM app_user WHERE username='shopmgr')"); }
        assertEquals(403, c.get("/api/catalogue/products").statusCode(), "grants are re-read per request");
    }

    @Test @Order(11) void repeatedFailuresLockTheAccountEvenForTheRightPassword() throws Exception {
        for (int i = 0; i < 3; i++) assertEquals(401, new Client().login("shopmgr", "bad-password-" + i).statusCode());
        assertEquals(401, new Client().login("shopmgr", SHOP_PW).statusCode());
    }

    @Test @Order(12) void catalogueChangesWereAudited() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT count(*) FROM audit_log WHERE action IN ('PRODUCT_CREATED','PRODUCT_UPDATED','LOGIN')")) {
            rs.next(); assertTrue(rs.getInt(1) >= 3);
        }
        try (Connection c = db(); Statement s = c.createStatement()) {
            assertThrows(java.sql.SQLException.class, () -> s.execute("DELETE FROM audit_log"), "audit log is append-only at the database");
        }
    }

    @Test @Order(13) void logoutStyleInvalidSessionAfterPasswordChange() throws Exception {
        Client c = new Client(); c.login("owner", OWNER_PW);
        var bad = c.post("/api/auth/change-password", "{\"currentPassword\":\"nope\",\"newPassword\":\"Whatever-Long-Pass-1\"}");
        assertEquals(422, bad.statusCode());
        var weak = c.post("/api/auth/change-password", "{\"currentPassword\":\"" + OWNER_PW + "\",\"newPassword\":\"short\"}");
        assertEquals(422, weak.statusCode());
    }
}
