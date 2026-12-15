package com.abhis.retail.identity;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.PasswordPolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {}
    public record Me(UUID id, String username, String displayName, boolean mustChangePassword, Set<String> permissions, boolean hasAllLocationAccess) {}

    private final AuthenticationManager authManager; private final UserRepository users; private final AccessService access;
    private final AuditService audit; private final PasswordEncoder encoder; private final int maxFailures; private final int lockMinutes;

    public AuthController(AuthenticationManager authManager, UserRepository users, AccessService access, AuditService audit, PasswordEncoder encoder,
                          @Value("${retail.login.max-failures:5}") int maxFailures, @Value("${retail.login.lock-minutes:15}") int lockMinutes) {
        this.authManager = authManager; this.users = users; this.access = access; this.audit = audit;
        this.encoder = encoder; this.maxFailures = maxFailures; this.lockMinutes = lockMinutes;
    }

    /** No-op that causes the XSRF-TOKEN cookie to be issued before the first login. */
    @GetMapping("/csrf") @ResponseStatus(HttpStatus.NO_CONTENT) public void csrf() {}

    @PostMapping("/login")
    public Me login(@Valid @RequestBody LoginRequest req, HttpServletRequest request, HttpServletResponse response) {
        Authentication auth;
        try {
            auth = authManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(req.username(), req.password()));
        } catch (AuthenticationException e) {
            users.recordFailure(req.username(), maxFailures, lockMinutes);
            audit.recordAs(null, req.username(), "LOGIN_FAILED", "user", null, null, Map.of());
            throw e; // generic 401: never reveal whether the user exists or is locked
        }
        UserPrincipal principal = (UserPrincipal) auth.getPrincipal();
        users.recordSuccess(principal.id());
        if (request.getSession(false) != null) request.changeSessionId(); // session-fixation defence
        SecurityContext ctx = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.getContextHolderStrategy().setContext(ctx);
        new HttpSessionSecurityContextRepository().saveContext(ctx, request, response);
        audit.recordAs(principal.id(), principal.getUsername(), "LOGIN", "user", principal.id().toString(), null, Map.of());
        return me();
    }

    @GetMapping("/me")
    public Me me() {
        UserPrincipal p = access.currentUser();
        var policy = access.policy();
        Set<String> perms = new TreeSet<>();
        boolean allLoc = false;
        for (String code : access.allPermissionCodes()) {
            if (policy.hasAnywhere(code)) perms.add(code);
            if (policy.canGlobally(code)) allLoc = true;
        }
        return new Me(p.id(), p.getUsername(), p.displayName(), p.mustChangePassword(), perms, allLoc);
    }

    @PostMapping("/change-password")
    @Transactional
    public void changePassword(@Valid @RequestBody ChangePasswordRequest req, HttpServletRequest request) {
        UserPrincipal p = access.currentUser();
        if (!encoder.matches(req.currentPassword(), users.passwordHash(p.id()))) throw new Errors.Invalid("Your current password is not correct.");
        List<String> problems = PasswordPolicy.problems(req.newPassword(), p.getUsername());
        if (!problems.isEmpty()) throw new Errors.Invalid(String.join(" ", problems));
        users.setPassword(p.id(), encoder.encode(req.newPassword()));
        audit.record("PASSWORD_CHANGED", "user", p.id().toString(), null, Map.of());
        HttpSession s = request.getSession(false);
        if (s != null) s.invalidate();
        SecurityContextHolder.clearContext();
    }
}
