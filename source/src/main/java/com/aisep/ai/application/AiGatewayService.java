package com.aisep.ai.application;

import com.aisep.ai.api.AIProvider;
import com.aisep.ai.api.AgentDefinitions;
import com.aisep.ai.api.AgentDefinitions.AgentDefinition;
import com.aisep.ai.api.AiCall;
import com.aisep.ai.api.AiContent;
import com.aisep.ai.api.AiEvent;
import com.aisep.ai.api.AiEventListener;
import com.aisep.ai.api.AiGateway;
import com.aisep.ai.api.AiProviderException;
import com.aisep.ai.api.AiRequest;
import com.aisep.ai.api.AiStopReason;
import com.aisep.ai.api.AiTurnResult;
import com.aisep.ai.api.AiUsage;
import com.aisep.ai.api.UntrustedContent;
import com.aisep.ai.infrastructure.AiProperties;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.ai.infrastructure.JdbcAiStore.ModelRow;
import com.aisep.ai.infrastructure.JdbcAiStore.PriceRow;
import com.aisep.ai.infrastructure.OrgRateLimiter;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.governance.api.ContentGate;
import com.aisep.platform.api.SecretMasker;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every model call passes here (SDD 6.3 steps 2 to 5): active definition and approved model, opt-in
 * for every content scope (FR-AIG-004), price in force, secret scrubbing (SDD 6.5), budget
 * reservation (FR-AIU-004), the organisation-wide limiter (FR-AI-012), the provider call with
 * exponential backoff and full jitter for retryable errors (FR-AI-011), and one usage record per
 * call that reported usage (FR-AI-014, FR-AIU-001).
 */
@Service
public class AiGatewayService implements AiGateway {

    private final AIProvider provider;
    private final AgentDefinitions definitions;
    private final JdbcAiStore store;
    private final ContentGate contentGate;
    private final BudgetService budgets;
    private final UsageMeter meter;
    private final OrgRateLimiter limiter;
    private final AiProperties properties;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionTemplate alertTx;
    private volatile java.time.@Nullable Instant lastCredentialAlert;

    /** At most one administrator alert per this interval while the provider keeps refusing the key (ERR-06). */
    static final Duration CREDENTIAL_ALERT_INTERVAL = Duration.ofMinutes(30);

