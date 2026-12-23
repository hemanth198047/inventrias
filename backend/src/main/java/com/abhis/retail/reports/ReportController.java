package com.abhis.retail.reports;

import com.abhis.retail.reports.ReportService.*;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/reports")
public class ReportController {
    private final ReportService reports;
    public ReportController(ReportService reports) { this.reports = reports; }
    @PostMapping("/scheduled") @ResponseStatus(HttpStatus.CREATED) public ReportOut create(@Valid @RequestBody ReportIn in) { return reports.create(in); }
    @GetMapping("/scheduled") public List<ReportOut> list() { return reports.list(); }
    @PostMapping("/scheduled/{id}/run") public RunOut run(@PathVariable UUID id) { return reports.runNow(id); }
    @PostMapping("/scheduled/{id}/pause") @ResponseStatus(HttpStatus.NO_CONTENT) public void pause(@PathVariable UUID id) { reports.setActive(id, false); }
    @PostMapping("/scheduled/{id}/resume") @ResponseStatus(HttpStatus.NO_CONTENT) public void resume(@PathVariable UUID id) { reports.setActive(id, true); }
    @GetMapping("/scheduled/{id}/runs") public List<RunOut> runs(@PathVariable UUID id) { return reports.runs(id); }
    @GetMapping(value = "/runs/{runId}/csv", produces = "text/csv") public ResponseEntity<String> csv(@PathVariable UUID runId) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"report-" + runId + ".csv\"").header("X-Content-Type-Options", "nosniff").body(reports.csv(runId));
    }
}
