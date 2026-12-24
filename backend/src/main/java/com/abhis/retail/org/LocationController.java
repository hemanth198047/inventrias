package com.abhis.retail.org;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/locations")
public class LocationController {
    public record LocationDto(UUID id, String code, String name, String type, String addressLine1, String addressLine2,
                              String city, String stateCode, String postalCode, String gstin, boolean active, int version) {}
    public record LocationRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,20}", message = "Use letters, numbers, - or _ (max 20)") String code,
            @NotBlank String name,
            @NotNull @Pattern(regexp = "HEAD_OFFICE|STORE|WAREHOUSE") String type,
            String addressLine1, String addressLine2, String city,
            @Pattern(regexp = "[0-9]{2}", message = "Two-digit GST state code, e.g. 29") String stateCode,
            String postalCode,
            @Pattern(regexp = "[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]", message = "Not a valid GSTIN format") String gstin,
            Boolean active, Integer version) {}

    private static final String SELECT = """
            SELECT id, code::text AS code, name, location_type, address_line1, address_line2, city, state_code, postal_code,
                   gstin, is_active, version FROM location""";

    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public LocationController(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity;
    }

    private static LocationDto map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new LocationDto(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("location_type"),
                rs.getString("address_line1"), rs.getString("address_line2"), rs.getString("city"), rs.getString("state_code"),
                rs.getString("postal_code"), rs.getString("gstin"), rs.getBoolean("is_active"), rs.getInt("version"));
    }

    /** Lists only the locations the caller may see (location-scoped permission). */
    @GetMapping
    public List<LocationDto> list() {
        AccessPolicy.Scope scope = access.policy().scopeFor("location.read");
        if (scope.isEmpty()) throw new AccessDeniedException("missing location.read");
        if (scope.allLocations()) return jdbc.sql(SELECT + " WHERE entity_id = :e ORDER BY code").param("e", entity.currentEntityId()).query(LocationController::map).list();
        return jdbc.sql(SELECT + " WHERE entity_id = :e AND id IN (:ids) ORDER BY code")
                .param("e", entity.currentEntityId()).param("ids", List.copyOf(scope.locations())).query(LocationController::map).list();
    }

    /**
     * A place of business may have its own GSTIN (a separate registration, often in another state). The GSTIN must agree with the location's state and
     * with the business PAN; whether it is actually registered is not verified (that needs the GST portal).
     */
    private void checkRegistration(LocationRequest r) {
        if (r.gstin() == null || r.gstin().isBlank()) return;
        if (r.stateCode() == null || r.stateCode().isBlank()) throw new Errors.Invalid("Set the state for this location: a GSTIN needs a matching state.");
        if (!r.gstin().substring(0, 2).equals(r.stateCode())) throw new Errors.Invalid("The first two digits of the GSTIN are the state code and must match this location's state (" + r.stateCode() + ").");
        String pan = jdbc.sql("SELECT pan FROM org_entity WHERE id = :e").param("e", entity.currentEntityId()).query(String.class).optional().orElse(null);
        if (pan != null && !pan.isBlank() && !r.gstin().substring(2, 12).equals(pan))
            throw new Errors.Invalid("This GSTIN belongs to a different PAN than the business (" + pan + "). A place of business under the same business shares its PAN.");
    }

    @PostMapping @ResponseStatus(HttpStatus.CREATED) @Transactional
    public LocationDto create(@Valid @RequestBody LocationRequest r) {
        access.requireGlobal("location.manage");
        checkRegistration(r);
        UUID id = jdbc.sql("""
                INSERT INTO location(entity_id, code, name, location_type, address_line1, address_line2, city, state_code, postal_code, gstin)
                VALUES (:e, :code, :name, :type, :a1, :a2, :city, :st, :pc, :gstin) RETURNING id""")
                .param("e", entity.currentEntityId()).param("code", r.code()).param("name", r.name().trim()).param("type", r.type())
                .param("a1", r.addressLine1()).param("a2", r.addressLine2()).param("city", r.city())
                .param("st", r.stateCode()).param("pc", r.postalCode()).param("gstin", r.gstin()).query(UUID.class).single();
        audit.record("LOCATION_CREATED", "location", id.toString(), id, Map.of("code", r.code(), "type", r.type()));
        return get(id);
    }

    @PutMapping("/{id}") @Transactional
    public LocationDto update(@PathVariable UUID id, @Valid @RequestBody LocationRequest r) {
        access.requireGlobal("location.manage");
        if (r.version() == null) throw new Errors.Invalid("version is required so two people cannot overwrite each other.");
        checkRegistration(r);
        int rows = jdbc.sql("""
                UPDATE location SET code = :code, name = :name, location_type = :type, address_line1 = :a1, address_line2 = :a2,
                  city = :city, state_code = :st, postal_code = :pc, gstin = :gstin, is_active = COALESCE(:active, is_active)
                WHERE id = :id AND entity_id = :e AND version = :v""")
                .param("code", r.code()).param("name", r.name().trim()).param("type", r.type()).param("a1", r.addressLine1())
                .param("a2", r.addressLine2()).param("city", r.city()).param("st", r.stateCode()).param("pc", r.postalCode())
                .param("gstin", r.gstin()).param("active", r.active()).param("id", id).param("e", entity.currentEntityId()).param("v", r.version()).update();
        if (rows == 0) { get(id); throw new Errors.Conflict("Someone else changed this location. Reload and try again."); }
        audit.record("LOCATION_UPDATED", "location", id.toString(), id, Map.of("code", r.code(), "active", r.active() == null ? "unchanged" : r.active().toString()));
        return get(id);
    }

    private LocationDto get(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id AND entity_id = :e").param("id", id).param("e", entity.currentEntityId())
                .query(LocationController::map).optional().orElseThrow(() -> new Errors.NotFound("Location not found."));
    }
}
