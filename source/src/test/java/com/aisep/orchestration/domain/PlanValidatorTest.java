package com.aisep.orchestration.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.Capability;
import com.aisep.project.api.Stage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The deterministic plan rules (FR-ORC-001, -002, BR-06, ADR-07). */
@Tag("FR-ORC-001") @Tag("FR-ORC-002") @Tag("BR-06")
class PlanValidatorTest {

    private static final Set<Stage> ALL = EnumSet.allOf(Stage.class);
    private static final Set<Capability> CAPS = EnumSet.allOf(Capability.class);
    private static final Set<String> BASELINE = Set.of("FR-001", "FR-002");

    private static ProposedTask t(String key, Stage stage, String... deps) {
        return new ProposedTask(key, "Title " + key, "Description " + key, stage.name(), null, List.of(deps), List.of("FR-001"));
    }

    private static List<ProposedTask> fullPlan() {
        return List.of(t("A", Stage.ARCHITECTURE), t("D", Stage.DEVELOPMENT, "A"), t("T", Stage.TESTING, "D"),
                t("S", Stage.SECURITY_REVIEW, "D"), t("O", Stage.DOCUMENTATION, "T", "S"));
    }

    @Test
    void aSequentialPlanCoveringTheScopeIsValid() {
        PlanValidator.Result r = PlanValidator.validate(fullPlan(), ALL, CAPS, BASELINE, Set.of());
        assertThat(r.errors()).isEmpty();
        assertThat(r.valid()).isTrue();
        assertThat(r.tasks()).extracting(PlanValidator.ValidTask::stage).containsExactly(Stage.values());
    }

    @Test
    void capabilityIsGivenByTheStageAndMustBeHeld() {
        ProposedTask wrong = new ProposedTask("D", "t", "d", "DEVELOPMENT", "ARCHITECT", List.of(), List.of());
        PlanValidator.Result r = PlanValidator.validate(List.of(t("A", Stage.ARCHITECTURE), wrong),
                EnumSet.of(Stage.ARCHITECTURE, Stage.DEVELOPMENT), CAPS, BASELINE, Set.of());
        assertThat(r.errors()).anyMatch(e -> e.contains("done by DEVELOPER, not ARCHITECT"));

        r = PlanValidator.validate(List.of(t("A", Stage.ARCHITECTURE), t("D", Stage.DEVELOPMENT)),
                EnumSet.of(Stage.ARCHITECTURE, Stage.DEVELOPMENT), EnumSet.of(Capability.ARCHITECT), BASELINE, Set.of());
        assertThat(r.errors()).containsExactly("D: you do not hold the DEVELOPER capability needed for DEVELOPMENT.");
        assertThat(r.tasks()).isEmpty();
    }

    @Test
    void stagesOutsideTheScopeOrCompleteAreRefusedAndInScopeStagesMustBeCovered() {
        PlanValidator.Result r = PlanValidator.validate(List.of(t("T", Stage.TESTING)), EnumSet.of(Stage.ARCHITECTURE,
                Stage.DEVELOPMENT), CAPS, BASELINE, Set.of(Stage.ARCHITECTURE));
        assertThat(r.errors()).contains("T: TESTING is outside the project's target scope.",
                "The plan has no task for DEVELOPMENT, which is in the target scope.");
        assertThat(r.errors()).noneMatch(e -> e.contains("no task for ARCHITECTURE"));

        r = PlanValidator.validate(List.of(t("A", Stage.ARCHITECTURE), t("D", Stage.DEVELOPMENT)),
                EnumSet.of(Stage.ARCHITECTURE, Stage.DEVELOPMENT), CAPS, BASELINE, Set.of(Stage.ARCHITECTURE));
        assertThat(r.errors()).containsExactly("A: ARCHITECTURE is already complete.");

        r = PlanValidator.validate(List.of(t("A", Stage.ARCHITECTURE)), EnumSet.of(Stage.ARCHITECTURE, Stage.DEVELOPMENT),
                EnumSet.of(Capability.ARCHITECT), BASELINE, Set.of());
        assertThat(r.valid()).as("a stage the requester cannot do need not be covered").isTrue();
    }

    @Test
    void dependenciesMustExistPointBackwardsAndNotCycle() {
        PlanValidator.Result r = PlanValidator.validate(List.of(t("A", Stage.ARCHITECTURE, "D"), t("D", Stage.DEVELOPMENT, "X")),
                EnumSet.of(Stage.ARCHITECTURE, Stage.DEVELOPMENT), CAPS, BASELINE, Set.of());
        assertThat(r.errors()).contains("A (ARCHITECTURE) cannot depend on D of the later stage DEVELOPMENT.",
                "D depends on X, which is not in the plan.");

        r = PlanValidator.validate(List.of(t("D1", Stage.DEVELOPMENT, "D2"), t("D2", Stage.DEVELOPMENT, "D1"), t("D3",
                Stage.DEVELOPMENT, "D3")), EnumSet.of(Stage.DEVELOPMENT), CAPS, BASELINE, Set.of());
        assertThat(r.errors()).anyMatch(e -> e.startsWith("The dependencies form a cycle"));
        assertThat(r.errors()).contains("D3 depends on itself.");
    }

    @Test
    void keysTextsRequirementsAndSizeAreChecked() {
        ProposedTask bad = new ProposedTask("bad key!", "", "", "DEVELOPMENT", null, List.of(), List.of());
        ProposedTask unknownReq = new ProposedTask("R", "t", "d", "DEVELOPMENT", null, List.of(), List.of("FR-999"));
        PlanValidator.Result r = PlanValidator.validate(List.of(bad, unknownReq, t("D", Stage.DEVELOPMENT), t("D", Stage.DEVELOPMENT)),
                EnumSet.of(Stage.DEVELOPMENT), CAPS, BASELINE, Set.of());
        assertThat(r.errors()).anyMatch(e -> e.contains("must be 1 to 30 letters"));
        assertThat(r.errors()).contains("Task key D is used twice.");
        assertThat(r.errors()).anyMatch(e -> e.contains("FR-999 is not a requirement of the approved baseline"));

        ProposedTask unknown = new ProposedTask("Z", "t", "d", "DEPLOYMENT", null, List.of(), List.of());
        assertThat(PlanValidator.validate(List.of(unknown), ALL, CAPS, BASELINE, Set.of()).errors())
                .anyMatch(e -> e.contains("\"DEPLOYMENT\" is not a stage"));

        assertThat(PlanValidator.validate(List.of(), ALL, CAPS, BASELINE, Set.of()).errors()).containsExactly("The plan has no tasks.");
        List<ProposedTask> many = new ArrayList<>();
        for (int i = 0; i <= PlanValidator.MAX_TASKS; i++) {
            many.add(t("K" + i, Stage.DEVELOPMENT));
        }
        assertThat(PlanValidator.validate(many, ALL, CAPS, BASELINE, Set.of()).errors()).containsExactly("A plan has at most 100 tasks.");
    }
}
