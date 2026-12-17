package com.aisep.access.api;

/** Who may attempt an operation at all (SRS 4.4 steps 1 and 3). */
public enum Audience {
    /** No session needed: sign-in, reset, first-run setup, product information. */
    PUBLIC,
    /** Any signed-in session for its own account, including sessions that still owe a password change or MFA step. */
    SELF,
    /** Any active user with a full session; administrators included. */
    USER,
    /** Active administrators with a full session. */
    ADMIN
}
