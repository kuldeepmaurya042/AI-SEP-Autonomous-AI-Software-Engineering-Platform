package com.aisep.audit.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical serialization and hashing of audit records. {@code hash = SHA-256(prevHash ||
 * canonical JSON)}; the first record uses 32 zero bytes as {@code prevHash}.
 */
final class AuditChain {

    static final byte[] GENESIS = new byte[32];

    private static final JsonMapper CANONICAL =
            JsonMapper.builder()
                    .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .build();

    private AuditChain() {}

    static String canonicalTarget(Map<String, Object> target) {
        return CANONICAL.writeValueAsString(new TreeMap<>(target));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseTarget(String canonical) {
        return CANONICAL.readValue(canonical, Map.class);
    }

    static byte[] hash(
            byte[] prevHash,
            long seq,
            Instant occurredAt,
            @Nullable UUID actorId,
            String actorType,
            String eventType,
            @Nullable UUID projectId,
            String targetJson,
            String outcome,
            String correlationId) {
        Map<String, Object> record = new TreeMap<>();
        record.put("actorId", actorId == null ? null : actorId.toString());
        record.put("actorType", actorType);
        record.put("correlationId", correlationId);
        record.put("eventType", eventType);
        record.put("occurredAt", occurredAt.toString());
        record.put("outcome", outcome);
        record.put("projectId", projectId == null ? null : projectId.toString());
        record.put("seq", seq);
        record.put("target", targetJson);
        byte[] body = CANONICAL.writeValueAsString(record).getBytes(StandardCharsets.UTF_8);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(prevHash);
            digest.update(body);
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
