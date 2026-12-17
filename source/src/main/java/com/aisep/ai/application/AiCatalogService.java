package com.aisep.ai.application;

import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.ai.infrastructure.JdbcAiStore.ModelRow;
import com.aisep.ai.infrastructure.JdbcAiStore.PriceRow;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The approved model list and the price table (FR-AI-005, -006, FR-AIU-002). */
@Service
public class AiCatalogService {

    private static final Pattern MODEL_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:@-]{0,127}$");

    private final JdbcAiStore store;
    private final AIProvider provider;
    private final AuditRecorder audit;
    private final Clock clock;

    AiCatalogService(JdbcAiStore store, AIProvider provider, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.provider = provider;
        this.audit = audit;
        this.clock = clock;
    }

    public List<ModelRow> models() {
        return store.models();
    }

    public ModelRow model(String modelId) {
        return store.model(modelId).orElseThrow(() -> new Errors.NotFound("The model"));
    }

    /** Asks the provider about a model identifier without approving it. */
    public AIProvider.ModelCheck check(String modelId) {
        requireValidId(modelId);
        if (!provider.configured()) {
            throw new Errors.RuleViolation("AI_NOT_CONFIGURED",
                    "No Anthropic API key is configured, so the model cannot be checked with the provider.");
        }
        try {
            return provider.validateModel(modelId);
        } catch (AiProviderException e) {
            throw new Errors.RuleViolation("PROVIDER_" + e.code(), "The provider could not be asked: " + e.getMessage());
        }
    }

    @Transactional
    public ModelRow approve(UUID actor, String modelId, String displayName, @Nullable Integer contextWindow,
            @Nullable Integer maxOutputTokens, boolean validate) {
        requireValidId(modelId);
        if (store.model(modelId).isPresent()) {
            throw new Errors.Conflict("MODEL_EXISTS", "This model is already in the list.");
        }
        Instant now = clock.instant();
        Instant validatedAt = null;
        String detail = "Not checked with the provider";
        if (validate) {
            AIProvider.ModelCheck c = check(modelId);
            if (!c.valid()) {
                throw new Errors.RuleViolation("MODEL_UNKNOWN", c.detail());
            }
            validatedAt = now;
            detail = c.detail();
            if (contextWindow == null && c.contextWindow() != null && c.contextWindow() > 0) {
                contextWindow = Math.toIntExact(c.contextWindow());
            }
            if (maxOutputTokens == null && c.maxOutputTokens() != null && c.maxOutputTokens() > 0) {
                maxOutputTokens = Math.toIntExact(c.maxOutputTokens());
            }
            if (displayName.isBlank()) {
                displayName = c.displayName();
            }
        }
        ModelRow row = new ModelRow(modelId, displayName.isBlank() ? modelId : displayName.trim(), contextWindow,
                maxOutputTokens, true, validatedAt, detail, actor, now, now);
        store.insertModel(row);
        audit.record(AuditEvent.byUser(actor, "AI_MODEL_APPROVED", null,
                Map.of("modelId", modelId, "validated", validate), AuditEvent.Outcome.SUCCESS));
        return model(modelId);
    }

    @Transactional
    public ModelRow update(UUID actor, String modelId, String displayName, @Nullable Integer contextWindow,
            @Nullable Integer maxOutputTokens, boolean active) {
        ModelRow old = model(modelId);
        store.updateModel(modelId, displayName.isBlank() ? old.displayName() : displayName.trim(), contextWindow,
                maxOutputTokens, active, clock.instant());
        Map<String, Object> target = new HashMap<>();
        target.put("modelId", modelId);
        target.put("active", active);
        target.put("wasActive", old.active());
        audit.record(AuditEvent.byUser(actor, "AI_MODEL_UPDATED", null, target, AuditEvent.Outcome.SUCCESS));
        return model(modelId);
    }

    @Transactional
    public ModelRow revalidate(UUID actor, String modelId) {
        model(modelId);
        AIProvider.ModelCheck c = check(modelId);
        store.setValidation(modelId, c.valid() ? clock.instant() : null, c.detail());
        audit.record(AuditEvent.byUser(actor, "AI_MODEL_VALIDATED", null, Map.of("modelId", modelId, "valid", c.valid()),
                c.valid() ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE));
        return model(modelId);
    }

    private static void requireValidId(String modelId) {
        if (!MODEL_ID.matcher(modelId).matches()) {
            throw new Errors.BadRequest("MODEL_ID_INVALID", "Model identifiers use letters, digits and . _ : @ - only.");
        }
    }

    // Prices ----------------------------------------------------------------------------------------

    public List<PriceRow> prices(@Nullable String modelId) {
        return store.prices(modelId);
    }

    @Transactional
    public PriceRow addPrice(UUID actor, String modelId, String currency, BigDecimal input, BigDecimal output,
            BigDecimal cacheWrite, BigDecimal cacheRead, @Nullable Instant effectiveFrom) {
        model(modelId);
        for (BigDecimal v : List.of(input, output, cacheWrite, cacheRead)) {
            if (v.signum() < 0 || v.scale() > 6) {
                throw new Errors.BadRequest("PRICE_INVALID", "Prices are non-negative with at most 6 decimals.");
            }
        }
        Instant from = effectiveFrom == null ? clock.instant() : effectiveFrom;
        if (store.prices(modelId).stream().anyMatch(p -> p.effectiveFrom().equals(from))) {
            throw new Errors.Conflict("PRICE_EXISTS", "A price with this effective date already exists.");
        }
        PriceRow row = new PriceRow(Ids.newId(), modelId, currency, input, output, cacheWrite, cacheRead, from, actor,
                clock.instant());
        store.insertPrice(row);
        audit.record(AuditEvent.byUser(actor, "AI_PRICE_ADDED", null, Map.of("modelId", modelId, "currency", currency,
                "inputPerMtok", input.toPlainString(), "outputPerMtok", output.toPlainString(),
                "effectiveFrom", from.toString()), AuditEvent.Outcome.SUCCESS));
        return row;
    }
}
