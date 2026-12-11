package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-money")
@Tag("risk-time")
class ProrationCalculatorTest {

    private static final Plan GROWTH_M = new Plan(
            "GROWTH_M", "Growth Monthly", PlanTier.GROWTH, BillingCycle.MONTHLY,
            Money.parse("45.00"), 500L, Money.parse("0.10"), true);

    private static final Plan ENTERPRISE_M = new Plan(
            "ENTERPRISE_M", "Enterprise Monthly", PlanTier.ENTERPRISE, BillingCycle.MONTHLY,
            Money.parse("120.00"), 2000L, Money.parse("0.05"), true);

    private static final Subscription SUB_MARCH = new Subscription(
            "sub-1", "acc-1", "GROWTH_M", 2, SubscriptionStatus.ACTIVE,
            LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1),
            Instant.parse("2027-03-01T00:00:00Z"), 1L);

    @Test
    @DisplayName("AC-33: computes upgrade proration matching AC-17 example")
    void computesUpgradeProrationExample() {
        ProrationQuote quote = ProrationCalculator.calculate(
                SUB_MARCH, GROWTH_M, ENTERPRISE_M,
                new ProrationInput(4, LocalDate.of(2027, 3, 17), Money.parse("50.00")));

        assertEquals("sub-1", quote.subscriptionId());
        assertEquals("GROWTH_M", quote.fromPlanCode());
        assertEquals("ENTERPRISE_M", quote.toPlanCode());
        assertEquals(2, quote.fromSeats());
        assertEquals(4, quote.toSeats());
        assertEquals(LocalDate.of(2027, 3, 17), quote.effectiveDate());
        assertEquals(LocalDate.of(2027, 4, 1), quote.periodEnd());
        assertEquals(31, quote.totalDays());
        assertEquals(15, quote.remainingDays());
        assertEquals(Money.parse("43.55"), quote.unusedCredit());
        assertEquals(Money.parse("232.26"), quote.proratedCharge());
        assertEquals(Money.parse("188.71"), quote.netAmount());
        assertEquals(Money.parse("50.00"), quote.creditApplied());
        assertEquals(Money.ZERO, quote.creditAdded());
        assertEquals(Money.parse("138.71"), quote.amountDue());
    }

    @Test
    @DisplayName("AC-33: rounds unusedCredit and proratedCharge separately with HALF_EVEN on half-cent")
    void roundsHalfCentSeparatelyWithHalfEven() {
        Plan oldPlan = new Plan("OLD", "Old", PlanTier.STARTER, BillingCycle.MONTHLY,
                Money.parse("10.10"), 100L, Money.parse("0.01"), true);
        Plan newPlan = new Plan("NEW", "New", PlanTier.STARTER, BillingCycle.MONTHLY,
                Money.parse("10.30"), 100L, Money.parse("0.01"), true);
        Subscription febSub = new Subscription(
                "sub-feb", "acc-1", "OLD", 1, SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1),
                Instant.parse("2027-02-01T00:00:00Z"), 1L);

        ProrationQuote quote = ProrationCalculator.calculate(
                febSub, oldPlan, newPlan,
                new ProrationInput(1, LocalDate.of(2027, 2, 22), Money.ZERO));

        assertEquals(28, quote.totalDays());
        assertEquals(7, quote.remainingDays());
        assertEquals(Money.parse("2.52"), quote.unusedCredit());
        assertEquals(Money.parse("2.58"), quote.proratedCharge());
        assertEquals(Money.parse("0.06"), quote.netAmount());
        assertEquals(Money.parse("0.06"), quote.amountDue());
    }

    @Test
    @DisplayName("AC-33: handles period start, last day, downgrade, zero net, full credit, and A->B->A symmetry")
    void coversBoundariesDowngradeZeroNetAndSymmetry() {
        ProrationQuote atStart = ProrationCalculator.calculate(
                SUB_MARCH, GROWTH_M, ENTERPRISE_M,
                new ProrationInput(4, LocalDate.of(2027, 3, 1), Money.parse("500.00")));
        assertEquals(31, atStart.remainingDays());
        assertEquals(Money.parse("390.00"), atStart.netAmount());
        assertEquals(Money.parse("390.00"), atStart.creditApplied());
        assertEquals(Money.ZERO, atStart.amountDue());

        ProrationQuote lastDay = ProrationCalculator.calculate(
                SUB_MARCH, GROWTH_M, ENTERPRISE_M,
                new ProrationInput(4, LocalDate.of(2027, 3, 31), Money.ZERO));
        assertEquals(1, lastDay.remainingDays());

        Subscription entSub = SubscriptionPolicy.withPlanAndSeats(SUB_MARCH, "ENTERPRISE_M", 4);
        assertEquals(2L, entSub.version());
        assertEquals(SUB_MARCH.periodStart(), entSub.periodStart());
        assertEquals(SUB_MARCH.periodEnd(), entSub.periodEnd());

        ProrationQuote forward = ProrationCalculator.calculate(
                SUB_MARCH, GROWTH_M, ENTERPRISE_M,
                new ProrationInput(4, LocalDate.of(2027, 3, 17), Money.ZERO));
        ProrationQuote reverse = ProrationCalculator.calculate(
                entSub, ENTERPRISE_M, GROWTH_M,
                new ProrationInput(2, LocalDate.of(2027, 3, 17), Money.parse("50.00")));
        assertEquals(Money.ZERO.subtract(forward.netAmount()), reverse.netAmount());
        assertEquals(Money.parse("188.71"), reverse.creditAdded());
        assertEquals(Money.ZERO, reverse.creditApplied());
        assertEquals(Money.ZERO, reverse.amountDue());

        Plan planA = new Plan("PLAN_A", "A", PlanTier.GROWTH, BillingCycle.MONTHLY,
                Money.parse("60.00"), 100L, Money.parse("0.10"), true);
        Plan planB = new Plan("PLAN_B", "B", PlanTier.GROWTH, BillingCycle.MONTHLY,
                Money.parse("40.00"), 100L, Money.parse("0.10"), true);
        Subscription subA = SubscriptionPolicy.withPlanAndSeats(SUB_MARCH, "PLAN_A", 2);
        ProrationQuote neutral = ProrationCalculator.calculate(
                subA, planA, planB, new ProrationInput(3, LocalDate.of(2027, 3, 17), Money.parse("10.00")));
        assertEquals(Money.ZERO, neutral.netAmount());
        assertEquals(Money.ZERO, neutral.creditApplied());
        assertEquals(Money.ZERO, neutral.creditAdded());
        assertEquals(Money.ZERO, neutral.amountDue());
        assertEquals(LocalDate.of(2027, 3, 31),
                ProrationCalculator.toUtcDate(Instant.parse("2027-04-01T01:00:00+03:00")));
    }
}
