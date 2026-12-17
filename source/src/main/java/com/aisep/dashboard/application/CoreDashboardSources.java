package com.aisep.dashboard.application;

import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Indicator;
import com.aisep.dashboard.spi.Dashboard.Metric;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.identity.api.UserAccounts;
import com.aisep.jobs.api.JobScheduler;
import com.aisep.jobs.api.JobView;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.project.api.ProjectState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Indicators and panels built from the modules the dashboard itself depends on (identity, project,
 * jobs, audit, platform). Other modules contribute through {@code dashboard.spi}.
 */
final class CoreDashboardSources {

    private CoreDashboardSources() {}

    static String bytes(long b) {
        double gib = b / (1024.0 * 1024 * 1024);
        return gib >= 1 ? String.format(Locale.ROOT, "%.1f GiB", gib) : String.format(Locale.ROOT, "%.0f MiB", b / (1024.0 * 1024));
    }

    static String humanize(String constant) {
        String s = constant.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** 1. Accounts. */
    @Component
    static class Users implements Dashboard.AdminIndicatorSource {
        private final UserAccounts users;

        Users(UserAccounts users) {
            this.users = users;
        }

        @Override
        public Indicator indicator() {
            UserAccounts.Statistics s = users.statistics();
            Status status = s.locked() > 0 ? Status.WARNING : Status.OK;
            return new Indicator("users", "Users", status, s.active() + " active",
                    List.of(Metric.of("Administrators", s.admins()), Metric.of("Locked", s.locked()),
                            Metric.of("Without two-step verification", s.withoutMfa()), Metric.of("Deactivated", s.disabled()),
                            Metric.of("Signed in, last 24 h", s.signedInLast24h())),
                    "/admin/users", 1);
        }
    }

    /** 2. Projects by state. */
    @Component
    static class Projects implements Dashboard.AdminIndicatorSource {
        private final ProjectDirectory projects;

        Projects(ProjectDirectory projects) {
            this.projects = projects;
        }

        @Override
        public Indicator indicator() {
            List<Metric> metrics = new ArrayList<>();
            long total = 0;
            for (ProjectState state : ProjectState.values()) {
                int n = projects.inStates(EnumSet.of(state)).size();
                total += n;
                if (n > 0) {
                    metrics.add(Metric.of(humanize(state.name()), n));
                }
            }
            return new Indicator("projects", "Projects", Status.INFO, total + " in total", metrics, "/projects", 2);
        }
    }

    /** 3. The job queue. */
    @Component
    static class Jobs implements Dashboard.AdminIndicatorSource {
        private final JobScheduler jobs;
        private final Clock clock;

        Jobs(JobScheduler jobs, Clock clock) {
            this.jobs = jobs;
            this.clock = clock;
        }

        @Override
        public Indicator indicator() {
            JobScheduler.Statistics s = jobs.statistics(clock.instant().minus(Duration.ofHours(24)));
            Status status = s.failedSince() > 0 ? Status.WARNING : Status.OK;
            return new Indicator("jobs", "Jobs", status, s.running() + " running, " + s.queued() + " queued",
                    List.of(Metric.of("Paused", s.paused()), Metric.of("Failed, last 24 h", s.failedSince()),
                            Metric.of("Succeeded, last 24 h", s.succeededSince())),
                    null, 3);
        }
    }

    /** 9. Security events from the audit trail. */
    @Component
    static class SecurityEvents implements Dashboard.AdminIndicatorSource {
        static final Set<String> SIGN_IN_FAILURES = Set.of("LOGIN_FAILURE", "MFA_VERIFY_FAILURE");
        private final AuditQuery audit;
        private final Clock clock;

        SecurityEvents(AuditQuery audit, Clock clock) {
            this.audit = audit;
            this.clock = clock;
        }

        @Override
        public Indicator indicator() {
            Instant since = clock.instant().minus(Duration.ofHours(24));
            long failedSignIns = audit.count(SIGN_IN_FAILURES, null, since);
            long lockouts = audit.count(Set.of("USER_LOCKED", "ACCOUNT_LOCKED"), null, since);
            long denied = audit.countOutcome(AuditEvent.Outcome.DENIED, since);
            long infected = audit.count(Set.of("DOCUMENT_INFECTED"), null, since);
            Status status = lockouts > 0 || infected > 0 ? Status.ALERT : failedSignIns > 0 || denied > 0 ? Status.WARNING : Status.OK;
            return new Indicator("security-events", "Security events (24 h)", status, denied + " denied actions",
                    List.of(Metric.of("Failed sign-ins", failedSignIns), Metric.of("Account lockouts", lockouts),
                            Metric.of("Infected uploads", infected)),
                    null, 9);
        }
    }

    /** 11. Artifact storage volume. */
    @Component
    static class Storage implements Dashboard.AdminIndicatorSource {
        private final ArtifactStore store;

        Storage(ArtifactStore store) {
            this.store = store;
        }

        @Override
        public Indicator indicator() {
            ArtifactStore.VolumeStatus v = store.volume();
            double freePercent = v.totalBytes() == 0 ? 0 : 100.0 * v.usableBytes() / v.totalBytes();
            Status status = freePercent < 5 ? Status.ALERT : freePercent < 15 ? Status.WARNING : Status.OK;
            return new Indicator("storage", "Artifact storage", status,
                    String.format(Locale.ROOT, "%.0f%% free", freePercent),
                    List.of(new Metric("Free", bytes(v.usableBytes())), new Metric("Volume size", bytes(v.totalBytes()))), null, 11);
        }
    }

    /** User panel 1: the user's projects. */
    @Component
    static class MyProjects implements Dashboard.UserPanelSource {
        @Override
        public Operation projectOperation() {
            return Operation.PROJECT_READ;
        }

        @Override
        public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
            List<Row> rows = projects.stream().map(p -> new Row(p.label(), humanize(p.state()) + " · " + humanize(p.role()),
                    Status.INFO, "/projects/" + p.id())).toList();
            return Dashboard.panel("my-projects", "My projects", rows, "You are not a member of any project yet.", 1);
        }
    }

    /** User panel 4: the user's recent and running jobs. */
    @Component
    static class MyJobs implements Dashboard.UserPanelSource {
        private final JobScheduler jobs;

        MyJobs(JobScheduler jobs) {
            this.jobs = jobs;
        }

        @Override
        public @Nullable Operation projectOperation() {
            return null;
        }

        @Override
        public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
            List<Row> rows = new ArrayList<>();
            for (JobView j : jobs.recentForUser(userId, 20)) {
                if (j.parentJobId() != null) {
                    continue;
                }
                Status status = switch (j.status()) {
                    case FAILED, CANCELLED_PERMISSION -> Status.ALERT;
                    case RUNNING, QUEUED -> Status.INFO;
                    case SUCCEEDED -> Status.OK;
                    default -> Status.WARNING;
                };
                rows.add(new Row(humanize(j.type().replace('.', '_').replace('-', '_')), humanize(j.status().name())
                        + (j.statusReason() == null ? "" : " · " + j.statusReason()), status,
                        j.projectId() == null ? null : "/projects/" + j.projectId() + "/activity"));
            }
            return Dashboard.panel("my-jobs", "My jobs", rows, "No jobs started by you yet.", 4);
        }
    }
}
