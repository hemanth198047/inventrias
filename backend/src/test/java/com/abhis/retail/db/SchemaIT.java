package com.abhis.retail.db;

import com.abhis.retail.core.barcode.Gtin;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Applies the REAL migration files to a throwaway PostgreSQL database and checks that the database itself
 * rejects invalid states. Env: TEST_PG_URL, TEST_PG_USER, TEST_PG_PASSWORD, MIGRATIONS_DIR, DEMO_DIR.
 * Applies SQL via JDBC; Flyway itself (checksums/ordering) is exercised by the Spring ITs.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SchemaIT {
    static final String ADMIN_URL = env("TEST_PG_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = env("TEST_PG_USER", "postgres");
    static final String PASS = env("TEST_PG_PASSWORD", "postgres");
    static final Path MIGRATIONS = Path.of(env("MIGRATIONS_DIR", "src/main/resources/db/migration"));
    static final Path DEMO = Path.of(env("DEMO_DIR", "src/main/resources/db/demo"));

    String dbName; Connection c; UUID entity;
    static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    @BeforeAll void setUp() throws Exception {
        dbName = "retail_it_" + Long.toHexString(System.nanoTime());
        try (Connection admin = DriverManager.getConnection(ADMIN_URL, USER, PASS); Statement s = admin.createStatement()) {
            s.execute("CREATE DATABASE " + dbName);
        } catch (SQLException e) { assumeTrue(false, "PostgreSQL not reachable, SchemaIT skipped: " + e.getMessage()); }
        c = DriverManager.getConnection(ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + dbName, USER, PASS);
        c.setAutoCommit(true);
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            List<Path> sorted = files.filter(p -> p.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().replaceAll("^V(\\d+)__.*", "$1")))).toList();
            assertFalse(sorted.isEmpty(), "no migrations found in " + MIGRATIONS.toAbsolutePath());
            for (Path p : sorted) run(Files.readString(p));
        }
        entity = UUID.fromString(q("INSERT INTO org_entity(name) VALUES ('Test Co') RETURNING id"));
    }
    @AfterAll void tearDown() throws Exception {
        if (c != null) c.close();
        if (dbName != null) try (Connection admin = DriverManager.getConnection(ADMIN_URL, USER, PASS); Statement s = admin.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + dbName + " WITH (FORCE)");
        }
    }

    void run(String sql) throws SQLException { try (Statement s = c.createStatement()) { s.execute(sql); } }
    String q(String sql) throws SQLException { try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    String rejected(String sql) { return assertThrows(SQLException.class, () -> run(sql), "expected DB to reject: " + sql).getSQLState(); }
    UUID newProduct() throws SQLException { return newProductWith("STOCKED", "NONE", false); }
    UUID newProductWith(String type, String tracking, boolean expiry) throws SQLException {
        return UUID.fromString(q("INSERT INTO product(entity_id,name,item_type,tracking_mode,expiry_tracked) VALUES ('" + entity + "','P-" + UUID.randomUUID() + "','" + type + "','" + tracking + "'," + expiry + ") RETURNING id"));
    }
    UUID newVariant(UUID product, String sku) throws SQLException {
        return UUID.fromString(q("INSERT INTO product_variant(entity_id,product_id,sku) VALUES ('" + entity + "','" + product + "','" + sku + "') RETURNING id"));
    }

    @Test void reference_roles_and_permissions_are_seeded_correctly() throws Exception {
        assertEquals("8", q("SELECT count(*) FROM role WHERE is_system"));
        assertEquals(q("SELECT count(*) FROM permission"), q("SELECT count(*) FROM role_permission rp JOIN role r ON r.id=rp.role_id WHERE r.code='OWNER'"));
        assertEquals("0", q("SELECT count(*) FROM role_permission rp JOIN role r ON r.id=rp.role_id WHERE r.code='CASHIER' AND permission_code='catalogue.write'"));
        assertEquals("0", q("SELECT count(*) FROM role_permission rp JOIN role r ON r.id=rp.role_id WHERE r.code='ADMIN' AND permission_code='role.manage'"));
        assertEquals("0", q("SELECT count(*) FROM role_permission rp JOIN role r ON r.id=rp.role_id WHERE r.code='AUDITOR' AND (permission_code LIKE '%.write' OR permission_code LIKE '%.manage')"));
        assertEquals("0", q("SELECT count(*) FROM feature_flag WHERE enabled"));
    }
    @Test void audit_log_is_append_only() throws Exception {
        run("INSERT INTO audit_log(action, entity_type, entity_id) VALUES ('TEST','thing','1')");
        assertEquals("23001", rejected("UPDATE audit_log SET action='TAMPERED'"));
        assertEquals("23001", rejected("DELETE FROM audit_log"));
        assertEquals("23001", rejected("TRUNCATE audit_log"));
        assertNotEquals("0", q("SELECT count(*) FROM audit_log"));
    }
    @Test void role_assignment_unique_even_when_location_is_null() throws Exception {
        UUID user = UUID.fromString(q("INSERT INTO app_user(username,display_name,password_hash) VALUES ('u_" + System.nanoTime() + "','U','x') RETURNING id"));
        UUID role = UUID.fromString(q("SELECT id FROM role WHERE code='CASHIER'"));
        run("INSERT INTO user_role_assignment(user_id, role_id) VALUES ('" + user + "','" + role + "')");
        assertEquals("23505", rejected("INSERT INTO user_role_assignment(user_id, role_id) VALUES ('" + user + "','" + role + "')"));
        UUID loc = UUID.fromString(q("INSERT INTO location(entity_id,code,name,location_type) VALUES ('" + entity + "','L" + System.nanoTime() % 100000 + "','Shop','STORE') RETURNING id"));
        run("INSERT INTO user_role_assignment(user_id, role_id, location_id) VALUES ('" + user + "','" + role + "','" + loc + "')");
        assertEquals("23505", rejected("INSERT INTO user_role_assignment(user_id, role_id, location_id) VALUES ('" + user + "','" + role + "','" + loc + "')"));
    }
    @Test void username_and_gstin_formats_enforced() {
        assertEquals("23514", rejected("INSERT INTO app_user(username,display_name,password_hash) VALUES ('a b','X','x')"));
        assertEquals("23514", rejected("INSERT INTO org_entity(name,gstin) VALUES ('Bad','NOTAGSTIN')"));
        assertEquals("23505", rejected("INSERT INTO app_user(username,display_name,password_hash) VALUES ('dup1','X','x'),('DUP1','Y','y')"));
    }
    @Test void tax_rules_cannot_overlap_but_can_be_adjacent() throws Exception {
        UUID tc = UUID.fromString(q("INSERT INTO tax_class(code,name) VALUES ('T" + System.nanoTime() % 100000 + "','t') RETURNING id"));
        run("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,valid_to,source_reference) VALUES ('" + tc + "',12,'2024-01-01','2024-12-31','TEST-REF-1')");
        assertEquals("23P01", rejected("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,valid_to,source_reference) VALUES ('" + tc + "',18,'2024-06-01',NULL,'TEST-REF-2')"));
        run("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,source_reference) VALUES ('" + tc + "',18,'2025-01-01','TEST-REF-3')");
        assertEquals("23P01", rejected("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,source_reference) VALUES ('" + tc + "',5,'2030-01-01','TEST-REF-4')"));
        assertEquals("23514", rejected("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,source_reference) VALUES ('" + tc + "',5,'2000-01-01','   ')"));
        assertEquals("23514", rejected("INSERT INTO tax_rule(tax_class_id,gst_rate_pct,valid_from,valid_to,source_reference) VALUES ('" + tc + "',5,'1990-05-01','1990-04-01','X')"));
    }
    @Test void tracking_rules_on_products() throws Exception {
        assertEquals("23514", rejected("INSERT INTO product(entity_id,name,item_type,tracking_mode) VALUES ('" + entity + "','Svc','SERVICE','SERIAL')"));
        assertEquals("23514", rejected("INSERT INTO product(entity_id,name,item_type,expiry_tracked,tracking_mode) VALUES ('" + entity + "','Dig','DIGITAL',true,'NONE')"));
        assertEquals("23514", rejected("INSERT INTO product(entity_id,name,tracking_mode,expiry_tracked) VALUES ('" + entity + "','Ser','SERIAL',true)"));
        newProductWith("STOCKED", "BATCH", true); newProductWith("STOCKED", "SERIAL", false); newProductWith("SERVICE", "NONE", false);
    }
    @Test void product_lifecycle_is_guarded_by_the_database() throws Exception {
        UUID p = newProduct();
        run("UPDATE product SET lifecycle_state='ACTIVE' WHERE id='" + p + "'");
        assertEquals("23514", rejected("UPDATE product SET lifecycle_state='ARCHIVED' WHERE id='" + p + "'"));
        run("UPDATE product SET lifecycle_state='DISCONTINUED' WHERE id='" + p + "'");
        run("UPDATE product SET lifecycle_state='ARCHIVED' WHERE id='" + p + "'");
        assertEquals("23514", rejected("UPDATE product SET lifecycle_state='ACTIVE' WHERE id='" + p + "'"));
        assertEquals("ARCHIVED", q("SELECT lifecycle_state FROM product WHERE id='" + p + "'"));
    }
    @Test void optimistic_version_increments_on_update() throws Exception {
        UUID p = newProduct();
        assertEquals("0", q("SELECT version FROM product WHERE id='" + p + "'"));
        run("UPDATE product SET description='x' WHERE id='" + p + "'");
        assertEquals("1", q("SELECT version FROM product WHERE id='" + p + "'"));
    }
    @Test void barcodes_unique_shaped_and_single_primary() throws Exception {
        UUID p = newProduct();
        UUID v1 = newVariant(p, "SKU-" + System.nanoTime()), v2 = newVariant(p, "SKU-" + System.nanoTime());
        String ean = "4006381333931";
        run("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin,is_primary) VALUES ('" + entity + "','" + v1 + "','" + ean + "','EAN13','EXTERNAL_MANUFACTURER',true)");
        assertEquals("23505", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin) VALUES ('" + entity + "','" + v2 + "','" + ean + "','EAN13','EXTERNAL_MANUFACTURER')"));
        assertEquals("23505", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin,is_primary) VALUES ('" + entity + "','" + v1 + "','AAA111','CODE128','SUPPLIER_ASSIGNED',true)"));
        assertEquals("23514", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin) VALUES ('" + entity + "','" + v2 + "','4006381333','EAN13','EXTERNAL_MANUFACTURER')"));
        assertEquals("23514", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin) VALUES ('" + entity + "','" + v2 + "','4006381333931','EAN13','INTERNAL_GENERATED')"));
        assertEquals("23514", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin) VALUES ('" + entity + "','" + v2 + "','HAS SPACE','CODE128','SUPPLIER_ASSIGNED')"));
        assertEquals("23514", rejected("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin,pack_quantity) VALUES ('" + entity + "','" + v2 + "','PK-1','CODE128','SUPPLIER_ASSIGNED',0)"));
        run("INSERT INTO barcode(entity_id,variant_id,code,symbology,origin,pack_quantity) VALUES ('" + entity + "','" + v2 + "','SIXPACK-1','CODE128','SUPPLIER_ASSIGNED',6)");
    }
    @Test void internal_barcode_sequence_never_repeats() throws Exception {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) assertTrue(seen.add(q("SELECT nextval('internal_barcode_seq')")));
    }
    @Test void variants_cannot_cross_entities_and_skus_are_unique_per_entity() throws Exception {
        UUID other = UUID.fromString(q("INSERT INTO org_entity(name) VALUES ('Other Co') RETURNING id"));
        UUID p = newProduct();
        assertEquals("23503", rejected("INSERT INTO product_variant(entity_id,product_id,sku) VALUES ('" + other + "','" + p + "','X-CROSS')"));
        String sku = "UNQ-" + System.nanoTime();
        newVariant(p, sku);
        assertEquals("23505", rejected("INSERT INTO product_variant(entity_id,product_id,sku) VALUES ('" + entity + "','" + p + "','" + sku.toLowerCase() + "')"));
        UUID p2 = UUID.fromString(q("INSERT INTO product(entity_id,name) VALUES ('" + other + "','Other P') RETURNING id"));
        run("INSERT INTO product_variant(entity_id,product_id,sku) VALUES ('" + other + "','" + p2 + "','" + sku + "')");
    }
    @Test void only_one_default_variant_per_product() throws Exception {
        UUID p = newProduct();
        run("INSERT INTO product_variant(entity_id,product_id,sku,is_default) VALUES ('" + entity + "','" + p + "','D1-" + System.nanoTime() + "',true)");
        assertEquals("23505", rejected("INSERT INTO product_variant(entity_id,product_id,sku,is_default) VALUES ('" + entity + "','" + p + "','D2-" + System.nanoTime() + "',true)"));
    }
    @Test void category_cycles_and_cross_entity_parents_rejected() throws Exception {
        UUID other = UUID.fromString(q("INSERT INTO org_entity(name) VALUES ('Cat Other') RETURNING id"));
        UUID a = UUID.fromString(q("INSERT INTO category(entity_id,name) VALUES ('" + entity + "','A" + System.nanoTime() + "') RETURNING id"));
        UUID b = UUID.fromString(q("INSERT INTO category(entity_id,parent_id,name) VALUES ('" + entity + "','" + a + "','B') RETURNING id"));
        UUID cc = UUID.fromString(q("INSERT INTO category(entity_id,parent_id,name) VALUES ('" + entity + "','" + b + "','C') RETURNING id"));
        assertEquals("23514", rejected("UPDATE category SET parent_id='" + cc + "' WHERE id='" + a + "'"));
        assertEquals("23514", rejected("UPDATE category SET parent_id=id WHERE id='" + a + "'"));
        assertEquals("23514", rejected("INSERT INTO category(entity_id,parent_id,name) VALUES ('" + other + "','" + a + "','X')"));
        assertEquals("23505", rejected("INSERT INTO category(entity_id,parent_id,name) VALUES ('" + entity + "','" + a + "','b')"));
        assertEquals("23505", rejected("INSERT INTO category(entity_id,name) VALUES ('" + entity + "',(SELECT name FROM category WHERE id='" + a + "'))"));
    }
    @Test void unit_conversion_rejects_cross_dimension_and_nonpositive() {
        assertEquals("23514", rejected("INSERT INTO uom_conversion(from_uom,to_uom,factor) VALUES ('KG','ML',1)"));
        assertEquals("23514", rejected("INSERT INTO uom_conversion(from_uom,to_uom,factor) VALUES ('PCS','BOX',0)"));
        assertEquals("23514", rejected("INSERT INTO uom_conversion(from_uom,to_uom,factor) VALUES ('PCS','PCS',1)"));
    }
    @Test void money_columns_reject_negatives() throws Exception {
        UUID p = newProduct();
        assertEquals("23514", rejected("INSERT INTO product_variant(entity_id,product_id,sku,standard_mrp) VALUES ('" + entity + "','" + p + "','NEG-" + System.nanoTime() + "',-1)"));
    }
    @Test void demo_data_applies_validates_and_is_idempotent() throws Exception {
        String sql = Files.readString(DEMO.resolve("R__demo_abhis_corner.sql"));
        String countSql = "SELECT count(*) FROM product_variant v JOIN product p ON p.id=v.product_id JOIN org_entity e ON e.id=p.entity_id WHERE e.name='Abhis Corner (DEMO)'";
        String bcSql = "SELECT count(*) FROM barcode b JOIN org_entity e ON e.id=b.entity_id WHERE e.name='Abhis Corner (DEMO)'";
        run(sql);
        String variants = q(countSql), barcodes = q(bcSql);
        run(sql);
        assertEquals(variants, q(countSql)); assertEquals(barcodes, q(bcSql));
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT code FROM barcode WHERE origin='INTERNAL_GENERATED' AND code ~ '^2'")) {
            int n = 0;
            while (r.next()) { assertTrue(Gtin.hasValidLengthAndCheckDigit(r.getString(1)), "invalid check digit: " + r.getString(1)); n++; }
            assertTrue(n >= 13);
        }
        assertEquals("DISCONTINUED", q("SELECT lifecycle_state FROM product WHERE name='Old Season Notebook A5'"));
        assertEquals("SERIAL", q("SELECT tracking_mode FROM product WHERE name='Bluetooth Earbuds'"));
        assertTrue(Long.parseLong(q("SELECT nextval('internal_barcode_seq')")) > Long.parseLong(barcodes));
        assertEquals("0", q("SELECT count(*) FROM tax_rule WHERE source_reference NOT LIKE 'DEMO SAMPLE%' AND tax_class_id IN (SELECT id FROM tax_class WHERE code LIKE 'DEMO_%')"));
    }
}
