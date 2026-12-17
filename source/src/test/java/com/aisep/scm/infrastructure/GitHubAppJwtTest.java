package com.aisep.scm.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.scm.domain.ScmErrors;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** FR-SCM-002: the GitHub App JWT (RS256, iat 60 s back, exp within 10 min, iss = app ID) from PKCS#1 or PKCS#8 keys. */
public class GitHubAppJwtTest {

    static KeyPair keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    /** GitHub's format: PKCS#1 "RSA PRIVATE KEY" (the PKCS#8 encoding minus its 26-byte header for 2048-bit keys). */
    public static String pkcs1Pem(KeyPair keys) {
        byte[] pkcs8 = keys.getPrivate().getEncoded();
        byte[] pkcs1 = Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
        return "-----BEGIN RSA PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pkcs1)
                + "\n-----END RSA PRIVATE KEY-----\n";
    }

    @Test
    @Tag("FR-SCM-002")
    void signsAVerifiableTokenWithTheDocumentedClaims() throws Exception {
        KeyPair keys = keys();
        Instant now = Instant.parse("2026-11-06T10:00:00Z");
        for (String pem : new String[] {pkcs1Pem(keys), "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(keys.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----"}) {
            String jwt = GitHubAppJwt.create("12345", pem, now);
            String[] parts = jwt.split("\\.");
            assertThat(parts).hasSize(3);
            String header = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            assertThat(header).isEqualTo("{\"alg\":\"RS256\",\"typ\":\"JWT\"}");
            assertThat(payload).isEqualTo("{\"iat\":" + (now.getEpochSecond() - 60) + ",\"exp\":" + (now.getEpochSecond() + 540)
                    + ",\"iss\":\"12345\"}");
            Signature verify = Signature.getInstance("SHA256withRSA");
            verify.initVerify(keys.getPublic());
            verify.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            assertThat(verify.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        }
        assertThatThrownBy(() -> GitHubAppJwt.create("1", "-----BEGIN RSA PRIVATE KEY-----\nnot-a-key\n-----END RSA PRIVATE KEY-----", now))
                .isInstanceOf(ScmErrors.InvalidCredential.class);
    }
}
