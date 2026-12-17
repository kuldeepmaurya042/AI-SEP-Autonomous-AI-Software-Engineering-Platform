package com.aisep.identity.application;

import com.aisep.shared.AisepException;
import org.springframework.http.HttpStatus;

/** Errors of the identity module. Messages never reveal whether an account exists. */
public final class IdentityErrors {

    private IdentityErrors() {}

    /** Same response for unknown, wrong-password, disabled and locked accounts (FR-AUTH-010). */
    public static final class InvalidCredentials extends AisepException {
        private static final long serialVersionUID = 1L;

        InvalidCredentials() {
            super("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "Invalid username or password.");
        }
    }

    public static final class InvalidMfaCode extends AisepException {
        private static final long serialVersionUID = 1L;

        InvalidMfaCode() {
            super("MFA_CODE_INVALID", HttpStatus.UNAUTHORIZED, "The verification code is not valid.");
        }
    }

    public static final class WrongCurrentPassword extends AisepException {
        private static final long serialVersionUID = 1L;

        WrongCurrentPassword() {
            super("CURRENT_PASSWORD_WRONG", HttpStatus.UNPROCESSABLE_CONTENT, "The current password is not correct.");
        }
    }

    public static final class ResetTokenInvalid extends AisepException {
        private static final long serialVersionUID = 1L;

        ResetTokenInvalid() {
            super("RESET_TOKEN_INVALID", HttpStatus.BAD_REQUEST, "This reset link is invalid or has expired.");
        }
    }

    public static final class ResetUnavailable extends AisepException {
        private static final long serialVersionUID = 1L;

        ResetUnavailable() {
            super("RESET_UNAVAILABLE", HttpStatus.NOT_FOUND,
                    "Self-service password reset is not available. Ask an administrator to reset your password.");
        }
    }

    public static final class SetupTokenInvalid extends AisepException {
        private static final long serialVersionUID = 1L;

        SetupTokenInvalid() {
            super("SETUP_TOKEN_INVALID", HttpStatus.FORBIDDEN, "The setup token is invalid or has expired.");
        }
    }

    public static final class SetupClosed extends AisepException {
        private static final long serialVersionUID = 1L;

        SetupClosed() {
            super("SETUP_CLOSED", HttpStatus.NOT_FOUND, "Setup has already been completed.");
        }
    }
}
