package com.abhis.retail.integrations;

import com.abhis.retail.integrations.IntegrationService.*;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/integrations")
public class IntegrationController {
    private final IntegrationService integrations; private final ExportService exports;
    public IntegrationController(IntegrationService i, ExportService e) { integrations = i; exports = e; }

    @PostMapping("/connections") @ResponseStatus(HttpStatus.CREATED) public ConnectionOut create(@Valid @RequestBody ConnectionIn in) { return integrations.create(in); }
    @GetMapping("/connections") public List<ConnectionOut> connections() { return integrations.connections(); }
    @PostMapping("/connections/{id}/stock-push") public Map<String, Object> push(@PathVariable UUID id) { var rows = integrations.recordStockPush(id); return Map.of("notice", IntegrationService.SANDBOX_NOTICE, "rows", rows); }

    @PostMapping("/webhooks/{code}")
    public WebhookResult webhook(@PathVariable String code, @RequestHeader(value = "X-Event-Id", required = false) String eventId, @RequestHeader(value = "X-Timestamp", required = false) String ts,
                                 @RequestHeader(value = "X-Signature", required = false) String sig, @RequestBody String body) { return integrations.receive(code, eventId, ts, sig, body); }

    @GetMapping("/orders") public List<OrderOut> orders(@RequestParam(required = false) String status) { return integrations.orders(status); }
    @PostMapping("/orders/{id}/accept") public OrderOut accept(@PathVariable UUID id) { return integrations.accept(id); }
    @PostMapping("/orders/{id}/reject") public OrderOut reject(@PathVariable UUID id, @RequestBody Map<String, String> in) { return integrations.reject(id, in.get("reason")); }

    @GetMapping(value = "/exports/journal.csv", produces = "text/csv")
    public ResponseEntity<String> journal(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) { return csv("journal-" + from + "-" + to, exports.journalCsv(from, to)); }
    @GetMapping(value = "/exports/gst-sales-register.csv", produces = "text/csv")
    public ResponseEntity<String> gst(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) { return csv("gst-sales-register-" + from + "-" + to, exports.gstSalesRegisterCsv(from, to)); }
    private ResponseEntity<String> csv(String name, String body) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".csv\"").header("X-Notice", ExportService.NOTICE).header("X-Content-Type-Options", "nosniff").body(body);
    }
}
