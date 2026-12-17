package com.aisep.release.domain;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import com.aisep.release.domain.ReleaseInputs.Case;
import com.aisep.release.domain.ReleaseInputs.Document;
import com.aisep.release.domain.ReleaseInputs.Run;

/**
 * Evaluates REL-01..REL-15 (SRS section 13) and the stage-complete statuses from {@link ReleaseInputs}
 * only (FR-RLS-001, -002; decision D-182). Each result says why it is met or not and links the
 * records it was decided on. READY_FOR_RELEASE needs every criterion, including REL-15: a project
 * with a stage not performed can never be ready (BR-42).
 */
public final class ReleaseEvaluator {

    public enum Criterion {
        REL_01("Approved requirement baseline exists"),
        REL_02("Approved architecture exists"),
        REL_03("All mandatory implementation tasks complete"),
        REL_04("Application builds successfully on the release commit"),
        REL_05("Required automated tests executed on the release commit"),
        REL_06("Mandatory functional tests passed"),
        REL_07("Approved non-functional targets met"),
        REL_08("Security assessment complete"),
        REL_09("No unresolved release-blocking vulnerabilities"),
        REL_10("Defects resolved or formally accepted"),
        REL_11("Required documents generated"),
        REL_12("Requirement traceability complete or deviations recorded"),
        REL_13("Deployment instructions verified"),
        REL_14("Source version and release artifacts recorded"),
        REL_15("Target scope covers all stages");

        private final String title;

        Criterion(String title) {
            this.title = title;
        }

        public String title() {
            return title;
        }

        public String id() {
            return name().replace('_', '-');
        }
    }

    public enum StageStatus { DEVELOPMENT_COMPLETE, TESTING_COMPLETE, SECURITY_REVIEW_COMPLETE, DOCUMENTATION_COMPLETE }

    /** A record a result was decided on: {@code type} names the kind (RUN, EXECUTION, DOCUMENT_VERSION, …). */
    public record Evidence(String type, String id, String label) {}

    public record Result(Criterion criterion, boolean met, String detail, List<Evidence> evidence) {
        public Result {
            evidence = List.copyOf(evidence);
        }
    }

    public record Stage(StageStatus status, boolean met, List<String> reasons) {
        public Stage {
            reasons = List.copyOf(reasons);
        }
    }

    /**
     * @param preparable REL-01..13 and REL-15 are met and execution has finished: a release candidate
     *     can be recorded at the head commit (which then meets REL-14)
     * @param ready every criterion is met
     */
    public record Evaluation(@Nullable String commitSha, List<Result> results, List<Stage> stages, boolean preparable,
            boolean ready) {
        public Evaluation {
            results = List.copyOf(results);
            stages = List.copyOf(stages);
        }

        public Result result(Criterion c) {
            return results.stream().filter(r -> r.criterion() == c).findFirst().orElseThrow();
        }
    }

    /** Documents every release needs, and those the stages in the target scope add (D-183). */
    public static final List<String> ALWAYS_REQUIRED = List.of("SRS", "RTM", "INSTALL_GUIDE", "USER_MANUAL", "RELEASE_NOTES");
    public static final Map<String, List<String>> REQUIRED_BY_STAGE = Map.of(
            "ARCHITECTURE", List.of("SDD", "ADR"),
            "TESTING", List.of("TEST_PLAN", "TEST_SUMMARY_REPORT"),
            "SECURITY_REVIEW", List.of("SECURITY_ASSESSMENT"));
    static final Set<String> DOCUMENT_DONE = Set.of("COMPLETE", "PENDING_APPROVAL", "APPROVED");
    static final Set<String> TASK_CLOSED = Set.of("SUPERSEDED", "CANCELLED");

    private ReleaseEvaluator() {}

    public static List<String> requiredDocuments(Set<String> targetScope) {
        List<String> out = new ArrayList<>(ALWAYS_REQUIRED);
        for (String stage : ReleaseInputs.STAGES) {
            if (targetScope.contains(stage)) {
                out.addAll(REQUIRED_BY_STAGE.getOrDefault(stage, List.of()));
            }
        }
        return out;
    }

