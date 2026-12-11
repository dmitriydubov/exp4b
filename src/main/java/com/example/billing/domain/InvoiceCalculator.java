package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Computes recurring, overage, and proration invoices with automatic credit application.
 */
public final class InvoiceCalculator {

    private InvoiceCalculator() {
    }

    public static Invoice recurringInvoice(InvoiceDraft draft, Plan plan) {
        return recurringInvoice(draft, plan, Money.ZERO);
    }

    public static Invoice recurringInvoice(InvoiceDraft draft, Plan plan, Money creditBalance) {
        Subscription subscription = draft.subscription();
        Money amount = plan.basePrice().multiply(subscription.seats());
        InvoiceLine line = new InvoiceLine(
                InvoiceLineType.BASE_FEE,
                "Base fee for plan " + plan.code(),
                subscription.seats(),
                plan.basePrice(),
                amount
        );
        InvoiceSpec spec = new InvoiceSpec(draft, InvoiceKind.RECURRING, subscription.periodStart(), List.of(line));
        return buildInvoice(spec, creditBalance);
    }

    public static Optional<Invoice> overageInvoice(InvoiceDraft draft, Plan plan, long usedUnits) {
        return overageInvoice(draft, plan, usedUnits, Money.ZERO);
    }

    public static Optional<Invoice> overageInvoice(
            InvoiceDraft draft,
            Plan plan,
            long usedUnits,
            Money creditBalance
    ) {
        QuotaSnapshot quota = SubscriptionPolicy.evaluateQuota(draft.subscription(), plan, usedUnits);
        if (quota.overageUnits() == 0L) {
            return Optional.empty();
        }
        InvoiceLine line = new InvoiceLine(
                InvoiceLineType.OVERAGE,
                "Usage overage for plan " + plan.code(),
                quota.overageUnits(),
                plan.overageUnitPrice(),
                quota.estimatedOverage()
        );
        InvoiceSpec spec = new InvoiceSpec(draft, InvoiceKind.OVERAGE, draft.subscription().periodStart(), List.of(line));
        return Optional.of(buildInvoice(spec, creditBalance));
    }

    public static Invoice prorationInvoice(
            InvoiceDraft draft,
            ProrationQuote quote,
            Money fromUnitPrice,
            Money toUnitPrice
    ) {
        InvoiceLine creditLine = new InvoiceLine(
                InvoiceLineType.PRORATION_CREDIT,
                "Unused time on plan " + quote.fromPlanCode(),
                quote.remainingDays(),
                fromUnitPrice,
                Money.ZERO.subtract(quote.unusedCredit())
        );
        InvoiceLine chargeLine = new InvoiceLine(
                InvoiceLineType.PRORATION_CHARGE,
                "Remaining time on plan " + quote.toPlanCode(),
                quote.remainingDays(),
                toUnitPrice,
                quote.proratedCharge()
        );
        InvoiceSpec spec = new InvoiceSpec(
                draft, InvoiceKind.PRORATION, quote.effectiveDate(), List.of(creditLine, chargeLine));
        return buildInvoice(spec, quote.creditApplied());
    }

    public static Invoice markPaid(Invoice invoice, Instant paidAt) {
        return withStatus(invoice, InvoiceStatus.PAID, paidAt);
    }

    public static Invoice markVoid(Invoice invoice) {
        return withStatus(invoice, InvoiceStatus.VOID, null);
    }

    private static Invoice buildInvoice(InvoiceSpec spec, Money availableCredit) {
        Subscription sub = spec.draft().subscription();
        Money subtotal = sumAmounts(spec.lines());
        Money creditApplied = availableCredit.min(subtotal);
        Money total = subtotal.subtract(creditApplied);
        boolean settled = total.isZero();
        InvoiceStatus status = settled ? InvoiceStatus.PAID : InvoiceStatus.OPEN;
        Instant paidAt = settled ? spec.draft().issuedAt() : null;
        return new Invoice(
                spec.draft().id(), sub.id(), sub.accountId(), spec.kind(),
                spec.periodStart(), sub.periodEnd(), List.copyOf(spec.lines()),
                subtotal, creditApplied, total, status, spec.draft().issuedAt(), paidAt
        );
    }

    private static Invoice withStatus(Invoice invoice, InvoiceStatus status, Instant paidAt) {
        return new Invoice(
                invoice.id(), invoice.subscriptionId(), invoice.accountId(), invoice.kind(),
                invoice.periodStart(), invoice.periodEnd(), invoice.lines(),
                invoice.subtotal(), invoice.creditApplied(), invoice.total(),
                status, invoice.issuedAt(), paidAt
        );
    }

    private record InvoiceSpec(InvoiceDraft draft, InvoiceKind kind, LocalDate periodStart, List<InvoiceLine> lines) {
    }

    private static Money sumAmounts(List<InvoiceLine> lines) {
        Money sum = Money.ZERO;
        for (InvoiceLine line : lines) {
            sum = sum.add(line.amount());
        }
        return sum;
    }
}
