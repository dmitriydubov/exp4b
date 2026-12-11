package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import com.example.billing.domain.UsageRecord;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fast in-memory port implementations for unit-testing application services and web adapters.
 */
public final class BillingTestFixture {

    private Instant now = Instant.parse("2027-03-10T12:00:00Z");
    private final AtomicInteger seq = new AtomicInteger(1);
    private boolean forceSubscriptionUpdateConflict;
    private boolean forceUsageRaceOnInsert;
    private UsageRecord racedUsageToReturn;
    private InvoiceStatus racedInvoiceStatus;
    private final List<String> lockedAccounts = new ArrayList<>();

    private final Map<String, Plan> planMap = new LinkedHashMap<>();
    private final Map<String, Account> accountMap = new LinkedHashMap<>();
    private final Map<String, Subscription> subMap = new LinkedHashMap<>();
    private final Map<String, UsageRecord> usageMap = new LinkedHashMap<>();
    private final Map<String, Invoice> invoiceMap = new LinkedHashMap<>();
    private final List<AuditEvent> eventList = new ArrayList<>();

    public final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    public final IdGenerator ids = () -> "id-" + seq.getAndIncrement();

    public final PlanRepository plans = new PlanRepository() {
        @Override
        public Optional<Plan> findByCode(String code) {
            return Optional.ofNullable(planMap.get(code));
        }

        @Override
        public List<Plan> findAll(boolean activeOnly) {
            return planMap.values().stream()
                    .filter(p -> !activeOnly || p.active())
                    .sorted(Comparator.comparing(Plan::code))
                    .toList();
        }

        @Override
        public boolean insertIfAbsent(Plan plan) {
            return planMap.putIfAbsent(plan.code(), plan) == null;
        }

        @Override
        public void updateActive(String code, boolean active) {
            Plan cur = planMap.get(code);
            if (cur != null) {
                planMap.put(code, new Plan(cur.code(), cur.name(), cur.tier(), cur.cycle(),
                        cur.basePrice(), cur.includedUnits(), cur.overageUnitPrice(), active));
            }
        }
    };

    public final AccountRepository accounts = new AccountRepository() {
        @Override
        public Optional<Account> findById(String id) {
            return Optional.ofNullable(accountMap.get(id));
        }

        @Override
        public Optional<Account> findByIdForUpdate(String id) {
            lockedAccounts.add(id);
            return Optional.ofNullable(accountMap.get(id));
        }

        @Override
        public boolean insertIfAbsent(Account account) {
            boolean refTaken = accountMap.values().stream()
                    .anyMatch(a -> a.externalRef().equals(account.externalRef()));
            if (refTaken || accountMap.containsKey(account.id())) {
                return false;
            }
            accountMap.put(account.id(), account);
            return true;
        }

        @Override
        public void updateStatus(String id, AccountStatus status) {
            Account cur = accountMap.get(id);
            if (cur != null) {
                accountMap.put(id, new Account(
                        cur.id(), cur.externalRef(), cur.name(), status, cur.createdAt(), cur.creditBalance()));
            }
        }

        @Override
        public void updateCreditBalance(String id, Money creditBalance) {
            Account cur = accountMap.get(id);
            if (cur != null) {
                accountMap.put(id, new Account(
                        cur.id(), cur.externalRef(), cur.name(), cur.status(), cur.createdAt(), creditBalance));
            }
        }
    };

    public final SubscriptionRepository subscriptions = new SubscriptionRepository() {
        @Override
        public Optional<Subscription> findById(String id) {
            return Optional.ofNullable(subMap.get(id));
        }

        @Override
        public boolean existsNonCanceledByAccount(String accountId) {
            return subMap.values().stream()
                    .anyMatch(s -> s.accountId().equals(accountId) && s.status() != SubscriptionStatus.CANCELED);
        }

        @Override
        public void insert(Subscription subscription) {
            subMap.put(subscription.id(), subscription);
        }

        @Override
        public boolean update(Subscription subscription, long expectedVersion) {
            if (forceSubscriptionUpdateConflict) {
                return false;
            }
            Subscription cur = subMap.get(subscription.id());
            if (cur == null || cur.version() != expectedVersion) {
                return false;
            }
            subMap.put(subscription.id(), subscription);
            return true;
        }
    };

    public final UsageRepository usage = new UsageRepository() {
        @Override
        public Optional<UsageRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
            return Optional.ofNullable(usageMap.get(subscriptionId + "::" + idempotencyKey));
        }

        @Override
        public boolean insertIfAbsent(UsageRecord record) {
            String composite = record.subscriptionId() + "::" + record.idempotencyKey();
            if (forceUsageRaceOnInsert) {
                if (racedUsageToReturn != null) {
                    usageMap.put(composite, racedUsageToReturn);
                }
                return false;
            }
            return usageMap.putIfAbsent(composite, record) == null;
        }

