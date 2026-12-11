package com.example.billing.application;

import com.example.billing.domain.PlanChangeRecord;

public record PlanChangeWriteResult(
        PlanChangeRecord record,
        boolean replayed
) {
}
