package com.aisep.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.testsupport.TestProperties;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * SEC-60 with the shipped configuration keys: the JAR serves HTTPS from a PEM certificate and key
 * ({@code server.ssl} with the {@code aisep-web} bundle), and the database connection runs over TLS
 * with full verification ({@code sslmode=verify-full}) against a PostgreSQL 18 server that has TLS
 * on. The execution host (mutual TLS: SandboxIT), the AI provider (HTTPS only:
 * ClaudeAIProviderContractTest) and SMTP (STARTTLS/SSL choices: SmtpMailService) are covered elsewhere.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("SEC-60")
class TransportTlsIT {

    private static final Path DIR;
    private static final Path CERT;
    private static final Path KEY;
    private static final EmbeddedPostgres TLS_DB;

    static {
        try {
            DIR = Files.createTempDirectory("aisep-tls");
            Path p12 = DIR.resolve("server.p12");
            String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
            Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname",
                    "secp256r1", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                    "-storetype", "PKCS12", "-keystore", p12.toString(), "-storepass", "changeit")
                    .redirectErrorStream(true).start();
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).as(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isZero();
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (InputStream in = new FileInputStream(p12.toFile())) {
                store.load(in, "changeit".toCharArray());
            }
            Certificate cert = store.getCertificate("server");
            PrivateKey key = (PrivateKey) store.getKey("server", "changeit".toCharArray());
            CERT = DIR.resolve("server.crt");
            KEY = DIR.resolve("server.key");
            Files.writeString(CERT, pem("CERTIFICATE", cert.getEncoded()));
            Files.writeString(KEY, pem("PRIVATE KEY", key.getEncoded()));
            Files.setPosixFilePermissions(KEY, PosixFilePermissions.fromString("rw-------"));
            TLS_DB = EmbeddedPostgres.builder().setServerConfig("ssl", "on").setServerConfig("ssl_cert_file", CERT.toString())
                    .setServerConfig("ssl_key_file", KEY.toString()).start();
            try (Connection c = TLS_DB.getPostgresDatabase().getConnection(); Statement s = c.createStatement()) {
                s.execute("CREATE ROLE tls_owner LOGIN PASSWORD 'tls-owner-pw'");
                s.execute("CREATE ROLE aisep_app LOGIN PASSWORD 'tls-app-pw'");
                s.execute("CREATE DATABASE aisep OWNER tls_owner");
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(der) + "\n-----END " + type + "-----\n";
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase("unused");
        String url = "jdbc:postgresql://localhost:" + TLS_DB.getPort() + "/aisep?sslmode=verify-full&sslrootcert=" + CERT;
        props.put("spring.datasource.url", url);
        props.put("spring.datasource.password", "tls-app-pw");
        props.put("spring.flyway.url", url);
        props.put("spring.flyway.user", "tls_owner");
        props.put("spring.flyway.password", "tls-owner-pw");
        props.put("spring.flyway.placeholders.appRole", "aisep_app");
        props.put("server.ssl.enabled", "true");
        props.put("server.ssl.bundle", "aisep-web");
        props.put("spring.ssl.bundle.pem.aisep-web.keystore.certificate", "file:" + CERT);
        props.put("spring.ssl.bundle.pem.aisep-web.keystore.private-key", "file:" + KEY);
        props.put("aisep.security.secure-cookies", "true");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() throws IOException {
        TLS_DB.close();
    }

    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;

    @Test
    void theApplicationServesHttpsAndReachesTheDatabaseOverVerifiedTls() throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        try (InputStream in = Files.newInputStream(CERT)) {
            trust.setCertificateEntry("server", java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, tmf.getTrustManagers(), null);
        HttpClient https = HttpClient.newBuilder().sslContext(context).build();
        HttpResponse<String> info = https.send(HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/api/v1/system/info"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(info.statusCode()).isEqualTo(200);
        assertThat(info.sslSession()).isPresent();

        // A client that does not trust the certificate is refused: the server presents only that certificate.
        HttpClient untrusting = HttpClient.newHttpClient();
        try {
            untrusting.send(HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/api/v1/system/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            throw new AssertionError("an untrusted certificate was accepted");
        } catch (SSLHandshakeException expected) {
            // expected
        }
        // Plain HTTP on the HTTPS port gets no application response.
        HttpResponse<String> plain = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/api/v1/system/info")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(plain.statusCode()).isEqualTo(400);

        // Every pooled connection of the application is encrypted.
        assertThat(jdbc.sql("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()").query(Boolean.class).single()).isTrue();
        List<Boolean> appConnections = jdbc.sql("""
                        SELECT s.ssl FROM pg_stat_ssl s JOIN pg_stat_activity a ON a.pid = s.pid
                        WHERE a.usename = 'aisep_app'""").query(Boolean.class).list();
        assertThat(appConnections).isNotEmpty().containsOnly(true);
    }
}
