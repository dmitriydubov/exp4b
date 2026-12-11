package com.example.billing.domain;

import java.time.LocalDate;

public record ProrationQuote(
        String subscriptionId,
        String fromPlanCode,
        String toPlanCode,
        int fromSeats,
        int toSeats,
        LocalDate effectiveDate,
        LocalDate periodEnd,
        int totalDays,
        int remainingDays,
        Money unusedCredit,
        Money proratedCharge,
        Money netAmount,
        Money creditApplied,
        Money creditAdded,
        Money amountDue
) {
}
