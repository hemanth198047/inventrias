package com.abhis.retail.migration;

import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.util.Csv;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryDtos.BatchIn;
import com.abhis.retail.inventory.InventoryDtos.ManualMovementIn;
import com.abhis.retail.inventory.InventoryService;
import com.abhis.retail.migration.ProductImportService.RowError;
import com.abhis.retail.stockops.SerialService;
import com.abhis.retail.stockops.StockOpsDtos.SerialReceiveIn;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Loads opening stock for one location from a CSV: plain quantities, batches (batch number, optional dates) and serial-numbered units.
 * Same contract as the other imports: everything is checked first, every problem is reported with its line, nothing is written if any
 * problem exists, and a dry run is the default. Rows post ordinary OPENING movements, so valuation, the ledger and the books are exactly
 * what typing the opening stock by hand would give.
 * Opening stock is a one-time act: an item that already has stock history at the location is refused, so a file cannot be loaded twice.
 */
@Service
public class OpeningStockImportService {
    public record Report(boolean dryRun, int rows, int valid, int imported, int units, List<RowError> errors, List<String> notes) {}
    static final int MAX_ROWS = 5000;
    private static final Set<String> COLS = Set.of("sku", "quantity", "unitcost", "batchno", "mfgdate", "expirydate", "serials");

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access;
    private final InventoryService inventory; private final SerialService serialUnits;

