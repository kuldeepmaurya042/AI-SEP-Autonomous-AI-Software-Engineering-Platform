package com.aisep.securitytesting.domain;

/** Areas of an AI security review (FR-SCN-005). */
public enum ReviewCategory {
    AUTHENTICATION, AUTHORIZATION, IDOR, INJECTION, SSRF, SECRETS, OTHER
}
