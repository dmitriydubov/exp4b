package com.example.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Monetary amount with fixed two-decimal precision and HALF_EVEN rounding.
 */
public final class Money implements Comparable<Money> {

    private static final int SCALE = 2;
    public static final Money ZERO = new Money(BigDecimal.ZERO.setScale(SCALE, RoundingMode.HALF_EVEN));
    public static final Money MAX_VALUE = new Money(new BigDecimal("999999999999.99"));

    private final BigDecimal amount;

    private Money(BigDecimal amount) {
        this.amount = amount;
    }

    public static Money parse(String raw) {
        BigDecimal parsed = new BigDecimal(requireNonBlank(raw));
        if (parsed.stripTrailingZeros().scale() > SCALE) {
            throw new IllegalArgumentException("scale exceeds two decimals");
        }
        return ofDecimal(parsed);
    }

    private static String requireNonBlank(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("amount is null");
        }
        return raw.trim();
    }

    public static Money ofDecimal(BigDecimal value) {
        Objects.requireNonNull(value, "value");
        return new Money(value.setScale(SCALE, RoundingMode.HALF_EVEN));
    }

    public BigDecimal asBigDecimal() {
        return amount;
    }

    public Money add(Money other) {
        return new Money(amount.add(other.amount));
    }

    public Money subtract(Money other) {
        return new Money(amount.subtract(other.amount));
    }

    public Money multiply(long factor) {
        BigDecimal product = amount.multiply(BigDecimal.valueOf(factor));
        return new Money(product.setScale(SCALE, RoundingMode.HALF_EVEN));
    }

    public Money min(Money other) {
        return new Money(amount.min(other.amount));
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    @Override
    public int compareTo(Money other) {
        return amount.compareTo(other.amount);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Money other && amount.equals(other.amount);
    }

    @Override
    public int hashCode() {
        return amount.hashCode();
    }

    @Override
    public String toString() {
        return amount.toPlainString();
    }
}
