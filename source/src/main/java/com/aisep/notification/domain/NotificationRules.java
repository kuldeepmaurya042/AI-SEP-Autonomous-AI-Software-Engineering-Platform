package com.aisep.notification.domain;

import com.aisep.access.api.Operation;
import com.aisep.audit.api.AuditEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Which audit records become which notifications, for whom (FR-DSH-004, D-190). Pure: the
 * {@link Directory} answers who may act and who owns what. The person who caused an event is not
 * told about it, except the uploader of an infected file (FR-DOC-005) and the person on whose
 * behalf the Requirements Analyst asked questions.
 */
public final class NotificationRules {

    /** What the rules need to know about people, projects and jobs. */
    public interface Directory {
        /** "KEY Name" of the project, or empty when it no longer exists. */
        Optional<String> projectLabel(UUID projectId);

        /** Members who may perform the operation in the project now (role, capability and state rules applied). */
        List<UUID> allowed(UUID projectId, Operation operation);

        /** Members holding the Owner role. */
        List<UUID> owners(UUID projectId);

        /** Active administrators. */
        List<UUID> admins();

        Optional<Job> job(UUID jobId);
    }

    /** What the rules need of a job. */
    public record Job(@Nullable UUID requestedBy, @Nullable UUID parentJobId, String type, @Nullable String statusReason) {}

    /** One notification to write. */
    public record Draft(UUID recipient, NotificationType type, @Nullable UUID projectId, String title, String body, String link) {}

    private static final Map<String, String> CHECKPOINTS = Map.of("REQUIREMENT_BASELINE", "requirement baseline",
            "ARCHITECTURE", "architecture", "DEVELOPMENT_PLAN", "development plan", "DEVELOPMENT_COMPLETION",
            "development completion", "TESTING_COMPLETION", "testing completion", "FINAL_RELEASE", "final release",
            "DOCUMENT_DELIVERABLE", "document deliverable");

    private NotificationRules() {}