    public static Evaluation evaluate(ReleaseInputs in) {
        Map<Criterion, Result> r = new EnumMap<>(Criterion.class);
        r.put(Criterion.REL_01, baseline(in));
        r.put(Criterion.REL_02, architecture(in));
        r.put(Criterion.REL_03, tasks(in));
        r.put(Criterion.REL_04, build(in));
        r.put(Criterion.REL_05, automated(in));
        r.put(Criterion.REL_06, functional(in));
        r.put(Criterion.REL_07, nonFunctional(in));
        r.put(Criterion.REL_08, security(in));
        r.put(Criterion.REL_09, vulnerabilities(in));
        r.put(Criterion.REL_10, defects(in));
        r.put(Criterion.REL_11, documents(in));
        r.put(Criterion.REL_12, traceability(in));
        r.put(Criterion.REL_13, deployment(in));
        r.put(Criterion.REL_14, recorded(in));
        r.put(Criterion.REL_15, scope(in));
        List<Stage> stages = List.of(
                stage(StageStatus.DEVELOPMENT_COMPLETE, r, List.of(Criterion.REL_03, Criterion.REL_04), null),
                stage(StageStatus.TESTING_COMPLETE, r, List.of(Criterion.REL_05, Criterion.REL_06, Criterion.REL_07),
                        in.testingApprovalRequired() && !in.testingApproved()
                                ? "The testing-completion approval is required and not given for the current results." : null),
                stage(StageStatus.SECURITY_REVIEW_COMPLETE, r, List.of(Criterion.REL_08, Criterion.REL_09), null),
                stage(StageStatus.DOCUMENTATION_COMPLETE, r, List.of(Criterion.REL_11), null));
        boolean beforeRecording = true;
        for (Criterion c : Criterion.values()) {
            if (c != Criterion.REL_14 && !r.get(c).met()) {
                beforeRecording = false;
            }
        }
        boolean preparable = beforeRecording && "COMPLETED".equals(in.execution().state()) && in.head() != null;
        boolean ready = beforeRecording && r.get(Criterion.REL_14).met();
        return new Evaluation(in.head(), new ArrayList<>(r.values()), stages, preparable, ready);
    }

    private static Stage stage(StageStatus status, Map<Criterion, Result> r, List<Criterion> needs, @Nullable String extra) {
        List<String> reasons = new ArrayList<>();
        for (Criterion c : needs) {
            if (!r.get(c).met()) {
                reasons.add(c.id() + ": " + r.get(c).detail());
            }
        }
        if (extra != null) {
            reasons.add(extra);
        }
        return new Stage(status, reasons.isEmpty(), reasons);
    }

    private static Result met(Criterion c, String detail, List<Evidence> evidence) {
        return new Result(c, true, detail, evidence);
    }

    private static Result notMet(Criterion c, String detail, List<Evidence> evidence) {
        return new Result(c, false, detail, evidence);
    }

    private static String shortSha(@Nullable String sha) {
        return sha == null ? "none" : sha.length() > 12 ? sha.substring(0, 12) : sha;
    }

    // REL-01
    static Result baseline(ReleaseInputs in) {
        ReleaseInputs.Baseline b = in.baseline();
        if (b == null) {
            return notMet(Criterion.REL_01, "There is no approved requirement baseline.", List.of());
        }
        return met(Criterion.REL_01, "Baseline " + b.number() + " is approved (" + b.requirements().size() + " requirements).",
                List.of(new Evidence("BASELINE", String.valueOf(b.number()), "Baseline " + b.number())));
    }

    // REL-02
    static Result architecture(ReleaseInputs in) {
        ReleaseInputs.Architecture a = in.architecture();
        List<Evidence> ev = List.of(new Evidence("ARCHITECTURE", a.packageHash(), "Architecture package " + shortSha(a.packageHash())));
        if (!in.targetScope().contains("ARCHITECTURE")) {
            return notMet(Criterion.REL_02, "Architecture is outside the target scope and was not performed.", List.of());
        }
        if (a.artifacts() == 0) {
            return notMet(Criterion.REL_02, "No architecture artifact has been delivered.", List.of());
        }
        if (!"COMPLETE".equals(in.execution().stages().get("ARCHITECTURE"))) {
            return notMet(Criterion.REL_02, "The architecture stage is not complete.", ev);
        }
        if (!a.openChangeRequests().isEmpty()) {
            return notMet(Criterion.REL_02, "Architecture change requests are open: " + String.join(", ", a.openChangeRequests()) + ".", ev);
        }
        if (a.approvalRequired() && !a.approved()) {
            return notMet(Criterion.REL_02, "The architecture approval is required and not given for the current package.", ev);
        }
        return met(Criterion.REL_02, a.artifacts() + " artifact(s), stage complete, " + (a.approvalRequired()
                ? "approved by the Owner for the current package." : "approval not required in this project's mode."), ev);
    }

