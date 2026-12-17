package com.aisep.access;

import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecision.DenyReason;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.AdminAccess;
import com.aisep.access.api.Audience;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.ContentScope;
import com.aisep.access.api.Operation;
import com.aisep.access.api.OperationSpec;
import com.aisep.access.api.ProjectRole;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.identity.application.UserAdministration;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The access decision for every operation in the catalogue, for every one of the 32 capability
 * combinations, for both application roles and for each project relationship (SEC-03 at the
 * application and project level; the orchestration, retry, tool-call and resume paths are added
 * with the modules that create them). Expected results are derived from SRS 4.2–4.4 here, not
 * from the implementation.
 */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
@Import(TestPolicies.class)
@Tag("SEC-03") @Tag("SEC-01") @Tag("FR-PRM-006")
class AccessDecisionMatrixIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("matrix");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    private enum Relation { OWNER, CONTRIBUTOR, VIEWER, NON_MEMBER }

    @Autowired AccessDecisions decisions;
    @Autowired Capabilities capabilities;
    @Autowired UserAccounts accounts;
    @Autowired UserAdministration administration;

    @BeforeEach
    @AfterEach
    void resetPolicies() {
        TestPolicies.reset();
    }

    @Test
    void everyOperationForEveryCapabilityCombinationRoleAndProjectRelation() {
        UserSummary grantor = newUser(accounts, Role.ADMIN, false, false);
        Capability[] all = Capability.values();
        List<String> mismatches = new ArrayList<>();
        int evaluated = 0;
        for (Role role : Role.values()) {
            UserSummary subject = newUser(accounts, role, false, false);
            for (int mask = 0; mask < 32; mask++) {
                Set<Capability> held = EnumSet.noneOf(Capability.class);
                for (int bit = 0; bit < all.length; bit++) {
                    if ((mask & (1 << bit)) != 0) {
                        held.add(all[bit]);
                        capabilities.grant(grantor.id(), subject.id(), all[bit], null);
                    } else {
                        capabilities.revoke(grantor.id(), subject.id(), all[bit], "matrix");
                    }
                }
                for (Relation relation : Relation.values()) {
                    UUID project = UUID.randomUUID();
                    if (relation != Relation.NON_MEMBER) {
                        TestPolicies.member(project, subject.id(), ProjectRole.valueOf(relation.name()));
                    }
                    for (Operation op : Operation.values()) {
                        boolean expected = expected(op.spec(), role == Role.ADMIN, held, relation);
                        boolean actual = decisions.decide(AccessRequest.of(subject.id(), op,
                                op.spec().projectScoped() ? project : null)).allowed();
                        evaluated++;
                        if (expected != actual) {
                            mismatches.add(op + " role=" + role + " caps=" + held + " rel=" + relation
                                    + " expected=" + expected);
                        }
                    }
                }
            }
        }
        assertThat(mismatches).isEmpty();
        assertThat(evaluated).isEqualTo(2 * 32 * 4 * Operation.values().length);
    }

    /** SRS 4.1–4.4 restated independently of the implementation. */
    private static boolean expected(OperationSpec spec, boolean admin, Set<Capability> held, Relation relation) {
        if (spec.audience() == Audience.PUBLIC || spec.audience() == Audience.SELF) {
            return true;
        }
        if (spec.audience() == Audience.ADMIN && !admin) {
            return false;
        }
        if (spec.projectScoped() && spec.audience() != Audience.ADMIN) {
            boolean roleOk = switch (relation) {
                case OWNER -> true;
                case CONTRIBUTOR -> spec.minProjectRole() != ProjectRole.OWNER;
                case VIEWER -> spec.minProjectRole() == ProjectRole.VIEWER;
                case NON_MEMBER -> false;
            };
            boolean adminOverride = admin && (relation == Relation.NON_MEMBER
                    ? spec.adminAccess() != AdminAccess.NONE
                    : spec.adminAccess() == AdminAccess.ACT);
            if (!roleOk && !adminOverride) {
                return false;
            }
        }
        // An administrator needs a capability like anyone else (SRS 4.1).
        return spec.capabilities().isEmpty() || spec.capabilities().stream().anyMatch(held::contains);
    }

    @Test
    void inactiveOrLockedAccountsAreDeniedEverythingButPublicOperations() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        UserSummary locked = newUser(accounts, Role.USER, false, false);
        for (Capability c : Capability.values()) {
            capabilities.grant(admin.id(), user.id(), c, null);
            capabilities.grant(admin.id(), locked.id(), c, null);
        }
        UUID project = UUID.randomUUID();
        TestPolicies.member(project, user.id(), ProjectRole.OWNER);
        TestPolicies.member(project, locked.id(), ProjectRole.OWNER);
        administration.deactivate(admin.id(), user.id());
        administration.lock(admin.id(), locked.id());
        for (Operation op : Operation.values()) {
            UUID p = op.spec().projectScoped() ? project : null;
            boolean open = op.spec().audience() == Audience.PUBLIC;
            assertThat(decisions.decide(AccessRequest.of(user.id(), op, p)).allowed()).as(op.name()).isEqualTo(open);
            assertThat(decisions.decide(AccessRequest.of(locked.id(), op, p)).allowed()).as(op.name()).isEqualTo(open);
        }
        assertThat(decisions.decide(AccessRequest.of(user.id(), Operation.DASHBOARD_READ)))
                .isEqualTo(new AccessDecision.Deny(DenyReason.ACCOUNT_INACTIVE));
        assertThat(decisions.decide(AccessRequest.of(locked.id(), Operation.DASHBOARD_READ)))
                .isEqualTo(new AccessDecision.Deny(DenyReason.ACCOUNT_LOCKED));
    }

    @Test
    void stateOptInBudgetAndDestructiveAuthorizationAreEachEnforced() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        for (Capability c : Capability.values()) {
            capabilities.grant(admin.id(), user.id(), c, null);
        }
        UUID project = UUID.randomUUID();
        TestPolicies.member(project, user.id(), ProjectRole.OWNER);

        TestPolicies.stateAllows = false;
        assertThat(decide(user, Operation.GIT_COMMIT, project, Set.of())).isEqualTo(DenyReason.STATE_FORBIDS);
        TestPolicies.stateAllows = true;

        TestPolicies.optInCovers = false;
        assertThat(decide(user, Operation.CODE_WRITE, project, Set.of(ContentScope.SOURCE_CODE)))
                .isEqualTo(DenyReason.OPT_IN_MISSING);
        assertThat(decide(user, Operation.GIT_COMMIT, project, Set.of())).isNull();
        TestPolicies.optInCovers = true;

        TestPolicies.budgetExhausted = true;
        assertThat(decide(user, Operation.CODE_WRITE, project, Set.of(ContentScope.SOURCE_CODE)))
                .isEqualTo(DenyReason.BUDGET_EXHAUSTED);
        assertThat(decide(user, Operation.GIT_COMMIT, project, Set.of())).isNull();
        TestPolicies.budgetExhausted = false;

        TestPolicies.destructiveAuthorized = false;
        assertThat(decide(user, Operation.GIT_PUSH_PROTECTED, project, Set.of()))
                .isEqualTo(DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        assertThat(decide(user, Operation.GIT_PUSH_FEATURE, project, Set.of())).isNull();
        TestPolicies.destructiveAuthorized = true;
        assertThat(decide(user, Operation.GIT_PUSH_PROTECTED, project, Set.of())).isNull();

        TestPolicies.member(project, user.id(), ProjectRole.VIEWER);
        assertThat(decide(user, Operation.GIT_COMMIT, project, Set.of())).isEqualTo(DenyReason.PROJECT_ROLE_INSUFFICIENT);
        assertThat(decide(user, Operation.GIT_COMMIT, UUID.randomUUID(), Set.of())).isEqualTo(DenyReason.NOT_A_MEMBER);
    }

    private DenyReason decide(UserSummary user, Operation op, UUID project, Set<ContentScope> scopes) {
        AccessDecision d = decisions.decide(AccessRequest.of(user.id(), op, project).withContent(scopes));
        return d instanceof AccessDecision.Deny deny ? deny.reason() : null;
    }
}
