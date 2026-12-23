package com.abhis.retail.comms;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Message outbox. Rules enforced before anything is queued:
 *  - marketing messages need the customer's recorded consent;
 *  - marketing SMS also needs retail.comms.dlt-registered=true (India requires registered sender/templates for commercial SMS; this system cannot verify registration, so it is an explicit switch);
 *  - a customer with no phone/email for the channel is suppressed, not guessed.
 * Delivery goes through MessageGateway. With no live provider configured, messages end as SANDBOX_ACCEPTED, which is deliberately not "SENT".
 */
@Service
public class CommsService {
    public record SendIn(@NotNull UUID customerId, @NotBlank String channel, @NotBlank String purpose, @Size(max = 200) String subject, @NotBlank @Size(max = 1000) String body, String dedupeKey) {}
    public record MessageOut(UUID id, UUID customerId, String channel, String purpose, String toAddress, String status, String reason, String provider, Instant createdAt) {}
    public record DispatchOut(int handled, int accepted, int failed) {}

    private static final int MAX_ATTEMPTS = 5;
    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit; private final MessageGateway gateway; private final boolean dltRegistered;
    public CommsService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, MessageGateway gateway, @Value("${retail.comms.dlt-registered:false}") boolean dltRegistered) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.gateway = gateway; this.dltRegistered = dltRegistered;
    }

    @Transactional
    public MessageOut enqueue(SendIn in) {
        access.requireAnywhere("comms.send");
        if (!List.of("SMS", "WHATSAPP", "EMAIL").contains(in.channel())) throw new Errors.Invalid("Channel must be SMS, WHATSAPP or EMAIL.");
        if (!List.of("TRANSACTIONAL", "MARKETING").contains(in.purpose())) throw new Errors.Invalid("Purpose must be TRANSACTIONAL or MARKETING.");
        UUID e = entity.currentEntityId();
        var c = jdbc.sql("SELECT phone, email::text, marketing_consent FROM customer WHERE id = :c AND entity_id = :e AND is_active").param("c", in.customerId()).param("e", e)
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getBoolean(3)}).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
        String to = in.channel().equals("EMAIL") ? (String) c[1] : (String) c[0];
        String suppress = null;
        if (in.purpose().equals("MARKETING") && !(Boolean) c[2]) suppress = "NO_MARKETING_CONSENT";
        else if (in.purpose().equals("MARKETING") && in.channel().equals("SMS") && !dltRegistered) suppress = "DLT_NOT_CONFIRMED";
        else if (to == null || to.isBlank()) suppress = "NO_ADDRESS";
        if (in.dedupeKey() != null) {
            var dup = jdbc.sql("SELECT id FROM message_outbox WHERE entity_id = :e AND dedupe_key = :k").param("e", e).param("k", in.dedupeKey()).query(UUID.class).optional();
            if (dup.isPresent()) return get(dup.get());
        }
        UUID id = jdbc.sql("""
                INSERT INTO message_outbox(entity_id, customer_id, channel, purpose, to_address, subject, body, status, reason, dedupe_key, created_by, handled_at)
                VALUES (:e,:c,:ch,:p,:to,:s,:b,:st,:r,:k,:u, CASE WHEN :st = 'SUPPRESSED' THEN now() END) RETURNING id""")
                .param("e", e).param("c", in.customerId()).param("ch", in.channel()).param("p", in.purpose()).param("to", to).param("s", in.subject() == null ? "" : in.subject()).param("b", in.body().trim())
                .param("st", suppress == null ? "QUEUED" : "SUPPRESSED").param("r", suppress).param("k", in.dedupeKey()).param("u", access.currentUserId()).query(UUID.class).single();
        audit.record(suppress == null ? "MESSAGE_QUEUED" : "MESSAGE_SUPPRESSED", "message_outbox", id.toString(), null, Map.of("channel", in.channel(), "purpose", in.purpose()));
        return get(id);
    }

    /** System-originated (reports); the caller has already been authorised. */
    @Transactional
    public void enqueueEmail(UUID entityId, String to, String subject, String body, String dedupeKey) {
        jdbc.sql("INSERT INTO message_outbox(entity_id, channel, purpose, to_address, subject, body, dedupe_key) VALUES (:e,'EMAIL','TRANSACTIONAL',:t,:s,:b,:k) ON CONFLICT DO NOTHING")
                .param("e", entityId).param("t", to).param("s", subject).param("b", body).param("k", dedupeKey).update();
    }

    @Scheduled(fixedDelayString = "${retail.comms.dispatch-interval-ms:15000}", initialDelayString = "${retail.comms.dispatch-initial-delay-ms:20000}")
    public void tick() {
        try { dispatchBatch(); } catch (RuntimeException ex) { org.slf4j.LoggerFactory.getLogger(CommsService.class).warn("Outbox dispatch failed: {}", ex.toString()); }
    }

    /** Manual run for operators and tests. */
    public DispatchOut dispatchNow() { access.requireGlobal("comms.manage"); return dispatchBatch(); }

    @Transactional
    DispatchOut dispatchBatch() {
        var due = jdbc.sql("SELECT id, channel, to_address, subject, body, attempts FROM message_outbox WHERE status = 'QUEUED' AND available_at <= now() ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED")
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6)}).list();
        int ok = 0, bad = 0;
        for (Object[] m : due) {
            MessageGateway.Outcome o;
            try { o = gateway.send((String) m[1], (String) m[2], (String) m[3], (String) m[4]); } catch (RuntimeException ex) { o = new MessageGateway.Outcome(false, ex.getMessage()); }
            int attempts = (Integer) m[5] + 1;
            if (o.accepted()) {
                jdbc.sql("UPDATE message_outbox SET status = :s, provider = :p, attempts = :a, handled_at = now() WHERE id = :i").param("s", gateway.isLive() ? "SENT" : "SANDBOX_ACCEPTED").param("p", gateway.name()).param("a", attempts).param("i", m[0]).update(); ok++;
            } else if (attempts >= MAX_ATTEMPTS) {
                jdbc.sql("UPDATE message_outbox SET status = 'FAILED', reason = :r, provider = :p, attempts = :a, handled_at = now() WHERE id = :i").param("r", o.error()).param("p", gateway.name()).param("a", attempts).param("i", m[0]).update(); bad++;
            } else {   // exponential back-off: 1, 2, 4, 8 minutes
                jdbc.sql("UPDATE message_outbox SET attempts = :a, reason = :r, available_at = now() + make_interval(mins => :m) WHERE id = :i").param("a", attempts).param("r", o.error()).param("m", 1 << (attempts - 1)).param("i", m[0]).update();
            }
        }
        return new DispatchOut(due.size(), ok, bad);
    }

    public MessageOut get(UUID id) {
        access.requireAnywhere("comms.read");
        return jdbc.sql("SELECT id, customer_id, channel, purpose, to_address, status, reason, provider, created_at FROM message_outbox WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new MessageOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getTimestamp(9).toInstant())).optional()
                .orElseThrow(() -> new Errors.NotFound("Message not found."));
    }

    public List<MessageOut> list(String status, int limit) {
        access.requireAnywhere("comms.read");
        int lim = Math.max(1, Math.min(limit, 200));
        var ids = status == null || status.isBlank()
                ? jdbc.sql("SELECT id FROM message_outbox WHERE entity_id = :e ORDER BY created_at DESC LIMIT :l").param("e", entity.currentEntityId()).param("l", lim).query(UUID.class).list()
                : jdbc.sql("SELECT id FROM message_outbox WHERE entity_id = :e AND status = :s ORDER BY created_at DESC LIMIT :l").param("e", entity.currentEntityId()).param("s", status).param("l", lim).query(UUID.class).list();
        return ids.stream().map(this::get).toList();
    }

    public Map<String, Object> providerInfo() { return Map.of("provider", gateway.name(), "live", gateway.isLive(), "dltConfirmed", dltRegistered,
            "note", gateway.isLive() ? "Messages are delivered by the provider." : "SANDBOX: messages are recorded but never delivered to anyone."); }
}
