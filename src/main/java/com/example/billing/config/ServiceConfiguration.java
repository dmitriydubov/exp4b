package com.example.billing.config;

import com.example.billing.application.AccountRepository;
import com.example.billing.application.AccountService;
import com.example.billing.application.AuditEventRepository;
import com.example.billing.application.AuditService;
import com.example.billing.application.CreditEntryRepository;
import com.example.billing.application.CreditService;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PlanChangeCollaborators;
import com.example.billing.application.PlanRepository;
import com.example.billing.application.PlanService;
import com.example.billing.application.ServiceRuntime;
import com.example.billing.application.SubscriptionRepository;
import com.example.billing.application.SubscriptionService;
import com.example.billing.application.UsageRepository;
import com.example.billing.application.UsageService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires transactional application services over repository ports.
 */
@Configuration
public class ServiceConfiguration {

    private final SubscriptionRepository subscriptions;
    private final InvoiceRepository invoices;
    private final IdGenerator ids;
    private final Clock clock;

    public ServiceConfiguration(
            SubscriptionRepository subscriptions,
            InvoiceRepository invoices,
            IdGenerator ids,
            Clock clock
    ) {
        this.subscriptions = subscriptions;
        this.invoices = invoices;
        this.ids = ids;
        this.clock = clock;
    }

    @Bean
    public AuditService auditService(AuditEventRepository auditEvents) {
        return new AuditService(auditEvents, ids, clock);
    }

    @Bean
    public ServiceRuntime serviceRuntime(AuditService auditService) {
        return new ServiceRuntime(auditService, ids, clock);
    }

    @Bean
    public PlanService planService(PlanRepository plans) {
        return new PlanService(plans);
    }

    @Bean
    public AccountService accountService(AccountRepository accounts, ServiceRuntime runtime) {
        return new AccountService(accounts, runtime);
    }

    @Bean
    public CreditService creditService(
            CreditEntryRepository creditEntries,
            AccountService accountService,
            ServiceRuntime runtime
    ) {
        return new CreditService(creditEntries, accountService, runtime);
    }

    @Bean
    public SubscriptionService subscriptionService(
            AccountService accountService,
            PlanService planService,
            CreditService creditService,
            ServiceRuntime runtime
    ) {
        return new SubscriptionService(subscriptions, accountService, planService, invoices, creditService, runtime);
    }

    @Bean
    public UsageService usageService(
            UsageRepository usage,
            SubscriptionService subscriptionService,
            PlanService planService
    ) {
        return new UsageService(usage, subscriptionService, planService, ids, clock);
    }

    @Bean
    public PlanChangeCollaborators planChangeCollaborators(
            PlanService planService,
            UsageService usageService,
            CreditService creditService,
            ServiceRuntime runtime
    ) {
        return new PlanChangeCollaborators(planService, invoices, usageService, creditService, runtime);
    }

    @Bean
    public InvoiceService invoiceService(
            AccountService accountService,
            PlanChangeCollaborators collaborators,
            ServiceRuntime runtime
    ) {
        return new InvoiceService(invoices, subscriptions, accountService, collaborators, runtime);
    }
}
