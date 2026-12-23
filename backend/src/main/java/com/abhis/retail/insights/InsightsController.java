package com.abhis.retail.insights;

import com.abhis.retail.insights.InsightsService.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/insights")
public class InsightsController {
    private final InsightsService insights;
    public InsightsController(InsightsService insights) { this.insights = insights; }
    @GetMapping("/owner") public OwnerOverview owner(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID locationId) { return insights.owner(from, to, locationId); }
    @GetMapping("/executive") public Executive executive(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) { return insights.executive(from, to); }
    @GetMapping("/buyer/cover") public List<CoverRow> cover(@RequestParam UUID locationId) { return insights.cover(locationId); }
    @GetMapping("/buyer/previous-order") public PreviousOrder previous(@RequestParam UUID supplierId) { return insights.previousOrder(supplierId); }
    @GetMapping("/buyer/basket-check") public BasketCheck basket(@RequestParam UUID supplierId, @RequestParam BigDecimal value) { return insights.basketCheck(supplierId, value); }
    @PutMapping("/buyer/suppliers/{id}/terms") @ResponseStatus(HttpStatus.NO_CONTENT) public void terms(@PathVariable UUID id, @RequestBody TermsIn in) { insights.setTerms(id, in); }
}