    // REL-03
    static Result tasks(ReleaseInputs in) {
        List<ReleaseInputs.Task> dev = in.execution().tasks().stream()
                .filter(t -> "DEVELOPMENT".equals(t.stage()) && !TASK_CLOSED.contains(t.status())).toList();
        if (dev.isEmpty()) {
            return notMet(Criterion.REL_03, "There are no implementation tasks.", List.of());
        }
        List<ReleaseInputs.Task> open = dev.stream().filter(t -> !"DONE".equals(t.status())).toList();
        List<Evidence> ev = dev.stream().map(t -> new Evidence("TASK", t.key(), t.key() + " " + t.status())).toList();
        if (!open.isEmpty()) {
            return notMet(Criterion.REL_03, open.size() + " of " + dev.size() + " implementation task(s) not done: "
                    + String.join(", ", open.stream().map(t -> t.key() + " (" + t.status() + ")").toList()) + ".", ev);
        }
        if (!"COMPLETE".equals(in.execution().stages().get("DEVELOPMENT"))) {
            return notMet(Criterion.REL_03, "Every task is done but the development stage is not complete.", ev);
        }
        return met(Criterion.REL_03, "All " + dev.size() + " implementation task(s) are done.", ev);
    }

    // REL-04
    static Result build(ReleaseInputs in) {
        if (in.head() == null) {
            return notMet(Criterion.REL_04, "The project has no repository commit.", List.of());
        }
        Run latest = in.builds().stream().filter(b -> in.head().equals(b.commitSha()) && "FINISHED".equals(b.status()))
                .max(java.util.Comparator.comparing(Run::createdAt)).orElse(null);
        if (latest == null) {
            return notMet(Criterion.REL_04, "No finished build at the release commit " + shortSha(in.head()) + ".", List.of());
        }
        List<Evidence> ev = List.of(new Evidence("RUN", latest.id().toString(), "Build " + latest.outcome() + " exit "
                + latest.exitCode()));
        return latest.succeeded() ? met(Criterion.REL_04, "The latest build at " + shortSha(in.head()) + " exited 0.", ev)
                : notMet(Criterion.REL_04, "The latest build at " + shortSha(in.head()) + " ended " + latest.outcome()
                        + (latest.exitCode() == null ? "" : " with exit code " + latest.exitCode()) + ".", ev);
    }

    private static Evidence execution(Case c) {
        return new Evidence("EXECUTION", c.latestExecutionId() == null ? c.key() : c.latestExecutionId().toString(),
                c.key() + " " + (c.latestStatus() == null ? "NOT_RUN" : c.latestStatus()));
    }

    // REL-05
    static Result automated(ReleaseInputs in) {
        List<Case> auto = in.cases().stream().filter(c -> "AUTOMATED".equals(c.executionMode())).toList();
        if (auto.isEmpty()) {
            return notMet(Criterion.REL_05, "No automated test case is defined.", List.of());
        }
        List<String> missing = new ArrayList<>();
        for (Case c : auto) {
            if (!"AUTOMATED".equals(c.latestLabel()) || in.head() == null || !in.head().equals(c.latestCommit())) {
                missing.add(c.key());
            }
        }
        List<Evidence> ev = auto.stream().map(ReleaseEvaluator::execution).toList();
        return missing.isEmpty()
                ? met(Criterion.REL_05, "All " + auto.size() + " automated case(s) ran at " + shortSha(in.head()) + ".", ev)
                : notMet(Criterion.REL_05, "Not executed automatically at the release commit: " + String.join(", ", missing) + ".", ev);
    }

    // REL-06
    static Result functional(ReleaseInputs in) {
        List<Case> functional = in.cases().stream().filter(c -> !c.nonFunctional()).toList();
        if (functional.isEmpty()) {
            return notMet(Criterion.REL_06, "No functional test case is defined.", List.of());
        }
        List<String> failing = functional.stream().filter(c -> !"PASS".equals(c.latestStatus()))
                .map(c -> c.key() + " " + (c.latestStatus() == null ? "NOT_RUN" : c.latestStatus())).toList();
        List<Evidence> ev = functional.stream().map(ReleaseEvaluator::execution).toList();
        return failing.isEmpty() ? met(Criterion.REL_06, "All " + functional.size() + " functional case(s) pass.", ev)
                : notMet(Criterion.REL_06, "Not passing: " + String.join(", ", failing) + ".", ev);
    }

