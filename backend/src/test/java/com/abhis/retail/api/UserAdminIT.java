package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class UserAdminIT extends AbstractApiIT {
    static final String TEMP = "Temporary-Pass-4821", NEWPW = "Brand-New-Pass-9917";
    static String loc, cashierId;

    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    String createBody(String user, String pw, String roles) { return "{\"username\":\"" + user + "\",\"displayName\":\"" + user + "\",\"temporaryPassword\":\"" + pw + "\",\"roles\":" + roles + "}"; }

    @Test @Order(1) void ownerCreatesACashierAtOneLocation() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type) VALUES ('" + entity + "','UA-1','User admin 1','STORE')"); loc = q("SELECT id FROM location WHERE code='UA-1'");
        Client o = owner();
        var roles = o.get("/api/users/roles"); assertEquals(200, roles.statusCode()); assertTrue(roles.body().contains("\"code\":\"CASHIER\""));
        var r = o.post("/api/users", createBody("newcashier", TEMP, "[{\"roleCode\":\"CASHIER\",\"locationId\":\"" + loc + "\"}]"));
        assertEquals(201, r.statusCode(), r.body()); cashierId = json(r.body(), "id");
        var list = o.get("/api/users").body();
        assertTrue(list.contains("\"username\":\"newcashier\"") && list.contains("\"mustChangePassword\":true") && list.contains("\"locationCode\":\"UA-1\""), list);
        assertFalse(list.contains("password"), "no password material in the listing");
        assertEquals(409, o.post("/api/users", createBody("NewCashier", TEMP, "[]")).statusCode(), "usernames are case-insensitive");
        assertEquals(422, o.post("/api/users", createBody("weakone", "short", "[]")).statusCode());
        assertEquals(422, o.post("/api/users", createBody("badrole", TEMP, "[{\"roleCode\":\"NOPE\"}]")).statusCode());
        assertEquals(0, Integer.parseInt(q("SELECT count(*) FROM app_user WHERE username = 'badrole'")), "a failed create leaves nothing behind");
    }

    @Test @Order(2) void aTemporaryPasswordOpensNothingUntilItIsChanged() throws Exception {
        Client c = new Client(); assertEquals(200, c.login("newcashier", TEMP).statusCode());
        assertEquals(200, c.get("/api/auth/me").statusCode());
        var blocked = c.get("/api/locations"); assertEquals(403, blocked.statusCode()); assertTrue(blocked.body().contains("PASSWORD_CHANGE_REQUIRED"));
        assertEquals(403, c.post("/api/sales/shifts", "{}").statusCode());
        assertEquals(200, c.post("/api/auth/change-password", "{\"currentPassword\":\"" + TEMP + "\",\"newPassword\":\"" + NEWPW + "\"}").statusCode());
        Client again = new Client(); assertEquals(200, again.login("newcashier", NEWPW).statusCode());
        assertEquals(200, again.get("/api/locations").statusCode());
    }

    @Test @Order(3) void aCashierCannotManageUsers() throws Exception {
        Client c = new Client(); assertEquals(200, c.login("newcashier", NEWPW).statusCode());
        assertEquals(403, c.get("/api/users").statusCode());
        assertEquals(403, c.post("/api/users", createBody("sneaky", TEMP, "[]")).statusCode());
        assertEquals(403, c.post("/api/users/" + cashierId + "/roles", "{\"roleCode\":\"OWNER\"}").statusCode());
    }

    @Test @Order(4) void aManagerWithUserManagementCannotHandOutPermissionsTheyLack() throws Exception {
        x("INSERT INTO role(code, name, description) VALUES ('USER_ADMIN','User admin','Manages users only')");
        x("INSERT INTO role_permission(role_id, permission_code) SELECT id, p FROM role, unnest(ARRAY['user.read','user.manage','role.read']) p WHERE code='USER_ADMIN'");
        Client o = owner();
        assertEquals(201, o.post("/api/users", createBody("useradmin", TEMP, "[{\"roleCode\":\"USER_ADMIN\"}]")).statusCode());
        Client ua = new Client(); assertEquals(200, ua.login("useradmin", TEMP).statusCode());
        assertEquals(200, ua.post("/api/auth/change-password", "{\"currentPassword\":\"" + TEMP + "\",\"newPassword\":\"" + NEWPW + "\"}").statusCode());
        ua = new Client(); assertEquals(200, ua.login("useradmin", NEWPW).statusCode());
        assertEquals(201, ua.post("/api/users", createBody("helper", TEMP, "[]")).statusCode(), "can create users");
        var esc = ua.post("/api/users/" + cashierId + "/roles", "{\"roleCode\":\"OWNER\"}");
        assertEquals(403, esc.statusCode(), "must not be able to grant OWNER: " + esc.body());
        assertEquals(403, ua.post("/api/users/" + cashierId + "/roles", "{\"roleCode\":\"CASHIER\"}").statusCode(), "cashier role includes permissions the user admin lacks");
    }

    @Test @Order(5) void rolesCanBeAddedAndRemoved() throws Exception {
        Client o = owner();
        assertEquals(204, o.post("/api/users/" + cashierId + "/roles", "{\"roleCode\":\"CASHIER\"}").statusCode());
        assertEquals(409, o.post("/api/users/" + cashierId + "/roles", "{\"roleCode\":\"CASHIER\"}").statusCode(), "duplicate");
        String aid = q("SELECT a.id FROM user_role_assignment a JOIN role r ON r.id = a.role_id WHERE a.user_id = '" + cashierId + "' AND a.location_id IS NULL AND r.code='CASHIER'");
        assertEquals(204, o.send("DELETE", "/api/users/" + cashierId + "/roles/" + aid, null, true).statusCode());
        assertEquals(404, o.send("DELETE", "/api/users/" + cashierId + "/roles/" + UUID.randomUUID(), null, true).statusCode());
    }

    @Test @Order(6) void disablingSignsAnOpenSessionOutAtOnce() throws Exception {
        Client live = new Client(); assertEquals(200, live.login("newcashier", NEWPW).statusCode());
        assertEquals(200, live.get("/api/locations").statusCode());
        assertEquals(204, owner().post("/api/users/" + cashierId + "/status", "{\"status\":\"DISABLED\"}").statusCode());
        assertEquals(401, live.get("/api/locations").statusCode(), "the already-open session must stop working");
        assertEquals(401, new Client().login("newcashier", NEWPW).statusCode());
        assertEquals(204, owner().post("/api/users/" + cashierId + "/status", "{\"status\":\"ACTIVE\"}").statusCode());
        assertEquals(200, new Client().login("newcashier", NEWPW).statusCode());
    }

    @Test @Order(7) void resetEndsOldSessionsAndForcesAChange() throws Exception {
        Client stolen = new Client(); assertEquals(200, stolen.login("newcashier", NEWPW).statusCode());
        assertEquals(200, stolen.get("/api/locations").statusCode());
        Thread.sleep(20);
        assertEquals(204, owner().post("/api/users/" + cashierId + "/reset-password", "{\"temporaryPassword\":\"Another-Temp-Pass-3310\"}").statusCode());
        assertEquals(401, stolen.get("/api/locations").statusCode(), "a session begun before the reset is dead");
        assertEquals(401, new Client().login("newcashier", NEWPW).statusCode(), "old password no longer works");
        Client fresh = new Client(); assertEquals(200, fresh.login("newcashier", "Another-Temp-Pass-3310").statusCode());
        assertEquals(403, fresh.get("/api/locations").statusCode());
        assertEquals(422, owner().post("/api/users/" + cashierId + "/reset-password", "{\"temporaryPassword\":\"short\"}").statusCode());
    }

    @Test @Order(8) void unlockClearsALockout() throws Exception {
        for (int i = 0; i < 3; i++) new Client().login("newcashier", "wrong-password-xyz");
        assertEquals(401, new Client().login("newcashier", "Another-Temp-Pass-3310").statusCode(), "locked");
        assertEquals(204, owner().post("/api/users/" + cashierId + "/unlock", "{}").statusCode());
        assertEquals(200, new Client().login("newcashier", "Another-Temp-Pass-3310").statusCode());
    }

    @Test @Order(9) void theLastOwnerCannotBeRemovedAndNobodyDisablesThemselves() throws Exception {
        Client o = owner(); String ownerId = q("SELECT id FROM app_user WHERE username='owner'");
        assertEquals(422, o.post("/api/users/" + ownerId + "/status", "{\"status\":\"DISABLED\"}").statusCode(), "not yourself");
        String aid = q("SELECT a.id FROM user_role_assignment a JOIN role r ON r.id = a.role_id WHERE a.user_id = '" + ownerId + "' AND r.code='OWNER'");
        var r = o.send("DELETE", "/api/users/" + ownerId + "/roles/" + aid, null, true);
        assertEquals(409, r.statusCode(), r.body());
        assertEquals("1", q("SELECT count(*) FROM user_role_assignment WHERE id = '" + aid + "'"), "the owner role is still there (delete rolled back)");
        assertEquals(422, o.post("/api/users/" + ownerId + "/reset-password", "{\"temporaryPassword\":\"" + TEMP + "\"}").statusCode(), "own password goes through change-password");
    }

    @Test @Order(10) void everyChangeIsAudited() throws Exception {
        for (String a : new String[]{"USER_CREATED", "ROLE_ASSIGNED", "ROLE_REVOKED", "USER_DISABLED", "USER_ENABLED", "PASSWORD_RESET_BY_ADMIN", "USER_UNLOCKED"})
            assertTrue(Integer.parseInt(q("SELECT count(*) FROM audit_log WHERE action = '" + a + "'")) >= 1, a + " not audited");
    }
}
