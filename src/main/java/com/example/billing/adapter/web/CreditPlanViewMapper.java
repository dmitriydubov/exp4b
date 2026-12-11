package com.example.billing.adapter.web;

import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChangeRecord;
import com.example.billing.domain.ProrationQuote;
import java.time.temporal.TemporalAccessor;
import java.util.List;

/**
 * Maps credit ledger and mid-period plan change domain objects to HTTP views.
 */
public final class CreditPlanViewMapper {

    private CreditPlanViewMapper() {
    }

    public static CreditEntryView toCreditEntryView(CreditEntry entry, boolean replayed) {
        return new CreditEntryView(
                entry.id(), entry.accountId(), entry.type().name(),
                money(entry.amount()), money(entry.balanceAfter()),
                entry.referenceId(), entry.reason(), iso(entry.createdAt()), replayed);
    }

    public static List<CreditEntryView> toCreditEntryList(List<CreditEntry> entries) {
        return entries.stream().map(entry -> toCreditEntryView(entry, false)).toList();
    }

    public static PlanChangeQuoteView toQuoteView(ProrationQuote quote) {
        return new PlanChangeQuoteView(
                quote.subscriptionId(), quote.fromPlanCode(), quote.toPlanCode(),
                quote.fromSeats(), quote.toSeats(),
                iso(quote.effectiveDate()), iso(quote.periodEnd()),
                quote.totalDays(), quote.remainingDays(),
                money(quote.unusedCredit()), money(quote.proratedCharge()),
                money(quote.netAmount()), money(quote.creditApplied()),
                money(quote.creditAdded()), money(quote.amountDue()));
    }

    public static PlanChangeView toPlanChangeView(PlanChangeRecord record, boolean replayed) {
        PlanChangeQuoteView q = toQuoteView(record.quote());
        String effectiveDate = q.effectiveDate();
        String periodEnd = q.periodEnd();
        String appliedAt = iso(record.appliedAt());
        return new PlanChangeView(
                record.id(), q.subscriptionId(), record.idempotencyKey(),
                q.fromPlanCode(), q.toPlanCode(), q.fromSeats(), q.toSeats(),
                effectiveDate, periodEnd, q.totalDays(), q.remainingDays(),
                q.unusedCredit(), q.proratedCharge(), q.netAmount(),
                q.creditApplied(), q.creditAdded(), q.amountDue(),
                record.prorationInvoiceId(), appliedAt, replayed);
    }

    public static List<PlanChangeView> toPlanChangeList(List<PlanChangeRecord> records) {
        return records.stream().map(record -> toPlanChangeView(record, false)).toList();
    }

    private static String money(Money value) {
        return value.toString();
    }

    private static String iso(TemporalAccessor value) {
        return value.toString();
    }
}
