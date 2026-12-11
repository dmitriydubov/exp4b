package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-money")
@Tag("risk-state")
@Tag("risk-time")
class CreditInvoiceDomainTest {

    private static final Plan GROWTH_M = new Plan(
            "GROWTH_M", "Growth", PlanTier.GROWTH, BillingCycle.MONTHLY,
            Money.parse("45.00"), 500L, Money.parse("0.10"), true);

    private static final Plan ZERO_OVERAGE = new Plan(
            "FREE_OVER", "Free Overage", PlanTier.GROWTH, BillingCycle.MONTHLY,
            Money.parse("45.00"), 100L, Money.ZERO, true);

    private static final Subscription SUB = new Subscription(
            "sub-1", "acc-1", "GROWTH_M", 2, SubscriptionStatus.ACTIVE,
            LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1),
            Instant.parse("2027-03-01T00:00:00Z"), 1L);

    @Test
    @DisplayName("AC-14: zero-subtotal overage invoice is immediately PAID with paidAt equal to issuedAt")
    void zeroSubtotalOverageIsImmediatelyPaid() {
        Instant issuedAt = Instant.parse("2027-04-01T00:00:00Z");
        Optional<Invoice> result = InvoiceCalculator.overageInvoice(
                new InvoiceDraft("inv-zero", SUB, issuedAt), ZERO_OVERAGE, 250L, Money.ZERO);

        assertTrue(result.isPresent());
        Invoice invoice = result.get();
        assertEquals(Money.ZERO, invoice.subtotal());
        assertEquals(Money.ZERO, invoice.creditApplied());
        assertEquals(Money.ZERO, invoice.total());
        assertEquals(InvoiceStatus.PAID, invoice.status());
        assertEquals(issuedAt, invoice.paidAt());
    }

    @Test
    @DisplayName("AC-10/AC-11: recurring invoice applies partial or full credit balance")
    void recurringInvoiceAppliesPartialAndFullCredits() {
        Instant issuedAt = Instant.parse("2027-03-01T00:00:00Z");
        InvoiceDraft draft = new InvoiceDraft("inv-1", SUB, issuedAt);

        Invoice partial = InvoiceCalculator.recurringInvoice(draft, GROWTH_M, Money.parse("50.00"));
        assertEquals(Money.parse("90.00"), partial.subtotal());
        assertEquals(Money.parse("50.00"), partial.creditApplied());
        assertEquals(Money.parse("40.00"), partial.total());
        assertEquals(InvoiceStatus.OPEN, partial.status());
        assertNull(partial.paidAt());

        Invoice full = InvoiceCalculator.recurringInvoice(draft, GROWTH_M, Money.parse("100.00"));
        assertEquals(Money.parse("90.00"), full.creditApplied());
        assertEquals(Money.ZERO, full.total());
        assertEquals(InvoiceStatus.PAID, full.status());
        assertEquals(issuedAt, full.paidAt());

        Invoice paid = InvoiceCalculator.markPaid(partial, Instant.parse("2027-03-02T00:00:00Z"));
        assertEquals(Money.parse("50.00"), paid.creditApplied());
        Invoice voided = InvoiceCalculator.markVoid(partial);
        assertEquals(Money.parse("50.00"), voided.creditApplied());
    }

    @Test
    @DisplayName("AC-19/AC-20/AC-34: builds proration invoice with two lines, period [effectiveDate, periodEnd), and effectiveAt issuedAt")
    void buildsProrationInvoiceOpenAndPaid() {
        Plan ent = new Plan("ENTERPRISE_M", "Ent", PlanTier.ENTERPRISE, BillingCycle.MONTHLY,
                Money.parse("120.00"), 2000L, Money.parse("0.05"), true);
        Instant effectiveAt = Instant.parse("2027-03-17T10:00:00Z");

        ProrationQuote partialQuote = ProrationCalculator.calculate(
                SUB, GROWTH_M, ent, new ProrationInput(4, LocalDate.of(2027, 3, 17), Money.parse("50.00")));
        Invoice openProration = InvoiceCalculator.prorationInvoice(
                new InvoiceDraft("inv-pr1", SUB, effectiveAt), partialQuote, GROWTH_M.basePrice(), ent.basePrice());

        assertEquals(InvoiceKind.PRORATION, openProration.kind());
        assertEquals(LocalDate.of(2027, 3, 17), openProration.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), openProration.periodEnd());
        assertEquals(Money.parse("188.71"), openProration.subtotal());
        assertEquals(Money.parse("50.00"), openProration.creditApplied());
        assertEquals(Money.parse("138.71"), openProration.total());
        assertEquals(InvoiceStatus.OPEN, openProration.status());
        assertEquals(effectiveAt, openProration.issuedAt());
        assertNull(openProration.paidAt());
        assertEquals(2, openProration.lines().size());
        assertEquals(InvoiceLineType.PRORATION_CREDIT, openProration.lines().get(0).type());
        assertEquals("Unused time on plan GROWTH_M", openProration.lines().get(0).description());
        assertEquals(15L, openProration.lines().get(0).quantity());
        assertEquals(Money.parse("45.00"), openProration.lines().get(0).unitPrice());
        assertEquals(Money.parse("-43.55"), openProration.lines().get(0).amount());
        assertEquals(InvoiceLineType.PRORATION_CHARGE, openProration.lines().get(1).type());
        assertEquals("Remaining time on plan ENTERPRISE_M", openProration.lines().get(1).description());
        assertEquals(15L, openProration.lines().get(1).quantity());
        assertEquals(Money.parse("120.00"), openProration.lines().get(1).unitPrice());
        assertEquals(Money.parse("232.26"), openProration.lines().get(1).amount());

        ProrationQuote fullQuote = ProrationCalculator.calculate(
                SUB, GROWTH_M, ent, new ProrationInput(4, LocalDate.of(2027, 3, 17), Money.parse("200.00")));
        Invoice paidProration = InvoiceCalculator.prorationInvoice(
                new InvoiceDraft("inv-pr2", SUB, effectiveAt), fullQuote, GROWTH_M.basePrice(), ent.basePrice());
        assertEquals(Money.parse("188.71"), paidProration.creditApplied());
        assertEquals(Money.ZERO, paidProration.total());
        assertEquals(InvoiceStatus.PAID, paidProration.status());
        assertEquals(effectiveAt, paidProration.paidAt());

        assertEquals(Money.parse("10.00"), Money.parse("10.00").min(Money.parse("20.00")));
        assertEquals(Money.parse("10.00"), Money.parse("20.00").min(Money.parse("10.00")));
        assertEquals(Money.parse("10.00"), Money.parse("10.00").min(Money.parse("10.00")));
        assertTrue(Money.ZERO.isZero());
        assertFalse(Money.parse("0.01").isZero());
    }
}
