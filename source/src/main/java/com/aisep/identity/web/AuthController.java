package com.aisep.identity.web;

import com.aisep.identity.api.AisepPrincipal;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.api.SessionState;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.AuthenticationService;
import com.aisep.identity.application.MfaService;
import com.aisep.identity.application.PasswordService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Sign-in, sign-out, MFA and password endpoints (SDD 13.2, "Auth"). */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    record LoginRequest(@NotBlank @Size(max = 254) String username, @NotBlank @Size(max = 256) String password) {
        @Override
        public String toString() {
            return "LoginRequest[username=" + username + "]";
        }
    }

    record CodeRequest(@NotBlank @Size(max = 20) String code) {}

    record PasswordChangeRequest(@NotBlank @Size(max = 256) String currentPassword,
            @NotBlank @Size(max = 256) String newPassword) {}

    record ResetRequest(@NotBlank @Email @Size(max = 254) String email) {}

    record ResetConfirmRequest(@NotBlank @Size(max = 100) String token, @NotBlank @Size(max = 256) String newPassword) {}

    record UserView(UUID id, String username, String displayName, String role, boolean mfaEnabled) {}

    record SessionView(SessionState state, UserView user) {}

    record EnrolmentView(String secret, String otpauthUri) {}

    record EnrolmentResult(SessionState state, List<String> recoveryCodes) {}

    record Availability(boolean available) {}

    record Accepted(String message) {}

    private final AuthenticationService authentication;
    private final MfaService mfa;
    private final PasswordService passwords;
    private final UserAccounts accounts;
    private final SessionSupport sessions;

    AuthController(AuthenticationService authentication, MfaService mfa, PasswordService passwords,
            UserAccounts accounts, SessionSupport sessions) {
        this.authentication = authentication;
        this.mfa = mfa;
        this.passwords = passwords;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    @PostMapping("/login")
    @RequiresAccess(Operation.AUTH_PUBLIC)
    SessionView login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        AisepPrincipal principal = authentication.login(body.username(), body.password(), request.getRemoteAddr());
        sessions.establish(request, response, principal);
        return view(principal);
    }

    @PostMapping("/logout")
    @RequiresAccess(Operation.AUTH_SELF)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        CurrentUser.get().ifPresent(authentication::recordLogout);
        sessions.end(request, response);
    }

    @GetMapping("/me")
    @RequiresAccess(Operation.AUTH_SELF)
    SessionView me() {
        return view(CurrentUser.require());
    }

    @PostMapping("/mfa/verify")
    @RequiresAccess(Operation.AUTH_SELF)
    SessionView verifyMfa(@Valid @RequestBody CodeRequest body, HttpServletRequest request, HttpServletResponse response) {
        AisepPrincipal principal = CurrentUser.require();
        mfa.verify(principal.userId(), body.code());
        AisepPrincipal upgraded = principal.withState(SessionState.FULL);
        sessions.establish(request, response, upgraded);
        return view(upgraded);
    }

    @PostMapping("/mfa/enrol/start")
    @RequiresAccess(Operation.AUTH_SELF)
    EnrolmentView startEnrolment() {
        MfaService.Enrolment enrolment = mfa.startEnrolment(CurrentUser.require().userId());
        return new EnrolmentView(enrolment.secret(), enrolment.otpauthUri());
    }

    @PostMapping("/mfa/enrol/confirm")
    @RequiresAccess(Operation.AUTH_SELF)
    EnrolmentResult confirmEnrolment(@Valid @RequestBody CodeRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        AisepPrincipal principal = CurrentUser.require();
        List<String> codes = mfa.confirmEnrolment(principal.userId(), body.code());
        AisepPrincipal upgraded = principal.withState(SessionState.FULL);
        sessions.establish(request, response, upgraded);
        return new EnrolmentResult(upgraded.state(), codes);
    }

    @PostMapping("/password/change")
    @RequiresAccess(Operation.AUTH_SELF)
    SessionView changePassword(@Valid @RequestBody PasswordChangeRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        AisepPrincipal principal = CurrentUser.require();
        passwords.change(principal.userId(), body.currentPassword(), body.newPassword(), sessions.sessionId(request));
        SessionState next = principal.state() == SessionState.PASSWORD_CHANGE_REQUIRED
                ? authentication.nextStateFor(principal.userId())
                : principal.state();
        AisepPrincipal updated = principal.withState(next);
        sessions.establish(request, response, updated);
        return view(updated);
    }

    @GetMapping("/password/reset-available")
    @RequiresAccess(Operation.AUTH_PUBLIC)
    Availability resetAvailable() {
        return new Availability(passwords.resetAvailable());
    }

    @PostMapping("/password/reset-request")
    @RequiresAccess(Operation.AUTH_PUBLIC)
    @ResponseStatus(HttpStatus.ACCEPTED)
    Accepted requestReset(@Valid @RequestBody ResetRequest body, HttpServletRequest request) {
        passwords.requestReset(body.email(), request.getRemoteAddr());
        return new Accepted("If an active account uses that address, a reset link is on its way.");
    }

    @PostMapping("/password/reset")
    @RequiresAccess(Operation.AUTH_PUBLIC)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@Valid @RequestBody ResetConfirmRequest body) {
        passwords.reset(body.token(), body.newPassword());
    }

    private SessionView view(AisepPrincipal principal) {
        UserSummary user = accounts.find(principal.userId()).orElseThrow(CurrentUser.NotAuthenticated::new);
        return new SessionView(principal.state(), new UserView(user.id(), user.username(), user.displayName(),
                user.role().name(), user.mfaEnabled()));
    }
}
