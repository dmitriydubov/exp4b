package com.example.billing.domain;

import java.time.Instant;

public record Account(
        String id,
        String externalRef,
        String name,
        AccountStatus status,
        Instant createdAt,
        Money creditBalance
) {
}