    public static List<Draft> drafts(AuditEvent e, Directory d) {
        if (e.outcome() == AuditEvent.Outcome.DENIED && !"DOCUMENT_INFECTED".equals(e.eventType())) {
            return List.of();
        }
        UUID p = e.projectId();
        String project = p == null ? "" : d.projectLabel(p).orElse("");
        List<Draft> out = new ArrayList<>();
        switch (e.eventType()) {
            case "CLARIFICATION_ROUND_CREATED" -> {
                int n = number(e.target().get("questions"));
                if (p != null && n > 0) {
                    for (UUID u : d.allowed(p, Operation.CLARIFICATION_ANSWER)) {
                        out.add(new Draft(u, NotificationType.QUESTION_AWAITING_ANSWER, p, "Questions await your answer",
                                n + " new clarification question" + (n == 1 ? "" : "s") + " in " + project + ".",
                                "/projects/" + p + "/clarifications"));
                    }
                }
            }
            case "APPROVAL_REQUESTED" -> {
                if (p != null) {
                    String checkpoint = CHECKPOINTS.getOrDefault(text(e.target().get("checkpoint")), "checkpoint");
                    for (UUID u : d.allowed(p, Operation.CHECKPOINT_DECIDE)) {
                        out.add(new Draft(u, NotificationType.APPROVAL_PENDING, p, "Approval requested: " + checkpoint,
                                project + ": the " + checkpoint + " awaits your decision.", "/projects/" + p + "/approvals"));
                    }
                }
            }
            case "JOB_FINISHED" -> job(e, d, p, project, out);
            case "CAPABILITY_GRANTED", "CAPABILITY_REVOKED" -> {
                UUID u = uuid(e.target().get("userId"));
                String cap = text(e.target().get("capability")).replaceFirst("_ACCESS$", "").toLowerCase(Locale.ROOT).replace('_', ' ');
                boolean granted = "CAPABILITY_GRANTED".equals(e.eventType());
                if (u != null) {
                    out.add(new Draft(u, NotificationType.PERMISSION_CHANGED, null,
                            granted ? "Capability granted: " + cap : "Capability revoked: " + cap,
                            granted ? "An administrator granted you the " + cap + " capability."
                                    : "An administrator revoked your " + cap + " capability. Jobs that need it stop at their next check.",
                            "/"));
                }
            }
            case "MEMBER_ADDED", "MEMBER_REMOVED", "MEMBER_ROLE_CHANGED" -> {
                UUID u = uuid(e.target().get("userId"));
                if (u != null && p != null) {
                    String title;
                    String body;
                    String link = "/projects/" + p;
                    switch (e.eventType()) {
                        case "MEMBER_ADDED" -> {
                            title = "Added to " + project;
                            body = "You were added to " + project + " as " + role(e.target().get("role")) + ".";
                        }
                        case "MEMBER_REMOVED" -> {
                            title = "Removed from " + project;
                            body = "You are no longer a member of " + project + ".";
                            link = "/projects";
                        }
                        default -> {
                            title = "Role changed in " + project;
                            body = "Your role in " + project + " changed from " + role(e.target().get("old")) + " to "
                                    + role(e.target().get("new")) + ".";
                        }
                    }
                    out.add(new Draft(u, NotificationType.PERMISSION_CHANGED, p, title, body, link));
                }
            }
            case "USER_MFA_RESET" -> {
                UUID u = uuid(e.target().get("userId"));
                if (u != null) {
                    out.add(new Draft(u, NotificationType.SECURITY_ALERT, null, "Two-step verification was reset",
                            "An administrator reset two-step verification on your account. If you did not ask for this, contact"
                                    + " your administrator.", "/mfa/enrol"));
                }
            }
            case "OPTIN_REQUESTED" -> {
                if (p != null) {
                    String scope = scope(e.target().get("scope"));
                    for (UUID u : d.admins()) {
                        out.add(new Draft(u, NotificationType.OPT_IN_CHANGED, p, "Opt-in request: " + scope,
                                project + " asks to send " + scope + " to the cloud AI provider.", "/admin/governance"));
                    }
                }
            }
            case "OPTIN_APPROVED", "OPTIN_REJECTED", "OPTIN_REVOKED" -> {
                if (p != null) {
                    String scope = scope(e.target().get("scope"));
                    String verb = e.eventType().substring("OPTIN_".length()).toLowerCase(Locale.ROOT);
                    Set<UUID> to = new LinkedHashSet<>(d.owners(p));
                    UUID requester = uuid(e.target().get("requestedBy"));
                    if (requester != null) {
                        to.add(requester);
                    }
                    for (UUID u : to) {
                        out.add(new Draft(u, NotificationType.OPT_IN_CHANGED, p, "Opt-in " + verb + ": " + scope,
                                "The opt-in for " + scope + " in " + project + " was " + verb + ".", "/projects/" + p + "/cloud-ai"));
                    }
                }
            }
            case "DOCUMENT_INFECTED" -> {
                String file = text(e.target().get("filename"));
                String signature = text(e.target().get("signature"));
                Set<UUID> to = new LinkedHashSet<>(d.admins());
                if (e.actorId() != null) {
                    to.add(e.actorId());
                }
                for (UUID u : to) {
                    boolean uploader = u.equals(e.actorId());
                    out.add(new Draft(u, NotificationType.SECURITY_ALERT, p, "Infected upload quarantined",
                            (uploader ? "Your upload " : "An upload ") + file + (project.isEmpty() ? "" : " to " + project)
                                    + " matched " + signature + " and was quarantined.",
                            p == null ? "/" : "/projects/" + p + "/documents"));
                }
                return out;
            }
            case "AI_BUDGET_WARNING", "AI_BUDGET_REACHED" -> {
                boolean reached = "AI_BUDGET_REACHED".equals(e.eventType());
                String scope = text(e.target().get("scope"));
                String what = switch (scope) {
                    case "PROJECT" -> "The AI budget of " + (project.isEmpty() ? "a project" : project);
                    case "USER" -> "A user's AI budget";
                    default -> "The organization's AI budget";
                };
                String body = what + (reached ? " is used up" : " reached " + text(e.target().get("level")) + "%") + " for "
                        + text(e.target().get("period")) + ": " + text(e.target().get("spent")) + " of "
                        + text(e.target().get("limit")) + " USD." + (reached ? " New AI calls are refused." : "");
                Set<UUID> to = new LinkedHashSet<>(d.admins());
                if ("PROJECT".equals(scope) && p != null) {
                    to.addAll(d.owners(p));
                }
                UUID subject = uuid(e.target().get("subjectId"));
                if ("USER".equals(scope) && subject != null) {
                    to.add(subject);
                }
                for (UUID u : to) {
                    out.add(new Draft(u, NotificationType.BUDGET_THRESHOLD, "PROJECT".equals(scope) ? p : null,
                            reached ? "AI budget used up" : "AI budget warning", body,
                            d.admins().contains(u) ? "/admin/ai" : p == null ? "/" : "/projects/" + p + "/cloud-ai"));
                }
            }
            case "EXECUTION_HOST_UNAVAILABLE", "EXECUTION_HOST_AVAILABLE" -> {
                boolean down = "EXECUTION_HOST_UNAVAILABLE".equals(e.eventType());
                String host = text(e.target().get("host"));
                for (UUID u : d.admins()) {
                    out.add(new Draft(u, NotificationType.SYSTEM_ALERT, null,
                            down ? "Execution host unreachable" : "Execution host reachable again",
                            down ? "AI-SEP cannot reach the execution host " + host + ". Builds, tests, scans, parsing and rendering wait in "
                                    + "the queue until it is back: " + text(e.target().get("reason"))
                                    : "The execution host " + host + " answers again; waiting builds, tests, scans and parsing continue.",
                            "/admin/integrations"));
                }
            }
            case "AI_PROVIDER_CREDENTIALS_REFUSED" -> {
                for (UUID u : d.admins()) {
                    out.add(new Draft(u, NotificationType.SYSTEM_ALERT, null, "AI provider refused the API key",
                            "The AI provider answered " + text(e.target().get("code")) + " (HTTP " + text(e.target().get("httpStatus"))
                                    + "). AI steps fail until the key or its permissions are fixed.", "/admin/integrations"));
                }
            }
            default -> {
                return List.of();
            }
        }
        if ("CLARIFICATION_ROUND_CREATED".equals(e.eventType()) && !text(e.target().get("agentSessionId")).isBlank()) {
            return out; // the Analyst asked on the actor's behalf: the actor answers too
        }
        return out.stream().filter(x -> !x.recipient().equals(e.actorId())).toList();
    }

