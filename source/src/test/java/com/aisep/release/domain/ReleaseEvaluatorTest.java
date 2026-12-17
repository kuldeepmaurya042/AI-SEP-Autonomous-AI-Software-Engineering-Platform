package com.aisep.release.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.aisep.release.domain.ReleaseEvaluator.Criterion;
import com.aisep.release.domain.ReleaseEvaluator.Evaluation;
import com.aisep.release.domain.ReleaseEvaluator.StageStatus;
import com.aisep.release.domain.ReleaseInputs.Case;
import com.aisep.release.domain.ReleaseInputs.Document;

/** Each release criterion with a case where it is met and one where it is not (M16 acceptance; FR-RLS-002). */
class ReleaseEvaluatorTest {

    static final String HEAD = "0123456789abcdef0123456789abcdef01234567";
    static final String OLD = "fedcba9876543210fedcba9876543210fedcba98";
    static final UUID GUIDE = UUID.randomUUID();
    static final UUID RUN = UUID.randomUUID();

    static Map<String, String> stagesComplete() {
        Map<String, String> m = new HashMap<>();
        ReleaseInputs.STAGES.forEach(s -> m.put(s, "COMPLETE"));
        return m;
    }

    static List<Document> documents(String commit) {
        List<Document> out = new ArrayList<>();
        for (String t : ReleaseEvaluator.requiredDocuments(Set.copyOf(ReleaseInputs.STAGES))) {
            out.add(new Document(t, "SHOP-" + t + "-001", UUID.randomUUID(), "INSTALL_GUIDE".equals(t) ? GUIDE : UUID.randomUUID(), 1,
                    "COMPLETE", commit, 0));
        }
        return out;
    }

    static ReleaseInputs.Run ok(String commit) {
        return new ReleaseInputs.Run(RUN, "BUILD", "FINISHED", "EXITED", 0, commit, Instant.parse("2026-11-12T10:00:00Z"));
    }

    /** Every criterion met. */
    static ReleaseInputs all() {
        return new ReleaseInputs("IN_PROGRESS", Set.copyOf(ReleaseInputs.STAGES), HEAD,
                new ReleaseInputs.Baseline(UUID.randomUUID(), 2, "hash", List.of(new ReleaseInputs.Requirement("FR-001", "FUNCTIONAL", "M"),
                        new ReleaseInputs.Requirement("NFR-001", "NON_FUNCTIONAL", "M"))),
                new ReleaseInputs.Architecture(4, "pkg", true, true, List.of()),
                new ReleaseInputs.Execution("COMPLETED", stagesComplete(), List.of(
                        new ReleaseInputs.Task("T-1", "Build it", "DEVELOPMENT", "IMPLEMENTATION", "DONE"),
                        new ReleaseInputs.Task("T-2", "Old", "DEVELOPMENT", "IMPLEMENTATION", "SUPERSEDED"))),
                List.of(ok(HEAD)),
                List.of(new Case("TC-0001", "Search", false, "AUTOMATED", List.of("FR-001"), "PASS", "AUTOMATED", HEAD, UUID.randomUUID(),
                        null), new Case("TC-0002", "Speed", true, "AUTOMATED", List.of("NFR-001"), "PASS", "AUTOMATED", HEAD,
                                UUID.randomUUID(), "TARGET_MET")),
                new ReleaseInputs.Security(true, 1, List.of(new ReleaseInputs.Tool("TRIVY_SECRET", true, null, UUID.randomUUID())),
                        List.of()),
                List.of(), documents(HEAD),
                List.of(new ReleaseInputs.Trace("FR-001", List.of("TC-0001")), new ReleaseInputs.Trace("NFR-001", List.of("TC-0002"))),
                Set.of(), new ReleaseInputs.Verification(RUN, HEAD, GUIDE, ok(HEAD)),
                new ReleaseInputs.Candidate(UUID.randomUUID(), "SHOP-R1", "CANDIDATE", HEAD, "m", "p"), true, true);
    }

    static ReleaseInputs with(UnaryOperator<Builder> change) {
        return change.apply(new Builder(all())).build();
    }

