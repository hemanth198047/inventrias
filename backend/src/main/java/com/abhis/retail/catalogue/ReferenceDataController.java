package com.abhis.retail.catalogue;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.catalogue.CatalogueDtos.*;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Categories, brands, units and tax classes used by catalogue forms. */
@RestController
@RequestMapping("/api/catalogue")
public class ReferenceDataController {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public ReferenceDataController(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity;
    }

    @GetMapping("/categories")
    public List<CategoryOut> categories() {
        access.requireAnywhere("catalogue.read");
        return jdbc.sql("SELECT id, parent_id, name::text AS name, is_active FROM category WHERE entity_id = :e ORDER BY lower(name::text)").param("e", entity.currentEntityId())
                .query((rs, n) -> new CategoryOut(rs.getObject("id", UUID.class), rs.getObject("parent_id", UUID.class), rs.getString("name"), rs.getBoolean("is_active"))).list();
    }

    @PostMapping("/categories") @ResponseStatus(HttpStatus.CREATED) @Transactional
    public CategoryOut createCategory(@Valid @RequestBody NameIn in) {
        access.requireGlobal("catalogue.write");
        UUID id = jdbc.sql("INSERT INTO category(entity_id, parent_id, name) VALUES (:e, :p, :n) RETURNING id")
                .param("e", entity.currentEntityId()).param("p", in.parentId()).param("n", in.name().trim()).query(UUID.class).single();
        audit.record("CATEGORY_CREATED", "category", id.toString(), null, Map.of("name", in.name().trim()));
        return new CategoryOut(id, in.parentId(), in.name().trim(), true);
    }

    @GetMapping("/brands")
    public List<BrandOut> brands() {
        access.requireAnywhere("catalogue.read");
        return jdbc.sql("SELECT id, name::text AS name, is_active FROM brand WHERE entity_id = :e ORDER BY lower(name::text)").param("e", entity.currentEntityId())
                .query((rs, n) -> new BrandOut(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("is_active"))).list();
    }

    @PostMapping("/brands") @ResponseStatus(HttpStatus.CREATED) @Transactional
    public BrandOut createBrand(@Valid @RequestBody NameIn in) {
        access.requireGlobal("catalogue.write");
        UUID id = jdbc.sql("INSERT INTO brand(entity_id, name) VALUES (:e, :n) RETURNING id").param("e", entity.currentEntityId()).param("n", in.name().trim()).query(UUID.class).single();
        audit.record("BRAND_CREATED", "brand", id.toString(), null, Map.of("name", in.name().trim()));
        return new BrandOut(id, in.name().trim(), true);
    }

    @GetMapping("/units")
    public List<UnitOut> units() {
        access.requireAnywhere("catalogue.read");
        return jdbc.sql("SELECT code, name, dimension, quantity_scale FROM unit_of_measure WHERE is_active ORDER BY dimension, code")
                .query((rs, n) -> new UnitOut(rs.getString("code"), rs.getString("name"), rs.getString("dimension"), rs.getInt("quantity_scale"))).list();
    }

    /** Tax classes with the rule effective today. Rates come from versioned rules with a recorded source. */
    @GetMapping("/tax-classes")
    public List<TaxClassOut> taxClasses() {
        access.requireAnywhere("catalogue.read");
        return jdbc.sql("""
                SELECT tc.id, tc.code::text AS code, tc.name, r.gst_rate_pct, r.cess_rate_pct, r.source_reference
                FROM tax_class tc LEFT JOIN tax_rule r ON r.tax_class_id = tc.id
                  AND CURRENT_DATE >= r.valid_from AND (r.valid_to IS NULL OR CURRENT_DATE <= r.valid_to)
                ORDER BY tc.code""")
                .query((rs, n) -> new TaxClassOut(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                        rs.getBigDecimal("gst_rate_pct"), rs.getBigDecimal("cess_rate_pct"), rs.getString("source_reference"))).list();
    }
}
