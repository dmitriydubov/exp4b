package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Step-by-step input and business-rule validator for mid-period plan changes.
 */
final class PlanChangeValidator {

    private final InvoiceRepository invoices;
    private final UsageService usage;

    PlanChangeValidator(InvoiceRepository invoices, UsageService usage) {
        this.invoices = invoices;
        this.usage = usage;
    }

    ParsedPlanChange parseQuoteInput(PlanChangeCommand cmd) {
        String targetPlanCode = InputValidator.requireCode(cmd.targetPlanCode(), "targetPlanCode");
        int targetSeats = ScalarValidator.requireSeats(cmd.targetSeats(), "targetSeats");
        Optional<Instant> effectiveAt = ScalarValidator.optionalInstant(cmd.effectiveAt(), "effectiveAt");
        String subscriptionId = InputValidator.requireKey(cmd.subscriptionId(), "subscriptionId");
        return new ParsedPlanChange(subscriptionId, null, targetPlanCode, targetSeats, effectiveAt);
    }

    ParsedPlanChange parseApplyInput(PlanChangeCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        ParsedPlanChange base = parseQuoteInput(cmd);
        return new ParsedPlanChange(
                base.subscriptionId(), key, base.targetPlanCode(), base.targetSeats(), base.effectiveAt());
    }

    void validateEligibility(PlanChangeContext ctx) {
        requireActiveSubscription(ctx.subscription());
        requireActiveAccount(ctx.account());
        requireTargetPlanUsable(ctx.subscription(), ctx.targetPlan());
        requireSameBillingCycle(ctx.currentPlan(), ctx.targetPlan());
        requireEffectiveDifference(ctx.subscription(), ctx.targetPlan(), ctx.targetSeats());
        requireEffectiveDateInPeriod(ctx.subscription(), ctx.effectiveDate());
        requireNoOpenInvoice(ctx.subscription().id());
        requireQuotaNotExceeded(ctx.subscription(), ctx.targetPlan(), ctx.targetSeats());
        requirePeriodCostWithinLimit(ctx.targetPlan(), ctx.targetSeats());
    }

    private static void requireActiveSubscription(Subscription sub) {
        if (sub.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", sub.status().name());
        }
    }

    private static void requireActiveAccount(Account account) {
        if (account.status() != AccountStatus.ACTIVE) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
    }

    private static void requireTargetPlanUsable(Subscription sub, Plan targetPlan) {
        if (!targetPlan.active() && !targetPlan.code().equals(sub.planCode())) {
            throw BillingException.unprocessable("PLAN_INACTIVE", targetPlan.code());
        }
    }

    private static void requireSameBillingCycle(Plan currentPlan, Plan targetPlan) {
        if (currentPlan.cycle() != targetPlan.cycle()) {
            throw BillingException.unprocessable(
                    "CYCLE_CHANGE_NOT_SUPPORTED", currentPlan.cycle().name() + "->" + targetPlan.cycle().name());
        }
    }

    private static void requireEffectiveDifference(Subscription sub, Plan targetPlan, int targetSeats) {
        if (targetPlan.code().equals(sub.planCode()) && targetSeats == sub.seats()) {
            throw BillingException.unprocessable("NO_EFFECTIVE_CHANGE", sub.id());
        }
    }

    private static void requireEffectiveDateInPeriod(Subscription sub, LocalDate effectiveDate) {
        if (effectiveDate.isBefore(sub.periodStart()) || !effectiveDate.isBefore(sub.periodEnd())) {
            throw BillingException.unprocessable("CHANGE_OUTSIDE_PERIOD", effectiveDate.toString());
        }
    }

    private void requireNoOpenInvoice(String subscriptionId) {
        Optional<Invoice> open = invoices.findFirstOpenBySubscription(subscriptionId);
        if (open.isPresent()) {
            throw BillingException.unprocessable("UNPAID_INVOICE_EXISTS", open.get().id());
        }
    }

    private void requireQuotaNotExceeded(Subscription sub, Plan targetPlan, int targetSeats) {
        long usedUnits = usage.sumUsedUnits(sub.id(), sub.periodStart(), sub.periodEnd());
        long newIncluded = Math.multiplyExact(targetPlan.includedUnits(), targetSeats);
        if (usedUnits > newIncluded) {
            throw BillingException.unprocessable("QUOTA_ALREADY_EXCEEDED", Long.toString(usedUnits));
        }
    }

    private static void requirePeriodCostWithinLimit(Plan targetPlan, int targetSeats) {
        Money periodCost = targetPlan.basePrice().multiply(targetSeats);
        if (periodCost.compareTo(Money.MAX_VALUE) > 0) {
            throw BillingException.invalid("targetSeats");
        }
    }
}
