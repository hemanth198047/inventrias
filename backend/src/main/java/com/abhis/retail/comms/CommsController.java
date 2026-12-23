package com.abhis.retail.comms;

import com.abhis.retail.comms.CommsService.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/comms")
public class CommsController {
    private final CommsService comms;
    public CommsController(CommsService comms) { this.comms = comms; }
    @PostMapping("/messages") @ResponseStatus(HttpStatus.CREATED) public MessageOut send(@Valid @RequestBody SendIn in) { return comms.enqueue(in); }
    @GetMapping("/messages") public List<MessageOut> list(@RequestParam(required = false) String status, @RequestParam(defaultValue = "50") int limit) { return comms.list(status, limit); }
    @PostMapping("/dispatch") public DispatchOut dispatch() { return comms.dispatchNow(); }
    @GetMapping("/provider") public Map<String, Object> provider() { return comms.providerInfo(); }
}