    /** Copies {@link ReleaseInputs} with one part changed. */
    static final class Builder {
        ReleaseInputs i;

        Builder(ReleaseInputs i) {
            this.i = i;
        }

        ReleaseInputs build() {
            return i;
        }

        Builder set(String what, Object value) {
            i = new ReleaseInputs(
                    what.equals("state") ? (String) value : i.projectState(),
                    what.equals("scope") ? cast(value) : i.targetScope(),
                    what.equals("head") ? (String) value : i.head(),
                    what.equals("baseline") ? (ReleaseInputs.Baseline) value : i.baseline(),
                    what.equals("architecture") ? (ReleaseInputs.Architecture) value : i.architecture(),
                    what.equals("execution") ? (ReleaseInputs.Execution) value : i.execution(),
                    what.equals("builds") ? cast(value) : i.builds(),
                    what.equals("cases") ? cast(value) : i.cases(),
                    what.equals("security") ? (ReleaseInputs.Security) value : i.security(),
                    what.equals("defects") ? cast(value) : i.openDefects(),
                    what.equals("documents") ? cast(value) : i.documents(),
                    what.equals("trace") ? cast(value) : i.trace(),
                    what.equals("deviations") ? cast(value) : i.deviations(),
                    what.equals("verification") ? (ReleaseInputs.Verification) value : i.verification(),
                    what.equals("candidate") ? (ReleaseInputs.Candidate) value : i.candidate(),
                    what.equals("testingRequired") ? (Boolean) value : i.testingApprovalRequired(),
                    what.equals("testingApproved") ? (Boolean) value : i.testingApproved());
            return this;
        }

        @SuppressWarnings("unchecked")
        private static <T> T cast(Object o) {
            return (T) o;
        }
    }

    static void assertOnly(ReleaseInputs in, Criterion c, String detailFragment) {
        Evaluation e = ReleaseEvaluator.evaluate(in);
        assertThat(e.result(c).met()).as(c.id()).isFalse();
        assertThat(e.result(c).detail()).as(c.id()).contains(detailFragment);
        assertThat(e.ready()).isFalse();
    }

    @Test
    @Tag("FR-RLS-002") @Tag("FR-RLS-003")
    void everyCriterionMetMakesTheProjectReady() {
        Evaluation e = ReleaseEvaluator.evaluate(all());
        for (ReleaseEvaluator.Result r : e.results()) {
            assertThat(r.met()).as(r.criterion().id() + ": " + r.detail()).isTrue();
        }
        assertThat(e.results()).hasSize(15);
        assertThat(e.ready()).isTrue();
        assertThat(e.preparable()).isTrue();
        assertThat(e.stages()).allMatch(ReleaseEvaluator.Stage::met).hasSize(4);
        assertThat(e.result(Criterion.REL_04).evidence()).extracting(ReleaseEvaluator.Evidence::type).containsExactly("RUN");
        assertThat(e.result(Criterion.REL_11).evidence()).hasSize(10);
        assertThat(Criterion.REL_09.id()).isEqualTo("REL-09");
        assertThat(Criterion.REL_09.title()).contains("vulnerabilities");
    }

    @Test
    @Tag("REL-01")
    void rel01Baseline() {
        assertOnly(with(b -> b.set("baseline", null)), Criterion.REL_01, "no approved requirement baseline");
        assertThat(ReleaseEvaluator.evaluate(all()).result(Criterion.REL_01).detail()).contains("Baseline 2 is approved");
    }

    @Test
    @Tag("REL-02")
    void rel02Architecture() {
        assertOnly(with(b -> b.set("architecture", new ReleaseInputs.Architecture(4, "pkg", true, false, List.of()))),
                Criterion.REL_02, "approval is required and not given");
        assertOnly(with(b -> b.set("architecture", new ReleaseInputs.Architecture(0, "pkg", true, true, List.of()))),
                Criterion.REL_02, "No architecture artifact");
        assertOnly(with(b -> b.set("architecture", new ReleaseInputs.Architecture(4, "pkg", true, true, List.of("ACR-001")))),
                Criterion.REL_02, "ACR-001");
        Map<String, String> stages = stagesComplete();
        stages.put("ARCHITECTURE", "IN_PROGRESS");
        assertOnly(with(b -> b.set("execution", new ReleaseInputs.Execution("RUNNING", stages, all().execution().tasks()))),
                Criterion.REL_02, "stage is not complete");
        assertThat(ReleaseEvaluator.evaluate(with(b -> b.set("architecture", new ReleaseInputs.Architecture(4, "pkg", false, false,
                List.of())))).result(Criterion.REL_02).met()).as("approval not required in autonomous mode").isTrue();
    }

