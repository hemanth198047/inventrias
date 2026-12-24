package com.abhis.retail.org;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The business's own identity, printed on invoices. Only the format of the GSTIN and PAN is checked, and that they agree with each other and
 * with the state code. Whether the number is actually registered is NOT verified: that needs the GST portal, which this system does not call.
 */
@RestController
@RequestMapping("/api/entity")
public class EntityController {
    public record EntityDto(String name, String legalName, String pan, String gstin, String stateCode, int version) {}
    public record EntityRequest(@NotBlank @Size(max = 200) String name, @Size(max = 200) String legalName,
                                @Pattern(regexp = "[A-Z]{5}[0-9]{4}[A-Z]", message = "PAN must look like ABCDE1234F") String pan,
                                @Pattern(regexp = "[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]", message = "Not a valid GSTIN format") String gstin,
                                @Pattern(regexp = "[0-9]{2}", message = "Two-digit GST state code, for example 29") String stateCode, Integer version) {}

    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public EntityController(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) { this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; }

    @GetMapping
    public EntityDto get() { access.requireGlobal("settings.manage"); return read(); }

    @PutMapping @Transactional
    public EntityDto update(@Valid @RequestBody EntityRequest r) {
        access.requireGlobal("settings.manage");
        if (r.version() == null) throw new Errors.Invalid("version is required so two people cannot overwrite each other.");
        String gstin = blank(r.gstin()), pan = blank(r.pan()), state = blank(r.stateCode());
        if (gstin != null && pan != null && !gstin.substring(2, 12).equals(pan)) throw new Errors.Invalid("The PAN must match characters 3 to 12 of the GSTIN.");
        if (gstin != null && state != null && !gstin.substring(0, 2).equals(state)) throw new Errors.Invalid("The first two digits of the GSTIN are the state code and must match the state.");
        EntityDto before = read();
        int rows = jdbc.sql("UPDATE org_entity SET name = :n, legal_name = :ln, pan = :p, gstin = :g, state_code = :s WHERE id = :id AND version = :v")
                .param("n", r.name().trim()).param("ln", blank(r.legalName())).param("p", pan).param("g", gstin).param("s", state).param("id", entity.currentEntityId()).param("v", r.version()).update();
        if (rows == 0) throw new Errors.Conflict("Someone else changed the business details. Reload and try again.");
        EntityDto after = read();
        Map<String, Object> changed = new LinkedHashMap<>();
        if (!java.util.Objects.equals(before.name(), after.name())) changed.put("name", after.name());
        if (!java.util.Objects.equals(before.legalName(), after.legalName())) changed.put("legalName", String.valueOf(after.legalName()));
        if (!java.util.Objects.equals(before.pan(), after.pan())) changed.put("pan", String.valueOf(after.pan()));
        if (!java.util.Objects.equals(before.gstin(), after.gstin())) changed.put("gstin", String.valueOf(after.gstin()));
        if (!java.util.Objects.equals(before.stateCode(), after.stateCode())) changed.put("stateCode", String.valueOf(after.stateCode()));
        audit.record("ENTITY_UPDATED", "org_entity", entity.currentEntityId().toString(), null, changed);
        return after;
    }

    private EntityDto read() {
        return jdbc.sql("SELECT name, legal_name, pan, gstin, state_code::text, version FROM org_entity WHERE id = :id").param("id", entity.currentEntityId())
                .query((rs, n) -> new EntityDto(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6))).single();
    }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
