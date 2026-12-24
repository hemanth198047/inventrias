package com.abhis.retail.restaurant;

import com.abhis.retail.restaurant.RestaurantService.*;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurant")
@ConditionalOnProperty(name = "retail.features.restaurant", havingValue = "true")
public class RestaurantController {
    private final RestaurantService svc;
    public RestaurantController(RestaurantService svc) { this.svc = svc; }
    @PostMapping("/tables") @ResponseStatus(HttpStatus.CREATED) public TableOut createTable(@Valid @RequestBody TableIn in) { return svc.createTable(in); }
    @GetMapping("/tables") public List<TableOut> tables(@RequestParam UUID locationId) { return svc.tables(locationId); }
    @PostMapping("/orders") @ResponseStatus(HttpStatus.CREATED) public KotOut open(@Valid @RequestBody OpenIn in) { return svc.open(in); }
    @GetMapping("/orders/{id}") public KotOut get(@PathVariable UUID id) { return svc.get(id); }
    @PostMapping("/orders/{id}/lines") public KotOut add(@PathVariable UUID id, @Valid @RequestBody AddLineIn in) { return svc.addLine(id, in); }
    @PostMapping("/orders/{id}/bill") public KotOut bill(@PathVariable UUID id, @Valid @RequestBody BillIn in) { return svc.bill(id, in); }
    @PostMapping("/orders/{id}/move") public KotOut move(@PathVariable UUID id, @Valid @RequestBody MoveIn in) { return svc.move(id, in); }
    @PostMapping("/orders/{id}/split") public SplitOut split(@PathVariable UUID id, @Valid @RequestBody SplitIn in) { return svc.split(id, in); }
    @PostMapping("/orders/{id}/cancel") public KotOut cancel(@PathVariable UUID id, @Valid @RequestBody VoidIn in) { return svc.cancel(id, in); }
    @PostMapping("/lines/{id}/status") public KotOut status(@PathVariable UUID id, @Valid @RequestBody StatusIn in) { return svc.setLineStatus(id, in); }
    @PostMapping("/lines/{id}/void") public KotOut voidLine(@PathVariable UUID id, @Valid @RequestBody VoidIn in) { return svc.voidLine(id, in); }
    @GetMapping("/kitchen") public List<Map<String, Object>> kitchen(@RequestParam UUID locationId) { return svc.kitchenBoard(locationId); }
}