        @Override
        public long sumUnitsInPeriod(String subscriptionId, Instant startInclusive, Instant endExclusive) {
            return usageMap.values().stream()
                    .filter(u -> u.subscriptionId().equals(subscriptionId))
                    .filter(u -> !u.recordedAt().isBefore(startInclusive) && u.recordedAt().isBefore(endExclusive))
                    .mapToLong(UsageRecord::units)
                    .sum();
        }

        @Override
        public List<UsageRecord> findBySubscription(String subscriptionId) {
            return usageMap.values().stream()
                    .filter(u -> u.subscriptionId().equals(subscriptionId))
                    .sorted(Comparator.comparing(UsageRecord::recordedAt).thenComparing(UsageRecord::id))
                    .toList();
        }
    };

    public final InvoiceRepository invoices = new InvoiceRepository() {
        @Override
        public Optional<Invoice> findById(String id) {
            return Optional.ofNullable(invoiceMap.get(id));
        }

        @Override
        public List<Invoice> findByAccount(String accountId) {
            return invoiceMap.values().stream()
                    .filter(i -> i.accountId().equals(accountId))
                    .toList();
        }

        @Override
        public List<Invoice> findBySubscription(String subscriptionId) {
            return invoiceMap.values().stream()
                    .filter(i -> i.subscriptionId().equals(subscriptionId))
                    .toList();
        }

        @Override
        public Optional<Invoice> findFirstOpenBySubscription(String subscriptionId) {
            return invoiceMap.values().stream()
                    .filter(i -> i.subscriptionId().equals(subscriptionId) && i.status() == InvoiceStatus.OPEN)
                    .findFirst();
        }

        @Override
        public void insert(Invoice invoice) {
            invoiceMap.put(invoice.id(), invoice);
        }

        @Override
        public boolean updateStatusIfOpen(String id, InvoiceStatus status, Instant paidAt) {
            Invoice cur = invoiceMap.get(id);
            if (cur == null || cur.status() != InvoiceStatus.OPEN) {
                return false;
            }
            if (racedInvoiceStatus != null) {
                InvoiceStatus raced = racedInvoiceStatus;
                racedInvoiceStatus = null;
                invoiceMap.put(id, withInvoiceStatus(cur, raced, raced == InvoiceStatus.PAID ? now : null));
                return false;
            }
            invoiceMap.put(id, withInvoiceStatus(cur, status, paidAt));
            return true;
        }
    };

    public final InMemoryCreditEntryRepository creditEntries = new InMemoryCreditEntryRepository();
    public final InMemoryPlanChangeRepository planChanges = new InMemoryPlanChangeRepository();

    public final AuditEventRepository auditEvents = new AuditEventRepository() {
        @Override
        public void append(AuditEvent event) {
            eventList.add(event);
        }

        @Override
        public List<AuditEvent> findByEntity(String entityType, String entityId) {
            return eventList.stream()
                    .filter(e -> e.entityType().equals(entityType) && e.entityId().equals(entityId))
                    .toList();
        }
    };

    public final AuditService auditService = new AuditService(auditEvents, ids, clock);
    public final ServiceRuntime runtime = new ServiceRuntime(auditService, ids, clock);
    public final PlanService planService = new PlanService(plans);
    public final AccountService accountService = new AccountService(accounts, runtime);
    public final CreditService creditService = new CreditService(creditEntries, accountService, runtime);
    public final SubscriptionService subscriptionService = new SubscriptionService(
            subscriptions, accountService, planService, invoices, creditService, runtime);
    public final UsageService usageService = new UsageService(usage, subscriptionService, planService, ids, clock);
    private final PlanChangeCollaborators collaborators = new PlanChangeCollaborators(
            planService, invoices, usageService, creditService, runtime);
    public final InvoiceService invoiceService = new InvoiceService(
            invoices, subscriptions, accountService, collaborators, runtime);
    public final PlanChangeService planChangeService = new PlanChangeService(
            planChanges, subscriptions, accountService, collaborators);

    public void setNow(Instant nextNow) {
        this.now = nextNow;
    }

    public void setForceSubscriptionUpdateConflict(boolean value) {
        this.forceSubscriptionUpdateConflict = value;
    }

    public void simulateUsageInsertRace(UsageRecord winner) {
        this.forceUsageRaceOnInsert = true;
        this.racedUsageToReturn = winner;
    }

    public void simulateInvoiceStatusRace(InvoiceStatus statusAfterRace) {
        this.racedInvoiceStatus = statusAfterRace;
    }

    public List<String> lockedAccounts() {
        return List.copyOf(lockedAccounts);
    }

    private static Invoice withInvoiceStatus(Invoice cur, InvoiceStatus status, Instant paidAt) {
        return new Invoice(
                cur.id(), cur.subscriptionId(), cur.accountId(), cur.kind(),
                cur.periodStart(), cur.periodEnd(), cur.lines(),
                cur.subtotal(), cur.creditApplied(), cur.total(),
                status, cur.issuedAt(), paidAt);
    }
}
