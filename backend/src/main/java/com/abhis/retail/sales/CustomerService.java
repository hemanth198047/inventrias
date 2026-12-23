package com.abhis.retail.sales;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.sales.SalesDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
public class CustomerService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public CustomerService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) { this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; }

    private static final String SEL = """
            SELECT c.id, c.name, c.phone, c.email::text AS email, c.gstin, c.state_code, c.address, c.credit_limit, c.marketing_consent, c.is_active, c.version,
              coalesce((SELECT sum(jl.debit - jl.credit) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_id = c.id AND jl.party_type = 'CUSTOMER' AND a.code = '1100'), 0) AS dues,
              coalesce((SELECT sum(jl.credit - jl.debit) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_id = c.id AND jl.party_type = 'CUSTOMER' AND a.code = '2200'), 0) AS credit
            FROM customer c""";
    private static CustomerOut map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CustomerOut(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("phone"), rs.getString("email"), rs.getString("gstin"), rs.getString("state_code"), rs.getString("address"),
                rs.getBigDecimal("credit_limit"), rs.getBoolean("marketing_consent"), rs.getBoolean("is_active"), rs.getBigDecimal("dues"), rs.getBigDecimal("credit"), rs.getInt("version"));
    }

    public Page<CustomerOut> search(String q, int limit, int offset) {
        access.requireAnywhere("customer.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        String w = " WHERE c.entity_id = :e" + (q == null || q.isBlank() ? "" : " AND (c.name ILIKE :l ESCAPE '\\' OR c.phone LIKE :p ESCAPE '\\')");
        var a = jdbc.sql("SELECT count(*) FROM customer c" + w).param("e", entity.currentEntityId());
        var b = jdbc.sql(SEL + w + " ORDER BY lower(c.name), c.id LIMIT :lim OFFSET :off").param("e", entity.currentEntityId()).param("lim", lim).param("off", off);
        if (q != null && !q.isBlank()) { String esc = q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"); a = a.param("l", "%" + esc + "%").param("p", "%" + esc + "%"); b = b.param("l", "%" + esc + "%").param("p", "%" + esc + "%"); }
        return new Page<>(b.query((rs, n) -> map(rs)).list(), a.query(Long.class).single(), lim, off);
    }
    public CustomerOut get(UUID id) {
        access.requireAnywhere("customer.read");
        return jdbc.sql(SEL + " WHERE c.id = :id AND c.entity_id = :e").param("id", id).param("e", entity.currentEntityId()).query((rs, n) -> map(rs)).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
    }

    @Transactional
    public CustomerOut create(CustomerIn in) {
        access.requireAnywhere("customer.manage");
        validate(in);
        // Only an all-location grant can set a credit limit: it is a financial control.
        BigDecimal limit = in.creditLimit() == null ? BigDecimal.ZERO : in.creditLimit();
        if (limit.signum() != 0) access.requireGlobal("customer.manage");
        boolean consent = Boolean.TRUE.equals(in.marketingConsent());
        UUID id = jdbc.sql("INSERT INTO customer(entity_id, name, phone, email, gstin, state_code, address, credit_limit, marketing_consent, consent_recorded_at) VALUES (:e,:n,:p,:em,:g,:s,:a,:cl,:mc, CASE WHEN :mc THEN now() END) RETURNING id")
                .param("e", entity.currentEntityId()).param("n", in.name().trim()).param("p", blank(in.phone())).param("em", blank(in.email())).param("g", blank(in.gstin())).param("s", blank(in.stateCode())).param("a", in.address()).param("cl", limit).param("mc", consent)
                .query(UUID.class).single();
        audit.record("CUSTOMER_CREATED", "customer", id.toString(), null, Map.of("consent", consent));
        return get(id);
    }

    @Transactional
    public CustomerOut update(UUID id, CustomerIn in) {
        access.requireAnywhere("customer.manage");
        validate(in);
        if (in.version() == null) throw new Errors.Invalid("Version is required to update.");
        CustomerOut cur = get(id);
        BigDecimal limit = in.creditLimit() == null ? cur.creditLimit() : in.creditLimit();
        if (limit.compareTo(cur.creditLimit()) != 0) access.requireGlobal("customer.manage");
        boolean consent = Boolean.TRUE.equals(in.marketingConsent());
        int rows = jdbc.sql("UPDATE customer SET name=:n, phone=:p, email=:em, gstin=:g, state_code=:s, address=:a, credit_limit=:cl, marketing_consent=:mc, consent_recorded_at = CASE WHEN :mc AND NOT marketing_consent THEN now() WHEN NOT :mc THEN NULL ELSE consent_recorded_at END WHERE id=:id AND entity_id=:e AND version=:v")
                .param("n", in.name().trim()).param("p", blank(in.phone())).param("em", blank(in.email())).param("g", blank(in.gstin())).param("s", blank(in.stateCode())).param("a", in.address()).param("cl", limit).param("mc", consent)
                .param("id", id).param("e", entity.currentEntityId()).param("v", in.version()).update();
        if (rows == 0) throw new Errors.Conflict("This customer was changed by someone else. Reload and try again.");
        audit.record("CUSTOMER_UPDATED", "customer", id.toString(), null, Map.of("consent", consent));
        return get(id);
    }

    private static void validate(CustomerIn in) {
        if (in.gstin() != null && !in.gstin().isBlank() && in.stateCode() != null && !in.gstin().substring(0, 2).equals(in.stateCode())) throw new Errors.Invalid("The GSTIN's first two digits must match the state.");
        if (in.creditLimit() != null && (in.creditLimit().signum() < 0 || in.creditLimit().stripTrailingZeros().scale() > 2)) throw new Errors.Invalid("Credit limit must be zero or more with at most 2 decimals.");
    }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
