package com.example.billing.adapter.web;

public record GrantCreditRequest(
        String idempotencyKey,
        String amount,
        String reason
) {
}