    @Test
    @Tag("REL-03")
    void rel03Tasks() {
        assertOnly(with(b -> b.set("execution", new ReleaseInputs.Execution("COMPLETED", stagesComplete(), List.of(
                new ReleaseInputs.Task("T-1", "Build it", "DEVELOPMENT", "IMPLEMENTATION", "DONE"),
                new ReleaseInputs.Task("T-3", "Fix", "DEVELOPMENT", "FIX", "FAILED"))))), Criterion.REL_03, "T-3 (FAILED)");
        assertOnly(with(b -> b.set("execution", new ReleaseInputs.Execution("COMPLETED", stagesComplete(), List.of()))),
                Criterion.REL_03, "no implementation tasks");
    }

    @Test
    @Tag("REL-04")
    void rel04Build() {
        assertOnly(with(b -> b.set("builds", List.of(ok(OLD)))), Criterion.REL_04, "No finished build at the release commit");
        assertOnly(with(b -> b.set("builds", List.of(ok(HEAD), new ReleaseInputs.Run(UUID.randomUUID(), "BUILD", "FINISHED",
                "EXITED", 2, HEAD, Instant.parse("2026-11-12T11:00:00Z"))))), Criterion.REL_04, "exit code 2");
        assertOnly(with(b -> b.set("head", null)), Criterion.REL_04, "no repository commit");
    }

    @Test
    @Tag("REL-05")
    void rel05Automated() {
        List<Case> cases = new ArrayList<>(all().cases());
        cases.set(0, new Case("TC-0001", "Search", false, "AUTOMATED", List.of("FR-001"), "PASS", "AUTOMATED", OLD, null, null));
        assertOnly(with(b -> b.set("cases", cases)), Criterion.REL_05, "TC-0001");
        assertOnly(with(b -> b.set("cases", List.of(new Case("TC-0003", "Manual", false, "MANUAL", List.of("FR-001"), "PASS",
                "HUMAN-EXECUTED", HEAD, null, null)))), Criterion.REL_05, "No automated test case");
    }

    @Test
    @Tag("REL-06")
    void rel06Functional() {
        List<Case> cases = new ArrayList<>(all().cases());
        cases.set(0, new Case("TC-0001", "Search", false, "AUTOMATED", List.of("FR-001"), "FAIL", "AUTOMATED", HEAD, null, null));
        assertOnly(with(b -> b.set("cases", cases)), Criterion.REL_06, "TC-0001 FAIL");
        assertOnly(with(b -> b.set("cases", List.of(all().cases().get(1)))), Criterion.REL_06, "No functional test case");
    }

    @Test
    @Tag("REL-07")
    void rel07NonFunctional() {
        List<Case> cases = new ArrayList<>(all().cases());
        cases.set(1, new Case("TC-0002", "Speed", true, "AUTOMATED", List.of("NFR-001"), "FAIL", "AUTOMATED", HEAD, null,
                "TARGET_MISSED"));
        assertOnly(with(b -> b.set("cases", cases)), Criterion.REL_07, "TARGET_MISSED");
        assertOnly(with(b -> b.set("cases", List.of(all().cases().get(0)))), Criterion.REL_07, "NFR-001 has no non-functional test case");
        ReleaseInputs noNfr = with(b -> b.set("baseline", new ReleaseInputs.Baseline(UUID.randomUUID(), 1, "h",
                List.of(new ReleaseInputs.Requirement("FR-001", "FUNCTIONAL", "M")))));
        assertThat(ReleaseEvaluator.evaluate(noNfr).result(Criterion.REL_07).met()).isTrue();
    }

