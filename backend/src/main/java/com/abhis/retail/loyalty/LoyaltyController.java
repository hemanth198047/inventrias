package com.abhis.retail.loyalty;

import com.abhis.retail.loyalty.LoyaltyService.*;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/loyalty")
public class LoyaltyController {
    private final LoyaltyService loyalty;
    public LoyaltyController(LoyaltyService loyalty) { this.loyalty = loyalty; }
    @GetMapping("/customers/{id}") public Account account(@PathVariable UUID id) { return loyalty.account(id); }
    @PostMapping("/redeem") public RedeemOut redeem(@RequestBody RedeemIn in) { return loyalty.redeem(in); }
    @PostMapping("/adjust") public Account adjust(@RequestBody AdjustIn in) { return loyalty.adjust(in); }
}
