package com.abhis.retail.purchasing;

import com.abhis.retail.purchasing.PurchasingDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/purchasing")
public class PurchasingController {
    public record VersionIn(int version) {}
    public record ReasonIn(String reason) {}
    public record ActiveIn(boolean active) {}
    private final SupplierService suppliers; private final PurchaseOrderService orders; private final ReceivingService receiving; private final BillService bills;
    public PurchasingController(SupplierService suppliers, PurchaseOrderService orders, ReceivingService receiving, BillService bills) { this.suppliers = suppliers; this.orders = orders; this.receiving = receiving; this.bills = bills; }

    @GetMapping("/suppliers") public Page<SupplierOut> suppliers(@RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean includeInactive, @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) { return suppliers.list(q, includeInactive, limit, offset); }
    @GetMapping("/suppliers/{id}") public SupplierOut supplier(@PathVariable UUID id) { return suppliers.get(id); }
    @PostMapping("/suppliers") @ResponseStatus(HttpStatus.CREATED) public SupplierOut createSupplier(@Valid @RequestBody SupplierIn in) { return suppliers.create(in); }
    @PutMapping("/suppliers/{id}") public SupplierOut updateSupplier(@PathVariable UUID id, @Valid @RequestBody SupplierIn in) { return suppliers.update(id, in); }
    @PostMapping("/suppliers/{id}/active") public SupplierOut active(@PathVariable UUID id, @RequestBody ActiveIn in) { return suppliers.setActive(id, in.active()); }

    @GetMapping("/orders") public Page<PoSummary> orders(@RequestParam(required = false) String status, @RequestParam(required = false) UUID supplierId, @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) { return orders.list(status, supplierId, limit, offset); }
    @GetMapping("/orders/{id}") public PoOut order(@PathVariable UUID id) { return orders.get(id); }
    @PostMapping("/orders") @ResponseStatus(HttpStatus.CREATED) public PoOut createOrder(@Valid @RequestBody PoIn in) { return orders.create(in); }
    @PostMapping("/orders/{id}/approve") public PoOut approve(@PathVariable UUID id, @RequestBody VersionIn in) { return orders.approve(id, in.version()); }
    @PostMapping("/orders/{id}/cancel") public PoOut cancel(@PathVariable UUID id, @RequestBody ReasonIn in) { return orders.cancel(id, in.reason()); }
    @PostMapping("/orders/{id}/close") public PoOut close(@PathVariable UUID id, @RequestBody ReasonIn in) { return orders.close(id, in.reason()); }

    @PostMapping("/receipts") @ResponseStatus(HttpStatus.CREATED) public GrnOut receive(@Valid @RequestBody GrnIn in) { return receiving.receive(in); }
    @GetMapping("/receipts/{id}") public GrnOut receipt(@PathVariable UUID id) { return receiving.get(id); }
    @PostMapping("/receipts/{id}/reverse") public GrnOut reverseReceipt(@PathVariable UUID id, @Valid @RequestBody ReverseGrnIn in) { return receiving.reverse(id, in); }
    @PostMapping("/returns") @ResponseStatus(HttpStatus.CREATED) public ReturnOut supplierReturn(@Valid @RequestBody ReturnIn in) { return receiving.returnToSupplier(in); }

    @GetMapping("/bills") public Page<BillOut> bills(@RequestParam(required = false) UUID supplierId, @RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean openOnly, @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) { return bills.list(supplierId, status, openOnly, limit, offset); }
    @GetMapping("/bills/{id}") public BillOut bill(@PathVariable UUID id) { return bills.get(id); }
    @PostMapping("/bills") @ResponseStatus(HttpStatus.CREATED) public BillOut enterBill(@Valid @RequestBody BillIn in) { return bills.enter(in); }
    @PostMapping("/bills/{id}/cancel") public BillOut cancelBill(@PathVariable UUID id, @RequestBody ReasonIn in) { return bills.cancel(id, in.reason()); }
    @PostMapping("/payments") @ResponseStatus(HttpStatus.CREATED) public PaymentOut pay(@Valid @RequestBody PaymentIn in) { return bills.pay(in); }
    @GetMapping("/payables") public List<PayableRow> payables() { return bills.payables(); }
}
