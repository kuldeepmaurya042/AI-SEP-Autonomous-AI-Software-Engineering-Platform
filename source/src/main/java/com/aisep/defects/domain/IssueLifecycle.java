package com.aisep.defects.domain;

import static com.aisep.defects.domain.IssueStatus.ACCEPTED_RISK;
import static com.aisep.defects.domain.IssueStatus.ASSIGNED;
import static com.aisep.defects.domain.IssueStatus.CLOSED;
import static com.aisep.defects.domain.IssueStatus.DEFERRED;
import static com.aisep.defects.domain.IssueStatus.FIXED;
import static com.aisep.defects.domain.IssueStatus.IN_PROGRESS;
import static com.aisep.defects.domain.IssueStatus.NEW;
import static com.aisep.defects.domain.IssueStatus.REJECTED;
import static com.aisep.defects.domain.IssueStatus.REOPENED;
import static com.aisep.defects.domain.IssueStatus.RETEST;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The table-driven lifecycle of SRS 6.4 (SDD 11.2). Each transition names the group that may take it
 * and what it needs. Agents act only within their role: a Developer agent moves a defect up to FIXED
 * and nothing else (BR-31); Owner decisions are never taken by an agent.
 */
public final class IssueLifecycle {

    /** Who may take a transition. */
    public enum Group {
        /** Tester, Security Tester, or the Owner (DEFECT_RAISE or DEFECT_OWNER_DECIDE). */
        TRIAGE,
        /** Developer (DEFECT_FIX). */
        DEVELOPER,
        /** Tester or Security Tester with re-execution evidence (DEFECT_VERIFY). */
        VERIFY,
        /** The Owner or an administrator (DEFECT_OWNER_DECIDE); proposed by a Tester as a request. */
        OWNER,
        /** The platform itself. */
        SYSTEM
    }

    /** What a transition needs besides the right actor. */
    public enum Needs { NOTHING, ASSIGNEE, COMMENT, JUSTIFICATION, FIX_COMMIT, BUILD_WITH_FIX, PASSING_RETEST, FAILING_RETEST }

    public record Transition(IssueStatus from, IssueStatus to, Group group, Needs needs) {}

    /** How the actor is acting: a person, or an agent of a role. */
    public enum Acting { HUMAN, DEVELOPER_AGENT, TESTER_AGENT, SECURITY_TESTER_AGENT, SYSTEM }

    public static final List<Transition> TABLE = List.of(
            new Transition(NEW, ASSIGNED, Group.TRIAGE, Needs.ASSIGNEE),
            new Transition(NEW, REJECTED, Group.TRIAGE, Needs.COMMENT),
            new Transition(NEW, DEFERRED, Group.OWNER, Needs.JUSTIFICATION),
            new Transition(NEW, ACCEPTED_RISK, Group.OWNER, Needs.JUSTIFICATION),
            new Transition(ASSIGNED, IN_PROGRESS, Group.DEVELOPER, Needs.NOTHING),
            new Transition(IN_PROGRESS, FIXED, Group.DEVELOPER, Needs.FIX_COMMIT),
            new Transition(FIXED, RETEST, Group.SYSTEM, Needs.BUILD_WITH_FIX),
            new Transition(RETEST, CLOSED, Group.VERIFY, Needs.PASSING_RETEST),
            new Transition(RETEST, REOPENED, Group.VERIFY, Needs.FAILING_RETEST),
            new Transition(CLOSED, REOPENED, Group.VERIFY, Needs.COMMENT),
            new Transition(REOPENED, ASSIGNED, Group.TRIAGE, Needs.ASSIGNEE),
            new Transition(DEFERRED, REOPENED, Group.OWNER, Needs.COMMENT),
            new Transition(ACCEPTED_RISK, REOPENED, Group.OWNER, Needs.COMMENT));

    private IssueLifecycle() {}

    public static Optional<Transition> find(IssueStatus from, IssueStatus to) {
        return TABLE.stream().filter(t -> t.from() == from && t.to() == to).findFirst();
    }

    public static List<Transition> from(IssueStatus status) {
        return TABLE.stream().filter(t -> t.from() == status).toList();
    }

    /** The groups an actor may act in, given how it acts and which operations its user may perform. */
    public static Set<Group> groups(Acting acting, boolean mayRaise, boolean mayFix, boolean mayVerify, boolean mayDecide) {
        return switch (acting) {
            case SYSTEM -> Set.of(Group.SYSTEM);
            case DEVELOPER_AGENT -> mayFix ? Set.of(Group.DEVELOPER) : Set.of();
            case TESTER_AGENT, SECURITY_TESTER_AGENT -> {
                java.util.EnumSet<Group> g = java.util.EnumSet.noneOf(Group.class);
                if (mayRaise) {
                    g.add(Group.TRIAGE);
                }
                if (mayVerify) {
                    g.add(Group.VERIFY);
                }
                yield Set.copyOf(g);
            }
            case HUMAN -> {
                java.util.EnumSet<Group> g = java.util.EnumSet.noneOf(Group.class);
                if (mayRaise || mayDecide) {
                    g.add(Group.TRIAGE);
                }
                if (mayFix) {
                    g.add(Group.DEVELOPER);
                }
                if (mayVerify) {
                    g.add(Group.VERIFY);
                }
                if (mayDecide) {
                    g.add(Group.OWNER);
                }
                yield Set.copyOf(g);
            }
        };
    }

    /** True when a Tester (agent or person) may propose this Owner transition as a request. */
    public static boolean requestable(Transition t, Set<Group> groups) {
        return t.group() == Group.OWNER && t.from() == NEW && groups.contains(Group.TRIAGE) && !groups.contains(Group.OWNER);
    }
}
