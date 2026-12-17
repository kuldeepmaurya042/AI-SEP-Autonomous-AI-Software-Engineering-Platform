package com.aisep.platform.infrastructure.crypto;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.api.MissingSecretException;
import com.aisep.platform.api.SecretMasker;
import com.aisep.shared.AisepException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM with a 96-bit random nonce and 128-bit tag. Sealed format: {@code
 * aisep:v<N>:<base64url(nonce || ciphertext+tag)>}. The newest key version encrypts; every
 * configured version decrypts, which allows rotation without downtime (SEC-21, SEC-22).
 */
@Component
class AesGcmCredentialCipher implements CredentialCipher {

    static final String SETTING = "AISEP_MASTER_KEYS";
    private static final String PREFIX = "aisep:v";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final Pattern ENTRY = Pattern.compile("v(\\d{1,4}):([A-Za-z0-9+/=_-]+)");
    private static final Pattern SEALED = Pattern.compile("aisep:v(\\d{1,4}):([A-Za-z0-9_-]+)");

    private final TreeMap<Integer, SecretKeySpec> keys;
    private final int currentVersion;
    private final SecureRandom random = new SecureRandom();

    AesGcmCredentialCipher(CryptoProperties properties) {
        this.keys = parseKeys(properties.masterKeys());
        this.currentVersion = keys.lastKey();
    }

    @Override
    public String encrypt(String plaintext, String context) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    keys.get(currentVersion),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined =
                    ByteBuffer.allocate(nonce.length + ciphertext.length)
                            .put(nonce)
                            .put(ciphertext)
                            .array();
            return PREFIX
                    + currentVersion
                    + ":"
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(combined);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    @Override
    public String decrypt(String sealed, String context) {
        Matcher matcher = SEALED.matcher(sealed);
        if (!matcher.matches()) {
            throw new UnreadableCredentialException();
        }
        SecretKeySpec key = keys.get(Integer.parseInt(matcher.group(1)));
        if (key == null) {
            throw new UnreadableCredentialException();
        }
        try {
            byte[] combined = Base64.getUrlDecoder().decode(matcher.group(2));
            if (combined.length <= NONCE_BYTES) {
                throw new UnreadableCredentialException();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_BITS, combined, 0, NONCE_BYTES));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] plain =
                    cipher.doFinal(combined, NONCE_BYTES, combined.length - NONCE_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new UnreadableCredentialException();
        }
    }

    @Override
    public boolean isCurrentKey(String sealed) {
        Matcher matcher = SEALED.matcher(sealed);
        return matcher.matches() && Integer.parseInt(matcher.group(1)) == currentVersion;
    }

    @Override
    public int currentKeyVersion() {
        return currentVersion;
    }

    @Override
    public int keyVersionOf(String sealed) {
        Matcher matcher = SEALED.matcher(sealed);
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    static TreeMap<Integer, SecretKeySpec> parseKeys(String configured) {
        if (configured.isBlank()) {
            throw new MissingSecretException(SETTING, "the variable is not set");
        }
        SecretMasker.register(configured);
        TreeMap<Integer, SecretKeySpec> parsed = new TreeMap<>();
        for (String raw : configured.split(",")) {
            String entry = raw.trim();
            Matcher matcher = ENTRY.matcher(entry);
            if (!matcher.matches()) {
                throw new MissingSecretException(
                        SETTING, "each entry must look like v<number>:<base64 key>");
            }
            byte[] key;
            try {
                key = Base64.getDecoder().decode(matcher.group(2));
            } catch (IllegalArgumentException e) {
                throw new MissingSecretException(SETTING, "a key is not valid base64");
            }
            if (key.length != 32) {
                throw new MissingSecretException(SETTING, "each key must be exactly 32 bytes");
            }
            SecretMasker.register(matcher.group(2));
            int version = Integer.parseInt(matcher.group(1));
            if (parsed.putIfAbsent(version, new SecretKeySpec(key, "AES")) != null) {
                throw new MissingSecretException(SETTING, "key version " + version + " repeats");
            }
        }
        return parsed;
    }

    Map<Integer, SecretKeySpec> keysForTest() {
        return Map.copyOf(keys);
    }

    /** A stored secret cannot be decrypted: wrong context, unknown key or tampering. */
    static final class UnreadableCredentialException extends AisepException {
        private static final long serialVersionUID = 1L;

        UnreadableCredentialException() {
            super(
                    "CREDENTIAL_UNREADABLE",
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "A stored credential could not be read.");
        }
    }
}
