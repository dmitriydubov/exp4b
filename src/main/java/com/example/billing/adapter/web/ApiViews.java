package com.example.billing.adapter.web;

import java.util.List;

/**
 * HTTP request and response payload records.
 */
public final class ApiViews {

    private ApiViews() {
    }

    public record ErrorView(String error, String detail) {
    }

    public record PlanRequest(
            String code,
            String name,
            String tier,
            String cycle,
            String basePrice,
            Long includedUnits,
            String overageUnitPrice
    ) {
    }

    public record PlanView(
            String code,
            String name,
            String tier,
            String cycle,
            String basePrice,
            long includedUnits,
            String overageUnitPrice,
            boolean active
    ) {
    }

    public record AccountRequest(String externalRef, String name) {
    }

    public record AccountView(
            String id,
            String externalRef,
            String name,
            String status,
            String createdAt,
            String creditBalance
    ) {
    }

    public record SubscriptionRequest(
            String accountId,
            String planCode,
            Integer seats,
            String startDate
    ) {
    }

    public record SubscriptionView(
            String id,
            String accountId,
            String planCode,
            int seats,
            String status,
            String periodStart,
            String periodEnd,
            String createdAt
    ) {
    }

    public record SubscriptionCreatedView(
            SubscriptionView subscription,
            InvoiceView initialInvoice
    ) {
    }

    public record UsageRequest(
            String idempotencyKey,
            String metric,
            Long units,
            String recordedAt
    ) {
    }

    public record UsageView(
            String id,
            String subscriptionId,
            String idempotencyKey,
            String metric,
            long units,
            String recordedAt,
            boolean replayed
    ) {
    }

    public record QuotaView(
            String subscriptionId,
            String periodStart,
            String periodEnd,
            long includedUnits,
            long usedUnits,
            long remainingUnits,
            long overageUnits,
            String estimatedOverage
    ) {
    }

    public record InvoiceLineView(
            String type,
            String description,
            long quantity,
            String unitPrice,
            String amount
    ) {
    }

    public record InvoiceView(
            String id,
            String subscriptionId,
            String accountId,
            String kind,
            String periodStart,
            String periodEnd,
            List<InvoiceLineView> lines,
            String subtotal,
            String creditApplied,
            String total,
            String status,
            String issuedAt,
            String paidAt
    ) {
    }

    public record PeriodCloseView(
            SubscriptionView subscription,
            InvoiceView renewalInvoice,
            InvoiceView overageInvoice
    ) {
    }

    public record AuditEventView(
            String id,
            String entityType,
            String entityId,
            String eventType,
            String payload,
            String occurredAt
    ) {
    }
}
