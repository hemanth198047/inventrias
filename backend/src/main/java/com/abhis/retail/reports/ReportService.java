package com.abhis.retail.reports;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.comms.CommsService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.planning.PlanningService;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** Scheduled CSV reports. Runs are stored and emailed through the outbox (sandbox until a real provider exists). Scheduled runs cover the whole business or the chosen location, regardless of who created them. */
@Service
public class ReportService {
    public record ReportIn(@NotBlank @Size(max = 100) String name, @NotBlank String kind, @NotBlank String frequency, UUID locationId, String recipients, OffsetDateTime firstRunAt) {}
    public record ReportOut(UUID id, String name, String kind, String frequency, UUID locationId, String recipients, Instant nextRunAt, Instant lastRunAt, boolean active) {}
    public record RunOut(UUID id, UUID reportId, Instant startedAt, String status, int rowCount, String error) {}

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s,]+@[^@\\s,]+\\.[^@\\s,]+$");
    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit; private final CommsService comms; private final PlanningService planning; private final org.springframework.transaction.support.TransactionTemplate isolated;
    public ReportService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, CommsService comms, PlanningService planning, org.springframework.transaction.PlatformTransactionManager tm) {
        this.isolated = new org.springframework.transaction.support.TransactionTemplate(tm); this.isolated.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW); this.isolated.setReadOnly(true); this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.comms = comms; this.planning = planning; }

    @Transactional
    public ReportOut create(ReportIn in) {
        access.requireGlobal("report.manage");
        if (!List.of("SALES_SUMMARY", "STOCK_VALUATION", "LOW_STOCK").contains(in.kind())) throw new Errors.Invalid("Unknown report kind.");
        if (!List.of("DAILY", "WEEKLY", "MONTHLY").contains(in.frequency())) throw new Errors.Invalid("Frequency must be DAILY, WEEKLY or MONTHLY.");
        String rec = normaliseRecipients(in.recipients());
        UUID id = jdbc.sql("INSERT INTO scheduled_report(entity_id, name, kind, frequency, location_id, recipients, next_run_at, created_by) VALUES (:e,:n,:k,:f,:l,:r,:t,:u) RETURNING id")
                .param("e", entity.currentEntityId()).param("n", in.name().trim()).param("k", in.kind()).param("f", in.frequency()).param("l", in.locationId()).param("r", rec)
                .param("t", in.firstRunAt() == null ? OffsetDateTime.now() : in.firstRunAt()).param("u", access.currentUserId()).query(UUID.class).single();
        audit.record("REPORT_SCHEDULED", "scheduled_report", id.toString(), in.locationId(), Map.of("kind", in.kind()));
        return get(id);
    }

    private static String normaliseRecipients(String r) {
        if (r == null || r.isBlank()) return "";
        List<String> out = new ArrayList<>();
        for (String s : r.split(",")) { String t = s.trim(); if (t.isEmpty()) continue; if (!EMAIL.matcher(t).matches()) throw new Errors.Invalid("'" + t + "' is not an email address."); out.add(t.toLowerCase(Locale.ROOT)); }
        return String.join(",", out);
    }

    public ReportOut get(UUID id) {
        access.requireAnywhere("report.read");
        return jdbc.sql("SELECT id, name, kind, frequency, location_id, recipients, next_run_at, last_run_at, is_active FROM scheduled_report WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new ReportOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(), rs.getBoolean(9)))
                .optional().orElseThrow(() -> new Errors.NotFound("Report not found."));
    }

    public List<ReportOut> list() {
        access.requireAnywhere("report.read");
        return jdbc.sql("SELECT id FROM scheduled_report WHERE entity_id = :e ORDER BY name").param("e", entity.currentEntityId()).query(UUID.class).list().stream().map(this::get).toList();
    }

    @Transactional
    public RunOut runNow(UUID id) { access.requireGlobal("report.manage"); get(id); return run(id); }

    @Transactional
    public void setActive(UUID id, boolean active) {
        access.requireGlobal("report.manage");
        if (jdbc.sql("UPDATE scheduled_report SET is_active = :a WHERE id = :i AND entity_id = :e").param("a", active).param("i", id).param("e", entity.currentEntityId()).update() == 0) throw new Errors.NotFound("Report not found.");
    }

    public String csv(UUID runId) {
        access.requireAnywhere("report.read");
        return jdbc.sql("SELECT r.csv FROM report_run r JOIN scheduled_report s ON s.id = r.report_id WHERE r.id = :i AND s.entity_id = :e AND r.status = 'OK'").param("i", runId).param("e", entity.currentEntityId()).query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Run not found."));
    }

    public List<RunOut> runs(UUID reportId) {
        access.requireAnywhere("report.read");
        return jdbc.sql("SELECT r.id, r.report_id, r.started_at, r.status, r.row_count, r.error FROM report_run r JOIN scheduled_report s ON s.id = r.report_id WHERE r.report_id = :i AND s.entity_id = :e ORDER BY r.started_at DESC LIMIT 50").param("i", reportId).param("e", entity.currentEntityId())
                .query((rs, n) -> new RunOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getInt(5), rs.getString(6))).list();
    }

    @Scheduled(fixedDelayString = "${retail.reports.tick-ms:60000}", initialDelayString = "${retail.reports.initial-delay-ms:45000}")
    public void tick() {
        try { runDue(); } catch (RuntimeException ex) { org.slf4j.LoggerFactory.getLogger(ReportService.class).warn("Report scheduler failed: {}", ex.toString()); }
    }

    @Transactional
    public int runDue() {
        var due = jdbc.sql("SELECT id FROM scheduled_report WHERE is_active AND next_run_at <= now() ORDER BY next_run_at LIMIT 20 FOR UPDATE SKIP LOCKED").query(UUID.class).list();
        for (UUID id : due) run(id);
        return due.size();
    }

    private RunOut run(UUID id) {
        var r = jdbc.sql("SELECT entity_id, name, kind, frequency, location_id, recipients FROM scheduled_report WHERE id = :i FOR UPDATE").param("i", id)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6)}).single();
        UUID e = (UUID) r[0]; String name = (String) r[1], kind = (String) r[2], freq = (String) r[3], recipients = (String) r[5]; UUID loc = (UUID) r[4];
        UUID runId; int rows = 0; String status = "OK", error = null, csv = null;
        try {
            // Generated in its own read-only transaction: a failing query must not poison the one that records the FAILED run.
            List<List<String>> table = isolated.execute(st -> switch (kind) {
                case "SALES_SUMMARY" -> salesSummary(e, loc, freq);
                case "STOCK_VALUATION" -> stockValuation(e, loc);
                default -> lowStock(e, loc);
            });
            rows = table.size() - 1; csv = toCsv(table);
        } catch (RuntimeException ex) { status = "FAILED"; error = ex.getMessage() == null ? ex.toString() : ex.getMessage(); }
        runId = jdbc.sql("INSERT INTO report_run(report_id, status, row_count, csv, error) VALUES (:r,:s,:n,:c,:x) RETURNING id").param("r", id).param("s", status).param("n", rows).param("c", csv).param("x", error).query(UUID.class).single();
        String interval = switch (freq) { case "DAILY" -> "1 day"; case "WEEKLY" -> "7 days"; default -> "1 month"; };
        jdbc.sql("UPDATE scheduled_report SET last_run_at = now(), next_run_at = GREATEST(next_run_at + CAST(:i AS interval), now() + interval '1 minute') WHERE id = :id").param("i", interval).param("id", id).update();
        if (status.equals("OK")) for (String to : recipients.split(",")) if (!to.isBlank())
            comms.enqueueEmail(e, to.trim(), name, name + ": " + rows + " rows. Open the app to download the CSV for this run (" + runId + ").", "report:" + runId + ":" + to.trim());
        audit.record("REPORT_RUN", "scheduled_report", id.toString(), loc, Map.of("status", status, "rows", rows));
        return new RunOut(runId, id, Instant.now(), status, rows, error);
    }

    private List<List<String>> salesSummary(UUID e, UUID loc, String freq) {
        int days = switch (freq) { case "DAILY" -> 1; case "WEEKLY" -> 7; default -> 30; };
        List<List<String>> t = new ArrayList<>(); t.add(List.of("date", "invoices", "taxable", "gst", "total", "returns_total"));
        var rows = jdbc.sql("""
                SELECT d::date, coalesce(s.n,0), coalesce(s.tx,0), coalesce(s.gst,0), coalesce(s.tot,0), coalesce(r.tot,0)
                FROM generate_series((now() AT TIME ZONE 'Asia/Kolkata')::date - :n, (now() AT TIME ZONE 'Asia/Kolkata')::date - 1, interval '1 day') d
                LEFT JOIN (SELECT (sold_at AT TIME ZONE 'Asia/Kolkata')::date AS day, count(*) n, sum(taxable) tx, sum(cgst+sgst+igst+cess) gst, sum(total) tot FROM sale WHERE entity_id = :e AND (CAST(:l AS uuid) IS NULL OR location_id = :l) GROUP BY 1) s ON s.day = d::date
                LEFT JOIN (SELECT (returned_at AT TIME ZONE 'Asia/Kolkata')::date AS day, sum(total) tot FROM sale_return WHERE entity_id = :e AND (CAST(:l AS uuid) IS NULL OR location_id = :l) GROUP BY 1) r ON r.day = d::date
                ORDER BY 1""").param("n", days).param("e", e).param("l", loc)
                .query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getBigDecimal(3).toPlainString(), rs.getBigDecimal(4).toPlainString(), rs.getBigDecimal(5).toPlainString(), rs.getBigDecimal(6).toPlainString())).list();
        t.addAll(rows); return t;
    }

    private List<List<String>> stockValuation(UUID e, UUID loc) {
        List<List<String>> t = new ArrayList<>(); t.add(List.of("location", "sku", "item", "on_hand", "avg_cost", "value"));
        t.addAll(jdbc.sql("""
                SELECT l.code::text, v.sku::text, p.name, sum(b.on_hand), CASE WHEN sum(b.on_hand) = 0 THEN 0 ELSE round(sum(b.on_hand*b.avg_cost)/sum(b.on_hand), 4) END, round(sum(b.on_hand*b.avg_cost), 2)
                FROM stock_balance b JOIN product_variant v ON v.id = b.variant_id JOIN product p ON p.id = v.product_id JOIN location l ON l.id = b.location_id
                WHERE l.entity_id = :e AND (CAST(:l AS uuid) IS NULL OR b.location_id = :l) GROUP BY l.code, v.sku, p.name HAVING sum(b.on_hand) <> 0 ORDER BY l.code, v.sku""").param("e", e).param("l", loc)
                .query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4).toPlainString(), rs.getBigDecimal(5).toPlainString(), rs.getBigDecimal(6).toPlainString())).list());
        return t;
    }

    private List<List<String>> lowStock(UUID e, UUID loc) {
        List<List<String>> t = new ArrayList<>(); t.add(List.of("location", "sku", "item", "available", "on_order", "min", "target", "suggested_qty"));
        for (var s : planning.suggestions(e, new AccessPolicy.Scope(true, Set.of()))) {
            if (loc != null && !loc.equals(s.locationId())) continue;
            t.add(List.of(s.locationCode(), s.sku(), s.name(), s.available().toPlainString(), s.onOrder().toPlainString(), s.minQty().toPlainString(), s.targetQty().toPlainString(), s.suggestedQty().toPlainString()));
        }
        return t;
    }

    /** RFC 4180 quoting, plus a leading apostrophe on cells a spreadsheet would run as a formula. */
    public static String toCsv(List<List<String>> table) {
        StringBuilder sb = new StringBuilder();
        for (List<String> row : table) {
            for (int i = 0; i < row.size(); i++) {
                String c = row.get(i) == null ? "" : row.get(i);
                if (!c.isEmpty() && "=+-@\t\r".indexOf(c.charAt(0)) >= 0 && !c.matches("-?[0-9]+(\\.[0-9]+)?")) c = "'" + c;
                if (c.contains(",") || c.contains("\"") || c.contains("\n") || c.contains("\r")) c = "\"" + c.replace("\"", "\"\"") + "\"";
                if (i > 0) sb.append(',');
                sb.append(c);
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }
}
