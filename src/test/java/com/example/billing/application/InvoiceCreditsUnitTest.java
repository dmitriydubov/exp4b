package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-money")
@Tag("risk-state")
@Tag("risk-race")
@Tag("risk-atomicity")
@Tag("risk-time")
class InvoiceCreditsUnitTest {

    @Test
    @DisplayName("AC-10/AC-11/AC-12: applies partial, full, and zero credits to initial subscription invoice")
    void appliesCreditsToInitialInvoice() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));

        Account partialAcc = fx.accountService.create(new CreateAccountCommand("org-p", "Partial"));
        fx.creditService.grant(new GrantCreditCommand(partialAcc.id(), "g1", "50.00", "Seed"));
        SubscriptionCreationResult partial = fx.subscriptionService.create(
                new CreateSubscriptionCommand(partialAcc.id(), "GROWTH_M", 2, "2027-03-01"));
        assertEquals(Money.parse("50.00"), partial.initialInvoice().creditApplied());
        assertEquals(Money.parse("40.00"), partial.initialInvoice().total());
        assertEquals(InvoiceStatus.OPEN, partial.initialInvoice().status());
        assertNull(partial.initialInvoice().paidAt());
        assertEquals(Money.ZERO, fx.accountService.getById(partialAcc.id()).creditBalance());
        List<CreditEntry> partialLedger = fx.creditService.listByAccount(partialAcc.id());
        assertEquals(CreditEntryType.INVOICE_APPLIED, partialLedger.get(1).type());
        assertEquals("Applied to invoice " + partial.initialInvoice().id(), partialLedger.get(1).reason());

        Account fullAcc = fx.accountService.create(new CreateAccountCommand("org-f", "Full"));
        fx.creditService.grant(new GrantCreditCommand(fullAcc.id(), "g1", "100.00", "Seed"));
        SubscriptionCreationResult full = fx.subscriptionService.create(
                new CreateSubscriptionCommand(fullAcc.id(), "GROWTH_M", 2, "2027-03-01"));
        assertEquals(Money.parse("90.00"), full.initialInvoice().creditApplied());
        assertEquals(Money.ZERO, full.initialInvoice().total());
        assertEquals(InvoiceStatus.PAID, full.initialInvoice().status());
        assertEquals(full.initialInvoice().issuedAt(), full.initialInvoice().paidAt());
        assertEquals(Money.parse("10.00"), fx.accountService.getById(fullAcc.id()).creditBalance());
        assertEquals(1, fx.auditService.listByEntity("INVOICE", full.initialInvoice().id()).size());
    }

    @Test
    @DisplayName("AC-13/AC-14: close-period applies credits to overage then renewal and settles zero-price overage as PAID")
    void closePeriodAppliesCreditsInOrderAndHandlesZeroOverage() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        Account acc = fx.accountService.create(new CreateAccountCommand("org-cp", "Close Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(acc.id(), "GROWTH_M", 2, "2027-03-01")).subscription();
        fx.usageService.record(new RecordUsageCommand(sub.id(), "u1", "API", 1250L, "2027-03-15T10:00:00Z"));
        fx.creditService.grant(new GrantCreditCommand(acc.id(), "g1", "100.00", "Promo"));
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));

        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());
        Invoice overage = closed.overageInvoice().orElseThrow();
        Invoice renewal = closed.renewalInvoice();

        assertEquals(Money.parse("25.00"), overage.creditApplied());
        assertEquals(Money.ZERO, overage.total());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals(overage.issuedAt(), overage.paidAt());
        assertEquals(Money.parse("75.00"), renewal.creditApplied());
        assertEquals(Money.parse("15.00"), renewal.total());
        assertEquals(InvoiceStatus.OPEN, renewal.status());
        assertNull(renewal.paidAt());
        assertEquals(Money.ZERO, fx.accountService.getById(acc.id()).creditBalance());

        List<CreditEntry> ledger = fx.creditService.listByAccount(acc.id());
        assertEquals(3, ledger.size());
        assertEquals(Money.parse("25.00"), ledger.get(1).amount());
        assertEquals(Money.parse("75.00"), ledger.get(1).balanceAfter());
        assertEquals(overage.id(), ledger.get(1).referenceId());
        assertEquals(Money.parse("75.00"), ledger.get(2).amount());
        assertEquals(Money.ZERO, ledger.get(2).balanceAfter());
        assertEquals(renewal.id(), ledger.get(2).referenceId());

        fx.planService.create(new CreatePlanCommand("ZERO_OV", "Zero", "GROWTH", "MONTHLY", "45.00", 100L, "0.00"));
        Account zeroAcc = fx.accountService.create(new CreateAccountCommand("org-z", "Zero Org"));
        Subscription zeroSub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(zeroAcc.id(), "ZERO_OV", 1, "2027-03-01")).subscription();
        fx.usageService.record(new RecordUsageCommand(zeroSub.id(), "uz", "API", 150L, "2027-03-10T10:00:00Z"));
        PeriodCloseResult zeroClose = fx.invoiceService.closePeriod(zeroSub.id());
        Invoice zeroOver = zeroClose.overageInvoice().orElseThrow();
        assertEquals(Money.ZERO, zeroOver.subtotal());
        assertEquals(Money.ZERO, zeroOver.creditApplied());
        assertEquals(InvoiceStatus.PAID, zeroOver.status());
        assertEquals(zeroOver.issuedAt(), zeroOver.paidAt());
        assertTrue(fx.creditService.listByAccount(zeroAcc.id()).isEmpty());
    }

    @Test
    @DisplayName("AC-15/AC-16/AC-35: void restores credits from OPEN only, rejects credit-PAID, and handles conditional status races")
    void voidRestoresCreditsAndEnforcesConditionalStatusTransitions() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        Account acc = fx.accountService.create(new CreateAccountCommand("org-v", "Void Org"));
        fx.creditService.grant(new GrantCreditCommand(acc.id(), "g1", "75.00", "Credit"));
        Invoice openWithCredit = fx.subscriptionService.create(
                new CreateSubscriptionCommand(acc.id(), "GROWTH_M", 2, "2027-03-01")).initialInvoice();

        Invoice voided = fx.invoiceService.voidInvoice(openWithCredit.id());
        assertEquals(InvoiceStatus.VOID, voided.status());
        assertEquals(Money.parse("75.00"), fx.accountService.getById(acc.id()).creditBalance());
        List<CreditEntry> ledger = fx.creditService.listByAccount(acc.id());
        assertEquals(CreditEntryType.INVOICE_VOID_RESTORED, ledger.get(2).type());
        assertEquals(Money.parse("75.00"), ledger.get(2).amount());
        assertEquals(openWithCredit.id(), ledger.get(2).referenceId());
        assertEquals("Restored from voided invoice " + openWithCredit.id(), ledger.get(2).reason());
        List<AuditEvent> accEvents = fx.auditService.listByEntity("ACCOUNT", acc.id());
        assertEquals("CREDITS_RESTORED", accEvents.get(accEvents.size() - 1).eventType());
        assertEquals("invoiceId=" + openWithCredit.id() + ",amount=75.00,balanceAfter=75.00",
                accEvents.get(accEvents.size() - 1).payload());

        Account paidAcc = fx.accountService.create(new CreateAccountCommand("org-paid", "Paid Org"));
        fx.creditService.grant(new GrantCreditCommand(paidAcc.id(), "g2", "100.00", "Credit"));
        Invoice creditPaid = fx.subscriptionService.create(
                new CreateSubscriptionCommand(paidAcc.id(), "GROWTH_M", 2, "2027-03-01")).initialInvoice();
        BillingException voidPaid = assertThrows(
                BillingException.class, () -> fx.invoiceService.voidInvoice(creditPaid.id()));
        assertEquals("INVOICE_NOT_OPEN", voidPaid.code());
        assertEquals("PAID", voidPaid.detail());
        assertEquals(Money.parse("10.00"), fx.accountService.getById(paidAcc.id()).creditBalance());

        Account noCredAcc = fx.accountService.create(new CreateAccountCommand("org-nc", "No Cred"));
        Invoice zeroCreditOpen = fx.subscriptionService.create(
                new CreateSubscriptionCommand(noCredAcc.id(), "GROWTH_M", 2, "2027-03-01")).initialInvoice();
        Invoice voidedZero = fx.invoiceService.voidInvoice(zeroCreditOpen.id());
        assertEquals(InvoiceStatus.VOID, voidedZero.status());
        assertEquals(Money.ZERO, fx.accountService.getById(noCredAcc.id()).creditBalance());
        assertTrue(fx.creditService.listByAccount(noCredAcc.id()).isEmpty());
        assertEquals(1, fx.auditService.listByEntity("ACCOUNT", noCredAcc.id()).size());

        Account raceAcc = fx.accountService.create(new CreateAccountCommand("org-race-inv", "Race Inv"));
        fx.creditService.grant(new GrantCreditCommand(raceAcc.id(), "g3", "40.00", "Credit"));
        Invoice inv = fx.subscriptionService.create(
                new CreateSubscriptionCommand(raceAcc.id(), "GROWTH_M", 2, "2027-03-01")).initialInvoice();

        fx.simulateInvoiceStatusRace(InvoiceStatus.PAID);
        BillingException racedVoid = assertThrows(
                BillingException.class, () -> fx.invoiceService.voidInvoice(inv.id()));
        assertEquals("INVOICE_NOT_OPEN", racedVoid.code());
        assertEquals("PAID", racedVoid.detail());
        assertEquals(Money.ZERO, fx.accountService.getById(raceAcc.id()).creditBalance());

        Account racePayAcc = fx.accountService.create(new CreateAccountCommand("org-race-pay", "Race Pay"));
        Invoice inv2 = fx.subscriptionService.create(
                new CreateSubscriptionCommand(racePayAcc.id(), "GROWTH_M", 2, "2027-03-01")).initialInvoice();
        fx.simulateInvoiceStatusRace(InvoiceStatus.VOID);
        BillingException racedPay = assertThrows(
                BillingException.class, () -> fx.invoiceService.pay(inv2.id()));
        assertEquals("INVOICE_NOT_OPEN", racedPay.code());
        assertEquals("VOID", racedPay.detail());
        assertEquals(Money.parse("75.00"), fx.accountService.suspend(acc.id()).creditBalance());
        assertEquals(Money.parse("75.00"), fx.accountService.activate(acc.id()).creditBalance());
        assertEquals("NOT_FOUND", assertThrows(
                BillingException.class, () -> fx.accountService.lockById("missing")).code());
    }
}
