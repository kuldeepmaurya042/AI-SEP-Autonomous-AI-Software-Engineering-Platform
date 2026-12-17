package com.aisep.requirements.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The approved requirement baseline of a project (BR-22): later modules trace to it. */
public interface BaselineQuery {

    record BaselineRequirement(String key, String type, String priority, String text, String acceptanceCriteria,
            int version) {}

    record ApprovedBaseline(UUID id, int baselineNo, String contentHash, List<BaselineRequirement> requirements) {}

    Optional<ApprovedBaseline> approved(UUID projectId);
}
