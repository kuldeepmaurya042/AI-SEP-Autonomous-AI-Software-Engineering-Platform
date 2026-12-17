package com.aisep.platform.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.platform.api.MissingSecretException;
import java.util.Base64;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("SEC-21")
@Tag("SEC-22")
@Tag("FR-CFG-004")
class AesGcmCredentialCipherTest {

    private static final String KEY1 = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String KEY2 =
            Base64.getEncoder()
                    .encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    private static AesGcmCredentialCipher cipher(String keys) {
        return new AesGcmCredentialCipher(new CryptoProperties(keys));
    }

    @Test
    void roundTripsWithTheNewestKey() {
        var cipher = cipher("v1:" + KEY1 + ",v2:" + KEY2);
        String sealed = cipher.encrypt("ghp_secretTokenValue", "repository_credentials:42");

        assertThat(sealed).startsWith("aisep:v2:").doesNotContain("ghp_secretTokenValue");
        assertThat(cipher.decrypt(sealed, "repository_credentials:42"))
                .isEqualTo("ghp_secretTokenValue");
        assertThat(cipher.isCurrentKey(sealed)).isTrue();
    }

    @Test
    void sameInputEncryptsDifferentlyEachTime() {
        var cipher = cipher("v1:" + KEY1);
        assertThat(cipher.encrypt("x", "ctx")).isNotEqualTo(cipher.encrypt("x", "ctx"));
    }

    @Test
    void contextIsBoundAsAssociatedData() {
        var cipher = cipher("v1:" + KEY1);
        String sealed = cipher.encrypt("secret", "record:1");

        assertThatThrownBy(() -> cipher.decrypt(sealed, "record:2"))
                .hasMessageContaining("could not be read");
    }

    @Test
    void tamperingIsDetected() {
        var cipher = cipher("v1:" + KEY1);
        String sealed = cipher.encrypt("secret", "ctx");
        // Flip a character in the middle: the last base64 character may only carry padding bits.
        int middle = "aisep:v1:".length() + 20;
        char original = sealed.charAt(middle);
        String tampered =
                sealed.substring(0, middle) + (original == 'A' ? 'B' : 'A') + sealed.substring(middle + 1);

        assertThatThrownBy(() -> cipher.decrypt(tampered, "ctx"))
                .hasMessageContaining("could not be read");
    }

    @Test
    void oldKeyStillDecryptsAndValuesCanBeReEncrypted() {
        String sealedWithV1 = cipher("v1:" + KEY1).encrypt("value", "ctx");
        var rotated = cipher("v1:" + KEY1 + ",v2:" + KEY2);

        assertThat(rotated.isCurrentKey(sealedWithV1)).isFalse();
        String reSealed = rotated.reencrypt(sealedWithV1, "ctx");
        assertThat(reSealed).startsWith("aisep:v2:");
        assertThat(rotated.decrypt(reSealed, "ctx")).isEqualTo("value");
    }

    @Test
    void missingKeysFailWithTheSettingNameButNoValue() {
        assertThatThrownBy(() -> cipher(""))
                .isInstanceOf(MissingSecretException.class)
                .hasMessageContaining("AISEP_MASTER_KEYS");
    }

    @Test
    void malformedKeysAreRejectedWithoutEchoingThem() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> cipher("v1:" + shortKey))
                .isInstanceOf(MissingSecretException.class)
                .hasMessageContaining("32 bytes")
                .hasMessageNotContaining(shortKey);
        assertThatThrownBy(() -> cipher("nonsense")).isInstanceOf(MissingSecretException.class);
        assertThatThrownBy(() -> cipher("v1:" + KEY1 + ",v1:" + KEY2))
                .hasMessageContaining("repeats");
    }
}
