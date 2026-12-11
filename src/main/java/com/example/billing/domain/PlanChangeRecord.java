package com.example.billing.domain;

import java.time.Instant;

public record PlanChangeRecord(
        String id,
        String idempotencyKey,
        ProrationQuote quote,
        String prorationInvoiceId,
        Instant appliedAt
) {
}
