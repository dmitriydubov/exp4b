package com.example.billing.adapter.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Shared HTTP response helper for idempotent write endpoints.
 */
final class IdempotentResponses {

    private IdempotentResponses() {
    }

    static <T> ResponseEntity<T> writeResult(T body, boolean replayed) {
        HttpStatus status = replayed ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(body);
    }
}
