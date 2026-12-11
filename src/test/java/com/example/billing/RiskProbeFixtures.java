package com.example.billing;

import com.example.billing.application.AccountService;
import com.example.billing.application.CreateAccountCommand;
import com.example.billing.application.CreatePlanCommand;
import com.example.billing.application.CreateSubscriptionCommand;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixtures for gauntlet riskProbes so boundary and duplicate probes reach real writes.
 */
public class RiskProbeFixtures {

    private final AtomicInteger seq = new AtomicInteger();
    private final String accountId;
    private final String quoteSubId;
    private final String changeSubId;
    private final String planOne;
    private final String planTwo;
    private final SubscriptionService subscriptions;
    private final Clock clock;

    public RiskProbeFixtures(
            PlanService plans,
            AccountService accounts,
            CreditService credits,
            SubscriptionService subscriptions,
            Clock clock
    ) {
        this.subscriptions = subscriptions;
        this.clock = clock;
        String tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        this.planOne = "PRB1_" + tag;
        this.planTwo = "PRB2_" + tag;
        plans.create(new CreatePlanCommand(planOne, "Probe 1", "GROWTH", "MONTHLY", "10.00", 1000L, "0.05"));
        plans.create(new CreatePlanCommand(planTwo, "Probe 2", "GROWTH", "MONTHLY", "20.00", 2000L, "0.05"));
        this.accountId = accounts.create(new CreateAccountCommand("probe-" + tag, "Probe Org")).id();
        credits.grant(new GrantCreditCommand(accountId, "probe-seed", "50000.00", "Probe seed"));
        String today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).toString();
        this.changeSubId = subscriptions.create(
                new CreateSubscriptionCommand(accountId, planOne, 1, today)).subscription().id();
        String quoteAccId = accounts.create(new CreateAccountCommand("probe-q-" + tag, "Probe Quote Org")).id();
        credits.grant(new GrantCreditCommand(quoteAccId, "probe-q-seed", "500.00", "Quote seed"));
        this.quoteSubId = subscriptions.create(
                new CreateSubscriptionCommand(quoteAccId, planOne, 1, today)).subscription().id();
    }

    public Map<String, String> pathVariables(String method, String path) {
        if (path.contains("{accountId}")) {
            return Map.of("accountId", accountId);
        }
        if (path.contains("/plan-change/quote")) {
            return Map.of("subscriptionId", quoteSubId);
        }
        if (path.contains("{subscriptionId}")) {
            return Map.of("subscriptionId", changeSubId);
        }
        return Map.of();
    }

    public Map<String, Object> body(String method, String path) {
        if ("POST".equals(method) && path.endsWith("/credits")) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("idempotencyKey", "probe-cr-" + seq.incrementAndGet());
            map.put("amount", "1.00");
            map.put("reason", "probe grant");
            return map;
        }
        if ("POST".equals(method) && path.endsWith("/plan-change/quote")) {
            return planChangeBody("probe-q-" + seq.incrementAndGet(), planTwo, 2);
        }
        if ("POST".equals(method) && path.endsWith("/plan-change")) {
            int nextSeats = subscriptions.getById(changeSubId).seats() == 2 ? 3 : 2;
            return planChangeBody("probe-pc-" + seq.incrementAndGet(), planTwo, nextSeats);
        }
        return null;
    }

    private Map<String, Object> planChangeBody(String key, String planCode, int seats) {
        Instant effective = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("idempotencyKey", key);
        map.put("targetPlanCode", planCode);
        map.put("targetSeats", seats);
        map.put("effectiveAt", effective.toString());
        return map;
    }
}
