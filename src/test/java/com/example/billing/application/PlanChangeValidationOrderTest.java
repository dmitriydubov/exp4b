package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Account;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-state")
@Tag("risk-time")
@Tag("risk-storage")
@Tag("risk-order")
@Tag("risk-replay")
class PlanChangeValidationOrderTest {

    private static BillingTestFixture fixtureWithPlans() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("GROWTH_M", "Growth", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("ENTERPRISE_M", "Ent", "ENTERPRISE", "MONTHLY", "120.00", 2000L, "0.05"));
        fx.planService.create(new CreatePlanCommand("GROWTH_Y", "Annual", "GROWTH", "ANNUAL", "450.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("OLD_M", "Old", "STARTER", "MONTHLY", "15.00", 100L, "0.10"));
        fx.planService.deactivate("OLD_M");
        fx.planService.create(new CreatePlanCommand("HUGE_M", "Huge", "ENTERPRISE", "MONTHLY", "999999999999.99", 10_000L, "0.01"));
        return fx;
    }

    private static Subscription createSub(BillingTestFixture fx, String extRef, boolean payInitial) {
        Account acc = fx.accountService.create(new CreateAccountCommand(extRef, "Org " + extRef));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(acc.id(), "GROWTH_M", 2, "2027-03-01"));
        if (payInitial) {
            fx.invoiceService.pay(created.initialInvoice().id());
        }
        return created.subscription();
    }

    private static void assertRefusal(Runnable call, BillingException.Kind kind, String code, String detail) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(kind, ex.kind());
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
    }

    @Test
    @DisplayName("AC-24(a-g): validates input fields, missing subscription, replay precedence, missing plan, statuses, and inactive plan")
    void validatesStepsAToGInStrictOrder() {
        BillingTestFixture fx = fixtureWithPlans();
        Subscription sub = createSub(fx, "org-ag", false);

        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "bad key", "-bad", 0, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "idempotencyKey");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand("missing", "bad key", "-bad", 0, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "targetPlanCode");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "k1", "-bad", 0, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "targetPlanCode");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "k1", "ENTERPRISE_M", null, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "targetSeats");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "k1", "ENTERPRISE_M", 0, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "targetSeats");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand("missing", null, "ENTERPRISE_M", 10_001, "bad")),
                BillingException.Kind.INVALID, "VALIDATION", "targetSeats");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "k1", "ENTERPRISE_M", 4, "")),
                BillingException.Kind.INVALID, "VALIDATION", "effectiveAt");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand("missing", null, "ENTERPRISE_M", 4, "2027-03-17")),
                BillingException.Kind.INVALID, "VALIDATION", "effectiveAt");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("bad sub", "k1", "ENTERPRISE_M", 4, null)),
                BillingException.Kind.INVALID, "VALIDATION", "subscriptionId");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand("missing", "k1", "missing_plan", 4, null)),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand("missing", null, "missing_plan", 4, null)),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing");

        fx.subscriptionService.pause(sub.id());
        fx.accountService.suspend(sub.accountId());
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k2", "missing_plan", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "MISSING_PLAN");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(sub.id(), null, "missing_plan", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "MISSING_PLAN");

        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k3", "OLD_M", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "SUBSCRIPTION_NOT_ACTIVE", "PAUSED");
        fx.subscriptionService.cancel(sub.id());
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(sub.id(), null, "OLD_M", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "SUBSCRIPTION_NOT_ACTIVE", "CANCELED");

        Subscription active = createSub(fx, "org-ef", false);
        fx.accountService.suspend(active.accountId());
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(active.id(), "k4", "OLD_M", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "ACCOUNT_SUSPENDED", active.accountId());
        fx.accountService.activate(active.accountId());
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(active.id(), null, "OLD_M", 4, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "PLAN_INACTIVE", "OLD_M");
    }

    @Test
    @DisplayName("AC-24(g-n): validates deactivated same plan, cycle, no-op, period bounds, first open invoice, quota, and storage cap")
    void validatesStepsGToNInStrictOrder() {
        BillingTestFixture fx = fixtureWithPlans();
        Subscription sub = createSub(fx, "org-gn", true);

        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k1", "GROWTH_Y", 2, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "CYCLE_CHANGE_NOT_SUPPORTED", "MONTHLY->ANNUAL");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(sub.id(), null, "GROWTH_M", 2, "2027-05-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "NO_EFFECTIVE_CHANGE", sub.id());

        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k2", "ENTERPRISE_M", 4, "2027-04-01T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "CHANGE_OUTSIDE_PERIOD", "2027-04-01");
        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, "2027-02-28T23:59:59Z")),
                BillingException.Kind.UNPROCESSABLE, "CHANGE_OUTSIDE_PERIOD", "2027-02-28");

        assertEquals(LocalDate.of(2027, 3, 1), fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, "2027-03-01T00:00:00Z")).effectiveDate());
        assertEquals(LocalDate.of(2027, 3, 31), fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, "2027-03-31T23:59:59Z")).effectiveDate());
        assertEquals(LocalDate.of(2027, 3, 31), fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "ENTERPRISE_M", 4, "2027-04-01T01:00:00+03:00")).effectiveDate());

        fx.usageService.record(new RecordUsageCommand(sub.id(), "u1", "API", 1200L, "2027-03-10T10:00:00Z"));
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());
        String overageId = closed.overageInvoice().orElseThrow().id();
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k3", "HUGE_M", 2, "2027-04-10T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "UNPAID_INVOICE_EXISTS", overageId);
        fx.invoiceService.pay(overageId);
        fx.invoiceService.pay(closed.renewalInvoice().id());

        fx.usageService.record(new RecordUsageCommand(sub.id(), "u2", "API", 501L, "2027-04-05T10:00:00Z"));
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k4", "GROWTH_M", 1, "2027-04-10T00:00:00Z")),
                BillingException.Kind.UNPROCESSABLE, "QUOTA_ALREADY_EXCEEDED", "501");

        assertRefusal(() -> fx.planChangeService.quote(new PlanChangeCommand(sub.id(), null, "HUGE_M", 2, "2027-04-10T00:00:00Z")),
                BillingException.Kind.INVALID, "VALIDATION", "targetSeats");
        assertRefusal(() -> fx.planChangeService.apply(new PlanChangeCommand(sub.id(), "k5", "HUGE_M", 2, "2027-04-10T00:00:00Z")),
                BillingException.Kind.INVALID, "VALIDATION", "targetSeats");
        assertEquals(1, fx.planChangeService.quote(
                new PlanChangeCommand(sub.id(), null, "HUGE_M", 1, "2027-04-10T00:00:00Z")).toSeats());

        Subscription exactQuotaSub = createSub(fx, "org-eq", true);
        fx.usageService.record(new RecordUsageCommand(exactQuotaSub.id(), "ueq", "API", 500L, "2027-03-10T10:00:00Z"));
        assertEquals(1, fx.planChangeService.quote(
                new PlanChangeCommand(exactQuotaSub.id(), null, "GROWTH_M", 1, "2027-03-17T10:00:00Z")).toSeats());

        fx.planService.deactivate("GROWTH_M");
        PlanChangeWriteResult sameDeactivated = fx.planChangeService.apply(
                new PlanChangeCommand(sub.id(), "k-deact", "GROWTH_M", 3, "2027-04-10T00:00:00Z"));
        assertEquals(3, sameDeactivated.record().quote().toSeats());
    }
}