    @Test
    @Tag("REL-08")
    void rel08Security() {
        assertOnly(with(b -> b.set("security", new ReleaseInputs.Security(false, null, List.of(), List.of()))), Criterion.REL_08,
                "No security test scope");
        assertOnly(with(b -> b.set("security", new ReleaseInputs.Security(true, 1, List.of(new ReleaseInputs.Tool("ZAP_BASELINE",
                false, "No scan was run.", null)), List.of()))), Criterion.REL_08, "ZAP_BASELINE (No scan was run.)");
        assertOnly(with(b -> b.set("security", new ReleaseInputs.Security(true, 1, List.of(), List.of()))), Criterion.REL_08,
                "names no tool");
    }

    @Test
    @Tag("REL-09") @Tag("BR-41")
    void rel09Vulnerabilities() {
        assertOnly(with(b -> b.set("security", new ReleaseInputs.Security(true, 1, all().security().tools(), List.of("SF-001")))),
                Criterion.REL_09, "SF-001");
    }

    @Test
    @Tag("REL-10")
    void rel10Defects() {
        assertOnly(with(b -> b.set("defects", List.of(new ReleaseInputs.Issue("DEF-001", "Broken", "LOW", "NEW")))), Criterion.REL_10,
                "DEF-001");
    }

    @Test
    @Tag("REL-11")
    void rel11Documents() {
        List<Document> docs = new ArrayList<>(documents(HEAD));
        docs.set(0, new Document("SRS", "SHOP-SRS-001", UUID.randomUUID(), UUID.randomUUID(), 1, "INCOMPLETE", HEAD, 2));
        assertOnly(with(b -> b.set("documents", docs)), Criterion.REL_11, "SHOP-SRS-001 is INCOMPLETE (2 gaps)");
        List<Document> stale = new ArrayList<>(documents(HEAD));
        stale.set(1, new Document("RTM", "SHOP-RTM-001", UUID.randomUUID(), UUID.randomUUID(), 1, "APPROVED", OLD, 0));
        assertOnly(with(b -> b.set("documents", stale)), Criterion.REL_11, "not the release commit");
        assertOnly(with(b -> b.set("documents", documents(HEAD).subList(1, 10))), Criterion.REL_11, "SRS not generated");
        assertThat(ReleaseEvaluator.requiredDocuments(Set.of("DEVELOPMENT"))).containsExactlyElementsOf(ReleaseEvaluator.ALWAYS_REQUIRED);
    }

    @Test
    @Tag("REL-12")
    void rel12Traceability() {
        List<ReleaseInputs.Trace> trace = List.of(new ReleaseInputs.Trace("FR-001", List.of("TC-0001")),
                new ReleaseInputs.Trace("NFR-001", List.of("TC-0002")), new ReleaseInputs.Trace("FR-002", List.of()));
        assertOnly(with(b -> b.set("trace", trace)), Criterion.REL_12, "FR-002");
        Evaluation withDeviation = ReleaseEvaluator.evaluate(with(b -> b.set("trace", trace).set("deviations", Set.of("FR-002"))));
        assertThat(withDeviation.result(Criterion.REL_12).met()).isTrue();
        assertThat(withDeviation.result(Criterion.REL_12).detail()).contains("deviation (1)");
        assertOnly(with(b -> b.set("trace", List.of())), Criterion.REL_12, "no baselined requirements");
    }

    @Test
    @Tag("REL-13")
    void rel13Deployment() {
        assertOnly(with(b -> b.set("verification", null)), Criterion.REL_13, "No deployment verification");
        assertOnly(with(b -> b.set("verification", new ReleaseInputs.Verification(RUN, HEAD, GUIDE, new ReleaseInputs.Run(RUN, "DEPLOY",
                "FINISHED", "EXITED", 1, HEAD, Instant.now())))), Criterion.REL_13, "exit code 1");
        assertOnly(with(b -> b.set("verification", new ReleaseInputs.Verification(RUN, HEAD, UUID.randomUUID(), ok(HEAD)))),
                Criterion.REL_13, "No deployment verification of");
        assertOnly(with(b -> b.set("verification", new ReleaseInputs.Verification(RUN, HEAD, GUIDE, new ReleaseInputs.Run(RUN, "DEPLOY",
                "RUNNING", null, null, HEAD, Instant.now())))), Criterion.REL_13, "still running");
        List<Document> docs = new ArrayList<>(documents(HEAD));
        docs.replaceAll(d -> "INSTALL_GUIDE".equals(d.type()) ? new Document(d.type(), d.number(), d.documentId(), d.versionId(), 1,
                "REVIEW_REQUIRED", HEAD, 0) : d);
        assertOnly(with(b -> b.set("documents", docs)), Criterion.REL_13, "must be complete at the release commit");
    }

