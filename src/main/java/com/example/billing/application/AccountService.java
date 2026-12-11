package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages customer organizations and their billing suspension status.
 */
public class AccountService {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";

    private final AccountRepository accounts;
    private final ServiceRuntime runtime;

    public AccountService(AccountRepository accounts, ServiceRuntime runtime) {
        this.accounts = accounts;
        this.runtime = runtime;
    }

    @Transactional
    public Account create(CreateAccountCommand cmd) {
        String externalRef = InputValidator.requireExternalRef(cmd.externalRef(), "externalRef");
        String name = InputValidator.requireText(cmd.name(), "name");
        Account account = new Account(
                runtime.ids().nextId(), externalRef, name, AccountStatus.ACTIVE,
                runtime.clock().instant(), Money.ZERO);
        if (!accounts.insertIfAbsent(account)) {
            throw BillingException.conflict("DUPLICATE_EXTERNAL_REF", externalRef);
        }
        runtime.audit().append(ENTITY_ACCOUNT, account.id(), "ACCOUNT_CREATED", "externalRef=" + externalRef);
        return account;
    }

    public Account getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "accountId");
        return accounts.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public Account lockById(String rawId) {
        String id = InputValidator.requireKey(rawId, "accountId");
        return accounts.findByIdForUpdate(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public void saveCreditBalance(String accountId, Money creditBalance) {
        accounts.updateCreditBalance(accountId, creditBalance);
    }

    @Transactional
    public Account suspend(String rawId) {
        return transitionStatus(rawId, AccountStatus.SUSPENDED, "ACCOUNT_SUSPENDED");
    }

    @Transactional
    public Account activate(String rawId) {
        return transitionStatus(rawId, AccountStatus.ACTIVE, "ACCOUNT_ACTIVATED");
    }

    private Account transitionStatus(String rawId, AccountStatus target, String eventType) {
        Account current = getById(rawId);
        if (current.status() == target) {
            return current;
        }
        accounts.updateStatus(current.id(), target);
        runtime.audit().append(ENTITY_ACCOUNT, current.id(), eventType, "status=" + target.name());
        return new Account(
                current.id(),
                current.externalRef(),
                current.name(),
                target,
                current.createdAt(),
                current.creditBalance()
        );
    }
}
