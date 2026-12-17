package com.aisep.ai.application;

import com.aisep.access.spi.BudgetPolicy;
import com.aisep.ai.api.AiBudgetThresholdReached;
import com.aisep.ai.api.AiGateway;
import com.aisep.ai.infrastructure.AiProperties;
import com.aisep.ai.infrastructure.JdbcAiStore;
import com.aisep.ai.infrastructure.JdbcAiStore.BudgetRow;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Monthly budgets per user and per project (FR-AIU-003..006, SDD 6.7). Months are calendar months
 * in UTC. A call first reserves its worst-case cost against both budgets; the reservation counts as
 * spend until the call is settled with its actual cost. Without a budget row a subject has no limit.
 */
@Service
public class BudgetService implements BudgetPolicy {

    public static final String USER = "USER";
    public static final String PROJECT = "PROJECT";

    public record Status(String scope, UUID subjectId, @Nullable BigDecimal limit, int warnPercent, BigDecimal spent,
            BigDecimal reserved, String period) {}

    private final JdbcAiStore store;
    private final AiProperties properties;
    private final AuditRecorder audit;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;

    BudgetService(JdbcAiStore store, AiProperties properties, AuditRecorder audit, ApplicationEventPublisher events,
            TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.audit = audit;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    static YearMonth month(Instant at) {
        return YearMonth.from(at.atOffset(ZoneOffset.UTC));
    }

    private static Instant start(YearMonth m) {
        return m.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private static Instant end(YearMonth m) {
        return start(m.plusMonths(1));
    }

    public Status status(String scope, UUID subjectId) {
        Instant now = clock.instant();
        YearMonth m = month(now);
        Optional<BudgetRow> b = store.budget(scope, subjectId);
        return new Status(scope, subjectId, b.map(BudgetRow::monthlyLimit).orElse(null), b.map(BudgetRow::warnPercent).orElse(80),
                store.spent(scope, subjectId, start(m), end(m)), store.reserved(scope, subjectId, now), m.toString());
    }

    private List<String[]> subjects(UUID userId, @Nullable UUID projectId) {
        List<String[]> list = new ArrayList<>();
        list.add(new String[] {USER, userId.toString()});
        if (projectId != null) {
            list.add(new String[] {PROJECT, projectId.toString()});
        }
        return list;
    }

    @Override
    public boolean exhausted(UUID userId, @Nullable UUID projectId) {
        for (String[] s : subjects(userId, projectId)) {
            Status st = status(s[0], UUID.fromString(s[1]));
            if (st.limit() != null && st.spent().add(st.reserved()).compareTo(st.limit()) >= 0) {
                return true;
            }
        }
        return false;
    }

    /** Holds {@code amount} against both budgets or refuses with BUDGET_EXHAUSTED (FR-AIU-004). */
    public UUID reserve(UUID userId, @Nullable UUID projectId, BigDecimal amount) {
        UUID id = tx.execute(status -> {
            Instant now = clock.instant();
            YearMonth m = month(now);
            for (String[] s : subjects(userId, projectId)) {
                UUID subject = UUID.fromString(s[1]);
                store.lockSubject(s[0], subject);
                Optional<BudgetRow> b = store.budget(s[0], subject);
                if (b.isEmpty()) {
                    continue;
                }
                BigDecimal spent = store.spent(s[0], subject, start(m), end(m));
                BigDecimal projected = spent.add(store.reserved(s[0], subject, now)).add(amount);
                if (projected.compareTo(b.get().monthlyLimit()) > 0) {
                    return null;
                }
            }
            UUID r = Ids.newId();
            store.insertReservation(r, userId, projectId, amount, now, now.plus(properties.reservationTtl()));
            return r;
        });
        if (id == null) {
            audit.recordIndependently(AuditEvent.byUser(userId, "AI_BUDGET_DENIED", projectId,
                    Map.of("amount", amount.toPlainString()), AuditEvent.Outcome.DENIED));
            throw new AiGateway.Refused("BUDGET_EXHAUSTED",
                    "The monthly AI budget would be exceeded by this call. An administrator can raise the budget.");
        }
        return id;
    }

    /** Releases the reservation (the usage record now holds the actual cost) and announces thresholds. */
    public void settle(UUID reservationId, UUID userId, @Nullable UUID projectId) {
        tx.executeWithoutResult(status -> {
            store.deleteReservation(reservationId);
            Instant now = clock.instant();
            YearMonth m = month(now);
            for (String[] s : subjects(userId, projectId)) {
                UUID subject = UUID.fromString(s[1]);
                store.budget(s[0], subject).ifPresent(b -> {
                    BigDecimal spent = store.spent(s[0], subject, start(m), end(m));
                    if (b.monthlyLimit().signum() == 0) {
                        return;
                    }
                    BigDecimal percent = spent.multiply(BigDecimal.valueOf(100))
                            .divide(b.monthlyLimit(), 2, java.math.RoundingMode.HALF_UP);
                    int level = percent.compareTo(BigDecimal.valueOf(100)) >= 0 ? 100
                            : percent.compareTo(BigDecimal.valueOf(b.warnPercent())) >= 0 ? b.warnPercent() : 0;
                    if (level > 0 && store.insertAlert(s[0], subject, m.toString(), level, now)) {
                        Map<String, Object> target = new HashMap<>();
                        target.put("scope", s[0]);
                        target.put("subjectId", subject.toString());
                        target.put("period", m.toString());
                        target.put("level", level);
                        target.put("spent", spent.toPlainString());
                        target.put("limit", b.monthlyLimit().toPlainString());
                        audit.record(AuditEvent.bySystem(level == 100 ? "AI_BUDGET_REACHED" : "AI_BUDGET_WARNING",
                                PROJECT.equals(s[0]) ? subject : projectId, target, AuditEvent.Outcome.SUCCESS));
                        events.publishEvent(new AiBudgetThresholdReached(s[0], subject, m.toString(), level, spent,
                                b.monthlyLimit()));
                    }
                });
            }
        });
    }

    public void release(UUID reservationId) {
        tx.executeWithoutResult(status -> store.deleteReservation(reservationId));
    }

    @Scheduled(fixedDelayString = "PT5M")
    void purgeExpired() {
        store.deleteExpiredReservations(clock.instant());
    }

    // Administration -------------------------------------------------------------------------------

    public List<BudgetRow> budgets() {
        return store.budgets();
    }

    @Transactional
    public BudgetRow set(UUID actor, String scope, UUID subjectId, BigDecimal limit, int warnPercent) {
        if (!USER.equals(scope) && !PROJECT.equals(scope)) {
            throw new Errors.BadRequest("SCOPE_INVALID", "Scope is USER or PROJECT.");
        }
        if (limit.signum() < 0 || limit.scale() > 2 || warnPercent < 1 || warnPercent > 99) {
            throw new Errors.BadRequest("BUDGET_INVALID", "The limit is a non-negative amount with 2 decimals; the warning is 1–99%.");
        }
        Optional<BudgetRow> old = store.budget(scope, subjectId);
        BudgetRow row = new BudgetRow(scope, subjectId, limit, warnPercent, actor, clock.instant());
        store.upsertBudget(row);
        Map<String, Object> target = new HashMap<>();
        target.put("scope", scope);
        target.put("subjectId", subjectId.toString());
        target.put("limit", limit.toPlainString());
        target.put("warnPercent", warnPercent);
        target.put("previousLimit", old.map(b -> b.monthlyLimit().toPlainString()).orElse("none"));
        audit.record(AuditEvent.byUser(actor, "AI_BUDGET_SET", PROJECT.equals(scope) ? subjectId : null, target,
                AuditEvent.Outcome.SUCCESS));
        return row;
    }

    @Transactional
    public void remove(UUID actor, String scope, UUID subjectId) {
        if (store.deleteBudget(scope, subjectId) == 0) {
            throw new Errors.NotFound("The budget");
        }
        audit.record(AuditEvent.byUser(actor, "AI_BUDGET_REMOVED", PROJECT.equals(scope) ? subjectId : null,
                Map.of("scope", scope, "subjectId", subjectId.toString()), AuditEvent.Outcome.SUCCESS));
    }
}