    @Test
    @Tag("REL-14")
    void rel14Recorded() {
        Evaluation e = ReleaseEvaluator.evaluate(with(b -> b.set("candidate", null)));
        assertThat(e.result(Criterion.REL_14).met()).isFalse();
        assertThat(e.ready()).isFalse();
        assertThat(e.preparable()).as("everything else is met: a candidate can be recorded").isTrue();
        assertOnly(with(b -> b.set("candidate", new ReleaseInputs.Candidate(UUID.randomUUID(), "SHOP-R1", "PREPARING", HEAD, null,
                null))), Criterion.REL_14, "being prepared");
        assertOnly(with(b -> b.set("candidate", new ReleaseInputs.Candidate(UUID.randomUUID(), "SHOP-R1", "CANDIDATE", OLD, "m", "p"))),
                Criterion.REL_14, "No release record");
        assertThat(ReleaseEvaluator.evaluate(with(b -> b.set("execution", new ReleaseInputs.Execution("RUNNING", stagesComplete(),
                all().execution().tasks())).set("candidate", null))).preparable()).as("not while execution runs").isFalse();
    }

    @Test
    @Tag("REL-15") @Tag("BR-42")
    void rel15LimitedScopeIsNeverReady() {
        Map<String, String> stages = stagesComplete();
        stages.put("SECURITY_REVIEW", "NOT_PERFORMED");
        ReleaseInputs limited = with(b -> b.set("execution", new ReleaseInputs.Execution("COMPLETED", stages,
                all().execution().tasks())));
        assertOnly(limited, Criterion.REL_15, "SECURITY_REVIEW");
        assertThat(ReleaseEvaluator.evaluate(limited).preparable()).isFalse();
        assertOnly(with(b -> b.set("scope", Set.of("ARCHITECTURE", "DEVELOPMENT", "TESTING", "SECURITY_REVIEW"))), Criterion.REL_15,
                "DOCUMENTATION");
        assertOnly(with(b -> b.set("scope", Set.of("DEVELOPMENT", "TESTING", "SECURITY_REVIEW", "DOCUMENTATION"))), Criterion.REL_02,
                "outside the target scope");
    }

    @Test
    @Tag("FR-RLS-001")
    void stageStatusesAreSeparate() {
        Evaluation testingOnly = ReleaseEvaluator.evaluate(with(b -> b.set("security", new ReleaseInputs.Security(false, null, List.of(),
                List.of()))));
        Map<StageStatus, Boolean> met = new HashMap<>();
        testingOnly.stages().forEach(s -> met.put(s.status(), s.met()));
        assertThat(met).containsEntry(StageStatus.TESTING_COMPLETE, true).containsEntry(StageStatus.SECURITY_REVIEW_COMPLETE, false)
                .containsEntry(StageStatus.DEVELOPMENT_COMPLETE, true).containsEntry(StageStatus.DOCUMENTATION_COMPLETE, true);
        Evaluation unapproved = ReleaseEvaluator.evaluate(with(b -> b.set("testingApproved", false)));
        ReleaseEvaluator.Stage testing = unapproved.stages().stream().filter(s -> s.status() == StageStatus.TESTING_COMPLETE)
                .findFirst().orElseThrow();
        assertThat(testing.met()).isFalse();
        assertThat(testing.reasons()).containsExactly("The testing-completion approval is required and not given for the current results.");
        assertThat(ReleaseEvaluator.evaluate(with(b -> b.set("testingApproved", false).set("testingRequired", false))).stages())
                .allMatch(ReleaseEvaluator.Stage::met);
    }
}
