package com.abhis.retail.purchasing;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.purchasing.PurchasingDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class SupplierService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public SupplierService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) { this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; }

    private static SupplierOut map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new SupplierOut(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("gstin"), rs.getString("state_code"),
                rs.getString("contact_name"), rs.getString("phone"), rs.getString("email"), rs.getString("address"), rs.getInt("payment_terms_days"), rs.getBoolean("is_active"), rs.getInt("version"));
    }
    private static final String COLS = "SELECT id, code::text AS code, name, gstin, state_code, contact_name, phone, email::text AS email, address, payment_terms_days, is_active, version FROM supplier";

    public Page<SupplierOut> list(String q, boolean includeInactive, int limit, int offset) {
        access.requireAnywhere("supplier.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        String w = " WHERE entity_id = :e" + (includeInactive ? "" : " AND is_active") + (q == null || q.isBlank() ? "" : " AND (name ILIKE :l ESCAPE '\\' OR code::text ILIKE :l ESCAPE '\\' OR gstin = :x)");
        var st = jdbc.sql("SELECT count(*) FROM supplier" + w).param("e", entity.currentEntityId());
        var st2 = jdbc.sql(COLS + w + " ORDER BY lower(name), id LIMIT :lim OFFSET :off").param("e", entity.currentEntityId()).param("lim", lim).param("off", off);
        if (q != null && !q.isBlank()) { String like = "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            st = st.param("l", like).param("x", q.trim().toUpperCase(Locale.ROOT)); st2 = st2.param("l", like).param("x", q.trim().toUpperCase(Locale.ROOT)); }
        return new Page<>(st2.query((rs, n) -> map(rs)).list(), st.query(Long.class).single(), lim, off);
    }

    public SupplierOut get(UUID id) {
        access.requireAnywhere("supplier.read");
        return jdbc.sql(COLS + " WHERE id = :id AND entity_id = :e").param("id", id).param("e", entity.currentEntityId()).query((rs, n) -> map(rs)).optional()
                .orElseThrow(() -> new Errors.NotFound("Supplier not found."));
    }

    @Transactional
    public SupplierOut create(SupplierIn in) {
        access.requireGlobal("supplier.manage");
        validateGstin(in);
        UUID id = jdbc.sql("""
                INSERT INTO supplier(entity_id, code, name, gstin, state_code, contact_name, phone, email, address, payment_terms_days)
                VALUES (:e,:c,:n,:g,:s,:cn,:p,:em,:a,:t) RETURNING id""")
                .param("e", entity.currentEntityId()).param("c", in.code()).param("n", in.name().trim()).param("g", in.gstin()).param("s", in.stateCode())
                .param("cn", in.contactName()).param("p", in.phone()).param("em", in.email()).param("a", in.address()).param("t", in.paymentTermsDays() == null ? 0 : in.paymentTermsDays())
                .query(UUID.class).single();
        audit.record("SUPPLIER_CREATED", "supplier", id.toString(), null, Map.of("name", in.name().trim()));
        return get(id);
    }

    @Transactional
    public SupplierOut update(UUID id, SupplierIn in) {
        access.requireGlobal("supplier.manage");
        validateGstin(in);
        if (in.version() == null) throw new Errors.Invalid("Version is required to update.");
        int rows = jdbc.sql("""
                UPDATE supplier SET name=:n, gstin=:g, state_code=:s, contact_name=:cn, phone=:p, email=:em, address=:a, payment_terms_days=:t, version = version + 1
                WHERE id=:id AND entity_id=:e AND version=:v""")
                .param("n", in.name().trim()).param("g", in.gstin()).param("s", in.stateCode()).param("cn", in.contactName()).param("p", in.phone()).param("em", in.email())
                .param("a", in.address()).param("t", in.paymentTermsDays() == null ? 0 : in.paymentTermsDays()).param("id", id).param("e", entity.currentEntityId()).param("v", in.version()).update();
        if (rows == 0) { get(id); throw new Errors.Conflict("This supplier was changed by someone else. Reload and try again."); }
        audit.record("SUPPLIER_UPDATED", "supplier", id.toString(), null, Map.of("name", in.name().trim()));
        return get(id);
    }

    @Transactional
    public SupplierOut setActive(UUID id, boolean active) {
        access.requireGlobal("supplier.manage");
        if (jdbc.sql("UPDATE supplier SET is_active = :a, version = version + 1 WHERE id = :id AND entity_id = :e").param("a", active).param("id", id).param("e", entity.currentEntityId()).update() == 0)
            throw new Errors.NotFound("Supplier not found.");
        audit.record(active ? "SUPPLIER_ACTIVATED" : "SUPPLIER_DEACTIVATED", "supplier", id.toString(), null, Map.of());
        return get(id);
    }

    private static void validateGstin(SupplierIn in) {
        if (in.gstin() != null && !in.gstin().isBlank() && !in.gstin().substring(0, 2).equals(in.stateCode()))
            throw new Errors.Invalid("The first two digits of the GSTIN are the state code and must match the state.");
        // Format only. The GSTIN's own check character and live registration status are NOT verified here.
    }
}