    // REL-07
    static Result nonFunctional(ReleaseInputs in) {
        ReleaseInputs.Baseline b = in.baseline();
        List<String> nfrs = b == null ? List.of() : b.requirements().stream().filter(q -> "NON_FUNCTIONAL".equals(q.type()))
                .map(ReleaseInputs.Requirement::key).toList();
        if (nfrs.isEmpty()) {
            return met(Criterion.REL_07, "The baseline has no non-functional requirements.", List.of());
        }
        List<String> problems = new ArrayList<>();
        List<Evidence> ev = new ArrayList<>();
        for (String key : nfrs) {
            List<Case> cases = in.cases().stream().filter(c -> c.nonFunctional() && c.requirementKeys().contains(key)).toList();
            if (cases.isEmpty()) {
                problems.add(key + " has no non-functional test case");
                continue;
            }
            for (Case c : cases) {
                ev.add(execution(c));
                if (!"PASS".equals(c.latestStatus()) || !"TARGET_MET".equals(c.nfrResult())) {
                    problems.add(c.key() + " (" + key + ") " + (c.latestStatus() == null ? "not run"
                            : c.latestStatus() + (c.nfrResult() == null ? "" : ", " + c.nfrResult())));
                }
            }
        }
        return problems.isEmpty() ? met(Criterion.REL_07, "Every non-functional target is met (" + nfrs.size() + " requirement(s)).", ev)
                : notMet(Criterion.REL_07, String.join("; ", problems) + ".", ev);
    }

    // REL-08
    static Result security(ReleaseInputs in) {
        ReleaseInputs.Security s = in.security();
        if (!s.scopeConfirmed()) {
            return notMet(Criterion.REL_08, "No security test scope has been confirmed.", List.of());
        }
        List<Evidence> ev = new ArrayList<>();
        ev.add(new Evidence("SECURITY_SCOPE", String.valueOf(s.scopeVersion()), "Scope v" + s.scopeVersion()));
        List<String> notRun = new ArrayList<>();
        for (ReleaseInputs.Tool t : s.tools()) {
            if (t.ran() && t.scanId() != null) {
                ev.add(new Evidence("SCAN", t.scanId().toString(), t.tool()));
            } else {
                notRun.add(t.tool() + " (" + t.reason() + ")");
            }
        }
        if (s.tools().isEmpty()) {
            return notMet(Criterion.REL_08, "The confirmed scope names no tool.", ev);
        }
        return notRun.isEmpty() ? met(Criterion.REL_08, "Every tool of scope v" + s.scopeVersion() + " ran: "
                + String.join(", ", s.tools().stream().map(ReleaseInputs.Tool::tool).toList()) + ".", ev)
                : notMet(Criterion.REL_08, "Not run: " + String.join(", ", notRun) + ".", ev);
    }

    // REL-09
    static Result vulnerabilities(ReleaseInputs in) {
        List<String> blocking = in.security().blockingFindings();
        List<Evidence> ev = blocking.stream().map(k -> new Evidence("FINDING", k, k)).toList();
        return blocking.isEmpty() ? met(Criterion.REL_09, "No open confirmed Critical or High finding.", List.of())
                : notMet(Criterion.REL_09, "Open Critical/High findings: " + String.join(", ", blocking)
                        + ". Fix them, or have the Owner accept the risk.", ev);
    }

    // REL-10
    static Result defects(ReleaseInputs in) {
        List<Evidence> ev = in.openDefects().stream().map(d -> new Evidence("DEFECT", d.key(), d.key() + " " + d.severity() + " "
                + d.status())).toList();
        return in.openDefects().isEmpty()
                ? met(Criterion.REL_10, "No open defect (deferred or accepted ones carry the Owner's approval).", List.of())
                : notMet(Criterion.REL_10, in.openDefects().size() + " open defect(s): " + String.join(", ",
                        in.openDefects().stream().map(ReleaseInputs.Issue::key).toList()) + ".", ev);
    }

    // REL-11
    static Result documents(ReleaseInputs in) {
        List<String> required = requiredDocuments(in.targetScope());
        Map<String, Document> byType = new LinkedHashMap<>();
        in.documents().forEach(d -> byType.put(d.type(), d));
        List<String> problems = new ArrayList<>();
        List<Evidence> ev = new ArrayList<>();
        for (String type : required) {
            Document d = byType.get(type);
            if (d == null) {
                problems.add(type + " not generated");
                continue;
            }
            ev.add(new Evidence("DOCUMENT_VERSION", d.versionId().toString(), d.number() + " v" + d.version() + " " + d.status()));
            if (!DOCUMENT_DONE.contains(d.status())) {
                problems.add(d.number() + " is " + d.status() + (d.missingEvidence() > 0 ? " (" + d.missingEvidence() + " gaps)" : ""));
            } else if (in.head() == null || !in.head().equals(d.commitSha())) {
                problems.add(d.number() + " was built at " + shortSha(d.commitSha()) + ", not the release commit");
            }
        }
        return problems.isEmpty() ? met(Criterion.REL_11, "All " + required.size() + " required document(s) are complete at "
                + shortSha(in.head()) + ".", ev) : notMet(Criterion.REL_11, String.join("; ", problems) + ".", ev);
    }

