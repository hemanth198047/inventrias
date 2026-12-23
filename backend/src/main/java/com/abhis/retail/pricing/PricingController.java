package com.abhis.retail.pricing;

import com.abhis.retail.pricing.PricingService.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/pricing")
public class PricingController {
    private final PricingService pricing;
    public PricingController(PricingService pricing) { this.pricing = pricing; }
    @PostMapping("/promotions") @ResponseStatus(HttpStatus.CREATED) public PromotionOut create(@Valid @RequestBody PromotionIn in) { return pricing.create(in); }
    @GetMapping("/promotions") public List<PromotionOut> list(@RequestParam(defaultValue = "false") boolean current) { return pricing.list(current); }
    @GetMapping("/promotions/{id}") public PromotionOut get(@PathVariable UUID id) { return pricing.get(id); }
    @PostMapping("/promotions/{id}/enable") public PromotionOut enable(@PathVariable UUID id, @RequestParam int version) { return pricing.setActive(id, true, version); }
    @PostMapping("/promotions/{id}/disable") public PromotionOut disable(@PathVariable UUID id, @RequestParam int version) { return pricing.setActive(id, false, version); }
    @PostMapping("/quote") public List<QuoteLineOut> quote(@Valid @RequestBody QuoteIn in) { return pricing.quote(in); }
}
