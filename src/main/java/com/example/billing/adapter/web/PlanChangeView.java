package com.example.billing.adapter.web;

public record PlanChangeView(
        String id,
        String subscriptionId,
        String idempotencyKey,
        String fromPlanCode,
        String toPlanCode,
        int fromSeats,
        int toSeats,
        String effectiveDate,
        String periodEnd,
        int totalDays,
        int remainingDays,
        String unusedCredit,
        String proratedCharge,
        String netAmount,
        String creditApplied,
        String creditAdded,
        String amountDue,
        String prorationInvoiceId,
        String appliedAt,
        boolean replayed
) {
}
