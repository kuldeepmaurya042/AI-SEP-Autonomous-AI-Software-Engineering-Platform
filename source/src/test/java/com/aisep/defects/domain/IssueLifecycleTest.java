package com.aisep.defects.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.defects.domain.IssueLifecycle.Acting;
import com.aisep.defects.domain.IssueLifecycle.Group;
import com.aisep.defects.domain.IssueLifecycle.Needs;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The lifecycle table of SRS 6.4 and who may act in it (BR-31). */
class IssueLifecycleTest {

    @Test
    @Tag("FR-DEF-001") @Tag("BR-31")
    void theTableMatchesTheSrs() {
        assertThat(IssueLifecycle.TABLE).hasSize(13);
        assertThat(IssueLifecycle.find(IssueStatus.FIXED, IssueStatus.CLOSED)).as("no shortcut past retest").isEmpty();
        assertThat(IssueLifecycle.find(IssueStatus.IN_PROGRESS, IssueStatus.CLOSED)).isEmpty();
        assertThat(IssueLifecycle.find(IssueStatus.FIXED, IssueStatus.RETEST).orElseThrow().group()).isEqualTo(Group.SYSTEM);
        assertThat(IssueLifecycle.find(IssueStatus.RETEST, IssueStatus.CLOSED).orElseThrow().needs())
                .isEqualTo(Needs.PASSING_RETEST);
        assertThat(IssueLifecycle.find(IssueStatus.RETEST, IssueStatus.REOPENED).orElseThrow().needs())
                .isEqualTo(Needs.FAILING_RETEST);
        assertThat(IssueLifecycle.find(IssueStatus.NEW, IssueStatus.ACCEPTED_RISK).orElseThrow().group()).isEqualTo(Group.OWNER);
        assertThat(IssueLifecycle.from(IssueStatus.CLOSED)).extracting(IssueLifecycle.Transition::to)
                .containsExactly(IssueStatus.REOPENED);
        assertThat(IssueLifecycle.from(IssueStatus.REJECTED)).as("rejection is final").isEmpty();
        for (IssueLifecycle.Transition t : IssueLifecycle.TABLE) {
            assertThat(t.to() == IssueStatus.CLOSED).as("only VERIFY closes").isEqualTo(t.to() == IssueStatus.CLOSED
                    && t.group() == Group.VERIFY);
        }
        assertThat(IssueStatus.OPEN).doesNotContain(IssueStatus.CLOSED, IssueStatus.REJECTED, IssueStatus.DEFERRED,
                IssueStatus.ACCEPTED_RISK);
    }

    @Test
    @Tag("BR-31") @Tag("FR-AGT-007")
    void agentsActOnlyWithinTheirRole() {
        assertThat(IssueLifecycle.groups(Acting.DEVELOPER_AGENT, true, true, true, true)).containsExactly(Group.DEVELOPER);
        assertThat(IssueLifecycle.groups(Acting.DEVELOPER_AGENT, false, false, false, false)).isEmpty();
        assertThat(IssueLifecycle.groups(Acting.TESTER_AGENT, true, true, true, true))
                .containsExactlyInAnyOrder(Group.TRIAGE, Group.VERIFY);
        assertThat(IssueLifecycle.groups(Acting.SECURITY_TESTER_AGENT, true, false, true, false))
                .doesNotContain(Group.OWNER, Group.DEVELOPER);
        assertThat(IssueLifecycle.groups(Acting.HUMAN, false, false, false, true))
                .containsExactlyInAnyOrder(Group.TRIAGE, Group.OWNER);
        assertThat(IssueLifecycle.groups(Acting.HUMAN, true, true, true, false))
                .containsExactlyInAnyOrder(Group.TRIAGE, Group.DEVELOPER, Group.VERIFY);
        assertThat(IssueLifecycle.groups(Acting.SYSTEM, false, false, false, false)).containsExactly(Group.SYSTEM);

        IssueLifecycle.Transition defer = IssueLifecycle.find(IssueStatus.NEW, IssueStatus.DEFERRED).orElseThrow();
        assertThat(IssueLifecycle.requestable(defer, Set.of(Group.TRIAGE, Group.VERIFY))).isTrue();
        assertThat(IssueLifecycle.requestable(defer, Set.of(Group.TRIAGE, Group.OWNER))).as("the Owner decides").isFalse();
        assertThat(IssueLifecycle.requestable(defer, EnumSet.of(Group.DEVELOPER))).isFalse();
        IssueLifecycle.Transition reopenDeferred = IssueLifecycle.find(IssueStatus.DEFERRED, IssueStatus.REOPENED).orElseThrow();
        assertThat(IssueLifecycle.requestable(reopenDeferred, Set.of(Group.TRIAGE))).isFalse();
    }
}
