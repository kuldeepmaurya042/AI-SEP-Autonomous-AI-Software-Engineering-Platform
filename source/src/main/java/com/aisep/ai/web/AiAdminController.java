package com.aisep.ai.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AgentRole;
import com.aisep.ai.application.AgentDefinitionService;
import com.aisep.ai.application.AiCatalogService;
import com.aisep.ai.application.BudgetService;
import com.aisep.ai.infrastructure.AiProperties;
import com.aisep.ai.infrastructure.JdbcAiStore.BudgetRow;
import com.aisep.ai.infrastructure.JdbcAiStore.DefinitionRow;
import com.aisep.ai.infrastructure.JdbcAiStore.ModelRow;
import com.aisep.ai.infrastructure.JdbcAiStore.PriceRow;
import com.aisep.ai.infrastructure.JdbcAiStore.UsageRow;
import com.aisep.ai.infrastructure.JdbcAiStore.UsageTotal;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.identity.api.CurrentUser;
import com.aisep.identity.api.UserAccounts;
import com.aisep.identity.api.UserSummary;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** AI administration: provider status, models, prices, agent definitions, budgets, usage (SDD 13.2 "Admin: AI"). */
@RestController
class AiAdminController {

    record Status(String provider, boolean configured, String endpointHost, AIProvider.ProviderCapabilities capabilities,
            int requestsPerMinute, int outputTokensPerMinute, int maxRetries) {}

    record ModelRequest(@NotBlank @Size(max = 128) String modelId, @Size(max = 200) @Nullable String displayName,
            @Min(1) @Nullable Integer contextWindow, @Min(1) @Nullable Integer maxOutputTokens, @Nullable Boolean validate) {}

    record ModelUpdate(@Size(max = 200) @Nullable String displayName, @Min(1) @Nullable Integer contextWindow,
            @Min(1) @Nullable Integer maxOutputTokens, boolean active) {}

    record ModelCheckRequest(@NotBlank @Size(max = 128) String modelId) {}

    record PriceRequest(@NotBlank @Size(max = 128) String modelId, @Pattern(regexp = "[A-Z]{3}") @Nullable String currency,
            @NotNull BigDecimal inputPerMtok, @NotNull BigDecimal outputPerMtok, @NotNull BigDecimal cacheWritePerMtok,
            @NotNull BigDecimal cacheReadPerMtok, @Nullable Instant effectiveFrom) {}

    record DefinitionView(String role, String displayName, int activeVersion, @Nullable String modelId, Instant updatedAt) {}

    record VersionView(int versionNo, String systemPrompt, List<String> allowedTools, @Nullable String modelId, int maxSteps,
            int maxOutputTokens, int turnTimeoutSeconds, String notes, @Nullable UUID createdBy, Instant createdAt,
            boolean active) {}

    record VersionRequest(@NotBlank @Size(max = 50_000) String systemPrompt, @NotNull @Size(max = 200) List<@NotBlank String> allowedTools,
            @Nullable @Size(max = 64) String modelId, @Min(1) @Max(500) int maxSteps, @Min(1) @Max(1_000_000) int maxOutputTokens,
            @Min(10) @Max(3600) int turnTimeoutSeconds, @Size(max = 2000) @Nullable String notes, @Nullable Boolean activate) {}

    record ActivateRequest(@Min(1) int version) {}

    record BudgetRequest(@NotNull BigDecimal monthlyLimit, @Min(1) @Max(99) @Nullable Integer warnPercent) {}

    record BudgetView(String scope, UUID subjectId, String subjectName, BigDecimal monthlyLimit, int warnPercent,
            BigDecimal spent, BigDecimal reserved, String period) {}

    record UsageTotalView(String key, String label, long calls, long inputTokens, long outputTokens, long cacheWriteTokens,
            long cacheReadTokens, BigDecimal cost) {}

    private final AiCatalogService catalog;
    private final AgentDefinitionService definitions;
    private final BudgetService budgets;
    private final JdbcAiStore store;
    private final AIProvider provider;
    private final AiProperties properties;
    private final UserAccounts users;
    private final ProjectDirectory projects;
    private final JsonMapper json;

