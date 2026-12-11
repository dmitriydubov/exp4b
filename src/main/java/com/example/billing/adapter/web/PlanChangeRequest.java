package com.example.billing.adapter.web;

public record PlanChangeRequest(
        String idempotencyKey,
        String targetPlanCode,
        Integer targetSeats,
        String effectiveAt
) {
}
