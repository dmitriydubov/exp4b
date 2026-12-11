package com.example.billing.domain;

import java.time.Instant;

public record CreditEntry(
        String id,
        String accountId,
        CreditEntryType type,
        Money amount,
        Money balanceAfter,
        String referenceId,
        String reason,
        String idempotencyKey,
        Instant createdAt
) {
}
