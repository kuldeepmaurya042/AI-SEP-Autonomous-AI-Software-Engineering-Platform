package com.aisep.approval;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Capabilities;
import com.aisep.access.api.Capability;
import com.aisep.access.api.Operation;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectLifecycle;
import com.aisep.project.api.ProjectState;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
@Tag("BR-20") @Tag("FR-APR-009")
class DestructiveAuthorizationIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("destructive");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired Capabilities capabilities;
    @Autowired AccessDecisions decisions;
    @Autowired ProjectLifecycle lifecycle;
    @Autowired JdbcClient jdbc;

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private AccessDecision.DenyReason reason(UserSummary u, UUID project, String target) {
        AccessDecision d = decisions.decide(AccessRequest.of(u.id(), Operation.GIT_PUSH_PROTECTED, project).withTarget(target));
        return d instanceof AccessDecision.Deny deny ? deny.reason() : null;
    }

    @Test
    void aProtectedPushNeedsAnApprovedUnexpiredSingleUseAuthorizationForThatTarget() {
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        UserSummary dev = newUser(accounts, Role.USER, false, false);
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        capabilities.grant(admin.id(), dev.id(), Capability.DEVELOPER, null);
        TestHttp o = login(owner);
        TestHttp d = login(dev);
        UUID project = UUID.fromString(o.post("/api/v1/projects", Map.of("name", "Pushy", "autonomyMode", "AUTONOMOUS",
                "repositoryMode", "LOCAL")).json().get("id").asString());
        o.post("/api/v1/projects/" + project + "/members", Map.of("userId", dev.id().toString(), "role", "CONTRIBUTOR"));
        for (ProjectState[] step : new ProjectState[][] {{ProjectState.DRAFT, ProjectState.ANALYSIS},
                {ProjectState.ANALYSIS, ProjectState.BASELINE_PENDING}, {ProjectState.BASELINE_PENDING, ProjectState.BASELINED},
                {ProjectState.BASELINED, ProjectState.IN_PROGRESS}}) {
            lifecycle.transition(project, step[0], step[1], null, "test");
        }
        assertThat(reason(dev, project, "main")).isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        assertThat(reason(dev, project, null)).isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);

        assertThat(d.post("/api/v1/projects/" + project + "/destructive-authorizations",
                Map.of("operation", "GIT_COMMIT", "target", "main", "reason", "x")).status()).isEqualTo(400);
        assertThat(d.post("/api/v1/projects/" + project + "/destructive-authorizations",
                Map.of("operation", "GIT_PUSH_PROTECTED", "target", "main")).status()).isEqualTo(400);
        TestHttp.Response requested = d.post("/api/v1/projects/" + project + "/destructive-authorizations",
                Map.of("operation", "GIT_PUSH_PROTECTED", "target", "main", "reason", "Hotfix for release 1.0"));
        assertThat(requested.status()).isEqualTo(201);
        String id = requested.json().get("id").asString();
        assertThat(reason(dev, project, "main")).as("requested only").isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        assertThat(d.post("/api/v1/destructive-authorizations/" + id + "/approve", Map.of()).status())
                .as("a Contributor cannot approve, not even their own").isEqualTo(403);

        TestHttp.Response approved = o.post("/api/v1/destructive-authorizations/" + id + "/approve", Map.of());
        assertThat(approved.json().get("status").asString()).isEqualTo("APPROVED");
        Instant expires = Instant.parse(approved.json().get("expiresAt").asString());
        assertThat(Duration.between(Instant.now(), expires)).isBetween(Duration.ofHours(23), Duration.ofHours(24));
        assertThat(o.post("/api/v1/destructive-authorizations/" + id + "/approve", Map.of()).status()).isEqualTo(409);

        assertThat(reason(dev, project, "main")).isNull();
        assertThat(reason(dev, project, "release/1.0")).as("other target").isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        assertThat(reason(owner, project, "main")).as("other user").isNotNull();

        AccessRequest push = AccessRequest.of(dev.id(), Operation.GIT_PUSH_PROTECTED, project).withTarget("main");
        assertThat(decisions.consumeDestructiveAuthorization(push)).isTrue();
        assertThat(decisions.consumeDestructiveAuthorization(push)).as("single use").isFalse();
        assertThat(reason(dev, project, "main")).isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);

        // Expiry
        String second = d.post("/api/v1/projects/" + project + "/destructive-authorizations",
                Map.of("operation", "GIT_PUSH_PROTECTED", "target", "main", "reason", "Second hotfix")).json().get("id").asString();
        o.post("/api/v1/destructive-authorizations/" + second + "/approve", Map.of());
        assertThat(reason(dev, project, "main")).isNull();
        JdbcClient.create(EmbeddedPostgresSupport.superuser(DATABASE))
                .sql("UPDATE destructive_authorizations SET expires_at = now() - interval '1 second' WHERE id = :id")
                .param("id", UUID.fromString(second)).update();
        assertThat(reason(dev, project, "main")).isEqualTo(AccessDecision.DenyReason.DESTRUCTIVE_AUTHORIZATION_MISSING);
        assertThat(o.get("/api/v1/projects/" + project + "/destructive-authorizations").body()).contains("EXPIRED").contains("USED");

        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE project_id = :p AND event_type LIKE 'DESTRUCTIVE_AUTHORIZATION_%'")
                .param("p", project).query(Long.class).single()).isEqualTo(5);
    }
}
