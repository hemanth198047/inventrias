package com.abhis.retail.migration;

import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/migration")
public class MigrationController {
    private final ProductImportService products;
    private final PartyImportService parties;
    private final OpeningStockImportService openingStock; private final PartyBalanceImportService balances; private final SalesHistoryImportService history; private final LoyaltyBalanceImportService loyaltyBalances;
    public MigrationController(ProductImportService products, PartyImportService parties, OpeningStockImportService openingStock, PartyBalanceImportService balances, SalesHistoryImportService history, LoyaltyBalanceImportService loyaltyBalances) { this.loyaltyBalances = loyaltyBalances; this.history = history; this.balances = balances; this.products = products; this.parties = parties; this.openingStock = openingStock; }

    /** Body is the CSV text. dryRun defaults to true so a file is always checked before anything is written. */
    @PostMapping(value = "/products", consumes = {"text/csv", "text/plain"})
    public ProductImportService.Report importProducts(@RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun,
                                                      @RequestParam(defaultValue = "false") boolean activate, @RequestParam(required = false) UUID locationId) {
        return products.run(csv, dryRun, activate, locationId);
    }

    @PostMapping(value = "/customers", consumes = {"text/csv", "text/plain"})
    public PartyImportService.Report importCustomers(@RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun) { return parties.customers(csv, dryRun); }

    @PostMapping(value = "/suppliers", consumes = {"text/csv", "text/plain"})
    public PartyImportService.Report importSuppliers(@RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun) { return parties.suppliers(csv, dryRun); }

    /** Opening stock for one location (plain, batch and serial rows). Dry run by default. */
    @PostMapping(value = "/opening-stock", consumes = {"text/csv", "text/plain"})
    public OpeningStockImportService.Report importOpeningStock(@RequestBody String csv, @RequestParam UUID locationId, @RequestParam(defaultValue = "true") boolean dryRun) { return openingStock.run(csv, locationId, dryRun); }

    /** What customers owe / what is owed to suppliers on the as-of date. kind = customers or suppliers. Dry run by default. */
    @PostMapping(value = "/balances/{kind}", consumes = {"text/csv", "text/plain"})
    public PartyBalanceImportService.Report importBalances(@PathVariable String kind, @RequestBody String csv,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate asOf,
            @RequestParam(defaultValue = "true") boolean dryRun) { return balances.run(kind, csv, asOf, dryRun); }

    /** Customers' loyalty points and store credit on the as-of date (matched by phone). Dry run by default. */
    @PostMapping(value = "/loyalty-balances", consumes = {"text/csv", "text/plain"})
    public LoyaltyBalanceImportService.Report importLoyaltyBalances(@RequestBody String csv,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate asOf,
            @RequestParam(defaultValue = "true") boolean dryRun) { return loyaltyBalances.run(csv, asOf, dryRun); }

    /** Archive of invoices from the previous system (look-up and totals only; not part of this system's books). */
    @PostMapping(value = "/sales-history", consumes = {"text/csv", "text/plain"})
    public SalesHistoryImportService.Report importSalesHistory(@RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun) { return history.run(csv, dryRun); }
    @GetMapping("/sales-history")
    public java.util.List<SalesHistoryImportService.HistoricSale> searchHistory(@RequestParam(required = false) String q,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) { return history.search(q, from, to, limit, offset); }
    @GetMapping("/sales-history/monthly") public java.util.List<SalesHistoryImportService.Month> historyMonthly() { return history.monthly(); }
}
