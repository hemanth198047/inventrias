package com.abhis.retail.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Public (signed-out) endpoints for the forgotten-password flow. They are CSRF-protected like every other write. */
@RestController
@RequestMapping("/api/auth")
public class PasswordResetController {
    public record ForgotRequest(@NotBlank String identifier) {}
    public record ResetRequest(@NotBlank String token, @NotBlank String newPassword) {}
    private final PasswordResetService reset;
    public PasswordResetController(PasswordResetService reset) { this.reset = reset; }

    @GetMapping("/options") public Map<String, Object> options() { return Map.of("passwordResetByEmail", reset.available()); }

    @PostMapping("/forgot-password") @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> forgot(@Valid @RequestBody ForgotRequest in) {
        reset.request(in.identifier());
        return Map.of("message", "If that account has an email address on file, a reset link is on its way. It works once and expires soon.");
    }

    @PostMapping("/reset-password") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void redeem(@Valid @RequestBody ResetRequest in) { reset.redeem(in.token(), in.newPassword()); }
}
