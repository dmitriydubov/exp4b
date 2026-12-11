package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Closes billing periods and settles or voids invoices.
 */
public class InvoiceService {

    private static final String ENTITY_INVOICE = "INVOICE";
    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";

    private final InvoiceRepository invoices;
    private final SubscriptionRepository subscriptions;
    private final AccountService accounts;
    private final PlanService plans;
    private final UsageService usage;
    private final CreditService credits;
    private final ServiceRuntime runtime;

    public InvoiceService(
            InvoiceRepository invoices,
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanChangeCollaborators collaborators,
            ServiceRuntime runtime
    ) {
        this.invoices = invoices;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = collaborators.plans();
        this.usage = collaborators.usage();
        this.credits = collaborators.credits();
        this.runtime = runtime;
    }

    @Transactional
    public PeriodCloseResult closePeriod(String rawSubscriptionId) {
        Subscription found = findSubscription(rawSubscriptionId);
        Money balance = accounts.lockById(found.accountId()).creditBalance();
        Subscription current = loadActiveForClose(found.id());
        Plan plan = plans.getByCode(current.planCode());
        Instant now = runtime.clock().instant();
        long used = usage.sumUsedUnits(current.id(), current.periodStart(), current.periodEnd());
        OverageOutcome overage = issueOverageIfAny(
                new InvoiceDraft(runtime.ids().nextId(), current, now), plan, used, balance);
        Subscription advanced = advanceSubscription(current, plan);
        Invoice renewal = issueRenewal(advanced, plan, overage.remainingBalance(), now);
        runtime.audit().append(ENTITY_SUBSCRIPTION, advanced.id(), "PERIOD_CLOSED", "nextPeriodStart=" + advanced.periodStart());
        runtime.audit().append(ENTITY_INVOICE, renewal.id(), "INVOICE_ISSUED", "kind=RECURRING,total=" + renewal.total());
        return new PeriodCloseResult(advanced, renewal, overage.invoice());
    }

    public Invoice getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "invoiceId");
        return invoices.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public List<Invoice> listByAccount(String rawAccountId) {
        String accountId = accounts.getById(rawAccountId).id();
        return invoices.findByAccount(accountId);
    }

    @Transactional
    public Invoice pay(String rawInvoiceId) {
        Invoice current = getById(rawInvoiceId);
        Instant now = runtime.clock().instant();
        if (!invoices.updateStatusIfOpen(current.id(), InvoiceStatus.PAID, now)) {
            throw notOpen(current.id());
        }
        Invoice paid = InvoiceCalculator.markPaid(current, now);
        runtime.audit().append(ENTITY_INVOICE, paid.id(), "INVOICE_PAID", "total=" + paid.total());
        return paid;
    }

    @Transactional
    public Invoice voidInvoice(String rawInvoiceId) {
        Invoice found = getById(rawInvoiceId);
        var account = accounts.lockById(found.accountId());
        if (!invoices.updateStatusIfOpen(found.id(), InvoiceStatus.VOID, null)) {
            throw notOpen(found.id());
        }
        Invoice voided = InvoiceCalculator.markVoid(found);
        credits.restoreForVoidedInvoice(account, voided);
        runtime.audit().append(ENTITY_INVOICE, voided.id(), "INVOICE_VOIDED", "total=" + voided.total());
        return voided;
    }

    private Subscription findSubscription(String rawSubscriptionId) {
        String id = InputValidator.requireKey(rawSubscriptionId, "subscriptionId");
        return subscriptions.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    private Subscription loadActiveForClose(String subscriptionId) {
        Subscription current = findSubscription(subscriptionId);
        if (current.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", current.status().name());
        }
        LocalDate today = SubscriptionPolicy.utcDate(runtime.clock().instant());
        if (today.isBefore(current.periodEnd())) {
            throw BillingException.unprocessable("PERIOD_NOT_ENDED", current.periodEnd().toString());
        }
        return current;
    }

    private Subscription advanceSubscription(Subscription current, Plan plan) {
        Subscription advanced = SubscriptionPolicy.advancePeriod(current, plan.cycle());
        if (!subscriptions.update(advanced, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        return advanced;
    }

    private OverageOutcome issueOverageIfAny(InvoiceDraft draft, Plan plan, long used, Money balance) {
        Optional<Invoice> overage = InvoiceCalculator.overageInvoice(draft, plan, used, balance);
        if (overage.isEmpty()) {
            return new OverageOutcome(Optional.empty(), balance);
        }
        Invoice issued = overage.get();
        invoices.insert(issued);
        Money remaining = credits.applyToInvoice(issued.accountId(), balance, issued);
        runtime.audit().append(ENTITY_INVOICE, issued.id(), "INVOICE_ISSUED", "kind=OVERAGE,total=" + issued.total());
        return new OverageOutcome(overage, remaining);
    }

    private Invoice issueRenewal(Subscription advanced, Plan plan, Money balance, Instant now) {
        Invoice renewal = InvoiceCalculator.recurringInvoice(
                new InvoiceDraft(runtime.ids().nextId(), advanced, now), plan, balance);
        invoices.insert(renewal);
        credits.applyToInvoice(advanced.accountId(), balance, renewal);
        return renewal;
    }

    private BillingException notOpen(String invoiceId) {
        Invoice latest = getById(invoiceId);
        return BillingException.unprocessable("INVOICE_NOT_OPEN", latest.status().name());
    }

    private record OverageOutcome(Optional<Invoice> invoice, Money remainingBalance) {
    }
}
