package com.aisep.platform.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("SEC-23")
@Tag("FR-AUD-005")
class SecretMaskerTest {

    @Test
    void masksWellKnownTokenFormats() {
        String text =
                "keys sk-ant-api03-abcdefghijklmnop ghp_abcdefghijklmnopqrstuvwxyz0123456789"
                        + " glpat-abcdefghijklmnopqrst AKIAABCDEFGHIJKLMNOP";
        String masked = SecretMasker.mask(text);

        assertThat(masked)
                .doesNotContain("sk-ant-api03")
                .doesNotContain("ghp_abc")
                .doesNotContain("glpat-abc")
                .doesNotContain("AKIAABC")
                .contains(SecretMasker.MASK);
    }

    @Test
    void keepsTheLabelButMasksAssignedSecrets() {
        assertThat(SecretMasker.mask("password=hunter2hunter2 user=bob"))
                .isEqualTo("password=" + SecretMasker.MASK + " user=bob");
        assertThat(SecretMasker.mask("Authorization: Bearer abcdefghijklmnopqrstuvwxyz"))
                .isEqualTo("Authorization: Bearer " + SecretMasker.MASK);
    }

    @Test
    void masksPrivateKeyBlocks() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEow\n-----END RSA PRIVATE KEY-----";
        assertThat(SecretMasker.mask("key: " + pem)).isEqualTo("key: " + SecretMasker.MASK);
    }

    @Test
    void masksRegisteredValuesAndSecretEnvironmentVariables() {
        SecretMasker.register("my-very-own-secret-value");
        SecretMasker.registerFromEnvironment(
                Map.of("AISEP_DB_PASSWORD", "db-password-123456", "PATH", "/usr/bin:/bin"));

        assertThat(SecretMasker.mask("x my-very-own-secret-value y db-password-123456 /usr/bin"))
                .isEqualTo("x **** y **** /usr/bin");
    }

    @Test
    void ignoresValuesTooShortToBeSecrets() {
        SecretMasker.register("abc");
        assertThat(SecretMasker.mask("abc")).isEqualTo("abc");
    }
}
