package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages organization credit balances, idempotent manual grants, and ledger movements.
 */
public class CreditService {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";

    private final CreditEntryRepository entries;
    private final AccountService accounts;
    private final ServiceRuntime runtime;

    public CreditService(CreditEntryRepository entries, AccountService accounts, ServiceRuntime runtime) {
        this.entries = entries;
        this.accounts = accounts;
        this.runtime = runtime;
    }

    @Transactional
    public CreditWriteResult grant(GrantCreditCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        Money amount = ScalarValidator.requireBoundedPositiveMoney(cmd.amount(), "amount");
        String reason = InputValidator.requireText(cmd.reason(), "reason");
        Account account = accounts.lockById(cmd.accountId());
        Optional<CreditEntry> existing = entries.findByIdempotencyKey(account.id(), key);
        if (existing.isPresent()) {
            return verifyGrantReplay(existing.get(), amount, reason);
        }
        return persistGrant(account, key, amount, reason);
    }

    public List<CreditEntry> listByAccount(String rawAccountId) {
        String accountId = accounts.getById(rawAccountId).id();
        return entries.findByAccount(accountId);
    }

    public Money applyToInvoice(String accountId, Money currentBalance, Invoice invoice) {
        Money applied = invoice.creditApplied();
        if (!applied.isPositive()) {
            return currentBalance;
        }
        Money newBalance = currentBalance.subtract(applied);
        Movement movement = new Movement(
                accountId, CreditEntryType.INVOICE_APPLIED, applied, newBalance,
                invoice.id(), "Applied to invoice " + invoice.id());
        recordMovement(movement, "CREDITS_APPLIED", "invoiceId=" + invoice.id());
        return newBalance;
    }

    public void restoreForVoidedInvoice(Account lockedAccount, Invoice voided) {
        Money restored = voided.creditApplied();
        if (!restored.isPositive()) {
            return;
        }
        Money newBalance = lockedAccount.creditBalance().add(restored);
        Movement movement = new Movement(
                lockedAccount.id(), CreditEntryType.INVOICE_VOID_RESTORED, restored, newBalance,
                voided.id(), "Restored from voided invoice " + voided.id());
        recordMovement(movement, "CREDITS_RESTORED", "invoiceId=" + voided.id());
    }

    public void earnFromPlanChange(Account lockedAccount, String planChangeId, String subscriptionId, Money amount) {
        Money newBalance = lockedAccount.creditBalance().add(amount);
        Movement movement = new Movement(
                lockedAccount.id(), CreditEntryType.PLAN_CHANGE_CREDIT, amount, newBalance,
                planChangeId, "Proration credit for subscription " + subscriptionId);
        recordMovement(movement, "CREDITS_EARNED", "planChangeId=" + planChangeId);
    }

    private CreditWriteResult persistGrant(Account account, String key, Money amount, String reason) {
        Money newBalance = computeGrantedBalance(account, amount);
        CreditEntry candidate = new CreditEntry(
                runtime.ids().nextId(), account.id(), CreditEntryType.GRANT,
                amount, newBalance, null, reason, key, runtime.clock().instant());
        if (!entries.insertIfAbsent(candidate)) {
            return replayAfterRace(account.id(), key, amount, reason);
        }
        accounts.saveCreditBalance(account.id(), newBalance);
        String payload = "entryId=" + candidate.id() + ",amount=" + amount + ",balanceAfter=" + newBalance;
        runtime.audit().append(ENTITY_ACCOUNT, account.id(), "CREDITS_GRANTED", payload);
        return new CreditWriteResult(candidate, false);
    }

    private static Money computeGrantedBalance(Account account, Money amount) {
        if (account.status() != AccountStatus.ACTIVE) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
        Money newBalance = account.creditBalance().add(amount);
        if (newBalance.compareTo(Money.MAX_VALUE) > 0) {
            throw BillingException.invalid("amount");
        }
        return newBalance;
    }

    private CreditWriteResult replayAfterRace(String accountId, String key, Money amount, String reason) {
        CreditEntry raced = entries.findByIdempotencyKey(accountId, key)
                .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", key));
        return verifyGrantReplay(raced, amount, reason);
    }

    private static CreditWriteResult verifyGrantReplay(CreditEntry existing, Money amount, String reason) {
        if (!existing.amount().equals(amount) || !existing.reason().equals(reason)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new CreditWriteResult(existing, true);
    }

    private void recordMovement(Movement movement, String eventType, String refPart) {
        CreditEntry entry = new CreditEntry(
                runtime.ids().nextId(), movement.accountId(), movement.type(),
                movement.amount(), movement.balanceAfter(), movement.referenceId(),
                movement.reason(), null, runtime.clock().instant());
        entries.insert(entry);
        accounts.saveCreditBalance(entry.accountId(), entry.balanceAfter());
        String payload = refPart + ",amount=" + entry.amount() + ",balanceAfter=" + entry.balanceAfter();
        runtime.audit().append(ENTITY_ACCOUNT, entry.accountId(), eventType, payload);
    }

    private record Movement(
            String accountId,
            CreditEntryType type,
            Money amount,
            Money balanceAfter,
            String referenceId,
            String reason
    ) {
    }
}
