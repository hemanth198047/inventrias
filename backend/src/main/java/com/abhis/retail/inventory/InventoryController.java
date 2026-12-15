package com.abhis.retail.inventory;

import com.abhis.retail.inventory.InventoryDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {
    private final InventoryService service;
    public InventoryController(InventoryService service) { this.service = service; }

    @GetMapping("/stock")
    public Page<StockRow> stock(@RequestParam(required = false) UUID locationId, @RequestParam(required = false) String q,
                                @RequestParam(defaultValue = "false") boolean includeZero,
                                @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        return service.stock(locationId, q, includeZero, limit, offset);
    }
    @GetMapping("/ledger")
    public Page<MovementOut> ledger(@RequestParam(required = false) UUID locationId, @RequestParam(required = false) UUID variantId,
                                    @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        return service.ledger(locationId, variantId, limit, offset);
    }
    @PostMapping("/movements") @ResponseStatus(HttpStatus.CREATED) public PostResult post(@Valid @RequestBody ManualMovementIn in) { return service.manual(in); }
    @PostMapping("/movements/{id}/reverse") @ResponseStatus(HttpStatus.CREATED) public PostResult reverse(@PathVariable long id, @Valid @RequestBody ReverseIn in) { return service.reverse(id, in); }
    @PostMapping("/reservations") @ResponseStatus(HttpStatus.CREATED) public ReservationOut reserve(@Valid @RequestBody ReserveIn in) { return service.reserve(in); }
    @PostMapping("/reservations/{id}/release") public ReservationOut release(@PathVariable UUID id) { return service.release(id); }
}
