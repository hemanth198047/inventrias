package com.abhis.retail.migration;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.catalogue.CatalogueDtos.*;
import com.abhis.retail.catalogue.CatalogueService;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.barcode.Gtin;
import com.abhis.retail.core.util.Csv;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryDtos.ManualMovementIn;
import com.abhis.retail.inventory.InventoryService;
import com.abhis.retail.common.EntityContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Loads products (and optionally opening stock) from a CSV the shop prepared from its old system. It never reads another system's database.
 * Every row is checked first and ALL problems are reported with their line numbers; if any exist nothing is written. Opening stock is posted
 * through the ordinary stock ledger, so it can be reversed like any other movement. Re-running the same file is refused because the SKUs exist.
 */
@Service
public class ProductImportService {
    public record RowError(int line, String field, String message) {}
    public record Report(boolean dryRun, int rows, int valid, int imported, int stockPosted, List<RowError> errors, List<String> notes) {}

    static final int MAX_ROWS = 5000;
    private static final Set<String> KNOWN = Set.of("name", "sku", "category", "uom", "tracking", "hsn", "taxclass", "mrp", "cost", "price", "barcode", "openingqty");

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit;
    private final CatalogueService catalogue; private final InventoryService inventory;

    public ProductImportService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, CatalogueService catalogue, InventoryService inventory) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.catalogue = catalogue; this.inventory = inventory;
    }

    private record Row(int line, String name, String sku, UUID categoryId, String uom, String tracking, String hsn, UUID taxClassId,
                       BigDecimal mrp, BigDecimal cost, BigDecimal price, String barcode, BigDecimal openingQty) {}

    @Transactional
    public Report run(String csv, boolean dryRun, boolean activate, UUID locationId) {
        access.requireGlobal("catalogue.write");
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException e) { throw new Errors.Invalid("The file could not be read: " + e.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        List<String> header = table.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        for (String h : header) if (!KNOWN.contains(h)) notes.add("Column \"" + h + "\" is not used and was ignored.");
        for (String need : List.of("name", "sku")) if (!header.contains(need)) errors.add(new RowError(1, need, "The file needs a \"" + need + "\" column."));
        int dataRows = table.size() - 1;
        if (dataRows > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        if (!errors.isEmpty()) return new Report(dryRun, dataRows, 0, 0, 0, errors, notes);

        Map<String, UUID> taxClasses = new HashMap<>();
        jdbc.sql("SELECT code::text, id FROM tax_class").query((rs, n) -> { taxClasses.put(rs.getString(1).toLowerCase(Locale.ROOT), rs.getObject(2, UUID.class)); return 0; }).list();
        Set<String> units = new HashSet<>(jdbc.sql("SELECT code FROM unit_of_measure").query(String.class).list());

        List<Row> rows = new ArrayList<>(); Set<String> skus = new HashSet<>(), barcodes = new HashSet<>();
        for (int i = 1; i < table.size(); i++) {
            int line = i + 1; List<String> cells = table.get(i);
            java.util.function.Function<String, String> get = col -> { int ix = header.indexOf(col); return ix < 0 || ix >= cells.size() ? "" : cells.get(ix).trim(); };
            int before = errors.size();
            if (cells.size() > header.size()) errors.add(new RowError(line, "", "This row has more values than the header has columns. Check for an unquoted comma."));
            String name = get.apply("name"), sku = get.apply("sku");
            if (name.isEmpty()) errors.add(new RowError(line, "name", "Name is missing."));
            if (!sku.matches("[A-Za-z0-9._/-]{1,40}")) errors.add(new RowError(line, "sku", "SKU must be 1–40 letters, digits or . _ / -."));
            else if (!skus.add(sku.toLowerCase(Locale.ROOT))) errors.add(new RowError(line, "sku", "SKU \"" + sku + "\" appears more than once in the file."));
            else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM product_variant WHERE entity_id = :e AND sku = :s)").param("e", entity.currentEntityId()).param("s", sku).query(Boolean.class).single())
                errors.add(new RowError(line, "sku", "SKU \"" + sku + "\" already exists."));
            UUID categoryId = null; String cat = get.apply("category");
            if (!cat.isEmpty()) {
                List<UUID> found = jdbc.sql("SELECT id FROM category WHERE entity_id = :e AND name = :n AND is_active").param("e", entity.currentEntityId()).param("n", cat).query(UUID.class).list();
                if (found.size() == 1) categoryId = found.get(0); else errors.add(new RowError(line, "category", found.isEmpty() ? "Category \"" + cat + "\" does not exist. Create it first." : "Category \"" + cat + "\" matches more than one category."));
            }
            String uom = get.apply("uom").isEmpty() ? "PCS" : get.apply("uom").toUpperCase(Locale.ROOT);
            if (!units.contains(uom)) errors.add(new RowError(line, "uom", "Unit \"" + uom + "\" is not known."));
            String tracking = get.apply("tracking").isEmpty() ? "NONE" : get.apply("tracking").toUpperCase(Locale.ROOT);
            if (!Set.of("NONE", "BATCH", "SERIAL").contains(tracking)) errors.add(new RowError(line, "tracking", "Tracking must be NONE, BATCH or SERIAL."));
            UUID taxId = null; String tc = get.apply("taxclass");
            if (!tc.isEmpty()) { taxId = taxClasses.get(tc.toLowerCase(Locale.ROOT)); if (taxId == null) errors.add(new RowError(line, "taxclass", "GST class \"" + tc + "\" does not exist.")); }
            BigDecimal mrp = money(get.apply("mrp"), "mrp", line, errors), cost = money(get.apply("cost"), "cost", line, errors), price = money(get.apply("price"), "price", line, errors);
            if (mrp != null && price != null && price.compareTo(mrp) > 0) errors.add(new RowError(line, "price", "Selling price is above the MRP."));
            String bc = get.apply("barcode");
            if (!bc.isEmpty()) {
                if (!bc.matches("[\\x21-\\x7E]{1,48}")) errors.add(new RowError(line, "barcode", "Barcode has characters that cannot be scanned."));
                else if (looksLikeGtin(bc) && !Gtin.hasValidLengthAndCheckDigit(bc)) errors.add(new RowError(line, "barcode", "Barcode " + bc + " looks like a standard EAN/UPC number but its check digit is wrong. Check for a typo."));
                else if (!barcodes.add(bc)) errors.add(new RowError(line, "barcode", "Barcode " + bc + " appears more than once in the file."));
                else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM barcode WHERE entity_id = :e AND code = :c)").param("e", entity.currentEntityId()).param("c", bc).query(Boolean.class).single())
                    errors.add(new RowError(line, "barcode", "Barcode " + bc + " already belongs to another item."));
            }
            BigDecimal oq = null; String oqs = get.apply("openingqty");
            if (!oqs.isEmpty()) {
                try { oq = new BigDecimal(oqs); } catch (NumberFormatException e) { errors.add(new RowError(line, "openingqty", "\"" + oqs + "\" is not a number.")); }
                if (oq != null && oq.signum() < 0) { errors.add(new RowError(line, "openingqty", "Opening quantity cannot be negative.")); oq = null; }
                if (oq != null && oq.signum() > 0) {
                    if (!tracking.equals("NONE")) errors.add(new RowError(line, "openingqty", "Opening stock for batch or serial items has to be entered with its batch or serial numbers in the app, not by this file."));
                    if (cost == null) errors.add(new RowError(line, "cost", "A cost is needed to value the opening stock."));
                }
            }
            if (errors.size() == before) rows.add(new Row(line, name, sku, categoryId, uom, tracking, get.apply("hsn").isEmpty() ? null : get.apply("hsn"), taxId, mrp, cost, price, bc.isEmpty() ? null : bc, oq));
        }
        boolean needsLocation = rows.stream().anyMatch(r -> r.openingQty() != null && r.openingQty().signum() > 0);
        if (needsLocation && locationId == null) errors.add(new RowError(1, "openingqty", "Choose the location the opening stock belongs to."));
        if (needsLocation && locationId != null) access.requireAt("inventory.opening", locationId);
        int valid = rows.size();
        if (!errors.isEmpty() || dryRun) {
            if (errors.isEmpty()) notes.add("Nothing was saved: this was a check only.");
            else notes.add("Nothing was saved. Fix the rows listed and try again.");
            return new Report(dryRun, dataRows, valid, 0, 0, errors, notes);
        }

        int stock = 0;
        for (Row r : rows) {
            BarcodeIn bcIn = r.barcode() == null ? new BarcodeIn(null, "EAN13", "INTERNAL_GENERATED", null, true)
                    : looksLikeGtin(r.barcode()) ? new BarcodeIn(r.barcode(), switch (r.barcode().length()) { case 8 -> "EAN8"; case 12 -> "UPCA"; case 14 -> "GTIN14"; default -> "EAN13"; }, "EXTERNAL_MANUFACTURER", null, true)
                    : new BarcodeIn(r.barcode(), "CODE128", "SUPPLIER_ASSIGNED", null, true);
            ProductIn in = new ProductIn(r.name(), null, r.categoryId(), null, "STOCKED", r.tracking(), false, r.uom(), r.hsn(), r.taxClassId(), null, null, null, null,
                    List.of(new VariantIn(r.sku(), null, r.mrp(), r.cost(), r.price(), true, null, List.of(bcIn))));
            ProductDetail d = catalogue.create(in);
            if (activate) d = catalogue.changeLifecycle(d.id(), new LifecycleChange("ACTIVE", d.version()));
            if (r.openingQty() != null && r.openingQty().signum() > 0) {
                inventory.manual(new ManualMovementIn(locationId, d.variants().get(0).id(), "OPENING", r.openingQty(), r.cost(), null, null, "Opening stock from import", "import:" + r.sku()));
                stock++;
            }
        }
        audit.record("PRODUCT_IMPORT", "product", null, locationId, Map.of("rows", rows.size(), "stockPosted", stock, "activated", activate));
        notes.add(activate ? "Items were activated and can be sold." : "Items were saved as drafts. Review them in the catalogue and activate them before selling.");
        return new Report(false, dataRows, valid, rows.size(), stock, errors, notes);
    }

    /** Digits only and the length of an EAN-8, UPC-A, EAN-13 or GTIN-14: treated as a manufacturer number and checked. Anything else is the shop's or supplier's own code. */
    static boolean looksLikeGtin(String c) { return c.matches("[0-9]+") && (c.length() == 8 || c.length() == 12 || c.length() == 13 || c.length() == 14); }

    private static BigDecimal money(String s, String field, int line, List<RowError> errors) {
        if (s.isEmpty()) return null;
        try { BigDecimal v = new BigDecimal(s.replace(",", "")); if (v.signum() < 0 || v.scale() > 2) throw new NumberFormatException(); return v; }
        catch (NumberFormatException e) { errors.add(new RowError(line, field, "\"" + s + "\" is not an amount with at most 2 decimals.")); return null; }
    }
}
