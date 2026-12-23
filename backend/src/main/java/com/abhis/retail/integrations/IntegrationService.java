package com.abhis.retail.integrations;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryDtos.ReserveIn;
import com.abhis.retail.inventory.InventoryService;
import jakarta.validation.constraints.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * Sales-channel integration, SANDBOX ONLY. What this build does and does not do:
 *  - receives signed order webhooks (HMAC-SHA256 over "timestamp.body", 5 minute window, event id for idempotency) and records them as channel orders;
 *  - never reserves or sells stock on its own: a person with channel.order.decide accepts an order, which reserves stock under their authority;
 *  - records the stock quantities it WOULD publish (stock_push_log, status SANDBOX_RECORDED); nothing is ever sent to a marketplace.
 */
@Service
public class IntegrationService {
    private static final Logger log = LoggerFactory.getLogger(IntegrationService.class);
    private static final int MAX_BODY = 256 * 1024;
    private static final long WINDOW_SECONDS = 300;

    public record ConnectionIn(@NotBlank String code, @NotBlank String kind, @NotBlank String provider, @NotNull UUID locationId, @NotBlank String secretEnv) {}
    public record ConnectionOut(UUID id, String code, String kind, String provider, String mode, UUID locationId, String secretEnv, boolean secretConfigured, boolean active, String notice) {}
    public record OrderLineOut(UUID id, String sku, BigDecimal quantity, BigDecimal unitPrice, UUID variantId, UUID reservationId) {}
    public record OrderOut(UUID id, UUID connectionId, String externalId, String status, String customerName, String note, Instant receivedAt, List<OrderLineOut> lines) {}
    public record PushRow(UUID variantId, String sku, BigDecimal quantity, String status) {}
    public record WebhookResult(String outcome, UUID orderId) {}
    public static final String SANDBOX_NOTICE = "SANDBOX: no live marketplace is connected; nothing here reaches or changes a real channel.";

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit; private final InventoryService inventory; private final Environment env; private final ObjectMapper mapper;
    public IntegrationService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, InventoryService inventory, Environment env, ObjectMapper mapper) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.inventory = inventory; this.env = env; this.mapper = mapper;
    }

    @Transactional
    public ConnectionOut create(ConnectionIn in) {
        access.requireGlobal("integration.manage");
        if (!List.of("MARKETPLACE", "ECOMMERCE").contains(in.kind())) throw new Errors.Invalid("Kind must be MARKETPLACE or ECOMMERCE.");
        UUID id = jdbc.sql("INSERT INTO integration_connection(entity_id, code, kind, provider, location_id, secret_env) VALUES (:e,:c,:k,:p,:l,:s) RETURNING id")
                .param("e", entity.currentEntityId()).param("c", in.code()).param("k", in.kind()).param("p", in.provider().trim()).param("l", in.locationId()).param("s", in.secretEnv()).query(UUID.class).single();
        audit.record("INTEGRATION_CREATED", "integration_connection", id.toString(), in.locationId(), Map.of("code", in.code(), "mode", "SANDBOX"));
        return connection(id);
    }

    public ConnectionOut connection(UUID id) {
        access.requireAnywhere("integration.read");
        return jdbc.sql("SELECT id, code, kind, provider, mode, location_id, secret_env, is_active FROM integration_connection WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new ConnectionOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), secret(rs.getString(7)) != null, rs.getBoolean(8), SANDBOX_NOTICE))
                .optional().orElseThrow(() -> new Errors.NotFound("Connection not found."));
    }
    public List<ConnectionOut> connections() {
        access.requireAnywhere("integration.read");
        return jdbc.sql("SELECT id FROM integration_connection WHERE entity_id = :e ORDER BY code").param("e", entity.currentEntityId()).query(UUID.class).list().stream().map(this::connection).toList();
    }
    private String secret(String envName) { String v = env.getProperty(envName); return v == null || v.length() < 16 ? null : v; }

    // ---- webhook (unauthenticated endpoint; the signature is the authentication) ----
    @Transactional
    public WebhookResult receive(String code, String eventId, String timestamp, String signature, String rawBody) {
        UUID e = entity.currentEntityId();
        var c = jdbc.sql("SELECT id, location_id, secret_env FROM integration_connection WHERE entity_id = :e AND code = :c AND is_active").param("e", e).param("c", code)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)}).optional();
        if (c.isEmpty()) throw new Errors.Unauthorized();
        UUID connId = (UUID) c.get()[0]; String secret = secret((String) c.get()[2]);
        if (secret == null) { log.warn("Webhook for '{}' refused: secret {} is not configured (or shorter than 16 characters)", code, c.get()[2]); throw new Errors.Unauthorized(); }
        if (rawBody == null || rawBody.length() > MAX_BODY || eventId == null || eventId.isBlank() || eventId.length() > 100 || timestamp == null || signature == null) throw new Errors.Unauthorized();
        long ts; try { ts = Long.parseLong(timestamp.trim()); } catch (NumberFormatException ex) { throw new Errors.Unauthorized(); }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > WINDOW_SECONDS) throw new Errors.Unauthorized();
        if (!MessageDigest.isEqual(hmac(secret, eventId + "." + timestamp.trim() + "." + rawBody).getBytes(StandardCharsets.US_ASCII), signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) throw new Errors.Unauthorized();

        int fresh = jdbc.sql("INSERT INTO webhook_event(connection_id, event_id, outcome) VALUES (:c,:ev,'ORDER_RECORDED') ON CONFLICT (connection_id, event_id) DO NOTHING").param("c", connId).param("ev", eventId).update();
        if (fresh == 0) return new WebhookResult("DUPLICATE_IGNORED", jdbc.sql("SELECT id FROM channel_order WHERE connection_id = :c AND external_id = :x").param("c", connId).param("x", eventId).query(UUID.class).optional().orElse(null));
        JsonNode j;
        try { j = mapper.readTree(rawBody); } catch (RuntimeException ex) { throw new Errors.Invalid("The webhook body is not valid JSON."); }
        String ext = text(j, "orderId");
        if (ext == null || ext.length() > 100 || !j.has("lines") || !j.get("lines").isArray() || j.get("lines").isEmpty() || j.get("lines").size() > 200) throw new Errors.Invalid("The webhook needs an orderId and 1 to 200 lines.");
        var existing = jdbc.sql("SELECT id FROM channel_order WHERE connection_id = :c AND external_id = :x").param("c", connId).param("x", ext).query(UUID.class).optional();
        if (existing.isPresent()) { jdbc.sql("UPDATE webhook_event SET outcome='DUPLICATE_IGNORED', detail='same order id under a new event id' WHERE connection_id=:c AND event_id=:ev").param("c", connId).param("ev", eventId).update(); return new WebhookResult("DUPLICATE_IGNORED", existing.get()); }
        UUID orderId = jdbc.sql("INSERT INTO channel_order(entity_id, connection_id, external_id, customer_name) VALUES (:e,:c,:x,:n) RETURNING id").param("e", e).param("c", connId).param("x", ext).param("n", cut(text(j, "customerName"), 200)).query(UUID.class).single();
        boolean unmapped = false;
        for (JsonNode l : j.get("lines")) {
            String sku = text(l, "sku"); BigDecimal qty = dec(l, "quantity"), price = dec(l, "unitPrice");
            if (sku == null || qty == null || qty.signum() <= 0 || qty.scale() > 3 || (price != null && (price.signum() < 0 || price.scale() > 2))) throw new Errors.Invalid("Every line needs a sku, a positive quantity (3 decimals at most) and a valid price.");
            UUID variant = jdbc.sql("SELECT id FROM product_variant WHERE entity_id = :e AND sku = :s").param("e", e).param("s", sku).query(UUID.class).optional().orElse(null);
            if (variant == null) unmapped = true;
            jdbc.sql("INSERT INTO channel_order_line(order_id, sku, quantity, unit_price, variant_id) VALUES (:o,:s,:q,:p,:v)").param("o", orderId).param("s", cut(sku, 60)).param("q", qty).param("p", price).param("v", variant).update();
        }
        if (unmapped) jdbc.sql("UPDATE channel_order SET status = 'NEEDS_ATTENTION', note = 'One or more SKUs are not in the catalogue.' WHERE id = :o").param("o", orderId).update();
        audit.record("CHANNEL_ORDER_RECEIVED", "channel_order", orderId.toString(), (UUID) c.get()[1], Map.of("external", ext, "needsAttention", unmapped));
        return new WebhookResult("ORDER_RECORDED", orderId);
    }

    private static String text(JsonNode n, String f) { return n.hasNonNull(f) && n.get(f).isString() ? n.get(f).asString().trim() : null; }
    private static BigDecimal dec(JsonNode n, String f) { if (!n.hasNonNull(f)) return null; try { return new BigDecimal(n.get(f).asString()); } catch (RuntimeException ex) { return null; } }
    private static String cut(String s, int n) { return s == null ? null : (s.length() > n ? s.substring(0, n) : s); }
    static String hmac(String secret, String data) {
        try { Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256")); return HexFormat.of().formatHex(m.doFinal(data.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    // ---- people decide ----
    public List<OrderOut> orders(String status) {
        access.requireAnywhere("integration.read");
        var ids = (status == null || status.isBlank()
                ? jdbc.sql("SELECT id FROM channel_order WHERE entity_id = :e ORDER BY received_at DESC LIMIT 100").param("e", entity.currentEntityId())
                : jdbc.sql("SELECT id FROM channel_order WHERE entity_id = :e AND status = :s ORDER BY received_at DESC LIMIT 100").param("e", entity.currentEntityId()).param("s", status)).query(UUID.class).list();
        return ids.stream().map(this::order).toList();
    }
    public OrderOut order(UUID id) {
        access.requireAnywhere("integration.read");
        var h = jdbc.sql("SELECT connection_id, external_id, status, customer_name, note, received_at FROM channel_order WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant()}).optional().orElseThrow(() -> new Errors.NotFound("Order not found."));
        var lines = jdbc.sql("SELECT id, sku, quantity, unit_price, variant_id, reservation_id FROM channel_order_line WHERE order_id = :o ORDER BY sku").param("o", id)
                .query((rs, n) -> new OrderLineOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class))).list();
        return new OrderOut(id, (UUID) h[0], (String) h[1], (String) h[2], (String) h[3], (String) h[4], (Instant) h[5], lines);
    }

    /** Reserves every line from the connection's location, all or nothing. Reservation expires after two days unless someone fulfils the order. */
    @Transactional
    public OrderOut accept(UUID id) {
        var o = jdbc.sql("SELECT o.status, c.location_id FROM channel_order o JOIN integration_connection c ON c.id = o.connection_id WHERE o.id = :i AND o.entity_id = :e FOR UPDATE OF o").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Order not found."));
        UUID loc = (UUID) o[1];
        access.requireAt("channel.order.decide", loc);
        if (o[0].equals("NEEDS_ATTENTION")) throw new Errors.Conflict("Some SKUs on this order are not in the catalogue; fix the catalogue or reject the order.");
        if (!o[0].equals("RECEIVED")) throw new Errors.Conflict("This order was already decided.");
        var lines = jdbc.sql("SELECT id, variant_id, quantity FROM channel_order_line WHERE order_id = :o").param("o", id).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3)}).list();
        for (Object[] l : lines) {
            var r = inventory.reserve(new ReserveIn(loc, (UUID) l[1], null, (BigDecimal) l[2], "CHANNEL_ORDER", id.toString(), 60 * 48));   // a shortage throws Conflict and rolls back every earlier reservation
            jdbc.sql("UPDATE channel_order_line SET reservation_id = :r WHERE id = :l").param("r", r.id()).param("l", l[0]).update();
        }
        jdbc.sql("UPDATE channel_order SET status='ACCEPTED', decided_by=:u, decided_at=now() WHERE id=:o").param("u", access.currentUserId()).param("o", id).update();
        audit.record("CHANNEL_ORDER_ACCEPTED", "channel_order", id.toString(), loc, Map.of());
        return order(id);
    }

    @Transactional
    public OrderOut reject(UUID id, String reason) {
        var o = jdbc.sql("SELECT o.status, c.location_id FROM channel_order o JOIN integration_connection c ON c.id = o.connection_id WHERE o.id = :i AND o.entity_id = :e FOR UPDATE OF o").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Order not found."));
        access.requireAt("channel.order.decide", (UUID) o[1]);
        if (!(o[0].equals("RECEIVED") || o[0].equals("NEEDS_ATTENTION"))) throw new Errors.Conflict("This order was already decided.");
        if (reason == null || reason.trim().length() < 3) throw new Errors.Invalid("Give a reason for rejecting the order.");
        jdbc.sql("UPDATE channel_order SET status='REJECTED', note=:n, decided_by=:u, decided_at=now() WHERE id=:o").param("n", reason.trim()).param("u", access.currentUserId()).param("o", id).update();
        audit.record("CHANNEL_ORDER_REJECTED", "channel_order", id.toString(), (UUID) o[1], Map.of("reason", reason.trim()));
        return order(id);
    }

    /** Records what would be published. Never contacts a channel. */
    @Transactional
    public List<PushRow> recordStockPush(UUID connectionId) {
        var c = jdbc.sql("SELECT location_id FROM integration_connection WHERE id = :i AND entity_id = :e").param("i", connectionId).param("e", entity.currentEntityId()).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Connection not found."));
        access.requireAt("integration.manage", c);
        var rows = jdbc.sql("""
                SELECT v.id, v.sku::text, greatest(coalesce(sum(b.on_hand - b.reserved),0),0) FROM product_variant v JOIN product p ON p.id = v.product_id LEFT JOIN stock_balance b ON b.variant_id = v.id AND b.location_id = :l
                WHERE v.entity_id = :e AND p.item_type = 'STOCKED' AND p.lifecycle_state = 'ACTIVE' GROUP BY v.id, v.sku ORDER BY v.sku LIMIT 1000""").param("l", c).param("e", entity.currentEntityId())
                .query((rs, n) -> new PushRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), "SANDBOX_RECORDED")).list();
        for (PushRow r : rows) jdbc.sql("INSERT INTO stock_push_log(connection_id, variant_id, sku, quantity, status) VALUES (:c,:v,:s,:q,'SANDBOX_RECORDED')").param("c", connectionId).param("v", r.variantId()).param("s", r.sku()).param("q", r.quantity()).update();
        audit.record("STOCK_PUSH_RECORDED_SANDBOX", "integration_connection", connectionId.toString(), c, Map.of("rows", rows.size()));
        return rows;
    }
}