    // REL-12
    static Result traceability(ReleaseInputs in) {
        if (in.trace().isEmpty()) {
            return notMet(Criterion.REL_12, "There are no baselined requirements to trace.", List.of());
        }
        List<String> untraced = new ArrayList<>();
        List<Evidence> ev = new ArrayList<>();
        for (ReleaseInputs.Trace t : in.trace()) {
            if (!t.testCases().isEmpty()) {
                continue;
            }
            if (in.deviations().contains(t.requirement())) {
                ev.add(new Evidence("DEVIATION", t.requirement(), t.requirement() + " deviation recorded"));
            } else {
                untraced.add(t.requirement());
            }
        }
        int deviations = (int) ev.stream().filter(e -> "DEVIATION".equals(e.type())).count();
        return untraced.isEmpty() ? met(Criterion.REL_12, "Every requirement is traced to a test case"
                + (deviations == 0 ? "." : ", or has a recorded deviation (" + deviations + ")."), ev)
                : notMet(Criterion.REL_12, "Not traced to a test case and no deviation recorded: " + String.join(", ", untraced) + ".", ev);
    }

    // REL-13
    static Result deployment(ReleaseInputs in) {
        Document guide = in.documents().stream().filter(d -> "INSTALL_GUIDE".equals(d.type())).findFirst().orElse(null);
        if (guide == null || !DOCUMENT_DONE.contains(guide.status()) || in.head() == null || !in.head().equals(guide.commitSha())) {
            return notMet(Criterion.REL_13, "The Installation & Deployment Guide must be complete at the release commit first.",
                    List.of());
        }
        ReleaseInputs.Verification v = in.verification();
        if (v == null || !v.commitSha().equals(in.head()) || !v.guideVersionId().equals(guide.versionId())) {
            return notMet(Criterion.REL_13, "No deployment verification of " + guide.number() + " v" + guide.version()
                    + " at the release commit.", List.of(new Evidence("DOCUMENT_VERSION", guide.versionId().toString(),
                            guide.number() + " v" + guide.version())));
        }
        List<Evidence> ev = List.of(new Evidence("RUN", v.runId().toString(), "Deployment verification"),
                new Evidence("DOCUMENT_VERSION", guide.versionId().toString(), guide.number() + " v" + guide.version()));
        if (!"FINISHED".equals(v.run().status())) {
            return notMet(Criterion.REL_13, "The deployment verification is still running.", ev);
        }
        return v.run().succeeded() ? met(Criterion.REL_13, "The instructions of " + guide.number() + " v" + guide.version()
                + " ran successfully in the sandbox at " + shortSha(in.head()) + ".", ev)
                : notMet(Criterion.REL_13, "The deployment verification ended " + v.run().outcome() + (v.run().exitCode() == null
                        ? "" : " with exit code " + v.run().exitCode()) + ".", ev);
    }

    // REL-14
    static Result recorded(ReleaseInputs in) {
        ReleaseInputs.Candidate c = in.candidate();
        if (c == null || in.head() == null || !in.head().equals(c.commitSha()) || c.manifestSha256() == null
                || c.packageSha256() == null || !Set.of("CANDIDATE", "RELEASED").contains(c.status())) {
            String why = c != null && "PREPARING".equals(c.status()) ? "The release package is being prepared."
                    : "No release record with manifest and artifact hashes at the release commit.";
            return notMet(Criterion.REL_14, why, c == null ? List.of() : List.of(new Evidence("RELEASE", c.id().toString(), c.key()
                    + " " + c.status())));
        }
        return met(Criterion.REL_14, c.key() + " records commit " + shortSha(c.commitSha()) + ", manifest "
                + shortSha(c.manifestSha256()) + " and package " + shortSha(c.packageSha256()) + ".",
                List.of(new Evidence("RELEASE", c.id().toString(), c.key())));
    }

    // REL-15
    static Result scope(ReleaseInputs in) {
        List<String> missing = new ArrayList<>();
        for (String stage : ReleaseInputs.STAGES) {
            String status = in.execution().stages().get(stage);
            if (!in.targetScope().contains(stage) || "NOT_PERFORMED".equals(status)) {
                missing.add(stage);
            }
        }
        return missing.isEmpty() ? met(Criterion.REL_15, "Every stage is in the target scope and none was skipped.", List.of())
                : notMet(Criterion.REL_15, "Not performed: " + String.join(", ", missing)
                        + ". The project ends Delivered, limited scope and cannot be released (BR-42).", List.of());
    }
}
