package com.aisep.scm.infrastructure;

import com.aisep.scm.domain.ScmErrors;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;

/**
 * The JSON Web Token a GitHub App signs to ask for an installation token: RS256, {@code iat} 60
 * seconds in the past against clock drift, {@code exp} at most 10 minutes later, {@code iss} the
 * app's ID (GitHub Docs, "Generating a JSON Web Token (JWT) for a GitHub App"). GitHub hands out
 * PKCS#1 keys ({@code BEGIN RSA PRIVATE KEY}); PKCS#8 keys are accepted too.
 */
public final class GitHubAppJwt {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private GitHubAppJwt() {}

    public static String create(String appId, String privateKeyPem, Instant now) {
        String header = B64.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = B64.encodeToString(("{\"iat\":" + (now.getEpochSecond() - 60) + ",\"exp\":"
                + (now.getEpochSecond() + 540) + ",\"iss\":\"" + appId.replaceAll("[^A-Za-z0-9._-]", "") + "\"}")
                .getBytes(StandardCharsets.UTF_8));
        String signingInput = header + "." + payload;
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey(privateKeyPem));
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + B64.encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new ScmErrors.InvalidCredential("The GitHub App private key could not be used.");
        }
    }

    /** Reads a PEM RSA private key in PKCS#1 or PKCS#8 form. */
    static PrivateKey privateKey(String pem) {
        String text = pem == null ? "" : pem.trim();
        boolean pkcs1 = text.contains("BEGIN RSA PRIVATE KEY");
        String base64 = text.replaceAll("-----(BEGIN|END) (RSA )?PRIVATE KEY-----", "").replaceAll("\\s", "");
        try {
            byte[] der = Base64.getDecoder().decode(base64);
            byte[] pkcs8 = pkcs1 ? wrapPkcs1(der) : der;
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new ScmErrors.InvalidCredential("The GitHub App private key is not a valid PEM RSA private key.");
        }
    }

    // PrivateKeyInfo ::= SEQUENCE { version INTEGER (0), algorithm AlgorithmIdentifier (rsaEncryption, NULL),
    //                               privateKey OCTET STRING (the PKCS#1 RSAPrivateKey) }   (RFC 5208)
    private static final byte[] RSA_ALGORITHM = {
        0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
    };

    private static byte[] wrapPkcs1(byte[] pkcs1) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(new byte[] {0x02, 0x01, 0x00});
        body.writeBytes(RSA_ALGORITHM);
        body.write(0x04);
        body.writeBytes(length(pkcs1.length));
        body.writeBytes(pkcs1);
        byte[] content = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x30);
        out.writeBytes(length(content.length));
        out.writeBytes(content);
        return out.toByteArray();
    }

    private static byte[] length(int len) {
        if (len < 0x80) {
            return new byte[] {(byte) len};
        }
        if (len <= 0xff) {
            return new byte[] {(byte) 0x81, (byte) len};
        }
        if (len <= 0xffff) {
            return new byte[] {(byte) 0x82, (byte) (len >> 8), (byte) len};
        }
        return new byte[] {(byte) 0x83, (byte) (len >> 16), (byte) (len >> 8), (byte) len};
    }
}
