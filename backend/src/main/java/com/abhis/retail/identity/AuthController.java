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
    public record LoginRequest(@NotBlank String username, @NotBlank String password, String otp) {}
    public record CodeRequest(@NotBlank String code) {}
    public record DisableRequest(@NotBlank String password, @NotBlank String code) {}
    public record RecoveryCodes(java.util.List<String> codes) {}
    public record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {}
    public record Me(UUID id, String username, String displayName, boolean mustChangePassword, Set<String> permissions, boolean hasAllLocationAccess, boolean mfaEnabled, boolean restaurantEnabled) {}

    private final AuthenticationManager authManager; private final UserRepository users; private final AccessService access;
    private final AuditService audit; private final MfaService mfa; private final PasswordEncoder encoder; private final int maxFailures; private final int lockMinutes; private final boolean restaurantEnabled;

    public AuthController(AuthenticationManager authManager, UserRepository users, AccessService access, AuditService audit, MfaService mfa, PasswordEncoder encoder,
                          @Value("${retail.login.max-failures:5}") int maxFailures, @Value("${retail.login.lock-minutes:15}") int lockMinutes,
                          @Value("${retail.features.restaurant:false}") boolean restaurantEnabled) {
        this.restaurantEnabled = restaurantEnabled;
        this.authManager = authManager; this.users = users; this.access = access; this.audit = audit; this.mfa = mfa;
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
        if (mfa.enabled(principal.id())) {
            if (req.otp() == null || req.otp().isBlank()) throw new Errors.Mfa("MFA_REQUIRED", "Enter the 6-digit code from your authenticator app (or a recovery code).");
            if (!mfa.verify(principal.id(), req.otp())) {
                users.recordFailure(req.username(), maxFailures, lockMinutes);
                audit.recordAs(principal.id(), principal.getUsername(), "LOGIN_FAILED", "user", principal.id().toString(), null, Map.of("reason", "second step"));
                throw new Errors.Mfa("MFA_INVALID", "That code was not accepted.");
            }
        }
        users.recordSuccess(principal.id());
        if (request.getSession(false) != null) request.changeSessionId(); // session-fixation defence
        SecurityContext ctx = SecurityContextHolder.getContextHolderStrategy().createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.getContextHolderStrategy().setContext(ctx);
        new HttpSessionSecurityContextRepository().saveContext(ctx, request, response);
        request.getSession().setAttribute(com.abhis.retail.config.SessionGuardFilter.AUTH_AT, java.time.Instant.now());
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
        return new Me(p.id(), p.getUsername(), p.displayName(), p.mustChangePassword(), perms, allLoc, mfa.enabled(p.id()), restaurantEnabled);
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

    @PostMapping("/mfa/setup")
    public MfaService.Setup mfaSetup() {
        UserPrincipal p = access.currentUser();
        MfaService.Setup s = mfa.begin(p.id(), p.getUsername());
        audit.record("MFA_SETUP_STARTED", "user", p.id().toString(), null, Map.of());
        return s;
    }

    @PostMapping("/mfa/enable")
    public RecoveryCodes mfaEnable(@Valid @RequestBody CodeRequest req) {
        UserPrincipal p = access.currentUser();
        var codes = mfa.enable(p.id(), req.code());
        audit.record("MFA_ENABLED", "user", p.id().toString(), null, Map.of());
        return new RecoveryCodes(codes);
    }

    @PostMapping("/mfa/disable") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void mfaDisable(@Valid @RequestBody DisableRequest req) {
        UserPrincipal p = access.currentUser();
        if (!encoder.matches(req.password(), users.passwordHash(p.id()))) throw new Errors.Invalid("Your password is not correct.");
        if (!mfa.verify(p.id(), req.code())) throw new Errors.Invalid("That code was not accepted.");
        mfa.disable(p.id());
        audit.record("MFA_DISABLED", "user", p.id().toString(), null, Map.of());
    }

    /** For someone who lost their phone and recovery codes. Needs the user-management permission at every location; the user then enrols again. */
    @PostMapping("/mfa/reset/{userId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void mfaReset(@PathVariable UUID userId) {
        access.requireGlobal("user.manage");
        mfa.disable(userId);
        audit.record("MFA_RESET", "user", userId.toString(), null, Map.of());
    }
}
