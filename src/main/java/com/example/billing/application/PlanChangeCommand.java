package com.example.billing.application;

public record PlanChangeCommand(
        String subscriptionId,
        String idempotencyKey,
        String targetPlanCode,
        Integer targetSeats,
        String effectiveAt
) {
}
