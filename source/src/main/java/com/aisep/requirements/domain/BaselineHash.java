package com.aisep.requirements.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** SHA-256 over a canonical text of the baseline's items and registers, binding approvals to content (FR-APR-005). */
public final class BaselineHash {

    public record Item(String reqKey, String versionId) {}

    private BaselineHash() {}

    public static String of(List<Item> items, String registersCanonicalJson) {
        StringBuilder sb = new StringBuilder("aisep-baseline-v1\n");
        items.stream().sorted(java.util.Comparator.comparing(Item::reqKey))
                .forEach(i -> sb.append(i.reqKey()).append('=').append(i.versionId()).append('\n'));
        sb.append("registers=").append(registersCanonicalJson);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
