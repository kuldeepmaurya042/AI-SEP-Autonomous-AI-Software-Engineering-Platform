package com.aisep.identity.web;

import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.SetupService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** First-run setup (FR-USR-001, FR-USR-002). Works only while no administrator exists. */
@RestController
@RequestMapping("/api/v1/setup")
class SetupController {

    record Status(boolean setupRequired) {}

    record SetupRequest(@NotBlank @Size(max = 100) String token, @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 120) String displayName,
            @NotBlank @Size(max = 256) String password) {
        @Override
        public String toString() {
            return "SetupRequest[username=" + username + "]";
        }
    }

    record Created(String username, String next) {}

    private final SetupService setup;

    SetupController(SetupService setup) {
        this.setup = setup;
    }

    @GetMapping("/status")
    @RequiresAccess(Operation.SETUP)
    Status status() {
        return new Status(setup.setupRequired());
    }

    @PostMapping
    @RequiresAccess(Operation.SETUP)
    @ResponseStatus(HttpStatus.CREATED)
    Created complete(@Valid @RequestBody SetupRequest body, HttpServletRequest request) {
        UserSummary admin = setup.complete(body.token(), body.username(), body.email(), body.displayName(),
                body.password(), request.getRemoteAddr());
        return new Created(admin.username(), "Sign in and set up two-step verification.");
    }
}