    AiAdminController(AiCatalogService catalog, AgentDefinitionService definitions, BudgetService budgets, JdbcAiStore store,
            AIProvider provider, AiProperties properties, UserAccounts users, ProjectDirectory projects, JsonMapper json) {
        this.catalog = catalog;
        this.definitions = definitions;
        this.budgets = budgets;
        this.store = store;
        this.provider = provider;
        this.properties = properties;
        this.users = users;
        this.projects = projects;
        this.json = json;
    }

    private static UUID actor() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/admin/ai/status")
    @RequiresAccess(Operation.AI_CONFIG)
    Status status() {
        return new Status(provider.name(), provider.configured(), URI.create(properties.baseUrl()).getHost(),
                provider.capabilities(), properties.requestsPerMinute(), properties.outputTokensPerMinute(),
                properties.maxRetries());
    }

    // Models ------------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/ai/models")
    @RequiresAccess(Operation.AI_CONFIG)
    List<ModelRow> models() {
        return catalog.models();
    }

    @PostMapping("/api/v1/admin/ai/models/check")
    @RequiresAccess(Operation.AI_CONFIG)
    AIProvider.ModelCheck check(@Valid @RequestBody ModelCheckRequest body) {
        return catalog.check(body.modelId().trim());
    }

    @PostMapping("/api/v1/admin/ai/models")
    @RequiresAccess(Operation.AI_CONFIG)
    ResponseEntity<ModelRow> approve(@Valid @RequestBody ModelRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(catalog.approve(actor(), body.modelId().trim(),
                body.displayName() == null ? "" : body.displayName(), body.contextWindow(), body.maxOutputTokens(),
                Boolean.TRUE.equals(body.validate())));
    }

    @PutMapping("/api/v1/admin/ai/models/{modelId}")
    @RequiresAccess(Operation.AI_CONFIG)
    ModelRow update(@PathVariable String modelId, @Valid @RequestBody ModelUpdate body) {
        return catalog.update(actor(), modelId, body.displayName() == null ? "" : body.displayName(), body.contextWindow(),
                body.maxOutputTokens(), body.active());
    }

    @PostMapping("/api/v1/admin/ai/models/{modelId}/validate")
    @RequiresAccess(Operation.AI_CONFIG)
    ModelRow validate(@PathVariable String modelId) {
        return catalog.revalidate(actor(), modelId);
    }

    // Prices ------------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/ai/prices")
    @RequiresAccess(Operation.AI_CONFIG)
    List<PriceRow> prices(@RequestParam(required = false) @Nullable String modelId) {
        return catalog.prices(modelId);
    }

    @PostMapping("/api/v1/admin/ai/prices")
    @RequiresAccess(Operation.AI_CONFIG)
    ResponseEntity<PriceRow> addPrice(@Valid @RequestBody PriceRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(catalog.addPrice(actor(), body.modelId(),
                body.currency() == null ? "USD" : body.currency(), body.inputPerMtok(), body.outputPerMtok(),
                body.cacheWritePerMtok(), body.cacheReadPerMtok(), body.effectiveFrom()));
    }

    // Agent definitions -------------------------------------------------------------------------

    private static AgentRole role(String raw) {
        try {
            return AgentRole.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw new Errors.NotFound("The agent role");
        }
    }

    @GetMapping("/api/v1/admin/ai/agents")
    @RequiresAccess(Operation.AI_CONFIG)
    List<DefinitionView> agents() {
        List<DefinitionView> list = new ArrayList<>();
        for (DefinitionRow d : definitions.definitions()) {
            String model = store.version(d.role(), d.activeVersion()).map(JdbcAiStore.VersionRow::modelId).orElse(null);
            list.add(new DefinitionView(d.role(), d.displayName(), d.activeVersion(), model, d.updatedAt()));
        }
        return list;
    }

    @GetMapping("/api/v1/admin/ai/agents/{role}/versions")
    @RequiresAccess(Operation.AI_CONFIG)
    List<VersionView> versions(@PathVariable String role) {
        AgentRole r = role(role);
        int active = store.definition(r.name()).orElseThrow().activeVersion();
        return definitions.versions(r).stream().map(v -> {
            List<String> tools = new ArrayList<>();
            json.readTree(v.allowedToolsJson()).forEach(n -> tools.add(n.asString()));
            return new VersionView(v.versionNo(), v.systemPrompt(), tools, v.modelId(), v.maxSteps(), v.maxOutputTokens(),
                    v.turnTimeoutSeconds(), v.notes(), v.createdBy(), v.createdAt(), v.versionNo() == active);
        }).toList();
    }

