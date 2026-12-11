package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.PlanChangeRecord;
import com.example.billing.domain.ProrationQuote;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import java.time.Instant;

/**
 * Applies subscription updates, proration invoicing, credit movements, and audit events for a plan change.
 */
final class PlanChangeSettlement {

    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";
    private static final String ENTITY_INVOICE = "INVOICE";

    private final SubscriptionRepository subscriptions;
    private final InvoiceRepository invoices;
    private final CreditService credits;
    private final AuditService audit;

    PlanChangeSettlement(
            SubscriptionRepository subscriptions,
            InvoiceRepository invoices,
            CreditService credits,
            AuditService audit
    ) {
        this.subscriptions = subscriptions;
        this.invoices = invoices;
        this.credits = credits;
        this.audit = audit;
    }

    void commitChange(PlanChangeContext ctx, PlanChangeRecord record, Instant effectiveInstant) {
        Subscription current = ctx.subscription();
        Subscription updated = SubscriptionPolicy.withPlanAndSeats(current, ctx.targetPlan().code(), ctx.targetSeats());
        if (!subscriptions.update(updated, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        applyFinancialOutcome(ctx, record, effectiveInstant);
        audit.append(ENTITY_SUBSCRIPTION, current.id(), "SUBSCRIPTION_PLAN_CHANGED", formatPayload(ctx, record.id()));
    }

    private void applyFinancialOutcome(PlanChangeContext ctx, PlanChangeRecord record, Instant effectiveInstant) {
        ProrationQuote quote = record.quote();
        if (quote.netAmount().isPositive()) {
            issueProrationInvoice(ctx, record, effectiveInstant);
            return;
        }
        if (quote.creditAdded().isPositive()) {
            credits.earnFromPlanChange(ctx.account(), record.id(), ctx.subscription().id(), quote.creditAdded());
        }
    }

    private void issueProrationInvoice(PlanChangeContext ctx, PlanChangeRecord record, Instant effectiveInstant) {
        InvoiceDraft draft = new InvoiceDraft(record.prorationInvoiceId(), ctx.subscription(), effectiveInstant);
        Invoice proration = InvoiceCalculator.prorationInvoice(
                draft, record.quote(), ctx.currentPlan().basePrice(), ctx.targetPlan().basePrice());
        invoices.insert(proration);
        credits.applyToInvoice(ctx.account().id(), ctx.account().creditBalance(), proration);
        audit.append(ENTITY_INVOICE, proration.id(), "INVOICE_ISSUED", "kind=PRORATION,total=" + proration.total());
    }

    private static String formatPayload(PlanChangeContext ctx, String changeId) {
        return "planChangeId=" + changeId
                + ",from=" + ctx.currentPlan().code()
                + ",fromSeats=" + ctx.subscription().seats()
                + ",to=" + ctx.targetPlan().code()
                + ",toSeats=" + ctx.targetSeats()
                + ",effectiveDate=" + ctx.effectiveDate();
    }
}
