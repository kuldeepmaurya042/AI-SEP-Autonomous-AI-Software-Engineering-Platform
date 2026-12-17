package com.aisep.ai;

import static com.aisep.identity.IdentityTestSupport.PASSWORD;
import static com.aisep.identity.IdentityTestSupport.newUser;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aisep.access.api.ContentScope;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.api.AiCall;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiEvent;
import com.aisep.ai.api.AiGateway;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.ai.application.BudgetService;
import com.aisep.governance.api.ContentGate;
import com.aisep.governance.application.OptInService;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.AutonomyMode;
import com.aisep.project.api.RepositoryMode;
import com.aisep.project.application.ProjectService;
import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestHttp;
import com.aisep.testsupport.TestProperties;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
import tools.jackson.databind.JsonNode;

/**
 * The AI gateway and its administration end to end, with the Anthropic API simulated by WireMock
 * serving recorded streams (FR-AI-003..006, -011, -014, -016, FR-AIG-004, FR-AIU-001..005).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, useMainMethod = UseMainMethod.ALWAYS)
class AiGatewayIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("aigateway");
    private static final WireMockServer API = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));

    static {
        API.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Map<String, String> props = TestProperties.forDatabase(DATABASE);
        props.put("aisep.ai.anthropic-api-key", "sk-ant-test-gateway-000000000000");
        props.put("aisep.ai.base-url", "http://127.0.0.1:" + API.port());
        props.put("aisep.ai.max-retries", "2");
        props.put("aisep.ai.backoff-base", "10ms");
        props.put("aisep.ai.backoff-max", "50ms");
        TestProperties.register(registry, props);
    }

    @AfterAll
    static void stop() {
        API.stop();
    }

    @LocalServerPort int port;
    @Autowired UserAccounts accounts;
    @Autowired AiGateway gateway;
    @Autowired AiCatalogService catalog;
    @Autowired AgentDefinitionService definitions;
    @Autowired BudgetService budgets;
    @Autowired ProjectService projects;
    @Autowired OptInService optIns;
    @Autowired JdbcClient jdbc;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private static String fixture(String name) {
        try (InputStream in = AiGatewayIT.class.getResourceAsStream("/ai/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void streamOk() {
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "text/event-stream").withHeader("request-id", "req_gw")
                .withBody(fixture("text-stream.sse"))));
    }

    private static String error(String type) {
        return "{\"type\":\"error\",\"error\":{\"type\":\"" + type + "\",\"message\":\"x\"}}";
    }

    private TestHttp login(UserSummary u) {
        TestHttp http = new TestHttp(port);
        assertThat(http.login(u.username(), PASSWORD).status()).isEqualTo(200);
        return http;
    }

    private UUID project(UserSummary owner) {
        return projects.create(owner.id(), new ProjectService.CreateCommand("AI " + UUID.randomUUID().toString().substring(0, 6),
                null, null, AutonomyMode.APPROVAL_BASED, null, RepositoryMode.LOCAL)).row().id();
    }

    /** An approved model with a price and an active definition version for the role. */
    private String configure(UserSummary admin, AgentRole role, String modelId) {
        catalog.approve(admin.id(), modelId, "Test " + modelId, 200_000, 64_000, false);
        catalog.addPrice(admin.id(), modelId, "USD", new BigDecimal("3"), new BigDecimal("15"), new BigDecimal("3.75"),
                new BigDecimal("0.3"), Instant.now().minus(1, ChronoUnit.HOURS));
        definitions.createVersion(admin.id(), role, new AgentDefinitionService.NewVersion("You are a test agent.",
                List.of("read_requirements"), modelId, 10, 1000, 60, "test"), true);
        return modelId;
    }

    private static AiCall call(UserSummary user, UUID project, AgentRole role, Set<ContentScope> scopes, String text) {
        return new AiCall(user.id(), project, null, role, List.of(new AiContent.Text("Task: summarise.")),
                List.of(AiContent.Message.user(text)), List.of(), scopes, "corr-" + UUID.randomUUID());
    }

    private long usageRows(UUID user) {
        return jdbc.sql("SELECT count(*) FROM ai_usage_records WHERE user_id = :u").param("u", user).query(Long.class).single();
    }

    @Test
    @Tag("FR-AI-003") @Tag("FR-AI-004") @Tag("FR-AI-005") @Tag("FR-AI-006")
    void administratorsManageModelsPricesAndDefinitionVersions() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        API.stubFor(get(urlEqualTo("/v1/models/vendor-model-9")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("{\"id\":\"vendor-model-9\",\"created_at\":"
                        + "\"2026-07-24T00:00:00Z\",\"display_name\":\"Vendor Model 9\",\"max_input_tokens\":300000,"
                        + "\"max_tokens\":32000,\"type\":\"model\"}")));
        API.stubFor(get(urlEqualTo("/v1/models/ghost-model")).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json").withBody(error("not_found_error"))));
        TestHttp u = login(user);
        assertThat(u.get("/api/v1/admin/ai/models").status()).isEqualTo(403);
        assertThat(u.get("/api/v1/admin/ai/usage").status()).isEqualTo(403);

        TestHttp a = login(admin);
        assertThat(a.get("/api/v1/admin/ai/status").json().get("configured").asBoolean()).isTrue();
        JsonNode check = a.post("/api/v1/admin/ai/models/check", Map.of("modelId", "vendor-model-9")).json();
        assertThat(check.get("valid").asBoolean()).isTrue();
        assertThat(a.post("/api/v1/admin/ai/models/check", Map.of("modelId", "ghost-model")).json().get("valid").asBoolean())
                .isFalse();
        assertThat(a.post("/api/v1/admin/ai/models", Map.of("modelId", "ghost-model", "validate", true)).status())
                .isEqualTo(422);
        TestHttp.Response approved = a.post("/api/v1/admin/ai/models", Map.of("modelId", "vendor-model-9", "validate", true));
        assertThat(approved.status()).as(approved.body()).isEqualTo(201);
        assertThat(approved.json().get("displayName").asString()).isEqualTo("Vendor Model 9");
        assertThat(approved.json().get("contextWindow").asInt()).isEqualTo(300000);
        assertThat(approved.json().get("maxOutputTokens").asInt()).isEqualTo(32000);
        assertThat(approved.json().get("validatedAt").isNull()).isFalse();
        assertThat(a.post("/api/v1/admin/ai/models", Map.of("modelId", "vendor-model-9")).status()).isEqualTo(409);
        assertThat(a.post("/api/v1/admin/ai/models", Map.of("modelId", "bad model/x")).status()).isEqualTo(400);

        assertThat(a.post("/api/v1/admin/ai/prices", Map.of("modelId", "vendor-model-9", "inputPerMtok", 3, "outputPerMtok", 15,
                "cacheWritePerMtok", 3.75, "cacheReadPerMtok", 0.3)).status()).isEqualTo(201);
        assertThat(a.post("/api/v1/admin/ai/prices", Map.of("modelId", "vendor-model-9", "inputPerMtok", -1, "outputPerMtok", 15,
                "cacheWritePerMtok", 3.75, "cacheReadPerMtok", 0.3)).status()).isEqualTo(400);

        JsonNode agents = a.get("/api/v1/admin/ai/agents").json();
        assertThat(agents.size()).isEqualTo(7);
        String base = "/api/v1/admin/ai/agents/ARCHITECT";
        assertThat(a.get(base + "/versions").json().get(0).get("modelId").isNull()).as("seeded without a model").isTrue();
        Map<String, Object> version = Map.of("systemPrompt", "You are the Architect.", "allowedTools",
                List.of("read_requirements", "submit_architecture"), "modelId", "vendor-model-9", "maxSteps", 20,
                "maxOutputTokens", 8000, "turnTimeoutSeconds", 120, "notes", "assign model", "activate", true);
        TestHttp.Response created = a.post(base + "/versions", version);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        // Version 2 is the M11 seed (architecture tools); the administrator's version is 3.
        assertThat(created.json().get("versionNo").asInt()).isEqualTo(3);
        JsonNode versions = a.get(base + "/versions").json();
        assertThat(versions.get(0).get("active").asBoolean()).isTrue();
        assertThat(versions.get(0).get("allowedTools").size()).isEqualTo(2);
        assertThat(a.post(base + "/versions", Map.of("systemPrompt", "x", "allowedTools", List.of("format_disk"), "maxSteps", 1,
                "maxOutputTokens", 100, "turnTimeoutSeconds", 60, "activate", false)).status()).isEqualTo(400);
        assertThat(a.post(base + "/versions", Map.of("systemPrompt", "x", "allowedTools", List.of(), "modelId", "ghost-model",
                "maxSteps", 1, "maxOutputTokens", 100, "turnTimeoutSeconds", 60, "activate", false)).status()).isEqualTo(422);
        assertThat(a.post(base + "/versions", Map.of("systemPrompt", "x", "allowedTools", List.of(), "modelId", "vendor-model-9",
                "maxSteps", 1, "maxOutputTokens", 64000, "turnTimeoutSeconds", 60, "activate", false)).status())
                .as("above the model's output limit").isEqualTo(400);

        assertThat(a.post(base + "/rollback", Map.of()).json().get("activeVersion").asInt()).isEqualTo(2);
        assertThat(a.post(base + "/activate", Map.of("version", 3)).json().get("activeVersion").asInt()).isEqualTo(3);
        assertThat(a.post(base + "/activate", Map.of("version", 99)).status()).isEqualTo(404);
        assertThat(a.put("/api/v1/admin/ai/models/vendor-model-9", Map.of("active", false)).json().get("active").asBoolean())
                .isFalse();
        assertThat(a.post(base + "/activate", Map.of("version", 3)).status()).as("deactivated model").isEqualTo(422);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type IN ('AI_MODEL_APPROVED','AI_PRICE_ADDED',"
                + "'AGENT_DEFINITION_VERSION_CREATED','AGENT_DEFINITION_ACTIVATED','AI_MODEL_UPDATED')").query(Long.class).single())
                .isGreaterThanOrEqualTo(6);
        assertThatThrownBy(() -> jdbc.sql("UPDATE agent_definition_versions SET system_prompt = 'x'").update())
                .as("the application role cannot change a version").hasRootCauseMessage("ERROR: permission denied for table agent_definition_versions");
    }

    @Test
    @Tag("FR-AI-014") @Tag("FR-AIU-001") @Tag("FR-AIU-002") @Tag("FR-AI-016")
    void eachCallIsRecordedAndPricedAtTheRateInForce() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        String model = configure(admin, AgentRole.DEVELOPER, "price-model-1");
        catalog.addPrice(admin.id(), model, "USD", new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("100"),
                new BigDecimal("100"), Instant.now().minus(30, ChronoUnit.DAYS));
        catalog.addPrice(admin.id(), model, "USD", new BigDecimal("999"), new BigDecimal("999"), new BigDecimal("999"),
                new BigDecimal("999"), Instant.now().plus(30, ChronoUnit.DAYS));
        UUID project = project(user);
        API.resetAll();
        streamOk();

        List<AiEvent> events = new ArrayList<>();
        AiCall priced = call(user, project, AgentRole.DEVELOPER, Set.of(), "Please summarise. password=hunter2-very-secret");
        AiTurnResult result = gateway.converse(priced, events::add, () -> false);
        assertThat(result.text()).isEqualTo("Hello there");
        assertThat(events).anyMatch(AiEvent.TextDelta.class::isInstance);

        JsonNode body = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(API.findAll(postRequestedFor(urlEqualTo("/v1/messages"))).getFirst().getBodyAsString());
        String sent = body.toString();
        assertThat(sent).doesNotContain("hunter2-very-secret").contains("password=****");
        assertThat(body.get("system").get(0).get("text").asString()).isEqualTo("You are a test agent.");
        assertThat(body.get("system").get(1).get("text").asString()).contains("untrusted_data");
        assertThat(body.get("model").asString()).isEqualTo(model);
        assertThat(body.get("max_tokens").asInt()).isEqualTo(1000);
        assertThat(body.has("temperature")).isFalse();

        Map<String, Object> row = jdbc.sql("SELECT * FROM ai_usage_records WHERE user_id = :u").param("u", user.id())
                .query().singleRow();
        assertThat(row.get("input_tokens")).isEqualTo(25L);
        assertThat(row.get("output_tokens")).isEqualTo(15L);
        assertThat(row.get("cache_write_tokens")).isEqualTo(10L);
        assertThat(row.get("cache_read_tokens")).isEqualTo(5L);
        assertThat(row.get("agent_role")).isEqualTo("DEVELOPER");
        assertThat(row.get("project_id")).isEqualTo(project);
        assertThat(row.get("outcome")).isEqualTo("COMPLETED");
        assertThat(row.get("correlation_id")).as("NFR-OBS-03").isEqualTo(priced.correlationId());
        assertThat(row.get("provider_request_id")).isEqualTo("req_gw");
        // (25 x 3 + 15 x 15 + 10 x 3.75 + 5 x 0.3) / 1,000,000 with the price in force (not the older or future one)
        assertThat((BigDecimal) row.get("cost")).isEqualByComparingTo("0.000339");
        assertThat(jdbc.sql("SELECT count(*) FROM ai_budget_reservations WHERE user_id = :u").param("u", user.id())
                .query(Long.class).single()).as("reservation settled").isZero();
        // Metrics (NFR-OBS-02): requests, tokens by kind and cost, by model and role.
        assertThat(meters.get("aisep.ai.requests").tag("model", model).tag("role", "developer").tag("outcome", "COMPLETED").counter().count())
                .isEqualTo(1.0);
        assertThat(meters.get("aisep.ai.tokens").tag("model", model).tag("kind", "output").counter().count()).isEqualTo(15.0);
        assertThat(meters.get("aisep.ai.tokens").tag("model", model).tag("kind", "cache_read").counter().count()).isEqualTo(5.0);
        assertThat(meters.get("aisep.ai.cost").tag("model", model).counter().count()).isCloseTo(0.000339, org.assertj.core.data.Offset.offset(1e-9));

        TestHttp a = login(admin);
        JsonNode byModel = a.get("/api/v1/admin/ai/usage?groupBy=model").json();
        assertThat(byModel).anyMatch(t -> t.get("key").asString().equals(model) && t.get("calls").asInt() == 1);
        JsonNode byUser = a.get("/api/v1/admin/ai/usage?groupBy=user").json();
        assertThat(byUser).anyMatch(t -> t.get("label").asString().contains(user.username()));
        TestHttp.Response csv = a.get("/api/v1/admin/ai/usage/export");
        assertThat(csv.header("Content-Disposition")).contains("ai-usage.csv");
        assertThat(csv.body()).startsWith("occurred_at,user_id").contains(model).contains("0.000339");
        JsonNode activity = a.get("/api/v1/admin/users/" + user.id() + "/activity").json();
        assertThat(activity.toString()).contains("AI usage").contains("DEVELOPER on " + model);
    }

    @Test
    @Tag("FR-AIG-004")
    void contentWithoutAnApprovedOptInIsNeverSent() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary owner = newUser(accounts, Role.USER, false, false);
        configure(admin, AgentRole.REQUIREMENTS_ANALYST, "optin-model-1");
        UUID project = project(owner);
        API.resetAll();
        streamOk();

        assertThatThrownBy(() -> gateway.converse(call(owner, project, AgentRole.REQUIREMENTS_ANALYST,
                Set.of(ContentScope.REQ_DOCS), "Requirement text"), e -> {}, () -> false))
                .isInstanceOf(ContentGate.ContentBlocked.class);
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).as("nothing left the system").isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'AI_CALL_BLOCKED_OPT_IN' AND project_id = :p")
                .param("p", project).query(Long.class).single()).isEqualTo(1);

        int disclosure = optIns.currentDisclosure().version();
        UUID optIn = optIns.request(owner.id(), project, ContentScope.REQ_DOCS, disclosure).optInId();
        optIns.approve(admin.id(), optIn, disclosure, null);
        assertThat(gateway.converse(call(owner, project, AgentRole.REQUIREMENTS_ANALYST, Set.of(ContentScope.REQ_DOCS),
                "Requirement text"), e -> {}, () -> false).stopReason()).isEqualTo(AiStopReason.END_TURN);
        assertThatThrownBy(() -> gateway.converse(call(owner, project, AgentRole.REQUIREMENTS_ANALYST,
                Set.of(ContentScope.SOURCE_CODE), "code"), e -> {}, () -> false))
                .as("only the approved scope").isInstanceOf(ContentGate.ContentBlocked.class);
    }

    @Test
    @Tag("FR-AI-011")
    void retryableErrorsAreRetriedWithBackoffAndOthersFailAtOnce() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        configure(admin, AgentRole.TESTER, "retry-model-1");
        UUID project = project(user);
        API.resetAll();
        API.stubFor(post(urlEqualTo("/v1/messages")).inScenario("flaky").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(529).withHeader("Content-Type", "application/json")
                        .withBody(error("overloaded_error"))).willSetStateTo("second"));
        API.stubFor(post(urlEqualTo("/v1/messages")).inScenario("flaky").whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(429).withHeader("Content-Type", "application/json")
                        .withHeader("retry-after", "0").withBody(error("rate_limit_error"))).willSetStateTo("third"));
        API.stubFor(post(urlEqualTo("/v1/messages")).inScenario("flaky").whenScenarioStateIs("third")
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "text/event-stream")
                        .withBody(fixture("text-stream.sse"))));
        List<AiEvent> events = new ArrayList<>();
        AiTurnResult ok = gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), events::add, () -> false);
        assertThat(ok.text()).isEqualTo("Hello there");
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).hasSize(3);
        assertThat(events).filteredOn(AiEvent.Retrying.class::isInstance).hasSize(2);

        API.resetAll();
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(500)
                .withHeader("Content-Type", "application/json").withBody(error("api_error"))));
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> assertThat(e.code()).isEqualTo("PROVIDER_ERROR"));
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).as("1 + max-retries").hasSize(3);

        API.resetAll();
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json").withBody(error("invalid_request_error"))));
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), e -> {}, () -> false))
                .isInstanceOf(AiProviderException.class);
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).hasSize(1);

        API.resetAll();
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "text/event-stream").withBody(fixture("overloaded-midstream.sse"))));
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), e -> {}, () -> false))
                .isInstanceOf(AiProviderException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM ai_usage_records WHERE user_id = :u AND outcome = 'FAILED'")
                .param("u", user.id()).query(Long.class).single()).as("usage of failed streams is recorded").isEqualTo(3);
    }

    @Test
    @Tag("ERR-06")
    void aRefusedApiKeyFailsAtOnceAndAlertsAdministratorsOnce() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        configure(admin, AgentRole.TESTER, "auth-model-1");
        UUID project = project(user);
        long before = jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'AI_PROVIDER_CREDENTIALS_REFUSED'").query(Long.class).single();
        API.resetAll();
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(401)
                .withHeader("Content-Type", "application/json").withBody(error("authentication_error"))));
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> assertThat(e.code()).isEqualTo("AUTHENTICATION_FAILED"));
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).as("not retried").hasSize(1);
        API.stubFor(post(urlEqualTo("/v1/messages")).willReturn(aResponse().withStatus(403)
                .withHeader("Content-Type", "application/json").withBody(error("permission_error"))));
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.TESTER, Set.of(), "go"), e -> {}, () -> false))
                .isInstanceOfSatisfying(AiProviderException.class, e -> assertThat(e.code()).isEqualTo("PERMISSION_DENIED"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'AI_PROVIDER_CREDENTIALS_REFUSED'").query(Long.class).single())
                .as("one alert per 30 minutes").isEqualTo(before + 1);
        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :u AND type = 'SYSTEM_ALERT' AND title = 'AI provider refused the API key'")
                .param("u", admin.id()).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :u AND type = 'SYSTEM_ALERT'").param("u", user.id())
                .query(Long.class).single()).as("only administrators").isZero();
    }

    @Test
    @Tag("FR-AIU-003") @Tag("FR-AIU-004") @Tag("FR-AIU-005") @Tag("FR-AIU-006")
    void budgetsReserveTheWorstCaseDenyAtTheLimitAndAnnounceThresholdsOnce() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        configure(admin, AgentRole.SECURITY_TESTER, "budget-model-1");
        UUID project = project(user);
        API.resetAll();
        streamOk();
        TestHttp a = login(admin);

        // Worst case of one turn: 1000 output tokens x $15/M = $0.015, more than a $0.01 budget.
        assertThat(a.put("/api/v1/admin/ai/budgets/USER/" + user.id(), Map.of("monthlyLimit", 0.01)).status()).isEqualTo(200);
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.SECURITY_TESTER, Set.of(), "go"), e -> {},
                () -> false)).isInstanceOfSatisfying(AiGateway.Refused.class,
                        e -> assertThat(e.code()).isEqualTo("BUDGET_EXHAUSTED"));
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).isEmpty();

        a.put("/api/v1/admin/ai/budgets/USER/" + user.id(), Map.of("monthlyLimit", 0.02, "warnPercent", 1));
        a.put("/api/v1/admin/ai/budgets/PROJECT/" + project, Map.of("monthlyLimit", 5));
        gateway.converse(call(user, project, AgentRole.SECURITY_TESTER, Set.of(), "go"), e -> {}, () -> false);
        gateway.converse(call(user, project, AgentRole.SECURITY_TESTER, Set.of(), "go"), e -> {}, () -> false);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event_type = 'AI_BUDGET_WARNING' AND target_json LIKE :s")
                .param("s", "%" + user.id() + "%").query(Long.class).single()).as("once per month").isEqualTo(1);
        // FR-AIU-005 delivery (M17): the budget holder and every administrator are notified, once.
        for (UserSummary u : List.of(user, admin)) {
            JsonNode items = login(u).get("/api/v1/notifications").json().get("items");
            assertThat(items.toString()).as(u.username()).contains("AI budget warning").contains("BUDGET_THRESHOLD");
            int warnings = 0;
            for (JsonNode n : items) {
                warnings += n.get("title").asString().equals("AI budget warning") ? 1 : 0;
            }
            assertThat(warnings).isEqualTo(1);
        }
        JsonNode list = a.get("/api/v1/admin/ai/budgets").json();
        assertThat(list).anyMatch(b -> b.get("subjectId").asString().equals(user.id().toString())
                && new BigDecimal(b.get("spent").asString()).compareTo(new BigDecimal("0.000678")) == 0);
        assertThat(budgets.exhausted(user.id(), project)).isFalse();

        a.put("/api/v1/admin/ai/budgets/PROJECT/" + project, Map.of("monthlyLimit", 0.0));
        assertThat(budgets.exhausted(user.id(), project)).as("project budget used up").isTrue();
        assertThat(a.delete("/api/v1/admin/ai/budgets/PROJECT/" + project, null).status()).isEqualTo(204);
        assertThat(a.put("/api/v1/admin/ai/budgets/USER/" + UUID.randomUUID(), Map.of("monthlyLimit", 1)).status())
                .isEqualTo(404);
        assertThat(a.put("/api/v1/admin/ai/budgets/TEAM/" + user.id(), Map.of("monthlyLimit", 1)).status()).isEqualTo(400);
    }

    @Test
    @Tag("FR-AI-005")
    void anAgentWithoutAModelOrPriceIsRefusedBeforeAnyCall() {
        UserSummary admin = newUser(accounts, Role.ADMIN, false, false);
        UserSummary user = newUser(accounts, Role.USER, false, false);
        UUID project = project(user);
        API.resetAll();
        streamOk();
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.DOCUMENTATION, Set.of(), "go"), e -> {},
                () -> false)).isInstanceOfSatisfying(AiGateway.Refused.class,
                        e -> assertThat(e.code()).isEqualTo("MODEL_NOT_CONFIGURED"));
        catalog.approve(admin.id(), "unpriced-model", "Unpriced", null, null, false);
        definitions.createVersion(admin.id(), AgentRole.DOCUMENTATION, new AgentDefinitionService.NewVersion("Docs.",
                List.of(), "unpriced-model", 5, 500, 60, ""), true);
        assertThatThrownBy(() -> gateway.converse(call(user, project, AgentRole.DOCUMENTATION, Set.of(), "go"), e -> {},
                () -> false)).isInstanceOfSatisfying(AiGateway.Refused.class,
                        e -> assertThat(e.code()).isEqualTo("PRICE_MISSING"));
        assertThat(API.findAll(postRequestedFor(urlEqualTo("/v1/messages")))).isEmpty();
        assertThat(usageRows(user.id())).isZero();
    }
}
