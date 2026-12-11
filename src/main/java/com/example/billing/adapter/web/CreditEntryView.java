package com.example.billing.adapter.web;

public record CreditEntryView(
        String id,
        String accountId,
        String type,
        String amount,
        String balanceAfter,
        String referenceId,
        String reason,
        String createdAt,
        boolean replayed
) {
}
