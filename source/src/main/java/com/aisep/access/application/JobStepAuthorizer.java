package com.aisep.access.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.jobs.spi.JobAuthorizer;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Runs the full access decision before every job step (SDD 5.4, "Job step" row; BR-04). */
@Component
class JobStepAuthorizer implements JobAuthorizer {

    private final AccessDecisions decisions;

    JobStepAuthorizer(AccessDecisions decisions) {
        this.decisions = decisions;
    }

    @Override
    public boolean mayProceed(UUID requestedBy, String operation, @Nullable UUID projectId) {
        Operation op;
        try {
            op = Operation.valueOf(operation);
        } catch (IllegalArgumentException e) {
            return false; // an unknown operation is never allowed
        }
        return decisions.decide(AccessRequest.of(requestedBy, op, projectId)).allowed();
    }
}
