package com.example.billing.application;

import com.example.billing.domain.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * Numeric, monetary, and temporal input parsers that fail with {@link BillingException.Kind#INVALID}.
 */
public final class ScalarValidator {

    private static final int MAX_TEMPORAL_LENGTH = 64;
    private static final int MAX_MONEY_INTEGER_DIGITS = 12;
    private static final int MAX_SEATS = 10_000;

    private ScalarValidator() {
    }

    public static Money requireNonNegativeMoney(String raw, String field) {
        Money parsed = parseMoney(raw, field);
        if (parsed.isNegative()) {
            throw BillingException.invalid(field);
        }
        return parsed;
    }

    public static Money requirePositiveMoney(String raw, String field) {
        Money parsed = parseMoney(raw, field);
        if (!parsed.isPositive()) {
            throw BillingException.invalid(field);
        }
        return parsed;
    }

    public static Money requireBoundedPositiveMoney(String raw, String field) {
        String trimmed = InputValidator.requireBounded(raw, MAX_TEMPORAL_LENGTH, field);
        BigDecimal parsed = parseDecimal(trimmed, field);
        long integerDigits = (long) parsed.precision() - parsed.scale();
        if (parsed.signum() <= 0 || integerDigits > MAX_MONEY_INTEGER_DIGITS) {
            throw BillingException.invalid(field);
        }
        return parseMoney(trimmed, field);
    }

    public static int requireSeats(Integer raw, String field) {
        int value = requirePresentInt(raw, field);
        if (value < 1 || value > MAX_SEATS) {
            throw BillingException.invalid(field);
        }
        return value;
    }

    private static int requirePresentInt(Integer raw, String field) {
        if (raw == null) {
            throw BillingException.invalid(field);
        }
        return raw;
    }

    public static long requireNonNegativeLong(Long raw, String field) {
        if (raw == null || raw < 0L) {
            throw BillingException.invalid(field);
        }
        return raw;
    }

    public static long requirePositiveLong(Long raw, String field) {
        if (raw == null || raw <= 0L) {
            throw BillingException.invalid(field);
        }
        return raw;
    }

    public static LocalDate requireDate(String raw, String field) {
        String trimmed = InputValidator.requireBounded(raw, MAX_TEMPORAL_LENGTH, field);
        try {
            return LocalDate.parse(trimmed);
        } catch (DateTimeParseException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    public static Instant requireInstant(String raw, String field) {
        String trimmed = InputValidator.requireBounded(raw, MAX_TEMPORAL_LENGTH, field);
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    public static Optional<Instant> optionalInstant(String raw, String field) {
        return raw == null ? Optional.empty() : Optional.of(requireInstant(raw, field));
    }

    private static BigDecimal parseDecimal(String trimmed, String field) {
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    private static Money parseMoney(String raw, String field) {
        try {
            return Money.parse(raw);
        } catch (IllegalArgumentException ex) {
            throw BillingException.invalid(field, ex);
        }
    }
}