    @PostMapping("/api/v1/admin/ai/agents/{role}/versions")
    @RequiresAccess(Operation.AI_CONFIG)
    ResponseEntity<Map<String, Object>> createVersion(@PathVariable String role, @Valid @RequestBody VersionRequest body) {
        JdbcAiStore.VersionRow v = definitions.createVersion(actor(), role(role), new AgentDefinitionService.NewVersion(
                body.systemPrompt(), body.allowedTools(), body.modelId() == null || body.modelId().isBlank() ? null
                        : body.modelId(), body.maxSteps(), body.maxOutputTokens(), body.turnTimeoutSeconds(),
                body.notes() == null ? "" : body.notes()), Boolean.TRUE.equals(body.activate()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("role", v.role(), "versionNo", v.versionNo()));
    }

    @PostMapping("/api/v1/admin/ai/agents/{role}/activate")
    @RequiresAccess(Operation.AI_CONFIG)
    DefinitionRow activate(@PathVariable String role, @Valid @RequestBody ActivateRequest body) {
        return definitions.activate(actor(), role(role), body.version());
    }

    @PostMapping("/api/v1/admin/ai/agents/{role}/rollback")
    @RequiresAccess(Operation.AI_CONFIG)
    DefinitionRow rollback(@PathVariable String role) {
        return definitions.rollback(actor(), role(role));
    }

    // Budgets -----------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/ai/budgets")
    @RequiresAccess(Operation.AI_CONFIG)
    List<BudgetView> budgets() {
        List<BudgetView> list = new ArrayList<>();
        for (BudgetRow b : budgets.budgets()) {
            BudgetService.Status st = budgets.status(b.scope(), b.subjectId());
            list.add(new BudgetView(b.scope(), b.subjectId(), subjectName(b.scope(), b.subjectId()), b.monthlyLimit(),
                    b.warnPercent(), st.spent(), st.reserved(), st.period()));
        }
        return list;
    }

    @PutMapping("/api/v1/admin/ai/budgets/{scope}/{subjectId}")
    @RequiresAccess(Operation.AI_CONFIG)
    BudgetView setBudget(@PathVariable String scope, @PathVariable UUID subjectId, @Valid @RequestBody BudgetRequest body) {
        String name = subjectName(scope, subjectId);
        if (name.isEmpty()) {
            throw new Errors.NotFound(BudgetService.USER.equals(scope) ? "The user" : "The project");
        }
        BudgetRow b = budgets.set(actor(), scope, subjectId, body.monthlyLimit(),
                body.warnPercent() == null ? 80 : body.warnPercent());
        BudgetService.Status st = budgets.status(scope, subjectId);
        return new BudgetView(scope, subjectId, name, b.monthlyLimit(), b.warnPercent(), st.spent(), st.reserved(), st.period());
    }

    @DeleteMapping("/api/v1/admin/ai/budgets/{scope}/{subjectId}")
    @RequiresAccess(Operation.AI_CONFIG)
    ResponseEntity<Void> removeBudget(@PathVariable String scope, @PathVariable UUID subjectId) {
        budgets.remove(actor(), scope, subjectId);
        return ResponseEntity.noContent().build();
    }

    private String subjectName(String scope, UUID id) {
        return switch (scope) {
            case BudgetService.USER -> users.find(id).map(u -> u.displayName() + " (" + u.username() + ")").orElse("");
            case BudgetService.PROJECT -> projects.find(id).map(p -> p.name() + " (" + p.key() + ")").orElse("");
            default -> throw new Errors.BadRequest("SCOPE_INVALID", "Scope is USER or PROJECT.");
        };
    }

    // Usage -------------------------------------------------------------------------------------

    private static Instant day(@Nullable LocalDate d, Instant fallback) {
        return d == null ? fallback : d.atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private static Instant[] range(@Nullable LocalDate from, @Nullable LocalDate to) {
        Instant now = Instant.now();
        LocalDate first = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        Instant f = day(from, first.atStartOfDay().toInstant(ZoneOffset.UTC));
        Instant t = to == null ? now.plusSeconds(1) : to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        if (!f.isBefore(t)) {
            throw new Errors.BadRequest("RANGE_INVALID", "The start date must be before the end date.");
        }
        return new Instant[] {f, t};
    }

    @GetMapping("/api/v1/admin/ai/usage")
    @RequiresAccess(Operation.USAGE_READ)
    List<UsageTotalView> usage(@RequestParam(defaultValue = "model") String groupBy,
            @RequestParam(required = false) @Nullable LocalDate from, @RequestParam(required = false) @Nullable LocalDate to) {
        String column = switch (groupBy) {
            case "user" -> "user_id";
            case "project" -> "project_id";
            case "agent" -> "agent_role";
            case "model" -> "model_id";
            default -> throw new Errors.BadRequest("GROUP_INVALID", "Group by user, project, agent or model.");
        };
        Instant[] r = range(from, to);
        List<UsageTotal> totals = store.totals(column, r[0], r[1]);
        Map<UUID, UserSummary> names = "user_id".equals(column) ? users.findAll(ids(totals)) : Map.of();
        return totals.stream().map(t -> new UsageTotalView(t.key(), label(column, t.key(), names), t.calls(), t.inputTokens(),
                t.outputTokens(), t.cacheWriteTokens(), t.cacheReadTokens(), t.cost())).toList();
    }

    private static Set<UUID> ids(List<UsageTotal> totals) {
        Set<UUID> ids = new HashSet<>();
        totals.forEach(t -> {
            if (!t.key().isEmpty()) {
                ids.add(UUID.fromString(t.key()));
            }
        });
        return ids;
    }

    private String label(String column, String key, Map<UUID, UserSummary> names) {
        if (key.isEmpty()) {
            return "project_id".equals(column) ? "(no project)" : "(none)";
        }
        return switch (column) {
            case "user_id" -> {
                UserSummary u = names.get(UUID.fromString(key));
                yield u == null ? key : u.displayName() + " (" + u.username() + ")";
            }
            case "project_id" -> projects.find(UUID.fromString(key)).map(p -> p.name() + " (" + p.key() + ")").orElse(key);
            default -> key;
        };
    }

    @GetMapping(value = "/api/v1/admin/ai/usage/export", produces = "text/csv")
    @RequiresAccess(Operation.USAGE_READ)
    ResponseEntity<byte[]> export(@RequestParam(required = false) @Nullable LocalDate from,
            @RequestParam(required = false) @Nullable LocalDate to) {
        Instant[] r = range(from, to);
        StringBuilder csv = new StringBuilder("occurred_at,user_id,project_id,job_id,agent,model,input_tokens,output_tokens,"
                + "cache_write_tokens,cache_read_tokens,cost,currency,outcome,provider_request_id\r\n");
        for (UsageRow u : store.usage(r[0], r[1], null, null, 100_000)) {
            csv.append(u.occurredAt()).append(',').append(u.userId()).append(',').append(u.projectId() == null ? "" : u.projectId())
                    .append(',').append(u.jobId() == null ? "" : u.jobId()).append(',').append(u.agentRole()).append(',')
                    .append(cell(u.modelId())).append(',').append(u.inputTokens()).append(',').append(u.outputTokens())
                    .append(',').append(u.cacheWriteTokens()).append(',').append(u.cacheReadTokens()).append(',')
                    .append(u.cost().toPlainString()).append(',').append(u.currency()).append(',').append(u.outcome())
                    .append(',').append(cell(u.providerRequestId() == null ? "" : u.providerRequestId())).append("\r\n");
        }
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ai-usage.csv\"")
                .header("X-Content-Type-Options", "nosniff").body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Quotes a CSV cell and defuses spreadsheet formulas. */
    static String cell(String value) {
        String v = value.isEmpty() || "=+-@".indexOf(value.charAt(0)) < 0 ? value : "'" + value;
        return v.matches("[A-Za-z0-9._:@'-]*") ? v : "\"" + v.replace("\"", "\"\"") + "\"";
    }
}
