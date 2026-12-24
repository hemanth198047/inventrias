package com.abhis.retail.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/users")
public class UserAdminController {
    public record StatusIn(@NotBlank String status) {}
    public record PasswordIn(@NotBlank String temporaryPassword) {}
    private final UserAdminService svc;
    public UserAdminController(UserAdminService svc) { this.svc = svc; }

    @GetMapping public List<UserAdminService.UserOut> list() { return svc.list(); }
    @GetMapping("/roles") public List<UserAdminService.RoleOut> roles() { return svc.roles(); }
    @PostMapping @ResponseStatus(HttpStatus.CREATED) public Map<String, UUID> create(@Valid @RequestBody UserAdminService.CreateUser in) { return Map.of("id", svc.create(in)); }
    @PostMapping("/{id}/roles") @ResponseStatus(HttpStatus.NO_CONTENT) public void assign(@PathVariable UUID id, @Valid @RequestBody UserAdminService.RoleGrant g) { svc.assign(id, g); }
    @DeleteMapping("/{id}/roles/{assignmentId}") @ResponseStatus(HttpStatus.NO_CONTENT) public void revoke(@PathVariable UUID id, @PathVariable UUID assignmentId) { svc.revoke(id, assignmentId); }
    @PostMapping("/{id}/status") @ResponseStatus(HttpStatus.NO_CONTENT) public void status(@PathVariable UUID id, @Valid @RequestBody StatusIn in) { svc.setStatus(id, in.status()); }
    @PostMapping("/{id}/reset-password") @ResponseStatus(HttpStatus.NO_CONTENT) public void reset(@PathVariable UUID id, @Valid @RequestBody PasswordIn in) { svc.resetPassword(id, in.temporaryPassword()); }
    @PostMapping("/{id}/unlock") @ResponseStatus(HttpStatus.NO_CONTENT) public void unlock(@PathVariable UUID id) { svc.unlock(id); }
    @PostMapping("/{id}/reset-mfa") @ResponseStatus(HttpStatus.NO_CONTENT) public void resetMfa(@PathVariable UUID id) { svc.resetMfa(id); }
}
