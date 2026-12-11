package com.example.billing.adapter.web;

import com.example.billing.application.PlanChangeCommand;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.PlanChangeWriteResult;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for mid-period subscription plan and seat change quotes, application, and history.
 */
@RestController
@RequestMapping("/api/subscriptions/{subscriptionId}")
public class PlanChangeController {

    private final PlanChangeService planChanges;

    public PlanChangeController(PlanChangeService planChanges) {
        this.planChanges = planChanges;
    }

    @PostMapping("/plan-change/quote")
    public PlanChangeQuoteView quote(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        return CreditPlanViewMapper.toQuoteView(planChanges.quote(toCommand(subscriptionId, req)));
    }

    @PostMapping("/plan-change")
    public ResponseEntity<PlanChangeView> apply(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        PlanChangeWriteResult result = planChanges.apply(toCommand(subscriptionId, req));
        return IdempotentResponses.writeResult(
                CreditPlanViewMapper.toPlanChangeView(result.record(), result.replayed()), result.replayed());
    }

    @GetMapping("/plan-changes")
    public List<PlanChangeView> list(@PathVariable("subscriptionId") String subscriptionId) {
        return CreditPlanViewMapper.toPlanChangeList(planChanges.listBySubscription(subscriptionId));
    }

    private static PlanChangeCommand toCommand(String subscriptionId, PlanChangeRequest req) {
        return new PlanChangeCommand(
                subscriptionId, req.idempotencyKey(), req.targetPlanCode(), req.targetSeats(), req.effectiveAt());
    }
}
