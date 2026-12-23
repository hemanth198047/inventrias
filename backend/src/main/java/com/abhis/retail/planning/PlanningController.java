package com.abhis.retail.planning;

import com.abhis.retail.planning.PlanningService.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/planning")
public class PlanningController {
    private final PlanningService planning;
    public PlanningController(PlanningService planning) { this.planning = planning; }
    @PutMapping("/reorder-rules") public RuleOut rule(@Valid @RequestBody RuleIn in) { return planning.upsert(in); }
    @GetMapping("/suggestions") public List<Suggestion> suggestions() { return planning.suggestions(); }
}
