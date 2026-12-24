package com.abhis.retail.catalogue;

import com.abhis.retail.catalogue.CatalogueDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/catalogue")
public class CatalogueController {
    private final CatalogueService service;
    public CatalogueController(CatalogueService service) { this.service = service; }

    @GetMapping("/products")
    public Page<ProductSummary> search(@RequestParam(required = false) String q, @RequestParam(required = false) String state,
                                       @RequestParam(required = false) UUID categoryId,
                                       @RequestParam(defaultValue = "25") int limit, @RequestParam(defaultValue = "0") int offset) {
        return service.search(q, state, categoryId, limit, offset);
    }
    @GetMapping("/products/{id}") public ProductDetail get(@PathVariable UUID id) { return service.get(id); }
    @PostMapping("/products") @ResponseStatus(HttpStatus.CREATED) public ProductDetail create(@Valid @RequestBody ProductIn in) { return service.create(in); }
    @PutMapping("/products/{id}") public ProductDetail update(@PathVariable UUID id, @Valid @RequestBody ProductUpdate in) { return service.update(id, in); }
    @PutMapping("/variants/{variantId}/prices") public ProductDetail prices(@PathVariable UUID variantId, @Valid @RequestBody PriceUpdate in) { return service.updatePrices(variantId, in); }
    @PostMapping("/products/{id}/lifecycle") public ProductDetail lifecycle(@PathVariable UUID id, @Valid @RequestBody LifecycleChange in) { return service.changeLifecycle(id, in); }
    @PostMapping("/products/{id}/variants") @ResponseStatus(HttpStatus.CREATED) public ProductDetail addVariant(@PathVariable UUID id, @Valid @RequestBody VariantIn in) { return service.addVariant(id, in); }
    @PostMapping("/variants/{variantId}/barcodes") @ResponseStatus(HttpStatus.CREATED) public ProductDetail addBarcode(@PathVariable UUID variantId, @Valid @RequestBody BarcodeIn in) { return service.addBarcode(variantId, in); }
    @GetMapping("/lookup") public List<LookupHit> lookup(@RequestParam String code) { return service.lookup(code); }
}
