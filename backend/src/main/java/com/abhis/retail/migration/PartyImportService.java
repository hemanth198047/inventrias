package com.abhis.retail.migration;

import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.util.Csv;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.migration.ProductImportService.RowError;
import com.abhis.retail.purchasing.PurchasingDtos.SupplierIn;
import com.abhis.retail.purchasing.SupplierService;
import com.abhis.retail.sales.CustomerService;
import com.abhis.retail.sales.SalesDtos.CustomerIn;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

/**
 * Loads customers and suppliers from a CSV. Same contract as the product import: every row is checked, every problem is reported with its line
 * number, nothing is written if any problem exists, and a dry run is the default. Rows are created through the ordinary services, so audit and
 * permission rules are identical to adding them by hand.
 * Marketing consent is never imported: a consent claim in an old file is not a record that this customer agreed, so it must be captured afresh.
 */
@Service
public class PartyImportService {
    public record Report(boolean dryRun, int rows, int valid, int imported, List<RowError> errors, List<String> notes) {}
    static final int MAX_ROWS = 5000;
    private static final Set<String> CUSTOMER_COLS = Set.of("name", "phone", "email", "gstin", "statecode", "address", "creditlimit");
    private static final Set<String> SUPPLIER_COLS = Set.of("code", "name", "gstin", "statecode", "contact", "phone", "email", "address", "paymentdays");

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final Validator validator;
    private final CustomerService customers; private final SupplierService suppliers;

