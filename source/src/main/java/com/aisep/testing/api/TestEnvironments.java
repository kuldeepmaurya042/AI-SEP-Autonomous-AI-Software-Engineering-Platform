package com.aisep.testing.api;

import com.aisep.execution.api.ServiceSpec;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The project's isolated test environments, described by test-environment assets (FR-EXE-012,
 * SDD 9.5). Security testing scans them; they are the only scan targets that need no authorization
 * (FR-SCN-002).
 */
public interface TestEnvironments {

    record Resolved(String asset, @Nullable String baseUrl, List<String> serviceNames, List<ServiceSpec> services) {}

    /**
     * Reads and validates a test-environment asset and resolves its images; throws a bad-request
     * error naming the problem when the asset is missing or invalid.
     */
    Resolved resolve(UUID projectId, String assetPath);

    /** Test environment descriptors the project's suites name, in suite order. */
    List<String> environmentAssets(UUID projectId);
}
