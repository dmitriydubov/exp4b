package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Money;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("risk-storage")
@Tag("risk-input-cost")
@Tag("risk-time")
class CreditValidatorTest {

    @Test
    @DisplayName("AC-6: validates bounded positive money and field length boundaries")
    void validatesBoundedPositiveMoneyAndFieldLimits() {
        assertEquals(Money.parse("0.01"), ScalarValidator.requireBoundedPositiveMoney("0.01", "amount"));
        assertEquals(Money.parse("50.00"), ScalarValidator.requireBoundedPositiveMoney(" 50 ", "amount"));
        assertEquals(Money.MAX_VALUE, ScalarValidator.requireBoundedPositiveMoney("999999999999.99", "amount"));

        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney(null, "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("   ", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("0.00", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("-0.00", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("-1.00", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("50.001", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("abc", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("1000000000000.00", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("1".repeat(65), "amount"), "amount");
    }

    @Test
    @DisplayName("AC-8: rejects pathological exponent and huge strings within 1 second")
    void rejectsCostlyAmountAndTemporalInputsFast() {
        long startNanos = System.nanoTime();
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("1E+20000000", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("1E-20000000", "amount"), "amount");
        assertInvalid(() -> ScalarValidator.requireBoundedPositiveMoney("9".repeat(10_000), "amount"), "amount");
        assertInvalid(() -> ScalarValidator.optionalInstant("x".repeat(10_000), "effectiveAt"), "effectiveAt");
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
        assertTrue(elapsed.toMillis() < 1000L, "validation took " + elapsed.toMillis() + " ms");
    }

    @Test
    @DisplayName("AC-24: parses optional effectiveAt instants and rejects malformed values")
    void parsesOptionalEffectiveAtInstants() {
        assertTrue(ScalarValidator.optionalInstant(null, "effectiveAt").isEmpty());
        assertEquals(
                Instant.parse("2027-03-31T22:00:00Z"),
                ScalarValidator.optionalInstant("2027-04-01T01:00:00+03:00", "effectiveAt").orElseThrow());

        assertInvalid(() -> ScalarValidator.optionalInstant("", "effectiveAt"), "effectiveAt");
        assertInvalid(() -> ScalarValidator.optionalInstant("not-a-date", "effectiveAt"), "effectiveAt");
        assertInvalid(() -> ScalarValidator.optionalInstant("2027-03-17", "effectiveAt"), "effectiveAt");
        assertInvalid(() -> ScalarValidator.optionalInstant("2027-03-17T10:00Z", "effectiveAt"), "effectiveAt");
    }

    private static void assertInvalid(Runnable call, String field) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(field, ex.detail());
    }
}
