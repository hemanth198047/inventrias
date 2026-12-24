package com.abhis.retail.migration;

import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/migration")
public class MigrationController {
    private final ProductImportService products;
    private final PartyImportService parties;
    public MigrationController(ProductImportService products, PartyImportService parties) { this.products = products; this.parties = parties; }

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
}
