package com.aisep.access.api;

/** Result of an access decision. The deny reason goes to the audit log, never to the client (ERR-02). */
public sealed interface AccessDecision {

    boolean allowed();

    record Allow() implements AccessDecision {
        @Override
        public boolean allowed() {
            return true;
        }
    }

    record Deny(DenyReason reason) implements AccessDecision {
        @Override
        public boolean allowed() {
            return false;
        }
    }

    /** Which of the SRS 4.4 checks failed, in evaluation order. */
    enum DenyReason {
        NOT_AUTHENTICATED,
        UNKNOWN_USER,
        ACCOUNT_INACTIVE,
        ACCOUNT_LOCKED,
        ROLE_INSUFFICIENT,
        PROJECT_REQUIRED,
        PROJECT_NOT_FOUND,
        NOT_A_MEMBER,
        PROJECT_ROLE_INSUFFICIENT,
        CAPABILITY_MISSING,
        STATE_FORBIDS,
        OPT_IN_MISSING,
        BUDGET_EXHAUSTED,
        DESTRUCTIVE_AUTHORIZATION_MISSING,
        /** A check is needed but the module that answers it is not installed yet: fail closed. */
        POLICY_UNAVAILABLE
    }
}
