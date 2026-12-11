package com.example.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * Pure domain calculation for mid-period plan and seat change proration.
 */
public final class ProrationCalculator {

    private static final int SCALE = 2;

    private ProrationCalculator() {
    }

    public static LocalDate toUtcDate(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC).toLocalDate();
    }

    public static ProrationQuote calculate(
            Subscription sub,
            Plan currentPlan,
            Plan targetPlan,
            ProrationInput input
    ) {
        int totalDays = Math.toIntExact(ChronoUnit.DAYS.between(sub.periodStart(), sub.periodEnd()));
        int remainingDays = Math.toIntExact(ChronoUnit.DAYS.between(input.effectiveDate(), sub.periodEnd()));
        Money unusedCredit = prorate(currentPlan.basePrice().multiply(sub.seats()), remainingDays, totalDays);
        Money proratedCharge = prorate(targetPlan.basePrice().multiply(input.targetSeats()), remainingDays, totalDays);
        Money netAmount = proratedCharge.subtract(unusedCredit);
        Settlement settlement = settle(netAmount, input.creditBalance());
        return new ProrationQuote(
                sub.id(), currentPlan.code(), targetPlan.code(),
                sub.seats(), input.targetSeats(), input.effectiveDate(), sub.periodEnd(),
                totalDays, remainingDays, unusedCredit, proratedCharge, netAmount,
                settlement.creditApplied(), settlement.creditAdded(), settlement.amountDue()
        );
    }

    private static Money prorate(Money periodCost, int remainingDays, int totalDays) {
        BigDecimal numerator = periodCost.asBigDecimal().multiply(BigDecimal.valueOf(remainingDays));
        BigDecimal quotient = numerator.divide(BigDecimal.valueOf(totalDays), SCALE, RoundingMode.HALF_EVEN);
        return Money.ofDecimal(quotient);
    }

    private static Settlement settle(Money netAmount, Money creditBalance) {
        if (netAmount.isPositive()) {
            Money applied = creditBalance.min(netAmount);
            return new Settlement(applied, Money.ZERO, netAmount.subtract(applied));
        }
        Money added = netAmount.isNegative() ? Money.ZERO.subtract(netAmount) : Money.ZERO;
        return new Settlement(Money.ZERO, added, Money.ZERO);
    }

    private record Settlement(Money creditApplied, Money creditAdded, Money amountDue) {
    }
}
