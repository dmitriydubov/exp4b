package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.Plan;
import com.example.billing.domain.ProrationCalculator;
import com.example.billing.domain.ProrationInput;
import com.example.billing.domain.ProrationQuote;
import com.example.billing.domain.Subscription;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Resolves plans and effective date, runs eligibility validation, and computes proration quotes.
 */
final class PlanChangeEvaluator {

    private final PlanService plans;
    private final PlanChangeValidator validator;
    private final Clock clock;

    PlanChangeEvaluator(PlanService plans, PlanChangeValidator validator, Clock clock) {
        this.plans = plans;
        this.validator = validator;
        this.clock = clock;
    }

    ParsedPlanChange parseQuote(PlanChangeCommand cmd) {
        return validator.parseQuoteInput(cmd);
    }

    ParsedPlanChange parseApply(PlanChangeCommand cmd) {
        return validator.parseApplyInput(cmd);
    }

    EvaluatedPlanChange evaluate(Subscription sub, Account account, ParsedPlanChange input) {
        Plan targetPlan = plans.getByCode(input.targetPlanCode());
        Plan currentPlan = plans.getByCode(sub.planCode());
        Instant effectiveInstant = input.effectiveAt().orElseGet(clock::instant);
        LocalDate effectiveDate = ProrationCalculator.toUtcDate(effectiveInstant);
        PlanChangeContext ctx = new PlanChangeContext(
                sub, account, currentPlan, targetPlan, input.targetSeats(), effectiveDate);
        validator.validateEligibility(ctx);
        ProrationQuote quote = ProrationCalculator.calculate(
                sub, currentPlan, targetPlan,
                new ProrationInput(input.targetSeats(), effectiveDate, account.creditBalance()));
        return new EvaluatedPlanChange(ctx, quote, effectiveInstant);
    }

    record EvaluatedPlanChange(PlanChangeContext context, ProrationQuote quote, Instant effectiveInstant) {
    }
}
