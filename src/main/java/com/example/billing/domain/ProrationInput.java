package com.example.billing.domain;

import java.time.LocalDate;

public record ProrationInput(
        int targetSeats,
        LocalDate effectiveDate,
        Money creditBalance
) {
}
