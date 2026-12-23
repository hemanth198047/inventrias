package com.abhis.retail.offline;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.sales.SaleService;
import com.abhis.retail.sales.SalesDtos.SaleIn;
import com.abhis.retail.sales.SalesDtos.SaleOut;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

/**
 * Receives sales rung up while the till had no connection. The device keeps a client-generated id per sale; every sale is processed on its own
 * through the normal sale rules, with that id as the idempotency key, so a retry (or a second device sending the same batch) can never bill twice.
 * What the server cannot honour (stock gone, shift closed, a price rule broken) is parked as an exception with the original payload for a manager. Nothing is dropped and no stock goes negative.
 * Known limitation: the sale is stamped and taxed on the date it is synced, not the date it was rung up.
 */
@Service
public class OfflineSyncService {
    public record Item(@NotBlank @Size(min = 8, max = 60) String clientSaleId, @NotNull @Valid SaleIn sale) {}
    public record SyncIn(@NotEmpty @Size(max = 100) @Valid List<Item> sales) {}
    public record ItemResult(String clientSaleId, String outcome, String invoiceNo, UUID saleId, String reason) {}
    public record SyncOut(List<ItemResult> results, int created, int duplicates, int parked) {}
    public record ExceptionOut(UUID id, String clientSaleId, String reason, String status, String resolution, Instant createdAt) {}
    public record ResolveIn(@NotBlank @Size(min = 3, max = 300) String resolution) {}

    private final SaleService sales; private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit; private final ObjectMapper mapper;
    public OfflineSyncService(SaleService sales, JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, ObjectMapper mapper) { this.sales = sales; this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.mapper = mapper; }

    /** Deliberately not @Transactional: each sale commits or fails alone. */
    public SyncOut sync(SyncIn in) {
        access.requireAnywhere("sale.create");
        Set<String> ids = new HashSet<>();
        for (Item i : in.sales()) if (!ids.add(i.clientSaleId())) throw new Errors.Invalid("The same clientSaleId appears twice in one batch.");
        List<ItemResult> out = new ArrayList<>(); int created = 0, dup = 0, parked = 0;
        for (Item i : in.sales()) {
            String key = "offline:" + i.clientSaleId();
            var prior = jdbc.sql("SELECT reason FROM offline_sale_exception WHERE entity_id = :e AND client_sale_id = :c AND status = 'OPEN'").param("e", entity.currentEntityId()).param("c", i.clientSaleId()).query(String.class).optional();
            if (prior.isPresent()) { out.add(new ItemResult(i.clientSaleId(), "PARKED", null, null, prior.get())); parked++; continue; }
            try {
                SaleIn s = i.sale();
                SaleOut r = sales.create(new SaleIn(s.shiftId(), s.customerId(), s.lines(), s.payments(), key.length() > 80 ? key.substring(0, 80) : key, s.notes()));
                boolean d = Boolean.TRUE.equals(r.duplicate());
                out.add(new ItemResult(i.clientSaleId(), d ? "DUPLICATE" : "CREATED", r.invoiceNo(), r.id(), null));
                if (d) dup++; else created++;
            } catch (RuntimeException ex) {
                if (ex instanceof org.springframework.security.access.AccessDeniedException) throw ex;   // a permission problem is the caller's, not a parked sale
                String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                park(i, reason);
                out.add(new ItemResult(i.clientSaleId(), "PARKED", null, null, reason)); parked++;
            }
        }
        return new SyncOut(out, created, dup, parked);
    }

    private void park(Item i, String reason) {
        String payload;
        try { payload = mapper.writeValueAsString(i.sale()); } catch (RuntimeException ex) { payload = "(unserialisable)"; }
        UUID loc = null;
        try { loc = jdbc.sql("SELECT location_id FROM till_shift WHERE id = :s").param("s", i.sale().shiftId()).query(UUID.class).optional().orElse(null); } catch (RuntimeException ignored) { }
        jdbc.sql("INSERT INTO offline_sale_exception(entity_id, client_sale_id, location_id, payload, reason, created_by) VALUES (:e,:c,:l,:p,:r,:u) ON CONFLICT (entity_id, client_sale_id) DO NOTHING")
                .param("e", entity.currentEntityId()).param("c", i.clientSaleId()).param("l", loc).param("p", payload).param("r", reason.length() > 500 ? reason.substring(0, 500) : reason).param("u", access.currentUserId()).update();
        audit.record("OFFLINE_SALE_PARKED", "offline_sale_exception", i.clientSaleId(), loc, Map.of("reason", reason));
    }

    public List<ExceptionOut> exceptions(String status) {
        access.requireAnywhere("offline.resolve");
        var q = status == null || status.isBlank()
                ? jdbc.sql("SELECT id, client_sale_id, reason, status, resolution, created_at FROM offline_sale_exception WHERE entity_id = :e ORDER BY created_at DESC LIMIT 200").param("e", entity.currentEntityId())
                : jdbc.sql("SELECT id, client_sale_id, reason, status, resolution, created_at FROM offline_sale_exception WHERE entity_id = :e AND status = :s ORDER BY created_at DESC LIMIT 200").param("e", entity.currentEntityId()).param("s", status);
        return q.query((rs, n) -> new ExceptionOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant())).list();
    }

    public String payload(UUID id) {
        access.requireAnywhere("offline.resolve");
        return jdbc.sql("SELECT payload FROM offline_sale_exception WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId()).query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Exception not found."));
    }

    @Transactional
    public ExceptionOut resolve(UUID id, ResolveIn in) {
        access.requireAnywhere("offline.resolve");
        int n = jdbc.sql("UPDATE offline_sale_exception SET status='RESOLVED', resolution=:r, resolved_by=:u, resolved_at=now() WHERE id=:i AND entity_id=:e AND status='OPEN'").param("r", in.resolution().trim()).param("u", access.currentUserId()).param("i", id).param("e", entity.currentEntityId()).update();
        if (n == 0) throw new Errors.Conflict("That exception does not exist or is already resolved.");
        audit.record("OFFLINE_SALE_RESOLVED", "offline_sale_exception", id.toString(), null, Map.of("resolution", in.resolution().trim()));
        return exceptions(null).stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
    }
}
