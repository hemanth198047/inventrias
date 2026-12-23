package com.abhis.retail.stockops;

import com.abhis.retail.stockops.StockOpsDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/stock-ops")
public class StockOpsController {
    private final TransferService transfers; private final CountService counts; private final SerialService serials; private final ConversionService conversions;
    public StockOpsController(TransferService t, CountService c, SerialService s, ConversionService v) { transfers = t; counts = c; serials = s; conversions = v; }

    @PostMapping("/transfers") @ResponseStatus(HttpStatus.CREATED) public TransferOut createTransfer(@Valid @RequestBody TransferIn in) { return transfers.create(in); }
    @GetMapping("/transfers") public Page<TransferOut> listTransfers(@RequestParam(required = false) String status, @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) { return transfers.list(status, limit, offset); }
    @GetMapping("/transfers/{id}") public TransferOut transfer(@PathVariable UUID id) { return transfers.get(id); }
    @PostMapping("/transfers/{id}/send") public TransferOut send(@PathVariable UUID id) { return transfers.send(id); }
    @PostMapping("/transfers/{id}/receive") public TransferOut receive(@PathVariable UUID id, @Valid @RequestBody ReceiveIn in) { return transfers.receive(id, in); }
    @PostMapping("/transfers/{id}/cancel") public TransferOut cancelTransfer(@PathVariable UUID id) { return transfers.cancel(id); }

    @PostMapping("/counts") @ResponseStatus(HttpStatus.CREATED) public CountOut startCount(@Valid @RequestBody CountStartIn in) { return counts.start(in); }
    @GetMapping("/counts/{id}") public CountOut count(@PathVariable UUID id) { return counts.get(id); }
    @PutMapping("/counts/{id}/entries") public CountOut enter(@PathVariable UUID id, @Valid @RequestBody CountEntriesIn in) { return counts.enter(id, in); }
    @PostMapping("/counts/{id}/submit") public CountOut submit(@PathVariable UUID id, @RequestBody(required = false) CountSubmitIn in) { return counts.submit(id, in == null ? new CountSubmitIn(Boolean.FALSE) : in); }
    @PostMapping("/counts/{id}/approve") public CountOut approve(@PathVariable UUID id) { return counts.approve(id); }
    @PostMapping("/counts/{id}/cancel") public CountOut cancelCount(@PathVariable UUID id) { return counts.cancel(id); }

    @PostMapping("/serials/receive") @ResponseStatus(HttpStatus.CREATED) public Map<String, Object> receiveSerials(@Valid @RequestBody SerialReceiveIn in) { return serials.receive(in); }
    @GetMapping("/serials/{serial}") public SerialOut serial(@PathVariable String serial) { return serials.lookup(serial); }

    @PostMapping("/repack") @ResponseStatus(HttpStatus.CREATED) public ConversionOut repack(@Valid @RequestBody RepackIn in) { return conversions.repack(in); }
    @PostMapping("/boms") @ResponseStatus(HttpStatus.CREATED) public BomOut createBom(@Valid @RequestBody BomIn in) { return conversions.createBom(in); }
    @GetMapping("/boms") public List<BomOut> boms() { return conversions.listBoms(); }
    @PostMapping("/assemble") @ResponseStatus(HttpStatus.CREATED) public ConversionOut assemble(@Valid @RequestBody AssembleIn in) { return conversions.assemble(in); }
    @GetMapping("/conversions/{id}") public ConversionOut conversion(@PathVariable UUID id) { return conversions.get(id); }
}
