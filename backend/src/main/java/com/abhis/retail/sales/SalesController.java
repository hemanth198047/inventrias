package com.abhis.retail.sales;

import com.abhis.retail.sales.SalesDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/sales")
public class SalesController {
    private final CustomerService customers; private final TillService tills; private final SaleService sales;
    public SalesController(CustomerService customers, TillService tills, SaleService sales) { this.customers = customers; this.tills = tills; this.sales = sales; }

    @GetMapping("/customers") public Page<CustomerOut> customers(@RequestParam(required = false) String q, @RequestParam(defaultValue = "25") int limit, @RequestParam(defaultValue = "0") int offset) { return customers.search(q, limit, offset); }
    @GetMapping("/customers/{id}") public CustomerOut customer(@PathVariable UUID id) { return customers.get(id); }
    @PostMapping("/customers") @ResponseStatus(HttpStatus.CREATED) public CustomerOut createCustomer(@Valid @RequestBody CustomerIn in) { return customers.create(in); }
    @PutMapping("/customers/{id}") public CustomerOut updateCustomer(@PathVariable UUID id, @Valid @RequestBody CustomerIn in) { return customers.update(id, in); }
    @PostMapping("/receipts") @ResponseStatus(HttpStatus.CREATED) public ReceiptOut receipt(@Valid @RequestBody ReceiptIn in) { return sales.receipt(in); }

    @PostMapping("/tills") @ResponseStatus(HttpStatus.CREATED) public TillOut createTill(@Valid @RequestBody TillIn in) { return tills.createTill(in); }
    @GetMapping("/tills") public List<TillOut> tills(@RequestParam UUID locationId) { return tills.tills(locationId); }
    @PostMapping("/shifts") @ResponseStatus(HttpStatus.CREATED) public ShiftOut open(@Valid @RequestBody OpenShiftIn in) { return tills.open(in); }
    @GetMapping("/shifts/{id}") public ShiftOut shift(@PathVariable UUID id) { return tills.get(id); }
    @PostMapping("/shifts/{id}/cash") public ShiftOut cash(@PathVariable UUID id, @Valid @RequestBody CashMoveIn in) { return tills.cashMove(id, in); }
    @PostMapping("/shifts/{id}/close") public ShiftOut close(@PathVariable UUID id, @Valid @RequestBody CloseShiftIn in) { return tills.close(id, in); }

    @PostMapping("/invoices") @ResponseStatus(HttpStatus.CREATED) public SaleOut sell(@Valid @RequestBody SaleIn in) { return sales.create(in); }
    @GetMapping("/invoices") public Page<SaleSummary> list(@RequestParam(required = false) String q, @RequestParam(required = false) UUID customerId, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                                           @RequestParam(defaultValue = "25") int limit, @RequestParam(defaultValue = "0") int offset) { return sales.list(q, customerId, from, to, limit, offset); }
    @GetMapping("/invoices/{id}") public SaleOut sale(@PathVariable UUID id) { return sales.get(id); }
    @GetMapping("/invoices/{id}/document") public InvoiceDocument document(@PathVariable UUID id) { return sales.document(id); }
    @GetMapping("/invoices/by-number") public SaleOut byNumber(@RequestParam String number) { return sales.get(sales.idByInvoice(number)); }
    @PostMapping("/returns") @ResponseStatus(HttpStatus.CREATED) public ReturnOut ret(@Valid @RequestBody ReturnIn in) { return sales.takeReturn(in); }
    @GetMapping("/upi-payload") public UpiPayload upi(@RequestParam BigDecimal amount, @RequestParam(required = false) String note) { return sales.upiPayload(amount, note); }
}
