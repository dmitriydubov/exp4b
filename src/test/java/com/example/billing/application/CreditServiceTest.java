package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Money;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-replay")
@Tag("risk-state")
@Tag("risk-storage")
@Tag("risk-time")
@Tag("risk-atomicity")
class CreditServiceTest {

    @Test
    @DisplayName("AC-2/AC-3/AC-4/AC-36: grants credits idempotently, replays with historical balanceAfter, and keeps reason out of audit and errors")
    void grantsReplaysConflictsAndProtectsReason() {
        BillingTestFixture fx = new BillingTestFixture();
        Account acc = fx.accountService.create(new CreateAccountCommand("org-1", "Org One"));

        CreditWriteResult grant1 = fx.creditService.grant(
                new GrantCreditCommand(acc.id(), " grant-1 ", "50.00", " SLA compensation "));
        assertFalse(grant1.replayed());
        assertEquals(CreditEntryType.GRANT, grant1.entry().type());
        assertEquals(Money.parse("50.00"), grant1.entry().amount());
        assertEquals(Money.parse("50.00"), grant1.entry().balanceAfter());
        assertNull(grant1.entry().referenceId());
        assertEquals("SLA compensation", grant1.entry().reason());
        assertEquals(fx.clock.instant(), grant1.entry().createdAt());
        assertEquals(Money.parse("50.00"), fx.accountService.getById(acc.id()).creditBalance());
        assertTrue(fx.lockedAccounts().contains(acc.id()));

        List<AuditEvent> events = fx.auditService.listByEntity("ACCOUNT", acc.id());
        AuditEvent grantedAudit = events.get(1);
        assertEquals("CREDITS_GRANTED", grantedAudit.eventType());
        assertEquals("entryId=" + grant1.entry().id() + ",amount=50.00,balanceAfter=50.00", grantedAudit.payload());
        assertFalse(grantedAudit.payload().contains("SLA compensation"));

        fx.creditService.grant(new GrantCreditCommand(acc.id(), "grant-2", "30.00", "Bonus"));
        assertEquals(Money.parse("80.00"), fx.accountService.getById(acc.id()).creditBalance());

        CreditWriteResult replay = fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-1", "50", " SLA compensation "));
        assertTrue(replay.replayed());
        assertEquals(grant1.entry().id(), replay.entry().id());
        assertEquals(Money.parse("50.00"), replay.entry().balanceAfter());
        assertEquals(Money.parse("80.00"), fx.accountService.getById(acc.id()).creditBalance());
        assertEquals(2, fx.creditService.listByAccount(acc.id()).size());
        assertEquals(3, fx.auditService.listByEntity("ACCOUNT", acc.id()).size());

        BillingException amtConflict = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-1", "50.01", "SLA compensation")));
        assertEquals("IDEMPOTENCY_CONFLICT", amtConflict.code());
        assertEquals("grant-1", amtConflict.detail());
        assertFalse(amtConflict.getMessage().contains("SLA compensation"));

        BillingException reasonConflict = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-1", "50.00", "Secret reason text")));
        assertEquals("IDEMPOTENCY_CONFLICT", reasonConflict.code());
        assertEquals("grant-1", reasonConflict.detail());
        assertFalse(reasonConflict.getMessage().contains("Secret reason text"));
        assertEquals(Money.parse("80.00"), fx.accountService.getById(acc.id()).creditBalance());
        assertEquals(2, fx.creditService.listByAccount(acc.id()).size());
    }

    @Test
    @DisplayName("AC-5: suspended account allows replay of existing grant and rejects new grant")
    void suspendedAccountAllowsReplayAndRejectsNewGrant() {
        BillingTestFixture fx = new BillingTestFixture();
        Account acc = fx.accountService.create(new CreateAccountCommand("org-susp", "Susp Org"));
        CreditWriteResult first = fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-1", "50.00", "SLA compensation"));

        fx.accountService.suspend(acc.id());

        CreditWriteResult replay = fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-1", "50.00", "SLA compensation"));
        assertTrue(replay.replayed());
        assertEquals(first.entry().id(), replay.entry().id());

        BillingException suspended = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "grant-3", "10.00", "Private reason")));
        assertEquals("ACCOUNT_SUSPENDED", suspended.code());
        assertEquals(acc.id(), suspended.detail());
        assertFalse(suspended.getMessage().contains("Private reason"));
        assertEquals(Money.parse("50.00"), fx.accountService.getById(acc.id()).creditBalance());
    }

    @Test
    @DisplayName("AC-6/AC-7/AC-9/AC-36: enforces validation order, balance cap, unknown account, and concurrent insert race")
    void enforcesValidationOrderBalanceCapAndInsertRace() {
        BillingTestFixture fx = new BillingTestFixture();
        Account acc = fx.accountService.create(new CreateAccountCommand("org-cap", "Cap Org"));

        BillingException keyFirst = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing", "bad key", "0.00", "   ")));
        assertEquals("idempotencyKey", keyFirst.detail());

        BillingException amountBeforeNotFound = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing", "k-1", "0.00", "   ")));
        assertEquals("amount", amountBeforeNotFound.detail());

        BillingException reasonErr = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing", "k-1", "10.00", "a".repeat(201))));
        assertEquals("reason", reasonErr.detail());
        assertFalse(reasonErr.getMessage().contains("aaaaa"));

        BillingException missingAcc = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing", "k-1", "10.00", "ok")));
        assertEquals("NOT_FOUND", missingAcc.code());
        assertEquals("missing", missingAcc.detail());

        BillingException missingList = assertThrows(BillingException.class,
                () -> fx.creditService.listByAccount("missing"));
        assertEquals("NOT_FOUND", missingList.code());

        fx.creditService.grant(new GrantCreditCommand(acc.id(), "k-max", "999999999999.99", "Max"));
        BillingException overflow = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(acc.id(), "k-over", "0.01", "Overflow")));
        assertEquals("VALIDATION", overflow.code());
        assertEquals("amount", overflow.detail());
        assertEquals(Money.MAX_VALUE, fx.accountService.getById(acc.id()).creditBalance());

        Account raceAcc = fx.accountService.create(new CreateAccountCommand("org-race", "Race Org"));
        CreditEntry winner = new CreditEntry(
                "win-1", raceAcc.id(), CreditEntryType.GRANT, Money.parse("25.00"), Money.parse("25.00"),
                null, "Race reason", "k-race", Instant.parse("2027-03-10T12:00:00Z"));
        fx.creditEntries.simulateInsertRace(winner);
        CreditWriteResult raced = fx.creditService.grant(
                new GrantCreditCommand(raceAcc.id(), "k-race", "25.00", "Race reason"));
        assertTrue(raced.replayed());
        assertEquals("win-1", raced.entry().id());

        fx.creditEntries.simulateInsertRace(null);
        BillingException missingWinner = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(raceAcc.id(), "k-race-2", "25.00", "Race reason")));
        assertEquals("IDEMPOTENCY_CONFLICT", missingWinner.code());
        assertEquals("k-race-2", missingWinner.detail());
    }
}