    private static void job(AuditEvent e, Directory d, @Nullable UUID p, String project, List<Draft> out) {
        UUID jobId = uuid(e.target().get("jobId"));
        String status = text(e.target().get("status"));
        if (jobId == null || "PAUSED_CHILD".equals(status) || "RETRY_SCHEDULED".equals(status)) {
            return;
        }
        Optional<Job> found = d.job(jobId);
        if (found.isEmpty() || found.get().parentJobId() != null) {
            return;
        }
        Job job = found.get();
        UUID requester = job.requestedBy();
        if (requester == null) {
            return;
        }
        NotificationType type;
        String outcome;
        String verb;
        if ("SUCCEEDED".equals(status)) {
            type = NotificationType.JOB_SUCCEEDED;
            verb = "finished";
            outcome = verb;
        } else if (status.startsWith("PAUSED")) {
            type = NotificationType.JOB_PAUSED;
            verb = "paused";
            outcome = "paused (" + status.substring("PAUSED_".length()).toLowerCase(Locale.ROOT) + ")";
        } else if (status.startsWith("CANCELLED") && !"CANCELLED_PERMISSION".equals(status)) {
            return;
        } else if ("CANCELLED_PERMISSION".equals(status)) {
            type = NotificationType.JOB_FAILED;
            verb = "stopped";
            outcome = "stopped: a permission it needs was withdrawn";
        } else {
            type = NotificationType.JOB_FAILED;
            verb = "failed";
            outcome = verb;
        }
        String what = jobLabel(job.type());
        String statusReason = job.statusReason();
        String reason = statusReason == null || statusReason.isBlank() ? "" : " " + clip(statusReason, 300);
        out.add(new Draft(requester, type, p, what + " " + verb,
                what + (project.isEmpty() ? "" : " in " + project) + " " + outcome + "." + reason,
                p == null ? "/" : "/projects/" + p + "/activity"));
    }

    static String jobLabel(String type) {
        String t = type.replace('.', ' ').replace('_', ' ').replace('-', ' ').trim();
        return t.isEmpty() ? "Job" : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String role(@Nullable Object o) {
        return text(o).toLowerCase(Locale.ROOT);
    }

    private static String scope(@Nullable Object o) {
        return switch (text(o)) {
            case "REQ_DOCS" -> "requirement documents";
            case "SOURCE_CODE" -> "source code";
            default -> text(o).toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    private static String text(@Nullable Object o) {
        return o == null ? "" : o.toString();
    }

    private static int number(@Nullable Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return o == null ? 0 : Integer.parseInt(o.toString());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static @Nullable UUID uuid(@Nullable Object o) {
        try {
            return o == null || o.toString().isBlank() ? null : UUID.fromString(o.toString());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
