package com.aisep.execution.spi;

import com.aisep.execution.api.ServiceSpec;
import com.aisep.execution.api.WorkspaceInput;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Supplies further inputs for a run when its sandbox starts: read-only folders (test assets) and
 * test environment services. Test management implements it for the runs it started.
 */
public interface RunInputs {

    record Inputs(Map<String, WorkspaceInput> folders, List<ServiceSpec> services) {}

    Optional<Inputs> inputsFor(UUID runId);
}
