package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChangeRecord;
import com.example.billing.domain.ProrationQuote;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-replay")
@Tag("risk-state")
@Tag("risk-time")
@Tag("risk-money")
@Tag("risk-order")
@Tag("risk-race")
@Tag("risk-atomicity")
class PlanChangeServiceTest {

    private static Subscription setupPaidSub(BillingTestFixture fx, String planCode, int seats, String credit) {
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("ENTERPRISE_M", "Ent", "ENTERPRISE", "MONTHLY", "120.00", 2000L, "0.05"));
        fx.planService.create(new CreatePlanCommand("PLAN_A", "Plan A", "GROWTH", "MONTHLY", "60.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("PLAN_B", "Plan B", "GROWTH", "MONTHLY", "40.00", 500L, "0.10"));
        Account acc = fx.accountService.create(new CreateAccountCommand("org-pc", "PC Org"));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(acc.id(), planCode, seats, "2027-03-01"));
        fx.invoiceService.pay(created.initialInvoice().id());
        if (credit != null) {
            fx.creditService.grant(new GrantCreditCommand(acc.id(), "seed", credit, "Seed"));
        }
        return created.subscription();
    }

    @Test
    @DisplayName("AC-17/AC-18/AC-34: quotes without mutation and defaults effectiveAt to fixture clock")
    void quotesWithoutMutationAndDefaultsEffectiveAtToClock() {
        BillingTestFixture fx = new BillingTestFixture();
        Subscription sub = setupPaidSub(fx, "GROWTH_M", 2, "50.00");

        ProrationQuote quote = fx.planChangeService.quote(new PlanChangeCommand(
                sub.id(), "ignored-key", "enterprise_m", 4, "2027-03-17T10:00:00Z"));
        assertEquals("GROWTH_M", quote.fromPlanCode());
        assertEquals("ENTERPRISE_M", quote.toPlanCode());
        assertEquals(Money.parse("43.55"), quote.unusedCredit());
        assertEquals(Money.parse("232.26"), quote.proratedCharge());
        assertEquals(Money.parse("188.71"), quote.netAmount());
        assertEquals(Money.parse("50.00"), quote.creditApplied());
        assertEquals(Money.ZERO, quote.creditAdded());
        assertEquals(Money.parse("138.71"), quote.amountDue());
        assertEquals("GROWTH_M", fx.subscriptionService.getById(sub.id()).planCode());
        assertEquals(Money.parse("50.00"), fx.accountService.getById(sub.accountId()).creditBalance());
        assertTrue(fx.planChangeService.listBySubscription(sub.id()).isEmpty());

        ProrationQuote clockQuote = fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, null));
        assertEquals(LocalDate.of(2027, 3, 10), clockQuote.effectiveDate());
        assertEquals(22, clockQuote.remainingDays());

        PlanChangeWriteResult applied = fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-clock", "ENTERPRISE_M", 4, null));
        assertFalse(applied.replayed());
        assertEquals(LocalDate.of(2027, 3, 10), applied.record().quote().effectiveDate());
        assertEquals(22, applied.record().quote().remainingDays());
        Invoice proration = fx.invoiceService.getById(applied.record().prorationInvoiceId());
        assertEquals(Instant.parse("2027-03-10T12:00:00Z"), proration.issuedAt());
        Subscription updated = fx.subscriptionService.getById(sub.id());
        assertEquals(LocalDate.of(2027, 3, 1), updated.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), updated.periodEnd());
    }

    @Test
    @DisplayName("AC-19/AC-20/AC-23: applies upgrade with partial or full credit and verifies idempotent replays")
    void appliesUpgradeWithCreditsAndReplaysIdempotently() {
        BillingTestFixture fx = new BillingTestFixture();
        Subscription sub = setupPaidSub(fx, "GROWTH_M", 2, "50.00");

        PlanChangeWriteResult res = fx.planChangeService.apply(new PlanChangeCommand(
                sub.id(), " chg-1 ", "enterprise_m", 4, "2027-03-17T10:00:00Z"));
        assertFalse(res.replayed());
        assertEquals("chg-1", res.record().idempotencyKey());
        assertEquals(Instant.parse("2027-03-10T12:00:00Z"), res.record().appliedAt());
        assertNotNull(res.record().prorationInvoiceId());

        Invoice proration = fx.invoiceService.getById(res.record().prorationInvoiceId());
        assertEquals(InvoiceKind.PRORATION, proration.kind());
        assertEquals(LocalDate.of(2027, 3, 17), proration.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), proration.periodEnd());
        assertEquals(Money.parse("188.71"), proration.subtotal());
        assertEquals(Money.parse("50.00"), proration.creditApplied());
        assertEquals(Money.parse("138.71"), proration.total());
        assertEquals(InvoiceStatus.OPEN, proration.status());
        assertNull(proration.paidAt());
        assertEquals(Instant.parse("2027-03-17T10:00:00Z"), proration.issuedAt());

        Subscription updated = fx.subscriptionService.getById(sub.id());
        assertEquals("ENTERPRISE_M", updated.planCode());
        assertEquals(4, updated.seats());
        assertEquals(2L, updated.version());
        assertEquals(8000L, fx.usageService.getQuota(sub.id()).includedUnits());
        assertEquals(Money.ZERO, fx.accountService.getById(sub.accountId()).creditBalance());

        List<AuditEvent> subEvents = fx.auditService.listByEntity("SUBSCRIPTION", sub.id());
        AuditEvent changed = subEvents.get(subEvents.size() - 1);
        assertEquals("SUBSCRIPTION_PLAN_CHANGED", changed.eventType());
        assertEquals("planChangeId=" + res.record().id()
                + ",from=GROWTH_M,fromSeats=2,to=ENTERPRISE_M,toSeats=4,effectiveDate=2027-03-17", changed.payload());
        AuditEvent invIssued = fx.auditService.listByEntity("INVOICE", proration.id()).get(0);
        assertEquals("kind=PRORATION,total=138.71", invIssued.payload());

        PlanChangeWriteResult replay1 = fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 4, null));
        assertTrue(replay1.replayed());
        assertEquals(res.record().id(), replay1.record().id());
        PlanChangeWriteResult replay2 = fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-1", "enterprise_m", 4, "2027-03-17T23:59:59Z"));
        assertTrue(replay2.replayed());
        assertEquals(res.record().prorationInvoiceId(), replay2.record().prorationInvoiceId());

        fx.subscriptionService.cancel(sub.id());
        fx.accountService.suspend(sub.accountId());
        assertTrue(fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z")).replayed());
    }

    @Test
    @DisplayName("AC-20/AC-23: full-credit upgrade creates PAID proration invoice and diverging replays return 409")
    void fullCreditUpgradeAndReplayConflicts() {
        BillingTestFixture fx = new BillingTestFixture();
        Subscription sub = setupPaidSub(fx, "GROWTH_M", 2, "200.00");

        PlanChangeWriteResult res = fx.planChangeService.apply(new PlanChangeCommand(
                sub.id(), "chg-full", "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z"));
        assertEquals(Money.parse("188.71"), res.record().quote().creditApplied());
        assertEquals(Money.ZERO, res.record().quote().amountDue());
        Invoice inv = fx.invoiceService.getById(res.record().prorationInvoiceId());
        assertEquals(InvoiceStatus.PAID, inv.status());
        assertEquals(Instant.parse("2027-03-17T10:00:00Z"), inv.issuedAt());
        assertEquals(inv.issuedAt(), inv.paidAt());
        assertEquals(Money.parse("11.29"), fx.accountService.getById(sub.accountId()).creditBalance());
        assertEquals(1, fx.auditService.listByEntity("INVOICE", inv.id()).size());

        BillingException dateConflict = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-full", "ENTERPRISE_M", 4, "2027-03-18T00:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", dateConflict.code());
        assertEquals("chg-full", dateConflict.detail());

        BillingException seatsConflict = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-full", "ENTERPRISE_M", 5, "2027-03-17T10:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", seatsConflict.code());

        BillingException planConflict = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "chg-full", "GROWTH_M", 4, "2027-03-17T10:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", planConflict.code());
    }

    @Test
    @DisplayName("AC-21/AC-22/AC-25: downgrade earns credit, zero-net makes no invoice or ledger entry, and history lists in order")
    void downgradeZeroNetAndHistory() {
        BillingTestFixture fx = new BillingTestFixture();
        Subscription sub = setupPaidSub(fx, "ENTERPRISE_M", 4, null);

        PlanChangeWriteResult down = fx.planChangeService.apply(new PlanChangeCommand(
                sub.id(), "chg-down", "GROWTH_M", 2, "2027-03-17T10:00:00Z"));
        assertEquals(Money.parse("-188.71"), down.record().quote().netAmount());
        assertEquals(Money.parse("188.71"), down.record().quote().creditAdded());
        assertEquals(Money.ZERO, down.record().quote().creditApplied());
        assertEquals(Money.ZERO, down.record().quote().amountDue());
        assertNull(down.record().prorationInvoiceId());
        assertEquals(Money.parse("188.71"), fx.accountService.getById(sub.accountId()).creditBalance());
        CreditEntry earned = fx.creditService.listByAccount(sub.accountId()).get(0);
        assertEquals(CreditEntryType.PLAN_CHANGE_CREDIT, earned.type());
        assertEquals(down.record().id(), earned.referenceId());
        assertEquals("Proration credit for subscription " + sub.id(), earned.reason());
        List<AuditEvent> accEvents = fx.auditService.listByEntity("ACCOUNT", sub.accountId());
        assertEquals("CREDITS_EARNED", accEvents.get(accEvents.size() - 1).eventType());
        assertEquals("planChangeId=" + down.record().id() + ",amount=188.71,balanceAfter=188.71",
                accEvents.get(accEvents.size() - 1).payload());

        PlanChangeWriteResult toPlanA = fx.planChangeService.apply(new PlanChangeCommand(
                sub.id(), "chg-a", "PLAN_A", 2, "2027-03-17T10:00:00Z"));
        assertNotNull(toPlanA.record().prorationInvoiceId());
        int invoicesBefore = fx.invoiceService.listByAccount(sub.accountId()).size();
        int ledgerBefore = fx.creditService.listByAccount(sub.accountId()).size();

        PlanChangeWriteResult neutral = fx.planChangeService.apply(new PlanChangeCommand(
                sub.id(), "chg-zero", "PLAN_B", 3, "2027-03-17T10:00:00Z"));
        assertEquals(Money.ZERO, neutral.record().quote().netAmount());
        assertEquals(Money.ZERO, neutral.record().quote().creditApplied());
        assertEquals(Money.ZERO, neutral.record().quote().creditAdded());
        assertEquals(Money.ZERO, neutral.record().quote().amountDue());
        assertNull(neutral.record().prorationInvoiceId());
        assertEquals(invoicesBefore, fx.invoiceService.listByAccount(sub.accountId()).size());
        assertEquals(ledgerBefore, fx.creditService.listByAccount(sub.accountId()).size());
        assertEquals("PLAN_B", fx.subscriptionService.getById(sub.id()).planCode());
        assertEquals(3, fx.subscriptionService.getById(sub.id()).seats());

        List<PlanChangeRecord> history = fx.planChangeService.listBySubscription(sub.id());
        assertEquals(3, history.size());
        assertEquals("chg-down", history.get(0).idempotencyKey());
        assertEquals("chg-a", history.get(1).idempotencyKey());
        assertEquals("chg-zero", history.get(2).idempotencyKey());
        assertEquals("NOT_FOUND", assertThrows(
                BillingException.class, () -> fx.planChangeService.listBySubscription("missing")).code());
    }

    @Test
    @DisplayName("AC-29/AC-30: handles plan-change insert race and subscription version conflict")
    void handlesInsertRaceAndOptimisticConflict() {
        BillingTestFixture fx = new BillingTestFixture();
        Subscription sub = setupPaidSub(fx, "GROWTH_M", 2, null);

        ProrationQuote quote = fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z"));
        PlanChangeRecord winner = new PlanChangeRecord(
                "pc-win", "k-race", quote, "inv-win", Instant.parse("2027-03-10T12:00:00Z"));
        fx.planChanges.simulateInsertRace(winner);
        PlanChangeWriteResult raced = fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "k-race", "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z"));
        assertTrue(raced.replayed());
        assertEquals("pc-win", raced.record().id());

        fx.planChanges.simulateInsertRace(null);
        BillingException missingWinner = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "k-race-2", "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", missingWinner.code());
        assertEquals("k-race-2", missingWinner.detail());

        fx.setForceSubscriptionUpdateConflict(true);
        BillingException versionErr = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "k-ver", "ENTERPRISE_M", 4, "2027-03-17T10:00:00Z")));
        assertEquals("CONCURRENT_MODIFICATION", versionErr.code());
        assertEquals(sub.id(), versionErr.detail());
    }
}
