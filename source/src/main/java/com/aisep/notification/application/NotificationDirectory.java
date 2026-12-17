package com.aisep.notification.application;

import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.access.api.ProjectRole;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.notification.domain.NotificationRules;
import com.aisep.project.api.ProjectDirectory;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Answers the notification rules from the project, access, identity and job modules. */
@Component
class NotificationDirectory implements NotificationRules.Directory {

    private final ProjectDirectory projects;
    private final AccessDecisions decisions;
    private final UserAccounts users;
    private final JobScheduler jobs;

    NotificationDirectory(ProjectDirectory projects, AccessDecisions decisions, UserAccounts users, JobScheduler jobs) {
        this.projects = projects;
        this.decisions = decisions;
        this.users = users;
        this.jobs = jobs;
    }

    @Override
    public Optional<String> projectLabel(UUID projectId) {
        return projects.find(projectId).map(p -> p.key() + " " + p.name());
    }

    /** Recipient selection, not authorization: uses the non-auditing check (each action still goes through decide). */
    @Override
    public List<UUID> allowed(UUID projectId, Operation operation) {
        return projects.memberRoles(projectId).keySet().stream()
                .filter(u -> decisions.wouldAllow(AccessRequest.of(u, operation, projectId)))
                .toList();
    }

    @Override
    public List<UUID> owners(UUID projectId) {
        return projects.memberRoles(projectId).entrySet().stream().filter(e -> e.getValue() == ProjectRole.OWNER)
                .map(java.util.Map.Entry::getKey).toList();
    }

    @Override
    public List<UUID> admins() {
        return users.activeAdmins().stream().map(UserSummary::id).toList();
    }

    @Override
    public Optional<NotificationRules.Job> job(UUID jobId) {
        return jobs.find(jobId).map(j -> new NotificationRules.Job(j.requestedBy(), j.parentJobId(), j.type(), j.statusReason()));
    }
}
