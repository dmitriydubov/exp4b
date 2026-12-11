package com.example.billing.application;

import com.example.billing.application.PlanChangeEvaluator.EvaluatedPlanChange;
import com.example.billing.domain.Account;
import com.example.billing.domain.PlanChangeRecord;
import com.example.billing.domain.ProrationQuote;
import com.example.billing.domain.Subscription;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quotes, applies idempotently, and lists mid-period subscription plan and seat changes.
 */
public class PlanChangeService {

    private final PlanChangeRepository planChanges;
    private final SubscriptionRepository subscriptions;
    private final AccountService accounts;
    private final PlanChangeEvaluator evaluator;
    private final PlanChangeSettlement settlement;
    private final IdGenerator ids;
    private final Clock clock;

    public PlanChangeService(
            PlanChangeRepository planChanges,
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanChangeCollaborators collaborators
    ) {
        this.planChanges = planChanges;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.evaluator = collaborators.evaluator();
        this.settlement = collaborators.settlement(subscriptions);
        this.ids = collaborators.runtime().ids();
        this.clock = collaborators.runtime().clock();
    }

    public ProrationQuote quote(PlanChangeCommand cmd) {
        ParsedPlanChange input = evaluator.parseQuote(cmd);
        Subscription sub = findSubscription(input.subscriptionId());
        Account account = accounts.getById(sub.accountId());
        return evaluator.evaluate(sub, account, input).quote();
    }

    @Transactional
    public PlanChangeWriteResult apply(PlanChangeCommand cmd) {
        ParsedPlanChange input = evaluator.parseApply(cmd);
        Subscription initial = findSubscription(input.subscriptionId());
        Account account = accounts.lockById(initial.accountId());
        Subscription current = findSubscription(initial.id());
        Optional<PlanChangeRecord> existing = planChanges.findByIdempotencyKey(current.id(), input.idempotencyKey());
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), input);
        }
        EvaluatedPlanChange evaluated = evaluator.evaluate(current, account, input);
        return persistChange(evaluated, input);
    }

    public List<PlanChangeRecord> listBySubscription(String rawSubscriptionId) {
        String subId = InputValidator.requireKey(rawSubscriptionId, "subscriptionId");
        findSubscription(subId);
        return planChanges.findBySubscription(subId);
    }

    private PlanChangeWriteResult persistChange(EvaluatedPlanChange evaluated, ParsedPlanChange input) {
        ProrationQuote quote = evaluated.quote();
        String prorationInvoiceId = quote.netAmount().isPositive() ? ids.nextId() : null;
        PlanChangeRecord candidate = new PlanChangeRecord(
                ids.nextId(), input.idempotencyKey(), quote, prorationInvoiceId, clock.instant());
        if (!planChanges.insertIfAbsent(candidate)) {
            return replayAfterRace(quote.subscriptionId(), input);
        }
        settlement.commitChange(evaluated.context(), candidate, evaluated.effectiveInstant());
        return new PlanChangeWriteResult(candidate, false);
    }

    private PlanChangeWriteResult replayAfterRace(String subscriptionId, ParsedPlanChange input) {
        PlanChangeRecord raced = planChanges.findByIdempotencyKey(subscriptionId, input.idempotencyKey())
                .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", input.idempotencyKey()));
        return verifyReplay(raced, input);
    }

    private Subscription findSubscription(String subscriptionId) {
        return subscriptions.findById(subscriptionId).orElseThrow(() -> BillingException.notFound(subscriptionId));
    }

    private static PlanChangeWriteResult verifyReplay(PlanChangeRecord existing, ParsedPlanChange input) {
        if (!input.matchesReplay(existing.quote())) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new PlanChangeWriteResult(existing, true);
    }
}
