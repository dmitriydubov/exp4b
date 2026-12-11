package com.example.billing.application;

import com.example.billing.domain.ProrationCalculator;
import com.example.billing.domain.ProrationQuote;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

record ParsedPlanChange(
        String subscriptionId,
        String idempotencyKey,
        String targetPlanCode,
        int targetSeats,
        Optional<Instant> effectiveAt
) {

    boolean matchesReplay(ProrationQuote saved) {
        LocalDate incomingDate = effectiveAt
                .map(ProrationCalculator::toUtcDate)
                .orElse(saved.effectiveDate());
        return saved.toPlanCode().equals(targetPlanCode)
                && saved.toSeats() == targetSeats
                && saved.effectiveDate().equals(incomingDate);
    }
}