    public PartyImportService(JdbcClient jdbc, EntityContext entity, AccessService access, Validator validator, CustomerService customers, SupplierService suppliers) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.validator = validator; this.customers = customers; this.suppliers = suppliers;
    }

    private record Parsed(List<String> header, List<List<String>> body, List<RowError> errors, List<String> notes) {}

    private Parsed parse(String csv, Set<String> known, List<String> required) {
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException e) { throw new Errors.Invalid("The file could not be read: " + e.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        List<String> header = table.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        for (String h : header) {
            if (h.equals("marketingconsent") || h.equals("consent")) notes.add("Column \"" + h + "\" was ignored on purpose: consent must be recorded again with the customer, not carried over from a file.");
            else if (!known.contains(h)) notes.add("Column \"" + h + "\" is not used and was ignored.");
        }
        for (String need : required) if (!header.contains(need)) errors.add(new RowError(1, need, "The file needs a \"" + need + "\" column."));
        if (table.size() - 1 > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        return new Parsed(header, table.subList(1, table.size()), errors, notes);
    }

    private static String cell(List<String> header, List<String> cells, String col) { int i = header.indexOf(col); return i < 0 || i >= cells.size() ? "" : cells.get(i).trim(); }
    private static String nul(String s) { return s.isEmpty() ? null : s; }
    private <T> void check(T in, int line, List<RowError> errors) {
        for (ConstraintViolation<T> v : validator.validate(in)) {
            String field = v.getPropertyPath().toString();
            errors.add(new RowError(line, field, v.getMessage().startsWith("must match") ? friendly(field, v.getMessage()) : v.getMessage()));
        }
    }

    private static String friendly(String field, String fallback) {
        return switch (field) {
            case "phone" -> "Phone must be 6 to 19 characters: digits, spaces or dashes, optionally starting with +.";
            case "gstin" -> "GSTIN must be 15 characters in the usual format, for example 29ABCDE1234F1Z5.";
            case "stateCode" -> "State code must be two digits, for example 29 for Karnataka.";
            case "code" -> "Code must be 1 to 20 letters, digits, _ or - with no spaces.";
            default -> fallback;
        };
    }

    @Transactional
    public Report customers(String csv, boolean dryRun) {
        access.requireAnywhere("customer.manage");
        Parsed p = parse(csv, CUSTOMER_COLS, List.of("name"));
        if (!p.errors.isEmpty()) return new Report(dryRun, p.body.size(), 0, 0, p.errors, p.notes);
        List<CustomerIn> ins = new ArrayList<>(); Set<String> phones = new HashSet<>(); boolean anyLimit = false;
        for (int i = 0; i < p.body.size(); i++) {
            int line = i + 2; List<String> c = p.body.get(i); int before = p.errors.size();
            if (c.size() > p.header.size()) p.errors.add(new RowError(line, "", "This row has more values than the header has columns. Check for an unquoted comma."));
            BigDecimal limit = null; String lim = cell(p.header, c, "creditlimit");
            if (!lim.isEmpty()) try { limit = new BigDecimal(lim); anyLimit |= limit.signum() != 0; } catch (NumberFormatException e) { p.errors.add(new RowError(line, "creditlimit", "Credit limit must be a number.")); }
            String name = cell(p.header, c, "name");
            if (name.isEmpty()) p.errors.add(new RowError(line, "name", "Name is missing."));
            CustomerIn in = new CustomerIn(name.isEmpty() ? "-" : name, nul(cell(p.header, c, "phone")), nul(cell(p.header, c, "email")), nul(cell(p.header, c, "gstin")),
                    nul(cell(p.header, c, "statecode")), nul(cell(p.header, c, "address")), limit, false, null);
            check(in, line, p.errors);
            if (in.gstin() != null && in.stateCode() != null && in.gstin().length() >= 2 && !in.gstin().substring(0, 2).equals(in.stateCode()))
                p.errors.add(new RowError(line, "gstin", "The GSTIN's first two digits must match the state code."));
            if (in.phone() != null) {
                String norm = in.phone().trim();
                if (!phones.add(norm)) p.errors.add(new RowError(line, "phone", "Phone " + norm + " appears more than once in the file."));
                else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM customer WHERE entity_id = :e AND phone = :p)").param("e", entity.currentEntityId()).param("p", norm).query(Boolean.class).single())
                    p.errors.add(new RowError(line, "phone", "A customer with phone " + norm + " already exists."));
            }
            ins.add(in);
        }
        if (anyLimit) access.requireGlobal("customer.manage");
        int valid = (int) ins.size() - distinctBadLines(p.errors);
        if (!p.errors.isEmpty() || dryRun) return new Report(dryRun, ins.size(), Math.max(valid, 0), 0, p.errors, p.notes);
        for (CustomerIn in : ins) customers.create(in);
        return new Report(false, ins.size(), ins.size(), ins.size(), List.of(), p.notes);
    }

    @Transactional
    public Report suppliers(String csv, boolean dryRun) {
        access.requireGlobal("supplier.manage");
        Parsed p = parse(csv, SUPPLIER_COLS, List.of("code", "name", "statecode"));
        if (!p.errors.isEmpty()) return new Report(dryRun, p.body.size(), 0, 0, p.errors, p.notes);
        List<SupplierIn> ins = new ArrayList<>(); Set<String> codes = new HashSet<>(), gstins = new HashSet<>();
        for (int i = 0; i < p.body.size(); i++) {
            int line = i + 2; List<String> c = p.body.get(i);
            if (c.size() > p.header.size()) p.errors.add(new RowError(line, "", "This row has more values than the header has columns. Check for an unquoted comma."));
            Integer days = null; String d = cell(p.header, c, "paymentdays");
            if (!d.isEmpty()) try { days = Integer.parseInt(d); } catch (NumberFormatException e) { p.errors.add(new RowError(line, "paymentdays", "Payment days must be a whole number.")); }
            SupplierIn in = new SupplierIn(cell(p.header, c, "code"), cell(p.header, c, "name"), nul(cell(p.header, c, "gstin")), cell(p.header, c, "statecode"),
                    nul(cell(p.header, c, "contact")), nul(cell(p.header, c, "phone")), nul(cell(p.header, c, "email")), nul(cell(p.header, c, "address")), days, null);
            check(in, line, p.errors);
            if (in.gstin() != null && in.stateCode().length() == 2 && in.gstin().length() >= 2 && !in.gstin().substring(0, 2).equals(in.stateCode()))
                p.errors.add(new RowError(line, "gstin", "The GSTIN's first two digits must match the state code."));
            if (!in.code().isEmpty()) {
                if (!codes.add(in.code().toLowerCase(Locale.ROOT))) p.errors.add(new RowError(line, "code", "Code " + in.code() + " appears more than once in the file."));
                else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier WHERE entity_id = :e AND lower(code) = lower(:c))").param("e", entity.currentEntityId()).param("c", in.code()).query(Boolean.class).single())
                    p.errors.add(new RowError(line, "code", "A supplier with code " + in.code() + " already exists."));
            }
            if (in.gstin() != null) {
                if (!gstins.add(in.gstin())) p.errors.add(new RowError(line, "gstin", "GSTIN " + in.gstin() + " appears more than once in the file."));
                else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier WHERE entity_id = :e AND gstin = :g)").param("e", entity.currentEntityId()).param("g", in.gstin()).query(Boolean.class).single())
                    p.errors.add(new RowError(line, "gstin", "A supplier with GSTIN " + in.gstin() + " already exists."));
            }
            ins.add(in);
        }
        int valid = ins.size() - distinctBadLines(p.errors);
        if (!p.errors.isEmpty() || dryRun) return new Report(dryRun, ins.size(), Math.max(valid, 0), 0, p.errors, p.notes);
        for (SupplierIn in : ins) suppliers.create(in);
        return new Report(false, ins.size(), ins.size(), ins.size(), List.of(), p.notes);
    }

    private static int distinctBadLines(List<RowError> errors) { return (int) errors.stream().map(RowError::line).distinct().count(); }
}
