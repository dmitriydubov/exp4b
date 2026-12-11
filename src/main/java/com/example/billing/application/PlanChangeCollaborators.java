package com.example.billing.application;

/**
 * Groups secondary collaborators used to assemble {@link PlanChangeService} and {@link InvoiceService}.
 */
public record PlanChangeCollaborators(
        PlanService plans,
        InvoiceRepository invoices,
        UsageService usage,
        CreditService credits,
        ServiceRuntime runtime
) {

    PlanChangeEvaluator evaluator() {
        return new PlanChangeEvaluator(plans, new PlanChangeValidator(invoices, usage), runtime.clock());
    }

    PlanChangeSettlement settlement(SubscriptionRepository subscriptions) {
        return new PlanChangeSettlement(subscriptions, invoices, credits, runtime.audit());
    }
}
