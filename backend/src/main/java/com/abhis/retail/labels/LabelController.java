package com.abhis.retail.labels;

import com.abhis.retail.labels.LabelService.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/labels")
public class LabelController {
    private final LabelService labels;
    public LabelController(LabelService labels) { this.labels = labels; }
    @PostMapping("/render") public RenderOut render(@Valid @RequestBody RenderIn in) { return labels.render(in); }
}