    public OpeningStockImportService(JdbcClient jdbc, EntityContext entity, AccessService access, InventoryService inventory, SerialService serialUnits) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.inventory = inventory; this.serialUnits = serialUnits;
    }

    private record Variant(UUID id, String tracking, boolean expiryTracked, String itemType, int scale, String lifecycle) {}
    private record Row(int line, Variant v, BigDecimal qty, BigDecimal cost, String batchNo, LocalDate mfg, LocalDate exp, List<String> serials) {}

    private static String cell(List<String> header, List<String> cells, String col) { int i = header.indexOf(col); return i < 0 || i >= cells.size() ? "" : cells.get(i).trim(); }

    private LocalDate date(String s, int line, String col, List<RowError> errors) {
        if (s.isEmpty()) return null;
        try { return LocalDate.parse(s); } catch (DateTimeParseException e) { errors.add(new RowError(line, col, "Use the date format YYYY-MM-DD, for example 2027-03-31.")); return null; }
    }

    @Transactional
    public Report run(String csv, UUID locationId, boolean dryRun) {
        if (locationId == null) throw new Errors.Invalid("Choose the location these opening quantities belong to.");
        access.requireAt("inventory.opening", locationId);
        jdbc.sql("SELECT 1 FROM location WHERE id = :l AND entity_id = :e AND is_active").param("l", locationId).param("e", entity.currentEntityId()).query(Integer.class).optional()
                .orElseThrow(() -> new Errors.Invalid("That location was not found or is inactive."));
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException e) { throw new Errors.Invalid("The file could not be read: " + e.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        if (table.size() - 1 > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        List<String> header = table.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        for (String h : header) if (!COLS.contains(h)) notes.add("Column \"" + h + "\" is not used and was ignored.");
        for (String need : List.of("sku", "unitcost")) if (!header.contains(need)) errors.add(new RowError(1, need, "The file needs a \"" + need + "\" column."));
        if (!errors.isEmpty()) return new Report(dryRun, table.size() - 1, 0, 0, 0, errors, notes);

        List<Row> rows = new ArrayList<>(); Set<String> seen = new HashSet<>(); Set<Integer> badLines = new HashSet<>();
        for (int i = 1; i < table.size(); i++) {
            int line = i + 1; List<String> c = table.get(i); int before = errors.size();
            if (c.size() > header.size()) errors.add(new RowError(line, "", "This row has more values than the header has columns. Check for an unquoted comma."));
            String sku = cell(header, c, "sku");
            Variant v = sku.isEmpty() ? null : jdbc.sql("""
                    SELECT v.id, p.tracking_mode, p.expiry_tracked, p.item_type, u.quantity_scale, p.lifecycle_state FROM product_variant v JOIN product p ON p.id = v.product_id JOIN unit_of_measure u ON u.code = p.base_uom
                    WHERE v.entity_id = :e AND upper(v.sku) = upper(:s)""").param("e", entity.currentEntityId()).param("s", sku)
                    .query((rs, n) -> new Variant(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3), rs.getString(4), rs.getInt(5), rs.getString(6))).optional().orElse(null);
            if (sku.isEmpty()) errors.add(new RowError(line, "sku", "SKU is missing."));
            else if (v == null) errors.add(new RowError(line, "sku", "No item with SKU " + sku + ". Add the item to the catalogue first."));
            else if ("ARCHIVED".equals(v.lifecycle())) errors.add(new RowError(line, "sku", sku + " is archived and cannot hold stock."));
            else if (!v.itemType().equals("STOCKED") && !v.itemType().equals("CONSUMABLE")) errors.add(new RowError(line, "sku", sku + " is not a stocked item, so it has no stock to load."));
            BigDecimal cost = null;
            try { cost = new BigDecimal(cell(header, c, "unitcost")); if (cost.signum() < 0 || cost.stripTrailingZeros().scale() > 4) { errors.add(new RowError(line, "unitcost", "Cost must be zero or more with at most 4 decimals.")); cost = null; } }
            catch (NumberFormatException e) { errors.add(new RowError(line, "unitcost", "Cost must be a number.")); }
            String batchNo = cell(header, c, "batchno");
            LocalDate mfg = date(cell(header, c, "mfgdate"), line, "mfgdate", errors), exp = date(cell(header, c, "expirydate"), line, "expirydate", errors);
            String serialText = cell(header, c, "serials");
            List<String> serials = serialText.isEmpty() ? List.of() : Arrays.stream(serialText.split("[;|]")).map(String::trim).filter(s -> !s.isEmpty()).toList();
            BigDecimal qty = null; String qs = cell(header, c, "quantity");
            if (v != null && v.tracking().equals("SERIAL")) {
                if (serials.isEmpty()) errors.add(new RowError(line, "serials", sku + " is serial-numbered: list every unit's serial number, separated by semicolons."));
                else {
                    if (!qs.isEmpty() && !qs.matches("\\d+") ) errors.add(new RowError(line, "quantity", "Quantity must be a whole number."));
                    else if (!qs.isEmpty() && Integer.parseInt(qs) != serials.size()) errors.add(new RowError(line, "quantity", "Quantity " + qs + " does not match the " + serials.size() + " serial numbers listed."));
                    String problem = serialUnits.problemWith(v.id(), serials);
                    if (problem != null) errors.add(new RowError(line, "serials", problem));
                    for (String s : serials) if (!seen.add("S|" + s.toUpperCase(Locale.ROOT))) errors.add(new RowError(line, "serials", "Serial " + s + " appears more than once in the file."));
                }
                if (!batchNo.isEmpty() || mfg != null || exp != null) errors.add(new RowError(line, "batchno", "Serial-numbered items do not use batches."));
                qty = BigDecimal.valueOf(serials.size());
            } else {
                if (!serials.isEmpty()) errors.add(new RowError(line, "serials", "Serial numbers were given for an item that is not serial-tracked."));
                if (qs.isEmpty()) errors.add(new RowError(line, "quantity", "Quantity is missing."));
                else try { qty = new BigDecimal(qs); int maxScale = v == null ? 3 : v.scale();
                    if (qty.signum() <= 0 || qty.stripTrailingZeros().scale() > maxScale) { errors.add(new RowError(line, "quantity", maxScale == 0 ? "Quantity must be a whole number more than zero for this item." : "Quantity must be more than zero with at most " + maxScale + " decimals.")); qty = null; } }
                catch (NumberFormatException e) { errors.add(new RowError(line, "quantity", "Quantity must be a number.")); }
                if (v != null && v.tracking().equals("BATCH")) {
                    if (batchNo.isEmpty()) errors.add(new RowError(line, "batchno", sku + " is batch-tracked: give the batch number from the pack."));
                    if (v.expiryTracked() && exp == null) errors.add(new RowError(line, "expirydate", sku + " expires, so give the expiry date."));
                    if (exp != null && exp.isBefore(LocalDate.now())) errors.add(new RowError(line, "expirydate", "That batch has already expired and cannot be loaded as stock."));
                    if (mfg != null && exp != null && exp.isBefore(mfg)) errors.add(new RowError(line, "expirydate", "The expiry date is before the manufacture date."));
                    if (!seen.add("B|" + sku.toUpperCase(Locale.ROOT) + "|" + batchNo.toUpperCase(Locale.ROOT))) errors.add(new RowError(line, "batchno", "Batch " + batchNo + " of " + sku + " appears more than once in the file."));
                } else if (v != null) {
                    if (!batchNo.isEmpty() || mfg != null || exp != null) errors.add(new RowError(line, "batchno", sku + " is not batch-tracked, so leave the batch and date columns empty."));
                    if (!seen.add("P|" + sku.toUpperCase(Locale.ROOT))) errors.add(new RowError(line, "sku", sku + " appears more than once in the file. Combine the quantities."));
                }
            }
            if (v != null && jdbc.sql("SELECT EXISTS (SELECT 1 FROM stock_ledger WHERE entity_id = :e AND location_id = :l AND variant_id = :v)")
                    .param("e", entity.currentEntityId()).param("l", locationId).param("v", v.id()).query(Boolean.class).single())
                errors.add(new RowError(line, "sku", sku + " already has stock history at this location. Opening stock is loaded once; use a stock adjustment instead."));
            if (errors.size() > before) badLines.add(line);
            else if (v != null && qty != null && cost != null) rows.add(new Row(line, v, qty, cost, batchNo, mfg, exp, serials));
        }
        int valid = table.size() - 1 - badLines.size();
        int units = rows.stream().mapToInt(r -> r.qty().intValue()).sum();
        if (!errors.isEmpty() || dryRun) return new Report(dryRun, table.size() - 1, Math.max(valid, 0), 0, 0, errors, notes);
        for (Row r : rows) {
            if (!r.serials().isEmpty()) serialUnits.receive(new SerialReceiveIn(locationId, r.v().id(), r.serials(), r.cost()));
            else inventory.manual(new ManualMovementIn(locationId, r.v().id(), "OPENING", r.qty(), r.cost(), null,
                    r.batchNo().isEmpty() ? null : new BatchIn(r.batchNo(), r.mfg(), r.exp(), null), "Opening stock loaded from file", null));
        }
        return new Report(false, rows.size(), rows.size(), rows.size(), units, List.of(), notes);
    }
}
