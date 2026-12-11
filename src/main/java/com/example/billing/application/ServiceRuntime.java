package com.example.billing.application;

import java.time.Clock;

/**
 * Shared transactional runtime dependencies used across application services.
 */
public record ServiceRuntime(
        AuditService audit,
        IdGenerator ids,
        Clock clock
) {
}
