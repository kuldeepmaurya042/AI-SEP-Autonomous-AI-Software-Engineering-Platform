package com.aisep.platform.api;

/**
 * Authenticated encryption for stored secrets (repository tokens, MFA secrets, integration
 * passwords). AES-256-GCM with versioned master keys from {@code AISEP_MASTER_KEYS} (SEC-21,
 * SEC-22).
 *
 * <p>The {@code context} is bound as associated data, so a value encrypted for one record cannot
 * be decrypted for another (for example {@code "repository_credentials:<id>"}).
 */
public interface CredentialCipher {

    String encrypt(String plaintext, String context);

    String decrypt(String sealed, String context);

    /** Version of the newest key; new values are encrypted with it. */
    int currentKeyVersion();

    /** Key version a sealed value was encrypted with, or -1 when the value is not in the sealed format. */
    int keyVersionOf(String sealed);

    /** True when the value is already encrypted with the newest key version. */
    boolean isCurrentKey(String sealed);

    /** Decrypts with the old key and encrypts with the newest one. */
    default String reencrypt(String sealed, String context) {
        return encrypt(decrypt(sealed, context), context);
    }
}
