package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import java.time.LocalDate;

record PlanChangeContext(
        Subscription subscription,
        Account account,
        Plan currentPlan,
        Plan targetPlan,
        int targetSeats,
        LocalDate effectiveDate
) {
}
