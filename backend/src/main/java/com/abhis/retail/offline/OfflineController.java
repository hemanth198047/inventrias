package com.abhis.retail.offline;

import com.abhis.retail.offline.OfflineSyncService.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/offline")
public class OfflineController {
    private final OfflineSyncService sync;
    public OfflineController(OfflineSyncService sync) { this.sync = sync; }
    @PostMapping("/sales/sync") public SyncOut sync(@Valid @RequestBody SyncIn in) { return sync.sync(in); }
    @GetMapping("/exceptions") public List<ExceptionOut> exceptions(@RequestParam(required = false) String status) { return sync.exceptions(status); }
    @GetMapping(value = "/exceptions/{id}/payload", produces = "application/json") public String payload(@PathVariable UUID id) { return sync.payload(id); }
    @PostMapping("/exceptions/{id}/resolve") public ExceptionOut resolve(@PathVariable UUID id, @Valid @RequestBody ResolveIn in) { return sync.resolve(id, in); }
}
