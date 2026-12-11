package com.example.billing.application;

import com.example.billing.domain.CreditEntry;

public record CreditWriteResult(
        CreditEntry entry,
        boolean replayed
) {
}
