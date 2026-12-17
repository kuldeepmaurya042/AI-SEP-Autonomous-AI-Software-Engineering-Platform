package com.aisep.platform.spi;

import com.aisep.platform.api.CredentialCipher;

/**
 * Stored values encrypted with the {@link CredentialCipher}, owned by one module, for key rotation
 * (SEC-22). Each owner counts its values by key version and re-encrypts those on an older key with the
 * newest one. Re-encryption compares the old ciphertext when it writes, so a value changed meanwhile
 * is left alone and counted again later; it runs while AI-SEP is in use.
 */
public interface EncryptedValues {

    /** Where the values live, for example {@code user_mfa}. */
    String name();

    /** How many values exist and how many are still on an older key. */
    Count count(CredentialCipher cipher);

    /** Re-encrypts every value that is on an older key; returns how many were rewritten. */
    int reencrypt(CredentialCipher cipher);

    record Count(int total, int onOlderKey) {}
}
