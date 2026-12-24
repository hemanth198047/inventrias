package com.abhis.retail.catalogue;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.catalogue.CatalogueDtos.*;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.barcode.Gtin;
import com.abhis.retail.core.barcode.InternalBarcodes;
import com.abhis.retail.core.catalogue.LifecycleState;
import com.abhis.retail.identity.AccessService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Catalogue is a CENTRAL master (decision D-009): reading needs catalogue.read anywhere; changing it needs the write
 * permission for ALL locations. A shop-scoped manager can read but not redefine the master.
 */
@Service
public class CatalogueService {
    private static final Set<String> ITEM_TYPES = Set.of("STOCKED", "NON_STOCKED", "SERVICE", "CONSUMABLE", "DIGITAL");
    private static final Set<String> TRACKING = Set.of("NONE", "BATCH", "SERIAL");
    private static final Set<String> OWNERSHIP = Set.of("OWNED", "CONSIGNMENT");
    private static final Set<String> GTIN_SYMBOLOGIES = Set.of("EAN13", "EAN8", "UPCA", "GTIN14");
    private static final Map<String, Integer> GTIN_LENGTH = Map.of("EAN13", 13, "EAN8", 8, "UPCA", 12, "GTIN14", 14);

    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    public CatalogueService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity;
    }

    // ---- reads ----
    public Page<ProductSummary> search(String q, String state, UUID categoryId, int limit, int offset) {
        access.requireAnywhere("catalogue.read");
        int lim = Math.max(1, Math.min(limit, 100));
        int off = Math.max(0, offset);
        StringBuilder where = new StringBuilder(" WHERE p.entity_id = :e");
        Map<String, Object> params = new HashMap<>();
        params.put("e", entity.currentEntityId());
        if (state != null && !state.isBlank()) {
            if (Arrays.stream(LifecycleState.values()).noneMatch(s -> s.name().equals(state))) throw new Errors.Invalid("Unknown status.");
            where.append(" AND p.lifecycle_state = :state"); params.put("state", state);
        }
        if (categoryId != null) { where.append(" AND p.category_id = :cat"); params.put("cat", categoryId); }
        if (q != null && !q.isBlank()) {
            String term = q.trim();
            where.append("""
                     AND (p.name ILIKE :like ESCAPE '\\'
                      OR EXISTS (SELECT 1 FROM product_variant v WHERE v.product_id = p.id AND (v.sku::text ILIKE :like ESCAPE '\\' OR v.variant_name ILIKE :like ESCAPE '\\'))
                      OR EXISTS (SELECT 1 FROM product_variant v JOIN barcode bc ON bc.variant_id = v.id WHERE v.product_id = p.id AND bc.code = :exact))""");
            params.put("like", "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            params.put("exact", term);
        }
        long total = jdbc.sql("SELECT count(*) FROM product p" + where).params(params).query(Long.class).single();
        params.put("lim", lim); params.put("off", off);
        List<ProductSummary> items = jdbc.sql("""
                SELECT p.id, p.name, p.lifecycle_state, p.item_type, p.tracking_mode, c.name::text AS category, b.name::text AS brand, p.version,
                       (SELECT count(*) FROM product_variant v WHERE v.product_id = p.id) AS variant_count,
                       (SELECT bc.code FROM product_variant v JOIN barcode bc ON bc.variant_id = v.id
                         WHERE v.product_id = p.id AND bc.is_primary ORDER BY v.is_default DESC, v.sku LIMIT 1) AS primary_barcode
                FROM product p LEFT JOIN category c ON c.id = p.category_id LEFT JOIN brand b ON b.id = p.brand_id""" + where
                + " ORDER BY lower(p.name), p.id LIMIT :lim OFFSET :off")
                .params(params)
                .query((rs, n) -> new ProductSummary(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("lifecycle_state"),
                        rs.getString("item_type"), rs.getString("tracking_mode"), rs.getString("category"), rs.getString("brand"),
                        rs.getLong("variant_count"), rs.getString("primary_barcode"), rs.getInt("version"))).list();
        return new Page<>(items, total, lim, off);
    }

    private record Head(UUID categoryId, String category, UUID brandId, String brand, String name, String description, String itemType,
                        String trackingMode, boolean expiryTracked, String baseUom, String hsnSac, UUID taxClassId, String lifecycleState,
                        String ownershipModel, Integer warrantyMonths, String serialKind, boolean hasVariants, int version) {}

    public ProductDetail get(UUID id) {
        access.requireAnywhere("catalogue.read");
        Head h = jdbc.sql("""
                SELECT p.*, c.name::text AS category_name, b.name::text AS brand_name
                FROM product p LEFT JOIN category c ON c.id = p.category_id LEFT JOIN brand b ON b.id = p.brand_id
                WHERE p.id = :id AND p.entity_id = :e""")
                .param("id", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Head(rs.getObject("category_id", UUID.class), rs.getString("category_name"),
                        rs.getObject("brand_id", UUID.class), rs.getString("brand_name"), rs.getString("name"), rs.getString("description"),
                        rs.getString("item_type"), rs.getString("tracking_mode"), rs.getBoolean("expiry_tracked"), rs.getString("base_uom"),
                        rs.getString("hsn_sac"), rs.getObject("tax_class_id", UUID.class), rs.getString("lifecycle_state"),
                        rs.getString("ownership_model"), (Integer) rs.getObject("warranty_months"), rs.getString("serial_kind"), rs.getBoolean("has_variants"), rs.getInt("version")))
                .optional().orElseThrow(() -> new Errors.NotFound("Product not found."));
        return new ProductDetail(id, h.name(), h.description(), h.categoryId(), h.category(), h.brandId(), h.brand(), h.itemType(),
                h.trackingMode(), h.expiryTracked(), h.baseUom(), h.hsnSac(), h.taxClassId(), h.lifecycleState(), h.ownershipModel(),
                h.warrantyMonths(), h.serialKind(), h.hasVariants(), loadVariants(id), h.version());
    }

    private List<VariantOut> loadVariants(UUID productId) {
        record Row(UUID id, String sku, String name, BigDecimal mrp, BigDecimal cost, BigDecimal sell, boolean isDefault, boolean active, int version) {}
        List<Row> rows = jdbc.sql("""
                SELECT id, sku::text AS sku, variant_name, standard_mrp, standard_cost, standard_selling_price, is_default, is_active, version
                FROM product_variant WHERE product_id = :p ORDER BY is_default DESC, sku""").param("p", productId)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("sku"), rs.getString("variant_name"), rs.getBigDecimal("standard_mrp"),
                        rs.getBigDecimal("standard_cost"), rs.getBigDecimal("standard_selling_price"), rs.getBoolean("is_default"), rs.getBoolean("is_active"), rs.getInt("version"))).list();
        List<VariantOut> out = new ArrayList<>();
        for (Row r : rows) {
            List<AttrOut> attrs = jdbc.sql("""
                    SELECT a.name AS attribute, o.value::text AS value FROM variant_attribute va
                    JOIN attribute_def a ON a.id = va.attribute_id JOIN attribute_option o ON o.id = va.option_id
                    WHERE va.variant_id = :v ORDER BY a.name""").param("v", r.id())
                    .query((rs, n) -> new AttrOut(rs.getString("attribute"), rs.getString("value"))).list();
            List<BarcodeOut> codes = jdbc.sql("SELECT id, code, symbology, origin, pack_quantity, is_primary FROM barcode WHERE variant_id = :v ORDER BY is_primary DESC, code")
                    .param("v", r.id())
                    .query((rs, n) -> new BarcodeOut(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("symbology"),
                            rs.getString("origin"), rs.getBigDecimal("pack_quantity"), rs.getBoolean("is_primary"))).list();
            out.add(new VariantOut(r.id(), r.sku(), r.name(), r.mrp(), r.cost(), r.sell(), r.isDefault(), r.active(), attrs, codes, r.version()));
        }
        return out;
    }

    /** Resolves a scanned code or typed SKU to variants. Reference data only; sale prices come from pricing/inventory later. */
    public List<LookupHit> lookup(String code) {
        access.requireAnywhere("catalogue.read");
        if (code == null || code.isBlank()) throw new Errors.Invalid("Enter or scan a code.");
        return jdbc.sql("""
                SELECT v.id AS variant_id, p.id AS product_id, p.name, v.variant_name, v.sku::text AS sku, 'BARCODE' AS matched_by,
                       bc.pack_quantity, p.lifecycle_state, p.tracking_mode, p.expiry_tracked, v.standard_mrp, v.standard_selling_price
                FROM barcode bc JOIN product_variant v ON v.id = bc.variant_id JOIN product p ON p.id = v.product_id
                WHERE bc.entity_id = :e AND bc.code = :c
                UNION ALL
                SELECT v.id, p.id, p.name, v.variant_name, v.sku::text, 'SKU', 1, p.lifecycle_state, p.tracking_mode, p.expiry_tracked,
                       v.standard_mrp, v.standard_selling_price
                FROM product_variant v JOIN product p ON p.id = v.product_id
                WHERE v.entity_id = :e AND v.sku = :c""")
                .param("e", entity.currentEntityId()).param("c", code.trim())
                .query((rs, n) -> new LookupHit(rs.getObject("variant_id", UUID.class), rs.getObject("product_id", UUID.class),
                        rs.getString("name"), rs.getString("variant_name"), rs.getString("sku"), rs.getString("matched_by"),
                        rs.getBigDecimal("pack_quantity"), rs.getString("lifecycle_state"), rs.getString("tracking_mode"),
                        rs.getBoolean("expiry_tracked"), rs.getBigDecimal("standard_mrp"), rs.getBigDecimal("standard_selling_price"))).list();
    }

    // ---- writes ----
    @Transactional
    public ProductDetail create(ProductIn in) {
        access.requireGlobal("catalogue.write");
        boolean expiry = Boolean.TRUE.equals(in.expiryTracked());
        validateProductShape(in.itemType(), in.trackingMode(), expiry, in.ownershipModel(), in.warrantyMonths());
        List<VariantIn> variants = in.variants();
        long defaults = variants.stream().filter(v -> Boolean.TRUE.equals(v.isDefault())).count();
        if (defaults > 1) throw new Errors.Invalid("Only one variant can be the default.");
        Set<String> skus = new HashSet<>();
        for (VariantIn v : variants) if (!skus.add(v.sku().trim().toUpperCase(Locale.ROOT))) throw new Errors.Invalid("SKU " + v.sku() + " appears twice in this product.");
        List<UUID> axes = in.axisAttributeIds() == null ? List.of() : in.axisAttributeIds();

        UUID e = entity.currentEntityId();
        UUID pid = jdbc.sql("""
                INSERT INTO product(entity_id, name, description, category_id, brand_id, item_type, tracking_mode, expiry_tracked,
                                    base_uom, hsn_sac, tax_class_id, ownership_model, warranty_months, serial_kind, has_variants)
                VALUES (:e, :name, :desc, :cat, :brand, :it, :tm, :ex, :uom, :hsn, :tax, :own, :war, :sk, :hv) RETURNING id""")
                .param("e", e).param("name", in.name().trim()).param("desc", in.description() == null ? "" : in.description())
                .param("cat", in.categoryId()).param("brand", in.brandId()).param("it", in.itemType()).param("tm", in.trackingMode())
                .param("ex", expiry).param("uom", in.baseUom()).param("hsn", blankToNull(in.hsnSac())).param("tax", in.taxClassId())
                .param("own", in.ownershipModel() == null ? "OWNED" : in.ownershipModel()).param("war", in.warrantyMonths())
                .param("sk", serialKindOf(in)).param("hv", variants.size() > 1 || !axes.isEmpty()).query(UUID.class).single();
        int pos = 0;
        for (UUID a : axes) jdbc.sql("INSERT INTO product_axis(product_id, attribute_id, position) VALUES (:p, :a, :pos)").param("p", pid).param("a", a).param("pos", pos++).update();
        boolean defaultAssigned = defaults == 1;
        for (int i = 0; i < variants.size(); i++) {
            VariantIn v = variants.get(i);
            boolean isDefault = Boolean.TRUE.equals(v.isDefault()) || (!defaultAssigned && i == 0);
            if (isDefault) defaultAssigned = true;
            insertVariant(e, pid, v, isDefault);
        }
        audit.record("PRODUCT_CREATED", "product", pid.toString(), null,
                Map.of("name", in.name().trim(), "variants", variants.size(), "itemType", in.itemType(), "tracking", in.trackingMode()));
        return get(pid);
    }

    @Transactional
    public ProductDetail addVariant(UUID productId, VariantIn v) {
        access.requireGlobal("catalogue.write");
        UUID e = entity.currentEntityId();
        String state = jdbc.sql("SELECT lifecycle_state FROM product WHERE id = :id AND entity_id = :e").param("id", productId).param("e", e)
                .query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Product not found."));
        if ("ARCHIVED".equals(state)) throw new Errors.Conflict("Archived products cannot be changed.");
        boolean hasDefault = jdbc.sql("SELECT EXISTS (SELECT 1 FROM product_variant WHERE product_id = :p AND is_default)").param("p", productId).query(Boolean.class).single();
        boolean makeDefault = Boolean.TRUE.equals(v.isDefault());
        if (makeDefault && hasDefault) throw new Errors.Invalid("This product already has a default variant.");
        insertVariant(e, productId, v, makeDefault || !hasDefault);
        jdbc.sql("UPDATE product SET has_variants = true WHERE id = :id AND has_variants = false AND (SELECT count(*) FROM product_variant WHERE product_id = :id) > 1")
                .param("id", productId).update();
        audit.record("VARIANT_ADDED", "product", productId.toString(), null, Map.of("sku", v.sku().trim()));
        return get(productId);
    }

    @Transactional
    public ProductDetail update(UUID id, ProductUpdate u) {
        access.requireGlobal("catalogue.write");
        validateOptionalShape(u.ownershipModel(), u.warrantyMonths());
        int rows = jdbc.sql("""
                UPDATE product SET name = :name, description = :desc, category_id = :cat, brand_id = :brand, hsn_sac = :hsn,
                       tax_class_id = :tax, ownership_model = COALESCE(:own, ownership_model), warranty_months = :war
                WHERE id = :id AND entity_id = :e AND version = :v AND lifecycle_state <> 'ARCHIVED'""")
                .param("name", u.name().trim()).param("desc", u.description() == null ? "" : u.description()).param("cat", u.categoryId())
                .param("brand", u.brandId()).param("hsn", blankToNull(u.hsnSac())).param("tax", u.taxClassId()).param("own", u.ownershipModel())
                .param("war", u.warrantyMonths()).param("id", id).param("e", entity.currentEntityId()).param("v", u.version()).update();
        if (rows == 0) { get(id); throw new Errors.Conflict("This product was changed by someone else, or is archived. Reload and try again."); }
        audit.record("PRODUCT_UPDATED", "product", id.toString(), null, Map.of("name", u.name().trim()));
        return get(id);
    }

    /** Changes the standard MRP, cost and selling price of one variant. Never touches sales already made or stock already costed. */
    @Transactional
    public ProductDetail updatePrices(UUID variantId, PriceUpdate u) {
        access.requireGlobal("catalogue.write");
        requireScale(u.standardMrp(), 2, "MRP"); requireScale(u.standardSellingPrice(), 2, "Selling price"); requireScale(u.standardCost(), 4, "Cost");
        for (BigDecimal v : new BigDecimal[]{u.standardMrp(), u.standardSellingPrice(), u.standardCost()}) if (v != null && v.signum() < 0) throw new Errors.Invalid("Prices cannot be negative.");
        if (u.standardMrp() != null && u.standardSellingPrice() != null && u.standardSellingPrice().compareTo(u.standardMrp()) > 0) throw new Errors.Invalid("Selling price cannot be higher than MRP.");
        var old = jdbc.sql("SELECT product_id, standard_mrp, standard_cost, standard_selling_price FROM product_variant WHERE id = :id AND entity_id = :e")
                .param("id", variantId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4)}).optional()
                .orElseThrow(() -> new Errors.NotFound("No such item."));
        int rows = jdbc.sql("UPDATE product_variant SET standard_mrp = :m, standard_cost = :c, standard_selling_price = :p WHERE id = :id AND version = :v")
                .param("m", u.standardMrp()).param("c", u.standardCost()).param("p", u.standardSellingPrice()).param("id", variantId).param("v", u.version()).update();
        if (rows == 0) throw new Errors.Conflict("This item's prices were changed by someone else. Reload and try again.");
        Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("oldMrp", String.valueOf(old[1])); detail.put("newMrp", fmt(u.standardMrp(), 2));
        detail.put("oldCost", String.valueOf(old[2])); detail.put("newCost", fmt(u.standardCost(), 4));
        detail.put("oldPrice", String.valueOf(old[3])); detail.put("newPrice", fmt(u.standardSellingPrice(), 2));
        audit.record("VARIANT_PRICES_CHANGED", "variant", variantId.toString(), null, detail);
        return get((UUID) old[0]);
    }

    @Transactional
    public ProductDetail changeLifecycle(UUID id, LifecycleChange c) {
        access.requireGlobal("catalogue.lifecycle");
        LifecycleState to;
        try { to = LifecycleState.valueOf(c.to()); } catch (IllegalArgumentException ex) { throw new Errors.Invalid("Unknown status."); }
        String current = jdbc.sql("SELECT lifecycle_state FROM product WHERE id = :id AND entity_id = :e").param("id", id).param("e", entity.currentEntityId())
                .query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Product not found."));
        LifecycleState from = LifecycleState.valueOf(current);
        if (!from.canTransitionTo(to)) throw new Errors.Conflict("A " + from.name().toLowerCase(Locale.ROOT) + " product cannot become " + to.name().toLowerCase(Locale.ROOT) + ".");
        if (to == LifecycleState.ARCHIVED) {
            boolean hasStock = jdbc.sql("SELECT EXISTS (SELECT 1 FROM stock_balance b JOIN product_variant v ON v.id = b.variant_id WHERE v.product_id = :id AND (b.on_hand <> 0 OR b.reserved <> 0))")
                    .param("id", id).query(Boolean.class).single();
            if (hasStock) throw new Errors.Conflict("This product still has stock or reservations. Bring it to zero before archiving.");
        }
        int rows = jdbc.sql("UPDATE product SET lifecycle_state = :to WHERE id = :id AND version = :v").param("to", to.name()).param("id", id).param("v", c.version()).update();
        if (rows == 0) throw new Errors.Conflict("This product was changed by someone else. Reload and try again.");
        audit.record("PRODUCT_LIFECYCLE", "product", id.toString(), null, Map.of("from", from.name(), "to", to.name()));
        return get(id);
    }

    @Transactional
    public ProductDetail addBarcode(UUID variantId, BarcodeIn b) {
        access.requireGlobal("catalogue.write");
        UUID e = entity.currentEntityId();
        UUID productId = jdbc.sql("SELECT product_id FROM product_variant WHERE id = :v AND entity_id = :e").param("v", variantId).param("e", e)
                .query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Variant not found."));
        boolean hasPrimary = jdbc.sql("SELECT EXISTS (SELECT 1 FROM barcode WHERE variant_id = :v AND is_primary)").param("v", variantId).query(Boolean.class).single();
        if (Boolean.TRUE.equals(b.primary()) && hasPrimary) throw new Errors.Invalid("This variant already has a primary barcode.");
        insertBarcode(e, variantId, b, Boolean.TRUE.equals(b.primary()) || !hasPrimary);
        audit.record("BARCODE_ADDED", "product", productId.toString(), null, Map.of("variantId", variantId.toString(), "origin", b.origin()));
        return get(productId);
    }

    // ---- helpers ----
    private void insertVariant(UUID e, UUID productId, VariantIn v, boolean isDefault) {
        requireScale(v.standardMrp(), 2, "MRP"); requireScale(v.standardSellingPrice(), 2, "Selling price"); requireScale(v.standardCost(), 4, "Cost");
        if (v.standardMrp() != null && v.standardSellingPrice() != null && v.standardSellingPrice().compareTo(v.standardMrp()) > 0) {
            throw new Errors.Invalid("Selling price cannot be higher than MRP for " + v.sku().trim() + ".");
        }
        UUID vid = jdbc.sql("""
                INSERT INTO product_variant(entity_id, product_id, sku, variant_name, standard_mrp, standard_cost, standard_selling_price, is_default)
                VALUES (:e, :p, :sku, :vn, :mrp, :cost, :sp, :d) RETURNING id""")
                .param("e", e).param("p", productId).param("sku", v.sku().trim()).param("vn", v.variantName() == null ? "" : v.variantName().trim())
                .param("mrp", v.standardMrp()).param("cost", v.standardCost()).param("sp", v.standardSellingPrice()).param("d", isDefault)
                .query(UUID.class).single();
        if (v.attributes() != null) {
            for (AttrIn a : v.attributes()) {
                if (a.attributeId() == null || a.optionId() == null) throw new Errors.Invalid("Each attribute needs a value.");
                long ok = jdbc.sql("SELECT count(*) FROM attribute_option WHERE id = :o AND attribute_id = :a").param("o", a.optionId()).param("a", a.attributeId()).query(Long.class).single();
                if (ok == 0) throw new Errors.Invalid("That attribute value does not belong to the chosen attribute.");
                jdbc.sql("INSERT INTO variant_attribute(variant_id, attribute_id, option_id) VALUES (:v, :a, :o)").param("v", vid).param("a", a.attributeId()).param("o", a.optionId()).update();
            }
        }
        List<BarcodeIn> codes = v.barcodes() == null ? List.of() : v.barcodes();
        long primaries = codes.stream().filter(b -> Boolean.TRUE.equals(b.primary())).count();
        if (primaries > 1) throw new Errors.Invalid("Only one primary barcode per variant.");
        for (int i = 0; i < codes.size(); i++) insertBarcode(e, vid, codes.get(i), Boolean.TRUE.equals(codes.get(i).primary()) || (primaries == 0 && i == 0));
    }

    private void insertBarcode(UUID e, UUID variantId, BarcodeIn b, boolean primary) {
        String origin = b.origin(), symbology = b.symbology();
        String code = b.code() == null ? null : b.code().trim();
        BigDecimal pack = b.packQuantity() == null ? BigDecimal.ONE : b.packQuantity();
        if (pack.signum() <= 0 || pack.stripTrailingZeros().scale() > 3) throw new Errors.Invalid("Pack quantity must be positive with at most 3 decimals.");
        switch (origin) {
            case "INTERNAL_GENERATED" -> {
                if (code != null && !code.isEmpty()) throw new Errors.Invalid("Shop barcodes are generated by the system; leave the code empty.");
                if (symbology != null && !symbology.equals("EAN13")) throw new Errors.Invalid("Shop-generated barcodes are EAN-13.");
                code = InternalBarcodes.ean13FromSequence(jdbc.sql("SELECT nextval('internal_barcode_seq')").query(Long.class).single());
                symbology = "EAN13";
            }
            case "EXTERNAL_MANUFACTURER" -> {
                if (symbology == null || !GTIN_SYMBOLOGIES.contains(symbology)) throw new Errors.Invalid("Manufacturer barcodes must be EAN-13, EAN-8, UPC-A or GTIN-14.");
                if (code == null || code.length() != GTIN_LENGTH.get(symbology) || !Gtin.hasValidLengthAndCheckDigit(code))
                    throw new Errors.Invalid("That is not a valid " + symbology + " number (check the digits, the last digit is a check digit).");
            }
            case "SUPPLIER_ASSIGNED" -> {
                if (code == null || code.isEmpty()) throw new Errors.Invalid("Enter the barcode value.");
                if (symbology == null || symbology.isBlank()) symbology = "CODE128";
                if (GTIN_SYMBOLOGIES.contains(symbology) && !Gtin.hasValidLengthAndCheckDigit(code)) throw new Errors.Invalid("That is not a valid " + symbology + " number.");
            }
            default -> throw new Errors.Invalid("Unknown barcode origin.");
        }
        jdbc.sql("INSERT INTO barcode(entity_id, variant_id, code, symbology, origin, pack_quantity, is_primary) VALUES (:e, :v, :c, :s, :o, :pq, :p)")
                .param("e", e).param("v", variantId).param("c", code).param("s", symbology).param("o", origin).param("pq", pack).param("p", primary).update();
    }

    private static String serialKindOf(ProductIn in) {
        if (!"SERIAL".equals(in.trackingMode())) { if (in.serialKind() != null) throw new Errors.Invalid("Serial type only applies to serial-tracked items."); return null; }
        String k = in.serialKind() == null ? "GENERIC" : in.serialKind();
        if (!k.equals("GENERIC") && !k.equals("IMEI")) throw new Errors.Invalid("Serial type must be GENERIC or IMEI.");
        return k;
    }

    private static void validateProductShape(String itemType, String tracking, boolean expiry, String ownership, Integer warranty) {
        if (!ITEM_TYPES.contains(itemType)) throw new Errors.Invalid("Unknown item type.");
        if (!TRACKING.contains(tracking)) throw new Errors.Invalid("Unknown tracking mode.");
        boolean stocked = itemType.equals("STOCKED") || itemType.equals("CONSUMABLE");
        if (!stocked && (!tracking.equals("NONE") || expiry)) throw new Errors.Invalid("Services, digital and non-stocked items cannot use batch, serial or expiry tracking.");
        if (expiry && !tracking.equals("BATCH")) throw new Errors.Invalid("Expiry dates are kept per batch, so choose batch tracking for expiring items.");
        validateOptionalShape(ownership, warranty);
    }
    private static void validateOptionalShape(String ownership, Integer warranty) {
        if (ownership != null && !OWNERSHIP.contains(ownership)) throw new Errors.Invalid("Unknown ownership type.");
        if (warranty != null && (warranty < 0 || warranty > 600)) throw new Errors.Invalid("Warranty must be between 0 and 600 months.");
    }
    private static String fmt(BigDecimal v, int scale) { return v == null ? "null" : v.setScale(scale, java.math.RoundingMode.UNNECESSARY).toPlainString(); }

    private static void requireScale(BigDecimal v, int scale, String label) {
        if (v == null) return;
        if (v.signum() < 0) throw new Errors.Invalid(label + " cannot be negative.");
        if (v.stripTrailingZeros().scale() > scale) throw new Errors.Invalid(label + " can have at most " + scale + " decimal places.");
    }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
