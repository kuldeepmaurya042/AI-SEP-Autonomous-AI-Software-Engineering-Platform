package com.aisep.approval;

import com.aisep.approval.spi.ArtifactHashSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** A stand-in artifact type whose content tests change, until the requirements module provides real ones (M9). */
@TestConfiguration(proxyBeanMethods = false)
public class TestArtifacts {

    public static final String TYPE = "test-artifact";
    static final Map<String, String> CONTENT = new ConcurrentHashMap<>();

    public static void put(UUID project, String id, String content) {
        CONTENT.put(project + "/" + id, content);
    }

    public static String hash(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Bean
    ArtifactHashSource testArtifactSource() {
        return new ArtifactHashSource() {
            @Override
            public String artifactType() {
                return TYPE;
            }

            @Override
            public Optional<String> currentHash(UUID projectId, String artifactId) {
                return Optional.ofNullable(CONTENT.get(projectId + "/" + artifactId)).map(TestArtifacts::hash);
            }
        };
    }
}
