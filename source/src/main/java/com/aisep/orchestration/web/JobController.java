package com.aisep.orchestration.web;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDenied;
import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.identity.api.CurrentUser;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.shared.Errors;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Jobs of a project (FR-ORC-016). A retry or resume keeps the original requester as the identity of
 * the work, so only that requester may ask for it; their current rights are checked again when the
 * new attempt starts (BR-04, BR-06). Anyone else would otherwise run work under another user's rights.
 */
@RestController
class JobController {

    private final JobScheduler jobs;

    JobController(JobScheduler jobs) {
        this.jobs = jobs;
    }

    private JobView job(UUID jobId) {
        return jobs.find(jobId).orElseThrow(() -> new Errors.NotFound("The job"));
    }

    private static void requireRequester(JobView job) {
        if (!CurrentUser.require().userId().equals(job.requestedBy())) {
            throw new AccessDenied(AccessDecision.DenyReason.PROJECT_ROLE_INSUFFICIENT);
        }
    }

    @GetMapping("/api/v1/jobs/{jobId}")
    @RequiresAccess(value = Operation.JOB_READ, resourceType = "job", resourceIdParam = "jobId")
    JobView get(@PathVariable UUID jobId) {
        return job(jobId);
    }

    @PostMapping("/api/v1/jobs/{jobId}/retry")
    @RequiresAccess(value = Operation.JOB_CONTROL, resourceType = "job", resourceIdParam = "jobId")
    ResponseEntity<JobView> retry(@PathVariable UUID jobId, @RequestHeader("Idempotency-Key") String key) {
        JobView job = job(jobId);
        requireRequester(job);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(jobs.retry(jobId, key));
    }

    @PostMapping("/api/v1/jobs/{jobId}/resume")
    @RequiresAccess(value = Operation.JOB_CONTROL, resourceType = "job", resourceIdParam = "jobId")
    ResponseEntity<JobView> resume(@PathVariable UUID jobId) {
        JobView job = job(jobId);
        requireRequester(job);
        jobs.resume(jobId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job(jobId));
    }

    @PostMapping("/api/v1/jobs/{jobId}/cancel")
    @RequiresAccess(value = Operation.JOB_CONTROL, resourceType = "job", resourceIdParam = "jobId")
    ResponseEntity<JobView> cancel(@PathVariable UUID jobId) {
        job(jobId);
        jobs.requestCancel(jobId, "Cancelled by " + CurrentUser.require().userId());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job(jobId));
    }

    @Component
    static class JobResolver implements ProjectResolver {
        private final JobScheduler jobs;

        JobResolver(JobScheduler jobs) {
            this.jobs = jobs;
        }

        @Override
        public String resourceType() {
            return "job";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return jobs.find(UUID.fromString(resourceId)).map(JobView::projectId);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