    AiGatewayService(AIProvider provider, AgentDefinitions definitions, JdbcAiStore store, ContentGate contentGate,
            BudgetService budgets, UsageMeter meter, OrgRateLimiter limiter, AiProperties properties, AuditRecorder audit,
            Clock clock, PlatformTransactionManager transactions) {
        this.alertTx = new TransactionTemplate(transactions);
        this.alertTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.provider = provider;
        this.definitions = definitions;
        this.store = store;
        this.contentGate = contentGate;
        this.budgets = budgets;
        this.meter = meter;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public AiTurnResult converse(AiCall call, AiEventListener listener, BooleanSupplier cancelled) {
        AgentDefinition definition = definitions.active(call.agent());
        if (definition.modelId() == null) {
            throw refuse(call, "MODEL_NOT_CONFIGURED", "The " + call.agent() + " agent has no model assigned. An "
                    + "administrator approves a model and activates a definition version that uses it.");
        }
        ModelRow model = store.model(definition.modelId()).filter(ModelRow::active).orElseThrow(() -> refuse(call,
                "MODEL_NOT_APPROVED", "The model " + definition.modelId() + " is not in the approved list or is deactivated."));
        if (!provider.configured()) {
            throw refuse(call, "AI_NOT_CONFIGURED", "No AI provider credentials are configured.");
        }
        if (!call.contentScopes().isEmpty()) {
            if (call.projectId() == null || !contentGate.allows(call.projectId(), call.contentScopes())) {
                audit.recordIndependently(AuditEvent.byUser(call.userId(), "AI_CALL_BLOCKED_OPT_IN", call.projectId(),
                        Map.of("agent", call.agent().name(), "scopes", call.contentScopes().toString()),
                        AuditEvent.Outcome.DENIED));
                throw new ContentGate.ContentBlocked();
            }
        }
        PriceRow price = store.priceAt(model.modelId(), clock.instant()).orElseThrow(() -> refuse(call, "PRICE_MISSING",
                "No price is in force for " + model.modelId() + ", so the cost of the call cannot be recorded."));

        int maxOutput = model.maxOutputTokens() == null ? definition.maxOutputTokens()
                : Math.min(definition.maxOutputTokens(), model.maxOutputTokens());
        AiRequest request = new AiRequest(model.modelId(), system(definition, call), scrub(call.messages()), call.tools(),
                maxOutput, definition.turnTimeout(), call.correlationId());

        BigDecimal estimate = estimate(request, price);
        UUID reservation = budgets.reserve(call.userId(), call.projectId(), estimate);
        try {
            return attempt(call, request, price, listener, cancelled);
        } finally {
            budgets.settle(reservation, call.userId(), call.projectId());
        }
    }

    private AiTurnResult attempt(AiCall call, AiRequest request, PriceRow price, AiEventListener listener,
            BooleanSupplier cancelled) {
        int attempt = 0;
        while (true) {
            attempt++;
            if (!limiter.acquire(cancelled)) {
                return cancelledResult(request);
            }
            try {
                AiTurnResult result = provider.converse(request, listener, cancelled);
                String outcome = result.stopReason() == AiStopReason.CANCELLED ? "CANCELLED" : "COMPLETED";
                meter.record(call, request.modelId(), result.usage(), price, outcome, result.providerRequestId());
                limiter.recordOutput(result.usage().outputTokens());
                return result;
            } catch (AiProviderException e) {
                AiUsage partial = e.partialUsage();
                if (partial != null) {
                    meter.record(call, request.modelId(), partial, price, "FAILED", null);
                    limiter.recordOutput(partial.outputTokens());
                }
                if (!e.retryable() || attempt > properties.maxRetries()) {
                    if ("AUTHENTICATION_FAILED".equals(e.code()) || "PERMISSION_DENIED".equals(e.code())) {
                        alertCredentialsRefused(e);
                    }
                    throw e;
                }
                Duration delay = backoff(attempt, e.retryAfter());
                listener.on(new AiEvent.Retrying(attempt, delay, e.code()));
                if (!sleep(delay, cancelled)) {
                    return cancelledResult(request);
                }
            }
        }
    }

    /**
     * The provider refused the API key or its permissions (401/403): the step fails at once (ERR-06)
     * and administrators are alerted, at most once per {@link #CREDENTIAL_ALERT_INTERVAL}. The alert is
     * committed on its own, whatever happens to the failing step.
     */
    private void alertCredentialsRefused(AiProviderException e) {
        java.time.Instant now = clock.instant();
        java.time.Instant last = lastCredentialAlert;
        if (last != null && last.plus(CREDENTIAL_ALERT_INTERVAL).isAfter(now)) {
            return;
        }
        lastCredentialAlert = now;
        alertTx.executeWithoutResult(status -> audit.record(AuditEvent.bySystem("AI_PROVIDER_CREDENTIALS_REFUSED", null,
                Map.of("provider", provider.name(), "code", e.code(), "httpStatus", e.status()), AuditEvent.Outcome.FAILURE)));
    }

    /** Full-jitter exponential backoff, never shorter than the provider's retry-after. */
    Duration backoff(int attempt, @Nullable Duration retryAfter) {
        long cap = properties.backoffMax().toMillis();
        long exp = Math.min(cap, properties.backoffBase().toMillis() * (1L << Math.min(attempt - 1, 20)));
        long jittered = ThreadLocalRandom.current().nextLong(exp / 2, exp + 1);
        long floor = retryAfter == null ? 0 : retryAfter.toMillis();
        return Duration.ofMillis(Math.max(jittered, floor));
    }

    private static boolean sleep(Duration delay, BooleanSupplier cancelled) {
        long until = System.nanoTime() + delay.toNanos();
        while (System.nanoTime() < until) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            try {
                Thread.sleep(Math.min(250, Math.max(1, (until - System.nanoTime()) / 1_000_000)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelled.getAsBoolean();
    }

    private static AiTurnResult cancelledResult(AiRequest request) {
        return new AiTurnResult(request.modelId(), List.of(), AiStopReason.CANCELLED, AiUsage.ZERO, null);
    }

    /** Role prompt first, then the fixed platform rules, then the caller's trusted blocks (SDD 6.5). */
    private static List<AiContent.Text> system(AgentDefinition definition, AiCall call) {
        List<AiContent.Text> system = new ArrayList<>();
        system.add(new AiContent.Text(definition.systemPrompt()));
        boolean callerBlocks = !call.system().isEmpty();
        system.add(new AiContent.Text(UntrustedContent.PLATFORM_RULES, !callerBlocks));
        for (int i = 0; i < call.system().size(); i++) {
            AiContent.Text t = call.system().get(i);
            system.add(new AiContent.Text(SecretMasker.mask(t.text()), i == call.system().size() - 1 || t.cacheBreakpoint()));
        }
        return system;
    }

    /** Masks credential-like values and the platform's own secrets before anything leaves (SDD 6.5). */
    static List<AiContent.Message> scrub(List<AiContent.Message> messages) {
        List<AiContent.Message> result = new ArrayList<>();
        for (AiContent.Message m : messages) {
            List<AiContent.Block> blocks = new ArrayList<>();
            for (AiContent.Block b : m.blocks()) {
                blocks.add(switch (b) {
                    case AiContent.Text t -> new AiContent.Text(SecretMasker.mask(t.text()), t.cacheBreakpoint());
                    case AiContent.ToolResult r -> new AiContent.ToolResult(r.toolCallId(), SecretMasker.mask(r.content()),
                            r.error());
                    case AiContent.ToolCall c -> c;
                });
            }
            result.add(new AiContent.Message(m.role(), blocks));
        }
        return result;
    }

    /** Worst case: every input character as a fresh token at the higher of input and cache-write price, plus max output. */
    BigDecimal estimate(AiRequest request, PriceRow price) {
        long chars = 0;
        for (AiContent.Text t : request.system()) {
            chars += t.text().length();
        }
        for (AiContent.Message m : request.messages()) {
            for (AiContent.Block b : m.blocks()) {
                chars += switch (b) {
                    case AiContent.Text t -> t.text().length();
                    case AiContent.ToolCall c -> c.inputJson().length() + c.name().length();
                    case AiContent.ToolResult r -> r.content().length();
                };
            }
        }
        for (AiContent.ToolSpec s : request.tools()) {
            chars += s.name().length() + s.description().length() + s.inputSchemaJson().length();
        }
        long inputTokens = chars / Math.max(1, properties.charsPerTokenEstimate()) + 1;
        BigDecimal inputPrice = price.inputPerMtok().max(price.cacheWritePerMtok());
        return inputPrice.multiply(BigDecimal.valueOf(inputTokens))
                .add(price.outputPerMtok().multiply(BigDecimal.valueOf(request.maxOutputTokens())))
                .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.UP);
    }

    private Refused refuse(AiCall call, String code, String message) {
        audit.recordIndependently(AuditEvent.byUser(call.userId(), "AI_CALL_REFUSED", call.projectId(),
                Map.of("agent", call.agent().name(), "code", code), AuditEvent.Outcome.DENIED));
        return new Refused(code, message);
    }
}
