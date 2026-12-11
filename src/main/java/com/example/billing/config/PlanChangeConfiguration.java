package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcPlanChangeRepository;
import com.example.billing.application.AccountService;
import com.example.billing.application.PlanChangeCollaborators;
import com.example.billing.application.PlanChangeRepository;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.SubscriptionRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires persistence and application service beans for mid-period plan changes.
 */
@Configuration
public class PlanChangeConfiguration {

    @Bean
    public PlanChangeRepository planChangeRepository(JdbcClient jdbc) {
        return new JdbcPlanChangeRepository(jdbc);
    }

    @Bean
    public PlanChangeService planChangeService(
            PlanChangeRepository planChanges,
            SubscriptionRepository subscriptions,
            AccountService accountService,
            PlanChangeCollaborators collaborators
    ) {
        return new PlanChangeService(planChanges, subscriptions, accountService, collaborators);
    }
}
